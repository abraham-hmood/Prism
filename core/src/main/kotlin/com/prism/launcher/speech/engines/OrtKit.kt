package com.prism.launcher.speech.engines

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import kotlin.math.exp

/**
 * The ONNX Runtime plumbing every speech engine shares: sessions, tensors in the three element
 * types these graphs use (float32, float16 and int64), reading results back as floats, and a
 * KV-cached decoder for the language-model halves of Qwen3-TTS, CSM, Orpheus, Chatterbox, OuteTTS.
 */
object OrtKit {
    val env: OrtEnvironment get() = OrtEnvironment.getEnvironment()

    fun session(file: File, threads: Int, lean: Boolean = false): OrtSession {
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads.coerceIn(1, 8))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // Weight prepacking stays ON even when lean: on ARM it is what lets the 4-bit kernels run at
            // speed, and switching it off made Qwen3-TTS so slow a podcast line never finished.
            if (lean) { setCPUArenaAllocator(false); setMemoryPatternOptimization(false) }
        }
        return env.createSession(file.absolutePath, options)
    }

    fun longs(values: LongArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape)

    fun ints(values: IntArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(env, IntBuffer.wrap(values), shape)

    fun floats(values: FloatArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape)

    /** Float16 from floats: what the GenAI-builder graphs with half activations take. */
    fun halves(values: FloatArray, vararg shape: Long): OnnxTensor {
        val buffer = ByteBuffer.allocateDirect(values.size * 2).order(ByteOrder.nativeOrder())
        val shorts = buffer.asShortBuffer()
        for (v in values) shorts.put(toHalf(v))
        return OnnxTensor.createTensor(env, buffer, shape, OnnxJavaType.FLOAT16)
    }

    fun bools(values: BooleanArray, vararg shape: Long): OnnxTensor {
        val buffer = ByteBuffer.allocateDirect(values.size).order(ByteOrder.nativeOrder())
        values.forEach { buffer.put(if (it) 1 else 0) }
        buffer.rewind()
        return OnnxTensor.createTensor(env, buffer, shape, OnnxJavaType.BOOL)
    }

    /** A zero-length tensor of [type] -- the empty KV cache a decoder starts from. */
    fun empty(type: OnnxJavaType, vararg shape: Long): OnnxTensor = when (type) {
        OnnxJavaType.FLOAT16 -> OnnxTensor.createTensor(env, ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()), shape, OnnxJavaType.FLOAT16)
        else -> OnnxTensor.createTensor(env, FloatBuffer.allocate(0), shape)
    }

    /** A tensor of [type] (float32 or float16) from floats. */
    fun real(type: OnnxJavaType, values: FloatArray, vararg shape: Long): OnnxTensor =
        if (type == OnnxJavaType.FLOAT16) halves(values, *shape) else floats(values, *shape)

    /** Any float tensor (32 or 16 bit) as floats. */
    fun read(value: OnnxValue?): FloatArray {
        val tensor = value as? OnnxTensor ?: return FloatArray(0)
        return when (tensor.info.type) {
            OnnxJavaType.FLOAT16 -> {
                val shorts: ShortBuffer = tensor.shortBuffer
                FloatArray(shorts.remaining()) { fromHalf(shorts.get(it)) }
            }
            OnnxJavaType.FLOAT -> tensor.floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
            OnnxJavaType.INT64 -> tensor.longBuffer.let { b -> FloatArray(b.remaining()) { b.get(it).toFloat() } }
            else -> FloatArray(0)
        }
    }

    /** The last [width] values of [value] -- the final position's row of logits or hidden state. */
    fun lastRow(value: OnnxValue?, width: Int = -1): FloatArray {
        val all = read(value)
        val w = if (width > 0) width else (value as OnnxTensor).info.shape.last().toInt()
        return if (all.size <= w) all else all.copyOfRange(all.size - w, all.size)
    }

    fun longsOf(value: OnnxValue?): LongArray = (value as? OnnxTensor)?.longBuffer?.let { b -> LongArray(b.remaining()).also { b.get(it) } } ?: LongArray(0)

    fun tensorInfo(session: OrtSession, name: String): TensorInfo? = (session.inputInfo[name] as NodeInfo?)?.info as? TensorInfo

    // ── float16 ─────────────────────────────────────────────────────────

    fun toHalf(value: Float): Short {
        val bits = java.lang.Float.floatToRawIntBits(value)
        val sign = (bits ushr 16) and 0x8000
        var exponent = ((bits ushr 23) and 0xFF) - 127 + 15
        var mantissa = bits and 0x7FFFFF
        if (((bits ushr 23) and 0xFF) == 0xFF) return (sign or 0x7C00 or (if (mantissa != 0) 0x200 else 0)).toShort()
        if (exponent >= 0x1F) return (sign or 0x7C00).toShort()
        if (exponent <= 0) {
            if (exponent < -10) return sign.toShort()
            mantissa = mantissa or 0x800000
            val shift = 14 - exponent
            var half = mantissa ushr shift
            if ((mantissa ushr (shift - 1)) and 1 == 1) half += 1
            return (sign or half).toShort()
        }
        var half = sign or (exponent shl 10) or (mantissa ushr 13)
        if ((mantissa and 0x1000) != 0) half += 1
        return half.toShort()
    }

    fun fromHalf(value: Short): Float {
        val h = value.toInt() and 0xFFFF
        val sign = (h and 0x8000) shl 16
        val exponent = (h ushr 10) and 0x1F
        val mantissa = h and 0x3FF
        val bits = when {
            exponent == 0 && mantissa == 0 -> sign
            exponent == 0 -> {
                var e = -1
                var m = mantissa
                while (m and 0x400 == 0) { m = m shl 1; e-- }
                sign or ((e + 1 + 127 - 15) shl 23) or ((m and 0x3FF) shl 13)
            }
            exponent == 0x1F -> sign or 0x7F800000 or (mantissa shl 13)
            else -> sign or ((exponent - 15 + 127) shl 23) or (mantissa shl 13)
        }
        return java.lang.Float.intBitsToFloat(bits)
    }
}

/**
 * A decoder-only transformer with its KV cache: ONNX Runtime GenAI-builder graphs and Optimum
 * exports alike (`input_ids` or `inputs_embeds` in, `attention_mask`, `past_key_values.N.key/value`;
 * `logits`, optionally `hidden_states`, and `present.N.key/value` out). The cache's element type
 * and shape are read from the graph, so the same class runs float16 and float32 caches.
 */
class CachedDecoder(
    private val session: OrtSession,
    /** The head size, where the graph leaves it symbolic (GenAI's "kv_cache_dim"). */
    headDim: Int = -1,
) : AutoCloseable {

    private val pastNames = session.inputNames.filter { it.startsWith("past_key_values.") }
        .sortedWith(compareBy({ it.split('.')[1].toInt() }, { if (it.endsWith("key")) 0 else 1 }))
    private val presentNames = pastNames.map { it.replace("past_key_values.", "present.") }
    private val kvInfo = OrtKit.tensorInfo(session, pastNames.first())!!
    private val kvType = kvInfo.type
    private val kvHeads = kvInfo.shape[1]
    private val kvDim = kvInfo.shape[3].takeIf { it > 0 } ?: headDim.toLong()
    val usesEmbeds = "inputs_embeds" in session.inputNames
    private val embedType = if (usesEmbeds) OrtKit.tensorInfo(session, "inputs_embeds")!!.type else OnnxJavaType.FLOAT
    val width: Int = if (usesEmbeds) OrtKit.tensorInfo(session, "inputs_embeds")!!.shape[2].toInt() else 0
    private val hasPositions = "position_ids" in session.inputNames

    private var last: OrtSession.Result? = null
    var length = 0
        private set

    data class Step(val logits: FloatArray, val hidden: FloatArray?)

    /** Rows of embeddings (row after row, [width] each) through the model. */
    fun embeds(rows: FloatArray, readLogits: Boolean = true): Step {
        val n = rows.size / width
        val input = OrtKit.real(embedType, rows, 1, n.toLong(), width.toLong())
        return run(input, "inputs_embeds", n, readLogits)
    }

    fun ids(tokens: LongArray, readLogits: Boolean = true): Step =
        run(OrtKit.longs(tokens, 1, tokens.size.toLong()), "input_ids", tokens.size, readLogits)

    private fun run(input: OnnxTensor, name: String, n: Int, readLogits: Boolean): Step {
        val mask = OrtKit.longs(LongArray(length + n) { 1L }, 1, (length + n).toLong())
        val positions = if (hasPositions) OrtKit.longs(LongArray(n) { (length + it).toLong() }, 1, n.toLong()) else null
        val empties = ArrayList<OnnxTensor>()
        val inputs = HashMap<String, ai.onnxruntime.OnnxTensorLike>()
        inputs[name] = input
        inputs["attention_mask"] = mask
        positions?.let { inputs["position_ids"] = it }
        val previous = last
        pastNames.forEachIndexed { i, past ->
            inputs[past] = if (previous == null) OrtKit.empty(kvType, 1, kvHeads, 0, kvDim).also { empties += it }
            else previous.get(presentNames[i]).get() as OnnxTensor
        }
        try {
            val started = System.currentTimeMillis()
            val result = session.run(inputs)
            // Each token is a full sweep of the weights; resting after it in proportion to the heat is
            // what keeps a long generation running at a temperature the phone can hold.
            com.prism.core.ThermalPacer.pace(System.currentTimeMillis() - started)
            last = result
            previous?.close()
            length += n
            val logits = if (readLogits) OrtKit.lastRow(result.get("logits").get()) else FloatArray(0)
            val hidden = result.get("hidden_states").orElse(null)?.let { OrtKit.lastRow(it) }
            return Step(logits, hidden)
        } finally {
            input.close(); mask.close(); positions?.close(); empties.forEach { it.close() }
        }
    }

    fun reset() { last?.close(); last = null; length = 0 }
    override fun close() = reset()
}

/** Token sampling as the reference implementations do it. */
object Sampling {
    private val random = java.util.Random()

    /** Hugging Face's repetition penalty: positive logits divided, negative multiplied. */
    fun penalize(logits: FloatArray, seen: Collection<Int>, penalty: Float) {
        if (penalty == 1f) return
        for (t in seen.toSet()) if (t in logits.indices) logits[t] = if (logits[t] > 0) logits[t] / penalty else logits[t] * penalty
    }

    fun argmax(logits: FloatArray, from: Int = 0, until: Int = logits.size): Int {
        var best = from
        for (i in from until until) if (logits[i] > logits[best]) best = i
        return best - from
    }

    /** Indices of the [k] largest finite values of logits[from, until), largest first, relative to [from]. */
    fun top(logits: FloatArray, k: Int, from: Int = 0, until: Int = logits.size): IntArray {
        val order = IntArray(minOf(k, until - from)) { -1 }
        var count = 0
        for (i in from until until) {
            val v = logits[i]
            if (v == Float.NEGATIVE_INFINITY || v.isNaN()) continue
            if (count == order.size && v <= logits[from + order[count - 1]]) continue
            var at = if (count == order.size) count - 1 else count
            while (at > 0 && logits[from + order[at - 1]] < v) { order[at] = order[at - 1]; at-- }
            order[at] = i - from
            if (count < order.size) count++
        }
        return order.copyOf(count)
    }

    /**
     * Temperature, then top-k, top-p and min-p over logits[from, until); returns the index relative
     * to [from]. Zero or negative [k] means no top-k; [p] of 1 no nucleus; [minP] of 0 none.
     */
    fun sample(logits: FloatArray, temperature: Float, k: Int = 0, p: Float = 1f, minP: Float = 0f, from: Int = 0, until: Int = logits.size): Int {
        val candidates = top(logits, if (k > 0) k else minOf(until - from, 512), from, until)
        if (candidates.isEmpty()) return 0
        if (temperature <= 0f) return candidates[0]
        val max = logits[from + candidates[0]] / temperature
        var weights = DoubleArray(candidates.size) { exp((logits[from + candidates[it]] / temperature - max).toDouble()) }
        var keep = candidates.size
        if (minP > 0f) keep = weights.indexOfFirst { it < minP }.let { if (it < 0) keep else maxOf(1, it) }
        if (p < 1f) {
            val total = weights.take(keep).sum()
            var cumulative = 0.0
            for (i in 0 until keep) { cumulative += weights[i] / total; if (cumulative >= p) { keep = i + 1; break } }
        }
        weights = weights.copyOf(keep)
        var u = random.nextDouble() * weights.sum()
        for (i in 0 until keep) { u -= weights[i]; if (u < 0) return candidates[i] }
        return candidates[keep - 1]
    }

    fun gaussian(): Float = random.nextGaussian().toFloat()
}
