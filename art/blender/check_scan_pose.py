"""
Poses a `.pscan` the way the phone's idle does and renders it, to catch tearing before it ships.

    blender -b --factory-startup --python art/blender/check_scan_pose.py -- <dir with Aether.pscan> <out-dir> \
        [--spread DEG] [--swing DEG] [--parts]

The phone has no skeleton: each arm vertex is swung about its shoulder by a weight from its part label
and limb coordinate (AetherScanShaders.ANIMATE). If any vertex on an arm carries the wrong label, it
stays behind while its neighbours move, and the triangles between them stretch into spikes. The
rest-pose previews can never show that, so this applies the same rotation -- exaggerated, so a tear
of a millimetre on the phone is a centimetre here -- and renders front, side and back.

--parts colours each body part instead of the texture, to see which vertices were mislabelled.
"""
import math
import os
import struct
import sys

import bpy
import numpy as np

ARGS = sys.argv[sys.argv.index("--") + 1:]
SRC, OUT = ARGS[0], ARGS[1]
SPREAD = float(ARGS[ARGS.index("--spread") + 1]) if "--spread" in ARGS else 18.0
SWING = float(ARGS[ARGS.index("--swing") + 1]) if "--swing" in ARGS else 12.0
PARTS = "--parts" in ARGS
os.makedirs(OUT, exist_ok=True)
TORSO, HEAD, ARM_L, ARM_R, LEG_L, LEG_R, HAIR = range(7)

with open(os.path.join(SRC, "Aether.pscan"), "rb") as f:
    data = f.read()
assert data[:4] == b"PSCN"
version, vcount, icount = struct.unpack_from("<III", data, 4)
off = 16
rec = np.dtype([("pos", "<f4", 3), ("nrm", "<f4", 3), ("uv", "<f4", 2), ("part", "u1"), ("t", "u1"), ("hair", "u1"), ("pad", "u1")])
verts = np.frombuffer(data, dtype=rec, count=vcount, offset=off)
off += vcount * rec.itemsize
indices = np.frombuffer(data, dtype="<u4", count=icount, offset=off)
off += icount * 4
(lcount,) = struct.unpack_from("<I", data, off)
off += 4
L = {}
for _ in range(lcount):
    (n,) = struct.unpack_from("<H", data, off)
    off += 2
    name = data[off:off + n].decode()
    off += n
    L[name] = np.array(struct.unpack_from("<3f", data, off), dtype=np.float32)
    off += 12

pos = verts["pos"].astype(np.float64).copy()
part = verts["part"]
limb_t = verts["t"] / 255.0


def rot_x(a):
    c, s = math.cos(a), math.sin(a)
    return np.array([[1, 0, 0], [0, c, -s], [0, s, c]])


def rot_z(a):
    c, s = math.cos(a), math.sin(a)
    return np.array([[c, -s, 0], [s, c, 0], [0, 0, 1]])


def smoothstep(a, b, x):
    t = np.clip((x - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)


# Exactly the shader's arm step, at the given angles.
chest = L["chest"]
for arm_part, pivot in ((ARM_L, L["shoulder_l"]), (ARM_R, L["shoulder_r"])):
    sel = part == arm_part
    w = smoothstep(0.03, 0.25, limb_t[sel])
    outward = math.copysign(1.0, pivot[0] - chest[0])
    d = pos[sel] - pivot
    out = np.empty_like(d)
    for i in range(len(d)):
        r = rot_z(math.radians(SPREAD) * w[i] * outward) @ rot_x(-math.radians(SWING) * w[i])
        out[i] = r @ d[i]
    pos[sel] = pivot + out

# Renderer axes (Y up, +Z to camera) to Blender's (Z up, -Y to camera).
bl = np.stack([pos[:, 0], -pos[:, 2], pos[:, 1]], axis=1)
for o in list(bpy.data.objects):
    bpy.data.objects.remove(o)
me = bpy.data.meshes.new("scan")
tris = indices.reshape(-1, 3)
me.vertices.add(len(bl))
me.vertices.foreach_set("co", bl.astype(np.float32).ravel())
me.loops.add(len(indices))
me.loops.foreach_set("vertex_index", indices.astype(np.int32))
me.polygons.add(len(tris))
me.polygons.foreach_set("loop_start", np.arange(0, len(indices), 3, dtype=np.int32))
me.polygons.foreach_set("loop_total", np.full(len(tris), 3, dtype=np.int32))
uv = me.uv_layers.new(name="uv")
uvs = verts["uv"][indices].copy()
uvs[:, 1] = 1.0 - uvs[:, 1]
uv.data.foreach_set("uv", uvs.astype(np.float32).ravel())
me.update()
me.validate()
obj = bpy.data.objects.new("scan", me)
bpy.context.scene.collection.objects.link(obj)
for p in me.polygons:
    p.use_smooth = True

mat = bpy.data.materials.new("m")
mat.use_nodes = True
nodes = mat.node_tree.nodes
bsdf = nodes["Principled BSDF"]
if PARTS:
    colours = np.array([[0.8, 0.8, 0.8, 1], [0.9, 0.75, 0.6, 1], [0.9, 0.1, 0.1, 1], [0.1, 0.3, 0.95, 1],
                        [0.1, 0.8, 0.2, 1], [0.95, 0.8, 0.1, 1], [0.6, 0.2, 0.7, 1]], dtype=np.float32)
    col = me.color_attributes.new("part", 'FLOAT_COLOR', 'POINT')
    col.data.foreach_set("color", colours[part].ravel())
    attr = nodes.new("ShaderNodeVertexColor")
    attr.layer_name = "part"
    mat.node_tree.links.new(attr.outputs["Color"], bsdf.inputs["Base Color"])
else:
    tex = nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(os.path.join(SRC, "albedo.webp"))
    mat.node_tree.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
bsdf.inputs["Roughness"].default_value = 0.7
obj.data.materials.append(mat)

scene = bpy.context.scene
scene.render.engine = 'BLENDER_WORKBENCH'
scene.display.shading.light = 'STUDIO'
scene.display.shading.color_type = 'TEXTURE' if not PARTS else 'VERTEX'
scene.render.resolution_x = 900
scene.render.resolution_y = 1400
cam_data = bpy.data.cameras.new("cam")
cam_data.type = 'ORTHO'
cam = bpy.data.objects.new("cam", cam_data)
scene.collection.objects.link(cam)
scene.camera = cam
zmin, zmax = bl[:, 2].min(), bl[:, 2].max()
FULL = "--full" in ARGS
if FULL:
    cz, height = (zmin + zmax) / 2, (zmax - zmin) * 1.04
else:
    # The phone's framing: crown to mid-thigh.
    cz, height = zmax - 0.55, 1.1
if "--focus" in ARGS:
    # --focus X Z SIZE: a close look at one spot (Blender units, front-view x and height).
    i = ARGS.index("--focus")
    fx, cz, height = float(ARGS[i + 1]), float(ARGS[i + 2]), float(ARGS[i + 3])
else:
    fx = 0.0
cam_data.ortho_scale = height
suffix = "_parts" if PARTS else ""
for name, angle in (("front", 0), ("side", 90), ("back", 180), ("three_quarter", 35)):
    a = math.radians(angle)
    cam.location = (fx + 8 * math.sin(a), -8 * math.cos(a), cz)
    cam.rotation_euler = (math.radians(90), 0, a)
    scene.render.filepath = os.path.join(OUT, "%s%s.png" % (name, suffix))
    bpy.ops.render.render(write_still=True)
print("rendered to", OUT)
