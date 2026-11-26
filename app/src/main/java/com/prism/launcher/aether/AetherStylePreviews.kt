package com.prism.launcher.aether

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.LruCache
import com.prism.launcher.PrismLogger
import com.prism.launcher.aether.look.AetherStyles
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pictures of Aether wearing each prebuilt style, for the wardrobe's style strip.
 *
 * Each picture is a real render: a second [AetherScanRenderer] in an off-screen OpenGL ES 3 context
 * on its own thread builds the style's look (her reshaped body, the garments and the hair, exactly as
 * the wardrobe would) and draws one frame at a fixed moment of her idle, which is read back and kept
 * on disk. So a style is rendered once per install; afterwards its picture loads from the cache.
 *
 * Requests are served newest first, so the cards the person is looking at are drawn before the ones
 * they scrolled past.
 */
class AetherStylePreviews(context: Context) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("aether-style-previews").apply { start() }
    private val worker = Handler(thread.looper)
    private val memory = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pending = LinkedHashMap<String, Pair<AetherStyles.Style, (Bitmap) -> Unit>>()
    private val dir = File(app.cacheDir, "aether_styles").apply { mkdirs() }

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var renderer: AetherScanRenderer? = null
    private var ready = false
    @Volatile private var closed = false

    /** The cached picture of [style], or null while it is being made (then [onReady] is called on the main thread). */
    fun request(style: AetherStyles.Style, onReady: (Bitmap) -> Unit): Bitmap? {
        memory.get(style.id)?.let { return it }
        synchronized(pending) {
            pending.remove(style.id)
            pending[style.id] = style to onReady
        }
        worker.post { drain() }
        return null
    }

    fun close() {
        closed = true
        synchronized(pending) { pending.clear() }
        worker.post {
            teardown()
            thread.quitSafely()
        }
    }

    private fun drain() {
        while (!closed) {
            val next = synchronized(pending) {
                val last = pending.entries.lastOrNull()
                if (last == null) {
                    // Nothing left to draw: hand the renderer back. It holds a shaped body mesh (two
                    // 33 MB float arrays while it builds one) and its own city, and the wardrobe is
                    // open on top of the conversation's own renderer -- two of those together were
                    // enough to exhaust a 512 MB heap and die in the other thread's body upload.
                    // The next card scrolls into view reloads it, which is what a preview costs.
                    teardown()
                    return
                }
                pending.remove(last.key)
                last.value
            }
            val (style, onReady) = next
            val bitmap = runCatching { cached(style) ?: render(style) }
                .onFailure { PrismLogger.logWarning("AetherStylePreviews", "Preview of ${style.name} failed: ${it.message}") }
                .getOrNull() ?: continue
            memory.put(style.id, bitmap)
            main.post { if (!closed) onReady(bitmap) }
        }
    }

    private fun file(style: AetherStyles.Style) = File(dir, "v1_${style.id}_${style.look.hashCode().toUInt()}.webp")

    private fun cached(style: AetherStyles.Style): Bitmap? {
        val f = file(style)
        return if (f.isFile) BitmapFactory.decodeFile(f.absolutePath) else null
    }

    private fun render(style: AetherStyles.Style): Bitmap? {
        if (!ready && !setup()) return null
        val r = renderer ?: return null
        r.setLook(style.look)
        r.onSurfaceChanged(null, WIDTH, HEIGHT)
        // The first frame uploads the body and the look; the second draws them.
        r.onDrawFrame(null)
        r.onDrawFrame(null)
        GLES30.glFinish()
        val buffer = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, WIDTH, HEIGHT, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
        buffer.rewind()
        val raw = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(buffer)
        // GL's rows run bottom to top.
        val bitmap = Bitmap.createBitmap(raw, 0, 0, WIDTH, HEIGHT, Matrix().apply { preScale(1f, -1f) }, false)
        raw.recycle()
        runCatching {
            val f = file(style)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 88, it) }
            tmp.renameTo(f)
        }
        return bitmap
    }

    private fun setup(): Boolean {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
        fun choose(samples: Int): EGLConfig? {
            val attributes = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 24, EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL14.EGL_SAMPLES, samples,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            return if (EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) configs[0] else null
        }
        // Smooth edges where the driver gives a multisampled pbuffer; plain otherwise.
        val config = choose(4) ?: choose(0) ?: return false
        eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false
        surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, WIDTH, EGL14.EGL_HEIGHT, HEIGHT, EGL14.EGL_NONE), 0)
        if (surface == EGL14.EGL_NO_SURFACE) return false
        if (!EGL14.eglMakeCurrent(display, surface, surface, eglContext)) return false
        val r = AetherScanRenderer(app)
        r.fullBody = true
        r.frozenSeconds = STILL_AT_SECONDS
        r.setClearColour(BACKDROP)
        r.onSurfaceCreated(null, null)
        renderer = r
        ready = true
        return true
    }

    private fun teardown() {
        renderer = null
        ready = false
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        surface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
    }

    companion object {
        const val WIDTH = 300
        const val HEIGHT = 450
        /** After her arrival has settled and between blinks. */
        private const val STILL_AT_SECONDS = 4f
        private const val BACKDROP = 0xFFE9E4DE.toInt()
    }
}
