package com.prism.launcher.handheld

import android.view.KeyEvent
import com.prism.launcher.PrismSettings
import com.prism.launcher.systemui.SystemUiAccessService

/**
 * Turns a physical button on the console into what the mapping says it does.
 *
 * ## The one place both consumers meet
 *
 * A mapped button has two possible effects, and they are not alternatives: a tap at a point on the
 * screen, and a button in the report the Bluetooth server sends. A game that accepts a pad reads the
 * report; a game with on-screen controls reads the tap. Sending both is what makes one mapping useful
 * for either kind of game.
 *
 * ## Not while Prism itself is in front
 *
 * Prism's own screens already use the gamepad for navigation, and a mapping that swallowed A would
 * make Settings unrunnable with a controller in hand. [handle] is told whether the foreground window
 * is Prism's, and does nothing when it is.
 */
object HandheldInputRouter {

    /**
     * The Bluetooth server's input sink, or null while it is not running.
     *
     * Returns whether a report actually left the device, which is what decides if a press was
     * consumed: a key that nothing used must fall through to the app underneath.
     */
    @Volatile
    private var reporter: ((HandheldKey, Boolean, HandheldKey.Direction?) -> Boolean)? = null

    fun attach(sink: (HandheldKey, Boolean, HandheldKey.Direction?) -> Boolean) {
        reporter = sink
    }

    fun detach() {
        reporter = null
    }

    /** True while the server is running, whether or not a host is connected. */
    fun isAttached(): Boolean = reporter != null

    /**
     * Handles one key event. Returns true when the press belonged to the mapping.
     *
     * [insidePrism] is the caller's answer to "is a Prism window on top", passed rather than looked
     * up so this object stays a pure function of its arguments and can be reasoned about by reading
     * it.
     */
    fun handle(event: KeyEvent, insidePrism: Boolean): Boolean {
        if (insidePrism) return false
        if (!PrismSettings.getHandheldServerEnabled()) return false
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false

        val direction = HandheldKeys.dpadDirection(event.keyCode)
        val key = if (direction != null) HandheldKeys.DPAD else HandheldKeys.fromCode(event.keyCode)
            ?: return false
        val down = action == KeyEvent.ACTION_DOWN
        if (down && event.repeatCount > 0) {
            // Held buttons repeat at the system's rate. A report per repeat would look like a
            // stutter to the game, and re-tapping would fire a button dozens of times.
            return reporter?.let { sink -> sink(key, true, direction) } ?: false
        }

        var acted = reporter?.invoke(key, down, direction) ?: false
        if (!down) return acted

        val target = HandheldMap.binding(key)?.target ?: HandheldTarget.Unmapped
        acted = when (target) {
            is HandheldTarget.Tap -> tap(target.spot) || acted
            is HandheldTarget.Dpad -> {
                val spot = direction?.let { target.spot(it) }
                if (spot == null) acted else tap(spot) || acted
            }
            is HandheldTarget.Stick, HandheldTarget.Unmapped -> acted
        }
        return acted
    }

    /** A 60 ms press held at one point, which is what the system reads as a tap rather than a drag. */
    private fun tap(spot: Spot): Boolean =
        SystemUiAccessService.gesture(spot.x, spot.y, spot.x, spot.y, 60)
}
