package com.prism.launcher.podcasts.portrait

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.launcher.speech.KokoroInstall
import com.prism.launcher.speech.engines.OrtKit
import java.io.File
import java.net.HttpURLConnection
import kotlin.math.max
import kotlin.math.min

/**
 * Where every part of a face is in a portrait: MediaPipe's Face Mesh V2 (478 points -- the face's
 * surface, lips inside and out, eyelids, brows, jaw line and both irises -- each with its depth),
 * run through ONNX Runtime on a crop around the face, refined over three passes the way MediaPipe
 * tracks a face from frame to frame.
 */
object FaceMesh {

    private const val TAG = "Portraits"
    private const val URL = "https://huggingface.co/naklitechie/face-landmarks-onnx/resolve/main/face_landmarks.onnx"
    private const val SIZE = 4_920_995L

    fun modelFile(): File = File(File(KokoroInstall.homeDir().parentFile, "face"), "face_landmarks.onnx")

    /** Fetches the 4.9 MB model once. Null on success, else why not. */
    fun ensureModel(): String? {
        val file = modelFile()
        // A QUANTISED COPY HAS A DIFFERENT SIZE BY DESIGN. The exact-byte check below guards a
        // truncated transfer, so it cannot be relaxed for everything; the completion marker that
        // the model downloader writes after verifying the whole file is what distinguishes a
        // deliberately rewritten model from a broken one.
        if (file.isFile && file.length() > 0 &&
            File(file.parentFile, "installed.json").isFile
        ) return null
        if (file.isFile && file.length() == SIZE) return null
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        return runCatching {
            var url = URL
            var connection: HttpURLConnection
            var hops = 0
            while (true) {
                connection = (com.prism.core.Urls.of(url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false; connectTimeout = 20_000; readTimeout = 60_000
                    setRequestProperty("User-Agent", "Prism")
                }
                if (connection.responseCode in 300..399 && hops++ < 6) { url = com.prism.core.Urls.resolve(url, connection.getHeaderField("Location")).toString(); continue }
                break
            }
            if (connection.responseCode != 200) return "HTTP ${connection.responseCode}"
            connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            if (part.length() != SIZE) { part.delete(); return "the face model arrived incomplete" }
            file.delete(); part.renameTo(file)
            null
        }.getOrElse { "could not fetch the face model: ${it.message}" }
    }

    /** 478 points, x, y and depth in image pixels, or null when no face is found. */
    class Landmarks(val points: FloatArray) {
        fun x(i: Int) = points[i * 3]
        fun y(i: Int) = points[i * 3 + 1]
        fun z(i: Int) = points[i * 3 + 2]
        val count: Int get() = points.size / 3
    }

    /**
     * Finds the face in [image]. [hint] is the eyes' midpoint and distance from a coarser detector,
     * when there is one; otherwise the search starts from the picture's upper centre.
     */
    fun detect(image: PrismImage, hint: Triple<Float, Float, Float>? = null, model: File = modelFile()): Landmarks? {
        if (model == modelFile()) ensureModel()?.let { PrismPlatform.log.warn(TAG, it); return null }
        return runCatching {
            OrtKit.session(model, 2).use { session ->
                var cx: Float; var cy: Float; var size: Float
                if (hint != null) { cx = hint.first; cy = hint.second + hint.third * 0.45f; size = hint.third * 3.4f }
                else { cx = image.width / 2f; cy = image.height * 0.42f; size = min(image.width, image.height) * 0.75f }
                var best: FloatArray? = null
                var presence = 0f
                repeat(3) {
                    val (pts, p) = run(session, image, cx, cy, size)
                    best = pts; presence = p
                    var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                    for (i in 0 until 468) { x0 = min(x0, pts[i * 3]); x1 = max(x1, pts[i * 3]); y0 = min(y0, pts[i * 3 + 1]); y1 = max(y1, pts[i * 3 + 1]) }
                    cx = (x0 + x1) / 2; cy = (y0 + y1) / 2; size = max(x1 - x0, y1 - y0) * 1.5f
                }
                if (presence < 0.5f) null else best?.let { Landmarks(it) }
            }
        }.onFailure { PrismPlatform.log.error(TAG, "Face landmarks failed", it) }.getOrNull()
    }

    /** One pass: the square crop around (cx, cy), 256 x 256 RGB in 0..1, back to image pixels. */
    private fun run(session: ai.onnxruntime.OrtSession, image: PrismImage, cx: Float, cy: Float, size: Float): Pair<FloatArray, Float> {
        val n = 256
        val input = FloatArray(n * n * 3)
        val step = size / n
        for (y in 0 until n) for (x in 0 until n) {
            val px = image.sample(cx - size / 2 + (x + 0.5f) * step, cy - size / 2 + (y + 0.5f) * step)
            val o = (y * n + x) * 3
            input[o] = PrismImage.red(px) / 255f; input[o + 1] = PrismImage.green(px) / 255f; input[o + 2] = PrismImage.blue(px) / 255f
        }
        OrtKit.floats(input, 1, n.toLong(), n.toLong(), 3).use { t ->
            session.run(mapOf(session.inputNames.first() to t)).use { r ->
                val raw = OrtKit.read(r.get(0))
                val presence = OrtKit.read(r.get(1)).firstOrNull()?.let { 1f / (1f + kotlin.math.exp(-it)) } ?: 0f
                val scale = size / n
                val pts = FloatArray(478 * 3)
                for (i in 0 until 478) {
                    pts[i * 3] = raw[i * 3] * scale + cx - size / 2
                    pts[i * 3 + 1] = raw[i * 3 + 1] * scale + cy - size / 2
                    pts[i * 3 + 2] = raw[i * 3 + 2] * scale
                }
                return pts to presence
            }
        }
    }

    // ── MediaPipe's topology: the indices that name each feature ────────

    val LIPS_OUTER_UPPER = intArrayOf(61, 185, 40, 39, 37, 0, 267, 269, 270, 409, 291)
    val LIPS_OUTER_LOWER = intArrayOf(61, 146, 91, 181, 84, 17, 314, 405, 321, 375, 291)
    val LIPS_INNER_UPPER = intArrayOf(78, 191, 80, 81, 82, 13, 312, 311, 310, 415, 308)
    val LIPS_INNER_LOWER = intArrayOf(78, 95, 88, 178, 87, 14, 317, 402, 318, 324, 308)
    /** Image-left eye (the subject's right): upper lid corner to corner, lower lid corner to corner. */
    val EYE_A_UPPER = intArrayOf(33, 246, 161, 160, 159, 158, 157, 173, 133)
    val EYE_A_LOWER = intArrayOf(33, 7, 163, 144, 145, 153, 154, 155, 133)
    val EYE_B_UPPER = intArrayOf(263, 466, 388, 387, 386, 385, 384, 398, 362)
    val EYE_B_LOWER = intArrayOf(263, 249, 390, 373, 374, 380, 381, 382, 362)
    val BROW_A = intArrayOf(70, 63, 105, 66, 107, 46, 53, 52, 65, 55)
    val BROW_B = intArrayOf(300, 293, 334, 296, 336, 276, 283, 282, 295, 285)
    val JAW = intArrayOf(234, 93, 132, 58, 172, 136, 150, 149, 176, 148, 152, 377, 400, 378, 379, 365, 397, 288, 361, 323, 454)
    val FACE_OVAL = intArrayOf(10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149,
        150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109)
    const val IRIS_A = 468
    const val IRIS_B = 473
    const val CHIN = 152
    const val NOSE_TIP = 1
    val NOSTRILS = intArrayOf(98, 327, 129, 358, 64, 294)
    val CHEEKS = intArrayOf(50, 280, 205, 425, 187, 411)
}
