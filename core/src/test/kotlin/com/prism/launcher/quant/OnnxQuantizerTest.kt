package com.prism.launcher.quant

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ONNX rewrite edits a binary format that has no runtime here to check it, so these tests build
 * a real ModelProto by hand, quantise it, and read the result back.
 *
 * The hand-built encoder is deliberately independent of the quantiser's own writer: a shared
 * encoder would let a bug that cancels itself out pass.
 */
class OnnxQuantizerTest {

    @Test
    fun `quantises matmul weights and keeps the tensor name wired up`() {
        val dir = tempDir()
        val weights = FloatArray(4096) { index -> (index % 19) / 19f - 0.5f }
        val source = File(dir, "tiny.onnx")
        source.writeBytes(
            model(
                nodes = listOf(node("MatMul", listOf("x", "w"), listOf("y"))),
                initializers = listOf(tensor("w", longArrayOf(64, 64), weights)),
            )
        )
        assertTrue(OnnxQuantizer.isOnnxFile(source), "the hand-built model must be detected as ONNX")

        val destination = File(dir, "tiny-I8.onnx")
        val error = OnnxQuantizer.quantize(source, destination, threads = 2)
        assertNull(error, "quantise failed: $error")

        assertTrue(destination.length() < source.length(), "int8 weights must be smaller than float")
        assertTrue(OnnxQuantizer.isOnnxFile(destination), "the result must still be an ONNX model")

        val graph = Msg(destination.readBytes()).sub(7)!!
        val initializers = graph.all(5).map { Msg(it.payload!!) }
        val names = initializers.mapNotNull { it.first(8)?.text }

        assertFalse("w" in names, "the float initializer must be gone")
        assertTrue("w__int8" in names)
        assertTrue("w__scale" in names)
        assertTrue("w__zp" in names)

        val packed = initializers.first { it.first(8)?.text == "w__int8" }
        assertEquals(4096, packed.first(9)?.payload?.size, "int8 payload must be one byte per weight")

        val scale = initializers.first { it.first(8)?.text == "w__scale" }
        assertEquals(4, scale.first(9)?.payload?.size, "a per-tensor scale is one float")

        // Every consumer still points at "w", so the graph itself needs no edits.
        val nodes = graph.all(1).map { Msg(it.payload!!) }
        val dequant = nodes.firstOrNull { it.first(4)?.text == "DequantizeLinear" }
        assertNotNull(dequant, "a DequantizeLinear node must have been added")
        assertEquals("w", dequant.first(2)?.text, "the dequantiser must produce the original name")
        assertTrue(nodes.any { it.first(4)?.text == "MatMul" }, "the original node must survive")

        // Topological order: the dequantisers depend only on initializers, so first is always valid.
        assertEquals("DequantizeLinear", nodes.first().first(4)?.text)
    }

    @Test
    fun `leaves a float tensor alone when it is used as a shape`() {
        val dir = tempDir()
        val shape = FloatArray(4096) { it.toFloat() }
        val weights = FloatArray(4096) { index -> (index % 23) / 23f - 0.5f }
        val source = File(dir, "shape.onnx")
        source.writeBytes(
            model(
                nodes = listOf(
                    node("MatMul", listOf("x", "w"), listOf("h")),
                    node("Reshape", listOf("h", "shape"), listOf("y")),
                ),
                initializers = listOf(
                    tensor("w", longArrayOf(64, 64), weights),
                    tensor("shape", longArrayOf(4096), shape),
                ),
            )
        )

        val destination = File(dir, "shape-I8.onnx")
        assertNull(OnnxQuantizer.quantize(source, destination, threads = 2))

        val graph = Msg(destination.readBytes()).sub(7)!!
        val names = graph.all(5).mapNotNull { Msg(it.payload!!).first(8)?.text }
        assertTrue("shape" in names, "a shape operand must stay a float initializer")
        assertFalse("shape__int8" in names)
        // The weight is rewired; the shape tensor is not, which is the whole point of the rule.
        val dequantised = graph.all(1)
            .map { Msg(it.payload!!) }
            .filter { it.first(4)?.text == "DequantizeLinear" }
            .mapNotNull { it.first(2)?.text }
        assertTrue("w" in dequantised, "the MatMul weight must be rewired")
        assertFalse("shape" in dequantised, "a shape operand must not be dequantised")
    }

    @Test
    fun `does not claim a gguf or an arbitrary file is onnx`() {
        val dir = tempDir()
        val gguf = File(dir, "model.gguf").apply { writeBytes("GGUF\\u0000\\u0000\\u0000\\u0000".toByteArray()) }
        assertFalse(OnnxQuantizer.isOnnxFile(gguf))

        val noise = File(dir, "noise.bin").apply { writeBytes(ByteArray(256) { (it * 31).toByte() }) }
        assertFalse(OnnxQuantizer.isOnnxFile(noise))
    }

    private fun tempDir(): File =
        File(System.getProperty("java.io.tmpdir"), "prism-onnx-${System.nanoTime()}").apply { mkdirs() }

    // ── A hand-written ModelProto, small enough to verify by eye ─────────────

    private fun model(nodes: List<ByteArray>, initializers: List<ByteArray>): ByteArray {
        var graph = ByteArray(0)
        nodes.forEach { graph += len(1, it) }
        initializers.forEach { graph += len(5, it) }
        graph += len(11, string(1, "x"))
        graph += len(12, string(1, "y"))

        var out = ByteArray(0)
        out += vint(1, 8L)                 // ir_version
        out += len(7, graph)
        out += len(8, vint(2, 13L))        // opset_import.version = 13
        return out
    }

    private fun node(op: String, inputs: List<String>, outputs: List<String>): ByteArray {
        var out = ByteArray(0)
        inputs.forEach { out += string(1, it) }
        outputs.forEach { out += string(2, it) }
        out += string(4, op)
        return out
    }

    private fun tensor(name: String, dims: LongArray, values: FloatArray): ByteArray {
        var out = ByteArray(0)
        dims.forEach { out += vint(1, it) }
        out += vint(2, 1L)                 // TensorProto.FLOAT
        out += string(8, name)
        val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { buffer.putFloat(it) }
        out += len(9, buffer.array())      // raw_data
        return out
    }

    private fun vint(field: Int, value: Long): ByteArray =
        tag(field, 0) + varint(value)

    private fun string(field: Int, value: String): ByteArray =
        len(field, value.toByteArray(Charsets.UTF_8))

    private fun len(field: Int, payload: ByteArray): ByteArray =
        tag(field, 2) + varint(payload.size.toLong()) + payload

    private fun tag(field: Int, wire: Int): ByteArray = varint((field.toLong() shl 3) or wire.toLong())

    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var remaining = value
        while (true) {
            if (remaining and 0x7FL.inv() == 0L) {
                out.write(remaining.toInt())
                return out.toByteArray()
            }
            out.write(((remaining and 0x7F) or 0x80).toInt())
            remaining = remaining ushr 7
        }
    }

    private class Msg(bytes: ByteArray) {
        val fields: List<F> = read(bytes)

        fun all(number: Int): List<F> = fields.filter { it.number == number }
        fun first(number: Int): F? = fields.firstOrNull { it.number == number }
        fun sub(number: Int): Msg? = first(number)?.payload?.let { Msg(it) }

        private fun read(bytes: ByteArray): List<F> {
            val out = ArrayList<F>()
            var position = 0
            while (position < bytes.size) {
                val (rawTag, afterTag) = decode(bytes, position)
                position = afterTag
                val number = (rawTag ushr 3).toInt()
                when ((rawTag and 7L).toInt()) {
                    0 -> {
                        val (value, next) = decode(bytes, position)
                        out += F(number, null, value)
                        position = next
                    }
                    2 -> {
                        val (length, next) = decode(bytes, position)
                        val end = next + length.toInt()
                        out += F(number, bytes.copyOfRange(next, end), 0L)
                        position = end
                    }
                    1 -> {
                        out += F(number, bytes.copyOfRange(position, position + 8), 0L)
                        position += 8
                    }
                    5 -> {
                        out += F(number, bytes.copyOfRange(position, position + 4), 0L)
                        position += 4
                    }
                    else -> throw IllegalArgumentException("unsupported wire type")
                }
            }
            return out
        }

        private fun decode(bytes: ByteArray, start: Int): Pair<Long, Int> {
            var result = 0L
            var shift = 0
            var position = start
            while (true) {
                val byte = bytes[position++].toInt() and 0xFF
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return result to position
                shift += 7
            }
        }
    }

    private class F(val number: Int, val payload: ByteArray?, val value: Long) {
        val text: String? get() = payload?.toString(Charsets.UTF_8)
    }
}
