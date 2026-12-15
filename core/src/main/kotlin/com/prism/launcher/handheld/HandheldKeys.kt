package com.prism.launcher.handheld

/**
 * One control on a handheld, as the mapping screen and the Bluetooth server both see it.
 *
 * ## Why this is a class and not an enum
 *
 * An enum can only hold the buttons somebody thought of, and the whole point of the "+" row is that
 * a console may have a button Prism has never heard of. A key that arrived by being pressed
 * therefore has to be the same kind of thing as one that shipped here, or every list downstream
 * would need a second case for "unknown, but real".
 *
 * [code] is the Android `KeyEvent` key code. Sticks and the D-pad are `0`: a stick reports motion
 * instead of a key, and the D-pad's four directions are resolved from [HandheldKeys.dpadDirection]
 * because the user maps one D-pad, not four unrelated keys.
 */
data class HandheldKey(
    val id: String,
    val label: String,
    val code: Int,
    val kind: Kind,
) {
    enum class Kind {
        /** A stick. The mapping screen scales this rather than placing a point. */
        STICK,

        /** The D-pad, mapped as four positions in one row. */
        DPAD,

        /** A face or shoulder button. */
        BUTTON,

        /** An analogue trigger, which arrives as a button on most consoles. */
        TRIGGER,

        /** Start, select, home, guide: buttons the system may also act on. */
        SYSTEM,
    }

    /** The four directions the D-pad element has icons for. */
    enum class Direction { UP, DOWN, LEFT, RIGHT }

    val isStick: Boolean get() = kind == Kind.STICK

    /** The short label drawn on the icon the user drags, kept to a few characters. */
    val short: String
        get() = when (id) {
            HandheldKeys.LEFT_STICK.id -> "LS"
            HandheldKeys.RIGHT_STICK.id -> "RS"
            HandheldKeys.DPAD.id -> "D"
            else -> label.take(3).uppercase()
        }

    companion object {
        fun byId(id: String): HandheldKey? = HandheldKeys.byId(id)
    }
}

/**
 * Every control a handheld ships with, plus whatever the user adds.
 *
 * THE CODES ARE ANDROID'S AND ARE WRITTEN OUT HERE. `:core` is a plain JVM module, so
 * `android.view.KeyEvent` is not on its classpath, and the alternative (a string name per button
 * parsed at the edge) would mean the mapping store could not say which physical button a row is
 * about. The numbers are stable parts of the Android API; they have not moved since 2011.
 */
object HandheldKeys {

    val LEFT_STICK = HandheldKey("left_stick", "Left joystick", 0, HandheldKey.Kind.STICK)
    val RIGHT_STICK = HandheldKey("right_stick", "Right joystick", 0, HandheldKey.Kind.STICK)
    val DPAD = HandheldKey("dpad", "D-pad", 0, HandheldKey.Kind.DPAD)
    val A = HandheldKey("a", "A", 96, HandheldKey.Kind.BUTTON)
    val B = HandheldKey("b", "B", 97, HandheldKey.Kind.BUTTON)
    val X = HandheldKey("x", "X", 99, HandheldKey.Kind.BUTTON)
    val Y = HandheldKey("y", "Y", 100, HandheldKey.Kind.BUTTON)
    val L1 = HandheldKey("l1", "L1", 102, HandheldKey.Kind.BUTTON)
    val R1 = HandheldKey("r1", "R1", 103, HandheldKey.Kind.BUTTON)
    val L2 = HandheldKey("l2", "L2", 104, HandheldKey.Kind.TRIGGER)
    val R2 = HandheldKey("r2", "R2", 105, HandheldKey.Kind.TRIGGER)
    val L3 = HandheldKey("l3", "L3", 106, HandheldKey.Kind.BUTTON)
    val R3 = HandheldKey("r3", "R3", 107, HandheldKey.Kind.BUTTON)
    val START = HandheldKey("start", "Start", 108, HandheldKey.Kind.SYSTEM)
    val SELECT = HandheldKey("select", "Select", 109, HandheldKey.Kind.SYSTEM)

    /** The guide button. On a handheld it is usually the vendor's own key, which is why it can be absent. */
    val HOME = HandheldKey("home", "Home", 110, HandheldKey.Kind.SYSTEM)

    /**
     * Every control mapped by default, in the order the settings list shows them.
     *
     * Sticks and the D-pad come first because they are the two rows whose editor is different from
     * dragging a single icon, and a user who has never opened this screen should meet those two
     * shapes before sixteen variations of "button".
     */
    val DEFAULTS: List<HandheldKey> = listOf(
        LEFT_STICK, RIGHT_STICK, DPAD,
        A, B, X, Y,
        L1, R1, L2, R2, L3, R3,
        START, SELECT, HOME,
    )

    fun byId(id: String): HandheldKey? = DEFAULTS.firstOrNull { it.id == id }

    /** The default key a pressed key code belongs to, if Prism ships one for it. */
    fun fromCode(code: Int): HandheldKey? =
        DEFAULTS.firstOrNull { it.code != 0 && it.code == code }

    /** Which way a D-pad key code points, or null for any other key. */
    fun dpadDirection(code: Int): HandheldKey.Direction? = when (code) {
        19 -> HandheldKey.Direction.UP
        20 -> HandheldKey.Direction.DOWN
        21 -> HandheldKey.Direction.LEFT
        22 -> HandheldKey.Direction.RIGHT
        else -> null
    }

    /** True for the four key codes the D-pad element answers to. */
    fun isDpadCode(code: Int): Boolean = dpadDirection(code) != null

    /**
     * The key for a button the user just pressed, whether or not Prism ships it.
     *
     * A BUTTON_1..16 code becomes "Button 5" rather than "Key 192": those sixteen are the generic
     * gamepad buttons Android defines precisely so a pad with an unusual layout has somewhere to
     * put its extra keys, and naming them that way matches what the console's own manual says.
     */
    fun fromPressedCode(code: Int): HandheldKey {
        fromCode(code)?.let { return it }
        val id = "button_" + code
        val label = when (code) {
            in 188..203 -> "Button " + (code - 187)
            3 -> "Home"
            82 -> "Menu"
            else -> "Key " + code
        }
        val kind = if (code == 3 || code == 82 || code == 108 || code == 109) {
            HandheldKey.Kind.SYSTEM
        } else {
            HandheldKey.Kind.BUTTON
        }
        return HandheldKey(id, label, code, kind)
    }
}
