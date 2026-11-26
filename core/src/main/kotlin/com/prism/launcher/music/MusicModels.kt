package com.prism.launcher.music

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.models.DownloadVariants
import com.prism.launcher.models.ModelDownloads
import com.prism.launcher.models.ModelDownloads.hf
import com.prism.launcher.speech.KokoroInstall
import java.io.File

/**
 * The music generators Prism can download and run on the device, and which one is active.
 *
 * The active music model is the Models page's "Audio Generation" choice
 * ([PrismSettings.getLocalAudioGenModelPath]) -- one setting, read by MusicCraft, VideoCraft's score
 * and the Models page alike. It holds one of:
 *  - `music:<id>` -- a generator from this catalogue, downloaded on its own page;
 *  - `craft:<id>` -- a music model trained in ModelCraft;
 *  - an imported `.onnx` path or the active cloud audio model, as VideoCraft has always taken.
 *
 * The old `builtin:prism-score` value is not a generator any more; it is reported as unavailable.
 */
object MusicModels {

    private const val TAG = "PrismMusic"
    const val PREFIX = "music:"
    const val CRAFT_PREFIX = "craft:"
    private const val MB = 1_048_576L

    enum class Kind(val label: String) { DIFFUSION("Latent diffusion"), AUTOREGRESSIVE("Autoregressive") }

    data class Engine(
        val id: String,
        val name: String,
        val tagline: String,
        val about: String,
        val kind: Kind,
        val approxBytes: Long,
        val sources: List<ModelDownloads.Source>,
        /** Longest piece it makes, through windows continued from one another. */
        val maxSeconds: Int,
        val sampleRate: Int,
        val stereo: Boolean,
        val license: String,
        val home: String,
        /** RAM it wants, roughly, while composing. */
        val memoryBytes: Long,
    ) {
        val key: String get() = PREFIX + id
    }

    val ENGINES = listOf(
        Engine(
            "sa3-small-music", "Stable Audio 3 Small",
            "Stability AI's 2026 on-device music model · 4-bit · stereo 44.1 kHz",
            "Latent diffusion with a T5Gemma text encoder and eight distilled sampling steps. Made for phones: about 640 MB " +
                "in 4-bit, and up to two minutes in one pass -- longer songs continue window to window through its inpainting input.",
            Kind.DIFFUSION, 657 * MB,
            listOf(hf("lsb/stable-audio-3-small-music-onnx", "onnx/", "tokenizer/", "config.json")),
            300, 44_100, true, "Stability AI Community License · Gemma Terms", "https://huggingface.co/stabilityai/stable-audio-3-small-music", 1_400 * MB,
        ),
        Engine(
            "sao-small", "Stable Audio Open Small",
            "The 341M model on-device music apps run · stereo 44.1 kHz",
            "Stability AI and Arm's mobile model: T5 conditioning, a diffusion transformer over 11.9-second windows and an " +
                "eight-step ping-pong sampler. Longer songs are windows continued from the end of the last.",
            Kind.DIFFUSION, 2_120 * MB,
            listOf(hf("atauser001/stable-audio-open-small-onnx", "cond.onnx", "dit.onnx", "dec.onnx", "tokenizer.json")),
            300, 44_100, true, "Stability AI Community License", "https://huggingface.co/stabilityai/stable-audio-open-small", 1_900 * MB,
        ),
        Engine(
            "sa3-medium", "Stable Audio 3 Medium",
            "The full Stable Audio 3 · best quality · for computers",
            "Stability AI's larger Stable Audio 3: the same pipeline as Small with a far bigger diffusion transformer. About " +
                "6.9 GB; meant for a desktop with 16 GB of memory or more.",
            Kind.DIFFUSION, 6_900 * MB,
            listOf(hf("innermost47/stable-audio-open-3-medium-onnx", "dit.onnx", "dit.onnx.data", "dec_dynamic_bf16.onnx", "encoder.onnx", "tokenizer.json")),
            300, 44_100, true, "Stability AI Community License · Gemma Terms", "https://huggingface.co/stabilityai/stable-audio-3-medium", 12_000 * MB,
        ),
        Engine(
            "musicgen-small", "MusicGen Small",
            "Meta's text-to-music transformer · 8-bit · mono 32 kHz",
            "Autoregressive over EnCodec codes (four codebooks with the delay pattern), with classifier-free guidance. " +
                "30-second windows; longer songs continue from the last five seconds of the one before.",
            Kind.AUTOREGRESSIVE, 640 * MB,
            listOf(hf("harisnaeem/musicgen-small-ONNX", "config.json", "generation_config.json", "tokenizer.json",
                "onnx/text_encoder_quantized.onnx", "onnx/decoder_model_merged_quantized.onnx", "onnx/encodec_decode.onnx")),
            300, 32_000, false, "CC-BY-NC 4.0 (weights)", "https://huggingface.co/facebook/musicgen-small", 1_200 * MB,
        ),
        Engine(
            "sa3-small-sfx", "Stable Audio 3 Small SFX",
            "Stable Audio 3 tuned for sound effects and textures · stereo 44.1 kHz",
            "The sound-effects sibling of Stable Audio 3 Small: impacts, ambiences, foley, risers and textures from a description. " +
                "Full-precision ONNX export with its conditioner built into the transformer.",
            Kind.DIFFUSION, 3_200 * MB,
            listOf(hf("SeasonEngine/stable-audio-3-onnx", "small-sfx/sa3-sm-sfx/dit.onnx=>dit.onnx", "small-sfx/same-s/dec_dynamic_bf16.onnx=>dec_dynamic_bf16.onnx",
                "small-sfx/t5gemma/encoder.onnx=>encoder.onnx", "small-sfx/t5gemma/tokenizer.json=>tokenizer.json")),
            120, 44_100, true, "Stability AI Community License · Gemma Terms", "https://huggingface.co/stabilityai/stable-audio-3-small-sfx", 4_000 * MB,
        ),
        Engine(
            "sa3-small-music-full", "Stable Audio 3 Small (full precision)",
            "Stable Audio 3 Small at full precision · stereo 44.1 kHz",
            "The same model as Stable Audio 3 Small, without the 4-bit quantisation: cleaner highs and transients, at five times the " +
                "download and memory. Best on a computer or a phone with 12 GB of memory.",
            Kind.DIFFUSION, 3_200 * MB,
            listOf(hf("SeasonEngine/stable-audio-3-onnx", "small-music/sa3-sm-music/dit.onnx=>dit.onnx", "small-music/same-s/dec_dynamic_bf16.onnx=>dec_dynamic_bf16.onnx",
                "small-music/t5gemma/encoder.onnx=>encoder.onnx", "small-music/t5gemma/tokenizer.json=>tokenizer.json")),
            300, 44_100, true, "Stability AI Community License · Gemma Terms", "https://huggingface.co/stabilityai/stable-audio-3-small-music", 4_000 * MB,
        ),
        Engine(
            "musicgen-small-q4", "MusicGen Small (4-bit)",
            "MusicGen Small's decoder in 4-bit · the smallest MusicGen · mono 32 kHz",
            "Meta's MusicGen Small with its decoder quantised to 4 bits (MatMulNBits): about 520 MB in all, the lightest way to run " +
                "MusicGen on a phone.",
            Kind.AUTOREGRESSIVE, 520 * MB,
            listOf(hf("harisnaeem/musicgen-small-ONNX", "config.json", "generation_config.json", "tokenizer.json", "onnx/text_encoder_quantized.onnx",
                "onnx/decoder_model_merged_q4.onnx=>onnx/decoder_model_merged_quantized.onnx", "onnx/encodec_decode.onnx")),
            300, 32_000, false, "CC-BY-NC 4.0 (weights)", "https://huggingface.co/facebook/musicgen-small", 1_000 * MB,
        ),
        Engine(
            "musicgen-small-stereo", "MusicGen Small Stereo",
            "Meta's stereo MusicGen · eight codebooks · stereo 32 kHz",
            "MusicGen Small fine-tuned for stereo: eight codebooks interleaving left and right, each pair sharing a delay, decoded " +
                "by EnCodec channel by channel. Full precision, about 3.6 GB.",
            Kind.AUTOREGRESSIVE, 3_600 * MB,
            listOf(hf("chinedudave06/musicgen-small-stereo-onnx", "config.json", "tokenizer.json", "text_encoder.onnx", "encodec_decode.onnx",
                "decoder_model.onnx", "decoder_with_past_model.onnx")),
            300, 32_000, true, "CC-BY-NC 4.0 (weights)", "https://huggingface.co/facebook/musicgen-stereo-small", 4_500 * MB,
        ),
        Engine(
            "musicgen-medium", "MusicGen Medium (8-bit)",
            "Meta's 1.5B MusicGen · 8-bit · mono 32 kHz · for computers",
            "MusicGen Medium: the same codebook transformer at 1.5 billion parameters, 8-bit, for richer arrangements. About 3.7 GB; " +
                "meant for a computer -- a phone will be very slow.",
            Kind.AUTOREGRESSIVE, 3_700 * MB,
            listOf(hf("Ocean82/musicgen-medium-int8-onnx", "tokenizer.json", "text_encoder.onnx", "encodec_decode.onnx", "decoder_model.onnx",
                "decoder_model.onnx.data", "decoder_with_past_model.onnx", "decoder_with_past_model.onnx.data"),
                hf("chinedudave06/musicgen-medium-onnx", "config.json")),
            300, 32_000, false, "CC-BY-NC 4.0 (weights)", "https://huggingface.co/facebook/musicgen-medium", 5_000 * MB,
        ),
        Engine(
            "musicgen-small-bnb4", "MusicGen Small (4-bit NF4)",
            "MusicGen Small's decoder in bitsandbytes 4-bit · mono 32 kHz",
            "MusicGen Small with its decoder in bitsandbytes' 4-bit NormalFloat (MatMulBnb4): about 500 MB, a little more faithful to " +
                "the full model than the plain 4-bit build.",
            Kind.AUTOREGRESSIVE, 500 * MB,
            listOf(hf("harisnaeem/musicgen-small-ONNX", "config.json", "generation_config.json", "tokenizer.json", "onnx/text_encoder_quantized.onnx",
                "onnx/decoder_model_merged_bnb4.onnx=>onnx/decoder_model_merged_quantized.onnx", "onnx/encodec_decode.onnx")),
            300, 32_000, false, "CC-BY-NC 4.0 (weights)", "https://huggingface.co/facebook/musicgen-small", 1_000 * MB,
        ),
        Engine(
            "musicgen-small-fp16", "MusicGen Small (half precision)",
            "MusicGen Small's decoder in 16-bit floats · mono 32 kHz",
            "MusicGen Small with a half-precision decoder: about 1 GB, for devices whose processors run 16-bit maths natively.",
            Kind.AUTOREGRESSIVE, 1_070 * MB,
            listOf(hf("harisnaeem/musicgen-small-ONNX", "config.json", "generation_config.json", "tokenizer.json", "onnx/text_encoder_quantized.onnx",
                "onnx/decoder_model_merged_fp16.onnx=>onnx/decoder_model_merged_quantized.onnx", "onnx/encodec_decode.onnx")),
            300, 32_000, false, "CC-BY-NC 4.0 (weights)", "https://huggingface.co/facebook/musicgen-small", 1_800 * MB,
        ),
        Engine(
            "musicgen-medium-stereo", "MusicGen Medium Stereo",
            "Meta's 1.5B stereo MusicGen · stereo 32 kHz · for computers",
            "MusicGen Medium fine-tuned for stereo: the medium transformer with eight interleaved left/right codebooks. About 7 GB at " +
                "full precision; for a computer with 16 GB of memory or more.",
            Kind.AUTOREGRESSIVE, 7_000 * MB,
            listOf(hf("chinedudave06/musicgen-medium-stereo-onnx", "config.json", "tokenizer.json", "text_encoder.onnx", "encodec_decode.onnx",
                "decoder_model.onnx", "decoder_model.onnx.data", "decoder_with_past_model.onnx", "decoder_with_past_model.onnx.data")),
            300, 32_000, true, "CC-BY-NC 4.0 (weights)", "https://huggingface.co/facebook/musicgen-stereo-medium", 9_000 * MB,
        ),
        Engine(
            "musicgen-small-full", "MusicGen Small (full precision)",
            "MusicGen Small unquantised · the reference quality · mono 32 kHz",
            "Meta's MusicGen Small at full 32-bit precision, split into first-pass and cached decoder graphs: the model exactly as " +
                "trained, about 3.4 GB. Fastest of the MusicGen builds on a computer.",
            Kind.AUTOREGRESSIVE, 3_400 * MB,
            listOf(hf("chinedudave06/musicgen-small-onnx", "config.json", "tokenizer.json", "text_encoder.onnx", "encodec_decode.onnx",
                "decoder_model.onnx", "decoder_with_past_model.onnx")),
            300, 32_000, false, "CC-BY-NC 4.0 (weights)", "https://huggingface.co/facebook/musicgen-small", 4_200 * MB,
        ),
    )

    fun find(id: String): Engine? = ENGINES.firstOrNull { it.id == id || it.key == id }

    fun root(): File = File(KokoroInstall.homeDir().parentFile, "music")
    fun dir(engine: Engine): File = File(root(), engine.id)
    fun isInstalled(engine: Engine): Boolean = ModelDownloads.isInstalled(dir(engine))

    // ── The quantisation to download ─────────────────────────────────────
    //
    // Published levels are read from the engine's own download plan (see [DownloadVariants]) --
    // never a file name rewritten into something the repository may not have. An engine that
    // publishes one build falls back to the levels Prism can apply on-device; the page still shows
    // a dropdown, including the explicit No quantization choice.

    private fun publishedLevels(engine: Engine): List<String> = DownloadVariants.levels(engine.sources)

    /** Every picker row: No quantization, all twelve levels, then published extras. */
    fun quantLevels(engine: Engine): List<String> =
        DownloadVariants.choices(publishedLevels(engine))

    fun selectedQuant(engine: Engine): String {
        val published = publishedLevels(engine)
        val stored = PrismSettings.getDownloadQuant(engine.key)
        if (stored == DownloadVariants.NONE) return stored
        if (stored.isNotBlank() && (stored in published || stored in DownloadVariants.LEVELS)) {
            return stored
        }
        return published.firstOrNull() ?: DownloadVariants.NONE
    }

    fun setQuant(engine: Engine, level: String) {
        if (level.isNotBlank()) PrismSettings.setDownloadQuant(engine.key, level)
    }

    /** The files to fetch for the quantisation chosen on this engine's page. */
    fun sourcesFor(engine: Engine): List<ModelDownloads.Source> =
        DownloadVariants.resolve(engine.sources, selectedQuant(engine)).sources

    fun download(engine: Engine) {
        val plan = DownloadVariants.resolve(engine.sources, selectedQuant(engine))
        ModelDownloads.start(
            engine.key, engine.approxBytes, plan.sources, dir(engine),
            quantizeLevel = plan.onDeviceLevel,
        )
    }

    fun progress(engine: Engine) = ModelDownloads.progress(engine.key)

    fun uninstall(engine: Engine) {
        dir(engine).deleteRecursively()
        if (activeKey() == engine.key) PrismSettings.setLocalAudioGenModelPath("")
        ModelDownloads.clear(engine.key)
    }

    // ── Which one is active ──────────────────────────────────────────────

    fun activeKey(): String = PrismSettings.getLocalAudioGenModelPath()
    fun isActive(engine: Engine): Boolean = activeKey() == engine.key
    fun activate(engine: Engine): Boolean {
        if (!isInstalled(engine)) return false
        PrismSettings.setLocalAudioGenModelPath(engine.key)
        return true
    }
    fun activateCrafted(modelId: String) = PrismSettings.setLocalAudioGenModelPath(CRAFT_PREFIX + modelId)

    /** Music models trained in ModelCraft that have finished training. */
    fun crafted(): List<Pair<String, String>> = runCatching {
        com.prism.launcher.modelcraft.ModelCraft.Store.list()
            .filter { com.prism.launcher.modelcraft.ModelCraft.isMusic(it) }
            .filter { com.prism.launcher.modelcraft.MusicTrainer.load(com.prism.launcher.modelcraft.ModelCraft.Store.datasetDir(it.id)) != null }
            .map { it.id to it.name }
    }.getOrDefault(emptyList())

    /** The active model in words, or null when there is none. */
    fun activeName(): String? {
        val key = activeKey()
        return when {
            key.startsWith(PREFIX) -> find(key)?.takeIf { isInstalled(it) }?.name
            key.startsWith(CRAFT_PREFIX) -> crafted().firstOrNull { it.first == key.removePrefix(CRAFT_PREFIX) }?.second?.let { "$it (ModelCraft)" }
            key == PrismSettings.BUILTIN_AUDIO_GEN -> null
            key == PrismSettings.CLOUD_MODEL_SENTINEL -> PrismSettings.getActiveCloudModel(PrismSettings.KIND_AUDIO)?.modelId?.let { "$it (cloud)" }
            key.isNotEmpty() && File(key).isFile -> File(key).nameWithoutExtension
            else -> null
        }
    }

    /** Why nothing can compose, or null when the active model can. */
    fun unavailableReason(): String? {
        val key = activeKey()
        if (key.isEmpty()) return "No music model is active. Download one under Settings › Intelligence & Messaging, or pick one on the Models page."
        if (key.startsWith(PREFIX)) {
            val engine = find(key) ?: return "The active music model is not one this build knows."
            if (!isInstalled(engine)) return "${engine.name} is active but not downloaded."
        }
        if (key == PrismSettings.BUILTIN_AUDIO_GEN) {
            return "Prism Score was removed. Choose a real music model or a cloud audio endpoint."
        }
        if (activeName() == null) return "The active music model is no longer installed."
        return null
    }

    /** Opens the active model, or null with [unavailableReason]. */
    fun openActive(lean: Boolean = com.prism.core.PrismSustain.memoryPressure >= 1): MusicModel? {
        if (unavailableReason() != null) return null
        val key = activeKey()
        val threads = com.prism.launcher.speech.KokoroEngine.threadBudget()
        return runCatching {
            when {
                key.startsWith(PREFIX) -> find(key)?.let { open(it, threads, lean) }
                key.startsWith(CRAFT_PREFIX) -> CraftedMusic.open(key.removePrefix(CRAFT_PREFIX))
                else -> ExternalMusic(activeName() ?: "Audio model")
            }
        }.onFailure { PrismPlatform.log.error(TAG, "Could not open the music model", it) }.getOrNull()
    }

    fun open(engine: Engine, threads: Int, lean: Boolean): MusicModel = when (engine.id) {
        "sa3-small-music" -> WindowMusic(engine, StableAudio3(dir(engine), threads, lean, 47f))
        "sa3-medium" -> WindowMusic(engine, StableAudio3(dir(engine), threads, lean, 60f))
        "sao-small" -> WindowMusic(engine, StableAudioOpenSmall(dir(engine), threads, lean))
        "musicgen-small", "musicgen-small-q4", "musicgen-small-bnb4", "musicgen-small-fp16", "musicgen-small-full", "musicgen-small-stereo", "musicgen-medium", "musicgen-medium-stereo" -> MusicGenMusic(engine, MusicGen(dir(engine), threads, lean))
        "sa3-small-sfx" -> WindowMusic(engine, StableAudio3(dir(engine), threads, lean, 30f))
        "sa3-small-music-full" -> WindowMusic(engine, StableAudio3(dir(engine), threads, lean, 47f))
        else -> error("Unknown music engine ${engine.id}")
    }
}

/**
 * Something that composes: [compose] streams interleaved samples ([channels] of them, at
 * [sampleRate]) to its sink as they are made, and returns the number of frames written.
 */
interface MusicModel : AutoCloseable {
    val name: String
    val sampleRate: Int
    val channels: Int
    val maxSeconds: Int
    fun compose(prompt: String, seconds: Float, seed: Long, sink: (FloatArray) -> Unit,
                progress: (Float, String) -> Unit, shouldContinue: () -> Boolean): Long
    override fun close() {}
}

private class WindowMusic(private val engine: MusicModels.Engine, private val model: LatentWindowModel) : MusicModel {
    override val name = engine.name
    override val sampleRate = 44_100
    override val channels = 2
    override val maxSeconds = engine.maxSeconds
    override fun compose(prompt: String, seconds: Float, seed: Long, sink: (FloatArray) -> Unit,
                         progress: (Float, String) -> Unit, shouldContinue: () -> Boolean): Long =
        WindowedComposer.compose(model, prompt, seconds, seed, sink, progress, shouldContinue)
    override fun close() = model.close()
}

private class MusicGenMusic(private val engine: MusicModels.Engine, private val model: MusicGen) : MusicModel {
    override val name = engine.name
    override val sampleRate = MusicGen.SAMPLE_RATE
    override val channels = model.channels
    override val maxSeconds = engine.maxSeconds
    override fun compose(prompt: String, seconds: Float, seed: Long, sink: (FloatArray) -> Unit,
                         progress: (Float, String) -> Unit, shouldContinue: () -> Boolean): Long =
        model.compose(prompt, seconds, seed, sink, progress, shouldContinue)
}

/** A ModelCraft music model, 30 seconds at a time. */
private class CraftedMusic(override val name: String, private val trained: com.prism.launcher.modelcraft.MusicTrainer.Trained) : MusicModel {
    override val sampleRate = trained.sampleRate
    override val channels = 1
    override val maxSeconds = 300
    override fun compose(prompt: String, seconds: Float, seed: Long, sink: (FloatArray) -> Unit,
                         progress: (Float, String) -> Unit, shouldContinue: () -> Boolean): Long {
        var left = seconds.toInt().coerceAtLeast(1)
        var written = 0L
        var part = 0
        val parts = (left + 29) / 30
        while (left > 0) {
            if (!shouldContinue()) throw MusicCancelled()
            progress(part.toFloat() / parts, "Composing part ${part + 1} of $parts")
            val chunk = trained.generate(prompt, minOf(30, left), seed + part)
            sink(chunk); written += chunk.size
            left -= 30; part++
        }
        progress(1f, "Done")
        return written
    }

    companion object {
        fun open(id: String): MusicModel? {
            val model = com.prism.launcher.modelcraft.ModelCraft.Store.list().firstOrNull { it.id == id } ?: return null
            val trained = com.prism.launcher.modelcraft.MusicTrainer.load(com.prism.launcher.modelcraft.ModelCraft.Store.datasetDir(id)) ?: return null
            return CraftedMusic(model.name, trained)
        }
    }
}

/** An imported ONNX export or the cloud audio model, through VideoCraft's audio generator. */
private class ExternalMusic(override val name: String) : MusicModel {
    override val sampleRate = com.prism.launcher.videocraft.VideoCraftAudio.SAMPLE_RATE
    override val channels = 1
    override val maxSeconds = 120
    override fun compose(prompt: String, seconds: Float, seed: Long, sink: (FloatArray) -> Unit,
                         progress: (Float, String) -> Unit, shouldContinue: () -> Boolean): Long {
        progress(0.05f, "Composing")
        val audio = com.prism.launcher.videocraft.VideoCraftAudioGen.render(prompt, seconds, seed)
            ?: throw IllegalStateException("$name did not return any audio.")
        sink(audio)
        progress(1f, "Done")
        return audio.size.toLong()
    }
}
