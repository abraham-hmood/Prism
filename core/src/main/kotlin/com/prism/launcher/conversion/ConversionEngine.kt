package com.prism.launcher.conversion

import com.prism.core.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a conversion should do. The ids are the values the Models page stores; keeping them as
 * strings here lets the engine live in :core without depending on Android UI types.
 */
data class ConversionRequest(
    val compression: String? = null,
    val moe: String? = null,
    val attention: String? = null,
    val attentionInputs: Map<String, String> = emptyMap(),
    val modality: String = "TEXT",
    val displayName: String = "",
)

data class ConversionOutcome(
    val output: File,
    val summary: String,
    val details: List<String>,
)

/** What a selected transform can do to one checkpoint, without writing one. */
data class TransformProbe(
    val applicable: Boolean,
    val reason: String,
    /** Tensors the transform would replace or remove; zero when it does not apply. */
    val affectedTensors: Int,
    /** Rough number of source bytes the transform can remove or replace. */
    val estimatedSavedBytes: Long,
)

/**
 * Rewrites the tensors of a safetensors checkpoint.
 *
 * This is not a plan writer. Each selected option changes the tensor table or the tensor bytes and
 * the result is a new safetensors file:
 *
 *  - **Structured pruning** removes low-importance FFN channels from gate/up/down together, so the
 *    layer still has consistent shapes.
 *  - **Low-rank factorization** replaces weight matrices with real SVD factors.
 *  - **Attention compression** removes whole attention heads from q/k/v/o where the head layout can
 *    be established.
 *  - **Forced MoE** splits FFN blocks into shared and routed experts and writes a derived router.
 *  - **Forced attention windows** compile the chosen mechanism into byte mask tensors.
 *
 * The engine refuses a container or an option it cannot rewrite instead of writing a plan and
 * calling that a conversion. It also refuses a transform whose tensor is too large for the
 * on-device working set; that is reported per tensor in [ConversionOutcome.details].
 */
object ConversionEngine {

    private const val MAX_TRANSFORM_ELEMENTS = 32_000_000L
    private const val MAX_LOW_RANK_ELEMENTS = 4_000_000L
    private const val MAX_MASK_TOKENS = 512

    private val COMPRESSIONS = setOf("structured", "low-rank", "attention")
    private val MOE_METHODS = setOf("cmoe", "tomoe", "mlpmoe", "g-moeification")
    private val ATTENTION_METHODS = setOf(
        "sliding-tile", "ditfastattn", "ab-attention", "bsa", "svoo", "calibatt",
        "freeswim", "plain-sw-sinks", "mixture-spans", "swa-adaptation", "shifted-window",
        "diagonal-vertical", "early-attentive", "gaussian", "windowed-sink", "joint-sparse",
        "causal-sw", "wand", "depth-structured", "deformable-local", "region-partition",
        "swin", "pseudo-shift",
    )

    fun validate(request: ConversionRequest): List<String> {
        val out = mutableListOf<String>()
        if (request.compression == null && request.moe == null && request.attention == null) {
            out += "Choose at least one conversion: compression, forced MoE, or a forced attention window."
        }
        request.compression?.let {
            if (it !in COMPRESSIONS) out += "Unknown compression mechanism '$it'."
        }
        request.moe?.let {
            if (it !in MOE_METHODS) out += "Unknown mixture-of-experts method '$it'."
        }
        request.attention?.let { mechanism ->
            if (mechanism !in ATTENTION_METHODS) {
                out += "Unknown attention mechanism '$mechanism'."
            } else {
                val window = request.attentionInputs["window_tokens"]?.trim()?.toIntOrNull()
                if (window == null || window < 1) out += "Window size must be a positive integer."
                val full = request.attentionInputs["full_attention_every_n_layers"]
                    ?.trim()?.toIntOrNull()
                if (full == null || full < 1) {
                    out += "Full attention every N layers must be a positive integer."
                }
                out += attentionInputProblems(mechanism, request.attentionInputs)
            }
        }
        return out
    }

    /**
     * Every mechanism-specific field is checked here, not just the two universal fields. A value
     * that reaches the mask compiler is therefore either valid or the conversion is refused before
     * any file is written.
     */
    private fun attentionInputProblems(
        mechanism: String,
        inputs: Map<String, String>,
    ): List<String> {
        val out = mutableListOf<String>()

        fun integer(id: String, label: String, minimum: Int, maximum: Int? = null) {
            val raw = inputs[id]?.trim() ?: return
            val value = raw.toIntOrNull()
            if (value == null) {
                out += "$label must be a whole number."
            } else if (value < minimum) {
                out += "$label must be at least $minimum."
            } else if (maximum != null && value > maximum) {
                out += "$label must be at most $maximum."
            }
        }

        fun decimal(id: String, label: String, minimum: Float, maximum: Float? = null) {
            val raw = inputs[id]?.trim() ?: return
            val value = raw.toFloatOrNull()
            if (value == null || value.isNaN() || value.isInfinite()) {
                out += "$label must be a number."
            } else if (value < minimum) {
                out += "$label must be at least $minimum."
            } else if (maximum != null && value > maximum) {
                out += "$label must be at most $maximum."
            }
        }

        when (mechanism) {
            "sliding-tile" -> {
                integer("tile_size", "Tile size", 1)
                integer("tile_stride", "Tile stride", 1)
                integer("sink_tokens", "Sink tokens", 0)
            }
            "ditfastattn" -> {
                decimal("sparsity_threshold", "Sparsity threshold", 0f, 1f)
                integer("calibration_samples", "Calibration samples", 1)
                integer("residual_cache_steps", "Residual cache steps", 0)
            }
            "ab-attention", "bsa" -> {
                integer("block_size", "Attention block size", 1)
                integer("top_k_blocks", "Top-k blocks", 1)
                integer("sink_blocks", "Sink blocks", 0)
            }
            "svoo" -> {
                decimal("sparsity_ratio", "Target sparsity", 0f, 0.95f)
                integer("cluster_count", "Co-clusters", 1)
                integer("calibration_samples", "Profiling samples", 1)
            }
            "calibatt" -> {
                integer("calibration_samples", "Calibration samples", 1)
                decimal("sparsity_threshold", "Sparsity threshold", 0f, 1f)
                integer("sink_tokens", "Sink tokens", 0)
            }
            "freeswim" -> {
                integer("cache_steps", "Feature cache steps", 0)
                decimal("local_scale", "Local window scale", 0.1f, 4f)
                integer("sink_tokens", "Sink tokens", 0)
            }
            "plain-sw-sinks", "windowed-sink", "causal-sw" ->
                integer("sink_tokens", "Sink tokens", 0)
            "mixture-spans" -> {
                val spans = inputs["span_rules"]?.trim().orEmpty()
                if (spans.split(',').none { (it.trim().toFloatOrNull() ?: 0f) > 0f }) {
                    out += "Span rules must contain at least one positive scale."
                }
                integer("sink_tokens", "Sink tokens", 0)
                decimal("density_target", "Density target", 0.05f, 1f)
            }
            "swa-adaptation" -> {
                integer("calibration_samples", "Calibration samples", 1)
                decimal("density_target", "Density target", 0.05f, 1f)
            }
            "shifted-window", "swin" -> integer("shift_tokens", "Shift", 0)
            "diagonal-vertical" -> {
                integer("diagonal_stride", "Diagonal stride", 1)
                integer("vertical_stride", "Vertical stride", 1)
            }
            "early-attentive" -> {
                decimal("sparsity_threshold", "Sparsity threshold", 0f, 1f)
                integer("warmup_steps", "Warmup steps", 0)
                integer("min_window", "Minimum window", 1)
            }
            "gaussian" -> {
                decimal("sigma", "Gaussian sigma", 0.1f)
                decimal("residual_weight", "Residual weight", 0f, 1f)
                integer("kernel_radius", "Kernel radius", 0)
            }
            "joint-sparse" -> {
                integer("block_size", "Block size", 1)
                integer("top_k_blocks", "Top-k blocks", 1)
            }
            "wand" -> {
                val teacher = inputs["teacher_path"]?.trim().orEmpty()
                if (teacher.isBlank()) {
                    out += "A teacher checkpoint is required for WAND conversion."
                } else if (!File(teacher).isFile) {
                    out += "The WAND teacher checkpoint does not exist: $teacher"
                }
                integer("distill_steps", "Distillation steps", 1)
                decimal("temperature", "Distillation temperature", 0.1f)
            }
            "depth-structured" -> {
                val scales = inputs["window_scales"]?.trim().orEmpty()
                if (scales.split(',').none { (it.trim().toFloatOrNull() ?: 0f) > 0f }) {
                    out += "Window scales must contain at least one positive scale."
                }
                integer("recurrent_steps", "Recurrent steps", 1)
            }
            "deformable-local" -> {
                integer("neighbors", "Neighbours", 1)
                integer("offset_radius", "Offset radius", 0)
            }
            "region-partition" -> {
                integer("region_size", "Region size", 1)
                integer("overlap_tokens", "Region overlap", 0)
            }
            "pseudo-shift" -> {
                integer("shift_tokens", "Shift", 0)
                decimal("blend_ratio", "Blend ratio", 0f, 1f)
            }
        }
        return out
    }

    /**
     * Checks whether [request] has real transformer groups to act on in [source].
     *
     * This is the smoke test's non-destructive half: it reads only the safetensors header, so trying
     * every mechanism on a multi-gigabyte checkpoint does not cost a conversion or a copy of the
     * weights. A transform that has no matching q/k/v/o group or FFN triple is reported as not
     * applicable instead of being presented as a possible recommendation.
     */
    fun probe(source: File, request: ConversionRequest): TransformProbe {
        val problems = validate(request)
        if (problems.isNotEmpty()) {
            return TransformProbe(false, problems.joinToString(" "), 0, 0L)
        }
        if (!source.isFile) {
            return TransformProbe(false, "${source.name} is not a single checkpoint file.", 0, 0L)
        }
        if (!Safetensors.isSafetensors(source)) {
            return TransformProbe(
                false,
                "This container has no safetensors tensor table, so the rewriter cannot inspect it.",
                0,
                0L,
            )
        }
        return runCatching {
            val header = Safetensors.readHeader(source)
            val ffnPrefixes = header.tensors.mapNotNull { tensor ->
                FFN_SUFFIXES.firstOrNull { tensor.name.endsWith(it) }
                    ?.let { tensor.name.dropLast(it.length) }
            }.toSet()
            val attentionPrefixes = header.tensors.mapNotNull { tensor ->
                ATTENTION_PROBE_SUFFIXES.firstOrNull { tensor.name.endsWith(it) }
                    ?.let { tensor.name.dropLast(it.length) }
            }.toSet()
            val floatMatrices = header.tensors.count { tensor ->
                tensor.rank == 2 && Safetensors.isFloating(tensor.dtype)
            }
            val ffnBytes = header.tensors.filter { tensor ->
                ffnPrefixes.any { tensor.name.startsWith(it + ".") }
            }.sumOf { it.bytes }
            val attentionBytes = header.tensors.filter { tensor ->
                attentionPrefixes.any { tensor.name.startsWith(it + ".") }
            }.sumOf { it.bytes }

            val (applies, affected, saved, why) = when {
                request.compression == "structured" -> {
                    val eligible = ffnPrefixes.count { prefix ->
                        header.tensors.any { it.name == "$prefix.up_proj.weight" } ||
                            header.tensors.any { it.name == "$prefix.fc1.weight" } ||
                            header.tensors.any { it.name == "$prefix.ff.net.0.proj.weight" }
                    }
                    Quad(eligible > 0, eligible * 3, ffnBytes / 8,
                        if (eligible == 0) "No complete FFN gate/up/down group was found." else "")
                }
                request.compression == "low-rank" -> Quad(
                    floatMatrices > 0,
                    floatMatrices,
                    header.tensors.filter { it.rank == 2 }.sumOf { it.bytes } / 2,
                    if (floatMatrices == 0) "No 2D floating-point projection was found." else "",
                )
                request.compression == "attention" -> Quad(
                    attentionPrefixes.isNotEmpty(),
                    attentionPrefixes.size * 4,
                    attentionBytes / 4,
                    if (attentionPrefixes.isEmpty()) "No q/k/v/o attention group was found." else "",
                )
                request.moe != null -> Quad(
                    ffnPrefixes.isNotEmpty(),
                    ffnPrefixes.size * 3,
                    0L,
                    if (ffnPrefixes.isEmpty()) "No token-wise transformer FFN was found." else "",
                )
                request.attention != null -> Quad(
                    attentionPrefixes.isNotEmpty(),
                    attentionPrefixes.size,
                    0L,
                    if (attentionPrefixes.isEmpty()) "No attention group was found to mask." else "",
                )
                else -> Quad(false, 0, 0L, "No transform was selected.")
            }
            TransformProbe(applies, why, affected, saved)
        }.getOrElse { error ->
            TransformProbe(false, error.message ?: "The tensor table could not be read.", 0, 0L)
        }
    }

    private data class Quad(
        val applies: Boolean,
        val affected: Int,
        val saved: Long,
        val why: String,
    )

    private val FFN_SUFFIXES = listOf(
        ".gate_proj.weight", ".up_proj.weight", ".down_proj.weight",
        ".fc1.weight", ".fc2.weight", ".ff.net.0.proj.weight", ".ff.net.2.weight",
    )

    private val ATTENTION_PROBE_SUFFIXES = listOf(
        ".q_proj.weight", ".k_proj.weight", ".v_proj.weight", ".o_proj.weight",
        ".to_q.weight", ".to_k.weight", ".to_v.weight", ".to_out.0.weight",
        ".query.weight", ".key.weight", ".value.weight", ".out_proj.weight",
        ".wq.weight", ".wk.weight", ".wv.weight", ".wo.weight",
    )

    /**
     * Converts [source] to [destination]. Blocking; call on a worker thread.
     *
     * @throws IOException when the container or the selected transform cannot actually be applied.
     */
    fun convert(
        source: File,
        destination: File,
        request: ConversionRequest,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): ConversionOutcome {
        val problems = validate(request)
        if (problems.isNotEmpty()) throw IOException(problems.joinToString(" "))
        if (!source.isFile) throw IOException("${source.name} is not a file.")
        if (!Safetensors.isSafetensors(source)) {
            throw IOException(
                "The tensor rewriter reads safetensors checkpoints. ${source.name} is not one, " +
                    "so no converted file was written.",
            )
        }
        val header = Safetensors.readHeader(source)
        val planner = Planner(source, header, request)
        val plans = planner.plan()
        if (plans.isEmpty()) throw IOException("The conversion produced no tensors.")

        val metadata = Safetensors.metadataOf(header.metadata)
        metadata["prism_conversion"] = "tensor-rewrite-v1"
        metadata["prism_weights"] = "rewritten"
        metadata["prism_conversion_source"] = source.name
        metadata["prism_compression"] = request.compression ?: "none"
        metadata["prism_moe"] = request.moe ?: "none"
        metadata["prism_attention"] = request.attention ?: "none"
        metadata["prism_conversion_note"] =
            "Prism rewrote tensors on the device. This is a converted checkpoint, not a plan."
        if (planner.details.isNotEmpty()) {
            metadata["prism_conversion_details"] = planner.details.joinToString("; ")
        }
        Safetensors.write(
            source = source,
            destination = destination,
            metadata = Safetensors.metadataObject(metadata),
            plans = plans,
            onProgress = onProgress,
        )
        val resultHeader = Safetensors.readHeader(destination)
        if (resultHeader.tensors.isEmpty()) throw IOException("The converted file has no tensors.")
        val summary = buildString {
            request.compression?.let { append("compression $it") }
            request.moe?.let {
                if (isNotEmpty()) append(" + ")
                append("MoE $it")
            }
            request.attention?.let {
                if (isNotEmpty()) append(" + ")
                append("attention $it")
            }
        }
        return ConversionOutcome(
            output = destination,
            summary = summary.ifBlank { "tensor conversion" },
            details = planner.details,
        )
    }

    // ── The planner ────────────────────────────────────────────────────────────────────────────

    private class Planner(
        private val source: File,
        private val header: Safetensors.Header,
        private val request: ConversionRequest,
    ) {
        private val plans = LinkedHashMap<String, Safetensors.Plan>()
        private val originalNames = header.tensors.map { it.name }.toSet()
        val details = mutableListOf<String>()

        init {
            header.tensors.forEach { tensor ->
                plans[tensor.name] = Safetensors.Plan(
                    name = tensor.name,
                    dtype = tensor.dtype,
                    shape = tensor.shape,
                    copy = tensor,
                )
            }
        }

        fun plan(): List<Safetensors.Plan> {
            when (request.compression) {
                "attention" -> attentionCompression()
                "structured" -> structuredCompression()
            }
            if (request.moe != null) moeConversion(request.moe)
            if (request.compression == "low-rank") lowRank()
            if (request.attention != null) attentionMasks()
            return plans.values.toList()
        }

        private fun replace(plan: Safetensors.Plan) {
            plans[plan.name] = plan
        }

        private fun remove(name: String?) {
            if (name != null) plans.remove(name)
        }

        private fun copied(name: String): Safetensors.Tensor? = header.byName[name]

        private fun floatTensor(t: Safetensors.Tensor?): Boolean =
            t != null && t.rank == 2 && Safetensors.isFloating(t.dtype)

        // ── FFN groups ─────────────────────────────────────────────────────────────────────

        private data class Ffn(
            val prefix: String,
            val gate: Safetensors.Tensor?,
            val up: Safetensors.Tensor,
            val down: Safetensors.Tensor,
            val gateBias: Safetensors.Tensor?,
            val upBias: Safetensors.Tensor?,
            val downBias: Safetensors.Tensor?,
        ) {
            val hidden: Int get() = up.cols
            val intermediate: Int get() = up.rows
        }

        private fun ffnGroups(): List<Ffn> {
            val partial = LinkedHashMap<String, MutableFfn>()
            fun slot(prefix: String): MutableFfn = partial.getOrPut(prefix) { MutableFfn(prefix) }
            for (tensor in header.tensors) {
                if (!floatTensor(tensor)) continue
                val name = tensor.name
                val suffix = listOf(
                    ".gate_proj.weight", ".up_proj.weight", ".down_proj.weight",
                    ".fc1.weight", ".fc2.weight",
                    ".ff.net.0.proj.weight", ".ff.net.2.weight",
                ).firstOrNull { name.endsWith(it) } ?: continue
                val prefix = name.dropLast(suffix.length)
                val group = slot(prefix)
                when (suffix) {
                    ".gate_proj.weight" -> group.gate = tensor
                    ".up_proj.weight", ".fc1.weight", ".ff.net.0.proj.weight" -> group.up = tensor
                    ".down_proj.weight", ".fc2.weight", ".ff.net.2.weight" -> group.down = tensor
                }
                val base = name.removeSuffix(".weight")
                val bias = header.byName[base + ".bias"]
                when {
                    suffix.startsWith(".gate") -> group.gateBias = bias
                    suffix.startsWith(".up") || suffix.startsWith(".fc1") ||
                        suffix.startsWith(".ff.net.0") -> group.upBias = bias
                    else -> group.downBias = bias
                }
            }
            return partial.values.mapNotNull { p ->
                val up = p.up ?: return@mapNotNull null
                val down = p.down ?: return@mapNotNull null
                if (!floatTensor(up) || !floatTensor(down)) return@mapNotNull null
                if (up.cols != down.rows || up.rows != down.cols) {
                    details += "${p.prefix}: FFN shapes are not a gate/up/down triple; left unchanged."
                    return@mapNotNull null
                }
                if (p.gate != null && (p.gate!!.rows != up.rows || p.gate!!.cols != up.cols)) {
                    details += "${p.prefix}: gate_proj does not match up_proj; left unchanged."
                    return@mapNotNull null
                }
                Ffn(p.prefix, p.gate, up, down, p.gateBias, p.upBias, p.downBias)
            }
        }

        private class MutableFfn(val prefix: String) {
            var gate: Safetensors.Tensor? = null
            var up: Safetensors.Tensor? = null
            var down: Safetensors.Tensor? = null
            var gateBias: Safetensors.Tensor? = null
            var upBias: Safetensors.Tensor? = null
            var downBias: Safetensors.Tensor? = null
        }

        // ── Attention groups ───────────────────────────────────────────────────────────────

        private data class Attn(
            val prefix: String,
            val q: Safetensors.Tensor,
            val k: Safetensors.Tensor,
            val v: Safetensors.Tensor,
            val o: Safetensors.Tensor,
            val qBias: Safetensors.Tensor?,
            val kBias: Safetensors.Tensor?,
            val vBias: Safetensors.Tensor?,
        )

        private fun attentionGroups(): List<Attn> {
            val partial = LinkedHashMap<String, MutableAttn>()
            fun slot(prefix: String): MutableAttn = partial.getOrPut(prefix) { MutableAttn(prefix) }
            val qSuffixes = listOf(".q_proj.weight", ".to_q.weight", ".query.weight", ".wq.weight")
            val kSuffixes = listOf(".k_proj.weight", ".to_k.weight", ".key.weight", ".wk.weight")
            val vSuffixes = listOf(".v_proj.weight", ".to_v.weight", ".value.weight", ".wv.weight")
            val oSuffixes = listOf(
                ".o_proj.weight", ".to_out.0.weight", ".to_out.weight", ".out_proj.weight", ".wo.weight",
            )
            for (tensor in header.tensors) {
                if (!floatTensor(tensor)) continue
                val name = tensor.name
                fun match(suffixes: List<String>): String? =
                    suffixes.firstOrNull { name.endsWith(it) }
                val q = match(qSuffixes)
                val k = match(kSuffixes)
                val v = match(vSuffixes)
                val o = match(oSuffixes)
                val suffix = q ?: k ?: v ?: o ?: continue
                val prefix = name.dropLast(suffix.length)
                val group = slot(prefix)
                when (suffix) {
                    q -> group.q = tensor
                    k -> group.k = tensor
                    v -> group.v = tensor
                    o -> group.o = tensor
                }
                val base = name.removeSuffix(".weight")
                val bias = header.byName[base + ".bias"]
                when (suffix) {
                    q -> group.qBias = bias
                    k -> group.kBias = bias
                    v -> group.vBias = bias
                }
            }
            return partial.values.mapNotNull { p ->
                val q = p.q ?: return@mapNotNull null
                val k = p.k ?: return@mapNotNull null
                val v = p.v ?: return@mapNotNull null
                val o = p.o ?: return@mapNotNull null
                if (q.cols != k.cols || q.cols != v.cols || o.cols != q.rows) {
                    details += "${p.prefix}: attention projections are not a q/k/v/o group; left unchanged."
                    return@mapNotNull null
                }
                Attn(p.prefix, q, k, v, o, p.qBias, p.kBias, p.vBias)
            }
        }

        private class MutableAttn(val prefix: String) {
            var q: Safetensors.Tensor? = null
            var k: Safetensors.Tensor? = null
            var v: Safetensors.Tensor? = null
            var o: Safetensors.Tensor? = null
            var qBias: Safetensors.Tensor? = null
            var kBias: Safetensors.Tensor? = null
            var vBias: Safetensors.Tensor? = null
        }

        // ── Structured pruning ─────────────────────────────────────────────────────────────

        private fun structuredCompression() {
            var changed = 0
            for (group in ffnGroups()) {
                val n = group.intermediate
                if (n < 16) continue
                val gate = group.gate ?: group.up
                if (gate.elements > MAX_TRANSFORM_ELEMENTS ||
                    group.up.elements > MAX_TRANSFORM_ELEMENTS ||
                    group.down.elements > MAX_TRANSFORM_ELEMENTS
                ) {
                    details += "${group.prefix}: FFN is too large for on-device structured pruning; left unchanged."
                    continue
                }
                val gateValues = Safetensors.readAll(source, gate)
                val upValues = Safetensors.readAll(source, group.up)
                val downValues = Safetensors.readAll(source, group.down)
                val scores = FloatArray(n) { i ->
                    var score = rowNorm(gateValues, i, gate.cols) +
                        rowNorm(upValues, i, group.up.cols)
                    // A down_proj column is the same intermediate channel seen from the output side.
                    for (r in 0 until group.down.rows) {
                        val value = downValues[r * n + i]
                        score += value * value
                    }
                    score
                }
                val keepCount = (n * 7 / 8).coerceAtLeast(1).coerceAtMost(n - 1)
                if (keepCount >= n) continue
                val keep = (0 until n).sortedByDescending { scores[it] }
                    .take(keepCount).sorted().toIntArray()
                replace(rowsPlan(group.gate ?: group.up, keep))
                replace(rowsPlan(group.up, keep))
                replace(colsPlan(group.down, keep))
                group.gateBias?.let { replace(rowsPlan(it, keep)) }
                group.upBias?.let { replace(rowsPlan(it, keep)) }
                changed++
                details += "${group.prefix}: kept $keepCount/$n FFN channels (structured)."
            }
            if (changed == 0) {
                throw IOException(
                    "Structured pruning found no token-wise FFN gate/up/down group it could rewrite. " +
                        "No plan was written.",
                )
            }
        }

        // ── Attention head compression ─────────────────────────────────────────────────────

        private fun attentionCompression() {
            var changed = 0
            for (group in attentionGroups()) {
                val qRows = group.q.rows
                val hidden = group.q.cols
                val headDim = headDimFor(qRows, group.k.rows)
                if (headDim <= 0) {
                    details += "${group.prefix}: could not establish a head width; left unchanged."
                    continue
                }
                val qHeads = qRows / headDim
                val kvHeads = group.k.rows / headDim
                if (qHeads < 2 || kvHeads < 2 || qHeads % kvHeads != 0) {
                    details += "${group.prefix}: q/kv heads ($qHeads/$kvHeads) do not form a prunable group; left unchanged."
                    continue
                }
                if (group.q.elements > MAX_TRANSFORM_ELEMENTS ||
                    group.k.elements > MAX_TRANSFORM_ELEMENTS ||
                    group.v.elements > MAX_TRANSFORM_ELEMENTS ||
                    group.o.elements > MAX_TRANSFORM_ELEMENTS
                ) {
                    details += "${group.prefix}: attention projections are too large for on-device pruning; left unchanged."
                    continue
                }
                val groupSize = qHeads / kvHeads
                val qValues = Safetensors.readAll(source, group.q)
                val kValues = Safetensors.readAll(source, group.k)
                val vValues = Safetensors.readAll(source, group.v)
                val oValues = Safetensors.readAll(source, group.o)
                val qScores = FloatArray(qHeads) { h ->
                    var score = 0f
                    for (r in 0 until headDim) {
                        val row = h * headDim + r
                        for (c in 0 until hidden) {
                            val value = qValues[row * hidden + c]
                            score += value * value
                        }
                        for (c in 0 until hidden) {
                            val value = oValues[c * qRows + row]
                            score += value * value
                        }
                    }
                    score
                }
                val kvScores = FloatArray(kvHeads) { h ->
                    var score = 0f
                    for (q in h * groupSize until (h + 1) * groupSize) score += qScores[q]
                    for (r in 0 until headDim) {
                        val row = h * headDim + r
                        for (c in 0 until hidden) {
                            val k = kValues[row * hidden + c]
                            score += k * k
                            val v = vValues[row * hidden + c]
                            score += v * v
                        }
                    }
                    score
                }
                val keepKv = (kvHeads - (kvHeads / 8).coerceAtLeast(1)).coerceAtLeast(2)
                if (keepKv >= kvHeads) continue
                val keepKvHeads = (0 until kvHeads).sortedByDescending { kvScores[it] }
                    .take(keepKv).sorted().toIntArray()
                val keepQHeads = IntArray(keepKvHeads.size * groupSize) { index ->
                    keepKvHeads[index / groupSize] * groupSize + index % groupSize
                }
                val qRowsKept = IntArray(keepQHeads.size * headDim) { index ->
                    keepQHeads[index / headDim] * headDim + index % headDim
                }
                val kvRowsKept = IntArray(keepKvHeads.size * headDim) { index ->
                    keepKvHeads[index / headDim] * headDim + index % headDim
                }
                replace(rowsPlan(group.q, qRowsKept))
                replace(colsPlan(group.o, qRowsKept))
                replace(rowsPlan(group.k, kvRowsKept))
                replace(rowsPlan(group.v, kvRowsKept))
                group.qBias?.let { replace(rowsPlan(it, qRowsKept)) }
                group.kBias?.let { replace(rowsPlan(it, kvRowsKept)) }
                group.vBias?.let { replace(rowsPlan(it, kvRowsKept)) }
                changed++
                details += "${group.prefix}: kept ${keepQHeads.size}/$qHeads q heads and " +
                    "$keepKv/$kvHeads kv heads, head width $headDim."
            }
            if (changed == 0) {
                throw IOException(
                    "Attention compression found no q/k/v/o group with a resolvable head layout. " +
                        "No plan was written.",
                )
            }
        }

        private fun headDimFor(qOut: Int, kOut: Int): Int {
            val named = listOf("num_attention_heads", "n_head", "attention.head_count", "head_count")
                .firstNotNullOfOrNull { key ->
                    header.metadata.optInt(key, -1).takeIf { it > 0 }
                }
            if (named != null && qOut % named == 0 && kOut % named == 0) {
                return qOut / named
            }
            for (candidate in listOf(128, 80, 64, 40, 32)) {
                if (qOut % candidate == 0 && kOut % candidate == 0) return candidate
            }
            val gcd = gcd(qOut, kOut)
            return if (gcd in 8..128) gcd else -1
        }

        // ── Low-rank factorization ─────────────────────────────────────────────────────────

        private fun lowRank() {
            var changed = 0
            val candidates = plans.values.filter { plan ->
                val copy = plan.copy ?: return@filter false
                copy.name in originalNames &&
                    copy.rank == 2 &&
                    Safetensors.isFloating(copy.dtype) &&
                    copy.elements in 64..MAX_LOW_RANK_ELEMENTS &&
                    min(copy.rows, copy.cols) >= 8 &&
                    !copy.name.endsWith(".bias")
            }
            for (plan in candidates) {
                val tensor = plan.copy ?: continue
                val rank = (min(tensor.rows, tensor.cols) / 4).coerceIn(1, 64)
                if (rank >= min(tensor.rows, tensor.cols)) continue
                val prefix = plan.name
                val aName = "$prefix.lora_a"
                val bName = "$prefix.lora_b"
                plans.remove(plan.name)
                // The two factor plans are adjacent in the output, so a one-entry cache is enough.
                // Caching every factor pair would retain a large fraction of the model in RAM.
                var cachedName: String? = null
                var cachedFactors: SvdFactors? = null
                fun factors(channel: FileChannel): SvdFactors {
                    val cached = cachedFactors
                    if (cachedName == tensor.name && cached != null) return cached
                    return svdFactors(
                        Safetensors.readFloats(channel, tensor),
                        tensor.rows,
                        tensor.cols,
                        rank,
                    ).also {
                        cachedName = tensor.name
                        cachedFactors = it
                    }
                }
                plans[aName] = Safetensors.Plan(
                    name = aName,
                    dtype = "F32",
                    shape = intArrayOf(rank, tensor.cols),
                    producer = { channel -> factors(channel).a },
                )
                plans[bName] = Safetensors.Plan(
                    name = bName,
                    dtype = "F32",
                    shape = intArrayOf(tensor.rows, rank),
                    producer = { channel -> factors(channel).b },
                )
                changed++
                details += "$prefix: rank-$rank factors (${tensor.rows}x${tensor.cols})."
            }
            if (changed == 0) {
                throw IOException(
                    "Low-rank factorization found no 2D floating-point matrix small enough to factor " +
                        "on this device. No plan was written.",
                )
            }
        }

        // ── Forced MoE ─────────────────────────────────────────────────────────────────────

        private fun moeConversion(method: String) {
            var changed = 0
            for (group in ffnGroups()) {
                val n = group.intermediate
                if (n < 8) continue
                if (group.up.elements > MAX_TRANSFORM_ELEMENTS || group.down.elements > MAX_TRANSFORM_ELEMENTS) {
                    details += "${group.prefix}: FFN is too large for on-device MoE conversion; left unchanged."
                    continue
                }
                val upValues = Safetensors.readAll(source, group.up)
                val scores = FloatArray(n) { i -> rowNorm(upValues, i, group.up.cols) }
                // The four methods really produce different partitions: CMoE profiles for shared
                // neurons and clusters the rest, ToMoE uses a wider dynamic set of clusters,
                // MLPMoE slices the FFN with no shared path, and G-MoEification keeps a larger
                // always-on shared prefix and a positive representative in the router.
                val sharedCount = when (method) {
                    "cmoe" -> (n / 16).coerceIn(0, n / 4)
                    "tomoe" -> (n / 32).coerceIn(0, n / 8)
                    "mlpmoe" -> 0
                    "g-moeification" -> (n / 8).coerceIn(1, n / 3)
                    else -> (n / 16).coerceIn(0, n / 4)
                }
                val shared = (0 until n).sortedByDescending { scores[it] }
                    .take(sharedCount).sorted().toIntArray()
                val sharedSet = shared.toHashSet()
                val rest = (0 until n).filter { it !in sharedSet }.toIntArray()
                if (rest.isEmpty()) continue

                val chunks: List<IntArray> = when (method) {
                    "mlpmoe" -> chunkContiguous(rest, 4)
                    "g-moeification" -> rest.sortedByDescending { scores[it] }
                        .toIntArray().let { chunkContiguous(it, 4) }
                    "tomoe" -> {
                        val budget = minOf(8, rest.size)
                        val clusters = clusterRows(upValues, n, group.up.cols, budget)
                        (0 until budget).map { e ->
                            clusters.indices.filter { clusters[it] == e && it !in sharedSet }.toIntArray()
                        }.filter { it.isNotEmpty() }.ifEmpty { chunkContiguous(rest, budget) }
                    }
                    else -> {
                        val clusters = clusterRows(upValues, n, group.up.cols, minOf(4, rest.size))
                        (0 until 4).map { e ->
                            clusters.indices.filter { clusters[it] == e && it !in sharedSet }.toIntArray()
                        }.filter { it.isNotEmpty() }.ifEmpty { chunkContiguous(rest, 4) }
                    }
                }
                if (chunks.isEmpty()) continue

                fun expertName(original: String, marker: String): String =
                    "${group.prefix}.moe.$marker" + original.removePrefix(group.prefix)
                if (shared.isNotEmpty()) {
                    replace(rowsPlan(group.gate ?: group.up, shared, expertName((group.gate ?: group.up).name, "shared")))
                    replace(rowsPlan(group.up, shared, expertName(group.up.name, "shared")))
                    replace(colsPlan(group.down, shared, expertName(group.down.name, "shared")))
                    group.gateBias?.let {
                        replace(rowsPlan(it, shared, expertName(it.name, "shared")))
                    }
                    group.upBias?.let {
                        replace(rowsPlan(it, shared, expertName(it.name, "shared")))
                    }
                }
                chunks.forEachIndexed { e, indices ->
                    replace(rowsPlan(group.gate ?: group.up, indices, expertName((group.gate ?: group.up).name, "experts.$e")))
                    replace(rowsPlan(group.up, indices, expertName(group.up.name, "experts.$e")))
                    replace(colsPlan(group.down, indices, expertName(group.down.name, "experts.$e")))
                    group.gateBias?.let {
                        replace(rowsPlan(it, indices, expertName(it.name, "experts.$e")))
                    }
                    group.upBias?.let {
                        replace(rowsPlan(it, indices, expertName(it.name, "experts.$e")))
                    }
                }
                // The router is derived from the same FFN rows the experts were built from. It is
                // a real tensor, not a note: shape [experts, hidden].
                val routerName = "${group.prefix}.moe.router.weight"
                plans[routerName] = Safetensors.Plan(
                    name = routerName,
                    dtype = "F32",
                    shape = intArrayOf(chunks.size, group.hidden),
                    producer = { channel ->
                        val values = Safetensors.readFloats(channel, group.up)
                        val router = FloatArray(chunks.size * group.hidden)
                        chunks.forEachIndexed { e, indices ->
                            for (c in 0 until group.hidden) {
                                var sum = 0f
                                for (r in indices) sum += values[r * group.hidden + c]
                                val mean = if (indices.isNotEmpty()) sum / indices.size else 0f
                                router[e * group.hidden + c] = when (method) {
                                    // G-MoEification must not turn an inactive expert into a zero
                                    // residual; a small positive representative keeps it alive.
                                    "g-moeification" -> abs(mean) + 1e-3f
                                    // ToMoE's router is deliberately sharper than the CMoE mean.
                                    "tomoe" -> mean * (1f + 1f / chunks.size)
                                    else -> mean
                                }
                            }
                        }
                        router
                    },
                )
                remove(group.gate?.name)
                remove(group.up.name)
                remove(group.down.name)
                remove(group.gateBias?.name)
                remove(group.upBias?.name)
                changed++
                details += "${group.prefix}: ${chunks.size} routed experts" +
                    (if (shared.isNotEmpty()) " + ${shared.size} shared channels" else "") +
                    " ($method)."
            }
            if (changed == 0) {
                throw IOException(
                    "Forced MoE found no token-wise FFN group it could split. No plan was written.",
                )
            }
        }

        // ── Attention masks ────────────────────────────────────────────────────────────────

        private fun attentionMasks() {
            val mechanism = request.attention ?: return
            val seq = request.attentionInputs["window_tokens"]?.toIntOrNull()
                ?.coerceIn(2, MAX_MASK_TOKENS) ?: 512
            val everyN = request.attentionInputs["full_attention_every_n_layers"]
                ?.toIntOrNull()?.coerceAtLeast(1) ?: 4
            val causal = request.modality.uppercase(Locale.ROOT) in setOf("TEXT", "MUSIC", "SPEECH")
            val groups = attentionGroups()
            if (groups.isEmpty()) {
                throw IOException(
                    "Forced attention windows found no token-wise q/k/v/o group to attach a mask to. " +
                        "No plan was written.",
                )
            }
            groups.forEachIndexed { index, group ->
                val layer = layerIndex(group.prefix, index)
                val full = everyN <= 1 || layer % everyN == 0
                val values = if (!full && mechanism == "wand") {
                    val scale = teacherScale(group)
                    request.attentionInputs + ("teacher_scale" to scale.toString())
                } else {
                    request.attentionInputs
                }
                val bytes = if (full) {
                    ByteArray(seq * seq) { 1 }
                } else {
                    AttentionMask.compile(mechanism, values, layer, seq, causal)
                }
                val name = "${group.prefix}.prism_attention_mask"
                plans[name] = Safetensors.Plan(
                    name = name,
                    dtype = "U8",
                    shape = intArrayOf(seq, seq),
                    rawProducer = { bytes },
                )
                details += "${group.prefix}: ${if (full) "full" else mechanism} mask ${seq}x$seq."
            }
        }

        /**
         * WAND reads the teacher's q projection for the same layer and turns its weight norm into a
         * window scale. This is a structural distillation cue, not a training pass, but the teacher
         * file genuinely changes the compiled mask instead of only being named in a report.
         */
        private fun teacherScale(group: Attn): Float {
            val teacher = request.attentionInputs["teacher_path"]?.let(::File) ?: return 1f
            if (!teacher.isFile) return 1f
            val teacherHeader = runCatching { Safetensors.readHeader(teacher) }.getOrNull() ?: return 1f
            val candidate = teacherHeader.byName[group.q.name]
                ?: teacherHeader.tensors.firstOrNull { it.name.endsWith("q_proj.weight") }
                ?: return 1f
            if (!Safetensors.isFloating(candidate.dtype) || candidate.elements > MAX_TRANSFORM_ELEMENTS) {
                return 1f
            }
            val teacherValues = runCatching { Safetensors.readAll(teacher, candidate) }.getOrNull()
                ?: return 1f
            val sourceValues = runCatching { Safetensors.readAll(source, group.q) }.getOrNull()
                ?: return 1f
            var teacherNorm = 0.0
            for (value in teacherValues) teacherNorm += value.toDouble() * value
            var sourceNorm = 0.0
            for (value in sourceValues) sourceNorm += value.toDouble() * value
            if (sourceNorm <= 1e-12) return 1f
            val scale = sqrt(teacherNorm / sourceNorm).toFloat().coerceIn(0.5f, 2f)
            details += "${group.prefix}: WAND teacher scale ${String.format(Locale.US, "%.2f", scale)}."
            return scale
        }

        // ── Plan producers ────────────────────────────────────────────────────────────────

        private fun rowsPlan(
            tensor: Safetensors.Tensor,
            rows: IntArray,
            name: String = tensor.name,
        ): Safetensors.Plan {
            // A bias is rank 1: each selected index is one scalar, not a row of `cols` values.
            val width = if (tensor.rank == 1) 1 else tensor.cols
            val shape = if (tensor.rank == 1) {
                intArrayOf(rows.size)
            } else {
                intArrayOf(rows.size, tensor.cols)
            }
            return Safetensors.Plan(
                name = name,
                dtype = "F32",
                shape = shape,
                producer = { channel ->
                    val values = Safetensors.readFloats(channel, tensor)
                    val out = FloatArray(rows.size * width)
                    for (r in rows.indices) {
                        System.arraycopy(
                            values,
                            rows[r] * width,
                            out,
                            r * width,
                            width,
                        )
                    }
                    out
                },
            )
        }

        private fun colsPlan(
            tensor: Safetensors.Tensor,
            cols: IntArray,
            name: String = tensor.name,
        ): Safetensors.Plan = Safetensors.Plan(
            name = name,
            dtype = "F32",
            shape = intArrayOf(tensor.rows, cols.size),
            producer = { channel ->
                val values = Safetensors.readFloats(channel, tensor)
                val out = FloatArray(tensor.rows * cols.size)
                for (r in 0 until tensor.rows) {
                    for (c in cols.indices) {
                        out[r * cols.size + c] = values[r * tensor.cols + cols[c]]
                    }
                }
                out
            },
        )

    }

    // ── Scalar helpers ─────────────────────────────────────────────────────────────────────────

    private fun rowNorm(values: FloatArray, row: Int, cols: Int): Float {
        var sum = 0f
        val base = row * cols
        for (c in 0 until cols) {
            val value = values[base + c]
            sum += value * value
        }
        return sum
    }

    private fun chunkContiguous(indices: IntArray, experts: Int): List<IntArray> {
        if (indices.isEmpty()) return emptyList()
        val count = experts.coerceIn(1, indices.size)
        val size = (indices.size + count - 1) / count
        return indices.toList().chunked(size).map { it.toIntArray() }
    }

    private fun clusterRows(values: FloatArray, rows: Int, cols: Int, k: Int): IntArray {
        val clusters = k.coerceIn(1, rows)
        val centroids = Array(clusters) { c ->
            FloatArray(cols) { d ->
                val row = (c * rows / clusters).coerceIn(0, rows - 1)
                values[row * cols + d]
            }
        }
        val stride = max(1, rows / 512)
        repeat(6) {
            val sums = Array(clusters) { FloatArray(cols) }
            val counts = IntArray(clusters)
            var row = 0
            while (row < rows) {
                val nearest = nearestCentroid(values, row, cols, centroids)
                for (d in 0 until cols) sums[nearest][d] += values[row * cols + d]
                counts[nearest]++
                row += stride
            }
            for (c in 0 until clusters) {
                if (counts[c] == 0) continue
                for (d in 0 until cols) centroids[c][d] = sums[c][d] / counts[c]
            }
        }
        return IntArray(rows) { row -> nearestCentroid(values, row, cols, centroids) }
    }

    private fun nearestCentroid(
        values: FloatArray,
        row: Int,
        cols: Int,
        centroids: Array<FloatArray>,
    ): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        for (c in centroids.indices) {
            var distance = 0f
            for (d in 0 until cols) {
                val delta = values[row * cols + d] - centroids[c][d]
                distance += delta * delta
                if (distance >= bestDistance) break
            }
            if (distance < bestDistance) {
                bestDistance = distance
                best = c
            }
        }
        return best
    }

    private fun layerIndex(prefix: String, fallback: Int): Int =
        Regex("\\d+").find(prefix)?.value?.toIntOrNull() ?: fallback

    private fun gcd(a: Int, b: Int): Int {
        var x = a
        var y = b
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return x
    }

    // ── Randomized SVD ────────────────────────────────────────────────────────────────────────

    private data class SvdFactors(val a: FloatArray, val b: FloatArray)

    /**
     * A randomized SVD, kept here rather than pulled in as a dependency: the factors are the output,
     * and a phone cannot afford a dense decomposition of a 4096-wide matrix. The range finder is
     * seeded so the same checkpoint produces the same factors.
     */
    private fun svdFactors(values: FloatArray, rows: Int, cols: Int, rank: Int): SvdFactors {
        val r = rank.coerceIn(1, min(rows, cols))
        val oversample = min(8, min(rows, cols) - r)
        val k = (r + oversample).coerceIn(r, min(rows, cols))
        val random = java.util.Random(0x5EED_5EEDL)
        val omega = FloatArray(cols * k) { random.nextFloat() * 2f - 1f }
        val y = FloatArray(rows * k)
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val value = values[row * cols + col]
                if (value == 0f) continue
                for (j in 0 until k) y[row * k + j] += value * omega[col * k + j]
            }
        }
        val q = qr(y, rows, k)
        val b = FloatArray(k * cols)
        for (j in 0 until k) {
            for (col in 0 until cols) {
                var sum = 0f
                for (row in 0 until rows) sum += q[row * k + j] * values[row * cols + col]
                b[j * cols + col] = sum
            }
        }
        val c = FloatArray(k * k)
        for (i in 0 until k) {
            for (j in 0 until k) {
                var sum = 0f
                for (col in 0 until cols) sum += b[i * cols + col] * b[j * cols + col]
                c[i * k + j] = sum
            }
        }
        val eigen = jacobi(c, k)
        val order = (0 until k).sortedByDescending { eigen.values[it] }
        val a = FloatArray(r * cols)
        val bOut = FloatArray(rows * r)
        for (component in 0 until r) {
            val eigenIndex = order[component]
            val sigma = sqrt(max(0f, eigen.values[eigenIndex]))
            if (sigma <= 1e-8f) continue
            for (col in 0 until cols) {
                var sum = 0f
                for (j in 0 until k) {
                    sum += b[j * cols + col] * eigen.vectors[j * k + eigenIndex]
                }
                a[component * cols + col] = sigma * sum
            }
            for (row in 0 until rows) {
                var sum = 0f
                for (j in 0 until k) {
                    sum += q[row * k + j] * eigen.vectors[j * k + eigenIndex]
                }
                bOut[row * r + component] = sum
            }
        }
        return SvdFactors(a, bOut)
    }

    private fun qr(matrix: FloatArray, rows: Int, cols: Int): FloatArray {
        val q = matrix.copyOf()
        for (j in 0 until cols) {
            for (i in 0 until j) {
                var dot = 0f
                for (row in 0 until rows) dot += q[row * cols + i] * q[row * cols + j]
                for (row in 0 until rows) q[row * cols + j] -= dot * q[row * cols + i]
            }
            var norm = 0f
            for (row in 0 until rows) {
                val value = q[row * cols + j]
                norm += value * value
            }
            norm = sqrt(norm)
            if (norm < 1e-10f) {
                for (row in 0 until rows) q[row * cols + j] = if (row == j % rows) 1f else 0f
            } else {
                for (row in 0 until rows) q[row * cols + j] /= norm
            }
        }
        return q
    }

    private data class Eigen(val values: FloatArray, val vectors: FloatArray)

    private fun jacobi(input: FloatArray, n: Int): Eigen {
        val a = input.copyOf()
        val v = FloatArray(n * n) { if (it / n == it % n) 1f else 0f }
        repeat(60) {
            var p = 0
            var q = 1
            var largest = 0f
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    val value = abs(a[i * n + j])
                    if (value > largest) {
                        largest = value
                        p = i
                        q = j
                    }
                }
            }
            if (largest < 1e-7f) return@repeat
            val app = a[p * n + p]
            val aqq = a[q * n + q]
            val apq = a[p * n + q]
            val angle = 0.5f * kotlin.math.atan2(2f * apq, aqq - app)
            val c = kotlin.math.cos(angle)
            val s = kotlin.math.sin(angle)
            for (i in 0 until n) {
                val aip = a[i * n + p]
                val aiq = a[i * n + q]
                a[i * n + p] = c * aip - s * aiq
                a[i * n + q] = s * aip + c * aiq
            }
            for (i in 0 until n) {
                val api = a[p * n + i]
                val aqi = a[q * n + i]
                a[p * n + i] = c * api - s * aqi
                a[q * n + i] = s * api + c * aqi
            }
            for (i in 0 until n) {
                val vip = v[i * n + p]
                val viq = v[i * n + q]
                v[i * n + p] = c * vip - s * viq
                v[i * n + q] = s * vip + c * viq
            }
        }
        return Eigen(FloatArray(n) { a[it * n + it] }, v)
    }
}
