package com.prism.launcher.circuits

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.theme.PrismDialogs

/**
 * Truth-table based design.
 *
 * Inputs and outputs are counted at the top; the truth statement and the editable table below stay
 * in step: typing a statement fills the table, editing the table rewrites the statement as its
 * canonical sum of minterms, and Minimize replaces it with the K-map-minimised form. Design hands the
 * table to [EdaLogicSynth], which picks the gates and places them on the selected layer.
 */
object EdaTruthTableDialog {

    private const val MAX_INPUTS = 6
    private const val MAX_OUTPUTS = 6

    fun show(
        context: Context,
        theme: CircuitTheme,
        layerName: String,
        technology: EdaLogicSynth.Technology,
        onDesign: (TruthTable, EdaLogicSynth.Technology) -> Unit,
    ) {
        var table = TruthTable(listOf("A", "B"), listOf("S", "C"), listOf(
            listOf(TruthValue.ZERO, TruthValue.ONE, TruthValue.ONE, TruthValue.ZERO),
            listOf(TruthValue.ZERO, TruthValue.ZERO, TruthValue.ZERO, TruthValue.ONE),
        ))
        var syncing = false
        val dp = { v: Float -> (v * context.resources.displayMetrics.density).toInt() }

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(6f), dp(18f), dp(4f))
        }
        fun label(text: String) = TextView(context).apply {
            this.text = text; textSize = 11f; setTextColor(theme.muted); setPadding(0, dp(8f), 0, dp(3f))
        }
        fun field(hint: String, number: Boolean) = EditText(context).apply {
            this.hint = hint
            textSize = 14f
            setTextColor(theme.text)
            setHintTextColor(theme.faint)
            inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }

        // ── Counts ──
        val counts = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val inputsField = field("Inputs", true).apply { setText("2") }
        val outputsField = field("Outputs", true).apply { setText("2") }
        counts.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Input columns (1–$MAX_INPUTS)")); addView(inputsField)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        counts.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), 0, 0, 0)
            addView(label("Output columns (sum, carry, …)")); addView(outputsField)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(counts)

        // ── Statement + Minimize ──
        column.addView(label("Truth statement  ·  e.g.  S = A ⊕ B; C = AB   (NOT: A' !A  AND: AB A·B  OR: A+B  XOR: A^B)"))
        val statementRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val statement = field("S = A^B; C = AB", false).apply {
            typeface = Typeface.MONOSPACE
            minLines = 2
        }
        val minimize = TextView(context).apply {
            text = "Minimize"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(theme.onAccent)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = GradientDrawable().apply { setColor(theme.accent); cornerRadius = dp(9f).toFloat() }
            isClickable = true
        }
        statementRow.addView(statement, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statementRow.addView(minimize, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        column.addView(statementRow)
        val status = TextView(context).apply { textSize = 10.5f; setTextColor(theme.faint); setPadding(0, dp(3f), 0, dp(4f)) }
        column.addView(status)

        // ── Table ──
        column.addView(label("Truth table  ·  tap a column name to rename it · tap an output cell to cycle 0 → 1 → X (don't care)"))
        val tableHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val horizontal = HorizontalScrollView(context).apply { addView(tableHost) }
        column.addView(horizontal)
        column.addView(TextView(context).apply {
            text = "Design places the gates on “$layerName” with ${technology.label.lowercase()}" +
                " — gates the catalogue lacks are built from the ones it has."
            textSize = 10.5f
            setTextColor(theme.muted)
            setPadding(0, dp(10f), 0, 0)
        })

        fun canonical(t: TruthTable): String = TruthStatement(t.outputs.indices.map { o ->
            val ones = t.minterms(o)
            t.outputs[o] to when {
                ones.isEmpty() -> BoolExpr.Const(false)
                ones.size == t.rows -> BoolExpr.Const(true)
                else -> BoolExpr.Or(ones.map { Implicant(it, 0).toExpr(t.inputs) }).let { if (ones.size == 1) it.terms[0] else it }
            }
        }).render()

        lateinit var render: () -> Unit
        lateinit var rename: (Boolean, Int) -> Unit
        fun setStatement(text: String) {
            syncing = true
            statement.setText(text)
            syncing = false
        }
        render = {
            tableHost.removeAllViews()
            val cellW = dp(44f)
            val cellH = dp(30f)
            fun cell(text: String, header: Boolean, output: Boolean, onTap: (() -> Unit)? = null) = TextView(context).apply {
                this.text = text
                gravity = Gravity.CENTER
                textSize = if (header) 12f else 13f
                setTypeface(Typeface.MONOSPACE, if (header) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(when {
                    header -> theme.accent
                    output && text == "1" -> theme.text
                    output && text == "X" -> theme.warning
                    else -> theme.muted
                })
                background = GradientDrawable().apply {
                    setColor(if (output) blendArgb(theme.raised, theme.accent, 0.08f) else theme.raised)
                    setStroke(1, theme.divider)
                }
                if (onTap != null) { isClickable = true; setOnClickListener { onTap() } }
            }
            // Header cells rename their column.
            val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            table.inputs.forEachIndexed { i, name ->
                header.addView(cell("$name ✎", true, false) { rename(true, i) }, LinearLayout.LayoutParams(cellW, cellH))
            }
            header.addView(View(context), LinearLayout.LayoutParams(dp(8f), cellH))
            table.outputs.forEachIndexed { o, name ->
                header.addView(cell("$name ✎", true, true) { rename(false, o) }, LinearLayout.LayoutParams(cellW, cellH))
            }
            tableHost.addView(header)
            val rowsBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            for (row in 0 until table.rows) {
                val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                table.inputs.indices.forEach { i ->
                    line.addView(cell(if (table.inputBit(row, i)) "1" else "0", false, false), LinearLayout.LayoutParams(cellW, cellH))
                }
                line.addView(View(context), LinearLayout.LayoutParams(dp(8f), cellH))
                table.outputs.indices.forEach { o ->
                    line.addView(cell(table.values[o][row].symbol, false, true) {
                        table = table.with(o, row, table.values[o][row].next())
                        setStatement(canonical(table))
                        status.text = "Statement rewritten from the table · Minimize to simplify it"
                        render()
                    }, LinearLayout.LayoutParams(cellW, cellH))
                }
                rowsBox.addView(line)
            }
            val scroll = ScrollView(context).apply { addView(rowsBox) }
            tableHost.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, minOf(table.rows, 8) * cellH))
        }

        rename = { input, index ->
            val current = if (input) table.inputs[index] else table.outputs[index]
            val others = (table.inputs + table.outputs) - current
            val field = EditText(context).apply {
                setText(current)
                setSelection(current.length)
                isSingleLine = true
                textSize = 16f
                setTextColor(theme.text)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            val problem = TextView(context).apply { textSize = 11f; setTextColor(theme.destructive) }
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20f), dp(4f), dp(20f), 0)
                addView(TextView(context).apply {
                    text = "Single letters, or names with a lowercase letter or digit (Cin, Sum, A1)."
                    textSize = 11f
                    setTextColor(theme.muted)
                })
                addView(field)
                addView(problem)
            }
            val dialog = PrismDialogs.Builder(context)
                .setTitle(if (input) "Rename input column" else "Rename output column")
                .setView(box)
                .setPositiveButton("Rename", null)
                .setNegativeButton("Cancel", null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                    val name = field.text.toString().trim()
                    val error = TruthTable.nameProblem(name, others)
                    if (error != null) {
                        problem.text = error
                    } else {
                        table = table.renamed(input, index, name)
                        setStatement(canonical(table))
                        status.text = "Renamed $current to $name"
                        render()
                        dialog.dismiss()
                    }
                }
            }
            dialog.show()
        }

        fun resize() {
            val n = inputsField.text.toString().toIntOrNull()?.coerceIn(1, MAX_INPUTS) ?: return
            val m = outputsField.text.toString().toIntOrNull()?.coerceIn(1, MAX_OUTPUTS) ?: return
            if (n == table.inputs.size && m == table.outputs.size) return
            // Columns that remain keep the names the user gave them.
            val names = TruthTable.keepNames(table.inputs, n, table.outputs)
            val outs = (0 until m).map { table.outputs.getOrNull(it) ?: if (m == 1) "F" else "F$it" }
            // Keep every value whose row still exists (inputs added on the right).
            val values = (0 until m).map { o ->
                List(1 shl n) { row ->
                    val old = table.values.getOrNull(o)
                    if (old != null && n >= table.inputs.size) old.getOrNull(row shr (n - table.inputs.size)) ?: TruthValue.ZERO
                    else old?.getOrNull(row shl (table.inputs.size - n)) ?: TruthValue.ZERO
                }
            }
            table = TruthTable(names, outs, values)
            setStatement(canonical(table))
            render()
        }
        val countWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { if (!syncing) resize() }
        }
        inputsField.addTextChangedListener(countWatcher)
        outputsField.addTextChangedListener(countWatcher)

        statement.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (syncing) return
                val text = s?.toString().orEmpty()
                if (text.isBlank()) return
                runCatching {
                    val parsed = TruthStatement.parse(text, table.outputs)
                    val vars = parsed.variables()
                    require(vars.size <= MAX_INPUTS) { "At most $MAX_INPUTS inputs" }
                    require(parsed.outputs.size <= MAX_OUTPUTS) { "At most $MAX_OUTPUTS outputs" }
                    // Keep the table's input order when the statement uses the same names.
                    val inputs = if (vars.all { it in table.inputs } && table.inputs.size <= MAX_INPUTS) table.inputs else vars
                    TruthTable.fromStatement(parsed, inputs)
                }.onSuccess { next ->
                    table = next
                    syncing = true
                    inputsField.setText(next.inputs.size.toString())
                    outputsField.setText(next.outputs.size.toString())
                    syncing = false
                    status.text = "${next.inputs.size} inputs · ${next.outputs.size} outputs · ${next.rows} rows"
                    render()
                }.onFailure { status.text = it.message ?: "Not a valid statement yet" }
            }
        })

        minimize.setOnClickListener {
            val minimized = KMap.minimizedStatement(table)
            setStatement(minimized.render())
            val parity = table.outputs.indices.mapNotNull { o -> KMap.parityOf(table, o)?.let { table.outputs[o] } }
            status.text = "Minimised with K-maps (prime implicants + minimum cover)" +
                if (parity.isNotEmpty()) " · ${parity.joinToString()} ${if (parity.size == 1) "is a parity" else "are parities"}: Design uses XOR" else ""
        }

        setStatement(canonical(table))
        render()

        val dialog = PrismDialogs.Builder(context)
            .setTitle("Truth table design")
            .setView(ScrollView(context).apply { addView(column) })
            .setPositiveButton("Design") { _, _ -> onDesign(table, technology) }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
    }
}
