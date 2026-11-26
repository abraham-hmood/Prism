package com.prism.launcher.systemui

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismThemes
import com.prism.launcher.theme.ThemeModeSpec
import com.prism.launcher.theme.ThemePalette
import com.prism.launcher.theme.ThemeSystemUiSpec

/** A small palette sampled from the current wallpaper. */
data class WallpaperPalette(
    val accent: Int,
    val accentAlt: Int,
    val average: Int,
)

/**
 * Samples the user's wallpaper once and keeps the result for a few minutes.
 *
 * The public WallpaperManager can hand back a large bitmap. Drawing it into a 48x48 buffer keeps
 * the scan cheap and is enough to pick a representative vivid colour. Nothing is stored: the
 * sampled colours live in memory only and are invalidated when Android reports a wallpaper change.
 */
object WallpaperPaletteStore {

    @Volatile private var cached: WallpaperPalette? = null
    @Volatile private var cachedAt = 0L
    private const val MAX_AGE_MS = 10 * 60 * 1000L

    fun invalidate() {
        cached = null
        cachedAt = 0L
    }

    fun load(context: Context, fallback: ThemePalette): WallpaperPalette {
        val now = System.currentTimeMillis()
        cached?.let { if (now - cachedAt < MAX_AGE_MS) return it }
        val sampled = runCatching { sample(context) }.getOrNull() ?: return WallpaperPalette(
            accent = fallback.accent.toInt(),
            accentAlt = fallback.accentAlt.toInt(),
            average = fallback.surface.toInt(),
        )
        cached = sampled
        cachedAt = now
        return sampled
    }

    private fun sample(context: Context): WallpaperPalette? {
        val manager = WallpaperManager.getInstance(context)
        val drawable: Drawable = manager.drawable ?: return null
        val source = if (drawable is BitmapDrawable) drawable.bitmap else null
        val bitmap = if (source != null) {
            Bitmap.createScaledBitmap(source, 48, 48, true)
        } else {
            Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).also { target ->
                val canvas = Canvas(target)
                drawable.setBounds(0, 0, target.width, target.height)
                drawable.draw(canvas)
            }
        }
        var best = 0
        var bestScore = 0f
        var second = 0
        var secondScore = 0f
        var red = 0L
        var green = 0L
        var blue = 0L
        var count = 0
        val hsv = FloatArray(3)
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val color = bitmap.getPixel(x, y)
                if (Color.alpha(color) < 128) continue
                red += Color.red(color)
                green += Color.green(color)
                blue += Color.blue(color)
                count++
                Color.colorToHSV(color, hsv)
                val score = hsv[1] * hsv[2] * (1f - kotlin.math.abs(hsv[2] - 0.62f))
                if (hsv[2] < 0.18f || hsv[1] < 0.10f) continue
                if (score > bestScore) {
                    second = best
                    secondScore = bestScore
                    best = color
                    bestScore = score
                } else if (score > secondScore) {
                    second = color
                    secondScore = score
                }
            }
        }
        if (bitmap !== source) bitmap.recycle()
        if (count == 0 || bestScore <= 0f) return null
        val average = Color.rgb(
            (red / count).toInt().coerceIn(0, 255),
            (green / count).toInt().coerceIn(0, 255),
            (blue / count).toInt().coerceIn(0, 255),
        )
        if (second == 0) {
            Color.colorToHSV(best, hsv)
            hsv[0] = (hsv[0] + 38f) % 360f
            second = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1].coerceAtLeast(0.35f), hsv[2]))
        }
        return WallpaperPalette(best, second, average)
    }
}

/** Everything a surface needs to draw itself, resolved once from the active theme and wallpaper. */
data class SystemUiStyle(
    val mode: ThemeModeSpec,
    val spec: ThemeSystemUiSpec,
    val dark: Boolean,
    val accent: Int,
    val accentAlt: Int,
    val text: Int,
    val muted: Int,
    val faint: Int,
    val surface: Int,
    val surfaceStrong: Int,
    val background: Int,
    val divider: Int,
    val onAccent: Int,
    val cardRadius: Int,
    val buttonRadius: Int,
    val typeface: Typeface,
) {
    companion object {
        fun resolve(context: Context): SystemUiStyle {
            val dark = IosUi.isDark(context)
            val mode = PrismThemes.mode(light = !dark)
            val palette = mode.palette
            val spec = mode.systemUi
            val wallpaper = WallpaperPaletteStore.load(context, palette)
            val wallAccent = visible(wallpaper.accent, dark)
            val wallAlt = visible(wallpaper.accentAlt, dark)
            val accent = if (spec.accentFromWallpaper) wallAccent else palette.accent.toInt()
            val accentAlt = if (spec.accentFromWallpaper) wallAlt else palette.accentAlt.toInt()
            val opacity = (spec.surfaceOpacity.coerceIn(30, 100) * 255 / 100)
            val radius = if (spec.corner > 0) spec.corner else mode.shape.card
            return SystemUiStyle(
                mode = mode,
                spec = spec,
                dark = dark,
                accent = accent,
                accentAlt = accentAlt,
                text = palette.text.toInt(),
                muted = palette.muted.toInt(),
                faint = palette.faint.toInt(),
                surface = withAlpha(palette.card.toInt(), opacity),
                surfaceStrong = withAlpha(palette.card.toInt(), maxOf(opacity, 238)),
                background = withAlpha(palette.background.toInt(), 244),
                divider = palette.divider.toInt(),
                onAccent = palette.onAccent.toInt(),
                cardRadius = dp(context, radius.toFloat()),
                buttonRadius = dp(context, mode.shape.button.toFloat()),
                typeface = typeface(mode.typography.family),
            )
        }

        private fun visible(color: Int, dark: Boolean): Int {
            val lum = androidx.core.graphics.ColorUtils.calculateLuminance(color)
            return when {
                dark && lum < 0.22 -> blend(color, Color.WHITE, 0.38f)
                !dark && lum > 0.86 -> blend(color, Color.BLACK, 0.22f)
                else -> color
            }
        }
    }
}

fun dp(context: Context, value: Float): Int = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP,
    value,
    context.resources.displayMetrics,
).toInt()

fun sp(context: Context, value: Float): Float = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_SP,
    value,
    context.resources.displayMetrics,
)

fun withAlpha(color: Int, alpha: Int): Int =
    (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

fun blend(color: Int, other: Int, amount: Float): Int {
    val a = amount.coerceIn(0f, 1f)
    val inverse = 1f - a
    return Color.rgb(
        (Color.red(color) * inverse + Color.red(other) * a).toInt(),
        (Color.green(color) * inverse + Color.green(other) * a).toInt(),
        (Color.blue(color) * inverse + Color.blue(other) * a).toInt(),
    )
}

fun typeface(family: String): Typeface = when (family) {
    "serif" -> Typeface.SERIF
    "mono" -> Typeface.MONOSPACE
    "condensed" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    "rounded" -> Typeface.create("sans-serif", Typeface.NORMAL)
    else -> Typeface.SANS_SERIF
}
