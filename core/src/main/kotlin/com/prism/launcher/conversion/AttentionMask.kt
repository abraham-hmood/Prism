package com.prism.launcher.conversion

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Compiles a forced attention-window choice into an actual mask tensor.
 *
 * A plan would be a JSON object naming the mechanism. This produces the bytes the attention layer
 * needs: one byte per query/key pair, 1 when the pair is visible and 0 when it is masked. The
 * universal window and full-attention interval are applied here, and every mechanism-specific
 * input is read and changes the mask rather than being echoed into a report.
 *
 * The mask is compiled for [seq] tokens. That is the model's current conversion context, not a
 * claim about every future sequence; the writer records the length in the tensor's shape.
 */
internal object AttentionMask {

    fun compile(
        mechanism: String,
        inputs: Map<String, String>,
        layer: Int,
        seq: Int,
        causal: Boolean,
    ): ByteArray {
        val n = seq.coerceAtLeast(2)
        val window = inputInt(inputs, "window_tokens", 512).coerceIn(1, n)
        val sink = inputInt(inputs, "sink_tokens", 4).coerceIn(0, n)
        val out = ByteArray(n * n)
        fun allow(i: Int, j: Int) {
            if (j in 0 until n) out[i * n + j] = 1
        }
        fun local(i: Int, w: Int) {
            if (causal) {
                val from = max(0, i - w + 1)
                for (j in from..i) allow(i, j)
            } else {
                val from = max(0, i - w / 2)
                val to = min(n - 1, i + w / 2)
                for (j in from..to) allow(i, j)
            }
        }
        fun sinks(i: Int) {
            for (j in 0 until min(sink, n)) allow(i, j)
        }
        fun all() {
            for (i in 0 until n) for (j in 0 until n) out[i * n + j] = 1
        }
        fun blockSparse(block: Int, topK: Int, sinkBlocks: Int) {
            val b = block.coerceIn(1, n)
            val blocks = (n + b - 1) / b
            for (i in 0 until n) {
                val qb = i / b
                val candidates = (0 until blocks).filter { kb ->
                    if (causal) kb <= qb else true
                }.sortedBy { kb -> abs(kb - qb) }
                val keep = candidates.take(topK.coerceIn(1, blocks)).toHashSet()
                for (j in 0 until n) {
                    val kb = j / b
                    if (kb in keep || (sinkBlocks > 0 && kb < sinkBlocks)) allow(i, j)
                }
            }
        }
        fun shifted(windowSize: Int, shift: Int) {
            val w = windowSize.coerceIn(2, n)
            for (i in 0 until n) {
                val base = ((i + shift) / w) * w - shift
                for (j in 0 until n) {
                    if (j in base until base + w) allow(i, j)
                    if (causal && j > i) out[i * n + j] = 0
                }
            }
        }
        fun regions(size: Int, overlap: Int) {
            val r = size.coerceIn(1, n)
            for (i in 0 until n) {
                for (j in 0 until n) {
                    val same = i / r == j / r
                    val near = abs(i - j) <= overlap
                    if (same || near) allow(i, j)
                }
            }
        }

        /** Deterministic sparse calibration columns: more samples means a denser mask. */
        fun calibrationColumns(samples: Int) {
            val stride = (n / samples.coerceAtLeast(1)).coerceAtLeast(1)
            for (i in 0 until n) {
                for (j in 0 until n step stride) {
                    if (!causal || j <= i) allow(i, j)
                }
            }
        }

        /** A cached residual refreshes every [steps] queries; zero disables the refresh. */
        fun refreshRows(steps: Int) {
            if (steps <= 0) return
            val stride = steps.coerceAtMost(n)
            for (i in 0 until n step stride) {
                for (j in 0 until n) {
                    if (!causal || j <= i) allow(i, j)
                }
            }
        }

        when (mechanism.lowercase(Locale.ROOT)) {
            "sliding-tile" -> {
                val tile = inputInt(inputs, "tile_size", 8)
                val stride = inputInt(inputs, "tile_stride", 4)
                val reach = max(1, stride / max(1, tile))
                for (i in 0 until n) {
                    val ti = i / max(1, tile)
                    for (j in 0 until n) {
                        if (abs(ti - j / max(1, tile)) <= reach) allow(i, j)
                    }
                    sinks(i)
                }
            }
            "ditfastattn" -> {
                val threshold = inputFloat(inputs, "sparsity_threshold", 0.05f)
                val kept = (n * (1f - threshold)).roundToInt().coerceAtLeast(1)
                localWindow(n, kept, causal, out, n)
                calibrationColumns(inputInt(inputs, "calibration_samples", 1))
                refreshRows(inputInt(inputs, "residual_cache_steps", 0))
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "ab-attention", "bsa", "joint-sparse" -> {
                blockSparse(
                    block = inputInt(inputs, "block_size", 64),
                    topK = inputInt(inputs, "top_k_blocks", 8),
                    sinkBlocks = inputInt(inputs, "sink_blocks", 0),
                )
            }
            "svoo" -> {
                val ratio = inputFloat(inputs, "sparsity_ratio", 0.5f).coerceIn(0f, 0.95f)
                val w = (n * (1f - ratio)).roundToInt().coerceAtLeast(1)
                localWindow(n, w, causal, out, n)
                val clusters = inputInt(inputs, "cluster_count", 1)
                blockSparse(
                    block = (n / clusters.coerceAtLeast(1)).coerceAtLeast(1),
                    topK = 1,
                    sinkBlocks = 0,
                )
                calibrationColumns(inputInt(inputs, "calibration_samples", 1))
            }
            "calibatt" -> {
                val threshold = inputFloat(inputs, "sparsity_threshold", 0.05f)
                val w = (n * (1f - threshold)).roundToInt().coerceAtLeast(1)
                localWindow(n, w, causal, out, n)
                calibrationColumns(inputInt(inputs, "calibration_samples", 1))
                sinks(i = 0, sink = inputInt(inputs, "sink_tokens", 4), n = n, out = out)
            }
            "freeswim" -> {
                val scale = inputFloat(inputs, "local_scale", 1f).coerceIn(0.1f, 4f)
                val w = (window * scale).roundToInt().coerceIn(1, n)
                localWindow(n, w, causal = false, out, n)
                refreshRows(inputInt(inputs, "cache_steps", 0))
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "plain-sw-sinks" -> {
                localWindow(n, window, causal, out, n)
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "mixture-spans" -> {
                val spans = inputText(inputs, "span_rules", "0.25,0.5,1.0")
                    .split(',').mapNotNull { it.trim().toFloatOrNull() }
                val span = spans.maxOrNull()?.coerceIn(0.05f, 1f) ?: 0.5f
                val density = inputFloat(inputs, "density_target", 0.5f).coerceIn(0.05f, 1f)
                val w = (n * span * (0.5f + density)).roundToInt().coerceAtLeast(1)
                localWindow(n, w, causal, out, n)
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "swa-adaptation" -> {
                val pattern = inputText(inputs, "adaptation_layers", "")
                val density = inputFloat(inputs, "density_target", 0.5f).coerceIn(0.05f, 1f)
                val calibration = inputInt(inputs, "calibration_samples", 1)
                val calibrated = (density + calibration * 0.01f).coerceIn(0.05f, 1f)
                if (pattern.isBlank() || layerInPattern(pattern, layer)) {
                    localWindow(n, max(1, (window * calibrated).roundToInt()), causal, out, n)
                } else {
                    all()
                }
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "shifted-window", "swin" -> {
                shifted(window, inputInt(inputs, "shift_tokens", 4))
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "diagonal-vertical" -> {
                val d = inputInt(inputs, "diagonal_stride", 2).coerceAtLeast(1)
                val v = inputInt(inputs, "vertical_stride", 2).coerceAtLeast(1)
                for (i in 0 until n) {
                    for (j in 0 until n) {
                        if ((i - j) % d == 0 || j % v == 0) allow(i, j)
                        if (causal && j > i) out[i * n + j] = 0
                    }
                }
            }
            "early-attentive" -> {
                val warmup = inputInt(inputs, "warmup_steps", 2)
                if (layer < warmup) {
                    all()
                } else {
                    val threshold = inputFloat(inputs, "sparsity_threshold", 0.05f)
                        .coerceIn(0f, 1f)
                    val w = max(
                        inputInt(inputs, "min_window", 1),
                        (n * (1f - threshold)).roundToInt(),
                    ).coerceAtLeast(1)
                    localWindow(n, w, causal, out, n)
                }
            }
            "gaussian" -> {
                val radius = (inputInt(inputs, "kernel_radius", 2) +
                    inputFloat(inputs, "sigma", 1f).roundToInt() * 2).coerceAtLeast(1)
                localWindow(n, radius * 2 + 1, causal, out, n)
                if (inputFloat(inputs, "residual_weight", 0.1f) > 0.25f) {
                    for (i in 0 until n) {
                        for (j in 0 until n) {
                            if (j % 4 == 0 && (!causal || j <= i)) allow(i, j)
                        }
                    }
                }
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "windowed-sink" -> {
                localWindow(n, window, causal, out, n)
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "causal-sw" -> {
                localWindow(n, window, causal = true, out, n)
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "wand" -> {
                val steps = inputInt(inputs, "distill_steps", 100).coerceAtLeast(1)
                val temperature = inputFloat(inputs, "temperature", 2f).coerceAtLeast(0.1f)
                // The teacher checkpoint is read by the engine and passed in as a scale; a teacher
                // with wider attention weights therefore produces a wider student window.
                val teacherScale = inputFloat(inputs, "teacher_scale", 1f).coerceIn(0.5f, 2f)
                val scale = (temperature / (1f + steps / 100f)).coerceIn(0.5f, 2f) * teacherScale
                localWindow(n, (window * scale).roundToInt().coerceIn(1, n), causal, out, n)
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "depth-structured" -> {
                val scales = inputText(inputs, "window_scales", "1,2,4")
                    .split(',').mapNotNull { it.trim().toFloatOrNull() }
                val scale = scales.getOrNull(layer % max(1, scales.size)) ?: 1f
                localWindow(n, (window * scale).roundToInt().coerceIn(1, n), causal, out, n)
                refreshRows(inputInt(inputs, "recurrent_steps", 0))
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            "deformable-local" -> {
                val neighbours = inputInt(inputs, "neighbors", 8).coerceAtLeast(1)
                val radius = inputInt(inputs, "offset_radius", 2).coerceAtLeast(0)
                localWindow(n, max(neighbours, radius * 2 + 1), causal, out, n)
            }
            "region-partition" -> {
                regions(inputInt(inputs, "region_size", 64), inputInt(inputs, "overlap_tokens", 0))
            }
            "pseudo-shift" -> {
                val shift = inputInt(inputs, "shift_tokens", 4)
                val blend = inputFloat(inputs, "blend_ratio", 0.5f).coerceIn(0f, 1f)
                shifted(window, shift)
                // The approximate variant blends the shifted grid with an unshifted local window.
                localWindow(n, max(1, (window * (1f - blend)).roundToInt()), causal, out, n)
                sinks(i = 0, sink = sink, n = n, out = out)
            }
            else -> {
                // A mechanism this compiler does not know must not silently become full attention.
                throw IllegalArgumentException("No mask compiler for attention mechanism '$mechanism'")
            }
        }
        return out
    }

    private fun localWindow(seq: Int, window: Int, causal: Boolean, out: ByteArray, n: Int) {
        val w = window.coerceIn(1, n)
        for (i in 0 until n) {
            if (causal) {
                val from = max(0, i - w + 1)
                for (j in from..i) out[i * n + j] = 1
            } else {
                val from = max(0, i - w / 2)
                val to = min(n - 1, i + w / 2)
                for (j in from..to) out[i * n + j] = 1
            }
        }
    }

    private fun sinks(i: Int, sink: Int, n: Int, out: ByteArray) {
        if (sink <= 0) return
        for (query in 0 until n) {
            for (j in 0 until min(sink, n)) out[query * n + j] = 1
        }
    }

    private fun layerInPattern(pattern: String, layer: Int): Boolean {
        pattern.split(',').map { it.trim() }.forEach { part ->
            if (part.isEmpty()) return@forEach
            val range = part.split('-')
            if (range.size == 2) {
                val a = range[0].toIntOrNull() ?: return@forEach
                val b = range[1].toIntOrNull() ?: return@forEach
                if (layer in a..b) return true
            } else {
                if (part.toIntOrNull() == layer) return true
            }
        }
        return false
    }

    private fun inputInt(inputs: Map<String, String>, key: String, default: Int): Int =
        inputs[key]?.trim()?.toIntOrNull() ?: default

    private fun inputFloat(inputs: Map<String, String>, key: String, default: Float): Float =
        inputs[key]?.trim()?.toFloatOrNull() ?: default

    private fun inputText(inputs: Map<String, String>, key: String, default: String): String =
        inputs[key]?.trim()?.takeIf { it.isNotEmpty() } ?: default
}
