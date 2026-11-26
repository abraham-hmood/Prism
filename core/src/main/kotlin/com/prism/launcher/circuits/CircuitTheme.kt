package com.prism.launcher.circuits

/**
 * Theme colours for the circuit chrome.
 *
 * The parts themselves keep their real-world body colours -- a resistor is still beige and an LED
 * dome still has its own colour -- but the page, breadboard, rails, holes and labels are chrome and
 * follow the user's selected Prism theme. Both platforms build this from their own palette so the
 * circuit page cannot drift away from the rest of the shell.
 */
data class CircuitTheme(
    val background: Int,
    val surface: Int,
    val raised: Int,
    val card: Int,
    val text: Int,
    val muted: Int,
    val faint: Int,
    val divider: Int,
    val accent: Int,
    val onAccent: Int,
    val warning: Int,
    val destructive: Int,
    val positive: Int,
    val negative: Int,
    val electron: Int = 0xFF42A5FF.toInt(),
) {
    val board: Int get() = background
    val boardGrid: Int get() = divider
    val boardHole: Int get() = muted
    val boardHoleInner: Int get() = background
    val boardLabel: Int get() = faint
    val railPositive: Int get() = positive
    val railNegative: Int get() = negative
}

/** Replaces the alpha channel of a packed ARGB colour. */
fun argbWithAlpha(color: Int, alpha: Int): Int =
    (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

/**
 * Mixes [from] toward [to] by [amount] (0..1) in straight sRGB.
 *
 * Used for board rails and highlighted rows: those need a tint of the theme accent or destructive
 * colour rather than either raw colour, so they stay legible in both light and dark themes.
 */
fun blendArgb(from: Int, to: Int, amount: Float): Int {
    val t = amount.coerceIn(0f, 1f)
    fun channel(shift: Int): Int {
        val a = (from ushr shift) and 0xFF
        val b = (to ushr shift) and 0xFF
        return (a + (b - a) * t).toInt().coerceIn(0, 255)
    }
    return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}
