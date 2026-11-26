"""
Drapes every garment cut in Aether's wardrobe with Blender's cloth solver, headless, and writes the app's `.pgar` files.

    blender -b --factory-startup --python tools/aether/drape_all.py -- --manifest DIR/manifest.json [--worker K --workers N] [--only CUT]

The manifest comes from `AetherGarmentShellExportTest` (AETHER_SHELL_EXPORT=DIR): every cut in the catalogue with the
numbers that define it. Each cut is then made the way a cloth artist makes a garment for a character:

  * its pattern pieces are cut and laid around the unshaped scan (panels.py): a body panel with its neckline, straps,
    armholes, open front or slit; sleeves; trouser legs. Each piece already has the cut's ease;
  * it is held where real clothes are held -- a waistband, a strapless or off-the-shoulder edge, a sleeve's or trouser
    leg's top -- and rib bands (a knit's neck, hem and cuffs) shrink to grip;
  * gravity drops it onto her with the fabric's own weight, stretch and stiffness (denim stands, satin pours, knits
    sag) against her body -- the body panel against her torso, head and legs, sleeves against her arms, trouser legs
    against her legs (they hang millimetres from her sides, nearer than any garment's ease) -- self-colliding when
    there is cloth enough to fold onto itself;
  * the tops of sleeves and trouser legs are tucked under the body panel at the seam, and it is written quantised and
    compressed (`.pgar` v3 below). The app gives the cloth its thickness when it loads it.

Skin-tight cuts (bras, underwear, swimwear, leggings, bodysuits...) are not draped: their fitted shells are already what
a tight garment does. Workers split the catalogue (entry i to worker i % N) so several Blender processes run side by
side; a cut whose file already exists is skipped, so a run resumes, and hand-made drapes (drape_garment.py) are kept.

## .pgar v3 (little endian)
    "PGAR", u32 3, u32 vertexCount, u32 triangleCount, f32 thickness, then a zlib stream of:
    f32 min[3], f32 max[3], f32 patternMin[2], f32 patternMax[2],
    vertexCount x (u16 position[3], u16 pattern[2], u8 edge (0..1 x 255), i8 arm (arm coordinate x 60)),
    triangleCount x u16[3]
"""
import argparse
import heapq
import json
import os
import struct
import sys
import time
import zlib

import bmesh
import bpy
import numpy as np
from mathutils import Vector
from mathutils.bvhtree import BVHTree

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import blender_scan as bs  # noqa: E402
import panels as pn  # noqa: E402

OUT_DIR = os.path.join(bs.ROOT, "app", "src", "main", "assets", "3dmodels", "aether_garments")

# Fabric by weave: Blender cloth (mass per vertex at ~1 cm, tension, bending) and the cloth's thickness in metres.
WEAVES = {
    "PLAIN": (0.25, 15, 0.6, 0.0012), "TWILL": (0.3, 20, 1.5, 0.0015), "DENIM": (0.45, 40, 8.0, 0.0022),
    "SATIN": (0.15, 10, 0.05, 0.0008), "JERSEY": (0.22, 8, 0.3, 0.0012), "RIB": (0.25, 8, 0.6, 0.0016),
    "CABLE": (0.45, 12, 8.0, 0.0045), "KNIT": (0.4, 10, 5.0, 0.0035), "MESH": (0.12, 8, 0.1, 0.0008),
    "LACE": (0.12, 8, 0.1, 0.0008), "EYELET": (0.18, 12, 0.3, 0.001), "SEQUIN": (0.45, 15, 1.0, 0.0018),
    "LEATHER": (0.6, 60, 20.0, 0.0018), "VELVET": (0.35, 12, 1.5, 0.0022),
}
FRAMES = 30


def colliders(scene, scan):
    """Her body in three colliders, each decimated: what the body panel lies on (torso, head, legs, and the caps of the
    shoulders a drop shoulder hangs from), her arms, and her legs."""
    shoulder_y = 0.5 * (scan.lm("shoulder_l")[1] + scan.lm("shoulder_r")[1])
    caps = np.isin(scan.parts, [bs.ARM_L, bs.ARM_R]) & (scan.limb_t < 0.22) & (scan.positions[:, 1] > shoulder_y - 0.05)
    sets = {
        "body": np.isin(scan.parts, [bs.TORSO, bs.HEAD, bs.LEG_L, bs.LEG_R]) | caps,
        "arms": np.isin(scan.parts, [bs.ARM_L, bs.ARM_R]),
        "legs": np.isin(scan.parts, [bs.LEG_L, bs.LEG_R]),
    }
    out = {}
    for name, keep in sets.items():
        tri = scan.triangles[keep[scan.triangles].all(1)]
        used = np.unique(tri)
        remap = -np.ones(len(scan.positions), np.int64); remap[used] = np.arange(len(used))
        me = bpy.data.meshes.new("COL_" + name)
        me.from_pydata([tuple(p) for p in bs.to_blender(scan.positions[used])], [], remap[tri].tolist())
        me.update()
        ob = bpy.data.objects.new("COL_" + name, me)
        coll = bpy.data.collections.new("Collide_" + name)
        scene.collection.children.link(coll)
        coll.objects.link(ob)
        ob.modifiers.new("Decimate", "DECIMATE").ratio = 0.12
        ob.modifiers.new("Collision", "COLLISION")
        ob.collision.thickness_outer = 0.002
        ob.collision.cloth_friction = 5.0
        out[name] = (ob, coll)
    return out


def panel_object(scene, p):
    me = bpy.data.meshes.new(p.name)
    me.from_pydata([tuple(v) for v in bs.to_blender(p.verts)], [], p.faces)
    me.update()
    bm = bmesh.new(); bm.from_mesh(me)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    bm.to_mesh(me); bm.free()
    me.polygons.foreach_set("use_smooth", [True] * len(me.polygons))
    ob = bpy.data.objects.new(p.name, me)
    scene.collection.objects.link(ob)
    return ob


def cloth(ob, p, e, coll):
    mass, tension, bending, _ = WEAVES.get(e["weave"], WEAVES["PLAIN"])
    for gname, vals in (("rib", p.rib), ("pin", p.pin)):
        g = ob.vertex_groups.new(name=gname)
        for i, w in enumerate(vals):
            if w > 0:
                g.add([i], float(w), "REPLACE")
    m = ob.modifiers.new("Cloth", "CLOTH")
    s = m.settings
    s.quality = 6
    s.mass = mass
    s.air_damping = 1.5
    s.tension_stiffness = s.compression_stiffness = tension
    s.shear_stiffness = tension * 0.4
    s.bending_stiffness = bending
    s.tension_damping = s.compression_damping = 5.0
    s.shrink_min = 0.0
    s.shrink_max = 0.3
    s.vertex_group_shrink = "rib"
    s.vertex_group_mass = "pin"
    c = m.collision_settings
    c.collection = coll
    c.distance_min = 0.003
    c.collision_quality = 2
    c.use_self_collision = e["fit"] > 0.01
    c.self_distance_min = 0.002
    m.point_cache.frame_start, m.point_cache.frame_end = 1, FRAMES + 1


def evaluated(ob):
    ev = ob.evaluated_get(bpy.context.evaluated_depsgraph_get())
    me = ev.to_mesh()
    co = np.zeros(len(me.vertices) * 3); me.vertices.foreach_get("co", co)
    ev.to_mesh_clear()
    return co.reshape(-1, 3)


def tuck(limb_co, body_co, body_faces, limb_col, reach=0.12):
    """Where a sleeve's or trouser leg's top runs under the body panel it stays under it: within [reach] of the limb's
    top, a vertex near the body panel and not inside it is moved just under the panel's surface -- but only where the
    panel itself is outside the limb (so it really hides it)."""
    bvh = BVHTree.FromPolygons([tuple(v) for v in body_co], body_faces)
    lm = limb_col.data
    lbvh = BVHTree.FromPolygons([limb_col.matrix_world @ v.co for v in lm.vertices], [tuple(f.vertices) for f in lm.polygons])
    top = limb_co[:, 2].max()
    out = limb_co.copy()
    for i, v in enumerate(limb_co):
        if top - v[2] > reach:
            continue
        loc, nrm, _, dist = bvh.find_nearest(Vector(v))
        if loc is None or dist > 0.035:
            continue
        if (Vector(v) - loc).dot(nrm) > -0.005:
            aloc, anrm, _, _ = lbvh.find_nearest(loc)
            if aloc is None or (loc - aloc).dot(anrm) > 0.008:
                out[i] = np.array(loc - nrm * 0.005)
    return out


def drape(e, scene, scan, cols):
    ps = pn.panels_for(scan, e)
    obs = []
    for p in ps:
        ob = panel_object(scene, p)
        cloth(ob, p, e, cols[p.collide][1])
        obs.append(ob)
    for f in range(1, FRAMES + 1):
        scene.frame_set(f)
    cos = [evaluated(ob) for ob in obs]
    body_co, body_faces = cos[0], [tuple(f.vertices) for f in obs[0].data.polygons]
    pos, pat, ext, tri = [], [], [], []
    base = 0
    for p, ob, co in zip(ps, obs, cos):
        if p.tuck:
            co = tuck(co, body_co, body_faces, cols[p.collide][0])
        faces = [tuple(f.vertices) for f in ob.data.polygons]
        t = []
        for f in faces:
            for k in range(1, len(f) - 1):
                t.append((f[0], f[k], f[k + 1]))
        t = np.array(t, np.int64)
        edge = edge_distance(co, t) / 0.015
        pos.append(bs.to_app(co)); pat.append(p.pattern); ext.append(np.stack([edge, p.arm], 1)); tri.append(t + base)
        base += len(co)
    for ob in obs:
        bpy.data.objects.remove(ob, do_unlink=True)
    thickness = WEAVES.get(e["weave"], WEAVES["PLAIN"])[3]
    return np.concatenate(pos), np.concatenate(pat), np.concatenate(ext), np.concatenate(tri), thickness


def edge_distance(co, tri):
    """Distance over the mesh from every vertex to the nearest opening (edges used by one triangle), up to 1.5 cm."""
    count = {}
    nbr = [[] for _ in range(len(co))]
    for t in tri:
        for k in range(3):
            a, b = t[k], t[(k + 1) % 3]
            key = (min(a, b), max(a, b))
            count[key] = count.get(key, 0) + 1
    for (a, b) in count:
        d = float(np.linalg.norm(co[a] - co[b]))
        nbr[a].append((b, d)); nbr[b].append((a, d))
    dist = np.full(len(co), 0.015)
    heap = []
    for (a, b), c in count.items():
        if c == 1:
            for x in (a, b):
                dist[x] = 0.0; heap.append((0.0, x))
    heapq.heapify(heap)
    while heap:
        d, x = heapq.heappop(heap)
        if d > dist[x]:
            continue
        for y, w in nbr[x]:
            if d + w < dist[y]:
                dist[y] = d + w; heapq.heappush(heap, (d + w, y))
    return dist


def write_pgar(path, pos, pat, extra, tri, thickness):
    assert len(pos) < 65536, "too many vertices for u16 indices"
    lo, hi = pos.min(0), pos.max(0)
    plo, phi = pat.min(0), pat.max(0)
    q = lambda x, a, b: np.clip(np.round((x - a) / np.maximum(b - a, 1e-9) * 65535), 0, 65535).astype("<u2")
    rec = np.zeros(len(pos), np.dtype([("p", "<u2", 3), ("t", "<u2", 2), ("e", "u1"), ("a", "i1")]))
    rec["p"] = q(pos, lo, hi)
    rec["t"] = q(pat, plo, phi)
    rec["e"] = np.clip(np.round(extra[:, 0] * 255), 0, 255).astype(np.uint8)
    rec["a"] = np.clip(np.round(extra[:, 1] * 60), -127, 127).astype(np.int8)
    payload = struct.pack("<10f", *lo, *hi, *plo, *phi) + rec.tobytes() + tri.astype("<u2").tobytes()
    with open(path, "wb") as fh:
        fh.write(b"PGAR" + struct.pack("<3If", 3, len(pos), len(tri), thickness))
        fh.write(zlib.compress(payload, 9))


def setup(scene):
    scene.gravity = (0, 0, -9.81)
    scene.render.fps = 24
    scan = bs.Scan()
    return scan, colliders(scene, scan)


def main():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    ap = argparse.ArgumentParser()
    ap.add_argument("--manifest", required=True)
    ap.add_argument("--worker", type=int, default=0)
    ap.add_argument("--workers", type=int, default=1)
    ap.add_argument("--only", default="")
    a = ap.parse_args(argv)
    entries = [e for e in json.load(open(a.manifest)) if pn.drapeable(e)]
    os.makedirs(OUT_DIR, exist_ok=True)
    scene = bpy.context.scene
    scan, cols = setup(scene)
    done = 0
    for i, e in enumerate(entries):
        if i % a.workers != a.worker or (a.only and a.only != e["cut"]):
            continue
        out = os.path.join(OUT_DIR, e["file"] + ".pgar")
        if os.path.exists(out):
            continue
        t = time.time()
        try:
            pos, pat, extra, tri, thick = drape(e, scene, scan, cols)
            write_pgar(out, pos, pat, extra, tri, thick)
            done += 1
            print(f"[{a.worker}] {e['cut']}: {len(pos)} verts {len(tri)} tris {time.time() - t:.0f}s", flush=True)
        except Exception as ex:  # one bad cut must not stop the batch
            print(f"[{a.worker}] FAILED {e['cut']}: {ex!r}", flush=True)
    print(f"[{a.worker}] done {done}", flush=True)


if __name__ == "__main__":
    main()
