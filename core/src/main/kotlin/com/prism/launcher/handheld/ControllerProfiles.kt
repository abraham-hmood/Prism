package com.prism.launcher.handheld

/**
 * The HID gamepad Prism presents over Bluetooth.
 *
 * ## Why the descriptor is written by hand
 *
 * `BluetoothHidDevice` takes a raw report descriptor, so being a controller means describing one in
 * HID's own byte language. There is no builder in the Android SDK and no way to borrow another
 * device's: the descriptor has to be ours.
 *
 * This one is the plainest gamepad that every host understands: four 8-bit axes (the two sticks), a
 * four-bit hat switch (the D-pad, because a hat is what a D-pad is in HID), and sixteen buttons.
 * Seven report bytes, in that order. Nothing about it is vendor specific, which is exactly why it
 * works when the host is a console's own Bluetooth stack rather than a general purpose computer.
 *
 * ## What actually differs between the profiles
 *
 * The SDP record. A game that supports "a Bluetooth controller" reads the name, provider and
 * subclass the device advertises, and many match on the name: that is why [ControllerProfile] has an
 * `sdpName` per controller rather than one name for all of them. The report layout stays the same
 * for every profile on purpose. A descriptor claiming to be a DualSense byte for byte and then
 * sending a generic gamepad report would be worse than an honest one, because the host would parse
 * the wrong thing rather than a thing it knows.
 */
object HidGamepad {

    /** Reported with every input report. Zero means the descriptor declares no report ids. */
    const val REPORT_ID = 0

    /** Bytes in one input report: four axes, the hat, then sixteen buttons. */
    const val REPORT_BYTES = 7

    /** The hat value that means "centred". The descriptor allows 0..7 for the eight directions. */
    const val HAT_NEUTRAL = 8

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /**
     * The report descriptor.
     *
     * Read it as: Generic Desktop / Game Pad, application collection; four 8-bit absolute axes; a
     * four-bit hat switch in degrees with a null state; four bits of padding because HID packs to
     * bytes; a sixteen-bit button array; end collection.
     */
    val DESCRIPTOR: ByteArray = bytes(
        0x05, 0x01,             // Usage Page (Generic Desktop)
        0x09, 0x05,             // Usage (Game Pad)
        0xA1, 0x01,             // Collection (Application)
        0x09, 0x30,             //   Usage (X)
        0x09, 0x31,             //   Usage (Y)
        0x09, 0x32,             //   Usage (Z)
        0x09, 0x35,             //   Usage (Rz)
        0x15, 0x00,             //   Logical Minimum (0)
        0x26, 0xFF, 0x00,       //   Logical Maximum (255)
        0x75, 0x08,             //   Report Size (8)
        0x95, 0x04,             //   Report Count (4)
        0x81, 0x02,             //   Input (Data, Variable, Absolute)
        0x05, 0x01,             //   Usage Page (Generic Desktop)
        0x09, 0x39,             //   Usage (Hat switch)
        0x15, 0x00,             //   Logical Minimum (0)
        0x25, 0x07,             //   Logical Maximum (7)
        0x35, 0x00,             //   Physical Minimum (0)
        0x46, 0x3B, 0x01,       //   Physical Maximum (315 degrees)
        0x65, 0x14,             //   Unit (Eng Rot: degrees)
        0x75, 0x04,             //   Report Size (4)
        0x95, 0x01,             //   Report Count (1)
        0x81, 0x42,             //   Input (Data, Variable, Absolute, Null State)
        0x65, 0x00,             //   Unit (None)
        0x25, 0x00,             //   Logical Maximum (0)
        0x75, 0x04,             //   Report Size (4)
        0x95, 0x01,             //   Report Count (1)
        0x81, 0x03,             //   Input (Constant) - padding to the byte
        0x05, 0x09,             //   Usage Page (Button)
        0x19, 0x01,             //   Usage Minimum (1)
        0x29, 0x10,             //   Usage Maximum (16)
        0x15, 0x00,             //   Logical Minimum (0)
        0x25, 0x01,             //   Logical Maximum (1)
        0x75, 0x01,             //   Report Size (1)
        0x95, 0x10,             //   Report Count (16)
        0x81, 0x02,             //   Input (Data, Variable, Absolute)
        0xC0,                   // End Collection
    )

    /** An axis value as HID reports it: signed -1..1 becomes 0..255 with 128 at rest. */
    fun axis(value: Float): Int = (128f + value.coerceIn(-1f, 1f) * 127f).toInt().coerceIn(0, 255)

    /**
     * One input report.
     *
     * Axes are given as -1..1 so callers never have to know about 128. A hat of
     * [HAT_NEUTRAL] is the centred D-pad; 0..7 are the eight directions, clockwise from up.
     */
    fun report(
        leftX: Float = 0f,
        leftY: Float = 0f,
        rightX: Float = 0f,
        rightY: Float = 0f,
        hat: Int = HAT_NEUTRAL,
        buttons: Int = 0,
    ): ByteArray = byteArrayOf(
        axis(leftX).toByte(),
        axis(leftY).toByte(),
        axis(rightX).toByte(),
        axis(rightY).toByte(),
        ((hat.coerceIn(0, 8)) and 0x0F).toByte(),
        (buttons and 0xFF).toByte(),
        ((buttons shr 8) and 0xFF).toByte(),
    )

    /**
     * Which of the sixteen buttons a mapped key presses.
     *
     * The order is the one every gamepad game already expects from an Xbox-shaped pad, so a key
     * mapped to "A" is button 1 in the report and appears as A on the other end. A key that is not
     * a button (a stick, the D-pad) returns -1 and is carried by the axes and the hat instead.
     */
    fun buttonBit(key: HandheldKey): Int = when (key.id) {
        HandheldKeys.A.id -> 0
        HandheldKeys.B.id -> 1
        HandheldKeys.X.id -> 2
        HandheldKeys.Y.id -> 3
        HandheldKeys.L1.id -> 4
        HandheldKeys.R1.id -> 5
        HandheldKeys.L2.id -> 6
        HandheldKeys.R2.id -> 7
        HandheldKeys.SELECT.id -> 8
        HandheldKeys.START.id -> 9
        HandheldKeys.HOME.id -> 10
        HandheldKeys.L3.id -> 11
        HandheldKeys.R3.id -> 12
        HandheldKeys.DPAD.id -> 13
        else -> -1
    }
}

/**
 * One controller Prism can present itself as over Bluetooth.
 *
 * [sdpName] is what the other end shows in its pairing screen, and [provider] is the company name
 * beside it. Those two strings are the whole of the identity a Bluetooth host sees, so a profile is
 * a name and not a different protocol.
 */
data class ControllerProfile(
    val id: String,
    val label: String,
    val sdpName: String,
    val provider: String,
    val description: String,
) {
    /** The report descriptor this profile advertises. Shared, see [HidGamepad]. */
    fun descriptor(): ByteArray = HidGamepad.DESCRIPTOR
}

/**
 * The controllers in the dropdown.
 *
 * A SHORT LIST ON PURPOSE. A console's Bluetooth stack treats some names specially and ignores
 * others, and a list of forty controllers where most are a name nobody's stack looks at would imply
 * precision that is not there. These six are the names that actually change behaviour in the wild:
 * two console families that several Android games recognise, and a generic one for everything else.
 */
object ControllerProfiles {

    val GENERIC = ControllerProfile(
        "generic", "Generic gamepad", "Prism Gamepad", "Prism",
        "A plain Bluetooth gamepad that any Android game accepts",
    )
    val XBOX = ControllerProfile(
        "xbox", "Xbox controller", "Xbox Wireless Controller", "Microsoft",
        "The pad most Android games have a built-in layout for",
    )
    val PLAYSTATION = ControllerProfile(
        "playstation", "PlayStation controller", "Wireless Controller", "Sony Interactive Entertainment",
        "A DualShock 4 shaped identity",
    )
    val DUALSENSE = ControllerProfile(
        "dualsense", "PlayStation 5 controller", "DualSense Wireless Controller", "Sony Interactive Entertainment",
        "A DualSense shaped identity, for games that look for one",
    )
    val SWITCH_PRO = ControllerProfile(
        "switch_pro", "Switch Pro controller", "Pro Controller", "Nintendo",
        "For emulators and games that expect Nintendo's button order",
    )
    val EIGHTBITDO = ControllerProfile(
        "eightbitdo", "8BitDo Pro 2", "8BitDo Pro 2", "8BitDo",
        "A widely supported third party pad identity",
    )

    val ALL: List<ControllerProfile> =
        listOf(GENERIC, XBOX, PLAYSTATION, DUALSENSE, SWITCH_PRO, EIGHTBITDO)

    fun byId(id: String): ControllerProfile = ALL.firstOrNull { it.id == id } ?: GENERIC

    /** Which profile is chosen right now, falling back to the generic pad. */
    fun selected(): ControllerProfile = byId(com.prism.launcher.PrismSettings.getHandheldController())
}
