package com.prism.launcher.circuits

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Draws a [Scene3] through any projection: the orbit camera of [CircuitEda3DView] or the ARCore
 * camera of [CircuitArActivity]. Painter's algorithm: tier planes, then every face and trace segment
 * from far to near, then the flow on top -- blue triangles for electrons, gold for photons, each
 * pointing the way it travels in 3D.
 */
object Eda3DPainter {

    private class Item(val depth: Float, val draw: (Canvas) -> Unit)

    fun draw(
        canvas: Canvas,
        design: EdaDesign,
        scene: Scene3,
        sim: CircuitSimulation,
        phase: Float,
        density: Float,
        project: (Float, Float, Float) -> Projected?,
    ) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f * density; color = 0xCCFFFFFF.toInt() }

        // Tier planes, bottom first, translucent.
        scene.tiers.forEach { tier ->
            val corners = listOf(
                project(tier.x0, tier.y0, tier.z), project(tier.x1, tier.y0, tier.z),
                project(tier.x1, tier.y1, tier.z), project(tier.x0, tier.y1, tier.z),
            )
            if (corners.any { it == null }) return@forEach
            val path = Path().apply {
                moveTo(corners[0]!!.x, corners[0]!!.y)
                corners.drop(1).forEach { lineTo(it!!.x, it.y) }
                close()
            }
            fill.color = argbWithAlpha(tier.color, 26)
            canvas.drawPath(path, fill)
            line.color = argbWithAlpha(tier.color, 110)
            line.strokeWidth = 1.2f * density
            canvas.drawPath(path, line)
            canvas.drawText(tier.name, corners[0]!!.x + 4f * density, corners[0]!!.y - 4f * density, text)
        }

        val items = ArrayList<Item>()
        // Part blocks: six shaded faces each.
        scene.boxes.forEach { b ->
            val v = arrayOf(
                floatArrayOf(b.x0, b.y0, b.z0), floatArrayOf(b.x1, b.y0, b.z0), floatArrayOf(b.x1, b.y1, b.z0), floatArrayOf(b.x0, b.y1, b.z0),
                floatArrayOf(b.x0, b.y0, b.z1), floatArrayOf(b.x1, b.y0, b.z1), floatArrayOf(b.x1, b.y1, b.z1), floatArrayOf(b.x0, b.y1, b.z1),
            ).map { project(it[0], it[1], it[2]) }
            if (v.any { it == null }) return@forEach
            val faces = listOf(intArrayOf(0, 1, 2, 3) to 0.55f, intArrayOf(4, 5, 6, 7) to 1.0f, intArrayOf(0, 1, 5, 4) to 0.75f,
                intArrayOf(1, 2, 6, 5) to 0.65f, intArrayOf(2, 3, 7, 6) to 0.8f, intArrayOf(3, 0, 4, 7) to 0.7f)
            faces.forEach { (idx, shade) ->
                val depth = idx.map { v[it]!!.depth }.average().toFloat()
                items += Item(depth) { c ->
                    val path = Path().apply {
                        moveTo(v[idx[0]]!!.x, v[idx[0]]!!.y)
                        for (k in 1 until 4) lineTo(v[idx[k]]!!.x, v[idx[k]]!!.y)
                        close()
                    }
                    fill.color = shadeColor(b.color, shade)
                    c.drawPath(path, fill)
                    line.color = 0x66FFFFFF
                    line.strokeWidth = 0.8f * density
                    c.drawPath(path, line)
                }
            }
            // The label and glow ride on the top face.
            val topDepth = (4..7).map { v[it]!!.depth }.average().toFloat() - 0.01f
            items += Item(topDepth) { c ->
                val cx = (4..7).map { v[it]!!.x }.average().toFloat()
                val cy = (4..7).map { v[it]!!.y }.average().toFloat()
                b.glow?.let { g ->
                    fill.color = argbWithAlpha(g, 120)
                    c.drawCircle(cx, cy, 10f * density, fill)
                }
                text.textAlign = Paint.Align.CENTER
                c.drawText(b.label, cx, cy + 3f * density, text)
                text.textAlign = Paint.Align.LEFT
            }
        }
        // Trace segments.
        scene.wires.forEach { w ->
            val pts = w.points.map { project(it[0], it[1], it[2]) }
            pts.zipWithNext().forEach { (a, b) ->
                if (a == null || b == null) return@forEach
                items += Item((a.depth + b.depth) / 2f) { c ->
                    val width = (if (w.kind == TraceKind.FIBER) 4.5f else 3f) * density * (scene.radius * 3f / ((a.depth + b.depth) / 2f)).coerceIn(0.4f, 2.2f)
                    if (w.kind == TraceKind.FIBER) {
                        line.color = argbWithAlpha(w.color, 90); line.strokeWidth = width * 1.8f
                        c.drawLine(a.x, a.y, b.x, b.y, line)
                        line.color = 0xFFFFE9A8.toInt(); line.strokeWidth = width * 0.5f
                    } else {
                        line.color = w.color; line.strokeWidth = width
                    }
                    c.drawLine(a.x, a.y, b.x, b.y, line)
                }
            }
        }
        items.sortByDescending { it.depth }
        items.forEach { it.draw(canvas) }

        // Flow: electrons blue, photons gold, pointing along their 3D direction of travel.
        if (!sim.power.isPowered) return
        scene.wires.forEach { w ->
            val wire = design.session.wires.firstOrNull { it.id == w.wireId } ?: return@forEach
            val dir = Eda3DScene.flowDirection(design, wire, w.kind, sim)
            if (dir == 0) return@forEach
            val pts = (if (dir > 0) w.points else w.points.reversed())
            val lengths = pts.zipWithNext { a, b -> hypot(hypot(b[0] - a[0], b[1] - a[1]), b[2] - a[2]) }
            val total = lengths.sum()
            if (total < 0.5f) return@forEach
            val count = (total / 4f).toInt().coerceIn(1, 12)
            val color = if (w.kind == TraceKind.FIBER) 0xFFFFC233.toInt() else 0xFF3D8BFF.toInt()
            for (i in 0 until count) {
                var d = ((phase * (if (w.kind == TraceKind.FIBER) 1.6f else 1f) + i.toFloat() / count) % 1f) * total
                var seg = 0
                while (seg < lengths.size - 1 && d > lengths[seg]) { d -= lengths[seg]; seg++ }
                val a = pts[seg]; val b = pts[seg + 1]
                val t = if (lengths[seg] > 0f) d / lengths[seg] else 0f
                val p = floatArrayOf(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)
                val ahead = floatArrayOf(a[0] + (b[0] - a[0]) * min(1f, t + 0.08f), a[1] + (b[1] - a[1]) * min(1f, t + 0.08f), a[2] + (b[2] - a[2]) * min(1f, t + 0.08f))
                val sp = project(p[0], p[1], p[2]) ?: continue
                val sa = project(ahead[0], ahead[1], ahead[2]) ?: continue
                val dx = sa.x - sp.x; val dy = sa.y - sp.y
                val len = max(0.001f, hypot(dx, dy))
                val ux = dx / len; val uy = dy / len
                val s = 4.5f * density * (scene.radius * 3f / sp.depth).coerceIn(0.5f, 2f)
                val tri = Path().apply {
                    moveTo(sp.x + ux * s, sp.y + uy * s)
                    lineTo(sp.x - ux * s * 0.7f - uy * s * 0.75f, sp.y - uy * s * 0.7f + ux * s * 0.75f)
                    lineTo(sp.x - ux * s * 0.7f + uy * s * 0.75f, sp.y - uy * s * 0.7f - ux * s * 0.75f)
                    close()
                }
                fill.color = argbWithAlpha(color, 235)
                canvas.drawPath(tri, fill)
            }
        }
    }

    fun shadeColor(color: Int, shade: Float): Int {
        fun ch(shift: Int) = (((color ushr shift) and 0xFF) * shade).toInt().coerceIn(0, 255)
        return (0xF0 shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** The part whose projected block contains (x, y), nearest first. */
    fun partAt(scene: Scene3, x: Float, y: Float, project: (Float, Float, Float) -> Projected?): String? =
        scene.boxes.mapNotNull { b ->
            val corners = listOf(
                project(b.x0, b.y0, b.z0), project(b.x1, b.y0, b.z0), project(b.x1, b.y1, b.z0), project(b.x0, b.y1, b.z0),
                project(b.x0, b.y0, b.z1), project(b.x1, b.y0, b.z1), project(b.x1, b.y1, b.z1), project(b.x0, b.y1, b.z1),
            )
            if (corners.any { it == null }) return@mapNotNull null
            val minX = corners.minOf { it!!.x }; val maxX = corners.maxOf { it!!.x }
            val minY = corners.minOf { it!!.y }; val maxY = corners.maxOf { it!!.y }
            if (x in minX..maxX && y in minY..maxY) b.partId to corners.minOf { it!!.depth } else null
        }.minByOrNull { it.second }?.first
}

/** The EDA design in 3D: drag to orbit, pinch to zoom, tap a part to open it. */
class CircuitEda3DView(context: Context) : View(context) {

    var design: EdaDesign = EdaDesign()
        set(value) { field = value; invalidate() }
    var onOpenComponent: ((PlacedCircuitComponent) -> Unit)? = null

    private val orbit = Orbit3D()
    private val density = resources.displayMetrics.density
    private val started = SystemClock.uptimeMillis()
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var pinchStart = 0f
    private var pinchZoom = 1f
    private val slop = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 6f, resources.displayMetrics)

    init {
        isClickable = true
        contentDescription = "3D view of the design. Drag to orbit, pinch to zoom, tap a part to open it."
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(if (design.substrate == EdaSubstrate.IC) 0xFF10131B.toInt() else 0xFF0A1F16.toInt())
        val seconds = (SystemClock.uptimeMillis() - started) / 1000.0
        val sim = design.session.simulate(seconds)
        val scene = Eda3DScene.build(design, sim)
        val w = width.toFloat(); val h = height.toFloat()
        Eda3DPainter.draw(canvas, design, scene, sim, ((seconds * 0.55) % 1.0).toFloat(), density) { x, y, z -> orbit.project(scene, x, y, z, w, h) }
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; downX = event.x; downY = event.y; moved = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount >= 2) {
                moved = true
                pinchStart = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                pinchZoom = orbit.zoom
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && pinchStart > 0f) {
                    val d = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    orbit.zoom = (pinchZoom * d / pinchStart).coerceIn(0.3f, 4f)
                } else if (event.pointerCount == 1) {
                    if (abs(event.x - downX) + abs(event.y - downY) > slop) moved = true
                    if (moved) {
                        orbit.yaw += (event.x - lastX) * 0.008f
                        orbit.pitch = (orbit.pitch + (event.y - lastY) * 0.006f).coerceIn(0.05f, 1.55f)
                    }
                    lastX = event.x; lastY = event.y
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> { pinchStart = 0f; lastX = event.x; lastY = event.y }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!moved) {
                    val scene = Eda3DScene.build(design, null)
                    val w = width.toFloat(); val h = height.toFloat()
                    Eda3DPainter.partAt(scene, event.x, event.y) { x, y, z -> orbit.project(scene, x, y, z, w, h) }
                        ?.let { id -> design.session.placedById(id)?.let { onOpenComponent?.invoke(it) } }
                    performClick()
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
