package com.prism.launcher.speech.engines

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import java.io.File
import java.text.Normalizer

/**
 * A Hugging Face `tokenizer.json` BPE tokenizer, in the two forms the speech models use:
 *
 * - byte-level (GPT-2 style: Qwen's, Llama 3's): an optional NFC normaliser, Split / Digits
 *   pre-tokenizer steps then the byte-to-character mapping, BPE merges by rank, `ignore_merges`;
 * - character-level (Chatterbox's): string or regex Replace normalisers, no pre-tokenizer or the
 *   Whitespace one, merges over characters, `[UNK]` for anything outside the vocabulary.
 *
 * [encode] treats its text as plain text; [encodeWithSpecial] picks out added tokens ("<|im_start|>",
 * "[laugh]") wherever they are written, as `tokenizers` does by default.
 */
class HfTokenizer private constructor(json: JSONObject) {

    private val vocab = HashMap<String, Int>()
    private val ranks = HashMap<String, Int>()
    private val added = HashMap<String, Int>()
    /**
     * Where added tokens are written. Built on first use: an alternation of every added token is
     * fine for a few hundred, but OuteTTS and Orpheus add thousands (audio codes, custom tokens), so
     * those are found by their shape -- `<|...|>` or `[...]` -- and kept when they are added tokens.
     */
    private val addedPattern: Regex? by lazy {
        when {
            added.isEmpty() -> null
            added.size > 200 -> Regex("<\\|[^<>|\\s]{1,64}\\|>|<[a-z_]{2,24}>|\\[[^\\[\\]\\s]{1,32}]")
            else -> Regex(added.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) })
        }
    }
    private val byteLevel: Boolean
    private val ignoreMerges: Boolean
    private val byteFallback: Boolean
    private val nfc: Boolean
    private val replacements = ArrayList<Pair<Regex, String>>()
    private val steps = ArrayList<(String) -> List<String>>()
    private val unk: Int?
    private val cache = HashMap<String, IntArray>()

    init {
        val model = json.getJSONObject("model")
        val v = model.getJSONObject("vocab")
        v.keys().forEach { vocab[it] = v.getInt(it) }
        val merges = model.getJSONArray("merges")
        for (i in 0 until merges.length()) {
            val m = merges.get(i)
            val (a, b) = if (m is JSONArray) m.getString(0) to m.getString(1) else (m as String).let { s -> s.substringBefore(' ') to s.substringAfter(' ') }
            ranks[a + "\u0000" + b] = i
        }
        val addedTokens = json.optJSONArray("added_tokens") ?: JSONArray()
        for (i in 0 until addedTokens.length()) addedTokens.getJSONObject(i).let { added[it.getString("content")] = it.getInt("id") }
        ignoreMerges = model.optBoolean("ignore_merges", false)
        byteFallback = model.optBoolean("byte_fallback", false)
        unk = model.optString("unk_token", "").takeIf { it.isNotEmpty() }?.let { vocab[it] ?: added[it] }

        val normalizer = json.opt("normalizer") as? JSONObject
        val normalizers = if (normalizer?.optString("type") == "Sequence") normalizer.getJSONArray("normalizers").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        else listOfNotNull(normalizer)
        nfc = normalizers.any { it.optString("type") == "NFC" }
        normalizers.filter { it.optString("type") == "Replace" }.forEach { n ->
            val pattern = n.getJSONObject("pattern")
            val regex = if (pattern.has("Regex")) Regex(pattern.getString("Regex")) else Regex(Regex.escape(pattern.getString("String")))
            replacements += regex to n.optString("content")
        }

        val pre = json.opt("pre_tokenizer") as? JSONObject
        val configured = if (pre?.optString("type") == "Sequence") pre.getJSONArray("pretokenizers").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        else listOfNotNull(pre)
        byteLevel = configured.any { it.optString("type") == "ByteLevel" }
        for (step in configured) {
            when (step.optString("type")) {
                "Split" -> {
                    val pattern = step.getJSONObject("pattern")
                    val regex = if (pattern.has("Regex")) Regex(pattern.getString("Regex")) else Regex(Regex.escape(pattern.getString("String")))
                    val split: (String) -> List<String> = if (step.optBoolean("invert")) { s -> regex.findAll(s).map { it.value }.filter { it.isNotEmpty() }.toList() }
                    else { s -> isolated(regex, s) }
                    steps.add(split)
                }
                "Digits" -> steps += { s -> isolated(Regex("\\p{N}"), s) }
                "ByteLevel" -> if (step.optBoolean("use_regex", false)) steps += { s -> isolated(GPT2, s) }
                "Whitespace" -> steps += { s -> Regex("[\\p{L}\\p{M}\\p{Nd}_]+|[^\\p{L}\\p{M}\\p{Nd}_\\s]+").findAll(s).map { it.value }.toList() }
            }
        }
    }

    fun id(content: String): Int = added[content] ?: vocab[content] ?: error("Unknown token $content")
    fun idOrNull(content: String): Int? = added[content] ?: vocab[content]
    val addedTokens: Map<String, Int> get() = added

    fun encode(text: String): IntArray {
        var t = if (nfc) Normalizer.normalize(text, Normalizer.Form.NFC) else text
        replacements.forEach { (regex, to) -> t = regex.replace(t, Regex.escapeReplacement(to)) }
        var pieces = listOf(t)
        for (step in steps) pieces = pieces.flatMap(step)
        val out = ArrayList<Int>()
        for (piece in pieces) {
            if (piece.isEmpty()) continue
            out.addAll(encodePiece(if (byteLevel) toByteChars(piece) else piece).asList())
        }
        return out.toIntArray()
    }

    /** [text] with added tokens recognised wherever they appear. */
    fun encodeWithSpecial(text: String): IntArray {
        val pattern = addedPattern ?: return encode(text)
        val out = ArrayList<Int>()
        var at = 0
        for (m in pattern.findAll(text)) {
            val id = added[m.value] ?: continue
            if (m.range.first > at) out.addAll(encode(text.substring(at, m.range.first)).asList())
            out += id
            at = m.range.last + 1
        }
        if (at < text.length) out.addAll(encode(text.substring(at)).asList())
        return out.toIntArray()
    }

    private fun encodePiece(piece: String): IntArray {
        cache[piece]?.let { return it }
        val whole = if (ignoreMerges) vocab[piece] else null
        val ids = if (whole != null) intArrayOf(whole) else merge(piece)
        if (cache.size > 20_000) cache.clear()
        cache[piece] = ids
        return ids
    }

    private fun merge(piece: String): IntArray {
        var symbols = ArrayList<String>()
        var i = 0
        while (i < piece.length) {
            val cp = piece.codePointAt(i)
            symbols += String(Character.toChars(cp))
            i += Character.charCount(cp)
        }
        while (symbols.size > 1) {
            var best = -1
            var bestRank = Int.MAX_VALUE
            for (j in 0 until symbols.size - 1) {
                val rank = ranks[symbols[j] + "\u0000" + symbols[j + 1]] ?: continue
                if (rank < bestRank) { bestRank = rank; best = j }
            }
            if (best < 0) break
            val a = symbols[best]
            val b = symbols[best + 1]
            val merged = ArrayList<String>(symbols.size)
            var j = 0
            while (j < symbols.size) {
                if (j < symbols.size - 1 && symbols[j] == a && symbols[j + 1] == b) { merged += a + b; j += 2 } else { merged += symbols[j]; j++ }
            }
            symbols = merged
        }
        // BYTE FALLBACK (Gemma, Llama): a symbol with no piece of its own is spelled as its UTF-8
        // bytes, `<0x41>`, rather than lost to the unknown token.
        if (byteFallback) {
            val out = ArrayList<Int>()
            for (s in symbols) {
                val known = vocab[s] ?: added[s]
                if (known != null) { out += known; continue }
                for (b in s.toByteArray(Charsets.UTF_8)) out += vocab["<0x%02X>".format(b.toInt() and 0xFF)] ?: unk ?: continue
            }
            return out.toIntArray()
        }
        return symbols.mapNotNull { vocab[it] ?: added[it] ?: unk }.toIntArray()
    }

    companion object {
        private val GPT2 = Regex("'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+")

        private val BYTE_TO_CHAR: CharArray = run {
            val table = CharArray(256)
            val printable = (0x21..0x7E) + (0xA1..0xAC) + (0xAE..0xFF)
            val isPrintable = BooleanArray(256)
            printable.forEach { table[it] = it.toChar(); isPrintable[it] = true }
            var shifted = 0
            for (b in 0 until 256) if (!isPrintable[b]) table[b] = (256 + shifted++).toChar()
            table
        }

        private fun toByteChars(text: String): String {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = StringBuilder(bytes.size)
            for (b in bytes) out.append(BYTE_TO_CHAR[b.toInt() and 0xFF])
            return out.toString()
        }

        private fun isolated(regex: Regex, s: String): List<String> {
            val out = ArrayList<String>()
            var at = 0
            for (m in regex.findAll(s)) {
                if (m.value.isEmpty()) continue
                if (m.range.first > at) out += s.substring(at, m.range.first)
                out += m.value
                at = m.range.last + 1
            }
            if (at < s.length) out += s.substring(at)
            return out
        }

        fun load(file: File): HfTokenizer = HfTokenizer(JSONObject(file.readText()))
    }
}
