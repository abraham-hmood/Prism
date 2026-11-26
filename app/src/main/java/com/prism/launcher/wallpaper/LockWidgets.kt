package com.prism.launcher.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Base64
import android.view.View
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.nora.IosUi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A widget placed on the lock screen.
 *
 * Positions and sizes are fractions of the lock-screen canvas rather than pixels. The lock screen
 * and the editor are different sizes, and a phone rotates: a layout stored in pixels would move
 * every widget the first time it was drawn anywhere but the screen it was made on.
 *
 * [preview] is a small JPEG of an AppWidget provider, encoded base64. A RemoteViews tree cannot be
 * placed directly in an ordinary ViewGroup, so the lock screen draws the provider's own preview.
 * The alternative -- pretending only Prism's built-ins are the user's widgets -- is the reason the
 * first version of this editor was not a real widget editor.
 */
data class LockWidget(
    val id: String,
    val type: String,
    val label: String,
    var x: Float,
    var y: Float,
    var w: Float,
    var h: Float,
    val provider: String = "",
    val preview: String = "",
    /** Text style, set from the editor's style menu: a [LockTextStyle] font spec, or "" for the default. */
    val font: String = "",
    /** Text colour, or null for the widget's own. */
    val color: Int? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
) {
    fun copyFrame(): LockWidget = copy()

    /** Widgets whose content is text, and so can be styled. An app widget is the provider's own picture. */
    val isText: Boolean get() = type != APP_WIDGET

    companion object {
        const val CLOCK = "clock"
        const val DATE = "date"
        const val WEATHER = "weather"
        const val BATTERY = "battery"
        const val MUSIC = "music"
        const val CALENDAR = "calendar"
        const val QUOTE = "quote"
        const val APP_WIDGET = "app_widget"
    }
}

object LockWidgetStore {
    private const val PREFS = "prism_lock_widgets"
    private const val KEY = "layout_v1"

    fun defaults(): MutableList<LockWidget> = mutableListOf(
        LockWidget("clock", LockWidget.CLOCK, "Clock", 0.08f, 0.06f, 0.84f, 0.135f),
        LockWidget("date", LockWidget.DATE, "Date", 0.15f, 0.205f, 0.70f, 0.048f),
    )

    fun load(context: Context): MutableList<LockWidget> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)
        if (raw == null) return defaults()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id")
                val type = item.optString("type")
                if (id.isBlank() || type.isBlank()) return@mapNotNull null
                LockWidget(
                    id = id,
                    type = type,
                    label = item.optString("label", type),
                    x = item.optDouble("x", 0.08).toFloat(),
                    y = item.optDouble("y", 0.06).toFloat(),
                    w = item.optDouble("w", 0.84).toFloat(),
                    h = item.optDouble("h", 0.11).toFloat(),
                    provider = item.optString("provider"),
                    preview = item.optString("preview"),
                    font = item.optString("font"),
                    color = if (item.has("color")) item.optLong("color").toInt() else null,
                    bold = item.optBoolean("bold"),
                    italic = item.optBoolean("italic"),
                    underline = item.optBoolean("underline"),
                )
            }.toMutableList()
        }.getOrDefault(defaults())
    }

    fun save(context: Context, widgets: List<LockWidget>) {
        val array = JSONArray()
        widgets.forEach { widget ->
            array.put(JSONObject().apply {
                put("id", widget.id)
                put("type", widget.type)
                put("label", widget.label)
                put("x", widget.x)
                put("y", widget.y)
                put("w", widget.w)
                put("h", widget.h)
                put("provider", widget.provider)
                put("preview", widget.preview)
                if (widget.font.isNotBlank()) put("font", widget.font)
                widget.color?.let { put("color", it.toLong() and 0xFFFFFFFFL) }
                if (widget.bold) put("bold", true)
                if (widget.italic) put("italic", true)
                if (widget.underline) put("underline", true)
            })
        }
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, array.toString()).apply()
    }

    /**
     * The lock screen's real size in pixels, recorded by the lock screen itself every time it lays
     * out. Widget frames are fractions of THIS size; the editor's preview is drawn at this aspect
     * ratio so a fraction means the same place and the same shape in both.
     */
    fun saveLockSize(context: Context, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt("lock_w", 0) == width && prefs.getInt("lock_h", 0) == height) return
        prefs.edit().putInt("lock_w", width).putInt("lock_h", height).apply()
    }

    /** The recorded lock size, or the full display (the lock screen is edge to edge) before the first lock. */
    fun lockSize(context: Context): Pair<Int, Int> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val w = prefs.getInt("lock_w", 0)
        val h = prefs.getInt("lock_h", 0)
        if (w > 0 && h > 0) return w to h
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            manager.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            manager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    fun newWidget(type: String, label: String, provider: String = "", preview: String = ""): LockWidget {
        val id = if (type == LockWidget.CLOCK || type == LockWidget.DATE) {
            "$type-${UUID.randomUUID().toString().take(6)}"
        } else {
            "${type.take(8)}-${UUID.randomUUID().toString().take(6)}"
        }
        return LockWidget(id, type, label, 0.1f, 0.36f, 0.8f, 0.105f, provider, preview)
    }
}

/** Colours and text metrics shared by the editor canvas and the real lock screen. */
data class LockWidgetPalette(
    val text: Int,
    val muted: Int,
    val card: Int,
    val accent: Int,
    val onAccent: Int,
)

object LockWidgetRenderer {

    fun palette(context: Context): LockWidgetPalette = LockWidgetPalette(
        text = IosUi.label(context),
        muted = IosUi.secondaryLabel(context),
        card = IosUi.cardBackground(context),
        accent = IosUi.accent(context),
        onAccent = IosUi.palette(context).onAccent.toInt(),
    )

    fun previewBitmaps(widgets: List<LockWidget>): Map<String, Bitmap> {
        val result = HashMap<String, Bitmap>()
        for (widget in widgets) {
            if (widget.preview.isBlank()) continue
            runCatching {
                val bytes = Base64.decode(widget.preview, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()?.let { result[widget.id] = it }
        }
        return result
    }

    /**
     * Draws the widget layer. [selectedId] is only used by the editor; the lock screen passes null
     * and never draws a selection or handles.
     */
    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        widgets: List<LockWidget>,
        selectedId: String?,
        handles: Boolean,
        palette: LockWidgetPalette,
        previews: Map<String, Bitmap> = emptyMap(),
        time: Long = System.currentTimeMillis(),
    ) {
        if (width <= 0f || height <= 0f) return
        for (widget in widgets) {
            val rect = frame(widget, width, height)
            drawWidget(canvas, rect, widget, palette, previews[widget.id], time, width, height)
        }
        // Handles are drawn last, so a later widget cannot paint over the selected widget's grips.
        widgets.firstOrNull { it.id == selectedId }?.let { selected ->
            drawSelection(canvas, frame(selected, width, height), palette, handles)
        }
    }

    /** The clock widget's digits, laid out exactly as [drawWidget] draws them. */
    fun clockGlyphs(widget: LockWidget, width: Float, height: Float, time: Long = System.currentTimeMillis()): RectF? {
        if (width <= 0f || height <= 0f) return null
        val rect = frame(widget, width, height)
        val text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(time))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = min(rect.height() * 0.92f, rect.width() / 2.9f)
            textAlign = Paint.Align.CENTER
        }
        LockTextStyle.apply(paint, widget, Typeface.create("sans-serif-light", Typeface.NORMAL))
        val baseline = rect.bottom - paint.descent() * 0.2f
        val bounds = android.graphics.Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        val half = paint.measureText(text) / 2f
        return RectF(rect.centerX() - half, baseline + bounds.top, rect.centerX() + half, baseline + bounds.bottom)
    }

    fun frame(widget: LockWidget, width: Float, height: Float) = RectF(
        widget.x * width,
        widget.y * height,
        (widget.x + widget.w) * width,
        (widget.y + widget.h) * height,
    )

    private fun drawWidget(
        canvas: Canvas,
        rect: RectF,
        widget: LockWidget,
        palette: LockWidgetPalette,
        preview: Bitmap?,
        time: Long,
        width: Float,
        height: Float,
    ) {
        val dense = rect.height()
        val hasCard = widget.type !in setOf(LockWidget.CLOCK, LockWidget.DATE, LockWidget.QUOTE)
        if (hasCard) {
            val fill = withAlpha(palette.card, 0xD8)
            canvas.drawRoundRect(rect, dense * 0.18f, dense * 0.18f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = fill
            })
        }

        when (widget.type) {
            LockWidget.CLOCK -> {
                val text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(time))
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = palette.text
                    // The rail's miniature is much narrower than the real widget; sizing on
                    // height alone made "21:46" spill out of its card as "21:4".
                    textSize = min(rect.height() * 0.92f, rect.width() / 2.9f)
                    textAlign = Paint.Align.CENTER
                }
                LockTextStyle.apply(paint, widget, Typeface.create("sans-serif-light", Typeface.NORMAL))
                canvas.drawText(text, rect.centerX(), rect.bottom - paint.descent() * 0.2f, paint)
            }

            LockWidget.DATE -> {
                val text = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date(time))
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = palette.muted
                    textSize = rect.height() * 0.62f
                    textAlign = Paint.Align.CENTER
                }
                LockTextStyle.apply(paint, widget, null)
                val shown = ellipsize(text, paint, rect.width())
                canvas.drawText(shown, rect.centerX(), rect.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
            }

            LockWidget.QUOTE -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = palette.text
                    textSize = rect.height() * 0.27f
                    textAlign = Paint.Align.CENTER
                }
                LockTextStyle.apply(paint, widget, Typeface.create("sans-serif-light", Typeface.ITALIC))
                val quote = ellipsize("Make it a good day.", paint, rect.width())
                canvas.drawText(quote, rect.centerX(), rect.centerY(), paint)
            }

            LockWidget.APP_WIDGET -> {
                if (preview != null) {
                    drawCenterCrop(canvas, preview, rect)
                } else {
                    drawIconText(canvas, rect, "▦", widget.label, palette, widget)
                }
            }

            LockWidget.WEATHER -> drawIconText(canvas, rect, "☀", "18°  Clear", palette, widget)
            LockWidget.BATTERY -> drawIconText(canvas, rect, "▭", "84%  charging", palette, widget)
            LockWidget.MUSIC -> drawIconText(canvas, rect, "♫", "Now playing", palette, widget)
            LockWidget.CALENDAR -> drawIconText(canvas, rect, "▤", "Today · 3 events", palette, widget)
            else -> drawIconText(canvas, rect, "◇", widget.label, palette, widget)
        }
    }

    private fun drawIconText(
        canvas: Canvas,
        rect: RectF,
        icon: String,
        label: String,
        palette: LockWidgetPalette,
        widget: LockWidget? = null,
    ) {
        val pad = rect.height() * 0.16f
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.accent
            textSize = rect.height() * 0.34f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        canvas.drawText(icon, rect.left + pad, rect.centerY() - (iconPaint.ascent() + iconPaint.descent()) / 2f, iconPaint)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.text
            textSize = rect.height() * 0.24f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        widget?.let { LockTextStyle.apply(labelPaint, it, Typeface.create("sans-serif-medium", Typeface.NORMAL)) }
        val x = rect.left + pad + iconPaint.measureText(icon) + pad * 0.55f
        val maxWidth = rect.right - pad - x
        val shown = ellipsize(label, labelPaint, maxWidth)
        canvas.drawText(shown, x, rect.centerY() - (labelPaint.ascent() + labelPaint.descent()) / 2f, labelPaint)
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }

    private fun drawCenterCrop(canvas: Canvas, source: Bitmap, dst: RectF) {
        if (source.width <= 0 || source.height <= 0) return
        val scale = max(dst.width() / source.width, dst.height() / source.height)
        val drawW = source.width * scale
        val drawH = source.height * scale
        val src = android.graphics.Rect(
            ((drawW - dst.width()) / (2f * scale)).roundToInt(),
            ((drawH - dst.height()) / (2f * scale)).roundToInt(),
            ((drawW + dst.width()) / (2f * scale)).roundToInt(),
            ((drawH + dst.height()) / (2f * scale)).roundToInt(),
        )
        val layer = canvas.saveLayer(dst, null)
        val path = Path().apply { addRoundRect(dst, dst.height() * 0.18f, dst.height() * 0.18f, Path.Direction.CW) }
        canvas.clipPath(path)
        canvas.drawBitmap(source, src, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        canvas.restoreToCount(layer)
    }

    private val handlePoints = listOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f, 0f to 0.5f, 1f to 0.5f, 0.5f to 0f, 0.5f to 1f)

    fun drawSelection(canvas: Canvas, rect: RectF, palette: LockWidgetPalette, handles: Boolean) {
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.accent
            style = Paint.Style.STROKE
            strokeWidth = max(1.5f, rect.height() * 0.035f)
        }
        canvas.drawRoundRect(rect, rect.height() * 0.18f, rect.height() * 0.18f, border)
        if (!handles) return
        val radius = max(5f, rect.height() * 0.055f)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accent }
        val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.card }
        for ((fx, fy) in handlePoints) {
            val x = rect.left + (rect.width() * fx)
            val y = rect.top + (rect.height() * fy)
            canvas.drawCircle(x, y, radius, dot)
            canvas.drawCircle(x, y, radius * 0.42f, inner)
        }
    }

    /**
     * The nearest handle within a comfortable touch radius, or -1. Kept in the same order as
     * [handlePoints]: TL, TR, BR, BL, L, R, T, B.
     */
    fun handleAt(rect: RectF, x: Float, y: Float, touchRadius: Float): Int {
        var best = -1
        var bestDistance = touchRadius
        handlePoints.forEachIndexed { index, (fx, fy) ->
            val distance = kotlin.math.hypot(
                x - (rect.left + rect.width() * fx),
                y - (rect.top + rect.height() * fy),
            )
            if (distance <= bestDistance) {
                best = index
                bestDistance = distance
            }
        }
        return best
    }

    fun frameForHandle(handle: Int, start: LockWidget, dx: Float, dy: Float, minW: Float, minH: Float): LockWidget {
        var left = start.x
        var top = start.y
        var right = start.x + start.w
        var bottom = start.y + start.h
        when (handle) {
            0 -> { left += dx; top += dy }
            1 -> { right += dx; top += dy }
            2 -> { right += dx; bottom += dy }
            3 -> { left += dx; bottom += dy }
            4 -> left += dx
            5 -> right += dx
            6 -> top += dy
            7 -> bottom += dy
        }
        if (right - left < minW) {
            if (handle in setOf(0, 3, 4)) left = right - minW else right = left + minW
        }
        if (bottom - top < minH) {
            if (handle in setOf(0, 1, 6)) top = bottom - minH else bottom = top + minH
        }
        return start.copy().apply {
            x = left.coerceIn(0f, 1f - minW)
            y = top.coerceIn(0f, 1f - minH)
            w = (right - left).coerceIn(minW, 1f - x)
            h = (bottom - top).coerceIn(minH, 1f - y)
        }
    }

    fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

    fun centersOverlap(a: LockWidget, b: LockWidget): Boolean =
        a.x < b.x + b.w && a.x + a.w > b.x && a.y < b.y + b.h && a.y + a.h > b.y

    fun reflow(items: List<LockWidget>, anchorId: String) {
        val anchor = items.firstOrNull { it.id == anchorId } ?: return
        val gap = 0.012f
        val minH = 0.035f
        for (other in items) {
            if (other.id == anchor.id) continue
            if (!centersOverlap(anchor, other)) continue
            val anchorCenter = anchor.y + anchor.h / 2f
            val otherCenter = other.y + other.h / 2f
            if (otherCenter >= anchorCenter) {
                other.y = (anchor.y + anchor.h + gap).coerceIn(0f, 1f - minH)
                if (centersOverlap(anchor, other)) {
                    other.h = (1f - other.y).coerceAtLeast(minH)
                }
            } else {
                val bottom = anchor.y - gap
                if (bottom - other.y >= minH) {
                    other.h = bottom - other.y
                } else {
                    other.y = (anchor.y + anchor.h + gap).coerceIn(0f, 1f - minH)
                }
            }
        }
        // Settle any remaining overlap between widgets pushed into one another. The pass is
        // deliberately small: a handful of widgets on a lock screen, not a general solver.
        val sorted = items.sortedBy { it.y }
        for (i in sorted.indices) {
            for (j in i + 1 until sorted.size) {
                val upper = sorted[i]
                val lower = sorted[j]
                if (!centersOverlap(upper, lower)) continue
                lower.y = (upper.y + upper.h + gap).coerceIn(0f, 1f - minH)
                if (centersOverlap(upper, lower)) {
                    lower.h = (1f - lower.y).coerceAtLeast(minH)
                }
            }
        }
    }

    /** A real, small rendering of a widget, used in the editor's draggable rail. */
    fun drawMini(
        canvas: Canvas,
        width: Float,
        height: Float,
        widget: LockWidget,
        palette: LockWidgetPalette,
        preview: Bitmap?,
    ) {
        val pad = max(3f, height * 0.07f)
        val rect = RectF(pad, pad, width - pad, height - pad)
        val scaled = LockWidget(
            widget.id, widget.type, widget.label, 0f, 0f, 1f, 1f, widget.provider, widget.preview,
        )
        drawWidget(canvas, rect, scaled, palette, preview, System.currentTimeMillis(), width, height)
    }

    fun decodePreview(widget: LockWidget): Bitmap? = runCatching {
        val bytes = Base64.decode(widget.preview, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    fun drawableToBitmap(drawable: Drawable, size: Int = 240): Bitmap {
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: size
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: size
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
        return bitmap
    }
}

/** The widget layer on the real lock screen. Transparent, non-interactive, above the wallpaper. */
class LockWidgetLayerView(context: Context) : View(context) {

    private var widgets: MutableList<LockWidget> = LockWidgetStore.load(context)
    private var previews: Map<String, Bitmap> = LockWidgetRenderer.previewBitmaps(widgets)
    private val palette = LockWidgetRenderer.palette(context)

    /**
     * Widget types the host draws itself. The xOS lock screen owns the clock and date as part of
     * its iOS-style chrome, so it must not also draw the user's clock/date widgets underneath --
     * two clocks on one lock screen is exactly the kind of seam this layer is meant to avoid.
     */
    var excludeTypes: Set<String> = emptySet()

    /**
     * When set, only these types are drawn. The lock screen splits its widgets into two layers --
     * the clock below the depth cutout, everything else above it -- exactly like iOS, where the
     * subject can pass in front of the time but never in front of a widget or the date.
     */
    var includeTypes: Set<String>? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun refresh() {
        widgets = LockWidgetStore.load(context)
        previews = LockWidgetRenderer.previewBitmaps(widgets)
        invalidate()
    }

    /** The editor's live, not-yet-saved layout: the preview draws exactly what the lock will. */
    fun setWidgets(list: List<LockWidget>) {
        val sameArt = list.size == widgets.size && list.zip(widgets).all { (a, b) -> a.id == b.id && a.preview == b.preview }
        widgets = list.map { it.copyFrame() }.toMutableList()
        if (!sameArt) previews = LockWidgetRenderer.previewBitmaps(widgets)
        invalidate()
    }

    /**
     * The boxes of the widgets this layer draws, for the depth layer: the clock by its digits (so
     * the legibility rule judges the time, not the empty frame around it), the rest by their frames.
     */
    fun depthTargets(): List<com.prism.launcher.lock.DepthLayerView.Target> {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return emptyList()
        return shown().mapNotNull { widget ->
            if (widget.type == LockWidget.CLOCK) {
                LockWidgetRenderer.clockGlyphs(widget, w, h)?.let { com.prism.launcher.lock.DepthLayerView.Target(it, clock = true) }
            } else {
                com.prism.launcher.lock.DepthLayerView.Target(LockWidgetRenderer.frame(widget, w, h))
            }
        }
    }

    /** Every widget in the layout, whether or not this layer draws it. */
    fun all(): List<LockWidget> = widgets

    /** The widgets this layer draws, after the include/exclude filters. */
    fun shown(): List<LockWidget> = widgets.filter { w ->
        (includeTypes?.contains(w.type) ?: true) && w.type !in excludeTypes
    }

    /** A tick, not a reload: the clock changes, the layout does not. */
    fun updateTime() {
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        LockWidgetRenderer.draw(
            canvas = canvas,
            width = width.toFloat(),
            height = height.toFloat(),
            widgets = shown(),
            selectedId = null,
            handles = false,
            palette = palette,
            previews = previews,
        )
    }
}

/**
 * The editor's centre. It draws the wallpaper, the lock-screen chrome and the editable widget
 * layer, and owns moving, resizing and automatic reflow.
 */
class LockWidgetCanvas(context: Context) : View(context) {

    private var widgets: MutableList<LockWidget> = LockWidgetStore.load(context)
    private var previews: Map<String, Bitmap> = LockWidgetRenderer.previewBitmaps(widgets)
    private var wallpaper: Bitmap? = null
    private var selectedId: String? = null
    private var gestureStart: List<LockWidget> = emptyList()
    private var gestureWidget: LockWidget? = null
    private var gestureMode = 0 // 0 none, 1 move, 2 resize
    private var gestureHandle = -1
    /** True once the finger has travelled past the touch slop: a drag, not a tap. */
    private var dragged = false
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    /** A text widget was tapped (not dragged): the editor opens its style menu. */
    var onStyleRequest: ((LockWidget) -> Unit)? = null

    /** Replaces a widget's style (same id) and saves, so the preview and the lock screen both update. */
    fun restyle(updated: LockWidget) {
        val index = widgets.indexOfFirst { it.id == updated.id }
        if (index < 0) return
        val frame = widgets[index]
        widgets[index] = updated.copy(x = frame.x, y = frame.y, w = frame.w, h = frame.h)
        commit()
    }
    private var downX = 0f
    private var downY = 0f
    private val palette = LockWidgetRenderer.palette(context)

    /** The real lock screen at its real size; drawn scaled into [frame]. */
    private var stage: com.prism.launcher.lock.LockPreviewStage? = null

    /** Where the lock screen sits in this view: the lock's own aspect ratio, as large as fits. */
    private val frame = RectF()

    var onChange: ((List<LockWidget>) -> Unit)? = null
    var draggingWidget: LockWidget? = null

    init {
        isClickable = true
        isFocusable = true
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        setOnDragListener { _, event ->
            if (event.action == android.view.DragEvent.ACTION_DROP) {
                val incoming = draggingWidget
                if (incoming != null) {
                    placeFrame()
                    addWidget(
                        incoming,
                        (event.x - frame.left) / frame.width().coerceAtLeast(1f),
                        (event.y - frame.top) / frame.height().coerceAtLeast(1f),
                    )
                }
                draggingWidget = null
                true
            } else {
                event.action == android.view.DragEvent.ACTION_DRAG_STARTED
            }
        }
    }

    fun setWallpaper(bitmap: Bitmap?) {
        wallpaper = bitmap
        val (lockWidth, lockHeight) = LockWidgetStore.lockSize(context)
        stage = runCatching {
            com.prism.launcher.lock.LockPreviewStage(context, bitmap, lockWidth, lockHeight) { postInvalidate() }
                .also { it.setWidgets(widgets) }
        }.onFailure { com.prism.launcher.PrismLogger.logInfo("PrismLockEditor", "Preview unavailable: ${it.message}") }.getOrNull()
        invalidate()
    }

    /** Pushes the live layout into the preview. Called on every change, including mid-drag. */
    private fun staged() {
        stage?.setWidgets(widgets)
        invalidate()
    }

    private fun placeFrame() {
        val lock = stage?.let { it.lockWidth to it.lockHeight } ?: LockWidgetStore.lockSize(context)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || lock.first <= 0 || lock.second <= 0) {
            frame.set(0f, 0f, w, h)
            return
        }
        val scale = min(w / lock.first, h / lock.second)
        val fw = lock.first * scale
        val fh = lock.second * scale
        frame.set((w - fw) / 2f, (h - fh) / 2f, (w + fw) / 2f, (h + fh) / 2f)
    }

    fun currentWidgets(): List<LockWidget> = widgets.map { it.copyFrame() }

    fun selectedOrNull(): LockWidget? = widgets.firstOrNull { it.id == selectedId }

    fun addWidget(source: LockWidget, dropX: Float = 0.1f, dropY: Float = 0.38f) {
        val widget = source.copy(
            id = source.id.ifBlank { UUID.randomUUID().toString() },
            x = (dropX - 0.3f).coerceIn(0f, 0.5f),
            y = (dropY - 0.04f).coerceIn(0f, 0.55f),
            // The rail's own geometry: the clock is taller than a one-line app widget, and a
            // drop should keep the shape the user saw in the preview.
            w = source.w.coerceIn(0.12f, 1f),
            h = source.h.coerceIn(0.035f, 0.6f),
        )
        // A widget dragged from the rail keeps its identity only when it is not already present;
        // the built-in clock is already on the screen, so dragging it again should not silently
        // replace the one the user selected.
        val placed = if (widgets.any { it.id == widget.id }) {
            widget.copy(id = "${widget.type}-${UUID.randomUUID().toString().take(6)}")
        } else widget
        widgets.add(placed)
        selectedId = placed.id
        LockWidgetRenderer.reflow(widgets, placed.id)
        commit()
    }

    fun removeSelected() {
        val id = selectedId ?: return
        widgets.removeAll { it.id == id }
        selectedId = null
        commit()
    }

    fun reset() {
        widgets = LockWidgetStore.defaults()
        stage?.setWidgets(widgets)
        previews = LockWidgetRenderer.previewBitmaps(widgets)
        selectedId = null
        commit()
    }

    private fun commit() {
        previews = LockWidgetRenderer.previewBitmaps(widgets)
        LockWidgetStore.save(context, widgets)
        onChange?.invoke(widgets.map { it.copyFrame() })
        staged()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        placeFrame()
        val fw = frame.width()
        val fh = frame.height()
        val corner = fw * 0.09f
        val clip = Path().apply { addRoundRect(frame, corner, corner, Path.Direction.CW) }

        canvas.save()
        canvas.clipPath(clip)
        val current = stage
        if (current != null) {
            // The real lock screen, scaled from its real size into the frame.
            canvas.translate(frame.left, frame.top)
            canvas.scale(fw / current.lockWidth, fh / current.lockHeight)
            current.draw(canvas)
        } else {
            canvas.drawColor(palette.card)
        }
        canvas.restore()

        // Only the editing affordance is drawn here: the selected widget's outline and grips, on
        // the same frame the lock screen uses for that widget.
        widgets.firstOrNull { it.id == selectedId }?.let { selected ->
            val r = LockWidgetRenderer.frame(selected, fw, fh).apply { offset(frame.left, frame.top) }
            LockWidgetRenderer.drawSelection(canvas, r, palette, true)
        }
        canvas.drawRoundRect(frame, corner, corner, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = resources.displayMetrics.density * 1.5f
            color = LockWidgetRenderer.withAlpha(palette.muted, 0x66)
        })
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        placeFrame()
        // Everything below is in the lock screen's own frame, so a fraction means the same thing
        // here as it does on the lock screen.
        val w = frame.width().coerceAtLeast(1f)
        val h = frame.height().coerceAtLeast(1f)
        val ex = event.x - frame.left
        val ey = event.y - frame.top
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = ex
                downY = ey
                dragged = false
                val selected = widgets.firstOrNull { it.id == selectedId }
                val handle = selected?.let {
                    LockWidgetRenderer.handleAt(
                        LockWidgetRenderer.frame(it, w, h),
                        ex, ey,
                        resources.displayMetrics.density * 22f,
                    )
                } ?: -1
                if (selected != null && handle >= 0) {
                    gestureMode = 2
                    gestureHandle = handle
                    gestureWidget = selected.copyFrame()
                    gestureStart = widgets.map { it.copyFrame() }
                    return true
                }
                val hit = widgets.asReversed().firstOrNull {
                    LockWidgetRenderer.frame(it, w, h).contains(ex, ey)
                }
                selectedId = hit?.id
                invalidate()
                if (hit != null) {
                    gestureMode = 1
                    gestureWidget = hit.copyFrame()
                    gestureStart = widgets.map { it.copyFrame() }
                } else {
                    gestureMode = 0
                    gestureWidget = null
                }
                return true
            }

            android.view.MotionEvent.ACTION_MOVE -> {
                val original = gestureWidget ?: return true
                if (!dragged) {
                    // A finger never holds perfectly still: below the slop it is still a tap.
                    if (kotlin.math.hypot(ex - downX, ey - downY) < slop) return true
                    dragged = true
                }
                val dx = (ex - downX) / w
                val dy = (ey - downY) / h
                when (gestureMode) {
                    1 -> {
                        replaceWidgets(gestureStart)
                        val current = widgets.firstOrNull { it.id == original.id } ?: return true
                        current.x = (original.x + dx).coerceIn(0f, 1f - current.w)
                        current.y = (original.y + dy).coerceIn(0f, 1f - current.h)
                        LockWidgetRenderer.reflow(widgets, current.id)
                    }

                    2 -> {
                        replaceWidgets(gestureStart)
                        val resized = LockWidgetRenderer.frameForHandle(
                            gestureHandle, original, dx, dy, 0.12f, 0.035f,
                        )
                        widgets.firstOrNull { it.id == original.id }?.let {
                            it.x = resized.x; it.y = resized.y; it.w = resized.w; it.h = resized.h
                            LockWidgetRenderer.reflow(widgets, it.id)
                        }
                    }
                }
                staged()
                return true
            }

            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                val tapped = event.actionMasked == android.view.MotionEvent.ACTION_UP && gestureMode == 1 && !dragged
                if (gestureMode != 0) {
                    gestureMode = 0
                    commit()
                }
                if (tapped) {
                    widgets.firstOrNull { it.id == selectedId }?.takeIf { it.isText }?.let { widget ->
                        performClick()
                        onStyleRequest?.invoke(widget.copyFrame())
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun replaceWidgets(source: List<LockWidget>) {
        widgets = source.map { it.copyFrame() }.toMutableList()
    }
}
