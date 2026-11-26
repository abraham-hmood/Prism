package com.prism.launcher.stereo

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismThemes
import com.prism.launcher.theme.ThemeModeSpec
import com.prism.launcher.theme.ThemeSkin

/**
 * Writing a custom action: a name, a language, and the code.
 *
 * The language is a dropdown because the two options are genuinely different runtimes, not two
 * spellings of one: **Python** runs on the interpreter Prism ships (Chaquopy), so anything Python can
 * do is available; **Kotlin** is read as a list of calls to the same helpers, because a phone has no
 * Kotlin compiler and pretending otherwise would be the feature lying to the user. Both see
 * `scroll(…)`, `tap(x, y)`, `key("BACK")`, `media("PLAY_PLAY")`, `toast(…)` and `sleep(ms)`.
 *
 * What the code is FOR is worth being precise about: it runs on the device being controlled, not on
 * the headset. The headset sends it with the controller event, and only to a device it has paired
 * with; an unpaired device gets the action's [Stereoscopy.CustomAction.fallback] instead.
 *
 * ## The theme
 *
 * The editor used to be white text on whatever the theme painted, which is invisible under xOS's
 * light appearance. Every colour on this screen is now a role from [PrismThemes], and under xOS the
 * form is grouped like an iOS settings page: a large title, inset cards, hairlines and blue actions.
 */
class CustomActionActivity : Activity() {

    private var actionId: String = ""
    private var existing: Stereoscopy.CustomAction? = null
    private lateinit var nameField: EditText
    private lateinit var languagePicker: Spinner
    private lateinit var codeField: EditText
    private lateinit var fallbackLabel: TextView
    private var fallback: String = "pointer.tap_centre"

    private val dark: Boolean get() = IosUi.isDark(this)
    private val mode: ThemeModeSpec get() = PrismThemes.modeFor(dark)
    private val ios: Boolean
        get() = PrismThemes.active().let {
            it.id.equals("xos", ignoreCase = true) || it.name.equals("xOS", ignoreCase = true)
        }

    private val pageBackground: Int get() = mode.palette.background.toInt()
    private val card: Int get() = mode.palette.card.toInt()
    private val raised: Int get() = mode.palette.raised.toInt()
    private val textColour: Int get() = mode.palette.text.toInt()
    private val muted: Int get() = mode.palette.muted.toInt()
    private val divider: Int get() = mode.palette.divider.toInt()
    private val accent: Int get() = mode.palette.accent.toInt()
    private val onAccent: Int get() = mode.palette.onAccent.toInt()
    private val destructive: Int get() = mode.palette.destructive.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionId = intent?.getStringExtra(ControllerMapActivity.EXTRA_CUSTOM_ACTION)
            ?: ("custom_" + System.currentTimeMillis().toString(36))
        existing = StereoscopyStore.action(actionId)
        title = if (existing == null) "New custom action" else "Edit custom action"

        val page = ScrollView(this).apply {
            setBackgroundColor(pageBackground)
            isFillViewport = true
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(if (ios) 16f else 20f), dp(10f), dp(if (ios) 16f else 20f), dp(28f))
        }

        if (ios) {
            column.addView(TextView(this).apply {
                text = title
                textSize = 28f
                setTextColor(textColour)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(2f), dp(8f), dp(2f), dp(4f))
            })
            column.addView(TextView(this).apply {
                text = "Tap to choose an action, then edit the code that runs on the device you control."
                textSize = 12f
                setTextColor(muted)
                setPadding(dp(2f), 0, dp(2f), dp(6f))
            })
        }

        // ── Name ────────────────────────────────────────────────────────────────────────────────
        column.addView(label("Name"))
        nameField = field(EditText(this).apply {
            setText(existing?.name ?: "My action")
            setSingleLine()
            textSize = 16f
        })
        column.addView(cardRow(nameField))

        // ── The language dropdown ───────────────────────────────────────────────────────────────
        column.addView(label("Language"))
        languagePicker = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@CustomActionActivity,
                android.R.layout.simple_spinner_dropdown_item,
                Stereoscopy.Language.entries.map { it.label },
            )
            setSelection(Stereoscopy.Language.entries.indexOf(existing?.language ?: Stereoscopy.Language.PYTHON))
            background = rounded(if (ios) card else raised, fieldRadius())
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    // A new action's code is written in the language that is selected; an existing one
                    // keeps its own text until the user changes it, because rewriting somebody's
                    // program because they looked at the dropdown is not an improvement.
                    if (existing == null && codeField.text.isNullOrBlank()) {
                        codeField.setText(
                            Stereoscopy.newCustomAction(actionId, "action", Stereoscopy.Language.entries[position]).source,
                        )
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        column.addView(cardRow(languagePicker))

        // ── Code ────────────────────────────────────────────────────────────────────────────────
        column.addView(label("Code — runs on the device you are controlling"))
        codeField = field(EditText(this).apply {
            setText(
                existing?.source
                    ?: Stereoscopy.newCustomAction(actionId, "action", Stereoscopy.Language.PYTHON).source,
            )
            setTypeface(Typeface.MONOSPACE)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 10
            gravity = Gravity.TOP or Gravity.START
        })
        column.addView(codeField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(260f).toInt()).apply {
            bottomMargin = dp(4f)
        })

        // ── The fallback ────────────────────────────────────────────────────────────────────────
        column.addView(label("If the device is not paired"))
        fallback = existing?.fallback ?: "pointer.tap_centre"
        fallbackLabel = TextView(this).apply {
            text = "Prebuilt: " + (Stereoscopy.action(fallback)?.label ?: fallback)
            textSize = 15f
            setTextColor(accent)
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            background = rounded(if (ios) card else raised, fieldRadius())
            isClickable = true
            isFocusable = true
            setOnClickListener { pickFallback() }
        }
        column.addView(fallbackLabel)

        if (ios) {
            column.addView(TextView(this).apply {
                text = "A custom action's code is only sent to a device this one has paired with. " +
                    "Anywhere else, the controller sends this prebuilt action instead."
                textSize = 12f
                setTextColor(muted)
                setPadding(dp(4f), dp(7f), dp(4f), 0)
            })
        } else {
            column.addView(TextView(this).apply {
                text = "A custom action's code is only sent to a device this one has paired with. " +
                    "Anywhere else, the controller sends this prebuilt action instead."
                textSize = 11f
                setTextColor(muted)
                setPadding(0, dp(6f), 0, 0)
            })
        }

        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(18f), 0, 0)
            addView(button("Save", filled = true) { save() })
            addView(button("Test on this device", filled = false) { test() })
            if (existing != null) addView(button("Delete action", filled = false, tint = destructive) { delete() })
        })

        page.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(page)
        runCatching { ThemeSkin.apply(this) }
    }

    private fun save() {
        val language = Stereoscopy.Language.entries[languagePicker.selectedItemPosition]
        val action = Stereoscopy.CustomAction(
            id = actionId,
            name = nameField.text?.toString()?.ifBlank { "Untitled action" } ?: "Untitled action",
            language = language,
            source = codeField.text?.toString().orEmpty(),
            fallback = fallback,
        )
        StereoscopyStore.upsert(action)
        toast("Saved ${action.name}")
        finish()
    }

    private fun test() {
        val language = Stereoscopy.Language.entries[languagePicker.selectedItemPosition]
        toast("Running on this device…")
        StereoscopicRuntime.runCustom(codeField.text?.toString().orEmpty(), language)
    }

    private fun delete() {
        StereoscopyStore.remove(actionId)
        toast("Deleted")
        finish()
    }

    private fun pickFallback() {
        val actions = Stereoscopy.ACTIONS
        val labels = actions.map { it.label + "   ·   " + it.group }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Fallback action")
            .setItems(labels) { _, index ->
                fallback = actions[index].id
                fallbackLabel.text = "Prebuilt: " + actions[index].label
            }
            .show()
    }

    // ── Themed pieces ───────────────────────────────────────────────────────────────────────────

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = if (ios && mode.typography.uppercaseHeaders) text.uppercase() else text
        textSize = if (ios) 12f else 13f
        setTextColor(muted)
        letterSpacing = 0.02f
        setPadding(if (ios) dp(4f) else 0, dp(16f), 0, dp(6f))
    }

    private fun field(field: EditText): EditText = field.apply {
        setTextColor(textColour)
        setHintTextColor(muted)
        background = rounded(if (ios) card else raised, fieldRadius())
        setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
    }

    /** xOS puts each control in a full-width card row, the way an iOS form does. */
    private fun cardRow(view: View): View = if (ios) {
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    } else view

    private fun button(text: String, filled: Boolean, tint: Int = accent, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 15f
            gravity = if (ios) Gravity.CENTER else Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
            setTextColor(
                when {
                    filled -> onAccent
                    tint == destructive -> tint
                    else -> accent
                },
            )
            background = rounded(
                if (filled) accent else if (ios) card else Color.TRANSPARENT,
                if (mode.shape.pill) 999f else mode.shape.button.toFloat(),
            ).apply {
                if (!filled && !ios) setStroke(dp(maxOf(mode.shape.border, 1).toFloat()), divider)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(if (ios) 8f else 6f) }
        }

    private fun rounded(fill: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun fieldRadius(): Float = if (mode.shape.pill) 999f else mode.shape.field.toFloat()

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()
}
