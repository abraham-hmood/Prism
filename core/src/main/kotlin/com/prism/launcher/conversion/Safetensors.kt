package com.prism.launcher.conversion

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * The safetensors container, read and written one tensor at a time.
 *
 * This is deliberately a container, not a model loader: it knows the eight-byte little-endian
 * header length, the JSON tensor table and the raw data section, and nothing about what the tensors
 * mean. The conversion engine on top of it is what knows q_proj from down_proj.
 *
 * PEAK MEMORY IS ONE TENSOR. A 2 GB checkpoint cannot be read into a FloatArray on the phone this
 * runs on, so copied tensors are streamed and transformed tensors are loaded only while their own
 * output is being produced. A converter that holds the whole model would fail on exactly the models
 * this feature exists for.
 */
internal object Safetensors {

    private const val PREFIX_BYTES = 8L

    data class Tensor(
        val name: String,
        val dtype: String,
        val shape: IntArray,
        val begin: Long,
        val end: Long,
    ) {
        val elements: Long get() = shape.fold(1L) { acc, dim -> acc * dim }
        val bytes: Long get() = end - begin
        val rank: Int get() = shape.size
        val rows: Int get() = if (shape.size >= 2) shape[shape.size - 2] else 0
        val cols: Int get() = if (shape.isNotEmpty()) shape.last() else 0
    }

    class Header(
        val tensors: List<Tensor>,
        val metadata: JSONObject,
        val dataStart: Long,
    ) {
        val byName: Map<String, Tensor> = tensors.associateBy { it.name }
    }

    /** The tensor table and metadata, without reading any weights. */
    fun readHeader(file: File): Header {
        if (!file.isFile) throw IOException("${file.name} is not a file")
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
            val prefix = ByteBuffer.allocate(PREFIX_BYTES.toInt()).order(ByteOrder.LITTLE_ENDIAN)
            readFully(channel, prefix, 0)
            val length = prefix.getLong(0)
            if (length <= 0 || length > Int.MAX_VALUE) {
                throw IOException("the safetensors header length is $length")
            }
            val headerBytes = ByteBuffer.allocate(length.toInt())
            readFully(channel, headerBytes, PREFIX_BYTES)
            val root = JSONObject(String(headerBytes.array(), Charsets.UTF_8))
            val metadata = root.optJSONObject("__metadata__") ?: JSONObject()
            val dataStart = PREFIX_BYTES + length
            val tensors = mutableListOf<Tensor>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                if (name == "__metadata__") continue
                val entry = root.optJSONObject(name) ?: continue
                val dtype = entry.optString("dtype")
                val shapeArray = entry.optJSONArray("shape") ?: continue
                val shape = IntArray(shapeArray.length()) { shapeArray.optInt(it) }
                val offsets = entry.optJSONArray("data_offsets") ?: continue
                val begin = offsets.optLong(0) + dataStart
                val end = offsets.optLong(1) + dataStart
                if (dtype.isBlank() || end < begin || shape.any { it < 0 }) continue
                tensors += Tensor(name, dtype, shape, begin, end)
            }
            return Header(tensors, metadata, dataStart)
        }
    }

    fun isSafetensors(file: File): Boolean = runCatching { readHeader(file).tensors.isNotEmpty() }
        .getOrDefault(false)

    /** Reads a tensor as float32. Only floating-point tensors can be transformed. */
    fun readFloats(channel: FileChannel, tensor: Tensor): FloatArray {
        val count = tensor.elements
        if (count <= 0 || count > Int.MAX_VALUE) {
            throw IOException("${tensor.name} is too large to transform (${count} elements)")
        }
        val out = FloatArray(count.toInt())
        val elementBytes = dtypeBytes(tensor.dtype)
            ?: throw IOException("${tensor.name} has dtype ${tensor.dtype}, which has no float form")
        val raw = ByteBuffer.allocate(count.toInt() * elementBytes).order(ByteOrder.LITTLE_ENDIAN)
        readFully(channel, raw, tensor.begin)
        raw.flip()
        when (tensor.dtype) {
            "F32" -> for (i in out.indices) out[i] = raw.getFloat()
            "F16" -> for (i in out.indices) out[i] = halfToFloat(raw.getShort())
            "BF16" -> for (i in out.indices) out[i] = bf16ToFloat(raw.getShort())
            "F64" -> for (i in out.indices) out[i] = raw.getDouble().toFloat()
            else -> throw IOException("${tensor.name} has dtype ${tensor.dtype}, which is not float")
        }
        return out
    }

    fun writeFloats(channel: FileChannel, offset: Long, values: FloatArray) {
        val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (value in values) buffer.putFloat(value)
        buffer.flip()
        writeFully(channel, buffer, offset)
    }

    /**
     * An output tensor. [producer] is null for a copied source tensor, which is streamed; otherwise
     * it is called once while the output is being written and may read its source tensor then.
     */
    class Plan(
        val name: String,
        val dtype: String,
        val shape: IntArray,
        val copy: Tensor? = null,
        val producer: ((FileChannel) -> FloatArray)? = null,
        val rawProducer: ((FileChannel) -> ByteArray)? = null,
    ) {
        val elements: Long get() = shape.fold(1L) { acc, dim -> acc * dim }
        val bytes: Long get() = if (copy != null) copy.bytes else when (dtype) {
            "F32" -> elements * 4L
            "U8", "BOOL", "I8" -> elements
            else -> elements * (dtypeBytes(dtype) ?: 1).toLong()
        }
    }

    /**
     * Writes [plans] as a safetensors file. The output is written beside the destination as a
     * `.part` and renamed only after every tensor has landed, so a crash cannot leave a file that
     * looks like a finished model but is missing its tail.
     */
    fun write(
        source: File,
        destination: File,
        metadata: JSONObject,
        plans: List<Plan>,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ) {
        if (plans.isEmpty()) throw IOException("the conversion produced no tensors")
        destination.parentFile?.mkdirs()
        val part = File(destination.parentFile, destination.name + ".part")
        part.delete()
        try {
            FileChannel.open(source.toPath(), StandardOpenOption.READ).use { input ->
                FileChannel.open(
                    part.toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                ).use { output ->
                    val header = buildHeader(metadata, plans)
                    val headerBytes = header.toString().toByteArray(Charsets.UTF_8)
                    val prefix = ByteBuffer.allocate(PREFIX_BYTES.toInt())
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .putLong(headerBytes.size.toLong())
                    prefix.flip()
                    writeFully(output, prefix, 0)
                    writeFully(output, ByteBuffer.wrap(headerBytes), PREFIX_BYTES)
                    var offset = PREFIX_BYTES + headerBytes.size
                    plans.forEachIndexed { index, plan ->
                        onProgress(index, plans.size, plan.name)
                        val copy = plan.copy
                        if (copy != null) {
                            copyRegion(input, output, copy.begin, offset, copy.bytes)
                        } else if (plan.rawProducer != null) {
                            val bytes = plan.rawProducer.invoke(input)
                            writeFully(output, ByteBuffer.wrap(bytes), offset)
                        } else {
                            val values = plan.producer?.invoke(input)
                                ?: throw IOException("${plan.name} has no producer")
                            writeFloats(output, offset, values)
                        }
                        offset += plan.bytes
                    }
                    output.force(true)
                }
            }
            if (!part.renameTo(destination)) {
                part.copyTo(destination, overwrite = true)
                part.delete()
            }
            onProgress(plans.size, plans.size, "written")
        } catch (t: Throwable) {
            runCatching { part.delete() }
            runCatching { destination.delete() }
            throw if (t is IOException) t else IOException(t.message ?: "conversion failed", t)
        }
    }

    private fun buildHeader(metadata: JSONObject, plans: List<Plan>): JSONObject {
        val root = JSONObject()
        root.put("__metadata__", metadata)
        var offset = 0L
        for (plan in plans) {
            val entry = JSONObject()
            entry.put("dtype", plan.dtype)
            entry.put("shape", JSONArray(plan.shape.map { it.toLong() }))
            entry.put("data_offsets", JSONArray(listOf(offset, offset + plan.bytes)))
            root.put(plan.name, entry)
            offset += plan.bytes
        }
        return root
    }

    fun metadataOf(header: JSONObject): MutableMap<String, String> {
        val out = linkedMapOf<String, String>()
        val keys = header.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = header.opt(key)
            if (value is String) out[key] = value
        }
        return out
    }

    fun metadataObject(values: Map<String, String>): JSONObject {
        val json = JSONObject()
        values.forEach { (key, value) -> json.put(key, value) }
        return json
    }

    fun readAll(file: File, tensor: Tensor): FloatArray {
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
            return readFloats(channel, tensor)
        }
    }

    fun isFloating(dtype: String): Boolean = dtype in setOf("F32", "F16", "BF16", "F64")

    fun dtypeBytes(dtype: String): Int? = when (dtype) {
        "F64", "I64", "U64" -> 8
        "F32", "I32", "U32" -> 4
        "F16", "BF16", "I16", "U16" -> 2
        "I8", "U8", "BOOL", "FP8_E4M3", "FP8_E5M2" -> 1
        else -> null
    }

    private fun halfToFloat(bits: Short): Float {
        val h = bits.toInt() and 0xFFFF
        val sign = h and 0x8000
        val exponent = (h ushr 10) and 0x1F
        val mantissa = h and 0x3FF
        val value = when {
            exponent == 0 -> if (mantissa == 0) 0f else Math.scalb(mantissa.toFloat(), -24)
            exponent == 31 -> if (mantissa == 0) Float.POSITIVE_INFINITY else Float.NaN
            else -> Math.scalb((mantissa + 1024).toFloat(), exponent - 25)
        }
        return if (sign != 0) -value else value
    }

    private fun bf16ToFloat(bits: Short): Float = Float.fromBits((bits.toInt() and 0xFFFF) shl 16)

    private fun copyRegion(input: FileChannel, output: FileChannel, from: Long, to: Long, bytes: Long) {
        val buffer = ByteBuffer.allocate(1 shl 20)
        var readAt = from
        var writtenAt = to
        var left = bytes
        while (left > 0) {
            buffer.clear()
            buffer.limit(minOf(buffer.capacity().toLong(), left).toInt())
            val read = input.read(buffer, readAt)
            if (read <= 0) throw IOException("the source ended while copying a tensor")
            buffer.flip()
            writeFully(output, buffer, writtenAt)
            readAt += read
            writtenAt += read
            left -= read
        }
    }

    private fun readFully(channel: FileChannel, buffer: ByteBuffer, offset: Long) {
        var at = offset
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, at)
            if (read <= 0) throw IOException("unexpected end of file at $at")
            at += read
        }
    }

    private fun writeFully(channel: FileChannel, buffer: ByteBuffer, offset: Long) {
        var at = offset
        while (buffer.hasRemaining()) {
            val written = channel.write(buffer, at)
            if (written <= 0) throw IOException("could not write at $at")
            at += written
        }
    }
}
