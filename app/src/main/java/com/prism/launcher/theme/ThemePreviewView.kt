package com.prism.launcher.theme

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.prism.launcher.systemui.NavBarArt
import com.prism.launcher.systemui.NavButton

/**
 * A miniature of a real Prism screen drawn from [theme].
 *
 * ## Why this is drawn rather than screenshotted
 *
 * A screenshot of the current settings page would show the CURRENT theme, not the one on the card,
 * and taking one per card would need a hidden window and a frame of waiting per theme. Drawing the
 * same scenes with the candidate's palette, type, radius and density is immediate, works while the
 * card is in a list, and stays legible at thumbnail size.
 *
 * The scenes are the shapes of the real screens: the launcher grid and dock, grouped settings
 * rows, the message list, the browser's chrome, the system surfaces, and the themed navigation
 * bar. Each card rotates through them so a user sees more than one surface before choosing.
 */
class ThemePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var theme: PrismThemeSpec? = null
        set(value) { field = value; invalidate() }

    var dark: Boolean = false
        set(value) { field = value; invalidate() }

    var scene: Int = 0
        set(value) { field = value; invalidate() }

    /** Restricts this preview to one layout recipe, for the fan carousel. */
    var layoutName: String? = null
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()

    private val designWidth = 200f
    private val designHeight = 260f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val spec = theme ?: return
        val mode = if (dark) spec.dark else spec.light
        val palette = mode.palette
        val width = width.toFloat()
        val height = height.toFloat()
        if (width <= 0f || height <= 0f) return

        canvas.save()
        canvas.scale(width / designWidth, height / designHeight)
        path.reset()
        path.addRoundRect(
            RectF(0f, 0f, designWidth, designHeight),
            mode.shape.card.coerceAtLeast(2).toFloat(),
            mode.shape.card.coerceAtLeast(2).toFloat(),
            Path.Direction.CW,
        )
        canvas.clipPath(path)
        canvas.drawColor(palette.background.toInt())

        configure(mode, palette, height = designHeight)
        when {
            layoutName != null -> drawLayout(canvas, layoutName!!, mode)
            scene % 6 == 0 -> drawLauncher(canvas, mode)
            scene % 6 == 1 -> drawSettings(canvas, mode)
            scene % 6 == 2 -> drawMessages(canvas, mode)
            scene % 6 == 3 -> drawBrowser(canvas, mode)
            scene % 6 == 4 -> drawSystemUi(canvas, mode)
            else -> drawNavigation(canvas, mode)
        }

        // A hairline frame keeps a light theme from disappearing into a white list background.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = palette.divider.toInt()
        canvas.drawRoundRect(
            RectF(0.5f, 0.5f, designWidth - 0.5f, designHeight - 0.5f),
            mode.shape.card.toFloat(),
            mode.shape.card.toFloat(),
            paint,
        )
        paint.style = Paint.Style.FILL
        canvas.restore()
    }

    private fun configure(mode: ThemeModeSpec, palette: ThemePalette, height: Float) {
        text.typeface = typeface(mode.typography.family)
        text.isFakeBoldText = false
        text.letterSpacing = mode.typography.letterSpacing
        paint.color = palette.card.toInt()
        paint.style = Paint.Style.FILL
        text.color = palette.text.toInt()
        paint.strokeWidth = mode.shape.border.toFloat() * 1.5f
    }

    private fun drawLauncher(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        label(canvas, "Prism", 14f, 27f, 16f, palette.text, bold = true)
        text.textSize = 7f
        text.color = palette.muted.toInt()
        canvas.drawText("12:40", 164f, 16f, text)

        val columns = if (mode.shape.card <= 2) 3 else 4
        val tileWidth = if (columns == 3) 54f else 36f
        val gap = 9f
        val startX = 14f
        val startY = 42f
        val labels = listOf("Phone", "Messages", "Browser", "Files", "Settings", "Camera", "Themes", "Maps")
        val colors = listOf(palette.accent, palette.accentAlt, palette.accent, palette.muted,
            palette.faint, palette.accentAlt, palette.accent, palette.muted)
        for (index in 0 until 8) {
            val column = index % columns
            val row = index / columns
            val x = startX + column * (tileWidth + gap)
            val y = startY + row * (tileWidth + 12f)
            paint.color = colors[index % colors.size].toInt()
            if (mode.shape.card <= 2) {
                canvas.drawRect(x, y, x + tileWidth, y + tileWidth * 0.62f, paint)
            } else {
                rect.set(x, y, x + tileWidth, y + tileWidth)
                canvas.drawRoundRect(rect, mode.shape.card / 2.2f, mode.shape.card / 2.2f, paint)
            }
            label(
                canvas,
                labels[index],
                x + tileWidth / 2f,
                y + tileWidth + 7f,
                6f,
                palette.muted,
                center = true,
            )
        }

        val dockY = 218f
        rect.set(12f, dockY, 188f, dockY + 31f)
        paint.color = palette.card.toInt()
        canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
        for (index in 0 until 4) {
            val x = 32f + index * 46f
            paint.color = colors[index % colors.size].toInt()
            canvas.drawCircle(x, dockY + 15f, 9f, paint)
        }
    }

    private fun drawSettings(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        label(canvas, "Settings", 14f, 28f, 17f, palette.text, bold = true)
        text.textSize = 7f
        text.color = palette.muted.toInt()
        canvas.drawText("Personalize Prism", 14f, 39f, text)

        val rows = listOf(
            "Themes" to "xOS · built in",
            "Display" to "Brightness, refresh rate",
            "Privacy" to "Blocklist and DNS",
            "Storage" to "42.6 GB free",
        )
        var y = 50f
        for ((index, pair) in rows.withIndex()) {
            if (index == 0 || index == 3) {
                val cardTop = y
                val cardHeight = if (index == 0) 62f else 44f
                rect.set(11f, cardTop, 189f, cardTop + cardHeight)
                paint.color = palette.card.toInt()
                canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
                if (mode.shape.border > 0) {
                    paint.style = Paint.Style.STROKE
                    paint.color = palette.divider.toInt()
                    canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
                    paint.style = Paint.Style.FILL
                }
                y += 8f
            }
            paint.color = palette.accent.toInt()
            canvas.drawCircle(22f, y + 8f, 5f, paint)
            label(canvas, pair.first, 33f, y + 12f, 9f, palette.text, bold = true)
            text.textSize = 6.5f
            text.color = palette.muted.toInt()
            canvas.drawText(pair.second, 33f, y + 21f, text)
            y += if (index == 0) 23f else 21f
            if (index < 2) {
                paint.color = palette.divider.toInt()
                canvas.drawRect(33f, y - 6f, 180f, y - 5f, paint)
            }
        }

        label(canvas, "SYSTEM", 14f, 196f, 7f, palette.faint, bold = true)
        rect.set(11f, 202f, 189f, 238f)
        paint.color = palette.card.toInt()
        canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
        label(canvas, "About Prism", 24f, 214f, 8f, palette.text)
        label(canvas, "Version 1.0", 24f, 224f, 6.5f, palette.muted)
    }

    private fun drawMessages(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        label(canvas, "Messages", 14f, 29f, 18f, palette.text, bold = true)
        rect.set(13f, 38f, 187f, 52f)
        paint.color = palette.raised.toInt()
        canvas.drawRoundRect(rect, mode.shape.field.toFloat(), mode.shape.field.toFloat(), paint)
        label(canvas, "Search", 20f, 47f, 7f, palette.faint)

        val names = listOf("Sam" to "How can I help you?", "Nora" to "red", "Aether" to "Opening training…")
        var y = 62f
        for ((index, pair) in names.withIndex()) {
            paint.color = if (index == 1) palette.accentAlt.toInt() else palette.accent.toInt()
            canvas.drawCircle(22f, y + 12f, 11f, paint)
            label(canvas, pair.first.take(1), 22f, y + 16f, 10f, palette.onAccent, center = true, bold = true)
            label(canvas, pair.first, 39f, y + 10f, 9f, palette.text, bold = true)
            label(canvas, pair.second, 39f, y + 22f, 7f, palette.muted)
            paint.color = palette.divider.toInt()
            canvas.drawRect(39f, y + 34f, 186f, y + 35f, paint)
            y += 44f
        }
        rect.set(13f, 204f, 187f, 248f)
        paint.color = palette.card.toInt()
        canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
        label(canvas, "New conversation", 22f, 220f, 8f, palette.text, bold = true)
        label(canvas, "Talk to Sam, Nora or Aether", 22f, 231f, 6.5f, palette.muted)
    }

    /**
     * The theme's system surfaces in one miniature: notification cards, the quick-control sheet
     * and the volume surface. Every built-in and user theme has its own composition here, which
     * is what makes the gallery tell the truth about what kiosk mode will look like.
     */
    private fun drawSystemUi(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        val ui = mode.systemUi
        val wide = LinearGradient(
            0f, 0f, designWidth, designHeight,
            palette.background.toInt(),
            mix(palette.accentAlt, palette.background, 0.62f),
            Shader.TileMode.CLAMP,
        )
        paint.shader = wide
        canvas.drawRect(0f, 0f, designWidth, designHeight, paint)
        paint.shader = null

        // A suggestion of the wallpaper, not a bitmap: the miniature is drawn in every card and
        // must stay cheap.
        paint.color = alpha(palette.accent, 48)
        canvas.drawCircle(168f, 42f, 52f, paint)
        paint.color = alpha(palette.accentAlt, 38)
        canvas.drawCircle(32f, 214f, 68f, paint)

        text.textSize = 7f
        text.color = palette.text.toInt()
        canvas.drawText("9:41", 13f, 17f, text)
        text.textSize = 6f
        text.color = palette.muted.toInt()
        canvas.drawText("●  ●  ▮", 158f, 17f, text)

        val glass = ui.shadeStyle == "glass"
        val square = ui.shadeStyle in setOf("tiles", "terminal", "grid")
        val radius = when {
            ui.corner > 0 -> ui.corner.toFloat()
            square -> 2f
            else -> mode.shape.card.toFloat()
        }
        val cardColor = alpha(palette.card, (ui.surfaceOpacity.coerceIn(30, 100) * 255 / 100))
        var y = if (glass) 32f else 28f
        if (glass) {
            label(canvas, "9:41", 13f, 44f, 19f, palette.text, bold = true)
            label(canvas, "Wednesday, 9 November", 13f, 54f, 6f, palette.muted)
            y = 62f
        } else {
            label(
                canvas,
                if (ui.shadeStyle == "terminal") "NOTIFICATIONS //" else "NOTIFICATIONS",
                13f,
                27f,
                8f,
                palette.text,
                bold = true,
            )
        }
        val cards = listOf("Sam" to "The build is ready.", "Threads" to "New replies to your post")
        cards.forEachIndexed { index, pair ->
            rect.set(12f, y, 188f, y + 28f)
            paint.color = if (index == 0) cardColor else alpha(palette.card, 185)
            if (square) canvas.drawRect(rect, paint) else canvas.drawRoundRect(rect, radius, radius, paint)
            if (ui.shadeStyle == "grid") {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f
                paint.color = alpha(palette.accent, 170)
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.style = Paint.Style.FILL
            }
            paint.color = if (index == 0) palette.accent.toInt() else palette.accentAlt.toInt()
            canvas.drawCircle(24f, y + 14f, 7f, paint)
            label(canvas, pair.first, 36f, y + 11f, 7f, palette.text, bold = true)
            label(canvas, pair.second, 36f, y + 21f, 6f, palette.muted)
            y += 33f
        }

        // The quick-control sheet.
        val sheetTop = 157f
        rect.set(7f, sheetTop, 193f, 254f)
        paint.color = alpha(palette.card, if (ui.quickStyle == "glass") 218 else 247)
        canvas.drawRoundRect(rect, if (ui.quickStyle in setOf("tiles", "terminal", "grid")) 3f else 15f, if (ui.quickStyle in setOf("tiles", "terminal", "grid")) 3f else 15f, paint)
        label(
            canvas,
            if (ui.quickStyle == "terminal") "CONTROL /" else "Controls",
            17f,
            sheetTop + 14f,
            9f,
            palette.text,
            bold = true,
        )
        label(canvas, "9:41", 181f, sheetTop + 13f, 6f, palette.muted, center = true)
        val quickSquare = ui.quickStyle in setOf("tiles", "terminal", "grid")
        for (index in 0 until 4) {
            val x = 26f + index * 34f
            val cy = sheetTop + 35f
            paint.color = if (index == 0) palette.accent.toInt() else alpha(palette.text, 34)
            if (quickSquare) {
                rect.set(x - 9f, cy - 9f, x + 9f, cy + 9f)
                canvas.drawRoundRect(rect, 3f, 3f, paint)
            } else {
                canvas.drawCircle(x, cy, 9f, paint)
            }
            if (ui.quickStyle == "grid") {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f
                paint.color = alpha(palette.accent, 170)
                canvas.drawCircle(x, cy, 10f, paint)
                paint.style = Paint.Style.FILL
            }
        }
        // Two vertical level sliders, the control-centre signature.
        for (index in 0 until 2) {
            val x = 150f + index * 21f
            rect.set(x, sheetTop + 24f, x + 12f, sheetTop + 72f)
            paint.color = alpha(palette.text, 28)
            canvas.drawRoundRect(rect, 6f, 6f, paint)
            rect.set(x, sheetTop + 48f + index * 5f, x + 12f, sheetTop + 72f)
            paint.color = if (index == 0) palette.accent.toInt() else palette.accentAlt.toInt()
            canvas.drawRoundRect(rect, 6f, 6f, paint)
        }

        // Volume HUD, on the side named by the theme.
        val volumeOnRight = ui.volumeSide == "end"
        when (ui.volumeStyle) {
            "bar" -> {
                val left = if (volumeOnRight) 102f else 12f
                rect.set(left, 120f, left + 72f, 137f)
                paint.color = alpha(palette.card, 238)
                canvas.drawRoundRect(rect, 8f, 8f, paint)
                paint.color = palette.accent.toInt()
                canvas.drawRoundRect(RectF(left + 7f, 126f, left + 45f, 131f), 3f, 3f, paint)
                label(canvas, "VOL", left + 52f, 131f, 5.5f, palette.text, bold = true)
            }
            "terminal" -> {
                val left = if (volumeOnRight) 148f else 10f
                rect.set(left, 108f, left + 44f, 151f)
                paint.color = alpha(palette.background, 250)
                canvas.drawRect(rect, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f
                paint.color = alpha(palette.accent, 190)
                canvas.drawRect(rect, paint)
                paint.style = Paint.Style.FILL
                label(canvas, "VOL", left + 5f, 120f, 5f, palette.accent, bold = true)
                for (i in 0 until 5) {
                    paint.color = if (i < 3) palette.accent.toInt() else alpha(palette.text, 26)
                    canvas.drawRect(left + 5f, 126f + i * 4f, left + 39f, 128f + i * 4f, paint)
                }
            }
            "segment" -> {
                val left = if (volumeOnRight) 152f else 12f
                rect.set(left, 100f, left + 38f, 158f)
                paint.color = alpha(palette.card, 245)
                canvas.drawRoundRect(rect, 8f, 8f, paint)
                for (i in 0 until 6) {
                    paint.color = if (i < 4) palette.accent.toInt() else alpha(palette.text, 26)
                    canvas.drawRect(left + 12f, 110f + i * 7f, left + 26f, 115f + i * 7f, paint)
                }
            }
            "ios" -> {
                val left = if (volumeOnRight) 158f else 10f
                rect.set(left, 100f, left + 32f, 168f)
                paint.color = alpha(palette.text, 48)
                canvas.drawRoundRect(rect, 16f, 16f, paint)
                rect.set(left + 12f, 130f, left + 20f, 157f)
                paint.color = 0xF2FFFFFF.toInt()
                canvas.drawRoundRect(rect, 4f, 4f, paint)
                paint.color = 0xE6FFFFFF.toInt()
                canvas.drawCircle(left + 16f, 161f, 2.5f, paint)
            }
            else -> {
                val left = if (volumeOnRight) 158f else 10f
                rect.set(left, 104f, left + 32f, 168f)
                paint.color = alpha(palette.card, 244)
                canvas.drawRoundRect(rect, 16f, 16f, paint)
                rect.set(left + 11f, 126f, left + 21f, 156f)
                paint.color = palette.accent.toInt()
                canvas.drawRoundRect(rect, 5f, 5f, paint)
                label(canvas, "VOL", left + 16f, 163f, 5f, palette.text, center = true, bold = true)
            }
        }
    }

    /**
     * The theme's navigation bar on its own. The bar is the surface every app sees, so the card
     * gives it a full scene rather than hiding it behind a notification sheet.
     */
    private fun drawNavigation(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        val ui = mode.systemUi
        drawSurfaceBackground(canvas, mode)

        label(canvas, "Navigation", 14f, 30f, 16f, palette.text, bold = true)
        label(canvas, "Back · Home · Recents", 14f, 42f, 7f, palette.muted)

        // A suggestion of an app underneath, so the bar reads as a system surface rather than a
        // detached control strip.
        val columnWidth = 42f
        for (row in 0 until 2) {
            for (column in 0 until 4) {
                val left = 16f + column * 45f
                val top = 60f + row * 50f
                rect.set(left, top, left + columnWidth, top + 34f)
                paint.color = alpha(palette.card, if (row == 0) 220 else 165)
                canvas.drawRoundRect(rect, mode.shape.card / 1.8f, mode.shape.card / 1.8f, paint)
                paint.color = if ((row + column) % 2 == 0) palette.accent.toInt() else palette.accentAlt.toInt()
                canvas.drawCircle(left + 12f, top + 12f, 6f, paint)
                text.textSize = 5.5f
                text.color = palette.muted.toInt()
                canvas.drawText(if (row == 0) "Today" else "Prism", left + 6f, top + 28f, text)
            }
        }

        val barTop = 198f
        val bar = RectF(8f, barTop, 192f, 250f)
        NavBarArt.drawChrome(
            canvas,
            bar,
            ui.navStyle,
            palette.card.toInt(),
            ui.navOpacity,
            palette.accent.toInt(),
            palette.accentAlt.toInt(),
            palette.text.toInt(),
            mode.shape.card.toFloat(),
            ui.navGlow,
        )
        val tint = when (ui.navTint) {
            "accent" -> palette.accent.toInt()
            "accentAlt" -> palette.accentAlt.toInt()
            else -> palette.text.toInt()
        }
        val centers = floatArrayOf(38f, 100f, 162f)
        for (index in 0 until 3) {
            NavBarArt.drawIcon(
                canvas,
                ui.navStyle,
                NavButton.entries[index],
                centers[index],
                bar.centerY(),
                20f,
                tint,
                palette.accent.toInt(),
                palette.accentAlt.toInt(),
                ui.navGlow,
            )
        }
        label(canvas, ui.navStyle.uppercase(), 14f, 190f, 6f, palette.faint, bold = true)
    }

    private fun drawSurfaceBackground(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        val wide = LinearGradient(
            0f, 0f, designWidth, designHeight,
            palette.background.toInt(),
            mix(palette.accentAlt, palette.background, 0.62f),
            Shader.TileMode.CLAMP,
        )
        paint.shader = wide
        canvas.drawRect(0f, 0f, designWidth, designHeight, paint)
        paint.shader = null
        paint.color = alpha(palette.accent, 48)
        canvas.drawCircle(168f, 42f, 52f, paint)
        paint.color = alpha(palette.accentAlt, 38)
        canvas.drawCircle(32f, 214f, 68f, paint)
        text.textSize = 7f
        text.color = palette.text.toInt()
        canvas.drawText("9:41", 13f, 17f, text)
        text.textSize = 6f
        text.color = palette.muted.toInt()
        canvas.drawText("●  ●  ▮", 158f, 17f, text)
    }

    /** The shade on its own, so the fan can show the surface without the quick sheet. */
    private fun drawShadeSurface(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        val ui = mode.systemUi
        drawSurfaceBackground(canvas, mode)
        val glass = ui.shadeStyle == "glass"
        val square = ui.shadeStyle in setOf("tiles", "terminal", "grid")
        val radius = when {
            ui.corner > 0 -> ui.corner.toFloat()
            square -> 2f
            else -> mode.shape.card.toFloat()
        }
        val cardColor = alpha(palette.card, ui.surfaceOpacity.coerceIn(30, 100) * 255 / 100)
        val y = if (glass) {
            label(canvas, "9:41", 13f, 46f, 21f, palette.text, bold = true)
            label(canvas, "Wednesday, 9 November", 13f, 56f, 6.5f, palette.muted)
            66f
        } else {
            label(
                canvas,
                when (ui.shadeStyle) {
                    "terminal" -> "NOTIFICATIONS //"
                    "grid" -> "SYSTEM / NOTICES"
                    "tiles" -> "NOTIFICATIONS"
                    "cards" -> "Today"
                    else -> "Notifications"
                },
                13f,
                30f,
                10f,
                palette.text,
                bold = true,
            )
            40f
        }
        val cards = listOf(
            Triple("Sam", "The build is ready.", palette.accent),
            Triple("Threads", "New replies to your post", palette.accentAlt),
            Triple("Calendar", "Design review at 14:30", palette.accent),
        )
        cards.forEachIndexed { index, (app, detail, dot) ->
            val top = y + index * 34f
            rect.set(12f, top, 188f, top + 28f)
            paint.color = if (index == 0) cardColor else alpha(palette.card, 190)
            if (square) canvas.drawRect(rect, paint) else canvas.drawRoundRect(rect, radius, radius, paint)
            if (ui.shadeStyle == "grid" || ui.shadeStyle == "paper") {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f
                paint.color = alpha(palette.accent, if (ui.shadeStyle == "paper") 90 else 170)
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.style = Paint.Style.FILL
            }
            paint.color = dot.toInt()
            canvas.drawCircle(24f, top + 14f, 7f, paint)
            label(canvas, app, 36f, top + 11f, 7f, palette.text, bold = true)
            label(canvas, detail, 36f, top + 21f, 6f, palette.muted)
        }
        label(
            canvas,
            "SHADE · " + ui.shadeEdge.uppercase(),
            100f,
            251f,
            5.5f,
            palette.faint,
            center = true,
            bold = true,
        )
    }

    /** The quick-control sheet on its own. */
    private fun drawQuickSurface(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        val ui = mode.systemUi
        drawSurfaceBackground(canvas, mode)
        val radius = when {
            ui.corner > 0 -> ui.corner.toFloat()
            ui.quickStyle in setOf("tiles", "terminal", "grid") -> 3f
            else -> 16f
        }
        rect.set(7f, 34f, 193f, 252f)
        paint.color = alpha(palette.card, if (ui.quickStyle == "glass") 220 else 247)
        canvas.drawRoundRect(rect, radius, radius, paint)
        if (ui.quickStyle == "grid") {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = alpha(palette.accent, 170)
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.style = Paint.Style.FILL
        }

        label(
            canvas,
            if (ui.quickStyle == "terminal") "CONTROL /" else "Controls",
            17f,
            49f,
            10f,
            palette.text,
            bold = true,
        )
        label(canvas, "Done", 181f, 48f, 6f, palette.accent, center = true)

        val columns = ui.quickColumns.coerceIn(3, 5)
        val gap = 176f / columns
        for (index in 0 until columns) {
            val cx = 18f + gap * (index + 0.5f)
            val cy = 76f
            paint.color = if (index == 0) palette.accent.toInt() else alpha(palette.text, 34)
            when (ui.quickStyle) {
                "circles" -> canvas.drawCircle(cx, cy, 11f, paint)
                "tiles", "terminal", "grid" -> {
                    rect.set(cx - 11f, cy - 11f, cx + 11f, cy + 11f)
                    canvas.drawRoundRect(rect, 3f, 3f, paint)
                }
                "clay" -> {
                    rect.set(cx - 12f, cy - 12f, cx + 12f, cy + 12f)
                    canvas.drawRoundRect(rect, 9f, 9f, paint)
                }
                else -> {
                    rect.set(cx - 11f, cy - 11f, cx + 11f, cy + 11f)
                    canvas.drawRoundRect(rect, 8f, 8f, paint)
                }
            }
            label(
                canvas,
                listOf("Wi-Fi", "Bluetooth", "Focus", "Torch", "More")[index],
                cx,
                cy + 19f,
                5f,
                palette.muted,
                center = true,
            )
        }

        label(canvas, "LEVELS", 18f, 117f, 6f, palette.faint, bold = true)
        for (index in 0 until 2) {
            val top = 126f + index * 28f
            rect.set(18f, top, 154f, top + 10f)
            paint.color = alpha(palette.text, 26)
            canvas.drawRoundRect(rect, 5f, 5f, paint)
            rect.set(18f, top, 18f + 92f, top + 10f)
            paint.color = if (index == 0) palette.accent.toInt() else palette.accentAlt.toInt()
            canvas.drawRoundRect(rect, 5f, 5f, paint)
            label(canvas, if (index == 0) "Volume" else "Brightness", 162f, top + 8f, 5.5f, palette.muted)
        }

        label(canvas, "SHORTCUTS", 18f, 188f, 6f, palette.faint, bold = true)
        for (index in 0 until 4) {
            val left = 18f + index * 44f
            rect.set(left, 196f, left + 34f, 224f)
            paint.color = alpha(palette.text, 24)
            if (ui.quickStyle in setOf("tiles", "terminal", "grid")) {
                canvas.drawRoundRect(rect, 3f, 3f, paint)
            } else {
                canvas.drawRoundRect(rect, 8f, 8f, paint)
            }
            label(canvas, listOf("☀", "↻", "▣", "◉")[index], left + 17f, 214f, 9f, palette.text, center = true)
        }
        label(
            canvas,
            "QUICK · " + ui.quickEdge.uppercase(),
            100f,
            247f,
            5.5f,
            palette.faint,
            center = true,
            bold = true,
        )
    }

    /** The volume HUD on its own, including the theme's chosen side. */
    private fun drawVolumeSurface(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        val ui = mode.systemUi
        drawSurfaceBackground(canvas, mode)
        val cx = if (ui.volumeSide == "end") 130f else 70f
        label(canvas, "Volume", 100f, 42f, 16f, palette.text, center = true, bold = true)
        label(canvas, "MEDIA", 100f, 53f, 6f, palette.muted, center = true)
        when (ui.volumeStyle) {
            "bar" -> {
                rect.set(cx - 48f, 105f, cx + 48f, 137f)
                paint.color = alpha(palette.card, 245)
                canvas.drawRoundRect(rect, 10f, 10f, paint)
                rect.set(cx - 38f, 116f, cx + 38f, 126f)
                paint.color = alpha(palette.text, 28)
                canvas.drawRoundRect(rect, 5f, 5f, paint)
                rect.set(cx - 38f, 116f, cx + 10f, 126f)
                paint.color = palette.accent.toInt()
                canvas.drawRoundRect(rect, 5f, 5f, paint)
                label(canvas, "70%", cx, 155f, 9f, palette.text, center = true, bold = true)
            }
            "terminal" -> {
                rect.set(cx - 32f, 78f, cx + 32f, 195f)
                paint.color = alpha(palette.background, 250)
                canvas.drawRect(rect, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f
                paint.color = alpha(palette.accent, 190)
                canvas.drawRect(rect, paint)
                paint.style = Paint.Style.FILL
                label(canvas, "VOL //", cx - 25f, 92f, 6f, palette.accent, bold = true)
                for (index in 0 until 8) {
                    paint.color = if (index < 5) palette.accent.toInt() else alpha(palette.text, 26)
                    canvas.drawRect(cx - 25f, 102f + index * 9f, cx + 25f, 107f + index * 9f, paint)
                }
                label(canvas, "70", cx, 190f, 6f, palette.muted, center = true)
            }
            "segment" -> {
                rect.set(cx - 24f, 72f, cx + 24f, 196f)
                paint.color = alpha(palette.card, 245)
                canvas.drawRoundRect(rect, 10f, 10f, paint)
                for (index in 0 until 8) {
                    paint.color = if (index < 5) palette.accent.toInt() else alpha(palette.text, 26)
                    canvas.drawRect(cx - 13f, 84f + index * 12f, cx + 13f, 91f + index * 12f, paint)
                }
                label(canvas, "70", cx, 188f, 6f, palette.muted, center = true)
            }
            "ios" -> {
                rect.set(cx - 18f, 70f, cx + 18f, 196f)
                paint.color = alpha(palette.text, 48)
                canvas.drawRoundRect(rect, 18f, 18f, paint)
                rect.set(cx - 8f, 90f, cx + 8f, 168f)
                paint.color = 0xF2FFFFFF.toInt()
                canvas.drawRoundRect(rect, 8f, 8f, paint)
                paint.color = 0xE6FFFFFF.toInt()
                canvas.drawCircle(cx, 181f, 3f, paint)
                label(canvas, "70", cx, 207f, 6f, palette.muted, center = true)
            }
            "chunky" -> {
                rect.set(cx - 30f, 78f, cx + 30f, 195f)
                paint.color = alpha(palette.card, 248)
                canvas.drawRoundRect(rect, 24f, 24f, paint)
                rect.set(cx - 30f, 142f, cx + 30f, 195f)
                paint.color = palette.accent.toInt()
                canvas.drawRoundRect(rect, 24f, 24f, paint)
                label(canvas, "70", cx, 130f, 15f, palette.text, center = true, bold = true)
                label(canvas, "VOLUME", cx, 183f, 6f, palette.onAccent, center = true, bold = true)
            }
            else -> {
                rect.set(cx - 17f, 72f, cx + 17f, 196f)
                paint.color = alpha(palette.card, 245)
                canvas.drawRoundRect(rect, 17f, 17f, paint)
                rect.set(cx - 6f, 90f, cx + 6f, 166f)
                paint.color = palette.accent.toInt()
                canvas.drawRoundRect(rect, 6f, 6f, paint)
                label(canvas, "70", cx, 184f, 6f, palette.muted, center = true, bold = true)
            }
        }
        label(
            canvas,
            "VOLUME · " + ui.volumeSide.uppercase() + " SIDE",
            100f,
            246f,
            5.5f,
            palette.faint,
            center = true,
            bold = true,
        )
    }

    private fun drawBrowser(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        rect.set(12f, 12f, 152f, 30f)
        paint.color = palette.raised.toInt()
        canvas.drawRoundRect(rect, mode.shape.field.toFloat(), mode.shape.field.toFloat(), paint)
        label(canvas, "Search or type a URL", 19f, 24f, 7f, palette.faint)
        rect.set(156f, 12f, 188f, 30f)
        paint.color = palette.accent.toInt()
        canvas.drawRoundRect(rect, mode.shape.button.toFloat(), mode.shape.button.toFloat(), paint)
        label(canvas, "Go", 172f, 24f, 7f, palette.onAccent, center = true)

        rect.set(12f, 44f, 188f, 92f)
        paint.color = palette.card.toInt()
        canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
        label(canvas, "prism://home", 22f, 61f, 9f, palette.text, bold = true)
        label(canvas, "Fast, private, yours.", 22f, 73f, 6.5f, palette.muted)

        rect.set(12f, 102f, 188f, 182f)
        paint.color = palette.card.toInt()
        canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
        label(canvas, "A calm place to start", 22f, 120f, 8f, palette.text, bold = true)
        for (index in 0 until 3) {
            val top = 128f + index * 17f
            paint.color = palette.divider.toInt()
            canvas.drawRect(22f, top, 176f, top + 1f, paint)
            label(canvas, "Bookmark " + (index + 1), 22f, top + 9f, 6f, palette.muted)
        }
        label(canvas, "PRISM BROWSER", 14f, 205f, 6.5f, palette.faint, bold = true)
    }

    private fun drawLayout(canvas: Canvas, name: String, mode: ThemeModeSpec) {
        when {
            name.startsWith("launcher") -> if (name.contains("drawer")) drawDrawer(canvas, mode) else drawLauncher(canvas, mode)
            name == "settings.root" -> drawSettings(canvas, mode)
            name == "messages.list" -> drawMessages(canvas, mode)
            name == "browser.chrome" -> drawBrowser(canvas, mode)
            name == "files.grid" -> drawFiles(canvas, mode)
            name == "dialogs.alert" -> drawDialog(canvas, mode)
            name == "systemui.shade" -> drawShadeSurface(canvas, mode)
            name == "systemui.quick" -> drawQuickSurface(canvas, mode)
            name == "systemui.volume" -> drawVolumeSurface(canvas, mode)
            else -> drawWidget(canvas, mode)
        }
    }

    private fun drawDrawer(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        label(canvas, "Apps", 14f, 24f, 17f, palette.text, bold = true)
        rect.set(12f, 34f, 188f, 50f)
        paint.color = palette.raised.toInt()
        canvas.drawRoundRect(rect, mode.shape.field.toFloat(), mode.shape.field.toFloat(), paint)
        label(canvas, "Search apps", 20f, 45f, 7f, palette.faint)
        val labels = listOf("Browser", "Files", "Messages", "Themes", "Camera", "Maps", "Music", "Wallet")
        for (index in labels.indices) {
            val column = index % 2
            val row = index / 2
            val x = 20f + column * 80f
            val y = 66f + row * 43f
            paint.color = if (index % 2 == 0) palette.accent.toInt() else palette.accentAlt.toInt()
            rect.set(x, y, x + 18f, y + 18f)
            canvas.drawRoundRect(rect, 5f, 5f, paint)
            label(canvas, labels[index], x + 25f, y + 12f, 7f, palette.text)
        }
    }

    private fun drawFiles(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        label(canvas, "Files", 14f, 27f, 18f, palette.text, bold = true)
        label(canvas, "Internal storage", 188f, 18f, 6f, palette.muted, center = true)
        val names = listOf("Downloads", "Pictures", "Music", "Documents")
        for (index in names.indices) {
            val column = index % 2
            val row = index / 2
            val x = 12f + column * 90f
            val y = 40f + row * 54f
            rect.set(x, y, x + 82f, y + 44f)
            paint.color = palette.card.toInt()
            canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
            paint.color = palette.accent.toInt()
            canvas.drawRoundRect(RectF(x + 8f, y + 12f, x + 26f, y + 28f), 4f, 4f, paint)
            label(canvas, names[index], x + 32f, y + 24f, 7f, palette.text)
        }
    }

    private fun drawDialog(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        canvas.drawColor(palette.overlay.toInt())
        rect.set(24f, 70f, 176f, 190f)
        paint.color = palette.card.toInt()
        canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
        label(canvas, "Apply theme?", 100f, 98f, 11f, palette.text, center = true, bold = true)
        label(canvas, "Every screen updates", 100f, 118f, 7f, palette.muted, center = true)
        label(canvas, "immediately.", 100f, 128f, 7f, palette.muted, center = true)
        label(canvas, "Cancel", 66f, 168f, 8f, palette.accent, center = true)
        label(canvas, "Apply", 133f, 168f, 8f, palette.accent, center = true, bold = true)
    }

    private fun drawWidget(canvas: Canvas, mode: ThemeModeSpec) {
        val palette = mode.palette
        rect.set(14f, 38f, 186f, 118f)
        paint.color = palette.card.toInt()
        canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
        label(canvas, "NOW", 28f, 58f, 7f, palette.faint, bold = true)
        label(canvas, "A calm, focused Prism.", 28f, 78f, 11f, palette.text, bold = true)
        label(canvas, "Themes · 8 built in", 28f, 94f, 7f, palette.accent)
        rect.set(14f, 128f, 186f, 168f)
        paint.color = palette.raised.toInt()
        canvas.drawRoundRect(rect, mode.shape.card.toFloat(), mode.shape.card.toFloat(), paint)
        label(canvas, "Today", 28f, 148f, 7f, palette.muted)
        label(canvas, "3 new messages", 28f, 159f, 6f, palette.faint)
    }

    private fun label(
        canvas: Canvas,
        value: String,
        x: Float,
        y: Float,
        size: Float,
        color: Long,
        center: Boolean = false,
        bold: Boolean = false,
    ) {
        text.textSize = size
        text.color = color.toInt()
        text.isFakeBoldText = bold
        if (center) text.textAlign = Paint.Align.CENTER else text.textAlign = Paint.Align.LEFT
        canvas.drawText(value, x, y, text)
    }

    private fun alpha(color: Long, alpha: Int): Int =
        (color.toInt() and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun mix(first: Long, second: Long, amount: Float): Int {
        val f = amount.coerceIn(0f, 1f)
        val a = first.toInt()
        val b = second.toInt()
        return android.graphics.Color.rgb(
            (android.graphics.Color.red(a) * (1f - f) + android.graphics.Color.red(b) * f).toInt(),
            (android.graphics.Color.green(a) * (1f - f) + android.graphics.Color.green(b) * f).toInt(),
            (android.graphics.Color.blue(a) * (1f - f) + android.graphics.Color.blue(b) * f).toInt(),
        )
    }

    private fun typeface(family: String): Typeface = when (family) {
        "serif" -> Typeface.SERIF
        "mono" -> Typeface.MONOSPACE
        "condensed" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        "rounded" -> Typeface.create("sans-serif", Typeface.NORMAL)
        else -> Typeface.SANS_SERIF
    }
}
