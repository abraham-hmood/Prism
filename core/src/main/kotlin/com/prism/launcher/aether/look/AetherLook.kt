package com.prism.launcher.aether.look

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What Aether is wearing: one item id per [Slot], saved, and mixed and matched freely.
 *
 * The only rules are the ones clothes themselves impose: a dress or jumpsuit replaces a separate top
 * and bottom, and picking a separate top or bottom takes the dress off. Everything else -- underwear,
 * outerwear, every makeup product, hairstyle, hair colour -- layers independently.
 */
class AetherLook(
    selection: Map<Slot, String>,
    val body: BodyShape = BodyShape.SCANNED,
    /** How she is drawn -- photographic, anime, cartoon... -- a [RealismStyles] id. Her surroundings follow it. */
    val realism: String = RealismStyles.DEFAULT_ID,
) {

    private val chosen = LinkedHashMap(selection)

    val selection: Map<Slot, String> get() = chosen

    fun itemIn(slot: Slot): Item? = chosen[slot]?.let { AppearanceCatalog.item(it) }

    /** Wears [item], taking off whatever it cannot be worn with. Returns the new look. */
    fun with(item: Item): AetherLook {
        val next = LinkedHashMap(chosen)
        next[item.slot] = item.id
        when (item.slot) {
            Slot.ONE_PIECE -> { next.remove(Slot.TOP); next.remove(Slot.BOTTOM) }
            Slot.TOP, Slot.BOTTOM -> next.remove(Slot.ONE_PIECE)
            else -> Unit
        }
        return AetherLook(next, body, realism)
    }

    fun without(slot: Slot): AetherLook = AetherLook(LinkedHashMap(chosen).apply { remove(slot) }, body, realism)

    /** The same clothes and makeup on a reshaped body. */
    fun withBody(next: BodyShape): AetherLook = AetherLook(LinkedHashMap(chosen), next, realism)

    /** The same look drawn in another realism style. */
    fun withRealism(id: String): AetherLook = AetherLook(LinkedHashMap(chosen), body, id)

    /** The realism style, and the body as it draws her: a style may reshape her face (anime's large eyes...). */
    fun realismStyle(): RealismStyles.Style = RealismStyles.byId(realism)

    fun garments(): List<GarmentSpec> =
        LAYER_ORDER.mapNotNull { slot -> itemIn(slot)?.spec as? GarmentSpec }

    fun hairStyle(): HairStyleSpec? = itemIn(Slot.HAIR_STYLE)?.spec as? HairStyleSpec

    fun hairColor(): HairColorSpec? = itemIn(Slot.HAIR_COLOR)?.spec as? HairColorSpec

    fun makeup(): Map<Slot, MakeupSpec> =
        chosen.keys.filter { it.isMakeup }.mapNotNull { slot -> (itemIn(slot)?.spec as? MakeupSpec)?.let { slot to it } }.toMap()

    fun toJson(): String = JSONObject().apply {
        chosen.forEach { (slot, id) -> put(slot.name, id) }
        if (!body.isScanned) put(BODY_KEY, body.toJson())
        if (realism != RealismStyles.DEFAULT_ID) put(REALISM_KEY, realism)
    }.toString()

    override fun equals(other: Any?): Boolean = other is AetherLook && other.chosen == chosen && other.body == body && other.realism == realism
    override fun hashCode(): Int = (chosen.hashCode() * 31 + body.hashCode()) * 31 + realism.hashCode()

    companion object {
        private const val PREFS = "aether_look"
        /**
         * v2: the bald base scan. Looks saved against the old fused-hair scan are not carried over, so
         * everyone starts from her new default rather than from whatever they last tried on her.
         */
        private const val KEY = "look_v2"
        private const val BODY_KEY = "body"
        private const val REALISM_KEY = "realism"

        /** Inside out: underwear first, outerwear last, so each layer sits outside the one before. */
        val LAYER_ORDER = listOf(Slot.UNDERWEAR, Slot.BRA, Slot.BOTTOM, Slot.TOP, Slot.ONE_PIECE, Slot.OUTER)

        private val listeners = CopyOnWriteArrayList<(AetherLook) -> Unit>()

        fun addListener(l: (AetherLook) -> Unit) { listeners += l }
        fun removeListener(l: (AetherLook) -> Unit) { listeners -= l }

        fun fromJson(text: String?): AetherLook {
            if (text.isNullOrBlank()) return AetherLook(AppearanceCatalog.defaultLook())
            return runCatching {
                val o = JSONObject(text)
                val map = LinkedHashMap<Slot, String>()
                o.keys().forEach { key ->
                    if (key == BODY_KEY || key == REALISM_KEY) return@forEach
                    val slot = runCatching { Slot.valueOf(key) }.getOrNull() ?: return@forEach
                    val id = o.optString(key)
                    if (AppearanceCatalog.item(id) != null) map[slot] = id
                }
                AetherLook(map, BodyShape.fromJson(o.optJSONObject(BODY_KEY)), o.optString(REALISM_KEY, RealismStyles.DEFAULT_ID))
            }.getOrElse { AetherLook(AppearanceCatalog.defaultLook()) }
        }

        fun saved(): AetherLook = fromJson(PrismPlatform.host.prefs(PREFS).getString(KEY, null))

        fun save(look: AetherLook) {
            val prefs = PrismPlatform.host.prefs(PREFS)
            prefs.putString(KEY, look.toJson())
            prefs.flush()
            listeners.forEach { runCatching { it(look) } }
        }
    }
}
