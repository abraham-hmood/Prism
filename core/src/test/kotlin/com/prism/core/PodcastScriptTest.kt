package com.prism.core

import com.prism.launcher.podcasts.PodcastScript
import com.prism.launcher.podcasts.PodcastScript.Part
import com.prism.launcher.podcasts.PodcastScript.Solo
import com.prism.launcher.podcasts.PodcastScript.Together
import kotlin.test.Test
import kotlin.test.assertEquals

class PodcastScriptTest {
    private val cast = listOf("Ava", "Ben", "Cal")

    @Test
    fun plainPartsAreSpokenInOrder() {
        val beats = PodcastScript(listOf(Part("Ava", "Hello there."), Part("Ben", "Hi, Ava."))).beats(cast)
        assertEquals(listOf(Solo("Ava", "Hello there."), Solo("Ben", "Hi, Ava.")), beats)
    }

    @Test
    fun cutOffJumpsToTheInterruptionAndDropsTheRest() {
        val beats = PodcastScript(listOf(
            Part("Ava", "I was going to say that we-- should leave now."),
            Part("Ben", "--Not a chance!-- We stay right here."),
        )).beats(cast)
        assertEquals(listOf(
            Solo("Ava", "I was going to say that we", cutOff = true),
            Solo("Ben", "Not a chance!"),
            Solo("Ben", "We stay right here."),
        ), beats)
    }

    @Test
    fun temporaryInterruptionReturnsToTheSpeaker() {
        val beats = PodcastScript(listOf(
            Part("Ava", "The budget this year is---- about ten million."),
            Part("Ben", "----Sorry, how much?---- Wow."),
        )).beats(cast)
        assertEquals(listOf(
            Solo("Ava", "The budget this year is", cutOff = true),
            Solo("Ben", "Sorry, how much?"),
            Solo("Ava", "about ten million."),
            Solo("Ben", "Wow."),
        ), beats)
    }

    @Test
    fun sharedLinesAreSpokenTogether() {
        val beats = PodcastScript(listOf(
            Part("Ava", "On three. **Happy birthday!** That was fun."),
            Part("Ben", "**Happy birthday!**"),
            Part("Cal", "**Happy birthday, mate!** Cake?"),
        )).beats(cast)
        assertEquals(listOf(
            Solo("Ava", "On three."),
            Together(listOf(Solo("Ava", "Happy birthday!"), Solo("Ben", "Happy birthday!"), Solo("Cal", "Happy birthday, mate!"))),
            Solo("Ava", "That was fun."),
            Solo("Cal", "Cake?"),
        ), beats)
    }

    @Test
    fun oneBlockIsSplitByNames() {
        val script = PodcastScript.fromText("Ava: Welcome.\nBen: Thanks!\nand glad to be here.", cast)
        assertEquals(listOf(Part("Ava", "Welcome."), Part("Ben", "Thanks! and glad to be here.")), script.parts)
        assertEquals(listOf(Part("Ava", "Just me today.")), PodcastScript.fromText("Just me today.", cast).parts)
    }
}
