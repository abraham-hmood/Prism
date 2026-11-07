package com.prism.core

import com.prism.launcher.music.MusicGen
import com.prism.launcher.music.StableAudio3
import com.prism.launcher.music.StableAudioOpenSmall
import com.prism.launcher.music.WindowedComposer
import com.prism.launcher.speech.engines.HfTokenizer
import com.prism.launcher.speech.engines.OrtKit
import com.prism.launcher.speech.engines.UnigramTokenizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Runs each music engine from model folders under PRISM_MUSIC_MODELS (sa3small, saosmall, musicgen)
 * and writes WAVs to PRISM_MUSIC_OUT. Research probe: reads only those folders; skipped without them.
 * PRISM_MUSIC_ONLY picks one engine; PRISM_MUSIC_SECONDS sets the length.
 */
class MusicEnginesProbeTest {
    private val root = System.getenv("PRISM_MUSIC_MODELS")?.let(::File)?.takeIf { it.isDirectory }
    private val out = System.getenv("PRISM_MUSIC_OUT")?.let(::File)
    private val only = System.getenv("PRISM_MUSIC_ONLY")
    private val seconds = System.getenv("PRISM_MUSIC_SECONDS")?.toFloatOrNull() ?: 10f
    private val prompt = System.getenv("PRISM_MUSIC_PROMPT") ?: "Upbeat funk groove with slap bass, crisp drums and bright brass stabs, 110 BPM"

    @Test
    fun tokenizers() {
        val r = root ?: return
        if (only != null && only != "tok") return
        val gemma = HfTokenizer.load(File(r, "sa3small/tokenizer/tokenizer.json"))
        println("GEMMA " + gemma.encode(prompt).joinToString(","))
        println("GEMMA2 " + gemma.encode("Lo-fi hip hop, rainy café, 80 BPM — mellow piano ü").joinToString(","))
        val t5 = UnigramTokenizer.load(File(r, "musicgen/tokenizer.json"))
        println("T5 " + t5.encode(prompt).joinToString(","))
        println("T5b " + t5.encode("Lo-fi hip hop, rainy café, 80 BPM — mellow piano ü").joinToString(","))
    }

    @Test
    fun sa3Conditioning() {
        val r = root ?: return
        if (only != null && only != "sa3cond") return
        val dir = File(r, "sa3small")
        val tok = HfTokenizer.load(File(dir, "tokenizer/tokenizer.json"))
        val ids = tok.encode(prompt)
        val input = LongArray(256) { if (it < ids.size) ids[it].toLong() else 0 }
        val mask = LongArray(256) { if (it < ids.size) 1 else 0 }
        val hidden = OrtKit.session(File(dir, "onnx/text_encoder_q4.onnx"), 4).use { s ->
            OrtKit.longs(input, 1, 256).use { a -> OrtKit.longs(mask, 1, 256).use { b ->
                s.run(mapOf("input_ids" to a, "attention_mask" to b)).use { OrtKit.read(it.get(0)) } } }
        }
        fun row(i: Int) = hidden.copyOfRange(i * 768, i * 768 + 768)
        val p1 = row(ids.size + 2); val p2 = row(200)
        println("PAD rows identical? maxdiff=" + p1.indices.maxOf { abs(p1[it] - p2[it]) } + " norm=" + sqrt(p1.sumOf { (it * it).toDouble() }))
        println("TOKEN row norm=" + sqrt(row(1).sumOf { (it * it).toDouble() }))
        val number = File(dir, "onnx/number_conditioner.onnx")
        for (v in listOf(10f, 10f / 384f)) {
            val e = OrtKit.session(number, 1).use { s -> OrtKit.floats(floatArrayOf(v), 1).use { t -> s.run(mapOf("seconds" to t)).use { OrtKit.read(it.get(0)) } } }
            println("NUM($v) first=" + e.take(4))
        }
    }

    @Test
    fun compose() {
        val r = root ?: return
        val o = out ?: return
        o.mkdirs()
        val runs = (only?.split(',') ?: listOf("sa3small", "saosmall", "musicgen")).filter { File(r, it).isDirectory }
        for (name in runs) {
            val dir = File(r, name)
            val started = System.currentTimeMillis()
            val pcm = ArrayList<FloatArray>()
            val progress: (Float, String) -> Unit = { f, s -> println("  $name ${(f * 100).toInt()}% $s  t=${(System.currentTimeMillis() - started) / 1000}s") }
            // The engine from what the folder holds.
            val (rate, channels) = when {
                File(dir, "cond.onnx").isFile ->StableAudioOpenSmall(dir, 8, false).use { m -> WindowedComposer.compose(m, prompt, seconds, 42L, { pcm += it }, progress, { true }) }.let { 44_100 to 2 }
                File(dir, "config.json").isFile && !File(dir, "onnx/dit_q4.onnx").isFile -> MusicGen(dir, 8, false).use { m -> m.compose(prompt, seconds, 42L, { pcm += it }, progress, { true }); 32_000 to m.channels }
                else -> StableAudio3(dir, 8, false, 47f).use { m -> WindowedComposer.compose(m, prompt, seconds, 42L, { pcm += it }, progress, { true }) }.let { 44_100 to 2 }
            }
            val all = FloatArray(pcm.sumOf { it.size }).also { a -> var at = 0; pcm.forEach { it.copyInto(a, at); at += it.size } }
            val secs = all.size / channels / rate.toFloat()
            val rms = sqrt(all.sumOf { (it * it).toDouble() } / all.size.coerceAtLeast(1))
            val nan = all.count { it.isNaN() }
            // Zero-crossing rate and loudness over time: noise has a very high ZCR and a flat envelope.
            val zcr = (1 until all.size).count { (all[it - 1] >= 0) != (all[it] >= 0) } / all.size.toFloat()
            val env = (0 until 10).map { k -> val a = all.size * k / 10; val b = all.size * (k + 1) / 10; sqrt((a until b).sumOf { (all[it] * all[it]).toDouble() } / (b - a).coerceAtLeast(1)) }
            println("RESULT $name: ${"%.1f".format(secs)} s of audio in ${(System.currentTimeMillis() - started) / 1000} s, rms=${"%.3f".format(rms)} peak=${all.maxOfOrNull { abs(it) }} nan=$nan zcr=${"%.3f".format(zcr)} env=${env.joinToString(",") { "%.2f".format(it) }}")
            writeWav(File(o, "$name.wav"), all, rate, channels)
        }
    }

    private fun writeWav(file: File, samples: FloatArray, rate: Int, channels: Int) {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { data.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + samples.size * 2); h.put("WAVEfmt ".toByteArray()); h.putInt(16); h.putShort(1)
        h.putShort(channels.toShort()); h.putInt(rate); h.putInt(rate * channels * 2); h.putShort((channels * 2).toShort()); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(samples.size * 2)
        file.writeBytes(h.array() + data.array())
    }
}
