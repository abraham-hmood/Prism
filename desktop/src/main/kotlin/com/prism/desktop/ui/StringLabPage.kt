package com.prism.desktop.ui

import androidx.compose.foundation.background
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.launcher.minigames.MinigameStore
import com.prism.launcher.science.Camera3
import com.prism.launcher.science.StringTheory
import com.prism.launcher.science.StringTheory.Kind
import com.prism.launcher.science.StringTheory.Polar

/**
 * String Lab on the desktop: the same physics and challenges as the phone, with the 3D stage on
 * the left and the controls on the right.
 */
@Composable
internal fun StringLabPage() {
    val colors = LocalPrismColors.current
    val camera = remember { Camera3() }
    var challenge by remember {
        mutableStateOf(StringTheory.CHALLENGES.firstOrNull { it.id !in MinigameStore.stringLabSolved() })
    }
    var state by remember { mutableStateOf(challenge?.start ?: StringTheory.State()) }
    var solvedCount by remember { mutableIntStateOf(MinigameStore.stringLabSolved().size) }
    var showHint by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { DesktopTone.stop() } }

    val r = StringTheory.read(state)
    val c = challenge
    val solved = c != null && c.check(state, r)
    if (solved && MinigameStore.markStringLabSolved(c.id)) solvedCount = MinigameStore.stringLabSolved().size

    Row(Modifier.fillMaxSize().padding(12.dp)) {
        Box(Modifier.weight(1.3f).fillMaxHeight().background(Color(0xFF080C18), RoundedCornerShape(12.dp))) {
            Scene3DCanvas(
                camera, Modifier.fillMaxSize(),
                caption = "A model: string theory is unconfirmed, and this doesn't make electrons or quarks.",
            ) { t -> StringTheory.labScene(state, t) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.width(400.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
            val titleColor = when (r.category) {
                StringTheory.Category.INVALID, StringTheory.Category.TACHYON -> colors.destructive
                StringTheory.Category.MASSIVE -> colors.muted
                else -> Color(0xFF5CFF9D)
            }
            Text(r.label, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = titleColor)
            val charge = if (state.kind == Kind.CLOSED) "charge n=${r.chargeMomentum} w=${r.chargeWinding}" else "momentum charge ${r.chargeMomentum}"
            Text(
                "M² = ${StringTheory.fmt(r.massSquared)}   M = ${StringTheory.fmt(r.mass)}   spin ${r.spin}   $charge",
                fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = colors.onSurface,
            )
            Text(r.detail, fontSize = 12.sp, color = colors.muted, lineHeight = 17.sp, modifier = Modifier.padding(top = 4.dp))

            LabLabel("CHALLENGE · $solvedCount/${StringTheory.CHALLENGES.size} SOLVED")
            Text(
                when {
                    c == null -> "Free play: build any string. Pick a challenge for a goal."
                    solved -> "✓ Solved: ${c.title}. Pick the next one."
                    else -> "${c.title}: ${c.goal}"
                } + if (showHint && c != null && !solved) "\n\nHint: ${c.hint}" else "",
                fontSize = 13.sp, color = colors.onSurface, lineHeight = 19.sp,
            )
            Row {
                LabButton("Pick", picking) { picking = !picking }
                LabButton("Hint", showHint) { showHint = !showHint }
                LabButton("Free play", c == null) { challenge = null }
            }
            if (picking) {
                val done = MinigameStore.stringLabSolved()
                StringTheory.CHALLENGES.forEach { ch ->
                    TextButton(onClick = { challenge = ch; state = ch.start; picking = false; showHint = false }) {
                        Text((if (ch.id in done) "✓ " else "○ ") + ch.title, fontSize = 12.sp, color = if (ch === c) colors.accent else colors.onSurface)
                    }
                }
            }

            LabLabel("STRING")
            Row {
                LabButton("Closed loop", state.kind == Kind.CLOSED) { state = state.copy(kind = Kind.CLOSED) }
                LabButton("Open + branes", state.kind == Kind.OPEN) { state = state.copy(kind = Kind.OPEN) }
                LabButton("▶ Sound", false) { DesktopTone.play(StringTheory.tone(StringTheory.soundingHarmonics(state), state.tension)) }
            }

            LabLabel(if (state.kind == Kind.CLOSED) "LEFT-MOVING WAVES (N = ${state.levelLeft})" else "VIBRATIONS (N = ${state.levelLeft})")
            HarmonicRow(state.left, state.leftPolar, { k, m -> state = state.withLeft(k, m) }, { state = state.copy(leftPolar = it) })
            if (state.kind == Kind.CLOSED) {
                LabLabel("RIGHT-MOVING WAVES (Ñ = ${state.levelRight})")
                HarmonicRow(state.right, state.rightPolar, { k, m -> state = state.withRight(k, m) }, { state = state.copy(rightPolar = it) })
            }

            LabLabel("HIDDEN CIRCLE · RADIUS R = ${StringTheory.fmt(state.radius)}")
            Slider(
                value = StringTheory.sliderFromRadius(state.radius).toFloat(),
                onValueChange = { state = state.copy(radius = StringTheory.radiusFromSlider(it.toDouble())) },
            )
            Stepper("Momentum n", state.momentum) { state = state.copy(momentum = it) }
            if (state.kind == Kind.CLOSED) {
                Stepper("Winding w", state.winding) { state = state.copy(winding = it) }
            } else {
                LabLabel("BRANE SEPARATION d = ${StringTheory.fmt(state.separation)}")
                Slider(
                    value = (state.separation / 10.0).toFloat(),
                    onValueChange = { state = state.copy(separation = (it * 100).toInt() / 10.0) },
                )
            }
            LabLabel("TENSION ×${StringTheory.fmt(state.tension)}")
            Slider(
                value = ((state.tension - 0.5) / 1.5).toFloat(),
                onValueChange = { state = state.copy(tension = 0.5 + (it * 150).toInt() / 100.0) },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "The formulas are exact for the simplest (bosonic) string on a circle, in string units. " +
                    "String theory itself has never been tested by experiment.",
                fontSize = 10.sp, color = colors.faint, lineHeight = 14.sp,
            )
        }
    }
}

@Composable
private fun LabLabel(text: String) {
    Text(
        text, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = LocalPrismColors.current.accent,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun LabButton(label: String, on: Boolean, onClick: () -> Unit) {
    val colors = LocalPrismColors.current
    OutlinedButton(onClick = onClick, modifier = Modifier.padding(end = 5.dp)) {
        Text(label, fontSize = 11.sp, color = if (on) colors.accent else colors.onSurface)
    }
}

@Composable
private fun HarmonicRow(occ: List<Int>, polar: Polar, onSet: (Int, Int) -> Unit, onPolar: (Polar) -> Unit) {
    Row {
        occ.forEachIndexed { k, m ->
            LabButton("k${k + 1} ×$m", m > 0) { onSet(k, (m + 1) % (StringTheory.MAX_QUANTA + 1)) }
        }
    }
    Row {
        LabButton("Into space", polar == Polar.SPACE) { onPolar(Polar.SPACE) }
        LabButton("Around circle", polar == Polar.CIRCLE) { onPolar(Polar.CIRCLE) }
    }
}

@Composable
private fun Stepper(name: String, value: Int, onSet: (Int) -> Unit) {
    val max = StringTheory.MAX_NUMBER
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$name = $value", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = LocalPrismColors.current.onSurface, modifier = Modifier.weight(1f))
        LabButton("−", false) { onSet((value - 1).coerceAtLeast(-max)) }
        LabButton("+", false) { onSet((value + 1).coerceAtMost(max)) }
    }
}
