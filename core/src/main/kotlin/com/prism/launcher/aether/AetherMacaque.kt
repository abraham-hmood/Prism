package com.prism.launcher.aether

import java.io.File

/**
 * A grown brain's cortico-cortical pathways checked against the macaque connectome (Markov et al.
 * 2014, Cerebral Cortex 24:17-36): the Kotlin side of `validation.markov_comparison`.
 *
 * The data is the paper's per-injection FLN supplement as redistributed by the Juelich multi-area
 * model (Schmidt et al. 2018), pinned to one commit. It is licensed CC BY-NC-SA 4.0 there, so it is
 * downloaded on demand into a cache directory the caller chooses rather than shipped with Prism --
 * no account on core-nets.org needed.
 */
object AetherMacaque {
    const val URL = "https://raw.githubusercontent.com/INM-6/multi-area-model/" +
        "f0a7e7692a25f36cc7346c5ce7b678b60cced03b/multiarea_model/data_multiarea/raw_data/Markov2014_FLN_rawdata.csv"
    const val FILE = "Markov2014_FLN_rawdata.csv"

    /** Each grown cortical population and the macaque area it plays (see the Python MARKOV_AREAS). */
    val AREAS = mapOf("v3" to "V4", "a1" to "CORE", "wernicke" to "STPc", "vwfa" to "TEO", "parietal" to "7A",
        "pfc1" to "24c", "pfc2" to "46d", "pfc3" to "13", "broca" to "F5", "motor_strip" to "F1")

    class Fln(val measured: Map<String, Double>, val injected: Set<String>)

    class Comparison(val present: List<Pair<String, Double>>, val absent: List<String>, val unmeasured: List<String>,
                     val presentShare: Double, val spearman: Double?)

    /** The supplement, downloaded once into [cacheDir]/markov2014/. Null if it cannot be had. */
    fun fetch(cacheDir: File): File? {
        val file = File(File(cacheDir, "markov2014"), FILE)
        if (file.exists()) return file
        file.parentFile.mkdirs()
        return try {
            AetherDownload.toFile(URL, file)
            file
        } catch (_: java.io.IOException) {
            null
        }
    }

    /** Mean FLN over repeat injections per "source|target", and the injected target areas. */
    fun parse(file: File): Fln {
        val sums = LinkedHashMap<String, Double>(); val counts = HashMap<String, Int>(); val injected = HashSet<String>()
        file.readLines(Charsets.UTF_8).drop(2).forEach { line ->
            val f = line.split('\t')
            if (f.size < 5 || f[4].isBlank()) return@forEach
            val key = "${f[2].trim()}|${f[3].trim()}"
            sums[key] = (sums[key] ?: 0.0) + f[4].trim().toDouble()
            counts[key] = (counts[key] ?: 0) + 1
            injected.add(f[3].trim())
        }
        return Fln(sums.mapValues { it.value / counts.getValue(it.key) }, injected)
    }

    /** Share of each target population's incoming synapses from each source population (FLN-like). */
    fun interarealFln(wiring: AetherWiring): Map<Pair<String, String>, Double> {
        val counts = LinkedHashMap<Pair<String, String>, Long>(); val totals = HashMap<String, Long>()
        for (l in wiring.layers.values) {
            var row = 0
            for ((pop, _, count) in l.blocks) {
                var n = 0L
                for (i in row until row + count) for (j in 0 until l.nOut) if (l.mask[i * l.nOut + j]) n++
                row += count
                if (pop == l.post) continue
                val key = pop to l.post
                counts[key] = (counts[key] ?: 0L) + n
                totals[l.post] = (totals[l.post] ?: 0L) + n
            }
        }
        return counts.mapValues { (k, v) -> v.toDouble() / maxOf(1L, totals.getValue(k.second)) }
    }

    fun compare(wiring: AetherWiring, fln: Fln): Comparison {
        val present = ArrayList<Pair<String, Double>>(); val absent = ArrayList<String>(); val unmeasured = ArrayList<String>()
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        val grown = interarealFln(wiring).entries.sortedWith(compareBy<Map.Entry<Pair<String, String>, Double>> { it.key.first }.thenBy { it.key.second })
        for ((key, share) in grown) {
            val a = AREAS[key.first] ?: continue
            val b = AREAS[key.second] ?: continue
            val label = "${key.first}->${key.second} ($a->$b)"
            val value = fln.measured["$a|$b"] ?: 0.0
            when {
                b !in fln.injected -> unmeasured += label
                value > 0.0 -> {
                    present += label to value
                    if (share > 0) { xs += kotlin.math.log10(share); ys += kotlin.math.log10(value) }
                }
                else -> absent += label
            }
        }
        val spearman = if (xs.size >= 4 && xs.toSet().size > 1) pearson(ranks(xs), ranks(ys)) else null
        val tested = present.size + absent.size
        return Comparison(present, absent, unmeasured, present.size.toDouble() / maxOf(1, tested), spearman)
    }

    private fun ranks(v: List<Double>): DoubleArray {
        val order = v.indices.sortedWith(compareBy<Int> { v[it] }.thenBy { it })
        val r = DoubleArray(v.size)
        order.forEachIndexed { rank, i -> r[i] = rank.toDouble() }
        return r
    }

    private fun pearson(x: DoubleArray, y: DoubleArray): Double {
        val mx = x.average(); val my = y.average()
        var sxy = 0.0; var sxx = 0.0; var syy = 0.0
        for (i in x.indices) { sxy += (x[i] - mx) * (y[i] - my); sxx += (x[i] - mx) * (x[i] - mx); syy += (y[i] - my) * (y[i] - my) }
        return sxy / kotlin.math.sqrt(sxx * syy)
    }
}

/** Plain HTTP(S) downloads into a file, with a few spaced retries for servers that answer 503 now and then. */
object AetherDownload {
    fun toFile(url: String, target: File, attempts: Int = 4) {
        var last: java.io.IOException? = null
        repeat(attempts) { attempt ->
            try {
                val partial = File(target.path + ".part")
                val connection = java.net.URI(url).toURL().openConnection().apply { connectTimeout = 30_000; readTimeout = 120_000 }
                connection.getInputStream().use { input -> partial.outputStream().use { input.copyTo(it, 1 shl 20) } }
                if (!partial.renameTo(target)) { partial.copyTo(target, overwrite = true); partial.delete() }
                return
            } catch (e: java.io.IOException) {
                last = e
                if (attempt < attempts - 1) Thread.sleep(10_000L * (attempt + 1))
            }
        }
        throw last ?: java.io.IOException("download failed: $url")
    }
}
