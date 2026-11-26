package com.prism.launcher.wallpaper

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import java.io.File

/**
 * A lock widget's text style -- font, colour, bold, italic, underline -- applied the same way by
 * every renderer: the widget layer, the xOS glass clock, the editor's preview. One helper, so the
 * preview and the lock screen cannot drift apart.
 *
 * A font is stored as a spec string: "family:<name>" for a system family ("sans-serif", "serif",
 * "cursive"...) or "file:<path>" for a font file (the user's imported font, Nasalization, or a file
 * in /system/fonts). Empty means "the widget's own default".
 */
object LockTextStyle {

    class Choice(val label: String, val spec: String)

    private val cache = HashMap<String, Typeface?>()

    /** The typeface a spec names, or null when it cannot be loaded. */
    fun typeface(spec: String): Typeface? {
        if (spec.isBlank()) return null
        synchronized(cache) {
            if (cache.containsKey(spec)) return cache[spec]
            val loaded = runCatching {
                when {
                    spec.startsWith("family:") -> Typeface.create(spec.removePrefix("family:"), Typeface.NORMAL)
                    spec.startsWith("file:") -> File(spec.removePrefix("file:")).takeIf { it.isFile }?.let { Typeface.createFromFile(it) }
                    else -> null
                }
            }.getOrNull()
            cache[spec] = loaded
            return loaded
        }
    }

    /**
     * Styles [paint] for [widget]: its font (else [fallback]), bold and italic (synthesised when the
     * font has no such face), underline, and its colour (else [fallbackColor]).
     */
    fun apply(paint: Paint, widget: LockWidget, fallback: Typeface?, fallbackColor: Int? = null) {
        val base = typeface(widget.font) ?: fallback ?: Typeface.DEFAULT
        val style = (if (widget.bold) Typeface.BOLD else 0) or (if (widget.italic) Typeface.ITALIC else 0)
        val face = if (style == 0) base else Typeface.create(base, style)
        paint.typeface = face
        // A file font usually has one face: create(base, BOLD) hands back the same regular glyphs.
        paint.isFakeBoldText = widget.bold && !face.isBold
        paint.textSkewX = if (widget.italic && !face.isItalic) -0.22f else 0f
        paint.isUnderlineText = widget.underline
        val color = widget.color ?: fallbackColor
        if (color != null) paint.color = color
    }

    /** Every font the user can pick: none (the widget's default), the user's own, then the system's. */
    fun choices(context: Context): List<Choice> {
        val out = ArrayList<Choice>()
        out += Choice("Default", "")
        // The user's fonts: the one imported in Settings, and Nasalization once it has been fetched.
        val custom = com.prism.launcher.PrismSettings.getCustomFontPath()
        listOfNotNull(
            custom.takeIf { it.isNotBlank() }?.let(::File),
            File(context.filesDir, "custom_font.ttf"),
            runCatching { com.prism.launcher.FontEngine.nasalizationFile() }.getOrNull(),
        ).filter { it.isFile }.distinctBy { it.canonicalPath }.forEach { file ->
            out += Choice("${pretty(file.nameWithoutExtension)} (yours)", "file:${file.absolutePath}")
        }
        // The platform's named families, which always resolve.
        listOf(
            "sans-serif" to "Sans Serif", "sans-serif-light" to "Sans Serif Light", "sans-serif-thin" to "Sans Serif Thin",
            "sans-serif-medium" to "Sans Serif Medium", "sans-serif-black" to "Sans Serif Black",
            "sans-serif-condensed" to "Sans Serif Condensed", "serif" to "Serif", "monospace" to "Monospace",
            "serif-monospace" to "Serif Monospace", "casual" to "Casual", "cursive" to "Cursive",
            "sans-serif-smallcaps" to "Small Caps",
        ).forEach { (family, label) -> out += Choice(label, "family:$family") }
        // Font files shipped on the phone, one per family (Regular when there is one). The many
        // per-script Noto files are left out: they are fallbacks for other alphabets, not styles.
        val files = File("/system/fonts").listFiles { f ->
            f.isFile && (f.name.endsWith(".ttf", true) || f.name.endsWith(".otf", true)) && !f.name.startsWith("Noto", true)
        }.orEmpty()
        files.groupBy { it.nameWithoutExtension.substringBefore('-') }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .forEach { (family, group) ->
                val pick = group.firstOrNull { it.nameWithoutExtension.endsWith("-Regular", true) } ?: group.minByOrNull { it.name.length }!!
                out += Choice(pretty(family), "file:${pick.absolutePath}")
            }
        return out
    }

    /** "DancingScript" -> "Dancing Script", "custom_font" -> "Custom font". */
    private fun pretty(name: String): String =
        name.replace('_', ' ').replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").replaceFirstChar { it.uppercase() }

    /** Swatches for the colour menu; null is "the widget's own colour". */
    val COLORS: List<Pair<String, Int?>> = listOf(
        "Default" to null,
        "White" to 0xFFFFFFFF.toInt(), "Black" to 0xFF000000.toInt(), "Grey" to 0xFF8E8E93.toInt(),
        "Red" to 0xFFFF3B30.toInt(), "Orange" to 0xFFFF9500.toInt(), "Yellow" to 0xFFFFCC00.toInt(),
        "Green" to 0xFF34C759.toInt(), "Mint" to 0xFF00C7BE.toInt(), "Teal" to 0xFF30B0C7.toInt(),
        "Blue" to 0xFF007AFF.toInt(), "Indigo" to 0xFF5856D6.toInt(), "Purple" to 0xFFAF52DE.toInt(),
        "Pink" to 0xFFFF2D55.toInt(), "Brown" to 0xFFA2845E.toInt(), "Gold" to 0xFFE6C27A.toInt(),
    )

    /** "#RRGGBB" or "#AARRGGBB" (with or without #) to a colour; null when it is not one. */
    fun parseHex(text: String): Int? {
        val hex = text.trim().removePrefix("#")
        if (!hex.matches(Regex("[0-9a-fA-F]{6}|[0-9a-fA-F]{8}"))) return null
        val value = hex.toLong(16)
        return if (hex.length == 6) (0xFF000000L or value).toInt() else value.toInt()
    }

    fun hex(color: Int): String = "#%06X".format(color and 0xFFFFFF)
}
