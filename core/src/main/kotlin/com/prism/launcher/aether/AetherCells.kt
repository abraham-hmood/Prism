package com.prism.launcher.aether

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Real time, real synapses (AETHERCORTEX_MODELING.md, Phase 2) -- AetherCortex's `core/cells.py`.
 *
 * The adaptive exponential integrate-and-fire neuron (Brette & Gerstner 2005) driven by
 * conductance synapses with their own kinetics -- AMPA, NMDA with its Mg2+ block and per-presynaptic
 * saturation (Wang 1999), GABA-A and GABA-B -- behind per-connection axonal delays.
 *
 * UNITS. Each layer keeps its own voltage scale: rest is 0, the spike threshold is the layer's
 * homeostatic threshold theta, and every voltage-like parameter is a multiple of theta. With the
 * reference cell (rest -70 mV, threshold -50 mV) one theta is 20 mV, which is how the Mg2+ block is
 * evaluated in millivolts. TIME: one step is [AetherTuning.simDtMs] milliseconds.
 *
 * Arithmetic follows the Python's float32 order operation for operation, so the two ports' traces
 * agree to rounding (AetherPhase2Test checks them against the Python fixture).
 */
object AetherCells {
    const val E_AMPA = 3.5f
    const val E_GABA_A = -0.25f
    const val E_GABA_B = -1.0f
    const val V_MID = 0.5f
    const val THETA_MV = 20.0f
    const val REST_MV = -70.0f

    /** tau_m, delta, a, tau_w, b, v_reset, v_peak, t_ref -- see the Python table for the Allen fit. */
    class CellType(val tauM: Float, val delta: Float, val a: Float, val tauW: Float, val b: Float,
                   val vReset: Float, val vPeak: Float, val tRef: Float)

    val TYPES: Map<String, CellType> = linkedMapOf(
        "RS" to CellType(20.0f, 0.10f, 0.10f, 200.0f, 0.12f, 0.60f, 1.50f, 2.0f),
        "IB" to CellType(16.0f, 0.20f, 0.10f, 150.0f, 0.50f, 1.00f, 1.50f, 2.0f),
        "FS" to CellType(10.0f, 0.10f, 0.0f, 30.0f, 0.0f, 0.60f, 1.50f, 1.0f),
        "LTS" to CellType(20.0f, 0.15f, 0.30f, 200.0f, 0.05f, 0.60f, 1.50f, 2.0f),
        // VIP (Phase 3): bipolar, high input resistance, irregular and adapting (Pronneke et al. 2015).
        "VIP" to CellType(15.0f, 0.20f, 0.10f, 150.0f, 0.10f, 0.60f, 1.50f, 2.0f),
        "CB" to CellType(100.0f, 0.10f, 0.0f, 30.0f, 0.0f, 0.60f, 1.50f, 1.0f),
    )

    fun dtMs(): Double = AetherTuning.simDtMs.toDouble()
    fun decay(tauMs: Float): Double = exp(-dtMs() / tauMs.toDouble())
    fun charge(tauMs: Float): Double = dtMs() / (1.0 - decay(tauMs))

    /** Membrane steps per 10 ms sensory/motor frame (`C.SUBSTEPS` for an AdEx brain). */
    fun substeps(): Int {
        val k = AetherTuning.speechHopMs.toDouble() / dtMs()
        require(k >= 1.0 && kotlin.math.abs(k - k.roundToInt()) < 1e-6) {
            "simDtMs=${AetherTuning.simDtMs} must divide the ${AetherTuning.speechHopMs} ms frame"
        }
        return k.roundToInt()
    }

    /** Per-frame firing targets are rescaled to the membrane step by this. */
    fun ratePerStepScale(): Float = (dtMs() / AetherTuning.speechHopMs.toDouble()).toFloat()

    /** Jahr & Stevens (1990): the unblocked fraction of NMDA conductance at [v] (theta units). */
    fun mgBlock(v: Float): Float {
        val vMv = REST_MV + THETA_MV * v
        return 1.0f / (1.0f + (AetherTuning.nmdaMgMm.toDouble() / 3.57).toFloat() * exp(-0.062f * vMv))
    }

    fun mgBlockAt(v: Double): Double {
        val vMv = REST_MV.toDouble() + THETA_MV.toDouble() * v
        return 1.0 / (1.0 + (AetherTuning.nmdaMgMm.toDouble() / 3.57) * exp(-0.062 * vMv))
    }

    /** Sum over steps of a presynaptic cell's NMDA occupancy after one isolated spike (linear regime). */
    fun nmdaTraceTotal(): Double = AetherTuning.nmdaSaturationPerMs.toDouble() * dtMs() /
        ((1.0 - decay(AetherTuning.nmdaTauRiseMs)) * (1.0 - decay(AetherTuning.nmdaTauDecayMs)))

    /**
     * NMDA gating per presynaptic cell (Wang 1999): a 2 ms rise variable [x] driven by its spikes and
     * the occupancy [s] it opens, which decays slowly and saturates at 1. In place, over [n] cells.
     */
    fun nmdaTrace(x: FloatArray, s: FloatArray, spikes: FloatArray, n: Int = x.size) {
        val dr = decay(AetherTuning.nmdaTauRiseMs).toFloat()
        val dd = decay(AetherTuning.nmdaTauDecayMs).toFloat()
        val alphaDt = (AetherTuning.nmdaSaturationPerMs.toDouble() * dtMs()).toFloat()
        for (i in 0 until n) {
            val xi = x[i] * dr + spikes[i]
            x[i] = xi
            s[i] = (s[i] * dd + alphaDt * xi * (1.0f - s[i])).coerceIn(0f, 1f)
        }
    }

    /** One layer's AdEx membranes and conductances (`CellModel`), batch-free. */
    class CellModel(val n: Int, typeNames: List<String>, dendrite: FloatArray? = null) {
        val types: List<String> = typeNames
        private val p = typeNames.map { TYPES.getValue(it) }
        val tauM = FloatArray(n) { p[it].tauM }
        val delta = FloatArray(n) { p[it].delta }
        val a = FloatArray(n) { p[it].a }
        val tauW = FloatArray(n) { p[it].tauW }
        val b = FloatArray(n) { p[it].b }
        val vReset = FloatArray(n) { p[it].vReset }
        val vPeak = FloatArray(n) { p[it].vPeak }
        val tRef = FloatArray(n) { p[it].tRef }

        val v = FloatArray(n); val w = FloatArray(n); val refractory = FloatArray(n)
        val gAmpa = FloatArray(n); val gNmdaRise = FloatArray(n); val gNmdaDecay = FloatArray(n)
        val gGabaA = FloatArray(n); val gGabaBRise = FloatArray(n); val gGabaBDecay = FloatArray(n)
        /** Phase 3: the slow dendritic GABA-A of SST synapses (GABA_A_DEND_TAU_MS). */
        val gGabaADend = FloatArray(n)

        /**
         * Phase 4: an apical dendrite on the cells [dendrite] marks (1 = two-compartment pyramid;
         * Naud & Sprekeler 2018, as Payeur et al. 2021 use it): its membrane [vD], adaptation [wD],
         * the back-propagating spike still arriving [bap], and each cell's burst bookkeeping (the ISI
         * window still open since its last spike, and whether it is inside a burst).
         */
        val dendrite: FloatArray? = dendrite?.copyOf()
        val vD = FloatArray(n); val wD = FloatArray(n); val bap = FloatArray(n)
        val window = FloatArray(n); val inBurst = FloatArray(n)
        /** Set by each step: spikes that start an event (after a quiet ISI), and a burst's second spike. */
        val events = FloatArray(n)
        val bursts = FloatArray(n)
        /** The calcium plateau f(v_d) after each step's dendritic update (what drives the soma). */
        val plateau = FloatArray(n)

        /** Pharmacology: the fraction of NMDA conductance an antagonist leaves (AP5, ketamine). */
        var nmdaScale = 1.0f

        /** Muscarinic modulation: the fraction of the adaptation currents (subthreshold a, the AHP b)
         * acetylcholine leaves (Madison & Nicoll 1984; McCormick & Prince 1986). */
        var adaptationScale = 1.0f

        fun state(): List<FloatArray> = listOf(v, w, refractory, gAmpa, gNmdaRise, gNmdaDecay, gGabaA, gGabaBRise, gGabaBDecay, gGabaADend) +
            (if (dendrite != null) listOf(vD, wD, bap, window, inBurst) else emptyList())
        fun reset() { for (s in state()) s.fill(0f) }

        /** Conductance per unit of presynaptic occupancy x weight (`nmda_gain`). */
        fun nmdaGain(j: Int, theta: Float): Float {
            val driveE = (E_AMPA - V_MID) * theta
            return ((1.0 - AetherTuning.ampaFraction).toFloat() * tauM[j]) /
                (((dtMs().toFloat() * driveE) * mgBlockAt(V_MID.toDouble()).toFloat()) * nmdaTraceTotal().toFloat())
        }

        // Scratch, reused across steps.
        val peak = FloatArray(n)
        private val vPre = FloatArray(n)

        /**
         * One step (`CellModel.step`). [eAnon]/[inh] excitatory (anonymous, linear NMDA) and inhibitory
         * drive, [direct] non-synaptic current; [eTraced]/[nmdaTraced] excitation from identified
         * presynaptic cells (AMPA share) and its saturating NMDA (occupancy @ weights). [peakGate] may
         * raise the spike criterion (k-WTA) given the membrane and the peak array. [iFast] is inhibition
         * carried by GABA-A alone (Phase 3: PV and VIP synapses); [iDend] is SST's dendritic inhibition,
         * its GABA-A share on the slow dendritic channel and the rest GABA-B. Phase 4, on cells with an
         * apical dendrite: [apical] drives the tuft (per step, as [direct] the soma), SST's dendritic
         * channels inhibit the tuft instead of the soma, and the tuft's calcium plateau drives the soma
         * ([dendriteStep]). Writes [spikes], [margin] (v - theta before the reset), [events], [bursts].
         */
        fun step(eAnon: FloatArray?, inh: FloatArray?, direct: FloatArray, theta: Float,
                 eTraced: FloatArray?, nmdaTraced: FloatArray?, spikes: FloatArray, margin: FloatArray,
                 peakGate: ((FloatArray, FloatArray) -> Unit)? = null, iFast: FloatArray? = null,
                 iDend: FloatArray? = null, apical: FloatArray? = null) {
            val dt = dtMs().toFloat()
            val f = AetherTuning.ampaFraction
            val fi = AetherTuning.gabaAFraction
            val chA = charge(AetherTuning.ampaTauMs).toFloat()
            val chN = (charge(AetherTuning.nmdaTauDecayMs) - charge(AetherTuning.nmdaTauRiseMs)).toFloat()
            val chGa = charge(AetherTuning.gabaATauMs).toFloat()
            val chGb = (charge(AetherTuning.gabaBTauDecayMs) - charge(AetherTuning.gabaBTauRiseMs)).toFloat()
            val bMid = mgBlockAt(V_MID.toDouble()).toFloat()
            val dA = decay(AetherTuning.ampaTauMs).toFloat()
            val dNr = decay(AetherTuning.nmdaTauRiseMs).toFloat()
            val dNd = decay(AetherTuning.nmdaTauDecayMs).toFloat()
            val dGa = decay(AetherTuning.gabaATauMs).toFloat()
            val dBr = decay(AetherTuning.gabaBTauRiseMs).toFloat()
            val dBd = decay(AetherTuning.gabaBTauDecayMs).toFloat()
            val chGd = charge(AetherTuning.gabaADendTauMs).toFloat()
            val dGd = decay(AetherTuning.gabaADendTauMs).toFloat()
            val driveE = (E_AMPA - V_MID) * theta
            val driveA = (V_MID - E_GABA_A) * theta
            val driveB = (V_MID - E_GABA_B) * theta
            val eRev = E_AMPA * theta; val aRev = E_GABA_A * theta; val bRev = E_GABA_B * theta
            val oneMinusF = (1.0 - f).toFloat()
            val oneMinusFi = (1.0 - fi).toFloat()
            for (j in 0 until n) {
                val e = eAnon?.get(j) ?: 0f
                val i = inh?.get(j) ?: 0f
                var incA = ((f * e) * tauM[j]) / (chA * driveE)
                val incN = ((oneMinusF * e) * tauM[j]) / ((chN * driveE) * bMid)
                var incGa = ((fi * i) * tauM[j]) / (chGa * driveA)
                if (iFast != null) incGa += (iFast[j] * tauM[j]) / (chGa * driveA)
                var incGb = ((oneMinusFi * i) * tauM[j]) / (chGb * driveB)
                var incGd = 0f
                if (iDend != null) {
                    incGd = ((fi * iDend[j]) * tauM[j]) / (chGd * driveA)
                    incGb += ((oneMinusFi * iDend[j]) * tauM[j]) / (chGb * driveB)
                }
                if (eTraced != null) incA += ((f * eTraced[j]) * tauM[j]) / (chA * driveE)
                val ga = gAmpa[j] * dA + incA
                val gnr = gNmdaRise[j] * dNr + incN
                val gnd = gNmdaDecay[j] * dNd + incN
                val gaa = gGabaA[j] * dGa + incGa
                val gbr = gGabaBRise[j] * dBr + incGb
                val gbd = gGabaBDecay[j] * dBd + incGb
                val gad = gGabaADend[j] * dGd + incGd
                gAmpa[j] = ga; gNmdaRise[j] = gnr; gNmdaDecay[j] = gnd
                gGabaA[j] = gaa; gGabaBRise[j] = gbr; gGabaBDecay[j] = gbd; gGabaADend[j] = gad
                val gA = gaa + gad                                      // both GABA-A: one reversal
                var gN = maxOf(gnd - gnr, 0f)
                if (nmdaTraced != null) gN += nmdaTraced[j] * nmdaGain(j, theta)
                gN *= nmdaScale
                var gB = maxOf(gbd - gbr, 0f)
                var drive = direct[j]
                var gAs = gA
                val dm = dendrite?.get(j)
                if (dm != null) {
                    // A two-compartment cell's SST inhibition lands on its tuft (Murayama et al. 2009).
                    val somatic = 1f - dm
                    val f = dendriteStep(j, gad * dm, gB * dm, apical?.get(j), theta, dm)
                    gAs = gaa + gad * somatic
                    gB *= somatic
                    drive += (((dt / tauM[j]) * AetherTuning.dendGS) * theta) * f * dm
                }

                var vj = v[j]
                val vRel = vj / theta
                val gNe = gN * mgBlock(vRel)
                val dl = delta[j] * theta
                val spikeTerm = dl * exp(minOf((vj - theta) / dl, 20f))
                // Exponential Euler: exact relaxation toward the conductance-weighted reversal, with
                // the Mg2+ block and spike term frozen over the step (stable at any conductance).
                val gTotal = 1.0f + ga + gNe + gAs + gB
                val vInf = (ga * eRev + gNe * eRev + gAs * aRev + gB * bRev + spikeTerm - w[j]) / gTotal
                val relax = exp(-(dt / tauM[j]) * gTotal)
                vj = vInf + (vj - vInf) * relax + drive
                w[j] = w[j] + (dt / tauW[j]) * (a[j] * adaptationScale * vj - w[j])
                val resting = refractory[j] > 0f
                restingAtStep[j] = resting
                if (resting) vj = vReset[j] * theta
                refractory[j] = maxOf(refractory[j] - dt, 0f)
                vj = vj.coerceIn(bRev, vPeak[j] * theta + dl)
                vPre[j] = vj
                peak[j] = vPeak[j] * theta
            }
            peakGate?.invoke(vPre, peak)
            for (j in 0 until n) {
                val vj = vPre[j]
                margin[j] = vj - theta
                // A cell in its absolute refractory period cannot fire, whatever its membrane says.
                val s = if (restingAtStep[j]) 0f else SurrogateSpike.forward(vj, peak[j])
                spikes[j] = s
                v[j] = if (s > 0f) vReset[j] * theta else vj
                w[j] = w[j] + s * b[j] * adaptationScale * theta
                refractory[j] = refractory[j] + s * tRef[j]
                if (dendrite != null) afterSpike(j, s, dt) else { events[j] = s; bursts[j] = 0f }
            }
        }

        private fun sigmoid(x: Float) = 1f / (1f + exp(-x))

        /**
         * One step of cell [j]'s apical compartment (Naud & Sprekeler 2018, theta units, rest 0):
         * tau_d dv_d/dt = -v_d + G_D f(v_d) + C_BAP bAP(t) + w_d (+ inhibitory conductances [gA], [gB]),
         * tau_wd dw_d/dt = -w_d + A_WD v_d; f the calcium spike's activation, [apical] added per step.
         * Returns the plateau f(v_d) after the update.
         */
        private fun dendriteStep(j: Int, gA: Float, gB: Float, apical: Float?, theta: Float, dm: Float): Float {
            val t = AetherTuning
            val dt = dtMs().toFloat()
            val aRev = E_GABA_A * theta; val bRev = E_GABA_B * theta
            val act = sigmoid((vD[j] - t.dendED * theta) / (t.dendDD * theta))
            val bapOn = if (bap[j] > 0f) 1f else 0f
            val gTotal = 1f + gA + gB
            val vInf = ((t.dendGD * theta) * act + (t.dendCBap * theta) * bapOn + wD[j] + gA * aRev + gB * bRev) / gTotal
            var vd = vInf + (vD[j] - vInf) * exp(-(dt / t.dendTauMs) * gTotal)
            if (apical != null) vd += apical
            vd *= dm
            vD[j] = vd
            wD[j] = (wD[j] + (dt / t.dendTauWdMs) * (t.dendAWd * vd - wD[j])) * dm
            bap[j] = maxOf(bap[j] - dt, 0f)
            val f = sigmoid((vd - t.dendED * theta) / (t.dendDD * theta))
            plateau[j] = f
            return f
        }

        /** A spike starts the bAP and is an event or part of a burst (spikes under BURST_ISI_MS apart). */
        private fun afterSpike(j: Int, s: Float, dt: Float) {
            val t = AetherTuning
            window[j] = maxOf(window[j] - dt, 0f)
            val within = if (window[j] > 0f) 1f else 0f
            events[j] = s * (1f - within)
            bursts[j] = s * within * (1f - inBurst[j])
            inBurst[j] = s * within + (1f - s) * inBurst[j]
            window[j] = s * t.burstIsiMs + (1f - s) * window[j]
            bap[j] = s * t.dendBapMs + (1f - s) * bap[j]
        }

        /** Whether each cell was refractory at the last step (for the backward pass). */
        val restingAtStep = BooleanArray(n)

        /** The pre-reset membrane of the last step. */
        fun preResetMembrane(): FloatArray = vPre
    }

    // --- axonal delays ---------------------------------------------------------------------------

    /** A delay line: the synapses (flat [in * out] mask) whose spikes arrive [delay] steps later. */
    /**
     * Which synapses travel on a delay line, packed one bit each. A layer's lines partition its whole
     * [in * out] matrix, so as booleans they cost a byte per synapse per layer -- tens of megabytes at
     * a phone geometry -- for what is one bit of information.
     */
    class DelayLine(val delay: Int, mask: BooleanArray) {
        val mask = Bits(mask)
    }

    /** A fixed-size bit set read like a BooleanArray (`mask[i]`, `mask.size`). */
    class Bits(values: BooleanArray) {
        val size = values.size
        private val words = LongArray((size + 63) ushr 6).also { w ->
            for (i in values.indices) if (values[i]) w[i ushr 6] = w[i ushr 6] or (1L shl (i and 63))
        }
        operator fun get(i: Int): Boolean = (words[i ushr 6] ushr (i and 63)) and 1L != 0L
    }

    /**
     * Per-connection delay in ms: distance over conduction velocity plus the synaptic delay
     * (`conduction_delays`). Myelinated long-range axons at [AetherTuning.axonVelocityLong] m/s,
     * local collaterals at [AetherTuning.axonVelocityLocal]. Positions are [n][3] in genome units.
     */
    fun conductionDelays(pre: Array<DoubleArray>, post: Array<DoubleArray>, samePopulation: Boolean, umPerUnit: Double): DoubleArray {
        val velocity = (if (samePopulation) AetherTuning.axonVelocityLocal else AetherTuning.axonVelocityLong).toDouble()
        val out = DoubleArray(pre.size * post.size)
        for (i in pre.indices) for (j in post.indices) {
            val dx = pre[i][0] - post[j][0]; val dy = pre[i][1] - post[j][1]; val dz = pre[i][2] - post[j][2]
            val mm = sqrt(dx * dx + dy * dy + dz * dz) * umPerUnit / 1000.0
            out[i * post.size + j] = mm / velocity + AetherTuning.synapticDelayMs.toDouble()
        }
        return out
    }

    /** Delays in ms to whole steps, at least 1 and at most MAX_DELAY_MS (`delay_steps`; numpy's rint). */
    fun delaySteps(ms: DoubleArray): IntArray {
        val hi = maxOf(1, Math.rint(AetherTuning.maxDelayMs.toDouble() / dtMs()).toInt())
        return IntArray(ms.size) { Math.rint(ms[it] / dtMs()).toInt().coerceIn(1, hi) }
    }

    /**
     * Quantises per-synapse delays into at most [classes] lines by quantile over the synapses that
     * exist (`delay_classes`): numpy's 'lower' quantiles as edges, `digitize(right=True)` to group,
     * each line's delay the group's median (truncated, as `int(np.median(...))`).
     */
    fun delayClasses(steps: IntArray, mask: BooleanArray, classes: Int): List<DelayLine> {
        val present = steps.filterIndexed { i, _ -> mask[i] }.sorted()
        if (present.isEmpty()) return listOf(DelayLine(1, mask))
        val edges = if (classes > 1) {
            (1 until classes).map { k ->
                val q = k * (1.0 / classes)   // np.linspace computes k * step
                present[floor(q * (present.size - 1)).toInt()]
            }.distinct().sorted()
        } else emptyList()
        val lines = ArrayList<DelayLine>()
        for (g in 0..edges.size) {
            val sel = BooleanArray(steps.size) { i ->
                mask[i] && edges.count { it < steps[i] } == g
            }
            val members = steps.filterIndexed { i, _ -> sel[i] }.sorted()
            if (members.isEmpty()) continue
            val m = members.size
            val median = if (m % 2 == 1) members[m / 2].toDouble() else (members[m / 2 - 1] + members[m / 2]) / 2.0
            lines.add(DelayLine(median.toInt(), sel))
        }
        return lines
    }
}
