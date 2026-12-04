package com.prism.launcher.theme

import android.graphics.Bitmap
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
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.util.WeakHashMap
import kotlin.math.min

/**
 * Phase 10: Workshop's controls, as objects rather than rectangles.
 *
 * A button in this theme is a low-profile key set 2 mm into the panel: pressing it moves the cap
 * down by exactly that travel and plays a click, which is what makes a page feel like it has
 * hardware in it. A toggle is a rocker -- a cap that sits proud on one side and falls to the other --
 * and a slider is a fader with a brushed cap riding a groove.
 *
 * ## What this skins, and what it deliberately does not
 *
 * Buttons and every tappable [TextView], [CompoundButton] and [SeekBar]. A page's own layout,
 * background and click listeners are untouched: the key is drawn on the view's FOREGROUND layer, over
 * whatever the page put behind its label, so a page that paints its own blue pill still reads as a
 * key without losing its colour. Replacing the background instead would throw away the page's
 * contrast, which is not a theme's decision to make.
 *
 * The travel is 2 mm of the theme's world at the panel's own density, so the same key looks pressed
 * by the same physical distance on a 1024 px panel and on the 1.3x supersampled fallback.
 */
object VrWorkshopControls {

    /** The phase's own number: buttons are low-profile keys with a 2 mm travel. */
    const val TRAVEL_MM = 2f

    // Order matters in `skin`: a Button is a TextView and a Switch is a CompoundButton, so the more
    // specific branch has to come first or a key would be drawn over a rocker.

    /**
     * Walks [root] and dresses every control when the theme asked for Workshop controls.
     *
     * [pixelsPerMm] is the panel's density divided by 25.4, so a millimetre is a millimetre on the
     * glass. Main thread, during panel construction.
     */
    fun skin(root: View, pixelsPerMm: Float, spec: ThemeVrSpec?) {
        val theme = spec ?: return
        if (theme.controls != VR_CONTROLS_WORKSHOP) return
        val perMm = pixelsPerMm.coerceAtLeast(0.2f)
        // Phase 10: the same generated tile the slab uses, so a key, a rocker and a fader are made
        // of the theme's material rather than of a gradient that merely resembles it.
        val grain = runCatching {
            WorkshopTextures.grain(root.context, theme.material(VR_ROLE_BUTTON).resolvedFinish)
        }.getOrNull()
        // A page that scrolls binds its rows after this call. Those rows are real controls too, so a
        // RecyclerView reports each newly attached child and it is dressed on arrival. The set keeps
        // a view from being dressed twice -- a second foreground would hide the first key.
        val visited = java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>())
        fun dress(view: View) {
            if (!visited.add(view)) return
            when (view) {
                is SeekBar -> fader(view, perMm, theme.material(VR_ROLE_BUTTON).tint.toInt(), grain)
                is CompoundButton -> rocker(view, theme, grain)
                is Button -> key(view, perMm, theme, grain)
                is ImageButton -> key(view, perMm, theme, grain)
                is TextView -> if (view.isClickable || view.hasOnClickListeners()) key(view, perMm, theme, grain)
            }
            if (view is ViewGroup) {
                if (view is RecyclerView) {
                    view.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                        override fun onChildViewAttachedToWindow(child: View) = dress(child)
                        override fun onChildViewDetachedFromWindow(child: View) = Unit
                    })
                }
                for (index in 0 until view.childCount) dress(view.getChildAt(index))
            }
        }
        dress(root)
    }

    // ── Keys ────────────────────────────────────────────────────────────────────────────────────

    private fun key(view: View, pixelsPerMm: Float, spec: ThemeVrSpec, grain: Bitmap?) {
        val travel = TRAVEL_MM * pixelsPerMm
        val material = spec.material(VR_ROLE_BUTTON)
        // The foreground, not the background: a page's own fill and its label's contrast are the
        // page's, and a key drawn over them is a key on top of the page rather than a repaint of it.
        // The drawable travels its cap into the well itself; translating the whole view would move
        // the well with it, which is a key sliding across the page rather than a key being pressed.
        runCatching { view.foreground = VrKeyDrawable(travel, material.tint.toInt(), grain) }
        if (!view.hasOnClickListeners()) return
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> ThemeVrSounds.play(spec, VR_SOUND_PRESS, 0.30f)
                MotionEvent.ACTION_UP -> ThemeVrSounds.play(spec, VR_SOUND_RELEASE, 0.16f)
                MotionEvent.ACTION_CANCEL -> Unit
            }
            // False: the click still belongs to the page. A listener that ate the event would turn
            // every key into a button that no longer does anything.
            false
        }
    }

    // ── Rockers ─────────────────────────────────────────────────────────────────────────────────

    private fun rocker(view: CompoundButton, spec: ThemeVrSpec, grain: Bitmap?) {
        val metal = spec.material(VR_ROLE_BUTTON).tint.toInt().takeIf { it != 0 } ?: DEFAULT_METAL
        val track = VrRockerTrackDrawable(spec.contactShadow)
        val thumb = VrRockerThumbDrawable(metal, grain)
        // A switch exposes its two halves; a checkbox only has a button drawable. Reflection keeps
        // this one code path working for both without depending on a support-library class.
        val dressed = runCatching {
            view.javaClass.getMethod("setThumbDrawable", Drawable::class.java).invoke(view, thumb)
            view.javaClass.getMethod("setTrackDrawable", Drawable::class.java).invoke(view, track)
            true
        }.getOrDefault(false)
        if (!dressed) {
            runCatching { view.buttonDrawable = VrRockerGlyphDrawable(track, thumb) }
        }
    }

    // ── Faders ──────────────────────────────────────────────────────────────────────────────────

    private fun fader(view: SeekBar, pixelsPerMm: Float, tint: Int, grain: Bitmap?) {
        val metal = tint.takeIf { it != 0 } ?: DEFAULT_METAL
        view.progressDrawable = VrFaderTrackDrawable()
        view.thumb = VrFaderCapDrawable(metal, (pixelsPerMm * 3.2f).coerceIn(10f, 90f), grain)
        view.splitTrack = false
        view.thumbOffset = (pixelsPerMm * 1.6f).toInt()
    }

    private const val DEFAULT_METAL = 0xFFC9CFD4.toInt()
}

/**
 * Phase 10's generated material tile, laid over a control's own shading.
 *
 * The tile is the same one the panel and the frame use, so a brushed key is brushed for the same
 * reason the slab behind it is: one grain, multiplied, at the theme's few percent. Multiplied rather
 * than painted so the key's metal gradient stays visible under it and the tile only adds surface.
 */
internal class VrGrain(private val bitmap: Bitmap?) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
    }
    private var shader: BitmapShader? = null

    fun draw(canvas: Canvas, rect: RectF, radius: Float) {
        val tile = bitmap ?: return
        val active = shader ?: BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            .also {
                it.setLocalMatrix(Matrix().apply { setScale(1.8f, 1.8f) })
                shader = it
            }
        paint.shader = active
        paint.alpha = 46
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
    }
}

/**
 * A low-profile key.
 *
 * Two things happen when it is pressed: the cap moves down by the travel, and the well it sits in
 * becomes visible along the top edge. Everything is drawn at a few percent of black and white over
 * whatever the page already put there, because the page's label is the point and a key that repaints
 * its own text colour would be a theme deciding a page's contrast for it.
 */
class VrKeyDrawable(
    private val travelPx: Float,
    private val tint: Int,
    grainBitmap: Bitmap?,
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = VrGrain(grainBitmap)
    private var pressed = false

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val down = state.contains(android.R.attr.state_pressed)
        if (down == pressed) return false
        pressed = down
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val radius = min(b.width(), b.height()) * 0.22f
        val rect = RectF(b)
        // The well: the panel's own surface, shadowed, that the cap sits in.
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = Color.argb(if (pressed) 54 else 30, 0, 0, 0)
        canvas.drawRoundRect(rect, radius, radius, paint)

        // The cap sinks by the theme's travel while the well stays put: the top edge moves down
        // and the bottom edge goes under the well's lip, so the key reads as pressed into the panel
        // rather than as the whole control sliding.
        val offset = if (pressed) travelPx else 0f
        val cap = RectF(b.left + 1f, b.top + 1f + offset, b.right - 1f, b.bottom - 1f + offset)
        if (cap.height() <= 2f) return
        canvas.save()
        canvas.clipRect(b)
        val light = if (tint == 0) Color.WHITE else blend(Color.WHITE, tint, 0.30f)
        paint.shader = LinearGradient(
            cap.left, cap.top, cap.left, cap.bottom,
            intArrayOf(
                withAlpha(light, 0.42f),
                withAlpha(light, 0.16f),
                withAlpha(Color.BLACK, 0.16f),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(cap, radius * 0.9f, radius * 0.9f, paint)
        paint.shader = null
        grain.draw(canvas, cap, radius * 0.9f)

        // The top lip catches the daylight from the workshop's window; the bottom edge of the well
        // is where the cap would fall, so it is a little darker when the key is up.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = withAlpha(Color.WHITE, if (pressed) 0.10f else 0.26f)
        canvas.drawLine(cap.left + radius * 0.4f, cap.top + 1f, cap.right - radius * 0.4f, cap.top + 1f, paint)
        paint.color = withAlpha(Color.BLACK, if (pressed) 0.10f else 0.30f)
        canvas.drawLine(rect.left + radius * 0.4f, rect.bottom - 1f, rect.right - radius * 0.4f, rect.bottom - 1f, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    private companion object {
        fun withAlpha(colour: Int, alpha: Float): Int =
            Color.argb((alpha.coerceIn(0f, 1f) * 255f).toInt(), Color.red(colour), Color.green(colour), Color.blue(colour))

        fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) * (1f - t) + Color.red(b) * t).toInt(),
            (Color.green(a) * (1f - t) + Color.green(b) * t).toInt(),
            (Color.blue(a) * (1f - t) + Color.blue(b) * t).toInt(),
        )
    }
}

/** The groove a rocker sits in: a shallow inset that darkens when the switch is on. */
class VrRockerTrackDrawable(private val contactShadow: Float) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var checked = false

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val on = state.contains(android.R.attr.state_checked)
        if (on == checked) return false
        checked = on
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val radius = b.height() * 0.5f
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(((0.16f + contactShadow * 0.28f) * 255f).toInt(), 0, 0, 0)
        canvas.drawRoundRect(RectF(b), radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = Color.argb(if (checked) 70 else 34, 255, 255, 255)
        canvas.drawRoundRect(RectF(b.left + 0.5f, b.top + 0.5f, b.right - 0.5f, b.bottom - 0.5f), radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/** The rocker's cap: brushed metal, proud on the side it is switched to. */
class VrRockerThumbDrawable(private val metal: Int, grainBitmap: Bitmap?) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = VrGrain(grainBitmap)
    private var checked = false

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val on = state.contains(android.R.attr.state_checked)
        if (on == checked) return false
        checked = on
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val radius = b.height() * 0.30f
        val cap = RectF(b).apply { inset(b.width() * 0.06f, b.height() * 0.10f) }
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            cap.left, cap.top, cap.right, cap.bottom,
            intArrayOf(
                blend(Color.WHITE, metal, 0.35f),
                metal,
                blend(Color.BLACK, metal, 0.30f),
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(cap, radius, radius, paint)
        paint.shader = null
        grain.draw(canvas, cap, radius)
        // The ridge that makes a rocker legible: a line across the direction of travel.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f
        paint.color = Color.argb(60, 0, 0, 0)
        val midY = cap.centerY()
        canvas.drawLine(cap.left + radius, midY, cap.right - radius, midY, paint)
        paint.color = Color.argb(70, 255, 255, 255)
        canvas.drawLine(cap.left + radius, midY - 1.6f, cap.right - radius, midY - 1.6f, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    private companion object {
        fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) * (1f - t) + Color.red(b) * t).toInt(),
            (Color.green(a) * (1f - t) + Color.green(b) * t).toInt(),
            (Color.blue(a) * (1f - t) + Color.blue(b) * t).toInt(),
        )
    }
}

/** A rocker drawn where a checkbox only has one glyph: track and cap in one drawable. */
class VrRockerGlyphDrawable(
    private val track: VrRockerTrackDrawable,
    private val thumb: VrRockerThumbDrawable,
) : Drawable() {

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        track.state = state
        thumb.state = state
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val pad = b.height() * 0.12f
        val capWidth = b.width() * 0.46f
        val cap = RectF(b.left + pad, b.top + pad, b.left + pad + capWidth, b.bottom - pad)
        if (state.contains(android.R.attr.state_checked)) {
            cap.offset(b.width() * 0.5f - pad * 2f, 0f)
        }
        track.bounds = b
        val capRect = android.graphics.Rect()
        cap.round(capRect)
        thumb.bounds = capRect
        track.draw(canvas)
        thumb.draw(canvas)
    }

    override fun setAlpha(alpha: Int) {
        track.alpha = alpha
        thumb.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        track.colorFilter = colorFilter
        thumb.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/** A fader's groove: dark line, a filled run to the cap, and a tick every fifth of the way. */
class VrFaderTrackDrawable : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var level = 5000

    override fun onLevelChange(level: Int): Boolean {
        this.level = level
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val midY = b.centerY().toFloat()
        val inset = b.height() * 0.10f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = inset * 1.6f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Color.argb(46, 0, 0, 0)
        canvas.drawLine(b.left + inset, midY, b.right - inset, midY, paint)

        val fraction = (level / 10000f).coerceIn(0f, 1f)
        paint.strokeWidth = inset
        paint.color = Color.argb(150, 210, 218, 224)
        canvas.drawLine(b.left + inset, midY, b.left + inset + (b.width() - inset * 2f) * fraction, midY, paint)

        // Ticks: a fader is a scale, not a progress bar, and the marks are what say so.
        paint.strokeWidth = 1.2f
        paint.color = Color.argb(60, 255, 255, 255)
        for (tick in 0..4) {
            val x = b.left + inset + (b.width() - inset * 2f) * (tick / 4f)
            canvas.drawLine(x, midY - inset * 1.4f, x, midY + inset * 1.4f, paint)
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
}

/** The fader's cap: a brushed metal block with a groove across it, like a mixing desk's. */
class VrFaderCapDrawable(private val metal: Int, private val widthPx: Float, grainBitmap: Bitmap?) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = VrGrain(grainBitmap)

    override fun getIntrinsicWidth(): Int = widthPx.toInt()

    override fun getIntrinsicHeight(): Int = (widthPx * 1.5f).toInt()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val radius = b.width() * 0.26f
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
            intArrayOf(
                blend(Color.WHITE, metal, 0.40f),
                metal,
                blend(Color.BLACK, metal, 0.34f),
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(RectF(b), radius, radius, paint)
        paint.shader = null
        grain.draw(canvas, RectF(b), radius)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f
        paint.color = Color.argb(70, 0, 0, 0)
        val midY = b.centerY().toFloat()
        canvas.drawLine(b.left + radius * 0.5f, midY, b.right - radius * 0.5f, midY, paint)
        paint.color = Color.argb(80, 255, 255, 255)
        canvas.drawLine(b.left + radius * 0.5f, midY - 2f, b.right - radius * 0.5f, midY - 2f, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    private companion object {
        fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) * (1f - t) + Color.red(b) * t).toInt(),
            (Color.green(a) * (1f - t) + Color.green(b) * t).toInt(),
            (Color.blue(a) * (1f - t) + Color.blue(b) * t).toInt(),
        )
    }
}
