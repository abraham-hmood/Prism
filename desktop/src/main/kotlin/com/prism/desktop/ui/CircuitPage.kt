package com.prism.desktop.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.launcher.circuits.BoardHole
import com.prism.launcher.circuits.BoardSide
import com.prism.launcher.circuits.CircuitCatalog
import com.prism.launcher.circuits.CircuitComponent
import com.prism.launcher.circuits.CircuitComponentType
import com.prism.launcher.circuits.CircuitLibrary
import com.prism.launcher.circuits.CircuitNode
import com.prism.launcher.circuits.CircuitOutputKind
import com.prism.launcher.circuits.CircuitOutputState
import com.prism.launcher.circuits.CircuitPins
import com.prism.launcher.circuits.CircuitPower
import com.prism.launcher.circuits.CircuitProgramLanguage
import com.prism.launcher.circuits.CircuitProgramStore
import com.prism.launcher.circuits.CircuitProject
import com.prism.launcher.circuits.CircuitSession
import com.prism.launcher.circuits.CircuitSimulation
import com.prism.launcher.circuits.CircuitTheme
import com.prism.launcher.circuits.CircuitVisuals
import com.prism.launcher.circuits.SpaserField
import com.prism.launcher.circuits.spaserBandColor
import com.prism.launcher.circuits.CircuitWire
import com.prism.launcher.circuits.EdaDesign
import com.prism.launcher.circuits.EdaSubstrate
import com.prism.launcher.circuits.MeterMode
import com.prism.launcher.circuits.PinRole
import com.prism.launcher.circuits.PlacedCircuitComponent
import com.prism.launcher.circuits.PowerRail
import com.prism.launcher.circuits.RailKind
import com.prism.launcher.circuits.argbWithAlpha
import com.prism.launcher.circuits.blendArgb
import com.prism.launcher.circuits.describe
import com.prism.launcher.circuits.placedById
import com.prism.launcher.circuits.power
import com.prism.launcher.circuits.simulate
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class CircuitMode { LIBRARY, BOARD }

private fun PrismColors.circuitTheme(): CircuitTheme = CircuitTheme(
    background = background.toArgb(),
    surface = surface.toArgb(),
    raised = surfaceRaised.toArgb(),
    card = card.toArgb(),
    text = onSurface.toArgb(),
    muted = muted.toArgb(),
    faint = faint.toArgb(),
    divider = divider.toArgb(),
    accent = accent.toArgb(),
    onAccent = background.toArgb(),
    warning = Color(0xFFFFBF69).toArgb(),
    destructive = destructive.toArgb(),
    positive = destructive.toArgb(),
    negative = Color(0xFF5CAEFF).toArgb(),
)

/**
 * Circuits on desktop.
 *
 * The start screen is the same ten examples and user/AI library as Android. The circuit icon
 * floats over both modes; pressing it from the library opens the infinite breadboard, and pressing
 * it there returns to the library. The board itself is endless while the four power rails stay
 * pinned to the left and right edges, like the rails moulded into a real breadboard.
 */
@Composable
fun CircuitPage() {
    val colors = LocalPrismColors.current
    var mode by remember { mutableStateOf(CircuitMode.LIBRARY) }
    var session by remember { mutableStateOf(CircuitWorkspaceProxy.session()) }
    var projectName by remember { mutableStateOf(CircuitWorkspaceProxy.name()) }
    // Non-null while the EDA layout is open: the same session, plus layers, substrate and traces.
    var eda by remember { mutableStateOf<EdaDesign?>(null) }

    fun setEda(design: EdaDesign) {
        eda = design
        session = design.session
        com.prism.launcher.circuits.CircuitWorkspace.eda = design
        CircuitWorkspaceProxy.set(design.session, projectName, CircuitWorkspaceProxy.projectId())
    }

    DisposableEffect(Unit) {
        val listener = {
            val next = CircuitWorkspaceProxy.session()
            session = next
            projectName = CircuitWorkspaceProxy.name()
            // An agent tool edited the circuit while the EDA layout is open: keep the geometry,
            // route whatever wire is new.
            eda?.let { d ->
                if (d.session != next) {
                    val synced = d.withSession(next)
                    eda = if (synced.session.wires.all { it.id in synced.traces }) {
                        synced.copy(traces = synced.traces.filterKeys { k -> synced.session.wires.any { it.id == k } })
                    } else synced.rerouted()
                }
            }
            Unit
        }
        CircuitWorkspaceProxy.addListener(listener)
        onDispose { CircuitWorkspaceProxy.removeListener(listener) }
    }

    if (mode == CircuitMode.LIBRARY) {
        CircuitLibraryScreen(
            colors = colors,
            onOpen = { project ->
                session = project.session
                projectName = project.name
                eda = project.eda
                com.prism.launcher.circuits.CircuitWorkspace.eda = project.eda
                CircuitWorkspaceProxy.set(project.session, project.name, project.id)
                mode = CircuitMode.BOARD
            },
            onEda = {
                projectName = "Untitled design"
                CircuitWorkspaceProxy.set(CircuitSession(), projectName, null)
                setEda(EdaDesign())
                mode = CircuitMode.BOARD
            },
            onBlank = {
                eda = null
                session = CircuitSession()
                projectName = "Untitled circuit"
                CircuitWorkspaceProxy.set(session, projectName, null)
                mode = CircuitMode.BOARD
            },
            onOpenBoard = {
                session = CircuitWorkspaceProxy.session()
                projectName = CircuitWorkspaceProxy.name()
                val last = com.prism.launcher.circuits.CircuitWorkspace.eda
                eda = last?.takeIf { it.session == session }
                mode = CircuitMode.BOARD
            },
        )
    } else {
        CircuitBoardScreen(
            session = session,
            projectName = projectName,
            eda = eda,
            onEdaChange = { setEda(it) },
            onSessionChange = { updated ->
                val design = eda
                if (design != null) {
                    setEda(design.withSession(updated))
                } else {
                    session = updated
                    CircuitWorkspaceProxy.set(updated, projectName, CircuitWorkspaceProxy.projectId())
                }
            },
            onBack = { mode = CircuitMode.LIBRARY },
            onSave = {
                val saved = CircuitLibrary.save(projectName, session, author = "You", eda = eda)
                projectName = saved.name
                CircuitWorkspaceProxy.set(session, saved.name, saved.id)
            },
            onRename = { projectName = it },
        )
    }
}

/**
 * Small indirection so this file does not depend on the workspace object's shape at every call
 * site; the circuit state still lives in :core and is shared with Android and the agent tools.
 */
private object CircuitWorkspaceProxy {
    fun session(): CircuitSession = com.prism.launcher.circuits.CircuitWorkspace.session
    fun name(): String = com.prism.launcher.circuits.CircuitWorkspace.name
    fun projectId(): String? = com.prism.launcher.circuits.CircuitWorkspace.projectId
    fun set(session: CircuitSession, name: String, projectId: String?) =
        com.prism.launcher.circuits.CircuitWorkspace.set(session, name, projectId)
    fun addListener(listener: () -> Unit) =
        com.prism.launcher.circuits.CircuitWorkspace.addListener(listener)
    fun removeListener(listener: () -> Unit) =
        com.prism.launcher.circuits.CircuitWorkspace.removeListener(listener)
}

// ── Library ─────────────────────────────────────────────────────────────────────────────────

@Composable
private fun CircuitLibraryScreen(
    colors: PrismColors,
    onOpen: (CircuitProject) -> Unit,
    onBlank: () -> Unit,
    onOpenBoard: () -> Unit,
    onEda: () -> Unit,
) {
    val theme = remember(colors) { colors.circuitTheme() }
    Box(Modifier.fillMaxSize().background(colors.background)) {
        val saved = CircuitLibrary.savedCircuits()
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column {
                    Text("Circuits", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Text(
                        "Real breadboards, four power rails, and parts that look like the parts in your drawer.",
                        fontSize = 11.sp,
                        color = colors.muted,
                        modifier = Modifier.padding(top = 3.dp, bottom = 14.dp),
                    )
                }
            }
            item { LibrarySectionHeader("Example circuits", "${CircuitLibrary.examples.size} built-in designs", colors) }
            items(CircuitLibrary.examples, key = { it.id }) { project ->
                LibraryCard(project, colors, theme, onOpen)
            }
            val pcbs = CircuitLibrary.edaExamples.filter { it.eda?.substrate == EdaSubstrate.PCB }
            val ics = CircuitLibrary.edaExamples.filter { it.eda?.substrate == EdaSubstrate.IC }
            item { LibrarySectionHeader("PCB designs", "${pcbs.size} EDA examples", colors) }
            items(pcbs, key = { it.id }) { project -> LibraryCard(project, colors, theme, onOpen) }
            item { LibrarySectionHeader("IC designs", "${ics.size} EDA examples", colors) }
            items(ics, key = { it.id }) { project -> LibraryCard(project, colors, theme, onOpen) }
            item { LibrarySectionHeader("Your circuits", "Built here, or by the agent", colors) }
            if (saved.isEmpty()) {
                item {
                    Text(
                        "Nothing here yet. Start a blank breadboard, or ask the agent to build one with make_circuit.",
                        fontSize = 11.sp,
                        color = colors.faint,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                }
            } else {
                items(saved, key = { it.id }) { project -> LibraryCard(project, colors, theme, onOpen) }
            }
            item {
                Surface(
                    color = colors.surfaceRaised,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 5.dp).clickable { onBlank() },
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("+", fontSize = 24.sp, color = colors.accent)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Blank breadboard", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                            Text("Start from an empty infinite board", fontSize = 10.sp, color = colors.muted)
                        }
                        Text("›", fontSize = 22.sp, color = colors.accent)
                    }
                }
            }
            item {
                // EDA: the same parts and live simulation, as a PCB or IC layout with routed traces.
                Surface(
                    color = colors.surfaceRaised,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 3.dp).clickable { onEda() },
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("⌗", fontSize = 22.sp, color = colors.accent)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("EDA", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                            Text("Electronic design automation: PCB or IC layout, traces, layers, truth tables", fontSize = 10.sp, color = colors.muted)
                        }
                        Text("›", fontSize = 22.sp, color = colors.accent)
                    }
                }
            }
        }
        CircuitFab(
            modifier = Modifier.align(Alignment.BottomEnd).padding(22.dp),
            theme = theme,
            onClick = onOpenBoard,
        )
    }
}

@Composable
private fun LibrarySectionHeader(title: String, subtitle: String, colors: PrismColors) {
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 4.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.onSurface, modifier = Modifier.weight(1f))
        Text(subtitle, fontSize = 9.sp, color = colors.faint)
    }
}

@Composable
private fun LibraryCard(
    project: CircuitProject,
    colors: PrismColors,
    theme: CircuitTheme,
    onOpen: (CircuitProject) -> Unit,
) {
    Surface(
        color = colors.card,
        shape = RoundedCornerShape(13.dp),
        modifier = Modifier.fillMaxWidth().clickable { onOpen(project) },
    ) {
        Row(
            Modifier.padding(9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircuitPreview(project, theme, Modifier.size(112.dp, 78.dp))
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    project.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    project.summary,
                    fontSize = 10.sp,
                    color = colors.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = colors.surfaceRaised,
                        shape = RoundedCornerShape(5.dp),
                    ) {
                        Text(
                            if (project.builtIn) project.difficulty else project.author,
                            fontSize = 8.sp,
                            color = if (project.builtIn) Color(0xFFFFD166) else colors.accent,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        "  ${project.session.placed.size} parts · ${project.session.wires.size} wires",
                        fontSize = 8.sp,
                        color = colors.faint,
                    )
                }
            }
            Text("›", fontSize = 22.sp, color = colors.accent)
        }
    }
}

@Composable
private fun CircuitPreview(project: CircuitProject, theme: CircuitTheme, modifier: Modifier) {
    Canvas(modifier) {
        drawRoundRect(Color(theme.background), cornerRadius = CornerRadius(8f * density))
        val simulation = project.session.simulate()
        val placed = project.session.placed
        if (placed.isEmpty()) return@Canvas
        val padding = 8f * density
        val minCol = placed.minOf { it.hole.column }
        val maxCol = placed.maxOf { it.hole.column }
        val minRow = placed.minOf { it.hole.row }
        val maxRow = placed.maxOf { it.hole.row }
        val spanCol = (maxCol - minCol).coerceAtLeast(1).toFloat()
        val spanRow = (maxRow - minRow).coerceAtLeast(1).toFloat()
        fun xFor(column: Int): Float = padding + (column - minCol) / spanCol * (size.width - padding * 2f)
        fun yFor(row: Int): Float = padding + (row - minRow) / spanRow * (size.height - padding * 2f)
        fun point(node: CircuitNode): Offset? = when (node) {
            is CircuitNode.Hole -> Offset(xFor(node.hole.column), yFor(node.hole.row))
            is CircuitNode.Rail -> Offset(
                if (node.rail.side == BoardSide.LEFT) 3f * density else size.width - 3f * density,
                yFor(node.row),
            )
            is CircuitNode.Pin -> project.session.placedById(node.componentId)?.let {
                Offset(xFor(it.hole.column), yFor(it.hole.row))
            }
        }
        project.session.wires.forEach { wire ->
            val a = point(wire.from) ?: return@forEach
            val b = point(wire.to) ?: return@forEach
            drawLine(Color(wire.color).copy(alpha = 0.8f), a, b, 1.2f * density, cap = StrokeCap.Round)
        }
        placed.forEach { part ->
            drawCircuitBody(
                part.component,
                Offset(xFor(part.hole.column), yFor(part.hole.row)),
                18f * density,
                14f * density,
                density,
                null,
                output = simulation.outputFor(part.id),
            )
        }
    }
}

@Composable
private fun CircuitFab(modifier: Modifier, theme: CircuitTheme, onClick: () -> Unit) {
    Surface(
        color = Color(theme.accent),
        shape = CircleShape,
        shadowElevation = 10.dp,
        modifier = modifier.size(62.dp).clickable(onClick = onClick),
    ) {
        Canvas(Modifier.fillMaxSize().padding(14.dp)) {
            val ink = Color(theme.onAccent)
            val stroke = Stroke(1.7f * density, cap = StrokeCap.Round)
            val chip = Size(size.width * 0.46f, size.height * 0.46f)
            val chipTopLeft = Offset((size.width - chip.width) / 2f, (size.height - chip.height) / 2f)
            drawRoundRect(ink, chipTopLeft, chip, CornerRadius(2f * density), style = stroke)
            for (i in 0 until 3) {
                val y = chipTopLeft.y + chip.height * (i + 1) / 4f
                drawLine(ink, Offset(chipTopLeft.x - 5f * density, y), Offset(chipTopLeft.x, y), 1.7f * density)
                drawLine(ink, Offset(chipTopLeft.x + chip.width, y), Offset(chipTopLeft.x + chip.width + 5f * density, y), 1.7f * density)
            }
            for (i in 0 until 2) {
                val x = chipTopLeft.x + chip.width * (i + 1) / 3f
                drawLine(ink, Offset(x, chipTopLeft.y - 4f * density), Offset(x, chipTopLeft.y), 1.7f * density)
                drawLine(ink, Offset(x, chipTopLeft.y + chip.height), Offset(x, chipTopLeft.y + chip.height + 4f * density), 1.7f * density)
            }
            drawCircle(ink, 1.7f * density, Offset(chipTopLeft.x - 5f * density, chipTopLeft.y + chip.height * 0.25f))
            drawCircle(ink, 1.7f * density, Offset(chipTopLeft.x + chip.width + 5f * density, chipTopLeft.y + chip.height * 0.75f))
        }
    }
}

// ── Board ───────────────────────────────────────────────────────────────────────────────────

@Composable
private fun CircuitBoardScreen(
    session: CircuitSession,
    projectName: String,
    eda: EdaDesign?,
    onEdaChange: (EdaDesign) -> Unit,
    onSessionChange: (CircuitSession) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onRename: (String) -> Unit,
) {
    val colors = LocalPrismColors.current
    val circuitTheme = remember(colors) { colors.circuitTheme() }
    val flowTransition = rememberInfiniteTransition(label = "circuit-flow")
    val flowPhase by flowTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "electron-phase",
    )
    val composeDensity = LocalDensity.current
    val density = composeDensity.density
    val textMeasurer = rememberTextMeasurer()

    var offset by remember { mutableStateOf(Offset.Zero) }
    var scale by remember { mutableStateOf(1f) }
    var positioned by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<CircuitNode?>(null) }
    var inspectorId by remember { mutableStateOf<String?>(null) }
    var contextHole by remember { mutableStateOf<BoardHole?>(null) }
    var contextPos by remember { mutableStateOf(Offset.Zero) }

    var pickerOpen by remember { mutableStateOf(false) }
    var pickerHole by remember { mutableStateOf<BoardHole?>(null) }
    var pickerX by remember { mutableStateOf(120f) }
    var pickerY by remember { mutableStateOf(96f) }
    var pickerW by remember { mutableStateOf(620f) }
    var pickerH by remember { mutableStateOf(560f) }
    var query by remember { mutableStateOf("") }
    var typeOffset by remember { mutableStateOf(0) }
    var componentOffsets by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var selectedPart by remember { mutableStateOf<CircuitComponent?>(null) }

    var editing by remember { mutableStateOf<CircuitComponent?>(null) }
    var meterMode by remember { mutableStateOf(MeterMode.VOLTAGE) }
    var meterX by remember { mutableStateOf(-1f) }
    var meterY by remember { mutableStateOf(92f) }
    var meterW by remember { mutableStateOf(330f) }
    var meterH by remember { mutableStateOf(400f) }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color(circuitTheme.background)),
    ) {
        val pageW = with(composeDensity) { maxWidth.toPx() }
        val pageH = with(composeDensity) { maxHeight.toPx() }
        val spacingBase = 25.dp.value * density
        val spacing = spacingBase * scale

        fun holeAt(position: Offset): BoardHole = BoardHole(
            column = ((position.x - offset.x) / spacing).roundToInt(),
            row = ((position.y - offset.y) / spacing).roundToInt(),
        )

        fun geometry(placed: PlacedCircuitComponent): CircuitGeometry =
            circuitGeometry(placed, offset, spacing, density)

        fun pinAt(position: Offset): CircuitNode.Pin? {
            val radius = max(13f * density, spacing * 0.52f)
            var best: CircuitNode.Pin? = null
            var bestDistance = Float.MAX_VALUE
            for (placed in session.placed.asReversed()) {
                val g = geometry(placed)
                deskPinTargets(placed.component, g.center, g.width, g.height, density).forEach { target ->
                    val distance = (target.tip - position).getDistance()
                    if (distance <= radius && distance < bestDistance) {
                        bestDistance = distance
                        best = CircuitNode.Pin(placed.id, target.pin.id)
                    }
                }
            }
            return best
        }

        fun railAt(position: Offset): CircuitNode.Rail? {
            val left = floor((-offset.x / spacing)).toInt() - 2
            val right = ceil((pageW - offset.x) / spacing).toInt() + 2
            var best: CircuitNode.Rail? = null
            var bestDistance = Float.MAX_VALUE
            for (lane in com.prism.launcher.circuits.CircuitRails.lanesFor(left..right)) {
                for (rail in PowerRail.ALL) {
                    val column = com.prism.launcher.circuits.CircuitRails.columnFor(rail, lane)
                    val distance = abs(position.x - circuitRailX(rail, offset, spacing, column))
                    if (distance <= 13f * density && distance < bestDistance) {
                        bestDistance = distance
                        best = CircuitNode.Rail(rail, holeAt(position).row, column)
                    }
                }
            }
            return best
        }

        fun componentAt(position: Offset): PlacedCircuitComponent? {
            for (placed in session.placed.asReversed()) {
                val g = geometry(placed)
                if (position.x in (g.center.x - g.width / 2f - 4f * density)..(g.center.x + g.width / 2f + 4f * density) &&
                    position.y in (g.center.y - g.height / 2f - 4f * density)..(g.center.y + g.height / 2f + 4f * density)
                ) {
                    return placed
                }
            }
            return null
        }

        fun selectOrWire(node: CircuitNode) {
            val first = selected
            if (first == null) {
                selected = node
                return
            }
            if (first.key == node.key) {
                selected = null
                return
            }
            val updated = session.withWire(first, node)
            selected = null
            if (updated.wires.size > session.wires.size) onSessionChange(updated)
        }

        fun wireAt(position: Offset): CircuitWire? {
            val radius = 10f * density
            var best: CircuitWire? = null
            var bestDistance = Float.MAX_VALUE
            session.wires.asReversed().forEach { wire ->
                val a = circuitNodePoint(wire.from, session, offset, spacing, density, pageW) ?: return@forEach
                val b = circuitNodePoint(wire.to, session, offset, spacing, density, pageW) ?: return@forEach
                val distance = pointSegmentDistance(position, a, b)
                if (distance <= radius && distance < bestDistance) {
                    bestDistance = distance
                    best = wire
                }
            }
            return best
        }

        fun handleTap(position: Offset) {
            val pin = pinAt(position)
            if (pin != null) {
                selectOrWire(pin)
                return
            }
            val rail = railAt(position)
            if (rail != null) {
                selectOrWire(rail)
                return
            }
            val component = componentAt(position)
            if (component != null) {
                selected = null
                inspectorId = component.id
                return
            }
            selectOrWire(CircuitNode.Hole(holeAt(position)))
        }

        fun handleLongPress(position: Offset) {
            val component = componentAt(position)
            if (component != null) {
                selected = null
                inspectorId = component.id
            } else {
                contextPos = position
                contextHole = holeAt(position)
                pickerOpen = false
            }
        }

        fun handleDoubleTap(position: Offset) {
            val component = componentAt(position)
            if (component != null) {
                selected = null
                if (inspectorId == component.id) inspectorId = null
                onSessionChange(session.remove(component.id))
                return
            }
            val wire = wireAt(position) ?: return
            selected = null
            onSessionChange(session.withoutWire(wire.id))
        }

        if (eda != null) {
            EdaWorkspace(
                design = eda,
                projectName = projectName,
                theme = circuitTheme,
                onChange = onEdaChange,
                onBack = onBack,
                onSave = onSave,
                onReset = {
                    onEdaChange(EdaDesign(substrate = eda.substrate))
                    inspectorId = null
                    pickerOpen = false
                    editing = null
                },
                onLongPressEmpty = { hole, position ->
                    contextPos = position
                    contextHole = hole
                    pickerOpen = false
                },
                onOpenComponent = { id -> inspectorId = id },
            )
        }

        val tapHandler = rememberUpdatedState<(Offset) -> Unit> { position -> handleTap(position) }
        val longPressHandler = rememberUpdatedState<(Offset) -> Unit> { position -> handleLongPress(position) }
        val doubleTapHandler = rememberUpdatedState<(Offset) -> Unit> { position -> handleDoubleTap(position) }

        if (eda == null) Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged {
                    if (!positioned) {
                        offset = Offset(it.width / 2f, it.height / 2f)
                        positioned = true
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(0.55f, 2.6f)
                        val ratio = nextScale / scale
                        offset = centroid + (offset - centroid) * ratio + pan
                        scale = nextScale
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { tapHandler.value(it) },
                        onDoubleTap = { doubleTapHandler.value(it) },
                        onLongPress = { longPressHandler.value(it) },
                    )
                },
        ) {
            drawRect(Color(circuitTheme.background))
            drawBoard(
                session = session,
                offset = offset,
                spacing = spacing,
                scale = scale,
                density = density,
                textMeasurer = textMeasurer,
                selected = selected,
                boardWidth = size.width,
                boardHeight = size.height,
                theme = circuitTheme,
                phase = flowPhase,
            )
        }

        // Page chrome.
        if (eda == null) Surface(
            color = colors.surface.copy(alpha = 0.94f),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, colors.divider),
            modifier = Modifier.align(Alignment.TopStart).padding(16.dp).widthIn(max = 520.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBack) { Text("‹ Circuits", fontSize = 11.sp) }
                Column(Modifier.weight(1f)) {
                    Text(projectName, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${session.placed.size} parts · ${session.wires.size} wires · live simulation · tap a hole then another to wire",
                        fontSize = 9.sp,
                        color = colors.muted,
                    )
                }
                TextButton(onClick = onSave) { Text("Save", fontSize = 11.sp) }
                TextButton(onClick = {
                    onSessionChange(CircuitSession())
                    inspectorId = null
                    pickerOpen = false
                    editing = null
                }) { Text("Reset", fontSize = 11.sp, color = colors.destructive) }
            }
        }

        CircuitFab(
            modifier = Modifier.align(Alignment.BottomEnd).padding(22.dp),
            theme = circuitTheme,
            onClick = onBack,
        )

        if (contextHole != null) {
            DropdownMenu(
                expanded = true,
                onDismissRequest = { contextHole = null },
                offset = DpOffset(contextPos.x.dp, contextPos.y.dp),
            ) {
                Text(
                    "Hole ${contextHole!!.label}",
                    fontSize = 10.sp,
                    color = colors.faint,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                DropdownMenuItem(
                    text = { Text(if (session.vcc == contextHole) "Move VCC here" else "Multimeter VCC") },
                    onClick = {
                        onSessionChange(session.withVcc(contextHole!!))
                        contextHole = null
                    },
                )
                DropdownMenuItem(
                    text = { Text(if (session.gnd == contextHole) "Move GND here" else "Multimeter GND") },
                    onClick = {
                        onSessionChange(session.withGnd(contextHole!!))
                        contextHole = null
                    },
                )
                DropdownMenuItem(
                    text = { Text("Add component") },
                    onClick = {
                        pickerHole = contextHole
                        contextHole = null
                        selectedPart = null
                        query = ""
                        typeOffset = 0
                        componentOffsets = emptyMap()
                        pickerOpen = true
                    },
                )
                DropdownMenuItem(
                    text = { Text("Reset circuit", color = Color(0xFFFF9B8D)) },
                    onClick = {
                        if (eda != null) onEdaChange(EdaDesign(substrate = eda.substrate)) else onSessionChange(CircuitSession())
                        contextHole = null
                        pickerOpen = false
                    },
                )
            }
        }

        if (pickerOpen) {
            val widthDp = with(composeDensity) { pickerW.toDp() }
            val heightDp = with(composeDensity) { pickerH.toDp() }
            val matches = CircuitCatalog.matching(query)
            val page = matches.drop(typeOffset).take(4)
            Surface(
                color = colors.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, colors.divider),
                modifier = Modifier
                    .offset { IntOffset(pickerX.roundToInt(), pickerY.roundToInt()) }
                    .width(widthDp)
                    .height(heightDp),
            ) {
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().padding(14.dp)) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .pointerInput(pickerW, pickerH, pageW, pageH) {
                                    detectDragGestures { change, drag ->
                                        change.consume()
                                        pickerX = (pickerX + drag.x).coerceIn(8f, (pageW - pickerW - 8f).coerceAtLeast(8f))
                                        pickerY = (pickerY + drag.y).coerceIn(8f, (pageH - 80f).coerceAtLeast(8f))
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Memory, null, tint = colors.accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(7.dp))
                            Text("Add component", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { pickerOpen = false }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Filled.Close, "Close", tint = colors.muted, modifier = Modifier.size(16.dp))
                            }
                        }
                        OutlinedTextField(
                            value = query,
                            onValueChange = {
                                query = it
                                typeOffset = 0
                                componentOffsets = emptyMap()
                                selectedPart = null
                            },
                            singleLine = true,
                            label = { Text("Search power, OPU, OLED, microcontroller or a part", fontSize = 10.sp) },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            textStyle = TextStyle(fontSize = 12.sp),
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Types ${if (matches.isEmpty()) 0 else typeOffset + 1}–${(typeOffset + page.size).coerceAtMost(matches.size)} of ${matches.size}",
                                fontSize = 9.sp,
                                color = colors.faint,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { typeOffset = (typeOffset - 4).coerceAtLeast(0) }) {
                                Text("‹", fontSize = 18.sp)
                            }
                            TextButton(onClick = {
                                typeOffset = (typeOffset + 4).coerceAtMost(((matches.size - 1).coerceAtLeast(0) / 4) * 4)
                            }) { Text("›", fontSize = 18.sp) }
                        }
                        LazyColumn(Modifier.weight(1f)) {
                            items(page, key = { it.id }) { type ->
                                TypeSection(
                                    type = type,
                                    offset = componentOffsets[type.id] ?: 0,
                                    selected = selectedPart,
                                    onComponentOffset = { componentOffsets = componentOffsets + (type.id to it) },
                                    onSelect = { component ->
                                        selectedPart = component
                                    },
                                )
                            }
                            if (page.isEmpty()) {
                                item {
                                    Text(
                                        "No component types match “$query”.",
                                        color = colors.faint,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                selectedPart?.let { "Selected: ${it.name} (${it.typeName})" } ?: "Tap a part to select it",
                                fontSize = 9.sp,
                                color = colors.faint,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                enabled = selectedPart != null && pickerHole != null,
                                onClick = {
                                    val component = selectedPart ?: return@Button
                                    val hole = pickerHole ?: return@Button
                                    if (eda != null) onEdaChange(eda.withPart(component, hole))
                                    else onSessionChange(session.withPlaced(component, hole))
                                    pickerOpen = false
                                    pickerHole = null
                                    if (component.programmable) editing = component
                                },
                            ) { Text("Place on ${pickerHole?.label ?: "board"}", fontSize = 10.sp) }
                        }
                    }
                    ResizeGrip(
                        modifier = Modifier.align(Alignment.BottomEnd),
                        onDrag = { dx, dy ->
                            pickerW = (pickerW + dx).coerceIn(340f, pageW - 16f)
                            pickerH = (pickerH + dy).coerceIn(320f, pageH - 70f)
                        },
                    )
                }
            }
        }

        session.placedById(inspectorId ?: "")?.let { inspected ->
            ComponentInspector(
                placed = inspected,
                session = session,
                pageW = pageW,
                pageH = pageH,
                onClose = { inspectorId = null },
                onRemove = {
                    if (eda != null) onEdaChange(eda.withoutPart(inspected.id)) else onSessionChange(session.remove(inspected.id))
                    inspectorId = null
                },
                onToggle = if (inspected.component.archetype == com.prism.launcher.circuits.ComponentArchetype.LOGIC_INPUT) {
                    { on -> onSessionChange(session.withSwitch(inspected.id, on)) }
                } else null,
            )
        }

        if (session.vcc != null && session.gnd != null) {
            if (meterX < 0f) {
                LaunchedEffect(pageW, meterW) {
                    if (meterX < 0f) meterX = (pageW - meterW - 18f).coerceAtLeast(8f)
                }
            }
            val actualX = if (meterX < 0f) (pageW - meterW - 18f).coerceAtLeast(8f) else meterX
            MeterPanel(
                session = session,
                mode = meterMode,
                onMode = { meterMode = it },
                modifier = Modifier
                    .offset { IntOffset(actualX.roundToInt(), meterY.roundToInt()) }
                    .width(with(composeDensity) { meterW.toDp() })
                    .height(with(composeDensity) { meterH.toDp() }),
                onDrag = { dx, dy ->
                    meterX = (actualX + dx).coerceIn(8f, (pageW - meterW - 8f).coerceAtLeast(8f))
                    meterY = (meterY + dy).coerceIn(8f, (pageH - 80f).coerceAtLeast(8f))
                },
                onResize = { dx, dy ->
                    meterW = (meterW + dx).coerceIn(280f, pageW - 16f)
                    meterH = (meterH + dy).coerceIn(320f, pageH - 70f)
                },
            )
        }

        editing?.let { component ->
            CircuitProgramEditor(component = component, onClose = { editing = null })
        }
    }
}

private data class CircuitGeometry(val center: Offset, val width: Float, val height: Float)

private fun circuitGeometry(
    placed: PlacedCircuitComponent,
    offset: Offset,
    spacing: Float,
    density: Float,
): CircuitGeometry {
    val look = CircuitVisuals.appearance(placed.component)
    return CircuitGeometry(
        center = Offset(offset.x + placed.hole.column * spacing, offset.y + placed.hole.row * spacing),
        width = max(look.widthHoles * spacing, 22f * density),
        height = max(look.heightHoles * spacing, 18f * density),
    )
}

private fun pointSegmentDistance(point: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared == 0f) return (point - a).getDistance()
    val t = (((point.x - a.x) * dx + (point.y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
    return (point - Offset(a.x + t * dx, a.y + t * dy)).getDistance()
}

private fun circuitRailX(rail: PowerRail, offset: Offset, spacing: Float, column: Int? = null): Float =
    offset.x + (column ?: com.prism.launcher.circuits.CircuitRails.defaultColumn(rail)) * spacing

private fun circuitNodePoint(
    node: CircuitNode,
    session: CircuitSession,
    offset: Offset,
    spacing: Float,
    density: Float,
    boardWidth: Float,
): Offset? = when (node) {
    is CircuitNode.Hole -> Offset(offset.x + node.hole.column * spacing, offset.y + node.hole.row * spacing)
    is CircuitNode.Rail -> Offset(circuitRailX(node.rail, offset, spacing, node.column), offset.y + node.row * spacing)
    is CircuitNode.Pin -> {
        val placed = session.placedById(node.componentId)
        if (placed == null) null
        else {
            val g = circuitGeometry(placed, offset, spacing, density)
            deskPinTargets(placed.component, g.center, g.width, g.height, density)
                .firstOrNull { it.pin.id == node.pinId }?.tip
        }
    }
}

private fun DrawScope.drawBoard(
    session: CircuitSession,
    offset: Offset,
    spacing: Float,
    scale: Float,
    density: Float,
    textMeasurer: TextMeasurer,
    selected: CircuitNode?,
    boardWidth: Float,
    boardHeight: Float,
    theme: CircuitTheme,
    phase: Float,
) {
    val left = floor((-offset.x / spacing)).toInt() - 1
    val right = ceil((boardWidth - offset.x) / spacing).toInt() + 1
    val top = floor((-offset.y / spacing)).toInt() - 1
    val bottom = ceil((boardHeight - offset.y) / spacing).toInt() + 1
    // Signal generators are periodic in time; the flow animation redraws every frame.
    val simulation = session.simulate((System.nanoTime() / 1_000_000_000.0) % 3600.0)
    val power = simulation.power

    drawRails(session, power, density, textMeasurer, theme, offset, spacing, left, right)

    val section = Color(theme.divider)
    val columnStyle = TextStyle(
        color = Color(theme.faint),
        fontSize = (9f * density / density).sp,
        fontFamily = FontFamily.Monospace,
    )
    for (column in left..right) {
        if (Math.floorMod(column, 5) != 0) continue
        val x = offset.x + column * spacing
        drawLine(section, Offset(x, 0f), Offset(x, size.height), 1f)
        if (scale >= 0.8f) {
            val layout = textMeasurer.measure(AnnotatedString(columnLabel(column)), columnStyle)
            drawText(layout, topLeft = Offset(x + 4f, 8f))
        }
    }
    for (row in top..bottom) {
        if (Math.floorMod(row, 5) != 0) continue
        val y = offset.y + row * spacing
        drawLine(section, Offset(0f, y), Offset(size.width, y), 1f)
    }

    val holeRadius = (2.5f * density * scale).coerceAtLeast(1.7f)
    val railXs = com.prism.launcher.circuits.CircuitRails.lanesFor(left..right).flatMap { lane ->
        PowerRail.ALL.map { rail ->
            circuitRailX(rail, offset, spacing, com.prism.launcher.circuits.CircuitRails.columnFor(rail, lane))
        }
    }
    for (column in left..right) {
        val x = offset.x + column * spacing
        if (x < -spacing || x > size.width + spacing) continue
        if (railXs.any { abs(x - it) <= 10f * density }) continue
        for (row in top..bottom) {
            val y = offset.y + row * spacing
            if (y < -spacing || y > size.height + spacing) continue
            drawCircle(Color(theme.boardHole), holeRadius, Offset(x, y))
            drawCircle(Color(theme.boardHoleInner), holeRadius * 0.46f, Offset(x, y))
        }
    }

    session.wires.forEach { wire ->
        val from = circuitNodePoint(wire.from, session, offset, spacing, density, boardWidth) ?: return@forEach
        val to = circuitNodePoint(wire.to, session, offset, spacing, density, boardWidth) ?: return@forEach
        drawLine(Color(0x96000000), from, to, 5.2f * density, cap = StrokeCap.Round)
        drawLine(Color(wire.color), from, to, 2.4f * density, cap = StrokeCap.Round)
    }

    drawElectronFlow(session, simulation, theme, phase, offset, spacing, density, boardWidth)
    drawSpaserLinks(session, simulation, offset, spacing, density)

    session.placed.forEach { placed ->
        val g = circuitGeometry(placed, offset, spacing, density)
        val connected = CircuitPins.pinsFor(placed.component)
            .filter { pin -> session.wires.any { it.touches(CircuitNode.Pin(placed.id, pin.id)) } }
            .map { it.id }
            .toSet()
        val output = simulation.outputFor(placed.id)
        drawCircuitBody(placed.component, g.center, g.width, g.height, density, textMeasurer, output, phase)
        drawCircuitPins(
            placed.component,
            g.center,
            g.width,
            g.height,
            density,
            textMeasurer,
            labels = scale >= 0.95f,
            connected = connected,
        )
        drawCircle(
            if (power.isPowered(placed.id)) Color(theme.accent) else Color(theme.faint),
            2.4f * density,
            Offset(g.center.x + g.width / 2f - 3f * density, g.center.y - g.height / 2f + 3f * density),
        )
        drawOutputBeam(output, g.center, g.width, g.height, density, phase)
        if (placed.component.programmable) {
            val style = TextStyle(
                color = Color(theme.accent),
                fontSize = (6.5f).sp,
                fontFamily = FontFamily.Monospace,
            )
            val layout = textMeasurer.measure(AnnotatedString("CODE"), style)
            drawText(layout, topLeft = Offset(g.center.x - layout.size.width / 2f, g.center.y + g.height / 2f + 3f * density))
        }
    }

    session.vcc?.let { drawProbe(it, "VCC", Color(theme.positive), offset, spacing, density, textMeasurer) }
    session.gnd?.let { drawProbe(it, "GND", Color(theme.negative), offset, spacing, density, textMeasurer) }

    selected?.let { node ->
        circuitNodePoint(node, session, offset, spacing, density, boardWidth)?.let { point ->
            drawCircle(Color(theme.accent), 11f * density, point, style = Stroke(2.2f * density))
        }
    }

    if (session.placed.isEmpty() && session.wires.isEmpty()) {
        val style = TextStyle(color = Color(theme.muted), fontSize = 13.sp)
        val layout = textMeasurer.measure(AnnotatedString("Tap a hole, then another, to wire"), style)
        drawText(layout, topLeft = Offset(size.width / 2f - layout.size.width / 2f, size.height / 2f + 78f))
        val hintStyle = TextStyle(color = Color(theme.faint), fontSize = 10.sp)
        val hint = textMeasurer.measure(
            AnnotatedString("Live simulation · long-press for a part · drag to pan · pinch to zoom"),
            hintStyle,
        )
        drawText(hint, topLeft = Offset(size.width / 2f - hint.size.width / 2f, size.height / 2f + 100f))
    }
}

private fun DrawScope.drawSpaserLinks(
    session: CircuitSession,
    simulation: CircuitSimulation,
    offset: Offset,
    spacing: Float,
    density: Float,
) {
    simulation.spaserLinks.forEach { link ->
        val emitter = session.placedById(link.emitterId) ?: return@forEach
        val receiver = session.placedById(link.receiverId) ?: return@forEach
        val a = Offset(offset.x + emitter.hole.column * spacing, offset.y + emitter.hole.row * spacing)
        val b = Offset(offset.x + receiver.hole.column * spacing, offset.y + receiver.hole.row * spacing)
        val color = Color(spaserBandColor(link.band))
        drawLine(
            color.copy(alpha = if (link.field == SpaserField.NEAR) 0.75f else 0.45f),
            a,
            b,
            (if (link.field == SpaserField.NEAR) 2.2f else 1.3f) * density,
            cap = StrokeCap.Round,
        )
        drawCircle(color, 4f * density, a)
        drawCircle(color, 6f * density, b, style = Stroke(max(1f, 1.4f * density)))
    }
}

private fun DrawScope.drawElectronFlow(
    session: CircuitSession,
    simulation: CircuitSimulation,
    theme: CircuitTheme,
    phase: Float,
    offset: Offset,
    spacing: Float,
    density: Float,
    boardWidth: Float,
) {
    if (simulation.electronFlow.isEmpty()) return
    val color = Color(theme.electron)
    session.wires.forEach { wire ->
        val direction = simulation.directionFor(wire)
        if (direction == 0) return@forEach
        val a = circuitNodePoint(wire.from, session, offset, spacing, density, boardWidth) ?: return@forEach
        val b = circuitNodePoint(wire.to, session, offset, spacing, density, boardWidth) ?: return@forEach
        val from = if (direction > 0) a else b
        val to = if (direction > 0) b else a
        val length = (to - from).getDistance()
        if (length < 10f * density) return@forEach
        val ux = (to.x - from.x) / length
        val uy = (to.y - from.y) / length
        val count = (length / (54f * density)).roundToInt().coerceIn(1, 6)
        for (index in 0 until count) {
            val t = (phase + index.toFloat() / count) % 1f
            val point = Offset(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t)
            drawCircle(color.copy(alpha = 0.22f), 6f * density, point)
            drawCircle(color, 2.4f * density, point)
            val path = Path().apply {
                moveTo(point.x + ux * 5f * density, point.y + uy * 5f * density)
                lineTo(point.x - uy * 3f * density, point.y + ux * 3f * density)
                lineTo(point.x + uy * 3f * density, point.y - ux * 3f * density)
                close()
            }
            drawPath(path, color)
        }
    }
}

private fun DrawScope.drawOutputBeam(
    output: CircuitOutputState?,
    center: Offset,
    width: Float,
    height: Float,
    density: Float,
    phase: Float,
) {
    if (output == null || output.level <= 0f) return
    if (output.kind != CircuitOutputKind.LASER && output.kind != CircuitOutputKind.OPTICAL_PICKUP) return
    val start = Offset(center.x + width * 0.1f, center.y - height * 0.06f)
    val end = if (output.kind == CircuitOutputKind.OPTICAL_PICKUP) {
        Offset(center.x + width * 0.95f, center.y + height * 0.6f)
    } else {
        Offset(center.x + width * 1.55f, center.y - height * 0.06f)
    }
    val color = Color(argbWithAlpha(output.color, (70 + 90 * output.level).toInt()))
    drawLine(color, start, end, 4.2f * density, cap = StrokeCap.Round)
    drawLine(color.copy(alpha = 0.9f), start, end, 1.4f * density, cap = StrokeCap.Round)
    drawCircle(Color(argbWithAlpha(output.color, (40 * output.level).toInt())), 7f * density * output.level, end)
}

private fun DrawScope.drawRails(
    session: CircuitSession,
    power: CircuitPower,
    density: Float,
    textMeasurer: TextMeasurer,
    theme: CircuitTheme,
    offset: Offset,
    spacing: Float,
    left: Int,
    right: Int,
) {
    for (lane in com.prism.launcher.circuits.CircuitRails.lanesFor(left..right)) for (rail in PowerRail.ALL) {
        val column = com.prism.launcher.circuits.CircuitRails.columnFor(rail, lane)
        val x = circuitRailX(rail, offset, spacing, column)
        if (x < -24f * density || x > size.width + 24f * density) continue
        val half = 9f * density
        val on = rail in power.energizedRails
        val railColor = if (rail.kind == RailKind.VCC) theme.positive else theme.negative
        val bodyColor = Color(blendArgb(theme.surface, railColor, if (on) 0.34f else 0.12f))
        val borderColor = Color(blendArgb(theme.surface, railColor, if (on) 0.95f else 0.45f))
        drawRoundRect(bodyColor, Offset(x - half, 0f), Size(half * 2f, size.height), CornerRadius(half))
        drawRoundRect(
            borderColor,
            Offset(x - half, 0f),
            Size(half * 2f, size.height),
            CornerRadius(half),
            style = Stroke(if (on) 1.6f * density else 1f * density),
        )
        val style = TextStyle(
            color = Color(blendArgb(theme.muted, railColor, if (on) 0.55f else 0.25f)),
            fontSize = 7.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
        )
        var y = 58f * density
        while (y < size.height) {
            val layout = textMeasurer.measure(AnnotatedString(rail.label), style)
            drawText(
                layout,
                topLeft = Offset(x - layout.size.width / 2f, y - layout.size.height / 2f),
            )
            y += 170f * density
        }
    }
}

private fun DrawScope.drawProbe(
    hole: BoardHole,
    label: String,
    color: Color,
    offset: Offset,
    spacing: Float,
    density: Float,
    textMeasurer: TextMeasurer,
) {
    val x = offset.x + hole.column * spacing
    val y = offset.y + hole.row * spacing
    drawCircle(color, 9f * density, Offset(x, y))
    drawCircle(Color.White, 9f * density, Offset(x, y), style = Stroke(2f * density))
    val style = TextStyle(color = Color.White, fontSize = (9f).sp, fontFamily = FontFamily.Monospace)
    val layout = textMeasurer.measure(AnnotatedString(label), style)
    drawText(layout, topLeft = Offset(x - layout.size.width / 2f, y - 13f * density - layout.size.height))
}

// ── Library picker thumbnails ───────────────────────────────────────────────────────────────

@Composable
private fun TypeSection(
    type: CircuitComponentType,
    offset: Int,
    selected: CircuitComponent?,
    onComponentOffset: (Int) -> Unit,
    onSelect: (CircuitComponent) -> Unit,
) {
    val colors = LocalPrismColors.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                type.name,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (type.programmable) {
                Text("CODE", fontSize = 7.sp, color = colors.accent, modifier = Modifier.padding(horizontal = 4.dp))
            }
            Text(
                "${offset + 1}–${(offset + 4).coerceAtMost(type.componentCount)}",
                fontSize = 8.sp,
                color = colors.faint,
            )
            TextButton(onClick = { onComponentOffset((offset - 4).coerceAtLeast(0)) }) {
                Text("‹", fontSize = 16.sp)
            }
            TextButton(onClick = { onComponentOffset((offset + 4) % type.componentCount) }) {
                Text("›", fontSize = 16.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            type.components(offset, 4).forEach { component ->
                val chosen = selected?.key == component.key
                Surface(
                    color = if (chosen) colors.accent.copy(alpha = 0.24f) else colors.surfaceRaised,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(82.dp)
                        .clickable { onSelect(component) },
                ) {
                    Column(
                        Modifier.fillMaxSize().padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        ComponentThumbCanvas(component, Modifier.fillMaxWidth().height(48.dp))
                        Text(
                            component.name,
                            fontSize = 7.sp,
                            color = if (chosen) colors.onSurface else colors.muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComponentThumbCanvas(component: CircuitComponent, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width * 0.64f
        val h = size.height * 0.56f
        drawCircuitBody(component, Offset(size.width / 2f, size.height / 2f), w, h, density, null)
        drawCircuitPins(
            component,
            Offset(size.width / 2f, size.height / 2f),
            w,
            h,
            density,
            null,
            labels = false,
        )
    }
}

// ── Component inspector ─────────────────────────────────────────────────────────────────────

@Composable
private fun ComponentInspector(
    placed: PlacedCircuitComponent,
    session: CircuitSession,
    pageW: Float,
    pageH: Float,
    onClose: () -> Unit,
    onRemove: () -> Unit,
    onToggle: ((Boolean) -> Unit)? = null,
) {
    val colors = LocalPrismColors.current
    val density = LocalDensity.current
    var x by remember { mutableStateOf((pageW - 430f) / 2f) }
    var y by remember { mutableStateOf(96f) }
    var w by remember { mutableStateOf(430f) }
    var h by remember { mutableStateOf(560f) }
    val power = session.power()

    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 16.dp,
        modifier = Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .width(with(density) { w.toDp() })
            .height(with(density) { h.toDp() }),
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(14.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                x = (x + drag.x).coerceIn(8f, (pageW - w - 8f).coerceAtLeast(8f))
                                y = (y + drag.y).coerceIn(8f, (pageH - 90f).coerceAtLeast(8f))
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("COMPONENT", fontSize = 9.sp, letterSpacing = 1.5.sp, color = colors.accent, modifier = Modifier.weight(1f))
                    IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Filled.Close, "Close", tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
                ComponentArtCanvas(
                    component = placed.component,
                    session = session,
                    placedId = placed.id,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .then(if (onToggle != null) Modifier.clickable { onToggle(session.switches[placed.id] != true) } else Modifier),
                )
                Text(
                    placed.component.name,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    "${placed.component.typeName} · ${placed.hole.label}",
                    fontSize = 10.sp,
                    color = colors.muted,
                )
                Text(
                    when {
                        power.isPowered(placed.id) && power.voltage > 0.0 ->
                            "POWERED · %.2f V · %d live nets".format(power.voltage, power.energizedNets)
                        power.isPowered(placed.id) -> "POWERED"
                        power.sources == 0 -> "UNPOWERED · no power source in this circuit"
                        else -> "UNPOWERED · connect this part to an energised rail or net"
                    },
                    fontSize = 9.sp,
                    color = if (power.isPowered(placed.id)) colors.accent else Color(0xFFFFBF69),
                    modifier = Modifier.padding(top = 5.dp, bottom = 7.dp),
                )
                Text("PINS", fontSize = 9.sp, letterSpacing = 1.2.sp, color = colors.faint)
                LazyColumn(Modifier.weight(1f).padding(top = 3.dp)) {
                    items(CircuitPins.pinsFor(placed.component), key = { it.id }) { pin ->
                        val node = CircuitNode.Pin(placed.id, pin.id)
                        val links = session.wires.filter { it.touches(node) }
                        Surface(
                            color = if (links.isEmpty()) colors.surfaceRaised else colors.accent.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 3.dp),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    pin.label,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = if (links.isEmpty()) colors.muted else colors.accent,
                                    modifier = Modifier.width(48.dp),
                                )
                                Text(
                                    when (pin.role) {
                                        PinRole.POWER -> "power"
                                        PinRole.GROUND -> "ground"
                                        PinRole.OUTPUT -> "output"
                                        PinRole.SIGNAL -> "signal"
                                    },
                                    fontSize = 8.sp,
                                    color = colors.faint,
                                    modifier = Modifier.width(46.dp),
                                )
                                Text(
                                    if (links.isEmpty()) "not connected" else links.joinToString("  ·  ") {
                                        "${it.id} → ${it.other(node).describe(session)}"
                                    },
                                    fontSize = 9.sp,
                                    color = if (links.isEmpty()) colors.faint else colors.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Text("Remove component", fontSize = 11.sp, color = colors.destructive)
                }
            }
            ResizeGrip(
                modifier = Modifier.align(Alignment.BottomEnd),
                onDrag = { dx, dy ->
                    w = (w + dx).coerceIn(320f, pageW - 16f)
                    h = (h + dy).coerceIn(380f, pageH - 70f)
                },
            )
        }
    }
}

@Composable
private fun ComponentArtCanvas(
    component: CircuitComponent,
    session: CircuitSession,
    placedId: String,
    modifier: Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val colors = LocalPrismColors.current
    Canvas(modifier) {
        drawRoundRect(colors.background, cornerRadius = CornerRadius(12f * density))
        val w = size.width * 0.58f
        val h = minOf(size.height * 0.5f, w * 0.74f)
        val center = Offset(size.width / 2f, size.height * 0.46f)
        val simulation = session.simulate()
        val output = simulation.outputFor(placedId)
        if (output != null && output.level > 0f) {
            drawCircle(Color(argbWithAlpha(output.color, (38 * output.level).toInt().coerceAtLeast(12))), max(w, h) * 0.64f, center)
        }
        drawCircuitBody(component, center, w, h, density, textMeasurer, output)
        if (component.archetype == com.prism.launcher.circuits.ComponentArchetype.LOGIC_INPUT) {
            // The switch itself, drawn in its state: clicking this view flips it.
            val on = session.switches[placedId] == true
            val trackSize = Size(w * 0.6f, h * 0.34f)
            val trackTopLeft = Offset(center.x - trackSize.width / 2f, center.y - trackSize.height / 2f)
            val radius = trackSize.height / 2f
            drawRoundRect(Color(if (on) 0xFF34C759 else 0xFF5A5F68), trackTopLeft, trackSize, CornerRadius(radius))
            drawCircle(
                Color.White, radius * 0.82f,
                Offset(if (on) trackTopLeft.x + trackSize.width - radius else trackTopLeft.x + radius, center.y),
            )
            val state = textMeasurer.measure(
                if (on) "ON · output 1" else "OFF · output 0",
                TextStyle(color = colors.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold),
            )
            drawText(state, topLeft = Offset(center.x - state.size.width / 2f, trackTopLeft.y + trackSize.height + 6f * density))
            val hint = textMeasurer.measure("Click the switch to flip it", TextStyle(color = colors.muted, fontSize = 9.sp))
            drawText(hint, topLeft = Offset(center.x - hint.size.width / 2f, size.height - hint.size.height - 6f * density))
        }
        val connected = CircuitPins.pinsFor(component)
            .filter { pin -> session.wires.any { it.touches(CircuitNode.Pin(placedId, pin.id)) } }
            .map { it.id }
            .toSet()
        drawCircuitPins(component, center, w, h, density, textMeasurer, labels = true, connected = connected)
    }
}

private fun CircuitWire.other(node: CircuitNode): CircuitNode =
    if (from.key == node.key) to else from

// ── Meter and code editor ───────────────────────────────────────────────────────────────────

@Composable
private fun MeterPanel(
    session: CircuitSession,
    mode: MeterMode,
    onMode: (MeterMode) -> Unit,
    modifier: Modifier,
    onDrag: (Float, Float) -> Unit,
    onResize: (Float, Float) -> Unit,
) {
    val colors = LocalPrismColors.current
    val reading = session.reading(mode)
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, colors.divider),
        modifier = modifier,
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(14.dp)) {
                Row(
                    Modifier.fillMaxWidth().pointerInput(Unit) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            onDrag(drag.x, drag.y)
                        }
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("MULTIMETER", fontSize = 9.sp, letterSpacing = 1.5.sp, color = colors.faint)
                    Spacer(Modifier.weight(1f))
                    Text("✦", color = colors.accent, fontSize = 12.sp)
                }
                Text(mode.label.uppercase(), fontSize = 8.sp, color = colors.accent, modifier = Modifier.align(Alignment.End))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .background(colors.background, RoundedCornerShape(8.dp))
                        .border(1.dp, colors.divider, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        reading?.display ?: "—",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.accent,
                    )
                }
                Dial(
                    selected = mode,
                    onSelect = onMode,
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 5.dp),
                )
                Text(
                    "drag the dial · drag the header to move",
                    fontSize = 8.sp,
                    color = colors.faint,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
            ResizeGrip(Modifier.align(Alignment.BottomEnd), onResize)
        }
    }
}

@Composable
private fun Dial(
    selected: MeterMode,
    onSelect: (MeterMode) -> Unit,
    modifier: Modifier,
) {
    val colors = LocalPrismColors.current
    val textMeasurer = rememberTextMeasurer()
    val modes = MeterMode.entries
    fun choose(position: Offset, width: Float, height: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val angle = Math.toDegrees(atan2((position.y - cy).toDouble(), (position.x - cx).toDouble())) + 90.0
        val normalized = ((angle % 360.0) + 360.0) % 360.0
        onSelect(modes[(normalized / (360.0 / modes.size)).roundToInt() % modes.size])
    }
    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTapGestures { position -> choose(position, size.width.toFloat(), size.height.toFloat()) }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    choose(change.position, size.width.toFloat(), size.height.toFloat())
                }
            },
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val radius = minOf(size.width, size.height) * 0.4f
        drawCircle(Color(0xFF1A2B22), radius + 7f, Offset(cx, cy))
        drawCircle(Color(0xFF4C6B59), radius, Offset(cx, cy), style = Stroke(1f))
        modes.forEachIndexed { index, mode ->
            val angle = Math.toRadians(index * 360.0 / modes.size - 90.0)
            val ox = cx + cos(angle).toFloat() * radius
            val oy = cy + sin(angle).toFloat() * radius
            val ix = cx + cos(angle).toFloat() * radius * 0.78f
            val iy = cy + sin(angle).toFloat() * radius * 0.78f
            drawLine(Color(0xFF66836F), Offset(ix, iy), Offset(ox, oy), 1.2f)
            val style = TextStyle(
                color = if (mode == selected) colors.accent else Color(0xFF9DB4A5),
                fontSize = 7.sp,
                fontFamily = FontFamily.Monospace,
            )
            val layout = textMeasurer.measure(AnnotatedString(mode.label.replace("High voltage", "HV")), style)
            drawText(
                layout,
                topLeft = Offset(
                    cx + cos(angle).toFloat() * radius * 0.61f - layout.size.width / 2f,
                    cy + sin(angle).toFloat() * radius * 0.61f - layout.size.height / 2f,
                ),
            )
        }
        val angle = Math.toRadians(selected.ordinal * 360.0 / modes.size - 90.0)
        drawLine(
            colors.accent,
            Offset(cx, cy),
            Offset(cx + cos(angle).toFloat() * radius * 0.57f, cy + sin(angle).toFloat() * radius * 0.57f),
            2.4f,
        )
        drawCircle(colors.accent, 4f, Offset(cx, cy))
    }
}

@Composable
private fun ResizeGrip(modifier: Modifier, onDrag: (Float, Float) -> Unit) {
    Canvas(
        modifier
            .size(26.dp)
            .pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    change.consume()
                    onDrag(drag.x, drag.y)
                }
            },
    ) {
        for (i in 0..2) {
            val inset = size.width * (i / 3f)
            drawLine(
                Color(0x99647D6A),
                Offset(size.width - inset, size.height),
                Offset(size.width, size.height - inset),
                1f,
            )
        }
    }
}

@Composable
private fun CircuitProgramEditor(component: CircuitComponent, onClose: () -> Unit) {
    val colors = LocalPrismColors.current
    var language by remember { mutableStateOf(CircuitProgramLanguage.C) }
    var drafts by remember(component.key) {
        mutableStateOf(CircuitProgramLanguage.entries.associateWith {
            CircuitProgramStore.source(component, it)
        })
    }
    var code by remember(component.key) { mutableStateOf(drafts.getValue(CircuitProgramLanguage.C)) }
    var languageMenu by remember { mutableStateOf(false) }
    fun saveAndClose() {
        CircuitProgramStore.saveAll(component, drafts + (language to code))
        onClose()
    }
    Surface(color = colors.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { saveAndClose() }) { Text("‹ Circuits", fontSize = 12.sp) }
                Spacer(Modifier.weight(1f))
                Box {
                    TextButton(onClick = { languageMenu = true }) {
                        Text(language.label + "  ▾", fontSize = 12.sp)
                    }
                    DropdownMenu(expanded = languageMenu, onDismissRequest = { languageMenu = false }) {
                        CircuitProgramLanguage.entries.forEach { next ->
                            DropdownMenuItem(
                                text = { Text(next.label, fontSize = 12.sp) },
                                onClick = {
                                    drafts = drafts + (language to code)
                                    language = next
                                    code = drafts[next] ?: CircuitProgramStore.source(component, next)
                                    languageMenu = false
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { saveAndClose() }) { Text("Save", fontSize = 12.sp) }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(component.icon, fontSize = 18.sp)
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(component.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Text(component.typeName, fontSize = 10.sp, color = colors.faint)
                }
            }
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                modifier = Modifier.fillMaxSize().padding(12.dp),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = colors.onSurface,
                ),
                label = { Text("${component.name} · ${language.label}") },
            )
        }
    }
}

private fun columnLabel(column: Int): String {
    var value = column.coerceAtLeast(0) + 1
    val text = StringBuilder()
    while (value > 0) {
        value -= 1
        text.append(('A'.code + value % 26).toChar())
        value /= 26
    }
    return text.reverse().toString()
}
