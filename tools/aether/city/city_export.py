"""
Exports the city's module library and materials from Blender for the app (Aether's city on the phone).

    import city_export; city_export.export()          # inside Blender, after city_gen.setup()

Writes app/src/main/assets/3dmodels/city/:
  * modules.bin  -- zlib: every module at three levels of detail, vertices (position 3, normal 3, uv 2, material 1:
                    9 floats, in the APP's space: x, y up, z towards the camera) then u32 indices; each level's
                    triangles sorted opaque first, glass last (glass is drawn blended over the rooms behind it);
  * modules.json -- the materials table (texture set, tint, metres per tile, roughness, metal, kind) and, per module,
                    each level's vertex/index ranges and opaque/glass index counts;
The textures (tex_<set>_c/_n.webp) and the skies' environment stacks (env_city_*.png) are made by city_tex.py,
outside Blender.

Levels of detail: LOD1 and LOD2 collapse-decimate the solid geometry (to 35% and 10%) and keep a thinning share of a
tree's leaf cards, scaled up so the crown keeps its coverage.
"""
import json
import math
import os
import random
import struct
import zlib

import bmesh
import bpy
import numpy as np

import city_lib
import city_mat

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "3dmodels", "city")

# How the app shades each material: kind is one of opaque, glass, leaf, lamp, room, head, tail, signal, paint, interior
# (a room's surfaces: lit by its ceiling light, which a real-time shader does not bounce).
SPECS = {
    "CITY_Limestone": ("large_sandstone_blocks_01", (1.42, 1.34, 1.2), 2.4, 0.85, 0.0, "opaque"),
    "CITY_LimestoneSmooth": ("plastered_stone_wall", (1.3, 1.25, 1.14), 2.0, 0.8, 0.0, "opaque"),
    "CITY_Granite": ("granite_tile_02", (0.75, 0.72, 0.7), 1.2, 0.5, 0.0, "opaque"),
    "CITY_Brick": ("brick_wall_006", (1.0, 1.0, 1.0), 1.6, 0.85, 0.0, "opaque"),
    "CITY_Concrete": ("brushed_concrete_03", (1.0, 1.0, 1.0), 2.0, 0.85, 0.0, "opaque"),
    "CITY_Sidewalk": ("concrete_pavement_02", (1.0, 1.0, 1.0), 3.0, 0.8, 0.0, "opaque"),
    "CITY_Pavers": ("concrete_pavers_02", (1.0, 1.0, 1.0), 2.0, 0.8, 0.0, "opaque"),
    "CITY_Asphalt": ("asphalt_02", (1.0, 1.0, 1.0), 4.0, 0.9, 0.0, "opaque"),
    "CITY_AsphaltPatch": ("asphalt_04", (0.8, 0.8, 0.8), 4.0, 0.9, 0.0, "opaque"),
    "CITY_Curb": ("granite_tile_02", (0.62, 0.6, 0.58), 0.9, 0.6, 0.0, "opaque"),
    "CITY_Steel": ("metal_plate", (0.35, 0.36, 0.38), 1.0, 0.45, 0.8, "opaque"),
    "CITY_Shutter": ("painted_metal_shutter", (1.0, 1.0, 1.0), 1.5, 0.6, 0.3, "opaque"),
    "CITY_Pot": ("brushed_concrete_03", (0.82, 0.78, 0.7), 0.6, 0.85, 0.0, "opaque"),
}
FLAT = {
    "CITY_Glass": ((0.72, 0.8, 0.82), 0.02, 0.0, "glass"), "CITY_GlassTinted": ((0.45, 0.58, 0.6), 0.015, 0.0, "glass"),
    "CITY_Mullion": ((0.09, 0.085, 0.08), 0.35, 0.9, "opaque"), "CITY_WindowFrame": ((0.86, 0.85, 0.8), 0.45, 0.0, "opaque"),
    "CITY_Bronze": ((0.22, 0.16, 0.1), 0.3, 0.95, "opaque"), "CITY_PaintWhite": ((0.85, 0.84, 0.8), 0.6, 0.0, "opaque"),
    "CITY_PaintYellow": ((0.85, 0.65, 0.12), 0.6, 0.0, "opaque"), "CITY_BikeLane": ((0.12, 0.42, 0.24), 0.7, 0.0, "opaque"),
    "CITY_ShedGreen": ((0.1, 0.3, 0.17), 0.65, 0.0, "opaque"), "CITY_BlackMetal": ((0.025, 0.026, 0.028), 0.45, 0.7, "opaque"),
    "CITY_PoleGrey": ((0.18, 0.19, 0.19), 0.5, 0.6, "opaque"), "CITY_Soil": ((0.06, 0.045, 0.035), 0.95, 0.0, "opaque"),
    "CITY_Leaf": ((0.07, 0.17, 0.05), 0.6, 0.0, "opaque"), "CITY_LeafCard": ((0.09, 0.2, 0.05), 0.55, 0.0, "leaf"),
    "CITY_Bark": ((0.12, 0.09, 0.07), 0.9, 0.0, "opaque"), "CITY_CarPaint": ((0.05, 0.05, 0.06), 0.25, 0.4, "paint"),
    "CITY_Taxi": ((0.95, 0.68, 0.05), 0.25, 0.3, "opaque"), "CITY_Tyre": ((0.02, 0.02, 0.02), 0.8, 0.0, "opaque"),
    "CITY_Chrome": ((0.8, 0.8, 0.82), 0.08, 1.0, "opaque"), "CITY_TailLight": ((1.0, 0.05, 0.02), 0.3, 0.0, "tail"),
    "CITY_HeadLight": ((1.0, 0.95, 0.85), 0.3, 0.0, "head"), "CITY_Signal": ((0.2, 1.0, 0.45), 0.3, 0.0, "signal"),
    "CITY_StreetLamp": ((1.0, 0.82, 0.6), 0.3, 0.0, "lamp"), "CITY_RoomLight": ((1.0, 0.82, 0.6), 0.5, 0.0, "room"),
    "CITY_RoomWall": ((0.72, 0.7, 0.66), 0.8, 0.0, "interior"), "CITY_RoomFloor": ((0.25, 0.23, 0.22), 0.7, 0.0, "interior"),
    "CITY_Desk": ((0.42, 0.33, 0.24), 0.5, 0.0, "interior"), "CITY_Blind": ((0.82, 0.8, 0.74), 0.7, 0.0, "interior"),
    "CITY_SignGreen": ((0.02, 0.32, 0.16), 0.4, 0.0, "opaque"), "CITY_TankWood": ((0.25, 0.17, 0.1), 0.85, 0.0, "opaque"),
}
LODS = (1.0, 0.35, 0.1)
LEAF_KEEP = (1.0, 0.33, 0.1)


def material_table():
    names = list(SPECS) + list(FLAT)
    sets = sorted({SPECS[n][0] for n in SPECS})
    table = []
    for n in names:
        if n in SPECS:
            tex, tint, scale, rough, metal, kind = SPECS[n]
            table.append(dict(name=n, layer=sets.index(tex), tint=tint, scale=scale, rough=rough, metal=metal, kind=kind))
        else:
            tint, rough, metal, kind = FLAT[n]
            table.append(dict(name=n, layer=-1, tint=tint, scale=1.0, rough=rough, metal=metal, kind=kind))
    return names, sets, table


def _mesh_arrays(ob, names, lod, seed):
    me = ob.data
    bm = bmesh.new(); bm.from_mesh(me)
    mats = [m.name if m else "" for m in me.materials]
    if lod > 0:
        # Leaf cards are quads with their own four vertices: keep a share of them, grown so the crown stays full.
        rnd = random.Random(seed * 7 + lod)
        keep = LEAF_KEEP[lod]
        grow = 1.0 / math.sqrt(keep)
        drop = []
        for f in bm.faces:
            if mats[f.material_index] != "CITY_LeafCard":
                continue
            if rnd.random() > keep:
                drop.append(f)
            else:
                c = f.calc_center_median()
                for v in f.verts:
                    v.co = c + (v.co - c) * grow
        bmesh.ops.delete(bm, geom=drop, context="FACES")
        bmesh.ops.delete(bm, geom=[v for v in bm.verts if not v.link_faces], context="VERTS")
    bmesh.ops.triangulate(bm, faces=bm.faces)
    tmp = bpy.data.meshes.new("_lod"); bm.to_mesh(tmp); bm.free()
    if lod > 0 and LODS[lod] < 1.0:
        o2 = bpy.data.objects.new("_lod", tmp)
        bpy.context.scene.collection.objects.link(o2)
        # Foliage is thinned card by card above; collapsing it would fold the cards into slivers.
        if "CITY_LeafCard" not in mats:
            d = o2.modifiers.new("Dec", "DECIMATE"); d.ratio = LODS[lod]; d.use_collapse_triangulate = True
            dg = bpy.context.evaluated_depsgraph_get()
            tmp2 = bpy.data.meshes.new_from_object(o2.evaluated_get(dg))
            bpy.data.objects.remove(o2, do_unlink=True)
            bpy.data.meshes.remove(tmp)
            tmp = tmp2
        else:
            bpy.data.objects.remove(o2, do_unlink=True)
    tmp.calc_loop_triangles()
    uv = tmp.uv_layers.active
    verts, opaque, glass = [], [], []
    lookup = {}
    glass_ids = {i for i, m in enumerate(mats) if m in FLAT and FLAT[m][3] == "glass"}
    for tri in tmp.loop_triangles:
        mi = tri.material_index
        gid = names.index(mats[mi]) if mats[mi] in names else names.index("CITY_Concrete")
        idx = []
        for li, vi in zip(tri.loops, tri.vertices):
            co = tmp.vertices[vi].co
            n = tri.normal if not tri.use_smooth else tmp.vertices[vi].normal
            u = uv.data[li].uv if uv else (0.0, 0.0)
            key = (vi, round(n.x, 3), round(n.y, 3), round(n.z, 3), round(u[0], 4), round(u[1], 4), gid)
            if key not in lookup:
                lookup[key] = len(verts)
                # Blender (x, y, z up) -> the app (x, y up, z towards the camera): (x, z, -y).
                verts.append((co.x, co.z, -co.y, n.x, n.z, -n.y, u[0], u[1], float(gid)))
            idx.append(lookup[key])
        (glass if mi in glass_ids else opaque).append(idx)
    bpy.data.meshes.remove(tmp)
    return verts, opaque, glass


def export():
    os.makedirs(OUT, exist_ok=True)
    names, sets, table = material_table()
    lib = sorted(bpy.data.collections[city_lib.LIB].objects, key=lambda o: o.name)
    allv, alli, modules = [], [], []
    for mi, ob in enumerate(lib):
        lods = []
        for lod in range(3):
            v, op, gl = _mesh_arrays(ob, names, lod, mi)
            lods.append(dict(vertexOffset=len(allv), vertexCount=len(v), indexOffset=len(alli), opaque=3 * len(op), glass=3 * len(gl)))
            base = len(allv)
            allv += v
            for tri in op + gl:
                alli += [base + i for i in tri]
        modules.append(dict(name=ob.name[5:], lods=lods))
        print(ob.name, [l["vertexCount"] for l in lods])
    va = np.array(allv, "<f4"); ia = np.array(alli, "<u4")
    with open(os.path.join(OUT, "modules.bin"), "wb") as f:
        f.write(zlib.compress(struct.pack("<2I", len(va), len(ia)) + va.tobytes() + ia.tobytes(), 9))
    json.dump(dict(floats=9, materials=table, textureSets=sets, modules=modules), open(os.path.join(OUT, "modules.json"), "w"), indent=1)
    print("modules", len(modules), "vertices", len(va), "indices", len(ia), "-- now run city_tex.py for the textures")
