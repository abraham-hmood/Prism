package com.prism.launcher.handheld

import android.content.Context
import android.view.InputDevice
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings

/**
 * Asks the console which buttons it actually has, once.
 *
 * ## Why this is not a list in the source
 *
 * A G Cloud has a Logitech key the standard layout knows nothing about. An Odin 2 has two back
 * buttons. A Retroid has a mode switch that arrives as a keyboard. The only thing that knows is the
 * input system, and it will name every code the pad can produce through the device's own
 * `KeyCharacterMap`: that is the hardware's own declaration of what it can send, not a guess from
 * Prism's side.
 *
 * ## Once, not every launch
 *
 * The map belongs to the user after this runs. Re-running it on every start would put back a button
 * that was deliberately removed, which is the one way a "detect everything" feature becomes
 * annoying.
 */
object HandheldDiscovery {

    private const val TAG = "PrismHandheld"

    /** Runs the enumeration if it has never run and this is a console. */
    fun discoverIfNeeded(context: Context) {
        if (HandheldDetection.current() == null) return
        if (PrismSettings.getHandheldKeysDiscovered()) return
        runCatching { discover() }
            .onFailure { PrismLogger.logWarning(TAG, "Could not read the console's buttons: " + it.message) }
        PrismSettings.setHandheldKeysDiscovered(true)
    }

    /**
     * The codes worth asking about.
     *
     * `KeyCharacterMap.getKeys()`, which would enumerate a pad in one call, is not part of the public
     * SDK, so the hardware is asked directly instead: `InputDevice.hasKeys` reports, for each code,
     * whether this device can produce it. The range is the gamepad block (96..203, which includes the
     * sixteen generic buttons), the D-pad's four, and the menu and system keys a console also wires
     * to its pad.
     */
    private val CANDIDATES: IntArray = buildList {
        addAll(19..22)
        addAll(96..203)
        add(3)
        add(82)
        addAll(108..110)
    }.toIntArray()

    private fun discover() {
        val codes = LinkedHashSet<Int>()
        for (id in InputDevice.getDeviceIds()) {
            val device = InputDevice.getDevice(id) ?: continue
            val gamepad = device.sources and
                (InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK) != 0
            if (!gamepad) continue
            // The D-pad and the sticks are rows Prism ships: a stick reports motion rather than a
            // key, and the D-pad's four codes are one element with four positions.
            val supported = runCatching { device.hasKeys(*CANDIDATES) }.getOrNull() ?: continue
            CANDIDATES.forEachIndexed { index, code ->
                if (supported.getOrNull(index) == true) codes += code
            }
        }
        if (codes.isEmpty()) return

        var added = 0
        for (code in codes) {
            if (code <= 0) continue
            if (HandheldKeys.isDpadCode(code)) continue
            if (HandheldKeys.fromCode(code) != null) continue
            // A pad's character map can also carry ordinary keyboard codes. Those are not buttons on
            // the console and mapping them would fill the list with things nobody pressed.
            if (code < 96 && code != 3 && code != 82) continue
            val key = HandheldKeys.fromPressedCode(code)
            if (HandheldMap.load().any { it.key.id == key.id }) continue
            HandheldMap.add(key)
            added++
        }
        PrismLogger.logInfo(TAG, "Found " + codes.size + " codes on the console's pad, added " + added)
    }
}
