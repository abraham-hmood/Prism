"""
Exports an AI-generated body scan (a single fused mesh with one texture) as Prism's `.pscan` format.

    blender -b --factory-startup --python art/blender/export_scan.py -- <scan.fbx> <texture.png> \
        <landmarks.json> <out-dir> [--lod 3] [--preview <png-dir>]

WHY A NEW FORMAT. The old pipeline (`export_skinned.py` -> `.pskn`) carries a skeleton and baked bone
frames, because the Character Creator figure it was built for had a rig. A scan has no rig, no
eyelids and no separate parts: skin, clothing and hair are one surface under one painted texture.
What the renderer needs from a scan is therefore different:

  * the surface itself, in the renderer's axes (Y up, +Z towards the camera);
  * a BODY-PART LABEL and a LIMB COORDINATE per vertex, so clothing can be cut out of the body by
    rule ("upper arm to 40% of its length", "thigh to the knee") and the idle can tell a hand from a
    hip without a skeleton;
  * LANDMARKS -- eyes, mouth, brows, joints -- which drive the procedural breathing and the shader
    blink, and position every piece of makeup;
  * a MASK TEXTURE (R hair, G skin, B lips, A brows) so hair colour and makeup land on hair, skin,
    lips and brows rather than everywhere.

Landmarks come from a small JSON of front-view (x, z) points per scan, measured off orthographic
renders; this script ray-casts them onto the surface for depth. Joints are put halfway between the
front and back surfaces, which is where a joint is.

FORMAT (little endian):
    'PSCN' u32 version=2
    u32 vertexCount, u32 indexCount
    vertexCount * { f32 pos[3], f32 normal[3], f32 uv[2], u8 part, u8 limbT(0..255), u8 hairiness, u8 clothLift }
        (clothLift: how far tight cloth stands off the skin to span a crease, 0..255 = 0..15 mm; 0 in
        files written before it existed, which is simply "no creases filled")
    indexCount * u32
    u32 landmarkCount, then { u16 nameLength, utf8 name, f32 x, f32 y, f32 z }
    u16 + utf8 albedo texture name, u16 + utf8 mask texture name
    u32 profileRows, then { f32 y, f32 centreX, f32 halfWidth, f32 frontZ, f32 backZ }   (version 2)
"""
import json
import math
import os
import struct
import sys

import bpy
import numpy as np
from mathutils import Vector
from mathutils.bvhtree import BVHTree

ARGS = sys.argv[sys.argv.index("--") + 1:]
FBX, TEXTURE, LANDMARKS, OUT_DIR = ARGS[0], ARGS[1], ARGS[2], ARGS[3]
LOD = int(ARGS[ARGS.index("--lod") + 1]) if "--lod" in ARGS else 3
PREVIEW = ARGS[ARGS.index("--preview") + 1] if "--preview" in ARGS else None
BALD = "--bald" in ARGS                  # a bald scan: nothing on it is hair
DETACH_ARMS = "--detach-arms" in ARGS    # cut forearms and hands free where the scan fused them to the body
MASK_SIZE = 1024
ALBEDO_SIZE = 2048

TORSO, HEAD, ARM_L, ARM_R, LEG_L, LEG_R, HAIR = range(7)


def to_renderer(v):
    """Blender Z-up, facing -Y  ->  renderer Y-up, facing +Z."""
    return (v[0], v[2], -v[1])


# ── 1. The mesh ───────────────────────────────────────────────────────────────

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.fbx(filepath=FBX)
mesh_obj = None
for o in list(bpy.data.objects):
    if o.type == 'MESH' and o.name.endswith("LOD%d" % LOD):
        mesh_obj = o
    elif o.type == 'MESH' and "LOD" not in o.name and mesh_obj is None and LOD == 0:
        mesh_obj = o
for o in list(bpy.data.objects):
    if o is not mesh_obj:
        bpy.data.objects.remove(o)
assert mesh_obj is not None, "No LOD%d mesh in %s" % (LOD, FBX)
bpy.context.view_layer.objects.active = mesh_obj
mesh_obj.select_set(True)
bpy.ops.object.transform_apply(location=True, rotation=True, scale=True)
me = mesh_obj.data
me.calc_loop_triangles()

positions = np.array([v.co[:] for v in me.vertices], dtype=np.float32)
normals = np.array([v.normal[:] for v in me.vertices], dtype=np.float32)
uv_layer = me.uv_layers.active.data
print("mesh: %d vertices, %d triangles" % (len(positions), len(me.loop_triangles)))

# ── 2. Landmarks ──────────────────────────────────────────────────────────────

bvh = BVHTree.FromObject(mesh_obj, bpy.context.evaluated_depsgraph_get())
with open(LANDMARKS) as f:
    raw = {k: v for k, v in json.load(f).items() if not k.startswith("_")}

SURFACE = {"eye_l", "eye_r", "mouth", "nose", "chin", "crown"}


def surface_hit(x, z, from_front=True):
    origin = Vector((x, -3.0 if from_front else 3.0, z))
    direction = Vector((0, 1, 0)) if from_front else Vector((0, -1, 0))
    hit = bvh.ray_cast(origin, direction)
    return hit[0]


landmarks = {}
for name, (x, z) in raw.items():
    front = surface_hit(x, z, True)
    back = surface_hit(x, z, False)
    if name == "crown":
        # The crown is the top of the head: search downward instead.
        hit = bvh.ray_cast(Vector((x, -0.02, 3.0)), Vector((0, 0, -1)))[0]
        landmarks[name] = hit if hit else Vector((x, 0.0, z))
    elif name in SURFACE:
        landmarks[name] = front if front else Vector((x, 0.0, z))
    elif front and back:
        landmarks[name] = (front + back) * 0.5
    else:
        landmarks[name] = Vector((x, front.y if front else 0.0, z))
    print("landmark %-12s %s" % (name, tuple(round(c, 4) for c in landmarks[name])))

L = landmarks

# ── 3. Body parts and limb coordinates ────────────────────────────────────────

def chain(points):
    return [(L[a], L[b]) for a, b in zip(points, points[1:])]

# (part, radius, chain of joints). Radius normalises distance, so a vertex 6 cm from the arm's
# centre line but 9 cm from the torso's is still arm.
SEGMENTS = [
    (HEAD, 0.095, chain(["neck", "chin"]) + [(L["chin"], L["crown"])]),
    (TORSO, 0.16, chain(["pelvis", "waist", "chest", "neck"])),
    (ARM_L, 0.050, chain(["shoulder_l", "elbow_l", "wrist_l", "fingertip_l"])),
    (ARM_R, 0.050, chain(["shoulder_r", "elbow_r", "wrist_r", "fingertip_r"])),
    (LEG_L, 0.085, chain(["hip_l", "knee_l", "ankle_l", "toe_l"])),
    (LEG_R, 0.085, chain(["hip_r", "knee_r", "ankle_r", "toe_r"])),
]


def segment_distance(p, a, b):
    """Distance from points p (N,3) to segment ab, and the parameter along it (0..1)."""
    a = np.array(a[:], dtype=np.float32)
    b = np.array(b[:], dtype=np.float32)
    ab = b - a
    t = np.clip(((p - a) @ ab) / max(float(ab @ ab), 1e-9), 0.0, 1.0)
    closest = a + t[:, None] * ab
    return np.linalg.norm(p - closest, axis=1), t


def classify(points):
    """Nearest body segment (distance over that segment's radius) and the position along its limb."""
    out_part = np.zeros(len(points), dtype=np.uint8)
    out_t = np.zeros(len(points), dtype=np.float32)
    best_score = np.full(len(points), np.inf, dtype=np.float32)
    for part_id, radius, segs in SEGMENTS:
        lengths = [(b - a).length for a, b in segs]
        total = sum(lengths) or 1.0
        start = 0.0
        for (a, b), length in zip(segs, lengths):
            d, t = segment_distance(points, a, b)
            score = d / radius
            win = score < best_score
            best_score[win] = score[win]
            out_part[win] = part_id
            out_t[win] = (start + t[win] * length) / total
            start += length
    return out_part, out_t


ARM_CHAINS = {ARM_L: ["shoulder_l", "elbow_l", "wrist_l", "fingertip_l"],
              ARM_R: ["shoulder_r", "elbow_r", "wrist_r", "fingertip_r"]}


def arm_axis(points, arm):
    """Distance to the arm's centre line, the closest point on it, and the 0..1 coordinate down it."""
    segs = chain(ARM_CHAINS[arm])
    lengths = [(b - a).length for a, b in segs]
    total = sum(lengths)
    best = np.full(len(points), np.inf, dtype=np.float32)
    closest = np.zeros_like(points)
    along = np.zeros(len(points), dtype=np.float32)
    start = 0.0
    for (a, b), length in zip(segs, lengths):
        d, t = segment_distance(points, a, b)
        win = d < best
        best[win] = d[win]
        av = np.array(a[:], dtype=np.float32)
        bv = np.array(b[:], dtype=np.float32)
        closest[win] = av + t[win, None] * (bv - av)
        along[win] = (start + t[win] * length) / total
        start += length
    return best, closest, along


def components(mask, edges):
    """Connected components of the vertices in [mask], joined by [edges]. -1 outside the mask."""
    parent = np.arange(len(mask))

    def find(i):
        root = i
        while parent[root] != root:
            root = parent[root]
        while parent[i] != root:
            parent[i], i = root, parent[i]
        return root

    for a, b in edges[mask[edges[:, 0]] & mask[edges[:, 1]]]:
        ra, rb = find(a), find(b)
        if ra != rb:
            parent[ra] = rb
    label = np.array([find(i) for i in range(len(mask))])
    label[~mask] = -1
    return label


def label_parts(points, vnormals, edges):
    """
    Nearest-segment labels, corrected where an arm hangs against her side.

    Nearest-segment alone gets the inside of the upper arm wrong: it is about as far from the torso's
    centre line as from the arm's, so it lands on the torso, and when the arm swings that strip of
    skin stays behind and stretches into a curtain. The surface itself says which it is: skin on the
    ARM faces away from the arm's own axis, and skin on her SIDE faces away from the torso -- that
    is, towards the arm. So beside an arm, a vertex whose normal points the same way as its offset
    from the arm's axis is arm, and one whose normal points back at the arm is body.
    """
    part, t = classify(points)
    armpit_z = min(L["shoulder_l"].z, L["shoulder_r"].z) - 0.09
    hip_z = (L["hip_l"].z + L["hip_r"].z) / 2
    # Normals averaged over a couple of rings: right in the crease where arm meets side, single
    # vertex normals are an average of both surfaces and point anywhere.
    smooth_n = vnormals.copy()
    for _ in range(3):
        acc = smooth_n.copy()
        np.add.at(acc, edges[:, 0], smooth_n[edges[:, 1]])
        np.add.at(acc, edges[:, 1], smooth_n[edges[:, 0]])
        smooth_n = acc / np.maximum(np.linalg.norm(acc, axis=1, keepdims=True), 1e-6)
    wrist_t = {}
    for arm in (ARM_L, ARM_R):
        names = ARM_CHAINS[arm]
        lengths = [(L[b] - L[a]).length for a, b in zip(names, names[1:])]
        wrist_t[arm] = (lengths[0] + lengths[1]) / sum(lengths)
    for arm in (ARM_L, ARM_R):
        side = math.copysign(1.0, L[ARM_CHAINS[arm][0]].x - L["chest"].x)
        leg = LEG_L if (L["hip_l"].x - L["chest"].x) * side > 0 else LEG_R
        d, closest, along = arm_axis(points, arm)
        offset = points - closest
        radial = offset / np.maximum(np.linalg.norm(offset, axis=1, keepdims=True), 1e-6)
        facing = np.einsum("ij,ij->i", smooth_n, radial)
        # The hand is wider than the arm: fingers splay a good way off the wrist-fingertip line.
        reach = np.where(along > wrist_t[arm] - 0.03, 0.105, 0.085)
        zone = (d < reach) & (points[:, 2] < armpit_z) & (np.sign(points[:, 0] - L["chest"].x) == side)             & ((part == TORSO) | (part == arm) | (part == LEG_L) | (part == LEG_R))
        body_label = np.where(points[:, 2] > hip_z - 0.04, TORSO, leg)
        mine = np.where(zone, facing > 0.0, part == arm)
        # Majority smoothing inside the zone, so the crease cannot leave a speckle of the wrong side.
        for _ in range(6):
            votes = np.zeros(len(points), dtype=np.float32)
            count = np.zeros(len(points), dtype=np.float32)
            np.add.at(votes, edges[:, 0], mine[edges[:, 1]].astype(np.float32))
            np.add.at(votes, edges[:, 1], mine[edges[:, 0]].astype(np.float32))
            np.add.at(count, edges[:, 0], 1.0)
            np.add.at(count, edges[:, 1], 1.0)
            share = votes / np.maximum(count, 1.0)
            mine = np.where(zone, np.where(share > 0.6, True, np.where(share < 0.4, False, mine)), mine)
        part[zone & mine] = arm
        part[zone & ~mine & (part == arm)] = body_label[zone & ~mine & (part == arm)]
        # One arm is one piece: stray specks of arm label on her side go back to the body, and
        # specks of body label on the arm join it.
        is_arm = part == arm
        comp = components(is_arm, edges)
        if is_arm.any():
            ids, counts = np.unique(comp[is_arm], return_counts=True)
            main = ids[np.argmax(counts)]
            stray = is_arm & (comp != main)
            part[stray] = body_label[stray]
        near_arm = (d < 0.1) & (points[:, 2] < armpit_z)
        other = near_arm & (part != arm)
        comp = components(other, edges)
        ids, counts = np.unique(comp[other], return_counts=True)
        for cid, count in zip(ids, counts):
            if count < 400:
                members = comp == cid
                touching = (members[edges[:, 0]] & (part[edges[:, 1]] == arm)) | (members[edges[:, 1]] & (part[edges[:, 0]] == arm))
                if touching.any():
                    part[members] = arm
        sel = part == arm
        t[sel] = along[sel]
    return part, t


def mesh_edges(m):
    e = np.zeros(len(m.edges) * 2, dtype=np.int32)
    m.edges.foreach_get("vertices", e)
    return e.reshape(-1, 2)


if DETACH_ARMS:
    # The generator fused her arms to her sides and her hands to her thighs: one surface runs from the
    # arm straight into the body. Every face joining arm skin (below the armpit) to body skin is cut,
    # and the window left on each side is closed with its own patch -- a relaxed, slightly domed
    # surface textured from the skin round it -- so the arm can swing without tearing anything.
    import bmesh
    bm = bmesh.new()
    bm.from_mesh(me)
    bm.verts.ensure_lookup_table()
    bm.normal_update()
    pts = np.array([v.co[:] for v in bm.verts], dtype=np.float32)
    vn = np.array([v.normal[:] for v in bm.verts], dtype=np.float32)
    bm_edges = np.array([(e.verts[0].index, e.verts[1].index) for e in bm.edges], dtype=np.int32)
    p_part, p_t = label_parts(pts, vn, bm_edges)
    # The labels the cut is made along travel with the vertices, so the export uses exactly these.
    part_layer = bm.verts.layers.int.new("scan_part")
    t_layer = bm.verts.layers.float.new("scan_t")
    for v in bm.verts:
        v[part_layer] = int(p_part[v.index])
        v[t_layer] = float(p_t[v.index])
    is_arm = (p_part == ARM_L) | (p_part == ARM_R)
    CUT_T = 0.12
    lower_arm = is_arm & (p_t > CUT_T)
    kill = [f for f in bm.faces
            if any(lower_arm[v.index] for v in f.verts) and any(not is_arm[v.index] for v in f.verts)]
    kill_set = set(kill)
    rim = {e for f in kill for e in f.edges if any(o not in kill_set for o in e.link_faces)}
    bridges = [e for e in bm.edges if (lower_arm[e.verts[0].index] and not is_arm[e.verts[1].index]) or
               (lower_arm[e.verts[1].index] and not is_arm[e.verts[0].index])]
    print("detach: cutting %d faces and %d edges that join arms to the body" % (len(kill), len(bridges)))
    bmesh.ops.delete(bm, geom=kill, context='FACES_ONLY')
    bmesh.ops.delete(bm, geom=[e for e in bridges if e.is_valid], context='EDGES')
    # The body's side of the contact is not trusted at all: wherever the arm lay, the scan's "skin"
    # there is the seam of the fusion -- fins, finger webbing, the print of a hand. A strip of it
    # along each arm is removed and rebuilt below as one smooth patch, so its edge is a clean curve a
    # set distance from the arm rather than the jagged line of the cut.
    bm.verts.ensure_lookup_table()
    bm.verts.index_update()
    co = np.array([v.co[:] for v in bm.verts], dtype=np.float32)
    lab = np.array([v[part_layer] for v in bm.verts], dtype=np.int32)
    armpit_z = min(L["shoulder_l"].z, L["shoulder_r"].z) - 0.09
    strip = np.zeros(len(co), dtype=bool)
    near_any = np.zeros(len(co), dtype=bool)
    for arm in (ARM_L, ARM_R):
        d, _, along = arm_axis(co, arm)
        side = math.copysign(1.0, L[ARM_CHAINS[arm][0]].x - L["chest"].x)
        on_side = np.sign(co[:, 0] - L["chest"].x) == side
        below = co[:, 2] < armpit_z - 0.02
        reach = np.where(along > 0.62, 0.05, 0.058)
        strip |= on_side & below & (d < reach)
        near_any |= on_side & (co[:, 2] < armpit_z + 0.03) & (d < reach + 0.04)
    strip &= (lab != ARM_L) & (lab != ARM_R) & (lab != HEAD)
    print("detach: rebuilding %d body vertices along the arms" % strip.sum())
    bmesh.ops.delete(bm, geom=[v for v, s in zip(bm.verts, strip) if s], context='VERTS')
    bm.verts.ensure_lookup_table()
    bm.verts.index_update()
    near_any = near_any[~strip]
    # Fins: thin open sheets of the contact that reach further from the arm than the strip -- a flap
    # of skin at the waist, the webbing of a finger on a thigh. Measured along the surface from any
    # open edge near an arm, everything within ERODE is removed, which takes a sheet narrower than
    # twice that away entirely and only widens a real opening (which the patch below then fills).
    ERODE = 0.025
    bm.verts.ensure_lookup_table()
    bm.verts.index_update()
    co = np.array([v.co[:] for v in bm.verts], dtype=np.float32)
    lab = np.array([v[part_layer] for v in bm.verts], dtype=np.int32)
    zone = np.zeros(len(co), dtype=bool)
    for arm in (ARM_L, ARM_R):
        d, _, _ = arm_axis(co, arm)
        side = math.copysign(1.0, L[ARM_CHAINS[arm][0]].x - L["chest"].x)
        zone |= (np.sign(co[:, 0] - L["chest"].x) == side) & (co[:, 2] < armpit_z) & (d < 0.13)
    zone &= (lab != ARM_L) & (lab != ARM_R) & (lab != HEAD)
    ed = np.array([(e.verts[0].index, e.verts[1].index) for e in bm.edges], dtype=np.int64)
    open_edge = np.array([len(e.link_faces) == 1 for e in bm.edges])
    length = np.linalg.norm(co[ed[:, 0]] - co[ed[:, 1]], axis=1)
    dist = np.full(len(co), np.inf)
    src = np.unique(ed[open_edge].ravel())
    src = src[zone[src]]
    dist[src] = 0.0
    inner_e = zone[ed[:, 0]] & zone[ed[:, 1]]
    a, b, w = ed[inner_e, 0], ed[inner_e, 1], length[inner_e]
    for _ in range(200):
        before = dist.copy()
        np.minimum.at(dist, b, dist[a] + w)
        np.minimum.at(dist, a, dist[b] + w)
        if np.array_equal(before, dist):
            break
    eroded = zone & (dist < ERODE)
    print("detach: eroding %d vertices of loose skin near the arms" % eroded.sum())
    bmesh.ops.delete(bm, geom=[v for v, e in zip(bm.verts, eroded) if e], context='VERTS')
    # Anything left hanging by a thread after that goes too.
    loose = [v for v in bm.verts if not v.link_faces]
    bmesh.ops.delete(bm, geom=loose, context='VERTS')
    bm.verts.ensure_lookup_table()
    bm.verts.index_update()
    co = np.array([v.co[:] for v in bm.verts], dtype=np.float32)
    near_any = np.zeros(len(co), dtype=bool)
    for arm in (ARM_L, ARM_R):
        d, _, _ = arm_axis(co, arm)
        side = math.copysign(1.0, L[ARM_CHAINS[arm][0]].x - L["chest"].x)
        near_any |= (np.sign(co[:, 0] - L["chest"].x) == side) & (co[:, 2] < armpit_z + 0.03) & (d < 0.17)

    def is_arm_vert(v):
        return v[part_layer] in (ARM_L, ARM_R)

    rim = [e for e in bm.edges if len(e.link_faces) == 1 and near_any[e.verts[0].index] and near_any[e.verts[1].index]]
    arm_rim = [e for e in rim if is_arm_vert(e.verts[0]) and is_arm_vert(e.verts[1])]
    body_rim = [e for e in rim if not is_arm_vert(e.verts[0]) and not is_arm_vert(e.verts[1])]
    uv = bm.loops.layers.uv.active

    def chains(edges):
        pool = set(edges)
        groups = []
        while pool:
            seed = pool.pop()
            group = {seed}
            frontier = [seed]
            while frontier:
                e = frontier.pop()
                for v in e.verts:
                    for o in v.link_edges:
                        if o in pool:
                            pool.discard(o)
                            group.add(o)
                            frontier.append(o)
            groups.append(list(group))
        return groups

    def vertex_uv(v, exclude):
        for loop in v.link_loops:
            if loop.face not in exclude:
                return loop[uv].uv.copy()
        return None

    def axis_point(p, is_arm_side, which_arm):
        if is_arm_side:
            _, closest, _ = arm_axis(np.array([p], dtype=np.float32), which_arm)
            return Vector(closest[0])
        return Vector((L["chest"].x, L["chest"].y, p[2]))

    capped = 0
    for chain_edges, arm_side in [(c, True) for c in chains(arm_rim)] + [(c, False) for c in chains(body_rim)]:
        if len(chain_edges) < 3:
            continue
        rim_verts = {v for e in chain_edges for v in e.verts}
        try:
            made = bmesh.ops.contextual_create(bm, geom=chain_edges)
        except Exception as error:
            print("detach: could not cap a %d-edge rim: %s" % (len(chain_edges), error))
            continue
        faces = [f for f in made["faces"]]
        if not faces:
            continue
        centroid = sum((v.co for v in rim_verts), Vector()) / len(rim_verts)
        which = ARM_L if (centroid.x - L["chest"].x) * (L["shoulder_l"].x - L["chest"].x) > 0 else ARM_R
        if arm_side and float(arm_axis(np.array([centroid[:]], dtype=np.float32), which)[0][0]) > 0.09:
            # A rim that only looks like an arm's: its middle is nowhere near the arm.
            print("detach: not capping a %d-edge rim %.3f m off the arm" % (len(chain_edges), float(arm_axis(np.array([centroid[:]], dtype=np.float32), which)[0][0])))
            bmesh.ops.delete(bm, geom=faces, context='FACES_ONLY')
            continue
        outward = centroid - axis_point(centroid[:], arm_side, which)
        outward.z = 0.0 if not arm_side else outward.z
        outward.normalize()
        # Texture: each rim vertex keeps its own coordinate when the rim lies in one UV island, so
        # the patch carries the skin's colour and shading across; a rim spanning islands would smear
        # the atlas, so then the whole patch takes the colour of one rim vertex.
        uvs = {v: vertex_uv(v, set(faces)) for v in rim_verts}
        known = [u for u in uvs.values() if u is not None]
        if not known:
            continue
        spread = max(max(u.x for u in known) - min(u.x for u in known), max(u.y for u in known) - min(u.y for u in known))
        single = spread > 0.12
        for f in faces:
            for loop in f.loops:
                u = uvs.get(loop.vert)
                loop[uv].uv = known[0] if (single or u is None) else u
        # Refine the patch so it can curve: poke twice, then even out the triangles.
        work = bmesh.ops.triangulate(bm, faces=faces, quad_method='BEAUTY', ngon_method='BEAUTY')["faces"]
        for _ in range(2):
            poked = bmesh.ops.poke(bm, faces=work)
            work = list(poked["faces"])
        inner_edges = [e for e in {e for f in work for e in f.edges} if not all(v in rim_verts for v in e.verts)]
        work = list(set(work) | set(bmesh.ops.beautify_fill(bm, faces=work, edges=inner_edges)["geom"]) )
        work = [f for f in work if isinstance(f, bmesh.types.BMFace) and f.is_valid]
        inner = list({v for f in work for v in f.verts if v not in rim_verts})
        # Relax to a smooth (minimal) surface with the rim held still...
        for _ in range(40):
            moves = []
            for v in inner:
                ring = [e.other_vert(v).co for e in v.link_edges]
                if ring:
                    moves.append((v, sum(ring, Vector()) / len(ring)))
            for v, target in moves:
                v.co = v.co.lerp(target, 0.8)
        # ...then dome it outwards, as skin is, more towards the middle of the patch.
        rim_co = np.array([v.co[:] for v in rim_verts], dtype=np.float32)
        for v in inner:
            dist = float(np.min(np.linalg.norm(rim_co - np.array(v.co[:], dtype=np.float32), axis=1)))
            v.co += outward * min(0.035, dist * 0.45)
        # Facing outwards.
        for f in work:
            f.normal_update()
            if f.normal.dot(outward) < 0:
                f.normal_flip()
        if single:
            for f in work:
                for loop in f.loops:
                    loop[uv].uv = known[0]
        # The patch's own label: the arm's, or the body's beside it.
        for v in inner:
            if arm_side:
                v[part_layer] = which
                v[t_layer] = float(arm_axis(np.array([v.co[:]], dtype=np.float32), which)[2][0])
            else:
                v[part_layer] = TORSO if v.co.z > (L["hip_l"].z + L["hip_r"].z) / 2 - 0.04 else (
                    LEG_L if (L["hip_l"].x - L["chest"].x) * (v.co.x - L["chest"].x) > 0 else LEG_R)
                v[t_layer] = 0.0
        capped += 1
    print("detach: capped %d windows" % capped)
    # Where an arm lay against her, the body keeps the print of it: thin fins of skin that belonged
    # to the contact, and the fingertips pressed into each thigh. Relax that stretch of the body
    # (only the body's side of the cut, fading out away from the arm) into smooth skin.
    bm.verts.ensure_lookup_table()
    bm.verts.index_update()
    co = np.array([v.co[:] for v in bm.verts], dtype=np.float64)
    labels = np.array([v[part_layer] for v in bm.verts], dtype=np.int32)
    body_side = (labels != ARM_L) & (labels != ARM_R) & (labels != HEAD)
    ed = np.array([(e.verts[0].index, e.verts[1].index) for e in bm.edges], dtype=np.int64)
    weight = np.zeros(len(co))
    armpit_z = min(L["shoulder_l"].z, L["shoulder_r"].z) - 0.09
    for arm in (ARM_L, ARM_R):
        d, _, along = arm_axis(co.astype(np.float32), arm)
        side = math.copysign(1.0, L[ARM_CHAINS[arm][0]].x - L["chest"].x)
        inner, outer = np.where(along > 0.6, 0.085, 0.07), np.where(along > 0.6, 0.12, 0.1)
        w = 1.0 - np.clip((d - inner) / (outer - inner), 0.0, 1.0)
        w *= np.clip((armpit_z - co[:, 2]) / 0.05, 0.0, 1.0)
        w *= (np.sign(co[:, 0] - L["chest"].x) == side)
        weight = np.maximum(weight, w)
    weight *= body_side
    moving = weight > 0
    print("detach: relaxing %d body vertices where the arms lay" % moving.sum())
    for _ in range(80):
        acc = np.zeros_like(co)
        cnt = np.zeros(len(co))
        np.add.at(acc, ed[:, 0], co[ed[:, 1]])
        np.add.at(acc, ed[:, 1], co[ed[:, 0]])
        np.add.at(cnt, ed[:, 0], 1.0)
        np.add.at(cnt, ed[:, 1], 1.0)
        avg = acc / np.maximum(cnt, 1.0)[:, None]
        step = (0.6 * weight)[:, None]
        co = np.where(moving[:, None] & (cnt[:, None] > 0), co + (avg - co) * step, co)
    for v, c in zip(bm.verts, co):
        v.co = Vector(c)
    bm.normal_update()
    # The check: no edge may still join arm skin below the armpit to the rest of the body.
    def lower(v):
        return v[part_layer] in (ARM_L, ARM_R) and v[t_layer] > CUT_T

    def armish(v):
        return v[part_layer] in (ARM_L, ARM_R)

    joined = sum(1 for e in bm.edges if (lower(e.verts[0]) and not armish(e.verts[1])) or (lower(e.verts[1]) and not armish(e.verts[0])))
    print("detach: %d edges still join an arm to the body" % joined)
    bm.to_mesh(me)
    bm.free()
    me.update()
    me.calc_loop_triangles()
    positions = np.array([v.co[:] for v in me.vertices], dtype=np.float32)
    normals = np.array([v.normal[:] for v in me.vertices], dtype=np.float32)
    uv_layer = me.uv_layers.active.data
    print("detach: mesh now %d vertices, %d triangles" % (len(positions), len(me.loop_triangles)))

# After a detach, the labels the cut was made along (carried through on the vertices); otherwise the
# plain nearest-segment labels.
if DETACH_ARMS:
    part = np.zeros(len(me.vertices), dtype=np.int32)
    me.attributes["scan_part"].data.foreach_get("value", part)
    part = part.astype(np.uint8)
    limb_t = np.zeros(len(me.vertices), dtype=np.float32)
    me.attributes["scan_t"].data.foreach_get("value", limb_t)
else:
    part, limb_t = classify(positions)

# Nothing above the neck is torso. Nearest-segment puts the back of the skull (and the inside of the
# head) on the torso's top segment about as often as on the head's, and clothing cut on the torso
# then climbed the head -- a strap up the back of her neck.
part[(part == TORSO) & (positions[:, 2] > L["neck"].z + 0.005)] = HEAD

# The torso coordinate is height between pelvis and neck, which is what necklines and hems use;
# the head's runs neck to crown.
z = positions[:, 2]
torso = part == TORSO
limb_t[torso] = np.clip((z[torso] - L["pelvis"].z) / (L["neck"].z - L["pelvis"].z), 0, 1)
head = part == HEAD
limb_t[head] = np.clip((z[head] - L["neck"].z) / (L["crown"].z - L["neck"].z), 0, 1)

# ── 4. The texture and its masks ──────────────────────────────────────────────

img = bpy.data.images.load(TEXTURE)
w, h = img.size
pixels = np.array(img.pixels[:], dtype=np.float32).reshape(h, w, 4)[:, :, :3]   # bottom-up rows


def hsv(rgb):
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    mx = np.max(rgb, axis=-1)
    mn = np.min(rgb, axis=-1)
    delta = mx - mn + 1e-6
    hue = np.where(mx == r, ((g - b) / delta) % 6, np.where(mx == g, (b - r) / delta + 2, (r - g) / delta + 4)) * 60.0
    sat = np.where(mx > 1e-4, (mx - mn) / (mx + 1e-6), 0)
    return hue, sat, mx


# Downsample the colour to the mask resolution.
step = w // MASK_SIZE
small = pixels.reshape(MASK_SIZE, step, MASK_SIZE, step, 3).mean(axis=(1, 3))
hue, sat, val = hsv(small)

# Rasterise every triangle into UV space at mask resolution: which body part and which 3D point
# each texel belongs to. This is what lets makeup be placed by anatomy and not just by colour.
texel_part = np.full((MASK_SIZE, MASK_SIZE), 255, dtype=np.uint8)
texel_pos = np.zeros((MASK_SIZE, MASK_SIZE, 3), dtype=np.float32)
uvs_per_loop = np.array([d.uv[:] for d in uv_layer], dtype=np.float32)
for tri in me.loop_triangles:
    li = tri.loops
    vi = tri.vertices
    uv = uvs_per_loop[list(li)] * MASK_SIZE
    x0, y0 = np.floor(uv.min(axis=0)).astype(int)
    x1, y1 = np.ceil(uv.max(axis=0)).astype(int)
    x0, y0 = max(x0, 0), max(y0, 0)
    x1, y1 = min(x1, MASK_SIZE - 1), min(y1, MASK_SIZE - 1)
    if x1 < x0 or y1 < y0:
        continue
    xs, ys = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
    (ax, ay), (bx, by), (cx, cy) = uv
    den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy)
    if abs(den) < 1e-9:
        continue
    l1 = ((by - cy) * (xs - cx) + (cx - bx) * (ys - cy)) / den
    l2 = ((cy - ay) * (xs - cx) + (ax - cx) * (ys - cy)) / den
    l3 = 1 - l1 - l2
    inside = (l1 >= -0.01) & (l2 >= -0.01) & (l3 >= -0.01)
    if not inside.any():
        continue
    p = positions[list(vi)]
    pts = l1[..., None] * p[0] + l2[..., None] * p[1] + l3[..., None] * p[2]
    yy = ys[inside].astype(int)
    xx = xs[inside].astype(int)
    texel_pos[yy, xx] = pts[inside]
    texel_part[yy, xx] = part[vi[0]]

covered = texel_part != 255


def near(name, rx, rz, ry=0.08):
    c = L[name]
    d = ((texel_pos[..., 0] - c.x) / rx) ** 2 + ((texel_pos[..., 2] - c.z) / rz) ** 2 + ((texel_pos[..., 1] - c.y) / ry) ** 2
    return d < 1.0


iod = (L["eye_r"] - L["eye_l"]).length
red = ((hue < 14) | (hue > 340)) & (sat > 0.42)
lips = covered & near("mouth", iod * 0.62, iod * 0.32, 0.05) & red
copper = ((hue < 38) | (hue > 345)) & (sat > 0.36) & (val > 0.12)
brow_zone = covered & (near("eye_l", iod * 0.48, iod * 0.42, 0.06) | near("eye_r", iod * 0.48, iod * 0.42, 0.06))
above_eyes = texel_pos[..., 2] > (min(L["eye_l"].z, L["eye_r"].z) + iod * 0.12)
brows = brow_zone & above_eyes & copper & (val < 0.75)
skinlike = (sat > 0.06) & (sat < 0.42) & (val > 0.38) & ((hue < 45) | (hue > 330))
hair = covered & copper & ~lips & ~brows & ((texel_part == HEAD) | (texel_pos[..., 2] > L["chest"].z - 0.25))
if BALD:
    hair &= False
# The face itself is never hair, however warm its colour: inside the oval below the hairline.
face_oval = near("nose", iod * 1.25, iod * 1.6, 0.10)
hair &= ~(face_oval & skinlike)
skin = covered & skinlike & ~hair & ~lips


def blur(mask, passes=2):
    m = mask.astype(np.float32)
    # Bleed each mask a few texels past the edge of its UV island first, so texture filtering and the
    # blur below never pull in the empty space between islands -- which shows as a seam line.
    filled = covered.copy()
    for _ in range(6):
        grown = np.maximum.reduce([np.roll(m, d, a) for a in (0, 1) for d in (1, -1)])
        reach = np.maximum.reduce([np.roll(filled, d, a) for a in (0, 1) for d in (1, -1)])
        m = np.where(filled, m, grown)
        filled = filled | reach
    for _ in range(passes):
        m = (m + np.roll(m, 1, 0) + np.roll(m, -1, 0) + np.roll(m, 1, 1) + np.roll(m, -1, 1)) / 5.0
    return m


mask_rgba = np.stack([blur(hair), blur(skin, 1), blur(lips, 3), blur(brows, 2)], axis=-1)
os.makedirs(OUT_DIR, exist_ok=True)
mask_img = bpy.data.images.new("mask", MASK_SIZE, MASK_SIZE, alpha=True)
mask_img.pixels[:] = mask_rgba.astype(np.float32).ravel()
mask_img.filepath_raw = os.path.join(OUT_DIR, "mask.png")
mask_img.file_format = 'PNG'
mask_img.save()
print("mask: hair %.1f%%, skin %.1f%%, lips %d texels, brows %d texels" % (
    hair.mean() * 100, skin.mean() * 100, lips.sum(), brows.sum()))

# Per-vertex hairiness, for garments to stay off the fused hair.
uv_v = np.zeros((len(positions), 2), dtype=np.float32)
for poly in me.polygons:
    for li, vi in zip(poly.loop_indices, poly.vertices):
        uv_v[vi] = uvs_per_loop[li]
mi = np.clip((uv_v * MASK_SIZE).astype(int), 0, MASK_SIZE - 1)
hairiness = mask_rgba[mi[:, 1], mi[:, 0], 0]

# The cloth envelope: her skin with its creases filled, which is what fabric under tension follows --
# straight across the cleft of the buttocks, the fold under the bust, the armpit. Outward-only
# smoothing: every round each vertex moves towards its neighbours' average only if that is outwards
# along its normal, so concave creases fill and convex curves keep their shape. Capped at
# CLOTH_LIFT_MAX, so it never webs the thighs together. Stored per vertex as the lift along the normal
# (the record's spare byte, CLOTH_LIFT_STEP per unit); the renderer builds tight cloth on it.
CLOTH_LIFT_MAX = 0.015
CLOTH_LIFT_STEP = CLOTH_LIFT_MAX / 255
env = positions.astype(np.float64).copy()
nrm64 = normals.astype(np.float64)
ed = mesh_edges(me).astype(np.int64)
deg = np.zeros(len(env))
np.add.at(deg, ed[:, 0], 1.0)
np.add.at(deg, ed[:, 1], 1.0)
for _ in range(120):
    acc = np.zeros_like(env)
    np.add.at(acc, ed[:, 0], env[ed[:, 1]])
    np.add.at(acc, ed[:, 1], env[ed[:, 0]])
    step = acc / np.maximum(deg, 1.0)[:, None] - env
    outward = np.einsum("ij,ij->i", step, nrm64)
    env += np.where((outward > 0)[:, None], step * 0.7, 0.0)
    lift_now = np.einsum("ij,ij->i", env - positions, nrm64)
    over = lift_now > CLOTH_LIFT_MAX
    env[over] -= nrm64[over] * (lift_now[over] - CLOTH_LIFT_MAX)[:, None]
cloth_lift = np.clip(np.einsum("ij,ij->i", env - positions, nrm64), 0.0, CLOTH_LIFT_MAX)
cloth_lift[part == HEAD] = 0.0
print("cloth envelope: %.1f%% of vertices lifted, up to %.1f mm" % (100.0 * (cloth_lift > 0.0005).mean(), cloth_lift.max() * 1000))
part[(hairiness > 0.6) & (part != ARM_L) & (part != ARM_R)] = HAIR

# The skin just above each eye, which is the colour the blink paints the lid with.
lid_zone = skin & (near("eye_l", iod * 0.30, iod * 0.20, 0.04) | near("eye_r", iod * 0.30, iod * 0.20, 0.04)) & above_eyes
lid_colour = small[lid_zone].mean(axis=0) if lid_zone.any() else np.array([0.85, 0.7, 0.65])
landmarks["lid_colour"] = Vector(tuple(float(c) for c in lid_colour))
skin_colour = small[skin & face_oval].mean(axis=0) if (skin & face_oval).any() else lid_colour
landmarks["skin_colour"] = Vector(tuple(float(c) for c in skin_colour))
# The scan's bodysuit, which the renderer paints back to skin: its average, so the painted skin
# keeps the suit's folds at the right brightness.
suit_zone = covered & ~skin & ~hair & ~lips & ~brows & (texel_part != HEAD) & (texel_pos[..., 2] < L["neck"].z - 0.02)
suit_colour = small[suit_zone].mean(axis=0) if suit_zone.any() else np.array([0.8, 0.7, 0.68])
landmarks["suit_colour"] = Vector(tuple(float(c) for c in suit_colour))
hair_colour = small[hair].mean(axis=0) if hair.any() else np.array([0.5, 0.2, 0.1])
landmarks["hair_colour"] = Vector(tuple(float(c) for c in hair_colour))
print("lid colour", lid_colour, "skin", skin_colour, "hair", hair_colour)

# The albedo, re-encoded for the APK.
albedo = bpy.data.images.load(TEXTURE)
if albedo.size[0] != ALBEDO_SIZE:
    albedo.scale(ALBEDO_SIZE, ALBEDO_SIZE)
# save_render, not save: only save_render honours the quality setting, and the face gets a small
# corner of the atlas, so compression artefacts land exactly where they are most visible.
# And with the Standard view transform: save_render bakes the scene's view transform (AgX by default)
# into the file, which shipped her skin a third darker and muddier than the scan's own texture.
bpy.context.scene.view_settings.view_transform = 'Standard'
bpy.context.scene.view_settings.look = 'None'
bpy.context.scene.view_settings.exposure = 0.0
bpy.context.scene.view_settings.gamma = 1.0
settings = bpy.context.scene.render.image_settings
settings.file_format = 'WEBP'
settings.quality = 92
settings.color_mode = 'RGB'
albedo.save_render(os.path.join(OUT_DIR, "albedo.webp"), scene=bpy.context.scene)

# ── 5. Body profile ───────────────────────────────────────────────────────────

PROFILE_ROWS = 96
top = L["crown"].z
body_only = (part == TORSO) | (part == HEAD)
profile = []
for i in range(PROFILE_ROWS):
    zc = top * i / (PROFILE_ROWS - 1)
    sel = body_only & (np.abs(positions[:, 2] - zc) < top / PROFILE_ROWS)
    if sel.sum() < 6:
        profile.append((zc, 0.0, 0.0, 0.0, 0.0))
        continue
    xs, ys = positions[sel, 0], positions[sel, 1]
    # Keep only the contiguous run of the body around its middle: an arm hanging beside the torso
    # is separated from it by a gap, and a few of its vertices carry the torso label where it nearly
    # touches. Without this the waist measured as wide as the arms.
    order = np.argsort(xs)
    sx = xs[order]
    mid = int(np.searchsorted(sx, np.median(sx)))
    lo, hi = mid, mid
    while lo > 0 and sx[lo] - sx[lo - 1] < 0.012:
        lo -= 1
    while hi < len(sx) - 1 and sx[hi + 1] - sx[hi] < 0.012:
        hi += 1
    keep = order[lo:hi + 1]
    xs, ys = xs[keep], ys[keep]
    cx = float((xs.min() + xs.max()) / 2)
    half = float(np.percentile(np.abs(xs - cx), 98))
    front, back = float(np.percentile(ys, 3)), float(np.percentile(ys, 97))
    # Renderer axes: y up, +z towards the camera (= -y in Blender).
    profile.append((zc, cx, half, -front, -back))

# ── 6. Write the .pscan ───────────────────────────────────────────────────────

# A vertex per unique (position, uv): the texture has seams, the position buffer does not.
keys = {}
out_vertices = []
indices = []
for tri in me.loop_triangles:
    for li, vi in zip(tri.loops, tri.vertices):
        u, v = uvs_per_loop[li]
        key = (vi, round(float(u), 5), round(float(v), 5))
        idx = keys.get(key)
        if idx is None:
            idx = len(out_vertices)
            keys[key] = idx
            out_vertices.append((vi, float(u), float(v)))
        indices.append(idx)

path = os.path.join(OUT_DIR, "Aether.pscan")
with open(path, "wb") as f:
    f.write(b"PSCN")
    f.write(struct.pack("<III", 2, len(out_vertices), len(indices)))
    packed = bytearray()
    for vi, u, v in out_vertices:
        px, py, pz = to_renderer(positions[vi])
        nx, ny, nz = to_renderer(normals[vi])
        packed += struct.pack("<8f4B", px, py, pz, nx, ny, nz, u, 1.0 - v,
                              int(part[vi]), int(round(limb_t[vi] * 255)), int(round(hairiness[vi] * 255)),
                              int(round(cloth_lift[vi] / CLOTH_LIFT_STEP)))
    f.write(packed)
    f.write(np.array(indices, dtype=np.uint32).tobytes())
    f.write(struct.pack("<I", len(landmarks)))
    for name, value in landmarks.items():
        data = name.encode()
        if name.endswith("_colour"):
            x, y, zz = value
        else:
            x, y, zz = to_renderer(value)
        f.write(struct.pack("<H", len(data)) + data + struct.pack("<3f", x, y, zz))
    for tex in ("albedo.webp", "mask.png"):
        data = tex.encode()
        f.write(struct.pack("<H", len(data)) + data)
    # The body profile: per height, the torso/head cross-section (centre x, half width, front and
    # back surface), measured on skin and suit only -- never hair, never arms. The renderer folds
    # fused hair flat onto this when a shorter hairstyle replaces it.
    f.write(struct.pack("<I", len(profile)))
    for row in profile:
        f.write(struct.pack("<5f", *row))
print("wrote %s: %d vertices, %d triangles, %d landmarks (%.1f MB)" % (
    path, len(out_vertices), len(indices) // 3, len(landmarks), os.path.getsize(path) / 1e6))
print("parts:", {n: int((part == i).sum()) for i, n in enumerate(["torso", "head", "arm_l", "arm_r", "leg_l", "leg_r", "hair"])})

# ── 7. Preview renders, for checking landmarks, parts and masks by eye ────────

if PREVIEW:
    os.makedirs(PREVIEW, exist_ok=True)
    scene = bpy.context.scene
    scene.render.engine = 'BLENDER_WORKBENCH'
    scene.display.shading.light = 'FLAT'
    scene.render.resolution_x, scene.render.resolution_y = 900, 1200
    cam = bpy.data.cameras.new("cam")
    cam.type = 'ORTHO'
    cam_obj = bpy.data.objects.new("cam", cam)
    scene.collection.objects.link(cam_obj)
    scene.camera = cam_obj
    cam_obj.rotation_euler = (math.radians(90), 0, 0)
    for name, value in landmarks.items():
        if name.endswith("_colour"):
            continue
        bpy.ops.mesh.primitive_uv_sphere_add(radius=0.006 if name in SURFACE or name.startswith("eye") else 0.012, location=value)
        dot = bpy.context.active_object
        mat = bpy.data.materials.new("dot_" + name)
        mat.diffuse_color = (0.1, 1.0, 0.2, 1.0)
        dot.data.materials.append(mat)
        dot.location.y = min(dot.location.y, -0.3)   # pull to the front so it is visible
    # Parts as vertex colours.
    colours = [(0.9, 0.9, 0.9), (1, 0.8, 0.2), (0.2, 0.5, 1), (0.1, 0.9, 1), (1, 0.3, 0.3), (1, 0.4, 0.8), (0.6, 0.3, 0.1)]
    attr = me.color_attributes.new("part", 'FLOAT_COLOR', 'POINT')
    for i, p in enumerate(part):
        attr.data[i].color = (*colours[p], 1.0)
    for label, colour_type in (("parts", 'VERTEX'), ("textured", 'TEXTURE')):
        scene.display.shading.color_type = colour_type
        if colour_type == 'TEXTURE':
            mat = mesh_obj.data.materials[0]
            mat.use_nodes = True
            nodes = mat.node_tree.nodes
            tex = nodes.new("ShaderNodeTexImage")
            tex.image = mask_img
            # The mask's alpha (brows) would make most of it see-through, so the preview shows an
            # opaque copy: red hair, green skin, blue lips + brows.
            view = bpy.data.images.new("mask_view", MASK_SIZE, MASK_SIZE, alpha=True)
            shown = np.stack([mask_rgba[..., 0], mask_rgba[..., 1] * 0.6, np.maximum(mask_rgba[..., 2], mask_rgba[..., 3]), np.ones_like(mask_rgba[..., 0])], axis=-1)
            view.pixels[:] = shown.astype(np.float32).ravel()
            for n in nodes:
                if n.type == 'TEX_IMAGE':
                    n.image = view
        for view, (cz, scale) in {"full": (0.95, 2.0), "face": (1.70, 0.30)}.items():
            cam_obj.location = (L["nose"].x if view == "face" else 0, -3, cz)
            cam.ortho_scale = scale
            scene.render.filepath = os.path.join(PREVIEW, "%s_%s.png" % (label, view))
            bpy.ops.render.render(write_still=True)
