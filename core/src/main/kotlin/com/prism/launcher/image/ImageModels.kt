package com.prism.launcher.image

import com.prism.launcher.PrismSettings
import com.prism.launcher.conversion.Safetensors
import com.prism.launcher.messaging.ImageGeneration
import com.prism.launcher.models.DownloadVariants
import com.prism.launcher.models.ModelDownloads
import com.prism.launcher.models.ModelDownloads.hf
import com.prism.launcher.speech.KokoroInstall
import java.io.File

/**
 * The image checkpoints Prism can download and run entirely on this device.
 *
 * Every entry is a single-file Stable Diffusion 1.5-class checkpoint with its VAE baked in. That
 * shape is deliberate: the S22 has 8 GB of RAM, of which Android leaves roughly 4 GB to a launcher
 * process, and a 1.5-class model at fp16 needs about 2.3 GB while drawing. SDXL, SD3 and Flux do
 * not fit that budget, and multi-file checkpoints would need a model-folder layout the rest of the
 * image path does not use. These files go straight into [com.prism.launcher.diffusion.StableDiffusion],
 * which already reads safetensors checkpoints.
 *
 * LCM and turbo checkpoints are stored under their original file names because the engine reads the
 * name to choose a distilled sampling plan. Renaming every download to `model.safetensors` would
 * make DreamShaper LCM render at 25 steps and cfg 7, which is both slow and visibly burnt.
 *
 * The active model is the path in [PrismSettings.getLocalImageModelPath], the same slot the
 * imported-model page and ImageCraft already read.
 */
object ImageModels {

    const val PREFIX = "image:"
    private const val MB = 1_048_576L
    private const val GB = 1_073_741_824L

    data class Model(
        val id: String,
        val name: String,
        val tagline: String,
        val about: String,
        val repo: String,
        /** Path inside the repository. The stored name comes from this file's own name. */
        val file: String,
        val approxBytes: Long,
        val width: Int,
        val height: Int,
        val steps: Int,
        val guidance: Float,
        val memoryBytes: Long,
        val license: String,
        val home: String,
    ) {
        val key: String get() = PREFIX + id
        val storedName: String get() = file.substringAfterLast('/')
    }

    private const val OPENRAIL = "CreativeML OpenRAIL-M"

    val ALL: List<Model> = listOf(
        Model(
            "comic-diffusion-v2",
            "Comic Diffusion V2",
            "Comic illustration and inked panels · SD 1.5 · 2.13 GB",
            "A comic-focused Stable Diffusion checkpoint by ogkalu. Describe the characters, " +
                "setting and panel composition. Start at 512 square with 25 steps and guidance 7.",
            "https://huggingface.co/ogkalu/Comic-Diffusion/resolve/" +
                "cb5e3cbb554830b859431474968896177b5a1488/comic-diffusion-V2.safetensors",
            "comic-diffusion-V2.safetensors",
            2_132_650_560L, 512, 512, 25, 7f, 2_600 * MB, OPENRAIL,
            "https://huggingface.co/ogkalu/Comic-Diffusion",
        ),
        Model(
            "dreamshaper-8-lcm",
            "DreamShaper 8 LCM",
            "8-step distilled DreamShaper · fast, flexible, fits an 8 GB phone",
            "DreamShaper 8 distilled with Latent Consistency Models: six to eight steps at low " +
                "guidance, about 2.1 GB on disk and roughly 2.3 GB while drawing. The quickest " +
                "general-purpose choice here on the Snapdragon 8 Gen 1.",
            "Lykon/dreamshaper-8-lcm", "DreamShaper8_LCM.safetensors",
            2_133 * MB, 512, 512, 8, 1.5f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/Lykon/dreamshaper-8-lcm",
        ),
        Model(
            "lcm-dreamshaper-v7",
            "LCM DreamShaper v7",
            "The original 4-step LCM DreamShaper · 4k sampler · about 3.4 GB",
            "The Latent Consistency DreamShaper v7 released by SimianLuo, trained for four-step " +
                "inference. Larger than DreamShaper 8 LCM and a little softer, but one of the " +
                "best-understood fast SD 1.5 checkpoints. About 3.4 GB on disk.",
            "SimianLuo/LCM_Dreamshaper_v7", "LCM_Dreamshaper_v7_4k.safetensors",
            3_440 * MB, 512, 512, 6, 1.5f, 2_500 * MB, OPENRAIL,
            "https://huggingface.co/SimianLuo/LCM_Dreamshaper_v7",
        ),
        Model(
            "dreamshaper-8",
            "DreamShaper 8",
            "The full-quality DreamShaper 8 · 25 steps · people, places and illustration",
            "The non-distilled DreamShaper 8: sharper than the LCM build when it has the steps " +
                "to spend. About 2.1 GB on disk and 2.3 GB while drawing, so it is comfortable " +
                "on the S22. Use this one when quality matters more than a few seconds.",
            "Lykon/DreamShaper", "DreamShaper_8_pruned.safetensors",
            2_132 * MB, 512, 512, 25, 7f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/Lykon/DreamShaper",
        ),
        Model(
            "anything-v5",
            "Anything V5",
            "Anime illustration checkpoint · expressive characters · about 2.1 GB",
            "Anything V5 by Yuno779, the anime-focused SD 1.5 checkpoint trained on a large " +
                "set of Niji and NovelAI-style images. Strong faces, clean line work and a wide " +
                "range of anime styles at 512 square; about 2.1 GB on disk and 2.4 GB while " +
                "drawing. Use 25 steps at cfg 7, and describe the character and style in the " +
                "prompt rather than relying on a trigger word.",
            "genai-archive/anything-v5", "anything-v5.safetensors",
            2_130 * MB, 512, 512, 25, 7f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/genai-archive/anything-v5",
        ),
        Model(
            "absolute-reality",
            "AbsoluteReality",
            "Photorealistic SD 1.5 portraits · baked VAE · about 2.1 GB",
            "AbsoluteReality v1.6525 is a photorealistic SD 1.5 checkpoint: lifelike skin, soft " +
                "window light and shallow depth of field, and one of the few realistic SD 1.5 " +
                "builds that still runs comfortably on a phone. One safetensors file with the " +
                "VAE baked in, about 2.1 GB on disk; 25 steps at cfg 7, 512 square. This is the " +
                "checkpoint Off Grid AI uses on the S22-class Snapdragon, so it is a known-good " +
                "fit for this hardware.",
            "Lykon/AbsoluteReality", "AbsoluteRealityV1.6525_pruned.safetensors",
            2_133 * MB, 512, 512, 25, 7f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/Lykon/AbsoluteReality",
        ),
        Model(
            "meinamix-v10",
            "MeinaMix V10",
            "Anime and illustration · baked VAE · 3.5 GB",
            "MeinaMix V10's anime checkpoint with its VAE baked in, so the native loader needs " +
                "nothing beside the single file. About 3.5 GB on disk. Best at 512–768 with a " +
                "25-step Euler sampler and cfg 7.",
            "Meina/MeinaMix", "Meina V10 - baked VAE.safetensors",
            3_530 * MB, 512, 512, 25, 7f, 2_700 * MB, OPENRAIL,
            "https://huggingface.co/Meina/MeinaMix",
        ),
        Model(
            "counterfeit-v3",
            "Counterfeit V3.0",
            "Polished anime checkpoint · fp16 · about 2.1 GB",
            "Counterfeit V3.0's fixed fp16 checkpoint: crisp line art and strong anime faces at " +
                "512. About 2.1 GB on disk and 2.3 GB while drawing, which leaves room for the " +
                "rest of the launcher on an 8 GB phone.",
            "gsdf/Counterfeit-V3.0", "Counterfeit-V3.0_fix_fp16.safetensors",
            2_133 * MB, 512, 512, 25, 7f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/gsdf/Counterfeit-V3.0",
        ),
        Model(
            "openjourney-v4",
            "OpenJourney v4",
            "Midjourney-trained SD 1.5 · painterly, cinematic images",
            "OpenJourney v4 is Stable Diffusion 1.5 fine-tuned on Midjourney's public gallery. " +
                "It gives that saturated, cinematic look without a cloud request. About 2.1 GB " +
                "on disk; 25 steps at cfg 7.",
            "prompthero/openjourney", "mdjrny-v4.safetensors",
            2_133 * MB, 512, 512, 25, 7f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/prompthero/openjourney",
        ),
        Model(
            "analog-diffusion",
            "Analog Diffusion",
            "Film photography and portraits · 35 mm grain · 2.1 GB",
            "Analog Diffusion models the colour, grain and lighting of analogue film. It is " +
                "especially good at portraits and landscapes that should look photographed " +
                "rather than rendered. About 2.1 GB on disk.",
            "wavymulder/Analog-Diffusion", "analog-diffusion-1.0.safetensors",
            2_133 * MB, 512, 512, 25, 7f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/wavymulder/Analog-Diffusion",
        ),
        Model(
            "abyssorangemix3",
            "AbyssOrangeMix3 B2",
            "Anime and semi-realistic illustration · 2.1 GB",
            "The B2 checkpoint from AbyssOrangeMix3: anime faces with more painterly backgrounds " +
                "than Counterfeit, and a baked VAE. About 2.1 GB on disk; 25 steps at cfg 7.",
            "WarriorMama777/OrangeMixs",
            "Models/AbyssOrangeMix3/AOM3B2_orangemixs.safetensors",
            2_133 * MB, 512, 512, 25, 7f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/WarriorMama777/OrangeMixs",
        ),
        Model(
            "stable-diffusion-1-5",
            "Stable Diffusion 1.5",
            "The reference SD 1.5 checkpoint · 2.1 GB · the compatibility baseline",
            "The pruned EMA-only Stable Diffusion 1.5 checkpoint: the model almost every SD 1.5 " +
                "fine-tune, LoRA and ControlNet was built against. About 2.1 GB in fp16; 20–25 " +
                "steps at cfg 7.",
            "stable-diffusion-v1-5/stable-diffusion-v1-5", "v1-5-pruned-emaonly.safetensors",
            4_070 * MB, 512, 512, 25, 7f, 2_600 * MB, OPENRAIL,
            "https://huggingface.co/stable-diffusion-v1-5/stable-diffusion-v1-5",
        ),
        Model(
            "dreamshaper-6-baked",
            "DreamShaper 6 Baked VAE",
            "A softer, more painterly DreamShaper · VAE included · 2.1 GB",
            "DreamShaper 6.31 with its VAE baked in: a warmer, more illustrative look than " +
                "DreamShaper 8 and a useful second style on the same engine. About 2.1 GB on " +
                "disk; 25 steps at cfg 7.",
            "Lykon/DreamShaper", "DreamShaper_6.31_BakedVae_pruned.safetensors",
            2_132 * MB, 512, 512, 25, 7f, 2_400 * MB, OPENRAIL,
            "https://huggingface.co/Lykon/DreamShaper",
        ),
    )

    fun find(id: String): Model? = ALL.firstOrNull { it.id == id || it.key == id }

    fun root(): File = File(KokoroInstall.homeDir().parentFile, "image")

    fun dir(model: Model): File = File(root(), model.id)

    fun installedFile(model: Model): File = File(dir(model), model.storedName)

    fun isInstalled(model: Model): Boolean =
        ModelDownloads.isInstalled(dir(model)) &&
            installedFile(model).isFile && isCompatible(installedFile(model))

    fun progress(model: Model): ModelDownloads.Progress? = ModelDownloads.progress(model.key)

    /** The file this checkpoint is fetched from, in the repository's own naming. */
    fun sources(model: Model): List<ModelDownloads.Source> =
        // The upstream safetensors conversion is published on a pinned revision, not main.
        if (model.repo.startsWith("https://")) listOf(ModelDownloads.Source(model.repo, listOf(model.storedName)))
        else listOf(hf(model.repo, "${model.file}=>${model.storedName}"))

    /** The builds the repository itself publishes, read from the download plan. */
    private fun publishedLevels(model: Model): List<String> = DownloadVariants.levels(sources(model))

    fun download(model: Model) {
        // THE SAME PLAN VIDEO MODELS USE, WITH THE DEVICE HALF SWITCHED OFF. A level the repository
        // publishes is fetched as that file; these checkpoints are single full-precision
        // safetensors, so there is nothing left to rewrite after they arrive. Prism's safetensors
        // quantiser writes a packed layout stable-diffusion.cpp cannot load (see [isCompatible]),
        // which is why [quantLevels] never offers an on-device level for an image checkpoint.
        val plan = DownloadVariants.resolve(sources(model), selectedQuant(model))
        ModelDownloads.start(
            model.key,
            model.approxBytes,
            plan.sources,
            dir(model),
            quantizeLevel = null,
        )
    }

    fun uninstall(model: Model) {
        val file = installedFile(model)
        dir(model).deleteRecursively()
        if (PrismSettings.getLocalImageModelPath() == file.absolutePath) {
            PrismSettings.setLocalImageModelPath("")
        }
        ModelDownloads.clear(model.key)
    }

    fun isActive(model: Model): Boolean =
        PrismSettings.getLocalImageModelPath() == installedFile(model).absolutePath

    fun activate(model: Model): Boolean {
        if (!isInstalled(model)) return false
        PrismSettings.setLocalImageModelPath(installedFile(model).absolutePath)
        PrismSettings.setImageEngineId(ImageGeneration.engineIdForActiveModel().orEmpty())
        return true
    }

    /**
     * Whether stable-diffusion.cpp can read this checkpoint.
     *
     * Prism's on-device safetensors quantiser writes packed U8 weights plus `.scale` tensors, and
     * the Compression & MoE rewriter changes tensor shapes and names. Neither is a layout sd.cpp
     * understands, so a file carrying either Prism marker is treated as a converted artifact rather
     * than an installed model. An unreadable header is left alone: the native loader remains the
     * authority for a file this check cannot inspect, and refusing it here would hide a perfectly
     * ordinary checkpoint behind a parsing failure.
     */
    fun isCompatible(file: File): Boolean {
        if (!file.isFile) return false
        val metadata = runCatching { Safetensors.readHeader(file).metadata }.getOrNull() ?: return true
        return metadata.optString("prism_quantization").isBlank() &&
            metadata.optString("prism_conversion").isBlank()
    }

    /**
     * Every picker row: "No quantization", then any build the repository publishes under a name of
     * its own.
     *
     * THE TWELVE ON-DEVICE LEVELS ARE DELIBERATELY ABSENT. Prism's safetensors quantiser writes
     * packed U8 weights beside `.scale` tensors, its own layout rather than a standard checkpoint,
     * and stable-diffusion.cpp rejects it. Offering those levels here only produced downloads that
     * could not load, so the installable choices are exactly the files the developers published.
     */
    fun quantLevels(model: Model): List<String> =
        DownloadVariants.choices(publishedLevels(model), includeOnDevice = false)

    /**
     * The level the next download uses.
     *
     * DEFAULTS TO NOTHING, not to the first published build: these checkpoints are already the
     * fp16 files their repositories ship, and quietly re-fetching a different one because a user
     * opened the page would change what they are drawing with.
     */
    fun selectedQuant(model: Model): String {
        val stored = PrismSettings.getDownloadQuant(model.key)
        // A setting saved by an earlier build may name one of the old on-device levels. It is not a
        // valid image-download choice any more, so it degrades to the untouched published file
        // instead of re-creating an unloadable checkpoint.
        if (stored.isNotBlank() && stored in publishedLevels(model)) return stored
        return DownloadVariants.NONE
    }

    fun setQuant(model: Model, quant: String) {
        if (quant.isNotBlank()) PrismSettings.setDownloadQuant(model.key, quant)
    }
}
