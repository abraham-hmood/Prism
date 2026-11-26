package com.prism.launcher.aether

import com.prism.launcher.platform.FloatStore

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The cerebellum proper (Phase 6) -- AetherCortex's `core/cerebellum.py`, operation for operation
 * (AetherPhase6Test checks it against the Python fixture).
 *
 * Mossy fibres -> granule cells (4 each, sparse and fixed: Marr's expansion recoding), Golgi cells
 * inhibiting granule cells recurrently (sparse codes that change over time under a steady input --
 * what lets the circuit time a response; Yamazaki & Tanaka 2007), parallel fibres -> Purkinje cells
 * (plastic: climbing-fibre-coincident LTD, parallel-fibre-alone LTP), parallel fibres -> molecular
 * layer interneurons -| Purkinje, the inferior olive's climbing fibre (one per microzone) -> Purkinje,
 * Purkinje -| deep nuclei, mossy collaterals -> deep nuclei, deep nuclei -| olive. A microzone's
 * olive fires above its resting rate for a positive error and below it for a negative one, so the rule
 * is signed around the olive's baseline. Each output is a push-pull pair of microzones with identical
 * cells and inputs whose olives get the error with opposite signs; the output is the difference of
 * their nuclear rates over the resting rate -- zero untrained, moved only by learning.
 * Cells: AdEx (mV, ms, pF, nS, pA), current synapses.
 */
object AetherCerebellum {
    private val t = AetherTuning
    val POPULATIONS = listOf("gr", "go", "mli", "pc", "dcn", "io")

    /** C, gL, E_L, V_T, dT, a, tau_w, b, V_r, peak, t_ref. */
    val CELLS = mapOf(
        "gr" to floatArrayOf(10f, 1f, -70f, -45f, 2f, 0f, 50f, 2f, -70f, 0f, 2f),
        "go" to floatArrayOf(100f, 5f, -60f, -50f, 2f, 0f, 100f, 20f, -58f, 0f, 2f),
        "mli" to floatArrayOf(50f, 5f, -65f, -50f, 2f, 0f, 50f, 5f, -60f, 0f, 1f),
        "pc" to floatArrayOf(200f, 10f, -65f, -50f, 2f, 0f, 50f, 10f, -55f, 0f, 2f),
        "dcn" to floatArrayOf(200f, 10f, -60f, -50f, 2f, 0f, 100f, 10f, -55f, 0f, 2f),
        "io" to floatArrayOf(100f, 5f, -60f, -50f, 2f, 0f, 200f, 100f, -60f, 0f, 50f),
    )

    fun bias(pop: String): Float = when (pop) {
        "gr" -> 0f; "go" -> t.cbBiasGo; "mli" -> t.cbBiasMli; "pc" -> t.cbBiasPc; "dcn" -> t.cbBiasDcn; else -> t.cbBiasIo
    }

    class Module(val name: String, val nMossy: Int, val nOut: Int, mossyToOutRaw: FloatArray,
                 expansion: Int = AetherTuning.cbExpansion, pcPerZone: Int = AetherTuning.cbPcPerZone, seed: Long = 0) {
        val nZones = 2 * nOut
        val nGr = expansion * nMossy
        val nGo = max(1, nGr / t.cbGrPerGo)
        val nPc = nZones * pcPerZone
        val nMli = max(1, nPc)
        val sizes = mapOf("gr" to nGr, "go" to nGo, "mli" to nMli, "pc" to nPc, "dcn" to nZones, "io" to nZones)
        val mfIdx: IntArray
        val goIdx: IntArray
        val grPool = IntArray(nGr) { it % nGo }
        val mfPool = IntArray(nMossy) { it % nGo }
        val pcZone = IntArray(nPc) { it / pcPerZone }   // zones 0..nOut-1 push, nOut..2nOut-1 pull
        /** The mossy collaterals' map onto the nuclei [nMossy * nZones], columns normalised (push and pull alike). */
        val mossyToOut: FloatArray
        val spread: Map<String, FloatArray>
        /** Parallel fibre -> Purkinje weights [nGr * nPc]. */
        /** Parallel-fibre synapses onto Purkinje cells: placed by [AetherStore], as large as a dense layer's weights. */
        val wPf = AetherStore.floats(nGr * nPc, AetherStore.BLOCK_ELEMENTS).also { it.fill(t.cbWInit) }
        var learning = false
        val pops = POPULATIONS.associateWith { AetherBasalGanglia.Pop(CELLS.getValue(it), sizes.getValue(it)) }
        val slow = FloatArray(nGr)
        val pfTrace = FloatArray(nGr)
        private val goPoolSize = FloatArray(nGo).also { s -> for (g in grPool) s[g] += 1f }.map { max(it, 1f) }.toFloatArray()
        private val mfPoolSize = FloatArray(nGo).also { s -> for (g in mfPool) s[g] += 1f }.map { max(it, 1f) }.toFloatArray()
        /** This pass's nuclear, Purkinje and olivary spikes [T][n] and mean granule activity [T]. */
        var lastDcn: Array<FloatArray> = emptyArray()
        var lastPc: Array<FloatArray> = emptyArray()
        var lastIo: Array<FloatArray> = emptyArray()
        var lastGranule = FloatArray(0)

        init {
            val rand = DevStream(seed, "cerebellum/$name")
            val k = t.cbMfPerGr
            mfIdx = IntArray(nGr * k) { rand.below(it.toLong(), nMossy.toLong()).toInt() }
            goIdx = IntArray(nGr * k) { rand.below((nGr * k + it).toLong(), nGo.toLong()).toInt() }
            val colSum = FloatArray(nOut)
            for (m in 0 until nMossy) for (o in 0 until nOut) colSum[o] += mossyToOutRaw[m * nOut + o]
            mossyToOut = FloatArray(nMossy * nZones) { idx ->
                val m = idx / nZones; val o = (idx % nZones) % nOut
                mossyToOutRaw[m * nOut + o] / max(colSum[o], 1e-6f)
            }
            // A pull zone's Purkinje, nuclear and olivary cells are copies of its push zone's.
            spread = POPULATIONS.withIndex().associate { (j, p) ->
                val paired = p == "pc" || p == "dcn" || p == "io"
                val size = if (paired) sizes.getValue(p) / 2 else sizes.getValue(p)
                val draw = AetherBasalGanglia.unitSpread(rand, 2L * nGr * k + j * 100003L, size, AetherTuning.cbHeterogeneity)
                p to (if (paired) draw + draw else draw)
            }
        }

        fun reset() { for (p in pops.values) p.reset(); slow.fill(0f); pfTrace.fill(0f) }
        fun persisted(): List<FloatStore> = listOf(wPf)

        /** Each output's learned signal (`signed`): push minus pull nuclear rate over the pass, over the resting rate. */
        fun signed(dcn: Array<FloatArray>): FloatArray {
            val hz = 1000f / AetherCells.dtMs().toFloat()
            val rate = FloatArray(nZones) { o -> var v = 0f; for (s in dcn.indices) v += dcn[s][o]; v / dcn.size * hz }
            return FloatArray(nOut) { (rate[it] - rate[nOut + it]) / t.cbDcnRestHz }
        }

        /**
         * A pass (`run`): [mossy] [T][nMossy] spikes or activity in [0, 1]; [error] [T][nOut] the signed
         * teaching signal (push zones take it, pull zones its negative). Returns the nuclei's spikes
         * [T][2 nOut] (push zones, then pull zones).
         */
        fun run(mossy: Array<FloatArray>, error: Array<FloatArray>? = null): Array<FloatArray> {
            val steps = mossy.size
            val k = t.cbMfPerGr
            val tonic = POPULATIONS.associateWith { p -> val b = bias(p); val sp = spread.getValue(p); FloatArray(sp.size) { b * sp[it] } }
            val d = { tau: Float -> exp(-AetherCells.dtMs() / tau.toDouble()).toFloat() }
            val dExc = d(t.cbTauExcMs); val dInh = d(t.cbTauInhMs); val dGo = d(t.cbTauGolgiMs)
            val dSlow = d(t.cbTauSlowMs); val dTrace = d(t.cbEligTauMs); val dNo = d(t.cbTauNoMs)
            val slowShare = (1.0 - exp(-AetherCells.dtMs() / t.cbTauSlowMs.toDouble())).toFloat()
            val dcnOut = Array(steps) { FloatArray(nZones) }
            val pcOut = Array(steps) { FloatArray(nPc) }
            val ioOut = Array(steps) { FloatArray(nZones) }
            val grRate = FloatArray(steps)
            val spikes = POPULATIONS.associateWith { FloatArray(sizes.getValue(it)) }
            val ext = POPULATIONS.associateWith { FloatArray(sizes.getValue(it)) }
            for (ts in 0 until steps) {
                val x = mossy[ts]
                val gr = ext.getValue("gr")
                for (g in 0 until nGr) {
                    var s = 0f
                    for (q in 0 until k) s += x[mfIdx[g * k + q]]
                    slow[g] = slow[g] * dSlow + s
                    gr[g] = t.cbMfGr * s + t.cbMfGrSlow * slow[g] * slowShare
                }
                val go = ext.getValue("go"); go.fill(0f)
                for (m in 0 until nMossy) go[mfPool[m]] += x[m]
                for (j in 0 until nGo) go[j] = t.cbMfGo * (go[j] / mfPoolSize[j])
                val dcn = ext.getValue("dcn"); dcn.fill(0f)
                for (m in 0 until nMossy) { val xm = x[m]; if (xm == 0f) continue; for (o in 0 until nZones) dcn[o] += xm * mossyToOut[m * nZones + o] }
                for (o in 0 until nZones) dcn[o] = t.cbMfDcn * dcn[o]
                val io = ext.getValue("io")
                for (o in 0 until nZones) {
                    val e = error?.get(ts)?.get(o % nOut) ?: 0f
                    io[o] = t.cbErrIo * (if (o < nOut) e else -e)
                }
                for (p in POPULATIONS) {
                    val pop = pops.getValue(p); val e = ext.getValue(p); val tn = tonic.getValue(p); val s = spikes.getValue(p)
                    val usesExt = p != "mli" && p != "pc"
                    for (c in s.indices) {
                        pop.exc[c] = pop.exc[c] * dExc + (if (usesExt) e[c] else 0f)
                        s[c] = AetherBasalGanglia.adexStep(pop.cell, pop.v, pop.w, pop.refr, c, tn[c] + pop.exc[c] - pop.inh[c])
                    }
                }
                val grS = spikes.getValue("gr"); val goS = spikes.getValue("go"); val mliS = spikes.getValue("mli")
                val pcS = spikes.getValue("pc"); val dcnS = spikes.getValue("dcn"); val ioS = spikes.getValue("io")
                // Transmission onto the next step.
                val pfGo = FloatArray(nGo)
                for (g in 0 until nGr) pfGo[grPool[g]] += grS[g]
                for (j in 0 until nGo) pfGo[j] = pfGo[j] / goPoolSize[j]
                var grSum = 0f
                for (v in grS) grSum += v
                val pfMli = grSum / nGr
                val pfPc = FloatArray(nPc)
                for (g in 0 until nGr) { if (grS[g] == 0f) continue; val base = g * nPc; for (p in 0 until nPc) pfPc[p] += grS[g] * wPf[base + p] }
                val pfScale = t.cbPfPc / nGr.toFloat()
                var mliSum = 0f
                for (v in mliS) mliSum += v
                val mliPc = mliSum / nMli
                val pcDcn = FloatArray(nZones)
                for (p in 0 until nPc) pcDcn[pcZone[p]] += pcS[p]
                for (o in 0 until nZones) pcDcn[o] = pcDcn[o] / (nPc / nZones).toFloat()   // the mean over the zone's Purkinje cells
                val goP = pops.getValue("go"); val mliP = pops.getValue("mli"); val pcP = pops.getValue("pc")
                val grP = pops.getValue("gr"); val dcnP = pops.getValue("dcn"); val ioP = pops.getValue("io")
                for (j in 0 until nGo) goP.exc[j] += t.cbGrGo * pfGo[j]
                for (j in 0 until nMli) mliP.exc[j] += t.cbGrMli * pfMli
                for (p in 0 until nPc) {
                    pcP.exc[p] += pfPc[p] * pfScale + t.cbCfPc * ioS[pcZone[p]]
                    pcP.inh[p] = pcP.inh[p] * dInh + t.cbMliPc * mliPc
                }
                for (g in 0 until nGr) {
                    var s = 0f
                    for (q in 0 until k) s += goS[goIdx[g * k + q]]
                    grP.inh[g] = grP.inh[g] * dGo + t.cbGoGr * s
                }
                for (o in 0 until nZones) {
                    dcnP.inh[o] = dcnP.inh[o] * dInh + t.cbPcDcn * pcDcn[o]
                    ioP.inh[o] = ioP.inh[o] * dNo + t.cbDcnIo * dcnS[o]
                }
                if (learning) {
                    for (g in 0 until nGr) pfTrace[g] = pfTrace[g] * dTrace + grS[g]
                    for (g in 0 until nGr) {
                        val tr = pfTrace[g]; val ltp = grS[g]; val base = g * nPc
                        for (p in 0 until nPc) {
                            val ltd = tr * ioS[pcZone[p]]
                            wPf[base + p] = min(max(wPf[base + p] + t.cbLtp * ltp - t.cbLtd * ltd, 0f), t.cbWMax)
                        }
                    }
                }
                System.arraycopy(dcnS, 0, dcnOut[ts], 0, nZones)
                System.arraycopy(pcS, 0, pcOut[ts], 0, nPc)
                System.arraycopy(ioS, 0, ioOut[ts], 0, nZones)
                grRate[ts] = pfMli
            }
            lastDcn = dcnOut; lastPc = pcOut; lastIo = ioOut; lastGranule = grRate
            return dcnOut
        }
    }
}
