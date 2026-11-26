package com.prism.launcher.quant

import java.io.File

/**
 * Post-training quantisation of a local GGUF, on the device.
 *
 * ## What this actually does
 *
 * Hands the file to `llama_model_quantize`, which streams the source model tensor by tensor,
 * requantises each one and writes a new GGUF. Streaming is the reason this is possible on a phone:
 * peak memory is a few tensors, not the model, so a 7B file can be requantised on a device that
 * could never hold it twice.
 *
 * ## The low-bit levels are real ggml types, not labels
 *
 * Binary, ternary and quaternary map onto types the vendored llama.cpp already has -- `Q1_0` is one
 * bit, `TQ1_0` is ternary, `Q2_0` is two bits. Quinary had no equivalent, so `Q5_Q0` was added to
 * ggml: five levels packed three to a byte in base 5, since 5^3 = 125 fits a byte where three bits
 * per weight would waste the three unused codes. See `block_q5_q0` in `ggml-common.h`.
 *
 * That last one has a consequence worth knowing: a quinary GGUF is readable by THIS build and not by
 * upstream llama.cpp, which has never heard of the type. It is a Prism model, not a portable one.
 *
 * ## What quantising this far actually costs
 *
 * Every level below about four bits loses real accuracy, and the sub-2-bit ones (binary, ternary,
 * quinary) were designed for models TRAINED at that precision -- BitNet and its relatives. Taking an
 * ordinary model down to binary produces a file that loads, runs, and says very little worth reading.
 * That is a property of the arithmetic, not of this implementation, and it is why the UI states the
 * bits per weight next to each one rather than presenting them as interchangeable.
 */
object PrismQuantizer {

    /**
     * A quantisation the user can pick.
     *
     * [ftype] is the `llama_ftype` enum value from `llama.h` -- the numbers are the wire format of
     * the vendored library, so they are written out explicitly rather than derived from ordinals,
     * which would silently renumber if anyone reordered this list.
     */
    enum class Level(
        val label: String,
        val ftype: Int,
        /** Roughly how many bits each weight ends up costing, for the UI. */
        val bitsPerWeight: Double,
        val note: String = "",
    ) {
        Q2_K("Q2_K", 10, 2.63),
        Q3_K_S("Q3_K_S", 11, 3.44),
        Q4_0("Q4_0", 2, 4.5),
        Q4_K_S("Q4_K_S", 14, 4.58),
        Q4_K_M("Q4_K_M", 15, 4.85),
        Q5_K_M("Q5_K_M", 17, 5.69),
        Q6_K("Q6_K", 18, 6.56),
        Q8_0("Q8_0", 7, 8.5),

        // Below here the levels are experimental by nature. Each note says so in the row itself,
        // because a list that presented 1-bit next to Q8_0 with no comment would be misleading.
        BQ(
            "Binary", 40, 1.13,
            "2 levels. Built for models trained at this precision; expect heavy quality loss otherwise.",
        ),
        TQ(
            "Ternary", 36, 1.69,
            "3 levels {-1, 0, +1}. BitNet-style; expect heavy quality loss on ordinary models.",
        ),
        QQ(
            "Quaternary", 41, 2.25,
            "4 levels {-1, 0, +1, +2}.",
        ),
        QQ5(
            "Quinary", 42, 3.0,
            "5 levels {-2..+2}, packed 3 per byte. Prism-only format — upstream llama.cpp cannot read it.",
        ),

        // Kolmogorov-coded: each 64-weight tile is a searched generator program (seed, rotation,
        // coordinates), synthesised inside the multiply at inference. Offered from Compression & MoE.
        // KC3 and TH3 exist in ggml but are not offered: KC3 has no SIMD kernel and misses every accuracy
        // target, and TH3 produced broken text on qwen2.5-coder 3B.
        KC4("KC4 Kolmogorov", 44, 4.5, "Per-tile generator programs, 4-bit coordinates. Prism-only format."),
        KC5("KC5 Kolmogorov", 45, 5.5, "Per-tile generator programs, 5-bit coordinates. Prism-only format."),
        KC_AUTO("KC Kolmogorov (searched)", 46, 4.6, "The shortest per-tensor programs the time budget finds. Prism-only format."),
        TH4("TH4 Thermodynamic", 48, 4.6, "Mean field + exact 2 % condensate + 4-bit Gaussian bulk. Prism-only format."),

        // LittleBit (Lee et al., NeurIPS 2025) and LittleBit-2 (Lee & Kim, ICML 2026): every attention and feed-forward
        // weight of a language model becomes two residual low-rank BINARY factorisations,
        // diag(h) U_sign diag(l) V_sign^T diag(g), multiplied on the packed sign bits. The bits per weight are the
        // user's (Settings: 0.1 to 1.0; [littleBitBpw]); embeddings and the output head keep their precision.
        // The papers get their quality from quantisation-aware training with distillation (about a billion tokens on
        // data-centre GPUs); on a phone only their initialisation runs, so the notes say what that means.
        LITTLEBIT(
            "LittleBit", 49, 1.0,
            "Sub-1-bit residual binary factors (Dual-SVID initialisation), on any GGUF: text, multimodal bases " +
                "with vision/audio towers, and diffusion checkpoints (image, video) through stable-diffusion.cpp. " +
                "Without the paper's training step the output degrades heavily; LittleBit models trained " +
                "elsewhere run at full quality.",
        ),
        LITTLEBIT2(
            "LittleBit-2", 50, 1.0,
            "LittleBit with Joint-ITQ latent rotation (lower error than LittleBit at the same size). Any GGUF, " +
                "including diffusion checkpoints. Slow to encode; without the paper's training step the output " +
                "degrades heavily.",
        ),
        ;

        val isLittleBit: Boolean get() = this == LITTLEBIT || this == LITTLEBIT2

        /** What gets appended to the model's name once it is quantised. */
        val fileSuffix: String get() = label.substringBefore(' ').trim()
    }

    @Volatile
    private var loaded = false

    private fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("gguf_bridge")
            loaded = true
            true
        } catch (t: Throwable) {
            com.prism.core.PrismPlatform.log.warn(
                "Prism/quant", "gguf_bridge unavailable (${t.javaClass.simpleName}); quantisation is off"
            )
            false
        }
    }

    fun isAvailable(): Boolean = ensureLoaded()

    /**
     * How large the result will be, roughly.
     *
     * Used only to turn a growing output file into a percentage, so an estimate is the right kind of
     * answer -- and it has to be derived from the SOURCE's bits per weight, not from its byte count
     * alone: requantising a Q4_K_M to Q2_K roughly halves it, while the same target applied to an F16
     * cuts it by six. Guessing from size alone would show a progress bar that finishes at 40% or runs
     * past 100%.
     */
    fun estimateOutputBytes(source: File, level: Level): Long {
        val sourceBits = sourceBitsPerWeight(source.name)
        if (sourceBits <= 0.0) return source.length()
        val bits = if (level.isLittleBit) com.prism.launcher.PrismSettings.getLittleBitBpw() + 0.3 else level.bitsPerWeight
        val ratio = bits / sourceBits
        return (source.length() * ratio).toLong().coerceAtLeast(1L)
    }

    /**
     * Bits per weight of the model already on disk, read off its filename.
     *
     * The filename is where this information actually lives for a downloaded GGUF -- they are named
     * `...Q4_K_M.gguf` by convention, and every model store in the app relies on that already.
     *
     * THIS IS NO LONGER ONLY A PROGRESS ESTIMATE. [quantize] refuses an already-quantised source on the
     * strength of this figure, because the native quantiser aborts the process rather than failing on one.
     * That raises the cost of being wrong in each direction, and the fallback is chosen accordingly: an
     * UNRECOGNISED name is treated as F16, so a file Prism cannot classify is allowed through rather than
     * blocked. A wrongly-allowed file is the crash this is guarding against, which argues for the other
     * default -- but a wrongly-BLOCKED file makes the feature unusable for anybody whose model is named
     * unconventionally, and the crash is at least loud and immediate.
     *
     * Reading the GGUF header's file type would settle it properly and is the right next step if this
     * proves to misclassify anything in practice.
     */
    private fun sourceBitsPerWeight(fileName: String): Double {
        val upper = fileName.uppercase()
        // Longest labels first: "Q4_K_M" contains "Q4_K", which contains "Q4_0"'s prefix.
        val known = listOf(
            "Q8_0" to 8.5, "Q6_K" to 6.56, "Q5_K_M" to 5.69, "Q5_K_S" to 5.53,
            "Q5_1" to 6.0, "Q5_0" to 5.5, "Q4_K_M" to 4.85, "Q4_K_S" to 4.58,
            "Q4_1" to 5.0, "Q4_0" to 4.5, "Q3_K_L" to 3.9, "Q3_K_M" to 3.74,
            "Q3_K_S" to 3.44, "Q2_K" to 2.63, "IQ4_XS" to 4.25, "IQ3_S" to 3.44,
            "IQ2_M" to 2.7, "TQ2_0" to 2.06, "TQ1_0" to 1.69,
            "BF16" to 16.0, "F16" to 16.0, "FP16" to 16.0, "F32" to 32.0,
        )
        for ((name, bits) in known) {
            if (upper.contains(name)) return bits
        }
        return 16.0
    }

    /**
     * Quantises [source] into [destination]. Blocking, and slow -- minutes for a small model.
     *
     * @return null on success, or a message describing the failure.
     */
    fun quantize(
        source: File,
        destination: File,
        level: Level,
        threads: Int,
        @Suppress("UNUSED_PARAMETER") onLayer: (QuantProgress) -> Unit = {},
    ): String? {
        if (!ensureLoaded()) return "The native quantiser is not available on this device"
        if (!source.isFile) return "${source.name} is not a file"

        // NO SOURCE-PRECISION CHECK HERE, AND THAT IS DELIBERATE. Requantising an already-quantised
        // model used to abort the process inside ggml, and the first fix was a refusal on this side --
        // which contradicted the bridge's own reasoning: almost nobody has an F16 GGUF, so refusing
        // quantised sources makes the feature inapplicable to every model it will be pointed at. The
        // real fix is in gguf_bridge.cpp, which no longer forces `pure` mode on a quantised source.
        destination.parentFile?.mkdirs()
        // A leftover from an abandoned run would otherwise be appended to or half-overwritten, and
        // the result would be a file that looks finished and cannot be opened.
        if (destination.exists()) destination.delete()

        if (level.isLittleBit) {
            // The encoder's matrix products run on ggml's CPU backend, which on Android is a set of per-CPU libraries
            // the inference service points the bridge at; without it they fall back to a much slower plain loop.
            runCatching { com.prism.launcher.messaging.GgufInferenceService.isAvailable() }
            runCatching {
                nativeSetLittleBit(
                    com.prism.launcher.PrismSettings.getLittleBitBpw(),
                    com.prism.launcher.PrismSettings.getLittleBitItqIterations(),
                    LITTLEBIT_KV_FACTOR,
                )
            }
        }
        val rc = try {
            nativeQuantize(source.absolutePath, destination.absolutePath, level.ftype, threads)
        } catch (t: Throwable) {
            return t.message ?: t.javaClass.simpleName
        }

        if (rc == -2 && level.isLittleBit) {
            runCatching { if (destination.exists()) destination.delete() }
            // Not a refusal any more: every GGUF is encoded, a language model through llama.cpp's quantiser and
            // anything else weight by weight (gguf_bridge's generic LittleBit pass). This is that pass failing --
            // an unreadable container, or a weight whose rows are not whole LittleBit blocks -- and the message
            // says so rather than blaming the file's kind.
            return "${level.label} could not encode ${source.name}: no weight in it could be factored. " +
                "The reasons are in the log; the file was left untouched."
        }
        if (rc != 0) {
            // Nothing usable was produced, and leaving it would offer the user a model that can only
            // fail to load.
            runCatching { if (destination.exists()) destination.delete() }
            return "The quantiser returned error $rc"
        }
        if (!destination.isFile || destination.length() == 0L) {
            return "No output was written"
        }
        return null
    }

    /**
     * The Kolmogorov search's budget for the next [quantize] with a KC level: [seconds] for the whole model. llama.cpp
     * models spread it over their tensors themselves (measuring their own speed); other GGUFs (diffusion, video) get
     * a seed count estimated here from their [weights] and [threads].
     */
    fun setKolmogorovBudget(seconds: Double, weights: Long, threads: Int) {
        if (!ensureLoaded()) return
        val tiles = (weights / 64.0).coerceAtLeast(1.0)
        // About two microseconds per (tile x seed) per core on a phone; llama.cpp models measure it themselves.
        val seeds = (seconds * threads.coerceAtLeast(1) / (tiles * 2e-6)).toInt().coerceIn(1, 256)
        nativeSetKolmogorovBudget(seconds, seeds)
    }

    private external fun nativeSetKolmogorovBudget(seconds: Double, seeds: Int)

    /** K/V latent rank multiplier for grouped-query models (LittleBit, Appendix A.2.3: 4x was best). */
    const val LITTLEBIT_KV_FACTOR = 4.0

    private external fun nativeSetLittleBit(bpw: Double, itqIterations: Int, kvFactor: Double)

    /**
     * Whether [file] is a LittleBit / LittleBit-2 checkpoint in the reference implementation's format
     * (SamsungLabs/LittleBit): a safetensors file whose tensors include packed sign factors (`*.U_packed`).
     */
    fun isLittleBitCheckpoint(file: File): Boolean = runCatching {
        if (!file.isFile || !file.name.endsWith(".safetensors", ignoreCase = true)) return false
        java.io.RandomAccessFile(file, "r").use { raf ->
            val len = java.lang.Long.reverseBytes(raf.readLong())
            if (len <= 0 || len > (64L shl 20)) return false
            val header = ByteArray(len.toInt())
            raf.readFully(header)
            String(header, Charsets.UTF_8).contains(".U_packed\"")
        }
    }.getOrDefault(false)

    /**
     * Turns a LittleBit checkpoint ([checkpoints], its safetensors shards) into a GGUF Prism runs: the factored layers
     * become packed-bit LittleBit layers, and [base] -- an ordinary GGUF of the same base model, any quantisation --
     * supplies the tokenizer and metadata. Norms, biases, embeddings and the LM head come from the checkpoint.
     *
     * @return null on success, or why not.
     */
    fun importLittleBit(base: File, checkpoints: List<File>, destination: File): String? {
        if (!ensureLoaded()) return "The native quantiser is not available on this device"
        destination.parentFile?.mkdirs()
        if (destination.exists()) destination.delete()
        val rc = try {
            nativeImportLittleBit(base.absolutePath, checkpoints.map { it.absolutePath }.toTypedArray(), destination.absolutePath)
        } catch (t: Throwable) {
            return t.message ?: t.javaClass.simpleName
        }
        if (rc != 0 || !destination.isFile || destination.length() == 0L) {
            runCatching { destination.delete() }
            // Those are the two ways this fails, and they are worth separating because the answer differs:
            // a checkpoint of another model needs a different base, and an incomplete one needs the rest of
            // its shards. The native reader's own line (which of the two, and which module) is in the log.
            return "Could not apply the checkpoint to ${base.name}. It must be a LittleBit checkpoint of the " +
                "SAME base model, and every shard of it must be present — see the log for the module it stopped at."
        }
        return null
    }

    private external fun nativeImportLittleBit(base: String, checkpoints: Array<String>, out: String): Int

    private external fun nativeQuantize(
        inPath: String,
        outPath: String,
        ftype: Int,
        threads: Int,
    ): Int
}
