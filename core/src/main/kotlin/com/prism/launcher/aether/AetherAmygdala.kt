package com.prism.launcher.aether

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * The amygdala's fear and extinction circuits (Phase 7) -- AetherCortex's `core/amygdala.py`, operation
 * for operation (AetherPhase7Test checks it against the Python fixture).
 *
 * Cue lines -> BLA fear neurons (plastic, US-gated Hebbian: extinction never erases them); US -> BLA;
 * BLA fear -> CeL ON -| CeL OFF -| CeM (disinhibition) and BLA -> CeM directly; CeM is the output
 * (freezing; it drives the locus coeruleus and salience). Cue lines -> infralimbic (vmPFC) cells, gated by
 * how well the hippocampal context matches each cell's preference: potentiated where a feared cue's US
 * never came, so extinction is learned and retrieved in its context (fear renews elsewhere); IL -> ITC -|
 * CeM and IL -> BLA extinction neurons -| fear neurons. Extinction memory fades over days (spontaneous
 * recovery); fear memory does not.
 */
object AetherAmygdala {
    private val t = AetherTuning
    val ORDER = listOf("fear", "ext", "cel_on", "cel_off", "cem", "itc", "il")
    private val TYPES = mapOf("fear" to "bla", "ext" to "bla", "cel_on" to "cea", "cel_off" to "cea", "cem" to "cea", "itc" to "cea", "il" to "pyr")

    class Circuit(val name: String, val nCs: Int, val nCtx: Int, seed: Long = 0) {
        val n = AetherTuning.amyCells
        val pops = ORDER.associateWith { AetherPopulations.Pop(TYPES.getValue(it), n) }
        private val prev = ORDER.associateWith { FloatArray(n) }
        val wFear: FloatArray
        val wExt = FloatArray(nCs * n)
        val wCtx: FloatArray
        val trace = FloatArray(nCs)
        var learning = false
        var last: Map<String, Array<FloatArray>> = emptyMap()

        init {
            val rand = DevStream(seed, "amygdala/$name")
            wFear = AetherPopulations.uniform(rand, 0, nCs * n).also { a -> for (i in a.indices) a[i] = t.amyWInit * a[i] }
            wCtx = AetherPopulations.uniform(rand, (nCs * n).toLong(), nCtx * n).let { u -> FloatArray(u.size) { if (u[it] < t.amyCtxDensity) 1f else 0f } }
        }

        fun reset() { for (p in pops.values) p.reset(); for (a in prev.values) a.fill(0f); trace.fill(0f) }
        fun persisted(): List<FloatArray> = listOf(wFear, wExt)
        fun advance(elapsedMs: Double) { val keep = exp(-elapsedMs / t.amyExtTauMs).toFloat(); for (k in wExt.indices) wExt[k] *= keep }

        /** A pass (`run`): [cs] [T][nCs] cue spikes, [us] [T] the aversive drive, [context] [nCtx]. Returns CeM's spikes. */
        fun run(cs: Array<FloatArray>, us: FloatArray? = null, context: FloatArray? = null): Array<FloatArray> {
            val steps = cs.size
            val ctx = context ?: FloatArray(nCtx)
            var ctxSum = 0f
            for (v in ctx) ctxSum += v
            val match = FloatArray(n) { j -> var s = 0f; for (i in 0 until nCtx) s += ctx[i] * wCtx[i * n + j]; s / (ctxSum + 1e-6f) }
            var mMax = 0f
            for (v in match) mMax = max(mMax, v)
            for (j in 0 until n) match[j] = match[j] / (mMax + 1e-6f)
            val ctxIl = FloatArray(n) { t.amyCtxIl * match[it] }
            val dTr = AetherPopulations.decay(t.amyTraceTauMs)
            val dExc = AetherPopulations.decay(t.amyTauExcMs); val dInh = AetherPopulations.decay(t.amyTauInhMs)
            val perLine = t.amyCsRef.toFloat() / nCs.toFloat()
            val dF = FloatArray(nCs * n); val dE = FloatArray(nCs * n)
            var expect = 0f
            var usMax = 0f
            val rec = ORDER.associateWith { Array(steps) { FloatArray(n) } }
            for (ts in 0 until steps) {
                val x = cs[ts]
                val u = us?.get(ts) ?: 0f
                usMax = max(usMax, u)
                val pm = ORDER.associateWith { p -> var s = 0f; for (v in prev.getValue(p)) s += v; s / n }
                val csFear = FloatArray(n); val csIl = FloatArray(n)
                for (i in 0 until nCs) { val xi = x[i]; if (xi == 0f) continue; val b = i * n
                    for (j in 0 until n) { csFear[j] += xi * wFear[b + j]; csIl[j] += xi * wExt[b + j] } }
                val fearScale = t.amyCsFear * perLine; val ilScale = t.amyCsIl * perLine
                fun all(v: Float) = FloatArray(n) { v }
                val inputs = mapOf(
                    "fear" to Pair(FloatArray(n) { fearScale * csFear[it] + t.amyUsFear * u }, all(t.amyExtFear * pm.getValue("ext"))),
                    "ext" to Pair(all(t.amyIlExt * pm.getValue("il")), null),
                    "cel_on" to Pair(all(t.amyFearCel * pm.getValue("fear")), null),
                    "cel_off" to Pair(null, all(t.amyOnOff * pm.getValue("cel_on"))),
                    "cem" to Pair(all(t.amyFearCem * pm.getValue("fear")), all(t.amyOffCem * pm.getValue("cel_off") + t.amyItcCem * pm.getValue("itc"))),
                    "itc" to Pair(all(t.amyIlItc * pm.getValue("il") + t.amyExtItc * pm.getValue("ext")), null),
                    "il" to Pair(FloatArray(n) { ilScale * csIl[it] * match[it] }, null))
                for (p in ORDER) {
                    val (exc, inh) = inputs.getValue(p)
                    val direct: (Int) -> Float = when (p) {
                        "fear", "ext" -> { _ -> t.amyBiasBla }
                        "cel_off" -> { _ -> t.amyBiasCelOff }
                        "cem" -> { _ -> t.amyBiasCem }
                        "il" -> { k -> t.amyBiasIl + ctxIl[k] }
                        else -> { _ -> t.amyBiasCea }
                    }
                    pops.getValue(p).step(exc, inh, direct, dExc, dInh)
                }
                for (i in 0 until nCs) trace[i] = trace[i] * dTr + x[i]
                val fearS = pops.getValue("fear").spikes; val ilS = pops.getValue("il").spikes
                for (i in 0 until nCs) {
                    val tu = trace[i] * u; val tr = trace[i]; val b = i * n
                    for (j in 0 until n) {
                        dF[b + j] += tu * fearS[j]
                        dE[b + j] += tr * ((ilS[j] + t.amyIlEligible) * match[j])
                    }
                }
                expect += pops.getValue("cem").mean()
                for (p in ORDER) { val sp = pops.getValue(p).spikes; System.arraycopy(sp, 0, rec.getValue(p)[ts], 0, n); System.arraycopy(sp, 0, prev.getValue(p), 0, n) }
            }
            val surprise = max(expect / steps.toFloat() * t.amyCemExpectation - usMax, 0f)
            if (learning) {
                for (k in wFear.indices) {
                    wFear[k] = min(max(wFear[k] + t.amyFearRate * dF[k], 0f), t.amyWMax)
                    wExt[k] = min(max(wExt[k] + t.amyExtRate * (surprise * dE[k]), 0f), t.amyWMax)
                }
            }
            last = rec
            return rec.getValue("cem")
        }

        /** Phase 11: REM's reprocessing of an emotional memory (`depotentiate`): its potentiation above the naive weight
         * reduced by [fraction]; extinction untouched. */
        fun depotentiate(fraction: Double) {
            val f = fraction.toFloat()
            for (k in wFear.indices) wFear[k] = wFear[k] - f * max(wFear[k] - t.amyWInit, 0f)
        }

        /** Freezing (0..1): CeM's rate over the pass against its saturating rate. */
        fun freezing(): Float {
            val cem = last["cem"] ?: return 0f
            var s = 0f
            for (row in cem) for (v in row) s += v
            val rate = s / (cem.size * n) * (1000f / AetherCells.dtMs().toFloat())
            return (rate / t.amyCemMaxHz).coerceIn(0f, 1f)
        }
    }
}
