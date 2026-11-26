package com.prism.launcher.compression

import com.prism.launcher.compression.CompressionTargets.Modality
import java.util.Locale

/**
 * One field a forced attention-window conversion needs.
 *
 * The two universal fields are added by [AttentionWindows.inputsFor]; the rest describe the
 * mechanism-specific choices. Numeric fields are range-checked before a conversion request is
 * accepted; text fields are things like a teacher checkpoint or a comma-separated span rule.
 */
data class AttentionInputSpec(
    val id: String,
    val label: String,
    val hint: String,
    val defaultValue: String,
    val numeric: Boolean = false,
    val decimal: Boolean = false,
    val minimum: Double = 0.0,
    val maximum: Double? = null,
    val required: Boolean = true,
)

private fun integerInput(
    id: String,
    label: String,
    hint: String,
    default: String,
    minimum: Double = 1.0,
    maximum: Double? = null,
) = AttentionInputSpec(
    id = id,
    label = label,
    hint = hint,
    defaultValue = default,
    numeric = true,
    minimum = minimum,
    maximum = maximum,
)

/** An integer field where zero is a meaningful "off" value, e.g. sink tokens. */
private fun optionalIntegerInput(id: String, label: String, hint: String, default: String) =
    integerInput(id, label, hint, default, minimum = 0.0)

private fun decimalInput(
    id: String,
    label: String,
    hint: String,
    default: String,
    minimum: Double = 0.0,
    maximum: Double? = null,
) = AttentionInputSpec(
    id = id,
    label = label,
    hint = hint,
    defaultValue = default,
    numeric = true,
    decimal = true,
    minimum = minimum,
    maximum = maximum,
)

/** A 0..1 fraction: a threshold, a target density or a residual weight. */
private fun ratioInput(id: String, label: String, hint: String, default: String) =
    decimalInput(id, label, hint, default, minimum = 0.0, maximum = 1.0)

private fun textInput(
    id: String,
    label: String,
    hint: String,
    default: String = "",
    required: Boolean = true,
) = AttentionInputSpec(
    id = id,
    label = label,
    hint = hint,
    defaultValue = default,
    required = required,
)

/**
 * Forced sliding-window / sparse-attention conversion strategies.
 *
 * These are architectural changes: they decide which query-key pairs a layer is allowed to see.
 * They do not remove weights, and they only apply to a token-wise transformer attention block.
 * A convolutional face or flow interpolator has attention-shaped tensors but no token sequence to
 * window, so it is deliberately not offered.
 */
enum class AttentionWindowMechanism(
    val id: String,
    val title: String,
    val summary: String,
    val targets: Set<Modality>,
    val extraInputs: List<AttentionInputSpec>,
) {
    SLIDING_TILE(
        "sliding-tile",
        "Sliding tile attention",
        "Tile the token grid and let each query tile attend only to key tiles inside a 3D local window.",
        setOf(Modality.VIDEO, Modality.MUSIC, Modality.SPEECH, Modality.NEURAL_VOICE),
        listOf(
            integerInput("tile_size", "Tile size (tokens per axis)", "e.g. 8; the 3D tile is cubed", "8"),
            integerInput("tile_stride", "Tile stride (tokens)", "How far the query tile advances", "4"),
            optionalIntegerInput("sink_tokens", "Sink tokens", "Always-visible prefix; 0 disables", "4"),
        ),
    ),
    DITFASTATTN(
        "ditfastattn",
        "DiTFastAttn",
        "Window attention with residual sharing, calibrated per layer and reused across denoising steps and CFG branches.",
        setOf(Modality.IMAGE, Modality.VIDEO, Modality.MUSIC),
        listOf(
            ratioInput("sparsity_threshold", "Sparsity threshold", "e.g. 0.05 importance cut-off", "0.05"),
            integerInput("calibration_samples", "Calibration samples", "Prompts used to choose the layer plan", "4"),
            optionalIntegerInput("residual_cache_steps", "Residual cache steps", "Steps that share the full-attention residual", "4"),
        ),
    ),
    AB_ATTENTION(
        "ab-attention",
        "AB-Attention",
        "Adaptive block-sparse attention with a per-head block size and a top-k block budget.",
        setOf(Modality.TEXT, Modality.IMAGE, Modality.VIDEO, Modality.MUSIC, Modality.SPEECH),
        listOf(
            integerInput("block_size", "Attention block size", "Tokens per query/key block", "64"),
            integerInput("top_k_blocks", "Top-k blocks", "Blocks kept per query block", "8"),
            optionalIntegerInput("sink_blocks", "Sink blocks", "Prefix blocks always kept; 0 disables", "0"),
        ),
    ),
    BSA(
        "bsa",
        "BSA",
        "Block-sparse attention with a fixed block partition, top-k block selection and optional sink blocks.",
        setOf(Modality.TEXT, Modality.IMAGE, Modality.VIDEO, Modality.MUSIC, Modality.SPEECH),
        listOf(
            integerInput("block_size", "Block size", "Tokens per block", "64"),
            integerInput("top_k_blocks", "Top-k blocks", "Blocks selected per query", "8"),
            optionalIntegerInput("sink_blocks", "Sink blocks", "Always-visible prefix blocks", "0"),
        ),
    ),
    SVOO(
        "svoo",
        "SVOO",
        "Offline layer-wise sparsity profiling plus online query/key co-clustering for video attention.",
        setOf(Modality.VIDEO),
        listOf(
            ratioInput("sparsity_ratio", "Target sparsity", "0..1, e.g. 0.5", "0.5"),
            integerInput("cluster_count", "Co-clusters", "Query/key clusters per layer", "16"),
            integerInput("calibration_samples", "Profiling samples", "Clips used for the offline profile", "8"),
        ),
    ),
    CALIBATT(
        "calibatt",
        "CalibAtt",
        "Calibrate token-pair importance on representative video prompts, then compile a sparse attention mask.",
        setOf(Modality.IMAGE, Modality.VIDEO),
        listOf(
            integerInput("calibration_samples", "Calibration samples", "Prompts used for calibration", "8"),
            ratioInput("sparsity_threshold", "Sparsity threshold", "0..1 importance cut-off", "0.05"),
            optionalIntegerInput("sink_tokens", "Sink tokens", "Prefix tokens always kept", "4"),
        ),
    ),
    FREESWIM(
        "freeswim",
        "FreeSwim",
        "Inward sliding windows for high-resolution video, with a full-attention branch and cached global features.",
        setOf(Modality.VIDEO),
        listOf(
            optionalIntegerInput("cache_steps", "Feature cache steps", "Denoising steps that reuse global features", "4"),
            decimalInput("local_scale", "Local window scale", "Multiplier on the native window", "1.0"),
            optionalIntegerInput("sink_tokens", "Sink tokens", "Prefix kept visible to every local token", "4"),
        ),
    ),
    PLAIN_SW_SINKS(
        "plain-sw-sinks",
        "Plain sliding window attention + attention sinks",
        "Recent-token window plus a small always-visible prefix so early tokens are not lost.",
        setOf(Modality.TEXT, Modality.IMAGE, Modality.VIDEO, Modality.MUSIC, Modality.SPEECH),
        listOf(optionalIntegerInput("sink_tokens", "Sink tokens", "Always-visible prefix", "4")),
    ),
    MIXTURE_SPANS(
        "mixture-spans",
        "Mixture of attention spans",
        "Heterogeneous per-head spans chosen by calibration: each head gets a sink plus an elastic local window.",
        setOf(Modality.TEXT, Modality.MUSIC, Modality.SPEECH),
        listOf(
            textInput("span_rules", "Span rules", "Comma-separated scales, e.g. 0.25,0.5,1.0", "0.25,0.5,1.0"),
            optionalIntegerInput("sink_tokens", "Sink tokens", "Prefix always visible", "4"),
            ratioInput("density_target", "Density target", "0..1 average attention density", "0.5"),
        ),
    ),
    SWA_ADAPTATION(
        "swa-adaptation",
        "Sliding window attention adaptation",
        "Choose window density per layer or head from calibration instead of applying one global window.",
        setOf(Modality.TEXT, Modality.VIDEO, Modality.MUSIC, Modality.SPEECH),
        listOf(
            textInput("adaptation_layers", "Adaptation layers", "Layer pattern, e.g. 0-11; empty means all", "", required = false),
            ratioInput("density_target", "Density target", "0..1 retained attention density", "0.5"),
            integerInput("calibration_samples", "Calibration samples", "Examples used to fit the windows", "8"),
        ),
    ),
    SHIFTED_WINDOW(
        "shifted-window",
        "Shifted window attention",
        "Shift the window grid between blocks so information crosses fixed window boundaries.",
        setOf(Modality.IMAGE, Modality.VIDEO),
        listOf(optionalIntegerInput("shift_tokens", "Shift (tokens)", "Half a window is a common choice", "4")),
    ),
    DIAGONAL_VERTICAL(
        "diagonal-vertical",
        "Diagonal + vertical sparse attention",
        "Keep diagonal and vertical bands of the attention matrix, dropping the distant quadrants.",
        setOf(Modality.IMAGE, Modality.VIDEO),
        listOf(
            integerInput("diagonal_stride", "Diagonal stride", "Distance between retained diagonals", "2"),
            integerInput("vertical_stride", "Vertical stride", "Distance between retained vertical bands", "2"),
        ),
    ),
    EARLY_ATTENTIVE(
        "early-attentive",
        "Early attentive sparsification",
        "Sparsify attention early in the layer or denoising schedule with a threshold and warmup.",
        setOf(Modality.TEXT, Modality.IMAGE, Modality.VIDEO),
        listOf(
            ratioInput("sparsity_threshold", "Sparsity threshold", "0..1 score cut-off", "0.05"),
            optionalIntegerInput("warmup_steps", "Warmup steps", "Keep full attention for this many steps", "2"),
            integerInput("min_window", "Minimum window", "Never shrink below this many tokens", "64"),
        ),
    ),
    GAUSSIAN(
        "gaussian",
        "Gaussian / residual Gaussian self-attention",
        "Apply a Gaussian distance bias to local attention, optionally retaining a residual full-attention path.",
        setOf(Modality.TEXT, Modality.IMAGE, Modality.VIDEO, Modality.MUSIC, Modality.SPEECH),
        listOf(
            decimalInput("sigma", "Gaussian sigma", "Spatial/temporal decay", "1.0"),
            ratioInput("residual_weight", "Residual weight", "0..1 full-attention residual", "0.1"),
            optionalIntegerInput("kernel_radius", "Kernel radius", "Neighbourhood radius in tokens", "2"),
        ),
    ),
    WINDOWED_SINK(
        "windowed-sink",
        "Windowed sink attention",
        "A local sliding window with dedicated sink tokens kept outside the eviction budget.",
        setOf(Modality.TEXT, Modality.IMAGE, Modality.VIDEO, Modality.MUSIC, Modality.SPEECH),
        listOf(optionalIntegerInput("sink_tokens", "Sink tokens", "Prefix reserved as sinks", "4")),
    ),
    JOINT_SPARSE(
        "joint-sparse",
        "Joint sparse attention",
        "Select query and key blocks jointly under one top-k budget rather than independently.",
        setOf(Modality.TEXT, Modality.IMAGE, Modality.VIDEO),
        listOf(
            integerInput("block_size", "Block size", "Tokens per query/key block", "64"),
            integerInput("top_k_blocks", "Top-k blocks", "Joint block budget", "8"),
        ),
    ),
    CAUSAL_SW(
        "causal-sw",
        "Causal sliding-window attention",
        "A causal recent-token window with a small prefix sink, preserving the left-to-right mask.",
        setOf(Modality.TEXT, Modality.MUSIC, Modality.SPEECH),
        listOf(optionalIntegerInput("sink_tokens", "Sink tokens", "Prefix tokens always visible", "4")),
    ),
    WAND(
        "wand",
        "Windowed attention + knowledge distillation (WAND-style)",
        "Replace full attention with windows, then distill the full-attention teacher back into the windowed layers.",
        setOf(Modality.IMAGE, Modality.VIDEO),
        listOf(
            textInput("teacher_path", "Teacher checkpoint", "Full-attention checkpoint used for distillation"),
            integerInput("distill_steps", "Distillation steps", "Optimizer steps for recovery", "100"),
            decimalInput("temperature", "Distillation temperature", "Soft-target temperature", "2.0"),
        ),
    ),
    DEPTH_STRUCTURED(
        "depth-structured",
        "Depth-structured / multi-scale recurrent windows",
        "Use different window scales at different depths, with recurrent state carrying coarse context.",
        setOf(Modality.VIDEO, Modality.MUSIC),
        listOf(
            textInput("window_scales", "Window scales", "Comma-separated per-depth scales", "1,2,4"),
            integerInput("recurrent_steps", "Recurrent steps", "Passes of coarse context", "2"),
        ),
    ),
    DEFORMABLE_LOCAL(
        "deformable-local",
        "Deformable / local attention",
        "Learn a small offset per query token and attend to its local neighbourhood instead of a rigid grid.",
        setOf(Modality.IMAGE, Modality.VIDEO),
        listOf(
            integerInput("neighbors", "Neighbours", "Local keys sampled per query", "8"),
            optionalIntegerInput("offset_radius", "Offset radius", "Maximum learned offset in tokens", "2"),
        ),
    ),
    REGION_PARTITION(
        "region-partition",
        "Window or region-partitioned attention",
        "Partition the token grid into regions and attend within each region, optionally with overlap.",
        setOf(Modality.IMAGE, Modality.VIDEO),
        listOf(
            integerInput("region_size", "Region size", "Tokens per region side", "64"),
            optionalIntegerInput("overlap_tokens", "Region overlap", "Tokens shared by adjacent regions", "0"),
        ),
    ),
    SWIN(
        "swin",
        "Swin / shifted window attention",
        "Non-overlapping window attention with cyclic shifts that connect neighbouring windows.",
        setOf(Modality.IMAGE, Modality.VIDEO),
        listOf(optionalIntegerInput("shift_tokens", "Shift (tokens)", "Cyclic shift between stages", "4")),
    ),
    PSEUDO_SHIFT(
        "pseudo-shift",
        "Pseudo shifted window attention",
        "Approximate a shifted window with interpolation or padding instead of physically moving tokens.",
        setOf(Modality.IMAGE, Modality.VIDEO),
        listOf(
            optionalIntegerInput("shift_tokens", "Shift (tokens)", "Approximate shift amount", "4"),
            ratioInput("blend_ratio", "Blend ratio", "0..1 interpolation blend", "0.5"),
        ),
    );

    companion object {
        fun fromId(raw: String): AttentionWindowMechanism? =
            entries.firstOrNull { it.id == raw.trim().lowercase(Locale.ROOT) }
    }
}

object AttentionWindows {

    private val WINDOW_SIZE = integerInput(
        "window_tokens",
        "Window size (tokens)",
        "How many recent tokens each query can see",
        "512",
    )
    private val FULL_ATTENTION = integerInput(
        "full_attention_every_n_layers",
        "Full attention every N layers",
        "1 means every layer is full; 4 means one full layer every four",
        "4",
    )

    /** Universal fields first, then the selected mechanism's own fields. */
    fun inputsFor(mechanism: AttentionWindowMechanism): List<AttentionInputSpec> =
        buildList {
            add(WINDOW_SIZE)
            add(FULL_ATTENTION)
            addAll(mechanism.extraInputs)
        }

    fun applies(mechanism: AttentionWindowMechanism, modality: Modality): Boolean =
        modality in mechanism.targets

    fun firstFor(modality: Modality): AttentionWindowMechanism? =
        AttentionWindowMechanism.entries.firstOrNull { applies(it, modality) }

    /**
     * What is wrong with [values] for [mechanism], empty when the conversion may run.
     *
     * Text fields are only checked for emptiness: a layer pattern, a span list or a checkpoint path
     * cannot be validated without the model file. Numeric bounds come from the spec so a calibration
     * count cannot be zero and a density cannot exceed one.
     */
    fun problems(
        mechanism: AttentionWindowMechanism,
        values: Map<String, String>,
    ): List<String> {
        val out = mutableListOf<String>()
        inputsFor(mechanism).forEach { spec ->
            val raw = values[spec.id]?.trim().orEmpty()
            if (raw.isEmpty()) {
                if (spec.required) out += "${spec.label} is required."
                return@forEach
            }
            if (!spec.numeric) return@forEach
            val value = raw.toDoubleOrNull()
            if (value == null || value.isNaN() || value.isInfinite()) {
                out += "${spec.label} must be a number."
                return@forEach
            }
            val minimum = spec.minimum
            val maximum = spec.maximum
            if (value < minimum) {
                out += "${spec.label} must be at least ${formatBound(minimum)}."
            } else if (maximum != null && value > maximum) {
                out += "${spec.label} must be at most ${formatBound(maximum)}."
            }
        }
        return out
    }

    private fun formatBound(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

    fun unavailable(modality: Modality): String = when (modality) {
        Modality.FACE ->
            "Prism face models are CNN/flow graphs. They have no token-wise transformer self-attention to window, so none of the sliding-window conversions can be inserted without a new architecture."
        Modality.INTERPOLATION ->
            "IFNet/RIFE interpolators are flow CNNs. There is no token-wise self-attention to window."
        Modality.GAME ->
            "ModelCraft game heads are per-coordinate MLPs with optional token attention, not transformer attention blocks. A windowing conversion would require a new token axis and attention layer."
        Modality.NEURAL_COMPRESSION ->
            "The trained vector compressor is a dense/conv autoencoder, not a transformer attention stack. A windowed conversion would change the codec and invalidate existing archives."
        Modality.NEURAL_VOICE ->
            "Only Sliding tile attention has a compatible audio-context path for the neural voice. The listed transformer-only strategies do not apply to its dense prosody network."
        else ->
            "No compatible transformer attention block was found for this model family."
    }

    /**
     * Method summary plus the parts that must survive in this model family. The mechanism text is
     * intentionally separate from the target text: a windowed conversion for a video DiT must not read as
     * if it could replace the VAE or the text encoder.
     */
    fun guidance(mechanism: AttentionWindowMechanism, modality: Modality): String {
        val target = when (modality) {
            Modality.TEXT ->
                "Target the decoder's token-wise self-attention. Preserve the tokenizer, embeddings, output vocabulary and causal mask. Validate long-context retrieval and perplexity, not only a local sample."
            Modality.IMAGE ->
                "Target attention inside DiT blocks only. U-Net convolutions, the VAE and text encoders have no token window to replace. Validate FID/CLIP across sampler timesteps."
            Modality.VIDEO ->
                "Target video-DiT self-attention only. 3D U-Net and temporal convolutions stay dense; check a full clip for flicker and motion, not a single frame."
            Modality.MUSIC ->
                "Target transformer/DiT attention only. The codec encoder/decoder, RVQ and waveform head stay dense. Re-render a known prompt and check timing, stereo and codec compatibility."
            Modality.SPEECH ->
                "Target transformer TTS attention only. The CNN vocoder, phoneme/speaker heads and recorded unit bank stay dense. Check intelligibility, prosody and speaker similarity."
            Modality.NEURAL_VOICE ->
                "Treat the audio-context stream as the token sequence; the recorded unit bank and prosody outputs stay intact. Test unseen sentences and long pauses."
            else -> return unavailable(modality)
        }
        return "${mechanism.summary} $target"
    }
}
