package com.prism.launcher.circuits

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismDialogs
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Circuits on Android: a library of worked examples and user/AI designs, and an infinite
 * breadboard with four power rails.
 *
 * The board is a custom view, not a grid of widgets. Holes are infinite in both directions, so
 * only the visible intersection is drawn. Wires are stored as circuit identities in :core; the
 * drawing here just turns those identities into screen points, which is why moving a part carries
 * its wires with it.
 */
private fun circuitTheme(context: Context): CircuitTheme {
    val palette = IosUi.palette(context)
    return CircuitTheme(
        background = palette.background.toInt(),
        surface = palette.surface.toInt(),
        raised = palette.raised.toInt(),
        card = palette.card.toInt(),
        text = palette.text.toInt(),
        muted = palette.muted.toInt(),
        faint = palette.faint.toInt(),
        divider = palette.divider.toInt(),
        accent = palette.accent.toInt(),
        onAccent = palette.onAccent.toInt(),
        warning = 0xFFFFBF69.toInt(),
        destructive = palette.destructive.toInt(),
        positive = palette.destructive.toInt(),
        negative = 0xFF5CAEFF.toInt(),
    )
}

class CircuitPageView(context: Context) : FrameLayout(context) {

    private enum class Mode { LIBRARY, BOARD, EDA }

    private val skin = circuitTheme(context)
    private val root = FrameLayout(context)
    private var mode = Mode.LIBRARY

    private var session = CircuitWorkspace.session
    private var projectName = CircuitWorkspace.name

    private var board: CircuitBreadboardView? = null
    private var pendingHole: BoardHole? = null

    // ── EDA layout state ──
    private var eda: EdaDesign = EdaDesign()
    private var edaView: CircuitEdaView? = null
    private var eda3dView: CircuitEda3DView? = null
    private var traceKind: TraceKind = TraceKind.ELECTRICAL
    private var edaPanelOpen = true
    private var edaPanel: LinearLayout? = null
    private var edaHint: TextView? = null

    private var pickerPopup: PopupWindow? = null
    private var pickerSelected: CircuitComponent? = null
    private var pickerQuery = ""
    private var pickerTypeOffset = 0
    private val componentOffsets = mutableMapOf<String, Int>()
    private var pickerSearch: EditText? = null
    private var pickerTypeCount: TextView? = null
    private var pickerScroll: ScrollView? = null
    private var pickerSelectedLabel: TextView? = null
    private var pickerPlaceButton: TextView? = null

    private var inspectorPopup: PopupWindow? = null

    private var meterPopup: PopupWindow? = null
    private var meterPanel: MultimeterPanelView? = null

    private val workspaceListener: () -> Unit = {
        post {
            val next = CircuitWorkspace.session
            if (next != session || projectName != CircuitWorkspace.name) {
                session = next
                projectName = CircuitWorkspace.name
                board?.session = next
                board?.invalidate()
                if (mode == Mode.EDA && next != eda.session) {
                    // An agent tool edited the circuit: keep EDA geometry, route any new wire.
                    eda = eda.withSession(next).let { d ->
                        if (d.session.wires.all { it.id in d.traces }) d.copy(traces = d.traces.filterKeys { k -> d.session.wires.any { it.id == k } })
                        else d.rerouted()
                    }
                    edaView?.design = eda
                }
                updateMeter()
                if (mode == Mode.LIBRARY) showLibrary()
            }
        }
    }

    init {
        setBackgroundColor(skin.background)
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        showLibrary()
        CircuitWorkspace.addListener(workspaceListener)
    }

    // ── Library ─────────────────────────────────────────────────────────────────────────────

    private fun showLibrary() {
        mode = Mode.LIBRARY
        dismissPicker()
        dismissInspector()
        dismissMeter()
        board = null
        edaView = null
        root.removeAllViews()
        root.addView(buildLibraryScreen(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addFab()
    }

    private fun buildLibraryScreen(): View {
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(18f), dp(16f), dp(100f))
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content.addView(TextView(context).apply {
            text = "Circuits"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(skin.text)
        })
        content.addView(TextView(context).apply {
            text = "Real breadboards, four power rails, and parts that look like the parts in your drawer."
            textSize = 11.5f
            setTextColor(skin.muted)
            setPadding(0, dp(4f), 0, dp(14f))
        })

        content.addView(sectionHeader("Example circuits", "${CircuitLibrary.examples.size} built-in designs"))
        CircuitLibrary.examples.forEach { project ->
            content.addView(projectCard(project, example = true))
        }

        val edaExamples = CircuitLibrary.edaExamples
        content.addView(sectionHeader("PCB designs", "${edaExamples.count { it.eda?.substrate == EdaSubstrate.PCB }} EDA examples"))
        edaExamples.filter { it.eda?.substrate == EdaSubstrate.PCB }.forEach { content.addView(projectCard(it, example = true)) }
        content.addView(sectionHeader("IC designs", "${edaExamples.count { it.eda?.substrate == EdaSubstrate.IC }} EDA examples"))
        edaExamples.filter { it.eda?.substrate == EdaSubstrate.IC }.forEach { content.addView(projectCard(it, example = true)) }

        content.addView(sectionHeader("Your circuits", "Built here, or by the agent"))
        val saved = CircuitLibrary.savedCircuits()
        if (saved.isEmpty()) {
            content.addView(TextView(context).apply {
                text = "Nothing here yet. Start a blank breadboard, or ask the agent to build a circuit with make_circuit."
                textSize = 11.5f
                setTextColor(skin.faint)
                setPadding(dp(4f), dp(4f), dp(4f), dp(8f))
            })
        } else {
            saved.forEach { project -> content.addView(projectCard(project, example = false)) }
        }

        val blank = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = rounded(blendArgb(skin.card, skin.accent, 0.12f), 12f)
            isClickable = true
            setOnClickListener { openBlankBoard() }
        }
        blank.addView(TextView(context).apply {
            text = "+"
            textSize = 22f
            setTextColor(skin.accent)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(34f), dp(34f)))
        blank.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = "Blank breadboard"
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(skin.text)
            })
            addView(TextView(context).apply {
                text = "Start from an empty infinite board"
                textSize = 10.5f
                setTextColor(skin.muted)
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(8f), 0, 0, 0)
        })
        content.addView(blank, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(0, dp(5f), 0, 0) })

        // EDA: the same parts and simulation, laid out as a PCB or an IC with routed traces.
        val edaButton = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = rounded(blendArgb(skin.card, skin.accent, 0.12f), 12f)
            isClickable = true
            contentDescription = "EDA"
            setOnClickListener { openEda(EdaDesign(), "Untitled design", null) }
        }
        edaButton.addView(TextView(context).apply {
            text = "⌗"
            textSize = 20f
            setTextColor(skin.accent)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(34f), dp(34f)))
        edaButton.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = "EDA"
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(skin.text)
            })
            addView(TextView(context).apply {
                text = "Electronic design automation: PCB or IC layout, traces, layers, truth tables"
                textSize = 10.5f
                setTextColor(skin.muted)
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(8f), 0, 0, 0)
        })
        content.addView(edaButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(0, dp(8f), 0, 0) })

        return scroll
    }

    private fun sectionHeader(title: String, subtitle: String): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(3f), dp(21f), dp(3f), dp(8f))
            addView(TextView(context).apply {
                text = title
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(skin.text)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                text = subtitle
                textSize = 9.5f
                setTextColor(skin.faint)
            })
        }

    private fun projectCard(project: CircuitProject, example: Boolean): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9f), dp(9f), dp(11f), dp(9f))
            background = rounded(skin.card, 12f)
            isClickable = true
            setOnClickListener { openProject(project) }
        }
        card.addView(CircuitPreviewView(context).apply {
            this.project = project
            theme = skin
        }, LinearLayout.LayoutParams(dp(88f), dp(64f)))

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11f), 0, 0, 0)
        }
        textColumn.addView(TextView(context).apply {
            this.text = project.name
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(skin.text)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        textColumn.addView(TextView(context).apply {
            this.text = project.summary
            textSize = 10.5f
            setTextColor(skin.muted)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2f), 0, dp(3f))
        })
        val meta = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        meta.addView(TextView(context).apply {
            text = if (example) project.difficulty else project.author
            textSize = 8.5f
            setTextColor(if (example) skin.warning else skin.accent)
            setPadding(dp(5f), dp(2f), dp(5f), dp(2f))
            background = rounded(skin.raised, 5f)
        })
        meta.addView(TextView(context).apply {
            text = "${project.session.placed.size} parts · ${project.session.wires.size} wires"
            textSize = 8.5f
            setTextColor(skin.faint)
            setPadding(dp(7f), 0, 0, 0)
        })
        textColumn.addView(meta)
        card.addView(textColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(TextView(context).apply {
            text = "›"
            textSize = 22f
            setTextColor(skin.accent)
        })
        return card
    }

    private fun openProject(project: CircuitProject) {
        project.eda?.let { design ->
            openEda(design, project.name, project.id)
            return
        }
        session = project.session
        projectName = project.name
        CircuitWorkspace.set(project.session, project.name, project.id)
        showBoard()
    }

    private fun openBlankBoard() {
        session = CircuitSession()
        projectName = "Untitled circuit"
        CircuitWorkspace.set(session, projectName, null)
        showBoard()
    }

    private fun addFab() {
        val fab = CircuitFabView(context).apply { theme = skin }
        fab.setOnClickListener {
            if (mode == Mode.LIBRARY) {
                if (CircuitWorkspace.eda?.session == CircuitWorkspace.session && CircuitWorkspace.eda != null) {
                    openEda(CircuitWorkspace.eda!!, CircuitWorkspace.name, CircuitWorkspace.projectId)
                    return@setOnClickListener
                }
                if (CircuitWorkspace.session.placed.isEmpty() && CircuitWorkspace.session.wires.isEmpty()) {
                    session = CircuitWorkspace.session
                    projectName = CircuitWorkspace.name
                } else {
                    session = CircuitWorkspace.session
                    projectName = CircuitWorkspace.name
                }
                showBoard()
            } else {
                showLibrary()
            }
        }
        root.addView(
            fab,
            LayoutParams(dp(62f), dp(62f), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(18f), dp(22f))
            },
        )
    }

    // ── Board ───────────────────────────────────────────────────────────────────────────────

    private fun showBoard() {
        mode = Mode.BOARD
        dismissPicker()
        dismissInspector()
        root.removeAllViews()
        val breadboard = CircuitBreadboardView(context).apply {
            this.theme = skin
            this.session = this@CircuitPageView.session
            onHoleLongPress = { hole, x, y -> showHoleMenu(hole, x, y) }
            onOpenComponent = { placed -> showComponentPopup(placed) }
            onSessionChanged = { updated -> commit(updated) }
        }
        board = breadboard
        root.addView(breadboard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        root.addView(buildBoardToolbar(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
        addFab()
        updateMeter()
    }

    private fun buildBoardToolbar(): View {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(9f), dp(12f), dp(8f))
            background = GradientDrawable().apply {
                setColor(argbWithAlpha(skin.surface, 238))
                cornerRadius = dp(15f).toFloat()
            }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(context).apply {
            text = "‹ Circuits"
            textSize = 11.5f
            setTextColor(skin.accent)
            setPadding(0, dp(5f), dp(9f), dp(5f))
            isClickable = true
            setOnClickListener { showLibrary() }
        })
        row.addView(TextView(context).apply {
            text = projectName
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(skin.text)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(context).apply {
            text = "Save"
            textSize = 11f
            setTextColor(skin.accent)
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            isClickable = true
            setOnClickListener { saveCurrent() }
        })
        row.addView(TextView(context).apply {
            text = "Reset"
            textSize = 11f
            setTextColor(skin.destructive)
            setPadding(dp(8f), dp(5f), 0, dp(5f))
            isClickable = true
            setOnClickListener { resetCircuit() }
        })
        bar.addView(row)
        bar.addView(TextView(context).apply {
            text = "${session.placed.size} parts · ${session.wires.size} wires · live simulation · " +
                "tap a hole then another to wire · long-press for parts"
            textSize = 9.5f
            setTextColor(skin.muted)
            setPadding(0, dp(2f), 0, 0)
            maxLines = 2
        })
        return bar
    }

    private fun saveCurrent() {
        val saved = CircuitLibrary.save(projectName, session, author = "You", eda = if (mode == Mode.EDA) eda else null)
        projectName = saved.name
        CircuitWorkspace.set(session, projectName, saved.id)
        Toast.makeText(context, "Saved ${saved.name} to your circuits", Toast.LENGTH_SHORT).show()
        if (mode == Mode.BOARD) {
            root.removeAllViews()
            showBoard()
        } else if (mode == Mode.EDA) {
            showEda()
        }
    }

    private fun resetCircuit() {
        if (mode == Mode.EDA) {
            commitEda(EdaDesign(substrate = eda.substrate))
            Toast.makeText(context, "Design cleared", Toast.LENGTH_SHORT).show()
            return
        }
        session = CircuitSession()
        pendingHole = null
        CircuitWorkspace.set(session, projectName, null)
        board?.session = session
        board?.invalidate()
        updateMeter()
        Toast.makeText(context, "Circuit cleared", Toast.LENGTH_SHORT).show()
    }

    private fun commit(updated: CircuitSession) {
        session = updated
        board?.session = updated
        board?.invalidate()
        CircuitWorkspace.set(updated, projectName, CircuitWorkspace.projectId)
        updateMeter()
    }

    private fun showHoleMenu(hole: BoardHole, rawX: Float, rawY: Float) {
        val menu = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            background = rounded(skin.surface, 14f)
            elevation = dp(18f).toFloat()
        }
        menu.addView(TextView(context).apply {
            text = "Hole ${hole.label}"
            textSize = 11f
            setTextColor(skin.muted)
            setPadding(dp(12f), dp(8f), dp(12f), dp(5f))
        })
        var menuWindow: PopupWindow? = null
        fun item(label: String, destructive: Boolean = false, action: () -> Unit) {
            menu.addView(TextView(context).apply {
                text = label
                textSize = 14f
                setTextColor(if (destructive) skin.destructive else skin.text)
                setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                isClickable = true
                setOnClickListener {
                    menuWindow?.dismiss()
                    action()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        item(if (session.vcc == hole) "Move multimeter VCC here" else "Multimeter VCC") {
            session = session.withVcc(hole)
            board?.session = session
            board?.invalidate()
            CircuitWorkspace.set(session, projectName, CircuitWorkspace.projectId)
            updateMeter()
        }
        item(if (session.gnd == hole) "Move multimeter GND here" else "Multimeter GND") {
            session = session.withGnd(hole)
            board?.session = session
            board?.invalidate()
            CircuitWorkspace.set(session, projectName, CircuitWorkspace.projectId)
            updateMeter()
        }
        item("Add component") {
            pendingHole = hole
            showPicker()
        }
        item("Reset circuit", destructive = true) { resetCircuit() }

        val width = dp(236f)
        val window = PopupWindow(menu, width, LinearLayout.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(18f).toFloat()
        }
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val x = (rawX.roundToInt() - width / 2).coerceIn(dp(8f), (screenW - width - dp(8f)).coerceAtLeast(dp(8f)))
        val y = rawY.roundToInt().coerceIn(dp(70f), (screenH - dp(300f)).coerceAtLeast(dp(70f)))
        menuWindow = window
        window.showAtLocation(root, Gravity.TOP or Gravity.START, x, y)
    }

    // ── EDA ─────────────────────────────────────────────────────────────────────────────────

    private fun openEda(design: EdaDesign, name: String, id: String?) {
        eda = design
        session = design.session
        projectName = name
        traceKind = design.traces.values.firstOrNull()?.kind?.takeIf { design.traces.values.all { t -> t.kind == it } } ?: TraceKind.ELECTRICAL
        CircuitWorkspace.eda = design
        CircuitWorkspace.set(design.session, name, id)
        showEda()
    }

    private fun commitEda(design: EdaDesign) {
        val switched = design.mode3d != eda.mode3d
        eda = design
        session = design.session
        CircuitWorkspace.eda = design
        edaView?.design = design
        eda3dView?.design = design
        CircuitWorkspace.set(design.session, projectName, CircuitWorkspace.projectId)
        if (switched && mode == Mode.EDA) {
            // 2D and 3D are different canvases: rebuild the layout around the other one.
            showEda()
            return
        }
        renderEdaPanel()
        updateMeter()
    }

    private fun showEda() {
        mode = Mode.EDA
        dismissPicker()
        dismissInspector()
        root.removeAllViews()
        board = null
        edaView = null
        eda3dView = null
        if (eda.mode3d) {
            val view3d = CircuitEda3DView(context).apply {
                design = eda
                onOpenComponent = { placed -> showComponentPopup(placed) }
            }
            eda3dView = view3d
            root.addView(view3d, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        val view = CircuitEdaView(context).apply {
            theme = skin
            design = eda
            traceKind = this@CircuitPageView.traceKind
            onLongPressEmpty = { hole, x, y -> showHoleMenu(hole, x, y) }
            onOpenComponent = { placed -> showComponentPopup(placed) }
            onDesignChanged = { next -> commitEda(next) }
            onHint = { text -> edaHint?.text = text }
        }
        if (!eda.mode3d) {
            edaView = view
            root.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        root.addView(buildEdaToolbar(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // The layer panel: right edge, or left when Prism is set to right-to-left.
        val rtl = com.prism.launcher.PrismSettings.getRtlLayout()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            background = rounded(argbWithAlpha(skin.surface, 240), 14f)
            elevation = dp(10f).toFloat()
        }
        edaPanel = panel
        root.addView(panel, LayoutParams(
            if (edaPanelOpen) dp(196f) else LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.TOP or if (rtl) Gravity.START else Gravity.END,
        ).apply { setMargins(dp(8f), dp(112f), dp(8f), dp(8f)) })
        renderEdaPanel()
        addFab()
        updateMeter()
    }

    private fun buildEdaToolbar(): View {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(8f), dp(10f), dp(7f))
            background = GradientDrawable().apply {
                setColor(argbWithAlpha(skin.surface, 240))
                cornerRadius = dp(15f).toFloat()
            }
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(context).apply {
            text = "‹ Circuits"
            textSize = 11.5f
            setTextColor(skin.accent)
            setPadding(0, dp(5f), dp(8f), dp(5f))
            isClickable = true
            setOnClickListener { showLibrary() }
        })
        row.addView(TextView(context).apply {
            text = projectName
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(skin.text)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(context).apply {
            text = "Save"
            textSize = 11f
            setTextColor(skin.accent)
            setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
            isClickable = true
            setOnClickListener { saveCurrent() }
        })
        row.addView(TextView(context).apply {
            text = "Fit"
            textSize = 11f
            setTextColor(skin.accent)
            setPadding(dp(6f), dp(5f), 0, dp(5f))
            isClickable = true
            setOnClickListener { edaView?.fit() }
        })
        bar.addView(row)

        // Top centre: PCB or IC.  Top right: electronic or fiber optic traces.
        val selectors = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        selectors.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        selectors.addView(dropdown(EdaSubstrate.entries.map { it.label }, eda.substrate.ordinal) { index ->
            val next = EdaSubstrate.entries[index]
            if (next != eda.substrate) {
                commitEda(eda.withSubstrate(next))
                edaHint?.text = "Now laying out ${next.label.lowercase()}"
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        selectors.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        selectors.addView(dropdown(TraceKind.entries.map { it.label }, traceKind.ordinal) { index ->
            traceKind = TraceKind.entries[index]
            edaView?.traceKind = traceKind
            edaHint?.text = "New traces: ${traceKind.label.lowercase()}"
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        bar.addView(selectors)

        val hint = TextView(context).apply {
            text = "${eda.session.placed.size} parts · ${eda.traces.size} traces · tap a part to open it · tap a pad, then another, to route · long-press for parts"
            textSize = 9.5f
            setTextColor(skin.muted)
            maxLines = 2
        }
        edaHint = hint
        bar.addView(hint)
        return bar
    }

    /** A themed dropdown: the popup list wears the same surface colour as every other Prism popup. */
    private fun dropdown(items: List<String>, selected: Int, onPick: (Int) -> Unit): android.widget.Spinner {
        val spinner = android.widget.Spinner(context, android.widget.Spinner.MODE_DROPDOWN)
        spinner.adapter = object : android.widget.ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, items) {
            private fun style(view: View): View = (view as TextView).apply {
                setTextColor(skin.text)
                textSize = 12f
                setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
            }
            override fun getView(position: Int, convertView: View?, parent: ViewGroup) = style(super.getView(position, convertView, parent))
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup) = style(super.getDropDownView(position, convertView, parent))
        }
        spinner.setPopupBackgroundDrawable(rounded(skin.surface, 10f))
        spinner.background = rounded(skin.raised, 9f)
        spinner.setSelection(selected, false)
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = onPick(position)
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        return spinner
    }

    /** Layers, Add layer, Truth table design and Intelligent redesign; collapsible to a tab. */
    private fun renderEdaPanel() {
        val panel = edaPanel ?: return
        panel.removeAllViews()
        val rtl = com.prism.launcher.PrismSettings.getRtlLayout()
        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (edaPanelOpen) {
            header.addView(TextView(context).apply {
                text = "LAYERS"
                textSize = 9.5f
                letterSpacing = 0.12f
                setTextColor(skin.accent)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        header.addView(TextView(context).apply {
            // Points the way the panel will move.
            text = if (edaPanelOpen) (if (rtl) "‹" else "›") else (if (rtl) "›" else "‹")
            textSize = 18f
            setTextColor(skin.accent)
            setPadding(dp(8f), 0, dp(4f), 0)
            isClickable = true
            contentDescription = if (edaPanelOpen) "Collapse panel" else "Expand panel"
            setOnClickListener {
                edaPanelOpen = !edaPanelOpen
                (panel.layoutParams as LayoutParams).width = if (edaPanelOpen) dp(196f) else LayoutParams.WRAP_CONTENT
                panel.requestLayout()
                renderEdaPanel()
            }
        })
        panel.addView(header)
        if (!edaPanelOpen) return

        eda.layers.forEach { layer ->
            val active = layer.id == eda.activeLayerId
            val traces = eda.traces.values.count { it.layerId == layer.id }
            val parts = eda.session.placed.count { eda.layerOf(it.id) == layer.id }
            panel.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), dp(7f), dp(8f), dp(7f))
                background = rounded(if (active) blendArgb(skin.raised, skin.accent, 0.22f) else skin.raised, 8f)
                isClickable = true
                setOnClickListener { commitEda(eda.withActiveLayer(layer.id)) }
                addView(View(context).apply { background = rounded(layer.color, 3f) }, LinearLayout.LayoutParams(dp(12f), dp(12f)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8f), 0, 0, 0)
                    addView(TextView(context).apply {
                        text = layer.name
                        textSize = 12f
                        setTypeface(typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
                        setTextColor(skin.text)
                    })
                    addView(TextView(context).apply {
                        text = "$parts parts · $traces traces" + if (active) " · active" else ""
                        textSize = 9f
                        setTextColor(skin.faint)
                    })
                })
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, dp(5f), 0, 0)
            })
        }

        fun action(label: String, accent: Boolean, onClick: () -> Unit) = panel.addView(TextView(context).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (accent) skin.onAccent else skin.accent)
            setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
            background = rounded(if (accent) skin.accent else blendArgb(skin.raised, skin.accent, 0.1f), 9f)
            isClickable = true
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(7f), 0, 0)
        })
        action("+ Add layer", false) {
            commitEda(eda.withLayerAdded())
            edaHint?.text = "Added ${eda.activeLayer.name}; new parts and traces go on it"
        }
        action("Truth table design", false) { openTruthTable() }
        action("Intelligent redesign", true) { intelligentRedesign() }

        // 3D: the design as a stack of tiers. Redesign then places and routes in 3D.
        fun toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) = panel.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), dp(8f), 0, 0)
            addView(TextView(context).apply {
                text = label
                textSize = 12f
                setTextColor(skin.text)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(android.widget.Switch(context).apply {
                isChecked = on
                contentDescription = label
                setOnCheckedChangeListener { _, checked -> onChange(checked) }
            })
        })
        toggle("3D view", eda.mode3d) { on ->
            commitEda(eda.with3d(on))
            edaHint?.text = if (on) "3D: drag to orbit, pinch to zoom. Intelligent redesign now stacks and routes in 3D." else "Back to the 2D layout"
        }
        if (eda.mode3d) {
            toggle("AR view", CircuitArActivity.showing) { on ->
                if (on) CircuitArActivity.open(context)
            }
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // Back from the AR screen: its switch goes off again.
        if (hasWindowFocus && mode == Mode.EDA) renderEdaPanel()
    }

    private fun openTruthTable() {
        val technology = if (traceKind == TraceKind.FIBER) EdaLogicSynth.Technology.PHOTONIC else EdaLogicSynth.Technology.ELECTRONIC
        EdaTruthTableDialog.show(context, skin, eda.activeLayer.name, technology) { table, tech ->
            edaHint?.text = "Designing ${table.outputs.joinToString()} …"
            val start = eda
            Thread({
                val result = runCatching { EdaLogicSynth.design(start, table, tech, start.activeLayerId) }
                post {
                    result.onSuccess { r ->
                        commitEda(r.design)
                        edaView?.fit()
                        edaHint?.text = r.summary
                        Toast.makeText(context, "Placed ${r.gateCount} gates on ${eda.activeLayer.name}", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        edaHint?.text = "Could not design that table: ${it.message}"
                    }
                }
            }, "prism-eda-synth").apply { isDaemon = true }.start()
        }
    }

    /** Thermal- and speed-aware placement, then shortest least-colliding routes. Off the UI thread. */
    private fun intelligentRedesign() {
        if (eda.session.placed.isEmpty()) {
            edaHint?.text = "Nothing to redesign yet"
            return
        }
        edaHint?.text = if (eda.mode3d) "Intelligent redesign in 3D: stacking for heat and signal speed, then routing in every direction…"
        else "Intelligent redesign: placing for heat and signal speed, then rerouting…"
        val start = eda
        Thread({
            val result = runCatching { if (start.mode3d) Eda3D.redesign(start) else EdaOptimizer.redesign(start) }
            post {
                result.onSuccess { (design, report) ->
                    commitEda(design)
                    edaView?.fit()
                    val b = report.before
                    val a = report.after
                    val text = "Moved ${report.moved} parts · trace length ${b.traceLength} → ${a.traceLength} · " +
                        "collisions ${b.collisions} → ${a.collisions} · high-speed nets ${b.criticalLength} → ${a.criticalLength} · " +
                        "hot-spot score %.2f → %.2f".format(b.thermal, a.thermal)
                    edaHint?.text = text
                    PrismDialogs.Builder(context)
                        .setTitle("Intelligent redesign")
                        .setMessage(text.replace(" · ", "\n"))
                        .setPositiveButton("OK", null)
                        .show()
                }.onFailure { edaHint?.text = "Redesign failed: ${it.message}" }
            }
        }, "prism-eda-redesign").apply { isDaemon = true }.start()
    }

    // ── Component picker ────────────────────────────────────────────────────────────────────

    private fun showPicker() {
        dismissPicker()
        pickerQuery = ""
        pickerTypeOffset = 0
        componentOffsets.clear()
        pickerSelected = null

        val width = (resources.displayMetrics.widthPixels * 0.93f).roundToInt()
            .coerceAtMost(dp(690f))
        val height = (resources.displayMetrics.heightPixels * 0.7f).roundToInt()
            .coerceAtLeast(dp(380f))

        val shell = FrameLayout(context)
        shell.background = rounded(skin.surface, 17f)

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15f), dp(9f), dp(15f), dp(13f))
        }
        shell.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(5f))
        }
        header.addView(TextView(context).apply {
            text = "Add component"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(skin.text)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "✕"
            textSize = 17f
            setTextColor(skin.muted)
            setPadding(dp(9f), dp(2f), dp(9f), dp(2f))
            isClickable = true
            setOnClickListener { dismissPicker() }
        })
        content.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val search = EditText(context).apply {
            hint = "Search power, OPU, OLED, microcontroller or a part"
            textSize = 13f
            setTextColor(skin.text)
            setHintTextColor(skin.faint)
            setSingleLine(true)
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
            background = rounded(skin.raised, 9f)
        }
        content.addView(search, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42f)))

        val pager = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5f), 0, 0)
        }
        val count = TextView(context).apply {
            textSize = 10.5f
            setTextColor(skin.muted)
        }
        pager.addView(count, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fun arrow(text: String, action: () -> Unit): TextView = TextView(context).apply {
            this.text = text
            textSize = 17f
            setTextColor(skin.accent)
            setPadding(dp(12f), dp(2f), dp(12f), dp(2f))
            isClickable = true
            setOnClickListener { action() }
        }
        pager.addView(arrow("‹") {
            pickerTypeOffset = (pickerTypeOffset - 4).coerceAtLeast(0)
            rebuildPicker()
        })
        pager.addView(arrow("›") {
            val size = CircuitCatalog.matching(pickerQuery).size
            pickerTypeOffset = (pickerTypeOffset + 4)
                .coerceAtMost(((size - 1).coerceAtLeast(0) / 4) * 4)
            rebuildPicker()
        })
        content.addView(pager)

        val scroll = ScrollView(context).apply { isFillViewport = true }
        content.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val selected = TextView(context).apply {
            text = "Tap a part to select it"
            textSize = 11f
            setTextColor(skin.muted)
            setPadding(0, dp(6f), 0, dp(4f))
        }
        content.addView(selected)

        val place = TextView(context).apply {
            text = "Place on ${pendingHole?.label ?: "board"}"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(skin.onAccent)
            background = rounded(skin.accent, 9f)
            setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
            isClickable = true
            alpha = 0.45f
            setOnClickListener { placeSelected() }
        }
        content.addView(place, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38f)))

        val grip = TextView(context).apply {
            text = "◢"
            textSize = 15f
            gravity = Gravity.BOTTOM or Gravity.END
            setTextColor(skin.accent)
            var startX = 0f
            var startY = 0f
            var startW = 0
            var startH = 0
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        startW = pickerPopup?.width ?: width
                        startH = pickerPopup?.height ?: height
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val w = (startW + (event.rawX - startX)).roundToInt()
                            .coerceIn(dp(280f), resources.displayMetrics.widthPixels - dp(16f))
                        val h = (startH + (event.rawY - startY)).roundToInt()
                            .coerceIn(dp(300f), resources.displayMetrics.heightPixels - dp(70f))
                        pickerPopup?.update(-1, -1, w, h)
                        true
                    }
                    else -> false
                }
            }
        }
        shell.addView(grip, FrameLayout.LayoutParams(dp(28f), dp(28f), Gravity.END or Gravity.BOTTOM))

        val window = PopupWindow(shell, width, height, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(22f).toFloat()
            setOnDismissListener { pickerPopup = null }
        }
        pickerPopup = window
        pickerSearch = search
        pickerTypeCount = count
        pickerScroll = scroll
        pickerSelectedLabel = selected
        pickerPlaceButton = place

        val startX = (resources.displayMetrics.widthPixels - width) / 2
        val startY = (resources.displayMetrics.heightPixels * 0.17f).roundToInt()
        window.showAtLocation(root, Gravity.TOP or Gravity.START, startX, startY)

        var dragX = 0f
        var dragY = 0f
        var windowX = startX
        var windowY = startY
        header.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragX = event.rawX
                    dragY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    windowX = (windowX + event.rawX - dragX).roundToInt()
                        .coerceIn(dp(8f), (resources.displayMetrics.widthPixels - width - dp(8f)).coerceAtLeast(dp(8f)))
                    windowY = (windowY + event.rawY - dragY).roundToInt()
                        .coerceIn(dp(8f), (resources.displayMetrics.heightPixels - dp(80f)).coerceAtLeast(dp(8f)))
                    dragX = event.rawX
                    dragY = event.rawY
                    window.update(windowX, windowY, -1, -1)
                    true
                }
                else -> false
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                pickerQuery = s?.toString().orEmpty()
                pickerTypeOffset = 0
                componentOffsets.clear()
                pickerSelected = null
                rebuildPicker()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        rebuildPicker()
    }

    private fun rebuildPicker() {
        val scroll = pickerScroll ?: return
        val matches = CircuitCatalog.matching(pickerQuery)
        pickerTypeOffset = pickerTypeOffset.coerceIn(0, ((matches.size - 1).coerceAtLeast(0) / 4) * 4)
        val page = matches.drop(pickerTypeOffset).take(4)
        pickerTypeCount?.text =
            "Types ${if (matches.isEmpty()) 0 else pickerTypeOffset + 1}–" +
                "${(pickerTypeOffset + page.size).coerceAtMost(matches.size)} of ${matches.size}"

        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4f), 0, dp(8f))
        }
        if (page.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "No component types match “$pickerQuery”."
                textSize = 13f
                setTextColor(skin.muted)
                setPadding(dp(4f), dp(24f), dp(4f), dp(24f))
            })
        }
        page.forEach { type ->
            list.addView(typeHeader(type))
            list.addView(typeGrid(type))
        }
        scroll.removeAllViews()
        scroll.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pickerSelectedLabel?.text = pickerSelected?.let { "Selected: ${it.name} (${it.typeName})" } ?: "Tap a part to select it"
        pickerPlaceButton?.alpha = if (pickerSelected == null) 0.45f else 1f
        pickerPlaceButton?.isClickable = pickerSelected != null
    }

    private fun typeHeader(type: CircuitComponentType): View {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, dp(3f))
        }
        header.addView(TextView(context).apply {
            text = type.name
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(skin.text)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (type.programmable) {
            header.addView(TextView(context).apply {
                text = "CODE"
                textSize = 8f
                setTextColor(skin.accent)
                setPadding(dp(5f), dp(2f), dp(5f), dp(2f))
                background = rounded(blendArgb(skin.card, skin.accent, 0.18f), 5f)
            })
        }
        if (type.archetype != ComponentArchetype.GENERIC) {
            header.addView(TextView(context).apply {
                text = type.archetype.name.replace('_', ' ')
                textSize = 7.5f
                setTextColor(skin.warning)
                setPadding(dp(5f), dp(2f), dp(5f), dp(2f))
                background = rounded(skin.raised, 5f)
            })
        }
        val offset = componentOffsets[type.id] ?: 0
        header.addView(TextView(context).apply {
            text = "${offset + 1}–${(offset + 4).coerceAtMost(type.componentCount)}"
            textSize = 9f
            setTextColor(skin.faint)
            setPadding(dp(6f), 0, dp(2f), 0)
        })
        fun arrow(text: String, delta: Int): TextView = TextView(context).apply {
            this.text = text
            textSize = 15f
            setTextColor(skin.accent)
            setPadding(dp(7f), 0, dp(7f), 0)
            setOnClickListener {
                val current = componentOffsets[type.id] ?: 0
                componentOffsets[type.id] = ((current + delta * 4).coerceAtLeast(0)) % type.componentCount
                rebuildPicker()
            }
        }
        header.addView(arrow("‹", -1))
        header.addView(arrow("›", 1))
        return header
    }

    private fun typeGrid(type: CircuitComponentType): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(3f))
        }
        val offset = componentOffsets[type.id] ?: 0
        type.components(offset, 4).forEach { component ->
            val chosen = pickerSelected?.key == component.key
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(3f), dp(4f), dp(3f), dp(4f))
                background = rounded(if (chosen) blendArgb(skin.card, skin.accent, 0.28f) else skin.card, 8f)
                isClickable = true
                setOnClickListener {
                    pickerSelected = component
                    rebuildPicker()
                }
            }
            cell.addView(ComponentThumbView(context).apply {
                this.component = component
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42f)))
            cell.addView(TextView(context).apply {
                text = component.name
                textSize = 8f
                setTextColor(if (chosen) skin.text else skin.muted)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2f), 0, 0)
            })
            row.addView(cell, LinearLayout.LayoutParams(0, dp(84f), 1f).apply {
                setMargins(dp(2f), 0, dp(2f), 0)
            })
        }
        return row
    }

    private fun placeSelected() {
        val chosen = pickerSelected ?: return
        val hole = pendingHole ?: return
        pendingHole = null
        if (mode == Mode.EDA) {
            commitEda(eda.withPart(chosen, hole))
        } else {
            commit(session.withPlaced(chosen, hole))
        }
        dismissPicker()
        if (chosen.programmable) openProgram(chosen)
    }

    private fun openProgram(component: CircuitComponent) {
        val intent = Intent(context, CircuitProgramActivity::class.java).apply {
            putExtra(CircuitProgramActivity.EXTRA_TYPE_ID, component.typeId)
            putExtra(CircuitProgramActivity.EXTRA_TYPE_NAME, component.typeName)
            putExtra(CircuitProgramActivity.EXTRA_PART, component.name)
            putExtra(CircuitProgramActivity.EXTRA_ICON, component.icon)
            putExtra(CircuitProgramActivity.EXTRA_CATEGORY, component.category.name)
        }
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun dismissPicker() {
        pickerPopup?.dismiss()
        pickerPopup = null
        pickerSearch = null
        pickerTypeCount = null
        pickerScroll = null
        pickerSelectedLabel = null
        pickerPlaceButton = null
    }

    // ── Component inspector ─────────────────────────────────────────────────────────────────

    private fun showComponentPopup(placed: PlacedCircuitComponent) {
        dismissInspector()
        val panel = ComponentInspectorView(
            context = context,
            theme = skin,
            placed = placed,
            initialSession = session,
            onClose = { dismissInspector() },
            onToggle = if (placed.component.archetype == ComponentArchetype.LOGIC_INPUT) {
                { on ->
                    val next = session.withSwitch(placed.id, on)
                    if (mode == Mode.EDA) commitEda(eda.withSession(next)) else commit(next)
                }
            } else null,
            onRemove = {
                if (mode == Mode.EDA) commitEda(eda.withoutPart(placed.id)) else commit(session.remove(placed.id))
                dismissInspector()
                Toast.makeText(context, "Removed ${placed.component.name}", Toast.LENGTH_SHORT).show()
            },
        )
        val width = min((resources.displayMetrics.widthPixels * 0.9f).roundToInt(), dp(430f))
        val height = (resources.displayMetrics.heightPixels * 0.62f).roundToInt().coerceAtLeast(dp(420f))
        var left = (resources.displayMetrics.widthPixels - width) / 2
        var top = dp(96f)
        var panelW = width
        var panelH = height
        val window = PopupWindow(panel, width, height, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(24f).toFloat()
            setOnDismissListener { inspectorPopup = null }
        }
        inspectorPopup = window

        var dragX = 0f
        var dragY = 0f
        panel.dragHandle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragX = event.rawX
                    dragY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    left = (left + (event.rawX - dragX)).roundToInt()
                        .coerceIn(dp(8f), (resources.displayMetrics.widthPixels - panelW - dp(8f)).coerceAtLeast(dp(8f)))
                    top = (top + (event.rawY - dragY)).roundToInt()
                        .coerceIn(dp(8f), (resources.displayMetrics.heightPixels - dp(90f)).coerceAtLeast(dp(8f)))
                    dragX = event.rawX
                    dragY = event.rawY
                    window.update(left, top, -1, -1)
                    true
                }
                else -> false
            }
        }
        var resizeX = 0f
        var resizeY = 0f
        panel.resizeHandle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizeX = event.rawX
                    resizeY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    panelW = (panelW + (event.rawX - resizeX)).roundToInt()
                        .coerceIn(dp(300f), resources.displayMetrics.widthPixels - dp(16f))
                    panelH = (panelH + (event.rawY - resizeY)).roundToInt()
                        .coerceIn(dp(380f), resources.displayMetrics.heightPixels - dp(70f))
                    resizeX = event.rawX
                    resizeY = event.rawY
                    window.update(left, top, panelW, panelH)
                    true
                }
                else -> false
            }
        }
        window.showAtLocation(root, Gravity.TOP or Gravity.START, left, top)
    }

    private fun dismissInspector() {
        inspectorPopup?.dismiss()
        inspectorPopup = null
    }

    // ── Multimeter ──────────────────────────────────────────────────────────────────────────

    private fun updateMeter() {
        val hasBoth = session.vcc != null && session.gnd != null
        if (!hasBoth) {
            dismissMeter()
            return
        }
        if (meterPopup == null) showMeter()
        meterPanel?.update(session)
    }

    private fun showMeter() {
        val width = dp(306f)
        val height = dp(382f)
        val panel = MultimeterPanelView(context, skin) {
            meterPanel?.update(session)
        }
        var meterLeft = (resources.displayMetrics.widthPixels - width - dp(14f)).coerceAtLeast(dp(8f))
        var meterTop = dp(88f)
        var meterWidth = width
        var meterHeight = height
        val window = PopupWindow(panel, width, height, false).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(22f).toFloat()
            setOnDismissListener {
                meterPopup = null
                meterPanel = null
            }
        }
        panel.onMove = { dx, dy ->
            meterLeft = (meterLeft + dx).roundToInt().coerceIn(
                dp(8f),
                (resources.displayMetrics.widthPixels - meterWidth - dp(8f)).coerceAtLeast(dp(8f)),
            )
            meterTop = (meterTop + dy).roundToInt().coerceIn(
                dp(8f),
                (resources.displayMetrics.heightPixels - dp(80f)).coerceAtLeast(dp(8f)),
            )
            window.update(meterLeft, meterTop, -1, -1)
        }
        panel.onResize = { dx, dy ->
            meterWidth = (meterWidth + dx.roundToInt()).coerceIn(dp(280f), resources.displayMetrics.widthPixels - dp(16f))
            meterHeight = (meterHeight + dy.roundToInt()).coerceIn(dp(320f), resources.displayMetrics.heightPixels - dp(70f))
            window.update(meterLeft, meterTop, meterWidth, meterHeight)
        }
        meterPanel = panel
        meterPopup = window
        window.showAtLocation(root, Gravity.TOP or Gravity.START, meterLeft, meterTop)
        panel.update(session)
    }

    private fun dismissMeter() {
        meterPopup?.dismiss()
        meterPopup = null
        meterPanel = null
    }

    override fun onDetachedFromWindow() {
        CircuitWorkspace.removeListener(workspaceListener)
        dismissPicker()
        dismissInspector()
        dismissMeter()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).roundToInt()

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

}

/**
 * The endless board. Coordinates are hole indices; the rails are fixed to the viewport edges and
 * are infinite vertically, exactly like the two power lanes on a real breadboard.
 */
private class CircuitBreadboardView(context: Context) : View(context) {

    var session: CircuitSession = CircuitSession()
        set(value) {
            field = value
            lastFrameNanos = 0L
            invalidate()
        }
    var onHoleLongPress: ((BoardHole, Float, Float) -> Unit)? = null
    var onOpenComponent: ((PlacedCircuitComponent) -> Unit)? = null
    var onSessionChanged: ((CircuitSession) -> Unit)? = null
    var theme: CircuitTheme = circuitTheme(context)
        set(value) {
            field = value
            applyTheme()
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val baseSpacing = 25f * density
    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var positioned = false
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downRawX = 0f
    private var downRawY = 0f
    private var moved = false
    private var longPressFired = false
    private var pinchStart = 0f
    private var pinchScale = 1f
    private var pinchFocusX = 0f
    private var pinchFocusY = 0f
    private var pinchBaseOffsetX = 0f
    private var pinchBaseOffsetY = 0f
    private var selected: CircuitNode? = null
    private val touchSlop = dp(5f)
    private val handler = Handler(Looper.getMainLooper())
    private var phase = 0f
    private var lastFrameNanos = 0L
    private var pendingTapAt = 0L
    private var pendingTapX = 0f
    private var pendingTapY = 0f
    private var pendingTapKey: String? = null
    private var pendingTapAction: (() -> Unit)? = null
    private val pendingTap = Runnable {
        val action = pendingTapAction
        pendingTapKey = null
        pendingTapAction = null
        action?.invoke()
    }

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f }
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val holeInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 9f * density
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    }
    private val probePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val probeLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 9f * density
        textAlign = Paint.Align.CENTER
    }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }
    private val electronPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val electronArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wireShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeWidth = 5.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val wirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val longPress = Runnable {
        if (moved || longPressFired) return@Runnable
        longPressFired = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val component = componentAt(downX, downY)
        if (component != null) {
            onOpenComponent?.invoke(component)
        } else {
            onHoleLongPress?.invoke(holeAt(downX, downY), downRawX, downRawY)
        }
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Infinite breadboard with VCC and GND rails. Tap a hole then another to wire."
        applyTheme()
    }

    private fun applyTheme() {
        backgroundPaint.color = theme.board
        gridPaint.color = theme.boardGrid
        holePaint.color = theme.boardHole
        holeInnerPaint.color = theme.boardHoleInner
        labelPaint.color = theme.boardLabel
        probeLabel.color = theme.text
        selectedPaint.color = theme.accent
        electronPaint.color = theme.electron
        electronArrowPaint.color = theme.electron
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!positioned) {
            offsetX = w / 2f
            offsetY = h / 2f
            positioned = true
        }
    }

    private fun xFor(column: Int): Float = offsetX + column * baseSpacing * scale
    private fun yFor(row: Int): Float = offsetY + row * baseSpacing * scale

    private fun railX(rail: PowerRail, column: Int? = null): Float =
        xFor(column ?: CircuitRails.defaultColumn(rail))

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Signal generators are periodic in time, so the frame carries the clock.
        val simulation = session.simulate((SystemClock.uptimeMillis() % 3_600_000L) / 1000.0)
        val running = (simulation.power.isPowered && session.wires.isNotEmpty()) || simulation.logic.signals.isNotEmpty()
        val now = System.nanoTime()
        if (running) {
            if (lastFrameNanos > 0L) {
                phase = (phase + (now - lastFrameNanos) / 1_000_000_000f * 0.62f) % 1f
            }
            lastFrameNanos = now
            postInvalidateOnAnimation()
        } else {
            lastFrameNanos = 0L
            phase = 0f
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
        val spacing = baseSpacing * scale
        val left = ((-offsetX / spacing) - 1).toInt()
        val right = (((width - offsetX) / spacing) + 1).toInt()
        val top = ((-offsetY / spacing) - 1).toInt()
        val bottom = (((height - offsetY) / spacing) + 1).toInt()

        drawRails(canvas, simulation.power)

        for (column in left..right) {
            if (Math.floorMod(column, 5) != 0) continue
            canvas.drawLine(xFor(column), 0f, xFor(column), height.toFloat(), gridPaint)
            if (scale >= 0.8f) {
                canvas.drawText(columnLabel(column), xFor(column) + 4f * density, 14f * density, labelPaint)
            }
        }
        for (row in top..bottom) {
            if (Math.floorMod(row, 5) != 0) continue
            canvas.drawLine(0f, yFor(row), width.toFloat(), yFor(row), gridPaint)
        }

        for (column in left..right) {
            val x = xFor(column)
            if (x < -spacing || x > width + spacing) continue
            if (railAt(x, 0f) != null) continue
            for (row in top..bottom) {
                val y = yFor(row)
                if (y < -spacing || y > height + spacing) continue
                val radius = (2.6f * density * scale).coerceAtLeast(1.8f)
                canvas.drawCircle(x, y, radius, holePaint)
                canvas.drawCircle(x, y, radius * 0.48f, holeInnerPaint)
            }
        }

        drawWires(canvas)
        drawElectronFlow(canvas, simulation)
        drawSpaserLinks(canvas, simulation)
        session.placed.forEach { placed -> drawPlaced(canvas, placed, simulation) }
        session.vcc?.let { drawProbe(canvas, it, "VCC", theme.positive) }
        session.gnd?.let { drawProbe(canvas, it, "GND", theme.negative) }
        selected?.let { node ->
            val point = nodePoint(node) ?: return@let
            canvas.drawCircle(point.x, point.y, dp(11f), selectedPaint)
        }

        if (session.placed.isEmpty() && session.wires.isEmpty()) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.text
                textSize = 13f * density
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("Tap a hole, then another, to wire", width / 2f, height / 2f + 84f * density, paint)
            paint.textSize = 10f * density
            paint.color = theme.faint
            canvas.drawText(
                "Live simulation · long-press for a part · drag to pan · pinch to zoom",
                width / 2f,
                height / 2f + 103f * density,
                paint,
            )
        }
    }

    private fun drawRails(canvas: Canvas, power: CircuitPower) {
        val energized = power.energizedRails
        val spacing = baseSpacing * scale
        val left = ((-offsetX / spacing) - 2).toInt()
        val right = (((width - offsetX) / spacing) + 2).toInt()
        for (lane in CircuitRails.lanesFor(left..right)) for (rail in PowerRail.ALL) {
            val column = CircuitRails.columnFor(rail, lane)
            val x = railX(rail, column)
            if (x < -dp(24f) || x > width + dp(24f)) continue
            val half = dp(9f)
            val on = rail in energized
            val railColor = if (rail.kind == RailKind.VCC) theme.positive else theme.negative
            val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = blendArgb(theme.surface, railColor, if (on) 0.34f else 0.12f)
            }
            val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = blendArgb(theme.surface, railColor, if (on) 0.95f else 0.45f)
                style = Paint.Style.STROKE
                strokeWidth = if (on) 1.6f * density else 1f * density
            }
            canvas.drawRoundRect(
                RectF(x - half, 0f, x + half, height.toFloat()),
                half, half, body,
            )
            canvas.drawRoundRect(
                RectF(x - half, 0f, x + half, height.toFloat()),
                half, half, border,
            )
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = blendArgb(theme.muted, railColor, if (on) 0.55f else 0.25f)
                textSize = 7.5f * density
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }
            var y = 58f * density
            while (y < height) {
                canvas.save()
                canvas.rotate(-90f, x, y)
                canvas.drawText(rail.label, x, y + 3f * density, text)
                canvas.restore()
                y += 170f * density
            }
        }
    }

    private fun drawWires(canvas: Canvas) {
        session.wires.forEach { wire ->
            val from = nodePoint(wire.from) ?: return@forEach
            val to = nodePoint(wire.to) ?: return@forEach
            canvas.drawLine(from.x, from.y, to.x, to.y, wireShadow)
            wirePaint.color = wire.color
            canvas.drawLine(from.x, from.y, to.x, to.y, wirePaint)
        }
    }

    private fun drawSpaserLinks(canvas: Canvas, simulation: CircuitSimulation) {
        simulation.spaserLinks.forEach { link ->
            val emitter = session.placedById(link.emitterId) ?: return@forEach
            val receiver = session.placedById(link.receiverId) ?: return@forEach
            val a = PointF(xFor(emitter.hole.column), yFor(emitter.hole.row))
            val b = PointF(xFor(receiver.hole.column), yFor(receiver.hole.row))
            val color = spaserBandColor(link.band)
            val beam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                alpha = if (link.field == SpaserField.NEAR) 190 else 120
                strokeWidth = (if (link.field == SpaserField.NEAR) 2.2f else 1.3f) * density
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(a.x, a.y, b.x, b.y, beam)
            canvas.drawCircle(a.x, a.y, 4f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
            canvas.drawCircle(
                b.x, b.y, 6f * density,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color
                    style = Paint.Style.STROKE
                    strokeWidth = max(1f, 1.4f * density)
                },
            )
        }
    }

    private fun drawPlaced(canvas: Canvas, placed: PlacedCircuitComponent, simulation: CircuitSimulation) {
        val look = CircuitVisuals.appearance(placed.component)
        val spacing = baseSpacing * scale
        val cx = xFor(placed.hole.column)
        val cy = yFor(placed.hole.row)
        val w = (look.widthHoles * spacing).coerceAtLeast(22f * density)
        val h = (look.heightHoles * spacing).coerceAtLeast(18f * density)
        val output = simulation.outputFor(placed.id)
        CircuitArt.drawBody(canvas, placed.component, cx, cy, w, h, density, output = output, phase = phase)
        val connected = CircuitPins.pinsFor(placed.component)
            .filter { pin -> session.wires.any { it.touches(CircuitNode.Pin(placed.id, pin.id)) } }
            .map { it.id }
            .toSet()
        CircuitArt.drawPins(
            canvas,
            placed.component,
            cx,
            cy,
            w,
            h,
            density,
            labels = scale >= 0.95f,
            connected = connected,
        )
        val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (simulation.power.isPowered(placed.id)) theme.accent else theme.faint
        }
        canvas.drawCircle(cx + w / 2f - 3f * density, cy - h / 2f + 3f * density, 2.4f * density, badge)
        drawOutputBeam(canvas, output, cx, cy, w, h)
        if (placed.component.programmable) {
            val code = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.accent
                textSize = 6.5f * density
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("CODE", cx, cy + h / 2f + 9f * density, code)
        }
    }

    /** A laser can or optical pickup emits only while its supply is live. */
    private fun drawOutputBeam(
        canvas: Canvas,
        output: CircuitOutputState?,
        cx: Float,
        cy: Float,
        width: Float,
        height: Float,
    ) {
        if (output == null || output.level <= 0f) return
        if (output.kind != CircuitOutputKind.LASER && output.kind != CircuitOutputKind.OPTICAL_PICKUP) return
        val startX = cx + width * 0.1f
        val startY = cy - height * 0.06f
        val endX = cx + width * (if (output.kind == CircuitOutputKind.OPTICAL_PICKUP) 0.95f else 1.55f)
        val endY = cy + height * (if (output.kind == CircuitOutputKind.OPTICAL_PICKUP) 0.6f else -0.06f)
        val beam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argbWithAlpha(output.color, (70 + 90 * output.level).toInt())
            strokeWidth = 4.2f * density
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(startX, startY, endX, endY, beam)
        beam.color = argbWithAlpha(output.color, (150 + 80 * output.level).toInt())
        beam.strokeWidth = 1.5f * density
        canvas.drawLine(startX, startY, endX, endY, beam)
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argbWithAlpha(output.color, (40 * output.level).toInt())
        }
        canvas.drawCircle(endX, endY, 7f * density * output.level, halo)
    }

    private fun drawElectronFlow(canvas: Canvas, simulation: CircuitSimulation) {
        if (simulation.electronFlow.isEmpty()) return
        val dots = electronPaint
        dots.color = theme.electron
        val arrows = electronArrowPaint
        arrows.color = theme.electron
        session.wires.forEach { wire ->
            val direction = simulation.directionFor(wire)
            if (direction == 0) return@forEach
            val a = nodePoint(wire.from) ?: return@forEach
            val b = nodePoint(wire.to) ?: return@forEach
            val from = if (direction > 0) a else b
            val to = if (direction > 0) b else a
            val length = hypot(to.x - from.x, to.y - from.y)
            if (length < dp(10f)) return@forEach
            val ux = (to.x - from.x) / length
            val uy = (to.y - from.y) / length
            val count = (length / dp(54f)).roundToInt().coerceIn(1, 6)
            for (index in 0 until count) {
                val t = (phase + index.toFloat() / count) % 1f
                val x = from.x + (to.x - from.x) * t
                val y = from.y + (to.y - from.y) * t
                dots.color = argbWithAlpha(theme.electron, 55)
                canvas.drawCircle(x, y, 6f * density, dots)
                dots.color = theme.electron
                canvas.drawCircle(x, y, 2.4f * density, dots)
                val tipX = x + ux * 5f * density
                val tipY = y + uy * 5f * density
                val path = Path().apply {
                    moveTo(tipX, tipY)
                    lineTo(x - uy * 3f * density, y + ux * 3f * density)
                    lineTo(x + uy * 3f * density, y - ux * 3f * density)
                    close()
                }
                canvas.drawPath(path, arrows)
            }
        }
    }

    private fun drawProbe(canvas: Canvas, hole: BoardHole, label: String, color: Int) {
        val x = xFor(hole.column)
        val y = yFor(hole.row)
        probePaint.color = color
        probePaint.style = Paint.Style.FILL
        canvas.drawCircle(x, y, 9f * density, probePaint)
        probePaint.style = Paint.Style.STROKE
        probePaint.strokeWidth = 2f * density
        probePaint.color = theme.surface
        canvas.drawCircle(x, y, 9f * density, probePaint)
        probePaint.style = Paint.Style.FILL
        canvas.drawText(label, x, y - 13f * density, probeLabel)
    }

    private fun nodePoint(node: CircuitNode): PointF? = when (node) {
        is CircuitNode.Hole -> PointF(xFor(node.hole.column), yFor(node.hole.row))
        is CircuitNode.Rail -> PointF(railX(node.rail, node.column), yFor(node.row))
        is CircuitNode.Pin -> {
            val placed = session.placedById(node.componentId)
            if (placed == null) null
            else {
                val look = CircuitVisuals.appearance(placed.component)
                val spacing = baseSpacing * scale
                val w = (look.widthHoles * spacing).coerceAtLeast(22f * density)
                val h = (look.heightHoles * spacing).coerceAtLeast(18f * density)
                val target = CircuitArt.pinTargets(
                    placed.component,
                    xFor(placed.hole.column),
                    yFor(placed.hole.row),
                    w,
                    h,
                    density,
                ).firstOrNull { it.pin.id == node.pinId }
                target?.let { PointF(it.tipX, it.tipY) }
            }
        }
    }

    private fun pinAt(x: Float, y: Float): CircuitNode.Pin? {
        val radius = max(dp(13f), baseSpacing * scale * 0.52f)
        var best: CircuitNode.Pin? = null
        var bestDistance = Float.MAX_VALUE
        for (placed in session.placed.asReversed()) {
            val look = CircuitVisuals.appearance(placed.component)
            val spacing = baseSpacing * scale
            val w = (look.widthHoles * spacing).coerceAtLeast(22f * density)
            val h = (look.heightHoles * spacing).coerceAtLeast(18f * density)
            val targets = CircuitArt.pinTargets(
                placed.component,
                xFor(placed.hole.column),
                yFor(placed.hole.row),
                w,
                h,
                density,
            )
            targets.forEach { target ->
                val distance = hypot(x - target.tipX, y - target.tipY)
                if (distance <= radius && distance < bestDistance) {
                    bestDistance = distance
                    best = CircuitNode.Pin(placed.id, target.pin.id)
                }
            }
        }
        return best
    }

    private fun componentAt(x: Float, y: Float): PlacedCircuitComponent? {
        for (placed in session.placed.asReversed()) {
            val look = CircuitVisuals.appearance(placed.component)
            val spacing = baseSpacing * scale
            val w = (look.widthHoles * spacing).coerceAtLeast(22f * density)
            val h = (look.heightHoles * spacing).coerceAtLeast(18f * density)
            val cx = xFor(placed.hole.column)
            val cy = yFor(placed.hole.row)
            if (x >= cx - w / 2f - dp(4f) && x <= cx + w / 2f + dp(4f) &&
                y >= cy - h / 2f - dp(4f) && y <= cy + h / 2f + dp(4f)
            ) {
                return placed
            }
        }
        return null
    }

    private fun railAt(x: Float, y: Float): CircuitNode.Rail? {
        if (y < 0f || y > height) return null
        val spacing = baseSpacing * scale
        val left = ((-offsetX / spacing) - 2).toInt()
        val right = (((width - offsetX) / spacing) + 2).toInt()
        for (lane in CircuitRails.lanesFor(left..right)) for (rail in PowerRail.ALL) {
            val column = CircuitRails.columnFor(rail, lane)
            if (abs(x - railX(rail, column)) <= dp(13f)) {
                return CircuitNode.Rail(rail, holeAt(x, y).row, column)
            }
        }
        return null
    }

    private fun handleTap(x: Float, y: Float) {
        val pin = pinAt(x, y)
        if (pin != null) {
            cancelPendingTap()
            selectOrWire(pin)
            return
        }
        val rail = railAt(x, y)
        if (rail != null) {
            cancelPendingTap()
            selectOrWire(rail)
            return
        }
        val component = componentAt(x, y)
        val wire = if (component == null) wireAt(x, y) else null
        if (component != null || wire != null) {
            val now = SystemClock.uptimeMillis()
            val sameSpot = abs(x - pendingTapX) <= touchSlop * 2f && abs(y - pendingTapY) <= touchSlop * 2f
            if (pendingTapKey != null && now - pendingTapAt <= 350L && sameSpot) {
                val key = pendingTapKey
                cancelPendingTap()
                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                when {
                    key?.startsWith("part:") == true -> {
                        selected = null
                        val updated = session.remove(key.removePrefix("part:"))
                        session = updated
                        onSessionChanged?.invoke(updated)
                    }
                    key?.startsWith("wire:") == true -> {
                        selected = null
                        val updated = session.withoutWire(key.removePrefix("wire:"))
                        session = updated
                        onSessionChanged?.invoke(updated)
                    }
                }
                return
            }
            cancelPendingTap()
            pendingTapAt = now
            pendingTapX = x
            pendingTapY = y
            if (wire != null) {
                pendingTapKey = "wire:${wire.id}"
                pendingTapAction = {}
            } else if (component != null) {
                pendingTapKey = "part:${component.id}"
                pendingTapAction = {
                    selected = null
                    invalidate()
                    onOpenComponent?.invoke(component)
                }
            }
            handler.postDelayed(pendingTap, 350L)
            return
        }
        cancelPendingTap()
        selectOrWire(CircuitNode.Hole(holeAt(x, y)))
    }

    private fun cancelPendingTap() {
        handler.removeCallbacks(pendingTap)
        pendingTapKey = null
        pendingTapAction = null
    }

    private fun wireAt(x: Float, y: Float): CircuitWire? {
        val radius = dp(10f)
        var best: CircuitWire? = null
        var bestDistance = Float.MAX_VALUE
        session.wires.asReversed().forEach { wire ->
            val a = nodePoint(wire.from) ?: return@forEach
            val b = nodePoint(wire.to) ?: return@forEach
            val distance = segmentDistance(x, y, a.x, a.y, b.x, b.y)
            if (distance <= radius && distance < bestDistance) {
                bestDistance = distance
                best = wire
            }
        }
        return best
    }

    private fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared == 0f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / lengthSquared).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    private fun selectOrWire(node: CircuitNode) {
        val first = selected
        if (first == null) {
            selected = node
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
            return
        }
        if (first.key == node.key) {
            selected = null
            invalidate()
            return
        }
        val updated = session.withWire(first, node)
        val added = updated.wires.size > session.wires.size
        selected = null
        if (added) {
            session = updated
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            onSessionChanged?.invoke(updated)
        }
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(longPress)
                downX = event.x
                downY = event.y
                downRawX = event.rawX
                downRawY = event.rawY
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = event.x
                lastY = event.y
                moved = false
                longPressFired = false
                if (event.pointerCount == 1) handler.postDelayed(longPress, 520L)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                handler.removeCallbacks(longPress)
                moved = true
                if (event.pointerCount >= 2) {
                    pinchStart = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    pinchScale = scale
                    pinchFocusX = (event.getX(0) + event.getX(1)) / 2f
                    pinchFocusY = (event.getY(0) + event.getY(1)) / 2f
                    pinchBaseOffsetX = offsetX
                    pinchBaseOffsetY = offsetY
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    if (pinchStart > 0f) {
                        val distance = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                        val nextScale = (pinchScale * (distance / pinchStart)).coerceIn(0.55f, 2.6f)
                        val ratio = nextScale / pinchScale
                        // Keep the board point under the fingers fixed while the scale changes.
                        offsetX = pinchFocusX + (pinchBaseOffsetX - pinchFocusX) * ratio
                        offsetY = pinchFocusY + (pinchBaseOffsetY - pinchFocusY) * ratio
                        scale = nextScale
                        invalidate()
                    }
                    moved = true
                    return true
                }
                val dx = event.x - lastX
                val dy = event.y - lastY
                if (abs(event.x - downX) + abs(event.y - downY) > touchSlop) {
                    moved = true
                    cancelPendingTap()
                    handler.removeCallbacks(longPress)
                    offsetX += dx
                    offsetY += dy
                    invalidate()
                }
                lastX = event.x
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                pinchStart = 0f
                lastX = event.x
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!moved && !longPressFired) {
                    handleTap(event.x, event.y)
                    performClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                parent?.requestDisallowInterceptTouchEvent(false)
                moved = true
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(longPress)
        cancelPendingTap()
        lastFrameNanos = 0L
        super.onDetachedFromWindow()
    }

    private fun holeAt(x: Float, y: Float): BoardHole {
        val spacing = baseSpacing * scale
        return BoardHole(
            column = ((x - offsetX) / spacing).roundToInt(),
            row = ((y - offsetY) / spacing).roundToInt(),
        )
    }

    private fun columnLabel(column: Int): String {
        var value = column.coerceAtLeast(0) + 1
        val text = StringBuilder()
        while (value > 0) {
            value -= 1
            text.append(('A'.code + value % 26).toChar())
            value /= 26
        }
        return text.reverse().toString()
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}

/** The movable, resizable component popup: large real-world art plus every pin and its net. */
private class ComponentInspectorView(
    context: Context,
    private val theme: CircuitTheme,
    private val placed: PlacedCircuitComponent,
    private val initialSession: CircuitSession,
    onClose: () -> Unit,
    onRemove: () -> Unit,
    onToggle: ((Boolean) -> Unit)? = null,
) : FrameLayout(context) {

    val dragHandle: View
    val resizeHandle: View

    init {
        background = GradientDrawable().apply {
            setColor(theme.surface)
            cornerRadius = dp(18f).toFloat()
            setStroke(dp(1f), theme.divider)
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(9f), dp(14f), dp(13f))
        }
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4f))
        }
        header.addView(TextView(context).apply {
            text = "COMPONENT"
            textSize = 9f
            letterSpacing = 0.12f
            setTextColor(theme.accent)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "✕"
            textSize = 17f
            setTextColor(theme.muted)
            setPadding(dp(10f), dp(1f), dp(2f), dp(3f))
            isClickable = true
            setOnClickListener { onClose() }
        })
        content.addView(header)
        dragHandle = header

        val art = ComponentArtView(context).apply {
            this.theme = this@ComponentInspectorView.theme
            component = placed.component
            session = initialSession
            placedId = placed.id
        }
        if (onToggle != null) {
            // A switch is flipped by tapping it in the component view, like the real thing.
            art.isClickable = true
            art.contentDescription = "Switch: tap to flip"
            art.setOnClickListener {
                val current = art.session ?: initialSession
                val on = current.switches[placed.id] != true
                art.session = current.withSwitch(placed.id, on)
                art.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onToggle(on)
            }
        }
        content.addView(art, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(190f)))

        content.addView(TextView(context).apply {
            text = placed.component.name
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(theme.text)
            setPadding(0, dp(8f), 0, 0)
        })
        content.addView(TextView(context).apply {
            text = "${placed.component.typeName} · ${placed.hole.label}"
            textSize = 10.5f
            setTextColor(theme.muted)
        })

        val power = initialSession.power()
        val powered = power.isPowered(placed.id)
        content.addView(TextView(context).apply {
            text = when {
                powered && power.voltage > 0.0 -> "POWERED · %.2f V · %d live nets".format(power.voltage, power.energizedNets)
                powered -> "POWERED"
                power.sources == 0 -> "UNPOWERED · no power source in this circuit"
                else -> "UNPOWERED · connect this part to an energised rail or net"
            }
            textSize = 9.5f
            setTextColor(if (powered) theme.accent else theme.warning)
            setPadding(0, dp(5f), 0, dp(7f))
        })

        content.addView(TextView(context).apply {
            text = "PINS"
            textSize = 9f
            letterSpacing = 0.1f
            setTextColor(theme.faint)
            setPadding(0, dp(2f), 0, dp(3f))
        })

        val pinScroll = ScrollView(context)
        val pinList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        CircuitPins.pinsFor(placed.component).forEach { pin ->
            val node = CircuitNode.Pin(placed.id, pin.id)
            val links = initialSession.wires.filter { it.touches(node) }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
                background = rounded(
                    if (links.isEmpty()) theme.raised else blendArgb(theme.raised, theme.accent, 0.16f),
                    7f,
                )
            }
            row.addView(TextView(context).apply {
                text = pin.label
                textSize = 12f
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(if (links.isEmpty()) theme.muted else theme.accent)
            }, LinearLayout.LayoutParams(dp(46f), LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(TextView(context).apply {
                text = when (pin.role) {
                    PinRole.POWER -> "power"
                    PinRole.GROUND -> "ground"
                    PinRole.OUTPUT -> "output"
                    PinRole.SIGNAL -> "signal"
                }
                textSize = 8.5f
                setTextColor(theme.faint)
                setPadding(0, 0, dp(6f), 0)
            })
            row.addView(TextView(context).apply {
                text = if (links.isEmpty()) "not connected" else links.joinToString("  ·  ") {
                    "${it.id} → ${it.other(node).describe(initialSession)}"
                }
                textSize = 9f
                setTextColor(if (links.isEmpty()) theme.faint else theme.text)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            pinList.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(0, 0, 0, dp(3f)) })
        }
        pinScroll.addView(pinList)
        content.addView(pinScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        content.addView(TextView(context).apply {
            text = "Remove component"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(theme.destructive)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = rounded(blendArgb(theme.raised, theme.destructive, 0.12f), 8f)
            isClickable = true
            setOnClickListener { onRemove() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36f)).apply {
            setMargins(0, dp(6f), 0, 0)
        })

        val grip = TextView(context).apply {
            text = "◢"
            textSize = 15f
            gravity = Gravity.BOTTOM or Gravity.END
            setTextColor(theme.accent)
        }
        addView(grip, LayoutParams(dp(28f), dp(28f), Gravity.END or Gravity.BOTTOM))
        resizeHandle = grip
    }

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).roundToInt()
}

private fun CircuitWire.other(node: CircuitNode): CircuitNode =
    if (from.key == node.key) to else from

/**
 * The OLED face and the seven-position dial. The dial is drawn rather than seven radio buttons so
 * it can be rotated with a finger; the reading is supplied by [CircuitSession].
 */
private class MultimeterPanelView(
    context: Context,
    private val theme: CircuitTheme,
    private val onModeChanged: (MeterMode) -> Unit,
) : FrameLayout(context) {

    private var session = CircuitSession()
    private var mode = MeterMode.VOLTAGE
    private val display = TextView(context)
    private val modeLabel = TextView(context)
    private val dial = MeterDialView(context, theme) { selected ->
        mode = selected
        render()
        onModeChanged(selected)
    }

    init {
        background = GradientDrawable().apply {
            setColor(theme.surface)
            cornerRadius = dp(18f).toFloat()
            setStroke(dp(1f), theme.divider)
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(12f))
        }
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "MULTIMETER"
            textSize = 10f
            letterSpacing = 0.12f
            setTextColor(theme.muted)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "✦"
            textSize = 13f
            setTextColor(theme.accent)
        })
        content.addView(header)
        var dragX = 0f
        var dragY = 0f
        header.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragX = event.rawX
                    dragY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    onMove?.invoke(event.rawX - dragX, event.rawY - dragY)
                    dragX = event.rawX
                    dragY = event.rawY
                    true
                }
                else -> false
            }
        }

        modeLabel.text = mode.label.uppercase()
        modeLabel.textSize = 9f
        modeLabel.setTextColor(theme.accent)
        modeLabel.gravity = Gravity.END
        content.addView(modeLabel)

        display.apply {
            text = "—"
            textSize = 30f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(theme.accent)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
            background = GradientDrawable().apply {
                setColor(theme.background)
                cornerRadius = dp(8f).toFloat()
                setStroke(dp(1f), theme.divider)
            }
        }
        content.addView(display, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(96f)))
        content.addView(dial, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        content.addView(TextView(context).apply {
            text = "drag the dial · drag header · resize corner"
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(theme.faint)
        })

        val grip = TextView(context).apply {
            text = "◢"
            textSize = 15f
            gravity = Gravity.BOTTOM or Gravity.END
            setTextColor(theme.faint)
            var startX = 0f
            var startY = 0f
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        onResize?.invoke(event.rawX - startX, event.rawY - startY)
                        startX = event.rawX
                        startY = event.rawY
                        true
                    }
                    else -> false
                }
            }
        }
        addView(grip, LayoutParams(dp(24f), dp(24f), Gravity.END or Gravity.BOTTOM))
    }

    var onMove: ((Float, Float) -> Unit)? = null
    var onResize: ((Float, Float) -> Unit)? = null

    fun update(newSession: CircuitSession) {
        session = newSession
        render()
    }

    private fun render() {
        val reading = session.reading(mode)
        display.text = reading?.display ?: "—"
        modeLabel.text = mode.label.uppercase()
        dial.selected = mode
        dial.invalidate()
    }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).roundToInt()
}

private class MeterDialView(
    context: Context,
    private val theme: CircuitTheme,
    private val onMode: (MeterMode) -> Unit,
) : View(context) {

    var selected: MeterMode = MeterMode.VOLTAGE
    private val modes = MeterMode.entries
    private val density = resources.displayMetrics.density
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = theme.faint
        strokeWidth = 1.2f * density
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = theme.accent
        strokeWidth = 2.4f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = theme.muted
        textSize = 8f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = theme.accent
        textSize = 9f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) * 0.41f
        val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.raised
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius + 7f * density, outer)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.divider
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        canvas.drawCircle(cx, cy, radius, ring)
        modes.forEachIndexed { index, mode ->
            val angle = Math.toRadians(index * 360.0 / modes.size - 90.0)
            val inner = radius * 0.78f
            val outerX = cx + cos(angle).toFloat() * radius
            val outerY = cy + sin(angle).toFloat() * radius
            val innerX = cx + cos(angle).toFloat() * inner
            val innerY = cy + sin(angle).toFloat() * inner
            canvas.drawLine(innerX, innerY, outerX, outerY, tickPaint)
            val labelX = cx + cos(angle).toFloat() * radius * 0.61f
            val labelY = cy + sin(angle).toFloat() * radius * 0.61f + 3f * density
            textPaint.color = if (mode == selected) theme.accent else theme.muted
            canvas.drawText(mode.label.replace("High voltage", "HV"), labelX, labelY, textPaint)
        }
        val angle = Math.toRadians(selected.ordinal * 360.0 / modes.size - 90.0)
        canvas.drawLine(
            cx,
            cy,
            cx + cos(angle).toFloat() * radius * 0.57f,
            cy + sin(angle).toFloat() * radius * 0.57f,
            needlePaint,
        )
        canvas.drawCircle(cx, cy, 4.5f * density, selectedPaint)
        selectedPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(selected.label, cx, cy + radius * 0.35f, selectedPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
            val cx = width / 2f
            val cy = height / 2f
            val angle = Math.toDegrees(atan2((event.y - cy).toDouble(), (event.x - cx).toDouble())) + 90.0
            val normalized = ((angle % 360.0) + 360.0) % 360.0
            val index = (normalized / (360.0 / modes.size)).roundToInt() % modes.size
            val next = modes[index]
            if (next != selected) {
                selected = next
                invalidate()
                onMode(next)
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) performClick()
            return true
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
