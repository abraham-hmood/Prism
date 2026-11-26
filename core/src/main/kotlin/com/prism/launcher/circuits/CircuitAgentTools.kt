package com.prism.launcher.circuits

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject

/**
 * The Circuit tools a model can call.
 *
 * Every tool edits [CircuitWorkspace], the same session an open Circuits page reads, so asking an
 * agent to "add an LED and wire it to VCC" actually changes what the user sees. The library tools
 * use the same ten examples and user/AI circuits as the start screen; nothing has a second,
 * hidden store.
 */
object CircuitAgentTools {

    const val MAKE_CIRCUIT = "make_circuit"
    const val ADD_COMPONENT = "add_component"
    const val LIST_COMPONENTS = "list_components"
    const val ADD_WIRES = "add_wires"
    const val REMOVE_COMPONENT = "remove_component"
    const val MOVE_COMPONENT = "move_component"
    const val CONNECT_PINS = "connect_pins"
    const val CONNECT_RAIL = "connect_rail"
    const val REMOVE_WIRE = "remove_wire"
    const val DESCRIBE_CIRCUIT = "describe_circuit"
    const val CHECK_POWER = "check_power"
    const val SET_METER_PROBES = "set_meter_probes"
    const val LIST_CIRCUITS = "list_circuits"
    const val LOAD_CIRCUIT = "load_circuit"
    const val SAVE_CIRCUIT = "save_circuit"
    const val DELETE_CIRCUIT = "delete_circuit"
    const val LIST_EXAMPLE_CIRCUITS = "list_example_circuits"
    const val EXPORT_CIRCUIT = "export_circuit"
    const val SEARCH_COMPONENTS = "search_circuit_components"

    val ALL_IDS: Set<String> = setOf(
        MAKE_CIRCUIT,
        ADD_COMPONENT,
        LIST_COMPONENTS,
        ADD_WIRES,
        REMOVE_COMPONENT,
        MOVE_COMPONENT,
        CONNECT_PINS,
        CONNECT_RAIL,
        REMOVE_WIRE,
        DESCRIBE_CIRCUIT,
        CHECK_POWER,
        SET_METER_PROBES,
        LIST_CIRCUITS,
        LOAD_CIRCUIT,
        SAVE_CIRCUIT,
        DELETE_CIRCUIT,
        LIST_EXAMPLE_CIRCUITS,
        EXPORT_CIRCUIT,
        SEARCH_COMPONENTS,
    )

    fun execute(id: String, args: JSONObject): String = when (id) {
        MAKE_CIRCUIT -> makeCircuit(args)
        ADD_COMPONENT -> addComponent(args)
        LIST_COMPONENTS -> listComponents(args)
        ADD_WIRES -> addWires(args)
        REMOVE_COMPONENT -> removeComponent(args)
        MOVE_COMPONENT -> moveComponent(args)
        CONNECT_PINS -> connectPins(args)
        CONNECT_RAIL -> connectRail(args)
        REMOVE_WIRE -> removeWire(args)
        DESCRIBE_CIRCUIT -> describeCircuit(args)
        CHECK_POWER -> checkPower(args)
        SET_METER_PROBES -> setMeterProbes(args)
        LIST_CIRCUITS -> listCircuits()
        LOAD_CIRCUIT -> loadCircuit(args)
        SAVE_CIRCUIT -> saveCircuit(args)
        DELETE_CIRCUIT -> deleteCircuit(args)
        LIST_EXAMPLE_CIRCUITS -> listExamples()
        EXPORT_CIRCUIT -> exportCircuit(args)
        SEARCH_COMPONENTS -> searchComponents(args)
        else -> "Error: unknown circuit tool '$id'"
    }

    private data class Context(
        val name: String,
        val session: CircuitSession,
        val projectId: String?,
    )

    private fun context(args: JSONObject): Context? {
        val query = args.optString("circuit", "").trim()
        if (query.isNotEmpty()) {
            val project = CircuitLibrary.find(query) ?: return null
            CircuitWorkspace.set(project.session, project.name, project.id)
        }
        return Context(CircuitWorkspace.name, CircuitWorkspace.session, CircuitWorkspace.projectId)
    }

    private fun commit(session: CircuitSession, context: Context, name: String = context.name) {
        CircuitWorkspace.set(session, name, context.projectId)
        context.projectId?.let { CircuitLibrary.update(it, session) }
    }

    private fun missingCircuit(args: JSONObject): String {
        val query = args.optString("circuit", "").trim()
        return "Error: no circuit called '$query'. Use $LIST_CIRCUITS to see the library."
    }

    // ── Creation and editing ───────────────────────────────────────────────────────────────

    private fun makeCircuit(args: JSONObject): String {
        val name = args.optString("name", "").trim()
        if (name.isEmpty()) return "Error: name is required."

        var session = CircuitSession()
        val aliases = mutableMapOf<String, String>()
        val problems = mutableListOf<String>()
        val parts = args.optJSONArray("parts")
        if (parts != null) {
            for (index in 0 until parts.length()) {
                val obj = parts.optJSONObject(index) ?: continue
                val typeQuery = obj.optString("type", obj.optString("type_id", "")).trim()
                val type = resolveType(typeQuery)
                if (type == null) {
                    problems += "component $index: no type matches '$typeQuery'"
                    continue
                }
                val component = resolveComponent(type, obj.optString("part", ""))
                val column = obj.optInt("column", obj.optInt("col", 0))
                val row = obj.optInt("row", 0)
                val requested = obj.optString("key", obj.optString("id", "")).trim()
                val id = uniqueId(
                    session,
                    requested.ifBlank { "${component.typeId}/${component.name}@$column:$row" },
                )
                session = session.place(id, component, BoardHole(column, row))
                if (requested.isNotEmpty()) aliases[requested] = id
                aliases.getOrPut(component.name) { id }
            }
        }

        val wires = args.optJSONArray("wires")
        if (wires != null) {
            for (index in 0 until wires.length()) {
                val obj = wires.optJSONObject(index) ?: continue
                val next = addWire(session, obj, aliases)
                if (next == null) {
                    problems += "wire $index: endpoints must name a hole, a rail, or a placed pin"
                } else {
                    session = next
                }
            }
        }

        val summary = args.optString("description", "").trim()
            .ifBlank { "AI-built circuit with ${session.placed.size} components." }
        val saved = CircuitLibrary.save(name, session, summary, author = "AI")
        CircuitWorkspace.set(saved.session, saved.name, saved.id)
        val power = saved.session.power()
        val note = if (problems.isEmpty()) "" else "\nSkipped: " + problems.joinToString("; ")
        return "Created circuit ${saved.name} (${saved.id}) with ${saved.session.placed.size} " +
            "components and ${saved.session.wires.size} wires. ${powerLine(power)}$note"
    }

    private fun addComponent(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val typeQuery = args.optString("type", args.optString("type_id", "")).trim()
        if (typeQuery.isEmpty()) return "Error: type is required."
        val type = resolveType(typeQuery)
            ?: return "Error: no component type matches '$typeQuery'. Try $SEARCH_COMPONENTS."
        val component = resolveComponent(type, args.optString("part", ""))
        val column = args.optInt("column", args.optInt("col", 0))
        val row = args.optInt("row", 0)
        val requested = args.optString("id", "").trim()
        val id = uniqueId(
            ctx.session,
            requested.ifBlank { "${component.typeId}/${component.name}@$column:$row" },
        )
        val session = ctx.session.place(id, component, BoardHole(column, row))
        commit(session, ctx)
        return "Added ${component.name} (${component.typeName}) at ${BoardHole(column, row).label} " +
            "with id $id. Circuit now has ${session.placed.size} components and ${session.wires.size} wires."
    }

    private fun listComponents(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        if (ctx.session.placed.isEmpty()) return "Circuit ${ctx.name} has no components yet."
        val power = ctx.session.power()
        val sb = StringBuilder()
        sb.append("Circuit ${ctx.name}: ${ctx.session.placed.size} components, ")
            .append(ctx.session.wires.size).append(" wires. ")
            .append(if (power.isPowered) "Powered at ${formatVolts(power.voltage)}." else "Unpowered.")
            .append('\n')
        ctx.session.placed.forEach { part ->
            sb.append("- ").append(part.id)
                .append("  ").append(part.component.name)
                .append(" (").append(part.component.typeName).append(")")
                .append(" @ ").append(part.hole.label)
                .append(if (power.isPowered(part.id)) "  powered" else "  unpowered")
                .append('\n')
        }
        return trim(sb.toString())
    }

    private fun addWires(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val wires = args.optJSONArray("wires") ?: return "Error: wires is required."
        var session = ctx.session
        var added = 0
        val problems = mutableListOf<String>()
        for (index in 0 until wires.length()) {
            val obj = wires.optJSONObject(index) ?: continue
            val before = session.wires.size
            val next = addWire(session, obj, emptyMap())
            if (next == null) {
                problems += "wire $index is not a valid endpoint pair"
            } else {
                session = next
                if (session.wires.size > before) added++
            }
        }
        commit(session, ctx)
        val note = if (problems.isEmpty()) "" else " Skipped: " + problems.joinToString("; ")
        return "Added $added wire(s) to ${ctx.name}; it now has ${session.wires.size}.$note"
    }

    private fun removeComponent(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val query = args.optString("component", args.optString("id", "")).trim()
        if (query.isEmpty()) return "Error: component is required."
        val part = findPlaced(ctx.session, query)
            ?: return "Error: no placed component matches '$query'."
        val session = ctx.session.remove(part.id)
        commit(session, ctx)
        return "Removed ${part.component.name} ($part.id) and any wires on its pins. " +
            "${session.placed.size} components and ${session.wires.size} wires remain."
    }

    private fun moveComponent(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val query = args.optString("component", args.optString("id", "")).trim()
        if (query.isEmpty()) return "Error: component is required."
        val part = findPlaced(ctx.session, query)
            ?: return "Error: no placed component matches '$query'."
        val hole = BoardHole(args.optInt("column", args.optInt("col", 0)), args.optInt("row", 0))
        val session = ctx.session.place(part.id, part.component, hole)
        commit(session, ctx)
        return "Moved ${part.component.name} ($part.id) to ${hole.label}. Its pin wires moved with it."
    }

    private fun connectPins(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val firstQuery = args.optString("component_a", args.optString("component", "")).trim()
        val secondQuery = args.optString("component_b", "").trim()
        if (firstQuery.isEmpty() || secondQuery.isEmpty()) {
            return "Error: component_a and component_b are required."
        }
        val first = findPlaced(ctx.session, firstQuery)
            ?: return "Error: no placed component matches '$firstQuery'."
        val second = findPlaced(ctx.session, secondQuery)
            ?: return "Error: no placed component matches '$secondQuery'."
        val firstPin = findPin(first, args.optString("pin_a", ""))
            ?: return "Error: ${first.component.name} has no pin '${args.optString("pin_a", "")}'. Pins: ${pinNames(first)}."
        val secondPin = findPin(second, args.optString("pin_b", ""))
            ?: return "Error: ${second.component.name} has no pin '${args.optString("pin_b", "")}'. Pins: ${pinNames(second)}."
        val session = ctx.session.withWire(
            CircuitNode.Pin(first.id, firstPin.id),
            CircuitNode.Pin(second.id, secondPin.id),
            parseColor(args),
        )
        commit(session, ctx)
        return "Connected ${first.component.name}.${firstPin.label} to " +
            "${second.component.name}.${secondPin.label} (${session.wires.size} wires total)."
    }

    private fun connectRail(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val query = args.optString("component", args.optString("id", "")).trim()
        if (query.isEmpty()) return "Error: component is required."
        val part = findPlaced(ctx.session, query)
            ?: return "Error: no placed component matches '$query'."
        val pin = findPin(part, args.optString("pin", ""))
            ?: return "Error: ${part.component.name} has no pin '${args.optString("pin", "")}'. Pins: ${pinNames(part)}."
        val railText = args.optString("rail", "").trim().lowercase()
        val sideText = args.optString("side", "").trim().lowercase()
        val kind = when {
            railText.startsWith("g") || railText.contains("ground") -> RailKind.GND
            railText.startsWith("v") || railText.contains("power") -> RailKind.VCC
            else -> return "Error: rail must be vcc or gnd."
        }
        val side = when {
            sideText.startsWith("r") -> BoardSide.RIGHT
            sideText.startsWith("l") -> BoardSide.LEFT
            else -> BoardSide.LEFT
        }
        val rail = PowerRail(side, kind)
        val session = ctx.session.withWire(
            CircuitNode.Pin(part.id, pin.id),
            CircuitNode.Rail(rail, part.hole.row),
            parseColor(args),
        )
        commit(session, ctx)
        return "Connected ${part.component.name}.${pin.label} to the ${side.label} ${rail.label} rail " +
            "(${session.wires.size} wires total)."
    }

    private fun removeWire(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val index = args.optInt("index", -1)
        val query = args.optString("wire", args.optString("id", "")).trim()
        val wire = if (index in ctx.session.wires.indices) {
            ctx.session.wires[index]
        } else {
            ctx.session.wires.firstOrNull { it.id.equals(query, true) }
        } ?: return "Error: no wire matches '${if (query.isNotEmpty()) query else index.toString()}'."
        val session = ctx.session.withoutWire(wire.id)
        commit(session, ctx)
        return "Removed ${wire.id}: ${wire.from.describe(ctx.session)} to ${wire.to.describe(ctx.session)}. " +
            "${session.wires.size} wires remain."
    }

    private fun setMeterProbes(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val vccColumn = args.optInt("vcc_column", args.optInt("vcc_col", Int.MIN_VALUE))
        val vccRow = args.optInt("vcc_row", Int.MIN_VALUE)
        val gndColumn = args.optInt("gnd_column", args.optInt("gnd_col", Int.MIN_VALUE))
        val gndRow = args.optInt("gnd_row", Int.MIN_VALUE)
        if (vccColumn == Int.MIN_VALUE || vccRow == Int.MIN_VALUE ||
            gndColumn == Int.MIN_VALUE || gndRow == Int.MIN_VALUE
        ) {
            return "Error: vcc_column, vcc_row, gnd_column and gnd_row are all required."
        }
        val session = ctx.session
            .withVcc(BoardHole(vccColumn, vccRow))
            .withGnd(BoardHole(gndColumn, gndRow))
        commit(session, ctx)
        val reading = session.reading(MeterMode.VOLTAGE)
        return "Meter probes set: VCC ${BoardHole(vccColumn, vccRow).label}, " +
            "GND ${BoardHole(gndColumn, gndRow).label}. Voltage reads ${reading?.display ?: "—"}."
    }

    // ── Reading ─────────────────────────────────────────────────────────────────────────────

    private fun describeCircuit(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val power = ctx.session.power()
        val sb = StringBuilder()
        sb.append("Circuit: ").append(ctx.name).append('\n')
        sb.append(ctx.session.placed.size).append(" components, ")
            .append(ctx.session.wires.size).append(" wires, ")
            .append(power.sources).append(" power source(s).\n")
        sb.append(powerLine(power)).append('\n')
        if (ctx.session.placed.isNotEmpty()) {
            sb.append("Components:\n")
            ctx.session.placed.forEach { part ->
                sb.append("- ").append(part.id).append(": ").append(part.component.name)
                    .append(" (").append(part.component.typeName).append(") at ")
                    .append(part.hole.label)
                    .append(if (power.isPowered(part.id)) ", powered" else ", unpowered")
                    .append('\n')
            }
        }
        if (ctx.session.wires.isNotEmpty()) {
            sb.append("Wires:\n")
            ctx.session.wires.forEach { wire ->
                sb.append("- ").append(wire.id).append(": ")
                    .append(wire.from.describe(ctx.session)).append(" -> ")
                    .append(wire.to.describe(ctx.session)).append('\n')
            }
        }
        return trim(sb.toString())
    }

    private fun checkPower(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val power = ctx.session.power()
        val sb = StringBuilder()
        sb.append("Circuit ").append(ctx.name).append(" is ")
            .append(if (power.isPowered) "POWERED" else "UNPOWERED").append(".\n")
        sb.append("Sources: ").append(power.sources).append(" placed, ")
            .append(power.connectedSources).append(" connected to a complete net pair.\n")
        sb.append("Supply voltage: ").append(formatVolts(power.voltage)).append('\n')
        sb.append("Energised rails: ").append(
            if (power.energizedRails.isEmpty()) "none"
            else power.energizedRails.joinToString { "${it.side.label} ${it.label}" },
        ).append('\n')
        val live = ctx.session.placed.filter { power.isPowered(it.id) }
        val dead = ctx.session.placed.filter { !power.isPowered(it.id) }
        sb.append("Powered components: ").append(
            if (live.isEmpty()) "none" else live.joinToString { "${it.component.name} (${it.id})" },
        ).append('\n')
        if (dead.isNotEmpty()) {
            sb.append("Unpowered components: ").append(
                dead.joinToString { "${it.component.name} (${it.id})" },
            ).append('\n')
        }
        sb.append("A source powers the circuit only when two of its pins sit on different nets; " +
            "each component needs at least one pin on an energised net.")
        return trim(sb.toString())
    }

    private fun listCircuits(): String {
        val examples = CircuitLibrary.examples
        val saved = CircuitLibrary.savedCircuits()
        val sb = StringBuilder()
        sb.append("Example circuits (").append(examples.size).append("):\n")
        examples.forEach { project ->
            sb.append("- ").append(project.id).append("  ").append(project.name)
                .append("  [").append(project.difficulty).append("] ")
                .append(project.session.placed.size).append(" parts\n")
        }
        sb.append("User/AI circuits (").append(saved.size).append("):\n")
        if (saved.isEmpty()) {
            sb.append("- none yet; $SAVE_CIRCUIT saves the active circuit\n")
        } else {
            saved.forEach { project ->
                sb.append("- ").append(project.id).append("  ").append(project.name)
                    .append("  by ").append(project.author)
                    .append(" · ").append(project.session.placed.size).append(" parts")
                    .append(" · ").append(project.session.wires.size).append(" wires\n")
            }
        }
        return trim(sb.toString())
    }

    private fun loadCircuit(args: JSONObject): String {
        val query = args.optString("circuit", args.optString("name", "")).trim()
        if (query.isEmpty()) return "Error: circuit is required."
        val project = CircuitLibrary.find(query)
            ?: return "Error: no circuit called '$query'. Use $LIST_CIRCUITS."
        CircuitWorkspace.set(project.session, project.name, project.id)
        val power = project.session.power()
        return "Loaded ${project.name} (${project.id}): ${project.session.placed.size} components, " +
            "${project.session.wires.size} wires. ${powerLine(power)}"
    }

    private fun saveCircuit(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val name = args.optString("name", ctx.name).trim().ifEmpty { ctx.name }
        val summary = args.optString("description", "").trim()
        val author = args.optString("author", "AI").trim().ifEmpty { "AI" }
        val saved = CircuitLibrary.save(name, ctx.session, summary, author)
        CircuitWorkspace.set(saved.session, saved.name, saved.id)
        return "Saved ${saved.name} (${saved.id}) with ${saved.session.placed.size} components and " +
            "${saved.session.wires.size} wires. It appears under user/AI circuits."
    }

    private fun deleteCircuit(args: JSONObject): String {
        val query = args.optString("circuit", args.optString("name", "")).trim()
        if (query.isEmpty()) return "Error: circuit is required."
        val project = CircuitLibrary.find(query)
            ?: return "Error: no circuit called '$query'."
        if (project.builtIn) return "Error: ${project.name} is a built-in example and cannot be deleted."
        if (!CircuitLibrary.delete(project.id)) return "Error: could not delete ${project.name}."
        if (CircuitWorkspace.projectId == project.id) {
            CircuitWorkspace.set(CircuitWorkspace.session, CircuitWorkspace.name, null)
        }
        return "Deleted ${project.name} (${project.id}) from the user/AI library."
    }

    private fun listExamples(): String {
        val examples = CircuitLibrary.examples
        val sb = StringBuilder("Example circuits (").append(examples.size).append("):\n")
        examples.forEach { project ->
            sb.append("- ").append(project.id).append("  ").append(project.name)
                .append("  [").append(project.difficulty).append("]\n  ")
                .append(project.summary).append('\n')
        }
        return trim(sb.toString())
    }

    private fun exportCircuit(args: JSONObject): String {
        val ctx = context(args) ?: return missingCircuit(args)
        val power = ctx.session.power()
        val root = JSONObject()
        root.put("name", ctx.name)
        root.put("powered", power.isPowered)
        root.put("voltage", power.voltage)
        val parts = JSONArray()
        ctx.session.placed.forEach { part ->
            val obj = JSONObject()
            obj.put("id", part.id)
            obj.put("type", part.component.typeName)
            obj.put("part", part.component.name)
            obj.put("category", part.component.category.name)
            obj.put("column", part.hole.column)
            obj.put("row", part.hole.row)
            obj.put("powered", power.isPowered(part.id))
            parts.put(obj)
        }
        root.put("components", parts)
        val wires = JSONArray()
        ctx.session.wires.forEach { wire ->
            val obj = JSONObject()
            obj.put("id", wire.id)
            obj.put("from", nodeJson(wire.from, ctx.session))
            obj.put("to", nodeJson(wire.to, ctx.session))
            wires.put(obj)
        }
        root.put("wires", wires)
        return root.toString(2)
    }

    private fun searchComponents(args: JSONObject): String {
        val query = args.optString("query", "").trim()
        if (query.isEmpty()) return "Error: query is required."
        val limit = args.optInt("limit", 12).coerceIn(1, 40)
        val matches = CircuitCatalog.matching(query).take(limit)
        if (matches.isEmpty()) return "No component type matches '$query'."
        val sb = StringBuilder("${matches.size} of ${CircuitCatalog.matching(query).size} matching types (limit $limit):\n")
        matches.forEach { type ->
            sb.append("- ").append(type.id).append("  ").append(type.name)
                .append("  [").append(type.category.label).append("]")
            if (type.archetype != ComponentArchetype.GENERIC) {
                sb.append("  ").append(type.archetype.name.lowercase().replace('_', ' '))
            }
            if (type.programmable) sb.append("  programmable")
            sb.append("\n  parts: ")
                .append(type.components(0, 4).joinToString { it.name })
                .append('\n')
        }
        return trim(sb.toString())
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────

    private fun resolveType(query: String): CircuitComponentType? {
        val text = query.trim()
        if (text.isEmpty()) return null
        return CircuitCatalog.allTypes.firstOrNull { it.id.equals(text, true) }
            ?: CircuitCatalog.allTypes.firstOrNull { it.name.equals(text, true) }
            ?: CircuitCatalog.allTypes.firstOrNull { it.name.contains(text, true) }
            ?: CircuitCatalog.matching(text).firstOrNull()
    }

    private fun resolveComponent(type: CircuitComponentType, part: String): CircuitComponent {
        val text = part.trim()
        if (text.isEmpty()) return type.component(0)
        text.toIntOrNull()?.let { return type.component(it.coerceIn(0, type.componentCount - 1)) }
        val index = (0 until type.componentCount).firstOrNull {
            type.component(it).name.equals(text, true)
        }
        return type.component(index ?: 0)
    }

    private fun findPlaced(session: CircuitSession, query: String): PlacedCircuitComponent? {
        val text = query.trim()
        if (text.isEmpty()) return null
        return session.placed.firstOrNull { it.id.equals(text, true) }
            ?: session.placed.firstOrNull { it.component.name.equals(text, true) }
            ?: session.placed.firstOrNull { it.id.startsWith(text, true) }
            ?: session.placed.firstOrNull { it.component.typeName.equals(text, true) }
            ?: session.placed.firstOrNull {
                it.component.name.contains(text, true) || it.component.typeName.contains(text, true)
            }
    }

    private fun findPin(part: PlacedCircuitComponent, query: String): ComponentPin? {
        if (query.isBlank()) return null
        return CircuitPins.pinsFor(part.component).firstOrNull {
            it.id.equals(query, true) || it.label.equals(query, true)
        }
    }

    private fun pinNames(part: PlacedCircuitComponent): String =
        CircuitPins.pinsFor(part.component).joinToString { it.label }

    private fun uniqueId(session: CircuitSession, base: String): String {
        var id = base
        var suffix = 1
        while (session.placed.any { it.id == id }) {
            suffix++
            id = "$base#$suffix"
        }
        return id
    }

    private fun addWire(
        session: CircuitSession,
        obj: JSONObject,
        aliases: Map<String, String>,
    ): CircuitSession? {
        val from = parseEndpoint(session, obj.optJSONObject("from"), aliases) ?: return null
        val to = parseEndpoint(session, obj.optJSONObject("to"), aliases) ?: return null
        if (from.key == to.key) return null
        return session.withWire(from, to, parseColor(obj))
    }

    private fun parseEndpoint(
        session: CircuitSession,
        obj: JSONObject?,
        aliases: Map<String, String>,
    ): CircuitNode? {
        if (obj == null) return null
        return when (obj.optString("kind", obj.optString("endpoint", "")).lowercase()) {
            "hole" -> CircuitNode.Hole(
                BoardHole(
                    obj.optInt("column", obj.optInt("col", 0)),
                    obj.optInt("row", 0),
                ),
            )
            "rail" -> {
                val railText = obj.optString("rail", "vcc").lowercase()
                val kind = if (railText.startsWith("g") || railText.contains("ground")) {
                    RailKind.GND
                } else {
                    RailKind.VCC
                }
                val sideText = obj.optString("side", "left").lowercase()
                val side = if (sideText.startsWith("r")) BoardSide.RIGHT else BoardSide.LEFT
                CircuitNode.Rail(PowerRail(side, kind), obj.optInt("row", 0))
            }
            "pin" -> {
                val raw = obj.optString("component", obj.optString("component_id", ""))
                val placed = findPlaced(session, aliases[raw] ?: raw) ?: return null
                val pin = findPin(placed, obj.optString("pin", obj.optString("pin_id", "")))
                    ?: return null
                CircuitNode.Pin(placed.id, pin.id)
            }
            else -> null
        }
    }

    private fun parseColor(args: JSONObject): Int? {
        val text = args.optString("color", "").trim()
        if (text.isEmpty()) return null
        if (text.startsWith("#")) return text.removePrefix("#").toLongOrNull(16)?.toInt()
        return CircuitWire.PALETTE.firstOrNull {
            it == text.toLongOrNull(16)?.toInt()
        } ?: CircuitWire.PALETTE.firstOrNull {
            text.contains(colorName(it), true)
        }
    }

    private fun colorName(color: Int): String = when (color) {
        0xFFFF6B6B.toInt() -> "red"
        0xFF4ECDC4.toInt() -> "teal"
        0xFFFFD166.toInt() -> "yellow"
        0xFF8B9DFF.toInt() -> "blue"
        0xFF9AE66E.toInt() -> "green"
        0xFFFF9F68.toInt() -> "orange"
        0xFFE28BFF.toInt() -> "violet"
        else -> "cyan"
    }

    private fun nodeJson(node: CircuitNode, session: CircuitSession): JSONObject = when (node) {
        is CircuitNode.Hole -> JSONObject().apply {
            put("kind", "hole")
            put("column", node.hole.column)
            put("row", node.hole.row)
        }
        is CircuitNode.Rail -> JSONObject().apply {
            put("kind", "rail")
            put("side", node.rail.side.label)
            put("rail", node.rail.kind.label.lowercase())
            put("row", node.row)
        }
        is CircuitNode.Pin -> JSONObject().apply {
            put("kind", "pin")
            put("component", node.componentId)
            put("component_name", session.placedById(node.componentId)?.component?.name.orEmpty())
            put("pin", node.pinId)
            put("pin_label", session.pinFor(node.componentId, node.pinId)?.label.orEmpty())
        }
    }

    private fun powerLine(power: CircuitPower): String = if (power.isPowered) {
        "Powered at ${formatVolts(power.voltage)}; ${power.poweredComponents.size} component(s) live."
    } else {
        "Unpowered: a source needs two pins on different nets before anything receives power."
    }

    private fun formatVolts(value: Double): String = "%.2f V".format(value)

    private fun trim(text: String): String =
        if (text.length <= 4000) text.trimEnd() else text.take(4000) + "\n... (truncated)"
}
