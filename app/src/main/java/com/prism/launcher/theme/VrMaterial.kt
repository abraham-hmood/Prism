package com.prism.launcher.theme

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.FrameLayout

/**
 * A page, seen as an object.
 *
 * The eye-buffer path draws a panel as a quad, so a theme cannot change its geometry: whatever a
 * theme says a panel is made of has to fit inside the page's own rectangle. That is what this frame
 * is for. It wraps the page and draws the things that make a flat rectangle read as a piece of
 * material -- a bevelled edge that catches the light, a soft inner shadow where the material turns
 * away, and a contact shadow along the bottom where it would meet whatever it is lying on -- all
 * derived from the theme's [ThemeVrSpec].
 *
 * A theme with no `vr` block gets no frame at all: [VrMaterialFrame] is only built when the spec
 * exists, which is how a flat theme keeps Prism's neutral chrome without a second code path.
 */
class VrMaterialFrame(
    context: Context,
    private val spec: ThemeVrSpec,
    private val role: String,
    /** Pixels per metre, so millimetres in the theme become pixels on this panel. */
    private val pixelsPerMetre: Float,
) : FrameLayout(context) {

    private val overlay = VrMaterialOverlay(context, spec, role, pixelsPerMetre)

    /** Puts the page UNDER the material, so the shading reads as part of the panel. */
    fun content(page: View) {
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** The panel's own press, for a controller that is about to touch it. */
    fun press(down: Boolean) = overlay.press(down)
}

/**
 * The material drawn over a page: bevel, inner shadow, contact shadow.
 *
 * Not clickable and not focusable: every touch belongs to the page underneath, and an overlay that
 * stole one would be a panel that had stopped working.
 */
class VrMaterialOverlay(
    context: Context,
    private val spec: ThemeVrSpec,
    private val role: String,
    pixelsPerMetre: Float,
) : View(context) {

    private val material = spec.material(role)
    private val finish = VrFinishes.of(material.resolvedFinish)
    private val thicknessPx = spec.thicknessMm(role) / 1000f * pixelsPerMetre
    private val bevelPx = (spec.bevelMm * finish.bevel) / 1000f * pixelsPerMetre
    private val pressedAlpha = Paint(Paint.ANTI_ALIAS_FLAG)

    // Phase 10: Workshop's surfaces have a grain, generated at first run rather than shipped. It is
    // multiplied under the page at a few percent, so a card reads as card stock at arm's length and
    // a page of text stays exactly as readable as it was.
    private val grain = runCatching { WorkshopTextures.grain(context, finish.finish) }.getOrNull()
    private var grainShader: BitmapShader? = null
    private val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
    }

    private var pressed = false

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun press(down: Boolean) {
        if (pressed == down) return
        pressed = down
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = bevelPx.coerceAtLeast(2f)
        val rect = RectF(0f, 0f, w, h)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // The bevel. A material's edge catches the light on the side the light is on (top and left)
        // and falls into shadow on the other, which is the whole of what makes a 1 mm lip visible
        // at two metres. Sheen is the finish's own: paper mostly does not catch anything.
        val sheen = (finish.sheen * 0.55f + 0.06f).coerceIn(0f, 0.5f)
        val highlight = if (material.tint != 0L) {
            blend(android.graphics.Color.WHITE, material.tint.toInt(), 0.25f)
        } else {
            android.graphics.Color.WHITE
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = bevelPx.coerceIn(1f, maxOf(1f, thicknessPx * 2f + 2f))
        paint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                withAlpha(highlight, sheen * 1.4f),
                withAlpha(highlight, sheen * 0.25f),
                withAlpha(android.graphics.Color.BLACK, sheen * 1.2f),
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(RectF(rect).apply { inset(paint.strokeWidth / 2f, paint.strokeWidth / 2f) }, radius, radius, paint)
        paint.shader = null

        // The inner shadow: the material turning away from the light, strongest along the top edge
        // and fading over one bevel's depth. Felt and paper are soft; glass and metal are nearly
        // none, which is why it is scaled by the finish rather than by a constant.
        val softness = (1f - finish.sheen) * spec.contactShadow
        if (softness > 0.02f) {
            val depth = maxOf(bevelPx * 2.5f, thicknessPx * 3f).coerceAtMost(h * 0.25f)
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                0f, 0f, 0f, depth,
                withAlpha(android.graphics.Color.BLACK, softness * 0.45f),
                android.graphics.Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(RectF(0f, 0f, w, depth), radius, radius, paint)
            paint.shader = null
        }

        // The contact shadow: where a panel rests against something, the corner nearest the ground
        // is darker than the one in the air. Drawn inside the rectangle because everything outside
        // it belongs to the compositor, not to this page.
        val contact = spec.contactShadow * 0.5f
        if (contact > 0.02f) {
            val depth = maxOf(bevelPx * 4f, thicknessPx * 4f).coerceAtMost(h * 0.35f)
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                0f, h, 0f, h - depth,
                withAlpha(android.graphics.Color.BLACK, contact),
                android.graphics.Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(RectF(0f, h - depth, w, h), radius, radius, paint)
            paint.shader = null
        }

        // The grain: one 256 px tile, repeated. A shader is built once per panel because the tile
        // never changes and a BitmapShader per frame would be a paint allocation per frame.
        val tile = grain
        if (tile != null) {
            val shader = grainShader ?: BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                .also { grainShader = it }
            shader.setLocalMatrix(Matrix().apply { setScale(2.4f, 2.4f) })
            grainPaint.shader = shader
            grainPaint.alpha = 42
            canvas.drawRoundRect(rect, radius, radius, grainPaint)
            grainPaint.shader = null
            grainPaint.alpha = 255
        }

        // Pressed: the material is being pushed away from the finger, so the whole face dims very
        // slightly. Enough to feel, not enough to make the page hard to read while it is held.
        if (pressed) {
            pressedAlpha.style = Paint.Style.FILL
            pressedAlpha.color = withAlpha(android.graphics.Color.BLACK, 0.08f)
            canvas.drawRoundRect(rect, radius, radius, pressedAlpha)
        }
    }

    private companion object {
        fun withAlpha(colour: Int, alpha: Float): Int =
            Color.argb(
                (alpha.coerceIn(0f, 1f) * 255f).toInt(),
                Color.red(colour),
                Color.green(colour),
                Color.blue(colour),
            )

        fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) * (1f - t) + Color.red(b) * t).toInt(),
            (Color.green(a) * (1f - t) + Color.green(b) * t).toInt(),
            (Color.blue(a) * (1f - t) + Color.blue(b) * t).toInt(),
        )
    }
}

/**
 * Per-primitive material, for a themed layout rendered on a panel.
 *
 * A card in a layout can say `material="felt" depth="3"`; on a phone those attributes mean nothing
 * and are not even read. On a panel they become this: a bevel and inner shadow drawn over the
 * primitive's own background, and a pressed state that dims rather than ripples, because felt does
 * not ripple.
 */
class VrBevelDrawable(
    private val material: VrMaterial,
    /** The edge in the target's own pixels, when the caller knows its scale. */
    private val depthPx: Float,
    private val depthDp: Float,
    private val density: Float,
) : Drawable() {

    private val finish = VrFinishes.of(material.resolvedFinish)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        // A panel gives millimetres as pixels; a preview outside one gives dp. Either way the clamp
        // is the primitive's own height, because an edge deeper than the card is not an edge.
        val millimetres = if (depthPx > 0.5f) depthPx else depthDp * density
        val inset = (millimetres * finish.bevel).coerceIn(1f, b.height() * 0.3f)
        val radius = inset * 1.6f
        val sheen = (finish.sheen * 0.5f + 0.05f).coerceIn(0f, 0.45f)
        val pressed = state.contains(android.R.attr.state_pressed)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = inset.coerceAtLeast(1f)
        paint.shader = LinearGradient(
            b.left.toFloat(), b.top.toFloat(), b.left.toFloat(), b.bottom.toFloat(),
            intArrayOf(
                Color.argb((sheen * 255).toInt(), 255, 255, 255),
                Color.TRANSPARENT,
                Color.argb((sheen * 0.8f * 255).toInt(), 0, 0, 0),
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        val rect = RectF(b)
        canvas.drawRoundRect(RectF(rect).apply { inset(paint.strokeWidth / 2f, paint.strokeWidth / 2f) }, radius, radius, paint)
        paint.shader = null

        if (pressed) {
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(22, 0, 0, 0)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    override fun isStateful(): Boolean = true
}
