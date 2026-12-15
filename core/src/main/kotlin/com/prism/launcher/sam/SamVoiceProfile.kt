package com.prism.launcher.sam

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A small description of a voice, and the enrollment that lets Sam recognise one.
 *
 * ## What is measured, and why not a model
 *
 * A voiceprint here is five numbers taken from the audio itself: fundamental frequency (how high
 * the voice sits), spectral centroid and spread (where its energy is and how broad it is), loudness,
 * and syllable rate. Those are the properties that differ most between two people reading the same
 * phrase, and they are cheap enough to compute on a phone with no model, no network and no
 * training. A neural speaker embedding would separate voices better, but it would also mean that
 * Sam stopped working when the model was missing, which is exactly the failure the rest of this
 * work exists to remove.
 *
 * ## Enrollment is per phrase
 *
 * The user repeats "Hey Sam" three times, "Okay Sam" three times and "Sam" three times. Each
 * phrase is stored separately, because a short word and a two-word greeting are not the same
 * acoustic event: averaging all nine into one print would blur both. Matching therefore compares
 * against the best entry for the phrase that was actually heard.
 *
 * ## What this is not
 *
 * It is not speaker identification: it does not say "this is Alice" out of a list. It says "this
 * sounds like the person who enrolled on this device", which is what deciding whether the user is
 * talking to Sam requires. The threshold is deliberately conservative; a false accept means Sam
 * answering somebody else in the room.
 */
object SamVoiceProfile {

    private const val PREFS = "prism_sam_voice"
    private const val KEY = "prints"

    val PHRASES = listOf("hey sam", "okay sam", "sam")

    const val REPEATS = 3

    /** One utterance, reduced to the handful of numbers that carry a voice. */
    data class Print(
        val pitchHz: Float,
        val centroidHz: Float,
        val spreadHz: Float,
        val energy: Float,
        val rate: Float,
    ) {
        /**
         * Distance from another print, 0 for identical.
         *
         * Pitch, centroid and spread are compared in log space because hearing is logarithmic:
         * 100 Hz to 120 Hz is a much bigger difference than 300 Hz to 320 Hz, and a linear
         * comparison would call those the same.
         */
        fun distance(other: Print): Float {
            val pitch = ln((pitchHz.coerceAtLeast(40f)) / other.pitchHz.coerceAtLeast(40f))
            val centroid = ln((centroidHz.coerceAtLeast(80f)) / other.centroidHz.coerceAtLeast(80f))
            val spread = ln((spreadHz.coerceAtLeast(40f)) / other.spreadHz.coerceAtLeast(40f))
            val energy = (energy - other.energy) / 12f
            val rate = (rate - other.rate) / 2.5f
            return sqrt(
                2.2f * pitch * pitch +
                    0.9f * centroid * centroid +
                    0.5f * spread * spread +
                    0.4f * energy * energy +
                    0.8f * rate * rate
            )
        }
    }

    /** Returns null when nothing voiced enough was found, rather than a print of silence. */
    fun analyze(pcm: ShortArray, sampleRate: Int): Print? {
        if (sampleRate <= 0 || pcm.size < 1024) return null
        val frame = 1024
        val hop = 512

        var frames = 0
        var pitchSum = 0f
        var centroidSum = 0f
        var spreadSum = 0f
        var energySum = 0f
        var onsets = 0
        var loudBefore = false
        var previousRms = 0f

        var offset = 0
        while (offset + frame <= pcm.size) {
            var sum = 0.0
            for (i in 0 until frame) {
                val v = pcm[offset + i] / 32768f
                sum += v * v
            }
            val rms = sqrt(sum / frame).toFloat()
            if (rms > 0.015f) {
                frames++
                energySum += (20.0 * ln(rms.toDouble().coerceAtLeast(1e-6)) / ln(10.0)).toFloat()
                autocorrelationPitch(pcm, offset, frame, sampleRate)?.let { pitchSum += it }
                val (centroid, spread) = spectrum(pcm, offset, frame, sampleRate)
                centroidSum += centroid
                spreadSum += spread
                // A syllable is a rise in loudness after a quieter stretch. Counting those gives
                // the rate at which this person speaks, which differs noticeably between people.
                if (!loudBefore && previousRms <= 0.015f) onsets++
                loudBefore = true
            } else {
                loudBefore = false
            }
            previousRms = rms.toFloat()
            offset += hop
        }

        if (frames < 3) return null
        val seconds = (pcm.size.toFloat() / sampleRate).coerceAtLeast(0.1f)
        return Print(
            pitchHz = pitchSum / frames,
            centroidHz = centroidSum / frames,
            spreadHz = spreadSum / frames,
            energy = energySum / frames,
            rate = onsets / seconds,
        )
    }

    /**
     * Fundamental frequency by autocorrelation.
     *
     * The window is limited to 70..400 Hz, the range a speaking voice lives in. Outside it the
     * autocorrelation peak is usually a harmonic, and a voiceprint built from harmonics clusters
     * every voice together.
     */
    private fun autocorrelationPitch(pcm: ShortArray, offset: Int, frame: Int, sampleRate: Int): Float? {
        val minLag = sampleRate / 400
        val maxLag = sampleRate / 70
        if (maxLag >= frame) return null
        var bestLag = 0
        var best = 0f
        for (lag in minLag..maxLag) {
            var sum = 0f
            var norm = 0f
            for (i in 0 until frame - lag) {
                val a = pcm[offset + i] / 32768f
                val b = pcm[offset + i + lag] / 32768f
                sum += a * b
                norm += a * a
            }
            if (norm <= 1e-6f) continue
            val score = sum / norm
            if (score > best) {
                best = score
                bestLag = lag
            }
        }
        if (bestLag == 0 || best < 0.2f) return null
        return sampleRate.toFloat() / bestLag
    }

    /**
     * Where the energy sits, and how widely it is spread.
     *
     * A coarse band analysis rather than a full FFT: 96 bands between 80 Hz and 4 kHz is plenty for
     * a centroid, and it keeps the analysis allocation-free and fast enough to run while recording.
     */
    private fun spectrum(pcm: ShortArray, offset: Int, frame: Int, sampleRate: Int): Pair<Float, Float> {
        val bands = 96
        val low = 80f
        val high = min(4000f, sampleRate / 2f - 100f)
        if (high <= low) return 0f to 0f
        var weighted = 0f
        var total = 0f
        var weightedSq = 0f
        for (band in 0 until bands) {
            val hz = low + (high - low) * band / (bands - 1)
            val omega = 2.0 * Math.PI * hz / sampleRate
            var re = 0.0
            var im = 0.0
            var i = 0
            while (i < frame) {
                // Hann window, so a band next to a strong one is not filled in by leakage.
                val w = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / (frame - 1))
                val v = pcm[offset + i] / 32768.0 * w
                re += v * Math.cos(omega * i)
                im -= v * Math.sin(omega * i)
                i++
            }
            val magnitude = sqrt(re * re + im * im).toFloat()
            weighted += hz * magnitude
            weightedSq += hz * hz * magnitude
            total += magnitude
        }
        if (total <= 1e-6f) return 0f to 0f
        val centroid = weighted / total
        val variance = (weightedSq / total - centroid * centroid).coerceAtLeast(0f)
        return centroid to sqrt(variance)
    }

    // ── Storage ─────────────────────────────────────────────────────────────

    /** Enrollments per phrase, in the order they were made. */
    fun prints(phrase: String): List<Print> {
        val raw = prefs().getString(KEY, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(raw)
            val array = root.optJSONArray(normalise(phrase)) ?: return emptyList()
            (0 until array.length()).mapNotNull { index ->
                val o = array.optJSONObject(index) ?: return@mapNotNull null
                Print(
                    pitchHz = o.optDouble("p", 0.0).toFloat(),
                    centroidHz = o.optDouble("c", 0.0).toFloat(),
                    spreadHz = o.optDouble("s", 0.0).toFloat(),
                    energy = o.optDouble("e", 0.0).toFloat(),
                    rate = o.optDouble("r", 0.0).toFloat(),
                )
            }
        }.getOrElse {
            PrismPlatform.log.info("SamVoice", "Voice profile unreadable; treating it as empty")
            emptyList()
        }
    }

    fun enrolledCount(phrase: String): Int = prints(phrase).size

    /** True once every phrase has been said the required number of times. */
    fun isEnrolled(): Boolean = PHRASES.all { enrolledCount(it) >= REPEATS }

    /**
     * Adds one attempt.
     *
     * Replaces the oldest attempt for that phrase once there are [REPEATS], so re-enrolling a
     * phrase on a loud day does not permanently skew the profile toward that day.
     */
    @Synchronized
    fun enroll(phrase: String, print: Print) {
        val key = normalise(phrase)
        val existing = prints(phrase).toMutableList()
        existing.add(print)
        val kept = existing.takeLast(REPEATS)
        val raw = prefs().getString(KEY, "").orEmpty()
        val root = runCatching { if (raw.isBlank()) JSONObject() else JSONObject(raw) }
            .getOrElse { JSONObject() }
        val array = JSONArray()
        for (p in kept) {
            array.put(JSONObject().apply {
                put("p", p.pitchHz.toDouble())
                put("c", p.centroidHz.toDouble())
                put("s", p.spreadHz.toDouble())
                put("e", p.energy.toDouble())
                put("r", p.rate.toDouble())
            })
        }
        root.put(key, array)
        prefs().edit().putString(KEY, root.toString()).apply()
    }

    /** The best match against one phrase, 0..1, or null when that phrase was never enrolled. */
    fun score(phrase: String, print: Print): Float? {
        val samples = prints(phrase)
        if (samples.isEmpty()) return null
        val best = samples.minOf { it.distance(print) }
        // 0.35 is a close match, 1.1 is somebody else. Mapped to a score so callers can threshold.
        return (1f - best / 1.4f).coerceIn(0f, 1f)
    }

    /**
     * Whether this audio sounds like the enrolled speaker, for whichever phrase was heard.
     *
     * With no enrollment at all it returns true: someone who has not set a profile up must not be
     * locked out of their own assistant. The gate only starts filtering once there is something to
     * filter against, which is also what makes the onboarding step optional rather than a wall.
     */
    fun matches(print: Print, phrase: String? = null): Boolean {
        if (!isEnrolled()) return true
        val candidates = if (phrase != null) listOf(phrase) else PHRASES
        val scores = candidates.mapNotNull { score(it, print) }
        if (scores.isEmpty()) return true
        return scores.max() >= 0.55f
    }

    fun reset() = prefs().edit().remove(KEY).apply()

    /** A sentence for the settings screen: how far enrollment has got. */
    fun summary(): String {
        if (!isEnrolled()) {
            val done = PHRASES.sumOf { enrolledCount(it).coerceAtMost(REPEATS) }
            return "Not set up yet: $done of ${PHRASES.size * REPEATS} samples recorded. " +
                "Repeat each phrase three times so Sam learns your voice."
        }
        val pitches = PHRASES.mapNotNull { prints(it).firstOrNull()?.pitchHz }.filter { it > 0f }
        val pitch = if (pitches.isEmpty()) "" else " Average pitch ${pitches.average().roundToInt()} Hz."
        return "Your voice is set up: 9 samples across 3 phrases.$pitch Sam uses it to tell when " +
            "you are the one speaking."
    }

    /** The phrases that wake her. Three, and nothing that merely resembles one. */
    val WAKE_PHRASES = listOf("hey sam", "okay sam", "sam")

    /** What may come before the name. Anything else in front of "sam" is not a greeting. */
    private val GREETINGS = setOf("hey", "okay")

    /**
     * The name as the recogniser spells it.
     *
     * "Sammy" and "sammie" are how a softly spoken "Sam" comes back, so they are the same wake
     * word rather than new ones: enrollment still asks for "Sam", and each spelling is listed here
     * rather than guessed at with an edit distance.
     */
    private val NAME_WORDS = setOf("sam", "sammy", "sammie", "sam's")

    /**
     * The wake word a transcript begins with, or null.
     *
     * EXACT, ON WHOLE WORDS, AT THE START. The previous version allowed one edit per word, which is
     * how a conversation in the next room woke her: "sun", "san", "sad" and "sat" are each one edit
     * from "sam". A near miss is not a wake word any more.
     *
     * The greeting is checked before the name alone, so "hey sam, what is the time" reports the
     * greeting and leaves the question, rather than leaving "sam, what is the time".
     *
     * Returns the phrase as it is enrolled ("hey sam", "okay sam", "sam") rather than as it was
     * heard, so a voiceprint can be keyed by it.
     */
    fun wakeWordIn(transcript: String): String? {
        val words = normalise(transcript).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        if (words.size >= 2 && words[0] in GREETINGS && words[1] in NAME_WORDS) {
            return words[0] + " sam"
        }
        return if (words[0] in NAME_WORDS) "sam" else null
    }

    /** True when the sentence starts by addressing her. */
    fun isAddressed(transcript: String): Boolean = wakeWordIn(transcript) != null

    /**
     * The transcript with the wake word removed, which is the actual request.
     *
     * Dropped by WORD rather than by character offset, so the punctuation that belonged to the name
     * goes with it: "Sam, what's the time" leaves "what's the time" rather than ", what's the time".
     * The rest keeps its own capitalisation.
     */
    fun stripWakeWord(transcript: String): String {
        val wake = wakeWordIn(transcript) ?: return transcript.trim()
        val drop = wake.split(' ').size
        val rawWords = transcript.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (rawWords.size <= drop) return ""
        return rawWords.drop(drop).joinToString(" ")
            .trim()
            .trimStart(',', '.', '!', '?', ':', '-', ';')
            .trim()
    }

    private fun normalise(text: String): String =
        text.lowercase().replace(Regex("[^a-z0-9' ]"), " ").replace(Regex(" +"), " ").trim()

    private fun prefs() = PrismPlatform.host.prefs(PREFS)
}
