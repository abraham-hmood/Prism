package com.prism.launcher.speech

/**
 * Text as a person would read it aloud: numbers, years, money and symbols turned into words before
 * the phonemiser sees them.
 *
 * Kokoro used to read every number digit by digit -- "2019" as two-zero-one-nine -- because the
 * phonemiser only knew digits. A listener hears a year, a price or a percentage as words, so they are
 * written out here, the way a newsreader would say them:
 *
 *  - years: 1999 -> nineteen ninety nine, 2010 -> twenty ten, 2009 -> two thousand nine,
 *    1905 -> nineteen oh five; decades: 1990s -> nineteen nineties, '90s -> nineties
 *  - quantities: 1,234 -> one thousand two hundred thirty four; 3.14 -> three point one four
 *  - ordinals: 21st -> twenty first; money: $4.50 -> four dollars and fifty cents,
 *    $2 billion -> two billion dollars; 15% -> fifteen percent
 *  - times: 10:30 -> ten thirty, 3:00 -> three o'clock; ranges: 2019-2020 -> 2019 to 2020
 *  - versions and addresses (1.2.3) -> one point two point three; long codes stay digit by digit
 */
object SpeechText {

    private val ONES = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val SCALES = listOf("", "thousand", "million", "billion", "trillion")

    private val ORDINAL_ONES = mapOf(
        "one" to "first", "two" to "second", "three" to "third", "four" to "fourth", "five" to "fifth",
        "six" to "sixth", "seven" to "seventh", "eight" to "eighth", "nine" to "ninth", "ten" to "tenth",
        "eleven" to "eleventh", "twelve" to "twelfth", "thirteen" to "thirteenth", "fourteen" to "fourteenth",
        "fifteen" to "fifteenth", "sixteen" to "sixteenth", "seventeen" to "seventeenth", "eighteen" to "eighteenth",
        "nineteen" to "nineteenth", "twenty" to "twentieth", "thirty" to "thirtieth", "forty" to "fortieth",
        "fifty" to "fiftieth", "sixty" to "sixtieth", "seventy" to "seventieth", "eighty" to "eightieth",
        "ninety" to "ninetieth", "hundred" to "hundredth", "thousand" to "thousandth", "million" to "millionth",
        "billion" to "billionth",
    )

    /** Whole-number words, for 0 up to the trillions. */
    fun cardinal(n: Long): String {
        if (n < 0) return "minus " + cardinal(-n)
        if (n < 20) return ONES[n.toInt()]
        if (n < 100) return TENS[(n / 10).toInt()] + (if (n % 10 != 0L) " " + ONES[(n % 10).toInt()] else "")
        if (n < 1000) return ONES[(n / 100).toInt()] + " hundred" + (if (n % 100 != 0L) " " + cardinal(n % 100) else "")
        val parts = ArrayList<String>()
        var rest = n
        var scale = 0
        while (rest > 0 && scale < SCALES.size) {
            val chunk = rest % 1000
            if (chunk != 0L) parts.add(0, cardinal(chunk) + (if (SCALES[scale].isNotEmpty()) " " + SCALES[scale] else ""))
            rest /= 1000
            scale++
        }
        return parts.joinToString(" ")
    }

    fun ordinal(n: Long): String {
        val words = cardinal(n).split(' ').toMutableList()
        val last = words.last()
        words[words.size - 1] = ORDINAL_ONES[last] ?: (last + "th")
        return words.joinToString(" ")
    }

    /** A year the way it is said aloud. */
    fun year(y: Int): String = when {
        y in 2000..2009 -> if (y == 2000) "two thousand" else "two thousand " + ONES[y - 2000]
        y in 1000..2099 && y % 100 == 0 -> cardinal((y / 100).toLong()) + " hundred"
        y in 1000..2099 -> cardinal((y / 100).toLong()) + " " + (if (y % 100 < 10) "oh " + ONES[y % 100] else cardinal((y % 100).toLong()))
        else -> cardinal(y.toLong())
    }

    /** "nineteen nineties", "twenty tens", "two thousands". */
    private fun decade(y: Int): String {
        if (y % 100 == 0) return if (y == 2000) "two thousands" else cardinal((y / 100).toLong()) + " hundreds"
        val words = year(y).split(' ').toMutableList()
        val last = words.last()
        words[words.size - 1] = if (last.endsWith("y")) last.dropLast(1) + "ies" else last + "s"
        return words.joinToString(" ")
    }

    private fun digits(text: String): String = text.filter { it.isDigit() }.map { ONES[it - '0'] }.joinToString(" ")

    private fun decimal(text: String): String {
        val (whole, fraction) = text.split('.', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val head = if (whole.isEmpty()) "zero" else number(whole)
        return if (fraction.isEmpty()) head else "$head point " + digits(fraction)
    }

    /** A plain number string (commas allowed) as words; very long or zero-led codes read digit by digit. */
    private fun number(text: String): String {
        val clean = text.replace(",", "")
        if (clean.isEmpty()) return ""
        if ((clean.length > 1 && clean.startsWith("0")) || clean.length > 15) return digits(clean)
        return clean.toLongOrNull()?.let { cardinal(it) } ?: digits(clean)
    }

    private fun isYear(text: String): Boolean =
        text.length == 4 && text.toIntOrNull()?.let { it in 1100..2099 } == true

    // Order matters: the specific shapes are rewritten before the general number rule sees them.
    // A comma belongs to a number only between proper groups of three ("1,234,567"): "In 2019, ..."
    // keeps its comma, and 2019 stays a year.
    private const val AMOUNT = """(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?"""
    private val MONEY = Regex("""([$£€])\s?($AMOUNT)(?:\s?(thousand|million|billion|trillion|k|m|bn|b)\b)?""", RegexOption.IGNORE_CASE)
    private val PERCENT = Regex("""($AMOUNT)\s?%""")
    private val ORDINAL = Regex("""\b(\d+)(st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)
    private val DECADE = Regex("""\b(\d{4})s\b|'(\d0)s\b""")
    private val TIME = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")
    private val VERSION = Regex("""\b\d+(?:\.\d+){2,}\b""")
    // Not a date (2024-11-06) or a phone number: nothing joined on either side.
    private val RANGE = Regex("""(?<![-–/\d])\b(\d{1,4})\s?[-–]\s?(\d{1,4})\b(?![-–/]\d)""")
    private val NUMBER = Regex("""(?<![\w.])-?$AMOUNT(?![\w])""")

    /** [text] with every number and symbol a reader would say written out as words. */
    fun normalize(text: String): String {
        if (text.none { it.isDigit() || it in "%$£€&@+" }) return text
        var t = text
        t = MONEY.replace(t) { m ->
            val unit = when (m.groupValues[1]) { "£" -> "pounds" to "pence"; "€" -> "euros" to "cents"; else -> "dollars" to "cents" }
            val amount = m.groupValues[2].replace(",", "")
            val scale = when (m.groupValues[3].lowercase()) {
                "k", "thousand" -> "thousand"; "m", "million" -> "million"; "b", "bn", "billion" -> "billion"; "trillion" -> "trillion"; else -> ""
            }
            if (scale.isNotEmpty()) decimal(amount) + " " + scale + " " + unit.first
            else {
                val whole = amount.substringBefore('.')
                val cents = amount.substringAfter('.', "").take(2).padEnd(2, '0').takeIf { amount.contains('.') }
                val wholeWords = number(whole) + " " + (if (whole == "1") unit.first.dropLast(1) else unit.first)
                if (cents != null && cents != "00") wholeWords + " and " + number(cents.trimStart('0').ifEmpty { "0" }) + " " + unit.second
                else wholeWords
            }
        }
        t = PERCENT.replace(t) { m -> decimal(m.groupValues[1].replace(",", "")) + " percent" }
        t = ORDINAL.replace(t) { m -> m.groupValues[1].toLongOrNull()?.let { ordinal(it) } ?: m.value }
        t = DECADE.replace(t) { m ->
            if (m.groupValues[1].isNotEmpty()) decade(m.groupValues[1].toInt())
            else TENS[m.groupValues[2][0] - '0'].let { if (it.endsWith("y")) it.dropLast(1) + "ies" else it }
        }
        t = TIME.replace(t) { m ->
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            cardinal(hour.toLong()) + when {
                minute == 0 -> " o'clock"
                minute < 10 -> " oh " + ONES[minute]
                else -> " " + cardinal(minute.toLong())
            }
        }
        t = VERSION.replace(t) { m -> m.value.split('.').joinToString(" point ") { number(it) } }
        t = RANGE.replace(t) { m ->
            val (a, b) = m.groupValues[1] to m.groupValues[2]
            if (isYear(a) || (a.length <= 3 && b.length <= 3)) "$a to $b" else m.value
        }
        t = NUMBER.replace(t) { m ->
            val raw = m.value
            when {
                raw.startsWith("-") -> "minus " + decimal(raw.drop(1))
                isYear(raw) -> year(raw.toInt())
                raw.contains('.') -> decimal(raw)
                else -> number(raw)
            }
        }
        return t.replace("&", " and ").replace("@", " at ").replace("+", " plus ")
            .replace(Regex("\\s{2,}"), " ")
    }
}
