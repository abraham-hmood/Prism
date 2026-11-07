package com.prism.launcher.speech.engines

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.prism.core.json.JSONObject
import com.prism.launcher.speech.EspeakIpa
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Piper: a VITS voice, one ONNX model per voice, run the way Piper itself runs it.
 *
 * The voice's `.onnx.json` maps each espeak IPA character to ids; a sentence becomes `^` then every
 * phoneme followed by the pad symbol, then `$`. The model takes those ids, their count, and three
 * scales -- noise, length (the inverse of speed) and noise width, from the voice's own config -- plus a
 * speaker id for multi-speaker voices, and returns audio at the config's sample rate.
 */
class PiperEngine private constructor(
    private val session: OrtSession,
    private val environment: OrtEnvironment,
    private val map: Map<String, List<Long>>,
    private val sampleRate: Int,
    private val noise: Float,
    private val length: Float,
    private val noiseW: Float,
    private val speakers: Map<String, Long>,
) : PcmSpeech {

    override val engineId: String = "piper"

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val sid = voiceId?.let { speakers[it] ?: it.toLongOrNull() } ?: 0L
        val audio = text.split(Regex("(?<=[.!?;])\\s+")).filter { it.isNotBlank() }.mapNotNull { sentence ->
            val ipa = EspeakIpa.english(sentence) ?: return null
            val ids = ArrayList<Long>()
            val pad = map["_"].orEmpty()
            ids += map["^"].orEmpty(); ids += pad
            ipa.forEach { c -> map[c.toString()]?.let { ids += it; ids += pad } }
            ids += map["$"].orEmpty()
            if (ids.size < 4) null else render(ids.toLongArray(), sid, speed)
        }
        if (audio.isEmpty()) return null
        val out = FloatArray(audio.sumOf { it.size })
        var at = 0
        audio.forEach { it.copyInto(out, at); at += it.size }
        return SpeechMeshWire.Clip(out, sampleRate)
    }

    private fun render(ids: LongArray, sid: Long, speed: Float): FloatArray {
        val input = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong()))
        val lengths = OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1))
        val scales = OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(noise, length / speed.coerceIn(0.5f, 2f), noiseW)), longArrayOf(3))
        val speaker = OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(sid)), longArrayOf(1))
        try {
            val inputs = HashMap<String, OnnxTensor>()
            session.inputNames.forEach { name ->
                when (name) {
                    "input" -> inputs[name] = input
                    "input_lengths" -> inputs[name] = lengths
                    "scales" -> inputs[name] = scales
                    "sid" -> inputs[name] = speaker
                }
            }
            session.run(inputs).use { result -> return flatten(result[0].value) }
        } finally {
            input.close(); lengths.close(); scales.close(); speaker.close()
        }
    }

    private fun flatten(value: Any?): FloatArray = when (value) {
        is FloatArray -> value
        is Array<*> -> value.map { flatten(it) }.let { parts -> FloatArray(parts.sumOf { it.size }).also { out -> var at = 0; parts.forEach { it.copyInto(out, at); at += it.size } } }
        else -> FloatArray(0)
    }

    override fun release() { runCatching { session.close() } }

    companion object {
        private fun config(dir: File): JSONObject? =
            dir.walkTopDown().firstOrNull { it.name.endsWith(".onnx.json") }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

        /** The speakers of a downloaded multi-speaker voice, by name, or none for a single-speaker one. */
        fun speakers(dir: File): List<SpeechEngineCatalog.Voice> {
            val map = config(dir)?.optJSONObject("speaker_id_map") ?: return emptyList()
            return map.keys().asSequence().toList().sortedBy { map.optLong(it) }.take(200)
                .map { SpeechEngineCatalog.Voice(it, "Speaker $it") }
        }

        fun open(dir: File, threads: Int, lean: Boolean): PiperEngine? {
            val model = dir.walkTopDown().firstOrNull { it.name.endsWith(".onnx") } ?: return null
            val config = config(dir) ?: return null
            val idMap = config.optJSONObject("phoneme_id_map") ?: return null
            val map = idMap.keys().asSequence().associateWith { key ->
                val array = idMap.optJSONArray(key)
                if (array == null) emptyList() else (0 until array.length()).map { array.optLong(it) }
            }
            val inference = config.optJSONObject("inference") ?: JSONObject()
            val speakerMap = config.optJSONObject("speaker_id_map")?.let { o -> o.keys().asSequence().associateWith { o.optLong(it) } }.orEmpty()
            val environment = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads.coerceIn(1, 8))
                if (lean) { setCPUArenaAllocator(false); setMemoryPatternOptimization(false) }
            }
            return PiperEngine(
                environment.createSession(model.absolutePath, options), environment, map,
                config.optJSONObject("audio")?.optInt("sample_rate", 22_050) ?: 22_050,
                inference.optDouble("noise_scale", 0.667).toFloat(),
                inference.optDouble("length_scale", 1.0).toFloat(),
                inference.optDouble("noise_w", 0.8).toFloat(),
                speakerMap,
            )
        }
    }
}
