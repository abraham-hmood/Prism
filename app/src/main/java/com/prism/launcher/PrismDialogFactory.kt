package com.prism.launcher

import android.content.Context
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

object PrismDialogFactory {

    fun show(
        context: Context,
        title: String,
        message: String,
        positiveText: String? = "OK",
        negativeText: String? = "Cancel",
        onPositive: (() -> Unit)? = null,
        onNegative: (() -> Unit)? = null,
        showProgress: Boolean = false,
        customView: View? = null
    ): AlertDialog {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(resolveAttr(context, R.attr.prismSurface))
            val p = (24 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, p)
        }

        if (message.isNotEmpty()) {
            val tv = TextView(context).apply {
                text = message
                setTextColor(resolveAttr(context, R.attr.prismTextPrimary))
                textSize = 16f
            }
            root.addView(tv)
        }

        if (showProgress) {
            val pb = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                id = R.id.tag_prism_launcher_app_target // Reuse a known ID for finding it later or use a custom one
                isIndeterminate = false
                max = 100
                progress = 0
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = (16 * resources.displayMetrics.density).toInt()
                layoutParams = lp
            }
            // Use a specific tag instead of a random ID for reliable finding
            pb.tag = "prism_progress_bar"
            root.addView(pb)
        }

        if (customView is android.widget.ListView) {
            // A LIST IS NOT PUT IN A SCROLLVIEW. AbsListView measures one child under an unbounded
            // measure, so wrapped in a ScrollView a menu of seven actions reported the height of a
            // single row and the other six were reachable only by scrolling inside that one-row
            // window, which is what made the Files menu look as if it had lost its actions. The
            // list is given a height for its rows instead, capped so a long menu still scrolls as
            // a whole.
            val rows = (customView.adapter?.count ?: 0).coerceAtLeast(2)
            val rowHeight = (64 * context.resources.displayMetrics.density).toInt()
            val maxHeight = (context.resources.displayMetrics.heightPixels * 0.62f).toInt()
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (rows * rowHeight).coerceAtMost(maxHeight),
            )
            lp.topMargin = (16 * context.resources.displayMetrics.density).toInt()
            root.addView(customView, lp)
        } else if (customView != null) {
            // EVERY CUSTOM DIALOG SCROLLS. The Add Cloud Model form is taller than the space a
            // phone leaves for a dialog once the keyboard is open; without a bounded scroll
            // container its fields ended up under the IME and the user typed blind. ScrollView
            // measures against the space the resized window actually has and scrolls the rest.
            val scroll = ScrollView(context).apply {
                isFillViewport = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(
                    customView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            val container = FrameLayout(context).apply {
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = (16 * resources.displayMetrics.density).toInt()
                layoutParams = lp
                addView(
                    scroll,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            root.addView(container)
        }

        val builder = com.prism.launcher.theme.PrismDialogs.Builder(context, R.style.Theme_PrismSettings)
            .setTitle(title)
            .setView(root)

        if (positiveText != null) {
            builder.setPositiveButton(positiveText) { _, _ -> onPositive?.invoke() }
        }
        if (negativeText != null) {
            builder.setNegativeButton(negativeText) { _, _ -> onNegative?.invoke() }
        }

        val dialog = builder.create()
        dialog.show()
        // A DIALOG WINDOW IS NOT THE ACTIVITY WINDOW. The activity's adjustResize says nothing
        // about this one, so without this line the IME pans the dialog and its lower fields slide
        // beneath the keyboard. Resize instead, so the scroll container above keeps them reachable.
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // A dialog owns its own window, so the screen's tree walk cannot reach the card it floats
        // on. Apply the theme and direction after it is attached, when that window exists.
        com.prism.launcher.theme.ThemeSkin.apply(dialog)
        com.prism.launcher.PrismDirection.apply(dialog)
        return dialog
    }

    fun updateProgress(dialog: AlertDialog, percentage: Int) {
        val pb = dialog.window?.decorView?.findViewWithTag<ProgressBar>("prism_progress_bar")
        pb?.progress = percentage
    }

    private fun resolveAttr(context: Context, attr: Int): Int {
        com.prism.launcher.theme.ThemeSkin.resolveAttr(context, attr)?.let { return it }
        val typedValue = android.util.TypedValue()
        context.theme.resolveAttribute(attr, typedValue, true)
        return typedValue.data
    }
}
