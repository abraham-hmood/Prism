package com.prism.launcher.science

import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.nora.IosUi
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * The chemistry bench: two beakers on a bench, a shelf of chemicals and a row of tools.
 *
 * Drag a beaker to lift it; hold it above the other and it tips over and pours. Tilting the phone
 * tilts the liquid too, and spills it if you go far enough, and a shake mixes. Every reaction
 * lands in the notebook below with its equation and an explanation.
 */
class ChemistryPanel(context: Context) : LinearLayout(context), SensorEventListener {

    private val bench = ChemistryLab.Bench()
    private val benchView = BenchView(context)
    private val tools = LinearLayout(context)
    private val shelfTabs = LinearLayout(context)
    private val shelf = LinearLayout(context)
    private val contents = TextView(context)
    private val notebook = LinearLayout(context)
    private var shelfIndex = 0
    private var logShown = -1
    private var tiltToPour = true
    private var notebookTop: Float? = null
    private var lastUiRefresh = 0L

    private var gravityX = 0f
    private var gravityY = 9.8f
    private var lastShake = 0L

    private fun dp(v: Float) = IosUi.dp(context, v)

    init {
        orientation = VERTICAL
        setBackgroundColor(IosUi.groupedBackground(context))

        addView(benchView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.25f))

        tools.orientation = HORIZONTAL
        tools.setPadding(dp(8f), dp(6f), dp(8f), dp(2f))
        addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(tools) })

        shelfTabs.orientation = HORIZONTAL
        shelfTabs.setPadding(dp(8f), dp(4f), dp(8f), 0)
        addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(shelfTabs) })
        ChemistryLab.SHELVES.forEachIndexed { i, (name, _) ->
            shelfTabs.addView(TextView(context).apply {
                text = name
                textSize = 12f
                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                setOnClickListener { shelfIndex = i; renderShelf() }
            })
        }
        shelf.orientation = HORIZONTAL
        shelf.setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(shelf) })

        contents.textSize = 12f
        contents.typeface = Typeface.MONOSPACE
        contents.setTextColor(IosUi.secondaryLabel(context))
        contents.setPadding(dp(14f), dp(4f), dp(14f), dp(4f))
        addView(contents)

        notebook.orientation = VERTICAL
        notebook.setPadding(dp(12f), dp(4f), dp(12f), dp(12f))
        addView(ScrollView(context).apply { addView(notebook) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        renderTools()
        renderShelf()
        renderNotebook()
    }

    // ── Controls ──────────────────────────────────────────────────────────────────

    private fun pill(label: String, on: Boolean, onClick: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        setPadding(dp(11f), dp(7f), dp(11f), dp(7f))
        setTextColor(if (on) 0xFFFFFFFF.toInt() else IosUi.label(context))
        background = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(if (on) IosUi.accent(context) else IosUi.fill(context))
        }
        setOnClickListener { onClick() }
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) }
    }

    private fun renderTools() {
        tools.removeAllViews()
        val b = bench.current
        tools.addView(pill("🔥 Burner", b.burner) { b.burner = !b.burner; if (b.burner) b.ice = false; renderTools() })
        tools.addView(pill("🧊 Ice bath", b.ice) { b.ice = !b.ice; if (b.ice) b.burner = false; renderTools() })
        tools.addView(pill("Lid", b.capped) { bench.toggleLid(b); renderTools() })
        tools.addView(pill("Stir", b.stirring) { b.stirring = !b.stirring; renderTools() })
        tools.addView(pill("Shake", false) { bench.shake(b) })
        tools.addView(pill("Match", false) { bench.strikeMatch(b) })
        tools.addView(pill("Flame test", false) { bench.flameTest(b) })
        tools.addView(pill("Filter", false) { bench.filter(b) })
        tools.addView(pill("Meter", b.meter) { b.meter = !b.meter; renderTools() })
        tools.addView(pill("Tilt to pour", tiltToPour) {
            tiltToPour = !tiltToPour
            if (!tiltToPour) bench.gravity = 0f
            renderTools()
        })
        tools.addView(pill("Empty", false) { bench.empty(b); renderTools() })
    }

    private fun renderShelf() {
        for (i in 0 until shelfTabs.childCount) {
            val t = shelfTabs.getChildAt(i) as TextView
            t.setTextColor(if (i == shelfIndex) IosUi.accent(context) else IosUi.secondaryLabel(context))
            t.setTypeface(null, if (i == shelfIndex) Typeface.BOLD else Typeface.NORMAL)
        }
        shelf.removeAllViews()
        ChemistryLab.SHELVES[shelfIndex].second.forEach { c ->
            shelf.addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(IosUi.cardBackground(context))
                    val swatch = if (Sketch.alpha(c.color) == 0) IosUi.separator(context) else (c.color or 0xFF000000.toInt())
                    setStroke(dp(1.5f), swatch)
                }
                addView(TextView(context).apply {
                    text = c.formula
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(IosUi.label(context))
                    gravity = Gravity.CENTER
                })
                addView(TextView(context).apply {
                    text = c.name
                    textSize = 10f
                    setTextColor(IosUi.secondaryLabel(context))
                    gravity = Gravity.CENTER
                    maxWidth = dp(110f)
                })
                contentDescription = "Add ${c.name} to beaker ${bench.current.name}"
                setOnClickListener { bench.add(bench.selected, c.id) }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) })
        }
    }

    private fun renderNotebook() {
        if (logShown == bench.log.size && bench.log.firstOrNull()?.time == notebookTop) return
        logShown = bench.log.size
        notebookTop = bench.log.firstOrNull()?.time
        notebook.removeAllViews()
        notebook.addView(TextView(context).apply {
            text = "LAB NOTEBOOK"
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(dp(2f), dp(6f), 0, dp(4f))
        })
        if (bench.log.isEmpty()) {
            notebook.addView(TextView(context).apply {
                text = "Tap a chemical to add it to the selected beaker. Tap a beaker to select it; drag it over the other to pour. " +
                    "Try vinegar + baking soda, silver nitrate + salt, or zinc in copper sulfate."
                textSize = 13f
                setLineSpacing(0f, 1.2f)
                setTextColor(IosUi.label(context))
            })
        }
        bench.log.take(30).forEach { e ->
            notebook.addView(LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(IosUi.cardBackground(context)) }
                addView(TextView(context).apply {
                    text = "${e.title}  ·  beaker ${e.beaker}"
                    textSize = 14f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(IosUi.label(context))
                })
                addView(TextView(context).apply {
                    text = e.type
                    textSize = 11f
                    setTextColor(IosUi.accent(context))
                })
                if (e.equation.isNotEmpty()) addView(TextView(context).apply {
                    text = e.equation
                    textSize = 14f
                    typeface = Typeface.MONOSPACE
                    setTextColor(IosUi.label(context))
                    setPadding(0, dp(4f), 0, dp(2f))
                })
                addView(TextView(context).apply {
                    text = e.explanation
                    textSize = 12.5f
                    setLineSpacing(0f, 1.2f)
                    setTextColor(IosUi.secondaryLabel(context))
                })
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        }
        notebook.addView(TextView(context).apply {
            text = "A simulation. Many of these chemicals are corrosive or toxic: real experiments belong in a supervised lab."
            textSize = 11f
            setTextColor(IosUi.tertiaryLabel(context))
            setPadding(dp(2f), dp(4f), 0, 0)
        })
    }

    /** Called each frame from the bench view. */
    private fun tick() {
        val now = SystemClock.uptimeMillis()
        if (now - lastUiRefresh > 250) {
            lastUiRefresh = now
            contents.text = "Beaker ${bench.current.name}: ${ChemistryLab.contentsText(bench.current)}"
            renderNotebook()
            val b = bench.current
            // Lid can pop and the beaker can change: keep the toggles honest.
            val lidPill = tools.getChildAt(2) as? TextView
            if (lidPill != null && (lidPill.currentTextColor == 0xFFFFFFFF.toInt()) != b.capped) renderTools()
        }
    }

    // ── Sensors ───────────────────────────────────────────────────────────────────

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(this)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        val ax = event.values[0]; val ay = event.values[1]; val az = event.values[2]
        // Shake: a jolt well above gravity.
        val g = sqrt(ax * ax + ay * ay + az * az)
        val now = SystemClock.uptimeMillis()
        if (g > 17f && now - lastShake > 600) {
            lastShake = now
            bench.shake(bench.current)
        }
        gravityX += (ax - gravityX) * 0.12f
        gravityY += (ay - gravityY) * 0.12f
        if (!tiltToPour) return
        @Suppress("DEPRECATION")
        val rotation = (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        // Device axes to screen axes, so landscape reads as level.
        val (sx, sy) = when (rotation) {
            Surface.ROTATION_90 -> -gravityY to gravityX
            Surface.ROTATION_180 -> -gravityX to -gravityY
            Surface.ROTATION_270 -> gravityY to -gravityX
            else -> gravityX to gravityY
        }
        // Lying flat there is no "down" on the screen: keep the liquid level.
        bench.gravity = if (sqrt(sx * sx + sy * sy) < 3f) 0f else atan2(-sx, sy)
    }

    // ── The bench ─────────────────────────────────────────────────────────────────

    private inner class BenchView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private var last = SystemClock.uptimeMillis()
        private var dragging = -1
        private var downX = 0f
        private var downY = 0f
        private var grabDx = 0f
        private var grabDy = 0f
        private var moved = false

        init {
            contentDescription = "Lab bench with two beakers. Tap a beaker to select it, drag it over the other to pour."
        }

        override fun onDraw(canvas: Canvas) {
            val now = SystemClock.uptimeMillis()
            val dt = ((now - last) / 1000f).coerceIn(0f, 0.05f)
            last = now
            val w = width.toFloat(); val h = height.toFloat()
            bench.beakers.forEachIndexed { i, b ->
                if (i == dragging) ChemistryLab.aimPour(bench, i, w, h) else ChemistryLab.settle(b)
            }
            bench.step(dt)
            canvas.drawColor(0xFF0E1320.toInt())
            SketchPainter.draw(canvas, ChemistryLab.render(bench, w, h, IosUi.accent(context), density))
            tick()
            if (isShown) postInvalidateOnAnimation()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val w = width.toFloat(); val h = height.toFloat()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    downX = e.x; downY = e.y; moved = false
                    dragging = ChemistryLab.hit(bench, e.x, e.y, w, h)
                    if (dragging >= 0) {
                        val b = bench.beakers[dragging]
                        grabDx = b.x * w - e.x
                        grabDy = b.y * h - e.y
                        if (bench.selected != dragging) { bench.selected = dragging; renderTools() }
                    }
                }
                MotionEvent.ACTION_MOVE -> if (dragging >= 0) {
                    if (!moved && (kotlin.math.abs(e.x - downX) > 8 * density || kotlin.math.abs(e.y - downY) > 8 * density)) moved = true
                    if (moved) {
                        val b = bench.beakers[dragging]
                        b.held = true
                        b.x = ((e.x + grabDx) / w).coerceIn(0.1f, 0.9f)
                        b.y = ((e.y + grabDy) / h).coerceIn(0.35f, ChemistryLab.REST_Y)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging >= 0) bench.beakers[dragging].held = false
                    dragging = -1
                }
            }
            return true
        }
    }
}
