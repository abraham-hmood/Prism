package com.prism.launcher.circuits

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The EDA canvas: a PCB (solder mask, copper pads, silkscreen) or an integrated-circuit die (metal
 * layers over silicon), with the same parts and the same live simulation as the breadboard.
 *
 * Tap a part (or a pad) to start a trace and another to end it; the trace is routed on the active
 * layer by [EdaRouter]. Long-press empty board for the breadboard's own menu (multimeter probes,
 * add component, reset); long-press a part for its popup. Double-tap a trace to delete it.
 *
 * While the circuit runs, electrons travel the electronic traces as blue triangles and photons the
 * fiber traces as gold triangles, each pointing the way it moves.
 */
class CircuitEdaView(context: Context) : View(context) {

    var design: EdaDesign = EdaDesign()
        set(value) {
            field = value
            invalidate()
        }
    var traceKind: TraceKind = TraceKind.ELECTRICAL
    var theme: CircuitTheme? = null
        set(value) { field = value; invalidate() }

    var onLongPressEmpty: ((BoardHole, Float, Float) -> Unit)? = null
    var onOpenComponent: ((PlacedCircuitComponent) -> Unit)? = null
    var onDesignChanged: ((EdaDesign) -> Unit)? = null
    var onHint: ((String) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val baseCell = 15f * density
    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var positioned = false
    private var phase = 0f
    private var lastFrame = 0L
    private val started = SystemClock.uptimeMillis()

    /** The first end of a trace being drawn: a pin, or a whole part (its pin is chosen at the end). */
    private var pending: CircuitNode? = null
    private var pendingPart: String? = null

    private var downX = 0f
    private var downY = 0f
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var longFired = false
    private var pinchStart = 0f
    private var pinchScale = 1f
    private var pinchFocusX = 0f
    private var pinchFocusY = 0f
    private var pinchBaseX = 0f
    private var pinchBaseY = 0f
    private var lastTapAt = 0L
    private var lastTapTrace: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val slop = dp(6f)

    private val longPress = Runnable {
        if (moved || longFired) return@Runnable
        longFired = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val part = partAt(downX, downY)
        if (part != null) onOpenComponent?.invoke(part)
        else onLongPressEmpty?.invoke(holeAt(downX, downY), downRawX, downRawY)
    }

    companion object {
        val ELECTRON_BLUE = 0xFF3D8BFF.toInt()
        val PHOTON_GOLD = 0xFFFFC233.toInt()
        private val PCB_MASK = 0xFF0B3D2A.toInt()
        private val PCB_GRID = 0x2EFFFFFF
        private val SILK = 0xFFF1F4EE.toInt()
        private val COPPER = 0xFFD4A537.toInt()
        private val DIE = 0xFF171B26.toInt()
        private val DIE_GRID = 0x22B8C2FF
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "EDA layout. Tap a part to open it; tap a pad, then another pad or part, to route a trace. Long-press for parts."
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!positioned && w > 0) {
            fit(w, h)
            positioned = true
        }
    }

    /** Frames the whole design (or the origin for an empty one). */
    fun fit(w: Int = width, h: Int = height) {
        val fps = design.session.placed.map(EdaFootprints::of)
        if (fps.isEmpty()) {
            scale = 1f; offsetX = w / 2f; offsetY = h / 2f
        } else {
            val l = fps.minOf { it.left } - 3; val r = fps.maxOf { it.right } + 3
            val t = fps.minOf { it.top } - 3; val b = fps.maxOf { it.bottom } + 3
            scale = min(w / ((r - l + 1) * baseCell), (h * 0.8f) / ((b - t + 1) * baseCell)).coerceIn(0.35f, 2.4f)
            val cell = baseCell * scale
            offsetX = w / 2f - (l + r) / 2f * cell
            offsetY = h * 0.55f - (t + b) / 2f * cell
        }
        invalidate()
    }

    private fun cell(): Float = baseCell * scale
    private fun sx(x: Int): Float = offsetX + x * cell()
    private fun sy(y: Int): Float = offsetY + y * cell()
    private fun sx(x: Float): Float = offsetX + x * cell()
    private fun sy(y: Float): Float = offsetY + y * cell()

    // ── Drawing ─────────────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = theme
        val ic = design.substrate == EdaSubstrate.IC
        val seconds = (SystemClock.uptimeMillis() - started) / 1000.0
        val sim = design.session.simulate(seconds)
        val running = sim.power.isPowered && design.traces.isNotEmpty()
        val now = System.nanoTime()
        if (running || sim.logic.signals.isNotEmpty()) {
            if (lastFrame > 0) phase = (phase + (now - lastFrame) / 1e9f * 0.55f) % 1f
            lastFrame = now
            postInvalidateOnAnimation()
        } else lastFrame = 0

        canvas.drawColor(if (ic) DIE else PCB_MASK)
        drawGrid(canvas, ic)
        // Board outline around the design: the board edge (PCB) or die seal ring (IC).
        val fps = design.session.placed.map(EdaFootprints::of)
        if (fps.isNotEmpty()) {
            val l = sx(fps.minOf { it.left } - 4f) ; val r = sx(fps.maxOf { it.right } + 4f)
            val top = sy(fps.minOf { it.top } - 4f); val b = sy(fps.maxOf { it.bottom } + 4f)
            canvas.drawRoundRect(RectF(l, top, r, b), dp(10f), dp(10f), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = dp(if (ic) 3f else 2f)
                color = if (ic) 0xFF8E99C7.toInt() else 0xFFCFD8C9.toInt()
                if (!ic) pathEffect = DashPathEffect(floatArrayOf(dp(8f), dp(5f)), 0f)
            })
        }

        // Inactive layers first, dimmed; the active layer last and solid.
        val active = design.activeLayerId
        val ordered = design.traces.values.sortedBy { if (it.layerId == active) 1 else 0 }
        ordered.forEach { trace -> drawTrace(canvas, trace, trace.layerId == active) }
        design.session.placed.forEach { part -> drawPart(canvas, part, sim, ic, design.layerOf(part.id) == active) }
        drawSpaserBeams(canvas, sim)
        drawFlow(canvas, sim)

        // The pending trace end.
        val p = pending
        if (p != null) {
            val point = EdaFootprints.point(design, p)?.let { PointF(sx(it.x), sy(it.y)) }
            val part = pendingPart?.let { design.session.placedById(it) }
            val sel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = dp(2.2f); color = t?.accent ?: Color.CYAN
            }
            if (part != null) {
                val fp = EdaFootprints.of(part)
                canvas.drawRoundRect(RectF(sx(fp.left - 1.5f), sy(fp.top - 1.5f), sx(fp.right + 1.5f), sy(fp.bottom + 1.5f)), dp(6f), dp(6f), sel)
            } else if (point != null) canvas.drawCircle(point.x, point.y, dp(9f), sel)
        }

        if (design.session.placed.isEmpty()) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xCCFFFFFF.toInt(); textSize = 13f * density; textAlign = Paint.Align.CENTER
            }
            canvas.drawText(if (ic) "Empty die" else "Empty board", width / 2f, height / 2f, paint)
            paint.textSize = 10.5f * density
            paint.color = 0x99FFFFFF.toInt()
            canvas.drawText("Long-press to add a part · tap a pad, then another, to route a trace", width / 2f, height / 2f + 20f * density, paint)
        }
    }

    private fun drawGrid(canvas: Canvas, ic: Boolean) {
        val c = cell()
        if (c < 5f) return
        val left = ((-offsetX) / c).toInt() - 1
        val right = ((width - offsetX) / c).toInt() + 1
        val top = ((-offsetY) / c).toInt() - 1
        val bottom = ((height - offsetY) / c).toInt() + 1
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (ic) DIE_GRID else PCB_GRID; strokeWidth = 1f }
        if (ic) {
            for (x in left..right) if (Math.floorMod(x, 2) == 0) canvas.drawLine(sx(x), 0f, sx(x), height.toFloat(), paint)
            for (y in top..bottom) if (Math.floorMod(y, 2) == 0) canvas.drawLine(0f, sy(y), width.toFloat(), sy(y), paint)
        } else {
            val r = max(0.8f, 0.9f * density * scale)
            for (x in left..right) for (y in top..bottom) canvas.drawCircle(sx(x), sy(y), r, paint)
        }
    }

    private fun layerColor(id: String): Int = design.layers.firstOrNull { it.id == id }?.color ?: COPPER

    private fun tracePath(trace: EdaTrace): Path? {
        if (trace.path.size < 2) return null
        return Path().apply {
            moveTo(sx(trace.path[0].x), sy(trace.path[0].y))
            trace.path.drop(1).forEach { lineTo(sx(it.x), sy(it.y)) }
        }
    }

    private fun drawTrace(canvas: Canvas, trace: EdaTrace, activeLayer: Boolean) {
        val path = tracePath(trace) ?: return
        val alpha = if (activeLayer) 255 else 95
        if (trace.kind == TraceKind.FIBER) {
            // A fiber: wide translucent cladding with a bright core.
            canvas.drawPath(path, stroke(argbWithAlpha(PHOTON_GOLD, (alpha * 0.32f).toInt()), dp(6.5f) * min(1.4f, scale)))
            canvas.drawPath(path, stroke(argbWithAlpha(0xFFFFE9A8.toInt(), alpha), dp(1.8f) * min(1.4f, scale)))
        } else {
            canvas.drawPath(path, stroke(argbWithAlpha(layerColor(trace.layerId), alpha), max(dp(1.6f), cell() * 0.26f)))
        }
        if (trace.conflicted && activeLayer) {
            canvas.drawPath(path, stroke(0xAAFF3B30.toInt(), dp(1f)).apply { pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f) })
        }
    }

    private fun drawPart(canvas: Canvas, part: PlacedCircuitComponent, sim: CircuitSimulation, ic: Boolean, activeLayer: Boolean) {
        val fp = EdaFootprints.of(part)
        val body = RectF(sx(fp.left - 0.45f), sy(fp.top - 0.45f), sx(fp.right + 0.45f), sy(fp.bottom + 0.45f))
        val look = CircuitVisuals.appearance(part.component)
        val dim = if (activeLayer) 255 else 120
        val output = sim.outputFor(part.id)
        val powered = sim.power.isPowered(part.id)

        if (ic) {
            // A standard cell: a filled block with diffusion stripes, coloured by family.
            val fill = when {
                part.component.logic != null && part.component.category == CircuitCategory.PHOTONIC -> 0xFF4A3B12.toInt()
                part.component.logic != null -> 0xFF2D3A63.toInt()
                part.component.category == CircuitCategory.PHOTONIC -> 0xFF3F3414.toInt()
                part.component.archetype == ComponentArchetype.POWER_SOURCE -> 0xFF4A2626.toInt()
                else -> 0xFF2F3647.toInt()
            }
            canvas.drawRect(body, fill(argbWithAlpha(fill, dim)))
            val stripe = fill(argbWithAlpha(0xFF6B7AB8.toInt(), dim / 3))
            var x = body.left + dp(3f)
            while (x < body.right - dp(2f)) { canvas.drawRect(x, body.top + dp(2f), x + dp(1.5f), body.bottom - dp(2f), stripe); x += dp(6f) }
            canvas.drawRect(body, stroke(argbWithAlpha(0xFFB8C2FF.toInt(), dim), dp(1f)))
        } else {
            canvas.drawRoundRect(body, dp(3f), dp(3f), fill(argbWithAlpha(0xFF082E1F.toInt(), dim)))
            canvas.drawRoundRect(body, dp(3f), dp(3f), stroke(argbWithAlpha(SILK, dim), dp(1.3f)))
            // Pin-1 notch, as on every IC footprint.
            if (part.component.category == CircuitCategory.DIGITAL || part.component.category == CircuitCategory.ANALOG) {
                canvas.drawCircle(body.left + dp(4f), body.top + dp(4f), dp(1.6f), fill(argbWithAlpha(SILK, dim)))
            }
        }

        drawSymbol(canvas, part, body, look, output, powered, argbWithAlpha(if (ic) 0xFFE2E7FF.toInt() else SILK, dim))

        // Pads.
        fp.pads.values.forEach { pad ->
            val r = max(dp(2.2f), cell() * 0.3f)
            val color = if (ic) 0xFFB8C2FF.toInt() else COPPER
            canvas.drawRect(sx(pad.x) - r, sy(pad.y) - r, sx(pad.x) + r, sy(pad.y) + r, fill(argbWithAlpha(color, dim)))
        }

        // Reference designator above, powered badge.
        val ref = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argbWithAlpha(if (ic) 0xFFB8C2FF.toInt() else SILK, dim)
            textSize = max(7f * density, cell() * 0.55f).coerceAtMost(12f * density)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        canvas.drawText(part.id, body.left, body.top - dp(3f), ref)
        canvas.drawCircle(body.right - dp(3f), body.top + dp(3f), dp(2.2f),
            fill(if (powered) (theme?.accent ?: 0xFF7CE2BB.toInt()) else 0x66FFFFFF))
    }

    /** The part's schematic symbol inside its footprint -- the EDA view's icon for it. */
    private fun drawSymbol(
        canvas: Canvas, part: PlacedCircuitComponent, r: RectF, look: ComponentAppearance,
        output: CircuitOutputState?, powered: Boolean, ink: Int,
    ) {
        val c = part.component
        val pen = stroke(ink, max(dp(1.1f), cell() * 0.09f))
        val cx = r.centerX(); val cy = r.centerY()
        val w = r.width() * 0.62f; val h = r.height() * 0.58f
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink; textAlign = Paint.Align.CENTER
            textSize = (min(r.height() * 0.28f, r.width() * 0.2f)).coerceIn(6f * density, 14f * density)
        }
        val logic = c.logic
        when {
            logic != null -> drawGate(canvas, logic, RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), pen, output?.active == true)
            c.archetype == ComponentArchetype.LOGIC_INPUT -> {
                val on = design.session.switches[part.id] == true
                val track = RectF(cx - w / 2, cy - h / 4, cx + w / 2, cy + h / 4)
                canvas.drawRoundRect(track, h / 4, h / 4, fill(argbWithAlpha(if (on) 0xFF34C759.toInt() else 0xFF555A63.toInt(), Color.alpha(ink))))
                val knobX = if (on) track.right - h / 4 else track.left + h / 4
                canvas.drawCircle(knobX, cy, h / 4 - dp(1f), fill(ink))
                canvas.drawText(if (on) "1" else "0", cx, track.bottom + text.textSize, text)
            }
            c.archetype == ComponentArchetype.SIGNAL_SOURCE -> {
                val wave = c.waveform ?: Waveform.SQUARE
                val path = Path()
                val steps = 40
                for (i in 0..steps) {
                    val x = cx - w / 2 + w * i / steps
                    val y = cy + h / 2 - h * wave.level(i / (steps / 2.0)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                canvas.drawPath(path, pen)
                val level = output?.level ?: 0f
                canvas.drawCircle(cx + w / 2 + dp(3f), cy + h / 2 - h * level, dp(2.2f), fill(ELECTRON_BLUE))
            }
            c.archetype == ComponentArchetype.POWER_SOURCE -> {
                canvas.drawLine(cx - w * 0.3f, cy - h * 0.22f, cx + w * 0.3f, cy - h * 0.22f, pen)
                canvas.drawLine(cx - w * 0.16f, cy + h * 0.1f, cx + w * 0.16f, cy + h * 0.1f, pen)
                canvas.drawText(powerSpecOf(c)?.let { "%.1f V".format(it.voltage) } ?: "+ −", cx, cy + h * 0.5f, text)
            }
            c.archetype == ComponentArchetype.LED || look.style == BodyStyle.LED_DOME -> {
                val tri = Path().apply { moveTo(cx - w * 0.25f, cy - h * 0.35f); lineTo(cx - w * 0.25f, cy + h * 0.35f); lineTo(cx + w * 0.2f, cy); close() }
                if (output?.active == true) canvas.drawCircle(cx, cy, max(w, h) * 0.75f, fill(argbWithAlpha(output.color, 90)))
                canvas.drawPath(tri, if (output?.active == true) fill(output.color) else pen)
                canvas.drawLine(cx + w * 0.2f, cy - h * 0.35f, cx + w * 0.2f, cy + h * 0.35f, pen)
            }
            c.archetype == ComponentArchetype.DISPLAY -> {
                val screen = RectF(r.left + dp(4f), r.top + dp(4f), r.right - dp(4f), r.bottom - dp(4f))
                canvas.drawRect(screen, fill(argbWithAlpha(0xFF04060A.toInt(), Color.alpha(ink))))
                if (output?.active == true) {
                    CircuitArt.drawDisplayScene(canvas, DisplayRenderer.scene(c, output), screen, density)
                } else canvas.drawText(look.label, cx, cy + text.textSize / 3, text)
            }
            look.style == BodyStyle.AXIAL && "resistor" in c.typeName.lowercase() -> {
                val path = Path().apply {
                    moveTo(cx - w / 2, cy)
                    val n = 6
                    for (i in 1..n) lineTo(cx - w / 2 + w * i / n - w / (2 * n), cy + (if (i % 2 == 0) h / 3 else -h / 3))
                    lineTo(cx + w / 2, cy)
                }
                canvas.drawPath(path, pen)
            }
            look.style == BodyStyle.RADIAL || "capacitor" in c.typeName.lowercase() -> {
                canvas.drawLine(cx - w * 0.08f, cy - h * 0.4f, cx - w * 0.08f, cy + h * 0.4f, pen)
                canvas.drawLine(cx + w * 0.08f, cy - h * 0.4f, cx + w * 0.08f, cy + h * 0.4f, pen)
            }
            else -> canvas.drawText(look.label, cx, cy + text.textSize / 3, text)
        }
    }

    /** SPASER emitters firing at their receivers (GST cells, photodiodes, harvesters): a pulsing beam. */
    private fun drawSpaserBeams(canvas: Canvas, sim: CircuitSimulation) {
        sim.spaserLinks.forEach { link ->
            val a = design.session.placedById(link.emitterId) ?: return@forEach
            val b = design.session.placedById(link.receiverId) ?: return@forEach
            val ax = sx(a.hole.column); val ay = sy(a.hole.row)
            val bx = sx(b.hole.column); val by = sy(b.hole.row)
            val color = spaserBandColor(link.band)
            val pulse = 0.55f + 0.45f * kotlin.math.sin(phase * 2f * Math.PI.toFloat() * 3f)
            canvas.drawLine(ax, ay, bx, by, stroke(argbWithAlpha(color, (90 * pulse).toInt()), dp(7f)))
            canvas.drawLine(ax, ay, bx, by, stroke(argbWithAlpha(color, (230 * pulse).toInt()), dp(2f)))
            canvas.drawCircle(bx, by, dp(9f) * pulse, stroke(argbWithAlpha(color, 200), dp(1.6f)))
        }
    }

    /** Distinctive-shape gate symbols: AND (D), OR (shield), XOR (shield + extra arc), NOT (triangle), bubbles for the inverted forms. */
    private fun drawGate(canvas: Canvas, logic: LogicFunction, r: RectF, pen: Paint, high: Boolean) {
        val bubble = logic in setOf(LogicFunction.NOT, LogicFunction.NAND, LogicFunction.NOR, LogicFunction.XNOR)
        val br = r.height() * 0.1f
        val body = RectF(r.left, r.top, r.right - if (bubble) br * 2 else 0f, r.bottom)
        val path = Path()
        when (logic) {
            LogicFunction.AND, LogicFunction.NAND -> {
                path.moveTo(body.left, body.top)
                path.lineTo(body.centerX(), body.top)
                path.arcTo(RectF(body.centerX() - body.width() / 2, body.top, body.right, body.bottom), -90f, 180f)
                path.lineTo(body.left, body.bottom)
                path.close()
            }
            LogicFunction.NOT, LogicFunction.BUFFER -> {
                path.moveTo(body.left, body.top); path.lineTo(body.right, body.centerY()); path.lineTo(body.left, body.bottom); path.close()
            }
            else -> {
                path.moveTo(body.left, body.top)
                path.quadTo(body.left + body.width() * 0.6f, body.top, body.right, body.centerY())
                path.quadTo(body.left + body.width() * 0.6f, body.bottom, body.left, body.bottom)
                path.quadTo(body.left + body.width() * 0.25f, body.centerY(), body.left, body.top)
                if (logic == LogicFunction.XOR || logic == LogicFunction.XNOR) {
                    val extra = Path().apply {
                        moveTo(body.left - br * 1.4f, body.top)
                        quadTo(body.left - br * 1.4f + body.width() * 0.25f, body.centerY(), body.left - br * 1.4f, body.bottom)
                    }
                    canvas.drawPath(extra, pen)
                }
            }
        }
        if (high) canvas.drawPath(path, fill(argbWithAlpha(ELECTRON_BLUE, 70)))
        canvas.drawPath(path, pen)
        if (bubble) canvas.drawCircle(body.right + br, body.centerY(), br, pen)
    }

    /**
     * Electrons on electronic traces (blue) and photons on fiber traces (gold), as triangles that
     * point along their direction of travel. Electron direction comes from the simulator (negative
     * terminal to positive, the reverse of conventional current); photons leave the optical output
     * that drives the fiber.
     */
    private fun drawFlow(canvas: Canvas, sim: CircuitSimulation) {
        if (!sim.power.isPowered) return
        design.traces.values.forEach { trace ->
            val wire = design.session.wires.firstOrNull { it.id == trace.wireId } ?: return@forEach
            if (trace.path.size < 2) return@forEach
            val fiber = trace.kind == TraceKind.FIBER
            val direction = if (fiber) photonDirection(wire, sim) else sim.directionFor(wire)
            if (direction == 0) return@forEach
            val points = trace.path.map { PointF(sx(it.x), sy(it.y)) }.let { if (direction > 0) it else it.reversed() }
            val lengths = points.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }
            val total = lengths.sum()
            if (total < dp(8f)) return@forEach
            val count = (total / dp(if (fiber) 34f else 44f)).roundToInt().coerceIn(1, 14)
            val color = if (fiber) PHOTON_GOLD else ELECTRON_BLUE
            val size = dp(if (fiber) 4.6f else 4.2f)
            for (i in 0 until count) {
                var d = ((phase * (if (fiber) 1.6f else 1f) + i.toFloat() / count) % 1f) * total
                var seg = 0
                while (seg < lengths.size - 1 && d > lengths[seg]) { d -= lengths[seg]; seg++ }
                val a = points[seg]; val b = points[seg + 1]
                val len = lengths[seg].coerceAtLeast(0.001f)
                val ux = (b.x - a.x) / len; val uy = (b.y - a.y) / len
                val x = a.x + ux * d; val y = a.y + uy * d
                val tri = Path().apply {
                    moveTo(x + ux * size, y + uy * size)
                    lineTo(x - ux * size * 0.7f - uy * size * 0.75f, y - uy * size * 0.7f + ux * size * 0.75f)
                    lineTo(x - ux * size * 0.7f + uy * size * 0.75f, y - uy * size * 0.7f - ux * size * 0.75f)
                    close()
                }
                canvas.drawPath(tri, fill(argbWithAlpha(color, 235)))
            }
        }
    }

    /** +1 when light runs from → to: from the end that is an optical output (an emitter's pin). */
    private fun photonDirection(wire: CircuitWire, sim: CircuitSimulation): Int {
        fun emits(node: CircuitNode): Boolean {
            if (node !is CircuitNode.Pin) return false
            val part = design.session.placedById(node.componentId) ?: return false
            val role = CircuitPins.pinsFor(part.component).firstOrNull { it.id == node.pinId }?.role
            val live = sim.power.isPowered(part.id) || (sim.logic.outputs[part.id] == true)
            return role == PinRole.OUTPUT && live
        }
        return when {
            emits(wire.from) -> 1
            emits(wire.to) -> -1
            else -> sim.directionFor(wire)
        }
    }

    // ── Touch ───────────────────────────────────────────────────────────────────────────────

    private fun holeAt(x: Float, y: Float) = BoardHole(((x - offsetX) / cell()).roundToInt(), ((y - offsetY) / cell()).roundToInt())

    private fun partAt(x: Float, y: Float): PlacedCircuitComponent? = design.session.placed.asReversed().firstOrNull { part ->
        val fp = EdaFootprints.of(part)
        x >= sx(fp.left - 0.8f) && x <= sx(fp.right + 0.8f) && y >= sy(fp.top - 0.8f) && y <= sy(fp.bottom + 0.8f)
    }

    private fun padAt(x: Float, y: Float): CircuitNode.Pin? {
        val reach = max(dp(11f), cell() * 0.55f)
        var best: CircuitNode.Pin? = null
        var bestD = Float.MAX_VALUE
        design.session.placed.forEach { part ->
            EdaFootprints.of(part).pads.forEach { (pin, p) ->
                val d = hypot(x - sx(p.x), y - sy(p.y))
                if (d < reach && d < bestD) { bestD = d; best = CircuitNode.Pin(part.id, pin) }
            }
        }
        return best
    }

    private fun traceAt(x: Float, y: Float): EdaTrace? {
        val reach = dp(9f)
        return design.traces.values.firstOrNull { trace ->
            trace.path.zipWithNext().any { (a, b) -> segment(x, y, sx(a.x), sy(a.y), sx(b.x), sy(b.y)) < reach }
        }
    }

    private fun segment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        if (l2 == 0f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    private fun handleTap(x: Float, y: Float) {
        val pad = padAt(x, y)
        val part = if (pad == null) partAt(x, y) else design.session.placedById(pad.componentId)
        if (pad == null && part == null) {
            val trace = traceAt(x, y)
            val now = SystemClock.uptimeMillis()
            if (trace != null && trace.wireId == lastTapTrace && now - lastTapAt < 380) {
                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                lastTapTrace = null
                onDesignChanged?.invoke(design.withoutTrace(trace.wireId))
                return
            }
            lastTapTrace = trace?.wireId
            lastTapAt = now
            if (trace != null) onHint?.invoke("Double-tap a trace to delete it")
            pending = null; pendingPart = null
            invalidate()
            return
        }
        val first = pending
        val firstPart = pendingPart
        if (first == null && firstPart == null) {
            if (pad == null) {
                // A tap on a part's body is a look at the part, as on the breadboard.
                onOpenComponent?.invoke(part!!)
                return
            }
            pending = pad
            pendingPart = null
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onHint?.invoke("Now tap the pad (or part) the trace ends on")
            invalidate()
            return
        }
        // Second tap: resolve both ends to pins.
        pending = null; pendingPart = null
        val endPart = part!!
        val startPart = design.session.placedById((first as? CircuitNode.Pin)?.componentId ?: firstPart!!) ?: return
        if (startPart.id == endPart.id && (first == null || pad == null)) { invalidate(); return }
        var a: CircuitNode? = first
        var b: CircuitNode? = pad
        if (a == null || b == null) {
            val chosen = EdaPins.choose(design, startPart, endPart)
            if (chosen == null) {
                onHint?.invoke("No free pins left between those parts")
                invalidate()
                return
            }
            if (a == null) a = chosen.first
            if (b == null) b = chosen.second
        }
        val next = design.withTrace(a!!, b!!, traceKind)
        if (next.session.wires.size > design.session.wires.size) {
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            val trace = next.traces[next.session.wires.last().id]
            onHint?.invoke(
                "${a.describe(next.session)} → ${b.describe(next.session)}" +
                    if (trace?.conflicted == true) " · no clean route on this layer" else "",
            )
            onDesignChanged?.invoke(next)
        }
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; downRawX = event.rawX; downRawY = event.rawY
                lastX = event.x; lastY = event.y
                moved = false; longFired = false
                parent?.requestDisallowInterceptTouchEvent(true)
                handler.postDelayed(longPress, 520L)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                handler.removeCallbacks(longPress)
                moved = true
                if (event.pointerCount >= 2) {
                    pinchStart = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    pinchScale = scale
                    pinchFocusX = (event.getX(0) + event.getX(1)) / 2f
                    pinchFocusY = (event.getY(0) + event.getY(1)) / 2f
                    pinchBaseX = offsetX; pinchBaseY = offsetY
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && pinchStart > 0f) {
                    val d = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    val next = (pinchScale * d / pinchStart).coerceIn(0.3f, 3.2f)
                    val ratio = next / pinchScale
                    offsetX = pinchFocusX + (pinchBaseX - pinchFocusX) * ratio
                    offsetY = pinchFocusY + (pinchBaseY - pinchFocusY) * ratio
                    scale = next
                    invalidate()
                } else if (event.pointerCount == 1) {
                    if (abs(event.x - downX) + abs(event.y - downY) > slop) {
                        moved = true
                        handler.removeCallbacks(longPress)
                        offsetX += event.x - lastX
                        offsetY += event.y - lastY
                        invalidate()
                    }
                    lastX = event.x; lastY = event.y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> { pinchStart = 0f; lastX = event.x; lastY = event.y }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!moved && !longFired) { handleTap(event.x, event.y); performClick() }
            }
            MotionEvent.ACTION_CANCEL -> { handler.removeCallbacks(longPress); moved = true }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(longPress)
        super.onDetachedFromWindow()
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    private fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private fun dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
