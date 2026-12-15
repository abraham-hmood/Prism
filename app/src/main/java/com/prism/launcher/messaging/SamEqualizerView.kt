package com.prism.launcher.messaging

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.sin

/**
 * The voice bars, in two shapes.
 *
 * [ring] true draws the circular version from the call screen: two faint rings with bars standing
 * on the horizontal diameter and a dot at each end. False draws a plain row of bars, used under the
 * "Listening..." line.
 *
 * ## Why it is driven by one number
 *
 * Every bar is the same function at a different phase, so the pattern reads as one voice rather
 * than as independent meters. [level] is that one number: the recogniser's loudness while the user
 * is speaking, or a slow synthetic breath while Sam is the one talking. Stopping the animation when
 * idle is what keeps a screen that is doing nothing from redrawing 60 times a second.
 */
class SamEqualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var ring: Boolean = false

    /** 0..1. Bars are never fully flat, so silence still reads as a live line. */
    var level: Float = 0.25f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var accent: Int = 0xFF7C9EFF.toInt()
        set(value) {
            field = value
            barPaint.color = value
            ringPaint.color = (value and 0x00FFFFFF) or 0x55000000
            dotPaint.color = value
            invalidate()
        }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        strokeCap = Paint.Cap.ROUND
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = (accent and 0x00FFFFFF) or 0x55000000
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }

    private var phase = 0f
    private var animator: ValueAnimator? = null
    private val rect = RectF()

    init {
        accent = accent
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun start() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = (it.animatedValue as Float) * Math.PI.toFloat() * 2f
                invalidate()
            }
            start()
        }
    }

    private fun stop() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (ring) drawRing(canvas) else drawRow(canvas)
    }

    private fun drawRow(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val bars = 11
        val gap = w / (bars + 1)
        val stroke = (gap * 0.34f).coerceAtLeast(1.5f * resources.displayMetrics.density)
        barPaint.strokeWidth = stroke
        val centerY = h / 2f
        for (i in 0 until bars) {
            val distance = abs(i - (bars - 1) / 2f) / ((bars - 1) / 2f)
            val envelope = 1f - distance * 0.62f
            val wave = 0.35f + 0.65f * abs(sin(phase + i * 0.7f))
            val half = (h * 0.46f) * envelope * (0.18f + 0.82f * level) * (0.45f + 0.55f * wave)
            val x = gap * (i + 1)
            canvas.drawLine(x, centerY - half, x, centerY + half, barPaint)
        }
    }

    private fun drawRing(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val density = resources.displayMetrics.density
        val radius = minOf(w, h) / 2f - 8f * density
        ringPaint.strokeWidth = 1.2f * density
        val centerY = h / 2f
        canvas.drawCircle(w / 2f, centerY, radius, ringPaint)
        ringPaint.color = (ringPaint.color and 0x00FFFFFF) or 0x33000000
        canvas.drawCircle(w / 2f, centerY, radius * 0.88f, ringPaint)
        ringPaint.color = (accent and 0x00FFFFFF) or 0x55000000

        val bars = 15
        val span = radius * 1.55f
        val gap = span / (bars - 1)
        val startX = w / 2f - span / 2f
        val stroke = (gap * 0.36f).coerceAtLeast(1.8f * density)
        barPaint.strokeWidth = stroke
        for (i in 0 until bars) {
            val distance = abs(i - (bars - 1) / 2f) / ((bars - 1) / 2f)
            val envelope = 1f - distance * 0.55f
            val wave = 0.3f + 0.7f * abs(sin(phase + i * 0.55f))
            val half = (minOf(w, h) * 0.16f) * envelope * (0.14f + 0.86f * level) * (0.5f + 0.5f * wave)
            val x = startX + gap * i
            canvas.drawLine(x, centerY - half, x, centerY + half, barPaint)
        }
        dotPaint.alpha = 210
        canvas.drawCircle(startX - gap * 0.7f, centerY, stroke * 0.6f, dotPaint)
        canvas.drawCircle(startX + span + gap * 0.7f, centerY, stroke * 0.6f, dotPaint)
        rect.setEmpty()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (ring && measuredHeight != measuredWidth) {
            val side = minOf(measuredWidth, measuredHeight)
            setMeasuredDimension(side, side)
        }
    }
}
