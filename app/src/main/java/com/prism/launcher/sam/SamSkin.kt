package com.prism.launcher.sam

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Window
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import com.prism.launcher.nora.IosUi

/**
 * Sam's surfaces, resolved from the user's selected Prism theme.
 *
 * Nothing here is a colour. Everything is a role: a background, a card, a line of text. That is
 * what makes the theme reach her screens at all: the same conversation, call and settings code
 * draws in a light theme and a dark one because the names they ask for resolve to whichever mode
 * is on screen.
 *
 * Two things are deliberately NOT taken from the theme. The accent is Sam's own interface colour
 * from her settings, because that is a setting with her face on it, and the vignette behind her
 * body is derived from the background, because it exists to make message text readable over her
 * and has no meaning outside the screen it is on.
 */
internal object SamSkin {

    fun background(ctx: Context) = IosUi.palette(ctx).background.toInt()

    fun surface(ctx: Context) = IosUi.palette(ctx).surface.toInt()

    fun raised(ctx: Context) = IosUi.palette(ctx).raised.toInt()

    fun card(ctx: Context) = IosUi.palette(ctx).card.toInt()

    fun text(ctx: Context) = IosUi.palette(ctx).text.toInt()

    fun muted(ctx: Context) = IosUi.palette(ctx).muted.toInt()

    fun faint(ctx: Context) = IosUi.palette(ctx).faint.toInt()

    fun divider(ctx: Context) = IosUi.palette(ctx).divider.toInt()

    fun accent(ctx: Context) = IosUi.palette(ctx).accent.toInt()

    fun onAccent(ctx: Context) = IosUi.palette(ctx).onAccent.toInt()

    /** The background at a given alpha, for the scrim that keeps text readable over her body. */
    fun veil(ctx: Context, alpha: Int) = (background(ctx) and 0x00FFFFFF) or (alpha shl 24)

    /** Whether the theme on screen is a dark one, decided by its background rather than the clock. */
    fun isDark(ctx: Context) = ColorUtils.calculateLuminance(background(ctx)) < 0.5

    /**
     * Readable text on an arbitrary surface colour.
     *
     * Sam's accent can be any colour the user picked in her settings, so the ink on top of it cannot
     * come from the theme's own on-accent: that pairing is only correct for the theme's accent.
     */
    fun contrastOn(color: Int) =
        if (ColorUtils.calculateLuminance(color) > 0.5) 0xFF11131A.toInt() else 0xFFFFFFFF.toInt()

    fun rounded(ctx: Context, color: Int, radiusDp: Float, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = IosUi.dp(ctx, radiusDp).toFloat()
            if (stroke != null) setStroke(maxOf(1, IosUi.dp(ctx, 1f)), stroke)
        }

    /**
     * A chat bubble: three 20dp corners and the one that points back at the speaker drawn tight.
     *
     * Radii rather than a radius, because a single corner size is what makes a themed bubble read
     * as a rounded rectangle instead of a message.
     */
    fun bubble(
        ctx: Context,
        color: Int,
        tightBottomLeft: Boolean,
        stroke: Int? = null,
    ): GradientDrawable {
        val wide = IosUi.dp(ctx, 20f).toFloat()
        val tight = IosUi.dp(ctx, 6f).toFloat()
        return GradientDrawable().apply {
            cornerRadii = if (tightBottomLeft) {
                floatArrayOf(wide, wide, wide, wide, wide, wide, tight, tight)
            } else {
                floatArrayOf(wide, wide, wide, wide, tight, tight, wide, wide)
            }
            setColor(color)
            if (stroke != null) setStroke(maxOf(1, IosUi.dp(ctx, 1f)), stroke)
        }
    }

    fun circle(ctx: Context, color: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (stroke != null) setStroke(maxOf(1, IosUi.dp(ctx, 1.5f)), stroke)
        }

    /**
     * Dresses a window for one of Sam's screens.
     *
     * The window background matters as much as the bar colours: from Android 15 the system draws
     * edge to edge with transparent bars, so the strip under the content is whatever the window was
     * painted with. The icon appearance follows the theme's background, not the system's night
     * setting, or a light theme in the evening would get white icons on white.
     */
    fun applyWindow(window: Window, ctx: Context) {
        val bg = background(ctx)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(bg))
        val light = !isDark(ctx)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.isAppearanceLightStatusBars = light
        bars.isAppearanceLightNavigationBars = light
    }
}
