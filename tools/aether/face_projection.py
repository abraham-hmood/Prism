"""
Aether's face texture, made the way a texture artist projects photography onto a head (Mari, ZBrush Spotlight).

The scan's atlas gives her whole face about 250 pixels: too few for skin to read as skin at a conversation's distance.
So the face gets its own texture, addressed by a front projection in her face frame (ScanDraw.faceProjection), and this
script makes it:

    1. render the scan's albedo, unlit, straight on in that projection (with how squarely each pixel faces the camera);
    2. refine it with a photographic Stable Diffusion model (img2img, low strength, so eyes, nose and mouth stay where
       they are) into bare skin with real texture;
    3. keep the model's detail and colour but the scan's large-scale light (so no lighting is baked in), and feather it
       out where the projection grazes the surface.

    python tools/aether/face_projection.py <look-dir> [--strength 0.42] [--seed 7]

<look-dir> is an export of her unshaped body (AetherLookExportTest with AETHER_LOOK_QUERY=nude). Writes
app/src/main/assets/3dmodels/aether_scan/face.webp (RGB) and face_weight.png (the blend weight), plus previews next to
the look. The projection's extent must match ScanDraw.FACE_EXTENT.
"""
import argparse
import json
import os
import struct
import sys

import moderngl
import numpy as np
from PIL import Image, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets", "3dmodels", "aether_scan")
# In interocular units around the point between the eyes: x from her right to her left, y down from the forehead.
X0, X1, Y0, Y1 = -1.6, 1.6, 1.6, -2.0
SIZE = 1024

VS = """
#version 330
in vec3 aPos; in vec3 aNormal; in vec2 aUv;
uniform vec3 uO; uniform vec3 uR; uniform vec3 uU; uniform vec3 uF; uniform float uIod;
out vec2 vUv; out float vFacing;
void main() {
    vec3 d = aPos - uO;
    vec2 q = vec2(dot(d, uR), dot(d, uU)) / uIod;
    vec2 p = vec2((q.x - %f) / (%f - %f), (q.y - %f) / (%f - %f));
    vUv = aUv; vFacing = dot(normalize(aNormal), uF);
    gl_Position = vec4(p * 2.0 - 1.0, -dot(d, uF) / (uIod * 6.0), 1.0);
}
""" % (X0, X1, X0, Y1, Y0, Y1)
FS = """
#version 330
in vec2 vUv; in float vFacing;
uniform sampler2D uAlbedo;
out vec4 o;
void main() { o = vec4(texture(uAlbedo, vUv).rgb, clamp(vFacing, 0.0, 1.0)); }
"""


def render(look):
    meta = json.load(open(os.path.join(look, "look.json"), encoding="utf-8"))
    raw = open(os.path.join(look, "body.bin"), "rb").read()
    nf, ni = struct.unpack_from("<2I", raw, 0)
    v = np.frombuffer(raw, "<f4", nf, 8).reshape(-1, 18)
    idx = np.frombuffer(raw, "<u4", ni, 8 + nf * 4)
    f = meta["face"]
    ctx = moderngl.create_standalone_context(require=330)
    prog = ctx.program(vertex_shader=VS, fragment_shader=FS)
    for name, val in (("uO", f[0:3]), ("uR", f[3:6]), ("uU", f[6:9]), ("uF", f[9:12])):
        prog[name].value = tuple(val)
    prog["uIod"].value = f[12]
    data = np.ascontiguousarray(v[:, :8]).astype("f4")
    vao = ctx.vertex_array(prog, [(ctx.buffer(data.tobytes()), "3f 3f 2f", "aPos", "aNormal", "aUv")], ctx.buffer(idx.astype("u4").tobytes()), index_element_size=4)
    im = Image.open(os.path.join(ASSETS, "albedo.webp")).convert("RGBA")
    tex = ctx.texture(im.size, 4, im.tobytes()); tex.build_mipmaps()
    tex.filter = (moderngl.LINEAR_MIPMAP_LINEAR, moderngl.LINEAR)
    tex.use(0); prog["uAlbedo"].value = 0
    fbo = ctx.framebuffer([ctx.texture((SIZE, SIZE), 4, dtype="f1")], ctx.depth_renderbuffer((SIZE, SIZE)))
    fbo.use(); ctx.enable(moderngl.DEPTH_TEST); fbo.clear(0, 0, 0, 0, depth=1.0)
    vao.render()
    a = np.frombuffer(fbo.read(components=4), np.uint8).reshape(SIZE, SIZE, 4)[::-1].copy()
    return a


def refine(rgb, strength, seed):
    import torch
    from diffusers import AutoencoderKL, DPMSolverMultistepScheduler, StableDiffusionImg2ImgPipeline
    vae = AutoencoderKL.from_pretrained("stabilityai/sd-vae-ft-mse", torch_dtype=torch.float32)
    pipe = StableDiffusionImg2ImgPipeline.from_pretrained("SG161222/Realistic_Vision_V5.1_noVAE", vae=vae, torch_dtype=torch.float32,
                                                          safety_checker=None, requires_safety_checker=False)
    pipe.scheduler = DPMSolverMultistepScheduler.from_config(pipe.scheduler.config, use_karras_sigmas=True, algorithm_type="dpmsolver++")
    pipe = pipe.to("cuda"); pipe.enable_attention_slicing(); pipe.set_progress_bar_config(disable=True)
    prompt = ("RAW photo, extreme close-up of a young woman's face seen straight on, bare natural skin with visible pores, fine "
              "texture and faint freckles, no makeup, natural eyebrows, natural lip colour, soft even overcast light, sharp focus")
    negative = ("makeup, lipstick, eyeliner, eyeshadow, mascara, cartoon, illustration, 3d render, cgi, doll, plastic skin, airbrushed, "
                "smooth skin, shadows, harsh light, blurry, deformed")
    g = torch.Generator("cuda").manual_seed(seed)
    img = Image.fromarray(rgb).resize((768, 768), Image.LANCZOS)
    out = pipe(prompt, image=img, negative_prompt=negative, strength=strength, guidance_scale=5.0, num_inference_steps=40, generator=g).images[0]
    return np.asarray(out.resize((SIZE, SIZE), Image.LANCZOS)).astype(np.float64)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("look"); ap.add_argument("--strength", type=float, default=0.42); ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--render-only", action="store_true")
    a = ap.parse_args()
    base = render(a.look)
    Image.fromarray(base[..., :3]).save(os.path.join(a.look, "face_scan.png"))
    if a.render_only:
        return
    covered = base[..., 3] > 0
    rgb = base[..., :3].copy()
    # Fill the uncovered border with the nearest skin so the model sees a face, not a cut-out.
    if (~covered).any():
        fill = Image.fromarray(rgb)
        for r in (8, 16, 32, 64):
            fill = Image.fromarray(np.where(covered[..., None], rgb, np.asarray(fill.filter(ImageFilter.MaxFilter(9)))))
        rgb = np.asarray(fill)
    sd = refine(rgb, a.strength, a.seed)
    Image.fromarray(sd.clip(0, 255).astype(np.uint8)).save(os.path.join(a.look, "face_sd.png"))
    # The model's colour and detail, the scan's large-scale light (no shading baked in).
    def blur(x, r):
        return np.asarray(Image.fromarray(x.clip(0, 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(r))).astype(np.float64)
    lum = lambda x: x @ np.array([0.299, 0.587, 0.114])
    scan_low = lum(blur(rgb.astype(np.float64), 24)); sd_low = lum(blur(sd, 24))
    face = sd * (np.maximum(scan_low, 1) / np.maximum(sd_low, 1))[..., None]
    face = face.clip(0, 255).astype(np.uint8)
    # Where the projection holds: facing the camera, and inside the covered face.
    facing = base[..., 3].astype(np.float64) / 255.0
    weight = np.clip((facing - 0.35) / 0.3, 0, 1) * covered
    weight = np.asarray(Image.fromarray((weight * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(6)))
    Image.fromarray(face).save(os.path.join(ASSETS, "face.webp"), quality=92, method=6)
    Image.fromarray(weight).save(os.path.join(ASSETS, "face_weight.png"), optimize=True)
    prev = Image.new("RGB", (SIZE * 3, SIZE))
    prev.paste(Image.fromarray(base[..., :3]), (0, 0)); prev.paste(Image.fromarray(sd.clip(0, 255).astype(np.uint8)), (SIZE, 0)); prev.paste(Image.fromarray(face), (SIZE * 2, 0))
    prev.resize((SIZE * 3 // 2, SIZE // 2)).save(os.path.join(a.look, "face_preview.png"))
    print("wrote face.webp and face_weight.png")


if __name__ == "__main__":
    sys.exit(main())
