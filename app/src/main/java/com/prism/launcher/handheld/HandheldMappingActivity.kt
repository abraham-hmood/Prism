package com.prism.launcher.handheld

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.prism.launcher.PrismBaseActivity
import kotlin.math.hypot

/**
 * Where a handheld button acts on the screen, chosen by dragging it there.
 *
 * ## Why a whole activity rather than a dialog
 *
 * The answer is a position on a full screen, so the canvas has to be a full screen. A dialog would
 * ask the user to place a point inside a box that is not the shape of the thing the point is for.
 *
 * ## The three editors in one canvas
 *
 * A button is one icon. A stick is one icon plus a ring, and pinching changes the ring: the radius is
 * the area the stick may travel in, which is what a game reads as "how far". The D-pad is four icons,
 * one per direction, because that is the hardware. The kind comes from [HandheldKey.kind], so the
 * screen never has to ask which editor to show.
 *
 * Positions are stored as fractions of the canvas, never pixels. A mapping made in portrait still
 * lands where it was put when the game runs in landscape.
 */
class HandheldMappingActivity : PrismBaseActivity() {

    companion object {
        const val EXTRA_KEY = "handheld_key"

        fun intent(context: Context, key: HandheldKey): Intent =
            Intent(context, HandheldMappingActivity::class.java).putExtra(EXTRA_KEY, key.id)
    }

    private var key: HandheldKey? = null
    private var target: HandheldTarget = HandheldTarget.Unmapped
    private lateinit var canvasView: MappingCanvas
    private lateinit var hint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val id = intent?.getStringExtra(EXTRA_KEY).orEmpty()
        val resolved = HandheldKeys.byId(id) ?: HandheldMap.load().firstOrNull { it.key.id == id }?.key
        if (resolved == null) {
            finish()
            return
        }
        key = resolved
        target = HandheldMap.binding(resolved)?.target ?: HandheldTarget.Unmapped

        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#101014"))
        }

        // ── The bar ──────────────────────────────────────────────────────────
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        bar.addView(TextView(this).apply {
            text = "Map " + resolved.label
            textSize = 18f
            setTextColor(Color.WHITE)
            isSingleLine = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        fun action(label: String, colour: Int, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(colour)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { onClick() }
        }

        bar.addView(action("Clear", Color.parseColor("#FF8A8A")) {
            target = HandheldTarget.Unmapped
            canvasView.load(resolved, target)
            hint.text = "Cleared. This key will do nothing until it is placed."
        })
        bar.addView(action("Cancel", Color.parseColor("#B9B9C6")) { finish() })
        bar.addView(action("Save", Color.parseColor("#7C9EFF")) {
            HandheldMap.setTarget(resolved, canvasView.currentTarget())
            finish()
        })
        root.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        hint = TextView(this).apply {
            text = when (resolved.kind) {
                HandheldKey.Kind.STICK ->
                    "Drag the icon to the middle of the area the stick should move. Pinch to change " +
                        "how far it reaches."
                HandheldKey.Kind.DPAD ->
                    "Drag each of the four arrows to where that direction should act."
                else ->
                    "Drag the icon to the place on the screen this button should press."
            }
            textSize = 12f
            setTextColor(Color.parseColor("#8A8A99"))
            setPadding(dp(16), 0, dp(16), dp(10))
        }
        root.addView(hint, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        canvasView = MappingCanvas(this).apply { load(resolved, target) }
        root.addView(canvasView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))

        setContentView(root)
    }

    /**
     * The canvas: a grid, the handle or handles, and the pinch state.
     *
     * Everything is a fraction of the view, so the editor can be rotated or resized under the user's
     * finger and nothing that was placed moves relative to the screen it describes.
     */
    private class MappingCanvas(context: Context) : View(context) {

        private class Handle(
            val id: String,
            val label: String?,
            var x: Float,
            var y: Float,
            var direction: HandheldKey.Direction? = null,
        )

        private val handles = ArrayList<Handle>()
        private var key: HandheldKey? = null
        private var radius = 0.12f
        private var dragging: Handle? = null
        private var dragOffsetX = 0f
        private var dragOffsetY = 0f

        private val density = resources.displayMetrics.density
        private fun dp(value: Int) = value * density

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1C1C24")
            strokeWidth = 1f
            style = Paint.Style.STROKE
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#557C9EFF")
            strokeWidth = dp(2).toFloat()
            style = Paint.Style.STROKE
        }
        private val ringFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#167C9EFF")
            style = Paint.Style.FILL
        }
        private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D97C9EFF")
            style = Paint.Style.FILL
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = dp(2).toFloat()
            style = Paint.Style.STROKE
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textAlign = Paint.Align.CENTER
            textSize = dp(14).toFloat()
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        private val centrePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#66FFFFFF")
            style = Paint.Style.FILL
        }

        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (key?.kind != HandheldKey.Kind.STICK) return false
                radius = (radius * detector.scaleFactor).coerceIn(0.04f, 0.6f)
                invalidate()
                return true
            }
        })

        /** Rebuilds the handles from a saved target, so the editor always opens where it was left. */
        fun load(key: HandheldKey, target: HandheldTarget) {
            this.key = key
            handles.clear()
            when (target) {
                is HandheldTarget.Tap -> {
                    val spot = target.spot
                    handles += Handle("point", key.short, spot.x, spot.y)
                }
                is HandheldTarget.Stick -> {
                    radius = target.clampedRadius
                    val spot = target.spot
                    handles += Handle("point", key.short, spot.x, spot.y)
                }
                is HandheldTarget.Dpad -> {
                    val defaults = mapOf(
                        HandheldKey.Direction.UP to Spot(0.5f, 0.35f),
                        HandheldKey.Direction.DOWN to Spot(0.5f, 0.65f),
                        HandheldKey.Direction.LEFT to Spot(0.35f, 0.5f),
                        HandheldKey.Direction.RIGHT to Spot(0.65f, 0.5f),
                    )
                    HandheldKey.Direction.entries.forEach { direction ->
                        val spot = target.spot(direction) ?: defaults.getValue(direction)
                        handles += Handle(
                            direction.name.lowercase(),
                            direction.name.take(1),
                            spot.x,
                            spot.y,
                            direction,
                        )
                    }
                }
                HandheldTarget.Unmapped -> {
                    // A cleared key opens with its handle in the middle rather than with no handle
                    // at all: there has to be something to pick up.
                    handles += Handle("point", key.short, 0.5f, 0.5f)
                }
            }
            invalidate()
        }

        /** What the current arrangement means, in the same shapes the store keeps. */
        fun currentTarget(): HandheldTarget {
            val resolved = key ?: return HandheldTarget.Unmapped
            return when (resolved.kind) {
                HandheldKey.Kind.STICK -> {
                    val handle = handles.firstOrNull() ?: return HandheldTarget.Unmapped
                    HandheldTarget.Stick(handle.x, handle.y, radius)
                }
                HandheldKey.Kind.DPAD -> HandheldTarget.Dpad(
                    up = handles.firstOrNull { it.direction == HandheldKey.Direction.UP }?.let { Spot(it.x, it.y) },
                    down = handles.firstOrNull { it.direction == HandheldKey.Direction.DOWN }?.let { Spot(it.x, it.y) },
                    left = handles.firstOrNull { it.direction == HandheldKey.Direction.LEFT }?.let { Spot(it.x, it.y) },
                    right = handles.firstOrNull { it.direction == HandheldKey.Direction.RIGHT }?.let { Spot(it.x, it.y) },
                )
                else -> {
                    val handle = handles.firstOrNull() ?: return HandheldTarget.Unmapped
                    HandheldTarget.Tap(handle.x, handle.y)
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // The grid is a reminder that this is the whole screen and not a preview box.
            val step = width / 12f
            var x = step
            while (x < width) {
                canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
                x += step
            }
            var y = step
            while (y < height) {
                canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
                y += step
            }

            if (key?.kind == HandheldKey.Kind.STICK) {
                val handle = handles.firstOrNull()
                if (handle != null) {
                    val cx = handle.x * width
                    val cy = handle.y * height
                    val reach = radius * width
                    canvas.drawCircle(cx, cy, reach, ringFill)
                    canvas.drawCircle(cx, cy, reach, ringPaint)
                    canvas.drawCircle(cx, cy, dp(4), centrePaint)
                }
            }

            val handleRadius = dp(26)
            for (handle in handles) {
                val cx = handle.x * width
                val cy = handle.y * height
                canvas.drawCircle(cx, cy, handleRadius, handleFill)
                canvas.drawCircle(cx, cy, handleRadius, handleStroke)
                val text = handle.label ?: "?"
                canvas.drawText(text, cx, cy + labelPaint.textSize / 3f, labelPaint)
                // A D-pad handle also says which way it is, because four identical circles would not.
                if (handle.direction != null) {
                    val path = Path()
                    val tip = dp(40).toFloat() + handleRadius
                    when (handle.direction) {
                        HandheldKey.Direction.UP -> {
                            path.moveTo(cx, cy - tip)
                            path.lineTo(cx - dp(7), cy - tip + dp(12))
                            path.lineTo(cx + dp(7), cy - tip + dp(12))
                        }
                        HandheldKey.Direction.DOWN -> {
                            path.moveTo(cx, cy + tip)
                            path.lineTo(cx - dp(7), cy + tip - dp(12))
                            path.lineTo(cx + dp(7), cy + tip - dp(12))
                        }
                        HandheldKey.Direction.LEFT -> {
                            path.moveTo(cx - tip, cy)
                            path.lineTo(cx - tip + dp(12), cy - dp(7))
                            path.lineTo(cx - tip + dp(12), cy + dp(7))
                        }
                        HandheldKey.Direction.RIGHT -> {
                            path.moveTo(cx + tip, cy)
                            path.lineTo(cx + tip - dp(12), cy - dp(7))
                            path.lineTo(cx + tip - dp(12), cy + dp(7))
                        }
                        else -> Unit
                    }
                    path.close()
                    canvas.drawPath(path, handleFill)
                }
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val hit = hitTest(event.x, event.y)
                    if (hit != null) {
                        dragging = hit
                        dragOffsetX = hit.x * width - event.x
                        dragOffsetY = hit.y * height - event.y
                        return true
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val handle = dragging ?: return true
                    // A second finger means a pinch, not two drags: the stick's area would fight the
                    // position otherwise, and the position is the thing the user is placing.
                    if (!scaleDetector.isInProgress) {
                        handle.x = ((event.x + dragOffsetX) / width).coerceIn(0f, 1f)
                        handle.y = ((event.y + dragOffsetY) / height).coerceIn(0f, 1f)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = null
                    return true
                }
            }
            return true
        }

        private fun hitTest(x: Float, y: Float): Handle? {
            val reach = dp(34).toFloat()
            var best: Handle? = null
            var bestDistance = reach
            for (handle in handles) {
                val distance = hypot(handle.x * width - x, handle.y * height - y)
                if (distance <= bestDistance) {
                    bestDistance = distance
                    best = handle
                }
            }
            return best
        }
    }
}
