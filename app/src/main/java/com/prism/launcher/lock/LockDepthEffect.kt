package com.prism.launcher.lock

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.View
import com.prism.launcher.PrismLogger
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The lock screen's depth effect: the wallpaper's subject stands in front of the clock, the way iOS
 * does it -- in front of the time, behind the date, the widgets and the controls.
 *
 * - **Segmentation decides the subject.** U2Netp, a 4.4 MB salient-object network, produces the
 *   soft matte for people, animals and objects.
 * - **Depth only refines it.** Depth Anything V2 (small, int8, 26 MB) trims what the segmenter
 *   claimed but that sits well behind the subject, and stands in for the segmenter when that model
 *   is missing. It never ADDS regions: "near" in almost every photo means the ground or the bottom of
 *   the frame, and adding those put whole bands of the picture over the clock and the widgets.
 * - **The cutout lives in the wallpaper's own frame** and is centre-cropped at draw time against
 *   the view's real size, exactly as the wallpaper's ImageView is, so the two always line up.
 * - **Layering is the host's job:** wallpaper, clock, this layer, then date, widgets and controls.
 *
 * Everything runs on the phone; the models are downloaded once and the finished cutout is cached
 * per wallpaper, so every later lock only decodes one PNG.
 */
object LockDepthEffect {

    private const val TAG = "PrismLockDepth"
    // Bump whenever the matte composition changes. The cached PNG is the finished layer, so an
    // old entry would keep showing the old cutout even after the code that makes it improved.
    private const val CACHE_VERSION = 6
    private const val SUBJECT_SIZE = 320
    private const val DEPTH_SIZE = 392
    private const val SUBJECT_URL =
        "https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx"
    private const val DEPTH_URL =
        "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model_quantized.onnx"
    private const val MIN_SUBJECT_BYTES = 3_000_000L
    private const val MIN_DEPTH_BYTES = 20_000_000L
    private const val MAX_CACHE_ENTRIES = 4

    @Volatile private var preparing = false
    @Volatile private var lastError: String? = null
    @Volatile private var status: String = ""

    @Volatile private var subjectNet: OrtSession? = null
    @Volatile private var depthNet: OrtSession? = null
    private val sessionLock = Any()

    private class Mask(val width: Int, val height: Int, val values: FloatArray)

    fun modelDirectory(context: Context): File =
        File(context.filesDir, "lockdepth").apply { mkdirs() }

    private fun subjectFile(context: Context) =
        File(modelDirectory(context), "u2netp.onnx")

    private fun depthFile(context: Context) =
        File(modelDirectory(context), "depth-anything-v2-small-int8.onnx")

    fun subjectReady(context: Context): Boolean =
        subjectFile(context).let { it.isFile && it.length() > MIN_SUBJECT_BYTES }

    fun depthReady(context: Context): Boolean =
        depthFile(context).let { it.isFile && it.length() > MIN_DEPTH_BYTES }

    /** One line for the Settings row. Never starts a download by itself. */
    fun summary(context: Context): String = when {
        subjectReady(context) && depthReady(context) -> "On-device depth and subject models are ready."
        preparing -> status.ifBlank { "Preparing the on-device models…" }
        subjectReady(context) && !depthReady(context) ->
            "Subject segmentation is ready; depth refinement still needs about 26 MB."
        lastError != null -> "The depth effect's models are not ready: $lastError"
        else -> "The first use downloads about 31 MB of on-device models."
    }

    /**
     * Downloads whichever model is missing, once. Safe to call from any thread; the callback runs
     * on the main thread. A failure leaves [lastError] set and allows a later retry.
     */
    fun prepareAsync(context: Context, onDone: ((Boolean, String) -> Unit)? = null) {
        synchronized(this) {
            if (preparing) return
            if (subjectReady(context) && depthReady(context)) {
                status = "Ready."
                onDone?.let { callback ->
                    Handler(Looper.getMainLooper()).post {
                        callback(true, "Depth effect models are ready.")
                    }
                }
                return
            }
            preparing = true
            lastError = null
            status = "Preparing the on-device models…"
        }

        val app = context.applicationContext
        Thread({
            val subject = if (subjectReady(app)) true else ensure(subjectFile(app), SUBJECT_URL, MIN_SUBJECT_BYTES)
            val depth = if (depthReady(app)) true else ensure(depthFile(app), DEPTH_URL, MIN_DEPTH_BYTES)
            val message = when {
                subject && depth -> "Depth effect ready: on-device depth and subject models are downloaded."
                subject -> "Subject segmentation is ready. The depth model could not be downloaded: $lastError"
                depth -> "The depth model is ready, but subject segmentation could not be downloaded: $lastError"
                else -> "The depth effect's models could not be downloaded: $lastError"
            }
            synchronized(this) {
                preparing = false
                status = message
            }
            PrismLogger.logInfo(TAG, message)
            Handler(Looper.getMainLooper()).post { onDone?.invoke(subject || depth, message) }
        }, "prism-lock-depth-models").apply { isDaemon = true }.start()
    }

    private fun ensure(file: File, url: String, minimum: Long): Boolean {
        if (file.isFile && file.length() > minimum) return true
        return runCatching {
            download(file, url, minimum)
            true
        }.onFailure {
            lastError = it.message ?: it.javaClass.simpleName
            PrismLogger.logInfo(TAG, "Could not download ${file.name}: $lastError")
        }.getOrDefault(false)
    }

    private fun download(target: File, url: String, minimum: Long) {
        target.parentFile?.mkdirs()
        val partial = File(target.path + ".part")
        partial.delete()
        var connection: HttpURLConnection? = null
        try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 20_000
            connection.readTimeout = 120_000
            connection.setRequestProperty("User-Agent", "Prism-Android")
            val code = connection.responseCode
            if (code !in 200..299) error("HTTP $code")
            val total = connection.contentLengthLong
            var copied = 0L
            val buffer = ByteArray(256 * 1024)
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        status = if (total > 0) {
                            "Downloading depth effect models… ${(copied * 100 / total)}%"
                        } else {
                            "Downloading depth effect models… ${copied / (1024 * 1024)} MB"
                        }
                    }
                }
            }
            check(partial.length() > minimum) {
                "the download was only ${partial.length()} bytes"
            }
            target.delete()
            check(partial.renameTo(target)) { "could not move the model into place" }
        } finally {
            partial.delete()
            connection?.disconnect()
        }
    }

    /**
     * The view for one lock screen. Returns immediately; the matte appears when it is ready.
     * A transparent, non-interactive view until then (or for good, when the models are missing).
     */
    fun attach(context: Context, wallpaper: Bitmap): DepthLayerView {
        val view = DepthLayerView(context)
        val app = context.applicationContext
        // KEYED BY THE SYSTEM'S LOCK WALLPAPER ID when there is one. The lock screen decodes the
        // photo in full and the editor's preview at half size; a key made from the pixels differed
        // between the two, so the preview built a cutout of its own instead of showing the lock's.
        val key = attachKey(app, wallpaper)
        loadCutout(File(cacheDirectory(app), "$key.png"))?.let { cached ->
            view.setCutout(cached)
            return view
        }

        val canSegment = subjectReady(app)
        val canDepth = depthReady(app)
        if (!canSegment && !canDepth) {
            // There is nothing to cut out yet. The download starts now; the next lock uses it.
            prepareAsync(app)
            return view
        }
        if (!canSegment || !canDepth) prepareAsync(app)

        Thread({
            runCatching {
                val built = build(app, wallpaper, key)
                if (built != null) Handler(Looper.getMainLooper()).post { view.setCutout(built) }
            }.onFailure {
                PrismLogger.logInfo(TAG, "Depth effect skipped (${it.javaClass.simpleName}: ${it.message})")
            }
        }, "prism-lock-depth-build").apply { isDaemon = true }.start()
        return view
    }

    /**
     * Finds the foreground objects of the lock wallpaper that was just set, in the background, so
     * the very first lock already has them. Called when the user picks a lock wallpaper; reads the
     * picture back from the system exactly as the lock screen will, so the cache key matches.
     */
    fun prepareLockWallpaper(context: Context) {
        val app = context.applicationContext
        if (!com.prism.launcher.PrismSettings.getLockDepthEffect()) return
        Thread({
            runCatching {
                if (!subjectReady(app) && !depthReady(app)) {
                    prepareAsync(app)
                    return@runCatching
                }
                val manager = android.app.WallpaperManager.getInstance(app)
                val wallpaper = manager.getWallpaperFile(android.app.WallpaperManager.FLAG_LOCK)
                    ?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor) }
                    ?: return@runCatching
                attachKey(app, wallpaper).let { key ->
                    if (!File(cacheDirectory(app), "$key.png").isFile) build(app, wallpaper, key)
                }
                PrismLogger.logInfo(TAG, "Foreground objects prepared for the new lock wallpaper.")
            }.onFailure { PrismLogger.logInfo(TAG, "Could not prepare the lock wallpaper: ${it.message}") }
        }, "prism-lock-depth-prepare").apply { isDaemon = true }.start()
    }

    private fun attachKey(app: Context, wallpaper: Bitmap): String = lockStamp(app)?.let { stamp ->
        MessageDigest.getInstance("SHA-1")
            .digest("$CACHE_VERSION lock $stamp ${wallpaper.width * 1000 / wallpaper.height.coerceAtLeast(1)}".toByteArray())
            .joinToString("") { "%02x".format(it) }
    } ?: cacheKey(wallpaper)

    private fun build(context: Context, wallpaper: Bitmap, key: String): Bitmap? {
        val started = System.currentTimeMillis()
        val subject = subjectMask(context, wallpaper)
        val depth = depthMap(context, wallpaper)
        if (subject == null && depth == null) {
            PrismLogger.logInfo(TAG, "Neither subject nor depth produced a usable mask.")
            return null
        }
        val cutout = makeCutout(wallpaper, subject, depth) ?: return null
        val directory = cacheDirectory(context)
        saveCutout(File(directory, "$key.png"), cutout)
        trimCache(directory)
        PrismLogger.logInfo(
            TAG,
            "Depth effect built in ${System.currentTimeMillis() - started} ms " +
                "(${cutout.width}x${cutout.height}, subject=${subject != null}, depth=${depth != null}).",
        )
        return cutout
    }

    // ── Segmentation and depth ─────────────────────────────────────────────

    private fun subjectMask(context: Context, wallpaper: Bitmap): Mask? {
        val session = subjectSession(context) ?: return null
        val input = tensor(wallpaper, SUBJECT_SIZE)
        val pixels = infer(session, input, longArrayOf(1, 3, SUBJECT_SIZE.toLong(), SUBJECT_SIZE.toLong()))
        val count = SUBJECT_SIZE * SUBJECT_SIZE
        if (pixels.size < count) return null

        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        for (index in 0 until count) {
            val value = pixels[index]
            if (value.isFinite()) {
                if (value < low) low = value
                if (value > high) high = value
            }
        }
        if (!(high > low + 1e-6f)) return null

        val mask = FloatArray(count) { index -> ((pixels[index] - low) / (high - low)).coerceIn(0f, 1f) }
        val coverage = mask.count { it > 0.5f }.toFloat() / count
        if (coverage < 0.01f || coverage > 0.96f) return null
        return Mask(SUBJECT_SIZE, SUBJECT_SIZE, mask)
    }

    /**
     * Depth Anything returns relative inverse depth: larger values are nearer. Normalised by the
     * 1st/99th percentiles to suppress outliers.
     */
    private fun depthMap(context: Context, wallpaper: Bitmap): Mask? {
        val session = depthSession(context) ?: return null
        val input = tensor(wallpaper, DEPTH_SIZE)
        val pixels = infer(session, input, longArrayOf(1, 3, DEPTH_SIZE.toLong(), DEPTH_SIZE.toLong()))
        val count = DEPTH_SIZE * DEPTH_SIZE
        if (pixels.size < count) return null

        val sorted = pixels.copyOf(count)
        sorted.sort()
        val low = sorted[(count * 0.01f).toInt().coerceIn(0, count - 1)]
        val high = sorted[(count * 0.99f).toInt().coerceIn(0, count - 1)]
        if (!(high > low + 1e-6f)) return null
        val normalised = FloatArray(count) { index ->
            ((pixels[index] - low) / (high - low)).coerceIn(0f, 1f)
        }
        return Mask(DEPTH_SIZE, DEPTH_SIZE, normalised)
    }

    /** ImageNet-normalised RGB planes, which is the input both networks were trained with. */
    private fun tensor(bitmap: Bitmap, size: Int): FloatArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)
        if (scaled !== bitmap) scaled.recycle()

        val count = size * size
        val data = FloatArray(count * 3)
        for (index in 0 until count) {
            val color = pixels[index]
            val red = ((color shr 16) and 0xFF) / 255f
            val green = ((color shr 8) and 0xFF) / 255f
            val blue = (color and 0xFF) / 255f
            data[index] = (red - 0.485f) / 0.229f
            data[count + index] = (green - 0.456f) / 0.224f
            data[2 * count + index] = (blue - 0.406f) / 0.225f
        }
        return data
    }

    private fun infer(session: OrtSession, data: FloatArray, shape: LongArray): FloatArray {
        val environment = OrtEnvironment.getEnvironment()
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val output = result.get(0) as OnnxTensor
                val buffer = output.floatBuffer
                return FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }
    }

    private fun subjectSession(context: Context): OrtSession? {
        subjectNet?.let { return it }
        return synchronized(sessionLock) {
            subjectNet ?: openSession(subjectFile(context))?.also { subjectNet = it }
        }
    }

    private fun depthSession(context: Context): OrtSession? {
        depthNet?.let { return it }
        return synchronized(sessionLock) {
            depthNet ?: openSession(depthFile(context))?.also { depthNet = it }
        }
    }

    private fun openSession(file: File): OrtSession? = runCatching {
        if (!file.isFile) return null
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        OrtEnvironment.getEnvironment().createSession(file.absolutePath, options)
    }.onFailure {
        PrismLogger.logInfo(TAG, "Could not load ${file.name}: ${it.message}")
    }.getOrNull()

    // ── The matte ──────────────────────────────────────────────────────────

    /**
     * The subject alone, transparent everywhere else, IN THE WALLPAPER'S OWN FRAME.
     *
     * NOT CROPPED TO THE SCREEN. The old cutout was cropped and scaled to the display metrics,
     * which on a lock screen that hides the system bars is 2115 px tall while the window is 2340:
     * the cutout was stretched ~10% against the photo beneath it. The layer now crops at draw time
     * with the same centre-crop the wallpaper's ImageView uses, so the two cannot disagree.
     */
    private fun makeCutout(wallpaper: Bitmap, subject: Mask?, depth: Mask?): Bitmap? {
        val workWidth = min(1080, max(1, wallpaper.width))
        val workHeight = (workWidth.toFloat() * wallpaper.height / wallpaper.width).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(wallpaper, workWidth, workHeight, true)
        val pixels = IntArray(workWidth * workHeight)
        scaled.getPixels(pixels, 0, workWidth, 0, 0, workWidth, workHeight)
        if (scaled !== wallpaper) scaled.recycle()

        // The subject's typical depth, for trimming background the segmenter swept in with it.
        val subjectDepth = if (subject != null && depth != null) {
            val values = ArrayList<Float>()
            for (y in 0 until subject.height) for (x in 0 until subject.width) {
                if (subject.values[y * subject.width + x] > 0.6f) {
                    values += sample(depth.values, depth.width, depth.height, (x + 0.5f) / subject.width, (y + 0.5f) / subject.height)
                }
            }
            if (values.size > 50) values.sorted()[values.size / 2] else null
        } else {
            null
        }

        // EVERY FOREGROUND OBJECT, NOT ONE SUBJECT. The segmenter finds salient things (a person, an
        // animal, a building); the depth map adds every other object that stands clearly nearer
        // than the scene's background, wherever it is and whatever is behind it. See [objects].
        val objects = depth?.let { objects(it) }

        var covered = 0
        for (y in 0 until workHeight) {
            val v = (y + 0.5f) / workHeight
            for (x in 0 until workWidth) {
                val u = (x + 0.5f) / workWidth
                var a = if (subject != null) {
                    sample(subject.values, subject.width, subject.height, u, v)
                } else {
                    smoothstep(0.55f, 0.85f, sample(depth!!.values, depth.width, depth.height, u, v))
                }
                if (subjectDepth != null && depth != null && a > 0f) {
                    a *= smoothstep(subjectDepth - 0.38f, subjectDepth - 0.18f, sample(depth.values, depth.width, depth.height, u, v))
                }
                if (objects != null) {
                    a = max(a, sample(objects.values, objects.width, objects.height, u, v))
                }
                // Crisp but anti-aliased: the mask is 320 px upscaled, so a hard threshold would
                // staircase and a raw ramp would leave a halo of background around the subject.
                val alpha = smoothstep(0.3f, 0.7f, a)
                val index = y * workWidth + x
                if (alpha <= 0.01f) {
                    pixels[index] = 0
                } else {
                    if (alpha > 0.5f) covered++
                    pixels[index] = (pixels[index] and 0x00FFFFFF) or ((alpha * 255f).roundToInt().coerceIn(0, 255) shl 24)
                }
            }
        }
        if (covered < workWidth * workHeight * 0.005f) return null
        return Bitmap.createBitmap(workWidth, workHeight, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, workWidth, 0, 0, workWidth, workHeight)
        }
    }

    /**
     * True when the upper part of the photo is mostly "infinitely far" -- sky, open water, fog. Depth
     * Anything puts those at the bottom of its range, and the range is normalised to percentiles,
     * so a real sky reads as near zero across a wide band of the top of the frame.
     */
    /**
     * The objects that stand in front of the scene's background, from the depth map alone, in the
     * depth map's own grid.
     *
     * - **Background is found per photo**, by Otsu's split of the depth histogram: the level that
     *   best separates "far" from "near" in this picture -- a wall, a street, the sea, fog -- rather
     *   than a fixed number that only suits skies. A photo whose depths do not split cleanly (one
     *   continuous slope) contributes nothing here and is left to the segmenter.
     * - **Open sky** is exactly zero to Depth Anything; when the top of the photo has it, anything
     *   above zero is in front of it (measured: a far mountain 0.04-0.26 raw, against 5.2 for the
     *   nearest rocks -- a fraction of the range would have called the peak sky).
     * - **Floors, ground, water and ceilings are surfaces, not objects.** Their depth changes steadily
     *   from top to bottom of the frame; an object standing up is at much the same depth along its
     *   height. Without this the near ground at the bottom of nearly every photo became "foreground"
     *   and hid the widgets placed over it.
     */
    private fun objects(depth: Mask): Mask {
        val w = depth.width
        val h = depth.height
        val d = depth.values
        // Vertical depth slope, in "full depth range per image height", smoothed.
        val k = 8
        val slope = FloatArray(w * h)
        for (y in 0 until h) {
            val above = (y - k).coerceAtLeast(0)
            val below = (y + k).coerceAtMost(h - 1)
            for (x in 0 until w) slope[y * w + x] = (d[below * w + x] - d[above * w + x]) / (2 * k) * h
        }
        val surface = boxBlur(slope, w, h, 4)
        for (i in surface.indices) surface[i] = smoothstep(0.7f, 1.3f, kotlin.math.abs(surface[i]))

        // Otsu over 128 bins.
        val bins = 128
        val hist = IntArray(bins)
        for (value in d) hist[(value * (bins - 1)).roundToInt().coerceIn(0, bins - 1)]++
        val total = d.size.toFloat()
        var meanAll = 0f
        for (i in 0 until bins) meanAll += (i + 0.5f) / bins * hist[i] / total
        var weight = 0f
        var mean = 0f
        var best = 0f
        var split = 0.5f
        for (i in 0 until bins) {
            val p = hist[i] / total
            weight += p
            mean += p * (i + 0.5f) / bins
            if (weight <= 0f || weight >= 1f) continue
            val between = (meanAll * weight - mean).let { it * it } / (weight * (1 - weight))
            if (between > best) { best = between; split = (i + 0.5f) / bins }
        }
        var variance = 0f
        for (i in 0 until bins) variance += ((i + 0.5f) / bins - meanAll).let { it * it } * hist[i] / total
        val separable = variance > 0f && best / variance > 0.55f
        val sky = hasSky(depth)

        val out = FloatArray(w * h) { i ->
            val v = d[i]
            val near = if (separable) smoothstep(split, split + 0.12f, v) else 0f
            val beforeSky = if (sky) smoothstep(0.003f, 0.015f, v) else 0f
            max(near, beforeSky) * (1f - surface[i])
        }
        PrismLogger.logInfo(TAG, "Depth objects: background split ${"%.2f".format(split)}, separable=$separable, sky=$sky.")
        return Mask(w, h, out)
    }

    /** Mean over a (2r+1)^2 box, with clamped edges, through an integral image. */
    private fun boxBlur(values: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val integral = DoubleArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0.0
            for (x in 0 until w) {
                row += values[y * w + x]
                integral[(y + 1) * (w + 1) + x + 1] = integral[y * (w + 1) + x + 1] + row
            }
        }
        return FloatArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val x0 = (x - r).coerceAtLeast(0)
            val y0 = (y - r).coerceAtLeast(0)
            val x1 = (x + r + 1).coerceAtMost(w)
            val y1 = (y + r + 1).coerceAtMost(h)
            val sum = integral[y1 * (w + 1) + x1] - integral[y0 * (w + 1) + x1] - integral[y1 * (w + 1) + x0] + integral[y0 * (w + 1) + x0]
            (sum / ((x1 - x0) * (y1 - y0))).toFloat()
        }
    }

    private fun hasSky(depth: Mask): Boolean {
        val rows = (depth.height * 0.35f).toInt().coerceAtLeast(1)
        var far = 0
        for (y in 0 until rows) for (x in 0 until depth.width) {
            if (depth.values[y * depth.width + x] < 0.003f) far++
        }
        return far > rows * depth.width * 0.25f
    }

    /** Hermite interpolation, used for both soft masks and their edges. */
    private fun smoothstep(edge0: Float, edge1: Float, value: Float): Float {
        if (edge1 <= edge0) return if (value >= edge1) 1f else 0f
        val t = ((value - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Bilinear sample of a normalised scalar field. */
    private fun sample(values: FloatArray, width: Int, height: Int, u: Float, v: Float): Float {
        if (width <= 0 || height <= 0 || values.isEmpty()) return 0.5f
        val x = (u.coerceIn(0f, 0.999999f) * width - 0.5f)
        val y = (v.coerceIn(0f, 0.999999f) * height - 0.5f)
        val x0 = floor(x).toInt().coerceIn(0, width - 1)
        val y0 = floor(y).toInt().coerceIn(0, height - 1)
        val x1 = (x0 + 1).coerceAtMost(width - 1)
        val y1 = (y0 + 1).coerceAtMost(height - 1)
        val fx = (x - x0).coerceIn(0f, 1f)
        val fy = (y - y0).coerceIn(0f, 1f)
        val top = values[y0 * width + x0] * (1 - fx) + values[y0 * width + x1] * fx
        val bottom = values[y1 * width + x0] * (1 - fx) + values[y1 * width + x1] * fx
        return top * (1 - fy) + bottom * fy
    }

    // ── Cache ──────────────────────────────────────────────────────────────

    private fun cacheDirectory(context: Context): File =
        File(context.cacheDir, "lockdepth").apply { mkdirs() }

    /** The lock wallpaper's system id: it changes every time a lock wallpaper is applied. */
    private fun lockStamp(context: Context): Int? = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            android.app.WallpaperManager.getInstance(context)
                .getWallpaperId(android.app.WallpaperManager.FLAG_LOCK)
                .takeIf { it > 0 }
        } else {
            null
        }
    }.getOrNull()

    private fun cacheKey(wallpaper: Bitmap): String {
        val thumbnail = Bitmap.createScaledBitmap(wallpaper, 64, 64, true)
        val pixels = IntArray(64 * 64)
        thumbnail.getPixels(pixels, 0, 64, 0, 0, 64, 64)
        if (thumbnail !== wallpaper) thumbnail.recycle()

        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(CACHE_VERSION.toString().toByteArray())
        digest.update("${wallpaper.width}x${wallpaper.height}".toByteArray())
        val bytes = ByteArray(pixels.size * 4)
        for (index in pixels.indices) {
            val pixel = pixels[index]
            bytes[index * 4] = (pixel shr 24).toByte()
            bytes[index * 4 + 1] = (pixel shr 16).toByte()
            bytes[index * 4 + 2] = (pixel shr 8).toByte()
            bytes[index * 4 + 3] = pixel.toByte()
        }
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun saveCutout(png: File, cutout: Bitmap) {
        val partial = File(png.path + ".part")
        FileOutputStream(partial).use { stream ->
            check(cutout.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "could not encode the depth matte" }
        }
        png.delete()
        partial.renameTo(png)
    }

    private fun loadCutout(png: File): Bitmap? {
        if (!png.isFile) return null
        return runCatching { BitmapFactory.decodeFile(png.absolutePath) }
            .onFailure { png.delete() }
            .getOrNull()
    }

    private fun trimCache(directory: File) {
        // The old format's depth grids have no use any more.
        directory.listFiles()?.filter { it.isFile && it.name.endsWith(".depth") }?.forEach { it.delete() }
        directory.listFiles { file -> file.isFile && file.name.endsWith(".png") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_CACHE_ENTRIES)
            ?.forEach { it.delete() }
    }
}


/**
 * The wallpaper's foreground objects, in front of the lock widgets and behind the controls.
 *
 * Drawn with exactly the centre-crop the wallpaper's ImageView uses, against this view's own size,
 * so the cutout sits pixel-for-pixel on the photo beneath it. Whatever part of a widget an object
 * overlaps is therefore hidden behind that object -- any widget, not only the clock -- exactly as on
 * iOS.
 *
 * A WIDGET THE OBJECTS WOULD SWALLOW STAYS IN FRONT. Where a widget would be almost entirely hidden
 * (or, for the clock, would lose a whole digit or most of the time), the cutout is cut away over that
 * widget's box, which lets the widget beneath show through untouched. Every other widget keeps the
 * effect, so one unreadable widget no longer switches the whole effect off.
 */
class DepthLayerView(context: Context) : View(context) {

    /** A widget the foreground may pass in front of, in this view's coordinates. */
    class Target(val rect: RectF, val clock: Boolean = false, val characters: Int = 5)

    private var cutout: Bitmap? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()

    /** Every widget on the lock screen, supplied by the host at draw time. */
    var targets: (() -> List<Target>)? = null

    /** Called when the cutout arrives, for hosts that draw this view themselves (the editor). */
    var onReady: (() -> Unit)? = null

    private var verdictKey = ""
    private var protectedRects: List<RectF> = emptyList()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
    }

    fun setCutout(bitmap: Bitmap) {
        cutout = bitmap
        verdictKey = ""
        invalidate()
        onReady?.invoke()
    }

    private fun place(source: Bitmap, w: Float, h: Float) {
        val scale = max(w / source.width, h / source.height)
        val dw = source.width * scale
        val dh = source.height * scale
        destination.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
    }

    /** Fraction of [rect] the foreground covers, sampled on a grid. */
    private fun coverage(source: Bitmap, rect: RectF): Float {
        if (rect.width() <= 1f || rect.height() <= 1f) return 0f
        var hit = 0
        var total = 0
        val cols = 40
        val rows = 14
        for (r in 0 until rows) for (c in 0 until cols) {
            val x = rect.left + (c + 0.5f) / cols * rect.width()
            val y = rect.top + (r + 0.5f) / rows * rect.height()
            val bx = ((x - destination.left) / destination.width() * source.width).toInt()
            val by = ((y - destination.top) / destination.height() * source.height).toInt()
            total++
            if (bx in 0 until source.width && by in 0 until source.height && (source.getPixel(bx, by) ushr 24) > 128) hit++
        }
        return if (total == 0) 0f else hit.toFloat() / total
    }

    /** True when the objects would leave [target] unusable, so it must stay in front of them. */
    private fun swallowed(source: Bitmap, target: Target): Boolean {
        val all = coverage(source, target.rect)
        if (!target.clock) return all > 0.85f
        // The time: a digit hidden outright ("·37") or most of the digits is no longer a time.
        val slices = target.characters.coerceAtLeast(1)
        val worst = (0 until slices).maxOf { i ->
            val l = target.rect.left + target.rect.width() * i / slices
            coverage(source, RectF(l, target.rect.top, l + target.rect.width() / slices, target.rect.bottom))
        }
        return all > 0.6f || worst > 0.95f
    }

    override fun onDraw(canvas: Canvas) {
        val source = cutout ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        place(source, w, h)
        val list = targets?.invoke().orEmpty()
        val key = "${w}x$h ${list.joinToString { it.rect.toShortString() }} ${System.identityHashCode(source)}"
        if (key != verdictKey) {
            verdictKey = key
            val kept = list.filter { swallowed(source, it) }
            protectedRects = kept.map { RectF(it.rect).apply { inset(-4f, -4f) } }
            PrismLogger.logInfo(
                "PrismLockDepth",
                "Foreground over ${list.size} widget(s): " + list.joinToString { t ->
                    "${if (t.clock) "clock" else "widget"} ${(coverage(source, t.rect) * 100).roundToInt()}%" +
                        if (t in kept) " (kept in front)" else ""
                },
            )
        }
        canvas.save()
        protectedRects.forEach { canvas.clipOutRect(it) }
        canvas.drawBitmap(source, null, destination, paint)
        canvas.restore()
    }
}
