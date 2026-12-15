package com.prism.launcher.handheld

import com.prism.core.json.JSONObject
import com.prism.launcher.trusted.TrustedDevices

/**
 * The meshnet half of the handheld controller: the failsafe, not the default.
 *
 * ## Why this exists
 *
 * A console cannot host a Bluetooth peripheral for itself. A HID device's reports are delivered to
 * a HOST, and Android provides no loopback that makes one device both ends of that link, so the
 * self serve step can advertise a pad (which it does) but the console cannot be the thing that
 * pairs to it. The pad it advertises is usable by the phone, the desktop or the headset beside it,
 * and nothing on the console can consume it.
 *
 * What can consume it, and turn it into a controller the console's own games see, is the console as
 * a Bluetooth HID HOST. So the trusted device here is the one that offers the pad, and the console
 * pairs to it: the trusted device presents itself as a handheld controller over Bluetooth, and the
 * console's presses travel the other way over the mesh.
 *
 * The result is a real input device in the console's input system, which is the only arrangement in
 * which a game that insists on a controller can be satisfied.
 *
 * ## Trust
 *
 * Every packet is accepted only from a device that is already trusted and confirmed, checked by
 * address on arrival. Nothing here adds a pairing, removes one, or widens one: it is a control
 * channel between two devices that have already agreed to talk.
 */
object HandheldRelay {

    /** Console to trusted device: offer me a pad. */
    const val OPCODE_REQUEST: Byte = 0x7C

    /** Trusted device to console: the pad is being advertised. */
    const val OPCODE_READY: Byte = 0x7D

    /** Console to trusted device: this is the state of the pad. */
    const val OPCODE_INPUT: Byte = 0x7E

    /**
     * The trusted device currently being used as the pad, by address, or null.
     *
     * Read by the console's key handling on every press, so it is a plain volatile field rather than
     * a lookup: the lookup would walk the trust file once per button.
     */
    @Volatile
    var activePeer: String? = null

    /** Runs on the trusted device when a console asks for a pad. */
    @Volatile
    var onRequest: ((peerIp: String, profileId: String) -> Unit)? = null

    /** Runs on the trusted device for every state packet: the hat and the button bits. */
    @Volatile
    var onInput: ((peerIp: String, hat: Int, buttons: Int) -> Unit)? = null

    /** Runs on the console when the trusted device says its pad is up. */
    @Volatile
    var onReady: ((peerIp: String) -> Unit)? = null

    /**
     * Trusted devices that are on the mesh right now.
     *
     * Online rather than merely trusted: a record for a phone that is switched off is not something
     * the user can pick in a dialog that is about to pair over Bluetooth.
     */
    fun candidates(): List<TrustedDevices.Trust> = runCatching {
        TrustedDevices.all().filter { it.online }
    }.getOrDefault(emptyList())

    /** Whether [ip] is a confirmed trusted device, by address. */
    fun isTrusted(ip: String): Boolean = runCatching {
        TrustedDevices.byIp(ip)?.confirmed == true
    }.getOrDefault(false)

    fun request(peerIp: String, profileId: String): Boolean = runCatching {
        TrustedDevices.sender(
            peerIp,
            OPCODE_REQUEST,
            JSONObject().apply {
                put("profile", profileId)
                put("name", TrustedDevices.localName.invoke())
            }.toString(),
        )
        true
    }.getOrDefault(false)

    fun ready(peerIp: String, profileId: String, name: String): Boolean = runCatching {
        TrustedDevices.sender(
            peerIp,
            OPCODE_READY,
            JSONObject().apply {
                put("profile", profileId)
                put("name", name)
                put("fp", TrustedDevices.localFingerprint())
            }.toString(),
        )
        true
    }.getOrDefault(false)

    fun input(peerIp: String, hat: Int, buttons: Int): Boolean = runCatching {
        TrustedDevices.sender(
            peerIp,
            OPCODE_INPUT,
            JSONObject().apply {
                put("hat", hat)
                put("buttons", buttons)
            }.toString(),
        )
        true
    }.getOrDefault(false)

    /** Handles one relay packet. Returns whether it was taken. */
    fun onPacket(peerIp: String, opcode: Byte, payload: String): Boolean {
        if (!isTrusted(peerIp)) return false
        return when (opcode) {
            OPCODE_REQUEST -> runCatching {
                val profile = JSONObject(payload).optString("profile")
                onRequest?.invoke(peerIp, profile.ifBlank { ControllerProfiles.GENERIC.id })
                true
            }.getOrDefault(false)

            OPCODE_READY -> runCatching {
                onReady?.invoke(peerIp)
                true
            }.getOrDefault(false)

            OPCODE_INPUT -> runCatching {
                val json = JSONObject(payload)
                onInput?.invoke(peerIp, json.optInt("hat", HidGamepad.HAT_NEUTRAL), json.optInt("buttons"))
                true
            }.getOrDefault(false)

            else -> false
        }
    }
}
