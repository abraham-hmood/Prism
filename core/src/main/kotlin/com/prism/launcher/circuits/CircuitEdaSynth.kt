package com.prism.launcher.circuits

/**
 * Truth table -> placed, wired, routed logic on an [EdaDesign].
 *
 * 1. Each output becomes a gate network: an XOR chain when the output is a parity of its inputs
 *    (adders, comparators, parity checkers), otherwise the K-map-minimised sum of products --
 *    AND gates for the products, an OR gate for the sum, one shared inverter per complemented input.
 * 2. Gates come from the catalogue in the design's technology: 74HC-style ICs for electronic traces,
 *    SOA-MZI / microring all-optical gates for fiber traces. Anything the catalogue lacks is built
 *    from what it has: wide gates become trees of narrower ones, and if a function is missing
 *    entirely it is made from NAND gates (NOT = NAND with tied inputs, AND = NAND + NOT,
 *    OR = NAND of inverted inputs, XOR = the classic four-NAND circuit).
 * 3. Parts are placed by logic level -- inputs, inverters, then each gate level in its own column,
 *    outputs last -- to the right of anything already on the board, on the selected layer; every
 *    part gets supply traces and every trace is routed.
 */
object EdaLogicSynth {

    enum class Technology(val label: String) { ELECTRONIC("Logic ICs (74HC)"), PHOTONIC("All-optical gates") }

    data class Result(val design: EdaDesign, val summary: String, val gateCount: Int)

    private sealed class Sig {
        data class Node(val node: CircuitNode.Pin) : Sig()
        data class Const(val value: Boolean) : Sig()
    }

    private class Builder(
        var design: EdaDesign,
        val technology: Technology,
        val layerId: String,
        val originX: Int,
        val originY: Int,
    ) {
        val category = if (technology == Technology.PHOTONIC) CircuitCategory.PHOTONIC else CircuitCategory.DIGITAL
        val signalKind = if (technology == Technology.PHOTONIC) TraceKind.FIBER else TraceKind.ELECTRICAL
        var counter = 0
        val levelRows = HashMap<Int, Int>()
        val inverters = HashMap<String, Sig>()
        var gates = 0
        val notes = LinkedHashSet<String>()
        val pendingPower = mutableListOf<String>()
        val pendingSignals = mutableListOf<Pair<CircuitNode.Pin, CircuitNode.Pin>>()

        fun place(type: CircuitComponentType, index: Int, level: Int, prefix: String): PlacedCircuitComponent {
            val row = levelRows.getOrDefault(level, 0)
            val component = type.component(index)
            val look = CircuitVisuals.appearance(component)
            val step = maxOf(5, (look.heightHoles * 2.4f).toInt() + 4)
            levelRows[level] = row + step
            val id = "$prefix${++counter}"
            design = design.withPart(id, component, BoardHole(originX + level * 9, originY + row), layerId)
            return design.session.placedById(id)!!
        }

        fun pin(part: PlacedCircuitComponent, role: PinRole, index: Int = 0): CircuitNode.Pin =
            CircuitNode.Pin(part.id, CircuitPins.pinsFor(part.component).filter { it.role == role }[index].id)

        /** A gate computing [fn] of [inputs] at [level]; builds substitutes when the type is missing. */
        fun gate(fn: LogicFunction, inputs: List<Sig>, level: Int): Sig {
            if (inputs.all { it is Sig.Const }) {
                return Sig.Const(fn.apply(inputs.map { (it as Sig.Const).value }))
            }
            val maxFanIn = (4 downTo 1).firstOrNull { CircuitCatalog.gateType(fn, it, category) != null && it <= maxOf(inputs.size, 1) }
            if (fn != LogicFunction.NOT && fn != LogicFunction.BUFFER && inputs.size > (maxFanIn ?: 2)) {
                // Wider than any part: a tree. AND/OR/XOR are associative; NAND/NOR are AND/OR + NOT.
                val inner = when (fn) {
                    LogicFunction.NAND -> LogicFunction.AND
                    LogicFunction.NOR -> LogicFunction.OR
                    LogicFunction.XNOR -> LogicFunction.XOR
                    else -> fn
                }
                val width = (maxFanIn ?: 2).coerceAtLeast(2)
                val chunks = inputs.chunked(width).map { chunk -> if (chunk.size == 1) chunk[0] else gate(inner, chunk, level) }
                val merged = gate(inner, chunks, level + 1)
                notes += "${fn.label} wider than ${width} inputs built as a tree"
                return if (inner != fn) gate(LogicFunction.NOT, listOf(merged), level + 2) else merged
            }
            val type = CircuitCatalog.gateType(fn, inputs.size.coerceAtLeast(1), category)
            if (type == null) return substitute(fn, inputs, level)
            val part = place(type, 0, level, "U")
            gates++
            pendingPower += part.id
            val ins = CircuitPins.pinsFor(part.component).filter { it.role == PinRole.SIGNAL }
            ins.forEachIndexed { i, pin ->
                // A single-input part on a 2-input type (NOT built from NAND) ties both inputs.
                connect(inputs.getOrElse(i) { inputs.last() }, CircuitNode.Pin(part.id, pin.id))
            }
            return Sig.Node(pin(part, PinRole.OUTPUT))
        }

        /** [fn] from the functions the catalogue does have, NAND first (it is universal). */
        fun substitute(fn: LogicFunction, inputs: List<Sig>, level: Int): Sig {
            notes += "${fn.label} not in the ${technology.label.lowercase()} catalogue: built from NAND gates"
            val has = { f: LogicFunction -> CircuitCatalog.gateType(f, 2, category) != null }
            require(has(LogicFunction.NAND) || has(LogicFunction.NOR)) { "No universal gate available for ${technology.label}" }
            fun nand(a: Sig, b: Sig, l: Int) = gate(LogicFunction.NAND, listOf(a, b), l)
            return when (fn) {
                LogicFunction.NOT -> nand(inputs[0], inputs[0], level)
                LogicFunction.BUFFER -> nand(nand(inputs[0], inputs[0], level), nand(inputs[0], inputs[0], level), level + 1)
                LogicFunction.AND -> { val n = nand(inputs[0], inputs[1], level); nand(n, n, level + 1) }
                LogicFunction.OR -> nand(nand(inputs[0], inputs[0], level), nand(inputs[1], inputs[1], level), level + 1)
                LogicFunction.NOR -> { val o = substitute(LogicFunction.OR, inputs, level); nand(o, o, level + 2) }
                LogicFunction.XOR -> {
                    val n = nand(inputs[0], inputs[1], level)
                    nand(nand(inputs[0], n, level + 1), nand(inputs[1], n, level + 1), level + 2)
                }
                LogicFunction.XNOR -> { val x = substitute(LogicFunction.XOR, inputs, level); nand(x, x, level + 3) }
                LogicFunction.NAND -> nand(inputs[0], inputs[1], level)
            }
        }

        fun connect(from: Sig, to: CircuitNode.Pin) {
            when (from) {
                is Sig.Node -> pendingSignals += from.node to to
                is Sig.Const -> pendingSignals += (if (from.value) supplyPlus else supplyMinus) to to
            }
        }

        lateinit var supplyPlus: CircuitNode.Pin
        lateinit var supplyMinus: CircuitNode.Pin

        fun inverted(name: String, source: Sig): Sig = inverters.getOrPut(name) { gate(LogicFunction.NOT, listOf(source), 1) }
    }

    /** Synthesises [table] (rows as given; don't-cares used by the minimiser) into [design]. */
    fun design(
        design: EdaDesign,
        table: TruthTable,
        technology: Technology,
        layerId: String = design.activeLayerId,
    ): Result {
        require(table.inputs.isNotEmpty()) { "The truth table needs at least one input column" }
        require(table.outputs.isNotEmpty()) { "The truth table needs at least one output column" }
        val existing = design.session.placed.map(EdaFootprints::of)
        val originX = (existing.maxOfOrNull { it.right } ?: -10) + 10
        val originY = existing.minOfOrNull { it.top } ?: 0
        val b = Builder(design, technology, layerId, originX, originY)

        // Supply: reuse a source already on the board, or add a 5 V bench supply.
        val source = design.session.placed.firstOrNull { it.component.archetype == ComponentArchetype.POWER_SOURCE }
            ?: run {
                val psu = CircuitCatalog.typeNamed("Bench Power Supplies")!!
                b.design = b.design.withPart("PSU1", psu.component(2), BoardHole(originX - 6, originY - 8), layerId)
                b.design.session.placedById("PSU1")!!
            }
        b.supplyPlus = b.pin(source, PinRole.POWER)
        b.supplyMinus = b.pin(source, PinRole.GROUND)

        val switchType = CircuitCatalog.typeNamed("Logic Toggle Switches")!!
        val inputs = table.inputs.mapIndexed { i, name ->
            val part = b.place(switchType, 0, 0, "SW_${name}_")
            b.pendingPower += part.id
            name to (Sig.Node(b.pin(part, PinRole.OUTPUT)) as Sig)
        }.toMap()
        fun literal(name: String, positive: Boolean): Sig =
            if (positive) inputs.getValue(name) else b.inverted(name, inputs.getValue(name))

        val outputsBuilt = table.outputs.indices.map { o ->
            val parity = KMap.parityOf(table, o)
            val signal: Sig = if (parity != null) {
                val (vars, inverted) = parity
                val x = b.gate(LogicFunction.XOR, vars.map { literal(table.inputs[it], true) }, 2)
                b.notes += "${table.outputs[o]} is a parity: built with XOR"
                if (inverted) b.gate(LogicFunction.NOT, listOf(x), 5) else x
            } else {
                val groups = KMap.minimize(table.inputs.size, table.minterms(o), table.dontCares(o))
                when {
                    groups.isEmpty() -> Sig.Const(false)
                    groups.size == 1 && groups[0].literals(table.inputs.size) == 0 -> Sig.Const(true)
                    else -> {
                        val products = groups.map { group ->
                            val lits = table.inputs.indices.mapNotNull { i ->
                                val bit = 1 shl (table.inputs.size - 1 - i)
                                if (group.mask and bit != 0) null else literal(table.inputs[i], group.value and bit != 0)
                            }
                            if (lits.size == 1) lits[0] else b.gate(LogicFunction.AND, lits, 2)
                        }
                        if (products.size == 1) products[0] else b.gate(LogicFunction.OR, products, 4)
                    }
                }
            }
            table.outputs[o] to signal
        }

        // Outputs: one LED per output column, anode on the signal, cathode to ground.
        val ledType = CircuitCatalog.typeNamed("Through-Hole LEDs")!!
        outputsBuilt.forEachIndexed { i, (_, signal) ->
            val led = b.place(ledType, i % 4, 8, "LED_")
            b.connect(signal, b.pin(led, PinRole.POWER))
            b.pendingSignals += b.pin(led, PinRole.GROUND) to b.supplyMinus
        }

        // Supply and signal traces, then route everything.
        var d = b.design
        b.pendingPower.forEach { id ->
            val part = d.session.placedById(id) ?: return@forEach
            CircuitPins.pinsFor(part.component).forEach { pin ->
                when (pin.role) {
                    PinRole.POWER -> d = d.withTrace(b.supplyPlus, CircuitNode.Pin(id, pin.id), TraceKind.ELECTRICAL, layerId)
                    PinRole.GROUND -> d = d.withTrace(b.supplyMinus, CircuitNode.Pin(id, pin.id), TraceKind.ELECTRICAL, layerId)
                    else -> Unit
                }
            }
        }
        b.pendingSignals.forEach { (from, to) ->
            val kind = if (from == b.supplyMinus || from == b.supplyPlus) TraceKind.ELECTRICAL else b.signalKind
            d = d.withTrace(from, to, kind, layerId)
        }
        // Inputs start at 0 so the first frame shows the table's first row.
        d = d.copy(session = d.session.copy(switches = d.session.switches + inputs.keys.associate { name ->
            d.session.placed.first { it.id.startsWith("SW_${name}_") }.id to false
        })).rerouted()

        val expressions = outputsBuilt.indices.joinToString("; ") { o ->
            val parity = KMap.parityOf(table, o)
            val text = if (parity != null) {
                val x = parity.first.joinToString(" ⊕ ") { table.inputs[it] }
                if (parity.second) "($x)'" else x
            } else KMap.minimizedExpr(table, o).render()
            "${table.outputs[o]} = $text"
        }
        val summary = buildString {
            append("${b.gates} gate${if (b.gates == 1) "" else "s"} (${technology.label}) · ")
            append(expressions)
            if (b.notes.isNotEmpty()) append(" · " + b.notes.joinToString(" · "))
        }
        return Result(d, summary, b.gates)
    }
}
