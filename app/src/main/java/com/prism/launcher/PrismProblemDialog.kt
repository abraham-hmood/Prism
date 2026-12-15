package com.prism.launcher

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.util.Log
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismDialogs

/**
 * A failure, shown in full.
 *
 * ## Why this exists
 *
 * Failures used to be toasts. A toast holds one short line for two seconds, and the messages that
 * matter here are not short: an ONNX error names a node and a 90-character weight, a download
 * failure carries an HTTP status, a voice failure names the engine that could not run. Worse, the
 * toast is gone before it can be read, so the only copy of a diagnosis was something the user had
 * to remember rather than something they could paste.
 *
 * So: the whole message, monospaced, selectable, in a scrolling dialog that stays until it is
 * dismissed -- plus the stack trace when there is one, a copy button, and one tap to System
 * Diagnostics where the same text is already being logged as it happens.
 *
 * Everything shown is also logged before the dialog appears, so a failure reported by a user can
 * be found in `diagnostics.log` by the same words they saw.
 */
object PrismProblemDialog {

    /**
     * Shows [message] in a dialog and files it under [tag] in System Diagnostics.
     *
     * [detail] is additional context -- an engine name, a voice id, a file path -- appended under
     * the message. It is for the log and the dialog body, never for the title.
     */
    fun show(
        context: Context,
        title: String,
        message: String,
        error: Throwable? = null,
        tag: String = "Prism",
        detail: String? = null,
    ) {
        val logged = if (detail.isNullOrBlank()) message else "$message ($detail)"
        PrismLogger.logError(tag, logged, error)

        val body = buildString {
            append(message)
            if (!detail.isNullOrBlank()) {
                append("\n\n")
                append(detail)
            }
            if (error != null) {
                append("\n\n")
                append(Log.getStackTraceString(error))
            }
            append("\n\n")
            append("Filed under \"").append(tag).append("\" in System Diagnostics")
            PrismLogger.filePath()?.let { append(" (").append(it).append(")") }
        }

        val text = TextView(context).apply {
            this.text = body
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(IosUi.label(context))
            setTextIsSelectable(true)
            val h = IosUi.dp(context, 18f)
            setPadding(h, IosUi.dp(context, 10f), h, IosUi.dp(context, 10f))
        }
        val scroll = ScrollView(context).apply {
            addView(text, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Half the screen for the text: enough that most failures are read in one glance, short
        // enough that the buttons under it are always on screen. The cap is applied after layout
        // because the natural height is only known then.
        val maxHeight = (context.resources.displayMetrics.heightPixels * 0.5f).toInt()

        val dialog = PrismDialogs.Builder(context)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("Close", null)
            .setNegativeButton("Copy") { _, _ ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText(title, body))
            }
            .setNeutralButton("Diagnostics") { _, _ ->
                val intent = Intent(context, DiagnosticsActivity::class.java)
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }
            }
            .create()

        dialog.setOnShowListener {
            text.post {
                if (text.height > maxHeight) {
                    scroll.layoutParams = scroll.layoutParams.apply { height = maxHeight }
                    scroll.requestLayout()
                }
            }
        }
        runCatching { dialog.show() }
            .onFailure { PrismLogger.logError(tag, "$title: $logged") }
    }
}
