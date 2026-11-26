package com.prism.launcher.platform

import android.content.Context
import android.os.Build

/**
 * What kind of device Prism is running on, where the answer changes behaviour.
 *
 * A headset is not a phone with a different screen. Two things follow from that and are asked from
 * several places: Android will not let an app select the keyboard there (the Writer bubble is the
 * route, see `WriterIme`), and background hashing spends the frame budget the user is wearing.
 *
 * `android.hardware.vr.headtracking` is the feature the VR manifest already requires, and the
 * runtimes that run Prism's stage report it; the manufacturer check covers a runtime that does not.
 */
object DeviceClass {

    fun onHeadset(context: Context): Boolean = runCatching {
        context.packageManager.hasSystemFeature("android.hardware.vr.headtracking") ||
            Build.MANUFACTURER.contains("oculus", ignoreCase = true) ||
            Build.MANUFACTURER.contains("meta", ignoreCase = true) ||
            Build.MANUFACTURER.contains("pico", ignoreCase = true)
    }.getOrDefault(false)
}
