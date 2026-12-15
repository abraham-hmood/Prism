"""Fills the empty space between the atlas islands with the colour at each island's edge.

The baked atlas leaves unpainted gaps between UV islands. Bilinear sampling at an island border
reaches into those gaps, which is what drew thin dark lines along Sam's abdomen and legs. Painting
the gaps with the nearest island colour removes them without touching the mesh or the UVs.

Usage: python tools/dilate_sam_texture.py <sammesh> <atlas.png> <out.png> [passes]
"""

import sys

import numpy as np
from PIL import Image

HEADER = 16


def read_mesh(path):
    data = open(path, "rb").read()
    count, index_count = (
        int.from_bytes(data[8:12], "little"),
        int.from_bytes(data[12:16], "little"),
    )
    pos_end = HEADER + count * 3 * 4
    uv_end = pos_end + count * 2 * 4
    norm_end = uv_end + count * 3 * 4
    uvs = np.frombuffer(data, dtype="<f4", count=count * 2, offset=pos_end).reshape(-1, 2)
    indices = np.frombuffer(data, dtype="<i4", count=index_count, offset=norm_end).reshape(-1, 3)
    return uvs, indices


def coverage(uvs, indices, size):
    """Boolean mask of the texels the mesh actually maps to."""
    mask = np.zeros((size, size), dtype=bool)
    tris = uvs[indices] * (size - 1)
    for tri in tris:
        (ax, ay), (bx, by), (cx, cy) = tri
        x0, x1 = int(np.floor(min(ax, bx, cx))), int(np.ceil(max(ax, bx, cx)))
        y0, y1 = int(np.floor(min(ay, by, cy))), int(np.ceil(max(ay, by, cy)))
        x0, y0 = max(x0, 0), max(y0, 0)
        x1, y1 = min(x1, size - 1), min(y1, size - 1)
        if x1 < x0 or y1 < y0:
            continue
        xs, ys = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
        det = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy)
        if abs(det) < 1e-9:
            continue
        w0 = ((by - cy) * (xs - cx) + (cx - bx) * (ys - cy)) / det
        w1 = ((cy - ay) * (xs - cx) + (ax - cx) * (ys - cy)) / det
        w2 = 1.0 - w0 - w1
        inside = (w0 >= -0.02) & (w1 >= -0.02) & (w2 >= -0.02)
        if inside.any():
            sub = mask[y0 : y1 + 1, x0 : x1 + 1]
            sub |= inside
    return mask


def dilate(img, known, passes):
    out = img.astype(np.float32).copy()
    known = known.copy()
    for _ in range(passes):
        if known.all():
            break
        acc = np.zeros_like(out)
        cnt = np.zeros(known.shape, dtype=np.float32)
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                if dx == 0 and dy == 0:
                    continue
                shifted_known = np.roll(np.roll(known, dy, axis=0), dx, axis=1)
                shifted = np.roll(np.roll(out, dy, axis=0), dx, axis=1)
                acc += shifted * shifted_known[..., None]
                cnt += shifted_known
        fill = (~known) & (cnt > 0)
        out[fill] = acc[fill] / cnt[fill][:, None]
        known |= fill
    return np.clip(out, 0, 255).astype(np.uint8)


def main():
    mesh, atlas, out = sys.argv[1], sys.argv[2], sys.argv[3]
    passes = int(sys.argv[4]) if len(sys.argv) > 4 else 6
    img = np.asarray(Image.open(atlas).convert("RGB"))
    size = img.shape[0]
    uvs, indices = read_mesh(mesh)
    mask = coverage(uvs, indices, size)
    print(f"covered {mask.mean() * 100:.1f}% of the atlas")
    filled = dilate(img, mask, passes)
    Image.fromarray(filled).save(out, "PNG", optimize=True)
    print("wrote", out)


if __name__ == "__main__":
    main()
