package com.prism.launcher.science

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A platform-free drawing list.
 *
 * The string lessons, the String Lab and the chemistry bench all draw through this, so the phone
 * and the desktop paint the same pictures from the same code. Each side has a small painter that
 * turns these items into Canvas or DrawScope calls.
 *
 * Colours are ARGB ints. A colour of 0 means "none" — a fill of 0 is not filled and a stroke of 0
 * is not stroked.
 */
sealed class Sketch {
    /** A polyline, or a polygon when [closed]. Points are x0, y0, x1, y1… in pixels. */
    class Path(
        val xy: FloatArray,
        val closed: Boolean = false,
        val fill: Int = 0,
        val stroke: Int = 0,
        val width: Float = 1f,
    ) : Sketch()

    class Circle(
        val x: Float,
        val y: Float,
        val r: Float,
        val fill: Int = 0,
        val stroke: Int = 0,
        val width: Float = 1f,
    ) : Sketch()

    /** [align]: −1 left, 0 centre, 1 right. [y] is the baseline. */
    class Text(
        val x: Float,
        val y: Float,
        val text: String,
        val size: Float,
        val color: Int,
        val align: Int = 0,
        val bold: Boolean = false,
    ) : Sketch()

    companion object {
        fun argb(a: Int, r: Int, g: Int, b: Int): Int =
            (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

        fun alpha(color: Int): Int = (color ushr 24) and 0xFF
        fun red(color: Int): Int = (color shr 16) and 0xFF
        fun green(color: Int): Int = (color shr 8) and 0xFF
        fun blue(color: Int): Int = color and 0xFF

        /** The same colour at [a] (0–1) of its own alpha. */
        fun fade(color: Int, a: Float): Int =
            argb((alpha(color) * a.coerceIn(0f, 1f)).toInt(), red(color), green(color), blue(color))

        /** Linear mix: 0 is [a], 1 is [b]. */
        fun mix(a: Int, b: Int, t: Float): Int {
            val u = t.coerceIn(0f, 1f)
            fun ch(x: Int, y: Int) = (x + (y - x) * u).toInt()
            return argb(ch(alpha(a), alpha(b)), ch(red(a), red(b)), ch(green(a), green(b)), ch(blue(a), blue(b)))
        }
    }
}

/**
 * An orbiting perspective camera for the small 3D scenes. y is up; [yaw] turns about it and
 * [pitch] tilts the view down onto the scene.
 */
class Camera3(var yaw: Float = 0.55f, var pitch: Float = 0.3f, var zoom: Float = 1f) {

    /** How far the scene reaches from the origin, in world units; the camera frames this. */
    var sceneRadius = 3.2f

    /** Screen x, screen y, distance from the camera, and the perspective scale; null if behind. */
    fun project(x: Float, y: Float, z: Float, width: Float, height: Float, out: FloatArray): Boolean {
        val cy = cos(yaw); val sy = sin(yaw)
        val x1 = x * cy + z * sy
        val z1 = -x * sy + z * cy
        val cp = cos(pitch); val sp = sin(pitch)
        val y2 = y * cp - z1 * sp
        val z2 = y * sp + z1 * cp
        val d = DISTANCE - z2
        if (d < 0.4f) return false
        val focal = min(width, height) * 0.5f * zoom * DISTANCE / sceneRadius
        val s = focal / d
        out[0] = width / 2f + x1 * s
        out[1] = height / 2f - y2 * s
        out[2] = d
        out[3] = s * sceneRadius / min(width, height) * 2f
        return true
    }

    /** Drag to orbit: pixels to radians, with pitch kept off the poles. */
    fun orbit(dx: Float, dy: Float) {
        yaw += dx * 0.01f
        pitch = (pitch + dy * 0.01f).coerceIn(-1.35f, 1.35f)
    }

    fun zoomBy(factor: Float) {
        zoom = (zoom * factor).coerceIn(0.4f, 4f)
    }

    companion object {
        const val DISTANCE = 9f
    }
}

/** A 3D polyline (or a label when [label] is set: drawn at the first point). */
class Stroke3(
    val points: FloatArray,
    val color: Int,
    val width: Float = 2f,
    val closed: Boolean = false,
    /** Drawn a second time, wide and faint, under itself. */
    val glow: Boolean = false,
    val label: String? = null,
    val fill: Int = 0,
)

/** Projects 3D strokes into a depth-sorted [Sketch] list. */
object Render3 {

    /** Long strokes are cut into pieces of this many points so near parts paint over far ones. */
    private const val CHUNK = 10

    /** [unit] is pixels per drawing unit: the screen density on a phone, 1 on a desktop. */
    fun draw(strokes: List<Stroke3>, camera: Camera3, width: Float, height: Float, unit: Float = 1f): List<Sketch> {
        class Piece(val depth: Float, val items: List<Sketch>)

        val pieces = ArrayList<Piece>()
        val p = FloatArray(4)
        for (stroke in strokes) {
            val pts = stroke.points
            val n = pts.size / 3
            if (n == 0) continue
            if (stroke.label != null) {
                if (!camera.project(pts[0], pts[1], pts[2], width, height, p)) continue
                val size = (11f + 5f * p[3]).coerceIn(9f, 22f) * unit
                pieces += Piece(p[2] - 0.05f, listOf(Sketch.Text(p[0], p[1], stroke.label, size, stroke.color)))
                continue
            }
            val xy = FloatArray(n * 2)
            val depth = FloatArray(n)
            val scale = FloatArray(n)
            var ok = true
            for (i in 0 until n) {
                if (!camera.project(pts[i * 3], pts[i * 3 + 1], pts[i * 3 + 2], width, height, p)) { ok = false; break }
                xy[i * 2] = p[0]; xy[i * 2 + 1] = p[1]; depth[i] = p[2]; scale[i] = p[3]
            }
            if (!ok) continue

            if (stroke.fill != 0) {
                // A filled face: one piece at its mean depth.
                pieces += Piece(depth.average().toFloat(), listOf(Sketch.Path(xy, closed = true, fill = stroke.fill, stroke = stroke.color, width = stroke.width * unit)))
                continue
            }
            if (n == 1) {
                val r = (stroke.width * scale[0]).coerceAtLeast(1.5f) * unit
                val items = ArrayList<Sketch>(2)
                if (stroke.glow) items += Sketch.Circle(xy[0], xy[1], r * 3f, fill = Sketch.fade(stroke.color, 0.25f))
                items += Sketch.Circle(xy[0], xy[1], r, fill = stroke.color)
                pieces += Piece(depth[0], items)
                continue
            }
            val total = if (stroke.closed) n + 1 else n
            var start = 0
            while (start < total - 1) {
                val end = min(start + CHUNK, total - 1)
                val count = end - start + 1
                val seg = FloatArray(count * 2)
                var d = 0f
                var s = 0f
                for (j in 0 until count) {
                    val i = (start + j) % n
                    seg[j * 2] = xy[i * 2]; seg[j * 2 + 1] = xy[i * 2 + 1]
                    d += depth[i]; s += scale[i]
                }
                d /= count; s /= count
                val w = max(0.8f, stroke.width * s) * unit
                // Depth cue: far pieces are dimmer.
                val cue = (1.25f - (d - Camera3.DISTANCE + 3f) / 8f).coerceIn(0.35f, 1f)
                val items = ArrayList<Sketch>(2)
                if (stroke.glow) items += Sketch.Path(seg, stroke = Sketch.fade(stroke.color, 0.22f * cue), width = w * 3.4f)
                items += Sketch.Path(seg, stroke = Sketch.fade(stroke.color, cue), width = w)
                pieces += Piece(d, items)
                start = end
            }
        }
        pieces.sortByDescending { it.depth }
        val out = ArrayList<Sketch>(pieces.size * 2)
        pieces.forEach { out.addAll(it.items) }
        return out
    }
}
