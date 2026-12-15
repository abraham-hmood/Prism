package com.prism.launcher.speech

import com.prism.core.PrismPlatform

/**
 * An engine that renders text to audio without playing it -- what every local TTS engine Prism runs
 * can do, and what podcasts, the mesh server and [PcmTtsEngine] need.
 */
interface PcmSpeech {
    /** The [com.prism.launcher.speech.engines.SpeechEngineCatalog] id: "kokoro", "kitten", "piper". */
    val engineId: String
    fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip?

    /**
     * True for a model that performs emotion itself -- from an instruction (Qwen3-TTS), an intensity
     * (Chatterbox) or its own sound tags (Orpheus, Dia) -- and so takes the emotion, not the audio
     * shaped afterwards.
     */
    val performsEmotion: Boolean get() = false

    /** [text] spoken with [emotion]; the plain rendering for an engine that cannot act it. */
    fun synthesizeFeeling(text: String, voiceId: String?, speed: Float, emotion: EmotionSteering.Emotion?): SpeechMeshWire.Clip? =
        synthesizeToPcm(text, voiceId, speed)

    /**
     * True when this engine can speak in [voiceId] -- a voice cloned in Prism's cloning studio --
     * from the clone's recording itself (Chatterbox's speech encoder, Qwen3-TTS's speaker encoder,
     * F5's reference). Other engines speak a cloned voice through
     * [com.prism.launcher.speech.engines.CloneBridge]: their own closest voice, re-voiced by the
     * active voice converter.
     */
    fun clonesNatively(voiceId: String): Boolean = false

    fun release()
}

/**
 * Turns any [PcmSpeech] into a [TtsEngine] that speaks: sentence by sentence, rendering the next
 * while the last plays, with emotion indicators honoured (acoustically -- see
 * [EmotionSteering.acoustic] -- for engines without a style vector to steer) and breaths in the pauses
 * when the engine's breathing switch is on.
 */
class PcmTtsEngine(private val pcm: PcmSpeech, override val displayName: String) : TtsEngine {

    @Volatile private var generation = 0

    override fun isReady(): Boolean = true

    override fun speak(text: String, voiceId: String?, speed: Float, localeTag: String?, onDone: (String?) -> Unit) {
        val mine = ++generation
        val requestedAt = System.currentTimeMillis()
        Thread({ com.prism.core.ThermalPacer.job {
            var problem: String? = null
            var firstAudio = true
            val engine = com.prism.launcher.speech.engines.SpeechEngineCatalog.find(pcm.engineId)
            val breathing = engine?.let { com.prism.launcher.speech.engines.SpeechEngineStore.flag(it, "breathing") } == true
            val steering = engine?.let {
                val store = com.prism.launcher.speech.engines.SpeechEngineStore
                store.flag(it, "pso") || store.flag(it, "gd")
            } == true
            for ((index, part) in pieces(text).withIndex()) {
                if (mine != generation) return@Thread
                val (emotion, words) = part
                val clean = EmotionSteering.strip(words)
                // An engine that acts emotions gets the emotion itself; the rest are shaped afterwards.
                val clip = runCatching {
                    if (pcm.performsEmotion) pcm.synthesizeFeeling(clean, voiceId, speed, emotion) else pcm.synthesizeToPcm(clean, voiceId, speed)
                }.onFailure { PrismPlatform.log.error("PrismSpeech", "${pcm.engineId} could not render a line", it) }.getOrNull() ?: continue
                var samples = clip.samples
                if (emotion != null && steering) samples = EmotionSteering.acoustic(samples, clip.sampleRate, emotion)
                if (breathing) {
                    samples = Breath.fillPauses(samples, clip.sampleRate)
                    if (index > 0) samples = Breath.inhale(clip.sampleRate, 420, Breath.levelFor(samples)) + samples
                }
                if (firstAudio) {
                    firstAudio = false
                    PrismPlatform.log.info(
                        "PrismSpeech",
                        "${pcm.engineId}: first audio after " +
                            "${System.currentTimeMillis() - requestedAt}ms for ${clean.length} characters",
                    )
                }
                problem = PrismPlatform.audio.play(samples, clip.sampleRate) { mine != generation }
                if (problem != null) break
            }
            if (mine == generation) PrismPlatform.main.post { onDone(problem) }
        } }, "prism-tts-speak").apply { isDaemon = true; start() }
    }

    /** Sentences, each with the emotion the text marked it with (carried until the next mark). */
    private fun pieces(text: String): List<Pair<EmotionSteering.Emotion?, String>> =
        EmotionSteering.segments(text).ifEmpty { listOf(null to text) }.flatMap { (emotion, words) ->
            words.split(Regex("(?<=[.!?;])\\s+")).filter { it.isNotBlank() }.map { emotion to it }
        }

    override fun stop() {
        generation++
        runCatching { PrismPlatform.audio.stop() }
    }

    override fun release() {
        stop()
        pcm.release()
    }
}

/** The pronunciation as espeak writes it, from misaki's -- what Kitten and Piper were trained on. */
object EspeakIpa {
    private val REPLACE = listOf(
        "ʤ" to "dʒ", "ʧ" to "tʃ", "A" to "eɪ", "I" to "aɪ", "O" to "oʊ", "W" to "aʊ", "Y" to "ɔɪ",
        "ᵊ" to "ə", "əɹ" to "ɚ", "ɜɹ" to "ɜː", "Q" to "əʊ",
    )

    fun fromMisaki(ipa: String): String {
        var out = ipa
        REPLACE.forEach { (a, b) -> out = out.replace(a, b) }
        return out
    }

    /** English text as espeak-style IPA, through Prism's own phonemiser (numbers and names included). */
    fun english(text: String): String? = misaki(text)?.let { fromMisaki(it) }

    /** English text as misaki's IPA, the form Kokoro and its Sherpa-ONNX pack were trained on. */
    fun misaki(text: String): String? {
        val phonemizer = cached ?: KokoroPhonemizer.load(KokoroInstall.lexiconFile())?.also { cached = it } ?: return null
        return phonemizer.phonemize(text)
    }

    @Volatile private var cached: KokoroPhonemizer? = null
}
