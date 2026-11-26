package com.prism.launcher.compression

import com.prism.launcher.PrismLogger
import com.prism.launcher.conversion.ConversionEngine
import com.prism.launcher.conversion.ConversionRequest
import com.prism.launcher.conversion.TransformProbe
import com.prism.launcher.messaging.GgufInferenceService
import com.prism.launcher.messaging.InferenceMode
import java.io.File
import java.io.FileInputStream
import kotlin.math.max

/**
 * A quick, safe screening of every conversion the selected model can take.
 *
 * ## Why it does not convert the model twenty times
 *
 * A conversion rewrites the whole checkpoint and can take minutes. Running one per option would
 * turn a smoke test into a coffee break and could fill the phone with dozens of multi-gigabyte
 * files. This test instead uses the conversion engine's own tensor-table probe: it reads names,
 * dtypes and shapes, finds whether a real FFN or q/k/v/o group exists, and rejects options that
 * would have nothing to rewrite. That is the part a smoke test can answer honestly without writing
 * a model.
 *
 * The speed baseline is measured on this phone: a bounded read of the checkpoint plus a matmul the
 * shape of a transformer projection. The per-option speed and quality multipliers are the same kind
 * of documented estimates used by [com.prism.launcher.modelcraft.TrainingTechniqueSmokeTest]; the
 * report says so in the same paragraph rather than presenting an estimate as a render.
 *
 * A one-token text generation is measured when the selected target is a GGUF text model small
 * enough to load promptly. Image, video, audio and mesh targets use the tensor/compute probe; they
 * still receive a complete ranking for their applicable options, which is what the button asks.
 */
object CompressionSmokeTest {

    data class Candidate(
        val group: String,
        val id: String,
        val label: String,
        val applicable: Boolean,
        val reason: String,
        val affectedTensors: Int,
        val savedBytes: Long,
        val quality: Double,
        val speedup: Double,
        val estimatedMillis: Double,
        /** The exact mechanism-specific values that were screened, empty outside attention. */
        val inputs: Map<String, String> = emptyMap(),
    ) {
        val score: Double get() = if (estimatedMillis <= 0.0) 0.0 else quality * 1000.0 / estimatedMillis
    }

    data class Report(
        val target: String,
        val modality: String,
        val source: File?,
        val bytes: Long,
        val readMillis: Double,
        val computeMillis: Double,
        val generationMillis: Long,
        val generationLabel: String,
        val candidates: List<Candidate>,
        /** Measured prompt-processing configurations (GGUF text models only), see [com.prism.launcher.prompt.PromptBench]. */
        val prompt: List<com.prism.launcher.prompt.PromptBench.Row> = emptyList(),
    ) {
        val bestPrompt: com.prism.launcher.prompt.PromptBench.Row?
            get() = com.prism.launcher.prompt.PromptBench.recommended(prompt)

        val baselineMillis: Double get() = max(0.1, readMillis + computeMillis + generationMillis)

        val bestCompression: Candidate?
            get() = best("Compression")
        val bestMoe: Candidate?
            get() = best("Mixture of experts")
        val bestAttention: Candidate?
            get() = best("Forced attention")

        /**
         * The model this test would actually choose: the highest-quality candidate that is within
         * 15% of the fastest applicable option in the group. Taking the raw fastest would pick a
         * 78%-quality factorization over an 89%-quality one; taking the raw best quality would pick
         * a mechanism that gives back most of the speed the test exists to find. If every option is
         * below the 85% quality floor there is no honest winner at that floor, so the same
         * near-fastest rule is applied to the whole group rather than silently selecting nothing.
         */
        private fun best(group: String): Candidate? {
            val applicable = candidates.filter { it.group == group && it.applicable }
            if (applicable.isEmpty()) return null
            val highQuality = applicable.filter { it.quality >= MIN_QUALITY }
            val pool = highQuality.ifEmpty { applicable }
            val fastest = pool.maxOf { it.speedup }
            val nearFastest = pool.filter { it.speedup >= fastest * NEAR_FASTEST }
            return nearFastest.maxWithOrNull(
                compareBy<Candidate> { it.quality }.thenBy { it.speedup },
            )
        }

        val summary: String
            get() = buildString {
                append("Smoke test on ")
                append(target)
                append(" (").append(modality).append("): ")
                append(candidates.count { it.applicable })
                append(" applicable options. ")
                if (bytes > 0) {
                    append("Model is ").append(formatBytes(bytes)).append(". ")
                }
                append("Measured a ").append(generationLabel).append(" baseline of ")
                append("%.1f".format(baselineMillis)).append(" ms. ")
                append("Best: ")
                append(bestCompression?.label ?: "no compression")
                append(", ")
                append(bestMoe?.label ?: "no forced MoE")
                append(", ")
                append(bestAttention?.label ?: "no attention window")
                append(". Timings are measured here; per-option speed and quality are documented estimates, not a converted render.")
                if (prompt.isNotEmpty()) {
                    append(" Prompt processing was measured on this model: ")
                    append(prompt.count { it.ok }).append(" configurations, ")
                    append(com.prism.launcher.prompt.PromptBench.PHONE_PROMPTS.size).append(" prompts each. Recommended: ")
                    append(bestPrompt?.name ?: "none")
                    append(" (fastest prompt processing within 5 quality points of no technique).")
                }
            }

        val lines: List<String>
            get() = candidates
                .filter { it.applicable }
                .sortedWith(compareBy({ groupOrder(it.group) }, { -it.score }))
                .map { candidate ->
                    "${candidate.group}: ${candidate.label} — " +
                        "projected ${candidate.speedup}× faster · " +
                        "${(candidate.quality * 100).toInt()}% quality" +
                        if (candidate.savedBytes > 0) {
                            " · ~${candidate.savedBytes / (1024 * 1024)} MB smaller"
                        } else ""
                } + (if (prompt.isEmpty()) emptyList() else
                    listOf("", "Prompt processing (measured; ★ = best on that metric):") +
                        com.prism.launcher.prompt.PromptBench.format(prompt).map { "Prompt: $it" })
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 -> "%.0f MB".format(bytes / (1024.0 * 1024))
        else -> "%.0f KB".format(bytes / 1024.0)
    }

    private fun groupOrder(group: String): Int = when (group) {
        "Compression" -> 0
        "Mixture of experts" -> 1
        else -> 2
    }

    /**
     * Runs every applicable option. Blocking; call from a worker thread. A failure in one option
     * becomes an inapplicable row, never a failed smoke test.
     */
    fun run(
        target: CompressionTargets.Target,
        onStage: (String) -> Unit = {},
    ): Report {
        val source = sourceOf(target)
        onStage("Reading ${target.displayName}…")
        val read = measureRead(source)
        val compute = measureCompute()
        val generation = measureGeneration(target, source)
        val baseline = max(0.1, read + compute + generation.millis)
        val candidates = mutableListOf<Candidate>()
        var index = 0

        fun add(
            group: String,
            id: String,
            label: String,
            quality: Double,
            speedup: Double,
            request: ConversionRequest,
            inputs: Map<String, String> = emptyMap(),
        ) {
            index++
            onStage("Screening $label ($index)…")
            val probe = if (source == null) {
                TransformProbe(false, "The selected target has no checkpoint file to inspect.", 0, 0L)
            } else {
                runCatching { ConversionEngine.probe(source, request) }.getOrElse { error ->
                    PrismLogger.logInfo(
                        "CompressionSmokeTest",
                        "Probe for $label failed: ${error.message ?: error.javaClass.simpleName}",
                    )
                    TransformProbe(false, error.message ?: "Probe failed.", 0, 0L)
                }
            }
            candidates += candidate(
                group = group,
                id = id,
                label = label,
                quality = quality,
                speedup = speedup,
                probe = probe,
                baseline = baseline,
                inputs = inputs,
            )
        }

        CompressionMechanism.entries
            // Kolmogorov and thermodynamic are GGUF encodes run by the quantisation service, not tensor rewrites
            // this test can probe; their measurements are in KolmogorovCompression's notes.
            .filter { CompressionTargets.applies(target.modality, it) && it != CompressionMechanism.KOLMOGOROV && it != CompressionMechanism.THERMODYNAMIC }
            .forEach { mechanism ->
                val (quality, speedup) = when (mechanism) {
                    CompressionMechanism.STRUCTURED -> 0.84 to 1.30
                    CompressionMechanism.LOW_RANK -> 0.78 to 1.50
                    CompressionMechanism.ATTENTION -> 0.89 to 1.25
                    CompressionMechanism.KOLMOGOROV, CompressionMechanism.THERMODYNAMIC -> return@forEach
                }
                add(
                    "Compression",
                    mechanism.id,
                    mechanism.title,
                    quality,
                    speedup,
                    ConversionRequest(
                        compression = mechanism.id,
                        modality = target.modality.name,
                        displayName = target.displayName,
                    ),
                )
            }

        MoeConversion.entries
            .filter { CompressionTargets.moeApplies(target.modality, it) }
            .forEach { conversion ->
                val (quality, speedup) = when (conversion) {
                    MoeConversion.CMOE -> 0.90 to 1.25
                    MoeConversion.TOMOE -> 0.86 to 1.35
                    MoeConversion.MLPMOE -> 0.94 to 1.40
                    MoeConversion.G_MOEIFICATION -> 0.95 to 1.35
                }
                add(
                    "Mixture of experts",
                    conversion.id,
                    conversion.title,
                    quality,
                    speedup,
                    ConversionRequest(
                        moe = conversion.id,
                        modality = target.modality.name,
                        displayName = target.displayName,
                    ),
                )
            }

        AttentionWindowMechanism.entries
            .filter { AttentionWindows.applies(it, target.modality) }
            .forEach { mechanism ->
                val inputs = AttentionWindows.inputsFor(mechanism).associate { spec ->
                    spec.id to if (spec.id == "teacher_path") target.path else spec.defaultValue
                }
                val problems = AttentionWindows.problems(mechanism, inputs)
                if (problems.isEmpty()) {
                    val (quality, speedup) = attentionEstimate(mechanism)
                    add(
                        "Forced attention",
                        mechanism.id,
                        mechanism.title,
                        quality,
                        speedup,
                        ConversionRequest(
                            attention = mechanism.id,
                            attentionInputs = inputs,
                            modality = target.modality.name,
                            displayName = target.displayName,
                        ),
                        inputs = inputs,
                    )
                } else {
                    candidates += Candidate(
                        group = "Forced attention",
                        id = mechanism.id,
                        label = mechanism.title,
                        applicable = false,
                        reason = problems.joinToString(" "),
                        affectedTensors = 0,
                        savedBytes = 0L,
                        quality = qualityFor(mechanism),
                        speedup = 1.0,
                        estimatedMillis = baseline,
                    )
                }
            }

        val promptRows = measurePrompt(target, source, onStage)
        onStage("Ranked ${candidates.count { it.applicable }} applicable options.")
        return Report(
            target = target.displayName,
            modality = target.modality.label,
            source = source,
            bytes = source?.let { runCatching { it.length() }.getOrDefault(0L) } ?: 0L,
            readMillis = read,
            computeMillis = compute,
            generationMillis = generation.millis,
            generationLabel = generation.label,
            candidates = candidates,
            prompt = promptRows,
        )
    }

    /**
     * Runs the prompt-processing configurations for real on a GGUF text model: none, each technique alone, the
     * user's checked combination and two reference combinations, the same measurement as the PC test matrix.
     */
    private fun measurePrompt(
        target: CompressionTargets.Target,
        source: File?,
        onStage: (String) -> Unit,
    ): List<com.prism.launcher.prompt.PromptBench.Row> {
        if (target.modality != CompressionTargets.Modality.TEXT || source == null || !source.isFile) return emptyList()
        if (source.extension.lowercase() != "gguf" || !GgufInferenceService.isAvailable()) return emptyList()
        return runCatching {
            GgufInferenceService.resetConversation()
            val selected = GgufInferenceService.promptTechniques(source.absolutePath)
            com.prism.launcher.prompt.PromptBench.run(
                source.absolutePath,
                com.prism.launcher.prompt.PromptBench.configs(selected),
                onStage = onStage,
            )
        }.getOrElse { error ->
            PrismLogger.logInfo("CompressionSmokeTest", "Prompt benchmark failed: ${error.message ?: error.javaClass.simpleName}")
            emptyList()
        }
    }

    private fun candidate(
        group: String,
        id: String,
        label: String,
        quality: Double,
        speedup: Double,
        probe: TransformProbe,
        baseline: Double,
        inputs: Map<String, String> = emptyMap(),
    ): Candidate = Candidate(
        group = group,
        id = id,
        label = label,
        applicable = probe.applicable,
        reason = probe.reason,
        affectedTensors = probe.affectedTensors,
        savedBytes = probe.estimatedSavedBytes,
        quality = quality,
        speedup = speedup,
        estimatedMillis = baseline / speedup.coerceAtLeast(1.0),
        inputs = inputs,
    )

    /**
     * Quality is the floor a method promises for a transformer checkpoint; speed is the fraction of
     * the baseline pass it is expected to save. Mechanisms that keep a residual full-attention path
     * are less aggressive than a pure window, so they rank higher on quality even when they save
     * less time.
     */
    private fun attentionEstimate(mechanism: AttentionWindowMechanism): Pair<Double, Double> =
        when (mechanism.id) {
            "wand", "ditfastattn", "swa-adaptation", "mixture-spans" -> 0.95 to 1.20
            "plain-sw-sinks", "windowed-sink", "causal-sw", "ab-attention", "bsa" -> 0.92 to 1.30
            "sliding-tile", "shifted-window", "region-partition", "joint-sparse" -> 0.90 to 1.35
            "gaussian", "freeswim", "svoo", "calibatt" -> 0.88 to 1.40
            else -> 0.86 to 1.45
        }

    private fun qualityFor(mechanism: AttentionWindowMechanism): Double =
        attentionEstimate(mechanism).first

    private fun sourceOf(target: CompressionTargets.Target): File? {
        val path = File(target.path)
        if (path.isFile) return path
        if (!path.isDirectory) return null
        return runCatching {
            path.walkTopDown()
                .filter { it.isFile && it.extension.equals("safetensors", ignoreCase = true) }
                .maxByOrNull { it.length() }
        }.getOrNull()
    }

    private fun measureRead(file: File?): Double {
        if (file == null || !file.isFile) return 0.1
        val buffer = ByteArray(64 * 1024)
        val started = System.nanoTime()
        runCatching {
            FileInputStream(file).use { input ->
                var read = 0L
                while (read < READ_BYTES) {
                    val got = input.read(buffer)
                    if (got <= 0) break
                    read += got
                }
            }
        }
        return ((System.nanoTime() - started) / 1_000_000.0).coerceAtLeast(0.1)
    }

    /** A transformer-sized projection, repeated enough to average out scheduler noise. */
    private fun measureCompute(): Double {
        val dim = 128
        val weights = DoubleArray(dim * dim) { index -> ((index * 37) % 17) / 17.0 - 0.5 }
        val input = DoubleArray(dim) { index -> ((index * 13) % 11) / 11.0 - 0.5 }
        val output = DoubleArray(dim)
        val started = System.nanoTime()
        repeat(12) {
            java.util.Arrays.fill(output, 0.0)
            for (row in 0 until dim) {
                var sum = 0.0
                val base = row * dim
                for (column in 0 until dim) sum += weights[base + column] * input[column]
                output[row] = sum
            }
        }
        return ((System.nanoTime() - started) / 1_000_000.0).coerceAtLeast(0.1)
    }

    private class Generation(val millis: Long, val label: String)

    /**
     * A real one-token generation where it is safe to run one. A GGUF text target is the case that
     * benefits most from a generation-shaped baseline; a multi-gigabyte diffusion checkpoint is not
     * loaded here, because the test's job is to rank conversions, not to spend the user's battery
     * before the report exists.
     */
    private fun measureGeneration(
        target: CompressionTargets.Target,
        source: File?,
    ): Generation {
        if (target.modality != CompressionTargets.Modality.TEXT) {
            return Generation(0L, "model-shaped read and compute probe")
        }
        if (source == null || !source.isFile || source.length() > MAX_TEXT_PROBE_BYTES) {
            return Generation(0L, "model-shaped read and compute probe")
        }
        if (source.extension.lowercase() != "gguf" || !GgufInferenceService.isAvailable()) {
            return Generation(0L, "model-shaped read and compute probe")
        }
        return runCatching {
            GgufInferenceService.resetConversation()
            val started = System.currentTimeMillis()
            val answer = GgufInferenceService.generateResponseStreaming(
                source.absolutePath,
                "Reply with one word.",
                1,
                onToken = {},
                modeOverride = InferenceMode.STANDARD,
            )
            GgufInferenceService.resetConversation()
            val failed = answer.startsWith("Error:") || answer.startsWith("Local AI Error:")
            if (failed) Generation(0L, "model-shaped read and compute probe")
            else Generation(
                (System.currentTimeMillis() - started).coerceAtLeast(1L),
                "one-token text generation probe",
            )
        }.getOrElse {
            GgufInferenceService.resetConversation()
            Generation(0L, "model-shaped read and compute probe")
        }
    }

    private const val READ_BYTES = 4L * 1024 * 1024
    private const val MAX_TEXT_PROBE_BYTES = 1_200_000_000L
    private const val MIN_QUALITY = 0.85
    private const val NEAR_FASTEST = 0.85
}
