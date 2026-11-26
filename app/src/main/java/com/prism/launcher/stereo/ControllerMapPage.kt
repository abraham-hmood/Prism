package com.prism.launcher.stereo

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismThemes
import com.prism.launcher.theme.ThemeModeSpec
import com.prism.launcher.theme.ThemeSkin

/**
 * The controller mapping screen: one row per headset input, one picker per row.
 *
 * It is a `View`, not an Activity, on purpose. The same screen has to appear on a phone (inside
 * [ControllerMapActivity]), on a desktop (the Compose window builds its rows from the same
 * [Stereoscopy] catalogue), and in the headset inside a Prism panel — and a page that a
 * `Presentation` can host is the only shape all three share. The mode, the map and the custom actions
 * all come from `StereoscopyStore`, so a change made anywhere is a change made everywhere.
 *
 * ## The theme owns the whole screen
 *
 * Every colour here is a role from [PrismThemes] — background, card, text, muted, divider, accent —
 * rather than the compiled palette the screen used to hard-code. That means the page is legible and
 * consistent under all ten built-ins and under a user's own theme, and it changes with the theme
 * without this file knowing which theme is selected.
 *
 * ## xOS is iOS, and this screen says so
 *
 * Prism's xOS is its iOS-flavoured interface, and on iOS this screen's natural form is Settings: a
 * large title, inset grouped cards, a hairline between rows, a grey value trailing each label, a
 * chevron, and blue for anything you can act on. That is not a different feature — it is the same
 * rows drawn in the shape xOS promises — so [ios] only changes the presentation, never the model.
 */
class ControllerMapPage(
    context: Context,
    private val onEditCustomAction: (String) -> Unit = {},
) : ScrollView(context) {

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18f), dp(8f), dp(18f), dp(28f))
    }

    // ── The theme, read fresh each time the page is built ───────────────────────────────────────

    private val dark: Boolean get() = IosUi.isDark(context)
    private val mode: ThemeModeSpec get() = PrismThemes.modeFor(dark)

    /** True for Prism's iOS-flavoured built-in (a copy of it counts: it is the user's active theme). */
    private val ios: Boolean
        get() = PrismThemes.active().let {
            it.id.equals("xos", ignoreCase = true) || it.name.equals("xOS", ignoreCase = true)
        }

    private val pageBackground: Int get() = mode.palette.background.toInt()
    private val card: Int get() = mode.palette.card.toInt()
    private val surface: Int get() = mode.palette.surface.toInt()
    private val raised: Int get() = mode.palette.raised.toInt()
    private val textColour: Int get() = mode.palette.text.toInt()
    private val muted: Int get() = mode.palette.muted.toInt()
    private val divider: Int get() = mode.palette.divider.toInt()
    private val accent: Int get() = mode.palette.accent.toInt()
    private val onAccent: Int get() = mode.palette.onAccent.toInt()
    private val destructive: Int get() = mode.palette.destructive.toInt()

    private val cardRadius: Float get() = mode.shape.card.toFloat()
    private val fieldRadius: Float get() = if (mode.shape.pill) 999f else mode.shape.field.toFloat()

    init {
        isFillViewport = true
        setBackgroundColor(pageBackground)
        addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        build()
    }

    fun build() {
        column.removeAllViews()
        setBackgroundColor(pageBackground)
        val inset = dp(if (ios) 16f else 18f)
        column.setPadding(inset, dp(8f), inset, dp(28f))

        if (ios) buildIos() else buildGeneric()
    }

    // ── xOS: iOS Settings, row for row ──────────────────────────────────────────────────────────

    private fun buildIos() {
        column.addView(TextView(context).apply {
            text = "Controller Mapping"
            textSize = 30f
            setTextColor(textColour)
            setTypeface(Typeface.create("sans-serif", Typeface.BOLD))
            setPadding(dp(2f), dp(12f), dp(2f), dp(2f))
        })
        column.addView(TextView(context).apply {
            text = "What a headset control does to the device in a stereoscopic wireless display. " +
                "In landscape the left stick drives the left half of that screen and the right stick " +
                "the right half; in portrait both sticks scroll."
            textSize = 12f
            setTextColor(muted)
            setPadding(dp(2f), dp(2f), dp(2f), dp(6f))
        })

        header("Headset controls")
        val map = StereoscopyStore.map()
        val inputs = Stereoscopy.ControllerInput.entries
        column.addView(group { card ->
            inputs.forEachIndexed { index, input ->
                addRow(card, rowIos(input, map), separator = index < inputs.lastIndex)
            }
        })

        header("A map of your own")
        column.addView(group { card ->
            addRow(
                card,
                actionRowIos("New custom action", "Kotlin or Python, sent to a paired device") {
                    onEditCustomAction("custom_" + System.currentTimeMillis().toString(36))
                },
                separator = true,
            )
            addRow(
                card,
                actionRowIos("Reset to defaults", "Every control back to Prism's own map", destructive) {
                    StereoscopyStore.reset()
                    build()
                    toast("Controller map reset")
                },
                separator = false,
            )
        })

        val custom = StereoscopyStore.actions()
        if (custom.isNotEmpty()) {
            header("Custom actions")
            column.addView(group { card ->
                custom.forEachIndexed { index, action ->
                    addRow(
                        card,
                        actionRowIos(action.name, action.language.label + " · tap to edit") {
                            onEditCustomAction(action.id)
                        },
                        separator = index < custom.lastIndex,
                    )
                }
            })
        } else {
            footer(
                "No custom actions yet. A custom action is Kotlin or Python that runs on the device " +
                    "you are controlling — sent only to a device you have paired with.",
            )
        }

        footer(
            if (StereoscopicRuntime.accessibilityAvailable()) {
                "Accessibility is on: taps, swipes and Back/Home reach the app in front."
            } else {
                "Accessibility is off, so taps, swipes and Back/Home cannot reach other apps. " +
                    "Media, volume and Prism's own pages still work."
            },
            if (StereoscopicRuntime.accessibilityAvailable()) muted else mode.palette.destructive.toInt(),
        )
    }

    private fun rowIos(input: Stereoscopy.ControllerInput, map: Stereoscopy.ControllerMap): View {
        val binding = map.binding(input)
        val label = valueLabel(binding.action)
        val annotated = if (
            input == Stereoscopy.ControllerInput.META && binding.action !is Stereoscopy.ActionRef.None
        ) "System button · not delivered on Horizon OS" else label
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44f)
            setPadding(dp(16f), dp(6f), dp(12f), dp(6f))
            isClickable = true
            isFocusable = true
            setOnClickListener { pick(input, map) }
            addView(TextView(context).apply {
                text = input.label
                textSize = 16f
                setTextColor(textColour)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                text = annotated
                textSize = 15f
                setTextColor(muted)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
                rightMargin = dp(6f)
            })
            addView(TextView(context).apply {
                text = "›"
                textSize = 20f
                setTextColor(mode.palette.faint.toInt())
            })
        }
    }

    private fun actionRowIos(title: String, subtitle: String, tint: Int = accent, onClick: () -> Unit): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44f)
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = title
                    textSize = 16f
                    setTextColor(tint)
                })
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(muted)
                    setPadding(0, dp(1f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                text = "›"
                textSize = 20f
                setTextColor(mode.palette.faint.toInt())
            })
        }

    // ── Every other theme: the same rows on the theme's own material ────────────────────────────

    private fun buildGeneric() {
        column.addView(TextView(context).apply {
            text = "Controller mapping"
            textSize = 22f
            setTextColor(textColour)
            setTypeface(typeface, Typeface.BOLD)
        })
        column.addView(TextView(context).apply {
            text = "What a headset control does to the device in a stereoscopic wireless display. " +
                "In landscape the left stick drives the left half of that screen and the right stick " +
                "the right half; in portrait both sticks scroll."
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(6f), 0, dp(14f))
        })

        val map = StereoscopyStore.map()
        for (input in Stereoscopy.ControllerInput.entries) {
            column.addView(row(input, map))
        }

        column.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16f), 0, 0)
            addView(actionButton("New custom action", filled = true) {
                onEditCustomAction("custom_" + System.currentTimeMillis().toString(36))
            })
            addView(actionButton("Reset defaults", filled = false) {
                StereoscopyStore.reset()
                build()
                toast("Controller map reset")
            })
        })

        val custom = StereoscopyStore.actions()
        column.addView(TextView(context).apply {
            text = if (custom.isEmpty()) {
                "No custom actions yet. A custom action is Kotlin or Python that runs on the device " +
                    "you are controlling — sent only to a device you have paired with."
            } else {
                "Custom actions: " + custom.joinToString { it.name }
            }
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(14f), 0, 0)
        })
        for (action in custom) {
            column.addView(actionButton(action.name + "  (" + action.language.label + ")", filled = false) {
                onEditCustomAction(action.id)
            })
        }

        column.addView(TextView(context).apply {
            text = if (StereoscopicRuntime.accessibilityAvailable()) {
                "Accessibility is on: taps, swipes and Back/Home reach the app in front."
            } else {
                "Accessibility is off, so taps, swipes and Back/Home cannot reach other apps. " +
                    "Media, volume and Prism's own pages still work."
            }
            textSize = 11f
            setTextColor(if (StereoscopicRuntime.accessibilityAvailable()) muted else destructive)
            setPadding(0, dp(16f), 0, 0)
        })
    }

    private fun row(input: Stereoscopy.ControllerInput, map: Stereoscopy.ControllerMap): View {
        val binding = map.binding(input)
        val label = valueLabel(binding.action)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = rounded(card, cardRadius).apply {
                if (mode.shape.border > 0) setStroke(dp(mode.shape.border.toFloat()), divider)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { pick(input, map) }
            addView(TextView(context).apply {
                text = input.label
                textSize = 15f
                setTextColor(textColour)
            })
            addView(TextView(context).apply {
                text = label + (if (input == Stereoscopy.ControllerInput.META && binding.action !is Stereoscopy.ActionRef.None) {
                    " · the system button is not delivered to apps on Horizon OS"
                } else "")
                textSize = 12f
                setTextColor(muted)
                setPadding(0, dp(2f), 0, 0)
            })
        }.also { view ->
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            params.bottomMargin = dp(7f)
            view.layoutParams = params
        }
    }

    // ── The picker ──────────────────────────────────────────────────────────────────────────────

    /**
     * The action picker.
     *
     * A search field is the whole feature at 138 entries: scrolling a list to find "Back" is how a
     * mapping screen ends up unused. Under xOS the sheet is the iOS shape — grouped card, rounded
     * search field, hairline rows with a checkmark on the current binding, blue Cancel — and under
     * every other theme it is the same list on that theme's card and field shape.
     */
    private fun pick(input: Stereoscopy.ControllerInput, map: Stereoscopy.ControllerMap) {
        val actions = Stereoscopy.ACTIONS
        val custom = StereoscopyStore.actions()
        val entries = ArrayList<String>()
        val groups = ArrayList<String>()
        val refs = ArrayList<Stereoscopy.ActionRef>()
        entries += "Nothing"
        groups += ""
        refs += Stereoscopy.ActionRef.None
        for (action in actions) {
            entries += action.label
            groups += action.group
            refs += Stereoscopy.ActionRef.Prebuilt(action.id)
        }
        for (action in custom) {
            entries += action.name
            groups += "Custom · " + action.language.label
            refs += Stereoscopy.ActionRef.Custom(action.id)
        }
        val bound = map.binding(input).action

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, if (ios) 14f else cardRadius)
            setPadding(dp(if (ios) 12f else 14f), dp(14f), dp(if (ios) 12f else 14f), dp(10f))
        }

        sheet.addView(TextView(context).apply {
            text = "What does ${input.label} do?"
            textSize = if (ios) 18f else 16f
            setTextColor(textColour)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4f), 0, dp(4f), dp(10f))
        })

        // The search field: a filled rounded field in the theme's own field shape.
        val search = EditText(context).apply {
            hint = "Search actions"
            setSingleLine()
            textSize = 15f
            setTextColor(textColour)
            setHintTextColor(muted)
            background = rounded(raised, fieldRadius)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        sheet.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8f)
        })

        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroller = ScrollView(context).apply {
            isFillViewport = false
            addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        sheet.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340f).toInt()))

        val canvas = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.getMetrics(canvas)
        val rowHeight = dp(46f)

        fun render(query: String) {
            list.removeAllViews()
            var shown = 0
            for (index in entries.indices) {
                if (query.isNotEmpty() && !entries[index].contains(query, ignoreCase = true)) continue
                val selected = refs[index] == bound
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = rowHeight
                    setPadding(dp(12f), 0, dp(12f), 0)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        apply(input, map, refs[index])
                    }
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(context).apply {
                            text = entries[index]
                            textSize = 15f
                            setTextColor(if (ios && selected) accent else textColour)
                        })
                        if (groups[index].isNotEmpty()) addView(TextView(context).apply {
                            text = groups[index]
                            textSize = 11f
                            setTextColor(muted)
                            setPadding(0, dp(1f), 0, 0)
                        })
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (selected) addView(TextView(context).apply {
                        text = "✓"
                        textSize = 17f
                        setTextColor(accent)
                    })
                }
                // A hairline between candidates, inset like an iOS grouped table.
                if (shown > 0) list.addView(hairline(dp(12f)))
                list.addView(row)
                shown++
            }
            if (shown == 0) list.addView(TextView(context).apply {
                text = "No action matches \"$query\"."
                textSize = 13f
                setTextColor(muted)
                setPadding(dp(12f), dp(18f), dp(12f), dp(18f))
            })
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = render(s?.toString().orEmpty())
            override fun afterTextChanged(s: Editable?) = Unit
        })
        render("")

        sheet.addView(TextView(context).apply {
            text = "Cancel"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(accent)
            setPadding(0, dp(12f), 0, dp(8f))
            isClickable = true
            isFocusable = true
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        dialog.setContentView(sheet)
        dialog.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setLayout(
                (canvas.widthPixels * 0.92f).toInt().coerceAtMost(dp(520f)),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            window.setDimAmount(0.4f)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        dialog.show()
        // Every theme but xOS gets the shared dialog chrome as well, so a themed dialog's outline and
        // corner treatment match the rest of the app. xOS keeps the sheet it just built: its own
        // inset-grouped shape is the look, and the generic treatment would add a card inside a card.
        if (!ios) runCatching { ThemeSkin.apply(dialog) }
    }

    private fun apply(input: Stereoscopy.ControllerInput, map: Stereoscopy.ControllerMap, ref: Stereoscopy.ActionRef) {
        StereoscopyStore.save(map.with(input, ref))
        build()
        toast("${input.label} → ${valueLabel(ref)}")
    }

    // ── Shared pieces ───────────────────────────────────────────────────────────────────────────

    private fun valueLabel(ref: Stereoscopy.ActionRef): String = when (ref) {
        is Stereoscopy.ActionRef.None -> "Nothing"
        is Stereoscopy.ActionRef.Prebuilt -> Stereoscopy.action(ref.id)?.label ?: ref.id
        is Stereoscopy.ActionRef.Custom -> StereoscopyStore.action(ref.id)?.name ?: "Custom action"
    }

    private fun header(title: String) {
        column.addView(TextView(context).apply {
            text = if (mode.typography.uppercaseHeaders) title.uppercase() else title
            textSize = 13f
            setTextColor(muted)
            letterSpacing = 0.02f
            setPadding(dp(4f), dp(18f), dp(4f), dp(7f))
        })
    }

    private fun footer(message: String, tint: Int = muted) {
        column.addView(TextView(context).apply {
            text = message
            textSize = 12f
            setTextColor(tint)
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(dp(4f), dp(10f), dp(4f), 0)
        })
    }

    /** An inset grouped card: rows separated by hairlines, all inside one rounded surface. */
    private inline fun group(build: (LinearLayout) -> Unit): LinearLayout {
        val cardView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, cardRadius).apply {
                if (mode.shape.border > 0) setStroke(dp(mode.shape.border.toFloat()), divider)
            }
            clipToOutline = true
        }
        build(cardView)
        return cardView
    }

    private fun addRow(cardView: LinearLayout, row: View, separator: Boolean = true) {
        cardView.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (separator) cardView.addView(hairline(dp(16f)))
    }

    private fun hairline(inset: Int): View = View(context).apply {
        setBackgroundColor(divider)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)).apply {
            leftMargin = inset
        }
    }

    private fun actionButton(text: String, filled: Boolean, onClick: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        textSize = 13f
        gravity = Gravity.CENTER
        setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
        setTextColor(if (filled) onAccent else accent)
        background = rounded(if (filled) accent else Color.TRANSPARENT, if (mode.shape.pill) 999f else mode.shape.button.toFloat()).apply {
            if (!filled) setStroke(dp(maxOf(mode.shape.border, 1).toFloat()), divider)
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { rightMargin = dp(8f) }
    }

    private fun rounded(fill: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    private fun dp(value: Float): Int = (value * context.resources.displayMetrics.density).toInt()
}

/**
 * The phone's host for [ControllerMapPage], opened from Settings → Other, from the wireless display
 * screen, and from anywhere else that wants the map. The headset hosts the same page in a panel, and
 * the desktop has its own window over the same catalogue.
 */
class ControllerMapActivity : Activity() {

    companion object {
        const val EXTRA_CUSTOM_ACTION = "prism.stereo.custom_action"

        fun intent(context: Context): Intent = Intent(context, ControllerMapActivity::class.java)
    }

    private var page: ControllerMapPage? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Controller mapping"
        val root = page ?: ControllerMapPage(this) { id -> openCustomAction(id) }.also { page = it }
        setContentView(root)
    }

    private fun openCustomAction(id: String) {
        startActivity(
            Intent(this, CustomActionActivity::class.java)
                .putExtra(EXTRA_CUSTOM_ACTION, id),
        )
    }

    override fun onResume() {
        super.onResume()
        // A custom action saved (or deleted) in the editor changes what the rows say, so the page is
        // rebuilt on the way back rather than showing a name that no longer exists. The rebuild also
        // picks up a theme the user changed while they were away.
        page?.build()
    }
}
