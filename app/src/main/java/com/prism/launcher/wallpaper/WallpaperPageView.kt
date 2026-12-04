package com.prism.launcher.wallpaper

import android.Manifest
import android.app.WallpaperManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.prism.core.MeshMembership
import com.prism.launcher.LauncherActivity
import com.prism.launcher.PrismSettings
import com.prism.launcher.R
import com.prism.launcher.messaging.ImageGenManager
import com.prism.launcher.nora.IosUi
import com.prism.launcher.photos.PhotoBackup
import com.prism.launcher.photos.PhotoRepository
import com.prism.launcher.PrismDialogFactory
import com.prism.launcher.theme.PrismDialogs
import com.prism.launcher.theme.ThemeSkin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigInteger
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * The wallpaper page.
 *
 * The outer rail is deliberately the same grammar as the Editor page: a short list of modes that
 * collapses to glyphs. Inside Gallery the pictures are the content; inside Editor the phone is the
 * content and the widget rail is secondary; inside Store the meshnet is the gate and PrismCoin is
 * the checkout.
 */
class WallpaperPageView(context: Context) : LinearLayout(context) {

    private enum class Section(val label: String, val glyph: String) {
        GALLERY("Gallery", "▦"),
        EDITOR("Editor", "▣"),
        STORE("Store", "⌂"),
    }

    private val rail = LinearLayout(context)
    private val railTitle = TextView(context)
    private val railChevron = TextView(context)
    private val railItems = LinkedHashMap<Section, LinearLayout>()
    private val railLabels = mutableListOf<TextView>()
    private val body = FrameLayout(context)
    private val content = FrameLayout(context)
    private val fab = TextView(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /**
     * Thumbnail decoding, bounded. Each grid tile used to start a thread of its own, so typing in
     * the search box spawned one thread per photo on every keystroke.
     */
    private val thumbnails = ThreadPoolExecutor(
        3, 3, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue< Runnable>(),
    ) { runnable -> Thread(runnable, "prism-wallpaper-thumbs").apply { isDaemon = true } }

    private var section = Section.GALLERY
    private var galleryQuery = ""
    private var storeQuery = ""
    private var galleryPhotos: List<PhotoBackup.Entry> = emptyList()
    private var galleryLoaded = false
    private var galleryLoading = false
    private var galleryHost: LinearLayout? = null
    private var storeHost: LinearLayout? = null
    private var selectedListing: WallpaperMarket.Listing? = null
    private var storeStatus = ""
    private var storeBusy = false
    private var publishing = false
    /** Set when this page collapsed the rail itself, so leaving the editor can put it back. */
    private var railAutoCollapsed = false

    init {
        orientation = HORIZONTAL
        setBackgroundColor(IosUi.groupedBackground(context))
        buildRail()
        addView(rail, LayoutParams(railExpandedWidth(), ViewGroup.LayoutParams.MATCH_PARENT))

        body.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        body.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        fab.text = "+"
        fab.textSize = 30f
        fab.gravity = Gravity.CENTER
        fab.setTextColor(IosUi.palette(context).onAccent.toInt())
        fab.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(IosUi.accent(context))
        }
        fab.elevation = dp(7f).toFloat()
        fab.contentDescription = "Generate wallpapers"
        fab.visibility = View.GONE
        fab.setOnClickListener { openGenerateDialog() }
        body.addView(fab, FrameLayout.LayoutParams(dp(56f), dp(56f), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(22f), dp(22f))
        })
        addView(body)

        showSection(Section.GALLERY)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        WallpaperMarket.announceMine()
        if (section == Section.GALLERY) loadPhotos(force = true)
        if (section == Section.STORE) renderStoreHost()
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

    /**
     * The section list is wide enough for a label, never half the phone. At 204dp the gallery's
     * two-column grid was left with ~150dp on a 360dp screen and every card became a sliver.
     */
    private fun railExpandedWidth(): Int =
        if (resources.displayMetrics.widthPixels >= dp(600f)) dp(204f) else dp(148f)

    private fun isNarrowScreen(): Boolean =
        resources.displayMetrics.widthPixels < dp(600f)

    /** Room for a gallery, not the generous desktop margin, when the rail is beside it. */
    private fun contentInset(): Int = if (isNarrowScreen()) dp(14f) else dp(22f)

    private fun buildRail() {
        rail.orientation = VERTICAL
        rail.setBackgroundColor(IosUi.cardBackground(context))
        rail.setPadding(dp(10f), dp(14f), dp(10f), dp(10f))

        val head = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), 0, dp(2f), dp(14f))
        }
        railTitle.text = "Wallpapers"
        railTitle.textSize = 16f
        railTitle.maxLines = 1
        railTitle.setTextColor(IosUi.label(context))
        railTitle.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        railTitle.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        head.addView(railTitle)
        railChevron.text = "‹"
        railChevron.textSize = 22f
        railChevron.setTextColor(IosUi.secondaryLabel(context))
        railChevron.gravity = Gravity.CENTER
        railChevron.setPadding(dp(6f), 0, dp(6f), 0)
        railChevron.contentDescription = "Collapse the section list"
        railChevron.setOnClickListener { toggleRail() }
        head.addView(railChevron)
        rail.addView(head)

        Section.entries.forEach { entry ->
            val item = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(11f), dp(8f), dp(11f))
                isClickable = true
                isFocusable = true
                setOnClickListener { showSection(entry) }
            }
            item.addView(TextView(context).apply {
                text = entry.glyph
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(IosUi.secondaryLabel(context))
                width = dp(25f)
            })
            val label = TextView(context).apply {
                text = entry.label
                textSize = 14f
                setTextColor(IosUi.label(context))
                setPadding(dp(10f), 0, 0, 0)
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            item.addView(label)
            railLabels += label
            railItems[entry] = item
            rail.addView(item, LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(3f) })
        }

        rail.addView(View(context), LayoutParams(1, 0, 1f))
        rail.addView(TextView(context).apply {
            text = if (MeshMembership.isOnMeshnet()) "MESH · connected" else "MESH · off"
            textSize = 10.5f
            letterSpacing = 0.08f
            setTextColor(if (MeshMembership.isOnMeshnet()) IosUi.accent(context) else IosUi.tertiaryLabel(context))
            setPadding(dp(8f), dp(8f), dp(4f), dp(2f))
        })
        paintRailSelection()
    }

    private fun toggleRail() {
        railAutoCollapsed = false
        setRailCollapsed(rail.layoutParams.width > dp(64f))
    }

    private fun setRailCollapsed(collapsed: Boolean) {
        rail.layoutParams = (rail.layoutParams as LayoutParams).apply {
            width = if (collapsed) dp(64f) else railExpandedWidth()
        }
        railTitle.visibility = if (collapsed) View.GONE else View.VISIBLE
        railLabels.forEach { it.visibility = if (collapsed) View.GONE else View.VISIBLE }
        railChevron.text = if (collapsed) "›" else "‹"
        railChevron.contentDescription =
            if (collapsed) "Expand the section list" else "Collapse the section list"
        rail.requestLayout()
    }

    private fun showSection(next: Section) {
        section = next
        selectedListing = null
        storeStatus = ""
        // The editor already has a rail on its right. On a phone, an expanded section list plus
        // that drawer would leave the lock-screen preview with no width at all, so the section
        // list collapses to its glyphs when the editor opens.
        if (next == Section.EDITOR && isNarrowScreen() && rail.layoutParams.width > dp(64f)) {
            setRailCollapsed(true)
            railAutoCollapsed = true
        } else if (next != Section.EDITOR && railAutoCollapsed) {
            setRailCollapsed(false)
            railAutoCollapsed = false
        }
        paintRailSelection()
        rebuild()
    }

    private fun paintRailSelection() {
        railItems.forEach { (entry, item) ->
            val active = entry == section
            item.setBackgroundColor(if (active) {
                (IosUi.accent(context) and 0x00FFFFFF) or 0x24000000
            } else 0)
            item.alpha = if (active) 1f else 0.86f
        }
    }

    private fun rebuild() {
        content.removeAllViews()
        when (section) {
            Section.GALLERY -> {
                content.addView(buildGallery())
                if (PrismSettings.hasImageGenerator()) {
                    fab.visibility = View.VISIBLE
                } else {
                    fab.visibility = View.GONE
                }
                loadPhotos()
            }

            Section.EDITOR -> {
                content.addView(WallpaperEditorView(context), FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ))
                fab.visibility = View.GONE
            }

            Section.STORE -> {
                content.addView(buildStore())
                fab.visibility = View.GONE
                WallpaperMarket.announceMine()
            }
        }
    }

    // ── Gallery ───────────────────────────────────────────────────────────

    private fun buildGallery(): View {
        val scroll = ScrollView(context).apply { isFillViewport = true }
        val page = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(contentInset(), dp(18f), contentInset(), dp(34f))
        }
        scroll.addView(page)
        page.addView(pageHeader("Gallery", "The walls on this device, and the ones you own"))
        page.addView(searchField("Search wallpapers", galleryQuery) {
            galleryQuery = it
            renderGalleryHost()
        })

        if (!hasPhotoPermission()) {
            val allow = IosUi.tintedButton(context, "Allow photo access").apply {
                setOnClickListener { requestPhotoPermission() }
            }
            page.addView(allow, LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10f) })
        }

        val host = LinearLayout(context).apply { orientation = VERTICAL }
        galleryHost = host
        page.addView(host, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        renderGalleryHost()
        return scroll
    }

    private fun renderGalleryHost() {
        val host = galleryHost ?: return
        // A new filter invalidates thumbnails that have not started decoding yet.
        thumbnails.queue.clear()
        host.removeAllViews()
        if (!hasPhotoPermission()) {
            host.addView(sectionHeader("Device photos"))
            host.addView(IosUi.sectionFooter(context, "Prism needs photo access to show your camera roll. The button above opens the system prompt."))
        }

        val query = galleryQuery.trim().lowercase()
        val showCurrent = query.isEmpty() || "home".contains(query) || "lock".contains(query) || "current".contains(query)
        if (showCurrent) {
            host.addView(sectionHeader("Current wallpapers"))
            val current = listOf(
                WallpaperCard(
                    title = "Home screen",
                    subtitle = "Current homescreen wallpaper",
                    loadPreview = { currentWallpaper(lock = false, preview = true) },
                    loadFull = { currentWallpaper(lock = false) },
                ),
                WallpaperCard(
                    title = "Lock screen",
                    subtitle = "Current lockscreen wallpaper",
                    loadPreview = { currentWallpaper(lock = true, preview = true) ?: currentWallpaper(lock = false, preview = true) },
                    loadFull = { currentWallpaper(lock = true) ?: currentWallpaper(lock = false) },
                ),
            )
            addGrid(host, current) { openSetDialog(it) }
        }

        host.addView(sectionHeader("Your photos"))
        val matches = galleryPhotos.filter { photo ->
            query.isEmpty() || photo.name.lowercase().contains(query)
        }
        val photos = matches.take(MAX_GALLERY_PHOTOS)
        if (!galleryLoaded || galleryLoading) {
            host.addView(loadingRow("Reading your photos…"))
        } else if (photos.isEmpty()) {
            host.addView(IosUi.sectionFooter(context, if (galleryPhotos.isEmpty()) "No photos on this device yet. Generated wallpapers appear here as well." else "No photos match that search."))
        } else {
            addGrid(host, photos.map { photoCard(it) }) { openSetDialog(it) }
            if (matches.size > photos.size) {
                host.addView(IosUi.sectionFooter(context, "Showing the newest ${photos.size} photos. Search by name to find the rest."))
            }
        }

        val owned = WallpaperMarket.ownedWallpapers().filter { wallpaper ->
            query.isEmpty() || wallpaper.title.lowercase().contains(query) || wallpaper.file.name.contains(query)
        }
        host.addView(sectionHeader("Purchased wallpapers"))
        if (owned.isEmpty()) {
            host.addView(IosUi.sectionFooter(context, "Wallpapers you buy in the Store appear here, and can be set without using the store again."))
        } else {
            addGrid(host, owned.map { ownedCard(it) }) { openSetDialog(it) }
        }
    }

    private fun photoCard(photo: PhotoBackup.Entry): WallpaperCard = WallpaperCard(
        title = photo.name,
        subtitle = "Device photo",
        loadPreview = { PhotoRepository.thumbnail(context, photo, dp(420f)) },
        loadFull = {
            val image = PhotoRepository.decode(context, photo, 4096)
            image?.let { com.prism.launcher.platform.AndroidImageCodec.toBitmap(it) }
        },
    )

    private fun ownedCard(owned: WallpaperMarket.OwnedWallpaper): WallpaperCard = WallpaperCard(
        title = owned.title,
        subtitle = "Purchased · ${owned.file.nameWithoutExtension}",
        loadPreview = { WallpaperMarket.decodeFile(owned.file, 420) },
        loadFull = { WallpaperMarket.decodeFile(owned.file, 4096) },
    )

    private data class WallpaperCard(
        val title: String,
        val subtitle: String,
        val loadPreview: () -> Bitmap?,
        val loadFull: () -> Bitmap?,
    )

    private fun addGrid(
        host: LinearLayout,
        cards: List<WallpaperCard>,
        onTap: ((WallpaperCard) -> Unit)?,
    ) {
        var index = 0
        while (index < cards.size) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, 0, 0, dp(8f))
            }
            row.addView(gridTile(cards[index], onTap), LayoutParams(0, dp(164f), 1f))
            if (index + 1 < cards.size) {
                row.addView(View(context), LayoutParams(dp(8f), 1))
                row.addView(gridTile(cards[index + 1], onTap), LayoutParams(0, dp(164f), 1f))
            } else {
                row.addView(View(context), LayoutParams(0, 1, 1f))
            }
            host.addView(row, LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            index += 2
        }
    }

    private fun gridTile(card: WallpaperCard, onTap: ((WallpaperCard) -> Unit)?): View {
        val frame = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(IosUi.fill(context))
                cornerRadius = dp(12f).toFloat()
            }
            clipToOutline = true
            isClickable = onTap != null
            if (onTap != null) setOnClickListener { onTap(card) }
        }
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(IosUi.fill(context))
        }
        frame.addView(image, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        val footer = TextView(context).apply {
            text = "${card.title}\n${card.subtitle}"
            textSize = 11.5f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            setPadding(dp(8f), dp(8f), dp(8f), dp(7f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000, 0xC0000000.toInt()),
            )
        }
        frame.addView(footer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ))
        thumbnails.execute {
            val bitmap = runCatching { card.loadPreview() }.getOrNull()
            if (bitmap != null) mainHandler.post {
                image.setImageBitmap(bitmap)
            }
        }
        return frame
    }

    private fun openSetDialog(card: WallpaperCard) {
        val group = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val home = RadioButton(context).apply { id = 1; text = "Set as homescreen wallpaper"; setTextColor(IosUi.label(context)) }
        val lock = RadioButton(context).apply { id = 2; text = "Set as lockscreen wallpaper"; setTextColor(IosUi.label(context)) }
        val both = RadioButton(context).apply { id = 3; text = "Both"; setTextColor(IosUi.label(context)) }
        group.addView(home)
        group.addView(lock)
        group.addView(both)
        group.check(3)
        PrismDialogFactory.show(
            context = context,
            title = "Set wallpaper",
            message = card.title,
            positiveText = "Set",
            negativeText = "Cancel",
            customView = group,
            onPositive = { applyWallpaper(card, group.checkedRadioButtonId) },
        )
    }

    private fun applyWallpaper(card: WallpaperCard, target: Int) {
        val progress = ProgressBar(context).apply { isIndeterminate = true }
        val dialog = PrismDialogs.Builder(context, R.style.Theme_PrismSettings)
            .setTitle("Setting wallpaper")
            .setView(progress)
            .setCancelable(false)
            .create()
        dialog.show()
        ThemeSkin.apply(dialog)
        Thread {
            val bitmap = runCatching { card.loadFull() }.getOrNull()
            mainHandler.post {
                if (bitmap == null) {
                    dialog.dismiss()
                    Toast.makeText(context, "That image could not be read", Toast.LENGTH_SHORT).show()
                    return@post
                }
                runCatching {
                    // A bitmap decoded by another codec can be hardware-backed, and hardware
                    // bitmaps cannot cross the wallpaper binder.
                    val safe = if (bitmap.config == Bitmap.Config.HARDWARE) {
                        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
                    } else bitmap
                    // Prism stores the image itself, because a headset has no wallpaper service
                    // to store it in: WallpaperManager there can neither save nor return one, and
                    // that is why the current-wallpaper cards and the room were blank.
                    val home = if (target == 1 || target == 3) {
                        PrismWallpaper.save(context, PrismWallpaper.HOME, safe)
                    } else true
                    val lock = if (target == 2 || target == 3) {
                        PrismWallpaper.save(context, PrismWallpaper.LOCK, safe)
                    } else true
                    if (!home || !lock) error("Prism could not store the image")
                    // Offered to the system as well, on the devices that have a wallpaper service.
                    if (target == 1 || target == 3) {
                        PrismWallpaper.offerToSystem(context, PrismWallpaper.HOME, safe)
                    }
                    if (target == 2 || target == 3) {
                        PrismWallpaper.offerToSystem(context, PrismWallpaper.LOCK, safe)
                    }
                    if (safe !== bitmap) safe.recycle()
                }.onSuccess {
                    // A new lock wallpaper: find its foreground objects now, so the first lock
                    // already has the depth effect instead of building it while the user watches.
                    if (target == 2 || target == 3) com.prism.launcher.lock.LockDepthEffect.prepareLockWallpaper(context)
                    Toast.makeText(context, "Wallpaper set", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    renderGalleryHost()
                }.onFailure {
                    dialog.dismiss()
                    Toast.makeText(context, "The system would not set that wallpaper: ${it.message}", Toast.LENGTH_LONG).show()
                }
                bitmap.recycle()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun currentWallpaper(lock: Boolean, preview: Boolean = false): Bitmap? {
        PrismWallpaper.current(
            context,
            if (lock) PrismWallpaper.LOCK else PrismWallpaper.HOME,
            if (preview) 640 else 4096,
        )?.let { return it }
        return systemWallpaper(lock, preview)
    }

    /** The device's own wallpaper service. A headset does not have one. */
    private fun systemWallpaper(lock: Boolean, preview: Boolean = false): Bitmap? = runCatching {
        val manager = WallpaperManager.getInstance(context)
        val file = if (lock && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            manager.getWallpaperFile(WallpaperManager.FLAG_LOCK)
        } else {
            manager.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)
        }
        val options = BitmapFactory.Options().apply {
            if (preview) inSampleSize = 4
        }
        var bitmap = file?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options) }
        if (bitmap == null) {
            bitmap = manager.drawable?.let { drawable ->
                val width = resources.displayMetrics.widthPixels
                val height = resources.displayMetrics.heightPixels
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    val canvas = android.graphics.Canvas(it)
                    drawable.setBounds(0, 0, width, height)
                    drawable.draw(canvas)
                }
            }
        }
        if (preview && bitmap != null) {
            val scaled = WallpaperMarket.scale(bitmap, 640)
            if (scaled !== bitmap) {
                bitmap.recycle()
                return scaled
            }
        }
        if (bitmap?.config == Bitmap.Config.HARDWARE) bitmap = bitmap?.copy(Bitmap.Config.ARGB_8888, false)
        bitmap
    }.getOrNull()

    private fun loadPhotos(force: Boolean = false) {
        if (galleryLoading) return
        if (!force && galleryLoaded) return
        if (!hasPhotoPermission()) {
            galleryLoaded = true
            renderGalleryHost()
            return
        }
        galleryLoading = true
        renderGalleryHost()
        Thread {
            val photos = runCatching {
                PhotoRepository.scan(context).filter { it.kind == PhotoBackup.Kind.IMAGE }
            }.getOrDefault(emptyList())
            mainHandler.post {
                galleryPhotos = photos
                galleryLoading = false
                galleryLoaded = true
                renderGalleryHost()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun hasPhotoPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPhotoPermission() {
        val activity = context as? LauncherActivity
        if (activity == null) {
            Toast.makeText(context, "Open this page in the Prism window to grant photo access", Toast.LENGTH_SHORT).show()
            return
        }
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        activity.requestPermission(permission) { granted ->
            if (granted) {
                galleryLoaded = false
                loadPhotos(force = true)
            } else {
                Toast.makeText(context, "Photo access was not granted", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openGenerateDialog() {
        if (!PrismSettings.hasImageGenerator()) {
            Toast.makeText(context, "Set an active image model first", Toast.LENGTH_SHORT).show()
            return
        }
        val root = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, 0, 0, 0)
        }
        val prompt = EditText(context).apply {
            hint = "Describe the wallpaper"
            setTextColor(IosUi.label(context))
            setHintTextColor(IosUi.tertiaryLabel(context))
            background = IosUi.fieldBackground(context)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            minLines = 2
        }
        val two = CheckBox(context).apply {
            text = "Generate a different wallpaper for the lock screen"
            setTextColor(IosUi.label(context))
            setPadding(0, dp(10f), 0, 0)
        }
        root.addView(prompt, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        root.addView(two)
        PrismDialogFactory.show(
            context = context,
            title = "Generate wallpapers",
            message = "The active image model will make your image locally or in the cloud.",
            positiveText = "Generate",
            negativeText = "Cancel",
            customView = root,
            onPositive = {
                val text = prompt.text.toString().trim()
                if (text.isEmpty()) {
                    Toast.makeText(context, "Write a prompt first", Toast.LENGTH_SHORT).show()
                } else {
                    generateWallpapers(text, two.isChecked)
                }
            },
        )
    }

    private fun generateWallpapers(prompt: String, pair: Boolean) {
        val progress = ProgressBar(context).apply { isIndeterminate = true }
        val dialog = PrismDialogs.Builder(context, R.style.Theme_PrismSettings)
            .setTitle("Creating wallpaper")
            .setMessage(if (pair) "Making a matching pair…" else "Painting…")
            .setView(progress)
            .setCancelable(false)
            .create()
        dialog.show()
        ThemeSkin.apply(dialog)
        uiScope.launch {
            try {
                val made = withContext(Dispatchers.IO) {
                    val first = ImageGenManager.generateImage(context, prompt)
                    val second = if (pair) {
                        ImageGenManager.generateImage(context, "A companion lock-screen wallpaper for: $prompt")
                    } else null
                    listOfNotNull(first, second)
                }
                if (made.isEmpty()) {
                    Toast.makeText(context, "The image model did not return a wallpaper", Toast.LENGTH_LONG).show()
                    return@launch
                }
                galleryLoaded = false
                loadPhotos(force = true)
                val message = when {
                    !pair -> "Wallpaper added to Photos"
                    made.size == 2 -> "Two wallpapers added to Photos"
                    else -> "One wallpaper was added; the model did not return the second"
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            } catch (failure: Throwable) {
                Toast.makeText(context, "Wallpaper generation failed: ${failure.message ?: failure.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            } finally {
                dialog.dismiss()
            }
        }
    }

    // ── Store ─────────────────────────────────────────────────────────────

    private fun buildStore(): View {
        val scroll = ScrollView(context).apply { isFillViewport = true }
        val page = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(contentInset(), dp(18f), contentInset(), dp(34f))
        }
        scroll.addView(page)
        page.addView(pageHeader("Prism Store", "Wallpaper series sold on this meshnet"))
        page.addView(searchField("Search the store", storeQuery) {
            storeQuery = it
            renderStoreHost()
        })

        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, dp(4f))
        }
        actions.addView(IosUi.tintedButton(context, "Refresh").apply {
            textSize = 14f
            setOnClickListener {
                WallpaperMarket.announceMine()
                renderStoreHost()
            }
        }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(IosUi.tintedButton(context, "Sell a series").apply {
            textSize = 14f
            setOnClickListener { openPublishDialog() }
        }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f).apply {
            leftMargin = dp(8f)
        })
        page.addView(actions)
        if (storeStatus.isNotBlank()) {
            page.addView(TextView(context).apply {
                text = storeStatus
                textSize = 12.5f
                setTextColor(if (storeBusy) IosUi.secondaryLabel(context) else IosUi.accent(context))
                setPadding(0, dp(6f), 0, dp(2f))
                setLineSpacing(0f, 1.25f)
            })
        }

        val host = LinearLayout(context).apply { orientation = VERTICAL }
        storeHost = host
        page.addView(host, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        renderStoreHost()
        return scroll
    }

    private fun renderStoreHost() {
        val host = storeHost ?: return
        host.removeAllViews()
        if (!MeshMembership.isOnMeshnet()) {
            host.addView(IosUi.sectionFooter(context, "The wallpaper store needs an active Prism meshnet. Serve one, or connect to one, then refresh. The Gallery and Editor keep working offline."))
            return
        }
        val listing = selectedListing
        if (listing != null) {
            renderStoreDetail(host, listing)
            return
        }
        val query = storeQuery.trim().lowercase()
        val listings = WallpaperMarket.listingsForStore().filter {
            query.isEmpty() ||
                it.title.lowercase().contains(query) ||
                it.sellerName.lowercase().contains(query) ||
                it.description.lowercase().contains(query)
        }
        if (listings.isEmpty()) {
            host.addView(IosUi.sectionFooter(context, if (WallpaperMarket.listingsForStore().isEmpty()) {
                "No wallpaper series are for sale here yet. If you sell one, it will appear on every device on this meshnet."
            } else {
                "No series match that search."
            }))
            return
        }
        host.addView(sectionHeader("Series for sale"))
        for (item in listings) {
            host.addView(listingRow(item))
        }
    }

    private fun listingRow(listing: WallpaperMarket.Listing): View {
        val card = LinearLayout(context).apply {
            orientation = HORIZONTAL
            background = GradientDrawable().apply {
                setColor(IosUi.cardBackground(context))
                cornerRadius = dp(12f).toFloat()
            }
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                selectedListing = listing
                storeStatus = ""
                renderStoreHost()
            }
        }
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                setColor(IosUi.fill(context))
                cornerRadius = dp(9f).toFloat()
            }
            clipToOutline = true
        }
        card.addView(image, LayoutParams(dp(82f), dp(82f)))
        val copy = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12f), 0, 0, 0)
        }
        copy.addView(TextView(context).apply {
            text = listing.title
            textSize = 16f
            setTextColor(IosUi.label(context))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        copy.addView(TextView(context).apply {
            text = listing.sellerName.ifBlank { listing.sellerIp } +
                " · ${listing.items.size} wallpaper(s)"
            textSize = 11.5f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(0, dp(3f), 0, 0)
        })
        copy.addView(TextView(context).apply {
            val status = when {
                listing.mine -> "Yours · listed"
                WallpaperMarket.isOwned(listing.id) -> "Owned"
                else -> "${WallpaperMarket.formatPsc(listing.priceMinor)} PSC"
            }
            text = status
            textSize = 13f
            setTextColor(if (listing.mine || WallpaperMarket.isOwned(listing.id)) IosUi.accent(context) else IosUi.label(context))
            setPadding(0, dp(7f), 0, 0)
        })
        card.addView(copy, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(TextView(context).apply {
            text = "›"
            textSize = 22f
            setTextColor(IosUi.tertiaryLabel(context))
            gravity = Gravity.CENTER
            width = dp(24f)
        })
        val preview = listing.items.firstOrNull()?.preview
        if (!preview.isNullOrBlank()) {
            image.setImageBitmap(WallpaperMarket.decodeBase64(preview))
        } else {
            image.setImageDrawable(null)
        }
        return card
    }

    private fun renderStoreDetail(host: LinearLayout, listing: WallpaperMarket.Listing) {
        thumbnails.queue.clear()
        host.addView(TextView(context).apply {
            text = "‹  Back to store"
            textSize = 14f
            setTextColor(IosUi.accent(context))
            setPadding(0, dp(4f), 0, dp(12f))
            setOnClickListener {
                selectedListing = null
                storeStatus = ""
                renderStoreHost()
            }
        })
        host.addView(TextView(context).apply {
            text = listing.title
            textSize = 27f
            setTextColor(IosUi.label(context))
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        host.addView(TextView(context).apply {
            text = "${listing.sellerName.ifBlank { listing.sellerIp }} · ${listing.items.size} wallpapers${if (listing.description.isBlank()) "" else " · ${listing.description}"}"
            textSize = 12.5f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(0, dp(4f), 0, dp(12f))
            setLineSpacing(0f, 1.25f)
        })

        val ownedFiles = WallpaperMarket.ownedFilesFor(listing.id)
        val cards = listing.items.map { item ->
            val local = ownedFiles[item.id]
            WallpaperCard(
                title = item.name,
                subtitle = if (local != null) "Owned · tap to set" else "Preview",
                // Decoded on the tile's worker, not here: four 22 MP wallpapers decoded on the
                // main thread would stall the tap that opened this layout.
                loadPreview = {
                    local?.let { WallpaperMarket.decodeFile(it, 420) }
                        ?: item.preview.takeIf { it.isNotBlank() }?.let(WallpaperMarket::decodeBase64)
                },
                loadFull = {
                    local?.let { WallpaperMarket.decodeFile(it, 4096) }
                        ?: item.preview.takeIf { it.isNotBlank() }?.let(WallpaperMarket::decodeBase64)
                },
            )
        }
        addGrid(host, cards, if (listing.mine || WallpaperMarket.isOwned(listing.id)) {
            { card -> openSetDialog(card) }
        } else null)

        val price = WallpaperMarket.formatPsc(listing.priceMinor)
        if (listing.mine) {
            host.addView(IosUi.sectionFooter(context, "This series is yours and is announced on the meshnet. Your payout address: ${listing.sellerAddress}"))
            host.addView(IosUi.tintedButton(context, "Announce again").apply {
                setOnClickListener {
                    WallpaperMarket.announceMine()
                    storeStatus = "Listing re-announced."
                    renderStoreHost()
                }
            }, LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10f) })
        } else if (WallpaperMarket.isOwned(listing.id)) {
            host.addView(IosUi.sectionFooter(context, if (ownedFiles.size == listing.items.size) {
                "You own this series. Its wallpapers are in Gallery, and they can be set from here too."
            } else {
                "Payment is complete. ${ownedFiles.size} of ${listing.items.size} file(s) have arrived; tap to finish the download."
            }))
            host.addView(IosUi.filledButton(context, if (ownedFiles.size == listing.items.size) "Open in Gallery" else "Finish download").apply {
                setOnClickListener {
                    if (ownedFiles.size == listing.items.size) {
                        showSection(Section.GALLERY)
                    } else {
                        downloadOwned(listing)
                    }
                }
            }, LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10f) })
        } else {
            host.addView(IosUi.filledButton(context, "Buy for $price PSC").apply {
                isEnabled = !storeBusy
                setOnClickListener { confirmPurchase(listing) }
            }, LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10f) })
            host.addView(IosUi.sectionFooter(context, "Pays ${listing.sellerAddress.take(18)}… directly over PrismCoin. The wallpapers are fetched from the seller after the payment is accepted."))
        }
        if (storeStatus.isNotBlank()) {
            host.addView(TextView(context).apply {
                text = storeStatus
                textSize = 12.5f
                setTextColor(if (storeBusy) IosUi.secondaryLabel(context) else IosUi.accent(context))
                setPadding(0, dp(10f), 0, 0)
                setLineSpacing(0f, 1.25f)
            })
        }
    }

    private fun confirmPurchase(listing: WallpaperMarket.Listing) {
        val price = WallpaperMarket.formatPsc(listing.priceMinor)
        PrismDialogFactory.show(
            context = context,
            title = "Buy ${listing.title}?",
            message = "Pay $price PSC to ${listing.sellerAddress}.\n\nThis is a direct PrismCoin payment. Once the chain accepts it, the seller can fetch your wallpapers.",
            positiveText = "Pay $price PSC",
            negativeText = "Cancel",
            onPositive = { purchase(listing) },
        )
    }

    private fun purchase(listing: WallpaperMarket.Listing) {
        if (storeBusy) return
        storeBusy = true
        storeStatus = "Sending payment…"
        renderStoreHost()
        Thread {
            val result = WallpaperMarket.buy(listing)
            mainHandler.post {
                if (!result.ok) {
                    storeBusy = false
                    storeStatus = result.message
                    renderStoreHost()
                    return@post
                }
                storeStatus = result.message
                renderStoreHost()
            }
            if (!result.ok) return@Thread
            val purchase = result.purchase ?: return@Thread
            mainHandler.post { storeStatus = "Downloading wallpapers…"; renderStoreHost() }
            var last = 0
            val complete = WallpaperMarket.download(purchase) { done, total ->
                if (done == total || done - last >= 12) {
                    last = done
                    mainHandler.post {
                        if (storeBusy) {
                            storeStatus = "Downloading wallpapers… $done/$total chunks"
                        }
                    }
                }
            }
            mainHandler.post {
                storeBusy = false
                storeStatus = if (complete) {
                    "Purchase complete. The series is in Gallery."
                } else {
                    "Payment complete, but the seller did not finish sending every wallpaper. Open the series again to retry."
                }
                renderStoreHost()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun downloadOwned(listing: WallpaperMarket.Listing) {
        if (storeBusy) return
        val purchase = WallpaperMarket.purchases().firstOrNull { it.listingId == listing.id } ?: return
        storeBusy = true
        storeStatus = "Fetching the missing wallpapers…"
        renderStoreHost()
        Thread {
            val complete = WallpaperMarket.download(purchase) { done, total ->
                if (done == total || done % 12 == 0) {
                    mainHandler.post { storeStatus = "Downloading wallpapers… $done/$total chunks" }
                }
            }
            mainHandler.post {
                storeBusy = false
                storeStatus = if (complete) "That series is complete." else "The seller could not be reached for every chunk. Try again when both devices are online."
                renderStoreHost()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun openPublishDialog() {
        if (!MeshMembership.isOnMeshnet()) {
            Toast.makeText(context, "Publishing needs an active meshnet", Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasPhotoPermission()) {
            requestPhotoPermission()
            return
        }
        if (!galleryLoaded) {
            loadPhotos()
            Toast.makeText(context, "Photos are still loading — tap Sell again in a moment", Toast.LENGTH_SHORT).show()
            return
        }
        val photos = galleryPhotos.take(60)
        if (photos.isEmpty()) {
            Toast.makeText(context, "No photos available to sell", Toast.LENGTH_SHORT).show()
            return
        }

        val root = LinearLayout(context).apply { orientation = VERTICAL }
        val title = EditText(context).apply {
            hint = "Series name"
            setTextColor(IosUi.label(context))
            setHintTextColor(IosUi.tertiaryLabel(context))
            background = IosUi.fieldBackground(context)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        val price = EditText(context).apply {
            hint = "Price in PSC (for example 10)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(IosUi.label(context))
            setHintTextColor(IosUi.tertiaryLabel(context))
            background = IosUi.fieldBackground(context)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        val description = EditText(context).apply {
            hint = "Short description (optional)"
            setTextColor(IosUi.label(context))
            setHintTextColor(IosUi.tertiaryLabel(context))
            background = IosUi.fieldBackground(context)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        root.addView(title, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(price, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7f) })
        root.addView(description, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7f) })
        root.addView(TextView(context).apply {
            text = "Choose up to 4 wallpapers"
            textSize = 12f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(0, dp(12f), 0, dp(4f))
        })
        val checks = ArrayList<Pair<PhotoBackup.Entry, CheckBox>>()
        val scroll = ScrollView(context)
        val list = LinearLayout(context).apply { orientation = VERTICAL }
        photos.forEach { photo ->
            val check = CheckBox(context).apply {
                text = photo.name
                textSize = 13f
                setTextColor(IosUi.label(context))
            }
            checks += photo to check
            list.addView(check)
        }
        scroll.addView(list)
        root.addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170f)))
        root.addView(TextView(context).apply {
            text = "Buyers pay your PrismCoin address directly. This device must keep the page or the mesh running long enough to deliver the files."
            textSize = 11.5f
            setTextColor(IosUi.tertiaryLabel(context))
            setPadding(0, dp(7f), 0, 0)
        })

        PrismDialogFactory.show(
            context = context,
            title = "Sell a wallpaper series",
            message = "Publish to the Prism store on this meshnet.",
            positiveText = "Publish",
            negativeText = "Cancel",
            customView = root,
            onPositive = {
                val selected = checks.filter { it.second.isChecked }.map { it.first }
                val priceMinor = WallpaperMarket.parsePsc(price.text.toString())
                val name = title.text.toString().trim()
                if (name.isBlank()) {
                    Toast.makeText(context, "A series needs a name", Toast.LENGTH_SHORT).show()
                } else if (priceMinor == null || priceMinor.signum() <= 0) {
                    Toast.makeText(context, "Enter a price above zero", Toast.LENGTH_SHORT).show()
                } else if (selected.isEmpty()) {
                    Toast.makeText(context, "Choose at least one wallpaper", Toast.LENGTH_SHORT).show()
                } else {
                    publishSeries(name, description.text.toString(), priceMinor, selected.mapNotNull(PhotoRepository::uriOf))
                }
            },
        )
    }

    private fun publishSeries(title: String, description: String, priceMinor: BigInteger, uris: List<android.net.Uri>) {
        if (publishing) return
        publishing = true
        storeStatus = "Publishing…"
        storeBusy = true
        renderStoreHost()
        Thread {
            val result = WallpaperMarket.publish(context, title, description, priceMinor, uris)
            mainHandler.post {
                publishing = false
                storeBusy = false
                storeStatus = result.message
                if (result.ok) {
                    selectedListing = result.listing
                }
                renderStoreHost()
            }
        }.apply { isDaemon = true }.start()
    }

    // ── Small pieces ──────────────────────────────────────────────────────

    private fun pageHeader(title: String, subtitle: String): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(0, 0, 0, dp(10f))
        addView(TextView(context).apply {
            text = title
            textSize = 28f
            setTextColor(IosUi.label(context))
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        addView(TextView(context).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(0, dp(3f), 0, 0)
        })
    }

    private fun sectionHeader(text: String): TextView = TextView(context).apply {
        this.text = text.uppercase()
        textSize = 11f
        letterSpacing = 0.07f
        setTextColor(IosUi.secondaryLabel(context))
        setPadding(0, dp(18f), 0, dp(8f))
    }

    private fun searchField(hint: String, value: String, onChange: (String) -> Unit): EditText =
        EditText(context).apply {
            this.hint = hint
            setText(value)
            setSelection(text.length)
            setSingleLine()
            textSize = 13.5f
            setTextColor(IosUi.label(context))
            setHintTextColor(IosUi.tertiaryLabel(context))
            background = IosUi.fieldBackground(context)
            setPadding(dp(13f), dp(9f), dp(13f), dp(9f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    onChange(s?.toString().orEmpty())
                }
            })
        }

    private fun loadingRow(text: String): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(10f), 0, dp(10f))
        addView(ProgressBar(context).apply {
            isIndeterminate = true
            layoutParams = LayoutParams(dp(18f), dp(18f))
        })
        addView(TextView(context).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(dp(9f), 0, 0, 0)
        })
    }

    private companion object {
        /** A 4,000-photo camera roll must not put 4,000 tiles into the view hierarchy at once. */
        const val MAX_GALLERY_PHOTOS = 80
    }

}
