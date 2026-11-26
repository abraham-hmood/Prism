package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.launcher.science.Camera3
import com.prism.launcher.science.ChemistryLab
import com.prism.launcher.science.Sketch
import com.prism.launcher.science.StringTheory

// ── String-theory lessons ─────────────────────────────────────────────────────────

@Composable
internal fun StringLessonsPanel() {
    val colors = LocalPrismColors.current
    var lesson by remember { mutableIntStateOf(0) }
    var step by remember { mutableIntStateOf(0) }
    var showMath by remember { mutableStateOf(false) }
    val camera = remember { Camera3() }
    DisposableEffect(Unit) { onDispose { DesktopTone.stop() } }

    val l = StringTheory.LESSONS[lesson]
    val s = l.steps[step]
    camera.sceneRadius = if (s.scene == StringTheory.Scene.PANTS) 3.6f else 3.2f

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            StringTheory.LESSONS.forEachIndexed { i, item ->
                OutlinedButton(onClick = { lesson = i; step = 0 }, modifier = Modifier.padding(end = 6.dp)) {
                    Text(item.title, fontSize = 11.sp, color = if (i == lesson) colors.accent else colors.onSurface)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1.25f).fillMaxHeight().background(Color(0xFF080C18), RoundedCornerShape(12.dp))) {
                Scene3DCanvas(camera, Modifier.fillMaxSize(), caption = "Drag to turn · scroll to zoom") { t ->
                    StringTheory.lessonScene(s, t)
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Text(l.title, fontSize = 11.sp, color = colors.accent)
                    Spacer(Modifier.height(4.dp))
                    Text(s.heading, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    Spacer(Modifier.height(8.dp))
                    Text(s.body, fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurface)
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { showMath = !showMath }) {
                        Text(if (showMath) "Hide the math" else "Show me the math", color = colors.accent)
                    }
                    if (showMath) {
                        Text(
                            s.math, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace,
                            color = colors.onSurface,
                            modifier = Modifier.fillMaxWidth().background(colors.surfaceRaised, RoundedCornerShape(10.dp)).padding(12.dp),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(StringTheory.HONEST_NOTE, fontSize = 11.sp, color = colors.faint, lineHeight = 16.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = lesson > 0 || step > 0,
                        onClick = {
                            if (step > 0) step-- else { lesson--; step = StringTheory.LESSONS[lesson].steps.size - 1 }
                        },
                    ) { Text("‹ Back") }
                    Text("${step + 1} / ${l.steps.size}", fontSize = 12.sp, color = colors.faint, modifier = Modifier.weight(1f))
                    if (s.scene == StringTheory.Scene.GUITAR || s.scene == StringTheory.Scene.PROPERTIES) {
                        TextButton(onClick = {
                            val hs = if (s.scene == StringTheory.Scene.GUITAR) {
                                val on = StringTheory.guitarHarmonics(s.dial)
                                (1..StringTheory.HARMONICS).map { k -> if (k in on) 1 else 0 }
                            } else StringTheory.soundingHarmonics(s.state)
                            DesktopTone.play(StringTheory.tone(hs, 1.0))
                        }) { Text("▶ Hear it") }
                    }
                    TextButton(
                        enabled = lesson < StringTheory.LESSONS.size - 1 || step < l.steps.size - 1,
                        onClick = { if (step < l.steps.size - 1) step++ else { lesson++; step = 0 } },
                    ) { Text("Next ›") }
                }
            }
        }
    }
}

// ── Chemistry bench ───────────────────────────────────────────────────────────────

@Composable
internal fun ChemistryPanel() {
    val colors = LocalPrismColors.current
    val bench = remember { ChemistryLab.Bench() }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current.density
    var frame by remember { mutableLongStateOf(0L) }
    var ui by remember { mutableIntStateOf(0) }
    var size by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }
    var dragging by remember { mutableIntStateOf(-1) }
    var shelfIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        var last = 0L
        var lastUi = 0L
        while (true) withFrameNanos { now ->
            val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, 0.05f)
            last = now
            if (size.width > 0) bench.beakers.forEachIndexed { i, b ->
                if (i == dragging) ChemistryLab.aimPour(bench, i, size.width, size.height) else ChemistryLab.settle(b)
            }
            bench.step(dt)
            frame = now
            if (now - lastUi > 250_000_000L) { lastUi = now; ui++ }
        }
    }

    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1.4f).fillMaxHeight()) {
            ui.let { }
            val b = bench.current
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                val tool: @Composable (String, Boolean, () -> Unit) -> Unit = { label, on, action ->
                    BenchTool(label, on) { action(); ui++ }
                }
                tool("🔥 Burner", b.burner) { b.burner = !b.burner; if (b.burner) b.ice = false }
                tool("🧊 Ice bath", b.ice) { b.ice = !b.ice; if (b.ice) b.burner = false }
                tool("Lid", b.capped) { bench.toggleLid(b) }
                tool("Stir", b.stirring) { b.stirring = !b.stirring }
                tool("Shake", false) { bench.shake(b) }
                tool("Match", false) { bench.strikeMatch(b) }
                tool("Flame test", false) { bench.flameTest(b) }
                tool("Filter", false) { bench.filter(b) }
                tool("Meter", b.meter) { b.meter = !b.meter }
                tool("Empty", false) { bench.empty(b) }
            }
            Spacer(Modifier.height(6.dp))
            Canvas(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { size = androidx.compose.ui.geometry.Size(it.width.toFloat(), it.height.toFloat()) }
                    .pointerInputTap(bench) { ui++ }
                    .pointerInputDrag(
                        onStart = { x, y ->
                            dragging = ChemistryLab.hit(bench, x, y, size.width, size.height)
                            if (dragging >= 0) { bench.selected = dragging; bench.beakers[dragging].held = true; ui++ }
                        },
                        onMove = { dx, dy ->
                            if (dragging >= 0) {
                                val beaker = bench.beakers[dragging]
                                beaker.x = (beaker.x + dx / size.width).coerceIn(0.1f, 0.9f)
                                beaker.y = (beaker.y + dy / size.height).coerceIn(0.35f, ChemistryLab.REST_Y)
                            }
                        },
                        onEnd = {
                            if (dragging >= 0) bench.beakers[dragging].held = false
                            dragging = -1
                        },
                    )
            ) {
                frame.let { }
                drawRect(Color(0xFF0E1320))
                drawSketch(ChemistryLab.render(bench, size.width, size.height, colors.accent.toArgb(), density), measurer)
            }
            Text(
                "Beaker ${b.name}: ${ChemistryLab.contentsText(b)}",
                fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.muted,
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(
                "Click a beaker to select it. Drag it above the other one to tip it over and pour.",
                fontSize = 10.sp, color = colors.faint,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.width(360.dp).fillMaxHeight()) {
            ui.let { }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                ChemistryLab.SHELVES.forEachIndexed { i, (name, _) ->
                    TextButton(onClick = { shelfIndex = i }) {
                        Text(name, fontSize = 11.sp, color = if (i == shelfIndex) colors.accent else colors.muted)
                    }
                }
            }
            Column(Modifier.weight(0.9f).verticalScroll(rememberScrollState())) {
                ChemistryLab.SHELVES[shelfIndex].second.chunked(3).forEach { rowItems ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                        rowItems.forEach { c ->
                            val swatch = if (Sketch.alpha(c.color) == 0) colors.divider else Color(c.color or 0xFF000000.toInt())
                            Column(
                                Modifier
                                    .weight(1f)
                                    .border(1.5.dp, swatch, RoundedCornerShape(10.dp))
                                    .background(colors.card, RoundedCornerShape(10.dp))
                                    .clickable { bench.add(bench.selected, c.id); ui++ }
                                    .padding(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(c.formula, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                                Text(c.name, fontSize = 9.sp, color = colors.muted, lineHeight = 12.sp)
                            }
                        }
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Text("LAB NOTEBOOK", fontSize = 10.sp, color = colors.faint, modifier = Modifier.padding(vertical = 6.dp))
            Column(Modifier.weight(1.1f).verticalScroll(rememberScrollState())) {
                if (bench.log.isEmpty()) {
                    Text(
                        "Click a chemical to add it to the selected beaker. Try vinegar + baking soda, silver nitrate + salt, " +
                            "or zinc in copper sulfate. Heat it, cool it, cap it, strike a match.",
                        fontSize = 12.sp, color = colors.onSurface, lineHeight = 18.sp,
                    )
                }
                bench.log.take(30).forEach { e ->
                    Column(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp)
                            .background(colors.card, RoundedCornerShape(10.dp)).padding(10.dp)
                    ) {
                        Text("${e.title} · beaker ${e.beaker}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                        Text(e.type, fontSize = 10.sp, color = colors.accent)
                        if (e.equation.isNotEmpty()) Text(e.equation, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = colors.onSurface, modifier = Modifier.padding(vertical = 3.dp))
                        Text(e.explanation, fontSize = 11.sp, color = colors.muted, lineHeight = 16.sp)
                    }
                }
                Text(
                    "A simulation. Many of these chemicals are corrosive or toxic: real experiments belong in a supervised lab.",
                    fontSize = 10.sp, color = colors.faint, lineHeight = 14.sp,
                )
            }
        }
    }
}

@Composable
private fun BenchTool(label: String, on: Boolean, onClick: () -> Unit) {
    val colors = LocalPrismColors.current
    OutlinedButton(onClick = onClick, modifier = Modifier.padding(end = 5.dp)) {
        Text(label, fontSize = 11.sp, color = if (on) colors.accent else colors.onSurface)
    }
}

private fun Modifier.pointerInputTap(bench: ChemistryLab.Bench, onChange: () -> Unit): Modifier =
    pointerInput("tap") {
        detectTapGestures { at ->
            val i = ChemistryLab.hit(bench, at.x, at.y, size.width.toFloat(), size.height.toFloat())
            if (i >= 0) { bench.selected = i; onChange() }
        }
    }

private fun Modifier.pointerInputDrag(
    onStart: (Float, Float) -> Unit,
    onMove: (Float, Float) -> Unit,
    onEnd: () -> Unit,
): Modifier = pointerInput("drag") {
    detectDragGestures(
        onDragStart = { at -> onStart(at.x, at.y) },
        onDragEnd = onEnd,
        onDragCancel = onEnd,
    ) { change, drag ->
        change.consume()
        onMove(drag.x, drag.y)
    }
}
