package com.prism.launcher.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Puts the "Stay on forever" hold back after a reboot or an update.
 *
 * Android does not restart a foreground service by itself, so without this the switch would last
 * exactly until the first restart of the device, which is the one time a switch called "forever" is
 * checked. The boot broadcast is exempt from the background-start restrictions that apply to
 * ordinary services, which is what makes starting a foreground service from here legal.
 *
 * [Intent.ACTION_MY_PACKAGE_REPLACED] is here for the same reason: installing a new build stops
 * every service in the app, and a user who updates Prism should not find the hold gone.
 */
class StayAwakeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> StayAwake.armOnBoot(context)
        }
    }
}
