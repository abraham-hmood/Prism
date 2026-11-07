package com.prism.launcher.speech

/**
 * English letter-to-sound rules, for words the pronunciation dictionary does not have.
 *
 * ## Why this exists
 *
 * Kokoro's own pipeline (misaki) falls back to espeak for a word it has never seen. Prism has no
 * espeak, so an unknown name -- a person, a company, a place -- used to be spelled out letter by
 * letter: "Bezos" became B-E-Z-O-S. These are the Naval Research Laboratory rules (Elovitz, Johnson,
 * McHugh and Shore, 1976), the classic rule set every rule-based English synthesiser since has grown
 * from: each rule rewrites a run of letters to phonemes when the letters around it match, tried in
 * order, first match wins. They are not a dictionary and will not get "colonel" right -- but they
 * read a name the way a person who had only seen it written would, which is what a listener expects.
 *
 * Output is misaki's IPA, the phoneme set Kokoro was trained on, with primary stress on the first
 * full vowel (the second, after an unstressed prefix such as be-, de-, re- or con-).
 */
object LetterToSound {

    private data class Rule(val left: String, val match: String, val right: String, val phonemes: List<String>)

    /** Each line: left|MATCH|right|PHONEMES. Contexts use the NRL symbols (see [matches]). */
    private val SOURCE = """
        |A| |AX
        ' '|ARE| |AA R
        ' '|AR|O|AX R
        |AR|#|EH R
        ^|AS|#|EY S
        |A|WA|AX
        |AW||AO
        ' :'|ANY||EH N IY
        |A|^+#|EY
        #:|ALLY||AX L IY
        ' '|AL|#|AX L
        |AGAIN||AX G EH N
        #:|AG|E|IH JH
        |A|^+:#|AE
        ' :'|A|^+ |EY
        |A|^%|EY
        ' '|ARR||AX R
        |ARR||AE R
        ' :'|AR| |AA R
        |AR| |ER
        |AR||AA R
        |AIR||EH R
        |AI||EY
        |AY||EY
        |AU||AO
        #:|AL| |AX L
        #:|ALS| |AX L Z
        |ALK||AO K
        |AL|^|AO L
        ' :'|ABLE||EY B AX L
        |ABLE||AX B AX L
        |ANG|+|EY N JH
        |A||AE
        ' '|BE|^#|B IH
        |BEING||B IY IH NG
        ' '|BOTH| |B OW TH
        ' '|BUS|#|B IH Z
        |BUIL||B IH L
        |B||B
        ' '|CH|^|K
        ^E|CH||K
        |CH||CH
        ' S'|CI|#|S AY
        |CI|A|SH
        |CI|O|SH
        |CI|EN|SH
        |C|+|S
        |CK||K
        |COM|%|K AH M
        |C||K
        #:|DED| |D IH D
        .E|D| |D
        #:^E|D| |T
        ' '|DE|^#|D IH
        ' '|DO| |D UW
        ' '|DOES||D AH Z
        ' '|DOING||D UW IH NG
        ' '|DOW||D AW
        |DU|A|JH UW
        |D||D
        #:|E| |
        ' :^'|E| |
        ' :'|E| |IY
        #|ED| |D
        #:|E|D |
        |EV|ER|EH V
        |E|^%|IY
        |ERI|#|IY R IY
        |ERI||EH R IH
        #:|ER|#|ER
        |ER|#|EH R
        |ER||ER
        ' '|EVEN||IY V EH N
        #:|E|W|
        T|EW||UW
        S|EW||UW
        R|EW||UW
        D|EW||UW
        L|EW||UW
        Z|EW||UW
        N|EW||UW
        J|EW||UW
        |EW||Y UW
        |E|O|IY
        #:S|ES| |IH Z
        #:C|ES| |IH Z
        #:G|ES| |IH Z
        #:Z|ES| |IH Z
        #:X|ES| |IH Z
        #:J|ES| |IH Z
        #:|E|S |
        #:|ELY| |L IY
        #:|EMENT||M EH N T
        |EFUL||F UH L
        |EE||IY
        |EARN||ER N
        ' '|EAR|^|ER
        |EAD||EH D
        #:|EA| |IY AX
        |EA|SU|EH
        |EA||IY
        |EIGH||EY
        |EI||IY
        ' '|EYE||AY
        |EY||IY
        |EU||Y UW
        |E||EH
        |FUL||F UH L
        |F||F
        |GIV||G IH V
        ' '|G|I^|G
        |GE|T|G EH
        SU|GGES||G JH EH S
        |GG||G
        ' B#'|G||G
        |G|+|JH
        |GREAT||G R EY T
        #|GH||
        |G||G
        ' '|HAV||HH AE V
        ' '|HERE||HH IY R
        ' '|HOUR||AW ER
        |HOW||HH AW
        |H|#|HH
        |H||
        ' '|IN||IH N
        ' '|I| |AY
        |IN|D|AY N
        |IER||IY ER
        #:R|IED||IY D
        |IED| |AY D
        |IEN||IY EH N
        |IE|T|AY EH
        ' :'|I|%|AY
        |I|%|IY
        |IE||IY
        |I|^+:#|IH
        |IR|#|AY R
        |IZ|%|AY Z
        |IS|%|AY Z
        |I|D%|AY
        +^|I|^+|IH
        |I|T%|AY
        #:^|I|^+|IH
        |I|^+|AY
        |IR||ER
        |IGH||AY
        |ILD||AY L D
        |IGN| |AY N
        |IGN|^|AY N
        |IGN|%|AY N
        |IQUE||IY K
        |I||IH
        |J||JH
        ' '|K|N|
        |K||K
        |LO|C#|L OW
        L|L||
        #:^|L|%|AX L
        |LEAD||L IY D
        |L||L
        |MOV||M UW V
        |M||M
        E|NG|+|N JH
        |NG|R|NG G
        |NG|#|NG G
        |NGL|%|NG G AX L
        |NG||NG
        |NK||NG K
        ' '|NOW| |N AW
        |N||N
        |OF| |AX V
        |OROUGH||ER OW
        #:|OR| |ER
        #:|ORS| |ER Z
        |OR||AO R
        ' '|ONE||W AH N
        |OW||OW
        ' '|OVER||OW V ER
        |OV||AH V
        |O|^%|OW
        |O|^EN|OW
        |O|^I#|OW
        |OL|D|OW L
        |OUGHT||AO T
        |OUGH||AH F
        ' '|OU||AW
        H|OU|S#|AW
        |OUS||AX S
        |OUR||AO R
        |OULD||UH D
        ^|OU|^L|AH
        |OUP||UW P
        |OU||AW
        |OY||OY
        |OING||OW IH NG
        |OI||OY
        |OOR||AO R
        |OOK||UH K
        |OOD||UH D
        |OO||UW
        |O|E|OW
        |O| |OW
        |OA||OW
        ' '|ONLY||OW N L IY
        ' '|ONCE||W AH N S
        |ON'T||OW N T
        C|O|N|AA
        |O|NG|AO
        ' :^'|O|N|AH
        I|ON||AX N
        #:|ON| |AX N
        #^|ON||AX N
        |O|ST |OW
        |OF|^|AO F
        |OTHER||AH DH ER
        |OSS| |AO S
        #:^|OM||AH M
        |O||AA
        |PH||F
        |PEOP||P IY P
        |POW||P AW
        |PUT| |P UH T
        |P||P
        |QUAR||K W AO R
        |QU||K W
        |Q||K
        ' '|RE|^#|R IY
        |R||R
        |SH||SH
        #|SION||ZH AX N
        |SOME||S AH M
        #|SUR|#|ZH ER
        |SUR|#|SH ER
        #|SU|#|ZH UW
        #|SSU|#|SH UW
        #|SED| |Z D
        #|S|#|Z
        |SAID||S EH D
        ^|SION||SH AX N
        |S|S|
        .|S| |Z
        #:.E|S| |Z
        #:^##|S| |Z
        #:^#|S| |S
        U|S| |S
        ' :#'|S| |Z
        ' '|SCH||S K
        |S|C+|
        #|SM||Z M
        |S||S
        ' '|THE| |DH AX
        |TO| |T UW
        |THAT| |DH AE T
        ' '|THIS| |DH IH S
        ' '|THEY||DH EY
        ' '|THERE||DH EH R
        |THER||DH ER
        |THEIR||DH EH R
        ' '|THAN| |DH AE N
        ' '|THEM| |DH EH M
        |THESE| |DH IY Z
        ' '|THEN||DH EH N
        |THROUGH||TH R UW
        |THOSE||DH OW Z
        |THOUGH| |DH OW
        ' '|THUS||DH AH S
        |TH||TH
        #:|TED| |T IH D
        S|TI|#N|CH
        |TI|O|SH
        |TI|A|SH
        |TIEN||SH AX N
        |TUR|#|CH ER
        |TU|A|CH UW
        ' '|TWO||T UW
        |T||T
        ' '|UN|I|Y UW N
        ' '|UN||AH N
        ' '|UPON||AX P AO N
        @|UR|#|UH R
        |UR|#|Y UH R
        |UR||ER
        |U|^ |AH
        |U|^^|AH
        |UY||AY
        ' G'|U|#|
        G|U|%|
        G|U|#|W
        #N|U||Y UW
        @|U||UW
        |U||Y UW
        |VIEW||V Y UW
        |V||V
        ' '|WERE||W ER
        |WA|S|W AA
        |WA|T|W AA
        |WHERE||W EH R
        |WHAT||W AA T
        |WHOL||HH OW L
        |WHO||HH UW
        |WH||W
        |WAR||W AO R
        |WOR|^|W ER
        |WR||R
        |W||W
        |X||K S
        |YOUNG||Y AH NG
        ' '|YOU||Y UW
        ' '|YES||Y EH S
        ' '|Y||Y
        #:^|Y| |IY
        #:^|Y|I|IY
        ' :'|Y| |AY
        ' :'|Y|#|AY
        ' :'|Y|^+:#|IH
        ' :'|Y|^#|AY
        |Y||IH
        |Z||Z
    """.trimIndent()

    private val RULES: Map<Char, List<Rule>> = SOURCE.lines().filter { it.isNotBlank() }.map { line ->
        val parts = line.split('|')
        fun context(raw: String) = raw.removeSurrounding("'")
        Rule(context(parts[0]), parts[1], context(parts[2]), parts[3].split(' ').filter { it.isNotBlank() })
    }.groupBy { it.match[0] }

    private const val VOWELS = "AEIOUY"
    private const val VOICED = "BDVGJLMNRWZ"
    private const val FRONT = "EIY"
    private const val SIBILANTS = "SCGZXJ"
    private const val LONG_U = "TSRDLZNJ"

    private fun isVowel(c: Char) = c in VOWELS
    private fun isConsonant(c: Char) = c.isLetter() && !isVowel(c)

    /** Phonemes for one word (letters only), in ARPAbet. */
    private fun arpabet(word: String): List<String> {
        val text = " " + word.uppercase() + " "
        val out = ArrayList<String>()
        var i = 1
        while (i < text.length - 1) {
            val rules = RULES[text[i]]
            val rule = rules?.firstOrNull { r ->
                text.startsWith(r.match, i) &&
                    matchLeft(text, i - 1, r.left) &&
                    matchRight(text, i + r.match.length, r.right)
            }
            if (rule == null) { i++; continue }
            out += rule.phonemes
            i += rule.match.length
        }
        return out
    }

    /** Matches a left context, read right to left from [end]. */
    private fun matchLeft(text: String, end: Int, pattern: String): Boolean {
        var t = end
        for (p in pattern.indices.reversed()) {
            val c = pattern[p]
            when (c) {
                ' ' -> { if (t >= 0 && text[t].isLetter()) return false; t-- }
                '#' -> { if (t < 0 || !isVowel(text[t])) return false; while (t >= 0 && isVowel(text[t])) t-- }
                ':' -> while (t >= 0 && isConsonant(text[t])) t--
                '^' -> { if (t < 0 || !isConsonant(text[t])) return false; t-- }
                '.' -> { if (t < 0 || text[t] !in VOICED) return false; t-- }
                '+' -> { if (t < 0 || text[t] !in FRONT) return false; t-- }
                '@' -> { if (t < 0 || text[t] !in LONG_U) return false; t-- }
                '&' -> { if (t < 0 || text[t] !in SIBILANTS) return false; t-- }
                else -> { if (t < 0 || text[t] != c) return false; t-- }
            }
        }
        return true
    }

    /** Matches a right context, read left to right from [start]. */
    private fun matchRight(text: String, start: Int, pattern: String): Boolean {
        var t = start
        var p = 0
        while (p < pattern.length) {
            val c = pattern[p]
            when (c) {
                ' ' -> { if (t < text.length && text[t].isLetter()) return false; t++ }
                '#' -> { if (t >= text.length || !isVowel(text[t])) return false; while (t < text.length && isVowel(text[t])) t++ }
                ':' -> while (t < text.length && isConsonant(text[t])) t++
                '^' -> { if (t >= text.length || !isConsonant(text[t])) return false; t++ }
                '.' -> { if (t >= text.length || text[t] !in VOICED) return false; t++ }
                '+' -> { if (t >= text.length || text[t] !in FRONT) return false; t++ }
                '@' -> { if (t >= text.length || text[t] !in LONG_U) return false; t++ }
                '&' -> { if (t >= text.length || text[t] !in SIBILANTS) return false; t++ }
                '%' -> {
                    // A suffix: -ER, -E, -ES, -ED, -ING or -ELY, then the end of the word.
                    val rest = text.substring(t).trimEnd()
                    val suffix = listOf("ING", "ELY", "ER", "ES", "ED", "E").firstOrNull { rest.startsWith(it) } ?: return false
                    t += suffix.length
                }
                else -> { if (t >= text.length || text[t] != c) return false; t++ }
            }
            p++
        }
        return true
    }

    private val VOWEL_PHONES = setOf("AA", "AE", "AH", "AO", "AW", "AX", "AY", "EH", "ER", "EY", "IH", "IY", "OW", "OY", "UH", "UW")

    private val IPA = mapOf(
        "AA" to "ɑ", "AE" to "æ", "AH" to "ʌ", "AO" to "ɔ", "AW" to "W", "AX" to "ə", "AY" to "I", "EH" to "ɛ",
        "ER" to "ɜɹ", "EY" to "A", "IH" to "ɪ", "IY" to "i", "OW" to "O", "OY" to "Y", "UH" to "ʊ", "UW" to "u",
        "B" to "b", "CH" to "ʧ", "D" to "d", "DH" to "ð", "F" to "f", "G" to "ɡ", "HH" to "h", "JH" to "ʤ",
        "K" to "k", "L" to "l", "M" to "m", "N" to "n", "NG" to "ŋ", "P" to "p", "R" to "ɹ", "S" to "s",
        "SH" to "ʃ", "T" to "t", "TH" to "θ", "V" to "v", "W" to "w", "Y" to "j", "Z" to "z", "ZH" to "ʒ",
    )

    private val UNSTRESSED_PREFIXES = listOf("be", "de", "re", "con", "com", "ex", "pre", "pro", "a", "e")

    /**
     * [word] in misaki IPA, or null when nothing could be made of it. Stress goes on the first full
     * vowel -- or the second, after an unstressed prefix -- and an unstressed AH/ER is reduced, as in
     * connected speech.
     */
    fun ipa(word: String): String? {
        val letters = word.filter { it.isLetter() || it == '\'' }
        if (letters.isEmpty()) return null
        val phones = arpabet(letters)
        if (phones.isEmpty()) return null
        val vowelIndexes = phones.indices.filter { phones[it] in VOWEL_PHONES && phones[it] != "AX" }
            .ifEmpty { phones.indices.filter { phones[it] in VOWEL_PHONES } }
        val lower = letters.lowercase()
        val prefixed = vowelIndexes.size > 1 && UNSTRESSED_PREFIXES.any { lower.startsWith(it) && lower.length > it.length + 3 }
        val stressed = (if (prefixed) vowelIndexes.getOrNull(1) else vowelIndexes.firstOrNull()) ?: -1
        return buildString {
            phones.forEachIndexed { i, p ->
                if (i == stressed) append('ˈ')
                append(when {
                    i != stressed && p == "AH" -> "ə"
                    i != stressed && p == "ER" -> "əɹ"
                    else -> IPA[p] ?: ""
                })
            }
        }
    }
}
