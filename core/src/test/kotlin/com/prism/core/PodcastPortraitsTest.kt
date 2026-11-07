package com.prism.core

import com.prism.launcher.podcasts.PodcastPortraits
import com.prism.launcher.podcasts.PodcastProducer
import com.prism.launcher.podcasts.ScriptLine
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PodcastPortraitsTest {

    private val rig = PodcastPortraits.FaceRig(0.4f, 0.4f, 0.6f, 0.4f, 0.5f, 0.62f, 0.17f, 0.75f, shoulders = true, chest = true)

    @Test
    fun `the motion track opens the mouth when speaking and breathes in the pauses`() {
        val dir = Files.createTempDirectory("lips").toFile()
        try {
            val wav = File(dir, "e.wav")
            val rate = PodcastProducer.SAMPLE_RATE
            PodcastProducer.WavWriter(wav, rate).use { w ->
                // 1 s of a voiced "oo" (low), 0.6 s of silence, 1 s of a bright "ee" (high harmonics).
                w.write(FloatArray(rate) { i -> (0.3 * sin(2 * PI * 140 * i / rate) + 0.2 * sin(2 * PI * 300 * i / rate)).toFloat() })
                w.silence(600)
                w.write(FloatArray(rate) { i -> (0.1 * sin(2 * PI * 140 * i / rate) + 0.25 * sin(2 * PI * 2400 * i / rate)).toFloat() })
            }
            val track = PodcastPortraits.analyse(wav)
            assertEquals((2.6 * 1000 / PodcastPortraits.FRAME_MS).toInt(), track.frames, "50 frames a second")
            assertTrue(track.open(500) > 0.6f, "open while speaking: ${track.open(500)}")
            assertTrue(track.open(1_400) < 0.2f, "shut in the pause: ${track.open(1_400)}")
            assertTrue(track.breath(1_450) > 0.3f, "breathing in before the next phrase: ${track.breath(1_450)}")
            assertTrue(track.breath(500) == 0f)
            assertTrue(track.round(500) > track.round(2_100), "the low vowel is more rounded than the bright one")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the mesh moves the mouth, the eyelids and the chest, and nothing at rest`() {
        val w = 400f; val h = 400f
        val rest = PodcastPortraits.mesh(rig, PodcastPortraits.Pose(0f, 0f, 0f, 0f), w, h, 20, 20)
        // At rest every point is where the grid puts it.
        for (r in 0..20) for (c in 0..20) {
            val i = (r * 21 + c) * 2
            assertTrue(abs(rest[i] - c * w / 20) < 1e-3 && abs(rest[i + 1] - r * h / 20) < 1e-3)
        }
        fun point(mesh: FloatArray, x: Float, y: Float): Pair<Float, Float> {
            val c = (x * 20).toInt(); val r = (y * 20).toInt()
            val i = (r * 21 + c) * 2
            return mesh[i] - c * w / 20 to mesh[i + 1] - r * h / 20
        }
        val open = PodcastPortraits.mesh(rig, PodcastPortraits.Pose(1f, 0f, 0f, 0f), w, h, 20, 20)
        assertTrue(point(open, 0.5f, 0.7f).second > 5f, "the jaw drops")
        assertTrue(abs(point(open, 0.1f, 0.7f).second) < 0.5f, "far from the mouth nothing moves")
        val blink = PodcastPortraits.mesh(rig, PodcastPortraits.Pose(0f, 0f, 1f, 0f), w, h, 20, 20)
        assertTrue(point(blink, 0.4f, 0.4f).second > 3f, "the lid comes down over the eye")
        val breath = PodcastPortraits.mesh(rig, PodcastPortraits.Pose(0f, 0f, 0f, 1f), w, h, 20, 20)
        assertTrue(point(breath, 0.5f, 0.95f).second < -2f, "the chest rises")
        assertNotNull(PodcastPortraits.mouthInterior(rig, PodcastPortraits.Pose(0.8f, 0f, 0f, 0f), w, h))
        assertNull(PodcastPortraits.mouthInterior(rig, PodcastPortraits.Pose(0f, 0f, 0f, 0f), w, h))
    }

    @Test
    fun `blinks are short, regular-ish, and follow the end of a line`() {
        val samples = (0 until 20_000 step 10).map { PodcastPortraits.blink(it.toLong(), seed = 7) }
        val closedFraction = samples.count { it > 0.5f }.toFloat() / samples.size
        assertTrue(closedFraction in 0.01f..0.06f, "eyes mostly open: $closedFraction")
        assertTrue(PodcastPortraits.blink(5_000 + 150 + 70, seed = 1, lineEnds = listOf(5_000L)) > 0.9f)
    }

    @Test
    fun `the speaker is whoever the transcript says`() {
        val lines = listOf(ScriptLine("Ava", "Hi", 1_000), ScriptLine("Marcus", "Hello", 3_000))
        assertNull(PodcastPortraits.speakerAt(lines, 500, 6_000))
        assertEquals("Ava", PodcastPortraits.speakerAt(lines, 2_000, 6_000))
        assertEquals("Marcus", PodcastPortraits.speakerAt(lines, 4_000, 6_000))
        assertNull(PodcastPortraits.speakerAt(lines, 6_500, 6_000))
    }

    @Test
    fun `the portable search finds a drawn face's eyes`() {
        val size = 200
        val pixels = IntArray(size * size) { i ->
            val x = i % size; val y = i / size
            fun inside(cx: Int, cy: Int, r: Int) = (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r
            when {
                inside(78, 80, 8) || inside(122, 80, 8) -> PrismImage.argb(30, 20, 20)
                inside(100, 100, 60) -> PrismImage.argb(225, 190, 160)
                else -> PrismImage.argb(90, 120, 160)
            }
        }
        val found = assertNotNull(PodcastPortraits.detect(PrismImage(size, size, pixels)))
        assertTrue(abs(found.leftEyeX - 0.39f) < 0.06f && abs(found.rightEyeX - 0.61f) < 0.06f, "eyes x: ${found.leftEyeX}, ${found.rightEyeX}")
        assertTrue(abs(found.leftEyeY - 0.40f) < 0.06f, "eyes y: ${found.leftEyeY}")
        assertTrue(found.mouthY > found.leftEyeY && found.chinY > found.mouthY)
    }
}
