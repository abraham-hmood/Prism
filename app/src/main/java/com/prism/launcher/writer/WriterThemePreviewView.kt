package com.prism.launcher.writer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.prism.launcher.theme.ThemeModeSpec

/**
 * A small, live rendering of the Writer face a theme is editing.
 *
 * It is deliberately not the real keyboard: the real one is an IME with input connections and
 * gesture state. This view uses the same [WriterSkin] resolver, so what the builder shows is the
 * same material, radius, border and accent the keyboard will use.
 */
class WriterThemePreviewView(context: Context) : View(context) {

    private var mode: ThemeModeSpec? = null
    private var themeId: String = "xos"
    private var dark: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setTheme(themeId: String, mode: ThemeModeSpec, dark: Boolean) {
        this.themeId = themeId
        this.mode = mode
        this.dark = dark
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val mode = this.mode ?: return
        val skin = WriterSkins.resolve(themeId, mode, dark)
        val radius = dp(skin.radiusDp)

        paint.color = skin.panel
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), dp(8f), dp(8f), paint)

        // A search-key accent, then four rows in the keyboard's real proportions.
        val pad = dp(8f)
        val rowHeight = (height - pad * 2f) / 4f
        val keyGap = dp(3f)
        val rows = listOf(10, 9, 7, 5)
        val actionRow = rows.lastIndex

        for ((rowIndex, count) in rows.withIndex()) {
            if (rowIndex == actionRow) {
                drawBottomRow(canvas, skin, rowHeight, pad, keyGap, radius)
                continue
            }
            val inset = if (rowIndex == 1) dp(10f) else 0f
            val usable = width - pad * 2f - inset * 2f
            val keyWidth = usable / count
            for (i in 0 until count) {
                val left = pad + inset + i * keyWidth + keyGap / 2f
                val right = left + keyWidth - keyGap
                val top = pad + rowIndex * rowHeight + keyGap / 2f
                val bottom = top + rowHeight - keyGap
                drawKey(canvas, skin, RectF(left, top, right, bottom), radius, false)
            }
        }
    }

    private fun drawBottomRow(
        canvas: Canvas,
        skin: WriterSkin,
        rowHeight: Float,
        pad: Float,
        gap: Float,
        radius: Float,
    ) {
        val top = pad + rowHeight * 3f + gap / 2f
        val bottom = pad + rowHeight * 4f - gap
        val actionWidth = width * 0.13f
        val searchWidth = width * 0.14f
        val spaceLeft = pad + actionWidth * 2f + gap * 2f
        val spaceRight = width - pad - searchWidth - actionWidth - gap * 3f
        drawKey(canvas, skin, RectF(pad, top, pad + actionWidth, bottom), radius, false)
        drawKey(canvas, skin, RectF(pad + actionWidth + gap, top, pad + actionWidth * 2f + gap, bottom), radius, false)
        drawKey(canvas, skin, RectF(spaceLeft, top, spaceRight, bottom), radius, false)
        drawKey(canvas, skin, RectF(spaceRight + gap, top, width - pad - actionWidth - gap, bottom), radius, true)
        drawKey(canvas, skin, RectF(width - pad - actionWidth, top, width - pad, bottom), radius, false)
    }

    private fun drawKey(canvas: Canvas, skin: WriterSkin, rect: RectF, radius: Float, accent: Boolean) {
        if (skin.shadow) {
            shadow.color = Color.argb(skin.shadowAlpha, 0, 0, 0)
            canvas.drawRoundRect(
                RectF(rect.left, rect.top + dp(1f), rect.right, rect.bottom + dp(2f)),
                radius, radius, shadow,
            )
        }
        paint.color = if (accent) skin.accent else skin.key
        canvas.drawRoundRect(rect, radius, radius, paint)
        if (skin.strokeDp > 0f) {
            stroke.color = skin.stroke
            stroke.strokeWidth = dp(skin.strokeDp)
            canvas.drawRoundRect(rect, radius, radius, stroke)
        }
    }

    private fun dp(value: Float) = value * resources.displayMetrics.density
}
