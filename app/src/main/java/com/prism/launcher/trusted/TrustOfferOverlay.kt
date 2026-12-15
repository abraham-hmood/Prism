package com.prism.launcher.trusted

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.nora.IosUi

/**
 * The trusted-device consent prompt, drawn OVER whatever is on screen.
 *
 * ## Why a window rather than a dialog
 *
 * The prompt used to appear only when one of Prism's own screens was in front, which on a device
 * whose launcher is Prism meant "go Home and it appears". Everywhere else -- inside a game, on
 * another app, on a settings page -- the offer sat in memory and the person holding the other
 * device waited for a code nobody could type. A dialog cannot be attached to an activity that is
 * not in front, so this is an overlay window: the one surface Android lets an app put over another
 * app's screen.
 *
 * ## Permission
 *
 * Drawing over other apps needs "Display over other apps" (`Settings.canDrawOverlays`). When it is
 * not granted the caller falls back to [TrustOfferNotification], so an offer is never silently
 * invisible; that notification carries the link to grant it.
 *
 * ## The same decision, asked from a different surface
 *
 * Kinds are individually checkable, the code is required when the offer carries one, and nothing is
 * accepted without pressing Accept -- the same rules as the in-app dialog, because it is the same
 * question.
 */
object TrustOfferOverlay {

    /** Fingerprint of the offer on screen, so a repeat does not stack a second overlay. */
    private var showing: String? = null

    private var attached: View? = null
    private var window: WindowManager? = null

    /** Whether this device has allowed Prism to draw over other apps. */
    fun canShow(context: Context): Boolean =
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun show(context: Context, offer: TrustedDevices.PendingOffer) {
        synchronized(this) {
            if (showing == offer.fingerprint) return
            showing = offer.fingerprint
        }
        val app = context.applicationContext ?: context
        Handler(Looper.getMainLooper()).post { attach(app, offer) }
    }

    /** Takes the overlay down, if one is up. Safe from any thread. */
    fun dismiss() {
        Handler(Looper.getMainLooper()).post {
            dismissNow()
            showing = null
        }
    }

    private fun dismissNow() {
        val view = attached ?: return
        attached = null
        runCatching { window?.removeView(view) }
        window = null
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun attach(context: Context, offer: TrustedDevices.PendingOffer) {
        if (!canShow(context)) {
            showing = null
            return
        }
        dismissNow()
        val card = build(context, offer)
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(0xD9000000.toInt())
            // Swallows taps on the dimmed area: the answer is a button, not a stray tap on a game.
            isClickable = true
            // The card is wrapped in its own scroll view because a handheld screen is short and an
            // offer that lists every kind is taller than it: without this the Accept button sat
            // half off the bottom edge, which is not a prompt anybody can answer.
            addView(
                ScrollView(context).apply {
                    isFillViewport = true
                    clipToPadding = false
                    addView(card)
                },
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER,
                ).apply {
                    setMargins(dp(context, 16), dp(context, 24), dp(context, 16), dp(context, 24))
                },
            )
        }
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Focusable on purpose: the code has to be typed here, and a non-focusable window
            // cannot take keyboard input at all.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        val failure = runCatching { manager.addView(scrim, params) }.exceptionOrNull()
        if (failure != null) {
            // Logged rather than swallowed: an overlay that will not attach is invisible otherwise,
            // and "no prompt appeared" is exactly the symptom this surface exists to remove.
            com.prism.launcher.PrismLogger.logError(
                "PrismTrustOverlay",
                "Could not add the offer window",
                failure,
            )
            showing = null
            return
        }
        com.prism.launcher.PrismLogger.logInfo("PrismTrustOverlay", "Offer window shown over the screen")
        attached = scrim
        window = manager
    }

    private fun label(context: Context, text: String, size: Float, color: Int = IosUi.label(context)) =
        TextView(context).apply {
            this.text = text
            textSize = size
            setTextColor(color)
        }

    private fun build(context: Context, offer: TrustedDevices.PendingOffer): LinearLayout {
        val pad = dp(context, 18)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 22).toFloat()
                setColor(IosUi.groupedBackground(context))
            }
            isClickable = true
        }

        column.addView(
            label(context, "Receive data from ${offer.name}?", 20f).apply {
                typeface = Typeface.DEFAULT_BOLD
            },
        )
        column.addView(
            label(
                context,
                "${offer.name} wants to automatically send this device:",
                13f,
                IosUi.secondaryLabel(context),
            ),
        )

        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val boxes = offer.kinds.map { kind ->
            val box = CheckBox(context).apply {
                text = kind.label
                textSize = 15f
                // Pre-ticked, like the in-app prompt: accepting what was asked is the common case,
                // and unticking is one tap.
                isChecked = true
                setTextColor(IosUi.label(context))
                tag = kind
            }
            list.addView(box)
            list.addView(label(context, "    ${kind.detail}", 11f, IosUi.tertiaryLabel(context)))
            box
        }
        column.addView(
            ScrollView(context).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 240)),
        )

        val codeField = if (!offer.needsCode) {
            null
        } else {
            EditText(context).apply {
                hint = "Code shown on ${offer.name}"
                textSize = 20f
                typeface = Typeface.MONOSPACE
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setTextColor(IosUi.label(context))
                setHintTextColor(IosUi.tertiaryLabel(context))
                // An overlay window is not resized when the keyboard opens, so it covers the
                // buttons: Done on the keyboard puts them back in reach.
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                setOnEditorActionListener { view, _, _ ->
                    val manager =
                        context.getSystemService(Context.INPUT_METHOD_SERVICE)
                            as android.view.inputmethod.InputMethodManager
                    manager.hideSoftInputFromWindow(view.windowToken, 0)
                    view.clearFocus()
                    true
                }
            }
        }
        if (codeField != null) {
            column.addView(
                label(context, "${offer.name} is showing a short code. Type it here.", 13f),
            )
            column.addView(codeField)
        }

        column.addView(
            label(
                context,
                "Only accept this if you recognise the device and it is yours. Anything you accept " +
                    "is shared in both directions from then on. It is encrypted with your recovery " +
                    "phrase, so it only opens here if that device holds the same phrase.",
                11f,
                IosUi.tertiaryLabel(context),
            ),
        )

        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val decline = Button(context).apply {
            text = "No"
            setTextColor(IosUi.secondaryLabel(context))
        }
        val accept = Button(context).apply {
            text = "Accept"
            setTextColor(IosUi.accent(context))
        }
        buttons.addView(decline)
        buttons.addView(accept)
        column.addView(buttons)

        fun answer(accepted: Set<TrustedDevices.Kind>, typed: String?) {
            accept.isEnabled = false
            decline.isEnabled = false
            // PBKDF2 at 200k rounds: not on the main thread, or the overlay freezes mid-tap.
            Thread({
                val ok = TrustedDevices.respondToOffer(offer.fingerprint, accepted, typed)
                Handler(Looper.getMainLooper()).post {
                    if (ok) {
                        dismissNow()
                        showing = null
                    } else {
                        accept.isEnabled = true
                        decline.isEnabled = true
                        Toast.makeText(
                            context,
                            "That code was not accepted. Check ${offer.name}'s screen and try again.",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }, "trust-overlay-answer").apply { isDaemon = true }.start()
        }

        accept.setOnClickListener {
            answer(
                boxes.filter { it.isChecked }
                    .mapNotNull { it.tag as? TrustedDevices.Kind }
                    .toSet(),
                codeField?.text?.toString(),
            )
        }
        decline.setOnClickListener { answer(emptySet(), null) }
        return column
    }
}
