package com.prism.launcher.handheld

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings the sandboxed controller back after a reboot.
 *
 * The switch promises that games keep seeing a pad; a reboot would otherwise quietly break that,
 * because Android does not restart a background service on its own. `MY_PACKAGE_REPLACED` is included
 * for the same reason: an update kills the process, and a user who installed an update should not
 * have to remember to go back into Settings.
 *
 * Not exported, so only the system's own broadcasts reach it, and it does nothing at all unless the
 * stored switch is on.
 */
class HandheldBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context ?: return
        HandheldBluetoothService.startIfEnabled(app)
    }
}
