package com.prism.launcher.aether

import kotlin.math.exp
import kotlin.math.min

/**
 * Audiovisual speech in the superior temporal sulcus (Phase 8) -- AetherCortex's `core/multisensory.py`,
 * operation for operation (AetherPhase8Test checks it against the Python fixture).
 *
 * Category cells receive the auditory belt/parabelt and the visual IT; each modality's support for a
 * category is a Gaussian of the input's distance from that category's learned prototype, relative to the
 * best-matching category's; the two supports add and their product adds again (superadditive, NMDA-like),
 * and a shared inhibitory pool makes the categories compete. A heard /ba/ with a seen /ga/ is best
 * supported jointly by /da/: the McGurk effect.
 */
object AetherMultisensory {
    private val t = AetherTuning

    class STS(val name: String, val nAud: Int, val nVis: Int, val nCat: Int) {
        val per = t.stsPerCategory
        /** Prototypes [nCat][n]. */
        val wA = FloatArray(nCat * nAud) { 1f / nAud }
        val wV = FloatArray(nCat * nVis) { 1f / nVis }
        /** How often each category has been learned, per modality [2][nCat]. */
        val seen = FloatArray(2 * nCat)
        val cells = AetherPopulations.Pop("ctx", nCat * per)
        val inh = AetherPopulations.Pop("bc", t.stsInhCells)
        val traceA = FloatArray(nAud); val traceV = FloatArray(nVis)
        private val prevInh = FloatArray(inh.n)
        val lastAud = FloatArray(nCat); val lastVis = FloatArray(nCat)

        fun persisted(): List<FloatArray> = listOf(wA, wV, seen)
        fun reset() { cells.reset(); inh.reset(); traceA.fill(0f); traceV.fill(0f); prevInh.fill(0f) }
        /** A pass begins (as the Python's `run` does): the inhibitory pool's last spikes are gone. */
        fun beginPresentation() = prevInh.fill(0f)

        private fun scale(w: FloatArray, n: Int, k: Int): Float {
            var num = 0f; var den = 0f
            for (a in 0 until nCat) for (b in 0 until nCat) {
                if (a == b || seen[k * nCat + a] <= 0f || seen[k * nCat + b] <= 0f) continue
                var d2 = 0f
                for (i in 0 until n) { val d = w[a * n + i] - w[b * n + i]; d2 += d * d }
                num += d2; den += 1f
            }
            return num / (den + 1e-9f) + 1e-9f
        }

        /** Each category's support for input [x] (`evidence`). */
        fun evidence(x: FloatArray, w: FloatArray, n: Int, k: Int, into: FloatArray) {
            val sum = x.sum()
            if (sum <= 0f) { into.fill(0f); return }
            val d2 = FloatArray(nCat) { c ->
                var s = 0f
                for (i in 0 until n) { val d = x[i] / (sum + 1e-9f) - w[c * n + i]; s += d * d }
                if (seen[k * nCat + c] > 0f) s else s + 1e6f
            }
            var mn = Float.POSITIVE_INFINITY
            for (v in d2) mn = min(mn, v)
            val width = if (k == 0) t.stsWidthA else t.stsWidthV
            val sc = scale(w, n, k)
            for (c in 0 until nCat) into[c] = if (seen[k * nCat + c] > 0f) exp(-0.5f * (d2[c] - mn) / (width * width * sc)) else 0f
        }

        fun step(aud: FloatArray, vis: FloatArray) {
            val d = AetherPopulations.decay(t.stsTraceMs)
            for (i in 0 until nAud) traceA[i] = traceA[i] * d + aud[i] * (1f - d)
            for (i in 0 until nVis) traceV[i] = traceV[i] * d + vis[i] * (1f - d)
            evidence(traceA, wA, nAud, 0, lastAud)
            evidence(traceV, wV, nVis, 1, lastVis)
            val drive = FloatArray(nCat) { t.stsWA * lastAud[it] + t.stsWV * lastVis[it] + t.stsWAv * lastAud[it] * lastVis[it] }
            val inhMean = prevInh.average().toFloat()
            val dE = AetherPopulations.decay(t.visTauExcMs); val dI = AetherPopulations.decay(t.visTauInhMs)
            cells.step(null, FloatArray(cells.n) { t.stsWInh * inhMean }, { t.stsTonic + drive[it / per] }, dE, dI)
            val cellMean = cells.spikes.average().toFloat()
            inh.step(FloatArray(inh.n) { t.stsWEI * cellMean }, null, { 0f }, dE, dI)
            inh.spikes.copyInto(prevInh)
        }

        /** Teacher-gated instar learning from congruent speech (`learn`): rows of rates and labels. */
        fun learn(audRates: Array<FloatArray>, visRates: Array<FloatArray>, label: Array<FloatArray>, rate: Float = t.stsLearningRate) {
            for ((k, pair) in listOf(Pair(audRates, wA), Pair(visRates, wV)).withIndex()) {
                val (x, w) = pair
                val n = if (k == 0) nAud else nVis
                val b = x.size
                val gSum = FloatArray(nCat); val gx = FloatArray(nCat * n)
                for (r in 0 until b) {
                    val s = x[r].sum()
                    if (s <= 0f) continue
                    for (c in 0 until nCat) { val g = label[r][c]; if (g == 0f) continue; gSum[c] += g
                        for (i in 0 until n) gx[c * n + i] += g * x[r][i] / (s + 1e-9f) }
                }
                for (c in 0 until nCat) {
                    val first = seen[k * nCat + c] == 0f && gSum[c] > 0f
                    for (i in 0 until n) {
                        val q = c * n + i
                        w[q] = if (first) gx[q] / (gSum[c] + 1e-9f) else w[q] + rate * (gx[q] - w[q] * gSum[c]) / b
                    }
                    seen[k * nCat + c] += gSum[c]
                }
            }
        }

        /** Each category's cells' mean spike count over the recorded steps. */
        fun categoryRates(spikes: Array<FloatArray>): FloatArray = FloatArray(nCat) { c ->
            var s = 0f
            for (row in spikes) for (p in 0 until per) s += row[c * per + p]
            s / (spikes.size * per)
        }
    }
}
