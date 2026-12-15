#!/usr/bin/env python3
"""Convert the Sam base FBX into the compact .sammesh asset Prism renders.

Why this is a build-time tool rather than a loader: the source FBX is 62 MB and carries
an armature, materials, thumbnails and skin clusters that a background portrait never
touches. Parsing it on a phone would cost both the download size and a second of startup
for data that is thrown away. This walks the file once and writes only the static mesh:
positions, UVs, normals and triangles, in one flat binary.

Axis conversion: FBX from most DCC tools is Y-up already, but a Z-up export is detected
from the bounding box and rotated instead of coming out lying on its back. The output is
always Y-up, metres, facing +Z, feet on y = 0.

Usage:
    python tools/fbx_to_sammesh.py inspect
    python tools/fbx_to_sammesh.py convert
"""

import os
import struct
import sys
import zlib

import numpy as np
from PIL import Image

SOURCE_DIR = r"C:/Users/bremo/Downloads/SamBasicModel"
FBX_NAME = "base_basic_shaded.fbx"
MAGIC = b"SAMM"
VERSION = 1
TARGET_HEIGHT_METRES = 1.70
# 200k, and that number is deliberate. At 180k this mesh fitted with about 9,000 triangles
# dropped at stride, which is what the black speckles over the skin were: holes. 200k lets the
# same 15 mm cell fit whole, so nothing is dropped and the surface stays closed. Pushing the
# budget up instead shrinks the cell, and a smaller cell splits the atlas seams further: the
# seam-aware clustering key cannot keep up and the texture tears into patches.
MAX_TRIANGLES = 200_000

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# ONE COPY, deliberately. desktop/build.gradle.kts adds ../app/src/main/assets as a resource
# directory, so the desktop already finds /sam/sam.sammesh on its classpath. Writing a second copy
# under desktop/src/main/resources makes that directory a duplicate input and Gradle refuses to
# process it. The phone reads the same file from its assets.
OUT_DIRS = [
    os.path.join(REPO, "app", "src", "main", "assets", "sam"),
]


# ── FBX binary ──────────────────────────────────────────────────────────────

class Node:
    __slots__ = ("name", "props", "children")

    def __init__(self, name, props, children):
        self.name = name
        self.props = props
        self.children = children

    def child(self, name):
        for c in self.children:
            if c.name == name:
                return c
        return None

    def kids(self, name):
        return [c for c in self.children if c.name == name]

    def find(self, name):
        found = self.child(name)
        if found is not None:
            return found
        for c in self.children:
            found = c.find(name)
            if found is not None:
                return found
        return None


def read_prop(f):
    kind = f.read(1)
    if kind == b"Y":
        return struct.unpack("<h", f.read(2))[0]
    if kind == b"C":
        return f.read(1)[0] != 0
    if kind == b"I":
        return struct.unpack("<i", f.read(4))[0]
    if kind == b"F":
        return struct.unpack("<f", f.read(4))[0]
    if kind == b"D":
        return struct.unpack("<d", f.read(8))[0]
    if kind == b"L":
        return struct.unpack("<q", f.read(8))[0]
    if kind in (b"S", b"R"):
        length = struct.unpack("<I", f.read(4))[0]
        return f.read(length)
    if kind in (b"f", b"d", b"l", b"i", b"b"):
        length, encoding, compressed = struct.unpack("<III", f.read(12))
        raw = f.read(compressed)
        if encoding == 1:
            raw = zlib.decompress(raw)
        fmt = {
            b"f": ("f", 4), b"d": ("d", 8), b"l": ("q", 8),
            b"i": ("i", 4), b"b": ("b", 1),
        }[kind]
        return list(struct.unpack("<" + fmt[0] * length, raw))
    # Unknown property: the file cannot be read further with any confidence.
    raise ValueError("unknown FBX property type %r" % kind)


def read_node(f, version):
    wide = version >= 7500
    if wide:
        start = f.tell()
        head = f.read(25)
        if len(head) < 25:
            return None
        end_offset, num_props, prop_len = struct.unpack("<QQQ", head[:24])
        name_len = head[24]
        if end_offset == 0 and num_props == 0 and prop_len == 0 and name_len == 0:
            return None
        name = f.read(name_len).decode("utf-8", "replace")
        props_end = f.tell() + prop_len
    else:
        head = f.read(13)
        if len(head) < 13:
            return None
        end_offset, num_props, prop_len = struct.unpack("<III", head[:12])
        name_len = head[12]
        if end_offset == 0 and num_props == 0 and prop_len == 0 and name_len == 0:
            return None
        name = f.read(name_len).decode("utf-8", "replace")
        props_end = f.tell() + prop_len

    props = [read_prop(f) for _ in range(num_props)]
    f.seek(props_end)
    children = []
    while f.tell() < end_offset:
        child = read_node(f, version)
        if child is None:
            break
        children.append(child)
    f.seek(end_offset)
    return Node(name, props, children)


def parse_fbx(path):
    with open(path, "rb") as f:
        header = f.read(23)
        if header[:18] != b"Kaydara FBX Binary":
            raise ValueError("not a binary FBX file")
        version = struct.unpack("<I", f.read(4))[0]
        roots = []
        while True:
            node = read_node(f, version)
            if node is None:
                break
            roots.append(node)
    return version, roots


# ── Geometry ────────────────────────────────────────────────────────────────

def _array(node, name):
    if node is None:
        return None
    found = node.child(name)
    if found is None or not found.props:
        return None
    return found.props[0]


def _info(node, name):
    if node is None:
        return ""
    value = _array(node, name)
    if isinstance(value, bytes):
        return value.decode("utf-8", "replace")
    return ""


def connections(roots):
    table = []
    node = next((n for n in roots if n.name == "Connections"), None)
    if node is None:
        return table
    for c in node.kids("C"):
        if len(c.props) >= 3:
            table.append((c.props[0], c.props[1], c.props[2]))
    return table


def objects(roots):
    node = next((n for n in roots if n.name == "Objects"), None)
    if node is None:
        return {}
    return {c.props[0]: c for c in node.children if c.props}


def properties70(model):
    """Geometric and local transforms as (translation, rotation degrees, scale)."""
    result = {}
    p70 = model.child("Properties70")
    if p70 is None:
        return result
    for p in p70.kids("P"):
        if len(p.props) >= 5:
            name = p.props[0]
            if isinstance(name, bytes):
                name = name.decode("utf-8", "replace")
            value = p.props[4:]
            if isinstance(value[0], (int, float)):
                result[name] = tuple(float(v) for v in value)
    return result


def euler_matrix(rx, ry, rz, order="XYZ"):
    """FBX default rotation order is XYZ in degrees, extrinsic about the parent axes."""
    import math
    rx, ry, rz = math.radians(rx), math.radians(ry), math.radians(rz)
    cx, sx = math.cos(rx), math.sin(rx)
    cy, sy = math.cos(ry), math.sin(ry)
    cz, sz = math.cos(rz), math.sin(rz)
    # Rz then Ry then Rx applied to a column vector.
    return [
        [cy * cz, -cy * sz, sy],
        [cx * sz + sx * sy * cz, cx * cz - sx * sy * sz, -sx * cy],
        [sx * sz - cx * sy * cz, sx * cz + cx * sy * sz, cx * cy],
    ]


def apply_transform(points, props, prefix):
    import math
    t = props.get(prefix + " Translation", (0.0, 0.0, 0.0))
    r = props.get(prefix + " Rotation", (0.0, 0.0, 0.0))
    s = props.get(prefix + " Scaling", (1.0, 1.0, 1.0))
    if t == (0.0, 0.0, 0.0) and r == (0.0, 0.0, 0.0) and s == (1.0, 1.0, 1.0):
        return points
    rot = euler_matrix(*r[:3])
    out = []
    for i in range(0, len(points), 3):
        x, y, z = points[i] * s[0], points[i + 1] * s[1], points[i + 2] * s[2]
        nx = rot[0][0] * x + rot[0][1] * y + rot[0][2] * z
        ny = rot[1][0] * x + rot[1][1] * y + rot[1][2] * z
        nz = rot[2][0] * x + rot[2][1] * y + rot[2][2] * z
        out.extend((nx + t[0], ny + t[1], nz + t[2]))
    return out


def find_geometry(roots):
    objs = objects(roots)
    conns = connections(roots)
    models = [n for n in objs.values() if n.name == "Model"]
    geometries = [n for n in objs.values() if n.name == "Geometry"]

    chosen = None
    # Prefer the geometry connected to a Model, so a stray helper mesh is not picked.
    for kind, child, parent in conns:
        if kind != b"OO" or child not in objs or parent not in objs:
            continue
        if objs[child].name == "Geometry" and objs[parent].name == "Model":
            candidate = objs[child]
            if _array(candidate, "Vertices"):
                chosen = (candidate, objs[parent])
                break
    if chosen is None and geometries:
        chosen = (geometries[0], models[0] if models else None)
    if chosen is None:
        raise SystemExit("no geometry found in the FBX")
    return chosen


def transform_normals(normals, props, prefix):
    """Rotation only: normals have no position, and a uniform scale does not change their axis."""
    r = props.get(prefix + " Rotation", (0.0, 0.0, 0.0))
    if r == (0.0, 0.0, 0.0) or not normals:
        return normals
    rot = euler_matrix(*r[:3])
    out = []
    for i in range(0, len(normals), 3):
        x, y, z = normals[i], normals[i + 1], normals[i + 2]
        out.extend((
            rot[0][0] * x + rot[0][1] * y + rot[0][2] * z,
            rot[1][0] * x + rot[1][1] * y + rot[1][2] * z,
            rot[2][0] * x + rot[2][1] * y + rot[2][2] * z,
        ))
    return out


def extract(geom, model):
    verts = _array(geom, "Vertices")
    pvi = _array(geom, "PolygonVertexIndex")
    if not verts or not pvi:
        raise SystemExit("geometry has no vertices or polygons")

    uv_node = geom.child("LayerElementUV")
    uv = _array(uv_node, "UV")
    uv_index = _array(uv_node, "UVIndex")
    uv_ref = _info(uv_node, "ReferenceInformationType")
    uv_mapping = _info(uv_node, "MappingInformationType")

    normal_node = geom.child("LayerElementNormal")
    normals = _array(normal_node, "Normals")
    # Blender and FBX SDK disagree on the name: NormalsIndex versus NormalIndex.
    normal_index = _array(normal_node, "NormalsIndex") or _array(normal_node, "NormalIndex")
    normal_ref = _info(normal_node, "ReferenceInformationType")
    normal_mapping = _info(normal_node, "MappingInformationType")

    props = properties70(model) if model is not None else {}
    # Geometric transform is applied to the mesh inside its own local frame; Lcl positions the
    # object in the scene. Both matter for a static prop, and both are identity on many exports.
    verts = apply_transform(verts, props, "Geometric")
    verts = apply_transform(verts, props, "Lcl")
    if normals:
        normals = transform_normals(normals, props, "Geometric")
        normals = transform_normals(normals, props, "Lcl")

    # The layer element index is keyed either by polygon-vertex ordinal or by control point,
    # depending on the export. Reading it with the wrong one silently maps the texture of the
    # face onto the back of the head, so the mapping type is honoured rather than assumed.
    per_polygon_vertex = uv_mapping in ("ByPolygonVertex", "ByPolygon", "")
    uv_direct = uv_ref == "Direct"
    normal_direct = normal_ref == "Direct"
    normal_per_polygon_vertex = normal_mapping in ("ByPolygonVertex", "ByPolygon", "")

    lookup = {}
    positions, texcoords, norms, tris = [], [], [], []
    uv_ordinal = 0

    def vertex(index, ordinal):
        if uv is None:
            ui = None
        elif uv_direct:
            ui = ordinal if per_polygon_vertex else index
        else:
            ui = uv_index[ordinal if per_polygon_vertex else index] \
                if uv_index is not None and (ordinal if per_polygon_vertex else index) < len(uv_index) \
                else (ordinal if per_polygon_vertex else index)
        if normals is None:
            ni = None
        elif normal_direct:
            ni = ordinal if normal_per_polygon_vertex else index
        else:
            ni = normal_index[ordinal if normal_per_polygon_vertex else index] \
                if normal_index is not None and (ordinal if normal_per_polygon_vertex else index) < len(normal_index) \
                else (ordinal if normal_per_polygon_vertex else index)

        key = (index, ui if ui is not None else -1, ni if ni is not None else -1)
        got = lookup.get(key)
        if got is not None:
            return got
        got = len(positions) // 3
        lookup[key] = got
        positions.extend((verts[index * 3], verts[index * 3 + 1], verts[index * 3 + 2]))
        if uv is not None and ui is not None and ui * 2 + 1 < len(uv):
            # V IS FLIPPED HERE. FBX measures V from the bottom of the image and the asset stores
            # PNG rows from the top, so using the value as written sampled the atlas upside down:
            # skin appeared in patches over the leggings and the face landed on the back of the
            # head. Flipping once, at conversion time, means every renderer reads the same numbers.
            texcoords.extend((uv[ui * 2], 1.0 - uv[ui * 2 + 1]))
        else:
            texcoords.extend((0.0, 0.0))
        if normals is not None and ni is not None and ni * 3 + 2 < len(normals):
            norms.extend((normals[ni * 3], normals[ni * 3 + 1], normals[ni * 3 + 2]))
        else:
            norms.extend((0.0, 0.0, 0.0))
        return got

    poly = []
    ordinal = 0
    for raw in pvi:
        index = ~raw if raw < 0 else raw
        poly.append((index, ordinal))
        ordinal += 1
        if raw < 0:
            # Fan triangulation: every polygon in this export is a triangle or a quad.
            for i in range(1, len(poly) - 1):
                tris.extend((
                    vertex(poly[0][0], poly[0][1]),
                    vertex(poly[i][0], poly[i][1]),
                    vertex(poly[i + 1][0], poly[i + 1][1]),
                ))
            poly = []

    # Normals are recomputed when the export has none, because a Lambert term against a zero
    # normal renders a flat black silhouette.
    if normals is None or not any(norms):
        norms = [0.0] * len(positions)
        for i in range(0, len(tris), 3):
            a, b, c = tris[i] * 3, tris[i + 1] * 3, tris[i + 2] * 3
            ux, uy, uz = (positions[b] - positions[a], positions[b + 1] - positions[a + 1],
                          positions[b + 2] - positions[a + 2])
            vx, vy, vz = (positions[c] - positions[a], positions[c + 1] - positions[a + 1],
                          positions[c + 2] - positions[a + 2])
            nx, ny, nz = uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx
            for vi in (tris[i], tris[i + 1], tris[i + 2]):
                norms[vi * 3] += nx
                norms[vi * 3 + 1] += ny
                norms[vi * 3 + 2] += nz
        for i in range(0, len(norms), 3):
            import math
            length = math.sqrt(norms[i] ** 2 + norms[i + 1] ** 2 + norms[i + 2] ** 2) or 1.0
            norms[i] /= length
            norms[i + 1] /= length
            norms[i + 2] /= length

    return positions, texcoords, norms, tris


def orient(positions):
    """Return (positions, axis_note), converted to Y-up if the export was Z-up."""
    xs = positions[0::3]
    ys = positions[1::3]
    zs = positions[2::3]
    if not xs:
        return positions, "empty"
    span = (max(xs) - min(xs), max(ys) - min(ys), max(zs) - min(zs))
    axis = span.index(max(span))
    if axis == 1:
        return positions, "Y-up already"
    if axis == 2:
        # Z-up: a Z-up standing figure has its height along Z. Rotate -90 about X so Z becomes Y.
        out = []
        for i in range(0, len(positions), 3):
            out.extend((positions[i], positions[i + 2], -positions[i + 1]))
        return out, "Z-up, rotated to Y-up"
    # X is the longest axis: an X-up figure is so unusual that treating it as Y-up is safer
    # than guessing a second rotation and producing a figure lying on its side.
    return positions, "X-dominant, treated as Y-up"


def face_camera(positions, normals):
    """Turn the figure to face +Z, which is where the renderer's camera sits.

    The FBX stores its depth along the axis that becomes -Z after the up-axis conversion, so
    the unrotated result showed the back of the head and the heels. A half turn about Y fixes
    the facing without mirroring the body, which a single-axis flip would: the left arm stays
    on the left. Winding is preserved, so backface culling is unaffected.
    """
    out = []
    for i in range(0, len(positions), 3):
        out.extend((-positions[i], positions[i + 1], -positions[i + 2]))
    turned = []
    for i in range(0, len(normals), 3):
        turned.extend((-normals[i], normals[i + 1], -normals[i + 2]))
    return out, turned


def normalise(positions):
    """Scale to metres and put the feet on y = 0, centred on x and z."""
    xs, ys, zs = positions[0::3], positions[1::3], positions[2::3]
    height = max(ys) - min(ys)
    scale = 1.0
    if height > 5.0:
        # Centimetres, which is what most FBX exporters emit.
        scale = TARGET_HEIGHT_METRES / height
    cx = (max(xs) + min(xs)) / 2.0
    cz = (max(zs) + min(zs)) / 2.0
    floor = min(ys)
    out = []
    for i in range(0, len(positions), 3):
        out.extend((
            (positions[i] - cx) * scale,
            (positions[i + 1] - floor) * scale,
            (positions[i + 2] - cz) * scale,
        ))
    return out, scale


def cluster(positions, uvs, normals, tris, cell):
    """Vertex clustering: every vertex inside one cell collapses to the cell's average.

    This is the cheapest simplification that does not punch holes in a surface. Skipping
    triangles from a 2M-triangle scan does: the mesh is dense enough that a dropped triangle
    leaves a visible gap, while collapsing nearby vertices keeps every triangle present and
    only coarsens the detail.

    THE UV IS PART OF THE CELL KEY, and that is not a detail. A body mesh is an atlas: the
    left arm and the right calf can sit next to each other in texture space while being
    nowhere near each other in space, and two vertices on either side of a seam share a
    position but not a UV. Keying on position alone merges those into one vertex with an
    averaged UV, which paints patches of the wrong limb across the body and turns every seam
    into a smear. Keying on position AND a quantised UV keeps each island's vertices to
    themselves, so the simplification coarsens the surface without moving the texture.
    """
    cell = max(cell, 1e-5)
    # Coarse on purpose. One texel of a 4096 atlas is 1/4096 of the range, so a fine bucket gives
    # every vertex its own key and nothing ever merges: that produced a 33 MB mesh with 970k
    # vertices and then threw away 90 percent of its triangles to fit the budget, which is holes.
    # A 256 bucket is 16 texels at 4K and a quarter of that at the shipped 1K texture, far below
    # what a portrait can resolve, while still keeping separate islands apart.
    uv_cell = 256.0
    sums = {}
    remap = {}
    for index in range(0, len(positions) // 3):
        key = (
            int(positions[index * 3] / cell),
            int(positions[index * 3 + 1] / cell),
            int(positions[index * 3 + 2] / cell),
            int(uvs[index * 2] * uv_cell),
            int(uvs[index * 2 + 1] * uv_cell),
        )
        target = remap.get(key)
        if target is None:
            target = len(sums)
            remap[key] = target
            sums[target] = [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0]
        acc = sums[target]
        acc[0] += positions[index * 3]
        acc[1] += positions[index * 3 + 1]
        acc[2] += positions[index * 3 + 2]
        acc[3] += uvs[index * 2]
        acc[4] += uvs[index * 2 + 1]
        acc[5] += normals[index * 3]
        acc[6] += normals[index * 3 + 1]
        acc[7] += normals[index * 3 + 2]
        acc[9] += 1

    out_positions, out_uvs, out_normals = [], [], []
    for target in range(len(sums)):
        acc = sums[target]
        n = acc[9] or 1
        out_positions.extend((acc[0] / n, acc[1] / n, acc[2] / n))
        out_uvs.extend((acc[3] / n, acc[4] / n))
        nx, ny, nz = acc[5] / n, acc[6] / n, acc[7] / n
        length = (nx * nx + ny * ny + nz * nz) ** 0.5 or 1.0
        out_normals.extend((nx / length, ny / length, nz / length))

    out_tris = []
    for i in range(0, len(tris), 3):
        a = remap[(
            int(positions[tris[i] * 3] / cell), int(positions[tris[i] * 3 + 1] / cell),
            int(positions[tris[i] * 3 + 2] / cell),
            int(uvs[tris[i] * 2] * uv_cell), int(uvs[tris[i] * 2 + 1] * uv_cell))]
        b = remap[(
            int(positions[tris[i + 1] * 3] / cell), int(positions[tris[i + 1] * 3 + 1] / cell),
            int(positions[tris[i + 1] * 3 + 2] / cell),
            int(uvs[tris[i + 1] * 2] * uv_cell), int(uvs[tris[i + 1] * 2 + 1] * uv_cell))]
        c = remap[(
            int(positions[tris[i + 2] * 3] / cell), int(positions[tris[i + 2] * 3 + 1] / cell),
            int(positions[tris[i + 2] * 3 + 2] / cell),
            int(uvs[tris[i + 2] * 2] * uv_cell), int(uvs[tris[i + 2] * 2 + 1] * uv_cell))]
        if a == b or b == c or a == c:
            continue
        out_tris.extend((a, b, c))
    return out_positions, out_uvs, out_normals, out_tris


def decimate(positions, uvs, normals, tris, limit):
    """Cluster at a cell size that lands under [limit] triangles, then cap any remainder."""
    if len(tris) // 3 <= limit:
        return positions, uvs, normals, tris, 0, 0.0
    height = max(positions[1::3]) - min(positions[1::3])
    best = None
    for divisions in (400, 340, 300, 260, 220, 190, 160, 130, 110):
        cell = height / divisions
        candidate = cluster(positions, uvs, normals, tris, cell)
        best = (candidate, cell)
        if len(candidate[3]) // 3 <= limit:
            break
    (p, u, n, t), cell = best
    dropped = 0
    if len(t) // 3 > limit:
        stride = (len(t) // 3) / float(limit)
        kept = []
        i = 0.0
        while int(i) < len(t) // 3:
            kept.extend(t[int(i) * 3:int(i) * 3 + 3])
            i += stride
        dropped = len(t) // 3 - len(kept) // 3
        t = kept
    return p, u, n, t, dropped, cell


# ── PNG ─────────────────────────────────────────────────────────────────────

def read_png(path):
    """Minimal RGBA PNG reader: enough for the 8-bit textures this model ships with."""
    with open(path, "rb") as f:
        data = f.read()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("not a PNG")
    pos = 8
    width = height = 0
    colour = depth = 0
    idat = b""
    palette = None
    while pos < len(data):
        length = struct.unpack(">I", data[pos:pos + 4])[0]
        kind = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + length]
        pos += 12 + length
        if kind == b"IHDR":
            width, height, depth, colour, _, _, interlace = struct.unpack(">IIBBBBB", chunk)
            if interlace:
                raise ValueError("interlaced PNG is not supported")
        elif kind == b"PLTE":
            palette = chunk
        elif kind == b"IDAT":
            idat += chunk
        elif kind == b"IEND":
            break
    raw = zlib.decompress(idat)
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[colour]
    if depth != 8:
        raise ValueError("only 8-bit PNG is supported, got %d" % depth)
    stride = width * channels
    out = bytearray(width * height * 3)
    previous = bytearray(stride)
    offset = 0
    for y in range(height):
        filt = raw[offset]
        offset += 1
        line = bytearray(raw[offset:offset + stride])
        offset += stride
        if filt == 1:
            for i in range(channels, stride):
                line[i] = (line[i] + line[i - channels]) & 0xFF
        elif filt == 2:
            for i in range(stride):
                line[i] = (line[i] + previous[i]) & 0xFF
        elif filt == 3:
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                line[i] = (line[i] + ((left + previous[i]) >> 1)) & 0xFF
        elif filt == 4:
            for i in range(stride):
                a = line[i - channels] if i >= channels else 0
                b = previous[i]
                c = previous[i - channels] if i >= channels else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pred = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pred) & 0xFF
        row = y * width * 3
        if colour == 2:
            out[row:row + width * 3] = line
        elif colour == 6:
            for x in range(width):
                out[row + x * 3:row + x * 3 + 3] = line[x * 4:x * 4 + 3]
        elif colour == 0:
            for x in range(width):
                v = line[x]
                out[row + x * 3:row + x * 3 + 3] = bytes((v, v, v))
        elif colour == 3:
            for x in range(width):
                i = line[x] * 3
                out[row + x * 3:row + x * 3 + 3] = palette[i:i + 3]
        previous = line
    return width, height, out


def write_png(path, width, height, rgb):
    def chunk(kind, payload):
        return (struct.pack(">I", len(payload)) + kind + payload +
                struct.pack(">I", zlib.crc32(kind + payload) & 0xFFFFFFFF))

    raw = bytearray()
    for y in range(height):
        raw.append(0)
        raw.extend(rgb[y * width * 3:(y + 1) * width * 3])
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n")
        f.write(chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)))
        f.write(chunk(b"IDAT", zlib.compress(bytes(raw), 9)))
        f.write(chunk(b"IEND", b""))


def downscale_png(src, dst, size=1024):
    width, height, rgb = read_png(src)
    scale = max(1, width // size)
    out_w = max(1, width // scale)
    out_h = max(1, height // scale)
    out = bytearray(out_w * out_h * 3)
    for y in range(out_h):
        for x in range(out_w):
            r = g = b = 0
            for dy in range(scale):
                sy = y * scale + dy
                base = (sy * width + x * scale) * 3
                for dx in range(scale):
                    i = base + dx * 3
                    r += rgb[i]
                    g += rgb[i + 1]
                    b += rgb[i + 2]
            n = scale * scale
            o = (y * out_w + x) * 3
            out[o] = r // n
            out[o + 1] = g // n
            out[o + 2] = b // n
    write_png(dst, out_w, out_h, out)
    return out_w, out_h


# ── Commands ────────────────────────────────────────────────────────────────

def inspect():
    version, roots = parse_fbx(os.path.join(SOURCE_DIR, FBX_NAME))
    print("version", version)
    for root in roots:
        print("root", root.name, len(root.children))
    objs = objects(roots)
    counts = {}
    for o in objs.values():
        counts[o.name] = counts.get(o.name, 0) + 1
    print("objects", counts)
    geom, model = find_geometry(roots)
    print("geometry", geom.props[1] if len(geom.props) > 1 else "")
    print("model", model.props[1] if model is not None and len(model.props) > 1 else None)
    verts = _array(geom, "Vertices")
    pvi = _array(geom, "PolygonVertexIndex")
    print("vertices", len(verts) // 3, "polygon indices", len(pvi))
    print("uv", len(_array(geom, "UV") or []) // 2, "uv index", len(_array(geom, "UVIndex") or []))
    print("normals", len(_array(geom, "Normals") or []) // 3)
    props = properties70(model) if model else {}
    print("model props", {k: v for k, v in props.items() if "Lcl" in k or "Geometric" in k})
    xs, ys, zs = verts[0::3], verts[1::3], verts[2::3]
    print("bounds x", min(xs), max(xs), "y", min(ys), max(ys), "z", min(zs), max(zs))


def convert():
    version, roots = parse_fbx(os.path.join(SOURCE_DIR, FBX_NAME))
    geom, model = find_geometry(roots)
    positions, uvs, normals, tris = extract(geom, model)
    positions, note = orient(positions)
    positions, scale = normalise(positions)
    positions, normals = face_camera(positions, normals)
    positions, uvs, normals, tris, dropped, cell = decimate(positions, uvs, normals, tris, MAX_TRIANGLES)

    # THE SEAMS ARE SLITS. Clustering averages positions per cell, so the two sides of an atlas
    # seam end up a fraction of a millimetre apart and the background shows through as a dark line
    # down the torso and legs. Snapping coincident positions together closes them and leaves every
    # island's UV alone.
    from weld_sammesh import weld
    welded = weld(np.array(positions, dtype=np.float64).reshape(-1, 3), 0.0015)
    positions = welded.reshape(-1).tolist()

    payload = bytearray()
    payload.extend(MAGIC)
    payload.extend(struct.pack("<I", VERSION))
    payload.extend(struct.pack("<I", len(positions) // 3))
    payload.extend(struct.pack("<I", len(tris)))
    payload.extend(struct.pack("<%df" % len(positions), *positions))
    payload.extend(struct.pack("<%df" % len(uvs), *uvs))
    payload.extend(struct.pack("<%df" % len(normals), *normals))
    payload.extend(struct.pack("<%dI" % len(tris), *tris))

    for folder in OUT_DIRS:
        os.makedirs(folder, exist_ok=True)
        with open(os.path.join(folder, "sam.sammesh"), "wb") as f:
            f.write(payload)
        # SHADED, NOT DIFFUSE. The FBX's own material connects this mesh to shaded.png (its
        # emission colour texture), and the UV atlas it ships with belongs to that image. Rendering
        # with texture_diffuse.png painted large patches of the wrong limb across the body, which
        # is what a mismatched atlas looks like. texture_diffuse remains the source for the base
        # mesh variant, so it is left untouched on disk.
        atlas_path = os.path.join(folder, "sam_diffuse.png")
        texture_size = downscale_png(os.path.join(SOURCE_DIR, "shaded.png"), atlas_path, 1024)
        # THE GAPS BETWEEN ISLANDS. The baked atlas leaves the space between UV islands unpainted,
        # and bilinear sampling at an island border reaches into that space: it drew thin dark lines
        # down the abdomen, along the arms and over the legs. The UVs are in hand right here, so the
        # gaps are painted with the colour at the nearest island edge instead of being left blank.
        from dilate_sam_texture import coverage, dilate
        atlas = np.asarray(Image.open(atlas_path).convert("RGB"))
        mask = coverage(np.array(uvs, dtype=float).reshape(-1, 2),
                        np.array(tris, dtype=np.int64).reshape(-1, 3), atlas.shape[0])
        Image.fromarray(dilate(atlas, mask, 8)).save(atlas_path, "PNG", optimize=True)
        print("wrote", folder, len(payload), "bytes mesh, texture", texture_size,
              "bleed", round(mask.mean() * 100, 1), "%")

    print("axis", note, "scale", round(scale, 4), "cell", round(cell, 5),
          "triangles", len(tris) // 3, "dropped", dropped, "vertices", len(positions) // 3)


if __name__ == "__main__":
    command = sys.argv[1] if len(sys.argv) > 1 else "convert"
    if command == "inspect":
        inspect()
    else:
        convert()
