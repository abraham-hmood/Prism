package com.prism.launcher.systemui

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.SettingsActivity
import com.prism.launcher.notifications.NotificationHistory
import com.prism.launcher.notifications.PrismNotificationListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private fun shapeDrawable(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

private fun topRoundedDrawable(color: Int, radius: Int): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadii = floatArrayOf(radius.toFloat(), radius.toFloat(), radius.toFloat(), radius.toFloat(), 0f, 0f, 0f, 0f)
    }

private fun label(context: Context, value: String, size: Float, color: Int, bold: Boolean = false): TextView =
    TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD) else Typeface.DEFAULT
        includeFontPadding = false
    }

/**
 * The hardware-volume surface.
 *
 * Every style is drawn from the same progress value, so the same view can be reused as the user
 * presses a key repeatedly without allocating a new window or losing the current level.
 */
class VolumeHudView(context: Context) : View(context) {

    var style: SystemUiStyle? = null
        set(value) {
            field = value
            text.typeface = value?.typeface ?: Typeface.DEFAULT
            requestLayout()
            invalidate()
        }

    /** 0..1. */
    var progress: Float = 0.5f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var levelText: String = "50%"
        set(value) {
            field = value
            invalidate()
        }

    var onProgressChanged: ((Float) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val speaker = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val style = style
        val width: Int
        val height: Int
        when (style?.spec?.volumeStyle) {
            "bar" -> {
                width = dp(context, 300f)
                height = dp(context, 92f)
            }
            "terminal" -> {
                width = dp(context, 252f)
                height = dp(context, 108f)
            }
            else -> {
                width = dp(context, 78f)
                height = dp(context, 226f)
            }
        }
        setMeasuredDimension(
            resolveSize(width, widthMeasureSpec),
            resolveSize(height, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val style = style ?: return
        text.typeface = style.typeface
        when (style.spec.volumeStyle) {
            "ios" -> drawIos(canvas, style)
            "bar" -> drawBar(canvas, style)
            "terminal" -> drawTerminal(canvas, style)
            "segment" -> drawSegment(canvas, style)
            "chunky" -> drawCapsule(canvas, style, chunky = true)
            else -> drawCapsule(canvas, style, chunky = false)
        }
    }

    /**
     * xOS's hardware HUD. iOS 27 keeps the side-mounted Liquid Glass capsule: a white level, a
     * speaker glyph at the bottom, no percentage and no chunky border. This is deliberately a
     * separate drawing from the themed capsule so the xOS claim is not just a palette swap.
     */
    private fun drawIos(canvas: Canvas, style: SystemUiStyle) {
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = w / 2f
        rect.set(1f, 1f, w - 1f, h - 1f)
        paint.shader = LinearGradient(
            0f, 0f, w, h,
            withAlpha(Color.WHITE, if (style.dark) 34 else 92),
            withAlpha(Color.BLACK, if (style.dark) 90 else 32),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = withAlpha(Color.WHITE, if (style.dark) 80 else 180)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.FILL

        val trackLeft = w * 0.36f
        val trackRight = w * 0.64f
        val trackTop = dp(context, 24f).toFloat()
        val trackBottom = h - dp(context, 44f)
        rect.set(trackLeft, trackTop, trackRight, trackBottom)
        paint.color = withAlpha(Color.WHITE, 52)
        canvas.drawRoundRect(rect, (trackRight - trackLeft) / 2f, (trackRight - trackLeft) / 2f, paint)
        val levelTop = trackBottom - (trackBottom - trackTop) * progress
        rect.set(trackLeft, levelTop, trackRight, trackBottom)
        paint.color = withAlpha(Color.WHITE, 238)
        canvas.drawRoundRect(rect, (trackRight - trackLeft) / 2f, (trackRight - trackLeft) / 2f, paint)
        drawSpeaker(
            canvas,
            w / 2f,
            h - dp(context, 24f).toFloat(),
            dp(context, 12f).toFloat(),
            withAlpha(Color.WHITE, 230),
        )
    }

    private fun drawCapsule(canvas: Canvas, style: SystemUiStyle, chunky: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = if (chunky) 3f else 1f
        rect.set(inset, inset, w - inset, h - inset)
        val radius = w / 2f
        paint.shader = LinearGradient(
            0f, 0f, w, h,
            withAlpha(style.surfaceStrong, 244),
            withAlpha(style.background, 228),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = if (chunky) dp(context, 2f).toFloat() else 1f
        paint.color = withAlpha(Color.WHITE, if (style.dark) 34 else 72)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.FILL

        val trackLeft = w * 0.34f
        val trackRight = w * 0.66f
        val trackTop = dp(context, 62f).toFloat()
        val trackBottom = h - dp(context, 54f)
        rect.set(trackLeft, trackTop, trackRight, trackBottom)
        canvas.drawRoundRect(rect, (trackRight - trackLeft) / 2f, (trackRight - trackLeft) / 2f, paint.apply {
            color = withAlpha(style.text, 34)
        })
        val levelTop = trackBottom - (trackBottom - trackTop) * progress
        rect.set(trackLeft, levelTop, trackRight, trackBottom)
        paint.shader = LinearGradient(
            trackLeft, levelTop, trackRight, trackBottom,
            style.accent, style.accentAlt, Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(rect, (trackRight - trackLeft) / 2f, (trackRight - trackLeft) / 2f, paint)
        paint.shader = null

        drawSpeaker(canvas, w / 2f, dp(context, 36f).toFloat(), dp(context, 15f).toFloat(), style.text)
        text.textSize = sp(context, 10f)
        text.color = style.text
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(levelText, w / 2f, h - dp(context, 22f), text)
    }

    private fun drawBar(canvas: Canvas, style: SystemUiStyle) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(1f, 1f, w - 1f, h - 1f)
        val radius = h / 2f
        paint.color = withAlpha(style.surfaceStrong, 246)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = withAlpha(style.text, 38)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.FILL

        drawSpeaker(canvas, dp(context, 36f).toFloat(), h / 2f, dp(context, 14f).toFloat(), style.text)
        val left = dp(context, 62f).toFloat()
        val right = w - dp(context, 66f).toFloat()
        val top = h / 2f - dp(context, 6f).toFloat()
        val bottom = h / 2f + dp(context, 6f).toFloat()
        rect.set(left, top, right, bottom)
        paint.color = withAlpha(style.text, 38)
        canvas.drawRoundRect(rect, dp(context, 6f).toFloat(), dp(context, 6f).toFloat(), paint)
        rect.set(left, top, left + (right - left) * progress, bottom)
        paint.color = style.accent
        canvas.drawRoundRect(rect, dp(context, 6f).toFloat(), dp(context, 6f).toFloat(), paint)
        text.textSize = sp(context, 13f)
        text.color = style.text
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText(levelText, w - dp(context, 22f).toFloat(), h / 2f + dp(context, 5f).toFloat(), text)
    }

    private fun drawTerminal(canvas: Canvas, style: SystemUiStyle) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(1f, 1f, w - 1f, h - 1f)
        paint.color = withAlpha(style.background, 252)
        canvas.drawRect(rect, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(context, 1f).toFloat()
        paint.color = withAlpha(style.accent, 190)
        canvas.drawRect(rect, paint)
        paint.style = Paint.Style.FILL
        text.typeface = Typeface.MONOSPACE
        text.textSize = sp(context, 11f)
        text.color = style.accent
        text.textAlign = Paint.Align.LEFT
        canvas.drawText("VOLUME", dp(context, 14f).toFloat(), dp(context, 24f).toFloat(), text)
        text.textSize = sp(context, 19f)
        canvas.drawText(levelText, dp(context, 14f).toFloat(), dp(context, 50f).toFloat(), text)
        val left = dp(context, 14f).toFloat()
        val right = w - dp(context, 14f).toFloat()
        val top = h - dp(context, 28f).toFloat()
        val cells = 18
        val gap = 3f
        val cell = (right - left - gap * (cells - 1)) / cells
        for (index in 0 until cells) {
            val filled = index < (progress * cells).roundToInt()
            paint.color = if (filled) style.accent else withAlpha(style.text, 28)
            rect.set(left + index * (cell + gap), top, left + index * (cell + gap) + cell, top + dp(context, 8f))
            canvas.drawRect(rect, paint)
        }
    }

    private fun drawSegment(canvas: Canvas, style: SystemUiStyle) {
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = dp(context, 12f).toFloat()
        rect.set(1f, 1f, w - 1f, h - 1f)
        paint.color = withAlpha(style.surfaceStrong, 244)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = withAlpha(style.accent, 90)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.FILL

        drawSpeaker(canvas, w / 2f, dp(context, 34f).toFloat(), dp(context, 13f).toFloat(), style.text)
        val left = w * 0.27f
        val right = w * 0.73f
        val top = dp(context, 62f).toFloat()
        val bottom = h - dp(context, 56f)
        val count = 10
        val gap = dp(context, 3f).toFloat()
        val cell = (bottom - top - gap * (count - 1)) / count
        for (index in 0 until count) {
            val y = bottom - (index + 1) * cell - index * gap
            paint.color = if (index < (progress * count).roundToInt()) style.accent else withAlpha(style.text, 26)
            rect.set(left, y, right, y + cell)
            canvas.drawRoundRect(rect, 4f, 4f, paint)
        }
        text.textSize = sp(context, 10f)
        text.color = style.text
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(levelText, w / 2f, h - dp(context, 24f), text)
    }

    private fun drawSpeaker(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        speaker.reset()
        speaker.moveTo(cx - size, cy - size * 0.28f)
        speaker.lineTo(cx - size * 0.45f, cy - size * 0.28f)
        speaker.lineTo(cx + size * 0.05f, cy - size * 0.78f)
        speaker.lineTo(cx + size * 0.05f, cy + size * 0.78f)
        speaker.lineTo(cx - size * 0.45f, cy + size * 0.28f)
        speaker.lineTo(cx - size, cy + size * 0.28f)
        speaker.close()
        paint.color = color
        canvas.drawPath(speaker, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * 0.16f
        paint.strokeCap = Paint.Cap.ROUND
        rect.set(cx + size * 0.05f, cy - size * 0.54f, cx + size * 0.82f, cy + size * 0.54f)
        canvas.drawArc(rect, -48f, 96f, false, paint)
        rect.set(cx + size * 0.22f, cy - size * 0.28f, cx + size * 0.54f, cy + size * 0.28f)
        canvas.drawArc(rect, -48f, 96f, false, paint)
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (style == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                updateFromEvent(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateFromEvent(event)
                return true
            }
            MotionEvent.ACTION_UP -> {
                updateFromEvent(event)
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromEvent(event: MotionEvent) {
        val style = style ?: return
        val fraction = if (style.spec.volumeStyle == "bar") {
            (event.x - dp(context, 62f)) / (width - dp(context, 128f)).toFloat()
        } else {
            1f - (event.y - dp(context, 62f)) / (height - dp(context, 116f)).toFloat()
        }
        progress = fraction
        levelText = (progress * 100).roundToInt().toString() + "%"
        onProgressChanged?.invoke(progress)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/** A narrow strip at a screen edge that turns a drag into a panel reveal. */
class EdgeSwipeView(context: Context) : View(context) {

    var style: SystemUiStyle? = null
        set(value) {
            field = value
            invalidate()
        }
    var edge: String = "top"
        set(value) {
            field = value
            invalidate()
        }
    var onStart: (() -> Unit)? = null
    var onDrag: ((Float) -> Unit)? = null
    var onEnd: ((Float, Float) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /**
     * A deliberate edge gesture is firm AND directional.
     *
     * The old strip opened on a tap or on a slop-sized move, which made the top and bottom few
     * pixels of every screen a live control -- including while a keyboard was up and the user was
     * typing near an edge. Pressure is the physical "depth" part of the gesture; a drag that is
     * several times the touch slop is the other. Devices that report a constant pressure still
     * get the drag requirement, which is what stops accidental taps.
     */
    private fun deliberate(event: MotionEvent, dy: Float, heading: Boolean): Boolean {
        if (!heading) return false
        val pressure = if (event.pressure.isFinite()) event.pressure else 0f
        return pressure >= MIN_PRESSURE && abs(dy) >= slop * 2.2f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(dp(context, 200f), widthMeasureSpec),
            resolveSize(dp(context, 22f), heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val style = style ?: return
        if (!style.spec.showHandle) return
        paint.color = withAlpha(style.accent, 170)
        val w = dp(context, 44f).toFloat()
        val h = dp(context, 4f).toFloat()
        val cx = width / 2f
        val cy = if (edge == "top") dp(context, 7f).toFloat() else height - dp(context, 7f).toFloat()
        canvas.drawRoundRect(RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), h, h, paint)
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
                val heading = if (edge == "top") dy > 0 else dy < 0
                if (!dragging && deliberate(event, dy, heading)) {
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
}

/** A vertical slider used by the quick-control panel. */
class VerticalSliderView(context: Context) : View(context) {

    var style: SystemUiStyle? = null
        set(value) {
            field = value
            invalidate()
        }
    var progress: Float = 0.5f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }
    var onProgressChanged: ((Float) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(dp(context, 62f), widthMeasureSpec),
            resolveSize(dp(context, 205f), heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val style = style ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(1f, 1f, w - 1f, h - 1f)
        paint.color = withAlpha(style.surfaceStrong, 246)
        canvas.drawRoundRect(rect, w / 2f, w / 2f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = withAlpha(style.text, 34)
        canvas.drawRoundRect(rect, w / 2f, w / 2f, paint)
        paint.style = Paint.Style.FILL

        val left = w * 0.28f
        val right = w * 0.72f
        val top = dp(context, 18f).toFloat()
        val bottom = h - dp(context, 18f)
        rect.set(left, top, right, bottom)
        paint.color = withAlpha(style.text, 32)
        canvas.drawRoundRect(rect, (right - left) / 2f, (right - left) / 2f, paint)
        val level = bottom - (bottom - top) * progress
        rect.set(left, level, right, bottom)
        paint.color = style.accent
        canvas.drawRoundRect(rect, (right - left) / 2f, (right - left) / 2f, paint)
        paint.color = withAlpha(Color.WHITE, 210)
        canvas.drawCircle(w / 2f, level, dp(context, 9f).toFloat(), paint)
        text.typeface = style.typeface
        text.textSize = sp(context, 9f)
        text.color = style.text
        text.textAlign = Paint.Align.CENTER
        canvas.drawText((progress * 100).roundToInt().toString() + "%", w / 2f, h - dp(context, 5f), text)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (style == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                update(event.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                update(event.y)
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun update(y: Float) {
        val top = dp(context, 18f).toFloat()
        val bottom = height - dp(context, 18f).toFloat()
        progress = 1f - (y - top) / (bottom - top)
        onProgressChanged?.invoke(progress)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/** The full-screen notification card stack. */
class NotificationShadeView(context: Context) : FrameLayout(context) {

    var style: SystemUiStyle? = null
        set(value) {
            field = value
            rebuild()
        }
    var onClose: (() -> Unit)? = null
    var onOpenApp: ((String) -> Unit)? = null

    private val historyListener: () -> Unit = { post { rebuild() } }
    private val activeListener: () -> Unit = { post { rebuild() } }
    private val clock = Handler(Looper.getMainLooper())
    private var timeView: TextView? = null
    private var dateView: TextView? = null
    private val tick = object : Runnable {
        override fun run() {
            updateClock()
            clock.postDelayed(this, 30_000L)
        }
    }

    init {
        isClickable = true
        setOnClickListener { onClose?.invoke() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        NotificationHistory.addChangeListener(historyListener)
        PrismNotificationListener.addActiveListener(activeListener)
        clock.removeCallbacks(tick)
        clock.post(tick)
        rebuild()
    }

    override fun onDetachedFromWindow() {
        clock.removeCallbacks(tick)
        NotificationHistory.removeChangeListener(historyListener)
        PrismNotificationListener.removeActiveListener(activeListener)
        super.onDetachedFromWindow()
    }

    private fun updateClock() {
        val now = Date()
        timeView?.text = SimpleDateFormat("H:mm", Locale.getDefault()).format(now)
        dateView?.text = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now)
    }

    private fun rebuild() {
        val style = style ?: return
        removeAllViews()
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                withAlpha(style.background, 248),
                withAlpha(blend(style.background, style.accent, 0.18f), 252),
            ),
        ).apply {
            cornerRadius = 0f
        }
        setPadding(0, 0, 0, 0)

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            setOnClickListener { onClose?.invoke() }
            clipToPadding = false
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18f), dp(context, 28f), dp(context, 18f), dp(context, 30f))
            setOnClickListener { onClose?.invoke() }
        }
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val glass = style.spec.shadeStyle == "glass"
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (glass) {
            timeView = label(context, "9:41", 42f, style.text, bold = true).apply {
                typeface = Typeface.create(style.typeface, Typeface.NORMAL)
            }
            dateView = label(context, "Today", 13f, style.muted)
            titles.addView(timeView)
            titles.addView(dateView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(context, 2f) })
        } else {
            timeView = label(
                context,
                when (style.spec.shadeStyle) {
                    "terminal" -> "NOTIFICATIONS // 9:41"
                    "tiles" -> "NOTIFICATIONS"
                    "paper" -> "Notifications"
                    "grid" -> "SYSTEM / NOTICES"
                    "clay" -> "Notifications"
                    else -> "Notifications"
                },
                24f,
                style.text,
                bold = true,
            )
            titles.addView(timeView)
        }
        header.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "Done"
            textSize = 14f
            setTextColor(style.accent)
            setPadding(dp(context, 12f), dp(context, 8f), 0, dp(context, 8f))
            setOnClickListener { onClose?.invoke() }
        })
        content.addView(header)

        val active = PrismNotificationListener.active()
        val records = if (active.isEmpty()) NotificationHistory.search("", 12) else active.take(12)
        val live = active.isNotEmpty()
        content.addView(label(
            context,
            if (live) "LIVE" else "RECENT",
            10f,
            style.faint,
            bold = true,
        ).apply {
            letterSpacing = 0.12f
            setPadding(0, dp(context, 22f), 0, dp(context, 8f))
        })

        if (records.isEmpty()) {
            content.addView(emptyCard(style))
        } else {
            records.forEach { record -> content.addView(card(record, style)) }
        }

        content.addView(TextView(context).apply {
            text = if (PrismNotificationListener.isEnabled(context)) {
                "Shade · " + edgeLabel(style.spec.shadeEdge) +
                    "   ·   Controls · " + edgeLabel(style.spec.quickEdge)
            } else {
                "Enable notification access to fill this shade."
            }
            textSize = 11f
            setTextColor(style.muted)
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 24f), 0, dp(context, 4f))
        })
    }

    private fun edgeLabel(edge: String): String = when (edge) {
        "top" -> "top edge"
        "bottom" -> "bottom edge"
        else -> "Prism strip"
    }

    private fun emptyCard(style: SystemUiStyle): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18f), dp(context, 22f), dp(context, 18f), dp(context, 22f))
            background = shapeDrawable(
                withAlpha(style.surface, 220),
                style.cardRadius,
                1,
                withAlpha(style.text, 26),
            )
        }
        card.addView(label(context, "Nothing here yet", 18f, style.text, bold = true))
        card.addView(label(
            context,
            "Prism only shows notifications it has been allowed to read. New ones arrive here.",
            12f,
            style.muted,
        ).apply { setPadding(0, dp(context, 6f), 0, 0) })
        return card
    }

    private fun card(record: NotificationHistory.Record, style: SystemUiStyle): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(context, 13f), dp(context, 13f), dp(context, 13f), dp(context, 13f))
            val radius = when (style.spec.shadeStyle) {
                "tiles", "terminal", "grid" -> dp(context, 2f)
                "clay" -> dp(context, 20f)
                "paper" -> dp(context, 6f)
                else -> style.cardRadius
            }
            background = shapeDrawable(
                withAlpha(style.surface, if (style.spec.shadeStyle == "glass") 220 else 246),
                radius,
                if (style.spec.shadeStyle == "grid") dp(context, 1f) else 0,
                withAlpha(style.accent, 150),
            )
            isClickable = true
            setOnClickListener {
                onOpenApp?.invoke(record.packageName)
                onClose?.invoke()
            }
        }
        val icon = ImageView(context).apply {
            setImageDrawable(runCatching {
                context.packageManager.getApplicationIcon(record.packageName)
            }.getOrNull())
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        card.addView(icon, LinearLayout.LayoutParams(dp(context, 30f), dp(context, 30f)).apply {
            topMargin = dp(context, 1f)
            rightMargin = dp(context, 11f)
        })
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(label(context, record.appLabel.ifBlank { record.packageName }, 11f, style.muted, bold = true)
            .apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(label(
            context,
            DateUtils.getRelativeTimeSpanString(record.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                .toString(),
            10f,
            style.faint,
        ))
        body.addView(top)
        if (record.title.isNotBlank()) {
            body.addView(label(context, record.title, 14f, style.text, bold = true).apply {
                setPadding(0, dp(context, 3f), 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        if (record.text.isNotBlank()) {
            body.addView(label(context, record.text, 12f, style.muted).apply {
                setPadding(0, dp(context, 2f), 0, 0)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        card.addView(body, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return card.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(context, 8f) }
        }
    }
}

/** The bottom control sheet. */
class QuickSettingsView(context: Context) : FrameLayout(context) {

    var style: SystemUiStyle? = null
        set(value) {
            field = value
            rebuild()
        }
    var onClose: (() -> Unit)? = null

    private var torchOn = false
    private var brightnessWritePrompted = false
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val camera by lazy { context.getSystemService(CameraManager::class.java) }

    init {
        isClickable = true
    }

    private fun rebuild() {
        val style = style ?: return
        removeAllViews()
        val displayHeight = resources.displayMetrics.heightPixels
        val scrim = View(context).apply {
            setBackgroundColor(withAlpha(Color.BLACK, 82))
            setOnClickListener { onClose?.invoke() }
        }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val sheet = ScrollView(context).apply {
            isFillViewport = false
            clipToPadding = false
            background = topRoundedDrawable(
                withAlpha(style.surface, 250),
                if (style.spec.quickStyle == "terminal" || style.spec.quickStyle == "tiles") dp(context, 2f) else dp(context, 26f),
            )
            setOnClickListener { }
            isClickable = true
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16f), dp(context, 8f), dp(context, 16f), dp(context, 28f))
            isClickable = true
        }
        sheet.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(context, 12f)
        })
        addView(sheet, LayoutParams(
            LayoutParams.MATCH_PARENT,
            (displayHeight * 0.82f).toInt(),
            Gravity.BOTTOM,
        ))

        val grabber = View(context).apply {
            background = shapeDrawable(withAlpha(style.text, 90), dp(context, 3f))
        }
        content.addView(grabber, LinearLayout.LayoutParams(dp(context, 42f), dp(context, 5f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(context, 4f)
            bottomMargin = dp(context, 12f)
        })

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(
                context,
                if (style.spec.quickStyle == "terminal") "CONTROL /" else "Controls",
                23f,
                style.text,
                bold = true,
            ))
            addView(label(
                context,
                when {
                    PrismKiosk.isEnabled(context) -> "Prism kiosk · system bars off"
                    PrismKiosk.isOverlayEnabled(context) -> "Prism overlay · status bar covered"
                    else -> "Tap a control to change it"
                },
                10f,
                style.muted,
            ))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (PrismKiosk.isOverlayEnabled(context)) {
            header.addView(TextView(context).apply {
                text = "Exit shell"
                textSize = 12f
                setTextColor(style.muted)
                setPadding(dp(context, 10f), dp(context, 10f), dp(context, 4f), dp(context, 10f))
                setOnClickListener {
                    PrismKiosk.disableOverlay(context)
                        .onSuccess { onClose?.invoke() }
                        .onFailure {
                            android.widget.Toast.makeText(
                                context,
                                it.message ?: "Overlay shell could not be disarmed.",
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                        }
                }
            })
        }
        header.addView(TextView(context).apply {
            text = "Done"
            textSize = 14f
            setTextColor(style.accent)
            setPadding(dp(context, 12f), dp(context, 10f), 0, dp(context, 10f))
            setOnClickListener { onClose?.invoke() }
        })
        content.addView(header)

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(context, 12f), 0, 0)
        }
        topRow.addView(connectivityCard(style), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(context, 8f)
        })
        topRow.addView(focusCard(style), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.78f))
        content.addView(topRow)

        content.addView(label(context, "LEVELS", 10f, style.faint, bold = true).apply {
            letterSpacing = 0.12f
            setPadding(0, dp(context, 22f), 0, dp(context, 8f))
        })
        content.addView(levelsCard(style))

        content.addView(label(context, "SHORTCUTS", 10f, style.faint, bold = true).apply {
            letterSpacing = 0.12f
            setPadding(0, dp(context, 22f), 0, dp(context, 8f))
        })
        content.addView(shortcutGrid(style))

        content.addView(TextView(context).apply {
            text = when {
                PrismKiosk.isEnabled(context) ->
                    "The real status bar and shade are disabled. Exit kiosk in System UI setup."
                PrismKiosk.isOverlayEnabled(context) ->
                    "Prism is covering the status bar. Tap Exit shell above to stop."
                else ->
                    "Overlay shell and kiosk are off; these panels are a preview. Enable a shell " +
                        "in System UI setup."
            }
            textSize = 11f
            setTextColor(style.muted)
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 20f), 0, 0)
        })
    }

    private fun connectivityCard(style: SystemUiStyle): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 12f), dp(context, 12f), dp(context, 12f), dp(context, 12f))
            background = moduleBackground(style)
        }
        card.addView(label(context, if (style.spec.quickStyle == "terminal") "NET" else "Network", 11f, style.muted, bold = true))
        val rows = listOf(
            listOf(
                Triple("Wi-Fi", wifiEnabled(), { openWifi() }),
                Triple("Bluetooth", bluetoothEnabled(), { openBluetooth() }),
            ),
            listOf(
                Triple("Airplane", false, { openAirplane() }),
                Triple("Data", false, { openData() }),
            ),
        )
        rows.forEach { row ->
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(context, 8f), 0, 0)
            }
            row.forEach { (name, active, action) ->
                line.addView(toggleCell(name, active, style, action), LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { rightMargin = dp(context, 4f) })
            }
            card.addView(line)
        }
        return card
    }

    private fun focusCard(style: SystemUiStyle): View {
        val enabled = dndEnabled()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(context, 10f), dp(context, 12f), dp(context, 10f), dp(context, 12f))
            background = moduleBackground(style)
            isClickable = true
            setOnClickListener { toggleDnd() }
            addView(label(context, "Focus", 11f, style.muted, bold = true))
            addView(TextView(context).apply {
                text = if (style.spec.quickStyle == "terminal") "[DND]" else "☾"
                textSize = 26f
                gravity = Gravity.CENTER
                setTextColor(if (enabled) style.onAccent else style.text)
                background = shapeDrawable(
                    if (enabled) style.accent else withAlpha(style.text, 26),
                    if (style.spec.quickStyle in setOf("tiles", "terminal", "grid")) dp(context, 6f) else dp(context, 30f),
                )
            }, LinearLayout.LayoutParams(dp(context, 58f), dp(context, 58f)).apply {
                topMargin = dp(context, 12f)
                bottomMargin = dp(context, 8f)
            })
            addView(label(
                context,
                if (enabled) "Do Not Disturb" else "Off",
                10f,
                if (enabled) style.accent else style.muted,
                bold = enabled,
            ))
        }
    }

    private fun levelsCard(style: SystemUiStyle): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(context, 14f), dp(context, 12f), dp(context, 14f), dp(context, 12f))
            background = moduleBackground(style)
        }
        val maximum = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
        val current = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8
        val volume = VerticalSliderView(context).apply {
            this.style = style
            progress = if (maximum > 0) current.toFloat() / maximum else 0.5f
            onProgressChanged = { fraction ->
                val target = (fraction * maximum).roundToInt().coerceIn(0, maximum)
                runCatching { audio?.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
            }
        }
        val brightness = VerticalSliderView(context).apply {
            this.style = style
            progress = brightnessValue()
            onProgressChanged = { fraction -> setBrightness(fraction) }
        }
        card.addView(sliderColumn("Volume", volume, style), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(sliderColumn("Brightness", brightness, style), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return card
    }

    private fun sliderColumn(name: String, slider: VerticalSliderView, style: SystemUiStyle): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(slider)
            addView(label(context, name, 10f, style.muted), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(context, 6f) })
        }

    private fun shortcutGrid(style: SystemUiStyle): View {
        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 12f), dp(context, 12f), dp(context, 12f), dp(context, 12f))
            background = moduleBackground(style)
        }
        val rows = listOf(
            listOf(
                Triple("Flashlight", "☀", { toggleFlashlight() }),
                Triple("Rotate", "↻", { toggleRotation() }),
                Triple("Battery", "▣", { openBattery() }),
            ),
            listOf(
                Triple("Camera", "◉", { openCamera() }),
                Triple("Network", "≋", { openWifi() }),
                Triple("Settings", "⚙", { openSettings() }),
            ),
        )
        rows.forEachIndexed { index, row ->
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                if (index > 0) setPadding(0, dp(context, 12f), 0, 0)
            }
            row.forEach { (name, glyph, action) ->
                line.addView(shortcutTile(name, glyph, style, action), LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ))
            }
            grid.addView(line)
        }
        return grid
    }

    private fun shortcutTile(name: String, glyph: String, style: SystemUiStyle, action: () -> Unit): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            setOnClickListener { action() }
            addView(TextView(context).apply {
                text = glyph
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(style.text)
                background = shapeDrawable(
                    withAlpha(style.surfaceStrong, 235),
                    if (style.spec.quickStyle in setOf("tiles", "terminal", "grid")) dp(context, 8f) else dp(context, 24f),
                    1,
                    withAlpha(style.text, 28),
                )
            }, LinearLayout.LayoutParams(dp(context, 46f), dp(context, 46f)))
            addView(label(context, name, 9f, style.muted).apply {
                setPadding(0, dp(context, 4f), 0, 0)
            })
        }

    private fun toggleCell(name: String, active: Boolean, style: SystemUiStyle, action: () -> Unit): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            setOnClickListener { action() }
            addView(TextView(context).apply {
                text = when (name) {
                    "Wi-Fi" -> "Wi"
                    "Bluetooth" -> "BT"
                    "Airplane" -> "✈"
                    else -> "LTE"
                }
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(if (active) style.onAccent else style.text)
                background = shapeDrawable(
                    if (active) style.accent else withAlpha(style.text, 24),
                    if (style.spec.quickStyle in setOf("tiles", "terminal", "grid")) dp(context, 6f) else dp(context, 28f),
                )
            }, LinearLayout.LayoutParams(dp(context, 46f), dp(context, 46f)))
            addView(label(context, name, 9f, style.muted).apply {
                setPadding(0, dp(context, 3f), 0, 0)
            })
        }

    private fun moduleBackground(style: SystemUiStyle): GradientDrawable = shapeDrawable(
        withAlpha(style.surface, if (style.spec.quickStyle == "glass") 220 else 246),
        when (style.spec.quickStyle) {
            "tiles", "terminal", "grid" -> dp(context, 3f)
            "clay" -> dp(context, 24f)
            else -> style.cardRadius
        },
        if (style.spec.quickStyle == "grid") dp(context, 1f) else 0,
        withAlpha(style.accent, 150),
    )

    private fun wifiEnabled(): Boolean = runCatching {
        context.getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled == true
    }.getOrDefault(false)

    private fun bluetoothEnabled(): Boolean = runCatching {
        android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.isEnabled == true
    }.getOrDefault(false)

    private fun dndEnabled(): Boolean = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrDefault(false)

    private fun openWifi() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        open(intent)
    }

    private fun openBluetooth() = open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    private fun openAirplane() = open(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
    private fun openData() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
        }
        open(intent)
    }

    private fun openBattery() = open(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
    private fun openCamera() = open(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
    private fun openSettings() {
        val intent = Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        open(intent)
    }

    private fun open(intent: Intent) {
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onClose?.invoke()
        }.onFailure {
            toast("That screen is not available in this build.")
        }
    }

    private fun toggleDnd() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.isNotificationPolicyAccessGranted) {
            open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return
        }
        val next = if (manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        } else {
            NotificationManager.INTERRUPTION_FILTER_ALL
        }
        runCatching { manager.setInterruptionFilter(next) }
        rebuild()
    }

    private fun toggleFlashlight() {
        val manager = camera ?: return
        runCatching {
            val id = manager.cameraIdList.firstOrNull { cameraId ->
                manager.getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: error("No flash")
            manager.setTorchMode(id, !torchOn)
            torchOn = !torchOn
        }.onFailure {
            toast("Flashlight needs camera permission for Prism.")
        }
    }

    private fun toggleRotation() {
        val resolver = context.contentResolver
        val current = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0)
        if (!Settings.System.canWrite(context)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:" + context.packageName),
            )
            open(intent)
            return
        }
        runCatching {
            Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, if (current == 1) 0 else 1)
        }
        rebuild()
    }

    private fun brightnessValue(): Float = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
    }.getOrDefault(0.5f).coerceIn(0f, 1f)

    private fun setBrightness(fraction: Float) {
        if (!Settings.System.canWrite(context)) {
            if (!brightnessWritePrompted) {
                brightnessWritePrompted = true
                val intent = Intent(
                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + context.packageName),
                )
                open(intent)
            }
            return
        }
        runCatching {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                (fraction.coerceIn(0f, 1f) * 255).roundToInt(),
            )
        }
    }

    private fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
