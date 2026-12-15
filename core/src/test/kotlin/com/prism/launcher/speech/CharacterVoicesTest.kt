package com.prism.launcher.speech

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The two built-in voices are real clones: a recording of their own, a measured pitch, and a
 * published voice for the words. A missing recording or a wrong base voice would only show up as
 * silence or as somebody else's voice on a device, so it is checked here instead.
 */
class CharacterVoicesTest {

    @Test
    fun `every built in voice carries its own recording`() {
        CharacterVoices.ALL.forEach { voice ->
            assertTrue(ClonedVoices.isCloned(voice.id), "${voice.id} is not a clone id")
            val samples = CharacterVoices.samples(voice)
            assertNotNull(samples, "${voice.name} has no reference in this build")
            val seconds = samples.size / VoiceConverter.RATE.toFloat()
            assertTrue(seconds in 6f..30f, "${voice.name} reference is only ${"%.1f".format(seconds)} s")
            assertTrue(voice.description.isNotBlank(), "${voice.name} has no description")
            val base = KokoroVoices.find(voice.baseVoiceId)
            assertNotNull(base, "${voice.name} is phrased through an unpublished voice")
            assertEquals(KokoroVoices.Gender.FEMALE, base.gender, "${voice.name} has a male base voice")
        }
    }

    @Test
    fun `the two voices are different people`() {
        assertEquals(2, CharacterVoices.ALL.map { it.id }.toSet().size, "two voices share an id")
        assertEquals(
            2, CharacterVoices.ALL.map { it.baseVoiceId }.toSet().size,
            "both voices are phrased through the same published voice",
        )
        assertNull(CharacterVoices.find("af_heart"), "a published voice is not a built-in voice")
        assertNull(CharacterVoices.find(null))
    }

    @Test
    fun `the two recordings are different passages`() {
        val sadie = CharacterVoices.samples(CharacterVoices.SADIE_LANE)
        val marlow = CharacterVoices.samples(CharacterVoices.MARLOW_QUINN)
        assertNotNull(sadie)
        assertNotNull(marlow)
        val count = minOf(sadie.size, marlow.size)
        var difference = 0.0
        var compared = 0
        for (i in 0 until count step 97) {
            difference += abs(sadie[i] - marlow[i])
            compared++
        }
        assertTrue(difference / compared > 0.01, "the two built-in voices carry the same audio")
    }
}
