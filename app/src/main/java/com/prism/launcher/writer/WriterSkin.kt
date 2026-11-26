package com.prism.launcher.writer

import android.graphics.Color
import com.prism.launcher.theme.PrismThemes
import com.prism.launcher.theme.ThemeModeSpec
import com.prism.launcher.theme.WRITER_KEY_AUTO
import com.prism.launcher.theme.WRITER_KEY_PILL
import com.prism.launcher.theme.WRITER_KEY_ROUNDED
import com.prism.launcher.theme.WRITER_KEY_SQUARE
import com.prism.launcher.theme.WRITER_STYLE_AUTO
import com.prism.launcher.theme.WRITER_STYLE_CLAY
import com.prism.launcher.theme.WRITER_STYLE_FLAT
import com.prism.launcher.theme.WRITER_STYLE_GLASS
import com.prism.launcher.theme.WRITER_STYLE_IOS
import com.prism.launcher.theme.WRITER_STYLE_NEON
import com.prism.launcher.theme.WRITER_STYLE_PAPER
import com.prism.launcher.theme.WRITER_STYLE_TERMINAL
import com.prism.launcher.theme.WriterPresets

/**
 * Everything the keyboard renderer needs to paint one appearance.
 *
 * Colours are already resolved: the renderer never has to know whether it is drawing an iOS tray,
 * a terminal, or a palette-derived custom theme. That is what keeps the drawing code about shape
 * and the theme code about material.
 */
internal data class WriterSkin(
    val style: String,
    val panel: Int,
    val key: Int,
    val action: Int,
    val text: Int,
    val accent: Int,
    val onAccent: Int,
    val stroke: Int,
    val strokeDp: Float,
    val radiusDp: Float,
    val shadow: Boolean,
    val shadowAlpha: Int,
    val glow: Boolean,
    val font: String,
) {
    /** The glyphs that sit on the accent-filled search and return keys. */
    val accentActions: Boolean get() = true
}

internal object WriterSkins {

    fun current(dark: Boolean): WriterSkin {
        val theme = PrismThemes.active()
        val mode = if (dark) theme.dark else theme.light
        return resolve(theme.id, mode, dark)
    }

    /**
     * Resolves a mode's WriterSpec against its palette.
     *
     * The style decides the material first, then the WriterSpec overrides it. Keeping those steps
     * separate is what lets a theme builder start from a recognizable material and change only the
     * few things they care about.
     */
    fun resolve(themeId: String, mode: ThemeModeSpec, dark: Boolean): WriterSkin {
        val spec = WriterPresets.normalize(mode.writer)
        val palette = mode.palette
        val themeStyle = WriterPresets.styleFor(themeId)
        val style = when {
            spec.style != WRITER_STYLE_AUTO -> spec.style
            themeStyle != WRITER_STYLE_AUTO -> themeStyle
            else -> WRITER_STYLE_AUTO
        }

        val p = palette
        var panel: Int
        var key: Int
        var action: Int
        var text: Int
        var accent: Int
        var onAccent: Int
        var radius: Float
        var strokeDp: Float
        var stroke: Int
        var glow: Boolean
        var font = fontFor(mode)

        when (style) {
            WRITER_STYLE_IOS -> {
                // THE MATERIAL BELONGS TO THE STYLE, NOT THE ID. Saving an edited xOS theme gives it
                // a `user-...` id; keying the tray off "xos" would turn that copy into a flat white
                // palette keyboard. A theme that selects iOS gets the iOS tray, and can still set
                // custom colours in the WriterSpec if it wants a different one.
                val apple = true
                panel = if (apple) (if (dark) 0xFF1C1C1E.toInt() else 0xFFD1D5DB.toInt())
                else blend(p.background.toInt(), p.surface.toInt(), 0.55f)
                key = if (apple) (if (dark) 0xFF6B6B70.toInt() else 0xFFFFFFFF.toInt())
                else p.card.toInt()
                action = if (apple) (if (dark) 0xFF3A3A3D.toInt() else 0xFFACB3BD.toInt())
                else blend(p.surface.toInt(), p.raised.toInt(), 0.62f)
                text = p.text.toInt()
                accent = p.accent.toInt()
                onAccent = p.onAccent.toInt()
                radius = 7f
                strokeDp = 0f
                stroke = p.divider.toInt()
                glow = false
                font = "sans"
            }

            WRITER_STYLE_FLAT -> {
                panel = p.background.toInt()
                key = p.surface.toInt()
                action = blend(p.surface.toInt(), p.background.toInt(), 0.42f)
                text = p.text.toInt()
                accent = p.accent.toInt()
                onAccent = p.onAccent.toInt()
                radius = 0f
                strokeDp = 1f
                stroke = p.divider.toInt()
                glow = false
                font = "sans"
            }

            WRITER_STYLE_GLASS -> {
                panel = blend(p.background.toInt(), p.surface.toInt(), 0.78f)
                key = blend(p.surface.toInt(), p.card.toInt(), 0.72f)
                action = blend(p.surface.toInt(), p.raised.toInt(), 0.58f)
                text = p.text.toInt()
                accent = p.accent.toInt()
                onAccent = p.onAccent.toInt()
                radius = mode.shape.card.toFloat().coerceAtLeast(10f)
                strokeDp = 1f
                stroke = withAlpha(accent, 88)
                glow = true
                font = fontFor(mode)
            }

            WRITER_STYLE_TERMINAL -> {
                panel = if (dark) 0xFF050A06.toInt() else 0xFFF2F7F1.toInt()
                key = if (dark) 0xFF0B1510.toInt() else 0xFFFFFFFF.toInt()
                action = if (dark) 0xFF102018.toInt() else 0xFFE4EDE2.toInt()
                text = p.accent.toInt()
                accent = p.accent.toInt()
                onAccent = if (dark) 0xFF04120A.toInt() else 0xFFF5FFF7.toInt()
                radius = 2f
                strokeDp = 1f
                stroke = withAlpha(accent, 170)
                glow = false
                font = "mono"
            }

            WRITER_STYLE_PAPER -> {
                panel = p.background.toInt()
                key = p.card.toInt()
                action = blend(p.card.toInt(), p.raised.toInt(), 0.46f)
                text = p.text.toInt()
                accent = p.accent.toInt()
                onAccent = p.onAccent.toInt()
                radius = 6f
                strokeDp = 1f
                stroke = p.divider.toInt()
                glow = false
                font = "serif"
            }

            WRITER_STYLE_NEON -> {
                panel = blend(Color.BLACK, p.background.toInt(), 0.82f)
                key = blend(panel, p.surface.toInt(), 0.68f)
                action = blend(panel, p.raised.toInt(), 0.58f)
                text = p.accent.toInt()
                accent = if (p.accentAlt != 0L) p.accentAlt.toInt() else p.accent.toInt()
                onAccent = blend(panel, p.onAccent.toInt(), 0.92f)
                radius = mode.shape.card.toFloat().coerceAtLeast(9f)
                strokeDp = 1f
                stroke = withAlpha(accent, 180)
                glow = true
                font = "sans"
            }

            WRITER_STYLE_CLAY -> {
                panel = p.background.toInt()
                key = p.card.toInt()
                action = blend(p.card.toInt(), p.raised.toInt(), 0.40f)
                text = p.text.toInt()
                accent = p.accent.toInt()
                onAccent = p.onAccent.toInt()
                radius = mode.shape.card.toFloat().coerceAtLeast(16f)
                strokeDp = 0f
                stroke = p.divider.toInt()
                glow = false
                font = "rounded"
            }

            else -> {
                panel = blend(p.background.toInt(), p.surface.toInt(), 0.68f)
                key = p.card.toInt()
                action = blend(p.card.toInt(), p.raised.toInt(), 0.52f)
                text = p.text.toInt()
                accent = p.accent.toInt()
                onAccent = p.onAccent.toInt()
                radius = mode.shape.card.toFloat()
                strokeDp = if (mode.shape.border > 0) mode.shape.border.toFloat() else 0f
                stroke = p.divider.toInt()
                glow = false
                font = fontFor(mode)
            }
        }

        // THE SPEC'S COLOURS ARE TINTS, NOT REPLACEMENTS. Applying the chosen opacity over the
        // palette is what keeps a light theme's panel legible and a dark theme's keys from turning
        // into flat black holes when a user picks a custom tint.
        val panelBase = if (spec.panelColor != 0L) spec.panelColor.toInt() else panel
        panel = tint(panelBase, p.background.toInt(), spec.panelOpacity)
        val keyBase = if (spec.keyColor != 0L) spec.keyColor.toInt() else key
        key = tint(keyBase, panel, spec.keyOpacity)
        if (spec.textColor != 0L) text = spec.textColor.toInt()
        if (spec.accentColor != 0L) accent = spec.accentColor.toInt()

        if (spec.keyBorder > 0) {
            strokeDp = spec.keyBorder.toFloat()
            stroke = withAlpha(accent, 150)
        }

        radius = when (spec.keyShape) {
            WRITER_KEY_SQUARE -> 0f
            WRITER_KEY_PILL -> 24f
            WRITER_KEY_ROUNDED -> radius.coerceAtLeast(7f)
            WRITER_KEY_AUTO -> radius
            else -> radius
        }

        return WriterSkin(
            style = style,
            panel = panel,
            key = key,
            action = action,
            text = text,
            accent = accent,
            onAccent = onAccent,
            stroke = stroke,
            strokeDp = strokeDp,
            radiusDp = radius,
            shadow = spec.keyShadow,
            shadowAlpha = if (dark) 105 else 55,
            glow = spec.keyGlow,
            font = font,
        )
    }

    private fun fontFor(mode: ThemeModeSpec): String = when (mode.typography.family) {
        "mono" -> "mono"
        "serif" -> "serif"
        "rounded" -> "rounded"
        "condensed" -> "condensed"
        else -> "sans"
    }

    private fun tint(color: Int, background: Int, opacity: Int): Int {
        val alpha = (Color.alpha(color) / 255f) * (opacity.coerceIn(0, 100) / 100f)
        return blend(background, color, alpha)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    private fun blend(a: Int, b: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        return Color.argb(
            255,
            (Color.red(a) * (1f - t) + Color.red(b) * t).toInt().coerceIn(0, 255),
            (Color.green(a) * (1f - t) + Color.green(b) * t).toInt().coerceIn(0, 255),
            (Color.blue(a) * (1f - t) + Color.blue(b) * t).toInt().coerceIn(0, 255),
        )
    }
}
