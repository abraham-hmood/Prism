package com.prism.launcher.handheld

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
import com.prism.launcher.PrismLogger
import com.prism.launcher.SettingsActivity

/**
 * The trusted device's half of the handheld relay.
 *
 * This is the failsafe, so it runs on a phone, tablet, desktop or headset rather than on the
 * console: it advertises a Bluetooth gamepad through [HandheldBleHid] and turns the state packets
 * arriving over the mesh into the reports that pad sends. The console pairs to it as a Bluetooth
 * HID host, which is what makes the pad a real input device on the console.
 *
 * A foreground service for the same reason the console's server is one: an advertised peripheral
 * exists only while the process that started it is alive, and the promise the user made by choosing
 * this device is that it stays available while they play.
 */
class HandheldRelayService : Service() {

    private var hid: HandheldBleHid? = null
    private var console: String = ""
    private var status = "Starting"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            // The foreground contract first, as in the console's service: a startForegroundService
            // that never posts a notification is killed by the platform, and that is a crash dialog.
            startInForeground()
            when {
                intent?.action == ACTION_STOP -> {
                    standDown()
                    START_NOT_STICKY
                }
                hid != null -> START_STICKY
                else -> {
                    start()
                    START_STICKY
                }
            }
        } catch (error: Throwable) {
            val reason = error.message ?: error.javaClass.simpleName
            PrismLogger.logWarning(TAG, "The relay pad could not start: " + reason)
            runCatching { update("The relay pad could not start: " + reason) }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            START_NOT_STICKY
        }
    }

    private fun start() {
        val profile = ControllerProfiles.selected()
        val controller = HandheldBleHid(this, profile) { message -> update(message) }
        hid = controller

        // A press can only come from the console that asked for this pad, and only while it is the
        // one being served: a second console tapping "use this device" replaces the first rather
        // than sharing the pad between them.
        HandheldRelay.onRequest = { ip, wanted ->
            console = ip
            val chosen = ControllerProfiles.byId(wanted)
            update(chosen.sdpName + " requested by a trusted device (" + ip + ")")
            HandheldRelay.ready(ip, profile.id, Build.MODEL ?: "Prism device")
        }
        HandheldRelay.onInput = { ip, hat, buttons ->
            if (ip == console) controller.applyState(hat, buttons)
        }

        if (!controller.start()) {
            hid = null
            HandheldRelay.onRequest = null
            HandheldRelay.onInput = null
            return
        }
        update(
            "Offering " + profile.sdpName + " to the handheld: pair with this device from the " +
                "console's Bluetooth screen",
        )
    }

    private fun standDown() {
        HandheldRelay.onRequest = null
        HandheldRelay.onInput = null
        hid?.stop()
        hid = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        HandheldRelay.onRequest = null
        HandheldRelay.onInput = null
        hid?.stop()
        hid = null
        super.onDestroy()
    }

    // ── The notification ────────────────────────────────────────────────────

    private fun startInForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun update(message: String) {
        status = message
        PrismLogger.logInfo(TAG, message)
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching { manager?.notify(NOTIFICATION_ID, buildNotification()) }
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
            Intent(this, HandheldRelayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Handheld relay")
            .setContentText(status)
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
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Handheld relay", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while this device is offering itself as a Bluetooth pad for a handheld"
                setShowBadge(false)
            },
        )
    }

    companion object {
        private const val TAG = "PrismHandheld"
        private const val CHANNEL_ID = "prism_handheld_relay"
        private const val NOTIFICATION_ID = 8845
        const val ACTION_STOP = "com.prism.launcher.HANDHELD_RELAY_STOP"

        /** Starts the relay, if this device can be a peripheral. */
        fun start(context: Context) {
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    context,
                    Intent(context, HandheldRelayService::class.java),
                )
            }.onFailure {
                PrismLogger.logWarning(TAG, "Could not start the relay: " + it.message)
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, HandheldRelayService::class.java)) }
        }
    }
}
