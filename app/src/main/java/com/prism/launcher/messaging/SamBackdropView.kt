package com.prism.launcher.messaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.prism.launcher.sam.SamSkin
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The dark room Sam stands in, behind her conversation and behind a call.
 *
 * Three layers, in this order: a deep blue-to-black gradient, her rendered body, and a vignette
 * with a scrim on the text side. The scrim is what makes white message text readable over a lit
 * figure; without it the bubbles have to be nearly opaque, which turns the glass back into a card.
 *
 * ## The three modes
 *
 * CONVERSATION puts her to the right and dims her, so the transcript owns the middle of the
 * screen. MODEL_ONLY and CALL put her in the centre and light her fully, because in those two
 * states she is the subject rather than the setting.
 *
 * Rendering happens on a worker thread and arrives as an invalidation, so opening a conversation
 * is never blocked on a mesh.
 *
 * ## Alone, she can be turned
 *
 * MODEL_ONLY is the one state where she is not a backdrop but the thing being looked at, so it is
 * the one state that takes touches: a drag spins her and tilts the view, a pinch leans in. The
 * gesture work is free because the cost is in the renderer, and that is handled by a single worker
 * that keeps only the newest pose: while a finger is moving, requests queue over each other and
 * intermediate poses are dropped rather than rendered. While the finger is down the pose is drawn
 * at a third of the screen, because a coarse frame that arrives now beats a sharp one that arrives
 * after the gesture ended; letting go asks for the full-resolution frame at wherever she stopped.
 */
class SamBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class Mode { CONVERSATION, MODEL_ONLY, CALL }

    var mode: Mode = Mode.CONVERSATION
        set(value) {
            if (field == value) return
            field = value
            body = null
            requested = false
            ensureBody()
            invalidate()
        }

    /** ARGB accent, kept in step with Sam's interface colour. */
    var accent: Int = 0xFF4F8BFF.toInt()
        set(value) {
            field = value
            buildShaders(width, height)
            invalidate()
        }

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    @Volatile
    private var body: Bitmap? = null
    private var requested = false
    private var requestedWidth = 0
    private var requestedHeight = 0

    // The pose the user has given her, as offsets on top of the mode's own framing: degrees of
    // turn, degrees of tilt and a multiplier on the zoom. Kept for the session, so leaving her and
    // coming back does not lose the angle they chose.
    private var turnYaw = 0f
    private var turnPitch = 0f
    private var zoomFactor = 1f

    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private val pendingFrame = AtomicReference<Frame?>(null)
    private val renderingFrame = AtomicBoolean(false)

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomFactor = (zoomFactor * detector.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
                requestInteractiveFrame()
                return true
            }
        },
    )

    init {
        bodyPaint.isDither = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        requested = false
        body = null
        buildShaders(w, h)
        ensureBody()
    }

    /**
     * The room, in the user's theme.
     *
     * The three layers are built from the selected palette rather than from constants: a wash from
     * the background to a raised tone and back, so she stands somewhere rather than on a flat fill;
     * a vignette that is shadow in a dark theme and haze in a light one; and the scrim under the
     * text, which is the background colour at partial alpha in both, because its job is to fade what
     * is behind the words toward the page and not to make them dark.
     */
    private fun buildShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val background = SamSkin.background(context)
        // The wash is the surface colour rather than the raised tint: raised is a translucent
        // overlay, so blending toward it would darken a light page instead of lifting it.
        val wash = SamSkin.surface(context)
        val dark = SamSkin.isDark(context)

        gradientPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                background,
                blend(background, wash, 0.55f),
                blend(background, wash, 0.85f),
                background,
            ),
            floatArrayOf(0f, 0.38f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
        vignettePaint.shader = RadialGradient(
            w * 0.5f, h * 0.45f, maxOf(w, h) * 0.78f,
            intArrayOf(
                Color.TRANSPARENT,
                if (dark) 0x55000000 else 0x22000000,
                if (dark) 0xB3000000.toInt() else 0x44000000,
            ),
            floatArrayOf(0.45f, 0.8f, 1f),
            Shader.TileMode.CLAMP,
        )
        scrimPaint.shader = LinearGradient(
            0f, 0f, w * 0.66f, 0f,
            intArrayOf(SamSkin.veil(context, 0xD8), SamSkin.veil(context, 0x8A), Color.TRANSPARENT),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        val accentGlow = (accent and 0x00FFFFFF) or 0x2E000000
        glowPaint.shader = RadialGradient(
            w * 0.66f, h * 0.32f, min(w, h) * 0.5f,
            intArrayOf(accentGlow, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    /** Linear mix of two ARGB colours, used only to build the backdrop wash. */
    private fun blend(from: Int, to: Int, amount: Float): Int {
        val a = 1f - amount
        return Color.argb(
            (Color.alpha(from) * a + Color.alpha(to) * amount).toInt(),
            (Color.red(from) * a + Color.red(to) * amount).toInt(),
            (Color.green(from) * a + Color.green(to) * amount).toInt(),
            (Color.blue(from) * a + Color.blue(to) * amount).toInt(),
        )
    }

    /**
     * Asks for a frame at the current size.
     *
     * Rendered below screen resolution: her body is a soft, dimmed backdrop behind text, and a
     * full-resolution z-buffered pass would cost tens of megabytes per pose for detail the scrim
     * removes anyway. The call screen asks for more because there she is the subject.
     */
    private fun ensureBody() {
        if (requested && requestedWidth == width && requestedHeight == height) return
        if (width <= 0 || height <= 0) return
        requested = true
        requestedWidth = width
        requestedHeight = height
        requestBody(frame())
    }

    /**
     * Hands a pose to the renderer, or takes it straight from the cache.
     *
     * Only one render runs at a time, and a newer pose replaces a queued one instead of joining it.
     * A drag therefore costs one frame per render the device can manage, not one per touch event.
     */
    private fun requestBody(f: Frame) {
        SamBody.cached(
            f.width, f.height, f.yaw, f.pitch, f.zoom, f.shiftX, f.shiftY,
        )?.let {
            body = it
            invalidate()
            return
        }
        pendingFrame.set(f)
        pump()
    }

    private fun pump() {
        if (!renderingFrame.compareAndSet(false, true)) return
        Thread {
            while (true) {
                val next = pendingFrame.getAndSet(null)
                if (next == null) {
                    renderingFrame.set(false)
                    // A pose can land between the empty read and the flag going down; picking it up
                    // here is what keeps the last frame of a gesture from being silently dropped.
                    if (pendingFrame.get() != null) pump()
                    return@Thread
                }
                val rendered = SamBody.render(
                    context,
                    next.width,
                    next.height,
                    next.yaw,
                    next.pitch,
                    next.zoom,
                    next.shiftX,
                    next.shiftY,
                )
                if (rendered != null) {
                    body = rendered
                    postInvalidateOnAnimation()
                }
            }
        }.apply { isDaemon = true; name = "sam-body" }.start()
    }

    // ── Turning her ────────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mode != Mode.MODEL_ONLY) return super.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The transcript behind her is invisible here, but its scroll parent would still
                // claim a vertical drag if this did not take the gesture first.
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                lastTouchY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    lastTouchX = event.x
                    lastTouchY = event.y
                    turnYaw = wrapDegrees(turnYaw + dx * TURN_PER_PIXEL)
                    turnPitch = (turnPitch + dy * TILT_PER_PIXEL).coerceIn(-MAX_PITCH, MAX_PITCH)
                    requestInteractiveFrame()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                // Let go: draw her at full size again where the gesture left her.
                requestBody(frame())
            }
        }
        return true
    }

    /** While a finger is down: a coarse frame of the new pose, now, rather than a sharp one later. */
    private fun requestInteractiveFrame() {
        requestBody(frame(INTERACTIVE_SCALE))
        invalidate()
    }

    private fun wrapDegrees(value: Float): Float {
        var degrees = value % 360f
        if (degrees > 180f) degrees -= 360f
        if (degrees < -180f) degrees += 360f
        return degrees
    }

    private fun quantize(value: Float, step: Float): Float = (value / step).roundToInt() * step

    /**
     * One framing of her, in render-buffer pixels.
     *
     * The poses are read off the reference screens. In a conversation she is larger than the
     * screen and pushed right, so her head clears the header and her legs run off behind the
     * composer. A call is the opposite: the whole figure has to fit between the name at the top
     * and the two buttons at the bottom. Showing her alone sits between the two, with the crown of
     * her head just under the header and her feet on the last row of pixels.
     */
    private class Frame(
        val width: Int,
        val height: Int,
        val yaw: Float,
        val pitch: Float,
        val zoom: Float,
        val shiftX: Float,
        val shiftY: Float,
    )

    private fun baseScale(): Float = if (mode == Mode.CALL) CALL_SCALE else SCALE

    private fun frame(scale: Float = baseScale()): Frame {
        val renderWidth = (width * scale).toInt().coerceAtLeast(64)
        val renderHeight = (height * scale).toInt().coerceAtLeast(64)
        return when (mode) {
            // Her crown at 13% of the screen, just under the header, and her legs running off
            // the bottom behind the composer. The figure is wider than the frame at this size, so
            // she is pushed right and cropped by the edge, which is how the reference uses her as
            // the right half of the composition.
            Mode.CONVERSATION -> Frame(
                renderWidth, renderHeight,
                yaw = -8f, pitch = 3f, zoom = 1.44f,
                shiftX = renderWidth * 0.24f,
                shiftY = renderHeight * 0.215f,
            )
            // The whole figure, centred, crown just under the header and feet just above the
            // navigation bar: the tallest she can stand without either end being cut off. The
            // pose is the one the user turned her to, snapped to small steps so a drag reuses
            // the same handful of frames instead of rendering a new one for every degree.
            Mode.MODEL_ONLY -> Frame(
                renderWidth, renderHeight,
                yaw = quantize(turnYaw, TURN_STEP),
                pitch = quantize(2f + turnPitch, TURN_STEP),
                zoom = quantize(0.95f * zoomFactor, 0.02f).coerceIn(0.35f, 6f),
                shiftX = 0f,
                shiftY = renderHeight * 0.03f,
            )
            // Crown at 21%, feet at 81%: the band between the name and the call buttons, which is
            // where the reference puts her, with her hair clear of the subtitle above it.
            Mode.CALL -> Frame(
                renderWidth, renderHeight,
                yaw = 0f, pitch = 2f, zoom = 0.8f,
                shiftX = 0f,
                shiftY = renderHeight * 0.02f,
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, gradientPaint)
        canvas.drawRect(0f, 0f, w, h, glowPaint)

        refreshCachedBody()
        val bitmap = body
        if (bitmap != null) {
            bodyPaint.alpha = 255
            canvas.drawBitmap(
                bitmap,
                android.graphics.Rect(0, 0, bitmap.width, bitmap.height),
                android.graphics.RectF(0f, 0f, w, h),
                bodyPaint,
            )
        }

        canvas.drawRect(0f, 0f, w, h, vignettePaint)
        if (mode == Mode.CONVERSATION) canvas.drawRect(0f, 0f, w * 0.66f, h, scrimPaint)
    }

    private fun refreshCachedBody() {
        if (body != null) return
        val f = frame()
        SamBody.cached(
            f.width, f.height, f.yaw, f.pitch, f.zoom, f.shiftX, f.shiftY,
        )?.let {
            body = it
            postInvalidateOnAnimation()
        }
    }

    private companion object {
        /** Conversation and model view: a soft, smeared backdrop, so a small buffer is enough. */
        const val SCALE = 0.62f

        /** A call draws her at nearly screen size, because there she is the subject. */
        const val CALL_SCALE = 0.85f

        /** While a finger is moving. Rough on purpose: it only has to keep up with the hand. */
        const val INTERACTIVE_SCALE = 0.3f

        /** Degrees of turn per pixel of travel: a full swipe across the screen is most of a turn. */
        const val TURN_PER_PIXEL = 0.25f

        /**
         * Degrees of tilt per pixel, and the tilt past which the camera looks silly. Kept modest:
         * the projection is perspective, and past roughly 20 degrees the near side of her body
         * swings far enough down the frame to read as a lean rather than a change of angle.
         */
        const val TILT_PER_PIXEL = 0.16f
        const val MAX_PITCH = 20f

        /** The pose is snapped to this many degrees, so a drag reuses cached frames. */
        const val TURN_STEP = 3f

        const val MIN_ZOOM = 0.6f
        const val MAX_ZOOM = 1.6f
    }
}
