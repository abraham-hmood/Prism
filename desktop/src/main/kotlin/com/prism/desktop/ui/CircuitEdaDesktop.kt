package com.prism.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.launcher.circuits.BoardHole
import com.prism.launcher.circuits.BodyStyle
import com.prism.launcher.circuits.CircuitCategory
import com.prism.launcher.circuits.CircuitNode
import com.prism.launcher.circuits.CircuitPins
import com.prism.launcher.circuits.CircuitSimulation
import com.prism.launcher.circuits.CircuitTheme
import com.prism.launcher.circuits.CircuitVisuals
import com.prism.launcher.circuits.CircuitWire
import com.prism.launcher.circuits.ComponentArchetype
import com.prism.launcher.circuits.DisplayCommand
import com.prism.launcher.circuits.EdaDesign
import com.prism.launcher.circuits.EdaFootprints
import com.prism.launcher.circuits.EdaLogicSynth
import com.prism.launcher.circuits.EdaOptimizer
import com.prism.launcher.circuits.EdaPins
import com.prism.launcher.circuits.EdaSubstrate
import com.prism.launcher.circuits.EdaTrace
import com.prism.launcher.circuits.KMap
import com.prism.launcher.circuits.LogicFunction
import com.prism.launcher.circuits.PinRole
import com.prism.launcher.circuits.PlacedCircuitComponent
import com.prism.launcher.circuits.TraceKind
import com.prism.launcher.circuits.TruthStatement
import com.prism.launcher.circuits.TruthTable
import com.prism.launcher.circuits.TruthValue
import com.prism.launcher.circuits.Waveform
import com.prism.launcher.circuits.BoolExpr
import com.prism.launcher.circuits.Implicant
import com.prism.launcher.circuits.argbWithAlpha
import com.prism.launcher.circuits.blendArgb
import com.prism.launcher.circuits.describe
import com.prism.launcher.circuits.placedById
import com.prism.launcher.circuits.powerSpecOf
import com.prism.launcher.circuits.simulate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The EDA layout on desktop: the same [EdaDesign] model, router, redesign and truth-table designer
 * the phone uses, laid out for a mouse.
 *
 * - The centre is a PCB (solder mask, copper pads, silkscreen) or an IC die (metal over silicon).
 * - Click a part (or a pad), then another, to route a trace on the active layer. Right-click or
 *   long-press empty board for the breadboard's own menu; right-click or long-press a part for its
 *   popup. Double-click a trace to delete it. Drag to pan, scroll to zoom.
 * - Top centre picks PCB or IC; top right picks electronic or fiber optic traces.
 * - The side panel (right, or left with Prism's right-to-left setting) lists layers and holds Add
 *   layer, Truth table design and Intelligent redesign.
 * - Electrons travel electronic traces as blue triangles and photons travel fiber as gold ones.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun EdaWorkspace(
    design: EdaDesign,
    projectName: String,
    theme: CircuitTheme,
    onChange: (EdaDesign) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onReset: () -> Unit,
    onLongPressEmpty: (BoardHole, Offset) -> Unit,
    onOpenComponent: (String) -> Unit,
) {
    val colors = LocalPrismColors.current
    val density = LocalDensity.current.density
    val textMeasurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()

    var traceKind by remember { mutableStateOf(design.traces.values.firstOrNull()?.kind ?: TraceKind.ELECTRICAL) }
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var positioned by remember { mutableStateOf(false) }
    var canvasSize by remember { mutableStateOf(Size.Zero) }
    var pending by remember { mutableStateOf<CircuitNode?>(null) }
    var pendingPart by remember { mutableStateOf<String?>(null) }
    var hint by remember { mutableStateOf("Click a part to open it · click a pad, then another, to route a trace · right-click for parts") }
    var panelOpen by remember { mutableStateOf(true) }
    var truthOpen by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Augmented reality, available while the 3D view is on.
    var arOn by remember { mutableStateOf(false) }
    if (!design.mode3d && arOn) arOn = false
    var frame by remember { mutableLongStateOf(0L) }
    val start = remember { System.nanoTime() }

    LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }

    val baseCell = 15f * density
    fun cell() = baseCell * scale
    fun sx(x: Float) = offset.x + x * cell()
    fun sy(y: Float) = offset.y + y * cell()

    fun fit() {
        val fps = design.session.placed.map(EdaFootprints::of)
        if (canvasSize.width <= 0f) return
        if (fps.isEmpty()) {
            scale = 1f; offset = Offset(canvasSize.width / 2f, canvasSize.height / 2f); return
        }
        val l = fps.minOf { it.left } - 3; val r = fps.maxOf { it.right } + 3
        val t = fps.minOf { it.top } - 3; val b = fps.maxOf { it.bottom } + 3
        scale = min(canvasSize.width * 0.8f / ((r - l + 1) * baseCell), canvasSize.height * 0.75f / ((b - t + 1) * baseCell)).coerceIn(0.3f, 3f)
        val c = baseCell * scale
        offset = Offset(canvasSize.width * 0.45f - (l + r) / 2f * c, canvasSize.height * 0.55f - (t + b) / 2f * c)
    }

    fun holeAt(p: Offset) = BoardHole(((p.x - offset.x) / cell()).roundToInt(), ((p.y - offset.y) / cell()).roundToInt())
    fun partAt(p: Offset): PlacedCircuitComponent? = design.session.placed.asReversed().firstOrNull { part ->
        val fp = EdaFootprints.of(part)
        p.x in sx(fp.left - 0.8f)..sx(fp.right + 0.8f) && p.y in sy(fp.top - 0.8f)..sy(fp.bottom + 0.8f)
    }
    fun padAt(p: Offset): CircuitNode.Pin? {
        val reach = max(11f * density, cell() * 0.55f)
        var best: CircuitNode.Pin? = null
        var bestD = Float.MAX_VALUE
        design.session.placed.forEach { part ->
            EdaFootprints.of(part).pads.forEach { (pin, q) ->
                val d = hypot(p.x - sx(q.x.toFloat()), p.y - sy(q.y.toFloat()))
                if (d < reach && d < bestD) { bestD = d; best = CircuitNode.Pin(part.id, pin) }
            }
        }
        return best
    }
    fun traceAt(p: Offset): EdaTrace? = design.traces.values.firstOrNull { trace ->
        trace.path.zipWithNext().any { (a, b) ->
            edaSegmentDistance(p, Offset(sx(a.x.toFloat()), sy(a.y.toFloat())), Offset(sx(b.x.toFloat()), sy(b.y.toFloat()))) < 8f * density
        }
    }

    fun tap(p: Offset) {
        val pad = padAt(p)
        val part = if (pad == null) partAt(p) else design.session.placedById(pad.componentId)
        if (part == null) {
            if (traceAt(p) != null) hint = "Double-click a trace to delete it"
            pending = null; pendingPart = null
            return
        }
        val first = pending
        val firstPart = pendingPart
        if (first == null && firstPart == null) {
            if (pad == null) {
                // A click on a part's body is a look at the part, as on the breadboard.
                onOpenComponent(part.id)
                return
            }
            pending = pad
            pendingPart = null
            hint = "Now click the pad (or part) the trace ends on"
            return
        }
        pending = null; pendingPart = null
        val startPart = design.session.placedById((first as? CircuitNode.Pin)?.componentId ?: firstPart!!) ?: return
        if (startPart.id == part.id && (first == null || pad == null)) return
        var a: CircuitNode? = first
        var b: CircuitNode? = pad
        if (a == null || b == null) {
            val chosen = EdaPins.choose(design, startPart, part)
            if (chosen == null) { hint = "No free pins left between those parts"; return }
            if (a == null) a = chosen.first
            if (b == null) b = chosen.second
        }
        val next = design.withTrace(a!!, b!!, traceKind)
        if (next.session.wires.size > design.session.wires.size) {
            val trace = next.traces[next.session.wires.last().id]
            hint = "${a.describe(next.session)} → ${b.describe(next.session)}" + if (trace?.conflicted == true) " · no clean route on this layer" else ""
            onChange(next)
        }
    }

    fun secondary(p: Offset) {
        val part = partAt(p)
        if (part != null) onOpenComponent(part.id) else onLongPressEmpty(holeAt(p), p)
    }

    val tapState = rememberUpdatedState<(Offset) -> Unit> { tap(it) }
    val secondaryState = rememberUpdatedState<(Offset) -> Unit> { secondary(it) }
    val doubleState = rememberUpdatedState<(Offset) -> Unit> { p ->
        traceAt(p)?.let { onChange(design.withoutTrace(it.wireId)); hint = "Trace deleted" }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (design.mode3d) Eda3DCanvas(design, arOn) { id -> onOpenComponent(id) } else Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged {
                    canvasSize = Size(it.width.toFloat(), it.height.toFloat())
                    if (!positioned) { fit(); positioned = true }
                }
                .onPointerEvent(PointerEventType.Scroll) { event ->
                    val change = event.changes.first()
                    val factor = if (change.scrollDelta.y > 0) 0.9f else 1.1f
                    val next = (scale * factor).coerceIn(0.3f, 3.2f)
                    val ratio = next / scale
                    offset = change.position + (offset - change.position) * ratio
                    scale = next
                }
                .onPointerEvent(PointerEventType.Press) { event ->
                    if (event.buttons.isSecondaryPressed) secondaryState.value(event.changes.first().position)
                }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val next = (scale * zoom).coerceIn(0.3f, 3.2f)
                        val ratio = next / scale
                        offset = centroid + (offset - centroid) * ratio + pan
                        scale = next
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { tapState.value(it) },
                        onDoubleTap = { doubleState.value(it) },
                        onLongPress = { secondaryState.value(it) },
                    )
                },
        ) {
            val seconds = ((frame - start).coerceAtLeast(0L) / 1e9) % 3600.0
            val sim = design.session.simulate(seconds)
            val phase = ((seconds * 0.55) % 1.0).toFloat()
            drawEda(design, sim, phase, offset, cell(), density, textMeasurer, theme)
            // The pending trace end.
            val sel = Color(theme.accent)
            pendingPart?.let { design.session.placedById(it) }?.let { part ->
                val fp = EdaFootprints.of(part)
                drawRoundRect(sel, Offset(sx(fp.left - 1.5f), sy(fp.top - 1.5f)),
                    Size((fp.right - fp.left + 3) * cell(), (fp.bottom - fp.top + 3) * cell()),
                    CornerRadius(6f * density), style = Stroke(2.2f * density))
            }
            (pending as? CircuitNode.Pin)?.let { EdaFootprints.point(design, it) }?.let {
                drawCircle(sel, 9f * density, Offset(sx(it.x.toFloat()), sy(it.y.toFloat())), style = Stroke(2.2f * density))
            }
        }

        // ── Top bar ──
        Surface(
            color = colors.surface.copy(alpha = 0.95f),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, colors.divider),
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(14.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
                Box(Modifier.fillMaxWidth()) {
                    Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onBack) { Text("‹ Circuits", fontSize = 11.sp) }
                        Column(Modifier.widthIn(max = 260.dp)) {
                            Text(projectName, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${design.session.placed.size} parts · ${design.traces.size} traces · live simulation", fontSize = 9.sp, color = colors.muted)
                        }
                    }
                    // Top centre: PCB or integrated circuit.
                    EdaDropdown(
                        items = EdaSubstrate.entries.map { it.label },
                        selected = design.substrate.ordinal,
                        modifier = Modifier.align(Alignment.Center),
                    ) { i ->
                        val next = EdaSubstrate.entries[i]
                        if (next != design.substrate) { onChange(design.withSubstrate(next)); hint = "Now laying out ${next.label.lowercase()}" }
                    }
                    // Top right: trace type, then the page actions.
                    Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                        EdaDropdown(items = TraceKind.entries.map { it.label }, selected = traceKind.ordinal) { i ->
                            traceKind = TraceKind.entries[i]
                            hint = "New traces: ${traceKind.label.lowercase()}"
                        }
                        TextButton(onClick = { fit() }) { Text("Fit", fontSize = 11.sp) }
                        TextButton(onClick = onSave) { Text("Save", fontSize = 11.sp) }
                        TextButton(onClick = onReset) { Text("Reset", fontSize = 11.sp, color = colors.destructive) }
                    }
                }
                Text(hint, fontSize = 9.5.sp, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }

        // ── Side panel: layers and the automation buttons ──
        val rtl = com.prism.launcher.PrismSettings.getRtlLayout()
        Surface(
            color = colors.surface.copy(alpha = 0.95f),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, colors.divider),
            shadowElevation = 8.dp,
            modifier = Modifier
                .align(if (rtl) Alignment.TopStart else Alignment.TopEnd)
                .padding(top = 104.dp, start = 14.dp, end = 14.dp)
                .then(if (panelOpen) Modifier.width(220.dp) else Modifier),
        ) {
            Column(Modifier.padding(10.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (panelOpen) Text("LAYERS", fontSize = 9.5.sp, letterSpacing = 1.4.sp, color = colors.accent, modifier = Modifier.weight(1f))
                    Text(
                        if (panelOpen) (if (rtl) "‹" else "›") else (if (rtl) "›" else "‹"),
                        fontSize = 20.sp,
                        color = colors.accent,
                        modifier = Modifier.clickable { panelOpen = !panelOpen }.padding(horizontal = 6.dp),
                    )
                }
                if (panelOpen) {
                    design.layers.forEach { layer ->
                        val active = layer.id == design.activeLayerId
                        Surface(
                            color = if (active) Color(blendArgb(theme.raised, theme.accent, 0.22f)) else colors.surfaceRaised,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(top = 5.dp).clickable { onChange(design.withActiveLayer(layer.id)) },
                        ) {
                            Row(Modifier.padding(horizontal = 9.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(12.dp).background(Color(layer.color), RoundedCornerShape(3.dp)))
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(layer.name, fontSize = 12.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, color = colors.onSurface)
                                    Text(
                                        "${design.session.placed.count { design.layerOf(it.id) == layer.id }} parts · " +
                                            "${design.traces.values.count { it.layerId == layer.id }} traces" + if (active) " · active" else "",
                                        fontSize = 9.sp, color = colors.faint,
                                    )
                                }
                            }
                        }
                    }
                    EdaPanelButton("+ Add layer", false) {
                        val next = design.withLayerAdded()
                        onChange(next)
                        hint = "Added ${next.activeLayer.name}; new parts and traces go on it"
                    }
                    EdaPanelButton("Truth table design", false) { truthOpen = true }
                    EdaPanelButton(if (busy) "Redesigning…" else "Intelligent redesign", true) {
                        if (busy || design.session.placed.isEmpty()) return@EdaPanelButton
                        busy = true
                        hint = if (design.mode3d) "Intelligent redesign in 3D: stacking for heat and signal speed, then routing in every direction…"
                        else "Intelligent redesign: placing for heat and signal speed, then rerouting…"
                        val before = design
                        scope.launch {
                            val result = withContext(Dispatchers.Default) {
                                runCatching { if (before.mode3d) com.prism.launcher.circuits.Eda3D.redesign(before) else EdaOptimizer.redesign(before) }
                            }
                            busy = false
                            result.onSuccess { (next, r) ->
                                onChange(next)
                                fit()
                                report = "Moved ${r.moved} parts\nTrace length ${r.before.traceLength} → ${r.after.traceLength}\n" +
                                    "Collisions ${r.before.collisions} → ${r.after.collisions}\n" +
                                    "High-speed nets ${r.before.criticalLength} → ${r.after.criticalLength}\n" +
                                    "Hot-spot score %.2f → %.2f".format(r.before.thermal, r.after.thermal)
                                hint = "Redesign done"
                            }.onFailure { hint = "Redesign failed: ${it.message}" }
                        }
                    }
                    EdaSwitchRow("3D view", design.mode3d) { on ->
                        onChange(design.with3d(on))
                        hint = if (on) "3D: drag to orbit, scroll to zoom. Intelligent redesign now stacks and routes in 3D." else "Back to the 2D layout"
                    }
                    if (design.mode3d) {
                        EdaSwitchRow("AR view", arOn) { on ->
                            arOn = on
                            hint = if (on) "AR: the circuit stands 60 cm ahead of the webcam; click a surface to move it there." else "AR off"
                        }
                    }
                }
            }
        }

        report?.let { text ->
            Surface(
                color = colors.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, colors.divider),
                shadowElevation = 16.dp,
                modifier = Modifier.align(Alignment.Center).width(360.dp),
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("Intelligent redesign", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Text(text, fontSize = 12.sp, color = colors.muted, lineHeight = 19.sp, modifier = Modifier.padding(top = 8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { report = null }) { Text("OK") }
                    }
                }
            }
        }

        if (truthOpen) {
            val technology = if (traceKind == TraceKind.FIBER) EdaLogicSynth.Technology.PHOTONIC else EdaLogicSynth.Technology.ELECTRONIC
            TruthTablePanel(
                layerName = design.activeLayer.name,
                technology = technology,
                theme = theme,
                modifier = Modifier.align(Alignment.Center),
                onCancel = { truthOpen = false },
                onDesign = { table ->
                    truthOpen = false
                    hint = "Designing ${table.outputs.joinToString()} …"
                    val before = design
                    scope.launch {
                        val result = withContext(Dispatchers.Default) {
                            runCatching { EdaLogicSynth.design(before, table, technology, before.activeLayerId) }
                        }
                        result.onSuccess { r -> onChange(r.design); fit(); hint = r.summary }
                            .onFailure { hint = "Could not design that table: ${it.message}" }
                    }
                },
            )
        }
    }
}

@Composable
private fun EdaSwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = LocalPrismColors.current
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = colors.onSurface, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(checked = on, onCheckedChange = onChange)
    }
}

@Composable
private fun EdaPanelButton(label: String, accent: Boolean, onClick: () -> Unit) {
    val colors = LocalPrismColors.current
    Surface(
        color = if (accent) colors.accent else colors.surfaceRaised,
        shape = RoundedCornerShape(9.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 7.dp).clickable(onClick = onClick),
    ) {
        Text(
            label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (accent) colors.background else colors.accent,
            modifier = Modifier.padding(vertical = 9.dp, horizontal = 10.dp),
        )
    }
}

@Composable
private fun EdaDropdown(items: List<String>, selected: Int, modifier: Modifier = Modifier, onPick: (Int) -> Unit) {
    val colors = LocalPrismColors.current
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Surface(
            color = colors.surfaceRaised,
            shape = RoundedCornerShape(9.dp),
            modifier = Modifier.clickable { open = true },
        ) {
            Text("${items[selected]}  ▾", fontSize = 12.sp, color = colors.onSurface, modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEachIndexed { i, label ->
                DropdownMenuItem(text = { Text(label, fontSize = 12.sp) }, onClick = { open = false; onPick(i) })
            }
        }
    }
}

// ── Truth table ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun TruthTablePanel(
    layerName: String,
    technology: EdaLogicSynth.Technology,
    theme: CircuitTheme,
    modifier: Modifier,
    onCancel: () -> Unit,
    onDesign: (TruthTable) -> Unit,
) {
    val colors = LocalPrismColors.current
    var table by remember {
        mutableStateOf(TruthTable(listOf("A", "B"), listOf("S", "C"), listOf(
            listOf(TruthValue.ZERO, TruthValue.ONE, TruthValue.ONE, TruthValue.ZERO),
            listOf(TruthValue.ZERO, TruthValue.ZERO, TruthValue.ZERO, TruthValue.ONE),
        )))
    }
    fun canonical(t: TruthTable): String = TruthStatement(t.outputs.indices.map { o ->
        val ones = t.minterms(o)
        t.outputs[o] to when {
            ones.isEmpty() -> BoolExpr.Const(false)
            ones.size == t.rows -> BoolExpr.Const(true)
            ones.size == 1 -> Implicant(ones[0], 0).toExpr(t.inputs)
            else -> BoolExpr.Or(ones.map { Implicant(it, 0).toExpr(t.inputs) })
        }
    }).render()
    var statement by remember { mutableStateOf(canonical(table)) }
    var inputsText by remember { mutableStateOf("2") }
    var outputsText by remember { mutableStateOf("2") }
    var status by remember { mutableStateOf("") }
    // The column being renamed: (input?, index), and the name being typed.
    var renaming by remember { mutableStateOf<Pair<Boolean, Int>?>(null) }
    var renameText by remember { mutableStateOf("") }

    fun resize(n: Int, m: Int) {
        if (n == table.inputs.size && m == table.outputs.size) return
        renaming = null
        val outs = (0 until m).map { table.outputs.getOrNull(it) ?: if (m == 1) "F" else "F$it" }
        val values = (0 until m).map { o ->
            List(1 shl n) { row ->
                val old = table.values.getOrNull(o)
                if (old != null && n >= table.inputs.size) old.getOrNull(row shr (n - table.inputs.size)) ?: TruthValue.ZERO
                else old?.getOrNull(row shl (table.inputs.size - n)) ?: TruthValue.ZERO
            }
        }
        // Columns that remain keep the names the user gave them.
        table = TruthTable(TruthTable.keepNames(table.inputs, n, table.outputs), outs, values)
        statement = canonical(table)
    }

    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, colors.divider),
        shadowElevation = 18.dp,
        modifier = modifier.width(560.dp).heightIn(max = 680.dp),
    ) {
        Column(Modifier.padding(18.dp).verticalScroll(rememberScrollState())) {
            Text("Truth table design", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = inputsText,
                    onValueChange = { v ->
                        inputsText = v.filter(Char::isDigit).take(1)
                        inputsText.toIntOrNull()?.coerceIn(1, 6)?.let { resize(it, table.outputs.size) }
                    },
                    label = { Text("Input columns (1–6)", fontSize = 10.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = outputsText,
                    onValueChange = { v ->
                        outputsText = v.filter(Char::isDigit).take(1)
                        outputsText.toIntOrNull()?.coerceIn(1, 6)?.let { resize(table.inputs.size, it) }
                    },
                    label = { Text("Output columns (sum, carry, …)", fontSize = 10.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                "Truth statement · NOT: A' !A · AND: AB A·B · OR: A+B · XOR: A^B · one output per line or ;",
                fontSize = 10.sp, color = colors.muted, modifier = Modifier.padding(top = 10.dp, bottom = 3.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = statement,
                    onValueChange = { text ->
                        statement = text
                        runCatching {
                            val parsed = TruthStatement.parse(text, table.outputs)
                            val vars = parsed.variables()
                            require(vars.size <= 6) { "At most 6 inputs" }
                            require(parsed.outputs.size <= 6) { "At most 6 outputs" }
                            TruthTable.fromStatement(parsed, if (vars.all { it in table.inputs }) table.inputs else vars)
                        }.onSuccess {
                            table = it
                            inputsText = it.inputs.size.toString()
                            outputsText = it.outputs.size.toString()
                            status = "${it.inputs.size} inputs · ${it.outputs.size} outputs · ${it.rows} rows"
                        }.onFailure { status = it.message ?: "Not a valid statement yet" }
                    },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    minLines = 2,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    statement = KMap.minimizedStatement(table).render()
                    val parity = table.outputs.indices.mapNotNull { o -> KMap.parityOf(table, o)?.let { table.outputs[o] } }
                    status = "Minimised with K-maps (prime implicants + minimum cover)" +
                        if (parity.isNotEmpty()) " · ${parity.joinToString()} ${if (parity.size == 1) "is a parity" else "are parities"}: Design uses XOR" else ""
                }) { Text("Minimize", fontSize = 12.sp) }
            }
            if (status.isNotEmpty()) Text(status, fontSize = 10.sp, color = colors.faint, modifier = Modifier.padding(top = 3.dp))

            Text("Truth table · click a column name to rename it · click an output cell to cycle 0 → 1 → X (don't care)", fontSize = 10.sp, color = colors.muted, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
            renaming?.let { (input, index) ->
                val current = if (input) table.inputs[index] else table.outputs[index]
                val problem = if (renameText == current) null else TruthTable.nameProblem(renameText.trim(), (table.inputs + table.outputs) - current)
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        singleLine = true,
                        label = { Text(if (input) "Rename input $current" else "Rename output $current", fontSize = 10.sp) },
                        supportingText = {
                            Text(problem ?: "Single letters, or names with a lowercase letter or digit (Cin, Sum, A1)", fontSize = 9.sp,
                                color = if (problem != null) colors.destructive else colors.faint)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = problem == null, onClick = {
                        val name = renameText.trim()
                        table = table.renamed(input, index, name)
                        statement = canonical(table)
                        status = "Renamed $current to $name"
                        renaming = null
                    }) { Text("Rename", fontSize = 11.sp) }
                    TextButton(onClick = { renaming = null }) { Text("Cancel", fontSize = 11.sp) }
                }
            }
            Column(Modifier.horizontalScroll(rememberScrollState()).heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                // Header cells rename their column.
                Row {
                    table.inputs.forEachIndexed { i, name -> TruthCell("$name ✎", true, false, theme) { renaming = true to i; renameText = name } }
                    Spacer(Modifier.width(8.dp))
                    table.outputs.forEachIndexed { o, name -> TruthCell("$name ✎", true, true, theme) { renaming = false to o; renameText = name } }
                }
                for (row in 0 until table.rows) {
                    Row {
                        table.inputs.indices.forEach { i -> TruthCell(if (table.inputBit(row, i)) "1" else "0", false, false, theme) }
                        Spacer(Modifier.width(8.dp))
                        table.outputs.indices.forEach { o ->
                            TruthCell(table.values[o][row].symbol, false, true, theme) {
                                table = table.with(o, row, table.values[o][row].next())
                                statement = canonical(table)
                                status = "Statement rewritten from the table · Minimize to simplify it"
                            }
                        }
                    }
                }
            }
            Text(
                "Design places the gates on “$layerName” with ${technology.label.lowercase()} — gates the catalogue lacks are built from the ones it has.",
                fontSize = 10.sp, color = colors.muted, modifier = Modifier.padding(top = 10.dp),
            )
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancel) { Text("Cancel") }
                Spacer(Modifier.width(6.dp))
                Button(onClick = { onDesign(table) }) { Text("Design") }
            }
        }
    }
}

/** One truth-table cell: a header (click to rename) or a value (outputs click to cycle). */
@Composable
private fun TruthCell(text: String, header: Boolean, output: Boolean, theme: CircuitTheme, onClick: (() -> Unit)? = null) {
    val colors = LocalPrismColors.current
    Box(
        Modifier
            .size(46.dp, 28.dp)
            .background(Color(if (output) blendArgb(theme.raised, theme.accent, 0.08f) else theme.raised))
            .border(0.5.dp, colors.divider)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (header) FontWeight.Bold else FontWeight.Normal,
            fontSize = if (header) 10.sp else 12.sp,
            maxLines = 1,
            color = when {
                header -> colors.accent
                output && text == "1" -> colors.onSurface
                output && text == "X" -> Color(0xFFFFBF69)
                else -> colors.muted
            },
        )
    }
}

// ── Drawing ─────────────────────────────────────────────────────────────────────────────────

private val ELECTRON_BLUE = Color(0xFF3D8BFF)
private val PHOTON_GOLD = Color(0xFFFFC233)
private val SILK = 0xFFF1F4EE.toInt()
private val COPPER = 0xFFD4A537.toInt()

private fun edaSegmentDistance(p: Offset, a: Offset, b: Offset): Float {
    val d = b - a
    val l2 = d.x * d.x + d.y * d.y
    if (l2 == 0f) return (p - a).getDistance()
    val t = (((p.x - a.x) * d.x + (p.y - a.y) * d.y) / l2).coerceIn(0f, 1f)
    return (p - (a + d * t)).getDistance()
}

private fun DrawScope.drawEda(
    design: EdaDesign,
    sim: CircuitSimulation,
    phase: Float,
    offset: Offset,
    cell: Float,
    density: Float,
    measurer: TextMeasurer,
    theme: CircuitTheme,
) {
    val ic = design.substrate == EdaSubstrate.IC
    fun sx(x: Float) = offset.x + x * cell
    fun sy(y: Float) = offset.y + y * cell
    drawRect(Color(if (ic) 0xFF171B26.toInt() else 0xFF0B3D2A.toInt()))

    // Grid: copper-pour dots on a PCB, metal tracks on a die.
    if (cell >= 5f) {
        val left = (-offset.x / cell).toInt() - 1
        val right = ((size.width - offset.x) / cell).toInt() + 1
        val top = (-offset.y / cell).toInt() - 1
        val bottom = ((size.height - offset.y) / cell).toInt() + 1
        if (ic) {
            val c = Color(0x22B8C2FF)
            for (x in left..right) if (Math.floorMod(x, 2) == 0) drawLine(c, Offset(sx(x.toFloat()), 0f), Offset(sx(x.toFloat()), size.height))
            for (y in top..bottom) if (Math.floorMod(y, 2) == 0) drawLine(c, Offset(0f, sy(y.toFloat())), Offset(size.width, sy(y.toFloat())))
        } else {
            val c = Color(0x2EFFFFFF)
            val r = max(0.8f, 0.9f * density * (cell / (15f * density)))
            for (x in left..right) for (y in top..bottom) drawCircle(c, r, Offset(sx(x.toFloat()), sy(y.toFloat())))
        }
    }

    val fps = design.session.placed.map(EdaFootprints::of)
    if (fps.isNotEmpty()) {
        val l = sx(fps.minOf { it.left } - 4f); val r = sx(fps.maxOf { it.right } + 4f)
        val t = sy(fps.minOf { it.top } - 4f); val b = sy(fps.maxOf { it.bottom } + 4f)
        drawRoundRect(
            Color(if (ic) 0xFF8E99C7.toInt() else 0xFFCFD8C9.toInt()), Offset(l, t), Size(r - l, b - t), CornerRadius(10f * density),
            style = Stroke(if (ic) 3f * density else 2f * density, pathEffect = if (ic) null else PathEffect.dashPathEffect(floatArrayOf(8f * density, 5f * density))),
        )
    } else {
        val text = measurer.measure(if (ic) "Empty die · right-click to add a part" else "Empty board · right-click to add a part",
            TextStyle(color = Color(0xCCFFFFFF), fontSize = 13.sp))
        drawText(text, topLeft = Offset((size.width - text.size.width) / 2f, size.height / 2f))
    }

    fun tracePath(trace: EdaTrace): Path? {
        if (trace.path.size < 2) return null
        return Path().apply {
            moveTo(sx(trace.path[0].x.toFloat()), sy(trace.path[0].y.toFloat()))
            trace.path.drop(1).forEach { lineTo(sx(it.x.toFloat()), sy(it.y.toFloat())) }
        }
    }
    val active = design.activeLayerId
    design.traces.values.sortedBy { if (it.layerId == active) 1 else 0 }.forEach { trace ->
        val path = tracePath(trace) ?: return@forEach
        val alpha = if (trace.layerId == active) 1f else 0.38f
        val zoom = cell / (15f * density)
        if (trace.kind == TraceKind.FIBER) {
            drawPath(path, PHOTON_GOLD.copy(alpha = 0.32f * alpha), style = Stroke(6.5f * density * min(1.4f, zoom), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, Color(0xFFFFE9A8).copy(alpha = alpha), style = Stroke(1.8f * density * min(1.4f, zoom), cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            val color = design.layers.firstOrNull { it.id == trace.layerId }?.color ?: COPPER
            drawPath(path, Color(color).copy(alpha = alpha), style = Stroke(max(1.6f * density, cell * 0.26f), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (trace.conflicted && trace.layerId == active) {
            drawPath(path, Color(0xAAFF3B30), style = Stroke(1f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * density, 4f * density))))
        }
    }

    design.session.placed.forEach { part -> drawEdaPart(design, part, sim, ic, design.layerOf(part.id) == active, ::sx, ::sy, cell, density, measurer, theme) }

    // SPASER emitters firing at their receivers (GST cells, photodiodes, harvesters).
    sim.spaserLinks.forEach { link ->
        val a = design.session.placedById(link.emitterId) ?: return@forEach
        val b = design.session.placedById(link.receiverId) ?: return@forEach
        val from = Offset(sx(a.hole.column.toFloat()), sy(a.hole.row.toFloat()))
        val to = Offset(sx(b.hole.column.toFloat()), sy(b.hole.row.toFloat()))
        val color = Color(com.prism.launcher.circuits.spaserBandColor(link.band))
        val pulse = 0.55f + 0.45f * kotlin.math.sin(phase * 2f * Math.PI.toFloat() * 3f)
        drawLine(color.copy(alpha = 0.35f * pulse), from, to, 7f * density, cap = StrokeCap.Round)
        drawLine(color.copy(alpha = 0.9f * pulse), from, to, 2f * density, cap = StrokeCap.Round)
        drawCircle(color.copy(alpha = 0.8f), 9f * density * pulse, to, style = Stroke(1.6f * density))
    }

    // Electrons (blue) and photons (gold), pointing the way they travel.
    if (sim.power.isPowered) {
        design.traces.values.forEach { trace ->
            val wire = design.session.wires.firstOrNull { it.id == trace.wireId } ?: return@forEach
            if (trace.path.size < 2) return@forEach
            val fiber = trace.kind == TraceKind.FIBER
            val direction = if (fiber) photonDirection(design, wire, sim) else sim.directionFor(wire)
            if (direction == 0) return@forEach
            val points = trace.path.map { Offset(sx(it.x.toFloat()), sy(it.y.toFloat())) }.let { if (direction > 0) it else it.reversed() }
            val lengths = points.zipWithNext { a, b -> (b - a).getDistance() }
            val total = lengths.sum()
            if (total < 8f * density) return@forEach
            val count = (total / ((if (fiber) 34f else 44f) * density)).roundToInt().coerceIn(1, 14)
            val color = if (fiber) PHOTON_GOLD else ELECTRON_BLUE
            val s = (if (fiber) 4.6f else 4.2f) * density
            for (i in 0 until count) {
                var d = ((phase * (if (fiber) 1.6f else 1f) + i.toFloat() / count) % 1f) * total
                var seg = 0
                while (seg < lengths.size - 1 && d > lengths[seg]) { d -= lengths[seg]; seg++ }
                val a = points[seg]; val b = points[seg + 1]
                val len = lengths[seg].coerceAtLeast(0.001f)
                val u = (b - a) / len
                val p = a + u * d
                val tri = Path().apply {
                    moveTo(p.x + u.x * s, p.y + u.y * s)
                    lineTo(p.x - u.x * s * 0.7f - u.y * s * 0.75f, p.y - u.y * s * 0.7f + u.x * s * 0.75f)
                    lineTo(p.x - u.x * s * 0.7f + u.y * s * 0.75f, p.y - u.y * s * 0.7f - u.x * s * 0.75f)
                    close()
                }
                drawPath(tri, color.copy(alpha = 0.92f))
            }
        }
    }
}

private fun photonDirection(design: EdaDesign, wire: CircuitWire, sim: CircuitSimulation): Int {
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

private fun DrawScope.drawEdaPart(
    design: EdaDesign,
    part: PlacedCircuitComponent,
    sim: CircuitSimulation,
    ic: Boolean,
    activeLayer: Boolean,
    sx: (Float) -> Float,
    sy: (Float) -> Float,
    cell: Float,
    density: Float,
    measurer: TextMeasurer,
    theme: CircuitTheme,
) {
    val fp = EdaFootprints.of(part)
    val body = Rect(sx(fp.left - 0.45f), sy(fp.top - 0.45f), sx(fp.right + 0.45f), sy(fp.bottom + 0.45f))
    val a = if (activeLayer) 1f else 0.47f
    val c = part.component
    val look = CircuitVisuals.appearance(c)
    val output = sim.outputFor(part.id)
    val powered = sim.power.isPowered(part.id)

    if (ic) {
        val fill = when {
            c.logic != null && c.category == CircuitCategory.PHOTONIC -> 0xFF4A3B12.toInt()
            c.logic != null -> 0xFF2D3A63.toInt()
            c.category == CircuitCategory.PHOTONIC -> 0xFF3F3414.toInt()
            c.archetype == ComponentArchetype.POWER_SOURCE -> 0xFF4A2626.toInt()
            else -> 0xFF2F3647.toInt()
        }
        drawRect(Color(fill).copy(alpha = a), body.topLeft, body.size)
        var x = body.left + 3f * density
        while (x < body.right - 2f * density) {
            drawRect(Color(0xFF6B7AB8).copy(alpha = a / 3f), Offset(x, body.top + 2f * density), Size(1.5f * density, body.height - 4f * density))
            x += 6f * density
        }
        drawRect(Color(0xFFB8C2FF).copy(alpha = a), body.topLeft, body.size, style = Stroke(1f * density))
    } else {
        drawRoundRect(Color(0xFF082E1F).copy(alpha = a), body.topLeft, body.size, CornerRadius(3f * density))
        drawRoundRect(Color(SILK).copy(alpha = a), body.topLeft, body.size, CornerRadius(3f * density), style = Stroke(1.3f * density))
        if (c.category == CircuitCategory.DIGITAL || c.category == CircuitCategory.ANALOG) {
            drawCircle(Color(SILK).copy(alpha = a), 1.6f * density, Offset(body.left + 4f * density, body.top + 4f * density))
        }
    }

    // The part's schematic symbol: its EDA icon.
    val ink = Color(if (ic) 0xFFE2E7FF.toInt() else SILK).copy(alpha = a)
    val pen = Stroke(max(1.1f * density, cell * 0.09f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val cx = body.center.x; val cy = body.center.y
    val w = body.width * 0.62f; val h = body.height * 0.58f
    val logic = c.logic
    when {
        logic != null -> drawGateSymbol(logic, Rect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), ink, pen, output?.active == true)
        c.archetype == ComponentArchetype.LOGIC_INPUT -> {
            val on = design.session.switches[part.id] == true
            val track = Rect(cx - w / 2, cy - h / 4, cx + w / 2, cy + h / 4)
            drawRoundRect(Color(if (on) 0xFF34C759.toInt() else 0xFF555A63.toInt()).copy(alpha = a), track.topLeft, track.size, CornerRadius(h / 4))
            drawCircle(ink, h / 4 - 1f * density, Offset(if (on) track.right - h / 4 else track.left + h / 4, cy))
        }
        c.archetype == ComponentArchetype.SIGNAL_SOURCE -> {
            val wave = c.waveform ?: Waveform.SQUARE
            val path = Path()
            for (i in 0..40) {
                val x = cx - w / 2 + w * i / 40
                val y = cy + h / 2 - h * wave.level(i / 20.0).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, ink, style = pen)
            drawCircle(ELECTRON_BLUE, 2.2f * density, Offset(cx + w / 2 + 3f * density, cy + h / 2 - h * (output?.level ?: 0f)))
        }
        c.archetype == ComponentArchetype.POWER_SOURCE -> {
            drawLine(ink, Offset(cx - w * 0.3f, cy - h * 0.22f), Offset(cx + w * 0.3f, cy - h * 0.22f), pen.width)
            drawLine(ink, Offset(cx - w * 0.16f, cy + h * 0.1f), Offset(cx + w * 0.16f, cy + h * 0.1f), pen.width)
            label(measurer, powerSpecOf(c)?.let { "%.1f V".format(it.voltage) } ?: "+ −", Offset(cx, cy + h * 0.38f), ink, body)
        }
        c.archetype == ComponentArchetype.LED || look.style == BodyStyle.LED_DOME -> {
            val lit = output?.active == true
            if (lit) drawCircle(Color(output!!.color).copy(alpha = 0.35f), max(w, h) * 0.75f, Offset(cx, cy))
            val tri = Path().apply { moveTo(cx - w * 0.25f, cy - h * 0.35f); lineTo(cx - w * 0.25f, cy + h * 0.35f); lineTo(cx + w * 0.2f, cy); close() }
            if (lit) drawPath(tri, Color(output!!.color)) else drawPath(tri, ink, style = pen)
            drawLine(ink, Offset(cx + w * 0.2f, cy - h * 0.35f), Offset(cx + w * 0.2f, cy + h * 0.35f), pen.width)
        }
        c.archetype == ComponentArchetype.DISPLAY -> {
            val screen = Rect(body.left + 4f * density, body.top + 4f * density, body.right - 4f * density, body.bottom - 4f * density)
            drawRect(Color(0xFF04060A).copy(alpha = a), screen.topLeft, screen.size)
            if (output?.active == true) {
                drawDisplayScene(com.prism.launcher.circuits.DisplayRenderer.scene(c, output), screen, density, measurer)
            } else label(measurer, look.label, Offset(cx, cy - 6f * density), ink, body)
        }
        "resistor" in c.typeName.lowercase() -> {
            val path = Path().apply {
                moveTo(cx - w / 2, cy)
                for (i in 1..6) lineTo(cx - w / 2 + w * i / 6 - w / 12, cy + if (i % 2 == 0) h / 3 else -h / 3)
                lineTo(cx + w / 2, cy)
            }
            drawPath(path, ink, style = pen)
        }
        look.style == BodyStyle.RADIAL || "capacitor" in c.typeName.lowercase() -> {
            drawLine(ink, Offset(cx - w * 0.08f, cy - h * 0.4f), Offset(cx - w * 0.08f, cy + h * 0.4f), pen.width)
            drawLine(ink, Offset(cx + w * 0.08f, cy - h * 0.4f), Offset(cx + w * 0.08f, cy + h * 0.4f), pen.width)
        }
        else -> label(measurer, look.label, Offset(cx, cy - 6f * density), ink, body)
    }

    // Pads, reference designator and the powered badge.
    val padColor = Color(if (ic) 0xFFB8C2FF.toInt() else COPPER).copy(alpha = a)
    val r = max(2.2f * density, cell * 0.3f)
    fp.pads.values.forEach { p -> drawRect(padColor, Offset(sx(p.x.toFloat()) - r, sy(p.y.toFloat()) - r), Size(r * 2, r * 2)) }
    val ref = measurer.measure(part.id, TextStyle(color = Color(if (ic) 0xFFB8C2FF.toInt() else SILK).copy(alpha = a), fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold))
    drawText(ref, topLeft = Offset(body.left, body.top - ref.size.height - 2f * density))
    drawCircle(if (powered) Color(theme.accent) else Color(0x66FFFFFF), 2.2f * density, Offset(body.right - 3f * density, body.top + 3f * density))
}

private fun DrawScope.label(measurer: TextMeasurer, text: String, center: Offset, color: Color, body: Rect) {
    val size = (body.height * 0.22f / density).coerceIn(7f, 13f)
    val layout = measurer.measure(text, TextStyle(color = color, fontSize = size.sp, fontWeight = FontWeight.Bold))
    drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f + 4f * density))
}

/** Distinctive-shape gate symbols, with inversion bubbles for NOT, NAND, NOR and XNOR. */
private fun DrawScope.drawGateSymbol(logic: LogicFunction, r: Rect, ink: Color, pen: Stroke, high: Boolean) {
    val bubble = logic in setOf(LogicFunction.NOT, LogicFunction.NAND, LogicFunction.NOR, LogicFunction.XNOR)
    val br = r.height * 0.1f
    val body = Rect(r.left, r.top, r.right - if (bubble) br * 2 else 0f, r.bottom)
    val path = Path()
    when (logic) {
        LogicFunction.AND, LogicFunction.NAND -> {
            path.moveTo(body.left, body.top)
            path.lineTo(body.center.x, body.top)
            path.arcTo(Rect(body.center.x - body.width / 2, body.top, body.right, body.bottom), -90f, 180f, false)
            path.lineTo(body.left, body.bottom)
            path.close()
        }
        LogicFunction.NOT, LogicFunction.BUFFER -> {
            path.moveTo(body.left, body.top); path.lineTo(body.right, body.center.y); path.lineTo(body.left, body.bottom); path.close()
        }
        else -> {
            path.moveTo(body.left, body.top)
            path.quadraticTo(body.left + body.width * 0.6f, body.top, body.right, body.center.y)
            path.quadraticTo(body.left + body.width * 0.6f, body.bottom, body.left, body.bottom)
            path.quadraticTo(body.left + body.width * 0.25f, body.center.y, body.left, body.top)
            if (logic == LogicFunction.XOR || logic == LogicFunction.XNOR) {
                val extra = Path().apply {
                    moveTo(body.left - br * 1.4f, body.top)
                    quadraticTo(body.left - br * 1.4f + body.width * 0.25f, body.center.y, body.left - br * 1.4f, body.bottom)
                }
                drawPath(extra, ink, style = pen)
            }
        }
    }
    if (high) drawPath(path, ELECTRON_BLUE.copy(alpha = 0.28f))
    drawPath(path, ink, style = pen)
    if (bubble) drawCircle(ink, br, Offset(body.right + br, body.center.y), style = pen)
}
