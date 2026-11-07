package com.prism.core

import com.prism.launcher.speech.EspeakIpa
import com.prism.launcher.speech.SpeechMeshWire
import com.prism.launcher.speech.engines.KittenEngine
import com.prism.launcher.speech.engines.PiperEngine
import com.prism.launcher.speech.engines.SpeechEngineCatalog
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The speech engine catalog, the NumPy reader Kitten's voices go through, and the misaki-to-espeak
 * conversion. Nothing here writes to Prism's data folder.
 *
 * With PRISM_TTS_PROBE set to a folder holding `kitten/` and `piper/` model downloads, the two
 * runnable engines are also opened and made to speak, and the WAVs written beside them.
 */
class SpeechEnginesTest {

    @Test
    fun `every engine the user asked for is in the catalog with real variants`() {
        val wanted = listOf("kokoro", "qwen3-tts", "kitten", "piper", "sherpa", "melo", "matcha", "f5", "chatterbox", "outetts", "orpheus", "dia", "csm")
        assertEquals(wanted, SpeechEngineCatalog.ALL.map { it.id })
        assertEquals("qwen3-tts", SpeechEngineCatalog.ADDITIONAL.first().id)
        SpeechEngineCatalog.ADDITIONAL.forEach { engine ->
            assertTrue(engine.variants.isNotEmpty(), engine.id)
            assertTrue(engine.variants.map { it.id }.toSet().size == engine.variants.size, "${engine.id} has duplicate variants")
            engine.variants.forEach { assertTrue(it.sources.isNotEmpty() && it.approxBytes > 0, "${engine.id}/${it.id}") }
            assertTrue(engine.runnable == (engine.unavailable == null), "${engine.id}: runnable and unavailable disagree")
        }
        val qwen = SpeechEngineCatalog.find("qwen3-tts")!!
        assertEquals(listOf("0.6B", "1.7B"), qwen.models)
        assertTrue(qwen.nativeEmotion)
    }

    @Test
    fun `npy arrays are read as rows of floats`() {
        val header = "{'descr': '<f4', 'fortran_order': False, 'shape': (2, 3), }".padEnd(117) + "\n"
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte(), 1, 0))
        out.write(byteArrayOf(header.length.toByte(), 0))
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        val data = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f).forEach { data.putFloat(it) }
        out.write(data.array())
        val rows = KittenEngine.readNpy(out.toByteArray())
        assertNotNull(rows)
        assertEquals(2, rows.size)
        assertEquals(listOf(4f, 5f, 6f), rows[1].toList())
    }

    @Test
    fun `misaki diphthongs become espeak's`() {
        assertEquals("heɪ", EspeakIpa.fromMisaki("hA"))
        assertEquals("maɪ", EspeakIpa.fromMisaki("mI"))
        assertEquals("ɡoʊ", EspeakIpa.fromMisaki("ɡO"))
        assertEquals("dʒʌdʒ", EspeakIpa.fromMisaki("ʤʌʤ"))
    }

    @Test
    fun `past and plural endings sound the way English says them`() {
        // Reads the installed dictionary (never writes it); skipped where Kokoro was never set up.
        if (!com.prism.launcher.speech.KokoroInstall.isLexiconInstalled()) return
        fun ipa(word: String) = assertNotNull(EspeakIpa.english(word)).trim()
        assertTrue(ipa("sounded").endsWith("dᵻd"), ipa("sounded"))
        assertTrue(ipa("walked").endsWith("kt"), ipa("walked"))
        assertTrue(ipa("cats").endsWith("ts"), ipa("cats"))
    }

    @Test
    fun `kitten and piper speak when their models are present`() {
        val root = System.getenv("PRISM_TTS_PROBE")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val line = "In 2019, Jasper read forty-two pages aloud. It sounded wonderful!"
        File(root, "kitten").takeIf { it.isDirectory }?.let { dir ->
            val kitten = assertNotNull(KittenEngine.open(dir, 4, lean = false), "Kitten did not open")
            listOf("Jasper", "Bella").forEach { voice ->
                val clip = assertNotNull(kitten.synthesizeToPcm(line, voice, 1f), "Kitten $voice rendered nothing")
                check(clip, "kitten-$voice", root)
            }
            kitten.release()
        }
        File(root, "piper").takeIf { it.isDirectory }?.let { dir ->
            val piper = assertNotNull(PiperEngine.open(dir, 4, lean = false), "Piper did not open")
            val clip = assertNotNull(piper.synthesizeToPcm(line, null, 1f), "Piper rendered nothing")
            check(clip, "piper", root)
            piper.release()
        }
    }

    private fun check(clip: SpeechMeshWire.Clip, name: String, root: File) {
        val seconds = clip.samples.size.toDouble() / clip.sampleRate
        val rms = kotlin.math.sqrt(clip.samples.sumOf { (it * it).toDouble() } / clip.samples.size)
        println("$name: ${"%.2f".format(seconds)} s at ${clip.sampleRate} Hz, rms ${"%.3f".format(rms)}")
        assertTrue(seconds in 2.0..12.0, "$name length $seconds s")
        assertTrue(rms > 0.01, "$name is silent")
        File(root, "$name.wav").writeBytes(SpeechMeshWire.wav(clip.samples, clip.sampleRate))
    }
}
