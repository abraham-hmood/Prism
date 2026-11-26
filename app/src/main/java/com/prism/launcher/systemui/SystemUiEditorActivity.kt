package com.prism.launcher.systemui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismThemeSpec
import com.prism.launcher.theme.PrismThemes
import com.prism.launcher.theme.ThemePreviewView
import com.prism.launcher.theme.ThemeSystemUiSpec
import com.prism.launcher.theme.SystemUiPresets

/**
 * Designs the four system surfaces for the active theme.
 *
 * The light and dark modes share the surface vocabulary (the host is one overlay, switched by the
 * device appearance) but resolve their colours from their own palettes. Saving a built-in creates a
 * user copy, the same rule the rest of the theme editor follows.
 */
class SystemUiEditorActivity : PrismBaseActivity() {

    private lateinit var draft: PrismThemeSpec
    private lateinit var preview: ThemePreviewView
    private lateinit var navPreview: NavBarPreviewView
    private lateinit var root: FrameLayout
    private val refreshers = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        draft = PrismThemes.find(PrismThemes.active().id) ?: PrismThemes.create()
        root = FrameLayout(this).apply {
            setBackgroundColor(IosUi.groupedBackground(this@SystemUiEditorActivity))
        }
        setContentView(root)
        build()
    }

    private fun build() {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(38f))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(14f), dp(16f), dp(4f))
        }
        header.addView(TextView(this).apply {
            text = "‹"
            textSize = 30f
            setTextColor(IosUi.label(this@SystemUiEditorActivity))
            setPadding(0, 0, dp(14f), 0)
            setOnClickListener { finish() }
        })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@SystemUiEditorActivity).apply {
                text = "System surfaces"
                textSize = 26f
                paint.isFakeBoldText = true
                setTextColor(IosUi.label(this@SystemUiEditorActivity))
            })
            addView(TextView(this@SystemUiEditorActivity).apply {
                text = PrismThemes.active().name + " · volume, shade, controls and navigation"
                textSize = 12f
                setTextColor(IosUi.secondaryLabel(this@SystemUiEditorActivity))
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = "Save"
            textSize = 14f
            paint.isFakeBoldText = true
            setTextColor(IosUi.accent(this@SystemUiEditorActivity))
            setPadding(dp(14f), dp(10f), dp(2f), dp(10f))
            setOnClickListener { save() }
        })
        column.addView(header)

        preview = ThemePreviewView(this).apply {
            theme = draft
            dark = IosUi.isDark(this@SystemUiEditorActivity)
            scene = 4
        }
        column.addView(preview, LinearLayout.LayoutParams(
            dp(200f),
            dp(270f),
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(4f)
        })

        column.addView(section("VOLUME"))
        column.addView(optionRow(
            "Slider shape",
            listOf(
                "iOS capsule" to "ios",
                "Capsule" to "capsule",
                "Bar" to "bar",
                "Terminal" to "terminal",
                "Segments" to "segment",
                "Chunky" to "chunky",
            ),
            { draft.dark.systemUi.volumeStyle },
            { value -> update { it.copy(volumeStyle = value) } },
        ))
        column.addView(optionRow(
            "Reach from",
            listOf("Left edge" to "start", "Right edge" to "end"),
            { draft.dark.systemUi.volumeSide },
            { value -> update { it.copy(volumeSide = value) } },
        ))

        column.addView(section("NOTIFICATION SHADE"))
        column.addView(optionRow(
            "Composition",
            listOf(
                "Liquid glass" to "glass",
                "Cards" to "cards",
                "Tiles" to "tiles",
                "Terminal" to "terminal",
                "Paper" to "paper",
                "Grid" to "grid",
                "Clay" to "clay",
            ),
            { draft.dark.systemUi.shadeStyle },
            { value -> update { it.copy(shadeStyle = value) } },
        ))
        column.addView(optionRow(
            "Open with",
            listOf("Top swipe" to "top", "Bottom swipe" to "bottom", "None" to "none"),
            { draft.dark.systemUi.shadeEdge },
            { value -> update { it.copy(shadeEdge = value) } },
        ))

        column.addView(section("QUICK CONTROLS"))
        column.addView(optionRow(
            "Composition",
            listOf(
                "Grouped" to "grouped",
                "Tiles" to "tiles",
                "Circles" to "circles",
                "Terminal" to "terminal",
                "Clay" to "clay",
                "Grid" to "grid",
            ),
            { draft.dark.systemUi.quickStyle },
            { value -> update { it.copy(quickStyle = value) } },
        ))
        column.addView(optionRow(
            "Open with",
            listOf("Bottom swipe" to "bottom", "Top swipe" to "top", "None" to "none"),
            { draft.dark.systemUi.quickEdge },
            { value -> update { it.copy(quickEdge = value) } },
        ))
        column.addView(optionRow(
            "Columns",
            listOf("3" to "3", "4" to "4", "5" to "5"),
            { draft.dark.systemUi.quickColumns.toString() },
            { value -> update { it.copy(quickColumns = value.toIntOrNull() ?: 4) } },
        ))

        column.addView(section("NAVIGATION BAR"))
        navPreview = NavBarPreviewView(this).apply {
            mode = draft.dark
        }
        column.addView(navPreview, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(58f),
        ).apply {
            leftMargin = dp(16f)
            rightMargin = dp(16f)
            topMargin = dp(4f)
            bottomMargin = dp(4f)
        })
        column.addView(optionRow(
            "Icon language",
            NAV_STYLE_LABELS,
            { draft.dark.systemUi.navStyle },
            { value -> update { it.copy(navStyle = value) } },
        ))
        column.addView(optionRow(
            "Glyph tint",
            NAV_TINT_LABELS,
            { draft.dark.systemUi.navTint },
            { value -> update { it.copy(navTint = value) } },
        ))
        column.addView(sliderRow(
            "Bar opacity",
            30,
            100,
            { draft.dark.systemUi.navOpacity },
        ) { value -> update { it.copy(navOpacity = value) } })
        column.addView(toggleRow(
            "Active glow",
            draft.dark.systemUi.navGlow,
        ) { value -> update { it.copy(navGlow = value) } })
        column.addView(TextView(this).apply {
            text = "The bar is drawn above apps in kiosk mode and in the overlay shell. Back, Home " +
                "and Recents use Android's own actions; in kiosk, Recents falls back to the app " +
                "drawer when the system overview is disabled."
            textSize = 11f
            setTextColor(IosUi.tertiaryLabel(this@SystemUiEditorActivity))
            setPadding(dp(18f), dp(6f), dp(18f), dp(4f))
        })

        column.addView(section("MATERIAL"))
        column.addView(sliderRow(
            "Surface opacity",
            30,
            100,
            { draft.dark.systemUi.surfaceOpacity },
        ) { value -> update { it.copy(surfaceOpacity = value) } })
        column.addView(sliderRow(
            "Corner radius",
            0,
            40,
            { draft.dark.systemUi.corner },
        ) { value -> update { it.copy(corner = value) } })
        column.addView(toggleRow(
            "Colour from wallpaper",
            draft.dark.systemUi.accentFromWallpaper,
        ) { value -> update { it.copy(accentFromWallpaper = value) } })
        column.addView(toggleRow(
            "Show edge grabber",
            draft.dark.systemUi.showHandle,
        ) { value -> update { it.copy(showHandle = value) } })
        column.addView(toggleRow(
            "Haptic steps",
            draft.dark.systemUi.haptic,
        ) { value -> update { it.copy(haptic = value) } })

        column.addView(TextView(this).apply {
            text = "The shade and controls are drawn by Prism's kiosk shell. Android's own panels " +
                "remain until device owner and kiosk mode are enabled."
            textSize = 11f
            setTextColor(IosUi.tertiaryLabel(this@SystemUiEditorActivity))
            setPadding(dp(18f), dp(22f), dp(18f), dp(4f))
        })
        column.addView(action("Open kiosk setup") {
            startActivity(Intent(this, SystemUiSetupActivity::class.java))
        })

        scroll.addView(column, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ))
        root.addView(scroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        refreshAll()
    }

    private fun update(transform: (ThemeSystemUiSpec) -> ThemeSystemUiSpec) {
        draft = draft.copy(
            light = draft.light.copy(systemUi = SystemUiPresets.normalize(transform(draft.light.systemUi))),
            dark = draft.dark.copy(systemUi = SystemUiPresets.normalize(transform(draft.dark.systemUi))),
        )
        preview.theme = draft
        if (::navPreview.isInitialized) navPreview.mode = draft.dark
        refreshers.forEach { it() }
    }

    private fun refreshAll() {
        refreshers.forEach { it() }
        preview.theme = draft
        if (::navPreview.isInitialized) navPreview.mode = draft.dark
    }

    private fun optionRow(
        title: String,
        options: List<Pair<String, String>>,
        current: () -> String,
        apply: (String) -> Unit,
    ): View {
        val wrapper = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrapper.addView(TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(this@SystemUiEditorActivity))
            setPadding(dp(18f), dp(8f), dp(18f), dp(5f))
        })
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(18f), 0, dp(18f), 0)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = mutableListOf<Pair<TextView, String>>()
        options.forEach { (label, value) ->
            val chip = chip(label)
            chip.setOnClickListener {
                apply(value)
                refreshers.forEach { it() }
            }
            chips += chip to value
            row.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = dp(6f) })
        }
        val paint = {
            chips.forEach { (view, value) -> paintChip(view, value == current()) }
        }
        refreshers += paint
        scroll.addView(row)
        wrapper.addView(scroll)
        paint()
        return wrapper
    }

    private fun sliderRow(
        title: String,
        minimum: Int,
        maximum: Int,
        current: () -> Int,
        apply: (Int) -> Unit,
    ): View {
        val wrapper = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(12f), dp(18f), 0)
        }
        head.addView(TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(this@SystemUiEditorActivity))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val valueView = TextView(this).apply {
            textSize = 12f
            setTextColor(IosUi.tertiaryLabel(this@SystemUiEditorActivity))
        }
        head.addView(valueView)
        wrapper.addView(head)
        val bar = SeekBar(this).apply {
            max = maximum - minimum
            progress = (current() - minimum).coerceIn(0, max)
            progressTintList = ColorStateList.valueOf(IosUi.accent(this@SystemUiEditorActivity))
            thumbTintList = ColorStateList.valueOf(IosUi.accent(this@SystemUiEditorActivity))
            setPadding(dp(18f), dp(4f), dp(18f), dp(2f))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    apply(minimum + progress)
                    valueView.text = (minimum + progress).toString()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        val paint = { valueView.text = current().toString() }
        refreshers += paint
        paint()
        wrapper.addView(bar)
        return wrapper
    }

    private fun toggleRow(title: String, checked: Boolean, apply: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(8f), dp(18f), dp(8f))
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(IosUi.label(this@SystemUiEditorActivity))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = Switch(this).apply {
            isChecked = checked
            buttonTintList = ColorStateList.valueOf(IosUi.accent(this@SystemUiEditorActivity))
            setOnCheckedChangeListener { _, value -> apply(value) }
        }
        row.addView(toggle)
        return row
    }

    private fun chip(value: String): TextView = TextView(this).apply {
        text = value
        textSize = 12f
        gravity = Gravity.CENTER
        setPadding(dp(13f), dp(8f), dp(13f), dp(8f))
        isClickable = true
    }

    private fun paintChip(view: TextView, selected: Boolean) {
        view.background = GradientDrawable().apply {
            setColor(if (selected) IosUi.accent(this@SystemUiEditorActivity) else IosUi.fill(this@SystemUiEditorActivity))
            cornerRadius = dp(11f).toFloat()
        }
        view.setTextColor(
            if (selected) IosUi.palette(this@SystemUiEditorActivity).onAccent.toInt()
            else IosUi.secondaryLabel(this@SystemUiEditorActivity)
        )
        view.paint.isFakeBoldText = selected
    }

    private fun section(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 11f
        letterSpacing = 0.09f
        paint.isFakeBoldText = true
        setTextColor(IosUi.tertiaryLabel(this@SystemUiEditorActivity))
        setPadding(dp(18f), dp(24f), dp(18f), dp(4f))
    }

    private fun action(label: String, action: () -> Unit): View {
        val button = IosUi.tintedButton(this, label)
        button.setOnClickListener { action() }
        return button.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(16f)
                rightMargin = dp(16f)
                topMargin = dp(8f)
            }
        }
    }

    private fun save() {
        val saved = PrismThemes.save(draft).getOrElse {
            toast(it.message ?: "The theme could not be saved.")
            return
        }
        PrismThemes.select(saved.id)
        toast("System surfaces saved to " + saved.name + ".")
        setResult(RESULT_OK)
        finish()
    }

    private fun dp(value: Float): Int = IosUi.dp(this, value)

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
