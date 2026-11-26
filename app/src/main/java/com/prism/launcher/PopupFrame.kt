package com.prism.launcher

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.roundToInt

/**
 * Minimal move/resize affordances for Prism's floating windows.
 *
 * The Sam chat and drawer use ordinary floating Activities rather than freeform windows, so
 * Android does not provide a caption or resize frame. The popup supplies its own: a slim grip
 * (not a title) moves the window, and a corner grip resizes it. Both controls are deliberately
 * transparent where they do not draw so the content underneath is still visible.
 */
object PopupFrame {

    fun install(activity: Activity, root: ViewGroup, resizeFromTop: Boolean = false) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Float) = (value * density).roundToInt()
        fun dpf(value: Float) = value * density

        val mover = object : View(activity) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(145, 92, 92, 100)
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val half = width * 0.31f
                val middle = height / 2f
                canvas.drawRoundRect(
                    width / 2f - half,
                    middle - dpf(2f),
                    width / 2f + half,
                    middle + dpf(2f),
                    dpf(2f),
                    dpf(2f),
                    paint,
                )
            }
        }.apply {
            contentDescription = "Move pop-up"
            isClickable = true
            elevation = dp(24f).toFloat()
            setOnTouchListener(WindowTouch(activity, root, resize = false, fromTop = false))
        }
        root.addView(
            mover,
            FrameLayout.LayoutParams(
                dp(54f),
                dp(24f),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = dp(2f) },
        )

        val resizer = object : View(activity) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(155, 92, 92, 100)
                style = Paint.Style.STROKE
                strokeWidth = dpf(2f)
                strokeCap = Paint.Cap.ROUND
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val inset = dpf(7f)
                if (resizeFromTop) {
                    canvas.drawLine(inset, inset, width - inset, inset, paint)
                    canvas.drawLine(inset, inset, inset, height - inset, paint)
                } else {
                    canvas.drawLine(width - inset, height - inset * 2f, width - inset, height - inset, paint)
                    canvas.drawLine(width - inset * 2f, height - inset, width - inset, height - inset, paint)
                }
            }
        }.apply {
            contentDescription = "Resize pop-up"
            isClickable = true
            elevation = dp(24f).toFloat()
            setOnTouchListener(WindowTouch(activity, root, resize = true, fromTop = resizeFromTop))
        }
        root.addView(
            resizer,
            FrameLayout.LayoutParams(
                dp(30f),
                dp(30f),
                (if (resizeFromTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.END,
            ).apply {
                marginEnd = dp(3f)
                if (resizeFromTop) topMargin = dp(2f) else bottomMargin = dp(3f)
            },
        )
    }

    /**
     * One drag implementation for both grips. Starting a drag converts the floating window from
     * CENTER gravity to absolute TOP|START coordinates once, so subsequent deltas move intuitively.
     */
    private class WindowTouch(
        private val activity: Activity,
        private val root: ViewGroup,
        private val resize: Boolean,
        private val fromTop: Boolean,
    ) : View.OnTouchListener {

        private val density = activity.resources.displayMetrics.density
        private val minWidth = (300f * density).roundToInt()
        private val minHeight = (380f * density).roundToInt()
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var startWidth = 0
        private var startHeight = 0

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (root.width <= 0 || root.height <= 0) return false
                    val location = IntArray(2)
                    root.getLocationOnScreen(location)
                    val attributes = activity.window.attributes
                    attributes.gravity = Gravity.TOP or Gravity.START
                    attributes.x = location[0]
                    attributes.y = location[1]
                    activity.window.attributes = attributes

                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = location[0]
                    startY = location[1]
                    startWidth = root.width
                    startHeight = root.height
                    root.parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val attributes = activity.window.attributes
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    val screenWidth = activity.resources.displayMetrics.widthPixels
                    val screenHeight = activity.resources.displayMetrics.heightPixels

                    if (!resize) {
                        attributes.x = (startX + dx).coerceIn(
                            0,
                            (screenWidth - startWidth).coerceAtLeast(0),
                        )
                        attributes.y = (startY + dy).coerceIn(
                            0,
                            (screenHeight - startHeight).coerceAtLeast(0),
                        )
                    } else if (fromTop) {
                        val height = (startHeight - dy).coerceAtLeast(minHeight)
                        attributes.height = height
                        attributes.y = (startY + startHeight - height).coerceAtLeast(0)
                    } else {
                        attributes.width = (startWidth + dx).coerceIn(
                            minWidth,
                            (screenWidth - startX).coerceAtLeast(minWidth),
                        )
                        attributes.height = (startHeight + dy).coerceIn(
                            minHeight,
                            (screenHeight - startY).coerceAtLeast(minHeight),
                        )
                    }
                    activity.window.attributes = attributes
                    root.requestLayout()
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    root.parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return false
        }
    }
}
