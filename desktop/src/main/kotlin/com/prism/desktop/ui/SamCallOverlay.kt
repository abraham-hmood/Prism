package com.prism.desktop.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.desktop.DesktopMicrophone
import com.prism.desktop.sam.rememberSamBody
import com.prism.launcher.messaging.Dictation
import com.prism.launcher.sam.SamSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private const val TAU = 6.2831855f
private const val HALF_PI = 1.5707964f

private fun waveOf(phase: Float): Float = abs(kotlin.math.sin(phase.toDouble())).toFloat()

private fun cosOf(angle: Float): Float = kotlin.math.cos(angle.toDouble()).toFloat()

private fun sinOf(angle: Float): Float = kotlin.math.sin(angle.toDouble()).toFloat()

/**
 * Calling Sam, as opposed to typing at her.
 *
 * ## What is real here
 *
 * The microphone button records through [DesktopMicrophone] and transcribes through
 * [Dictation], which is the same pair the composer uses. When there is no microphone or no
 * transcription engine, the screen says which one is missing instead of showing a listening state
 * that is not listening.
 *
 * The equaliser is driven by the recorder's own level while it is recording, so it moves with the
 * room rather than on a timer. With nothing to listen to it falls back to a slow idle wave, which
 * is honest: it is decoration, not a measurement.
 *
 * ## What is not here
 *
 * There is no audio call transport. A PC does not have Prism's phone line, so this is a voice
 * conversation with the local assistant rather than a telephone call, and the screen does not
 * pretend otherwise.
 */
@Composable
fun SamCallOverlay(onEnd: () -> Unit) {
    val microphone = remember { DesktopMicrophone() }
    val scope = rememberCoroutineScope()
    val body = rememberSamBody()
    val accent = Color(SamSettings.getInterfaceColor())

    var listening by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf(0f) }
    var said by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }

    val transition = rememberInfiniteTransition(label = "sam-call")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    fun toggleListening() {
        if (listening) {
            microphone.stop()
            return
        }
        if (!microphone.isAvailable()) {
            note = microphone.unavailableReason()
            return
        }
        val engine = Dictation.preferred()
        if (engine == null) {
            note = Dictation.unavailableReason()
            return
        }
        note = ""
        said = ""
        listening = true
        scope.launch {
            val pcm = withContext(Dispatchers.IO) {
                microphone.recordFor(6, onLevel = { live -> level = live })
            }
            listening = false
            level = 0f
            if (Dictation.peakLevel(pcm) < 0.01f) {
                note = "Nothing reached the microphone. Check that it is not muted."
                return@launch
            }
            note = "Transcribing"
            val result = withContext(Dispatchers.IO) { Dictation.transcribe(pcm) }
            val text = result.text
            if (text.isNullOrBlank()) {
                note = result.error ?: "Heard nothing."
            } else {
                said = text
                note = result.engine
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF05070E), Color(0xFF0A1330), Color(0xFF05070E)),
                ),
            ),
    ) {
        // The body sits behind everything, feet cut by the bottom edge the way a portrait
        // framing a standing figure does.
        if (body != null) {
            Image(
                bitmap = body,
                contentDescription = "Sam",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 40.dp)
                    .fillMaxHeight(0.86f)
                    .aspectRatio(520f / 820f),
            )
        }

        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onEnd) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack, "Back",
                        tint = Color.White.copy(alpha = 0.92f),
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = {}) {
                    Icon(
                        Icons.Filled.MoreHoriz, "More",
                        tint = Color.White.copy(alpha = 0.92f),
                    )
                }
            }

            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "S",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.94f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("Sam", fontSize = 26.sp, color = Color.White.copy(alpha = 0.95f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Your virtual assistant",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.55f),
                    )
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(accent),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            // The halo and bars sit over the torso, which is what makes the figure look like it is
            // speaking rather than the page looking like it has a meter on it.
            Box(
                Modifier.fillMaxWidth().height(210.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(300.dp)) {
                    val radius = size.minDimension * 0.46f
                    drawCircle(
                        color = accent.copy(alpha = 0.16f),
                        radius = radius,
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                    drawCircle(
                        color = accent.copy(alpha = 0.28f),
                        radius = radius * (0.72f + 0.10f * waveOf(phase)),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    val bars = 26
                    for (i in 0 until bars) {
                        val angle = (i.toFloat() / bars) * TAU - HALF_PI
                        val drive = if (listening) 0.35f + level.coerceIn(0f, 1f) * 0.65f else 0.18f
                        val wave = 0.45f + 0.55f * waveOf(phase + i * 0.55f)
                        val length = 10.dp.toPx() + 34.dp.toPx() * wave * drive
                        val start = radius * 0.62f
                        drawLine(
                            color = if (listening) accent else accent.copy(alpha = 0.55f),
                            start = androidx.compose.ui.geometry.Offset(
                                x = center.x + cosOf(angle) * start,
                                y = center.y + sinOf(angle) * start,
                            ),
                            end = androidx.compose.ui.geometry.Offset(
                                x = center.x + cosOf(angle) * (start + length),
                                y = center.y + sinOf(angle) * (start + length),
                            ),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }

            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (listening) "Listening..." else if (said.isNotBlank()) "\u201C" + said + "\u201D" else "Tap the microphone",
                    fontSize = if (said.isNotBlank() && !listening) 15.sp else 18.sp,
                    color = Color.White.copy(alpha = 0.92f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp),
                )
                if (note.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        note,
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.45f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Canvas(Modifier.width(150.dp).height(28.dp)) {
                    val bars = 15
                    val slot = size.width / bars
                    for (i in 0 until bars) {
                        val wave = 0.28f + 0.72f * waveOf(phase * 1.4f + i * 0.7f)
                        val drive = if (listening) 0.4f + level.coerceIn(0f, 1f) else 0.35f
                        val h = size.height * wave * drive
                        drawLine(
                            color = accent,
                            start = androidx.compose.ui.geometry.Offset(slot * i + slot / 2f, (size.height - h) / 2f),
                            end = androidx.compose.ui.geometry.Offset(slot * i + slot / 2f, (size.height + h) / 2f),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }

            Spacer(Modifier.weight(0.45f))

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 34.dp, vertical = 30.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                        .clickableRow { toggleListening() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (listening) Icons.Filled.MicOff else Icons.Filled.Mic,
                        if (listening) "Stop listening" else "Speak to Sam",
                        tint = if (listening) accent else Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.size(26.dp),
                    )
                }
                Box(
                    Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(accent)
                        .clickableRow {
                            if (listening) microphone.stop()
                            onEnd()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Close, "End the conversation",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }
    }
}
