package com.prism.launcher.compression

import com.prism.launcher.PrismSettings
import com.prism.launcher.assetcraft.AssetCraft
import com.prism.launcher.modelcraft.GameTrainer
import com.prism.launcher.modelcraft.ModelCraft
import com.prism.launcher.modelcraft.PrismNeuralVoice
import com.prism.launcher.models.InstalledModels
import com.prism.launcher.music.MusicModels
import com.prism.launcher.speech.engines.SpeechEngineStore
import com.prism.launcher.video.VideoModels
import com.prism.launcher.videocraft.VideoCraftModels
import java.io.File
import java.util.Locale

/**
 * The compression mechanisms offered by the Models page.
 *
 * These are deliberately separate from the Quant levels: quantisation changes the precision of
 * every tensor, while these change which tensors remain. Structured pruning removes whole
 * channels, heads, blocks or experts; low-rank factorization replaces projections with factors;
 * attention-only compression leaves the rest of the graph untouched.
 */
enum class CompressionMechanism(
    val id: String,
    val title: String,
    val summary: String,
) {
    STRUCTURED(
        "structured",
        "Structured / block pruning",
        "Remove whole channels, heads, blocks or experts. Shapes stay regular; no recovery fine-tune is needed for structure-only removal.",
    ),
    LOW_RANK(
        "low-rank",
        "Low-rank factorization",
        "SVD or LoRA-style factors on projections. This needs a short fine-tuning pass to recover quality.",
    ),
    ATTENTION(
        "attention",
        "Attention compression only",
        "Compress attention heads or KV projections; convolutions and feed-forward blocks are left intact.",
    ),
    KOLMOGOROV(
        "kolmogorov",
        "Kolmogorov complexity (procedural weights)",
        "Replace every weight matrix with a program that generates it: each 64-weight tile becomes a searched generator seed, a rotation and a few coordinates. During inference each tile is synthesised right before its multiply and thrown away. ~4.5 bits per weight.",
    ),
    THERMODYNAMIC(
        "thermodynamic",
        "Thermodynamic / mean-field",
        "Store each weight tile as a mixed phase: its mean field, its largest 2 % exactly (the frozen condensate), and a thermalised Gaussian bulk in 4 bits. Reconstructed tile by tile inside each multiply, never as a whole matrix.",
    );

    companion object {
        fun fromId(raw: String): CompressionMechanism? =
            entries.firstOrNull { it.id == raw.trim().lowercase(Locale.ROOT) }
    }
}

/**
 * Forced dense-FFN-to-MoE conversion methods.
 *
 * These do not prune a model that is already an MoE. They construct a new sparse architecture from
 * a dense transformer's token-wise FFN blocks, which is why none of them applies to a CNN, a flow
 * graph, a shared per-coordinate MLP or a dense autoencoder.
 */
enum class MoeConversion(
    val id: String,
    val title: String,
    val summary: String,
) {
    CMOE(
        "cmoe",
        "CMoE",
        "Profile FFN neurons on a small calibration set; keep always-on neurons in shared experts, cluster the rest into balanced routed experts, and derive the router analytically. Optional short fine-tune.",
    ),
    TOMOE(
        "tomoe",
        "ToMoE",
        "Learn a differentiable router and expert masks with dynamic structural pruning while holding a fixed active-parameter budget. Needs a conversion/training pass and checkpoint export.",
    ),
    MLPMOE(
        "mlpmoe",
        "MLPMoE",
        "Slice and sum each dense transformer MLP into static, high-cardinality experts with no gradients, calibration or router training.",
    ),
    G_MOEIFICATION(
        "g-moeification",
        "G-MoEification",
        "Generalized ReLU-free MoEfication: group FFN neurons and give inactive experts a representative value instead of zero, preserving the dense residual.",
    );

    companion object {
        fun fromId(raw: String): MoeConversion? =
            entries.firstOrNull { it.id == raw.trim().lowercase(Locale.ROOT) }
    }
}

/**
 * Every locally active model that can be the target of a compression conversion.
 *
 * The Models page is the one place that already knows about imported models and the feature
 * downloads. This gathers the *active* choice from each of those places, rather than offering every
 * installed model: a compression conversion belongs to the model that is actually being used right now.
 *
 * Cloud and mesh-hosted entries are intentionally absent. They have no local weight file to rewrite,
 * so offering them would be a button that could only fail. Built-in procedural entries are absent for
 * the same reason.
 */
object CompressionTargets {

    enum class Modality(val label: String) {
        TEXT("Text"),
        IMAGE("Image"),
        VIDEO("Video"),
        MUSIC("Music / audio generation"),
        SPEECH("Speech"),
        INTERPOLATION("Frame interpolation"),
        FACE("Face"),
        GAME("Game mesh"),
        NEURAL_VOICE("Neural voice"),
        NEURAL_COMPRESSION("Neural compression"),
    }

    data class Target(
        val path: String,
        val displayName: String,
        val modality: Modality,
        val detail: String,
    )

    fun active(): List<Target> {
        val out = LinkedHashMap<String, Target>()
        fun add(path: String?, name: String, modality: Modality) {
            val raw = path?.trim().orEmpty()
            if (raw.isEmpty() || raw == PrismSettings.CLOUD_MODEL_SENTINEL || raw.startsWith("cloud:")) return
            if (raw == PrismSettings.BUILTIN_INTERPOLATION || raw == PrismSettings.BUILTIN_AUDIO_GEN) return
            val file = File(raw)
            if (!file.isFile && !file.isDirectory) return
            out.putIfAbsent(
                raw,
                Target(
                    path = raw,
                    displayName = name.ifBlank { nameOf(raw) },
                    modality = modality,
                    detail = describe(modality, raw),
                ),
            )
        }

        val activeGame = runCatching { AssetCraft.activeGame() }.getOrNull()
        val activeGamePath = activeGame?.path ?: activeGame?.modelcraftId?.let {
            runCatching { ModelCraft.Store.datasetDir(it).absolutePath }.getOrNull()
        }

        // The feature pages hold one active path per family. This covers ModelCraft artifacts and
        // imports that the downloaded-model index does not repeat.
        listOf(
            VideoCraftModels.Kind.IMAGE,
            VideoCraftModels.Kind.AUDIO_GEN,
            VideoCraftModels.Kind.INTERPOLATION,
            VideoCraftModels.Kind.VIDEO,
            VideoCraftModels.Kind.SPEECH,
        ).forEach { kind ->
            val selected = VideoCraftModels.activePath(kind)
            if (selected.isBlank()) return@forEach
            val resolved = resolveMediaPath(kind, selected) ?: selected
            add(resolved, displayNameFor(kind, selected, resolved), modalityFor(kind))
        }

        // Video, music, face and Kokoro rows carry their active flag through the shared index.
        // Added after the feature slots so a downloaded model's folder is the target and the
        // catalogue's file inside it is removed by the nesting pass below.
        InstalledModels.catalog().filter { entry ->
            entry.active && !(entry.kind == InstalledModels.Kind.SPEECH &&
                PrismSettings.getLocalAudioModelPath().isNotBlank())
        }.forEach { entry ->
            add(
                entry.path,
                entry.displayName,
                when (entry.kind) {
                    InstalledModels.Kind.TEXT -> Modality.TEXT
                    InstalledModels.Kind.IMAGE -> Modality.IMAGE
                    InstalledModels.Kind.VIDEO -> Modality.VIDEO
                    InstalledModels.Kind.MUSIC -> Modality.MUSIC
                    InstalledModels.Kind.SPEECH -> Modality.SPEECH
                    InstalledModels.Kind.FACE -> Modality.FACE
                    InstalledModels.Kind.INTERPOLATION -> Modality.INTERPOLATION
                },
            )
        }

        // Text is active only when the local engine is the one answering, not CakeChat or a peer.
        if (PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL &&
            !PrismSettings.getUseCakeChat() &&
            PrismSettings.getSelectedP2pModel() == null
        ) {
            val path = PrismSettings.getLocalAiModelPath()
            add(path, nameOf(path), Modality.TEXT)
        }

        // Imported models are matched to the selection slot that owns their type.
        PrismSettings.getImportedModels().forEach { model ->
            if (isActiveImport(model, activeGamePath)) {
                add(model.path, model.displayName, modalityFor(model.type))
            }
        }

        // Speech engines are selected separately from the imported speech-model slot.
        if (PrismSettings.getLocalAudioModelPath().isBlank()) {
            val engine = runCatching { SpeechEngineStore.active() }.getOrNull()
            val variant = engine?.let { runCatching { SpeechEngineStore.installedVariant(it) }.getOrNull() }
            if (engine != null && variant != null) {
                add(SpeechEngineStore.dir(engine, variant).absolutePath, engine.name, Modality.SPEECH)
            }
        }

        // A Prism neural voice is a distinct weight artifact inside the active speech folder. It is
        // listed separately from the acoustic model because the two are compressed differently.
        val speechPath = PrismSettings.getLocalAudioModelPath()
        if (speechPath.isNotBlank() && File(speechPath).isFile) {
            val root = File(speechPath).parentFile
            val voice = root?.let { File(it, PrismNeuralVoice.DIRECTORY) }
            if (voice != null && File(voice, PrismNeuralVoice.WEIGHTS_FILE).isFile) {
                add(voice.absolutePath, "Neural voice · ${root.name}", Modality.NEURAL_VOICE)
            }
        }

        // A game generator is a trained weight model. Imported OBJ/PLY/GLB assets are geometry,
        // not a network, so they are not compression targets.
        if (activeGame != null && activeGamePath != null && hasGameWeights(activeGamePath)) {
            add(activeGamePath, activeGame.name, Modality.GAME)
        }

        // A bundle is the unit of compression, not one file inside it. Wan's active setting names
        // the model, while its catalogue row points at diffusion.gguf in a different import
        // location; Stable Audio's catalogue row points at its largest ONNX graph. Match normalised
        // model names within a modality, keep the folder target, and carry over the readable
        // catalogue name. Nested directories are kept: a neural voice lives inside its TTS folder
        // and is a different weight artifact.
        val nested = out.values.filter { target ->
            File(target.path).isDirectory || out.values.none { other ->
                File(other.path).isDirectory && target.path.startsWith(other.path + File.separator)
            }
        }
        val merged = LinkedHashMap<String, Target>()
        nested.forEach { target ->
            val key = target.modality.name + ":" + normalisedName(target.displayName)
            val existing = merged[key]
            if (existing == null) {
                merged[key] = target
                return@forEach
            }
            val existingIsDir = File(existing.path).isDirectory
            val targetIsDir = File(target.path).isDirectory
            val preferred = when {
                targetIsDir && !existingIsDir -> target
                else -> existing
            }
            val other = if (preferred === existing) target else existing
            merged[key] = preferred.copy(
                displayName = readableName(preferred.displayName, other.displayName),
            )
        }
        return merged.values.toList()
    }

    /**
     * What the Kolmogorov option does for a family. Kolmogorov complexity itself is uncomputable -- no
     * program can be proven the shortest -- so the conversion searches a fixed family of small
     * generator programs per tile (seeded rotation + coordinates) and keeps the best: a two-part MDL
     * code. It runs where Prism's runtime can synthesise a tile inside the multiply: ggml, which
     * llama.cpp, stable-diffusion.cpp and whisper.cpp share.
     */
    fun kolmogorovGuidance(modality: Modality): String = when (modality) {
        Modality.TEXT ->
            "Text (GGUF, llama.cpp): every matrix becomes per-tile generator programs; V and FFN-down get longer programs, the output head the longest. Inference synthesises each 64-weight tile inside the dot product and discards it."
        Modality.IMAGE, Modality.VIDEO ->
            "Image and video (GGUF, stable-diffusion.cpp): the diffusion/DiT weights become per-tile programs and are synthesised inside each multiply. Safetensors checkpoints must be converted to GGUF first; ONNX parts are not covered."
        Modality.SPEECH, Modality.MUSIC ->
            "Speech and audio: GGUF/ggml checkpoints are converted. ONNX, TFLite and MediaPipe runtimes cannot run a weight program inside their kernels, so those formats are refused rather than converted into something that only works by expanding the weights back."
        else ->
            "This family runs on ONNX Runtime, TFLite, MNN or Prism's own Kotlin networks, none of which can synthesise a weight tile inside a multiply. Converting it would only expand the weights again at load, so it is refused."
    }

    /** What the thermodynamic option does for a family; it runs where ggml multiplies (llama.cpp, stable-diffusion.cpp). */
    fun thermodynamicGuidance(modality: Modality): String = when (modality) {
        Modality.TEXT ->
            "Text (GGUF): each 256-weight tile keeps its mean, its five largest weights exactly and a 4-bit Gaussian bulk. The bulk's rotation runs on the activations inside each multiply; no tile is ever formed. (A 3-bit bulk was tried and produced broken text on a 3B model.)"
        Modality.IMAGE, Modality.VIDEO ->
            "Image and video (GGUF, stable-diffusion.cpp): the same mixed-phase tiles for the diffusion/DiT weights. Safetensors must be converted to GGUF first."
        Modality.SPEECH, Modality.MUSIC ->
            "Speech and audio: GGUF/ggml checkpoints are converted. ONNX, TFLite and MediaPipe runtimes cannot reconstruct a tile inside their kernels, so those formats are refused."
        else ->
            "This family runs on ONNX Runtime, TFLite, MNN or a Prism Kotlin network. Prism's Kotlin engine (ThermodynamicMatrix, .thermo) can hold its weights, but its loader does not use it yet, so the conversion is refused rather than producing a file nothing runs."
    }

    /** Attention-only compression is not a weight reduction for CNN/flow-only families. */
    fun applies(modality: Modality, mechanism: CompressionMechanism): Boolean = when (mechanism) {
        CompressionMechanism.ATTENTION -> modality !in setOf(
            Modality.FACE,
            Modality.INTERPOLATION,
            Modality.NEURAL_VOICE,
        )
        else -> true
    }

    /**
     * Where a forced MoE conversion can be inserted. The four papers work on token-wise transformer
     * FFN blocks; they do not apply to a convolution, a flow field, a shared per-coordinate MLP or a
     * dense autoencoder. Text gets all four because they are decoder-LLM methods. Image, video,
     * music and speech get the two training-free/generalized paths when the active core is a DiT or
     * transformer; their guidance names the CNN/U-Net/codec parts that must stay dense.
     */
    fun moeApplies(modality: Modality, mechanism: MoeConversion): Boolean = when (modality) {
        Modality.TEXT -> true
        Modality.IMAGE, Modality.VIDEO, Modality.MUSIC, Modality.SPEECH ->
            mechanism == MoeConversion.MLPMOE || mechanism == MoeConversion.G_MOEIFICATION
        Modality.FACE,
        Modality.INTERPOLATION,
        Modality.GAME,
        Modality.NEURAL_VOICE,
        Modality.NEURAL_COMPRESSION -> false
    }

    /** Why forced conversion is not offered for this family. */
    fun moeUnavailable(modality: Modality): String = when (modality) {
        Modality.FACE ->
            "Prism face models are CNN/flow graphs. They have no token-wise transformer FFN or router axis, so a forced MoE conversion would require a new architecture, not a rewrite of these weights."
        Modality.INTERPOLATION ->
            "IFNet/RIFE interpolators are flow CNNs. There is no token-wise transformer MLP to carve into experts."
        Modality.GAME ->
            "ModelCraft game heads are per-coordinate dense MLPs with optional token attention, not transformer FFN blocks. Converting one would require a new token axis and router."
        Modality.NEURAL_VOICE ->
            "The Prism neural voice is a small dense prosody network over utterance context, not a token-wise transformer FFN, so there is nothing to route."
        Modality.NEURAL_COMPRESSION ->
            "The trained vector compressor is a dense/conv autoencoder, not a transformer FFN. Converting it would change the codec format and invalidate existing archives."
        else ->
            "This target has no token-wise transformer FFN blocks to convert."
    }

    /**
     * Method-specific procedure plus the modules that must survive the conversion for this family.
     * The two are kept separate so the text does not imply that every part of a DiT or TTS pipeline
     * is replaced by experts.
     */
    fun moeGuidance(modality: Modality, mechanism: MoeConversion): String {
        val method = when (mechanism) {
            MoeConversion.CMOE ->
                "CMoE profiles FFN-neuron activations on a small calibration set, keeps high-frequency neurons in always-on shared experts, clusters the rest into balanced routed experts, and derives the router analytically. A ~2k-sample fine-tune is optional; load balance still has to be checked."
            MoeConversion.TOMOE ->
                "ToMoE learns a differentiable router/hypernetwork with dynamic structural pruning, holding each token to a fixed active-parameter budget, then exports the resulting MoE. It needs a conversion/training pass even though the original dense weights are not permanently deleted."
            MoeConversion.MLPMOE ->
                "MLPMoE deterministically slices and sums the existing MLP tensors into static, high-cardinality experts. It needs no gradients, calibration or router training; Fractal Fade and Compensated Pruning then add structured sparsity."
            MoeConversion.G_MOEIFICATION ->
                "G-MoEification does not assume ReLU sparsity: it groups FFN neurons into experts and substitutes a representative value for inactive experts instead of zero, preserving the dense residual. It needs representative calibration data, but no pretraining."
        }
        val target = when (modality) {
            Modality.TEXT ->
                "Apply it to the decoder's token-wise FFN/MLP blocks (SwiGLU/GeGLU); leave attention, embeddings, tokenizer and the output head dense. Calibrate on representative text and check perplexity, route load balance and long-context behaviour."
            Modality.IMAGE ->
                "For an image DiT, apply it only to token-wise FFN blocks; U-Net convolutions, the VAE and text encoders cannot be converted this way. Validate FID/CLIP across sampler timesteps; Dense2MoE's Taylor-metric expert initialization plus distillation is the published DiT recipe."
            Modality.VIDEO ->
                "For a video DiT, apply it only to token-wise FFN blocks; 3D U-Net/temporal convolutions and the VAE stay dense. Route per token and per timestep, and check motion and flicker over a full clip."
            Modality.MUSIC ->
                "For a music/audio DiT or transformer, apply it only to token-wise FFN blocks; the codec encoder/decoder, RVQ and waveform head stay dense. Re-render and check timing, stereo image and codec compatibility."
            Modality.SPEECH ->
                "For a transformer TTS encoder/decoder, apply it only to token-wise FFN blocks; the CNN vocoder, phoneme/speaker heads and unit bank stay dense. Run intelligibility, prosody and speaker-similarity checks."
            else -> return "Not applicable. " + moeUnavailable(modality)
        }
        return "$method $target"
    }

    /**
     * How the chosen mechanism is applied to this kind of model. The copy names the actual modules
     * or invariants that have to survive, not just the mechanism's name.
     */
    fun guidance(modality: Modality, mechanism: CompressionMechanism): String = when (modality) {
        Modality.TEXT -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Text models: remove whole attention heads, FFN channels or MoE experts. Keep the tokenizer, embeddings and output vocabulary intact, then evaluate perplexity; MoE routing must be rebalanced if experts are removed."
            CompressionMechanism.LOW_RANK ->
                "Text models: factor q/k/v/o and MLP projections with SVD, then run a short LoRA or recovery fine-tune. Rank must stay below the hidden width to save memory; leave the router and tokenizer alone."
            CompressionMechanism.ATTENTION ->
                "Text models: prune or share KV heads, or remove whole heads. This lowers attention and KV-cache cost but leaves FFN weights untouched; check long-context behaviour."
        }

        Modality.IMAGE -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Image models: prune U-Net channels or whole blocks, or DiT heads/blocks. Diffusion quality is timestep-sensitive, so validate every sampler step; keep skip-connection widths paired."
            CompressionMechanism.LOW_RANK ->
                "Image models: factor attention and FFN projections, then fine-tune. In U-Nets keep encoder and decoder channel widths matched across every skip connection."
            CompressionMechanism.ATTENTION ->
                "Image models: compress heads or tokens in DiT attention. U-Net convolutions and FFNs stay whole, so this is a small saving on a convolutional backbone."
        }

        Modality.VIDEO -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Video models: prune DiT heads/blocks or 3D U-Net channels. Temporal layers are fragile, so check motion and flicker across a full clip, not one frame."
            CompressionMechanism.LOW_RANK ->
                "Video models: factor spatial and temporal attention projections plus MLPs, then fine-tune on clips to recover temporal consistency."
            CompressionMechanism.ATTENTION ->
                "Video models: prune, pool or share attention tokens and heads across frames. This is usually the largest saving in a video transformer."
        }

        Modality.MUSIC -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Music/audio generators: prune transformer or codec channels, but preserve the codec's quantizer, sample rate and channel layout. Re-render a known prompt and check timing and stereo image."
            CompressionMechanism.LOW_RANK ->
                "Music/audio generators: factor transformer projections, then fine-tune. Keep encoder and decoder latent shapes matched; a codec with mismatched latents produces noise."
            CompressionMechanism.ATTENTION ->
                "Music/audio generators: compress attention only in transformer models. Convolutional codecs and EnCodec decoders are unaffected, so this may save little in an autoregressive codec."
        }

        Modality.SPEECH -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Speech models: prune acoustic-model or vocoder channels, keeping phoneme, speaker and waveform heads intact. Run an intelligibility and prosody check after the change."
            CompressionMechanism.LOW_RANK ->
                "Speech models: factor TTS encoder/decoder projections and fine-tune briefly. Preserve duration, pitch and speaker conditioning; a small drift is audible."
            CompressionMechanism.ATTENTION ->
                "Speech models: compress transformer TTS encoders only. CNN vocoders and the recorded unit bank stay whole; attention savings do not apply to them."
        }

        Modality.FACE -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Face models: prune channels or residual blocks in landmark, detector and portrait CNNs. Re-check landmark count and crop alignment after every export."
            CompressionMechanism.LOW_RANK ->
                "Face models: factor convolution and linear layers, then fine-tune. Keep the exact landmark topology and output shapes (478, 106, 203 points); a changed head is a broken rig."
            CompressionMechanism.ATTENTION ->
                "Face models in Prism are CNN and flow graphs. Attention-only compression has no transformer attention to target here."
        }

        Modality.INTERPOLATION -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Frame interpolators: prune IFNet/RIFE flow-CNN channels or blocks. Keep flow, occlusion mask and warp outputs aligned, and test on large motion."
            CompressionMechanism.LOW_RANK ->
                "Frame interpolators: factor flow and refinement convolutions, then fine-tune on frame triplets. Preserve the output resolution and interpolation timestep."
            CompressionMechanism.ATTENTION ->
                "Optical-flow interpolators have no attention blocks. Use structured pruning or low-rank factorization for this target."
        }

        Modality.GAME -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Game mesh generators: prune hidden channels or whole generator layers, never the mesh output head. Fine-tune and check triangle validity, scale and animation."
            CompressionMechanism.LOW_RANK ->
                "Game mesh generators: factor generator projections, then fine-tune. Keep the latent interface and mesh-decoder shapes compatible with AssetCraft."
            CompressionMechanism.ATTENTION ->
                "Only transformer-based mesh generators have attention. Dense game MLPs and imported meshes have nothing for this mechanism to compress."
        }

        Modality.NEURAL_VOICE -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Neural voices: prune only the small prosody network's hidden units, and listen to the result. The recorded unit bank is not a weight matrix and should not be pruned."
            CompressionMechanism.LOW_RANK ->
                "Neural voices: factor the prosody network's projections, then fine-tune. The recorded units dominate storage, so weight compression saves little here."
            CompressionMechanism.ATTENTION ->
                "The Prism neural voice uses a dense prosody network, not attention. There is no attention block to compress."
        }

        Modality.NEURAL_COMPRESSION -> when (mechanism) {
            CompressionMechanism.KOLMOGOROV -> kolmogorovGuidance(modality)
            CompressionMechanism.THERMODYNAMIC -> thermodynamicGuidance(modality)
            CompressionMechanism.STRUCTURED ->
                "Neural compression models: prune encoder/decoder channels, then re-measure rate-distortion. The model file is not the bitstream; shrinking the network can make every archive larger."
            CompressionMechanism.LOW_RANK ->
                "Neural compression models: factor encoder/decoder projections, then fine-tune. Keep the latent shape and entropy-coder interface unchanged or old archives stop opening."
            CompressionMechanism.ATTENTION ->
                "Neural compression models: compress attention only in transformer entropy/context blocks. Convolutional codecs and arithmetic coders remain whole."
        }
    }

    private fun isActiveImport(model: PrismSettings.ImportedModel, activeGamePath: String?): Boolean =
        when (model.type) {
            PrismSettings.MODEL_TYPE_TEXT ->
                PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL &&
                    !PrismSettings.getUseCakeChat() &&
                    PrismSettings.getSelectedP2pModel() == null &&
                    model.path == PrismSettings.getLocalAiModelPath()
            PrismSettings.MODEL_TYPE_IMAGE -> model.path == PrismSettings.getLocalImageModelPath()
            PrismSettings.MODEL_TYPE_AUDIO_GEN -> model.path == PrismSettings.getLocalAudioGenModelPath()
            PrismSettings.MODEL_TYPE_AUDIO -> model.path == PrismSettings.getLocalAudioModelPath()
            PrismSettings.MODEL_TYPE_INTERPOLATION -> model.path == PrismSettings.getLocalInterpolationModelPath()
            PrismSettings.MODEL_TYPE_VIDEO -> model.path == PrismSettings.getLocalVideoModelPath()
            PrismSettings.MODEL_TYPE_GAME ->
                model.path == activeGamePath && hasGameWeights(model.path)
            else -> false
        }

    private fun modalityFor(kind: VideoCraftModels.Kind): Modality = when (kind) {
        VideoCraftModels.Kind.IMAGE -> Modality.IMAGE
        VideoCraftModels.Kind.AUDIO_GEN -> Modality.MUSIC
        VideoCraftModels.Kind.INTERPOLATION -> Modality.INTERPOLATION
        VideoCraftModels.Kind.VIDEO -> Modality.VIDEO
        VideoCraftModels.Kind.SPEECH -> Modality.SPEECH
    }

    private fun modalityFor(type: String): Modality = when (type) {
        PrismSettings.MODEL_TYPE_TEXT -> Modality.TEXT
        PrismSettings.MODEL_TYPE_IMAGE -> Modality.IMAGE
        PrismSettings.MODEL_TYPE_VIDEO -> Modality.VIDEO
        PrismSettings.MODEL_TYPE_AUDIO_GEN -> Modality.MUSIC
        PrismSettings.MODEL_TYPE_AUDIO -> Modality.SPEECH
        PrismSettings.MODEL_TYPE_INTERPOLATION -> Modality.INTERPOLATION
        PrismSettings.MODEL_TYPE_GAME -> Modality.GAME
        else -> Modality.NEURAL_COMPRESSION
    }

    /** A menu path may be a catalogue key (`music:`, `craft:`, `video:`) rather than a file. */
    private fun resolveMediaPath(kind: VideoCraftModels.Kind, path: String): String? = when (kind) {
        VideoCraftModels.Kind.AUDIO_GEN -> when {
            path.startsWith(MusicModels.PREFIX) ->
                MusicModels.find(path.removePrefix(MusicModels.PREFIX))?.let { MusicModels.dir(it).absolutePath }
            path.startsWith(MusicModels.CRAFT_PREFIX) ->
                runCatching {
                    ModelCraft.Store.datasetDir(path.removePrefix(MusicModels.CRAFT_PREFIX)).absolutePath
                }.getOrNull()
            else -> path
        }
        VideoCraftModels.Kind.VIDEO -> if (path.startsWith(VideoModels.PREFIX)) {
            VideoModels.find(path)?.let { VideoModels.dir(it).absolutePath }
        } else {
            path
        }
        else -> path
    }

    private fun normalisedName(name: String): String =
        name.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun readableName(first: String, second: String): String =
        if (second.count { it == ' ' } > first.count { it == ' ' }) second else first

    private fun displayNameFor(
        kind: VideoCraftModels.Kind,
        selected: String,
        resolved: String,
    ): String = when (kind) {
        VideoCraftModels.Kind.VIDEO -> VideoModels.find(selected)?.name
        VideoCraftModels.Kind.AUDIO_GEN -> MusicModels.find(selected)?.name
        else -> VideoCraftModels.entries(kind).firstOrNull { it.thePath == selected }?.displayName
    } ?: nameOf(resolved)

    private fun hasGameWeights(path: String): Boolean {
        val dir = File(path)
        return dir.isDirectory && File(dir, GameTrainer.WEIGHTS_FILE).isFile
    }

    private fun nameOf(path: String): String {
        if (path.isBlank()) return ""
        return PrismSettings.getImportedModels().firstOrNull { it.path == path }?.displayName
            ?: File(path).name
    }

    private fun describe(modality: Modality, path: String): String = buildString {
        append(modality.label)
        append(" · ").append(format(path))
        val file = File(path)
        if (file.isFile) append(" · ").append(size(file.length()))
    }

    private fun format(path: String): String {
        val file = File(path)
        if (file.isDirectory) return "model folder"
        return file.extension.uppercase(Locale.ROOT).ifBlank { "weights" }
    }

    private fun size(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 -> String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}
