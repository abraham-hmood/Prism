package com.prism.launcher.quant

import com.prism.core.json.JSONObject
import java.io.File

/**
 * A published LittleBit / LittleBit-2 checkpoint on disk, as a SET of files rather than one.
 *
 * ## Why this exists
 *
 * The reference checkpoints are one safetensors file. The published ones are not: the Hugging Face
 * repos they come from (`Haverbex/Qwen3.8-27B-LittleBit-0.1bit`, `...-1bit`) hold 229 shards named
 * `model-00000.safetensors` … `model-00152.safetensors`, and the much larger shard count is not a
 * typo -- `model.safetensors.index.json` maps 4,640 tensors across 229 files, because the
 * quantiser keeps every non-factored tensor (norms, biases, embeddings, the vision tower) in the
 * file too. Importing "the checkpoint" therefore means importing every file the index names, in
 * the order the index gives, and saying so plainly when some of them are still downloading.
 *
 * ## What is read, and what is inferred
 *
 * The index answers the only question that matters before a long import: are all the shards here?
 * The repo also carries a `littlebit_*.json` document describing the quantisation that produced the
 * weights -- bits per weight, whether Joint-ITQ was used and for how many iterations, and which
 * part of the model was factored (`scope: decoder_mlp`, for the published Qwen3.8 files, means the
 * attention projections kept their original precision). That is metadata rather than instructions:
 * the factors in the shards are the truth, and the importer reads them tensor by tensor. It is
 * shown because "0.1 bit" and "MLP only" are exactly what a user needs to know to predict the size
 * and the quality of what comes out.
 *
 * ## Missing shards are a state, not an error
 *
 * A half-downloaded 27B checkpoint is the normal case while it arrives, and the old importer
 * answered it with "the checkpoint does not match the base model", which is both wrong and
 * unhelpful. [Repo.missing] names the files that are absent so the UI can say how many are left
 * instead of failing later inside the native reader.
 */
object LittleBitCheckpoint {

    /** One safetensors shard: the name the index uses, and the file it resolved to. */
    data class Shard(val name: String, val file: File)

    /**
     * Everything [scan] could establish about one checkpoint folder.
     *
     * [expected] is every shard the index names, or just the files present when the repo shipped no
     * index. [missing] is what that leaves unaccounted for, and an EMPTY [missing] list on a
     * checkpoint with 229 expected shards is the only state in which an import is worth starting.
     */
    data class Repo(
        val folder: File,
        val shards: List<Shard>,
        val expected: List<String>,
        val missing: List<String>,
        /** `decoder_mlp`, `all`, or empty when the repo carried no quantisation document. */
        val scope: String,
        /** Effective bits per weight the checkpoint was encoded at, or 0 when unknown. */
        val bitsPerWeight: Double,
        val itqIterations: Int,
        val minSplitDim: Int,
        /** The full-precision model these weights were distilled from, when the repo recorded it. */
        val baseModel: String,
        /** Name of the littlebit_*.json the numbers came from, for the log. */
        val metadataFile: String,
    ) {

        val complete: Boolean get() = missing.isEmpty()

        /** One shard, the common case for a checkpoint trained locally by `tools/littlebit`. */
        val single: Boolean get() = expected.size <= 1

        /** A line the import UI can show as-is: shard count, precision and scope. */
        fun describe(): String = buildString {
            if (single) {
                append(shards.firstOrNull()?.name ?: "checkpoint")
            } else {
                append("${shards.size} of ${expected.size} shards")
            }
            if (bitsPerWeight > 0) {
                if (isNotEmpty()) append(" · ")
                append("%.2f bit".format(bitsPerWeight))
            }
            when {
                scope.equals("decoder_mlp", ignoreCase = true) -> append(" · decoder MLP only")
                scope.isNotBlank() -> append(" · scope $scope")
            }
            if (itqIterations > 0) append(" · Joint-ITQ $itqIterations")
            if (baseModel.isNotBlank()) append(" · from $baseModel")
        }

        /** Why an import must not start yet, or null when it can. */
        fun problem(): String? = when {
            !complete -> {
                val listed = missing.take(4).joinToString(", ")
                val more = if (missing.size > 4) " (and ${missing.size - 4} more)" else ""
                "This checkpoint is incomplete: ${shards.size} of ${expected.size} shards are here, " +
                    "missing $listed$more. Finish the download first — a shard that is absent now would " +
                    "become a weight the importer had to guess."
            }
            shards.isEmpty() -> "No .safetensors shard in ${folder.name}."
            // The first few shards, not all 229: this runs on the UI thread, and a published repo's first
            // shard holds layer 0's factors whenever the checkpoint has any at all.
            shards.take(3).none { PrismQuantizer.isLittleBitCheckpoint(it.file) } ->
                "The first shards in ${folder.name} carry no LittleBit factors (no packed U/V tensors). " +
                    "That looks like the FULL-PRECISION model, not a checkpoint; import it as a text model instead."
            else -> null
        }
    }

    /** How deep to look for the repo's files: a folder picked one level above is a normal mistake. */
    private const val DEPTH = 2

    /**
     * Reads [folder] as a checkpoint repository, or returns null when there is nothing checkpoint-like.
     *
     * A folder with one shard and no index is a checkpoint too -- that is what the local trainer
     * writes -- so the absence of `model.safetensors.index.json` is not a failure. The scan takes
     * the directory that holds the most shards, which is what makes picking the parent of the repo
     * folder work as well as picking the repo folder itself.
     */
    fun scan(folder: File): Repo? {
        if (!folder.isDirectory) return null
        val candidates = ArrayList<File>()
        candidates += folder
        runCatching {
            folder.listFiles().orEmpty()
                .filter { it.isDirectory }
                .forEach { candidates += it }
        }
        val files = candidates.map { dir ->
            dir to runCatching {
                dir.walkTopDown().maxDepth(DEPTH - 1)
                    .filter { it.isFile && it.name.endsWith(".safetensors", ignoreCase = true) }
                    .toList()
            }.getOrDefault(emptyList())
        }
        val (dir, all) = files.maxByOrNull { it.second.size } ?: return null
        if (all.isEmpty()) return null

        val present = all.sortedBy { it.name }
        // The index is the authority on which shards the checkpoint consists of. A repo without one
        // is a single-file checkpoint or a local export, and then the files present ARE the set.
        val index = findIndex(dir)
        val weightMap = index?.let { readWeightMap(it) } ?: emptyMap()
        val expected = if (weightMap.isEmpty()) present.map { it.name }.sorted()
        else weightMap.values.distinct().sorted()

        val byName = present.associateBy { it.name }
        val shards = expected.mapNotNull { name -> byName[name]?.let { Shard(name, it) } }
        val missing = expected.filter { it !in byName }
        // A shard the index does not name but that is present is still usable: older exports, or a
        // folder that also holds an unrelated adapter. It is not part of the checkpoint, so it is
        // deliberately left out of [shards] rather than padding the count.
        val metadata = readMetadata(dir)

        return Repo(
            folder = dir,
            shards = shards,
            expected = expected,
            missing = missing,
            scope = metadata.scope,
            bitsPerWeight = metadata.bits,
            itqIterations = metadata.itq,
            minSplitDim = metadata.minSplit,
            baseModel = metadata.base,
            metadataFile = metadata.file,
        )
    }

    /** True when [folder] holds anything that scans as a LittleBit checkpoint. */
    fun isRepo(folder: File): Boolean = scan(folder) != null

    // ── the repo's own documents ────────────────────────────────────────────

    private fun findIndex(dir: File): File? = runCatching {
        dir.walkTopDown().maxDepth(DEPTH - 1)
            .filter { it.isFile && it.name.endsWith(".safetensors.index.json", ignoreCase = true) }
            .minByOrNull { it.absolutePath.length }
    }.getOrNull()

    /** `tensor name -> shard file`, from the index's `weight_map`. */
    private fun readWeightMap(index: File): Map<String, String> = runCatching {
        val json = JSONObject(index.readText())
        val map = json.optJSONObject("weight_map") ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val tensor = keys.next()
            val shard = map.optString(tensor, "")
            if (shard.isNotBlank()) out[tensor] = shard
        }
        out
    }.getOrDefault(emptyMap())

    private data class Metadata(
        val scope: String = "",
        val bits: Double = 0.0,
        val itq: Int = 0,
        val minSplit: Int = 0,
        val base: String = "",
        val file: String = "",
    )

    /**
     * The quantisation document and the config, merged.
     *
     * Two files answer different halves of the question: `littlebit_*.json` says how the weights were
     * produced, `config.json` says what they belong to. Either may be absent; neither is required for
     * the import to work.
     */
    private fun readMetadata(dir: File): Metadata {
        var out = Metadata()
        runCatching {
            dir.walkTopDown().maxDepth(DEPTH - 1)
                .filter { it.isFile && it.name.startsWith("littlebit", ignoreCase = true) && it.name.endsWith(".json") }
                .minByOrNull { it.name.length }
        }.getOrNull()?.let { file ->
            runCatching {
                val json = JSONObject(file.readText())
                val q = json.optJSONObject("quantization")
                val provenance = json.optJSONObject("provenance")
                out = Metadata(
                    scope = q?.optString("scope", "").orEmpty(),
                    bits = q?.optDouble("eff_bit", 0.0) ?: 0.0,
                    itq = if (q?.optBoolean("use_itq", false) == true) q.optInt("itq_n_iter", 0) else 0,
                    minSplit = q?.optInt("min_split_dim", 0) ?: 0,
                    base = provenance?.optString("model_id", "").orEmpty(),
                    file = file.name,
                )
            }
        }
        if (out.bits <= 0.0 || out.base.isBlank()) {
            runCatching {
                val config = File(dir, "config.json").takeIf { it.isFile } ?: return@runCatching
                val json = JSONObject(config.readText())
                val architectures = json.optJSONArray("architectures")
                val arch = if (architectures != null && architectures.length() > 0) {
                    architectures.optString(0, "")
                } else {
                    json.optString("model_type", "")
                }
                if (out.base.isBlank()) out = out.copy(base = json.optString("_name_or_path", arch))
            }
        }
        return out
    }
}
