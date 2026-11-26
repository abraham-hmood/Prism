package com.prism.launcher.circuits

import java.util.ArrayDeque

/**
 * What a component physically shows when the circuit is running.
 *
 * `active` is the electrical fact; `level` is how strongly the output is driven. A red LED on a
 * 1.5 V supply is electrically connected but does not light, which is why those two are separate.
 */
enum class CircuitOutputKind { LED, DISPLAY, LASER, OPTICAL_PICKUP, SUPPLY, RELAY, SPASER, PHOTODIODE, PHASE_CHANGE }

data class CircuitOutputState(
    val kind: CircuitOutputKind,
    val active: Boolean,
    val level: Float,
    val voltage: Double,
    val text: String,
    val color: Int,
    val spaser: SpaserSpec? = null,
    /** Drive current in amps, used by lasers, OPUs, LEDs and the live readout. */
    val current: Double = 0.0,
    /** Text and vector drawing commands from a connected programmable part. */
    val display: DisplayFeed? = null,
)

data class SpaserLink(
    val emitterId: String,
    val receiverId: String,
    val band: SpaserBand,
    val field: SpaserField,
    val distanceHoles: Double,
)

/**
 * One consistent snapshot of the live circuit.
 *
 * There is deliberately no "run" action: the pages call this every frame, so connecting a wire
 * changes the outputs and the electron animation on the next frame.
 */
data class CircuitSimulation(
    val power: CircuitPower,
    val outputs: Map<String, CircuitOutputState>,
    /** Wire id -> +1 when electrons travel from -> to, -1 when they travel to -> from. */
    val electronFlow: Map<String, Int>,
    /** Active near/far-field optical links from SPASER emitters to harvesters. */
    val spaserLinks: List<SpaserLink> = emptyList(),
    /** Settled digital levels: gates, switches and signal generators. */
    val logic: LogicState = LogicState(emptyMap(), emptySet(), emptyMap(), emptyMap()),
) {
    fun outputFor(componentId: String): CircuitOutputState? = outputs[componentId]
    fun directionFor(wire: CircuitWire): Int = electronFlow[wire.id] ?: 0
}

/**
 * One frame of the live circuit at [timeSeconds] (signal generators are periodic in it).
 *
 * Logic settles first, on the supply alone: which gates have power decides which outputs are
 * driven, and a driven-HIGH output then energises its net for the power model -- that is what makes
 * an LED on a gate's output light exactly when the output is 1.
 */
fun CircuitSession.simulate(timeSeconds: Double = 0.0): CircuitSimulation {
    val supplyOnly = power()
    val logic = CircuitLogic.evaluate(this, supplyOnly.poweredComponents, timeSeconds)
    val initialPower = if (logic.highNodes.isEmpty()) supplyOnly else power(drivenHigh = logic.highNodes)
    val initialOutputs = outputsFor(initialPower, logic, timeSeconds)
    val links = spaserLinks(initialOutputs)
    val harvested = links.map { it.receiverId }.toSet()
    val power = if (harvested.isEmpty()) initialPower else power(harvested, logic.highNodes)
    val baseOutputs = outputsFor(power, logic, timeSeconds)
    val linked = links.map { it.receiverId }.toSet()
    val outputs = baseOutputs.mapValues { (id, state) ->
        when {
            state.spaser?.mode == SpaserMode.RECEIVER ->
                if (id in linked) state.copy(active = true, level = 1f, voltage = 0.9, text = "HARVEST")
                else state.copy(active = false, level = 0f, text = "")
            state.kind == CircuitOutputKind.PHOTODIODE ->
                state.copy(active = id in linked, level = if (id in linked) 1f else 0f, voltage = if (id in linked) 0.62 else 0.0, text = if (id in linked) "LIGHT" else "")
            state.kind == CircuitOutputKind.PHASE_CHANGE ->
                state.copy(active = id in linked, level = if (id in linked) 1f else 0f, text = if (id in linked) "SET" else "")
            else -> state
        }
    }
    val withLogic = outputs + logic.outputs.mapNotNull { (id, high) ->
        val part = placedById(id) ?: return@mapNotNull null
        if (id in outputs) return@mapNotNull null
        val signal = logic.signals[id]
        id to CircuitOutputState(
            kind = CircuitOutputKind.SUPPLY,
            active = high,
            level = (signal ?: if (high) 1.0 else 0.0).toFloat(),
            voltage = if (high) power.voltage else 0.0,
            text = part.component.waveform?.short ?: if (high) "1" else "0",
            color = CircuitVisuals.appearance(part.component).accentColor,
        )
    }.toMap()
    return CircuitSimulation(power, withLogic, electronDirections(power), links, logic)
}

private fun CircuitSession.outputsFor(
    power: CircuitPower,
    logic: LogicState,
    timeSeconds: Double,
): Map<String, CircuitOutputState> =
    placed.mapNotNull { part ->
        val display = if (part.component.archetype == ComponentArchetype.DISPLAY) {
            CircuitDisplays.feedFor(this, part, power, logic, timeSeconds)
        } else null
        outputFor(part, power, display)?.let { part.id to it }
    }.toMap()

private fun CircuitSession.spaserLinks(
    outputs: Map<String, CircuitOutputState>,
): List<SpaserLink> {
    val emitters = placed.filter { part ->
        val output = outputs[part.id] ?: return@filter false
        if (!output.active) return@filter false
        val spec = part.component.spaser
        when {
            output.kind == CircuitOutputKind.SPASER ->
                spec?.mode == SpaserMode.EMITTER && spec.facing == SpaserFacing.COMPONENTS
            output.kind == CircuitOutputKind.LASER -> true
            else -> false
        }
    }
    val receivers = placed.filter { part ->
        val spec = part.component.spaser
        (spec?.mode == SpaserMode.RECEIVER && spec.facing == SpaserFacing.COMPONENTS) ||
            isPhotodiode(part.component) || isPhaseChange(part.component)
    }
    if (emitters.isEmpty() || receivers.isEmpty()) return emptyList()
    return receivers.mapNotNull { receiver ->
        val receiverSpec = receiver.component.spaser
        emitters.mapNotNull { emitter ->
            val emitterSpec = emitter.component.spaser
            val band = emitterSpec?.band ?: laserBand(emitter.component)
            val field = emitterSpec?.field ?: SpaserField.FAR
            if (receiverSpec != null && (receiverSpec.band != band || receiverSpec.field != field)) {
                return@mapNotNull null
            }
            val distance = kotlin.math.hypot(
                (emitter.hole.column - receiver.hole.column).toDouble(),
                (emitter.hole.row - receiver.hole.row).toDouble(),
            )
            val reach = when {
                emitterSpec?.field == SpaserField.NEAR -> 5.0
                emitterSpec == null -> 12.0
                else -> 14.0
            }
            if (distance > reach) null else SpaserLink(
                emitterId = emitter.id,
                receiverId = receiver.id,
                band = band,
                field = field,
                distanceHoles = distance,
            )
        }.minByOrNull { it.distanceHoles }
    }
}

private fun isPhotodiode(component: CircuitComponent): Boolean =
    component.typeName.contains("photodiode", ignoreCase = true)

private fun isPhaseChange(component: CircuitComponent): Boolean =
    component.typeName.contains("phase-change", ignoreCase = true) ||
        component.typeName.contains("phase change", ignoreCase = true)

private fun laserBand(component: CircuitComponent): SpaserBand {
    val name = component.typeName.lowercase()
    return when {
        "ir" in name || "infrared" in name -> SpaserBand.INFRARED
        "uv" in name || "ultraviolet" in name -> SpaserBand.ULTRAVIOLET
        else -> SpaserBand.VISIBLE
    }
}

private fun outputFor(
    part: PlacedCircuitComponent,
    power: CircuitPower,
    displayFeed: DisplayFeed?,
): CircuitOutputState? {
    val spaser = part.component.spaser
    if (spaser != null) {
        val emitter = spaser.mode == SpaserMode.EMITTER
        val current = spaserCurrent(part, power)
        val active = emitter && power.isPowered(part.id) && current >= 0.002
        return CircuitOutputState(
            kind = CircuitOutputKind.SPASER,
            active = active,
            level = if (active) 1f else 0f,
            voltage = power.voltage,
            text = if (emitter && active) spaser.band.short else "",
            color = spaserBandColor(spaser.band),
            spaser = spaser,
            current = current,
        )
    }
    val kind = outputKind(part.component) ?: return null
    val powered = power.isPowered(part.id) && power.voltage > 0.0
    val color = CircuitVisuals.appearance(part.component).accentColor
    val current = when (kind) {
        CircuitOutputKind.LED -> ledCurrent(part.component, powered, power.voltage)
        CircuitOutputKind.LASER -> driveCurrent(part, power, 1.9, 33.0, 0.12)
        CircuitOutputKind.OPTICAL_PICKUP -> driveCurrent(part, power, 2.1, 12.0, 0.18)
        CircuitOutputKind.DISPLAY -> if (powered) 0.018 else 0.0
        CircuitOutputKind.RELAY -> if (powered) (power.voltage / 220.0).coerceAtMost(0.08) else 0.0
        CircuitOutputKind.SUPPLY -> 0.0
        CircuitOutputKind.SPASER, CircuitOutputKind.PHOTODIODE, CircuitOutputKind.PHASE_CHANGE -> 0.0
    }
    val active = when (kind) {
        CircuitOutputKind.LED -> powered && ledLevel(part.component, true, power.voltage) > 0f
        CircuitOutputKind.LASER -> current >= 0.015
        CircuitOutputKind.OPTICAL_PICKUP -> current >= 0.025
        CircuitOutputKind.DISPLAY -> powered
        CircuitOutputKind.RELAY -> current >= 0.005
        CircuitOutputKind.SUPPLY -> power.isPowered
        CircuitOutputKind.SPASER, CircuitOutputKind.PHOTODIODE, CircuitOutputKind.PHASE_CHANGE -> false
    }
    val level = when (kind) {
        CircuitOutputKind.LED -> ledLevel(part.component, powered, power.voltage)
        CircuitOutputKind.DISPLAY -> if (powered) 1f else 0f
        CircuitOutputKind.LASER -> ((current - 0.015) / 0.065).toFloat().coerceIn(0f, 1f)
        CircuitOutputKind.OPTICAL_PICKUP -> ((current - 0.025) / 0.075).toFloat().coerceIn(0f, 1f)
        CircuitOutputKind.SUPPLY -> 0.85f
        CircuitOutputKind.RELAY -> if (active) 1f else 0f
        CircuitOutputKind.SPASER, CircuitOutputKind.PHOTODIODE, CircuitOutputKind.PHASE_CHANGE -> 0f
    }
    val text = when (kind) {
        CircuitOutputKind.DISPLAY -> if (powered) displayFeed?.text.orEmpty() else ""
        CircuitOutputKind.SUPPLY -> {
            val volts = powerSpecOf(part.component)?.voltage ?: 0.0
            "%.1fV".format(volts)
        }
        else -> ""
    }
    return CircuitOutputState(
        kind = kind,
        active = active,
        level = level,
        voltage = power.voltage,
        text = text,
        color = color,
        current = current,
        display = displayFeed,
    )
}

private fun driveCurrent(
    part: PlacedCircuitComponent,
    power: CircuitPower,
    forwardVoltage: Double,
    seriesOhms: Double,
    limitAmps: Double,
): Double {
    if (!power.isPowered(part.id) || power.voltage <= forwardVoltage) return 0.0
    return ((power.voltage - forwardVoltage) / seriesOhms).coerceAtMost(limitAmps)
}

private fun spaserCurrent(part: PlacedCircuitComponent, power: CircuitPower): Double =
    driveCurrent(part, power, 1.8, 18.0, 0.12)

private fun ledCurrent(component: CircuitComponent, powered: Boolean, voltage: Double): Double {
    if (!powered) return 0.0
    val forward = ledForward(component)
    if (voltage <= forward) return 0.0
    return ((voltage - forward) / 180.0).coerceAtMost(0.05)
}

private fun ledForward(component: CircuitComponent): Double {
    val name = component.name.lowercase()
    return when {
        "red" in name || "ir" in name -> 1.8
        "green" in name || "amber" in name || "yellow" in name -> 2.0
        "blue" in name || "white" in name -> 3.0
        "uv" in name -> 3.4
        else -> 2.0
    }
}

private fun outputKind(component: CircuitComponent): CircuitOutputKind? {
    val style = CircuitVisuals.appearance(component).style
    val type = component.typeName.lowercase()
    return when {
        type.contains("photodiode") -> CircuitOutputKind.PHOTODIODE
        type.contains("phase-change") || type.contains("phase change") -> CircuitOutputKind.PHASE_CHANGE
        style == BodyStyle.LED_DOME || style == BodyStyle.LED_STRIP -> CircuitOutputKind.LED
        style == BodyStyle.DISPLAY || style == BodyStyle.OLED_PANEL -> CircuitOutputKind.DISPLAY
        style == BodyStyle.SPASER -> CircuitOutputKind.SPASER
        style == BodyStyle.LASER_CAN &&
            ("laser" in type || "vcsel" in type) -> CircuitOutputKind.LASER
        style == BodyStyle.OPU -> CircuitOutputKind.OPTICAL_PICKUP
        style == BodyStyle.BENCH_SUPPLY -> CircuitOutputKind.SUPPLY
        style == BodyStyle.RELAY -> CircuitOutputKind.RELAY
        else -> null
    }
}

/**
 * A real LED has a forward voltage. Below it there is effectively no light, and above it the
 * brightness rises quickly. The exact threshold is chosen from the colour the catalogue gives it.
 */
private fun ledLevel(component: CircuitComponent, active: Boolean, voltage: Double): Float {
    if (!active) return 0f
    val forward = ledForward(component)
    if (voltage < forward) return 0f
    return ((voltage - forward) / 1.8 + 0.45).toFloat().coerceIn(0.35f, 1f)
}

/**
 * Electron direction across every wire.
 *
 * Electrons leave the source's negative terminal and travel through the external circuit to its
 * positive terminal, the reverse of conventional current. A BFS from the negative terminals over
 * wires and powered component bodies gives the external path without crossing through the source
 * itself. The parent edge of that BFS is the direction for wires on the path; wires that are not
 * on the tree are oriented by their endpoint distance from the negative rail.
 */
private fun CircuitSession.electronDirections(power: CircuitPower): Map<String, Int> {
    if (!power.isPowered) return emptyMap()

    val adjacency = HashMap<String, MutableSet<String>>()
    fun link(a: String, b: String) {
        if (a == b) return
        adjacency.getOrPut(a) { linkedSetOf() }.add(b)
        adjacency.getOrPut(b) { linkedSetOf() }.add(a)
    }

    wires.forEach { link(it.from.key, it.to.key) }

    val sources = placed.filter { it.component.archetype == ComponentArchetype.POWER_SOURCE }
    val sourceIds = sources.map { it.id }.toSet()
    placed
        .filter { it.id !in sourceIds && power.isPowered(it.id) }
        .forEach { part ->
            val pinKeys = CircuitPins.pinsFor(part.component)
                .map { CircuitNode.Pin(part.id, it.id).key }
            pinKeys.zipWithNext(::link)
        }

    val negativeStarts = sources.flatMap { source ->
        CircuitPins.pinsFor(source.component)
            .filter { it.role == PinRole.GROUND || it.id == "v_minus" }
            .map { CircuitNode.Pin(source.id, it.id).key }
    }.toSet()
    if (negativeStarts.isEmpty()) return emptyMap()

    val distance = HashMap<String, Int>()
    val parent = HashMap<String, String>()
    val queue = ArrayDeque<String>()
    negativeStarts.forEach { key ->
        if (distance.put(key, 0) == null) queue.add(key)
    }
    while (queue.isNotEmpty()) {
        val key = queue.removeFirst()
        val nextDistance = (distance[key] ?: 0) + 1
        adjacency[key].orEmpty().forEach { next ->
            if (next !in distance) {
                distance[next] = nextDistance
                parent[next] = key
                queue.add(next)
            }
        }
    }

    val directions = HashMap<String, Int>(wires.size)
    wires.forEach { wire ->
        val from = wire.from.key
        val to = wire.to.key
        val direction = when {
            parent[to] == from -> 1
            parent[from] == to -> -1
            else -> {
                val a = distance[from]
                val b = distance[to]
                when {
                    a == null || b == null || a == b -> 0
                    a < b -> 1
                    else -> -1
                }
            }
        }
        if (direction != 0) directions[wire.id] = direction
    }
    return directions
}
