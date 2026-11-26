"""
Drapes an authored garment on Aether's scan with Blender's cloth solver and exports it for the app (`.pgar`).

This is how real-time character artists make clothes that read as clothes: the garment starts as loose panels around
the body, then gravity and a cloth simulation settle it -- it hangs off the shoulders, folds at the elbows, gathers
into tight rib bands at the cuffs and hem, and falls straight from the bust instead of shrink-wrapping the body. The
app's procedural shells cannot do that; an authored, draped mesh can, and `AuthoredGarments` (core) wraps it onto
whatever body a style reshapes her into.

Run inside Blender (Python console, or over the MCP socket):

    import sys; sys.path.insert(0, r"F:/AndroidStudioProjects/Prism/tools/aether")
    import drape_garment as d; d.build("cable_knit_sweater")   # sets up the scene and the cloth
    d.simulate(0, 60)                                          # steps the solver (can be called in chunks)
    d.export("cable_knit_sweater")                             # writes app/src/main/assets/3dmodels/aether_garments/<cut>.pgar

Panels are built in the app's space (see blender_scan) and converted to Blender's on the way in and out.
The work happens in its own scene, "Aether_Garment"; the window's scene is left alone.

## .pgar (little endian)
    "PGAR", u32 version (2), u32 vertexCount, u32 indexCount,
    vertexCount x (position 3, normal 3, pattern 2 (metres around, metres up), edge 1 (0 at an edge, 1 inside 15 mm),
                   panel 1 (0 the body, ScanBody.ARM_L / ARM_R a sleeve on that arm)),
    indexCount x u32
"""
import heapq
import math
import os
import struct
import sys

import bmesh
import bpy
import numpy as np
from mathutils import Vector
from mathutils.geometry import convex_hull_2d

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import blender_scan as bs  # noqa: E402

OUT_DIR = os.path.join(bs.ROOT, "app", "src", "main", "assets", "3dmodels", "aether_garments")
SCENE = "Aether_Garment"

# The cuts this tool knows. Heights on the torso are fractions of pelvis (0) to neck (1), as in GarmentSpec.
CUTS = {
    # The cable-knit: oversized, a crew neck, hip-length, sleeves to the wrist with the excess bunched above the cuff.
    "cable_knit_sweater": dict(hem=-0.12, neck_drop=0.035, sleeve=0.86, ease=0.042, sleeve_ease=0.03, rib=0.05,
                               cuff_rib=0.06, neck_rib=0.022, bending=15.0, mass=0.5, thickness=0.0045),
    "crewneck_sweater": dict(hem=-0.06, neck_drop=0.03, sleeve=0.84, ease=0.026, sleeve_ease=0.02, rib=0.045,
                             cuff_rib=0.055, neck_rib=0.02, bending=0.6, mass=0.35, thickness=0.0035),
}

SPACING = 0.008   # metres between cloth vertices
TORSO_SEGMENTS = 144
SLEEVE_SEGMENTS = 44


# ── Geometry helpers ─────────────────────────────────────────────────────────

def ring_radii(points2d, segments):
    """Ray-casts the 2D convex hull of [points2d] from its centroid: one radius per angle, and the centre."""
    pts = [Vector((float(x), float(y))) for x, y in points2d]
    hull = [pts[i] for i in convex_hull_2d(pts)]
    c = sum(hull, Vector((0.0, 0.0))) / len(hull)
    radii = np.zeros(segments)
    for k in range(segments):
        a = 2 * math.pi * k / segments
        d = Vector((math.cos(a), math.sin(a)))
        best = 0.0
        for i in range(len(hull)):
            p, q = hull[i] - c, hull[(i + 1) % len(hull)] - c
            e = q - p
            den = d.x * e.y - d.y * e.x
            if abs(den) < 1e-12:
                continue
            t = (p.x * e.y - p.y * e.x) / den
            s = (p.x * d.y - p.y * d.x) / den
            if t > 0 and -1e-6 <= s <= 1 + 1e-6:
                best = max(best, t)
        radii[k] = best
    return np.array([c.x, c.y]), radii


def smooth_rows(rows, passes=2, around=True):
    """Smooths along the panel (rows) -- and around each ring when [around] -- keeping the ends' values."""
    rows = np.array(rows, float)
    for _ in range(passes):
        rows[1:-1] = 0.25 * rows[:-2] + 0.5 * rows[1:-1] + 0.25 * rows[2:]
        if around:
            rows = 0.5 * rows + 0.25 * (np.roll(rows, 1, 1) + np.roll(rows, -1, 1))
    return rows


def grid_faces(rings, segments, offset=0):
    faces = []
    for r in range(rings - 1):
        for k in range(segments):
            a = offset + r * segments + k
            b = offset + r * segments + (k + 1) % segments
            faces.append((a, b, b + segments, a + segments))
    return faces


def clear_body(scan, verts, parts, gap):
    """Moves every vertex that is inside [parts] of her body, or nearer than [gap] to it, out along the skin's normal
    to [gap] -- cloth that starts inside a collider stays stuck there."""
    from mathutils.kdtree import KDTree
    keep = np.isin(scan.parts, parts)
    P, N = scan.positions[keep], scan.normals[keep]
    kd = KDTree(len(P))
    for i, p in enumerate(P):
        kd.insert(p, i)
    kd.balance()
    out = verts.copy()
    for i, v in enumerate(out):
        hits = kd.find_n(v, 8)
        if not hits:
            continue
        idx = [h[1] for h in hits]
        p = P[idx].mean(0)
        n = N[idx].mean(0); n /= max(np.linalg.norm(n), 1e-9)
        h = float(np.dot(v - p, n))
        if h < gap:
            out[i] = v + n * (gap - h)
    return out


# ── Panels ───────────────────────────────────────────────────────────────────

def neckline(scan, cut):
    """The crew neckline: a ring around the base of her neck, tilted the way a neck is -- low at the throat (the
    jugular notch, level with the shoulder points), high at the nape. Measured off the scan: the neck's front and
    back surfaces at those heights, and its width. Returns (centre x, centre z, half-width, half-depth, y front,
    y back)."""
    P = scan.positions
    neck = scan.lm("neck")
    y_back = neck[1] - cut.get("neck_drop_back", 0.0)
    y_front = 0.5 * (scan.lm("shoulder_l")[1] + scan.lm("shoulder_r")[1]) + cut.get("neck_front", 0.01)

    def surface(y):
        sl = P[(np.abs(P[:, 1] - y) < 0.003) & (np.abs(P[:, 0] - neck[0]) < 0.2)]
        return sl, sl[np.abs(sl[:, 0] - neck[0]) < 0.008][:, 2]

    _, zf = surface(y_front)
    _, zb = surface(y_back)
    front_z, back_z = zf.max(), zb.min()
    # The neck's width, from the narrowest section between the two heights near its axis.
    zc = 0.5 * (front_z + back_z)
    sl, _ = surface(0.5 * (y_front + y_back))
    side = sl[(np.abs(sl[:, 2] - zc) < 0.012) & (np.abs(sl[:, 0] - neck[0]) < 0.09)]
    half_w = 0.5 * (side[:, 0].max() - side[:, 0].min()) if len(side) > 4 else 0.06
    return neck[0], zc, half_w, 0.5 * (front_z - back_z), y_front, y_back


def torso_panel(scan, cut):
    """The body of the garment, from the hem to the neckband.

    Below the shoulders each ring is her torso's convex section plus ease (a sweater bridges every hollow -- between
    the breasts, the small of the back). Above them is the yoke: rows rising from the shoulder line to the neckline,
    which is tilted like a real neck (low at the throat, high at the nape), so the shoulders slope the way a shoulder
    seam does."""
    P = scan.positions
    torso = P[scan.parts == bs.TORSO]
    pelvis_y, neck_y = scan.lm("pelvis")[1], scan.lm("neck")[1]
    span = neck_y - pelvis_y
    hem_y = pelvis_y + cut["hem"] * span
    y_sh = 0.5 * (scan.lm("shoulder_l")[1] + scan.lm("shoulder_r")[1]) - 0.03
    n_body = int((y_sh - hem_y) / SPACING) + 1
    ys = np.linspace(hem_y, y_sh, n_body)
    centres, radii = [], []
    # A drop shoulder: from the armpits up, the body panel takes in the tops of the arms too, so its shoulder line runs
    # out over the deltoid and the sleeve starts beneath it -- the seam of every knitted sweater, and what keeps a
    # sleeve's top edge out of sight.
    arms = P[np.isin(scan.parts, [bs.ARM_L, bs.ARM_R]) & (scan.limb_t < 0.35)]
    y_pit = 0.5 * (scan.lm("shoulder_l")[1] + scan.lm("shoulder_r")[1]) - cut.get("armhole", 0.085)
    for y in ys:
        # Below the crotch the torso label stops; the hips' widest section (legs included) holds the hem out.
        src = torso if y > pelvis_y - 0.02 else P[(scan.parts == bs.TORSO) | (scan.parts == bs.LEG_L) | (scan.parts == bs.LEG_R)]
        slab = src[np.abs(src[:, 1] - y) < 0.02]
        c, r = ring_radii(slab[:, [0, 2]], TORSO_SEGMENTS)
        w = float(np.clip((y - y_pit) / 0.05, 0, 1))
        if w > 0:
            both = np.concatenate([slab, arms[np.abs(arms[:, 1] - y) < 0.02]])
            c2, r2 = ring_radii(both[:, [0, 2]], TORSO_SEGMENTS)
            w = w * w * (3 - 2 * w)
            c, r = c * (1 - w) + c2 * w, r * (1 - w) + r2 * w
        centres.append(c); radii.append(r)
    # Smooth, but not inside the hull: a smoothed-off bust apex lets the skin print through the knit. Dilating first
    # (each radius the largest of its neighbours) and then blurring stays over the hull without its slice-to-slice
    # noise, which would otherwise be knitted into the cloth's rest shape as ridges.
    raw = np.array(radii)
    dil = raw.copy()
    for dr in range(-4, 5):
        for da in range(-3, 4):
            dil = np.maximum(dil, np.roll(np.roll(raw, dr, 0), da, 1))
    dil[:4] = raw[:4].max(0); dil[-4:] = np.maximum(dil[-4:], raw[-4:])
    radii = smooth_rows(dil, 25) + cut["ease"]
    centres = smooth_rows(np.array(centres), 30, around=False)
    # The hips' section is narrower than the drape wants: below the waist the hem falls straight, never tucking in.
    waist_i = int(np.searchsorted(ys, scan.lm("waist")[1]))
    for i in range(waist_i - 1, -1, -1):
        radii[i] = np.maximum(radii[i], radii[i + 1] * 0.985)

    angles = 2 * np.pi * np.arange(TORSO_SEGMENTS) / TORSO_SEGMENTS
    ca, sa = np.cos(angles), np.sin(angles)   # angle pi/2 is +z, her front
    rows = [np.stack([centres[i][0] + radii[i] * ca, np.full(TORSO_SEGMENTS, y), centres[i][1] + radii[i] * sa], 1)
            for i, y in enumerate(ys)]
    # The yoke, up to the neckline ellipse (plus the band's ease), its height following the tilt.
    nx, nz, hw, hd, y_front, y_back = neckline(scan, cut)
    ease = cut.get("neck_ease", 0.012)
    neck_ring = np.stack([nx + (hw + ease) * ca, 0.5 * (y_front + y_back) + 0.5 * (y_front - y_back) * sa, nz + (hd + ease) * sa], 1)
    shoulder_ring = rows[-1]
    n_yoke = max(4, int(np.max(np.linalg.norm(neck_ring - shoulder_ring, axis=1)) / SPACING))
    for j in range(1, n_yoke + 1):
        s = j / n_yoke
        w = s ** 0.8
        ring = shoulder_ring * (1 - w) + neck_ring * w
        ring[:, 1] = shoulder_ring[:, 1] * (1 - s) + neck_ring[:, 1] * s
        rows.append(ring)
    verts = clear_body(scan, np.concatenate(rows), [bs.TORSO, bs.HEAD], cut.get("clear", 0.01))
    rows = [verts[i * TORSO_SEGMENTS:(i + 1) * TORSO_SEGMENTS] for i in range(len(rows))]
    n_rings = len(rows)
    # Pattern: metres around (arc length from the front centre) and metres up.
    pattern = []
    front = TORSO_SEGMENTS // 4
    for ring in rows:
        seg = np.linalg.norm(np.roll(ring, -1, 0) - ring, axis=1)
        arc = np.concatenate([[0], np.cumsum(seg)[:-1]])
        arc = arc - arc[front]
        total = seg.sum()
        arc = (arc + total / 2) % total - total / 2
        pattern += [(arc[k], ring[k][1]) for k in range(TORSO_SEGMENTS)]
    # Rib bands: the neckband grips; the hem's rib only draws in a little, so the body hangs straight to it.
    neck_rows = max(2, int(round(cut["neck_rib"] / SPACING)))
    row_rib = np.zeros(n_rings)
    row_rib[n_rings - neck_rows:] = cut.get("neck_grip", 0.45)
    row_rib[: max(1, int(round(cut["rib"] / SPACING)))] = cut.get("hem_grip", 0.4)
    rib = np.repeat(row_rib, TORSO_SEGMENTS)
    neck = np.repeat((np.arange(n_rings) >= n_rings - neck_rows).astype(float), TORSO_SEGMENTS)
    return verts, grid_faces(n_rings, TORSO_SEGMENTS), np.array(pattern), rib, neck, n_rings


def sleeve_panel(scan, cut, side):
    """A sleeve along the arm's polyline (shoulder, elbow, wrist, on towards the fingertips), each ring the arm's
    convex section plus ease. A drop shoulder: it starts a little up and in from the shoulder point, over the body
    panel. Longer than the arm, so the excess bunches above a cuff that grips the wrist."""
    part = bs.ARM_L if side == "l" else bs.ARM_R
    arm = scan.positions[scan.parts == part]
    sh, el, wr, ft = (scan.lm(f"{n}_{side}") for n in ("shoulder", "elbow", "wrist", "fingertip"))
    out = np.sign(sh[0] - scan.lm("neck")[0])
    # Under the body panel's drop shoulder: the sleeve begins down the upper arm, its top tucked inside the yoke.
    start = sh + (el - sh) / np.linalg.norm(el - sh) * cut.get("sleeve_drop", 0.06)
    path = [start, el, wr, ft]
    seglen = [np.linalg.norm(path[i + 1] - path[i]) for i in range(3)]
    total = sum(seglen)
    length = cut["sleeve"] * np.linalg.norm(ft - sh) - cut.get("sleeve_drop", 0.06)
    n_rings = int(length / SPACING) + 1

    def at(s):
        for i in range(3):
            if s <= seglen[i] or i == 2:
                t = s / seglen[i]
                return path[i] + (path[i + 1] - path[i]) * t, (path[i + 1] - path[i]) / seglen[i]
            s -= seglen[i]

    rows, centres, frames = [], [], []
    for r in range(n_rings):
        s = min(length, total) * r / (n_rings - 1)
        c, axis = at(s)
        # Rings perpendicular to the arm; frame u points out from the body, w forward.
        u = np.cross(axis, [0, 0, 1.0]); u /= np.linalg.norm(u)
        if np.dot(u, [out, 0, 0]) < 0:
            u = -u
        w = np.cross(u, axis); w /= np.linalg.norm(w)
        d = arm - c
        slab = arm[np.abs(d @ axis) < 0.02]
        if len(slab) < 8:
            slab = arm[np.argsort(np.linalg.norm(d, axis=1))[:40]]
        q = np.stack([(slab - c) @ u, (slab - c) @ w], 1)
        cc, rad = ring_radii(q, SLEEVE_SEGMENTS)
        rows.append(rad); centres.append(c + u * cc[0] + w * cc[1]); frames.append((u, w))
    rows = smooth_rows(rows, 30)
    centres = list(smooth_rows(np.array(centres), 10, around=False))
    taper = np.linspace(1.0, 0.7, n_rings)[:, None]  # ease: roomy at the shoulder, less at the forearm
    rows = rows + cut["sleeve_ease"] * taper
    # The cap: the top rings ease in onto the shoulder, so the seam lies flat instead of standing up.
    rows[:4] -= cut["sleeve_ease"] * np.array([0.5, 0.3, 0.15, 0.05])[:, None]
    verts, pattern = [], []
    along = 0.0
    for r in range(n_rings):
        if r:
            along += np.linalg.norm(centres[r] - centres[r - 1])
        u, w = frames[r]
        ring = []
        for k in range(SLEEVE_SEGMENTS):
            a = 2 * math.pi * k / SLEEVE_SEGMENTS
            p = centres[r] + rows[r][k] * (math.cos(a) * u + math.sin(a) * w)
            ring.append(p)
        ring = np.array(ring)
        seg = np.linalg.norm(np.roll(ring, -1, 0) - ring, axis=1)
        arc = np.concatenate([[0], np.cumsum(seg)[:-1]])
        for k in range(SLEEVE_SEGMENTS):
            verts.append(ring[k]); pattern.append((arc[k], start[1] - along))
    s_of = np.repeat(np.arange(n_rings) * SPACING, SLEEVE_SEGMENTS)
    rib = (s_of > (n_rings - 1) * SPACING - cut["cuff_rib"]).astype(float)
    pin = np.repeat((np.arange(n_rings) < 1).astype(float), SLEEVE_SEGMENTS)
    return np.array(verts), grid_faces(n_rings, SLEEVE_SEGMENTS), np.array(pattern), rib, pin


# ── Scene ────────────────────────────────────────────────────────────────────

def _scene():
    sc = bpy.data.scenes.get(SCENE) or bpy.data.scenes.new(SCENE)
    sc.frame_start, sc.frame_end = 1, 90
    sc.render.fps = 24
    sc.gravity = (0, 0, -9.81)
    return sc


def _mesh_object(sc, name, verts_app, faces, coll=None):
    old = bpy.data.objects.get(name)
    if old:
        bpy.data.objects.remove(old, do_unlink=True)
    me = bpy.data.meshes.new(name)
    me.from_pydata([tuple(v) for v in bs.to_blender(verts_app)], [], faces)
    me.update()
    me.polygons.foreach_set("use_smooth", [True] * len(me.polygons))
    if coll is None:
        # Panels: faces outward, so the exported cloth and its thickness face the right way.
        bm = bmesh.new(); bm.from_mesh(me)
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        bm.to_mesh(me); bm.free()
    ob = bpy.data.objects.new(name, me)
    (coll or sc.collection).objects.link(ob)
    return ob


def _collision_body(sc, scan, name, parts, ratio, extra=None):
    """A decimated piece of her body as a collider: only [parts] (plus the vertices [extra] marks), so a panel
    collides with the body it lies on."""
    keep = np.isin(scan.parts, parts)
    if extra is not None:
        keep |= extra
    tri = scan.triangles[keep[scan.triangles].all(1)]
    used = np.unique(tri)
    remap = -np.ones(len(scan.positions), np.int64); remap[used] = np.arange(len(used))
    coll = bpy.data.collections.get(name) or bpy.data.collections.new(name)
    if coll.name not in sc.collection.children:
        sc.collection.children.link(coll)
    ob = _mesh_object(sc, "COL_" + name, scan.positions[used], remap[tri].tolist(), coll)
    dec = ob.modifiers.new("Decimate", "DECIMATE"); dec.ratio = ratio
    ob.modifiers.new("Collision", "COLLISION")
    ob.collision.thickness_outer = 0.003
    ob.collision.cloth_friction = 6.0
    ob.hide_render = True
    return ob, coll


def _cloth(ob, cut, coll, rib, pin=None, neck=None):
    vg = ob.vertex_groups.new(name="rib")
    for i, w in enumerate(rib):
        if w > 0:
            vg.add([i], float(w), "REPLACE")
    m = ob.modifiers.new("Cloth", "CLOTH")
    s = m.settings
    s.quality = 8
    s.mass = cut["mass"]
    s.air_damping = 1.5
    s.tension_stiffness = s.compression_stiffness = 12.0
    s.shear_stiffness = 6.0
    s.bending_stiffness = cut["bending"]
    s.tension_damping = s.compression_damping = 5.0
    s.bending_damping = 0.6
    # Rib bands knit tighter: they shrink and grip (cuffs on the wrist, the hem on the hips, the band at the neck).
    s.shrink_min = 0.0
    s.shrink_max = cut.get("rib_shrink", 0.3)
    s.vertex_group_shrink = "rib"
    if pin is not None:
        pg = ob.vertex_groups.new(name="pin")
        for i, w in enumerate(pin):
            if w > 0:
                pg.add([i], float(w), "REPLACE")
        s.vertex_group_mass = "pin"
    c = m.collision_settings
    c.collection = coll
    c.distance_min = 0.004
    c.use_self_collision = True
    c.self_distance_min = 0.003
    c.self_friction = 5.0
    c.collision_quality = 3
    m.point_cache.frame_start, m.point_cache.frame_end = 1, 200
    return m


STATE = {}


def build(cut_name):
    cut = CUTS[cut_name]
    sc = _scene()
    scan = bs.Scan()
    STATE.update(cut=cut_name, scan=scan)
    # The body panel lies on her torso -- and on the caps of her shoulders, which its drop shoulder hangs from.
    y_pit = 0.5 * (scan.lm("shoulder_l")[1] + scan.lm("shoulder_r")[1]) - cut.get("armhole", 0.085)
    caps = np.isin(scan.parts, [bs.ARM_L, bs.ARM_R]) & (scan.limb_t < 0.22) & (scan.positions[:, 1] > y_pit + 0.035)
    body_ob, body_coll = _collision_body(sc, scan, "Body_NoArms", [bs.TORSO, bs.HEAD, bs.LEG_L, bs.LEG_R], 0.12, extra=caps)
    arms_ob, arms_coll = _collision_body(sc, scan, "Body_Arms", [bs.ARM_L, bs.ARM_R], 0.25)
    v, f, pat, rib, neck, rings = torso_panel(scan, cut)
    torso = _mesh_object(sc, "GAR_Torso", v, f)
    _cloth(torso, cut, body_coll, rib)
    STATE["pattern"] = {"GAR_Torso": pat}
    STATE["panel"] = {"GAR_Torso": 0}
    for side in ("l", "r"):
        v, f, pat, rib, pin = sleeve_panel(scan, cut, side)
        ob = _mesh_object(sc, f"GAR_Sleeve_{side}", v, f)
        _cloth(ob, cut, arms_coll, rib, pin=pin)
        STATE["pattern"][ob.name] = pat
        STATE["panel"][ob.name] = bs.ARM_L if side == "l" else bs.ARM_R
    sc.frame_set(1)
    print("built", cut_name, {n: len(bpy.data.objects[n].data.vertices) for n in STATE["pattern"]})


def simulate(start, end):
    sc = bpy.data.scenes[SCENE]
    for fr in range(max(1, start), end + 1):
        sc.frame_set(fr)
    print("at frame", sc.frame_current)


def _edge_distance(nv, faces):
    """Geodesic distance (over the mesh's edges) from every vertex to the nearest boundary edge."""
    edges = {}
    for f in faces:
        for i in range(len(f)):
            a, b = f[i], f[(i + 1) % len(f)]
            k = (min(a, b), max(a, b))
            edges[k] = edges.get(k, 0) + 1
    return [k for k, n in edges.items() if n == 1], edges


def export(cut_name):
    """Evaluates the draped panels, gives the cloth its thickness (a turned edge you can see at every opening), and
    writes the .pgar in app space."""
    sc = bpy.data.scenes[SCENE]
    cut = CUTS[cut_name]
    dg = bpy.context.evaluated_depsgraph_get()
    # The seam: where a sleeve's top runs under the body panel's drop shoulder it must stay under it. Each simulated
    # alone, the two cross there; a sleeve vertex near the panel and not inside it is tucked just under its surface.
    from mathutils.bvhtree import BVHTree
    torso_ev = bpy.data.objects["GAR_Torso"].evaluated_get(dg)
    tm = torso_ev.to_mesh()
    tw = bpy.data.objects["GAR_Torso"].matrix_world
    bvh = BVHTree.FromPolygons([tw @ v.co for v in tm.vertices], [tuple(p.vertices) for p in tm.polygons])
    torso_ev.to_mesh_clear()
    # Her arms: the panel only hides a sleeve where the panel itself is outside the arm.
    arms = bpy.data.objects["COL_Body_Arms"]
    am = arms.data
    arm_bvh = BVHTree.FromPolygons([arms.matrix_world @ v.co for v in am.vertices], [tuple(p.vertices) for p in am.polygons])
    all_p, all_pat, all_tri, all_edge, all_panel = [], [], [], [], []
    base = 0
    for name, pat in STATE["pattern"].items():
        ob = bpy.data.objects[name]
        ev = ob.evaluated_get(dg)
        me = ev.to_mesh()
        co = np.array([ob.matrix_world @ v.co for v in me.vertices])
        quads = [tuple(p.vertices) for p in me.polygons]
        ev.to_mesh_clear()
        if name != "GAR_Torso":
            tucked = 0
            along = pat[0, 1] - pat[:, 1]   # metres down the sleeve from its top
            for i in range(len(co)):
                if along[i] > 0.12:
                    continue
                loc, nrm, _, dist = bvh.find_nearest(Vector(co[i]))
                if loc is None or dist > 0.035:
                    continue
                # The panel's normals face out; above its surface, or within a few millimetres under it, goes under.
                h = (Vector(co[i]) - loc).dot(nrm)
                aloc, anrm, _, _ = arm_bvh.find_nearest(loc)
                covers = aloc is None or (loc - aloc).dot(anrm) > 0.008
                if h > -0.005 and covers:
                    co[i] = np.array(loc - nrm * 0.005)
                    tucked += 1
            print(name, "tucked", tucked)
            # The sleeve head: simulated alone, it bunches where it meets the yoke. Relaxed there (a few Laplacian
            # passes over its top 14 cm, the opening's edge left where it is), it sits smooth under the drop shoulder.
            nbr = [set() for _ in range(len(co))]
            for f in quads:
                for k in range(len(f)):
                    nbr[f[k]].add(f[(k + 1) % len(f)]); nbr[f[k]].add(f[k - 1])
            edge_count = {}
            for f in quads:
                for k in range(len(f)):
                    key = (min(f[k], f[(k + 1) % len(f)]), max(f[k], f[(k + 1) % len(f)]))
                    edge_count[key] = edge_count.get(key, 0) + 1
            rim = {v for key, c in edge_count.items() if c == 1 for v in key}
            head = [i for i in range(len(co)) if along[i] < 0.14 and i not in rim]
            for _ in range(6):
                nxt = co.copy()
                for i in head:
                    w = 0.5 * (1.0 - along[i] / 0.14)
                    nxt[i] = co[i] * (1 - w) + co[list(nbr[i])].mean(0) * w
                co = nxt
        p_app = bs.to_app(co)
        n = len(p_app)
        boundary, edges = _edge_distance(n, quads)
        adj = [[] for _ in range(n)]
        for (a, b) in edges:
            d = float(np.linalg.norm(p_app[a] - p_app[b]))
            adj[a].append((b, d)); adj[b].append((a, d))
        dist = np.full(n, np.inf)
        heap = []
        for a, b in boundary:
            for v in (a, b):
                if dist[v] > 0:
                    dist[v] = 0.0; heapq.heappush(heap, (0.0, v))
        while heap:
            d, v = heapq.heappop(heap)
            if d > dist[v] or d > 0.03:
                continue
            for u, w in adj[v]:
                if d + w < dist[u]:
                    dist[u] = d + w; heapq.heappush(heap, (d + w, u))
        edge = np.clip(dist / 0.015, 0, 1)
        # Thickness: the inner face of the cloth, the outer one pushed in along the normal, joined at the openings.
        normals = _vertex_normals(p_app, quads)
        inner = p_app - normals * cut["thickness"]
        tris = []
        for a, b, c, d in quads:
            tris += [(a, b, c), (a, c, d)]
        tris = np.array(tris)
        outer_tris = tris
        inner_tris = tris[:, ::-1] + n
        rim = []
        for a, b in boundary:
            # Orient the rim like the face that owns the boundary edge.
            rim += [(a, b, b + n), (a, b + n, a + n)]
        rim = np.array(rim) if rim else np.zeros((0, 3), int)
        verts = np.concatenate([p_app, inner])
        all_p.append(verts)
        all_pat.append(np.concatenate([pat, pat]))
        all_edge.append(np.concatenate([edge, edge]))
        all_panel.append(np.full(2 * n, float(STATE["panel"][name])))
        all_tri.append(np.concatenate([outer_tris, inner_tris, rim]) + base)
        base += 2 * n
    P = np.concatenate(all_p); PAT = np.concatenate(all_pat); E = np.concatenate(all_edge); T = np.concatenate(all_tri)
    N = _vertex_normals(P, [tuple(t) for t in T])
    os.makedirs(OUT_DIR, exist_ok=True)
    path = os.path.join(OUT_DIR, cut_name + ".pgar")
    PAN = np.concatenate(all_panel)
    data = np.concatenate([P, N, PAT, E[:, None], PAN[:, None]], 1).astype("<f4")
    with open(path, "wb") as fh:
        fh.write(b"PGAR" + struct.pack("<3I", 2, len(P), T.size))
        fh.write(data.tobytes())
        fh.write(T.astype("<u4").tobytes())
    print("wrote", path, len(P), "vertices", len(T), "triangles")


def _vertex_normals(p, faces):
    n = np.zeros_like(p)
    for f in faces:
        f = list(f)
        for i in range(1, len(f) - 1):
            a, b, c = f[0], f[i], f[i + 1]
            fn = np.cross(p[b] - p[a], p[c] - p[a])
            n[a] += fn; n[b] += fn; n[c] += fn
    ln = np.linalg.norm(n, axis=1, keepdims=True)
    return n / np.maximum(ln, 1e-12)
