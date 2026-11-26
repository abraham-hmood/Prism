package com.prism.launcher.quant

import com.prism.core.PrismPlatform
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * INT8 weight quantisation for ONNX graphs, in Kotlin.
 *
 * ## Why this exists at all
 *
 * Prism computes in three containers: GGUF (llama.cpp's quantiser), safetensors (a block quantiser
 * written in Kotlin) and ONNX (nothing -- which is what kept every face, music and speech model out
 * of the quant section, because they are all ONNX exports).
 *
 * ## Why not the usual answer
 *
 * The normal way to quantise ONNX is `onnxruntime.quantization.quantize_dynamic` in Python. Prism
 * does ship a Python runtime, but it is 3.8 and its package repository holds no `onnx` or
 * `onnxruntime` wheel: both are large C++ builds with no Android cp38 artifacts. Shelling out to a
 * tool that cannot be installed is not a feature.
 *
 * ## What it does instead
 *
 * A **weight-only** int8 rewrite, at the protobuf level. For every float weight tensor that is only
 * ever used as the weight input of Conv / ConvTranspose / MatMul / Gemm:
 *
 *  - the float payload becomes int8 (`round(v / scale)`, clamped to ±127), a quarter of the bytes;
 *  - two tiny initializers carry the per-tensor scale and a zero point of 0;
 *  - a `DequantizeLinear` node is added, and its output takes back the ORIGINAL tensor name, so
 *    every consumer is rewired without touching a single node.
 *
 * The graph stays type-correct -- consumers still receive float -- and the arithmetic is exact
 * modulo the ±1/254 rounding the clamp implies. Dequantising costs a pass over the weights at run
 * time, so this buys **size**, not speed; that is the honest trade for doing it on the device.
 *
 * ## Why only weight slots
 *
 * Shape and index tensors (Reshape's target shape, Gather's indices, Slice's bounds) are float
 * initializers too, and dequantising those would hand a graph a float where it needs integers. So a
 * tensor is only rewritten when EVERY use of it is the weight input of an op in [WEIGHT_SLOTS] -- the
 * conservative rule that keeps the rewrite provably safe instead of heuristically likely.
 *
 * ## Protobuf handling
 *
 * The ONNX schema is parsed into a list of raw fields rather than into copies of every message
 * class: fields this does not understand are carried through byte-for-byte, so a model's metadata,
 * training info and any newer schema field survive the rewrite untouched.
 */
/**
 * The row text every level below Q8_0 shares.
 *
 * A file-level constant rather than a companion member: enum entries are constructed before a
 * companion object is initialised, so a companion `const` there is not readable from a constructor
 * argument.
 */
private const val CARRIER =
    "ONNX has no sub-byte weight type, so the values are quantised but still stored one byte each. "

object OnnxQuantizer {

    private const val TAG = "Prism/quant/onnx"

    /**
     * The levels this quantiser offers.
     *
     * One, because ONNX has one interoperable weight-only form: int8 with a float scale. Offering
     * "4-bit" here would be a lie -- an ONNX runtime has no kernel for it.
     */
    enum class Level(
        val label: String,
        val fileSuffix: String,
        val bitsPerWeight: Double,
        val note: String,
        /** The largest magnitude a stored weight may carry. */
        val peak: Int,
    ) {
        Q2_K("Q2_K", "Q2_K", 8.0, CARRIER + "Four levels per weight.", 1),
        Q3_K_S("Q3_K_S", "Q3_K_S", 8.0, CARRIER + "Eight levels per weight.", 3),
        Q4_0("Q4_0", "Q4_0", 8.0, CARRIER + "Sixteen levels per weight.", 7),
        Q4_K_S("Q4_K_S", "Q4_K_S", 8.0, CARRIER + "Sixteen levels per weight.", 7),
        Q4_K_M("Q4_K_M", "Q4_K_M", 8.0, CARRIER + "Sixteen levels per weight.", 7),
        Q5_K_M("Q5_K_M", "Q5_K_M", 8.0, CARRIER + "Thirty-two levels per weight.", 15),
        Q6_K("Q6_K", "Q6_K", 8.0, CARRIER + "Sixty-four levels per weight.", 31),
        Q8_0(
            "Q8_0", "Q8_0", 8.0,
            "Float weights become int8 with one scale each; the graph dequantises them on load.", 127,
        ),
        Binary("Binary", "Binary", 8.0, CARRIER + "{-scale, +scale} per weight.", 1),
        Ternary("Ternary", "Ternary", 8.0, CARRIER + "{-scale, 0, +scale} per weight.", 1),
        Quaternary("Quaternary", "Quaternary", 8.0, CARRIER + "Four levels per weight.", 2),
        Quinary("Quinary", "Quinary", 8.0, CARRIER + "Five levels per weight.", 2),
        ;
    }

    // TensorProto.data_type values this understands. Everything else is left alone.
    private const val DATA_TYPE_FLOAT = 1
    private const val DATA_TYPE_INT8 = 3

    /** A scale is meaningless for a tensor this small, and the two extra initializers would cost more. */
    private const val MIN_ELEMENTS = 4096L

    /**
     * Ceiling on the file this will attempt.
     *
     * The rewrite holds the source and the result in memory at once. Past about a gigabyte the
     * process is more likely to be killed than to finish, and a reported refusal is better than an
     * unexplained death during a run the user started.
     */
    private const val MAX_SOURCE_BYTES = 1_200L * 1024 * 1024

    /** Ops whose input 1 is a weight tensor, mapped to the index that may be rewritten. */
    private val WEIGHT_SLOTS = mapOf("Conv" to 1, "ConvTranspose" to 1, "MatMul" to 1, "Gemm" to 1)

    // ── Detection ───────────────────────────────────────────────────────────

    /**
     * True when [file] really is an ONNX model, by content.
     *
     * Content, not extension, for the reason the rest of the quantiser gives: an import keeps the
     * name it arrived with. An ONNX ModelProto starts with `ir_version` (field 1, varint) and has a
     * length-delimited `graph` (field 7), which together are not a shape any other container in
     * this app produces.
     */
    fun isOnnxFile(file: File): Boolean {
        return try {
            if (!file.isFile || file.length() < 16) return false
            val head = ByteArray(minOf(8192L, file.length()).toInt())
            file.inputStream().use { it.read(head) }
            val fields = Proto.parse(head, tolerant = true)
            fields.any { it.number == FIELD_IR_VERSION && it.wire == 0 } &&
                fields.any { it.number == FIELD_GRAPH && it.wire == 2 }
        } catch (t: Throwable) {
            false
        }
    }

    // ── Sizing ──────────────────────────────────────────────────────────────

    /**
     * Rough output size.
     *
     * Weights fall to a quarter, but only the ones this rewrites: names, graph structure, and every
     * tensor it chose to leave alone stay as they are. A third of the source is the estimate the
     * progress display expects -- deliberately a little high, so it never claims to be finished.
     */
    fun estimateOutputBytes(source: File, level: Level): Long =
        (source.length() * 0.34).toLong().coerceAtLeast(1024L)

    // ── Quantising ──────────────────────────────────────────────────────────

    /**
     * Rewrites [source] into [destination]. Blocking.
     *
     * @return null on success, or a message describing why nothing was written.
     */
    fun quantize(
        source: File,
        destination: File,
        threads: Int,
        level: Level = Level.Q8_0,
        onLayer: (QuantProgress) -> Unit = {},
    ): String? {
        if (source.length() > MAX_SOURCE_BYTES) {
            val mb = MAX_SOURCE_BYTES / (1024 * 1024)
            return "${source.name} is larger than $mb MB, too big to quantise in memory on this device"
        }
        return try {
            rewrite(source, destination, level, onLayer)
        } catch (t: OutOfMemoryError) {
            runCatching { destination.delete() }
            "Ran out of memory quantising ${source.name}; the model was left as it was"
        } catch (t: Throwable) {
            runCatching { destination.delete() }
            PrismPlatform.log.error(TAG, "Could not quantise ${source.name}", t)
            "Could not read ${source.name} as an ONNX graph: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun rewrite(
        source: File,
        destination: File,
        level: Level,
        onLayer: (QuantProgress) -> Unit,
    ): String? {
        val model = Proto.parse(source.readBytes())

        val graphIndex = model.indexOfFirst { it.number == FIELD_GRAPH && it.wire == FIELD_TYPE_LEN }
        if (graphIndex < 0) return "${source.name} is not an ONNX model: it has no graph"

        // DequantizeLinear is opset 10. Below that the node would be rejected by any runtime, so
        // the rewrite is refused rather than producing a file that will not load.
        val opset = model
            .filter { it.number == FIELD_OPSET_IMPORT && it.wire == FIELD_TYPE_LEN }
            .mapNotNull { Proto.parse(it.data!!).firstVarint(FIELD_OPSET_VERSION)?.toInt() }
            .maxOrNull()
        if (opset != null && opset < 10) {
            return "This model targets ONNX opset $opset; int8 weight quantisation needs 10 or newer"
        }

        val graph = Proto.parse(model[graphIndex].data!!)

        // EXTERNAL WEIGHTS ARE NOT REWRITTEN HERE. The sidecar data is referenced relative to the
        // graph's own file name, and the staging output has a different name -- so rewriting the
        // graph alone would produce a model pointing at a `.data` file that does not exist beside
        // it. Refusing is better than writing a graph that cannot load.
        val externalWeights = graph.any { field ->
            field.number == FIELD_GRAPH_INITIALIZER && field.wire == FIELD_TYPE_LEN &&
                Proto.parse(field.data!!).any { it.number == FIELD_TENSOR_EXTERNAL_DATA }
        }
        if (externalWeights) {
            return "This ONNX model keeps its weights in a .data file, which cannot be rewritten in place"
        }

        val graphInputs = graph
            .filter { it.number == FIELD_GRAPH_INPUT && it.wire == FIELD_TYPE_LEN }
            .mapNotNull { Proto.parse(it.data!!).firstText(FIELD_VALUE_NAME) }
            .toSet()

        // Which node consumes which value, and in what position.
        val uses = HashMap<String, MutableList<Use>>()
        for (field in graph) {
            if (field.number != FIELD_GRAPH_NODE || field.wire != FIELD_TYPE_LEN) continue
            val node = Proto.parse(field.data!!)
            val op = node.firstText(FIELD_NODE_OP_TYPE).orEmpty()
            var index = 0
            for (input in node) {
                if (input.number != FIELD_NODE_INPUT) continue
                val name = input.text.orEmpty()
                if (name.isNotEmpty()) uses.getOrPut(name) { ArrayList() }.add(Use(op, index))
                index++
            }
        }

        val kept = ArrayList<Proto.Field>()
        val added = ArrayList<Proto.Field>()
        val dequantisers = ArrayList<Proto.Field>()
        var rewritten = 0

        // A LAYER IS ONE INITIALIZER. The count is taken before the rewrite so a skipped tensor
        // still advances the position -- the row means "where in the file", not "how many were
        // changed", and a skipped tensor is still a layer this run looked at.
        val layerCount = graph.count { it.number == FIELD_GRAPH_INITIALIZER && it.wire == FIELD_TYPE_LEN }
        var layer = 0
        for (field in graph) {
            if (field.number != FIELD_GRAPH_INITIALIZER || field.wire != FIELD_TYPE_LEN) continue
            val tensor = Proto.parse(field.data!!)
            val keep = field
            val name = tensor.firstText(FIELD_TENSOR_NAME).orEmpty()
            val index = ++layer
            onLayer(QuantProgress(index, layerCount, name, 0))
            try {
                if (name.isEmpty() || name in graphInputs) {
                    kept += keep
                    continue
                }
                // Data living in a side file (.data) cannot be rewritten without moving that too.
                if (tensor.any { it.number == FIELD_TENSOR_EXTERNAL_DATA }) {
                    kept += keep
                    continue
                }
                if ((tensor.firstVarint(FIELD_TENSOR_DATA_LOCATION) ?: 0L) != 0L) {
                    kept += keep
                    continue
                }
                if ((tensor.firstVarint(FIELD_TENSOR_DATA_TYPE) ?: 0L).toInt() != DATA_TYPE_FLOAT) {
                    kept += keep
                    continue
                }

                // ONLY WEIGHT SLOTS. A float initializer that also serves as a shape or an index has
                // to stay float, and one of those is enough to disqualify the whole tensor.
                val consumers = uses[name]
                if (consumers.isNullOrEmpty() ||
                    consumers.any { use -> WEIGHT_SLOTS[use.op] != use.index }
                ) {
                    kept += keep
                    continue
                }

                val dims = tensor.dims()
                val count = dims.fold(1L) { total, dim -> if (dim <= 0L) total else total * dim }
                if (count < MIN_ELEMENTS || count > 64_000_000L) {
                    kept += keep
                    continue
                }
                val floats = tensor.floats(count)
                if (floats == null) {
                    kept += keep
                    continue
                }

                var maxAbs = 0f
                for (value in floats) {
                    val magnitude = abs(value)
                    if (magnitude > maxAbs) maxAbs = magnitude
                }
                // An all-zero tensor has no scale to derive and no bytes worth saving.
                if (maxAbs <= 0f) {
                    kept += keep
                    continue
                }

                val peak = level.peak
                val scale = maxAbs / peak
                val packed = ByteArray(floats.size)
                for (i in floats.indices) {
                    packed[i] = (floats[i] / scale).roundToInt().coerceIn(-peak, peak).toByte()
                }

                added += tensorField("${name}__int8", DATA_TYPE_INT8, dims, packed)
                added += tensorField("${name}__scale", DATA_TYPE_FLOAT, LongArray(0), floatsOf(scale))
                added += tensorField("${name}__zp", DATA_TYPE_INT8, LongArray(0), byteArrayOf(0))
                dequantisers += dequantNode(name)
                rewritten++
            } finally {
                onLayer(QuantProgress(index, layerCount, name, 100))
            }
        }

        if (rewritten == 0) {
            return "No weight tensors in ${source.name} could be quantised in place"
        }

        // Rebuilt in order, with the dequantisers ahead of the first node: they depend only on
        // initializers, so that placement is always a valid topological order.
        val rebuilt = ArrayList<Proto.Field>(graph.size + dequantisers.size + added.size)
        var inserted = false
        for (field in graph) {
            when (field.number) {
                FIELD_GRAPH_INITIALIZER -> Unit
                FIELD_GRAPH_NODE -> {
                    if (!inserted) {
                        rebuilt += dequantisers
                        inserted = true
                    }
                    rebuilt += field
                }
                else -> rebuilt += field
            }
        }
        if (!inserted) rebuilt += dequantisers
        rebuilt += kept
        rebuilt += added

        val output = model.toMutableList()
        output[graphIndex] = Proto.lenField(FIELD_GRAPH, Proto.encode(rebuilt))

        destination.parentFile?.mkdirs()
        destination.writeBytes(Proto.encode(output))

        PrismPlatform.log.info(
            TAG,
            "Quantised ${rewritten} weight tensor(s) of ${source.name} to int8 " +
                "(${source.length() / (1024 * 1024)} MB -> ${destination.length() / (1024 * 1024)} MB)",
        )
        return null
    }

    private data class Use(val op: String, val index: Int)

    // ── Building the rewritten pieces ───────────────────────────────────────

    private fun tensorField(name: String, dataType: Int, dims: LongArray, raw: ByteArray): Proto.Field {
        val fields = ArrayList<Proto.Field>()
        // Unpacked repeated int64: valid for every consumer and simpler than a packed header.
        for (dim in dims) fields += Proto.varintField(FIELD_TENSOR_DIMS, dim)
        fields += Proto.varintField(FIELD_TENSOR_DATA_TYPE, dataType.toLong())
        fields += Proto.stringField(FIELD_TENSOR_NAME, name)
        fields += Proto.lenField(FIELD_TENSOR_RAW_DATA, raw)
        return Proto.lenField(FIELD_GRAPH_INITIALIZER, Proto.encode(fields))
    }

    private fun dequantNode(sourceName: String): Proto.Field {
        val fields = ArrayList<Proto.Field>()
        fields += Proto.stringField(FIELD_NODE_INPUT, "${sourceName}__int8")
        fields += Proto.stringField(FIELD_NODE_INPUT, "${sourceName}__scale")
        fields += Proto.stringField(FIELD_NODE_INPUT, "${sourceName}__zp")
        // THE ORIGINAL NAME, deliberately: every existing consumer keeps pointing at it, which is
        // what makes the rewrite a two-field edit per tensor rather than a graph traversal.
        fields += Proto.stringField(FIELD_NODE_OUTPUT, sourceName)
        fields += Proto.stringField(FIELD_NODE_NAME, "${sourceName}__dequantised")
        fields += Proto.stringField(FIELD_NODE_OP_TYPE, "DequantizeLinear")
        return Proto.lenField(FIELD_GRAPH_NODE, Proto.encode(fields))
    }

    private fun floatsOf(value: Float): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array()

    // ── TensorProto helpers ─────────────────────────────────────────────────

    private fun List<Proto.Field>.dims(): LongArray {
        val out = ArrayList<Long>()
        for (field in this) {
            if (field.number != FIELD_TENSOR_DIMS) continue
            when (field.wire) {
                FIELD_TYPE_VARINT -> out += field.varint
                // Packed (the proto3 default): raw varints with no tags of their own.
                FIELD_TYPE_LEN -> for (value in packedVarints(field.data!!)) out += value
            }
        }
        return out.toLongArray()
    }

    private fun List<Proto.Field>.floats(count: Long): FloatArray? {
        val raw = firstOrNull { it.number == FIELD_TENSOR_RAW_DATA && it.wire == FIELD_TYPE_LEN }?.data
        if (raw != null) {
            if (raw.size.toLong() != count * 4L) return null
            val buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(count.toInt()) { buffer.float }
        }
        val out = ArrayList<Float>()
        for (field in this) {
            if (field.number != FIELD_TENSOR_FLOAT_DATA) continue
            when (field.wire) {
                FIELD_TYPE_FIXED32 -> out += Float.fromBits(littleEndianInt(field.data!!))
                FIELD_TYPE_LEN -> {
                    val buffer = ByteBuffer.wrap(field.data!!).order(ByteOrder.LITTLE_ENDIAN)
                    while (buffer.remaining() >= 4) out += buffer.float
                }
            }
        }
        return if (out.size.toLong() == count) out.toFloatArray() else null
    }

    private fun List<Proto.Field>.firstVarint(number: Int): Long? =
        firstOrNull { it.number == number && it.wire == FIELD_TYPE_VARINT }?.varint

    private fun List<Proto.Field>.firstText(number: Int): String? =
        firstOrNull { it.number == number && it.wire == FIELD_TYPE_LEN }?.text

    private fun littleEndianInt(bytes: ByteArray): Int =
        (bytes[0].toInt() and 0xFF) or
            ((bytes[1].toInt() and 0xFF) shl 8) or
            ((bytes[2].toInt() and 0xFF) shl 16) or
            ((bytes[3].toInt() and 0xFF) shl 24)

    private fun packedVarints(bytes: ByteArray): LongArray {
        val out = ArrayList<Long>()
        var position = 0
        while (position < bytes.size) {
            val (value, next) = readVarint(bytes, position)
            out += value
            position = next
        }
        return out.toLongArray()
    }

    // ── A minimal protobuf reader/writer ────────────────────────────────────

    /**
     * ONNX is protobuf, and this is the whole of protobuf that ONNX needs here.
     *
     * Fields are kept as (number, wire type, payload) rather than decoded into message classes so
     * that anything this file does not understand -- metadata, training info, a field added by a
     * newer ONNX release -- is written back exactly as it arrived.
     */
    private object Proto {

        class Field(val number: Int, val wire: Int, val varint: Long, val data: ByteArray?) {
            val text: String? get() = data?.toString(Charsets.UTF_8)
        }

        fun varintField(number: Int, value: Long) = Field(number, FIELD_TYPE_VARINT, value, null)
        fun lenField(number: Int, payload: ByteArray) = Field(number, FIELD_TYPE_LEN, 0L, payload)
        fun stringField(number: Int, value: String) = lenField(number, value.toByteArray(Charsets.UTF_8))

        /**
         * @param tolerant stops at the first thing it cannot read instead of throwing. Used for the
         *   content check, which is handed a fragment of the file rather than the whole of it.
         */
        fun parse(bytes: ByteArray, tolerant: Boolean = false): List<Field> {
            val out = ArrayList<Field>()
            var position = 0
            while (position < bytes.size) {
                val tag: Long
                val afterTag: Int
                try {
                    val read = readVarint(bytes, position)
                    tag = read.first
                    afterTag = read.second
                } catch (t: Throwable) {
                    if (tolerant) break
                    throw IllegalArgumentException("truncated field tag")
                }
                val number = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                if (number <= 0) {
                    if (tolerant) break
                    throw IllegalArgumentException("invalid field number")
                }
                position = afterTag
                try {
                    when (wire) {
                        FIELD_TYPE_VARINT -> {
                            val read = readVarint(bytes, position)
                            out += Field(number, wire, read.first, null)
                            position = read.second
                        }
                        FIELD_TYPE_FIXED64 -> {
                            out += Field(number, wire, 0L, bytes.copyOfRange(position, position + 8))
                            position += 8
                        }
                        FIELD_TYPE_LEN -> {
                            val read = readVarint(bytes, position)
                            val length = read.first
                            position = read.second
                            if (length < 0 || length > bytes.size - position) {
                                if (tolerant) {
                                    // THE PROBE IS A PREFIX. A real model's graph is megabytes, so
                                    // it always overruns these 8 KB -- but the field's NUMBER is
                                    // what detection needs, and dropping it here reported every
                                    // model larger than the probe as "not ONNX".
                                    out += Field(number, wire, 0L, bytes.copyOfRange(position, bytes.size))
                                    return out
                                }
                                throw IllegalArgumentException("truncated length-delimited field")
                            }
                            val end = position + length.toInt()
                            out += Field(number, wire, 0L, bytes.copyOfRange(position, end))
                            position = end
                        }
                        FIELD_TYPE_FIXED32 -> {
                            out += Field(number, wire, 0L, bytes.copyOfRange(position, position + 4))
                            position += 4
                        }
                        else -> {
                            if (tolerant) return out
                            throw IllegalArgumentException("unsupported wire type $wire")
                        }
                    }
                } catch (t: IndexOutOfBoundsException) {
                    if (tolerant) break
                    throw IllegalArgumentException("truncated field", t)
                }
            }
            return out
        }

        fun encode(fields: List<Field>): ByteArray {
            val out = ByteArrayOutputStream()
            for (field in fields) {
                writeVarint(out, (field.number.toLong() shl 3) or field.wire.toLong())
                when (field.wire) {
                    FIELD_TYPE_VARINT -> writeVarint(out, field.varint)
                    FIELD_TYPE_FIXED64, FIELD_TYPE_FIXED32 -> out.write(field.data!!)
                    FIELD_TYPE_LEN -> {
                        val payload = field.data!!
                        writeVarint(out, payload.size.toLong())
                        out.write(payload)
                    }
                }
            }
            return out.toByteArray()
        }
    }

    // ── Wire-format constants ───────────────────────────────────────────────

    private const val FIELD_TYPE_VARINT = 0
    private const val FIELD_TYPE_FIXED64 = 1
    private const val FIELD_TYPE_LEN = 2
    private const val FIELD_TYPE_FIXED32 = 5

    // ModelProto
    private const val FIELD_IR_VERSION = 1
    private const val FIELD_GRAPH = 7
    private const val FIELD_OPSET_IMPORT = 8
    private const val FIELD_OPSET_VERSION = 2

    // GraphProto
    private const val FIELD_GRAPH_NODE = 1
    private const val FIELD_GRAPH_INITIALIZER = 5
    private const val FIELD_GRAPH_INPUT = 11

    // ValueInfoProto
    private const val FIELD_VALUE_NAME = 1

    // NodeProto
    private const val FIELD_NODE_INPUT = 1
    private const val FIELD_NODE_OUTPUT = 2
    private const val FIELD_NODE_NAME = 3
    private const val FIELD_NODE_OP_TYPE = 4

    // TensorProto
    private const val FIELD_TENSOR_DIMS = 1
    private const val FIELD_TENSOR_DATA_TYPE = 2
    private const val FIELD_TENSOR_FLOAT_DATA = 4
    private const val FIELD_TENSOR_NAME = 8
    private const val FIELD_TENSOR_RAW_DATA = 9
    private const val FIELD_TENSOR_EXTERNAL_DATA = 13
    private const val FIELD_TENSOR_DATA_LOCATION = 14
}

// ── Varint primitives ───────────────────────────────────────────────────────

/** @return the value and the position just past it. */
private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
    var result = 0L
    var shift = 0
    var position = start
    while (true) {
        if (position >= bytes.size) throw IndexOutOfBoundsException("truncated varint")
        val byte = bytes[position++].toInt() and 0xFF
        result = result or ((byte and 0x7F).toLong() shl shift)
        if (byte and 0x80 == 0) return result to position
        shift += 7
        if (shift > 63) throw IllegalArgumentException("varint longer than 64 bits")
    }
}

private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
    var remaining = value
    while (true) {
        if (remaining and 0x7FL.inv() == 0L) {
            out.write(remaining.toInt())
            return
        }
        out.write(((remaining and 0x7F) or 0x80).toInt())
        remaining = remaining ushr 7
    }
}
