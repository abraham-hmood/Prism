"""
Paints the Heroes minigame's bundled photo portraits.

Every hero and villain gets a photographic portrait: a real-looking adult person in the character's
costume. The prompts are the app's own (HeroPortraits.prompt), exported by the core test
`every character has a photographic portrait prompt` to core/build/heroes/portrait_prompts.json, so
a portrait painted here and one painted on the phone with the user's image model are asked for in
the same words.

    python tools/heroes/paint_portraits.py [--only ID ...] [--force] [--steps 30]

Writes app/src/main/assets/heroes/portraits/<id>.webp (512x640). Characters that already have one
are skipped unless --force, so an interrupted run picks up where it stopped. Each character's seed
comes from its id, so a repaint gives the same person.

Needs a CUDA PyTorch with diffusers. The model is Realistic Vision 5.1 (a photographic fine-tune of
Stable Diffusion 1.5, CreativeML OpenRAIL-M) with Stability's MSE VAE.
"""
import argparse
import hashlib
import json
import os
import sys
import time

import torch
from diffusers import AutoencoderKL, DPMSolverMultistepScheduler, StableDiffusionPipeline

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PROMPTS = os.path.join(ROOT, "core", "build", "heroes", "portrait_prompts.json")
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "heroes", "portraits")
MODEL = "SG161222/Realistic_Vision_V5.1_noVAE"
VAE = "stabilityai/sd-vae-ft-mse"


def seed_of(character_id):
    return int(hashlib.sha256(character_id.encode()).hexdigest()[:8], 16)


def load(dtype):
    vae = AutoencoderKL.from_pretrained(VAE, torch_dtype=dtype)
    pipe = StableDiffusionPipeline.from_pretrained(MODEL, vae=vae, torch_dtype=dtype, safety_checker=None, requires_safety_checker=False)
    pipe.scheduler = DPMSolverMultistepScheduler.from_config(pipe.scheduler.config, use_karras_sigmas=True, algorithm_type="dpmsolver++")
    pipe = pipe.to("cuda")
    pipe.enable_attention_slicing()
    pipe.set_progress_bar_config(disable=True)
    return pipe


def embed(pipe, text, chunks=None):
    """CLIP reads 77 tokens; the portrait prompts run longer and their photographic half would be cut off.
    Encode them in 75-token chunks (each wrapped in its own start/end tokens) and join the chunks, the usual
    long-prompt method. `chunks` pads a negative prompt to the positive prompt's length."""
    tok = pipe.tokenizer
    ids = tok(text, truncation=False, add_special_tokens=False).input_ids
    n = max(1, -(-len(ids) // 75), chunks or 0)
    parts = []
    for k in range(n):
        piece = ids[k * 75:(k + 1) * 75]
        row = [tok.bos_token_id] + piece + [tok.eos_token_id] + [tok.pad_token_id] * (75 - len(piece))
        with torch.no_grad():
            parts.append(pipe.text_encoder(torch.tensor([row], device=pipe.device))[0])
    return torch.cat(parts, dim=1), n


def blank(image):
    """GTX 16-series cards can overflow in half precision and return a black frame."""
    lo, hi = image.convert("L").getextrema()
    return hi - lo < 8


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", nargs="*")
    ap.add_argument("--force", action="store_true")
    ap.add_argument("--steps", type=int, default=30)
    ap.add_argument("--cfg", type=float, default=5.5)
    args = ap.parse_args()
    with open(PROMPTS, encoding="utf-8") as f:
        characters = json.load(f)
    if args.only:
        characters = [c for c in characters if c["id"] in set(args.only)]
    os.makedirs(OUT, exist_ok=True)
    todo = [c for c in characters if args.force or not os.path.exists(os.path.join(OUT, c["id"] + ".webp"))]
    print(f"{len(todo)} of {len(characters)} portraits to paint", flush=True)
    if not todo:
        return
    # GTX 16-series cards overflow in half precision (black frames): start them in full precision.
    dtype = torch.float32 if "GTX 16" in torch.cuda.get_device_name(0) else torch.float16
    pipe = load(dtype)
    started = time.time()
    for n, c in enumerate(todo, 1):
        for attempt in range(2):
            generator = torch.Generator("cuda").manual_seed(seed_of(c["id"]))
            pos, n = embed(pipe, c["prompt"])
            neg, m = embed(pipe, c["negative"], n)
            if m > n:
                pos, _ = embed(pipe, c["prompt"], m)
            image = pipe(prompt_embeds=pos, negative_prompt_embeds=neg, width=512, height=640, num_inference_steps=args.steps,
                         guidance_scale=args.cfg, generator=generator).images[0]
            if not blank(image):
                break
            if dtype == torch.float16:
                print("half precision gave a black frame; switching to full precision", flush=True)
                dtype = torch.float32
                del pipe
                torch.cuda.empty_cache()
                pipe = load(dtype)
        target = os.path.join(OUT, c["id"] + ".webp")
        image.save(target + ".tmp.webp", "WEBP", quality=86, method=6)
        os.replace(target + ".tmp.webp", target)
        per = (time.time() - started) / n
        print(f"[{n}/{len(todo)}] {c['id']}  {per:.1f}s each, ~{per * (len(todo) - n) / 60:.0f} min left", flush=True)


if __name__ == "__main__":
    sys.exit(main())
