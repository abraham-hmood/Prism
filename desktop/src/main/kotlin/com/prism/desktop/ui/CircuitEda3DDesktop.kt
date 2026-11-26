package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import com.prism.desktop.ar.DesktopArScanner
import com.prism.launcher.circuits.CircuitSimulation
import com.prism.launcher.circuits.EdaDesign
import com.prism.launcher.circuits.Eda3DScene
import com.prism.launcher.circuits.EdaSubstrate
import com.prism.launcher.circuits.Orbit3D
import com.prism.launcher.circuits.Projected
import com.prism.launcher.circuits.Scene3
import com.prism.launcher.circuits.TraceKind
import com.prism.launcher.circuits.simulate
import com.prism.launcher.spatial.Vec3
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The EDA design in 3D on desktop: drag to orbit, scroll to zoom, click a part to open it. With
 * [ar] on, the scene is drawn over the webcam, anchored in the room with the pose the AR scanner
 * tracks; click a surface to move the circuit there.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Eda3DCanvas(
    design: EdaDesign,
    ar: Boolean,
    onOpenComponent: (String) -> Unit,
) {
    val density = LocalDensity.current.density
    val measurer = rememberTextMeasurer()
    val orbit = remember { Orbit3D() }
    var revision by remember { mutableStateOf(0) }
    var frame by remember { mutableLongStateOf(0L) }
    val start = remember { System.nanoTime() }
    var size by remember { mutableStateOf(Size.Zero) }
    // Where the circuit stands in the room, in the scanner's world coordinates.
    var anchor by remember { mutableStateOf<Vec3?>(null) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }

    if (ar) {
        DisposableEffect(Unit) {
            DesktopArScanner.start()
            onDispose { DesktopArScanner.stop() }
        }
    }

    fun fit(k: com.prism.launcher.spatial.Intrinsics): Triple<Float, Float, Float> {
        val scale = max(size.width / k.width, size.height / k.height)
        return Triple(scale, (size.width - k.width * scale) / 2f, (size.height - k.height * scale) / 2f)
    }

    fun projector(scene: Scene3): (Float, Float, Float) -> Projected? {
        if (!ar) return { x, y, z -> orbit.project(scene, x, y, z, size.width, size.height) }
        val (pose, k) = DesktopArScanner.camera ?: return { _, _, _ -> null }
        val origin = anchor ?: pose.transform(Vec3(0f, -0.12f, -0.6f)).also { anchor = it }
        val (scale, ox, oy) = fit(k)
        val metres = 0.35f / (scene.radius * 2f).coerceAtLeast(1f)
        return { x, y, z ->
            val world = Vec3(origin.x + (x - scene.centre[0]) * metres, origin.y + z * metres * 1.6f, origin.z + (y - scene.centre[1]) * metres)
            val c = pose.inverseTransform(world)
            k.project(c)?.let { (u, v) -> Projected(ox + u * scale, oy + v * scale, -c.z) }
        }
    }

    val openState = rememberUpdatedState(onOpenComponent)
    Canvas(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = Size(it.width.toFloat(), it.height.toFloat()) }
            .onPointerEvent(PointerEventType.Scroll) { event ->
                val change = event.changes.first()
                orbit.zoom = (orbit.zoom * if (change.scrollDelta.y > 0) 0.9f else 1.1f).coerceIn(0.3f, 4f)
                revision++
            }
            .pointerInput(ar) {
                detectDragGestures { change, drag ->
                    change.consume()
                    if (!ar) {
                        orbit.yaw += drag.x * 0.008f
                        orbit.pitch = (orbit.pitch + drag.y * 0.006f).coerceIn(0.05f, 1.55f)
                        revision++
                    }
                }
            }
            .pointerInput(ar) {
                detectTapGestures(onTap = { at ->
                    val scene = Eda3DScene.build(design, null)
                    val part = partAt(scene, at, projector(scene))
                    when {
                        part != null -> openState.value(part)
                        ar -> {
                            // AR: stand the circuit on the real surface under the pointer.
                            val camera = DesktopArScanner.camera ?: return@detectTapGestures
                            val (scale, ox, oy) = fit(camera.second)
                            DesktopArScanner.measure((at.x - ox) / scale, (at.y - oy) / scale, camera.second.width, camera.second.height)
                                ?.let { anchor = it }
                        }
                    }
                })
            },
    ) {
        if (revision < 0) return@Canvas
        val seconds = ((frame - start).coerceAtLeast(0L) / 1e9) % 3600.0
        val sim = design.session.simulate(seconds)
        val scene = Eda3DScene.build(design, sim)
        if (ar) {
            val image = DesktopArScanner.frame.value
            val camera = DesktopArScanner.camera
            drawRect(Color.Black)
            if (image != null && camera != null) {
                val (scale, ox, oy) = fit(camera.second)
                drawImage(image, dstOffset = IntOffset(ox.toInt(), oy.toInt()),
                    dstSize = IntSize((camera.second.width * scale).toInt(), (camera.second.height * scale).toInt()))
            } else {
                val t = measurer.measure("Starting the camera…", TextStyle(color = Color.White, fontSize = 14.sp))
                drawText(t, topLeft = Offset((this.size.width - t.size.width) / 2f, this.size.height / 2f))
                return@Canvas
            }
        } else {
            drawRect(Color(if (design.substrate == EdaSubstrate.IC) 0xFF10131B.toInt() else 0xFF0A1F16.toInt()))
        }
        drawScene3(design, scene, sim, ((seconds * 0.55) % 1.0).toFloat(), density, measurer, projector(scene))
    }
}

private fun partAt(scene: Scene3, at: Offset, project: (Float, Float, Float) -> Projected?): String? =
    scene.boxes.mapNotNull { b ->
        val corners = listOf(
            project(b.x0, b.y0, b.z0), project(b.x1, b.y0, b.z0), project(b.x1, b.y1, b.z0), project(b.x0, b.y1, b.z0),
            project(b.x0, b.y0, b.z1), project(b.x1, b.y0, b.z1), project(b.x1, b.y1, b.z1), project(b.x0, b.y1, b.z1),
        )
        if (corners.any { it == null }) return@mapNotNull null
        val minX = corners.minOf { it!!.x }; val maxX = corners.maxOf { it!!.x }
        val minY = corners.minOf { it!!.y }; val maxY = corners.maxOf { it!!.y }
        if (at.x in minX..maxX && at.y in minY..maxY) b.partId to corners.minOf { it!!.depth } else null
    }.minByOrNull { it.second }?.first

private fun shade(color: Int, s: Float): Color {
    fun ch(shift: Int) = (((color ushr shift) and 0xFF) * s).toInt().coerceIn(0, 255)
    return Color(ch(16), ch(8), ch(0), 0xF0)
}

/** Painter's algorithm: tiers, then faces and trace segments far to near, then the flow on top. */
private fun DrawScope.drawScene3(
    design: EdaDesign,
    scene: Scene3,
    sim: CircuitSimulation,
    phase: Float,
    density: Float,
    measurer: TextMeasurer,
    project: (Float, Float, Float) -> Projected?,
) {
    scene.tiers.forEach { tier ->
        val c = listOf(project(tier.x0, tier.y0, tier.z), project(tier.x1, tier.y0, tier.z), project(tier.x1, tier.y1, tier.z), project(tier.x0, tier.y1, tier.z))
        if (c.any { it == null }) return@forEach
        val path = Path().apply { moveTo(c[0]!!.x, c[0]!!.y); c.drop(1).forEach { lineTo(it!!.x, it.y) }; close() }
        drawPath(path, Color(tier.color).copy(alpha = 0.1f))
        drawPath(path, Color(tier.color).copy(alpha = 0.45f), style = Stroke(1.2f * density))
        val label = measurer.measure(tier.name, TextStyle(color = Color(0xCCFFFFFF), fontSize = 10.sp))
        drawText(label, topLeft = Offset(c[0]!!.x + 4f * density, c[0]!!.y - label.size.height - 2f * density))
    }

    val items = ArrayList<Pair<Float, DrawScope.() -> Unit>>()
    scene.boxes.forEach { b ->
        val v = listOf(
            floatArrayOf(b.x0, b.y0, b.z0), floatArrayOf(b.x1, b.y0, b.z0), floatArrayOf(b.x1, b.y1, b.z0), floatArrayOf(b.x0, b.y1, b.z0),
            floatArrayOf(b.x0, b.y0, b.z1), floatArrayOf(b.x1, b.y0, b.z1), floatArrayOf(b.x1, b.y1, b.z1), floatArrayOf(b.x0, b.y1, b.z1),
        ).map { project(it[0], it[1], it[2]) }
        if (v.any { it == null }) return@forEach
        listOf(intArrayOf(0, 1, 2, 3) to 0.55f, intArrayOf(4, 5, 6, 7) to 1.0f, intArrayOf(0, 1, 5, 4) to 0.75f,
            intArrayOf(1, 2, 6, 5) to 0.65f, intArrayOf(2, 3, 7, 6) to 0.8f, intArrayOf(3, 0, 4, 7) to 0.7f).forEach { (idx, s) ->
            val depth = idx.map { v[it]!!.depth }.average().toFloat()
            items += depth to {
                val path = Path().apply { moveTo(v[idx[0]]!!.x, v[idx[0]]!!.y); for (k in 1 until 4) lineTo(v[idx[k]]!!.x, v[idx[k]]!!.y); close() }
                drawPath(path, shade(b.color, s))
                drawPath(path, Color(0x66FFFFFF), style = Stroke(0.8f * density))
            }
        }
        val topDepth = (4..7).map { v[it]!!.depth }.average().toFloat() - 0.01f
        items += topDepth to {
            val cx = (4..7).map { v[it]!!.x }.average().toFloat()
            val cy = (4..7).map { v[it]!!.y }.average().toFloat()
            b.glow?.let { g -> drawCircle(Color(g).copy(alpha = 0.5f), 10f * density, Offset(cx, cy)) }
            val t = measurer.measure(b.label, TextStyle(color = Color(0xEEFFFFFF), fontSize = 9.sp))
            drawText(t, topLeft = Offset(cx - t.size.width / 2f, cy - t.size.height / 2f))
        }
    }
    scene.wires.forEach { w ->
        val pts = w.points.map { project(it[0], it[1], it[2]) }
        pts.zipWithNext().forEach { (a, b) ->
            if (a == null || b == null) return@forEach
            items += ((a.depth + b.depth) / 2f) to {
                val width = (if (w.kind == TraceKind.FIBER) 4.5f else 3f) * density * (scene.radius * 3f / ((a.depth + b.depth) / 2f)).coerceIn(0.4f, 2.2f)
                if (w.kind == TraceKind.FIBER) {
                    drawLine(Color(w.color).copy(alpha = 0.35f), Offset(a.x, a.y), Offset(b.x, b.y), width * 1.8f, cap = StrokeCap.Round)
                    drawLine(Color(0xFFFFE9A8), Offset(a.x, a.y), Offset(b.x, b.y), width * 0.5f, cap = StrokeCap.Round)
                } else drawLine(Color(w.color), Offset(a.x, a.y), Offset(b.x, b.y), width, cap = StrokeCap.Round)
            }
        }
    }
    items.sortByDescending { it.first }
    items.forEach { (_, draw) -> draw() }

    if (!sim.power.isPowered) return
    scene.wires.forEach { w ->
        val wire = design.session.wires.firstOrNull { it.id == w.wireId } ?: return@forEach
        val dir = Eda3DScene.flowDirection(design, wire, w.kind, sim)
        if (dir == 0) return@forEach
        val pts = if (dir > 0) w.points else w.points.reversed()
        val lengths = pts.zipWithNext { a, b -> hypot(hypot(b[0] - a[0], b[1] - a[1]), b[2] - a[2]) }
        val total = lengths.sum()
        if (total < 0.5f) return@forEach
        val count = (total / 4f).toInt().coerceIn(1, 12)
        val color = if (w.kind == TraceKind.FIBER) Color(0xFFFFC233) else Color(0xFF3D8BFF)
        for (i in 0 until count) {
            var d = ((phase * (if (w.kind == TraceKind.FIBER) 1.6f else 1f) + i.toFloat() / count) % 1f) * total
            var seg = 0
            while (seg < lengths.size - 1 && d > lengths[seg]) { d -= lengths[seg]; seg++ }
            val a = pts[seg]; val b = pts[seg + 1]
            val t = if (lengths[seg] > 0f) d / lengths[seg] else 0f
            val t2 = min(1f, t + 0.08f)
            val sp = project(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t) ?: continue
            val sa = project(a[0] + (b[0] - a[0]) * t2, a[1] + (b[1] - a[1]) * t2, a[2] + (b[2] - a[2]) * t2) ?: continue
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
            drawPath(tri, color.copy(alpha = 0.92f))
        }
    }
}
