package com.prism.launcher.handheld

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.PrismSettings

/** A place on the screen, as a fraction of its width and height. */
data class Spot(val x: Float, val y: Float) {

    /** Rounded to, and clamped in, the screen: a mapping dragged past the edge still lands somewhere. */
    fun clamped(): Spot = Spot(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))

    fun describe(): String =
        (x * 100).toInt().coerceIn(0, 100).toString() + "% across, " +
            (y * 100).toInt().coerceIn(0, 100).toString() + "% down"
}

/**
 * Where a control acts on the screen.
 *
 * FOUR SHAPES, because the four kinds of control are not the same question. A button is a point. A
 * stick is a point plus an area, because dragging further is how a game reads "harder". The D-pad is
 * four points, one per direction, because that is what the hardware has. And "not mapped" is a real
 * state: a key nobody has placed should do nothing rather than tap the middle of the screen.
 */
sealed interface HandheldTarget {

    /** One line for the settings row. */
    val summary: String

    object Unmapped : HandheldTarget {
        override val summary: String = "Not mapped"
    }

    /** A single tap. */
    data class Tap(val x: Float, val y: Float) : HandheldTarget {
        val spot: Spot get() = Spot(x, y).clamped()
        override val summary: String get() = "Taps at " + spot.describe()
    }

    /**
     * A stick: a centre and a radius, both fractions of the screen.
     *
     * The radius is the part the pinch changes, and it means the same thing to both consumers: the
     * area a swipe may travel through when the mapping injects touches, and the dead zone the pad
     * reports when it is presented as a controller.
     */
    data class Stick(val x: Float, val y: Float, val radius: Float) : HandheldTarget {
        val spot: Spot get() = Spot(x, y).clamped()
        val clampedRadius: Float get() = radius.coerceIn(0.04f, 0.6f)
        override val summary: String
            get() = "Stick, " + (clampedRadius * 200).toInt().toString() + "% across at " + spot.describe()
    }

    /** The D-pad: up to four points. A direction with no point simply does nothing. */
    data class Dpad(
        val up: Spot? = null,
        val down: Spot? = null,
        val left: Spot? = null,
        val right: Spot? = null,
    ) : HandheldTarget {
        val count: Int
            get() = listOfNotNull(up, down, left, right).size

        fun spot(direction: HandheldKey.Direction): Spot? = when (direction) {
            HandheldKey.Direction.UP -> up
            HandheldKey.Direction.DOWN -> down
            HandheldKey.Direction.LEFT -> left
            HandheldKey.Direction.RIGHT -> right
        }

        fun with(direction: HandheldKey.Direction, spot: Spot?): Dpad = when (direction) {
            HandheldKey.Direction.UP -> copy(up = spot)
            HandheldKey.Direction.DOWN -> copy(down = spot)
            HandheldKey.Direction.LEFT -> copy(left = spot)
            HandheldKey.Direction.RIGHT -> copy(right = spot)
        }

        override val summary: String
            get() = when (count) {
                0 -> "No directions placed"
                4 -> "Four directions placed"
                else -> count.toString() + " of 4 directions placed"
            }
    }
}

/** One row of the mapping list: a control, and where it acts. */
data class HandheldBinding(val key: HandheldKey, val target: HandheldTarget)

/**
 * The saved key map.
 *
 * ## The shape on disk
 *
 * One JSON array of keys, each carrying its own id, label, code and kind beside its target. That
 * looks redundant next to an id-only format, and it is what makes a button Prism has never seen
 * round-trip: the row that was added by pressing it has no default to look its label up in, so the
 * label has to travel with it. A key Prism does ship re-reads its own label from [HandheldKeys], so
 * a renamed button in a later build renames the row without anybody's map being rewritten.
 *
 * ## Defaults are the first map, not a fallback per row
 *
 * An empty store loads as the default map, and the default map covers every control a known console
 * has. Rows are only ever added or removed by the user after that, which means "I deleted the home
 * button" stays deleted. Merging defaults on every load would quietly bring it back.
 */
object HandheldMap {

    private const val VERSION = 1

    private fun defaults(): List<HandheldBinding> = listOf(
        HandheldBinding(HandheldKeys.LEFT_STICK, HandheldTarget.Stick(0.18f, 0.72f, 0.12f)),
        HandheldBinding(HandheldKeys.RIGHT_STICK, HandheldTarget.Stick(0.82f, 0.72f, 0.12f)),
        HandheldBinding(
            HandheldKeys.DPAD,
            HandheldTarget.Dpad(
                up = Spot(0.18f, 0.52f),
                down = Spot(0.18f, 0.66f),
                left = Spot(0.10f, 0.59f),
                right = Spot(0.26f, 0.59f),
            ),
        ),
        HandheldBinding(HandheldKeys.A, HandheldTarget.Tap(0.86f, 0.84f)),
        HandheldBinding(HandheldKeys.B, HandheldTarget.Tap(0.94f, 0.76f)),
        HandheldBinding(HandheldKeys.X, HandheldTarget.Tap(0.78f, 0.76f)),
        HandheldBinding(HandheldKeys.Y, HandheldTarget.Tap(0.86f, 0.68f)),
        HandheldBinding(HandheldKeys.L1, HandheldTarget.Tap(0.12f, 0.10f)),
        HandheldBinding(HandheldKeys.R1, HandheldTarget.Tap(0.88f, 0.10f)),
        HandheldBinding(HandheldKeys.L2, HandheldTarget.Tap(0.06f, 0.06f)),
        HandheldBinding(HandheldKeys.R2, HandheldTarget.Tap(0.94f, 0.06f)),
        HandheldBinding(HandheldKeys.L3, HandheldTarget.Tap(0.18f, 0.72f)),
        HandheldBinding(HandheldKeys.R3, HandheldTarget.Tap(0.82f, 0.72f)),
        HandheldBinding(HandheldKeys.START, HandheldTarget.Tap(0.52f, 0.94f)),
        HandheldBinding(HandheldKeys.SELECT, HandheldTarget.Tap(0.44f, 0.94f)),
        HandheldBinding(HandheldKeys.HOME, HandheldTarget.Tap(0.5f, 0.05f)),
    )

    /** The map as saved, or the defaults on a device that has never opened the screen. */
    fun load(): List<HandheldBinding> {
        val raw = PrismSettings.getHandheldKeyMap()
        if (raw.isBlank()) return defaults()
        return decode(raw).ifEmpty { defaults() }
    }

    fun save(bindings: List<HandheldBinding>) =
        PrismSettings.setHandheldKeyMap(encode(bindings))

    fun reset(): List<HandheldBinding> = defaults().also { save(it) }

    fun binding(key: HandheldKey): HandheldBinding? = load().firstOrNull { it.key.id == key.id }

    /** Adds or replaces one key's target, keeping the list's order. */
    fun setTarget(key: HandheldKey, target: HandheldTarget): List<HandheldBinding> {
        val current = load().toMutableList()
        val at = current.indexOfFirst { it.key.id == key.id }
        if (at >= 0) current[at] = HandheldBinding(current[at].key, target) else current += HandheldBinding(key, target)
        save(current)
        return current
    }

    /** Adds a key that was discovered by pressing it, with the default target a new key gets. */
    fun add(key: HandheldKey): List<HandheldBinding> =
        setTarget(key, HandheldTarget.Tap(0.5f, 0.5f))

    fun remove(key: HandheldKey): List<HandheldBinding> {
        val current = load().filterNot { it.key.id == key.id }
        save(current)
        return current
    }

    // ── Wire format ─────────────────────────────────────────────────────────

    fun encode(bindings: List<HandheldBinding>): String {
        val root = JSONObject()
        root.put("version", VERSION)
        val keys = JSONArray()
        for (binding in bindings) {
            val item = JSONObject()
            item.put("id", binding.key.id)
            item.put("label", binding.key.label)
            item.put("code", binding.key.code)
            item.put("kind", binding.key.kind.name)
            item.put("target", targetToJson(binding.target))
            keys.put(item)
        }
        root.put("keys", keys)
        return root.toString()
    }

    fun decode(raw: String): List<HandheldBinding> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("keys") ?: return emptyList()
        val out = ArrayList<HandheldBinding>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.optString("id")
            if (id.isBlank()) continue
            val shipped = HandheldKeys.byId(id)
            val kind = HandheldKey.Kind.entries
                .firstOrNull { it.name == item.optString("kind") }
                ?: (shipped?.kind ?: HandheldKey.Kind.BUTTON)
            val key = HandheldKey(
                id = id,
                // A shipped key keeps Prism's own label so a reworded button rewords its row.
                label = shipped?.label ?: item.optString("label").ifBlank { id },
                code = item.optInt("code", shipped?.code ?: 0),
                kind = kind,
            )
            out += HandheldBinding(key, targetFromJson(item.optJSONObject("target")))
        }
        return out
    }

    private fun targetToJson(target: HandheldTarget): JSONObject {
        val json = JSONObject()
        when (target) {
            is HandheldTarget.Unmapped -> json.put("kind", "none")
            is HandheldTarget.Tap -> {
                json.put("kind", "tap")
                json.put("x", target.spot.x.toDouble())
                json.put("y", target.spot.y.toDouble())
            }
            is HandheldTarget.Stick -> {
                json.put("kind", "stick")
                json.put("x", target.spot.x.toDouble())
                json.put("y", target.spot.y.toDouble())
                json.put("r", target.clampedRadius.toDouble())
            }
            is HandheldTarget.Dpad -> {
                json.put("kind", "dpad")
                target.up?.let { json.put("up", spotToJson(it)) }
                target.down?.let { json.put("down", spotToJson(it)) }
                target.left?.let { json.put("left", spotToJson(it)) }
                target.right?.let { json.put("right", spotToJson(it)) }
            }
        }
        return json
    }

    private fun spotToJson(spot: Spot): JSONObject = JSONObject()
        .put("x", spot.x.toDouble())
        .put("y", spot.y.toDouble())

    private fun targetFromJson(json: JSONObject?): HandheldTarget {
        if (json == null) return HandheldTarget.Unmapped
        fun spot(name: String): Spot? {
            val child = json.optJSONObject(name) ?: return null
            return Spot(
                child.optDouble("x", 0.5).toFloat(),
                child.optDouble("y", 0.5).toFloat(),
            ).clamped()
        }
        return when (json.optString("kind")) {
            "tap" -> HandheldTarget.Tap(
                json.optDouble("x", 0.5).toFloat(),
                json.optDouble("y", 0.5).toFloat(),
            )
            "stick" -> HandheldTarget.Stick(
                json.optDouble("x", 0.5).toFloat(),
                json.optDouble("y", 0.5).toFloat(),
                json.optDouble("r", 0.12).toFloat(),
            )
            "dpad" -> HandheldTarget.Dpad(
                up = spot("up"),
                down = spot("down"),
                left = spot("left"),
                right = spot("right"),
            )
            else -> HandheldTarget.Unmapped
        }
    }
}
