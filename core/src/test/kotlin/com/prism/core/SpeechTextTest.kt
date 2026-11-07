package com.prism.core

import com.prism.launcher.speech.KokoroInstall
import com.prism.launcher.speech.KokoroPhonemizer
import com.prism.launcher.speech.LetterToSound
import com.prism.launcher.speech.SpeechText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SpeechTextTest {

    @Test
    fun `years are read as years`() {
        assertEquals("twenty nineteen", SpeechText.normalize("2019"))
        assertEquals("twenty ten", SpeechText.normalize("2010"))
        assertEquals("twenty twenty", SpeechText.normalize("2020"))
        assertEquals("nineteen ninety nine", SpeechText.normalize("1999"))
        assertEquals("two thousand nine", SpeechText.normalize("2009"))
        assertEquals("two thousand", SpeechText.normalize("2000"))
        assertEquals("nineteen oh five", SpeechText.normalize("1905"))
        assertEquals("nineteen hundred", SpeechText.normalize("1900"))
        assertEquals("In twenty nineteen, sales rose.", SpeechText.normalize("In 2019, sales rose."))
        assertEquals("the nineteen nineties and the eighties", SpeechText.normalize("the 1990s and the '80s"))
        assertEquals("from twenty nineteen to twenty twenty", SpeechText.normalize("from 2019-2020"))
    }

    @Test
    fun `quantities money and the rest are read as words`() {
        assertEquals("one thousand two hundred thirty four", SpeechText.normalize("1,234"))
        assertEquals("three point one four", SpeechText.normalize("3.14"))
        assertEquals("fifteen percent", SpeechText.normalize("15%"))
        assertEquals("four dollars and fifty cents", SpeechText.normalize("$4.50"))
        assertEquals("two billion dollars", SpeechText.normalize("$2 billion"))
        assertEquals("one dollar", SpeechText.normalize("$1"))
        assertEquals("the twenty first century", SpeechText.normalize("the 21st century"))
        assertEquals("ten thirty", SpeechText.normalize("10:30"))
        assertEquals("three o'clock", SpeechText.normalize("3:00"))
        assertEquals("version one point two point three", SpeechText.normalize("version 1.2.3"))
        assertEquals("seven hundred fifty million", SpeechText.normalize("750000000"))
        assertEquals("cats and dogs", SpeechText.normalize("cats & dogs"))
        // Dates are not mistaken for ranges, and a zero-led code stays digit by digit.
        assertTrue("to" !in SpeechText.normalize("2024-11-06"))
        assertEquals("zero zero seven", SpeechText.normalize("007"))
        assertEquals("No numbers here.", SpeechText.normalize("No numbers here."))
    }

    @Test
    fun `unknown words are sounded out, not spelled`() {
        fun ipa(word: String) = assertNotNull(LetterToSound.ipa(word), word)
        // Every one is a single stressed reading made of sounds, not a run of letter names.
        listOf("bezos", "kubernetes", "zelensky", "nakamura", "brisbane", "plinth", "stravinsky").forEach { word ->
            val sound = ipa(word)
            assertEquals(1, sound.count { it == 'ˈ' }, "$word -> $sound")
            assertTrue(sound.length in word.length - 3..word.length + 6, "$word -> $sound")
        }
        assertEquals("bˈIk", ipa("bike"))
        assertEquals("ʃˈɪp", ipa("ship"))
        // A name the rules have never seen still starts and ends with its own sounds.
        assertTrue(ipa("bezos").startsWith("b") && ipa("bezos").endsWith("s"), ipa("bezos"))
    }

    @Test
    fun `the real dictionary reads names, compounds, acronyms and years`() {
        // Read-only use of the installed lexicon, when this machine has one.
        val lexicon = KokoroInstall.lexiconFile()
        if (!lexicon.isFile) return
        val phonemizer = assertNotNull(KokoroPhonemizer.load(lexicon))
        fun letters(ipa: String) = ipa.split(' ').size
        // A name is one word of sounds, not five letter names.
        assertEquals(1, letters(phonemizer.phonemize("Bezos")))
        // SpaceX is "space" + "ex".
        val spacex = phonemizer.phonemize("SpaceX")
        assertTrue(spacex.startsWith(phonemizer.phonemize("space")) && spacex.endsWith("ˈɛks"), spacex)
        // A real acronym is still spelled.
        assertEquals(3, letters(phonemizer.phonemize("GPU")))
        // A year is said as two numbers, not four digits.
        assertEquals(phonemizer.phonemize("twenty nineteen"), phonemizer.phonemize("2019"))
    }
}
