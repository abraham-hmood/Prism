package com.prism.launcher.minigames

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.prism.launcher.science.Scene3DView
import com.prism.launcher.science.StringTheory
import com.prism.launcher.science.StringTheory.Kind
import com.prism.launcher.science.StringTheory.Polar
import com.prism.launcher.science.TonePlayer

/**
 * String Lab: build a string, read off what particle it would be, and work through challenges.
 *
 * The 3D view shows the string on the hidden circle (or between its D-branes), and every number on
 * the readout comes from [StringTheory]'s formulas. A note stays on the stage the whole time saying
 * this is a model, not confirmed physics.
 */
class StringLabView(context: Context) : LinearLayout(context), TopInsetAware {

    private val palette = MinigameTheme.of(context)
    private var state = StringTheory.State()
    private var challenge: StringTheory.Challenge? = null

    private val stage = Scene3DView(context)
    private val title = TextView(context)
    private val numbers = TextView(context)
    private val detail = TextView(context)
    private val goal = TextView(context)
    private val controls = LinearLayout(context)
    private val spacer = View(context)

    private fun dp(v: Float) = PaperUi.dp(context, v)

    init {
        orientation = VERTICAL
        setBackgroundColor(palette.background)
        addView(spacer, LayoutParams(LayoutParams.MATCH_PARENT, 0))

        stage.caption = "A model: string theory is unconfirmed, and this doesn't make electrons or quarks."
        stage.scene = { t -> StringTheory.labScene(state, t) }
        addView(stage, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val readout = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(8f))
            setBackgroundColor(palette.board)
        }
        title.textSize = 17f
        title.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        readout.addView(title)
        numbers.textSize = 12.5f
        numbers.typeface = Typeface.MONOSPACE
        numbers.setTextColor(palette.ink)
        numbers.setPadding(0, dp(3f), 0, dp(3f))
        readout.addView(numbers)
        detail.textSize = 12f
        detail.setTextColor(palette.muted)
        detail.setLineSpacing(0f, 1.15f)
        readout.addView(detail)
        addView(readout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        controls.orientation = VERTICAL
        controls.setPadding(dp(12f), dp(6f), dp(12f), dp(16f))
        addView(ScrollView(context).apply { addView(controls) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.05f))

        challenge = StringTheory.CHALLENGES.firstOrNull { it.id !in MinigameStore.stringLabSolved() }
        challenge?.let { state = it.start }
        buildControls()
        update()
    }

    override fun applyTopInset(pixels: Int) {
        spacer.layoutParams = spacer.layoutParams.apply { height = pixels }
        spacer.requestLayout()
    }

    // ── Controls ──────────────────────────────────────────────────────────────────

    private fun label(text: String) = TextView(context).apply {
        this.text = text
        textSize = 10f
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.16f
        setTextColor(palette.accentAlt)
        setPadding(dp(2f), dp(10f), 0, dp(4f))
    }

    private fun button(text: String, on: Boolean = false, onClick: () -> Unit) = TextView(context).apply {
        this.text = text
        textSize = 12.5f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
        setTextColor(if (on) palette.background else palette.accent)
        background = GradientDrawable().apply {
            cornerRadius = dp(9f).toFloat()
            if (on) setColor(palette.accent) else {
                setColor((palette.accent and 0x00FFFFFF) or 0x1A000000)
                setStroke(dp(1f), (palette.accent and 0x00FFFFFF) or 0x88000000.toInt())
            }
        }
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        views.forEach { v ->
            addView(v, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5f) })
        }
    }

    private fun set(s: StringTheory.State) {
        state = s
        buildControls()
        update()
    }

    private fun buildControls() {
        controls.removeAllViews()
        val solved = MinigameStore.stringLabSolved()

        controls.addView(label("CHALLENGE · ${solved.size}/${StringTheory.CHALLENGES.size} SOLVED"))
        goal.textSize = 13f
        goal.setTextColor(palette.ink)
        goal.setLineSpacing(0f, 1.2f)
        controls.addView(goal)
        controls.addView(row(
            button("PICK") { pickChallenge() },
            button("HINT") { challenge?.let { goal.text = "${it.goal}\n\nHint: ${it.hint}" } },
            button("FREE PLAY", challenge == null) { challenge = null; buildControls(); update() },
        ))

        controls.addView(label("STRING"))
        controls.addView(row(
            button("CLOSED LOOP", state.kind == Kind.CLOSED) { set(state.copy(kind = Kind.CLOSED)) },
            button("OPEN + BRANES", state.kind == Kind.OPEN) { set(state.copy(kind = Kind.OPEN)) },
            button("▶ SOUND") { TonePlayer.play(StringTheory.tone(StringTheory.soundingHarmonics(state), state.tension)) },
        ))

        harmonics(if (state.kind == Kind.CLOSED) "LEFT-MOVING WAVES (N = ${state.levelLeft})" else "VIBRATIONS (N = ${state.levelLeft})", state.left, state.leftPolar,
            { k, m -> set(state.withLeft(k, m)) }, { p -> set(state.copy(leftPolar = p)) })
        if (state.kind == Kind.CLOSED) {
            harmonics("RIGHT-MOVING WAVES (Ñ = ${state.levelRight})", state.right, state.rightPolar,
                { k, m -> set(state.withRight(k, m)) }, { p -> set(state.copy(rightPolar = p)) })
        }

        controls.addView(label("HIDDEN CIRCLE · RADIUS R = ${StringTheory.fmt(state.radius)}"))
        controls.addView(slider(StringTheory.sliderFromRadius(state.radius)) { f -> state.copy(radius = StringTheory.radiusFromSlider(f)) })
        controls.addView(stepper("MOMENTUM n", state.momentum) { set(state.copy(momentum = it)) })
        if (state.kind == Kind.CLOSED) {
            controls.addView(stepper("WINDING w", state.winding) { set(state.copy(winding = it)) })
        } else {
            controls.addView(label("BRANE SEPARATION d = ${StringTheory.fmt(state.separation)}"))
            controls.addView(slider(state.separation / 10.0) { f -> state.copy(separation = (f * 100).toInt() / 10.0) })
        }
        controls.addView(label("TENSION ×${StringTheory.fmt(state.tension)}"))
        controls.addView(slider((state.tension - 0.5) / 1.5) { f -> state.copy(tension = 0.5 + (f * 150).toInt() / 100.0) })

        controls.addView(TextView(context).apply {
            text = "The formulas are exact for the simplest (bosonic) string on a circle, in string units. " +
                "String theory itself has never been tested by experiment."
            textSize = 11f
            setTextColor(palette.muted)
            setPadding(dp(2f), dp(14f), dp(2f), 0)
        })
    }

    private fun harmonics(
        heading: String,
        occ: List<Int>,
        polar: Polar,
        onSet: (Int, Int) -> Unit,
        onPolar: (Polar) -> Unit,
    ) {
        controls.addView(label(heading))
        val cells = (0 until StringTheory.HARMONICS).map { k ->
            button("k${k + 1} ×${occ[k]}", occ[k] > 0) { onSet(k, (occ[k] + 1) % (StringTheory.MAX_QUANTA + 1)) }
        }
        controls.addView(row(*cells.toTypedArray()))
        controls.addView(row(
            button("INTO SPACE", polar == Polar.SPACE) { onPolar(Polar.SPACE) },
            button("AROUND CIRCLE", polar == Polar.CIRCLE) { onPolar(Polar.CIRCLE) },
        ).apply { setPadding(0, dp(5f), 0, 0) })
    }

    private fun stepper(name: String, value: Int, onSet: (Int) -> Unit): View {
        val max = StringTheory.MAX_NUMBER
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, 0)
            addView(TextView(context).apply {
                text = "$name = $value"
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setTextColor(palette.ink)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(button("−") { onSet((value - 1).coerceAtLeast(-max)) }, LayoutParams(dp(54f), LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) })
            addView(button("+") { onSet((value + 1).coerceAtMost(max)) }, LayoutParams(dp(54f), LayoutParams.WRAP_CONTENT))
        }
    }

    /** Live while dragging; the labels refresh when the finger lifts. */
    private fun slider(fraction: Double, toState: (Double) -> StringTheory.State) = SeekBar(context).apply {
        max = 1000
        progress = (fraction.coerceIn(0.0, 1.0) * 1000).toInt()
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) { state = toState(p / 1000.0); update() }
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = buildControls()
        })
    }

    private fun pickChallenge() {
        val solved = MinigameStore.stringLabSolved()
        val items = StringTheory.CHALLENGES.map { (if (it.id in solved) "✓ " else "○ ") + it.title }.toTypedArray()
        android.app.AlertDialog.Builder(context)
            .setTitle("Challenges")
            .setItems(items) { _, i ->
                challenge = StringTheory.CHALLENGES[i]
                set(StringTheory.CHALLENGES[i].start)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ── Readout ───────────────────────────────────────────────────────────────────

    private fun update() {
        val r = StringTheory.read(state)
        title.text = r.label
        title.setTextColor(
            when (r.category) {
                StringTheory.Category.INVALID, StringTheory.Category.TACHYON -> palette.danger
                StringTheory.Category.MASSIVE -> palette.accentAlt
                else -> palette.success
            }
        )
        val charge = if (state.kind == Kind.CLOSED) "charge n=${r.chargeMomentum} w=${r.chargeWinding}" else "momentum charge ${r.chargeMomentum}"
        numbers.text = "M² = ${StringTheory.fmt(r.massSquared)}   M = ${StringTheory.fmt(r.mass)}   spin ${r.spin}   $charge"
        detail.text = r.detail

        val c = challenge
        if (c == null) {
            goal.text = "Free play: build any string. Pick a challenge for a goal."
            return
        }
        if (c.check(state, r)) {
            val first = MinigameStore.markStringLabSolved(c.id)
            goal.text = "✓ Solved: ${c.title}. ${c.goal}" + if (first) "\nNew! Tap PICK for the next one." else ""
            if (first) post { buildControls(); goal.text = "✓ Solved: ${c.title}. Tap PICK for the next challenge." }
        } else {
            goal.text = "${c.title}: ${c.goal}"
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        TonePlayer.stop()
    }
}
