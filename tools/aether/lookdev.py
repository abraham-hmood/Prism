"""
Aether's look development on the PC: renders an exported look with the app's own shaders.

    python tools/aether/lookdev.py <look-dir> <out.png> [--size 540x1170] [--full] [--key 2.2] [--env 1.6]
                                    [--exposure 1.0] [--flip -1] [--yaw 0] [--zoom 1] [--panY 0] [--noroom]

A look directory comes from the core test `AetherLookExportTest` (AETHER_LOOK_EXPORT=<dir>): the body as the look shapes
it, the garments and hair as the app builds them, and everything the renderer's uniforms come from. The shader source is
read from AetherScanShaders.kt and the tuning (KEY_GAIN, ENV_GAIN, EXPOSURE, KEY_DIR...) from AetherScanRenderer.kt, so
what renders here is what the phone draws -- the point is to tune lighting and materials against reference photographs
without a phone in the loop.

Needs moderngl, numpy and Pillow, and a desktop GPU whose driver accepts `#version 300 es` (ARB_ES3_compatibility).
"""
import argparse
import json
import math
import os
import re
import struct
import sys
import textwrap

import moderngl
import numpy as np
from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SHADERS = os.path.join(ROOT, "app", "src", "main", "java", "com", "prism", "launcher", "aether", "AetherScanShaders.kt")
RENDERER = os.path.join(ROOT, "app", "src", "main", "java", "com", "prism", "launcher", "aether", "AetherScanRenderer.kt")
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets", "3dmodels", "aether_scan")


def kotlin_shaders():
    src = open(SHADERS, encoding="utf-8").read()
    blocks = {m.group(1): textwrap.dedent(m.group(2)).strip("\n") for m in re.finditer(r'val (\w+) = """(.*?)"""\.trimIndent\(\)', src, re.S)}
    consts = {"MAKEUP_SLOTS": "21"}

    def expand(text):
        return re.sub(r"\$(\w+)", lambda m: expand(blocks[m.group(1)]) if m.group(1) in blocks else consts[m.group(1)], text)
    out = {k: expand(v) for k, v in blocks.items()}
    # LOOKDEV_PATCH="old=>new;;old2=>new2": edits the shaders for an experiment, without touching the app.
    for edit in filter(None, os.environ.get("LOOKDEV_PATCH", "").split(";;")):
        old, new = edit.split("=>", 1)
        out = {k: v.replace(old, new) for k, v in out.items()}
    return out


def kotlin_tuning():
    src = open(RENDERER, encoding="utf-8").read()
    t = {}
    for name in ("KEY_GAIN", "ENV_GAIN", "EXPOSURE", "NORMAL_FLIP_Y", "FOV_Y_DEGREES"):
        t[name] = float(re.search(name + r"\s*=\s*(-?[\d.]+)f", src).group(1))
    k = re.search(r"KEY_DIR = normalise\((-?[\d.]+)f, (-?[\d.]+)f, (-?[\d.]+)f\)", src)
    v = np.array([float(k.group(i)) for i in (1, 2, 3)])
    t["KEY_DIR"] = v / np.linalg.norm(v)
    iris = re.search(r"IRIS_COLOUR = floatArrayOf\((-?[\d.]+)f, (-?[\d.]+)f, (-?[\d.]+)f\)", src)
    t["IRIS_COLOUR"] = [float(iris.group(i)) for i in (1, 2, 3)]
    return t


# android.opengl.Matrix, column-major float[16] as numpy (4x4, M[col][row] layout kept via .T on upload).
def look_at(eye, centre, up):
    f = np.array(centre, float) - eye; f /= np.linalg.norm(f)
    s = np.cross(f, up); s /= np.linalg.norm(s)
    u = np.cross(s, f)
    m = np.identity(4)
    m[0, :3] = s; m[1, :3] = u; m[2, :3] = -f
    return m @ translate(-np.array(eye, float))


def translate(t):
    m = np.identity(4); m[:3, 3] = t; return m


def rotate(deg, axis):
    a = math.radians(deg); x, y, z = np.array(axis, float) / np.linalg.norm(axis)
    c, s = math.cos(a), math.sin(a)
    r = np.array([[c + x * x * (1 - c), x * y * (1 - c) - z * s, x * z * (1 - c) + y * s],
                  [y * x * (1 - c) + z * s, c + y * y * (1 - c), y * z * (1 - c) - x * s],
                  [z * x * (1 - c) - y * s, z * y * (1 - c) + x * s, c + z * z * (1 - c)]])
    m = np.identity(4); m[:3, :3] = r; return m


def perspective(fovy, aspect, near, far):
    f = 1 / math.tan(math.radians(fovy) / 2)
    m = np.zeros((4, 4))
    m[0, 0] = f / aspect; m[1, 1] = f; m[2, 2] = (far + near) / (near - far); m[2, 3] = 2 * far * near / (near - far); m[3, 2] = -1
    return m


def ortho(l, r, b, t, n, f):
    m = np.identity(4)
    m[0, 0] = 2 / (r - l); m[1, 1] = 2 / (t - b); m[2, 2] = -2 / (f - n)
    m[0, 3] = -(r + l) / (r - l); m[1, 3] = -(t + b) / (t - b); m[2, 3] = -(f + n) / (f - n)
    return m


def read_mesh(path):
    raw = open(path, "rb").read()
    nf, ni = struct.unpack_from("<2I", raw, 0)
    v = np.frombuffer(raw, "<f4", nf, 8)
    i = np.frombuffer(raw, "<u4", ni, 8 + nf * 4)
    return v, i


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("look"); ap.add_argument("out")
    ap.add_argument("--size", default="540x1170")
    ap.add_argument("--full", action="store_true", help="the wardrobe's whole-figure framing")
    ap.add_argument("--key", type=float); ap.add_argument("--env", type=float); ap.add_argument("--exposure", type=float)
    ap.add_argument("--flip", type=float)
    ap.add_argument("--yaw", type=float, default=0.0); ap.add_argument("--zoom", type=float, default=1.0)
    ap.add_argument("--panY", type=float, default=0.0)
    ap.add_argument("--time", type=float, default=4.0)
    ap.add_argument("--noroom", action="store_true")
    ap.add_argument("--noshadow", action="store_true")
    ap.add_argument("--noface", action="store_true")
    ap.add_argument("--stride", type=float, help="a walking pose from the spinal cord: left hip flexion (deg); the right leg is in stance")
    a = ap.parse_args()
    W, H = (int(x) for x in a.size.split("x"))
    sh = kotlin_shaders(); tune = kotlin_tuning()
    key_gain = a.key if a.key is not None else tune["KEY_GAIN"]
    env_gain = a.env if a.env is not None else tune["ENV_GAIN"]
    exposure = a.exposure if a.exposure is not None else tune["EXPOSURE"]
    flip = a.flip if a.flip is not None else tune["NORMAL_FLIP_Y"]
    look = json.load(open(os.path.join(a.look, "look.json"), encoding="utf-8"))
    lm = {k: np.array(v, float) for k, v in look["landmarks"].items()}

    ctx = moderngl.create_standalone_context(require=430)
    ctx.enable(moderngl.DEPTH_TEST)

    def program(vs, fs):
        return ctx.program(vertex_shader=sh[vs], fragment_shader=sh[fs])

    body_p = program("BODY_VERTEX", "BODY_FRAGMENT")
    cloth_p = program("CLOTH_VERTEX", "CLOTH_FRAGMENT")
    hair_p = program("HAIR_VERTEX", "HAIR_FRAGMENT")
    sbody_p = program("BODY_VERTEX", "SHADOW_FRAGMENT")
    scloth_p = program("CLOTH_VERTEX", "SHADOW_FRAGMENT")
    shair_p = program("HAIR_VERTEX", "SHADOW_FRAGMENT")
    city_p = program("CITY_VERTEX", "CITY_FRAGMENT")
    far_p = program("CITY_FAR_VERTEX", "CITY_FAR_FRAGMENT")
    cshadow_p = program("CITY_SHADOW_VERTEX", "SHADOW_FRAGMENT")
    sky_p = program("SKY_VERTEX", "SKY_FRAGMENT")

    def tex(name, repeat=False, mip=True):
        im = Image.open(os.path.join(ASSETS, name))
        im = im.convert("RGBA")
        t = ctx.texture(im.size, 4, im.tobytes())
        t.repeat_x = t.repeat_y = repeat
        if mip:
            t.build_mipmaps(); t.filter = (moderngl.LINEAR_MIPMAP_LINEAR, moderngl.LINEAR)
        else:
            t.filter = (moderngl.LINEAR, moderngl.LINEAR)
        return t, im.size

    albedo, _ = tex("albedo.webp"); mask, _ = tex("mask.png"); normal, _ = tex("normal.webp")
    surface, _ = tex("surface.webp"); skin, _ = tex("skin_detail.png", True); fabric, _ = tex("fabric_tiles.png", True)
    env, _ = tex("env_levels.png", True, False)
    has_face = os.path.exists(os.path.join(ASSETS, "face.webp")) and not a.noface
    if has_face:
        face_tex, _ = tex("face.webp"); face_w, _ = tex("face_weight.png")

    layouts = {
        "body": [("aPos", 3), ("aNormal", 3), ("aUv", 2), ("aFold", 3), ("aHair", 1), ("aPart", 1), ("aArm", 1), ("aUvScale", 1), ("aFace", 3)],
        "cloth": [("aPos", 3), ("aNormal", 3), ("aPat", 2), ("aEdge", 1), ("aArm", 1)],
        "hair": [("aPos", 3), ("aTangent", 3), ("aNormal", 3), ("aAlong", 1), ("aSeed", 1)],
        "city": [("aPos", 3), ("aNormal", 3), ("aFace", 2), ("aSize", 2), ("aKind", 1), ("aSeed", 1)],
    }

    def vao(prog, kind, verts, idx):
        fmt, names = [], []
        for n, k in layouts[kind]:
            if n in prog:
                fmt.append("%df" % k); names.append(n)
            else:
                fmt.append("%dx4" % k)
        return ctx.vertex_array(prog, [(ctx.buffer(verts.tobytes()), " ".join(fmt), *names)], ctx.buffer(idx.astype("<u4").tobytes()), index_element_size=4)

    bv, bi = read_mesh(os.path.join(a.look, "body.bin"))
    garments = [(g, read_mesh(os.path.join(a.look, g["file"]))) for g in look["garments"]]
    hair = read_mesh(os.path.join(a.look, look["hair"])) if look.get("hair") else None

    # Framing (applyFraming).
    height = lm["crown"][1]
    aspect = W / H
    half_tan = math.tan(math.radians(tune["FOV_Y_DEGREES"] / 2))
    focus, hw, hh = (0.5, 0.2, 0.54) if a.full else (0.74, 0.15, 0.3)
    distance = max(hw * height / (half_tan * aspect), hh * height / half_tan) / a.zoom
    focus_y = height * focus
    centre_y = focus_y + a.panY
    eye = np.array([0.0, centre_y, distance])
    view = look_at(eye, [0.0, centre_y, 0.0], [0, 1, 0])
    room = not a.noroom
    proj = perspective(tune["FOV_Y_DEGREES"], aspect, max(0.01, distance * 0.02), 300 * 1.6 if room else distance + height * 4)
    style = look.get("style", [0.0] * 28)
    city = look.get("city") if room and os.path.exists(os.path.join(a.look, "city_instances.bin")) else None
    night = 1.0 if (city and city["night"] >= 0.5) else 0.0
    if night:
        key_gain *= 0.25
    model = translate([0, focus_y, 0]) @ rotate(0.0, [1, 0, 0]) @ rotate(a.yaw, [0, 1, 0]) @ translate([0, -focus_y, 0])
    mvp = proj @ view @ model
    nmat = model[:3, :3]
    if city:
        sole = min(lm["toe_l"][1], lm["toe_r"][1]) - 0.015
        city_model = model @ translate([0, sole - city["curb"], 0])
        city_mvp = proj @ view @ city_model
        CITY = os.path.join(ROOT, "app", "src", "main", "assets", "3dmodels", "city")
        mood = "dusk" if night else "day"
        sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "city"))
        import city_tex
        def ctex(name, repeat=True):
            im = Image.open(os.path.join(CITY, name)).convert("RGBA")
            t = ctx.texture(im.size, 4, im.tobytes()); t.repeat_x = repeat; t.repeat_y = False; t.filter = (moderngl.LINEAR, moderngl.LINEAR)
            return t
        envj = json.load(open(os.path.join(CITY, "env_city.json")))[mood]
        sun_l = 0.2126 * envj["sun"][0] + 0.7152 * envj["sun"][1] + 0.0722 * envj["sun"][2]
        if a.key is None: key_gain = sun_l / math.pi * env_gain / 0.912
        if a.exposure is None: exposure = 1.29 / (0.45 * key_gain + envj["sky"] * env_gain) * (0.55 if night else 1.0)
        if "dir" in envj: tune["KEY_DIR"] = np.array(envj["dir"], dtype=float)
        print("city light: key", round(key_gain, 3), "exposure", round(exposure, 3))
        env = ctex(f"env_city_{mood}.png")
        sky_px = city_tex.read_ptx(os.path.join(CITY, f"sky_city_{mood}.ptx"))
        sky_tex = ctx.texture((sky_px.shape[1], sky_px.shape[0]), 4, sky_px.tobytes())
        sky_tex.repeat_x = True; sky_tex.repeat_y = False; sky_tex.filter = (moderngl.LINEAR, moderngl.LINEAR)
    else:
        city_mvp = None

    # The sun's shadow map (shadowPass). The sun belongs to the world: it turns with the orbit, and the sky with it
    # (AetherScanRenderer.applyFraming: keyWorld = R k, uEnvRot = R^T).
    R3 = model[:3, :3]
    k = R3 @ tune["KEY_DIR"]
    env_rot = R3.T
    c = model @ np.array([0, height * 0.5, 0, 1])
    lview = look_at(c[:3] + k * 3, c[:3], [0, 1, 0])
    half = height * 0.62
    lproj = ortho(-half, half, -half, half, 0.5, 6.0)
    lvp = lproj @ lview
    bias = np.array([[0.5, 0, 0, 0.5], [0, 0.5, 0, 0.5], [0, 0, 0.5, 0.5], [0, 0, 0, 1]])
    shadow_mat = bias @ lvp
    SIZE = 2048
    depth = ctx.depth_texture((SIZE, SIZE))
    depth.compare_func = "<="
    depth.filter = (moderngl.LINEAR, moderngl.LINEAR)
    sfbo = ctx.framebuffer(depth_attachment=depth)

    def m4(m):
        return m.T.astype("f4").tobytes()

    def put(prog, name, value):
        if name not in prog: return
        u = prog[name]
        if isinstance(value, np.ndarray) and value.shape == (4, 4): u.write(m4(value))
        elif isinstance(value, np.ndarray) and value.shape == (3, 3): u.write(value.T.astype("f4").tobytes())
        elif isinstance(value, (list, tuple, np.ndarray)): u.value = tuple(float(x) for x in value)
        else: u.value = value

    def style_uniforms(prog):
        u = style
        put(prog, "uToon", u[0:4]); put(prog, "uGrade", u[4:8]); put(prog, "uTint", u[8:12]); put(prog, "uInk", u[12:16])
        put(prog, "uRimStyle", u[16:20]); put(prog, "uOutlineInk", u[20:23]); put(prog, "uOutlineInkOn", 1.0 if u[23] > 0 else 0.0)
        put(prog, "uSpecStyle", u[24:28]); put(prog, "uOutlinePass", 0.0); put(prog, "uOutline", 0.0)

    def common(prog, matrix):
        put(prog, "uMvp", matrix); put(prog, "uModel", city_model if matrix is city_mvp and city else model); put(prog, "uNormalMatrix", nmat)
        put(prog, "uCityShadow", 13); put(prog, "uCityShadowOn", 1.0 if city else 0.0)
        if city:
            put(prog, "uCityShadowMat", city_shadow_mat); put(prog, "uCityShadowTexel", (1 / 2048, 1 / 2048))
        style_uniforms(prog)
        put(prog, "uEye", eye); put(prog, "uKeyDir", k); put(prog, "uRimColour", (0.49, 0.62, 1.0))
        put(prog, "uEnvRot", env_rot); put(prog, "uEnvRotOn", 1.0)
        put(prog, "uTime", a.time); put(prog, "uBreathPhase", a.time * 15 / 60 % 1.0); put(prog, "uBreathAmp", 1.0); put(prog, "uSlump", 0.0)
        for n, key in (("uNeck", "neck"), ("uChest", "chest"), ("uPelvis", "pelvis"), ("uShoulderL", "shoulder_l"), ("uElbowL", "elbow_l"),
                       ("uElbowR", "elbow_r"), ("uWristL", "wrist_l"), ("uWristR", "wrist_r"), ("uShoulderR", "shoulder_r")):
            put(prog, n, lm[key])
        put(prog, "uGroundY", 0.0); put(prog, "uPoseOn", 0.0)
        if a.stride is not None:
            # As AetherSpinalCord leaves the legs mid-stride: left swinging through, right in late stance.
            put(prog, "uGaitOn", 1.0)
            for n, key in (("uHipL", "hip_l"), ("uKneeL", "knee_l"), ("uAnkleL", "ankle_l"), ("uHipR", "hip_r"), ("uKneeR", "knee_r"), ("uAnkleR", "ankle_r")):
                put(prog, n, lm[key])
            put(prog, "uLegL", (a.stride, 45.0, 6.0)); put(prog, "uLegR", (-0.8 * a.stride, 8.0, -12.0))
            put(prog, "uGaitArms", (-0.45 * a.stride, 0.36 * a.stride))
        if matrix is mvp or (city and matrix is city_mvp):
            put(prog, "uEnv", 5); put(prog, "uShadow", 6); put(prog, "uShadowMat", shadow_mat)
            put(prog, "uShadowOn", 0.0 if a.noshadow else 1.0); put(prog, "uShadowTexel", (1 / SIZE, 1 / SIZE))
            put(prog, "uEnvGain", env_gain); put(prog, "uKeyGain", key_gain); put(prog, "uExposure", exposure)

    hc = look.get("hairColour")

    def hair_colour(prog):
        orig = lm["hair_colour"]
        put(prog, "uHairOrig", orig); put(prog, "uHairOn", 1.0 if hc else 0.0)
        put(prog, "uHairBase", hc["base"] if hc else orig); put(prog, "uHairHi", hc["hi"] if hc else orig)
        put(prog, "uHairHiAmt", hc["hiAmt"] if hc else 0.0); put(prog, "uHairEnds", hc["ends"] if hc else orig)
        put(prog, "uHairEndsStart", hc["endsStart"] if hc else 1.0); put(prog, "uHairShine", hc["shine"] if hc else 0.5)

    def body_uniforms(prog):
        f = look["face"]
        put(prog, "uFlush", 0.0)
        put(prog, "uFaceO", f[0:3]); put(prog, "uFaceR", f[3:6]); put(prog, "uFaceU", f[6:9]); put(prog, "uFaceF", f[9:12])
        put(prog, "uIod", f[12]); put(prog, "uEyeL", f[13:15]); put(prog, "uEyeR", f[15:17])
        iod = f[12]
        for name, key in (("uEyeCL", "eye_l"), ("uEyeCR", "eye_r")):
            e = lm[key]; put(prog, name, e - np.array(f[9:12]) * 0.17 * iod)
        eye_scale = 1 + style[25]
        put(prog, "uEyeRad", 0.185 * iod * eye_scale); put(prog, "uPupil", 0.35); put(prog, "uIrisColour", tune["IRIS_COLOUR"])
        put(prog, "uNeckY", lm["neck"][1]); put(prog, "uChinY", lm["chin"][1]); put(prog, "uBlink", 0.0)
        put(prog, "uGaze", (0.0, 0.0))
        put(prog, "uLidColour", lm["lid_colour"]); put(prog, "uSkinColour", lm["skin_colour"])
        es = look["eyeShape"]
        put(prog, "uSkinGain", look["skinGain"]); put(prog, "uEyeShape", (es[0] * eye_scale, es[1] * eye_scale, es[2]))
        suit = lm.get("suit_colour", np.array([0.8, 0.7, 0.68]))
        put(prog, "uSuitLum", 0.299 * suit[0] + 0.587 * suit[1] + 0.114 * suit[2])
        put(prog, "uFold", float(look["fold"])); put(prog, "uCrownY", lm["crown"][1]); put(prog, "uHairLowY", lm["chest"][1] - 0.05)
        hair_colour(prog)
        mk = look["makeup"]
        for name, arr in zip(("uMkA", "uMkB", "uMkC"), mk):
            if name in prog: prog[name].write(np.array(arr, "f4").tobytes())
        put(prog, "uNormalFlipY", flip)

    def cloth_uniforms(prog, g):
        put(prog, "uColour", g["colour"]); put(prog, "uAccent", g["accent"]); put(prog, "uPattern", int(g["pattern"]))
        put(prog, "uScale", g["scale"]); put(prog, "uSheen", g["sheen"]); put(prog, "uLoose", min(max((g["fit"] - 0.004) / 0.02, 0), 1))
        put(prog, "uWeaveLayer", float(g["layer"])); put(prog, "uWeaveTiles", g["tiles"]); put(prog, "uWeaveRough", g["rough"])
        put(prog, "uWeaveSheen", g["weaveSheen"]); put(prog, "uSeeThrough", 1.0 if g["seeThrough"] else 0.0)

    body_v = vao(body_p, "body", bv, bi); sbody_v = vao(sbody_p, "body", bv, bi)
    cloth_v = [(g, vao(cloth_p, "cloth", v, i), vao(scloth_p, "cloth", v, i)) for g, (v, i) in garments]
    hair_v = (vao(hair_p, "hair", *hair), vao(shair_p, "hair", *hair)) if hair else None

    # The city: the library, its instances sorted by distance into levels of detail (AetherCity.sort), its shadows.
    if city:
        import zlib
        meta = json.load(open(os.path.join(CITY, "modules.json")))
        raw = zlib.decompress(open(os.path.join(CITY, "modules.bin"), "rb").read())
        nv, ni = struct.unpack_from("<2I", raw, 0)
        # The header counts vertices (9 floats each) and indices.
        mod_v = ctx.buffer(raw[8:8 + nv * 36]); mod_i = ctx.buffer(raw[8 + nv * 36:8 + nv * 36 + ni * 4])
        matA = np.zeros((48, 4), "f4"); matB = np.zeros((48, 4), "f4")
        kinds = ["opaque", "glass", "leaf", "lamp", "room", "head", "tail", "signal", "paint", "interior"]
        for i, m in enumerate(meta["materials"]):
            matA[i] = (*m["tint"], m["layer"]); matB[i] = (m["scale"], m["rough"], m["metal"], kinds.index(m["kind"]))
        def tex_array(suffix):
            ims = [city_tex.read_ptx(os.path.join(CITY, f"tex_{s}_{suffix}.ptx")) for s in meta["textureSets"]]
            t = ctx.texture_array((ims[0].shape[1], ims[0].shape[0], len(ims)), 4, np.stack(ims).tobytes())
            t.build_mipmaps(); t.filter = (moderngl.LINEAR_MIPMAP_LINEAR, moderngl.LINEAR); t.repeat_x = t.repeat_y = True
            t.anisotropy = 16.0
            return t
        col_arr, nrm_arr = tex_array("c"), tex_array("n")
        farA = np.zeros((32, 4), "f4"); farB = np.zeros((32, 4), "f4")
        for m, f in city["far"].items():
            farA[int(m)] = f[0:4]; farB[int(m)] = f[4:8]
        inst = np.frombuffer(open(os.path.join(a.look, "city_instances.bin"), "rb").read()[8:], "<f4").reshape(-1, 9)
        home = city["home"]
        px = inst[:, 1] + home[0]; py = home[1] - inst[:, 3]
        d = np.hypot(px - home[0], py - home[1])
        mods_i = inst[:, 0].astype(int)
        facades = {int(m) for m in city["far"]}
        def bands(m):
            if m in facades: return (25, 70, 140, 1e9)
            if m in (21, 22, 23): return (25, 60, 150, 0)
            if m in (12, 20): return (30, 80, 200, 0)
            if m in (9, 10): return (40, 100, 260, 0)
            return (20, 50, 100, 0)
        lod = np.full(len(inst), -1)
        for m in np.unique(mods_i):
            b = bands(m); s_ = mods_i == m
            lod[s_] = np.select([d[s_] < b[0], d[s_] < b[1], d[s_] < b[2], d[s_] < b[3]], [0, 1, 2, 3], -1)
        cv, ci = read_mesh(os.path.join(a.look, "city.bin"))
        neutral = ctx.buffer(np.array([0, 0, 0, 0, 0, 1, 1, 1, 0.5], "f4").tobytes())
        def fmt(prog, items):
            out, names = [], []
            for n, k in items:
                if n in prog: out.append(f"{k}f"); names.append(n)
                else: out.append(f"{k}x4")
            return " ".join(out), names
        def ground_vao(prog):
            f1, n1 = fmt(prog, [("aPos", 3), ("aNormal", 3), ("aUv", 2), ("aMat", 1)])
            f2, n2 = fmt(prog, [("iModule", 1), ("iA", 4), ("iB", 4)])
            return ctx.vertex_array(prog, [(ctx.buffer(cv.tobytes()), f1, *n1), (neutral, f2 + "/i", *n2)], ctx.buffer(ci.astype("<u4").tobytes()), index_element_size=4)
        # The buildings' shadows: the masses in the ground mesh, an orthographic view down the key light.
        cc = city_model @ np.array([0, 0, 0, 1.0])
        clv = look_at(cc[:3] + k * 400, cc[:3], [0, 1, 0])
        cvp = ortho(-110, 110, -110, 110, 1.0, 880.0) @ clv
        city_shadow_mat = bias @ cvp
        cdepth = ctx.depth_texture((2048, 2048)); cdepth.compare_func = "<="; cdepth.filter = (moderngl.LINEAR, moderngl.LINEAR)
        cfbo = ctx.framebuffer(depth_attachment=cdepth); cfbo.use(); cfbo.clear(depth=1.0); ctx.viewport = (0, 0, 2048, 2048)
        put(cshadow_p, "uMvp", cvp @ city_model); ground_vao(cshadow_p).render()
        cdepth.use(13)

    # Shadow pass.
    lmvp = lvp @ model
    sfbo.use(); sfbo.clear(depth=1.0)
    ctx.viewport = (0, 0, SIZE, SIZE)
    common(sbody_p, lmvp); put(sbody_p, "uFold", float(look["fold"])); sbody_v.render()
    for g, _, sv in cloth_v:
        common(scloth_p, lmvp); sv.render()
    if hair_v:
        common(shair_p, lmvp); hair_v[1].render()

    # Main pass, 4x MSAA like the phone's surface.
    colour = ctx.renderbuffer((W, H), 4, samples=4); zbuf = ctx.depth_renderbuffer((W, H), samples=4)
    fbo = ctx.framebuffer([colour], zbuf); fbo.use(); ctx.viewport = (0, 0, W, H)
    fbo.clear(0.96, 0.96, 0.97, 1.0, depth=1.0)
    for unit, t in ((0, albedo), (1, mask), (2, normal), (3, surface), (4, skin), (5, env)):
        t.use(unit)
    depth.use(6)
    if city:
        # The photographed sky, then the city round her (AetherCity.draw).
        ctx.depth_mask = False
        ctx.disable(moderngl.DEPTH_TEST)
        common(sky_p, mvp)
        sky_tex.use(12); put(sky_p, "uSkyTex", 12); put(sky_p, "uSkyTexOn", 1.0); put(sky_p, "uNight", night); put(sky_p, "uSkyCrop", 105.0 / 180.0)
        put(sky_p, "uInvViewProj", np.linalg.inv(proj @ view))
        ctx.vertex_array(sky_p, []).render(vertices=3)
        ctx.enable(moderngl.DEPTH_TEST)
        ctx.depth_mask = True
        col_arr.use(10); nrm_arr.use(11); cdepth.use(13)
        for prog in (city_p, far_p):
            common(prog, city_mvp)
            if "uMatA" in prog: prog["uMatA"].write(matA.tobytes())
            if "uMatB" in prog: prog["uMatB"].write(matB.tobytes())
            put(prog, "uCityColour", 10); put(prog, "uCityNormal", 11); put(prog, "uNight", night); put(prog, "uFog", 0.0035)
        if "uFarA" in far_p: far_p["uFarA"].write(farA.tobytes()); far_p["uFarB"].write(farB.tobytes())
        put(city_p, "uGlassPass", 0.0)
        ground_vao(city_p).render()
        groups = []
        for (m, l) in sorted({(int(m), int(l)) for m, l in zip(mods_i, lod) if l in (0, 1, 2)}):
            sel = (mods_i == m) & (lod == l)
            L = meta["modules"][m]["lods"][l]
            buf = ctx.buffer(inst[sel].astype("f4").tobytes())
            f1, n1 = fmt(city_p, [("aPos", 3), ("aNormal", 3), ("aUv", 2), ("aMat", 1)])
            f2, n2 = fmt(city_p, [("iModule", 1), ("iA", 4), ("iB", 4)])
            va = ctx.vertex_array(city_p, [(mod_v, f1, *n1), (buf, f2 + "/i", *n2)], mod_i, index_element_size=4)
            groups.append((va, L, int(sel.sum())))
        for va, L, n in groups:
            if L["opaque"]: va.render(moderngl.TRIANGLES, vertices=L["opaque"], first=L["indexOffset"], instances=n)
        far = inst[lod == 3]
        if len(far):
            qb = ctx.buffer(np.array([0, 0, 1, 0, 0, 1, 1, 1], "f4").tobytes())
            f2, n2 = fmt(far_p, [("iModule", 1), ("iA", 4), ("iB", 4)])
            ctx.vertex_array(far_p, [(qb, "2f", "aCorner"), (ctx.buffer(far.astype("f4").tobytes()), f2 + "/i", *n2)]).render(moderngl.TRIANGLE_STRIP, vertices=4, instances=len(far))
        ctx.enable(moderngl.BLEND); ctx.blend_func = moderngl.SRC_ALPHA, moderngl.ONE_MINUS_SRC_ALPHA; ctx.depth_mask = False
        put(city_p, "uGlassPass", 1.0)
        for va, L, n in groups:
            if L["glass"]: va.render(moderngl.TRIANGLES, vertices=L["glass"], first=L["indexOffset"] + L["opaque"], instances=n)
        ctx.disable(moderngl.BLEND); ctx.depth_mask = True
        print("city: %d instances drawn (%d far quads), %d groups" % (int((lod >= 0).sum()), len(far), len(groups)))
    common(body_p, mvp); body_uniforms(body_p)
    for n, unit in (("uAlbedo", 0), ("uMask", 1), ("uNormalMap", 2), ("uSurface", 3), ("uSkinDetail", 4)): put(body_p, n, unit)
    if has_face:
        face_tex.use(8); face_w.use(9); put(body_p, "uFaceTex", 8); put(body_p, "uFaceWeight", 9)
    put(body_p, "uFaceOn", 1.0 if has_face else 0.0)
    body_v.render()
    if cloth_v:
        fabric.use(2)
        for layer, (g, cv, _) in enumerate(cloth_v):
            ctx.polygon_offset = (-1.0, -2.0 * (layer + 1))
            common(cloth_p, mvp); put(cloth_p, "uFabric", 2); cloth_uniforms(cloth_p, g); cv.render()
        ctx.polygon_offset = (0.0, 0.0)
    if hair_v:
        common(hair_p, mvp); hair_colour(hair_p)
        ctx.enable_direct(0x809E)   # GL_SAMPLE_ALPHA_TO_COVERAGE
        hair_v[0].render()
        ctx.disable_direct(0x809E)
    if style[23] > 0:
        # Ink lines: the inverted hull (the renderer's outlines()).
        ctx.enable(moderngl.CULL_FACE); ctx.front_face = "ccw"; ctx.cull_face = "front"
        for prog, v in [(body_p, body_v)] + [(cloth_p, cv) for _, cv, _ in cloth_v]:
            put(prog, "uOutline", style[23]); put(prog, "uOutlinePass", 1.0); v.render()
            put(prog, "uOutline", 0.0); put(prog, "uOutlinePass", 0.0)
        ctx.disable(moderngl.CULL_FACE)
    out = ctx.framebuffer([ctx.renderbuffer((W, H), 4)])
    ctx.copy_framebuffer(out, fbo)
    img = Image.frombytes("RGBA", (W, H), out.read(components=4)).transpose(Image.FLIP_TOP_BOTTOM).convert("RGB")
    img.save(a.out)
    print("rendered", a.out, "key", key_gain, "env", env_gain, "exposure", exposure)


if __name__ == "__main__":
    sys.exit(main())
