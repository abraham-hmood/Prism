package com.prism.launcher.sam

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * The parsing half of Sam's built-in skills: turning what somebody typed into numbers, times,
 * durations, dates, quantities and unit names.
 *
 * ## Why this exists at all
 *
 * Sam answers without a text model installed, so there is nothing to interpret "set a timer for
 * twenty five minutes" except code. That makes this layer the whole of the understanding: if it
 * cannot read a number out of a sentence, the skill behind it cannot act, regardless of how good
 * the skill is.
 *
 * ## What it deliberately does not do
 *
 * It does not try to understand grammar. It extracts the handful of things skills need and leaves
 * the rest of the sentence alone, because a small, predictable parser that misses an unusual
 * phrasing is far better than a clever one that invents a number nobody said.
 */
object SamNlp {

    /** A time of day on a 24 hour clock. */
    data class Clock(val hour: Int, val minute: Int) {
        /** Minutes since midnight, for comparisons. */
        val minutes: Int get() = hour * 60 + minute

        /** "7:05 AM", the way it is spoken. */
        fun spoken(): String {
            val suffix = if (hour < 12) "AM" else "PM"
            val twelve = when {
                hour == 0 -> 12
                hour > 12 -> hour - 12
                else -> hour
            }
            return String.format(Locale.US, "%d:%02d %s", twelve, minute, suffix)
        }
    }

    /** A number with the unit it was given in. */
    data class Quantity(val value: Double, val unit: String)

    /** A unit's family, and how much of the family's base unit one of it is. */
    data class UnitInfo(val category: String, val base: Double, val label: String)

    // ── Text ───────────────────────────────────────────────────────────────

    private val FILLERS = listOf(
        "hey sam", "hi sam", "hello sam", "okay sam", "ok sam", "yo sam", "sam",
        "please", "could you", "can you", "would you", "will you", "do you think you could",
        "do you know", "i want you to", "i need you to", "i want to", "i need to",
        "i'd like to", "i would like to", "tell me", "let me know", "for me",
    )

    /**
     * Lowercase, punctuation removed, spacing collapsed.
     *
     * `%`, `$`, `€` and `£` become words rather than being deleted, because deleting them loses the
     * only thing that said the number was a percentage or an amount of money.
     */
    fun normalise(raw: String): String {
        var text = raw.lowercase(Locale.UK)
            .replace("%", " percent ")
            .replace("$", " dollars ")
            .replace("€", " euros ")
            .replace("£", " pounds ")
            .replace("&", " and ")
        text = text.replace(Regex("[^a-z0-9:.+'\\- ]"), " ")
        return text.replace(Regex(" +"), " ").trim()
    }

    /** Removes the courtesies in front of a request, so "hey sam, please set a timer" is a request. */
    fun stripFiller(normalised: String): String {
        var text = normalised.trim()
        var changed = true
        while (changed) {
            changed = false
            for (filler in FILLERS) {
                if (text == filler) return ""
                if (text.startsWith(filler + " ")) {
                    text = text.removePrefix(filler).trim()
                    changed = true
                }
            }
        }
        if (text.endsWith(" please")) text = text.removeSuffix(" please").trim()
        return text
    }

    fun words(text: String): List<String> = text.split(' ').filter { it.isNotBlank() }

    /**
     * Whether every word of [phrase] appears, in order, in [text].
     *
     * Matching is forgiving on purpose: speech recognition and fast typing both produce near
     * misses, so "set an alarn for 7" and "set a alarm" have to reach the same skill. Words of five
     * letters or more may be one edit out; shorter words must match exactly, because at that length
     * one edit is a different word.
     */
    fun containsPhrase(text: String, phrase: String): Boolean {
        val wanted = words(phrase)
        if (wanted.isEmpty()) return false
        val have = words(text)
        var index = 0
        for (target in wanted) {
            var found = false
            while (index < have.size) {
                if (sameWord(have[index], target)) {
                    found = true
                    index++
                    break
                }
                index++
            }
            if (!found) return false
        }
        return true
    }

    private fun sameWord(a: String, b: String): Boolean {
        if (a == b) return true
        if (singular(a) == singular(b)) return true
        val longest = max(a.length, b.length)
        if (longest >= 5 && lev(a, b) <= 1) return true
        if (longest >= 8 && lev(a, b) <= 2) return true
        return false
    }

    private fun singular(word: String): String = when {
        word.endsWith("ies") && word.length > 4 -> word.dropLast(3) + "y"
        word.endsWith("es") && word.length > 3 -> word.dropLast(2)
        word.endsWith("s") && !word.endsWith("ss") && word.length > 2 -> word.dropLast(1)
        else -> word
    }

    /** Levenshtein distance, for near-miss words. */
    fun lev(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    // ── Numbers ────────────────────────────────────────────────────────────

    private val ONES = mapOf(
        "zero" to 0.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0,
        "five" to 5.0, "six" to 6.0, "seven" to 7.0, "eight" to 8.0, "nine" to 9.0,
        "ten" to 10.0, "eleven" to 11.0, "twelve" to 12.0, "thirteen" to 13.0,
        "fourteen" to 14.0, "fifteen" to 15.0, "sixteen" to 16.0, "seventeen" to 17.0,
        "eighteen" to 18.0, "nineteen" to 19.0, "couple" to 2.0, "dozen" to 12.0,
    )

    private val TENS = mapOf(
        "twenty" to 20.0, "thirty" to 30.0, "forty" to 40.0, "fifty" to 50.0,
        "sixty" to 60.0, "seventy" to 70.0, "eighty" to 80.0, "ninety" to 90.0,
    )

    private val SCALES = mapOf(
        "hundred" to 100.0, "thousand" to 1000.0, "million" to 1_000_000.0,
        "billion" to 1_000_000_000.0,
    )

    /** Anything that continues a spoken number. */
    private fun continuesNumber(word: String): Boolean =
        ONES.containsKey(word) || TENS.containsKey(word) || SCALES.containsKey(word) ||
            word == "and" || word == "half" || word == "quarter"

    /**
     * Every number in a sentence, in order.
     *
     * Spoken numbers are accumulated the way they are said ("one hundred and twenty" is 120), and
     * a run ends as soon as a word that is not part of a number appears. Digits are taken as they
     * are, including decimals.
     */
    fun numbers(text: String): List<Double> {
        val out = ArrayList<Double>()
        val tokens = words(text)
        var current: Double? = null
        var lastWasScale = false

        fun flush() {
            current?.let { out.add(it) }
            current = null
            lastWasScale = false
        }

        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            val literal = token.replace(",", "").toDoubleOrNull()
            when {
                literal != null -> {
                    flush()
                    // A decimal that was split by the tokeniser, such as "1" "." "5", is rare;
                    // a plain literal is complete on its own.
                    out.add(literal)
                }
                token == "half" -> {
                    current = (current ?: 0.0) + 0.5
                    lastWasScale = false
                }
                token == "quarter" -> {
                    current = (current ?: 0.0) + 0.25
                    lastWasScale = false
                }
                SCALES.containsKey(token) -> {
                    current = (current ?: 1.0) * SCALES.getValue(token)
                    lastWasScale = true
                }
                TENS.containsKey(token) -> {
                    current = (current ?: 0.0) + TENS.getValue(token)
                    lastWasScale = false
                }
                ONES.containsKey(token) -> {
                    current = (current ?: 0.0) + ONES.getValue(token)
                    lastWasScale = false
                }
                token == "and" && current != null -> {
                    // Continues "one hundred and five"; ignored anywhere else.
                }
                else -> flush()
            }
            index++
            if (current != null && index < tokens.size) {
                val next = tokens[index]
                if (!continuesNumber(next)) {
                    // "two hundred" followed by "thousand" must not be flushed, which is why
                    // scales set a flag rather than ending the run.
                    if (!(lastWasScale && next == "and")) flush()
                }
            }
        }
        flush()
        return out
    }

    fun format(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "0"
        val rounded = if (abs(value) >= 100) value.roundToLong().toDouble() else (value * 1000).roundToLong() / 1000.0
        val whole = rounded.toLong()
        val decimals = rounded - whole
        val base = String.format(Locale.US, "%,d", whole)
        if (decimals == 0.0) return base
        val text = String.format(Locale.US, "%.3f", rounded)
        return text.trimEnd('0').trimEnd('.')
    }

    /** "1 hour 30 minutes", for anything that repeats a duration back to the user. */
    fun formatDuration(seconds: Long): String {
        if (seconds <= 0) return "0 seconds"
        val days = seconds / 86_400
        val hours = (seconds % 86_400) / 3_600
        val minutes = (seconds % 3_600) / 60
        val secs = seconds % 60
        val parts = ArrayList<String>(4)
        if (days > 0) parts.add("$days ${if (days == 1L) "day" else "days"}")
        if (hours > 0) parts.add("$hours ${if (hours == 1L) "hour" else "hours"}")
        if (minutes > 0) parts.add("$minutes ${if (minutes == 1L) "minute" else "minutes"}")
        if (secs > 0 && days == 0L) parts.add("$secs ${if (secs == 1L) "second" else "seconds"}")
        return parts.joinToString(" ")
    }

    /** A date written out in words, without the ISO punctuation. */
    fun formatDate(date: LocalDate): String =
        date.dayOfMonth.toString() + " " +
            date.month.name.lowercase(Locale.UK).replaceFirstChar { it.uppercase() } + " " + date.year

    // ── Times ──────────────────────────────────────────────────────────────

    /**
     * A time of day in a sentence, or null.
     *
     * Handles "7", "7 pm", "7:30", "7.30pm", "quarter past six", "half past four",
     * "quarter to five", "noon" and "midnight". A bare number is read as an hour so that "set an
     * alarm for 7" works.
     */
    fun clock(text: String): Clock? {
        if (text.contains("noon")) return Clock(12, 0)
        if (text.contains("midnight")) return Clock(0, 0)

        Regex("(\\d{1,2})[:.](\\d{2})\\s*(am|pm)?").find(text)?.let { match ->
            val hour = match.groupValues[1].toIntOrNull() ?: return@let
            val minute = match.groupValues[2].toIntOrNull() ?: 0
            val suffix = match.groupValues[3]
            return applySuffix(hour, minute, suffix)
        }

        Regex("(\\d{1,2})\\s*(am|pm)\\b").find(text)?.let { match ->
            val hour = match.groupValues[1].toIntOrNull() ?: return@let
            return applySuffix(hour, 0, match.groupValues[2])
        }

        Regex("(\\d{1,2})\\s*o'?clock").find(text)?.let { match ->
            val hour = match.groupValues[1].toIntOrNull() ?: return@let
            return applySuffix(hour, 0, "")
        }

        for ((phrase, offset) in listOf("quarter past" to 15, "half past" to 30)) {
            val index = text.indexOf(phrase)
            if (index >= 0) {
                val tail = words(text.substring(index + phrase.length))
                val hour = spokenHour(tail) ?: return null
                return Clock(hour % 24, offset).let { if (hour > 23) applySuffix(hour, offset, "") else it }
            }
        }
        val toIndex = text.indexOf("quarter to")
        if (toIndex >= 0) {
            val tail = words(text.substring(toIndex + "quarter to".length))
            val hour = spokenHour(tail) ?: return null
            val total = (hour * 60 - 15 + 1440) % 1440
            return Clock(total / 60, total % 60)
        }

        val first = numbers(text).firstOrNull() ?: return null
        if (first < 0 || first > 24) return null
        val hour = first.toInt()
        return applySuffix(hour, 0, if (text.contains(" pm")) "pm" else if (text.contains(" am")) "am" else "")
    }

    private fun spokenHour(tokens: List<String>): Int? {
        for (token in tokens) {
            ONES[token]?.let { return it.toInt() }
            TENS[token]?.let { if (it <= 20) return it.toInt() }
            token.toIntOrNull()?.let { return it }
        }
        return null
    }

    /**
     * Applies am/pm the way people mean it.
     *
     * "7" with no suffix is 7 in the morning, but "7" in a sentence about dinner is not, so an hour
     * from 1 to 6 with no suffix is pushed into the afternoon. That heuristic is wrong for early
     * risers and right for almost everybody else, and a skill can always override it.
     */
    private fun applySuffix(hour: Int, minute: Int, suffix: String): Clock? {
        if (hour > 23 || minute > 59) return null
        var h = hour
        if (suffix == "pm" && h < 12) h += 12
        if (suffix == "am" && h == 12) h = 0
        return Clock(h, minute)
    }

    /** Like [clock], but shifts a bare early hour into the afternoon. */
    fun clockFriendly(text: String): Clock? {
        val parsed = clock(text) ?: return null
        val suffixGiven = text.contains(" am") || text.contains(" pm") ||
            text.contains("noon") || text.contains("midnight") || text.contains("clock")
        if (!suffixGiven && parsed.hour in 1..6) return Clock(parsed.hour + 12, parsed.minute)
        return parsed
    }

    // ── Durations ──────────────────────────────────────────────────────────

    /**
     * A length of time in seconds, or null.
     *
     * Sums the parts of a compound duration, so "1 hour 30 minutes", "1h30" and "90s" all work, and
     * understands the idiomatic forms ("half an hour", "an hour and a half").
     */
    fun duration(text: String): Long? {
        var seconds = 0L
        var found = false

        if (text.contains("half an hour") || text.contains("half hour")) {
            seconds += 1800
            found = true
        }
        if (text.contains("quarter of an hour") || text.contains("quarter hour")) {
            seconds += 900
            found = true
        }
        if (text.contains("hour and a half")) {
            seconds += 5400
            found = true
        }
        Regex("(\\d+(?:\\.\\d+)?)\\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s|days?|weeks?)\\b")
            .findAll(text)
            .forEach { match ->
                val value = match.groupValues[1].toDoubleOrNull() ?: return@forEach
                val unit = match.groupValues[2]
                val factor = when {
                    unit.startsWith("h") -> 3600.0
                    unit.startsWith("m") -> 60.0
                    unit.startsWith("s") -> 1.0
                    unit.startsWith("d") -> 86_400.0
                    unit.startsWith("w") -> 604_800.0
                    else -> 0.0
                }
                seconds += (value * factor).roundToLong()
                found = true
            }
        // "1h30" and "2m15s", written without spaces.
        Regex("(\\d+)\\s*h\\s*(\\d{1,2})(?!\\d)").find(text)?.let { match ->
            if (!found) {
                val hours = match.groupValues[1].toLongOrNull() ?: 0
                val minutes = match.groupValues[2].toLongOrNull() ?: 0
                seconds += hours * 3600 + minutes * 60
                found = true
            }
        }
        if (!found) {
            for ((phrase, value) in listOf(
                "a minute" to 60L, "one minute" to 60L, "a second" to 1L, "one second" to 1L,
                "a day" to 86_400L, "an hour" to 3600L, "one hour" to 3600L,
            )) {
                if (text.contains(phrase)) {
                    seconds += value
                    found = true
                }
            }
        }
        if (!found) return null
        return if (seconds > 0) seconds else null
    }

    // ── Dates ──────────────────────────────────────────────────────────────

    private val WEEKDAYS = mapOf(
        "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY, "thursday" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY,
    )

    private val MONTHS = mapOf(
        "january" to Month.JANUARY, "february" to Month.FEBRUARY, "march" to Month.MARCH,
        "april" to Month.APRIL, "may" to Month.MAY, "june" to Month.JUNE,
        "july" to Month.JULY, "august" to Month.AUGUST, "september" to Month.SEPTEMBER,
        "october" to Month.OCTOBER, "november" to Month.NOVEMBER, "december" to Month.DECEMBER,
    )

    /** A date in a sentence, or null. [today] is passed in so tests can pin the clock. */
    fun date(text: String, today: LocalDate): LocalDate? {
        Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})").find(text)?.let { match ->
            val year = match.groupValues[1].toIntOrNull() ?: return@let
            val month = match.groupValues[2].toIntOrNull() ?: return@let
            val day = match.groupValues[3].toIntOrNull() ?: return@let
            return runCatching { LocalDate.of(year, month, day) }.getOrNull()
        }
        if (text.contains("day after tomorrow")) return today.plusDays(2)
        if (text.contains("tomorrow")) return today.plusDays(1)
        if (text.contains("yesterday")) return today.minusDays(1)

        Regex("in (\\d+) (day|days|week|weeks|month|months|year|years)").find(text)?.let { match ->
            val amount = match.groupValues[1].toLongOrNull() ?: return@let
            return when (match.groupValues[2].removeSuffix("s")) {
                "day" -> today.plusDays(amount)
                "week" -> today.plusWeeks(amount)
                "month" -> today.plusMonths(amount)
                else -> today.plusYears(amount)
            }
        }

        if (text.contains("next month")) return today.plusMonths(1)
        if (text.contains("next week")) return today.plusWeeks(1)
        if (text.contains("next year")) return today.plusYears(1)
        if (text.contains("end of the month") || text.contains("end of month")) {
            return today.withDayOfMonth(today.lengthOfMonth())
        }

        for ((name, day) in WEEKDAYS) {
            if (!text.contains(name)) continue
            val next = text.contains("next $name") || text.contains("this $name")
            var delta = (day.value - today.dayOfWeek.value + 7) % 7
            if (delta == 0 && next) delta = 7
            return today.plusDays(delta.toLong())
        }

        for ((name, month) in MONTHS) {
            val index = text.indexOf(name)
            if (index < 0) continue
            val tail = words(text.substring(index + name.length))
            val day = tail.firstOrNull { it.toIntOrNull() != null }?.toIntOrNull() ?: continue
            val year = tail.firstOrNull { it.length == 4 && (it.toIntOrNull() ?: 0) > 1900 }?.toInt()
            val candidate = runCatching {
                if (year != null) LocalDate.of(year, month, day) else LocalDate.of(today.year, month, day)
            }.getOrNull() ?: continue
            if (year == null && candidate.isBefore(today)) return candidate.plusYears(1)
            return candidate
        }

        if (text.contains("today") || text.contains("tonight")) return today
        return null
    }

    /** Days from [from] to [to], signed. */
    fun daysBetween(from: LocalDate, to: LocalDate): Long = ChronoUnit.DAYS.between(from, to)

    // ── Quantities and units ───────────────────────────────────────────────

    private val UNIT_ALIASES: Map<String, String> = buildMap {
        fun add(canonical: String, vararg aliases: String) {
            for (alias in aliases) put(alias, canonical)
        }
        add("m", "m", "metre", "metres", "meter", "meters")
        add("km", "km", "kilometre", "kilometres", "kilometer", "kilometers")
        add("cm", "cm", "centimetre", "centimetres", "centimeter", "centimeters")
        add("mm", "mm", "millimetre", "millimetres", "millimeter", "millimeters")
        add("mile", "mile", "miles", "mi")
        add("ft", "ft", "foot", "feet")
        add("inch", "inch", "inches", "in")
        add("yard", "yard", "yards", "yd")
        add("nm", "nautical mile", "nautical miles")
        add("g", "g", "gram", "grams", "gramme", "grammes")
        add("kg", "kg", "kilogram", "kilograms", "kilo", "kilos")
        add("mg", "mg", "milligram", "milligrams")
        add("lb", "lb", "lbs", "pound", "pounds")
        add("oz", "oz", "ounce", "ounces")
        add("stone", "stone", "stones", "st")
        add("tonne", "tonne", "tonnes", "ton", "tons")
        add("l", "l", "litre", "litres", "liter", "liters")
        add("ml", "ml", "millilitre", "millilitres", "milliliter", "milliliters")
        add("gallon", "gallon", "gallons", "gal")
        add("pint", "pint", "pints")
        add("quart", "quart", "quarts", "qt")
        add("cup", "cup", "cups")
        add("tbsp", "tbsp", "tablespoon", "tablespoons")
        add("tsp", "tsp", "teaspoon", "teaspoons")
        add("floz", "fl oz", "fluid ounce", "fluid ounces")
        add("c", "c", "celsius", "centigrade")
        add("f", "f", "fahrenheit")
        add("mph", "mph", "miles per hour")
        add("kph", "kph", "kmh", "km/h", "kilometres per hour", "kilometers per hour")
        add("ms", "m/s", "metres per second", "meters per second")
        add("knot", "knot", "knots", "kt")
        add("byte", "byte", "bytes", "b")
        add("kb", "kb", "kilobyte", "kilobytes")
        add("mb", "mb", "megabyte", "megabytes")
        add("gb", "gb", "gigabyte", "gigabytes")
        add("tb", "tb", "terabyte", "terabytes")
        add("kib", "kib", "kibibyte", "kibibytes")
        add("mib", "mib", "mebibyte", "mebibytes")
        add("gib", "gib", "gibibyte", "gibibytes")
        add("s", "s", "sec", "secs", "second", "seconds")
        add("min", "min", "mins", "minute", "minutes")
        add("h", "h", "hr", "hrs", "hour", "hours")
        add("day", "day", "days")
        add("week", "week", "weeks")
        add("m2", "m2", "sqm", "square metre", "square metres", "square meter", "square meters")
        add("km2", "km2", "square kilometre", "square kilometres")
        add("acre", "acre", "acres")
        add("hectare", "hectare", "hectares", "ha")
        add("sqft", "sqft", "square foot", "square feet")
        add("sqin", "sqin", "square inch", "square inches")
    }

    private val UNITS: Map<String, UnitInfo> = mapOf(
        "m" to UnitInfo("length", 1.0, "metres"),
        "km" to UnitInfo("length", 1000.0, "kilometres"),
        "cm" to UnitInfo("length", 0.01, "centimetres"),
        "mm" to UnitInfo("length", 0.001, "millimetres"),
        "mile" to UnitInfo("length", 1609.344, "miles"),
        "ft" to UnitInfo("length", 0.3048, "feet"),
        "inch" to UnitInfo("length", 0.0254, "inches"),
        "yard" to UnitInfo("length", 0.9144, "yards"),
        "nm" to UnitInfo("length", 1852.0, "nautical miles"),
        "g" to UnitInfo("mass", 1.0, "grams"),
        "kg" to UnitInfo("mass", 1000.0, "kilograms"),
        "mg" to UnitInfo("mass", 0.001, "milligrams"),
        "lb" to UnitInfo("mass", 453.59237, "pounds"),
        "oz" to UnitInfo("mass", 28.349523125, "ounces"),
        "stone" to UnitInfo("mass", 6350.29318, "stone"),
        "tonne" to UnitInfo("mass", 1_000_000.0, "tonnes"),
        "l" to UnitInfo("volume", 1.0, "litres"),
        "ml" to UnitInfo("volume", 0.001, "millilitres"),
        "gallon" to UnitInfo("volume", 3.785411784, "US gallons"),
        "pint" to UnitInfo("volume", 0.473176473, "US pints"),
        "quart" to UnitInfo("volume", 0.946352946, "US quarts"),
        "cup" to UnitInfo("volume", 0.2365882365, "US cups"),
        "tbsp" to UnitInfo("volume", 0.0147867648, "tablespoons"),
        "tsp" to UnitInfo("volume", 0.0049289216, "teaspoons"),
        "floz" to UnitInfo("volume", 0.0295735296, "fluid ounces"),
        "c" to UnitInfo("temperature", 1.0, "degrees Celsius"),
        "f" to UnitInfo("temperature", 1.0, "degrees Fahrenheit"),
        "mph" to UnitInfo("speed", 0.44704, "miles per hour"),
        "kph" to UnitInfo("speed", 0.27777778, "kilometres per hour"),
        "ms" to UnitInfo("speed", 1.0, "metres per second"),
        "knot" to UnitInfo("speed", 0.514444, "knots"),
        "byte" to UnitInfo("data", 1.0, "bytes"),
        "kb" to UnitInfo("data", 1000.0, "kilobytes"),
        "mb" to UnitInfo("data", 1_000_000.0, "megabytes"),
        "gb" to UnitInfo("data", 1_000_000_000.0, "gigabytes"),
        "tb" to UnitInfo("data", 1_000_000_000_000.0, "terabytes"),
        "kib" to UnitInfo("data", 1024.0, "kibibytes"),
        "mib" to UnitInfo("data", 1_048_576.0, "mebibytes"),
        "gib" to UnitInfo("data", 1_073_741_824.0, "gibibytes"),
        "s" to UnitInfo("time", 1.0, "seconds"),
        "min" to UnitInfo("time", 60.0, "minutes"),
        "h" to UnitInfo("time", 3600.0, "hours"),
        "day" to UnitInfo("time", 86_400.0, "days"),
        "week" to UnitInfo("time", 604_800.0, "weeks"),
        "m2" to UnitInfo("area", 1.0, "square metres"),
        "km2" to UnitInfo("area", 1_000_000.0, "square kilometres"),
        "acre" to UnitInfo("area", 4046.8564224, "acres"),
        "hectare" to UnitInfo("area", 10_000.0, "hectares"),
        "sqft" to UnitInfo("area", 0.09290304, "square feet"),
        "sqin" to UnitInfo("area", 0.00064516, "square inches"),
    )

    fun unit(token: String): String? = UNIT_ALIASES[token.trim().lowercase(Locale.UK)]

    fun unitInfo(token: String): UnitInfo? {
        val canonical = unit(token) ?: return null
        return UNITS[canonical]
    }

    fun unitLabel(token: String): String = unitInfo(token)?.label ?: token

    /**
     * The first number and unit in a sentence, in the unit it was written in.
     *
     * Handles "5 km", "5km", "1.5kg" and "a mile". Returns null when the number and a unit are not
     * next to each other, because guessing which unit an unrelated number belongs to is how a
     * converter silently produces a wrong answer.
     */
    fun quantity(text: String): Quantity? {
        Regex("(\\d+(?:\\.\\d+)?)\\s*([a-z][a-z/]{0,10})").find(text)?.let { match ->
            val value = match.groupValues[1].toDoubleOrNull() ?: return@let
            val raw = match.groupValues[2]
            val canonical = unit(raw) ?: return@let
            return Quantity(value, canonical)
        }
        for ((article, value) in listOf("a" to 1.0, "an" to 1.0)) {
            val index = text.indexOf("$article ")
            if (index >= 0) {
                val tail = words(text.substring(index))
                for (candidate in tail) {
                    val canonical = unit(candidate) ?: continue
                    return Quantity(value, canonical)
                }
            }
        }
        return null
    }

    /**
     * Converts a quantity into another unit of the same family.
     *
     * Temperature is handled separately because its scales have offsets, not just factors: 0
     * degrees Celsius is 32 Fahrenheit, and multiplying by a ratio would say 0.
     */
    fun convert(quantity: Quantity, target: String): Double? {
        val from = unitInfo(quantity.unit) ?: return null
        val toCanonical = unit(target) ?: return null
        val to = unitInfo(toCanonical) ?: return null
        if (from.category != to.category) return null
        if (from.category == "temperature") {
            val celsius = when (quantity.unit) {
                "c" -> quantity.value
                "f" -> (quantity.value - 32.0) * 5.0 / 9.0
                else -> return null
            }
            return when (toCanonical) {
                "c" -> celsius
                "f" -> celsius * 9.0 / 5.0 + 32.0
                else -> null
            }
        }
        return quantity.value * from.base / to.base
    }

    // ── Money and percentages ──────────────────────────────────────────────

    fun percent(text: String): Double? {
        Regex("(\\d+(?:\\.\\d+)?)\\s*(?:percent|%)").find(text)?.let { match ->
            return match.groupValues[1].toDoubleOrNull()
        }
        val index = text.indexOf("percent")
        if (index < 0) return null
        val before = words(text.substring(0, index))
        val spoken = numbers(before.joinToString(" ")).lastOrNull()
        return spoken
    }

    fun money(text: String): Double? {
        Regex("(\\d+(?:\\.\\d+)?)\\s*(dollars?|bucks|euros?|pounds?|quid)").find(text)?.let { match ->
            return match.groupValues[1].toDoubleOrNull()
        }
        return null
    }

    // ── Recipients and quoted text ─────────────────────────────────────────

    /**
     * Who a sentence is addressed to, for calls, texts and email.
     *
     * Stops at the words that introduce the content ("saying", "that", "about", "with"), so "text
     * mum saying I am late" addresses the message to mum and not to the whole sentence.
     */
    fun recipient(text: String): String? {
        // PADDED, because the verb is often the first word. "call mum" has no space before
        // "call", and matching only " call " missed every request that began with the verb, which
        // is how "call mum" and "text mum saying I am late" both came back asking who to contact.
        val padded = " " + text.trim() + " "
        val markers = listOf(" to ", " call ", " text ", " message ", " email ", " dial ")
        var index = -1
        for (marker in markers) {
            val found = padded.lastIndexOf(marker)
            if (found > index) index = found + marker.length
        }
        if (index < 0) return null
        var tail = padded.substring(index).trim()
        for (stop in listOf(" saying ", " that ", " about ", " with ", " telling ", " and say ")) {
            val at = tail.indexOf(stop)
            if (at >= 0) tail = tail.substring(0, at)
        }
        tail = tail.trim().trim(',', '.', '!', '?')
        return tail.ifBlank { null }
    }

    /**
     * The text after whichever of [markers] appears first, or empty when none does.
     *
     * Chaining `substringAfter(marker, "")` looks equivalent and is not: the second call is given
     * the result of the first, and when ITS marker is absent it returns its missing-delimiter value,
     * throwing away everything that had already been found. That is how "remind me to call the
     * dentist at 4" lost the whole reminder, because the text after "remind me to" was then
     * searched for "reminder to" and replaced with nothing.
     */
    fun afterAny(text: String, markers: List<String>): String {
        for (marker in markers) {
            val at = text.indexOf(marker)
            if (at >= 0) return text.substring(at + marker.length).trim()
        }
        return ""
    }

    /** The phone number in a sentence, digits only, or null. */
    fun phoneNumber(text: String): String? {
        Regex("(\\+?\\d[\\d\\s\\-()]{4,}\\d)").find(text)?.let { match ->
            val digits = match.value.filter { it.isDigit() || it == '+' }
            if (digits.count { it.isDigit() } >= 5) return digits
        }
        return null
    }

    /** Text inside quotes, or after "saying", for notes and messages. */
    fun quoted(raw: String): String? {
        Regex("\"([^\"]+)\"").find(raw)?.let { return it.groupValues[1].trim() }
        Regex("'([^']+)'").find(raw)?.let { return it.groupValues[1].trim() }
        val saying = raw.indexOf("saying ", ignoreCase = true)
        if (saying >= 0) return raw.substring(saying + 7).trim().trim('"', '\'')
        return null
    }

    /** Everything after "to", for conversions such as "5 km to miles". */
    fun targetUnit(text: String): String? {
        val markers = listOf(" into ", " in ", " to ")
        for (marker in markers) {
            val at = text.lastIndexOf(marker)
            if (at < 0) continue
            val tail = words(text.substring(at + marker.length))
            for (candidate in tail) {
                val canonical = unit(candidate)
                if (canonical != null) return canonical
            }
        }
        return null
    }

    // ── Number words and numerals ──────────────────────────────────────────

    private val SMALL_WORDS = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen",
    )
    private val TENS_WORDS = listOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
    )

    /** A whole number in words, up to a billion. Used when Sam repeats an amount back. */
    fun numberToWords(value: Long): String {
        if (value == 0L) return "zero"
        if (value < 0) return "minus " + numberToWords(-value)
        if (value >= 1_000_000_000L) {
            return numberToWords(value / 1_000_000_000L) + " billion " +
                if (value % 1_000_000_000L != 0L) numberToWords(value % 1_000_000_000L) else ""
        }
        if (value >= 1_000_000L) {
            return numberToWords(value / 1_000_000L) + " million " +
                if (value % 1_000_000L != 0L) numberToWords(value % 1_000_000L) else ""
        }
        if (value >= 1000L) {
            return numberToWords(value / 1000L) + " thousand " +
                if (value % 1000L != 0L) numberToWords(value % 1000L) else ""
        }
        if (value >= 100L) {
            return SMALL_WORDS[(value / 100L).toInt()] + " hundred " +
                if (value % 100L != 0L) numberToWords(value % 100L) else ""
        }
        if (value < 20L) return SMALL_WORDS[value.toInt()]
        val tens = (value / 10L).toInt()
        val ones = (value % 10L).toInt()
        return TENS_WORDS[tens] + if (ones > 0) " " + SMALL_WORDS[ones] else ""
    }

    private val ROMAN = listOf(
        1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC",
        50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I",
    )

    fun toRoman(value: Int): String? {
        if (value <= 0 || value > 3999) return null
        var remaining = value
        val out = StringBuilder()
        for ((amount, numeral) in ROMAN) {
            while (remaining >= amount) {
                out.append(numeral)
                remaining -= amount
            }
        }
        return out.toString()
    }

    fun fromRoman(text: String): Int? {
        val input = text.uppercase(Locale.UK).trim()
        if (input.isEmpty() || !input.all { it in "IVXLCDM" }) return null
        var index = 0
        var total = 0
        val pairs = ROMAN.associate { it.second to it.first }
        while (index < input.length) {
            val two = if (index + 2 <= input.length) input.substring(index, index + 2) else ""
            val pairValue = pairs[two]
            if (pairValue != null) {
                total += pairValue
                index += 2
            } else {
                total += pairs[input[index].toString()] ?: return null
                index++
            }
        }
        return total
    }
}
