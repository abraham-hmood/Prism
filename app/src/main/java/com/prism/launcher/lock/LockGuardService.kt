package com.prism.launcher.lock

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
import androidx.core.app.NotificationCompat
import com.prism.launcher.LauncherActivity
import com.prism.launcher.PrismLogger

/**
 * Keeps the process that owns an active lock or page lock alive, and says so in the shade.
 *
 * ## What this service does, and what it cannot do
 *
 * Android does not let an ordinary background service intercept Home or stop another app from
 * opening. The actual reassertion is performed by [com.prism.launcher.systemui.SystemUiAccessService],
 * whose accessibility event stream sees the package that just came to the front and brings Prism
 * back. This service is the foreground companion that makes that process a first-class, visible
 * session rather than a silent background one: it holds the session open across task switches and
 * provides the ongoing notification the platform requires for a process doing this work.
 *
 * If accessibility has not been enabled, the lock is still a full-screen lock screen but Android
 * can put another app in front of it. [LockSetupActivity] offers the grant at the end of setup.
 */
class LockGuardService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isActive()) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The launcher process may be swiped away. If the session is still armed, ask the system
        // to bring this service back; LockGate and PageLockGuard are the source of truth.
        if (isActive()) {
            val restart = Intent(applicationContext, LockGuardService::class.java)
            runCatching { applicationContext.startForegroundService(restart) }
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun isActive(): Boolean = LockGate.isLocked || PageLockGuard.isLocked

    private fun buildNotification(): Notification {
        val open = if (LockGate.isLocked) PrismLockActivity::class.java else LauncherActivity::class.java
        val guarded = com.prism.launcher.systemui.SystemUiAccessService.isEnabled(this)
        val pending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, open).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.prism.launcher.R.drawable.ic_launcher)
            .setContentTitle(if (LockGate.isLocked) "Prism is locked" else "Page lock is on")
            .setContentText(
                when {
                    !guarded -> "Enable Prism accessibility to stop other apps opening"
                    LockGate.isLocked -> "Other apps are blocked until you unlock Prism"
                    else -> "Leaving Prism is blocked until the page is unlocked"
                }
            )
            .setContentIntent(pending)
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
            "Lock protection",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shown while Prism's lock or a page lock is keeping you in place"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "prism_lock_guard"
        private const val NOTIFICATION_ID = 8843
        private const val TAG = "PrismLock"

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, LockGuardService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }.onFailure {
                PrismLogger.logWarning(TAG, "Could not start lock protection: ${it.message}")
            }
        }

        fun sync(context: Context) {
            if (LockGate.isLocked || PageLockGuard.isLocked) start(context) else stop(context)
        }

        fun stop(context: Context) {
            runCatching { context.applicationContext.stopService(Intent(context, LockGuardService::class.java)) }
        }
    }
}