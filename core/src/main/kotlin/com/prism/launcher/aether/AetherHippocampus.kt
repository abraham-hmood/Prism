package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The hippocampal formation (Phase 7) -- AetherCortex's `core/hippocampus.py`, operation for operation
 * (AetherPhase7Test checks it against the Python fixture).
 *
 * EC -> DG (sparse perforant path; granule cells under basket-cell feedback inhibition; competitive
 * learning), DG -> CA3 (facilitating mossy-fibre detonators), EC -> CA3 (perforant path), CA3 -> CA3
 * (recurrent collaterals: one-shot asymmetric-STDP storage with heterosynaptic competition, attractor
 * recall), CA3 -> CA1 (Schaffer collaterals, plastic), EC -> CA1 (temporoammonic, cell for cell, plus
 * medial EC grid input), CA1 -> subiculum -> EC deep. CA1 compares EC with CA3's recall: the novelty
 * that sets acetylcholine. Acetylcholine suppresses recurrent and Schaffer transmission and opens their
 * plasticity; septal theta modulates CA3/CA1 inhibition. At rest, a few kicked CA3 cells ignite sharp-wave
 * ripples that replay stored sequences, and the replayed patterns teach a slow neocortical store.
 * Grid cells path-integrate self-motion (sum of three plane waves per module).
 */
object AetherHippocampus {
    private val t = AetherTuning
    val ORDER = listOf("dg", "dg_bc", "ca3", "ca3_bc", "ca1", "ca1_bc", "sub")

    class GridCells(modules: Int = AetherTuning.gridModules, perModule: Int = AetherTuning.gridPerModule, seed: Long = 0) {
        val n = modules * perModule
        private val kx: FloatArray
        private val ky: FloatArray
        private val phase: FloatArray
        val position = FloatArray(2)

        init {
            val rand = DevStream(seed, "hippocampus/grid")
            val orient = AetherPopulations.uniform(rand, 0, modules)
            val ox = AetherPopulations.uniform(rand, 100, n)
            val oy = AetherPopulations.uniform(rand, 200000, n)
            kx = FloatArray(n * 3); ky = FloatArray(n * 3); phase = FloatArray(n * 3)
            for (c in 0 until n) {
                val m = c / perModule
                val spacing = t.gridSpacingM.toDouble() * sqrt(2.0).pow(m)
                val o = (orient[m] * (PI / 3.0).toFloat()).toDouble()
                val k = 4.0 * PI / (sqrt(3.0) * spacing)
                val offX = ox[c] * spacing; val offY = oy[c] * spacing
                for (d in 0 until 3) {
                    val a = o + d * (PI / 3.0)
                    kx[c * 3 + d] = (k * cos(a)).toFloat(); ky[c * 3 + d] = (k * sin(a)).toFloat()
                    phase[c * 3 + d] = (k * cos(a) * offX + k * sin(a) * offY).toFloat()
                }
            }
        }

        fun reset() = position.fill(0f)

        fun rates(x: Float, y: Float, out: FloatArray) {
            for (c in 0 until n) {
                var drive = 0f
                for (d in 0 until 3) drive += cos(kx[c * 3 + d] * x + ky[c * 3 + d] * y - phase[c * 3 + d])
                out[c] = t.gridPeakHz * max((drive + 1.5f) / 4.5f, 0f).pow(t.gridSharpness)
            }
        }

        /** [velocity] [T][2] (m/s) -> grid rates [T][n] (Hz) along the path integrated from [position]. */
        fun run(velocity: Array<FloatArray>): Array<FloatArray> {
            val dt = (AetherCells.dtMs() / 1000.0).toFloat()
            var cx = 0f; var cy = 0f
            return Array(velocity.size) { s ->
                cx += velocity[s][0]; cy += velocity[s][1]
                val out = FloatArray(n)
                rates(position[0] + cx * dt, position[1] + cy * dt, out)
                out
            }.also { position[0] = position[0] + cx * dt; position[1] = position[1] + cy * dt }
        }
    }

    class Formation(val name: String, val nEc: Int, val nGrid: Int = 0, seed: Long = 0) {
        val nIn = nEc + nGrid
        val nDg = t.dgExpansion * nEc
        val n = nEc
        val nBcDg = max(1, nDg / t.hpcBasketRatio)
        val nBc = max(1, n / t.hpcBasketRatio)
        val dgIdx: IntArray; val ca3Idx: IntArray; val mfIdx: IntArray; val taIdx: IntArray
        val wDg: FloatArray
        val wCa3: FloatArray
        val wSc0: FloatArray
        /** Episodic weights (per conversation): CA3 recurrent [pre * n + post], Schaffer [pre * n + post]. */
        val wRc = FloatArray(n * n)
        val wSc = FloatArray(n * n)
        /** The neocortical store, learned slowly from replay [nEc * nEc]. */
        val wCortex = FloatArray(nEc * nEc)
        val pops = linkedMapOf("dg" to AetherPopulations.Pop("gc", nDg), "dg_bc" to AetherPopulations.Pop("bc", nBcDg),
            "ca3" to AetherPopulations.Pop("pyr", n), "ca3_bc" to AetherPopulations.Pop("bc", nBc),
            "ca1" to AetherPopulations.Pop("pyr", n), "ca1_bc" to AetherPopulations.Pop("bc", nBc), "sub" to AetherPopulations.Pop("pyr", n))
        private val prev = ORDER.associateWith { FloatArray(pops.getValue(it).n) }
        val mfU = FloatArray(nDg) { AetherTuning.mfU0 }
        var learning = false
        val lesions = HashSet<String>()
        var novelty = 0f
        /** This pass's spikes per population [T][n]. */
        var last: Map<String, Array<FloatArray>> = emptyMap()

        init {
            val rand = DevStream(seed, "hippocampus/$name")
            val kDg = t.dgInputs; val kCa3 = t.ca3PpInputs; val kMf = t.ca3MfInputs
            var off = 0L
            dgIdx = AetherPopulations.below(rand, off, nDg * kDg, nIn); off += nDg * kDg
            ca3Idx = AetherPopulations.below(rand, off, n * kCa3, nIn); off += n * kCa3
            mfIdx = AetherPopulations.below(rand, off, n * kMf, nDg); off += n * kMf
            wDg = AetherPopulations.uniform(rand, off, nDg * kDg).also { a -> for (i in a.indices) a[i] = 0.5f + a[i] }; off += nDg * kDg
            wCa3 = AetherPopulations.uniform(rand, off, n * kCa3).also { a -> for (i in a.indices) a[i] = 0.5f + a[i] }; off += n * kCa3
            wSc0 = AetherPopulations.uniform(rand, off, n * n).also { a -> for (i in a.indices) a[i] = t.scBase * a[i] }; off += (n * n).toLong()
            val kTa = if (nGrid > 0) t.ca1GridInputs else 1
            taIdx = AetherPopulations.below(rand, off, n * kTa, max(nGrid, 1)).also { a -> for (i in a.indices) a[i] += nEc }
        }

        fun reset() {
            for (p in pops.values) p.reset()
            mfU.fill(t.mfU0)
            for (a in prev.values) a.fill(0f)
        }

        /** The end of a conversation: its episodic weights go. */
        fun forget() { wRc.fill(0f); wSc.fill(0f) }

        fun advance(elapsedMs: Double) {
            val keep = exp(-elapsedMs / t.hpcForgetTauMs).toFloat()
            for (k in wRc.indices) { wRc[k] *= keep; wSc[k] *= keep }
        }

        fun persisted(): List<FloatArray> = listOf(wDg, wCortex)

        /**
         * A pass (`run`): [ec] [T][nEc] entorhinal spikes; [grid] [T][nGrid] grid rates (Hz); [theta] [T]
         * septal theta phase (radians, null for none); [ach]; [encode] the encoding gate; [cue] [T][n] extra
         * current onto CA3. Returns the subiculum's spikes [T][n].
         */
        fun run(ec: Array<FloatArray>, grid: Array<FloatArray>? = null, theta: FloatArray? = null, ach: Float = AetherTuning.achBase,
                encode: Float = 1f, cue: Array<FloatArray>? = null): Array<FloatArray> {
            val steps = ec.size
            val dt = AetherCells.dtMs().toFloat()
            val lesioned = "hippocampus" in lesions
            val mossy = if ("dg" in lesions) 0f else 1f
            val recurrent = if ("ca3" in lesions) 0f else 1f
            val recScale = recurrent * (1f - t.achRecSuppression * ach)
            val scScale = 1f - t.achRecSuppression * ach
            val wScAll = FloatArray(n * n) { wSc[it] + wSc0[it] }
            val dMf = AetherPopulations.decay(t.mfTauFMs); val dTr = AetherPopulations.decay(t.hpcStdpTauMs)
            val dExc = AetherPopulations.decay(t.hpcTauExcMs); val dInh = AetherPopulations.decay(t.hpcTauInhMs)
            val dRc = if (learning) FloatArray(n * n) else null
            val dSc = if (learning) FloatArray(n * n) else null
            val dDg = if (learning) FloatArray(wDg.size) else null
            val post3 = FloatArray(n); val post1 = FloatArray(n)
            val trace = FloatArray(n)
            val ecAcc = FloatArray(n); val scAcc = FloatArray(n)
            val rec = ORDER.associateWith { p -> Array(steps) { FloatArray(pops.getValue(p).n) } }
            val gridScale = dt / 1000f
            val x = FloatArray(nIn); val xg = FloatArray(nIn)
            val kDg = t.dgInputs; val kCa3 = t.ca3PpInputs; val kMf = t.ca3MfInputs; val kTa = if (nGrid > 0) t.ca1GridInputs else 0
            val dgFf = FloatArray(nDg); val ca3In = FloatArray(n); val ca1In = FloatArray(n); val ta = FloatArray(n)
            val dgP = pops.getValue("dg"); val dgBc = pops.getValue("dg_bc"); val ca3P = pops.getValue("ca3")
            val ca3Bc = pops.getValue("ca3_bc"); val ca1P = pops.getValue("ca1"); val ca1Bc = pops.getValue("ca1_bc"); val subP = pops.getValue("sub")
            for (ts in 0 until steps) {
                for (i in 0 until nEc) { x[i] = ec[ts][i]; xg[i] = ec[ts][i] }
                for (i in 0 until nGrid) { val g = (grid?.get(ts)?.get(i) ?: 0f) * gridScale; x[nEc + i] = g; xg[nEc + i] = g * t.gridInputGain }
                val th = if (theta != null) t.thetaInhibition * 0.5f * cos(theta[ts]) else 0f
                val pv = prev
                val pDg = pv.getValue("dg"); val pCa3 = pv.getValue("ca3"); val pCa1 = pv.getValue("ca1")
                val mDgBc = mean(pv.getValue("dg_bc")); val mDg = mean(pDg); val mCa3 = mean(pCa3); val mCa3Bc = mean(pv.getValue("ca3_bc"))
                val mCa1 = mean(pCa1); val mCa1Bc = mean(pv.getValue("ca1_bc"))
                for (g in 0 until nDg) { var s = 0f; for (k in 0 until kDg) s += xg[dgIdx[g * kDg + k]] * wDg[g * kDg + k]; dgFf[g] = t.wPpDg * s }
                for (c in 0 until n) {
                    var pp = 0f; for (k in 0 until kCa3) pp += x[ca3Idx[c * kCa3 + k]] * wCa3[c * kCa3 + k]
                    var mf = 0f; for (k in 0 until kMf) { val d = mfIdx[c * kMf + k]; mf += pDg[d] * mfU[d] }
                    ca3In[c] = mossy * t.wMf * mf + t.wPpCa3 * pp
                }
                val rcScale = recScale * t.wRc; val scS = scScale * t.wSc
                val rc = FloatArray(n); val sc = FloatArray(n)
                for (i in 0 until n) { val pi = pCa3[i]; if (pi == 0f) continue; val b = i * n
                    for (j in 0 until n) { rc[j] += pi * wRc[b + j]; sc[j] += pi * wScAll[b + j] } }
                for (j in 0 until n) {
                    ca3In[j] = ca3In[j] + rcScale * rc[j]
                    var tj = t.wTa * x[j]
                    if (nGrid > 0) { var s = 0f; for (k in 0 until kTa) s += x[taIdx[j * kTa + k]]; tj += t.wTaGrid * s }
                    ta[j] = tj
                    ca1In[j] = tj + scS * sc[j]
                }
                val dgInh = t.wBcDg * mDgBc; val ca3Inh = t.wBcCa3 * mCa3Bc; val ca1Inh = t.wBcCa1 * mCa1Bc
                dgP.step(dgFf, FloatArray(nDg) { dgInh }, { 0f }, dExc, dInh)
                dgBc.step(FloatArray(nBcDg) { t.wDgBc * mDg }, null, { t.hpcBiasBc }, dExc, dInh)
                ca3P.step(ca3In, FloatArray(n) { ca3Inh }, { k -> t.hpcBiasPyr - th + (cue?.get(ts)?.get(k) ?: 0f) }, dExc, dInh)
                ca3Bc.step(FloatArray(nBc) { t.wCa3Bc * mCa3 }, null, { t.hpcBiasBc }, dExc, dInh)
                ca1P.step(ca1In, FloatArray(n) { ca1Inh }, { t.hpcBiasPyr - th }, dExc, dInh)
                ca1Bc.step(FloatArray(nBc) { t.wCa1Bc * mCa1 }, null, { t.hpcBiasBc }, dExc, dInh)
                subP.step(FloatArray(n) { t.wCa1Sub * pCa1[it] }, null, { t.hpcBiasSub }, dExc, dInh)
                if (lesioned) for (p in pops.values) p.spikes.fill(0f)
                val sDg = dgP.spikes; val s3 = ca3P.spikes; val s1 = ca1P.spikes
                for (d in 0 until nDg) mfU[d] = t.mfU0 + (mfU[d] - t.mfU0) * dMf + t.mfFacilitation * (1f - mfU[d]) * sDg[d]
                if (dRc != null && dSc != null) {
                    for (i in 0 until n) {
                        val tri = trace[i]; val si = s3[i]; val b = i * n
                        if (tri == 0f && si == 0f) continue
                        for (j in 0 until n) {
                            dRc[b + j] = dRc[b + j] + tri * s3[j] - t.ca3StdpLtd * (si * trace[j])
                            dSc[b + j] = dSc[b + j] + tri * s1[j]
                        }
                    }
                }
                for (j in 0 until n) { post3[j] += s3[j]; post1[j] += s1[j]; trace[j] = trace[j] * dTr + s3[j] }
                for (j in 0 until n) ecAcc[j] += ta[j]
                val scNow = FloatArray(n)
                for (i in 0 until n) { val si = s3[i]; if (si == 0f) continue; val b = i * n; for (j in 0 until n) scNow[j] += si * wScAll[b + j] }
                for (j in 0 until n) scAcc[j] += scNow[j]
                if (dDg != null) for (g in 0 until nDg) { val post = sDg[g]; if (post == 0f) continue
                    for (k in 0 until kDg) { val idx = g * kDg + k; dDg[idx] += post * (xg[dgIdx[idx]] - wDg[idx]) } }
                for (p in ORDER) { val sp = pops.getValue(p).spikes; System.arraycopy(sp, 0, rec.getValue(p)[ts], 0, sp.size); System.arraycopy(sp, 0, prev.getValue(p), 0, sp.size) }
            }
            var num = 0f; var e2 = 0f; var s2 = 0f; var eSum = 0f
            for (j in 0 until n) { num += ecAcc[j] * scAcc[j]; e2 += ecAcc[j] * ecAcc[j]; s2 += scAcc[j] * scAcc[j]; eSum += ecAcc[j] }
            novelty = if (eSum > 0f) 1f - num / (sqrt(e2) * sqrt(s2) + 1e-6f) else 0f
            if (learning && dRc != null && dSc != null && dDg != null) {
                val gate = encode * t.achPlasticityGain * ach
                val newRc = FloatArray(n * n); val newSc = FloatArray(n * n)
                for (i in 0 until n) for (j in 0 until n) {
                    val k = i * n + j
                    val drc = if (i == j) 0f else (dRc[k] - wRc[k] * post3[j])
                    newRc[k] = min(max(wRc[k] + t.ca3RcRate * gate * drc, 0f), t.hpcWMax)
                    newSc[k] = min(max(wSc[k] + t.scRate * gate * (dSc[k] - wSc[k] * post1[j]), 0f), t.hpcWMax)
                }
                for (j in 0 until n) {
                    var sr = 0f; var ss = 0f
                    for (i in 0 until n) { sr += newRc[i * n + j]; ss += newSc[i * n + j] }
                    val fr = min(1f, t.hpcSumMax / (sr + 1e-6f)); val fs = min(1f, t.hpcSumMax / (ss + 1e-6f))
                    for (i in 0 until n) { wRc[i * n + j] = newRc[i * n + j] * fr; wSc[i * n + j] = newSc[i * n + j] * fs }
                }
                for (k in wDg.indices) wDg[k] = min(max(wDg[k] + t.dgRate * dDg[k], 0f), t.hpcWMax)
            }
            last = rec
            return rec.getValue("sub")
        }

        private fun mean(a: FloatArray): Float { var s = 0f; for (v in a) s += v; return s / a.size }

        /** What the neocortex alone completes from an entorhinal pattern (rates), per unit of cue (`cortical_recall`). */
        fun corticalRecall(ecRates: FloatArray): FloatArray {
            var mx = 0f
            for (v in ecRates) mx = max(mx, v)
            val cue = FloatArray(nEc) { ecRates[it] / (mx + 1e-6f) }
            var total = 0f
            for (v in cue) total += v
            val out = FloatArray(nEc)
            for (i in 0 until nEc) { val c = cue[i]; if (c == 0f) continue; val b = i * nEc; for (j in 0 until nEc) out[j] += c * wCortex[b + j] }
            for (j in 0 until nEc) out[j] = max(out[j], 0f) / (total + 1e-6f)
            return out
        }

        /** Replay's reinstated pattern teaches the neocortical store (`consolidate`): [sub] [T][nEc] from a ripple;
         * [gain] scales the learning (Phase 11: a replay coupled to a spindle teaches the cortex, an uncoupled one hardly). */
        fun consolidate(sub: Array<FloatArray>, gain: Float = 1f) {
            val r = FloatArray(nEc)
            for (s in sub) for (j in 0 until nEc) r[j] += s[j]
            for (j in 0 until nEc) r[j] = r[j] / sub.size
            var mx = 0f
            for (v in r) mx = max(mx, v)
            for (j in 0 until nEc) r[j] = r[j] / (mx + 1e-6f)
            for (i in 0 until nEc) for (j in 0 until nEc) {
                val k = i * nEc + j
                val hebb = if (i == j) 0f else r[i] * r[j]
                wCortex[k] = min(max(wCortex[k] * (1f - t.cortexDecay) + t.cortexRate * gain * hebb, 0f), t.cortexWMax)
            }
        }

        /** Phase 11: NREM's renormalisation of the neocortical store (`downscale`): every weight scaled down by [fraction],
         * those left below SHY_PRUNE removed -- the strong associations keep their place, the incidental ones fall away. */
        fun downscale(fraction: Double) {
            val keep = (1.0 - fraction).toFloat()
            for (k in wCortex.indices) { val w = wCortex[k] * keep; wCortex[k] = if (w < t.shyPrune) 0f else w }
        }
    }

    /** Spontaneous activity seeding a sharp wave: a few CA3 cells kicked at its start (`ripple_cue`). */
    fun rippleCue(stream: DevStream, event: Int, steps: Int, n: Int): Array<FloatArray> {
        val cells = t.rippleSeedCells
        val idx = IntArray(cells) { stream.below((event * cells + it).toLong(), n.toLong()).toInt() }
        return Array(steps) { s -> FloatArray(n).also { row -> if (s < t.rippleSeedMs.toInt()) for (c in idx) row[c] = t.rippleSeedPa } }
    }
}
