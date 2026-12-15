package com.prism.launcher.handheld

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.prism.launcher.PrismBaseActivity

/**
 * "Press the button you want to add."
 *
 * ## Why this is an activity and not a dialog in Settings
 *
 * A dialog belongs to Settings' window, and Settings' window is not what the console's buttons are
 * delivered to once something else takes focus. This is its own window, it asks for focus, and every
 * key that arrives lands here first. That is the whole reason the screen exists.
 *
 * ## What is ignored, and why
 *
 * BACK cancels, and the volume keys are left to the system: a mapping flow that swallows the only two
 * buttons a user reaches for to get out is a flow that has to be escaped with a home button.
 */
class HandheldKeyCaptureActivity : PrismBaseActivity() {

    companion object {
        fun intent(context: Context): Intent = Intent(context, HandheldKeyCaptureActivity::class.java)
    }

    private var handled = false
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0E0E12"))
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }
        root.addView(TextView(this).apply {
            text = "Press a button"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        status = TextView(this).apply {
            text = "Press the control on the handheld that you want to map. It will be added to the " +
                "list and the placement screen will open."
            textSize = 13f
            setTextColor(Color.parseColor("#9A9AA8"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(24))
        }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "Cancel"
            textSize = 15f
            setTextColor(Color.parseColor("#7C9EFF"))
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        setContentView(root)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (handled) return true
        if (event.action != KeyEvent.ACTION_DOWN) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            finish()
            return true
        }
        // The volume keys belong to the system, and the D-pad's four codes mean "a direction on the
        // D-pad", which already has a row. Anything else that arrives is a button worth capturing.
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        val key = HandheldKeys.fromPressedCode(event.keyCode)
        handled = true
        status.text = "Caught " + key.label + ". Opening the placement screen."
        // The row has to exist before the editor opens, or the editor would be saving a binding the
        // list does not have and the map would grow a key nobody can see.
        HandheldMap.add(key)
        startActivity(HandheldMappingActivity.intent(this, key))
        finish()
        return true
    }
}
