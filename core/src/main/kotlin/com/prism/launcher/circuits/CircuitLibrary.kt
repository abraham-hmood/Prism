package com.prism.launcher.circuits

/**
 * The Circuits start screen: ten worked examples plus whatever the user or an AI has built.
 *
 * Both lists are [CircuitProject]s, so opening an example and opening your own circuit go through
 * exactly the same path. Examples are built once from the same catalogue the picker uses; nothing
 * here is a screenshot or a hard-coded drawing.
 */
data class CircuitProject(
    val id: String,
    val name: String,
    val summary: String,
    val author: String,
    val builtIn: Boolean,
    val difficulty: String,
    val session: CircuitSession,
    /** Set for EDA designs: the project opens in the EDA layout rather than on the breadboard. */
    val eda: EdaDesign? = null,
)

/**
 * The one circuit the agentic tools and the open page share.
 *
 * A tool call runs off the UI thread, so listeners are how an already-open breadboard notices that
 * `add_component` put something on it. The session itself is immutable, which makes handing a
 * consistent snapshot to a listener safe.
 */
object CircuitWorkspace {
    private val listeners = mutableListOf<() -> Unit>()

    @Volatile
    var session: CircuitSession = CircuitSession()
        private set

    @Volatile
    var name: String = "Untitled circuit"
        private set

    @Volatile
    var projectId: String? = null
        private set

    /** The EDA view's design (layers, traces, substrate); its session mirrors [session]. */
    @Volatile
    var eda: EdaDesign? = null

    fun set(newSession: CircuitSession, newName: String = name, newProjectId: String? = projectId) {
        session = newSession
        name = newName
        projectId = newProjectId
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { listener -> runCatching { listener() } }
    }

    fun update(transform: (CircuitSession) -> CircuitSession) {
        set(transform(session), name, projectId)
    }

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) { if (listener !in listeners) listeners += listener }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(listeners) { listeners -= listener }
    }
}

object CircuitLibrary {

    private val saved = mutableListOf<CircuitProject>()

    val examples: List<CircuitProject> by lazy { CircuitExamples.build() }

    /** Five PCB and five integrated-circuit EDA examples. */
    val edaExamples: List<CircuitProject> by lazy { EdaExamples.build() }

    fun savedCircuits(): List<CircuitProject> = synchronized(saved) { saved.toList() }

    fun all(): List<CircuitProject> = examples + savedCircuits()

    fun find(query: String): CircuitProject? {
        val text = query.trim()
        if (text.isEmpty()) return null
        return all().firstOrNull { it.id.equals(text, true) }
            ?: all().firstOrNull { it.name.equals(text, true) }
            ?: all().firstOrNull { it.name.contains(text, true) }
    }

    fun save(
        name: String,
        session: CircuitSession,
        summary: String = "",
        author: String = "You",
        eda: EdaDesign? = null,
    ): CircuitProject {
        val cleanName = name.trim().ifEmpty { "Untitled circuit" }
        val existing = synchronized(saved) {
            saved.firstOrNull { it.name.equals(cleanName, true) }
        }
        val project = CircuitProject(
            id = existing?.id ?: nextId(cleanName),
            name = cleanName,
            summary = summary.ifBlank { existing?.summary.orEmpty() },
            author = author,
            builtIn = false,
            difficulty = existing?.difficulty ?: "Custom",
            session = session,
            eda = eda?.withSession(session),
        )
        synchronized(saved) {
            if (existing == null) {
                saved += project
            } else {
                saved[saved.indexOf(existing)] = project
            }
        }
        return project
    }

    /** Keeps an already-saved circuit in the library in sync with tool-driven edits. */
    fun update(id: String, session: CircuitSession): Boolean {
        synchronized(saved) {
            val index = saved.indexOfFirst { it.id == id }
            if (index < 0) return false
            saved[index] = saved[index].copy(session = session)
            return true
        }
    }

    fun delete(query: String): Boolean {
        val project = synchronized(saved) {
            saved.firstOrNull { it.id.equals(query, true) || it.name.equals(query, true) }
        } ?: return false
        return synchronized(saved) { saved.remove(project) }
    }

    private fun nextId(name: String): String {
        val base = "circuit-" + name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifEmpty { "untitled" }
        var id = base
        var suffix = 2
        while (all().any { it.id == id }) {
            id = "$base-$suffix"
            suffix++
        }
        return id
    }
}

private object CircuitExamples {

    private data class Part(
        val key: String,
        val type: String,
        val index: Int,
        val column: Int,
        val row: Int,
    )

    private sealed class Endpoint {
        data class Pin(val key: String, val pin: String) : Endpoint()
        data class Rail(val side: BoardSide, val kind: RailKind, val row: Int) : Endpoint()
        data class Hole(val column: Int, val row: Int) : Endpoint()
    }

    private data class Link(val from: Endpoint, val to: Endpoint)

    fun build(): List<CircuitProject> = listOf(
        project(
            id = "example-soc-amoled-shapes",
            name = "SoC Shapes on Super AMOLED",
            summary = "A system-on-a-chip powered from the rails, drawing rectangles, circles and lines on a Super AMOLED panel.",
            difficulty = "Intermediate",
            parts = listOf(
                Part("psu", "Bench Power Supplies", 2, -3, 1),
                Part("soc", "System-on-a-Chip Devices", 0, 2, 3),
                Part("panel", "SUPERAMOLED Displays", 0, 8, 3),
                Part("c1", "Multilayer Ceramic Capacitors", 0, 2, 9),
            ),
            links = listOf(
                rail(Endpoint.Pin("psu", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("psu", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("soc", "VCC"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("soc", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                rail(Endpoint.Pin("panel", "VCC"), BoardSide.LEFT, RailKind.VCC, 2),
                rail(Endpoint.Pin("panel", "GND"), BoardSide.LEFT, RailKind.GND, 2),
                rail(Endpoint.Pin("panel", "BL"), BoardSide.LEFT, RailKind.VCC, 4),
                rail(Endpoint.Pin("panel", "GND2"), BoardSide.LEFT, RailKind.GND, 4),
                Endpoint.Pin("panel", "SCL") to Endpoint.Pin("soc", "IO2"),
                Endpoint.Pin("panel", "SDA") to Endpoint.Pin("soc", "IO3"),
                Endpoint.Pin("panel", "RES") to Endpoint.Pin("soc", "TX"),
                Endpoint.Pin("panel", "DC") to Endpoint.Pin("soc", "RX"),
                rail(Endpoint.Pin("c1", "1"), BoardSide.LEFT, RailKind.VCC, 9),
                rail(Endpoint.Pin("c1", "2"), BoardSide.LEFT, RailKind.GND, 9),
            ),
            programs = mapOf("soc" to ExamplePrograms.SHAPES),
        ),
        project(
            id = "example-bluray-opu-driver",
            name = "Blu-ray OPU Laser Driver",
            summary = "405 nm pickup with a transistor-modulated laser diode and photodiode feedback.",
            difficulty = "Advanced",
            parts = listOf(
                Part("psu", "Bench Power Supplies", 2, -3, 1),
                Part("opu", "Blu-ray Optical Pickup Units", 0, 2, 2),
                Part("q1", "Bipolar Junction Transistors", 0, 7, 6),
                Part("r1", "Precision Resistors", 0, 11, 6),
                Part("c1", "Multilayer Ceramic Capacitors", 0, 2, 7),
            ),
            links = listOf(
                rail(Endpoint.Pin("psu", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("psu", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("opu", "VCC"), BoardSide.LEFT, RailKind.VCC, 2),
                rail(Endpoint.Pin("opu", "GND"), BoardSide.LEFT, RailKind.GND, 2),
                Endpoint.Pin("opu", "LD+") to Endpoint.Pin("q1", "C"),
                rail(Endpoint.Pin("q1", "E"), BoardSide.LEFT, RailKind.GND, 6),
                Endpoint.Pin("q1", "B") to Endpoint.Pin("r1", "1"),
                Endpoint.Pin("r1", "2") to Endpoint.Pin("opu", "PD"),
                rail(Endpoint.Pin("c1", "1"), BoardSide.LEFT, RailKind.VCC, 7),
                rail(Endpoint.Pin("c1", "2"), BoardSide.LEFT, RailKind.GND, 7),
            ),
        ),
        project(
            id = "example-ir-opu-receiver",
            name = "Infrared OPU Receiver",
            summary = "IR pickup into a differential preamp with an LED signal indicator.",
            difficulty = "Intermediate",
            parts = listOf(
                Part("psu", "Bench Power Supplies", 2, -3, 1),
                Part("opu", "Infrared Optical Pickup Units", 0, 2, 2),
                Part("u1", "Operational Amplifiers", 0, 7, 3),
                Part("r1", "Precision Resistors", 1, 11, 6),
                Part("led", "Through-Hole LEDs", 1, 13, 6),
                Part("c1", "Multilayer Ceramic Capacitors", 0, 7, 8),
            ),
            links = listOf(
                rail(Endpoint.Pin("psu", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("psu", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("opu", "VCC"), BoardSide.LEFT, RailKind.VCC, 2),
                rail(Endpoint.Pin("opu", "GND"), BoardSide.LEFT, RailKind.GND, 2),
                Endpoint.Pin("opu", "RF+") to Endpoint.Pin("u1", "IN+"),
                Endpoint.Pin("opu", "RF-") to Endpoint.Pin("u1", "IN-"),
                rail(Endpoint.Pin("u1", "V+"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("u1", "V-"), BoardSide.LEFT, RailKind.GND, 3),
                Endpoint.Pin("u1", "OUT") to Endpoint.Pin("r1", "1"),
                Endpoint.Pin("r1", "2") to Endpoint.Pin("led", "A"),
                rail(Endpoint.Pin("led", "K"), BoardSide.LEFT, RailKind.GND, 6),
                rail(Endpoint.Pin("c1", "1"), BoardSide.LEFT, RailKind.VCC, 8),
                rail(Endpoint.Pin("c1", "2"), BoardSide.LEFT, RailKind.GND, 8),
            ),
        ),
        project(
            id = "example-regulated-5v",
            name = "Regulated 5 V Supply",
            summary = "A 9 V battery, a 7805 and bulk decoupling feeding a protected indicator LED.",
            difficulty = "Beginner",
            parts = listOf(
                Part("bat", "Battery Holders", 0, -3, 1),
                Part("reg", "Linear Voltage Regulators", 2, 2, 3),
                Part("c1", "Multilayer Ceramic Capacitors", 1, 6, 6),
                Part("c2", "Multilayer Ceramic Capacitors", 2, 9, 6),
                Part("r1", "Precision Resistors", 2, 12, 3),
                Part("led", "LEDs", 0, 15, 3),
            ),
            links = listOf(
                rail(Endpoint.Pin("bat", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("bat", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("reg", "IN"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("reg", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                rail(Endpoint.Pin("reg", "OUT"), BoardSide.RIGHT, RailKind.VCC, 3),
                rail(Endpoint.Pin("c1", "1"), BoardSide.LEFT, RailKind.VCC, 6),
                rail(Endpoint.Pin("c1", "2"), BoardSide.LEFT, RailKind.GND, 6),
                rail(Endpoint.Pin("c2", "1"), BoardSide.RIGHT, RailKind.VCC, 6),
                rail(Endpoint.Pin("c2", "2"), BoardSide.LEFT, RailKind.GND, 6),
                rail(Endpoint.Pin("r1", "1"), BoardSide.RIGHT, RailKind.VCC, 3),
                Endpoint.Pin("r1", "2") to Endpoint.Pin("led", "A"),
                rail(Endpoint.Pin("led", "K"), BoardSide.LEFT, RailKind.GND, 3),
            ),
        ),
        project(
            id = "example-led-chaser",
            name = "Four-Channel LED Chaser",
            summary = "A microcontroller driving four through-hole LEDs through current-limiting resistors.",
            difficulty = "Beginner",
            parts = listOf(
                Part("psu", "Bench Power Supplies", 2, -3, 1),
                Part("mcu", "Microcontrollers", 0, 1, 3),
                Part("r1", "Precision Resistors", 1, 5, 5),
                Part("r2", "Precision Resistors", 1, 5, 7),
                Part("r3", "Precision Resistors", 1, 5, 9),
                Part("r4", "Precision Resistors", 1, 5, 11),
                Part("led1", "Through-Hole LEDs", 0, 9, 5),
                Part("led2", "Through-Hole LEDs", 1, 9, 7),
                Part("led3", "Through-Hole LEDs", 2, 9, 9),
                Part("led4", "Through-Hole LEDs", 3, 9, 11),
            ),
            links = listOf(
                rail(Endpoint.Pin("psu", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("psu", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("mcu", "VCC"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("mcu", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                Endpoint.Pin("mcu", "IO0") to Endpoint.Pin("r1", "1"),
                Endpoint.Pin("mcu", "IO1") to Endpoint.Pin("r2", "1"),
                Endpoint.Pin("mcu", "IO2") to Endpoint.Pin("r3", "1"),
                Endpoint.Pin("mcu", "IO3") to Endpoint.Pin("r4", "1"),
                Endpoint.Pin("r1", "2") to Endpoint.Pin("led1", "A"),
                Endpoint.Pin("r2", "2") to Endpoint.Pin("led2", "A"),
                Endpoint.Pin("r3", "2") to Endpoint.Pin("led3", "A"),
                Endpoint.Pin("r4", "2") to Endpoint.Pin("led4", "A"),
                rail(Endpoint.Pin("led1", "K"), BoardSide.LEFT, RailKind.GND, 5),
                rail(Endpoint.Pin("led2", "K"), BoardSide.LEFT, RailKind.GND, 7),
                rail(Endpoint.Pin("led3", "K"), BoardSide.LEFT, RailKind.GND, 9),
                rail(Endpoint.Pin("led4", "K"), BoardSide.LEFT, RailKind.GND, 11),
            ),
        ),
        project(
            id = "example-tft-weather",
            name = "TFT Weather Station",
            summary = "An SPI TFT panel and a temperature sensor sharing one microcontroller bus.",
            difficulty = "Intermediate",
            parts = listOf(
                Part("psu", "Bench Power Supplies", 2, -3, 1),
                Part("mcu", "Microcontrollers", 1, 1, 3),
                Part("lcd", "TFT LCD Displays", 0, 5, 2),
                Part("tmp", "Temperature Sensors", 1, 5, 8),
                Part("led", "Through-Hole LEDs", 2, 12, 8),
                Part("r1", "Precision Resistors", 1, 9, 8),
            ),
            links = listOf(
                rail(Endpoint.Pin("psu", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("psu", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("mcu", "VCC"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("mcu", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                rail(Endpoint.Pin("lcd", "VCC"), BoardSide.LEFT, RailKind.VCC, 2),
                rail(Endpoint.Pin("lcd", "GND"), BoardSide.LEFT, RailKind.GND, 2),
                Endpoint.Pin("lcd", "SCL") to Endpoint.Pin("mcu", "IO0"),
                Endpoint.Pin("lcd", "SDA") to Endpoint.Pin("mcu", "IO1"),
                rail(Endpoint.Pin("tmp", "VCC"), BoardSide.LEFT, RailKind.VCC, 8),
                rail(Endpoint.Pin("tmp", "GND"), BoardSide.LEFT, RailKind.GND, 8),
                Endpoint.Pin("tmp", "SDA") to Endpoint.Pin("mcu", "IO2"),
                Endpoint.Pin("mcu", "IO3") to Endpoint.Pin("r1", "1"),
                Endpoint.Pin("r1", "2") to Endpoint.Pin("led", "A"),
                rail(Endpoint.Pin("led", "K"), BoardSide.LEFT, RailKind.GND, 8),
            ),
        ),
        project(
            id = "example-amoled-watch",
            name = "AMOLED Smartwatch",
            summary = "A compact AMOLED wearable: cell, regulator, MCU and display on one rail pair.",
            difficulty = "Advanced",
            parts = listOf(
                Part("bat", "Battery Holders", 1, -3, 1),
                Part("reg", "Low-Dropout Regulators", 0, 1, 3),
                Part("mcu", "Microcontrollers", 3, 5, 3),
                Part("oled", "AMOLED Displays", 2, 9, 3),
                Part("c1", "Multilayer Ceramic Capacitors", 0, 5, 8),
            ),
            links = listOf(
                rail(Endpoint.Pin("bat", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("bat", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("reg", "IN"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("reg", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                rail(Endpoint.Pin("reg", "OUT"), BoardSide.RIGHT, RailKind.VCC, 3),
                rail(Endpoint.Pin("mcu", "VCC"), BoardSide.RIGHT, RailKind.VCC, 3),
                rail(Endpoint.Pin("mcu", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                rail(Endpoint.Pin("oled", "VCC"), BoardSide.RIGHT, RailKind.VCC, 3),
                rail(Endpoint.Pin("oled", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                Endpoint.Pin("oled", "SCL") to Endpoint.Pin("mcu", "IO0"),
                Endpoint.Pin("oled", "SDA") to Endpoint.Pin("mcu", "IO1"),
                rail(Endpoint.Pin("c1", "1"), BoardSide.RIGHT, RailKind.VCC, 8),
                rail(Endpoint.Pin("c1", "2"), BoardSide.LEFT, RailKind.GND, 8),
            ),
        ),
        project(
            id = "example-8bit-counter",
            name = "8-Bit Counter",
            summary = "A multiplexed 8-bit display with a clock, latch and data line from the MCU.",
            difficulty = "Intermediate",
            parts = listOf(
                Part("psu", "Bench Power Supplies", 2, -3, 1),
                Part("mcu", "Microcontrollers", 0, 1, 3),
                Part("disp", "8-Bit Displays", 0, 5, 3),
                Part("r1", "Precision Resistors", 0, 9, 8),
                Part("r2", "Precision Resistors", 1, 11, 8),
            ),
            links = listOf(
                rail(Endpoint.Pin("psu", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("psu", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("mcu", "VCC"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("mcu", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                rail(Endpoint.Pin("disp", "VCC"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("disp", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                Endpoint.Pin("disp", "DIN") to Endpoint.Pin("mcu", "IO0"),
                Endpoint.Pin("disp", "CS") to Endpoint.Pin("mcu", "IO1"),
                Endpoint.Pin("disp", "CLK") to Endpoint.Pin("mcu", "IO2"),
                Endpoint.Pin("mcu", "IO3") to Endpoint.Pin("r1", "1"),
                Endpoint.Pin("r1", "2") to Endpoint.Pin("r2", "1"),
                Endpoint.Pin("r2", "2") to Endpoint.Hole(15, 8),
            ),
        ),
        project(
            id = "example-super-amoled-hud",
            name = "Super AMOLED HUD",
            summary = "A head-up display panel driven by a small SoC with local decoupling.",
            difficulty = "Advanced",
            parts = listOf(
                Part("psu", "USB Power Banks", 0, -3, 1),
                Part("soc", "System-on-a-Chip Devices", 2, 1, 3),
                Part("panel", "SUPERAMOLED Displays", 0, 6, 3),
                Part("c1", "Multilayer Ceramic Capacitors", 0, 3, 8),
            ),
            links = listOf(
                rail(Endpoint.Pin("psu", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("psu", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("soc", "VCC"), BoardSide.LEFT, RailKind.VCC, 3),
                rail(Endpoint.Pin("soc", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                rail(Endpoint.Pin("panel", "VCC"), BoardSide.RIGHT, RailKind.VCC, 3),
                rail(Endpoint.Pin("panel", "GND"), BoardSide.LEFT, RailKind.GND, 3),
                Endpoint.Pin("panel", "SCL") to Endpoint.Pin("soc", "IO0"),
                Endpoint.Pin("panel", "SDA") to Endpoint.Pin("soc", "IO1"),
                rail(Endpoint.Pin("c1", "1"), BoardSide.LEFT, RailKind.VCC, 8),
                rail(Endpoint.Pin("c1", "2"), BoardSide.LEFT, RailKind.GND, 8),
            ),
        ),
        project(
            id = "example-solar-charger",
            name = "Solar Battery Charger",
            summary = "A blocking diode between a solar cell and a single cell, with a charge LED.",
            difficulty = "Beginner",
            parts = listOf(
                Part("solar", "Solar Cells", 0, 0, 2),
                Part("d1", "Rectifier Diodes", 0, 4, 2),
                Part("bat", "Battery Holders", 1, 8, 2),
                Part("r1", "Precision Resistors", 2, 11, 6),
                Part("led", "Through-Hole LEDs", 1, 13, 6),
            ),
            links = listOf(
                Endpoint.Pin("solar", "V+") to Endpoint.Pin("d1", "A"),
                Endpoint.Pin("d1", "K") to Endpoint.Pin("bat", "V+"),
                Endpoint.Pin("solar", "V-") to Endpoint.Pin("bat", "V-"),
                Endpoint.Pin("bat", "V+") to Endpoint.Pin("r1", "1"),
                Endpoint.Pin("r1", "2") to Endpoint.Pin("led", "A"),
                Endpoint.Pin("led", "K") to Endpoint.Pin("bat", "V-"),
            ),
        ),
        project(
            id = "example-bluray-opu-test-jig",
            name = "Blu-ray OPU Test Jig",
            summary = "A bench-powered pickup with a flex breakout and meter probes on the supply.",
            difficulty = "Advanced",
            parts = listOf(
                Part("psu", "Bench Power Supplies", 0, -3, 1),
                Part("opu", "Blu-ray Optical Pickup Units", 2, 2, 2),
                Part("j1", "Connectors", 0, 7, 6),
                Part("r1", "Precision Resistors", 3, 11, 6),
            ),
            links = listOf(
                rail(Endpoint.Pin("psu", "V+"), BoardSide.LEFT, RailKind.VCC, 1),
                rail(Endpoint.Pin("psu", "V-"), BoardSide.LEFT, RailKind.GND, 1),
                rail(Endpoint.Pin("opu", "VCC"), BoardSide.LEFT, RailKind.VCC, 2),
                rail(Endpoint.Pin("opu", "GND"), BoardSide.LEFT, RailKind.GND, 2),
                Endpoint.Pin("opu", "LD+") to Endpoint.Pin("j1", "1"),
                Endpoint.Pin("opu", "LD-") to Endpoint.Pin("j1", "2"),
                Endpoint.Pin("opu", "RF+") to Endpoint.Pin("r1", "1"),
                Endpoint.Pin("r1", "2") to Endpoint.Pin("j1", "3"),
            ),
            vcc = BoardHole(2, 4),
            gnd = BoardHole(2, 5),
        ),
    )

    private fun rail(endpoint: Endpoint, side: BoardSide, kind: RailKind, row: Int): Link =
        Link(endpoint, Endpoint.Rail(side, kind, row))

    private infix fun Endpoint.to(other: Endpoint): Link = Link(this, other)

    private fun project(
        id: String,
        name: String,
        summary: String,
        difficulty: String,
        parts: List<Part>,
        links: List<Link>,
        vcc: BoardHole? = null,
        gnd: BoardHole? = null,
        programs: Map<String, String> = emptyMap(),
    ): CircuitProject {
        var session = CircuitSession()
        parts.forEach { part ->
            val type = CircuitCatalog.allTypes.firstOrNull { it.name == part.type }
                ?: return@forEach
            session = session.place(part.key, type.component(part.index), BoardHole(part.column, part.row))
        }
        links.forEach { link ->
            val from = resolve(link.from, session) ?: return@forEach
            val to = resolve(link.to, session) ?: return@forEach
            session = session.withWire(from, to)
        }
        if (vcc != null) session = session.withVcc(vcc)
        if (gnd != null) session = session.withGnd(gnd)
        programs.forEach { (key, source) ->
            session.placedById(key)?.let { CircuitProgramStore.seed(it.component, CircuitProgramLanguage.C, source) }
        }
        return CircuitProject(id, name, summary, "Prism", true, difficulty, session)
    }

    private fun resolve(endpoint: Endpoint, session: CircuitSession): CircuitNode? = when (endpoint) {
        is Endpoint.Hole -> CircuitNode.Hole(BoardHole(endpoint.column, endpoint.row))
        is Endpoint.Rail -> CircuitNode.Rail(
            PowerRail(endpoint.side, endpoint.kind),
            endpoint.row,
        )
        is Endpoint.Pin -> {
            val part = session.placedById(endpoint.key) ?: return null
            val pin = CircuitPins.pinsFor(part.component).firstOrNull {
                it.label.equals(endpoint.pin, true) || it.id.equals(endpoint.pin, true)
            } ?: return null
            CircuitNode.Pin(part.id, pin.id)
        }
    }
}

/** Firmware that ships with the examples. */
internal object ExamplePrograms {
    /**
     * Draws on a 320 x 240 frame: the display runtime reads these drawing calls from the program of
     * the programmable part wired to the panel's signal pins.
     */
    const val SHAPES = """// Shapes on a Super AMOLED panel
#include <stdint.h>
#include "display.h"

int main(void) {
    display_init();
    for (;;) {
        // Frame and title
        drawRect(8, 8, 304, 224);
        drawText(20, 30, "Prism SoC shapes");
        // Filled block, a ring and a target
        fillRect(24, 60, 80, 60);
        drawCircle(170, 95, 34);
        drawCircle(170, 95, 18);
        // A triangle out of three lines
        drawLine(230, 130, 290, 130);
        drawLine(230, 130, 260, 70);
        drawLine(260, 70, 290, 130);
        // Diagonal and baseline
        drawLine(24, 210, 296, 150);
        drawRect(24, 160, 120, 40);
        drawText(30, 185, "SoC -> AMOLED");
        display_flush();
    }
}
"""
}

/** Five PCB and five integrated-circuit designs, built with the same tools the EDA layout offers. */
private object EdaExamples {

    private fun table(inputs: List<String>, outputs: List<String>, vararg fns: (List<Boolean>) -> Boolean): TruthTable =
        TruthTable(inputs, outputs, fns.map { fn ->
            List(1 shl inputs.size) { row ->
                val bits = inputs.indices.map { (row shr (inputs.size - 1 - it)) and 1 == 1 }
                if (fn(bits)) TruthValue.ONE else TruthValue.ZERO
            }
        })

    private fun synth(
        id: String, name: String, summary: String, difficulty: String, substrate: EdaSubstrate, table: TruthTable,
        technology: EdaLogicSynth.Technology = EdaLogicSynth.Technology.ELECTRONIC,
    ): CircuitProject {
        val result = EdaLogicSynth.design(EdaDesign(substrate = substrate), table, technology)
        return CircuitProject(id, name, summary, "Prism", true, difficulty, result.design.session, result.design)
    }

    private fun part(name: String, index: Int) = CircuitCatalog.typeNamed(name)!!.component(index)

    private fun pin(design: EdaDesign, id: String, label: String): CircuitNode.Pin {
        val part = design.session.placedById(id)!!
        val pin = CircuitPins.pinsFor(part.component).first { it.label.equals(label, true) || it.id.equals(label, true) }
        return CircuitNode.Pin(id, pin.id)
    }

    private fun handmade(
        id: String, name: String, summary: String, difficulty: String,
        parts: List<Triple<String, Pair<String, Int>, Pair<Int, Int>>>,
        traces: List<Triple<Pair<String, String>, Pair<String, String>, TraceKind>>,
        programs: Map<String, String> = emptyMap(),
        assembly: Map<String, String> = emptyMap(),
        /** When set, every other part's supply pins are traced to this source's + and − terminals. */
        powerFrom: String? = null,
        substrate: EdaSubstrate = EdaSubstrate.PCB,
    ): CircuitProject {
        var d = EdaDesign(substrate = substrate)
        parts.forEach { (key, type, at) -> d = d.withPart(key, part(type.first, type.second), BoardHole(at.first, at.second)) }
        if (powerFrom != null) {
            val source = d.session.placedById(powerFrom)!!
            val plus = CircuitNode.Pin(source.id, CircuitPins.pinsFor(source.component).first { it.role == PinRole.POWER }.id)
            val minus = CircuitNode.Pin(source.id, CircuitPins.pinsFor(source.component).first { it.role == PinRole.GROUND }.id)
            d.session.placed.filter { it.id != powerFrom }.forEach { part ->
                CircuitPins.pinsFor(part.component).forEach { pin ->
                    when (pin.role) {
                        PinRole.POWER -> d = d.withTrace(plus, CircuitNode.Pin(part.id, pin.id), E)
                        PinRole.GROUND -> d = d.withTrace(minus, CircuitNode.Pin(part.id, pin.id), E)
                        else -> Unit
                    }
                }
            }
        }
        traces.forEach { (a, b, kind) -> d = d.withTrace(pin(d, a.first, a.second), pin(d, b.first, b.second), kind) }
        programs.forEach { (key, source) ->
            d.session.placedById(key)?.let { CircuitProgramStore.seed(it.component, CircuitProgramLanguage.C, source) }
        }
        assembly.forEach { (key, source) ->
            d.session.placedById(key)?.let { CircuitProgramStore.seed(it.component, CircuitProgramLanguage.ASSEMBLY, source) }
        }
        // Routed, not redesigned: redesign is the button's job, and running it here would stall the library.
        d = d.rerouted()
        return CircuitProject(id, name, summary, "Prism", true, difficulty, d.session, d)
    }

    private val E = TraceKind.ELECTRICAL
    private val F = TraceKind.FIBER

    fun build(): List<CircuitProject> = listOf(
        // ── PCBs ──
        synth(
            "eda-pcb-full-adder", "Full Adder PCB",
            "A, B and carry-in switches into 74HC XOR/AND/OR logic, sum and carry on LEDs.", "Intermediate",
            EdaSubstrate.PCB,
            table(listOf("A", "B", "Cin"), listOf("S", "Cout"),
                { b -> (b.count { it } % 2) == 1 }, { b -> b.count { it } >= 2 }),
        ),
        handmade(
            "eda-pcb-soc-amoled", "SoC Display Board",
            "An SoC on a two-layer board driving a Super AMOLED panel that draws shapes.", "Advanced",
            parts = listOf(
                Triple("PSU1", "Bench Power Supplies" to 2, -8 to 0),
                Triple("U1", "System-on-a-Chip Devices" to 0, 0 to 0),
                Triple("DISP1", "SUPERAMOLED Displays" to 0, 10 to 0),
                Triple("C1", "Multilayer Ceramic Capacitors" to 0, 0 to 7),
            ),
            traces = listOf(
                Triple("PSU1" to "V+", "U1" to "VCC", E), Triple("PSU1" to "V-", "U1" to "GND", E),
                Triple("PSU1" to "V+", "DISP1" to "VCC", E), Triple("PSU1" to "V-", "DISP1" to "GND", E),
                Triple("PSU1" to "V+", "DISP1" to "BL", E), Triple("PSU1" to "V-", "DISP1" to "GND2", E),
                Triple("U1" to "IO2", "DISP1" to "SCL", E), Triple("U1" to "IO3", "DISP1" to "SDA", E),
                Triple("U1" to "TX", "DISP1" to "RES", E), Triple("U1" to "RX", "DISP1" to "DC", E),
                Triple("C1" to "1", "PSU1" to "V+", E), Triple("C1" to "2", "PSU1" to "V-", E),
            ),
            programs = mapOf("U1" to ExamplePrograms.SHAPES),
        ),
        handmade(
            "eda-pcb-555-blinker", "555 Square-Wave Blinker PCB",
            "A 555 timer's square wave blinking an LED: watch the electrons start and stop.", "Beginner",
            parts = listOf(
                Triple("PSU1", "Bench Power Supplies" to 2, -8 to 0),
                Triple("U1", "555 Timers" to 0, 0 to 0),
                Triple("D1", "Through-Hole LEDs" to 0, 7 to 0),
            ),
            traces = listOf(
                Triple("PSU1" to "V+", "U1" to "VCC", E), Triple("PSU1" to "V-", "U1" to "GND", E),
                Triple("U1" to "OUT", "D1" to "A", E), Triple("D1" to "K", "PSU1" to "V-", E),
            ),
        ),
        handmade(
            "eda-pcb-optical-link", "Optical Link Transceiver PCB",
            "A laser diode coupled over a fiber trace to a photodiode and a receive amplifier.", "Advanced",
            parts = listOf(
                Triple("PSU1", "Bench Power Supplies" to 2, -8 to 0),
                Triple("LD1", "Laser Diodes" to 2, 0 to 0),
                Triple("PD1", "Photodiodes" to 0, 10 to 0),
                Triple("U1", "Operational Amplifiers" to 0, 18 to 0),
                Triple("D1", "Through-Hole LEDs" to 1, 25 to 0),
            ),
            traces = listOf(
                Triple("PSU1" to "V+", "LD1" to "A", E), Triple("PSU1" to "V-", "LD1" to "K", E),
                Triple("LD1" to "PD", "PD1" to "A", F),
                Triple("PD1" to "K", "PSU1" to "V-", E),
                Triple("PD1" to "A", "U1" to "IN+", E),
                Triple("PSU1" to "V+", "U1" to "V+", E), Triple("PSU1" to "V-", "U1" to "V-", E),
                Triple("U1" to "OUT", "D1" to "A", E), Triple("D1" to "K", "PSU1" to "V-", E),
            ),
        ),
        // ── 32-bit RISC-V processors, each driving an AMOLED that shows what it computes ──
        handmade(
            "eda-pcb-riscv-electronic", "32-bit RISC-V (Electronic)",
            "An RV32I core with its program counter, instruction ROM, decoder, register file, ALU, load/store unit and " +
                "L1 cache; the program (Fibonacci) really runs, and the AMOLED shows the PC, instruction, registers and results.",
            "Advanced",
            parts = listOf(
                Triple("PSU1", "Bench Power Supplies" to 2, -18 to 0),
                Triple("CLK1", "Clock Generators" to 0, -8 to -9),
                Triple("U1", "RISC-V RV32I Processor Cores" to 0, 0 to 0),
                Triple("PC1", "RISC-V Program Counter Units" to 0, 10 to -9),
                Triple("IROM1", "RISC-V Instruction ROMs" to 0, 19 to -9),
                Triple("DEC1", "RISC-V Instruction Decoders" to 0, 28 to -9),
                Triple("RF1", "RISC-V 32x32-bit Register Files" to 0, 28 to 1),
                Triple("ALU1", "RISC-V 32-bit ALUs" to 0, 38 to 1),
                Triple("LSU1", "RISC-V Load/Store Units" to 0, 38 to 11),
                Triple("L1D1", "RISC-V L1 SRAM Data Caches" to 0, 28 to 11),
                Triple("DISP1", "AMOLED Displays" to 2, 10 to 12),
            ),
            traces = listOf(
                Triple("CLK1" to "OUT", "U1" to "IO0", E),
                Triple("U1" to "IO1", "PC1" to "A", E), Triple("PC1" to "Y", "IROM1" to "A", E),
                Triple("IROM1" to "Y", "DEC1" to "A", E), Triple("DEC1" to "Y", "RF1" to "A", E),
                Triple("RF1" to "Y", "ALU1" to "A", E), Triple("ALU1" to "Y", "LSU1" to "A", E),
                Triple("LSU1" to "Y", "L1D1" to "A", E), Triple("L1D1" to "Y", "U1" to "RX", E),
                Triple("U1" to "IO3", "ALU1" to "B", E),
                Triple("U1" to "TX", "DISP1" to "SDA", E), Triple("U1" to "IO2", "DISP1" to "SCL", E),
            ),
            assembly = mapOf("U1" to RiscVPrograms.FIBONACCI),
            powerFrom = "PSU1",
        ),
        handmade(
            "eda-pcb-riscv-silicon-photonic", "32-bit RISC-V (Silicon Photonic)",
            "A silicon-photonic RV32I: microcomb clock, MZI ALU, microring register file and GST phase-change cache " +
                "joined by waveguides, ring-modulator/germanium-photodiode I/O; it searches for primes and the AMOLED shows them.",
            "Research",
            parts = listOf(
                Triple("PSU1", "Bench Power Supplies" to 2, -18 to 0),
                Triple("COMB1", "Silicon Photonic Microcomb Clock Sources" to 0, -8 to -9),
                Triple("U1", "Silicon Photonic RISC-V RV32I Processor Cores" to 0, 0 to 0),
                Triple("PC1", "Silicon Photonic Program Counters" to 0, 10 to -9),
                Triple("IROM1", "Silicon Photonic Instruction ROMs" to 0, 19 to -9),
                Triple("DEC1", "Silicon Photonic Instruction Decoders" to 0, 28 to -9),
                Triple("RF1", "Silicon Photonic Microring Register Files" to 0, 28 to 1),
                Triple("ALU1", "Silicon Photonic MZI 32-bit ALUs" to 0, 38 to 1),
                Triple("XBAR1", "Silicon Photonic Waveguide Crossbars" to 0, 38 to 11),
                Triple("GST1", "Silicon Photonic GST Phase-Change Caches" to 0, 28 to 11),
                Triple("TX1", "Silicon Photonic Ring-Modulator Transmitters" to 0, 2 to 22),
                Triple("GC1", "Silicon Photonic Grating Couplers" to 0, 12 to 22),
                Triple("RX1", "Germanium Waveguide Photodiode Receivers" to 0, 22 to 22),
                Triple("DISP1", "AMOLED Displays" to 2, 10 to 12),
            ),
            traces = listOf(
                Triple("COMB1" to "OUT", "PC1" to "IN", F), Triple("PC1" to "OUT", "IROM1" to "IN", F),
                Triple("IROM1" to "OUT", "DEC1" to "IN", F), Triple("DEC1" to "OUT", "RF1" to "IN", F),
                Triple("RF1" to "OUT", "ALU1" to "IN", F), Triple("ALU1" to "OUT", "XBAR1" to "IN", F),
                Triple("XBAR1" to "OUT", "GST1" to "IN", F), Triple("GST1" to "OUT", "U1" to "IN", F),
                Triple("U1" to "OUT", "TX1" to "IN", F), Triple("TX1" to "OUT", "GC1" to "IN", F),
                Triple("GC1" to "OUT", "RX1" to "A", F),
                Triple("U1" to "OUT", "DISP1" to "SDA", E),
            ),
            assembly = mapOf("U1" to RiscVPrograms.PRIMES),
            powerFrom = "PSU1",
            substrate = EdaSubstrate.IC,
        ),
        handmade(
            "eda-ic-riscv-spaser", "32-bit RISC-V (SPASER)",
            "Logic from SPASER interference optical transistors; cache and RAM are GST cells that write-SPASERs fire at " +
                "(watch the beams). It squares numbers with a shift-and-add multiplier and the AMOLED shows the results.",
            "Research",
            parts = listOf(
                Triple("PSU1", "Bench Power Supplies" to 2, -18 to 0),
                Triple("SCLK1", "SPASER · near-field · Visible · faces components · Emitter" to 0, -8 to -10),
                Triple("U1", "SPASER RISC-V RV32I Processor Cores" to 0, 0 to 0),
                Triple("PC1", "SPASER Program Counters" to 0, 10 to -9),
                Triple("DEC1", "SPASER Instruction Decoders" to 0, 19 to -9),
                Triple("RF1", "SPASER Interference Register Files" to 0, 28 to -9),
                Triple("Q1", "SPASER Interference Optical Transistors" to 0, 19 to 1),
                Triple("Q2", "SPASER Interference Optical Transistors" to 1, 26 to 1),
                Triple("ALU1", "SPASER Interference 32-bit ALUs" to 0, 36 to 1),
                Triple("Q3", "SPASER Interference Optical Transistors" to 2, 36 to 9),
                Triple("Q4", "SPASER Interference Optical Transistors" to 3, 36 to 17),
                Triple("W1", "SPASER · near-field · Visible · faces components · Emitter" to 1, 23 to 9),
                Triple("C1", "SPASER-Written GST Phase-Change Cache Cells" to 0, 28 to 9),
                Triple("W2", "SPASER · near-field · Visible · faces components · Emitter" to 2, 23 to 17),
                Triple("R1", "SPASER-Written GST Phase-Change RAM Banks" to 0, 28 to 17),
                Triple("BUS1", "Plasmonic Waveguide Buses" to 0, 14 to 24),
                Triple("DISP1", "AMOLED Displays" to 2, 4 to 12),
            ),
            traces = listOf(
                Triple("U1" to "OUT", "PC1" to "IN", F), Triple("PC1" to "OUT", "DEC1" to "IN", F),
                Triple("DEC1" to "OUT", "RF1" to "IN", F), Triple("RF1" to "OUT", "Q1" to "IN", F),
                Triple("Q1" to "OUT", "Q2" to "IN", F), Triple("Q2" to "OUT", "ALU1" to "IN", F),
                Triple("ALU1" to "OUT", "Q3" to "IN", F), Triple("Q3" to "OUT", "W1" to "MOD", F),
                Triple("ALU1" to "OUT", "Q4" to "IN", F), Triple("Q4" to "OUT", "W2" to "MOD", F),
                Triple("C1" to "OUT", "BUS1" to "IN", F), Triple("R1" to "OUT", "BUS1" to "IN", F),
                Triple("BUS1" to "OUT", "U1" to "IN", F),
                Triple("U1" to "OUT", "DISP1" to "SDA", E),
            ),
            assembly = mapOf("U1" to RiscVPrograms.SQUARES),
            powerFrom = "PSU1",
            substrate = EdaSubstrate.IC,
        ),
        synth(
            "eda-pcb-decoder", "2-to-4 Decoder PCB",
            "Two address switches select exactly one of four LEDs.", "Beginner",
            EdaSubstrate.PCB,
            table(listOf("A", "B"), listOf("Y0", "Y1", "Y2", "Y3"),
                { b -> !b[0] && !b[1] }, { b -> !b[0] && b[1] }, { b -> b[0] && !b[1] }, { b -> b[0] && b[1] }),
        ),
        // ── Integrated circuits ──
        synth(
            "eda-ic-half-adder", "Half Adder Die",
            "S = A ⊕ B and C = AB in two standard cells on metal 1.", "Beginner",
            EdaSubstrate.IC,
            table(listOf("A", "B"), listOf("S", "C"), { b -> b[0] != b[1] }, { b -> b[0] && b[1] }),
        ),
        synth(
            "eda-ic-majority", "Majority Voter Die",
            "Triple-redundancy voter: the output follows any two of three inputs (AB + BC + AC).", "Intermediate",
            EdaSubstrate.IC,
            table(listOf("A", "B", "C"), listOf("F"), { b -> b.count { it } >= 2 }),
        ),
        synth(
            "eda-ic-parity", "4-Bit Parity Generator Die",
            "Even parity over four bits, recognised as a parity and built as an XOR tree.", "Intermediate",
            EdaSubstrate.IC,
            table(listOf("A", "B", "C", "D"), listOf("P"), { b -> b.count { it } % 2 == 1 }),
        ),
        synth(
            "eda-ic-photonic-half-adder", "Photonic Half Adder Die",
            "An all-optical half adder: an SOA-MZI XOR for the sum and a microring AND for the carry, on fiber traces.", "Advanced",
            EdaSubstrate.IC,
            table(listOf("A", "B"), listOf("S", "C"), { b -> b[0] != b[1] }, { b -> b[0] && b[1] }),
            EdaLogicSynth.Technology.PHOTONIC,
        ),
        synth(
            "eda-ic-mux", "2:1 Multiplexer Die",
            "F = S'A + SB: the select line chooses which input reaches the output.", "Intermediate",
            EdaSubstrate.IC,
            table(listOf("S", "A", "B"), listOf("F"), { b -> if (b[0]) b[2] else b[1] }),
        ),
    )
}
