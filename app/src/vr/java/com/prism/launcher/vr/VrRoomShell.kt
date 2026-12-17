package com.prism.launcher.vr

import android.app.Activity
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.DesktopGridPage
import com.prism.launcher.DesktopItem
import com.prism.launcher.DrawerPageView
import com.prism.launcher.FolderPopupView
import com.prism.launcher.HotseatPredictor
import com.prism.launcher.KineticHaloPageView
import com.prism.launcher.SlotAssignment
import com.prism.launcher.widgets.PrismWidgetHost
import kotlinx.coroutines.runBlocking

/**
 * Phase 11: the launcher as a room rather than an arc.
 *
 * The objects are real panels, not pictures: the pinboard is a live `DesktopGridPage` (so its own
 * drag, folder and delete rules are the phone's), the shelf is the real `DrawerPageView`, the ring
 * is the real `KineticHaloPageView`, and the tray is the real hotseat predictions. They are placed
 * around the workshop instead of in a row, and the pointer reaches them because they join
 * [VrPanels]' published array.
 *
 * The Room is deliberately additive: it owns no data. Every grid cell, folder, widget and hotseat
 * entry is read from the same stores the phone uses, so a change in the Room is a change in the
 * launcher, not a second copy of it.
 */
class VrRoomShell(
    private val activity: Activity,
    private val panels: VrPanels,
) : VrRoomDrag {

    private var board: VrPagePanel? = null
    private var shelf: VrPagePanel? = null
    private var ring: VrPagePanel? = null
    private var tray: VrPagePanel? = null
    private var bin: VrPagePanel? = null
    private var folder: VrPagePanel? = null
    private var picker: VrPagePanel? = null
    private var widgetPicker: VrPagePanel? = null
    /** Sam's panel: the conversation, her voice and her body, as one object in the room. */
    private var sam: VrPagePanel? = null
    private var boardPage: DesktopGridPage? = null
    private var wallpaperDrawable: RoomWallpaperDrawable? = null
    private var wallpaperRevision = -1
    private var binView: RoomBinView? = null
    private var binHover = false
    private var carried: DesktopItem? = null
    private var placed = false

    override val active: Boolean get() = carried != null

    /** Opens the five fixed objects. Called once, before the pointer starts. */
    fun open() {
        val boardPanel = VrPagePanel(
            key = "room-pinboard",
            slot = SlotAssignment.DesktopGrid,
            index = 0,
            widthPx = 1400,
            heightPx = 1000,
            count = 1,
        ) { context, _, _ ->
            DesktopGridPage(
                context,
                gridIndex = 0,
                onLaunch = { component -> launch(component) },
                onDataChanged = {},
                acceptDrawerDrops = { false },
                onOpenFolderHost = { item -> openFolder(item) },
                onCarryRequested = { _, item -> beginCarry(item) },
            ).also { page ->
                boardPage = page
                // The page is transparent, as the launcher's is on a phone, where the wallpaper is
                // the window behind it. A VirtualDisplay has no such window, so it is drawn here.
                val wallpaper = RoomWallpaperDrawable(context)
                wallpaperDrawable = wallpaper
                wallpaperRevision = com.prism.launcher.wallpaper.PrismWallpaper.revision
                page.background = wallpaper
            }
        }
        val shelfPanel = VrPagePanel(
            key = "room-shelf",
            slot = SlotAssignment.AppDrawer,
            index = 0,
            widthPx = 1000,
            heightPx = 1600,
            count = 1,
        ) { context, _, _ ->
            DrawerPageView(context, onLaunch = { component -> launch(component) }, allowDragToDesktop = { false })
        }
        val ringPanel = VrPagePanel(
            key = "room-halo",
            slot = SlotAssignment.KineticHalo,
            index = 0,
            widthPx = 1000,
            heightPx = 1000,
            count = 1,
        ) { context, _, _ ->
            KineticHaloPageView(context) { component -> launch(component) }
        }
        val trayPanel = VrPagePanel(
            key = "room-tray",
            slot = SlotAssignment.Default,
            index = 0,
            widthPx = 1600,
            heightPx = 300,
            count = 1,
        ) { context, _, _ ->
            RoomHotseatView(
                context,
                onLaunch = { component -> launch(component) },
                onAdd = { openPicker() },
                onWidget = { openWidgetPicker() },
                onBooks = { toggleBooks() },
            )
        }
        val binPanel = VrPagePanel(
            key = "room-bin",
            slot = SlotAssignment.Default,
            index = 0,
            widthPx = 420,
            heightPx = 640,
            count = 1,
        ) { context, _, _ ->
            RoomBinView(context).also { binView = it }
        }

        // Sam stands beside the board rather than in it: the same conversation, voice and body the
        // phone's messaging screen shows, reachable without leaving the room.
        val samPanel = VrPagePanel(
            key = "room-sam",
            slot = SlotAssignment.Default,
            index = 0,
            widthPx = 820,
            heightPx = 1400,
            count = 1,
        ) { context, _, _ ->
            VrSamPanelView(context)
        }

        board = boardPanel
        shelf = shelfPanel
        ring = ringPanel
        tray = trayPanel
        bin = binPanel
        sam = samPanel
        placed = false
        carried = null
        panels.roomDrag = this
        panels.add(boardPanel)
        panels.add(shelfPanel)
        panels.add(ringPanel)
        panels.add(trayPanel)
        panels.add(binPanel)
        panels.add(samPanel)
    }

    /**
     * Places each object once its virtual display exists.
     *
     * A panel's physical size is only meaningful after `open`, because that is where the display's
     * density and initial size are chosen. The tick is the same one-second beat the stage already
     * uses for the Writer bubble, so placement costs a few boolean checks a second.
     */
    fun tick() {
        if (wallpaperRevision != com.prism.launcher.wallpaper.PrismWallpaper.revision) {
            wallpaperRevision = com.prism.launcher.wallpaper.PrismWallpaper.revision
            wallpaperDrawable?.refresh()
        }
        if (!placed) {
            val board = board ?: return
            val shelf = shelf ?: return
            val ring = ring ?: return
            val tray = tray ?: return
            val bin = bin ?: return
            if (!board.isOpen || !shelf.isOpen || !ring.isOpen || !tray.isOpen || !bin.isOpen) return
            // A saved arrangement wins: `VrPanels.restoreSaved` has already marked those panels
            // "placed", and the Room's default is only where an object goes the first time.
            if (!board.placed) place(board, 0f, 1.72f, -1.72f, 0f, 1.90f)
            if (!shelf.placed) place(shelf, 1.12f, 1.38f, -1.18f, -0.58f, 0.62f)
            if (!ring.placed) place(ring, -1.16f, 1.38f, -1.05f, 0.62f, 0.94f)
            if (!tray.placed) place(tray, 0f, 1.03f, -0.86f, 0f, 1.52f)
            if (!bin.placed) place(bin, 0.94f, 0.98f, -0.74f, -0.22f, 0.34f)
            placed = true
        }
        // Sam is placed on her own, not in the gate above: a panel that cannot open must not stop
        // the room from settling.
        sam?.let { if (it.isOpen && !it.placed) place(it, -1.02f, 1.34f, -1.48f, 0.34f, 0.62f) }
        folder?.let { if (it.isOpen && !it.placed) place(it, 0f, 1.42f, -1.05f, 0f, 0.66f) }
        picker?.let { if (it.isOpen && !it.placed) place(it, 0f, 1.45f, -1.05f, 0f, 0.58f) }
        widgetPicker?.let { if (it.isOpen && !it.placed) place(it, 0f, 1.45f, -1.05f, 0f, 0.62f) }
    }

    /** Phase 11: rebuild the board after a widget's bind/configure dialog finished. */
    fun refreshBoard() {
        boardPage?.refreshBoardWidgets()
    }

    // ── Room-level carrying (cross-panel drag) ────────────────────────────────────────────────

    private fun beginCarry(item: DesktopItem): Boolean {
        if (item is DesktopItem.Occupied) return false
        carried = item
        binView?.setCarrying(true)
        panels.roomDrag = this
        return true
    }

    override fun moveTo(panelKey: String?, u: Float, v: Float) {
        if (carried == null) return
        val hover = panelKey == "room-bin"
        if (hover != binHover) {
            binHover = hover
            binView?.setHover(hover)
        }
    }

    override fun drop(panelKey: String?, u: Float, v: Float) {
        val item = carried ?: return
        carried = null
        binHover = false
        binView?.setCarrying(false)
        binView?.setHover(false)
        when (panelKey) {
            "room-bin" -> boardPage?.removeCarried(item)
            "room-pinboard" -> boardPage?.dropCarried(
                item,
                u * (board?.widthPx ?: 1),
                v * (board?.heightPx ?: 1),
            )
        }
    }

    /** Phase 10's theme switch: pages bake their palette when built, so the Room is rebuilt. */
    fun rebuild() {
        close()
        open()
    }

    fun close() {
        carried = null
        binHover = false
        if (panels.roomDrag === this) panels.roomDrag = null
        folder?.let { panels.remove(it) }
        picker?.let { panels.remove(it) }
        widgetPicker?.let { panels.remove(it) }
        bin?.let { panels.remove(it) }
        board?.let { panels.remove(it) }
        shelf?.let { panels.remove(it) }
        ring?.let { panels.remove(it) }
        tray?.let { panels.remove(it) }
        folder = null
        picker = null
        widgetPicker = null
        bin = null
        binView = null
        wallpaperDrawable = null
        wallpaperRevision = -1
        board = null
        shelf = null
        ring = null
        tray = null
        boardPage = null
        placed = false
    }

    // ── Folders ────────────────────────────────────────────────────────────────────────────────

    private fun openFolder(item: DesktopItem): Boolean {
        if (item !is DesktopItem.Folder &&
            item !is DesktopItem.DirectoryRef &&
            item !is DesktopItem.NetworkedFolder
        ) {
            return false
        }
        closePicker()
        closeWidgetPicker()
        closeFolder()
        val panel = VrPagePanel(
            key = "room-folder",
            slot = SlotAssignment.Default,
            index = 0,
            widthPx = 1000,
            heightPx = 1200,
            count = 1,
        ) { context, _, _ ->
            FolderPopupView(
                context = context,
                rootFolder = item,
                onLaunchApp = { component -> launch(component) },
                onLaunchFile = {},
                onLaunchFolder = { nested -> openFolder(nested) },
                onRename = {},
                onDismiss = { closeFolder() },
            )
        }
        folder = panel
        panels.add(panel)
        return true
    }

    private fun closeFolder() {
        folder?.let { panels.remove(it) }
        folder = null
    }

    // ── Add an app ─────────────────────────────────────────────────────────────────────────────

    private fun toggleBooks() {
        if (picker?.key == "room-bookcraft") {
            closePicker()
            return
        }
        closePicker()
        closeFolder()
        closeWidgetPicker()
        val panel = VrPagePanel(
            key = "room-bookcraft",
            slot = SlotAssignment.BookCraft,
            index = 0,
            widthPx = 1100,
            heightPx = 1400,
            count = 1,
        )
        picker = panel
        panels.add(panel)
    }

    private fun openPicker() {
        if (picker != null) return
        closeFolder()
        closeWidgetPicker()
        val panel = VrPagePanel(
            key = "room-picker",
            slot = SlotAssignment.Default,
            index = 0,
            widthPx = 900,
            heightPx = 1200,
            count = 1,
        ) { context, _, _ ->
            RoomAppPickerView(
                context = context,
                onPick = { component ->
                    boardPage?.addApp(component)
                    closePicker()
                },
                onDismiss = { closePicker() },
            )
        }
        picker = panel
        panels.add(panel)
    }

    private fun closePicker() {
        picker?.let { panels.remove(it) }
        picker = null
    }

    // ── Add a widget ───────────────────────────────────────────────────────────────────────────

    private fun openWidgetPicker() {
        if (widgetPicker != null) return
        closeFolder()
        closePicker()
        val panel = VrPagePanel(
            key = "room-widget-picker",
            slot = SlotAssignment.Default,
            index = 0,
            widthPx = 900,
            heightPx = 1200,
            count = 1,
        ) { context, _, _ ->
            RoomWidgetPickerView(
                context = context,
                onPick = { flattened ->
                    if (boardPage?.addWidget(flattened) == true) closeWidgetPicker()
                },
                onDismiss = { closeWidgetPicker() },
            )
        }
        widgetPicker = panel
        panels.add(panel)
    }

    private fun closeWidgetPicker() {
        widgetPicker?.let { panels.remove(it) }
        widgetPicker = null
    }

    private fun place(panel: VrPagePanel, x: Float, y: Float, z: Float, yaw: Float, widthM: Float) {
        panel.resizeTo(widthM)
        panel.place(x, y, z, yaw)
    }

    private fun launch(component: ComponentName) {
        runCatching {
            activity.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            Toast.makeText(activity, "This app cannot open in the Room.", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * The pinboard's ground: the home wallpaper, drawn the way the phone's window shows it.
 *
 * The page is transparent, exactly as the launcher is on a phone, because there the wallpaper is
 * the window behind it. A `VirtualDisplay` has no such window and a headset has no wallpaper
 * service, so the image is drawn here instead, under the icons and dimmed by the user's setting.
 */
private class RoomWallpaperDrawable(context: Context) : Drawable() {

    private val app = context.applicationContext
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val scrim = Paint()
    private var bitmap: Bitmap? = null
    private var loadedRevision = -1
    private var loading = false

    /** Asks for the image again, after the wallpaper was changed somewhere else. */
    fun refresh() {
        loadedRevision = -1
        invalidateSelf()
    }

    private fun loadIfNeeded() {
        if (loading || loadedRevision == com.prism.launcher.wallpaper.PrismWallpaper.revision) return
        loading = true
        val revision = com.prism.launcher.wallpaper.PrismWallpaper.revision
        Thread {
            val loaded = com.prism.launcher.wallpaper.PrismWallpaper.current(
                app,
                com.prism.launcher.wallpaper.PrismWallpaper.HOME,
                2048,
            )
            handler.post {
                bitmap = loaded
                loadedRevision = revision
                loading = false
                android.util.Log.i(
                    "PrismVR",
                    if (loaded != null) "pinboard wallpaper loaded" else "no pinboard wallpaper",
                )
                invalidateSelf()
            }
        }.apply { isDaemon = true }.start()
    }

    override fun draw(canvas: Canvas) {
        val area = bounds
        if (area.isEmpty) return
        val ground = com.prism.launcher.nora.IosUi.groupedBackground(app)
        canvas.drawColor(ground)
        if (!com.prism.launcher.theme.PrismThemes.active().showWallpaper) return
        loadIfNeeded()
        val image = bitmap ?: return
        // Centre crop, the same as ImageView.ScaleType.CENTER_CROP on the phone.
        val scale = maxOf(
            area.width().toFloat() / image.width.coerceAtLeast(1),
            area.height().toFloat() / image.height.coerceAtLeast(1),
        )
        val width = image.width * scale
        val height = image.height * scale
        val left = area.left + (area.width() - width) / 2f
        val top = area.top + (area.height() - height) / 2f
        canvas.drawBitmap(image, null, RectF(left, top, left + width, top + height), imagePaint)
        scrim.color = ground
        scrim.alpha = (com.prism.launcher.PrismSettings.getWallpaperDim() * 255 / 100).coerceIn(0, 255)
        canvas.drawRect(area, scrim)
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * The tray at the front of the desk: the same predictions the phone's hotseat shows.
 *
 * It is a row of the five icons [HotseatPredictor] chose, plus the two affordances the Room needs
 * because a drawer on another panel cannot be dragged across a VirtualDisplay boundary: add an app,
 * or add a widget.
 */
private class RoomHotseatView(
    context: Activity,
    private val onLaunch: (ComponentName) -> Unit,
    private val onAdd: () -> Unit,
    private val onWidget: () -> Unit,
    private val onBooks: () -> Unit,
) : LinearLayout(context) {

    private val host = context

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(18, 10, 18, 10)
        setBackgroundColor(Color.TRANSPARENT)
        refresh()
    }

    private fun refresh() {
        Thread {
            val predictions = runCatching { runBlocking { HotseatPredictor.getPredictions() } }
                .getOrDefault(emptyList())
            post {
                removeAllViews()
                val size = (56 * resources.displayMetrics.density).toInt()
                for (value in predictions.take(5)) {
                    val component = ComponentName.unflattenFromString(value) ?: continue
                    val icon = runCatching { host.packageManager.getActivityIcon(component) }.getOrNull()
                        ?: runCatching { host.packageManager.getApplicationIcon(component.packageName) }.getOrNull()
                        ?: continue
                    addView(ImageView(host).apply {
                        setImageDrawable(icon)
                        setPadding(8, 8, 8, 8)
                        setOnClickListener { onLaunch(component) }
                    }, LayoutParams(size, size))
                }
                addView(Button(host).apply {
                    text = "+"
                    contentDescription = "Add an app to the pinboard"
                    setOnClickListener { onAdd() }
                }, LayoutParams((size * 0.9f).toInt(), (size * 0.9f).toInt()).apply {
                    marginStart = (12 * resources.displayMetrics.density).toInt()
                })
                addView(Button(host).apply {
                    text = "\u25a6"
                    contentDescription = "Add a widget to the pinboard"
                    setOnClickListener { onWidget() }
                }, LayoutParams((size * 0.9f).toInt(), (size * 0.9f).toInt()).apply {
                    marginStart = (10 * resources.displayMetrics.density).toInt()
                })
                addView(Button(host).apply {
                    text = "📚"
                    contentDescription = "Toggle BookCraft"
                    setOnClickListener { onBooks() }
                }, LayoutParams((size * 0.9f).toInt(), (size * 0.9f).toInt()).apply {
                    marginStart = (10 * resources.displayMetrics.density).toInt()
                })
            }
        }.start()
    }
}

/** A short, honest app list: name and icon, one tap to pin. */
private class RoomAppPickerView(
    context: Activity,
    private val onPick: (ComponentName) -> Unit,
    private val onDismiss: () -> Unit,
) : LinearLayout(context) {

    private val host = context
    private val list = ListView(context)
    private val adapter = Adapter()
    private val iconPx = (40 * resources.displayMetrics.density).toInt()
    private val apps = ArrayList<Pair<ComponentName, String>>()
    private val icons = HashMap<String, android.graphics.drawable.Drawable?>()

    init {
        orientation = VERTICAL
        setPadding(24, 24, 24, 24)
        addView(TextView(context).apply {
            text = "Pin an app to the board"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(0, 0, 0, 12)
        })
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(Button(context).apply {
            text = "Close"
            setOnClickListener { onDismiss() }
        })
        list.adapter = adapter
        Thread {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val found = host.packageManager.queryIntentActivities(intent, 0)
                .mapNotNull { info ->
                    val component = ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                    component to info.loadLabel(host.packageManager).toString()
                }
                .distinctBy { it.first.packageName }
                .sortedBy { it.second.lowercase() }
            post {
                apps.clear()
                apps.addAll(found)
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = apps.size
        override fun getItem(position: Int): Any = apps[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(host).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(8, 8, 8, 8)
                addView(ImageView(host), LayoutParams(iconPx, iconPx))
                addView(TextView(host).apply {
                    setTextColor(Color.WHITE)
                    textSize = 16f
                    setPadding(14, 0, 0, 0)
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            val (component, label) = apps[position]
            (row.getChildAt(0) as ImageView).setImageDrawable(
                icons.getOrPut(component.flattenToString()) {
                    runCatching { host.packageManager.getActivityIcon(component) }.getOrNull()
                        ?: runCatching { host.packageManager.getApplicationIcon(component.packageName) }.getOrNull()
                },
            )
            (row.getChildAt(1) as TextView).text = label
            row.setOnClickListener { onPick(component) }
            return row
        }
    }
}

/**
 * The bin beside the desk.
 *
 * It is a panel, but it is not a page with a list: its whole job is to be a visible target while a
 * card is being carried. The Room tells it when a carry starts and when the ray is over it, so the
 * target is never invisible.
 */
private class RoomBinView(context: Activity) : LinearLayout(context) {

    private val plate = GradientDrawable().apply {
        cornerRadius = 24f
        setColor(0x661A1D22)
        setStroke(3, 0x88FFFFFF.toInt())
    }
    private val icon = TextView(context).apply {
        text = "\u2716"
        textSize = 58f
        setTextColor(0xCCFFFFFF.toInt())
        gravity = Gravity.CENTER
    }
    private val label = TextView(context).apply {
        text = "Bin"
        textSize = 18f
        setTextColor(0xCCFFFFFF.toInt())
        gravity = Gravity.CENTER
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(20, 20, 20, 20)
        background = plate
        addView(icon, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun setCarrying(carrying: Boolean) {
        label.text = if (carrying) "Drop to delete" else "Bin"
    }

    fun setHover(hover: Boolean) {
        plate.setColor(if (hover) 0xCC8B2B2B.toInt() else 0x661A1D22)
        plate.setStroke(if (hover) 5 else 3, if (hover) Color.WHITE else 0x88FFFFFF.toInt())
        icon.setTextColor(if (hover) Color.WHITE else 0xCCFFFFFF.toInt())
    }
}

/** A short, honest widget list: name and icon, one tap to pin it to the board. */
private class RoomWidgetPickerView(
    context: Activity,
    private val onPick: (String) -> Unit,
    private val onDismiss: () -> Unit,
) : LinearLayout(context) {

    private val host = context
    private val list = ListView(context)
    private val adapter = Adapter()
    private val iconPx = (40 * resources.displayMetrics.density).toInt()
    private val providers = ArrayList<AppWidgetProviderInfo>()
    private val icons = HashMap<String, android.graphics.drawable.Drawable?>()

    init {
        orientation = VERTICAL
        setPadding(24, 24, 24, 24)
        addView(TextView(context).apply {
            text = "Pin a widget to the board"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(0, 0, 0, 12)
        })
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(Button(context).apply {
            text = "Close"
            setOnClickListener { onDismiss() }
        })
        list.adapter = adapter
        Thread {
            val found = runCatching { PrismWidgetHost.installedProviders(host) }
                .getOrDefault(emptyList())
                .filter { it.provider != null }
                .distinctBy { it.provider.flattenToString() }
                .sortedBy {
                    runCatching { it.loadLabel(host.packageManager).toString().lowercase() }
                        .getOrDefault("")
                }
            post {
                providers.clear()
                providers.addAll(found)
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = providers.size
        override fun getItem(position: Int): Any = providers[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(host).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(8, 8, 8, 8)
                addView(ImageView(host), LayoutParams(iconPx, iconPx))
                addView(TextView(host).apply {
                    setTextColor(Color.WHITE)
                    textSize = 16f
                    setPadding(14, 0, 0, 0)
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            val provider = providers[position]
            val key = provider.provider.flattenToString()
            (row.getChildAt(0) as ImageView).setImageDrawable(
                icons.getOrPut(key) {
                    runCatching {
                        provider.loadIcon(host, host.resources.displayMetrics.densityDpi)
                    }.getOrNull()
                },
            )
            (row.getChildAt(1) as TextView).text = runCatching {
                provider.loadLabel(host.packageManager).toString()
            }.getOrDefault(key)
            row.setOnClickListener { onPick(key) }
            return row
        }
    }
}
