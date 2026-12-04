package com.prism.launcher.vr

import android.app.Activity
import android.app.Presentation
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.prism.launcher.PrismLogger
import com.prism.launcher.SlotAssignment
import com.prism.launcher.display.DisplayPageFactory

/**
 * Prism's pages, on panels in the world.
 *
 * VR_IMPLEMENTATION.md, Phase 3 — "every existing Prism page renders, unchanged, onto a panel in 3D."
 * The page is the real page: [DisplayPageFactory.buildPage] builds the same View the pager shows, a
 * [Presentation] on a private [VirtualDisplay] gives it a real window so it lays out, scrolls, animates
 * and plays video as it always does, and that display's surface is either
 *
 *  * a swapchain the runtime's compositor samples itself (`XR_KHR_android_surface_swapchain`, the
 *    sharpest path: the page is sampled once, by the compositor), or
 *  * a [SurfaceTexture] over a texture the XR renderer draws into the eye buffer (the fallback every
 *    OpenXR-on-Android runtime offers).
 *
 * Which one a panel got is decided per session, by asking the renderer for a Surface and taking null
 * to mean "this runtime does not have it".
 *
 * ## Why the texture name comes from the renderer
 *
 * A texture name belongs to the GL context that made it, and the only context in this process is the
 * XR loop's own, on its own thread. So the panel asks the renderer for a name ([VrWorld]'s
 * reservePanel), which the loop thread makes and hands back; only then can this side build the
 * SurfaceTexture that draws into it and the display that draws on the SurfaceTexture.
 *
 * ## Hidden is not destroyed
 *
 * [VrPagePanel.hide] stops the panel being drawn but leaves the Presentation, the display and the page
 * alive, so a hidden page comes back exactly as it was left — its scroll position, its text, its
 * running work. The phase's "panels keep their state across hide and show" is that sentence.
 */
/**
 * Phase 11: a drag that belongs to the Room rather than to one page.
 *
 * Android's drag-and-drop cannot carry a clip across a `VirtualDisplay`, so a card lifted off the
 * pinboard would end at the edge of its own page. The stage hands the gesture to this instead: the
 * pointer keeps reading the ray, the Room reports which object it is over, and the drop is a normal
 * store write on the source page.
 */
interface VrRoomDrag {
    val active: Boolean
    fun moveTo(panelKey: String?, u: Float, v: Float)
    fun drop(panelKey: String?, u: Float, v: Float)
}

class VrPagePanel(
    val key: String,
    val slot: SlotAssignment,
    val index: Int,
    val widthPx: Int,
    val heightPx: Int,
    /** How many panels the arc holds, so this one knows the distance the renderer will use. */
    val count: Int = 1,
    /**
     * Phase 11's door: a Room object builds its own page (a pinboard, a tray) rather than asking
     * the display factory for a catalogue slot. Null keeps every existing panel exactly as it was.
     */
    private val buildPage: ((Activity, SlotAssignment, Int) -> View)? = null,
) {
    private var texture: Int = 0
    private var surfaceTexture: SurfaceTexture? = null
    /** The compositor's own surface, when this runtime has surface swapchains. */
    private var layerSurface: Surface? = null
    private var surface: Surface? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    var page: View? = null
        private set

    /** Phase 9: the theme's material around the page, so a press can dim the object itself. */
    private var material: com.prism.launcher.theme.VrMaterialFrame? = null

    val aspect: Float get() = widthPx.toFloat() / heightPx

    // ── Phase 6's state: where the window is, how big it is, how dense its layout is ─────────────
    //
    // These are the numbers the workspace saves and the manipulator writes. They are not a second
    // copy of the renderer's placement: every write goes through `nativePanelTransform`/
    // `nativePanelSize`, and the renderer stays the one place placement is computed.

    var widthM: Float = 0f
        private set
    var heightM: Float = 0f
        private set
    var densityDpi: Int = VrPanels.PANEL_DENSITY
        private set
    var distanceM: Float = VrLegibility.distanceFor(index, count)
        private set
    /** True once the user has placed this panel themselves. */
    var placed: Boolean = false
        private set
    var layoutX: Float = 0f
        private set
    var layoutY: Float = 1.45f
        private set
    var layoutZ: Float = -distanceM
        private set
    var layoutYaw: Float = 0f
        private set

    /** Phase 6: a minimised window is hidden, not destroyed — the page keeps its state. */
    var minimised: Boolean = false
        private set

    /** An arrangement to apply as soon as this panel's display is up. */
    var pendingRestore: VrWorkspace.Saved? = null

    private var renderWidth = widthPx
    private var renderHeight = heightPx
    private var renderDensity = VrPanels.PANEL_DENSITY

    /** True once the page is live on its display. */
    val isOpen: Boolean get() = presentation != null

    /** True when the runtime's compositor samples this panel itself. */
    val composited: Boolean get() = layerSurface != null

    /**
     * Tries to open the panel. False means the renderer had no texture to give yet (the session is
     * still coming up); the caller retries, because a panel that gives up here never appears.
     */
    fun open(activity: Activity, densityDpi: Int): Boolean {
        if (isOpen) return true
        if (texture == 0) {
            texture = VrWorld.nativePanelReserve(key)
            if (texture == 0) return false
        }
        val manager = activity.getSystemService(DisplayManager::class.java) ?: return false

        // Phase 5: the panel's layout density and its physical size, both from the distance the
        // renderer will place it at. The density is what makes a 14 sp line cover 1.3 degrees; the
        // size is what keeps the page's chosen dp width at that density.
        val density = VrLegibility.densityFor(widthPx)
        val metres = VrLegibility.sizeFor(widthPx, heightPx, density, distanceM)
        VrWorld.nativePanelSize(key, metres[0], metres[1])
        widthM = metres[0]
        heightM = metres[1]
        // The parameter of the same name is the caller's request; this keeps what the panel opened at.
        this.densityDpi = density
        layoutZ = -distanceM

        // The compositor's path first. A Surface from here is the runtime saying it will sample this
        // panel directly; null is not an error, it is the runtime saying it will not.
        val compositorSurface = runCatching {
            VrWorld.nativePanelLayerSurface(key, widthPx, heightPx)
        }.getOrNull()

        // The fallback path renders the page 1.3x and the panel shader sharpens it back down; its
        // density is raised by the same factor, so the LAYOUT is identical and only the sampling is
        // denser. The compositor path samples the page once, so it needs neither.
        val renderWidth: Int
        val renderHeight: Int
        val renderDensity: Int
        if (compositorSurface != null) {
            renderWidth = widthPx
            renderHeight = heightPx
            renderDensity = density
        } else {
            renderWidth = VrLegibility.supersampledPixels(widthPx)
            renderHeight = (renderWidth * heightPx.toFloat() / widthPx).toInt()
            renderDensity = (density * VrLegibility.SUPERSAMPLE).toInt()
        }
        this.renderWidth = renderWidth
        this.renderHeight = renderHeight
        this.renderDensity = renderDensity

        val target: Surface
        if (compositorSurface != null) {
            layerSurface = compositorSurface
            target = compositorSurface
        } else {
            val texture2d = SurfaceTexture(texture).apply {
                setDefaultBufferSize(renderWidth, renderHeight)
                // The renderer samples this texture once a frame; the listener is what tells it there is
                // something new to sample, so a still page costs nothing and a page that redraws is
                // always current.
                setOnFrameAvailableListener({ VrWorld.nativePanelFrame(key) }, Handler(Looper.getMainLooper()))
            }
            surfaceTexture = texture2d
            target = Surface(texture2d)
        }
        surface = target

        val virtual = runCatching {
            manager.createVirtualDisplay(
                "prism-vr-$key", renderWidth, renderHeight, renderDensity, target,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            )
        }.getOrNull() ?: run {
            PrismLogger.logWarning("VrPanels", "no VirtualDisplay for $key")
            return false
        }
        display = virtual

        val holder = FrameLayout(activity)
        // Phase 9: a layout's `material` / `depth` / `press` attributes mean nothing on a phone and
        // become shading here. Set only for the duration of the build, so the next page built
        // anywhere else in the app is flat again.
        com.prism.launcher.theme.AndroidThemeRenderer.vrMaterials = activeVrSpec() != null
        com.prism.launcher.theme.AndroidThemeRenderer.vrPixelsPerMetre =
            renderWidth / metres[0].coerceAtLeast(0.05f)
        val view = try {
            buildPage?.invoke(activity, slot, index) ?: DisplayPageFactory.buildPage(activity, slot, index)
        } finally {
            com.prism.launcher.theme.AndroidThemeRenderer.vrMaterials = false
            com.prism.launcher.theme.AndroidThemeRenderer.vrPixelsPerMetre = 0f
        }
        page = view
        // Phase 5's clamp: a theme's small type is fine on a phone at arm's length and is a grey
        // smear on a slate two metres away. It raises, never shrinks.
        VrLegibility.applyMinimumText(view)
        // Phase 7: high contrast is a panel-level decision, and it has to happen before the page draws.
        if (com.prism.launcher.PrismSettings.getVrHighContrast()) VrLegibility.applyHighContrast(view)
        // Phase 10: Workshop's keys, rockers and faders, when the stage's theme asked for them. The
        // travel is measured on the panel's own density, so 2 mm is 2 mm on the glass.
        com.prism.launcher.theme.VrWorkshopControls.skin(view, renderDensity / 25.4f, activeVrSpec())
        // Phase 9: the panel's own material, from the theme's `vr` block. A theme that never wrote
        // one gets the bare page, which is its flat slates answer rather than a missing feature.
        val framed = materialFrame(activity, view, com.prism.launcher.theme.VR_ROLE_SURFACE, renderWidth / metres[0].coerceAtLeast(0.05f))
        material = framed as? com.prism.launcher.theme.VrMaterialFrame
        holder.addView(
            framed,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        presentation = object : Presentation(activity, virtual.display) {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                setContentView(holder)
            }
        }.also { runCatching { it.show() }.onFailure { PrismLogger.logError("VrPanels", "could not show $key", it) } }
        com.prism.launcher.theme.ThemeVrSounds.play(activeVrSpec(), com.prism.launcher.theme.VR_SOUND_OPEN, 0.4f)
        surfaceTexture?.let { VrWorld.nativePanelAttach(key, it, aspect) }
        // A saved arrangement is applied here rather than at startup: the renderer only knows a panel
        // once its texture exists, so a transform asked for before this would be dropped.
        pendingRestore?.let { saved ->
            pendingRestore = null
            restore(saved.x, saved.y, saved.z, saved.yaw, saved.width)
            if (saved.minimised) minimise()
        }
        PrismLogger.logInfo(
            "VrPanels",
            "$key open at ${renderWidth}x$renderHeight @ ${renderDensity}dpi " +
                "(${"%.2f".format(metres[0])}x${"%.2f".format(metres[1])} m)" +
                if (composited) " (composited by the runtime)" else " (eye buffer, supersampled)",
        )
        return true
    }

    /** Phase 9: the material dims while the ray or fingertip is held against the panel. */
    fun press(down: Boolean) {
        material?.press(down)
    }

    /** Phase 6: minimise is hide-with-a-record, so the workspace can restore it minimised. */
    fun minimise() {
        minimised = true
        hide()
    }

    fun unminimise() {
        minimised = false
        show()
    }

    // ── Phase 6: the window manager's own verbs ────────────────────────────────────────────────

    /**
     * Puts the panel where the user dragged it, and keeps its type the same angular size.
     *
     * The renderer is told once; drawing, ray hits, fingertip searches and the compositor's own
     * placement all read that placement back out, so there is nothing to keep in step.
     */
    fun place(atX: Float, atY: Float, atZ: Float, yaw: Float) {
        layoutX = atX
        layoutY = atY
        layoutZ = atZ
        layoutYaw = yaw
        placed = true
        VrWorld.nativePanelTransform(key, atX, atY, atZ, yaw, true)
        applyDistance(Math.hypot(atX.toDouble(), atZ.toDouble()).toFloat())
    }

    /** Hands the panel back to the arc's slot. */
    fun resetPlacement() {
        placed = false
        layoutX = 0f
        layoutY = 1.45f
        layoutZ = -VrLegibility.distanceFor(index, count)
        layoutYaw = 0f
        VrWorld.nativePanelTransform(key, 0f, 0f, 0f, 0f, false)
        applyDistance(VrLegibility.distanceFor(index, count))
    }

    /**
     * Phase 5 and Phase 6 together: the density follows the distance, so a window dragged nearer
     * re-lays out with larger type instead of being stretched.
     *
     * The display is resized rather than rebuilt, which is what lets a page keep its scroll position,
     * its text and its running work through the change — a `VirtualDisplay` reconfigures its window in
     * place. A panel the runtime composites keeps its swapchain's density: that surface's size belongs
     * to the compositor, and changing it under it would sample a stale buffer.
     */
    fun applyDistance(metres: Float) {
        distanceM = metres.coerceIn(0.45f, 6f)
        val wanted = VrLegibility.densityForDistance(widthPx, widthM, distanceM)
        if (wanted != densityDpi) {
            densityDpi = wanted
            if (!composited && display != null) {
                renderDensity = (wanted * VrLegibility.SUPERSAMPLE).toInt()
                runCatching { display?.resize(renderWidth, renderHeight, renderDensity) }
            }
        }
        if (widthM > 0.01f) VrWorld.nativePanelSize(key, widthM, heightM)
    }

    /** The corner handle: a new physical width, height following the page's aspect. */
    fun resizeTo(newWidthM: Float) {
        widthM = newWidthM.coerceIn(0.30f, 3.2f)
        heightM = widthM / aspect
        applyDistance(distanceM)
    }

    /** Restores a saved arrangement once the panel is open. */
    fun restore(atX: Float, atY: Float, atZ: Float, yaw: Float, savedWidthM: Float) {
        if (savedWidthM > 0.01f) {
            widthM = savedWidthM
            heightM = widthM / aspect
        }
        place(atX, atY, atZ, yaw)
    }

    /** Stops drawing it, keeps it: the page is still live, so it comes back as it was. */
    fun hide() = VrWorld.nativePanelVisible(key, false)

    fun show() = VrWorld.nativePanelVisible(key, true)

    fun close() {
        VrWorld.nativePanelVisible(key, false)
        runCatching { presentation?.dismiss() }
        presentation = null
        runCatching { display?.release() }
        display = null
        if (layerSurface != null) {
            runCatching { VrWorld.nativePanelLayerRelease(key) }
            layerSurface = null
        }
        runCatching { surface?.release() }
        surface = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        com.prism.launcher.theme.ThemeVrSounds.play(activeVrSpec(), com.prism.launcher.theme.VR_SOUND_CLOSE, 0.3f)
        VrWorld.nativePanelRelease(key)
        page = null
        material = null
        texture = 0
    }
}

/**
 * A panel that hosts a Prism screen which is not a page.
 *
 * The controller map is a `View` that belongs to no slot: it is a tool, opened over the world, and it
 * has to be usable with the controllers while the stage is running. Everything about getting real
 * pixels into the XR pipeline is the same as [VrPagePanel] — a [VirtualDisplay] over either a
 * compositor swapchain or a [SurfaceTexture] — so this is that class with the page replaced by a
 * builder.
 */
class VrToolPanel(
    private val key: String,
    private val widthPx: Int,
    private val heightPx: Int,
    private val buildView: (Activity) -> View,
) {
    private val handler = Handler(Looper.getMainLooper())

    /**
     * The panel this one hangs under, if any.
     *
     * Prism Writer's keyboard is a tool panel that belongs to a page: it sits below that page's
     * bottom edge rather than taking a slot in the arc, because a keyboard is part of the thing you
     * are typing on, not a sixth window next to it.
     */
    private var anchorKey: String? = null

    /** Hangs this panel under [key] (or nowhere, with null), and tells the renderer. */
    fun anchorTo(key: String?) {
        anchorKey = key
        if (isOpen) VrWorld.nativePanelAnchor(this.key, key ?: "")
    }
    private var texture: Int = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var layerSurface: Surface? = null
    private var surface: Surface? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var attempts = 0
    var page: View? = null
        private set

    val aspect: Float get() = widthPx.toFloat() / heightPx
    val isOpen: Boolean get() = presentation != null
    val composited: Boolean get() = layerSurface != null

    /**
     * Opens it, retrying until the renderer can name a texture.
     *
     * The first frames of a session are what create textures, so a panel asked for in `onCreate` is
     * normally open on the second try; the limit stops a stage with no session from retrying forever.
     */
    fun start(activity: Activity, densityDpi: Int) {
        if (isOpen) return
        if (open(activity, densityDpi)) return
        if (attempts++ < 40) handler.postDelayed({ start(activity, densityDpi) }, 250)
        else PrismLogger.logWarning("VrPanels", "gave up opening $key")
    }

    private fun open(activity: Activity, densityDpi: Int): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return true
        if (texture == 0) {
            texture = VrWorld.nativePanelReserve(key)
            if (texture == 0) return false
        }
        VrWorld.nativePanelAnchor(key, anchorKey ?: "")
        val manager = activity.getSystemService(DisplayManager::class.java) ?: return false

        val compositorSurface = runCatching {
            VrWorld.nativePanelLayerSurface(key, widthPx, heightPx)
        }.getOrNull()

        val target: Surface
        if (compositorSurface != null) {
            layerSurface = compositorSurface
            target = compositorSurface
        } else {
            val texture2d = SurfaceTexture(texture).apply {
                setDefaultBufferSize(widthPx, heightPx)
                setOnFrameAvailableListener({ VrWorld.nativePanelFrame(key) }, Handler(Looper.getMainLooper()))
            }
            surfaceTexture = texture2d
            target = Surface(texture2d)
        }
        surface = target

        val virtual = runCatching {
            manager.createVirtualDisplay(
                "prism-vr-$key", widthPx, heightPx, densityDpi, target,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            )
        }.getOrNull() ?: return false
        display = virtual

        val holder = FrameLayout(activity)
        // Phase 9: a tool panel's own primitives are the theme's chrome too, so the build gets the
        // same material switch a page does.
        com.prism.launcher.theme.AndroidThemeRenderer.vrMaterials = activeVrSpec() != null
        com.prism.launcher.theme.AndroidThemeRenderer.vrPixelsPerMetre = widthPx / 1.26f
        val view = try {
            buildView(activity)
        } finally {
            com.prism.launcher.theme.AndroidThemeRenderer.vrMaterials = false
            com.prism.launcher.theme.AndroidThemeRenderer.vrPixelsPerMetre = 0f
        }
        page = view
        VrLegibility.applyMinimumText(view)
        // Phase 7: high contrast is a panel-level decision, and it has to happen before the page draws.
        if (com.prism.launcher.PrismSettings.getVrHighContrast()) VrLegibility.applyHighContrast(view)
        com.prism.launcher.theme.VrWorkshopControls.skin(view, densityDpi / 25.4f, activeVrSpec())
        // A tool panel is the theme's chrome rather than its page: the same material system, a
        // different role, which is what makes the two read as parts of one object.
        holder.addView(
            materialFrame(activity, view, com.prism.launcher.theme.VR_ROLE_CHROME, widthPx / 1.26f),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        presentation = object : Presentation(activity, virtual.display) {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                setContentView(holder)
            }
        }.also { runCatching { it.show() }.onFailure { PrismLogger.logError("VrPanels", "could not show $key", it) } }
        com.prism.launcher.theme.ThemeVrSounds.play(activeVrSpec(), com.prism.launcher.theme.VR_SOUND_OPEN, 0.35f)
        surfaceTexture?.let { VrWorld.nativePanelAttach(key, it, aspect) }
        PrismLogger.logInfo("VrPanels", "$key open on a ${widthPx}x$heightPx display")
        return true
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        VrWorld.nativePanelVisible(key, false)
        runCatching { presentation?.dismiss() }
        presentation = null
        runCatching { display?.release() }
        display = null
        if (layerSurface != null) {
            runCatching { VrWorld.nativePanelLayerRelease(key) }
            layerSurface = null
        }
        runCatching { surface?.release() }
        surface = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        com.prism.launcher.theme.ThemeVrSounds.play(themeVr(), com.prism.launcher.theme.VR_SOUND_CLOSE, 0.3f)
        VrWorld.nativePanelRelease(key)
        page = null
        texture = 0
    }

    /** The stage theme's physical description, or null when it never wrote one. */
    private fun themeVr(): com.prism.launcher.theme.ThemeVrSpec? =
        runCatching { com.prism.launcher.theme.PrismThemes.stageTheme().vr }.getOrNull()
}

/**
 * The arc of panels in front of the user: up to [MAX_PANELS] pages, opened in the order given, left to
 * right. Owned by [VrActivity]; every method is main thread, except [panelFor], which the pointer
 * thread calls and which therefore reads a snapshot the main thread publishes.
 */
class VrPanels(private val activity: Activity, private val room: String = "room") {

    companion object {
        /** Six, because Phase 6's own done-when asks for a layout of six panels. */
        const val MAX_PANELS = 6

        /** The pages a VR stage opens when it was not told which: the three that are useful standing up. */
        val DEFAULT_SLOTS = listOf(SlotAssignment.Messaging, SlotAssignment.FileExplorer, SlotAssignment.Journal)

        /** A page's own pixels. XHDPI so a page's 14 sp line is large on the panel, not shrunk to fit. */
        const val PANEL_WIDTH = 1024
        const val PANEL_HEIGHT = 2048
        const val PANEL_DENSITY = 320
    }

    private val handler = Handler(Looper.getMainLooper())
    private val panels = ArrayList<VrPagePanel>()

    private val retry = object : Runnable {
        override fun run() {
            var waiting = false
            for (panel in panels) {
                if (panel.isOpen) continue
                if (!panel.open(activity, PANEL_DENSITY)) waiting = true
            }
            // The session's first frames are what make the texture names, so a panel asked for in
            // onCreate is normally open on the second try.
            if (waiting && attempts++ < 40) handler.postDelayed(this, 250)
        }
    }

    private var attempts = 0

    /** The slots this arc was opened with, so a theme change can rebuild it in place. */
    private var openedSlots: List<SlotAssignment> = emptyList()

    /**
     * Phase 10: rebuilds every page after a theme change.
     *
     * A View bakes its colour, corner radius and typeface when it is constructed, so a theme switch
     * cannot repaint an open page -- the same reason the phone's hosts recreate the visible screen.
     * The arrangement is saved first and restored as each panel reopens, so the windows come back
     * where the user left them with the new theme's pages in them. It is a page rebuild, not an app
     * restart: the session, the room and the anchor never go away.
     */
    fun reopen() {
        if (activity.isFinishing || activity.isDestroyed) return
        val slots = openedSlots.ifEmpty { panels.map { it.slot } }
        if (slots.isEmpty()) return
        remember()
        val carousel = carousel
        for (panel in panels) panel.close()
        panels.clear()
        attempts = 0
        publish()
        open(slots)
        rotateCarousel(carousel)
        restoreSaved()
        PrismLogger.logInfo("VrPanels", "pages rebuilt for the theme")
    }

    /**
     * Adds a panel that was built for the Room rather than for a catalogue slot.
     *
     * It joins the same published array the pointer hits and the same workspace the pages are saved
     * in, which is what lets a pinboard be a real interactive surface instead of a picture.
     */
    /** Phase 11's Room-level carry, set by the shell while a card is off its page. */
    @Volatile
    var roomDrag: VrRoomDrag? = null

    fun add(panel: VrPagePanel) {
        if (activity.isFinishing || activity.isDestroyed) return
        panels.add(panel)
        publish()
        attempts = 0
        handler.removeCallbacks(retry)
        handler.post(retry)
    }

    /** Removes a Room panel without disturbing the pages around it. */
    fun remove(panel: VrPagePanel) {
        panel.close()
        panels.remove(panel)
        publish()
    }

    /** Opens a panel per slot. Any beyond [MAX_PANELS] are ignored rather than crowded in. */
    fun open(slots: List<SlotAssignment>) {
        if (activity.isFinishing || activity.isDestroyed) return
        openedSlots = slots
        for ((index, slot) in slots.take(MAX_PANELS).withIndex()) {
            val panel = VrPagePanel("slot-$index", slot, index, PANEL_WIDTH, PANEL_HEIGHT, slots.take(MAX_PANELS).size)
            panels.add(panel)
        }
        // Published before the retries: the objects are stable, so the pointer can hold this array
        // while the panels are still opening, and `page` becomes non-null as each one connects.
        publish()
        PrismLogger.logInfo("VrPanels", "${panels.size} panels: ${panels.joinToString { it.slot.serialize() }}")
        handler.post(retry)
    }

    fun hide(index: Int) = panels.getOrNull(index)?.hide()

    fun show(index: Int) = panels.getOrNull(index)?.show()

    /**
     * The page at a panel's creation order, read from the pointer thread.
     *
     * `gPanels` in the renderer and this list are created in the same order, so the order a ray hit
     * reports is an index here. The array is published whole, so a reader never sees a half-filled
     * list even if a panel opens at the same moment.
     */
    @Volatile
    private var snapshot: Array<VrPagePanel> = emptyArray()

    fun panelFor(order: Int): VrPagePanel? = snapshot.getOrNull(order)

    fun openPanels(): List<VrPagePanel> = snapshot.toList()

    /** Called by the stage once the retries settle; the pointer thread only ever reads this. */
    fun publish() {
        snapshot = panels.toTypedArray()
    }

    // ── Phase 6: the carousel and the workspace ────────────────────────────────────────

    /** How far the carousel has been turned, radians. The renderer applies it to the arc. */
    var carousel: Float = 0f
        private set

    fun rotateCarousel(radians: Float) {
        carousel = radians
        VrWorld.nativeCarousel(radians)
    }

    /**
     * Phase 7's reduced-motion settle: the carousel lands on a slot instead of wherever it stopped.
     *
     * The step is the renderer's own spread (`arcModel`), derived from the widest page's width at the
     * distance it sits at, so the snap lands on an arrangement the arc would have chosen itself.
     */
    fun snapCarousel() {
        val open = panels.filter { it.isOpen && !it.placed && it.widthM > 0.01f }
        if (open.isEmpty()) return
        val widest = open.maxOf { it.widthM }
        val radius = open.map { it.distanceM }.average().toFloat().coerceAtLeast(0.6f)
        val step = (2f * kotlin.math.atan((widest * 0.5f + 0.06f) / radius)).coerceAtMost(0.72f)
        if (step < 1e-3f) return
        rotateCarousel(kotlin.math.round(carousel / step) * step)
    }

    /** Saves every panel's page, place, size and minimised state, plus the carousel's turn. */
    fun remember() {
        runCatching {
            com.prism.launcher.PrismSettings.setVrLayout(VrWorkspace.encode(carousel, openPanels()), room)
        }.onFailure { PrismLogger.logError("VrPanels", "the arrangement did not save", it) }
    }

    /**
     * Puts every window back where it was at the last save.
     *
     * Panels whose display is not up yet keep the numbers until [VrPagePanel.open] applies them; the
     * carousel is global and can be turned at once.
     */
    fun restoreSaved() {
        val layout = VrWorkspace.decode(
            runCatching { com.prism.launcher.PrismSettings.getVrLayout(room) }.getOrDefault(""),
        ) ?: return
        rotateCarousel(layout.carousel)
        for (panel in panels) {
            val saved = layout.panels[panel.key] ?: continue
            if (panel.isOpen) {
                panel.restore(saved.x, saved.y, saved.z, saved.yaw, saved.width)
                if (saved.minimised) panel.minimise() else panel.unminimise()
            } else {
                panel.pendingRestore = saved
            }
        }
        PrismLogger.logInfo("VrPanels", "restored ${layout.panels.size} placed windows")
    }

    /**
     * Phase 8: a window put down near a real surface rests on it.
     *
     * A room's planes are only known once the headset has scanned it, so this does nothing on a
     * stage with no room understanding — which is the honest answer rather than a guess. When there
     * are planes, a window whose underside is within 10 cm of a surface and whose footprint overlaps
     * that surface has its height set so it stands on it, and its position clamped to stay on it.
     * The user's yaw is kept: a window turned to face them is the arrangement they asked for, and a
     * snap that also twisted it would be a snap they did not.
     *
     * Returns how many windows were put down, for the log line and for a caller that wants to know
     * whether anything happened.
     */
    fun snapToSurfaces(): Int {
        val planes = runCatching { VrRoom.planes() }.getOrDefault(emptyList())
            .filter { it.kind == VrRoom.Kind.SURFACE && it.areaM2 > 0.02f }
        if (planes.isEmpty()) return 0
        var snapped = 0
        for (panel in panels) {
            if (!panel.isOpen || panel.minimised) continue
            val bottom = panel.layoutY - panel.heightM * 0.5f
            val plane = planes.minByOrNull { candidate ->
                val dx = panel.layoutX - candidate.centreX
                val dz = panel.layoutZ - candidate.centreZ
                val over = kotlin.math.abs(dx) <= candidate.halfWidth + panel.widthM * 0.5f &&
                    kotlin.math.abs(dz) <= candidate.halfDepth + 0.05f
                if (!over) Float.MAX_VALUE
                else kotlin.math.abs(bottom - candidate.centreY) + kotlin.math.hypot(dx.toDouble(), dz.toDouble()).toFloat() * 0.1f
            } ?: continue
            if (kotlin.math.abs(bottom - plane.centreY) > 0.10f) continue
            val atX = panel.layoutX.coerceIn(plane.centreX - plane.halfWidth, plane.centreX + plane.halfWidth)
            val atZ = panel.layoutZ.coerceIn(plane.centreZ - plane.halfDepth, plane.centreZ + plane.halfDepth)
            val atY = plane.centreY + panel.heightM * 0.5f + 0.02f
            if (atX == panel.layoutX && atY == panel.layoutY && atZ == panel.layoutZ) continue
            panel.place(atX, atY, atZ, panel.layoutYaw)
            snapped++
            PrismLogger.logInfo(
                "VrPanels",
                "${panel.key} rests on the ${plane.label} at %.2f m".format(plane.centreY),
            )
        }
        return snapped
    }

    /** Back to the arc: every window in its slot, the carousel straight ahead. */
    fun resetLayout() {
        rotateCarousel(0f)
        for (panel in panels) panel.resetPlacement()
        remember()
    }

    /** The panel a page belongs to, for the picker and the tool panels. */
    fun panelForKey(key: String): VrPagePanel? = openPanels().firstOrNull { it.key == key }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        for (panel in panels) panel.close()
        panels.clear()
        snapshot = emptyArray()
    }
}

/**
 * The page as an object: the theme's material wrapped round a page, or the page by itself.
 *
 * [pixelsPerMetre] is what turns the theme's millimetres into this panel's pixels, so the same
 * 1.2 mm edge looks the same thickness however large the window has been resized.
 */
private fun materialFrame(
    context: android.content.Context,
    page: android.view.View,
    role: String,
    pixelsPerMetre: Float,
): android.view.View {
    val spec = runCatching { com.prism.launcher.theme.PrismThemes.stageTheme().vr }.getOrNull() ?: return page
    return com.prism.launcher.theme.VrMaterialFrame(context, spec, role, pixelsPerMetre).apply { content(page) }
}

/** The active theme's physical description, or null when it never wrote one. */
private     fun activeVrSpec(): com.prism.launcher.theme.ThemeVrSpec? =
        runCatching { com.prism.launcher.theme.PrismThemes.stageTheme().vr }.getOrNull()
