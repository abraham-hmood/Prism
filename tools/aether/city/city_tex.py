"""
Textures and skies for the app's city.

  python tools/aether/city/city_tex.py            (Pillow + numpy + etcpak)           -> tex_<set>_c.ptx, tex_<set>_n.ptx
  python tools/aether/city/city_tex.py sky        (Pillow + numpy + etcpak)           -> sky_city_day.ptx, sky_city_dusk.ptx
  city_tex.env_stacks()                            (inside Blender: it reads .hdr)     -> env_city_day.png, env_city_dusk.png

Textures: per scanned set, 2048^2 colour (ETC2, mipmapped, in the .ptx container: see write_ptx) with the scan's AO multiplied in (the renderer has no per-texel AO), and a
second map with the normal's x and y (OpenGL convention) in red and green and roughness in blue.

Skies: the renderer's environment layout (AetherScanShaders.LIGHT envAt): four 128 x 64 equirect levels stacked
vertically -- specular at roughness 0.25, 0.45 and 0.7, then irradiance -- RGBM-encoded (rgb^(1/2.2), a = max/8),
direction (x, y up, z) at u = 0.5 + atan2(x, -z) / 2pi, v = 0.5 - asin(y) / pi. Each sky is turned about the vertical
so its sun lies at the azimuth of the renderer's key light.
"""
import math
import os

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "3dmodels", "city")
TEX = os.environ.get("CITY_TEX", r"F:\AetherDrape\city\tex")
HDRI = os.environ.get("CITY_HDRI", r"F:\AetherDrape\city\hdri")
SKIES = {"day": "wide_street_01_2k.hdr", "dusk": "modern_evening_street_2k.hdr"}
KEY_DIR = (0.55, 0.38, 0.74)    # AetherScanRenderer.KEY_DIR (normalised there)


def write_ptx(path, levels, fmt):
    """The renderer's compressed texture container: b"PTX2", width, height, level count, format (0 ETC2 RGB8,
    1 ETC2 RGBA8/EAC), then each level's blocks preceded by its byte count (all little-endian int32)."""
    import struct
    with open(path, "wb") as f:
        f.write(b"PTX2" + struct.pack("<4i", levels[0][1], levels[0][2], len(levels), fmt))
        for data, w, h in levels:
            f.write(struct.pack("<i", len(data)))
            f.write(data)


BGRA_OUT = True    # texture2ddecoder decodes to BGRA


def read_ptx(path):
    """Level 0 of a .ptx as an RGBA uint8 array (for lookdev on the PC)."""
    import struct
    import numpy as np
    import texture2ddecoder
    with open(path, "rb") as f:
        assert f.read(4) == b"PTX2"
        w, h, n, fmt = struct.unpack("<4i", f.read(16))
        size = struct.unpack("<i", f.read(4))[0]
        data = f.read(size)
    # texture2ddecoder (etcpak's own decoder is broken), in strips of block rows; it returns BGRA.
    dec = texture2ddecoder.decode_etc2a8 if fmt == 1 else texture2ddecoder.decode_etc2
    row = (w // 4) * (16 if fmt == 1 else 8)
    strips = []
    for y in range(0, h, 256):
        sh = min(256, h - y)
        part = data[(y // 4) * row:((y + sh) // 4) * row]
        strips.append(np.frombuffer(dec(part, w, sh), np.uint8).reshape(sh, w, 4))
    out = np.concatenate(strips, 0)
    return out[..., [2, 1, 0, 3]].copy() if BGRA_OUT else out


def etc2_mips(rgb, fmt=0, max_levels=99):
    """Full mip chain (down to 4 x 4) of an RGB(A) float image, ETC2-compressed."""
    import numpy as np
    import etcpak
    from PIL import Image
    levels = []
    img = rgb
    while True:
        h, w = img.shape[:2]
        rgba = np.concatenate([img, np.ones((h, w, 1), np.float32)], -1) if img.shape[2] == 3 else img
        b = (np.clip(rgba, 0, 1) * 255 + 0.5).astype(np.uint8)
        # etcpak takes RGBA (red lands in the block's R bits: checked against a decoder).
        data = (etcpak.compress_etc2_rgba if fmt == 1 else etcpak.compress_etc2_rgb)(b.tobytes(), w, h)
        levels.append((data, w, h))
        if w <= 4 or h <= 4 or len(levels) >= max_levels:
            break
        img = np.stack([np.asarray(Image.fromarray(img[..., c]).resize((w // 2, h // 2), Image.BOX), np.float32) for c in range(img.shape[2])], -1)
    return levels


def pack_textures(size=2048):
    """Each scanned set at full resolution (2K), ETC2-compressed with its mip chain: 2.8 MB a layer on the GPU."""
    import json
    import numpy as np
    from PIL import Image
    sets = json.load(open(os.path.join(OUT, "modules.json")))["textureSets"]
    for s in sets:
        def load(k, mode):
            for ext in ("jpg", "png"):
                p = os.path.join(TEX, f"{s}_{k}.{ext}")
                if os.path.exists(p):
                    im = Image.open(p).convert(mode)
                    if im.size != (size, size):
                        im = im.resize((size, size), Image.LANCZOS)
                    return np.asarray(im, np.float32) / 255.0
            return None
        c = load("diff", "RGB")
        ao = load("ao", "L")
        if ao is not None:
            c = c * (0.35 + 0.65 * ao[..., None])
        n = load("nor", "RGB")
        r = load("rough", "L")
        nr = np.stack([n[..., 0], n[..., 1], r if r is not None else np.full(n.shape[:2], 0.8, np.float32)], -1)
        write_ptx(os.path.join(OUT, f"tex_{s}_c.ptx"), etc2_mips(c), 0)
        write_ptx(os.path.join(OUT, f"tex_{s}_n.ptx"), etc2_mips(nr), 0)
        for old in (f"tex_{s}_c.webp", f"tex_{s}_n.webp"):
            if os.path.exists(os.path.join(OUT, old)):
                os.remove(os.path.join(OUT, old))
        print("packed", s)


def env_stacks():
    """Inside Blender: each sky as the renderer's four-level environment stack."""
    import bpy
    import numpy as np
    import json
    W, H = 128, 64
    meta = {}
    for mood, name in SKIES.items():
        img = bpy.data.images.load(os.path.join(HDRI, name), check_existing=True)
        w, h = img.size
        px = np.empty(w * h * 4, np.float32)
        img.pixels.foreach_get(px)
        px = px.reshape(h, w, 4)[..., :3].copy()                          # row 0 = bottom
        # The sun out of the sky: the key light is the sun (with its shadow map), so the environment must not light
        # with it again -- double-counted, nothing in shade is ever dark and the city reads as CG. Its energy is kept:
        # irradiance on a surface facing it, which sets the key light's strength.
        fu = (np.arange(w) + 0.5) / w; fv = (np.arange(h) + 0.5) / h
        fth = (fv - 0.5) * math.pi
        dsolid = (np.cos(fth)[:, None] * np.ones((1, w))) * (2 * math.pi / w) * (math.pi / h)
        flum = px @ np.array([0.2126, 0.7152, 0.0722], np.float32)
        upper = flum[h // 2:]
        sky_level = float(np.median(upper))
        mask = flum > max(30.0 * sky_level, 0.05 * float(flum.max()))
        if mask.sum() > 0 and flum.max() > 50.0 * sky_level:
            sun_rgb = (px[mask] * dsolid[mask][:, None]).sum(0)
            # What the sky round the sun looks like, in its place.
            ring = (flum > 3.0 * sky_level) & ~mask
            fill = px[ring].mean(0) if ring.any() else np.full(3, sky_level, np.float32)
            px[mask] = np.minimum(px[mask], fill)
        else:
            sun_rgb = np.zeros(3, np.float32)
        meta[mood] = {"sun": [float(x) for x in sun_rgb], "sky": sky_level}
        print(mood, "sun irradiance", [round(float(x), 2) for x in sun_rgb], "sky median", round(sky_level, 3))
        # Downsample to 128 x 64 for the convolutions (a 8192 x 8192 weight matrix per level).
        sw, sh = 128, 64
        small = px.reshape(sh, h // sh, sw, w // sw, 3).mean((1, 3))
        # Directions of the source texels (Blender equirect: u = atan2(dir.y, -dir.x)/2pi + 0.5, v from the bottom).
        u = (np.arange(sw) + 0.5) / sw; v = (np.arange(sh) + 0.5) / sh
        phi = (u - 0.5) * 2 * math.pi; theta = (v - 0.5) * math.pi
        bx = -np.cos(theta)[:, None] * np.cos(phi)[None, :]
        by = np.cos(theta)[:, None] * np.sin(phi)[None, :]
        bz = np.sin(theta)[:, None] * np.ones((1, sw))
        # Blender (x, y, z up) -> app (x, y up, z): (bx, bz, -by).
        src = np.stack([bx, bz, -by], -1).reshape(-1, 3)
        solid = (np.cos(theta)[:, None] * np.ones((1, sw))).reshape(-1) * (2 * math.pi / sw) * (math.pi / sh)
        rad = small.reshape(-1, 3)
        # Turn the sky about y so the sun lies at the key light's azimuth (found before it was taken out).
        if mask.any():
            iy, ix = np.unravel_index(int(np.argmax(np.where(mask, flum, 0))), mask.shape)
            th, ph = (iy + 0.5) / h * math.pi - math.pi / 2, ((ix + 0.5) / w - 0.5) * 2 * math.pi
            sun = np.array([-math.cos(th) * math.cos(ph), math.sin(th), -math.cos(th) * math.sin(ph)])
        else:
            lum = rad @ np.array([0.2126, 0.7152, 0.0722])
            sun = src[int(np.argmax(lum))]
        turn = math.atan2(KEY_DIR[0], KEY_DIR[2]) - math.atan2(sun[0], sun[2])
        c, s = math.cos(turn), math.sin(turn)
        src = np.stack([c * src[:, 0] + s * src[:, 2], src[:, 1], -s * src[:, 0] + c * src[:, 2]], -1)
        sd = np.array([c * sun[0] + s * sun[2], sun[1], -s * sun[0] + c * sun[2]])
        meta[mood]["dir"] = [float(x) for x in sd / np.linalg.norm(sd)]
        # Output directions, in the renderer's layout.
        ou = (np.arange(W) + 0.5) / W; ov = (np.arange(H) + 0.5) / H
        az = (ou - 0.5) * 2 * math.pi; el = (0.5 - ov) * math.pi
        dx = np.cos(el)[:, None] * np.sin(az)[None, :]
        dy = np.sin(el)[:, None] * np.ones((1, W))
        dz = -np.cos(el)[:, None] * np.cos(az)[None, :]
        dirs = np.stack([dx, dy, dz], -1).reshape(-1, 3)
        levels = []
        dots = dirs @ src.T                                               # (W*H, sw*sh)
        for rough in (0.25, 0.45, 0.7):
            n = 2.0 / max(rough ** 4, 1e-4) - 2.0
            wgt = np.power(np.clip(dots, 0, 1), n) * solid
            levels.append((wgt @ rad) / np.maximum(wgt.sum(1, keepdims=True), 1e-9))
        wgt = np.clip(dots, 0, 1) * solid
        levels.append((wgt @ rad) / math.pi)
        stack = np.concatenate([l.reshape(H, W, 3) for l in levels], 0)   # rows top to bottom
        m = np.clip(stack.max(-1, keepdims=True) / 8.0, 1e-4, 1.0)
        m = np.ceil(m * 255) / 255
        rgb = np.clip(stack / (m * 8.0), 0, 1) ** (1 / 2.2)
        out = np.concatenate([rgb, m], -1)[::-1]                          # Blender images are stored bottom-up
        im = bpy.data.images.new(f"env_city_{mood}", W, H * 4, alpha=True, float_buffer=False)
        im.colorspace_settings.name = "Non-Color"
        im.pixels[:] = out.astype(np.float32).ravel()
        im.filepath_raw = os.path.join(OUT, f"env_city_{mood}.png")
        im.file_format = "PNG"
        im.save()
        print("env", mood, "sun turned", round(math.degrees(turn)))
    with open(os.path.join(OUT, "env_city.json"), "w") as f:
        json.dump(meta, f, indent=1)


SKY_WIDTH = 8192
SKY_LOW_DEG = 15.0          # the sky texture runs from the zenith to this far below the horizon


def sky_floats(out_dir):
    """Inside Blender (headless): each 8K sky turned like env_stacks, cropped to its upper part, as float32 .npy."""
    import bpy
    import numpy as np
    for mood, name in SKIES_8K.items():
        img = bpy.data.images.load(os.path.join(HDRI, name), check_existing=True)
        w, h = img.size
        px = np.empty(w * h * 4, np.float32)
        img.pixels.foreach_get(px)
        px = px.reshape(h, w, 4)[..., :3]
        # The sun's azimuth, as env_stacks finds it (brightest texel of a 128 x 64 average).
        small = px.reshape(64, h // 64, 128, w // 128, 3).mean((1, 3))
        u = (np.arange(128) + 0.5) / 128; v = (np.arange(64) + 0.5) / 64
        phi = (u - 0.5) * 2 * math.pi; theta = (v - 0.5) * math.pi
        lum = small @ np.array([0.2126, 0.7152, 0.0722])
        iy, ix = np.unravel_index(int(np.argmax(lum)), lum.shape)
        bx = -math.cos(theta[iy]) * math.cos(phi[ix]); by = math.cos(theta[iy]) * math.sin(phi[ix])
        sun = (bx, -by)   # app (x, z)
        turn = math.atan2(KEY_DIR[0], KEY_DIR[2]) - math.atan2(sun[0], sun[1])
        c, s = math.cos(turn), math.sin(turn)
        W = SKY_WIDTH
        H = int(round(W / 2 * (90 + SKY_LOW_DEG) / 180 / 4)) * 4
        su = (np.arange(W) + 0.5) / W
        sv = (np.arange(H) + 0.5) / H * ((90 + SKY_LOW_DEG) / 180)
        saz = (su - 0.5) * 2 * math.pi; sel = (0.5 - sv) * math.pi
        rows = []
        for r0 in range(0, H, 256):
            el = sel[r0:r0 + 256]
            ax = np.cos(el)[:, None] * np.sin(saz)[None, :]; ay = np.sin(el)[:, None] * np.ones((1, W)); az = -np.cos(el)[:, None] * np.cos(saz)[None, :]
            rx = c * ax - s * az; rz = s * ax + c * az
            bx_, by_, bz_ = rx, -rz, ay
            hu = (np.arctan2(by_, -bx_) / (2 * math.pi) + 0.5) % 1.0
            hv = np.arctan2(bz_, np.hypot(bx_, by_)) / math.pi + 0.5
            # Bilinear from the source.
            fx = hu * w - 0.5; fy = hv * h - 0.5
            x0 = np.floor(fx).astype(int); y0 = np.floor(fy).astype(int); tx = (fx - x0)[..., None]; ty = (fy - y0)[..., None]
            x0m = x0 % w; x1m = (x0 + 1) % w; y0c = np.clip(y0, 0, h - 1); y1c = np.clip(y0 + 1, 0, h - 1)
            rows.append((px[y0c, x0m] * (1 - tx) + px[y0c, x1m] * tx) * (1 - ty) + (px[y1c, x0m] * (1 - tx) + px[y1c, x1m] * tx) * ty)
        sky = np.concatenate(rows, 0).astype(np.float32)
        # Below the horizon a sky-only panorama has no ground worth showing: the haze at the horizon instead.
        el_deg = np.degrees(sel)
        band = (el_deg > 0.5) & (el_deg < 2.5)
        haze = sky[band].reshape(-1, 3).mean(0)
        k = np.clip((0.5 - el_deg) / 2.0, 0, 1)[:, None, None]
        sky = sky * (1 - k) + haze[None, None, :] * k
        np.save(os.path.join(out_dir, f"sky_{mood}.npy"), sky)
        print("sky", mood, sky.shape, "turn", round(math.degrees(turn)))


def sky_ptx(in_dir):
    """The .npy skies as ETC2 RGB, one level (the sky is only ever magnified). Read as RGBM with M = 1 (ETC2 RGB
    samples alpha 1): rgb = (radiance / 8)^(1/2.2). A per-texel multiplier would be block-compressed into contour
    rings across smooth gradients; the sky never needs more than 8."""
    import numpy as np
    for mood in SKIES_8K:
        sky = np.load(os.path.join(in_dir, f"sky_{mood}.npy"))
        rgb = np.clip(sky / 8.0, 0, 1) ** (1 / 2.2)
        lv = etc2_mips(rgb.astype(np.float32), fmt=0, max_levels=1)
        write_ptx(os.path.join(OUT, f"sky_city_{mood}.ptx"), lv, 0)
        old = os.path.join(OUT, f"sky_city_{mood}.png")
        if os.path.exists(old):
            os.remove(old)
        print("sky", mood, lv[0][1], "x", lv[0][2])


# Sky-only panoramas for the backdrop (a street panorama's own buildings, trees and parked cars would show at the
# end of every avenue); the environment light (env_stacks) keeps the street panoramas' urban bounce.
SKIES_8K = {"day": "kloofendal_48d_partly_cloudy_puresky_8k.hdr", "dusk": "qwantani_dusk_2_puresky_8k.hdr"}


if __name__ == "__main__":
    import sys
    if len(sys.argv) > 2 and sys.argv[1] == "sky":
        sky_ptx(sys.argv[2])
    else:
        pack_textures()
