package com.prism.launcher.circuits

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Electronic design automation on the same circuit model the breadboard uses.
 *
 * An [EdaDesign] wraps a [CircuitSession]: parts are the same placed components and every trace is
 * also a session wire, so the live simulation, the multimeter, the component popup and the agent
 * tools all work unchanged. What EDA adds is geometry -- footprints with pads, layers, and routed
 * trace paths -- plus the two automation passes: maze routing and intelligent redesign.
 */
enum class EdaSubstrate(val label: String) { PCB("Printed circuit board"), IC("Integrated circuit") }

enum class TraceKind(val label: String) { ELECTRICAL("Electronic traces"), FIBER("Fiber optic traces") }

data class EdaLayer(val id: String, val name: String, val color: Int)

data class GridPoint(val x: Int, val y: Int)

/** A point on the 3D routing grid: x/y in board cells, z in routing levels ([Eda3D.LEVELS_PER_TIER] per tier). */
data class GridPoint3(val x: Int, val y: Int, val z: Int)

data class EdaTrace(
    val wireId: String,
    val layerId: String,
    val kind: TraceKind,
    val path: List<GridPoint>,
    /** True when the router could not find a clean path and fell back to a direct one. */
    val conflicted: Boolean = false,
    /** The 3D route (corners only) when the design was routed in 3D; [path] is then its top view. */
    val path3: List<GridPoint3> = emptyList(),
)

data class EdaMetrics(
    val traceLength: Int,
    val collisions: Int,
    /** Sum of heat_i * heat_j / distance² over part pairs: lower is cooler. */
    val thermal: Double,
    /** Weighted length of high-speed nets (buses between processors, memories, displays, optics). */
    val criticalLength: Int,
)

data class RedesignReport(val before: EdaMetrics, val after: EdaMetrics, val moved: Int)

data class EdaDesign(
    val session: CircuitSession = CircuitSession(),
    val substrate: EdaSubstrate = EdaSubstrate.PCB,
    val layers: List<EdaLayer> = EdaLayers.defaults(substrate),
    val activeLayerId: String = layers.first().id,
    /** Placed id -> layer id. */
    val partLayers: Map<String, String> = emptyMap(),
    /** Wire id -> routed geometry. */
    val traces: Map<String, EdaTrace> = emptyMap(),
    /** True while the design is viewed, routed and redesigned in 3D (layers become stacked tiers). */
    val mode3d: Boolean = false,
) {
    val activeLayer: EdaLayer get() = layers.firstOrNull { it.id == activeLayerId } ?: layers.first()

    fun layerOf(partId: String): String = partLayers[partId] ?: layers.first().id

    fun withSubstrate(next: EdaSubstrate): EdaDesign {
        if (next == substrate) return this
        // Default layer names follow the substrate (copper for a PCB, metal for a die); layers the
        // user added keep their own names.
        val renamed = layers.mapIndexed { i, layer ->
            val default = EdaLayers.defaults(substrate).getOrNull(i)
            if (default != null && default.name == layer.name) layer.copy(name = EdaLayers.defaults(next)[i].name) else layer
        }
        return copy(substrate = next, layers = renamed)
    }

    fun withLayerAdded(): EdaDesign {
        val number = layers.size + 1
        val id = "L$number-" + System.nanoTime().toString().takeLast(5)
        val name = when (substrate) {
            EdaSubstrate.PCB -> "Inner ${number - 2}".let { if (number <= 2) "Layer $number" else it }
            EdaSubstrate.IC -> "Metal $number"
        }
        val layer = EdaLayer(id, name, EdaLayers.colorFor(layers.size))
        return copy(layers = layers + layer, activeLayerId = layer.id)
    }

    fun withActiveLayer(id: String): EdaDesign = if (layers.any { it.id == id }) copy(activeLayerId = id) else this

    fun withSession(next: CircuitSession): EdaDesign = copy(session = next)

    fun withPart(component: CircuitComponent, hole: BoardHole): EdaDesign {
        val placed = session.withPlaced(component, hole)
        val added = placed.placed.last()
        // A part sits on the tier of the layer it was added to.
        val tier = layers.indexOfFirst { it.id == activeLayerId }.coerceAtLeast(0)
        return copy(session = placed.withPose(added.id, hole, tier, 0), partLayers = partLayers + (added.id to activeLayerId))
    }

    fun withPart(id: String, component: CircuitComponent, hole: BoardHole, layerId: String = activeLayerId): EdaDesign {
        val tier = layers.indexOfFirst { it.id == layerId }.coerceAtLeast(0)
        val placed = session.place(id, component, hole)
        val z = placed.placedById(id)?.z ?: 0
        return copy(
            session = if (z == tier) placed else placed.withPose(id, hole, tier, placed.placedById(id)?.orientation ?: 0),
            partLayers = partLayers + (id to layerId),
        )
    }

    fun with3d(on: Boolean): EdaDesign = copy(mode3d = on)

    fun withoutPart(id: String): EdaDesign {
        val gone = session.wires.filter { it.touchesComponent(id) }.map { it.id }.toSet()
        return copy(session = session.remove(id), partLayers = partLayers - id, traces = traces - gone)
    }

    fun withoutTrace(wireId: String): EdaDesign = copy(session = session.withoutWire(wireId), traces = traces - wireId)

    /** A trace between two nodes on the active layer, routed immediately. */
    fun withTrace(from: CircuitNode, to: CircuitNode, kind: TraceKind, layerId: String = activeLayerId): EdaDesign {
        val updated = session.withWire(from, to, if (kind == TraceKind.FIBER) 0xFFFFC233.toInt() else null)
        if (updated.wires.size == session.wires.size) return this
        val wire = updated.wires.last()
        val draft = copy(session = updated)
        val route = EdaRouter.route(draft, wire, layerId)
        return draft.copy(traces = traces + (wire.id to EdaTrace(wire.id, layerId, kind, route.first, route.second)))
    }

    /** Reroutes every trace, highest-priority nets first. */
    fun rerouted(): EdaDesign = EdaRouter.routeAll(this)

    fun metrics(): EdaMetrics = EdaOptimizer.metrics(this)
}

object EdaLayers {
    private val palette = intArrayOf(
        0xFFE5533C.toInt(), 0xFF3C7DE5.toInt(), 0xFF3CC48A.toInt(), 0xFFE5B43C.toInt(),
        0xFFB45CE5.toInt(), 0xFF3CD5E5.toInt(), 0xFFE53C9A.toInt(), 0xFF9AE53C.toInt(),
    )

    fun colorFor(index: Int): Int = palette[Math.floorMod(index, palette.size)]

    fun defaults(substrate: EdaSubstrate): List<EdaLayer> = when (substrate) {
        EdaSubstrate.PCB -> listOf(EdaLayer("L1", "Top copper", colorFor(0)), EdaLayer("L2", "Bottom copper", colorFor(1)))
        EdaSubstrate.IC -> listOf(EdaLayer("L1", "Metal 1", colorFor(5)), EdaLayer("L2", "Metal 2", colorFor(4)))
    }
}

// ── Footprints ──────────────────────────────────────────────────────────────────────────────

/** A part's body cells and one distinct pad per pin, on the hole grid. */
data class EdaFootprint(
    val partId: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val pads: Map<String, GridPoint>,
) {
    fun contains(x: Int, y: Int): Boolean = x in left..right && y in top..bottom
}

object EdaFootprints {

    fun of(part: PlacedCircuitComponent): EdaFootprint = at(part, part.hole.column, part.hole.row)

    /** The footprint [part] would have centred on (cx, cy) with [orientation] (see [PlacedCircuitComponent.orientation]). */
    fun at(part: PlacedCircuitComponent, cx: Int, cy: Int, orientation: Int = part.orientation): EdaFootprint {
        val base = upright(part, 0, 0)
        if (orientation and 7 == 0) return base.shifted(cx, cy)
        val turns = orientation and 3
        val flip = orientation and 4 != 0
        fun turn(x: Int, y: Int): GridPoint {
            var px = if (flip) -x else x
            var py = y
            repeat(turns) { val t = px; px = -py; py = t }
            return GridPoint(px, py)
        }
        val hw = if (turns % 2 == 1) base.bottom else base.right
        val hh = if (turns % 2 == 1) base.right else base.bottom
        return EdaFootprint(
            part.id, cx - hw, cy - hh, cx + hw, cy + hh,
            base.pads.mapValues { (_, p) -> turn(p.x, p.y).let { GridPoint(it.x + cx, it.y + cy) } },
        )
    }

    private fun EdaFootprint.shifted(dx: Int, dy: Int) = EdaFootprint(
        partId, left + dx, top + dy, right + dx, bottom + dy, pads.mapValues { GridPoint(it.value.x + dx, it.value.y + dy) },
    )

    private fun upright(part: PlacedCircuitComponent, cx: Int, cy: Int): EdaFootprint {
        val look = CircuitVisuals.appearance(part.component)
        val pins = CircuitPins.pinsFor(part.component)
        val horizontal = max(pins.count { it.side == PinSide.TOP }, pins.count { it.side == PinSide.BOTTOM })
        val vertical = max(pins.count { it.side == PinSide.LEFT }, pins.count { it.side == PinSide.RIGHT })
        // Wide enough that every pin on an edge gets its own grid cell.
        val hw = max(max(1, (look.widthHoles * 0.8f).roundToInt()), (horizontal + 1) / 2)
        val hh = max(max(1, (look.heightHoles * 0.8f).roundToInt()), (vertical + 1) / 2)
        val pads = HashMap<String, GridPoint>()
        PinSide.entries.forEach { side ->
            val onSide = pins.filter { it.side == side }.sortedBy { it.offset }
            onSide.forEachIndexed { i, pin ->
                val span = if (side == PinSide.TOP || side == PinSide.BOTTOM) hw else hh
                val along = if (onSide.size == 1) (pin.offset * 2 * span).roundToInt().coerceIn(-span, span)
                // Floor, not truncation: truncating toward zero put two pins on cell 0.
                else kotlin.math.floor(-span + (i + 0.5f) * (2 * span + 1) / onSide.size).toInt().coerceIn(-span, span)
                pads[pin.id] = when (side) {
                    PinSide.LEFT -> GridPoint(cx - hw - 1, cy + along)
                    PinSide.RIGHT -> GridPoint(cx + hw + 1, cy + along)
                    PinSide.TOP -> GridPoint(cx + along, cy - hh - 1)
                    PinSide.BOTTOM -> GridPoint(cx + along, cy + hh + 1)
                }
            }
        }
        return EdaFootprint(part.id, cx - hw, cy - hh, cx + hw, cy + hh, pads)
    }

    /** Where a node sits on the grid: a pad, a hole, or (for rails) their nominal column. */
    fun point(design: EdaDesign, node: CircuitNode): GridPoint? = when (node) {
        is CircuitNode.Pin -> design.session.placedById(node.componentId)?.let { of(it).pads[node.pinId] }
        is CircuitNode.Hole -> GridPoint(node.hole.column, node.hole.row)
        is CircuitNode.Rail -> GridPoint(node.column ?: CircuitRails.defaultColumn(node.rail), node.row)
    }
}

// ── Pin choice for tap-to-trace ─────────────────────────────────────────────────────────────

object EdaPins {

    /**
     * The pins a trace between two tapped components should join. Supply to supply first (a
     * source's + to the other part's power pin, − to its ground), then an output to an input,
     * then the closest unconnected pair -- what a designer would draw first between those parts.
     */
    fun choose(design: EdaDesign, a: PlacedCircuitComponent, b: PlacedCircuitComponent): Pair<CircuitNode.Pin, CircuitNode.Pin>? {
        val session = design.session
        fun free(part: PlacedCircuitComponent) = CircuitPins.pinsFor(part.component)
            .filter { pin -> session.wires.none { it.touches(CircuitNode.Pin(part.id, pin.id)) } }
        val fa = free(a)
        val fb = free(b)
        if (fa.isEmpty() || fb.isEmpty()) return null
        fun node(part: PlacedCircuitComponent, pin: ComponentPin) = CircuitNode.Pin(part.id, pin.id)
        fun sourceSide(src: PlacedCircuitComponent, srcFree: List<ComponentPin>, load: PlacedCircuitComponent, loadFree: List<ComponentPin>): Pair<CircuitNode.Pin, CircuitNode.Pin>? {
            if (src.component.archetype != ComponentArchetype.POWER_SOURCE) return null
            val plus = CircuitPins.pinsFor(src.component).firstOrNull { it.role == PinRole.POWER } ?: return null
            val minus = CircuitPins.pinsFor(src.component).firstOrNull { it.role == PinRole.GROUND } ?: return null
            loadFree.firstOrNull { it.role == PinRole.POWER }?.let { return node(src, plus) to node(load, it) }
            loadFree.firstOrNull { it.role == PinRole.GROUND }?.let { return node(src, minus) to node(load, it) }
            return srcFree.firstOrNull()?.let { s -> loadFree.firstOrNull()?.let { node(src, s) to node(load, it) } }
        }
        sourceSide(a, fa, b, fb)?.let { return it }
        sourceSide(b, fb, a, fa)?.let { return it.second to it.first }

        val outA = fa.filter { it.role == PinRole.OUTPUT }
        val inB = fb.filter { it.role == PinRole.SIGNAL }
        if (outA.isNotEmpty() && inB.isNotEmpty()) return closest(design, a, outA, b, inB)
        val outB = fb.filter { it.role == PinRole.OUTPUT }
        val inA = fa.filter { it.role == PinRole.SIGNAL }
        if (outB.isNotEmpty() && inA.isNotEmpty()) return closest(design, a, inA, b, outB)
        val sa = fa.filter { it.role == PinRole.SIGNAL || it.role == PinRole.OUTPUT }.ifEmpty { fa }
        val sb = fb.filter { it.role == PinRole.SIGNAL || it.role == PinRole.OUTPUT }.ifEmpty { fb }
        return closest(design, a, sa, b, sb)
    }

    private fun closest(
        design: EdaDesign,
        a: PlacedCircuitComponent, pa: List<ComponentPin>,
        b: PlacedCircuitComponent, pb: List<ComponentPin>,
    ): Pair<CircuitNode.Pin, CircuitNode.Pin> {
        val fa = EdaFootprints.of(a)
        val fb = EdaFootprints.of(b)
        var best = pa.first() to pb.first()
        var bestD = Int.MAX_VALUE
        pa.forEach { x -> pb.forEach { y ->
            val p = fa.pads[x.id] ?: return@forEach
            val q = fb.pads[y.id] ?: return@forEach
            val d = abs(p.x - q.x) + abs(p.y - q.y)
            if (d < bestD) { bestD = d; best = x to y }
        } }
        return CircuitNode.Pin(a.id, best.first.id) to CircuitNode.Pin(b.id, best.second.id)
    }
}

// ── Routing ─────────────────────────────────────────────────────────────────────────────────

object EdaRouter {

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

    private val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))

    /**
     * A* maze route for [wire] on [layerId]: 4-connected grid, part bodies and foreign pads are
     * walls, other nets' traces on the same layer are walls, and cells beside them cost extra
     * (clearance) as do bends. Returns the path and whether it had to fall back to a direct line.
     */
    fun route(design: EdaDesign, wire: CircuitWire, layerId: String): Pair<List<GridPoint>, Boolean> {
        val start = EdaFootprints.point(design, wire.from) ?: return emptyList<GridPoint>() to true
        val goal = EdaFootprints.point(design, wire.to) ?: return emptyList<GridPoint>() to true
        if (start == goal) return listOf(start) to false
        val nets = Nets(design.session.wires)
        val net = nets.find(wire.from.key)

        val blocked = HashSet<Long>()
        val near = HashSet<Long>()
        val footprints = design.session.placed.map(EdaFootprints::of)
        var minX = min(start.x, goal.x); var maxX = max(start.x, goal.x)
        var minY = min(start.y, goal.y); var maxY = max(start.y, goal.y)
        footprints.forEach { fp ->
            minX = min(minX, fp.left - 1); maxX = max(maxX, fp.right + 1)
            minY = min(minY, fp.top - 1); maxY = max(maxY, fp.bottom + 1)
            for (x in fp.left..fp.right) for (y in fp.top..fp.bottom) blocked += key(x, y)
            fp.pads.forEach { (pinId, p) ->
                if (nets.find(CircuitNode.Pin(fp.partId, pinId).key) != net) blocked += key(p.x, p.y)
            }
        }
        design.traces.values.forEach { trace ->
            if (trace.wireId == wire.id || trace.layerId != layerId) return@forEach
            val other = design.session.wires.firstOrNull { it.id == trace.wireId } ?: return@forEach
            if (nets.find(other.from.key) == net) return@forEach
            trace.path.forEach { p ->
                blocked += key(p.x, p.y)
                dirs.forEach { d -> near += key(p.x + d[0], p.y + d[1]) }
            }
        }
        blocked -= key(start.x, start.y)
        blocked -= key(goal.x, goal.y)
        minX -= 8; maxX += 8; minY -= 8; maxY += 8

        data class Node(val x: Int, val y: Int, val dir: Int, val g: Double, val f: Double)
        val best = HashMap<Long, Double>()
        val came = HashMap<Long, Long>()
        val open = PriorityQueue<Node>(compareBy { it.f })
        fun state(x: Int, y: Int, dir: Int): Long = key(x, y) * 5 + dir
        fun h(x: Int, y: Int) = (abs(x - goal.x) + abs(y - goal.y)).toDouble()
        open += Node(start.x, start.y, 4, 0.0, h(start.x, start.y))
        best[state(start.x, start.y, 4)] = 0.0
        var expansions = 0
        var end: Node? = null
        while (open.isNotEmpty() && expansions < 80_000) {
            val cur = open.poll()
            val cs = state(cur.x, cur.y, cur.dir)
            if (cur.g > (best[cs] ?: Double.MAX_VALUE)) continue
            if (cur.x == goal.x && cur.y == goal.y) { end = cur; break }
            expansions++
            for (d in 0 until 4) {
                val nx = cur.x + dirs[d][0]
                val ny = cur.y + dirs[d][1]
                if (nx < minX || nx > maxX || ny < minY || ny > maxY) continue
                val k = key(nx, ny)
                if (k in blocked) continue
                var g = cur.g + 1.0
                if (cur.dir != 4 && cur.dir != d) g += 0.9
                if (k in near) g += 0.35
                val ns = state(nx, ny, d)
                if (g < (best[ns] ?: Double.MAX_VALUE)) {
                    best[ns] = g
                    came[ns] = cs
                    open += Node(nx, ny, d, g, g + h(nx, ny))
                }
            }
        }
        if (end == null) return manhattan(start, goal) to true
        val path = ArrayList<GridPoint>()
        var s: Long? = state(end.x, end.y, end.dir)
        while (s != null) {
            val cell = s / 5
            path += GridPoint(unkeyX(cell), unkeyY(cell))
            s = came[s]
        }
        path.reverse()
        return simplify(path) to false
    }

    /** Reroutes every trace: critical nets first, then shortest first; a failed trace tries the other layers. */
    fun routeAll(design: EdaDesign): EdaDesign {
        val wires = design.session.wires
        val order = wires.sortedWith(
            compareByDescending<CircuitWire> { EdaOptimizer.weight(design.session, it) }
                .thenBy { w ->
                    val a = EdaFootprints.point(design, w.from)
                    val b = EdaFootprints.point(design, w.to)
                    if (a == null || b == null) 0 else abs(a.x - b.x) + abs(a.y - b.y)
                },
        )
        var current = design.copy(traces = emptyMap())
        order.forEach { wire ->
            val previous = design.traces[wire.id]
            val kind = previous?.kind ?: TraceKind.ELECTRICAL
            val preferred = previous?.layerId ?: design.activeLayerId
            val layers = listOf(preferred) + design.layers.map { it.id }.filter { it != preferred }
            var chosen: EdaTrace? = null
            for (layer in layers) {
                val (path, conflicted) = route(current, wire, layer)
                val trace = EdaTrace(wire.id, layer, kind, path, conflicted)
                if (!conflicted) { chosen = trace; break }
                if (chosen == null) chosen = trace
            }
            current = current.copy(traces = current.traces + (wire.id to chosen!!))
        }
        return current
    }

    private fun manhattan(a: GridPoint, b: GridPoint): List<GridPoint> =
        if (a.x == b.x || a.y == b.y) listOf(a, b) else listOf(a, GridPoint(b.x, a.y), b)

    /** Keeps only the corners of a grid path. */
    private fun simplify(path: List<GridPoint>): List<GridPoint> {
        if (path.size <= 2) return path
        val out = mutableListOf(path.first())
        for (i in 1 until path.size - 1) {
            val a = path[i - 1]; val b = path[i]; val c = path[i + 1]
            if ((b.x - a.x) != (c.x - b.x) || (b.y - a.y) != (c.y - b.y)) out += b
        }
        out += path.last()
        return out
    }

    /** Every grid cell a corner-only path passes through. */
    fun cells(path: List<GridPoint>): List<GridPoint> {
        if (path.size < 2) return path
        val out = mutableListOf(path.first())
        for (i in 1 until path.size) {
            val a = path[i - 1]; val b = path[i]
            val dx = Integer.signum(b.x - a.x); val dy = Integer.signum(b.y - a.y)
            var x = a.x; var y = a.y
            while (x != b.x || y != b.y) { x += dx; y += dy; out += GridPoint(x, y) }
        }
        return out
    }

    private const val OFF = 1_000_000L
    private fun key(x: Int, y: Int): Long = (x + OFF) * 2_000_003L + (y + OFF)
    private fun unkeyX(k: Long): Int = (k / 2_000_003L - OFF).toInt()
    private fun unkeyY(k: Long): Int = (k % 2_000_003L - OFF).toInt()
}

// ── Intelligent redesign ────────────────────────────────────────────────────────────────────

object EdaOptimizer {

    /** Relative heat a part dissipates in normal use. */
    fun heat(component: CircuitComponent): Double {
        val type = component.typeName.lowercase()
        return when {
            component.archetype == ComponentArchetype.POWER_SOURCE -> 0.6
            "soc" in type || "system-on-a-chip" in type || "fpga" in type || "signal processor" in type -> 1.6
            "mosfet" in type || "igbt" in type || "gan" in type || "sic" in type || "power" in type -> 1.3
            component.category == CircuitCategory.POWER -> 1.1
            "laser" in type || component.archetype == ComponentArchetype.SPASER || "soa" in type -> 0.9
            component.programmable -> 0.7
            component.archetype == ComponentArchetype.DISPLAY -> 0.5
            component.archetype == ComponentArchetype.LOGIC_GATE -> 0.2
            component.category == CircuitCategory.PASSIVE -> 0.05
            else -> 0.25
        }
    }

    /**
     * How much a short connection matters. Buses between processors, memories, displays and optics
     * carry the fastest signals and are weighted most; supply connections least (they are wide,
     * slow nets that can take the long way round).
     */
    fun weight(session: CircuitSession, wire: CircuitWire): Double {
        fun info(node: CircuitNode): Pair<CircuitComponent?, PinRole?> = when (node) {
            is CircuitNode.Pin -> session.placedById(node.componentId)?.let { part ->
                part.component to CircuitPins.pinsFor(part.component).firstOrNull { it.id == node.pinId }?.role
            } ?: (null to null)
            else -> null to null
        }
        val (ca, ra) = info(wire.from)
        val (cb, rb) = info(wire.to)
        if (ra == PinRole.POWER || ra == PinRole.GROUND || rb == PinRole.POWER || rb == PinRole.GROUND) return 0.5
        fun fast(c: CircuitComponent?) = c != null && (c.programmable || c.archetype == ComponentArchetype.DISPLAY ||
            c.category == CircuitCategory.PHOTONIC || c.archetype == ComponentArchetype.LOGIC_GATE)
        return when {
            fast(ca) && fast(cb) -> 3.0
            fast(ca) || fast(cb) -> 2.0
            else -> 1.0
        }
    }

    fun metrics(design: EdaDesign): EdaMetrics {
        var length = 0
        var critical = 0
        val owner = HashMap<String, MutableSet<String>>()
        val bodies = design.session.placed.map(EdaFootprints::of)
        var collisions = 0
        val nets = HashMap<String, String>()
        run {
            val parent = HashMap<String, String>()
            fun find(v: String): String { val p = parent[v] ?: v.also { parent[v] = it }; return if (p == v) v else find(p).also { parent[v] = it } }
            design.session.wires.forEach { val a = find(it.from.key); val b = find(it.to.key); if (a != b) parent[b] = a }
            design.session.wires.forEach { nets[it.id] = find(it.from.key) }
        }
        design.traces.values.forEach { trace ->
            val wire = design.session.wires.firstOrNull { it.id == trace.wireId } ?: return@forEach
            val cells = EdaRouter.cells(trace.path)
            val len = (cells.size - 1).coerceAtLeast(0)
            length += len
            critical += (len * weight(design.session, wire)).roundToInt()
            if (trace.conflicted) collisions++
            cells.forEach { c ->
                val k = "${trace.layerId}:${c.x}:${c.y}"
                val set = owner.getOrPut(k) { HashSet() }
                set += nets[wire.id] ?: wire.id
                if (bodies.any { it.contains(c.x, c.y) }) collisions++
            }
        }
        collisions += owner.values.count { it.size > 1 }
        return EdaMetrics(length, collisions, thermal(design.session.placed.map { it to (it.hole.column to it.hole.row) }), critical)
    }

    private fun thermal(parts: List<Pair<PlacedCircuitComponent, Pair<Int, Int>>>): Double {
        var total = 0.0
        for (i in parts.indices) for (j in i + 1 until parts.size) {
            val (a, pa) = parts[i]
            val (b, pb) = parts[j]
            val dx = (pa.first - pb.first).toDouble()
            val dy = (pa.second - pb.second).toDouble()
            total += heat(a.component) * heat(b.component) / (1.0 + dx * dx + dy * dy)
        }
        return total
    }

    /**
     * Places every part again and reroutes every trace.
     *
     * Simulated annealing over grid positions. The cost is the sum of
     *  - connection length, each weighted by [weight] (fast buses pull their parts together),
     *  - heat: heat_i·heat_j / (1 + distance²) for every pair (hot parts spread apart, so the
     *    regulator, the power FETs and the SoC do not share one hot spot),
     *  - a large penalty for footprints closer than one cell (no overlaps, room for traces).
     * Moves shift one part a few cells or swap two; worse moves are accepted with probability
     * e^(-Δ/T) while T cools geometrically -- the standard placement algorithm of VLSI CAD.
     */
    fun redesign(design: EdaDesign, seed: Long = 42L, layerId: String? = null): Pair<EdaDesign, RedesignReport> {
        val before = metrics(design)
        val parts = design.session.placed.filter { layerId == null || design.layerOf(it.id) == layerId }
        if (parts.isEmpty()) return design to RedesignReport(before, before, 0)
        val fixed = design.session.placed.filter { it !in parts }
        val random = java.util.Random(seed)
        val pos = parts.associate { it.id to (it.hole.column to it.hole.row) }.toMutableMap()
        val wires = design.session.wires.map { it to weight(design.session, it) }

        fun pad(node: CircuitNode, at: Map<String, Pair<Int, Int>>): GridPoint? = when (node) {
            is CircuitNode.Pin -> {
                val part = design.session.placedById(node.componentId) ?: return null
                val p = at[part.id] ?: (part.hole.column to part.hole.row)
                EdaFootprints.at(part, p.first, p.second).pads[node.pinId]
            }
            else -> EdaFootprints.point(design, node)
        }

        fun cost(at: Map<String, Pair<Int, Int>>): Double {
            var c = 0.0
            wires.forEach { (w, wt) ->
                val a = pad(w.from, at) ?: return@forEach
                val b = pad(w.to, at) ?: return@forEach
                c += wt * (abs(a.x - b.x) + abs(a.y - b.y))
            }
            val all = parts.map { it to at.getValue(it.id) } + fixed.map { it to (it.hole.column to it.hole.row) }
            c += 30.0 * thermal(all)
            val fps = all.map { (p, xy) -> EdaFootprints.at(p, xy.first, xy.second) }
            for (i in fps.indices) for (j in i + 1 until fps.size) {
                val a = fps[i]; val b = fps[j]
                val ox = min(a.right + 2, b.right + 2) - max(a.left - 1, b.left - 1)
                val oy = min(a.bottom + 2, b.bottom + 2) - max(a.top - 1, b.top - 1)
                if (ox > 0 && oy > 0) c += 400.0 + 40.0 * ox * oy
            }
            return c
        }

        var current = cost(pos)
        var bestCost = current
        var best = HashMap(pos)
        val steps = 2_500 + 250 * parts.size
        var temperature = max(1.0, current * 0.04)
        val cooling = Math.pow(0.002 / temperature.coerceAtLeast(0.01), 1.0 / steps).coerceIn(0.9, 0.9999)
        repeat(steps) {
            val trial = HashMap(pos)
            if (parts.size > 1 && random.nextInt(5) == 0) {
                val a = parts[random.nextInt(parts.size)].id
                val b = parts[random.nextInt(parts.size)].id
                val pa = trial.getValue(a); trial[a] = trial.getValue(b); trial[b] = pa
            } else {
                val id = parts[random.nextInt(parts.size)].id
                val (x, y) = trial.getValue(id)
                val reach = max(1, ceil(3.0 * temperature / max(1.0, current * 0.04)).toInt().coerceAtMost(4))
                trial[id] = (x + random.nextInt(2 * reach + 1) - reach) to (y + random.nextInt(2 * reach + 1) - reach)
            }
            val next = cost(trial)
            val delta = next - current
            if (delta < 0 || random.nextDouble() < exp(-delta / temperature)) {
                pos.clear(); pos.putAll(trial); current = next
                if (current < bestCost) { bestCost = current; best = HashMap(pos) }
            }
            temperature *= cooling
        }
        var session = design.session
        var moved = 0
        parts.forEach { part ->
            val (x, y) = best.getValue(part.id)
            if (x != part.hole.column || y != part.hole.row) moved++
            session = session.move(part.id, BoardHole(x, y))
        }
        val placed = design.copy(session = session)
        val routed = EdaRouter.routeAll(placed)
        // Never hand back something worse than what came in.
        val after = metrics(routed)
        val better = after.collisions < before.collisions ||
            (after.collisions == before.collisions && after.criticalLength + after.thermal * 30 <= before.criticalLength + before.thermal * 30)
        return if (better || before.traceLength == 0) routed to RedesignReport(before, after, moved)
        else {
            val rerouted = EdaRouter.routeAll(design)
            rerouted to RedesignReport(before, metrics(rerouted), 0)
        }
    }
}
