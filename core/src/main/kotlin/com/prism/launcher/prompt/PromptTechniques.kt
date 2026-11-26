package com.prism.launcher.prompt

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln

/**
 * Ways to make prompt processing (prefill) cheaper, offered under Compression & MoE on the Models page.
 *
 * Four act on the ENGINE (gguf_bridge / llama.cpp): reuse already-processed prompt state, process in bigger batches,
 * skip some layers' feed-forward blocks while prefilling, and attend sparsely to long prompts. Five act on the TEXT
 * before the model sees it -- only on long prompts (over [MIN_CHARS]) and never on the final paragraph, which is
 * where the instruction is: a precise request ("reply with only the number") is exactly what lossy compression breaks
 * first, so it is left alone.
 */
enum class PromptTechnique(val id: String, val title: String, val summary: String, val engine: Boolean) {
    CACHE_STATE("cache-state", "Cache prompt state",
        "Reuse the model's state for prompt text it has already processed (kept across sessions on disk).", true),
    BIG_BATCH("big-batch", "Bigger batches, better kernels",
        "Process the prompt 2048 tokens at a time; Kolmogorov and thermodynamic weights build each tile once per batch.", true),
    LAYER_SKIP("layer-skip", "Speculative prefill / layer skipping",
        "While processing a prompt, skip every fourth layer's feed-forward block. Faster, slightly lossy.", true),
    SPARSE_ATTENTION("sparse-attention", "Sparse attention for long prompts",
        "Attend to the last 512 positions plus the first 4 (sinks). Matters only for long prompts; lossy.", true),
    TOKEN_PRUNING("token-pruning", "Token pruning",
        "Drop filler words (articles, hedges, intensifiers) from long context; numbers, names and code are kept.", false),
    SUMMARIZATION("summarization", "Summarization",
        "Replace long context with its most central sentences (extractive, about a third of them).", false),
    RETRIEVAL("retrieval", "Retrieval instead of stuffing",
        "Keep only the context passages most relevant to the question (BM25 ranking).", false),
    DEDUPLICATION("dedup", "Deduplication and template trimming",
        "Remove repeated lines and sentences, boilerplate rules and markup, extra blank space.", false),
    TOKENIZER_REWRITE("tokenizer-rewrite", "Tokenizer-aware rewriting",
        "Normalise text that costs extra tokens: curly quotes, special dashes, invisible characters, runs of spaces.", false);

    companion object {
        fun fromId(id: String): PromptTechnique? = entries.firstOrNull { it.id == id }
    }
}

object PromptCompressor {

    const val MIN_CHARS = 600

    /** The engine settings [techniques] ask for: batch size, FFN skip interval, attention window, sinks. */
    data class EngineOptions(val cache: Boolean, val batch: Int, val ffnSkipEvery: Int, val attnWindow: Int, val attnSinks: Int)

    fun engineOptions(techniques: Set<PromptTechnique>) = EngineOptions(
        cache = PromptTechnique.CACHE_STATE in techniques,
        batch = if (PromptTechnique.BIG_BATCH in techniques) 2048 else 0,
        ffnSkipEvery = if (PromptTechnique.LAYER_SKIP in techniques) 4 else 0,
        attnWindow = if (PromptTechnique.SPARSE_ATTENTION in techniques) 512 else 0,
        attnSinks = 4,
    )

    /**
     * Applies the text techniques in [techniques] to [prompt]. The last paragraph (the instruction) is never touched,
     * nor is a prompt shorter than [MIN_CHARS]. Order: normalise, deduplicate, select (retrieval, then summary), prune.
     */
    fun compress(prompt: String, techniques: Set<PromptTechnique>): String {
        val text = techniques.filterNot { it.engine }
        if (text.isEmpty() || prompt.length < MIN_CHARS) return prompt
        val cut = prompt.trimEnd().lastIndexOf("\n\n")
        if (cut <= 0) return prompt
        var context = prompt.substring(0, cut)
        val question = prompt.substring(cut).trim()
        if (PromptTechnique.TOKENIZER_REWRITE in techniques) context = rewrite(context)
        if (PromptTechnique.DEDUPLICATION in techniques) context = dedupe(context)
        if (PromptTechnique.RETRIEVAL in techniques) context = retrieve(context, question, keep = 3)
        if (PromptTechnique.SUMMARIZATION in techniques) context = summarize(context, question, ratio = 0.35)
        if (PromptTechnique.TOKEN_PRUNING in techniques) context = prune(context)
        return context.trim() + "\n\n" + question
    }

    // ── Tokenizer-aware rewriting ──────────────────────────────────────────────────────────────────

    fun rewrite(s: String): String {
        var t = Normalizer.normalize(s, Normalizer.Form.NFKC)
        t = t.replace(Regex("[‘’‛′]"), "'").replace(Regex("[“”‟″]"), "\"")
            .replace(Regex("[–—−]"), "-").replace("…", "...")
            .replace(Regex("[​-‍﻿­]"), "").replace(' ', ' ')
        t = t.replace(Regex("[ \t]+"), " ").replace(Regex(" *\n *"), "\n").replace(Regex("\n{3,}"), "\n\n")
        return t
    }

    // ── Deduplication and template trimming ────────────────────────────────────────────────────────

    fun dedupe(s: String): String {
        val seenLines = HashSet<String>()
        val seenSentences = HashSet<String>()
        val out = StringBuilder()
        for (raw in s.lines()) {
            var line = raw.replace(Regex("<[^>]{1,40}>"), "").trimEnd()
            if (line.isNotBlank() && line.trim().all { !it.isLetterOrDigit() }) continue   // rules: ----, ====, ***
            val key = norm(line)
            if (key.isNotEmpty() && !seenLines.add(key)) continue
            // Repeated sentences inside otherwise different lines.
            line = sentences(line).filter { sn -> val k = norm(sn); k.length < 12 || seenSentences.add(k) }.joinToString(" ")
            if (line.isBlank() && out.endsWith("\n\n")) continue
            out.append(line).append('\n')
        }
        return out.toString().replace(Regex("\n{3,}"), "\n\n")
    }

    // ── Retrieval instead of stuffing (BM25 over passages) ─────────────────────────────────────────

    fun retrieve(context: String, question: String, keep: Int): String {
        val passages = passages(context)
        if (passages.size <= keep) return context
        val docs = passages.map { words(it) }
        val q = words(question).toSet().filter { it !in STOP }
        val avg = docs.map { it.size }.average().coerceAtLeast(1.0)
        val df = HashMap<String, Int>()
        docs.forEach { d -> d.toSet().forEach { df[it] = (df[it] ?: 0) + 1 } }
        val n = docs.size.toDouble()
        val scores = docs.map { d ->
            val tf = d.groupingBy { it }.eachCount()
            q.sumOf { w ->
                val f = (tf[w] ?: 0).toDouble()
                if (f == 0.0) 0.0 else {
                    val idf = ln(1 + (n - (df[w] ?: 0) + 0.5) / ((df[w] ?: 0) + 0.5))
                    idf * f * 2.2 / (f + 1.2 * (0.25 + 0.75 * d.size / avg))
                }
            }
        }
        val best = scores.indices.sortedByDescending { scores[it] }.take(keep).sorted()
        return best.joinToString("\n\n") { passages[it] }
    }

    // ── Summarization (extractive: central sentences, the question's words weighted up) ────────────

    fun summarize(context: String, question: String, ratio: Double): String {
        // Repeats first: boilerplate that occurs over and over would otherwise look "central".
        val seen = HashSet<String>()
        val sents = sentences(context.replace('\n', ' ')).filter { seen.add(norm(it)) }
        if (sents.size < 4) return context
        val bags = sents.map { words(it).filter { w -> w !in STOP } }
        val df = HashMap<String, Int>()
        bags.forEach { b -> b.toSet().forEach { df[it] = (df[it] ?: 0) + 1 } }
        val n = sents.size.toDouble()
        val q = words(question).filter { it !in STOP }.toSet()
        // TF-IDF: words specific to a sentence say more than words every sentence shares; the question's words count most.
        val scores = bags.map { b ->
            if (b.isEmpty()) 0.0 else b.sumOf { w -> ln(1 + n / (df[w] ?: 1)) * (if (w in q) 4.0 else 1.0) } / kotlin.math.sqrt(b.size.toDouble())
        }
        val keep = (sents.size * ratio).toInt().coerceAtLeast(2)
        val chosen = scores.indices.sortedByDescending { scores[it] }.take(keep).sorted()
        return chosen.joinToString(" ") { sents[it] }
    }

    // ── Token pruning ──────────────────────────────────────────────────────────────────────────────

    fun prune(s: String): String = s.lines().joinToString("\n") { line ->
        // Code and data lines are kept whole: pruning them changes their meaning.
        if (line.contains(Regex("[{}();=<>\\[\\]]")) || line.trimStart().startsWith("    ")) line
        else line.split(' ').filter { w ->
            val k = w.lowercase(Locale.ROOT).trim { !it.isLetterOrDigit() }
            k.isEmpty() || k !in FILLER
        }.joinToString(" ")
    }

    // ── Helpers ────────────────────────────────────────────────────────────────────────────────────

    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()
    private fun words(s: String) = Regex("[a-z0-9]+").findAll(s.lowercase(Locale.ROOT)).map { it.value }.toList()
    private fun sentences(s: String) = s.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
    private fun passages(s: String): List<String> {
        val paras = s.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
        // Long single paragraphs are split into runs of about four sentences.
        return paras.flatMap { p -> val ss = sentences(p); if (ss.size <= 6) listOf(p) else ss.chunked(4).map { it.joinToString(" ") } }
    }

    private val STOP = setOf("the", "a", "an", "of", "to", "in", "and", "or", "is", "are", "was", "were", "what", "who", "which",
        "when", "how", "did", "does", "do", "for", "on", "at", "by", "with", "it", "its", "this", "that", "be", "as", "according",
        "document", "answer", "reply", "only", "one", "word", "number")
    private val FILLER = setOf("the", "a", "an", "very", "really", "basically", "actually", "just", "quite", "rather", "somewhat",
        "simply", "literally", "certainly", "definitely", "perhaps", "indeed", "however", "furthermore", "moreover", "also",
        "that", "which", "so", "then")
}
