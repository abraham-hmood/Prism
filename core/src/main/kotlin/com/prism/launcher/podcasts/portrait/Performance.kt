package com.prism.launcher.podcasts.portrait

import com.prism.launcher.podcasts.ScriptLine
import com.prism.launcher.speech.EspeakIpa
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The mouth, frame by frame, from what is actually being said.
 *
 * Each line's words become phonemes (Prism's own phonemiser), each phoneme a mouth shape -- jaw,
 * lips, tongue -- and the phonemes are laid over the line's audio: its voiced stretches found from
 * the loudness, phrases matched to them in order, and each phoneme given its share of the time by
 * its usual length (a stressed vowel long, a stop short). Then the shapes are blended the way speech
 * actually moves: the lips get ready for a sound before it is heard (about 40 ms early), every
 * articulator eases from shape to shape rather than snapping, the lips still meet fully for "m",
 * "b" and "p", and the jaw opens further on the louder syllables.
 */
object LipSync {

    const val FRAME_MS = 20
    /** Channels per frame: jaw, round, stretch, press, upperRaise, lowerDrop, tuck, tongueUp, tongueOut, tongueBack, energy, breath. */
    const val CHANNELS = 12

    class Track(val frames: Int, private val data: ByteArray) {
        fun at(ms: Long): FloatArray {
            if (frames == 0) return FloatArray(CHANNELS)
            val f = (ms / FRAME_MS).toInt().coerceIn(0, frames - 1)
            val g = min(frames - 1, f + 1)
            val t = (ms % FRAME_MS) / FRAME_MS.toFloat()
            return FloatArray(CHANNELS) { c -> ((data[f * CHANNELS + c].toInt() and 0xFF) * (1 - t) + (data[g * CHANNELS + c].toInt() and 0xFF) * t) / 255f }
        }
        fun bytes(): ByteArray = data
    }

    fun load(file: File): Track? = runCatching {
        val b = file.readBytes()
        if (b.size < 8 || String(b, 0, 4, Charsets.US_ASCII) != "LIP2") null else Track((b.size - 8) / CHANNELS, b.copyOfRange(8, b.size))
    }.getOrNull()

    fun save(track: Track, file: File) {
        file.parentFile?.mkdirs()
        file.writeBytes("LIP2".toByteArray(Charsets.US_ASCII) + byteArrayOf(2, FRAME_MS.toByte(), CHANNELS.toByte(), 0) + track.bytes())
    }

    // ── Mouth shapes ────────────────────────────────────────────────────

    /** jaw, round, stretch, press, upperRaise, lowerDrop, tuck, tongueUp, tongueOut, tongueBack. */
    private fun shape(p: String): FloatArray = when (p) {
        "p", "b", "m" -> f(press = 1f, jaw = 0.04f)
        "f", "v" -> f(jaw = 0.12f, tuck = 1f, upper = 0.2f)
        "θ", "ð" -> f(jaw = 0.22f, tongueOut = 1f, stretch = 0.2f)
        "t", "d", "n" -> f(jaw = 0.2f, tongueUp = 1f, stretch = 0.15f)
        "l" -> f(jaw = 0.32f, tongueUp = 1f)
        "s", "z" -> f(jaw = 0.1f, stretch = 0.35f, tongueUp = 0.6f, upper = 0.15f)
        "ʃ", "ʒ", "tʃ", "dʒ" -> f(jaw = 0.18f, round = 0.65f, upper = 0.25f, tongueUp = 0.5f)
        "ɹ", "r" -> f(jaw = 0.18f, round = 0.5f)
        "w" -> f(jaw = 0.08f, round = 1f)
        "j" -> f(jaw = 0.15f, stretch = 0.5f, tongueUp = 0.3f)
        "k", "ɡ", "g", "ŋ" -> f(jaw = 0.28f, tongueBack = 1f)
        "h" -> f(jaw = 0.3f)
        "ɑ", "a", "ɑː", "aː" -> f(jaw = 0.9f, lower = 0.2f)
        "æ" -> f(jaw = 0.72f, stretch = 0.3f)
        "ʌ", "ə", "ɐ" -> f(jaw = 0.48f)
        "ɔ", "ɔː", "ɒ" -> f(jaw = 0.68f, round = 0.55f)
        "ɛ", "e" -> f(jaw = 0.55f, stretch = 0.3f)
        "ɜ", "ɜː", "ɚ", "ɝ" -> f(jaw = 0.35f, round = 0.4f)
        "ɪ", "ᵻ" -> f(jaw = 0.3f, stretch = 0.35f)
        "i", "iː" -> f(jaw = 0.2f, stretch = 0.7f)
        "ʊ" -> f(jaw = 0.3f, round = 0.6f)
        "u", "uː" -> f(jaw = 0.2f, round = 1f)
        "eɪ" -> f(jaw = 0.45f, stretch = 0.45f)
        "aɪ" -> f(jaw = 0.75f, stretch = 0.2f)
        "aʊ" -> f(jaw = 0.75f, round = 0.5f)
        "oʊ", "o", "əʊ" -> f(jaw = 0.5f, round = 0.8f)
        "ɔɪ" -> f(jaw = 0.55f, round = 0.5f, stretch = 0.2f)
        else -> f(jaw = 0.3f)
    }

    private fun f(jaw: Float = 0f, round: Float = 0f, stretch: Float = 0f, press: Float = 0f, upper: Float = 0f, lower: Float = 0f,
                  tuck: Float = 0f, tongueUp: Float = 0f, tongueOut: Float = 0f, tongueBack: Float = 0f) =
        floatArrayOf(jaw, round, stretch, press, upper, lower, tuck, tongueUp, tongueOut, tongueBack)

    private val DIPHTHONGS = listOf("eɪ", "aɪ", "aʊ", "oʊ", "ɔɪ", "əʊ", "tʃ", "dʒ")
    private val VOWELS = "ɑaæʌəɐɔɒɛeɜɚɝɪᵻiʊuo"

    private class Phone(val sound: String, val weight: Float, val pause: Boolean = false)

    /** Phonemes with their usual relative lengths; punctuation as pauses. */
    private fun phones(ipa: String): List<Phone> {
        val out = ArrayList<Phone>()
        var stressed = false
        var i = 0
        while (i < ipa.length) {
            val c = ipa[i]
            when {
                c == 'ˈ' || c == 'ˌ' -> { stressed = c == 'ˈ'; i++; continue }
                c in ",.;:!?—…" -> { out += Phone("", 3f, pause = true); i++; continue }
                c.isWhitespace() || c == 'ː' || c == '-' -> { i++; continue }
            }
            val two = if (i + 1 < ipa.length) ipa.substring(i, i + 2) else ""
            val sound = if (two in DIPHTHONGS) two else c.toString()
            i += sound.length
            val vowel = sound.first() in VOWELS
            val weight = when {
                sound in DIPHTHONGS && vowel -> 1.6f
                vowel -> if (stressed) 1.35f else 0.9f
                sound in setOf("p", "b", "t", "d", "k", "ɡ", "g") -> 0.6f
                sound in setOf("s", "z", "ʃ", "ʒ", "f", "v", "θ", "ð", "tʃ", "dʒ") -> 0.95f
                else -> 0.7f
            }
            if (vowel) stressed = false
            out += Phone(sound, weight)
        }
        return out
    }

    // ── Building a track ────────────────────────────────────────────────

    /** The track for an episode's 16-bit mono WAV and its transcript. */
    fun build(wav: File, lines: List<ScriptLine>): Track {
        val (energy, breath) = analyse(wav)
        val frames = energy.size
        val targets = Array(frames) { FloatArray(10) }
        val hasTarget = BooleanArray(frames)
        for ((index, line) in lines.withIndex()) {
            val start = (line.startMs / FRAME_MS).toInt().coerceIn(0, frames)
            val end = ((lines.getOrNull(index + 1)?.startMs ?: (frames.toLong() * FRAME_MS)) / FRAME_MS).toInt().coerceIn(start, frames)
            if (end - start < 3) continue
            val ipa = runCatching { EspeakIpa.english(com.prism.launcher.speech.EmotionSteering.strip(line.text)) }.getOrNull()
            if (ipa.isNullOrBlank()) continue
            align(phones(ipa), energy, start, end, targets, hasTarget)
        }
        // Frames no phoneme reached (no transcript, or no phonemiser): the loudness opens the jaw.
        for (fr in 0 until frames) if (!hasTarget[fr]) targets[fr][0] = (energy[fr] * 0.75f).coerceIn(0f, 0.8f)

        // Anticipation: the lips form a sound about 40 ms before it is heard.
        val lead = 2
        val shifted = Array(frames) { fr -> targets[min(frames - 1, fr + lead)].copyOf() }
        // Easing: forward and backward exponential smoothing (centred), slower for the jaw than the lips.
        val tau = floatArrayOf(55f, 35f, 35f, 22f, 35f, 40f, 30f, 30f, 30f, 40f)
        for (c in 0 until 10) {
            val a = exp(-FRAME_MS / tau[c])
            var s = 0f
            for (fr in 0 until frames) { s = a * s + (1 - a) * shifted[fr][c]; shifted[fr][c] = s }
            s = shifted.lastOrNull()?.get(c) ?: 0f
            for (fr in frames - 1 downTo 0) { s = a * s + (1 - a) * shifted[fr][c]; shifted[fr][c] = s }
        }
        val data = ByteArray(frames * CHANNELS)
        for (fr in 0 until frames) {
            val t = shifted[fr]
            // Closures are complete even after easing: the lips really do meet for "m", "b", "p".
            val pressPeak = targets[min(frames - 1, fr + lead)][3]
            if (pressPeak > 0.9f) { t[3] = max(t[3], 0.95f); t[0] = min(t[0], 0.08f) }
            // Louder syllables open wider.
            t[0] = (t[0] * (0.6f + 0.55f * energy[fr])).coerceIn(0f, 1f)
            for (c in 0 until 10) data[fr * CHANNELS + c] = (t[c].coerceIn(0f, 1f) * 255).toInt().toByte()
            data[fr * CHANNELS + 10] = (energy[fr] * 255).toInt().toByte()
            data[fr * CHANNELS + 11] = (breath[fr] * 255).toInt().toByte()
        }
        return Track(frames, data)
    }

    /** Lays [phones] over the voiced stretches of frames [start, end). */
    private fun align(phones: List<Phone>, energy: FloatArray, start: Int, end: Int, out: Array<FloatArray>, has: BooleanArray) {
        if (phones.none { !it.pause }) return
        // Voiced stretches, with gaps under 120 ms bridged.
        val voiced = (start until end).map { energy[it] > 0.12f }.toMutableList()
        var k = 0
        while (k < voiced.size) {
            if (!voiced[k]) { var j = k; while (j < voiced.size && !voiced[j]) j++; if (j - k < 6 && k > 0 && j < voiced.size) for (q in k until j) voiced[q] = true; k = j } else k++
        }
        val segments = ArrayList<IntRange>()
        k = 0
        while (k < voiced.size) { if (voiced[k]) { var j = k; while (j < voiced.size && voiced[j]) j++; segments += (start + k) until (start + j); k = j } else k++ }
        if (segments.isEmpty()) return
        // Phrases split at the pauses; one per voiced stretch when they match, else everything spread over all of them.
        val phrases = ArrayList<List<Phone>>()
        var cur = ArrayList<Phone>()
        for (p in phones) { if (p.pause) { if (cur.isNotEmpty()) { phrases += cur; cur = ArrayList() } } else cur += p }
        if (cur.isNotEmpty()) phrases += cur
        val pairs: List<Pair<List<Phone>, List<IntRange>>> = if (phrases.size == segments.size) phrases.zip(segments.map { listOf(it) })
        else listOf(phrases.flatten() to segments)
        for ((phrase, segs) in pairs) {
            val totalFrames = segs.sumOf { it.last - it.first + 1 }
            val totalWeight = phrase.sumOf { it.weight.toDouble() }.toFloat()
            val flat = segs.flatMap { it.toList() }
            var acc = 0f
            for (p in phrase) {
                val from = (acc / totalWeight * totalFrames).toInt()
                acc += p.weight
                val to = (acc / totalWeight * totalFrames).toInt().coerceAtMost(totalFrames)
                val s = shape(p.sound)
                for (q in from until max(from + 1, to)) { val fr = flat.getOrNull(q) ?: continue; out[fr] = s; has[fr] = true }
            }
        }
    }

    /** Loudness (0..1 on a speech dB scale) and breath-in moments, one value per frame. */
    private fun analyse(wav: File): Pair<FloatArray, FloatArray> {
        RandomAccessFile(wav, "r").use { raf ->
            var at = 12L; var rate = 24_000; var dataStart = 44L; var length = max(0L, raf.length() - 44)
            while (at + 8 <= raf.length()) {
                raf.seek(at)
                val id = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.US_ASCII)
                val size = Integer.reverseBytes(raf.readInt()).toLong() and 0xFFFFFFFFL
                if (id == "fmt ") { raf.seek(at + 12); rate = Integer.reverseBytes(raf.readInt()) }
                if (id == "data") { dataStart = at + 8; length = min(size, raf.length() - at - 8); break }
                at += 8 + size + (size and 1)
            }
            val n = rate * FRAME_MS / 1000
            val frames = (length / 2 / n).toInt()
            val energy = FloatArray(frames)
            val buf = ByteArray(n * 2)
            raf.seek(dataStart)
            for (fr in 0 until frames) {
                raf.readFully(buf)
                var e = 0.0
                for (i in 0 until n) { val x = ((buf[i * 2].toInt() and 0xFF) or (buf[i * 2 + 1].toInt() shl 8)).toShort() / 32768.0; e += x * x }
                val db = 20 * log10(sqrt(e / n) + 1e-9)
                energy[fr] = ((db + 45) / 30).toFloat().coerceIn(0f, 1f)
            }
            // A breath in rises through the last 600 ms of a pause of 250 ms or more.
            val breath = FloatArray(frames)
            var fr = 0
            while (fr < frames) {
                if (energy[fr] > 0.1f) { fr++; continue }
                var e = fr; while (e < frames && energy[e] <= 0.1f) e++
                if ((e - fr) * FRAME_MS >= 250 && e < frames) {
                    val span = min(e - fr, 600 / FRAME_MS)
                    for (q in 0 until span) breath[e - span + q] = sin(PI * q / span).toFloat()
                }
                fr = e
            }
            return energy to breath
        }
    }
}

/**
 * Everything else a face does while someone talks, from what is known about how faces move:
 *
 *  - **Blinks** come about 17 times a minute while speaking (fewer while listening), irregularly,
 *    more often at the ends of phrases, now and then in pairs, sometimes not all the way. A blink
 *    closes fast (about 90 ms, accelerating), stays shut an instant, and opens more slowly (about
 *    180 ms, easing out); the eyes dip a little while closed.
 *  - **The eyes** hold a point for a second or two and then jump (a saccade, about 40 ms) to the next,
 *    mostly near the listener, sometimes away at the start of a thought.
 *  - **The head** drifts a degree or two, never quite still, nods slightly into stressed syllables,
 *    and lifts with each breath; **the brows** rise on emphasis; **the nostrils** widen on a breath in.
 */
object Performance {

    fun expression(track: LipSync.Track?, ms: Long, speaking: Boolean, seed: Int, emotion: String = ""): Expression =
        expression(track, ms, if (speaking) 1f else 0f, seed, emotion)

    /**
     * The face at [ms], [speaking] from 0 (listening) to 1 (talking): a weight, not a switch, so the
     * gaps between lines fade the mouth and the head's liveliness in and out instead of snapping them.
     */
    fun expression(track: LipSync.Track?, ms: Long, speaking: Float, seed: Int, emotion: String = ""): Expression {
        val w = speaking.coerceIn(0f, 1f)
        val ch = if (w > 0f && track != null) track.at(ms).also { c -> for (i in 0 until 10) c[i] *= w } else FloatArray(LipSync.CHANNELS)
        // Emphasis from loudness averaged over 60 ms against the 100 ms before it: the raw 20 ms
        // loudness flickers, and a nod or brow following it shivers.
        val onset = if (w > 0f && track != null) {
            fun mean(from: Long, to: Long): Float { var sum = 0f; var n = 0; var t = from; while (t <= to) { sum += track.at(t)[10]; n++; t += 20 }; return sum / n }
            ((mean(ms - 60, ms) - mean(ms - 260, ms - 160)) * w).coerceAtLeast(0f)
        } else 0f
        val idleBreath = (sin(2 * PI * ms / 4200.0) * 0.5 + 0.5).toFloat()
        val breath = if (track != null) (max(ch[11], idleBreath * 0.25f) * w + idleBreath * 0.6f * (1 - w)) else idleBreath * 0.6f
        val b = blink(ms, seed, 12f + 5f * w)
        val (gx, gy) = gaze(ms, seed, w > 0.5f)
        val t = ms / 1000.0
        val s = seed * 0.37
        fun drift(amp: Double, vararg hz: Double) = (hz.withIndex().sumOf { (i, f) -> sin(2 * PI * f * t + s * (i + 1)) / (i + 1) } * amp).toFloat()
        val smile = when (emotion.lowercase()) { "joy", "amusement", "excitement", "triumph", "happy", "gratitude", "pride" -> 0.35f; else -> 0f }
        return Expression(
            jaw = ch[0], round = ch[1], stretch = ch[2], press = ch[3], upperRaise = ch[4], lowerDrop = ch[5], tuck = ch[6],
            tongueUp = ch[7], tongueOut = ch[8], tongueBack = ch[9],
            blinkA = b, blinkB = b * 0.97f,
            gazeX = gx, gazeY = gy + b * 0.25f,
            brow = (onset * 2.2f).coerceAtMost(0.6f) + drift(0.06, 0.11, 0.23),
            yaw = drift(1.4, 0.07, 0.17, 0.31) * (0.8f + 0.5f * w),
            pitch = drift(0.8, 0.09, 0.21) + onset * 3.5f - breath * 0.4f,
            roll = drift(0.7, 0.05, 0.13),
            breath = breath, smile = smile, nostril = ch[11] * 0.7f,
        )
    }

    private fun hash(a: Long, b: Int): Double {
        var x = a * 0x9E3779B97F4A7C15uL.toLong() + b * 0x632BE59BD9B4E019L
        x = (x xor (x ushr 31)) * 0x94D049BB133111EBuL.toLong()
        x = x xor (x ushr 29)
        return ((x ushr 11).toDouble() / (1L shl 53).toDouble())
    }

    /** Lid closure at [ms]: blinks placed in 1-second slots at [perMinute], each slot deciding for itself. */
    fun blink(ms: Long, seed: Int, perMinute: Float): Float {
        var best = 0f
        val slot = ms / 1000
        for (sl in slot - 1..slot) {
            if (hash(sl, seed) > perMinute / 60f) continue
            val start = sl * 1000 + (hash(sl, seed + 1) * 800).toLong()
            val depth = if (hash(sl, seed + 2) < 0.18) 0.65f + 0.2f * hash(sl, seed + 3).toFloat() else 1f
            best = max(best, shape(ms - start) * depth)
            // Now and then a second blink right after the first.
            if (hash(sl, seed + 4) < 0.08) best = max(best, shape(ms - start - 330) * depth)
        }
        return best
    }

    /** Closing in 90 ms (accelerating), shut for 40, opening in 180 (easing out). */
    private fun shape(t: Long): Float = when {
        t < 0 -> 0f
        t < 90 -> (t / 90f).let { it * it }
        t < 130 -> 1f
        t < 310 -> 1f - ((t - 130) / 180f).let { 1 - (1 - it) * (1 - it) }
        else -> 0f
    }

    /**
     * Fixations of 0.6-2.6 s joined by 40 ms saccades. Each fixation starts on its own slot of a fixed
     * grid (1.6 s, moved up to half a second either way), so the gaze at any moment depends only on
     * the two fixations around it -- continuous for the whole episode, with nothing that resets.
     */
    private fun gaze(ms: Long, seed: Int, speaking: Boolean): Pair<Float, Float> {
        fun start(k: Long) = k * 1600 + ((hash(k, seed + 9) - 0.5) * 1000).toLong()
        fun target(k: Long): Pair<Float, Float> {
            val away = hash(k, seed + 10) < (if (speaking) 0.18 else 0.1)
            return if (away) ((hash(k, seed + 11) * 2 - 1).toFloat() * 0.8f) to ((hash(k, seed + 12) * 2 - 1).toFloat() * 0.35f - 0.1f)
            else ((hash(k, seed + 11) * 2 - 1).toFloat() * 0.18f) to ((hash(k, seed + 12) * 2 - 1).toFloat() * 0.1f)
        }
        var k = Math.floorDiv(ms, 1600L) + 1
        while (start(k) > ms) k--
        val prev = target(k - 1)
        val next = target(k)
        val m = smooth((ms - start(k)) / 40f)
        return (prev.first + (next.first - prev.first) * m) to (prev.second + (next.second - prev.second) * m)
    }
}

/**
 * Smooth time and a faded talking weight for a portrait being drawn every frame.
 *
 * The player reports where it is a few times a second; drawn from that alone, the face holds still
 * and then jumps 300 ms at a time. This clock runs on its own between reports and is nudged toward
 * each one (or snaps, after a seek), so every frame gets its own moment. [talking] eases the speaking
 * weight in and out over about 120 ms, so the pause between two lines does not snap the mouth shut.
 */
class PortraitClock {
    private var base = 0.0
    private var baseNanos = 0L
    private var lastReported = Long.MIN_VALUE
    private var running = false
    private var shown = 0L
    private var weight = 0f
    private var weightNanos = 0L
    private var weighed = false

    fun time(reported: Long, playing: Boolean, now: Long = System.nanoTime()): Long {
        val predicted = if (running) base + (now - baseNanos) / 1e6 else base
        if (reported != lastReported || playing != running) {
            val error = reported - predicted
            base = if (lastReported == Long.MIN_VALUE || !playing || kotlin.math.abs(error) > 450) reported.toDouble()
            else predicted + error * 0.25
            baseNanos = now
            lastReported = reported
            running = playing
        } else if (running) {
            base = predicted; baseNanos = now
        }
        val t = base.toLong()
        // Never backwards while playing: a correction slows the clock rather than rewinding the face.
        shown = if (running && t < shown && shown - t < 450) shown else t
        return shown
    }

    fun talking(target: Boolean, now: Long = System.nanoTime()): Float {
        val dt = if (!weighed) 0.0 else (now - weightNanos) / 1e6
        weightNanos = now
        weighed = true
        val a = 1 - exp(-dt / 120.0).toFloat()
        weight += ((if (target) 1f else 0f) - weight) * a
        return weight
    }

}
