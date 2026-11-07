package com.prism.launcher.music

import com.prism.core.PrismPlatform
import com.prism.launcher.messaging.PrismText
import com.prism.launcher.speech.ActiveSpeech
import com.prism.launcher.speech.ClonedVoices
import com.prism.launcher.speech.KokoroVoices
import com.prism.launcher.speech.VoiceCatalog
import com.prism.launcher.speech.VoicePitch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a song is to sing: the user's description of the lyrics (or the lyrics themselves, when no text
 * model is active), the singer's sex, and a cloned voice to sing them in -- which, when given, decides
 * the sex.
 */
data class LyricsRequest(val description: String, val female: Boolean, val clonedVoiceId: String? = null)

/** A cloned voice as the lyrics dialog lists it. */
data class SingerChoice(val id: String, val name: String, val female: Boolean?)

/**
 * Lyrics and their singing.
 *
 * None of the music generators Prism runs sing words -- Stable Audio and MusicGen make instrumentals --
 * so the vocal is Prism's own: the lyrics written by the active text model (or taken as written), each
 * line spoken by the active speech engine in the chosen voice (a cloned voice works in every engine),
 * cut into one note per word and each note pitched onto a melody in the song's own key, the lines laid
 * on its bar grid, then mixed over the music with a little room around them.
 */
object Vocals {

    private const val TAG = "PrismMusic"

    fun canWriteLyrics(): Boolean = runCatching { PrismText.available() }.getOrDefault(false)

    /** Every cloned voice, for the dialog's list. */
    fun clonedSingers(): List<SingerChoice> = runCatching {
        ClonedVoices.all().map { SingerChoice(it.id, it.displayName, it.gender == KokoroVoices.Gender.FEMALE) }
    }.getOrDefault(emptyList())

    /**
     * The lyrics: written by the text model from [request]'s description when one is active (about
     * [lines] short lines, no section labels), or the description itself when not.
     */
    fun lyrics(request: LyricsRequest, style: String, lines: Int): List<String> {
        val written = if (canWriteLyrics()) runCatching {
            PrismText.complete(
                "You write song lyrics. Reply with the lyrics only: one sung line per line, $lines lines, each 4 to 9 words, " +
                    "no titles, no section labels, no quotation marks, no commentary.",
                "Music: $style\nThe song is about: ${request.description}\nSinger: ${if (request.female) "a woman" else "a man"}",
                400, 0.9f,
            )
        }.getOrNull() else null
        val source = written?.takeIf { it.isNotBlank() } ?: request.description
        return source.lines().map { it.trim().trim('"', '\'').replace(Regex("^\\[.*]$|^\\(.*\\)$"), "").replace(Regex("^\\d+[.)]\\s*"), "") }
            .filter { it.isNotBlank() && !it.endsWith(":") }
            .flatMap { line -> if (line.split(' ').size > 12) line.split(Regex("(?<=[,;.!?])\\s+")) else listOf(line) }
            .filter { it.isNotBlank() }
    }

    /** The voice to sing in: the clone when one was chosen, else one of the active engine's own of the right sex. */
    fun singerVoice(request: LyricsRequest): String {
        request.clonedVoiceId?.let { return it }
        val own = runCatching { VoiceCatalog.ofActive() }.getOrDefault(emptyList())
        own.firstOrNull { it.female == request.female && it.language.startsWith("English") }?.let { return it.id }
        own.firstOrNull { it.female == request.female }?.let { return it.id }
        return if (request.female) "af_heart" else "am_michael"
    }

    // ── Listening to the music ─────────────────────────────────────────────

    /** Beats a minute, from where the sound's spectrum rises (onsets), autocorrelated. */
    fun tempo(mono: FloatArray, rate: Int): Float {
        val hop = 512; val win = 1024
        val frames = (min(mono.size, rate * 40) - win) / hop
        if (frames < 64) return 100f
        val flux = FloatArray(frames)
        var prev = FloatArray(0)
        for (f in 0 until frames) {
            val band = bands(mono, f * hop, win, rate)
            if (prev.isNotEmpty()) flux[f] = band.indices.sumOf { k -> max(0.0, (ln(band[k] + 1e-6) - ln(prev[k] + 1e-6)).toDouble()) }.toFloat()
            prev = band
        }
        val mean = flux.average().toFloat()
        for (i in flux.indices) flux[i] -= mean
        val fps = rate.toFloat() / hop
        var best = 0; var bestValue = -Float.MAX_VALUE
        for (lag in (fps * 60 / 180).toInt()..(fps * 60 / 70).toInt()) {
            var acc = 0f
            for (i in 0 until frames - lag) acc += flux[i] * flux[i + lag]
            if (acc > bestValue) { bestValue = acc; best = lag }
        }
        return if (best > 0) 60f * fps / best else 100f
    }

    /** Sixteen coarse energy bands of one window. */
    private fun bands(x: FloatArray, at: Int, win: Int, rate: Int): FloatArray {
        val out = FloatArray(16)
        // Goertzel at log-spaced centres keeps this light enough for a phone.
        for (k in 0 until 16) {
            val freq = 60.0 * 2.0.pow(k * 0.55)
            val w = 2 * PI * freq / rate
            val c = 2 * cos(w)
            var s1 = 0.0; var s2 = 0.0
            for (i in 0 until win) { val s0 = x[at + i] + c * s1 - s2; s2 = s1; s1 = s0 }
            out[k] = (s1 * s1 + s2 * s2 - c * s1 * s2).toFloat()
        }
        return out
    }

    /** How the melody moves from note to note: mostly steps, now and then a skip. */
    private val STEPS = intArrayOf(-2, -1, 1, 1, 2)

    private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    /** The key (tonic 0 = C, and whether minor), by Krumhansl's profiles against the music's chroma. */
    fun key(mono: FloatArray, rate: Int): Pair<Int, Boolean> {
        val chroma = DoubleArray(12)
        val win = 4096
        var at = 0
        while (at + win < mono.size && at < rate * 60) {
            for (midi in 40 until 88) {
                val f = 440.0 * 2.0.pow((midi - 69) / 12.0)
                val w = 2 * PI * f / rate; val c = 2 * cos(w)
                var s1 = 0.0; var s2 = 0.0
                for (i in 0 until win step 2) { val s0 = mono[at + i] + c * s1 - s2; s2 = s1; s1 = s0 }
                chroma[midi % 12] += sqrt(max(0.0, s1 * s1 + s2 * s2 - c * s1 * s2))
            }
            at += rate / 2
        }
        var best = 0 to false; var bestR = -2.0
        for (tonic in 0 until 12) for (minor in listOf(false, true)) {
            val profile = if (minor) MINOR else MAJOR
            val r = correlation(DoubleArray(12) { chroma[(it + tonic) % 12] }, profile)
            if (r > bestR) { bestR = r; best = tonic to minor }
        }
        return best
    }

    private fun correlation(a: DoubleArray, b: DoubleArray): Double {
        val ma = a.average(); val mb = b.average()
        var n = 0.0; var da = 0.0; var db = 0.0
        for (i in a.indices) { n += (a[i] - ma) * (b[i] - mb); da += (a[i] - ma) * (a[i] - ma); db += (b[i] - mb) * (b[i] - mb) }
        return n / sqrt(da * db + 1e-12)
    }

    // ── Singing ────────────────────────────────────────────────────────────

    /**
     * The vocal for [lines] over music of [length] samples at [rate], tempo [bpm], key [key]: mono, the
     * same length as the music. Lines start after a two-bar intro, one every two bars.
     */
    fun sing(lines: List<String>, voiceId: String, female: Boolean, bpm: Float, key: Pair<Int, Boolean>, rate: Int, length: Int,
             shouldContinue: () -> Boolean, progress: (Int, Int) -> Unit,
             speak: (text: String, voice: String, speed: Float) -> com.prism.launcher.speech.SpeechMeshWire.Clip? = { t, v, sp -> ActiveSpeech.render(t, v, sp) }): FloatArray {
        val out = FloatArray(length)
        val bar = 4 * 60f / bpm
        val slot = bar * 2
        val scale = if (key.second) intArrayOf(0, 2, 3, 5, 7, 8, 10) else intArrayOf(0, 2, 4, 5, 7, 9, 11)
        // The singer's range: middle of a woman's voice around A4, a man's around A3.
        val home = (if (female) 57 else 45) + ((key.first - 9 + 12) % 12).let { if (it > 6) it - 12 else it }
        val random = java.util.Random(lines.joinToString().hashCode().toLong())
        var degree = 0
        lines.forEachIndexed { index, line ->
            if (!shouldContinue()) throw MusicCancelled()
            progress(index, lines.size)
            val start = ((2 * bar + index * slot) * rate).toInt()
            if (start >= length - rate) return@forEachIndexed
            val words = line.split(Regex("\\s+")).filter { it.isNotBlank() }
            // Spoken a little slowed (sung words are held), then fitted to the slot if still too long.
            val spoken = speak(line, voiceId, 0.85f) ?: return@forEachIndexed
            var voice = if (spoken.sampleRate == rate) spoken.samples else VoicePitch.resample(spoken.samples, spoken.sampleRate, rate)
            voice = trim(voice)
            val room = ((slot - 0.25f) * rate).toInt()
            if (voice.size > room) {
                val faster = speak(line, voiceId, (0.85f * voice.size / room).coerceAtMost(1.6f))
                if (faster != null) voice = trim(if (faster.sampleRate == rate) faster.samples else VoicePitch.resample(faster.samples, faster.sampleRate, rate))
            }
            // One note a word: cut at the quietest moments near even spacing, each piece pitched to its note.
            val notes = words.size.coerceIn(2, 10)
            val cuts = cutPoints(voice, notes, rate)
            val sung = FloatArray(voice.size)
            for (n in 0 until notes) {
                // A melody that walks the scale, leaning home at the end of the line.
                degree = if (n == notes - 1) (if (random.nextBoolean()) 0 else 4) else (degree + STEPS[random.nextInt(STEPS.size)]).coerceIn(-2, 7)
                val midi = home + scale[((degree % 7) + 7) % 7] + 12 * Math.floorDiv(degree, 7)
                val hz = 440f * 2f.pow((midi - 69) / 12f)
                val a = cuts[n]; val b = cuts[n + 1]
                if (b - a < rate / 40) continue
                val pitched = hold(voice.copyOfRange(a, b), rate, hz)
                // 10 ms crossfades at the joins.
                val fade = min(rate / 100, pitched.size / 4)
                for (i in pitched.indices) {
                    val w = min(1f, min((i + 1f) / fade, (pitched.size - i).toFloat() / fade))
                    if (a + i < sung.size) sung[a + i] += pitched[i] * w
                }
            }
            for (i in sung.indices) if (start + i < length) out[start + i] += sung[i]
        }
        progress(lines.size, lines.size)
        return out
    }

    /**
     * [piece] sung on one note: re-pitched in short overlapping frames, each moved from its own pitch to
     * [hz], so speech's rise and fall flattens into a held note. Unvoiced frames (consonants) pass as
     * they are.
     */
    private fun hold(piece: FloatArray, rate: Int, hz: Float): FloatArray = psola(piece, rate, hz)

    /** The pitch period at [at] (samples), or 0 when the sound there is not voiced. */
    private fun period(x: FloatArray, at: Int, rate: Int): Int {
        val win = rate / 25
        val a = (at - win / 2).coerceAtLeast(0); val b = min(x.size, a + win)
        if (b - a < win / 2) return 0
        val lo = rate / 600; val hi = min(rate / 70, (b - a) / 2)
        var e0 = 0.0
        for (i in a until b) e0 += x[i] * x[i]
        if (e0 < 1e-6 * (b - a)) return 0
        var best = 0; var bestR = 0.0
        for (lag in lo..hi) {
            var r = 0.0
            for (i in a until b - lag) r += x[i] * x[i + lag]
            if (r > bestR) { bestR = r; best = lag }
        }
        return if (bestR > 0.45 * e0) best else 0
    }

    /**
     * Time-domain pitch-synchronous overlap-add: the voice's own pitch periods, each windowed two
     * periods wide, laid down again exactly 1/[hz] apart -- a held note at that pitch, the duration and
     * the vowel's colour kept. Unvoiced stretches (s, t, breath) are copied through unchanged.
     */
    private fun psola(x: FloatArray, rate: Int, hz: Float): FloatArray {
        // Analysis marks: one per pitch period through voiced sound, every 5 ms through the rest.
        val marks = ArrayList<Int>(); val periods = ArrayList<Int>()
        var pos = 0
        while (pos < x.size) {
            val t = period(x, pos, rate)
            marks += pos; periods += t
            pos += if (t > 0) t else rate / 200
        }
        val out = FloatArray(x.size)
        val norm = FloatArray(x.size)
        val target = (rate / hz).roundToInt().coerceAtLeast(2)
        var t = 0
        var k = 0
        while (t < x.size) {
            while (k + 1 < marks.size && marks[k + 1] <= t) k++
            val m = marks[k]; val p = periods[k]
            val half = if (p > 0) p else rate / 200
            for (i in -half until half) {
                val src = m + i; val dst = t + i
                if (src !in x.indices || dst !in out.indices) continue
                val w = (0.5 + 0.5 * cos(PI * i / half)).toFloat()
                out[dst] += x[src] * w
                norm[dst] += w
            }
            t += if (p > 0) target else half
        }
        for (i in out.indices) if (norm[i] > 1e-3f) out[i] /= norm[i]
        return out
    }

    private fun trim(x: FloatArray): FloatArray {
        val peak = x.maxOfOrNull { abs(it) } ?: return x
        val gate = peak * 0.02f
        val a = x.indexOfFirst { abs(it) > gate }.coerceAtLeast(0)
        val b = x.indexOfLast { abs(it) > gate }.coerceAtLeast(a)
        return x.copyOfRange(a, b + 1)
    }

    /** notes + 1 boundaries, the inner ones at the quietest 20 ms near an even split. */
    private fun cutPoints(x: FloatArray, notes: Int, rate: Int): IntArray {
        val out = IntArray(notes + 1); out[notes] = x.size
        val w = rate / 50
        for (n in 1 until notes) {
            val target = x.size * n / notes
            var best = target; var bestE = Double.MAX_VALUE
            var at = (target - x.size / notes / 3).coerceAtLeast(out[n - 1] + w)
            while (at < min(x.size - w, target + x.size / notes / 3)) {
                var e = 0.0
                for (i in at until at + w) e += x[i] * x[i]
                if (e < bestE) { bestE = e; best = at + w / 2 }
                at += w / 2
            }
            out[n] = best
        }
        return out
    }

    /**
     * Mixes [vocal] (mono) into [music] (interleaved, [channels]): the vocal levelled to sit just above
     * the music, a little early-reflection room added, the music dipped 2 dB under the lines.
     */
    fun mix(music: FloatArray, channels: Int, vocal: FloatArray, rate: Int): FloatArray {
        val frames = music.size / channels
        fun rms(x: FloatArray, step: Int, off: Int): Double { var s = 0.0; var n = 0; var i = off; while (i < x.size) { s += x[i] * x[i]; n++; i += step }; return sqrt(s / max(1, n)) }
        val musicRms = rms(music, channels, 0)
        val voiced = vocal.filter { abs(it) > 1e-4f }.toFloatArray()
        val vocalRms = if (voiced.isEmpty()) 0.0 else rms(voiced, 1, 0)
        val gain = if (vocalRms > 0) (musicRms * 1.15 / vocalRms).toFloat().coerceIn(0.1f, 8f) else 0f
        val d1 = rate * 47 / 1000; val d2 = rate * 89 / 1000; val d3 = rate * 131 / 1000
        val out = music.copyOf()
        var envelope = 0f
        for (f in 0 until frames) {
            val v = if (f < vocal.size) vocal[f] else 0f
            val wet = v + 0.22f * (if (f >= d1 && f - d1 < vocal.size) vocal[f - d1] else 0f) +
                0.14f * (if (f >= d2 && f - d2 < vocal.size) vocal[f - d2] else 0f) + 0.09f * (if (f >= d3 && f - d3 < vocal.size) vocal[f - d3] else 0f)
            envelope = max(abs(v), envelope * 0.9995f)
            val duck = if (envelope > 1e-3f) 0.8f else 1f
            for (c in 0 until channels) out[f * channels + c] = out[f * channels + c] * duck + wet * gain
        }
        val peak = out.maxOfOrNull { abs(it) } ?: 1f
        if (peak > 0.98f) for (i in out.indices) out[i] *= 0.98f / peak
        return out
    }

    /** Sung lines get no clicks at the ends of the song: a gentle exponential fade-out on the last half second. */
    internal fun fadeOut(x: FloatArray, channels: Int, rate: Int) {
        val n = min(x.size / channels, rate / 2)
        for (i in 0 until n) { val f = x.size / channels - n + i; val g = exp(-4f * i / n); for (c in 0 until channels) x[f * channels + c] *= g }
    }

    internal fun log(message: String) = PrismPlatform.log.info(TAG, message)
}
