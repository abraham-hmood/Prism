package com.prism.launcher.prompt

import com.prism.launcher.messaging.GgufInferenceService
import java.io.File

/**
 * Measures prompt-processing configurations on one GGUF model -- the Models page smoke test's half of the PC test
 * matrix (kctest's suite mode), with the same prompts, the same text techniques and the same scoring.
 *
 * Four numbers per configuration:
 * - peak resident memory while it ran (sampled from /proc/self/status; 0 where there is no /proc),
 * - prompt-processing time per ORIGINAL prompt token, so a technique that shrinks the prompt gets credit for it,
 * - generation speed in tokens per second,
 * - quality: the mean of [PromptSuite.score] -- what percent of each response fits its prompt.
 */
object PromptBench {

    class Row(
        val name: String,
        val techniques: Set<PromptTechnique>,
        val peakRamMb: Double,
        val promptMsPerToken: Double,
        val tokensPerSecond: Double,
        val quality: Double,
        val ok: Boolean,
    ) {
        val combination: Boolean get() = techniques.size > 1
    }

    /** The phone's subset of the suite: short precise prompts plus the long report asked three ways (cache reuse). */
    val PHONE_PROMPTS = listOf("arithmetic", "capital", "colors", "report-year", "report-designer", "report-reservoir")

    /** Techniques that carry over well together on the PC matrix: lossless ones plus retrieval. */
    val LOSSLESS = setOf(PromptTechnique.CACHE_STATE, PromptTechnique.BIG_BATCH, PromptTechnique.DEDUPLICATION, PromptTechnique.TOKENIZER_REWRITE)

    /** No technique, each technique alone, the user's selection (if it is a combination) and two reference combinations. */
    fun configs(selected: Set<PromptTechnique>): LinkedHashMap<String, Set<PromptTechnique>> = LinkedHashMap<String, Set<PromptTechnique>>().apply {
        put("none", emptySet())
        PromptTechnique.entries.forEach { put(it.title, setOf(it)) }
        if (selected.size > 1) put("Your selection", selected)
        put("Lossless combination", LOSSLESS)
        put("Lossless + retrieval", LOSSLESS + PromptTechnique.RETRIEVAL)
    }

    fun run(
        modelPath: String,
        configs: Map<String, Set<PromptTechnique>>,
        promptIds: List<String> = PHONE_PROMPTS,
        onStage: (String) -> Unit = {},
    ): List<Row> {
        val prompts = promptIds.mapNotNull { id -> PromptSuite.prompts.firstOrNull { it.id == id } }
        val originalTokens = HashMap<String, Int>()
        val rows = ArrayList<Row>()
        try {
            configs.entries.forEachIndexed { ci, (name, set) ->
                onStage("Prompt processing ${ci + 1}/${configs.size}: $name")
                val sampler = RssSampler().also { it.start() }
                var promptMs = 0.0; var origTokens = 0; var genMs = 0.0; var generated = 0; var quality = 0.0; var ok = true
                prompts.forEachIndexed { pi, p ->
                    val text = PromptCompressor.compress(p.text, set)
                    // A fresh state at each configuration's start: the previous configuration's prefill ran with
                    // different engine settings (layer skipping, sparse attention), so its cached state is not this one's.
                    val keep = PromptTechnique.CACHE_STATE in set && pi > 0
                    val b = GgufInferenceService.benchmark(modelPath, text, p.maxTokens, keep, set)
                    if (b == null || b.text.startsWith("Error:")) { ok = false; return@forEachIndexed }
                    if (set.isEmpty()) originalTokens[p.id] = b.promptTokens
                    promptMs += b.promptMillis
                    origTokens += originalTokens[p.id] ?: b.promptTokens
                    genMs += b.genMillis; generated += b.generated
                    quality += PromptSuite.score(p.id, b.text)
                }
                sampler.finish()
                rows += Row(
                    name, set, sampler.peakKb / 1024.0,
                    if (origTokens > 0) promptMs / origTokens else 0.0,
                    if (genMs > 0) generated * 1000.0 / genMs else 0.0,
                    if (prompts.isEmpty()) 0.0 else quality / prompts.size,
                    ok,
                )
            }
        } finally {
            // Leave the engine as the user configured it, not as the last configuration measured.
            GgufInferenceService.applyPromptOptions(GgufInferenceService.promptTechniques(modelPath))
            GgufInferenceService.unload(modelPath)
        }
        return rows
    }

    /** The winners per metric, among [rows] that ran. */
    class Winners(val lowestRam: Row?, val highestQuality: Row?, val fastestPrompt: Row?, val fastestGeneration: Row?)

    fun winners(rows: List<Row>): Winners {
        val ok = rows.filter { it.ok }
        return Winners(
            ok.filter { it.peakRamMb > 0 }.minByOrNull { it.peakRamMb },
            ok.maxByOrNull { it.quality },
            ok.minByOrNull { it.promptMsPerToken },
            ok.maxByOrNull { it.tokensPerSecond },
        )
    }

    /**
     * The configuration to recommend: the fastest prompt processing whose quality is within 5 points of no
     * technique at all. Speed bought with wrong answers is not a win.
     */
    fun recommended(rows: List<Row>): Row? {
        val ok = rows.filter { it.ok }
        val floor = (ok.firstOrNull { it.techniques.isEmpty() }?.quality ?: return null) - 5.0
        return ok.filter { it.quality >= floor }.minByOrNull { it.promptMsPerToken }
    }

    fun format(rows: List<Row>): List<String> {
        val w = winners(rows)
        fun mark(r: Row) = buildString {
            if (r === w.lowestRam) append(" ★RAM")
            if (r === w.highestQuality) append(" ★quality")
            if (r === w.fastestPrompt) append(" ★prompt")
            if (r === w.fastestGeneration) append(" ★tok/s")
        }
        return rows.map { r ->
            if (!r.ok) "${r.name}: did not run"
            else "%s: %.0f MB · %.1f ms/prompt token · %.1f tok/s · %.0f%% quality%s".format(
                r.name, r.peakRamMb, r.promptMsPerToken, r.tokensPerSecond, r.quality, mark(r))
        }
    }

    /** Samples VmRSS every 100 ms on a daemon thread and keeps the peak. */
    private class RssSampler : Thread("prism-prompt-bench-rss") {
        @Volatile private var running = true
        @Volatile var peakKb = 0L
        init { isDaemon = true }
        override fun run() {
            while (running) {
                peakKb = maxOf(peakKb, rssKb())
                try { sleep(100) } catch (_: InterruptedException) { return }
            }
        }
        fun finish() { running = false; interrupt(); join(500); peakKb = maxOf(peakKb, rssKb()) }
    }

    private fun rssKb(): Long = runCatching {
        File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("VmRSS:") }?.filter { it.isDigit() }?.toLong() ?: 0L
        }
    }.getOrDefault(0L)
}
