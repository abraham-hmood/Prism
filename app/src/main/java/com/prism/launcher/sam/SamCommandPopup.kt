package com.prism.launcher.sam

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.PrismDirection
import com.prism.launcher.PrismFontEngine
import com.prism.launcher.nora.IosUi

/**
 * The slash-command card above Sam's composer: shown as soon as the user types "/", filtered as
 * they keep typing, and dismissed once they choose.
 *
 * Choosing runs the command straight away rather than inserting it. Every command here is complete
 * as it stands, so making the user find the send button afterwards would be a second step for
 * nothing.
 */
class SamCommandPopup(private val context: Context) {

    private val popup: PopupWindow
    private val container: LinearLayout
    private var visibleCommands: List<SamCommands.Command> = emptyList()

    var onCommandChosen: ((SamCommands.Command) -> Unit)? = null

    val isShowing: Boolean get() = popup.isShowing

    init {
        container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = SamSkin.rounded(context, SamSkin.card(context), 14f, SamSkin.divider(context))
            clipToOutline = true
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(container)
        }
        PrismDirection.apply(scroll)
        popup = PopupWindow(
            scroll,
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true,
        ).apply {
            setBackgroundDrawable(ColorDrawable(0x00000000))
            isOutsideTouchable = true
            isFocusable = false
            elevation = IosUi.dp(context, 12f).toFloat()
            animationStyle = android.R.style.Animation_Dialog
        }
    }

    /** Shows the card for the current input, or hides it when the input is not a bare command. */
    fun update(anchor: View, query: String): Boolean {
        val typed = query.trim()
        if (!typed.startsWith("/") || typed.contains(' ')) {
            dismiss()
            return false
        }
        val matches = SamCommands.matches(typed)
        if (matches.isEmpty()) {
            dismiss()
            return false
        }
        if (matches != visibleCommands) {
            visibleCommands = matches
            rebuild(matches)
        }

        val maxHeight = (context.resources.displayMetrics.heightPixels * 0.42f).toInt()
        popup.height = ViewGroup.LayoutParams.WRAP_CONTENT
        (popup.contentView as? ScrollView)?.let { sv ->
            sv.measure(
                View.MeasureSpec.makeMeasureSpec(anchor.width, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST),
            )
            popup.height = minOf(sv.measuredHeight, maxHeight)
        }

        val margin = IosUi.dp(context, 12f)
        popup.width = anchor.width - margin * 2
        if (popup.isShowing) {
            popup.update(anchor, margin, offsetFor(anchor), popup.width, popup.height)
        } else {
            popup.showAsDropDown(anchor, margin, offsetFor(anchor), Gravity.START)
        }
        return true
    }

    private fun offsetFor(anchor: View): Int =
        -(anchor.height + popup.height + IosUi.dp(context, 8f))

    private fun rebuild(commands: List<SamCommands.Command>) {
        container.removeAllViews()
        for ((index, command) in commands.withIndex()) {
            if (index > 0) container.addView(separator())
            container.addView(row(command))
        }
        PrismFontEngine.applyToView(container)
    }

    private fun separator(): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            maxOf(1, IosUi.dp(context, 0.5f)),
        ).apply { marginStart = IosUi.dp(context, 14f) }
        setBackgroundColor(SamSkin.divider(context))
    }

    private fun row(command: SamCommands.Command): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(
                IosUi.dp(context, 14f), IosUi.dp(context, 11f),
                IosUi.dp(context, 14f), IosUi.dp(context, 11f),
            )
            setOnClickListener {
                onCommandChosen?.invoke(command)
                dismiss()
            }
        }
        row.addView(TextView(context).apply {
            text = command.trigger
            textSize = 15f
            typeface = android.graphics.Typeface.MONOSPACE
            paint.isFakeBoldText = true
            setTextColor(SamSkin.accent(context))
        })
        row.addView(TextView(context).apply {
            text = command.summary
            textSize = 13f
            setTextColor(SamSkin.muted(context))
            setPadding(0, IosUi.dp(context, 2f), 0, 0)
        })
        PrismFontEngine.applyToView(row)
        return row
    }

    fun dismiss() {
        if (popup.isShowing) popup.dismiss()
        visibleCommands = emptyList()
    }
}
