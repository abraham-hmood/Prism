"""
Aether's scan inside Blender: reads `Aether.pscan` (the format `ScanBody.parse` reads) and converts between the app's
space and Blender's.

The app is Y-up with the camera on +Z; Blender is Z-up with the front view looking down +Y. A point (x, y, z) in the
app is (x, -z, y) in Blender. Everything a garment or hair tool exports goes back through `to_app`.

Run inside Blender (bpy + numpy). Used by `drape_garment.py`.
"""
import os
import struct

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PSCAN = os.path.join(ROOT, "app", "src", "main", "assets", "3dmodels", "aether_scan", "Aether.pscan")

# ScanBody part labels.
TORSO, HEAD, ARM_L, ARM_R, LEG_L, LEG_R, HAIR = range(7)


def to_blender(p):
    p = np.asarray(p, np.float64)
    return np.stack([p[..., 0], -p[..., 2], p[..., 1]], -1)


def to_app(p):
    p = np.asarray(p, np.float64)
    return np.stack([p[..., 0], p[..., 2], -p[..., 1]], -1)


class Scan:
    """The scan in app space: positions, normals, uvs, parts, limb coordinate, triangles and landmarks."""

    def __init__(self, path=PSCAN):
        raw = open(path, "rb").read()
        assert raw[:4] == b"PSCN"
        version, nv, ni = struct.unpack_from("<3I", raw, 4)
        rec = np.dtype([("p", "<f4", 3), ("n", "<f4", 3), ("uv", "<f4", 2), ("part", "u1"), ("t", "u1"), ("hair", "u1"), ("lift", "u1")])
        v = np.frombuffer(raw, rec, nv, 16)
        off = 16 + nv * rec.itemsize
        self.positions = v["p"].astype(np.float64)
        self.normals = v["n"].astype(np.float64)
        self.uvs = v["uv"].copy()
        self.parts = v["part"].copy()
        self.limb_t = v["t"] / 255.0
        self.triangles = np.frombuffer(raw, "<u4", ni, off).reshape(-1, 3).astype(np.int64)
        off += ni * 4
        (count,) = struct.unpack_from("<I", raw, off); off += 4
        self.landmarks = {}
        for _ in range(count):
            (n,) = struct.unpack_from("<H", raw, off); off += 2
            name = raw[off:off + n].decode(); off += n
            self.landmarks[name] = np.array(struct.unpack_from("<3f", raw, off)); off += 12

    def lm(self, name):
        return self.landmarks[name]
