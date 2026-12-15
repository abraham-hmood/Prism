package com.prism.launcher.speech.engines

import ai.onnxruntime.OrtSession
import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import com.prism.launcher.speech.EmotionSteering
import com.prism.launcher.speech.PcmSpeech
import com.prism.launcher.speech.SpeechMeshWire
import java.io.File

/**
 * Qwen3-TTS (12 Hz CustomVoice, 0.6B or 1.7B), as `qwen_tts`'s generate_custom_voice runs it.
 *
 * The prompt -- an optional instruction, the assistant role, a codec prefix naming the language and
 * speaker, the text, then codec BOS -- goes through the talker. Each 80 ms frame then takes code 0
 * from the talker (temperature 0.9, top-k 50, repetition penalty 1.05, control codes masked, no stop
 * before the third frame) and codes 1-15 from the five-layer code predictor, one codebook a step
 * from a fresh cache; the sum of the 16 codes' embeddings plus the pad embedding is the talker's
 * next input. The 12 Hz codec decoder turns the frames into 24 kHz audio.
 *
 * Emotion is native: the instruction ("Speak in a furious, shouting voice") is what Qwen's own
 * interface passes for it.
 */
class QwenTtsEngine private constructor(
    private val dir: File,
    private val threads: Int,
    private val lean: Boolean,
) : PcmSpeech {

    override val engineId: String = "qwen3-tts"
    override val performsEmotion: Boolean = true

    private val config = JSONObject(File(dir, "config.json").readText())
    private val talkerConfig = config.getJSONObject("talker_config")
    private val vocab = talkerConfig.getInt("vocab_size")
    private val cpVocab = talkerConfig.getJSONObject("code_predictor_config").getInt("vocab_size")
    private val groups = talkerConfig.getInt("num_code_groups")
    private val eos = talkerConfig.getInt("codec_eos_token_id")
    private val tokenizer = HfTokenizer.load(File(dir, "tokenizer.json"))

    private val loadStart = System.currentTimeMillis()
    private val talker = timed("talker") { OrtKit.session(OnnxPatch.cpuReady(File(dir, "talker/model.onnx")), threads, lean) }
    private val codePredictor = timed("code_predictor") { OrtKit.session(OnnxPatch.cpuReady(File(dir, "code_predictor/model.onnx")), threads, lean) }
    private val textEmbed = timed("text_embed") { OrtKit.session(File(dir, "text_embed_q4.onnx"), threads, lean) }
    private val codecEmbed = timed("codec_embed") { OrtKit.session(File(dir, "codec_embed_q4.onnx"), threads, lean) }
    private val cpProject: OrtSession? = File(dir, "cp_project_q4.onnx").takeIf { it.isFile }?.let { timed("cp_project") { OrtKit.session(it, threads, lean) } }
    private val decoder = timed("decoder") {
        OrtKit.session(
            listOf("tok_decoder_q4c8.onnx", "tok_decoder_q4.onnx").map { File(dir, it) }.first { it.isFile }, threads, lean,
        )
    }

    init {
        PrismPlatform.log.info(
            "PrismSpeech",
            "qwen3-tts loaded in ${System.currentTimeMillis() - loadStart}ms on $threads threads",
        )
    }

    // ── Cloned voices ───────────────────────────────────────────────────

    /** Qwen's speaker encoder (from the Base checkpoint of this size) and its mel filterbank, when downloaded. */
    private val encoderFile = File(dir, "speaker_encoder.onnx")
    private val melFile = File(dir, "mel_basis.npy")
    private var speakerEncoder: OrtSession? = null
    private val sizeTag = config.optString("tts_model_size", "qwen")

    override fun clonesNatively(voiceId: String): Boolean =
        encoderFile.isFile && melFile.isFile && voiceId.isNotBlank() && !voiceId.startsWith("qwen3-tts:") &&
            (com.prism.launcher.speech.ClonedVoices.isCloned(voiceId) || voiceId.contains(':') ||
                com.prism.launcher.speech.KokoroVoices.find(voiceId) != null) &&
            com.prism.launcher.speech.VoiceReferences.reference(voiceId) != null

    /**
     * The clone's speaker embedding, computed once and kept beside the clone: its recording at
     * 24 kHz, as a 128-band log-mel spectrogram (n_fft 1024, hop 256, 0-12 kHz), through the encoder.
     */
    private fun cloneEmbedding(id: String): FloatArray? {
        val key = "qwen-spk-$sizeTag"
        val store = com.prism.launcher.speech.VoiceReferences.key(id)
        com.prism.launcher.speech.ClonedVoices.cachedFloats(store, key)?.let { return it }
        val reference = com.prism.launcher.speech.VoiceReferences.reference(id)?.samples ?: return null
        val audio = SpeechChunks.resample(reference, CLONE_RATE, SAMPLE_RATE).let { it.copyOf(minOf(it.size, SAMPLE_RATE * 20)) }
        val basis = KittenEngine.readNpy(melFile.readBytes()) ?: return null
        val mel = AudioMath.logMel(audio, 1024, 256, basis)
        if (mel.isEmpty()) return null
        val session = speakerEncoder ?: OrtKit.session(encoderFile, threads, lean).also { speakerEncoder = it }
        val flat = FloatArray(mel.size * mel[0].size).also { out -> mel.forEachIndexed { t, row -> row.copyInto(out, t * row.size) } }
        val inputName = session.inputNames.first()
        val embedding = OrtKit.floats(flat, 1, mel.size.toLong(), mel[0].size.toLong()).use { input ->
            session.run(mapOf(inputName to input)).use { OrtKit.read(it.get(0)) }
        }
        runCatching { com.prism.launcher.speech.ClonedVoices.writeCache(store, key, embedding) }
        return embedding
    }

    override fun synthesizeToPcm(text: String, voiceId: String?, speed: Float): SpeechMeshWire.Clip? =
        synthesizeFeeling(text, voiceId, speed, null)

    override fun synthesizeFeeling(text: String, voiceId: String?, speed: Float, emotion: EmotionSteering.Emotion?): SpeechMeshWire.Clip? {
        val spoken = SpeechChunks.prepare(text)
        if (spoken.isBlank()) return null
        val pieces = SpeechChunks.split(spoken, 400).mapNotNull { generate(it, voiceId, EmotionCues.instruction(emotion)) }
        return SpeechChunks.join(pieces, SAMPLE_RATE)
    }

    private fun lookup(graph: OrtSession, ids: IntArray, output: String = "embeds"): List<FloatArray> {
        OrtKit.longs(ids.map { it.toLong() }.toLongArray(), 1, ids.size.toLong()).use { input ->
            graph.run(mapOf("ids" to input)).use { result ->
                val value = result.get(output).orElse(null) ?: result.get("embeds").get()
                val all = OrtKit.read(value)
                val width = all.size / ids.size
                return List(ids.size) { all.copyOfRange(it * width, (it + 1) * width) }
            }
        }
    }

    private fun generate(text: String, voiceId: String?, instruction: String?): FloatArray? {
        val start = tokenizer.id("<|im_start|>")
        val role = intArrayOf(start) + tokenizer.encode("assistant\n")
        val body = tokenizer.encode("assistant\n$text").drop(role.size - 1).toIntArray()
        val (bosE, eosE, padE) = lookup(textEmbed, intArrayOf(config.getInt("tts_bos_token_id"), config.getInt("tts_eos_token_id"), config.getInt("tts_pad_token_id")))

        val speakers = talkerConfig.getJSONObject("spk_id")
        // A cloned voice: the speaker encoder's embedding of its recording takes the place of the
        // built-in speaker's embedding in the codec prefix, as qwen_tts does for a voice clone.
        val cloned = voiceId?.takeIf { clonesNatively(it) }?.let { cloneEmbedding(it) }
        val speaker = (voiceId ?: "ryan").lowercase().let { if (speakers.has(it)) it else "ryan" }
        val languages = talkerConfig.getJSONObject("codec_language_id")
        val codecIds = arrayListOf(talkerConfig.getInt("codec_think_id"), talkerConfig.getInt("codec_think_bos_id"),
            languages.optInt("english", languages.getInt(languages.keys().next())), talkerConfig.getInt("codec_think_eos_id"))
        if (cloned == null && speakers.has(speaker)) codecIds += speakers.getInt(speaker)
        codecIds += talkerConfig.getInt("codec_pad_id"); codecIds += talkerConfig.getInt("codec_bos_id")
        val codec = lookup(codecEmbed, codecIds.toIntArray()).toMutableList()
        if (cloned != null) codec.add(4, cloned)

        val rows = ArrayList<FloatArray>()
        if (!instruction.isNullOrBlank()) {
            val ids = intArrayOf(start) + tokenizer.encode("user\n$instruction") + intArrayOf(tokenizer.id("<|im_end|>")) + tokenizer.encode("\n")
            rows += lookup(textEmbed, ids)
        }
        rows += lookup(textEmbed, role)
        codec.dropLast(1).forEachIndexed { i, c -> rows += add(if (i < codec.size - 2) padE else bosE, c) }
        val bodyE = lookup(textEmbed, body)
        val padCodes = lookup(codecEmbed, IntArray(body.size + 1) { talkerConfig.getInt("codec_pad_id") })
        (bodyE + listOf(eosE)).forEachIndexed { i, t -> rows += add(t, padCodes[i]) }
        rows += add(padE, lookup(codecEmbed, intArrayOf(talkerConfig.getInt("codec_bos_id")))[0])

        val startedAt = System.currentTimeMillis()
        val frames = ArrayList<IntArray>()
        CachedDecoder(talker, 128).use { lm ->
            CachedDecoder(codePredictor, 128).use { cp ->
                var step = lm.embeds(flatten(rows))
                val maxFrames = minOf(8192, 25 + 9 * body.size)
                for (f in 0 until maxFrames) {
                    val logits = step.logits
                    Sampling.penalize(logits, frames.map { it[0] }, 1.05f)
                    for (t in vocab - 1024 until vocab) if (t != eos) logits[t] = Float.NEGATIVE_INFINITY
                    if (f < 2) logits[eos] = Float.NEGATIVE_INFINITY
                    val c0 = Sampling.sample(logits, 0.9f, k = 50)
                    if (c0 == eos) break
                    val frame = IntArray(groups)
                    frame[0] = c0
                    cp.reset()
                    var hidden = step.hidden!!
                    if (cpProject != null) {
                        OrtKit.floats(hidden, 1, 1, hidden.size.toLong()).use { h ->
                            cpProject.run(mapOf("hidden" to h)).use { hidden = OrtKit.read(it.get(0)) }
                        }
                    }
                    var x = flatten(listOf(hidden, lookup(codecEmbed, intArrayOf(c0), "cp_embeds")[0]))
                    for (j in 0 until groups - 1) {
                        val cpLogits = cp.embeds(x).logits
                        val c = Sampling.sample(cpLogits, 0.9f, k = 50, from = j * cpVocab, until = (j + 1) * cpVocab)
                        frame[j + 1] = c
                        if (j < groups - 2) x = lookup(codecEmbed, intArrayOf(vocab + j * cpVocab + c), "cp_embeds")[0]
                    }
                    frames += frame
                    val embeds = lookup(codecEmbed, IntArray(groups) { g -> if (g == 0) frame[0] else vocab + (g - 1) * cpVocab + frame[g] })
                    step = lm.embeds(add(*(embeds + listOf(padE)).toTypedArray()))
                }
            }
        }
        val renderedAt = System.currentTimeMillis()
        if (frames.isEmpty()) return null
        val audio = decode(frames)
        PrismPlatform.log.info(
            "PrismSpeech",
            "qwen3-tts: ${body.size} text tokens, ${rows.size} prompt rows, ${frames.size} frames, " +
                "render ${renderedAt - startedAt}ms, decode ${System.currentTimeMillis() - renderedAt}ms, " +
                "${audio.size / SAMPLE_RATE}.${(audio.size % SAMPLE_RATE) * 10 / SAMPLE_RATE}s of audio",
        )
        return audio
    }

    /** The codec decoder over all frames, 300 at a time with 25 frames of left context, as the original does. */
    private fun decode(frames: List<IntArray>): FloatArray {
        val out = ArrayList<FloatArray>()
        var start = 0
        while (start < frames.size) {
            val from = maxOf(0, start - 25)
            val chunk = frames.subList(from, minOf(frames.size, start + 300))
            val codes = LongArray(16 * chunk.size)
            chunk.forEachIndexed { t, f -> f.forEachIndexed { g, c -> codes[g * chunk.size + t] = c.toLong() } }
            OrtKit.longs(codes, 1, 16, chunk.size.toLong()).use { input ->
                decoder.run(mapOf("codes" to input)).use { result ->
                    val audio = OrtKit.read(result.get(0))
                    out += audio.copyOfRange(minOf(audio.size, (start - from) * 1920), audio.size)
                }
            }
            start += 300
        }
        return SpeechChunks.concat(out)
    }

    override fun release() {
        listOfNotNull(talker, codePredictor, textEmbed, codecEmbed, cpProject, decoder, speakerEncoder).forEach { runCatching { it.close() } }
    }

    companion object {
        const val SAMPLE_RATE = 24_000
        private const val CLONE_RATE = 22_050

        private fun <T> timed(name: String, block: () -> T): T {
            val started = System.currentTimeMillis()
            val value = block()
            PrismPlatform.log.info("PrismSpeech", "qwen3-tts load $name ${System.currentTimeMillis() - started}ms")
            return value
        }

        fun open(dir: File, threads: Int, lean: Boolean): QwenTtsEngine? =
            if (File(dir, "talker/model.onnx").isFile) QwenTtsEngine(dir, threads, lean) else null

        fun add(vararg rows: FloatArray): FloatArray {
            val out = rows[0].copyOf()
            for (r in 1 until rows.size) for (i in out.indices) out[i] += rows[r][i]
            return out
        }

        fun flatten(rows: List<FloatArray>): FloatArray {
            val out = FloatArray(rows.sumOf { it.size })
            var at = 0
            rows.forEach { it.copyInto(out, at); at += it.size }
            return out
        }
    }
}
