package com.prism.launcher.bookcraft

import android.content.Context
import android.graphics.*
import android.widget.FrameLayout

/** The pager supplies touch tracking, velocity and settling. Draw both sides of the
 * moving sheet in crease coordinates while the following sheet stays stationary. */
internal class CurlFrame(context: Context, private val paper: Int) : FrameLayout(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var progress = 0f
    private var rtl = false

    fun position(offset: Float, reversed: Boolean) {
        rtl = reversed
        translationX = width * offset * (if (rtl) 1f else -1f)
        translationZ = -offset
        progress = (-offset).coerceIn(0f, 1f)
        alpha = if (offset >= 1f || offset <= -1f) 0f else 1f
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (progress <= 0f || width == 0 || height == 0) {
            canvas.drawColor(paper)
            super.dispatchDraw(canvas)
            return
        }
        if (progress >= 1f) return
        val fold = PageCurl(width.toFloat(), height.toFloat(), progress, rtl)
        val half = fold.span
        val radius = fold.radius.coerceAtLeast(0.1f)
        val original = canvas.save()
        canvas.translate(fold.x, fold.y)
        canvas.rotate(fold.angle)

        val front = canvas.save()
        canvas.clipRect(-half, -half, 0f, half)
        canvas.rotate(-fold.angle)
        canvas.translate(-fold.x, -fold.y)
        canvas.drawColor(paper)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(front)

        paint.shader = LinearGradient(0f, 0f, radius, 0f, 0x66000000, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, -half, radius, half, paint)
        val edge = -fold.foldWidth
        paint.shader = LinearGradient(edge-radius, 0f, edge, 0f, Color.TRANSPARENT, 0x68000000, Shader.TileMode.CLAMP)
        canvas.drawRect(edge-radius, -half, edge, half, paint)

        // Clip the reverse side to the reflected sheet, including its slanted corners.
        canvas.clipRect(edge, -half, 0f, half)
        canvas.scale(-1f, 1f)
        canvas.rotate(-fold.angle)
        canvas.translate(-fold.x, -fold.y)
        canvas.clipRect(0, 0, width, height)
        canvas.drawColor(paper)
        super.dispatchDraw(canvas)
        canvas.drawColor((paper and 0xffffff) or 0xe6000000.toInt())
        canvas.translate(fold.x, fold.y)
        canvas.rotate(fold.angle)
        canvas.scale(-1f, 1f)
        paint.shader = LinearGradient(edge, 0f, 0f, 0f,
            intArrayOf(0x55000000, 0x12ffffff, 0x55ffffff, 0x66000000),
            floatArrayOf(0f, 0.35f, 0.78f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(edge, -half, 0f, half, paint)
        canvas.restoreToCount(original)
    }
}
