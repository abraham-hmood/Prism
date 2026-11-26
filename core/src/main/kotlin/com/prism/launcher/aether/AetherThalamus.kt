package com.prism.launcher.aether

import kotlin.math.exp
import kotlin.math.max

/**
 * The thalamus as populations (Phase 6) -- AetherCortex's `core/thalamus.py`, operation for operation
 * (AetherPhase6Test checks it against the Python fixture).
 *
 * Relay (TC) and reticular (TRN) cells are integrate-and-fire-or-burst neurons (Smith, Cox, Sherman &
 * Rinzel 2000): a leaky membrane with the low-threshold T-type calcium current, whose inactivation is
 * removed below V_h -- so a hyperpolarised relay answers with a calcium spike and a burst, a
 * depolarised one tonically. TC cells carry I_h, up-regulated by burst calcium (spindles wax and
 * wane). Synapses: driver -> TC (AMPA), TC -> TRN, TRN -> TC (GABA-A, and GABA-B's cooperative
 * activation, which only bursts recruit), TRN -> TRN, layer 6 -> both (the corticothalamic modulator),
 * GPi/SNr -> TC per basal-ganglia channel, external (prefrontal) -> TRN. Acetylcholine and
 * noradrenaline depolarise relays; acetylcholine hyperpolarises reticular cells. Topography: each
 * relay and reticular cell belongs to a sector; TC <-> TRN within a sector and half its neighbours'.
 * Units: mV, ms, uF/cm^2, mS/cm^2, uA/cm^2.
 */
object AetherThalamus {
    private val t = AetherTuning

    class IFB(val c: Float, val gL: Float, val eL: Float, val gT: Float, val eT: Float, val vH: Float,
              val vTheta: Float, val vReset: Float, val tauHMinus: Float, val tauHPlus: Float,
              val gH: Float = 0f, val eH: Float = -40f, val vRHalf: Float = -75f, val kR: Float = 5.5f,
              val tauR: Float = 1000f, val caGain: Float = 0f, val tauCa: Float = 3000f, val caEntry: Float = 0f)

    fun tcParams() = IFB(t.tcC, t.tcGL, t.tcEL, t.tcGT, t.tcET, t.tcVH, t.tcVTheta, t.tcVReset, t.tcTauHMinus,
        t.tcTauHPlus, t.tcGH, t.tcEH, t.tcVRHalf, t.tcKR, t.tcTauR, t.tcCaGain, t.tcTauCa, t.tcCaEntry)

    fun trnParams() = IFB(t.trnC, t.trnGL, t.trnEL, t.trnGT, t.trnET, t.trnVH, t.trnVTheta, t.trnVReset,
        t.trnTauHMinus, t.trnTauHPlus)

    private fun dt(): Double = AetherCells.dtMs()
    fun d(tau: Float): Float = exp(-dt() / tau.toDouble()).toFloat()

    /** Destexhe & Sejnowski (1995)'s cooperative GABA-B activation. */
    fun gabaB(s: Float): Float { val s4 = s * s * s * s; return s4 / (s4 + t.thalGabaBKd) }

    /** One IFB step for cell [k] of the arrays (`ifb_step`); [r]/[ca] null for a cell without I_h.
     * [iSyn] is outward-positive synaptic current, [iExt] inward-positive. Returns spike, burst in [out]. */
    fun step(p: IFB, v: FloatArray, h: FloatArray, r: FloatArray?, ca: FloatArray?, k: Int, iSyn: Float, iExt: Float, out: FloatArray) {
        val dtf = dt().toFloat()
        val v0 = v[k]
        val active = if (v0 >= p.vH) 1f else 0f
        val iT = p.gT * active * h[k] * (v0 - p.eT)
        val iL = p.gL * (v0 - p.eL)
        var iH = 0f
        if (p.gH > 0f && r != null && ca != null) {
            val rInf = 1f / (1f + exp((v0 - p.vRHalf) / p.kR))
            iH = p.gH * (1f + p.caGain * ca[k]) * r[k] * (v0 - p.eH)
            r[k] = rInf + (r[k] - rInf) * d(p.tauR)
            ca[k] = ca[k] * d(p.tauCa) + p.caEntry * dtf * max(-iT, 0f)
        }
        var vNew = v0 + dtf / p.c * (-iL - iT - iH - iSyn + iExt)
        h[k] = if (v0 >= p.vH) h[k] * d(p.tauHMinus) else 1f - (1f - h[k]) * d(p.tauHPlus)
        val spike = if (vNew >= p.vTheta) 1f else 0f
        val burst = spike * active * (if (h[k] > t.thalBurstH) 1f else 0f)
        if (spike > 0f) vNew = p.vReset
        v[k] = vNew
        out[0] = spike; out[1] = burst
    }

    /** (TC, TRN) currents from acetylcholine and synaptic noradrenaline (`neuromodulatory_currents`). */
    fun neuromodulatoryCurrents(ach: Float, ne: Float): Pair<Float, Float> =
        Pair(t.thalNmOffset + t.thalAchTc * ach + t.thalNeTc * ne, t.thalNeTrn * ne - t.thalAchTrn * ach)

    /** [imageBlocks] for the port's channel-major frames ([c][h][w]): the same sector for each pixel. */
    fun imageBlocksChannelMajor(h: Int, w: Int, c: Int, block: Int): IntArray {
        val across = (w + block - 1) / block
        return IntArray(h * w * c) { k -> val p = k % (h * w); val y = p / w; val x = p % w; (y / block) * across + x / block }
    }

    fun bands(n: Int, width: Int): IntArray = IntArray(n) { it / max(1, width) }

    /** Sectors of block x block pixels of an h x w x c channels-last image (`image_blocks`). */
    fun imageBlocks(h: Int, w: Int, c: Int, block: Int): IntArray {
        val across = (w + block - 1) / block
        return IntArray(h * w * c) { k -> val p = k / c; val y = p / w; val x = p % w; (y / block) * across + x / block }
    }

    class Nucleus(val name: String, val tcSector: IntArray, val trnPerSector: Int = 1, val driverWeight: Float = AetherTuning.thalDriverWeight) {
        val nTc = tcSector.size
        val nSectors = (tcSector.maxOrNull() ?: 0) + 1
        val nTrn = nSectors * trnPerSector
        val trnSector = IntArray(nTrn) { it / trnPerSector }
        val counts = FloatArray(nSectors).also { c -> for (s in tcSector) c[s] += 1f }
        val tc = tcParams()
        val trn = trnParams()
        val tcV = FloatArray(nTc); val tcH = FloatArray(nTc); val tcR = FloatArray(nTc); val tcCa = FloatArray(nTc)
        val gDrv = FloatArray(nTc); val gGa = FloatArray(nTc); val sRise = FloatArray(nTc); val sDecay = FloatArray(nTc); val gBg = FloatArray(nTc)
        val trnV = FloatArray(nTrn); val trnH = FloatArray(nTrn); val gTc = FloatArray(nTrn); val gRr = FloatArray(nTrn)
        /**
         * Whether a pass keeps every cell's spikes and burst spikes ([lastSpikes], [lastBursts], [lastTrn]).
         * Off by default: the LGN alone has a relay per retinal line, and a brain needs only the output.
         */
        var record = false
        var lastSpikes: Array<FloatArray> = emptyArray()
        var lastBursts: Array<FloatArray> = emptyArray()
        var lastTrn: Array<FloatArray> = emptyArray()
        /** Always kept: mean TC voltage, TC rate (fraction firing) and burst spikes, per step. */
        var lastV = FloatArray(0)
        var lastRate = FloatArray(0)
        var lastBurstCount = FloatArray(0)

        init { reset() }

        /** At rest (`reset`): each membrane at its steady state under the neuromodulatory currents (the
         * leak reversal without them), its T channel inactivated above V_h -- an awake thalamus starts tonic. */
        fun reset(nmTc: Float? = null, nmTrn: Float? = null) {
            val vTc = minOf(t.tcEL + (nmTc?.let { it / t.tcGL } ?: 0f), t.tcVTheta - 1f)
            val vTrn = minOf(t.trnEL + (nmTrn?.let { it / t.trnGL } ?: 0f), t.trnVTheta - 1f)
            tcV.fill(vTc); tcH.fill(if (vTc >= t.tcVH) 0f else 1f); tcR.fill(0f); tcCa.fill(0f)
            gDrv.fill(0f); gGa.fill(0f); sRise.fill(0f); sDecay.fill(0f); gBg.fill(0f)
            trnV.fill(vTrn); trnH.fill(if (vTrn >= t.trnVH) 0f else 1f); gTc.fill(0f); gRr.fill(0f)
        }

        private fun neighbours(per: FloatArray): FloatArray {
            if (nSectors < 3) return per
            val n = per.size
            return FloatArray(n) { i -> (per[i] + 0.5f * (per[(i - 1 + n) % n] + per[(i + 1) % n])) / 2f }
        }

        /** Each reticular cell's TC input (`_pool_tc`). */
        fun poolTc(x: FloatArray): FloatArray {
            val per = FloatArray(nSectors)
            for (i in 0 until nTc) per[tcSector[i]] += x[i]
            for (s in 0 until nSectors) per[s] = per[s] / counts[s]
            val spread = neighbours(per)
            return FloatArray(nTrn) { spread[trnSector[it]] }
        }

        /** Per sector, the reticular activity (spread over neighbours). */
        fun poolTrnSectors(x: FloatArray): FloatArray {
            val per = FloatArray(nSectors)
            for (j in 0 until nTrn) per[trnSector[j]] += x[j]
            for (s in 0 until nSectors) per[s] = per[s] / trnPerSector.toFloat()
            return neighbours(per)
        }

        /**
         * A pass (`run`): [driver] [T][nTc]; [l6] [nSectors] layer-6 rates (Hz); [trnDrive] [nSectors];
         * [bg] [T][nSectors] GPi/SNr activity; [nmTc], [nmTrn] neuromodulatory currents. Returns TC spikes,
         * written into [into] when given (each [T] frame at least [nTc] wide).
         */
        fun run(driver: Array<FloatArray>, l6: FloatArray? = null, trnDrive: FloatArray? = null, bg: Array<FloatArray>? = null,
                nmTc: Float = 0f, nmTrn: Float = 0f, into: Array<FloatArray>? = null): Array<FloatArray> {
            val steps = driver.size
            val gL6Tc = FloatArray(nTc) { if (l6 == null) 0f else t.thalL6Tc * l6[tcSector[it]] }
            val gL6Trn = FloatArray(nTrn) { if (l6 == null) 0f else t.thalL6Trn * l6[trnSector[it]] }
            val gExtTrn = FloatArray(nTrn) { if (trnDrive == null) 0f else trnDrive[trnSector[it]] }
            val dAmpa = d(t.thalAmpaTauMs); val dGa = d(t.thalGabaATauMs)
            val dRise = d(t.thalGabaBRiseMs); val dDecay = d(t.thalGabaBDecayMs)
            val spikes = into ?: Array(steps) { FloatArray(nTc) }
            val scratchBurst = FloatArray(nTc); val scratchTrn = FloatArray(nTrn)
            val bursts = if (record) Array(steps) { FloatArray(nTc) } else null
            val trnSp = if (record) Array(steps) { FloatArray(nTrn) } else null
            val vMean = FloatArray(steps); val rate = FloatArray(steps); val burstCount = FloatArray(steps)
            val res = FloatArray(2)
            for (ts in 0 until steps) {
                val x = driver[ts]
                val spk = spikes[ts]; val bur = bursts?.get(ts) ?: scratchBurst; val rspk = trnSp?.get(ts) ?: scratchTrn
                for (i in 0 until nTc) {
                    gDrv[i] = gDrv[i] * dAmpa + driverWeight * x[i]
                    if (bg != null) gBg[i] = gBg[i] * dGa + t.thalBgWeight * bg[ts][tcSector[i]]
                    val gb = t.thalGabaBG * gabaB(max(sDecay[i] - sRise[i], 0f))
                    val v = tcV[i]
                    val iTc = gDrv[i] * (v - t.thalEAmpa) + gL6Tc[i] * (v - t.thalEAmpa) +
                        gGa[i] * (v - t.tcEGabaA) + gb * (v - t.tcEGabaB) + gBg[i] * (v - t.tcEGabaA)
                    step(tc, tcV, tcH, tcR, tcCa, i, iTc, nmTc, res)
                    spk[i] = res[0]; bur[i] = res[1]
                }
                for (j in 0 until nTrn) {
                    val v = trnV[j]
                    val iRn = gTc[j] * (v - t.thalEAmpa) + (gL6Trn[j] + gExtTrn[j]) * (v - t.thalEAmpa) + gRr[j] * (v - t.trnEGabaA)
                    step(trn, trnV, trnH, null, null, j, iRn, nmTrn, res)
                    rspk[j] = res[0]
                }
                val toTrn = poolTc(spk)
                for (j in 0 until nTrn) gTc[j] = gTc[j] * dAmpa + t.thalTcTrn * toTrn[j]
                val trnPer = poolTrnSectors(rspk)
                for (i in 0 until nTc) {
                    val tt = trnPer[tcSector[i]]
                    gGa[i] = gGa[i] * dGa + t.thalTrnTcA * tt
                    sRise[i] = sRise[i] * dRise + tt
                    sDecay[i] = sDecay[i] * dDecay + tt
                }
                for (j in 0 until nTrn) gRr[j] = gRr[j] * dGa + t.thalTrnTrn * trnPer[trnSector[j]]
                var sv = 0f; var sr = 0f; var sb = 0f
                for (i in 0 until nTc) { sv += tcV[i]; sr += spk[i]; sb += bur[i] }
                vMean[ts] = sv / nTc; rate[ts] = sr / nTc; burstCount[ts] = sb
            }
            lastSpikes = if (record) spikes else emptyArray()
            lastBursts = bursts ?: emptyArray()
            lastTrn = trnSp ?: emptyArray()
            lastV = vMean; lastRate = rate; lastBurstCount = burstCount
            return spikes
        }
    }

    /**
     * The partner area's layer-6 rates (Hz) onto [nSectors] sectors (`layer6_rates`): L6 cell i projects
     * to sector i * nSectors / nL6; sectors no cell maps to take the area's mean. [rate] is each cell's
     * spike probability per step. Null when the area has no L6 cells.
     */
    fun layer6Rates(rate: FloatArray, eLamina: IntArray, nSectors: Int): FloatArray? {
        val idx = eLamina.indices.filter { eLamina[it] == AetherMicrocircuit.L6 }
        if (idx.isEmpty()) return null
        val hz = 1000f / AetherCells.dtMs().toFloat()
        val r = FloatArray(idx.size) { rate[idx[it]] * hz }
        val sum = FloatArray(nSectors); val n = IntArray(nSectors)
        for (k in idx.indices) { val s = (k * nSectors) / idx.size; sum[s] += r[k]; n[s]++ }
        var mean = 0f
        for (x in r) mean += x
        mean /= r.size
        return FloatArray(nSectors) { if (n[it] > 0) sum[it] / n[it] else mean }
    }
}
