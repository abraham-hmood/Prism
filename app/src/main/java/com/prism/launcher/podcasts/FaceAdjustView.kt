package com.prism.launcher.podcasts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Where a portrait's eyes, mouth and chin are, set by hand.
 *
 * Detection is a guess, and stylised art fools it. This shows the portrait with a marker on each point
 * the animation uses -- both eyes, the mouth (its centre, and its right corner for its width) and the
 * chin -- and the nearest marker follows a drag. What it produces replaces the detected rig and is
 * never overwritten by detection again.
 */
class FaceAdjustView(context: Context, private val bitmap: Bitmap, start: PodcastPortraits.FaceRig) : View(context) {

    /** The points as fractions of the portrait: left eye, right eye, mouth, mouth corner, chin. */
    private val points = floatArrayOf(
        start.leftEyeX, start.leftEyeY, start.rightEyeX, start.rightEyeY,
        start.mouthX, start.mouthY, start.mouthX + start.mouthWidth / 2, start.mouthY,
        start.mouthX, start.chinY,
    )
    private val labels = listOf("eye", "eye", "mouth", "width", "chin")
    private var dragging = -1
    private val box = RectF()
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(157, 78, 221) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 30f; setShadowLayer(4f, 0f, 1f, Color.BLACK) }

    fun rig(shoulders: Boolean, chest: Boolean) = PodcastPortraits.FaceRig(
        points[0], points[1], points[2], points[3], points[4], points[5],
        ((points[6] - points[4]) * 2).coerceAtLeast(0.03f), points[9], shoulders, chest, manual = true,
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w * bitmap.height / bitmap.width.toFloat()).toInt().coerceAtMost(w * 3 / 2))
    }

    override fun onDraw(canvas: Canvas) {
        val scale = minOf(width / bitmap.width.toFloat(), height / bitmap.height.toFloat())
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        box.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        canvas.drawBitmap(bitmap, null, box, null)
        for (i in 0 until 5) {
            val x = box.left + points[i * 2] * box.width()
            val y = box.top + points[i * 2 + 1] * box.height()
            canvas.drawCircle(x, y, 14f, marker)
            canvas.drawCircle(x, y, 14f, ring)
            canvas.drawText(labels[i], x + 18f, y - 10f, text)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val fx = ((event.x - box.left) / box.width()).coerceIn(0f, 1f)
        val fy = ((event.y - box.top) / box.height()).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = (0 until 5).minByOrNull { i ->
                    hypot((points[i * 2] - fx) * box.width(), (points[i * 2 + 1] - fy) * box.height())
                } ?: -1
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (dragging >= 0) {
                val dx = fx - points[dragging * 2]
                points[dragging * 2] = fx
                points[dragging * 2 + 1] = fy
                // The mouth's width handle travels with the mouth.
                if (dragging == 2) { points[6] += dx; points[7] = fy }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = -1
        }
        return true
    }
}
