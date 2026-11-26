package com.prism.launcher.stereo

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.PrismSettings

/**
 * Where the stereoscopic map and the user's custom actions live.
 *
 * Both are settings, not session state: the map is the same map on every display, and a custom
 * action is the same function whether it is being edited, sent to a trusted device, or listed in the
 * picker. Keeping them in `PrismSettings` also means the desktop and the headset read the same file
 * as the phone, which is what makes one mapping screen enough.
 */
object StereoscopyStore {

    /** The saved map, completed with defaults for any input a stored map never mentioned. */
    fun map(): Stereoscopy.ControllerMap = Stereoscopy.ControllerMap.parse(PrismSettings.getControllerMap())

    fun save(map: Stereoscopy.ControllerMap) = PrismSettings.setControllerMap(map.toWire())

    fun reset() = PrismSettings.setControllerMap(Stereoscopy.ControllerMap.defaults().toWire())

    fun actions(): List<Stereoscopy.CustomAction> {
        val raw = PrismSettings.getCustomActions()
        if (raw.isBlank()) return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Stereoscopy.CustomAction>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            Stereoscopy.CustomAction.parse(item)?.let { out += it }
        }
        return out
    }

    fun action(id: String): Stereoscopy.CustomAction? = actions().firstOrNull { it.id == id }

    fun save(actions: List<Stereoscopy.CustomAction>) {
        val array = JSONArray()
        for (action in actions) array.put(action.toJson())
        PrismSettings.setCustomActions(array.toString())
    }

    /** Adds or replaces one action, returning the list as saved. */
    fun upsert(action: Stereoscopy.CustomAction): List<Stereoscopy.CustomAction> {
        val current = actions().toMutableList()
        val at = current.indexOfFirst { it.id == action.id }
        if (at >= 0) current[at] = action else current += action
        save(current)
        return current
    }

    fun remove(id: String): List<Stereoscopy.CustomAction> {
        val current = actions().filterNot { it.id == id }
        save(current)
        return current
    }

    /**
     * What an input bound to [ref] should put on the wire.
     *
     * The trust rule lives here rather than in the VR app because it is a rule about the SESSION, not
     * about the headset: a custom action's code is shared only with a device that is already paired.
     * Downgrading to the action's own fallback keeps the button doing something sensible instead of
     * silently doing nothing, which is what an untrusted device would otherwise get.
     */
    fun wireAction(ref: Stereoscopy.ActionRef, trusted: Boolean): WireAction = when (ref) {
        is Stereoscopy.ActionRef.None -> WireAction("", null, null)
        is Stereoscopy.ActionRef.Prebuilt -> WireAction(ref.id, null, null)
        is Stereoscopy.ActionRef.Custom -> {
            val custom = action(ref.id)
            if (!trusted || custom == null) {
                WireAction(custom?.fallback ?: "pointer.tap_centre", null, null)
            } else {
                WireAction("custom", custom.source, custom.language.id)
            }
        }
    }

    /** The action id, the code when it is a custom one, and the language to run it in. */
    data class WireAction(val action: String, val code: String?, val language: String?)

    /** Every custom action as one JSON array, for a device that has just been paired. */
    fun exportJson(): String = PrismSettings.getCustomActions()

    fun importJson(raw: String): Int {
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return 0
        val incoming = ArrayList<Stereoscopy.CustomAction>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            Stereoscopy.CustomAction.parse(item)?.let { incoming += it }
        }
        if (incoming.isEmpty()) return 0
        // Incoming definitions replace a local one with the same id and leave the rest alone: two
        // devices that each wrote an action keep both.
        val merged = actions().toMutableList()
        for (action in incoming) {
            val at = merged.indexOfFirst { it.id == action.id }
            if (at >= 0) merged[at] = action else merged += action
        }
        save(merged)
        return incoming.size
    }
}
