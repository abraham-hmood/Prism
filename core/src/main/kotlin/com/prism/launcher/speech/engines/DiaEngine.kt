package com.prism.launcher.speech.engines

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxTensorLike
import ai.onnxruntime.OrtSession
import com.prism.launcher.speech.EmotionSteering
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File

/**
 * Dia 1.6B (Nari Labs), as transformers' DiaForConditionalGeneration generates with the checkpoint's
 * generation config.
 *
 * The text, as UTF-8 bytes with [S1] and [S2] as ids 1 and 2, goes through the encoder twice: as
 * written, and as zeros for the unconditioned half of classifier-free guidance. The decoder then
 * writes nine DAC codebooks a step, each delayed by its own amount (0, 8, 9 ... 15 steps), starting
 * from BOS: guided logits (scale 3, filtered to the guided top 50), temperature 1.8, only codebook 0
 * may end, top-p 0.9; once it ends, each other codebook ends after its delay. The delays are undone
 * and the 44.1 kHz DAC decoder turns the frames into sound.
 *
 * Emotion is native in Dia's own way: its non-verbal sounds -- (laughs), (sighs), (gasps) -- open
 * the line.
 */
class DiaEngine private constructor(dir: File, threads: Int, lean: Boolean) : PcmSpeech {

    override val engineId: String = "dia"
    override val performsEmotion: Boolean = true

    private val encoder = OrtKit.session(File(dir, "onnx/encoder_model.onnx"), threads, lean)
    private val decoder = OrtKit.session(File(dir, "onnx/decoder_model_merged.onnx"), threads, lean)
    private val dac = OrtKit.session(
        listOf("dac/decoder_model.onnx", "onnx/decoder_model.onnx").map { File(dir, it) }.first { it.isFile }, threads, lean,
    )
    private val pastNames = decoder.inputNames.filter { it.startsWith("past_key_values.") }

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? =
        synthesizeFeeling(text, voiceId, speed, null)

    override fun synthesizeFeeling(text: String, voiceId: String?, speed: Float, emotion: EmotionSteering.Emotion?): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val speaker = if (voiceId == "S2") "[S2]" else "[S1]"
        val sound = EmotionCues.diaSound(emotion)
        val pieces = SpeechChunks.split(spoken, 300).mapIndexedNotNull { i, chunk ->
            generate("$speaker ${if (i == 0 && sound != null) "$sound " else ""}$chunk")
        }
        return SpeechChunks.join(pieces, SAMPLE_RATE, 0.1f)
    }

    private fun textIds(text: String): LongArray {
        val out = ArrayList<Long>()
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("[S1]", i) -> { out += 1L; i += 4 }
                text.startsWith("[S2]", i) -> { out += 2L; i += 4 }
                else -> {
                    val cp = text.codePointAt(i)
                    String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).forEach { out += (it.toLong() and 0xFF) }
                    i += Character.charCount(cp)
                }
            }
        }
        return out.toLongArray()
    }

    private fun generate(text: String): FloatArray? {
        val ids = textIds(text)
        val n = ids.size.toLong()
        val both = ids + LongArray(ids.size)
        val idT = OrtKit.longs(both, 2, n)
        val maskT = OrtKit.longs(LongArray(2 * ids.size) { 1L }, 2, n)
        val hidden: FloatArray
        try {
            val inputs = HashMap<String, OnnxTensorLike>()
            inputs["input_ids"] = idT
            if ("attention_mask" in encoder.inputNames) inputs["attention_mask"] = maskT
            encoder.run(inputs).use { hidden = OrtKit.read(it.get(0)) }
        } finally { idT.close() }

        val sequence = arrayListOf(IntArray(CHANNELS) { BOS })
        val remaining = DELAYS.copyOf()
        var active = false
        var finishedAt = -1
        val hiddenT = OrtKit.floats(hidden, 2, n, (hidden.size / (2 * ids.size)).toLong())
        var last: OrtSession.Result? = null
        try {
            // Dia writes about 86 frames a second and people speak about 14 characters a second; a
            // limit well above that stops a generation that never chooses to end from running to the
            // model's 3,072-step ceiling (35 s of audio and, on a CPU, half an hour).
            val limit = minOf(MAX_STEPS, 120 + 12 * ids.size)
            for (step in 0 until limit) {
                val row = sequence.last()
                val input = OrtKit.longs(LongArray(2 * CHANNELS) { row[it % CHANNELS].toLong() }, 2, 1, CHANNELS.toLong())
                val empties = ArrayList<OnnxTensor>()
                val inputs = HashMap<String, OnnxTensorLike>()
                inputs["input_ids"] = input
                inputs["encoder_hidden_states"] = hiddenT
                inputs["encoder_attention_mask"] = maskT
                val useCache = OrtKit.bools(booleanArrayOf(last != null), 1)
                inputs["use_cache_branch"] = useCache
                pastNames.forEach { name ->
                    inputs[name] = last?.get(name.replace("past_key_values.", "present."))?.get() as OnnxTensor?
                        ?: OrtKit.empty(OrtKit.tensorInfo(decoder, name)!!.type, 2, OrtKit.tensorInfo(decoder, name)!!.shape[1], 0, 128).also { empties += it }
                }
                val result = try { com.prism.core.ThermalPacer.step { decoder.run(inputs) } } finally { input.close(); useCache.close(); empties.forEach { it.close() } }
                last?.close()
                last = result
                val logits = OrtKit.read(result.get("logits").get())
                val half = logits.size / 2
                val next = IntArray(CHANNELS)
                for (c in 0 until CHANNELS) {
                    val cond = FloatArray(VOCAB) { logits[c * VOCAB + it] }
                    val guided = FloatArray(VOCAB) { cond[it] + GUIDANCE * (cond[it] - logits[half + c * VOCAB + it]) }
                    val keep = Sampling.top(guided, TOP_K).toHashSet()
                    val scores = FloatArray(VOCAB) { if (it in keep) cond[it] / TEMPERATURE else Float.NEGATIVE_INFINITY }
                    // Only codebook 0 may end; none may write the pad or BOS ids.
                    for (v in (if (c == 0) EOS + 1 else EOS) until VOCAB) scores[v] = Float.NEGATIVE_INFINITY
                    val top = Sampling.argmax(scores)
                    if (top == EOS) { for (v in 0 until EOS) scores[v] = Float.NEGATIVE_INFINITY } else scores[EOS] = Float.NEGATIVE_INFINITY
                    if (c == 0 && top == EOS) active = true
                    next[c] = Sampling.sample(scores, 1f, k = TOP_K, p = TOP_P)
                }
                if (step >= limit - DELAYS.max() - 1) active = true
                if (active) {
                    for (c in 0 until CHANNELS) {
                        if (remaining[c] == 0) next[c] = EOS
                        if (remaining[c] < 0) next[c] = PAD
                        remaining[c]--
                    }
                }
                val position = sequence.size
                for (c in 0 until CHANNELS) if (position <= DELAYS[c]) next[c] = BOS
                sequence += next
                if (active && remaining.all { it < 0 }) { finishedAt = position; break }
            }
        } finally {
            last?.close(); hiddenT.close(); maskT.close()
        }

        // Undo the delays: frame f of codebook c was written at position f + delay[c].
        val end = sequence.indexOfFirst { it[0] == EOS }.takeIf { it > 0 } ?: (if (finishedAt > 0) finishedAt else sequence.size)
        val frames = (1 until end).map { p ->
            IntArray(CHANNELS) { c -> sequence.getOrNull(p + DELAYS[c])?.get(c)?.takeIf { it < EOS } ?: 0 }
        }
        com.prism.core.PrismPlatform.log.info("PrismSpeech", "Dia: ${sequence.size} steps, ${frames.size} frames, ended ${if (finishedAt > 0) "itself" else "at the limit"}")
        if (frames.isEmpty()) return null
        return decode(frames)
    }

    /**
     * The 44.1 kHz DAC decoder over [frames], 400 at a time with 24 frames of context either side:
     * its activations for a whole long take run to hundreds of megabytes, more than a phone (or a
     * busy desktop) will hand over at once.
     */
    private fun decode(frames: List<IntArray>): FloatArray {
        val pieces = ArrayList<FloatArray>()
        var start = 0
        while (start < frames.size) {
            val end = minOf(frames.size, start + 400)
            val from = maxOf(0, start - 24)
            val to = minOf(frames.size, end + 24)
            val chunk = frames.subList(from, to)
            val codes = LongArray(CHANNELS * chunk.size)
            chunk.forEachIndexed { t, f -> f.forEachIndexed { c, v -> codes[c * chunk.size + t] = v.toLong() } }
            OrtKit.longs(codes, 1, CHANNELS.toLong(), chunk.size.toLong()).use { input ->
                dac.run(mapOf("audio_codes" to input)).use { r ->
                    val audio = OrtKit.read(r.get(0))
                    val perFrame = audio.size / chunk.size
                    val a = (start - from) * perFrame
                    pieces += audio.copyOfRange(a, minOf(audio.size, a + (end - start) * perFrame))
                }
            }
            start = end
        }
        return SpeechChunks.concat(pieces)
    }

    override fun release() {
        listOf(encoder, decoder, dac).forEach { runCatching { it.close() } }
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        private const val CHANNELS = 9
        private const val VOCAB = 1028
        private const val EOS = 1024
        private const val PAD = 1025
        private const val BOS = 1026
        private val DELAYS = intArrayOf(0, 8, 9, 10, 11, 12, 13, 14, 15)
        private const val GUIDANCE = 3f
        private const val TEMPERATURE = 1.8f
        private const val TOP_K = 50
        private const val TOP_P = 0.9f
        private const val MAX_STEPS = 3072

        fun open(dir: File, threads: Int, lean: Boolean): DiaEngine? =
            if (File(dir, "onnx/decoder_model_merged.onnx").isFile) DiaEngine(dir, threads, lean) else null
    }
}
