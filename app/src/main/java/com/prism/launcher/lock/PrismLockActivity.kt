package com.prism.launcher.lock

import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings
import com.prism.launcher.nora.IosUi
import com.prism.launcher.wallpaper.LockWidget
import com.prism.launcher.wallpaper.LockWidgetLayerView
import com.prism.launcher.wallpaper.LockWidgetRenderer

/**
 * Prism's lock screen.
 *
 * ## What Android actually allows
 *
 * **No app can replace the keyguard.** There is no API for it and there has not been since Android
 * 5. What an app can do is show a full-screen activity over the keyguard (`showWhenLocked`) and be
 * the first thing seen when the screen comes on. That makes this *a* lock screen, and it is *the*
 * lock screen only if the user sets the system lock to None or Swipe -- otherwise they unlock twice.
 * The setup screen says so plainly rather than implying a guarantee the platform will not give.
 *
 * ## Why a FragmentActivity
 *
 * `androidx.biometric.BiometricPrompt` needs one. It is worth it: the androidx prompt handles the
 * fingerprint, face and device-credential paths across every API level Prism supports, where the
 * platform prompt is API 28+ and the pre-28 fingerprint API is separate again.
 *
 * ## Duress
 *
 * A duress credential unlocks. It looks, sounds and takes exactly as long as a normal unlock -- see
 * [LockStore] and [DuressResponder] for why every part of that sentence is load-bearing. The only
 * difference is what is behind it.
 */
class PrismLockActivity : FragmentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var entryArea: LinearLayout
    private lateinit var hintLine: TextView
    private var widgetLayer: LockWidgetLayerView? = null
    private var clockLayer: LockWidgetLayerView? = null
    private var wallpaperStamp: Int? = null
    private var wallpaperView: ImageView? = null
    private var xosView: XosLockScreenView? = null

    private var pattern: PatternView? = null
    private var passwordField: EditText? = null
    private var pinEntry: StringBuilder = StringBuilder()
    private var pinDots: TextView? = null

    private var attempts = 0
    private var medicalExpanded = false
    private var unlocked = false

    private val ticker = object : Runnable {
        override fun run() {
            renderClock()
            root.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        showOverKeyguard()

        if (!LockStore.isConfigured()) {
            // Nothing to ask for. Failing open is the only safe default: a lock with no credential
            // that refused to dismiss would brick the launcher.
            //
            // markDismissed matters as much as finish() -- without it the gate goes on believing
            // the lock is on screen and never shows it again, which is a silent, permanent failure.
            LockGate.markDismissed()
            finish()
            return
        }

        root = FrameLayout(this)
        // THE LOCK SCREEN WEARS THE THEME TOO. It used to be black and white regardless, which
        // meant the one screen a user sees before every unlock was the one screen their theme never
        // reached. The wallpaper and scrim stay -- a photograph is what a lock screen is for -- but
        // the fallback, the clock and every control come from the active theme's palette.
        root.setBackgroundColor(themePalette().background.toInt())
        setContentView(root)
        // The editor previews the lock at exactly this size; widget frames are fractions of it.
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            com.prism.launcher.wallpaper.LockWidgetStore.saveLockSize(this, view.width, view.height)
        }

        val wallpaper = addWallpaper()
        if (isXosTheme()) {
            // xOS owns its whole hierarchy, including the clock page and the passcode page. The
            // generic scrim/widgets/content would sit behind it and fight its status bar, so the
            // two layouts are alternatives rather than layers.
            addXosLockScreen(wallpaper)
        } else {
            addScrim()
            // iOS's order: the clock, the subject in front of it, then the date, every other
            // widget and the controls in front of the subject.
            addLockWidgets(onlyClock = true)
            addLockWidgets(onlyClock = false)
            addDepthEffect(wallpaper)
            addContent()
        }
        addMedicalCard()

        offerBiometric()
        renderClock()
    }

    override fun onResume() {
        super.onResume()
        // Tells LockGate the launch actually landed. Without this, a blocked launch is
        // indistinguishable from a visible lock and the retry never fires.
        LockGate.markShown(this)
        // A NEW WALLPAPER NEEDS A NEW LOCK SCREEN. A lock that is never unlocked is reused on the
        // next wake, so without this it kept showing the old photo -- and the old depth cutout --
        // after the wallpaper changed underneath it.
        if (wallpaperStamp != null && wallpaperStamp != lockWallpaperStamp()) {
            recreate()
            return
        }
        // The editor saves from another activity. A lock screen that was already built must pick
        // up the new layout rather than showing the one it loaded when it was created.
        widgetLayer?.refresh()
        clockLayer?.refresh()
        xosView?.refreshWidgets()
        root.post(ticker)
    }

    override fun onDestroy() {
        // If the activity goes away without an unlock (the user pressed Home, the system killed
        // it, an overlay took over), clear the flag so the next resume can show the lock again.
        if (!unlocked) LockGate.markDismissed()
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        root.removeCallbacks(ticker)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Immersive mode is not sticky across dialogs. The biometric prompt, a permission sheet
        // or the notification shade can bring the bars back, so re-hide them when focus returns.
        if (hasFocus && xosView != null) hideSystemBars()
    }

    /**
     * Back does nothing.
     *
     * A lock screen that can be dismissed with the back gesture is not a lock screen. Home is
     * handled elsewhere -- Prism is the launcher, so [LockGate] re-shows this when the launcher
     * comes forward while still locked.
     */
    @Deprecated("Back is intentionally inert on a lock screen")
    override fun onBackPressed() {
        // Deliberately empty.
    }

    private fun showOverKeyguard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Edge to edge: a lock screen with a status bar showing the wallpaper cropped under it
        // looks like a dialog rather than the screen itself.
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    // ── Background ─────────────────────────────────────────────────────────

    /**
     * The user's own lock-screen wallpaper.
     *
     * Asked of `WallpaperManager` with `FLAG_LOCK`, which is the picture the system lock screen
     * would show. It returns null when no separate lock wallpaper is set, in which case the home
     * wallpaper is the right answer -- that is exactly what the system does too.
     *
     * Wrapped in runCatching because reading the wallpaper is a permission-guarded operation that
     * has tightened repeatedly across releases, and a lock screen that crashes on a SecurityException
     * would lock the user out of their phone. A plain dark gradient is a fine fallback.
     */
    /** Which lock wallpaper is set: changes every time a wallpaper is applied. */
    private fun lockWallpaperStamp(): Int {
        val system = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                WallpaperManager.getInstance(this).getWallpaperId(WallpaperManager.FLAG_LOCK)
            } else {
                0
            }
        }.getOrDefault(0)
        // The revision is what changes on a headset, where there is no system wallpaper id.
        return system * 31 + com.prism.launcher.wallpaper.PrismWallpaper.revision
    }

    private fun addWallpaper(): Bitmap? {
        wallpaperStamp = lockWallpaperStamp()
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        wallpaperView = image
        root.addView(image, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val stored = com.prism.launcher.wallpaper.PrismWallpaper.current(
            this,
            com.prism.launcher.wallpaper.PrismWallpaper.LOCK,
        )
        val bitmap = stored ?: runCatching {
            val manager = WallpaperManager.getInstance(this)
            val lock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                manager.getWallpaperFile(WallpaperManager.FLAG_LOCK)
            } else null

            var decoded: Bitmap? = if (lock != null) {
                lock.use { descriptor ->
                    BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor)
                }
            } else null
            if (decoded == null) decoded = manager.drawable?.let { drawableToBitmap(it) }
            if (decoded?.config == Bitmap.Config.HARDWARE) {
                decoded = decoded?.copy(Bitmap.Config.ARGB_8888, false)
            }
            decoded
        }.getOrElse {
            PrismLogger.logInfo("PrismLock", "Wallpaper unavailable (${it.javaClass.simpleName})")
            null
        }

        if (bitmap != null) {
            image.setImageBitmap(bitmap)
        } else {
            val palette = themePalette()
            image.setImageDrawable(GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(palette.surface.toInt(), palette.background.toInt())
            ))
        }
        return bitmap
    }

    /**
     * Whether the active theme is xOS.
     *
     * The built-in carries id "xos", but a user copy keeps that look while getting a generated id
     * (`user-…`). Its name is what still says xOS, so both are accepted. This is the user's active
     * custom theme, not a special case for one install: any copy of xOS should behave the same way.
     */
    private fun isXosTheme(): Boolean {
        val theme = runCatching { com.prism.launcher.theme.PrismThemes.active() }.getOrNull() ?: return false
        return theme.id.equals("xos", ignoreCase = true) || theme.name.equals("xOS", ignoreCase = true)
    }

    /**
     * The xOS lock screen: a clock page that reveals its passcode page on a swipe up.
     *
     * The wallpaper stays owned by the activity so the passcode page can blur the same ImageView
     * rather than taking a second copy of a 4K photo. The view owns the depth overlay, because the
     * clock it has to cover is its own, and owns the passcode because the transition between the
     * two pages is a gesture on that view.
     */
    private fun addXosLockScreen(wallpaper: Bitmap?) {
        val image = wallpaperView ?: return
        val view = XosLockScreenView(this, wallpaper, image)
        view.onSecret = { secret -> submit(secret) }
        xosView = view
        root.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        hideSystemBars()
    }

    /** The reference has no Android status or navigation bar: its own chrome replaces both. */
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                )
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
        return bitmap
    }

    /**
     * The wallpaper's subject, in front of the clock.
     *
     * The switch in Settings → Other → Lock screen is the source of truth. The theme's
     * `lockScreenDepth` flag used to gate this, which meant a custom theme silently lost the effect;
     * the switch defaults on and applies to every theme. The heavy work (segmentation plus depth)
     * happens in [LockDepthEffect] on a daemon thread and is cached per wallpaper, so a 4K photo
     * cannot delay the keypad. The view itself is transparent until the matte is ready.
     *
     * Placement matters as much as the mask: the layer is added after the lock widgets and before
     * [addContent], so it can cover the clock but the PIN pad is always above it. It is not
     * clickable, so even a subject that reaches the bottom cannot steal a touch.
     */
    private fun addDepthEffect(wallpaper: Bitmap?) {
        if (wallpaper == null) return
        if (!PrismSettings.getLockDepthEffect()) return
        val overlay = runCatching { LockDepthEffect.attach(this, wallpaper) }.getOrNull() ?: return
        // Every widget: the objects pass in front of any of them, and keep out of a widget they
        // would swallow.
        overlay.targets = { clockLayer?.depthTargets().orEmpty() + widgetLayer?.depthTargets().orEmpty() }
        root.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
    }

    /**
     * The active theme's palette for this screen.
     *
     * Resolved per call rather than cached: a lock screen is recreated on every wake, and the theme
     * can change between two of them.
     */
    private fun themePalette() = com.prism.launcher.theme.PrismThemes.modeFor(isDarkTheme()).palette

    private fun isDarkTheme(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** A palette colour with its alpha replaced, for scrims and glass. */
    private fun withAlpha(color: Long, alpha: Int): Int =
        (alpha shl 24) or (color.toInt() and 0x00FFFFFF)

    private fun android.graphics.Bitmap.toDrawable(resources: android.content.res.Resources): Drawable =
        android.graphics.drawable.BitmapDrawable(resources, this)

    /**
     * A scrim, so the clock stays readable over a bright photograph.
     *
     * Tinted with the theme's background rather than pure black, so a light theme's lock screen
     * reads as light instead of as a dark screen with dark text on it.
     */
    private fun addScrim() {
        val scrimColor = themePalette().background
        root.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    withAlpha(scrimColor, 0x99),
                    withAlpha(scrimColor, 0x44),
                    withAlpha(scrimColor, 0xCC),
                )
            )
        }, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    /**
     * The editable lock-screen widget layer. It sits above the wallpaper and scrim and below the
     * unlock controls, so a widget can never steal a touch from the PIN pad even when its frame
     * overlaps it. The built-in clock and date are widgets too -- that is what makes them
     * selectable, resizable and part of the saved layout rather than hard-coded views.
     */
    private fun addLockWidgets(onlyClock: Boolean) {
        val layer = LockWidgetLayerView(this)
        if (onlyClock) {
            layer.includeTypes = setOf(LockWidget.CLOCK)
            clockLayer = layer
        } else {
            layer.excludeTypes = setOf(LockWidget.CLOCK)
            widgetLayer = layer
        }
        root.addView(layer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
    }

    // ── Content ────────────────────────────────────────────────────────────

    private fun addContent() {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = IosUi.dp(this@PrismLockActivity, 24f)
            setPadding(pad, IosUi.dp(this@PrismLockActivity, 72f), pad, pad)
        }

        column.addView(View(this), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        hintLine = TextView(this).apply {
            textSize = 14f
            setTextColor(themePalette().muted.toInt())
            gravity = Gravity.CENTER
            text = when (LockStore.mechanism()) {
                LockStore.Mechanism.PIN -> "Enter your PIN"
                LockStore.Mechanism.PASSWORD -> "Enter your password"
                LockStore.Mechanism.PATTERN -> "Draw your pattern"
                null -> ""
            }
        }
        column.addView(hintLine, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = IosUi.dp(this@PrismLockActivity, 12f) })

        entryArea = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(entryArea, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        buildEntry()

        root.addView(column, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

    }

    private fun buildEntry() {
        entryArea.removeAllViews()
        when (LockStore.mechanism()) {
            LockStore.Mechanism.PATTERN -> buildPattern()
            LockStore.Mechanism.PASSWORD -> buildPassword()
            else -> buildPin()
        }
    }

    private fun buildPattern() {
        val view = PatternView(this)
        pattern = view
        view.onPattern = { drawn -> submit(drawn) }
        entryArea.addView(view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, IosUi.dp(this, 300f)
        ))
    }

    private fun buildPassword() {
        val palette = themePalette()
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(palette.text.toInt())
            setHintTextColor(palette.muted.toInt())
            hint = "Password"
            background = GradientDrawable().apply {
                setColor(withAlpha(palette.card, 0xAA))
                cornerRadius = IosUi.dp(this@PrismLockActivity, 12f).toFloat()
                setStroke(1, palette.divider.toInt())
            }
            val pad = IosUi.dp(this@PrismLockActivity, 14f)
            setPadding(pad, pad, pad, pad)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> submit(text.toString()); true }
        }
        passwordField = field
        entryArea.addView(field, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        entryArea.addView(IosUi.filledButton(this, "Unlock").apply {
            setOnClickListener { submit(field.text.toString()) }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = IosUi.dp(this@PrismLockActivity, 12f) })
    }

    /** A keypad, because a PIN typed on the full keyboard is a password with extra steps. */
    private fun buildPin() {
        pinEntry = StringBuilder()

        pinDots = TextView(this).apply {
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(themePalette().text.toInt())
            letterSpacing = 0.4f
        }
        entryArea.addView(pinDots, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, IosUi.dp(this, 48f)
        ))

        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "⌫")
        var row: LinearLayout? = null
        keys.forEachIndexed { index, key ->
            if (index % 3 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                entryArea.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ))
            }
            row?.addView(keyButton(key), LinearLayout.LayoutParams(
                0, IosUi.dp(this, 68f), 1f
            ))
        }
    }

    private fun keyButton(key: String): View = TextView(this).apply {
        text = key
        textSize = if (key == "⌫") 22f else 26f
        gravity = Gravity.CENTER
        val palette = themePalette()
        setTextColor(palette.text.toInt())
        if (key.isNotBlank()) {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(withAlpha(palette.text, 0x2E))
            }
            setOnClickListener { onKey(key) }
        }
    }

    private fun onKey(key: String) {
        when {
            key == "⌫" -> if (pinEntry.isNotEmpty()) pinEntry.deleteCharAt(pinEntry.length - 1)
            else -> pinEntry.append(key)
        }
        pinDots?.text = "•".repeat(pinEntry.length)

        // Submitted at the stored length, not when the code happens to be right.
        //
        // THIS WAS A BUG WORTH NAMING: checking `verify() != WRONG` before submitting meant a
        // WRONG PIN never submitted at all. The pad simply accumulated digits and never said no,
        // which reads as a frozen screen. Length is the only honest trigger, and LockStore forces
        // the duress PIN to share it so both submit identically.
        val expected = LockStore.credentialLength().coerceAtLeast(MIN_PIN_LENGTH)
        if (pinEntry.length >= expected) submit(pinEntry.toString())
    }

    // ── Unlocking ──────────────────────────────────────────────────────────

    private fun submit(secret: String) {
        when (LockStore.verify(secret)) {
            LockStore.Outcome.NORMAL -> unlock(duress = false)
            LockStore.Outcome.DURESS -> unlock(duress = true)
            LockStore.Outcome.WRONG -> reject()
        }
    }

    private fun reject() {
        // The xOS page owns its dots, hint and lockout; the generic views do not exist in that
        // layout, so touching them would crash on the first wrong code.
        xosView?.let { view ->
            view.reject()
            return
        }
        attempts++
        hintLine.text = "That was not right"
        pattern?.errorState = true
        pinEntry = StringBuilder()
        pinDots?.text = ""
        passwordField?.setText("")

        // A pause after several wrong tries, which is the only rate limiting a screen like this can
        // do. It is not a defence against an attacker with the file; it is a defence against the
        // person idly trying birthdays.
        if (attempts >= 5) {
            // The views are REMOVED, not disabled. `isEnabled` on a ViewGroup does not propagate to
            // its children, so the keypad would have stayed perfectly tappable through the wait.
            entryArea.removeAllViews()
            hintLine.text = "Too many attempts — wait a moment"
            root.postDelayed({
                attempts = 0
                buildEntry()
                hintLine.text = "Try again"
            }, 30_000)
        } else {
            root.postDelayed({ pattern?.reset() }, 600)
        }
    }

    /**
     * Lets the user in.
     *
     * The duress branch differs only in what it starts, and it starts it BEFORE finishing so the
     * alert is already on its way while the screen is still changing. Identical timing, identical
     * appearance.
     */
    private fun unlock(duress: Boolean) {
        unlocked = true
        if (duress) DuressResponder.trigger(this) else DuressResponder.standDown(this)
        LockGate.markUnlocked(this)
        // THE TWO CALLS GO ON OPPOSITE SIDES OF finish(), which is not a style choice.
        // overrideActivityTransition must be registered BEFORE the transition is started or it is
        // ignored; overridePendingTransition must be called immediately AFTER. Putting the new one
        // after finish() compiles and silently does nothing on Android 14 and up.
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, android.R.anim.fade_out)
            finish()
        } else {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, android.R.anim.fade_out)
        }
    }

    // ── Fingerprint ────────────────────────────────────────────────────────

    /**
     * Offers the sensor, if there is one enrolled.
     *
     * Biometrics never trigger the duress path, and cannot: a fingerprint is one identity, and the
     * whole duress mechanism depends on there being a second secret the user chooses to give. So a
     * coerced unlock by fingerprint is just an unlock -- which is the honest limit of this feature
     * and the reason the credential entry stays available alongside it.
     */
    private fun offerBiometric() {
        if (!PrismSettings.getLockBiometric()) return
        val manager = BiometricManager.from(this)
        val available = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        if (available != BiometricManager.BIOMETRIC_SUCCESS) return

        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    unlock(duress = false)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // androidx.biometric 1.1 has no per-button listener, so the negative button
                    // reports here. On xOS it is the "Use PIN" affordance that opens the keypad.
                    if (xosView != null && errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                        xosView?.showPasscode()
                    }
                }
            }
        )

        runCatching {
            val negativeLabel = LockStore.mechanism()?.label?.let { "Use $it" } ?: "Cancel"
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock Prism")
                .setNegativeButtonText(negativeLabel)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            prompt.authenticate(info.build())
        }
    }

    // ── The medical card ───────────────────────────────────────────────────

    /**
     * Reachable without unlocking, by design. See [MedicalRecord].
     *
     * Hidden entirely when the record is empty: a card that opens onto nothing teaches whoever
     * found the phone that there is nothing to look for, and it is clutter for the owner.
     */
    private fun addMedicalCard() {
        // xOS's passcode page already has Emergency, and a floating card at a hardcoded offset
        // would sit across the oversized clock. Keep the reference layout intact.
        if (xosView != null) return
        if (!PrismSettings.getMedicalOnLock()) return
        val record = MedicalRecord.get()
        val contacts = EmergencyContacts.all()
        if (record.isEmpty && contacts.isEmpty()) return

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xCC1C1C1E.toInt())
                cornerRadius = IosUi.dp(this@PrismLockActivity, 14f).toFloat()
            }
            val pad = IosUi.dp(this@PrismLockActivity, 14f)
            setPadding(pad, pad, pad, pad)
            isClickable = true
        }

        val header = TextView(this).apply {
            text = "✚  " + record.summary
            textSize = 14f
            setTextColor(Color.WHITE)
        }
        card.addView(header)

        val detail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        card.addView(detail)

        fun line(label: String, value: String) {
            if (value.isBlank()) return
            detail.addView(TextView(this).apply {
                text = "$label\n$value"
                textSize = 13f
                setTextColor(0xE6FFFFFF.toInt())
                setPadding(0, IosUi.dp(this@PrismLockActivity, 10f), 0, 0)
            })
        }

        line("Blood type", record.bloodType)
        line("Severe allergies", record.allergies)
        line("Conditions", record.conditions)
        line("Medications", record.medications)
        if (record.dnr) line("Resuscitation", "DO NOT RESUSCITATE — the owner's stated wish")
        if (record.organDonor) line("Organ donor", "Yes")
        line("Notes", record.notes)

        if (contacts.isNotEmpty()) {
            line("Emergency contacts", contacts.joinToString("\n") { "${it.name} — ${it.number}" })
        }

        card.setOnClickListener {
            medicalExpanded = !medicalExpanded
            detail.visibility = if (medicalExpanded) View.VISIBLE else View.GONE
            header.text = (if (medicalExpanded) "✚  Medical information" else "✚  " + record.summary)
        }

        root.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply {
            val margin = IosUi.dp(this@PrismLockActivity, 16f)
            setMargins(margin, IosUi.dp(this@PrismLockActivity, 240f), margin, 0)
        })
    }

    private fun renderClock() {
        // The layout is loaded when the lock screen is created. Re-reading and decoding every
        // provider preview once a second would turn a static clock into a continuous disk read.
        if (xosView != null) xosView?.updateTime() else { widgetLayer?.updateTime(); clockLayer?.updateTime() }
    }

    private companion object {
        /** Below four digits is not a PIN. */
        const val MIN_PIN_LENGTH = 4
    }
}
