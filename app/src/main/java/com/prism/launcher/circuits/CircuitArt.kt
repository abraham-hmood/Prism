package com.prism.launcher.circuits

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One pin as it appears on screen: body edge, and the metal tip a wire lands on. */
data class ArtPinTarget(
    val pin: ComponentPin,
    val edgeX: Float,
    val edgeY: Float,
    val tipX: Float,
    val tipY: Float,
)

/**
 * Real-world component art for Android.
 *
 * The catalogue gives every part an [ComponentAppearance]; this turns that into the shapes a
 * person recognises -- a resistor with colour bands, a TO-92 transistor, a metal-can laser, an
 * optical pickup with a lens and a flex tail, a lit AMOLED panel. The same drawing code is used on
 * the breadboard, in the picker thumbnails and in the enlarged component popup.
 */
object CircuitArt {

    fun pinTargets(
        component: CircuitComponent,
        cx: Float,
        cy: Float,
        width: Float,
        height: Float,
        density: Float,
    ): List<ArtPinTarget> {
        val lead = max(4f * density, minOf(width, height) * 0.14f)
        return CircuitPins.pinsFor(component).map { pin ->
            val edgeX: Float
            val edgeY: Float
            when (pin.side) {
                PinSide.TOP -> { edgeX = cx + pin.offset * width; edgeY = cy - height / 2f }
                PinSide.BOTTOM -> { edgeX = cx + pin.offset * width; edgeY = cy + height / 2f }
                PinSide.LEFT -> { edgeX = cx - width / 2f; edgeY = cy + pin.offset * height }
                PinSide.RIGHT -> { edgeX = cx + width / 2f; edgeY = cy + pin.offset * height }
            }
            val tipX = when (pin.side) {
                PinSide.LEFT -> edgeX - lead
                PinSide.RIGHT -> edgeX + lead
                else -> edgeX
            }
            val tipY = when (pin.side) {
                PinSide.TOP -> edgeY - lead
                PinSide.BOTTOM -> edgeY + lead
                else -> edgeY
            }
            ArtPinTarget(pin, edgeX, edgeY, tipX, tipY)
        }
    }

    fun drawBody(
        canvas: Canvas,
        component: CircuitComponent,
        cx: Float,
        cy: Float,
        width: Float,
        height: Float,
        density: Float,
        output: CircuitOutputState? = null,
        phase: Float = 0f,
    ) {
        val look = CircuitVisuals.appearance(component)
        val rect = RectF(cx - width / 2f, cy - height / 2f, cx + width / 2f, cy + height / 2f)
        val body = fill(look.bodyColor)
        val accent = fill(look.accentColor)
        val ink = fill(look.inkColor)
        val metal = fill(0xFFB9C2CB.toInt())
        val dark = fill(0xFF14171B.toInt())
        val outline = stroke(0xFF77818B.toInt(), max(1f, 1f * density))
        val style = look.style
        val name = component.typeName.lowercase()

        when (style) {
            BodyStyle.AXIAL -> {
                canvas.drawLine(rect.left, cy, rect.right, cy, stroke(0xFFC7CED6.toInt(), 1.5f * density))
                val bodyRect = RectF(
                    rect.left + width * 0.12f,
                    rect.top + height * 0.2f,
                    rect.right - width * 0.12f,
                    rect.bottom - height * 0.2f,
                )
                canvas.drawRoundRect(bodyRect, height * 0.28f, height * 0.28f, body)
                if (name.contains("diode")) {
                    canvas.drawRect(
                        bodyRect.right - bodyRect.width() * 0.18f,
                        bodyRect.top,
                        bodyRect.right,
                        bodyRect.bottom,
                        metal,
                    )
                } else if (name.contains("inductor")) {
                    val coil = stroke(look.accentColor, max(1.2f, height * 0.11f))
                    val step = bodyRect.width() / 4f
                    for (i in 0 until 4) {
                        canvas.drawArc(
                            RectF(
                                bodyRect.left + i * step,
                                bodyRect.top + bodyRect.height() * 0.12f,
                                bodyRect.left + (i + 1) * step,
                                bodyRect.bottom - bodyRect.height() * 0.12f,
                            ),
                            0f, 180f, false, coil,
                        )
                    }
                } else {
                    val bands = intArrayOf(0xFF5D4037.toInt(), 0xFF1B1B1B.toInt(), 0xFFD32F2F.toInt(), 0xFFC9A227.toInt())
                    for (i in 0 until 4) {
                        val x = bodyRect.left + bodyRect.width() * (0.2f + i * 0.17f)
                        canvas.drawRect(
                            x, bodyRect.top + 1f,
                            x + bodyRect.width() * 0.07f, bodyRect.bottom - 1f,
                            fill(bands[i]),
                        )
                    }
                }
            }
            BodyStyle.RADIAL -> {
                val radius = min(width, height) * 0.4f
                val top = cy - height * 0.16f
                canvas.drawLine(cx - radius * 0.4f, top + radius * 0.6f, cx - radius * 0.4f, rect.bottom, stroke(0xFFC7CED6.toInt(), 1.4f * density))
                canvas.drawLine(cx + radius * 0.4f, top + radius * 0.6f, cx + radius * 0.4f, rect.bottom, stroke(0xFFC7CED6.toInt(), 1.4f * density))
                canvas.drawCircle(cx, top, radius, body)
                canvas.drawArc(RectF(cx - radius, top - radius, cx + radius, top + radius), 195f, 150f, false, stroke(look.accentColor, max(1.2f, radius * 0.14f)))
                canvas.drawLine(cx - radius * 0.28f, top - radius * 0.1f, cx + radius * 0.28f, top - radius * 0.1f, stroke(0xFFE8EEF4.toInt(), 1f * density))
            }
            BodyStyle.CERAMIC -> {
                val radius = min(width, height) * 0.44f
                canvas.drawLine(rect.left, cy, cx - radius, cy, stroke(0xFFC7CED6.toInt(), 1.3f * density))
                canvas.drawLine(cx + radius, cy, rect.right, cy, stroke(0xFFC7CED6.toInt(), 1.3f * density))
                canvas.drawOval(RectF(cx - radius, cy - radius * 0.72f, cx + radius, cy + radius * 0.72f), body)
                canvas.drawOval(RectF(cx - radius, cy - radius * 0.72f, cx + radius, cy + radius * 0.72f), outline)
            }
            BodyStyle.SMD -> {
                canvas.drawRect(rect.left, cy - height * 0.26f, rect.left + width * 0.18f, cy + height * 0.26f, metal)
                canvas.drawRect(rect.right - width * 0.18f, cy - height * 0.26f, rect.right, cy + height * 0.26f, metal)
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.12f, cy - height * 0.34f, rect.right - width * 0.12f, cy + height * 0.34f),
                    height * 0.12f, height * 0.12f, body,
                )
            }
            BodyStyle.TO92 -> {
                val bodyRect = RectF(cx - width * 0.34f, cy - height * 0.42f, cx + width * 0.34f, cy + height * 0.3f)
                canvas.drawRoundRect(bodyRect, width * 0.34f, height * 0.5f, body)
                canvas.drawRect(bodyRect.left, cy + height * 0.06f, bodyRect.right, bodyRect.bottom, body)
                canvas.drawCircle(cx - width * 0.12f, cy - height * 0.16f, max(1f, width * 0.035f), ink)
            }
            BodyStyle.TO220 -> {
                canvas.drawRoundRect(
                    RectF(cx - width * 0.34f, cy - height * 0.4f, cx + width * 0.34f, cy + height * 0.24f),
                    width * 0.05f, width * 0.05f, body,
                )
                canvas.drawRect(cx - width * 0.2f, rect.top, cx + width * 0.2f, cy - height * 0.36f, metal)
                canvas.drawCircle(cx, rect.top + height * 0.14f, max(1f, width * 0.06f), dark)
                canvas.drawRect(cx - width * 0.34f, cy + height * 0.02f, cx + width * 0.34f, cy + height * 0.1f, metal)
            }
            BodyStyle.DIP, BodyStyle.QFP -> {
                val square = style == BodyStyle.QFP
                val insetX = if (square) width * 0.18f else width * 0.12f
                val insetY = if (square) height * 0.18f else height * 0.14f
                val chip = RectF(rect.left + insetX, rect.top + insetY, rect.right - insetX, rect.bottom - insetY)
                canvas.drawRoundRect(chip, width * 0.05f, width * 0.05f, body)
                canvas.drawRoundRect(chip, width * 0.05f, width * 0.05f, outline)
                if (square) {
                    val pinPaint = stroke(0xFFC7CED6.toInt(), max(1f, width * 0.018f))
                    val count = 5
                    for (i in 0 until count) {
                        val fx = chip.left + chip.width() * (i + 1) / (count + 1)
                        val fy = chip.top + chip.height() * (i + 1) / (count + 1)
                        canvas.drawLine(fx, chip.top, fx, chip.top - height * 0.14f, pinPaint)
                        canvas.drawLine(fx, chip.bottom, fx, chip.bottom + height * 0.14f, pinPaint)
                        canvas.drawLine(chip.left, fy, chip.left - width * 0.12f, fy, pinPaint)
                        canvas.drawLine(chip.right, fy, chip.right + width * 0.12f, fy, pinPaint)
                    }
                    canvas.drawCircle(chip.left + chip.width() * 0.12f, chip.top + chip.height() * 0.12f, max(1f, width * 0.03f), ink)
                } else {
                    canvas.drawArc(
                        RectF(cx - width * 0.09f, chip.top - height * 0.06f, cx + width * 0.09f, chip.top + height * 0.1f),
                        180f, 180f, false, stroke(0xFF9AA4AD.toInt(), max(1f, width * 0.02f)),
                    )
                }
            }
            BodyStyle.BGA -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.12f, rect.top + height * 0.12f, rect.right - width * 0.12f, rect.bottom - height * 0.12f),
                    width * 0.04f, width * 0.04f, body,
                )
                val dot = fill(0xFF9AA4AD.toInt())
                for (row in 0 until 4) {
                    for (col in 0 until 4) {
                        val x = rect.left + width * 0.2f + col * width * 0.15f
                        val y = rect.top + height * 0.2f + row * height * 0.15f
                        canvas.drawCircle(x, y, max(0.8f, width * 0.025f), dot)
                    }
                }
            }
            BodyStyle.CYLINDER, BodyStyle.LASER_CAN -> {
                val can = RectF(cx - width * 0.34f, cy - height * 0.4f, cx + width * 0.34f, cy + height * 0.36f)
                canvas.drawRoundRect(can, width * 0.3f, width * 0.18f, metal)
                canvas.drawOval(RectF(can.left, can.top, can.right, can.top + height * 0.2f), fill(0xFFDCE3E9.toInt()))
                val window = RectF(cx - width * 0.14f, cy - height * 0.14f, cx + width * 0.14f, cy + height * 0.12f)
                canvas.drawOval(window, fill(look.accentColor))
                canvas.drawOval(window, stroke(0xFF3A3F45.toInt(), max(1f, width * 0.02f)))
                canvas.drawLine(can.left, cy + height * 0.32f, rect.left, rect.bottom, stroke(0xFFC7CED6.toInt(), 1.2f * density))
                canvas.drawLine(can.right, cy + height * 0.32f, rect.right, rect.bottom, stroke(0xFFC7CED6.toInt(), 1.2f * density))
            }
            BodyStyle.BATTERY -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.08f, rect.top + height * 0.12f, rect.right - width * 0.08f, rect.bottom - height * 0.06f),
                    width * 0.08f, width * 0.08f, body,
                )
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.08f, rect.top + height * 0.12f, rect.right - width * 0.08f, rect.bottom - height * 0.06f),
                    width * 0.08f, width * 0.08f, outline,
                )
                canvas.drawRect(cx - width * 0.09f, rect.top, cx + width * 0.09f, rect.top + height * 0.14f, metal)
                canvas.drawRect(rect.left + width * 0.08f, cy - height * 0.07f, rect.right - width * 0.08f, cy + height * 0.04f, accent)
            }
            BodyStyle.BENCH_SUPPLY -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.04f, rect.top + height * 0.08f, rect.right - width * 0.04f, rect.bottom - height * 0.04f),
                    width * 0.06f, width * 0.06f, body,
                )
                val screen = RectF(rect.left + width * 0.1f, rect.top + height * 0.17f, rect.right - width * 0.1f, rect.top + height * 0.5f)
                canvas.drawRect(screen, fill(0xFF07130D.toInt()))
                canvas.drawRect(screen, stroke(0xFF3C4A43.toInt(), 1f * density))
                val supplyText = output?.text.orEmpty()
                if (supplyText.isNotEmpty()) {
                    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = 0xFF7CE2BB.toInt()
                        textSize = screen.height() * 0.58f
                        textAlign = Paint.Align.CENTER
                        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    }
                    canvas.drawText(supplyText, screen.centerX(), screen.centerY() + text.textSize * 0.34f, text)
                } else {
                    val glow = stroke(0xFF7CE2BB.toInt(), max(1f, height * 0.035f))
                    canvas.drawLine(screen.left + screen.width() * 0.12f, screen.centerY(), screen.left + screen.width() * 0.38f, screen.centerY(), glow)
                    canvas.drawLine(screen.left + screen.width() * 0.48f, screen.centerY(), screen.right - screen.width() * 0.12f, screen.centerY(), glow)
                }
                canvas.drawCircle(rect.left + width * 0.3f, rect.top + height * 0.7f, min(width, height) * 0.09f, fill(0xFF3A3F45.toInt()))
                canvas.drawCircle(rect.left + width * 0.52f, rect.top + height * 0.7f, min(width, height) * 0.09f, fill(0xFF3A3F45.toInt()))
                canvas.drawCircle(rect.right - width * 0.16f, rect.top + height * 0.7f, min(width, height) * 0.05f, fill(0xFFD84343.toInt()))
                canvas.drawCircle(rect.right - width * 0.06f, rect.top + height * 0.7f, min(width, height) * 0.05f, fill(0xFF2F2F32.toInt()))
            }
            BodyStyle.SOLAR -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.04f, rect.top + height * 0.1f, rect.right - width * 0.04f, rect.bottom - height * 0.08f),
                    width * 0.03f, width * 0.03f, body,
                )
                val grid = stroke(0xFF7FD4FF.toInt(), max(0.8f, 1f * density))
                for (i in 1 until 3) {
                    val x = rect.left + width * 0.04f + (rect.width() - width * 0.08f) * i / 3f
                    canvas.drawLine(x, rect.top + height * 0.12f, x, rect.bottom - height * 0.1f, grid)
                }
                canvas.drawLine(rect.left + width * 0.06f, cy, rect.right - width * 0.06f, cy, grid)
            }
            BodyStyle.LED_DOME -> {
                val domeRadius = min(width, height) * 0.36f
                val domeY = cy - height * 0.08f
                // Thumbnails show a dimly recognisable dome. On a board this is the live level, so
                // an LED with one leg wired or too little forward voltage stays dark.
                val lit = output?.level ?: 0.35f
                if (lit > 0.01f) {
                    val glow = argbWithAlpha(look.accentColor, (70 * lit + 35).toInt())
                    canvas.drawCircle(cx, domeY, domeRadius * 2.1f, fill(argbWithAlpha(look.accentColor, (18 * lit).toInt())))
                    canvas.drawCircle(cx, domeY, domeRadius * 1.55f, fill(argbWithAlpha(look.accentColor, (30 * lit).toInt())))
                    canvas.drawCircle(cx, domeY, domeRadius, fill(glow))
                } else {
                    canvas.drawCircle(cx, domeY, domeRadius, fill(blendArgb(look.accentColor, 0xFF20262A.toInt(), 0.62f)))
                }
                canvas.drawCircle(cx, domeY, domeRadius, stroke(0xFFF0F4F6.toInt(), max(1f, domeRadius * 0.08f)))
                canvas.drawCircle(cx - domeRadius * 0.22f, domeY - domeRadius * 0.24f, domeRadius * 0.18f, fill(0x99FFFFFF.toInt()))
                canvas.drawRect(cx - domeRadius * 0.8f, domeY + domeRadius * 0.5f, cx + domeRadius * 0.8f, cy + height * 0.22f, body)
                canvas.drawLine(cx - domeRadius * 0.34f, cy + height * 0.2f, cx - domeRadius * 0.34f, rect.bottom, stroke(0xFFC7CED6.toInt(), 1.2f * density))
                canvas.drawLine(cx + domeRadius * 0.34f, cy + height * 0.2f, cx + domeRadius * 0.34f, rect.bottom, stroke(0xFFC7CED6.toInt(), 1.2f * density))
            }
            BodyStyle.LED_STRIP -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.02f, cy - height * 0.32f, rect.right - width * 0.02f, cy + height * 0.32f),
                    height * 0.12f, height * 0.12f, body,
                )
                val lit = output?.level ?: 0.45f
                for (i in 0 until 4) {
                    val x = rect.left + rect.width() * (0.14f + i * 0.22f)
                    // Addressable strips step through their pixels; phase gives the marquee its
                    // motion without needing a frame count in the saved circuit.
                    val shimmer = if (lit > 0.01f) 0.72f + 0.28f * ((phase * 4f + i * 0.25f) % 1f) else 0f
                    val segment = if (lit > 0.01f) {
                        argbWithAlpha(look.accentColor, (110 + 130 * lit * shimmer).toInt().coerceIn(0, 255))
                    } else {
                        blendArgb(look.accentColor, body.color, 0.72f)
                    }
                    if (lit > 0.01f) {
                        canvas.drawRoundRect(
                            RectF(x - width * 0.09f, cy - height * 0.24f, x + width * 0.09f, cy + height * 0.24f),
                            width * 0.03f, width * 0.03f, fill(argbWithAlpha(look.accentColor, (16 * lit).toInt())),
                        )
                    }
                    canvas.drawRoundRect(
                        RectF(x - width * 0.06f, cy - height * 0.18f, x + width * 0.06f, cy + height * 0.18f),
                        width * 0.02f, width * 0.02f, fill(segment),
                    )
                }
            }
            BodyStyle.OPU -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.03f, rect.top + height * 0.06f, rect.right - width * 0.03f, rect.bottom - height * 0.06f),
                    width * 0.05f, width * 0.05f, body,
                )
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.03f, rect.top + height * 0.06f, rect.right - width * 0.03f, rect.bottom - height * 0.06f),
                    width * 0.05f, width * 0.05f, outline,
                )
                canvas.drawRect(rect.left + width * 0.06f, followedBy(rect, 0.78f), rect.right - width * 0.06f, rect.bottom - height * 0.02f, fill(0xFFB87333.toInt()))
                canvas.drawCircle(cx - width * 0.14f, cy - height * 0.02f, min(width, height) * 0.16f, fill(0xFF0B0D10.toInt()))
                canvas.drawCircle(cx - width * 0.14f, cy - height * 0.02f, min(width, height) * 0.1f, fill(look.accentColor))
                canvas.drawCircle(cx - width * 0.14f, cy - height * 0.02f, min(width, height) * 0.04f, fill(0xFFF2F5FF.toInt()))
                canvas.drawCircle(rect.right - width * 0.18f, rect.top + height * 0.26f, max(1f, width * 0.035f), metal)
                canvas.drawCircle(rect.right - width * 0.18f, rect.bottom - height * 0.22f, max(1f, width * 0.035f), metal)
                canvas.drawRect(rect.left + width * 0.1f, rect.top + height * 0.14f, rect.right - width * 0.32f, rect.top + height * 0.2f, fill(0xFF3A3F45.toInt()))
            }
            BodyStyle.DISPLAY, BodyStyle.OLED_PANEL -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.03f, rect.top + height * 0.08f, rect.right - width * 0.03f, rect.bottom - height * 0.08f),
                    width * 0.04f, width * 0.04f, body,
                )
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.03f, rect.top + height * 0.08f, rect.right - width * 0.03f, rect.bottom - height * 0.08f),
                    width * 0.04f, width * 0.04f, outline,
                )
                val screen = RectF(rect.left + width * 0.08f, rect.top + height * 0.16f, rect.right - width * 0.08f, rect.bottom - height * 0.16f)
                canvas.drawRect(screen, fill(0xFF05070A.toInt()))
                val display = output
                when {
                    display != null && display.active -> {
                        // Whatever the display is fed, drawn the way this display technology draws.
                        drawDisplayScene(canvas, DisplayRenderer.scene(component, display), screen, density)
                    }
                    display != null -> Unit
                    style == BodyStyle.OLED_PANEL -> {
                        val glow = stroke(look.accentColor, max(1.2f, height * 0.045f))
                        for (i in 0 until 3) {
                            val y = screen.top + screen.height() * (0.3f + i * 0.2f)
                            canvas.drawLine(screen.left + screen.width() * 0.1f, y, screen.right - screen.width() * (0.18f + i * 0.12f), y, glow)
                        }
                    }
                    else -> {
                        val cell = fill(argbWithAlpha(look.accentColor, 80))
                        for (row in 0 until 2) {
                            for (col in 0 until 6) {
                                canvas.drawRect(
                                    screen.left + screen.width() * (0.08f + col * 0.15f),
                                    screen.top + screen.height() * (0.2f + row * 0.38f),
                                    screen.left + screen.width() * (0.16f + col * 0.15f),
                                    screen.top + screen.height() * (0.44f + row * 0.38f),
                                    cell,
                                )
                            }
                        }
                    }
                }
            }
            BodyStyle.RELAY -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.05f, rect.top + height * 0.08f, rect.right - width * 0.05f, rect.bottom - height * 0.22f),
                    width * 0.04f, width * 0.04f, body,
                )
                val energized = output?.active == true
                canvas.drawCircle(
                    rect.right - width * 0.16f,
                    rect.top + height * 0.2f,
                    max(1.5f, width * 0.04f),
                    fill(if (energized) 0xFF7CE2BB.toInt() else 0xFF4B4F54.toInt()),
                )
                canvas.drawRect(rect.left + width * 0.1f, rect.bottom - height * 0.2f, rect.right - width * 0.1f, rect.bottom - height * 0.1f, fill(0xFFC9A227.toInt()))
                canvas.drawRect(rect.left + width * 0.1f, rect.bottom - height * 0.1f, rect.right - width * 0.1f, rect.bottom, dark)
            }
            BodyStyle.CRYSTAL -> {
                canvas.drawLine(rect.left, cy, cx - width * 0.34f, cy, stroke(0xFFC7CED6.toInt(), 1.3f * density))
                canvas.drawLine(cx + width * 0.34f, cy, rect.right, cy, stroke(0xFFC7CED6.toInt(), 1.3f * density))
                canvas.drawOval(RectF(cx - width * 0.34f, cy - height * 0.32f, cx + width * 0.34f, cy + height * 0.32f), body)
                canvas.drawOval(RectF(cx - width * 0.34f, cy - height * 0.32f, cx + width * 0.34f, cy + height * 0.32f), outline)
            }
            BodyStyle.CONNECTOR -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.05f, rect.top + height * 0.12f, rect.right - width * 0.05f, rect.bottom - height * 0.12f),
                    width * 0.03f, width * 0.03f, body,
                )
                val cavity = fill(0xFF2A2D31.toInt())
                for (i in 0 until 4) {
                    val x = rect.left + rect.width() * (0.17f + i * 0.22f)
                    canvas.drawRoundRect(
                        RectF(x - width * 0.055f, cy - height * 0.16f, x + width * 0.055f, cy + height * 0.16f),
                        width * 0.015f, width * 0.015f, cavity,
                    )
                }
            }
            BodyStyle.SPASER -> {
                val spec = component.spaser
                val color = spec?.let { spaserBandColor(it.band) } ?: look.accentColor
                val core = min(width, height) * 0.16f
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.05f, rect.top + height * 0.08f, rect.right - width * 0.05f, rect.bottom - height * 0.08f),
                    width * 0.08f, width * 0.08f, body,
                )
                canvas.drawCircle(cx, cy, core * 3.1f, fill(0xFF19151E.toInt()))
                canvas.drawCircle(
                    cx, cy,
                    if (spec?.field == SpaserField.FAR) core * 3.4f else core * 2.6f,
                    stroke(color, max(1f, 1f * density)),
                )
                canvas.drawCircle(cx, cy, core * 2.1f, fill(0xFFB9A88D.toInt()))
                canvas.drawCircle(cx, cy, core * 1.35f, fill(0xFFC9B99F.toInt()))
                canvas.drawCircle(cx, cy, core, fill(0xFFFFF4D6.toInt()))
                val facingY = if (spec?.facing == SpaserFacing.USER) cy - height * 0.38f else cy + height * 0.38f
                canvas.drawLine(cx, cy, cx, facingY, stroke(color, max(1f, 1.4f * density)))
                if (output?.active == true) {
                    canvas.drawCircle(cx, cy, core * 1.7f, fill(color))
                }
                if (spec?.mode == SpaserMode.RECEIVER) {
                    val arrow = stroke(color, max(1f, 1.4f * density))
                    canvas.drawLine(cx - core, facingY, cx, cy + core * 1.9f, arrow)
                    canvas.drawLine(cx + core, facingY, cx, cy + core * 1.9f, arrow)
                }
            }
            BodyStyle.PHOTODIODE -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.07f, rect.top + height * 0.1f, rect.right - width * 0.07f, rect.bottom - height * 0.08f),
                    width * 0.06f, width * 0.06f, body,
                )
                val lens = min(width, height) * 0.24f
                canvas.drawCircle(cx, cy, lens, fill(0xFF0C1118.toInt()))
                canvas.drawCircle(cx, cy, lens, stroke(look.accentColor, max(1f, 1.2f * density)))
                if (output?.active == true) {
                    canvas.drawCircle(cx, cy, lens * 1.7f, stroke(look.accentColor, max(1f, 2f * density)))
                    canvas.drawCircle(cx - lens * 0.18f, cy - lens * 0.18f, lens * 0.16f, fill(0xAAFFFFFF.toInt()))
                }
                canvas.drawLine(cx - lens * 0.7f, cy + lens, cx - lens * 0.7f, rect.bottom, stroke(0xFFC7CED6.toInt(), 1.2f * density))
                canvas.drawLine(cx + lens * 0.7f, cy + lens, cx + lens * 0.7f, rect.bottom, stroke(0xFFC7CED6.toInt(), 1.2f * density))
            }
            BodyStyle.PHASE_CHANGE -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.06f, rect.top + height * 0.14f, rect.right - width * 0.06f, rect.bottom - height * 0.12f),
                    width * 0.04f, width * 0.04f, body,
                )
                for (i in 0 until 3) {
                    val x = rect.left + width * (0.17f + i * 0.24f)
                    canvas.drawRoundRect(
                        RectF(x - width * 0.06f, cy - height * 0.2f, x + width * 0.06f, cy + height * 0.2f),
                        width * 0.02f, width * 0.02f,
                        fill(if (i == 2) look.accentColor else 0xFF303846.toInt()),
                    )
                }
            }
            BodyStyle.SOLID_STATE_BATTERY -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.07f, rect.top + height * 0.1f, rect.right - width * 0.07f, rect.bottom - height * 0.06f),
                    width * 0.06f, width * 0.06f, body,
                )
                canvas.drawRect(cx - width * 0.09f, rect.top, cx + width * 0.09f, rect.top + height * 0.14f, metal)
                for (i in 0 until 3) {
                    val x = rect.left + width * (0.15f + i * 0.24f)
                    canvas.drawRoundRect(
                        RectF(x - width * 0.07f, cy - height * 0.22f, x + width * 0.07f, cy + height * 0.22f),
                        width * 0.02f, width * 0.02f, fill(look.accentColor),
                    )
                }
            }
            BodyStyle.MODULE -> {
                canvas.drawRoundRect(
                    RectF(rect.left + width * 0.04f, rect.top + height * 0.08f, rect.right - width * 0.04f, rect.bottom - height * 0.08f),
                    width * 0.03f, width * 0.03f, body,
                )
                canvas.drawRoundRect(
                    RectF(cx - width * 0.2f, cy - height * 0.2f, cx + width * 0.2f, cy + height * 0.2f),
                    width * 0.02f, width * 0.02f, dark,
                )
                val pin = fill(0xFFC9A227.toInt())
                for (i in 0 until 3) {
                    canvas.drawRect(rect.left + width * 0.06f, rect.top + height * (0.22f + i * 0.2f), rect.left + width * 0.13f, rect.top + height * (0.3f + i * 0.2f), pin)
                }
            }
        }

        // A lit display shows its content, not its name.
        val lit = (style == BodyStyle.DISPLAY || style == BodyStyle.OLED_PANEL) && output?.active == true
        if (!lit) drawLabel(canvas, look.label, cx, cy, width, height, density, look.inkColor)
    }

    /** Draws a [DisplayScene] into [screen]: the shared renderer's primitives, on Android canvas. */
    fun drawDisplayScene(canvas: Canvas, scene: DisplayScene, screen: RectF, density: Float) {
        canvas.save()
        canvas.clipRect(screen)
        canvas.drawRect(screen, fill(scene.background))
        val w = screen.width()
        val h = screen.height()
        fun x(v: Float) = screen.left + v * w
        fun y(v: Float) = screen.top + v * h
        scene.items.forEach { item ->
            when (item) {
                is DisplayItem.Box -> canvas.drawRect(x(item.x), y(item.y), x(item.x + item.w), y(item.y + item.h),
                    if (item.filled) fill(item.color) else stroke(item.color, max(1f, h * 0.012f)))
                is DisplayItem.Line -> canvas.drawLine(x(item.x1), y(item.y1), x(item.x2), y(item.y2),
                    stroke(item.color, max(1f, item.width * h)).apply { strokeCap = Paint.Cap.ROUND })
                is DisplayItem.Dot -> canvas.drawCircle(x(item.x), y(item.y), item.r * min(w, h) * (if (item.filled) 1f else 1f),
                    if (item.filled) fill(item.color) else stroke(item.color, max(1f, h * 0.012f)))
                is DisplayItem.Label -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = item.color
                        textSize = max(3f * density * 0.5f, item.size * h)
                        typeface = Typeface.create(if (item.mono) Typeface.MONOSPACE else Typeface.SANS_SERIF, if (item.bold) Typeface.BOLD else Typeface.NORMAL)
                        textAlign = when (item.align) { 1 -> Paint.Align.CENTER; 2 -> Paint.Align.RIGHT; else -> Paint.Align.LEFT }
                    }
                    canvas.drawText(item.text, x(item.x), y(item.y) + paint.textSize * 0.85f, paint)
                }
            }
        }
        canvas.restore()
    }

    /** Returns a y coordinate measured as a fraction of [rect]'s height. */
    private fun followedBy(rect: RectF, fraction: Float): Float =
        rect.top + rect.height() * fraction

    fun drawPins(
        canvas: Canvas,
        component: CircuitComponent,
        cx: Float,
        cy: Float,
        width: Float,
        height: Float,
        density: Float,
        labels: Boolean,
        connected: Set<String> = emptySet(),
    ) {
        val targets = pinTargets(component, cx, cy, width, height, density)
        val lead = stroke(0xFFB9C2CB.toInt(), max(1f, 1.3f * density))
        val dot = fill(0xFFDCE3E9.toInt())
        val hotDot = fill(0xFF7CE2BB.toInt())
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFD8E4DC.toInt()
            textSize = max(6f * density, minOf(width, height) * 0.1f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
        targets.forEach { target ->
            canvas.drawLine(target.edgeX, target.edgeY, target.tipX, target.tipY, lead)
            canvas.drawCircle(target.tipX, target.tipY, max(1.5f, 2f * density), if (target.pin.id in connected) hotDot else dot)
            if (labels) {
                text.color = if (target.pin.id in connected) 0xFF7CE2BB.toInt() else 0xFFD8E4DC.toInt()
                text.textAlign = Paint.Align.CENTER
                val y = when (target.pin.side) {
                    PinSide.TOP -> target.tipY - 2f * density
                    PinSide.BOTTOM -> target.tipY + text.textSize + 1f * density
                    else -> target.tipY + text.textSize * 0.35f
                }
                text.textAlign = when (target.pin.side) {
                    PinSide.LEFT -> Paint.Align.RIGHT
                    PinSide.RIGHT -> Paint.Align.LEFT
                    else -> Paint.Align.CENTER
                }
                val x = when (target.pin.side) {
                    PinSide.LEFT -> target.tipX - 3f * density
                    PinSide.RIGHT -> target.tipX + 3f * density
                    else -> target.tipX
                }
                canvas.drawText(target.pin.label, x, y, text)
            }
        }
    }

    private fun drawLabel(
        canvas: Canvas,
        label: String,
        cx: Float,
        cy: Float,
        width: Float,
        height: Float,
        density: Float,
        color: Int,
    ) {
        if (height < 18f * density || width < 22f * density) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = minOf(height * 0.24f, 12f * density).coerceAtLeast(6f * density)
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        canvas.drawText(label, cx, cy + paint.textSize * 0.32f, paint)
    }

    private fun fill(color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    private fun stroke(color: Int, width: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
    }
}

/** A small candidate card in the picker. */
class ComponentThumbView(context: Context) : View(context) {

    var component: CircuitComponent? = null
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val comp = component ?: return
        val density = resources.displayMetrics.density
        val look = CircuitVisuals.appearance(comp)
        val w = width * 0.62f
        val h = height * 0.52f
        CircuitArt.drawBody(canvas, comp, width / 2f, height / 2f - 1f, w, h, density)
        CircuitArt.drawPins(
            canvas, comp, width / 2f, height / 2f - 1f, w, h, density,
            labels = false,
            connected = emptySet(),
        )
    }
}

/** A larger, labelled component drawing for the place-and-inspect popup. */
class ComponentArtView(context: Context) : View(context) {

    var theme: CircuitTheme? = null
        set(value) {
            field = value
            invalidate()
        }

    var component: CircuitComponent? = null
        set(value) {
            field = value
            invalidate()
        }

    var session: CircuitSession? = null
        set(value) {
            field = value
            invalidate()
        }

    var placedId: String? = null

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val comp = component ?: return
        val density = resources.displayMetrics.density
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = theme?.background ?: Color.rgb(15, 24, 20)
        canvas.drawRoundRect(
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            12f * density, 12f * density, paint,
        )
        val w = width * 0.58f
        val h = minOf(height * 0.5f, w * 0.74f)
        val cx = width / 2f
        val cy = height * 0.46f
        val id = placedId
        val current = session
        val simulation = current?.simulate()
        val output = id?.let { simulation?.outputFor(it) }
        if (output != null && output.level > 0f) {
            val glow = Paint(Paint.ANTI_ALIAS_FLAG)
            glow.color = argbWithAlpha(output.color, (38 * output.level).toInt().coerceAtLeast(12))
            canvas.drawCircle(cx, cy, maxOf(w, h) * 0.64f, glow)
        }
        CircuitArt.drawBody(canvas, comp, cx, cy, w, h, density, output = output)
        if (comp.archetype == ComponentArchetype.LOGIC_INPUT) {
            // The switch itself, drawn in its state: tapping this view flips it.
            val on = id != null && current?.switches?.get(id) == true
            val track = RectF(cx - w * 0.3f, cy - h * 0.17f, cx + w * 0.3f, cy + h * 0.17f)
            val radius = track.height() / 2f
            canvas.drawRoundRect(track, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (on) 0xFF34C759.toInt() else 0xFF5A5F68.toInt()
            })
            canvas.drawCircle(
                if (on) track.right - radius else track.left + radius, track.centerY(), radius * 0.82f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE },
            )
            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme?.text ?: Color.WHITE
                textSize = 13f * density
                textAlign = Paint.Align.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            canvas.drawText(if (on) "ON · output 1" else "OFF · output 0", cx, track.bottom + 20f * density, label)
            label.textSize = 9.5f * density
            label.typeface = android.graphics.Typeface.DEFAULT
            label.color = theme?.muted ?: Color.LTGRAY
            canvas.drawText("Tap the switch to flip it", cx, height - 8f * density, label)
        }
        val connected = mutableSetOf<String>()
        if (id != null && current != null) {
            CircuitPins.pinsFor(comp).forEach { pin ->
                val node = CircuitNode.Pin(id, pin.id)
                if (current.wires.any { it.touches(node) }) connected += pin.id
            }
        }
        CircuitArt.drawPins(canvas, comp, cx, cy, w, h, density, labels = true, connected = connected)
    }
}

/** The floating circuit icon that opens the infinite breadboard. */
class CircuitFabView(context: Context) : View(context) {

    var theme: CircuitTheme? = null
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Open the infinite breadboard"
        elevation = 10f * density
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f - 2f * density
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(60, 0, 0, 0)
        }
        canvas.drawCircle(cx, cy + 2f * density, radius, shadow)
        val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme?.accent ?: Color.rgb(124, 226, 187)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, disc)

        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme?.onAccent ?: Color.rgb(12, 29, 22)
            style = Paint.Style.STROKE
            strokeWidth = 1.7f * density
            strokeCap = Paint.Cap.ROUND
        }
        val chip = RectF(cx - 7f * density, cy - 6f * density, cx + 7f * density, cy + 6f * density)
        canvas.drawRoundRect(chip, 2f * density, 2f * density, ink)
        for (i in 0 until 3) {
            val y = chip.top + chip.height() * (i + 1) / 4f
            canvas.drawLine(chip.left - 5f * density, y, chip.left, y, ink)
            canvas.drawLine(chip.right, y, chip.right + 5f * density, y, ink)
        }
        for (i in 0 until 2) {
            val x = chip.left + chip.width() * (i + 1) / 3f
            canvas.drawLine(x, chip.top - 4f * density, x, chip.top, ink)
            canvas.drawLine(x, chip.bottom, x, chip.bottom + 4f * density, ink)
        }
        canvas.drawCircle(chip.left - 5f * density, chip.top + chip.height() * 0.25f, 1.7f * density, ink)
        canvas.drawCircle(chip.right + 5f * density, chip.bottom - chip.height() * 0.25f, 1.7f * density, ink)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/** A tiny breadboard preview for a library card. */
class CircuitPreviewView(context: Context) : View(context) {

    var theme: CircuitTheme? = null
        set(value) {
            field = value
            invalidate()
        }

    var project: CircuitProject? = null
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = theme?.board ?: Color.rgb(14, 26, 21)
        canvas.drawRoundRect(
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            8f * density, 8f * density, paint,
        )
        val part = project ?: return
        val session = part.session
        val simulation = session.simulate()
        if (session.placed.isEmpty()) return
        val padding = 8f * density
        val minCol = session.placed.minOf { it.hole.column }
        val maxCol = session.placed.maxOf { it.hole.column }
        val minRow = session.placed.minOf { it.hole.row }
        val maxRow = session.placed.maxOf { it.hole.row }
        val spanCol = (maxCol - minCol).coerceAtLeast(1).toFloat()
        val spanRow = (maxRow - minRow).coerceAtLeast(1).toFloat()
        fun xFor(column: Int): Float = padding + (column - minCol) / spanCol * (width - padding * 2)
        fun yFor(row: Int): Float = padding + (row - minRow) / spanRow * (height - padding * 2)
        fun point(node: CircuitNode): PointF? = when (node) {
            is CircuitNode.Hole -> PointF(xFor(node.hole.column), yFor(node.hole.row))
            is CircuitNode.Rail -> PointF(
                if (node.rail.side == BoardSide.LEFT) 3f * density else width - 3f * density,
                yFor(node.row),
            )
            is CircuitNode.Pin -> session.placedById(node.componentId)?.let {
                PointF(xFor(it.hole.column), yFor(it.hole.row))
            }
        }
        session.wires.forEach { wire ->
            val a = point(wire.from) ?: return@forEach
            val b = point(wire.to) ?: return@forEach
            val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = wire.color
                style = Paint.Style.STROKE
                strokeWidth = 1.1f * density
                strokeCap = Paint.Cap.ROUND
                alpha = 190
            }
            canvas.drawLine(a.x, a.y, b.x, b.y, line)
        }
        session.placed.forEach { placed ->
            val cx = xFor(placed.hole.column)
            val cy = yFor(placed.hole.row)
            val w = 17f * density
            val h = 13f * density
            CircuitArt.drawBody(canvas, placed.component, cx, cy, w, h, density, output = simulation.outputFor(placed.id))
        }
    }
}

internal fun Context.dp(value: Float): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).roundToInt()
