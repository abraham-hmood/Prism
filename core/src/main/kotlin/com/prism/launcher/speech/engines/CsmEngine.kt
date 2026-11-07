package com.prism.launcher.speech.engines

import ai.onnxruntime.OrtSession
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File

/**
 * Sesame CSM-1B, as transformers' CsmForConditionalGeneration generates with the checkpoint's
 * sampling (temperature 0.9, top-k 50).
 *
 * "[speaker]text" through the 16-layer backbone; per 80 ms frame, codebook 0 from the backbone and
 * codebooks 1-31 from the 4-layer depth decoder (fresh cache, fed the projected backbone state and
 * then one codebook's embedding a step); the frame's 32 code embeddings summed and fed back. A frame
 * whose codebooks 0-30 are all zero ends the audio, and Mimi's decoder makes 24 kHz sound of it.
 *
 * CSM keeps a voice through the conversation it is given, so the whole text is one generation where
 * it fits: the speaker number picks a voice, and the same text sounds like the same person.
 */
class CsmEngine private constructor(dir: File, threads: Int, lean: Boolean) : PcmSpeech {

    override val engineId: String = "csm"

    private val tokenizer = HfTokenizer.load(File(dir, "tokenizer.json"))
    private val backbone = OrtKit.session(File(dir, "onnx/backbone/model.onnx"), threads, lean)
    private val depth = OrtKit.session(File(dir, "onnx/depth_decoder/model.onnx"), threads, lean)
    private val textEmbed = OrtKit.session(File(dir, "onnx/text_embed_q4.onnx"), threads, lean)
    private val audioEmbed = OrtKit.session(File(dir, "onnx/audio_embed_q4.onnx"), threads, lean)
    private val depthProject = OrtKit.session(File(dir, "onnx/depth_project_q4.onnx"), threads, lean)
    private val mimi = OrtKit.session(File(dir, "onnx/mimi_decoder_q4.onnx"), threads, lean)

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val speaker = voiceId?.toIntOrNull()?.coerceIn(0, 9) ?: 0
        val pieces = SpeechChunks.split(spoken, 600).mapNotNull { generate(it, speaker) }
        return SpeechChunks.join(pieces, SAMPLE_RATE)
    }

    private class AudioRows(val embeds: List<FloatArray>, val depth: List<FloatArray>)

    private fun audioRows(ids: IntArray): AudioRows {
        OrtKit.longs(ids.map { it.toLong() }.toLongArray(), 1, ids.size.toLong()).use { input ->
            audioEmbed.run(mapOf("ids" to input)).use { r ->
                return AudioRows(rows(OrtKit.read(r.get("embeds").get()), WIDTH), rows(OrtKit.read(r.get("depth_embeds").get()), DEPTH_WIDTH))
            }
        }
    }

    private fun rows(all: FloatArray, width: Int) = List(all.size / width) { all.copyOfRange(it * width, (it + 1) * width) }

    private fun generate(text: String, speaker: Int): FloatArray? {
        val ids = intArrayOf(tokenizer.id("<|begin_of_text|>")) + tokenizer.encode("[$speaker]$text") + intArrayOf(tokenizer.id("<|end_of_text|>"))
        val prompt = OrtKit.longs(ids.map { it.toLong() }.toLongArray(), 1, ids.size.toLong()).use { input ->
            textEmbed.run(mapOf("ids" to input)).use { OrtKit.read(it.get("embeds").get()) }
        }
        val frames = ArrayList<IntArray>()
        CachedDecoder(backbone, 64).use { lm ->
            CachedDecoder(depth, 128).use { dd ->
                var step = lm.embeds(prompt)
                val maxFrames = minOf(MAX_POSITIONS - ids.size, 50 + 15 * ids.size)
                for (f in 0 until maxFrames) {
                    val c0 = Sampling.sample(step.logits, 0.9f, k = 50, from = 0, until = VOCAB)
                    val projected = OrtKit.floats(step.hidden!!, 1, 1, WIDTH.toLong()).use { h ->
                        depthProject.run(mapOf("hidden" to h)).use { OrtKit.read(it.get("depth_hidden").get()) }
                    }
                    val frame = IntArray(CODEBOOKS)
                    frame[0] = c0
                    dd.reset()
                    var x = QwenTtsEngine.flatten(listOf(projected, audioRows(intArrayOf(c0)).depth[0]))
                    for (j in 0 until CODEBOOKS - 1) {
                        val logits = dd.embeds(x).logits
                        val c = Sampling.sample(logits, 0.9f, k = 50, from = j * VOCAB, until = (j + 1) * VOCAB)
                        frame[j + 1] = c
                        if (j < CODEBOOKS - 2) x = audioRows(intArrayOf((j + 1) * VOCAB + c)).depth[0]
                    }
                    if ((0 until CODEBOOKS - 1).all { frame[it] == 0 }) break
                    frames += frame
                    val embeds = audioRows(IntArray(CODEBOOKS) { k -> k * VOCAB + frame[k] }).embeds
                    step = lm.embeds(QwenTtsEngine.add(*embeds.toTypedArray()))
                }
            }
        }
        if (frames.isEmpty()) return null
        val codes = LongArray(CODEBOOKS * frames.size)
        frames.forEachIndexed { t, f -> f.forEachIndexed { k, c -> codes[k * frames.size + t] = c.toLong() } }
        return OrtKit.longs(codes, 1, CODEBOOKS.toLong(), frames.size.toLong()).use { input ->
            mimi.run(mapOf("codes" to input)).use { OrtKit.read(it.get("audio").get()) }
        }
    }

    override fun release() {
        listOf<OrtSession>(backbone, depth, textEmbed, audioEmbed, depthProject, mimi).forEach { runCatching { it.close() } }
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val WIDTH = 2048
        private const val DEPTH_WIDTH = 1024
        private const val CODEBOOKS = 32
        private const val VOCAB = 2051
        private const val MAX_POSITIONS = 2048

        fun open(dir: File, threads: Int, lean: Boolean): CsmEngine? =
            if (File(dir, "onnx/backbone/model.onnx").isFile) CsmEngine(dir, threads, lean) else null
    }
}
