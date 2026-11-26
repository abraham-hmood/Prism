package com.prism.launcher.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.MediaStore
import android.telephony.TelephonyManager
import android.text.InputType
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.PrismSettings
import com.prism.launcher.wallpaper.LockWidget
import com.prism.launcher.wallpaper.LockWidgetLayerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The xOS lock screen: an iOS-style clock/widget page that turns into its passcode page.
 *
 * ## The two states
 *
 * The resting page is the clock page: an iOS status bar and Dynamic Island, a small lock and
 * "Swipe up to unlock", the oversized glass clock, the user's lock widgets, the depth cutout, and
 * the flashlight/camera controls over a home indicator. A swipe up anywhere that is not a control
 * fades that page out and reveals the passcode page over the same wallpaper, blurred and darkened.
 *
 * The passcode page is deliberately the same material in both mechanisms: the wallpaper is the
 * background, the controls are white glass, and the keypad uses the iOS number/letter layout. A
 * six-digit PIN shows six dots; the dots are the credential's length, not a hardcoded four.
 *
 * ## Why this is a view and not the activity
 *
 * [PrismLockActivity] still owns verification, biometrics, duress and the lifecycle. This view owns
 * only the presentation and local input. That keeps the security-critical decisions in the place
 * that was already audited, and makes the xOS page disposable when the lock finishes.
 *
 * The depth layer is installed here rather than by the activity because the clock page is this
 * view's own hierarchy. It is added after the clock and widgets and before the status bar, prompt
 * and bottom controls, so the wallpaper's subject can cover the clock but can never cover a control
 * or steal a touch.
 */
class XosLockScreenView(
    context: Context,
    private val wallpaper: android.graphics.Bitmap?,
    private val wallpaperView: ImageView,
) : FrameLayout(context) {

    /** Called at the credential's exact length, or with a finished pattern/password. */
    var onSecret: ((String) -> Unit)? = null

    private val passwordMechanism = LockStore.mechanism() == LockStore.Mechanism.PASSWORD
    private val patternMechanism = LockStore.mechanism() == LockStore.Mechanism.PATTERN
    private val expectedLength = LockStore.credentialLength().coerceAtLeast(MIN_PASSCODE)
    private val dotCount = expectedLength.coerceAtMost(MAX_DOTS)

    private val pin = StringBuilder()
    private var attempts = 0
    private var lockedOut = false
    private var opened = false
    private var torchOn = false
    private var batteryRegistered = false
    private var downX = 0f
    private var downY = 0f

    private val mainContent = FrameLayout(context)
    private lateinit var clock: XosGlassClockView
    private lateinit var statusBar: XosStatusBarView
    private lateinit var widgetLayer: LockWidgetLayerView
    private var depth: DepthLayerView? = null

    /** For the editor's off-screen preview: told when the depth cutout arrives, so it redraws. */
    var onDepthReady: (() -> Unit)?
        get() = depth?.onReady
        set(value) { depth?.onReady = value }
    private lateinit var passcode: FrameLayout
    private lateinit var passcodeContent: LinearLayout
    private lateinit var passcodeTitle: TextView
    private lateinit var dotsRow: LinearLayout
    private lateinit var passcodeHint: TextView
    private lateinit var keypad: LinearLayout
    private lateinit var deleteKey: XosKeyView
    private var pattern: PatternView? = null
    private var password: EditText? = null

    private val timeFormat = SimpleDateFormat(
        if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm",
        Locale.getDefault(),
    )

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level >= 0 && scale > 0) {
                statusBar.battery = (level * 100 / scale).coerceIn(0, 100)
            }
        }
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        buildMain()
        buildPasscode()
        addView(mainContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(passcode, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        updateTime()
    }

    // ── Resting clock page ──────────────────────────────────────────────────

    private fun buildMain() {
        mainContent.addView(scrim(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // THE CLOCK IS THE USER'S CLOCK WIDGET. It is placed and sized by that widget's frame, so
        // moving or resizing the clock in the wallpaper editor moves and resizes this one -- the
        // preview and the lock screen are the same layout, not two that happen to look alike.
        clock = XosGlassClockView(context, wallpaper)
        mainContent.addView(clock, FrameLayout.LayoutParams(0, 0).apply { gravity = Gravity.TOP or Gravity.START })

        // The date and every other widget. Only the clock is drawn by xOS itself.
        widgetLayer = LockWidgetLayerView(context).apply {
            excludeTypes = setOf(LockWidget.CLOCK)
        }
        mainContent.addView(widgetLayer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // THE WALLPAPER'S FOREGROUND OBJECTS GO ABOVE EVERY WIDGET and below the controls: the part
        // of any widget an object overlaps is hidden behind that object, as on iOS. A widget the
        // objects would swallow is kept in front by the layer itself.
        if (PrismSettings.getLockDepthEffect()) {
            wallpaper?.let { LockDepthEffect.attach(context, it) }?.let { layer ->
                depth = layer
                layer.targets = { depthTargets() }
                mainContent.addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            }
        }

        statusBar = XosStatusBarView(context)
        mainContent.addView(statusBar, FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, dp(44f),
        ).apply { gravity = Gravity.TOP })

        val prompt = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        prompt.addView(XosLockGlyphView(context), LinearLayout.LayoutParams(dp(15f), dp(18f)))
        prompt.addView(TextView(context).apply {
            text = "Swipe up to unlock"
            textSize = 14f
            letterSpacing = 0.01f
            setTextColor(Color.argb(0xF2, 255, 255, 255))
            setShadowLayer(dp(4f).toFloat(), 0f, dp(1f).toFloat(), 0x66000000)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6f) })
        mainContent.addView(prompt, FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(76f)
        })

        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24f), 0, dp(24f), 0)
        }
        val torch = XosGlassButton(context, XosGlassButton.FLASHLIGHT).apply {
            setOnClickListener { toggleTorch(this) }
        }
        controls.addView(torch, LinearLayout.LayoutParams(dp(56f), dp(56f)))
        controls.addView(View(context), LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        controls.addView(XosGlassButton(context, XosGlassButton.CAMERA).apply {
            setOnClickListener { openCamera() }
        }, LinearLayout.LayoutParams(dp(56f), dp(56f)))
        mainContent.addView(controls, FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.BOTTOM
            bottomMargin = dp(38f)
        })

        mainContent.addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(3f).toFloat()
                setColor(Color.argb(0xCC, 255, 255, 255))
            }
        }, FrameLayout.LayoutParams(dp(134f), dp(5f)).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8f)
        })
    }

    private fun scrim(): View = View(context).apply {
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb(0x33, 0, 0, 0),
                Color.argb(0x00, 0, 0, 0),
                Color.argb(0x14, 0, 0, 0),
                Color.argb(0x55, 0, 0, 0),
            ),
        )
    }

    // ── Passcode page ───────────────────────────────────────────────────────

    private fun buildPasscode() {
        passcode = FrameLayout(context).apply {
            visibility = GONE
            alpha = 0f
            isClickable = true
            isFocusable = true
            setOnClickListener { }
        }
        passcode.addView(View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.argb(0x66, 0, 0, 0),
                    Color.argb(0x24, 0, 0, 0),
                    Color.argb(0x80, 0, 0, 0),
                ),
            )
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        passcodeContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16f), dp(104f), dp(16f), dp(24f))
        }
        passcode.addView(passcodeContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        passcodeTitle = TextView(context).apply {
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.argb(0xF2, 255, 255, 255))
            setShadowLayer(dp(4f).toFloat(), 0f, dp(1f).toFloat(), 0x66000000)
            gravity = Gravity.CENTER
        }
        passcodeContent.addView(passcodeTitle, LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
        ))

        dotsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        passcodeContent.addView(dotsRow, LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(20f) })

        passcodeHint = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.argb(0xCC, 255, 255, 255))
            gravity = Gravity.CENTER
            // INVISIBLE, not GONE: the hint is revealed only on an error, but its line must
            // already occupy space or the keypad would jump down at the first wrong digit.
            visibility = INVISIBLE
            isSingleLine = true
        }
        passcodeContent.addView(passcodeHint, LinearLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(7f) })

        keypad = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // Inset the three columns so the outer keys keep the reference's breathing room;
            // without it the edge circles sit almost against the screen.
            setPadding(dp(22f), 0, dp(22f), 0)
        }
        passcodeContent.addView(keypad, LinearLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(82f) })

        buildKeypad()
        buildDots()

        when {
            patternMechanism -> {
                passcodeTitle.text = "Draw Pattern"
                dotsRow.visibility = GONE
                keypad.visibility = GONE
                val view = PatternView(context).apply {
                    onPattern = { onSecret?.invoke(it) }
                }
                pattern = view
                passcodeContent.addView(view, LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, dp(320f),
                ).apply { topMargin = dp(76f) })
            }
            passwordMechanism -> {
                passcodeTitle.text = "Enter Password"
                dotsRow.visibility = GONE
                keypad.visibility = GONE
                val field = EditText(context).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    textSize = 17f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setHintTextColor(Color.argb(0x99, 255, 255, 255))
                    hint = "Password"
                    background = glassBackground(dp(16f).toFloat())
                    val pad = dp(15f)
                    setPadding(pad, pad, pad, pad)
                    imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
                    setOnEditorActionListener { _, _, _ ->
                        val value = text.toString()
                        if (value.isNotEmpty()) onSecret?.invoke(value)
                        true
                    }
                    setSingleLine()
                }
                password = field
                passcodeContent.addView(field, LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(76f) })
            }
            else -> passcodeTitle.text = "Enter Passcode"
        }

        // "Emergency" and "Cancel" are text, not pills, as on the reference passcode page.
        val footer = FrameLayout(context).apply {
            setPadding(dp(30f), 0, dp(30f), dp(12f))
        }
        footer.addView(TextView(context).apply {
            text = "Emergency"
            textSize = 15f
            setTextColor(Color.argb(0xE6, 255, 255, 255))
            setShadowLayer(dp(4f).toFloat(), 0f, dp(1f).toFloat(), 0x66000000)
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(12f), dp(8f), dp(12f))
            setOnClickListener { callEmergency() }
        }, FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
        ).apply { gravity = Gravity.BOTTOM or Gravity.START })
        footer.addView(TextView(context).apply {
            text = "Cancel"
            textSize = 15f
            setTextColor(Color.argb(0xE6, 255, 255, 255))
            setShadowLayer(dp(4f).toFloat(), 0f, dp(1f).toFloat(), 0x66000000)
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(12f), dp(8f), dp(12f))
            setOnClickListener { hidePasscode() }
        }, FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
        ).apply { gravity = Gravity.BOTTOM or Gravity.END })

        passcode.addView(footer, FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, dp(74f),
        ).apply { gravity = Gravity.BOTTOM })
    }

    private fun buildDots() {
        dotsRow.removeAllViews()
        repeat(dotCount) { index ->
            dotsRow.addView(View(context).apply {
                background = dotBackground(false)
            }, LinearLayout.LayoutParams(dp(10f), dp(10f)).apply {
                leftMargin = if (index == 0) 0 else dp(13f)
            })
        }
        updateDots()
    }

    private fun dotBackground(filled: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(if (filled) Color.WHITE else Color.TRANSPARENT)
        setStroke(dp(1.4f).coerceAtLeast(1), if (filled) Color.WHITE else Color.argb(0xAA, 255, 255, 255))
    }

    private fun buildKeypad() {
        keypad.removeAllViews()
        val letters = mapOf(
            "2" to "ABC", "3" to "DEF", "4" to "GHI", "5" to "JKL", "6" to "MNO",
            "7" to "PQRS", "8" to "TUV", "9" to "WXYZ",
        )
        for (rowIndex in 0..3) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            keypad.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(112f)))
            for (column in 0..2) {
                val cell = FrameLayout(context)
                row.addView(cell, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                val number = when {
                    rowIndex < 3 -> "${rowIndex * 3 + column + 1}"
                    column == 1 -> "0"
                    else -> ""
                }
                when {
                    rowIndex == 3 && column == 0 -> {
                        val key = XosKeyView(context).apply {
                            delete = true
                            contentDescription = "Delete"
                            visibility = INVISIBLE
                            setOnClickListener { deleteDigit() }
                        }
                        deleteKey = key
                        cell.addView(key, FrameLayout.LayoutParams(dp(96f), dp(96f), Gravity.CENTER))
                    }
                    number.isNotEmpty() -> {
                        val key = XosKeyView(context).apply {
                            this.number = number
                            this.letters = letters[number].orEmpty()
                            contentDescription = if (letters[number].isNullOrEmpty()) number
                            else "$number, ${letters[number]}"
                            setOnClickListener { onDigit(number) }
                        }
                        cell.addView(key, FrameLayout.LayoutParams(dp(96f), dp(96f), Gravity.CENTER))
                    }
                }
            }
        }
    }

    private fun updateDots() {
        if (::dotsRow.isInitialized) {
            for (index in 0 until dotsRow.childCount) {
                dotsRow.getChildAt(index).background = dotBackground(index < pin.length)
            }
        }
        if (::deleteKey.isInitialized) {
            deleteKey.visibility = if (pin.isNotEmpty()) VISIBLE else INVISIBLE
        }
    }

    // ── Visibility and transition ──────────────────────────────────────────

    fun showPasscode() {
        if (opened) return
        opened = true
        pin.clear()
        updateDots()
        passcodeContent.translationX = 0f
        passcodeHint.visibility = if (lockedOut) VISIBLE else INVISIBLE
        passcode.visibility = VISIBLE
        passcode.alpha = 0f
        passcode.translationY = dp(54f).toFloat()
        blurWallpaper(true)

        mainContent.animate()
            .alpha(0f)
            .scaleX(0.97f)
            .scaleY(0.97f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        passcode.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(320L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        if (password != null) {
            post { password?.requestFocus() }
        }
    }

    fun hidePasscode() {
        if (!opened) return
        opened = false
        pin.clear()
        updateDots()
        password?.setText("")
        pattern?.reset()
        passcodeHint.visibility = INVISIBLE

        passcode.animate()
            .alpha(0f)
            .translationY(dp(54f).toFloat())
            .setDuration(220L)
            .withEndAction { passcode.visibility = GONE }
            .start()
        mainContent.visibility = VISIBLE
        mainContent.alpha = 0f
        mainContent.scaleX = 0.97f
        mainContent.scaleY = 0.97f
        mainContent.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(280L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        blurWallpaper(false)
    }

    private fun blurWallpaper(blurred: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        wallpaperView.setRenderEffect(
            if (blurred) {
                RenderEffect.createBlurEffect(
                    dp(28f).toFloat(),
                    dp(28f).toFloat(),
                    Shader.TileMode.CLAMP,
                )
            } else {
                null
            },
        )
    }

    // ── Input ──────────────────────────────────────────────────────────────

    private fun onDigit(digit: String) {
        if (lockedOut) return
        if (passwordMechanism || patternMechanism) return
        if (pin.length >= expectedLength) return
        pin.append(digit)
        passcodeHint.visibility = INVISIBLE
        updateDots()
        if (pin.length >= expectedLength) onSecret?.invoke(pin.toString())
    }

    private fun deleteDigit() {
        if (lockedOut) return
        if (pin.isNotEmpty()) pin.deleteCharAt(pin.length - 1)
        updateDots()
    }

    fun reject() {
        attempts++
        passcodeHint.text = "Wrong passcode. Try again."
        passcodeHint.visibility = VISIBLE
        shake()
        if (pattern != null) {
            pattern?.errorState = true
            postDelayed({
                pattern?.errorState = false
                pattern?.reset()
            }, 600L)
        } else if (password != null) {
            password?.setText("")
        } else {
            pin.clear()
            updateDots()
        }
        if (attempts >= MAX_ATTEMPTS) {
            lockedOut = true
            setKeypadEnabled(false)
            passcodeHint.text = "Too many attempts. Try again in 30 seconds."
            postDelayed({
                attempts = 0
                lockedOut = false
                setKeypadEnabled(true)
                passcodeHint.text = "Try again"
            }, 30_000L)
        }
    }

    private fun shake() {
        val distance = dp(12f).toFloat()
        val animator = android.animation.ObjectAnimator.ofFloat(
            passcodeContent,
            "translationX",
            0f, -distance, distance, -distance * 0.66f, distance * 0.66f, 0f,
        )
        animator.duration = 360L
        animator.start()
    }

    private fun setKeypadEnabled(enabled: Boolean) {
        for (rowIndex in 0 until keypad.childCount) {
            val row = keypad.getChildAt(rowIndex) as? ViewGroup ?: continue
            for (column in 0 until row.childCount) {
                val cell = row.getChildAt(column) as? ViewGroup ?: continue
                for (index in 0 until cell.childCount) {
                    val key = cell.getChildAt(index)
                    key.isEnabled = enabled
                    key.alpha = if (enabled) 1f else 0.35f
                }
            }
        }
        if (::deleteKey.isInitialized) {
            deleteKey.isEnabled = enabled
            deleteKey.alpha = if (enabled) 1f else 0.35f
        }
    }

    // ── Clock and widgets ──────────────────────────────────────────────────

    /** Every widget, in the depth layer's coordinates (all of them fill [mainContent]). */
    private fun depthTargets(): List<DepthLayerView.Target> {
        val out = ArrayList<DepthLayerView.Target>()
        if (clock.visibility == View.VISIBLE) {
            clock.glyphRect()?.apply { offset(clock.left.toFloat(), clock.top.toFloat()) }?.let {
                out += DepthLayerView.Target(it, clock = true, characters = clock.time.length)
            }
        }
        out += widgetLayer.depthTargets()
        return out
    }

    /** Places the glass clock on the clock widget's frame, in fractions of the page. */
    private fun placeClock() {
        val w = mainContent.width.takeIf { it > 0 } ?: width
        val h = mainContent.height.takeIf { it > 0 } ?: height
        if (w <= 0 || h <= 0) return
        val frame = widgetLayer.all().firstOrNull { it.type == LockWidget.CLOCK }
        if (frame == null) {
            clock.visibility = View.GONE
            return
        }
        clock.visibility = View.VISIBLE
        clock.style = frame
        val params = clock.layoutParams as FrameLayout.LayoutParams
        val left = (frame.x * w).toInt()
        val top = (frame.y * h).toInt()
        val cw = (frame.w * w).toInt().coerceAtLeast(1)
        val ch = (frame.h * h).toInt().coerceAtLeast(1)
        if (params.leftMargin != left || params.topMargin != top || params.width != cw || params.height != ch) {
            params.leftMargin = left; params.topMargin = top; params.width = cw; params.height = ch
            clock.layoutParams = params
        }
        depth?.invalidate()
    }

    /** The editor's live layout: the preview shows exactly what the lock screen will. */
    fun previewWidgets(list: List<LockWidget>) {
        widgetLayer.setWidgets(list)
        placeClock()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { placeClock() }
    }

    fun updateTime() {
        clock.time = timeFormat.format(Date())
        widgetLayer.updateTime()
    }

    fun refreshWidgets() {
        widgetLayer.refresh()
        placeClock()
    }

    // ── Touch: swipe up from the clock page ────────────────────────────────

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (opened) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                return dy < -dp(24f) && abs(dy) > abs(dx) * 1.35f
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (opened) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (dy < -dp(36f) && abs(dy) > abs(dx)) {
                    showPasscode()
                    return true
                }
            }
        }
        return true
    }

    // ── Controls ───────────────────────────────────────────────────────────

    private fun toggleTorch(button: XosGlassButton) {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            Toast.makeText(context, "No camera service", Toast.LENGTH_SHORT).show()
            return
        }
        val cameraId = runCatching {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
        if (cameraId == null) {
            Toast.makeText(context, "No flashlight on this device", Toast.LENGTH_SHORT).show()
            return
        }
        val next = !torchOn
        runCatching { manager.setTorchMode(cameraId, next) }
            .onSuccess {
                torchOn = next
                button.active = next
            }
            .onFailure {
                Toast.makeText(context, "Flashlight unavailable", Toast.LENGTH_SHORT).show()
            }
    }

    private fun openCamera() {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { Toast.makeText(context, "No camera app", Toast.LENGTH_SHORT).show() }
    }

    private fun callEmergency() {
        // Open the dialer empty rather than hardcoding a number: emergency numbers are not the
        // same in every country, and a guessed one is worse than the keypad.
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { Toast.makeText(context, "No phone app", Toast.LENGTH_SHORT).show() }
    }

    private fun glassBackground(radius: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setColor(Color.argb(0x22, 255, 255, 255))
        setStroke(dp(1f), Color.argb(0x38, 255, 255, 255))
    }

    // ── Battery ────────────────────────────────────────────────────────────

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (batteryRegistered) return
        val app = context.applicationContext
        runCatching {
            app.registerReceiver(
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
            batteryRegistered = true
        }
    }

    override fun onDetachedFromWindow() {
        if (batteryRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(batteryReceiver) }
            batteryRegistered = false
        }
        super.onDetachedFromWindow()
    }

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics,
    ).roundToInt()

    private companion object {
        const val MIN_PASSCODE = 4
        const val MAX_DOTS = 8
        const val MAX_ATTEMPTS = 5
    }
}

// ── iOS status bar ─────────────────────────────────────────────────────────

/**
 * The status bar the reference shows instead of Android's: carrier at the left, a black Dynamic
 * Island over the camera hole, and signal/wifi/battery at the right. It draws no clock, because
 * the lock screen's clock is the oversized one below it.
 */
private class XosStatusBarView(context: Context) : View(context) {

    var battery: Int = 70
        set(value) {
            field = value.coerceIn(0, 100)
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val carrierName: String = runCatching {
        (context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
            .networkOperatorName
    }.getOrNull().orEmpty().ifBlank { "Prism" }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val width = width.toFloat()
        val centerY = dp(28f).toFloat()
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL

        paint.reset()
        paint.isAntiAlias = true
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        paint.textSize = sp(12f)
        paint.color = Color.argb(0xF2, 255, 255, 255)
        paint.setShadowLayer(dp(3f).toFloat(), 0f, dp(1f).toFloat(), 0x66000000)
        val baseline = centerY - (paint.ascent() + paint.descent()) / 2f
        // The carrier stays readable text, but moves to the mirrored leading edge. Only its
        // anchor changes; the glyphs themselves keep their natural reading direction.
        paint.textAlign = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        canvas.drawText(
            carrierName,
            if (rtl) width - dp(22f) else dp(22f).toFloat(),
            baseline,
            paint,
        )
        paint.textAlign = Paint.Align.LEFT
        paint.clearShadowLayer()

        // Dynamic Island. It is wider than the punch-hole, so the camera sits inside a black pill
        // instead of looking like a stray dot on the wallpaper.
        val islandWidth = dp(120f).toFloat()
        val islandHeight = dp(34f).toFloat()
        val islandLeft = (width - islandWidth) / 2f
        val islandTop = dp(7f).toFloat()
        paint.color = Color.BLACK
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(
            RectF(islandLeft, islandTop, islandLeft + islandWidth, islandTop + islandHeight),
            islandHeight / 2f, islandHeight / 2f, paint,
        )
        paint.color = Color.rgb(0x20, 0x20, 0x24)
        canvas.drawCircle(
            if (rtl) islandLeft + dp(22f) else islandLeft + islandWidth - dp(22f),
            islandTop + islandHeight / 2f,
            dp(4f).toFloat(), paint,
        )

        // The status cluster is drawn as a single right-aligned group. Flip the whole canvas around
        // its centre in RTL, so the battery, Wi-Fi and signal silhouettes keep their internal order
        // instead of being re-derived coordinate by coordinate.
        if (rtl) {
            canvas.save()
            canvas.scale(-1f, 1f, width / 2f, centerY)
        }
        val right = width - dp(18f)
        val batteryWidth = dp(24f).toFloat()
        val batteryHeight = dp(11f).toFloat()
        val batteryLeft = right - batteryWidth
        val batteryTop = centerY - batteryHeight / 2f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.2f).toFloat()
        paint.color = Color.argb(0xE6, 255, 255, 255)
        canvas.drawRoundRect(
            RectF(batteryLeft, batteryTop, batteryLeft + batteryWidth, batteryTop + batteryHeight),
            dp(3f).toFloat(), dp(3f).toFloat(), paint,
        )
        paint.style = Paint.Style.FILL
        val inset = dp(2f).toFloat()
        val fillWidth = (batteryWidth - inset * 2f) * (battery / 100f)
        if (fillWidth > 0f) {
            canvas.drawRoundRect(
                RectF(
                    batteryLeft + inset, batteryTop + inset,
                    batteryLeft + inset + fillWidth, batteryTop + batteryHeight - inset,
                ),
                dp(1.5f).toFloat(), dp(1.5f).toFloat(), paint,
            )
        }
        canvas.drawRoundRect(
            RectF(right + dp(1f), centerY - dp(3f), right + dp(4f), centerY + dp(3f)),
            dp(1f).toFloat(), dp(1f).toFloat(), paint,
        )

        // Wi-Fi: three arcs and a dot, the iOS silhouette.
        val wifiCenterX = batteryLeft - dp(17f)
        val wifiCenterY = centerY + dp(4f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.5f).toFloat()
        paint.strokeCap = Paint.Cap.ROUND
        for (radius in listOf(dp(10f), dp(7f), dp(4f))) {
            canvas.drawArc(
                RectF(
                    wifiCenterX - radius, wifiCenterY - radius,
                    wifiCenterX + radius, wifiCenterY + radius,
                ),
                225f, 90f, false, paint,
            )
        }
        paint.style = Paint.Style.FILL
        canvas.drawCircle(wifiCenterX, wifiCenterY, dp(1.4f).toFloat(), paint)

        // Signal: four bars, all filled; the reference is a strong-signal state.
        val signalRight = wifiCenterX - dp(26f)
        val barWidth = dp(3f).toFloat()
        val gap = dp(2f).toFloat()
        paint.style = Paint.Style.FILL
        for (index in 0..3) {
            val barHeight = dp(4f + index * 2f).toFloat()
            val left = signalRight - (3 - index) * (barWidth + gap) - barWidth
            canvas.drawRoundRect(
                RectF(left, centerY + dp(6f) - barHeight, left + barWidth, centerY + dp(6f)),
                dp(1f).toFloat(), dp(1f).toFloat(), paint,
            )
        }
        if (rtl) canvas.restore()
    }

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics,
    ).roundToInt()

    private fun sp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics,
    )
}

// ── Glass controls ─────────────────────────────────────────────────────────

/** A flashlight/camera control in the same smoked-glass circle as the reference. */
private class XosGlassButton(context: Context, private val kind: Int) : View(context) {

    var active: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = if (kind == FLASHLIGHT) "Flashlight" else "Camera"
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val radius = size / 2f - dp(2f)
        val fill = if (isPressed) 0x3DFFFFFF else if (active) 0x30FFFFFF else 0x22FFFFFF
        val shader = LinearGradient(
            0f, cy - radius, 0f, cy + radius,
            intArrayOf(fill, 0x0DFFFFFF),
            null, Shader.TileMode.CLAMP,
        )
        val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.shader = shader
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, glass)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(0x44, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(1f).toFloat()
        }
        canvas.drawCircle(cx, cy, radius, rim)

        val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = dp(1.9f).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        // These two icons are direction-neutral, but mirroring them keeps their visual alignment
        // consistent with the mirrored control row. The circle itself is untouched.
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        if (rtl) {
            canvas.save()
            canvas.scale(-1f, 1f, cx, cy)
        }
        if (kind == FLASHLIGHT) {
            canvas.save()
            canvas.rotate(-34f, cx, cy)
            canvas.drawRoundRect(
                RectF(cx - dp(4f), cy - dp(1f), cx + dp(4f), cy + dp(13f)),
                dp(2f).toFloat(), dp(2f).toFloat(), icon,
            )
            val head = Path().apply {
                moveTo(cx - dp(7f), cy - dp(11f))
                lineTo(cx + dp(7f), cy - dp(11f))
                lineTo(cx + dp(4f), cy - dp(1f))
                lineTo(cx - dp(4f), cy - dp(1f))
                close()
            }
            canvas.drawPath(head, icon)
            canvas.restore()
        } else {
            canvas.drawRoundRect(
                RectF(cx - dp(13f), cy - dp(7f), cx + dp(13f), cy + dp(9f)),
                dp(4f).toFloat(), dp(4f).toFloat(), icon,
            )
            canvas.drawCircle(cx, cy + dp(1f), dp(4.5f).toFloat(), icon)
            canvas.drawRoundRect(
                RectF(cx - dp(5f), cy - dp(11f), cx + dp(5f), cy - dp(6f)),
                dp(2f).toFloat(), dp(2f).toFloat(), icon,
            )
        }
        if (rtl) canvas.restore()
    }

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics,
    ).roundToInt()

    companion object {
        const val FLASHLIGHT = 0
        const val CAMERA = 1
    }
}

// ── Passcode key ───────────────────────────────────────────────────────────

/**
 * One keypad circle. Drawn rather than assembled from a TextView so the number and its letters
 * share a single optical centre, and so the glass can show the blurred wallpaper through it.
 */
private class XosKeyView(context: Context) : View(context) {

    var number: String = ""
    var letters: String = ""
    var delete: Boolean = false

    init {
        isClickable = true
        isFocusable = true
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val radius = size / 2f - dp(3f)
        val pressed = isPressed
        val shader = LinearGradient(
            0f, cy - radius, 0f, cy + radius,
            intArrayOf(if (pressed) 0x33FFFFFF else 0x26FFFFFF, 0x0BFFFFFF),
            null, Shader.TileMode.CLAMP,
        )
        val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.shader = shader
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, glass)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(if (pressed) 0x66 else 0x38, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(1f).toFloat()
        }
        canvas.drawCircle(cx, cy, radius, rim)
        // A narrow top highlight gives the circle a glass edge rather than a flat translucent disc.
        canvas.drawArc(
            RectF(cx - radius + dp(12f), cy - radius + dp(9f), cx + radius - dp(12f), cy + radius - dp(19f)),
            200f, 140f, false,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(0x30, 255, 255, 255)
                style = Paint.Style.STROKE
                strokeWidth = dp(1.2f).toFloat()
            },
        )

        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(0xF2, 255, 255, 255)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
        if (delete) {
            // The delete key sits at the trailing edge of the pad and swaps sides with RTL. Mirror
            // the glyph so its point still faces outwards, towards the edge it deletes from.
            if (layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                canvas.save()
                canvas.scale(-1f, 1f, cx, cy)
                drawBackspace(canvas, ink, cx, cy, radius)
                canvas.restore()
            } else {
                drawBackspace(canvas, ink, cx, cy, radius)
            }
        } else if (number.isNotEmpty()) {
            ink.textSize = min(size * 0.50f, sp(50f))
            if (letters.isNotEmpty()) {
                canvas.drawText(number, cx, cy + ink.textSize * 0.12f, ink)
                ink.textSize = size * 0.105f
                ink.letterSpacing = 0.09f
                ink.color = Color.argb(0xD9, 255, 255, 255)
                canvas.drawText(letters, cx, cy + size * 0.30f, ink)
            } else {
                canvas.drawText(number, cx, cy - (ink.ascent() + ink.descent()) / 2f, ink)
            }
        }
    }

    private fun drawBackspace(canvas: Canvas, paint: Paint, cx: Float, cy: Float, radius: Float) {
        val w = radius * 0.44f
        val h = radius * 0.32f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.7f).toFloat()
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val outline = Path().apply {
            moveTo(cx - w, cy)
            lineTo(cx - w * 0.55f, cy - h / 2f)
            lineTo(cx + w * 0.60f, cy - h / 2f)
            lineTo(cx + w * 0.60f, cy + h / 2f)
            lineTo(cx - w * 0.55f, cy + h / 2f)
            close()
        }
        canvas.drawPath(outline, paint)
        canvas.drawLine(cx - w * 0.12f, cy - h * 0.18f, cx + w * 0.26f, cy + h * 0.18f, paint)
        canvas.drawLine(cx + w * 0.26f, cy - h * 0.18f, cx - w * 0.12f, cy + h * 0.18f, paint)
    }

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics,
    ).roundToInt()

    private fun sp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics,
    )
}

// ── Small lock glyph ───────────────────────────────────────────────────────

private class XosLockGlyphView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xF2, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val body = RectF(cx - dp(5f), dp(7f).toFloat(), cx + dp(5f), dp(16f).toFloat())
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(body, dp(2f).toFloat(), dp(2f).toFloat(), paint)
        paint.style = Paint.Style.STROKE
        canvas.drawArc(
            RectF(cx - dp(3.5f), dp(2f).toFloat(), cx + dp(3.5f), dp(9f).toFloat()),
            180f, 180f, false, paint,
        )
    }

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics,
    ).roundToInt()
}
