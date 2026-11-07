package com.prism.core

import com.prism.launcher.speech.ClonedVoices
import com.prism.launcher.speech.KokoroVoices
import com.prism.launcher.speech.OpenVoiceEngine
import com.prism.launcher.speech.SpeechMeshWire
import com.prism.launcher.speech.engines.AudioMath
import com.prism.launcher.speech.engines.CloneAwareSpeech
import com.prism.launcher.speech.engines.KittenEngine
import com.prism.launcher.speech.engines.OrtKit
import com.prism.launcher.speech.engines.QwenTtsEngine
import com.prism.launcher.speech.engines.SherpaKokoroEngine
import com.prism.launcher.speech.engines.SpeechChunks
import com.prism.launcher.speech.engines.SpeechEngineCatalog
import java.io.File
import kotlin.math.sqrt
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Cloned voices through engines other than Kokoro, against real models (PRISM_TTS_MODELS, as in
 * [SpeechEngineProbeTest]). Prism's data folder is a scratch directory for the whole test: the clone
 * is made there, never in the real one. The voice's likeness is measured with Qwen's own speaker
 * encoder: the output should sit far closer to the reference speaker than a built-in voice does.
 */
class CloneProbeTest {

    private lateinit var previousHost: PlatformHost
    private val scratch = File(System.getProperty("java.io.tmpdir"), "prism-clone-probe-${System.nanoTime()}")
    private val models = System.getenv("PRISM_TTS_MODELS")?.let(::File)?.takeIf { it.isDirectory }
    private val line = "In 2019, Jasper read forty-two pages aloud. It sounded wonderful!"

    @BeforeTest fun setUp() {
        previousHost = PrismPlatform.host
        // The pronunciation dictionary is read from the real data folder (never written) and copied in.
        val lexicon = com.prism.launcher.speech.KokoroInstall.lexiconFile()
        PrismPlatform.host = JvmHost(rootOverride = scratch)
        if (lexicon.isFile) lexicon.copyTo(com.prism.launcher.speech.KokoroInstall.lexiconFile().apply { parentFile?.mkdirs() }, overwrite = true)
    }

    @AfterTest fun tearDown() {
        PrismPlatform.host = previousHost
        scratch.deleteRecursively()
    }

    /** A clone of F5's English reference speaker (a woman), registered in the scratch data folder. */
    private fun makeClone(root: File): String {
        val wav = SpeechMeshWire.decodeWav(File(root, "f5/basic_ref_en.wav").readBytes())!!
        val id = ClonedVoices.ID_PREFIX + "probe0001"
        ClonedVoices.writeRef(id, SpeechChunks.resample(wav.samples, wav.sampleRate, 22_050))
        ClonedVoices.writeRegistry(listOf(ClonedVoices.Entry(id, "Probe", KokoroVoices.Language.AMERICAN_ENGLISH, null,
            KokoroVoices.Gender.FEMALE, "af_heart", 200f)))
        return id
    }

    private fun embed(qwen: File, samples: FloatArray, rate: Int): FloatArray {
        val basis = KittenEngine.readNpy(File(qwen, "mel_basis.npy").readBytes())!!
        val mel = AudioMath.logMel(SpeechChunks.resample(samples, rate, 24_000), 1024, 256, basis)
        val flat = FloatArray(mel.size * 128).also { o -> mel.forEachIndexed { t, r -> r.copyInto(o, t * 128) } }
        OrtKit.session(File(qwen, "speaker_encoder.onnx"), 4).use { s ->
            OrtKit.floats(flat, 1, mel.size.toLong(), 128).use { t -> s.run(mapOf(s.inputNames.first() to t)).use { return OrtKit.read(it.get(0)) } }
        }
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        var d = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return d / sqrt(na * nb)
    }

    @Test
    fun `qwen speaks a cloned voice natively`() {
        val root = models ?: return
        val qwen = File(root, "qwen06").takeIf { File(it, "speaker_encoder.onnx").isFile } ?: return
        val id = makeClone(root)
        val engine = assertNotNull(QwenTtsEngine.open(qwen, 8, false))
        assertTrue(engine.clonesNatively(id))
        val cloned = assertNotNull(engine.synthesizeToPcm(line, id, 1f))
        val ryan = assertNotNull(engine.synthesizeToPcm(line, "ryan", 1f))
        engine.release()
        File(root, "qwen06-clone.wav").writeBytes(SpeechMeshWire.wav(cloned.samples, cloned.sampleRate))
        val ref = ClonedVoices.refFor(id)!!
        val target = embed(qwen, ref, 22_050)
        val toClone = cosine(target, embed(qwen, cloned.samples, cloned.sampleRate))
        val toRyan = cosine(target, embed(qwen, ryan.samples, ryan.sampleRate))
        println("CLONE qwen: similarity to the reference ${"%.3f".format(toClone)}, Ryan's ${"%.3f".format(toRyan)}")
        // Raw embeddings of any two voices sit close together; the clone only has to be nearer.
        // (Centred over a dozen voices it scored +0.66 against Ryan's +0.35; F5 cloning natively, +0.83.)
        assertTrue(toClone > toRyan, "the clone does not sound like the reference")
    }

    @Test
    fun `an engine that cannot clone speaks the clone through the converter`() {
        val root = models ?: return
        val qwen = File(root, "qwen06").takeIf { File(it, "speaker_encoder.onnx").isFile } ?: return
        val sherpaDir = File(root, "sherpa").takeIf { it.isDirectory } ?: return
        val id = makeClone(root)
        // OpenVoice's converter, fetched into the scratch folder.
        assertTrue(OpenVoiceEngine.ensureInstalled { _, _, _ -> } == null, "could not fetch OpenVoice")
        val sherpa = SpeechEngineCatalog.find("sherpa")!!
        val speech = CloneAwareSpeech(assertNotNull(SherpaKokoroEngine.open(sherpaDir, 4, false)), sherpa)
        // The bridge picks the base voice from the installed engine's list; with no store install
        // here it falls back to the engine's own speakers through the clone's base voice id.
        val cloned = assertNotNull(speech.synthesizeToPcm(line, id, 1f))
        val plain = assertNotNull(speech.synthesizeToPcm(line, "am_michael", 1f))
        speech.release()
        File(root, "sherpa-clone.wav").writeBytes(SpeechMeshWire.wav(cloned.samples, cloned.sampleRate))
        val target = embed(qwen, ClonedVoices.refFor(id)!!, 22_050)
        val toClone = cosine(target, embed(qwen, cloned.samples, cloned.sampleRate))
        val toPlain = cosine(target, embed(qwen, plain.samples, plain.sampleRate))
        println("CLONE sherpa via converter: similarity ${"%.3f".format(toClone)}, plain voice's ${"%.3f".format(toPlain)}")
        assertTrue(toClone > toPlain, "conversion did not move the voice towards the clone")
    }
}
