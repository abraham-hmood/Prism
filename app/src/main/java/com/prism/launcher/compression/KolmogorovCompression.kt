package com.prism.launcher.compression

import android.content.Context
import com.prism.launcher.compression.CompressionTargets.Modality
import com.prism.launcher.quant.PrismQuantizer
import com.prism.launcher.quant.QuantTarget
import com.prism.launcher.quant.QuantizationService
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Kolmogorov-complexity compression: a model's weights replaced by programs that generate them.
 *
 * ## What "the shortest program" can honestly mean
 *
 * Kolmogorov complexity -- the length of the shortest program that outputs a file -- is uncomputable:
 * no procedure can prove a program is the shortest, and trained weights behave so much like random
 * data that their shortest description is about as long as the data. What is computable is MDL: fix a
 * family of small generator programs, search it, keep the shortest member that reproduces the data
 * within the error budget. That is what this does, per 64-weight tile, in ggml (`GGML_TYPE_KC3..KC5`,
 * see `block_kc3` in ggml-common.h): the program is a searched 16-bit LFSR seed (a sign pattern), the
 * orthonormal Walsh-Hadamard transform, and a scale with 3, 4 or 5 bits per coordinate. Of 256 seeds
 * the encoder keeps the one leaving the least error, about 30 % less than a fixed rotation and half
 * the error of plain 4-bit rounding at the same length.
 *
 * ## Just-in-time synthesis
 *
 * The converted model holds only programs. A tile's weights are w = S H v (its seed's signs, the
 * Walsh-Hadamard transform, its coordinates), so its product with the activations y is
 * w.y = v.(H S y): the same program, run on the activations. ggml's CPU dot product
 * (`ggml_vec_dot_kc4_f32` in ggml-cpu/quants.c) runs it once per (activation segment, seed) and
 * reuses it for every tile with that seed, then multiplies the tile's coordinates in -- the products
 * are identical to regenerating each tile's weights, with 8-40x fewer transforms. No weight tile is
 * ever materialised. Text (llama.cpp), image and video (stable-diffusion.cpp) share that ggml.
 *
 * Measured on a PC with qwen2.5-coder 3B (from Ollama's Q4_K_M): KC4 answers match the original's in
 * substance; a KC4 matrix-vector product has 6.7 % output error (Q4_K: 7.2 %) and is about 5x slower;
 * generation ran at 1.6 tokens/s against 6.8 for the original. The GPU (OpenCL) backend has no KC
 * kernel, so KC layers run on the CPU.
 *
 * ## What it refuses
 *
 * ONNX Runtime, TFLite, MediaPipe, MNN and Prism's Kotlin networks have no hook inside their matrix
 * kernels. A "weight program" for them could only be expanded back into full weights at load, which
 * is ordinary decompression wearing a different name, so those formats are refused with that reason.
 */
object KolmogorovCompression {

    /** The searched form: per tensor, the shortest and fastest program the time limit finds within its accuracy target. */
    val DEFAULT_LEVEL = PrismQuantizer.Level.KC_AUTO

    /**
     * Starts the conversion of [target] on the phone, in [QuantizationService]: a foreground service with a progress
     * notification, so a search that takes many minutes survives leaving the page or the screen turning off, and
     * whose results are registered on the Models page under the source model's type. [seconds] is the Kolmogorov
     * search's upper time limit (ignored by the thermodynamic levels). Returns what to tell the user; throws with the
     * reason when the model has no GGUF weights a ggml runtime could synthesise inside its multiply.
     */
    fun start(
        context: Context,
        target: CompressionTargets.Target,
        level: PrismQuantizer.Level = DEFAULT_LEVEL,
        seconds: Int = 0,
        label: String = "Kolmogorov",
    ): String {
        val source = File(target.path)
        if (!source.exists()) throw IOException("The model is no longer on disk.")
        val ggufs = if (source.isFile) listOf(source).filter { it.isGguf() }
        else source.walkTopDown().filter { it.isFile && it.isGguf() }.sortedByDescending { it.length() }.toList()
        if (ggufs.isEmpty()) throw IOException(refusal(source, target.modality, label))
        if (!PrismQuantizer.isAvailable()) throw IOException("The native encoder is not available on this device.")
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        // The service runs in this process, so the limit set here is the one its encoder reads. A weight is about
        // half a byte in the GGUFs people have (Q4), so bytes x 2 estimates weights for the non-llama path.
        PrismQuantizer.setKolmogorovBudget(seconds.toDouble(), ggufs.sumOf { it.length() } * 2, threads)
        val gguf = QuantTarget.Gguf(level)
        QuantizationService.start(
            context,
            "${target.displayName} · $label",
            ggufs.map { QuantizationService.QuantJob(it, gguf, it.nameWithoutExtension) },
        )
        val limit = if (level == PrismQuantizer.Level.KC_AUTO && seconds > 0) " The search may take up to about ${seconds}s, plus a floor of a few minutes for a large model." else ""
        return "Converting ${target.displayName} ($label, ${ggufs.size} weight file${if (ggufs.size == 1) "" else "s"}) in the " +
            "background — progress is in the notification, and the result appears on the Models page under the same type " +
            "when it is done.$limit"
    }

    private fun refusal(source: File, modality: Modality, label: String): String {
        val kind = if (source.isFile) source.extension.uppercase(Locale.ROOT).ifBlank { "this" } else "this folder's"
        return "No GGUF weights here: $kind format runs on a runtime (ONNX Runtime, TFLite, MediaPipe, MNN or a " +
            "Prism Kotlin network) that cannot synthesise a weight tile inside its matrix multiply, so the " +
            "compressed weights would only be expanded back into full weights at load. " +
            (if (label == "Thermodynamic") CompressionTargets.thermodynamicGuidance(modality) else CompressionTargets.kolmogorovGuidance(modality))
    }

    private fun File.isGguf() = extension.equals("gguf", ignoreCase = true)
}
