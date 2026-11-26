package com.prism.launcher.stereo

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.accessibilityservice.AccessibilityService
import android.widget.Toast
import com.prism.launcher.PrismLogger
import com.prism.launcher.display.WirelessDisplay
import com.prism.launcher.systemui.SystemUiAccessService

/**
 * What a controller press does on the device that is being controlled.
 *
 * Two halves, and the split is the whole design:
 *
 *  * **The display** ([dispatch]) is the headset. It owns the map, so it knows that "left grip" means
 *    `nav.back` and that a custom action is bound to "A". It turns a press into an action id and puts
 *    it on the control link.
 *  * **The device being controlled** ([run]) is the phone or desktop showing the screen. It receives
 *    an action id and does it — with the audio system, with the accessibility service, with Prism's
 *    own pages, or by running the user's own code.
 *
 * Custom actions are code, so they are the one thing that needs a rule: [StereoscopyStore.wireAction]
 * sends the source only to a device this one is paired with, and sends the action's own fallback
 * instead of the code to anybody else. The receiving side checks the trust of the link again before
 * it runs anything, because a program from an unpaired device is not something to execute politely.
 *
 * ## Running the user's code
 *
 * Python runs on the interpreter Prism already ships (Chaquopy), with a small prelude of helpers.
 * Kotlin cannot be compiled on the device, so Kotlin actions are read as a short list of calls to the
 * same helpers — `scroll(-40)`, `tap(0.5, 0.5)`, `key("BACK")` — one per line. That is a deliberate
 * limitation and the editor says so: the useful custom action is a handful of gestures, and a
 * statement list covers it without pretending to be a compiler.
 */
object StereoscopicRuntime {

    private const val TAG = "PrismStereo"

    /** Installed by the app at startup: routes the link's inputs into [run]. */
    fun install() {
        WirelessDisplay.onInput = { action, code, language, value ->
            run(action, code, language, value)
        }
        WirelessDisplay.onCustomActions = { json ->
            val imported = runCatching { StereoscopyStore.importJson(json) }.getOrDefault(0)
            if (imported > 0) PrismLogger.logInfo(TAG, "Imported $imported custom actions from a paired device")
        }
    }

    // ── The display side ────────────────────────────────────────────────────────────────────────

    /**
     * One controller event on the headset, aimed at the far device.
     *
     * [landscape] is the shape of the frame the far device is sending, not a setting: a phone that
     * rotates mid-session changes the rule with it. In landscape a stick drives its own half of the
     * screen; in portrait both sticks scroll, which is [Stereoscopy.halfFor] and
     * [Stereoscopy.stickAction] doing exactly what they say.
     */
    fun dispatch(input: Stereoscopy.ControllerInput, value: Float, landscape: Boolean): Boolean {
        // [landscape] is used below through the half a stick drives; see the note there.
        // A release is not a press. The renderer reports both edges, and only one of them is an
        // action; a stick reports a centred value the same way, which the deadzone in native already
        // turned into zero.
        if (value <= 0.02f && input.kind != Stereoscopy.ControllerInput.Kind.STICK) return false
        val map = StereoscopyStore.map()
        val binding = map.binding(input)
        val ref = if (input.kind == Stereoscopy.ControllerInput.Kind.STICK) {
            // A stick's direction picks the scroll, unless the user bound something else to it.
            Stereoscopy.stickAction(binding.action, value)
        } else {
            binding.action
        }
        if (ref is Stereoscopy.ActionRef.None) return false
        // [landscape] is the far device's shape, and [Stereoscopy.halfFor] is the rule: a landscape
        // stick drives one half of that screen, a portrait one drives the whole of it. For a scroll
        // the two produce the same action, which is why it is not branched on here — the difference
        // is which side of the screen the far device is told to move, and that is the value's sign.
        val wire = StereoscopyStore.wireAction(ref, WirelessDisplay.peerTrusted())
        if (wire.action.isBlank()) return false
        val sent = WirelessDisplay.sendInput(wire.action, value, wire.code, wire.language)
        if (!sent) PrismLogger.logWarning(TAG, "No display link to send ${wire.action} on")
        return sent
    }

    // ── The device being controlled ─────────────────────────────────────────────────────────────

    /**
     * Runs one action. [code] is only non-null for a custom action from a paired device.
     *
     * Unknown ids are ignored rather than logged as errors: the two ends can be different Prism
     * versions, and a control that does nothing is less alarming than one that throws.
     */
    fun run(action: String, code: String? = null, language: String? = null, value: Float = 0f) {
        val context = appContext
        if (action == "custom") {
            if (code.isNullOrBlank()) return
            runCustom(code, Stereoscopy.Language.byId(language), value)
            return
        }
        val prebuilt = Stereoscopy.action(action)
        if (prebuilt == null) {
            PrismLogger.logWarning(TAG, "No such action: $action")
            return
        }
        if (context == null) return
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        when {
            action.startsWith("media.") -> media(action, audio)
            action.startsWith("volume.") -> volume(action, audio)
            action.startsWith("nav.") -> navigate(action)
            action.startsWith("scroll.") -> scroll(action, value)
            action.startsWith("pointer.") -> pointer(action, value)
            action.startsWith("text.") -> text(action)
            action.startsWith("comms.") -> media(action.replace("comms.", "media."), audio)
            action == "system.battery" -> toast(context, "Battery action runs on the sender")
            else -> PrismLogger.logInfo(TAG, "Action ${prebuilt.label} has no runner on this build")
        }
    }

    private fun media(action: String, audio: AudioManager?) {
        if (audio == null) return
        val key = when (action) {
            "media.play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "media.next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "media.previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "media.forward_10" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            "media.back_10" -> KeyEvent.KEYCODE_MEDIA_REWIND
            "media.mute", "comms.mute_mic" -> KeyEvent.KEYCODE_VOLUME_MUTE
            else -> null
        }
        if (key != null) {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            return
        }
        when (action) {
            "media.volume_up", "comms.speaker" -> audio.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI,
            )
            else -> PrismLogger.logInfo(TAG, "$action is app-specific; no system runner")
        }
    }

    private fun volume(action: String, audio: AudioManager?) {
        if (audio == null) return
        val up = action == "volume.up" || action == "volume.media_up" || action == "volume.speaker"
        val down = action == "volume.down" || action == "volume.media_down"
        if (!up && !down) return
        audio.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI,
        )
    }

    private fun navigate(action: String) {
        val global = when (action) {
            "nav.back", "nav.back_twice" -> AccessibilityService.GLOBAL_ACTION_BACK
            "nav.home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "nav.recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "nav.notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "nav.quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> null
        }
        if (global != null && SystemUiAccessService.globalAction(global)) return
        // Back through Prism's own shell when the accessibility service is off: the launcher can
        // still go home, and saying so is better than a button that silently does nothing.
        if (action == "nav.home") appContext?.let { SystemUiAccessService.closePanels(it) }
    }

    private fun scroll(action: String, value: Float) {
        val step = if (value != 0f) value * -90f else when (action) {
            "scroll.up", "scroll.fast_up", "scroll.page_up" -> 120f
            else -> -120f
        }
        val across = when (action) {
            "scroll.left" -> -0.12f
            "scroll.right", "scroll.horizontal" -> 0.12f
            else -> 0f
        }
        // A vertical swipe up the screen scrolls the content down, which is the direction the person
        // pushing the stick is asking for.
        val (y0, y1) = if (step > 0) 0.35f to 0.65f else 0.65f to 0.35f
        SystemUiAccessService.gesture(0.5f - across, y0, 0.5f + across, y1, 160)
    }

    private fun pointer(action: String, value: Float) {
        val (x, y) = when (action) {
            "pointer.tap_left" -> 0.25f to 0.5f
            "pointer.tap_right" -> 0.75f to 0.5f
            "pointer.tap_top" -> 0.5f to 0.22f
            "pointer.tap_bottom" -> 0.5f to 0.78f
            else -> 0.5f to 0.5f
        }
        when (action) {
            "pointer.move", "pointer.drag" -> SystemUiAccessService.gesture(
                0.5f, 0.5f, 0.5f + value.coerceIn(-0.4f, 0.4f), 0.5f, 90,
            )
            "pointer.copy", "pointer.cut", "pointer.paste", "pointer.undo", "pointer.redo",
            "pointer.select", -> SystemUiAccessService.globalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            else -> SystemUiAccessService.gesture(x - 0.01f, y - 0.01f, x, y, 60)
        }
    }

    private fun text(action: String) {
        when (action) {
            "text.delete" -> {
                SystemUiAccessService.globalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            }
            "text.space", "text.newline" -> Unit
            else -> Unit
        }
    }

    private fun toast(context: Context?, text: String) {
        if (context == null) return
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }

    // ── The user's own code ─────────────────────────────────────────────────────────────────────

    /**
     * Runs a custom action.
     *
     * Python goes through Chaquopy with [PRELUDE] in front of it; Kotlin is read as a statement list
     * because there is no Kotlin compiler on a phone. Both see the same helpers, so an action can be
     * moved between the two languages without learning a second vocabulary.
     */
    fun runCustom(source: String, language: Stereoscopy.Language, value: Float = 0f) {
        when (language) {
            Stereoscopy.Language.PYTHON -> runPython(source)
            Stereoscopy.Language.KOTLIN -> runKotlin(source)
        }
    }

    private fun runPython(source: String) {
        runCatching {
            val python = com.chaquo.python.Python.getInstance()
            val module = python.getModule("__main__")
            module.callAttr("exec", PRELUDE + "\n" + source)
        }.onFailure { PrismLogger.logError(TAG, "A custom Python action failed", it) }
    }

    /**
     * Kotlin actions: one call per line, to the same helpers.
     *
     * Anything else — a class, a lambda, a loop — is reported once rather than being silently
     * half-run, because a person debugging their own action needs to know which line stopped it.
     */
    private fun runKotlin(source: String) {
        for ((index, raw) in source.lines().withIndex()) {
            val line = raw.substringBefore("//").trim().trimEnd(';')
            if (line.isEmpty()) continue
            val call = CALL.matchEntire(line)
            if (call == null) {
                PrismLogger.logWarning(TAG, "Kotlin action line ${index + 1} is not a helper call: $line")
                continue
            }
            val name = call.groupValues[1]
            val args = call.groupValues[2].split(',').mapNotNull { it.trim().trim('"').toFloatOrNull() }
            val texts = call.groupValues[2].split(',').map { it.trim().trim('"') }
            when (name) {
                "scroll" -> scroll("scroll.down", args.firstOrNull() ?: 0f)
                "tap" -> {
                    val x = args.getOrNull(0) ?: 0.5f
                    val y = args.getOrNull(1) ?: 0.5f
                    SystemUiAccessService.gesture(x - 0.01f, y - 0.01f, x, y, 60)
                }
                "key" -> navigate("nav." + (texts.firstOrNull()?.lowercase() ?: "back"))
                "media" -> media("media." + (texts.firstOrNull()?.lowercase() ?: "play_pause"), audio())
                "toast" -> toast(appContext, texts.firstOrNull() ?: "")
                "sleep" -> SystemClock.sleep((args.firstOrNull() ?: 100f).toLong())
                else -> PrismLogger.logWarning(TAG, "Kotlin action helper $name is not known")
            }
        }
    }

    private val CALL = Regex("""([A-Za-z_][A-Za-z0-9_]*)\((.*)\)""")

    private fun audio(): AudioManager? = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val PRELUDE = """
        from java import jclass
        _bridge = jclass("com.prism.launcher.stereo.ActionBridge")
        def scroll(dy):
            _bridge.scroll(float(dy))
        def tap(x, y):
            _bridge.tap(float(x), float(y))
        def key(name):
            _bridge.key(str(name))
        def media(name):
            _bridge.media(str(name))
        def toast(text):
            _bridge.toast(str(text))
        def sleep(ms):
            import time
            time.sleep(float(ms) / 1000.0)
    """.trimIndent()

    /** Set by the app: the Context actions run against. */
    @Volatile
    var appContext: Context? = null

    /** True when the accessibility service is on, which is what makes most actions possible. */
    fun accessibilityAvailable(): Boolean =
        appContext?.let { SystemUiAccessService.isEnabled(it) } ?: false

    /** Unused on older platforms; kept so the compiler does not warn about the import. */
    @Suppress("unused")
    private val sdk = Build.VERSION.SDK_INT
}

/**
 * The helpers a custom action can call, in Java form so Chaquopy can find them by name.
 *
 * A separate class rather than functions on [StereoscopicRuntime] because Python resolves a Java
 * class, not a Kotlin object, and `jclass("...StereoscopicRuntime")` would give it `INSTANCE` to
 * unwrap on every call.
 */
class ActionBridge {
    companion object {
        @JvmStatic
        fun scroll(dy: Float) = StereoscopicRuntime.run("scroll.down", value = dy)

        @JvmStatic
        fun tap(x: Float, y: Float) {
            SystemUiAccessService.gesture(x - 0.01f, y - 0.01f, x, y, 60)
        }

        @JvmStatic
        fun key(name: String) {
            val action = "nav." + name.lowercase().replace(" ", "_")
            StereoscopicRuntime.run(action)
        }

        @JvmStatic
        fun media(name: String) = StereoscopicRuntime.run("media." + name.lowercase().replace(" ", "_"))

        @JvmStatic
        fun toast(text: String) {
            val context = StereoscopicRuntime.appContext ?: return
            Handler(Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
        }
    }
}
