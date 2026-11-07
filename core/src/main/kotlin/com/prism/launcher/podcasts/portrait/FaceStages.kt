package com.prism.launcher.podcasts.portrait

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.launcher.speech.engines.OrtKit
import com.prism.launcher.podcasts.portrait.FaceMesh as M
import java.io.File
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The extra stages a face model can add to a portrait: a face detector that finds the face first (so
 * the mesh starts in the right place however the picture is framed), 3DDFA V2's 3-D fitted landmarks,
 * and a lighter base mesh (MediaPipe's quantised Face Mesh).
 */
internal object FaceStages {

    private const val TAG = "Portraits"

    /** A found face: its box and, when the detector gives them, the two eyes (image-left first). */
    class Found(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val eyeA: Pair<Float, Float>?, val eyeB: Pair<Float, Float>?) {
        /** The mesh's hint: the eyes' midpoint and their distance. */
        fun hint(): Triple<Float, Float, Float> {
            if (eyeA != null && eyeB != null) {
                val d = sqrt((eyeB.first - eyeA.first).let { it * it } + (eyeB.second - eyeA.second).let { it * it })
                return Triple((eyeA.first + eyeB.first) / 2, (eyeA.second + eyeB.second) / 2, d)
            }
            val w = x1 - x0; val h = y1 - y0
            return Triple((x0 + x1) / 2, y0 + h * 0.42f, w * 0.4f)
        }
    }

    /** [image] fitted into an [n] x [n] square from the top left (the rest black), channel-planar. */
    private fun letterbox(image: PrismImage, n: Int, map: (r: Int, g: Int, b: Int, c: Int) -> Float): Pair<FloatArray, Float> {
        val s = n.toFloat() / max(image.width, image.height)
        val out = FloatArray(3 * n * n) { i -> map(0, 0, 0, i / (n * n)) }
        val w = (image.width * s).toInt().coerceAtMost(n); val h = (image.height * s).toInt().coerceAtMost(n)
        for (y in 0 until h) for (x in 0 until w) {
            val px = image.sample((x + 0.5f) / s, (y + 0.5f) / s)
            val r = PrismImage.red(px); val g = PrismImage.green(px); val b = PrismImage.blue(px)
            for (c in 0 until 3) out[c * n * n + y * n + x] = map(r, g, b, c)
        }
        return out to s
    }

    // ── Detectors ──────────────────────────────────────────────────────────

    /** OpenCV's YuNet: BGR 0-255 at 640, three strides of score, box and five keypoints. */
    fun yunet(image: PrismImage, file: File): Found? = runCatching {
        val (input, s) = letterbox(image, 640) { r, g, b, c -> when (c) { 0 -> b; 1 -> g; else -> r }.toFloat() }
        OrtKit.session(file, 2).use { session ->
            OrtKit.floats(input, 1, 3, 640, 640).use { t ->
                session.run(mapOf(session.inputNames.first() to t)).use { r ->
                    val o = r.associate { it.key to OrtKit.read(it.value) }
                    var best: Found? = null; var bestScore = 0.5f
                    for (stride in intArrayOf(8, 16, 32)) {
                        val n = 640 / stride
                        val cls = o.getValue("cls_$stride"); val obj = o.getValue("obj_$stride"); val box = o.getValue("bbox_$stride"); val kps = o.getValue("kps_$stride")
                        for (i in cls.indices) {
                            val score = sqrt((cls[i] * obj[i]).coerceIn(0f, 1f))
                            if (score <= bestScore) continue
                            bestScore = score
                            val row = i / n; val col = i % n
                            val cx = (col + box[i * 4]) * stride; val cy = (row + box[i * 4 + 1]) * stride
                            val w = exp(box[i * 4 + 2]) * stride; val h = exp(box[i * 4 + 3]) * stride
                            fun kp(j: Int) = ((col + kps[i * 10 + j * 2]) * stride / s) to ((row + kps[i * 10 + j * 2 + 1]) * stride / s)
                            best = Found((cx - w / 2) / s, (cy - h / 2) / s, (cx + w / 2) / s, (cy + h / 2) / s, kp(0), kp(1))
                        }
                    }
                    best
                }
            }
        }
    }.onFailure { PrismPlatform.log.warn(TAG, "YuNet failed: ${it.message}") }.getOrNull()

    /** InsightFace's SCRFD: RGB (x - 127.5) / 128 at 640, two anchors a cell, distances to the box edges. */
    fun scrfd(image: PrismImage, file: File): Found? = runCatching {
        val (input, s) = letterbox(image, 640) { r, g, b, c -> (when (c) { 0 -> r; 1 -> g; else -> b } - 127.5f) / 128f }
        OrtKit.session(file, 2).use { session ->
            OrtKit.floats(input, 1, 3, 640, 640).use { t ->
                session.run(mapOf(session.inputNames.first() to t)).use { r ->
                    val outs = r.map { OrtKit.read(it.value) }
                    val keypoints = outs.size == 9
                    var best: Found? = null; var bestScore = 0.4f
                    for ((level, stride) in intArrayOf(8, 16, 32).withIndex()) {
                        val n = 640 / stride
                        val score = outs[level]; val box = outs[3 + level]; val kps = if (keypoints) outs[6 + level] else null
                        for (i in score.indices) {
                            if (score[i] <= bestScore) continue
                            bestScore = score[i]
                            val cell = i / 2; val ax = (cell % n) * stride.toFloat(); val ay = (cell / n) * stride.toFloat()
                            fun kp(j: Int) = kps?.let { k -> ((ax + k[i * 10 + j * 2] * stride) / s) to ((ay + k[i * 10 + j * 2 + 1] * stride) / s) }
                            best = Found((ax - box[i * 4] * stride) / s, (ay - box[i * 4 + 1] * stride) / s,
                                (ax + box[i * 4 + 2] * stride) / s, (ay + box[i * 4 + 3] * stride) / s, kp(0), kp(1))
                        }
                    }
                    best
                }
            }
        }
    }.onFailure { PrismPlatform.log.warn(TAG, "SCRFD failed: ${it.message}") }.getOrNull()

    /** Google's BlazeFace (with its suppression built in): RGB 0-1 at 128; box then six keypoints, eyes first. */
    fun blaze(image: PrismImage, file: File): Found? = runCatching {
        val (input, _) = letterbox(image, 128) { r, g, b, c -> when (c) { 0 -> r; 1 -> g; else -> b } / 255f }
        val side = max(image.width, image.height).toFloat()
        OrtKit.session(file, 1).use { session ->
            val inputs = mapOf(
                "image" to OrtKit.floats(input, 1, 3, 128, 128),
                "conf_threshold" to OrtKit.floats(floatArrayOf(0.5f), 1),
                "max_detections" to OrtKit.longs(longArrayOf(1), 1),
                "iou_threshold" to OrtKit.floats(floatArrayOf(0.3f), 1),
            )
            try {
                session.run(inputs).use { r ->
                    val o = OrtKit.read(r.get(0))
                    if (o.size < 16 || o[2] <= o[0]) return@use null
                    Found(o[1] * side, o[0] * side, o[3] * side, o[2] * side, (o[4] * side) to (o[5] * side), (o[6] * side) to (o[7] * side))
                }
            } finally { inputs.values.forEach { it.close() } }
        }
    }.onFailure { PrismPlatform.log.warn(TAG, "BlazeFace failed: ${it.message}") }.getOrNull()

    // ── 3DDFA V2 ───────────────────────────────────────────────────────────

    /**
     * 3DDFA V2's 68 landmarks (x, y in image pixels): the face box, enlarged and lowered as 3DDFA does,
     * at 120 px BGR (x - 127.5) / 128; 62 parameters (pose, 40 shape, 10 expression) through the Basel
     * Face Model's keypoint basis ([TddfaBasis]).
     */
    fun tddfa(image: PrismImage, base: M.Landmarks, file: File): FloatArray? = runCatching {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (i in 0 until 468) { x0 = min(x0, base.x(i)); x1 = max(x1, base.x(i)); y0 = min(y0, base.y(i)); y1 = max(y1, base.y(i)) }
        val w = x1 - x0; val h = y1 - y0; val old = (w + h) / 2
        val cx = x1 - w / 2; val cy = y1 - h / 2 + old * 0.14f; val size = old * 1.58f
        val input = FloatArray(3 * 120 * 120)
        for (y in 0 until 120) for (x in 0 until 120) {
            val px = image.sample(cx - size / 2 + (x + 0.5f) * size / 120, cy - size / 2 + (y + 0.5f) * size / 120)
            val o = y * 120 + x
            input[o] = (PrismImage.blue(px) - 127.5f) / 128f; input[14400 + o] = (PrismImage.green(px) - 127.5f) / 128f; input[28800 + o] = (PrismImage.red(px) - 127.5f) / 128f
        }
        val raw = OrtKit.session(file, 2).use { s -> OrtKit.floats(input, 1, 3, 120, 120).use { t -> s.run(mapOf("input" to t)).use { OrtKit.read(it.get(0)) } } }
        val basis = TddfaBasis.data
        val shpAt = 204; val expAt = 204 + 204 * 40; val meanAt = 204 + 204 * 50; val stdAt = meanAt + 62
        val p = FloatArray(62) { raw[it] * basis[stdAt + it] + basis[meanAt + it] }
        val out = FloatArray(136)
        for (k in 0 until 68) {
            val v = FloatArray(3) { c ->
                val row = k * 3 + c
                var acc = basis[row]
                for (j in 0 until 40) acc += basis[shpAt + row * 40 + j] * p[12 + j]
                for (j in 0 until 10) acc += basis[expAt + row * 10 + j] * p[52 + j]
                acc
            }
            val px = p[0] * v[0] + p[1] * v[1] + p[2] * v[2] + p[3]
            val py = 121f - (p[4] * v[0] + p[5] * v[1] + p[6] * v[2] + p[7])
            out[k * 2] = px * size / 120 + cx - size / 2 - 1
            out[k * 2 + 1] = py * size / 120 + cy - size / 2 - 1
        }
        out
    }.onFailure { PrismPlatform.log.warn(TAG, "3DDFA failed: ${it.message}") }.getOrNull()

    // ── MediaPipe Face Mesh (quantised) ────────────────────────────────────

    /**
     * Qualcomm's 8-bit build of MediaPipe's Face Mesh: 468 points from a 192 px crop, 2.5 MB. It has no
     * irises, so they are placed at each eye's centre, a fifth of its width across.
     */
    fun mediapipeLite(image: PrismImage, hint: Triple<Float, Float, Float>?, file: File): M.Landmarks? = runCatching {
        OrtKit.session(file, 2).use { session ->
            var cx: Float; var cy: Float; var size: Float
            if (hint != null) { cx = hint.first; cy = hint.second + hint.third * 0.45f; size = hint.third * 3.0f }
            else { cx = image.width / 2f; cy = image.height * 0.42f; size = min(image.width, image.height) * 0.75f }
            var pts = FloatArray(468 * 3)
            var score = 0f
            repeat(3) {
                val bytes = ByteArray(3 * 192 * 192)
                for (y in 0 until 192) for (x in 0 until 192) {
                    // Centred a tenth of the crop above the face's middle, as tuned against Face Mesh V2.
                    val px = image.sample(cx - size / 2 + (x + 0.5f) * size / 192, cy - 0.1f * size - size / 2 + (y + 0.5f) * size / 192)
                    val o = y * 192 + x
                    bytes[o] = PrismImage.red(px).toByte(); bytes[36864 + o] = PrismImage.green(px).toByte(); bytes[73728 + o] = PrismImage.blue(px).toByte()
                }
                ai.onnxruntime.OnnxTensor.createTensor(OrtKit.env, java.nio.ByteBuffer.wrap(bytes), longArrayOf(1, 3, 192, 192), ai.onnxruntime.OnnxJavaType.UINT8).use { t ->
                    session.run(mapOf("image" to t)).use { r ->
                        val sc = (r.get("scores").get() as ai.onnxruntime.OnnxTensor).byteBuffer
                        score = (sc.get(0).toInt() and 0xFF) * 0.00390625f
                        val lm = (r.get("landmarks").get() as ai.onnxruntime.OnnxTensor).byteBuffer
                        pts = FloatArray(468 * 3) { i -> ((lm.get(i).toInt() and 0xFF) - 50) * 0.004985911f * size + when (i % 3) { 0 -> cx - size / 2; 1 -> cy - 0.1f * size - size / 2; else -> 0f } }
                    }
                }
                var bx0 = Float.MAX_VALUE; var by0 = Float.MAX_VALUE; var bx1 = -Float.MAX_VALUE; var by1 = -Float.MAX_VALUE
                for (i in 0 until 468) { bx0 = min(bx0, pts[i * 3]); bx1 = max(bx1, pts[i * 3]); by0 = min(by0, pts[i * 3 + 1]); by1 = max(by1, pts[i * 3 + 1]) }
                cx = (bx0 + bx1) / 2; cy = (by0 + by1) / 2; size = max(bx1 - bx0, by1 - by0) * 1.5f
            }
            if (score < 0.5f) return@use null
            val out = FloatArray(478 * 3)
            System.arraycopy(pts, 0, out, 0, pts.size)
            // Irises: the centre of each eye's ring, and four points a fifth of its width out.
            for ((first, ring) in listOf(M.IRIS_A to (M.EYE_A_UPPER + M.EYE_A_LOWER), M.IRIS_B to (M.EYE_B_UPPER + M.EYE_B_LOWER))) {
                val mx = ring.map { pts[it * 3] }.average().toFloat(); val my = ring.map { pts[it * 3 + 1] }.average().toFloat()
                val width = ring.maxOf { pts[it * 3] } - ring.minOf { pts[it * 3] }
                val r = width * 0.2f
                val around = listOf(0f to 0f, r to 0f, 0f to -r, -r to 0f, 0f to r)
                around.forEachIndexed { k, (dx, dy) -> out[(first + k) * 3] = mx + dx; out[(first + k) * 3 + 1] = my + dy }
            }
            M.Landmarks(out)
        }
    }.onFailure { PrismPlatform.log.warn(TAG, "MediaPipe Lite failed: ${it.message}") }.getOrNull()
}
