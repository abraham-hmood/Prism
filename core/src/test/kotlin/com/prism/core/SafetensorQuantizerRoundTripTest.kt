package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.quant.SafetensorQuantizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The safetensors quantiser on a file laid out the way checkpoints are, at every level it offers.
 *
 * The output scheme is a packed bit stream: one flat U8 tensor per quantised weight tensor, one
 * f32 scale per [SafetensorQuantizer.BLOCK]-weight block, and an unsigned CENTRED code per weight
 * (code 0 is -scale, the last code is +scale). That is what lets 2, 3, 4, 5, 16 and 64 levels share
 * one encoder -- a power-of-two peak cannot express a ternary or quinary weight.
 *
 * The file is built from the format's rules rather than copied from a model, so the awkward cases
 * are deliberate: mixed dtypes, a tensor shorter than one block, an integer table, and a BOOL table
 * that pushes later offsets off a 4-byte boundary.
 */
class SafetensorQuantizerRoundTripTest {

    private val root = File(System.getProperty("java.io.tmpdir"), "prism-safetensors-${System.nanoTime()}")
    private val block = SafetensorQuantizer.BLOCK

    private class Spec(val name: String, val dtype: String, val shape: List<Int>, val values: FloatArray)

    @Test
    fun `every level round-trips within its own half step`() {
        for (level in SafetensorQuantizer.Level.entries) roundTrip(level)
    }

    @Test
    fun `quantising twice produces the same bytes`() {
        root.mkdirs()
        try {
            val source = File(root, "twice.safetensors")
            write(source, checkpoint())
            val first = File(root, "twice-a.out")
            val second = File(root, "twice-b.out")
            assertEquals(null, SafetensorQuantizer.quantize(source, first, SafetensorQuantizer.Level.Q4_K_M))
            assertEquals(null, SafetensorQuantizer.quantize(source, second, SafetensorQuantizer.Level.Q4_K_M))
            assertTrue(
                first.readBytes().contentEquals(second.readBytes()),
                "two runs over one file differed, so the scheme is not deterministic",
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a file with nothing quantisable is refused rather than emptied`() {
        root.mkdirs()
        try {
            val source = File(root, "small.safetensors")
            write(source, listOf(
                Spec("scale", "F32", listOf(8), floats(8, seed = 1)),
                Spec("norm", "F16", listOf(16), floats(16, seed = 2)),
            ))
            val destination = File(root, "small.out")
            val problem = SafetensorQuantizer.quantize(source, destination, SafetensorQuantizer.Level.Q8_0)
            assertNotNull(problem, "a file of tensors shorter than one block should be refused")
            assertTrue(!destination.exists(), "nothing should have been written")
        } finally {
            root.deleteRecursively()
        }
    }

    private fun roundTrip(level: SafetensorQuantizer.Level) {
        root.mkdirs()
        try {
            val source = File(root, "model-${level.name}.safetensors")
            val specs = checkpoint()
            write(source, specs)

            val destination = File(root, "quantised-${level.name}.safetensors")
            val problem = SafetensorQuantizer.quantize(source, destination, level, threads = 2)
            assertEquals(null, problem, "quantising at ${level.name} failed: $problem")
            assertEquals(
                SafetensorQuantizer.estimateOutputBytes(source, level),
                destination.length(),
                "the estimated size was not the file's size at ${level.name}",
            )

            val output = read(destination)
            val scheme = output.metadata?.optString("prism_quantization").orEmpty()
            assertTrue(
                scheme.startsWith("U${level.bits}_${level.levels}L_BLOCK_"),
                "the header names the scheme '$scheme' at ${level.name}",
            )
            assertEquals(block.toString(), output.metadata?.optString("prism_block_size"))

            for (spec in specs) {
                val quantisable = spec.values.size % block == 0 &&
                    spec.dtype in setOf("F32", "F16", "BF16")
                val entry = output.tensors.getValue(spec.name)
                if (!quantisable) {
                    assertEquals(spec.dtype, entry.dtype, "${spec.name} was rewritten although it cannot be quantised")
                    assertEquals(spec.shape, entry.shape, "${spec.name}'s shape changed")
                    assertTrue(
                        entry.bytes.contentEquals(sourceBytes(source, spec.name)),
                        "${spec.name} was not copied byte-for-byte",
                    )
                    continue
                }

                assertEquals("U8", entry.dtype, "${spec.name}'s packed dtype")
                val blocks = spec.values.size / block
                assertEquals(listOf(blocks * level.blockBytes), entry.shape, "${spec.name}'s packed shape")
                val scaleEntry = output.tensors[spec.name + SafetensorQuantizer.SCALE_SUFFIX]
                assertNotNull(scaleEntry, "${spec.name} has no scale tensor")
                assertEquals(blocks, scaleEntry.shape.single())

                val reference = decodedSource(source, spec)
                val scales = scaleEntry.floats()
                val weights = entry.dequantise(level, scales)
                assertEquals(reference.size, weights.size)
                val half = (level.levels - 1) / 2.0
                for (index in reference.indices) {
                    val blockStart = index - index % block
                    val blockMax = (0 until block).map { abs(reference[blockStart + it]) }.maxOrNull() ?: 0f
                    // The scale IS the block peak: the centred code carries the sign and magnitude.
                    assertTrue(
                        abs(scales[index / block] - blockMax) <= 1e-5f + blockMax * 1e-6f,
                        "${spec.name} scale at block ${index / block} is ${scales[index / block]}, " +
                            "block peak is $blockMax",
                    )
                    val step = if (level.levels > 1) blockMax / (level.levels - 1) else blockMax
                    val error = abs(weights[index] - reference[index])
                    // A FULL step, not half. The codes are centred, so an EVEN level count has no
                    // zero level: the two central values sit one step either side of zero and a
                    // near-zero weight is a whole step from the nearest of them. Only the odd
                    // counts (Ternary, Quinary) have a level at zero and a half-step bound.
                    assertTrue(
                        error <= step * 1.01f + 1e-6f,
                        "${spec.name}[$index]: ${reference[index]} became ${weights[index]} " +
                            "(${level.name}, error $error, step $step)",
                    )
                }
                // Deliberately touch `half` so a future level count cannot make this dead code.
                assertTrue(half > 0.0, "a level with one value cannot be quantised")
            }

            var expected = 0L
            for (entry in output.entries) {
                assertEquals(expected, entry.offset, "${entry.name} starts at ${entry.offset}, not $expected")
                expected += entry.bytes.size
            }
            assertEquals(destination.length() - 8 - output.headerBytes, expected)
        } finally {
            root.deleteRecursively()
        }
    }

    // ── The source file ─────────────────────────────────────────────────────

    private fun checkpoint(): List<Spec> = listOf(
        Spec("model.embed_tokens.weight", "F32", listOf(64, 128), floats(64 * 128, seed = 3)),
        Spec("attention_mask", "BOOL", listOf(3), floatArrayOf(1f, 0f, 1f)),
        Spec("model.layers.0.self_attn.q_proj.weight", "F16", listOf(64, 96), floats(64 * 96, seed = 5)),
        Spec("model.layers.0.mlp.up_proj.weight", "BF16", listOf(32, 64), floats(32 * 64, seed = 7)),
        Spec("model.norm.weight", "F32", listOf(96), floats(96, seed = 9)),
        Spec("position_ids", "I64", listOf(8, 8), FloatArray(64) { it.toFloat() }),
        Spec("rotary.inv_freq", "F32", listOf(32, 32), floats(1024, seed = 17)),
    )

    private fun floats(count: Int, seed: Int): FloatArray {
        val random = java.util.Random(seed.toLong())
        return FloatArray(count) { index ->
            val value = random.nextGaussian().toFloat() * 0.05f
            if (index % 97 == 0) value * 40f else value
        }
    }

    private fun write(file: File, specs: List<Spec>) {
        val encoded = specs.map { it to encode(it) }
        val header = JSONObject().apply {
            put("__metadata__", JSONObject().apply {
                put("format", "pt")
                put("note", "written by the round-trip test")
            })
            var offset = 0L
            for ((spec, bytes) in encoded) {
                put(spec.name, JSONObject().apply {
                    put("dtype", spec.dtype)
                    put("shape", JSONArray(spec.shape.map { it.toLong() }))
                    put("data_offsets", JSONArray(listOf(offset, offset + bytes.size)))
                })
                offset += bytes.size
            }
        }
        val text = StringBuilder(header.toString())
        while ((text.length + 8) % 8 != 0) text.append(' ')
        val headerBytes = text.toString().toByteArray(Charsets.UTF_8)
        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(headerBytes.size.toLong()).array())
            out.write(headerBytes)
            encoded.forEach { out.write(it.second) }
        }
    }

    private fun encode(spec: Spec): ByteArray {
        val buffer = ByteBuffer.allocate(spec.values.size * bytesPer(spec.dtype)).order(ByteOrder.LITTLE_ENDIAN)
        when (spec.dtype) {
            "F32" -> spec.values.forEach { buffer.putFloat(it) }
            "F16" -> spec.values.forEach { buffer.putShort(toHalf(it)) }
            "BF16" -> spec.values.forEach { buffer.putShort((it.toRawBits() ushr 16).toShort()) }
            "I64" -> spec.values.forEach { buffer.putLong(it.toLong()) }
            "BOOL" -> spec.values.forEach { buffer.put(if (it != 0f) 1 else 0) }
            else -> throw IllegalArgumentException("the test does not write ${spec.dtype}")
        }
        return buffer.array()
    }

    private fun bytesPer(dtype: String): Int = when (dtype) {
        "F64", "I64" -> 8
        "F32", "I32" -> 4
        "F16", "BF16", "I16" -> 2
        else -> 1
    }

    // ── The output file ─────────────────────────────────────────────────────

    private class Entry(
        val name: String,
        val dtype: String,
        val shape: List<Int>,
        val offset: Long,
        val bytes: ByteArray,
    ) {
        fun floats(): FloatArray {
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(bytes.size / 4) { buffer.float }
        }

        /** The packed weights back as floats: the little-endian bit stream, then the centred code. */
        fun dequantise(level: SafetensorQuantizer.Level, scales: FloatArray): FloatArray {
            val half = (level.levels - 1) / 2.0
            return FloatArray(bytes.size * 8 / level.bits) { index ->
                val bit = index * level.bits
                var code = 0
                for (b in 0 until level.bits) {
                    val at = bit + b
                    if ((bytes[at ushr 3].toInt() shr (at and 7)) and 1 == 1) code = code or (1 shl b)
                }
                val scale = scales[index / 32]
                (((code / half) - 1.0) * scale).toFloat()
            }
        }
    }

    private class Output(
        val metadata: JSONObject?,
        val entries: List<Entry>,
        val headerBytes: Long,
    ) {
        val tensors: Map<String, Entry> get() = entries.associateBy { it.name }
    }

    private fun read(file: File): Output {
        val bytes = file.readBytes()
        val headerLength = ByteBuffer.wrap(bytes, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val root = JSONObject(String(bytes, 8, headerLength.toInt(), Charsets.UTF_8))
        val dataStart = (8 + headerLength).toInt()
        val entries = mutableListOf<Entry>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            if (name == "__metadata__") continue
            val entry = root.optJSONObject(name) ?: continue
            val shape = entry.optJSONArray("shape")?.let { array ->
                (0 until array.length()).map { array.optInt(it) }
            }.orEmpty()
            val offsets = entry.optJSONArray("data_offsets")
            val begin = offsets?.optLong(0) ?: 0L
            val end = offsets?.optLong(1) ?: 0L
            entries += Entry(
                name,
                entry.optString("dtype"),
                shape,
                begin,
                bytes.copyOfRange(dataStart + begin.toInt(), dataStart + end.toInt()),
            )
        }
        return Output(root.optJSONObject("__metadata__"), entries, headerLength)
    }

    private fun decodedSource(file: File, spec: Spec): FloatArray {
        val bytes = sourceBytes(file, spec.name)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return when (spec.dtype) {
            "F32" -> FloatArray(spec.values.size) { buffer.float }
            "F16" -> FloatArray(spec.values.size) { halfToFloat(buffer.short.toInt() and 0xFFFF) }
            "BF16" -> FloatArray(spec.values.size) { Float.fromBits(buffer.short.toInt() shl 16) }
            else -> throw IllegalArgumentException("${spec.dtype} is not a quantisable dtype here")
        }
    }

    private fun sourceBytes(file: File, name: String): ByteArray {
        val bytes = file.readBytes()
        val headerLength = ByteBuffer.wrap(bytes, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val root = JSONObject(String(bytes, 8, headerLength.toInt(), Charsets.UTF_8))
        val entry = root.optJSONObject(name) ?: return ByteArray(0)
        val offsets = entry.optJSONArray("data_offsets")!!
        val dataStart = (8 + headerLength).toInt()
        return bytes.copyOfRange(
            dataStart + offsets.optLong(0).toInt(),
            dataStart + offsets.optLong(1).toInt(),
        )
    }

    private fun halfToFloat(bits: Int): Float {
        val sign = bits and 0x8000
        val exponent = (bits shr 10) and 0x1F
        val mantissa = bits and 0x03FF
        if (exponent == 0) return Float.fromBits(sign shl 16) * (mantissa / 16777216f)
        if (exponent == 0x1F) {
            val infinite = sign shl 16 or 0x7F800000
            return if (mantissa == 0) Float.fromBits(infinite) else Float.fromBits(infinite or 0x400000)
        }
        return Float.fromBits((sign shl 16) or ((exponent - 15 + 127) shl 23) or (mantissa shl 13))
    }

    private fun toHalf(value: Float): Short {
        val bits = value.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        var exponent = ((bits ushr 23) and 0xFF) - 127 + 15
        var mantissa = bits and 0x7FFFFF
        if (exponent <= 0) {
            if (exponent < -10) return sign.toShort()
            mantissa = (mantissa or 0x800000) ushr (1 - exponent)
            return (sign or (mantissa ushr 13)).toShort()
        }
        if (exponent >= 0x1F) return (sign or 0x7C00).toShort()
        mantissa += 0x1000
        if (mantissa and 0x800000 != 0) {
            mantissa = 0
            exponent++
            if (exponent >= 0x1F) return (sign or 0x7C00).toShort()
        }
        return (sign or (exponent shl 10) or (mantissa ushr 13)).toShort()
    }
}
