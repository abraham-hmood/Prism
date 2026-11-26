package com.prism.launcher.lock

import android.content.Context
import android.content.Intent
import com.prism.launcher.LauncherActivity

/**
 * The one piece of page-lock state the system guard can see.
 *
 * The launcher still owns the gesture and the pager behaviour. This object mirrors whether a page
 * lock is currently armed so [com.prism.launcher.systemui.SystemUiAccessService] can bring the
 * launcher back when another package takes the foreground, and so [LockGuardService] stays alive
 * for the duration. It is deliberately in-memory: a page lock is a session, not a preference, and
 * must not survive a process restart as an invisible trap.
 */
object PageLockGuard {

    @Volatile private var locked = false

    val isLocked: Boolean get() = locked

    fun set(context: Context, value: Boolean) {
        if (locked == value) return
        locked = value
        if (value) LockGuardService.start(context) else LockGuardService.sync(context)
    }

    /** Bring the locked page back after another app was opened. */
    fun reassert(context: Context) {
        if (!locked || LockGate.isLocked) return
        val intent = Intent(context, LauncherActivity::class.java).apply {
            setAction(Intent.ACTION_MAIN)
            addCategory(Intent.CATEGORY_HOME)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching { context.startActivity(intent) }
    }
}