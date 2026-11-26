package com.prism.launcher.circuits

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3D electronic design automation: stacked tiers, routes in every direction, and a redesign that
 * uses all of it.
 *
 * Each layer of an [EdaDesign] becomes a tier of a stack, the way 3D integration (and Huawei's
 * LogicFolding, which folds one circuit's logic across stacked tiers joined by hybrid bonds) stacks
 * active layers. A part has a position (x, y), a tier (z) and an orientation -- quarter turns about
 * the vertical axis, face-up or flipped face-down, the poses a die actually takes in a stack.
 *
 * Routing is a 3D maze search over a grid of [LEVELS_PER_TIER] levels per tier with all 26
 * neighbour moves -- straight, planar diagonal and 3D diagonal -- each costing its true length
 * (1, √2, √3). Vertical runs are the through-silicon vias and hybrid-bond pillars of a real stack,
 * and they are what make a folded design short: two parts one above the other are a few levels
 * apart instead of a board-length trace.
 */
object Eda3D {

    /** Routing levels between one tier's surface and the next. */
    const val LEVELS_PER_TIER = 3

    private val moves: List<IntArray> = buildList {
        for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) if (dx != 0 || dy != 0 || dz != 0) add(intArrayOf(dx, dy, dz))
    }
    private val moveCost = moves.map { sqrt((it[0] * it[0] + it[1] * it[1] + it[2] * it[2]).toDouble()) }

    fun tierCount(design: EdaDesign): Int = max(1, design.layers.size)

    fun level(part: PlacedCircuitComponent): Int = part.z * LEVELS_PER_TIER

    fun pad3(design: EdaDesign, node: CircuitNode): GridPoint3? = when (node) {
        is CircuitNode.Pin -> design.session.placedById(node.componentId)?.let { part ->
            EdaFootprints.of(part).pads[node.pinId]?.let { GridPoint3(it.x, it.y, level(part)) }
        }
        else -> EdaFootprints.point(design, node)?.let { GridPoint3(it.x, it.y, 0) }
    }

    private class Nets(wires: List<CircuitWire>) {
        private val parent = HashMap<String, String>()
        init { wires.forEach { union(it.from.key, it.to.key) } }
        fun find(v: String): String {
            val p = parent[v] ?: run { parent[v] = v; v }
            if (p == v) return v
            return find(p).also { parent[v] = it }
        }
        fun union(a: String, b: String) { val ra = find(a); val rb = find(b); if (ra != rb) parent[rb] = ra }
    }

    private const val OFF = 4096L
    private fun key(x: Int, y: Int, z: Int): Long = ((x + OFF) * 8192L + (y + OFF)) * 64L + z

    /** Every cell a corner-only 3D path passes through. */
    fun cells(path: List<GridPoint3>): List<GridPoint3> {
        if (path.size < 2) return path
        val out = mutableListOf(path.first())
        for (i in 1 until path.size) {
            val a = path[i - 1]; val b = path[i]
            val dx = Integer.signum(b.x - a.x); val dy = Integer.signum(b.y - a.y); val dz = Integer.signum(b.z - a.z)
            var x = a.x; var y = a.y; var z = a.z
            var guard = 0
            while ((x != b.x || y != b.y || z != b.z) && guard++ < 10_000) {
                if (x != b.x) x += dx
                if (y != b.y) y += dy
                if (z != b.z) z += dz
                out += GridPoint3(x, y, z)
            }
        }
        return out
    }

    fun length(path: List<GridPoint3>): Double = path.zipWithNext().sumOf { (a, b) ->
        val dx = (b.x - a.x).toDouble(); val dy = (b.y - a.y).toDouble(); val dz = (b.z - a.z).toDouble()
        sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** One wire routed in 3D; returns the corner path and whether it fell back to a direct line. */
    fun route(design: EdaDesign, wire: CircuitWire): Pair<List<GridPoint3>, Boolean> {
        val start = pad3(design, wire.from) ?: return emptyList<GridPoint3>() to true
        val goal = pad3(design, wire.to) ?: return emptyList<GridPoint3>() to true
        if (start == goal) return listOf(start) to false
        val nets = Nets(design.session.wires)
        val net = nets.find(wire.from.key)
        val topLevel = (tierCount(design) - 1) * LEVELS_PER_TIER + LEVELS_PER_TIER - 1

        val blocked = HashSet<Long>()
        val near = HashSet<Long>()
        var minX = min(start.x, goal.x); var maxX = max(start.x, goal.x)
        var minY = min(start.y, goal.y); var maxY = max(start.y, goal.y)
        design.session.placed.forEach { part ->
            val fp = EdaFootprints.of(part)
            val z = level(part)
            minX = min(minX, fp.left - 1); maxX = max(maxX, fp.right + 1)
            minY = min(minY, fp.top - 1); maxY = max(maxY, fp.bottom + 1)
            for (x in fp.left..fp.right) for (y in fp.top..fp.bottom) blocked += key(x, y, z)
            fp.pads.forEach { (pinId, p) ->
                if (nets.find(CircuitNode.Pin(part.id, pinId).key) != net) blocked += key(p.x, p.y, z)
            }
        }
        design.traces.values.forEach { trace ->
            if (trace.wireId == wire.id || trace.path3.isEmpty()) return@forEach
            val other = design.session.wires.firstOrNull { it.id == trace.wireId } ?: return@forEach
            if (nets.find(other.from.key) == net) return@forEach
            cells(trace.path3).forEach { c ->
                blocked += key(c.x, c.y, c.z)
                for (m in moves) near += key(c.x + m[0], c.y + m[1], c.z + m[2])
            }
        }
        blocked -= key(start.x, start.y, start.z)
        blocked -= key(goal.x, goal.y, goal.z)
        minX -= 6; maxX += 6; minY -= 6; maxY += 6

        data class Node(val x: Int, val y: Int, val z: Int, val dir: Int, val g: Double, val f: Double)
        fun h(x: Int, y: Int, z: Int): Double {
            val dx = (x - goal.x).toDouble(); val dy = (y - goal.y).toDouble(); val dz = (z - goal.z).toDouble()
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
        fun state(x: Int, y: Int, z: Int, d: Int) = key(x, y, z) * 27 + d
        val best = HashMap<Long, Double>()
        val came = HashMap<Long, Long>()
        val open = PriorityQueue<Node>(compareBy { it.f })
        open += Node(start.x, start.y, start.z, 26, 0.0, h(start.x, start.y, start.z))
        best[state(start.x, start.y, start.z, 26)] = 0.0
        var end: Node? = null
        var expansions = 0
        while (open.isNotEmpty() && expansions < 150_000) {
            val cur = open.poll()
            val cs = state(cur.x, cur.y, cur.z, cur.dir)
            if (cur.g > (best[cs] ?: Double.MAX_VALUE)) continue
            if (cur.x == goal.x && cur.y == goal.y && cur.z == goal.z) { end = cur; break }
            expansions++
            for (d in moves.indices) {
                val m = moves[d]
                val nx = cur.x + m[0]; val ny = cur.y + m[1]; val nz = cur.z + m[2]
                if (nx < minX || nx > maxX || ny < minY || ny > maxY || nz < 0 || nz > topLevel) continue
                val k = key(nx, ny, nz)
                if (k in blocked) continue
                var g = cur.g + moveCost[d]
                if (cur.dir != 26 && cur.dir != d) g += 0.3
                if (k in near) g += 0.35
                val ns = state(nx, ny, nz, d)
                if (g < (best[ns] ?: Double.MAX_VALUE)) {
                    best[ns] = g
                    came[ns] = cs
                    open += Node(nx, ny, nz, d, g, g + h(nx, ny, nz))
                }
            }
        }
        if (end == null) return listOf(start, goal) to true
        val path = ArrayList<GridPoint3>()
        var s: Long? = state(end.x, end.y, end.z, end.dir)
        while (s != null) {
            val cell = s / 27
            val z = (cell % 64).toInt()
            val xy = cell / 64
            path += GridPoint3((xy / 8192L - OFF).toInt(), (xy % 8192L - OFF).toInt(), z)
            s = came[s]
        }
        path.reverse()
        return simplify(path) to false
    }

    private fun simplify(path: List<GridPoint3>): List<GridPoint3> {
        if (path.size <= 2) return path
        val out = mutableListOf(path.first())
        for (i in 1 until path.size - 1) {
            val a = path[i - 1]; val b = path[i]; val c = path[i + 1]
            if (b.x - a.x != c.x - b.x || b.y - a.y != c.y - b.y || b.z - a.z != c.z - b.z) out += b
        }
        out += path.last()
        return out
    }

    /** Routes every wire in 3D, critical nets first; each trace's [EdaTrace.path] becomes its top view. */
    fun routeAll(design: EdaDesign): EdaDesign {
        val order = design.session.wires.sortedWith(
            compareByDescending<CircuitWire> { EdaOptimizer.weight(design.session, it) }.thenBy { w ->
                val a = pad3(design, w.from); val b = pad3(design, w.to)
                if (a == null || b == null) 0 else abs(a.x - b.x) + abs(a.y - b.y) + abs(a.z - b.z)
            },
        )
        var current = design.copy(traces = emptyMap())
        order.forEach { wire ->
            val (path, conflicted) = route(current, wire)
            val previous = design.traces[wire.id]
            val tier = (path.firstOrNull()?.z ?: 0) / LEVELS_PER_TIER
            val layer = design.layers.getOrNull(tier)?.id ?: design.layers.first().id
            val top = path.map { GridPoint(it.x, it.y) }.let { pts -> pts.filterIndexed { i, p -> i == 0 || p != pts[i - 1] } }
            current = current.copy(
                traces = current.traces + (wire.id to EdaTrace(wire.id, layer, previous?.kind ?: TraceKind.ELECTRICAL, top, conflicted, path)),
            )
        }
        return current
    }

    // ── Metrics and redesign ──

    private fun thermal(parts: List<Pair<PlacedCircuitComponent, IntArray>>, tiers: Int): Double {
        var total = 0.0
        for (i in parts.indices) {
            val (a, pa) = parts[i]
            val qa = EdaOptimizer.heat(a.component)
            // The heat sink is on the top tier: every tier below adds thermal resistance.
            total += qa * (tiers - 1 - pa[2]) * 0.15
            for (j in i + 1 until parts.size) {
                val (b, pb) = parts[j]
                val dx = (pa[0] - pb[0]).toDouble(); val dy = (pa[1] - pb[1]).toDouble()
                val dz = ((pa[2] - pb[2]) * LEVELS_PER_TIER).toDouble()
                total += qa * EdaOptimizer.heat(b.component) / (1.0 + dx * dx + dy * dy + dz * dz)
            }
        }
        return total
    }

    fun metrics(design: EdaDesign): EdaMetrics {
        var length = 0.0
        var critical = 0.0
        var collisions = 0
        val owner = HashMap<Long, MutableSet<String>>()
        val nets = Nets(design.session.wires)
        val bodies = HashSet<Long>()
        design.session.placed.forEach { part ->
            val fp = EdaFootprints.of(part)
            for (x in fp.left..fp.right) for (y in fp.top..fp.bottom) bodies += key(x, y, level(part))
        }
        design.traces.values.forEach { trace ->
            val wire = design.session.wires.firstOrNull { it.id == trace.wireId } ?: return@forEach
            val path = trace.path3.ifEmpty { trace.path.map { GridPoint3(it.x, it.y, 0) } }
            val len = length(path)
            length += len
            critical += len * EdaOptimizer.weight(design.session, wire)
            if (trace.conflicted) collisions++
            val net = nets.find(wire.from.key)
            val cs = cells(path)
            cs.forEachIndexed { i, c ->
                val k = key(c.x, c.y, c.z)
                owner.getOrPut(k) { HashSet() } += net
                if (i != 0 && i != cs.size - 1 && k in bodies) collisions++
            }
        }
        collisions += owner.values.count { it.size > 1 }
        val parts = design.session.placed.map { it to intArrayOf(it.hole.column, it.hole.row, it.z) }
        return EdaMetrics(length.toInt(), collisions, thermal(parts, tierCount(design)), critical.toInt())
    }

    /**
     * 3D intelligent redesign: simulated annealing over every part's (x, y, tier, orientation),
     * then a full 3D reroute.
     *
     * The cost weighs, for every connection, its straight-line 3D distance by how fast its signal is
     * ([EdaOptimizer.weight]) -- so a processor and its cache end up stacked, one via apart -- plus
     * heat: pairwise coupling in 3D and each part's distance below the heat sink on the top tier, so
     * hot parts rise to the sink and spread out instead of stacking on each other. Footprints may
     * overlap only on different tiers; that overlap is the folding that shortens the design.
     */
    fun redesign(design: EdaDesign, seed: Long = 42L): Pair<EdaDesign, RedesignReport> {
        val start = routeAll(design.with3d(true))
        val before = metrics(start)
        val parts = start.session.placed
        if (parts.isEmpty()) return start to RedesignReport(before, before, 0)
        val tiers = tierCount(start)
        val random = java.util.Random(seed)
        val pose = parts.associate { it.id to intArrayOf(it.hole.column, it.hole.row, it.z.coerceIn(0, tiers - 1), it.orientation) }.toMutableMap()
        val wires = start.session.wires.map { it to EdaOptimizer.weight(start.session, it) }

        fun pad(node: CircuitNode, at: Map<String, IntArray>): IntArray? = when (node) {
            is CircuitNode.Pin -> {
                val part = start.session.placedById(node.componentId) ?: return null
                val p = at.getValue(part.id)
                EdaFootprints.at(part, p[0], p[1], p[3]).pads[node.pinId]?.let { intArrayOf(it.x, it.y, p[2] * LEVELS_PER_TIER) }
            }
            else -> EdaFootprints.point(start, node)?.let { intArrayOf(it.x, it.y, 0) }
        }

        fun cost(at: Map<String, IntArray>): Double {
            var c = 0.0
            wires.forEach { (w, wt) ->
                val a = pad(w.from, at) ?: return@forEach
                val b = pad(w.to, at) ?: return@forEach
                val dx = (a[0] - b[0]).toDouble(); val dy = (a[1] - b[1]).toDouble(); val dz = (a[2] - b[2]).toDouble()
                c += wt * sqrt(dx * dx + dy * dy + dz * dz)
            }
            c += 30.0 * thermal(parts.map { it to at.getValue(it.id) }, tiers)
            val fps = parts.map { p -> val q = at.getValue(p.id); Triple(EdaFootprints.at(p, q[0], q[1], q[3]), q[2], p.id) }
            for (i in fps.indices) for (j in i + 1 until fps.size) {
                val (a, za, _) = fps[i]; val (b, zb, _) = fps[j]
                if (za != zb) continue
                val ox = min(a.right + 2, b.right + 2) - max(a.left - 1, b.left - 1)
                val oy = min(a.bottom + 2, b.bottom + 2) - max(a.top - 1, b.top - 1)
                if (ox > 0 && oy > 0) c += 400.0 + 40.0 * ox * oy
            }
            return c
        }

        var current = cost(pose)
        var bestCost = current
        var best = pose.mapValues { it.value.copyOf() }
        val steps = 3_000 + 300 * parts.size
        var temperature = max(1.0, current * 0.04)
        val cooling = Math.pow(0.002 / temperature.coerceAtLeast(0.01), 1.0 / steps).coerceIn(0.9, 0.9999)
        repeat(steps) {
            val trial = pose.mapValues { it.value.copyOf() }.toMutableMap()
            val id = parts[random.nextInt(parts.size)].id
            val p = trial.getValue(id)
            when (random.nextInt(10)) {
                0, 1 -> if (parts.size > 1) {
                    val other = trial.getValue(parts[random.nextInt(parts.size)].id)
                    for (k in 0..2) { val t = p[k]; p[k] = other[k]; other[k] = t }
                }
                2, 3 -> if (tiers > 1) p[2] = (p[2] + if (random.nextBoolean()) 1 else -1).coerceIn(0, tiers - 1)
                4 -> p[3] = random.nextInt(8)
                else -> {
                    val reach = max(1, min(4, (3.0 * temperature / max(1.0, current * 0.04)).toInt() + 1))
                    p[0] += random.nextInt(2 * reach + 1) - reach
                    p[1] += random.nextInt(2 * reach + 1) - reach
                }
            }
            val next = cost(trial)
            val delta = next - current
            if (delta < 0 || random.nextDouble() < exp(-delta / temperature)) {
                pose.clear(); pose.putAll(trial); current = next
                if (current < bestCost) { bestCost = current; best = pose.mapValues { it.value.copyOf() } }
            }
            temperature *= cooling
        }

        var session = start.session
        var layersOf = start.partLayers
        var moved = 0
        parts.forEach { part ->
            val p = best.getValue(part.id)
            if (p[0] != part.hole.column || p[1] != part.hole.row || p[2] != part.z || p[3] != part.orientation) moved++
            session = session.withPose(part.id, BoardHole(p[0], p[1]), p[2], p[3])
            layersOf = layersOf + (part.id to (start.layers.getOrNull(p[2])?.id ?: start.layers.first().id))
        }
        val routed = routeAll(start.copy(session = session, partLayers = layersOf))
        val after = metrics(routed)
        val better = after.collisions < before.collisions ||
            (after.collisions == before.collisions && after.criticalLength + after.thermal * 30 <= before.criticalLength + before.thermal * 30)
        return if (better) routed to RedesignReport(before, after, moved) else start to RedesignReport(before, before, 0)
    }
}

// ── The scene both platforms draw ───────────────────────────────────────────────────────────

/** A part as a block in space: x/y in board cells, z in routing levels. */
data class Box3(
    val partId: String,
    val x0: Float, val y0: Float, val z0: Float,
    val x1: Float, val y1: Float, val z1: Float,
    val color: Int,
    val label: String,
    /** Glow colour when the part is visibly on (a lit LED, a running display), else null. */
    val glow: Int? = null,
)

data class Wire3(val wireId: String, val points: List<FloatArray>, val kind: TraceKind, val color: Int)

data class Tier3(val z: Float, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val color: Int, val name: String)

data class Scene3(val tiers: List<Tier3>, val boxes: List<Box3>, val wires: List<Wire3>, val centre: FloatArray, val radius: Float)

object Eda3DScene {

    /**
     * Which way particles travel a trace: +1 from → to, -1 the other way, 0 still. Electrons follow
     * the simulator's electron flow; photons leave the optical output that drives the fiber.
     */
    fun flowDirection(design: EdaDesign, wire: CircuitWire, kind: TraceKind, sim: CircuitSimulation): Int {
        if (kind != TraceKind.FIBER) return sim.directionFor(wire)
        fun emits(node: CircuitNode): Boolean {
            if (node !is CircuitNode.Pin) return false
            val part = design.session.placedById(node.componentId) ?: return false
            val role = CircuitPins.pinsFor(part.component).firstOrNull { it.id == node.pinId }?.role
            return role == PinRole.OUTPUT && (sim.power.isPowered(part.id) || sim.logic.outputs[part.id] == true)
        }
        return when {
            emits(wire.from) -> 1
            emits(wire.to) -> -1
            else -> sim.directionFor(wire)
        }
    }

    fun build(design: EdaDesign, sim: CircuitSimulation?): Scene3 {
        val l = Eda3D.LEVELS_PER_TIER.toFloat()
        val boxes = design.session.placed.map { part ->
            val fp = EdaFootprints.of(part)
            val z = part.z * l
            val c = part.component
            val color = when {
                c.logic != null && c.category == CircuitCategory.PHOTONIC -> 0xFF8A6B1E.toInt()
                c.logic != null -> 0xFF3B4C86.toInt()
                c.category == CircuitCategory.PHOTONIC -> 0xFF6E5A22.toInt()
                c.archetype == ComponentArchetype.POWER_SOURCE -> 0xFF7A3434.toInt()
                c.archetype == ComponentArchetype.DISPLAY -> 0xFF15181E.toInt()
                c.programmable -> 0xFF2C3446.toInt()
                else -> 0xFF3A4458.toInt()
            }
            val out = sim?.outputFor(part.id)
            Box3(
                part.id, fp.left - 0.4f, fp.top - 0.4f, z, fp.right + 0.4f, fp.bottom + 0.4f, z + 0.9f,
                color, part.id, if (out?.active == true && out.kind != CircuitOutputKind.SUPPLY) out.color else null,
            )
        }
        val wires = design.traces.values.mapNotNull { trace ->
            val pts = if (trace.path3.isNotEmpty()) trace.path3.map { floatArrayOf(it.x.toFloat(), it.y.toFloat(), it.z + 0.45f) }
            else {
                // A 2D-routed trace, shown on its layer's tier.
                val tier = design.layers.indexOfFirst { it.id == trace.layerId }.coerceAtLeast(0)
                trace.path.map { floatArrayOf(it.x.toFloat(), it.y.toFloat(), tier * l + 0.45f) }
            }
            if (pts.size < 2) return@mapNotNull null
            val color = if (trace.kind == TraceKind.FIBER) 0xFFFFC233.toInt() else design.layers.firstOrNull { it.id == trace.layerId }?.color ?: 0xFFD4A537.toInt()
            Wire3(trace.wireId, pts, trace.kind, color)
        }
        val xs = boxes.flatMap { listOf(it.x0, it.x1) } + wires.flatMap { w -> w.points.map { it[0] } }
        val ys = boxes.flatMap { listOf(it.y0, it.y1) } + wires.flatMap { w -> w.points.map { it[1] } }
        val minX = (xs.minOrNull() ?: -5f) - 3f; val maxX = (xs.maxOrNull() ?: 5f) + 3f
        val minY = (ys.minOrNull() ?: -5f) - 3f; val maxY = (ys.maxOrNull() ?: 5f) + 3f
        val tiers = design.layers.mapIndexed { i, layer -> Tier3(i * l, minX, minY, maxX, maxY, layer.color, layer.name) }
        val top = (design.layers.size - 1) * l + 1f
        val centre = floatArrayOf((minX + maxX) / 2f, (minY + maxY) / 2f, top / 2f)
        val radius = sqrt(((maxX - minX) * (maxX - minX) + (maxY - minY) * (maxY - minY) + top * top).toDouble()).toFloat() / 2f
        return Scene3(tiers, boxes, wires, centre, radius)
    }
}

/** A point projected to the screen, with its distance from the camera (for depth sorting). */
data class Projected(val x: Float, val y: Float, val depth: Float)

/**
 * An orbit camera around a scene: [yaw] about the vertical axis, [pitch] from side-on (0) to
 * top-down (π/2), [zoom] multiplies the fitted scale. Perspective, with the board's z pointing up.
 */
class Orbit3D(var yaw: Float = 0.6f, var pitch: Float = 0.75f, var zoom: Float = 1f) {
    fun project(scene: Scene3, x: Float, y: Float, z: Float, width: Float, height: Float): Projected? {
        val px0 = x - scene.centre[0]; val py0 = y - scene.centre[1]; val pz = (z - scene.centre[2]) * 1.6f
        val cy = cos(yaw); val sy = sin(yaw)
        val px = px0 * cy - py0 * sy
        val py = px0 * sy + py0 * cy
        val cp = cos(pitch); val sp = sin(pitch)
        val v = py * sp - pz * cp
        val w = pz * sp + py * cp
        val distance = scene.radius * 3.2f
        val depth = distance - w
        if (depth <= 0.1f) return null
        val focal = min(width, height) * 1.25f * zoom
        val f = focal * (scene.radius * 3.2f) / (scene.radius * 2.2f + 1f) / depth
        return Projected(width / 2f + px * f, height / 2f + v * f, depth)
    }
}
