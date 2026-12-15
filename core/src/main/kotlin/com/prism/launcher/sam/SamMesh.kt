package com.prism.launcher.sam

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sam's body, as the compact mesh `tools/fbx_to_sammesh.py` writes from the source FBX.
 *
 * The file is positions, UVs, normals and triangle indices in that order, already in metres,
 * Y-up, feet on y = 0 and facing +Z. Nothing here parses FBX: that costs 62 MB of download and
 * seconds of startup for an armature and material graph a portrait never draws.
 *
 * Positions and normals are three floats per vertex, UVs are two, and indices are one-based
 * unsigned ints. Vertices are shared between triangles, so [indices] refers to them directly.
 */
class SamMesh(
    val positions: FloatArray,
    val uvs: FloatArray,
    val normals: FloatArray,
    val indices: IntArray,
) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3

    /** Axis aligned bounds, as six values in the order minX, minY, minZ, maxX, maxY, maxZ. */
    fun bounds(): FloatArray {
        if (positions.isEmpty()) return FloatArray(6)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var i = 0
        while (i < positions.size) {
            val x = positions[i]
            val y = positions[i + 1]
            val z = positions[i + 2]
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (z < minZ) minZ = z
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            if (z > maxZ) maxZ = z
            i += 3
        }
        return floatArrayOf(minX, minY, minZ, maxX, maxY, maxZ)
    }

    val height: Float get() = bounds().let { it[4] - it[1] }

    companion object {
        private val MAGIC = byteArrayOf('S'.code.toByte(), 'A'.code.toByte(), 'M'.code.toByte(), 'M'.code.toByte())
        private const val VERSION = 1

        /**
         * Reads a `.sammesh` file.
         *
         * Throws on a header it does not recognise rather than returning an empty mesh: a corrupt
         * asset should be visible in a crash report, not render as an invisible figure that looks
         * like a layout bug.
         */
        fun parse(bytes: ByteArray): SamMesh {
            require(bytes.size >= 16) { "sammesh is truncated" }
            for (i in MAGIC.indices) {
                require(bytes[i] == MAGIC[i]) { "not a sammesh file" }
            }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buffer.position(4)
            val version = buffer.int
            require(version == VERSION) { "unsupported sammesh version $version" }
            val vertexCount = buffer.int
            val indexCount = buffer.int
            require(vertexCount > 0) { "sammesh has no vertices" }
            require(indexCount > 0 && indexCount % 3 == 0) { "sammesh index count is not triangles" }
            val needed = 16 + vertexCount * (3 + 2 + 3) * 4 + indexCount * 4
            require(bytes.size >= needed) { "sammesh is truncated: needs $needed bytes" }

            val positions = FloatArray(vertexCount * 3)
            val uvs = FloatArray(vertexCount * 2)
            val normals = FloatArray(vertexCount * 3)
            buffer.asFloatBuffer().get(positions, 0, positions.size)
            buffer.position(16 + positions.size * 4)
            buffer.asFloatBuffer().get(uvs, 0, uvs.size)
            buffer.position(16 + positions.size * 4 + uvs.size * 4)
            buffer.asFloatBuffer().get(normals, 0, normals.size)
            buffer.position(16 + positions.size * 4 + uvs.size * 4 + normals.size * 4)
            val indices = IntArray(indexCount)
            buffer.asIntBuffer().get(indices, 0, indexCount)
            return SamMesh(positions, uvs, normals, indices)
        }
    }
}
