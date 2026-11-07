package com.prism.launcher.speech.engines

/**
 * Every text-to-speech engine Prism knows how to fetch, and what each one needs.
 *
 * ## Every engine runs on ONNX Runtime
 *
 * Each variant names files published on Hugging Face (or a project's own release), and each
 * [Runtime] is a Kotlin implementation of that model's own inference loop over its ONNX graphs:
 * phoneme models (Kokoro, Kitten, Piper, the Sherpa-ONNX packs, MeloTTS, Matcha with its Vocos
 * vocoder), flow matching (F5-TTS), and language-model voices with their audio codecs (Qwen3-TTS
 * and its 12 Hz codec, CSM and Mimi, Orpheus and SNAC, Chatterbox's decoder, OuteTTS and DAC, Dia
 * and the 44.1 kHz DAC). A variant's `model` is its size and its `quant` the published quantisation.
 */
object SpeechEngineCatalog {

    enum class Runtime { KOKORO, KITTEN, PIPER, QWEN3, CSM, ORPHEUS, CHATTERBOX, OUTETTS, DIA, F5, SHERPA, MELO, MATCHA, NONE }

    /**
     * Files from one repository, kept at their paths in it: exact paths ("a/b.onnx", or "a/b.onnx=>c.onnx"
     * to store it elsewhere), or folders (ending in "/") fetched whole. A full URL is fetched as is and
     * stored at paths[0], or under its own name.
     */
    data class Source(val repo: String, val paths: List<String>)

    data class Voice(val id: String, val label: String, val language: String = "English", val female: Boolean? = null)

    /** One downloadable build: a model size ([model]) at a quantisation ([quant]). */
    data class Variant(
        val id: String,
        val model: String,
        val quant: String,
        val approxBytes: Long,
        val sources: List<Source>,
        /** Voices this build has, when they differ by build (Piper: one model, one voice). */
        val voices: List<Voice> = emptyList(),
    ) {
        val label: String get() = "$model · $quant"
    }

    data class Engine(
        val id: String,
        val name: String,
        val tagline: String,
        val runtime: Runtime,
        val variants: List<Variant>,
        val voices: List<Voice>,
        /** The model performs emotion itself, from an instruction or tags: no steering needed. */
        val nativeEmotion: Boolean,
        /** It can speak in a voice from a short recording. */
        val cloning: Boolean,
        /** Why this build cannot speak with it, or null when it can. */
        val unavailable: String?,
        val license: String,
        val home: String,
        /** Uses Prism's English phonemiser (and so its pronunciation dictionary). */
        val englishPhonemes: Boolean = false,
    ) {
        val runnable: Boolean get() = runtime != Runtime.NONE
        fun variant(id: String?): Variant? = variants.firstOrNull { it.id == id }
        val models: List<String> get() = variants.map { it.model }.distinct()
    }

    private const val GB = 1_000_000_000L
    private const val MB = 1_000_000L

    private fun hf(repo: String, vararg paths: String) = Source(repo, paths.toList())

    private val KITTEN_VOICES = listOf(
        Voice("Bella", "Bella", female = true), Voice("Jasper", "Jasper", female = false),
        Voice("Luna", "Luna", female = true), Voice("Bruno", "Bruno", female = false),
        Voice("Rosie", "Rosie", female = true), Voice("Hugo", "Hugo", female = false),
        Voice("Kiki", "Kiki", female = true), Voice("Leo", "Leo", female = false),
    )

    private fun piper(id: String, label: String, path: String, bytes: Long, female: Boolean?) = Variant(
        id = id, model = label, quant = "fp32", approxBytes = bytes,
        sources = listOf(hf("rhasspy/piper-voices", "$path.onnx", "$path.onnx.json")),
        voices = listOf(Voice(id, label, if (id.startsWith("en_GB")) "English (UK)" else "English (US)", female)),
    )

    val ALL: List<Engine> = listOf(
        Engine(
            "kokoro", "Kokoro-82M", "Prism's built-in voice: 82 million parameters, 54 voices in 9 languages.",
            Runtime.KOKORO, emptyList(), emptyList(), nativeEmotion = false, cloning = true, unavailable = null,
            license = "Apache 2.0", home = "https://huggingface.co/hexgrad/Kokoro-82M",
        ),
        Engine(
            "qwen3-tts", "Qwen3-TTS",
            "Alibaba's speech model: natural, multilingual, nine built-in speakers, told how to feel in plain words.",
            Runtime.QWEN3,
            variants = listOf(
                Triple("0.6b", "0.6B", 0L), Triple("1.7b", "1.7B", 1L),
            ).flatMap { (size, label, big) ->
                val repo = "danyalmalik/Qwen3-TTS-12Hz-${label}-CustomVoice-ONNX-WebGPU"
                val files = listOf("config.json", "tokenizer.json", "talker/model.onnx", "talker/model.onnx.data", "code_predictor/model.onnx",
                    "code_predictor/model.onnx.data", "text_embed_q4.onnx", "codec_embed_q4.onnx") + if (big == 1L) listOf("cp_project_q4.onnx") else emptyList()
                listOf("q4" to "int4 talker · 4-bit codec", "q4c8" to "int4 talker · 8-bit codec").map { (codec, quant) ->
                    Variant("$size-$codec", label, quant, (if (big == 1L) 1388 * MB else 626 * MB) + (if (codec == "q4") 101 * MB else 130 * MB), listOf(
                        Source(repo, files),
                        hf("danyalmalik/Qwen3-TTS-Tokenizer-12Hz-ONNX-WebGPU", "tok_decoder_$codec.onnx"),
                        // The speaker encoder of the Base checkpoint of the same size: it turns a cloned
                        // voice's recording into the embedding that stands in for a built-in speaker.
                        if (big == 1L) hf("speed-brain-ai/Qwen3-TTS-12Hz-1.7B-CustomVoice-ONNX", "cpu_fp32/speaker_encoder.onnx=>speaker_encoder.onnx")
                        else hf("zukky/Qwen3-TTS-ONNX-DLL", "onnx_kv_06b/speaker_encoder.onnx=>speaker_encoder.onnx"),
                        hf("speed-brain-ai/Qwen3-TTS-12Hz-1.7B-CustomVoice-ONNX", "cpu_fp32/mel_basis.npy=>mel_basis.npy"),
                    ))
                }
            },
            voices = listOf("vivian" to "Vivian", "serena" to "Serena", "uncle_fu" to "Uncle Fu", "dylan" to "Dylan", "eric" to "Eric",
                "ryan" to "Ryan", "aiden" to "Aiden", "ono_anna" to "Ono Anna", "sohee" to "Sohee").map { (id, label) ->
                Voice(id, label, when (id) { "uncle_fu", "dylan", "eric", "vivian", "serena" -> "Chinese"; "ono_anna" -> "Japanese"; "sohee" -> "Korean"; else -> "English" },
                    female = id in setOf("vivian", "serena", "ono_anna", "sohee"))
            },
            nativeEmotion = true, cloning = true, unavailable = null,
            license = "Apache 2.0", home = "https://huggingface.co/Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice",
        ),
        Engine(
            "kitten", "Kitten TTS", "Tiny and fast: 15-80 million parameters, eight expressive voices, runs on any phone.",
            Runtime.KITTEN,
            variants = listOf(
                Variant("nano-int8", "Nano (15M)", "int8", 28 * MB, listOf(hf("KittenML/kitten-tts-nano-0.8-int8", "kitten_tts_nano_v0_8.onnx", "voices.npz", "config.json"))),
                Variant("nano-fp32", "Nano (15M)", "fp32", 60 * MB, listOf(hf("KittenML/kitten-tts-nano-0.8-fp32", "kitten_tts_nano_v0_8.onnx", "voices.npz", "config.json"))),
                Variant("micro", "Micro (40M)", "fp16", 45 * MB, listOf(hf("KittenML/kitten-tts-micro-0.8", "kitten_tts_micro_v0_8.onnx", "voices.npz", "config.json"))),
                Variant("mini", "Mini (80M)", "fp16", 82 * MB, listOf(hf("KittenML/kitten-tts-mini-0.8", "kitten_tts_mini_v0_8.onnx", "voices.npz", "config.json"))),
            ),
            voices = KITTEN_VOICES, nativeEmotion = false, cloning = false, unavailable = null,
            license = "Apache 2.0", home = "https://github.com/KittenML/KittenTTS", englishPhonemes = true,
        ),
        Engine(
            "piper", "Piper (VITS)", "Fast, light VITS voices -- one model per voice, low, medium and high quality.",
            Runtime.PIPER,
            variants = listOf(
                piper("en_US-lessac-medium", "Lessac (US, medium)", "en/en_US/lessac/medium/en_US-lessac-medium", 63 * MB, true),
                piper("en_US-lessac-high", "Lessac (US, high)", "en/en_US/lessac/high/en_US-lessac-high", 114 * MB, true),
                piper("en_US-amy-medium", "Amy (US, medium)", "en/en_US/amy/medium/en_US-amy-medium", 63 * MB, true),
                piper("en_US-ryan-high", "Ryan (US, high)", "en/en_US/ryan/high/en_US-ryan-high", 121 * MB, false),
                piper("en_US-joe-medium", "Joe (US, medium)", "en/en_US/joe/medium/en_US-joe-medium", 63 * MB, false),
                piper("en_US-kristin-medium", "Kristin (US, medium)", "en/en_US/kristin/medium/en_US-kristin-medium", 64 * MB, true),
                piper("en_US-hfc_female-medium", "HFC female (US, medium)", "en/en_US/hfc_female/medium/en_US-hfc_female-medium", 63 * MB, true),
                piper("en_US-hfc_male-medium", "HFC male (US, medium)", "en/en_US/hfc_male/medium/en_US-hfc_male-medium", 63 * MB, false),
                piper("en_US-libritts_r-medium", "LibriTTS-R (US, 900+ speakers)", "en/en_US/libritts_r/medium/en_US-libritts_r-medium", 82 * MB, null),
                piper("en_GB-alan-medium", "Alan (UK, medium)", "en/en_GB/alan/medium/en_GB-alan-medium", 63 * MB, false),
                piper("en_GB-jenny_dioco-medium", "Jenny (UK, medium)", "en/en_GB/jenny_dioco/medium/en_GB-jenny_dioco-medium", 63 * MB, true),
                piper("en_GB-cori-high", "Cori (UK, high)", "en/en_GB/cori/high/en_GB-cori-high", 114 * MB, true),
                piper("en_GB-northern_english_male-medium", "Northern English male (UK)", "en/en_GB/northern_english_male/medium/en_GB-northern_english_male-medium", 63 * MB, false),
            ),
            voices = emptyList(), nativeEmotion = false, cloning = false, unavailable = null,
            license = "MIT (models vary)", home = "https://github.com/rhasspy/piper", englishPhonemes = true,
        ),
        Engine(
            "sherpa", "Sherpa-ONNX", "Next-gen Kaldi's speech packs: multilingual Kokoro with every voice in one model (54 or 103 voices).",
            Runtime.SHERPA,
            variants = listOf(
                Variant("kokoro-v1_0-int8", "Kokoro 1.0 (54 voices)", "int8", 143 * MB, listOf(hf("csukuangfj/kokoro-int8-multi-lang-v1_0", "model.int8.onnx", "voices.bin", "tokens.txt"))),
                Variant("kokoro-v1_0", "Kokoro 1.0 (54 voices)", "fp32", 354 * MB, listOf(hf("csukuangfj/kokoro-multi-lang-v1_0", "model.onnx", "voices.bin", "tokens.txt"))),
                Variant("kokoro-v1_1-int8", "Kokoro 1.1 (103 voices)", "int8", 168 * MB, listOf(hf("csukuangfj/kokoro-int8-multi-lang-v1_1", "model.int8.onnx", "voices.bin", "tokens.txt"))),
                Variant("kokoro-v1_1", "Kokoro 1.1 (103 voices)", "fp32", 380 * MB, listOf(hf("csukuangfj/kokoro-multi-lang-v1_1", "model.onnx", "voices.bin", "tokens.txt"))),
            ),
            voices = emptyList(), nativeEmotion = false, cloning = false, unavailable = null,
            license = "Apache 2.0", home = "https://github.com/k2-fsa/sherpa-onnx", englishPhonemes = true,
        ),
        Engine(
            "melo", "MeloTTS", "MyShell's VITS: natural English in five accents -- American, British, Indian, Australian and neutral.",
            Runtime.MELO,
            variants = listOf(Variant("en", "English", "fp32", 176 * MB, listOf(hf("csukuangfj/vits-melo-tts-en", "model.onnx", "lexicon.txt", "tokens.txt")))),
            voices = listOf(Voice("0", "American", "English (US)", true), Voice("1", "British", "English (UK)", true),
                Voice("2", "Indian", "English (India)", true), Voice("3", "Australian", "English (Australia)", true), Voice("4", "Neutral", "English", true)),
            nativeEmotion = false, cloning = false, unavailable = null,
            license = "MIT", home = "https://github.com/myshell-ai/MeloTTS", englishPhonemes = true,
        ),
        Engine(
            "matcha", "Matcha-TTS", "Flow-matching TTS: very natural for its size, with the Vocos vocoder.",
            Runtime.MATCHA,
            variants = listOf(
                Variant("en_US-ljspeech", "English (LJSpeech)", "fp32", 128 * MB, listOf(
                    hf("csukuangfj/matcha-icefall-en_US-ljspeech", "model-steps-3.onnx", "tokens.txt"),
                    Source("https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/vocos-22khz-univ.onnx", listOf("vocos-22khz-univ.onnx")),
                )),
            ),
            voices = listOf(Voice("0", "LJSpeech", "English (US)", true)), nativeEmotion = false, cloning = false, unavailable = null,
            license = "MIT", home = "https://github.com/shivammehta25/Matcha-TTS", englishPhonemes = true,
        ),
        Engine(
            "f5", "F5-TTS / E2-TTS", "Flow-matching TTS that speaks in the voice of a reference recording.",
            Runtime.F5,
            variants = listOf(Variant("v1-base", "F5-TTS v1 Base (336M)", "fp16", 1421 * MB, listOf(
                hf("colaice/f5-tts-onnx", "F5_Preprocess.onnx", "F5_Transformer.onnx", "F5_Decode.onnx", "F5_Metadata.onnx"),
                hf("SWivid/F5-TTS", "F5TTS_v1_Base/vocab.txt=>vocab.txt"),
                Source("https://raw.githubusercontent.com/SWivid/F5-TTS/main/src/f5_tts/infer/examples/basic/basic_ref_en.wav", listOf("basic_ref_en.wav")),
            ))),
            voices = listOf(Voice("reference", "Reference voice", "English", true)), nativeEmotion = false, cloning = true, unavailable = null,
            license = "CC BY-NC 4.0 (weights)", home = "https://github.com/SWivid/F5-TTS",
        ),
        Engine(
            "chatterbox", "Chatterbox", "Resemble AI's TTS with a real emotion-intensity control and zero-shot cloning.",
            Runtime.CHATTERBOX,
            variants = listOf("q4" to 353 * MB, "q4f16" to 305 * MB, "fp16" to 1040 * MB, "fp32" to 2081 * MB).map { (quant, lmBytes) ->
                val lm = if (quant == "fp32") "language_model" else "language_model_$quant"
                Variant(quant, "Chatterbox (500M)", quant, lmBytes + 800 * MB, listOf(
                    hf("onnx-community/chatterbox-ONNX", "onnx/$lm.onnx", "onnx/$lm.onnx_data", "onnx/embed_tokens.onnx", "onnx/embed_tokens.onnx_data",
                        "onnx/speech_encoder.onnx", "onnx/speech_encoder.onnx_data", "tokenizer.json", "default_voice.wav"),
                    hf("danyalmalik/Chatterbox-ONNX-WebGPU", "onnx/conditional_decoder.onnx", "voices/default.bin"),
                ))
            },
            voices = listOf(Voice("default", "Default", "English", true)), nativeEmotion = true, cloning = true, unavailable = null,
            license = "MIT", home = "https://github.com/resemble-ai/chatterbox",
        ),
        Engine(
            "outetts", "OuteTTS", "A 0.6B language-model TTS (Qwen3-based) that speaks from a word-by-word speaker profile.",
            Runtime.OUTETTS,
            variants = listOf("q4f16" to 582 * MB, "int8" to 624 * MB, "q4" to 943 * MB, "fp16" to 1215 * MB, "fp32" to 2430 * MB).map { (quant, bytes) ->
                val files = if (quant == "fp32") listOf("onnx/model.onnx", "onnx/model.onnx_data") else listOf("onnx/model_$quant.onnx")
                Variant(quant, "1.0 (0.6B)", quant, bytes + 220 * MB, listOf(
                    Source("OuteAI/OuteTTS-1.0-0.6B-ONNX", files + listOf("tokenizer.json")),
                    hf("OuteAI/DAC-speech-v1.0-ONNX", "onnx/decoder_model.onnx=>dac/decoder_model.onnx"),
                    Source("https://raw.githubusercontent.com/edwko/OuteTTS/main/outetts/version/v3/default_speakers/json/en-female-1-neutral.json",
                        listOf("speakers/en-female-1-neutral.json")),
                ))
            },
            voices = listOf(Voice("en-female-1-neutral", "English female (neutral)", "English", true)), nativeEmotion = false, cloning = false, unavailable = null,
            license = "Apache 2.0", home = "https://huggingface.co/OuteAI/OuteTTS-1.0-0.6B",
        ),
        Engine(
            "orpheus", "Orpheus TTS", "Canopy Labs' 3B voice model: very natural prosody, and <laugh>, <sigh> and other tags.",
            Runtime.ORPHEUS,
            variants = listOf(
                Variant("int4-kquant", "3B", "int4 (k-quant)", 3203 * MB, listOf(hf("danyalmalik/Orpheus-3B-ONNX-WebGPU",
                    "onnx/model.onnx", "onnx/model.onnx.data", "onnx/snac_decoder_q4.onnx", "tokenizer.json"))),
            ) + listOf("q4f16" to 2183 * MB, "q4" to 2423 * MB, "quantized" to 4366 * MB, "fp16" to 6635 * MB).map { (quant, bytes) ->
                val shards = mapOf("q4f16" to 1, "q4" to 1, "quantized" to 2, "fp16" to 3).getValue(quant)
                Variant(quant, "3B", if (quant == "quantized") "int8" else quant, bytes + 30 * MB, listOf(
                    Source("onnx-community/orpheus-3b-0.1-ft-ONNX", listOf("onnx/model_$quant.onnx", "onnx/model_$quant.onnx_data") +
                        (1..shards).map { "onnx/model_$quant.onnx_data_$it" }),
                    hf("danyalmalik/Orpheus-3B-ONNX-WebGPU", "onnx/snac_decoder_q4.onnx", "tokenizer.json"),
                ))
            },
            voices = listOf("tara", "leah", "jess", "leo", "dan", "mia", "zac", "zoe").map {
                Voice(it, it.replaceFirstChar { c -> c.uppercase() }, "English", it in setOf("tara", "leah", "jess", "mia", "zoe"))
            },
            nativeEmotion = true, cloning = false, unavailable = null,
            license = "Apache 2.0 + Llama 3.2", home = "https://github.com/canopyai/Orpheus-TTS",
        ),
        Engine(
            "dia", "Dia", "Nari Labs' 1.6B dialogue model: whole conversations with laughs, sighs and natural turn-taking.",
            Runtime.DIA,
            variants = listOf("" to ("fp32 · DAC fp32" to 217 * MB), "_int8" to ("fp32 · DAC int8" to 127 * MB), "_fp16" to ("fp32 · DAC fp16" to 109 * MB)).map { (suffix, q) ->
                Variant("fp32${suffix.ifEmpty { "-dac32" }}", "1.6B", q.first, 6447 * MB + q.second, listOf(
                    hf("onnx-community/Dia-1.6B-0626-ONNX", "onnx/encoder_model.onnx", "onnx/decoder_model_merged.onnx", "onnx/decoder_model_merged.onnx_data", "config.json"),
                    hf("onnx-community/dac_44khz-ONNX", "onnx/decoder_model$suffix.onnx=>dac/decoder_model.onnx"),
                ))
            },
            voices = listOf(Voice("S1", "Speaker 1"), Voice("S2", "Speaker 2")), nativeEmotion = true, cloning = false, unavailable = null,
            license = "Apache 2.0", home = "https://github.com/nari-labs/dia",
        ),
        Engine(
            "csm", "Sesame CSM", "Sesame's 1B conversational speech model, with the Mimi codec.",
            Runtime.CSM,
            variants = listOf(Variant("1b-int4", "1B", "int4 (k-quant)", 1085 * MB, listOf(hf("danyalmalik/CSM-1B-ONNX-WebGPU",
                "onnx/backbone/model.onnx", "onnx/backbone/model.onnx.data", "onnx/depth_decoder/model.onnx", "onnx/depth_decoder/model.onnx.data",
                "onnx/text_embed_q4.onnx", "onnx/audio_embed_q4.onnx", "onnx/depth_project_q4.onnx", "onnx/mimi_decoder_q4.onnx", "tokenizer.json", "config.json")))),
            voices = listOf(Voice("0", "Speaker A"), Voice("1", "Speaker B"), Voice("2", "Speaker C"), Voice("3", "Speaker D")),
            nativeEmotion = false, cloning = false, unavailable = null,
            license = "Apache 2.0 (Mimi: CC BY 4.0)", home = "https://huggingface.co/sesame/csm-1b",
        ),
    )

    /** The engines with a settings page of their own (everything but Kokoro, which has its own). */
    val ADDITIONAL: List<Engine> get() = ALL.filter { it.id != "kokoro" }

    fun find(id: String?): Engine? = ALL.firstOrNull { it.id == id }
}
