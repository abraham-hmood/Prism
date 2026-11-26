"""
The infinite city: a seedable, coordinate-driven chunk generator (Blender).

    import city_gen as cg
    cg.setup()                          # collections, materials, the module library, the instancer node group
    cg.generate_chunk(0, 0)             # one chunk: a city block with its half of the streets round it
    cg.generate_around(x, y, radius)    # every chunk within radius metres of (x, y); far ones are removed
    cg.clear_chunk(0, 0); cg.clear_all()
    cg.MASTER_SEED = 7                  # another city (regenerate to see it)

A chunk (cx, cy) is one Manhattan-like block: [cx*CHUNK_X, (cx+1)*CHUNK_X) x [cy*CHUNK_Y, ...), with an avenue running
north-south along its x edges and a cross street along its y edges (half of each belongs to each neighbour, so chunks
tile seamlessly). Everything inside comes from random.Random(hash((MASTER_SEED, cx, cy))) and a smooth district field,
so a chunk is the same every time it is made and neighbouring chunks agree: same seed, same city.

Inside a chunk:
  * ground: asphalt carriageways, raised sidewalks on real curbs (bevelled granite, 15 cm), lane lines, a green bike
    lane along the avenue, crosswalks and stop bars at the corners -- one mesh;
  * buildings: lots along the block's edges, each a footprint polygon of an archetype -- a limestone tower with
    wedding-cake setbacks and a water tank, a glass curtain-wall tower, a brick walk-up, or a wedge-shaped corner
    building -- whose edges are tiled with facade modules floor by floor (storefronts at street level, quoins at the
    corners, a cornice at every roofline), on a core so nothing is see-through;
  * props: lamps, signals at the corners, planters, street trees, hydrants, bins, bike racks, manholes and drains,
    a sidewalk shed in front of some buildings.

Every repeated piece is one point of the chunk's point cloud (module index, rotation, scale) instanced by the
"CityInstancer" Geometry Nodes group from 02_MODULE_LIBRARY: a chunk with ten thousand window bays costs ten thousand
points, not ten thousand copies of a window.
"""
import math
import os
import random
import sys

import bmesh
import bpy
from mathutils import Vector

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import city_lib  # noqa: E402
import city_mat  # noqa: E402

MASTER_SEED = 1934
CHUNK_X = 190.0     # avenue to avenue
CHUNK_Y = 82.0      # street to street
AVENUE = 18.0       # curb to curb
AVE_WALK = 6.0
STREET = 11.0
ST_WALK = 4.6
CURB_H = 0.15

ROOT = "01_CITY_CHUNKS"
ENV = "03_LIGHTING_ENV"
CAMS = "04_CAMERAS"

STATE = {}


# ── Setup ───────────────────────────────────────────────────────────────────

def _coll(name, parent=None):
    c = bpy.data.collections.get(name) or bpy.data.collections.new(name)
    parent = parent or bpy.context.scene.collection
    if c.name not in parent.children:
        parent.children.link(c)
    return c


def setup(rebuild_library=False):
    sc = bpy.context.scene
    sc.unit_settings.system = "METRIC"
    for n in (ROOT, city_lib.LIB, ENV, CAMS):
        _coll(n)
    mats = city_mat.materials()
    lib = bpy.data.collections[city_lib.LIB]
    if rebuild_library or not lib.objects:
        city_lib.build(mats)
    # The library is a source of instances, never drawn itself.
    for lc in bpy.context.view_layer.layer_collection.children:
        if lc.name == city_lib.LIB:
            lc.exclude = True
    STATE["mats"] = mats
    STATE["index"] = {ob.name[5:]: i for i, ob in enumerate(sorted(lib.objects, key=lambda o: o.name))}
    _instancer()
    return STATE["index"]


def _instancer():
    """Points with "mod" (int), "rot" (euler) and "scl" (vector) become instances of the library's children."""
    ng = bpy.data.node_groups.get("CityInstancer")
    if ng:
        return ng
    ng = bpy.data.node_groups.new("CityInstancer", "GeometryNodeTree")
    ng.interface.new_socket("Geometry", in_out="INPUT", socket_type="NodeSocketGeometry")
    ng.interface.new_socket("Geometry", in_out="OUTPUT", socket_type="NodeSocketGeometry")
    n = ng.nodes
    gin = n.new("NodeGroupInput"); gout = n.new("NodeGroupOutput")
    col = n.new("GeometryNodeCollectionInfo")
    col.inputs["Collection"].default_value = bpy.data.collections[city_lib.LIB]
    col.inputs["Separate Children"].default_value = True
    col.inputs["Reset Children"].default_value = True
    inst = n.new("GeometryNodeInstanceOnPoints")
    inst.inputs["Pick Instance"].default_value = True
    mod = n.new("GeometryNodeInputNamedAttribute"); mod.data_type = "INT"; mod.inputs["Name"].default_value = "mod"
    rot = n.new("GeometryNodeInputNamedAttribute"); rot.data_type = "FLOAT_VECTOR"; rot.inputs["Name"].default_value = "rot"
    scl = n.new("GeometryNodeInputNamedAttribute"); scl.data_type = "FLOAT_VECTOR"; scl.inputs["Name"].default_value = "scl"
    e2r = n.new("FunctionNodeEulerToRotation")
    ng.links.new(gin.outputs[0], inst.inputs["Points"])
    ng.links.new(col.outputs[0], inst.inputs["Instance"])
    ng.links.new(mod.outputs["Attribute"], inst.inputs["Instance Index"])
    ng.links.new(rot.outputs["Attribute"], e2r.inputs[0])
    ng.links.new(e2r.outputs[0], inst.inputs["Rotation"])
    ng.links.new(scl.outputs["Attribute"], inst.inputs["Scale"])
    ng.links.new(inst.outputs[0], gout.inputs[0])
    return ng


# ── Determinism ─────────────────────────────────────────────────────────────

def _rng(cx, cy, salt=0):
    return random.Random(hash((MASTER_SEED, cx, cy, salt)) & 0xFFFFFFFF)


def district(x, y):
    """A smooth 0..1 field over the city: low = brick walk-ups and limestone, high = glass towers (a downtown)."""
    s = MASTER_SEED * 0.001
    v = 0.5 + 0.25 * math.sin(x * 0.0021 + s) * math.cos(y * 0.0034 - s) + 0.25 * math.sin(x * 0.0007 - y * 0.0011 + 2 * s)
    return max(0.0, min(1.0, v))


# ── Output buffers ──────────────────────────────────────────────────────────

class Out:
    def __init__(self):
        self.points = []                 # (position, module index, rotation z, scale)
        self.bm = bmesh.new()            # ground, cores and roofs
        self.slots = []

    def inst(self, name, pos, rotz=0.0, scale=(1, 1, 1)):
        self.points.append((Vector(pos), STATE["index"][name], rotz, scale))

    def _mat(self, key):
        m = STATE["mats"][key]
        if m not in self.slots:
            self.slots.append(m)
        return self.slots.index(m)

    def quad_box(self, x0, y0, z0, x1, y1, z1, key, bevel=0.0):
        r = bmesh.ops.create_cube(self.bm, size=1.0)
        from mathutils import Matrix
        bmesh.ops.transform(self.bm, matrix=Matrix.Translation(((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2)) @ Matrix.Diagonal((x1 - x0, y1 - y0, z1 - z0, 1)), verts=r["verts"])
        faces = list({f for v in r["verts"] for f in v.link_faces})
        if bevel > 0:
            edges = list({e for v in r["verts"] for e in v.link_edges})
            res = bmesh.ops.bevel(self.bm, geom=r["verts"] + edges, offset=bevel, segments=2, affect="EDGES", profile=0.5)
            faces = list({f for v in r["verts"] if v.is_valid for f in v.link_faces} | set(res.get("faces", [])))
        mi = self._mat(key)
        for f in faces:
            if f.is_valid:
                f.material_index = mi

    def prism(self, poly, z0, z1, key, top_key=None):
        """A vertical prism over polygon [poly] (CCW): walls and a top."""
        lo = [self.bm.verts.new((x, y, z0)) for x, y in poly]
        hi = [self.bm.verts.new((x, y, z1)) for x, y in poly]
        n = len(poly)
        mi = self._mat(key)
        for i in range(n):
            f = self.bm.faces.new((lo[i], lo[(i + 1) % n], hi[(i + 1) % n], hi[i])); f.material_index = mi
        top = self.bm.faces.new(hi); top.material_index = self._mat(top_key or key)


def _emit(out, cx, cy):
    """Turns a chunk's buffers into its collection: the ground mesh, and the point cloud with the instancer."""
    name = f"CHUNK_{cx}_{cy}"
    clear_chunk(cx, cy)
    coll = bpy.data.collections.new(name)
    bpy.data.collections[ROOT].children.link(coll)
    me = bpy.data.meshes.new(name + "_ground")
    out.bm.to_mesh(me); out.bm.free()
    for m in out.slots:
        me.materials.append(m)
    ground = bpy.data.objects.new(name + "_ground", me)
    coll.objects.link(ground)
    pm = bpy.data.meshes.new(name + "_points")
    pm.vertices.add(len(out.points))
    pm.vertices.foreach_set("co", [c for p in out.points for c in p[0]])
    a_mod = pm.attributes.new("mod", "INT", "POINT")
    a_rot = pm.attributes.new("rot", "FLOAT_VECTOR", "POINT")
    a_scl = pm.attributes.new("scl", "FLOAT_VECTOR", "POINT")
    a_mod.data.foreach_set("value", [p[1] for p in out.points])
    a_rot.data.foreach_set("vector", [c for p in out.points for c in (0.0, 0.0, p[2])])
    a_scl.data.foreach_set("vector", [c for p in out.points for c in p[3]])
    po = bpy.data.objects.new(name + "_instances", pm)
    coll.objects.link(po)
    md = po.modifiers.new("CityInstancer", "NODES")
    md.node_group = bpy.data.node_groups["CityInstancer"]
    coll["chunk"] = (cx, cy)
    return coll


def clear_chunk(cx, cy):
    coll = bpy.data.collections.get(f"CHUNK_{cx}_{cy}")
    if not coll:
        return
    for ob in list(coll.objects):
        data = ob.data
        bpy.data.objects.remove(ob, do_unlink=True)
        if data is not None and data.users == 0:
            bpy.data.meshes.remove(data)
    bpy.data.collections.remove(coll)


def clear_all():
    root = bpy.data.collections.get(ROOT)
    if root:
        for c in list(root.children):
            cx, cy = (int(v) for v in c.name.split("_")[1:3])
            clear_chunk(cx, cy)


def generate_around(x, y, radius):
    """Every chunk within [radius] metres of (x, y) exists afterwards; chunks beyond 1.5 x radius are removed."""
    want = set()
    for cx in range(math.floor((x - radius) / CHUNK_X), math.floor((x + radius) / CHUNK_X) + 1):
        for cy in range(math.floor((y - radius) / CHUNK_Y), math.floor((y + radius) / CHUNK_Y) + 1):
            want.add((cx, cy))
    root = bpy.data.collections[ROOT]
    for c in list(root.children):
        cx, cy = (int(v) for v in c.name.split("_")[1:3])
        mx, my = (cx + 0.5) * CHUNK_X, (cy + 0.5) * CHUNK_Y
        if (cx, cy) not in want and math.hypot(mx - x, my - y) > 1.5 * radius:
            clear_chunk(cx, cy)
    made = 0
    for cx, cy in sorted(want, key=lambda c: math.hypot((c[0] + 0.5) * CHUNK_X - x, (c[1] + 0.5) * CHUNK_Y - y)):
        if not bpy.data.collections.get(f"CHUNK_{cx}_{cy}"):
            generate_chunk(cx, cy)
            made += 1
    return made


# ── A chunk ─────────────────────────────────────────────────────────────────

def generate_chunk(cx, cy):
    if "index" not in STATE:
        setup()
    out = Out()
    x0, y0 = cx * CHUNK_X, cy * CHUNK_Y
    rnd = _rng(cx, cy)
    streets(out, x0, y0, rnd, cx, cy)
    block(out, x0, y0, rnd, cx, cy)
    props(out, x0, y0, rnd, cx, cy)
    return _emit(out, cx, cy)


def streets(out, x0, y0, rnd, cx, cy):
    ha, hs = AVENUE / 2, STREET / 2
    X1, Y1 = x0 + CHUNK_X, y0 + CHUNK_Y
    # Carriageways: the avenue along both x edges (half each), the street along both y edges.
    out.quad_box(x0, y0, -0.3, x0 + ha, Y1, 0.0, "asphalt")
    out.quad_box(X1 - ha, y0, -0.3, X1, Y1, 0.0, "asphalt")
    out.quad_box(x0 + ha, y0, -0.3, X1 - ha, y0 + hs, 0.0, "asphalt_patch")
    out.quad_box(x0 + ha, Y1 - hs, -0.3, X1 - ha, Y1, 0.0, "asphalt_patch")
    # Sidewalks on curbs.
    bx0, bx1 = x0 + ha, X1 - ha
    by0, by1 = y0 + hs, Y1 - hs
    out.quad_box(bx0 + 0.3, by0 + 0.3, -0.3, bx1 - 0.3, by1 - 0.3, CURB_H, "sidewalk")
    for (a, b, c, d) in ((bx0, by0, bx1, by0 + 0.3), (bx0, by1 - 0.3, bx1, by1), (bx0, by0, bx0 + 0.3, by1), (bx1 - 0.3, by0, bx1, by1)):
        out.quad_box(a, b, -0.3, c, d, CURB_H, "curb", bevel=0.03)
    # Markings: the avenue's lane lines (dashed), a green bike lane with its white edge, the street's centre line,
    # crosswalk bars and stop lines at the corners.
    z = 0.004
    for lane in (3.3, 6.6):
        yy = y0 + 2.0
        while yy < Y1 - 2.0:
            for xe in (x0 + lane - 0.06, X1 - lane - 0.06):
                if hs + 3.5 < yy - y0 < CHUNK_Y - hs - 3.5:
                    out.quad_box(xe, yy, -0.01, xe + 0.12, yy + 3.0, z, "paint_white")
            yy += 9.0
    out.quad_box(X1 - ha + 0.4, by0 + 3.0, -0.01, X1 - ha + 2.2, by1 - 3.0, z, "bike_green")
    out.quad_box(X1 - ha + 2.2, by0 + 3.0, -0.01, X1 - ha + 2.35, by1 - 3.0, z + 0.001, "paint_white")
    xx = bx0 + 2
    while xx < bx1 - 2:
        out.quad_box(xx, y0 - 0.05, -0.01, xx + 3.0, y0 + 0.05, z, "paint_white")
        xx += 6.0
    for ex in (x0, X1 - ha):
        for k in range(int(ha / 1.0)):
            xx = ex + 0.25 + k * 1.0
            if xx + 0.5 > ex + ha:
                break
            out.quad_box(xx, by0 + 0.2, -0.01, xx + 0.5, by0 + 3.0, z, "paint_white")
            out.quad_box(xx, by1 - 3.0, -0.01, xx + 0.5, by1 - 0.2, z, "paint_white")
    for ey in (y0, Y1 - hs):
        for k in range(int(hs / 1.0)):
            yy = ey + 0.25 + k * 1.0
            if yy + 0.5 > ey + hs:
                break
            out.quad_box(bx0 + 0.2, yy, -0.01, bx0 + 3.0, yy + 0.5, z, "paint_white")
            out.quad_box(bx1 - 3.0, yy, -0.01, bx1 - 0.2, yy + 0.5, z, "paint_white")
    # Manholes and drains, and tar-sealed cracks (thin dark strips).
    for _ in range(4):
        out.inst("manhole", (x0 + rnd.uniform(1, ha - 1), rnd.uniform(y0 + 8, Y1 - 8), 0.0), rnd.uniform(0, math.pi))
        out.inst("manhole", (rnd.uniform(bx0 + 5, bx1 - 5), y0 + rnd.uniform(1, hs - 1), 0.0), rnd.uniform(0, math.pi))
    for yy in (by0 + 4, by1 - 4):
        out.inst("drain", (bx0 - 0.3, yy, 0.0), math.pi / 2)
        out.inst("drain", (bx1 + 0.3, yy, 0.0), math.pi / 2)
    for _ in range(6):
        sx = x0 + rnd.uniform(0.5, ha - 0.5); sy = rnd.uniform(y0, Y1 - 6)
        out.quad_box(sx, sy, -0.01, sx + 0.04, sy + rnd.uniform(1.5, 5.0), 0.002, "black_metal")   # tar-sealed cracks


def _footprints(bx0, by0, bx1, by1, rnd):
    """Lots round the block: a row along each long side, back to back; a wedge at one corner now and then."""
    lots = []
    depth = (by1 - by0) / 2
    for side in (0, 1):
        x = bx0
        while x < bx1 - 6:
            w = min(rnd.uniform(14, 34), bx1 - x)
            if bx1 - (x + w) < 10:
                w = bx1 - x
            if side == 0:
                poly = [(x, by0), (x + w, by0), (x + w, by0 + depth), (x, by0 + depth)]
            else:
                poly = [(x + w, by1), (x, by1), (x, by1 - depth), (x + w, by1 - depth)]
            lots.append(poly)
            x += w
    if rnd.random() < 0.3 and lots:
        # A wedge: the first lot's street corner cut on the diagonal, its prow a narrow rounded front.
        (ax, ay), (bx, by), (cx_, cy_), (dx, dy) = lots[0]
        lots[0] = [(ax + 10, ay), (bx, by), (cx_, cy_), (dx, dy), (dx, dy - 4)]
    return lots


def _arche(rnd, d):
    r = rnd.random()
    if r < 0.15 + 0.6 * d:
        return "glass"
    if r < 0.55 + 0.3 * d:
        return "stone"
    return "brick"


def block(out, x0, y0, rnd, cx, cy):
    ha, hs = AVENUE / 2, STREET / 2
    bx0, by0 = x0 + ha + AVE_WALK, y0 + hs + ST_WALK
    bx1, by1 = x0 + CHUNK_X - ha - AVE_WALK, y0 + CHUNK_Y - hs - ST_WALK
    for poly in _footprints(bx0, by0, bx1, by1, rnd):
        d = district(sum(p[0] for p in poly) / len(poly), sum(p[1] for p in poly) / len(poly))
        kind = _arche(rnd, d)
        building(out, poly, kind, rnd, d, (bx0, by0, bx1, by1))


def _edges(poly):
    n = len(poly)
    for i in range(n):
        a, b = Vector((*poly[i], 0)), Vector((*poly[(i + 1) % n], 0))
        yield a, b


def _street_facing(a, b, bounds, tol):
    """Only facades on the street get modules: party walls between neighbours and the backs of lots inside the block
    are never seen. A diagonal (a wedge's prow) always faces the street."""
    if abs(a.x - b.x) > 0.5 and abs(a.y - b.y) > 0.5:
        return True
    mx, my = (a.x + b.x) / 2, (a.y + b.y) / 2
    bx0, by0, bx1, by1 = bounds
    return min(abs(mx - bx0), abs(mx - bx1), abs(my - by0), abs(my - by1)) < tol


def building(out, poly, kind, rnd, d, bounds):
    base = CURB_H
    storey = {"stone": city_lib.STOREY, "brick": 3.2, "glass": 3.8}[kind]
    ground = 4.6
    floors = {"stone": rnd.randint(10, 26) + int(14 * d), "brick": rnd.randint(4, 9), "glass": rnd.randint(18, 34) + int(30 * d)}[kind]
    bay, mods = {
        "stone": (2.6, ["stone_bay", "stone_bay_b", "stone_bay"]),
        "brick": (2.4, ["brick_bay"]),
        "glass": (1.5, ["glass_bay", "glass_bay_b", "glass_bay_tall_spandrel"]),
    }[kind]
    # Setbacks: a stone or glass tower steps in (the 1916 zoning's wedding cake).
    tiers = [(0, floors, 0.0)]
    if kind != "brick" and floors > 14:
        s1 = int(floors * rnd.uniform(0.55, 0.7))
        tiers = [(0, s1, 0.0), (s1, floors, 3.0)]
        if floors > 30:
            s2 = int(floors * 0.85)
            tiers = [(0, s1, 0.0), (s1, s2, 3.0), (s2, floors, 6.0)]
    core_poly = poly
    for t, (f0, f1, inset) in enumerate(tiers):
        p = _inset(poly, inset)
        z0 = base + (ground if f0 == 0 else ground + f0 * storey)
        z1 = base + ground + f1 * storey
        # The core, set back behind the rooms, closes the building.
        span_min = min(max(v[0] for v in p) - min(v[0] for v in p), max(v[1] for v in p) - min(v[1] for v in p))
        core = _inset(p, 3.6 if span_min > 10 else 1.0)
        # Party walls and the sides nobody tiled are what New York shows above a lower neighbour: brick, or a glass
        # tower's dark core.
        out.prism(core, base if t == 0 else z0, z1, "mullion" if kind == "glass" else "brick", "concrete")
        for a, b in _edges(p):
            edge = b - a
            L = edge.length
            if L < 3.0 or not _street_facing(a, b, bounds, inset + 0.6):
                continue
            ang = math.atan2(edge.y, edge.x)
            dirn = edge / L
            q = 0.9 if kind != "glass" else 0.0
            span = L - 2 * q
            n = max(1, round(span / bay))
            sx = span / (n * bay)
            for f in range(f0, f1):
                z = base + ground + f * storey
                mname = mods[(f + int(a.x)) % len(mods)]
                if kind == "stone" and f in (0, 1):
                    mname = "stone_bay_arched"
                for i in range(n):
                    pos = a + dirn * (q + i * bay * sx)
                    out.inst(mname, (pos.x, pos.y, z), ang, (sx, 1, 1))
                if q > 0:
                    out.inst("quoin", (a.x, a.y, z), ang, (1, 1, storey / city_lib.STOREY))
                    end = b - dirn * q
                    out.inst("quoin", (end.x, end.y, z), ang, (1, 1, storey / city_lib.STOREY))
            # Street level, on the lowest tier: shopfronts.
            if t == 0:
                ns = max(1, round(L / 5.2))
                ss = L / (ns * 5.2)
                for i in range(ns):
                    pos = a + dirn * (i * 5.2 * ss)
                    out.inst("storefront" if (i + int(a.y)) % 2 else "storefront_b", (pos.x, pos.y, base), ang, (ss, 1, 1))
            # A cornice crowns each tier's roofline.
            if kind != "glass":
                nc = max(1, round(L / 2.6))
                sc = L / (nc * 2.6)
                for i in range(nc):
                    pos = a + dirn * (i * 2.6 * sc)
                    out.inst("cornice", (pos.x, pos.y, z1), ang, (sc, 1, 1))
        # Roof: a slab, plant, and on stone and brick buildings the city's water tanks.
        out.prism(p, z1 - 0.05, z1 + 0.25, "concrete")
        if t == len(tiers) - 1:
            c = Vector((sum(v[0] for v in p) / len(p), sum(v[1] for v in p) / len(p), z1 + 0.25))
            for k in range(rnd.randint(1, 3)):
                out.inst("hvac", (c.x + rnd.uniform(-4, 4), c.y + rnd.uniform(-3, 3), c.z), rnd.choice((0, math.pi / 2)))
            if kind != "glass" and rnd.random() < 0.75:
                out.inst("water_tower", (c.x + rnd.uniform(-3, 3), c.y + rnd.uniform(-2, 2), c.z), rnd.uniform(0, math.pi))
    # A sidewalk shed in front of one building in seven.
    if rnd.random() < 0.15 and next(_edges(poly)):
        a, b = next(_edges(poly))
        edge = b - a
        L = edge.length
        dirn = edge / L
        ang = math.atan2(edge.y, edge.x)
        k = 0.0
        while k + 6.0 <= L:
            pos = a + dirn * k
            out.inst("scaffold_shed", (pos.x, pos.y, base), ang)
            k += 6.0


def _inset(poly, d):
    if d <= 0:
        return poly
    n = len(poly)
    out = []
    for i in range(n):
        p0, p1, p2 = Vector(poly[i - 1]), Vector(poly[i]), Vector(poly[(i + 1) % n])
        e0 = (p1 - p0).normalized(); e1 = (p2 - p1).normalized()
        n0 = Vector((-e0.y, e0.x)); n1 = Vector((-e1.y, e1.x))   # inward for a CCW polygon
        m = (n0 + n1)
        m = m.normalized() * (d / max(0.3, m.normalized().dot(n0))) if m.length > 1e-6 else n0 * d
        q = p1 + m
        out.append((q.x, q.y))
    return out


def props(out, x0, y0, rnd, cx, cy):
    ha, hs = AVENUE / 2, STREET / 2
    bx0, by0 = x0 + ha, y0 + hs
    bx1, by1 = x0 + CHUNK_X - ha, y0 + CHUNK_Y - hs
    z = CURB_H
    # Corners: a traffic signal and a street sign on each.
    for (px, py, ang) in ((bx0 + 0.8, by0 + 0.8, -math.pi / 2), (bx1 - 0.8, by0 + 0.8, math.pi), (bx1 - 0.8, by1 - 0.8, math.pi / 2), (bx0 + 0.8, by1 - 0.8, 0.0)):
        out.inst("traffic_light", (px, py, z), ang)
        out.inst("sign_pole", (px + 0.6 * math.cos(ang + 1), py + 0.6 * math.sin(ang + 1), z), ang)
    # Along the avenue sidewalks: lamps, trees, planters, bins, hydrants, racks, bollards.
    for side, xs, face in ((0, bx0 + 0.7, -math.pi / 2), (1, bx1 - 0.7, math.pi / 2)):
        yy = by0 + 8
        k = 0
        while yy < by1 - 6:
            r = rnd.random()
            if k % 3 == 0:
                out.inst("streetlight", (xs, yy, z), face)
            elif r < 0.35:
                out.inst("street_tree", (xs + (0.6 if side == 0 else -0.6), yy, z), rnd.uniform(0, 6.28))
            elif r < 0.6:
                out.inst("planter", (xs + (0.9 if side == 0 else -0.9), yy, z), rnd.uniform(0, 6.28))
                out.inst("planter", (xs + (0.9 if side == 0 else -0.9), yy + 1.4, z), rnd.uniform(0, 6.28))
            elif r < 0.7:
                out.inst("trash_can", (xs + (0.5 if side == 0 else -0.5), yy, z))
            elif r < 0.78:
                out.inst("hydrant", (xs, yy, z))
            elif r < 0.88:
                out.inst("bike_rack", (xs + (1.2 if side == 0 else -1.2), yy, z), math.pi / 2)
            else:
                for b in range(3):
                    out.inst("bollard", (xs, yy + b * 1.4, z))
            yy += rnd.uniform(5.0, 8.0)
            k += 1
    # Along the street sidewalks: lamps and trees.
    for ys, face in ((by0 + 0.7, 0.0), (by1 - 0.7, math.pi)):
        xx = bx0 + 10
        k = 0
        while xx < bx1 - 10:
            out.inst("streetlight" if k % 2 == 0 else "street_tree", (xx, ys + (0.0 if k % 2 == 0 else (0.6 if face == 0 else -0.6)), z), face if k % 2 == 0 else rnd.uniform(0, 6.28))
            xx += rnd.uniform(14, 20)
            k += 1
    # No cars: the streets are hers to walk.
