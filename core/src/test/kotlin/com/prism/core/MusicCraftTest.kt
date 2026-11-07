package com.prism.core

import com.prism.launcher.music.LatentWindowModel
import com.prism.launcher.music.MusicLibrary
import com.prism.launcher.music.MusicPlayer
import com.prism.launcher.music.PingPong
import com.prism.launcher.music.Song
import com.prism.launcher.music.StreamingWav
import com.prism.launcher.music.WindowedComposer
import com.prism.launcher.podcasts.PcmLine
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MusicCraftTest {
    private val scratch: File = Files.createTempDirectory("prism-music").toFile()

    @AfterTest
    fun cleanUp() { MusicLibrary.rootOverride = null; scratch.deleteRecursively() }

    @Test
    fun scheduleIsStabilityAisLogSnrShift() {
        val t = PingPong.schedule(8, -6.2)
        assertEquals(1f, t[0]); assertEquals(0f, t[8])
        // t = sigmoid(-(2 - u * 8.2)) at u = 1 - i / 8.
        for (i in 1 until 8) {
            val u = 1.0 - i / 8.0
            assertEquals((1.0 / (1.0 + exp(2.0 - u * 8.2))).toFloat(), t[i], 1e-6f)
            assertTrue(t[i] < t[i - 1])
        }
    }

    /**
     * A fake latent model whose "audio" is a continuous sine through song time: each window decodes the
     * latent frames it was given, so a window continuing from the last reproduces its context exactly.
     */
    private class Sine : LatentWindowModel {
        override val channels = 1
        override val frameRate = 44_100 / 4096.0
        override val windowSeconds = 12f
        override fun framesFor(seconds: Float) = kotlin.math.ceil((seconds + 2) * frameRate).toInt()
        var windows = 0
        var start = 0.0
        override fun sample(prompt: String, seconds: Float, frames: Int, seed: Long, known: FloatArray?, keep: BooleanArray?,
                            shouldContinue: () -> Boolean, onStep: (Int, Int) -> Unit): FloatArray {
            // The latent stores each frame's song time; a continued window starts where its context does.
            val first = if (known != null && keep != null && keep[0]) known[0].toDouble() else 0.0
            start = first
            windows++
            return FloatArray(frames) { (first + it / frameRate).toFloat() }
        }
        override fun decode(latent: FloatArray, frames: Int): FloatArray {
            val n = (frames * 4096)
            val out = FloatArray(n * 2)
            for (i in 0 until n) { val t = latent[0] + i / 44_100.0; val v = (0.5 * sin(2 * PI * 220 * t)).toFloat(); out[i] = v; out[n + i] = v }
            return out
        }
        override fun close() {}
    }

    @Test
    fun windowsJoinIntoOneContinuousSongOfTheRightLength() {
        val model = Sine()
        val parts = ArrayList<FloatArray>()
        val frames = WindowedComposer.compose(model, "test", 40f, 1L, { parts += it }, { _, _ -> }, { true }, firstWindow = 10f)
        assertEquals(40 * 44_100L, frames)
        assertTrue(model.windows >= 4, "a 40 s song in 12 s windows is several windows (${model.windows})")
        val all = FloatArray(parts.sumOf { it.size }).also { a -> var at = 0; parts.forEach { it.copyInto(a, at); at += it.size } }
        // Interleaved stereo; the left channel must be the same sine with no jump anywhere.
        var worst = 0f
        for (i in 1 until all.size / 2) worst = maxOf(worst, abs(all[i * 2] - all[(i - 1) * 2]))
        val step = (2 * PI * 220 / 44_100 * 0.5).toFloat()
        assertTrue(worst < step * 1.5f, "largest sample step $worst (a smooth 220 Hz sine moves at most $step)")
    }

    @Test
    fun playerPlaysASongFileToTheEnd() {
        MusicLibrary.rootOverride = scratch
        val song = Song("song-test", "Test", "a test", 2, "Fake", System.currentTimeMillis(), durationMs = 2000, sampleRate = 8000, channels = 2)
        MusicLibrary.save(song)
        StreamingWav(MusicLibrary.audioOf(song.id), 8000, 2).use { wav -> wav.write(FloatArray(8000 * 2 * 2) { 0.25f }) }
        var heard = 0
        val done = java.util.concurrent.CountDownLatch(1)
        MusicPlayer.openLine = { _, channels ->
            assertEquals(2, channels)
            object : PcmLine {
                override fun write(samples: ShortArray, count: Int): Int { heard += count; return count }
                override fun pause() {}
                override fun resume() {}
                override fun flush() {}
                override fun close() { done.countDown() }
            }
        }
        MusicPlayer.play(song.id)
        assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(8000 * 2 * 2, heard)
        assertEquals(2000L, MusicPlayer.state.positionMs)
        MusicPlayer.openLine = null
    }
}
