package com.prism.launcher.podcasts.portrait

import com.prism.core.PrismImage
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Bilinear sample at (x, y) in pixels, clamped to the edge. */
fun PrismImage.sample(x: Float, y: Float): Int {
    val fx = (x - 0.5f).coerceIn(0f, width - 1f)
    val fy = (y - 0.5f).coerceIn(0f, height - 1f)
    val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt()
    val x1 = min(x0 + 1, width - 1); val y1 = min(y0 + 1, height - 1)
    val tx = fx - x0; val ty = fy - y0
    val a = pixels[y0 * width + x0]; val b = pixels[y0 * width + x1]
    val c = pixels[y1 * width + x0]; val d = pixels[y1 * width + x1]
    fun ch(s: Int): Int {
        val top = ((a shr s) and 0xFF) * (1 - tx) + ((b shr s) and 0xFF) * tx
        val bottom = ((c shr s) and 0xFF) * (1 - tx) + ((d shr s) and 0xFF) * tx
        return (top * (1 - ty) + bottom * ty + 0.5f).toInt().coerceIn(0, 255)
    }
    return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

/** A colour as floats 0..1. */
data class Rgb(val r: Float, val g: Float, val b: Float) {
    val luma: Float get() = 0.299f * r + 0.587f * g + 0.114f * b
    fun mix(o: Rgb, t: Float) = Rgb(r + (o.r - r) * t, g + (o.g - g) * t, b + (o.b - b) * t)
    fun scale(k: Float) = Rgb(r * k, g * k, b * k)
    fun argb(alpha: Float = 1f): Int = PrismImage.argb((r * 255).toInt().coerceIn(0, 255), (g * 255).toInt().coerceIn(0, 255), (b * 255).toInt().coerceIn(0, 255)) and
        0x00FFFFFF or (((alpha * 255).toInt().coerceIn(0, 255)) shl 24)

    /** Hue (0..1), saturation and lightness. */
    fun hsl(): FloatArray {
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        val l = (mx + mn) / 2
        if (mx == mn) return floatArrayOf(0f, 0f, l)
        val d = mx - mn
        val s = if (l > 0.5f) d / (2 - mx - mn) else d / (mx + mn)
        val h = when (mx) { r -> (g - b) / d + (if (g < b) 6 else 0); g -> (b - r) / d + 2; else -> (r - g) / d + 4 } / 6
        return floatArrayOf(h, s, l)
    }

    companion object {
        fun of(p: Int) = Rgb(PrismImage.red(p) / 255f, PrismImage.green(p) / 255f, PrismImage.blue(p) / 255f)
        fun hsl(h: Float, s: Float, l: Float): Rgb {
            if (s <= 0f) return Rgb(l, l, l)
            val q = if (l < 0.5f) l * (1 + s) else l + s - l * s
            val p = 2 * l - q
            fun hue(t0: Float): Float {
                var t = t0; if (t < 0) t += 1; if (t > 1) t -= 1
                return when { t < 1f / 6 -> p + (q - p) * 6 * t; t < 0.5f -> q; t < 2f / 3 -> p + (q - p) * (2f / 3 - t) * 6; else -> p }
            }
            return Rgb(hue(h + 1f / 3), hue(h), hue(h - 1f / 3))
        }
    }
}

/** Point-in-polygon (even-odd) for a polygon of x,y pairs. */
fun inside(poly: FloatArray, x: Float, y: Float): Boolean {
    var c = false
    var j = poly.size / 2 - 1
    for (i in 0 until poly.size / 2) {
        val xi = poly[i * 2]; val yi = poly[i * 2 + 1]; val xj = poly[j * 2]; val yj = poly[j * 2 + 1]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi + 1e-9f) + xi) c = !c
        j = i
    }
    return c
}

fun dist(ax: Float, ay: Float, bx: Float, by: Float) = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))

/** Smooth 0..1 step. */
fun smooth(t: Float): Float { val c = t.coerceIn(0f, 1f); return c * c * (3 - 2 * c) }

/**
 * Delaunay triangulation (Bowyer-Watson) of points given as x,y pairs. Returns triangle indices.
 * Quadratic, which is fine for the few hundred points of a portrait, done once per face.
 */
object Delaunay {
    fun triangulate(xy: FloatArray): IntArray {
        val n = xy.size / 2
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in 0 until n) { minX = min(minX, xy[i * 2]); maxX = max(maxX, xy[i * 2]); minY = min(minY, xy[i * 2 + 1]); maxY = max(maxY, xy[i * 2 + 1]) }
        val d = max(maxX - minX, maxY - minY) * 20 + 1
        val px = DoubleArray(n + 3); val py = DoubleArray(n + 3)
        for (i in 0 until n) { px[i] = xy[i * 2].toDouble(); py[i] = xy[i * 2 + 1].toDouble() }
        val mx = (minX + maxX) / 2.0; val my = (minY + maxY) / 2.0
        px[n] = mx - d; py[n] = my - d; px[n + 1] = mx + d; py[n + 1] = my - d; px[n + 2] = mx; py[n + 2] = my + d
        data class Tri(val a: Int, val b: Int, val c: Int, val cx: Double, val cy: Double, val r2: Double)
        fun tri(a: Int, b: Int, c: Int): Tri {
            val ax = px[a]; val ay = py[a]; val bx = px[b]; val by = py[b]; val cxp = px[c]; val cyp = py[c]
            val dd = 2 * (ax * (by - cyp) + bx * (cyp - ay) + cxp * (ay - by))
            val ux = ((ax * ax + ay * ay) * (by - cyp) + (bx * bx + by * by) * (cyp - ay) + (cxp * cxp + cyp * cyp) * (ay - by)) / dd
            val uy = ((ax * ax + ay * ay) * (cxp - bx) + (bx * bx + by * by) * (ax - cxp) + (cxp * cxp + cyp * cyp) * (bx - ax)) / dd
            return Tri(a, b, c, ux, uy, (ax - ux) * (ax - ux) + (ay - uy) * (ay - uy))
        }
        var tris = arrayListOf(tri(n, n + 1, n + 2))
        for (i in 0 until n) {
            val bad = tris.filter { (px[i] - it.cx) * (px[i] - it.cx) + (py[i] - it.cy) * (py[i] - it.cy) < it.r2 }
            val edges = HashMap<Long, Int>()
            fun key(a: Int, b: Int) = if (a < b) a.toLong() * 100_000 + b else b.toLong() * 100_000 + a
            for (t in bad) for ((a, b) in listOf(t.a to t.b, t.b to t.c, t.c to t.a)) edges.merge(key(a, b), 1, Int::plus)
            val badSet = bad.toHashSet()
            val next = ArrayList<Tri>(tris.size + 2)
            tris.forEach { if (it !in badSet) next += it }
            for (t in bad) for ((a, b) in listOf(t.a to t.b, t.b to t.c, t.c to t.a)) if (edges[key(a, b)] == 1) next += tri(a, b, i)
            tris = next
        }
        val out = ArrayList<Int>()
        for (t in tris) if (t.a < n && t.b < n && t.c < n) { out += t.a; out += t.b; out += t.c }
        return out.toIntArray()
    }
}
