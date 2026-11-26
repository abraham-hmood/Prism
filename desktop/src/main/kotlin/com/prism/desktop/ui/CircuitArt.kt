package com.prism.desktop.ui

import androidx.compose.ui.graphics.drawscope.clipRect
import com.prism.launcher.circuits.DisplayItem
import com.prism.launcher.circuits.DisplayScene
import com.prism.launcher.circuits.DisplayRenderer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.prism.launcher.circuits.BodyStyle
import com.prism.launcher.circuits.CircuitComponent
import com.prism.launcher.circuits.CircuitOutputState
import com.prism.launcher.circuits.CircuitPins
import com.prism.launcher.circuits.CircuitVisuals
import com.prism.launcher.circuits.ComponentPin
import com.prism.launcher.circuits.DisplayCommand
import com.prism.launcher.circuits.PinSide
import com.prism.launcher.circuits.SpaserFacing
import com.prism.launcher.circuits.SpaserField
import com.prism.launcher.circuits.SpaserMode
import com.prism.launcher.circuits.spaserBandColor
import kotlin.math.max
import kotlin.math.min

/** One pin as drawn on desktop: the body edge and the metal tip a wire lands on. */
data class DeskPinTarget(
    val pin: ComponentPin,
    val edge: Offset,
    val tip: Offset,
)

fun deskPinTargets(
    component: CircuitComponent,
    center: Offset,
    width: Float,
    height: Float,
    density: Float,
): List<DeskPinTarget> {
    val lead = max(4f * density, minOf(width, height) * 0.14f)
    return CircuitPins.pinsFor(component).map { pin ->
        val edge = when (pin.side) {
            PinSide.TOP -> Offset(center.x + pin.offset * width, center.y - height / 2f)
            PinSide.BOTTOM -> Offset(center.x + pin.offset * width, center.y + height / 2f)
            PinSide.LEFT -> Offset(center.x - width / 2f, center.y + pin.offset * height)
            PinSide.RIGHT -> Offset(center.x + width / 2f, center.y + pin.offset * height)
        }
        val tip = when (pin.side) {
            PinSide.TOP -> Offset(edge.x, edge.y - lead)
            PinSide.BOTTOM -> Offset(edge.x, edge.y + lead)
            PinSide.LEFT -> Offset(edge.x - lead, edge.y)
            PinSide.RIGHT -> Offset(edge.x + lead, edge.y)
        }
        DeskPinTarget(pin, edge, tip)
    }
}

/**
 * The desktop half of the real-world component art. Shapes and colours come from the shared
 * [CircuitVisuals]; this only translates them into Compose drawing operations.
 */
fun DrawScope.drawCircuitBody(
    component: CircuitComponent,
    center: Offset,
    width: Float,
    height: Float,
    density: Float,
    textMeasurer: TextMeasurer?,
    output: CircuitOutputState? = null,
    phase: Float = 0f,
) {
    val look = CircuitVisuals.appearance(component)
    val left = center.x - width / 2f
    val top = center.y - height / 2f
    val rect = Rect(left, top, left + width, top + height)
    val body = Color(look.bodyColor)
    val accent = Color(look.accentColor)
    val ink = Color(look.inkColor)
    val metal = Color(0xFFB9C2CB.toInt())
    val dark = Color(0xFF14171B.toInt())
    val outline = Stroke(max(1f, density), cap = StrokeCap.Round)
    val name = component.typeName.lowercase()
    val style = look.style

    when (style) {
        BodyStyle.AXIAL -> {
            drawLine(metal, Offset(rect.left, center.y), Offset(rect.right, center.y), 1.5f * density)
            val bodyRect = Rect(
                rect.left + width * 0.12f,
                rect.top + height * 0.2f,
                rect.right - width * 0.12f,
                rect.bottom - height * 0.2f,
            )
            drawRoundRect(body, bodyRect.topLeft, bodyRect.size, CornerRadius(height * 0.28f))
            if (name.contains("diode")) {
                drawRect(
                    metal,
                    Offset(bodyRect.right - bodyRect.width * 0.18f, bodyRect.top),
                    Size(bodyRect.width * 0.18f, bodyRect.height),
                )
            } else if (name.contains("inductor")) {
                for (i in 0 until 4) {
                    val step = bodyRect.width / 4f
                    drawArc(
                        accent,
                        0f, 180f, false,
                        Offset(bodyRect.left + i * step, bodyRect.top + bodyRect.height * 0.12f),
                        Size(step, bodyRect.height * 0.76f),
                        style = Stroke(max(1f, height * 0.1f)),
                    )
                }
            } else {
                val bands = intArrayOf(0xFF5D4037.toInt(), 0xFF1B1B1B.toInt(), 0xFFD32F2F.toInt(), 0xFFC9A227.toInt())
                for (i in 0 until 4) {
                    val x = bodyRect.left + bodyRect.width * (0.2f + i * 0.17f)
                    drawRect(
                        Color(bands[i]),
                        Offset(x, bodyRect.top + 1f),
                        Size(bodyRect.width * 0.07f, bodyRect.height - 2f),
                    )
                }
            }
        }
        BodyStyle.RADIAL -> {
            val radius = min(width, height) * 0.4f
            val cy = center.y - height * 0.16f
            drawLine(metal, Offset(center.x - radius * 0.4f, cy + radius * 0.6f), Offset(center.x - radius * 0.4f, rect.bottom), 1.3f * density)
            drawLine(metal, Offset(center.x + radius * 0.4f, cy + radius * 0.6f), Offset(center.x + radius * 0.4f, rect.bottom), 1.3f * density)
            drawCircle(body, radius, Offset(center.x, cy))
            drawArc(
                accent, 195f, 150f, false,
                Offset(center.x - radius, cy - radius),
                Size(radius * 2f, radius * 2f),
                style = Stroke(max(1f, radius * 0.14f)),
            )
            drawLine(Color(0xFFE8EEF4.toInt()), Offset(center.x - radius * 0.25f, cy - radius * 0.1f), Offset(center.x + radius * 0.25f, cy - radius * 0.1f), 1f * density)
        }
        BodyStyle.CERAMIC -> {
            val radius = min(width, height) * 0.44f
            drawLine(metal, Offset(rect.left, center.y), Offset(center.x - radius, center.y), 1.2f * density)
            drawLine(metal, Offset(center.x + radius, center.y), Offset(rect.right, center.y), 1.2f * density)
            drawOval(body, Offset(center.x - radius, center.y - radius * 0.72f), Size(radius * 2f, radius * 1.44f))
            drawOval(Color.Transparent, Offset(center.x - radius, center.y - radius * 0.72f), Size(radius * 2f, radius * 1.44f), style = outline)
        }
        BodyStyle.SMD -> {
            drawRect(metal, Offset(rect.left, center.y - height * 0.26f), Size(width * 0.18f, height * 0.52f))
            drawRect(metal, Offset(rect.right - width * 0.18f, center.y - height * 0.26f), Size(width * 0.18f, height * 0.52f))
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.12f, center.y - height * 0.34f),
                Size(width * 0.76f, height * 0.68f),
                CornerRadius(height * 0.12f),
            )
        }
        BodyStyle.TO92 -> {
            drawRoundRect(
                body,
                Offset(center.x - width * 0.34f, center.y - height * 0.42f),
                Size(width * 0.68f, height * 0.72f),
                CornerRadius(width * 0.34f, height * 0.5f),
            )
            drawCircle(ink, max(1f, width * 0.035f), Offset(center.x - width * 0.12f, center.y - height * 0.16f))
        }
        BodyStyle.TO220 -> {
            drawRoundRect(
                body,
                Offset(center.x - width * 0.34f, center.y - height * 0.4f),
                Size(width * 0.68f, height * 0.64f),
                CornerRadius(width * 0.05f),
            )
            drawRect(metal, Offset(center.x - width * 0.2f, rect.top), Size(width * 0.4f, height * 0.04f))
            drawCircle(dark, max(1f, width * 0.06f), Offset(center.x, rect.top + height * 0.14f))
            drawRect(metal, Offset(center.x - width * 0.34f, center.y + height * 0.02f), Size(width * 0.68f, height * 0.08f))
        }
        BodyStyle.DIP, BodyStyle.QFP -> {
            val square = style == BodyStyle.QFP
            val insetX = if (square) width * 0.18f else width * 0.12f
            val insetY = if (square) height * 0.18f else height * 0.14f
            val chipTopLeft = Offset(rect.left + insetX, rect.top + insetY)
            val chipSize = Size(width - insetX * 2f, height - insetY * 2f)
            drawRoundRect(body, chipTopLeft, chipSize, CornerRadius(width * 0.05f))
            drawRoundRect(Color.Transparent, chipTopLeft, chipSize, CornerRadius(width * 0.05f), style = outline)
            if (square) {
                val pinColor = metal
                for (i in 0 until 5) {
                    val fx = chipTopLeft.x + chipSize.width * (i + 1) / 6f
                    val fy = chipTopLeft.y + chipSize.height * (i + 1) / 6f
                    drawLine(pinColor, Offset(fx, chipTopLeft.y), Offset(fx, chipTopLeft.y - height * 0.14f), 1.2f * density)
                    drawLine(pinColor, Offset(fx, chipTopLeft.y + chipSize.height), Offset(fx, chipTopLeft.y + chipSize.height + height * 0.14f), 1.2f * density)
                    drawLine(pinColor, Offset(chipTopLeft.x, fy), Offset(chipTopLeft.x - width * 0.12f, fy), 1.2f * density)
                    drawLine(pinColor, Offset(chipTopLeft.x + chipSize.width, fy), Offset(chipTopLeft.x + chipSize.width + width * 0.12f, fy), 1.2f * density)
                }
                drawCircle(ink, max(1f, width * 0.03f), Offset(chipTopLeft.x + chipSize.width * 0.12f, chipTopLeft.y + chipSize.height * 0.12f))
            } else {
                drawArc(
                    metal, 180f, 180f, false,
                    Offset(center.x - width * 0.09f, chipTopLeft.y - height * 0.06f),
                    Size(width * 0.18f, height * 0.16f),
                    style = Stroke(max(1f, width * 0.02f)),
                )
            }
        }
        BodyStyle.BGA -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.12f, rect.top + height * 0.12f),
                Size(width * 0.76f, height * 0.76f),
                CornerRadius(width * 0.04f),
            )
            for (row in 0 until 4) {
                for (col in 0 until 4) {
                    drawCircle(
                        Color(0xFF9AA4AD.toInt()),
                        max(0.8f, width * 0.025f),
                        Offset(
                            rect.left + width * 0.2f + col * width * 0.15f,
                            rect.top + height * 0.2f + row * height * 0.15f,
                        ),
                    )
                }
            }
        }
        BodyStyle.CYLINDER, BodyStyle.LASER_CAN -> {
            val can = Rect(
                center.x - width * 0.34f,
                center.y - height * 0.4f,
                center.x + width * 0.34f,
                center.y + height * 0.36f,
            )
            drawRoundRect(metal, can.topLeft, can.size, CornerRadius(width * 0.3f, width * 0.18f))
            drawOval(Color(0xFFDCE3E9.toInt()), Offset(can.left, can.top), Size(can.width, height * 0.2f))
            val window = Rect(
                center.x - width * 0.14f,
                center.y - height * 0.14f,
                center.x + width * 0.14f,
                center.y + height * 0.12f,
            )
            drawOval(accent, window.topLeft, window.size)
            drawOval(Color.Transparent, window.topLeft, window.size, style = Stroke(max(1f, width * 0.02f)))
            drawLine(metal, Offset(can.left, center.y + height * 0.32f), Offset(rect.left, rect.bottom), 1.2f * density)
            drawLine(metal, Offset(can.right, center.y + height * 0.32f), Offset(rect.right, rect.bottom), 1.2f * density)
        }
        BodyStyle.BATTERY -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.08f, rect.top + height * 0.12f),
                Size(width * 0.84f, height * 0.82f),
                CornerRadius(width * 0.08f),
            )
            drawRoundRect(
                Color.Transparent,
                Offset(rect.left + width * 0.08f, rect.top + height * 0.12f),
                Size(width * 0.84f, height * 0.82f),
                CornerRadius(width * 0.08f),
                style = outline,
            )
            drawRect(metal, Offset(center.x - width * 0.09f, rect.top), Size(width * 0.18f, height * 0.14f))
            drawRect(accent, Offset(rect.left + width * 0.08f, center.y - height * 0.07f), Size(width * 0.84f, height * 0.11f))
        }
        BodyStyle.BENCH_SUPPLY -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.04f, rect.top + height * 0.08f),
                Size(width * 0.92f, height * 0.88f),
                CornerRadius(width * 0.06f),
            )
            val screen = Rect(
                rect.left + width * 0.1f,
                rect.top + height * 0.17f,
                rect.right - width * 0.1f,
                rect.top + height * 0.5f,
            )
            drawRect(Color(0xFF07130D.toInt()), screen.topLeft, screen.size)
            drawRect(Color(0xFF3C4A43.toInt()), screen.topLeft, screen.size, style = Stroke(1f * density))
            val supply = output?.text.orEmpty()
            if (supply.isNotEmpty() && textMeasurer != null) {
                val style = TextStyle(
                    color = Color(0xFF7CE2BB.toInt()),
                    fontSize = (screen.height / density * 0.56f).sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
                val layout = textMeasurer.measure(AnnotatedString(supply), style)
                drawText(
                    layout,
                    topLeft = Offset(
                        screen.center.x - layout.size.width / 2f,
                        screen.center.y - layout.size.height / 2f,
                    ),
                )
            } else {
                drawLine(
                    Color(0xFF7CE2BB.toInt()),
                    Offset(screen.left + screen.width * 0.12f, screen.center.y),
                    Offset(screen.left + screen.width * 0.38f, screen.center.y),
                    max(1f, height * 0.035f),
                )
                drawLine(
                    Color(0xFF7CE2BB.toInt()),
                    Offset(screen.left + screen.width * 0.48f, screen.center.y),
                    Offset(screen.right - screen.width * 0.12f, screen.center.y),
                    max(1f, height * 0.035f),
                )
            }
            drawCircle(Color(0xFF3A3F45.toInt()), min(width, height) * 0.09f, Offset(rect.left + width * 0.3f, rect.top + height * 0.7f))
            drawCircle(Color(0xFF3A3F45.toInt()), min(width, height) * 0.09f, Offset(rect.left + width * 0.52f, rect.top + height * 0.7f))
            drawCircle(Color(0xFFD84343.toInt()), min(width, height) * 0.05f, Offset(rect.right - width * 0.16f, rect.top + height * 0.7f))
            drawCircle(Color(0xFF2F2F32.toInt()), min(width, height) * 0.05f, Offset(rect.right - width * 0.06f, rect.top + height * 0.7f))
        }
        BodyStyle.SOLAR -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.04f, rect.top + height * 0.1f),
                Size(width * 0.92f, height * 0.82f),
                CornerRadius(width * 0.03f),
            )
            val grid = Color(0xFF7FD4FF.toInt())
            for (i in 1 until 3) {
                val x = rect.left + width * 0.04f + width * 0.92f * i / 3f
                drawLine(grid, Offset(x, rect.top + height * 0.12f), Offset(x, rect.bottom - height * 0.1f), 1f * density)
            }
            drawLine(grid, Offset(rect.left + width * 0.06f, center.y), Offset(rect.right - width * 0.06f, center.y), 1f * density)
        }
        BodyStyle.LED_DOME -> {
            val domeRadius = min(width, height) * 0.36f
            val domeY = center.y - height * 0.08f
            val lit = output?.level ?: 0.35f
            if (lit > 0.01f) {
                drawCircle(accent.copy(alpha = 0.12f * lit), domeRadius * 2.1f, Offset(center.x, domeY))
                drawCircle(accent.copy(alpha = 0.24f * lit), domeRadius * 1.55f, Offset(center.x, domeY))
                drawCircle(accent.copy(alpha = 0.4f + 0.45f * lit), domeRadius, Offset(center.x, domeY))
            } else {
                drawCircle(accent.copy(alpha = 0.22f), domeRadius, Offset(center.x, domeY))
            }
            drawCircle(Color(0xFFF0F4F6.toInt()), domeRadius, Offset(center.x, domeY), style = Stroke(max(1f, domeRadius * 0.08f)))
            drawCircle(Color(0x99FFFFFF.toInt()), domeRadius * 0.18f, Offset(center.x - domeRadius * 0.22f, domeY - domeRadius * 0.24f))
            drawRect(
                body,
                Offset(center.x - domeRadius * 0.8f, domeY + domeRadius * 0.5f),
                Size(domeRadius * 1.6f, height * 0.28f),
            )
            drawLine(metal, Offset(center.x - domeRadius * 0.34f, center.y + height * 0.2f), Offset(center.x - domeRadius * 0.34f, rect.bottom), 1.2f * density)
            drawLine(metal, Offset(center.x + domeRadius * 0.34f, center.y + height * 0.2f), Offset(center.x + domeRadius * 0.34f, rect.bottom), 1.2f * density)
        }
        BodyStyle.LED_STRIP -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.02f, center.y - height * 0.32f),
                Size(width * 0.96f, height * 0.64f),
                CornerRadius(height * 0.12f),
            )
            val lit = output?.level ?: 0.45f
            for (i in 0 until 4) {
                val x = rect.left + width * (0.14f + i * 0.22f)
                val shimmer = if (lit > 0.01f) 0.72f + 0.28f * ((phase * 4f + i * 0.25f) % 1f) else 0f
                drawRoundRect(
                    accent.copy(alpha = if (lit > 0.01f) (0.25f + 0.75f * lit * shimmer) else 0.18f),
                    Offset(x - width * 0.06f, center.y - height * 0.18f),
                    Size(width * 0.12f, height * 0.36f),
                    CornerRadius(width * 0.02f),
                )
            }
        }
        BodyStyle.OPU -> {
            val module = Rect(
                rect.left + width * 0.03f,
                rect.top + height * 0.06f,
                rect.right - width * 0.03f,
                rect.bottom - height * 0.06f,
            )
            drawRoundRect(body, module.topLeft, module.size, CornerRadius(width * 0.05f))
            drawRoundRect(Color.Transparent, module.topLeft, module.size, CornerRadius(width * 0.05f), style = outline)
            drawRect(
                Color(0xFFB87333.toInt()),
                Offset(rect.left + width * 0.06f, rect.top + height * 0.78f),
                Size(width * 0.88f, height * 0.16f),
            )
            drawCircle(Color(0xFF0B0D10.toInt()), min(width, height) * 0.16f, Offset(center.x - width * 0.14f, center.y - height * 0.02f))
            drawCircle(accent, min(width, height) * 0.1f, Offset(center.x - width * 0.14f, center.y - height * 0.02f))
            drawCircle(Color(0xFFF2F5FF.toInt()), min(width, height) * 0.04f, Offset(center.x - width * 0.14f, center.y - height * 0.02f))
            drawCircle(metal, max(1f, width * 0.035f), Offset(rect.right - width * 0.18f, rect.top + height * 0.26f))
            drawCircle(metal, max(1f, width * 0.035f), Offset(rect.right - width * 0.18f, rect.bottom - height * 0.22f))
            drawRect(
                Color(0xFF3A3F45.toInt()),
                Offset(rect.left + width * 0.1f, rect.top + height * 0.14f),
                Size(width * 0.58f, height * 0.06f),
            )
        }
        BodyStyle.DISPLAY, BodyStyle.OLED_PANEL -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.03f, rect.top + height * 0.08f),
                Size(width * 0.94f, height * 0.84f),
                CornerRadius(width * 0.04f),
            )
            drawRoundRect(
                Color.Transparent,
                Offset(rect.left + width * 0.03f, rect.top + height * 0.08f),
                Size(width * 0.94f, height * 0.84f),
                CornerRadius(width * 0.04f),
                style = outline,
            )
            val screen = Rect(
                rect.left + width * 0.08f,
                rect.top + height * 0.16f,
                rect.right - width * 0.08f,
                rect.bottom - height * 0.16f,
            )
            drawRect(Color(0xFF05070A.toInt()), screen.topLeft, screen.size)
            val display = output
            when {
                display != null && display.active -> {
                    // Whatever the display is fed, drawn the way this display technology draws.
                    drawDisplayScene(DisplayRenderer.scene(component, display), screen, density, textMeasurer)
                }
                display != null -> Unit
                style == BodyStyle.OLED_PANEL -> {
                    for (i in 0 until 3) {
                        val y = screen.top + screen.height * (0.3f + i * 0.2f)
                        drawLine(
                            accent.copy(alpha = 0.5f),
                            Offset(screen.left + screen.width * 0.1f, y),
                            Offset(screen.right - screen.width * (0.18f + i * 0.12f), y),
                            max(1.2f, height * 0.045f),
                        )
                    }
                }
                else -> {
                    for (row in 0 until 2) {
                        for (col in 0 until 6) {
                            drawRect(
                                accent.copy(alpha = 0.35f),
                                Offset(
                                    screen.left + screen.width * (0.08f + col * 0.15f),
                                    screen.top + screen.height * (0.2f + row * 0.38f),
                                ),
                                Size(screen.width * 0.08f, screen.height * 0.24f),
                            )
                        }
                    }
                }
            }
        }
        BodyStyle.RELAY -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.05f, rect.top + height * 0.08f),
                Size(width * 0.9f, height * 0.7f),
                CornerRadius(width * 0.04f),
            )
            drawCircle(
                if (output?.active == true) Color(0xFF7CE2BB.toInt()) else Color(0xFF4B4F54.toInt()),
                max(1.5f, width * 0.04f),
                Offset(rect.right - width * 0.16f, rect.top + height * 0.2f),
            )
            drawRect(Color(0xFFC9A227.toInt()), Offset(rect.left + width * 0.1f, rect.bottom - height * 0.2f), Size(width * 0.8f, height * 0.1f))
            drawRect(dark, Offset(rect.left + width * 0.1f, rect.bottom - height * 0.1f), Size(width * 0.8f, height * 0.1f))
        }
        BodyStyle.CRYSTAL -> {
            drawLine(metal, Offset(rect.left, center.y), Offset(center.x - width * 0.34f, center.y), 1.3f * density)
            drawLine(metal, Offset(center.x + width * 0.34f, center.y), Offset(rect.right, center.y), 1.3f * density)
            drawOval(body, Offset(center.x - width * 0.34f, center.y - height * 0.32f), Size(width * 0.68f, height * 0.64f))
            drawOval(Color.Transparent, Offset(center.x - width * 0.34f, center.y - height * 0.32f), Size(width * 0.68f, height * 0.64f), style = outline)
        }
        BodyStyle.CONNECTOR -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.05f, rect.top + height * 0.12f),
                Size(width * 0.9f, height * 0.76f),
                CornerRadius(width * 0.03f),
            )
            for (i in 0 until 4) {
                val x = rect.left + width * (0.17f + i * 0.22f)
                drawRoundRect(
                    Color(0xFF2A2D31.toInt()),
                    Offset(x - width * 0.055f, center.y - height * 0.16f),
                    Size(width * 0.11f, height * 0.32f),
                    CornerRadius(width * 0.015f),
                )
            }
        }
        BodyStyle.SPASER -> {
            val spec = component.spaser
            val color = Color(spec?.let { spaserBandColor(it.band) } ?: look.accentColor)
            val core = min(width, height) * 0.16f
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.05f, rect.top + height * 0.08f),
                Size(width * 0.9f, height * 0.84f),
                CornerRadius(width * 0.08f),
            )
            drawCircle(Color(0xFF19151E.toInt()), core * 3.1f, center)
            drawCircle(
                color,
                if (spec?.field == SpaserField.FAR) core * 3.4f else core * 2.6f,
                center,
                style = Stroke(max(1f, 1f * density)),
            )
            drawCircle(Color(0xFFB9A88D.toInt()), core * 2.1f, center)
            drawCircle(Color(0xFFC9B99F.toInt()), core * 1.35f, center)
            drawCircle(Color(0xFFFFF4D6.toInt()), core, center)
            val facingY = if (spec?.facing == SpaserFacing.USER) center.y - height * 0.38f else center.y + height * 0.38f
            drawLine(color, center, Offset(center.x, facingY), max(1f, 1.4f * density))
            if (output?.active == true) drawCircle(color, core * 1.7f, center)
            if (spec?.mode == SpaserMode.RECEIVER) {
                drawLine(color, Offset(center.x - core, facingY), Offset(center.x, center.y + core * 1.9f), max(1f, 1.4f * density))
                drawLine(color, Offset(center.x + core, facingY), Offset(center.x, center.y + core * 1.9f), max(1f, 1.4f * density))
            }
        }
        BodyStyle.PHOTODIODE -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.07f, rect.top + height * 0.1f),
                Size(width * 0.86f, height * 0.82f),
                CornerRadius(width * 0.06f),
            )
            val lens = min(width, height) * 0.24f
            drawCircle(Color(0xFF0C1118.toInt()), lens, center)
            drawCircle(accent, lens, center, style = Stroke(max(1f, 1.2f * density)))
            if (output?.active == true) {
                drawCircle(accent, lens * 1.7f, center, style = Stroke(max(1f, 2f * density)))
                drawCircle(Color.White.copy(alpha = 0.65f), lens * 0.16f, Offset(center.x - lens * 0.18f, center.y - lens * 0.18f))
            }
            drawLine(metal, Offset(center.x - lens * 0.7f, center.y + lens), Offset(center.x - lens * 0.7f, rect.bottom), 1.2f * density)
            drawLine(metal, Offset(center.x + lens * 0.7f, center.y + lens), Offset(center.x + lens * 0.7f, rect.bottom), 1.2f * density)
        }
        BodyStyle.PHASE_CHANGE -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.06f, rect.top + height * 0.14f),
                Size(width * 0.88f, height * 0.74f),
                CornerRadius(width * 0.04f),
            )
            for (i in 0 until 3) {
                val x = rect.left + width * (0.17f + i * 0.24f)
                drawRoundRect(
                    if (i == 2) accent else Color(0xFF303846.toInt()),
                    Offset(x - width * 0.06f, center.y - height * 0.2f),
                    Size(width * 0.12f, height * 0.4f),
                    CornerRadius(width * 0.02f),
                )
            }
        }
        BodyStyle.SOLID_STATE_BATTERY -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.07f, rect.top + height * 0.1f),
                Size(width * 0.86f, height * 0.84f),
                CornerRadius(width * 0.06f),
            )
            drawRect(metal, Offset(center.x - width * 0.09f, rect.top), Size(width * 0.18f, height * 0.14f))
            for (i in 0 until 3) {
                val x = rect.left + width * (0.15f + i * 0.24f)
                drawRoundRect(
                    accent,
                    Offset(x - width * 0.07f, center.y - height * 0.22f),
                    Size(width * 0.14f, height * 0.44f),
                    CornerRadius(width * 0.02f),
                )
            }
        }
        BodyStyle.MODULE -> {
            drawRoundRect(
                body,
                Offset(rect.left + width * 0.04f, rect.top + height * 0.08f),
                Size(width * 0.92f, height * 0.84f),
                CornerRadius(width * 0.03f),
            )
            drawRoundRect(
                dark,
                Offset(center.x - width * 0.2f, center.y - height * 0.2f),
                Size(width * 0.4f, height * 0.4f),
                CornerRadius(width * 0.02f),
            )
            for (i in 0 until 3) {
                drawRect(
                    Color(0xFFC9A227.toInt()),
                    Offset(rect.left + width * 0.06f, rect.top + height * (0.22f + i * 0.2f)),
                    Size(width * 0.07f, height * 0.08f),
                )
            }
        }
    }

    // A lit display shows its content, not its name.
    val lit = (style == BodyStyle.DISPLAY || style == BodyStyle.OLED_PANEL) && output?.active == true
    if (!lit && textMeasurer != null && height >= 18f * density && width >= 22f * density) {
        val style = TextStyle(
            color = ink,
            fontSize = (minOf(height * 0.24f, 12f * density) / density).sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
        )
        val layout = textMeasurer.measure(AnnotatedString(look.label), style)
        drawText(
            layout,
            topLeft = Offset(
                center.x - layout.size.width / 2f,
                center.y - layout.size.height / 2f,
            ),
        )
    }
}

fun DrawScope.drawCircuitPins(
    component: CircuitComponent,
    center: Offset,
    width: Float,
    height: Float,
    density: Float,
    textMeasurer: TextMeasurer?,
    labels: Boolean,
    connected: Set<String> = emptySet(),
) {
    val targets = deskPinTargets(component, center, width, height, density)
    val labelStyle = TextStyle(
        color = Color(0xFFD8E4DC.toInt()),
        fontSize = (max(6f * density, minOf(width, height) * 0.1f) / density).sp,
        fontFamily = FontFamily.Monospace,
    )
    targets.forEach { target ->
        drawLine(
            Color(0xFFB9C2CB.toInt()),
            target.edge,
            target.tip,
            max(1f, 1.3f * density),
            cap = StrokeCap.Round,
        )
        drawCircle(
            if (target.pin.id in connected) Color(0xFF7CE2BB.toInt()) else Color(0xFFDCE3E9.toInt()),
            max(1.5f, 2f * density),
            target.tip,
        )
        if (labels && textMeasurer != null) {
            val layout = textMeasurer.measure(AnnotatedString(target.pin.label), labelStyle)
            val position = when (target.pin.side) {
                PinSide.TOP -> Offset(target.tip.x - layout.size.width / 2f, target.tip.y - layout.size.height - 2f * density)
                PinSide.BOTTOM -> Offset(target.tip.x - layout.size.width / 2f, target.tip.y + 2f * density)
                PinSide.LEFT -> Offset(target.tip.x - layout.size.width - 3f * density, target.tip.y - layout.size.height / 2f)
                PinSide.RIGHT -> Offset(target.tip.x + 3f * density, target.tip.y - layout.size.height / 2f)
            }
            drawText(layout, topLeft = position)
        }
    }
}


/** Draws a [DisplayScene] into [screen]: the shared renderer's primitives, in Compose. */
fun DrawScope.drawDisplayScene(scene: DisplayScene, screen: Rect, density: Float, textMeasurer: TextMeasurer?) {
    clipRect(screen.left, screen.top, screen.right, screen.bottom) {
        drawRect(Color(scene.background), screen.topLeft, screen.size)
        val w = screen.width
        val h = screen.height
        fun x(v: Float) = screen.left + v * w
        fun y(v: Float) = screen.top + v * h
        scene.items.forEach { item ->
            when (item) {
                is DisplayItem.Box -> if (item.filled) drawRect(Color(item.color), Offset(x(item.x), y(item.y)), Size(item.w * w, item.h * h))
                    else drawRect(Color(item.color), Offset(x(item.x), y(item.y)), Size(item.w * w, item.h * h), style = Stroke(max(1f, h * 0.012f)))
                is DisplayItem.Line -> drawLine(Color(item.color), Offset(x(item.x1), y(item.y1)), Offset(x(item.x2), y(item.y2)), max(1f, item.width * h), cap = StrokeCap.Round)
                is DisplayItem.Dot -> if (item.filled) drawCircle(Color(item.color), item.r * min(w, h), Offset(x(item.x), y(item.y)))
                    else drawCircle(Color(item.color), item.r * min(w, h), Offset(x(item.x), y(item.y)), style = Stroke(max(1f, h * 0.012f)))
                is DisplayItem.Label -> {
                    val measurer = textMeasurer ?: return@forEach
                    val px = item.size * h
                    if (px < 2.5f) return@forEach
                    val layout = measurer.measure(
                        AnnotatedString(item.text),
                        TextStyle(
                            color = Color(item.color),
                            fontSize = (px / density).sp,
                            fontFamily = if (item.mono) FontFamily.Monospace else FontFamily.SansSerif,
                            fontWeight = if (item.bold) FontWeight.Bold else FontWeight.Normal,
                        ),
                    )
                    val left = when (item.align) {
                        1 -> x(item.x) - layout.size.width / 2f
                        2 -> x(item.x) - layout.size.width
                        else -> x(item.x)
                    }
                    drawText(layout, topLeft = Offset(left, y(item.y)))
                }
            }
        }
    }
}
