package com.prism.launcher.aether

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * Builds the genome from its authored spec and measured human gene expression -- the Kotlin side of
 * AetherCortex's `tools/build_genome.py`, producing the same bytes.
 *
 * Without a BrainSpan directory it downloads BrainSpan's "RNA-Seq Gencode v10 summarized to genes"
 * (genes_matrix_csv.zip) into [cacheDir]/brainspan, unpacks only the three files it reads, and
 * reuses them on later builds; `refresh` fetches BrainSpan's current copy again. Expression is
 * the mean of log2(RPKM + 1) over every sample of a structure inside an age bin, stored in
 * thousandths, with gaps filled from the nearest sampled age (each fill listed in provenance).
 */
object AetherGenomeBuilder {
    const val BRAINSPAN_URL = "https://www.brainspan.org/api/v2/well_known_file_download/267666525"
    val BRAINSPAN_FILES = listOf("expression_matrix.csv", "rows_metadata.csv", "columns_metadata.csv")
    const val SPEC_RESOURCE = "/aether/genome_spec.json"

    fun bundledSpec(): ByteArray = AetherGenomeBuilder::class.java.getResourceAsStream(SPEC_RESOURCE)?.use { it.readBytes() }
        ?: error("genome spec resource $SPEC_RESOURCE is missing")

    /** BrainSpan's gene matrix, downloaded and unpacked into [cacheDir]/brainspan/extracted once. */
    fun fetchBrainSpan(cacheDir: File, refresh: Boolean = false): File {
        val root = File(cacheDir, "brainspan")
        val extracted = File(root, "extracted")
        if (!refresh && BRAINSPAN_FILES.all { File(extracted, it).exists() }) return extracted
        root.mkdirs()
        val archive = File(root, "genes_matrix_csv.zip")
        if (refresh || !archive.exists()) AetherDownload.toFile(BRAINSPAN_URL, archive)
        extracted.mkdirs()
        ZipFile(archive).use { zip ->
            // Each file by its bare name only, so no entry name can reach outside the cache.
            val members = zip.entries().asSequence().filter { !it.isDirectory }.associateBy { it.name.substringAfterLast('/') }
            val missing = BRAINSPAN_FILES.filter { it !in members }
            require(missing.isEmpty()) { "the BrainSpan archive lacks $missing; its layout has changed" }
            for (name in BRAINSPAN_FILES) zip.getInputStream(members.getValue(name)).use { input ->
                File(extracted, name).outputStream().use { input.copyTo(it, 1 shl 20) }
            }
        }
        return extracted
    }

    /** The genome's bytes, exactly as `build_genome.py` writes them. */
    fun build(brainspanDir: File?, cacheDir: File, spec: ByteArray = bundledSpec(), refresh: Boolean = false): ByteArray {
        val dir = brainspanDir ?: fetchBrainSpan(cacheDir, refresh)
        val specJson = JSONObject(String(spec, Charsets.UTF_8))
        val bins = specJson.getJSONArray("age_bins")
        val ageToBin = HashMap<String, Int>()
        for (b in 0 until bins.length()) { val ages = bins.getJSONObject(b).getJSONArray("ages"); for (k in 0 until ages.length()) ageToBin[ages.getString(k)] = b }
        val structures = specJson.getJSONObject("structures")
        val structureNames = structures.keys().asSequence().toList()
        val acronymTo = LinkedHashMap<String, MutableList<String>>()
        for (name in structureNames) {
            acronymTo.getOrPut(name) { ArrayList() }.add(name)
            val aliases = structures.getJSONObject(name).getJSONArray("aliases")
            for (k in 0 until aliases.length()) acronymTo.getOrPut(aliases.getString(k)) { ArrayList() }.add(name)
        }
        val columnsFor = LinkedHashMap<Pair<String, Int>, MutableList<Int>>()
        val columns = readCsv(File(dir, "columns_metadata.csv"))
        for (row in columns) {
            val b = ageToBin[row.getValue("age")] ?: continue
            for (name in acronymTo[row.getValue("structure_acronym")] ?: emptyList()) columnsFor.getOrPut(name to b) { ArrayList() }.add(row.getValue("column_num").toInt())
        }
        val genes = specJson.getJSONObject("genes")
        val geneNames = genes.keys().asSequence().toList()
        val symbolFor = geneNames.associateBy { g -> genes.getJSONObject(g).optString("brainspan_symbol", g) }
        val rowFor = LinkedHashMap<String, Int>()
        for (row in readCsv(File(dir, "rows_metadata.csv"))) {
            val gene = symbolFor[row.getValue("gene_symbol")] ?: continue
            if (gene !in rowFor) rowFor[gene] = row.getValue("row_num").toInt()
        }
        val missing = geneNames.filter { it !in rowFor }
        require(missing.isEmpty()) { "genes not in BrainSpan: $missing" }
        val wanted = rowFor.entries.associate { it.value to it.key }
        val values = HashMap<String, DoubleArray>()
        File(dir, "expression_matrix.csv").bufferedReader().useLines { lines ->
            for (line in lines) {
                if (values.size == wanted.size) break
                val comma = line.indexOf(',')
                val gene = wanted[line.substring(0, comma).toInt()] ?: continue
                values[gene] = line.substring(comma + 1).split(',').map { it.toDouble() }.toDoubleArray()
            }
        }

        val nBins = bins.length()
        val filled = sortedSetOf<String>()
        val expression = LinkedHashMap<String, Any?>()
        for (gene in geneNames) {
            val perStructure = LinkedHashMap<String, Any?>()
            for (name in structureNames) {
                val series = arrayOfNulls<Long>(nBins)
                for (b in 0 until nBins) {
                    val cols = columnsFor[name to b] ?: continue
                    var sum = 0.0
                    for (c in cols) sum += log2(values.getValue(gene)[c - 1] + 1.0)
                    series[b] = Math.rint(1000.0 * (sum / cols.size)).toLong()
                }
                require(series.any { it != null }) { "$name has no samples at any age" }
                val original = series.copyOf()
                for (b in 0 until nBins) if (original[b] == null) {
                    val donor = (0 until nBins).sortedWith(compareBy<Int> { kotlin.math.abs(it - b) }.thenBy { it }).first { original[it] != null }
                    filled += "$gene/$name/${bins.getJSONObject(b).getString("id")} <- ${bins.getJSONObject(donor).getString("id")}"
                    series[b] = original[donor]
                }
                perStructure[name] = series.toList()
            }
            expression[gene] = perStructure
        }

        val genome = LinkedHashMap<String, Any?>()
        for (key in specJson.keys()) genome[key] = specJson.get(key)
        val footprints = specJson.getJSONObject("conv_footprints").keys().asSequence().filter { it != "note" }.toList()
        genome["order"] = linkedMapOf("structures" to structureNames, "populations" to specJson.getJSONObject("populations").keys().asSequence().toList(),
            "genes" to geneNames, "conv_footprints" to footprints)
        genome["expression"] = expression
        genome["expression_units"] = "1000 * mean log2(RPKM + 1), per structure, per age bin (age_bins order)"
        genome["expression_source"] = "BrainSpan Atlas of the Developing Human Brain, RNA-Seq Gencode v10 summarized to genes " +
            "(Miller et al. 2014; Kang et al. 2011), www.brainspan.org"
        val samples = LinkedHashMap<String, Any?>()
        for ((key, cols) in columnsFor.entries.sortedWith(compareBy<Map.Entry<Pair<String, Int>, MutableList<Int>>> { it.key.first }.thenBy { it.key.second }))
            samples["${key.first}/${bins.getJSONObject(key.second).getString("id")}"] = cols.size.toLong()
        genome["provenance"] = linkedMapOf("samples_per_structure_bin" to samples, "filled" to filled.toList())
        val out = StringBuilder()
        dump(genome, 0, out)
        out.append('\n')
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /** Builds into [target] (atomically) and returns the loaded genome. */
    fun buildInto(target: File, brainspanDir: File?, cacheDir: File, refresh: Boolean = false): AetherGenome {
        val bytes = build(brainspanDir, cacheDir, refresh = refresh)
        target.parentFile?.mkdirs()
        val partial = File(target.path + ".part")
        partial.writeBytes(bytes)
        if (!partial.renameTo(target)) { partial.copyTo(target, overwrite = true); partial.delete() }
        return AetherGenome.fromBytes(bytes)
    }

    private fun log2(x: Double) = Math.log(x) / Math.log(2.0)

    /** CSV rows as header-keyed maps, honouring double-quoted fields. */
    private fun readCsv(file: File): List<Map<String, String>> {
        val lines = file.readLines(Charsets.UTF_8)
        val header = splitCsv(lines.first())
        return lines.drop(1).filter { it.isNotEmpty() }.map { line -> val f = splitCsv(line); header.indices.associate { header[it] to f.getOrElse(it) { "" } } }
    }

    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>(); val cur = StringBuilder(); var quoted = false; var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out.add(cur.toString()); cur.setLength(0) }
                else -> cur.append(c)
            }
            i++
        }
        out.add(cur.toString())
        return out
    }

    /** Python's json.dump(indent=1, ensure_ascii=False) layout, byte for byte. */
    private fun dump(value: Any?, level: Int, out: StringBuilder) {
        when (value) {
            null, JSONObject.NULL -> out.append("null")
            is String -> quote(value, out)
            is Boolean -> out.append(if (value) "true" else "false")
            is Long, is Int -> out.append(value.toString())
            is Double -> out.append(if (value == Math.floor(value) && !value.isInfinite()) "$value" else value.toString())
            is JSONObject -> dumpMap(value.keys().asSequence().map { it to value.get(it) }.toList(), level, out)
            is JSONArray -> dumpList((0 until value.length()).map { value.get(it) }, level, out)
            is Map<*, *> -> dumpMap(value.entries.map { it.key.toString() to it.value }, level, out)
            is List<*> -> dumpList(value, level, out)
            else -> error("cannot serialise ${value::class}")
        }
    }

    private fun dumpMap(entries: List<Pair<String, Any?>>, level: Int, out: StringBuilder) {
        if (entries.isEmpty()) { out.append("{}"); return }
        out.append("{\n")
        entries.forEachIndexed { k, (key, v) ->
            repeat(level + 1) { out.append(' ') }
            quote(key, out); out.append(": "); dump(v, level + 1, out)
            out.append(if (k < entries.size - 1) ",\n" else "\n")
        }
        repeat(level) { out.append(' ') }
        out.append('}')
    }

    private fun dumpList(items: List<*>, level: Int, out: StringBuilder) {
        if (items.isEmpty()) { out.append("[]"); return }
        out.append("[\n")
        items.forEachIndexed { k, v ->
            repeat(level + 1) { out.append(' ') }
            dump(v, level + 1, out)
            out.append(if (k < items.size - 1) ",\n" else "\n")
        }
        repeat(level) { out.append(' ') }
        out.append(']')
    }

    private fun quote(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) when (c) {
            '"' -> out.append("\\\""); '\\' -> out.append("\\\\"); '\n' -> out.append("\\n"); '\r' -> out.append("\\r")
            '\t' -> out.append("\\t"); '\b' -> out.append("\\b"); '\u000C' -> out.append("\\f")
            else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
        }
        out.append('"')
    }
}
