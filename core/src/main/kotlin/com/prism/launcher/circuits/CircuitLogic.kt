package com.prism.launcher.circuits

import kotlin.math.PI
import kotlin.math.sin

/**
 * Digital logic on top of the analog power model.
 *
 * Gates, logic inputs and signal generators drive their output pin's net HIGH or LOW; everything
 * else only reads nets. The evaluation is a fixed-point iteration over nets (union-find of the
 * wires), so a chain of gates settles in as many passes as it is deep -- the same answer a
 * combinational netlist simulator gives, without modelling propagation delay.
 */
enum class LogicFunction(val label: String, val symbol: String, val minInputs: Int) {
    BUFFER("Buffer", "BUF", 1),
    NOT("NOT", "NOT", 1),
    AND("AND", "AND", 2),
    OR("OR", "OR", 2),
    NAND("NAND", "NAND", 2),
    NOR("NOR", "NOR", 2),
    XOR("XOR", "XOR", 2),
    XNOR("XNOR", "XNOR", 2);

    fun apply(inputs: List<Boolean>): Boolean = when (this) {
        BUFFER -> inputs.firstOrNull() ?: false
        NOT -> !(inputs.firstOrNull() ?: false)
        AND -> inputs.all { it }
        OR -> inputs.any { it }
        NAND -> !inputs.all { it }
        NOR -> !inputs.any { it }
        XOR -> inputs.count { it } % 2 == 1
        XNOR -> inputs.count { it } % 2 == 0
    }
}

/** The shape a signal generator produces. */
enum class Waveform(val label: String, val short: String) {
    SQUARE("Square", "SQW"),
    SINE("Sine", "SIN"),
    TRIANGLE("Triangle", "TRI"),
    SAWTOOTH("Sawtooth", "SAW"),
    PULSE("Pulse", "PLS"),
    NOISE("Noise", "NSE");

    /** Normalised output 0..1 at [phase] (cycles). */
    fun level(phase: Double): Double {
        val p = phase - kotlin.math.floor(phase)
        return when (this) {
            SQUARE -> if (p < 0.5) 1.0 else 0.0
            SINE -> 0.5 + 0.5 * sin(2 * PI * p)
            TRIANGLE -> if (p < 0.5) p * 2 else 2 - p * 2
            SAWTOOTH -> p
            PULSE -> if (p < 0.1) 1.0 else 0.0
            NOISE -> ((kotlin.math.floor(phase * 37).toLong() * 1103515245L + 12345L) ushr 16 and 0x7FFF) / 32767.0
        }
    }
}

/** How many inputs a gate part has, from its type ("3-Input AND Gates") or its function. */
fun logicInputsOf(component: CircuitComponent): Int {
    val logic = component.logic ?: return 0
    Regex("(\\d)-Input").find(component.typeName)?.let { return it.groupValues[1].toInt() }
    return logic.minInputs
}

/** The result of settling every logic net. */
data class LogicState(
    /** Net root key -> level, for nets something drives. */
    val nets: Map<String, Boolean>,
    /** Node keys (pins) that are driven HIGH; these count as energised nets for the power model. */
    val highNodes: Set<String>,
    /** Logic part id -> its output level. */
    val outputs: Map<String, Boolean>,
    /** Signal generator id -> instantaneous normalised level. */
    val signals: Map<String, Double>,
)

object CircuitLogic {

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

    fun isLogicPart(component: CircuitComponent): Boolean =
        component.logic != null || component.archetype == ComponentArchetype.LOGIC_INPUT ||
            component.archetype == ComponentArchetype.SIGNAL_SOURCE

    /**
     * Settles the logic of [session] at [timeSeconds]. [powered] says which parts have their
     * supply; an unpowered gate drives nothing (its output floats), exactly like a real chip.
     */
    fun evaluate(session: CircuitSession, powered: Set<String>, timeSeconds: Double): LogicState {
        val logicParts = session.placed.filter { isLogicPart(it.component) }
        if (logicParts.isEmpty()) return LogicState(emptyMap(), emptySet(), emptyMap(), emptyMap())

        val nets = Nets()
        session.wires.forEach { nets.union(it.from.key, it.to.key) }

        // Supply nets: a source's positive terminal is HIGH, its negative/ground terminal LOW.
        val fixed = HashMap<String, Boolean>()
        session.placed.filter { it.component.archetype == ComponentArchetype.POWER_SOURCE }.forEach { source ->
            CircuitPins.pinsFor(source.component).forEach { pin ->
                val root = nets.find(CircuitNode.Pin(source.id, pin.id).key)
                when (pin.role) {
                    PinRole.POWER -> fixed[root] = true
                    PinRole.GROUND -> fixed[root] = false
                    else -> Unit
                }
            }
        }
        // Rails need no rule of their own: a rail wired to a supply terminal is already that
        // terminal's net, and an unwired rail drives nothing.

        val signals = HashMap<String, Double>()
        val outputs = HashMap<String, Boolean>()
        var levels: Map<String, Boolean> = fixed
        // Combinational settling: at most one pass per gate level, bounded for feedback loops.
        repeat(logicParts.size + 2) {
            val next = HashMap(fixed)
            logicParts.forEach { part ->
                if (part.id !in powered) return@forEach
                val pins = CircuitPins.pinsFor(part.component)
                val out = pins.firstOrNull { it.role == PinRole.OUTPUT } ?: return@forEach
                val level: Boolean = when {
                    part.component.archetype == ComponentArchetype.LOGIC_INPUT -> session.switches[part.id] ?: false
                    part.component.archetype == ComponentArchetype.SIGNAL_SOURCE -> {
                        val wave = part.component.waveform ?: Waveform.SQUARE
                        // 1 Hz for the visible animation; real parts are faster, but a frame-rate
                        // square wave is what makes an LED on it blink where a user can see it.
                        val value = wave.level(timeSeconds * signalHz(part.component))
                        signals[part.id] = value
                        value >= 0.5
                    }
                    else -> {
                        val inputs = pins.filter { it.role == PinRole.SIGNAL }
                            .map { levels[nets.find(CircuitNode.Pin(part.id, it.id).key)] ?: false }
                        part.component.logic!!.apply(inputs)
                    }
                }
                outputs[part.id] = level
                val root = nets.find(CircuitNode.Pin(part.id, out.id).key)
                // A supply net is not overridden by a gate tied to it.
                if (root !in fixed) next[root] = level
            }
            if (next == levels) return@repeat
            levels = next
        }

        val highNodes = HashSet<String>()
        session.wires.forEach { wire ->
            listOf(wire.from.key, wire.to.key).forEach { key -> if (levels[nets.find(key)] == true) highNodes += key }
        }
        logicParts.forEach { part ->
            if (outputs[part.id] == true) {
                CircuitPins.pinsFor(part.component).filter { it.role == PinRole.OUTPUT }
                    .forEach { highNodes += CircuitNode.Pin(part.id, it.id).key }
            }
        }
        return LogicState(levels, highNodes, outputs, signals)
    }

    fun signalHz(component: CircuitComponent): Double {
        val name = component.name.uppercase()
        Regex("(\\d+(?:\\.\\d+)?)HZ").find(name)?.let { return it.groupValues[1].toDouble().coerceIn(0.1, 4.0) }
        return 1.0
    }
}
