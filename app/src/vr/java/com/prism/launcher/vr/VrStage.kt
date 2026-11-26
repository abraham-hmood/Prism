package com.prism.launcher.vr

import android.app.Activity
import android.content.Intent
import com.prism.launcher.PrismLogger

/**
 * The one door from shared code into the `vr` source set.
 *
 * `app/src/main` is compiled for both forms, so it cannot name a class that only `app/src/vr` provides —
 * referring to [VrActivity] from `ConversationActivity` would fail to compile the `phone` flavor. The
 * lookup is therefore by name, and the answer is a boolean: a build without this class (every phone
 * build) simply gets `false` and keeps the 2D stage it has always had. That is the same reflective seam
 * this project already uses for plugin pages, and it keeps `phone` byte-for-byte what ships.
 *
 * VR_IMPLEMENTATION.md, Phase 2 hands off here from Aether's conversation: the 3D button that used to
 * fill the phone's screen with her city now starts an OpenXR session with the city scene instead.
 */
object VrStage {

    /** Fully-qualified name shared code looks for. Kept in one place so both sides agree. */
    const val CLASS_NAME = "com.prism.launcher.vr.VrStage"

    /**
     * Opens the immersive stage on [activity], or returns false when this build has no VR side.
     *
     * [scene] is a `VrActivity.SCENE_*`; the Aether conversation passes the city.
     */
    @JvmStatic
    fun launch(activity: Activity, scene: Int): Boolean = runCatching {
        activity.startActivity(
            Intent(activity, VrActivity::class.java)
                .putExtra(VrActivity.EXTRA_SCENE, scene)
        )
        true
    }.getOrElse {
        PrismLogger.logError("VrStage", "Could not open the VR stage", it)
        false
    }
}
