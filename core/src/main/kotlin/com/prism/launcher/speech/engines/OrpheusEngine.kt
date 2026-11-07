package com.prism.launcher.speech.engines

import com.prism.launcher.speech.EmotionSteering
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File

/**
 * Orpheus 3B (Canopy Labs), as canopyai's engine runs it.
 *
 * The prompt is start-of-human, BOS, "{voice}: {text}", end of turn, end of human, start of AI,
 * start of speech. Tokens are sampled (repetition penalty 1.3 over the prompt and everything so far,
 * temperature 0.6, top-p 0.8) until end of speech; the audio tokens, seven a frame, are SNAC's three
 * code layers, which the 24 kHz SNAC decoder turns into sound (its first 2,048 samples dropped).
 *
 * Emotion is native in the way Orpheus offers it: the tags it was trained with -- `<laugh>`,
 * `<sigh>`, `<gasp>`, `<groan>` -- open the line.
 */
class OrpheusEngine private constructor(dir: File, threads: Int, lean: Boolean) : PcmSpeech {

    override val engineId: String = "orpheus"
    override val performsEmotion: Boolean = true

    private val tokenizer = HfTokenizer.load(File(dir, "tokenizer.json"))
    // Quick Inference's int4 export, or whichever of onnx-community's quantisations was downloaded.
    private val lm = OrtKit.session(
        listOf("model", "model_q4", "model_q4f16", "model_quantized", "model_fp16").map { File(dir, "onnx/$it.onnx") }.first { it.isFile }, threads, lean,
    )
    private val snac = OrtKit.session(
        listOf("onnx/snac_decoder_q4.onnx", "onnx/decoder_model.onnx").map { File(dir, it) }.first { it.isFile }, threads, lean,
    )

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? =
        synthesizeFeeling(text, voiceId, speed, null)

    override fun synthesizeFeeling(text: String, voiceId: String?, speed: Float, emotion: EmotionSteering.Emotion?): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val voice = voiceId?.lowercase()?.takeIf { it in VOICES } ?: "tara"
        val tag = EmotionCues.orpheusTag(emotion)
        val pieces = SpeechChunks.split(spoken, 180).mapIndexedNotNull { i, chunk ->
            generate(voice, if (i == 0 && tag != null) "$tag $chunk" else chunk)
        }
        return SpeechChunks.join(pieces, SAMPLE_RATE, 0.08f)
    }

    private fun generate(voice: String, text: String): FloatArray? {
        val prompt = intArrayOf(START_OF_HUMAN, BOS) + tokenizer.encode("$voice: $text") +
            intArrayOf(END_OF_TURN, END_OF_HUMAN, START_OF_AI, START_OF_SPEECH)
        val seen = HashSet<Int>(prompt.asList())
        val generated = ArrayList<Int>()
        CachedDecoder(lm, 128).use { decoder ->
            var at = 0
            while (at < prompt.size - 1) {
                val end = minOf(at + 128, prompt.size - 1)
                decoder.ids(prompt.copyOfRange(at, end).map { it.toLong() }.toLongArray(), readLogits = false)
                at = end
            }
            var logits = decoder.ids(longArrayOf(prompt.last().toLong())).logits
            while (generated.size < MAX_NEW) {
                Sampling.penalize(logits, seen, 1.3f)
                val next = Sampling.sample(logits, 0.6f, p = 0.8f)
                if (next == END_OF_SPEECH) break
                generated += next
                seen += next
                logits = decoder.ids(longArrayOf(next.toLong())).logits
            }
        }
        val codes = generated.filter { it >= AUDIO_BASE }.mapIndexed { i, t -> (t - AUDIO_BASE - (i % 7) * 4096).coerceIn(0, 4095).toLong() }
        val frames = codes.size / 7
        if (frames == 0) return null
        val l1 = LongArray(frames); val l2 = LongArray(frames * 2); val l3 = LongArray(frames * 4)
        for (f in 0 until frames) {
            val c = codes.subList(f * 7, f * 7 + 7)
            l1[f] = c[0]
            l2[2 * f] = c[1]; l2[2 * f + 1] = c[4]
            l3[4 * f] = c[2]; l3[4 * f + 1] = c[3]; l3[4 * f + 2] = c[5]; l3[4 * f + 3] = c[6]
        }
        val t0 = OrtKit.longs(l1, 1, l1.size.toLong())
        val t1 = OrtKit.longs(l2, 1, l2.size.toLong())
        val t2 = OrtKit.longs(l3, 1, l3.size.toLong())
        try {
            snac.run(mapOf("audio_codes.0" to t0, "audio_codes.1" to t1, "audio_codes.2" to t2)).use { r ->
                val audio = OrtKit.read(r.get(0))
                return if (audio.size > SKIP) audio.copyOfRange(SKIP, audio.size) else null
            }
        } finally {
            t0.close(); t1.close(); t2.close()
        }
    }

    override fun release() {
        runCatching { lm.close() }; runCatching { snac.close() }
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        val VOICES = listOf("tara", "leah", "jess", "leo", "dan", "mia", "zac", "zoe")
        private const val START_OF_HUMAN = 128259
        private const val BOS = 128000
        private const val END_OF_TURN = 128009
        private const val END_OF_HUMAN = 128260
        private const val START_OF_AI = 128261
        private const val START_OF_SPEECH = 128257
        private const val END_OF_SPEECH = 128258
        private const val AUDIO_BASE = 128266
        private const val MAX_NEW = 1200
        private const val SKIP = 2048

        fun open(dir: File, threads: Int, lean: Boolean): OrpheusEngine? =
            if (File(dir, "onnx").listFiles()?.any { it.name.startsWith("model") && it.extension == "onnx" } == true) OrpheusEngine(dir, threads, lean) else null
    }
}
