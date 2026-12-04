package com.prism.launcher.writer

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings
import com.prism.launcher.pdb.Pdb

/**
 * Making Prism Writer the keyboard, and putting the old one back.
 *
 * ## Why this is not just a settings screen
 *
 * Android only lets the system change the input method: `DEFAULT_INPUT_METHOD` is a secure setting
 * and the `ime` command runs as the `shell` user. A launcher that can only open
 * `ACTION_INPUT_METHOD_SETTINGS` makes the user hunt through a system menu for a switch, which is
 * exactly the friction the person asking for this feature wanted gone.
 *
 * So this goes through **PDB — the Prism Debug Bridge — running on the headset itself**. PDB's
 * whole point is a shell on a machine without adb, and a headset is such a machine; here the local
 * end runs the same `/system/bin/sh -c` PDB uses on a remote target and asks for
 *
 *     ime enable <pkg>/<service>
 *     ime set    <pkg>/<service>
 *
 * which is the documented, non-root pair of commands. On a build where Prism is a system app (its
 * manifest already declares `WRITE_SECURE_SETTINGS`) the same two settings are written directly if
 * the shell refuses, because there the permission really is held.
 *
 * When neither path is allowed the picker is opened on a phone, because selecting it there is one
 * tap and it really does type everywhere. A headset gets no picker — its list is about the flat
 * display, and the interesting surface is a page on a `VirtualDisplay` — so the switch does the same
 * two commands there and, because a page cannot be covered by any system keyboard, ALSO leaves the
 * VR Writer bubble switched on. Neither route depends on the other: the IME is the headset's
 * keyboard everywhere the system asks for one, and the bubble is how a Prism page is typed on.
 *
 * ## Disabling means "the keyboard you had"
 *
 * Enabling records the previous IME. Disabling restores it, so the toggle is reversible in the way
 * a person means: turn Prism Writer off and the keyboard they were using comes back, not a
 * random other one. If the previous IME has since been uninstalled, the first still-enabled
 * keyboard is used instead.
 */
object WriterIme {

    private const val TAG = "PrismWriterIme"

    /** The InputMethodService's class, fully qualified: what `ime enable` needs after the package. */
    const val SERVICE = "com.prism.launcher.writer.PrismWriterService"

    /** `package/class`, the form both `ime` and the secure settings store. */
    fun component(context: Context): String = context.packageName + "/" + SERVICE

    /**
     * `com.prism.launcher/.writer.PrismWriterService`: the short flattened form `ime` takes.
     *
     * The two forms mean the same thing to the command, and this is the one the switch runs, so a
     * log line or a pasted terminal command is the same string as the one that did the work.
     */
    fun shellComponent(context: Context): String =
        context.packageName + "/." + SERVICE.removePrefix(context.packageName + ".")

    /**
     * Reads one of the keyboard secure settings, or "" when the platform refuses.
     *
     * Android 14 hides `ENABLED_INPUT_METHODS` and `DEFAULT_INPUT_METHOD` from apps targeting API
     * 34 or later: the read throws `SecurityException` from `Settings.NameValueCache`. Prism
     * targets 35, so on every headset these reads can throw, and a settings screen that merely
     * asks about the keyboard must not die for it. Nothing here treats the value as authoritative.
     */
    private fun read(context: Context, key: String): String =
        runCatching { Settings.Secure.getString(context.contentResolver, key) }
            .getOrNull()
            .orEmpty()

    /** The IME the system would use right now, flattened, or "" when it has none. */
    fun current(context: Context): String {
        val stored = read(context, Settings.Secure.DEFAULT_INPUT_METHOD)
        if (stored.isNotBlank()) return stored
        // Unreadable on Android 14+. The system only binds the keyboard it has selected, so a live
        // Prism Writer service is proof that Prism Writer is the active one.
        return if (PrismWriterService.Presence.bound) component(context) else ""
    }

    fun isActive(context: Context): Boolean = same(context, current(context))

    /** Every keyboard the user has enabled, Prism Writer included or not. */
    fun enabledIds(context: Context): List<String> {
        val stored = read(context, Settings.Secure.ENABLED_INPUT_METHODS)
        if (stored.isNotBlank()) {
            // Entries are `pkg/service;subtypeHash`; the subtype suffix is not part of the id.
            return stored.split(':')
                .map { it.substringBefore(';').trim() }
                .filter { it.isNotBlank() }
        }
        // The same restriction covers the enabled list. The framework's own list is the supported,
        // permission-free equivalent, and it is what `isEnabled` and `write` need either way.
        return runCatching {
            val imm = context.getSystemService(InputMethodManager::class.java) ?: return emptyList()
            imm.enabledInputMethodList.map { it.packageName + "/" + it.serviceName }
        }.getOrDefault(emptyList())
    }

    fun isEnabled(context: Context): Boolean = enabledIds(context).any { same(context, it) }

    /**
     * Enables Prism Writer and selects it.
     *
     * Returns true only when the system now reports Prism Writer as the active keyboard; false means
     * the caller should tell the user that the picker was opened instead.
     */
    fun enable(context: Context): Boolean {
        // A Prism page is a window on Prism's own VirtualDisplay, so Android's keyboard window can
        // never appear over one. On a headset "enable Prism Writer" therefore means Prism Writer's
        // own keyboard panel -- the same multi-finger key surface -- not the system IME. Selecting
        // the IME here used to switch the flat keyboard on and leave the room with nothing to type on.
        if (onHeadset(context)) {
            PrismSettings.setWriterBubble(true)
            PrismLogger.logInfo(TAG, "headset: the in-room Writer keyboard is on")
            return true
        }
        if (isActive(context)) return true
        // Whatever the system decides, the switch means "I want Prism Writer now", so the VR bubble
        // is turned on too. The two are independent: the IME is what the system raises, and the
        // bubble is what appears over a page on a VirtualDisplay, which no IME can cover.
        runCatching { PrismSettings.setWriterBubble(true) }
        val id = component(context)
        val shell = shellComponent(context)
        val previous = current(context)
        if (previous.isNotEmpty() && !same(context, previous)) {
            PrismSettings.setWriterPreviousIme(previous)
        }

        // 1. PDB into this device — the headset bridging itself, which is what the switch means.
        //    These are the two commands, in this order, with no conditions between them:
        //
        //        pdb shell ime enable com.prism.launcher/.writer.PrismWriterService
        //        pdb shell ime set    com.prism.launcher/.writer.PrismWriterService
        //
        //    `enable` is what puts Prism Writer in the system's list of keyboards; `set` is what
        //    makes it the one in front of the user. Doing only the first leaves it listed and never
        //    selected, which is the state the settings row used to report as "enabled, but another
        //    keyboard is selected".
        val enabled = runIme("enable $shell")
        PrismLogger.logInfo(TAG, "pdb shell ime enable $shell -> ${enabled.code}")
        if (enabled.code != 0 || enabled.err.isNotBlank()) {
            PrismLogger.logInfo(TAG, "ime enable said: ${enabled.err.trim()}")
        }
        val selected = runIme("set $shell")
        PrismLogger.logInfo(TAG, "pdb shell ime set $shell -> ${selected.code}")
        if (selected.code != 0 || selected.err.isNotBlank()) {
            PrismLogger.logInfo(TAG, "ime set said: ${selected.err.trim()}")
        }
        if (isActive(context)) return true

        // The system binds its keyboard asynchronously, so a switch that has worked does not say so
        // in the same millisecond. Only waited for off the main thread: this is a settings action.
        if (waitForSwitch { isActive(context) }) return true

        // 2. A privileged install can write the two secure settings itself.
        if (write(context, id, enable = true, fallback = null)) return true

        // 3. Only the system can select an IME now. On a phone that is its own list, one tap away.
        //    On a headset the list cannot help: Android's keyboard would open on the flat display,
        //    never over a Prism page, so opening Meta's settings there is a detour that looks like a
        //    failure. The bubble was turned on above and the next stage tick puts it in the room.
        PrismLogger.logWarning(TAG, "neither PDB nor a secure-settings write selected Prism Writer")
        if (!onHeadset(context)) openPicker(context)
        return false
    }

    /**
     * One `ime` command, through this device's own shell.
     *
     * The first attempt is the plain command, because a privileged install and a build with the
     * secure-settings grant both allow it. A sideloaded build on a stock headset does not: the `ime`
     * tool checks the caller's uid, and an application is not the `shell` user. So a refusal is
     * retried once through `su`, which is what makes the same switch work on a rooted headset and
     * costs nothing on one that is not (no `su` is an instant "not found", not a hang).
     */
    private fun runIme(command: String): Pdb.ShellResult {
        val direct = Pdb.runLocal("ime $command")
        if (direct.code == 0 && direct.err.isBlank()) return direct
        val refused = direct.code != 0 ||
            direct.err.contains("ermission", ignoreCase = true) ||
            direct.err.contains("not allowed", ignoreCase = true)
        if (!refused) return direct
        val rooted = Pdb.runLocal("su -c 'ime $command'")
        return if (rooted.code == 0 && rooted.err.isBlank()) rooted else direct
    }

    /**
     * Puts the previous keyboard back and disables Prism Writer. Returns true when Prism Writer is
     * no longer the active keyboard.
     */
    fun disable(context: Context): Boolean {
        // On a headset the switch is the in-room keyboard and nothing else, so turning it off must
        // not also rewrite which keyboard the system would use on the headset's flat display.
        if (onHeadset(context)) {
            PrismSettings.setWriterBubble(false)
            PrismLogger.logInfo(TAG, "headset: the in-room Writer keyboard is off")
            return true
        }
        // Off means off everywhere: the bubble goes with the switch, whatever the system then does.
        runCatching { PrismSettings.setWriterBubble(false) }
        val id = component(context)
        val enabled = enabledIds(context)
        val recorded = PrismSettings.getWriterPreviousIme()
        val fallback = recorded.takeIf { it.isNotBlank() && !same(context, it) && enabled.any { e -> same(context, e) } }
            ?: enabled.firstOrNull { !same(context, it) }

        if (fallback != null) {
            val restored = Pdb.runLocal("ime set $fallback")
            if (restored.code != 0 || restored.err.isNotBlank()) {
                PrismLogger.logInfo(TAG, "ime set $fallback returned ${restored.code}: ${restored.err.trim()}")
            }
        }
        val disabled = Pdb.runLocal("ime disable " + shellComponent(context))
        if (disabled.code != 0 || disabled.err.isNotBlank()) {
            PrismLogger.logInfo(TAG, "ime disable returned ${disabled.code}: ${disabled.err.trim()}")
        }
        if (waitForSwitch { !isActive(context) && !isEnabled(context) }) return true

        if (write(context, id, enable = false, fallback = fallback)) return true
        PrismLogger.logWarning(TAG, "neither PDB nor a secure-settings write disabled Prism Writer")
        if (!onHeadset(context)) openPicker(context)
        return false
    }

    /**
     * The privileged path: write the keyboard settings directly.
     *
     * `WRITE_SECURE_SETTINGS` is declared in Prism's manifest, so a system or privileged install
     * holds it and an ordinary sideloaded one does not — hence the permission check rather than a
     * crash, and hence the picker as the last resort.
     */
    private fun write(context: Context, id: String, enable: Boolean, fallback: String?): Boolean {
        if (!canSwitch(context)) return false
        return runCatching {
            val resolver = context.contentResolver
            val existing = enabledIds(context).filterNot { same(context, it) }
            val list = if (enable) existing + id else existing
            var ok = Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_INPUT_METHODS,
                list.joinToString(":"),
            )
            if (enable) {
                ok = Settings.Secure.putString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD, id) && ok
            } else if (same(context, current(context))) {
                val next = fallback?.takeIf { it.isNotBlank() } ?: list.firstOrNull()
                if (next != null) {
                    ok = Settings.Secure.putString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD, next) && ok
                }
            }
            ok && if (enable) isActive(context) else !isActive(context)
        }.getOrElse {
            PrismLogger.logInfo(TAG, "secure-settings write refused: ${it.message}")
            false
        }
    }

    /**
     * Whether this install is allowed to switch keyboards for real.
     *
     * Writing the two settings needs `WRITE_SECURE_SETTINGS`, which a sideloaded install is not
     * granted, and the `ime` command only obeys the `shell` user. Without the permission the
     * switch has to ask the system, and the row says so instead of pretending otherwise.
     */
    fun canSwitch(context: Context): Boolean = context.checkSelfPermission(
        Manifest.permission.WRITE_SECURE_SETTINGS,
    ) == PackageManager.PERMISSION_GRANTED

    /**
     * True on a headset, where a system keyboard cannot be typed on from a Prism page.
     *
     * `android.hardware.vr.headtracking` is the feature the VR manifest already requires, and the
     * runtimes that run Prism's stage report it; the manufacturer check covers a runtime that does
     * not. It is a routing decision, not a capability claim: on a headset the switch's honest answer
     * is the bubble, and on a phone it is Android's own picker.
     */
    fun onHeadset(context: Context): Boolean =
        com.prism.launcher.platform.DeviceClass.onHeadset(context)

    /**
     * Android's own keyboard screens, in the order that costs the user the fewest taps.
     *
     *  * **Enabled, but not selected** — the system's IME picker: one list, one tap.
     *  * **Not enabled yet** — `showInputMethodAndSubtypeEnabler`, which opens Prism Writer's own
     *    enable switch rather than the whole keyboard settings page (API 28+).
     *  * **Neither** — the keyboard settings page, then the subtype chooser.
     *
     * No app can skip these on a stock headset: only the system may select an input method, and the
     * one tap belongs to the user. That is why the same press also turns on the VR bubble.
     */
    fun openPicker(context: Context) {
        // The switch runs on a worker because it spawns a shell; an activity launch belongs to the
        // main thread even when the decision to launch it was made elsewhere.
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val imm = context.getSystemService(InputMethodManager::class.java)
            if (isEnabled(context) && imm != null) {
                if (runCatching { imm.showInputMethodPicker() }.isSuccess) return@post
            }
            // The IME's own screen: one switch, not a list of every setting Android has.
            val enabler = imm != null && runCatching {
                imm.showInputMethodAndSubtypeEnabler(component(context))
            }.isSuccess
            if (enabler) return@post
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { PrismLogger.logError(TAG, "no input-method settings screen", it) }
            runCatching {
                context.startActivity(
                    Intent("android.settings.INPUT_METHOD_SUBTYPE_SETTINGS")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    /** One line the settings row can show for why the switch is where it is. */
    fun summary(context: Context): String = when {
        isActive(context) -> "Prism Writer is your keyboard. Turning this off puts the previous keyboard back."
        isEnabled(context) -> "Enabled, but another keyboard is selected. Turning this on makes Prism Writer the active one."
        canSwitch(context) -> "Makes Prism Writer the active keyboard by PDB-ing this device into itself " +
            "(`ime enable` then `ime set`). Turning it off restores the keyboard you were using."
        else -> "Switches to Prism Writer on a privileged install. Here Android keeps keyboard " +
            "switching to itself, so turning this on opens the keyboard settings to enable it."
    }

    /**
     * Polls [condition] for a moment, off the main thread only.
     *
     * Returns true as soon as it holds. On the main thread it answers immediately with what is true
     * now, because blocking a UI thread for the system's benefit is worse than a stale row.
     */
    private fun waitForSwitch(condition: () -> Boolean): Boolean {
        if (condition()) return true
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false
        repeat(20) {
            Thread.sleep(50)
            if (condition()) return true
        }
        return false
    }

    /** True when the stored string names this app's input method, in either flattened form. */
    private fun same(context: Context, flat: String): Boolean {
        if (flat.isBlank()) return false
        val parsed = ComponentName.unflattenFromString(flat) ?: return false
        return parsed.packageName == context.packageName && parsed.className == SERVICE
    }
}
