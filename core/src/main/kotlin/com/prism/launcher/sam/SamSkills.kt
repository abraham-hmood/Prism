package com.prism.launcher.sam

import com.prism.launcher.mathy.Mathy
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sam's built-in skills: the things she can do with no text model installed.
 *
 * ## Why a skill table rather than one big parser
 *
 * Every skill here is a separate entry with its own phrases and its own handler, so adding "set a
 * timer" cannot break "what is my battery", and the whole set is listable: the settings screen can
 * show what Sam can do, and the count is a fact rather than a claim. A single monolithic intent
 * parser would be shorter to write and much harder to keep honest.
 *
 * ## Matching
 *
 * A skill is a candidate when every word of one of its phrases appears, in order, in what the user
 * said, with one edit of tolerance on longer words. The most specific match wins, so "play the
 * radio" beats "play". If nothing matches, [respond] returns null and the caller is free to ask a
 * text model, which is how a local install with no model still handles the common half of what an
 * assistant is for.
 *
 * ## Honesty
 *
 * A skill that needs live data (weather, news, traffic, share prices) says so instead of inventing
 * a number. A skill that acts on the device reports what the device actually returned, so a phone
 * that refused an alarm says it refused rather than claiming success.
 */
object SamSkills {

    data class Skill(val id: String, val name: String, val category: String, val examples: List<String>)

    private const val DEFAULT_FAILURE = "This device cannot do that. It may need a permission, or the feature is not available on this platform."

    /** Everything a handler might need, parsed once per message. */
    private class Ctx(val raw: String) {
        val clean: String = SamNlp.stripFiller(SamNlp.normalise(raw))
        val numbers: List<Double> = SamNlp.numbers(clean)
        val today: LocalDate = LocalDate.now()
        val first: Double? get() = numbers.firstOrNull()
        val second: Double? get() = numbers.getOrNull(1)
        val clock: SamNlp.Clock? get() = SamNlp.clockFriendly(clean)
        val duration: Long? get() = SamNlp.duration(clean)
        val date: LocalDate? get() = SamNlp.date(clean, today)
        val quantity: SamNlp.Quantity? get() = SamNlp.quantity(clean)
        val percent: Double? get() = SamNlp.percent(clean)
        val money: Double? get() = SamNlp.money(clean)
        val recipient: String? get() = SamNlp.recipient(clean)
        val quoted: String? get() = SamNlp.quoted(raw)
        val targetUnit: String? get() = SamNlp.targetUnit(clean)
        val phone: String? get() = SamNlp.phoneNumber(raw)
    }

    private class Entry(val skill: Skill, val keys: List<String>, val run: (Ctx) -> String) {
        /** 0 when none of the phrases are present; higher for a more specific phrase. */
        fun score(text: String): Float {
            var best = 0f
            for (key in keys) {
                if (!SamNlp.containsPhrase(text, key)) continue
                val words = SamNlp.words(key).size
                val value = 0.6f + words * 0.08f + key.length * 0.001f
                if (value > best) best = value
            }
            return best
        }
    }

    private val entries = ArrayList<Entry>()

    private fun say(
        id: String,
        name: String,
        category: String,
        examples: List<String>,
        keys: List<String>,
        reply: (Ctx) -> String,
    ) {
        entries.add(Entry(Skill(id, name, category, examples), keys) { ctx -> reply(ctx) })
    }

    /** Shorthand for "the device did or did not do it". */
    private fun did(ok: Boolean, success: String, failure: String = DEFAULT_FAILURE): String =
        if (ok) success else failure

    init {
        register()
    }

    // ── Registration ───────────────────────────────────────────────────────

    private fun register() {

        // ── Time and date ──────────────────────────────────────────────────

        say(
            "time.now", "The time", "Time and date",
            listOf("What time is it?", "Tell me the time"), listOf("what time is it", "what is the time", "whats the time", "current time", "tell me the time"),
        ) { ctx ->
            val now = LocalTime.now()
            "It is ${SamNlp.Clock(now.hour, now.minute).spoken()}."
        }

        say(
            "date.today", "Today's date", "Time and date",
            listOf("What's the date?", "What day is it?"), listOf("what date is it", "whats the date", "todays date", "what day is it", "whats todays date"),
        ) { ctx ->
            val today = ctx.today
            "Today is ${today.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK)}, ${SamNlp.formatDate(today)}."
        }

        say(
            "date.weekday", "Day of the week", "Time and date",
            listOf("What day of the week is it?"), listOf("what day of the week", "which day of the week"),
        ) { ctx -> "It is ${ctx.today.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK)}." }

        say(
            "date.tomorrow", "Tomorrow's date", "Time and date",
            listOf("What's the date tomorrow?"), listOf("what is tomorrow", "whats tomorrow", "date tomorrow", "tomorrows date"),
        ) { ctx -> "Tomorrow is ${SamNlp.formatDate(ctx.today.plusDays(1))}." }

        say(
            "date.yesterday", "Yesterday's date", "Time and date",
            listOf("What was yesterday's date?"), listOf("yesterday date", "what was yesterday", "yesterdays date"),
        ) { ctx -> "Yesterday was ${SamNlp.formatDate(ctx.today.minusDays(1))}." }

        say(
            "date.week_number", "Week number", "Time and date",
            listOf("What week number is it?"), listOf("week number", "which week are we in"),
        ) { ctx ->
            val week = ctx.today.get(java.time.temporal.WeekFields.ISO.weekOfWeekBasedYear())
            "It is week $week of ${ctx.today.year}."
        }

        say(
            "date.day_of_year", "Day of the year", "Time and date",
            listOf("What day of the year is it?"), listOf("day of the year"),
        ) { ctx -> "It is day ${ctx.today.dayOfYear} of ${ctx.today.lengthOfYear()}." }

        say(
            "date.leap_year", "Leap year check", "Time and date",
            listOf("Is 2028 a leap year?"), listOf("is it a leap year", "leap year", "is a leap year"),
        ) { ctx ->
            val year = ctx.first?.toInt()?.takeIf { it in 1..9999 } ?: ctx.today.year
            val leap = java.time.Year.isLeap(year.toLong())
            if (leap) "$year is a leap year, so February has 29 days." else "$year is not a leap year, so February has 28 days."
        }

        say(
            "date.days_until", "Days until a date", "Time and date",
            listOf("How many days until 25 December?"), listOf("days until", "days till", "how many days until", "how long until"),
        ) { ctx ->
            val target = ctx.date
            if (target == null) {
                "Which date? Say something like, how many days until 25 December."
            } else {
                val days = SamNlp.daysBetween(ctx.today, target)
                when {
                    days == 0L -> "That is today."
                    days > 0 -> "$days ${if (days == 1L) "day" else "days"} until ${SamNlp.formatDate(target)}."
                    else -> "${-days} ${if (days == -1L) "day" else "days"} since ${SamNlp.formatDate(target)}."
                }
            }
        }

        say(
            "date.days_since", "Days since a date", "Time and date",
            listOf("How many days since 1 January?"), listOf("days since", "how many days since"),
        ) { ctx ->
            val target = ctx.date
            if (target == null) {
                "Which date should I count from?"
            } else {
                val days = SamNlp.daysBetween(target, ctx.today)
                "$days ${if (days == 1L) "day" else "days"} since ${SamNlp.formatDate(target)}."
            }
        }

        say(
            "date.age", "Age from a birth year", "Time and date",
            listOf("How old am I if I was born in 1990?"), listOf("how old am i", "my age", "age if i was born"),
        ) { ctx ->
            val year = ctx.first?.toInt()?.takeIf { it in 1900..ctx.today.year }
                ?: return@say "Which year were you born? Say, how old am I if I was born in 1990."
            val age = ctx.today.year - year
            "If you were born in $year, you turn $age this year."
        }

        say(
            "date.zodiac", "Star sign", "Time and date",
            listOf("What is my star sign?"), listOf("zodiac sign", "star sign", "my zodiac", "whats my zodiac"),
        ) { ctx ->
            val birth = ctx.date
            if (birth == null) {
                "Tell me your birthday and I will say. The signs run: Aries, Taurus, Gemini, Cancer, Leo, Virgo, Libra, Scorpio, Sagittarius, Capricorn, Aquarius, Pisces."
            } else {
                val sign = StarSign.of(birth.monthValue, birth.dayOfMonth)
                "Someone born on ${SamNlp.formatDate(birth)} is a $sign."
            }
        }

        say(
            "date.chinese_zodiac", "Chinese zodiac", "Time and date",
            listOf("What is the Chinese zodiac for 1990?"), listOf("chinese zodiac", "chinese year animal"),
        ) { ctx ->
            val year = ctx.first?.toInt()?.takeIf { it in 1900..2100 } ?: ctx.today.year
            val animals = listOf("Rat", "Ox", "Tiger", "Rabbit", "Dragon", "Snake", "Horse", "Goat", "Monkey", "Rooster", "Dog", "Pig")
            val index = Math.floorMod(year - 2020, 12)
            "$year is the year of the ${animals[index]}."
        }

        say(
            "date.until_midnight", "Time until midnight", "Time and date",
            listOf("How long until midnight?"), listOf("until midnight", "till midnight", "before midnight"),
        ) { ctx ->
            val now = LocalTime.now()
            val seconds = (23 - now.hour) * 3600L + (59 - now.minute) * 60L + (60 - now.second)
            "${SamNlp.formatDuration(seconds)} until midnight."
        }

        say(
            "date.add_days", "Date after a number of days", "Time and date",
            listOf("What is the date in 20 days?"), listOf("what will the date be", "what date will it be", "whats the date in", "date in"),
        ) { ctx ->
            val days = ctx.first?.toLong()
            if (days == null) "How many days ahead?" else "In $days days it will be ${SamNlp.formatDate(ctx.today.plusDays(days))}."
        }

        say(
            "date.week_start", "First day of the week", "Time and date",
            listOf("When does the week start?"), listOf("first day of the week", "week start", "when does the week start"),
        ) { "In the United Kingdom and most of Europe the week starts on Monday. In the United States and Canada it is usually Sunday." }

        say(
            "date.month_length", "Days in a month", "Time and date",
            listOf("How many days in February?"), listOf("how many days in", "days in february", "days in this month"),
        ) { ctx ->
            val month = monthNamed(ctx.clean)
            val year = ctx.today.year
            val length = if (month != null) {
                LocalDate.of(year, month, 1).lengthOfMonth()
            } else {
                ctx.today.lengthOfMonth()
            }
            val label = if (month != null) month.name.lowercase(Locale.UK).replaceFirstChar { it.uppercase() } else "This month"
            "$label has $length days in $year."
        }

        say(
            "date.timezone", "Time zone", "Time and date",
            listOf("What time zone am I in?"), listOf("what timezone", "my timezone", "utc offset", "time zone"),
        ) { ctx ->
            val offset = SamDeviceActions.host().utcOffsetMinutes()
            val sign = if (offset < 0) "-" else "+"
            val hours = abs(offset) / 60
            val minutes = abs(offset) % 60
            val tail = if (minutes > 0) String.format(Locale.US, ":%02d", minutes) else ""
            "This device is on UTC$sign$hours$tail."
        }

        say(
            "time.world", "Time in another city", "Time and date",
            listOf("What time is it in Tokyo?"), listOf("time in", "what time is it in", "time at"),
        ) { ctx ->
            val city = cityNamed(ctx.clean)
            if (city == null) {
                "Which city? I know the time in London, Paris, Berlin, Rome, Madrid, Moscow, Dubai, Delhi, Bangkok, Singapore, Beijing, Tokyo, Sydney, Auckland, New York, Chicago, Denver, Los Angeles, Toronto, Mexico City, Sao Paulo, Cairo, Lagos, Nairobi, Johannesburg, Istanbul, Reykjavik and Honolulu."
            } else {
                val offset = CITY_OFFSETS.getValue(city)
                val time = Instant.now().atOffset(ZoneOffset.ofTotalSeconds((offset * 3600).toInt())).toLocalTime()
                "It is ${SamNlp.Clock(time.hour, time.minute).spoken()} in $city. That is standard time; daylight saving may shift it by an hour."
            }
        }

        // ── Alarms and timers ──────────────────────────────────────────────

        say(
            "alarm.set", "Set an alarm", "Alarms and timers",
            listOf("Set an alarm for 7:30", "Wake me at 6"), listOf("set an alarm", "set alarm", "wake me up at", "wake me at", "alarm for"),
        ) { ctx ->
            val clock = ctx.clock ?: return@say "What time should the alarm be for?"
            did(
                SamDeviceActions.host().setAlarm(clock.hour, clock.minute, "Sam alarm"),
                "Alarm set for ${clock.spoken()}.",
            )
        }

        say(
            "alarm.set_tomorrow", "Set an alarm for tomorrow", "Alarms and timers",
            listOf("Set an alarm for tomorrow at 6"), listOf("alarm tomorrow", "wake me tomorrow", "alarm for tomorrow"),
        ) { ctx ->
            val clock = ctx.clock ?: return@say "What time tomorrow should I set the alarm for?"
            did(
                SamDeviceActions.host().setAlarm(clock.hour, clock.minute, "Sam alarm, tomorrow"),
                "Alarm set for ${clock.spoken()} tomorrow.",
            )
        }

        say(
            "alarm.list", "List alarms", "Alarms and timers",
            listOf("Show my alarms"), listOf("list my alarms", "show my alarms", "what alarms", "my alarms", "show alarms"),
        ) {
            did(SamDeviceActions.host().showAlarms(), "Here are your alarms.")
        }

        say(
            "alarm.next", "Next alarm", "Alarms and timers",
            listOf("When is my next alarm?"), listOf("next alarm", "when is my alarm", "my next alarm"),
        ) {
            did(SamDeviceActions.host().showAlarms(), "Your alarms are open, with the next one at the top.")
        }

        say(
            "alarm.delete_all", "Delete all alarms", "Alarms and timers",
            listOf("Delete all my alarms"), listOf("delete all alarms", "cancel all alarms", "clear my alarms", "clear all alarms"),
        ) {
            did(SamDeviceActions.host().showAlarms(), "Your alarms are open. Android gives an assistant no way to delete them itself, so they have to be removed there.")
        }

        say(
            "alarm.snooze", "Snooze an alarm", "Alarms and timers",
            listOf("Snooze"), listOf("snooze"),
        ) {
            did(SamDeviceActions.host().showAlarms(), "Alarms are open. Snooze there, because Prism is not the app ringing.")
        }

        say(
            "timer.set", "Set a timer", "Alarms and timers",
            listOf("Set a timer for 10 minutes"), listOf("set a timer", "set timer", "timer for", "countdown from", "timer of"),
        ) { ctx ->
            val seconds = ctx.duration ?: return@say "How long should the timer be?"
            did(
                SamDeviceActions.host().setTimer(seconds, "Sam timer"),
                "Timer set for ${SamNlp.formatDuration(seconds)}.",
            )
        }

        say(
            "timer.label", "Set a named timer", "Alarms and timers",
            listOf("Set a timer for 20 minutes called pasta"), listOf("timer called", "timer named", "timer for the", "timer labelled"),
        ) { ctx ->
            val seconds = ctx.duration ?: return@say "How long should the timer be?"
            val label = ctx.quoted ?: ctx.clean.substringAfter("called", "").trim().ifBlank { "Sam timer" }
            did(
                SamDeviceActions.host().setTimer(seconds, label),
                "Timer set for ${SamNlp.formatDuration(seconds)}, labelled $label.",
            )
        }

        say(
            "timer.list", "List timers", "Alarms and timers",
            listOf("Show my timers"), listOf("list my timers", "show timers", "show my timers", "my timers"),
        ) {
            did(SamDeviceActions.host().showTimers(), "Here are your timers.")
        }

        say(
            "timer.cancel", "Cancel a timer", "Alarms and timers",
            listOf("Cancel the timer"), listOf("cancel the timer", "cancel timer", "stop the timer", "delete timer"),
        ) {
            did(SamDeviceActions.host().showTimers(), "Your timers are open, where the running ones can be stopped.")
        }

        say(
            "timer.pause", "Pause a timer", "Alarms and timers",
            listOf("Pause the timer"), listOf("pause the timer", "pause timer"),
        ) {
            did(SamDeviceActions.host().showTimers(), "Timers are open so you can pause the one you mean.")
        }

        say(
            "timer.resume", "Resume a timer", "Alarms and timers",
            listOf("Resume the timer"), listOf("resume the timer", "resume timer", "restart the timer"),
        ) {
            did(SamDeviceActions.host().showTimers(), "Timers are open so you can resume the one you mean.")
        }

        say(
            "stopwatch.start", "Start a stopwatch", "Alarms and timers",
            listOf("Start a stopwatch"), listOf("start a stopwatch", "start stopwatch", "stopwatch"),
        ) {
            did(SamDeviceActions.host().startStopwatch(), "Stopwatch started.")
        }

        say(
            "stopwatch.stop", "Stop the stopwatch", "Alarms and timers",
            listOf("Stop the stopwatch"), listOf("stop the stopwatch", "stop stopwatch", "stop the clock"),
        ) {
            did(SamDeviceActions.host().showTimers(), "The stopwatch is in your clock app, which I have opened.")
        }

        say(
            "stopwatch.lap", "Record a lap", "Alarms and timers",
            listOf("Record a lap"), listOf("stopwatch lap", "lap time", "record a lap"),
        ) {
            did(SamDeviceActions.host().showTimers(), "Your stopwatch is open so you can take the lap there.")
        }

        say(
            "pomodoro.start", "Start a pomodoro", "Alarms and timers",
            listOf("Start a pomodoro"), listOf("start a pomodoro", "pomodoro timer", "pomodoro"),
        ) { ctx ->
            val seconds = ctx.duration ?: 25 * 60L
            did(
                SamDeviceActions.host().setTimer(seconds, "Pomodoro"),
                "Pomodoro started: ${SamNlp.formatDuration(seconds)} of focus. I will not interrupt it.",
            )
        }

        say(
            "alarm.in", "Alarm after a delay", "Alarms and timers",
            listOf("Wake me in 20 minutes"), listOf("alarm in", "wake me in", "alarm me in"),
        ) { ctx ->
            val seconds = ctx.duration ?: return@say "In how long should I wake you?"
            val at = Instant.now().plusSeconds(seconds).atOffset(ZoneOffset.ofTotalSeconds(SamDeviceActions.host().utcOffsetMinutes() * 60)).toLocalTime()
            did(
                SamDeviceActions.host().setAlarm(at.hour, at.minute, "Sam alarm"),
                "Alarm set for ${SamNlp.Clock(at.hour, at.minute).spoken()}, which is ${SamNlp.formatDuration(seconds)} from now.",
            )
        }

        // ── Maths ──────────────────────────────────────────────────────────

        say(
            "math.calculate", "Arithmetic", "Maths",
            listOf("What is 12 plus 9?", "What is 8 times 7?"), listOf("plus", "minus", "times", "divided by", "multiplied by", "calculate", "what is the sum of", "subtract"),
        ) { ctx ->
            val value = arithmetic(ctx.clean)
            if (value == null) "Give me the sum, for example, what is 12 plus 9." else "${SamNlp.format(value)}."
        }

        say(
            "math.percent_of", "Percentage of a number", "Maths",
            listOf("What is 20 percent of 80?"), listOf("percent of", "percentage of"),
        ) { ctx ->
            // TWO QUESTIONS WEAR THE SAME WORDS. "What percent of 80 is 20" asks for the share,
            // while "what is 20 percent of 80" asks for the amount. The skill with the shorter
            // phrase used to win both, so the share question was answered as an amount and came
            // back as 400 percent. The form of the sentence decides which sum to do.
            val askingShare = ctx.clean.contains("what percent of") ||
                ctx.clean.contains("what percentage of")
            val numbers = ctx.numbers
            if (askingShare) {
                val whole = numbers.getOrNull(0)
                val part = numbers.getOrNull(1)
                if (whole == null || part == null || whole == 0.0) {
                    "Say it like, what percent of 80 is 20."
                } else {
                    "${SamNlp.format(part / whole * 100)} percent."
                }
            } else {
                val percent = ctx.percent ?: numbers.firstOrNull()
                val base = if (ctx.percent != null) numbers.firstOrNull() else numbers.getOrNull(1)
                if (percent == null || base == null) {
                    "Say it like, what is 20 percent of 80."
                } else {
                    "${SamNlp.format(percent)} percent of ${SamNlp.format(base)} is ${SamNlp.format(base * percent / 100)}."
                }
            }
        }

        say(
            "math.what_percent", "Percentage one number is of another", "Maths",
            listOf("What percent of 80 is 20?"), listOf("what percent of", "what percentage of"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Say it like, what percent of 80 is 20."
            // THE OTHER FORM. "What is 20 percent of 80" also contains "percent of", and because
            // this skill's key is longer it used to win that question and answer 400 percent.
            // The sentence, not the score, says which sum is wanted.
            if (!ctx.clean.contains("what percent of") && !ctx.clean.contains("what percentage of")) {
                val percent = ctx.percent ?: numbers[0]
                val base = numbers.getOrNull(1)
                return@say if (base == null) "Say it like, what is 20 percent of 80." else
                    "${SamNlp.format(percent)} percent of ${SamNlp.format(base)} is " +
                        "${SamNlp.format(base * percent / 100)}."
            }
            val of = numbers[0]
            val value = numbers[1]
            if (of == 0.0) "That has no answer, because the whole is zero." else "${SamNlp.format(value / of * 100)} percent."
        }

        say(
            "math.increase", "Increase by a percentage", "Maths",
            listOf("Increase 200 by 15 percent"), listOf("increase by", "increased by", "add percent to"),
        ) { ctx ->
            val numbers = ctx.numbers
            val value = numbers.firstOrNull() ?: return@say "Which number should I increase?"
            val percent = ctx.percent ?: numbers.getOrNull(1) ?: return@say "By what percentage?"
            "${SamNlp.format(value)} increased by ${SamNlp.format(percent)} percent is ${SamNlp.format(value * (1 + percent / 100))}."
        }

        say(
            "math.decrease", "Decrease by a percentage", "Maths",
            listOf("Decrease 200 by 15 percent"), listOf("decrease by", "decreased by", "reduce by", "minus percent"),
        ) { ctx ->
            val numbers = ctx.numbers
            val value = numbers.firstOrNull() ?: return@say "Which number should I reduce?"
            val percent = ctx.percent ?: numbers.getOrNull(1) ?: return@say "By what percentage?"
            "${SamNlp.format(value)} decreased by ${SamNlp.format(percent)} percent is ${SamNlp.format(value * (1 - percent / 100))}."
        }

        say(
            "math.average", "Average", "Maths",
            listOf("What is the average of 4, 8 and 9?"), listOf("average of", "mean of"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.isEmpty()) "Which numbers should I average?" else "The average is ${SamNlp.format(numbers.average())}."
        }

        say(
            "math.square_root", "Square root", "Maths",
            listOf("What is the square root of 81?"), listOf("square root of", "square root"),
        ) { ctx ->
            val value = ctx.first ?: return@say "Which number?"
            if (value < 0) "A negative number has no real square root." else "The square root of ${SamNlp.format(value)} is ${SamNlp.format(sqrt(value))}."
        }

        say(
            "math.power", "Powers", "Maths",
            listOf("What is 2 to the power of 10?"), listOf("to the power of", "squared", "cubed", "power of"),
        ) { ctx ->
            val numbers = ctx.numbers
            val base = numbers.firstOrNull() ?: return@say "Which number should I raise?"
            val exponent = when {
                ctx.clean.contains("squared") -> 2.0
                ctx.clean.contains("cubed") -> 3.0
                else -> numbers.getOrNull(1)
            } ?: return@say "To what power?"
            "${SamNlp.format(base)} to the power of ${SamNlp.format(exponent)} is ${SamNlp.format(base.pow(exponent))}."
        }

        say(
            "math.factorial", "Factorial", "Maths",
            listOf("What is 5 factorial?"), listOf("factorial"),
        ) { ctx ->
            val n = ctx.first?.toInt() ?: return@say "Which number's factorial?"
            if (n < 0 || n > 20) return@say "I can do factorials from 0 to 20."
            var total = 1.0
            for (i in 2..n) total *= i
            "$n factorial is ${SamNlp.format(total)}."
        }

        say(
            "math.prime", "Prime check", "Maths",
            listOf("Is 97 prime?"), listOf("is it prime", "is a prime", "prime number", "is prime"),
        ) { ctx ->
            val n = ctx.first?.toInt() ?: return@say "Which number should I check?"
            if (n < 2) return@say "$n is not prime."
            var factor = 0
            var i = 2
            while (i * i <= n) {
                if (n % i == 0) {
                    factor = i
                    break
                }
                i++
            }
            if (factor == 0) "$n is prime." else "$n is not prime: it is $factor times ${n / factor}."
        }

        say(
            "math.gcd", "Greatest common divisor", "Maths",
            listOf("What is the greatest common divisor of 24 and 36?"), listOf("greatest common divisor", "highest common factor", "gcd"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Give me two whole numbers."
            var a = abs(numbers[0].toLong())
            var b = abs(numbers[1].toLong())
            while (b != 0L) {
                val t = b
                b = a % b
                a = t
            }
            "The greatest common divisor is $a."
        }

        say(
            "math.lcm", "Lowest common multiple", "Maths",
            listOf("What is the lowest common multiple of 4 and 6?"), listOf("lowest common multiple", "least common multiple", "lcm"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Give me two whole numbers."
            val a = abs(numbers[0].toLong())
            val b = abs(numbers[1].toLong())
            if (a == 0L || b == 0L) return@say "Zero has no multiple to share."
            var x = a
            var y = b
            while (y != 0L) {
                val t = y
                y = x % y
                x = t
            }
            "The lowest common multiple is ${a / x * b}."
        }

        say(
            "math.round", "Round a number", "Maths",
            listOf("Round 3.7"), listOf("round off", "round to", "round"),
        ) { ctx ->
            val value = ctx.first ?: return@say "Which number should I round?"
            val places = ctx.numbers.getOrNull(1)?.toInt()
            if (places != null && places in 0..6) {
                val factor = 10.0.pow(places)
                "That is ${SamNlp.format((value * factor).roundToLong() / factor)}."
            } else {
                "That rounds to ${value.roundToLong()}."
            }
        }

        say(
            "math.absolute", "Absolute value", "Maths",
            listOf("What is the absolute value of minus 7?"), listOf("absolute value", "modulus"),
        ) { ctx ->
            val value = ctx.first ?: return@say "Which number?"
            "The absolute value is ${SamNlp.format(abs(value))}."
        }

        say(
            "math.sine", "Sine", "Maths",
            listOf("What is the sine of 30 degrees?"), listOf("sine of", "sin of"),
        ) { ctx ->
            val value = ctx.first ?: return@say "Which angle, in degrees?"
            "The sine of ${SamNlp.format(value)} degrees is ${SamNlp.format(sin(Math.toRadians(value)))}."
        }

        say(
            "math.cosine", "Cosine", "Maths",
            listOf("What is the cosine of 60 degrees?"), listOf("cosine of", "cos of"),
        ) { ctx ->
            val value = ctx.first ?: return@say "Which angle, in degrees?"
            "The cosine of ${SamNlp.format(value)} degrees is ${SamNlp.format(cos(Math.toRadians(value)))}."
        }

        say(
            "math.tangent", "Tangent", "Maths",
            listOf("What is the tangent of 45 degrees?"), listOf("tangent of", "tan of"),
        ) { ctx ->
            val value = ctx.first ?: return@say "Which angle, in degrees?"
            val answer = kotlin.math.tan(Math.toRadians(value))
            if (abs(answer) > 1e9) "That angle has no finite tangent." else "The tangent of ${SamNlp.format(value)} degrees is ${SamNlp.format(answer)}."
        }

        say(
            "math.logarithm", "Logarithm", "Maths",
            listOf("What is the logarithm of 1000?"), listOf("logarithm of", "log of", "log base"),
        ) { ctx ->
            val value = ctx.first ?: return@say "Which number?"
            if (value <= 0) return@say "A logarithm needs a positive number."
            "The base 10 logarithm of ${SamNlp.format(value)} is ${SamNlp.format(ln(value) / ln(10.0))}."
        }

        say(
            "math.fibonacci", "Fibonacci", "Maths",
            listOf("What is the 10th Fibonacci number?"), listOf("fibonacci"),
        ) { ctx ->
            val n = ctx.first?.toInt() ?: return@say "Which position in the sequence?"
            if (n < 1 || n > 90) return@say "I can do positions 1 to 90."
            var a = 0L
            var b = 1L
            for (i in 1 until n) {
                val t = a + b
                a = b
                b = t
            }
            "Fibonacci number $n is $b."
        }

        say(
            "math.permutations", "Permutations", "Maths",
            listOf("How many permutations of 3 from 5?"), listOf("permutations of", "permutation"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Give me the number of items and how many you take."
            val n = numbers[0].toInt()
            val r = numbers[1].toInt()
            if (n < 0 || r < 0 || r > n) return@say "Taking $r from $n is not possible."
            var total = 1.0
            for (i in 0 until r) total *= (n - i)
            "There are ${SamNlp.format(total)} permutations."
        }

        say(
            "math.combinations", "Combinations", "Maths",
            listOf("How many combinations of 2 from 5?"), listOf("combinations of", "combination"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Give me the number of items and how many you choose."
            val n = numbers[0].toInt()
            val r = numbers[1].toInt()
            if (n < 0 || r < 0 || r > n) return@say "Choosing $r from $n is not possible."
            var top = 1.0
            var bottom = 1.0
            for (i in 0 until r) {
                top *= (n - i)
                bottom *= (i + 1)
            }
            "There are ${SamNlp.format(top / bottom)} combinations."
        }

        say(
            "math.percentage_change", "Percentage change", "Maths",
            listOf("What is the percentage change from 80 to 100?"), listOf("percentage change", "percent change"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Give me the old value and the new one."
            val from = numbers[0]
            val to = numbers[1]
            if (from == 0.0) return@say "The old value cannot be zero."
            val change = (to - from) / from * 100
            val direction = if (change >= 0) "increase" else "decrease"
            "That is a ${SamNlp.format(abs(change))} percent $direction."
        }

        say(
            "math.remainder", "Remainder", "Maths",
            listOf("What is the remainder of 17 divided by 5?"), listOf("remainder of", "modulo", "mod of"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Give me the number and the divisor."
            val divisor = numbers[1]
            if (divisor == 0.0) return@say "Division by zero has no remainder."
            "The remainder is ${SamNlp.format(numbers[0] % divisor)}."
        }

        // ── Maths with Mathy ───────────────────────────────────────────────
        //
        // Every skill above answers one shape of question with one formula. These hand the
        // expression to Mathy, the symbolic engine ported from the Mathy project, which does what
        // a formula cannot: keep an unknown symbolic, solve for it, and differentiate and
        // integrate. They work with no model installed, which is the point of this section.

        say(
            "math.mathy_derivative", "Derivatives", "Maths",
            listOf(
                "What is the derivative of x^3 + 5 * x^2 + 12 with respect to x?",
                "Differentiate (2 * x + 5)^3 with respect to x",
            ),
            listOf("derivative of", "differentiate the", "differentiate", "rate of change of", "gradient of"),
        ) { ctx -> mathy(ctx.raw, "the derivative") }

        say(
            "math.mathy_integral", "Integrals", "Maths",
            listOf(
                "What is the integral of 3 * x^2 + 4 * x + 10 with respect to x?",
                "Integrate 4 * x^3 - 6 * x^2 from 1 to 4 with respect to x",
            ),
            listOf("integral of", "integrate the", "integrate", "antiderivative of"),
        ) { ctx -> mathy(ctx.raw, "the integral") }

        say(
            "math.mathy_solve", "Solve an equation", "Maths",
            listOf("Solve 3 * x + 6 = 21", "Solve for x in 5 * x - 10 = 35"),
            listOf("solve for", "solve the equation", "solve this equation", "solve"),
        ) { ctx -> mathy(ctx.raw, "the equation") }

        say(
            "math.mathy_simplify", "Simplify an expression", "Maths",
            listOf("Simplify (x + 1)^2 + (x - 1)^2", "Expand 4 * x - 2 * x + 7"),
            listOf("simplify the expression", "simplify this", "expand the expression", "simplify"),
        ) { ctx -> mathy(ctx.raw, "the expression") }

        say(
            "math.mathy_evaluate", "Substitute into an expression", "Maths",
            listOf("Evaluate x^2 + 2 * x when x is 3"),
            listOf("evaluate the expression", "substitute into", "value of the expression"),
        ) { ctx -> mathy(ctx.raw, "the expression") }

        say(
            "math.mathy", "A calculation through Mathy", "Maths",
            listOf("Use Mathy for (x + 1)^3 - (x - 1)^3", "In Mathy, solve 4 * x - 7 = 21"),
            listOf("use mathy", "with mathy", "in mathy", "through mathy"),
        ) { ctx ->
            val body = ctx.raw
                .replace(Regex("(?i)\\b(?:use|with|in|through) mathy\\b"), " ")
                .trim()
                .trimStart(':', ',', '-', ' ')
            val answer = Mathy.ask(body)
            when {
                answer != null -> answer.text
                body.isBlank() -> "Give me the maths after the word Mathy, for example: use Mathy for 3 * x + 6 = 21."
                else -> Mathy.run(body).display().ifBlank { "Mathy could not read that." }
            }
        }

        // ── Conversions ────────────────────────────────────────────────────

        conversion("conv.km_miles", "Kilometres to miles", "km", "mile", listOf("km to miles", "kilometres to miles", "kilometers to miles", "kilometres in miles"))
        conversion("conv.miles_km", "Miles to kilometres", "mile", "km", listOf("miles to km", "miles to kilometres", "miles to kilometers", "miles in km"))
        conversion("conv.m_ft", "Metres to feet", "m", "ft", listOf("metres to feet", "meters to feet", "m to ft"))
        conversion("conv.ft_m", "Feet to metres", "ft", "m", listOf("feet to metres", "feet to meters", "ft to m"))
        conversion("conv.cm_inches", "Centimetres to inches", "cm", "inch", listOf("cm to inches", "centimetres to inches", "centimeters to inches"))
        conversion("conv.inches_cm", "Inches to centimetres", "inch", "cm", listOf("inches to cm", "inches to centimetres", "inches to centimeters"))
        conversion("conv.kg_lb", "Kilograms to pounds", "kg", "lb", listOf("kg to pounds", "kilograms to pounds", "kilos to pounds", "kg to lbs"))
        conversion("conv.lb_kg", "Pounds to kilograms", "lb", "kg", listOf("pounds to kg", "pounds to kilograms", "lbs to kg"))
        conversion("conv.stone_kg", "Stone to kilograms", "stone", "kg", listOf("stone to kg", "stone to kilograms"))
        conversion("conv.kg_stone", "Kilograms to stone", "kg", "stone", listOf("kg to stone", "kilograms to stone"))
        conversion("conv.oz_g", "Ounces to grams", "oz", "g", listOf("ounces to grams", "oz to grams"))
        conversion("conv.g_oz", "Grams to ounces", "g", "oz", listOf("grams to ounces", "g to oz"))
        conversion("conv.l_gallon", "Litres to gallons", "l", "gallon", listOf("litres to gallons", "liters to gallons", "l to gallons"))
        conversion("conv.gallon_l", "Gallons to litres", "gallon", "l", listOf("gallons to litres", "gallons to liters"))
        conversion("conv.ml_cups", "Millilitres to cups", "ml", "cup", listOf("ml to cups", "millilitres to cups", "milliliters to cups"))
        conversion("conv.cups_ml", "Cups to millilitres", "cup", "ml", listOf("cups to ml", "cups to millilitres", "cups to milliliters"))
        conversion("conv.tbsp_ml", "Tablespoons to millilitres", "tbsp", "ml", listOf("tablespoons to ml", "tbsp to ml"))
        conversion("conv.tsp_ml", "Teaspoons to millilitres", "tsp", "ml", listOf("teaspoons to ml", "tsp to ml"))
        conversion("conv.c_f", "Celsius to Fahrenheit", "c", "f", listOf("celsius to fahrenheit", "c to f", "centigrade to fahrenheit"))
        conversion("conv.f_c", "Fahrenheit to Celsius", "f", "c", listOf("fahrenheit to celsius", "f to c", "fahrenheit to centigrade"))
        conversion("conv.mph_kph", "Miles per hour to kilometres per hour", "mph", "kph", listOf("mph to kph", "miles per hour to kmh", "mph to kmh"))
        conversion("conv.kph_mph", "Kilometres per hour to miles per hour", "kph", "mph", listOf("kph to mph", "kmh to mph", "kilometres per hour to mph"))
        conversion("conv.gb_mb", "Gigabytes to megabytes", "gb", "mb", listOf("gb to mb", "gigabytes to megabytes"))
        conversion("conv.mb_gb", "Megabytes to gigabytes", "mb", "gb", listOf("mb to gb", "megabytes to gigabytes"))
        conversion("conv.acre_m2", "Acres to square metres", "acre", "m2", listOf("acres to square metres", "acres to square meters"))
        conversion("conv.hectare_acre", "Hectares to acres", "hectare", "acre", listOf("hectares to acres"))
        conversion("conv.hours_minutes", "Hours to minutes", "h", "min", listOf("hours to minutes", "hours in minutes"))
        conversion("conv.minutes_hours", "Minutes to hours", "min", "h", listOf("minutes to hours", "minutes in hours"))
        conversion("conv.kg_grams", "Kilograms to grams", "kg", "g", listOf("kg to grams", "kilograms to grams", "kilos to grams"))
        conversion("conv.km_m", "Kilometres to metres", "km", "m", listOf("km to metres", "km to meters", "kilometres to metres"))
        conversion("conv.data_mb_kb", "Megabytes to kilobytes", "mb", "kb", listOf("mb to kb", "megabytes to kilobytes"))
        conversion("conv.data_tb_gb", "Terabytes to gigabytes", "tb", "gb", listOf("tb to gb", "terabytes to gigabytes"))
        conversion("conv.sqft_m2", "Square feet to square metres", "sqft", "m2", listOf("square feet to square metres", "sqft to square metres"))
        conversion("conv.km2_acres", "Square kilometres to acres", "km2", "acre", listOf("square kilometres to acres", "square kilometers to acres"))
        conversion("conv.yard_m", "Yards to metres", "yard", "m", listOf("yards to metres", "yards to meters"))
        conversion("conv.mm_inches", "Millimetres to inches", "mm", "inch", listOf("mm to inches", "millimetres to inches", "millimeters to inches"))

        say(
            "conv.currency_usd_eur", "Dollars to euros", "Conversions",
            listOf("Convert 50 dollars to euros"), listOf("dollars to euros", "usd to eur", "dollars in euros"),
        ) { ctx ->
            val amount = ctx.money ?: ctx.first ?: 1.0
            "About ${SamNlp.format(amount * FX_USD_EUR)} euros at an offline reference rate of ${SamNlp.format(FX_USD_EUR)} dollars to the euro. This is not a live rate, so check before spending."
        }

        say(
            "conv.currency_eur_usd", "Euros to dollars", "Conversions",
            listOf("Convert 50 euros to dollars"), listOf("euros to dollars", "eur to usd", "euros in dollars"),
        ) { ctx ->
            val amount = ctx.money ?: ctx.first ?: 1.0
            "About ${SamNlp.format(amount * FX_EUR_USD)} dollars at an offline reference rate of ${SamNlp.format(FX_EUR_USD)} dollars to the euro. This is not a live rate, so check before spending."
        }

        say(
            "conv.currency_gbp_usd", "Pounds to dollars", "Conversions",
            listOf("Convert 20 pounds to dollars"), listOf("pounds to dollars", "gbp to usd", "quid in dollars"),
        ) { ctx ->
            val amount = ctx.money ?: ctx.first ?: 1.0
            "About ${SamNlp.format(amount * FX_GBP_USD)} dollars at an offline reference rate of ${SamNlp.format(FX_GBP_USD)} dollars to the pound. This is not a live rate, so check before spending."
        }

        say(
            "conv.currency_usd_gbp", "Dollars to pounds", "Conversions",
            listOf("Convert 20 dollars to pounds"), listOf("dollars to pounds", "usd to gbp", "dollars in pounds"),
        ) { ctx ->
            val amount = ctx.money ?: ctx.first ?: 1.0
            "About ${SamNlp.format(amount * FX_USD_GBP)} pounds at an offline reference rate of ${SamNlp.format(FX_USD_GBP)} pounds to the dollar. This is not a live rate, so check before spending."
        }

        say(
            "conv.gas_mark", "Gas mark to Celsius", "Conversions",
            listOf("What is gas mark 4 in Celsius?"), listOf("gas mark", "gas mark to celsius"),
        ) { ctx ->
            val mark = ctx.first?.toInt()
            if (mark == null || mark !in 1..9) return@say "Which gas mark, from 1 to 9?"
            val celsius = GAS_MARKS[mark - 1]
            "Gas mark $mark is $celsius degrees Celsius, or ${SamNlp.format(celsius * 9.0 / 5.0 + 32)} degrees Fahrenheit."
        }

        say(
            "conv.oven_fan", "Fan oven to conventional", "Conversions",
            listOf("Convert 200 fan to conventional"), listOf("fan oven", "fan to conventional", "conventional oven"),
        ) { ctx ->
            val value = ctx.first
            if (value == null) "Which temperature?" else "A fan oven at ${SamNlp.format(value)} degrees is about ${SamNlp.format(value + 20)} in a conventional oven."
        }

        // ── Device control ─────────────────────────────────────────────────

        say(
            "device.wifi_on", "Turn Wi-Fi on", "Device",
            listOf("Turn on Wi-Fi"), listOf("turn on wifi", "enable wifi", "wifi on", "switch on wifi"),
        ) { did(SamDeviceActions.host().setWifi(true), "Wi-Fi is on.") }

        say(
            "device.wifi_off", "Turn Wi-Fi off", "Device",
            listOf("Turn off Wi-Fi"), listOf("turn off wifi", "disable wifi", "wifi off", "switch off wifi"),
        ) { did(SamDeviceActions.host().setWifi(false), "Wi-Fi is off.") }

        say(
            "device.bluetooth_on", "Turn Bluetooth on", "Device",
            listOf("Turn on Bluetooth"), listOf("turn on bluetooth", "enable bluetooth", "bluetooth on"),
        ) { did(SamDeviceActions.host().setBluetooth(true), "Bluetooth is on.") }

        say(
            "device.bluetooth_off", "Turn Bluetooth off", "Device",
            listOf("Turn off Bluetooth"), listOf("turn off bluetooth", "disable bluetooth", "bluetooth off"),
        ) { did(SamDeviceActions.host().setBluetooth(false), "Bluetooth is off.") }

        say(
            "device.airplane_on", "Airplane mode on", "Device",
            listOf("Turn on airplane mode"), listOf("turn on airplane mode", "enable airplane mode", "flight mode on", "airplane mode on"),
        ) { did(SamDeviceActions.host().setAirplane(true), "Airplane mode is on.") }

        say(
            "device.airplane_off", "Airplane mode off", "Device",
            listOf("Turn off airplane mode"), listOf("turn off airplane mode", "disable airplane mode", "airplane mode off"),
        ) { did(SamDeviceActions.host().setAirplane(false), "Airplane mode is off.") }

        say(
            "device.torch_on", "Turn the torch on", "Device",
            listOf("Turn on the torch"), listOf("turn on the torch", "turn on the flashlight", "torch on", "flashlight on"),
        ) { did(SamDeviceActions.host().setFlashlight(true), "The torch is on.") }

        say(
            "device.torch_off", "Turn the torch off", "Device",
            listOf("Turn off the torch"), listOf("turn off the torch", "turn off the flashlight", "torch off", "flashlight off"),
        ) { did(SamDeviceActions.host().setFlashlight(false), "The torch is off.") }

        say(
            "device.volume_set", "Set the volume", "Device",
            listOf("Set the volume to 40 percent"), listOf("set the volume to", "set volume to", "volume to"),
        ) { ctx ->
            val value = ctx.percent?.toInt() ?: ctx.first?.toInt() ?: return@say "What volume, from 0 to 100?"
            did(SamDeviceActions.host().setVolume(value), "Volume set to $value percent.")
        }

        say(
            "device.volume_up", "Turn the volume up", "Device",
            listOf("Turn the volume up"), listOf("turn up the volume", "volume up", "louder"),
        ) { did(SamDeviceActions.host().setVolume(80), "Volume raised.") }

        say(
            "device.volume_down", "Turn the volume down", "Device",
            listOf("Turn the volume down"), listOf("turn down the volume", "volume down", "quieter"),
        ) { did(SamDeviceActions.host().setVolume(30), "Volume lowered.") }

        say(
            "device.mute", "Mute", "Device",
            listOf("Mute"), listOf("mute", "silence the volume"),
        ) { did(SamDeviceActions.host().setVolume(0), "Muted.") }

        say(
            "device.brightness", "Set the brightness", "Device",
            listOf("Set the brightness to 50 percent"), listOf("set the brightness", "brightness to", "screen brightness"),
        ) { ctx ->
            val value = ctx.percent?.toInt() ?: ctx.first?.toInt() ?: return@say "What brightness, from 0 to 100?"
            did(SamDeviceActions.host().setBrightness(value), "Brightness set to $value percent.")
        }

        say(
            "device.brightness_up", "Brighten the screen", "Device",
            listOf("Brighten the screen"), listOf("brighten the screen", "brighter", "brightness up"),
        ) { did(SamDeviceActions.host().setBrightness(90), "Screen brightened.") }

        say(
            "device.dnd_on", "Do not disturb on", "Device",
            listOf("Turn on do not disturb"), listOf("do not disturb on", "turn on do not disturb", "silence notifications"),
        ) { did(SamDeviceActions.host().setDoNotDisturb(true), "Do not disturb is on.") }

        say(
            "device.dnd_off", "Do not disturb off", "Device",
            listOf("Turn off do not disturb"), listOf("do not disturb off", "turn off do not disturb", "allow notifications"),
        ) { did(SamDeviceActions.host().setDoNotDisturb(false), "Do not disturb is off.") }

        say(
            "device.rotation_lock", "Lock the rotation", "Device",
            listOf("Lock the rotation"), listOf("lock the rotation", "rotation lock", "stop rotating"),
        ) { did(SamDeviceActions.host().setRotationLock(true), "Rotation locked.") }

        say(
            "device.rotation_unlock", "Unlock the rotation", "Device",
            listOf("Unlock the rotation"), listOf("unlock the rotation", "allow rotation", "auto rotate on"),
        ) { did(SamDeviceActions.host().setRotationLock(false), "Rotation unlocked.") }

        say(
            "device.battery", "Battery level", "Device",
            listOf("How much battery do I have?"), listOf("battery level", "how much battery", "battery percentage", "my battery"),
        ) { ctx ->
            val level = SamDeviceActions.host().batteryPercent()
            when {
                level < 0 -> "This device does not report its battery to Prism."
                level <= 15 -> "The battery is at $level percent, which is low. Charge it when you can."
                else -> "The battery is at $level percent."
            }
        }

        say(
            "device.charging", "Charging state", "Device",
            listOf("Am I charging?"), listOf("am i charging", "is it charging", "charging status"),
        ) { ctx ->
            if (SamDeviceActions.host().isCharging()) "Yes, this device is charging." else "No, this device is running on its battery."
        }

        say(
            "device.storage", "Free storage", "Device",
            listOf("How much storage is free?"), listOf("free storage", "storage space", "disk space", "storage left"),
        ) { ctx ->
            val bytes = SamDeviceActions.host().storageFreeBytes()
            if (bytes < 0) "This device does not report free storage to Prism." else "There is ${SamNlp.format(bytes / 1_000_000_000.0)} gigabytes free."
        }

        say(
            "device.name", "Device name", "Device",
            listOf("What device is this?"), listOf("my device name", "what device is this", "device name"),
        ) { ctx ->
            val name = SamDeviceActions.host().deviceName()
            if (name.isBlank()) "This device does not report a name." else "This device is called $name."
        }

        say(
            "device.lock", "Lock the screen", "Device",
            listOf("Lock the screen"), listOf("lock the screen", "lock my phone", "lock the device"),
        ) { did(SamDeviceActions.host().lockScreen(), "Screen locked.") }

        say(
            "device.screenshot", "Take a screenshot", "Device",
            listOf("Take a screenshot"), listOf("take a screenshot", "screenshot", "screen capture"),
        ) { did(SamDeviceActions.host().takeScreenshot(), "Screenshot taken.") }

        say(
            "device.settings_wifi", "Open Wi-Fi settings", "Device",
            listOf("Open Wi-Fi settings"), listOf("open wifi settings", "wifi settings", "network settings"),
        ) { did(SamDeviceActions.host().openSetting("wifi"), "Wi-Fi settings are open.") }

        say(
            "device.settings_bluetooth", "Open Bluetooth settings", "Device",
            listOf("Open Bluetooth settings"), listOf("open bluetooth settings", "bluetooth settings"),
        ) { did(SamDeviceActions.host().openSetting("bluetooth"), "Bluetooth settings are open.") }

        say(
            "device.settings_battery", "Open battery settings", "Device",
            listOf("Open battery settings"), listOf("open battery settings", "battery settings"),
        ) { did(SamDeviceActions.host().openSetting("battery"), "Battery settings are open.") }

        say(
            "device.settings_display", "Open display settings", "Device",
            listOf("Open display settings"), listOf("open display settings", "display settings"),
        ) { did(SamDeviceActions.host().openSetting("display"), "Display settings are open.") }

        say(
            "device.settings_sound", "Open sound settings", "Device",
            listOf("Open sound settings"), listOf("open sound settings", "sound settings", "audio settings"),
        ) { did(SamDeviceActions.host().openSetting("sound"), "Sound settings are open.") }

        say(
            "device.settings_storage", "Open storage settings", "Device",
            listOf("Open storage settings"), listOf("open storage settings", "storage settings"),
        ) { did(SamDeviceActions.host().openSetting("storage"), "Storage settings are open.") }

        say(
            "device.settings_location", "Open location settings", "Device",
            listOf("Open location settings"), listOf("open location settings", "location settings"),
        ) { did(SamDeviceActions.host().openSetting("location"), "Location settings are open.") }

        say(
            "device.settings_datetime", "Open date and time settings", "Device",
            listOf("Open date and time settings"), listOf("open date settings", "open time settings", "date and time settings"),
        ) { did(SamDeviceActions.host().openSetting("datetime"), "Date and time settings are open.") }

        say(
            "device.settings_apps", "Open app settings", "Device",
            listOf("Open app settings"), listOf("open app settings", "application settings"),
        ) { did(SamDeviceActions.host().openSetting("apps"), "App settings are open.") }

        // ── Communication ──────────────────────────────────────────────────

        say(
            "call.contact", "Call somebody", "Communication",
            listOf("Call mum", "Call Alice"), listOf("call", "dial", "phone"),
        ) { ctx ->
            val who = ctx.recipient?.takeIf { it.isNotBlank() && it != "it" && it != "this" }
            if (who == null) {
                "Who should I call?"
            } else {
                did(SamDeviceActions.host().call(who), "Calling $who.")
            }
        }

        say(
            "call.number", "Call a number", "Communication",
            listOf("Call 07700 900123"), listOf("call this number", "dial the number", "phone number"),
        ) { ctx ->
            val number = ctx.phone
            if (number == null) "Which number should I dial?" else did(SamDeviceActions.host().call(number), "Dialling $number.")
        }

        say(
            "call.redial", "Redial", "Communication",
            listOf("Redial"), listOf("redial", "call back", "call the last number"),
        ) { did(SamDeviceActions.host().showRecents(), "Your recent calls are open, with the last one at the top.") }

        say(
            "call.recents", "Recent calls", "Communication",
            listOf("Show my recent calls"), listOf("recent calls", "call history", "show recents"),
        ) { did(SamDeviceActions.host().showRecents(), "Here are your recent calls.") }

        say(
            "message.send", "Send a text", "Communication",
            listOf("Text mum saying I am late"), listOf("text", "send a text", "send a message", "message"),
        ) { ctx ->
            val who = ctx.recipient
            val body = ctx.quoted ?: ""
            if (who == null) return@say "Who should I message?"
            if (body.isBlank()) return@say "What should the message say?"
            did(SamDeviceActions.host().message(who, body), "Message sent to $who.")
        }

        say(
            "message.read", "Read messages", "Communication",
            listOf("Read my messages"), listOf("read my messages", "read messages", "my messages", "show messages"),
        ) { did(SamDeviceActions.host().readMessages(), "Here are your messages.") }

        say(
            "email.send", "Send an email", "Communication",
            listOf("Send an email to Sam about the trip"), listOf("send an email", "compose an email", "write an email"),
        ) { ctx ->
            val who = ctx.recipient
            val subject = ctx.quoted ?: ""
            if (who == null) return@say "Who should I email?"
            did(SamDeviceActions.host().sendEmail(who, subject, ""), "Your mail app is open with the message ready to send.")
        }

        say(
            "email.open", "Check email", "Communication",
            listOf("Check my email"), listOf("check my email", "read my email", "open my email", "open email"),
        ) { did(SamDeviceActions.host().openApp("email"), "Your mail app is open.") }

        say(
            "contact.add", "Add a contact", "Communication",
            listOf("Add a contact called Alex"), listOf("add a contact", "save a contact", "new contact"),
        ) { ctx ->
            val name = ctx.recipient ?: ctx.quoted
            val number = ctx.phone
            if (name == null || number == null) return@say "Tell me the name and the number, for example, add a contact called Alex on 07700 900123."
            did(SamDeviceActions.host().addContact(name, number), "Contact $name added.")
        }

        say(
            "contact.open", "Open contacts", "Communication",
            listOf("Show my contacts"), listOf("open contacts", "show contacts", "my contacts"),
        ) { did(SamDeviceActions.host().openApp("contacts"), "Contacts are open.") }

        say(
            "share.text", "Share text", "Communication",
            listOf("Share this"), listOf("share this", "share it", "share text"),
        ) { ctx ->
            val body = ctx.quoted ?: ctx.clean.substringAfter("share", "").trim()
            if (body.isBlank()) "What should I share?" else did(SamDeviceActions.host().share(body), "The share sheet is open.")
        }

        say(
            "clipboard.copy", "Copy to the clipboard", "Communication",
            listOf("Copy this to the clipboard"), listOf("copy to the clipboard", "copy this", "copy text"),
        ) { ctx ->
            val body = ctx.quoted ?: ctx.clean.substringAfter("copy", "").trim()
            if (body.isBlank()) "What should I copy?" else did(SamDeviceActions.host().copyToClipboard(body), "Copied.")
        }

        say(
            "clipboard.read", "Read the clipboard", "Communication",
            listOf("What's on my clipboard?"), listOf("read my clipboard", "whats on my clipboard", "clipboard"),
        ) { ctx ->
            val body = SamDeviceActions.host().readClipboard()
            if (body.isNullOrBlank()) "The clipboard is empty, or this device does not let Prism read it." else "The clipboard says: $body"
        }

        say(
            "notifications.read", "Read notifications", "Communication",
            listOf("Read my notifications"), listOf("read my notifications", "my notifications", "what notifications"),
        ) { ctx ->
            val body = SamDeviceActions.host().readNotifications()
            if (body.isNullOrBlank()) "I cannot read notifications on this device. Android only allows it with notification access granted to Prism." else body
        }

        // ── Calendar, reminders and notes ──────────────────────────────────

        say(
            "calendar.today", "Today's calendar", "Calendar and notes",
            listOf("What's on my calendar today?"), listOf("whats on my calendar", "my schedule", "calendar today", "whats on today"),
        ) { did(SamDeviceActions.host().showCalendar(), "Your calendar is open.") }

        say(
            "calendar.add", "Add a calendar event", "Calendar and notes",
            listOf("Add a meeting tomorrow at 3"), listOf("add an event", "add to my calendar", "schedule a meeting", "new event"),
        ) { ctx ->
            val clock = ctx.clock ?: return@say "What time should the event be?"
            val date = ctx.date ?: ctx.today
            val title = ctx.quoted ?: SamNlp.afterAny(ctx.clean, listOf("meeting about", "event about", "meeting", "event")).ifBlank { "Event" }
            val begin = date.atTime(clock.hour, clock.minute).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            did(
                SamDeviceActions.host().addEvent(title, begin, 60),
                "$title added for ${clock.spoken()} on ${SamNlp.formatDate(date)}.",
            )
        }

        say(
            "calendar.tomorrow", "Tomorrow's calendar", "Calendar and notes",
            listOf("What's on tomorrow?"), listOf("calendar tomorrow", "tomorrows schedule", "whats on tomorrow"),
        ) { did(SamDeviceActions.host().showCalendar(), "Your calendar is open. I can see the whole week there, including tomorrow.") }

        say(
            "calendar.next", "Next event", "Calendar and notes",
            listOf("What's my next event?"), listOf("next event", "next appointment", "my next meeting"),
        ) { did(SamDeviceActions.host().showCalendar(), "Your calendar is open, with the next event at the top.") }

        say(
            "calendar.week", "This week's calendar", "Calendar and notes",
            listOf("What's on this week?"), listOf("this week", "next weeks schedule", "calendar for the week"),
        ) { did(SamDeviceActions.host().showCalendar(), "Your calendar is open.") }

        say(
            "reminder.set", "Set a reminder", "Calendar and notes",
            listOf("Remind me to call the dentist at 4"), listOf("remind me", "set a reminder", "reminder to"),
        ) { ctx ->
            val clock = ctx.clock
            val date = ctx.date ?: ctx.today
            val text = ctx.quoted ?: SamNlp.afterAny(
                ctx.clean, listOf("remind me to", "reminder to", "set a reminder to", "remind me", "set a reminder"),
            )
            if (text.isBlank()) return@say "What should I remind you about?"
            val at = if (clock != null) {
                date.atTime(clock.hour, clock.minute)
            } else {
                date.atTime(LocalTime.now().plusHours(1)).withSecond(0)
            }
            val millis = at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val whenText = if (clock != null) clock.spoken() else at.toLocalTime().let { SamNlp.Clock(it.hour, it.minute).spoken() }
            did(SamDeviceActions.host().setReminder(text, millis), "Reminder set for $whenText: $text.")
        }

        say(
            "reminder.tomorrow", "Remind me tomorrow", "Calendar and notes",
            listOf("Remind me tomorrow to pay the rent"), listOf("remind me tomorrow", "reminder tomorrow"),
        ) { ctx ->
            val text = ctx.quoted ?: ctx.clean.substringAfter("remind me tomorrow", "").removePrefix("to").trim()
            if (text.isBlank()) return@say "What should I remind you about tomorrow?"
            val clock = ctx.clock ?: SamNlp.Clock(9, 0)
            val at = ctx.today.plusDays(1).atTime(clock.hour, clock.minute)
            val millis = at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            did(SamDeviceActions.host().setReminder(text, millis), "Reminder set for tomorrow at ${clock.spoken()}: $text.")
        }

        say(
            "reminder.list", "List reminders", "Calendar and notes",
            listOf("Show my reminders"), listOf("my reminders", "list reminders", "show reminders"),
        ) { did(SamDeviceActions.host().readNotes(), "Reminders live with your notes. Notes are open.") }

        say(
            "notes.add", "Add a note", "Calendar and notes",
            listOf("Make a note that the keys are in the drawer"), listOf("add a note", "make a note", "note that", "take a note"),
        ) { ctx ->
            val text = ctx.quoted ?: SamNlp.afterAny(
                ctx.clean, listOf("note that", "make a note that", "add a note that", "note", "take a note"),
            )
            if (text.isBlank()) "What should the note say?" else did(SamDeviceActions.host().addNote(text), "Noted.")
        }

        say(
            "notes.read", "Read notes", "Calendar and notes",
            listOf("Read my notes"), listOf("read my notes", "show my notes", "my notes", "list my notes"),
        ) { did(SamDeviceActions.host().readNotes(), "Your notes are open.") }

        say(
            "list.add", "Add to a list", "Calendar and notes",
            listOf("Add milk to my shopping list"), listOf("add to my list", "add to the list", "add to my shopping list", "add to the shopping list"),
        ) { ctx ->
            val item = ctx.quoted ?: ctx.clean.substringAfter("add", "").substringBefore("to my list").substringBefore("to the list").substringBefore("to my shopping list").trim()
            if (item.isBlank()) "What should I add?" else did(SamDeviceActions.host().addNote("List: $item"), "$item added to your list.")
        }

        say(
            "list.read", "Read a list", "Calendar and notes",
            listOf("Show my shopping list"), listOf("read my list", "show my shopping list", "my shopping list"),
        ) { did(SamDeviceActions.host().readNotes(), "Your lists are open in notes.") }

        say(
            "todo.add", "Add a task", "Calendar and notes",
            listOf("Add a task to call the bank"), listOf("add a to do", "add a task", "new task", "to do list"),
        ) { ctx ->
            val text = ctx.quoted ?: ctx.clean.substringAfter("task", "").removePrefix("to").removePrefix("to do").trim()
            if (text.isBlank()) "What is the task?" else did(SamDeviceActions.host().addNote("Task: $text"), "Task added.")
        }

        say(
            "todo.read", "Show tasks", "Calendar and notes",
            listOf("Show my tasks"), listOf("show my tasks", "my tasks", "my to dos", "show my to dos"),
        ) { did(SamDeviceActions.host().readNotes(), "Your tasks are in notes, which is now open.") }

        say(
            "meeting.cost", "Cost of a meeting", "Calendar and notes",
            listOf("What does a 5 person 2 hour meeting cost at 40 an hour?"), listOf("meeting cost", "cost of the meeting"),
        ) { ctx ->
            val numbers = ctx.numbers
            val people = numbers.getOrNull(0)
            val hours = numbers.getOrNull(1)
            val rate = numbers.getOrNull(2) ?: ctx.money
            if (people == null || hours == null || rate == null) {
                "Tell me the number of people, the hours and the hourly rate, for example, a 5 person 2 hour meeting at 40 an hour."
            } else {
                "That meeting costs ${SamNlp.format(people * hours * rate)} in people's time."
            }
        }

        // ── Media ──────────────────────────────────────────────────────────

        say(
            "music.play", "Play music", "Media",
            listOf("Play some jazz"), listOf("play", "put on some music", "start playing"),
        ) { ctx ->
            val what = ctx.quoted ?: ctx.clean.substringAfter("play", "").removePrefix("music").removePrefix("some").trim()
            if (what.isBlank()) "What should I play?" else did(SamDeviceActions.host().play(what), "Playing $what.")
        }

        say(
            "music.pause", "Pause", "Media",
            listOf("Pause the music"), listOf("pause", "pause the music", "stop the music"),
        ) { did(SamDeviceActions.host().pause(), "Paused.") }

        say(
            "music.resume", "Resume", "Media",
            listOf("Resume the music"), listOf("resume", "continue playing", "play again", "unpause"),
        ) { did(SamDeviceActions.host().resume(), "Playing again.") }

        say(
            "music.next", "Next track", "Media",
            listOf("Next song"), listOf("next song", "next track", "skip this song", "skip song"),
        ) { did(SamDeviceActions.host().next(), "Next track.") }

        say(
            "music.previous", "Previous track", "Media",
            listOf("Previous song"), listOf("previous song", "previous track", "last song", "go back a song"),
        ) { did(SamDeviceActions.host().previous(), "Previous track.") }

        say(
            "music.now_playing", "Now playing", "Media",
            listOf("What's playing?"), listOf("whats playing", "what song is this", "now playing", "whats this song"),
        ) { did(SamDeviceActions.host().resume(), "Whatever is playing is shown in its own app. I have brought it back up.") }

        say(
            "podcast.play", "Play a podcast", "Media",
            listOf("Open my podcasts"), listOf("play podcast", "open podcasts", "my podcasts"),
        ) { did(SamDeviceActions.host().openPrismPage("podcasts"), "Podcasts are open.") }

        say(
            "music.artist", "Play an artist", "Media",
            listOf("Play the Beatles"), listOf("play artist", "play the band", "play songs by"),
        ) { ctx ->
            val who = ctx.recipient ?: ctx.clean.substringAfter("by", "").trim()
            if (who.isBlank()) "Which artist?" else did(SamDeviceActions.host().play(who), "Playing $who.")
        }

        say(
            "music.album", "Play an album", "Media",
            listOf("Play the album Abbey Road"), listOf("play album", "play the album"),
        ) { ctx ->
            val album = ctx.recipient ?: ctx.clean.substringAfter("album", "").trim()
            if (album.isBlank()) "Which album?" else did(SamDeviceActions.host().play(album), "Playing $album.")
        }

        say(
            "video.play", "Play a video", "Media",
            listOf("Play a video about the moon"), listOf("play video", "play a video", "watch a video"),
        ) { ctx ->
            val what = ctx.quoted ?: ctx.clean.substringAfter("video", "").trim()
            if (what.isBlank()) "What video?" else did(SamDeviceActions.host().play(what), "Looking for $what.")
        }

        // ── Navigation and search ──────────────────────────────────────────

        say(
            "nav.directions", "Directions", "Navigation",
            listOf("Navigate to the station"), listOf("navigate to", "directions to", "take me to", "how do i get to", "route to"),
        ) { ctx ->
            val place = ctx.recipient ?: ctx.quoted ?: ctx.clean.substringAfter("to", "").trim()
            if (place.isBlank()) "Where should I navigate?" else did(SamDeviceActions.host().navigate(place), "Directions to $place are open.")
        }

        say(
            "nav.home", "Directions home", "Navigation",
            listOf("Take me home"), listOf("directions home", "take me home", "navigate home"),
        ) { did(SamDeviceActions.host().navigate("home"), "Directions home are open.") }

        say(
            "nav.work", "Directions to work", "Navigation",
            listOf("Directions to work"), listOf("directions to work", "take me to work", "navigate to work"),
        ) { did(SamDeviceActions.host().navigate("work"), "Directions to work are open.") }

        say(
            "nearby.coffee", "Coffee nearby", "Navigation",
            listOf("Find coffee near me"), listOf("coffee near", "nearest coffee", "find coffee", "coffee shop"),
        ) { did(SamDeviceActions.host().nearby("coffee"), "Coffee nearby is open.") }

        say(
            "nearby.food", "Food nearby", "Navigation",
            listOf("Find a restaurant near me"), listOf("restaurant near", "food near", "nearest restaurant", "find food"),
        ) { did(SamDeviceActions.host().nearby("restaurant"), "Restaurants nearby are open.") }

        say(
            "nearby.petrol", "Petrol nearby", "Navigation",
            listOf("Find a petrol station"), listOf("petrol station", "gas station", "nearest petrol", "nearest gas"),
        ) { did(SamDeviceActions.host().nearby("petrol"), "Petrol stations nearby are open.") }

        say(
            "nearby.pharmacy", "Pharmacy nearby", "Navigation",
            listOf("Find a pharmacy"), listOf("pharmacy near", "nearest pharmacy", "chemist near"),
        ) { did(SamDeviceActions.host().nearby("pharmacy"), "Pharmacies nearby are open.") }

        say(
            "nearby.atm", "Cash machine nearby", "Navigation",
            listOf("Find a cash machine"), listOf("cash machine", "atm near", "nearest atm"),
        ) { did(SamDeviceActions.host().nearby("atm"), "Cash machines nearby are open.") }

        say(
            "search.web", "Search the web", "Navigation",
            listOf("Search for the weather in Paris"), listOf("search for", "search the web", "google", "look up", "look for"),
        ) { ctx ->
            val query = ctx.quoted ?: SamNlp.afterAny(
                ctx.clean, listOf("search for", "look up", "google", "look for", "search"),
            )
            if (query.isBlank()) "What should I search for?" else did(SamDeviceActions.host().searchWeb(query), "Searching for $query.")
        }

        say(
            "search.open_site", "Open a website", "Navigation",
            listOf("Open example dot com"), listOf("open website", "open the website", "open site", "go to website", "go to the site"),
        ) { ctx ->
            val site = ctx.recipient ?: SamNlp.afterAny(ctx.clean, listOf("website", "site"))
            if (site.isBlank()) "Which website?" else did(SamDeviceActions.host().openUrl("https://$site"), "Opening $site.")
        }

        say(
            "search.wikipedia", "Wikipedia", "Navigation",
            listOf("Look up Ada Lovelace on Wikipedia"), listOf("wikipedia", "wiki"),
        ) { ctx ->
            val topic = SamNlp.afterAny(ctx.clean, listOf("wikipedia", "wiki"))
                .removePrefix("for").removePrefix("on").trim()
            if (topic.isBlank()) "What should I look up?" else {
                val encoded = java.net.URLEncoder.encode(topic, "UTF-8")
                did(SamDeviceActions.host().openUrl("https://en.wikipedia.org/wiki/Special:Search?search=$encoded"), "Wikipedia is open at $topic.")
            }
        }

        // ── Apps and Prism ─────────────────────────────────────────────────

        say(
            "app.open", "Open an app", "Apps",
            listOf("Open the calculator app"), listOf("open app", "launch app", "launch the app", "start app"),
        ) { ctx ->
            val name = ctx.recipient ?: ctx.clean.substringAfter("app", "").removePrefix("the").trim()
            if (name.isBlank()) "Which app?" else did(SamDeviceActions.host().openApp(name), "Opening $name.")
        }

        say(
            "camera.open", "Open the camera", "Apps",
            listOf("Open the camera"), listOf("open the camera", "open camera", "take a photo", "take a picture", "take photo"),
        ) { did(SamDeviceActions.host().takePhoto(), "The camera is open.") }

        say(
            "camera.selfie", "Take a selfie", "Apps",
            listOf("Take a selfie"), listOf("take a selfie", "selfie", "front camera"),
        ) { did(SamDeviceActions.host().takeSelfie(), "The front camera is open.") }

        say(
            "camera.video", "Record video", "Apps",
            listOf("Record a video"), listOf("record a video", "record video", "start recording"),
        ) { did(SamDeviceActions.host().recordVideo(), "The camera is open in video mode.") }

        say(
            "prism.messages", "Open Prism messages", "Apps",
            listOf("Open Prism messages"), listOf("open prism messages", "open my messages", "open messages"),
        ) { did(SamDeviceActions.host().openPrismPage("messages"), "Messages are open.") }

        say(
            "prism.settings", "Open Prism settings", "Apps",
            listOf("Open Prism settings"), listOf("open prism settings", "open settings", "open the settings"),
        ) { did(SamDeviceActions.host().openPrismPage("settings"), "Settings are open.") }

        say(
            "prism.sam_settings", "Open Sam settings", "Apps",
            listOf("Open Sam settings"), listOf("open sam settings", "sam settings", "sam preferences"),
        ) { did(SamDeviceActions.host().openPrismPage("sam-settings"), "Sam's settings are open.") }

        say(
            "prism.body", "Open body tracking", "Apps",
            listOf("Open the body tracker"), listOf("open body tracker", "body tracking", "open body tracking"),
        ) { did(SamDeviceActions.host().openPrismPage("body"), "The body tracker is open.") }

        say(
            "prism.suit", "Emulated tracking suit", "Apps",
            listOf("Emulate a tracking suit"), listOf("emulate suit", "tracking suit", "full body suit", "emulate a suit"),
        ) { did(SamDeviceActions.host().openPrismPage("body"), "The body tracker is open. Its suit output is on the same screen.") }

        say(
            "prism.podcasts", "Open podcasts", "Apps",
            listOf("Open podcasts"), listOf("open podcasts", "open my podcasts", "open the podcasts"),
        ) { did(SamDeviceActions.host().openPrismPage("podcasts"), "Podcasts are open.") }

        say(
            "prism.wallet", "Open the wallet", "Apps",
            listOf("Open my wallet"), listOf("open wallet", "open my wallet", "open the wallet"),
        ) { did(SamDeviceActions.host().openPrismPage("wallet"), "The wallet is open.") }

        say(
            "prism.browser", "Open the browser", "Apps",
            listOf("Open the browser"), listOf("open browser", "open the browser"),
        ) { did(SamDeviceActions.host().openPrismPage("browser"), "The browser is open.") }

        say(
            "prism.models", "Open models", "Apps",
            listOf("Open my models"), listOf("open models", "manage models", "my models", "open local models"),
        ) { did(SamDeviceActions.host().openPrismPage("models"), "Models are open.") }

        say(
            "prism.nora", "Talk to Nora", "Apps",
            listOf("Talk to Nora"), listOf("open nora", "talk to nora", "nora chat"),
        ) { did(SamDeviceActions.host().openPrismPage("nora"), "Nora is open.") }

        say(
            "prism.aether", "Open Aether", "Apps",
            listOf("Open Aether"), listOf("open aether", "talk to aether", "aether chat"),
        ) { did(SamDeviceActions.host().openPrismPage("aether"), "Aether is open.") }

        say(
            "prism.files", "Open files", "Apps",
            listOf("Open my files"), listOf("open files", "open my files", "file manager"),
        ) { did(SamDeviceActions.host().openFiles(null), "Files are open.") }

        say(
            "prism.vr", "Open the VR stage", "Apps",
            listOf("Open the VR stage"), listOf("open vr stage", "enter vr", "open vr"),
        ) { did(SamDeviceActions.host().openPrismPage("vr"), "The VR stage is open.") }

        say(
            "prism.stay_awake", "Keep the screen on", "Apps",
            listOf("Keep the screen on"), listOf("keep the screen on", "keep the device awake", "stay awake"),
        ) { ctx ->
            com.prism.launcher.PrismSettings.setStayAwake(true)
            "Stay on forever is now enabled. The background service starts again by itself at reboot. Turn it off in Settings, Other."
        }

        say(
            "prism.windowed", "Windowed pages", "Apps",
            listOf("Turn on windowed pages"), listOf("windowed pages", "windowed mode"),
        ) { ctx ->
            val on = !ctx.clean.contains("off") && !ctx.clean.contains("disable")
            com.prism.launcher.PrismSettings.setWindowedPages(on)
            if (on) "Windowed pages are on." else "Windowed pages are off."
        }

        // ── Text tools ──────────────────────────────────────────────────────

        say(
            "text.word_count", "Count words", "Text tools",
            listOf("How many words is this: hello there world"), listOf("how many words", "word count", "count the words"),
        ) { ctx ->
            val body = argument(ctx, "how many words in", "how many words is", "word count of", "word count", "count the words in")
            val count = body.split(Regex("\\s+")).count { it.isNotBlank() }
            "That is $count words."
        }

        say(
            "text.char_count", "Count characters", "Text tools",
            listOf("How many characters in hello"), listOf("how many characters", "character count", "count the characters"),
        ) { ctx ->
            val body = argument(ctx, "how many characters in", "characters in", "character count of", "character count")
            "That is ${body.length} characters, or ${body.count { !it.isWhitespace() }} without spaces."
        }

        say(
            "text.upper", "Uppercase", "Text tools",
            listOf("Uppercase hello"), listOf("uppercase", "upper case", "all caps", "capital letters"),
        ) { ctx -> argument(ctx, "uppercase", "upper case", "all caps", "capital letters").uppercase(Locale.UK) }

        say(
            "text.lower", "Lowercase", "Text tools",
            listOf("Lowercase HELLO"), listOf("lowercase", "lower case"),
        ) { ctx -> argument(ctx, "lowercase", "lower case").lowercase(Locale.UK) }

        say(
            "text.title", "Title case", "Text tools",
            listOf("Title case hello there world"), listOf("title case", "titlecase", "capitalise each word"),
        ) { ctx ->
            argument(ctx, "title case", "titlecase", "capitalise each word")
                .split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase(Locale.UK) } }
        }

        say(
            "text.reverse", "Reverse text", "Text tools",
            listOf("Reverse hello"), listOf("reverse", "backwards"),
        ) { ctx -> argument(ctx, "reverse", "backwards").reversed() }

        say(
            "text.palindrome", "Palindrome check", "Text tools",
            listOf("Is racecar a palindrome?"), listOf("palindrome", "is it a palindrome"),
        ) { ctx ->
            val body = argument(ctx, "is a palindrome", "is it a palindrome", "palindrome").lowercase(Locale.UK).filter { it.isLetterOrDigit() }
            if (body.isEmpty()) {
                "Give me a word to check."
            } else if (body == body.reversed()) {
                "Yes, $body reads the same both ways."
            } else {
                "No, $body reversed is ${body.reversed()}."
            }
        }

        say(
            "text.acronym", "Make an acronym", "Text tools",
            listOf("Acronym for portable network graphics"), listOf("acronym for", "acronym of", "make an acronym"),
        ) { ctx ->
            val words = argument(ctx, "acronym for", "acronym of", "make an acronym").split(' ').filter { it.isNotBlank() }
            if (words.isEmpty()) "Give me the words." else words.joinToString("") { it.first().uppercaseChar().toString() }
        }

        say(
            "text.spell", "Spell a word", "Text tools",
            listOf("Spell necessary"), listOf("spell the word", "spell"),
        ) { ctx ->
            val word = argument(ctx, "spell the word", "spell").trim()
            if (word.isEmpty()) "Which word?" else word.uppercase(Locale.UK).toCharArray().joinToString(", ")
        }

        say(
            "text.vowels", "Count vowels", "Text tools",
            listOf("How many vowels in unnecessary"), listOf("how many vowels", "count the vowels", "vowel count"),
        ) { ctx ->
            val body = argument(ctx, "how many vowels in", "vowels in", "count the vowels in", "vowel count of")
            val vowels = body.lowercase(Locale.UK).count { it in "aeiou" }
            "$vowels vowels, and ${body.lowercase(Locale.UK).count { it in "aeiouy" && it !in "aeiou" }} more if y counts."
        }

        say(
            "text.sentences", "Count sentences", "Text tools",
            listOf("How many sentences in this text"), listOf("how many sentences", "sentence count", "count the sentences"),
        ) { ctx ->
            val body = argument(ctx, "how many sentences in", "sentences in", "sentence count of")
            val count = body.split(Regex("[.!?]+")).count { it.isNotBlank() }
            "That is $count sentences."
        }

        say(
            "text.reading_time", "Reading time", "Text tools",
            listOf("How long will it take to read this"), listOf("reading time", "how long to read", "read time"),
        ) { ctx ->
            val body = argument(ctx, "reading time of", "reading time", "how long to read")
            val words = body.split(Regex("\\s+")).count { it.isNotBlank() }
            val minutes = max(1.0, words / 200.0)
            "About ${SamNlp.format(ceil(minutes * 10) / 10)} minutes at 200 words a minute."
        }

        say(
            "text.slug", "URL slug", "Text tools",
            listOf("Slugify my page title"), listOf("slugify", "url slug", "make a slug"),
        ) { ctx ->
            val body = argument(ctx, "slugify", "url slug of", "url slug", "make a slug")
            body.lowercase(Locale.UK).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "Give me some words to slugify." }
        }

        say(
            "text.binary", "Convert to binary", "Text tools",
            listOf("Convert 42 to binary"), listOf("to binary", "in binary", "binary of"),
        ) { ctx ->
            val value = ctx.first?.toLong() ?: return@say "Which number should I convert?"
            "${value} in binary is ${value.toString(2)}."
        }

        say(
            "text.hex", "Convert to hexadecimal", "Text tools",
            listOf("Convert 255 to hex"), listOf("to hex", "to hexadecimal", "hex of"),
        ) { ctx ->
            val value = ctx.first?.toLong() ?: return@say "Which number should I convert?"
            "${value} in hexadecimal is ${value.toString(16).uppercase(Locale.UK)}."
        }

        say(
            "text.base64_encode", "Base64 encode", "Text tools",
            listOf("Base64 encode hello"), listOf("base64 encode", "encode to base64"),
        ) { ctx ->
            val body = argument(ctx, "base64 encode", "encode to base64")
            if (body.isBlank()) "What should I encode?" else java.util.Base64.getEncoder().encodeToString(body.toByteArray())
        }

        say(
            "text.base64_decode", "Base64 decode", "Text tools",
            listOf("Base64 decode aGVsbG8="), listOf("base64 decode", "decode from base64"),
        ) { ctx ->
            val body = argument(ctx, "base64 decode", "decode from base64")
            if (body.isBlank()) return@say "What should I decode?"
            runCatching { String(java.util.Base64.getDecoder().decode(body)) }
                .getOrElse { "That is not valid base64." }
        }

        say(
            "text.morse", "Morse code", "Text tools",
            listOf("Morse for sos"), listOf("morse for", "morse code for", "to morse"),
        ) { ctx ->
            val body = argument(ctx, "morse for", "morse code for", "to morse").uppercase(Locale.UK)
            if (body.isBlank()) "What should I translate?" else morse(body)
        }

        say(
            "text.camel", "Camel case", "Text tools",
            listOf("Camel case hello there world"), listOf("camel case", "camelcase"),
        ) { ctx ->
            val words = argument(ctx, "camel case", "camelcase").split(' ').filter { it.isNotBlank() }
            if (words.isEmpty()) "Give me some words." else words.mapIndexed { index, word ->
                if (index == 0) word.lowercase(Locale.UK) else word.lowercase(Locale.UK).replaceFirstChar { it.uppercase(Locale.UK) }
            }.joinToString("")
        }

        say(
            "text.snake", "Snake case", "Text tools",
            listOf("Snake case hello there world"), listOf("snake case", "snakecase"),
        ) { ctx ->
            argument(ctx, "snake case", "snakecase").trim().lowercase(Locale.UK).replace(Regex("[^a-z0-9]+"), "_").trim('_')
        }

        say(
            "text.repeat", "Repeat text", "Text tools",
            listOf("Repeat hello 3 times"), listOf("repeat", "say it again", "repeat after me"),
        ) { ctx ->
            val times = ctx.numbers.lastOrNull()?.toInt()?.takeIf { it in 1..50 }
            val body = ctx.quoted ?: SamNlp.afterAny(ctx.clean, listOf("repeat after me", "repeat"))
            if (body.isBlank()) return@say "What should I repeat?"
            if (times == null) body else List(times) { body }.joinToString(" ")
        }

        // ── Health ──────────────────────────────────────────────────────────

        say(
            "health.bmi", "Body mass index", "Health",
            listOf("What is my BMI at 70 kg and 175 cm?"), listOf("bmi", "body mass index"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me your weight in kilograms and your height in centimetres, for example, BMI 70 175."
            val kg = numbers[0]
            val metres = if (numbers[1] > 3) numbers[1] / 100 else numbers[1]
            if (metres <= 0.5 || metres > 2.5) return@say "That height does not look right. Give it in centimetres, such as 175."
            val bmi = kg / (metres * metres)
            val band = when {
                bmi < 18.5 -> "underweight"
                bmi < 25 -> "a healthy weight"
                bmi < 30 -> "overweight"
                else -> "obese"
            }
            "Your BMI is ${SamNlp.format(bmi)}, which is in the $band range."
        }

        say(
            "health.bmr", "Basal metabolic rate", "Health",
            listOf("What is my BMR?"), listOf("bmr", "basal metabolic rate"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Tell me your weight in kilograms, height in centimetres and age in years, and whether you are male or female."
            val kg = numbers[0]
            val cm = numbers[1]
            val age = numbers[2]
            val male = ctx.clean.contains("male") && !ctx.clean.contains("female")
            val bmr = 10 * kg + 6.25 * cm - 5 * age + if (male) 5 else -161
            "Your basal metabolic rate is about ${SamNlp.format(bmr)} calories a day, before any activity."
        }

        say(
            "health.water", "Daily water intake", "Health",
            listOf("How much water should I drink at 70 kg?"), listOf("how much water", "water intake", "daily water"),
        ) { ctx ->
            val kg = ctx.first ?: return@say "Tell me your weight in kilograms."
            "About ${SamNlp.format(kg * 35 / 1000)} litres a day, or roughly ${(kg * 35 / 250).roundToInt()} glasses."
        }

        say(
            "health.calories_walk", "Calories from walking", "Health",
            listOf("How many calories walking 1 hour at 70 kg?"), listOf("calories walking", "calories from walking"),
        ) { ctx ->
            val kg = ctx.first ?: return@say "Tell me your weight in kilograms."
            val hours = (ctx.duration ?: 3600L) / 3600.0
            "About ${SamNlp.format(3.5 * kg * hours)} calories, at a brisk walking pace."
        }

        say(
            "health.ideal_weight", "Ideal weight", "Health",
            listOf("What is my ideal weight at 175 cm?"), listOf("ideal weight", "healthy weight for"),
        ) { ctx ->
            val cm = ctx.first ?: return@say "Tell me your height in centimetres."
            val metres = if (cm > 3) cm / 100 else cm
            if (metres <= 0.5 || metres > 2.5) return@say "That height does not look right. Give it in centimetres."
            val low = 18.5 * metres * metres
            val high = 24.9 * metres * metres
            "A healthy weight for that height is between ${SamNlp.format(low)} and ${SamNlp.format(high)} kilograms."
        }

        say(
            "health.heart_rate", "Target heart rate", "Health",
            listOf("What is my target heart rate at 30?"), listOf("target heart rate", "heart rate zone", "max heart rate"),
        ) { ctx ->
            val age = ctx.first ?: return@say "How old are you?"
            val maximum = 220 - age
            "Your estimated maximum heart rate is ${SamNlp.format(maximum)} beats a minute. Aerobic training sits at ${SamNlp.format(maximum * 0.7)} to ${SamNlp.format(maximum * 0.8)}."
        }

        say(
            "health.sleep", "Sleep timing", "Health",
            listOf("When should I go to sleep to wake at 7?"), listOf("when should i sleep", "what time should i sleep", "sleep cycles"),
        ) { ctx ->
            val clock = ctx.clock ?: return@say "What time do you need to wake up?"
            val wakeMinutes = clock.minutes
            val suggestions = (4..6).map { cycles ->
                val sleepMinutes = (wakeMinutes - cycles * 90 - 15 + 1440) % 1440
                SamNlp.Clock(sleepMinutes / 60, sleepMinutes % 60).spoken()
            }
            "To wake at ${clock.spoken()}, go to bed at ${suggestions.joinToString(", ")}. Each is a whole number of 90 minute cycles plus 15 minutes to fall asleep."
        }

        say(
            "health.steps_distance", "Steps to distance", "Health",
            listOf("How far is 10000 steps?"), listOf("steps to km", "steps in km", "how far is", "steps distance"),
        ) { ctx ->
            val steps = ctx.first ?: return@say "How many steps?"
            "About ${SamNlp.format(steps * 0.762 / 1000)} kilometres, at an average stride of 76 centimetres."
        }

        say(
            "health.pace", "Running pace", "Health",
            listOf("What pace is 5 km in 25 minutes?"), listOf("running pace", "what pace", "pace per km", "min per km"),
        ) { ctx ->
            val km = ctx.numbers.firstOrNull() ?: return@say "How far did you run, in kilometres?"
            val seconds = ctx.duration ?: return@say "How long did it take, in minutes?"
            if (km <= 0) return@say "The distance has to be more than zero."
            val perKm = seconds / km
            "That is ${(perKm / 60).toInt()} minutes ${(perKm % 60).roundToInt()} seconds per kilometre, or ${SamNlp.format(km / (seconds / 3600.0))} kilometres per hour."
        }

        say(
            "health.protein", "Protein target", "Health",
            listOf("How much protein at 70 kg?"), listOf("protein intake", "how much protein", "protein target"),
        ) { ctx ->
            val kg = ctx.first ?: return@say "Tell me your weight in kilograms."
            "Between ${SamNlp.format(kg * 1.2)} and ${SamNlp.format(kg * 1.6)} grams a day for general training, or up to ${SamNlp.format(kg * 2.0)} while building muscle."
        }

        say(
            "health.body_fat", "Body fat estimate", "Health",
            listOf("Estimate my body fat at 70 kg and 175 cm and age 30"), listOf("body fat", "body fat percentage"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Give me your weight in kilograms, height in centimetres and age, and say whether you are male or female."
            val kg = numbers[0]
            val cm = numbers[1]
            val age = numbers[2]
            val bmi = kg / ((cm / 100) * (cm / 100))
            val male = ctx.clean.contains("male") && !ctx.clean.contains("female")
            val estimate = if (male) 1.20 * bmi + 0.23 * age - 16.2 else 1.20 * bmi + 0.23 * age - 5.4
            "A rough estimate is ${SamNlp.format(estimate)} percent body fat. That is from height, weight and age, not a measurement, so treat it as a guide."
        }

        say(
            "health.macros", "Macro split", "Health",
            listOf("Split 2000 calories into macros"), listOf("macro split", "macros for", "split my calories"),
        ) { ctx ->
            val calories = ctx.first ?: return@say "How many calories a day?"
            val protein = calories * 0.30 / 4
            val carbs = calories * 0.40 / 4
            val fat = calories * 0.30 / 9
            "At ${SamNlp.format(calories)} calories: ${SamNlp.format(protein)} g protein, ${SamNlp.format(carbs)} g carbohydrate and ${SamNlp.format(fat)} g fat."
        }

        say(
            "health.marathon", "Marathon split", "Health",
            listOf("What pace is a 4 hour marathon?"), listOf("marathon split", "marathon pace", "marathon time"),
        ) { ctx ->
            val seconds = ctx.duration ?: return@say "What is your target time, for example 4 hours?"
            val perKm = seconds / 42.195
            "A marathon in ${SamNlp.formatDuration(seconds)} needs ${(perKm / 60).toInt()} minutes ${(perKm % 60).roundToInt()} seconds per kilometre."
        }

        say(
            "health.water_reminder", "Water reminder", "Health",
            listOf("Remind me to drink water in 30 minutes"), listOf("remind me to drink", "water reminder"),
        ) { ctx ->
            val seconds = ctx.duration ?: 1800L
            val millis = Instant.now().plusSeconds(seconds).toEpochMilli()
            did(SamDeviceActions.host().setReminder("Drink water", millis), "I will remind you to drink water in ${SamNlp.formatDuration(seconds)}.")
        }

        say(
            "health.calories_burn", "Calories burned", "Health",
            listOf("How many calories did I burn running 30 minutes at 70 kg?"), listOf("calories burned", "calories did i burn", "burn calories"),
        ) { ctx ->
            val kg = ctx.first ?: return@say "Tell me your weight in kilograms."
            val hours = (ctx.duration ?: 3600L) / 3600.0
            "About ${SamNlp.format(8.0 * kg * hours)} calories for an hour of running, or ${SamNlp.format(3.5 * kg * hours)} for walking. The exact figure depends on pace."
        }

        // ── Money ──────────────────────────────────────────────────────────

        say(
            "finance.loan", "Loan payment", "Money",
            listOf("What is the payment on a 20000 loan at 5 percent for 5 years?"), listOf("loan payment", "monthly payment on", "payment on a loan"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Tell me the amount, the annual rate and the years, for example, a 20000 loan at 5 percent for 5 years."
            val principal = numbers[0]
            val rate = numbers[1] / 100 / 12
            val months = numbers[2] * 12
            val payment = if (rate == 0.0) principal / months else principal * rate / (1 - (1 + rate).pow(-months))
            "The monthly payment is about ${SamNlp.format(payment)}, and the total repaid is ${SamNlp.format(payment * months)}."
        }

        say(
            "finance.mortgage", "Mortgage payment", "Money",
            listOf("Mortgage on 250000 at 4 percent over 25 years"), listOf("mortgage payment", "mortgage on", "repayment mortgage"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Tell me the amount, the rate and the term, for example, 250000 at 4 percent over 25 years."
            val principal = numbers[0]
            val rate = numbers[1] / 100 / 12
            val months = numbers[2] * 12
            val payment = if (rate == 0.0) principal / months else principal * rate / (1 - (1 + rate).pow(-months))
            "A repayment mortgage of ${SamNlp.format(principal)} at ${SamNlp.format(numbers[1])} percent over ${numbers[2].toInt()} years costs about ${SamNlp.format(payment)} a month."
        }

        say(
            "finance.compound", "Compound interest", "Money",
            listOf("Compound interest on 1000 at 5 percent for 10 years"), listOf("compound interest", "interest on"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Tell me the amount, the annual rate and the years."
            val principal = numbers[0]
            val rate = numbers[1] / 100
            val years = numbers[2]
            val total = principal * (1 + rate).pow(years)
            "${SamNlp.format(principal)} at ${SamNlp.format(numbers[1])} percent for ${years.toInt()} years grows to ${SamNlp.format(total)}, which is ${SamNlp.format(total - principal)} of interest."
        }

        say(
            "finance.savings_goal", "Time to save", "Money",
            listOf("How long to save 5000 at 200 a month?"), listOf("how long to save", "time to save", "save up for"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me the target and how much you save each month."
            val target = numbers[0]
            val monthly = numbers[1]
            if (monthly <= 0) return@say "The monthly amount has to be more than zero."
            val months = ceil(target / monthly).toInt()
            "At ${SamNlp.format(monthly)} a month, ${SamNlp.format(target)} takes ${months} months, which is ${SamNlp.format(months / 12.0)} years. Interest is not included."
        }

        say(
            "finance.discount", "Discount price", "Money",
            listOf("What is 50 with 20 percent off?"), listOf("percent off", "discount of", "on sale"),
        ) { ctx ->
            val price = ctx.numbers.lastOrNull() ?: return@say "What is the price?"
            val percent = ctx.percent ?: ctx.numbers.firstOrNull()?.takeIf { ctx.numbers.size > 1 } ?: return@say "How much is the discount?"
            val saving = price * percent / 100
            "${SamNlp.format(price)} with ${SamNlp.format(percent)} percent off is ${SamNlp.format(price - saving)}, a saving of ${SamNlp.format(saving)}."
        }

        say(
            "finance.vat_add", "Add tax", "Money",
            listOf("Add 20 percent VAT to 100"), listOf("add vat", "plus vat", "add tax", "plus tax", "with vat"),
        ) { ctx ->
            val amount = ctx.numbers.firstOrNull() ?: return@say "What is the amount before tax?"
            val percent = ctx.percent ?: 20.0
            "${SamNlp.format(amount)} plus ${SamNlp.format(percent)} percent is ${SamNlp.format(amount * (1 + percent / 100))}."
        }

        say(
            "finance.vat_remove", "Remove tax", "Money",
            listOf("Remove 20 percent VAT from 120"), listOf("remove vat", "without vat", "remove tax", "excluding tax", "before tax"),
        ) { ctx ->
            val amount = ctx.numbers.firstOrNull() ?: return@say "What is the amount including tax?"
            val percent = ctx.percent ?: 20.0
            "${SamNlp.format(amount)} including ${SamNlp.format(percent)} percent is ${SamNlp.format(amount / (1 + percent / 100))} before tax."
        }

        say(
            "finance.hourly_yearly", "Hourly to yearly", "Money",
            listOf("What is 15 an hour a year?"), listOf("an hour a year", "hourly to yearly", "annual salary from hourly"),
        ) { ctx ->
            val rate = ctx.money ?: ctx.first ?: return@say "What is the hourly rate?"
            val hours = ctx.numbers.getOrNull(1) ?: 40.0
            "At ${SamNlp.format(rate)} an hour for ${SamNlp.format(hours)} hours a week, that is ${SamNlp.format(rate * hours * 52)} a year before tax."
        }

        say(
            "finance.yearly_hourly", "Yearly to hourly", "Money",
            listOf("What is 40000 a year an hour?"), listOf("a year an hour", "yearly to hourly", "salary to hourly"),
        ) { ctx ->
            val salary = ctx.money ?: ctx.first ?: return@say "What is the yearly salary?"
            val hours = ctx.numbers.getOrNull(1) ?: 40.0
            "${SamNlp.format(salary)} a year over 52 weeks at ${SamNlp.format(hours)} hours is ${SamNlp.format(salary / (hours * 52))} an hour before tax."
        }

        say(
            "finance.budget", "Budget split", "Money",
            listOf("Split 3000 into 50 30 20"), listOf("budget split", "50 30 20", "split my income"),
        ) { ctx ->
            val income = ctx.numbers.firstOrNull() ?: ctx.money ?: return@say "What is your monthly income?"
            "On ${SamNlp.format(income)} a month: ${SamNlp.format(income * 0.5)} needs, ${SamNlp.format(income * 0.3)} wants and ${SamNlp.format(income * 0.2)} savings."
        }

        say(
            "finance.breakeven", "Break even", "Money",
            listOf("Break even at 5000 fixed cost, 20 price and 8 variable cost"), listOf("break even", "breakeven point"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Tell me the fixed cost, the price per unit and the variable cost per unit."
            val margin = numbers[1] - numbers[2]
            if (margin <= 0) return@say "The price has to be above the variable cost, or it never breaks even."
            "You break even at ${ceil(numbers[0] / margin).toInt()} units."
        }

        say(
            "finance.roi", "Return on investment", "Money",
            listOf("What is the ROI on 1000 that became 1500?"), listOf("roi", "return on investment"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me what you put in and what it is worth now."
            val cost = numbers[0]
            val value = numbers[1]
            if (cost == 0.0) return@say "The cost cannot be zero."
            val roi = (value - cost) / cost * 100
            "That is a return of ${SamNlp.format(roi)} percent."
        }

        say(
            "finance.inflation", "Inflation adjustment", "Money",
            listOf("What is 100 in 10 years at 3 percent inflation?"), listOf("inflation adjust", "inflation of", "future value with inflation"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Tell me the amount, the inflation rate and the years."
            val value = numbers[0] * (1 + numbers[1] / 100).pow(numbers[2])
            "${SamNlp.format(numbers[0])} at ${SamNlp.format(numbers[1])} percent inflation for ${numbers[2].toInt()} years needs ${SamNlp.format(value)} to buy the same thing."
        }

        say(
            "finance.unit_price", "Price per unit", "Money",
            listOf("What is the price per unit at 12 for 6?"), listOf("price per unit", "unit price", "cost per item"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me the total price and the number of items."
            val total = numbers[0]
            val count = numbers[1]
            if (count == 0.0) return@say "The number of items cannot be zero."
            "That is ${SamNlp.format(total / count)} each."
        }

        say(
            "finance.debt_payoff", "Debt payoff", "Money",
            listOf("How long to pay off 5000 at 200 a month?"), listOf("pay off debt", "debt payoff", "pay off my card"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me the balance and the monthly payment."
            val balance = numbers[0]
            val payment = numbers[1]
            if (payment <= 0) return@say "The payment has to be more than zero."
            val months = ceil(balance / payment).toInt()
            "At ${SamNlp.format(payment)} a month, ${SamNlp.format(balance)} takes $months months. Interest is not included, so a real card will take longer."
        }

        say(
            "finance.tip", "Tip", "Money",
            listOf("What is a 15 percent tip on 80?"), listOf("tip on", "how much tip", "gratuity"),
        ) { ctx ->
            val bill = ctx.numbers.lastOrNull() ?: return@say "What is the bill?"
            val percent = ctx.percent ?: 15.0
            val tip = bill * percent / 100
            "A ${SamNlp.format(percent)} percent tip is ${SamNlp.format(tip)}, making the total ${SamNlp.format(bill + tip)}."
        }

        say(
            "finance.split_bill", "Split a bill", "Money",
            listOf("Split 120 between 4 people"), listOf("split the bill", "split bill", "between us", "between people"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me the total and how many people."
            val total = numbers[0]
            val people = numbers[1]
            if (people <= 0) return@say "The number of people has to be more than zero."
            "That is ${SamNlp.format(total / people)} each."
        }

        say(
            "finance.car_payment", "Car payment", "Money",
            listOf("Car payment on 15000 at 6 percent for 4 years"), listOf("car payment", "car finance", "auto loan"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Tell me the amount, the annual rate and the years."
            val principal = numbers[0]
            val rate = numbers[1] / 100 / 12
            val months = numbers[2] * 12
            val payment = if (rate == 0.0) principal / months else principal * rate / (1 - (1 + rate).pow(-months))
            "The car payment is about ${SamNlp.format(payment)} a month."
        }

        say(
            "finance.rent_split", "Split the rent", "Money",
            listOf("Split 1200 rent between 3 people"), listOf("split the rent", "rent each", "rent between"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me the rent and how many people."
            val rent = numbers[0]
            val people = numbers[1]
            if (people <= 0) return@say "The number of people has to be more than zero."
            "${SamNlp.format(rent / people)} each a month."
        }

        say(
            "finance.simple_interest", "Simple interest", "Money",
            listOf("Simple interest on 1000 at 5 percent for 3 years"), listOf("simple interest", "interest per year"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 3) return@say "Tell me the amount, the rate and the years."
            val interest = numbers[0] * numbers[1] / 100 * numbers[2]
            "That is ${SamNlp.format(interest)} of simple interest, or ${SamNlp.format(interest / numbers[2])} a year."
        }

        // ── Conversation ────────────────────────────────────────────────────

        say(
            "chat.greeting", "Greeting", "Conversation",
            listOf("Hello Sam", "Good morning"), listOf("hello", "hi", "hey", "good morning", "good afternoon", "good evening", "greetings"),
        ) { ctx ->
            val hour = LocalTime.now().hour
            when {
                ctx.clean.contains("good morning") -> "Good morning. What can I do for you?"
                ctx.clean.contains("good afternoon") -> "Good afternoon. What can I do for you?"
                ctx.clean.contains("good evening") -> "Good evening. What can I do for you?"
                hour < 12 -> "Morning. What can I do for you?"
                hour < 18 -> "Afternoon. What can I do for you?"
                else -> "Evening. What can I do for you?"
            }
        }

        say(
            "chat.how_are_you", "How are you", "Conversation",
            listOf("How are you?"), listOf("how are you", "how are you doing", "how is it going"),
        ) { "I am here and listening. What do you need?" }

        say(
            "chat.who_are_you", "Who Sam is", "Conversation",
            listOf("Who are you?"), listOf("who are you", "what are you", "tell me about yourself"),
        ) { "I am Sam, the assistant built into Prism. I run on this device, and I can do the everyday things without any model or connection: alarms, timers, calls, maths, conversions, the settings on this device, and a good deal more." }

        say(
            "chat.capabilities", "What Sam can do", "Conversation",
            listOf("What can you do?"), listOf("what can you do", "your capabilities", "list your skills", "what are your skills", "help me with"),
        ) { ctx ->
            val categories = all().map { it.category }.distinct()
            "I have ${all().size} built-in skills across ${categories.size} areas: ${categories.joinToString(", ")}. Ask me plainly, or say, list my alarms, and I will act."
        }

        say(
            "chat.name", "Sam's name", "Conversation",
            listOf("What is your name?"), listOf("whats your name", "your name", "what are you called"),
        ) { "I am Sam." }

        say(
            "chat.thanks", "Thanks", "Conversation",
            listOf("Thank you"), listOf("thank you", "thanks", "cheers", "much appreciated"),
        ) { "Any time." }

        say(
            "chat.goodbye", "Goodbye", "Conversation",
            listOf("Goodbye"), listOf("goodbye", "bye", "see you", "good night"),
        ) { "Goodbye. I will be here." }

        say(
            "chat.joke", "Tell a joke", "Conversation",
            listOf("Tell me a joke"), listOf("tell me a joke", "say something funny", "make me laugh", "joke"),
        ) { JOKES.random() }

        say(
            "chat.quote", "A quotation", "Conversation",
            listOf("Give me a quote"), listOf("give me a quote", "inspire me", "quotation", "quote"),
        ) { QUOTES.random() }

        say(
            "chat.riddle", "A riddle", "Conversation",
            listOf("Tell me a riddle"), listOf("tell me a riddle", "riddle me", "riddle"),
        ) { RIDDLES.random() }

        say(
            "chat.fact", "A fact", "Conversation",
            listOf("Tell me a fact"), listOf("fun fact", "tell me a fact", "something interesting", "did you know"),
        ) { FACTS.random() }

        say(
            "chat.compliment", "A compliment", "Conversation",
            listOf("Compliment me"), listOf("compliment me", "say something nice", "cheer me up"),
        ) { COMPLIMENTS.random() }

        say(
            "chat.human", "Am I human", "Conversation",
            listOf("Are you human?"), listOf("are you human", "are you real", "are you alive", "are you a person"),
        ) { "No. I am software running on this device. I will not pretend otherwise." }

        say(
            "chat.feelings", "Do you have feelings", "Conversation",
            listOf("Do you have feelings?"), listOf("do you have feelings", "do you love me", "do you like me", "do you care"),
        ) { "I do not have feelings, but I am built to be useful and to be straight with you. That is the honest version." }

        say(
            "chat.purpose", "Why Sam exists", "Conversation",
            listOf("What is your purpose?"), listOf("whats your purpose", "why do you exist", "what is your job"),
        ) { "To do the small things quickly and the awkward things without fuss: timers, calls, sums, settings, and the hundred ordinary requests that should not need a data centre." }

        say(
            "chat.age", "Sam's age", "Conversation",
            listOf("How old are you?"), listOf("how old are you", "when were you made", "your age"),
        ) { "I do not have an age. I am the version installed on this device." }

        say(
            "chat.creator", "Who made Sam", "Conversation",
            listOf("Who made you?"), listOf("who made you", "who created you", "who built you", "your developer"),
        ) { "I am part of Prism, made by the people who make Prism." }

        say(
            "chat.language", "Languages", "Conversation",
            listOf("What languages do you speak?"), listOf("what languages", "do you speak", "which languages"),
        ) { "I answer in the language you write in for the built-in skills, though the phrasing I recognise is English. A text model, if you install one, can do more." }

        say(
            "chat.coin", "Flip a coin", "Conversation",
            listOf("Flip a coin"), listOf("flip a coin", "coin toss", "heads or tails", "toss a coin"),
        ) { if (RANDOM.nextBoolean()) "Heads." else "Tails." }

        say(
            "chat.dice", "Roll dice", "Conversation",
            listOf("Roll a dice"), listOf("roll a dice", "roll a die", "roll dice", "throw a dice"),
        ) { ctx ->
            val count = ctx.numbers.firstOrNull()?.toInt()?.coerceIn(1, 6) ?: 1
            val faces = if (ctx.numbers.size > 1) ctx.numbers[1].toInt().coerceIn(2, 100) else 6
            val rolls = List(count) { RANDOM.nextInt(faces) + 1 }
            if (rolls.size == 1) "You rolled a ${rolls.first()}." else "You rolled ${rolls.joinToString(", ")}, for a total of ${rolls.sum()}."
        }

        say(
            "chat.random_number", "Random number", "Conversation",
            listOf("Give me a random number between 1 and 10"), listOf("random number", "pick a number", "number between"),
        ) { ctx ->
            val numbers = ctx.numbers
            val low = numbers.getOrNull(0)?.toInt() ?: 1
            val high = numbers.getOrNull(1)?.toInt() ?: 100
            val from = min(low, high)
            val to = max(low, high)
            if (to <= from) "The range needs two different numbers." else "${RANDOM.nextInt(to - from + 1) + from}."
        }

        say(
            "chat.pick", "Choose between options", "Conversation",
            listOf("Pick between tea and coffee"), listOf("pick between", "choose between", "pick one", "choose one"),
        ) { ctx ->
            val body = ctx.quoted ?: SamNlp.afterAny(ctx.clean, listOf("between", "choose between", "pick", "choose"))
            val options = body.split(" or ", ",").map { it.trim() }.filter { it.isNotBlank() }
            if (options.size < 2) "Give me at least two options, separated by or." else options.random()
        }

        say(
            "chat.eight_ball", "Magic eight ball", "Conversation",
            listOf("Ask the magic eight ball"), listOf("magic 8 ball", "magic eight ball", "eight ball"),
        ) { EIGHT_BALL.random() }

        say(
            "chat.rock_paper", "Rock paper scissors", "Conversation",
            listOf("Rock paper scissors"), listOf("rock paper scissors", "rock paper", "play rock paper"),
        ) { ctx ->
            val mine = listOf("rock", "paper", "scissors").random()
            val yours = when {
                ctx.clean.contains("paper") -> "paper"
                ctx.clean.contains("scissors") -> "scissors"
                else -> "rock"
            }
            val verdict = when {
                mine == yours -> "That is a draw."
                (mine == "rock" && yours == "scissors") || (mine == "paper" && yours == "rock") || (mine == "scissors" && yours == "paper") -> "I win."
                else -> "You win."
            }
            "You chose $yours, I chose $mine. $verdict"
        }

        say(
            "chat.random_colour", "Random colour", "Conversation",
            listOf("Give me a random colour"), listOf("random colour", "random color", "pick a colour", "pick a color"),
        ) { COLOURS.random() }

        say(
            "chat.shuffle", "Shuffle a list", "Conversation",
            listOf("Shuffle one two three four"), listOf("shuffle", "randomise the order", "mix up"),
        ) { ctx ->
            val body = ctx.quoted ?: ctx.clean.substringAfter("shuffle", "").trim()
            val items = body.split(",").map { it.trim() }.filter { it.isNotBlank() }
            val list = if (items.size > 1) items else body.split(' ').filter { it.isNotBlank() }
            if (list.size < 2) "Give me at least two things to shuffle." else list.shuffled().joinToString(", ")
        }

        // ── Live data ───────────────────────────────────────────────────────

        say(
            "live.weather", "Weather", "Live data",
            listOf("What is the weather?"), listOf("whats the weather", "weather today", "weather right now", "is it sunny"),
        ) { ctx ->
            if (SamDeviceActions.host().openApp("weather")) {
                "I have opened your weather app. I cannot read live weather myself, because Prism has no weather provider connected."
            } else {
                liveData("the weather")
            }
        }

        say(
            "live.forecast", "Weather forecast", "Live data",
            listOf("What is the forecast for tomorrow?"), listOf("weather tomorrow", "forecast", "weather this week"),
        ) { ctx -> liveData("a forecast") }

        say(
            "live.rain", "Will it rain", "Live data",
            listOf("Will it rain today?"), listOf("will it rain", "do i need an umbrella", "is it going to rain"),
        ) { ctx -> liveData("rain radar") }

        say(
            "live.news", "News", "Live data",
            listOf("What is the news?"), listOf("news", "headlines", "latest news"),
        ) { ctx ->
            if (SamDeviceActions.host().openApp("news")) "I have opened your news app." else liveData("the news")
        }

        say(
            "live.traffic", "Traffic", "Live data",
            listOf("What is the traffic like?"), listOf("traffic", "how is the traffic", "road conditions"),
        ) { ctx -> liveData("live traffic") }

        say(
            "live.sports", "Sports scores", "Live data",
            listOf("What is the score?"), listOf("the score", "sports scores", "who won the game", "match result"),
        ) { ctx -> liveData("sports results") }

        say(
            "live.stocks", "Share price", "Live data",
            listOf("What is the share price of Apple?"), listOf("share price", "stock price", "how is the market", "stock market"),
        ) { ctx -> liveData("share prices") }

        say(
            "live.flights", "Flight status", "Live data",
            listOf("Is my flight on time?"), listOf("flight status", "is my flight", "flight delayed"),
        ) { ctx -> liveData("flight status") }

        say(
            "live.package", "Track a package", "Live data",
            listOf("Track my package"), listOf("track my package", "package tracking", "where is my parcel", "track a parcel"),
        ) { ctx -> liveData("parcel tracking") }

        say(
            "live.air_quality", "Air quality", "Live data",
            listOf("What is the air quality?"), listOf("air quality", "pollution level", "pollen count"),
        ) { ctx -> liveData("air quality readings") }

        say(
            "live.sunrise", "Sunrise and sunset", "Live data",
            listOf("When is sunrise?"), listOf("sunrise", "sunset", "when does the sun set", "golden hour"),
        ) { ctx -> liveData("sunrise and sunset times") }

        // ── Productivity ────────────────────────────────────────────────────

        say(
            "productivity.focus", "Focus mode", "Productivity",
            listOf("Start focus mode"), listOf("focus mode", "deep work", "start focusing"),
        ) { ctx ->
            val seconds = ctx.duration ?: 25 * 60L
            SamDeviceActions.host().setDoNotDisturb(true)
            did(
                SamDeviceActions.host().setTimer(seconds, "Focus"),
                "Focus started for ${SamNlp.formatDuration(seconds)}, with do not disturb on.",
            )
        }

        say(
            "productivity.deadline", "Plan a deadline", "Productivity",
            listOf("Plan a deadline in 5 days"), listOf("deadline plan", "plan my deadline", "i have a deadline"),
        ) { ctx ->
            val days = ctx.numbers.firstOrNull()?.toInt() ?: return@say "How many days do you have?"
            if (days <= 0) return@say "The deadline needs at least one day."
            val plan = (1..min(days, 5)).joinToString("; ") { day ->
                when (day) {
                    1 -> "day 1: gather everything and write the outline"
                    days -> "day $days: finish, check and hand over"
                    else -> "day $day: the hardest unfinished section, first thing"
                }
            }
            "With $days days: $plan. Leave the last day for checking, not for writing."
        }

        say(
            "productivity.agenda", "Meeting agenda", "Productivity",
            listOf("Make a meeting agenda"), listOf("meeting agenda", "write an agenda", "agenda for"),
        ) { "A workable agenda: the decision to be made, two minutes of context, the options, the risks, the decision, and who does what by when. Keep it to thirty minutes." }

        say(
            "productivity.standup", "Standup notes", "Productivity",
            listOf("Standup notes"), listOf("standup notes", "daily standup", "scrum standup"),
        ) { "Three lines: what you finished, what you are on now, and what is blocking you. If the third line is empty, say so plainly." }

        say(
            "productivity.time_block", "Time blocking", "Productivity",
            listOf("Time block my day"), listOf("time block", "block out my day", "plan my time"),
        ) { ctx ->
            val hours = ctx.numbers.firstOrNull() ?: 8.0
            "Block ${SamNlp.format(hours)} hours into three parts: the hardest work first for half of it, meetings and messages for a quarter, and the rest for the small things."
        }

        say(
            "productivity.eisenhower", "Eisenhower matrix", "Productivity",
            listOf("How do I prioritise?"), listOf("eisenhower", "prioritise my tasks", "prioritize my tasks", "what should i do first"),
        ) { "Sort each task on two questions: is it urgent, and is it important. Important and urgent: do it now. Important and not urgent: schedule it. Urgent and not important: hand it over. Neither: drop it." }

        say(
            "productivity.two_minute", "Two minute rule", "Productivity",
            listOf("What is the two minute rule?"), listOf("two minute rule", "2 minute rule"),
        ) { "If it takes under two minutes, do it now. The cost of remembering and re-reading it later is higher than the task." }

        say(
            "productivity.daily_plan", "Plan the day", "Productivity",
            listOf("Plan my day"), listOf("plan my day", "daily plan", "my plan for today"),
        ) { ctx ->
            "For ${SamNlp.formatDate(ctx.today)}: pick one thing that must be done, two that should be, and leave an hour unbooked. Tell me the must-do and I will set a timer for it."
        }

        say(
            "productivity.word_goal", "Writing goal", "Productivity",
            listOf("I need 2000 words in 4 days"), listOf("word goal", "writing goal", "words per day"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me the total words and the days."
            val words = numbers[0]
            val days = numbers[1]
            if (days <= 0) return@say "The days have to be more than zero."
            "That is ${SamNlp.format(ceil(words / days))} words a day. At 250 words in a 25 minute pomodoro, that is ${SamNlp.format(ceil(words / days / 250))} sessions."
        }

        say(
            "productivity.email_draft", "Draft an email", "Productivity",
            listOf("Draft an email asking for a meeting"), listOf("draft an email", "draft a message", "write an email asking"),
        ) { ctx ->
            val topic = ctx.recipient ?: ctx.quoted ?: "the subject"
            "A short draft: Hello, I am writing about $topic. Could we find twenty minutes this week? I am free on Tuesday afternoon and Thursday morning. Thanks."
        }

        // ── Travel ──────────────────────────────────────────────────────────

        say(
            "travel.packing", "Packing list", "Travel",
            listOf("Make me a packing list for 3 days"), listOf("packing list", "what should i pack", "pack for"),
        ) { ctx ->
            val days = ctx.numbers.firstOrNull()?.toInt()?.coerceIn(1, 30) ?: 3
            val tops = min(days, 7)
            "For $days days: $tops tops, ${max(1, tops / 2)} bottoms, enough underwear for $days days plus one, one warm layer, one waterproof, toiletries in a clear bag, chargers, medication, and your documents. Wear the heaviest shoes on the journey."
        }

        say(
            "travel.jetlag", "Jet lag", "Travel",
            listOf("How do I get over jet lag?"), listOf("jet lag", "jetlag", "time difference tiredness"),
        ) { ctx ->
            val hours = ctx.numbers.firstOrNull()?.toInt()
            val detail = if (hours != null) "A $hours hour shift takes roughly ${max(1, abs(hours) / 3)} days to settle. " else ""
            detail + "Move your sleep toward the new time before you fly, get daylight in the morning at your destination, keep water up, and avoid alcohol on the flight."
        }

        say(
            "travel.tipping", "Tipping", "Travel",
            listOf("How much should I tip?"), listOf("how much should i tip", "tipping in", "tipping abroad"),
        ) { "In the United States 15 to 20 percent in restaurants is expected. In the United Kingdom 10 percent is common when service is not included. In much of Europe and Japan, rounding up or nothing is normal. Check whether service is already on the bill." }

        say(
            "travel.voltage", "Plugs and voltage", "Travel",
            listOf("Do I need a plug adapter for America?"), listOf("voltage converter", "plug adapter", "travel adapter", "power adapter"),
        ) { "The United Kingdom runs at 230 volts and 50 Hz on type G plugs. The United States and Canada run at 120 volts and 60 Hz on type A and B. You need a plug adapter, and a voltage converter for anything that is not dual voltage." }

        say(
            "travel.luggage", "Luggage allowance", "Travel",
            listOf("What is the luggage allowance?"), listOf("luggage weight", "baggage allowance", "how heavy can my bag be"),
        ) { "A common checked allowance is 23 kilograms per bag, with 7 to 10 kilograms for cabin baggage. The exact figures are the airline's, so check your booking." }

        say(
            "travel.budget", "Travel budget", "Travel",
            listOf("Travel budget for 10 days at 80 a day"), listOf("travel budget", "holiday budget", "trip budget"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me the days and the daily spend."
            val total = numbers[0] * numbers[1]
            "That is ${SamNlp.format(total)} for spending, plus travel and accommodation. Add 15 percent for the things nobody plans for."
        }

        say(
            "travel.mileage", "Mileage cost", "Travel",
            listOf("What is 120 miles at 45 pence a mile?"), listOf("mileage", "mileage cost", "cost per mile"),
        ) { ctx ->
            val numbers = ctx.numbers
            if (numbers.size < 2) return@say "Tell me the miles and the rate per mile."
            "That comes to ${SamNlp.format(numbers[0] * numbers[1])}."
        }

        say(
            "travel.flight_time", "Flight time", "Travel",
            listOf("How long is a 5000 km flight?"), listOf("flight time", "how long is the flight", "how long to fly"),
        ) { ctx ->
            val q = ctx.quantity
            val km = if (q == null) null else if (q.unit == "km") q.value else SamNlp.convert(q, "km")
            if (km == null) return@say "Tell me the distance in kilometres."
            val hours = km / 800.0 + 0.5
            "About ${SamNlp.format(hours)} hours in the air, at 800 kilometres an hour plus half an hour for the climb and descent."
        }

        // ── Cooking ─────────────────────────────────────────────────────────

        say(
            "cooking.scale", "Scale a recipe", "Cooking",
            listOf("Scale a recipe from 4 to 6"), listOf("scale a recipe", "scale the recipe", "double a recipe", "halve a recipe"),
        ) { ctx ->
            val numbers = ctx.numbers
            val factor = when {
                ctx.clean.contains("double") -> 2.0
                ctx.clean.contains("halve") || ctx.clean.contains("half") -> 0.5
                ctx.clean.contains("triple") -> 3.0
                numbers.size >= 2 && numbers[0] != 0.0 -> numbers[1] / numbers[0]
                else -> null
            } ?: return@say "Tell me the original servings and the new ones, for example, from 4 to 6."
            "Multiply every quantity by ${SamNlp.format(factor)}. Cooking times stay roughly the same; check the middle rather than trusting the clock."
        }

        say(
            "cooking.butter", "Butter measures", "Cooking",
            listOf("How many cups is a stick of butter?"), listOf("stick of butter", "butter to cups", "butter in cups"),
        ) { ctx ->
            val sticks = ctx.first ?: 1.0
            "$sticks ${if (sticks == 1.0) "stick" else "sticks"} of butter is ${SamNlp.format(sticks * 113)} grams, or ${SamNlp.format(sticks * 0.5)} US cups."
        }

        say(
            "cooking.rice", "Rice to water", "Cooking",
            listOf("How much water for 2 cups of rice?"), listOf("water for rice", "rice to water", "how much water for"),
        ) { ctx ->
            val cups = ctx.first ?: 1.0
            "Use ${SamNlp.format(cups)} cups of rice to ${SamNlp.format(cups * 2)} cups of water. Bring it to the boil, cover, and leave it on the lowest heat for 12 minutes, then rest it for 5."
        }

        say(
            "cooking.meat_temp", "Safe meat temperatures", "Cooking",
            listOf("What temperature is chicken safe at?"), listOf("meat temperature", "safe temperature for", "is chicken cooked"),
        ) { ctx ->
            val meat = ctx.clean
            val answer = when {
                meat.contains("chicken") || meat.contains("turkey") -> "Poultry needs 74 degrees Celsius in the thickest part."
                meat.contains("pork") -> "Pork needs 63 degrees Celsius, rested for three minutes."
                meat.contains("beef") || meat.contains("lamb") -> "Beef and lamb are safe at 63 degrees Celsius, and better rested."
                meat.contains("fish") -> "Fish is done at 63 degrees Celsius, or when it flakes."
                else -> "Poultry 74, pork 63, beef and lamb 63, fish 63, all in Celsius in the thickest part. Minced meat should reach 71."
            }
            answer
        }

        say(
            "cooking.substitute", "Cooking substitutes", "Cooking",
            listOf("What can I use instead of buttermilk?"), listOf("substitute for", "instead of", "replace in a recipe"),
        ) { ctx ->
            val text = ctx.clean
            when {
                text.contains("buttermilk") -> "Milk with a tablespoon of lemon juice or vinegar per cup, left for five minutes."
                text.contains("baking powder") -> "A quarter teaspoon of bicarbonate of soda plus half a teaspoon of cream of tartar per teaspoon."
                text.contains("self raising") || text.contains("self rising") -> "Plain flour with two teaspoons of baking powder per 150 grams."
                text.contains("egg") -> "For binding, a quarter cup of mashed banana or three tablespoons of aquafaba per egg."
                text.contains("butter") -> "The same weight of margarine, or three quarters of the weight in oil."
                else -> "Tell me the ingredient, such as, what can I use instead of buttermilk."
            }
        }

        say(
            "cooking.cup_grams", "Cups in grams", "Cooking",
            listOf("How many grams in a cup of flour?"), listOf("cup in grams", "grams in a cup", "cups to grams"),
        ) { ctx ->
            val text = ctx.clean
            val grams = when {
                text.contains("flour") -> 120
                text.contains("sugar") -> 200
                text.contains("butter") -> 227
                text.contains("rice") -> 185
                text.contains("oats") -> 90
                else -> 0
            }
            if (grams == 0) "A US cup is 120 grams of flour, 200 of sugar, 227 of butter, 185 of rice or 90 of oats. Which ingredient?" else "One US cup of that is about $grams grams."
        }

        // --- more skills below ---
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    private fun conversion(
        id: String,
        name: String,
        from: String,
        to: String,
        keys: List<String>,
    ) {
        say(id, name, "Conversions", listOf("Convert 5 ${SamNlp.unitLabel(from)} to ${SamNlp.unitLabel(to)}"), keys) { ctx ->
            val parsed = ctx.quantity
            val source = when {
                parsed != null && parsed.unit == from -> parsed
                parsed != null && SamNlp.unitInfo(parsed.unit)?.category == SamNlp.unitInfo(from)?.category -> parsed
                else -> null
            }
            val value = source?.value ?: ctx.first
            if (value == null) {
                "How many ${SamNlp.unitLabel(from)} should I convert?"
            } else {
                val converted = SamNlp.convert(SamNlp.Quantity(value, source?.unit ?: from), to)
                if (converted == null) {
                    "I could not convert that."
                } else {
                    "${SamNlp.format(value)} ${SamNlp.unitLabel(source?.unit ?: from)} is ${SamNlp.format(converted)} ${SamNlp.unitLabel(to)}."
                }
            }
        }
    }

    /** Evaluates "12 plus 9", "8 times 7" and the like. */
    private fun arithmetic(text: String): Double? {
        val numbers = SamNlp.numbers(text)
        if (numbers.size < 2) return null
        val a = numbers[0]
        val b = numbers[1]
        return when {
            text.contains("divided by") || text.contains("over") -> if (b == 0.0) null else a / b
            text.contains("multiplied by") || text.contains("times") -> a * b
            text.contains("minus") || text.contains("subtract") || text.contains("less") -> a - b
            text.contains("plus") || text.contains("add") || text.contains("sum of") -> a + b
            else -> null
        }
    }

    private fun monthNamed(text: String): java.time.Month? {
        val months = listOf(
            "january" to java.time.Month.JANUARY, "february" to java.time.Month.FEBRUARY,
            "march" to java.time.Month.MARCH, "april" to java.time.Month.APRIL,
            "may" to java.time.Month.MAY, "june" to java.time.Month.JUNE,
            "july" to java.time.Month.JULY, "august" to java.time.Month.AUGUST,
            "september" to java.time.Month.SEPTEMBER, "october" to java.time.Month.OCTOBER,
            "november" to java.time.Month.NOVEMBER, "december" to java.time.Month.DECEMBER,
        )
        return months.firstOrNull { text.contains(it.first) }?.second
    }

    private fun cityNamed(text: String): String? =
        CITY_OFFSETS.keys.firstOrNull { text.contains(it.lowercase(Locale.UK)) }

    private val CITY_OFFSETS: Map<String, Int> = mapOf(
        "London" to 0, "Reykjavik" to 0, "Paris" to 1, "Berlin" to 1, "Rome" to 1,
        "Madrid" to 1, "Lagos" to 1, "Cairo" to 2, "Johannesburg" to 2, "Moscow" to 3,
        "Istanbul" to 3, "Nairobi" to 3, "Dubai" to 4, "Karachi" to 5, "Delhi" to 5,
        "Dhaka" to 6, "Bangkok" to 7, "Singapore" to 8, "Beijing" to 8, "Tokyo" to 9,
        "Sydney" to 11, "Auckland" to 13, "Honolulu" to -10, "Los Angeles" to -8,
        "Denver" to -7, "Chicago" to -6, "Mexico City" to -6, "New York" to -5,
        "Toronto" to -5, "Sao Paulo" to -3, "Buenos Aires" to -3,
    )

    private const val FX_USD_EUR = 0.92
    private const val FX_EUR_USD = 1.09
    private const val FX_GBP_USD = 1.27
    private const val FX_USD_GBP = 0.79

    private val GAS_MARKS = listOf(140, 150, 160, 180, 190, 200, 220, 230, 240)

    /** The twelve star signs, by the day each one begins. */
    private enum class StarSign(val firstMonth: Int, val firstDay: Int, val secondMonth: Int, val secondDay: Int, val label: String) {
        ARIES(3, 21, 4, 19, "Aries"),
        TAURUS(4, 20, 5, 20, "Taurus"),
        GEMINI(5, 21, 6, 20, "Gemini"),
        CANCER(6, 21, 7, 22, "Cancer"),
        LEO(7, 23, 8, 22, "Leo"),
        VIRGO(8, 23, 9, 22, "Virgo"),
        LIBRA(9, 23, 10, 22, "Libra"),
        SCORPIO(10, 23, 11, 21, "Scorpio"),
        SAGITTARIUS(11, 22, 12, 21, "Sagittarius"),
        CAPRICORN(12, 22, 1, 19, "Capricorn"),
        AQUARIUS(1, 20, 2, 18, "Aquarius"),
        PISCES(2, 19, 3, 20, "Pisces"),
        ;

        companion object {
            fun of(month: Int, day: Int): String =
                values().firstOrNull { sign ->
                    (sign.firstMonth == month && day >= sign.firstDay) ||
                        (sign.secondMonth == month && day <= sign.secondDay)
                }?.label ?: "Capricorn"
        }
    }

    /**
     * The text a text tool should work on: quoted if it was quoted, otherwise whatever follows the
     * phrase that named the tool.
     */
    private fun argument(ctx: Ctx, vararg markers: String): String {
        ctx.quoted?.let { return it }
        for (marker in markers) {
            val at = ctx.clean.indexOf(marker)
            if (at >= 0) {
                val tail = ctx.clean.substring(at + marker.length).trim()
                if (tail.isNotEmpty()) return tail
            }
        }
        return ctx.clean
    }

    private fun morse(text: String): String =
        text.map { character ->
            when {
                character == ' ' -> "/"
                else -> MORSE[character] ?: ""
            }
        }.filter { it.isNotEmpty() }.joinToString(" ")

    private val MORSE: Map<Char, String> = mapOf(
        'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".",
        'F' to "..-.", 'G' to "--.", 'H' to "....", 'I' to "..", 'J' to ".---",
        'K' to "-.-", 'L' to ".-..", 'M' to "--", 'N' to "-.", 'O' to "---",
        'P' to ".--.", 'Q' to "--.-", 'R' to ".-.", 'S' to "...", 'T' to "-",
        'U' to "..-", 'V' to "...-", 'W' to ".--", 'X' to "-..-", 'Y' to "-.--",
        'Z' to "--..", '0' to "-----", '1' to ".----", '2' to "..---", '3' to "...--",
        '4' to "....-", '5' to ".....", '6' to "-....", '7' to "--...", '8' to "---..",
        '9' to "----.",
    )

    private val RANDOM = java.util.Random()

    private val JOKES = listOf(
        "I told the Wi-Fi we needed space, and now it will not connect.",
        "Why did the calendar break up with the clock? It needed more time.",
        "I asked the battery how it was, and it said it was drained.",
        "A programmer's favourite place to eat is the Foo Bar.",
        "Why was the phone so calm? It was on airplane mode.",
        "I would tell you a construction joke, but I am still working on it.",
        "The past, the present and the future walked into a bar. It was tense.",
        "Why do keyboards never sleep? They work two shifts.",
    )

    private val QUOTES = listOf(
        "Simplicity is the soul of efficiency. Austin Freeman.",
        "The best way out is always through. Robert Frost.",
        "Well done is better than well said. Benjamin Franklin.",
        "It always seems impossible until it is done. Nelson Mandela.",
        "The only way to do great work is to love what you do. Steve Jobs.",
        "Not everything that is faced can be changed, but nothing can be changed until it is faced. James Baldwin.",
        "Tell me and I forget. Teach me and I remember. Involve me and I learn. Attributed to Benjamin Franklin.",
        "What we think, we become. Attributed to the Buddha.",
    )

    private val RIDDLES = listOf(
        "What has hands but cannot clap? A clock.",
        "What gets wetter the more it dries? A towel.",
        "What has a head and a tail but no body? A coin.",
        "The more you take, the more you leave behind. Footsteps.",
        "What has keys but cannot open locks? A piano.",
        "What can travel around the world while staying in a corner? A stamp.",
    )

    private val FACTS = listOf(
        "A day on Venus is longer than its year.",
        "Octopuses have three hearts.",
        "Honey does not spoil when it is kept sealed.",
        "The Eiffel Tower can stand about 15 centimetres taller in summer, because the iron expands.",
        "Bananas are berries, and strawberries are not.",
        "Light takes about 8 minutes and 20 seconds to reach us from the Sun.",
        "There are more possible chess games than there are atoms in the observable universe.",
        "The human nose can tell apart more than a trillion smells.",
    )

    private val COMPLIMENTS = listOf(
        "You ask good questions, and that is rarer than it sounds.",
        "You are more on top of this than you think.",
        "The fact that you are checking says a lot.",
        "You have good taste in assistants.",
        "You are doing better than the version of you from last year.",
        "That was a clear way to put it.",
        "You noticed the detail other people skip.",
        "You are consistent, and consistency is the whole trick.",
    )

    private val EIGHT_BALL = listOf(
        "Yes.", "No.", "Ask again later.", "It is likely.", "It is doubtful.",
        "Without a doubt.", "I cannot predict that now.", "Do not count on it.",
    )

    private val COLOURS = listOf(
        "Cobalt blue, #0047AB", "Coral, #FF7F50", "Emerald, #50C878",
        "Amber, #FFBF00", "Indigo, #4B0082", "Teal, #008080",
        "Crimson, #DC143C", "Lavender, #E6E6FA", "Slate, #708090", "Saffron, #F4C430",
    )

    // ── Public API ─────────────────────────────────────────────────────────

    /**
     * Answers, or null when no skill recognised the request.
     *
     * Null is not a failure: it is the signal that this sentence is for a text model, if one is
     * configured. Guessing when nothing matched is worse than saying nothing, because a confident
     * wrong hour for an alarm is not a small error.
     */
    /**
     * A sentence handed to Mathy, with an honest fallback when it cannot read one out.
     *
     * The fallback shows the shape that works rather than saying it did not understand, because a
     * person who wrote something close needs to see what close looks like.
     */
    private fun mathy(request: String, what: String): String {
        val answer = Mathy.ask(request)
        if (answer != null) return answer.text
        return "I could not read $what out of that. Say it as an expression, for example: the derivative " +
            "of x^3 + 5 * x^2 with respect to x, or solve 3 * x + 6 = 21."
    }

    fun respond(text: String): SamReply? {
        if (text.isBlank()) return null
        val ctx = Ctx(text)
        if (ctx.clean.isBlank()) return null
        var best: Entry? = null
        var bestScore = 0f
        for (entry in entries) {
            val score = entry.score(ctx.clean)
            if (score > bestScore) {
                bestScore = score
                best = entry
            }
        }
        val winner = best ?: return null
        if (bestScore < 0.55f) return null
        val answer = runCatching { winner.run(ctx) }.getOrElse { return null }
        if (answer.isBlank()) return null
        return SamReply(
            text = answer,
            skillId = winner.skill.id,
            category = winner.skill.category,
            confidence = bestScore,
            acted = true,
        )
    }

    /** Every skill, for a settings screen that shows what Sam can do. */
    fun all(): List<Skill> = entries.map { it.skill }

    fun count(): Int = entries.size

    /** The skills grouped by category, in registration order. */
    fun grouped(): List<Pair<String, List<Skill>>> =
        all().groupBy { it.category }.map { it.key to it.value }

    /**
     * The honest "I cannot see that from here" answer, used by every live-data skill.
     *
     * It names what is missing rather than apologising vaguely, because "I need a weather service
     * connected" tells the user what to do and "sorry, I cannot help with that" does not.
     */
    private fun liveData(what: String): String =
        "I cannot read $what without a live data source. Prism is not connected to a provider for $what, and I will not guess numbers. Ask me for anything on this device and I will do that instead."
}
