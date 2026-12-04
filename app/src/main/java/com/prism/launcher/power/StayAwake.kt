package com.prism.launcher.power

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings

/**
 * The "Stay on forever" switch, as the rest of Prism sees it.
 *
 * [setEnabled] is what the settings screen calls, and it both stores the decision and starts or
 * stops [StayAwakeService]. The decision and the service are deliberately separate: the value lives
 * in `PrismSettings`, so a profile copied to another device or a trusted pairing carries the switch
 * with it, while the wake lock is this device's own business and is owned by the service.
 *
 * [armOnBoot] is the other half of the promise. Android does not restart a stopped foreground
 * service on its own, so a reboot ends any hold. [StayAwakeBootReceiver] calls this from the boot
 * broadcast and the setting is re-applied before the lock screen is ever reached.
 */
object StayAwake {

    private const val TAG = "PrismStayAwake"

    fun isWanted(): Boolean = runCatching { PrismSettings.getStayAwake() }.getOrDefault(false)

    /** Turns the hold on or off and remembers the choice. */
    fun setEnabled(context: Context, enabled: Boolean) {
        PrismSettings.setStayAwake(enabled)
        if (enabled) start(context) else stop(context)
    }

    /**
     * Brings the service in line with the stored switch.
     *
     * Safe to call from anywhere, including a broadcast receiver: Android may refuse to launch a
     * foreground service from the background, which is logged rather than thrown. The boot
     * broadcast is exempt from that restriction, which is why the path that matters works.
     */
    fun sync(context: Context) {
        if (isWanted()) start(context) else stop(context)
    }

    fun start(context: Context) {
        val app = context.applicationContext
        val intent = Intent(app, StayAwakeService::class.java)
        runCatching { ContextCompat.startForegroundService(app, intent) }
            .onFailure { PrismLogger.logWarning(TAG, "Could not keep this device awake: " + it.message) }
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        runCatching { app.stopService(Intent(app, StayAwakeService::class.java)) }
    }

    /** What [StayAwakeBootReceiver] asks for after a reboot or an update. */
    fun armOnBoot(context: Context) {
        if (!isWanted()) return
        start(context)
    }
}
