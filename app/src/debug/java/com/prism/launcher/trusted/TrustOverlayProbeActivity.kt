package com.prism.launcher.trusted

import android.app.Activity
import android.os.Bundle
import android.util.Log

/**
 * Debug-only: renders [TrustOfferOverlay] with a made-up offer, so the overlay can be seen on a
 * device without waiting for another machine to send one.
 *
 * Kept out of the shipping build by living in src/debug. Remove the launch, press Home, and the
 * overlay stays on screen over whatever comes next, which is the behaviour the real offer relies on.
 */
class TrustOverlayProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val context = applicationContext
        Log.i(
            "PrismTrustProbe",
            "canDrawOverlays=" + TrustOfferOverlay.canShow(context) +
                " sdk=" + android.os.Build.VERSION.SDK_INT,
        )
        val offer = TrustedDevices.PendingOffer(
            fingerprint = "probe",
            name = "Probe device",
            platform = "android",
            ip = "203.0.113.7",
            kinds = setOf(TrustedDevices.Kind.CLIPBOARD, TrustedDevices.Kind.MESSAGES),
            arrivedAt = System.currentTimeMillis(),
            salt = ByteArray(16),
            id = "probe-offer",
            epk = "",
        )
        TrustOfferOverlay.show(context, offer)
        // Straight back out, so the overlay is left standing over the home screen.
        finish()
    }
}
