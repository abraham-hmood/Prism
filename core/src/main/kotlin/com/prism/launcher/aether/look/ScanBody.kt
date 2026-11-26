package com.prism.launcher.aether.look

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Aether's body: a scanned surface read from a `.pscan` (see `art/blender/export_scan.py`).
 *
 * Everything the wardrobe needs to fit clothes and hair to her comes from here: the surface, which
 * body part each vertex belongs to and how far along its limb it sits, which vertices are her fused
 * scan hair, the anatomical landmarks, and the body's cross-section at every height.
 *
 * Axes are the renderer's: y up, +z towards the camera, metres.
 */
class ScanBody private constructor(
    val vertexCount: Int,
    /** x, y, z per vertex. */
    val positions: FloatArray,
    val normals: FloatArray,
    /** u, v per vertex, v already flipped for GL (0 = top row). */
    val uvs: FloatArray,
    val parts: ByteArray,
    /** 0..1 along the vertex's limb (shoulder to fingertip, hip to toe), or height within the torso/head. */
    val limbT: FloatArray,
    /** 0..1: how much this vertex is the scan's fused hair. */
    val hairiness: FloatArray,
    /**
     * Metres tight cloth stands off the skin here to span a crease (the cleft of the buttocks, under
     * the bust, the armpit) instead of following the skin into it. Measured at export.
     */
    val clothLift: FloatArray,
    val indices: IntArray,
    val landmarks: Map<String, FloatArray>,
    val albedoTexture: String,
    val maskTexture: String,
    /** Rows of (y, centreX, halfWidth, frontZ, backZ), bottom to top. */
    val profile: List<FloatArray>,
) {

    fun landmark(name: String): FloatArray = landmarks[name] ?: error("The scan has no '$name' landmark")

    /**
     * This scan reshaped (see [BodyMorph]): new positions, normals, landmarks and profile; the same
     * topology, texture coordinates, labels and texture.
     */
    fun morphed(positions: FloatArray, normals: FloatArray, landmarks: Map<String, FloatArray>, profile: List<FloatArray>, clothLift: FloatArray = this.clothLift): ScanBody =
        ScanBody(vertexCount, positions, normals, uvs, parts, limbT, hairiness, clothLift, indices, landmarks, albedoTexture, maskTexture, profile)

    /** Her skin as a collision surface: clothes and hair are kept outside it (see [Collider]). */
    val collider: Collider by lazy { Collider(positions, BodyMorph.collisionNormals(this), vertexCount) }

    fun part(vertex: Int): Int = parts[vertex].toInt() and 0xFF

    /** The profile rows that measured something (garment cutting asks for sections per vertex). */
    private val measuredRows: List<FloatArray> by lazy { profile.filter { it[2] > 0f } }

    /** The torso/head cross-section at height [y], interpolated between profile rows. */
    fun sectionAt(y: Float): FloatArray {
        val rows = measuredRows
        if (rows.isEmpty()) return floatArrayOf(y, 0f, 0.15f, 0.1f, -0.1f)
        if (y <= rows.first()[0]) return rows.first().copyOf().also { it[0] = y }
        if (y >= rows.last()[0]) return rows.last().copyOf().also { it[0] = y }
        for (i in 0 until rows.size - 1) {
            val a = rows[i]
            val b = rows[i + 1]
            if (y in a[0]..b[0]) {
                val t = if (b[0] > a[0]) (y - a[0]) / (b[0] - a[0]) else 0f
                return FloatArray(5) { k -> a[k] + (b[k] - a[k]) * t }
            }
        }
        return rows.last()
    }

    companion object {
        const val TORSO = 0
        const val HEAD = 1
        const val ARM_L = 2
        const val ARM_R = 3
        const val LEG_L = 4
        const val LEG_R = 5
        const val HAIR = 6

        /** Bytes per vertex in the file and in the GL buffer the renderer uploads. */
        const val STRIDE = 36
        /** Metres per unit of the stored cloth lift (0..255 = 0..15 mm). */
        const val CLOTH_LIFT_STEP = 0.015f / 255f

        fun parse(bytes: ByteArray): ScanBody {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { b.get(it) }
            require(String(magic) == "PSCN") { "Not a Prism scan" }
            val version = b.int
            require(version in 1..2) { "Unsupported scan version $version" }
            val vertexCount = b.int
            val indexCount = b.int
            val positions = FloatArray(vertexCount * 3)
            val normals = FloatArray(vertexCount * 3)
            val uvs = FloatArray(vertexCount * 2)
            val parts = ByteArray(vertexCount)
            val limbT = FloatArray(vertexCount)
            val hairiness = FloatArray(vertexCount)
            val clothLift = FloatArray(vertexCount)
            for (i in 0 until vertexCount) {
                positions[i * 3] = b.float; positions[i * 3 + 1] = b.float; positions[i * 3 + 2] = b.float
                normals[i * 3] = b.float; normals[i * 3 + 1] = b.float; normals[i * 3 + 2] = b.float
                uvs[i * 2] = b.float; uvs[i * 2 + 1] = b.float
                parts[i] = b.get()
                limbT[i] = (b.get().toInt() and 0xFF) / 255f
                hairiness[i] = (b.get().toInt() and 0xFF) / 255f
                clothLift[i] = (b.get().toInt() and 0xFF) * CLOTH_LIFT_STEP
            }
            val indices = IntArray(indexCount) { b.int }
            val landmarks = LinkedHashMap<String, FloatArray>()
            repeat(b.int) {
                val name = readString(b)
                landmarks[name] = floatArrayOf(b.float, b.float, b.float)
            }
            val albedo = readString(b)
            val mask = readString(b)
            val profile = ArrayList<FloatArray>()
            if (version >= 2 && b.remaining() >= 4) {
                repeat(b.int) { profile += FloatArray(5) { b.float } }
            }
            return ScanBody(vertexCount, positions, normals, uvs, parts, limbT, hairiness, clothLift, indices, landmarks, albedo, mask, profile)
        }

        private fun readString(b: ByteBuffer): String {
            val n = b.short.toInt() and 0xFFFF
            return String(ByteArray(n).also { b.get(it) }, Charsets.UTF_8)
        }
    }
}
