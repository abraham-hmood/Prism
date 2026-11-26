package com.prism.core

import com.prism.launcher.aether.look.AetherStyles
import com.prism.launcher.aether.look.Slot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The wardrobe's prebuilt styles: enough of them, each complete, and no two alike in any respect. */
class AetherStylesTest {

    @Test
    fun thereAreHundredsOfCompleteDistinctStyles() {
        val styles = AetherStyles.all
        assertTrue(styles.size in 100..1000, "${styles.size} styles")
        assertEquals(styles.size, styles.map { it.id }.toSet().size, "ids repeat")
        assertEquals(styles.size, styles.map { it.name }.toSet().size, "names repeat")
        styles.forEach { s ->
            val look = s.look
            assertTrue(look.garments().isNotEmpty(), "${s.name} wears nothing")
            assertTrue(look.hairStyle() != null && look.hairColor() != null, "${s.name} has no hair")
            assertTrue(look.makeup().size >= 4, "${s.name} has ${look.makeup().size} makeup products")
            assertTrue((look.body.values["face.shape"] ?: 0f) > 0f, "${s.name} has her own face")
            assertTrue(look.body.values.keys.any { it.startsWith("chest.") } && look.body.values.containsKey("skin.colour"), "${s.name} has her own body")
        }
        fun distinct(what: String, key: (AetherStyles.Style) -> Any?, atLeast: Double = 1.0) {
            val n = styles.map(key).toSet().size
            println("$what: $n distinct of ${styles.size}")
            assertTrue(n >= styles.size * atLeast, "$what: only $n distinct of ${styles.size}")
        }
        distinct("face shapes", { it.look.body.values["face.shape"] })
        distinct("bodies", { it.look.body })
        distinct("outfits", { s -> s.look.selection.filterKeys { it.isClothing }.values.toSet() })
        distinct("makeup", { s -> s.look.selection.filterKeys { it.isMakeup }.values.toSet() })
        distinct("hairstyles", { it.look.selection[Slot.HAIR_STYLE] })
        // Hair colours: the themes' colour families hold fewer shades than there are styles, so a few repeat.
        distinct("hair colours", { it.look.selection[Slot.HAIR_COLOR] }, atLeast = 0.8)
    }
}
