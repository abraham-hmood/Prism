package com.prism.launcher.speech.engines

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import java.io.File
import java.text.Normalizer

/**
 * A Hugging Face `tokenizer.json` with a Unigram model -- T5's SentencePiece vocabulary, which
 * MusicGen and Stable Audio Open condition on.
 *
 * Text is NFKC-normalised (what T5's precompiled charsmap amounts to for ordinary text), split on
 * whitespace with `▁` in front of each word, and each word segmented by Viterbi over the pieces'
 * log-probabilities. [encode] appends `</s>` when the tokenizer's post-processor does.
 */
class UnigramTokenizer private constructor(json: JSONObject) {

    private val pieces = HashMap<String, Int>()
    private val scores: FloatArray
    private val maxLength: Int
    private val unk: Int
    private val eos: Int?

    init {
        val model = json.getJSONObject("model")
        val vocab = model.getJSONArray("vocab")
        scores = FloatArray(vocab.length())
        var longest = 1
        for (i in 0 until vocab.length()) {
            val entry = vocab.get(i) as JSONArray
            val piece = entry.getString(0)
            pieces.putIfAbsent(piece, i)
            scores[i] = entry.getDouble(1).toFloat()
            longest = maxOf(longest, piece.length)
        }
        maxLength = longest
        unk = model.optInt("unk_id", 2)
        val post = json.opt("post_processor")?.toString().orEmpty()
        eos = if (post.contains("</s>")) pieces["</s>"] ?: 1 else null
    }

    fun encode(text: String, addEos: Boolean = true): IntArray {
        val out = ArrayList<Int>()
        val normal = Normalizer.normalize(text, Normalizer.Form.NFKC)
        for (word in normal.split(Regex("\\s+")).filter { it.isNotEmpty() }) out += segment("▁$word")
        if (addEos) eos?.let { out += it }
        return out.toIntArray()
    }

    /** Best-scoring segmentation of [word]; an uncovered character is the unknown piece. */
    private fun segment(word: String): List<Int> {
        val n = word.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }.also { it[0] = 0f }
        val from = IntArray(n + 1) { -1 }
        val id = IntArray(n + 1) { unk }
        for (start in 0 until n) {
            if (best[start] == Float.NEGATIVE_INFINITY) continue
            var matched = false
            for (len in 1..minOf(maxLength, n - start)) {
                val p = pieces[word.substring(start, start + len)] ?: continue
                matched = true
                val s = best[start] + scores[p]
                if (s > best[start + len]) { best[start + len] = s; from[start + len] = start; id[start + len] = p }
            }
            if (!matched) {
                val s = best[start] - 10f
                if (s > best[start + 1]) { best[start + 1] = s; from[start + 1] = start; id[start + 1] = unk }
            }
        }
        val out = ArrayList<Int>()
        var at = n
        while (at > 0) {
            val f = from[at].takeIf { it >= 0 } ?: (at - 1)
            out += id[at]
            at = f
        }
        out.reverse()
        // Runs of unknown pieces collapse to one, as SentencePiece does.
        return out.filterIndexed { i, t -> !(t == unk && i > 0 && out[i - 1] == unk) }
    }

    companion object {
        fun load(file: File): UnigramTokenizer = UnigramTokenizer(JSONObject(file.readText()))
    }
}
