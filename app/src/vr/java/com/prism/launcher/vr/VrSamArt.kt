package com.prism.launcher.vr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.prism.launcher.PrismLogger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Sam's body, drawn from the mesh the phone and the desktop use.
 *
 * ## Why there is a renderer here at all
 *
 * The VR stage is not a Compose window: the panel is a real Android View on a `VirtualDisplay`, so
 * the picture behind the messages has to be a `Bitmap` this side can draw and dim. The mesh itself
 * lives in `assets/sam/sam.sammesh` (a compact binary cut from the source FBX) and this turns it
 * into that bitmap once, on a background thread, then reuses it for every open of the panel.
 *
 * ## The format
 *
 * `SAMM`, version 1, then vertex count and index count as little-endian ints, then positions
 * (3 floats each), texture coordinates (2 floats each), normals (3 floats each) and indices
 * (uint32). It is deliberately the simplest layout that keeps the model intact; the file is about
 * 3.8 MB, which is why it is cut down from the 62 MB FBX rather than shipped whole.
 *
 * ## What the rasteriser does
 *
 * A z-buffered triangle fill with perspective-correct texture coordinates and per-vertex lambert
 * shading, rendered at 1.6x and scaled down. Two details matter for this model in particular:
 *
 *  * The mesh faces −Z, so the camera looks at it through a 180 degree turn. Without that, the
 *    portrait is the back of her head.
 *  * Texture samples are clamped to each triangle's own UV box, inset by two texels. The atlas has
 *    almost no gutter between islands, so an unclamped sample at a seam picks up the neighbouring
 *    island's colour and draws a dark crack down the body.
 *
 * The result is a still. Animating 142,812 triangles on the phone's CPU every frame would cost more
 * than the whole panel; the panel breathes and the call ring moves instead, and the body stays put.
 */
object VrSamArt {

    private const val MESH = "sam/sam.sammesh"
    private const val DIFFUSE = "sam/sam_diffuse.png"

    private const val MAGIC = 0x4D4D4153 // "SAMM" little-endian

    /** Rendered at more than the panel's pixels and scaled down, which softens the seams. */
    private const val SUPERSAMPLE = 1.6f

    private const val UV_INSET_TEXELS = 2f

    private data class Mesh(
        val positions: FloatArray,
        val uvs: FloatArray,
        val normals: FloatArray,
        val indices: IntArray,
        val centreX: Float,
        val centreZ: Float,
    )

    private var mesh: Mesh? = null
    private var texture: IntArray? = null
    private var textureWidth = 0
    private var textureHeight = 0

    private val cache = HashMap<String, Bitmap>()

    /** True once the assets could be read. A build without them simply has no portrait. */
    val available: Boolean
        get() = runCatching { ensure(null) }.getOrNull() == true

    private fun ensure(context: Context?): Boolean {
        if (mesh != null && texture != null) return true
        val ctx = context ?: appContext ?: return false
        synchronized(this) {
            if (mesh != null && texture != null) return true
            val loadedMesh = mesh ?: runCatching { readMesh(ctx) }
                .onFailure { PrismLogger.logError("VrSam", "sam.sammesh did not load", it) }
                .getOrNull() ?: return false
            val bitmap = runCatching {
                ctx.assets.open(DIFFUSE).use { BitmapFactory.decodeStream(it) }
            }.getOrNull() ?: return false
            val scaled = if (bitmap.width == 1024 && bitmap.height == 1024) {
                bitmap
            } else {
                Bitmap.createScaledBitmap(bitmap, 1024, 1024, true)
            }
            val pixels = IntArray(scaled.width * scaled.height)
            scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
            if (scaled !== bitmap) scaled.recycle()
            textureWidth = 1024
            textureHeight = 1024
            texture = pixels
            mesh = loadedMesh
            return true
        }
    }

    /** Installed by [warm] so a render started before a context is near can still find the assets. */
    @Volatile
    private var appContext: Context? = null

    fun warm(context: Context) {
        appContext = context.applicationContext
    }

    private fun readMesh(context: Context): Mesh {
        val bytes = context.assets.open(MESH).use { it.readBytes() }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(buffer.int == MAGIC) { "not a SAMM file" }
        val version = buffer.int
        require(version == 1) { "unsupported SAMM version $version" }
        val vertices = buffer.int
        val indexCount = buffer.int

        val positions = FloatArray(vertices * 3)
        val uvs = FloatArray(vertices * 2)
        val normals = FloatArray(vertices * 3)
        val floats = buffer.asFloatBuffer()
        floats.get(positions)
        floats.get(uvs)
        floats.get(normals)
        val indices = IntArray(indexCount)
        buffer.asIntBuffer().get(indices)

        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var i = 0
        while (i < positions.size) {
            minX = min(minX, positions[i])
            maxX = max(maxX, positions[i])
            minZ = min(minZ, positions[i + 2])
            maxZ = max(maxZ, positions[i + 2])
            i += 3
        }
        return Mesh(
            positions = positions,
            uvs = uvs,
            normals = normals,
            indices = indices,
            centreX = (minX + maxX) * 0.5f,
            centreZ = (minZ + maxZ) * 0.5f,
        )
    }

    /**
     * A portrait of Sam, or null when the assets are missing.
     *
     * [fullBody] frames the whole figure for the call screen; otherwise the head and torso fill the
     * frame, which is what sits behind the messages. Safe to call from a background thread; the
     * result is cached per size and framing.
     */
    fun portrait(
        context: Context,
        width: Int,
        height: Int,
        fullBody: Boolean,
        yawDegrees: Float = 0f,
    ): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val key = "${width}x$height:${if (fullBody) "full" else "bust"}:${yawDegrees.toInt()}"
        synchronized(cache) { cache[key]?.let { if (!it.isRecycled) return it } }
        if (!ensure(context)) return null

        val internalWidth = (width * SUPERSAMPLE).toInt().coerceAtLeast(2)
        val internalHeight = (height * SUPERSAMPLE).toInt().coerceAtLeast(2)
        val rendered = rasterise(
            internalWidth,
            internalHeight,
            if (fullBody) 0.92f else 1.42f,
            if (fullBody) 3.55f else 2.05f,
            yawDegrees,
        ) ?: return null
        val bitmap = if (internalWidth == width && internalHeight == height) {
            rendered
        } else {
            Bitmap.createScaledBitmap(rendered, width, height, true).also { rendered.recycle() }
        }
        synchronized(cache) { cache[key] = bitmap }
        return bitmap
    }

    fun clear() {
        synchronized(cache) {
            cache.values.forEach { if (!it.isRecycled) it.recycle() }
            cache.clear()
        }
    }

    private fun rasterise(width: Int, height: Int, eyeY: Float, distance: Float, yawDegrees: Float): Bitmap? {
        val m = mesh ?: return null
        val pixels = texture ?: return null
        val count = m.positions.size / 3
        val angle = Math.toRadians((yawDegrees + 180f).toDouble())
        val ca = cos(angle).toFloat()
        val sa = sin(angle).toFloat()

        val screenX = FloatArray(count)
        val screenY = FloatArray(count)
        val depth = FloatArray(count)
        val shade = FloatArray(count)

        val focal = height * 0.5f / tan(Math.toRadians(15.0).toFloat())
        // A key light from the front, above and to the left, so the face reads without a second pass.
        val lightX = -0.35f
        val lightY = 0.75f
        val lightZ = -0.55f
        val lightLength = sqrt(lightX * lightX + lightY * lightY + lightZ * lightZ)

        var i = 0
        while (i < count) {
            val px = m.positions[i] - m.centreX
            val py = m.positions[i + 1]
            val pz = m.positions[i + 2] - m.centreZ
            // A 180 degree turn, so the face is toward the camera at the default angle.
            val rx = px * ca - pz * sa
            val rz = px * sa + pz * ca
            val z = distance - rz
            val index = i / 3
            depth[index] = z
            screenX[index] = width * 0.5f + focal * rx / z
            screenY[index] = height * 0.5f - focal * (py - eyeY) / z

            val nx = m.normals[i] * ca - m.normals[i + 2] * sa
            val nz = m.normals[i] * sa + m.normals[i + 2] * ca
            val ny = m.normals[i + 1]
            val dot = abs(nx * lightX + ny * lightY + nz * lightZ) / lightLength
            shade[index] = 0.42f + 0.58f * dot
            i += 3
        }

        val buffer = IntArray(width * height)
        val zbuffer = FloatArray(width * height) { -Float.MAX_VALUE }
        val tintR = 0.88f
        val tintG = 0.96f
        val tintB = 1.12f
        val textureW = textureWidth
        val textureH = textureHeight
        val insetU = UV_INSET_TEXELS / textureW
        val insetV = UV_INSET_TEXELS / textureH

        var t = 0
        while (t < m.indices.size) {
            val a = m.indices[t]
            val b = m.indices[t + 1]
            val c = m.indices[t + 2]
            t += 3

            val x0 = screenX[a]
            val y0 = screenY[a]
            val z0 = depth[a]
            val x1 = screenX[b]
            val y1 = screenY[b]
            val z1 = depth[b]
            val x2 = screenX[c]
            val y2 = screenY[c]
            val z2 = depth[c]
            if (z0 <= 0.05f || z1 <= 0.05f || z2 <= 0.05f) continue

            val den = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
            if (abs(den) < 1e-7f) continue

            val minX = max(floor(min(x0, min(x1, x2))).toInt(), 0)
            val maxX = min(floor(max(x0, max(x1, x2))).toInt() + 1, width - 1)
            val minY = max(floor(min(y0, min(y1, y2))).toInt(), 0)
            val maxY = min(floor(max(y0, max(y1, y2))).toInt() + 1, height - 1)
            if (minX > maxX || minY > maxY) continue

            val u0 = m.uvs[a * 2]
            val v0 = m.uvs[a * 2 + 1]
            val u1 = m.uvs[b * 2]
            val v1 = m.uvs[b * 2 + 1]
            val u2 = m.uvs[c * 2]
            val v2 = m.uvs[c * 2 + 1]
            // The triangle's own slice of the atlas. Sampling outside it is what draws the seams.
            val uMin = max(min(u0, min(u1, u2)) + insetU, 0f)
            val uMax = min(max(u0, max(u1, u2)) - insetU, 1f)
            val vMin = max(min(v0, min(v1, v2)) + insetV, 0f)
            val vMax = min(max(v0, max(v1, v2)) - insetV, 1f)
            val uLo = if (uMin <= uMax) uMin else (uMin + uMax) * 0.5f
            val uHi = if (uMin <= uMax) uMax else uLo
            val vLo = if (vMin <= vMax) vMin else (vMin + vMax) * 0.5f
            val vHi = if (vMin <= vMax) vMax else vLo

            val inverseZ0 = 1f / z0
            val inverseZ1 = 1f / z1
            val inverseZ2 = 1f / z2
            val s0 = shade[a]
            val s1 = shade[b]
            val s2 = shade[c]

            var y = minY
            while (y <= maxY) {
                val py = y + 0.5f
                var x = minX
                val row = y * width
                while (x <= maxX) {
                    val px = x + 0.5f
                    var w0 = ((y1 - y2) * (px - x2) + (x2 - x1) * (py - y2)) / den
                    if (w0 < 0f) { x++; continue }
                    var w1 = ((y2 - y0) * (px - x2) + (x0 - x2) * (py - y2)) / den
                    if (w1 < 0f) { x++; continue }
                    val w2 = 1f - w0 - w1
                    if (w2 < 0f) { x++; continue }
                    val inverse = w0 * inverseZ0 + w1 * inverseZ1 + w2 * inverseZ2
                    if (inverse <= 0f) { x++; continue }
                    val z = 1f / inverse
                    val offset = row + x
                    if (z <= zbuffer[offset]) { x++; continue }
                    zbuffer[offset] = z

                    var u = (w0 * u0 * inverseZ0 + w1 * u1 * inverseZ1 + w2 * u2 * inverseZ2) * z
                    var v = (w0 * v0 * inverseZ0 + w1 * v1 * inverseZ1 + w2 * v2 * inverseZ2) * z
                    if (u < uLo) u = uLo else if (u > uHi) u = uHi
                    if (v < vLo) v = vLo else if (v > vHi) v = vHi
                    var tu = (u * (textureW - 1)).toInt()
                    var tv = ((1f - v) * (textureH - 1)).toInt()
                    if (tu < 0) tu = 0 else if (tu >= textureW) tu = textureW - 1
                    if (tv < 0) tv = 0 else if (tv >= textureH) tv = textureH - 1
                    val texel = pixels[tv * textureW + tu]
                    val s = w0 * s0 + w1 * s1 + w2 * s2
                    val r = (((texel shr 16) and 0xFF) * s * tintR).toInt().coerceIn(0, 255)
                    val g = (((texel shr 8) and 0xFF) * s * tintG).toInt().coerceIn(0, 255)
                    val bl = ((texel and 0xFF) * s * tintB).toInt().coerceIn(0, 255)
                    buffer[offset] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                    x++
                }
                y++
            }
        }

        // Pixels no triangle reached stay fully transparent, so the panel's own gradient shows through.
        var index = 0
        while (index < buffer.size) {
            if (zbuffer[index] == -Float.MAX_VALUE) buffer[index] = 0
            index++
        }
        return Bitmap.createBitmap(buffer, width, height, Bitmap.Config.ARGB_8888)
    }
}
