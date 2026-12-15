package com.prism.launcher.trusted

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * How an offer reaches somebody when Prism may not draw over other apps.
 *
 * A NOTIFICATION IS THE OTHER SURFACE ANDROID ALLOWS and the overlay is not. Tapping it opens the
 * trusted-devices screen, which shows the pending offer and its code field immediately (see
 * TrustedDevicesActivity), so the pairing can still be finished; the second action goes straight to
 * the "Display over other apps" toggle, after which offers come up on their own over anything.
 *
 * Best effort: POST_NOTIFICATIONS can be denied. The offer stays pending in either case, and the
 * far side re-sends it, so nothing is lost by a notification nobody sees.
 */
object TrustOfferNotification {

    private const val CHANNEL_ID = "prism_trust_offers"
    private const val NOTIFICATION_ID = 4201

    fun show(context: Context, offer: TrustedDevices.PendingOffer) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Trusted device requests",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Another device asking to be trusted with yours."
            }
            context.getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(channel)
        }

        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            Intent(context, TrustedDevicesActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val allowPopUps = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID + 1,
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("${offer.name} wants to be a trusted device")
            .setContentText("Tap to see what it asked for and type the code it is showing.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, "Allow pop-ups", allowPopUps)
            .build()

        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }
}
