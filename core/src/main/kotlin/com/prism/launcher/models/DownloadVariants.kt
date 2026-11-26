package com.prism.launcher.models

/**
 * The quantisations a model's own repository publishes, and the levels Prism can apply
 * itself when it publishes none of them.
 *
 * A published level is a file name the plan already carries (`dit_q4.onnx` beside `dit.onnx`).
 * That is what keeps a prebuilt choice honest: it filters [ModelDownloads.Source]s Prism was going
 * to fetch anyway, never a rewritten URL that might name a file the repository does not have.
 *
 * ## One list, every model
 *
 * [LEVELS] is the complete order the download pickers show. A repository that publishes one of
 * them is fetched at that level; a repository that does not publish the chosen level is fetched as
 * published and quantised on the device, layer by layer. [resolve] is that decision, made once so
 * video, music, face, speech and text pages cannot disagree about it.
 */
object DownloadVariants {

    /** The token for a build that carries no quantisation marker in its name. */
    const val FULL = "FULL"

    /** The explicit "leave this model alone" choice in the download picker. */
    const val NONE = "NONE"

    /**
     * Every download picker's quantisation options, in the order the user asked for them.
     *
     * These are the suffixes shared by the GGUF, safetensors and ONNX quantisers; each file's own
     * container decides which of the three actually runs. The low-bit entries are real levels, not
     * labels: binary/ternary/quaternary/quinary are packed formats in all three implementations.
     */
    val LEVELS = listOf(
        "Q2_K", "Q3_K_S", "Q4_0", "Q4_K_S", "Q4_K_M", "Q5_K_M", "Q6_K", "Q8_0",
        "Binary", "Ternary", "Quaternary", "Quinary",
        // Sub-1-bit residual binary factors (PrismQuantizer.Level.LITTLEBIT); language-model GGUFs only. A file they
        // cannot apply to is left as downloaded.
        "LittleBit", "LittleBit-2",
    )

    /** The stored suffix's display row, with the two special plans spelled out. */
    fun displayName(level: String): String = when (level) {
        NONE -> "No quantization"
        FULL -> "Full precision"
        else -> level
    }

    /** True when [level] is one of the on-device levels. */
    fun isOnDeviceLevel(level: String): Boolean = level in LEVELS

    /** True when at least one file in this plan is a container the quantiser can read. */
    fun supportsOnDeviceQuantisation(sources: List<ModelDownloads.Source>): Boolean =
        sources.flatMap { it.paths }.any { spec ->
            val path = spec.substringBefore("=>")
            // A folder source is resolved into individual files only when the download starts;
            // treat it as capable so a repository whose weights live under `onnx/` still gets the
            // on-device choices. Non-quantisable members are left untouched by the download loop.
            path.endsWith("/") ||
                path.substringAfterLast('.', "").lowercase() in setOf("gguf", "safetensors", "onnx")
        }

    /** The on-device levels, or empty when no file in the plan can be rewritten. */
    fun onDeviceLevels(sources: List<ModelDownloads.Source>): List<String> =
        if (supportsOnDeviceQuantisation(sources)) LEVELS else emptyList()

    /**
     * The picker's options: "No quantization", all on-device levels, then any published build whose
     * name is not one of them (FP16, I8, Q3_K_M ...). Always non-empty.
     *
     * [includeOnDevice] is false for a plan whose runtime cannot load the Prism safetensors layout
     * (image checkpoints loaded by stable-diffusion.cpp, for example). Such a page still shows the
     * builds the repository published, but never offers a level that would replace a loadable file
     * with one the runtime rejects.
     */
    fun choices(
        published: List<String> = emptyList(),
        includeOnDevice: Boolean = true,
    ): List<String> {
        val options = ArrayList<String>(LEVELS.size + published.size + 1)
        options += NONE
        if (includeOnDevice) options += LEVELS
        options += published
        return options.distinct()
    }

    /**
     * A resolved download: the files to fetch and the level to apply after they arrive.
     *
     * [onDeviceLevel] is null when the plan already contains the chosen build, and non-null when
     * the files must be downloaded first and quantised in place.
     */
    data class Resolved(val sources: List<ModelDownloads.Source>, val onDeviceLevel: String?)

    /**
     * Decides what [level] means for [sources]. This is the only place that decision is made.
     *
     * A published build is downloaded as it is. A level the repository does not publish is applied
     * on-device to the best build the repository does have -- not to every alternative, which would
     * fetch gigabytes the run is about to rewrite anyway.
     */
    fun resolve(sources: List<ModelDownloads.Source>, level: String): Resolved {
        val published = levels(sources)
        if (level == NONE) {
            return Resolved(if (published.isEmpty()) sources else restrict(sources, published.first()), null)
        }
        if (level in published) return Resolved(restrict(sources, level), null)
        if (level in LEVELS && supportsOnDeviceQuantisation(sources)) {
            val base = if (published.isEmpty()) sources else restrict(sources, published.first())
            return Resolved(base, level)
        }
        // An unknown stored value degrades to the published build rather than to a run that can
        // only fail. The picker no longer offers such a value, but settings survive upgrades.
        return Resolved(if (published.isEmpty()) sources else restrict(sources, published.first()), null)
    }

    private val TOKEN = Regex(
        "(?i)(?:Q8_0|Q6_K|Q5_K_M|Q5_K_S|Q4_K_M|Q4_K_S|Q4_K_L|Q4_0|Q3_K_S|Q3_K_M|Q3_K_L|Q2_K|" +
            "IQ\\d(?:_[A-Z0-9]+)+|INT8|INT4|FP16|BF16|Q8|Q4|F16|I8|I4)"
    )

    /**
     * The quantisation token in a repository file name, or null when it carries none.
     *
     * Only the file's own name is inspected, so `Q4_K_M/model.gguf` is not mistaken for a
     * full-precision build: repositories do sometimes put each level in its own folder. This is
     * public because the LLM picker reads the same token from Hugging Face's file listing; keeping
     * one parser is what stops its labels and this plan from disagreeing about "published".
     */
    fun quantToken(name: String): String? =
        TOKEN.find(name.substringAfterLast('/'))?.value?.uppercase()

    /**
     * Containers that hold weights AND carry the quantisation in their name. `.data` companions and
     * JSON tokenizers are deliberately absent: they belong to whichever build is being fetched, so
     * restricting a plan must never drop them.
     */
    private val WEIGHTS = setOf("onnx", "gguf", "safetensors", "data")

    /**
     * Best fidelity first, so a page's default published build is the faithful one. This is the
     * ordering of [levels], NOT of the picker: [choices] lists the requested levels in
     * their own order after [NONE], while a repository's alternatives read largest-first here.
     */
    private val ORDER = listOf(
        FULL, "BF16", "FP16", "F16", "Q8_0", "Q8", "INT8", "I8",
        "Q6_K", "Q5_K_M", "Q5_K_S", "Q4_K_M", "Q4_K_S", "Q4_K_L", "Q4_0", "Q4",
        "Q3_K_L", "Q3_K_M", "Q3_K_S", "Q2_K", "INT4", "I4",
        "Binary", "Ternary", "Quaternary", "Quinary",
        // Sub-1-bit residual binary factors (PrismQuantizer.Level.LITTLEBIT); language-model GGUFs only. A file they
        // cannot apply to is left as downloaded.
        "LittleBit", "LittleBit-2",
    )

    /**
     * The builds this plan publishes.
     *
     * A plan with two builds of the same stem reports their alternatives. A plan with a single
     * build that is already quantised (`model-Q4_K_M.gguf`) reports that build too: it is a real
     * downloadable choice, and pretending it has none is what previously hid it behind an on-device
     * run that would have re-quantised an already-quantised file.
     */
    fun levels(sources: List<ModelDownloads.Source>): List<String> {
        val alternatives = alternatives(sources)
        val found = if (alternatives.isNotEmpty()) {
            alternatives.values.flatten().toSet()
        } else {
            tokens(sources).filter { it != FULL }.toSet()
        }
        if (found.isEmpty()) return emptyList()
        return ORDER.filter { it in found } + found.filter { it !in ORDER }.sorted()
    }

    /**
     * [sources] narrowed to [level] wherever a file has alternatives, with every ancillary file and
     * every file that only exists at one precision kept as it was.
     */
    fun restrict(sources: List<ModelDownloads.Source>, level: String): List<ModelDownloads.Source> {
        val alternatives = alternatives(sources)
        if (alternatives.isEmpty()) return sources
        return sources.map { source ->
            ModelDownloads.Source(source.repo, source.paths.filter { spec ->
                val name = spec.substringBefore("=>").substringAfterLast('/')
                if (!isWeight(name)) return@filter true
                val token = tokenOf(name)
                stemOf(name, token) !in alternatives || token == level
            })
        }.filter { it.paths.isNotEmpty() }
    }

    /** Every quantisation token that appears in a weight file name. */
    private fun tokens(sources: List<ModelDownloads.Source>): List<String> =
        sources.flatMap { it.paths }
            .map { it.substringBefore("=>").substringAfterLast('/') }
            .filter { isWeight(it) }
            .map { tokenOf(it) }

    /** Stems that appear at more than one precision, with every precision that appears. */
    private fun alternatives(sources: List<ModelDownloads.Source>): Map<String, Set<String>> {
        val stems = HashMap<String, MutableSet<String>>()
        for (source in sources) for (spec in source.paths) {
            val name = spec.substringBefore("=>").substringAfterLast('/')
            if (!isWeight(name)) continue
            val token = tokenOf(name)
            stems.getOrPut(stemOf(name, token)) { LinkedHashSet() } += token
        }
        return stems.filterValues { it.size > 1 }
    }

    private fun isWeight(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in WEIGHTS

    private fun tokenOf(name: String): String = quantToken(name) ?: FULL

    /** The file name with its quantisation marker and extension removed: `dit_q4.onnx` -> `dit`. */
    private fun stemOf(name: String, token: String): String {
        val marker = TOKEN.find(name)?.value
        val prefixed = if (token == FULL || marker == null) name else name.replace(marker, "")
        // `dit.onnx.data` is the sidecar of `dit.onnx`, so it belongs to the same build.
        val base = prefixed.removeSuffix(".data").removeSuffix(".DATA")
        return base.substringBeforeLast('.').trimEnd('_', '-', '.').lowercase()
    }
}
