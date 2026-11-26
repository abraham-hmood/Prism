package com.prism.launcher.science

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.nora.IosUi

/**
 * The string-theory lessons: six guided lessons, each a few steps. A step leads with a picture
 * and an analogy; the mathematics sits behind a "Show me the math" switch for anyone who wants it.
 * The honest note stays on screen the whole time.
 */
class StringLessonsPanel(context: Context) : LinearLayout(context) {

    private val view3d = Scene3DView(context)
    private val chips = LinearLayout(context)
    private val heading = TextView(context)
    private val body = TextView(context)
    private val math = TextView(context)
    private val mathToggle = TextView(context)
    private val progress = TextView(context)
    private val play = TextView(context)
    private val prev = TextView(context)
    private val next = TextView(context)

    private var lesson = 0
    private var step = 0
    private var showMath = false

    private fun dp(v: Float) = IosUi.dp(context, v)

    init {
        orientation = VERTICAL
        setBackgroundColor(IosUi.groupedBackground(context))

        chips.orientation = HORIZONTAL
        chips.setPadding(dp(8f), dp(8f), dp(8f), dp(4f))
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        StringTheory.LESSONS.forEachIndexed { i, l ->
            chips.addView(chip(l.title) { lesson = i; step = 0; render() })
        }

        view3d.caption = "Drag to turn · pinch to zoom"
        addView(view3d, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.15f))

        val text = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        }
        heading.textSize = 19f
        heading.setTypeface(heading.typeface, Typeface.BOLD)
        heading.setTextColor(IosUi.label(context))
        text.addView(heading)
        body.textSize = 14.5f
        body.setLineSpacing(0f, 1.25f)
        body.setTextColor(IosUi.label(context))
        body.setPadding(0, dp(6f), 0, dp(6f))
        text.addView(body)
        mathToggle.textSize = 13f
        mathToggle.setTextColor(IosUi.accent(context))
        mathToggle.setPadding(0, dp(6f), 0, dp(6f))
        mathToggle.setOnClickListener { showMath = !showMath; render() }
        text.addView(mathToggle)
        math.textSize = 13f
        math.typeface = Typeface.MONOSPACE
        math.setLineSpacing(0f, 1.2f)
        math.setTextColor(IosUi.label(context))
        math.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        math.background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(IosUi.cardBackground(context)) }
        text.addView(math)
        text.addView(TextView(context).apply {
            this.text = StringTheory.HONEST_NOTE
            textSize = 11.5f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(0, dp(12f), 0, 0)
        })

        addView(ScrollView(context).apply { addView(text) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val nav = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(6f), dp(12f), dp(10f))
            setBackgroundColor(IosUi.cardBackground(context))
        }
        listOf(prev to "‹ Back", play to "▶ Hear it", next to "Next ›").forEach { (v, label) ->
            v.text = label
            v.textSize = 14f
            v.gravity = Gravity.CENTER
            v.setTextColor(IosUi.accent(context))
            v.setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        }
        progress.textSize = 12f
        progress.gravity = Gravity.CENTER
        progress.setTextColor(IosUi.secondaryLabel(context))
        nav.addView(prev)
        nav.addView(progress, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        nav.addView(play)
        nav.addView(next)
        addView(nav, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        prev.setOnClickListener {
            if (step > 0) step-- else if (lesson > 0) { lesson--; step = StringTheory.LESSONS[lesson].steps.size - 1 }
            render()
        }
        next.setOnClickListener {
            val steps = StringTheory.LESSONS[lesson].steps.size
            if (step < steps - 1) step++ else if (lesson < StringTheory.LESSONS.size - 1) { lesson++; step = 0 }
            render()
        }
        play.setOnClickListener { TonePlayer.play(StringTheory.tone(harmonicsFor(current()), 1.0)) }

        render()
    }

    private fun current(): StringTheory.Step = StringTheory.LESSONS[lesson].steps[step]

    private fun harmonicsFor(s: StringTheory.Step): List<Int> = when (s.scene) {
        StringTheory.Scene.GUITAR -> {
            val hs = StringTheory.guitarHarmonics(s.dial)
            (1..StringTheory.HARMONICS).map { k -> if (k in hs) 1 else 0 }
        }
        else -> StringTheory.soundingHarmonics(s.state)
    }

    private fun chip(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 12.5f
        setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
        setOnClickListener { onClick() }
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) }
    }

    private fun render() {
        val l = StringTheory.LESSONS[lesson]
        val s = current()
        for (i in 0 until chips.childCount) {
            val c = chips.getChildAt(i) as TextView
            val on = i == lesson
            c.setTextColor(if (on) 0xFFFFFFFF.toInt() else IosUi.label(context))
            c.background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(if (on) IosUi.accent(context) else IosUi.fill(context))
            }
        }
        heading.text = s.heading
        body.text = s.body
        math.text = s.math
        math.visibility = if (showMath) View.VISIBLE else View.GONE
        mathToggle.text = if (showMath) "Hide the math" else "Show me the math"
        progress.text = "${l.title.substringAfter("· ")} · ${step + 1}/${l.steps.size}"
        prev.alpha = if (lesson == 0 && step == 0) 0.35f else 1f
        next.alpha = if (lesson == StringTheory.LESSONS.size - 1 && step == l.steps.size - 1) 0.35f else 1f
        val soundful = s.scene == StringTheory.Scene.GUITAR || s.scene == StringTheory.Scene.PROPERTIES
        play.visibility = if (soundful) View.VISIBLE else View.GONE
        view3d.scene = { t -> StringTheory.lessonScene(s, t) }
        view3d.camera.sceneRadius = if (s.scene == StringTheory.Scene.PANTS) 3.6f else 3.2f
        view3d.invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        TonePlayer.stop()
    }
}
