package com.prism.launcher.speech

import com.prism.core.PrismPlatform
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The two voices Prism ships by name, as voices of their own.
 *
 * Each is a [ClonedVoices] entry like any voice made in the cloning studio: a reference recording,
 * a measured pitch, and a published voice that supplies the words. That is what makes them work on
 * every engine. A cloning engine (Qwen3-TTS, Chatterbox, F5, Pocket) speaks the recording directly;
 * Kokoro speaks through the published voice and a clone's pitch; every other engine is re-voiced
 * towards the recording. None of them is an alias of another voice.
 *
 * The recordings are excerpted from the two passages the user supplied, at
 * [VoiceConverter.RATE] mono, and are packaged as raw PCM16 resources. [install] writes them into
 * the clone registry once, so the pickers and every engine see ordinary clones afterwards.
 */
object CharacterVoices {

    private const val TAG = "PrismSpeech"

    data class Voice(
        val id: String,
        val name: String,
        /** What this voice is, for the picker and for anything that writes dialogue for it. */
        val description: String,
        /** The packaged reference: mono PCM16 at [VoiceConverter.RATE], no header. */
        val reference: String,
        /** The published voice that supplies the words and the phrasing. */
        val baseVoiceId: String,
        val language: KokoroVoices.Language,
        /**
         * Median F0 of the recording, or 0 for unknown.
         *
         * Unknown on purpose, for these two: their references are excerpts of a mixed song, and
         * every estimate taken from one lands on the bass line or on a harmonic rather than on the
         * singer. 0 makes [VoicePitch.match] leave the published voice in its own register instead
         * of moving it to a measured wrong one, and the engines that reproduce the timbre (every
         * cloning engine) never consult this number at all.
         */
        val pitchHz: Float = 0f,
    )

    /** Bright, silky and playful: light and sweet, with a smile you can hear. */
    val SADIE_LANE = Voice(
        id = "xc_sadie_lane",
        name = "Sadie Lane",
        description = "Bright, silky and playful. A light, sweet tone with crisp diction and a " +
            "slightly breathy edge, conversational and teasing rather than theatrical, with " +
            "delicate runs and a bright upper register that keeps its warmth down low.",
        reference = "voices/sadie_lane.ref",
        baseVoiceId = "af_bella",
        language = KokoroVoices.Language.AMERICAN_ENGLISH,
    )

    /** Low, soft and breathy: less like singing to a room than telling one person a secret. */
    val MARLOW_QUINN = Voice(
        id = "xc_marlow_quinn",
        name = "Marlow Quinn",
        description = "Low, soft and breathy. A warm low-to-mid register, relaxed phrasing and very " +
            "little projection, close to a whisper without losing pitch, with subtle vocal fry " +
            "and a restrained vibrato.",
        reference = "voices/marlow_quinn.ref",
        baseVoiceId = "af_nicole",
        language = KokoroVoices.Language.AMERICAN_ENGLISH,
    )

    val ALL: List<Voice> = listOf(SADIE_LANE, MARLOW_QUINN)

    fun find(id: String?): Voice? = id?.let { wanted -> ALL.firstOrNull { it.id == wanted } }

    /** The packaged recording for [voice], or null when this build does not carry it. */
    internal fun samples(voice: Voice): FloatArray? {
        val bytes = CharacterVoices::class.java.getResourceAsStream("/" + voice.reference)
            ?.use { it.readBytes() } ?: return null
        if (bytes.size < 2_000) return null
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
    }

    /**
     * Registers both voices as clones, once.
     *
     * Called from [ClonedVoices] before it reads the registry, so every path that lists voices --
     * a picker, a podcast, a call -- sees them without any feature having to ask first. Idempotent
     * and safe to call from several threads: a voice already in the registry is left alone, so a
     * user's own edits to it (a different base voice, a renamed entry) survive an app update.
     */
    @Volatile private var installed = false

    @Synchronized
    fun install() {
        if (installed) return
        installed = true
        runCatching {
            val recordings = ALL.mapNotNull { voice -> samples(voice)?.let { voice to it } }
            if (recordings.isEmpty()) {
                PrismPlatform.log.warn(TAG, "The bundled voices are missing from this build")
                return
            }
            val entries = ClonedVoices.all().toMutableList()
            var added = false
            recordings.forEach { (voice, samples) ->
                val existing = entries.indexOfFirst { it.id == voice.id }
                if (existing >= 0) {
                    // Pitch is derived from the recording rather than chosen by the user, so a value
                    // an earlier build measured through the backing track is corrected here. Their
                    // name and their choice of base voice are left alone.
                    if (entries[existing].pitchHz != voice.pitchHz) {
                        entries[existing] = entries[existing].copy(pitchHz = voice.pitchHz)
                        added = true
                    }
                    return@forEach
                }
                ClonedVoices.writeRef(voice.id, samples)
                entries += ClonedVoices.Entry(
                    id = voice.id,
                    displayName = voice.name,
                    language = voice.language,
                    customLanguage = null,
                    gender = KokoroVoices.Gender.FEMALE,
                    baseVoiceId = voice.baseVoiceId,
                    pitchHz = voice.pitchHz,
                )
                added = true
            }
            if (added) {
                ClonedVoices.writeRegistry(entries)
                PrismPlatform.log.info(
                    TAG,
                    "Installed " + recordings.joinToString { it.first.name } + " as built-in voices",
                )
            }
        }.onFailure { PrismPlatform.log.warn(TAG, "Could not install the built-in voices: ${it.message}") }
    }

    /**
     * Makes sure both voices can actually speak before a call needs them to.
     *
     * Each is spoken through a published Kokoro voice that most devices have never fetched, and
     * the first time one was missing the user met it as "the af_nicole voice has not been
     * downloaded" in the middle of a call. Half a megabyte each, so they are fetched at startup on
     * the background thread that already runs [install]; a failure is logged and costs nothing,
     * because the renderer fetches again when the voice is actually used.
     */
    fun warmBaseVoices() {
        ALL.forEach { voice ->
            runCatching { ClonedVoices.ensureBaseVoice(voice.id) }
                .onSuccess { if (it == null) {
                    PrismPlatform.log.warn(TAG, "${voice.name} has no published voice on this device yet")
                } }
        }
    }
}
