package com.prism.launcher.vr

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import com.prism.launcher.PrismLogger
import com.prism.launcher.SlotAssignment
import com.prism.launcher.aether.AetherMeshPresence

/**
 * The immersive side of Prism: an OpenXR session, rendered by [prism_xr.cpp](app/src/vr/cpp/prism_xr.cpp).
 *
 * VR_IMPLEMENTATION.md, Phase 2 — "VrActivity in `app/src/vr/java`: owns the session lifecycle (focus,
 * visible, stopping), recentering, boundary changes, and pause/resume. It maps them to the existing page
 * lifecycle so pages pause exactly as they do when the phone screen turns off."
 *
 * ── WHAT THIS CLASS DOES NOT DO ────────────────────────────────────────────────────────────────
 *
 * There is no view, no layout and no UI thread work beyond lifecycle. The XR session and the frame loop
 * live on their own native thread because they have to: `xrWaitFrame` blocks until the compositor's
 * prediction time, and running that on the UI thread would deadlock every input event in the process
 * for a display frame at a time. The two sides meet at three atomics — start, stop, and paused — which
 * is why a lifecycle change here can never block on a frame that is already in flight.
 *
 * ── THE RUNTIME OWNS THE EXIT ──────────────────────────────────────────────────────────────────
 *
 * Leaving through the system menu (the runtime's own home) does not call `finish()` from the app's side:
 * the runtime raises `XR_SESSION_STATE_EXITING` and the loop stops. Nothing on the Java side hears that,
 * so [watchSession] polls `nativeIsRunning()` and finishes the activity when the session is gone. That is
 * the "hand off to and back from the runtime's own home on exit" the phase asks for, and it is a poll
 * rather than a JNI up-call on purpose: an up-call would have to attach this thread to the JVM from
 * inside a frame, which is exactly where a crash would take the whole session down with it.
 */
class VrActivity : Activity() {

    companion object {
        /** Which procedural scene the renderer builds; see `buildScene` in prism_xr.cpp. */
        const val EXTRA_SCENE = "com.prism.launcher.vr.SCENE"
        const val SCENE_ROOM = 0
        const val SCENE_CITY = 1

        /**
         * A tool panel to open beside the pages. `controller-map` is the controller map with its
         * custom actions — the same screen Settings → Other opens on the phone, over the same map.
         */
        const val EXTRA_TOOL = "com.prism.launcher.vr.TOOL"
        const val TOOL_CONTROLLER_MAP = "controller-map"

        /** Which pages the stage opens, comma separated (`SlotAssignment.serialize`). Absent = the three defaults. */
        const val EXTRA_SLOTS = "com.prism.launcher.vr.SLOTS"

        /** Opens Phase 8's room setup over the stage: choose the desk or the wall. */
        const val EXTRA_ROOM_SETUP = "com.prism.launcher.vr.ROOM_SETUP"

        /**
         * Loaded once, and a failure is survivable: a device with no OpenXR runtime (every phone) or a
         * build that did not package the library reports it and backs out, rather than dying with an
         * `UnsatisfiedLinkError` at the first native call.
         */
        private val libraryLoaded: Boolean by lazy {
            runCatching { System.loadLibrary("prism_xr") }
                .onFailure { PrismLogger.logError("VR", "prism_xr did not load", it) }
                .isSuccess
        }

        // Static, not instance methods: prism_xr.cpp declares its JNI entry points with a `jclass`
        // second parameter (`Java_com_prism_launcher_vr_VrActivity_nativeStart(JNIEnv*, jclass, ...)`),
        // which is what a static native method binds to. An instance method would hand over the object
        // instead, and every call would fail to link at the first invocation rather than at build time.
        @JvmStatic private external fun nativeStart(nativeLibDir: String, activity: Activity, scene: Int): Boolean
        @JvmStatic private external fun nativeStop()
        @JvmStatic private external fun nativeSetPaused(paused: Boolean)
        @JvmStatic private external fun nativeIsRunning(): Boolean
        @JvmStatic private external fun nativeFramesSubmitted(): Long
    }

    private var watcher: Thread? = null
    private var panels: VrPanels? = null
    private var roomShell: VrRoomShell? = null
    private var toolPanel: VrToolPanel? = null
    private var pointer: VrPointer? = null
    private var writer: VrWriter? = null
    private var bubble: VrWriterBubble? = null

    /** Phase 8: "this is my desk", as a panel. Null unless it is open. */
    private var roomSetup: VrToolPanel? = null

    /** True once the setup panel has been given its place in front of the user. */
    private var roomSetupPlaced = false

    private val bubbleHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Keeps the Writer bubble in step with whether it can be reached at all.
     *
     * Settings runs in a panel of this same process, so the switch can be flipped while the stage is
     * on screen; polling once a second means the bubble appears the moment it is turned on, and
     * cannot drift out of step with what Settings shows. It is also the retry that places the bubble:
     * the first panels of a session open a tick late, and placement only happens once one is open.
     */
    private val bubbleWatch = object : Runnable {
        override fun run() {
            syncBubble()
            syncStageTheme()
            bubbleHandler.postDelayed(this, 1000L)
        }
    }

    private fun syncBubble() {
        if (isFinishing || isDestroyed) return
        // Phase 7 and 8 switches apply while the stage is up, not only when it opens.
        VrWorld.nativeSeated(VrComfort.seated)
        // The city is a place, not a room: its session never has passthrough, and the renderer skips
        // her whole world while it is on. Re-applying the room's switch here every second painted
        // the real room over her city a moment after it opened, which is what "nothing like her
        // city" was: the panels, and the room behind them.
        if (runningScene != SCENE_CITY) {
            VrWorld.nativePassthrough(com.prism.launcher.PrismSettings.getVrPassthrough())
            roomShell?.tick()
        }
        // Phase 8: the anchor the runtime persisted is written down here, once it exists, and the
        // saved one is asked for again until the session can answer.
        VrRoom.tick()
        VrRoom.restoreIfNeeded()
        placeRoomSetup()
        // Default on, because on a headset the keyboard switch cannot succeed and the bubble is the
        // only route into Prism Writer. Turning Prism Writer off in Settings clears the same flag
        // and takes the bubble with it, so the switch is still the last word.
        val wanted = com.prism.launcher.PrismSettings.getWriterBubble()
        val existing = bubble
        if (!wanted) {
            if (existing != null) {
                existing.close()
                bubble = null
                pointer?.bubble = null
                writer?.conceal()
            }
            return
        }
        if (existing == null) {
            android.util.Log.i("PrismVR", "Writer bubble on")
            // The press arrives on the pointer's polling thread; the keyboard is Views, so the
            // toggle belongs to the UI thread.
            val created = VrWriterBubble { runOnUiThread { writer?.toggle() } }
            bubble = created
            pointer?.bubble = created
            created.start(this)
        } else {
            // Every pass is the placement retry: visible only turns true once the panel is open.
            existing.start(this)
        }
    }

    /** The scene this session was built for, so a second door into the stage can replace it. */
    private var runningScene = SCENE_ROOM

    @Volatile
    private var stopping = false

    /** The stage theme's `vr` block, or null when the theme never described itself. */
    private fun activeThemeVr(): com.prism.launcher.theme.ThemeVrSpec? =
        runCatching { com.prism.launcher.theme.PrismThemes.stageTheme().vr }.getOrNull()

    /**
     * What the stage was last built for: the theme's id plus the store's revision.
     *
     * Phase 10's done-when is that switching to Fusion makes every object flat and glowing without
     * a restart, so the stage watches this key while it is up. A theme that did not change costs
     * one string comparison a second.
     */
    private var stageThemeKey = ""

    /**
     * Applies a theme change to a stage that is already running.
     *
     * The room, its light and the panel material are numbers the renderer reads every frame, so they
     * change at once. The pages are Views, and a View bakes its own colours when it is built, so the
     * arc is rebuilt in place -- the session, the anchor and the arrangement are untouched. That is
     * the difference between a page rebuild and an app restart, which is what the phase forbids.
     */
    private fun syncStageTheme() {
        if (isFinishing || isDestroyed) return
        val theme = runCatching { com.prism.launcher.theme.PrismThemes.stageTheme() }.getOrNull() ?: return
        val key = theme.id + ":" + com.prism.launcher.theme.PrismThemes.revision + ":" +
            com.prism.launcher.PrismSettings.getVrThemeId()
        if (key == stageThemeKey) return
        val first = stageThemeKey.isEmpty()
        stageThemeKey = key
        if (first) return
        applyThemeRoom()
        // Phase 11: the Room's objects are pages too, and they bake their palette when built. A
        // rebuild of the shell is the equivalent of the arc's reopen; the session and anchor stay.
        if (roomShell != null) roomShell?.rebuild() else panels?.reopen()
        android.util.Log.i("PrismVR", "stage theme is now ${theme.name} (${theme.vr?.controls ?: "flat"} controls)")
    }

    /** Phase 9: hands the renderer the theme's environment and lighting. */
    private fun applyThemeRoom() {
        val spec = activeThemeVr()
        runCatching { VrWorld.nativeRoomMood(com.prism.launcher.theme.VrRoomMoods.mood(spec)) }
        // Phase 9's material, resolved here rather than in C++ so a theme edit or a new finish never
        // needs a native rebuild: the finish fills in what the theme left out. A theme with no `vr`
        // block sends zero thickness, which is the renderer's "no slab rim" answer -- the flat slate
        // it had before Phase 9, rather than a card-stock slab the theme never asked for.
        val surface = spec?.material(com.prism.launcher.theme.VR_ROLE_SURFACE)
        if (surface == null) {
            runCatching { VrWorld.nativePanelMaterial(0f, 0.16f, 0.17f, 0.19f) }
            return
        }
        val finish = com.prism.launcher.theme.VrFinishes.of(surface.resolvedFinish)
        val mm = spec?.thickness?.get(com.prism.launcher.theme.VR_ROLE_SURFACE) ?: finish.thicknessMm
        val tint = surface.tint
        val r = if (tint == 0L) 0.16f else ((tint shr 16) and 0xFF).toFloat() / 255f
        val g = if (tint == 0L) 0.17f else ((tint shr 8) and 0xFF).toFloat() / 255f
        val b = if (tint == 0L) 0.19f else (tint and 0xFF).toFloat() / 255f
        runCatching { VrWorld.nativePanelMaterial((mm / 1000f).coerceIn(0f, 0.05f), r, g, b) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Phase 11's widget picker goes through the same host the phone uses; without listening,
        // a placed widget draws once and then never receives an update.
        runCatching { com.prism.launcher.widgets.PrismWidgetHost.startListening(this) }

        // A headset left on a desk drops the panel without this, and a dropped display mid-session
        // looks exactly like a renderer that stopped drawing.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (!libraryLoaded) {
            Toast.makeText(this, "The VR runtime is not in this build.", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val scene = intent.getIntExtra(EXTRA_SCENE, SCENE_ROOM)
        runningScene = scene
        if (!nativeStart(applicationInfo.nativeLibraryDir, this, scene)) {
            // The usual cause is a headset with no OpenXR runtime installed, which is a stated
            // requirement of the format rather than a Prism bug, so it says so and leaves.
            Toast.makeText(this, "No OpenXR runtime on this device.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        android.util.Log.i("PrismVR", "OpenXR session started for scene $scene")

        // Phase 7: the display follows what the room is for. Reading wants 72 Hz and the sharpest
        // centre; the city and games want 90 and can afford to spend the periphery.
        VrWorld.nativeRefreshRate(if (scene == SCENE_CITY) 90f else 72f)
        VrWorld.nativeFoveation(if (scene == SCENE_CITY) 2 else 1)

        // Phase 8: the real room is the default environment. The city is a place, not a room, so
        // passthrough belongs to the room scene only.
        val passthrough = scene != SCENE_CITY &&
            com.prism.launcher.PrismSettings.getVrPassthrough() &&
            VrWorld.nativePassthrough(true)
        android.util.Log.i("PrismVR", if (passthrough) "passthrough on" else "virtual room")

        // Phase 9: the theme's room. Its environment preset is the backdrop and its lighting preset
        // is the key light, both resolved here so the native side owns no preset table. Sent even
        // with passthrough on: a theme that switches the real room off mid-session gets its own room
        // immediately rather than at the next launch.
        com.prism.launcher.theme.ThemeVrSounds.start(this)
        applyThemeRoom()
        // The key the tick compares against, so the opening theme is not treated as a change.
        stageThemeKey = runCatching {
            val theme = com.prism.launcher.theme.PrismThemes.stageTheme()
            theme.id + ":" + com.prism.launcher.theme.PrismThemes.revision + ":" +
                com.prism.launcher.PrismSettings.getVrThemeId()
        }.getOrDefault("")

        // Her world, and Prism's pages in it. Both are handed to the renderer's queue from their own
        // threads: the city library is a 20 MB inflate and twelve chunks of CityGen, and the panels
        // each need a texture name from the loop before they can host a page.
        if (scene == SCENE_CITY) {
            VrWorld.start(applicationContext, AetherMeshPresence.citySeed) {
                android.util.Log.i("PrismVR", "her city is up")
            }
        }
        // Phase 6: one arrangement per room, so the city does not inherit the room's windows.
        panels = VrPanels(this, if (scene == SCENE_CITY) "city" else "room")

        // Phase 11: the Room is the launcher's home in the room scene. It is built from the real
        // launcher pages (pinboard, drawer, halo, hotseat) rather than from a second copy of them.
        // An explicit EXTRA_SLOTS is a caller asking for particular pages, so it keeps the arc.
        val wantsRoom = scene != SCENE_CITY &&
            intent?.hasExtra(EXTRA_SLOTS) != true &&
            com.prism.launcher.PrismSettings.getVrRoomShell()
        if (wantsRoom) {
            roomShell = VrRoomShell(this, panels!!).also { it.open() }
        } else {
            // The pages themselves. Without this the arc is built but never filled: the renderer has
            // no slots to draw, the pointer has nothing to hit, and the stage is a room with a
            // floating keyboard in it. The list is the caller's, or the three defaults, and `open`
            // publishes the array the pointer thread reads before it starts.
            panels!!.open(slotsFromIntent())
        }

        // Phase 4: the controllers operate the pages. Started with the stage and installed where the
        // controller's events land, so a press is a touch unless a stereoscopic display is in front
        // of the user instead.
        pointer = VrPointer(this, panels!!).also { it.start() }
        VrInput.stage = pointer

        // Phase 4's one missing piece and the Writer object of Phase 31: a keyboard panel that appears
        // under a page when one of its fields takes focus, typed on with controllers or with as many
        // fingers as the runtime tracks.
        writer = VrWriter(this, panels!!).also {
            it.start()
            pointer?.writer = it
        }

        // The stereoscopic wireless display takes over the whole frame when a stereo link arrives;
        // until then this handler is dormant. It is what stops a flat receiver opening on a headset.
        VrRemoteScreen.install(panels!!)

        // Phase 6: the windows are remembered. Saved placements are applied as each display comes up,
        // because the renderer only knows a panel once its texture exists.
        panels?.restoreSaved()

        // Prism Writer's bubble, when the Settings switch has turned it on. It is the route into the
        // Writer on a headset that will not let an app change the system keyboard.
        syncBubble()
        bubbleHandler.postDelayed(bubbleWatch, 1000L)

        // Phase 8: the room. A profile that has an anchor asks the runtime for it, and a stage with
        // passthrough and no setup yet asks the user where their desk is -- which is the only way the
        // workspace can come back to the same real place instead of the guardian's origin.
        val asked = intent?.getBooleanExtra(EXTRA_ROOM_SETUP, false) == true
        if (scene != SCENE_CITY && (asked || !com.prism.launcher.PrismSettings.getVrRoomSetupDone())) {
            showRoomSetup()
        }

        // A tool is an extra panel, not a page: it has no slot, and it must not take one away from
        // the stage the user asked for.
        if (intent?.getStringExtra(EXTRA_TOOL) == TOOL_CONTROLLER_MAP) {
            toolPanel = VrToolPanel(
                key = "tool-controller-map",
                widthPx = VrPanels.PANEL_WIDTH,
                heightPx = VrPanels.PANEL_HEIGHT,
                buildView = { context -> com.prism.launcher.stereo.ControllerMapPage(context) },
            ).also { it.start(this, VrPanels.PANEL_DENSITY) }
        }
        watchSession()
    }

    /**
     * The pages to open: an explicit list from [EXTRA_SLOTS], or [VrPanels.DEFAULT_SLOTS]. A slot name
     * that no longer exists is dropped rather than allowed to take the stage down.
     */
    private fun slotsFromIntent(): List<SlotAssignment> {
        val raw = intent?.getStringExtra(EXTRA_SLOTS) ?: return VrPanels.DEFAULT_SLOTS
        val parsed = raw.split(',').filter { it.isNotBlank() }.mapNotNull { entry ->
            runCatching { SlotAssignment.deserialize(entry) }.getOrNull()
        }
        return parsed.ifEmpty { VrPanels.DEFAULT_SLOTS }
    }

    /**
     * Watches for the session ending on the runtime's side — the system menu, a session loss, or
     * `xrBeginSession` failing — and closes the activity so the user lands back where they came from
     * instead of on a black window that never draws again.
     */
    private fun watchSession() {
        watcher = Thread({
            while (!stopping) {
                if (!nativeIsRunning()) {
                    if (!stopping) runOnUiThread { if (!isFinishing) finish() }
                    return@Thread
                }
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "prism-vr-watch").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * A second door into the stage, while one is already open.
     *
     * [VrActivity] is `singleTask`, so the Aether 3D button (the city) and Settings (the room) both
     * arrive here rather than as a new activity. The running session was built for the scene it was
     * started with, and a renderer cannot swap her city for a room mid-frame, so a different scene
     * rebuilds the stage from scratch: the old session is stopped by `onDestroy` and the new intent,
     * now this activity's own, starts the right one.
     */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val scene = intent.getIntExtra(EXTRA_SCENE, SCENE_ROOM)
        android.util.Log.i("PrismVR", "new intent for scene $scene (running $runningScene)")
        if (!isFinishing && !isDestroyed && scene != runningScene) recreate()
    }

    override fun onResume() {
        super.onResume()
        // The same check again, because a singleTask activity that is brought back to the front is
        // not guaranteed an onNewIntent on every path (a cold start of the task skips it). Whatever
        // intent this activity holds is the scene to be in.
        val wanted = intent?.getIntExtra(EXTRA_SCENE, SCENE_ROOM) ?: runningScene
        if (!stopping && !isFinishing && wanted != runningScene) {
            android.util.Log.i("PrismVR", "resume asks for scene $wanted, was $runningScene")
            recreate()
            return
        }
        // The session ends on pause and begins again here, which is the same shape a page takes when
        // the phone's screen goes off and comes back: nothing is torn down, the frame loop just stops
        // being asked for frames.
        if (libraryLoaded && !stopping) nativeSetPaused(false)
    }

    override fun onPause() {
        if (libraryLoaded) nativeSetPaused(true)
        super.onPause()
    }

    /**
     * Phase 11: a widget bind or configure dialog finishes here.
     *
     * `WidgetPlacement` keeps the pending id and cell, so the board is refreshed only after the
     * system has actually bound the provider.
     */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        com.prism.launcher.widgets.WidgetPlacement.onActivityResult(
            this, requestCode, resultCode, data,
        ) { roomShell?.refreshBoard() }
    }

    override fun onDestroy() {
        stopping = true
        watcher?.interrupt()
        VrRemoteScreen.uninstall()
        bubbleHandler.removeCallbacksAndMessages(null)
        bubble?.close()
        bubble = null
        pointer?.bubble = null
        writer?.stop()
        writer = null
        pointer?.stop()
        pointer = null
        VrInput.stage = null
        runCatching { com.prism.launcher.widgets.PrismWidgetHost.stopListening(this) }
        // Phase 6: the arrangement outlives the stage, so it is written before anything is torn down.
        panels?.remember()
        roomShell?.close()
        roomShell = null
        panels?.release()
        panels = null
        toolPanel?.close()
        toolPanel = null
        roomSetup?.close()
        roomSetup = null
        // Joins the loop thread. It returns after at most one frame, or immediately when the session
        // is not running, because the loop checks the stop flag every iteration either way.
        if (libraryLoaded) nativeStop()
        super.onDestroy()
    }

    /**
     * Phase 8's room setup, as a panel over the stage.
     *
     * It is a tool panel, not a page: it has no slot, it must not take one away from the stage, and it
     * closes back to the same arrangement. Done closes it; the anchor is already applied underneath.
     */
    private fun showRoomSetup() {
        if (roomSetup != null) return
        roomSetupPlaced = false
        roomSetup = VrToolPanel(
            key = "tool-room-setup",
            widthPx = 900,
            heightPx = 1100,
            buildView = { context -> VrRoomSetupView(context) { closeRoomSetup() } },
        ).also { it.start(this, VrPanels.PANEL_DENSITY) }
        android.util.Log.i("PrismVR", "room setup open")
    }

    /**
     * Puts the room-setup panel in front of the user, once the renderer has a panel to move.
     *
     * A tool panel has no slot, but without a placement of its own the renderer treats it as one and
     * gives it the next place in the pages' arc -- which both shoves the pages off centre and drops a
     * dialogue off to the side. Its own place is where a dialogue belongs: square in front, a step
     * closer than the pages, at reading height.
     */
    private fun placeRoomSetup() {
        val setup = roomSetup ?: return
        if (roomSetupPlaced || !setup.isOpen) return
        roomSetupPlaced = true
        VrWorld.nativePanelTransform("tool-room-setup", 0f, 1.40f, -1.20f, 0f, true)
        VrWorld.nativePanelSize("tool-room-setup", 0.64f, 0.78f)
    }

    private fun closeRoomSetup() {
        roomSetup?.close()
        roomSetup = null
        // Asked once, not on every launch: a headset with no room understanding would otherwise open
        // a panel that can only say so, every single time.
        com.prism.launcher.PrismSettings.setVrRoomSetupDone(true)
    }

    /**
     * A physical keyboard goes straight into the page the ray is on — Phase 4's own sentence.
     *
     * The soft keyboard cannot follow it: a page is a window on Prism's virtual display, and the IME
     * belongs to a window on the default display. The Writer keyboard object is what Phase 31 adds for
     * that, and until it exists a keyboard that is already paired is the honest answer.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (pointer?.dispatchKeyEvent(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    /** Frames the runtime has composed. The loop logs the same number every two seconds. */
    fun framesSubmitted(): Long = if (libraryLoaded) nativeFramesSubmitted() else 0L
}
