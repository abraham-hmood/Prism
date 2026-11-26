package com.prism.launcher.aether

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The basal ganglia as a spiking loop (Phase 6) -- AetherCortex's `core/basal_ganglia.py`, operation
 * for operation (AetherPhase6Test checks it against the Python fixture).
 *
 * Action channels (Gurney, Prescott & Redgrave 2001), each with spiking populations (Humphries,
 * Stewart & Gurney 2006): cortex -> D1 ("Go") and D2 ("NoGo") MSNs through plastic corticostriatal
 * synapses, -> FSIs (diffuse feed-forward inhibition), -> STN (the hyperdirect pathway); D1 -| GPi,
 * D2 -| GPe, GPe -| GPi and STN, GPe -| GPe; STN -> GPi and GPe diffusely. A channel is selected when
 * its GPi/SNr output falls. Tonic dopamine raises D1 MSNs' cortical gain and lowers D2's; phasic
 * dopamine converts each corticostriatal synapse's STDP eligibility -- Go from bursts, NoGo from dips,
 * a burst bounded by the dopamine there is to release and a dip masked by tonic D2 occupancy (Frank
 * 2005). Cells: AdEx (mV, ms, pF, nS, pA), current synapses.
 */
object AetherBasalGanglia {
    private val t = AetherTuning
    val POPULATIONS = listOf("d1", "d2", "fsi", "gpe", "stn", "gpi")

    /** C, gL, E_L, V_T, dT, a, tau_w, b, V_r, peak, t_ref. */
    val CELLS = mapOf(
        "d1" to floatArrayOf(100f, 5f, -80f, -50f, 2f, 0f, 100f, 50f, -60f, 20f, 2f),
        "d2" to floatArrayOf(100f, 5f, -80f, -50f, 2f, 0f, 100f, 50f, -60f, 20f, 2f),
        "fsi" to floatArrayOf(80f, 8f, -70f, -52f, 2f, 0f, 50f, 0f, -62f, 20f, 1f),
        "gpe" to floatArrayOf(100f, 5f, -60f, -50f, 2f, 0f, 50f, 15f, -58f, 20f, 2f),
        "stn" to floatArrayOf(60f, 6f, -60f, -50f, 2f, 2f, 100f, 30f, -55f, 20f, 2f),
        "gpi" to floatArrayOf(100f, 5f, -60f, -50f, 2f, 0f, 50f, 15f, -58f, 20f, 2f),
    )

    fun d(tau: Float): Float = exp(-AetherCells.dtMs() / tau.toDouble()).toFloat()

    fun bias(pop: String): Float = when (pop) {
        "d1", "d2" -> t.bgBiasMsn; "fsi" -> t.bgBiasFsi; "gpe" -> t.bgBiasGpe; "stn" -> t.bgBiasStn; else -> t.bgBiasGpi
    }

    /** A population's cells: membrane, adaptation, refractory countdown, excitatory and inhibitory current. */
    class Pop(val cell: FloatArray, n: Int) {
        val v = FloatArray(n) { cell[2] }; val w = FloatArray(n); val refr = FloatArray(n)
        val exc = FloatArray(n); val inh = FloatArray(n)
        fun reset() { v.fill(cell[2]); w.fill(0f); refr.fill(0f); exc.fill(0f); inh.fill(0f) }
    }

    /** One AdEx step of cell [k] under [current] (`adex_step`); returns its spike. */
    fun adexStep(cell: FloatArray, v: FloatArray, w: FloatArray, refr: FloatArray, k: Int, current: Float, bScale: Float = 1f): Float {
        val c = cell[0]; val gL = cell[1]; val eL = cell[2]; val vT = cell[3]; val dT = cell[4]
        val a = cell[5]; val tauW = cell[6]; val b = cell[7]; val vR = cell[8]; val peak = cell[9]; val tRef = cell[10]
        val dt = AetherCells.dtMs().toFloat()
        val v0 = v[k]
        val expo = gL * dT * exp(min((v0 - vT) / dT, 20f))
        val free = if (refr[k] <= 0f) 1f else 0f
        var vNew = v0 + free * dt / c * (-gL * (v0 - eL) + expo - w[k] + current)
        var wNew = w[k] + dt / tauW * (a * (v0 - eL) - w[k])
        val spike = if (vNew >= peak) 1f else 0f
        if (spike > 0f) vNew = vR
        wNew += b * bScale * spike
        refr[k] = if (spike > 0f) tRef else max(refr[k] - dt, 0f)
        v[k] = vNew; w[k] = wNew
        return spike
    }

    fun uniform(stream: DevStream, start: Long, count: Int): FloatArray = FloatArray(count) { stream.u16(start + it) / 65536f }

    fun unitSpread(stream: DevStream, start: Long, count: Int, heterogeneity: Float): FloatArray {
        val k = (heterogeneity.toDouble() * sqrt(3.0)).toFloat()
        val u = uniform(stream, start, count)
        return FloatArray(count) { 1f + k * (2f * u[it] - 1f) }
    }

    /** One loop over [channels] channels; [groups] gives each cortical line's channel (`Loop`). */
    class Loop(val name: String, val groups: IntArray, val channels: Int, val cells: Int = AetherTuning.bgCellsPerChannel, seed: Long = 0) {
        val nCtx = groups.size
        val n = channels * cells
        val cellChannel = IntArray(n) { it / cells }
        val lesions = HashSet<String>()
        var learning = false
        val spread: Map<String, FloatArray>
        val wD1: FloatArray
        val wD2: FloatArray
        val eligD1 = FloatArray(nCtx * n)
        val eligD2 = FloatArray(nCtx * n)
        val pops = POPULATIONS.associateWith { Pop(CELLS.getValue(it), n) }
        val preTrace = FloatArray(nCtx)
        val postD1 = FloatArray(n); val postD2 = FloatArray(n)
        private val groupSize = FloatArray(channels).also { s -> for (g in groups) s[g] += 1f }.map { max(it, 1f) }.toFloatArray()
        /** This pass's per-channel activity of each population [T][channels]. */
        var last: Map<String, Array<FloatArray>> = emptyMap()

        init {
            val rand = DevStream(seed, "basal_ganglia/$name")
            spread = POPULATIONS.withIndex().associate { (k, p) -> p to unitSpread(rand, k.toLong() * n, n, AetherTuning.bgHeterogeneity) }
            val sizeW = nCtx * n
            val offset = POPULATIONS.size.toLong() * n
            val u1 = uniform(rand, offset, sizeW); val u2 = uniform(rand, offset + sizeW, sizeW)
            wD1 = FloatArray(sizeW); wD2 = FloatArray(sizeW)
            for (i in 0 until nCtx) for (j in 0 until n) {
                val base = if (groups[i] == cellChannel[j]) 1f else AetherTuning.bgOffChannel
                val norm = 1f / max(groupSize[cellChannel[j]], 1f)
                wD1[i * n + j] = base * norm * (0.5f + u1[i * n + j])
                wD2[i * n + j] = base * norm * (0.5f + u2[i * n + j])
            }
        }

        fun reset() { for (p in pops.values) p.reset(); preTrace.fill(0f); postD1.fill(0f); postD2.fill(0f) }
        fun persisted(): List<FloatArray> = listOf(wD1, wD2)

        private fun channelMean(s: FloatArray): FloatArray {
            val out = FloatArray(channels)
            for (j in 0 until n) out[cellChannel[j]] += s[j]
            for (c in 0 until channels) out[c] = out[c] / cells
            return out
        }

        private fun mean(x: FloatArray): Float { var s = 0f; for (v in x) s += v; return s / x.size }

        /**
         * A pass (`run`): [ctx] [T][nCtx] cortical spikes; [hyper] the hyperdirect lines (default: ctx);
         * [daTonic]. Returns the GPi/SNr activity per channel [T][channels].
         */
        fun run(ctx: Array<FloatArray>, daTonic: Float = AetherTuning.bgDaRef, hyper: Array<FloatArray>? = null): Array<FloatArray> {
            val steps = ctx.size
            val g1 = max(1f + t.bgD1Gain * (daTonic - t.bgDaRef), 0f)
            val g2 = max(1f - t.bgD2Gain * (daTonic - t.bgDaRef), 0f)
            val stnOut = if ("stn" in lesions) 0f else 1f
            val tonic = POPULATIONS.associateWith { p -> val b = bias(p); val sp = spread.getValue(p); FloatArray(n) { b * sp[it] } }
            val dExc = d(t.bgTauExcMs); val dInh = d(t.bgTauInhMs); val dPre = d(t.bgStdpTauMs); val dPost = d(t.bgStdpTauMs)
            val dE = d(t.eligibilityTauMs)
            val e1 = if (learning) FloatArray(nCtx * n) else null
            val e2 = if (learning) FloatArray(nCtx * n) else null
            val rec = POPULATIONS.associateWith { Array(steps) { FloatArray(channels) } }
            val ext = HashMap<String, FloatArray>()
            val spikes = POPULATIONS.associateWith { FloatArray(n) }
            for (ts in 0 until steps) {
                val x = ctx[ts]; val hy = hyper?.get(ts) ?: x
                val hx = FloatArray(channels)
                for (i in 0 until nCtx) hx[groups[i]] += hy[i]
                for (c in 0 until channels) hx[c] = hx[c] / groupSize[c]
                val c1 = FloatArray(n); val c2 = FloatArray(n)
                for (i in 0 until nCtx) {
                    val xi = x[i]
                    if (xi == 0f) continue
                    val base = i * n
                    for (j in 0 until n) { c1[j] += xi * wD1[base + j]; c2[j] += xi * wD2[base + j] }
                }
                val xm = mean(x)
                ext["d1"] = FloatArray(n) { t.bgCtxMsn * (g1 * c1[it]) }
                ext["d2"] = FloatArray(n) { t.bgCtxMsn * (g2 * c2[it]) }
                ext["fsi"] = FloatArray(n) { t.bgCtxFsi * xm }
                ext["stn"] = FloatArray(n) { t.bgCtxStn * hx[cellChannel[it]] }
                for (p in POPULATIONS) {
                    val pop = pops.getValue(p); val e = ext[p]; val tn = tonic.getValue(p); val s = spikes.getValue(p)
                    for (k in 0 until n) {
                        pop.exc[k] = pop.exc[k] * dExc + (e?.get(k) ?: 0f)
                        s[k] = adexStep(pop.cell, pop.v, pop.w, pop.refr, k, tn[k] + pop.exc[k] - pop.inh[k])
                    }
                }
                val ch = POPULATIONS.associateWith { channelMean(spikes.getValue(it)) }
                val stnDiffuse = stnOut * mean(ch.getValue("stn"))
                val fsiDiffuse = mean(ch.getValue("fsi"))
                val gpeDiffuse = mean(ch.getValue("gpe"))
                val chD1 = ch.getValue("d1"); val chD2 = ch.getValue("d2"); val chGpe = ch.getValue("gpe")
                for (k in 0 until n) {
                    val c = cellChannel[k]
                    val inhIn = mapOf(
                        "d1" to t.bgFsiMsn * fsiDiffuse + t.bgMsnMsn * chD1[c],
                        "d2" to t.bgFsiMsn * fsiDiffuse + t.bgMsnMsn * chD2[c],
                        "fsi" to 0f,
                        "gpe" to t.bgD2Gpe * chD2[c] + t.bgGpeGpe * gpeDiffuse,
                        "stn" to t.bgGpeStn * chGpe[c],
                        "gpi" to t.bgD1Gpi * chD1[c] + t.bgGpeGpi * chGpe[c])
                    for (p in POPULATIONS) {
                        val pop = pops.getValue(p)
                        pop.inh[k] = pop.inh[k] * dInh + inhIn.getValue(p)
                    }
                    pops.getValue("gpe").exc[k] += t.bgStnGpe * stnDiffuse
                    pops.getValue("gpi").exc[k] += t.bgStnGpi * stnDiffuse
                }
                if (e1 != null && e2 != null) {
                    val s1 = spikes.getValue("d1"); val s2 = spikes.getValue("d2")
                    for (i in 0 until nCtx) preTrace[i] = preTrace[i] * dPre + x[i]
                    for (j in 0 until n) { postD1[j] = postD1[j] * dPost + s1[j]; postD2[j] = postD2[j] * dPost + s2[j] }
                    for (i in 0 until nCtx) {
                        val pr = preTrace[i]; val xi = x[i]; val base = i * n
                        for (j in 0 until n) {
                            e1[base + j] = e1[base + j] * dE + (pr * s1[j] - t.bgStdpLtd * xi * postD1[j])
                            e2[base + j] = e2[base + j] * dE + (pr * s2[j] - t.bgStdpLtd * xi * postD2[j])
                        }
                    }
                }
                for (p in POPULATIONS) System.arraycopy(ch.getValue(p), 0, rec.getValue(p)[ts], 0, channels)
            }
            if (e1 != null && e2 != null) {
                val decayAll = Math.pow(dE.toDouble(), steps.toDouble()).toFloat()
                for (k in eligD1.indices) { eligD1[k] = eligD1[k] * decayAll + e1[k]; eligD2[k] = eligD2[k] * decayAll + e2[k] }
            }
            last = rec
            return rec.getValue("gpi")
        }

        /** Phasic dopamine converts the eligibility (`apply`): Go from bursts, NoGo from dips. */
        fun apply(rpe: Float, daTonic: Float, rate: Float = AetherTuning.bgLearningRate) {
            val (burst, dip) = dopamineSignals(rpe, daTonic)
            for (k in wD1.indices) {
                wD1[k] = min(max(wD1[k] + rate * (burst - dip) * eligD1[k], 0f), t.bgWMax)
                wD2[k] = min(max(wD2[k] + rate * (dip - burst) * eligD2[k], 0f), t.bgWMax)
            }
        }

        fun advance(elapsedMs: Double) {
            val fade = exp(-elapsedMs / t.eligibilityTauMs).toFloat()
            for (k in eligD1.indices) { eligD1[k] *= fade; eligD2[k] *= fade }
        }
    }

    /** (burst, dip) from a prediction error under tonic dopamine (`dopamine_signals`). */
    fun dopamineSignals(rpe: Float, daTonic: Float): Pair<Float, Float> {
        val capacity = min(daTonic / t.bgDaRef, t.bgBurstCeiling)
        val occupancy = daTonic / (daTonic + t.bgD2Kd)
        val ref = t.bgDaRef / (t.bgDaRef + t.bgD2Kd)
        val free = max(1f - (occupancy - ref) / (1f - ref), 0f)
        return Pair(capacity * max(rpe, 0f), min(free, 1f) * max(-rpe, 0f))
    }
}
