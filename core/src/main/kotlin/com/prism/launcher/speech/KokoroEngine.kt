package com.prism.launcher.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.pow

/**
 * Kokoro-82M, actually speaking.
 *
 * ## What a voice is, and why they were all identical before this existed
 *
 * A Kokoro voice is not a setting. It is a **style tensor**: 510 x 256 floats, one 256-value row per
 * possible utterance length, shipped as its own half-megabyte file per voice. The model takes that
 * vector as an input alongside the phonemes, and it is the entire difference between Heart and
 * Fenrir -- pitch, timbre, accent, the lot.
 *
 * Until this class existed, [PrismSpeaker] fell through to Android's own engine for the Kokoro path,
 * and a Kokoro voice id could only be used for the one thing that engine understands: a locale. So
 * every American voice was the system's single American voice and every Japanese voice its single
 * Japanese one. The voices were downloaded, correct, and read by nothing.
 *
 * ## The pipeline
 *
 * ```
 * text -> KokoroPhonemizer -> IPA -> KokoroTokenizer -> ids
 *                                                        \
 *                                voice file -> style row --> ONNX -> 24 kHz mono float -> AudioSink
 * ```
 *
 * The style ROW is chosen by token count: Kokoro was trained with a different style vector per
 * length, which is why the file is 510 rows rather than one. Using row 0 for everything -- the
 * obvious shortcut -- produces audio that is recognisably the right voice and badly paced.
 *
 * ## PHASE 100: what moving this to :core cost, and what it did not
 *
 * Nothing above changed. The phonemiser, the tokeniser, the style-row indexing and the ONNX call are
 * the same code on a phone and on a PC, because `ai.onnxruntime` is the same API in the Android AAR
 * and the JVM jar -- the coordinate differs, the classes do not.
 *
 * What changed is the last step. This class used to drive `android.media.AudioTrack` directly, with
 * about sixty lines of buffer sizing, blocking writes and playback-head polling. All of that is
 * platform work, so it moved behind [com.prism.core.AudioSink], and the hard-won lesson that made it
 * work -- that you must follow the playback POSITION rather than the write position, or the track is
 * released while the audio is still queued -- is now stated in the sink's contract and honoured by
 * both implementations rather than living in one of them.
 */
class KokoroEngine private constructor(
    private val session: OrtSession,
    private val environment: OrtEnvironment,
    private val tokenizer: KokoroTokenizer,
    private val phonemizer: KokoroPhonemizer,
    private val voicesDir: File,
) : TtsEngine, PcmSpeech {

    override val engineId: String = "kokoro"

    /** Kokoro speaks Prism's cloned voices itself, as it always has. */
    override fun clonesNatively(voiceId: String): Boolean = ClonedVoices.isCloned(voiceId)

    override val displayName: String get() = "Kokoro-82M"

    @Volatile
    private var generation = 0

    /** Style tensors are half a megabyte each and get re-read every sentence otherwise. */
    private val styleCache = HashMap<String, FloatArray>()

    override fun isReady(): Boolean = true

    override fun speak(
        text: String,
        voiceId: String?,
        speed: Float,
        // Ignored: a Kokoro voice IS its language, so a locale could only contradict the voice.
        localeTag: String?,
        onDone: (String?) -> Unit,
    ) {
        val voice = voiceId ?: com.prism.launcher.PrismSettings.KOKORO_DEFAULT_VOICE
        val mine = ++generation

        Thread({
            // Progressive speech: chunks are rendered while the previous one is still being
            // heard, so the delay between passing text and the first sound is one chunk's
            // synthesis rather than the whole utterance's. Was previously the SINGLE biggest
            // complaint about latency -- a paragraph was synthesised end to end, then played.
            val events = java.util.concurrent.LinkedBlockingQueue<Any?>(4)
            val producerErr = arrayOf<Throwable?>(null)

            Thread({
                try {
                    for ((index, chunk) in chunkTagged(text).withIndex()) {
                        if (mine != generation) return@Thread
                        val rendered = runCatching { render(chunk, voice, speed, first = index == 0) }
                            .getOrElse { producerErr[0] = it; events.put(DONE); return@Thread }
                        if (mine != generation) return@Thread
                        events.put(rendered ?: continue)
                    }
                } finally {
                    try { events.put(DONE) } catch (_: InterruptedException) {}
                }
            }, "kokoro-render").apply { isDaemon = true; start() }

            Thread({
                var failure: Throwable? = null
                var playbackProblem: String? = null
                try {
                    while (true) {
                        val event = events.take()
                        when (event) {
                            DONE -> break
                            is Rendered -> {
                                if (mine != generation) return@Thread
                                val problem = PrismPlatform.audio.play(
                                    samples = event.samples,
                                    sampleRate = event.sampleRate,
                                    cancelled = { mine != generation },
                                )
                                if (mine != generation) return@Thread
                                if (problem != null) {
                                    PrismPlatform.log.warn(
                                        TAG, "Kokoro produced audio but it did not play: " + problem,
                                    )
                                    playbackProblem = problem
                                    break
                                }
                            }
                        }
                    }
                } catch (_: InterruptedException) {
                }

                val reason = when {
                    playbackProblem != null -> playbackProblem
                    // The voice is passed through so a failure names the voice the user picked
                    // rather than describing the machinery behind it.
                    producerErr[0] != null -> explain(producerErr[0], voice)
                    else -> null
                }
                if (mine != generation) return@Thread
                if (reason != null) PrismPlatform.main.post { onDone(reason) } else {
                    PrismPlatform.main.post { onDone(null) }
                }
            }, "kokoro-play").apply { isDaemon = true; start() }
        }, "kokoro-speak").apply { isDaemon = true; start() }
    }

    /** A sentence, and the rate it must be played at -- 22.05 kHz when it has been re-voiced. */
    private data class Rendered(val samples: FloatArray, val sampleRate: Int)

    /** Wake marker: the renderer is done, whatever it produced. */
    private val DONE = Any()

    /**
     * Synthesises [text], re-voicing it when [voiceId] is a cloned voice.
     *
     * Order matters and is the same for every engine: Kokoro speaks through the published voice,
     * [VoicePitch.match] moves that audio's pitch onto the speaker's measured pitch (only for
     * engines that carry source pitch through), and the active [CloneEngine] re-voices the result.
     * A clone with only a style tensor is the old kind: it has no reference recording, so it is
     * spoken through OpenVoice -- the only engine that ever saw it -- and refusing would break
     * every voice saved before reference recordings existed.
     */
    private fun render(text: String, voiceId: String, speed: Float, first: Boolean = true): Rendered {
        val rendered = renderVoice(text, voiceId, speed)
        if (!PrismSettings.getKokoroBreathing()) return rendered
        // Breaths in the pauses inside the line, and one before it when it continues a reading --
        // the gap between two chunks is where a speaker breathes in.
        var samples = Breath.fillPauses(rendered.samples, rendered.sampleRate)
        if (!first) {
            val gap = FloatArray(rendered.sampleRate * 6 / 100)
            val breath = Breath.inhale(rendered.sampleRate, 420, Breath.levelFor(samples), seed = text.hashCode().toLong())
            samples = gap + breath + gap + samples
        }
        return Rendered(samples, rendered.sampleRate)
    }

    private fun renderVoice(text: String, voiceId: String, speed: Float): Rendered {
        val clone = ClonedVoices.find(voiceId)
        // A new clone speaks through a published voice, which is fetched here if this device does
        // not have it yet -- the alternative was a picked voice failing with the name of a voice
        // the user never chose. A legacy clone has its own tensor on disk and needs none.
        val styleVoice = when {
            clone == null -> voiceId
            clone.baseVoiceId.isNullOrBlank() -> voiceId
            else -> ClonedVoices.ensureBaseVoice(voiceId)
                ?: ClonedVoices.standInBaseVoice(voiceId)
                ?: throw IllegalStateException(ClonedVoices.unavailableReason(voiceId))
        }
        val method = EmotionSteering.method()

        // A ReferenceSpeechEngine (Pocket TTS) speaks the text itself, directly in the clone's
        // recorded voice; Kokoro is bypassed entirely, so its phrasing and pitch contours do not
        // overwrite those of the recorded speaker. A legacy tensor-only clone has no reference,
        // and falls through to being spoken through OpenVoice below.
        if (clone != null) {
            val direct = ClonedVoices.refFor(clone.id)?.let {
                val active = CloneEngines.active()
                if (active is CloneEngine.ReferenceSpeechEngine) active to it else null
            }
            if (direct != null) {
                val (engine, reference) = direct
                // No style vector exists on this path to steer, so each marked part is spoken in the
                // recorded voice and given its emotion acoustically: pitch, pace, loudness, brightness
                // and, for a yelled emotion, the strain of shouting.
                var rate = 0
                val parts = EmotionSteering.segments(text).ifEmpty { listOf(null to text) }.mapNotNull { (emotion, words) ->
                    val spoken = EmotionSteering.strip(words)
                    if (spoken.isBlank()) return@mapNotNull null
                    val clip = engine.speakReference(spoken, clone.id, reference)
                    rate = clip.sampleRate
                    if (emotion != null && method != EmotionSteering.Method.NONE) EmotionSteering.acoustic(clip.samples, clip.sampleRate, emotion)
                    else clip.samples
                }
                return Rendered(join(parts), if (rate > 0) rate else SAMPLE_RATE)
            }
        }

        if (clone == null) return Rendered(synthesizeFeeling(text, styleVoice, speed), SAMPLE_RATE)

        val reference = ClonedVoices.refFor(clone.id)
        val engine = if (reference == null) {
            if (CloneEngines.active().id != OpenVoiceEngine.id) {
                PrismPlatform.log.info(
                    TAG,
                    "Voice ${clone.id} has no reference recording -- speaking it through " +
                        "${OpenVoiceEngine.label} rather than ${CloneEngines.active().label}",
                )
            }
            OpenVoiceEngine
        } else {
            CloneEngines.active()
        }

        // A CLONE IS STEERED PART BY PART, because each part's emotion has to survive re-voicing. The
        // base voice is steered (tuned under the clone's own name), the pitch is matched to the
        // speaker's -- PLUS the emotion's rise or fall, which plain matching would flatten back to
        // the speaker's resting pitch -- and the converter re-voices it. Loudness, brightness and
        // shouting are finished after conversion, on the clone's own voice.
        var rate = 0
        val parts = EmotionSteering.segments(text).ifEmpty { listOf(null to text) }.mapNotNull { (emotion, words) ->
            val spoken = EmotionSteering.strip(words)
            if (spoken.isBlank()) return@mapNotNull null
            val steer = emotion?.let { steerFor(styleVoice, it, method, spoken, speed, clone.displayName) }
            var source = synthesize(spoken, styleVoice, speed * (steer?.speedFactor ?: 1f), steer?.offset)
            val emotionalPitch = steer?.pitchDelta ?: 0f
            if (engine.preservesPitch && clone.pitchHz > 0f) {
                source = VoicePitch.match(source, SAMPLE_RATE, clone.pitchHz * 2.0.pow(emotionalPitch / 12.0).toFloat())
            }
            val converted = engine.convert(clone.id, source, SAMPLE_RATE, reference)
            rate = converted.sampleRate
            // Loudness, brightness and shouting finished on the clone's own voice. No pitch shift:
            // shifting the converted voice moves its formants too, which is what made it sound like
            // helium; a converter that keeps the speaker's pitch keeps the emotion in effort and pace.
            if (steer == null) converted.samples else EmotionSteering.finish(converted.samples, converted.sampleRate, steer)
        }
        if (parts.isEmpty()) throw IllegalStateException("Nothing to say after phonemisation")
        return Rendered(join(parts), if (rate > 0) rate else SAMPLE_RATE)
    }

    private fun join(parts: List<FloatArray>): FloatArray {
        if (parts.size == 1) return parts[0]
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        parts.forEach { it.copyInto(out, at); at += it.size }
        return out
    }

    /** Tunes (or recalls) [emotion] for [voiceId], never letting a failed search stop the line being spoken. */
    private fun steerFor(voiceId: String, emotion: EmotionSteering.Emotion, method: EmotionSteering.Method, text: String, speed: Float, label: String): EmotionSteering.Steer? =
        runCatching {
            EmotionSteering.steer(voiceId, emotion, method, text, speed, EmotionSteering.Renderer { t, offset, s ->
                runCatching { synthesize(t, voiceId, s, offset) }.getOrNull()
            }, label)
        }.onFailure { e -> PrismPlatform.log.warn(TAG, "Emotion steering failed: ${e.message}") }.getOrNull()

    /**
     * Renders [text] to audio without playing it.
     *
     * This is [speak] with the last step removed: every chunk the speaking path would have queued
     * to the audio sink is concatenated instead, at one rate. It exists for [SpeechMeshServer],
     * which has to hand bytes to another machine rather than make a noise locally -- and the
     * synthesis itself (phonemes, style row, ONNX, clone conversion) is identical, because a
     * second rendering path would be a second set of bugs in the one part of this feature that
     * already works.
     *
     * Returns null when the model fails, which the server turns into a 500 with a generic
     * message: the caller is a remote peer and the detailed ONNX explanation belongs in this
     * machine's diagnostics, not in another device's Toast.
     */
    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? {
        val voice = voiceId?.ifBlank { null } ?: com.prism.launcher.PrismSettings.KOKORO_DEFAULT_VOICE
        return runCatching {
            val chunks = chunkTagged(text)
            if (chunks.isEmpty()) return SpeechMeshWire.Clip(FloatArray(0), SAMPLE_RATE)
            val clips = chunks.mapIndexed { index, chunk ->
                val rendered = render(chunk, voice, speed, first = index == 0)
                SpeechMeshWire.Clip(rendered.samples, rendered.sampleRate)
            }
            SpeechMeshWire.join(clips)
        }.onFailure {
            PrismPlatform.log.warn(TAG, "Remote synthesis failed: " + explain(it))
        }.getOrNull()
    }

    /**
     * Renders [text] in a cloned voice that lives on ANOTHER machine.
     *
     * The peer that asks for a cloned voice cannot send the clone itself -- it is this machine's
     * disk that would have to hold it -- so it sends the REFERENCE RECORDING with the request and
     * this method runs the same two stages a local clone would: Kokoro speaks the words, then the
     * active converter re-voices them toward the reference. Pitch matching uses the reference's
     * pitch, which the client measured.
     *
     * Returns null with a logged reason when no converter is installed, which the server turns
     * into a 409 naming the engine rather than silently answering in the base voice.
     */
    fun synthesizeWithReference(
        text: String,
        voiceId: String?,
        speed: Float,
        reference: FloatArray,
        pitchHz: Float,
    ): SpeechMeshWire.Clip? {
        // The ACTIVE engine is a preference, not a promise that its files are here. A device that
        // has OpenVoice downloaded but has since selected Seed-VC can still convert, and refusing
        // because the first choice is missing would make a working machine look empty.
        val active = CloneEngines.active()
        val engine = if (active.isInstalled()) active else {
            CloneEngines.all().firstOrNull { it.isInstalled() } ?: run {
                PrismPlatform.log.warn(
                    TAG,
                    "Remote clone requested, but no voice-cloning model is installed here",
                )
                return null
            }
        }
        val voice = voiceId?.ifBlank { null } ?: com.prism.launcher.PrismSettings.KOKORO_DEFAULT_VOICE
        return runCatching {
            val chunks = chunkTagged(text)
            if (chunks.isEmpty()) return SpeechMeshWire.Clip(FloatArray(0), SAMPLE_RATE)
            val parts = chunks.map { synthesizeFeeling(it, voice, speed) }
            val source = FloatArray(parts.sumOf { it.size })
            var at = 0
            for (part in parts) {
                part.copyInto(source, at)
                at += part.size
            }
            val matched = if (engine.preservesPitch && pitchHz > 0f) {
                VoicePitch.match(source, SAMPLE_RATE, pitchHz)
            } else {
                source
            }
            val converted = engine.convert("mesh-remote", matched, SAMPLE_RATE, reference)
            SpeechMeshWire.Clip(converted.samples, converted.sampleRate)
        }.onFailure {
            PrismPlatform.log.warn(TAG, "Remote cloned synthesis failed: " + explain(it))
        }.getOrNull()
    }

    /**
     * Turns an ONNX Runtime failure into something a user can act on.
     *
     * ONE CASE IS SINGLED OUT and it is worth the special case. A broken quantisation reports a
     * missing initializer inside a normalisation node -- a sentence about
     * `SkipLayerNormalization` and a weight name 90 characters long. Nothing about that tells the
     * reader that the fix is to pick a different download, which it is. See
     * [KokoroInstall.variantLabel] for which exports are affected.
     */
    private fun explain(reason: Throwable?, voiceId: String? = null): String {
        val message = reason?.message ?: return "Kokoro could not produce audio"
        if (message.contains("Missing Input") || message.contains("SkipLayerNormalization")) {
            return "This Kokoro export is incomplete -- the model references a weight it does not " +
                "contain, so it loads and then fails when run. Choose a different precision in " +
                "Speech; the quantised (92 MB) and full-precision exports are known good. " +
                "Original error: " + message.take(160)
        }
        if (message.contains("conversion models")) {
            val engine = CloneEngines.active()
            // Named after the voice, because that is the thing the user chose and the thing they
            // can do something about. Which engine re-voices a clone, and what its models are
            // called, is Prism's business -- it belongs in the second sentence, not the first.
            val name = ClonedVoices.find(voiceId.orEmpty())?.displayName
            val who = if (name != null) "$name needs" else "A cloned voice needs"
            return "$who the ${engine.label} models before it can speak, and they are not " +
                "downloaded yet. Open voice cloning and fetch them once " +
                "(${engine.totalSizeLabel()}); every clone works after that. " +
                "Original error: " + message.take(160)
        }
        return message
    }

    // -- Inference ------------------------------------------------------------

    /**
     * Synthesises [text], steering each part marked with an emotion indicator towards that emotion
     * when steering is switched on (see [EmotionSteering]). Unmarked text, or steering switched off,
     * is plain synthesis with the indicators removed -- an indicator is never read aloud.
     */
    private fun synthesizeFeeling(text: String, voiceId: String, speed: Float): FloatArray {
        val method = EmotionSteering.method()
        val parts = EmotionSteering.segments(text).ifEmpty { listOf(null to text) }
        val audio = parts.mapNotNull { (emotion, words) ->
            val spoken = EmotionSteering.strip(words)
            if (spoken.isBlank()) return@mapNotNull null
            val steer = emotion?.let { steerFor(voiceId, it, method, spoken, speed, voiceId) }
            val audio = synthesize(spoken, voiceId, speed * (steer?.speedFactor ?: 1f), steer?.offset)
            if (steer == null) audio else EmotionSteering.finish(audio, SAMPLE_RATE, steer)
        }
        if (audio.isEmpty()) throw IllegalStateException("Nothing to say after phonemisation")
        if (audio.size == 1) return audio[0]
        val out = FloatArray(audio.sumOf { it.size })
        var at = 0
        audio.forEach { it.copyInto(out, at); at += it.size }
        return out
    }

    private fun synthesize(text: String, voiceId: String, speed: Float, offset: FloatArray? = null): FloatArray {
        val phonemes = phonemizer.phonemize(text)
        val ids = tokenizer.encode(phonemes)
        if (ids.size <= 2) throw IllegalStateException("Nothing to say after phonemisation")

        // The row is indexed by the token count WITHOUT the two padding symbols, which is how the
        // reference implementation indexes it; off by those two and the pacing drifts.
        val base = styleFor(voiceId, ids.size - 2)
        // A COPY when steered: the cached row is shared by every sentence in this voice.
        val style = if (offset == null) base else FloatArray(base.size) { base[it] + (offset.getOrNull(it) ?: 0f) }

        val inputIds = OnnxTensor.createTensor(
            environment,
            LongBuffer.wrap(LongArray(ids.size) { ids[it].toLong() }),
            longArrayOf(1, ids.size.toLong()),
        )
        val styleTensor = OnnxTensor.createTensor(
            environment, FloatBuffer.wrap(style), longArrayOf(1, style.size.toLong()),
        )
        val speedTensor = OnnxTensor.createTensor(
            environment, FloatBuffer.wrap(floatArrayOf(speed)), longArrayOf(1),
        )

        return try {
            // Bound by NAME from the session rather than assumed, because the three inputs are not
            // in a fixed order across exports and feeding style where speed is expected produces
            // noise rather than an error.
            val names = session.inputNames.toList()
            val inputs = HashMap<String, OnnxTensor>()
            names.forEach { name ->
                when {
                    name.contains("input", true) || name.contains("token", true) ->
                        inputs[name] = inputIds
                    name.contains("style", true) || name.contains("ref", true) ->
                        inputs[name] = styleTensor
                    name.contains("speed", true) || name.contains("rate", true) ->
                        inputs[name] = speedTensor
                }
            }
            if (inputs.size < names.size) {
                throw IllegalStateException("Unrecognised Kokoro inputs: $names")
            }

            session.run(inputs).use { output ->
                val value = output[0].value
                flatten(value)
            }
        } finally {
            inputIds.close()
            styleTensor.close()
            speedTensor.close()
        }
    }

    /** The model returns either a flat waveform or one wrapped in a batch dimension. */
    private fun flatten(value: Any?): FloatArray = when (value) {
        is FloatArray -> value
        is Array<*> -> {
            val rows = value.filterIsInstance<FloatArray>()
            if (rows.isEmpty()) throw IllegalStateException("Kokoro returned no audio")
            if (rows.size == 1) rows[0] else rows.reduce { a, b -> a + b }
        }
        else -> throw IllegalStateException("Kokoro returned ${value?.javaClass}")
    }

    /**
     * Reads one 256-value row out of a voice file.
     *
     * The file is 510 x 1 x 256 float32, little-endian, with no header -- so the row is a plain
     * offset. A length past the end is clamped rather than refused: a very long sentence is still
     * worth speaking in the voice that was asked for.
     */
    private fun styleFor(voiceId: String, tokenCount: Int): FloatArray {
        val key = "$voiceId:$tokenCount"
        styleCache[key]?.let { return it }

        val file = File(voicesDir, "$voiceId.bin")
        if (!file.isFile) throw IllegalStateException("The $voiceId voice has not been downloaded")

        val row = tokenCount.coerceIn(0, 509)
        val offset = row.toLong() * STYLE_WIDTH * 4

        val bytes = ByteArray(STYLE_WIDTH * 4)
        file.inputStream().use { input ->
            input.skip(offset)
            var read = 0
            while (read < bytes.size) {
                val n = input.read(bytes, read, bytes.size - read)
                if (n <= 0) break
                read += n
            }
            if (read < bytes.size) throw IllegalStateException("The $voiceId voice file is truncated")
        }

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val style = FloatArray(STYLE_WIDTH) { buffer.get(it) }

        if (styleCache.size > 64) styleCache.clear()
        styleCache[key] = style
        return style
    }

    // -- Playback -------------------------------------------------------------

    /**
     * Splits [text] into synthesis-sized pieces.
     *
     * Sentences are nearly always the right unit -- but a pathological paragraph-long sentence has
     * to give, so an oversized one is broken at commas and then at words. The limit is countable in
     * characters: roughly 250 characters of English is ~130 phoneme tokens and ~10 seconds heard,
     * which is what one chunk's synthesis costs the listener in waiting time if they are quick to
     * stop. Keeping to ~10s keeps first-sound fast for long text; short utterances pass whole.
     */
    /**
     * [chunkText], with each chunk carrying the emotion indicator that governs it. An indicator
     * applies to everything after it until the next one, so a chunk cut from the middle of an angry
     * paragraph is still angry.
     */
    private fun chunkTagged(text: String): List<String> {
        val segments = EmotionSteering.segments(text)
        if (segments.none { it.first != null }) return chunkText(text)
        return segments.flatMap { (emotion, words) ->
            chunkText(words).map { if (emotion != null) "[${emotion.id}] $it" else it }
        }
    }

    private fun chunkText(text: String): List<String> {
        val sentences = text.split(Regex("(?<=([.!?;…。！？]|\\n))"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (sentences.isEmpty()) return listOf(text.trim()).filter { it.isNotEmpty() }

        val chunks = ArrayList<String>()
        var piece = StringBuilder()
        fun flush() {
            if (piece.isNotEmpty()) chunks.add(piece.toString().trim())
            piece = StringBuilder()
        }
        for (sentence in sentences) {
            if (sentence.length > CHAR_LIMIT) {
                flush()
                for (part in splitLongSentence(sentence)) chunks.add(part)
            } else if (piece.length + sentence.length + 1 > CHAR_LIMIT) {
                flush()
                piece.append(sentence); piece.append(' ')
            } else {
                piece.append(sentence); piece.append(' ')
            }
        }
        flush()
        return chunks.ifEmpty { listOf(text.trim()) }.filter { it.isNotEmpty() }
    }

    /** Breaks sentences far beyond the character limit at commas, then at words. */
    private fun splitLongSentence(sentence: String): List<String> {
        val out = ArrayList<String>()
        val pieces = sentence.split(Regex("(?<=[,;、，：])"))
        var piece = StringBuilder()
        fun flush() {
            if (piece.isNotEmpty()) out.add(piece.toString().trim())
            piece = StringBuilder()
        }
        for (p in pieces) {
            if (p.length > 2 * CHAR_LIMIT) {
                flush()
                // Falling all the way to word boundaries: some prose has no punctuation at all.
                val words = p.split(Regex("(?<= )"))
                for (word in words) {
                    if (piece.length + word.length + 1 > CHAR_LIMIT) {
                        flush()
                    }
                    piece.append(word)
                }
                flush()
            } else if (piece.length + p.length > CHAR_LIMIT) {
                flush()
                piece.append(p)
            } else {
                piece.append(p)
            }
        }
        flush()
        return out.filter { it.isNotEmpty() }
    }

    /** ~250 characters keeps one chunk under ~10 seconds of audio. */
    private val CHAR_LIMIT = 250

    override fun stop() {
        generation++
        runCatching { PrismPlatform.audio.stop() }
    }

    override fun release() {
        stop()
        runCatching { session.close() }
    }

    companion object {

        private const val TAG = "PrismSpeech"

        /** Kokoro's output rate. Not configurable: it is what the model was trained to produce. */
        /** Kokoro's native rate. Public because the mesh host reports clips at this rate. */
        const val SAMPLE_RATE = 24_000

        private const val STYLE_WIDTH = 256

        /**
         * Opens Kokoro, or returns null if any of its three pieces is missing.
         *
         * Null rather than an exception: "not downloaded yet" is an ordinary state on a fresh
         * install, and the caller's response to it is to use something else, not to fail.
         */
        /**
         * How many threads Kokoro may use right now: up to eight on a cold machine, cut by Prism's
         * thermal and memory governor ([com.prism.core.PrismSustain.inferenceThreads]) when the device is
         * hot or short of memory. Kokoro used to take eight regardless, which on a phone already at
         * SEVERE heat meant a podcast's minutes of synthesis drove it into Samsung's overheating kill.
         */
        fun threadBudget(): Int =
            com.prism.core.PrismSustain.inferenceThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 8))

        /**
         * @param threads intra-op threads; defaults to [threadBudget] as it stands now.
         * @param lean when memory is short: no CPU memory arena and no memory-pattern planning, so ONNX
         *   Runtime holds only what each run needs instead of keeping its high-water mark reserved.
         */
        fun openOrNull(modelPath: String? = null, threads: Int = threadBudget(), lean: Boolean = false): KokoroEngine? {
            // An imported Kokoro-format ONNX export can replace the built-in weights while still
            // using the tokenizer, lexicon and voice files that were downloaded with Kokoro. That
            // is the shape the importer already recognises; the extra branch makes it runnable
            // instead of merely listed.
            val imported = modelPath?.takeIf {
                it.isNotBlank() && File(it).isFile && File(it).extension.equals("onnx", true)
            }
            if (imported == null && !KokoroInstall.isModelInstalled()) return null

            val tokenizer = KokoroTokenizer.load(KokoroInstall.tokenizerFile()) ?: return null
            val phonemizer = KokoroPhonemizer.load(KokoroInstall.lexiconFile())
                ?: run {
                    PrismPlatform.log.warn(TAG, "Kokoro is installed but its lexicon is not")
                    return null
                }

            return runCatching {
                val environment = OrtEnvironment.getEnvironment()
                val options = OrtSession.SessionOptions().apply {
                    // Up to eight on a cold machine (Kokoro is ~200 ms a sentence on a desktop with
                    // nothing else to do), fewer as the governor says the device is hot or short.
                    setIntraOpNumThreads(threads.coerceIn(1, 8))
                    if (lean) {
                        setCPUArenaAllocator(false)
                        setMemoryPatternOptimization(false)
                    }
                    // NOT lowered from the default. Turning fusion down was tried, on the theory
                    // that the SkipLayerNormalization failure described in KokoroInstall was an
                    // optimiser fusion losing a tensor. It is not -- BASIC_OPT fails identically, so
                    // the node is in the exported graph rather than created by the optimiser, and
                    // giving up the fusions would have cost speed for nothing.
                }
                val session = environment.createSession(
                    imported ?: KokoroInstall.modelFile().absolutePath, options,
                )
                PrismPlatform.log.info(
                    TAG,
                    "Kokoro loaded — inputs ${session.inputNames}, outputs ${session.outputNames}",
                )
                KokoroEngine(
                    session, environment, tokenizer, phonemizer, KokoroInstall.voicesDir(),
                )
            }.getOrElse {
                PrismPlatform.log.error(TAG, "Could not open Kokoro", it)
                null
            }
        }
    }
}
