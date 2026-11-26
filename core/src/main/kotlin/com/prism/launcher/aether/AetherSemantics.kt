package com.prism.launcher.aether

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The anterior temporal lobe's semantic hub -- AetherCortex's `core/semantics.py` (Phase 9). Spokes (vision, names,
 * sounds, touch, actions) reach a transmodal hub of [n] cells that learn competitively under k-winners-take-all
 * inhibition (with each cell's excitability following how often it wins), and the hub reaches back to every spoke by
 * learned readouts. [alive] silences hub cells (the ATL's atrophy in semantic dementia). One sample per run.
 */
class AetherSemantics(val name: String, val spokes: List<Pair<String, Int>>, val n: Int = AetherTuning.atlCells, seed: Long) {
    private val t = AetherTuning
    val width = spokes.sumOf { it.second }
    /** [width][n] row-major, unit-length columns. */
    val wIn = FloatArray(width * n)
    val bias = FloatArray(n)
    val wOut = LinkedHashMap<String, FloatArray>()                 // spoke -> [n][width of the spoke]
    var alive = FloatArray(n) { 1f }
    val hub = AetherPopulations.Pop("ctx", n)
    val inh = AetherPopulations.Pop("bc", t.atlInhCells)
    private val inhPrev = FloatArray(t.atlInhCells)

    init {
        val rand = DevStream(seed, "semantics/$name")
        val u = AetherPopulations.uniform(rand, 0, width * n)
        for (q in u.indices) wIn[q] = u[q] + 0.05f
        for (j in 0 until n) {
            var s = 0f
            for (i in 0 until width) s += wIn[i * n + j] * wIn[i * n + j]
            val norm = sqrt(s)
            for (i in 0 until width) wIn[i * n + j] = wIn[i * n + j] / norm
        }
        for ((s, d) in spokes) wOut[s] = FloatArray(n * d)
    }

    fun persisted(): List<FloatArray> = listOf(wIn, bias) + spokes.map { wOut.getValue(it.first) }

    fun reset() { hub.reset(); inh.reset(); inhPrev.fill(0f) }

    /** The spokes' activity joined (`joined`): each present spoke normalised to unit length, absent ones zero. */
    fun joined(inputs: Map<String, FloatArray>): FloatArray {
        val out = FloatArray(width)
        var o = 0
        for ((s, d) in spokes) {
            val x = inputs[s]
            if (x != null) {
                var ss = 0f
                for (v in x) ss += v * v
                val norm = sqrt(ss) + 1e-9f
                for (i in 0 until d) out[o + i] = x[i] / norm
            }
            o += d
        }
        return out
    }

    /** Each hub cell's input (`match`): the spokes against its synapses, scaled by how many spokes speak, less the
     * feed-forward inhibition's share of the mean and the cell's excitability offset. */
    fun match(x: FloatArray): FloatArray {
        var present = 0f
        var o = 0
        for ((_, d) in spokes) {
            var a = 0f
            for (i in 0 until d) a += kotlin.math.abs(x[o + i])
            if (a > 0f) present += 1f
            o += d
        }
        val scale = sqrt(max(present, 1f))
        val m = FloatArray(n)
        for (i in 0 until width) { val xi = x[i]; if (xi == 0f) continue; for (j in 0 until n) m[j] += xi * wIn[i * n + j] }
        var mean = 0f
        for (j in 0 until n) { m[j] = m[j] / scale; mean += m[j] }
        mean /= n
        return FloatArray(n) { m[it] - t.atlFfi * mean - bias[it] }
    }

    /** The competitive code in rate terms (`kwta`), on doubles. */
    fun kwta(drive: DoubleArray): DoubleArray {
        val k = min(t.atlK, n - 1)
        val ranked = drive.sortedDescending()
        val h = DoubleArray(n) { max(drive[it] - ranked[k], 0.0) }
        var mx = 0.0
        for (v in h) mx = max(mx, v)
        return DoubleArray(n) { h[it] / (mx + 1e-9) }
    }

    /** Competitive learning on whole concepts (`learn_inputs`), on doubles: [concepts] joined, presented in [order]. */
    fun learnInputs(concepts: List<FloatArray>, order: IntArray, rate: Double = t.atlLearningRate.toDouble()) {
        val w = DoubleArray(width * n) { wIn[it].toDouble() }
        val b = DoubleArray(n) { bias[it].toDouble() }
        val share = min(t.atlK, n - 1).toDouble() / n
        for (c in order) {
            val x = concepts[c]
            val drive = DoubleArray(n)
            for (i in 0 until width) { val xi = x[i].toDouble(); if (xi == 0.0) continue; for (j in 0 until n) drive[j] += xi * w[i * n + j] }
            for (j in 0 until n) drive[j] -= b[j]
            val h = kwta(drive)
            for (i in 0 until width) for (j in 0 until n) w[i * n + j] += rate * (x[i] - w[i * n + j]) * h[j]
            for (j in 0 until n) {
                var s = 0.0
                for (i in 0 until width) s += w[i * n + j] * w[i * n + j]
                val norm = sqrt(s) + 1e-12
                for (i in 0 until width) w[i * n + j] /= norm
                b[j] = (b[j] + t.atlHomeostasis * ((if (h[j] > 0.0) 1.0 else 0.0) - share)).coerceIn(0.0, t.atlBiasMax.toDouble())
            }
        }
        for (q in wIn.indices) wIn[q] = w[q].toFloat()
        for (j in 0 until n) bias[j] = b[j].toFloat()
    }

    /** One ms of the hub on [drive] (`_body`). */
    fun step(drive: FloatArray) {
        var frac = 0f
        for (x in inhPrev) frac += x
        frac /= inhPrev.size
        val dE = AetherPopulations.decay(t.langTauExcMs); val dI = AetherPopulations.decay(t.langTauInhMs)
        hub.step(null, FloatArray(n) { t.atlWInh * frac }, { (t.atlTonic + t.atlWIn * drive[it]) * alive[it] }, dE, dI)
        for (j in 0 until n) hub.spikes[j] *= alive[j]
        var m = 0f
        for (x in hub.spikes) m += x
        m /= n
        inh.step(FloatArray(inh.n) { t.atlWInhDrive * m }, null, { 0f }, dE, dI)
        inh.spikes.copyInto(inhPrev)
    }

    /** The spiking hub on joined spokes [x] held for [steps] ms from rest (`run`). Returns spikes [steps][n]. */
    fun run(x: FloatArray, steps: Int = t.atlPresentMs): Array<FloatArray> {
        reset()
        val drive = match(x)
        return Array(steps) { step(drive); hub.spikes.copyOf() }
    }

    /** Each cell's rate (0..1 of ATL_REF_HZ) after [settle] ms (`rates`). */
    fun rates(spikes: Array<FloatArray>, settle: Int = t.atlPresentMs / 4): FloatArray {
        val hz = (1000.0 / AetherCells.dtMs()).toFloat()
        return FloatArray(n) { j -> var s = 0f; for (tt in settle until spikes.size) s += spikes[tt][j]
            (s / (spikes.size - settle) * hz / t.atlRefHz).coerceIn(0f, 1f) }
    }

    /** What the hub says of one spoke (`readout`). */
    fun readout(rates: FloatArray, spoke: String): FloatArray {
        val d = spokes.first { it.first == spoke }.second
        val w = wOut.getValue(spoke)
        return FloatArray(d) { i -> var s = 0f; for (j in 0 until n) s += rates[j] * w[j * d + i]; s }
    }

    /** The back-projections by the delta rule (`learn_readouts`): each presentation run once through the spiking hub,
     * then [epochs] batch updates of every spoke's readout. Returns the presentations' rates. */
    fun learnReadouts(presentations: List<FloatArray>, targets: Map<String, List<FloatArray>>, epochs: Int = t.atlEpochs,
                      rate: Float = t.atlReadoutRate, weights: FloatArray? = null): List<FloatArray> {
        val r = presentations.map { rates(run(it)) }
        val m = r.size
        repeat(epochs) {
            for ((s, d) in spokes) {
                val w = wOut.getValue(s)
                val err = Array(m) { b -> val y = targets.getValue(s)[b]; val wt = weights?.get(b) ?: 1f
                    FloatArray(d) { i -> var p = 0f; for (j in 0 until n) p += r[b][j] * w[j * d + i]; (y[i] - p) * wt } }
                for (j in 0 until n) for (i in 0 until d) {
                    var g = 0f
                    for (b in 0 until m) g += r[b][j] * err[b][i]
                    w[j * d + i] += rate * g / m
                }
            }
        }
        return r
    }

    /** One experience's learning in the brain (`learn_online`): the hub's synapses competitively towards [x] (joined),
     * excitability following, and each present spoke's readout by the delta rule from the hub's [rates]. */
    fun learnOnline(x: FloatArray, rates: FloatArray, rate: Float = t.atlLearningRate, readoutRate: Float = t.atlReadoutRate) {
        val k = min(t.atlK, n - 1)
        val drive = FloatArray(n)
        for (i in 0 until width) { val xi = x[i]; if (xi == 0f) continue; for (j in 0 until n) drive[j] += xi * wIn[i * n + j] }
        for (j in 0 until n) drive[j] -= bias[j]
        val kth = drive.sortedArrayDescending()[k]
        val h = FloatArray(n) { max(drive[it] - kth, 0f) }
        var mx = 0f
        for (v in h) mx = max(mx, v)
        for (j in 0 until n) h[j] = h[j] / (mx + 1e-9f)
        for (i in 0 until width) for (j in 0 until n) wIn[i * n + j] = wIn[i * n + j] + rate * (x[i] * h[j] - wIn[i * n + j] * h[j])
        for (j in 0 until n) {
            var s = 0f
            for (i in 0 until width) s += wIn[i * n + j] * wIn[i * n + j]
            val norm = sqrt(s) + 1e-12f
            for (i in 0 until width) wIn[i * n + j] = wIn[i * n + j] / norm
        }
        val share = k.toFloat() / n
        for (j in 0 until n) bias[j] = (bias[j] + t.atlHomeostasis * ((if (h[j] > 0f) 1f else 0f) - share)).coerceIn(0f, t.atlBiasMax)
        var o = 0
        for ((s, d) in spokes) {
            var a = 0f
            for (i in 0 until d) a += kotlin.math.abs(x[o + i])
            if (a > 0f) {
                val w = wOut.getValue(s)
                for (i in 0 until d) {
                    var p = 0f
                    for (j in 0 until n) p += rates[j] * w[j * d + i]
                    val err = x[o + i] - p
                    for (j in 0 until n) w[j * d + i] += readoutRate * rates[j] * err
                }
            }
            o += d
        }
    }
}
