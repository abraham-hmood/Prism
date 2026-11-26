package com.prism.launcher.messaging

import android.os.Bundle

/**
 * Sam's chat as a floating window over whatever app is underneath.
 *
 * [ConversationActivity] owns the actual chat, history and model plumbing. This subclass only
 * supplies the pseudo-thread and asks for the popup presentation, so the popup cannot drift away
 * from the full conversation screen.
 */
class SamPopupActivity : ConversationActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        intent.putExtra("thread_id", ConversationActivity.SAM_THREAD_ID)
        intent.putExtra("thread_ids", longArrayOf(ConversationActivity.SAM_THREAD_ID))
        intent.putExtra("address", "Sam")
        intent.putExtra(ConversationActivity.EXTRA_POPUP, true)
        super.onCreate(savedInstanceState)
    }
}
