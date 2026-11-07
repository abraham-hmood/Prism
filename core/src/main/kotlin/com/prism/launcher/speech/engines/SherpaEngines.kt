package com.prism.launcher.speech.engines

import ai.onnxruntime.OrtSession
import com.prism.launcher.speech.EspeakIpa
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** A Sherpa-ONNX `tokens.txt`: one symbol and its id a line (the symbol may itself be a space). */
internal fun readTokens(file: File): Map<String, Int> = file.readLines(Charsets.UTF_8).mapNotNull { line ->
    val cut = line.lastIndexOf(' ')
    if (cut <= 0) null else line.substring(0, cut) to (line.substring(cut + 1).trim().toIntOrNull() ?: return@mapNotNull null)
}.toMap()

private fun firstModel(dir: File): File =
    listOf("model.int8.onnx", "model.onnx").map { File(dir, it) }.firstOrNull { it.isFile }
        ?: dir.listFiles()?.firstOrNull { it.extension == "onnx" && !it.name.startsWith("vocos") } ?: error("No model in $dir")

/**
 * Sherpa-ONNX's Kokoro packs: Kokoro 1.0 with all its voices in one file, run as Sherpa runs it --
 * misaki phonemes mapped through the pack's tokens, padded with 0, the voice's style row chosen by
 * the phoneme count, and the speed.
 */
class SherpaKokoroEngine private constructor(dir: File, threads: Int, lean: Boolean) : PcmSpeech {

    override val engineId: String = "sherpa"

    private val session = OrtKit.session(firstModel(dir), threads, lean)
    private val tokens = readTokens(File(dir, "tokens.txt"))
    private val meta = session.metadata.customMetadata
    private val speakers: List<String> = meta["speaker_names"]?.split(',')?.map { it.trim() }.orEmpty()
    private val rate = meta["sample_rate"]?.toIntOrNull() ?: 24_000
    private val styles: ByteBuffer = ByteBuffer.wrap(File(dir, "voices.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    private val rows = meta["style_dim"]?.split(',')?.firstOrNull()?.trim()?.toIntOrNull() ?: 510

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val speaker = speakers.indexOf(voiceId).takeIf { it >= 0 } ?: speakers.indexOf("af_heart").coerceAtLeast(0)
        val pieces = SpeechChunks.split(spoken, 280).mapNotNull { chunk ->
            val ipa = EspeakIpa.misaki(chunk) ?: return null
            val ids = ipa.codePoints().toArray().asList().mapNotNull { tokens[String(Character.toChars(it))] }.take(rows - 2)
            if (ids.isEmpty()) return@mapNotNull null
            val style = FloatArray(256) { styles.getFloat(((speaker * rows + minOf(ids.size, rows - 1)) * 256 + it) * 4) }
            val padded = (listOf(0) + ids + listOf(0)).map { it.toLong() }.toLongArray()
            val t = OrtKit.longs(padded, 1, padded.size.toLong())
            val s = OrtKit.floats(style, 1, 256)
            val v = OrtKit.floats(floatArrayOf(speed.coerceIn(0.5f, 2f)), 1)
            try { session.run(mapOf("tokens" to t, "style" to s, "speed" to v)).use { OrtKit.read(it.get(0)) } }
            finally { t.close(); s.close(); v.close() }
        }
        return SpeechChunks.join(pieces, rate, 0.08f)
    }

    override fun release() { runCatching { session.close() } }

    companion object {
        fun open(dir: File, threads: Int, lean: Boolean): SherpaKokoroEngine? =
            if (File(dir, "voices.bin").isFile && File(dir, "tokens.txt").isFile) SherpaKokoroEngine(dir, threads, lean) else null

        /** The voices in a downloaded pack, from its model's metadata. */
        fun speakers(dir: File): List<String> = runCatching {
            OrtKit.session(firstModel(dir), 1).use { it.metadata.customMetadata["speaker_names"]?.split(',')?.map { s -> s.trim() }.orEmpty() }
        }.getOrDefault(emptyList())
    }
}

/**
 * MeloTTS's English VITS (Sherpa-ONNX's export): ARPAbet phones and tones from the pack's lexicon --
 * Prism's own phonemiser filling in words it lacks -- between boundary markers, interleaved with
 * blanks, five accents as speakers, 44.1 kHz out.
 */
class MeloEngine private constructor(dir: File, threads: Int, lean: Boolean) : PcmSpeech {

    override val engineId: String = "melo"

    private val session = OrtKit.session(firstModel(dir), threads, lean)
    private val tokens = readTokens(File(dir, "tokens.txt"))
    private val meta = session.metadata.customMetadata
    private val rate = meta["sample_rate"]?.toIntOrNull() ?: 44_100
    private val toneStart = meta["tone_start"]?.toIntOrNull() ?: 7
    private val blank = meta["add_blank"] != "0"
    private val lexicon = HashMap<String, Pair<List<String>, List<Int>>>()

    init {
        File(dir, "lexicon.txt").forEachLine(Charsets.UTF_8) { line ->
            val parts = line.trim().split(' ').filter { it.isNotEmpty() }
            if (parts.size < 3 || (parts.size - 1) % 2 != 0) return@forEachLine
            val n = (parts.size - 1) / 2
            val tones = parts.subList(1 + n, parts.size).map { it.toIntOrNull() ?: return@forEachLine }
            lexicon.putIfAbsent(parts[0], parts.subList(1, 1 + n) to tones)
        }
    }

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val sid = voiceId?.toLongOrNull()?.coerceIn(0, 4) ?: 0L
        // Sherpa renders each phrase -- up to a comma or a sentence's end -- on its own.
        val phrases = spoken.split(Regex("(?<=[,.!?;:])\\s+")).filter { it.isNotBlank() }
        val pieces = phrases.mapNotNull { render(it, sid, speed) }
        return SpeechChunks.join(pieces, rate, 0.02f)
    }

    /**
     * Phones and tones for one phrase, as Sherpa-ONNX's Melo front end builds them: each word's
     * lexicon entry in turn, punctuation as its own token with tone 0, no boundary markers.
     */
    private fun phones(phrase: String): Pair<List<Int>, List<Int>> {
        val ids = ArrayList<Int>()
        val tones = ArrayList<Int>()
        Regex("[a-z']+|[,.!?;:\\-]").findAll(phrase.lowercase()).forEach { m ->
            val word = m.value
            if (word.length == 1 && word[0] in ",.!?;:-") {
                val p = when (word) { ";", ":" -> ","; else -> word }
                tokens[p]?.let { ids += it; tones += 0 }
                return@forEach
            }
            val entry = lexicon[word] ?: lexicon[word.replace("'", "")] ?: fromIpa(word)
            entry.first.zip(entry.second).forEach { (phone, tone) -> tokens[phone]?.let { ids += it; tones += tone } }
        }
        return ids to tones
    }

    /** A word missing from the lexicon, through Prism's phonemiser and into ARPAbet with tones. */
    private fun fromIpa(word: String): Pair<List<String>, List<Int>> {
        val ipa = EspeakIpa.misaki(word) ?: return emptyList<String>() to emptyList()
        val phones = ArrayList<String>()
        val tones = ArrayList<Int>()
        var stress = 0
        var i = 0
        while (i < ipa.length) {
            val c = ipa[i]
            when {
                c == 'ˈ' -> stress = 1
                c == 'ˌ' -> stress = 2
                else -> {
                    val two = if (i + 1 < ipa.length) ipa.substring(i, i + 2) else ""
                    val (phone, used) = MISAKI_TO_ARPABET[two]?.let { it to 2 } ?: MISAKI_TO_ARPABET[c.toString()]?.let { it to 1 } ?: (null to 1)
                    if (phone != null) {
                        val vowel = phone in VOWELS
                        phones += phone
                        tones += if (vowel) toneStart + 1 + stress else toneStart
                        if (vowel) stress = 0
                    }
                    i += used - 1
                }
            }
            i++
        }
        return phones to tones
    }

    private fun render(sentence: String, sid: Long, speed: Float): FloatArray? {
        var (ids, tones) = phones(sentence)
        if (ids.isEmpty()) return null
        if (blank) {
            ids = interleave(ids); tones = interleave(tones)
        }
        val n = ids.size.toLong()
        val inputs = mapOf(
            "x" to OrtKit.longs(ids.map { it.toLong() }.toLongArray(), 1, n),
            "x_lengths" to OrtKit.longs(longArrayOf(n), 1),
            "tones" to OrtKit.longs(tones.map { it.toLong() }.toLongArray(), 1, n),
            "sid" to OrtKit.longs(longArrayOf(sid), 1),
            "noise_scale" to OrtKit.floats(floatArrayOf(0.6f), 1),
            "length_scale" to OrtKit.floats(floatArrayOf(1f / speed.coerceIn(0.5f, 2f)), 1),
            "noise_scale_w" to OrtKit.floats(floatArrayOf(0.8f), 1),
        )
        try { session.run(inputs).use { return OrtKit.read(it.get(0)) } } finally { inputs.values.forEach { it.close() } }
    }

    private fun interleave(values: List<Int>): List<Int> {
        val out = ArrayList<Int>(values.size * 2 + 1)
        out += 0
        values.forEach { out += it; out += 0 }
        return out
    }

    override fun release() { runCatching { session.close() } }

    companion object {
        fun open(dir: File, threads: Int, lean: Boolean): MeloEngine? =
            if (File(dir, "lexicon.txt").isFile && File(dir, "tokens.txt").isFile) MeloEngine(dir, threads, lean) else null

        private val VOWELS = setOf("aa", "ae", "ah", "ao", "aw", "ay", "eh", "er", "ey", "ih", "iy", "ow", "oy", "uh", "uw")
        private val MISAKI_TO_ARPABET = mapOf(
            "A" to "ey", "I" to "ay", "O" to "ow", "W" to "aw", "Y" to "oy", "Q" to "ow", "i" to "iy", "u" to "uw",
            "ɑ" to "aa", "ɒ" to "aa", "æ" to "ae", "ɛ" to "eh", "ɪ" to "ih", "ᵻ" to "ih", "ʊ" to "uh", "ʌ" to "ah", "ə" to "ah",
            "ᵊ" to "ah", "ɐ" to "ah", "ɚ" to "er", "ɜɹ" to "er", "ɜ" to "er", "əɹ" to "er", "ɔ" to "ao", "ɔɹ" to "ao",
            "b" to "b", "d" to "d", "f" to "f", "h" to "hh", "k" to "k", "l" to "l", "m" to "m", "n" to "n", "p" to "p",
            "s" to "s", "t" to "t", "v" to "v", "w" to "w", "z" to "z", "ɡ" to "g", "g" to "g", "ŋ" to "ng", "ɹ" to "r",
            "ʃ" to "sh", "ʒ" to "zh", "ʤ" to "jh", "ʧ" to "ch", "θ" to "th", "ð" to "dh", "j" to "y", "ɾ" to "t", "ʔ" to "t",
        )
    }
}

/**
 * Matcha-TTS (icefall's LJSpeech model, Sherpa-ONNX's export): espeak-style IPA between `^` and `$`,
 * the flow-matching acoustic model to a mel spectrogram, and the Vocos vocoder to magnitude and phase,
 * which an inverse STFT turns into 22.05 kHz audio.
 */
class MatchaEngine private constructor(dir: File, threads: Int, lean: Boolean) : PcmSpeech {

    override val engineId: String = "matcha"

    private val acoustic = OrtKit.session(
        dir.listFiles()?.firstOrNull { it.extension == "onnx" && it.name.startsWith("model") } ?: error("No Matcha model"), threads, lean,
    )
    private val vocoder: OrtSession = OrtKit.session(
        dir.listFiles()?.firstOrNull { it.extension == "onnx" && it.name.startsWith("vocos") } ?: error("No Vocos vocoder"), threads, lean,
    )
    private val tokens = readTokens(File(dir, "tokens.txt"))
    private val vmeta = vocoder.metadata.customMetadata
    private val rate = vmeta["sample_rate"]?.toIntOrNull() ?: 22_050
    private val nFft = vmeta["n_fft"]?.toIntOrNull() ?: 1024
    private val hop = vmeta["hop_length"]?.toIntOrNull() ?: 256

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val pieces = SpeechChunks.split(spoken, 250).mapNotNull { render(it, speed) }
        return SpeechChunks.join(pieces, rate, 0.08f)
    }

    private fun render(sentence: String, speed: Float): FloatArray? {
        val ipa = EspeakIpa.english(sentence) ?: return null
        val ids = ArrayList<Long>()
        tokens["^"]?.let { ids += it.toLong() }
        ipa.codePoints().toArray().forEach { cp -> tokens[String(Character.toChars(cp))]?.let { ids += it.toLong() } }
        tokens["$"]?.let { ids += it.toLong() }
        if (ids.size <= 2) return null
        // Sherpa-ONNX's Matcha models default to blanks between every symbol (add_blank = 1).
        if (acoustic.metadata.customMetadata["add_blank"] != "0") {
            val pad = acoustic.metadata.customMetadata["pad_id"]?.toLongOrNull() ?: 0L
            val spaced = ArrayList<Long>(ids.size * 2 + 1)
            spaced += pad
            ids.forEach { spaced += it; spaced += pad }
            ids.clear(); ids.addAll(spaced)
        }
        val x = OrtKit.longs(ids.toLongArray(), 1, ids.size.toLong())
        val len = OrtKit.longs(longArrayOf(ids.size.toLong()), 1)
        val noise = OrtKit.floats(floatArrayOf(0.667f), 1)
        val length = OrtKit.floats(floatArrayOf(1f / speed.coerceIn(0.5f, 2f)), 1)
        val mel: FloatArray
        val frames: Long
        try {
            acoustic.run(mapOf("x" to x, "x_length" to len, "noise_scale" to noise, "length_scale" to length)).use { r ->
                val t = r.get(0) as ai.onnxruntime.OnnxTensor
                frames = t.info.shape[2]
                mel = OrtKit.read(t)
            }
        } finally { x.close(); len.close(); noise.close(); length.close() }
        OrtKit.floats(mel, 1, 80, frames).use { m ->
            vocoder.run(mapOf("mels" to m)).use { r ->
                val mag = OrtKit.read(r.get(0)); val cosine = OrtKit.read(r.get(1)); val sine = OrtKit.read(r.get(2))
                val bins = nFft / 2 + 1
                val n = mag.size / bins
                return AudioMath.istft(n, bins, nFft, hop) { b, t -> val i = b * n + t; mag[i] * cosine[i] to mag[i] * sine[i] }
            }
        }
    }

    override fun release() { runCatching { acoustic.close() }; runCatching { vocoder.close() } }

    companion object {
        fun open(dir: File, threads: Int, lean: Boolean): MatchaEngine? =
            if (File(dir, "tokens.txt").isFile && dir.listFiles()?.any { it.name.startsWith("vocos") } == true) MatchaEngine(dir, threads, lean) else null
    }
}

/** An inverse short-time Fourier transform (Hann window, centred), for vocoders that stop at the spectrum. */
object AudioMath {

    fun istft(frames: Int, bins: Int, nFft: Int, hop: Int, bin: (Int, Int) -> Pair<Float, Float>): FloatArray {
        val window = DoubleArray(nFft) { 0.5 - 0.5 * cos(2 * PI * it / nFft) }
        val length = nFft + hop * (frames - 1)
        val out = DoubleArray(length)
        val norm = DoubleArray(length)
        val re = DoubleArray(nFft)
        val im = DoubleArray(nFft)
        for (t in 0 until frames) {
            for (k in 0 until nFft) { re[k] = 0.0; im[k] = 0.0 }
            for (k in 0 until bins) {
                val (r, i) = bin(k, t)
                re[k] = r.toDouble(); im[k] = i.toDouble()
                if (k in 1 until nFft - k) { re[nFft - k] = r.toDouble(); im[nFft - k] = -i.toDouble() }
            }
            inverseFft(re, im)
            val start = t * hop
            for (n in 0 until nFft) {
                out[start + n] += re[n] / nFft * window[n]
                norm[start + n] += window[n] * window[n]
            }
        }
        val pad = nFft / 2
        val size = maxOf(0, length - 2 * pad)
        return FloatArray(size) { i -> val j = i + pad; if (norm[j] > 1e-8) (out[j] / norm[j]).toFloat() else 0f }
    }

    /**
     * A log-mel spectrogram the way HiFi-GAN-style models compute it (Qwen3-TTS's speaker encoder):
     * reflect-padded by (nFft - hop) / 2, uncentred frames under a periodic Hann window, magnitudes
     * sqrt(re² + im² + 1e-9), the [basis] filterbank ([mels] x nFft/2+1), then ln(max(x, 1e-5)).
     * Returned frame-major: [frames][mels].
     */
    fun logMel(samples: FloatArray, nFft: Int, hop: Int, basis: Array<FloatArray>): Array<FloatArray> {
        val pad = (nFft - hop) / 2
        val padded = FloatArray(samples.size + 2 * pad) { i ->
            val j = i - pad
            samples[when { j < 0 -> -j; j >= samples.size -> 2 * samples.size - 2 - j; else -> j }.coerceIn(0, samples.size - 1)]
        }
        val frames = maxOf(0, (padded.size - nFft) / hop + 1)
        val window = DoubleArray(nFft) { 0.5 - 0.5 * cos(2 * PI * it / nFft) }
        val bins = nFft / 2 + 1
        val re = DoubleArray(nFft)
        val im = DoubleArray(nFft)
        val magnitude = DoubleArray(bins)
        return Array(frames) { f ->
            for (n in 0 until nFft) { re[n] = padded[f * hop + n] * window[n]; im[n] = 0.0 }
            fft(re, im, inverse = false)
            for (k in 0 until bins) magnitude[k] = kotlin.math.sqrt(re[k] * re[k] + im[k] * im[k] + 1e-9)
            FloatArray(basis.size) { m ->
                var sum = 0.0
                val row = basis[m]
                for (k in 0 until bins) sum += row[k] * magnitude[k]
                kotlin.math.ln(maxOf(sum, 1e-5)).toFloat()
            }
        }
    }

    private fun inverseFft(re: DoubleArray, im: DoubleArray) = fft(re, im, inverse = true)

    /** In-place FFT (unscaled), radix 2: e^{-i} forward, e^{+i} inverse. */
    fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val angle = (if (inverse) 2 else -2) * PI / len
            val wr = cos(angle); val wi = sin(angle)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k + len / 2] = re[i + k] - ar; im[i + k + len / 2] = im[i + k] - ai
                    re[i + k] += ar; im[i + k] += ai
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
