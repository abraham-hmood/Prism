package com.prism.launcher.systemui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.prism.launcher.theme.ThemeModeSpec
import kotlin.math.min

/** The three destinations every Prism navigation bar carries. */
enum class NavButton { BACK, HOME, RECENTS }

val NAV_STYLE_LABELS: List<Pair<String, String>> = listOf(
    "xOS" to "xos",
    "Metro" to "metro",
    "Symbie" to "symbie",
    "Aurora" to "aurora",
    "Terminal" to "terminal",
    "Paper" to "paper",
    "Neon Grid" to "neongrid",
    "Clay" to "clay",
    "Fusion" to "fusion",
    "Spark" to "spark",
)

val NAV_TINT_LABELS: List<Pair<String, String>> = listOf(
    "Text" to "text",
    "Accent" to "accent",
    "Second accent" to "accentAlt",
)

/**
 * Draws the navigation chrome and its glyphs.
 *
 * One renderer feeds the live accessibility window, the gallery minimap and the theme editor.
 * Every built-in theme names its own glyph language, so the difference is in the drawing rather
 * than in a coat of paint over three stock Android icons.
 */
object NavBarArt {

    fun drawChrome(
        canvas: Canvas,
        bounds: RectF,
        styleName: String,
        surfaceColor: Int,
        opacity: Int,
        accent: Int,
        accentAlt: Int,
        textColor: Int,
        corner: Float,
        glow: Boolean,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val fill = withAlpha(surfaceColor, opacity.coerceIn(30, 100) * 255 / 100)
        val softAccent = withAlpha(accent, if (glow) 54 else 34)
        val width = bounds.width()
        val height = bounds.height()
        val inset = min(width * 0.025f, height * 0.16f)

        when (styleName) {
            "metro" -> {
                paint.color = fill
                canvas.drawRect(bounds, paint)
                paint.color = withAlpha(accent, 210)
                canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + height * 0.035f, paint)
                for (index in 0 until 4) {
                    val x = bounds.left + width * (0.12f + index * 0.035f)
                    canvas.drawRect(x, bounds.top + height * 0.10f, x + height * 0.07f, bounds.top + height * 0.17f, paint)
                }
            }
            "symbie" -> {
                val pill = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
                paint.color = fill
                canvas.drawRoundRect(pill, pill.height() * 0.5f, pill.height() * 0.5f, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.1f
                paint.color = withAlpha(textColor, 34)
                canvas.drawRoundRect(pill, pill.height() * 0.5f, pill.height() * 0.5f, paint)
                paint.style = Paint.Style.FILL
            }
            "aurora" -> {
                paint.color = fill
                canvas.drawRect(bounds, paint)
                val line = RectF(bounds.left, bounds.top, bounds.right, bounds.top + height * 0.06f)
                paint.shader = LinearGradient(
                    bounds.left, bounds.top, bounds.right, bounds.top,
                    intArrayOf(Color.TRANSPARENT, accent, accentAlt, Color.TRANSPARENT),
                    floatArrayOf(0f, 0.28f, 0.72f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(line, paint)
                paint.shader = null
                paint.color = softAccent
                canvas.drawCircle(bounds.left + width * 0.17f, bounds.centerY(), height * 0.42f, paint)
                paint.color = withAlpha(accentAlt, if (glow) 42 else 25)
                canvas.drawCircle(bounds.right - width * 0.17f, bounds.centerY(), height * 0.46f, paint)
            }
            "terminal" -> {
                paint.color = fill
                canvas.drawRect(bounds, paint)
                paint.color = withAlpha(accent, 190)
                canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + height * 0.045f, paint)
                paint.color = withAlpha(textColor, 18)
                var x = bounds.left + width * 0.05f
                while (x < bounds.right) {
                    canvas.drawRect(x, bounds.top, x + 0.7f, bounds.bottom, paint)
                    x += width * 0.035f
                }
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f
                paint.color = withAlpha(accent, 120)
                canvas.drawRect(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset, paint)
                paint.style = Paint.Style.FILL
            }
            "paper" -> {
                paint.color = fill
                canvas.drawRect(bounds, paint)
                paint.color = withAlpha(textColor, 30)
                canvas.drawRect(bounds.left, bounds.bottom - height * 0.11f, bounds.right, bounds.bottom - height * 0.095f, paint)
                paint.color = withAlpha(accent, 85)
                canvas.drawRect(bounds.left + width * 0.07f, bounds.top, bounds.left + width * 0.073f, bounds.bottom, paint)
                paint.color = withAlpha(accent, 35)
                canvas.drawCircle(bounds.right - width * 0.08f, bounds.centerY(), height * 0.24f, paint)
            }
            "neongrid" -> {
                paint.color = fill
                canvas.drawRect(bounds, paint)
                paint.color = withAlpha(accent, 18)
                var x = bounds.left + width * 0.06f
                while (x < bounds.right) {
                    canvas.drawRect(x, bounds.top, x + 0.8f, bounds.bottom, paint)
                    x += width * 0.055f
                }
                paint.color = withAlpha(accent, 190)
                canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + 1.3f, paint)
                canvas.drawRect(bounds.left, bounds.bottom - 1.3f, bounds.right, bounds.bottom, paint)
            }
            "clay" -> {
                val blob = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
                paint.color = fill
                canvas.drawRoundRect(blob, inset * 1.7f, inset * 1.7f, paint)
                paint.color = withAlpha(accent, if (glow) 55 else 28)
                canvas.drawCircle(blob.left + blob.height() * 0.55f, blob.centerY(), blob.height() * 0.38f, paint)
                paint.color = withAlpha(accentAlt, 38)
                canvas.drawCircle(blob.right - blob.height() * 0.60f, blob.centerY(), blob.height() * 0.30f, paint)
            }
            "fusion" -> {
                val card = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
                paint.color = fill
                canvas.drawRoundRect(card, min(corner, card.height() * 0.45f), min(corner, card.height() * 0.45f), paint)
                paint.color = withAlpha(accent, 70)
                canvas.drawRect(card.left + card.width() * 0.10f, card.centerY(), card.centerX(), card.centerY() + 1.1f, paint)
                paint.color = withAlpha(accentAlt, 70)
                canvas.drawRect(card.centerX(), card.centerY(), card.right - card.width() * 0.10f, card.centerY() + 1.1f, paint)
            }
            "spark" -> {
                val pill = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
                paint.color = fill
                canvas.drawRoundRect(pill, pill.height() * 0.5f, pill.height() * 0.5f, paint)
                paint.color = softAccent
                canvas.drawCircle(bounds.left + width * 0.14f, bounds.centerY(), height * 0.22f, paint)
                canvas.drawCircle(bounds.right - width * 0.14f, bounds.centerY(), height * 0.22f, paint)
                paint.color = withAlpha(accentAlt, 110)
                canvas.drawCircle(bounds.left + width * 0.14f, bounds.centerY(), height * 0.075f, paint)
                canvas.drawCircle(bounds.right - width * 0.14f, bounds.centerY(), height * 0.075f, paint)
            }
            else -> {
                paint.color = fill
                canvas.drawRect(bounds, paint)
                paint.color = withAlpha(textColor, 20)
                canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + 0.8f, paint)
                paint.color = softAccent
                canvas.drawCircle(bounds.centerX(), bounds.centerY(), height * 0.50f, paint)
            }
        }
    }

    fun drawIcon(
        canvas: Canvas,
        styleName: String,
        button: NavButton,
        cx: Float,
        cy: Float,
        size: Float,
        tintColor: Int,
        accent: Int,
        accentAlt: Int,
        glow: Boolean,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val detail = if (tintColor == accent) accentAlt else accent
        if (glow) {
            paint.color = withAlpha(accent, 34)
            canvas.drawCircle(cx, cy, size * 0.66f, paint)
        }
        paint.color = tintColor
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * 0.115f
        val s = size / 2f
        when (styleName) {
            "metro" -> drawMetro(canvas, paint, button, cx, cy, s, tintColor, detail)
            "symbie" -> drawSymbie(canvas, paint, button, cx, cy, s, tintColor, detail)
            "aurora" -> drawAurora(canvas, paint, button, cx, cy, s, tintColor, detail, accentAlt)
            "terminal" -> drawTerminal(canvas, paint, button, cx, cy, s, tintColor, detail)
            "paper" -> drawPaper(canvas, paint, button, cx, cy, s, tintColor, detail)
            "neongrid" -> drawNeonGrid(canvas, paint, button, cx, cy, s, tintColor, detail)
            "clay" -> drawClay(canvas, paint, button, cx, cy, s, tintColor, detail)
            "fusion" -> drawFusion(canvas, paint, button, cx, cy, s, tintColor, detail, accentAlt)
            "spark" -> drawSpark(canvas, paint, button, cx, cy, s, tintColor, detail)
            else -> drawXos(canvas, paint, button, cx, cy, s, tintColor, detail)
        }
    }

    private fun drawXos(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int) {
        when (button) {
            NavButton.BACK -> {
                val path = Path().apply {
                    moveTo(cx + s * 0.28f, cy - s * 0.48f)
                    lineTo(cx - s * 0.18f, cy)
                    lineTo(cx + s * 0.28f, cy + s * 0.48f)
                }
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawCircle(cx + s * 0.42f, cy, s * 0.10f, paint)
            }
            NavButton.HOME -> {
                val path = Path().apply {
                    moveTo(cx - s * 0.58f, cy + s * 0.02f)
                    lineTo(cx, cy - s * 0.52f)
                    lineTo(cx + s * 0.58f, cy + s * 0.02f)
                    lineTo(cx + s * 0.48f, cy + s * 0.02f)
                    lineTo(cx + s * 0.48f, cy + s * 0.52f)
                    lineTo(cx - s * 0.48f, cy + s * 0.52f)
                    lineTo(cx - s * 0.48f, cy + s * 0.02f)
                    close()
                }
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawCircle(cx, cy + s * 0.20f, s * 0.13f, paint)
            }
            NavButton.RECENTS -> {
                paint.strokeWidth = s * 0.13f
                canvas.drawLine(cx - s * 0.55f, cy - s * 0.36f, cx + s * 0.20f, cy - s * 0.36f, paint)
                canvas.drawLine(cx - s * 0.55f, cy, cx + s * 0.48f, cy, paint)
                paint.color = detail
                canvas.drawLine(cx - s * 0.55f, cy + s * 0.36f, cx + s * 0.02f, cy + s * 0.36f, paint)
            }
        }
    }

    private fun drawMetro(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int) {
        paint.style = Paint.Style.FILL
        when (button) {
            NavButton.BACK -> {
                paint.color = tint
                canvas.drawRect(cx - s * 0.55f, cy - s * 0.55f, cx - s * 0.05f, cy - s * 0.05f, paint)
                paint.color = detail
                canvas.drawRect(cx - s * 0.05f, cy - s * 0.05f, cx + s * 0.55f, cy + s * 0.55f, paint)
                paint.color = tint
                paint.strokeWidth = s * 0.13f
                paint.style = Paint.Style.STROKE
                canvas.drawLine(cx + s * 0.54f, cy - s * 0.54f, cx - s * 0.15f, cy + s * 0.15f, paint)
            }
            NavButton.HOME -> {
                val gap = s * 0.10f
                val block = s * 0.48f
                paint.color = tint
                canvas.drawRect(cx - block - gap, cy - block - gap, cx - gap, cy - gap, paint)
                canvas.drawRect(cx + gap, cy - block - gap, cx + block + gap, cy - gap, paint)
                canvas.drawRect(cx - block - gap, cy + gap, cx - gap, cy + block + gap, paint)
                paint.color = detail
                canvas.drawRect(cx + gap, cy + gap, cx + block + gap, cy + block + gap, paint)
            }
            NavButton.RECENTS -> {
                paint.color = tint
                canvas.drawRect(cx - s * 0.60f, cy - s * 0.28f, cx - s * 0.10f, cy + s * 0.55f, paint)
                canvas.drawRect(cx - s * 0.02f, cy - s * 0.50f, cx + s * 0.30f, cy + s * 0.55f, paint)
                paint.color = detail
                canvas.drawRect(cx + s * 0.38f, cy - s * 0.10f, cx + s * 0.62f, cy + s * 0.55f, paint)
            }
        }
    }

    private fun drawSymbie(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int) {
        paint.strokeWidth = s * 0.16f
        when (button) {
            NavButton.BACK -> {
                val path = Path().apply {
                    moveTo(cx + s * 0.18f, cy - s * 0.48f)
                    cubicTo(cx - s * 0.30f, cy - s * 0.35f, cx - s * 0.42f, cy + s * 0.25f, cx - s * 0.04f, cy + s * 0.05f)
                    lineTo(cx + s * 0.26f, cy + s * 0.48f)
                }
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawCircle(cx - s * 0.38f, cy - s * 0.52f, s * 0.14f, paint)
            }
            NavButton.HOME -> {
                val path = Path().apply {
                    moveTo(cx - s * 0.55f, cy + s * 0.30f)
                    cubicTo(cx - s * 0.55f, cy - s * 0.45f, cx + s * 0.55f, cy - s * 0.45f, cx + s * 0.55f, cy + s * 0.30f)
                    lineTo(cx + s * 0.45f, cy + s * 0.48f)
                    lineTo(cx - s * 0.45f, cy + s * 0.48f)
                    close()
                }
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawCircle(cx, cy + s * 0.08f, s * 0.13f, paint)
            }
            NavButton.RECENTS -> {
                paint.style = Paint.Style.FILL
                paint.color = withAlpha(tint, 80)
                canvas.drawCircle(cx - s * 0.30f, cy, s * 0.34f, paint)
                paint.color = withAlpha(tint, 130)
                canvas.drawCircle(cx, cy, s * 0.34f, paint)
                paint.color = detail
                canvas.drawCircle(cx + s * 0.30f, cy, s * 0.34f, paint)
            }
        }
    }

    private fun drawAurora(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int, accentAlt: Int) {
        paint.strokeWidth = s * 0.12f
        when (button) {
            NavButton.BACK -> {
                val arc = RectF(cx - s * 0.52f, cy - s * 0.50f, cx + s * 0.52f, cy + s * 0.50f)
                canvas.drawArc(arc, 150f, 190f, false, paint)
                val head = Path().apply {
                    moveTo(cx - s * 0.43f, cy - s * 0.08f)
                    lineTo(cx - s * 0.60f, cy - s * 0.22f)
                    lineTo(cx - s * 0.62f, cy + s * 0.09f)
                }
                canvas.drawPath(head, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawCircle(cx - s * 0.02f, cy, s * 0.08f, paint)
            }
            NavButton.HOME -> {
                paint.style = Paint.Style.STROKE
                paint.color = tint
                canvas.drawArc(RectF(cx - s * 0.54f, cy - s * 0.10f, cx + s * 0.54f, cy + s * 0.72f), 180f, 180f, false, paint)
                paint.color = withAlpha(accentAlt, 170)
                canvas.drawArc(RectF(cx - s * 0.33f, cy + s * 0.10f, cx + s * 0.33f, cy + s * 0.54f), 180f, 180f, false, paint)
                canvas.drawLine(cx - s * 0.60f, cy + s * 0.52f, cx + s * 0.60f, cy + s * 0.52f, paint)
            }
            NavButton.RECENTS -> {
                for (index in 0 until 3) {
                    val x = cx + (index - 1) * s * 0.34f
                    val path = Path().apply {
                        moveTo(x, cy - s * 0.50f)
                        cubicTo(x - s * 0.28f, cy - s * 0.10f, x + s * 0.22f, cy + s * 0.10f, x, cy + s * 0.50f)
                    }
                    paint.color = if (index == 1) detail else tint
                    paint.alpha = if (index == 1) 255 else 165
                    canvas.drawPath(path, paint)
                }
                paint.alpha = 255
            }
        }
    }

    private fun drawTerminal(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int) {
        paint.strokeWidth = s * 0.13f
        when (button) {
            NavButton.BACK -> {
                canvas.drawLine(cx - s * 0.58f, cy - s * 0.48f, cx - s * 0.58f, cy + s * 0.48f, paint)
                val path = Path().apply {
                    moveTo(cx - s * 0.25f, cy - s * 0.36f)
                    lineTo(cx + s * 0.12f, cy)
                    lineTo(cx - s * 0.25f, cy + s * 0.36f)
                }
                canvas.drawPath(path, paint)
                paint.color = detail
                canvas.drawLine(cx + s * 0.28f, cy + s * 0.36f, cx + s * 0.58f, cy + s * 0.36f, paint)
            }
            NavButton.HOME -> {
                canvas.drawLine(cx - s * 0.58f, cy - s * 0.48f, cx - s * 0.58f, cy + s * 0.48f, paint)
                canvas.drawLine(cx - s * 0.58f, cy + s * 0.48f, cx - s * 0.26f, cy + s * 0.48f, paint)
                canvas.drawLine(cx + s * 0.58f, cy - s * 0.48f, cx + s * 0.58f, cy + s * 0.48f, paint)
                canvas.drawLine(cx + s * 0.26f, cy + s * 0.48f, cx + s * 0.58f, cy + s * 0.48f, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawRect(cx - s * 0.17f, cy - s * 0.17f, cx + s * 0.17f, cy + s * 0.17f, paint)
            }
            NavButton.RECENTS -> {
                for (index in 0 until 3) {
                    val y = cy - s * 0.32f + index * s * 0.32f
                    canvas.drawLine(cx - s * 0.56f, y, cx + s * 0.30f, y, paint)
                    paint.color = if (index == 1) detail else tint
                    canvas.drawCircle(cx + s * 0.50f, y, s * 0.055f, paint)
                }
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawRect(cx - s * 0.56f, cy + s * 0.48f, cx - s * 0.36f, cy + s * 0.56f, paint)
            }
        }
    }

    private fun drawPaper(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int) {
        paint.strokeWidth = s * 0.105f
        when (button) {
            NavButton.BACK -> {
                for (offset in 0 until 2) {
                    val path = Path().apply {
                        moveTo(cx + s * 0.18f - offset * s * 0.13f, cy - s * 0.43f)
                        lineTo(cx - s * 0.24f - offset * s * 0.13f, cy)
                        lineTo(cx + s * 0.18f - offset * s * 0.13f, cy + s * 0.43f)
                    }
                    paint.color = if (offset == 0) tint else withAlpha(tint, 120)
                    canvas.drawPath(path, paint)
                }
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawCircle(cx + s * 0.48f, cy - s * 0.35f, s * 0.08f, paint)
            }
            NavButton.HOME -> {
                val roof = Path().apply {
                    moveTo(cx - s * 0.58f, cy - s * 0.04f)
                    lineTo(cx, cy - s * 0.54f)
                    lineTo(cx + s * 0.58f, cy - s * 0.04f)
                    moveTo(cx - s * 0.44f, cy + s * 0.02f)
                    lineTo(cx - s * 0.44f, cy + s * 0.48f)
                    lineTo(cx + s * 0.44f, cy + s * 0.48f)
                    lineTo(cx + s * 0.44f, cy + s * 0.02f)
                }
                canvas.drawPath(roof, paint)
                paint.color = detail
                canvas.drawLine(cx - s * 0.58f, cy + s * 0.30f, cx + s * 0.58f, cy + s * 0.30f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(cx + s * 0.22f, cy + s * 0.30f, s * 0.07f, paint)
            }
            NavButton.RECENTS -> {
                paint.strokeWidth = s * 0.10f
                canvas.drawLine(cx - s * 0.58f, cy - s * 0.34f, cx + s * 0.36f, cy - s * 0.34f, paint)
                canvas.drawLine(cx - s * 0.58f, cy, cx + s * 0.52f, cy, paint)
                paint.color = detail
                canvas.drawLine(cx - s * 0.58f, cy + s * 0.34f, cx + s * 0.08f, cy + s * 0.34f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(cx + s * 0.48f, cy + s * 0.35f, s * 0.075f, paint)
            }
        }
    }

    private fun drawNeonGrid(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int) {
        paint.strokeWidth = s * 0.095f
        when (button) {
            NavButton.BACK -> {
                canvas.drawLine(cx - s * 0.58f, cy - s * 0.58f, cx - s * 0.58f, cy - s * 0.12f, paint)
                canvas.drawLine(cx - s * 0.58f, cy - s * 0.58f, cx - s * 0.12f, cy - s * 0.58f, paint)
                val path = Path().apply {
                    moveTo(cx + s * 0.28f, cy - s * 0.34f)
                    lineTo(cx - s * 0.10f, cy + s * 0.04f)
                    lineTo(cx + s * 0.28f, cy + s * 0.42f)
                }
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawRect(cx + s * 0.36f, cy + s * 0.34f, cx + s * 0.60f, cy + s * 0.56f, paint)
            }
            NavButton.HOME -> {
                val gap = s * 0.08f
                val cell = s * 0.26f
                for (row in 0 until 3) {
                    for (col in 0 until 3) {
                        val left = cx + (col - 1) * (cell + gap) - cell / 2f
                        val top = cy + (row - 1) * (cell + gap) - cell / 2f
                        if (row == 1 && col == 1) {
                            paint.style = Paint.Style.FILL
                            paint.color = detail
                        } else {
                            paint.style = Paint.Style.STROKE
                            paint.color = tint
                        }
                        canvas.drawRect(left, top, left + cell, top + cell, paint)
                    }
                }
            }
            NavButton.RECENTS -> {
                val blocks = listOf(
                    RectF(cx - s * 0.58f, cy - s * 0.42f, cx - s * 0.18f, cy + s * 0.30f),
                    RectF(cx - s * 0.08f, cy - s * 0.58f, cx + s * 0.22f, cy + s * 0.14f),
                    RectF(cx + s * 0.32f, cy - s * 0.20f, cx + s * 0.58f, cy + s * 0.52f),
                )
                blocks.forEachIndexed { index, block ->
                    paint.style = Paint.Style.STROKE
                    paint.color = if (index == 2) detail else tint
                    canvas.drawRect(block, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = withAlpha(if (index == 2) detail else tint, 48)
                    canvas.drawRect(block, paint)
                }
            }
        }
    }

    private fun drawClay(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int) {
        paint.strokeWidth = s * 0.22f
        when (button) {
            NavButton.BACK -> {
                paint.color = withAlpha(detail, 55)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(cx + s * 0.35f, cy, s * 0.34f, paint)
                paint.style = Paint.Style.STROKE
                paint.color = tint
                val path = Path().apply {
                    moveTo(cx + s * 0.18f, cy - s * 0.46f)
                    lineTo(cx - s * 0.28f, cy)
                    lineTo(cx + s * 0.18f, cy + s * 0.46f)
                }
                canvas.drawPath(path, paint)
            }
            NavButton.HOME -> {
                paint.style = Paint.Style.FILL
                paint.color = tint
                val path = Path().apply {
                    moveTo(cx - s * 0.58f, cy + s * 0.04f)
                    lineTo(cx, cy - s * 0.52f)
                    lineTo(cx + s * 0.58f, cy + s * 0.04f)
                    lineTo(cx + s * 0.40f, cy + s * 0.52f)
                    lineTo(cx - s * 0.40f, cy + s * 0.52f)
                    close()
                }
                canvas.drawPath(path, paint)
                paint.color = detail
                canvas.drawCircle(cx, cy + s * 0.13f, s * 0.16f, paint)
                paint.color = withAlpha(Color.WHITE, 85)
                canvas.drawCircle(cx - s * 0.08f, cy + s * 0.06f, s * 0.055f, paint)
            }
            NavButton.RECENTS -> {
                paint.style = Paint.Style.FILL
                paint.color = tint
                canvas.drawRoundRect(RectF(cx - s * 0.58f, cy - s * 0.42f, cx - s * 0.12f, cy + s * 0.38f), s * 0.16f, s * 0.16f, paint)
                canvas.drawRoundRect(RectF(cx - s * 0.03f, cy - s * 0.50f, cx + s * 0.34f, cy + s * 0.50f), s * 0.16f, s * 0.16f, paint)
                paint.color = detail
                canvas.drawRoundRect(RectF(cx + s * 0.43f, cy - s * 0.23f, cx + s * 0.60f, cy + s * 0.23f), s * 0.09f, s * 0.09f, paint)
            }
        }
    }

    private fun drawFusion(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int, accentAlt: Int) {
        paint.strokeWidth = s * 0.13f
        when (button) {
            NavButton.BACK -> {
                paint.color = tint
                val left = Path().apply {
                    moveTo(cx + s * 0.22f, cy - s * 0.48f)
                    lineTo(cx - s * 0.24f, cy)
                    lineTo(cx + s * 0.22f, cy + s * 0.48f)
                }
                canvas.drawPath(left, paint)
                paint.color = withAlpha(accentAlt, 190)
                canvas.translate(s * 0.16f, 0f)
                canvas.drawPath(left, paint)
                canvas.translate(-s * 0.16f, 0f)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawCircle(cx + s * 0.48f, cy, s * 0.08f, paint)
            }
            NavButton.HOME -> {
                paint.color = tint
                canvas.drawArc(RectF(cx - s * 0.50f, cy - s * 0.50f, cx + s * 0.50f, cy + s * 0.50f), 90f, 180f, false, paint)
                paint.color = withAlpha(accentAlt, 190)
                canvas.drawArc(RectF(cx - s * 0.50f, cy - s * 0.50f, cx + s * 0.50f, cy + s * 0.50f), 270f, 180f, false, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                canvas.drawCircle(cx, cy, s * 0.14f, paint)
            }
            NavButton.RECENTS -> {
                for (index in 0 until 3) {
                    val x = cx - s * 0.54f + index * s * 0.40f
                    paint.color = tint
                    canvas.drawLine(x, cy - s * 0.40f, x, cy + s * 0.40f, paint)
                    paint.color = withAlpha(accentAlt, 200)
                    canvas.drawLine(x + s * 0.14f, cy - s * 0.20f, x + s * 0.14f, cy + s * 0.20f, paint)
                }
            }
        }
    }

    private fun drawSpark(canvas: Canvas, paint: Paint, button: NavButton, cx: Float, cy: Float, s: Float, tint: Int, detail: Int) {
        paint.strokeWidth = s * 0.10f
        when (button) {
            NavButton.BACK -> {
                val path = Path().apply {
                    moveTo(cx + s * 0.24f, cy - s * 0.46f)
                    lineTo(cx - s * 0.22f, cy)
                    lineTo(cx + s * 0.24f, cy + s * 0.46f)
                }
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.FILL
                paint.color = detail
                star(canvas, paint, cx - s * 0.42f, cy - s * 0.34f, s * 0.18f)
            }
            NavButton.HOME -> {
                paint.style = Paint.Style.FILL
                paint.color = tint
                star(canvas, paint, cx, cy - s * 0.04f, s * 0.58f)
                paint.color = detail
                canvas.drawCircle(cx, cy, s * 0.12f, paint)
            }
            NavButton.RECENTS -> {
                for (index in 0 until 3) {
                    val x = cx + (index - 1) * s * 0.42f
                    paint.color = if (index == 1) detail else tint
                    star(canvas, paint, x, cy, s * (if (index == 1) 0.34f else 0.26f))
                }
            }
        }
    }

    private fun star(canvas: Canvas, paint: Paint, cx: Float, cy: Float, radius: Float) {
        val path = Path()
        val inner = radius * 0.28f
        for (index in 0 until 8) {
            val angle = Math.toRadians((index * 45 - 90).toDouble())
            val r = if (index % 2 == 0) radius else inner
            val x = cx + (Math.cos(angle) * r).toFloat()
            val y = cy + (Math.sin(angle) * r).toFloat()
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        canvas.drawPath(path, paint)
    }
}

/** The live navigation window. It covers the real bar and forwards real system actions. */
class NavBarView(context: Context) : View(context) {

    var style: SystemUiStyle? = null
        set(value) {
            field = value
            invalidate()
        }
    var onBack: (() -> Unit)? = null
    var onHome: (() -> Unit)? = null
    var onHomeLongPress: (() -> Unit)? = null
    var onHomeDoubleTap: (() -> Unit)? = null
    var onRecents: (() -> Unit)? = null
    var onRecentsLongPress: (() -> Unit)? = null

    private var pressed = -1
    private var longPressFired = false
    private var homeDoubleCandidate = false
    private var lastHomeUp = 0L
    private var downAt = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    // A little more forgiving than the platform default. The first Home press is held back by
    // this amount so a second press can cancel it; 350 ms catches deliberate double-taps without
    // making a single Home press feel unresponsive.
    private val doubleTapTimeout = maxOf(ViewConfiguration.getDoubleTapTimeout().toLong(), 350L)
    private var longPress: Runnable? = null
    private var homeTap: Runnable? = null

    init {
        isClickable = true
        contentDescription =
            "Navigation bar: Back, Home, Recents. Hold Home for Sam, double-tap Home for apps."
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val style = style ?: return
        val spec = style.spec
        val width = width.toFloat()
        val height = height.toFloat()
        // The live window sits over Android's real navigation bar. Paint an opaque base first so
        // its stock icons cannot ghost through a translucent theme surface; the themed layer's
        // own opacity still tints against that base.
        canvas.drawRect(
            0f,
            0f,
            width,
            height,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(style.background, 248) },
        )
        NavBarArt.drawChrome(
            canvas,
            RectF(0f, 0f, width, height),
            spec.navStyle,
            style.mode.palette.card.toInt(),
            spec.navOpacity,
            style.accent,
            style.accentAlt,
            style.text,
            style.cardRadius.toFloat(),
            spec.navGlow,
        )
        val tint = when (spec.navTint) {
            "accent" -> style.accent
            "accentAlt" -> style.accentAlt
            else -> style.text
        }
        val iconSize = min(width / 3f * 0.44f, height * 0.46f)
        val centers = floatArrayOf(width / 6f, width / 2f, width * 5f / 6f)
        for (index in 0 until 3) {
            if (pressed == index) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = withAlpha(style.accent, 28)
                }
                canvas.drawCircle(centers[index], height / 2f, iconSize * 0.78f, paint)
            }
            NavBarArt.drawIcon(
                canvas,
                spec.navStyle,
                NavButton.entries[index],
                centers[index],
                height / 2f,
                iconSize,
                tint,
                style.accent,
                style.accentAlt,
                spec.navGlow,
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPendingLongPress()
                pressed = indexAt(event.x)
                longPressFired = false
                homeDoubleCandidate = false
                downAt = event.eventTime

                if (pressed == HOME_INDEX) {
                    val now = SystemClock.uptimeMillis()
                    if (homeTap != null && now - lastHomeUp <= doubleTapTimeout) {
                        // This touch is either the second half of a double tap or the start of
                        // a hold. Either way the first tap must not also fire while the finger
                        // is still down.
                        homeDoubleCandidate = true
                        cancelHomeTap()
                    }
                }

                if (pressed == HOME_INDEX || pressed == RECENTS_INDEX) {
                    val index = pressed
                    val runnable = Runnable {
                        if (pressed != index || longPressFired) return@Runnable
                        longPressFired = true
                        // The long press supersedes the single-tap action. Cancelling here as well
                        // as on UP closes the race where the delayed Home action fires while the
                        // finger is still down.
                        cancelHomeTap()
                        lastHomeUp = 0L
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        when (NavButton.entries[index]) {
                            NavButton.HOME -> onHomeLongPress?.invoke()
                            NavButton.RECENTS -> onRecentsLongPress?.invoke()
                            NavButton.BACK -> Unit
                        }
                    }
                    longPress = runnable
                    handler.postDelayed(runnable, longPressTimeout)
                }

                if (style?.spec?.haptic != false) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val next = indexAt(event.x)
                if (next != pressed) {
                    if (!longPressFired) cancelPendingLongPress()
                    pressed = next
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                cancelPendingLongPress()
                val action = pressed
                val sameButton = action >= 0 && action == indexAt(event.x)
                pressed = -1
                invalidate()
                if (!sameButton) return true

                if (longPressFired) {
                    longPressFired = false
                    return true
                }

                // If the handler was late or a frame was dropped, a hold must still count as a
                // long press rather than falling through to Home/Recents. This is the path that
                // made a long Home press sometimes behave like a normal Home tap.
                if ((action == HOME_INDEX || action == RECENTS_INDEX) &&
                    event.eventTime - downAt >= longPressTimeout
                ) {
                    longPressFired = true
                    cancelHomeTap()
                    lastHomeUp = 0L
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    if (action == HOME_INDEX) onHomeLongPress?.invoke() else onRecentsLongPress?.invoke()
                    return true
                }

                performClick()
                when (NavButton.entries[action]) {
                    NavButton.BACK -> onBack?.invoke()
                    NavButton.HOME -> {
                        if (homeDoubleCandidate) {
                            homeDoubleCandidate = false
                            lastHomeUp = 0L
                            onHomeDoubleTap?.invoke()
                        } else {
                            lastHomeUp = SystemClock.uptimeMillis()
                            cancelHomeTap()
                            val runnable = Runnable {
                                homeTap = null
                                lastHomeUp = 0L
                                onHome?.invoke()
                            }
                            homeTap = runnable
                            handler.postDelayed(runnable, doubleTapTimeout)
                        }
                    }
                    NavButton.RECENTS -> onRecents?.invoke()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPendingLongPress()
                longPressFired = false
                homeDoubleCandidate = false
                pressed = -1
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun cancelPendingLongPress() {
        longPress?.let { handler.removeCallbacks(it) }
        longPress = null
    }

    private fun cancelHomeTap() {
        homeTap?.let { handler.removeCallbacks(it) }
        homeTap = null
    }

    override fun onDetachedFromWindow() {
        cancelPendingLongPress()
        cancelHomeTap()
        super.onDetachedFromWindow()
    }

    private fun indexAt(x: Float): Int =
        (x / (width.coerceAtLeast(1).toFloat() / 3f)).toInt().coerceIn(0, 2)

    private companion object {
        const val HOME_INDEX = 1
        const val RECENTS_INDEX = 2
    }
}

/**
 * A draggable-free miniature of the bar for the theme editor. It uses the same renderer as the
 * overlay so what the user tunes is exactly what the shell will show.
 */
class NavBarPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var mode: ThemeModeSpec? = null
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val mode = mode ?: return
        val spec = mode.systemUi
        val palette = mode.palette
        val width = width.toFloat()
        val height = height.toFloat()
        NavBarArt.drawChrome(
            canvas,
            RectF(0f, 0f, width, height),
            spec.navStyle,
            palette.card.toInt(),
            spec.navOpacity,
            palette.accent.toInt(),
            palette.accentAlt.toInt(),
            palette.text.toInt(),
            mode.shape.card.toFloat(),
            spec.navGlow,
        )
        val tint = when (spec.navTint) {
            "accent" -> palette.accent.toInt()
            "accentAlt" -> palette.accentAlt.toInt()
            else -> palette.text.toInt()
        }
        val iconSize = min(width / 3f * 0.44f, height * 0.46f)
        val centers = floatArrayOf(width / 6f, width / 2f, width * 5f / 6f)
        for (index in 0 until 3) {
            NavBarArt.drawIcon(
                canvas,
                spec.navStyle,
                NavButton.entries[index],
                centers[index],
                height / 2f,
                iconSize,
                tint,
                palette.accent.toInt(),
                palette.accentAlt.toInt(),
                spec.navGlow,
            )
        }
    }
}
