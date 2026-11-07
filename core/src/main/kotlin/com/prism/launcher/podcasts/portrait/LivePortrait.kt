package com.prism.launcher.podcasts.portrait

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.launcher.speech.engines.OrtKit
import com.prism.launcher.podcasts.portrait.FaceMesh as M
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Kuaishou's LivePortrait, run once per portrait to re-render it with the mouth open and with the
 * eyes closed -- the person's own teeth, tongue and lids, for the rig to draw from.
 *
 * The pipeline, as LivePortrait's own: a square crop 2.3 times the face (raised by an eighth) at
 * 256 px; appearance features (a 32 x 16 x 64 x 64 volume) and motion (head pose as 66-bin
 * classifications, translation, expression and scale over 21 implicit 3-D keypoints); the source
 * keypoints x_s = scale * (kp R + exp) + t; eye and lip retargeting networks that move them to a
 * target openness (measured on LivePortrait's 203-point landmarks); the stitching network; the
 * warping network over the feature volume; and the SPADE generator, 512 px back out, pasted into the
 * portrait with a feathered edge.
 *
 * The retargeting networks of this export move AWAY from the target they are given, about the
 * source's own ratio, so the openness asked of them is mirrored: 2 x source - wanted.
 */
internal object LivePortrait {

    private const val TAG = "Portraits"

    class Renders(val openMouth: PrismImage, val closedEyes: PrismImage)

    fun render(image: PrismImage, base: M.Landmarks, dir: File, threads: Int = 4): Renders? = runCatching {
        fun f(name: String) = File(dir, name)
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (i in 0 until 468) { x0 = min(x0, base.x(i)); x1 = max(x1, base.x(i)); y0 = min(y0, base.y(i)); y1 = max(y1, base.y(i)) }
        val side = max(x1 - x0, y1 - y0)
        val size = side * 2.3f
        val cx = (x0 + x1) / 2; val cy = (y0 + y1) / 2 - 0.125f * size

        val lm = FaceModels.landmarks203(image, base, f("landmark.onnx")) ?: return null
        fun ratio(a: Int, b: Int, c: Int, d: Int): Float {
            val n = sqrt((lm[a * 2] - lm[b * 2]).let { it * it } + (lm[a * 2 + 1] - lm[b * 2 + 1]).let { it * it })
            val m = sqrt((lm[c * 2] - lm[d * 2]).let { it * it } + (lm[c * 2 + 1] - lm[d * 2 + 1]).let { it * it })
            return n / (m + 1e-6f)
        }
        val eyeA = ratio(6, 18, 0, 12); val eyeB = ratio(30, 42, 24, 36); val lip = ratio(90, 102, 48, 66)

        val input = FaceModels.planar(image, cx, cy, size, 256)
        val features = OrtKit.session(f("appearance_feature_extractor.onnx"), 4).use { s ->
            OrtKit.floats(input, 1, 3, 256, 256).use { t -> s.run(mapOf("img" to t)).use { OrtKit.read(it.get(0)) } }
        }
        val motion = OrtKit.session(f("motion_extractor.onnx"), 4).use { s ->
            OrtKit.floats(input, 1, 3, 256, 256).use { t -> s.run(mapOf("img" to t)).use { r -> r.associate { it.key to OrtKit.read(it.value) } } }
        }
        val xs = sourceKeypoints(motion)
        val eyeNet = OrtKit.session(f("stitching_retargeting_eye.onnx"), 1)
        val lipNet = OrtKit.session(f("stitching_retargeting_lip.onnx"), 1)
        val stitch = OrtKit.session(f("stitching_retargeting.onnx"), 1)
        val warp = OrtKit.session(f("warping.onnx"), 4)
        val generator = OrtKit.session(f("spade_generator.onnx"), 4)
        try {
            fun mlp(s: ai.onnxruntime.OrtSession, v: FloatArray) = OrtKit.floats(v, 1, v.size.toLong()).use { t -> s.run(mapOf("input" to t)).use { OrtKit.read(it.get(0)) } }
            fun frame(eyeTarget: Float?, lipTarget: Float?): PrismImage {
                val xd = xs.copyOf()
                eyeTarget?.let { t -> mlp(eyeNet, xs + floatArrayOf(eyeA, eyeB, t)).forEachIndexed { i, d -> xd[i] += d } }
                lipTarget?.let { t -> mlp(lipNet, xs + floatArrayOf(lip, t)).forEachIndexed { i, d -> xd[i] += d } }
                val st = mlp(stitch, xs + xd)
                for (i in 0 until 63) xd[i] += st[i]
                for (k in 0 until 21) { xd[k * 3] += st[63]; xd[k * 3 + 1] += st[64] }
                val warped = OrtKit.floats(features, 1, 32, 16, 64, 64).use { fT ->
                    OrtKit.floats(xs, 1, 21, 3).use { sT ->
                        OrtKit.floats(xd, 1, 21, 3).use { dT ->
                            warp.run(mapOf("feature_3d" to fT, "kp_source" to sT, "kp_driving" to dT)).use { r ->
                                OrtKit.read(r.first { (it.value.info as? ai.onnxruntime.TensorInfo)?.shape?.getOrNull(1) == 256L }.value)
                            }
                        }
                    }
                }
                val rgb = OrtKit.floats(warped, 1, 256, 64, 64).use { t -> generator.run(mapOf("input" to t)).use { OrtKit.read(it.get(0)) } }
                return paste(image, rgb, 512, cx, cy, size)
            }
            val closed = frame(2 * (eyeA + eyeB) / 2, null)
            val open = frame(null, 2 * lip - 0.55f)
            return Renders(open, closed)
        } finally {
            listOf(eyeNet, lipNet, stitch, warp, generator).forEach { runCatching { it.close() } }
        }
    }.onFailure { PrismPlatform.log.error(TAG, "LivePortrait could not render this portrait", it) }.getOrNull()

    /** x_s = scale * (kp R + exp), then the translation's x and y added. */
    private fun sourceKeypoints(m: Map<String, FloatArray>): FloatArray {
        fun degrees(bins: FloatArray): Double {
            val mx = bins.max()
            val e = bins.map { exp((it - mx).toDouble()) }
            return e.withIndex().sumOf { (i, v) -> v * i } / e.sum() * 3 - 97.5
        }
        val p = degrees(m.getValue("pitch")) * PI / 180; val y = degrees(m.getValue("yaw")) * PI / 180; val r = degrees(m.getValue("roll")) * PI / 180
        val rx = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, cos(p), -sin(p)), doubleArrayOf(0.0, sin(p), cos(p)))
        val ry = arrayOf(doubleArrayOf(cos(y), 0.0, sin(y)), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(-sin(y), 0.0, cos(y)))
        val rz = arrayOf(doubleArrayOf(cos(r), -sin(r), 0.0), doubleArrayOf(sin(r), cos(r), 0.0), doubleArrayOf(0.0, 0.0, 1.0))
        fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>) = Array(3) { i -> DoubleArray(3) { j -> (0 until 3).sumOf { k -> a[i][k] * b[k][j] } } }
        val rot = mul(mul(rz, ry), rx)
        // LivePortrait multiplies row vectors by the transpose.
        val kp = m.getValue("kp"); val ex = m.getValue("exp"); val scale = m.getValue("scale")[0]; val t = m.getValue("t")
        val out = FloatArray(63)
        for (k in 0 until 21) for (j in 0 until 3) {
            var v = 0.0
            for (i in 0 until 3) v += kp[k * 3 + i] * rot[j][i]
            out[k * 3 + j] = ((v + ex[k * 3 + j]) * scale).toFloat()
        }
        for (k in 0 until 21) { out[k * 3] += t[0]; out[k * 3 + 1] += t[1] }
        return out
    }

    /** [rgb] (3 x n x n, 0..1) covering the crop (cx, cy, size) laid into a copy of [image], edges feathered. */
    private fun paste(image: PrismImage, rgb: FloatArray, n: Int, cx: Float, cy: Float, size: Float): PrismImage {
        val out = image.pixels.copyOf()
        val left = cx - size / 2; val top = cy - size / 2
        val feather = 0.08f
        for (y in max(0, top.toInt())..min(image.height - 1, (top + size).toInt())) for (x in max(0, left.toInt())..min(image.width - 1, (left + size).toInt())) {
            val u = (x + 0.5f - left) / size; val v = (y + 0.5f - top) / size
            if (u !in 0f..1f || v !in 0f..1f) continue
            val edge = min(min(u, 1 - u), min(v, 1 - v))
            val a = (edge / feather).coerceIn(0f, 1f)
            val fx = (u * n - 0.5f).coerceIn(0f, n - 1f); val fy = (v * n - 0.5f).coerceIn(0f, n - 1f)
            val ix = fx.toInt().coerceAtMost(n - 2); val iy = fy.toInt().coerceAtMost(n - 2); val tx = fx - ix; val ty = fy - iy
            fun ch(c: Int): Float {
                val o = c * n * n
                return (rgb[o + iy * n + ix] * (1 - tx) * (1 - ty) + rgb[o + iy * n + ix + 1] * tx * (1 - ty) +
                    rgb[o + (iy + 1) * n + ix] * (1 - tx) * ty + rgb[o + (iy + 1) * n + ix + 1] * tx * ty).coerceIn(0f, 1f) * 255f
            }
            val old = out[y * image.width + x]
            val r = PrismImage.red(old) * (1 - a) + ch(0) * a
            val g = PrismImage.green(old) * (1 - a) + ch(1) * a
            val b = PrismImage.blue(old) * (1 - a) + ch(2) * a
            out[y * image.width + x] = (old and 0xFF000000.toInt()) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
        }
        return PrismImage(image.width, image.height, out)
    }

    /**
     * The open mouth's inside, in the feature sheet's interior layout (512 x 320): the inner lips found
     * again on [open], the span between their corners (a little wider) across, the upper inner lip at
     * the top row and the lower inner lip at the bottom.
     */
    fun interior(open: PrismImage, model: File = M.modelFile()): PrismImage? {
        val lm = M.detect(open, null, model) ?: return null
        val ax = lm.x(78); val bx = lm.x(308); val mid = (ax + bx) / 2; val half = (bx - ax) / 2 * 1.08f
        val top = lm.y(13); val bottom = lm.y(14)
        if (bottom - top < 3f) return null
        val px = IntArray(512 * 320)
        for (y in 0 until 320) for (x in 0 until 512) {
            val sx = mid - half + x / 511f * 2 * half
            // The upper band (rows 0-120) is the upper teeth: the top two-fifths of the opening. The rest
            // -- cavity, tongue, lower teeth -- fills the lower band down to the lower inner lip.
            val gap = bottom - top
            val sy = if (y < 120) top + y / 120f * gap * 0.42f else top + gap * 0.42f + (y - 120) / 200f * gap * 0.55f
            px[y * 512 + x] = open.sample(sx, sy) or 0xFF000000.toInt()
        }
        return PrismImage(512, 320, px)
    }

    /**
     * The person's own teeth and tongue colours from the open-mouth render: the brightest third of
     * the upper teeth band, and the middle of the tongue (its darkest and brightest parts left out).
     * The painted mouth keeps its shapes -- a re-rendered mouth laid into the rig's interior shows its
     * edges -- and takes these colours.
     */
    fun colours(open: PrismImage, model: File = M.modelFile()): Pair<Rgb, Rgb>? {
        val inside = interior(open, model) ?: return null
        fun rgb(x: Int, y: Int) = Rgb.of(inside.pixels[y * 512 + x])
        val teeth = (10 until 110 step 2).flatMap { y -> (128 until 384 step 4).map { x -> rgb(x, y) } }
            .sortedByDescending { it.luma }.let { it.take(maxOf(1, it.size / 3)) }
        val tongue = (200 until 300 step 2).flatMap { y -> (176 until 336 step 4).map { x -> rgb(x, y) } }
            .sortedBy { it.luma }.let { it.subList(it.size * 3 / 10, it.size * 9 / 10) }
        fun mean(list: List<Rgb>) = Rgb(list.map { it.r }.average().toFloat(), list.map { it.g }.average().toFloat(), list.map { it.b }.average().toFloat())
        if (teeth.isEmpty() || tongue.isEmpty()) return null
        return mean(teeth) to mean(tongue)
    }
}
