package com.prism.launcher.speech.engines

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.prism.core.json.JSONObject
import com.prism.launcher.speech.EspeakIpa
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.zip.ZipFile

/**
 * Kitten TTS: a 15-80 million parameter StyleTTS 2 descendant with eight voices, run through ONNX.
 *
 * The pipeline is KittenML's own (`kittentts_legacy/onnx_model.py`): espeak-style IPA, split into
 * words and punctuation and joined by spaces, mapped through its 178-symbol table, wrapped as
 * 0 ... 10, 0; the voice's style row chosen by the text's length; speed scaled by the voice's prior;
 * the last 5,000 samples trimmed. Prism's own phonemiser supplies the IPA (converted to espeak's
 * conventions by [EspeakIpa]), so numbers, years and names are read the way Kokoro reads them.
 */
class KittenEngine private constructor(
    private val session: OrtSession,
    private val environment: OrtEnvironment,
    private val voices: Map<String, Array<FloatArray>>,
    private val aliases: Map<String, String>,
    private val priors: Map<String, Float>,
) : PcmSpeech {

    override val engineId: String = "kitten"

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val voice = aliases[voiceId] ?: voiceId?.takeIf { it in voices } ?: aliases["Jasper"] ?: voices.keys.first()
        val rows = voices[voice] ?: return null
        val parts = text.split(Regex("(?<=[.!?;])\\s+")).filter { it.isNotBlank() }.flatMap { chunk(it) }
        val audio = parts.mapNotNull { part ->
            val ipa = EspeakIpa.english(part) ?: return null
            val tokens = ArrayList<Long>()
            tokens += 0
            // Python's \w, which matches IPA letters and stress marks; Java's alone is ASCII-only and
            // would space out every IPA character. Written as classes so the JVM and Android agree.
            val spaced = WORDS.findAll(ipa).joinToString(" ") { it.value }
            spaced.forEach { c -> SYMBOLS[c]?.let { tokens += it.toLong() } }
            tokens += 10; tokens += 0
            if (tokens.size <= 3) return@mapNotNull null
            val style = rows[minOf(part.length, rows.size - 1)]
            render(tokens.toLongArray(), style, speed * (priors[voice] ?: 1f))
        }
        if (audio.isEmpty()) return null
        val out = FloatArray(audio.sumOf { it.size })
        var at = 0
        audio.forEach { it.copyInto(out, at); at += it.size }
        return SpeechMeshWire.Clip(out, SAMPLE_RATE)
    }

    /** Under 400 characters a piece, the way KittenTTS's own chunker keeps them. */
    private fun chunk(sentence: String): List<String> {
        if (sentence.length <= 400) return listOf(sentence)
        val out = ArrayList<String>()
        var piece = StringBuilder()
        sentence.split(Regex("(?<=,)\\s+|\\s+")).forEach { word ->
            if (piece.length + word.length > 380) { out += piece.toString(); piece = StringBuilder() }
            piece.append(word).append(' ')
        }
        if (piece.isNotBlank()) out += piece.toString()
        return out
    }

    private fun render(ids: LongArray, style: FloatArray, speed: Float): FloatArray {
        val idTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong()))
        val styleTensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(style), longArrayOf(1, style.size.toLong()))
        val speedTensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(speed)), longArrayOf(1))
        try {
            val inputs = HashMap<String, OnnxTensor>()
            session.inputNames.forEach { name ->
                when {
                    name.contains("input", true) || name.contains("token", true) -> inputs[name] = idTensor
                    name.contains("style", true) -> inputs[name] = styleTensor
                    name.contains("speed", true) -> inputs[name] = speedTensor
                }
            }
            session.run(inputs).use { result ->
                val flat = flatten(result[0].value)
                return if (flat.size > 5_000 + 2_400) flat.copyOfRange(0, flat.size - 5_000) else flat
            }
        } finally {
            idTensor.close(); styleTensor.close(); speedTensor.close()
        }
    }

    private fun flatten(value: Any?): FloatArray = when (value) {
        is FloatArray -> value
        is Array<*> -> value.map { flatten(it) }.let { parts -> FloatArray(parts.sumOf { it.size }).also { out -> var at = 0; parts.forEach { it.copyInto(out, at); at += it.size } } }
        else -> FloatArray(0)
    }

    override fun release() { runCatching { session.close() } }

    companion object {
        const val SAMPLE_RATE = 24_000

        private val WORDS = Regex("[\\p{L}\\p{N}_]+|[^\\p{L}\\p{N}_\\s]")

        /** KittenTTS's TextCleaner table, character for character. */
        private val SYMBOLS: Map<Char, Int> = run {
            val pad = "$"
            val punctuation = ";:,.!?¡¿—…\"«»\"\" "
            val letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
            val ipa = "ɑɐɒæɓʙβɔɕçɗɖðʤəɘɚɛɜɝɞɟʄɡɠɢʛɦɧħɥʜɨɪʝɭɬɫɮʟɱɯɰŋɳɲɴøɵɸθœɶʘɹɺɾɻʀʁɽʂʃʈʧʉʊʋⱱʌɣɤʍχʎʏʑʐʒʔʡʕʢǀǁǂǃˈˌːˑʼʴʰʱʲʷˠˤ˞↓↑→↗↘'̩'ᵻ"
            val symbols = (pad + punctuation + letters + ipa).toList()
            val map = HashMap<Char, Int>()
            // Later duplicates overwrite earlier ones, as the Python dict does.
            symbols.forEachIndexed { i, c -> map[c] = i }
            map
        }

        fun open(dir: File, threads: Int, lean: Boolean): KittenEngine? {
            val config = runCatching { JSONObject(File(dir, "config.json").readText()) }.getOrNull() ?: return null
            val model = File(dir, config.optString("model_file")).takeIf { it.isFile }
                ?: dir.listFiles()?.firstOrNull { it.extension == "onnx" } ?: return null
            val voices = readNpz(File(dir, config.optString("voices", "voices.npz")))
            if (voices.isEmpty()) return null
            val aliases = config.optJSONObject("voice_aliases")?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.orEmpty()
            val priors = config.optJSONObject("speed_priors")?.let { o -> o.keys().asSequence().associateWith { o.optDouble(it, 1.0).toFloat() } }.orEmpty()
            val environment = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads.coerceIn(1, 8))
                if (lean) { setCPUArenaAllocator(false); setMemoryPatternOptimization(false) }
            }
            return KittenEngine(environment.createSession(model.absolutePath, options), environment, voices, aliases, priors)
        }

        /** The arrays in a NumPy `.npz`: a zip of `.npy` files, each little-endian float32, rows by columns. */
        internal fun readNpz(file: File): Map<String, Array<FloatArray>> {
            if (!file.isFile) return emptyMap()
            val out = HashMap<String, Array<FloatArray>>()
            ZipFile(file).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".npy") }.forEach { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    readNpy(bytes)?.let { out[entry.name.removeSuffix(".npy")] = it }
                }
            }
            return out
        }

        internal fun readNpy(bytes: ByteArray): Array<FloatArray>? {
            if (bytes.size < 10 || bytes[0] != 0x93.toByte()) return null
            val major = bytes[6].toInt()
            val headerLength = if (major == 1) (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
            else ByteBuffer.wrap(bytes, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val start = if (major == 1) 10 else 12
            val header = String(bytes, start, headerLength, Charsets.ISO_8859_1)
            if (!header.contains("<f4")) return null
            val shape = Regex("\\(([^)]*)\\)").find(header)?.groupValues?.get(1)?.split(',')?.mapNotNull { it.trim().toIntOrNull() } ?: return null
            val (rows, cols) = when (shape.size) {
                1 -> 1 to shape[0]
                2 -> shape[0] to shape[1]
                else -> shape.dropLast(1).fold(1) { a, b -> a * b } to shape.last()
            }
            val data = ByteBuffer.wrap(bytes, start + headerLength, rows * cols * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return Array(rows) { r -> FloatArray(cols) { c -> data.get(r * cols + c) } }
        }
    }
}
