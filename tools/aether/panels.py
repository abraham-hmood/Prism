"""
Cloth panels for any garment cut in Aether's wardrobe, built the way a pattern is cut and laid on a body before a cloth
simulation drapes it (see drape_all.py, which simulates them, and drape_garment.py, where the method was first worked
out on the cable-knit sweater).

A cut is described by the catalogue's own numbers (the manifest `AetherGarmentShellExportTest` writes): where its hem
falls, its neckline and how deep, straps, sleeve and trouser-leg length, a skirt's length and flare, a slit, how loose
it is. From those:

  * the **body panel** is a tube of rings, each her convex section at that height (a garment bridges every hollow)
    plus the cut's ease; from the shoulders up a yoke rises to a neckline tilted like a real neck. Below the waist a
    top falls straight and a skirt flares. Necklines, straps, armholes, open fronts and slits are cut out of it;
  * **sleeves** are tubes along the arm (shoulder, elbow, wrist), drop-shouldered under the body panel's yoke;
  * **trouser legs** are tubes along each leg (hip, knee, ankle) starting inside the body panel's seat.

Everything is in the app's space (see blender_scan). Each panel says what it collides with -- the body panel her
torso, head and legs (and the caps of her shoulders); sleeves her arms; trouser legs her legs -- since sleeves and
legs hang a few millimetres from her sides, closer than any garment's ease.
"""
import math

import numpy as np

import blender_scan as bs
from drape_garment import clear_body, grid_faces, neckline, ring_radii, smooth_rows

SP = 0.01          # metres between cloth vertices
KNITS = {"KNIT", "CABLE", "RIB", "JERSEY", "VELVET"}
OPEN_FRONT = {"DEEP_V", "COLLARED"}


class Panel:
    def __init__(self, name, verts, faces, pattern, collide, rows, segs):
        self.name, self.verts, self.faces, self.pattern, self.collide = name, verts, faces, pattern, collide
        self.rows, self.segs = rows, segs
        n = len(verts)
        self.rib = np.zeros(n)      # rib bands: shrink and grip
        self.pin = np.zeros(n)      # held where the garment hangs from
        self.arm = np.zeros(n)      # the app's arm swing coordinate
        self.tuck = False           # its top tucks under the body panel at the seam

    def keep(self, mask):
        """Drops vertices not in [mask] and every face touching one."""
        idx = -np.ones(len(self.verts), np.int64)
        idx[mask] = np.arange(mask.sum())
        faces = [tuple(idx[list(f)]) for f in self.faces if all(mask[list(f)])]
        self.faces = faces
        for k in ("verts", "pattern", "rib", "pin", "arm"):
            setattr(self, k, getattr(self, k)[mask])


def _hull_rows(P, ys, segs, slab=0.02):
    centres, radii = [], []
    for y in ys:
        s = P[np.abs(P[:, 1] - y) < slab]
        if len(s) < 8:
            s = P[np.argsort(np.abs(P[:, 1] - y))[:64]]
        c, r = ring_radii(s[:, [0, 2]], segs)
        centres.append(c); radii.append(r)
    return np.array(centres), np.array(radii)


def _smooth_over(raw, passes=25):
    """Dilate then blur: smooth, and not inside the hull (a smoothed bust apex lets the skin print through)."""
    # Around a ring the neighbours wrap; along the panel they must not (the hem's rings would widen the top's), so the
    # rows are padded with copies of the end rows instead.
    pad = np.concatenate([np.repeat(raw[:1], 4, 0), raw, np.repeat(raw[-1:], 4, 0)])
    dil = raw.copy()
    for dr in range(-4, 5):
        shifted = pad[4 + dr:4 + dr + len(raw)]
        for da in range(-3, 4):
            dil = np.maximum(dil, np.roll(shifted, da, 1))
    return smooth_rows(dil, passes)


def _arc_pattern(rows, front):
    out = []
    for ring in rows:
        seg = np.linalg.norm(np.roll(ring, -1, 0) - ring, axis=1)
        arc = np.concatenate([[0], np.cumsum(seg)[:-1]])
        arc = arc - arc[front]
        total = seg.sum()
        arc = (arc + total / 2) % total - total / 2
        out += [(arc[k], ring[k][1]) for k in range(len(ring))]
    return np.array(out)


def body_panel(scan, e):
    P, parts = scan.positions, scan.parts
    lm = scan.lm
    pelvis_y, neck_y = lm("pelvis")[1], lm("neck")[1]
    span = neck_y - pelvis_y
    hip_y = 0.5 * (lm("hip_l")[1] + lm("hip_r")[1])
    ankle_y = 0.5 * (lm("ankle_l")[1] + lm("ankle_r")[1])
    chest_y = lm("chest")[1]
    shoulder_y = 0.5 * (lm("shoulder_l")[1] + lm("shoulder_r")[1])
    fit = e["fit"]
    ease = 0.006 + 1.4 * fit
    trousers = e["bottom"] in ("PANTS", "SHORTS")
    if trousers:
        ease = 0.003 + 0.6 * fit     # a seat is fitted: it follows the hips, the legs hang
    neck = e["neckline"]
    open_front = e["slot"] == "OUTER" and neck in OPEN_FRONT | {"V"}
    if open_front:
        ease *= 0.6   # an open jacket hangs close; with a pullover's ease its fronts swing out like a cape
    covers = e["coversTorso"]
    bottom = e["bottom"]
    sleeve = e["sleeve"]

    # Where it starts and ends.
    yoke = covers and neck not in ("STRAPLESS", "OFF_SHOULDER")
    if not covers:
        top_y = pelvis_y + e["waist"] * span
    elif neck == "STRAPLESS":
        top_y = chest_y + 0.05
    elif neck == "OFF_SHOULDER":
        top_y = shoulder_y - 0.05
    else:
        top_y = shoulder_y - 0.03
    if bottom == "SKIRT" or (e["slot"] == "OUTER" and e["skirtLength"] > 0):
        hem_y = hip_y - max(e["skirtLength"], 0.05) * (hip_y - ankle_y)
    elif bottom in ("PANTS", "SHORTS"):
        hem_y = hip_y + 0.01        # the seat ends at the hips, still one section; the legs wrap over its edge
    else:
        hem_y = pelvis_y + e["hem"] * span
    hem_y = min(hem_y, top_y - 0.05)

    circ = 2 * math.pi * 0.2
    segs = max(96, int(circ / SP) // 8 * 8)
    n = int((top_y - hem_y) / SP) + 1
    ys = np.linspace(hem_y, top_y, n)
    torso = P[parts == bs.TORSO]
    lower = P[np.isin(parts, [bs.TORSO, bs.LEG_L, bs.LEG_R])]
    arms_top = P[np.isin(parts, [bs.ARM_L, bs.ARM_R]) & (scan.limb_t < 0.35)]
    with_arms = sleeve > 0 or neck == "OFF_SHOULDER"
    y_pit = shoulder_y - 0.085
    centres, radii = [], []
    for y in ys:
        src = torso if y > pelvis_y - 0.02 else lower
        slab = src[np.abs(src[:, 1] - y) < 0.02]
        if len(slab) < 8:
            slab = src[np.argsort(np.abs(src[:, 1] - y))[:64]]
        c, r = ring_radii(slab[:, [0, 2]], segs)
        w = float(np.clip((y - y_pit) / 0.05, 0, 1)) if with_arms else 0.0
        if w > 0:
            both = np.concatenate([slab, arms_top[np.abs(arms_top[:, 1] - y) < 0.02]])
            c2, r2 = ring_radii(both[:, [0, 2]], segs)
            w = w * w * (3 - 2 * w)
            c, r = c * (1 - w) + c2 * w, r * (1 - w) + r2 * w
        centres.append(c); radii.append(r)
    radii = _smooth_over(np.array(radii)) + ease
    centres = smooth_rows(np.array(centres), 25, around=False)
    # Below the waist a top falls straight and a skirt flares: never tucking in between the legs.
    waist_i = int(np.searchsorted(ys, lm("waist")[1]))
    flare = e["skirtFlare"] if (bottom == "SKIRT" or e["skirtLength"] > 0) else 0.0
    if not trousers:
        for i in range(min(waist_i, n - 1) - 1, -1, -1):
            radii[i] = np.maximum(radii[i], radii[i + 1] * 0.985)
    if flare > 0:
        t = np.clip((hip_y - ys) / max(hip_y - hem_y, 1e-3), 0, 1)[:, None]
        radii = radii * (1 + flare * t)

    ang = 2 * np.pi * np.arange(segs) / segs
    ca, sa = np.cos(ang), np.sin(ang)
    rows = [np.stack([centres[i][0] + radii[i] * ca, np.full(segs, y), centres[i][1] + radii[i] * sa], 1) for i, y in enumerate(ys)]
    yoke_start = len(rows)
    if yoke:
        nx, nz, hw, hd, y_front, y_back = neckline(scan, {"neck_front": 0.01})
        nease = 0.01 + 0.3 * fit
        ring_n = np.stack([nx + (hw + nease) * ca, 0.5 * (y_front + y_back) + 0.5 * (y_front - y_back) * sa, nz + (hd + nease) * sa], 1)
        sh = rows[-1]
        m = max(4, int(np.max(np.linalg.norm(ring_n - sh, axis=1)) / SP))
        for j in range(1, m + 1):
            s = j / m
            ring = sh * (1 - s ** 0.8) + ring_n * s ** 0.8
            ring[:, 1] = sh[:, 1] * (1 - s) + ring_n[:, 1] * s
            rows.append(ring)
        if neck == "TURTLENECK":
            for k in range(1, 7):
                rows.append(ring_n + np.array([0, 0.012 * k, 0]))
    verts = np.concatenate(rows)
    verts = clear_body(scan, verts, [bs.TORSO, bs.HEAD, bs.LEG_L, bs.LEG_R], 0.004)
    rows = [verts[i * segs:(i + 1) * segs] for i in range(len(rows))]
    nr = len(rows)
    p = Panel("body", verts, grid_faces(nr, segs), _arc_pattern(rows, segs // 4), "body", nr, segs)

    # Bands: rib at a knit's neck, hem and cuffs; the top edge of anything that does not hang off the shoulders grips
    # and is held (a waistband, a strapless edge, an off-the-shoulder neckline).
    row_of = np.repeat(np.arange(nr), segs)
    knit = e["weave"] in KNITS
    if not yoke:
        p.pin[row_of == nr - 1] = 1.0
        p.rib[row_of >= nr - 3] = 0.6
    elif knit:
        p.rib[row_of >= nr - 2] = 0.35
    if knit and bottom not in ("SKIRT",) and e["skirtLength"] <= 0:
        p.rib[row_of < 4] = np.maximum(p.rib[row_of < 4], 0.3)

    # Cuts: the neckline, straps, an open front, a slit.
    a = np.tile(ang, nr)
    y = p.verts[:, 1]
    x_rel = p.verts[:, 0] - lm("neck")[0]
    front = np.maximum(0, np.sin(a))
    d = e["necklineDepth"] * span
    cut = np.full(len(y), np.inf)
    if yoke:
        y_neck = y_front
        if neck == "SCOOP" or neck == "SWEETHEART" or neck == "COWL":
            cut = np.where(front > 0.05, y_neck - d * front ** 1.5, np.inf)
        elif neck in ("V", "DEEP_V", "COLLARED"):
            w = np.clip(1 - np.abs(a - np.pi / 2) / 0.75, 0, 1)
            cut = np.where(w > 0, y_neck - d * w, np.inf)
        elif neck == "SQUARE":
            w = ((np.abs(np.cos(a)) < 0.42) & (np.sin(a) > 0)).astype(float)
            cut = np.where(w > 0, y_neck - d, np.inf)
        elif neck == "BOAT":
            cut = np.where(row_of > yoke_start + 0.6 * (nr - yoke_start), -np.inf, np.inf)
        elif neck == "HALTER":
            wedge = np.abs(a - np.pi / 2) < 0.55
            cut = np.where(wedge, np.inf, chest_y + 0.06)
        elif neck == "ONE_SHOULDER":
            cut = np.where(np.cos(a) < 0, chest_y + 0.05, np.inf)
        # Straps without sleeves: the yoke goes, but for two straps over the shoulders.
        if sleeve <= 0 and e["straps"] in ("THIN", "WIDE") and neck not in ("HALTER", "ONE_SHOULDER"):
            # The front edge stays over the bust whatever the neckline asks: a strapped top covers it.
            low = np.where(np.sin(a) > 0, np.maximum(np.minimum(cut, chest_y + 0.07), chest_y + 0.045), chest_y + 0.11)
            width = 0.024 if e["straps"] == "THIN" else 0.05   # at least two cloth columns, or no face survives
            strap = np.abs(np.abs(x_rel) - 0.085) < width / 2
            cut = np.where(strap, np.inf, low)   # down to the cut, so the straps hold the garment up
            # A strap barely drapes, and a thin one stretches under the garment's weight: held along its length.
            p.pin = np.maximum(p.pin, (strap & (y > low)).astype(float))
    keep = y <= cut
    if open_front:
        keep &= ~((np.abs(a - np.pi / 2) < 0.07) & (row_of < nr))
    if e["slit"] > 0:
        slit_top = hem_y + e["slit"] * (hip_y - hem_y)
        keep &= ~((np.abs(a - (np.pi / 2 + 0.55)) < 0.05) & (y < slit_top))
    # Whatever is left at the very top hangs the garment -- a neckline, the tops of a cami's straps, an open coat's
    # collar: held, so a cut that no longer encircles her (an open front, two thin straps) does not slide off.
    top_rows = row_of >= nr - 2
    p.pin = np.maximum(p.pin, np.where(row_of == nr - 1, 1.0, np.where(top_rows, 0.5, 0.0)))
    if open_front and yoke:
        # Its shoulders and collar hold an open garment's shape: the whole yoke is held, fading down from the collar.
        p.pin = np.maximum(p.pin, np.clip((row_of - yoke_start + 3) / max(nr - yoke_start, 1), 0.0, 1.0) * 0.9)
    p.keep(keep)
    return p, yoke


def limb_panel(scan, e, side, kind):
    """A sleeve (kind 'arm') or a trouser leg ('leg') along the limb's landmark polyline."""
    lm = scan.lm
    if kind == "arm":
        part = bs.ARM_L if side == "l" else bs.ARM_R
        a, b, c, d = (lm(f"{n}_{side}") for n in ("shoulder", "elbow", "wrist", "fingertip"))
        start = a + (b - a) / np.linalg.norm(b - a) * 0.06
        length = e["sleeve"] * np.linalg.norm(d - a) - 0.06
        ease = 0.006 + 1.2 * e["fit"] + (0.04 if "Kimono" in e["cut"] else 0.0)
    else:
        part = bs.LEG_L if side == "l" else bs.LEG_R
        a, b, c, d = (lm(f"{n}_{side}") for n in ("hip", "knee", "ankle", "toe"))
        hip_y = 0.5 * (lm("hip_l")[1] + lm("hip_r")[1])
        start = a.copy()
        start[1] = hip_y + 0.035
        length = e["legLength"] * (np.linalg.norm(c - a) + 0.02)
        ease = 0.005 + 1.2 * e["fit"]
    limb = scan.positions[scan.parts == part]
    path = [start, b, c, d]
    seg = [np.linalg.norm(path[i + 1] - path[i]) for i in range(3)]
    length = max(0.05, min(length, sum(seg)))
    segs = 40 if kind == "arm" else 56
    n = int(length / SP) + 1
    out = np.sign(a[0] - lm("neck")[0])

    def at(s):
        for i in range(3):
            if s <= seg[i] or i == 2:
                return path[i] + (path[i + 1] - path[i]) * (s / seg[i]), (path[i + 1] - path[i]) / seg[i]
            s -= seg[i]

    rows, centres, frames = [], [], []
    for r in range(n):
        cen, axis = at(length * r / max(n - 1, 1))
        u = np.cross(axis, [0, 0, 1.0]); u /= np.linalg.norm(u)
        if np.dot(u, [out, 0, 0]) < 0:
            u = -u
        w = np.cross(u, axis); w /= np.linalg.norm(w)
        dd = limb - cen
        sl = limb[np.abs(dd @ axis) < 0.02]
        if len(sl) < 8:
            sl = limb[np.argsort(np.linalg.norm(dd, axis=1))[:48]]
        q = np.stack([(sl - cen) @ u, (sl - cen) @ w], 1)
        cc, rad = ring_radii(q, segs)
        rows.append(rad); centres.append(cen + u * cc[0] + w * cc[1]); frames.append((u, w))
    # Smooth, but never inside the limb's section (a smoothed-off thigh front starts the cloth inside her, and a
    # solver leaves it there).
    rows = _smooth_over(np.array(rows)) + ease
    if kind == "arm":
        rows[:3] -= ease * np.array([0.5, 0.3, 0.12])[:, None]   # a sleeve cap eases in under the yoke
    else:
        rows[:4] += np.array([0.012, 0.009, 0.005, 0.002])[:, None]  # a trouser leg's top wraps over the seat
    centres = list(smooth_rows(np.array(centres), 10, around=False))
    verts, pattern = [], []
    along = 0.0
    for r in range(n):
        if r:
            along += np.linalg.norm(centres[r] - centres[r - 1])
        u, w = frames[r]
        ring = np.array([centres[r] + rows[r][k] * (math.cos(2 * math.pi * k / segs) * u + math.sin(2 * math.pi * k / segs) * w) for k in range(segs)])
        sg = np.linalg.norm(np.roll(ring, -1, 0) - ring, axis=1)
        arc = np.concatenate([[0], np.cumsum(sg)[:-1]])
        verts += list(ring); pattern += [(arc[k], start[1] - along) for k in range(segs)]
    verts = clear_body(scan, np.array(verts), [part], 0.004)
    p = Panel(f"{kind}_{side}", verts, grid_faces(n, segs), np.array(pattern), "arms" if kind == "arm" else "legs", n, segs)
    row_of = np.repeat(np.arange(n), segs)
    p.pin[row_of == 0] = 1.0
    p.tuck = kind == "arm"
    if kind == "arm":
        t = np.clip(np.repeat(np.linspace(0.06, 0.06 + length, n), segs) / max(np.linalg.norm(d - a), 1e-3), 0, 1)
        p.arm = (1.0 + t) * (1 if part == bs.ARM_L else -1)
        if e["weave"] in KNITS and e["sleeve"] >= 0.75:
            p.rib[row_of >= n - 5] = 1.0
    return p


def panels_for(scan, e):
    body, _ = body_panel(scan, e)
    out = [body]
    if e["sleeve"] > 0.04 and e["neckline"] not in ("STRAPLESS",):
        out += [limb_panel(scan, e, s, "arm") for s in ("l", "r")]
    if e["bottom"] in ("PANTS", "SHORTS") and e["legLength"] > 0.02:
        out += [limb_panel(scan, e, s, "leg") for s in ("l", "r")]
    return out


def drapeable(e):
    """Skin-tight cuts are their fitted shells already -- that is what a tight garment does, and how character artists
    make them (shrink-wrapped to the body): only cuts with room to hang are draped."""
    return e["slot"] not in ("BRA", "UNDERWEAR") and e["fit"] > 0.0045
