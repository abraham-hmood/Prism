package com.prism.launcher.lock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View

/**
 * The oversized xOS lock-screen clock.
 *
 * The reference shows a clock made of the wallpaper rather than painted on top of it: the digits
 * are bright, translucent glass, with a thin bevel, a soft shadow and a faded reflection below.
 * A TextView cannot do that -- text shaders follow the glyphs, but there is no reflection, no
 * second edge pass and no way to tint the fill from the wallpaper itself.
 *
 * This view draws the time three times:
 *
 *  1. a dark, softly blurred copy underneath, for separation from a busy photograph;
 *  2. the fill, a vertical gradient sampled from the wallpaper's warmth;
 *  3. a mirrored, fading copy below the waterline, clipped to the view.
 *
 * The warm/cool decision is taken from the wallpaper's average colour. A blue mountain lake gets
 * cool silver, the champagne abstract gets warm gold, and neither needs a setting.
 */
class XosGlassClockView(
    context: Context,
    private val wallpaper: Bitmap?,
) : View(context) {

    var time: String = ""
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** The clock widget this clock draws: its font, colour, bold, italic and underline. */
    var style: com.prism.launcher.wallpaper.LockWidget? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val thin: Typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)

    /** The widget's text style on [paint], or the glass clock's own thin face when it has none. */
    private fun styled(paint: Paint) {
        val widget = style
        if (widget != null) {
            val keep = paint.color
            com.prism.launcher.wallpaper.LockTextStyle.apply(paint, widget, thin)
            paint.color = keep
        } else {
            paint.typeface = thin
            paint.isFakeBoldText = false
            paint.textSkewX = 0f
            paint.isUnderlineText = false
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        isDither = true
    }
    private val shadow = Paint(fill).apply {
        color = Color.argb(0xB8, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val edge = Paint(fill).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
    }
    private val reflection = Paint(fill).apply {
        style = Paint.Style.FILL
    }

    private val warm: Boolean by lazy {
        val source = wallpaper ?: return@lazy false
        val sample = Bitmap.createScaledBitmap(source, 32, 32, true)
        val pixels = IntArray(32 * 32)
        sample.getPixels(pixels, 0, 32, 0, 0, 32, 32)
        if (sample !== source) sample.recycle()
        var red = 0L
        var green = 0L
        var blue = 0L
        for (pixel in pixels) {
            red += (pixel shr 16) and 0xFF
            green += (pixel shr 8) and 0xFF
            blue += pixel and 0xFF
        }
        val count = pixels.size
        val warmBias = red / count - blue / count
        warmBias > 9 || (red > green && green > blue && warmBias > 2)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (time.isBlank() || width <= 0 || height <= 0) return

        val available = width - dp(28f) * 2f
        fill.textSize = height * 0.72f
        // Measured at scale 1: the paint keeps the previous frame's scale otherwise, and the
        // clock's width would depend on what it drew last.
        fill.textScaleX = 1f
        styled(fill)
        for (paint in listOf(shadow, edge, reflection)) {
            paint.typeface = fill.typeface
            paint.isFakeBoldText = fill.isFakeBoldText
            paint.textSkewX = fill.textSkewX
            paint.isUnderlineText = fill.isUnderlineText
        }
        val measured = fill.measureText(time).coerceAtLeast(1f)
        fill.textScaleX = (available / measured).coerceIn(0.52f, 1.08f)
        shadow.textSize = fill.textSize
        shadow.textScaleX = fill.textScaleX
        edge.textSize = fill.textSize
        edge.textScaleX = fill.textScaleX
        reflection.textSize = fill.textSize
        reflection.textScaleX = fill.textScaleX

        val metrics = fill.fontMetrics
        val digitsHeight = metrics.descent - metrics.ascent
        // The digits start at the top of the view and the reflection runs below them. Centring
        // the pair vertically made the clock sit roughly half a screen too low against the
        // reference, because the view is already placed under the prompt.
        val top = dp(2f)
        val baseline = top - metrics.ascent
        val centerX = width / 2f
        val waterline = baseline + dp(13f)

        // The shadow is offset downwards and blurred. Drawing it as text rather than with
        // setShadowLayer keeps it crisp on the hardware canvas and lets it be wider than the glyphs.
        canvas.save()
        canvas.translate(0f, dp(7f))
        shadow.textSize = fill.textSize
        shadow.textScaleX = fill.textScaleX
        shadow.setShadowLayer(dp(17f), 0f, dp(2f), 0x99000000)
        canvas.drawText(time, centerX, baseline, shadow)
        shadow.clearShadowLayer()
        canvas.restore()

        val picked = style?.color
        val colours = if (picked != null) {
            // The user's colour, still glass: bright at the top, deeper and more transparent below.
            intArrayOf(
                blend(picked, Color.WHITE, 0.35f, 0xF2),
                blend(picked, picked, 0f, 0xDC),
                blend(picked, Color.BLACK, 0.25f, 0xB4),
            )
        } else if (warm) {
            intArrayOf(
                Color.argb(0xF2, 0xFF, 0xF7, 0xDE),
                Color.argb(0xD8, 0xEE, 0xD1, 0x98),
                Color.argb(0xA8, 0xC5, 0x96, 0x5F),
            )
        } else {
            intArrayOf(
                Color.argb(0xEF, 0xFF, 0xFF, 0xFF),
                Color.argb(0xCF, 0xE4, 0xEF, 0xF5),
                Color.argb(0x9E, 0xC9, 0xDD, 0xE8),
            )
        }
        fill.shader = LinearGradient(
            0f, top, 0f, top + digitsHeight,
            colours, null, Shader.TileMode.CLAMP,
        )
        edge.shader = LinearGradient(
            0f, top, 0f, top + digitsHeight,
            intArrayOf(
                Color.argb(0xE8, 0xFF, 0xFF, 0xFF),
                Color.argb(0x70, 0xFF, 0xFF, 0xFF),
            ),
            null,
            Shader.TileMode.CLAMP,
        )
        edge.color = Color.WHITE
        canvas.drawText(time, centerX, baseline, fill)
        canvas.drawText(time, centerX, baseline, edge)

        // The reflection is mirrored around a waterline just below the baseline. Clipping happens
        // in the view's own coordinates, so it can never bleed onto the lock widgets below.
        // Only with room for it: the clock is sized by its widget frame, and a frame that ends just
        // below the digits clipped the reflection to a stray sliver under one of them.
        if (height - waterline < digitsHeight * 0.45f) return
        canvas.save()
        canvas.clipRect(0f, waterline, width.toFloat(), height.toFloat())
        canvas.translate(0f, waterline * 2f)
        canvas.scale(1f, -0.92f)
        reflection.shader = LinearGradient(
            0f, waterline, 0f, waterline + digitsHeight * 0.9f,
            intArrayOf(
                if (warm) Color.argb(0x48, 0xFF, 0xEC, 0xC8) else Color.argb(0x3E, 0xFF, 0xFF, 0xFF),
                Color.argb(0x00, 0xFF, 0xFF, 0xFF),
            ),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawText(time, centerX, baseline, reflection)
        canvas.restore()
    }

    /**
     * Where the digits are, in this view's coordinates, laid out exactly as [onDraw] lays them out.
     * The depth effect protects this rectangle's upper band, the way iOS keeps the top of the time
     * legible however far the subject reaches into it.
     */
    fun glyphRect(): android.graphics.RectF? {
        if (time.isBlank() || width <= 0 || height <= 0) return null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = height * 0.72f
        }
        styled(paint)
        val measured = paint.measureText(time).coerceAtLeast(1f)
        paint.textScaleX = ((width - dp(28f) * 2f) / measured).coerceIn(0.52f, 1.08f)
        val baseline = dp(2f) - paint.fontMetrics.ascent
        val bounds = android.graphics.Rect()
        paint.getTextBounds(time, 0, time.length, bounds)
        val textWidth = paint.measureText(time)
        return android.graphics.RectF(
            width / 2f - textWidth / 2f,
            baseline + bounds.top,
            width / 2f + textWidth / 2f,
            baseline + bounds.bottom.coerceAtLeast(0),
        )
    }

    /** [base] moved [amount] of the way to [toward], with [alpha]. */
    private fun blend(base: Int, toward: Int, amount: Float, alpha: Int): Int = Color.argb(
        alpha,
        (Color.red(base) + (Color.red(toward) - Color.red(base)) * amount).toInt(),
        (Color.green(base) + (Color.green(toward) - Color.green(base)) * amount).toInt(),
        (Color.blue(base) + (Color.blue(toward) - Color.blue(base)) * amount).toInt(),
    )

    private fun dp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics,
    )
}
