package com.prism.launcher.circuits

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.prism.launcher.nora.IosUi

/**
 * The programmable-component layout. It is a separate window rather than a dialog so the code
 * editor gets the full viewport and the keyboard does not resize a popup that is already floating
 * above a breadboard.
 */
class CircuitProgramActivity : Activity() {

    companion object {
        const val EXTRA_TYPE_ID = "circuit.type_id"
        const val EXTRA_TYPE_NAME = "circuit.type_name"
        const val EXTRA_PART = "circuit.part"
        const val EXTRA_ICON = "circuit.icon"
        const val EXTRA_CATEGORY = "circuit.category"
    }

    private lateinit var component: CircuitComponent
    private lateinit var editor: EditText
    private lateinit var language: Spinner
    private var currentLanguage = CircuitProgramLanguage.C
    private val draft = mutableMapOf<CircuitProgramLanguage, String>()
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        component = componentFromIntent()
        window.statusBarColor = Color.rgb(14, 22, 19)
        window.navigationBarColor = Color.rgb(14, 22, 19)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(14, 22, 19))
        }
        root.addView(topBar())
        root.addView(componentLine())
        editor = EditText(this).apply {
            setText(CircuitProgramStore.source(component, currentLanguage))
            textSize = 13f
            setTextColor(Color.rgb(211, 235, 222))
            setHintTextColor(Color.rgb(113, 139, 125))
            setBackgroundColor(Color.rgb(8, 16, 12))
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            isSingleLine = false
            setHorizontallyScrolling(false)
            minLines = 18
            setOnFocusChangeListener { _, _ -> saveDraft() }
        }
        root.addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val hint = TextView(this).apply {
            text = "The program is saved with this part. It runs when the part is powered."
            textSize = 10.5f
            setTextColor(Color.rgb(124, 155, 139))
            setPadding(dp(16f), dp(8f), dp(16f), dp(9f))
        }
        root.addView(hint)
        setContentView(root)
        language.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (loading) return
                val next = CircuitProgramLanguage.entries[position]
                if (next == currentLanguage) return
                saveDraft()
                currentLanguage = next
                loading = true
                editor.setText(draft[next] ?: CircuitProgramStore.source(component, next))
                loading = false
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun topBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(7f), dp(8f), dp(7f))
            setBackgroundColor(Color.rgb(22, 33, 27))
        }
        val back = TextView(this).apply {
            text = "‹ Circuits"
            textSize = 13f
            setTextColor(Color.rgb(145, 224, 190))
            setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
            isClickable = true
            setOnClickListener { finishWithSave() }
        }
        bar.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        language = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@CircuitProgramActivity,
                android.R.layout.simple_spinner_dropdown_item,
                CircuitProgramLanguage.entries.map { it.label },
            )
            setSelection(CircuitProgramLanguage.C.ordinal)
            setPadding(0, 0, 0, 0)
            background = GradientDrawable().apply {
                setColor(Color.rgb(32, 49, 40))
                cornerRadius = dp(8f).toFloat()
            }
        }
        bar.addView(language, LinearLayout.LayoutParams(0, dp(38f), 1f).apply {
            marginStart = dp(8f)
            marginEnd = dp(8f)
        })

        val save = TextView(this).apply {
            text = "Save"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(12, 29, 22))
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = GradientDrawable().apply {
                setColor(Color.rgb(124, 226, 187))
                cornerRadius = dp(8f).toFloat()
            }
            isClickable = true
            setOnClickListener { finishWithSave() }
        }
        bar.addView(save)
        return bar
    }

    private fun componentLine(): TextView = TextView(this).apply {
        text = "${component.icon}  ${component.name}  ·  ${component.typeName}"
        textSize = 11f
        setTextColor(Color.rgb(165, 195, 179))
        setPadding(dp(16f), dp(8f), dp(16f), dp(9f))
        maxLines = 2
        setBackgroundColor(Color.rgb(18, 28, 23))
    }

    private fun saveDraft() {
        if (::editor.isInitialized) draft[currentLanguage] = editor.text.toString()
    }

    private fun finishWithSave() {
        saveDraft()
        CircuitProgramStore.saveAll(component, draft)
        finish()
    }

    @Deprecated("The activity API still calls this for the system back gesture on older devices.")
    override fun onBackPressed() {
        finishWithSave()
    }

    private fun componentFromIntent(): CircuitComponent {
        val category = runCatching {
            CircuitCategory.valueOf(intent.getStringExtra(EXTRA_CATEGORY).orEmpty())
        }.getOrDefault(CircuitCategory.DIGITAL)
        return CircuitComponent(
            typeId = intent.getStringExtra(EXTRA_TYPE_ID).orEmpty(),
            typeName = intent.getStringExtra(EXTRA_TYPE_NAME).orEmpty(),
            name = intent.getStringExtra(EXTRA_PART).orEmpty(),
            icon = intent.getStringExtra(EXTRA_ICON).orEmpty().ifBlank { category.glyph },
            programmable = true,
            category = category,
        )
    }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()
}
