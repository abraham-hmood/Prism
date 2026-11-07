package com.prism.launcher.speech.engines

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxTensorLike
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.TensorInfo
import com.prism.launcher.messaging.Dictation
import com.prism.launcher.speech.ClonedVoices
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File

/**
 * F5-TTS (flow matching, voice from a reference recording), as DakeQQ's F5-TTS-ONNX runs its three
 * graphs.
 *
 * The preprocessor takes the reference audio, the reference transcript plus the new text as vocab
 * ids, and the total length in mel frames (the reference's length, plus the new text's share at the
 * reference's pace, divided by the speed), and returns the starting noise and everything the
 * transformer needs. The transformer takes 32 flow-matching steps, each its own run; the decoder
 * (the vocoder) turns the result into 24 kHz audio of the new text alone.
 *
 * The voice is the reference recording: F5's own English example ships with the model.
 */
class F5Engine private constructor(private val dir: File, threads: Int, lean: Boolean) : PcmSpeech {

    override val engineId: String = "f5"

    private val preprocess = OrtKit.session(File(dir, "F5_Preprocess.onnx"), threads, lean)
    private val transformer = OrtKit.session(File(dir, "F5_Transformer.onnx"), threads, lean)
    private val decode = OrtKit.session(File(dir, "F5_Decode.onnx"), threads, lean)
    private val meta = preprocess.metadata.customMetadata
    private val hop = meta["hop_length"]?.toIntOrNull() ?: 256
    private val rate = meta["out_sample_rate"]?.toIntOrNull() ?: 24_000
    private val inRate = meta["in_sample_rate"]?.toIntOrNull() ?: 24_000
    private val steps = meta["nfe_step"]?.toIntOrNull() ?: 32
    private val maxFrames = meta["max_signal_length"]?.toIntOrNull() ?: 4096
    private val vocab: Map<String, Int> = File(dir, "vocab.txt").readLines(Charsets.UTF_8).withIndex().associate { (i, s) -> s to i }

    /** A voice for F5: a recording and what is said in it. */
    private class Reference(val audio: FloatArray, val text: String)

    private val bundled: Reference = run {
        val wav = SpeechMeshWire.decodeWav(File(dir, REFERENCE_WAV).readBytes()) ?: error("F5 reference is not a WAV")
        Reference(SpeechChunks.resample(wav.samples, wav.sampleRate, inRate),
            File(dir, REFERENCE_TEXT).takeIf { it.isFile }?.readText()?.trim() ?: DEFAULT_TEXT)
    }
    private val clones = HashMap<String, Reference>()

    /** A clone needs its recording, and a transcript of it: cached, or made once by Prism's transcriber. */
    override fun clonesNatively(voiceId: String): Boolean {
        if (voiceId.isBlank() || voiceId == "reference" || voiceId.startsWith("f5:")) return false
        val ref = com.prism.launcher.speech.VoiceReferences.reference(voiceId) ?: return false
        return ref.text != null || ClonedVoices.cachedText(ref.key, TRANSCRIPT) != null || Dictation.preferred() != null
    }

    /**
     * A cloned voice's reference: the first ten seconds or so of its recording (cut in a pause, so
     * no word is split) and their transcript. F5 needs the words to align the voice to the text.
     */
    private fun cloneReference(id: String): Reference? {
        clones[id]?.let { return it }
        val ref = com.prism.launcher.speech.VoiceReferences.reference(id) ?: return null
        val recording = ref.samples
        val cut = quietCut(recording, CLONE_RATE, 10)
        val text = (if (cut.size == recording.size) ref.text else null) ?: ClonedVoices.cachedText(ref.key, TRANSCRIPT) ?: run {
            val sixteen = SpeechChunks.resample(cut, CLONE_RATE, Dictation.SAMPLE_RATE)
            val bytes = java.nio.ByteBuffer.allocate(sixteen.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            sixteen.forEach { bytes.putShort((it * 32767f).toInt().coerceIn(-32768, 32767).toShort()) }
            Dictation.transcribe(bytes.array(), Dictation.SAMPLE_RATE, "en").text?.trim()?.takeIf { it.isNotEmpty() }
                ?.also { ClonedVoices.writeText(ref.key, TRANSCRIPT, it) }
        } ?: return null
        return Reference(SpeechChunks.resample(cut, CLONE_RATE, inRate), text).also { clones[id] = it }
    }

    /** Up to [seconds] of [samples], ending in the quietest moment of the last second before that. */
    private fun quietCut(samples: FloatArray, rate: Int, seconds: Int): FloatArray {
        if (samples.size <= rate * seconds) return samples
        val window = rate / 50
        var best = rate * seconds
        var bestEnergy = Double.MAX_VALUE
        var at = rate * (seconds - 1)
        while (at + window <= rate * seconds) {
            var e = 0.0
            for (i in at until at + window) e += samples[i] * samples[i]
            if (e < bestEnergy) { bestEnergy = e; best = at + window / 2 }
            at += window / 2
        }
        return samples.copyOf(best)
    }

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val reference = voiceId?.takeIf { clonesNatively(it) }?.let { cloneReference(it) } ?: bundled
        val refFrames = reference.audio.size / hop
        val refBytes = (reference.text + " ").toByteArray(Charsets.UTF_8).size
        // As much text per run as the exported length allows, at the reference's pace.
        val budget = ((maxFrames - refFrames - 8) * refBytes / maxOf(1, refFrames) * speed).toInt().coerceIn(40, 300)
        val pieces = SpeechChunks.split(spoken, budget).mapNotNull { generate(it, speed, reference) }
        return SpeechChunks.join(pieces, rate, 0.1f)
    }

    private fun chars(text: String): List<String> =
        text.replace(";", ",").replace("“", "\"").replace("”", "\"").replace("‘", "'").replace("’", "'")
            .codePoints().toArray().map { String(Character.toChars(it)) }

    private fun generate(text: String, speed: Float, ref: Reference): FloatArray? {
        val reference = ref.audio
        var refText = ref.text
        if (refText.last().code < 128) refText += " "
        val localSpeed = if (text.toByteArray(Charsets.UTF_8).size < 10) 0.3f else speed.coerceIn(0.5f, 2f)
        val refFrames = reference.size / hop
        val ids = chars(refText + text).map { vocab[it] ?: 0 }.toIntArray()
        val duration = refFrames + (refFrames.toDouble() / refText.toByteArray(Charsets.UTF_8).size * text.toByteArray(Charsets.UTF_8).size / localSpeed).toInt()
        val total = maxOf(maxOf(ids.size, refFrames + 1) + 1, duration)
        if (total > maxFrames) return null

        val audio = OrtKit.floats(reference, 1, 1, reference.size.toLong())
        val textIds = OrtKit.ints(ids, 1, ids.size.toLong())
        val length = OrtKit.longs(longArrayOf(total.toLong()), 1)
        val pre = try {
            preprocess.run(mapOf("audio" to audio, "text_ids" to textIds, "max_duration" to length))
        } finally { audio.close(); textIds.close(); length.close() }

        pre.use {
            val produced = pre.associate { it.key to it.value }
            val outputName = transformer.outputNames.first()
            val stepName = transformer.inputNames.first { it !in produced }
            val stateName = transformer.inputNames.first { it in produced && it.contains("noise") }
            var state: OnnxValue = produced.getValue(stateName)
            var previous: ai.onnxruntime.OrtSession.Result? = null
            try {
                for (step in 0 until steps) {
                    val stepTensor = stepTensor(step, transformer.inputInfo[stepName]!!.info as TensorInfo)
                    val inputs = HashMap<String, OnnxTensorLike>()
                    transformer.inputNames.forEach { name ->
                        inputs[name] = when (name) {
                            stepName -> stepTensor
                            stateName -> state as OnnxTensor
                            else -> produced.getValue(name) as OnnxTensor
                        }
                    }
                    val result = try { com.prism.core.ThermalPacer.step { transformer.run(inputs) } } finally { stepTensor.close() }
                    previous?.close()
                    previous = result
                    state = result.get(outputName).get()
                }
                val decodeInputs = HashMap<String, OnnxTensorLike>()
                decode.inputNames.forEach { name -> decodeInputs[name] = (produced[name] ?: state) as OnnxTensor }
                decode.run(decodeInputs).use { return OrtKit.read(it.get(0)) }
            } finally {
                previous?.close()
            }
        }
    }

    private fun stepTensor(step: Int, info: TensorInfo): OnnxTensor = when {
        info.shape.isEmpty() && info.type == OnnxJavaType.INT32 -> OnnxTensor.createTensor(OrtKit.env, step)
        info.shape.isEmpty() -> OnnxTensor.createTensor(OrtKit.env, step.toLong())
        info.type == OnnxJavaType.INT32 -> OrtKit.ints(intArrayOf(step), 1)
        else -> OrtKit.longs(longArrayOf(step.toLong()), 1)
    }

    override fun release() {
        listOf(preprocess, transformer, decode).forEach { runCatching { it.close() } }
    }

    companion object {
        const val REFERENCE_WAV = "basic_ref_en.wav"
        const val REFERENCE_TEXT = "basic_ref_en.txt"
        private const val TRANSCRIPT = "transcript"
        private const val CLONE_RATE = 22_050
        const val DEFAULT_TEXT = "Some call me nature, others call me mother nature."

        fun open(dir: File, threads: Int, lean: Boolean): F5Engine? =
            if (File(dir, "F5_Transformer.onnx").isFile && File(dir, "vocab.txt").isFile) F5Engine(dir, threads, lean) else null
    }
}
