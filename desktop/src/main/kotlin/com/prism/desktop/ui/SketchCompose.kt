package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.prism.launcher.science.Camera3
import com.prism.launcher.science.Render3
import com.prism.launcher.science.Sketch
import com.prism.launcher.science.Stroke3
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip

/** Paints a core [Sketch] list. Text sizes arrive in pixels and are converted back to sp. */
internal fun DrawScope.drawSketch(items: List<Sketch>, measurer: TextMeasurer) {
    for (item in items) when (item) {
        is Sketch.Path -> {
            val xy = item.xy
            if (xy.size < 4) continue
            val path = Path().apply {
                moveTo(xy[0], xy[1])
                var i = 2
                while (i < xy.size) { lineTo(xy[i], xy[i + 1]); i += 2 }
                if (item.closed) close()
            }
            if (item.fill != 0) drawPath(path, Color(item.fill))
            if (item.stroke != 0) drawPath(path, Color(item.stroke), style = Stroke(item.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        is Sketch.Circle -> {
            if (item.fill != 0) drawCircle(Color(item.fill), item.r, Offset(item.x, item.y))
            if (item.stroke != 0) drawCircle(Color(item.stroke), item.r, Offset(item.x, item.y), style = Stroke(item.width))
        }
        is Sketch.Text -> {
            val layout = measurer.measure(
                item.text,
                TextStyle(
                    fontSize = (item.size / density).sp,
                    color = Color(item.color),
                    fontWeight = if (item.bold) FontWeight.Bold else FontWeight.Normal,
                ),
            )
            val x = when (item.align) {
                -1 -> item.x
                1 -> item.x - layout.size.width
                else -> item.x - layout.size.width / 2f
            }
            drawText(layout, topLeft = Offset(x, item.y - layout.firstBaseline))
        }
    }
}

/** An animated 3D stage: drag to orbit, scroll to zoom. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Scene3DCanvas(
    camera: Camera3,
    modifier: Modifier = Modifier,
    caption: String = "",
    scene: (Float) -> List<Stroke3>,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current.density
    val start = remember { System.nanoTime() }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }
    Canvas(
        modifier
            .onPointerEvent(PointerEventType.Scroll) { event ->
                camera.zoomBy(if (event.changes.first().scrollDelta.y > 0) 0.9f else 1.1f)
            }
            .pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    change.consume()
                    camera.orbit(drag.x, drag.y)
                }
            }
    ) {
        frame.let { }
        drawRect(Color(0xFF080C18))
        val t = (System.nanoTime() - start) / 1e9f
        drawSketch(Render3.draw(scene(t), camera, size.width, size.height, density), measurer)
        if (caption.isNotEmpty()) {
            val layout = measurer.measure(caption, TextStyle(fontSize = 10.sp, color = Color(0x99B8C4DA)))
            drawText(layout, topLeft = Offset(10f, size.height - layout.size.height - 8f))
        }
    }
}

/** Plays the lab's short tones through Java Sound. */
internal object DesktopTone {
    private var clip: Clip? = null

    fun play(samples: ShortArray, sampleRate: Int = 22050) {
        stop()
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, s ->
            bytes[i * 2] = (s.toInt() and 0xFF).toByte()
            bytes[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        clip = runCatching {
            AudioSystem.getClip().apply {
                open(AudioFormat(sampleRate.toFloat(), 16, 1, true, false), bytes, 0, bytes.size)
                start()
            }
        }.getOrNull()
    }

    fun stop() {
        clip?.let { runCatching { it.stop(); it.close() } }
        clip = null
    }
}
