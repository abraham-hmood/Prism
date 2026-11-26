# DONE — video generator models (Intelligence & Messaging)

Every read and edit made for this task, in order.

## Reads
1. Grep `core/.../videocraft` for the local video path — `VideoCraftModels.kt:157/213/227`, `VideoCraftVideoModel.kt:367`.
2. Read `core/.../videocraft/VideoCraftVideoModel.kt` 340-420 — `VideoCraftVideoRouter.create()`: a local path always means `LocalVideoCraftVideoModel` (ModelCraft-trained only).
3. Grep `VideoCraftVideoModel.kt` for `class LocalVideoCraftVideoModel` (+context) — it only loads `PixelTrainer` artifacts.
4. Grep app/core for `generate_video|vid_gen|nativeVideo` — nothing in Kotlin: no video binding yet.
5. Hugging Face search (12 queries) for runnable video generators: GGUF exports of Wan 2.1/2.2, LTX-Video, HunyuanVideo, CogVideoX; one ONNX (zeroscope).
6. Found `app/src/main/cpp/stable-diffusion.cpp/include/stable-diffusion.h` — it has `sd_vid_gen_params_t` and `generate_video(...)`: the bundled stable-diffusion.cpp can run Wan / LTX video.

7. Read `app/src/main/cpp/sd_bridge.cpp` 90-380 — JNI context cache (`contextLocked`), `nativeGenerate` (image only), progress/cancel.
8. Read `stable-diffusion.h` structs `sd_ctx_params_t`, `sd_vid_gen_params_t`, `sd_video_generation_result_t`.
9. Listed sd.cpp `README.md` video lines and `docs/` — Wan2.1/2.2, LTX-2.3/2.5, HunyuanVideo 1.5, LingBot-Video, AnimateDiff.
10. Grepped `docs/wan.md`, `ltx2.md`, `hunyuan_video.md`, `animatediff.md`, `lingbot_video.md` for download links and CLI flags (component files each model needs).

11. Grepped Settings/desktop for `OPEN_MUSIC_MODEL` / `LocalModelActivity` — read `SettingsCatalog.kt` 770-810, `SettingsActions.kt` 300-345.
12. Read `LocalModelActivity.kt` 1-82, `desktop/.../LocalModelPage.kt` 1-130, `MusicModels.kt` (signatures, 21-60, 186-200), `ModelDownloads.kt` signatures, `SettingsActivity.kt` 2815-2845.
13. Listed files in 20 Hugging Face repos (`scratchpad/hfls.py`) to get exact GGUF/safetensors names and sizes; HEAD-checked the Wan VAEs, CLIP-H and the SD 1.5 base.
14. Read `stable-diffusion.h` 203-230, 268-273, 314-332, 449-500 (ctx paths incl. `motion_module_path`, sample params, `sd_vid_gen_params_t`).
15. Read `VideoCraftVideoModel.kt` 15-60 (request/interface), `PrismImage.kt` signatures, `core/.../diffusion/StableDiffusion.kt` 39-148 and 429-528, `sd_bridge.cpp` 96-165 and 259-383.
16. Read `PrismSettings.kt` 2452-2483 (video path accessors).

## Edits
1. `app/src/main/cpp/sd_bridge.cpp` — new JNI `nativeGenerateVideo`: multi-file context (diffusion / high_noise / vae / t5xxl / llm / clip_vision / model / motion), `generate_video`, returns `[n, w, h, ARGB frames…]`.
2. `core/.../diffusion/StableDiffusion.kt` — `nativeGenerateVideo` external + `renderVideo(...)` returning `List<PrismImage>`.
3. `core/.../video/VideoModels.kt` (new) — 14 video generators (Wan 2.1 T2V 1.3B, Wan 2.2 TI2V 5B, LingBot-Video 1.3B, AnimateDiff v3, AnimateDiff v2, HunyuanVideo 1.5 480p + distilled, Wan 2.1 T2V 14B, I2V 480P, I2V 720P, FLF2V, VACE, Wan 2.2 T2V A14B, I2V A14B), download/install/activate (`video:<id>` in the local video setting), and `DiffusionVideoCraftVideoModel`.
4. `core/.../videocraft/VideoCraftVideoModel.kt` — router sends `video:` keys to `DiffusionVideoCraftVideoModel`.
5. `app/.../models/LocalModelActivity.kt` — new kind `VIDEO` (download / progress / cancel / remove / "Use as VideoCraft's video model").
6. `app/.../SettingsActivity.kt` — "Video Models" header with one row per model, and "Video Models" claimed in the Intelligence & Messaging group list.
7. `core/.../SettingsCatalog.kt` — `Target.OPEN_VIDEO_MODEL`, `videoModels()` section, listed in Intelligence & Messaging.
8. `desktop/.../ui/SettingsActions.kt` — `OPEN_VIDEO_MODEL` opens the model page.
9. `desktop/.../ui/LocalModelPage.kt` — `LocalModelNav.VIDEO` and the video branch (via `scratchpad/lmp.py`).

## Verification
- `:core:compileKotlin :desktop:compileKotlin :app:compileDebugKotlin :app:buildCMakeDebug` — clean, no warnings.
- Phone's installed app confirmed DEBUGGABLE; `:app:installDebug` succeeded (exit 0).
- NOT done: no video model was downloaded or run (each is 5–21 GB, and this machine has ~6 GB free while the training job runs). The native video path is compiled, not exercised.
