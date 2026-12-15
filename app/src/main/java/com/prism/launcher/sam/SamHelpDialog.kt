package com.prism.launcher.sam

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.PrismDirection
import com.prism.launcher.PrismFontEngine
import com.prism.launcher.nora.IosUi

/**
 * /help: everything Sam can do without a text model, one action per row, with the words that
 * trigger it behind each one.
 *
 * ## Why this is a list of everything
 *
 * The claim that she has hundreds of skills is only worth making if the user can check it, so the
 * count in the header is read from [SamSkills] rather than written down, and the rows are the skill
 * table itself. Adding a skill makes it appear here with no second place to update.
 *
 * ## One open at a time
 *
 * Expanding a row collapses the rest. The point of the screen is to find one action, and a list
 * where five panels can be open at once turns into a page of scrolling between them. The parent
 * that expands is the same tap that closes it again.
 *
 * ## Search
 *
 * The field at the top matches the action's name, its category and its example phrases, so "alarm"
 * finds the alarms and "how long" finds the timers, which is how people actually look for a skill.
 */
class SamHelpDialog(private val host: Activity) : Dialog(host) {

    private val skills: List<SamSkills.Skill> = SamSkills.all()
    private val bodies = HashMap<String, View>()
    private val rows = ArrayList<Pair<SamSkills.Skill, View>>()

    private lateinit var list: LinearLayout
    private lateinit var scroller: ScrollView
    private lateinit var countLabel: TextView
    private var expanded: String? = null

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            background = SamSkin.rounded(host, SamSkin.card(host), 24f)
            setPadding(dp(16f), dp(16f), dp(16f), dp(8f))
        }
        root.addView(titleRow())
        root.addView(searchField())
        scroller = ScrollView(host).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        list = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6f), 0, dp(12f))
        }
        scroller.addView(list)
        root.addView(scroller, LinearLayout.LayoutParams(MATCH, 0, 1f))
        PrismDirection.apply(root)
        PrismFontEngine.applyToView(root)
        // The list is what the screen is for, so it takes the first focus. Left to itself the
        // search field would take it, open the keyboard over half the dialog and scroll the list
        // down to wherever the focused view happened to be.
        root.isFocusableInTouchMode = true
        root.requestFocus()
        setContentView(root)

        window?.apply {
            setBackgroundDrawable(ColorDrawable(0x00000000))
            setLayout(
                (host.resources.displayMetrics.widthPixels * 0.93f).toInt(),
                (host.resources.displayMetrics.heightPixels * 0.84f).toInt(),
            )
            setGravity(Gravity.CENTER)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.55f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        rebuild("")
    }

    private fun titleRow(): View {
        val row = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(host).apply {
            text = "What Sam can do"
            textSize = 20f
            paint.isFakeBoldText = true
            setTextColor(SamSkin.text(host))
        })
        countLabel = TextView(host).apply {
            text = "${skills.size} actions, with or without a text model"
            textSize = 12f
            setTextColor(SamSkin.faint(host))
            setPadding(0, dp(2f), 0, 0)
        }
        titles.addView(countLabel)
        row.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(TextView(host).apply {
            text = "\u2715"
            textSize = 18f
            setTextColor(SamSkin.muted(host))
            gravity = Gravity.CENTER
            isClickable = true
            contentDescription = "Close"
            setPadding(dp(10f), dp(6f), dp(4f), dp(6f))
            setOnClickListener { dismiss() }
        })
        return row
    }

    private fun searchField(): View =
        EditText(host).apply {
            hint = "Search actions"
            textSize = 15f
            isSingleLine = true
            setTextColor(SamSkin.text(host))
            setHintTextColor(SamSkin.muted(host))
            background = SamSkin.rounded(host, SamSkin.raised(host), 22f, SamSkin.divider(host))
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14f); bottomMargin = dp(4f) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    rebuild(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }

    /**
     * Fills the list with the actions that match [query], all collapsed.
     *
     * Rebuilt rather than filtered in place: the rows are cheap to make and the collapsed state has
     * to start fresh anyway, because the action that was open may not be in the new result at all.
     */
    private fun rebuild(query: String) {
        val needle = query.trim().lowercase()
        val found = if (needle.isEmpty()) {
            skills
        } else {
            skills.filter { skill ->
                skill.name.lowercase().contains(needle) ||
                    skill.category.lowercase().contains(needle) ||
                    skill.id.lowercase().contains(needle) ||
                    skill.examples.any { it.lowercase().contains(needle) }
            }
        }

        expanded = null
        bodies.clear()
        rows.clear()
        list.removeAllViews()

        for ((index, skill) in found.withIndex()) {
            if (index > 0) list.addView(separator())
            val row = buildRow(skill)
            rows.add(skill to row)
            list.addView(row)
        }
        if (found.isEmpty()) {
            list.addView(TextView(host).apply {
                text = "Nothing matches \u201C$query\u201D yet."
                textSize = 14f
                setTextColor(SamSkin.muted(host))
                setPadding(dp(6f), dp(16f), dp(6f), dp(16f))
            })
        }
        countLabel.text = if (needle.isEmpty()) {
            "${skills.size} actions, with or without a text model"
        } else {
            "${found.size} of ${skills.size} actions"
        }
        list.requestLayout()
        // Posted: before the new rows are measured the scroll range is still the old one, so a
        // scroll to the top here would be clamped against the previous list.
        scroller.post { scroller.scrollTo(0, 0) }
    }

    private fun buildRow(skill: SamSkills.Skill): View {
        val wrap = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }

        val header = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(6f), dp(12f), dp(6f), dp(12f))
            setOnClickListener { toggle(skill.id) }
        }

        val chevron = TextView(host).apply {
            text = "\u203A"
            textSize = 16f
            setTextColor(SamSkin.faint(host))
            setPadding(dp(8f), 0, dp(2f), 0)
        }
        header.addView(TextView(host).apply {
            text = skill.name
            textSize = 15f
            setTextColor(SamSkin.text(host))
            // A long action name has to give way to the category, not run underneath it.
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, dp(8f), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(host).apply {
            text = skill.category
            textSize = 11f
            setTextColor(SamSkin.faint(host))
        })
        header.addView(chevron)
        wrap.addView(header)

        val body = TextView(host).apply {
            text = skill.examples.joinToString("\n") { "\u201C$it\u201D" }
            textSize = 14f
            setTextColor(SamSkin.muted(host))
            background = SamSkin.rounded(host, SamSkin.background(host), 14f, SamSkin.divider(host))
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            visibility = View.GONE
        }
        wrap.addView(body, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(6f)
            rightMargin = dp(6f)
            bottomMargin = dp(8f)
        })
        bodies[skill.id] = body
        chevron.rotation = 0f
        return wrap
    }

    private fun toggle(id: String) {
        val opening = expanded != id
        for ((skillId, body) in bodies) {
            body.visibility = if (opening && skillId == id) View.VISIBLE else View.GONE
        }
        expanded = if (opening) id else null
        if (opening) {
            // Bring the opened examples into view without yanking the whole list to the top.
            rows.firstOrNull { it.first.id == id }?.let { (_, row) ->
                scroller.post { scroller.smoothScrollTo(0, maxOf(0, row.top - dp(72f))) }
            }
        }
    }

    private fun separator(): View = View(host).apply {
        layoutParams = LinearLayout.LayoutParams(MATCH, maxOf(1, IosUi.dp(host, 0.5f)))
            .apply { marginStart = dp(6f); marginEnd = dp(6f) }
        setBackgroundColor(SamSkin.divider(host))
    }

    private fun dp(value: Float): Int = IosUi.dp(host, value)

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }
}
