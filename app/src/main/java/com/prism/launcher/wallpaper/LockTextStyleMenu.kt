package com.prism.launcher.wallpaper

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.TextWatcher
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismDialogs

/**
 * The style menu a text widget opens in the wallpaper editor: font, colour (swatches or a hex code),
 * bold, italic and underline. Every change applies immediately through [onChange], which saves the
 * layout -- so the preview and the lock screen both show it as soon as it is picked.
 */
object LockTextStyleMenu {

    fun show(context: Context, start: LockWidget, onChange: (LockWidget) -> Unit) {
        var current = start
        fun update(next: LockWidget) {
            current = next
            onChange(next)
        }

        val dp = { v: Float -> IosUi.dp(context, v) }
        val label = IosUi.label(context)
        val muted = IosUi.secondaryLabel(context)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }
        fun caption(text: String) = TextView(context).apply {
            this.text = text
            textSize = 13f
            setTextColor(muted)
            setPadding(0, dp(10f), 0, dp(4f))
        }

        // ── Font ──────────────────────────────────────────────────────────
        val fonts = LockTextStyle.choices(context)
        val fontSpinner = Spinner(context)
        fontSpinner.adapter = object : ArrayAdapter<LockTextStyle.Choice>(context, android.R.layout.simple_spinner_item, fonts) {
            private fun dress(view: View, position: Int): View = (view as TextView).apply {
                text = fonts[position].label
                // Each name in its own face, so the list is a preview rather than a list of names.
                typeface = LockTextStyle.typeface(fonts[position].spec) ?: Typeface.DEFAULT
                textSize = 16f
                setTextColor(label)
                setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
            }
            override fun getView(position: Int, convertView: View?, parent: ViewGroup) = dress(super.getView(position, convertView, parent), position)
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup) = dress(super.getDropDownView(position, convertView, parent), position)
        }
        fontSpinner.setSelection(fonts.indexOfFirst { it.spec == current.font }.coerceAtLeast(0), false)
        column.addView(caption("Font"))
        column.addView(fontSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ── Colour: swatches and a hex code ───────────────────────────────
        val colors = LockTextStyle.COLORS
        val colorRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val colorSpinner = Spinner(context)
        colorSpinner.adapter = object : ArrayAdapter<Pair<String, Int?>>(context, android.R.layout.simple_spinner_item, colors) {
            private fun dress(view: View, position: Int): View = (view as TextView).apply {
                val (name, color) = colors[position]
                text = name
                textSize = 16f
                setTextColor(label)
                compoundDrawablePadding = dp(10f)
                setCompoundDrawablesRelative(GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color ?: 0x00000000)
                    setStroke(dp(1f), muted)
                    setSize(dp(18f), dp(18f))
                    setBounds(0, 0, dp(18f), dp(18f))
                }, null, null, null)
                setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
            }
            override fun getView(position: Int, convertView: View?, parent: ViewGroup) = dress(super.getView(position, convertView, parent), position)
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup) = dress(super.getDropDownView(position, convertView, parent), position)
        }
        colorSpinner.setSelection(colors.indexOfFirst { it.second == current.color }.coerceAtLeast(0), false)
        val hexField = EditText(context).apply {
            hint = "#RRGGBB"
            setText(current.color?.let(LockTextStyle::hex) ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            textSize = 15f
            setTextColor(label)
            setHintTextColor(muted)
            isSingleLine = true
        }
        colorRow.addView(colorSpinner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        colorRow.addView(hexField, LinearLayout.LayoutParams(dp(120f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        column.addView(caption("Colour"))
        column.addView(colorRow)

        // ── Bold, italic, underline ───────────────────────────────────────
        val toggles = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14f), 0, dp(6f)) }
        fun toggle(text: CharSequence, style: Int, on: () -> Boolean, flip: () -> Unit): TextView = TextView(context).apply {
            this.text = text
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(label)
            setTypeface(typeface, style)
            contentDescription = when (style) { Typeface.BOLD -> "Bold"; Typeface.ITALIC -> "Italic"; else -> "Underline" }
            fun paint() {
                // PRESSED READS AS GREY: the button keeps a grey fill while its style is on.
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(if (on()) 0x558E8E93 else 0x00000000)
                    setStroke(dp(1f), if (on()) 0xFF8E8E93.toInt() else muted and 0x55FFFFFF)
                }
                isSelected = on()
            }
            paint()
            setOnClickListener { flip(); paint() }
        }
        val underlined = SpannableString("U").apply { setSpan(UnderlineSpan(), 0, 1, 0) }
        listOf(
            toggle("B", Typeface.BOLD, { current.bold }) { update(current.copy(bold = !current.bold)) },
            toggle("I", Typeface.ITALIC, { current.italic }) { update(current.copy(italic = !current.italic)) },
            toggle(underlined, Typeface.NORMAL, { current.underline }) { update(current.copy(underline = !current.underline)) },
        ).forEach { button ->
            toggles.addView(button, LinearLayout.LayoutParams(dp(48f), dp(44f)).apply { marginEnd = dp(10f) })
        }
        column.addView(toggles)

        // Listeners last, so setting the initial selections does not count as a change.
        var syncing = false
        fontSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (fonts[position].spec != current.font) update(current.copy(font = fonts[position].spec))
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        colorSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (syncing) return
                val color = colors[position].second
                if (color != current.color) {
                    update(current.copy(color = color))
                    syncing = true
                    hexField.setText(color?.let(LockTextStyle::hex) ?: "")
                    syncing = false
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        hexField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (syncing) return
                val color = LockTextStyle.parseHex(s?.toString().orEmpty()) ?: return
                if (color != current.color) update(current.copy(color = color))
                // The swatch follows when the code is one of them; otherwise it stays where it was.
                val swatch = colors.indexOfFirst { it.second == color }
                if (swatch >= 0 && colorSpinner.selectedItemPosition != swatch) {
                    syncing = true
                    colorSpinner.setSelection(swatch, false)
                    syncing = false
                }
            }
        })

        val dialog = PrismDialogs.Builder(context)
            .setTitle("${start.label} text")
            .setView(column)
            .setPositiveButton("Done", null)
            .create()
        // Docked at the bottom without dimming: the preview above shows every change as it is made.
        dialog.window?.let { window ->
            window.setDimAmount(0f)
            window.setGravity(Gravity.BOTTOM)
        }
        dialog.show()
    }
}
