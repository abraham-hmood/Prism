package com.prism.launcher.video

import com.prism.core.PrismImage
import com.prism.launcher.PrismSettings
import com.prism.launcher.diffusion.StableDiffusion
import com.prism.launcher.models.DownloadVariants
import com.prism.launcher.models.ModelDownloads
import com.prism.launcher.models.ModelDownloads.hf
import com.prism.launcher.speech.KokoroInstall
import com.prism.launcher.videocraft.VideoCraftVideoModel
import com.prism.launcher.videocraft.VideoCraftVideoRequest
import java.io.File

/**
 * The text-to-video (and image-to-video) generators VideoCraft can draw whole clips with, all run
 * on-device by the bundled stable-diffusion.cpp (`generate_video`): Wan 2.1 / 2.2, HunyuanVideo 1.5,
 * LingBot-Video and AnimateDiff. Each is several files -- the diffusion transformer, its VAE and a text
 * encoder -- downloaded into a folder of its own under fixed names, so the loader never has to guess.
 *
 * The active one is stored in VideoCraft's local video setting as "video:<id>".
 */
object VideoModels {

    const val PREFIX = "video:"
    private const val MB = 1_048_576L
    private const val GB = 1_073_741_824L

    enum class Mode(val label: String) { TEXT("Text to video"), IMAGE("Image to video"), BOTH("Text or image to video") }

    data class Model(
        val id: String,
        val name: String,
        val tagline: String,
        val about: String,
        val mode: Mode,
        val approxBytes: Long,
        val sources: List<ModelDownloads.Source>,
        /** role -> stored file name: diffusion, high_noise, vae, t5xxl, llm, clip_vision, model, motion. */
        val roles: Map<String, String>,
        val width: Int,
        val height: Int,
        val frames: Int,
        val fps: Int,
        val steps: Int,
        val cfg: Float,
        val flowShift: Float,
        val license: String,
        val home: String,
        /** RAM it wants, roughly, while drawing. */
        val memoryBytes: Long,
        val highNoiseSteps: Int = 0,
        /** Tokens the Wan family is trained to steer away from. */
        val negative: String = WAN_NEGATIVE,
        /**
         * GGUF quantisations this model's transformer repository publishes.
         *
         * Empty for a safetensors-only model (LingBot, AnimateDiff), which has no prebuilt
         * alternative; its page falls back to [DownloadVariants.onDeviceLevels]. A model's install
         * directory stores the chosen file under the same fixed role name, so the loader never
         * needs to know which quant was picked.
         */
        val quants: List<String> = quantsFor(sources),
    ) {
        val key: String get() = PREFIX + id
    }

    private const val WAN_NEGATIVE = "vivid colors, overexposed, static, blurry details, subtitles, worst quality, low quality, " +
        "JPEG artifacts, ugly, deformed, extra fingers, poorly drawn hands, poorly drawn face, still frame, cluttered background"

    /**
     * Quantisations offered for every GGUF transformer Prism downloads.
     *
     * The list is deliberately the same for every model and keeps the level names sd.cpp and
     * llama.cpp already use, so a user who knows Q4_K_M from the Models page finds it here. The
     * model's own default is always in the list; a repository that does not publish a particular
     * level fails the download with the ordinary "nothing to download" message rather than
     * silently installing the wrong file.
     */
    private val STANDARD_QUANTS = listOf(
        "Q3_K_S", "Q3_K_M", "Q4_0", "Q4_K_S", "Q4_K_M", "Q5_K_S", "Q5_K_M", "Q6_K", "Q8_0",
    )

    private val QUANT_TOKEN = Regex(
        "(?i)(?:IQ\\d(?:_[A-Z0-9]+)+|Q\\d(?:_[A-Z0-9]+)+|BF16|F16|FP16)",
    )

    // Shared components, each stored under the name its role expects.
    private val WAN21_VAE = hf("Comfy-Org/Wan_2.1_ComfyUI_repackaged", "split_files/vae/wan_2.1_vae.safetensors=>vae.safetensors")
    private val WAN22_VAE = hf("Comfy-Org/Wan_2.2_ComfyUI_Repackaged", "split_files/vae/wan2.2_vae.safetensors=>vae.safetensors")
    private val UMT5 = hf("city96/umt5-xxl-encoder-gguf", "umt5-xxl-encoder-Q4_K_M.gguf=>t5xxl.gguf")
    private val CLIP_H = hf("Comfy-Org/Wan_2.1_ComfyUI_repackaged", "split_files/clip_vision/clip_vision_h.safetensors=>clip_vision.safetensors")
    private val WAN = mapOf("diffusion" to "diffusion.gguf", "vae" to "vae.safetensors", "t5xxl" to "t5xxl.gguf")
    private val WAN_I2V = WAN + ("clip_vision" to "clip_vision.safetensors")
    private val WAN_MOE = WAN + ("high_noise" to "high_noise.gguf")
    private const val APACHE = "Apache 2.0"

    private fun wan14(id: String, name: String, tagline: String, about: String, mode: Mode, repo: String, file: String, size: Long,
                      w: Int, h: Int, i2v: Boolean) = Model(
        id, name, tagline, about, mode, size + 3_750 * MB + 250 * MB + (if (i2v) 1_260 * MB else 0),
        listOf(hf(repo, "$file=>diffusion.gguf"), WAN21_VAE, UMT5) + (if (i2v) listOf(CLIP_H) else emptyList()),
        if (i2v) WAN_I2V else WAN, w, h, 33, 16, 20, 6f, 3f, APACHE, "https://huggingface.co/$repo", size + 5 * GB,
    )

    val ALL: List<Model> = listOf(
        Model(
            "wan21-t2v-1.3b", "Wan 2.1 T2V 1.3B",
            "Alibaba's small text-to-video model · 4-bit · 832×480 · fits a phone",
            "Wan 2.1's 1.3-billion-parameter text-to-video transformer in 4-bit GGUF, with the Wan VAE and a 4-bit UMT5-XXL " +
                "text encoder. The one to start with on a phone: about 5 GB on disk and roughly 6 GB of memory while drawing.",
            Mode.TEXT, 980 * MB + 3_750 * MB + 250 * MB,
            listOf(hf("samuelchristlie/Wan2.1-T2V-1.3B-GGUF", "Wan2.1-T2V-1.3B-Q4_K_M.gguf=>diffusion.gguf"), WAN21_VAE, UMT5),
            WAN, 832, 480, 33, 16, 20, 6f, 3f, APACHE, "https://huggingface.co/Wan-AI/Wan2.1-T2V-1.3B", 6 * GB,
        ),
        Model(
            "wan21-t2v-1.3b-compact", "Wan 2.1 T2V 1.3B Compact (Q3_K_M)",
            "Alibaba's 1.3B text-to-video at Q3_K_M · ~3.9 GB · fits an 8 GB phone",
            "A smaller download of the same Wan 2.1 1.3B model: a Q3_K_M transformer and a Q3_K_M UMT5-XXL " +
                "text encoder with the Wan VAE. About 3.9 GB on disk and roughly 5 GB while drawing, so it fits " +
                "an 8 GB Snapdragon phone where the 4-bit build is tight. Lower fidelity than Q4_K_M.",
            Mode.TEXT, 3_950 * MB,
            listOf(
                hf("samuelchristlie/Wan2.1-T2V-1.3B-GGUF", "Wan2.1-T2V-1.3B-Q3_K_M.gguf=>diffusion.gguf"),
                WAN21_VAE,
                hf("city96/umt5-xxl-encoder-gguf", "umt5-xxl-encoder-Q3_K_M.gguf=>t5xxl.gguf"),
            ),
            WAN, 832, 480, 33, 16, 20, 6f, 3f, APACHE,
            "https://huggingface.co/Wan-AI/Wan2.1-T2V-1.3B", 5 * GB,
            quants = emptyList(),
        ),
        Model(
            "wan22-ti2v-5b", "Wan 2.2 TI2V 5B",
            "Wan 2.2's 5B text-or-image-to-video model · 4-bit · 1280×704 · 24 fps",
            "Wan 2.2's dense 5-billion-parameter model with its high-compression Wan 2.2 VAE: it takes a prompt alone or a " +
                "starting picture (VideoCraft hands it the previous shot's last frame). About 7.5 GB on disk; for phones with 12 GB or more.",
            Mode.BOTH, 3_430 * MB + 3_750 * MB + 1_400 * MB,
            listOf(hf("QuantStack/Wan2.2-TI2V-5B-GGUF", "Wan2.2-TI2V-5B-Q4_K_M.gguf=>diffusion.gguf"), WAN22_VAE, UMT5),
            WAN, 832, 480, 33, 24, 20, 5f, 5f, APACHE, "https://huggingface.co/Wan-AI/Wan2.2-TI2V-5B", 10 * GB,
        ),
        Model(
            "lingbot-video-1.3b", "LingBot-Video 1.3B",
            "Ant Group's dense 1.3B video model · Wan VAE · Qwen3-VL text encoder",
            "LingBot-Video's dense 1.3-billion-parameter transformer, reading its prompt through a 4-bit Qwen3-VL 4B and decoding " +
                "with the Wan 2.1 VAE. About 5.8 GB on disk; small enough for a phone.",
            Mode.TEXT, 2_790 * MB + 2_500 * MB + 250 * MB,
            listOf(hf("robbyant/lingbot-video-dense-1.3b", "transformer/diffusion_pytorch_model.safetensors=>diffusion.safetensors"),
                WAN21_VAE, hf("Qwen/Qwen3-VL-4B-Instruct-GGUF", "Qwen3VL-4B-Instruct-Q4_K_M.gguf=>llm.gguf")),
            mapOf("diffusion" to "diffusion.safetensors", "vae" to "vae.safetensors", "llm" to "llm.gguf"),
            832, 480, 33, 16, 20, 3f, 0f, APACHE, "https://huggingface.co/robbyant/lingbot-video-dense-1.3b", 7 * GB,
            negative = "low quality, worst quality, blurry, pixelated, flickering, jittery, warping, text, watermark",
        ),
        Model(
            "animatediff-v3", "AnimateDiff v3 (SD 1.5)",
            "Motion module v3 on Stable Diffusion 1.5 · 512×512 · 16 frames",
            "AnimateDiff's third motion module injected into Stable Diffusion 1.5: temporal attention turns the image model into " +
                "a short-clip generator. About 5 GB; the lightest real video generator here and quick on a phone's GPU.",
            Mode.TEXT, 4_070 * MB + 840 * MB,
            listOf(hf("stable-diffusion-v1-5/stable-diffusion-v1-5", "v1-5-pruned-emaonly.safetensors=>model.safetensors"),
                hf("conrevo/AnimateDiff-A1111", "motion_module/mm_sd15_v3.safetensors=>motion.safetensors")),
            mapOf("model" to "model.safetensors", "motion" to "motion.safetensors"),
            512, 512, 16, 8, 20, 8f, 0f, "Apache 2.0 (motion) · CreativeML OpenRAIL-M (SD 1.5)", "https://huggingface.co/guoyww/animatediff", 4 * GB,
            negative = "worst quality, low quality, blurry, deformed",
        ),
        Model(
            "animatediff-v2", "AnimateDiff v2 (SD 1.5)",
            "Motion module v2 on Stable Diffusion 1.5 · larger motion range",
            "AnimateDiff's second motion module, trained at higher resolution with a bigger batch: livelier motion than v3, a " +
                "little less sharp. Same Stable Diffusion 1.5 base; about 5 GB.",
            Mode.TEXT, 4_070 * MB + 910 * MB,
            listOf(hf("stable-diffusion-v1-5/stable-diffusion-v1-5", "v1-5-pruned-emaonly.safetensors=>model.safetensors"),
                hf("conrevo/AnimateDiff-A1111", "motion_module/mm_sd15_v2.safetensors=>motion.safetensors")),
            mapOf("model" to "model.safetensors", "motion" to "motion.safetensors"),
            512, 512, 16, 8, 20, 8f, 0f, "Apache 2.0 (motion) · CreativeML OpenRAIL-M (SD 1.5)", "https://huggingface.co/guoyww/animatediff", 4 * GB,
            negative = "worst quality, low quality, blurry, deformed",
        ),
        Model(
            "animatediff-v1-q4", "AnimateDiff v1 (Q4 SD 1.5)",
            "The first AnimateDiff motion module on a Q4_0 SD 1.5 base · 512×512 · 16 frames · fits 8 GB",
            "The lightest real text-to-video path here: the original AnimateDiff v1 motion module and a " +
                "Q4_0 Stable Diffusion 1.5 base. About 4 GB on disk and 4 GB while drawing; 20 steps at 8 fps. " +
                "Designed for an 8 GB Snapdragon phone, where the full-precision AnimateDiff entries are tight.",
            Mode.TEXT, 4_000 * MB,
            listOf(
                hf("second-state/stable-diffusion-v1-5-GGUF", "stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf=>model.gguf"),
                hf("conrevo/AnimateDiff-A1111", "motion_module/mm_sd15_v1.safetensors=>motion.safetensors"),
            ),
            mapOf("model" to "model.gguf", "motion" to "motion.safetensors"),
            512, 512, 16, 8, 20, 8f, 0f, "CreativeML OpenRAIL-M · AnimateDiff Apache 2.0",
            "https://huggingface.co/guoyww/animatediff", 4 * GB,
            negative = "worst quality, low quality, blurry, deformed",
        ),
        Model(
            "animatediff-animelcm-q4", "AnimateDiff AnimateLCM (Q4 SD 1.5)",
            "AnimateLCM's 8-step motion module on a Q4_0 SD 1.5 base · fits 8 GB",
            "AnimateLCM's motion module on the same Q4_0 Stable Diffusion 1.5 base: eight sampling steps at a " +
                "low CFG, so a short clip costs a fraction of the 20-step AnimateDiff run. About 4 GB on disk " +
                "and 4 GB while drawing; sized for an 8 GB Snapdragon phone.",
            Mode.TEXT, 4_000 * MB,
            listOf(
                hf("second-state/stable-diffusion-v1-5-GGUF", "stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf=>model.gguf"),
                hf("conrevo/AnimateDiff-A1111", "motion_module/mm_sd15_AnimateLCM.safetensors=>motion.safetensors"),
            ),
            mapOf("model" to "model.gguf", "motion" to "motion.safetensors"),
            512, 512, 16, 8, 8, 1.5f, 0f, "CreativeML OpenRAIL-M · AnimateDiff Apache 2.0",
            "https://huggingface.co/conrevo/AnimateDiff-A1111", 4 * GB,
            negative = "worst quality, low quality, blurry, deformed",
        ),
        Model(
            "animatediff-lightning-4step-q4", "AnimateDiff Lightning 4-step (Q4 SD 1.5)",
            "ByteDance's 4-step AnimateDiff-Lightning on a Q4_0 SD 1.5 base · fits 8 GB",
            "AnimateDiff-Lightning distilled down to four sampling steps, on the Q4_0 Stable Diffusion 1.5 " +
                "base. About 4 GB on disk and 4 GB while drawing. The fastest real clip option here on an " +
                "8 GB Snapdragon phone.",
            Mode.TEXT, 4_000 * MB,
            listOf(
                hf("second-state/stable-diffusion-v1-5-GGUF", "stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf=>model.gguf"),
                hf("ByteDance/AnimateDiff-Lightning", "animatediff_lightning_4step_comfyui.safetensors=>motion.safetensors"),
            ),
            mapOf("model" to "model.gguf", "motion" to "motion.safetensors"),
            512, 512, 16, 8, 4, 1f, 0f, "CreativeML OpenRAIL-M · AnimateDiff-Lightning",
            "https://huggingface.co/ByteDance/AnimateDiff-Lightning", 4 * GB,
            negative = "worst quality, low quality, blurry, deformed",
        ),
        Model(
            "animatediff-lightning-8step-q4", "AnimateDiff Lightning 8-step (Q4 SD 1.5)",
            "ByteDance's 8-step AnimateDiff-Lightning on a Q4_0 SD 1.5 base · fits 8 GB",
            "The eight-step AnimateDiff-Lightning distillation on the Q4_0 Stable Diffusion 1.5 base: more " +
                "detail than the four-step take for twice the sampling. About 4 GB on disk and 4 GB while " +
                "drawing; sized for an 8 GB Snapdragon phone.",
            Mode.TEXT, 4_000 * MB,
            listOf(
                hf("second-state/stable-diffusion-v1-5-GGUF", "stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf=>model.gguf"),
                hf("ByteDance/AnimateDiff-Lightning", "animatediff_lightning_8step_comfyui.safetensors=>motion.safetensors"),
            ),
            mapOf("model" to "model.gguf", "motion" to "motion.safetensors"),
            512, 512, 16, 8, 8, 1f, 0f, "CreativeML OpenRAIL-M · AnimateDiff-Lightning",
            "https://huggingface.co/ByteDance/AnimateDiff-Lightning", 4 * GB,
            negative = "worst quality, low quality, blurry, deformed",
        ),
        Model(
            "hunyuan15-480p-t2v", "HunyuanVideo 1.5 T2V 480p",
            "Tencent's 8.3B video model · 4-bit · 480p · for 16 GB devices",
            "HunyuanVideo 1.5's 480p text-to-video transformer in 4-bit, with its own VAE, a 4-bit Qwen2.5-VL 7B prompt reader and " +
                "the ByT5 glyph encoder for text in the scene. About 13 GB on disk; for flagship phones and computers.",
            Mode.TEXT, 5_090 * MB + 2_520 * MB + 4_680 * MB + 440 * MB,
            listOf(hf("jayn7/HunyuanVideo-1.5_T2V_480p-GGUF", "480p/hunyuanvideo1.5_480p_t2v-Q4_K_M.gguf=>diffusion.gguf"),
                hf("Comfy-Org/HunyuanVideo_1.5_repackaged", "split_files/vae/hunyuanvideo15_vae_fp16.safetensors=>vae.safetensors",
                    "split_files/text_encoders/byt5_small_glyphxl_fp16.safetensors=>t5xxl.safetensors"),
                hf("mradermacher/Qwen2.5-VL-7B-Instruct-GGUF", "Qwen2.5-VL-7B-Instruct.Q4_K_M.gguf=>llm.gguf")),
            mapOf("diffusion" to "diffusion.gguf", "vae" to "vae.safetensors", "llm" to "llm.gguf", "t5xxl" to "t5xxl.safetensors"),
            848, 480, 33, 24, 30, 6f, 0f, "Tencent Hunyuan Community License", "https://huggingface.co/tencent/HunyuanVideo-1.5", 16 * GB,
            negative = "",
        ),
        Model(
            "hunyuan15-480p-t2v-distilled", "HunyuanVideo 1.5 T2V 480p (distilled)",
            "HunyuanVideo 1.5 with guidance distilled in · half the work per step",
            "The CFG-distilled 480p HunyuanVideo 1.5: guidance is baked into the weights, so each step runs the transformer once " +
                "instead of twice -- about twice as fast as the base model for the same files and memory.",
            Mode.TEXT, 5_090 * MB + 2_520 * MB + 4_680 * MB + 440 * MB,
            listOf(hf("jayn7/HunyuanVideo-1.5_T2V_480p-GGUF", "480p_distilled/hunyuanvideo1.5_480p_t2v_cfg_distilled-Q4_K_M.gguf=>diffusion.gguf"),
                hf("Comfy-Org/HunyuanVideo_1.5_repackaged", "split_files/vae/hunyuanvideo15_vae_fp16.safetensors=>vae.safetensors",
                    "split_files/text_encoders/byt5_small_glyphxl_fp16.safetensors=>t5xxl.safetensors"),
                hf("mradermacher/Qwen2.5-VL-7B-Instruct-GGUF", "Qwen2.5-VL-7B-Instruct.Q4_K_M.gguf=>llm.gguf")),
            mapOf("diffusion" to "diffusion.gguf", "vae" to "vae.safetensors", "llm" to "llm.gguf", "t5xxl" to "t5xxl.safetensors"),
            848, 480, 33, 24, 30, 1f, 0f, "Tencent Hunyuan Community License", "https://huggingface.co/tencent/HunyuanVideo-1.5", 16 * GB,
            negative = "",
        ),
        wan14("wan21-t2v-14b", "Wan 2.1 T2V 14B",
            "Wan 2.1's full 14B text-to-video model · 4-bit · 832×480 · for 16 GB+",
            "The 14-billion-parameter Wan 2.1 text-to-video transformer in 4-bit GGUF: much better motion and detail than 1.3B, at " +
                "about 14 GB on disk. Memory-mapped, so it runs on devices with 16 GB of RAM or more, slowly.",
            Mode.TEXT, "city96/Wan2.1-T2V-14B-gguf", "wan2.1-t2v-14b-Q4_K_S.gguf", 9_220 * MB, 832, 480, false),
        wan14("wan21-i2v-14b-480p", "Wan 2.1 I2V 14B 480P",
            "Animates a picture · 14B · 4-bit · 480p · for 16 GB+",
            "Wan 2.1's image-to-video model at 480p: VideoCraft hands it the previous shot's last frame and the prompt says what " +
                "happens next. With the CLIP-H vision encoder; about 15 GB on disk.",
            Mode.IMAGE, "city96/Wan2.1-I2V-14B-480P-gguf", "wan2.1-i2v-14b-480p-Q4_K_S.gguf", 10_440 * MB, 832, 480, true),
        wan14("wan21-i2v-14b-720p", "Wan 2.1 I2V 14B 720P",
            "Animates a picture at 720p · 14B · 4-bit · for computers",
            "The 720p image-to-video Wan 2.1: the same model trained further at 1280×720. About 15 GB on disk; drawing 720p takes a " +
                "computer-class amount of memory, so VideoCraft asks it for 832×480 unless the project is larger.",
            Mode.IMAGE, "city96/Wan2.1-I2V-14B-720P-gguf", "wan2.1-i2v-14b-720p-Q4_K_S.gguf", 10_440 * MB, 832, 480, true),
        wan14("wan21-flf2v-14b-720p", "Wan 2.1 FLF2V 14B 720P",
            "First-and-last-frame to video · 14B · 4-bit",
            "Wan 2.1's first-last-frame model: given a starting picture it draws the motion away from it (and, with an end picture, " +
                "toward it). VideoCraft gives it the previous shot's last frame. About 15 GB on disk.",
            Mode.IMAGE, "city96/Wan2.1-FLF2V-14B-720P-gguf", "wan2.1-flf2v-14b-720p-Q4_K_S.gguf", 10_440 * MB, 832, 480, true),
        wan14("wan21-vace-14b", "Wan 2.1 VACE 14B",
            "All-in-one create-and-edit video model · 14B · 4-bit",
            "Wan 2.1 VACE: one model for text-to-video, reference-to-video and video editing. VideoCraft uses it for text-to-video " +
                "and continues from the previous shot when there is one. About 15 GB on disk.",
            Mode.BOTH, "QuantStack/Wan2.1_14B_VACE-GGUF", "Wan2.1_14B_VACE-Q4_K_S.gguf", 10_550 * MB, 832, 480, false),
        Model(
            "wan22-t2v-a14b", "Wan 2.2 T2V A14B (MoE)",
            "Wan 2.2's mixture-of-experts text-to-video · two 14B experts · 4-bit",
            "Wan 2.2's flagship text-to-video: a high-noise expert lays out the scene and a low-noise expert finishes the detail. " +
                "Both experts in 4-bit GGUF are about 21 GB on disk; memory-mapped, one expert is resident at a time. For computers.",
            Mode.TEXT, 2 * 8_750 * MB + 3_750 * MB + 250 * MB,
            listOf(hf("QuantStack/Wan2.2-T2V-A14B-GGUF", "LowNoise/Wan2.2-T2V-A14B-LowNoise-Q4_K_S.gguf=>diffusion.gguf",
                "HighNoise/Wan2.2-T2V-A14B-HighNoise-Q4_K_S.gguf=>high_noise.gguf"), WAN21_VAE, UMT5),
            WAN_MOE, 832, 480, 33, 16, 10, 3.5f, 3f, APACHE, "https://huggingface.co/Wan-AI/Wan2.2-T2V-A14B", 16 * GB, highNoiseSteps = 8,
        ),
        Model(
            "wan22-i2v-a14b", "Wan 2.2 I2V A14B (MoE)",
            "Wan 2.2's mixture-of-experts image-to-video · two 14B experts · 4-bit",
            "Wan 2.2's image-to-video pair of experts: animates the previous shot's last frame from the prompt. About 21 GB on " +
                "disk in 4-bit; for computers.",
            Mode.IMAGE, 2 * 8_750 * MB + 3_750 * MB + 250 * MB,
            listOf(hf("QuantStack/Wan2.2-I2V-A14B-GGUF", "LowNoise/Wan2.2-I2V-A14B-LowNoise-Q4_K_S.gguf=>diffusion.gguf",
                "HighNoise/Wan2.2-I2V-A14B-HighNoise-Q4_K_S.gguf=>high_noise.gguf"), WAN21_VAE, UMT5),
            WAN_MOE, 832, 480, 33, 16, 10, 3.5f, 3f, APACHE, "https://huggingface.co/Wan-AI/Wan2.2-I2V-A14B", 16 * GB, highNoiseSteps = 8,
        ),
    )

    fun find(id: String): Model? = ALL.firstOrNull { it.id == id || it.key == id }

    fun root(): File = File(KokoroInstall.homeDir().parentFile, "video")
    fun dir(model: Model): File = File(root(), model.id)
    fun isInstalled(model: Model): Boolean = ModelDownloads.isInstalled(dir(model))

    /**
     * The builds the model's own download plan really carries.
     *
     * The plan is the only honest answer: [Model.quants] is a catalogue of levels the upstream
     * family often publishes, and rewriting a URL to one of them can name a file the repository
     * does not have. A level absent here is applied on-device instead, from the build that exists.
     */
    private fun publishedLevels(model: Model): List<String> =
        (model.quants + DownloadVariants.levels(model.sources)).distinct()

    /**
     * Every picker row: No quantization, the levels this model's transformer repository publishes,
     * and the on-device levels only when the transformer is a GGUF the native quantiser can read.
     * A safetensors-only video model gets no on-device choices: stable-diffusion.cpp cannot load
     * Prism's packed safetensors layout any more than its image path can.
     */
    fun quantLevels(model: Model): List<String> =
        DownloadVariants.choices(
            publishedLevels(model),
            includeOnDevice = quantsFor(model.sources).isNotEmpty(),
        )

    /** The model's sources with the transformer's file name switched when a published build is chosen. */
    fun sources(model: Model): List<ModelDownloads.Source> {
        val quant = selectedQuant(model)
        if (quant !in publishedLevels(model)) return model.sources
        return model.sources.map { source ->
            ModelDownloads.Source(source.repo, source.paths.map { replaceQuant(it, quant) })
        }
    }

    fun download(model: Model) {
        val selected = selectedQuant(model)
        val published = publishedLevels(model)
        val onDevice = selected.takeIf {
            it != DownloadVariants.NONE &&
                it !in published &&
                quantsFor(model.sources).isNotEmpty()
        }
        ModelDownloads.start(
            model.key, model.approxBytes, sources(model), dir(model),
            quantizeLevel = onDevice,
        )
    }

    fun progress(model: Model) = ModelDownloads.progress(model.key)

    /** The quantisation the model's own source file uses, or null for a safetensors-only model. */
    fun defaultQuant(model: Model): String? = diffusionSpecs(model.sources).firstNotNullOfOrNull { spec ->
        QUANT_TOKEN.find(spec.substringBefore("=>").substringAfterLast('/'))?.value
    }

    fun selectedQuant(model: Model): String {
        val published = publishedLevels(model)
        val onDeviceSupported = quantsFor(model.sources).isNotEmpty()
        val stored = PrismSettings.getVideoModelQuant(model.key)
        if (stored == DownloadVariants.NONE) return stored
        if (stored.isNotBlank() &&
            (stored in published || (onDeviceSupported && stored in DownloadVariants.LEVELS))
        ) {
            return stored
        }
        return defaultQuant(model)?.takeIf { it in published }
            ?: published.firstOrNull()
            ?: DownloadVariants.NONE
    }

    fun setQuant(model: Model, quant: String) {
        if (quant.isNotBlank()) PrismSettings.setVideoModelQuant(model.key, quant)
    }

    private fun diffusionSpecs(sources: List<ModelDownloads.Source>): List<String> =
        sources.flatMap { it.paths }.filter {
            val stored = storedName(it)
            stored == "diffusion.gguf" || stored == "high_noise.gguf"
        }

    /** The name the download is stored under (`path=>stored`), or the file name when unrenamed. */
    private fun storedName(spec: String): String {
        val arrow = spec.indexOf("=>")
        val path = if (arrow >= 0) spec.substring(0, arrow) else spec
        return spec.substringAfter("=>", path).substringAfterLast('/')
    }

    private fun replaceQuant(spec: String, quant: String): String {
        val stored = storedName(spec)
        if (stored != "diffusion.gguf" && stored != "high_noise.gguf") return spec
        val arrow = spec.indexOf("=>")
        val path = if (arrow >= 0) spec.substring(0, arrow) else spec
        val name = path.substringAfterLast('/')
        val renamed = QUANT_TOKEN.replace(name, quant)
        val directory = path.substringBeforeLast('/', "")
        val newPath = if (directory.isEmpty()) renamed else "$directory/$renamed"
        return if (arrow >= 0) "$newPath=>" + spec.substring(arrow + 2) else newPath
    }

    /** True when [sources] actually downloads a GGUF transformer that can be requantised. */
    private fun quantsFor(sources: List<ModelDownloads.Source>): List<String> =
        if (diffusionSpecs(sources).any { it.substringBefore("=>").endsWith(".gguf", ignoreCase = true) }) {
            STANDARD_QUANTS
        } else {
            emptyList()
        }

    fun uninstall(model: Model) {
        dir(model).deleteRecursively()
        if (isActive(model)) PrismSettings.setLocalVideoModelPath("")
        ModelDownloads.clear(model.key)
    }

    /** True when this model is selected, whichever variant of it is in use. */
    fun isActive(model: Model): Boolean = PrismSettings.getLocalVideoModelPath() == model.key

    /** True when a manifest selects at least one quantised component for this model. */
    fun hasQuantizedVariant(model: Model): Boolean =
        VideoQuantManifest.read(dir(model))?.byRole?.isNotEmpty() == true

    /**
     * Whether the original or the manifest-selected quantised components are the active row.
     *
     * A model with no manifest has only the original, so asking about a quantised variant cannot
     * be true and asking about the original is the same as asking whether the model is selected.
     */
    fun isVariantActive(model: Model, quantized: Boolean): Boolean {
        if (!isActive(model)) return false
        if (!hasQuantizedVariant(model)) return !quantized
        return PrismSettings.getVideoModelQuantized(model.key) == quantized
    }

    fun activate(model: Model): Boolean = activate(model, hasQuantizedVariant(model))

    fun activate(model: Model, quantized: Boolean): Boolean {
        if (!isInstalled(model)) return false
        PrismSettings.setLocalVideoModelPath(model.key)
        PrismSettings.setVideoModelQuantized(model.key, quantized && hasQuantizedVariant(model))
        return true
    }

    /**
     * The "role=path" list the native loader takes.
     *
     * A role whose component has been quantised resolves to the quantised copy recorded in the
     * model's manifest; everything else keeps the file its download installed. This is what makes
     * quantisation useful to the video path instead of producing rows that were merely models.
     */
    fun components(model: Model): List<String> {
        val directory = dir(model)
        // THE ORIGINAL ROW MUST NOT SILENTLY USE THE QUANTISED FILES. The two rows are separate
        // choices on the Models page, so the manifest is consulted only while the quantised row is
        // the active one.
        val manifest = VideoQuantManifest.read(directory)
            .takeIf { PrismSettings.getVideoModelQuantized(model.key) }
        return model.roles.map { (role, name) ->
            val chosen = manifest?.byRole?.get(role)?.file
                ?.takeIf {
                    // A quantisation sidecar means the file was still being written when the
                    // render started. Using it makes the loader fail; fall back to the complete
                    // original instead.
                    File(directory, it).isFile &&
                        !File(directory, "$it.progress").exists() &&
                        !File(directory, "$it.part").exists()
                }
                ?: name
            "$role=" + File(directory, chosen).absolutePath
        }
    }

    /**
     * The catalog name for one of the two rows: the original name, or the original plus the
     * manifest's precision suffix (MQL when the parts disagree, Q2_K when they agree).
     */
    fun displayName(model: Model, quantized: Boolean = true): String =
        model.name + if (quantized) VideoQuantManifest.suffix(dir(model)) else ""
}

/** VideoCraft's video source when the active local video model is one of [VideoModels]. */
class DiffusionVideoCraftVideoModel(private val model: VideoModels.Model) : VideoCraftVideoModel {

    override fun label(): String =
        VideoModels.displayName(model, PrismSettings.getVideoModelQuantized(model.key))

    override fun available(): Boolean = VideoModels.isInstalled(model) && StableDiffusion.isAvailable()

    /** Wan draws a fixed 33-frame take (AnimateDiff its own count); the engine checks this first. */
    override fun maxFrames(): Int = model.frames

    /** The sampler's own step count is what [VideoCraftVideoRequest.steps] overrides. */
    override fun stepBudget(): Int = model.steps

    override fun cancel() = StableDiffusion.cancel()

    override fun clip(request: VideoCraftVideoRequest, emit: (PrismImage) -> Unit): Int {
        if (!available()) return 0
        // Wan wants 4k+1 frames, AnimateDiff a handful; the model's own count is the longest take it is tuned for.
        val asked = request.frameCount.coerceIn(1, model.frames)
        val frames = if (model.roles.containsKey("motion")) asked else ((asked - 1) / 4) * 4 + 1
        // DRAW AT THE PROJECT'S SIZE, NOT THE MODEL'S TRAINING SIZE. Wan's native canvas is
        // 832x480; rendering there and scaling a 128x128 project down afterwards spent roughly
        // twenty-four times the attention memory for pixels that were then thrown away -- the
        // difference between fitting beside a quantised text encoder and being killed while
        // loading one. The model's native pixels are still the upper bound, so a project larger
        // than the model was trained for does not ask for a canvas it cannot draw.
        val nativeW = if (request.height > request.width) model.height else model.width
        val nativeH = if (request.height > request.width) model.width else model.height
        val w = request.width.takeIf { it > 0 }?.coerceIn(64, nativeW) ?: nativeW
        val h = request.height.takeIf { it > 0 }?.coerceIn(64, nativeH) ?: nativeH
        val init = if (model.mode != VideoModels.Mode.TEXT) request.previous else null
        if (model.mode == VideoModels.Mode.IMAGE && init == null) return 0
        // PRISM SWAP BACKS THE INFERENCE BUFFERS. The weights themselves stay mmap'd; what this
        // reserves room for is the transient attention/latent/VAE working set that peaks while a
        // clip is being drawn. Without it a 5-21 GB model can load and then be killed at the first
        // clip, which is the crash this path exists to prevent. Unload first when the arena has to
        // change size: the cached context's tensors point into the old mapping.
        val workingSet = VideoModelSwap.workingSetBytes(model, w, h, frames)
        val swap = VideoModelSwap.begin(model, workingSet) { StableDiffusion.unload() }
        // THE PROJECT'S STEP COUNT IS THE USER'S CHOICE, NOT THE MODEL'S DEFAULT. Using
        // model.steps unconditionally made a four-step smoke test run twenty steps -- five times
        // the sampling work, and the reason it looked hung rather than slow.
        val steps = (request.steps.takeIf { it > 0 } ?: model.steps).coerceIn(1, 100)
        var last: PrismImage? = null
        var made = StableDiffusion.renderVideoStreaming(
            VideoModels.components(model), request.prompt, model.negative, w, h, frames, model.fps,
            steps, model.cfg, model.flowShift, model.highNoiseSteps, request.seed, init,
            swapBuffer = swap,
            onStep = request.onStep,
        ) { frame ->
            val image = if (frame.width == request.width && frame.height == request.height) {
                frame
            } else {
                frame.scaledTo(request.width, request.height)
            }
            last = image
            emit(image)
        }
        // WAN'S FRAME COUNT IS 4k+1. The planner asks for the film's frame count (26, say), the
        // sampler rounds down to 25, and the old engine would have filled the missing frame with a
        // procedural drawing. Hold the final REAL frame for the rounding remainder instead; it is
        // at most three frames and keeps the clip's planned length without inventing content.
        last?.let { tail ->
            while (made < request.frameCount) {
                emit(tail)
                made++
            }
        }
        return made
    }
}
