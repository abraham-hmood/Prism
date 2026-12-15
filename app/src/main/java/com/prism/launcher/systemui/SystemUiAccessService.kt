package com.prism.launcher.systemui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.prism.launcher.DrawerPopupActivity
import com.prism.launcher.LauncherActivity
import com.prism.launcher.messaging.SamPopupActivity
import com.prism.launcher.notifications.PrismNotificationListener
import com.prism.launcher.theme.PrismThemes
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Draws Prism's system surfaces and filters hardware volume keys.
 *
 * ## Why an accessibility service
 *
 * Android gives an accessibility service two things a normal app does not have: the ability to
 * draw windows above the status bar and other apps without the ordinary overlay window permission,
 * and the ability to filter key events. Both are required here. The service reads no screen content.
 * Its window-state events are used only for the lock guard: when another package comes forward while
 * Prism is locked, the lock is brought back. The keyboard's own window is exempt so entering a PIN
 * cannot make the guard dismiss the keypad.
 *
 * ## It only draws while a shell is armed
 *
 * The service can be enabled before either shell is armed. Edges, the overlay status strip and
 * volume interception stay dormant until [PrismKiosk.isShellActive] is true, so enabling
 * accessibility for another reason does not create invisible touch strips over the entire phone.
 */
class SystemUiAccessService : AccessibilityService() {

    private var host: SystemUiHost? = null

    /** The last package whose window took focus; see [onAccessibilityEvent]. */
    @Volatile private var topPackage: String = ""
    private var refreshReceiver: BroadcastReceiver? = null
    private var pendingSnapshot: Runnable? = null
    private var lastSnapshotAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = true
        instance = this
        if (host == null) {
            host = SystemUiHost(this).also { it.attach() }
            refreshReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    host?.refreshFromSettings()
                }
            }.also { receiver ->
                val filter = IntentFilter(ACTION_REFRESH)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    registerReceiver(receiver, filter)
                }
            }
        }
        // The service can be switched on while an app is already in front, before any window
        // transition has been seen. Seed that app once the window list has settled.
        if (PrismKiosk.isShellActive(this)) {
            handler.postDelayed({ seedForeground() }, 800L)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val target = event?.packageName?.toString() ?: return
        // Which window is in front, kept for the handheld router. Recorded before the early returns
        // below, because the one case it must get right is the launcher itself: a mapped controller
        // button has to keep working in Prism's own screens rather than being swallowed there.
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) topPackage = target
        if (target == packageName) return
        if (isInputMethodPackage(target)) return
        // System UI is where the keyguard, emergency dialler and shade live. The guard must not
        // fight those: a lock screen that blocks an emergency call is a safety failure, and the
        // system shade is the only route to some of them.
        if (target == "com.android.systemui" || target.startsWith("com.android.emergency")) return

        // The carousel shows the apps this service has watched come forward. Recording happens
        // here rather than from the carousel itself because by the time the user holds Recents
        // the previous app's event is the only evidence of what is open.
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            PrismKiosk.isShellActive(this) &&
            !com.prism.launcher.lock.LockGate.isLocked
        ) {
            RecentAppTracker.record(target)
            scheduleSnapshot(target)
        }

        if (com.prism.launcher.lock.LockGate.isLocked) {
            handler.removeCallbacks(guardRunnable)
            handler.postDelayed(guardRunnable, 120L)
        } else if (com.prism.launcher.lock.PageLockGuard.isLocked) {
            handler.removeCallbacks(pageGuardRunnable)
            handler.postDelayed(pageGuardRunnable, 120L)
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    private val guardRunnable = Runnable {
        if (com.prism.launcher.lock.LockGate.isLocked) {
            com.prism.launcher.lock.LockGate.reassert(this)
        }
    }

    private val pageGuardRunnable = Runnable {
        if (com.prism.launcher.lock.PageLockGuard.isLocked) {
            com.prism.launcher.lock.PageLockGuard.reassert(this)
        }
    }

    private fun isInputMethodPackage(packageName: String): Boolean = runCatching {
        val selected = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        ) ?: return@runCatching false
        ComponentName.unflattenFromString(selected)?.packageName == packageName
    }.getOrDefault(false)

    /**
     * Captures an app a moment after it comes forward, when its first screen has drawn.
     *
     * A screenshot is the only way an ordinary app can show another app's current UI. The delay
     * is deliberate: capturing on the window-state event itself catches the launch transition or
     * a blank surface. Only one capture is pending at a time, so flipping quickly through apps
     * does not leave a queue of screenshots running behind the user.
     */
    private fun scheduleSnapshot(packageName: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        pendingSnapshot?.let { handler.removeCallbacks(it) }
        val runnable = Runnable { captureSnapshot(packageName) }
        pendingSnapshot = runnable
        handler.postDelayed(runnable, 650L)
    }

    /** Refreshes the foreground app immediately before the carousel is shown. */
    fun captureCurrentSnapshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val packageName = activeApplicationPackage() ?: return
        if (packageName == this.packageName) return
        if (isInputMethodPackage(packageName)) return
        if (packageName == "com.android.systemui") return
        captureSnapshot(packageName)
    }

    /**
     * The package of the active application window.
     *
     * This is deliberately narrower than reading the window's content: the package name is all
     * the carousel needs to file a screenshot under the right app. It also tells the difference
     * between Prism's home screen and the app underneath when Recents is held over an app.
     */
    private fun activeApplicationPackage(): String? = runCatching {
        windows.firstOrNull {
            it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION
        }?.root?.packageName?.toString()
    }.getOrNull()

    private fun seedForeground() {
        val packageName = activeApplicationPackage() ?: return
        if (packageName == this.packageName) return
        if (isInputMethodPackage(packageName)) return
        if (packageName == "com.android.systemui") return
        RecentAppTracker.record(packageName)
        scheduleSnapshot(packageName)
    }

    private fun captureSnapshot(packageName: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = SystemClock.uptimeMillis()
        if (now - lastSnapshotAt < 650L) return
        lastSnapshotAt = now
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                java.util.concurrent.Executor { command -> handler.post(command) },
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        val software = runCatching {
                            Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        }.getOrNull()
                        runCatching { buffer.close() }
                        if (software == null) return
                        val scaled = scaleSnapshot(software)
                        if (scaled !== software) software.recycle()
                        RecentSnapshots.put(packageName, scaled)
                    }

                    override fun onFailure(errorCode: Int) = Unit
                },
            )
        }
    }

    private fun scaleSnapshot(source: Bitmap): Bitmap {
        val targetWidth = 540
        if (source.width <= targetWidth) return source
        val targetHeight = (source.height.toLong() * targetWidth / source.width)
            .toInt()
            .coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        host?.refreshFromSettings()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // The handheld mapping gets first refusal. It answers false unless the server is running and
        // the key is one it actually delivered, so a console that has never turned the feature on
        // sees no change at all.
        val inPrism = topPackage.isEmpty() || topPackage == packageName
        if (com.prism.launcher.handheld.HandheldInputRouter.handle(event, inPrism)) return true

        val active = host ?: return super.onKeyEvent(event)
        if (event.keyCode == KeyEvent.KEYCODE_BACK && active.isOverlayOpen()) {
            if (event.action == KeyEvent.ACTION_DOWN) active.closeOverlays()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (!PrismKiosk.isShellActive(this)) return super.onKeyEvent(event)
            val audio = getSystemService(AudioManager::class.java)
            if (audio?.mode == AudioManager.MODE_IN_CALL || audio?.mode == AudioManager.MODE_IN_COMMUNICATION) {
                return super.onKeyEvent(event)
            }
            if (event.action == KeyEvent.ACTION_DOWN) {
                active.adjustVolume(event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            }
            return true
        }
        return super.onKeyEvent(event)
    }

    override fun onDestroy() {
        handler.removeCallbacks(guardRunnable)
        handler.removeCallbacks(pageGuardRunnable)
        pendingSnapshot?.let { handler.removeCallbacks(it) }
        pendingSnapshot = null
        RecentSnapshots.clear()
        RecentAppTracker.clear()
        connected = false
        refreshReceiver?.let { runCatching { unregisterReceiver(it) } }
        refreshReceiver = null
        host?.detach()
        host = null
        instance = null
        // If the service is turned off or the app is updated while the overlay shell is armed, do
        // not leave the global immersive status policy hiding the real bar with no Prism strip.
        if (PrismKiosk.isOverlayEnabled(this)) {
            PrismKiosk.disableOverlay(this)
        } else {
            PrismKiosk.restoreOverlayPolicy(this)
        }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_REFRESH = "com.prism.launcher.systemui.REFRESH"

        @Volatile private var instance: SystemUiAccessService? = null

        @Volatile var connected: Boolean = false
            private set

        /**
         * Runs one of the system's global actions, if the service is on.
         *
         * The stereoscopic controller needs BACK, HOME, RECENTS and the panels from a socket thread,
         * and this is the only door to them: an accessibility service is what a lock screen and a
         * notification shade accept as a legitimate actor, and Prism already holds one.
         */
        fun globalAction(action: Int): Boolean =
            runCatching { instance?.performGlobalAction(action) }.getOrNull() ?: false

        /**
         * Injects a swipe or a tap across the screen, in fractions of its width and height.
         *
         * [durationMs] is what makes a tap a tap and a drag a drag; a 60 ms line across two hundredths
         * of the screen is a press, and the same line over 160 ms is a scroll.
         */
        fun gesture(x0: Float, y0: Float, x1: Float, y1: Float, durationMs: Long): Boolean {
            val service = instance ?: return false
            val metrics = service.resources.displayMetrics
            val width = metrics.widthPixels.toFloat()
            val height = metrics.heightPixels.toFloat()
            val path = android.graphics.Path().apply {
                moveTo(x0.coerceIn(0f, 1f) * width, y0.coerceIn(0f, 1f) * height)
                lineTo(x1.coerceIn(0f, 1f) * width, y1.coerceIn(0f, 1f) * height)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(20L))
            val description = GestureDescription.Builder().addStroke(stroke).build()
            return runCatching { service.dispatchGesture(description, null, null) }.getOrDefault(false)
        }

        fun isEnabled(context: Context): Boolean {
            val flat = runCatching {
                Settings.Secure.getString(context.contentResolver, "enabled_accessibility_services")
            }.getOrNull() ?: return false
            val mine = ComponentName(context, SystemUiAccessService::class.java)
            return flat.split(":").any { entry ->
                val parsed = ComponentName.unflattenFromString(entry)
                parsed != null && parsed.packageName == mine.packageName &&
                    parsed.className == mine.className
            }
        }

        fun requestAccess(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        /** Called after a theme, wallpaper or kiosk-state change. */
        fun refresh(context: Context) {
            instance?.host?.let { host ->
                host.refreshFromSettings()
                // Refreshing can re-add the strip while a panel is settling. Keep the shell closed
                // until the user actually swipes or taps the strip.
                host.closePanels()
            }
            runCatching {
                context.sendBroadcast(Intent(ACTION_REFRESH).setPackage(context.packageName))
            }
        }

        fun closePanels(context: Context) {
            instance?.host?.closePanels()
        }
    }
}

private enum class PanelKind { SHADE, QUICK }

/**
 * Owns the windows. Everything here runs on the accessibility service's main thread; the theme
 * observer and notification listeners post to it before touching a View.
 */
private class SystemUiHost(private val service: SystemUiAccessService) {

    private val windowManager =
        service.getSystemService(WindowManager::class.java)
            ?: error("WindowManager is unavailable")
    private val handler = Handler(Looper.getMainLooper())
    private var style = SystemUiStyle.resolve(service)

    private var topEdge: EdgeSwipeView? = null
    private var bottomEdge: EdgeSwipeView? = null
    private var statusStrip: ShellStatusView? = null
    private var navBar: NavBarView? = null
    private var panel: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelKind: PanelKind? = null
    private var panelEdge: String? = null
    private var panelOpen = false
    private var recents: RecentsCarouselView? = null
    private var volume: VolumeHudView? = null
    private var volumeParams: WindowManager.LayoutParams? = null
    private var hideVolume: Runnable? = null

    private val unregisterTheme = PrismThemes.observe { handler.post { refreshTheme() } }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_WALLPAPER_CHANGED -> {
                    WallpaperPaletteStore.invalidate()
                    refreshTheme()
                }
                PrismKiosk.ACTION_STATE_CHANGED -> {
                    if (!PrismKiosk.isShellActive(service)) removeVolume()
                    closePanels()
                    refreshEdges()
                }
            }
        }
    }

    fun attach() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_WALLPAPER_CHANGED)
            addAction(PrismKiosk.ACTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            service.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            service.registerReceiver(receiver, filter)
        }
        refreshEdges()
    }

    fun detach() {
        unregisterTheme()
        runCatching { service.unregisterReceiver(receiver) }
        closeRecents()
        closePanels()
        removeVolume()
        topEdge?.let { runCatching { windowManager.removeView(it) } }
        bottomEdge?.let { runCatching { windowManager.removeView(it) } }
        statusStrip?.let { runCatching { windowManager.removeView(it) } }
        navBar?.let { runCatching { windowManager.removeView(it) } }
        topEdge = null
        bottomEdge = null
        statusStrip = null
        navBar = null
    }

    fun refreshFromSettings() {
        WallpaperPaletteStore.invalidate()
        refreshTheme()
    }

    fun isPanelOpen(): Boolean = panelOpen

    /** True while anything this host draws should consume Back. */
    fun isOverlayOpen(): Boolean = panel != null || recents != null

    fun closeOverlays() {
        closeRecents()
        closePanels()
    }

    private fun refreshTheme() {
        style = SystemUiStyle.resolve(service)
        closeOverlays()
        removeVolume()
        refreshEdges()
    }

    private fun refreshEdges() {
        closeRecents()
        topEdge?.let { runCatching { windowManager.removeView(it) } }
        bottomEdge?.let { runCatching { windowManager.removeView(it) } }
        statusStrip?.let { runCatching { windowManager.removeView(it) } }
        navBar?.let { runCatching { windowManager.removeView(it) } }
        topEdge = null
        bottomEdge = null
        statusStrip = null
        navBar = null
        if (!PrismKiosk.isShellActive(service)) return

        if (PrismKiosk.isOverlayEnabled(service)) {
            // policy_control immersive.status removes the real bar from the layout on arm. The
            // strip still covers the same region and consumes the top gesture for Prism's panel.
            addStatusStrip()
            when {
                style.spec.shadeEdge == "bottom" -> addEdge("bottom", PanelKind.SHADE)
                style.spec.quickEdge == "bottom" -> addEdge("bottom", PanelKind.QUICK)
            }
            addNavBar()
            return
        }

        if (style.spec.shadeEdge != "none") addEdge(style.spec.shadeEdge, PanelKind.SHADE)
        if (style.spec.quickEdge != "none" && style.spec.quickEdge != style.spec.shadeEdge) {
            addEdge(style.spec.quickEdge, PanelKind.QUICK)
        }
        // Kiosk hides Android's own bars, so the themed bar is the only way back, home or into
        // the overview from a full-screen app.
        addNavBar()
    }

    private fun addNavBar() {
        val view = NavBarView(service).apply {
            style = this@SystemUiHost.style
            onBack = {
                if (isOverlayOpen()) closeOverlays()
                else service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            onHome = {
                closeOverlays()
                if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) launchPrismHome()
            }
            onHomeLongPress = {
                closeOverlays()
                openSamPopup()
            }
            onHomeDoubleTap = {
                closeOverlays()
                openDrawerPopup()
            }
            onRecents = {
                closeOverlays()
                // Lock-task kiosks disable the system overview. Falling back to the drawer keeps
                // the button useful instead of silently doing nothing.
                if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) {
                    openPrismDrawer()
                }
            }
            onRecentsLongPress = {
                closeOverlays()
                openRecentsCarousel()
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            shellNavBarHeight(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            title = "Prism navigation bar"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        runCatching {
            windowManager.addView(view, params)
            navBar = view
        }
    }

    private fun launchPrismHome() {
        val home = Intent(service, LauncherActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { service.startActivity(home) }
    }

    private fun openPrismDrawer() {
        val drawer = Intent(service, LauncherActivity::class.java)
            .setAction(LauncherActivity.ACTION_SHOW_APPS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { service.startActivity(drawer) }
    }

    /**
     * The card carousel. It is an accessibility overlay rather than the system overview so it
     * works in kiosk mode, where the system overview is disabled by lock task.
     */
    private fun openRecentsCarousel() {
        closeRecents()
        service.captureCurrentSnapshot()
        val view = RecentsCarouselView(service, style) { closeRecents() }
        view.onOpen = { app ->
            closeRecents()
            openRecent(app)
        }
        view.onRequestUsageAccess = {
            // The settings screen would otherwise sit underneath this accessibility overlay.
            closeRecents()
            RecentUsage.requestAccess(service)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "Prism recent apps"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        runCatching {
            windowManager.addView(view, params)
            recents = view
        }
        // Give the screenshot of the foreground app a moment to land before reading the cards.
        // The view shows its reading state until then, rather than drawing a stale preview first.
        handler.postDelayed({
            if (recents === view) loadRecentApps(view)
        }, 250L)
    }

    private fun loadRecentApps(view: RecentsCarouselView) {
        Thread {
            if (recents !== view) return@Thread
            val apps = RecentApps.load(service)
            val usageAllowed = RecentUsage.hasAccess(service)
            handler.post {
                if (recents === view) view.setApps(apps, usageAllowed)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun closeRecents() {
        recents?.let { runCatching { windowManager.removeView(it) } }
        recents = null
    }

    private fun openRecent(app: RecentApp) {
        val manager = service.getSystemService(ActivityManager::class.java)
        val moved = app.taskId?.let { id ->
            manager != null && runCatching { manager.moveTaskToFront(id, 0) }.isSuccess
        } ?: false
        if (moved) return
        val intent = service.packageManager.getLaunchIntentForPackage(app.packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        runCatching { service.startActivity(intent) }
    }

    private fun openSamPopup() {
        val intent = Intent(service, SamPopupActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        openFloating(intent, "Sam")
    }

    private fun openDrawerPopup() {
        val intent = Intent(service, DrawerPopupActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        openFloating(intent, "the app drawer")
    }

    /**
     * Both popups are ordinary floating Activities with their own empty task affinity. That is
     * what keeps the app underneath visible: a freeform launch could fall back to the launcher's
     * task, which made these gestures look like a Home press.
     */
    private fun openFloating(intent: Intent, label: String) {
        runCatching { service.startActivity(intent) }.onFailure {
            Toast.makeText(
                service,
                "Could not open $label over the current app.",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /** The surface configured on the top edge, or null when the theme uses only the bottom. */
    private fun overlayTopKind(): PanelKind? = when {
        style.spec.shadeEdge == "top" -> PanelKind.SHADE
        style.spec.quickEdge == "top" -> PanelKind.QUICK
        else -> null
    }

    private fun addStatusStrip() {
        val kind = overlayTopKind()
        val view = ShellStatusView(service).apply {
            style = this@SystemUiHost.style
            onStart = { kind?.let { beginPanel(it, "top") } }
            onDrag = { dy -> if (kind != null) dragPanel(dy) }
            onEnd = { dy, velocity -> if (kind != null) endPanel(dy, velocity) }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            statusBarHeight(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP
            title = "Prism overlay status"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        runCatching {
            windowManager.addView(view, params)
            statusStrip = view
        }
    }

    private fun addEdge(edge: String, kind: PanelKind) {
        val view = EdgeSwipeView(service).apply {
            style = this@SystemUiHost.style
            this.edge = edge
            onStart = { beginPanel(kind, edge) }
            onDrag = { dy -> dragPanel(dy) }
            onEnd = { dy, velocity -> endPanel(dy, velocity) }
        }
        val params = WindowManager.LayoutParams(
            // A 200dp centred handle, not the whole bottom edge. The strip used to consume every
            // touch along the edge while somebody was typing near it; this keeps the deliberate
            // edge gesture while leaving the rest of the screen alone. The status strip remains
            // full width because it is replacing the real status bar.
            dp(service, 200f),
            dp(service, 22f),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = (if (edge == "top") Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
            if (edge == "bottom") y = shellNavBarHeight() + dp(service, 4f)
            title = "Prism system edge"
        }
        runCatching {
            windowManager.addView(view, params)
            if (edge == "top") topEdge = view else bottomEdge = view
        }
    }

    private fun beginPanel(kind: PanelKind, edge: String) {
        if (panel != null) return
        val view: View = when (kind) {
            PanelKind.SHADE -> NotificationShadeView(service).apply {
                style = this@SystemUiHost.style
                onClose = { closePanels() }
                onOpenApp = { packageName -> openApp(packageName) }
            }
            PanelKind.QUICK -> QuickSettingsView(service).apply {
                style = this@SystemUiHost.style
                onClose = { closePanels() }
            }
        }
        val params = panelWindowParams(touchable = false)
        runCatching {
            windowManager.addView(view, params)
            view.translationY = if (edge == "top") -screenHeight().toFloat() else screenHeight().toFloat()
            panel = view
            panelParams = params
            panelKind = kind
            panelEdge = edge
            panelOpen = false
        }
    }

    private fun dragPanel(dy: Float) {
        val view = panel ?: return
        val height = screenHeight().toFloat().coerceAtLeast(1f)
        val travel = abs(dy).coerceIn(0f, height)
        view.translationY = if (panelEdge == "top") {
            -height + travel
        } else {
            height - travel
        }
    }

    private fun endPanel(dy: Float, velocity: Float) {
        val view = panel
        if (view == null) {
            panelKind = null
            panelEdge = null
            return
        }
        val height = screenHeight().toFloat().coerceAtLeast(1f)
        val open = abs(dy) > height * 0.16f || abs(velocity) > 850f
        if (!open) {
            closePanels()
            return
        }
        settleOpen(view)
    }

    private fun settleOpen(view: View) {
        view.animate()
            .translationY(0f)
            .setDuration(190L)
            .withEndAction {
                val params = panelParams
                if (params != null && panel === view) {
                    params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    runCatching { windowManager.updateViewLayout(view, params) }
                    panelOpen = true
                }
            }
            .start()
    }

    fun closePanels() {
        val view = panel ?: return
        val offscreen = if (panelEdge == "top") -screenHeight().toFloat() else screenHeight().toFloat()
        panel = null
        panelParams = null
        panelKind = null
        panelEdge = null
        panelOpen = false
        view.animate()
            .translationY(offscreen)
            .setDuration(150L)
            .withEndAction { runCatching { windowManager.removeView(view) } }
            .start()
    }

    fun adjustVolume(up: Boolean) {
        if (!PrismKiosk.isShellActive(service)) return
        val audio = service.getSystemService(AudioManager::class.java) ?: return
        val direction = if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0) }
        showVolume()
    }

    private fun showVolume() {
        val audio = service.getSystemService(AudioManager::class.java) ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        val fraction = current.toFloat() / max
        val existing = volume
        if (existing == null) {
            val view = VolumeHudView(service).apply {
                style = this@SystemUiHost.style
                progress = fraction
                levelText = (fraction * 100).roundToInt().toString() + "%"
                onProgressChanged = { value -> setVolume(value) }
                setOnTouchListener { _, event ->
                    if (event.action == android.view.MotionEvent.ACTION_DOWN) cancelVolumeHide()
                    false
                }
            }
            val params = volumeWindowParams()
            runCatching {
                windowManager.addView(view, params)
                volume = view
                volumeParams = params
            }
        } else {
            existing.style = style
            existing.progress = fraction
            existing.levelText = (fraction * 100).roundToInt().toString() + "%"
            volumeParams?.let { params ->
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                runCatching { windowManager.updateViewLayout(existing, params) }
            }
            existing.animate().alpha(1f).setDuration(90L).start()
        }
        cancelVolumeHide()
        hideVolume = Runnable { hideVolumeWindow() }.also { handler.postDelayed(it, 1900L) }
    }

    private fun setVolume(fraction: Float) {
        val audio = service.getSystemService(AudioManager::class.java) ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = (fraction.coerceIn(0f, 1f) * max).roundToInt().coerceIn(0, max)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
        showVolume()
    }

    private fun volumeWindowParams(): WindowManager.LayoutParams {
        val sideStart = style.spec.volumeSide != "end"
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = (if (sideStart) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
            x = dp(service, 12f)
            title = "Prism volume"
        }
    }

    private fun hideVolumeWindow() {
        val view = volume ?: return
        view.animate().alpha(0f).setDuration(180L).withEndAction {
            removeVolume()
        }.start()
    }

    private fun cancelVolumeHide() {
        hideVolume?.let { handler.removeCallbacks(it) }
        hideVolume = null
    }

    private fun removeVolume() {
        cancelVolumeHide()
        volume?.let { runCatching { windowManager.removeView(it) } }
        volume = null
        volumeParams = null
    }

    private fun panelWindowParams(touchable: Boolean): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "Prism system panel"
        }

    private fun openApp(packageName: String) {
        closePanels()
        val launch = service.packageManager.getLaunchIntentForPackage(packageName)
        if (launch != null) {
            service.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            val info = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:" + packageName),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { service.startActivity(info) }
        }
    }

    private fun screenHeight(): Int = service.resources.displayMetrics.heightPixels

    private fun navigationBarHeight(): Int {
        val res = service.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (res > 0) service.resources.getDimensionPixelSize(res) else dp(service, 24f)
    }

    /**
     * The themed bar is taller than a gesture pill and never shorter than a three-button bar, so
     * the glyphs stay legible and the real system bar is fully covered.
     */
    private fun shellNavBarHeight(): Int = maxOf(navigationBarHeight(), dp(service, 48f)) + dp(service, 4f)

    /**
     * The real status bar's height, including the cutout. The overlay must cover every pixel of
     * the system bar or the real icons peek out at the top; the extra few dp also give the touch
     * target a little slack above the system gesture threshold.
     */
    private fun statusBarHeight(): Int {
        val res = service.resources.getIdentifier("status_bar_height", "dimen", "android")
        val resourceHeight = if (res > 0) service.resources.getDimensionPixelSize(res) else dp(service, 24f)
        val insetHeight = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
                ).top
            }.getOrDefault(0)
        } else {
            0
        }
        return maxOf(resourceHeight, insetHeight) + dp(service, 4f)
    }
}
