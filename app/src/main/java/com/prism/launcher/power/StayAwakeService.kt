package com.prism.launcher.power

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings
import com.prism.launcher.SettingsActivity

/**
 * Holds this device awake for as long as "Stay on forever" is on.
 *
 * ## Why a foreground service, and why a wake lock
 *
 * A wake lock belongs to the process that holds it. Let the launcher go to the background and
 * Android is free to reclaim that process, which would silently put the device back to sleep while
 * the switch still claimed otherwise. A foreground service with a persistent notification is the
 * one thing Android will not quietly kill, and the wake lock it holds then actually means something.
 *
 * [PowerManager.SCREEN_BRIGHT_WAKE_LOCK] is deprecated, and it is still the only public way for a
 * service with no window to keep the display lit: `FLAG_KEEP_SCREEN_ON` needs a window, and
 * `SCREEN_OFF_TIMEOUT` would mean writing a system setting the user did not ask Prism to change.
 * Deprecated levels continue to work, so the choice is between a deprecated flag and a promise this
 * screen cannot keep. The notification says what is happening and offers the way out.
 *
 * ## Why it is sticky, and why that is not a loophole
 *
 * `START_STICKY` means a restart re-runs [onStartCommand] with a null intent. That path re-checks
 * the stored switch and stands down when it has been turned off elsewhere, so a restart can only
 * ever end in the state the user last chose. The reboot case is handled one level up, by
 * [StayAwakeBootReceiver], because a reboot does not restart a service at all.
 */
class StayAwakeService : Service() {

    private var lock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // The notification's own button is a user decision, so it is persisted: otherwise the
            // next boot would start this straight back up.
            PrismSettings.setStayAwake(false)
            standDown()
            return START_NOT_STICKY
        }

        if (!StayAwake.isWanted()) {
            standDown()
            return START_NOT_STICKY
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        hold()
        return START_STICKY
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    /**
     * Takes the wake lock, or explains why it could not.
     *
     * Idempotent: the service can be started twice (the settings switch, then a boot broadcast)
     * without stacking locks, because a reference-counted lock acquired twice needs two releases.
     */
    private fun hold() {
        if (lock?.isHeld == true) return
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (power == null) {
            PrismLogger.logWarning(TAG, "This device has no power manager, so it cannot be held awake.")
            return
        }
        @Suppress("DEPRECATION")
        val requested = power.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            WAKE_TAG,
        )
        requested.setReferenceCounted(false)
        runCatching { requested.acquire() }
            .onFailure {
                PrismLogger.logWarning(TAG, "The system refused the wake lock: " + it.message)
                return
            }
        lock = requested
    }

    private fun release() {
        val held = lock ?: return
        lock = null
        runCatching { if (held.isHeld) held.release() }
    }

    private fun standDown() {
        release()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun buildNotification(): Notification {
        ensureChannel()
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, SettingsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val off = PendingIntent.getService(
            this,
            1,
            Intent(this, StayAwakeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("This device is staying on")
            .setContentText("The screen and the processor stay awake until you turn this off")
            .setContentIntent(open)
            .addAction(0, "Turn off", off)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Staying on",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shown while Settings \u2192 Other \u2192 Stay on forever is enabled"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "PrismStayAwake"
        private const val CHANNEL_ID = "prism_stay_awake"
        private const val NOTIFICATION_ID = 8843
        private const val WAKE_TAG = "Prism:stay-awake"
        const val ACTION_STOP = "com.prism.launcher.STAY_AWAKE_STOP"
    }
}
