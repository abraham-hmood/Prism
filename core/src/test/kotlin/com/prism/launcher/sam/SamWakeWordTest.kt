package com.prism.launcher.sam

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What wakes Sam, and what does not.
 *
 * The matcher is the whole difference between a microphone in a room and an assistant, so the near
 * misses matter as much as the hits: every word here that is one edit from "sam" used to wake her.
 */
class SamWakeWordTest {

    private fun words(vararg heard: String) = heard.forEach { phrase ->
        assertTrue(SamVoiceProfile.isAddressed(phrase), "should wake: \"$phrase\"")
    }

    private fun quiet(vararg heard: String) = heard.forEach { phrase ->
        assertFalse(SamVoiceProfile.isAddressed(phrase), "should not wake: \"$phrase\"")
    }

    @Test
    fun theThreeWakeWordsWakeHer() {
        words(
            "Sam",
            "sam",
            "Sammy",
            "Sammie",
            "Hey Sam",
            "hey sam",
            "Okay Sam",
            "okay sam.",
            "Hey Sam, what is the time?",
            "Sam, turn the light off",
        )
    }

    @Test
    fun nearMissesAndOtherSpeechDoNot() {
        quiet(
            // Each of these is one edit from "sam", which is what the old matcher allowed.
            "sun",
            "san",
            "sad",
            "sat",
            "son",
            // The name inside a longer word is not the name.
            "same",
            "sample",
            "samba",
            // A greeting on its own, or with somebody else's name.
            "hey",
            "okay",
            "hey sun",
            "okay some",
            // Ordinary conversation.
            "what time is it",
            "turn the light off",
            "",
            "   ",
        )
    }

    @Test
    fun theGreetingIsChosenBeforeTheNameAlone() {
        assertEquals("hey sam", SamVoiceProfile.wakeWordIn("Hey Sam, what is the weather"))
        assertEquals("okay sam", SamVoiceProfile.wakeWordIn("okay sam set a timer"))
        assertEquals("sam", SamVoiceProfile.wakeWordIn("Sammy, play music"))
        assertNull(SamVoiceProfile.wakeWordIn("hey there"))
    }

    @Test
    fun theRequestSurvivesStripping() {
        assertEquals("what is the time", SamVoiceProfile.stripWakeWord("Hey Sam, what is the time"))
        assertEquals("what's the time", SamVoiceProfile.stripWakeWord("Sam, what's the time"))
        assertEquals("set a timer for ten minutes", SamVoiceProfile.stripWakeWord("Okay Sam set a timer for ten minutes"))
        // Just her name is a wake with nothing after it, which the call answers with "Yes?".
        assertEquals("", SamVoiceProfile.stripWakeWord("Sam"))
        assertEquals("", SamVoiceProfile.stripWakeWord("Hey Sam!"))
        // Nothing to strip when she was not addressed.
        assertEquals("what time is it", SamVoiceProfile.stripWakeWord("what time is it"))
    }
}
