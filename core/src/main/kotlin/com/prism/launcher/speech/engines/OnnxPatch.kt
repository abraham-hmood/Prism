package com.prism.launcher.speech.engines

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Makes GenAI-builder graphs exported for WebGPU run on ONNX Runtime's CPU.
 *
 * The builder fuses Qwen3's per-head Q/K RMS normalisation into GroupQueryAttention (its
 * `q_norm_weight`/`k_norm_weight` inputs), and ONNX Runtime implements that prologue only on CUDA
 * and WebGPU: on the CPU the first run fails. This rewrites the graph so each attention node gets
 * Q and K already normalised -- reshape to heads, SimplifiedLayerNormalization (RMS norm) with the
 * same weight and epsilon, reshape back -- which is exactly the computation the fused inputs stood
 * for. Only the graph file changes; its weights stay in the external data beside it.
 *
 * The ONNX protobuf is edited at the wire level, keeping every field it does not touch byte for byte,
 * so no protobuf library is needed and nothing else in the model can drift.
 */
object OnnxPatch {

    /** [model] made CPU-ready: the patched copy beside it (made once), or [model] when it needs nothing. */
    fun cpuReady(model: File): File {
        val patched = File(model.parentFile, model.nameWithoutExtension + ".cpu.onnx")
        if (patched.isFile && patched.lastModified() >= model.lastModified()) return patched
        val bytes = model.readBytes()
        val out = patch(bytes) ?: return model
        val part = File(patched.path + ".part")
        part.writeBytes(out)
        patched.delete()
        if (!part.renameTo(patched)) { part.copyTo(patched, overwrite = true); part.delete() }
        return patched
    }

    // ── Wire format ─────────────────────────────────────────────────────

    private class Field(val number: Int, val wire: Int, val bytes: ByteArray, val varint: Long = 0)

    private class Reader(val b: ByteArray, var at: Int = 0, val end: Int = b.size) {
        fun varint(): Long {
            var shift = 0; var result = 0L
            while (true) {
                val x = b[at++].toInt() and 0xFF
                result = result or ((x and 0x7F).toLong() shl shift)
                if (x and 0x80 == 0) return result
                shift += 7
            }
        }
        fun fields(): List<Field> {
            val out = ArrayList<Field>()
            while (at < end) {
                val key = varint()
                val number = (key ushr 3).toInt()
                when (val wire = (key and 7).toInt()) {
                    0 -> out += Field(number, 0, ByteArray(0), varint())
                    1 -> { out += Field(number, 1, b.copyOfRange(at, at + 8)); at += 8 }
                    2 -> { val n = varint().toInt(); out += Field(number, 2, b.copyOfRange(at, at + n)); at += n }
                    5 -> { out += Field(number, 5, b.copyOfRange(at, at + 4)); at += 4 }
                    else -> error("Unsupported wire type $wire")
                }
            }
            return out
        }
    }

    private class Writer {
        val out = ByteArrayOutputStream()
        fun varint(value: Long) {
            var v = value
            while (true) {
                if (v and 0x7FL.inv() == 0L) { out.write(v.toInt()); return }
                out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7
            }
        }
        fun field(f: Field) {
            varint((f.number.toLong() shl 3) or f.wire.toLong())
            when (f.wire) {
                0 -> varint(f.varint)
                2 -> { varint(f.bytes.size.toLong()); out.write(f.bytes) }
                else -> out.write(f.bytes)
            }
        }
        fun bytes(number: Int, value: ByteArray) = field(Field(number, 2, value))
        fun string(number: Int, value: String) = bytes(number, value.toByteArray(Charsets.UTF_8))
        fun int(number: Int, value: Long) = field(Field(number, 0, ByteArray(0), value))
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun encode(fields: List<Field>): ByteArray = Writer().apply { fields.forEach { field(it) } }.toByteArray()
    private fun str(f: Field) = String(f.bytes, Charsets.UTF_8)

    // ONNX field numbers.
    private const val MODEL_GRAPH = 7
    private const val GRAPH_NODE = 1
    private const val GRAPH_INITIALIZER = 5
    private const val NODE_INPUT = 1
    private const val NODE_OUTPUT = 2
    private const val NODE_NAME = 3
    private const val NODE_OP = 4
    private const val NODE_ATTRIBUTE = 5
    private const val NODE_DOMAIN = 7
    private const val ATTR_NAME = 1
    private const val ATTR_F = 2
    private const val ATTR_I = 3
    private const val ATTR_TYPE = 20

    private fun attribute(name: String, int: Long? = null, float: Float? = null): ByteArray = Writer().apply {
        string(ATTR_NAME, name)
        if (float != null) { field(Field(ATTR_F, 5, java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(float).array())); int(ATTR_TYPE, 1) }
        if (int != null) { int(ATTR_I, int); int(ATTR_TYPE, 2) }
    }.toByteArray()

    private fun node(op: String, name: String, inputs: List<String>, outputs: List<String>, attributes: List<ByteArray> = emptyList()): ByteArray = Writer().apply {
        inputs.forEach { string(NODE_INPUT, it) }
        outputs.forEach { string(NODE_OUTPUT, it) }
        string(NODE_NAME, name)
        string(NODE_OP, op)
        attributes.forEach { bytes(NODE_ATTRIBUTE, it) }
    }.toByteArray()

    /** An int64 initializer (TensorProto: dims 1, data_type 2 = INT64 (7), int64_data 7, name 8). */
    private fun int64s(name: String, values: LongArray): ByteArray = Writer().apply {
        int(1, values.size.toLong())
        int(2, 7)
        values.forEach { int(7, it) }
        string(8, name)
    }.toByteArray()

    /** The patched model, or null when it has no attention node with fused Q/K normalisation. */
    fun patch(model: ByteArray): ByteArray? {
        val top = Reader(model).fields()
        val graphField = top.firstOrNull { it.number == MODEL_GRAPH } ?: return null
        val graph = Reader(graphField.bytes).fields()
        var changed = false
        val newGraph = ArrayList<Field>()
        for (g in graph) {
            if (g.number != GRAPH_NODE) { newGraph += g; continue }
            val fields = Reader(g.bytes).fields()
            val op = fields.firstOrNull { it.number == NODE_OP }?.let(::str)
            val inputs = fields.filter { it.number == NODE_INPUT }.map(::str)
            if (op != "GroupQueryAttention" || inputs.size < 16 || inputs[14].isEmpty() || inputs[15].isEmpty()) { newGraph += g; continue }
            val name = fields.firstOrNull { it.number == NODE_NAME }?.let(::str) ?: "gqa"
            val attrs = fields.filter { it.number == NODE_ATTRIBUTE }
            var epsilon = 1e-6f
            val keptAttrs = attrs.filter { a ->
                val af = Reader(a.bytes).fields()
                val an = af.firstOrNull { it.number == ATTR_NAME }?.let(::str)
                if (an == "qk_norm_epsilon") {
                    af.firstOrNull { it.number == ATTR_F }?.let { epsilon = java.nio.ByteBuffer.wrap(it.bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).float }
                    false
                } else true
            }
            val normed = ArrayList<String>()
            for ((which, input, weight) in listOf(Triple("q", inputs[0], inputs[14]), Triple("k", inputs[1], inputs[15]))) {
                val heads = "$name/${which}_heads"
                val norm = "$name/${which}_norm"
                val flat = "$name/${which}_normed"
                newGraph += Field(GRAPH_NODE, 2, node("Reshape", "$heads/Reshape", listOf(input, "prism_shape_heads"), listOf(heads)))
                newGraph += Field(GRAPH_NODE, 2, node("SimplifiedLayerNormalization", "$norm/RMS", listOf(heads, weight), listOf(norm),
                    listOf(attribute("axis", int = -1), attribute("epsilon", float = epsilon), attribute("stash_type", int = 1))))
                newGraph += Field(GRAPH_NODE, 2, node("Reshape", "$flat/Reshape", listOf(norm, "prism_shape_flat"), listOf(flat)))
                normed += flat
            }
            val newInputs = (listOf(normed[0], normed[1]) + inputs.subList(2, 14)).dropLastWhile { it.isEmpty() }
            val rebuilt = Writer()
            newInputs.forEach { rebuilt.string(NODE_INPUT, it) }
            fields.filter { it.number != NODE_INPUT && it.number != NODE_ATTRIBUTE }.forEach { rebuilt.field(it) }
            keptAttrs.forEach { rebuilt.field(it) }
            newGraph += Field(GRAPH_NODE, 2, rebuilt.toByteArray())
            changed = true
        }
        if (!changed) return null
        newGraph += Field(GRAPH_INITIALIZER, 2, int64s("prism_shape_heads", longArrayOf(0, 0, -1, 128)))
        newGraph += Field(GRAPH_INITIALIZER, 2, int64s("prism_shape_flat", longArrayOf(0, 0, -1)))
        val newTop = top.map { if (it.number == MODEL_GRAPH) Field(MODEL_GRAPH, 2, encode(newGraph)) else it }
        return encode(newTop)
    }
}
