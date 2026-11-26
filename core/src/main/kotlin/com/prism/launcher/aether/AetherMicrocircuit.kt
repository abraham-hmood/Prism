package com.prism.launcher.aether

import com.prism.launcher.platform.FloatStore

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Excitation, inhibition and the cortical microcircuit (Phase 3) -- AetherCortex's
 * `core/microcircuit.py`, draw for draw (every mask and weight comes from the same counter-based
 * streams, so both ports build the same circuit; AetherPhase3Test checks it against the Python).
 *
 * Dale's principle: long-range projections start on excitatory cells (their weights are
 * magnitudes); inside a region a synapse's sign is its presynaptic cell's. Each region keeps its
 * excitatory cells -- the neurons the rest of the brain reads -- and gains INTERNEURON_RATIO as many
 * PV, SST and VIP interneurons, distributed over the laminae (a cortical excitatory cell's lamina
 * is its developmental fate). Local connection probabilities are Potjans & Diesmann (2014)'s,
 * split by interneuron class with Pfeffer et al. (2013)'s target preferences, scaled up by
 * in-degree-preserving downscaling (van Albada et al. 2015). Larger areas are several columns.
 */
object AetherMicrocircuit {
    const val L6 = 0; const val L5 = 1; const val L4 = 2; const val L23 = 3
    const val PV = 0; const val SST = 1; const val VIP = 2
    val LAMINA_NAMES = arrayOf("L6", "L5", "L4", "L2/3")
    val SUBTYPE_NAMES = arrayOf("PV", "SST", "VIP")
    val CELL_OF_SUBTYPE = arrayOf("FS", "LTS", "VIP")

    private val PD_ORDER = intArrayOf(L23, L4, L5, L6)
    val PD = arrayOf(
        doubleArrayOf(0.1009, 0.1689, 0.0437, 0.0818, 0.0323, 0.0000, 0.0076, 0.0000),
        doubleArrayOf(0.1346, 0.1371, 0.0316, 0.0515, 0.0755, 0.0000, 0.0042, 0.0000),
        doubleArrayOf(0.0077, 0.0059, 0.0497, 0.1350, 0.0067, 0.0003, 0.0453, 0.0000),
        doubleArrayOf(0.0691, 0.0029, 0.0794, 0.1597, 0.0033, 0.0000, 0.1057, 0.0000),
        doubleArrayOf(0.1004, 0.0622, 0.0505, 0.0057, 0.0831, 0.3726, 0.0204, 0.0000),
        doubleArrayOf(0.0548, 0.0269, 0.0257, 0.0022, 0.0600, 0.3158, 0.0086, 0.0000),
        doubleArrayOf(0.0156, 0.0066, 0.0211, 0.0166, 0.0572, 0.0197, 0.0396, 0.2252),
        doubleArrayOf(0.0364, 0.0010, 0.0034, 0.0005, 0.0277, 0.0080, 0.0658, 0.1443),
    )
    const val PD_COLUMN_N = 20683 + 5834 + 21915 + 5479 + 4850 + 1065 + 14395 + 2948
    /** Background synapses per excitatory cell by layer (Potjans & Diesmann's K_ext): MC_E_BIAS is L2/3's. */
    val K_EXT_E = mapOf(L23 to 1600.0, L4 to 2100.0, L5 to 2000.0, L6 to 2900.0)
    private val PD_MAX = PD.maxOf { r -> r.max() }

    val SUBTYPE_FRACTIONS = mapOf(L23 to doubleArrayOf(0.35, 0.25, 0.40), L4 to doubleArrayOf(0.65, 0.25, 0.10),
        L5 to doubleArrayOf(0.50, 0.40, 0.10), L6 to doubleArrayOf(0.45, 0.45, 0.10))
    val I_TARGET = arrayOf(doubleArrayOf(1.0, 1.0, 0.1, 0.1), doubleArrayOf(1.0, 0.8, 0.0, 0.8), doubleArrayOf(0.1, 0.1, 1.0, 0.0))
    val E_TO_I = doubleArrayOf(1.0, 0.6, 0.4)
    val FF_TO_I = doubleArrayOf(0.30, 0.05, 0.15)
    val I_STRENGTH = doubleArrayOf(1.0, 0.6, 0.4)
    const val L4_TO_L23 = 2.0

    private fun pd(targetLam: Int, targetInhib: Boolean, sourceLam: Int, sourceInhib: Boolean): Double {
        val r = 2 * PD_ORDER.indexOf(targetLam) + (if (targetInhib) 1 else 0)
        val c = 2 * PD_ORDER.indexOf(sourceLam) + (if (sourceInhib) 1 else 0)
        return PD[r][c]
    }

    /** Interneurons for excitatory cells of these laminae (`interneurons`): (lamina, subtype). */
    fun interneurons(eLamina: IntArray, ratio: Double): Pair<IntArray, IntArray> {
        val lam = ArrayList<Int>(); val sub = ArrayList<Int>()
        for (l in intArrayOf(L23, L4, L5, L6)) {
            val n = Math.rint(ratio * eLamina.count { it == l }).toInt()     // Python's round: half to even
            if (n == 0) continue
            val frac = SUBTYPE_FRACTIONS.getValue(l)
            val counts = IntArray(3) { floor(frac[it] * n).toInt() }
            val rest = n - counts.sum()
            val order = (0 until 3).sortedWith(compareByDescending<Int> { frac[it] * n - counts[it] }.thenBy { it })
            for (k in 0 until rest) counts[order[k]]++
            for (s in 0 until 3) repeat(counts[s]) { lam.add(l); sub.add(s) }
        }
        return lam.toIntArray() to sub.toIntArray()
    }

    /**
     * Connection probability between population classes (lamina * 4 + subtype + 1, 0 = excitatory)
     * for a circuit of [n] cells, boosted for its size (`probabilities`, as a 16 x 16 table).
     */
    fun classTable(n: Int): Array<DoubleArray> {
        val boost = min(PD_COLUMN_N.toDouble() / max(1, n), 1.0 / PD_MAX)
        return Array(16) { a -> DoubleArray(16) { b ->
            val la = a / 4; val sa = a % 4; val lb = b / 4; val sb = b % 4
            var base = pd(lb, sb > 0, la, sa > 0)
            if (sa > 0) base *= I_TARGET[sa - 1][sb] else if (sb > 0) base *= E_TO_I[sb - 1]
            min(1.0, base * boost)
        } }
    }

    /** Connection probability [pre][post] over a column's cells (E first, then interneurons). */
    fun probabilities(eLamina: IntArray, iLamina: IntArray, iSubtype: IntArray): Array<DoubleArray> {
        val nE = eLamina.size; val n = nE + iLamina.size
        val table = classTable(n)
        val cls = IntArray(n) { if (it < nE) eLamina[it] * 4 else iLamina[it - nE] * 4 + iSubtype[it - nE] + 1 }
        return Array(n) { a -> DoubleArray(n) { b -> if (a == b) 0.0 else table[cls[a]][cls[b]] } }
    }

    /** A pass's measured gamma: peak Hz in the band, its power over the mean 5-200 Hz power, its phase at the last step. */
    class Gamma(val hz: Float, val power: Float, val phase: Float, val enough: Boolean)

    /**
     * The circuit's own gamma, measured (`measure_gamma`): a Hann-windowed DFT of a region's
     * population activity [trace] (mean spikes over its cells per step of [dtMs]). [Gamma.enough] is
     * false when the pass is shorter than GAMMA_MEASURE_MIN_MS and cannot resolve the band.
     */
    fun measureGamma(trace: FloatArray, dtMs: Float): Gamma {
        val t = AetherTuning
        val steps = trace.size
        val enough = steps * dtMs >= t.gammaMeasureMinMs
        if (steps < 2) return Gamma(0f, 0f, 0f, false)
        var mean = 0.0
        for (v in trace) mean += v
        mean /= steps
        val x = DoubleArray(steps) { n ->
            val w = 0.5 - 0.5 * kotlin.math.cos(2.0 * Math.PI * n / (steps - 1))
            (trace[n] - mean) * w
        }
        val binHz = 1000.0 / (steps * dtMs.toDouble())
        val bins = steps / 2 + 1
        var refSum = 0.0; var refCount = 0
        var best = -1; var bestPower = -1.0; var bestRe = 0.0; var bestIm = 0.0
        for (k in 0 until bins) {
            val f = k * binHz
            if (f > 200.0) break
            val inBand = f >= t.gammaBandLowHz && f <= t.gammaBandHighHz
            if (f < 5.0 && !inBand) continue
            var re = 0.0; var im = 0.0
            val step = -2.0 * Math.PI * k / steps
            for (n in 0 until steps) { re += x[n] * kotlin.math.cos(step * n); im += x[n] * kotlin.math.sin(step * n) }
            val p = re * re + im * im
            if (f >= 5.0) { refSum += p; refCount++ }
            if (inBand && p > bestPower) { best = k; bestPower = p; bestRe = re; bestIm = im }
        }
        if (best < 0) return Gamma(0f, 0f, 0f, false)
        val hz = best * binHz
        val ratio = bestPower / maxOf(refSum / maxOf(refCount, 1), 1e-12)
        var phase = kotlin.math.atan2(bestIm, bestRe) + 2.0 * Math.PI * hz * ((steps - 1) * dtMs.toDouble() / 1000.0)
        phase -= kotlin.math.floor(phase / (2.0 * Math.PI)) * 2.0 * Math.PI
        return Gamma(hz.toFloat(), ratio.toFloat(), phase.toFloat(), enough)
    }

    fun columns(nE: Int, size: Int): Int {
        var k = max(1, -Math.floorDiv(-nE, max(1, size)))
        while (nE % k != 0) k++
        return k
    }

    /**
     * One local circuit (`Column`): its cells, mask [pre*m + post] and class flags. Its magnitudes
     * come from [totals]; the per-synapse jitter is redrawn from the counter-based stream when needed
     * rather than kept (a 640-cell column's m^2 doubles, times every column of a brain, is more
     * than a phone -- or a test JVM -- should hold).
     */
    class Column(val cells: IntArray, val nE: Int, val lamina: IntArray, val sub: IntArray, private val tag: String,
                 private val seed: Long) {
        val m = cells.size
        /** Which cells of the column connect (0/1, [a * m + b]); placed by [AetherStore] like the weights it masks. */
        val mask = AetherStore.floats(m * m, AetherStore.BLOCK_ELEMENTS)
        val sst = FloatArray(m - nE) { if (sub[nE + it] == SST) 1f else 0f }
        init {
            val stream = DevStream(seed, tag)
            val table = classTable(m)
            val cls = IntArray(m) { lamina[it] * 4 + sub[it] + 1 }
            for (a in 0 until m) for (b in 0 until m) {
                if (a == b) continue
                val p = table[cls[a]][cls[b]]
                if (stream.u16(a.toLong() * m + b) < floor(p * 65536).toLong()) mask[a * m + b] = 1f
            }
        }

        /** Each cell's summed input from one presynaptic class is that class's total (`totals`). */
        fun totals(): FloatStore {
            val t = AetherTuning
            val stream = DevStream(seed, tag)
            fun strength(a: Int, b: Int) = if (sub[a] < 0 && lamina[a] == L4 && sub[b] < 0 && lamina[b] == L23) L4_TO_L23 else 1.0
            // Per post cell and presynaptic class (E, PV, SST, VIP): the strength-weighted synapse count.
            val count = Array(4) { DoubleArray(m) }
            for (a in 0 until m) {
                val src = count[sub[a] + 1]
                for (b in 0 until m) if (mask[a * m + b] != 0f) src[b] += mask[a * m + b] * strength(a, b)
            }
            val out = AetherStore.floats(m * m, AetherStore.BLOCK_ELEMENTS)
            for (a in 0 until m) {
                val source = sub[a]
                for (b in 0 until m) {
                    val k = a * m + b
                    if (mask[k] == 0f) continue
                    val postE = sub[b] < 0
                    val total = if (source < 0) {
                        if (postE) t.mcEeTotal.toDouble() else t.mcEiTotal.toDouble() * E_TO_I[sub[b]]
                    } else {
                        val base = if (postE) t.mcIeTotal.toDouble() * I_STRENGTH[source]
                            // VIP cells' output is disinhibition: their total onto interneurons is its own.
                            else if (source == VIP) t.mcVipITotal.toDouble()
                            else t.mcIiTotal.toDouble() * I_STRENGTH[source]
                        // Each target class's share of the class's output (Pfeffer et al. 2013).
                        base * I_TARGET[source][if (postE) 0 else sub[b] + 1]
                    }
                    val share = total / max(count[source + 1][b], 1.0)
                    val jitter = 0.75 + 0.5 * (stream.u16(k.toLong() + m.toLong() * m) / 65536.0)
                    out[k] = (mask[k] * strength(a, b) * share * jitter).toFloat()
                }
            }
            return out
        }
    }

    /**
     * One region's circuit around [eLamina].size excitatory cells (`Microcircuit`). Cells are ordered
     * excitatory first (the layer's own neurons), then interneurons column by column.
     */
    class Circuit(val name: String, val nIn: Int, val eLamina: IntArray, ffRow: BooleanArray, ffCol: BooleanArray,
                  seed: Long, classes: IntArray = intArrayOf(PV, SST, VIP), dendritic: FloatArray? = null) {
        val nE = eLamina.size
        val iLamina: IntArray
        val iSubtype: IntArray
        val nI: Int
        val n: Int
        val columns = ArrayList<Column>()
        /** Trainable magnitudes, one [m*m] block per column. */
        val recurrent = ArrayList<FloatStore>()
        val ffRow = FloatArray(nIn) { if (ffRow[it]) 1f else 0f }
        val ffCol = FloatArray(nE) { if (ffCol[it]) 1f else 0f }
        val ffMask: FloatStore
        val ffInhibitory: FloatStore
        val iBias: FloatArray
        val vip: FloatArray
        val apical = FloatArray(nE) { if (eLamina[it] == L23 || eLamina[it] == L5 || eLamina[it] == L6) 1f else 0f }
        val eBackground = FloatArray(nE) { (K_EXT_E.getValue(eLamina[it]) / K_EXT_E.getValue(L23)).toFloat() }
        /** Phase 4: which excitatory cells are two-compartment pyramids (by default the apical laminae, when
         * DENDRITES is on; L4's spiny stellate cells have no tuft). */
        val dendritic: FloatArray = dendritic?.copyOf() ?: if (AetherTuning.dendrites) apical.copyOf() else FloatArray(nE)
        /** Set by the connectome before each pass: attention onto VIP cells, L5/L6 feedback onto apical layers. */
        var vipDrive = 0f
        val feedback = FloatArray(nE)
        /** Experimental access (1 = silenced): an optogenetic knock-out of a class or any cells. */
        val silence: FloatArray

        init {
            val k = columns(nE, AetherTuning.mcColumnE)
            val per = nE / k
            val lamList = ArrayList<Int>(); val subList = ArrayList<Int>(); val colOf = ArrayList<Int>()
            for (c in 0 until k) {
                val (lam, sub) = interneurons(eLamina.copyOfRange(c * per, (c + 1) * per), AetherTuning.interneuronRatio.toDouble())
                for (j in lam.indices) if (sub[j] in classes) { lamList.add(lam[j]); subList.add(sub[j]); colOf.add(c) }
            }
            iLamina = lamList.toIntArray(); iSubtype = subList.toIntArray()
            nI = iLamina.size; n = nE + nI
            val lamAll = IntArray(n) { if (it < nE) eLamina[it] else iLamina[it - nE] }
            val subAll = IntArray(n) { if (it < nE) -1 else iSubtype[it - nE] }
            for (c in 0 until k) {
                val cells = (c * per until (c + 1) * per).toList() + colOf.indices.filter { colOf[it] == c }.map { nE + it }
                val arr = cells.toIntArray()
                val tag = if (k == 1) "microcircuit/$name" else "microcircuit/$name/$c"
                val col = Column(arr, per, IntArray(arr.size) { lamAll[arr[it]] }, IntArray(arr.size) { subAll[arr[it]] }, tag, seed)
                columns.add(col)
                recurrent.add(col.totals())
            }
            val stream = DevStream(seed, "microcircuit-ff/$name")
            val w = max(1, nI)
            ffMask = AetherStore.floats(nIn * nI, AetherStore.BLOCK_ELEMENTS)
            val fan = DoubleArray(nI)
            for (i in 0 until nIn) for (j in 0 until nI) {
                val pair = i.toLong() * w + j
                if (this.ffRow[i] > 0f && stream.u16(pair) < floor(FF_TO_I[iSubtype[j]] * 65536).toLong()) { ffMask[i * nI + j] = 1f; fan[j] += 1.0 }
            }
            ffInhibitory = AetherStore.floats(nIn * nI, AetherStore.BLOCK_ELEMENTS)
            for (i in 0 until nIn) for (j in 0 until nI) {
                val pair = i.toLong() * w + j
                val jit = 0.75 + 0.5 * (stream.u16(pair + nIn.toLong() * w) / 65536.0)
                ffInhibitory[i * nI + j] = (AetherTuning.mcFfITotal.toDouble() / max(fan[j], 1.0) * jit * ffMask[i * nI + j]).toFloat()
            }
            val bias = floatArrayOf(AetherTuning.mcPvBias, AetherTuning.mcSstBias, AetherTuning.mcVipBias)
            iBias = FloatArray(nI) { bias[iSubtype[it]] }
            vip = FloatArray(nI) { if (iSubtype[it] == VIP) 1f else 0f }
            silence = FloatArray(n)
        }

        fun types(eTypes: List<String>): List<String> = eTypes + iSubtype.map { CELL_OF_SUBTYPE[it] }

        /** The whole region's signed local weights [pre*n + post] (tests; `signed_dense`). */
        fun signedDense(ee: FloatArray? = null): FloatArray {
            val out = FloatArray(n * n)
            for ((col, w) in columns.zip(recurrent)) {
                val m = col.m
                for (a in 0 until m) for (b in 0 until m) {
                    var mag = kotlin.math.abs(w[a * m + b]) * col.mask[a * m + b]
                    if (ee != null && a < col.nE && b < col.nE) mag = kotlin.math.abs(ee[col.cells[a] * nE + col.cells[b]]) * col.mask[a * m + b]
                    out[col.cells[a] * n + col.cells[b]] = mag * (if (col.sub[a] < 0) 1f else -1f)
                }
            }
            return out
        }

        fun describe(): Map<String, Int> {
            val out = LinkedHashMap<String, Int>()
            for (l in intArrayOf(L23, L4, L5, L6)) out["E ${LAMINA_NAMES[l]}"] = eLamina.count { it == l }
            for (s in 0 until 3) out[SUBTYPE_NAMES[s]] = iSubtype.count { it == s }
            out["columns"] = columns.size
            return out
        }
    }
}
