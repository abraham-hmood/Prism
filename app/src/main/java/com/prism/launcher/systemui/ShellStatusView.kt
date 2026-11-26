package com.prism.launcher.systemui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import java.util.Date
import kotlin.math.abs

/**
 * The accessibility-only shell's status bar.
 *
 * It is deliberately an opaque, full-width accessibility overlay rather than a normal view. An
 * accessibility overlay is layered above the real status bar, so this strip hides Android's icons
 * and intercepts the top swipe before SystemUI sees it. Tapping or dragging down opens Prism's
 * shade; the strip itself remains below a full-screen panel when one is open.
 */
class ShellStatusView(context: Context) : View(context) {

    var style: SystemUiStyle? = null
        set(value) {
            field = value
            setBackgroundColor(value?.let { opaque(it.background) } ?: Color.TRANSPARENT)
            invalidate()
        }

    var onStart: (() -> Unit)? = null
    var onDrag: ((Float) -> Unit)? = null
    var onEnd: ((Float, Float) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val handler = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null

    /**
     * A firm downward drag, never a tap. This strip covers the real status bar, so an ordinary
     * tap near the top edge used to open Prism's shade while the user was reaching for an app or
     * a text field. Pressure plus a real drag leaves those touches alone.
     */
    private fun deliberate(event: MotionEvent, dy: Float): Boolean {
        val pressure = if (event.pressure.isFinite()) event.pressure else 0f
        return pressure >= MIN_PRESSURE && dy >= slop * 2.2f
    }

    private val ticker = object : Runnable {
        override fun run() {
            invalidate()
            handler.postDelayed(this, 30_000L)
        }
    }

    init {
        isClickable = true
        contentDescription = "Prism status bar"
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(resources.displayMetrics.widthPixels, widthMeasureSpec),
            resolveSize(dp(context, 28f), heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val style = style ?: return
        val w = width.toFloat()
        val h = height.toFloat()

        // The real status bar is still underneath. Opaque paint is what makes this a replacement
        // rather than a transparent touch target with Android's icons showing through.
        paint.shader = LinearGradient(
            0f, 0f, w, 0f,
            opaque(style.background),
            opaque(style.surfaceStrong),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        paint.color = withAlpha(style.accent, 82)
        canvas.drawRect(0f, h - dp(context, 1f), w, h, paint)

        val baseline = h / 2f - (text.fontMetrics.ascent + text.fontMetrics.descent) / 2f
        text.typeface = style.typeface
        text.textSize = sp(context, 12f)
        text.color = style.text
        text.textAlign = Paint.Align.LEFT
        canvas.drawText(DateFormat.getTimeFormat(context).format(Date()), dp(context, 18f).toFloat(), baseline, text)

        val level = batteryLevel()
        val levelText = "$level%"
        text.textSize = sp(context, 10f)
        text.color = withAlpha(style.text, 214)
        text.textAlign = Paint.Align.RIGHT
        val right = w - dp(context, 16f)
        canvas.drawText(levelText, right, baseline, text)

        val levelWidth = text.measureText(levelText)
        val iconRight = right - levelWidth - dp(context, 7f)
        val iconWidth = dp(context, 23f).toFloat()
        val iconHeight = dp(context, 12f).toFloat()
        drawBattery(canvas, iconRight - iconWidth, (h - iconHeight) / 2f, iconWidth, iconHeight, level, style)
        drawConnectivity(canvas, iconRight - iconWidth - dp(context, 11f), h / 2f, style)

        if (style.spec.showHandle) {
            paint.color = withAlpha(style.accent, 170)
            val handleW = dp(context, 38f).toFloat()
            val handleH = dp(context, 3f).toFloat()
            rect.set(
                w / 2f - handleW / 2f,
                h - handleH - dp(context, 2f),
                w / 2f + handleW / 2f,
                h - dp(context, 2f),
            )
            canvas.drawRoundRect(rect, handleH, handleH, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                lastY = event.y
                dragging = false
                velocity?.recycle()
                velocity = VelocityTracker.obtain().apply { addMovement(event) }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(event)
                val dy = event.y - downY
                if (!dragging && deliberate(event, dy)) {
                    dragging = true
                    onStart?.invoke()
                }
                if (dragging) onDrag?.invoke(dy)
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dy = lastY - downY
                var speed = 0f
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    velocity?.computeCurrentVelocity(1000)
                    speed = velocity?.yVelocity ?: 0f
                }
                velocity?.recycle()
                velocity = null
                if (dragging) {
                    onEnd?.invoke(dy, speed)
                }
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private companion object {
        const val MIN_PRESSURE = 0.65f
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun drawBattery(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        level: Int,
        style: SystemUiStyle,
    ) {
        rect.set(left, top, left + width - dp(context, 3f), top + height)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(context, 1.2f).toFloat()
        paint.color = withAlpha(style.text, 205)
        canvas.drawRoundRect(rect, dp(context, 2f).toFloat(), dp(context, 2f).toFloat(), paint)
        paint.style = Paint.Style.FILL
        rect.set(left + width - dp(context, 2f), top + height * 0.3f, left + width, top + height * 0.7f)
        canvas.drawRoundRect(rect, dp(context, 1f).toFloat(), dp(context, 1f).toFloat(), paint)

        val inset = dp(context, 2f).toFloat()
        val fillTop = top + inset + (height - inset * 2f) * (1f - level.coerceIn(0, 100) / 100f)
        rect.set(left + inset, fillTop, left + width - dp(context, 3f) - inset, top + height - inset)
        paint.color = if (level <= 15) 0xFFFF453A.toInt() else style.accent
        canvas.drawRoundRect(rect, dp(context, 1f).toFloat(), dp(context, 1f).toFloat(), paint)
    }

    private fun drawConnectivity(canvas: Canvas, cx: Float, cy: Float, style: SystemUiStyle) {
        val caps = runCatching {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
            manager.getNetworkCapabilities(manager.activeNetwork)
        }.getOrNull() ?: return
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(context, 1.1f).toFloat()
        paint.color = withAlpha(style.text, 188)
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            val base = cy + dp(context, 6f).toFloat()
            for (radius in listOf(4f, 8f, 12f)) {
                val r = dp(context, radius).toFloat()
                rect.set(cx - r, base - r, cx + r, base + r)
                canvas.drawArc(rect, 225f, 90f, false, paint)
            }
            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx, base, dp(context, 1.6f).toFloat(), paint)
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            paint.style = Paint.Style.FILL
            val barWidth = dp(context, 2.4f).toFloat()
            val gap = dp(context, 1.6f).toFloat()
            val base = cy + dp(context, 6f).toFloat()
            val start = cx - dp(context, 7f).toFloat()
            for (index in 0 until 4) {
                val barHeight = dp(context, 3f + index * 2.8f).toFloat()
                rect.set(
                    start + index * (barWidth + gap),
                    base - barHeight,
                    start + index * (barWidth + gap) + barWidth,
                    base,
                )
                canvas.drawRoundRect(rect, dp(context, 1f).toFloat(), dp(context, 1f).toFloat(), paint)
            }
        }
        paint.style = Paint.Style.FILL
    }

    private fun batteryLevel(): Int = runCatching {
        context.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.coerceIn(0, 100) ?: 0
    }.getOrDefault(0)

    private fun opaque(color: Int): Int = color or Color.BLACK
}
