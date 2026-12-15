"""Snaps coincident vertices onto one shared position, without touching their UVs.

The converter keeps separate vertices on either side of a UV seam, which is right: their UVs
belong to different atlas islands. But clustering averages positions per cell, so the two sides
of a seam end up a fraction of a millimetre apart and the background shows through the hairline
as a dark line down the body. Welding only the POSITION closes those cracks and leaves each
island's UV exactly where it was.

Usage: python tools/weld_sammesh.py <in.sammesh> <out.sammesh> [eps_mm]
"""

import struct
import sys

import numpy as np

HEADER = 16
MAGIC = b"SAMM"
VERSION = 1


def read(path):
    data = open(path, "rb").read()
    count = int.from_bytes(data[8:12], "little")
    index_count = int.from_bytes(data[12:16], "little")
    pos_end = HEADER + count * 3 * 4
    uv_end = pos_end + count * 2 * 4
    norm_end = uv_end + count * 3 * 4
    positions = np.frombuffer(data, dtype="<f4", count=count * 3, offset=HEADER).reshape(-1, 3)
    uvs = np.frombuffer(data, dtype="<f4", count=count * 2, offset=pos_end).reshape(-1, 2)
    normals = np.frombuffer(data, dtype="<f4", count=count * 3, offset=uv_end).reshape(-1, 3)
    indices = np.frombuffer(data, dtype="<i4", count=index_count, offset=norm_end).reshape(-1, 3)
    return positions.astype(np.float64), uvs, normals, indices


def write(path, positions, uvs, normals, indices):
    payload = bytearray()
    payload.extend(MAGIC)
    payload.extend(struct.pack("<I", VERSION))
    payload.extend(struct.pack("<I", len(positions)))
    payload.extend(struct.pack("<I", len(indices) * 3))
    payload.extend(positions.astype("<f4").tobytes())
    payload.extend(uvs.astype("<f4").tobytes())
    payload.extend(normals.astype("<f4").tobytes())
    payload.extend(indices.astype("<i4").tobytes())
    open(path, "wb").write(bytes(payload))
    print("wrote", path, len(payload), "bytes")


def weld(positions, eps):
    """Groups vertices closer than [eps] and gives every member the group's mean position."""
    keys = np.floor(positions / eps).astype(np.int64)
    lookup = {}
    group_of = np.empty(len(positions), dtype=np.int64)
    groups = []
    for i, (kx, ky, kz) in enumerate(keys):
        found = None
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for dz in (-1, 0, 1):
                    for g in lookup.get((kx + dx, ky + dy, kz + dz), ()):
                        if np.abs(groups[g] - positions[i]).max() <= eps:
                            found = g
                            break
                    if found is not None:
                        break
                if found is not None:
                    break
            if found is not None:
                break
        if found is None:
            found = len(groups)
            groups.append(positions[i].copy())
            lookup.setdefault((kx, ky, kz), []).append(found)
        else:
            groups[found] = (groups[found] + positions[i]) * 0.5
        group_of[i] = found
    return np.array(groups)[group_of]


def main():
    src, dst = sys.argv[1], sys.argv[2]
    eps = float(sys.argv[3]) / 1000.0 if len(sys.argv) > 3 else 0.0015
    positions, uvs, normals, indices = read(src)
    welded = weld(positions, eps)
    moved = np.linalg.norm(welded - positions, axis=1)
    print(f"vertices {len(positions)} welded by mean {moved.mean() * 1000:.3f} mm, "
          f"max {moved.max() * 1000:.3f} mm")
    write(dst, welded, uvs, normals, indices)


if __name__ == "__main__":
    main()
