package com.prism.launcher.stereo

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject

/**
 * Stereoscopic wireless display: what the headset's controls mean on the other device.
 *
 * ## The mode
 *
 * A wireless display has three modes, and this file is the third one's vocabulary. MIMIC streams a
 * screen as it is, EXTEND streams the page after it, and STEREOSCOPIC streams the same screen but
 * presents it in the headset as something to be inside: full screen, both eyes, with the controls
 * aimed at the device it came from. The screen is 2D, so "stereoscopic" is not two rendered eyes of
 * a 3D scene from the far device — it is that device's screen placed at a distance in front of the
 * user with the correct parallax for that distance, which is what makes text and video sit still in
 * space instead of sliding with the head.
 *
 * ## The controls
 *
 * Every input on a headset controller is a [ControllerInput]. Every input maps to one thing: a
 * [PrebuiltAction] from the catalogue below, or a [CustomAction] written by the user in Kotlin or
 * Python. The map travels with the session, not with the app the other device is running, so the
 * same stick that scrolls a browser scrolls a terminal.
 *
 * ## The landscape rule
 *
 * The user's stated rule, and it is the whole of the two-stick behaviour: when the far device is in
 * LANDSCAPE, its screen has a left half and a right half, and the left stick drives the left half
 * while the right stick drives the right half — like two analog sticks on a gamepad that happens to
 * be someone else's screen. When it is PORTRAIT there is no left or right to do anything with, so
 * both sticks scroll. [halfFor] is that rule in one function, so it can be tested without a headset.
 */
object Stereoscopy {

    // ── Inputs ──────────────────────────────────────────────────────────────────────────────────

    /**
     * Every control the headset offers the mapping screen.
     *
     * [MENU] and [META] are listed because the user asked for them, and both are handled honestly:
     * the system button is not deliverable to applications on Horizon OS, so a binding on it is
     * kept and explained rather than promised. [GRIP_LEFT]/[GRIP_RIGHT] are the side triggers,
     * [TRIGGER_LEFT]/[TRIGGER_RIGHT] the main ones.
     */
    enum class ControllerInput(val id: String, val label: String, val kind: Kind) {
        STICK_LEFT("stick_left", "Left joystick", Kind.STICK),
        STICK_RIGHT("stick_right", "Right joystick", Kind.STICK),
        TRIGGER_LEFT("trigger_left", "Left trigger", Kind.BUTTON),
        TRIGGER_RIGHT("trigger_right", "Right trigger", Kind.BUTTON),
        GRIP_LEFT("grip_left", "Left grip", Kind.BUTTON),
        GRIP_RIGHT("grip_right", "Right grip", Kind.BUTTON),
        A("a", "A", Kind.BUTTON),
        B("b", "B", Kind.BUTTON),
        X("x", "X", Kind.BUTTON),
        Y("y", "Y", Kind.BUTTON),
        MENU("menu", "Menu", Kind.SYSTEM),
        META("meta", "Meta", Kind.SYSTEM);

        enum class Kind { STICK, BUTTON, SYSTEM }

        companion object {
            fun byId(id: String): ControllerInput? = entries.firstOrNull { it.id == id }
        }
    }

    // ── The catalogue ───────────────────────────────────────────────────────────────────────────

    /**
     * One prebuilt action.
     *
     * [id] is what is stored and what travels on the wire, so it never changes even when the label
     * is reworded. [repeatable] says whether holding the input should repeat it, which is what makes
     * a trigger a natural "keep scrolling" and a button a single tap.
     */
    data class PrebuiltAction(
        val id: String,
        val label: String,
        val group: String,
        val repeatable: Boolean = false,
        /** True when the action needs a coordinate from the stick, not just a press. */
        val analogue: Boolean = false,
    )

    const val G_NAV = "Navigation"
    const val G_SCROLL = "Scrolling"
    const val G_MEDIA = "Media"
    const val G_VOLUME = "Volume and display"
    const val G_POINTER = "Pointer and touch"
    const val G_TEXT = "Text"
    const val G_VIEW = "Zoom and view"
    const val G_APPS = "Apps and system"
    const val G_PRISM = "Prism"
    const val G_COMMS = "Calls and messages"
    const val G_POWER = "Power"
    const val G_GAME = "Games"

    private fun a(id: String, label: String, group: String, repeatable: Boolean = false, analogue: Boolean = false) =
        PrebuiltAction(id, label, group, repeatable, analogue)

    /**
     * The catalogue: 138 actions, all prebuilt, all reachable from the mapping screen.
     *
     * They are grouped by what a person is trying to do rather than by which Android API ends up
     * running them, because the person is choosing "Back", not "KEYCODE_BACK".
     */
    val ACTIONS: List<PrebuiltAction> = listOf(
        // Navigation
        a("nav.back", "Back", G_NAV, repeatable = true),
        a("nav.home", "Home", G_NAV),
        a("nav.recents", "Recent apps", G_NAV),
        a("nav.notifications", "Notifications", G_NAV),
        a("nav.quick_settings", "Quick settings", G_NAV),
        a("nav.back_twice", "Back twice", G_NAV),
        a("nav.dismiss", "Dismiss the keyboard", G_NAV),
        a("nav.up", "Move up one item", G_NAV, repeatable = true),
        a("nav.down", "Move down one item", G_NAV, repeatable = true),
        a("nav.left", "Move left one item", G_NAV, repeatable = true),
        a("nav.right", "Move right one item", G_NAV, repeatable = true),
        a("nav.tab_next", "Next field", G_NAV, repeatable = true),
        a("nav.tab_previous", "Previous field", G_NAV, repeatable = true),
        a("nav.enter", "Enter", G_NAV),
        a("nav.escape", "Escape", G_NAV),
        a("nav.page_up", "Page up", G_NAV, repeatable = true),
        a("nav.page_down", "Page down", G_NAV, repeatable = true),
        a("nav.top", "Jump to the top", G_NAV),
        a("nav.bottom", "Jump to the bottom", G_NAV),
        a("nav.next_app", "Next app", G_NAV),
        a("nav.previous_app", "Previous app", G_NAV),
        a("nav.split_screen", "Split screen", G_NAV),
        a("nav.rotate", "Rotate the screen", G_NAV),
        a("nav.screenshot", "Take a screenshot", G_NAV),
        a("nav.screen_record", "Record the screen", G_NAV),
        a("nav.speak_screen", "Read the screen aloud", G_NAV),

        // Scrolling
        a("scroll.up", "Scroll up", G_SCROLL, repeatable = true, analogue = true),
        a("scroll.down", "Scroll down", G_SCROLL, repeatable = true, analogue = true),
        a("scroll.left", "Scroll left", G_SCROLL, repeatable = true, analogue = true),
        a("scroll.right", "Scroll right", G_SCROLL, repeatable = true, analogue = true),
        a("scroll.page_up", "Scroll a page up", G_SCROLL, repeatable = true),
        a("scroll.page_down", "Scroll a page down", G_SCROLL, repeatable = true),
        a("scroll.fast_up", "Scroll up fast", G_SCROLL, repeatable = true),
        a("scroll.fast_down", "Scroll down fast", G_SCROLL, repeatable = true),
        a("scroll.stop", "Stop scrolling", G_SCROLL),
        a("scroll.top", "Scroll to the top", G_SCROLL),
        a("scroll.bottom", "Scroll to the bottom", G_SCROLL),
        a("scroll.horizontal", "Scroll sideways", G_SCROLL, repeatable = true, analogue = true),

        // Media
        a("media.play_pause", "Play or pause", G_MEDIA),
        a("media.next", "Next track", G_MEDIA),
        a("media.previous", "Previous track", G_MEDIA),
        a("media.forward_10", "Forward 10 seconds", G_MEDIA, repeatable = true),
        a("media.back_10", "Back 10 seconds", G_MEDIA, repeatable = true),
        a("media.mute", "Mute", G_MEDIA),
        a("media.fullscreen", "Toggle fullscreen video", G_MEDIA),
        a("media.subtitles", "Toggle subtitles", G_MEDIA),
        a("media.speed_up", "Play faster", G_MEDIA),
        a("media.speed_down", "Play slower", G_MEDIA),
        a("media.chapter_next", "Next chapter", G_MEDIA),
        a("media.chapter_previous", "Previous chapter", G_MEDIA),
        a("media.caption_larger", "Bigger captions", G_MEDIA),
        a("media.caption_smaller", "Smaller captions", G_MEDIA),

        // Volume and display
        a("volume.up", "Volume up", G_VOLUME, repeatable = true),
        a("volume.down", "Volume down", G_VOLUME, repeatable = true),
        a("volume.media_up", "Media volume up", G_VOLUME, repeatable = true),
        a("volume.media_down", "Media volume down", G_VOLUME, repeatable = true),
        a("brightness.up", "Brighter", G_VOLUME, repeatable = true),
        a("brightness.down", "Dimmer", G_VOLUME, repeatable = true),
        a("display.auto_brightness", "Toggle auto brightness", G_VOLUME),
        a("display.night_mode", "Toggle night mode", G_VOLUME),
        a("display.keep_awake", "Keep the screen awake", G_VOLUME),
        a("display.lock_orientation", "Lock the orientation", G_VOLUME),

        // Pointer and touch
        a("pointer.tap_centre", "Tap the centre", G_POINTER),
        a("pointer.tap_left", "Tap the left side", G_POINTER),
        a("pointer.tap_right", "Tap the right side", G_POINTER),
        a("pointer.tap_top", "Tap the top", G_POINTER),
        a("pointer.tap_bottom", "Tap the bottom", G_POINTER),
        a("pointer.long_press_centre", "Long press the centre", G_POINTER),
        a("pointer.double_tap_centre", "Double tap the centre", G_POINTER),
        a("pointer.tap_cursor", "Tap where the cursor is", G_POINTER),
        a("pointer.click", "Click", G_POINTER),
        a("pointer.right_click", "Right click", G_POINTER),
        a("pointer.middle_click", "Middle click", G_POINTER),
        a("pointer.move", "Move the pointer", G_POINTER, repeatable = true, analogue = true),
        a("pointer.drag", "Drag the selected thing", G_POINTER, repeatable = true, analogue = true),
        a("pointer.select", "Select", G_POINTER),
        a("pointer.copy", "Copy", G_POINTER),
        a("pointer.cut", "Cut", G_POINTER),
        a("pointer.paste", "Paste", G_POINTER),
        a("pointer.undo", "Undo", G_POINTER),
        a("pointer.redo", "Redo", G_POINTER),

        // Text
        a("text.type", "Type text", G_TEXT),
        a("text.space", "Space", G_TEXT, repeatable = true),
        a("text.delete", "Delete a character", G_TEXT, repeatable = true),
        a("text.delete_word", "Delete a word", G_TEXT, repeatable = true),
        a("text.newline", "New line", G_TEXT),
        a("text.select_all", "Select all", G_TEXT),
        a("text.send", "Send the message", G_TEXT),
        a("text.voice", "Dictate instead", G_TEXT),
        a("text.emoji", "Emoji picker", G_TEXT),
        a("text.clipboard", "Clipboard history", G_TEXT),

        // Zoom and view
        a("view.zoom_in", "Zoom in", G_VIEW, repeatable = true),
        a("view.zoom_out", "Zoom out", G_VIEW, repeatable = true),
        a("view.zoom_reset", "Reset zoom", G_VIEW),
        a("view.fit_width", "Fit to width", G_VIEW),
        a("view.follow_cursor", "Follow the cursor", G_VIEW),
        a("view.freeze", "Freeze the picture", G_VIEW),
        a("view.frame", "Send one frame", G_VIEW),
        a("view.dim", "Dim the screen", G_VIEW),

        // Apps and system
        a("app.switch", "Switch apps", G_APPS),
        a("app.close", "Close the app", G_APPS),
        a("app.force_stop", "Force stop the app", G_APPS),
        a("app.info", "App info", G_APPS),
        a("app.open_settings", "Open settings", G_APPS),
        a("app.search", "Search", G_APPS),
        a("app.assistant", "Assistant", G_APPS),
        a("system.date_time", "Date and time", G_APPS),
        a("system.battery", "Battery", G_APPS),
        a("system.storage", "Storage", G_APPS),

        // Prism
        a("prism.home", "Prism home", G_PRISM),
        a("prism.page_next", "Next Prism page", G_PRISM),
        a("prism.page_previous", "Previous Prism page", G_PRISM),
        a("prism.page_picker", "Page picker", G_PRISM),
        a("prism.aether", "Talk to Aether", G_PRISM),
        a("prism.sam", "Talk to Sam", G_PRISM),
        a("prism.journal", "Journal", G_PRISM),
        a("prism.snapshots", "Time Machine", G_PRISM),
        a("prism.lock", "Lock Prism", G_PRISM),
        a("prism.offload", "Offload a page", G_PRISM),

        // Calls and messages
        a("comms.answer", "Answer a call", G_COMMS),
        a("comms.decline", "Decline a call", G_COMMS),
        a("comms.hang_up", "Hang up", G_COMMS),
        a("comms.mute_mic", "Mute the microphone", G_COMMS),
        a("comms.camera", "Toggle the camera", G_COMMS),
        a("comms.speaker", "Toggle the speaker", G_COMMS),

        // Power
        a("power.sleep", "Sleep the screen", G_POWER),
        a("power.wake", "Wake the screen", G_POWER),
        a("power.lock", "Lock the device", G_POWER),
        a("power.restart", "Restart", G_POWER),
        a("power.shutdown", "Power off", G_POWER),

        // Games
        a("game.a", "Game: A button", G_GAME, repeatable = true),
        a("game.b", "Game: B button", G_GAME, repeatable = true),
        a("game.x", "Game: X button", G_GAME, repeatable = true),
        a("game.y", "Game: Y button", G_GAME, repeatable = true),
        a("game.pause", "Game: pause", G_GAME),
        a("game.menu", "Game: menu", G_GAME),
    )

    /** The action for an id, or null when a stored map names something this build removed. */
    fun action(id: String): PrebuiltAction? = ACTIONS.firstOrNull { it.id == id }

    /** Grouped for the picker, in catalogue order. */
    fun grouped(): List<Pair<String, List<PrebuiltAction>>> =
        ACTIONS.groupBy { it.group }.toList().sortedBy { (_, v) -> ACTIONS.indexOf(v.first()) }

    /** The default when nothing has been chosen: a stick scrolls, a trigger clicks. */
    fun defaultBinding(input: ControllerInput): ActionRef = when (input) {
        ControllerInput.STICK_LEFT -> ActionRef.Prebuilt("scroll.down")
        ControllerInput.STICK_RIGHT -> ActionRef.Prebuilt("scroll.down")
        ControllerInput.TRIGGER_LEFT -> ActionRef.Prebuilt("pointer.click")
        ControllerInput.TRIGGER_RIGHT -> ActionRef.Prebuilt("pointer.tap_centre")
        ControllerInput.GRIP_LEFT -> ActionRef.Prebuilt("nav.back")
        ControllerInput.GRIP_RIGHT -> ActionRef.Prebuilt("nav.home")
        ControllerInput.A -> ActionRef.Prebuilt("pointer.tap_right")
        ControllerInput.B -> ActionRef.Prebuilt("nav.back")
        ControllerInput.X -> ActionRef.Prebuilt("pointer.tap_left")
        ControllerInput.Y -> ActionRef.Prebuilt("nav.recents")
        ControllerInput.MENU -> ActionRef.Prebuilt("media.play_pause")
        ControllerInput.META -> ActionRef.None
    }

    // ── The map ─────────────────────────────────────────────────────────────────────────────────

    sealed class ActionRef {
        data object None : ActionRef()
        data class Prebuilt(val id: String) : ActionRef()
        data class Custom(val id: String) : ActionRef()

        fun serialize(): String = when (this) {
            is None -> ""
            is Prebuilt -> "prebuilt:$id"
            is Custom -> "custom:$id"
        }

        companion object {
            fun parse(raw: String?): ActionRef {
                val text = raw?.trim().orEmpty()
                return when {
                    text.isEmpty() -> None
                    text.startsWith("prebuilt:") -> Prebuilt(text.removePrefix("prebuilt:"))
                    text.startsWith("custom:") -> Custom(text.removePrefix("custom:"))
                    else -> None
                }
            }
        }
    }

    /**
     * One input's binding: what it does, and — for a stick — what a small push versus a full push
     * means. `deadzone` is per binding because a joystick bound to "scroll a little" wants a bigger
     * one than a joystick bound to "move the pointer".
     */
    data class Binding(
        val input: ControllerInput,
        val action: ActionRef,
        val deadzone: Float = 0.18f,
        val repeatPerSecond: Float = 12f,
    )

    /**
     * The whole map, in one object so it can be stored and sent as one.
     *
     * Named ControllerMap rather than Map: a nested `Map` shadows `kotlin.collections.Map` for every
     * line in this object, which is a trap that costs a compile cycle every time.
     */
    data class ControllerMap(val bindings: kotlin.collections.Map<ControllerInput, Binding>) {

        fun binding(input: ControllerInput): Binding =
            bindings[input] ?: Binding(input, defaultBinding(input))

        fun with(input: ControllerInput, action: ActionRef): ControllerMap =
            ControllerMap(bindings + (input to binding(input).copy(action = action)))

        fun with(binding: Binding): ControllerMap = ControllerMap(bindings + (binding.input to binding))

        fun toJson(): JSONObject = JSONObject().apply {
            put("version", VERSION)
            val items = JSONArray()
            for (binding in bindings.values) {
                items.put(JSONObject().apply {
                    put("input", binding.input.id)
                    put("action", binding.action.serialize())
                    put("deadzone", binding.deadzone.toDouble())
                    put("repeat", binding.repeatPerSecond.toDouble())
                })
            }
            put("bindings", items)
        }

        fun toWire(): String = toJson().toString()

        companion object {
            const val VERSION = 1

            fun defaults(): ControllerMap =
                ControllerMap(ControllerInput.entries.associateWith { Binding(it, defaultBinding(it)) })

            fun parse(raw: String?): ControllerMap {
                if (raw.isNullOrBlank()) return defaults()
                val json = runCatching { JSONObject(raw) }.getOrNull() ?: return defaults()
                val items = json.optJSONArray("bindings") ?: return defaults()
                val map = LinkedHashMap<ControllerInput, Binding>()
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    val input = ControllerInput.byId(item.optString("input")) ?: continue
                    map[input] = Binding(
                        input = input,
                        action = ActionRef.parse(item.optString("action")),
                        deadzone = item.optDouble("deadzone", 0.18).toFloat().coerceIn(0.02f, 0.6f),
                        repeatPerSecond = item.optDouble("repeat", 12.0).toFloat().coerceIn(1f, 60f),
                    )
                }
                // An input the stored map never mentions still has to do something.
                val complete = LinkedHashMap<ControllerInput, Binding>()
                for (input in ControllerInput.entries) complete[input] = map[input] ?: Binding(input, defaultBinding(input))
                return ControllerMap(complete)
            }
        }
    }

    // ── Custom actions ──────────────────────────────────────────────────────────────────────────

    enum class Language(val id: String, val label: String, val extension: String) {
        PYTHON("python", "Python", "py"),
        KOTLIN("kotlin", "Kotlin", "kt");

        companion object {
            fun byId(id: String?): Language = entries.firstOrNull { it.id == id } ?: PYTHON
        }
    }

    /**
     * A function the user wrote.
     *
     * It is sent to the device being controlled when an input bound to it fires — and only to a
     * TRUSTED device. That is the whole point of [fallback]: an untrusted device is not going to run
     * somebody's code, so the input still does something sensible (a prebuilt action) instead of
     * nothing at all.
     */
    data class CustomAction(
        val id: String,
        val name: String,
        val language: Language,
        val source: String,
        val fallback: String = "pointer.tap_centre",
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("name", name)
            put("language", language.id)
            put("source", source)
            put("fallback", fallback)
        }

        companion object {
            fun parse(json: JSONObject): CustomAction? {
                val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
                return CustomAction(
                    id = id,
                    name = json.optString("name").ifBlank { id },
                    language = Language.byId(json.optString("language")),
                    source = json.optString("source"),
                    fallback = json.optString("fallback").ifBlank { "pointer.tap_centre" },
                )
            }
        }
    }

    /** A new custom action, empty but valid. */
    fun newCustomAction(id: String, name: String, language: Language): CustomAction = CustomAction(
        id = id,
        name = name,
        language = language,
        source = if (language == Language.PYTHON) {
            "# Runs on the device being controlled, with Prism's own helpers.\n" +
                "# scroll(-40) scrolls up, tap(0.5, 0.5) taps the middle of the screen.\n" +
                "scroll(-40)\n"
        } else {
            "// Runs on the device being controlled, with Prism's own helpers.\n" +
                "// scroll(-40) scrolls up, tap(0.5, 0.5) taps the middle of the screen.\n" +
                "scroll(-40)\n"
        },
    )

    // ── The landscape rule ─────────────────────────────────────────────────────────────────────

    /** Which half of the far device's screen a stick drives. */
    enum class Half { LEFT, RIGHT, WHOLE }

    /**
     * The rule, in one place: landscape splits the screen between the sticks, portrait does not.
     *
     * [landscape] comes from the frame the far device sent (width > height), not from a setting on
     * either end, because a phone can rotate mid-session and the rule has to follow it.
     */
    fun halfFor(input: ControllerInput, landscape: Boolean): Half = when {
        !landscape -> Half.WHOLE
        input == ControllerInput.STICK_LEFT -> Half.LEFT
        input == ControllerInput.STICK_RIGHT -> Half.RIGHT
        else -> Half.WHOLE
    }

    /**
     * What a stick push does once the half is known.
     *
     * In landscape the stick scrolls its own half (the two halves move independently, which is what
     * reading two columns of a wide screen feels like); in portrait there is one column and both
     * sticks do the same thing. A stick whose bound action is not the default scroll keeps it: the
     * user's map wins over the rule.
     */
    fun stickAction(action: ActionRef, dy: Float): ActionRef {
        if (action !is ActionRef.Prebuilt) return action
        if (action.id.startsWith("scroll.")) {
            return ActionRef.Prebuilt(if (dy > 0f) "scroll.down" else "scroll.up")
        }
        return action
    }
}
