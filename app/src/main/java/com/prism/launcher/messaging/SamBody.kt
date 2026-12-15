package com.prism.launcher.messaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.prism.core.PrismPlatform
import com.prism.launcher.sam.SamMesh
import com.prism.launcher.sam.SamMeshRenderer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sam's body, rendered once per pose and then blitted.
 *
 * The mesh and its diffuse texture ship in the app's assets, converted ahead of time from the
 * source FBX by `tools/fbx_to_sammesh.py`. Nothing here parses FBX: the armature, the material
 * graph and the 62 MB of source are not things a portrait needs at startup, and the converter is
 * the one place that shape is understood.
 *
 * ## Threading and caching
 *
 * A full-body render is a z-buffered pass over tens of thousands of triangles and costs seconds on
 * a phone, so it runs on a worker thread and the result is cached. The cache is bounded because a
 * device that rotated through several sizes must not hold several full-screen bitmaps; the four
 * most recent poses are all a conversation can show at once.
 */
object SamBody {

    private val cache = ConcurrentHashMap<String, Bitmap>()

    private val loaded = AtomicBoolean(false)
    private val rendering = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var mesh: SamMesh? = null

    @Volatile
    private var texture: IntArray? = null

    @Volatile
    private var textureWidth = 0

    @Volatile
    private var textureHeight = 0

    fun cached(
        width: Int,
        height: Int,
        yaw: Float,
        pitch: Float,
        zoom: Float,
        offsetX: Float,
        offsetY: Float = 0f,
    ): Bitmap? = cache[key(width, height, yaw, pitch, zoom, offsetX, offsetY)]

    /**
     * Renders, or returns the cached frame. Blocking: call it off the main thread.
     *
     * Null means the assets are missing or unreadable. The backdrop then falls back to its
     * gradient, which is decoration failing rather than the conversation failing.
     */
    fun render(
        context: Context,
        width: Int,
        height: Int,
        yaw: Float,
        pitch: Float,
        zoom: Float,
        offsetX: Float,
        offsetY: Float = 0f,
    ): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val id = key(width, height, yaw, pitch, zoom, offsetX, offsetY)
        cache[id]?.let { return it }
        if (!load(context.applicationContext)) return null
        if (rendering.putIfAbsent(id, true) != null) return null
        return try {
            val body = mesh ?: return null
            val pixels = texture ?: return null
            val frame = SamMeshRenderer.render(
                mesh = body,
                textureArgb = pixels,
                textureWidth = textureWidth,
                textureHeight = textureHeight,
                width = width,
                height = height,
                yawDegrees = yaw,
                pitchDegrees = pitch,
                zoom = zoom,
                // Transparent: the backdrop draws the room in the user's theme, and a painted
                // rectangle behind her would be a block of one colour over it.
                background = 0,
                offsetX = offsetX,
                offsetY = offsetY,
            )
            val bitmap = runCatching {
                Bitmap.createBitmap(frame, width, height, Bitmap.Config.ARGB_8888)
            }.getOrNull()
            if (bitmap != null) {
                cache[id] = bitmap
                if (cache.size > 4) {
                    cache.keys.firstOrNull { it != id }?.let { cache.remove(it) }
                }
            }
            bitmap
        } finally {
            rendering.remove(id)
        }
    }

    /** Reads the two assets once. A failure is recorded, not retried on every frame. */
    private fun load(context: Context): Boolean {
        if (loaded.get()) return mesh != null && texture != null
        synchronized(this) {
            if (loaded.get()) return mesh != null && texture != null
            val parsed = runCatching {
                context.assets.open(MESH_ASSET).use { SamMesh.parse(it.readBytes()) }
            }.onFailure {
                PrismPlatform.log.error("SamBody", "Could not read $MESH_ASSET", it)
            }.getOrNull()

            val bitmap = runCatching {
                context.assets.open(TEXTURE_ASSET).use { BitmapFactory.decodeStream(it) }
            }.onFailure {
                PrismPlatform.log.error("SamBody", "Could not read $TEXTURE_ASSET", it)
            }.getOrNull()

            if (bitmap != null) {
                textureWidth = bitmap.width
                textureHeight = bitmap.height
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                texture = pixels
                bitmap.recycle()
            }
            mesh = parsed
            loaded.set(true)
            return parsed != null && texture != null
        }
    }

    private const val MESH_ASSET = "sam/sam.sammesh"
    private const val TEXTURE_ASSET = "sam/sam_diffuse.png"

    private fun key(
        width: Int,
        height: Int,
        yaw: Float,
        pitch: Float,
        zoom: Float,
        offsetX: Float,
        offsetY: Float,
    ) = "$width" + "x" + "$height:" + yaw.toInt() + ":" + pitch.toInt() + ":" +
        (zoom * 100).toInt() + ":" + offsetX.toInt() + ":" + offsetY.toInt()
}
