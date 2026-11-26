package com.prism.launcher.aether

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import java.security.MessageDigest

/**
 * The genome a brain grows from (AETHERCORTEX_MODELING.md, Phase 0): the Kotlin side of
 * AetherCortex's `brain/development/genome.py`.
 *
 * `/aether/genome.json` is a byte-for-byte copy of the Python repo's `genome/aether_genome.json`,
 * built by `tools/build_genome.py` from the authored spec and measured human expression
 * (BrainSpan). Every expression level is answered as an integer permille of that gene's maximum,
 * exactly as Python computes it, so both ports grow the same brain.
 *
 * Knockouts read zero. The [reference] genome is always the unperturbed one: the few quantities
 * calibrated against it (expected synapse counts, the protomap's identity templates) stand for
 * what the rest of the genetic programme expects, and a knockout must not recalibrate them.
 */
class AetherGenome private constructor(
    val raw: ByteArray,
    val json: JSONObject,
    knockouts: Collection<String>,
    reference: AetherGenome?
) {
    val knockouts: List<String> = knockouts.toSortedSet().toList()
    val reference: AetherGenome = reference ?: this
    val sha256: String = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
    val version: String get() = json.getString("version")

    private val bins: Map<String, Int>
    private val geneMax: Map<String, Long>
    private val expression: JSONObject = json.getJSONObject("expression")
    private val genes: JSONObject = json.getJSONObject("genes")

    init {
        val unknown = this.knockouts.filter { !genes.has(it) }
        require(unknown.isEmpty()) { "cannot knock out genes the genome does not have: $unknown" }
        val ages = json.getJSONArray("age_bins")
        bins = (0 until ages.length()).associate { ages.getJSONObject(it).getString("id") to it }
        val maxes = HashMap<String, Long>()
        for (gene in expression.keys()) {
            val perStructure = expression.getJSONObject(gene)
            var m = 0L
            for (s in perStructure.keys()) {
                val series = perStructure.getJSONArray(s)
                for (i in 0 until series.length()) m = maxOf(m, series.getLong(i))
            }
            maxes[gene] = maxOf(1L, m)
        }
        geneMax = maxes
    }

    fun withKnockouts(genes: Collection<String>): AetherGenome = AetherGenome(raw, json, genes, this.reference)

    fun section(name: String): JSONObject = json.getJSONObject(name)
    fun array(name: String): JSONArray = json.getJSONArray(name)

    /** Permille of the gene's maximum in [structure], at [age] (default: when its mechanism acts). */
    fun level(gene: String, structure: String, age: String? = null): Long {
        if (gene in knockouts) return 0L
        val bin = bins.getValue(age ?: genes.getJSONObject(gene).getString("age"))
        val value = expression.getJSONObject(gene).getJSONArray(structure).getLong(bin)
        return (1000L * value) / geneMax.getValue(gene)
    }

    /** Level in [structure] relative to the reference genome's level in [against], permille, capped at 4000. */
    fun ratio(gene: String, structure: String, against: String = structure): Long {
        val ref = reference.level(gene, against)
        return minOf(4000L, (1000L * level(gene, structure)) / maxOf(1L, ref))
    }

    fun geneRole(gene: String): String = genes.getJSONObject(gene).getString("role")
    fun geneNames(): List<String> = genes.keys().asSequence().toList()

    companion object {
        const val RESOURCE = "/aether/genome.json"

        fun load(): AetherGenome {
            val bytes = AetherGenome::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes() }
                ?: error("genome resource $RESOURCE is missing")
            return fromBytes(bytes)
        }

        /** The genome a rebuild ([AetherGenomeBuilder.buildInto]) left in [dir], else the bundled one. */
        fun loadPreferred(dir: java.io.File): AetherGenome {
            val built = java.io.File(dir, "genome.json")
            return if (built.exists()) runCatching { fromBytes(built.readBytes()) }.getOrElse { load() } else load()
        }

        fun fromBytes(bytes: ByteArray): AetherGenome =
            AetherGenome(bytes, JSONObject(String(bytes, Charsets.UTF_8)), emptyList(), null)
    }
}

/**
 * Counter-based random numbers shared bit for bit with `brain/development/prng.py`: SplitMix64's
 * finaliser over (seed * golden + fnv1a64(stream name) * C + index), all in wrapping 64-bit
 * arithmetic read as unsigned. A pure function of its arguments, so draw order never matters.
 */
class DevStream(seed: Long, val name: String) {
    private val base: Long = seed * GOLDEN + fnv1a64(name) * STREAM

    fun bits(index: Long): Long = mix(base + index)

    /** Uniform in [0, n) for n < 2^32: the high 32 bits scaled by n. */
    fun below(index: Long, n: Long): Long = ((bits(index) ushr 32) * n) ushr 32

    /** Uniform in [0, 65536). */
    fun u16(index: Long): Long = bits(index) ushr 48

    /** Uniform in [-amplitude, amplitude]. */
    fun signed(index: Long, amplitude: Long): Long = below(index, 2 * amplitude + 1) - amplitude

    companion object {
        private const val GOLDEN = -0x61c8864680b583ebL           // 0x9E3779B97F4A7C15
        private const val STREAM = -0x2e4ab5cd2e6d12fdL           // 0xD1B54A32D192ED03
        private const val MIX1 = -0x40a7b892e31b1a47L             // 0xBF58476D1CE4E5B9
        private const val MIX2 = -0x6b2fb644ecceee15L             // 0x94D049BB133111EB

        fun mix(z0: Long): Long {
            var z = z0
            z = (z xor (z ushr 30)) * MIX1
            z = (z xor (z ushr 27)) * MIX2
            return z xor (z ushr 31)
        }

        fun fnv1a64(text: String): Long {
            var h = -0x340d631b7bdddcdbL                        // 0xCBF29CE484222325
            for (b in text.toByteArray(Charsets.UTF_8)) {
                h = h xor (b.toLong() and 0xFF)
                h *= 0x100000001B3L
            }
            return h
        }

        /** floor(sqrt(v)) exactly as numpy does it for v < 2^52 (IEEE sqrt is correctly rounded). */
        fun isqrt(v: Long): Long = kotlin.math.floor(kotlin.math.sqrt(v.toDouble())).toLong()
    }
}
