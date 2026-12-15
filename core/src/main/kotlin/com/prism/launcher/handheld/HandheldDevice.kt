package com.prism.launcher.handheld

import com.prism.core.PrismPlatform

/**
 * The handheld consoles Prism knows by name.
 *
 * ## Why a list of names rather than a capability check
 *
 * Android has no "am I a handheld" API. A G Cloud, an Odin 2 and a Galaxy S23 all report a
 * `Build.MODEL`, a gamepad source and a working display, and the only differences are the strings
 * the vendor stamped into the build. So the answer is read from those strings, and a device that
 * ships no recognisable string falls back to [GENERIC] only when it also looks like a console:
 * a gamepad is attached and there is no cellular radio. A phone with a Bluetooth pad paired to it
 * therefore stays a phone, which is the answer that keeps the Handheld section out of most Settings
 * screens.
 *
 * [needles] are matched against the manufacturer, brand, model and device strings joined together,
 * lowercased. They are deliberately short fragments: a vendor writes `Odin2`, `ODIN 2` and
 * `odin2_pro` for three revisions of the same console, and a list of exact model names would miss
 * two of them.
 */
enum class HandheldModel(val id: String, val label: String, private val needles: List<String>) {
    G_CLOUD("g_cloud", "Logitech G Cloud", listOf("logitech", "g cloud")),
    AYN_ODIN("ayn_odin", "AYN Odin", listOf("ayn", "odin")),
    RETROID("retroid", "Retroid Pocket", listOf("retroid")),
    ANBERNIC("anbernic", "Anbernic", listOf("anbernic", "rg35", "rg40", "rg556", "rgcube")),
    GPD("gpd", "GPD", listOf("gpd")),
    AYANEO("ayaneo", "AYANEO", listOf("ayaneo")),
    RAZER_EDGE("razer_edge", "Razer Edge", listOf("razer edge", "razer")),
    POWKIDDY("powkiddy", "Powkiddy", listOf("powkiddy")),

    /**
     * A console whose name nobody wrote down.
     *
     * Matched only by shape (a gamepad, no cellular radio), never by name. It exists so the section
     * can appear on hardware Prism has not seen before rather than being claimed as "not a handheld"
     * by a list that stops at 2026.
     */
    GENERIC("generic", "Handheld console", emptyList());

    /** Whether any needle appears in [haystack], which callers have already lowercased. */
    fun matches(haystack: String): Boolean =
        needles.any { it.isNotBlank() && haystack.contains(it) }
}

/**
 * A detected handheld: which model, and what the device called itself.
 *
 * [label] is the human name; [manufacturer] and [modelName] are kept because a bug report about the
 * mapping screen is much easier to act on when it says `Logitech / G Cloud` than when it says
 * "a handheld".
 */
data class HandheldDevice(
    val model: HandheldModel,
    val label: String,
    val manufacturer: String,
    val modelName: String,
) {
    /** True when a vendor name was recognised rather than the shape of the device inferred. */
    val isKnownModel: Boolean get() = model != HandheldModel.GENERIC

    /** One line for a settings subtitle. */
    fun describe(): String =
        if (manufacturer.isBlank() || modelName.isBlank() || modelName.equals(label, ignoreCase = true)) {
            label
        } else {
            label + " (" + manufacturer + " " + modelName + ")"
        }
}

/**
 * Works out whether Prism is running on a handheld console.
 *
 * ## The two ways in
 *
 * [detect] is pure: strings in, a device or null out. That is the part worth testing, and it is
 * testable on any JVM because nothing in it touches `android.os.Build`.
 *
 * [install] is how a host hands the answer over once it has read its own build strings and asked
 * whether a gamepad is attached. Android does that at startup; a computer installs nothing and gets
 * [current] resolving from [com.prism.core.PlatformHost.deviceName] alone, which never matches a
 * console, so the desktop and the laptop do not grow a Handheld section.
 */
object HandheldDetection {

    @Volatile
    private var device: HandheldDevice? = null

    /**
     * Whether [device] was installed by a host.
     *
     * Distinct from `device != null`, because "installed as not a handheld" and "never asked" are
     * different answers: the first must be trusted, the second has to be worked out.
     */
    @Volatile
    private var installed = false

    /**
     * The detection rule.
     *
     * A recognised name wins outright, even on a device with a SIM slot: a G Cloud with a data SIM
     * is still a G Cloud. Only the unnamed fallback looks at [hasGamepad] and [hasTelephony],
     * because that is the case where the shape of the device is the only evidence there is.
     */
    fun detect(
        manufacturer: String,
        brand: String,
        model: String,
        deviceName: String,
        hasGamepad: Boolean,
        hasTelephony: Boolean,
    ): HandheldDevice? {
        val haystack = listOf(manufacturer, brand, model, deviceName)
            .joinToString(" ")
            .lowercase()
        val named = HandheldModel.entries
            .firstOrNull { it != HandheldModel.GENERIC && it.matches(haystack) }
        if (named != null) {
            return HandheldDevice(named, named.label, manufacturer, model)
        }
        if (!hasGamepad || hasTelephony) return null
        return HandheldDevice(
            HandheldModel.GENERIC,
            HandheldModel.GENERIC.label,
            manufacturer,
            model,
        )
    }

    /** Records what the host decided. Passing null is a real answer: this machine is not one. */
    fun install(value: HandheldDevice?) {
        device = value
        installed = true
    }

    /** The detected console, or null when this machine is not one. */
    fun current(): HandheldDevice? {
        if (installed) return device
        // No host has installed an answer, so fall back to the one string every platform has. It is
        // enough for a console whose vendor name is in the string (which is what the needles look
        // for) and it never matches a computer's hostname.
        val name = runCatching { PrismPlatform.host.deviceName() }.getOrNull().orEmpty()
        if (name.isBlank()) return null
        return detect(name, name, name, name, hasGamepad = false, hasTelephony = false)
    }

    /** True when the Handheld section belongs in Settings on this machine. */
    fun isHandheld(): Boolean = current() != null
}
