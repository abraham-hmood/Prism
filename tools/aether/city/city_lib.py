"""
The city's module library: every repeated piece of a Manhattan street, modelled once as real geometry and instanced
by the thousand (city_gen.py places them with Geometry Nodes, so memory stays flat however far the city runs).

Facade modules are in facade-local metres: x runs along the wall (0..width), z up (0..storey height), the wall's face is
y = 0 and the street is -y. Props stand on z = 0, centred, facing -y.

Detail is geometry where it changes the silhouette or the light -- rusticated stone blocks with chamfered joints, window
reveals 25 cm deep, profiled sills with drips, lintels with keystones, sashes and muntins, mullion extrusions, dentils
and modillions, water-tower staves -- and scanned PBR texture (city_mat.py) below that. Windows have rooms behind them
(walls, floor, a desk, a ceiling light that the mood switches on), so glass shows depth, not a flat colour.

`build(mats)` makes every module into collection 02_MODULE_LIBRARY, named "M000_..." in instancing order (Geometry
Nodes picks children of a collection by index, alphabetically).
"""
import math
import random

import bmesh
import bpy
from mathutils import Matrix, Vector

LIB = "02_MODULE_LIBRARY"
STOREY = 3.4


class Mesh:
    """A module under construction: one bmesh, its materials by slot."""

    def __init__(self, name):
        self.name = name
        self.bm = bmesh.new()
        self.slots = []

    def slot(self, mat):
        if mat not in self.slots:
            self.slots.append(mat)
        return self.slots.index(mat)

    def _tag(self, faces, mat):
        i = self.slot(mat)
        for f in faces:
            f.material_index = i
            f.smooth = False

    def box(self, x0, y0, z0, x1, y1, z1, mat, bevel=0.0, segments=1):
        r = bmesh.ops.create_cube(self.bm, size=1.0)
        vs = r["verts"]
        sx, sy, sz = x1 - x0, y1 - y0, z1 - z0
        bmesh.ops.transform(self.bm, matrix=Matrix.Translation(((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2)) @ Matrix.Diagonal((sx, sy, sz, 1)), verts=vs)
        faces = list({f for v in vs for f in v.link_faces})
        if bevel > 0:
            edges = list({e for v in vs for e in v.link_edges})
            res = bmesh.ops.bevel(self.bm, geom=vs + edges, offset=min(bevel, min(sx, sy, sz) * 0.45), segments=segments, affect="EDGES", profile=0.5)
            faces = list({f for v in vs if v.is_valid for f in v.link_faces} | set(res.get("faces", [])))
        self._tag([f for f in faces if f.is_valid], mat)
        return faces

    def prism(self, profile, x0, x1, mat):
        """A profile [(y, z), ...] (closed, counter-clockwise seen from -x) swept along x from x0 to x1."""
        a = [self.bm.verts.new((x0, y, z)) for y, z in profile]
        b = [self.bm.verts.new((x1, y, z)) for y, z in profile]
        n = len(profile)
        faces = [self.bm.faces.new((a[i], a[(i + 1) % n], b[(i + 1) % n], b[i])) for i in range(n)]
        faces.append(self.bm.faces.new(list(reversed(a))))
        faces.append(self.bm.faces.new(b))
        self._tag(faces, mat)
        return faces

    def cyl(self, centre, radius, depth, mat, axis="Z", segs=16, radius2=None):
        r = bmesh.ops.create_cone(self.bm, cap_ends=True, segments=segs, radius1=radius, radius2=radius if radius2 is None else radius2, depth=depth)
        rot = {"Z": Matrix.Identity(4), "X": Matrix.Rotation(math.pi / 2, 4, "Y"), "Y": Matrix.Rotation(math.pi / 2, 4, "X")}[axis]
        bmesh.ops.transform(self.bm, matrix=Matrix.Translation(centre) @ rot, verts=r["verts"])
        faces = list({f for v in r["verts"] for f in v.link_faces})
        self._tag(faces, mat)
        for f in faces:
            f.smooth = True
        return faces

    def lathe(self, prof, mat, segs=24, at=(0, 0, 0)):
        """A surface of revolution: [(radius, z), ...] bottom to top."""
        rings = []
        for r, z in prof:
            rings.append([self.bm.verts.new((at[0] + r * math.cos(2 * math.pi * k / segs), at[1] + r * math.sin(2 * math.pi * k / segs), at[2] + z)) for k in range(segs)])
        faces = []
        for i in range(len(rings) - 1):
            for k in range(segs):
                faces.append(self.bm.faces.new((rings[i][k], rings[i][(k + 1) % segs], rings[i + 1][(k + 1) % segs], rings[i + 1][k])))
        faces.append(self.bm.faces.new(list(reversed(rings[0]))))
        faces.append(self.bm.faces.new(rings[-1]))
        self._tag(faces, mat)
        for f in faces:
            f.smooth = True
        return faces

    def blob(self, centre, radius, mat, seed, subdiv=2, rough=0.25):
        """A lumpy sphere: shrubs, tree crowns."""
        r = bmesh.ops.create_icosphere(self.bm, subdivisions=subdiv, radius=radius)
        rnd = random.Random(seed)
        for v in r["verts"]:
            v.co *= 1.0 + rough * (rnd.random() - 0.5)
            v.co += Vector(centre)
        faces = list({f for v in r["verts"] for f in v.link_faces})
        self._tag(faces, mat)
        for f in faces:
            f.smooth = True
        return faces

    def leaves(self, centre, radii, count, mat, seed, size=0.34):
        """A crown of leaf cards: [count] small quads scattered through an ellipsoid, each facing its own way. The
        material cuts each card into a spray of leaves (alpha) and lets light through it -- the way real-time
        foliage is built, and what reads as a tree rather than a lump."""
        rnd = random.Random(seed)
        uv_quads = []
        for _ in range(count):
            # A point in the ellipsoid, denser towards its skin (where leaves catch light).
            while True:
                p = Vector((rnd.uniform(-1, 1), rnd.uniform(-1, 1), rnd.uniform(-1, 1)))
                if 0.35 < p.length <= 1.0:
                    break
            c = Vector(centre) + Vector((p.x * radii[0], p.y * radii[1], p.z * radii[2]))
            n = Vector((rnd.gauss(0, 1), rnd.gauss(0, 1), rnd.gauss(0, 1) + 0.8)).normalized()
            t = n.orthogonal().normalized(); b = n.cross(t)
            sz = size * (0.7 + 0.6 * rnd.random())
            vs = [self.bm.verts.new(c + (t * sx + b * sy) * sz) for sx, sy in ((-0.5, -0.5), (0.5, -0.5), (0.5, 0.5), (-0.5, 0.5))]
            f = self.bm.faces.new(vs)
            uv_quads.append(f)
        self._tag(uv_quads, mat)
        uv = self.bm.loops.layers.uv.verify()
        for f in uv_quads:
            for loop, (u, v) in zip(f.loops, ((0, 0), (1, 0), (1, 1), (0, 1))):
                loop[uv].uv = (u, v)
            f.smooth = True
        return uv_quads

    def finish(self, coll):
        old = bpy.data.objects.get(self.name)
        if old:
            bpy.data.objects.remove(old, do_unlink=True)
        me = bpy.data.meshes.new(self.name)
        bmesh.ops.recalc_face_normals(self.bm, faces=self.bm.faces)
        self.bm.to_mesh(me)
        self.bm.free()
        for m in self.slots:
            me.materials.append(m)
        ob = bpy.data.objects.new(self.name, me)
        coll.objects.link(ob)
        return ob


# ── Shared pieces ────────────────────────────────────────────────────────────

def rusticated(m, x0, x1, z0, z1, mats, course=0.42, joint=0.012, seed=0, proud=0.035, skip=None):
    """A wall of dressed stone blocks with chamfered joints, in courses, alternate courses offset -- the street face of
    a limestone tower. [skip] (x0, z0, x1, z1) leaves a hole for a window."""
    rnd = random.Random(seed)
    z = z0
    row = 0
    while z < z1 - 1e-3:
        h = min(course, z1 - z)
        x = x0 - (0.45 if row % 2 else 0.0)
        while x < x1 - 1e-3:
            w = 0.9 + 0.5 * rnd.random()
            a, b = max(x, x0), min(x + w, x1)
            if b - a > 0.05:
                pieces = [(a, b)]
                if skip and z + h > skip[1] and z < skip[3]:
                    pieces = [(a, min(b, skip[0])), (max(a, skip[2]), b)]
                for pa, pb in pieces:
                    if pb - pa > 0.04:
                        m.box(pa + joint, -proud * (0.8 + 0.4 * rnd.random()), z + joint, pb - joint, 0.02, z + h - joint, mats["stone"], bevel=0.018, segments=2)
            x += w
        # The joints: the wall behind the blocks, recessed.
        z += h
        row += 1
    m.box(x0, 0.0, z0, x1, 0.06, z1, mats["stone_smooth"])


def window(m, x0, x1, z0, z1, mats, depth=0.24, muntins=True, frame="frame", room=True, seed=0):
    """A window opening: stone reveals, a sash window set back, glass, and a room behind it."""
    t = 0.07
    # Reveals (the opening's sides, head and floor) running back to the frame.
    m.box(x0 - 0.02, -0.0, z0, x0, depth, z1, mats["stone_smooth"])
    m.box(x1, -0.0, z0, x1 + 0.02, depth, z1, mats["stone_smooth"])
    m.box(x0, 0.0, z1, x1, depth, z1 + 0.02, mats["stone_smooth"])
    m.box(x0, 0.0, z0 - 0.02, x1, depth, z0, mats["stone_smooth"])
    f = mats[frame]
    y = depth - 0.04
    # Outer frame, the meeting rail between two sashes, and muntins.
    m.box(x0, y, z0, x0 + t, y + 0.06, z1, f, bevel=0.008)
    m.box(x1 - t, y, z0, x1, y + 0.06, z1, f, bevel=0.008)
    m.box(x0, y, z1 - t, x1, y + 0.06, z1, f, bevel=0.008)
    m.box(x0, y, z0, x1, y + 0.06, z0 + t, f, bevel=0.008)
    mid = (z0 + z1) / 2
    m.box(x0, y - 0.02, mid - 0.035, x1, y + 0.04, mid + 0.035, f, bevel=0.008)
    if muntins:
        cx = (x0 + x1) / 2
        m.box(cx - 0.018, y - 0.01, z0, cx + 0.018, y + 0.03, z1, f)
    # Glass, just behind the frame.
    gm = bmesh.ops.create_grid(m.bm, x_segments=1, y_segments=1, size=0.5)
    bmesh.ops.transform(m.bm, matrix=Matrix.Translation(((x0 + x1) / 2, y + 0.03, (z0 + z1) / 2)) @ Matrix.Rotation(math.pi / 2, 4, "X") @ Matrix.Diagonal((x1 - x0, z1 - z0, 1, 1)), verts=gm["verts"])
    m._tag(list({fc for v in gm["verts"] for fc in v.link_faces}), mats["glass"])
    if room:
        interior(m, x0 - 0.3, x1 + 0.3, z0 - 0.85, z0 + 2.55, depth + 0.02, mats, seed)


def interior(m, x0, x1, z0, z1, y0, mats, seed=0, deep=3.2):
    """The room behind a window: walls, floor, a ceiling light (lit by the mood, a share of rooms only), a desk, a
    blind part-way down. What makes a glass facade read as a building rather than a mirror."""
    rnd = random.Random(seed)
    y1 = y0 + deep
    m.box(x0, y1, z0, x1, y1 + 0.05, z1, mats["room_wall"])
    m.box(x0 - 0.05, y0, z0, x0, y1, z1, mats["room_wall"])
    m.box(x1, y0, z0, x1 + 0.05, y1, z1, mats["room_wall"])
    m.box(x0, y0, z0 - 0.05, x1, y1, z0, mats["room_floor"])
    m.box(x0, y0, z1, x1, y1, z1 + 0.05, mats["room_wall"])
    cx = (x0 + x1) / 2
    m.box(cx - 0.6, y0 + 1.0, z1 - 0.03, cx + 0.6, y0 + 1.6, z1, mats["room_light"])
    if rnd.random() < 0.7:
        dx = cx + (rnd.random() - 0.5) * 0.8
        m.box(dx - 0.6, y0 + 1.1, z0 + 0.72, dx + 0.6, y0 + 1.8, z0 + 0.76, mats["desk"])
        for lx in (dx - 0.55, dx + 0.55):
            m.box(lx - 0.025, y0 + 1.15, z0, lx + 0.025, y0 + 1.75, z0 + 0.72, mats["black_metal"])
        m.box(dx - 0.2, y0 + 1.25, z0 + 0.76, dx + 0.2, y0 + 1.28, z0 + 1.05, mats["black_metal"])  # a monitor
    if rnd.random() < 0.5:
        down = 0.2 + 0.6 * rnd.random()
        m.box(x0 + 0.05, y0 + 0.08, z1 - (z1 - z0) * down, x1 - 0.05, y0 + 0.1, z1 - 0.02, mats["blind"])


# ── Facade modules ───────────────────────────────────────────────────────────

def stone_bay(mats, name, w=2.6, h=STOREY, seed=0, arched=False):
    m = Mesh(name)
    wx0, wx1, wz0, wz1 = 0.55, w - 0.55, 0.85, h - 0.6
    rusticated(m, 0, w, 0, h, mats, seed=seed, skip=(wx0 - 0.02, wz0 - 0.2, wx1 + 0.02, wz1 + 0.32))
    window(m, wx0, wx1, wz0, wz1, mats, seed=seed)
    # Sill: a profiled stone with a drip, projecting.
    m.prism([(0.05, wz0 - 0.16), (-0.1, wz0 - 0.16), (-0.12, wz0 - 0.13), (-0.1, wz0 - 0.1), (-0.06, wz0 - 0.02), (0.05, wz0 - 0.02)], wx0 - 0.12, wx1 + 0.12, mats["stone_smooth"])
    # Lintel with a keystone.
    m.box(wx0 - 0.1, -0.05, wz1 + 0.02, wx1 + 0.1, 0.05, wz1 + 0.3, mats["stone_smooth"], bevel=0.015, segments=2)
    cx = (wx0 + wx1) / 2
    m.prism([(-0.09, wz1 + 0.02), (-0.09, wz1 + 0.36), (0.02, wz1 + 0.36), (0.02, wz1 + 0.02)], cx - 0.12, cx + 0.12, mats["stone"])
    if arched:
        # A segmental arch of voussoirs over the lintel.
        for k in range(9):
            a0 = math.pi * (0.15 + 0.7 * k / 9); a1 = math.pi * (0.15 + 0.7 * (k + 1) / 9)
            r0, r1 = (wx1 - wx0) * 0.55, (wx1 - wx0) * 0.55 + 0.28
            ccz = wz1 - 0.15
            pts = [(cx + r0 * math.cos(a0), ccz + r0 * math.sin(a0)), (cx + r1 * math.cos(a0), ccz + r1 * math.sin(a0)),
                   (cx + r1 * math.cos(a1), ccz + r1 * math.sin(a1)), (cx + r0 * math.cos(a1), ccz + r0 * math.sin(a1))]
            vs_f = [m.bm.verts.new((x, -0.06, z)) for x, z in pts]
            vs_b = [m.bm.verts.new((x, 0.04, z)) for x, z in pts]
            fs = [m.bm.faces.new(vs_f[::-1]), m.bm.faces.new(vs_b)] + [m.bm.faces.new((vs_f[i], vs_f[(i + 1) % 4], vs_b[(i + 1) % 4], vs_b[i])) for i in range(4)]
            m._tag(fs, mats["stone"])
    return m


def brick_bay(mats, name, w=2.4, h=3.2, seed=0):
    m = Mesh(name)
    wx0, wx1, wz0, wz1 = 0.5, w - 0.5, 0.9, h - 0.55
    # Brick wall around the opening (scanned brick carries the bond; a soldier course over the window is geometry).
    m.box(0, 0, 0, w, 0.1, wz0 - 0.02, mats["brick"])
    m.box(0, 0, wz1 + 0.02, w, 0.1, h, mats["brick"])
    m.box(0, 0, wz0 - 0.02, wx0 - 0.02, 0.1, wz1 + 0.02, mats["brick"])
    m.box(wx1 + 0.02, 0, wz0 - 0.02, w, 0.1, wz1 + 0.02, mats["brick"])
    for k in range(int((wx1 - wx0 + 0.3) / 0.1)):
        x = wx0 - 0.15 + k * 0.1
        m.box(x + 0.005, -0.015, wz1 + 0.02, x + 0.095, 0.02, wz1 + 0.24, mats["brick"], bevel=0.006)
    m.box(wx0 - 0.1, -0.07, wz0 - 0.14, wx1 + 0.1, 0.05, wz0 - 0.02, mats["stone_smooth"], bevel=0.012, segments=2)
    window(m, wx0, wx1, wz0, wz1, mats, depth=0.2, seed=seed)
    return m


def glass_bay(mats, name, w=1.5, h=3.8, seed=0, spandrel=0.95):
    """A unitised curtain-wall panel: mullion extrusions with pressure caps, a transom, a spandrel of dark glass over an
    insulated back pan, vision glass, and an office behind it."""
    m = Mesh(name)
    d = 0.16
    for x in (0.0, w):
        # Mullion: a box section, a pressure plate and a snap cap outside.
        m.box(x - 0.035, 0.0, 0, x + 0.035, d, h, mats["mullion"], bevel=0.004)
        m.box(x - 0.03, -0.05, 0, x + 0.03, 0.0, h, mats["mullion"], bevel=0.01, segments=2)
    for z in (0.0, spandrel, h):
        m.box(0, 0.0, z - 0.04, w, d, z + 0.04, mats["mullion"], bevel=0.004)
        m.box(0, -0.035, z - 0.03, w, 0.0, z + 0.03, mats["mullion"], bevel=0.008)
    # Spandrel: dark glass with a back pan.
    m.box(0.035, 0.05, 0.04, w - 0.035, 0.06, spandrel - 0.04, mats["glass_tint"])
    m.box(0.035, 0.12, 0.04, w - 0.035, 0.16, spandrel - 0.04, mats["black_metal"])
    # Vision glass.
    gm = bmesh.ops.create_grid(m.bm, x_segments=1, y_segments=1, size=0.5)
    bmesh.ops.transform(m.bm, matrix=Matrix.Translation((w / 2, 0.06, (spandrel + h) / 2)) @ Matrix.Rotation(math.pi / 2, 4, "X") @ Matrix.Diagonal((w - 0.07, h - spandrel - 0.08, 1, 1)), verts=gm["verts"])
    m._tag(list({fc for v in gm["verts"] for fc in v.link_faces}), mats["glass_tint"])
    interior(m, 0.0, w, 0.0, h - 0.4, 0.2, mats, seed, deep=4.0)
    return m


def storefront(mats, name, w=5.2, h=4.6, seed=0):
    m = Mesh(name)
    rnd = random.Random(seed)
    # Granite piers and plinth, a black fascia sign band, a bulkhead, glazing on a transom bar, a recessed door.
    m.box(0, -0.12, 0, 0.45, 0.1, h, mats["granite"], bevel=0.02, segments=2)
    m.box(w - 0.45, -0.12, 0, w, 0.1, h, mats["granite"], bevel=0.02, segments=2)
    m.box(0.45, -0.08, 0, w - 0.45, 0.1, 0.45, mats["granite"], bevel=0.015)
    m.box(0, -0.18, h - 0.95, w, 0.1, h - 0.15, mats["black_metal"], bevel=0.01)
    m.box(0, -0.22, h - 0.2, w, 0.1, h, mats["stone_smooth"], bevel=0.02, segments=2)
    for x in (1.6, w - 1.6):
        m.box(x - 0.03, 0.04, 0.45, x + 0.03, 0.1, h - 0.95, mats["bronze"])
    m.box(0.45, 0.04, h - 1.6, w - 0.45, 0.1, h - 1.54, mats["bronze"])
    gm = bmesh.ops.create_grid(m.bm, x_segments=1, y_segments=1, size=0.5)
    bmesh.ops.transform(m.bm, matrix=Matrix.Translation((w / 2, 0.07, (0.45 + h - 0.95) / 2)) @ Matrix.Rotation(math.pi / 2, 4, "X") @ Matrix.Diagonal((w - 0.9, h - 1.4, 1, 1)), verts=gm["verts"])
    m._tag(list({fc for v in gm["verts"] for fc in v.link_faces}), mats["glass"])
    # The shop: deeper, brighter, shelves.
    interior(m, 0.45, w - 0.45, 0.0, h - 1.0, 0.12, mats, seed, deep=5.5)
    for k in range(3):
        m.box(0.8, 3.5 + k * 0.6, 0, w - 0.8, 3.7 + k * 0.6, 1.4 + 0.3 * rnd.random(), mats["desk"])
    if rnd.random() < 0.6:
        # An awning on its frame.
        m.prism([(-0.02, h - 1.0), (-1.3, h - 1.75), (-1.3, h - 1.82), (-0.02, h - 1.07)], 0.5, w - 0.5, mats["shed_green"])
    return m


def cornice(mats, name, w=2.6):
    """A crowning cornice: bed mouldings, a dentil course, modillion brackets under a deep corona, and a cyma."""
    m = Mesh(name)
    m.prism([(0.1, 0.0), (-0.05, 0.0), (-0.05, 0.12), (-0.1, 0.16), (-0.1, 0.24), (0.1, 0.24)], 0, w, mats["stone_smooth"])
    for k in range(int(w / 0.13)):
        x = k * 0.13 + 0.02
        m.box(x, -0.17, 0.24, x + 0.08, -0.08, 0.36, mats["stone_smooth"])
    m.prism([(0.1, 0.24), (-0.1, 0.24), (-0.1, 0.38), (0.1, 0.38)], 0, w, mats["stone_smooth"])
    for k in range(int(w / 0.65)):
        x = k * 0.65 + 0.25
        m.prism([(-0.1, 0.38), (-0.55, 0.62), (-0.55, 0.7), (-0.1, 0.7)], x, x + 0.14, mats["stone"])
    m.prism([(0.1, 0.7), (-0.65, 0.7), (-0.68, 0.73), (-0.68, 0.86), (-0.6, 0.9), (0.1, 0.9)], 0, w, mats["stone_smooth"])
    m.prism([(0.1, 0.9), (-0.6, 0.9), (-0.66, 0.96), (-0.7, 1.04), (-0.66, 1.1), (0.1, 1.1)], 0, w, mats["stone_smooth"])
    return m


def quoin(mats, name, w=0.9, h=STOREY, seed=0):
    m = Mesh(name)
    z = 0.0
    k = 0
    while z < h - 1e-3:
        hh = min(0.42, h - z)
        ww = w if k % 2 == 0 else w * 0.65
        m.box(0.0, -0.07, z + 0.012, ww, 0.05, z + hh - 0.012, mats["stone"], bevel=0.025, segments=2)
        z += hh
        k += 1
    m.box(0, 0.0, 0, w, 0.06, h, mats["stone_smooth"])
    return m


def blank_stone(mats, name, w=2.6, h=STOREY, seed=0):
    m = Mesh(name)
    rusticated(m, 0, w, 0, h, mats, seed=seed, proud=0.02)
    return m


# ── Roofs ───────────────────────────────────────────────────────────────────

def hvac(mats, name, seed=0):
    m = Mesh(name)
    m.box(-1.2, -0.8, 0, 1.2, 0.8, 1.5, mats["steel"], bevel=0.03)
    for i in range(2):
        cx = -0.6 + i * 1.2
        m.cyl((cx, 0, 1.55), 0.45, 0.1, mats["black_metal"], segs=24)
        for k in range(6):
            a = k * math.pi / 3
            m.box(cx - 0.02, -0.02, 1.56, cx + 0.02, 0.4, 1.6, mats["steel"])
    for k in range(10):
        m.box(-1.2, -0.81, 0.15 + k * 0.12, 1.2, -0.79, 0.19 + k * 0.12, mats["black_metal"])
    return m


def water_tower(mats, name):
    """The New York rooftop water tank: wooden staves bound with steel hoops, a conical cap, on a steel frame."""
    m = Mesh(name)
    r, base, tank = 1.9, 4.0, 4.2
    for k in range(4):
        a = math.pi / 4 + k * math.pi / 2
        x, y = 1.6 * math.cos(a), 1.6 * math.sin(a)
        m.box(x - 0.1, y - 0.1, 0, x + 0.1, y + 0.1, base, mats["black_metal"])
    for z in (1.4, 2.8):
        for k in range(4):
            a0 = math.pi / 4 + k * math.pi / 2; a1 = a0 + math.pi / 2
            p0 = Vector((1.6 * math.cos(a0), 1.6 * math.sin(a0), z)); p1 = Vector((1.6 * math.cos(a1), 1.6 * math.sin(a1), z))
            mid = (p0 + p1) / 2; ln = (p1 - p0).length
            fs = m.box(-ln / 2, -0.04, -0.04, ln / 2, 0.04, 0.04, mats["black_metal"])
            vs = list({v for f in fs for v in f.verts})
            ang = math.atan2(p1.y - p0.y, p1.x - p0.x)
            bmesh.ops.transform(m.bm, matrix=Matrix.Translation(mid) @ Matrix.Rotation(ang, 4, "Z"), verts=vs)
    m.box(-2.2, -2.2, base - 0.1, 2.2, 2.2, base, mats["wood_tank"])
    for k in range(28):
        a = 2 * math.pi * k / 28
        fs = m.box(-0.2, -0.04, 0, 0.2, 0.04, tank, mats["wood_tank"])
        vs = list({v for f in fs for v in f.verts})
        bmesh.ops.transform(m.bm, matrix=Matrix.Translation((r * math.cos(a), r * math.sin(a), base)) @ Matrix.Rotation(a + math.pi / 2, 4, "Z"), verts=vs)
    for z in (0.4, 1.2, 2.0, 2.8, 3.6):
        m.cyl((0, 0, base + z), r + 0.06, 0.05, mats["black_metal"], segs=32)
    m.cyl((0, 0, base + tank + 0.7), r + 0.25, 1.4, mats["wood_tank"], segs=28, radius2=0.08)
    m.cyl((0, 0, base + tank + 1.45), 0.08, 0.2, mats["black_metal"], segs=8)
    return m


# ── Street ───────────────────────────────────────────────────────────────────

def scaffold_shed(mats, name, length=6.0, depth=2.5, height=3.3):
    """A sidewalk shed: steel posts and beams, a plywood deck, a painted green parapet -- over the pavement in front of a
    building under repair."""
    m = Mesh(name)
    for x in [i * 2.0 for i in range(int(length / 2.0) + 1)]:
        for y in (-depth, -0.15):
            m.box(x - 0.05, y - 0.05, 0, x + 0.05, y + 0.05, height, mats["shed_green"])
            m.box(x - 0.18, y - 0.18, 0, x + 0.18, y + 0.18, 0.02, mats["steel"])
        m.box(x - 0.06, -depth, height - 0.3, x + 0.06, -0.15, height - 0.18, mats["shed_green"])
    m.box(0, -depth - 0.06, height - 0.18, length, 0.0, height, mats["shed_green"])
    m.box(0, -depth - 0.08, height, length, -depth - 0.03, height + 1.0, mats["shed_green"], bevel=0.01)
    for x in [i * 1.2 for i in range(int(length / 1.2))]:
        m.box(x + 0.02, -depth - 0.09, height + 0.05, x + 1.18, -depth - 0.085, height + 0.95, mats["shed_green"])
    # Work lights under the deck.
    for x in [i * 2.0 + 1.0 for i in range(int(length / 2.0))]:
        m.box(x - 0.3, -depth / 2 - 0.05, height - 0.22, x + 0.3, -depth / 2 + 0.05, height - 0.18, mats["lamp"])
    return m


def streetlight(mats, name):
    """A New York cobra-head: a tapered steel pole on a base, a curved davit arm, the luminaire."""
    m = Mesh(name)
    m.lathe([(0.2, 0), (0.2, 0.3), (0.16, 0.36), (0.12, 0.6), (0.1, 6.0), (0.07, 7.2), (0.06, 7.4)], mats["pole_grey"], segs=16)
    pts = [Vector((0, 0, 7.2)) + Vector((0, -math.sin(t * math.pi / 2) * 2.2, math.sin(t * math.pi) * 0.5 + (1 - math.cos(t * math.pi / 2)) * 0.2)) for t in [i / 10 for i in range(11)]]
    for a, b in zip(pts, pts[1:]):
        d = b - a
        fs = m.cyl((0, 0, 0), 0.05, d.length, mats["pole_grey"], segs=10)
        vs = list({v for f in fs for v in f.verts})
        rot = d.to_track_quat("Z", "Y").to_matrix().to_4x4()
        bmesh.ops.transform(m.bm, matrix=Matrix.Translation((a + b) / 2) @ rot, verts=vs)
    e = pts[-1]
    m.lathe([(0.0, -0.05), (0.22, 0.0), (0.26, 0.12), (0.2, 0.22), (0.0, 0.24)], mats["pole_grey"], segs=20, at=(e.x, e.y - 0.35, e.z - 0.2))
    m.box(e.x - 0.18, e.y - 0.62, e.z - 0.24, e.x + 0.18, e.y - 0.1, e.z - 0.2, mats["lamp"])
    return m


def traffic_light(mats, name):
    m = Mesh(name)
    m.lathe([(0.17, 0), (0.17, 0.4), (0.12, 0.5), (0.1, 5.5), (0.09, 5.7)], mats["black_metal"], segs=16)
    m.box(-0.06, -5.0, 5.3, 0.06, 0.0, 5.42, mats["black_metal"], bevel=0.02)
    for y, z in ((-4.4, 4.4), (-2.2, 4.4), (0.0, 2.6)):
        m.box(-0.18, y - 0.18, z, 0.18, y + 0.18, z + 1.0, mats["black_metal"], bevel=0.02, segments=2)
        for k, mat in enumerate(("signal", "black_metal", "black_metal")):
            cz = z + 0.83 - k * 0.32
            m.cyl((-0.19, y, cz), 0.11, 0.02, mats[mat], axis="X", segs=20)
            m.box(-0.36, y - 0.13, cz + 0.09, -0.19, y + 0.13, cz + 0.12, mats["black_metal"])
    m.box(-0.02, -1.6, 3.2, 0.02, -0.6, 3.5, mats["sign"])
    return m


def planter(mats, name, seed=0):
    m = Mesh(name)
    m.lathe([(0.32, 0), (0.36, 0.05), (0.48, 0.62), (0.52, 0.68), (0.5, 0.72), (0.0, 0.72)], mats["pot"], segs=28)
    m.cyl((0, 0, 0.66), 0.45, 0.04, mats["soil"], segs=24)
    rnd = random.Random(seed)
    m.leaves((0, 0, 1.0), (0.5, 0.5, 0.38), 420, mats["leaf_card"], seed, size=0.16)
    return m


def bollard(mats, name):
    m = Mesh(name)
    m.lathe([(0.12, 0), (0.12, 0.85), (0.11, 0.9), (0.06, 0.95), (0.0, 0.96)], mats["steel"], segs=20)
    return m


def hydrant(mats, name):
    m = Mesh(name)
    m.lathe([(0.17, 0), (0.17, 0.08), (0.13, 0.1), (0.13, 0.62), (0.16, 0.66), (0.16, 0.72), (0.11, 0.78), (0.05, 0.86), (0.0, 0.88)], mats["paint_yellow"], segs=20)
    for ang in (0, math.pi):
        m.cyl((0.18 * math.cos(ang), 0.18 * math.sin(ang), 0.48), 0.05, 0.12, mats["paint_yellow"], axis="X", segs=12)
    m.cyl((0, -0.18, 0.48), 0.07, 0.12, mats["paint_yellow"], axis="Y", segs=12)
    return m


def trash_can(mats, name):
    """A New York litter basket: a steel-slatted drum on a ring base, with a rim and a liner."""
    m = Mesh(name)
    m.lathe([(0.22, 0), (0.22, 0.06), (0.0, 0.06)], mats["black_metal"], segs=24)
    m.lathe([(0.0, 0.1), (0.25, 0.1), (0.29, 0.86), (0.0, 0.86)], mats["black_metal"], segs=24)
    for k in range(24):
        a = 2 * math.pi * k / 24
        fs = m.box(-0.015, -0.006, 0.08, 0.015, 0.006, 0.9, mats["shed_green"])
        vs = list({v for f in fs for v in f.verts})
        for v in vs:
            r = 0.255 + 0.04 * (v.co.z - 0.08) / 0.82
            v.co.y += r
        bmesh.ops.transform(m.bm, matrix=Matrix.Rotation(a, 4, "Z"), verts=vs)
    for z in (0.12, 0.5, 0.88):
        r = 0.26 + 0.04 * (z - 0.08) / 0.82
        m.lathe([(r, z - 0.015), (r + 0.015, z), (r, z + 0.015)], mats["shed_green"], segs=32)
    return m


def bike_rack(mats, name):
    m = Mesh(name)
    for x in (-0.6, 0.0, 0.6):
        for k in range(12):
            a0 = math.pi * k / 12; a1 = math.pi * (k + 1) / 12
            p0 = Vector((x, 0.35 * math.cos(a0), 0.55 + 0.35 * math.sin(a0) - 0.35 * (1 - math.sin(a0)) * 0))
            p1 = Vector((x, 0.35 * math.cos(a1), 0.55 + 0.35 * math.sin(a1)))
            d = p1 - p0
            fs = m.cyl((0, 0, 0), 0.025, d.length, mats["steel"], segs=8)
            bmesh.ops.transform(m.bm, matrix=Matrix.Translation((p0 + p1) / 2) @ d.to_track_quat("Z", "Y").to_matrix().to_4x4(), verts=list({v for f in fs for v in f.verts}))
        for y in (-0.35, 0.35):
            m.cyl((x, y, 0.28), 0.025, 0.56, mats["steel"], segs=8)
    return m


def sign_pole(mats, name):
    m = Mesh(name)
    m.cyl((0, 0, 1.6), 0.03, 3.2, mats["pole_grey"], segs=10)
    m.box(-0.02, -0.45, 2.8, 0.02, 0.45, 3.05, mats["sign"], bevel=0.01)
    m.box(-0.45, -0.02, 2.5, 0.45, 0.02, 2.75, mats["sign"], bevel=0.01)
    return m


def street_tree(mats, name, seed=0):
    m = Mesh(name)
    rnd = random.Random(seed)
    m.lathe([(0.16, 0), (0.12, 0.4), (0.11, 2.6), (0.08, 3.4)], mats["bark"], segs=12)
    # Branches: thinner as they go, each bending up and out in two segments, more of them towards the crown.
    tips = []
    for k in range(14):
        a = rnd.random() * 2 * math.pi
        base = Vector((0, 0, 2.3 + rnd.random() * 1.2))
        mid = base + Vector((0.6 * math.cos(a), 0.6 * math.sin(a), 0.7 + 0.4 * rnd.random()))
        top = mid + Vector((0.7 * math.cos(a + 0.4), 0.7 * math.sin(a + 0.4), 0.6 + 0.6 * rnd.random()))
        for p0, p1, r0, r1 in ((base, mid, 0.045, 0.028), (mid, top, 0.028, 0.01)):
            d = p1 - p0
            fs = m.cyl((0, 0, 0), r0, d.length, mats["bark"], segs=7, radius2=r1)
            bmesh.ops.transform(m.bm, matrix=Matrix.Translation((p0 + p1) / 2) @ d.to_track_quat("Z", "Y").to_matrix().to_4x4(), verts=list({v for f in fs for v in f.verts}))
        tips.append(top)
    # The crown: a few clumps of leaf cards round the branch ends, so it has gaps and depth like a real canopy.
    for k, t in enumerate(tips):
        m.leaves((t.x, t.y, t.z + 0.15), (0.75, 0.75, 0.6), 240, mats["leaf_card"], seed * 57 + k, size=0.3)
    m.box(-0.6, -0.6, -0.02, 0.6, 0.6, 0.06, mats["black_metal"])
    return m


def car(mats, name, paint="carpaint", length=4.8, width=1.85, height=1.45, taxi=False, suv=False):
    """A car: a bevelled body and glasshouse, wheel arches with tyres and rims, head and tail lights (lit at dusk)."""
    m = Mesh(name)
    L, W = length, width
    body_h = 0.75 if not suv else 0.95
    m.box(-L / 2, -W / 2, 0.3, L / 2, W / 2, 0.3 + body_h, mats[paint], bevel=0.16, segments=4)
    roof_l = L * (0.48 if not suv else 0.62)
    top = 0.3 + body_h
    cab = m.box(-roof_l / 2 - 0.2, -W / 2 + 0.1, top - 0.02, roof_l / 2 - 0.1, W / 2 - 0.1, height + (0.25 if suv else 0), mats["glass_tint"], bevel=0.12, segments=3)
    vs = list({v for f in cab for v in f.verts})
    for v in vs:
        if v.co.z > top + 0.1:
            v.co.x *= 0.82
            v.co.y *= 0.92
    m.box(-roof_l / 2 * 0.75, -W / 2 + 0.16, height + (0.25 if suv else 0) - 0.04, roof_l / 2 * 0.65, W / 2 - 0.16, height + (0.25 if suv else 0) + 0.02, mats[paint], bevel=0.04, segments=2)
    for x in (-L / 2 + 0.85, L / 2 - 0.85):
        for y in (-W / 2 + 0.12, W / 2 - 0.12):
            m.cyl((x, y, 0.34), 0.34, 0.24, mats["tyre"], axis="Y", segs=24)
            m.cyl((x, y + (0.125 if y > 0 else -0.125), 0.34), 0.22, 0.02, mats["chrome"], axis="Y", segs=16)
    for y in (-W / 2 + 0.25, W / 2 - 0.25):
        m.box(L / 2 - 0.02, y - 0.22, 0.75, L / 2 + 0.03, y + 0.22, 0.86, mats["head_lens"], bevel=0.02)
        m.box(-L / 2 - 0.03, y - 0.22, 0.8, -L / 2 + 0.02, y + 0.22, 0.9, mats["red_lens"], bevel=0.02)
    m.box(L / 2 - 0.04, -W / 2 + 0.5, 0.45, L / 2 + 0.02, W / 2 - 0.5, 0.65, mats["black_metal"], bevel=0.02)
    if taxi:
        m.box(-0.35, -0.15, height, 0.35, 0.15, height + 0.28, mats["paint_white"], bevel=0.04, segments=2)
    return m


def manhole(mats, name):
    m = Mesh(name)
    m.cyl((0, 0, 0.0), 0.42, 0.03, mats["black_metal"], segs=40)
    for r in (0.12, 0.22, 0.32):
        m.cyl((0, 0, 0.018), r, 0.008, mats["steel"], segs=40, radius2=r - 0.015)
    for k in range(12):
        a = k * math.pi / 6
        fs = m.box(-0.38, -0.012, 0.015, 0.38, 0.012, 0.024, mats["steel"])
        bmesh.ops.transform(m.bm, matrix=Matrix.Rotation(a, 4, "Z"), verts=list({v for f in fs for v in f.verts}))
    return m


def drain(mats, name):
    m = Mesh(name)
    m.box(-0.5, -0.25, -0.02, 0.5, 0.25, 0.0, mats["black_metal"])
    for k in range(9):
        x = -0.42 + k * 0.105
        m.box(x - 0.025, -0.22, -0.002, x + 0.025, 0.22, 0.012, mats["steel"])
    return m


def build(mats):
    """Every module, in instancing order (city_gen's MODULES names them)."""
    coll = bpy.data.collections.get(LIB) or bpy.data.collections.new(LIB)
    for ob in list(coll.objects):
        bpy.data.objects.remove(ob, do_unlink=True)
    makers = [
        lambda n: stone_bay(mats, n, seed=1), lambda n: stone_bay(mats, n, seed=2, arched=True), lambda n: brick_bay(mats, n, seed=3),
        lambda n: glass_bay(mats, n, seed=4), lambda n: glass_bay(mats, n, seed=5, spandrel=1.1), lambda n: storefront(mats, n, seed=6),
        lambda n: cornice(mats, n), lambda n: quoin(mats, n, seed=7), lambda n: blank_stone(mats, n, seed=8),
        lambda n: hvac(mats, n), lambda n: water_tower(mats, n), lambda n: scaffold_shed(mats, n),
        lambda n: streetlight(mats, n), lambda n: traffic_light(mats, n), lambda n: planter(mats, n, seed=9),
        lambda n: bollard(mats, n), lambda n: hydrant(mats, n), lambda n: trash_can(mats, n), lambda n: bike_rack(mats, n),
        lambda n: sign_pole(mats, n), lambda n: street_tree(mats, n, seed=10), lambda n: car(mats, n),
        lambda n: car(mats, n, paint="taxi", taxi=True), lambda n: car(mats, n, length=4.9, width=1.95, height=1.75, suv=True),
        lambda n: manhole(mats, n), lambda n: drain(mats, n), lambda n: storefront(mats, n, seed=11),
        lambda n: stone_bay(mats, n, seed=12), lambda n: glass_bay(mats, n, seed=13),
    ]
    names = ["stone_bay", "stone_bay_arched", "brick_bay", "glass_bay", "glass_bay_tall_spandrel", "storefront", "cornice", "quoin",
             "blank_stone", "hvac", "water_tower", "scaffold_shed", "streetlight", "traffic_light", "planter", "bollard", "hydrant",
             "trash_can", "bike_rack", "sign_pole", "street_tree", "car", "taxi", "suv", "manhole", "drain", "storefront_b",
             "stone_bay_b", "glass_bay_b"]
    out = {}
    for i, (make, nm) in enumerate(zip(makers, names)):
        # Left visible: the library collection is excluded from the view layer instead (city_gen.setup), so the
        # sources are never drawn but their instances are.
        make(f"M{i:03d}_{nm}").finish(coll)
        out[nm] = i
    return out
