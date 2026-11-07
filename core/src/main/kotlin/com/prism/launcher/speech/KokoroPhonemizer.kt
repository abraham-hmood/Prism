package com.prism.launcher.speech

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import java.io.File

/**
 * Turns English text into the IPA Kokoro expects.
 *
 * ## Why a lexicon and not rules
 *
 * English spelling does not determine pronunciation -- "read", "lead", "tear" and "wound" each have
 * two, and no rule set gets "colonel" or "choir" right. Kokoro's own reference implementation uses
 * misaki, which is a dictionary first and rules second, and this uses misaki's published lexicon for
 * exactly that reason: it is the same table the model was trained against, so the phonemes it
 * receives are the phonemes it learned.
 *
 * ## What happens to a word that is not in it
 *
 * Three fallbacks, in order, before giving up:
 *
 *  1. lowercase, since the lexicon is lowercase and "Prism" is the same word as "prism";
 *  2. a small set of regular suffixes -- plural, past, progressive, possessive -- stripped and the
 *     stem looked up, with the suffix's own phonemes appended. This is what makes a 100k-word
 *     lexicon cover far more than 100k words;
 *  3. a word written as several -- "SpaceX" (Space + X), "Starbase" (star + base) -- split at its
 *     capitals or into two dictionary words, and common prefixes and derivational suffixes
 *     (un-, re-, over-; -ness, -ment, -er, -able) taken off a known stem;
 *  4. a real acronym (all capitals, no vowel or three letters or fewer) spelled out;
 *  5. everything else -- names above all -- read by English letter-to-sound rules ([LetterToSound]),
 *     the way a person who had only ever seen the word written would say it.
 *
 * Spelling out used to be step 3 for every unknown word, so names were read letter by letter.
 *
 * Numbers never reach the dictionary as digits: [SpeechText] writes them out first -- years as years,
 * prices, percentages, ordinals and quantities as words.
 */
class KokoroPhonemizer private constructor(private val lexicon: Map<String, String>) {

    /**
     * Phonemises a sentence.
     *
     * Punctuation is kept, not stripped: Kokoro's vocabulary contains commas, full stops and
     * question marks, and they are what give a sentence its prosody. Removing them produces a flat
     * monotone reading of the right words.
     */
    fun phonemize(raw: String): String {
        // Numbers, years, money and symbols as words first: the dictionary has "nineteen", not "19".
        val text = SpeechText.normalize(raw)
        val out = StringBuilder()
        var index = 0

        while (index < text.length) {
            val ch = text[index]
            when {
                ch.isLetter() || ch == '\'' -> {
                    val start = index
                    while (index < text.length && (text[index].isLetter() || text[index] == '\'')) index++
                    out.append(wordToIpa(text.substring(start, index)))
                }

                ch.isDigit() -> {
                    val start = index
                    while (index < text.length && text[index].isDigit()) index++
                    out.append(numberToIpa(text.substring(start, index)))
                }

                ch.isWhitespace() -> {
                    if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                    index++
                }

                // Carried through as themselves; the vocabulary has them.
                ch in ",.!?;:" -> {
                    out.append(ch)
                    index++
                }

                else -> index++
            }
            if (index < text.length && out.isNotEmpty() && out.last() != ' ') {
                val next = text.getOrNull(index)
                if (next != null && (next.isLetter() || next.isDigit())) out.append(' ')
            }
        }

        return out.toString().trim()
    }

    private fun wordToIpa(raw: String): String {
        val word = raw.trim('\'')
        if (word.isEmpty()) return ""

        lexicon[word]?.let { return it }
        lexicon[word.lowercase()]?.let { return it }

        // Written as several words run together: split at the capitals ("SpaceX", "iPhone",
        // "OpenAI") and read each part.
        val camel = Regex("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])").split(word).filter { it.isNotEmpty() }
        if (camel.size > 1) return camel.joinToString(" ") { wordToIpa(it) }

        val lower = word.lowercase()
        known(lower)?.let { return it }

        // A real acronym is said letter by letter -- NBA, FBI, GPU -- but one with a vowel and more
        // than three letters is usually said as a word (NASA, NATO), so it goes to the rules.
        val capitals = word.length in 2..5 && word.all { it.isUpperCase() }
        if (capitals && (word.length <= 3 || word.none { it in "AEIOUY" })) return spell(lower)

        return LetterToSound.ipa(lower) ?: spell(lower)
    }

    /**
     * The past and plural endings as English says them after [stem]: "sounded" and "wanted" add a
     * syllable (ᵻd), "walked" and "hoped" a t; "buses" adds ᵻz and "cats" an s. Anything else keeps
     * [phonemes] as given.
     */
    private fun inflect(stem: String, phonemes: String): String {
        val last = stem.trimEnd('ˈ', 'ˌ', 'ː').lastOrNull() ?: return phonemes
        val voiceless = last in "ptkfθsʃʧ"
        return when (phonemes) {
            "d" -> when { last == 't' || last == 'd' -> "ᵻd"; voiceless -> "t"; else -> "d" }
            "z" -> when { last in "szʃʒʧʤ" -> "ᵻz"; voiceless -> "s"; else -> "z" }
            else -> phonemes
        }
    }

    /** A word the dictionary can account for through a suffix, a prefix or as two words joined. */
    private fun known(lower: String): String? {

        for ((suffix, phonemes) in SUFFIXES) {
            if (!lower.endsWith(suffix) || lower.length <= suffix.length + 1) continue
            val stem = lower.dropLast(suffix.length)
            lexicon[stem]?.let { return it + inflect(it, phonemes) }
            // "tries" -> "try", "hoped" -> "hope": the two spelling changes regular suffixes make.
            lexicon[stem.dropLast(1) + "y"]?.let { if (stem.endsWith("i")) return it + inflect(it, phonemes) }
            lexicon[stem + "e"]?.let { return it + inflect(it, phonemes) }
        }
        for ((suffix, phonemes) in DERIVED) {
            if (!lower.endsWith(suffix) || lower.length <= suffix.length + 2) continue
            val stem = lower.dropLast(suffix.length)
            (lexicon[stem] ?: lexicon[stem + "e"] ?: lexicon[stem.dropLast(1) + "y"]?.takeIf { stem.endsWith("i") })
                ?.let { return it + phonemes }
        }
        for ((prefix, phonemes) in PREFIXES) {
            if (!lower.startsWith(prefix) || lower.length <= prefix.length + 2) continue
            lexicon[lower.substring(prefix.length)]?.let { return phonemes + it.replace("ˈ", "ˌ").replaceFirst("ˌ", "ˈ") }
        }
        // Two dictionary words joined, each at least three letters: the longer first part wins,
        // so "starbase" is star + base rather than st + arbase.
        for (cut in lower.length - 3 downTo 3) {
            val head = lexicon[lower.substring(0, cut)] ?: continue
            val tail = lexicon[lower.substring(cut)] ?: continue
            return head + " " + tail.replace("ˈ", "ˌ")
        }
        return null
    }

    /** Letter names, for acronyms and for anything the lexicon and its suffix rules both missed. */
    private fun spell(word: String): String =
        word.mapNotNull { LETTERS[it] }.joinToString(" ")

    /**
     * Reads a number as digits rather than as a quantity.
     *
     * "2024" becomes two-zero-two-four, not "two thousand and twenty four". Wrong for prose and
     * right for the version numbers, ports and identifiers that dominate what Prism actually says;
     * full number expansion is a language problem of its own and is not attempted here.
     */
    private fun numberToIpa(digits: String): String =
        digits.mapNotNull { DIGITS[it] }.joinToString(" ")

    companion object {

        private const val TAG = "PrismSpeech"

        /** Regular English suffixes and the phonemes they add, longest first so "ies" beats "s". */
        private val SUFFIXES = listOf(
            "'s" to "z",
            "ing" to "ɪŋ",
            "ies" to "iz",
            "ed" to "d",
            "es" to "ɪz",
            "s" to "z",
        )

        /** Derivational suffixes on a known stem, and the phonemes they add. */
        private val DERIVED = listOf(
            "ization" to "əzˈAʃən", "ation" to "ˈAʃən", "ness" to "nəs", "ment" to "mənt", "ments" to "mənts",
            "less" to "ləs", "able" to "əbᵊl", "ible" to "əbᵊl", "ful" to "fəl", "ers" to "əɹz", "er" to "əɹ",
            "ly" to "li", "ism" to "ɪzəm", "ist" to "ɪst", "ists" to "ɪsts", "ize" to "ˌIz", "ized" to "ˌIzd",
            "ish" to "ɪʃ", "ship" to "ʃˌɪp", "hood" to "hˌʊd", "ity" to "ɪɾi",
        )

        /** Prefixes on a known word, and their phonemes. */
        private val PREFIXES = listOf(
            "under" to "ˌʌndəɹ", "over" to "ˌOvəɹ", "super" to "sˌupəɹ", "inter" to "ˌɪntəɹ", "hyper" to "hˌIpəɹ",
            "micro" to "mˌIkɹO", "multi" to "mˌʌlti", "anti" to "ˌæntI", "auto" to "ˌɔtO", "mega" to "mˌɛɡə",
            "non" to "nˌɑn", "pre" to "pɹˌi", "mis" to "mˌɪs", "sub" to "sˌʌb", "un" to "ˌʌn", "re" to "ɹˌi", "co" to "kˌO",
        )

        private val LETTERS = mapOf(
            'a' to "ˈA", 'b' to "bˈi", 'c' to "sˈi", 'd' to "dˈi", 'e' to "ˈi", 'f' to "ˈɛf",
            'g' to "ʤˈi", 'h' to "ˈAʧ", 'i' to "ˈI", 'j' to "ʤˈA", 'k' to "kˈA", 'l' to "ˈɛl",
            'm' to "ˈɛm", 'n' to "ˈɛn", 'o' to "ˈO", 'p' to "pˈi", 'q' to "kjˈu", 'r' to "ˈɑɹ",
            's' to "ˈɛs", 't' to "tˈi", 'u' to "jˈu", 'v' to "vˈi", 'w' to "dˈʌbəljˌu",
            'x' to "ˈɛks", 'y' to "wˈI", 'z' to "zˈi",
        )

        private val DIGITS = mapOf(
            '0' to "zˈiɹO", '1' to "wˈʌn", '2' to "tˈu", '3' to "θɹˈi", '4' to "fˈɔɹ",
            '5' to "fˈIv", '6' to "sˈɪks", '7' to "sˈɛvən", '8' to "ˈAt", '9' to "nˈIn",
        )

        /**
         * Loads a misaki lexicon.
         *
         * Entries are either a bare IPA string or an object keyed by part of speech; the latter is
         * flattened to whichever reading the file lists first, because choosing between "READ the
         * book" and "I have READ it" needs a tagger this does not have.
         */
        fun load(file: File): KokoroPhonemizer? = runCatching {
            val root = JSONObject(file.readText())
            val lexicon = HashMap<String, String>(root.length())

            for (word in root.keys()) {
                when (val value = root.get(word)) {
                    is String -> lexicon[word] = value
                    is JSONObject -> {
                        val keys = value.keys()
                        if (keys.hasNext()) {
                            val first = value.opt(keys.next())
                            if (first is String) lexicon[word] = first
                        }
                    }
                }
            }

            PrismPlatform.log.info(TAG, "Phoneme lexicon: ${lexicon.size} words")
            KokoroPhonemizer(lexicon)
        }.getOrElse {
            PrismPlatform.log.warn(TAG, "Could not read the phoneme lexicon: ${it.message}")
            null
        }
    }
}
