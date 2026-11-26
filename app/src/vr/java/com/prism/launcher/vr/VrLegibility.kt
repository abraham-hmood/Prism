package com.prism.launcher.vr

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * VR_IMPLEMENTATION.md, Phase 5 — text that is comfortable for an hour.
 *
 * ## Why a panel needs its own density
 *
 * A phone lays a page out at 320–480 dp across and holds it 30 cm from the face. A headset panel is
 * 1.2–3 m away, and putting the same 360 dp layout on it makes every 14 sp line subtend about half a
 * degree: readable in a screenshot, unreadable for a paragraph. The comfort rule is that a 14 sp line
 * must cover at least **1.3°** of the user's view, and the only lever that does that without changing
 * a page's code is the display's density. Raising it re-lays the page out — a narrower, larger-type
 * version of the same page — which is what the phase asks for and why this is not a scale factor on
 * the panel.
 *
 * ## The numbers
 *
 * At distance *d*, a line of *s* sp at density *D* is `s·D/160` pixels tall. On a panel `px` pixels
 * wide and **W** metres across, a pixel is `W/px` metres, so the line subtends
 * `2·atan((s·D/160)·(W/px) / (2·d))`. Holding that at 1.3° for 14 sp gives the panel's density and
 * the metres-per-dp the layout has to run at; [sizeFor] returns the physical size that keeps the
 * panel's chosen dp width while satisfying it.
 *
 * The result for the stage's 1024-pixel panels at 1.45 m is a 320 dp layout at roughly 512 dpi on a
 * 0.75 m wide slate — dense enough to read, small enough that five of them still fit round the user.
 */
object VrLegibility {

    /** The comfort rule, in degrees of visual angle for a body-copy line. */
    const val MIN_LINE_DEGREES = 1.3f

    /** The body-copy size the rule is stated at. */
    const val REFERENCE_SP = 14f

    /** Anything smaller than this is not body copy on a headset, whatever a theme asked for. */
    const val MIN_TEXT_SP = 12f

    /**
     * The layout width a page is given, in dp.
     *
     * 320 dp is a small phone, and that is the point: the page reflows to a narrower column with
     * larger type instead of being a 480 dp page shrunk onto a panel. Coming from the other
     * direction — keeping 480 dp and growing the panel — makes a slate wider than the arc's spacing
     * and the panels start to overlap.
     */
    const val DP_WIDTH = 320f

    /** Android's own practical range. Past 640 dpi a page's layout gets coarser than it gets better. */
    const val MIN_DENSITY = 200
    const val MAX_DENSITY = 640

    /** The fallback path renders 1.3x and is sampled down, then sharpened by the panel shader. */
    const val SUPERSAMPLE = 1.3f

    /** The display density for a panel of [widthPx] pixels. */
    fun densityFor(widthPx: Int): Int =
        (widthPx * 160f / DP_WIDTH).roundToInt().coerceIn(MIN_DENSITY, MAX_DENSITY)

    /**
     * The physical size of a panel, in metres, so that a 14 sp line covers 1.3° at [distanceM].
     *
     * The panel's aspect is preserved, so a page keeps its shape; only its size changes with the
     * distance, and its *density* is what makes the type big enough. Both are needed: density alone
     * would make a 1024-pixel panel a 320 dp column only if the panel stayed a phone's width, and
     * size alone would be a magnifying glass on a 360 dp page.
     */
    fun sizeFor(widthPx: Int, heightPx: Int, densityDpi: Int, distanceM: Float): FloatArray {
        val dpWidth = widthPx * 160f / densityDpi
        val width = dpWidth * metresPerDp(distanceM)
        val height = width * heightPx / widthPx
        return floatArrayOf(width, height)
    }

    /**
     * Metres one dp must be at [distanceM] for a 14 sp line to cover [MIN_LINE_DEGREES].
     *
     * The inverse of this is what makes Phase 6 and Phase 5 the same feature: a window the user drags
     * nearer keeps its physical size, so its *density* has to rise to keep the line at 1.3 degrees —
     * the page re-lays out as a narrower, larger-type column instead of being scaled.
     */
    fun metresPerDp(distanceM: Float): Float =
        2f * distanceM * tan(Math.toRadians((MIN_LINE_DEGREES / 2f).toDouble())).toFloat() / REFERENCE_SP

    /**
     * The density that keeps a [widthPx]-wide panel [widthM] metres across legible at [distanceM].
     *
     * Solved from the same rule as [sizeFor], with the panel's physical size as the input instead of
     * its output: `s·D/160` pixels must cover 1.3 degrees across `widthM` metres at that distance.
     */
    fun densityForDistance(widthPx: Int, widthM: Float, distanceM: Float): Int {
        if (widthM <= 0.01f) return densityFor(widthPx)
        val metresPerPx = widthM / widthPx
        val density = (REFERENCE_SP * metresPerDp(distanceM) / metresPerPx) * 160f / REFERENCE_SP
        return density.roundToInt().coerceIn(MIN_DENSITY, MAX_DENSITY)
    }

    /** The arc's own radius for a panel's creation order, mirrored from the renderer's layout. */
    fun distanceFor(order: Int, count: Int): Float {
        val middle = (count - 1) * 0.5f
        return 1.45f + 0.22f * abs(order - middle)
    }

    /**
     * Raises any text smaller than the VR minimum.
     *
     * A theme is allowed to be small on a phone — Metro's 0.94 scale, a user theme built by eye at
     * arm's length — but on a panel that scale is the difference between a paragraph and a grey
     * smear. This clamps, it never shrinks: a page that asked for 40 sp keeps it.
     */
    fun applyMinimumText(root: View) {
        val minimumPx = MIN_TEXT_SP * root.resources.displayMetrics.scaledDensity
        walk(root, minimumPx)
    }

    private fun walk(view: View, minimumPx: Float) {
        if (view is TextView) {
            runCatching {
                if (view.textSize < minimumPx) {
                    view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, minimumPx)
                }
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) walk(view.getChildAt(index), minimumPx)
        }
    }

    /**
     * Phase 7's high-contrast mode, applied to a panel's page the moment it opens.
     *
     * Brightness is the lever, not inversion: every line goes to the theme's own primary text colour
     * (which is chosen to contrast with that theme's surfaces) at full opacity, and grows by 12%. A
     * page's own colours are kept, so a high-contrast panel is still recognisably Prism.
     *
     * A compositor-sampled page goes through the same `View` tree, so this works on both paths —
     * unlike a shader tint, which would only touch the eye-buffer fallback.
     */
    fun applyHighContrast(root: View) {
        val color = runCatching {
            com.prism.launcher.theme.PrismThemes
                .modeFor(com.prism.launcher.nora.IosUi.isDark(root.context)).palette.text.toInt()
        }.getOrNull() ?: return
        highContrastWalk(root, color)
    }

    private fun highContrastWalk(view: View, color: Int) {
        if (view is TextView) {
            runCatching {
                view.setTextColor(color)
                view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, view.textSize * 1.12f)
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) highContrastWalk(view.getChildAt(index), color)
        }
    }

    /** Pixels a fallback panel renders at: the panel's own size, supersampled. */
    fun supersampledPixels(widthPx: Int): Int = (widthPx * SUPERSAMPLE).roundToInt()
}
