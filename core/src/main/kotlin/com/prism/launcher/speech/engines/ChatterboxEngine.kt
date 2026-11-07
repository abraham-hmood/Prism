package com.prism.launcher.speech.engines

import ai.onnxruntime.OrtSession
import com.prism.launcher.speech.ClonedVoices
import com.prism.launcher.speech.EmotionSteering
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Chatterbox (Resemble AI), as onnx-community's ONNX example runs it.
 *
 * The voice's conditioning goes in front of the text's embeddings ([EXAGGERATION] [START] text
 * [STOP] [START_SPEECH] [START_SPEECH], positions counted from [START]); speech tokens follow
 * greedily with a repetition penalty of 1.2 until the stop token; the conditional decoder turns the
 * voice's prompt tokens plus the new ones into 24 kHz audio, one sentence at a time.
 *
 * Emotion is native: Chatterbox's exaggeration control, raised for aroused emotions and lowered for
 * calm ones. Voices: the model's default, and any voice cloned in Prism's cloning studio, which goes
 * through Chatterbox's own speech encoder once and is then remembered.
 */
class ChatterboxEngine private constructor(private val dir: File, private val threads: Int, private val lean: Boolean) : PcmSpeech {

    override val engineId: String = "chatterbox"
    override val performsEmotion: Boolean = true

    private val tokenizer = HfTokenizer.load(File(dir, "tokenizer.json"))
    private val embed = OrtKit.session(File(dir, "onnx/embed_tokens.onnx"), threads, lean)
    private val lm = OrtKit.session(
        listOf("q4", "q4f16", "fp16", "").map { File(dir, if (it.isEmpty()) "onnx/language_model.onnx" else "onnx/language_model_$it.onnx") }.first { it.isFile },
        threads, lean,
    )
    /**
     * The conditional decoder is the flow-matching steps unrolled -- some 24,000 nodes -- and ONNX
     * Runtime takes minutes to load it however it is optimised or cached. It is loaded on its own
     * thread from the moment the engine opens, so the first sentence's speech tokens are generated
     * while it loads instead of after.
     */
    private val decoderLoad = java.util.concurrent.CompletableFuture.supplyAsync {
        OrtKit.session(File(dir, "onnx/conditional_decoder.onnx"), threads, lean)
    }
    private val decoder: OrtSession get() = decoderLoad.get()
    private var encoder: OrtSession? = null
    private val voices = HashMap<String, Voice>()

    private class Voice(val conditioning: FloatArray, val promptTokens: LongArray, val speakerEmbedding: FloatArray, val speakerFeatures: FloatArray)

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? =
        synthesizeFeeling(text, voiceId, speed, null)

    override fun clonesNatively(voiceId: String): Boolean =
        voiceId.isNotBlank() && voiceId != "default" && !voiceId.startsWith("chatterbox:") && File(dir, "onnx/speech_encoder.onnx").isFile &&
            com.prism.launcher.speech.VoiceReferences.reference(voiceId) != null

    override fun synthesizeFeeling(text: String, voiceId: String?, speed: Float, emotion: EmotionSteering.Emotion?): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val voice = voice(voiceId) ?: return null
        val exaggeration = EmotionCues.exaggeration(emotion)
        val pieces = SpeechChunks.split(spoken, 150).mapNotNull { generate(it, voice, exaggeration) }
        return SpeechChunks.join(pieces, SAMPLE_RATE, 0.1f)
    }

    private fun voice(id: String?): Voice? {
        val key = if (id != null && id != "default" && !id.startsWith("chatterbox:") && clonesNatively(id)) id else "default"
        voices[key]?.let { return it }
        val made = if (key == "default") defaultVoice() else clone(key) ?: defaultVoice()
        made?.let { voices[key] = it }
        return made
    }

    /** voices/default.bin: N, P, F, then the conditioning, prompt tokens, speaker embedding and features. */
    private fun defaultVoice(): Voice? {
        val file = File(dir, "voices/default.bin").takeIf { it.isFile } ?: return clone(null)
        val buffer = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val data = FloatArray(buffer.remaining()).also { buffer.get(it) }
        val (n, p, f) = Triple(data[0].toInt(), data[1].toInt(), data[2].toInt())
        var at = 3
        fun take(count: Int) = data.copyOfRange(at, at + count).also { at += count }
        return Voice(take(n * WIDTH), take(p).map { it.toLong() }.toLongArray(), take(192), take(f * 80))
    }

    /** A voice from a recording, through Chatterbox's speech encoder: the clone's, or default_voice.wav. */
    private fun clone(id: String?): Voice? {
        val samples = if (id != null) com.prism.launcher.speech.VoiceReferences.reference(id)?.samples?.let { SpeechChunks.resample(it, CLONE_RATE, SAMPLE_RATE) }
        else File(dir, "default_voice.wav").takeIf { it.isFile }?.let { f ->
            SpeechMeshWire.decodeWav(f.readBytes())?.let { SpeechChunks.resample(it.samples, it.sampleRate, SAMPLE_RATE) }
        }
        if (samples == null || samples.isEmpty()) return null
        val file = File(dir, "onnx/speech_encoder.onnx").takeIf { it.isFile } ?: return null
        val session = encoder ?: OrtKit.session(file, threads, lean).also { encoder = it }
        OrtKit.floats(samples, 1, samples.size.toLong()).use { audio ->
            session.run(mapOf("audio_values" to audio)).use { r ->
                return Voice(OrtKit.read(r.get(0)), OrtKit.longsOf(r.get(1)), OrtKit.read(r.get(2)), OrtKit.read(r.get(3)))
            }
        }
    }

    private fun embedIds(ids: LongArray, positions: LongArray, exaggeration: Float): FloatArray {
        val idT = OrtKit.longs(ids, 1, ids.size.toLong())
        val posT = OrtKit.longs(positions, 1, positions.size.toLong())
        val exT = OrtKit.floats(floatArrayOf(exaggeration), 1)
        try {
            embed.run(mapOf("input_ids" to idT, "position_ids" to posT, "exaggeration" to exT)).use { return OrtKit.read(it.get(0)) }
        } finally {
            idT.close(); posT.close(); exT.close()
        }
    }

    private fun generate(sentence: String, voice: Voice, exaggeration: Float): FloatArray? {
        val ids = longArrayOf(EXAGGERATION_TOKEN, START_TEXT) + tokenizer.encode(puncNorm(sentence)).map { it.toLong() } +
            longArrayOf(STOP_TEXT, START_SPEECH, START_SPEECH)
        val positions = LongArray(ids.size) { i -> if (ids[i] >= START_SPEECH) 0 else (i - 1).toLong() }
        val prefix = voice.conditioning + embedIds(ids, positions, exaggeration)
        val generated = arrayListOf(START_SPEECH.toInt())
        CachedDecoder(lm).use { decoder ->
            var embeds = prefix
            for (i in 0 until MAX_TOKENS) {
                val logits = decoder.embeds(embeds).logits
                Sampling.penalize(logits, generated, 1.2f)
                val next = Sampling.argmax(logits)
                generated += next
                if (next == STOP_SPEECH.toInt()) break
                embeds = embedIds(longArrayOf(next.toLong()), longArrayOf((i + 1).toLong()), exaggeration)
            }
        }
        val speech = generated.drop(1).filter { it < START_SPEECH }.map { it.toLong() }
        if (speech.isEmpty()) return null
        val tokens = voice.promptTokens + speech
        val t = OrtKit.longs(tokens, 1, tokens.size.toLong())
        val e = OrtKit.floats(voice.speakerEmbedding, 1, voice.speakerEmbedding.size.toLong())
        val f = OrtKit.floats(voice.speakerFeatures, 1, (voice.speakerFeatures.size / 80).toLong(), 80)
        try {
            decoder.run(mapOf("speech_tokens" to t, "speaker_embeddings" to e, "speaker_features" to f)).use { return OrtKit.read(it.get(0)) }
        } finally {
            t.close(); e.close(); f.close()
        }
    }

    override fun release() {
        listOfNotNull(embed, lm, encoder).forEach { runCatching { it.close() } }
        decoderLoad.thenAccept { runCatching { it.close() } }
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val CLONE_RATE = 22_050
        private const val WIDTH = 1024
        private const val EXAGGERATION_TOKEN = 6563L
        private const val START_TEXT = 255L
        private const val STOP_TEXT = 0L
        private const val START_SPEECH = 6561L
        private const val STOP_SPEECH = 6562L
        private const val MAX_TOKENS = 256

        fun open(dir: File, threads: Int, lean: Boolean): ChatterboxEngine? =
            if (File(dir, "onnx/embed_tokens.onnx").isFile) ChatterboxEngine(dir, threads, lean) else null

        private val PUNCTUATION = listOf("...", "…", ":", " - ", ";", "—", "–", " ,", "“", "”", "‘", "’")
            .zip(listOf(", ", ", ", ",", ", ", ", ", "-", "-", ",", "\"", "\"", "'", "'"))

        /** Chatterbox's punc_norm: first letter capitalised, odd punctuation replaced, a full stop added. */
        fun puncNorm(input: String): String {
            if (input.isEmpty()) return "You need to add some text for me to talk."
            var text = input.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            text = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
            PUNCTUATION.forEach { (from, to) -> text = text.replace(from, to) }
            text = text.trimEnd(' ')
            if (listOf(".", "!", "?", "-", ",").none { text.endsWith(it) }) text += "."
            return text
        }
    }
}
