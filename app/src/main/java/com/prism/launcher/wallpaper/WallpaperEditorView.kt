package com.prism.launcher.wallpaper

import android.app.WallpaperManager
import android.content.ClipData
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.nora.IosUi
import com.prism.launcher.widgets.PrismWidgetHost
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The right-hand widget rail and the centre lock-screen editor.
 *
 * The rail is a REAL preview of each widget, not a row of names. A provider's RemoteViews tree
 * cannot be embedded in a normal view hierarchy, so the provider's own preview image is carried in
 * the layout and drawn by the same renderer that draws the lock screen. Tapping adds a widget;
 * long-pressing starts a drag with the preview itself as the drag shadow.
 */
class WallpaperEditorView(context: Context) : FrameLayout(context) {

    private val canvas = LockWidgetCanvas(context)
    private val panel = LinearLayout(context)
    private val panelContent = LinearLayout(context)
    private val panelTitle = TextView(context)
    private val toggle = TextView(context)
    private var panelExpanded = true
    private var expandedWidth = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        setBackgroundColor(IosUi.groupedBackground(context))

        val centre = FrameLayout(context)
        centre.setPadding(dp(12f), dp(10f), dp(12f), dp(12f))
        centre.addView(canvas, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        // Reading and decoding the lock wallpaper can take a second on a large photo. The page
        // used to do it in the constructor, freezing the launcher for that whole second.
        Thread({
            val bitmap = loadLockWallpaper(context)
            mainHandler.post { canvas.setWallpaper(bitmap) }
        }, "prism-wallpaper-editor").apply { isDaemon = true }.start()
        addView(centre, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))

        // Tapping a text widget opens its style menu; every pick is saved, so the preview and the
        // lock screen show it at once.
        canvas.onStyleRequest = { widget ->
            LockTextStyleMenu.show(context, widget) { updated -> canvas.restyle(updated) }
        }

        buildPanel()
        // An overlay rather than a second weighted column: with the page's own rail there is not
        // enough width on a phone for a centre column between two rails. The drawer covers the
        // right edge and can be collapsed to its tab when the preview needs the width.
        expandedWidth = panelWidth(resources.displayMetrics.widthPixels - dp(64f))
        addView(panel, FrameLayout.LayoutParams(
            expandedWidth,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.END,
        ).apply { topMargin = dp(8f); bottomMargin = dp(8f); rightMargin = dp(8f) })
        panel.elevation = dp(8f).toFloat()
        panel.background = GradientDrawable().apply {
            setColor(IosUi.cardBackground(context))
            cornerRadius = dp(12f).toFloat()
        }
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

    /**
     * Keeps the drawer proportionate to the space the page actually gives the editor. A fixed
     * 236dp panel is a third of a tablet but wider than the whole body of a phone once the
     * page's own section rail is on screen.
     */
    private fun panelWidth(available: Int): Int =
        min(dp(236f), max(dp(112f), (available * 0.4f).roundToInt()))

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width <= 0) return
        val target = panelWidth(width)
        if (target == expandedWidth) return
        expandedWidth = target
        if (panelExpanded) {
            (panel.layoutParams as? FrameLayout.LayoutParams)?.let {
                it.width = target
                panel.layoutParams = it
            }
        }
    }

    private fun buildPanel() {
        panel.orientation = LinearLayout.VERTICAL
        // The rounded card background is set in init; a flat colour here would square it off.
        panel.setPadding(dp(10f), dp(10f), dp(10f), dp(8f))

        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        panelTitle.text = "Widgets"
        panelTitle.textSize = 17f
        panelTitle.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        panelTitle.setTextColor(IosUi.label(context))
        panelTitle.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        head.addView(panelTitle)
        toggle.text = "›"
        toggle.textSize = 23f
        toggle.gravity = Gravity.CENTER
        toggle.setTextColor(IosUi.secondaryLabel(context))
        toggle.setPadding(dp(10f), dp(2f), dp(2f), dp(2f))
        toggle.setOnClickListener { togglePanel() }
        head.addView(toggle)
        panel.addView(head)

        panelContent.orientation = LinearLayout.VERTICAL
        panelContent.setPadding(0, dp(8f), 0, 0)
        panel.addView(panelContent, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))

        val scroll = ScrollView(context)
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(10f))
        }
        scroll.addView(list, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ))
        panelContent.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))

        list.addView(sectionLabel("Lock screen"))
        addBuiltIn(list, LockWidget.CLOCK, "Clock", "Large time")
        addBuiltIn(list, LockWidget.DATE, "Date", "Day and date")
        addBuiltIn(list, LockWidget.WEATHER, "Weather", "Condition and temperature")
        addBuiltIn(list, LockWidget.BATTERY, "Battery", "Charge level")
        addBuiltIn(list, LockWidget.MUSIC, "Music", "Now playing")
        addBuiltIn(list, LockWidget.CALENDAR, "Calendar", "Today's events")
        addBuiltIn(list, LockWidget.QUOTE, "Quote", "A small thought")

        list.addView(sectionLabel("Home screen widgets"))
        val providers = PrismWidgetHost.installedProviders(context).distinctBy { it.provider.flattenToString() }
        if (providers.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "No installed widgets yet."
                textSize = 12.5f
                setTextColor(IosUi.tertiaryLabel(context))
                setPadding(dp(8f), dp(2f), dp(8f), dp(10f))
            })
        } else {
            for (info in providers) {
                val label = runCatching { info.loadLabel(context.packageManager) }.getOrDefault("Widget")
                list.addView(widgetItem(
                    widget = LockWidget(
                        id = "app-${info.provider.flattenToString()}",
                        type = LockWidget.APP_WIDGET,
                        label = label,
                        x = 0.1f, y = 0.36f, w = 0.8f, h = 0.12f,
                        provider = info.provider.flattenToString(),
                        preview = "",
                    ),
                    subtitle = "Installed widget",
                    loadPreview = { providerPreview(info) },
                ))
            }
        }

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4f), 0, dp(2f))
        }
        val reset = IosUi.tintedButton(context, "Reset").apply {
            textSize = 14f
            setOnClickListener { canvas.reset() }
        }
        actions.addView(reset, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val remove = IosUi.tintedButton(context, "Remove selected").apply {
            textSize = 13f
            setOnClickListener {
                if (canvas.selectedOrNull() == null) {
                    Toast.makeText(context, "Tap a widget on the lock screen first", Toast.LENGTH_SHORT).show()
                } else {
                    canvas.removeSelected()
                }
            }
        }
        actions.addView(remove, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f).apply {
            leftMargin = dp(6f)
        })
        panelContent.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        panelContent.addView(TextView(context).apply {
            text = "Drag previews onto the phone. Changes save automatically; collapse this list with › to see the whole screen."
            textSize = 11.5f
            setTextColor(IosUi.tertiaryLabel(context))
            setPadding(dp(6f), dp(8f), dp(6f), dp(4f))
        })
    }

    private fun addBuiltIn(list: LinearLayout, type: String, label: String, subtitle: String) {
        list.addView(widgetItem(
            LockWidget(
                id = type,
                type = type,
                label = label,
                x = 0.1f, y = 0.36f, w = 0.8f, h = if (type == LockWidget.CLOCK) 0.135f else 0.105f,
            ),
            subtitle,
        ))
    }

    private fun widgetItem(
        widget: LockWidget,
        subtitle: String,
        loadPreview: (() -> String)? = null,
    ): View {
        val item = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(IosUi.fill(context))
                cornerRadius = dp(10f).toFloat()
            }
            setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
            isClickable = true
            isFocusable = true
        }
        val preview = WidgetPreviewView(context, widget)
        item.addView(preview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(58f),
        ))
        val title = TextView(context).apply {
            text = widget.label
            textSize = 12.5f
            setTextColor(IosUi.label(context))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(2f), dp(5f), dp(2f), 0)
        }
        item.addView(title)
        item.addView(TextView(context).apply {
            text = subtitle
            textSize = 10.5f
            setTextColor(IosUi.tertiaryLabel(context))
            setPadding(dp(2f), dp(1f), dp(2f), dp(2f))
        })
        item.setOnClickListener { canvas.addWidget(preview.widget) }
        item.setOnLongClickListener {
            canvas.draggingWidget = preview.widget
            val clip = ClipData.newPlainText("Prism lock widget", widget.label)
            val shadow = View.DragShadowBuilder(preview)
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                item.startDragAndDrop(clip, shadow, null, 0)
            } else {
                @Suppress("DEPRECATION")
                item.startDrag(clip, shadow, null, 0)
            }
            if (!started) canvas.draggingWidget = null
            started
        }
        if (loadPreview != null) {
            // Provider previews come from other apps' resources and can each take a frame or
            // three. The rail is built first and the pictures fill in as they are read.
            Thread({
                val encoded = runCatching(loadPreview).getOrDefault("")
                if (encoded.isNotBlank()) {
                    mainHandler.post { preview.applyPreview(encoded) }
                }
            }, "prism-widget-preview").apply { isDaemon = true }.start()
        }
        item.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(6f) }
        return item
    }

    private fun sectionLabel(text: String): TextView = TextView(context).apply {
        this.text = text.uppercase()
        textSize = 10.5f
        letterSpacing = 0.08f
        setTextColor(IosUi.secondaryLabel(context))
        setPadding(dp(7f), dp(10f), dp(7f), dp(6f))
    }

    private fun togglePanel() {
        panelExpanded = !panelExpanded
        panel.layoutParams = (panel.layoutParams as FrameLayout.LayoutParams).apply {
            width = if (panelExpanded) expandedWidth.coerceAtLeast(dp(112f)) else dp(56f)
        }
        panelTitle.visibility = if (panelExpanded) View.VISIBLE else View.GONE
        panelContent.visibility = if (panelExpanded) View.VISIBLE else View.GONE
        toggle.text = if (panelExpanded) "›" else "‹"
        panel.requestLayout()
    }

    private fun providerPreview(info: android.appwidget.AppWidgetProviderInfo): String = runCatching {
        val drawable = info.loadPreviewImage(context, dp(180f))
            ?: info.loadIcon(context, dp(72f))
            ?: return@runCatching ""
        val bitmap = drawableToBitmap(drawable)
        val scaled = WallpaperMarket.scale(bitmap, 180)
        val bytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 58, out)
            out.toByteArray()
        }
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }.getOrDefault("")

    private fun drawableToBitmap(drawable: android.graphics.drawable.Drawable): Bitmap {
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: dp(120f)
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: dp(60f)
        val bitmap = Bitmap.createBitmap(max(1, width), max(1, height), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, bitmap.width, bitmap.height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun loadLockWallpaper(context: Context): Bitmap? = runCatching {
        val manager = WallpaperManager.getInstance(context)
        val lock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            manager.getWallpaperFile(WallpaperManager.FLAG_LOCK)
        } else null
        // The editor preview is a phone-sized canvas; decoding a 4K wallpaper in full on the
        // thread that builds the page costs more memory than the whole photo grid.
        var decoded = lock?.use {
            BitmapFactory.decodeFileDescriptor(
                it.fileDescriptor,
                null,
                BitmapFactory.Options().apply { inSampleSize = 2 },
            )
        }
        if (decoded == null) decoded = manager.drawable?.let { drawable ->
            val width = resources.displayMetrics.widthPixels
            val height = resources.displayMetrics.heightPixels
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(Canvas(bitmap))
            bitmap
        }
        if (decoded?.config == Bitmap.Config.HARDWARE) decoded = decoded?.copy(Bitmap.Config.ARGB_8888, false)
        val scaled = decoded?.let { WallpaperMarket.scale(it, 1_600) }
        if (scaled != null && scaled !== decoded) decoded?.recycle()
        scaled
    }.getOrNull()

    /** One actual miniature widget, drawn by the same renderer as the canvas. */
    private class WidgetPreviewView(context: Context, var widget: LockWidget) : View(context) {
        private val palette = LockWidgetRenderer.palette(context)
        private var bitmap: Bitmap? = LockWidgetRenderer.decodePreview(widget)

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        fun applyPreview(encoded: String) {
            widget = widget.copy(preview = encoded)
            bitmap = LockWidgetRenderer.decodePreview(widget)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.TRANSPARENT)
            LockWidgetRenderer.drawMini(
                canvas,
                width.toFloat(),
                height.toFloat(),
                widget,
                palette,
                bitmap,
            )
        }
    }
}
