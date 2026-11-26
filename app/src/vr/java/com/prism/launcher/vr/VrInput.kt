package com.prism.launcher.vr

import com.prism.launcher.stereo.StereoscopicRuntime
import com.prism.launcher.stereo.Stereoscopy
import com.prism.launcher.display.WirelessDisplay
import java.util.concurrent.Executors

/**
 * The one door from the renderer's controller polling into Prism's action map.
 *
 * `prism_xr.cpp` learns which control moved and how much, and calls [onInput] with the same ids the
 * mapping screen lists. Everything after that — which action the input is bound to, whether the far
 * device is trusted enough to receive the user's own code, and what a prebuilt action means — is
 * Kotlin, in [StereoscopicRuntime], because it is the same map the phone and the desktop edit.
 *
 * ## Why this is not done on the frame thread
 *
 * The call arrives from the XR loop. Sending it does a socket write and a trust lookup, both of which
 * can block for milliseconds — more than a frame. One dedicated thread keeps the order of presses
 * and keeps the compositor's deadline out of it.
 */
object VrInput {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "prism-vr-input").apply { isDaemon = true }
    }

    /**
     * The far device's shape, as far as the stereoscopic view knows it.
     *
     * Landscape is not a setting: a phone that rotates mid-session changes what a stick means, and the
     * rule is the frame's shape ([Stereoscopy.halfFor]). The viewer sets this from the stream's first
     * frame; until then it is landscape, which is how a phone is normally held for this.
     */
    @Volatile
    var landscape: Boolean = true

    /**
     * The panels' pointer, installed by the stage.
     *
     * One controller, two possible jobs: when a stereoscopic wireless display is live, a press is an
     * action on the device whose screen is in front of the user; otherwise it is a touch on one of
     * Prism's own pages. The mode decides, not a setting, because the person's attention is the thing
     * that changed.
     */
    @Volatile
    var stage: VrPointer? = null

    /** Called by the renderer. [id] is a [Stereoscopy.ControllerInput.id]. */
    @JvmStatic
    fun onInput(id: String, value: Float) {
        val input = Stereoscopy.ControllerInput.byId(id) ?: return
        worker.execute {
            runCatching {
                if (WirelessDisplay.isConnected() && WirelessDisplay.isStereo()) {
                    StereoscopicRuntime.dispatch(input, value, landscape)
                } else {
                    stage?.onController(input, value)
                }
            }
        }
    }
}
