package com.prism.core

import com.prism.launcher.music.Vocals
import com.prism.launcher.speech.KokoroEngine
import com.prism.launcher.speech.KokoroInstall
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sings lyrics over a generated instrumental (PRISM_VOCAL_SONG, a 16-bit stereo WAV) with Kokoro copied
 * into a scratch root (PRISM_VOCAL_SCRATCH) -- the real data folder is only read, before the switch.
 * Writes sung.wav and vocal.wav beside the song.
 */
class VocalsProbeTest {
    @Test
    fun singsOverASong() {
        val song = System.getenv("PRISM_VOCAL_SONG")?.let(::File)?.takeIf { it.isFile } ?: return
        val scratch = System.getenv("PRISM_VOCAL_SCRATCH")?.let(::File) ?: return
        // Copy what Kokoro needs out of the real data folder, then point Prism at the scratch root.
        val model = KokoroInstall.modelFile(); val voice = File(KokoroInstall.voicesDir(), "af_heart.bin"); val lexicon = KokoroInstall.lexiconFile(); val tokens = KokoroInstall.tokenizerFile()
        val original = PrismPlatform.host
        PrismPlatform.host = JvmHost(rootOverride = scratch)
        try {
            if (!KokoroInstall.modelFile().isFile) model.copyTo(KokoroInstall.modelFile().apply { parentFile?.mkdirs() })
            if (!File(KokoroInstall.voicesDir(), "af_heart.bin").isFile) voice.copyTo(File(KokoroInstall.voicesDir(), "af_heart.bin").apply { parentFile?.mkdirs() })
            if (lexicon.isFile && !KokoroInstall.lexiconFile().isFile) lexicon.copyTo(KokoroInstall.lexiconFile().apply { parentFile?.mkdirs() })
            if (tokens.isFile && !KokoroInstall.tokenizerFile().isFile) tokens.copyTo(KokoroInstall.tokenizerFile().apply { parentFile?.mkdirs() })
            // The model file itself is only read, straight from where it is.
            val kokoro = assertNotNull(KokoroEngine.openOrNull(model.absolutePath), "Kokoro would not open from ${model.absolutePath}")
            val bytes = song.readBytes()
            val n = (bytes.size - 44) / 2
            val music = FloatArray(n) { i -> ((bytes[44 + i * 2].toInt() and 0xFF) or (bytes[45 + i * 2].toInt() shl 8)).toShort() / 32768f }
            val mono = FloatArray(n / 2) { (music[it * 2] + music[it * 2 + 1]) / 2 }
            val bpm = Vocals.tempo(mono, 44_100)
            val key = Vocals.key(mono, 44_100)
            println("TEMPO $bpm KEY ${key.first}${if (key.second) "m" else ""}")
            val lines = listOf("City lights are calling out my name", "Dancing on the edge of something new", "Every heartbeat keeps the rhythm going",
                "Hold me close until the morning comes", "We are golden in the neon glow", "Never let this feeling slip away")
            val started = System.currentTimeMillis()
            val vocal = Vocals.sing(lines, "af_heart", true, bpm, key, 44_100, mono.size, { true }, { d, a -> println("  line $d of $a") }) { t, v, sp -> kokoro.synthesizeToPcm(t, v, sp) }
            println("SANG in ${(System.currentTimeMillis() - started) / 1000} s; voiced ${"%.1f".format(vocal.count { kotlin.math.abs(it) > 1e-3f } / 44_100f)} s")
            assertTrue(vocal.any { kotlin.math.abs(it) > 0.01f }, "no vocal")
            val mixed = Vocals.mix(music, 2, vocal, 44_100)
            fun write(f: File, x: FloatArray, ch: Int) {
                val d = ByteBuffer.allocate(x.size * 2).order(ByteOrder.LITTLE_ENDIAN); x.forEach { d.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
                val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                h.put("RIFF".toByteArray()); h.putInt(36 + x.size * 2); h.put("WAVEfmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(ch.toShort())
                h.putInt(44_100); h.putInt(44_100 * ch * 2); h.putShort((ch * 2).toShort()); h.putShort(16); h.put("data".toByteArray()); h.putInt(x.size * 2)
                f.writeBytes(h.array() + d.array())
            }
            write(File(song.parentFile, "sung.wav"), mixed, 2)
            write(File(song.parentFile, "vocal.wav"), vocal, 1)
            kokoro.release()
        } finally {
            PrismPlatform.host = original
        }
    }
}
