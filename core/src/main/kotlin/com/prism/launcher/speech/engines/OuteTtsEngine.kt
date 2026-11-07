package com.prism.launcher.speech.engines

import com.prism.core.json.JSONObject
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * OuteTTS 1.0 (0.6B, Qwen3-based), as the `outetts` package's v3 interface runs it.
 *
 * The prompt is the speaker's transcript and the text, then the speaker's own audio written out
 * word by word -- each word with its duration, energy, spectral centroid and pitch tokens and its
 * DAC codes as `<|c1_N|><|c2_N|>` pairs -- and an open `<|word_start|>`. The model continues in the
 * same form for the new words (temperature 0.4, repetition penalty 1.1 over the last 64 tokens,
 * top-k 40, top-p 0.9, min-p 0.05); the c1/c2 codes it writes go through the 24 kHz DAC decoder.
 */
class OuteTtsEngine private constructor(private val dir: File, threads: Int, lean: Boolean) : PcmSpeech {

    override val engineId: String = "outetts"

    private val tokenizer = HfTokenizer.load(File(dir, "tokenizer.json"))
    private val lm = OrtKit.session(
        File(dir, "onnx").listFiles()?.filter { it.name.startsWith("model") && it.name.endsWith(".onnx") }?.minByOrNull { it.name.length }
            ?: error("No OuteTTS model in $dir"),
        threads, lean,
    )
    private val dac = OrtKit.session(File(dir, "dac/decoder_model.onnx").takeIf { it.isFile } ?: File(dir, "onnx/decoder_model.onnx"), threads, lean)
    private val c1 = HashMap<Int, Int>()
    private val c2 = HashMap<Int, Int>()
    private val stop = setOfNotNull(tokenizer.idOrNull("<|im_end|>"), tokenizer.idOrNull("<|audio_end|>"))

    init {
        tokenizer.addedTokens.forEach { (content, id) ->
            when {
                content.startsWith("<|c1_") -> c1[id] = content.removePrefix("<|c1_").removeSuffix("|>").toInt()
                content.startsWith("<|c2_") -> c2[id] = content.removePrefix("<|c2_").removeSuffix("|>").toInt()
            }
        }
    }

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val speaker = speaker(voiceId)
        val pieces = SpeechChunks.split(spoken, 280).mapNotNull { generate(it, speaker) }
        return SpeechChunks.join(pieces, SAMPLE_RATE, 0.1f)
    }

    /** A speaker profile from the `speakers/` folder: the requested one, else the first. */
    private fun speaker(id: String?): JSONObject? {
        val files = File(dir, "speakers").listFiles()?.filter { it.extension == "json" }?.sortedBy { it.name }.orEmpty()
        val file = files.firstOrNull { it.nameWithoutExtension == id } ?: files.firstOrNull() ?: return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    private fun normalize(input: String): String {
        var text = Normalizer.normalize(input, Normalizer.Form.NFKC).replace("…", "...")
        text = text.replace(Regex("\\.{2,}"), "...").replace(Regex("[“”„‟«»]"), "\"").replace(Regex("[‘’‛‹›`´]"), "'")
            .replace(Regex("[–—―−‐]"), "-").replace(Regex("-{2,}"), "-").replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+([,.?!:;])"), "$1").replace(Regex("([,.?!:;])(?=[^\\s,.?!:;])"), "$1 ")
            .replace(Regex("([?!])\\1+"), "$1").replace(Regex("\\s+"), " ")
        return text.replace("\"", "").trim()
    }

    private fun prompt(text: String, speaker: JSONObject?): String {
        var body = normalize(text)
        val codes = StringBuilder()
        if (speaker != null) {
            val speakerText = speaker.optString("text").trim()
            var separator = ""
            if (speakerText.isNotEmpty()) separator = if (speakerText.last() in ".?!") " " else ". "
            body = speakerText + separator + body
            val words = speaker.getJSONArray("words")
            for (i in 0 until words.length()) {
                val w = words.getJSONObject(i)
                var word = w.getString("word")
                if (i == words.length() - 1) word += separator.trim()
                val f = w.optJSONObject("features") ?: JSONObject()
                codes.append("<|word_start|>").append(word).append("<|features|>")
                    .append("<|t_").append(String.format(Locale.US, "%.2f", w.getDouble("duration"))).append("|>")
                    .append("<|energy_").append(f.optInt("energy")).append("|>")
                    .append("<|spectral_centroid_").append(f.optInt("spectral_centroid")).append("|>")
                    .append("<|pitch_").append(f.optInt("pitch")).append("|>")
                    .append("<|code|>")
                val a = w.getJSONArray("c1"); val b = w.getJSONArray("c2")
                for (k in 0 until a.length()) codes.append("<|c1_").append(a.getInt(k)).append("|><|c2_").append(b.getInt(k)).append("|>")
                codes.append("<|word_end|>")
                if (i < words.length() - 1) codes.append('\n')
            }
        }
        val out = StringBuilder("<|im_start|>\n<|text_start|>").append(body).append("<|text_end|>\n<|audio_start|>\n")
        if (speaker != null) out.append(codes).append('\n').append("<|word_start|>")
        return out.toString()
    }

    private fun generate(text: String, speaker: JSONObject?): FloatArray? {
        val ids = tokenizer.encodeWithSpecial(prompt(text, speaker))
        val history = ArrayList<Int>(ids.asList())
        val generated = ArrayList<Int>()
        val maxNew = minOf(MAX_LENGTH - ids.size, 40 * text.length + 200)
        CachedDecoder(lm, 128).use { decoder ->
            var at = 0
            var logits = FloatArray(0)
            while (at < ids.size) {
                val end = minOf(at + 256, ids.size)
                logits = decoder.ids(ids.copyOfRange(at, end).map { it.toLong() }.toLongArray(), readLogits = end == ids.size).logits
                at = end
            }
            while (generated.size < maxNew) {
                Sampling.penalize(logits, history.takeLast(64), 1.1f)
                val next = Sampling.sample(logits, 0.4f, k = 40, p = 0.9f, minP = 0.05f)
                if (next in stop) break
                generated += next
                history += next
                logits = decoder.ids(longArrayOf(next.toLong())).logits
            }
        }
        val a = generated.mapNotNull { c1[it] }
        val b = generated.mapNotNull { c2[it] }
        val t = minOf(a.size, b.size)
        if (t == 0) return null
        val codes = LongArray(2 * t)
        for (i in 0 until t) { codes[i] = a[i].toLong(); codes[t + i] = b[i].toLong() }
        OrtKit.longs(codes, 1, 2, t.toLong()).use { input ->
            dac.run(mapOf("audio_codes" to input)).use { return OrtKit.read(it.get(0)) }
        }
    }

    override fun release() {
        runCatching { lm.close() }; runCatching { dac.close() }
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val MAX_LENGTH = 8192

        fun open(dir: File, threads: Int, lean: Boolean): OuteTtsEngine? =
            if (File(dir, "tokenizer.json").isFile && File(dir, "onnx").isDirectory) OuteTtsEngine(dir, threads, lean) else null
    }
}
