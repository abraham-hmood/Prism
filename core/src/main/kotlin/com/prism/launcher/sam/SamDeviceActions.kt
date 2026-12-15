package com.prism.launcher.sam

/**
 * The things Sam can actually do on the device it is running on.
 *
 * ## Why this is an interface with defaults
 *
 * A phone can set an alarm, toggle the torch and place a call. A desktop cannot do any of those,
 * and a headset can do some of them and not others. Rather than a skill asking what platform it is
 * on, every action here has a default of `false`, meaning "this device cannot do that", and each
 * host installs the actions it really supports. A skill that calls one then reports the truth: the
 * alarm was set, or this device cannot set alarms.
 *
 * Returning [Boolean] rather than nothing is what makes that possible. A skill that silently called
 * a no-op would tell the user the alarm was set when nothing happened.
 *
 * ## Installation
 *
 * [install] is called once at startup by each host. Android installs
 * `com.prism.launcher.sam.AndroidSamActions`; the desktop installs its own. Tests and any host that
 * has not installed yet get [None], where every action declines.
 */
interface SamDeviceActions {

    fun openApp(name: String): Boolean = false

    /** Opens a system panel: "wifi", "bluetooth", "battery", "storage", "display", "sound". */
    fun openSetting(panel: String): Boolean = false

    fun setAlarm(hour: Int, minute: Int, label: String): Boolean = false

    fun showAlarms(): Boolean = false

    fun setTimer(seconds: Long, label: String): Boolean = false

    fun showTimers(): Boolean = false

    fun startStopwatch(): Boolean = false

    fun call(target: String): Boolean = false

    fun showRecents(): Boolean = false

    fun message(target: String, body: String): Boolean = false

    fun readMessages(): Boolean = false

    fun sendEmail(to: String, subject: String, body: String): Boolean = false

    fun addEvent(title: String, beginMillis: Long, durationMinutes: Int): Boolean = false

    fun showCalendar(): Boolean = false

    fun addContact(name: String, number: String): Boolean = false

    fun navigate(query: String): Boolean = false

    /** "coffee", "petrol", "pharmacy", "hospital" and so on. */
    fun nearby(kind: String): Boolean = false

    fun searchWeb(query: String): Boolean = false

    fun openUrl(url: String): Boolean = false

    fun play(query: String): Boolean = false

    fun pause(): Boolean = false

    fun resume(): Boolean = false

    fun next(): Boolean = false

    fun previous(): Boolean = false

    fun setVolume(percent: Int): Boolean = false

    fun setBrightness(percent: Int): Boolean = false

    fun setWifi(on: Boolean): Boolean = false

    fun setBluetooth(on: Boolean): Boolean = false

    fun setAirplane(on: Boolean): Boolean = false

    fun setFlashlight(on: Boolean): Boolean = false

    fun setDoNotDisturb(on: Boolean): Boolean = false

    fun setRotationLock(on: Boolean): Boolean = false

    fun openCamera(): Boolean = false

    fun takePhoto(): Boolean = false

    fun recordVideo(): Boolean = false

    fun takeSelfie(): Boolean = false

    fun setReminder(text: String, atMillis: Long): Boolean = false

    fun addNote(text: String): Boolean = false

    fun readNotes(): Boolean = false

    fun openFiles(path: String?): Boolean = false

    fun share(text: String): Boolean = false

    fun copyToClipboard(text: String): Boolean = false

    fun readClipboard(): String? = null

    fun readNotifications(): String? = null

    fun lockScreen(): Boolean = false

    fun takeScreenshot(): Boolean = false

    fun speak(text: String): Boolean = false

    fun stopSpeaking(): Boolean = false

    fun openPrismPage(page: String): Boolean = false

    fun batteryPercent(): Int = -1

    fun isCharging(): Boolean = false

    fun storageFreeBytes(): Long = -1

    fun deviceName(): String = ""

    /** Wall clock, in milliseconds. An action so tests can pin it. */
    fun now(): Long = System.currentTimeMillis()

    /** The device's UTC offset in minutes, for anything that has to state a local time. */
    fun utcOffsetMinutes(): Int = 0

    /** True when this host can place calls and send texts. */
    fun canCommunicate(): Boolean = false

    /** Every action declines. */
    object None : SamDeviceActions

    /**
     * The installed host.
     *
     * Held in the companion rather than on the interface, because an interface cannot have a
     * backing field of its own. The call sites are unchanged: `SamDeviceActions.install(...)` and
     * `SamDeviceActions.host()` still work from the outside.
     */
    companion object {
        @Volatile
        private var installed: SamDeviceActions? = null

        fun install(actions: SamDeviceActions) {
            installed = actions
        }

        /** The installed host, or [None]. Never null, so callers never branch on installation. */
        fun host(): SamDeviceActions = installed ?: None
    }
}
