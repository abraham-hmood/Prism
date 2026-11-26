package com.prism.launcher.circuits

import kotlin.math.abs

/** One primitive a programmable part asked its display to draw. Coordinates are 0..1. */
sealed interface DisplayCommand {
    data class Rect(val x: Float, val y: Float, val width: Float, val height: Float) : DisplayCommand
    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : DisplayCommand
    data class Circle(val x: Float, val y: Float, val radius: Float) : DisplayCommand
    data class Text(val x: Float, val y: Float, val value: String) : DisplayCommand
}

/** What a signal pin of a display is receiving, when no processor drives it. */
data class DisplaySignal(
    val pin: String,
    val source: String,
    /** Instantaneous level, 0..1. */
    val level: Double,
    val waveform: Waveform? = null,
    val hz: Double = 1.0,
)

/** A running RISC-V core's state, as its display shows it. */
data class MachineView(
    val core: String,
    val technology: String,
    val pc: Int,
    val instruction: String,
    val registers: List<Pair<String, Int>>,
    val outputs: List<Int>,
    val outputCount: Long,
    val steps: Long,
    val halted: Boolean,
    val error: String? = null,
)

/** Everything a display is being fed this frame. */
data class DisplayFeed(
    val text: String = "",
    val commands: List<DisplayCommand> = emptyList(),
    val signals: List<DisplaySignal> = emptyList(),
    val machine: MachineView? = null,
    val time: Double = 0.0,
) {
    val isEmpty: Boolean get() = text.isEmpty() && commands.isEmpty() && signals.isEmpty() && machine == null
}

/**
 * Builds a display's feed from whatever drives its signal pins:
 *  - a RISC-V core: its program is assembled and executed on [RiscVMachine], and the display shows
 *    the live machine -- program counter, the instruction executing, registers, results;
 *  - any other programmable part: the print and drawing calls of its C program;
 *  - gates, switches and generators: the level (or waveform) on each pin.
 */
object CircuitDisplays {
    private val printCall = Regex(
        "(?is)\\b(?:printf|print(?:ln)?|puts|Serial\\.print(?:ln)?|display\\.print(?:ln)?|" +
            "lcd\\.print(?:ln)?)\\s*\\(\\s*\"((?:\\\\.|[^\"\\\\])*)\"",
    )
    private val coutString = Regex("(?is)std::cout\\s*<<\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val drawTextCall = Regex(
        "(?is)\\b(?:drawText|drawString)\\s*\\(\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*" +
            "([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*\"((?:\\\\.|[^\"\\\\])*)\"",
    )
    private val drawRectCall = Regex(
        "(?is)\\b(?:drawRect|fillRect|drawBox|fillBox)\\s*\\(\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*" +
            "([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*" +
            "([-+]?[0-9]*\\.?[0-9]+)",
    )
    private val drawLineCall = Regex(
        "(?is)\\b(?:drawLine|line)\\s*\\(\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*" +
            "([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*" +
            "([-+]?[0-9]*\\.?[0-9]+)",
    )
    private val drawCircleCall = Regex(
        "(?is)\\b(?:drawCircle|fillCircle|circle)\\s*\\(\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*" +
            "([-+]?[0-9]*\\.?[0-9]+)\\s*,\\s*([-+]?[0-9]*\\.?[0-9]+)",
    )

    fun isRiscV(component: CircuitComponent): Boolean =
        component.programmable && (component.typeName.contains("RISC-V", true) || component.typeName.contains("RV32", true))

    /** Instructions per second each technology runs at on screen: faster substrates step faster. */
    fun instructionsPerSecond(component: CircuitComponent): Double {
        val type = component.typeName.lowercase()
        return when {
            "spaser" in type -> 160.0
            "photonic" in type -> 80.0
            else -> 40.0
        }
    }

    fun feedFor(
        session: CircuitSession,
        display: PlacedCircuitComponent,
        power: CircuitPower,
        logic: LogicState? = null,
        timeSeconds: Double = 0.0,
    ): DisplayFeed? {
        if (!power.isPowered(display.id)) return null
        val displayPins = CircuitPins.pinsFor(display.component)
            .filter { it.role == PinRole.SIGNAL || it.role == PinRole.OUTPUT }
        if (displayPins.isEmpty()) return DisplayFeed(time = timeSeconds)

        val nets = Nets()
        session.wires.forEach { nets.union(it.from.key, it.to.key) }
        val pinNets = displayPins.associateWith { nets.find(CircuitNode.Pin(display.id, it.id).key) }
        val displayNets = pinNets.values.toSet()

        val source = session.placed.firstOrNull { part ->
            part.id != display.id && part.component.programmable && power.isPowered(part.id) &&
                CircuitPins.pinsFor(part.component).any { pin ->
                    pin.role != PinRole.POWER && pin.role != PinRole.GROUND &&
                        nets.find(CircuitNode.Pin(part.id, pin.id).key) in displayNets
                }
        }
        if (source != null && isRiscV(source.component)) {
            return DisplayFeed(machine = machineView(source, timeSeconds), time = timeSeconds)
        }
        if (source != null) {
            val code = CircuitProgramStore.source(source.component, CircuitProgramLanguage.C)
            return DisplayFeed(text = extractText(code), commands = extractCommands(code), time = timeSeconds)
        }

        // No processor: show what each data pin carries.
        val signals = pinNets.mapNotNull { (pin, net) ->
            val driver = session.placed.firstOrNull { part ->
                part.id != display.id && CircuitLogic.isLogicPart(part.component) &&
                    CircuitPins.pinsFor(part.component).any { p ->
                        p.role == PinRole.OUTPUT && nets.find(CircuitNode.Pin(part.id, p.id).key) == net
                    }
            }
            when {
                driver != null && driver.component.archetype == ComponentArchetype.SIGNAL_SOURCE -> DisplaySignal(
                    pin.label, driver.component.name,
                    logic?.signals?.get(driver.id) ?: 0.0,
                    driver.component.waveform ?: Waveform.SQUARE,
                    CircuitLogic.signalHz(driver.component),
                )
                driver != null -> DisplaySignal(pin.label, driver.component.name, if (logic?.outputs?.get(driver.id) == true) 1.0 else 0.0)
                logic?.nets?.get(net) != null -> DisplaySignal(pin.label, "supply", if (logic.nets[net] == true) 1.0 else 0.0)
                else -> null
            }
        }
        return DisplayFeed(signals = signals, time = timeSeconds)
    }

    private fun machineView(core: PlacedCircuitComponent, timeSeconds: Double): MachineView {
        val source = CircuitProgramStore.source(core.component, CircuitProgramLanguage.ASSEMBLY)
        val steps = (timeSeconds * instructionsPerSecond(core.component)).toLong()
        val machine = RiscVRuntime.stateAt(core.id + "|" + core.component.key, source, steps)
        val technology = when {
            "spaser" in core.component.typeName.lowercase() -> "SPASER + GST"
            "photonic" in core.component.typeName.lowercase() -> "Silicon photonic"
            else -> "Electronic CMOS"
        }
        if (machine == null) {
            return MachineView(core.component.name, technology, 0, "", emptyList(), emptyList(), 0, 0, true,
                RiscVRuntime.error(core.id + "|" + core.component.key, source) ?: "program did not assemble")
        }
        val names = listOf("a0" to 10, "a1" to 11, "a2" to 12, "a3" to 13, "t0" to 5, "t1" to 6, "s0" to 8, "sp" to 2)
        return MachineView(
            core = core.component.name,
            technology = technology,
            pc = machine.pc,
            instruction = machine.lastInstruction,
            registers = names.map { (n, i) -> n to machine.x[i] },
            outputs = machine.outputs.toList(),
            outputCount = machine.outputCount,
            steps = machine.steps,
            halted = machine.halted,
        )
    }

    private fun extractText(code: String): String {
        val strings = buildList {
            printCall.findAll(code).forEach { add(it.groupValues[1]) }
            coutString.findAll(code).forEach { add(it.groupValues[1]) }
        }.map(::unescape).filter { it.isNotEmpty() }.take(4)
        return strings.joinToString("\n").take(120)
    }

    private fun extractCommands(code: String): List<DisplayCommand> {
        val commands = mutableListOf<DisplayCommand>()
        drawRectCall.findAll(code).forEach { m ->
            commands += DisplayCommand.Rect(normX(m.groupValues[1]), normY(m.groupValues[2]), normX(m.groupValues[3]), normY(m.groupValues[4]))
        }
        drawLineCall.findAll(code).forEach { m ->
            commands += DisplayCommand.Line(normX(m.groupValues[1]), normY(m.groupValues[2]), normX(m.groupValues[3]), normY(m.groupValues[4]))
        }
        drawCircleCall.findAll(code).forEach { m ->
            commands += DisplayCommand.Circle(normX(m.groupValues[1]), normY(m.groupValues[2]), normX(m.groupValues[3]))
        }
        drawTextCall.findAll(code).forEach { m ->
            commands += DisplayCommand.Text(normX(m.groupValues[1]), normY(m.groupValues[2]), unescape(m.groupValues[3]).take(48))
        }
        return commands.take(80)
    }

    private fun normX(value: String): Float {
        val number = value.toDoubleOrNull() ?: 0.0
        return (if (number in 0.0..1.0) number else number / 320.0).toFloat().coerceIn(0f, 1f)
    }

    private fun normY(value: String): Float {
        val number = value.toDoubleOrNull() ?: 0.0
        return (if (number in 0.0..1.0) number else number / 240.0).toFloat().coerceIn(0f, 1f)
    }

    private fun unescape(value: String): String = value
        .replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\")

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
}

// ── Rendering: every display type draws its feed in its own way ───────────────────────────

/** How a display technology presents an image. */
enum class DisplayKind { SEVEN_SEGMENT, DOT_MATRIX, LED_BAR, CHARACTER_LCD, EPAPER, TFT, OLED_MONO, AMOLED, SUPER_AMOLED }

/** A screen-space primitive; x/y/w/h are fractions of the screen, sizes fractions of its height. */
sealed interface DisplayItem {
    data class Box(val x: Float, val y: Float, val w: Float, val h: Float, val color: Int, val filled: Boolean = true) : DisplayItem
    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val color: Int, val width: Float = 0.012f) : DisplayItem
    data class Dot(val x: Float, val y: Float, val r: Float, val color: Int, val filled: Boolean = true) : DisplayItem
    /** [align]: 0 left, 1 centre, 2 right. [size] is the text height as a fraction of the screen height. */
    data class Label(val x: Float, val y: Float, val size: Float, val text: String, val color: Int, val align: Int = 0, val bold: Boolean = false, val mono: Boolean = true) : DisplayItem
}

data class DisplayScene(val background: Int, val items: List<DisplayItem>)

object DisplayRenderer {

    fun kindOf(component: CircuitComponent): DisplayKind {
        val type = component.typeName.lowercase()
        val name = component.name.uppercase()
        return when {
            "seven-segment" in type -> DisplayKind.SEVEN_SEGMENT
            "8-bit" in type && "MATRIX" in name -> DisplayKind.DOT_MATRIX
            "8-bit" in type && "BAR" in name -> DisplayKind.LED_BAR
            "8-bit" in type -> DisplayKind.SEVEN_SEGMENT
            "character lcd" in type -> DisplayKind.CHARACTER_LCD
            "e-paper" in type -> DisplayKind.EPAPER
            "superamoled" in type -> DisplayKind.SUPER_AMOLED
            "amoled" in type -> DisplayKind.AMOLED
            "oled" in type -> DisplayKind.OLED_MONO
            else -> DisplayKind.TFT
        }
    }

    private fun digitCount(component: CircuitComponent): Int = when {
        "8DIGIT" in component.name.uppercase() || ("8-bit" in component.typeName.lowercase()) -> 8
        else -> 4
    }

    private class Palette(val bg: Int, val ink: Int, val dim: Int, val accents: IntArray)

    private fun palette(kind: DisplayKind, accent: Int): Palette = when (kind) {
        DisplayKind.SUPER_AMOLED -> Palette(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF3A3A44.toInt(),
            intArrayOf(0xFF4FD8FF.toInt(), 0xFFFF4FD8.toInt(), 0xFF7CFF6B.toInt(), 0xFFFFC233.toInt(), 0xFFB18CFF.toInt()))
        DisplayKind.AMOLED -> Palette(0xFF000000.toInt(), 0xFFEFEFEF.toInt(), 0xFF34343C.toInt(),
            intArrayOf(0xFF6EE7FF.toInt(), 0xFFFF6BA8.toInt(), 0xFF8BEA7A.toInt(), 0xFFFFCF5A.toInt(), 0xFFA88BFF.toInt()))
        DisplayKind.TFT -> Palette(0xFF0B1A33.toInt(), 0xFFE8F0FF.toInt(), 0xFF2A3B5C.toInt(),
            intArrayOf(0xFF5AC8FA.toInt(), 0xFFFF9F43.toInt(), 0xFF7CE2BB.toInt(), 0xFFFFE066.toInt(), 0xFFFF6B6B.toInt()))
        DisplayKind.OLED_MONO -> Palette(0xFF000000.toInt(), accent, argbWithAlpha(accent, 70), intArrayOf(accent))
        DisplayKind.EPAPER -> Palette(0xFFE9E6DF.toInt(), 0xFF1E1E1E.toInt(), 0xFFB9B5AC.toInt(), intArrayOf(0xFF1E1E1E.toInt(), 0xFF5A5A5A.toInt()))
        DisplayKind.CHARACTER_LCD -> Palette(0xFF8DC63F.toInt(), 0xFF16240A.toInt(), 0x2216240A, intArrayOf(0xFF16240A.toInt()))
        DisplayKind.SEVEN_SEGMENT -> Palette(0xFF0A0A0A.toInt(), 0xFFFF3B30.toInt(), 0x26FF3B30, intArrayOf(0xFFFF3B30.toInt()))
        DisplayKind.DOT_MATRIX, DisplayKind.LED_BAR -> Palette(0xFF0C0C0C.toInt(), 0xFFFF453A.toInt(), 0x30FF453A, intArrayOf(0xFFFF453A.toInt()))
    }

    /** The scene a display shows for [output] (null or inactive means switched off). */
    fun scene(component: CircuitComponent, output: CircuitOutputState?): DisplayScene {
        val kind = kindOf(component)
        val look = CircuitVisuals.appearance(component)
        val p = palette(kind, look.accentColor)
        if (output == null || !output.active) return DisplayScene(0xFF05070A.toInt(), emptyList())
        val feed = output.display ?: DisplayFeed()
        val items = when (kind) {
            DisplayKind.SEVEN_SEGMENT -> segments(numberText(feed, digitCount(component)), digitCount(component), p)
            DisplayKind.DOT_MATRIX -> matrix(feed, p)
            DisplayKind.LED_BAR -> bar(feed, p)
            DisplayKind.CHARACTER_LCD -> characters(feed, component, p)
            else -> graphic(feed, kind, p)
        }
        return DisplayScene(p.bg, items)
    }

    // ── Graphic panels: TFT, OLED, AMOLED, Super AMOLED, e-paper ──

    private fun graphic(feed: DisplayFeed, kind: DisplayKind, p: Palette): List<DisplayItem> {
        val out = mutableListOf<DisplayItem>()
        fun accent(i: Int) = p.accents[i % p.accents.size]
        val machine = feed.machine
        when {
            machine != null -> {
                out += DisplayItem.Box(0f, 0f, 1f, 0.13f, argbWithAlpha(accent(0), if (kind == DisplayKind.EPAPER) 60 else 70))
                out += DisplayItem.Label(0.03f, 0.02f, 0.09f, "RV32I · ${machine.technology}", p.ink, bold = true)
                if (machine.error != null) {
                    out += DisplayItem.Label(0.5f, 0.45f, 0.08f, "ASSEMBLY ERROR", accent(1), align = 1, bold = true)
                    out += DisplayItem.Label(0.5f, 0.58f, 0.06f, machine.error.take(40), p.ink, align = 1)
                    return out
                }
                out += DisplayItem.Label(0.03f, 0.16f, 0.075f, "PC %08X".format(machine.pc), accent(2), bold = true)
                out += DisplayItem.Label(0.03f, 0.25f, 0.07f, "▶ " + machine.instruction.take(26), p.ink)
                machine.registers.take(6).forEachIndexed { i, (name, value) ->
                    val col = i % 2
                    val row = i / 2
                    out += DisplayItem.Label(0.03f + col * 0.27f, 0.36f + row * 0.09f, 0.065f, "%-2s %d".format(name, value), if (row == 0) accent(3) else p.ink)
                }
                // The results: newest at the top, and a bar chart of them across the bottom.
                out += DisplayItem.Label(0.62f, 0.16f, 0.065f, "OUTPUT", accent(1), bold = true)
                machine.outputs.takeLast(5).reversed().forEachIndexed { i, v ->
                    out += DisplayItem.Label(0.62f, 0.25f + i * 0.085f, 0.07f, v.toString(), if (i == 0) accent(1) else p.ink, bold = i == 0)
                }
                val bars = machine.outputs.takeLast(16)
                if (bars.isNotEmpty()) {
                    val max = bars.maxOf { abs(it.toLong()) }.coerceAtLeast(1)
                    val w = 0.94f / 16
                    bars.forEachIndexed { i, v ->
                        val h = 0.2f * (abs(v.toLong()).toFloat() / max)
                        out += DisplayItem.Box(0.03f + i * w, 0.9f - h, w * 0.78f, h.coerceAtLeast(0.006f), accent(i))
                    }
                }
                out += DisplayItem.Label(0.03f, 0.92f, 0.055f, "${machine.steps} instr · ${machine.outputCount} results" + if (machine.halted) " · done" else "", p.dim.let { if (kind == DisplayKind.EPAPER) 0xFF5A5A5A.toInt() else argbWithAlpha(p.ink, 150) })
            }
            feed.commands.isNotEmpty() || feed.text.isNotEmpty() -> {
                feed.commands.forEachIndexed { i, cmd ->
                    val c = accent(i)
                    when (cmd) {
                        is DisplayCommand.Rect -> out += DisplayItem.Box(cmd.x, cmd.y, cmd.width, cmd.height, c, filled = i % 2 == 1)
                        is DisplayCommand.Line -> out += DisplayItem.Line(cmd.x1, cmd.y1, cmd.x2, cmd.y2, c)
                        is DisplayCommand.Circle -> out += DisplayItem.Dot(cmd.x, cmd.y, cmd.radius, c, filled = false)
                        is DisplayCommand.Text -> out += DisplayItem.Label(cmd.x, cmd.y, 0.08f, cmd.value, p.ink, bold = true)
                    }
                }
                if (feed.text.isNotEmpty() && feed.commands.none { it is DisplayCommand.Text }) {
                    val lines = feed.text.lines().filter { it.isNotBlank() }.take(4)
                    lines.forEachIndexed { i, line ->
                        out += DisplayItem.Label(0.5f, 0.5f - lines.size * 0.07f + i * 0.14f, 0.11f, line, if (i == 0) accent(0) else p.ink, align = 1, bold = true)
                    }
                }
            }
            feed.signals.isNotEmpty() -> {
                val rows = feed.signals.take(4)
                val rowH = 0.92f / rows.size
                rows.forEachIndexed { i, s ->
                    val top = 0.04f + i * rowH
                    val c = accent(i)
                    out += DisplayItem.Label(0.03f, top, (rowH * 0.28f).coerceAtMost(0.08f), "${s.pin} ← ${s.source}", p.ink, bold = true)
                    // A trace of the last two seconds, newest at the right.
                    val samples = 48
                    var prevX = 0f
                    var prevY = 0f
                    for (k in 0..samples) {
                        val t = feed.time - 2.0 + 2.0 * k / samples
                        val level = s.waveform?.level(t * s.hz) ?: s.level
                        val x = 0.03f + 0.72f * k / samples
                        val y = top + rowH * (0.88f - 0.5f * level.toFloat())
                        if (k > 0) {
                            if (s.waveform == Waveform.SQUARE || s.waveform == Waveform.PULSE || s.waveform == null) {
                                out += DisplayItem.Line(prevX, prevY, x, prevY, c, 0.014f)
                                if (y != prevY) out += DisplayItem.Line(x, prevY, x, y, c, 0.014f)
                            } else out += DisplayItem.Line(prevX, prevY, x, y, c, 0.014f)
                        }
                        prevX = x; prevY = y
                    }
                    out += DisplayItem.Label(0.97f, top + rowH * 0.35f, (rowH * 0.42f).coerceAtMost(0.14f),
                        if (s.waveform != null && s.waveform != Waveform.SQUARE) "%.2f".format(s.level) else if (s.level >= 0.5) "1" else "0",
                        c, align = 2, bold = true)
                }
            }
            else -> {
                out += DisplayItem.Label(0.5f, 0.42f, 0.11f, "NO SIGNAL", p.ink, align = 1, bold = true)
                out += DisplayItem.Label(0.5f, 0.58f, 0.06f, "wire a data pin to a processor, gate or generator", argbWithAlpha(p.ink, 160), align = 1, mono = false)
            }
        }
        return out
    }

    // ── Seven-segment and 8-digit displays ──

    private fun numberText(feed: DisplayFeed, digits: Int): String {
        val m = feed.machine
        val raw = when {
            m != null && m.error != null -> "Err"
            m != null -> (m.outputs.lastOrNull() ?: m.pc).toString()
            feed.text.isNotEmpty() -> feed.text.lines().first().filter { it.isLetterOrDigit() || it == '-' || it == ' ' }
            feed.signals.isNotEmpty() -> feed.signals.joinToString("") { s ->
                if (s.waveform != null && s.waveform != Waveform.SQUARE && s.waveform != Waveform.PULSE) ((s.level * 99).toInt()).toString().padStart(2, '0')
                else if (s.level >= 0.5) "1" else "0"
            }
            feed.commands.isNotEmpty() -> feed.commands.size.toString()
            else -> "-".repeat(digits)
        }
        return raw.uppercase().takeLast(digits).padStart(digits, ' ')
    }

    private val segmentMap: Map<Char, Int> = mapOf(
        '0' to 0b0111111, '1' to 0b0000110, '2' to 0b1011011, '3' to 0b1001111, '4' to 0b1100110,
        '5' to 0b1101101, '6' to 0b1111101, '7' to 0b0000111, '8' to 0b1111111, '9' to 0b1101111,
        'A' to 0b1110111, 'B' to 0b1111100, 'C' to 0b0111001, 'D' to 0b1011110, 'E' to 0b1111001,
        'F' to 0b1110001, 'H' to 0b1110110, 'L' to 0b0111000, 'O' to 0b0111111, 'P' to 0b1110011,
        'R' to 0b1010000, 'U' to 0b0111110, '-' to 0b1000000, ' ' to 0,
    )

    private fun segments(text: String, digits: Int, p: Palette): List<DisplayItem> {
        val out = mutableListOf<DisplayItem>()
        val cw = 1f / digits
        text.forEachIndexed { i, ch ->
            val mask = segmentMap[ch] ?: segmentMap[ch.uppercaseChar()] ?: 0b1000000
            val x0 = i * cw + cw * 0.18f
            val w = cw * 0.6f
            val y0 = 0.12f
            val h = 0.76f
            val t = 0.07f
            // a b c d e f g
            val segs = listOf(
                floatArrayOf(x0, y0, x0 + w, y0), floatArrayOf(x0 + w, y0, x0 + w, y0 + h / 2),
                floatArrayOf(x0 + w, y0 + h / 2, x0 + w, y0 + h), floatArrayOf(x0, y0 + h, x0 + w, y0 + h),
                floatArrayOf(x0, y0 + h / 2, x0, y0 + h), floatArrayOf(x0, y0, x0, y0 + h / 2),
                floatArrayOf(x0, y0 + h / 2, x0 + w, y0 + h / 2),
            )
            segs.forEachIndexed { s, seg ->
                val on = mask and (1 shl s) != 0
                out += DisplayItem.Line(seg[0], seg[1], seg[2], seg[3], if (on) p.ink else p.dim, t)
            }
        }
        return out
    }

    // ── LED dot matrix (8x8) and LED bar ──

    private fun rowsOfBits(feed: DisplayFeed): List<Int> {
        val m = feed.machine
        return when {
            m != null -> m.outputs.takeLast(8).map { it and 0xFF }
            feed.signals.isNotEmpty() -> {
                // A scrolling plot: each column is one moment, newest on the right.
                val s = feed.signals.first()
                val columns = (0 until 8).map { k ->
                    val t = feed.time - (7 - k) * 0.12
                    val level = s.waveform?.level(t * s.hz) ?: s.level
                    (level * 7.99).toInt().coerceIn(0, 7)
                }
                (0 until 8).map { row -> columns.foldIndexed(0) { k, acc, h -> if (7 - row <= h) acc or (1 shl (7 - k)) else acc } }
            }
            feed.text.isNotEmpty() -> feed.text.take(8).map { it.code and 0xFF }
            feed.commands.isNotEmpty() -> feed.commands.take(8).map { cmd -> (cmd.hashCode() and 0xFF) }
            else -> emptyList()
        }
    }

    private fun matrix(feed: DisplayFeed, p: Palette): List<DisplayItem> {
        val rows = rowsOfBits(feed).let { List(8 - it.size) { 0 } + it }
        val out = mutableListOf<DisplayItem>()
        for (r in 0 until 8) for (c in 0 until 8) {
            val on = rows[r] and (1 shl (7 - c)) != 0
            out += DisplayItem.Dot((c + 0.5f) / 8f, (r + 0.5f) / 8f, 0.045f, if (on) p.ink else p.dim)
        }
        return out
    }

    private fun bar(feed: DisplayFeed, p: Palette): List<DisplayItem> {
        val bits = rowsOfBits(feed).lastOrNull() ?: 0
        return (0 until 8).map { c ->
            val on = bits and (1 shl (7 - c)) != 0
            DisplayItem.Box(c / 8f + 0.012f, 0.18f, 1f / 8f - 0.024f, 0.64f, if (on) p.ink else p.dim)
        }
    }

    // ── Character LCDs ──

    private fun characters(feed: DisplayFeed, component: CircuitComponent, p: Palette): List<DisplayItem> {
        val big = "20X4" in component.name.uppercase()
        val cols = if (big) 20 else 16
        val rowsN = if (big) 4 else 2
        val m = feed.machine
        val lines = when {
            m != null && m.error != null -> listOf("RV32I ERROR", m.error)
            m != null -> listOf(
                "PC%04X %s".format(m.pc and 0xFFFF, m.instruction),
                "OUT " + m.outputs.takeLast(4).joinToString(" "),
                "a0=${m.registers.firstOrNull()?.second ?: 0}",
                "${m.steps} instr",
            )
            feed.text.isNotEmpty() -> feed.text.lines()
            feed.signals.isNotEmpty() -> feed.signals.map { s ->
                "${s.pin}=" + if (s.waveform != null && s.waveform != Waveform.SQUARE) "%.2f".format(s.level) else if (s.level >= 0.5) "1" else "0"
            }.chunked(2).map { it.joinToString(" ") }
            feed.commands.isNotEmpty() -> listOf("GFX ${feed.commands.size} cmds", "drawn")
            else -> listOf("NO SIGNAL")
        }
        val out = mutableListOf<DisplayItem>()
        val cw = 0.96f / cols
        val ch = 0.9f / rowsN
        for (r in 0 until rowsN) {
            val text = (lines.getOrNull(r) ?: "").take(cols).padEnd(cols)
            for (c in 0 until cols) {
                val x = 0.02f + c * cw
                val y = 0.05f + r * ch
                out += DisplayItem.Box(x + cw * 0.06f, y + ch * 0.06f, cw * 0.88f, ch * 0.88f, p.dim)
                if (text[c] != ' ') out += DisplayItem.Label(x + cw / 2f, y + ch * 0.12f, ch * 0.72f, text[c].toString(), p.ink, align = 1, bold = true)
            }
        }
        return out
    }
}
