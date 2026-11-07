package com.prism.launcher.music

import ai.onnxruntime.OrtSession
import com.prism.launcher.speech.engines.HfTokenizer
import com.prism.launcher.speech.engines.OrtKit
import com.prism.launcher.speech.engines.UnigramTokenizer
import java.io.File
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * The sampler the Stable Audio family is distilled for: rectified flow, eight "ping-pong" steps on a
 * schedule spaced evenly in log-SNR (Stability AI's `LogSNRShift` with rate 0), each step predicting
 * the clean latent and re-noising it to the next level.
 *
 * Continuation is built in: frames whose clean value is known (the end of the previous window of a
 * long song) are written into each step's prediction, so the new frames grow out of them.
 */
internal object PingPong {

    /** t from 1 to 0 over [steps], spaced evenly in log-SNR between [anchor] and [end]. */
    fun schedule(steps: Int, anchor: Double, end: Double = 2.0): FloatArray = FloatArray(steps + 1) { i ->
        val t = 1.0 - i.toDouble() / steps
        when {
            i == 0 -> 1f
            i == steps -> 0f
            else -> (1.0 / (1.0 + exp(end - t * (end - anchor)))).toFloat()
        }
    }

    /**
     * Samples a latent of [size] floats. [velocity] is the model at (x, t); [known] and [keep] (one
     * flag per frame of [frames]) pin the frames whose clean value is given.
     */
    fun sample(
        size: Int, frames: Int, steps: Int, anchor: Double, seed: Long,
        known: FloatArray? = null, keep: BooleanArray? = null,
        shouldContinue: () -> Boolean = { true }, onStep: (Int) -> Unit = {},
        velocity: (x: FloatArray, t: Float) -> FloatArray,
    ): FloatArray {
        val random = java.util.Random(seed)
        val schedule = schedule(steps, anchor)
        val x = FloatArray(size) { random.nextGaussian().toFloat() }
        val channels = size / frames
        for (i in 0 until steps) {
            if (!shouldContinue()) throw MusicCancelled()
            val t = schedule[i]
            val next = schedule[i + 1]
            val v = com.prism.core.ThermalPacer.step { velocity(x, t) }
            for (k in 0 until size) {
                var denoised = x[k] - t * v[k]
                if (keep != null && known != null && keep[k % frames]) denoised = known[k]
                x[k] = if (next == 0f) denoised else (1 - next) * denoised + next * random.nextGaussian().toFloat()
            }
            onStep(i + 1)
        }
        check(channels > 0)
        return x
    }
}

class MusicCancelled : RuntimeException("Cancelled")

/**
 * One window of a latent-diffusion music model: [frames] latent frames of [channels] each, decoded to
 * stereo audio at 44.1 kHz.
 */
internal interface LatentWindowModel : AutoCloseable {
    val channels: Int
    /** Latent frames per second of audio. */
    val frameRate: Double
    /** The longest window the model takes, in seconds of audio (its own maximum, or a working size). */
    val windowSeconds: Float
    /** Frames to sample for [seconds] of audio (the model may add headroom). */
    fun framesFor(seconds: Float): Int
    /**
     * The clean latent for [prompt] over [frames], continuing from [known]/[keep] when given.
     * [seconds] is the length the model is TOLD the piece has: a window that is not the last is told
     * the music carries on past it, or it composes an ending at its edge.
     */
    fun sample(prompt: String, seconds: Float, frames: Int, seed: Long, known: FloatArray?, keep: BooleanArray?,
               shouldContinue: () -> Boolean, onStep: (Int, Int) -> Unit): FloatArray
    /** Stereo audio, channel-planar: left [0, n), right [n, 2n). */
    fun decode(latent: FloatArray, frames: Int): FloatArray
}

/**
 * A long piece from a window model, window by window: each window after the first re-generates the
 * last [CONTEXT] seconds of the one before as fixed frames and continues from them, and the two are
 * cross-faded over [FADE] seconds, so a five-minute piece is one piece rather than a row of clips.
 * Audio is handed to [sink] as soon as each window is decoded -- which is what lets the page play a
 * song while the rest of it is still being made.
 */
internal object WindowedComposer {
    private const val CONTEXT = 6f
    private const val FADE = 0.35f
    const val RATE = 44_100

    fun compose(
        model: LatentWindowModel, prompt: String, seconds: Float, seed: Long,
        sink: (FloatArray) -> Unit, progress: (Float, String) -> Unit, shouldContinue: () -> Boolean,
        firstWindow: Float = 20f,
    ): Long {
        val total = seconds.coerceAtLeast(1f)
        var produced = 0f
        var window = 0
        var prevLatent: FloatArray? = null
        var prevFrames = 0
        var prevEnd = 0
        var heldBack: FloatArray? = null // interleaved stereo, the fade region not yet emitted
        var written = 0L
        val planned = 1 + ceil(((total - minOf(total, firstWindow, model.windowSeconds)) / (model.windowSeconds - CONTEXT).coerceAtLeast(1f)).toDouble()).toInt()
        while (produced < total - 0.01f) {
            if (!shouldContinue()) throw MusicCancelled()
            val context = if (prevLatent == null) 0f else CONTEXT
            val budget = (if (window == 0) minOf(firstWindow, model.windowSeconds) else model.windowSeconds) - context
            val fresh = minOf(budget, total - produced)
            val windowSeconds = context + fresh
            val frames = model.framesFor(windowSeconds)
            var known: FloatArray? = null
            var keep: BooleanArray? = null
            val contextFrames = (context * model.frameRate).roundToInt()
            if (prevLatent != null && contextFrames > 0) {
                known = FloatArray(model.channels * frames)
                keep = BooleanArray(frames)
                val from = (prevEnd - contextFrames).coerceAtLeast(0)
                for (c in 0 until model.channels) for (f in 0 until contextFrames) {
                    known[c * frames + f] = prevLatent[c * prevFrames + from + f]
                }
                for (f in 0 until contextFrames) keep[f] = true
            }
            val label = if (planned > 1) "Composing part ${window + 1} of $planned" else "Composing"
            val ending = produced + fresh >= total - 0.01f
            val told = if (ending) windowSeconds else windowSeconds + 60f
            val latent = model.sample(prompt, told, frames, seed + window * 7919L, known, keep, shouldContinue) { step, steps ->
                progress(((window + step.toFloat() / steps * 0.9f) / planned).coerceIn(0f, 0.99f), "$label · step $step of $steps")
            }
            progress(((window + 0.92f) / planned).coerceIn(0f, 0.99f), "$label · decoding")
            val planar = model.decode(latent, frames)
            val n = planar.size / 2
            val start = (context * RATE).roundToInt().coerceAtMost(n)
            val end = minOf(n, ((context + fresh) * RATE).roundToInt())
            val last = produced + fresh >= total - 0.01f
            val fade = if (last) 0 else (FADE * RATE).roundToInt().coerceAtMost((end - start) / 2)
            // The new part, interleaved; its start fades in over what was held back from the window before.
            val newPart = FloatArray((end - start) * 2)
            for (i in 0 until end - start) {
                newPart[i * 2] = planar[start + i]
                newPart[i * 2 + 1] = planar[n + start + i]
            }
            heldBack?.let { tail ->
                val overlap = minOf(tail.size / 2, (start).coerceAtLeast(0))
                // The held-back tail matches the context's last [overlap] samples: blend it into them.
                val out = FloatArray(tail.size)
                for (i in 0 until tail.size / 2) {
                    val src = start - overlap + i
                    val w = (i + 1f) / (tail.size / 2 + 1f)
                    val l = if (src in 0 until n) planar[src] else tail[i * 2]
                    val r = if (src in 0 until n) planar[n + src] else tail[i * 2 + 1]
                    out[i * 2] = tail[i * 2] * (1 - w) + l * w
                    out[i * 2 + 1] = tail[i * 2 + 1] * (1 - w) + r * w
                }
                sink(out); written += out.size / 2
            }
            if (fade > 0 && newPart.size / 2 > fade) {
                val emit = newPart.copyOf(newPart.size - fade * 2)
                heldBack = newPart.copyOfRange(newPart.size - fade * 2, newPart.size)
                sink(emit); written += emit.size / 2
            } else {
                heldBack = null
                sink(newPart); written += newPart.size / 2
            }
            prevLatent = latent
            prevFrames = frames
            prevEnd = ((context + fresh) * model.frameRate).roundToInt().coerceAtMost(frames)
            // The held-back samples are re-made at the start of the next window's context, which ends
            // where this window's new audio ends; fading them into that copy hides the seam.
            produced += fresh
            window++
        }
        heldBack?.let { sink(it); written += it.size / 2 }
        progress(1f, "Done")
        return written
    }
}

// ── Stable Audio 3 (Small Music, Medium) ─────────────────────────────────

/**
 * Stability AI's Stable Audio 3 as ONNX: a T5Gemma text encoder, a duration embedder, the diffusion
 * transformer (256-channel latents, 4096 samples a frame) with an inpainting input, and the SAME
 * decoder. Each graph is opened for its stage and closed after it, so the largest thing in memory at
 * any moment is one graph.
 */
internal class StableAudio3(private val dir: File, private val threads: Int, private val lean: Boolean, override val windowSeconds: Float) : LatentWindowModel {
    override val channels = 256
    override val frameRate = RATE / 4096.0

    private val textFile = first("onnx/text_encoder_q4.onnx", "onnx/text_encoder.onnx", "encoder.onnx")
    private val ditFile = first("onnx/dit_q4.onnx", "onnx/dit.onnx", "dit.onnx", "dit_fp16mixed.onnx")
    private val decoderFile = first("onnx/decoder_q4.onnx", "onnx/decoder.onnx", "dec_dynamic_bf16.onnx", "dec_std.onnx")
    private val numberFile = listOf("onnx/number_conditioner.onnx", "number_conditioner.onnx").map { File(dir, it) }.firstOrNull { it.isFile }
    private val tokenizer by lazy { HfTokenizer.load(first("tokenizer/tokenizer.json", "tokenizer.json")) }
    private var dit: OrtSession? = null

    private fun first(vararg names: String): File = names.map { File(dir, it) }.firstOrNull { it.isFile }
        ?: error("Stable Audio 3 is missing ${names.first()}")

    override fun framesFor(seconds: Float): Int = (ceil((seconds + HEADROOM) * RATE / 8192.0) * 2).toInt()

    override fun sample(prompt: String, seconds: Float, frames: Int, seed: Long, known: FloatArray?, keep: BooleanArray?,
                        shouldContinue: () -> Boolean, onStep: (Int, Int) -> Unit): FloatArray {
        val session = dit ?: OrtKit.session(ditFile, threads, lean).also { dit = it }
        // TWO EXPORTS: Small's DiT takes the conditioning already assembled (cross-attention and global
        // embeddings, a padding mask); Medium's has the conditioner baked in and takes the T5Gemma
        // output, its mask and the seconds directly.
        val baked = "t5_hidden" in session.inputNames
        val local = FloatArray(257 * frames)
        if (known != null && keep != null) {
            for (c in 0 until 256) for (f in 0 until frames) if (keep[f]) local[c * frames + f] = known[c * frames + f]
            for (f in 0 until frames) if (keep[f]) local[256 * frames + f] = 1f
        }
        val fixed = HashMap<String, ai.onnxruntime.OnnxTensor>()
        fixed["local_add_cond"] = OrtKit.floats(local, 1, 257, frames.toLong())
        if (baked) {
            val (hidden, mask) = encode(prompt)
            fixed["t5_hidden"] = OrtKit.floats(hidden, 1, TEXT_TOKENS.toLong(), 768)
            fixed["t5_mask"] = OrtKit.floats(FloatArray(TEXT_TOKENS) { mask[it].toFloat() }, 1, TEXT_TOKENS.toLong())
            fixed["seconds_total"] = OrtKit.floats(floatArrayOf(seconds.coerceIn(0f, 384f)), 1)
        } else {
            val (cross, global) = condition(prompt, seconds)
            fixed["cross_attn_cond"] = OrtKit.floats(cross, 1, 257, 768)
            fixed["global_embed"] = OrtKit.floats(global, 1, 768)
            fixed["padding_mask"] = OrtKit.bools(BooleanArray(frames) { true }, 1, frames.toLong())
        }
        try {
            return PingPong.sample(256 * frames, frames, STEPS, -6.2, seed, known, keep, shouldContinue, { onStep(it, STEPS) }) { x, t ->
                OrtKit.floats(x, 1, 256, frames.toLong()).use { xT ->
                    OrtKit.floats(floatArrayOf(t), 1).use { tT ->
                        session.run(fixed + mapOf("x" to xT, "t" to tT)).use { OrtKit.read(it.get(0)) }
                    }
                }
            }
        } finally {
            fixed.values.forEach { it.close() }
            if (lean) { dit?.close(); dit = null }
        }
    }

    /** The prompt through T5Gemma (256 tokens, padded), and its mask. */
    private fun encode(prompt: String): Pair<FloatArray, LongArray> {
        val ids = tokenizer.encode(prompt).take(TEXT_TOKENS)
        val input = LongArray(TEXT_TOKENS) { if (it < ids.size) ids[it].toLong() else 0L }
        val mask = LongArray(TEXT_TOKENS) { if (it < ids.size) 1L else 0L }
        val hidden = OrtKit.session(textFile, threads, lean).use { s ->
            OrtKit.longs(input, 1, TEXT_TOKENS.toLong()).use { a ->
                OrtKit.longs(mask, 1, TEXT_TOKENS.toLong()).use { b ->
                    s.run(mapOf(s.inputNames.first { it.contains("ids") } to a, s.inputNames.first { it.contains("mask") } to b)).use { OrtKit.read(it.get(0)) }
                }
            }
        }
        return hidden to mask
    }

    /** Cross-attention conditioning (256 prompt tokens and the duration) and the global (the duration). */
    private fun condition(prompt: String, seconds: Float): Pair<FloatArray, FloatArray> {
        val hidden = encode(prompt).first
        val duration = seconds.coerceIn(0f, 384f)
        val embedding = numberFile?.let { f ->
            OrtKit.session(f, 1, lean).use { s ->
                OrtKit.floats(floatArrayOf(duration), 1).use { t -> s.run(mapOf(s.inputNames.first() to t)).use { OrtKit.read(it.get(0)) } }
            }
        } ?: error("Stable Audio 3 has no duration embedder")
        val cross = FloatArray(257 * 768)
        System.arraycopy(hidden, 0, cross, 0, 256 * 768)
        System.arraycopy(embedding, 0, cross, 256 * 768, 768)
        return cross to embedding.copyOf(768)
    }

    override fun decode(latent: FloatArray, frames: Int): FloatArray {
        if (!lean) { dit?.close(); dit = null }
        return OrtKit.session(decoderFile, threads, lean).use { s ->
            OrtKit.floats(latent, 1, 256, frames.toLong()).use { z ->
                s.run(mapOf(s.inputNames.first() to z)).use { r ->
                    val info = r.get(0).info as ai.onnxruntime.TensorInfo
                    val shape = info.shape
                    // Medium's decoder hands back 16-bit-scaled integers rather than floats.
                    val out = if (info.type == ai.onnxruntime.OnnxJavaType.INT32) {
                        val ints = (r.get(0) as ai.onnxruntime.OnnxTensor).intBuffer
                        FloatArray(ints.remaining()) { ints.get(it) / 32768f }
                    } else OrtKit.read(r.get(0))
                    // Medium's decoder is time-major ([1, T, 2]); the rest of the pipeline wants channel-planar.
                    if (shape.size == 3 && shape[2] == 2L && shape[1] != 2L) {
                        val n = out.size / 2
                        FloatArray(out.size) { i -> if (i < n) out[i * 2] else out[(i - n) * 2 + 1] }
                    } else out
                }
            }
        }
    }

    override fun close() { dit?.close(); dit = null }

    companion object {
        const val RATE = 44_100
        const val STEPS = 8
        const val TEXT_TOKENS = 256
        /** Stable Audio 3 renders six seconds past the requested length and trims them. */
        const val HEADROOM = 6f
    }
}

// ── Stable Audio Open Small ────────────────────────────────────────────

/**
 * Stability AI's Stable Audio Open Small (341M) as ONNX: T5 conditioners, a diffusion transformer
 * over a fixed 256-frame latent (64 channels, 2048 samples a frame -- 11.9 seconds), and the
 * autoencoder's decoder. The model mobile apps run on-device; long pieces are windows continued
 * from one another.
 */
internal class StableAudioOpenSmall(private val dir: File, private val threads: Int, private val lean: Boolean) : LatentWindowModel {
    override val channels = 64
    override val frameRate = RATE / 2048.0
    override val windowSeconds: Float = (FRAMES * 2048f / RATE) - 0.1f

    private val tokenizer by lazy { UnigramTokenizer.load(File(dir, "tokenizer.json")) }
    private var dit: OrtSession? = null

    override fun framesFor(seconds: Float): Int = FRAMES

    override fun sample(prompt: String, seconds: Float, frames: Int, seed: Long, known: FloatArray?, keep: BooleanArray?,
                        shouldContinue: () -> Boolean, onStep: (Int, Int) -> Unit): FloatArray {
        val ids = tokenizer.encode(prompt).take(TEXT_TOKENS)
        val input = LongArray(TEXT_TOKENS) { if (it < ids.size) ids[it].toLong() else 0L }
        val mask = LongArray(TEXT_TOKENS) { if (it < ids.size) 1L else 0L }
        val (cross, global) = OrtKit.session(File(dir, "cond.onnx"), threads, lean).use { s ->
            OrtKit.longs(input, 1, TEXT_TOKENS.toLong()).use { a ->
                OrtKit.longs(mask, 1, TEXT_TOKENS.toLong()).use { b ->
                    OrtKit.floats(floatArrayOf(seconds.coerceIn(0f, 11.9f)), 1).use { c ->
                        s.run(mapOf("input_ids" to a, "attention_mask" to b, "seconds_total" to c)).use { r ->
                            OrtKit.read(r.get("cross").get()) to OrtKit.read(r.get("global").get())
                        }
                    }
                }
            }
        }
        val session = dit ?: OrtKit.session(File(dir, "dit.onnx"), threads, lean).also { dit = it }
        val crossT = OrtKit.floats(cross, 1, 65, 768)
        val globalT = OrtKit.floats(global, 1, 768)
        try {
            return PingPong.sample(64 * FRAMES, FRAMES, STEPS, -6.0, seed, known, keep, shouldContinue, { onStep(it, STEPS) }) { x, t ->
                OrtKit.floats(x, 1, 64, FRAMES.toLong()).use { xT ->
                    OrtKit.floats(floatArrayOf(t), 1).use { tT ->
                        session.run(mapOf("x" to xT, "t" to tT, "cross" to crossT, "global" to globalT)).use { OrtKit.read(it.get(0)) }
                    }
                }
            }
        } finally {
            crossT.close(); globalT.close()
            if (lean) { dit?.close(); dit = null }
        }
    }

    override fun decode(latent: FloatArray, frames: Int): FloatArray {
        if (!lean) { dit?.close(); dit = null }
        return OrtKit.session(File(dir, "dec.onnx"), threads, lean).use { s ->
            OrtKit.floats(latent, 1, 64, frames.toLong()).use { z -> s.run(mapOf("z" to z)).use { OrtKit.read(it.get(0)) } }
        }
    }

    override fun close() { dit?.close(); dit = null }

    companion object {
        const val RATE = 44_100
        const val FRAMES = 256
        const val STEPS = 8
        const val TEXT_TOKENS = 64
    }
}
