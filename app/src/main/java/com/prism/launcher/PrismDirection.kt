package com.prism.launcher

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import java.util.Locale

/**
 * The one place Prism decides which way its interface faces.
 *
 * ## Direction is not locale
 *
 * This sets the **layout** direction, not the language. English labels keep their normal
 * left-to-right reading direction; what mirrors is the structure around them: navigation, rows,
 * sheets, buttons, switches, toolbar actions and dialogs. That is the correct behaviour for a
 * left-handed mode on an English phone. When the switch is off, [View.LAYOUT_DIRECTION_LOCALE]
 * follows the system, so a genuinely right-to-left locale still lays out correctly without the
 * setting.
 *
 * ## Windows are separate trees
 *
 * Setting the direction on an Activity's decor is enough for everything inside that window, but a
 * Dialog, BottomSheet and PopupWindow each own a different window and do not inherit it. That is
 * why [PrismApp] applies the direction to every activity and the central dialog/popup helpers call
 * [apply] themselves. A custom view that draws its own chrome should read `layoutDirection` in
 * `onDraw`, not the preference, so it follows the same tree as the rest of its screen.
 */
object PrismDirection {

    fun isRtl(): Boolean = PrismSettings.getRtlLayout()

    /**
     * RTL when the user chose it, otherwise the system locale's direction.
     *
     * LOCALE rather than LTR is deliberate: turning the switch off must not override an RTL
     * system language.
     */
    fun requested(): Int =
        if (isRtl()) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LOCALE

    fun apply(activity: Activity) {
        apply(activity.window)
    }

    fun apply(dialog: Dialog) {
        apply(dialog.window)
    }

    fun apply(window: Window?) {
        window?.decorView?.let { apply(it) }
    }

    fun apply(view: View?) {
        view ?: return
        // getLayoutDirection() reports the RESOLVED direction (LTR/RTL), not the raw LOCALE
        // value. Comparing the raw request to it would look different on every resume while the
        // switch is off and schedule a pointless layout each time. Set first, then only relayout
        // when the resolved side actually changed.
        val before = view.layoutDirection
        view.layoutDirection = requested()
        if (view.layoutDirection != before) {
            view.requestLayout()
            view.invalidate()
        }
    }

    /**
     * A context whose resources resolve in RTL, for framework-owned popup windows.
     *
     * A [android.widget.PopupMenu] and the dropdown behind a [android.widget.Spinner] are built by
     * the framework outside the activity's view tree. They read the context's configuration while
     * inflating their rows, so setting the activity decor's direction cannot reach them. Wrapping
     * the context they are constructed with gives those rows start/end-aware resources without
     * changing the language: the locale stays English, only the layout-direction bit is overridden.
     */
    fun wrap(context: Context): Context {
        if (!isRtl()) return context
        val configuration = Configuration(context.resources.configuration)
        configuration.setLayoutDirection(Locale.forLanguageTag("ar"))
        val rtlResources = context.createConfigurationContext(configuration).resources
        return DirectionContext(context, rtlResources)
    }

    private class DirectionContext(
        base: Context,
        private val rtlResources: Resources,
    ) : ContextWrapper(base) {
        override fun getResources(): Resources = rtlResources

        override fun getSystemService(name: String): Any? {
            if (name == Context.LAYOUT_INFLATER_SERVICE) {
                // Delegating would return the base context's inflater, whose rows still inflate with
                // LTR resources. Cloning into this wrapper keeps the activity's theme but points the
                // inflater at the RTL resource configuration.
                return (super.getSystemService(name) as? LayoutInflater)?.cloneInContext(this)
            }
            return super.getSystemService(name)
        }
    }
}
