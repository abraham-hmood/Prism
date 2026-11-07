package com.prism.launcher.speech.engines

import com.prism.core.PrismPlatform
import com.prism.launcher.speech.CloneEngine
import com.prism.launcher.speech.CloneEngines
import com.prism.launcher.speech.ClonedVoices
import com.prism.launcher.speech.VoiceCatalog
import com.prism.launcher.speech.VoiceReferences
import com.prism.launcher.speech.EmotionSteering
import com.prism.launcher.speech.OpenVoiceEngine
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import com.prism.launcher.speech.VoicePitch
import kotlin.math.pow

/**
 * Every voice cloned in Prism's cloning studio, in every speech engine.
 *
 * An engine that can take a voice from a recording does it itself ([PcmSpeech.clonesNatively]:
 * Chatterbox, Qwen3-TTS, F5-TTS). Every other engine speaks a clone the way Kokoro always has: it
 * says the words in its own closest voice -- the clone's own base voice where the engine has it
 * (Sherpa's Kokoro pack does), else one of the clone's gender -- with the pitch moved to the
 * speaker's, and the active voice converter (OpenVoice, kNN-VC, Seed-VC ...) re-voices that as the
 * recorded speaker. The engine keeps its delivery; the voice becomes the clone's.
 */
object CloneBridge {

    private const val TAG = "PrismSpeech"

    /** The engine voice a voice of [female] and [base] is spoken through in [engine] before conversion. */
    fun baseVoice(engine: SpeechEngineCatalog.Engine, female: Boolean?, base: String?): String? {
        val voices = SpeechEngineStore.ownVoices(engine)
        if (voices.isEmpty()) return null
        base?.let { b -> voices.firstOrNull { it.id == b }?.let { return it.id } }
        return (voices.firstOrNull { it.female == female && it.language.startsWith("English") }
            ?: voices.firstOrNull { it.female == female }
            ?: voices.firstOrNull { it.language.startsWith("English") }
            ?: voices.first()).id
    }

    /** [text] in the voice behind [ref] through [pcm], which cannot take that voice by itself. */
    fun speak(
        pcm: PcmSpeech, engine: SpeechEngineCatalog.Engine, ref: VoiceReferences.Reference,
        text: String, speed: Float, emotion: EmotionSteering.Emotion?,
    ): SpeechMeshWire.Clip? {
        val base = baseVoice(engine, ref.female, ref.baseVoiceId)
        val spoken = (if (emotion != null && pcm.performsEmotion) pcm.synthesizeFeeling(text, base, speed, emotion)
        else pcm.synthesizeToPcm(text, base, speed)) ?: return null
        val converter: CloneEngine = when {
            CloneEngines.active() is CloneEngine.ReferenceSpeechEngine -> OpenVoiceEngine
            else -> CloneEngines.active()
        }
        if (!converter.isInstalled()) {
            PrismPlatform.log.warn(TAG, "${converter.label} is not installed, so the voice is spoken in ${engine.name}'s $base")
            return spoken
        }
        var source = spoken.samples
        if (converter.preservesPitch && ref.pitchHz > 0f) {
            val lift = emotion?.profile?.pitch ?: 0.0
            source = VoicePitch.match(source, spoken.sampleRate, ref.pitchHz * 2.0.pow(lift / 12.0).toFloat())
        }
        return runCatching { converter.convert(ref.key, source, spoken.sampleRate, ref.samples) }
            .onFailure { PrismPlatform.log.error(TAG, "Could not re-voice ${engine.name}", it) }
            .getOrNull()?.let { SpeechMeshWire.Clip(it.samples, it.sampleRate) } ?: spoken
    }
}

/**
 * An engine that speaks every voice in [VoiceCatalog]: its own directly (their engine prefix taken
 * off), a cloned voice or another engine's voice from its recording -- natively where the engine can
 * ([PcmSpeech.clonesNatively]), otherwise through [CloneBridge]. What [SpeechEngineStore.open] hands out.
 */
class CloneAwareSpeech(private val inner: PcmSpeech, private val engine: SpeechEngineCatalog.Engine) : PcmSpeech {
    override val engineId: String get() = inner.engineId
    override val performsEmotion: Boolean get() = inner.performsEmotion

    private sealed interface Route
    private data class Own(val id: String?) : Route
    private data class Native(val id: String) : Route
    private data class Bridge(val ref: VoiceReferences.Reference) : Route

    private fun route(voiceId: String?): Route {
        if (voiceId.isNullOrBlank()) return Own(voiceId)
        VoiceCatalog.nativeId(voiceId, engine)?.let { if (!ClonedVoices.isCloned(voiceId)) return Own(it) }
        if (inner.clonesNatively(voiceId)) return Native(voiceId)
        val ref = VoiceReferences.reference(voiceId) ?: return Own(null)
        return Bridge(ref)
    }

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? = when (val r = route(voiceId)) {
        is Own -> inner.synthesizeToPcm(text, r.id, speed)
        is Native -> inner.synthesizeToPcm(text, r.id, speed)
        is Bridge -> CloneBridge.speak(inner, engine, r.ref, text, speed, null)
    }

    override fun synthesizeFeeling(text: String, voiceId: String?, speed: Float, emotion: EmotionSteering.Emotion?): SpeechMeshWire.Clip? = when (val r = route(voiceId)) {
        is Own -> inner.synthesizeFeeling(text, r.id, speed, emotion)
        is Native -> inner.synthesizeFeeling(text, r.id, speed, emotion)
        is Bridge -> CloneBridge.speak(inner, engine, r.ref, text, speed, emotion)
    }

    override fun clonesNatively(voiceId: String): Boolean = true
    override fun release() = inner.release()
}
