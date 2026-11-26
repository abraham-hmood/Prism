package com.prism.launcher.aether

import com.prism.launcher.platform.FloatStore

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Synaptic plasticity, as the brain does it (Phase 5) -- AetherCortex's `core/plasticity.py`,
 * operation for operation (AetherPhase5Test checks it against the Python fixture).
 *
 * Timing: the triplet rule (Pfister & Gerstner 2006) from per-synapse traces, with region-specific
 * amplitudes (cortex fitted to Sjostrom et al. 2001, hippocampus to Bi & Poo 1998), or the voltage
 * rule (Clopath et al. 2010). Three factors: timing writes a per-synapse eligibility trace (~1 s)
 * gated by acetylcholine and noradrenaline; phasic dopamine converts it into weight change. A BCM
 * sliding threshold scales each cell's depression by its running rate. Tagging and capture: changes
 * are early and fade over hours unless a strong dopamine or noradrenaline event's proteins are
 * captured by tagged synapses. Inhibitory synapses onto pyramidal cells follow Vogels et al. (2011).
 * The cerebellum keeps its delta rule.
 *
 * Everything is computed from a pass's recorded spikes after it runs: each term is a presynaptic
 * vector times a postsynaptic one, accumulated with the eligibility's decay to the pass's end.
 */
object AetherPlasticity {
    class Triplet(val tauPlus: Float, val tauMinus: Float, val tauX: Float, val tauY: Float,
                  val a2Plus: Float, val a3Plus: Float, val a2Minus: Float, val a3Minus: Float)

    /** Region-specific triplet parameters (ms; amplitudes per spike, in units of PLASTICITY_W_REF). */
    val TRIPLET = mapOf(
        "cortex" to Triplet(16.8f, 33.7f, 101.0f, 114.0f, 5e-10f, 1.2e-2f, 4e-3f, 2.3e-4f),
        "hippocampus" to Triplet(16.8f, 33.7f, 101.0f, 125.0f, 1.6e-2f, 1.0e-3f, 6.0e-3f, 0.0f),
    )

    /** Clopath et al. (2010), theta units: theta-, theta+, tau u-, tau u+, tau x, A_LTD, A_LTP. */
    const val V_THETA_MINUS = (-70.6f + 70.0f) / 20.0f
    const val V_THETA_PLUS = (-45.3f + 70.0f) / 20.0f
    const val V_TAU_U_MINUS = 10.0f
    const val V_TAU_U_PLUS = 7.0f
    const val V_TAU_X = 15.0f
    const val V_A_LTD = 0.0258f
    const val V_A_LTP = 0.34f

    fun decay(tauMs: Float, dtMs: Double): Float = exp(-dtMs / tauMs.toDouble()).toFloat()

    /**
     * One step of the triplet rule (`triplet_step`), in place on the traces: [r1], [r2] over the
     * presynaptic lines, [o1], [o2] over the cells. [onTerm] receives each term's presynaptic factor
     * index k (0..3) and the (pre, post) factor arrays, in the Python's order.
     */
    fun tripletStep(r1: FloatArray, r2: FloatArray, o1: FloatArray, o2: FloatArray, pre: FloatArray, post: FloatArray,
                    p: Triplet, dt: Double, ltdScale: FloatArray?, a: Array<FloatArray>, b: Array<FloatArray>) {
        val dp = decay(p.tauPlus, dt); val dx = decay(p.tauX, dt); val dm = decay(p.tauMinus, dt); val dy = decay(p.tauY, dt)
        for (i in r1.indices) { r1[i] *= dp; r2[i] *= dx }
        for (j in o1.indices) { o1[j] *= dm; o2[j] *= dy }
        for (i in r1.indices) { a[0][i] = pre[i]; a[1][i] = pre[i] * r2[i] }
        for (j in o1.indices) {
            b[0][j] = -p.a2Minus * (ltdScale?.get(j) ?: 1f) * o1[j]
            b[1][j] = -p.a3Minus * o1[j]
        }
        for (i in r1.indices) { r1[i] += pre[i]; r2[i] += pre[i]; a[2][i] = r1[i]; a[3][i] = r1[i] }
        for (j in o1.indices) {
            b[2][j] = post[j] * p.a2Plus
            b[3][j] = post[j] * (p.a3Plus * o2[j])
            o1[j] += post[j]; o2[j] += post[j]
        }
    }

    /** One synapse under a pairing protocol (`pairing`): the total weight change. */
    fun pairing(rule: String, deltaMs: Double, pairs: Int, freqHz: Double, dtMs: Double = 1.0, trains: Int = 1,
                trainGapMs: Double = 10000.0): Double {
        val p = TRIPLET.getValue(rule)
        val period = 1000.0 / freqHz
        val pre = HashSet<Int>(); val post = HashSet<Int>()
        var end = 0.0
        for (k in 0 until trains) {
            val t0 = 100.0 + k * (pairs * period + trainGapMs)
            for (j in 0 until pairs) {
                val t = t0 + j * period
                pre.add(Math.rint(t / dtMs).toInt()); post.add(Math.rint((t + deltaMs) / dtMs).toInt())
                end = max(end, t + deltaMs)
            }
        }
        val steps = Math.ceil((end + 500.0) / dtMs).toInt()
        val r1 = FloatArray(1); val r2 = FloatArray(1); val o1 = FloatArray(1); val o2 = FloatArray(1)
        val a = Array(4) { FloatArray(1) }; val b = Array(4) { FloatArray(1) }
        var total = 0.0
        for (k in 0 until steps) {
            tripletStep(r1, r2, o1, o2, floatArrayOf(if (k in pre) 1f else 0f), floatArrayOf(if (k in post) 1f else 0f),
                p, dtMs, null, a, b)
            for (q in 0 until 4) total += a[q][0] * b[q][0]
        }
        return total
    }

    /**
     * A per-synapse array allocated on first use: a brain that never learns (or never learned since
     * its checkpoint) carries none of its dense layers' eligibility or early weights.
     */
    class OnDemand(val size: Int) {
        var orNull: FloatStore? = null
            private set
        val allocated get() = orNull != null
        /** Placed by [AetherStore]: these are as large as the weights they shadow. */
        fun get(): FloatStore = orNull ?: AetherStore.floats(size).also { orNull = it }
    }

    /** A dense layer's synapses (or any [nIn] lines onto [n] cells): what plasticity keeps. */
    class Synapses(val rule: String, val nIn: Int, val n: Int, val recurrent: Boolean, val circuit: AetherMicrocircuit.Circuit?) {
        var active = false
        /** Acetylcholine and noradrenaline's gate on how much timing becomes eligibility. */
        var gate = 1f
        val eligStore = OnDemand(nIn * n)
        val earlyStore = OnDemand(nIn * n)
        val eligRecStore = OnDemand(if (recurrent) n * n else 0)
        val earlyRecStore = OnDemand(if (recurrent) n * n else 0)
        val elig: FloatStore get() = eligStore.get()
        val early: FloatStore get() = earlyStore.get()
        val eligRec: FloatStore get() = eligRecStore.get()
        val earlyRec: FloatStore get() = earlyRecStore.get()
        val r1 = FloatArray(nIn); val r2 = FloatArray(nIn)
        val o1 = FloatArray(n); val o2 = FloatArray(n)
        val rate = FloatArray(n) { AetherTuning.bcmTargetHz }
        val recR1 = FloatArray(if (recurrent) n else 0); val recR2 = FloatArray(if (recurrent) n else 0)
        /** Microcircuit: Vogels updates [(m - nE) * nE] and local E->E eligibility [nE * nE], per column. */
        val istdp = circuit?.takeIf { it.nI > 0 }?.columns?.map { FloatArray((it.m - it.nE) * it.nE) }
        val local = circuit?.takeIf { it.nI > 0 }?.columns?.map { AetherStore.floats(it.nE * it.nE, AetherStore.BLOCK_ELEMENTS) }
        val iTrace = FloatArray(circuit?.n ?: 0)
        /** Voltage rule's state: presynaptic trace and the membrane's two low-passes. */
        val xbar = FloatArray(nIn); val uMinus = FloatArray(n); val uPlus = FloatArray(n)

        fun reset() {
            r1.fill(0f); r2.fill(0f); o1.fill(0f); o2.fill(0f); recR1.fill(0f); recR2.fill(0f); iTrace.fill(0f)
            xbar.fill(0f); uMinus.fill(0f); uPlus.fill(0f)
        }

        /** What a checkpoint keeps: the early weights (unallocated: all zero). */
        fun persisted(): List<OnDemand> = listOf(earlyStore) + (if (recurrent) listOf(earlyRecStore) else emptyList())
    }

    /** sum_t d^(T-1-t) a_t (x) b_t into [out] (pre-major [i * n + j]). */
    private fun addWeighted(out: FloatArray, a: FloatArray, b: FloatArray, w: Float) {
        val n = b.size
        for (i in a.indices) {
            val ai = a[i] * w
            if (ai == 0f) continue
            val base = i * n
            for (j in 0 until n) out[base + j] += ai * b[j]
        }
    }

    private fun powF(base: Float, e: Int): Float = Math.pow(base.toDouble(), e.toDouble()).toFloat()

    /**
     * After a pass (`accumulate`): [inputs] [T][nIn] and [spikes] [T][n] (the excitatory cells', for
     * a microcircuit); [membrane] [T][n] the pre-reset membrane for the voltage rule; [full] [T][nAll]
     * every cell's spikes, for a microcircuit's own synapses.
     */
    fun accumulate(s: Synapses, inputs: Array<FloatArray>, spikes: Array<FloatArray>, theta: Float,
                   membrane: Array<FloatArray>? = null, full: Array<FloatArray>? = null) {
        val t = AetherTuning
        val dt = AetherCells.dtMs()
        val steps = spikes.size
        val dE = decay(t.eligibilityTauMs, dt)
        val dChunk = powF(dE, steps)
        val bcm = FloatArray(s.n) { val r = s.rate[it] / t.bcmTargetHz; r * r }
        val post0 = s.o1.copyOf(); val post1 = s.o2.copyOf()
        val delta = FloatArray(s.nIn * s.n)
        if (t.plasticityRule == "voltage" && membrane != null) voltage(s, inputs, membrane, bcm, dt, theta, delta)
        else {
            val p = TRIPLET.getValue(s.rule)
            val a = Array(4) { FloatArray(s.nIn) }; val b = Array(4) { FloatArray(s.n) }
            for (k in 0 until steps) {
                tripletStep(s.r1, s.r2, s.o1, s.o2, inputs[k], spikes[k], p, dt, bcm, a, b)
                val w = powF(dE, steps - 1 - k)
                for (q in 0 until 4) addWeighted(delta, a[q], b[q], w)
            }
        }
        val elig = s.elig
        for (k in elig.indices) elig[k] = elig[k] * dChunk + s.gate * delta[k]
        if (s.recurrent) {
            val p = TRIPLET.getValue(s.rule)
            val a = Array(4) { FloatArray(s.n) }; val b = Array(4) { FloatArray(s.n) }
            val o1 = post0.copyOf(); val o2 = post1.copyOf()
            val deltaR = FloatArray(s.n * s.n)
            val zeros = FloatArray(s.n)
            for (k in 0 until steps) {
                tripletStep(s.recR1, s.recR2, o1, o2, if (k == 0) zeros else spikes[k - 1], spikes[k], p, dt, bcm, a, b)
                val w = powF(dE, steps - 1 - k)
                for (q in 0 until 4) addWeighted(deltaR, a[q], b[q], w)
            }
            val eligRec = s.eligRec
            for (k in eligRec.indices) eligRec[k] = eligRec[k] * dChunk + s.gate * deltaR[k]
        }
        val alpha = min(steps * dt.toFloat() / t.bcmTauMs, 1f)
        for (j in 0 until s.n) {
            var sum = 0f
            for (k in 0 until steps) sum += spikes[k][j]
            val rate = sum / steps * (1000f / dt.toFloat())
            s.rate[j] = s.rate[j] + alpha * (rate - s.rate[j])
        }
        if (s.istdp != null && full != null) circuit(s, full, dChunk, dt)
    }

    private fun voltage(s: Synapses, x: Array<FloatArray>, membrane: Array<FloatArray>, bcm: FloatArray, dt: Double,
                        theta: Float, delta: FloatArray) {
        val dE = decay(AetherTuning.eligibilityTauMs, dt)
        val dm = decay(V_TAU_U_MINUS, dt); val dp = decay(V_TAU_U_PLUS, dt); val dx = decay(V_TAU_X, dt)
        val steps = x.size
        val ltd = FloatArray(s.n); val ltp = FloatArray(s.n)
        for (k in 0 until steps) {
            val u = membrane[k]
            for (j in 0 until s.n) {
                s.uMinus[j] = s.uMinus[j] * dm + (1f - dm) * u[j]
                s.uPlus[j] = s.uPlus[j] * dp + (1f - dp) * u[j]
            }
            for (i in 0 until s.nIn) s.xbar[i] = s.xbar[i] * dx + x[k][i]
            for (j in 0 until s.n) {
                ltd[j] = -V_A_LTD * bcm[j] * max(s.uMinus[j] - V_THETA_MINUS * theta, 0f) / theta
                ltp[j] = V_A_LTP * max(u[j] - V_THETA_PLUS * theta, 0f) / theta * max(s.uPlus[j] - V_THETA_MINUS * theta, 0f) / theta
            }
            val w = powF(dE, steps - 1 - k)
            addWeighted(delta, x[k], ltd, w)
            addWeighted(delta, s.xbar, ltp, w)
        }
    }

    /** A microcircuit's own synapses over a pass (`_circuit`): Vogels on interneuron -> pyramid, and the
     * local excitatory synapses' eligibility (not for a recurrent layer, whose E->E is its recurrent weights). */
    private fun circuit(s: Synapses, full: Array<FloatArray>, dChunk: Float, dt: Double) {
        val t = AetherTuning
        val mc = s.circuit!!
        val steps = full.size
        val dI = decay(t.istdpTauMs, dt)
        val traces = Array(steps) { FloatArray(mc.n) }
        for (k in 0 until steps) {
            for (j in 0 until mc.n) s.iTrace[j] = s.iTrace[j] * dI + full[k][j]
            System.arraycopy(s.iTrace, 0, traces[k], 0, mc.n)
        }
        val alpha = 2f * t.istdpTargetHz * t.istdpTauMs / 1000f
        val p = TRIPLET.getValue(s.rule)
        val dE = decay(t.eligibilityTauMs, dt)
        for ((c, col) in mc.columns.withIndex()) {
            val cells = col.cells; val nE = col.nE; val nI = col.m - nE
            val upd = s.istdp!![c]
            val deltaV = FloatArray(nI * nE)
            for (k in 0 until steps) {
                val sp = full[k]; val tr = traces[k]
                for (a in 0 until nI) {
                    val ca = cells[nE + a]
                    val trI = tr[ca]; val spI = sp[ca]
                    if (trI == 0f && spI == 0f) continue
                    val base = a * nE
                    for (b in 0 until nE) {
                        val cb = cells[b]
                        deltaV[base + b] += trI * sp[cb] + spI * (tr[cb] - alpha)
                    }
                }
            }
            for (k in upd.indices) upd[k] += deltaV[k]
            if (s.recurrent) continue
            val r1 = FloatArray(nE); val r2 = FloatArray(nE); val o1 = FloatArray(nE); val o2 = FloatArray(nE)
            val a = Array(4) { FloatArray(nE) }; val b = Array(4) { FloatArray(nE) }
            val loc = FloatArray(nE * nE)
            val prev = FloatArray(nE); val cur = FloatArray(nE)
            for (k in 0 until steps) {
                for (q in 0 until nE) cur[q] = full[k][cells[q]]
                tripletStep(r1, r2, o1, o2, prev, cur, p, dt, null, a, b)
                val w = powF(dE, steps - 1 - k)
                for (q in 0 until 4) addWeighted(loc, a[q], b[q], w)
                System.arraycopy(cur, 0, prev, 0, nE)
            }
            val l = s.local!![c]
            for (k in l.indices) l[k] = l[k] * dChunk + s.gate * loc[k]
        }
    }

    /**
     * Dopamine converts eligibility into an early weight change (`apply`): dw = eta * DA * e * W_REF on
     * the eligible synapses ([mask] [nIn * n]); a microcircuit's inhibitory synapses onto pyramids take
     * their accumulated Vogels update, its local excitatory ones their own three-factor change.
     */
    fun apply(s: Synapses, weights: FloatArray, mask: FloatArray, dale: Boolean, dopamine: Float, rate: Float,
              recurrentWeights: FloatArray? = null, recurrentMask: FloatArray? = null) =
        apply(s, FloatStore.wrap(weights), { mask[it] }, dale, dopamine, rate,
            recurrentWeights?.let { FloatStore.wrap(it) }, recurrentMask?.let { FloatStore.wrap(it) })

    /** Which synapses may change, per flat index: computed where it is read, never materialised. */
    fun interface MaskAt { fun at(k: Int): Float }

    fun apply(s: Synapses, weights: FloatStore, mask: MaskAt, dale: Boolean, dopamine: Float, rate: Float,
              recurrentWeights: FloatStore? = null, recurrentMask: FloatStore? = null) {
        val wRef = AetherTuning.plasticityWRef
        fun change(w: FloatStore, e: FloatStore, early: FloatStore, m: MaskAt) {
            for (k in 0 until w.size) {
                var dw = rate * dopamine * e[k] * wRef * m.at(k)
                if (!dale && w[k] < 0f) dw = -dw
                w[k] = w[k] + dw
                early[k] = early[k] + dw
            }
        }
        if (s.eligStore.allocated) change(weights, s.elig, s.early, mask)
        if (s.recurrent && s.eligRecStore.allocated && recurrentWeights != null && recurrentMask != null)
            change(recurrentWeights, s.eligRec, s.earlyRec) { recurrentMask[it] }
        val mc = s.circuit ?: return
        val istdp = s.istdp ?: return
        for ((c, col) in mc.columns.withIndex()) {
            val block = mc.recurrent[c]; val m = col.m; val nE = col.nE
            val upd = istdp[c]
            for (a in nE until m) for (b in 0 until nE) {
                val k = a * m + b
                block[k] = max(block[k] + AetherTuning.istdpRate * upd[(a - nE) * nE + b] * col.mask[k], 0f)
            }
            if (!s.recurrent) {
                val l = s.local!![c]
                for (a in 0 until nE) for (b in 0 until nE) {
                    val k = a * m + b
                    block[k] = max(block[k] + rate * dopamine * l[a * nE + b] * wRef * col.mask[k], 0f)
                }
            }
            for (k in block.indices) block[k] = max(block[k], 0f)
            upd.fill(0f)
        }
    }

    /**
     * Model time passing (`advance`): eligibility decays, early changes fade toward the late weight, and
     * tagged synapses capture theirs while [proteins] last; what is captured raises [permanence].
     */
    fun advance(s: Synapses, weights: FloatArray, elapsedMs: Double, proteins: Float, permanence: FloatArray? = null,
                recurrentWeights: FloatArray? = null, recurrentPermanence: FloatArray? = null) =
        advance(s, FloatStore.wrap(weights), elapsedMs, proteins, permanence?.let { FloatStore.wrap(it) },
            recurrentWeights?.let { FloatStore.wrap(it) }, recurrentPermanence?.let { FloatStore.wrap(it) })

    fun advance(s: Synapses, weights: FloatStore, elapsedMs: Double, proteins: Float, permanence: FloatStore? = null,
                recurrentWeights: FloatStore? = null, recurrentPermanence: FloatStore? = null) {
        // Nothing allocated: nothing eligible and nothing early to fade or capture.
        if (s.earlyStore.allocated || s.eligStore.allocated) advanceArrays(s.elig, s.early, weights, elapsedMs, proteins, permanence)
        if (s.recurrent && recurrentWeights != null && (s.earlyRecStore.allocated || s.eligRecStore.allocated))
            advanceArrays(s.eligRec, s.earlyRec, recurrentWeights, elapsedMs, proteins, recurrentPermanence)
        val fadeE = exp(-elapsedMs / AetherTuning.eligibilityTauMs).toFloat()
        s.local?.forEach { l -> for (k in l.indices) l[k] *= fadeE }
    }

    /** [advance] on one set of synapses (any shape: a dense matrix or a kernel). */
    fun advanceArrays(elig: FloatStore, early: FloatStore, weights: FloatArray, elapsedMs: Double, proteins: Float,
                      permanence: FloatArray?) =
        advanceArrays(elig, early, FloatStore.wrap(weights), elapsedMs, proteins, permanence?.let { FloatStore.wrap(it) })

    fun advanceArrays(elig: FloatStore, early: FloatStore, weights: FloatStore, elapsedMs: Double, proteins: Float,
                      permanence: FloatStore?) {
        val t = AetherTuning
        val fadeE = exp(-elapsedMs / t.eligibilityTauMs).toFloat()
        val keep = exp(-elapsedMs / t.earlyLtpTauMs).toFloat()
        val capture = 1f - exp(-elapsedMs * t.captureRatePerMs * proteins).toFloat()
        val tag = t.tagThreshold * t.plasticityWRef
        for (k in 0 until elig.size) elig[k] = elig[k] * fadeE
        val perm = permanence?.takeIf { it.size == weights.size }
        for (k in 0 until weights.size) {
            val e = early[k]
            val tagged = if (abs(e) >= tag) 1f else 0f
            val captured = e * tagged * capture
            val remaining = e - captured
            val faded = remaining * (1f - keep)
            weights[k] = weights[k] - faded
            early[k] = remaining - faded
            if (perm != null) perm[k] = min(max(perm[k] + abs(captured) / t.plasticityWRef, 0f), 1f)
        }
    }

    /** A convolutional layer's kernel synapses (V1-V3): shared over positions (`SpatialPlasticity`). */
    class Spatial(val rule: String, val inC: Int, val inH: Int, val inW: Int, val filters: Int, val outH: Int, val outW: Int,
                  val kernel: Int, val stride: Int) {
        var active = false
        var gate = 1f
        val elig = FloatArray(kernel * kernel * inC * filters)
        val earlyStore = OnDemand(elig.size).also { it.get() }
        val early: FloatStore get() = earlyStore.get()
        val r1 = FloatArray(inC * inH * inW); val r2 = FloatArray(r1.size)
        val o1 = FloatArray(filters * outH * outW); val o2 = FloatArray(o1.size)
        val rate = FloatArray(filters) { AetherTuning.bcmTargetHz }
        fun reset() { r1.fill(0f); r2.fill(0f); o1.fill(0f); o2.fill(0f) }
        fun persisted(): List<OnDemand> = listOf(earlyStore)
    }

    /** A convolution's STDP over a pass (`accumulate_spatial`): channel-major frames [T][c * h * w]. */
    fun accumulateSpatial(s: Spatial, inputs: Array<FloatArray>, spikes: Array<FloatArray>) {
        val t = AetherTuning
        val dt = AetherCells.dtMs()
        val p = TRIPLET.getValue(s.rule)
        val steps = spikes.size
        val dE = decay(t.eligibilityTauMs, dt)
        val plane = s.outH * s.outW
        val bcmF = FloatArray(s.filters) { val r = s.rate[it] / t.bcmTargetHz; r * r }
        val bcm = FloatArray(s.filters * plane) { bcmF[it / plane] }
        val acc = FloatArray(s.elig.size)
        val a = Array(4) { FloatArray(s.r1.size) }; val b = Array(4) { FloatArray(s.o1.size) }
        val dB = FloatArray(s.filters)
        for (k in 0 until steps) {
            tripletStep(s.r1, s.r2, s.o1, s.o2, inputs[k], spikes[k], p, dt, bcm, a, b)
            val w = powF(dE, steps - 1 - k)
            for (q in 0 until 4) {
                val inF = SpatialFrame(s.inC, s.inH, s.inW); System.arraycopy(a[q], 0, inF.data, 0, a[q].size)
                val outF = SpatialFrame(s.filters, s.outH, s.outW)
                for (j in b[q].indices) outF.data[j] = b[q][j] * w
                AetherConv.conv2dSameWeightGrad(inF, outF, acc, dB, s.kernel, s.stride)
            }
        }
        val dChunk = powF(dE, steps)
        val norm = (plane).toFloat()
        for (k in s.elig.indices) s.elig[k] = s.elig[k] * dChunk + s.gate * acc[k] / norm
        val alpha = min(steps * dt.toFloat() / t.bcmTauMs, 1f)
        for (f in 0 until s.filters) {
            var sum = 0f
            for (k in 0 until steps) for (q in 0 until plane) sum += spikes[k][f * plane + q]
            val rate = sum / (steps * plane) * (1000f / dt.toFloat())
            s.rate[f] = s.rate[f] + alpha * (rate - s.rate[f])
        }
    }
}
