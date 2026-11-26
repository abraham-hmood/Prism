package com.prism.launcher.circuits

import kotlin.math.abs
import kotlin.math.max

/**
 * Everything that turns the catalogue into a real circuit: pins, wires, power rails and the
 * powered/unpowered state that follows from them.
 *
 * The shared model lives in :core so Android and desktop draw the same circuit and the agentic
 * tools edit something the pages can see. A wire stores *identities*, never pixels: a pin wire is
 * a component id plus a pin id, so moving a component moves its wires with it.
 */

enum class BoardSide(val label: String) { LEFT("left"), RIGHT("right") }

enum class RailKind(val label: String) {
    VCC("VCC"),
    GND("GND"),
}

/** One of the four infinite rails, two per side. */
data class PowerRail(val side: BoardSide, val kind: RailKind) {
    val label: String get() = kind.label
    val isPositive: Boolean get() = kind == RailKind.VCC

    companion object {
        val ALL: List<PowerRail> = listOf(
            PowerRail(BoardSide.LEFT, RailKind.VCC),
            PowerRail(BoardSide.LEFT, RailKind.GND),
            PowerRail(BoardSide.RIGHT, RailKind.VCC),
            PowerRail(BoardSide.RIGHT, RailKind.GND),
        )

        fun find(query: String): PowerRail? {
            val text = query.trim().lowercase()
            if (text.isEmpty()) return null
            val side = when {
                text.contains("right") || text.contains("r-") -> BoardSide.RIGHT
                text.contains("left") || text.contains("l-") -> BoardSide.LEFT
                else -> null
            }
            val kind = when {
                text.contains("gnd") || text.contains("ground") || text.contains("g-") -> RailKind.GND
                text.contains("vcc") || text.contains("v+") || text.contains("power") -> RailKind.VCC
                else -> null
            }
            return if (side != null && kind != null) PowerRail(side, kind)
            else ALL.firstOrNull { it.label.equals(query, true) }
        }
    }
}

enum class PinSide { TOP, BOTTOM, LEFT, RIGHT }

enum class PinRole { POWER, GROUND, SIGNAL, OUTPUT }

/**
 * A pin on a component. [offset] is along the pin's side in the range -0.4..0.4; the UI multiplies
 * it by the drawn body size. Keeping positions normalised means the same pin layout is valid at
 * every zoom level and in the component popup.
 */
data class ComponentPin(
    val id: String,
    val label: String,
    val side: PinSide,
    val offset: Float,
    val role: PinRole = PinRole.SIGNAL,
) {
    val x: Float
        get() = when (side) {
            PinSide.LEFT -> -0.5f
            PinSide.RIGHT -> 0.5f
            else -> offset
        }

    val y: Float
        get() = when (side) {
            PinSide.TOP -> -0.5f
            PinSide.BOTTOM -> 0.5f
            else -> offset
        }
}

enum class ComponentArchetype {
    GENERIC,
    POWER_SOURCE,
    LED,
    DISPLAY,
    OPTICAL_PICKUP,
    SPASER,
    /** Square/sine/triangle/... generators, 555s and clock sources: powered, one output. */
    SIGNAL_SOURCE,
    /** A logic gate: its [CircuitComponent.logic] decides the output from its inputs. */
    LOGIC_GATE,
    /** A switch the user flips: drives its output HIGH or LOW. */
    LOGIC_INPUT,
}

data class PowerSpec(val voltage: Double, val kind: String = "DC")

/** The four terminals every power source presents, in the order the UI lists them. */
fun powerSpecOf(component: CircuitComponent): PowerSpec? {
    if (component.spaser?.mode == SpaserMode.RECEIVER) {
        return PowerSpec(0.9, "SPASER harvester")
    }
    if (component.archetype != ComponentArchetype.POWER_SOURCE) return null
    val part = component.name.uppercase()
    val type = component.typeName.lowercase()
    val volts = when {
        "SOL" in part || "solar" in type -> 6.0
        "solid" in type -> 3.7
        "sodium" in type -> 3.1
        "sulfur" in type -> 2.1
        "PSU" in part || "bench" in type -> when {
            "5V" in part -> 5.0
            "12V" in part -> 12.0
            "30V" in part -> 30.0
            "3V3" in part || "3.3V" in part -> 3.3
            else -> 12.0
        }
        "PWRB" in part || "power bank" in type -> 5.0
        "9V" in part -> 9.0
        "CR2032" in part || "COIN" in part -> 3.0
        "18650" in part -> 3.7
        "AA" in part || "AAA" in part -> 1.5
        else -> 1.5
    }
    val kind = when {
        "solar" in type -> "Solar"
        "solid-state" in type -> "Solid-state"
        "sodium" in type -> "Sodium-ion"
        "sulfur" in type -> "Lithium-sulfur"
        "bench" in type -> "Bench supply"
        "bank" in type || "USB" in type -> "USB"
        "battery" in type || "holder" in type -> "Battery"
        else -> "DC"
    }
    return PowerSpec(volts, kind)
}

object CircuitPins {

    private val cache = HashMap<String, List<ComponentPin>>()

    fun pinsFor(component: CircuitComponent): List<ComponentPin> = synchronized(cache) {
        cache.getOrPut(component.key) { build(component) }
    }

    private fun build(component: CircuitComponent): List<ComponentPin> {
        return when (component.archetype) {
            ComponentArchetype.POWER_SOURCE -> powerPins()
            ComponentArchetype.OPTICAL_PICKUP -> pickupPins()
            ComponentArchetype.DISPLAY -> displayPins(component)
            ComponentArchetype.LED -> ledPins(component)
            ComponentArchetype.SPASER -> spaserPins(component)
            ComponentArchetype.SIGNAL_SOURCE -> listOf(
                ComponentPin("vcc", "VCC", PinSide.TOP, -0.25f, PinRole.POWER),
                ComponentPin("gnd", "GND", PinSide.TOP, 0.25f, PinRole.GROUND),
                ComponentPin("out", "OUT", PinSide.RIGHT, 0f, PinRole.OUTPUT),
            )
            ComponentArchetype.LOGIC_INPUT -> listOf(
                ComponentPin("vcc", "VCC", PinSide.TOP, 0f, PinRole.POWER),
                ComponentPin("gnd", "GND", PinSide.BOTTOM, 0f, PinRole.GROUND),
                ComponentPin("out", "OUT", PinSide.RIGHT, 0f, PinRole.OUTPUT),
            )
            ComponentArchetype.LOGIC_GATE -> gatePins(component)
            ComponentArchetype.GENERIC ->
                if (component.typeName.contains("LED", ignoreCase = true)) ledPins(component)
                else genericPins(component)
        }
    }

    /**
     * A gate: supply on top and bottom, its inputs spread down the left edge, the output on the
     * right -- the way a gate is drawn in every schematic. Photonic gates have optical inputs and
     * output and an electrical pump/bias supply.
     */
    private fun gatePins(component: CircuitComponent): List<ComponentPin> {
        val inputs = logicInputsOf(component).coerceIn(1, 4)
        val optical = component.category == CircuitCategory.PHOTONIC
        val pins = mutableListOf(
            ComponentPin("vcc", if (optical) "PUMP" else "VCC", PinSide.TOP, 0f, PinRole.POWER),
            ComponentPin("gnd", "GND", PinSide.BOTTOM, 0f, PinRole.GROUND),
        )
        for (i in 0 until inputs) {
            val offset = if (inputs == 1) 0f else -0.3f + 0.6f * i / (inputs - 1)
            val id = ('a' + i).toString()
            pins += ComponentPin(id, if (optical) "IN${i + 1}" else id.uppercase(), PinSide.LEFT, offset, PinRole.SIGNAL)
        }
        pins += ComponentPin("y", if (optical) "OUT" else "Y", PinSide.RIGHT, 0f, PinRole.OUTPUT)
        return pins
    }

    private fun powerPins(): List<ComponentPin> = listOf(
        ComponentPin("v_plus", "V+", PinSide.BOTTOM, -0.3f, PinRole.POWER),
        ComponentPin("v_minus", "V-", PinSide.BOTTOM, 0.3f, PinRole.GROUND),
        ComponentPin("gnd", "GND", PinSide.TOP, 0.28f, PinRole.GROUND),
    )

    private fun ledPins(component: CircuitComponent): List<ComponentPin> {
        if (component.typeName.contains("Addressable", ignoreCase = true)) {
            return listOf(
                ComponentPin("vcc", "VCC", PinSide.TOP, -0.3f, PinRole.POWER),
                ComponentPin("gnd", "GND", PinSide.TOP, 0.3f, PinRole.GROUND),
                ComponentPin("din", "DIN", PinSide.BOTTOM, -0.28f, PinRole.SIGNAL),
                ComponentPin("dout", "DOUT", PinSide.BOTTOM, 0.28f, PinRole.OUTPUT),
            )
        }
        return listOf(
            ComponentPin("a", "A", PinSide.BOTTOM, -0.3f, PinRole.POWER),
            ComponentPin("k", "K", PinSide.BOTTOM, 0.3f, PinRole.GROUND),
        )
    }

    private fun spaserPins(component: CircuitComponent): List<ComponentPin> {
        return if (component.spaser?.mode == SpaserMode.RECEIVER) {
            listOf(
                ComponentPin("out_plus", "EO+", PinSide.BOTTOM, -0.3f, PinRole.OUTPUT),
                ComponentPin("out_minus", "EO-", PinSide.BOTTOM, 0.3f, PinRole.GROUND),
                ComponentPin("aperture", "OPT", PinSide.TOP, 0f, PinRole.SIGNAL),
            )
        } else {
            listOf(
                ComponentPin("pump_plus", "P+", PinSide.BOTTOM, -0.3f, PinRole.POWER),
                ComponentPin("pump_minus", "P-", PinSide.BOTTOM, 0.3f, PinRole.GROUND),
                ComponentPin("mod", "MOD", PinSide.TOP, 0f, PinRole.SIGNAL),
            )
        }
    }

    private fun pickupPins(): List<ComponentPin> = listOf(
        ComponentPin("vcc", "VCC", PinSide.TOP, -0.38f, PinRole.POWER),
        ComponentPin("gnd", "GND", PinSide.TOP, -0.19f, PinRole.GROUND),
        ComponentPin("ld_plus", "LD+", PinSide.TOP, 0f, PinRole.OUTPUT),
        ComponentPin("ld_minus", "LD-", PinSide.TOP, 0.19f, PinRole.OUTPUT),
        ComponentPin("pd", "PD", PinSide.TOP, 0.38f, PinRole.OUTPUT),
        ComponentPin("rf_plus", "RF+", PinSide.BOTTOM, -0.38f, PinRole.OUTPUT),
        ComponentPin("rf_minus", "RF-", PinSide.BOTTOM, -0.19f, PinRole.GROUND),
        ComponentPin("trk_plus", "TRK+", PinSide.BOTTOM, 0f, PinRole.SIGNAL),
        ComponentPin("trk_minus", "TRK-", PinSide.BOTTOM, 0.19f, PinRole.SIGNAL),
        ComponentPin("spn", "SPN", PinSide.BOTTOM, 0.38f, PinRole.SIGNAL),
    )

    private fun displayPins(component: CircuitComponent): List<ComponentPin> {
        if (component.typeName.contains("8-Bit", ignoreCase = true)) {
            return listOf(
                ComponentPin("vcc", "VCC", PinSide.TOP, -0.34f, PinRole.POWER),
                ComponentPin("gnd", "GND", PinSide.TOP, -0.11f, PinRole.GROUND),
                ComponentPin("din", "DIN", PinSide.TOP, 0.11f, PinRole.SIGNAL),
                ComponentPin("cs", "CS", PinSide.TOP, 0.34f, PinRole.SIGNAL),
                ComponentPin("clk", "CLK", PinSide.BOTTOM, 0f, PinRole.SIGNAL),
            )
        }
        return listOf(
            ComponentPin("vcc", "VCC", PinSide.TOP, -0.42f, PinRole.POWER),
            ComponentPin("gnd", "GND", PinSide.TOP, -0.28f, PinRole.GROUND),
            ComponentPin("scl", "SCL", PinSide.TOP, -0.14f, PinRole.SIGNAL),
            ComponentPin("sda", "SDA", PinSide.TOP, 0f, PinRole.SIGNAL),
            ComponentPin("res", "RES", PinSide.TOP, 0.14f, PinRole.SIGNAL),
            ComponentPin("dc", "DC", PinSide.TOP, 0.28f, PinRole.SIGNAL),
            ComponentPin("cs", "CS", PinSide.TOP, 0.42f, PinRole.SIGNAL),
            ComponentPin("bl", "BL", PinSide.BOTTOM, -0.2f, PinRole.POWER),
            ComponentPin("gnd2", "GND2", PinSide.BOTTOM, 0.2f, PinRole.GROUND),
        )
    }

    private fun genericPins(component: CircuitComponent): List<ComponentPin> = when (component.category) {
        CircuitCategory.POWER -> listOf(
            ComponentPin("in", "IN", PinSide.BOTTOM, -0.3f, PinRole.POWER),
            ComponentPin("gnd", "GND", PinSide.BOTTOM, 0f, PinRole.GROUND),
            ComponentPin("out", "OUT", PinSide.BOTTOM, 0.3f, PinRole.OUTPUT),
        )
        CircuitCategory.ANALOG -> listOf(
            ComponentPin("in_plus", "IN+", PinSide.LEFT, -0.24f, PinRole.SIGNAL),
            ComponentPin("in_minus", "IN-", PinSide.LEFT, 0.24f, PinRole.SIGNAL),
            ComponentPin("v_plus", "V+", PinSide.TOP, -0.24f, PinRole.POWER),
            ComponentPin("v_minus", "V-", PinSide.TOP, 0.24f, PinRole.GROUND),
            ComponentPin("out", "OUT", PinSide.RIGHT, 0f, PinRole.OUTPUT),
        )
        CircuitCategory.PASSIVE -> listOf(
            ComponentPin("1", "1", PinSide.LEFT, 0f, PinRole.SIGNAL),
            ComponentPin("2", "2", PinSide.RIGHT, 0f, PinRole.SIGNAL),
        )
        CircuitCategory.DISCRETE -> if (component.typeName.contains("Diode", ignoreCase = true)) {
            listOf(
                ComponentPin("a", "A", PinSide.BOTTOM, -0.28f, PinRole.SIGNAL),
                ComponentPin("k", "K", PinSide.BOTTOM, 0.28f, PinRole.GROUND),
            )
        } else {
            listOf(
                ComponentPin("b", "B", PinSide.BOTTOM, -0.3f, PinRole.SIGNAL),
                ComponentPin("c", "C", PinSide.BOTTOM, 0f, PinRole.OUTPUT),
                ComponentPin("e", "E", PinSide.BOTTOM, 0.3f, PinRole.GROUND),
            )
        }
        CircuitCategory.PHOTONIC -> if (component.typeName.contains("Laser", ignoreCase = true)) {
            listOf(
                ComponentPin("a", "A", PinSide.BOTTOM, -0.28f, PinRole.POWER),
                ComponentPin("k", "K", PinSide.BOTTOM, 0.28f, PinRole.GROUND),
                ComponentPin("pd", "PD", PinSide.TOP, 0f, PinRole.OUTPUT),
            )
        } else if (component.typeName.contains("Photodiode", ignoreCase = true)) {
            listOf(
                ComponentPin("a", "A", PinSide.BOTTOM, -0.28f, PinRole.SIGNAL),
                ComponentPin("k", "K", PinSide.BOTTOM, 0.28f, PinRole.GROUND),
            )
        } else {
            listOf(
                ComponentPin("in", "IN", PinSide.LEFT, 0f, PinRole.SIGNAL),
                ComponentPin("out", "OUT", PinSide.RIGHT, 0f, PinRole.OUTPUT),
                ComponentPin("vcc", "VCC", PinSide.TOP, -0.24f, PinRole.POWER),
                ComponentPin("gnd", "GND", PinSide.TOP, 0.24f, PinRole.GROUND),
            )
        }
        CircuitCategory.DIGITAL -> if (component.programmable) {
            listOf(
                ComponentPin("vcc", "VCC", PinSide.TOP, -0.28f, PinRole.POWER),
                ComponentPin("gnd", "GND", PinSide.TOP, 0.28f, PinRole.GROUND),
                ComponentPin("io0", "IO0", PinSide.LEFT, -0.28f, PinRole.SIGNAL),
                ComponentPin("io1", "IO1", PinSide.LEFT, 0.28f, PinRole.SIGNAL),
                ComponentPin("io2", "IO2", PinSide.RIGHT, -0.28f, PinRole.SIGNAL),
                ComponentPin("io3", "IO3", PinSide.RIGHT, 0.28f, PinRole.SIGNAL),
                ComponentPin("tx", "TX", PinSide.BOTTOM, -0.28f, PinRole.OUTPUT),
                ComponentPin("rx", "RX", PinSide.BOTTOM, 0.28f, PinRole.SIGNAL),
            )
        } else {
            listOf(
                ComponentPin("vcc", "VCC", PinSide.TOP, 0f, PinRole.POWER),
                ComponentPin("gnd", "GND", PinSide.BOTTOM, 0f, PinRole.GROUND),
                ComponentPin("a", "A", PinSide.LEFT, -0.22f, PinRole.SIGNAL),
                ComponentPin("b", "B", PinSide.LEFT, 0.22f, PinRole.SIGNAL),
                ComponentPin("y", "Y", PinSide.RIGHT, 0f, PinRole.OUTPUT),
            )
        }
        CircuitCategory.ISOLATION -> listOf(
            ComponentPin("vcc1", "VCC1", PinSide.TOP, -0.28f, PinRole.POWER),
            ComponentPin("gnd1", "GND1", PinSide.BOTTOM, -0.28f, PinRole.GROUND),
            ComponentPin("in", "IN", PinSide.LEFT, 0f, PinRole.SIGNAL),
            ComponentPin("out", "OUT", PinSide.RIGHT, 0f, PinRole.OUTPUT),
            ComponentPin("vcc2", "VCC2", PinSide.TOP, 0.28f, PinRole.POWER),
            ComponentPin("gnd2", "GND2", PinSide.BOTTOM, 0.28f, PinRole.GROUND),
        )
        CircuitCategory.SENSOR -> listOf(
            ComponentPin("vcc", "VCC", PinSide.TOP, 0f, PinRole.POWER),
            ComponentPin("gnd", "GND", PinSide.BOTTOM, 0f, PinRole.GROUND),
            ComponentPin("scl", "SCL", PinSide.LEFT, 0f, PinRole.SIGNAL),
            ComponentPin("sda", "SDA", PinSide.RIGHT, 0f, PinRole.SIGNAL),
        )
        CircuitCategory.ELECTROMECHANICAL -> if (component.typeName.startsWith("Connector")) {
            listOf(
                ComponentPin("1", "1", PinSide.BOTTOM, -0.3f, PinRole.SIGNAL),
                ComponentPin("2", "2", PinSide.BOTTOM, -0.1f, PinRole.SIGNAL),
                ComponentPin("3", "3", PinSide.BOTTOM, 0.1f, PinRole.SIGNAL),
                ComponentPin("4", "4", PinSide.BOTTOM, 0.3f, PinRole.SIGNAL),
            )
        } else {
            listOf(
                ComponentPin("coil_plus", "COIL+", PinSide.BOTTOM, -0.34f, PinRole.POWER),
                ComponentPin("coil_minus", "COIL-", PinSide.BOTTOM, -0.17f, PinRole.GROUND),
                ComponentPin("com", "COM", PinSide.BOTTOM, 0f, PinRole.SIGNAL),
                ComponentPin("no", "NO", PinSide.BOTTOM, 0.17f, PinRole.OUTPUT),
                ComponentPin("nc", "NC", PinSide.BOTTOM, 0.34f, PinRole.OUTPUT),
            )
        }
    }
}

// ── Nodes, wires and power ──────────────────────────────────────────────────────────────────

sealed class CircuitNode {
    data class Hole(val hole: BoardHole) : CircuitNode()
    data class Pin(val componentId: String, val pinId: String) : CircuitNode()
    data class Rail(val rail: PowerRail, val row: Int, val column: Int? = null) : CircuitNode()

    /**
     * Identity used for connectivity. A rail is one net at every row and at every repeated lane;
     * the row and column only decide where the wire is drawn.
     */
    val key: String
        get() = when (this) {
            is Hole -> "hole:${hole.column}:${hole.row}"
            is Pin -> "pin:$componentId:$pinId"
            is Rail -> "rail:${rail.side.name}:${rail.kind.name}"
        }
}

fun CircuitNode.touchesComponent(componentId: String): Boolean =
    this is CircuitNode.Pin && this.componentId == componentId

data class CircuitWire(
    val id: String,
    val from: CircuitNode,
    val to: CircuitNode,
    val color: Int = PALETTE[0],
) {
    fun touches(node: CircuitNode): Boolean = from.key == node.key || to.key == node.key

    fun touchesComponent(componentId: String): Boolean =
        from.touchesComponent(componentId) || to.touchesComponent(componentId)

    companion object {
        val PALETTE: IntArray = intArrayOf(
            0xFFFF6B6B.toInt(),
            0xFF4ECDC4.toInt(),
            0xFFFFD166.toInt(),
            0xFF8B9DFF.toInt(),
            0xFF9AE66E.toInt(),
            0xFFFF9F68.toInt(),
            0xFFE28BFF.toInt(),
            0xFF6ED6FF.toInt(),
        )

        fun colorFor(index: Int): Int = PALETTE[Math.floorMod(index, PALETTE.size)]
    }
}

/** A plausible supply voltage and what is actually powered by it. */
data class CircuitPower(
    val sources: Int,
    val connectedSources: Int,
    val voltage: Double,
    val poweredComponents: Set<String>,
    val unpoweredComponents: Set<String>,
    val energizedRails: Set<PowerRail>,
    val energizedNets: Int,
) {
    val isPowered: Boolean get() = connectedSources > 0
    fun isPowered(componentId: String): Boolean = componentId in poweredComponents
}

private class Nets {
    private val parent = HashMap<String, String>()

    fun find(value: String): String {
        val current = parent[value] ?: run { parent[value] = value; value }
        if (current == value) return value
        val root = find(current)
        parent[value] = root
        return root
    }

    fun union(a: String, b: String) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[rb] = ra
    }
}

/**
 * Works out which nets carry a source voltage.
 *
 * A source needs two of its own pins on different nets before it powers anything -- one wire from
 * a battery's positive terminal is not a circuit. Once it is connected, every net touching one of
 * its pins is energised. A component is powered when at least two of its pins sit on energised,
 * distinct nets, which is the same rule a breadboard imposes: an LED with only its anode wired up
 * does not light.
 */
fun CircuitSession.power(
    harvestedSources: Set<String> = emptySet(),
    /** Node keys a gate, switch or generator drives HIGH: they energise their nets like a supply. */
    drivenHigh: Set<String> = emptySet(),
): CircuitPower {
    val nets = Nets()
    wires.forEach { nets.union(it.from.key, it.to.key) }

    val sources = placed.filter {
        it.component.archetype == ComponentArchetype.POWER_SOURCE ||
            (it.id in harvestedSources && it.component.spaser?.mode == SpaserMode.RECEIVER)
    }
    val energized = mutableSetOf<String>()
    var connectedSources = 0
    var voltage = 0.0
    val sourceIds = sources.map { it.id }.toSet()

    sources.forEach { source ->
        val pins = CircuitPins.pinsFor(source.component)
        val connected = pins
            .map { CircuitNode.Pin(source.id, it.id) }
            .filter { candidate -> wires.any { it.touches(candidate) } }
        val netsTouched = connected.map { nets.find(it.key) }.distinct()
        if (netsTouched.size >= 2) {
            connectedSources++
            energized += netsTouched
            voltage = max(voltage, powerSpecOf(source.component)?.voltage ?: 0.0)
        }
    }

    // A logic output driven HIGH sources current like a supply rail; the GND net it returns to is
    // already energised by the supply that powers the gate.
    if (connectedSources > 0) drivenHigh.forEach { energized += nets.find(it) }

    val powered = mutableSetOf<String>()
    val unpowered = mutableSetOf<String>()
    placed.forEach { part ->
        val pins = CircuitPins.pinsFor(part.component)
        val distinctEnergized = pins
            .map { nets.find(CircuitNode.Pin(part.id, it.id).key) }
            .filter { it in energized }
            .distinct()
        val live = if (part.id in sourceIds) {
            pins.any { pin -> wires.any { it.touches(CircuitNode.Pin(part.id, pin.id)) } }
        } else {
            // Both legs must reach the supply through different nets. One wire to an LED's anode
            // does not make light, and the old single-net check made exactly that mistake.
            distinctEnergized.size >= 2
        }
        if (live) powered += part.id else unpowered += part.id
    }

    val rails = PowerRail.ALL.filter { nets.find(CircuitNode.Rail(it, 0).key) in energized }.toSet()

    return CircuitPower(
        sources = sources.size,
        connectedSources = connectedSources,
        voltage = voltage,
        poweredComponents = powered,
        unpoweredComponents = unpowered - sourceIds,
        energizedRails = rails,
        energizedNets = energized.size,
    )
}

/**
 * World-anchored power rails. The board is infinite, so the rail pairs repeat on a fixed 44-column
 * pitch instead of being pinned to the viewport edges. A wire stores the nearest lane column as a
 * drawing hint; all lanes of the same side/kind still share one electrical net.
 */
object CircuitRails {
    const val LANE_SPACING_COLUMNS = 44

    fun columnFor(rail: PowerRail, lane: Int): Int =
        lane * LANE_SPACING_COLUMNS + when (rail.side) {
            BoardSide.LEFT -> if (rail.kind == RailKind.VCC) -12 else -10
            BoardSide.RIGHT -> if (rail.kind == RailKind.VCC) 22 else 24
        }

    fun defaultColumn(rail: PowerRail): Int = columnFor(rail, 0)

    fun laneForColumn(column: Int): Int = Math.floorDiv(column + 22, LANE_SPACING_COLUMNS)

    fun lanesFor(columns: IntRange): IntRange {
        val first = Math.floorDiv(columns.first - 28, LANE_SPACING_COLUMNS) - 1
        val last = Math.floorDiv(columns.last + 28, LANE_SPACING_COLUMNS) + 1
        return first..last
    }
}

fun CircuitSession.placedById(id: String): PlacedCircuitComponent? =
    placed.firstOrNull { it.id == id }

fun CircuitSession.pinFor(componentId: String, pinQuery: String): ComponentPin? {
    val part = placedById(componentId) ?: return null
    return CircuitPins.pinsFor(part.component)
        .firstOrNull { it.id.equals(pinQuery, true) || it.label.equals(pinQuery, true) }
}

fun CircuitNode.describe(session: CircuitSession): String = when (this) {
    is CircuitNode.Hole -> "hole ${hole.label}"
    is CircuitNode.Rail -> "${rail.side.label} ${rail.kind.label} rail"
    is CircuitNode.Pin -> {
        val part = session.placedById(componentId)
        val pin = part?.let { session.pinFor(it.id, pinId) }
        "${part?.component?.name ?: componentId} ${pin?.label ?: pinId}"
    }
}

// ── What the parts look like ────────────────────────────────────────────────────────────────

enum class BodyStyle {
    AXIAL,
    RADIAL,
    CERAMIC,
    SMD,
    TO92,
    TO220,
    DIP,
    QFP,
    BGA,
    CYLINDER,
    BATTERY,
    BENCH_SUPPLY,
    SOLAR,
    LED_DOME,
    LED_STRIP,
    LASER_CAN,
    OPU,
    DISPLAY,
    OLED_PANEL,
    RELAY,
    CRYSTAL,
    CONNECTOR,
    MODULE,
    SPASER,
    PHOTODIODE,
    PHASE_CHANGE,
    SOLID_STATE_BATTERY,
}

/**
 * The small, platform-independent description of how a part looks in the real world.
 *
 * The pages turn [style] into actual drawing; keeping it here means an LED is red on both
 * platforms, and a Blu-ray pickup looks like a pickup rather than a rectangle with a glyph.
 */
data class ComponentAppearance(
    val style: BodyStyle,
    val bodyColor: Int,
    val accentColor: Int,
    val inkColor: Int,
    val widthHoles: Float,
    val heightHoles: Float,
    val label: String,
)

object CircuitVisuals {

    fun appearance(component: CircuitComponent): ComponentAppearance = when (component.archetype) {
        ComponentArchetype.POWER_SOURCE -> powerSource(component)
        ComponentArchetype.OPTICAL_PICKUP -> pickup(component)
        ComponentArchetype.DISPLAY -> display(component)
        ComponentArchetype.LED -> led(component)
        ComponentArchetype.SPASER -> spaser(component)
        ComponentArchetype.SIGNAL_SOURCE -> ComponentAppearance(
            BodyStyle.MODULE, 0xFF1B2A3A.toInt(), 0xFF5CE1E6.toInt(),
            0xFFE6FBFF.toInt(), 1.7f, 1.1f, component.waveform?.short ?: "OSC",
        )
        ComponentArchetype.LOGIC_INPUT -> ComponentAppearance(
            BodyStyle.CONNECTOR, 0xFF2B2F36.toInt(), 0xFFFFC857.toInt(),
            0xFFF5F7FA.toInt(), 1.2f, 0.9f, "SW",
        )
        ComponentArchetype.LOGIC_GATE -> ComponentAppearance(
            if (component.category == CircuitCategory.PHOTONIC) BodyStyle.MODULE else BodyStyle.DIP,
            if (component.category == CircuitCategory.PHOTONIC) 0xFF1E2A22.toInt() else 0xFF121418.toInt(),
            if (component.category == CircuitCategory.PHOTONIC) 0xFFFFC233.toInt() else 0xFFB0BEC5.toInt(),
            0xFFE4E9EE.toInt(), 1.5f, 1.1f, component.logic?.symbol ?: "GATE",
        )
        ComponentArchetype.GENERIC ->
            if (component.typeName.contains("LED", ignoreCase = true)) led(component)
            else generic(component)
    }

    private fun powerSource(component: CircuitComponent): ComponentAppearance {
        val name = component.typeName.lowercase()
        return when {
            "solar" in name -> ComponentAppearance(
                BodyStyle.SOLAR, 0xFF102A4A.toInt(), 0xFF54C8FF.toInt(),
                0xFFE8F4FF.toInt(), 2.3f, 1.5f, "SOLAR",
            )
            "bench" in name -> ComponentAppearance(
                BodyStyle.BENCH_SUPPLY, 0xFF2A2D33.toInt(), 0xFFFFB84D.toInt(),
                0xFFE8F0E8.toInt(), 2.3f, 1.5f, "PSU",
            )
            "solid" in name -> ComponentAppearance(
                BodyStyle.SOLID_STATE_BATTERY, 0xFF202A38.toInt(), 0xFF7CE2BB.toInt(),
                0xFFE3F2FD.toInt(), 1.8f, 1.1f, "SSB",
            )
            "sodium" in name -> ComponentAppearance(
                BodyStyle.SOLID_STATE_BATTERY, 0xFF24303A.toInt(), 0xFFFFB74D.toInt(),
                0xFFFFF3E0.toInt(), 1.8f, 1.1f, "Na+",
            )
            "sulfur" in name -> ComponentAppearance(
                BodyStyle.SOLID_STATE_BATTERY, 0xFF2B3035.toInt(), 0xFFE6C84F.toInt(),
                0xFFFFF8E1.toInt(), 1.8f, 1.1f, "Li-S",
            )
            "usb" in name || "bank" in name -> ComponentAppearance(
                BodyStyle.BATTERY, 0xFF1C2A38.toInt(), 0xFF64B5F6.toInt(),
                0xFFE3F2FD.toInt(), 1.8f, 1.1f, "USB",
            )
            else -> ComponentAppearance(
                BodyStyle.BATTERY, 0xFF2C3036.toInt(), 0xFFC9A227.toInt(),
                0xFFF5E9C8.toInt(), 1.6f, 1.1f, "BAT",
            )
        }
    }

    private fun pickup(component: CircuitComponent): ComponentAppearance {
        val bluray = component.typeName.contains("Blu-ray", ignoreCase = true)
        return ComponentAppearance(
            BodyStyle.OPU,
            0xFF202329.toInt(),
            if (bluray) 0xFF8B7BFF.toInt() else 0xFFFF5E5E.toInt(),
            0xFFD7DCE6.toInt(),
            2.6f,
            1.9f,
            if (bluray) "BD OPU" else "IR OPU",
        )
    }

    private fun display(component: CircuitComponent): ComponentAppearance {
        val oled = component.typeName.contains("OLED", ignoreCase = true)
        return ComponentAppearance(
            if (oled) BodyStyle.OLED_PANEL else BodyStyle.DISPLAY,
            0xFF0B0D10.toInt(),
            if (oled) 0xFF6EE7FF.toInt() else 0xFF7CE2BB.toInt(),
            0xFFE8FFFA.toInt(),
            if (component.typeName.contains("8-Bit", ignoreCase = true)) 2.1f else 2.6f,
            1.5f,
            when {
                component.typeName.contains("SUPERAMOLED", ignoreCase = true) -> "S-AMOLED"
                component.typeName.contains("AMOLED", ignoreCase = true) -> "AMOLED"
                component.typeName.contains("OLED", ignoreCase = true) -> "OLED"
                component.typeName.contains("8-Bit", ignoreCase = true) -> "8-BIT"
                else -> "TFT"
            },
        )
    }

    private fun spaser(component: CircuitComponent): ComponentAppearance {
        val spec = component.spaser
        val color = spec?.let { spaserBandColor(it.band) } ?: 0xFF8B7BFF.toInt()
        return ComponentAppearance(
            BodyStyle.SPASER,
            0xFF262229.toInt(),
            color,
            0xFFF4F0FF.toInt(),
            1.9f,
            1.25f,
            when (spec?.mode) {
                SpaserMode.RECEIVER -> "SPASER RX"
                else -> "SPASER"
            },
        )
    }

    private fun led(component: CircuitComponent): ComponentAppearance {
        val name = component.name.lowercase()
        val color = when {
            "red" in name -> 0xFFFF5252.toInt()
            "green" in name -> 0xFF69F0AE.toInt()
            "blue" in name -> 0xFF64B5F6.toInt()
            "amber" in name || "yellow" in name -> 0xFFFFD54F.toInt()
            "white" in name -> 0xFFF5F5F5.toInt()
            "rgb" in name || "2812" in name -> 0xFFE28BFF.toInt()
            else -> 0xFFFF7043.toInt()
        }
        return ComponentAppearance(
            if (component.typeName.contains("Addressable", ignoreCase = true)) BodyStyle.LED_STRIP
            else BodyStyle.LED_DOME,
            0xFF3A1C1C.toInt(),
            color,
            color,
            if (component.typeName.contains("Addressable", ignoreCase = true)) 2.2f else 0.9f,
            if (component.typeName.contains("Addressable", ignoreCase = true)) 0.7f else 1.2f,
            "LED",
        )
    }

    private fun generic(component: CircuitComponent): ComponentAppearance {
        val name = component.typeName.lowercase()
        if ("photodiode" in name) {
            return ComponentAppearance(
                BodyStyle.PHOTODIODE, 0xFF1D2430.toInt(), 0xFF64D8FF.toInt(),
                0xFFE5F8FF.toInt(), 1.7f, 1.0f, "PD",
            )
        }
        if ("phase-change" in name || "phase change" in name) {
            return ComponentAppearance(
                BodyStyle.PHASE_CHANGE, 0xFF1C2430.toInt(), 0xFFB388FF.toInt(),
                0xFFF3E9FF.toInt(), 1.7f, 1.0f, "PCM",
            )
        }
        if ("solid-state batter" in name) {
            return ComponentAppearance(
                BodyStyle.SOLID_STATE_BATTERY, 0xFF202A38.toInt(), 0xFF7CE2BB.toInt(),
                0xFFE3F2FD.toInt(), 1.8f, 1.1f, "SSB",
            )
        }
        return when (component.category) {
            CircuitCategory.POWER -> ComponentAppearance(
                BodyStyle.TO220, 0xFF1B1E22.toInt(), 0xFFD7DCE2.toInt(),
                0xFFE7ECF1.toInt(), 1.4f, 1.2f, "REG",
            )
            CircuitCategory.ANALOG -> ComponentAppearance(
                if (component.programmable) BodyStyle.QFP else BodyStyle.DIP,
                0xFF14161A.toInt(), 0xFF9CCC65.toInt(),
                0xFFDDE8D8.toInt(), 1.7f, 1.1f, "IC",
            )
            CircuitCategory.PASSIVE -> when {
                "capacitor" in name -> ComponentAppearance(
                    BodyStyle.RADIAL, 0xFF1D3F6E.toInt(), 0xFFC9D8E8.toInt(),
                    0xFFEAF2FA.toInt(), 0.9f, 1.2f, "CAP",
                )
                "inductor" in name -> ComponentAppearance(
                    BodyStyle.AXIAL, 0xFF6B4A2B.toInt(), 0xFFC98B4A.toInt(),
                    0xFFFFE8CC.toInt(), 1.6f, 0.6f, "L",
                )
                "crystal" in name -> ComponentAppearance(
                    BodyStyle.CRYSTAL, 0xFFB8BEC4.toInt(), 0xFFE8ECEF.toInt(),
                    0xFF2A2E33.toInt(), 1.2f, 0.55f, "XTAL",
                )
                "thermistor" in name -> ComponentAppearance(
                    BodyStyle.CERAMIC, 0xFFD9822B.toInt(), 0xFF6B3B12.toInt(),
                    0xFFFFF0D8.toInt(), 0.8f, 0.7f, "NTC",
                )
                else -> ComponentAppearance(
                    BodyStyle.AXIAL, 0xFFC8B98C.toInt(), 0xFF3E2F1E.toInt(),
                    0xFF3A2C1C.toInt(), 1.6f, 0.55f, "R",
                )
            }
            CircuitCategory.DISCRETE -> when {
                "mosfet" in name || "igbt" in name -> ComponentAppearance(
                    BodyStyle.TO220, 0xFF17191D.toInt(), 0xFFC7CED6.toInt(),
                    0xFFE4E9EE.toInt(), 1.4f, 1.25f, "FET",
                )
                "diode" in name -> ComponentAppearance(
                    BodyStyle.AXIAL, 0xFF17191C.toInt(), 0xFFC7CED6.toInt(),
                    0xFFE5E9ED.toInt(), 1.4f, 0.55f, "D",
                )
                else -> ComponentAppearance(
                    BodyStyle.TO92, 0xFF17191D.toInt(), 0xFFC7CED6.toInt(),
                    0xFFE4E9EE.toInt(), 1.1f, 1.25f, "Q",
                )
            }
            CircuitCategory.PHOTONIC -> when {
                "laser" in name || "photodiode" in name || "avalanche" in name -> ComponentAppearance(
                    BodyStyle.LASER_CAN, 0xFF8E969F.toInt(), 0xFF8B7BFF.toInt(),
                    0xFFE8ECEF.toInt(), 0.9f, 1.25f, "LD",
                )
                "vcsel" in name || "sipm" in name || "silicon" in name -> ComponentAppearance(
                    BodyStyle.SMD, 0xFF23262B.toInt(), 0xFFB9C2CC.toInt(),
                    0xFFE4E9EE.toInt(), 0.85f, 0.85f, "OPT",
                )
                else -> ComponentAppearance(
                    BodyStyle.MODULE, 0xFF163826.toInt(), 0xFFC8A24A.toInt(),
                    0xFFE8F5EC.toInt(), 1.8f, 1.1f, "PHO",
                )
            }
            CircuitCategory.DIGITAL -> ComponentAppearance(
                if (component.programmable) BodyStyle.QFP else BodyStyle.DIP,
                0xFF121418.toInt(), 0xFFB0BEC5.toInt(),
                0xFFE4E9EE.toInt(),
                if (component.programmable) 2.0f else 1.5f,
                if (component.programmable) 1.6f else 0.9f,
                if (component.programmable) "MCU" else "IC",
            )
            CircuitCategory.ISOLATION -> ComponentAppearance(
                BodyStyle.DIP, 0xFF14161A.toInt(), 0xFFB0BEC5.toInt(),
                0xFFE4E9EE.toInt(), 1.5f, 0.9f, "ISO",
            )
            CircuitCategory.SENSOR -> ComponentAppearance(
                BodyStyle.MODULE, 0xFF173A2B.toInt(), 0xFFC8A24A.toInt(),
                0xFFE4F5E9.toInt(), 1.3f, 0.9f, "SNS",
            )
            CircuitCategory.ELECTROMECHANICAL -> if (name.startsWith("relay")) {
                ComponentAppearance(
                    BodyStyle.RELAY, 0xFF155A8A.toInt(), 0xFFB8D8EC.toInt(),
                    0xFFEAF6FF.toInt(), 1.5f, 1.1f, "RLY",
                )
            } else {
                ComponentAppearance(
                    BodyStyle.CONNECTOR, 0xFFE8E4DA.toInt(), 0xFFC9A227.toInt(),
                    0xFF3C3A33.toInt(), 1.5f, 0.75f, "CONN",
                )
            }
        }
    }
}

/**
 * The values the UI needs to draw one component's pins at any size.
 *
 * [pinPoint] returns normalised coordinates in -0.5..0.5 for the body; the pages multiply them by
 * the body rectangle. Keeping this shared is what makes the on-board pins and the enlarged popup
 * pins line up with the wires.
 */
fun ComponentPin.normalisedPoint(): Pair<Float, Float> = x to y
