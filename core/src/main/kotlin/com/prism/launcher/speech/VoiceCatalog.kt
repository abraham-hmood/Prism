package com.prism.launcher.speech

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.speech.engines.CloneAwareSpeech
import com.prism.launcher.speech.engines.SpeechChunks
import com.prism.launcher.speech.engines.SpeechEngineCatalog
import com.prism.launcher.speech.engines.SpeechEngineStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * Every voice Prism has, from every engine, as one list -- so any of them can be chosen anywhere and
 * spoken by whichever engine is active.
 *
 * Ids: Kokoro's voices keep their own ids (`af_heart`), every other engine's are `engine:voice`
 * (`qwen3-tts:ryan`, `kitten:Bella`), and cloned voices keep theirs (`xc_…`). The active engine speaks
 * its own voices directly; a voice that belongs to another engine is spoken the way a cloned voice
 * is ([VoiceReferences]): from a short recording of it, made once by its own engine.
 */
object VoiceCatalog {

    data class Entry(
        val id: String,
        val name: String,
        val language: String,
        val female: Boolean?,
        val engineId: String,
        val cloned: Boolean = false,
        /** Set for a voice Prism ships by name rather than one an engine published. */
        val character: Boolean = false,
        /** The voice in its own words, for a picker that has room to say more than a name. */
        val description: String? = null,
    ) {
        val engineName: String get() = when {
            cloned -> "Cloned"
            character -> "Prism"
            else -> SpeechEngineCatalog.find(engineId)?.name ?: engineId
        }
        val label: String get() = buildString {
            append(name).append(" · ").append(engineName)
            if (language.isNotBlank()) append(" · ").append(language)
            female?.let { append(if (it) " · female" else " · male") }
        }
    }

    fun all(): List<Entry> {
        val out = ArrayList<Entry>()
        runCatching {
            ClonedVoices.all().forEach { clone ->
                // Prism's two built-in voices are clones too; the only difference is that they
                // have a description and are named as Prism's rather than as the user's.
                val named = CharacterVoices.find(clone.id)
                out += Entry(
                    clone.id, clone.displayName, clone.languageDisplay,
                    clone.gender == KokoroVoices.Gender.FEMALE, "clone", cloned = true,
                    character = named != null, description = named?.description,
                )
            }
        }
        KokoroVoices.ALL.forEach { out += Entry(it.id, it.displayName, it.language.display, it.gender == KokoroVoices.Gender.FEMALE, "kokoro") }
        for (engine in SpeechEngineCatalog.ADDITIONAL) {
            // Sherpa's Kokoro pack speaks Kokoro's own voices: they are already listed under Kokoro.
            if (engine.runtime == SpeechEngineCatalog.Runtime.SHERPA) continue
            runCatching { SpeechEngineStore.ownVoices(engine) }.getOrDefault(engine.voices).forEach { v ->
                out += Entry("${engine.id}:${v.id}", v.label, v.language, v.female, engine.id)
            }
        }
        return out
    }

    fun find(id: String): Entry? = all().firstOrNull { it.id == id }

    /**
     * Which engine [id] belongs to: "kokoro", an engine id, or "clone".
     *
     * A named voice belongs to Kokoro because that is the voice it is made of and the one other
     * engines borrow a recording of; it is not a voice of its own until something speaks it.
     */
    fun owner(id: String): String = when {
        ClonedVoices.isCloned(id) -> "clone"
        id.contains(':') -> id.substringBefore(':')
        else -> "kokoro"
    }

    /**
     * [id] as [engine]'s own voice id, or null when it belongs elsewhere. Sherpa's Kokoro pack
     * counts Kokoro's ids as its own.
     */
    fun nativeId(id: String, engine: SpeechEngineCatalog.Engine): String? {
        val own = owner(id)
        return when {
            own == engine.id -> if (own == "kokoro") id else id.substringAfter(':')
            own == "kokoro" && engine.runtime == SpeechEngineCatalog.Runtime.SHERPA -> id
            // A bare id an engine's own picker stored before voices were merged.
            own == "kokoro" && KokoroVoices.find(id) == null && engine.id != "kokoro" -> id
            else -> null
        }
    }

    /** The active engine's own voices, for places that pick one at random (a game's enemies). */
    fun ofActive(): List<Entry> {
        val active = SpeechEngineStore.active()
        return all().filter { !it.cloned && nativeId(it.id, active) != null }
    }
}

/**
 * The recording a voice is spoken from when the active engine cannot speak it as its own: a cloned
 * voice's own recording, or -- for another engine's built-in voice -- a short passage that engine
 * reads once, kept beside the clones. With it, Qwen3-TTS, Chatterbox and F5 take the voice directly;
 * every other engine is re-voiced towards it by the voice converter.
 */
object VoiceReferences {

    const val RATE = 22_050
    const val PASSAGE = "The quick brown fox jumped over the lazy dog, then rested for a while under the old oak tree by the river."

    class Reference(val key: String, val samples: FloatArray, val text: String?, val female: Boolean?, val pitchHz: Float, val baseVoiceId: String?)

    private val cache = ConcurrentHashMap<String, Reference>()

    /** True when [id] must be spoken from a recording by [engine]: a clone, or another engine's voice. */
    fun needed(id: String, engine: SpeechEngineCatalog.Engine): Boolean =
        id.isNotBlank() && (ClonedVoices.isCloned(id) || VoiceCatalog.nativeId(id, engine) == null)

    /** A file- and cache-safe key for [id]. */
    fun key(id: String): String = if (ClonedVoices.isCloned(id)) id else "vr_" + id.replace(Regex("[^A-Za-z0-9_-]"), "_")

    fun reference(id: String): Reference? {
        cache[id]?.let { return it }
        val made = if (ClonedVoices.isCloned(id)) {
            val clone = ClonedVoices.find(id) ?: return null
            val ref = ClonedVoices.refFor(id) ?: return null
            Reference(id, ref, ClonedVoices.cachedText(id, "transcript"), clone.gender == KokoroVoices.Gender.FEMALE, clone.pitchHz, clone.baseVoiceId)
        } else foreign(id)
        made?.let { cache[id] = it }
        return made
    }

    private fun file(key: String) = File(KokoroInstall.voicesDir(), "$key.ref")

    /** Another engine's built-in voice reading [PASSAGE], made once by that engine and kept. */
    private fun foreign(id: String): Reference? {
        val entry = VoiceCatalog.find(id)
        val key = key(id)
        val f = file(key)
        val samples = if (f.isFile && f.length() > 2) {
            val shorts = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
        } else render(id)?.also { s ->
            KokoroInstall.voicesDir().mkdirs()
            val b = ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            s.forEach { b.putShort((it * 32767f).toInt().coerceIn(-32768, 32767).toShort()) }
            f.writeBytes(b.array())
        } ?: return null
        val pitch = runCatching { VoicePitch.medianPitch(samples, RATE) }.getOrDefault(0f)
        return Reference(key, samples, PASSAGE, entry?.female, pitch, if (VoiceCatalog.owner(id) == "kokoro") id else null)
    }

    /** The passage in [id]'s voice, by the engine it belongs to (when that engine is installed). */
    private fun render(id: String): FloatArray? {
        val owner = VoiceCatalog.owner(id)
        val engine = SpeechEngineCatalog.find(owner) ?: return null
        if (owner == "kokoro" && !KokoroInstall.isVoiceInstalled(id)) KokoroInstall.downloadVoice(id)
        val speech = SpeechEngineStore.open(engine) ?: run {
            PrismPlatform.log.warn("PrismSpeech", "${engine.name} is not installed, so its voice $id cannot be lent to another engine")
            return null
        }
        return try {
            val raw = (speech as? CloneAwareSpeech)?.synthesizeToPcm(PASSAGE, id, 1f) ?: speech.synthesizeToPcm(PASSAGE, id, 1f) ?: return null
            SpeechChunks.resample(raw.samples, raw.sampleRate, RATE)
        } finally {
            speech.release()
        }
    }
}

/**
 * The active speech engine, opened once and kept, for everything that renders speech to audio rather
 * than playing it: VideoCraft and AudioCraft narration, call greetings, and the rest. Reopened when
 * the active engine or its settings change ([PrismSpeaker.invalidate]).
 */
object ActiveSpeech {

    private var open: Pair<String, PcmSpeech>? = null

    @Synchronized
    fun get(): PcmSpeech? {
        val active = SpeechEngineStore.active()
        val key = active.id + "|" + PrismSettings.getLocalAudioModelPath()
        open?.let { (k, s) -> if (k == key) return s; s.release(); open = null }
        val speech = SpeechEngineStore.open(active) ?: return null
        open = key to speech
        return speech
    }

    @Synchronized
    fun release() { open?.second?.release(); open = null }

    /** [text] in [voiceId] (any voice from [VoiceCatalog]; blank for Sam's), or null when nothing can speak. */
    fun render(text: String, voiceId: String?, speed: Float = PrismSettings.getKokoroSpeed()): SpeechMeshWire.Clip? {
        val voice = voiceId?.takeIf { it.isNotBlank() } ?: PrismSpeaker.voiceFor(PrismSettings.VOICE_SPEAKER_SAM)
        if (VoiceCatalog.owner(voice) == "kokoro" && SpeechEngineStore.active().id == "kokoro") VoiceChoices.ensureInstalled(voice)
        val speech = get() ?: return null
        val emotion = EmotionSteering.segments(text).firstOrNull()?.first
        val clean = EmotionSteering.strip(text)
        return synchronized(this) {
            if (speech.performsEmotion && emotion != null) speech.synthesizeFeeling(clean, voice, speed, emotion)
            else speech.synthesizeToPcm(if (speech.engineId == "kokoro") text else clean, voice, speed)
        }
    }
}
