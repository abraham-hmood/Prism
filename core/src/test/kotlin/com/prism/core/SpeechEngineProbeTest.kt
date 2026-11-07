package com.prism.core

import com.prism.launcher.speech.EmotionSteering
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import com.prism.launcher.speech.engines.ChatterboxEngine
import com.prism.launcher.speech.engines.CsmEngine
import com.prism.launcher.speech.engines.DiaEngine
import com.prism.launcher.speech.engines.F5Engine
import com.prism.launcher.speech.engines.MatchaEngine
import com.prism.launcher.speech.engines.MeloEngine
import com.prism.launcher.speech.engines.OrpheusEngine
import com.prism.launcher.speech.engines.OuteTtsEngine
import com.prism.launcher.speech.engines.QwenTtsEngine
import com.prism.launcher.speech.engines.SherpaKokoroEngine
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Runs every engine against real downloaded models, when PRISM_TTS_MODELS points at a folder of
 * them (one sub-folder per engine, laid out as Prism installs them). Writes WAVs beside them for a
 * listener (or a speech recogniser) to check. Skipped otherwise; it never touches Prism's data folder.
 * PRISM_TTS_ONLY limits it to a comma-separated list of engines.
 */
class SpeechEngineProbeTest {

    private val line = "In 2019, Jasper read forty-two pages aloud. It sounded wonderful!"

    private fun probe(name: String, open: (File) -> PcmSpeech?, voice: String?, emotion: String? = null) {
        val root = System.getenv("PRISM_TTS_MODELS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val only = System.getenv("PRISM_TTS_ONLY")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        if (only != null && name !in only) return
        val dir = File(root, name).takeIf { it.isDirectory } ?: return
        val started = System.currentTimeMillis()
        val engine = assertNotNull(open(dir), "$name did not open")
        val opened = System.currentTimeMillis()
        val feeling = emotion?.let { id -> EmotionSteering.ALL.first { it.id == id } }
        val clip = assertNotNull(
            if (feeling != null && engine.performsEmotion) engine.synthesizeFeeling(line, voice, 1f, feeling) else engine.synthesizeToPcm(line, voice, 1f),
            "$name rendered nothing",
        )
        engine.release()
        val seconds = clip.samples.size.toDouble() / clip.sampleRate
        val rms = kotlin.math.sqrt(clip.samples.sumOf { (it * it).toDouble() } / clip.samples.size)
        println("PROBE $name: ${"%.2f".format(seconds)} s at ${clip.sampleRate} Hz, rms ${"%.3f".format(rms)}, open ${opened - started} ms, render ${System.currentTimeMillis() - opened} ms")
        File(root, "$name${if (feeling != null) "-" + feeling.id else ""}.wav").writeBytes(SpeechMeshWire.wav(clip.samples, clip.sampleRate))
        assertTrue(seconds in 1.5..30.0, "$name length $seconds s")
        assertTrue(rms > 0.005, "$name is silent")
    }

    @Test fun sherpa() = probe("sherpa", { SherpaKokoroEngine.open(it, 4, false) }, "af_heart")
    @Test fun melo() = probe("melo", { MeloEngine.open(it, 4, false) }, "0")
    @Test fun matcha() = probe("matcha", { MatchaEngine.open(it, 4, false) }, null)
    @Test fun qwen() = probe("qwen06", { QwenTtsEngine.open(it, 8, false) }, "ryan")
    @Test fun qwenAngry() = probe("qwen06", { QwenTtsEngine.open(it, 8, false) }, "ryan", "anger")
    @Test fun chatterbox() = probe("chatterbox", { ChatterboxEngine.open(it, 8, false) }, "default")
    @Test fun csm() = probe("csm", { CsmEngine.open(it, 8, false) }, "0")
    @Test fun outetts() = probe("outetts", { OuteTtsEngine.open(it, 8, false) }, null)
    @Test fun orpheus() = probe("orpheus", { OrpheusEngine.open(it, 8, false) }, "tara")
    @Test fun f5() = probe("f5", { F5Engine.open(it, 8, false) }, null)
    @Test fun dia() = probe("dia", { DiaEngine.open(it, 8, false) }, "S1")
}
