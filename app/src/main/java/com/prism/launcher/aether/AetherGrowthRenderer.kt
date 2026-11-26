package com.prism.launcher.aether

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/**
 * The brain wiring itself (Phase 0), drawn on the connectome tab -- the in-app counterpart of the
 * Python dashboard's Neurogenesis panel (`diagnostics/web/index.html`). It plays
 * [AetherGrowthTelemetry]'s events at a watchable pace: neurons pop in where development places
 * them (a top-down view, coloured by population), growth cones travel from each soma to where it
 * lands, the synapse count climbs through synaptogenesis, spontaneous waves ripple out from the
 * retina and cochlea, pruning thins the axons, and each sleep's rewiring pulses through the regions.
 *
 * Driven by [AetherBrainView]'s tick; owns no thread of its own.
 */
class AetherGrowthRenderer {

    private class Pop(val name: String, val size: Int, val points: List<LongArray>, val born: Long)
    private class Axon(val pre: String, val from: LongArray, val to: LongArray, val born: Long)
    private class Ring(val x: Long, val y: Long, val born: Long, val sleep: Boolean)

    private val pops = LinkedHashMap<String, Pop>()
    private val axons = ArrayList<Axon>()
    private val rings = ArrayList<Ring>()
    private val series = ArrayList<Pair<Int, Long>>()   // (kind, synapses)
    private var minX = 0L; private var maxX = 1L; private var minY = 0L; private var maxY = 1L
    private var bounded = false
    private var neurons = 0L; private var cones = 0; private var synapses = 0L; private var sleeps = 0
    private var stage = "waiting for growth"
    private var pruneDim = 1f

    private var played = 0                 // events of the current log applied so far
    private var seenSequence = -1L
    private var lastStep = 0L
    private var lastEventAt = 0L

    /** Whether the view should be showing growth: while it is happening, and for a while after. */
    var forced = false
    val hasGrowth: Boolean get() = pops.isNotEmpty()
    fun recentlyActive(now: Long) = now - lastEventAt < LINGER_MS

    /** Starts the current growth again from its first event. */
    fun replay() { reset(); played = 0 }

    private fun reset() {
        pops.clear(); axons.clear(); rings.clear(); series.clear()
        bounded = false; neurons = 0; cones = 0; synapses = 0; pruneDim = 1f; stage = "waiting for growth"
    }

    /** Applies the next events of the log, paced so a fast growth is still watchable. */
    fun update(now: Long) {
        val sequence = AetherGrowthTelemetry.sequence
        if (sequence == seenSequence && played >= logSize) return
        seenSequence = sequence
        // A new growth restarts the log: play it from the top.
        val generation = AetherGrowthTelemetry.generation
        if (generation != seenGeneration) { reset(); played = 0; seenGeneration = generation }
        val log = AetherGrowthTelemetry.snapshot()
        logSize = log.size
        if (played > log.size) { reset(); played = 0 }
        val backlog = log.size - played
        if (backlog <= 0) return
        val gap = when { backlog > 400 -> 15L; backlog > 100 -> 60L; else -> 140L }
        if (now - lastStep < gap) return
        var n = if (backlog > 400) 6 else 1
        while (n-- > 0 && played < log.size) apply(log[played++], now)
        lastStep = now
        lastEventAt = now
    }

    private var logSize = 0
    private var seenGeneration = -1L

    private fun extend(x: Long, y: Long) {
        if (!bounded) { minX = x; maxX = x; minY = y; maxY = y; bounded = true }
        minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y)
    }

    private fun centroid(name: String): Pair<Long, Long>? {
        val p = pops[name] ?: return null
        if (p.points.isEmpty()) return null
        return (p.points.sumOf { it[0] } / p.points.size) to (p.points.sumOf { it[1] } / p.points.size)
    }

    private fun apply(e: AetherGrowthTelemetry.Event, now: Long) {
        when (e) {
            is AetherGrowthTelemetry.Event.Begin -> { reset(); stage = "seed ${e.seed}: placing neurons" }
            is AetherGrowthTelemetry.Event.Placed -> {
                pops[e.population] = Pop(e.population, e.size, e.points, now)
                for (q in e.points) extend(q[0], q[1])
                neurons += e.size
                stage = "migration: ${e.population}"
            }
            is AetherGrowthTelemetry.Event.Axons -> {
                for (p in e.paths) { extend(p[3], p[4]); axons += Axon(e.pre, longArrayOf(p[0], p[1]), longArrayOf(p[3], p[4]), now) }
                cones += e.paths.size
                stage = "growth cones: ${e.pre} → ${e.post}"
            }
            is AetherGrowthTelemetry.Event.Formed -> stage = "synapses forming in ${e.layer}"
            is AetherGrowthTelemetry.Event.Synaptogenesis -> { synapses = e.total; series += KIND_FORM to e.total; stage = "synaptogenesis wave ${e.substep}" }
            is AetherGrowthTelemetry.Event.Wave -> {
                synapses = e.total; series += KIND_WAVE to e.total
                for (name in listOf("retina_map", "cochlea")) centroid(name)?.let { (x, y) -> rings += Ring(x, y, now, false) }
                stage = "spontaneous activity, wave ${e.index + 1}"
            }
            is AetherGrowthTelemetry.Event.Pruning -> {
                if (synapses > 0) pruneDim = maxOf(0.25f, pruneDim * e.total.toFloat() / synapses)
                synapses = e.total; series += KIND_PRUNE to e.total
                stage = "microglial pruning, pass ${e.pass + 1}"
            }
            is AetherGrowthTelemetry.Event.Capped -> { synapses = e.total; series += KIND_CAP to e.total; stage = "adult synapse budget" }
            is AetherGrowthTelemetry.Event.Done -> { synapses = e.synapses; stage = "wired: %,d synapses".format(e.synapses) }
            is AetherGrowthTelemetry.Event.Rewire -> {
                sleeps++
                synapses += e.formed - e.retracted; series += KIND_SLEEP to synapses
                for (name in pops.keys) centroid(name)?.let { (x, y) -> rings += Ring(x, y, now, true) }
                stage = "sleep ${e.epoch + 1}: −${e.retracted} / +${e.formed} synapses"
            }
        }
    }

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f }

    private fun hue(name: String): Float { var h = 0; for (c in name) h = (h * 31 + c.code) % 360; return h.toFloat() }
    private fun colour(name: String, alpha: Float): Int =
        Color.HSVToColor((alpha * 255).toInt().coerceIn(0, 255), floatArrayOf(hue(name), 0.75f, 1f))

    fun draw(canvas: Canvas, w: Float, h: Float, dark: Boolean, now: Long) {
        canvas.drawColor(if (dark) Color.parseColor("#05060A") else Color.parseColor("#F4F5F8"))
        val chartH = h * 0.16f
        val top = 56f
        val areaH = h - chartH - top - 70f
        val pad = 24f
        val sx = (w - 2 * pad) / maxOf(1L, maxX - minX).toFloat()
        val sy = areaH / maxOf(1L, maxY - minY).toFloat()
        val s = minOf(sx, sy)
        val ox = pad + ((w - 2 * pad) - s * (maxX - minX)) / 2f
        val oy = top + (areaH - s * (maxY - minY)) / 2f
        fun px(x: Long) = ox + (x - minX) * s
        fun py(y: Long) = oy + (y - minY) * s

        // Axons: a growth cone travels from soma to landing site, then the axon stays.
        for (a in axons) {
            val t = ((now - a.born) / 700f).coerceIn(0f, 1f)
            val x0 = px(a.from[0]); val y0 = py(a.from[1])
            val xt = x0 + (px(a.to[0]) - x0) * t; val yt = y0 + (py(a.to[1]) - y0) * t
            line.color = colour(a.pre, 0.25f * pruneDim)
            canvas.drawLine(x0, y0, xt, yt, line)
            if (t < 1f) { dot.color = if (dark) Color.WHITE else Color.BLACK; canvas.drawCircle(xt, yt, 3f, dot) }
        }
        // Neurons pop in as they are placed.
        for (p in pops.values) {
            val shown = minOf(p.points.size, kotlin.math.ceil(p.points.size * ((now - p.born) / 900f).coerceIn(0f, 1f)).toInt())
            dot.color = colour(p.name, 0.9f)
            for (i in 0 until shown) {
                val q = p.points[i]
                canvas.drawCircle(px(q[0]), py(q[1]), 2f + 0.4f * q[3].toFloat(), dot)
            }
        }
        // Waves and sleep pulses.
        val it = rings.iterator()
        while (it.hasNext()) {
            val r = it.next()
            val t = (now - r.born) / 1200f
            if (t > 1f) { it.remove(); continue }
            ring.color = if (r.sleep) Color.argb((200 * (1 - t)).toInt(), 160, 140, 255) else Color.argb((255 * (1 - t)).toInt(), 120, 255, 200)
            canvas.drawCircle(px(r.x), py(r.y), 8f + 90f * t, ring)
        }

        val fg = if (dark) Color.argb(235, 230, 235, 245) else Color.argb(235, 30, 30, 40)
        val dim = if (dark) Color.argb(170, 200, 200, 210) else Color.argb(170, 80, 80, 90)
        text.color = fg
        canvas.drawText("Neurogenesis · $stage", pad, 36f, text)
        small.color = dim
        canvas.drawText("neurons %,d   growth cones %,d   synapses %,d   sleeps %d".format(neurons, cones, synapses, sleeps),
            pad, h - chartH - 30f, small)
        canvas.drawText("tap: activity / growth · long-press: replay", pad, h - 10f, small)
        drawTrajectory(canvas, pad, h - chartH - 16f, w - 2 * pad, chartH - 28f)
    }

    private fun drawTrajectory(canvas: Canvas, x: Float, y: Float, w: Float, h: Float) {
        if (series.size < 2) return
        val max = maxOf(1L, series.maxOf { it.second }).toFloat()
        val step = w / (series.size - 1)
        line.strokeWidth = 3f
        for (i in 1 until series.size) {
            line.color = KIND_COLOURS[series[i].first]
            canvas.drawLine(x + (i - 1) * step, y + h - h * series[i - 1].second / max, x + i * step, y + h - h * series[i].second / max, line)
        }
        line.strokeWidth = 1.2f
    }

    companion object {
        /** How long the growth stays on screen after the last event before activity returns. */
        const val LINGER_MS = 15_000L
        private const val KIND_FORM = 0
        private const val KIND_WAVE = 1
        private const val KIND_PRUNE = 2
        private const val KIND_CAP = 3
        private const val KIND_SLEEP = 4
        private val KIND_COLOURS = intArrayOf(Color.parseColor("#34D399"), Color.parseColor("#22D3EE"),
            Color.parseColor("#F87171"), Color.parseColor("#FBBF24"), Color.parseColor("#A78BFA"))
    }
}
