package com.prism.launcher.podcasts

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject

/**
 * A script the user wrote, recorded as written: no text model is involved.
 *
 * Either one block of text -- lines as `Name: words`, or plain prose for a one-host show -- or, with
 * "Script split", a list of [Part]s, each a character and what they say. Three marks direct the
 * delivery across parts:
 *
 *  - `--` CUT OFF. The speaker stops dead at the mark and does not finish. The next part holding a
 *    `--words--` pair supplies the interruption, spoken by that part's character; the rest of the
 *    cut-off line is never said, and the episode carries on with the next part.
 *  - `----` INTERRUPTED, THEN CARRIES ON. The speaker stops at the mark, the next part's
 *    `----words----` is spoken, and the interrupted speaker picks up where they left off.
 *  - `**words**` TOGETHER. Spoken at the same time as the `**…**` of each following part that has
 *    one (one per character), and then each character carries on with their own lines.
 *
 * Words used as an interruption or a shared line are spoken there, and not again in their own part.
 */
data class PodcastScript(val parts: List<Part>) {

    data class Part(val speaker: String, val text: String)

    /** One thing the recorder does: a voice alone (cut off or not), or several at once. */
    sealed interface Beat
    data class Solo(val speaker: String, val text: String, val emotion: String = "", val cutOff: Boolean = false) : Beat
    data class Together(val voices: List<Solo>) : Beat

    fun toJson(): String = JSONArray().apply {
        parts.forEach { put(JSONObject().put("speaker", it.speaker).put("text", it.text)) }
    }.toString()

    val isBlank: Boolean get() = parts.all { it.text.isBlank() }

    /** What is recorded, in order, for a cast of [names]. */
    fun beats(names: List<String>): List<Beat> = Director(parts.map { it.copy(speaker = castName(it.speaker, names)) }).run()

    companion object {
        fun parse(json: String?): PodcastScript? = runCatching {
            if (json.isNullOrBlank()) return null
            val array = JSONArray(json)
            PodcastScript((0 until array.length()).map { i ->
                array.getJSONObject(i).let { Part(it.optString("speaker"), it.optString("text")) }
            }).takeIf { !it.isBlank }
        }.getOrNull()

        /**
         * One block of text as parts: each `Name: words` line starts a part for that cast member, a
         * line without a name continues the previous part, and text with no names at all is the first
         * host's.
         */
        fun fromText(text: String, names: List<String>): PodcastScript {
            val parts = ArrayList<Part>()
            val named = Regex("^\\s*([\\p{L}][\\p{L}0-9 ._'’-]{0,40}?)\\s*[:：]\\s*(.*)$")
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                val m = named.find(line)
                val who = m?.let { matchName(it.groupValues[1], names) }
                if (m != null && who != null) parts += Part(who, m.groupValues[2])
                else if (parts.isNotEmpty()) parts[parts.size - 1] = parts.last().let { it.copy(text = it.text + " " + line) }
                else parts += Part(names.firstOrNull().orEmpty(), line)
            }
            return PodcastScript(parts)
        }

        private fun castName(raw: String, names: List<String>): String =
            matchName(raw, names) ?: names.firstOrNull() ?: raw

        private fun matchName(raw: String, names: List<String>): String? {
            val candidate = raw.trim().trim('*', '"', '\'').lowercase()
            if (candidate.isEmpty()) return null
            names.firstOrNull { it.lowercase() == candidate }?.let { return it }
            return names.firstOrNull { it.lowercase().substringBefore(' ') == candidate.substringBefore(' ') }
        }
    }

    // ── Direction ───────────────────────────────────────────────────────

    private enum class Mark(val text: String) { CUT("--"), BREAK("----"), TOGETHER("**") }

    /** A run of words, or a mark. Used ones are spent: said where they were claimed. */
    private class Token(val mark: Mark?, val text: String) { var spent = false }

    private class Scripted(val speaker: String, val emotion: String, val tokens: List<Token>)

    private class Director(parts: List<Part>) {
        private val scripted = parts.map { part ->
            val (emotion, words) = feeling(part.text)
            val tokens = Regex("----|--|\\*\\*").let { marks ->
                val out = ArrayList<Token>()
                var at = 0
                marks.findAll(words).forEach { m ->
                    if (m.range.first > at) out += Token(null, words.substring(at, m.range.first))
                    out += Token(Mark.entries.first { it.text == m.value }, m.value)
                    at = m.range.last + 1
                }
                if (at < words.length) out += Token(null, words.substring(at))
                out
            }
            Scripted(part.speaker, emotion, tokens)
        }
        private val beats = ArrayList<Beat>()

        fun run(): List<Beat> {
            scripted.forEachIndexed { index, part -> perform(index, part) }
            return beats
        }

        private fun perform(index: Int, part: Scripted) {
            val buffer = StringBuilder()
            fun flush(cut: Boolean) {
                val words = PodcastProducer.clean(buffer.toString())
                buffer.setLength(0)
                if (words.isNotBlank()) beats += Solo(part.speaker, words, part.emotion, cut)
                else if (cut) (beats.lastOrNull() as? Solo)?.takeIf { it.speaker == part.speaker }?.let {
                    beats[beats.size - 1] = it.copy(cutOff = true)
                }
            }
            var i = 0
            val tokens = part.tokens
            while (i < tokens.size) {
                val token = tokens[i]
                if (token.spent) { i++; continue }
                token.spent = true
                when (token.mark) {
                    null -> buffer.append(token.text)
                    Mark.CUT -> {
                        flush(cut = true)
                        claim(index, Mark.CUT)?.let { beats += it }
                        tokens.forEach { it.spent = true }
                        return
                    }
                    Mark.BREAK -> {
                        flush(cut = true)
                        claim(index, Mark.BREAK)?.let { beats += it }
                    }
                    Mark.TOGETHER -> {
                        val close = (i + 1 until tokens.size).firstOrNull { tokens[it].mark == Mark.TOGETHER && !tokens[it].spent }
                        if (close == null) { i++; continue }
                        flush(cut = false)
                        val mine = PodcastProducer.clean((i + 1 until close).filter { tokens[it].mark == null }.joinToString("") { tokens[it].text })
                        (i + 1..close).forEach { tokens[it].spent = true }
                        val group = ArrayList<Solo>()
                        if (mine.isNotBlank()) group += Solo(part.speaker, mine, part.emotion)
                        for (j in index + 1 until scripted.size) {
                            if (group.any { it.speaker == scripted[j].speaker }) continue
                            val other = take(scripted[j], Mark.TOGETHER) ?: break
                            group += other
                        }
                        when (group.size) {
                            0 -> {}
                            1 -> beats += group[0]
                            else -> beats += Together(group)
                        }
                        i = close
                    }
                }
                i++
            }
            flush(cut = false)
        }

        /** The first unspent `<mark>words<mark>` in a part after [index], spoken as an interruption. */
        private fun claim(index: Int, mark: Mark): Solo? {
            for (j in index + 1 until scripted.size) take(scripted[j], mark)?.let { return it }
            return null
        }

        private fun take(part: Scripted, mark: Mark): Solo? {
            val t = part.tokens
            for (a in t.indices) {
                if (t[a].spent || t[a].mark != mark) continue
                val b = (a + 1 until t.size).firstOrNull { t[it].mark != null } ?: return null
                if (t[b].mark != mark || t[b].spent) continue
                val words = PodcastProducer.clean((a + 1 until b).joinToString("") { t[it].text })
                (a..b).forEach { t[it].spent = true }
                return Solo(part.speaker, words, part.emotion).takeIf { words.isNotBlank() }
            }
            return null
        }

        /** An emotion indicator at the start of a part, and the part without it. */
        private fun feeling(text: String): Pair<String, String> {
            val m = Regex("^\\s*[\\[(]([A-Za-z][A-Za-z ]{1,28})[\\])]\\s*").find(text) ?: return "" to text
            val emotion = com.prism.launcher.speech.EmotionSteering.find(m.groupValues[1]) ?: return "" to text
            return emotion.id to text.substring(m.range.last + 1)
        }
    }
}
