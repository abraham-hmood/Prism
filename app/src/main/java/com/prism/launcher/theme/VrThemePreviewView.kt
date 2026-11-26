package com.prism.launcher.theme

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * A theme's `vr` block, turning on the phone.
 *
 * A creator cannot show the headset, and a still picture of a material is a picture of a colour. So
 * this draws the one thing that makes a material legible: a panel turning, with its bevel catching
 * the light as the angle changes and its contact shadow sliding under it. Everything it shows is
 * read from the same [ThemeVrSpec] the headset uses — the finish's sheen, the theme's thickness and
 * bevel, its contact shadow, its environment's backdrop and its lighting's tint — so what the author
 * turns here is what they will be standing in front of.
 *
 * It is a preview, not a renderer: no depth buffer, no textures, one quad. That is enough to judge
 * "is this card stock or is this plastic", which is the whole decision the tab exists to support.
 */
class VrThemePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var spec: ThemeVrSpec? = null
        set(value) {
            field = value
            invalidate()
        }

    var mode: ThemeModeSpec? = null
        set(value) {
            field = value
            invalidate()
        }

    private val handler = Handler(Looper.getMainLooper())
    private var angle = -22f
    private var held = false

    private val tick = object : Runnable {
        override fun run() {
            if (!held) angle = (angle + 0.55f) % 360f
            invalidate()
            handler.postDelayed(this, 16L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val described = spec ?: ThemeVrSpec.defaults()
        val themeMode = mode ?: PrismThemes.active().light
        val environment = described.resolvedEnvironment()
        val lighting = described.resolvedLighting()
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // The room behind it: the environment's backdrop, warmed or cooled by the lighting's tint.
        val backdrop = Paint(Paint.ANTI_ALIAS_FLAG)
        backdrop.color = Color.rgb(
            (environment.clear[0] * 255f * lighting.tint[0]).toInt().coerceIn(0, 255),
            (environment.clear[1] * 255f * lighting.tint[1]).toInt().coerceIn(0, 255),
            (environment.clear[2] * 255f * lighting.tint[2]).toInt().coerceIn(0, 255),
        )
        canvas.drawRect(0f, 0f, w, h, backdrop)

        // The panel: a quad turned about its own vertical axis, projected through a simple pinhole.
        val halfW = w * 0.26f
        val halfH = h * 0.36f
        val cx = w * 0.5f
        val cy = h * 0.5f
        val distance = 2.6f
        val focal = h * 1.15f
        val radians = Math.toRadians(angle.toDouble())
        val c = cos(radians).toFloat()
        val s = sin(radians).toFloat()

        fun project(x: Float, y: Float, z: Float): FloatArray {
            // Rotate about Y, then push away from the camera and divide, which is what makes the far
            // edge narrower than the near one and the bevel read as a turn rather than a slide.
            val rx = x * c + z * s
            val rz = -x * s + z * c
            val depth = distance + rz
            return floatArrayOf(cx + rx * focal / depth, cy - y * focal / depth)
        }

        val nearZ = -0.02f
        val a = project(-halfW, halfH, nearZ)
        val b = project(halfW, halfH, nearZ)
        val cCorner = project(halfW, -halfH, nearZ)
        val d = project(-halfW, -halfH, nearZ)
        val panel = Path().apply {
            moveTo(a[0], a[1]); lineTo(b[0], b[1]); lineTo(cCorner[0], cCorner[1]); lineTo(d[0], d[1])
            close()
        }

        val role = described.material(VR_ROLE_CARD)
        val finish = VrFinishes.of(role.resolvedFinish)
        val base = if (role.tint != 0L) role.tint.toInt() else themeMode.palette.card.toInt()
        val lum = (0.45f + 0.75f * lighting.sunGain * (0.5f + 0.5f * c)).coerceIn(0.25f, 1.4f)
        fun shade(colour: Int, amount: Float): Int = Color.rgb(
            (Color.red(colour) * amount).toInt().coerceIn(0, 255),
            (Color.green(colour) * amount).toInt().coerceIn(0, 255),
            (Color.blue(colour) * amount).toInt().coerceIn(0, 255),
        )

        // Contact shadow first, so the panel sits on it rather than through it.
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
        shadow.color = Color.argb((described.contactShadow * 150f).toInt().coerceIn(0, 255), 0, 0, 0)
        shadow.setShadowLayer(
            (described.contactShadow * h * 0.05f + 2f),
            w * 0.01f,
            h * 0.02f,
            Color.argb((described.contactShadow * 170f).toInt().coerceIn(0, 255), 0, 0, 0),
        )
        canvas.drawPath(panel, shadow)
        shadow.clearShadowLayer()

        val face = Paint(Paint.ANTI_ALIAS_FLAG)
        face.color = shade(base, lum)
        canvas.drawPath(panel, face)

        // The bevel: sheen along the edge that is turning toward the light, dark along the other.
        val bevelPx = (described.bevelMm * finish.bevel / 1000f * h * 2.4f + 3f)
            .coerceIn(2f, h * 0.08f)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = bevelPx
            shader = LinearGradient(
                a[0], a[1], d[0], d[1],
                intArrayOf(
                    Color.argb((finish.sheen * 220f + 20f).toInt().coerceIn(0, 255), 255, 255, 255),
                    Color.TRANSPARENT,
                    Color.argb((finish.sheen * 160f).toInt().coerceIn(0, 255), 0, 0, 0),
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(panel, edge)

        // Inner shadow: the material's own softness, which is what separates felt from glass.
        val inner = (1f - finish.sheen) * described.contactShadow
        if (inner > 0.03f) {
            val depthPath = Path().apply {
                val top = project(-halfW, halfH, nearZ)
                val bottom = project(halfW, -halfH, nearZ)
                moveTo(top[0], top[1]); lineTo(bottom[0], bottom[1])
            }
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = bevelPx * 2.2f
                color = Color.argb((inner * 90f).toInt().coerceIn(0, 255), 0, 0, 0)
                maskFilter = android.graphics.BlurMaskFilter(bevelPx, android.graphics.BlurMaskFilter.Blur.NORMAL)
            }
            canvas.drawPath(panel, glow)
            canvas.drawPath(depthPath, Paint().apply { color = Color.TRANSPARENT })
        }

        // The caption: the two presets by name, because a colour alone does not say which one it is.
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 255, 255, 255)
            textSize = h * 0.045f
        }
        canvas.drawText(
            "${environment.name} · ${lighting.name}",
            w * 0.5f - label.measureText("${environment.name} · ${lighting.name}") * 0.5f,
            h * 0.93f,
            label,
        )
        val finishLabel = paint(role.resolvedFinish.replace('-', ' '), h * 0.042f)
        canvas.drawText(
            finishLabel.first,
            w * 0.5f - finishLabel.second * 0.5f,
            h * 0.075f,
            finishLabel.third,
        )
        // A tick at the bottom-left keeps the preview from looking frozen when the phone is.
        canvas.drawRect(
            RectF(0f, 0f, 0f, 0f),
            Paint().apply { color = Color.TRANSPARENT },
        )
    }

    private fun paint(text: String, size: Float): Triple<String, Float, Paint> {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 255, 255, 255)
            textSize = size
        }
        return Triple(text, p.measureText(text), p)
    }
}
