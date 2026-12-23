package com.prism.launcher.messaging

import android.os.Bundle
import android.content.Intent
import com.prism.launcher.editor.EditorWorkspace
import com.prism.launcher.editor.NodeRuntime
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import java.io.File

/**
 * Sam's chat as a floating window over whatever app is underneath.
 *
 * [ConversationActivity] owns the actual chat, history and model plumbing. This subclass only
 * supplies the pseudo-thread and asks for the popup presentation, so the popup cannot drift away
 * from the full conversation screen.
 */
class SamPopupActivity : ConversationActivity() {

    // The popup is exported. Never accept file paths from an external Intent.
    companion object {
        private var pending: Pair<String, (SamPopupActivity) -> EditorWorkspace>? = null

        fun attach(intent: Intent, folder: File?, active: File?, buffer: String?,
                   changed: (File, String?, String?) -> Unit) {
            val key = java.util.UUID.randomUUID().toString()
            pending = key to { owner: SamPopupActivity ->
                EditorWorkspace(folder, active, buffer, changed, owner::runProject)
            }
            intent.putExtra("editorSession", key)
        }
    }

    var workspace: EditorWorkspace? = null
        private set

    private fun consume(source: Intent) {
        workspace = pending?.takeIf { it.first == source.getStringExtra("editorSession") }
            ?.also { pending = null }?.second?.invoke(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consume(intent)
    }

    private suspend fun runProject(dir: File, command: List<String>): String {
        val allowed = withContext(Dispatchers.Main) {
            if (isFinishing || isDestroyed) return@withContext false
            suspendCancellableCoroutine<Boolean> { answer ->
                val dialog = android.app.AlertDialog.Builder(this@SamPopupActivity)
                    .setTitle("Run project code?")
                    .setMessage(command.joinToString(" ") + "\n" + dir.absolutePath)
                    .setPositiveButton("Run") { _, _ -> answer.resume(true) }
                    .setNegativeButton("Cancel") { _, _ -> answer.resume(false) }
                    .setOnCancelListener { answer.resume(false) }.show()
                answer.invokeOnCancellation { runOnUiThread { dialog.dismiss() } }
            }
        }
        if (!allowed) return "Error: Run cancelled."
        val builder = if (NodeRuntime.isInstalled(this)) {
            ProcessBuilder(NodeRuntime.buildCommand(this, command, dir.absolutePath)).also {
                NodeRuntime.applyGuestEnvironment(this, it)
            }
        } else ProcessBuilder(command).directory(dir)
        return EditorWorkspace.launch(builder)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        consume(intent)
        intent.putExtra("thread_id", ConversationActivity.SAM_THREAD_ID)
        intent.putExtra("thread_ids", longArrayOf(ConversationActivity.SAM_THREAD_ID))
        intent.putExtra("address", "Sam")
        intent.putExtra(ConversationActivity.EXTRA_POPUP, true)
        super.onCreate(savedInstanceState)
    }
}
