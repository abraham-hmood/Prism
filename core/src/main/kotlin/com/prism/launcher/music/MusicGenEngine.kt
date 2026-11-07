package com.prism.launcher.music

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import com.prism.core.json.JSONObject
import com.prism.launcher.speech.engines.OrtKit
import com.prism.launcher.speech.engines.UnigramTokenizer
import java.io.File
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Meta's MusicGen as Hugging Face's ONNX export runs it: a T5 text encoder, a decoder that predicts
 * four EnCodec codebooks at once (each delayed one step behind the last -- the "delay pattern"), and
 * the EnCodec decoder (32 kHz mono, 50 frames a second).
 *
 * Classifier-free guidance at 3, as MusicGen ships: every step runs the prompt and an empty prompt
 * side by side and pushes the prompt's prediction away from the empty one's. Sampling is top-k 250.
 * A song longer than one 30-second window continues from the last few seconds of codes of the one
 * before, fed back as the decoder's own past -- MusicGen's audio-prompt continuation.
 */
internal class MusicGen(private val dir: File, private val threads: Int, private val lean: Boolean) : AutoCloseable {

    private val config = JSONObject(File(dir, "config.json").readText())
    private val layers = config.getJSONObject("decoder").optInt("num_hidden_layers", 24)
    private val heads = config.getJSONObject("decoder").optInt("num_attention_heads", 16)
    private val headDim = config.getJSONObject("decoder").optInt("hidden_size", 1024) / heads
    private val books = config.getJSONObject("decoder").optInt("num_codebooks", 4)
    private val pad = config.getJSONObject("decoder").optInt("pad_token_id", 2048).toLong()
    /** 2 for the stereo builds: their codebooks alternate left and right, and each pair shares a delay. */
    val channels = config.getJSONObject("decoder").optInt("audio_channels", 1)
    private fun delay(k: Int) = if (channels == 2) k / 2 else k
    private val maxDelay = delay(books - 1)
    private val tokenizer by lazy { UnigramTokenizer.load(File(dir, "tokenizer.json")) }

    private fun graph(vararg names: String): File = names.map { File(dir, it) }.firstOrNull { it.isFile }
        ?: error("MusicGen is missing ${names.first()}")

    /** [seconds] of music, window by window, streamed to [sink] as 32 kHz mono. */
    fun compose(prompt: String, seconds: Float, seed: Long, sink: (FloatArray) -> Unit,
                progress: (Float, String) -> Unit, shouldContinue: () -> Boolean): Long {
        val hidden = encode(prompt)
        val total = (seconds * FRAME_RATE).roundToInt().coerceAtLeast(FRAME_RATE)
        val random = java.util.Random(seed)
        var codes = Array(books) { IntArray(0) }
        var made = 0
        var written = 0L
        var held: FloatArray? = null
        val windows = 1 + maxOf(0, total - WINDOW + CONTEXT - 1) / (WINDOW - CONTEXT)
        var window = 0
        while (made < total) {
            if (!shouldContinue()) throw MusicCancelled()
            val prefix = if (window == 0) 0 else CONTEXT
            val fresh = minOf(WINDOW - prefix, total - made)
            val start = Array(books) { k -> codes[k].copyOfRange(codes[k].size - prefix, codes[k].size) }
            val window0 = window
            val generated = decodeWindow(hidden, start, fresh, random, shouldContinue) { done ->
                progress(((window0 + done.toFloat() / fresh * 0.92f) / windows).coerceIn(0f, 0.99f),
                    (if (windows > 1) "Composing part ${window0 + 1} of $windows" else "Composing") + " · ${done * 100 / fresh}%")
            }
            progress(((window + 0.94f) / windows).coerceIn(0f, 0.99f), "Decoding audio")
            val audio = audio(generated)
            // The prefix's audio is the previous window's tail again: skip it, fading over its last bit.
            val skip = (prefix * SAMPLE_RATE / FRAME_RATE * channels).coerceAtMost(audio.size)
            val fade = (0.25f * SAMPLE_RATE).toInt() * channels
            val part = audio.copyOfRange(skip, audio.size)
            held?.let { tail ->
                val n = minOf(tail.size, skip)
                val out = FloatArray(n)
                for (i in 0 until n) { val w = (i + 1f) / (n + 1f); out[i] = tail[tail.size - n + i] * (1 - w) + audio[skip - n + i] * w }
                sink(out); written += out.size / channels
            }
            val last = made + fresh >= total
            if (!last && part.size > fade) {
                sink(part.copyOf(part.size - fade)); written += (part.size - fade) / channels
                held = part.copyOfRange(part.size - fade, part.size)
            } else { sink(part); written += part.size / channels; held = null }
            codes = Array(books) { k -> codes[k] + generated[k].copyOfRange(prefix, generated[k].size) }
            made += fresh
            window++
        }
        progress(1f, "Done")
        return written
    }

    /** The prompt through T5: [1, L, 768]. */
    private fun encode(prompt: String): Pair<FloatArray, Int> {
        val ids = tokenizer.encode(prompt).map { it.toLong() }.toLongArray()
        val hidden = OrtKit.session(graph("onnx/text_encoder_quantized.onnx", "onnx/text_encoder.onnx", "text_encoder.onnx"), threads, lean).use { s ->
            OrtKit.longs(ids, 1, ids.size.toLong()).use { a ->
                OrtKit.longs(LongArray(ids.size) { 1 }, 1, ids.size.toLong()).use { m ->
                    s.run(mapOf("input_ids" to a, "attention_mask" to m)).use { OrtKit.read(it.get(0)) }
                }
            }
        }
        return hidden to ids.size
    }

    /**
     * Codes for [prefix] frames already known plus [fresh] new ones, per codebook. The delay pattern:
     * at step s codebook k emits frame s - k (padding before its first frame).
     */
    private fun decodeWindow(encoded: Pair<FloatArray, Int>, prefix: Array<IntArray>, fresh: Int, random: java.util.Random,
                             shouldContinue: () -> Boolean, onFrame: (Int) -> Unit): Array<IntArray> {
        val (hidden, length) = encoded
        val known = prefix[0].size
        val frames = known + fresh
        val out = Array(books) { IntArray(frames) }
        for (k in 0 until books) prefix[k].copyInto(out[k])
        // ONE GRAPH OR TWO: Hugging Face's merged decoder switches on use_cache_branch; the older split
        // export has a first-pass graph and a with-past graph for every step after it.
        val merged = listOf("onnx/decoder_model_merged_quantized.onnx", "onnx/decoder_model_merged.onnx", "decoder_model_merged.onnx").map { File(dir, it) }.firstOrNull { it.isFile }
        val session = OrtKit.session(merged ?: graph("onnx/decoder_model.onnx", "decoder_model.onnx"), threads, lean)
        var withPast: OrtSession? = null
        val width = hidden.size / length
        // Conditional and unconditional side by side: the prompt's encoding and zeros.
        val encoderStates = FloatArray(2 * length * width).also { System.arraycopy(hidden, 0, it, 0, hidden.size) }
        val encoderMask = LongArray(2 * length) { if (it < length) 1 else 0 }
        val statesT = OrtKit.floats(encoderStates, 2, length.toLong(), width.toLong())
        val maskT = OrtKit.longs(encoderMask, 2, length.toLong())
        var past: Map<String, OnnxTensor> = if (merged != null) emptyPast() else emptyMap()
        var result: OrtSession.Result? = null
        var first: OrtSession.Result? = null
        fun inputToken(step: Int, k: Int): Long {
            // The decoder's input at step s is what it emitted at s - 1; step 0 is the start token.
            if (step == 0) return pad
            val f = step - 1 - delay(k)
            return if (f < 0) pad else out[k][f].toLong()
        }
        try {
            var step = 0
            // The known prefix goes in as one pass: steps 0..known.
            val firstLen = known + 1
            var ids = LongArray(2 * books * firstLen) { i -> val row = i / firstLen; inputToken(i % firstLen, row % books) }
            var len = firstLen
            // The most-delayed codebook's last frame is emitted at step frames - 1 + its delay.
            val lastStep = frames - 1 + maxDelay
            while (true) {
                if (!shouldContinue()) throw MusicCancelled()
                val idsT = OrtKit.longs(ids, (2 * books).toLong(), len.toLong())
                val cacheT = OrtKit.bools(booleanArrayOf(result != null), 1)
                val inputs = HashMap<String, ai.onnxruntime.OnnxTensorLike>()
                inputs["input_ids"] = idsT; inputs["encoder_hidden_states"] = statesT; inputs["encoder_attention_mask"] = maskT
                inputs["use_cache_branch"] = cacheT
                inputs.putAll(past)
                val graph = if (merged != null || result == null) session
                    else withPast ?: OrtKit.session(graph("onnx/decoder_with_past_model.onnx", "decoder_with_past_model.onnx"), threads, lean).also { withPast = it }
                val wanted = graph.inputNames
                val r = com.prism.core.ThermalPacer.step { graph.run(inputs.filterKeys { it in wanted }) }
                idsT.close(); cacheT.close()
                // The encoder's keys and values come out of the FIRST pass only: the cached branch of
                // this export returns empty placeholders for them, so the first result is kept open
                // for the whole window and only the decoder's cache moves on.
                if (first == null) { past.values.forEach { it.close() }; first = r } else if (result !== first) result?.close()
                result = r
                step += len
                val logits = OrtKit.read(r.get("logits").get())
                val vocab = logits.size / (2 * books * len)
                // Guided logits for each codebook at the last position, then a top-k draw.
                val next = LongArray(books)
                // The last position fed in was step - 1; its logits are what the model emits there.
                val emitStep = step - 1
                for (k in 0 until books) {
                    val frame = emitStep - delay(k)
                    val cond = (k * len + (len - 1)) * vocab
                    val uncond = ((books + k) * len + (len - 1)) * vocab
                    val guided = FloatArray(vocab) { v -> logits[uncond + v] + GUIDANCE * (logits[cond + v] - logits[uncond + v]) }
                    next[k] = when {
                        frame < 0 -> pad
                        frame < known -> out[k][frame].toLong()
                        frame < frames -> topK(guided, random).toLong().also { out[k][frame] = it.toInt() }
                        else -> pad
                    }
                }
                if (emitStep >= known) onFrame((emitStep - known).coerceIn(0, fresh))
                if (emitStep >= lastStep) break
                val encoderCache = first!!.filter { it.key.startsWith("present.") && it.key.contains(".encoder.") }
                val decoderCache = r.filter { it.key.startsWith("present.") && it.key.contains(".decoder.") }
                past = (encoderCache + decoderCache).associate { (name, value) ->
                    name.replace("present.", "past_key_values.") to (value as OnnxTensor)
                }
                ids = LongArray(2 * books) { i -> next[i % books] }
                len = 1
            }
        } finally {
            if (result !== first) result?.close()
            first?.close()
            statesT.close(); maskT.close()
            session.close()
            withPast?.close()
        }
        return out
    }

    private fun emptyPast(): Map<String, OnnxTensor> {
        val out = HashMap<String, OnnxTensor>()
        for (i in 0 until layers) for (part in listOf("decoder", "encoder")) for (kv in listOf("key", "value")) {
            out["past_key_values.$i.$part.$kv"] = OrtKit.floats(FloatArray(0), 2, heads.toLong(), 0, headDim.toLong())
        }
        return out
    }

    private fun topK(logits: FloatArray, random: java.util.Random): Int {
        val order = logits.indices.sortedByDescending { logits[it] }.take(TOP_K)
        val max = logits[order[0]]
        val weights = DoubleArray(order.size) { exp((logits[order[it]] - max).toDouble()) }
        var pick = random.nextDouble() * weights.sum()
        for (i in order.indices) { pick -= weights[i]; if (pick <= 0) return order[i] }
        return order.last()
    }

    /** EnCodec: four codebooks to 32 kHz mono; the stereo builds decode their even and odd codebooks as left and right. */
    private fun audio(codes: Array<IntArray>): FloatArray {
        val frames = codes[0].size
        return OrtKit.session(graph("onnx/encodec_decode.onnx", "encodec_decode.onnx"), threads, lean).use { s ->
            fun decode(group: List<IntArray>): FloatArray {
                val flat = LongArray(group.size * frames) { i -> group[i / frames][i % frames].toLong() }
                return OrtKit.longs(flat, 1, 1, group.size.toLong(), frames.toLong()).use { c -> s.run(mapOf("audio_codes" to c)).use { OrtKit.read(it.get(0)) } }
            }
            if (channels == 1) decode(codes.toList()) else {
                val left = decode(codes.filterIndexed { k, _ -> k % 2 == 0 })
                val right = decode(codes.filterIndexed { k, _ -> k % 2 == 1 })
                val n = minOf(left.size, right.size)
                FloatArray(n * 2) { i -> if (i % 2 == 0) left[i / 2] else right[i / 2] }
            }
        }
    }

    override fun close() {}

    companion object {
        const val SAMPLE_RATE = 32_000
        const val FRAME_RATE = 50
        const val WINDOW = 1500 // 30 s
        const val CONTEXT = 250 // 5 s
        const val TOP_K = 250
        const val GUIDANCE = 3f
    }
}
