package com.prism.core

import com.prism.core.json.JSONObject
import com.prism.launcher.prompt.PromptBench
import com.prism.launcher.prompt.PromptCompressor
import com.prism.launcher.prompt.PromptSuite
import com.prism.launcher.prompt.PromptTechnique
import com.prism.launcher.prompt.PromptTechnique.BIG_BATCH
import com.prism.launcher.prompt.PromptTechnique.CACHE_STATE
import com.prism.launcher.prompt.PromptTechnique.DEDUPLICATION
import com.prism.launcher.prompt.PromptTechnique.LAYER_SKIP
import com.prism.launcher.prompt.PromptTechnique.RETRIEVAL
import com.prism.launcher.prompt.PromptTechnique.SPARSE_ATTENTION
import com.prism.launcher.prompt.PromptTechnique.SUMMARIZATION
import com.prism.launcher.prompt.PromptTechnique.TOKENIZER_REWRITE
import com.prism.launcher.prompt.PromptTechnique.TOKEN_PRUNING
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The prompt-processing techniques' text side, and the PC test matrix's two ends: exporting each configuration's
 * prompts for kctest (PRISM_PROMPT_EXPORT=dir) and scoring the responses it wrote (PRISM_PROMPT_SCORE=dir), with the
 * same code the phone's smoke test uses.
 */
class PromptTechniquesTest {

    companion object {
        /** The configurations the matrix runs: none, each technique alone, and combinations. */
        val CONFIGS: Map<String, Set<PromptTechnique>> = LinkedHashMap<String, Set<PromptTechnique>>().apply {
            put("none", emptySet())
            PromptTechnique.entries.forEach { put(it.id, setOf(it)) }
            put("combo-lossless", setOf(CACHE_STATE, BIG_BATCH, DEDUPLICATION, TOKENIZER_REWRITE))
            put("combo-lossless-retrieval", setOf(CACHE_STATE, BIG_BATCH, RETRIEVAL, DEDUPLICATION, TOKENIZER_REWRITE))
            put("combo-engine", setOf(CACHE_STATE, BIG_BATCH, LAYER_SKIP, SPARSE_ATTENTION))
            put("combo-text", setOf(TOKEN_PRUNING, SUMMARIZATION, RETRIEVAL, DEDUPLICATION, TOKENIZER_REWRITE))
            put("combo-cache-summary", setOf(CACHE_STATE, BIG_BATCH, SUMMARIZATION, DEDUPLICATION))
            put("combo-everything", PromptTechnique.entries.toSet())
        }
    }

    @Test
    fun `short instructions are never rewritten`() {
        val p = PromptSuite.prompts.first { it.id == "arithmetic" }.text
        assertEquals(p, PromptCompressor.compress(p, PromptTechnique.entries.toSet()))
    }

    @Test
    fun `the question survives every text technique, and the answer's facts survive retrieval and summary`() {
        val p = PromptSuite.prompts.first { it.id == "report-year" }.text
        PromptTechnique.entries.filterNot { it.engine }.forEach { t ->
            val c = PromptCompressor.compress(p, setOf(t))
            assertTrue(c.endsWith("Answer with the year only."), "$t kept the question")
            assertTrue(c.length <= p.length, "$t did not grow the prompt")
        }
        listOf(RETRIEVAL, SUMMARIZATION).forEach { t ->
            val c = PromptCompressor.compress(p, setOf(t))
            assertTrue("1987" in c && "Harlow" in c, "$t kept the bridge passage: $c")
            assertTrue(c.length < p.length * 0.6, "$t shrank the context (${c.length} of ${p.length})")
        }
        val d = PromptCompressor.compress(p, setOf(DEDUPLICATION))
        assertTrue(d.split("provisional").size - 1 == 1, "repeated boilerplate removed")
    }

    @Test
    fun `scoring rewards fitting answers and penalises form`() {
        assertEquals(100, PromptSuite.score("arithmetic", "391"))
        assertEquals(50, PromptSuite.score("arithmetic", "17 times 23 is 391."))
        assertEquals(100, PromptSuite.score("colors", "Red\nYellow\nBlue"))
        assertTrue(PromptSuite.score("colors", "Red\nBlue\nGreen") < 70)
        assertEquals(100, PromptSuite.score("capital", "<think>hmm</think>Canberra"))
    }

    @Test
    fun `the recommendation is the fastest prefill that keeps quality, and each metric has its winner`() {
        val none = PromptBench.Row("none", emptySet(), 900.0, 40.0, 6.0, 90.0, true)
        val skip = PromptBench.Row("skip", setOf(LAYER_SKIP), 900.0, 25.0, 6.0, 60.0, true)
        val retr = PromptBench.Row("retrieval", setOf(RETRIEVAL), 880.0, 15.0, 6.2, 88.0, true)
        val broken = PromptBench.Row("broken", setOf(SUMMARIZATION), 0.0, 0.0, 0.0, 0.0, false)
        val rows = listOf(none, skip, retr, broken)
        assertEquals(retr, PromptBench.recommended(rows))
        val w = PromptBench.winners(rows)
        assertEquals(retr, w.lowestRam); assertEquals(none, w.highestQuality)
        assertEquals(retr, w.fastestPrompt); assertEquals(retr, w.fastestGeneration)
        assertTrue(PromptBench.format(rows)[2].contains("★prompt"))
        assertTrue(PromptBench.format(rows)[3].endsWith("did not run"))
    }

    /** Writes each configuration's prompts (compressed) and the originals, for kctest's suite mode. */
    @Test
    fun `export the matrix's prompts`() {
        val dir = System.getenv("PRISM_PROMPT_EXPORT")?.let { File(it) } ?: return
        dir.mkdirs()
        fun write(f: File, texts: List<Pair<Int, String>>) = f.writeText(texts.joinToString("") { (n, t) -> "MAXTOK $n\n$t\n<<<END>>>\n" })
        write(File(dir, "originals.txt"), PromptSuite.prompts.map { it.maxTokens to it.text })
        val manifest = StringBuilder()
        for ((name, set) in CONFIGS) {
            write(File(dir, "prompts_$name.txt"), PromptSuite.prompts.map { it.maxTokens to PromptCompressor.compress(it.text, set) })
            val e = PromptCompressor.engineOptions(set)
            manifest.append("$name|${if (e.cache) 1 else 0}|${e.batch}|${e.ffnSkipEvery}|${e.attnWindow}|${e.attnSinks}\n")
        }
        File(dir, "configs.txt").writeText(manifest.toString())
    }

    /** Scores every responses file kctest wrote (resp_<model>_<compression>_<config>.jsonl) into scores.tsv. */
    @Test
    fun `score the matrix's responses`() {
        val dir = System.getenv("PRISM_PROMPT_SCORE")?.let { File(it) } ?: return
        val out = StringBuilder("run\tprompt\tscore\n")
        dir.listFiles { f -> f.name.startsWith("resp_") && f.name.endsWith(".jsonl") }!!.sortedBy { it.name }.forEach { f ->
            f.readLines().filter { it.isNotBlank() }.forEach { line ->
                val o = JSONObject(line)
                val id = PromptSuite.prompts[o.getInt("prompt")].id
                out.append(f.name.removePrefix("resp_").removeSuffix(".jsonl")).append('\t').append(id).append('\t')
                    .append(PromptSuite.score(id, o.getString("text"))).append('\n')
            }
        }
        File(dir, "scores.tsv").writeText(out.toString())
    }
}
