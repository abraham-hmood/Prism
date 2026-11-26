package com.prism.launcher.aether

import com.prism.launcher.platform.FloatStore

import kotlin.math.abs
import kotlin.math.max

/**
 * The forward passes of AdEx layers (Phase 2) -- AetherCortex's `core/adex_layers.py`: every layer
 * family's loop with the membrane update replaced by [AetherCells.CellModel] and the synaptic drive
 * split into conductances behind delay lines.
 *
 * What each layer did besides its membrane is kept: habituation, Tsodyks-Markram facilitation,
 * lateral inhibition, k-WTA competition, deletion, the hippocampus's episodic fast weights, the
 * striatum's competitive gate, the amygdala's salience readout, recorded margins and rates. Only
 * what Phase 2 replaces changes: current injection becomes AMPA/NMDA/GABA-A/GABA-B conductances,
 * the clipped LIF membrane becomes AdEx with adaptation and a refractory period, same-step
 * transmission becomes per-connection axonal delays, and NMDA saturates per presynaptic cell.
 *
 * Without Phase 3's microcircuit ([Micro]), signed weights stand in for cell identity: positive
 * weights excite, negative inhibit.
 */
object AetherAdex {

    /** Which of the Python hooks a dense layer runs with (`dense_forward`'s flags). */
    enum class Kind(val habituation: Int, val noise: Boolean, val recurrent: Boolean, val episodic: Boolean,
                    val gate: Boolean, val recordMargin: Boolean, val wta: Boolean, val salience: Boolean) {
        DENSE(HAB_DENSE, true, false, false, false, true, true, false),
        RECURRENT(HAB_RECURRENT, true, true, false, false, false, false, false),
        HIPPOCAMPUS(HAB_NONE, false, true, true, false, false, false, false),
        /** Phase 7: the hippocampal index layer as entorhinal cortex, without its episodic latch. */
        ENTORHINAL(HAB_NONE, false, true, false, false, false, false, false),
        STRIATUM(HAB_NONE, false, false, false, true, false, false, false),
        AMYGDALA(HAB_NONE, false, false, false, false, false, false, true),
        CEREBELLUM(HAB_NONE, false, false, false, false, true, true, false);
    }

    /**
     * Whether forward passes keep what [Dense.backward] needs. Off by default: the cache is
     * steps x neurons x a dozen floats per layer, which a phone should only pay for while training
     * by gradient (the trainer turns it on around that forward pass).
     */
    @Volatile var recordGradients = false

    const val HAB_NONE = 0
    const val HAB_DENSE = 1
    const val HAB_RECURRENT = 2

    fun kindOf(layer: LIFCortexLayer): Kind = when (layer) {
        is HippocampalIndexLayer -> if (layer.episodicLatch) Kind.HIPPOCAMPUS else Kind.ENTORHINAL
        is GatedStriatalLayer -> Kind.STRIATUM
        is SaliencyAmygdalaLayer -> Kind.AMYGDALA
        is CerebellarSmoothCore -> Kind.CEREBELLUM
        is RecurrentLIFCortexLayer -> Kind.RECURRENT
        else -> Kind.DENSE
    }

    /**
     * A delay line's mask over a flat [in * width] weight matrix, read straight from the line's own
     * booleans. Columns below [cols] are the line's (its mask is [in * cols]); columns at or past it
     * (a microcircuit's interneurons) all take [rest]. No [bits] means every synapse is on this line.
     *
     * A VIEW, NOT A COPY. These used to be materialised as 0/1 floats, one full [in * width] array per
     * line in every layer and again, widened, in every microcircuit: about 300 MB at a phone-sized
     * geometry, which alone was most of the heap.
     */
    class LineMask(val delay: Int, private val bits: AetherCells.Bits?, private val cols: Int, private val rest: Float = 0f) {
        fun at(i: Int, j: Int): Float = when {
            bits == null -> 1f
            j < cols -> if (bits[i * cols + j]) 1f else 0f
            else -> rest
        }
    }

    private fun lineMask(line: AetherCells.DelayLine, cols: Int) = LineMask(line.delay, line.mask, cols)

    /**
     * Excitatory/inhibitory drive [T][out] of a sequence [T][in] through delay lines, history first.
     * `full[f]` is history row f for f < depth, else sequence row f - depth; a line of delay d reads
     * row depth - d + t at step t (`_through_lines`). Weights are split by sign after masking, or
     * under [dale] taken as non-negative magnitudes, all excitatory (`_split`).
     */
    internal fun throughLines(seq: Array<FloatArray>, history: Array<FloatArray>, lines: List<LineMask>,
                              weights: FloatStore, synMask: FloatStore?, nIn: Int, nOut: Int,
                              eOut: Array<FloatArray>, iOut: Array<FloatArray>?, dale: Boolean = false) {
        val depth = history.size
        val steps = seq.size
        for (t in 0 until steps) { eOut[t].fill(0f); iOut?.get(t)?.fill(0f) }
        // One accumulator per line, added in line order as the Python's `out = [o + ...]` does.
        val eLine = Array(steps) { FloatArray(nOut) }
        val iLine = if (iOut != null) Array(steps) { FloatArray(nOut) } else null
        for (line in lines) {
            val d = line.delay
            for (t in 0 until steps) { eLine[t].fill(0f); iLine?.get(t)?.fill(0f) }
            for (t in 0 until steps) {
                val f = depth - d + t
                val row = if (f < depth) history[f] else seq[f - depth]
                val eRow = eLine[t]; val iRow = iLine?.get(t)
                for (i in 0 until nIn) {
                    val x = row[i]
                    if (x == 0f) continue
                    val base = i * nOut
                    for (j in 0 until nOut) {
                        val wm = if (synMask != null) weights[base + j] * synMask[base + j] else weights[base + j]
                        val l = line.at(i, j)
                        // Dale (Phase 3): a long-range projection is excitatory; its weights are
                        // non-negative magnitudes (relu: one driven below zero is a silent synapse).
                        if (dale) { if (wm > 0f) eRow[j] += x * (wm * l) }
                        else if (wm > 0f) eRow[j] += x * (wm * l)
                        else if (wm < 0f && iRow != null) iRow[j] += x * (-wm * l)
                    }
                }
            }
            for (t in 0 until steps) {
                val e = eOut[t]; val el = eLine[t]
                for (j in 0 until nOut) e[j] += el[j]
                if (iOut != null) { val ii = iOut[t]; val il = iLine!![t]; for (j in 0 until nOut) ii[j] += il[j] }
            }
        }
        if (depth > 0) {
            val full = steps + depth
            val rows = Array(depth) { k -> val f = full - depth + k; (if (f < depth) history[f] else seq[f - depth]).copyOf() }
            for (k in 0 until depth) System.arraycopy(rows[k], 0, history[k], 0, nIn)
        }
    }

    /** Occupancy [T][in] of each input line over a sequence, from and back into (x, s) (`nmda_sequence`). */
    internal fun occupancy(seq: Array<FloatArray>, x: FloatArray, s: FloatArray, xOut: Array<FloatArray?>? = null): Array<FloatArray> {
        val spikes = FloatArray(x.size)
        return Array(seq.size) { t ->
            for (i in spikes.indices) spikes[i] = max(seq[t][i], 0f)
            AetherCells.nmdaTrace(x, s, spikes)
            xOut?.set(t, x.copyOf())
            s.copyOf()
        }
    }

    /** A dense (or recurrent, or subcortical) layer made AdEx. Attached as [LIFCortexLayer.adex]. */
    class Dense(val layer: LIFCortexLayer, types: List<String>, ffLines: List<AetherCells.DelayLine>?,
                recLines: List<AetherCells.DelayLine>?) {
        val kind = kindOf(layer)
        val n = layer.numNeurons
        val nIn = layer.inputSize
        val cell = AetherCells.CellModel(n, types)
        val ffLines: List<AetherCells.DelayLine>? = ffLines
        val recLines: List<AetherCells.DelayLine>? = if (kind.recurrent) (recLines ?: listOf(AetherCells.DelayLine(1, BooleanArray(n * n) { true }))) else null
        private val ffPairs: List<LineMask> = ffLines?.map { lineMask(it, n) } ?: listOf(LineMask(0, null, n))
        private val recPairs: List<LineMask> = this.recLines?.map { lineMask(it, n) } ?: emptyList()
        private val ffDepth = ffLines?.maxOf { it.delay } ?: 0
        val recDepth = this.recLines?.maxOf { it.delay } ?: 1

        val ffHistory = Array(ffDepth) { FloatArray(nIn) }
        val ffNmdaHistory = Array(ffDepth) { FloatArray(nIn) }
        val ffNmdaX = FloatArray(nIn)
        val ffNmdaS = FloatArray(nIn)
        val recHistory = Array(recDepth) { FloatArray(n) }
        val recNmdaHistory = Array(recDepth) { FloatArray(n) }
        val recNmdaX = FloatArray(n)
        val recNmdaS = FloatArray(n)

        /** What the last forward kept for [backward] (only while [recordGradients]). */
        private class Cache(val steps: Int, val n: Int, val nIn: Int) {
            val gated = arrayOfNulls<FloatArray>(steps)
            val occ = arrayOfNulls<FloatArray>(steps)
            val occX = arrayOfNulls<FloatArray>(steps)
            var occS0 = FloatArray(nIn)
            var ffHistory: Array<FloatArray> = emptyArray()
            var ffNmdaHistory: Array<FloatArray> = emptyArray()
            var recHistory: Array<FloatArray> = emptyArray()
            var recNmdaHistory: Array<FloatArray> = emptyArray()
            val v0 = Array(steps) { FloatArray(n) }
            val w0 = Array(steps) { FloatArray(n) }
            val ga = Array(steps) { FloatArray(n) }
            val gnr = Array(steps) { FloatArray(n) }
            val gnd = Array(steps) { FloatArray(n) }
            val gaa = Array(steps) { FloatArray(n) }
            val gbr = Array(steps) { FloatArray(n) }
            val gbd = Array(steps) { FloatArray(n) }
            val nm = Array(steps) { FloatArray(n) }
            val v3 = Array(steps) { FloatArray(n) }
            val peak = Array(steps) { FloatArray(n) }
            val resting = Array(steps) { BooleanArray(n) }
            val gain = Array(steps) { FloatArray(n) { 1f } }
            val spikes = Array(steps) { FloatArray(n) }
            val open = Array(steps) { FloatArray(n) { 1f } }
            val recOcc = Array(steps) { FloatArray(n) }
            val recX = Array(steps) { FloatArray(n) }
            var recS0 = FloatArray(n)
            var theta = 1f
            var recScale = 1f
            var lateral = 0f
        }
        private var cache: Cache? = null

        /** Phase 3: when set, the region runs as its microcircuit ([Micro]) instead of this loop. */
        var micro: Micro? = null

        /** Phase 3: Dale's principle on the feed-forward weights (non-negative magnitudes; no inhibitory half). */
        var dale = false

        fun reset() {
            cell.reset()
            for (a in ffHistory) a.fill(0f); for (a in ffNmdaHistory) a.fill(0f)
            ffNmdaX.fill(0f); ffNmdaS.fill(0f)
            for (a in recHistory) a.fill(0f); for (a in recNmdaHistory) a.fill(0f)
            recNmdaX.fill(0f); recNmdaS.fill(0f)
            micro?.reset()
        }

        fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
            micro?.let {
                // The striatum's gate and the amygdala's salience belong to subcortical layers,
                // which never carry a microcircuit.
                require(!kind.gate && !kind.salience) { "the striatal gate and amygdala salience have no microcircuit form" }
                return it.forward(inputs, habituationGain)
            }
            val tn = AetherTuning
            val steps = inputs.steps
            val raw = Array(steps) { inputs[it].data }
            val hPrior = layer.habituationState.copyOf()
            val gated = if (kind.habituation != HAB_NONE)
                Array(steps) { t -> FloatArray(nIn) { i -> raw[t][i] - hPrior[i] * habituationGain } }
            else Array(steps) { raw[it].copyOf() }

            val w = layer.weights.data
            val m = layer.synapticMask.data
            val c = if (recordGradients) Cache(steps, n, nIn) else null
            cache = c
            if (c != null) {
                c.ffHistory = Array(ffHistory.size) { ffHistory[it].copyOf() }
                c.ffNmdaHistory = Array(ffNmdaHistory.size) { ffNmdaHistory[it].copyOf() }
                c.recHistory = Array(recHistory.size) { recHistory[it].copyOf() }
                c.recNmdaHistory = Array(recNmdaHistory.size) { recNmdaHistory[it].copyOf() }
                c.occS0 = ffNmdaS.copyOf()
                c.recS0 = recNmdaS.copyOf()
                for (t in 0 until steps) c.gated[t] = gated[t]
            }
            val eFF = Array(steps) { FloatArray(n) }
            val iFF = Array(steps) { FloatArray(n) }
            throughLines(gated, ffHistory, ffPairs, w, m, nIn, n, eFF, iFF, dale)
            val occ = occupancy(gated, ffNmdaX, ffNmdaS, c?.occX)
            if (c != null) for (t in 0 until steps) c.occ[t] = occ[t]
            val nFF = Array(steps) { FloatArray(n) }
            throughLines(occ, ffNmdaHistory, ffPairs, w, m, nIn, n, nFF, null, dale)
            val anon = Array(steps) { FloatArray(n) }

            if (kind.episodic) {
                val hip = layer as HippocampalIndexLayer
                val fw = hip.fastWeights.data
                for (t in 0 until steps) for (i in 0 until nIn) {
                    val x = raw[t][i]
                    if (x == 0f) continue
                    val base = i * n
                    for (j in 0 until n) {
                        val f = fw[base + j] * m[base + j]
                        if (f > 0f) anon[t][j] += x * f else if (f < 0f) iFF[t][j] += x * -f
                    }
                }
            }
            if (kind.gate) {
                val str = layer as GatedStriatalLayer
                var sum = 0.0
                val net = Array(steps) { t -> FloatArray(n) { j -> eFF[t][j] + anon[t][j] - iFF[t][j] + layer.biases[j] } }
                for (t in 0 until steps) for (j in 0 until n) sum += net[t][j]
                val floor = (sum / (steps.toLong() * n)).toFloat() * str.gateThreshold
                for (t in 0 until steps) for (j in 0 until n) if (!(net[t][j] > floor)) {
                    eFF[t][j] = 0f; iFF[t][j] = 0f; nFF[t][j] = 0f; anon[t][j] = 0f
                    c?.open?.get(t)?.set(j, 0f)
                }
            }
            if (kind.salience) {
                val amy = layer as SaliencyAmygdalaLayer
                var sum = 0f
                for (t in 0 until steps) for (j in 0 until n) sum += abs(eFF[t][j] + anon[t][j] - iFF[t][j] + layer.biases[j])
                val current = sum / (steps * n).toFloat()
                amy.saliencyState = amy.saliencyState * tn.amygdalaSaliencyBlend + current * (1f - tn.amygdalaSaliencyBlend)
            }

            val rec = layer as? RecurrentLIFCortexLayer
            val rw = rec?.recurrentWeights?.data
            val rm = rec?.recurrentMask?.data
            val recScale = rec?.recurrentScale ?: 1f

            val out = SpikeSequence(steps, n, 1, 1)
            val margins = Array(steps) { FloatArray(n) }
            val facilitating = layer.facilitation
            val u = layer.synapticU.copyOf()
            val xs = layer.synapticX.copyOf()
            var prev = layer.prevSpikesState.copyOf()
            val theta = layer.thresholdVariable
            val lateral = when (kind) {
                Kind.DENSE -> tn.denseLateralInhibition
                Kind.RECURRENT -> tn.recurrentLateralInhibition
                else -> 0f
            }
            val wtaK = if (kind.wta) layer.wtaK else 0
            val band = layer.wtaBand ?: (0 to n)
            val wtaScratch = FloatArray(n)
            val gate: ((FloatArray, FloatArray) -> Unit)? = if (wtaK > 0) { v, peak ->
                val raised = AetherTextCoding.kWinnerTakeAll(v, peak, wtaK, band.first, band.second, wtaScratch)
                System.arraycopy(raised, 0, peak, 0, n)
            } else null

            val e = FloatArray(n); val i = FloatArray(n); val nm = FloatArray(n); val a = FloatArray(n)
            val direct = FloatArray(n)
            val sumE = FloatArray(n); val sumI = FloatArray(n); val sumN = FloatArray(n)
            val spikesTmp = FloatArray(n)
            for (t in 0 until steps) {
                System.arraycopy(eFF[t], 0, e, 0, n); System.arraycopy(iFF[t], 0, i, 0, n)
                System.arraycopy(nFF[t], 0, nm, 0, n); System.arraycopy(anon[t], 0, a, 0, n)
                if (kind.recurrent) {
                    for (lm in recPairs) {
                        val d = lm.delay
                        sumE.fill(0f); sumI.fill(0f); sumN.fill(0f)
                        val past = recHistory[recDepth - d]
                        val pastOcc = recNmdaHistory[recDepth - d]
                        for (k in 0 until n) {
                            val p = past[k]; val o = pastOcc[k]
                            if (p == 0f && o == 0f) continue
                            val base = k * n
                            for (j in 0 until n) {
                                val wm = rw!![base + j] * rm!![base + j]
                                val l = lm.at(k, j)
                                if (wm > 0f) { sumE[j] += p * (wm * l); sumN[j] += o * (wm * l) }
                                else if (wm < 0f) sumI[j] += p * (-wm * l)
                            }
                        }
                        for (j in 0 until n) { e[j] += sumE[j] * recScale; i[j] += sumI[j] * recScale; nm[j] += sumN[j] * recScale }
                    }
                }
                if (facilitating) {
                    val dyn = tn.facilitationDynamicGain
                    for (j in 0 until n) {
                        u[j] = layer.uInc + (u[j] - layer.uInc) * layer.uDecay + layer.uInc * (1f - u[j]) * prev[j]
                        xs[j] = (xs[j] + (1f - xs[j]) * (1f - layer.xRecovery) - (u[j] * xs[j] * prev[j])).coerceIn(0f, 1f)
                        val f = u[j] * xs[j] * dyn
                        e[j] *= f; i[j] *= f; nm[j] *= f; a[j] *= f
                        if (c != null) c.gain[t][j] = f
                    }
                }
                for (j in 0 until n) direct[j] = 0f + layer.biases[j]
                layer.deletion?.let { del -> for (j in 0 until n) direct[j] -= del[j] }
                if (kind.noise && layer.noiseStd > 0f) {
                    for (j in 0 until n) direct[j] += (layer.rngForAdex.nextGaussian() * (layer.noiseStd * layer.neuromodNoiseGain)).toFloat()
                }
                if (lateral != 0f) {
                    val inhibition = prev.average().toFloat() * lateral
                    for (j in 0 until n) direct[j] -= inhibition
                }
                if (c != null) {
                    System.arraycopy(cell.v, 0, c.v0[t], 0, n); System.arraycopy(cell.w, 0, c.w0[t], 0, n)
                    System.arraycopy(nm, 0, c.nm[t], 0, n)
                }
                cell.step(a, i, direct, theta, e, nm, spikesTmp, margins[t], gate)
                if (c != null) {
                    System.arraycopy(cell.gAmpa, 0, c.ga[t], 0, n); System.arraycopy(cell.gNmdaRise, 0, c.gnr[t], 0, n)
                    System.arraycopy(cell.gNmdaDecay, 0, c.gnd[t], 0, n); System.arraycopy(cell.gGabaA, 0, c.gaa[t], 0, n)
                    System.arraycopy(cell.gGabaBRise, 0, c.gbr[t], 0, n); System.arraycopy(cell.gGabaBDecay, 0, c.gbd[t], 0, n)
                    System.arraycopy(cell.preResetMembrane(), 0, c.v3[t], 0, n); System.arraycopy(cell.peak, 0, c.peak[t], 0, n)
                    System.arraycopy(cell.restingAtStep, 0, c.resting[t], 0, n); System.arraycopy(spikesTmp, 0, c.spikes[t], 0, n)
                }
                val spikes = out[t].data
                System.arraycopy(spikesTmp, 0, spikes, 0, n)
                prev = spikes.copyOf()
                if (kind.recurrent) {
                    shift(recHistory, spikes)
                    AetherCells.nmdaTrace(recNmdaX, recNmdaS, spikes)
                    shift(recNmdaHistory, recNmdaS)
                    if (c != null) { System.arraycopy(recNmdaS, 0, c.recOcc[t], 0, n); System.arraycopy(recNmdaX, 0, c.recX[t], 0, n) }
                }
                if (kind.habituation == HAB_RECURRENT) {
                    val hb = tn.recurrentHabituationBlend; val hd = tn.recurrentHabituationDecay
                    for (k in 0 until nIn) layer.habituationState[k] = layer.habituationState[k] * hb + gated[t][k] * hd
                }
            }

            if (facilitating) {
                System.arraycopy(u, 0, layer.synapticU, 0, n)
                System.arraycopy(xs, 0, layer.synapticX, 0, n)
            }
            System.arraycopy(prev, 0, layer.prevSpikesState, 0, n)
            if (kind.habituation == HAB_DENSE) {
                val hb = tn.denseHabituationBlend; val hd = tn.denseHabituationDecay
                for (k in 0 until nIn) {
                    var s = 0f
                    for (t in 0 until steps) s += gated[t][k]
                    layer.habituationState[k] = hPrior[k] * hb + (s / steps) * hd
                }
            }
            if (kind.recordMargin) layer.recordMargins(margins)
            if (kind.episodic) {
                val hip = layer as HippocampalIndexLayer
                val fw = hip.fastWeights.data
                val blend = tn.hippocampusFastweightBlend
                val rate = tn.hippocampusFastweightRate
                for (t in 1 until steps) {
                    val pre = raw[t - 1]; val post = out[t].data
                    for (k in 0 until nIn) {
                        val base = k * n
                        for (j in 0 until n) fw[base + j] = fw[base + j] * blend + (pre[k] * post[j]) * rate * hip.encodingGate
                    }
                }
            }
            if (kind.salience) {
                val amy = layer as SaliencyAmygdalaLayer
                var total = 0f
                for (t in 0 until steps) for (j in 0 until n) total += out[t][j]
                val fear = total / (steps * n).toFloat()
                amy.saliencyState = max(tn.amygdalaBaselineFear,
                    amy.saliencyState * tn.amygdalaFearBlend + fear * (1f - tn.amygdalaFearBlend))
            }
            if (c != null) { c.theta = theta; c.recScale = recScale; c.lateral = lateral }
            layer.plastic?.takeIf { it.active }?.let { pl ->
                // Phase 5: this pass's spikes (and membranes, for the voltage rule) into plasticity.
                val spk = Array(steps) { out[it].data }
                val membrane = Array(steps) { t -> FloatArray(n) { margins[t][it] + theta } }
                AetherPlasticity.accumulate(pl, raw, spk, theta, membrane)
            }
            for (k in 0 until nIn) { var s = 0f; for (t in 0 until steps) s += raw[t][k]; layer.lastInputRate[k] = s / steps }
            for (j in 0 until n) { var s = 0f; for (t in 0 until steps) s += out[t][j]; layer.lastOutputRate[j] = s / steps }
            layer.recordMeanRate(layer.lastOutputRate.sum() / n)
            return out
        }

        /**
         * Backpropagation through time for an AdEx layer -- what TensorFlow's tape does for the
         * Python's AdEx path, written out. Exact through: the membrane update (leak, exponential
         * spike initiation, every conductance's driving force, the Mg2+ block's voltage dependence),
         * adaptation, the conductance filters, the refractory gate and reversal-potential bounds, the
         * surrogate spike and the reset it triggers, lateral inhibition, the recurrent spikes behind
         * their delay lines, and the input lines' NMDA occupancy. Detached, as the surrogate makes
         * them in the Python: theta and the k-WTA criterion; held as constants of the step: the
         * facilitation gain and the striatal gate. [dOutput] may be per
         * FRAME: a frame's gradient reaches the steps of that frame whose spike count was not capped.
         */
        fun backward(dOutput: SpikeSequence): SpikeSequence {
            micro?.let { return it.backward(dOutput) }
            val c = cache ?: error("AdEx backward needs a forward pass made with AetherAdex.recordGradients on")
            val steps = c.steps
            val tn = AetherTuning
            val dS = Array(steps) { FloatArray(n) }
            if (dOutput.steps == steps) {
                for (t in 0 until steps) System.arraycopy(dOutput[t].data, 0, dS[t], 0, n)
            } else {
                val k = steps / dOutput.steps
                for (f in 0 until dOutput.steps) for (j in 0 until n) {
                    var count = 0f
                    for (q in 0 until k) count += c.spikes[f * k + q][j]
                    if (count <= 1f) for (q in 0 until k) dS[f * k + q][j] = dOutput[f][j]
                }
            }
            val theta = c.theta
            val dt = AetherCells.dtMs().toFloat()
            val f = tn.ampaFraction; val fi = tn.gabaAFraction
            val chA = AetherCells.charge(tn.ampaTauMs).toFloat()
            val chN = (AetherCells.charge(tn.nmdaTauDecayMs) - AetherCells.charge(tn.nmdaTauRiseMs)).toFloat()
            val chGa = AetherCells.charge(tn.gabaATauMs).toFloat()
            val chGb = (AetherCells.charge(tn.gabaBTauDecayMs) - AetherCells.charge(tn.gabaBTauRiseMs)).toFloat()
            val bMid = AetherCells.mgBlockAt(AetherCells.V_MID.toDouble()).toFloat()
            val dA = AetherCells.decay(tn.ampaTauMs).toFloat()
            val dNr = AetherCells.decay(tn.nmdaTauRiseMs).toFloat(); val dNd = AetherCells.decay(tn.nmdaTauDecayMs).toFloat()
            val dGa = AetherCells.decay(tn.gabaATauMs).toFloat()
            val dBr = AetherCells.decay(tn.gabaBTauRiseMs).toFloat(); val dBd = AetherCells.decay(tn.gabaBTauDecayMs).toFloat()
            val driveE = (AetherCells.E_AMPA - AetherCells.V_MID) * theta
            val driveA = (AetherCells.V_MID - AetherCells.E_GABA_A) * theta
            val driveB = (AetherCells.V_MID - AetherCells.E_GABA_B) * theta
            val eRev = AetherCells.E_AMPA * theta; val aRev = AetherCells.E_GABA_A * theta; val bRev = AetherCells.E_GABA_B * theta
            val sigma = cell.nmdaScale

            val lv = FloatArray(n); val lw = FloatArray(n)
            val lga = FloatArray(n); val lgnr = FloatArray(n); val lgnd = FloatArray(n)
            val lgaa = FloatArray(n); val lgbr = FloatArray(n); val lgbd = FloatArray(n)
            val de = Array(steps) { FloatArray(n) }; val da = Array(steps) { FloatArray(n) }
            val di = Array(steps) { FloatArray(n) }; val dnm = Array(steps) { FloatArray(n) }
            val ddirect = Array(steps) { FloatArray(n) }
            val dSpikeExtra = Array(steps) { FloatArray(n) }
            val rec = layer as? RecurrentLIFCortexLayer
            // The recurrent cells' own NMDA occupancy: its adjoint, and the carries of its trace.
            val dRecOcc = Array(steps) { FloatArray(n) }
            val carryRs = FloatArray(n); val carryRx = FloatArray(n)
            val rDr = AetherCells.decay(tn.nmdaTauRiseMs).toFloat()
            val rDd = AetherCells.decay(tn.nmdaTauDecayMs).toFloat()
            val rAlpha = (tn.nmdaSaturationPerMs.toDouble() * AetherCells.dtMs()).toFloat()

            for (t in steps - 1 downTo 0) {
                if (kind.recurrent) {
                    // Every later use of this step's occupancy is in; pass it back to this step's spikes.
                    for (k in 0 until n) {
                        val sPrev = if (t > 0) c.recOcc[t - 1][k] else c.recS0[k]
                        var ls = dRecOcc[t][k] + carryRs[k]
                        // clip_by_value passes the gradient unless the value was strictly outside [0, 1].
                        val raw = sPrev * rDd + rAlpha * c.recX[t][k] * (1f - sPrev)
                        if (raw < 0f || raw > 1f) ls = 0f
                        val dx = ls * rAlpha * (1f - sPrev) + carryRx[k]
                        dSpikeExtra[t][k] += dx
                        carryRx[k] = dx * rDr
                        carryRs[k] = ls * (rDd - rAlpha * c.recX[t][k])
                    }
                }
                for (j in 0 until n) {
                    val resting = c.resting[t][j]
                    val v3 = c.v3[t][j]; val s = c.spikes[t][j]
                    val reset = cell.vReset[j] * theta
                    val ds = dS[t][j] + dSpikeExtra[t][j] + lv[j] * (reset - v3) + lw[j] * cell.b[j] * cell.adaptationScale * theta
                    val g = if (resting) 0f else SurrogateSpike.grad(v3, c.peak[t][j])
                    val dv3 = lv[j] * (1f - s) + ds * g
                    val dl = cell.delta[j] * theta
                    val clipped = v3 <= bRev || v3 >= cell.vPeak[j] * theta + dl
                    val cw = dt / cell.tauW[j]
                    // The adaptation update read v before the refractory reset and the bound.
                    val dv1 = (if (clipped || resting) 0f else dv3) + lw[j] * cw * cell.a[j] * cell.adaptationScale
                    var lw0 = lw[j] * (1f - cw)
                    val v0 = c.v0[t][j]; val cm = dt / cell.tauM[j]
                    val baseN = c.gnd[t][j] - c.gnr[t][j]
                    val gNt = (maxOf(baseN, 0f) + c.nm[t][j] * cell.nmdaGain(j, theta)) * sigma
                    val bv = AetherCells.mgBlock(v0 / theta)
                    val dB = bv * (1f - bv) * 0.062f * AetherCells.THETA_MV / theta
                    val baseB = c.gbd[t][j] - c.gbr[t][j]
                    val gB = maxOf(baseB, 0f)
                    val x = (v0 - theta) / dl
                    val expd = if (x < 20f) kotlin.math.exp(x) else 0f
                    // v1 = vInf + (v0 - vInf) * relax + direct, relax = exp(-cm * gTotal) -- see the step.
                    val ga = c.ga[t][j]; val gaa = c.gaa[t][j]
                    val gNe = gNt * bv
                    val gTotal = 1f + ga + gNe + gaa + gB
                    val spikeTerm = dl * kotlin.math.exp(minOf(x, 20f))
                    val vInf = (ga * eRev + gNe * eRev + gaa * aRev + gB * bRev + spikeTerm - c.w0[t][j]) / gTotal
                    val relax = kotlin.math.exp(-cm * gTotal)
                    val gap = v0 - vInf
                    // How v1 moves with each conductance g_k of reversal E_k (weight beta: the block for NMDA).
                    fun perConductance(eK: Float, beta: Float) = dv1 * beta * ((1f - relax) * (eK - vInf) / gTotal - gap * relax * cm)
                    val dgTotalDv0 = gNt * dB
                    val dInfDv0 = (gNt * dB * eRev + expd - vInf * dgTotalDv0) / gTotal
                    lv[j] = dv1 * (relax + (1f - relax) * dInfDv0 - gap * relax * cm * dgTotalDv0)
                    lw0 += -dv1 * (1f - relax) / gTotal
                    lw[j] = lw0
                    ddirect[t][j] = dv1
                    val aGa = perConductance(eRev, 1f) + dA * lga[j]
                    val dgN = perConductance(eRev, bv) * sigma
                    val aGnd = (if (baseN > 0f) dgN else 0f) + dNd * lgnd[j]
                    val aGnr = (if (baseN > 0f) -dgN else 0f) + dNr * lgnr[j]
                    val aGaa = perConductance(aRev, 1f) + dGa * lgaa[j]
                    val dgB = perConductance(bRev, 1f)
                    val aGbd = (if (baseB > 0f) dgB else 0f) + dBd * lgbd[j]
                    val aGbr = (if (baseB > 0f) -dgB else 0f) + dBr * lgbr[j]
                    lga[j] = aGa; lgnd[j] = aGnd; lgnr[j] = aGnr; lgaa[j] = aGaa; lgbd[j] = aGbd; lgbr[j] = aGbr
                    val cA = (f * cell.tauM[j]) / (chA * driveE)
                    val cN = ((1f - f) * cell.tauM[j]) / ((chN * driveE) * bMid)
                    val cGa = (fi * cell.tauM[j]) / (chGa * driveA)
                    val cGb = ((1f - fi) * cell.tauM[j]) / (chGb * driveB)
                    val gainOpen = c.gain[t][j] * c.open[t][j]
                    de[t][j] = aGa * cA * gainOpen
                    da[t][j] = (aGa * cA + (aGnr + aGnd) * cN) * gainOpen
                    di[t][j] = (aGaa * cGa + (aGbr + aGbd) * cGb) * gainOpen
                    dnm[t][j] = dgN * cell.nmdaGain(j, theta) * gainOpen
                    layer.biasGrad[j] += dv1
                }
                if (c.lateral != 0f && t > 0) {
                    var sum = 0f
                    for (j in 0 until n) sum += ddirect[t][j]
                    val share = -c.lateral / n * sum
                    for (k in 0 until n) dSpikeExtra[t - 1][k] += share
                }
                if (rec != null && kind.recurrent) {
                    val rw = rec.recurrentWeights.data; val rm = rec.recurrentMask.data
                    val grad = rec.recurrentWeightGrad.data
                    for (lm in recPairs) {
                        val src = t - lm.delay
                        val past = if (src >= 0) c.spikes[src] else c.recHistory[recDepth + src]
                        val pastOcc = if (src >= 0) c.recOcc[src] else c.recNmdaHistory[recDepth + src]
                        for (k in 0 until n) {
                            val p = past[k]; val o = pastOcc[k]
                            val base = k * n
                            var back = 0f; var backOcc = 0f
                            for (j in 0 until n) {
                                val l = lm.at(k, j)
                                if (l == 0f) continue
                                val wm = rw[base + j] * rm[base + j]
                                val sc = l * c.recScale * rm[base + j]
                                if (wm > 0f) {
                                    grad[base + j] += (de[t][j] * p + dnm[t][j] * o) * sc
                                    back += de[t][j] * wm * l * c.recScale
                                    backOcc += dnm[t][j] * wm * l * c.recScale
                                } else if (wm < 0f) {
                                    grad[base + j] += -di[t][j] * p * sc
                                    back += di[t][j] * -wm * l * c.recScale
                                }
                            }
                            if (src >= 0) { dSpikeExtra[src][k] += back; dRecOcc[src][k] += backOcc }
                        }
                    }
                }
            }

            // Feed-forward: weights, and the gradient handed upstream through spikes and occupancy.
            val w = layer.weights.data; val m = layer.synapticMask.data; val wg = layer.weightGrad.data
            val dGated = Array(steps) { FloatArray(nIn) }
            val dOcc = Array(steps) { FloatArray(nIn) }
            val depth = c.ffHistory.size
            for (lm in ffPairs) {
                for (t in 0 until steps) {
                    val src = t - lm.delay
                    val x = if (src >= 0) c.gated[src]!! else c.ffHistory[depth + src]
                    val o = if (src >= 0) c.occ[src]!! else c.ffNmdaHistory[depth + src]
                    for (i in 0 until nIn) {
                        val xi = x[i]; val oi = o[i]
                        val base = i * n
                        var back = 0f; var backOcc = 0f
                        for (j in 0 until n) {
                            val l = lm.at(i, j)
                            if (l == 0f) continue
                            val wm = w[base + j] * m[base + j]
                            if (dale) {
                                if (wm <= 0f) continue                  // a silent synapse passes no gradient
                                wg[base + j] += (de[t][j] * xi + dnm[t][j] * oi) * l * m[base + j]
                                back += de[t][j] * wm * l
                                backOcc += dnm[t][j] * wm * l
                            } else if (wm > 0f) {
                                wg[base + j] += (de[t][j] * xi + dnm[t][j] * oi) * l * m[base + j]
                                back += de[t][j] * wm * l
                                backOcc += dnm[t][j] * wm * l
                            } else if (wm < 0f) {
                                wg[base + j] += -di[t][j] * xi * l * m[base + j]
                                back += di[t][j] * -wm * l
                            }
                        }
                        if (src >= 0) { dGated[src][i] += back; dOcc[src][i] += backOcc }
                    }
                }
            }
            // Through each input line's NMDA occupancy, backwards in time.
            val drr = AetherCells.decay(tn.nmdaTauRiseMs).toFloat()
            val ddd = AetherCells.decay(tn.nmdaTauDecayMs).toFloat()
            val alphaDt = (tn.nmdaSaturationPerMs.toDouble() * AetherCells.dtMs()).toFloat()
            for (i in 0 until nIn) {
                var carryS = 0f; var carryX = 0f
                for (t in steps - 1 downTo 0) {
                    val sPrev = if (t > 0) c.occ[t - 1]!![i] else c.occS0[i]
                    val xT = c.occX[t]!![i]
                    var ls = dOcc[t][i] + carryS
                    val raw = sPrev * ddd + alphaDt * xT * (1f - sPrev)
                    if (raw < 0f || raw > 1f) ls = 0f
                    val dx = ls * alphaDt * (1f - sPrev) + carryX
                    if (c.gated[t]!![i] > 0f) dGated[t][i] += dx
                    carryX = dx * drr
                    carryS = ls * (ddd - alphaDt * xT)
                }
            }
            val dInput = SpikeSequence(steps, nIn, 1, 1)
            for (t in 0 until steps) System.arraycopy(dGated[t], 0, dInput[t].data, 0, nIn)
            if (kind.episodic) {
                val fw = (layer as HippocampalIndexLayer).fastWeights.data
                for (t in 0 until steps) for (i in 0 until nIn) {
                    val base = i * n
                    var back = 0f
                    for (j in 0 until n) {
                        val fm = fw[base + j] * m[base + j]
                        if (fm > 0f) back += da[t][j] * fm else if (fm < 0f) back += di[t][j] * -fm
                    }
                    dInput[t].data[i] += back
                }
            }
            return dInput
        }
    }

    /**
     * A region with its excitatory/inhibitory microcircuit (Phase 3) -- `microcircuit_forward`. The
     * layer's excitatory cells and the circuit's PV, SST and VIP interneurons run as one AdEx
     * population. Feed-forward input arrives on magnitudes (Dale: long-range axons are excitatory) at
     * the cells [AetherMicrocircuit.Circuit.ffCol] marks and onto interneurons; inside the region
     * every synapse carries its presynaptic cell's sign, one step away. PV competition replaces
     * k-WTA and the scalar lateral inhibition; attention drives VIP cells, the next area's L5/L6
     * feedback lands on L2/3, L5 and L6. The rest of the brain reads the excitatory cells only.
     *
     * Attached to a [Dense] (which keeps the layer's feed-forward delay histories, as the Python
     * reuses `ff_history`); its own trainable weights are the circuit's column blocks and
     * feed-forward inhibition, with gradients and Adam state here.
     */
    class Micro(val dense: Dense, val mc: AetherMicrocircuit.Circuit, eTypes: List<String>) {
        val layer = dense.layer
        val kind = dense.kind
        val nE = mc.nE
        val n = mc.n
        val nIn = layer.inputSize
        val cell = AetherCells.CellModel(n, mc.types(eTypes),
            if (mc.dendritic.any { it > 0f }) FloatArray(n) { if (it < nE) mc.dendritic[it] else 0f } else null)
        private val dendritic = cell.dendrite != null

        /** The excitatory cells' events and bursts per step of the last pass (the multiplexed code). */
        var lastEvents: Array<FloatArray> = emptyArray()
            private set
        var lastBursts: Array<FloatArray> = emptyArray()
            private set

        /** Lets the last pass's trains go before a new pass allocates its own (see [AetherConnectome.forwardSteps]). */
        fun dropHistory() { lastEvents = emptyArray(); lastBursts = emptyArray() }

        /**
         * Phase 4's burst-dependent plasticity (Payeur et al. 2021): accumulated over passes while
         * [bdspActive] (the connectome's setBurstPlasticity), applied by [applyBurstPlasticity]. The
         * input lines' event bookkeeping and trace, the cells' running burst probability, and the
         * update so far [nIn * nE].
         */
        var bdspActive = false
        /** Phase 10: the circuit's endocannabinoid tone (set by a brain with chemistry). */
        var ecb: AetherChemistry.Endocannabinoids? = null
        val bdspInWindow = FloatArray(nIn)
        val bdspTrace = FloatArray(nIn)
        val bdspP = FloatArray(nE) { AetherTuning.bdspPInit }
        val bdspDelta = AetherStore.floats(nIn * nE)

        /** dw = eta (B - Pbar E) E~_pre on the feed-forward synapses onto two-compartment cells; clears the update. */
        fun applyBurstPlasticity(rate: Float) {
            val w = layer.weights.data; val m = layer.synapticMask.data
            for (i in 0 until nIn) for (j in 0 until nE) {
                val k = i * nE + j
                val eligible = m[k] * mc.ffRow[i] * mc.ffCol[j] * mc.dendritic[j]
                w[k] += rate * bdspDelta[k] * eligible
            }
            bdspDelta.fill(0f)
        }

        /** Feed-forward lines over all [n] cells: interneurons take the median line (`install_microcircuit`). */
        private val lines: List<LineMask>
        init {
            val ff = dense.ffLines
            lines = if (ff.isNullOrEmpty()) listOf(LineMask(0, null, n)) else {
                val sorted = ff.map { it.delay }.sorted()
                val median = sorted[(sorted.size - 1) / 2]
                // The excitatory columns read the line's own mask; the interneurons sit on the median line.
                ff.map { line -> LineMask(line.delay, line.mask, nE, if (line.delay == median) 1f else 0f) }
            }
        }

        val prev = FloatArray(n)
        val rx = FloatArray(n)
        val rs = FloatArray(n)
        /** The region's population activity per step of the last pass (mean spikes over all cells). */
        var lastLfp = FloatArray(0)
            private set
        /** Tests and experiments: keep every cell's spikes and the excitatory cells' conductances. */
        var record = false
        var lastSpikes: Array<FloatArray> = emptyArray()
            private set
        /**
         * [T][3][nE], for the balanced-state measurements: each excitatory cell's whole excitatory
         * drive (AMPA and NMDA through the Mg2+ block, plus its background and feedback drive), its
         * whole inhibitory drive (both GABA-A channels, GABA-B), in the membrane's units
         * (dt / tau_m * g * (E_rev - v)), and its membrane at the start of the step.
         */
        var lastConductance: Array<Array<FloatArray>> = emptyArray()
            private set

        /** The local weights' gradient: their pyramidal-facing synapses learn (see [backward]); the
         * feed-forward inhibition is a fixed physiological total and has none. */
        val recurrentGrad: List<FloatArray> by lazy { mc.recurrent.map { FloatArray(it.size) } }
        /** Allocated by the first gradient step: a brain that never trains by gradient (inference, the
         * biological trainer) never holds them -- three column-sized arrays per column. */
        private val recurrentAdam: List<AdamState> by lazy { mc.recurrent.map { AdamState(it.size) } }
        private var gradientUsed = false

        fun reset() {
            cell.reset(); prev.fill(0f); rx.fill(0f); rs.fill(0f)
            mc.vipDrive = 0f; mc.feedback.fill(0f)
            bdspInWindow.fill(0f); bdspTrace.fill(0f); bdspP.fill(AetherTuning.bdspPInit)
        }

        fun zeroGrad() { if (gradientUsed) for (g in recurrentGrad) g.fill(0f) }

        fun applyGradients(lr: Float) {
            if (!gradientUsed) return                    // no backward pass has run: nothing to apply
            for (k in mc.recurrent.indices) recurrentAdam[k].apply(mc.recurrent[k], FloatStore.wrap(recurrentGrad[k]), lr)
        }

        /** Feed-forward weights [in * n] (`effective_feedforward`): magnitudes (relu: a weight driven
         * below zero is a silent synapse) onto E cells that receive feed-forward input, and the
         * circuit's feed-forward inhibition onto interneurons, in units of [theta]. */
        fun effectiveFeedforward(theta: Float): FloatArray {
            val w = layer.weights.data; val m = layer.synapticMask.data
            val out = FloatArray(nIn * n)
            for (i in 0 until nIn) {
                for (j in 0 until nE) out[i * n + j] = maxOf(w[i * nE + j], 0f) * m[i * nE + j] * mc.ffRow[i] * mc.ffCol[j]
                for (k in 0 until mc.nI) out[i * n + nE + k] = maxOf(mc.ffInhibitory[i * mc.nI + k], 0f) * mc.ffMask[i * mc.nI + k] * theta
            }
            return out
        }

        /** Each column's magnitudes x mask (`prepare`); a recurrent layer's own learned weights replace E->E. */
        private fun prepare(): List<FloatArray> {
            val ee = if (kind.recurrent) (layer as RecurrentLIFCortexLayer).recurrentWeights.data else null
            return mc.columns.mapIndexed { c, col ->
                val m = col.m
                val w = mc.recurrent[c]
                FloatArray(m * m) { k ->
                    val a = k / m; val b = k % m
                    if (ee != null && a < col.nE && b < col.nE) maxOf(ee[col.cells[a] * nE + col.cells[b]], 0f) * col.mask[k]
                    else maxOf(w[k], 0f) * col.mask[k]
                }
            }
        }

        /** Local input from last step's [x] (spikes or occupancy): excitatory, SST and PV/VIP inhibition (`local`). */
        private fun local(x: FloatArray, blocks: List<FloatArray>, exc: FloatArray, slow: FloatArray?, fast: FloatArray?) {
            exc.fill(0f); slow?.fill(0f); fast?.fill(0f)
            for ((c, col) in mc.columns.withIndex()) {
                val mag = blocks[c]; val m = col.m; val cells = col.cells
                for (b in 0 until m) {
                    var e = 0f; var s = 0f; var f = 0f
                    for (a in 0 until col.nE) e += x[cells[a]] * mag[a * m + b]
                    if (slow != null) for (a in col.nE until m) {
                        val xa = x[cells[a]]
                        val sst = col.sst[a - col.nE]
                        s += (xa * sst) * mag[a * m + b]
                        f += (xa * (1f - sst)) * mag[a * m + b]
                    }
                    exc[cells[b]] = e
                    slow?.set(cells[b], s); fast?.set(cells[b], f)
                }
            }
        }

        private class Cache(val steps: Int, val n: Int, val nIn: Int) {
            val gated = arrayOfNulls<FloatArray>(steps)
            val raw = arrayOfNulls<FloatArray>(steps)
            val occ = arrayOfNulls<FloatArray>(steps)
            val occX = arrayOfNulls<FloatArray>(steps)
            var occS0 = FloatArray(nIn)
            var ffHistory: Array<FloatArray> = emptyArray()
            var ffNmdaHistory: Array<FloatArray> = emptyArray()
            var prev0 = FloatArray(n)
            var rs0 = FloatArray(n)
            val v0 = Array(steps) { FloatArray(n) }
            val w0 = Array(steps) { FloatArray(n) }
            val ga = Array(steps) { FloatArray(n) }
            val gnr = Array(steps) { FloatArray(n) }
            val gnd = Array(steps) { FloatArray(n) }
            val gaa = Array(steps) { FloatArray(n) }
            val gbr = Array(steps) { FloatArray(n) }
            val gbd = Array(steps) { FloatArray(n) }
            val gad = Array(steps) { FloatArray(n) }
            val nm = Array(steps) { FloatArray(n) }
            val v3 = Array(steps) { FloatArray(n) }
            val peak = Array(steps) { FloatArray(n) }
            val resting = Array(steps) { BooleanArray(n) }
            val gain = Array(steps) { FloatArray(n) { 1f } }
            val spikes = Array(steps) { FloatArray(n) }      // transmitted (after the silencing mask)
            val recOcc = Array(steps) { FloatArray(n) }
            val recX = Array(steps) { FloatArray(n) }
            var blocks: List<FloatArray> = emptyList()
            var wff = FloatArray(0)
            var theta = 1f
            var recScale = 1f
        }
        private var cache: Cache? = null

        fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
            val tn = AetherTuning
            val steps = inputs.steps
            val raw = Array(steps) { inputs[it].data }
            val hPrior = layer.habituationState.copyOf()
            val gated = if (kind.habituation != HAB_NONE)
                Array(steps) { t -> FloatArray(nIn) { i -> raw[t][i] - hPrior[i] * habituationGain } }
            else Array(steps) { raw[it].copyOf() }
            val c = if (recordGradients) Cache(steps, n, nIn) else null
            cache = c
            if (c != null) {
                c.ffHistory = Array(dense.ffHistory.size) { dense.ffHistory[it].copyOf() }
                c.ffNmdaHistory = Array(dense.ffNmdaHistory.size) { dense.ffNmdaHistory[it].copyOf() }
                c.occS0 = dense.ffNmdaS.copyOf()
                c.prev0 = prev.copyOf(); c.rs0 = rs.copyOf()
                for (t in 0 until steps) { c.gated[t] = gated[t]; c.raw[t] = raw[t] }
            }
            val theta = layer.thresholdVariable
            val wff = effectiveFeedforward(theta)
            val eFF = Array(steps) { FloatArray(n) }
            val wffStore = FloatStore.wrap(wff)
            throughLines(gated, dense.ffHistory, lines, wffStore, null, nIn, n, eFF, null)
            val occ = occupancy(gated, dense.ffNmdaX, dense.ffNmdaS, c?.occX)
            if (c != null) for (t in 0 until steps) c.occ[t] = occ[t]
            val nFF = Array(steps) { FloatArray(n) }
            throughLines(occ, dense.ffNmdaHistory, lines, wffStore, null, nIn, n, nFF, null)
            val anon = Array(steps) { FloatArray(n) }
            if (kind.episodic) {
                val fw = (layer as HippocampalIndexLayer).fastWeights.data
                val m = layer.synapticMask.data
                for (t in 0 until steps) for (i in 0 until nIn) {
                    val x = raw[t][i]
                    if (x == 0f) continue
                    for (j in 0 until nE) anon[t][j] += x * (maxOf(fw[i * nE + j], 0f) * m[i * nE + j])
                }
            }
            val blocks = prepare()
            val recScale = if (kind.recurrent) (layer as RecurrentLIFCortexLayer).recurrentScale else 1f
            if (c != null) { c.blocks = blocks; c.wff = wff; c.recScale = recScale }

            val out = SpikeSequence(steps, nE, 1, 1)
            val margins = Array(steps) { FloatArray(nE) }
            val marginAll = FloatArray(n)
            val facilitating = layer.facilitation
            val u = layer.synapticU.copyOf()
            val xs = layer.synapticX.copyOf()
            val keep = FloatArray(n) { 1f - mc.silence[it] }
            // The circuit's own strengths and drives are in the layer's voltage units (theta).
            val directI = FloatArray(mc.nI) { (mc.iBias[it] + mc.vip[it] * mc.vipDrive) * theta }
            val feedbackAll = FloatArray(nE) { mc.feedback[it] * mc.apical[it] * theta }
            val background = FloatArray(nE) { tn.mcEBias * mc.eBackground[it] * theta }
            // Phase 4: feedback lands on the tuft of the two-compartment pyramids, on the soma of the
            // rest; SST's inhibition of a tuft is scaled by MC_SST_TUFT_GAIN.
            val apical = if (dendritic) FloatArray(n) { if (it < nE) feedbackAll[it] * mc.dendritic[it] else 0f } else null
            val feedback = FloatArray(nE) { feedbackAll[it] * (1f - mc.dendritic[it]) }
            val tuftScale = FloatArray(n) { if (dendritic && it < nE) 1f + (tn.mcSstTuftGain - 1f) * mc.dendritic[it] else 1f }
            val iDend = FloatArray(n)
            val ecbNow = ecb
            val ecbTx = ecbNow?.transmission()
            val dse = FloatArray(if (ecbNow != null) n else 0); val dsi = FloatArray(if (ecbNow != null) n else 0)
            val events = Array(steps) { FloatArray(nE) }
            val bursts = Array(steps) { FloatArray(nE) }
            val bdsp = dendritic && bdspActive
            val traces = if (bdsp) Array(steps) { FloatArray(nIn) } else emptyArray()
            val signal = if (bdsp) Array(steps) { FloatArray(nE) } else emptyArray()
            val dtF = AetherCells.dtMs().toFloat()
            val decayPre = AetherCells.decay(tn.bdspTauPreMs).toFloat()
            val e = FloatArray(n); val nm = FloatArray(n); val a = FloatArray(n)
            val eRec = FloatArray(n); val nRec = FloatArray(n); val iSlow = FloatArray(n); val iFast = FloatArray(n)
            val direct = FloatArray(n)
            val spikes = FloatArray(n)
            val lfp = FloatArray(steps)
            val learning = layer.plastic?.active == true
            val keepFull = record || learning           // inhibitory plasticity reads every cell's spikes
            val full = if (keepFull) Array(steps) { FloatArray(n) } else emptyArray()
            val cond = if (record) Array(steps) { Array(3) { FloatArray(nE) } } else emptyArray()
            for (t in 0 until steps) {
                local(prev, blocks, eRec, iSlow, iFast)
                local(rs, blocks, nRec, null, null)
                for (j in 0 until n) { eRec[j] *= theta; iSlow[j] *= theta; iFast[j] *= theta; nRec[j] *= theta }
                for (j in 0 until n) {
                    e[j] = eFF[t][j] + (if (j < nE) eRec[j] * recScale else eRec[j])
                    nm[j] = nFF[t][j] + (if (j < nE) nRec[j] * recScale else nRec[j])
                    a[j] = anon[t][j]
                }
                if (facilitating) {
                    val dyn = tn.facilitationDynamicGain
                    for (j in 0 until nE) {
                        u[j] = layer.uInc + (u[j] - layer.uInc) * layer.uDecay + layer.uInc * (1f - u[j]) * prev[j]
                        xs[j] = (xs[j] + (1f - xs[j]) * (1f - layer.xRecovery) - (u[j] * xs[j] * prev[j])).coerceIn(0f, 1f)
                        val f = u[j] * xs[j] * dyn
                        e[j] *= f; nm[j] *= f; a[j] *= f
                        if (c != null) c.gain[t][j] = f
                    }
                }
                if (ecbNow != null) {
                    // Phase 10: CB1 suppresses release onto each cell by its own endocannabinoid tone.
                    AetherChemistry.Endocannabinoids.scales(ecbNow.level, ecbTx!!, dse, dsi)
                    for (j in 0 until n) { e[j] *= dse[j]; nm[j] *= dse[j]; a[j] *= dse[j]; iSlow[j] *= dsi[j]; iFast[j] *= dsi[j] }
                }
                for (j in 0 until nE) direct[j] = 0f + layer.biases[j] + background[j] + feedback[j]
                layer.deletion?.let { del -> for (j in 0 until nE) direct[j] -= del[j] }
                for (k in 0 until mc.nI) direct[nE + k] = 0f + directI[k]
                if (kind.noise && layer.noiseStd > 0f) {
                    for (j in 0 until n) direct[j] += (layer.rngForAdex.nextGaussian() * (layer.noiseStd * layer.neuromodNoiseGain)).toFloat()
                }
                if (c != null) {
                    System.arraycopy(cell.v, 0, c.v0[t], 0, n); System.arraycopy(cell.w, 0, c.w0[t], 0, n)
                    System.arraycopy(nm, 0, c.nm[t], 0, n)
                }
                val vStart = if (record) cell.v.copyOf() else null
                for (j in 0 until n) iDend[j] = if (dendritic) iSlow[j] * tuftScale[j] else iSlow[j]
                cell.step(a, null, direct, theta, e, nm, spikes, marginAll, null, iFast, iDend, apical)
                for (j in 0 until nE) { events[t][j] = cell.events[j] * keep[j]; bursts[t][j] = cell.bursts[j] * keep[j] }
                if (bdsp) {
                    val x = raw[t]
                    for (i in 0 until nIn) {
                        bdspInWindow[i] = maxOf(bdspInWindow[i] - dtF, 0f)
                        val inEvent = x[i] * (if (bdspInWindow[i] <= 0f) 1f else 0f)
                        if (x[i] > 0f) bdspInWindow[i] = tn.burstIsiMs
                        bdspTrace[i] = bdspTrace[i] * decayPre + inEvent
                    }
                    System.arraycopy(bdspTrace, 0, traces[t], 0, nIn)
                    for (j in 0 until nE) signal[t][j] = (bursts[t][j] - bdspP[j] * events[t][j]) * mc.dendritic[j]
                }
                for (j in 0 until n) spikes[j] *= keep[j]
                if (c != null) {
                    System.arraycopy(cell.gAmpa, 0, c.ga[t], 0, n); System.arraycopy(cell.gNmdaRise, 0, c.gnr[t], 0, n)
                    System.arraycopy(cell.gNmdaDecay, 0, c.gnd[t], 0, n); System.arraycopy(cell.gGabaA, 0, c.gaa[t], 0, n)
                    System.arraycopy(cell.gGabaBRise, 0, c.gbr[t], 0, n); System.arraycopy(cell.gGabaBDecay, 0, c.gbd[t], 0, n)
                    System.arraycopy(cell.gGabaADend, 0, c.gad[t], 0, n)
                    System.arraycopy(cell.preResetMembrane(), 0, c.v3[t], 0, n); System.arraycopy(cell.peak, 0, c.peak[t], 0, n)
                    System.arraycopy(cell.restingAtStep, 0, c.resting[t], 0, n); System.arraycopy(spikes, 0, c.spikes[t], 0, n)
                }
                System.arraycopy(spikes, 0, prev, 0, n)
                ecbNow?.let { AetherChemistry.Endocannabinoids.update(it.level, spikes) }
                AetherCells.nmdaTrace(rx, rs, spikes)
                if (c != null) { System.arraycopy(rs, 0, c.recOcc[t], 0, n); System.arraycopy(rx, 0, c.recX[t], 0, n) }
                System.arraycopy(spikes, 0, out[t].data, 0, nE)
                System.arraycopy(marginAll, 0, margins[t], 0, nE)
                var sum = 0f
                for (j in 0 until n) sum += spikes[j]
                lfp[t] = sum / n
                if (keepFull) System.arraycopy(spikes, 0, full[t], 0, n)
                if (record) {
                    val dt = AetherCells.dtMs().toFloat()
                    for (j in 0 until nE) {
                        val v0 = vStart!![j]
                        val k = dt / cell.tauM[j]
                        val gN = (maxOf(cell.gNmdaDecay[j] - cell.gNmdaRise[j], 0f) + nm[j] * cell.nmdaGain(j, theta)) *
                            cell.nmdaScale * AetherCells.mgBlock(v0 / theta)
                        val directE = 0f + layer.biases[j] + background[j] + feedback[j]
                        cond[t][0][j] = k * (cell.gAmpa[j] + gN) * (AetherCells.E_AMPA * theta - v0) + directE
                        cond[t][1][j] = k * ((cell.gGabaA[j] + cell.gGabaADend[j]) * (AetherCells.E_GABA_A * theta - v0) +
                            maxOf(cell.gGabaBDecay[j] - cell.gGabaBRise[j], 0f) * (AetherCells.E_GABA_B * theta - v0))
                        cond[t][2][j] = v0
                    }
                }
                if (kind.habituation == HAB_RECURRENT) {
                    val hb = tn.recurrentHabituationBlend; val hd = tn.recurrentHabituationDecay
                    for (k in 0 until nIn) layer.habituationState[k] = layer.habituationState[k] * hb + gated[t][k] * hd
                }
            }
            lastLfp = lfp
            lastEvents = events; lastBursts = bursts
            if (bdsp) {
                for (t in 0 until steps) {
                    val tr = traces[t]; val sg = signal[t]
                    for (i in 0 until nIn) {
                        val x = tr[i]
                        if (x == 0f) continue
                        val base = i * nE
                        for (j in 0 until nE) bdspDelta[base + j] += x * sg[j]
                    }
                }
                val alpha = minOf(steps * dtF / tn.bdspTauAvgMs, 1f)
                for (j in 0 until nE) {
                    var ne = 0f; var nb = 0f
                    for (t in 0 until steps) { ne += events[t][j]; nb += bursts[t][j] }
                    if (ne > 0f) bdspP[j] = bdspP[j] + alpha * (nb / maxOf(ne, 1f) - bdspP[j])
                }
            }
            if (record) { lastSpikes = full; lastConductance = cond }
            if (facilitating) {
                System.arraycopy(u, 0, layer.synapticU, 0, nE)
                System.arraycopy(xs, 0, layer.synapticX, 0, nE)
            }
            System.arraycopy(prev, 0, layer.prevSpikesState, 0, nE)
            if (kind.habituation == HAB_DENSE) {
                val hb = tn.denseHabituationBlend; val hd = tn.denseHabituationDecay
                for (k in 0 until nIn) {
                    var s = 0f
                    for (t in 0 until steps) s += gated[t][k]
                    layer.habituationState[k] = hPrior[k] * hb + (s / steps) * hd
                }
            }
            if (kind.recordMargin) layer.recordMargins(margins)
            if (kind.episodic) {
                val hip = layer as HippocampalIndexLayer
                val fw = hip.fastWeights.data
                val blend = tn.hippocampusFastweightBlend
                val rate = tn.hippocampusFastweightRate
                for (t in 1 until steps) {
                    val pre = raw[t - 1]; val post = out[t].data
                    for (k in 0 until nIn) {
                        val base = k * nE
                        for (j in 0 until nE) fw[base + j] = fw[base + j] * blend + (pre[k] * post[j]) * rate * hip.encodingGate
                    }
                }
            }
            if (c != null) c.theta = theta
            if (learning) {
                // Phase 5: this pass's spikes into plasticity -- the pyramidal cells' for timing,
                // every cell's for the circuit's own synapses.
                val spk = Array(steps) { out[it].data }
                val membrane = Array(steps) { t -> FloatArray(nE) { margins[t][it] + theta } }
                AetherPlasticity.accumulate(layer.plastic!!, raw, spk, theta, membrane, full)
            }
            for (k in 0 until nIn) { var s = 0f; for (t in 0 until steps) s += raw[t][k]; layer.lastInputRate[k] = s / steps }
            for (j in 0 until nE) { var s = 0f; for (t in 0 until steps) s += out[t][j]; layer.lastOutputRate[j] = s / steps }
            layer.recordMeanRate(layer.lastOutputRate.sum() / nE)
            return out
        }

        /**
         * Backpropagation through time for the microcircuit -- what TensorFlow's tape does for
         * `microcircuit_forward`, where the circuit's own spikes feed back as constants of the step
         * (e-prop; exact BPTT through 1 ms pyramidal <-> interneuron loops grows without bound). The
         * membrane, conductances, adaptation, refractory gate and surrogate spike as in
         * [Dense.backward], for the pyramidal cells the loss reads; then the circuit: each column's
         * local weights onto them one step back (excitatory through AMPA and the presynaptic cells'
         * NMDA occupancy, SST through the slow dendritic GABA-A and GABA-B, PV and VIP through
         * perisomatic GABA-A alone), the silencing mask, relu on every magnitude (the circuit's
         * blocks, the feed-forward weights onto the cells that receive them), and the input lines'
         * NMDA occupancy. Held as constants of the step, as in [Dense.backward]: theta and the
         * facilitation gain.
         */
        fun backward(dOutput: SpikeSequence): SpikeSequence {
            val c = cache ?: error("Microcircuit backward needs a forward pass made with AetherAdex.recordGradients on")
            val steps = c.steps
            val tn = AetherTuning
            val dS = Array(steps) { FloatArray(n) }
            if (dOutput.steps == steps) {
                for (t in 0 until steps) System.arraycopy(dOutput[t].data, 0, dS[t], 0, nE)
            } else {
                val k = steps / dOutput.steps
                for (f in 0 until dOutput.steps) for (j in 0 until nE) {
                    var count = 0f
                    for (q in 0 until k) count += c.spikes[f * k + q][j]
                    if (count <= 1f) for (q in 0 until k) dS[f * k + q][j] = dOutput[f][j]
                }
            }
            val theta = c.theta
            val dt = AetherCells.dtMs().toFloat()
            val f = tn.ampaFraction; val fi = tn.gabaAFraction
            val chA = AetherCells.charge(tn.ampaTauMs).toFloat()
            val chN = (AetherCells.charge(tn.nmdaTauDecayMs) - AetherCells.charge(tn.nmdaTauRiseMs)).toFloat()
            val chGa = AetherCells.charge(tn.gabaATauMs).toFloat()
            val chGb = (AetherCells.charge(tn.gabaBTauDecayMs) - AetherCells.charge(tn.gabaBTauRiseMs)).toFloat()
            val bMid = AetherCells.mgBlockAt(AetherCells.V_MID.toDouble()).toFloat()
            val dA = AetherCells.decay(tn.ampaTauMs).toFloat()
            val dNr = AetherCells.decay(tn.nmdaTauRiseMs).toFloat(); val dNd = AetherCells.decay(tn.nmdaTauDecayMs).toFloat()
            val dGa = AetherCells.decay(tn.gabaATauMs).toFloat()
            val dBr = AetherCells.decay(tn.gabaBTauRiseMs).toFloat(); val dBd = AetherCells.decay(tn.gabaBTauDecayMs).toFloat()
            val chGd = AetherCells.charge(tn.gabaADendTauMs).toFloat()
            val dGd = AetherCells.decay(tn.gabaADendTauMs).toFloat()
            val driveE = (AetherCells.E_AMPA - AetherCells.V_MID) * theta
            val driveA = (AetherCells.V_MID - AetherCells.E_GABA_A) * theta
            val driveB = (AetherCells.V_MID - AetherCells.E_GABA_B) * theta
            val eRev = AetherCells.E_AMPA * theta; val aRev = AetherCells.E_GABA_A * theta; val bRev = AetherCells.E_GABA_B * theta
            val sigma = cell.nmdaScale
            val keep = FloatArray(n) { 1f - mc.silence[it] }

            val lv = FloatArray(n); val lw = FloatArray(n)
            val lga = FloatArray(n); val lgnr = FloatArray(n); val lgnd = FloatArray(n)
            val lgaa = FloatArray(n); val lgbr = FloatArray(n); val lgbd = FloatArray(n); val lgad = FloatArray(n)
            val de = Array(steps) { FloatArray(n) }; val da = Array(steps) { FloatArray(n) }
            val di = Array(steps) { FloatArray(n) }; val dif = Array(steps) { FloatArray(n) }
            val dnm = Array(steps) { FloatArray(n) }
            val rAlpha = (tn.nmdaSaturationPerMs.toDouble() * AetherCells.dtMs()).toFloat()
            val rec = layer as? RecurrentLIFCortexLayer
            val ee = if (kind.recurrent) rec!!.recurrentWeights.data else null
            val eeGrad = if (kind.recurrent) rec!!.recurrentWeightGrad.data else null
            val w = layer.weights.data; val m = layer.synapticMask.data

            for (t in steps - 1 downTo 0) {
                for (j in 0 until n) {
                    val resting = c.resting[t][j]
                    val v3 = c.v3[t][j]
                    // The cell's own spike (before the silencing mask) resets it; the transmitted one is s * keep.
                    val sCell = if (keep[j] > 0f) c.spikes[t][j] / keep[j] else
                        (if (!resting && SurrogateSpike.forward(v3, c.peak[t][j]) > 0f) 1f else 0f)
                    val reset = cell.vReset[j] * theta
                    // The transmitted spike reaches the loss only directly: the circuit's own spikes
                    // feed back as constants of the step (e-prop), as in the Python.
                    val ds = dS[t][j] * keep[j] + lv[j] * (reset - v3) + lw[j] * cell.b[j] * cell.adaptationScale * theta
                    val g = if (resting) 0f else SurrogateSpike.grad(v3, c.peak[t][j])
                    val dv3 = lv[j] * (1f - sCell) + ds * g
                    val dl = cell.delta[j] * theta
                    val clipped = v3 <= bRev || v3 >= cell.vPeak[j] * theta + dl
                    val cw = dt / cell.tauW[j]
                    val dv1 = (if (clipped || resting) 0f else dv3) + lw[j] * cw * cell.a[j] * cell.adaptationScale
                    var lw0 = lw[j] * (1f - cw)
                    val v0 = c.v0[t][j]; val cm = dt / cell.tauM[j]
                    val baseN = c.gnd[t][j] - c.gnr[t][j]
                    val gNt = (maxOf(baseN, 0f) + c.nm[t][j] * cell.nmdaGain(j, theta)) * sigma
                    val bv = AetherCells.mgBlock(v0 / theta)
                    val dB = bv * (1f - bv) * 0.062f * AetherCells.THETA_MV / theta
                    // A two-compartment cell's soma does not see SST's channels (they inhibit its tuft).
                    val somatic = 1f - (cell.dendrite?.get(j) ?: 0f)
                    val baseB = c.gbd[t][j] - c.gbr[t][j]
                    val gB = maxOf(baseB, 0f) * somatic
                    val x = (v0 - theta) / dl
                    val expd = if (x < 20f) kotlin.math.exp(x) else 0f
                    val ga = c.ga[t][j]; val gA = c.gaa[t][j] + c.gad[t][j] * somatic
                    val gNe = gNt * bv
                    val gTotal = 1f + ga + gNe + gA + gB
                    val spikeTerm = dl * kotlin.math.exp(minOf(x, 20f))
                    val vInf = (ga * eRev + gNe * eRev + gA * aRev + gB * bRev + spikeTerm - c.w0[t][j]) / gTotal
                    val relax = kotlin.math.exp(-cm * gTotal)
                    val gap = v0 - vInf
                    fun perConductance(eK: Float, beta: Float) = dv1 * beta * ((1f - relax) * (eK - vInf) / gTotal - gap * relax * cm)
                    val dgTotalDv0 = gNt * dB
                    val dInfDv0 = (gNt * dB * eRev + expd - vInf * dgTotalDv0) / gTotal
                    lv[j] = dv1 * (relax + (1f - relax) * dInfDv0 - gap * relax * cm * dgTotalDv0)
                    lw0 += -dv1 * (1f - relax) / gTotal
                    lw[j] = lw0
                    val aGa = perConductance(eRev, 1f) + dA * lga[j]
                    val dgN = perConductance(eRev, bv) * sigma
                    val aGnd = (if (baseN > 0f) dgN else 0f) + dNd * lgnd[j]
                    val aGnr = (if (baseN > 0f) -dgN else 0f) + dNr * lgnr[j]
                    // Both GABA-A channels act through one reversal; each carries its own decay.
                    val dgA = perConductance(aRev, 1f)
                    val aGaa = dgA + dGa * lgaa[j]
                    val aGad = dgA * somatic + dGd * lgad[j]
                    val dgB = perConductance(bRev, 1f) * somatic
                    val aGbd = (if (baseB > 0f) dgB else 0f) + dBd * lgbd[j]
                    val aGbr = (if (baseB > 0f) -dgB else 0f) + dBr * lgbr[j]
                    lga[j] = aGa; lgnd[j] = aGnd; lgnr[j] = aGnr; lgaa[j] = aGaa; lgbd[j] = aGbd; lgbr[j] = aGbr; lgad[j] = aGad
                    val cA = (f * cell.tauM[j]) / (chA * driveE)
                    val cN = ((1f - f) * cell.tauM[j]) / ((chN * driveE) * bMid)
                    val cGd = (fi * cell.tauM[j]) / (chGd * driveA)
                    val cGb = ((1f - fi) * cell.tauM[j]) / (chGb * driveB)
                    val gain = c.gain[t][j]
                    de[t][j] = aGa * cA * gain
                    da[t][j] = (aGa * cA + (aGnr + aGnd) * cN) * gain
                    di[t][j] = aGad * cGd + (aGbr + aGbd) * cGb
                    dif[t][j] = aGaa * (cell.tauM[j] / (chGa * driveA))
                    dnm[t][j] = dgN * cell.nmdaGain(j, theta) * gain
                    if (j < nE) layer.biasGrad[j] += dv1
                }
                // The local circuit's weights: step t read last step's spikes and occupancy (as
                // constants), through magnitudes in units of theta.
                val prevS = if (t > 0) c.spikes[t - 1] else c.prev0
                val prevO = if (t > 0) c.recOcc[t - 1] else c.rs0
                for ((ci, col) in mc.columns.withIndex()) {
                    val mm = col.m; val cells = col.cells
                    val wBlock = mc.recurrent[ci]; val gBlock = recurrentGrad[ci].also { gradientUsed = true }
                    for (a in 0 until mm) {
                        val pa = cells[a]
                        val p = prevS[pa]; val o = prevO[pa]
                        if (p == 0f && o == 0f) continue
                        val excitatory = a < col.nE
                        val sst = if (excitatory) 0f else col.sst[a - col.nE]
                        for (b in 0 until mm) {
                            val k = a * mm + b
                            if (col.mask[k] == 0f) continue
                            val pb = cells[b]
                            val gMag = if (excitatory) {
                                val sc = if (pb < nE) c.recScale else 1f
                                (p * (de[t][pb] * sc) + o * (dnm[t][pb] * sc)) * theta
                            } else p * (di[t][pb] * sst + dif[t][pb] * (1f - sst)) * theta
                            if (ee != null && excitatory && b < col.nE) {
                                val idx = pa * nE + pb
                                eeGrad!![idx] += gMag * col.mask[k] * step(ee[idx])
                            } else {
                                gBlock[k] += gMag * col.mask[k] * step(wBlock[k])
                            }
                        }
                    }
                }
            }

            // Feed-forward: magnitudes onto the receiving cells and onto interneurons, behind their lines.
            val wg = layer.weightGrad.data
            val dGated = Array(steps) { FloatArray(nIn) }
            val dOcc = Array(steps) { FloatArray(nIn) }
            val depth = c.ffHistory.size
            val wff = c.wff
            for (lm in lines) {
                for (t in 0 until steps) {
                    val src = t - lm.delay
                    val xv = if (src >= 0) c.gated[src]!! else c.ffHistory[depth + src]
                    val ov = if (src >= 0) c.occ[src]!! else c.ffNmdaHistory[depth + src]
                    for (i in 0 until nIn) {
                        val xi = xv[i]; val oi = ov[i]
                        val base = i * n
                        var back = 0f; var backOcc = 0f
                        // Pyramidal cells only: the interneurons' adjoints are zero, since their
                        // spikes reach the loss only through the (detached) local circuit.
                        for (j in 0 until nE) {
                            val l = lm.at(i, j)
                            if (l == 0f) continue
                            val g = (de[t][j] * xi + dnm[t][j] * oi) * l
                            wg[i * nE + j] += g * m[i * nE + j] * mc.ffRow[i] * mc.ffCol[j] * step(w[i * nE + j])
                            back += de[t][j] * (wff[base + j] * l)
                            backOcc += dnm[t][j] * (wff[base + j] * l)
                        }
                        if (src >= 0) { dGated[src][i] += back; dOcc[src][i] += backOcc }
                    }
                }
            }
            // Through each input line's NMDA occupancy, backwards in time.
            for (i in 0 until nIn) {
                var carryS = 0f; var carryX = 0f
                for (t in steps - 1 downTo 0) {
                    val sPrev = if (t > 0) c.occ[t - 1]!![i] else c.occS0[i]
                    val xT = c.occX[t]!![i]
                    var ls = dOcc[t][i] + carryS
                    val rawS = sPrev * dNd + rAlpha * xT * (1f - sPrev)
                    if (rawS < 0f || rawS > 1f) ls = 0f
                    val dx = ls * rAlpha * (1f - sPrev) + carryX
                    if (c.gated[t]!![i] > 0f) dGated[t][i] += dx
                    carryX = dx * dNr
                    carryS = ls * (dNd - rAlpha * xT)
                }
            }
            val dInput = SpikeSequence(steps, nIn, 1, 1)
            for (t in 0 until steps) System.arraycopy(dGated[t], 0, dInput[t].data, 0, nIn)
            if (kind.episodic) {
                val fw = (layer as HippocampalIndexLayer).fastWeights.data
                for (t in 0 until steps) for (i in 0 until nIn) {
                    var back = 0f
                    for (j in 0 until nE) back += da[t][j] * (maxOf(fw[i * nE + j], 0f) * m[i * nE + j])
                    dInput[t].data[i] += back
                }
            }
            return dInput
        }

        /** relu's derivative: a silent synapse (weight at or below zero) passes no gradient. */
        private fun step(x: Float) = if (x > 0f) 1f else 0f
    }

    /** Mean over channels of a channel-major [c][plane] frame: one map [plane]. */
    internal fun channelMean(x: FloatArray, channels: Int, plane: Int): FloatArray {
        val out = FloatArray(plane)
        for (c in 0 until channels) for (k in 0 until plane) out[k] += x[c * plane + k]
        for (k in 0 until plane) out[k] /= channels
        return out
    }

    /**
     * The fast-spiking basket cells of a retinotopic area (`SpatialPV`): INTERNEURON_RATIO x their L4
     * share as many PV feature maps as excitatory ones, at every location. They pool the excitatory
     * cells' activity over the 3x3 neighbourhood and inhibit it back -- the pyramidal-PV loop that
     * makes gamma (PING; Buzsaki & Wang 2012) in place of the old scalar blur inhibition.
     */
    class SpatialPV(val outH: Int, val outW: Int, filters: Int) {
        val n = maxOf(1, Math.rint(filters * AetherTuning.interneuronRatio.toDouble() *
            AetherMicrocircuit.SUBTYPE_FRACTIONS.getValue(AetherMicrocircuit.L4)[AetherMicrocircuit.PV]).toInt())
        private val plane = outH * outW
        val cell = AetherCells.CellModel(n * plane, List(n * plane) { "FS" })
        val prev = FloatArray(n * plane)
        /** Experimental access: 1 silences every PV map. */
        var silenced = 0f
        private val spikes = FloatArray(n * plane)
        private val margin = FloatArray(n * plane)

        fun reset() { cell.reset(); prev.fill(0f) }

        private fun pool(map: FloatArray): FloatArray {
            val f = SpatialFrame(1, outH, outW)
            System.arraycopy(map, 0, f.data, 0, plane)
            return AetherConv.avgPool3x3Same(f).data
        }

        /**
         * One step: [ePrev] the excitatory cells' last spikes [filters][plane], [ffMean] this step's
         * feed-forward drive averaged over filters. Returns the inhibition [plane] onto every
         * excitatory map (`i_pv`), from the PV spikes of the step before.
         */
        fun step(ePrev: FloatArray, ffMean: FloatArray, filters: Int, theta: Float): FloatArray {
            val t = AetherTuning
            val localE = pool(channelMean(ePrev, filters, plane))
            val localPv = pool(channelMean(prev, n, plane))
            // Strengths in the layer's voltage units (theta), as in the dense microcircuit.
            val pvStrength = AetherMicrocircuit.I_STRENGTH[AetherMicrocircuit.PV].toFloat()
            val iPv = FloatArray(plane) { t.mcIeTotal * pvStrength * localPv[it] * theta }
            val ffToPv = AetherMicrocircuit.FF_TO_I[AetherMicrocircuit.PV].toFloat()
            val pvE = FloatArray(n * plane) { k -> 0f + t.mcEiTotal * localE[k % plane] * theta + ffToPv * ffMean[k % plane] }
            val pvI = FloatArray(n * plane) { k -> 0f + t.mcIiTotal * pvStrength * localPv[k % plane] * theta }
            val direct = FloatArray(n * plane) { 0f + t.mcPvBias * theta }
            cell.step(pvE, null, direct, theta, null, null, spikes, margin, iFast = pvI)
            for (k in prev.indices) prev[k] = spikes[k] * (1f - silenced)
            return iPv
        }
    }

    /** Drops the oldest row of a delay buffer and appends [row]. */
    internal fun shift(buffer: Array<FloatArray>, row: FloatArray) {
        if (buffer.isEmpty()) return
        val oldest = buffer[0]
        for (k in 0 until buffer.size - 1) buffer[k] = buffer[k + 1]
        System.arraycopy(row, 0, oldest, 0, row.size)
        buffer[buffer.size - 1] = oldest
    }

    /** A convolutional (or transposed) layer made AdEx (`spatial_forward`). */
    class Spatial(val inC: Int, val inH: Int, val inW: Int, val filters: Int, val outH: Int, val outW: Int,
                  types: List<String>) {
        val cell = AetherCells.CellModel(filters * outH * outW, types)
        val nmdaX = FloatArray(inC * inH * inW)
        val nmdaS = FloatArray(inC * inH * inW)
        /** Phase 3: Dale's principle on the kernel (non-negative magnitudes; no inhibitory half). */
        var dale = false
        /** Phase 3: the area's PV feature maps, in place of the scalar blur inhibition. */
        var pv: SpatialPV? = null
        fun reset() { cell.reset(); nmdaX.fill(0f); nmdaS.fill(0f); pv?.reset() }

        /** Splits a (masked) weight tensor by sign, or under [dale] keeps its non-negative part (`_split`). */
        fun split(weights: FloatArray, mask: FloatArray): Pair<FloatArray, FloatArray> {
            val e = FloatArray(weights.size); val i = FloatArray(weights.size)
            for (k in weights.indices) {
                val wm = weights[k] * mask[k]
                if (dale) e[k] = maxOf(wm, 0f) else if (wm > 0f) e[k] = wm else if (wm < 0f) i[k] = -wm
            }
            return e to i
        }

        fun conv(layer: ConvLIFCortexLayer, inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
            val tn = AetherTuning
            val steps = inputs.steps
            val (we, wi) = split(layer.weights, layer.synapticMask)
            val zeroBias = FloatArray(filters)
            // Each step's gated input, made when that step runs, against the habituation the pass
            // started with -- exactly what precomputing them all did, without a second full-size
            // copy of the input (V1's is 600 pictures of 3 x 128 x 128 a pass).
            val h0 = layer.habituationState.data.copyOf()
            val gate = SpatialFrame(inC, inH, inW)
            val gatedAt = { t: Int ->
                val g = gate.data; val x = inputs[t].data
                for (k in g.indices) g[k] = x[k] * (1f - h0[k] * habituationGain)
                gate
            }
            if (steps > 0) { layer.lastGatedInput.copyFrom(gatedAt(0)); layer.lastRawInput.copyFrom(inputs[0]) }
            return run(steps, gatedAt, { g -> AetherConv.conv2dSame(g, we, zeroBias, layer.kernel, filters, layer.stride, outH, outW) },
                { g -> AetherConv.conv2dSame(g, wi, zeroBias, layer.kernel, filters, layer.stride, outH, outW) },
                layer.biases, layer.noiseStd, layer.thresholdVariable, tn.convBlurWeight,
                if (layer.facilitation) Triple(layer.synapticU, layer.synapticX, Triple(layer.uInc, layer.uDecay, layer.xRecovery)) else null,
                habituation = { t ->
                    val hb = tn.convHabituationBlend; val hd = tn.convHabituationDecay
                    val hn = tn.convHabituationNoise.toDouble()
                    val h = layer.habituationState.data
                    for (k in h.indices) {
                        val jitter = if (hn > 0.0) (layer.rngForAdex.nextGaussian() * hn).toFloat() else 0f
                        h[k] = (h[k] * hb + (gate.data[k] + jitter) * hd).coerceIn(0f, 1f)   // step t's, still in the frame
                    }
                }, rng = layer.rngForAdex).also { out ->
                layer.plastic?.takeIf { it.active }?.let { pl ->
                    AetherPlasticity.accumulateSpatial(pl, Array(steps) { inputs[it].data }, Array(steps) { out[it].data })
                }
                val inPlane = inH * inW; val outPlane = outH * outW
                for (c in 0 until inC) {
                    var s = 0f
                    for (t in 0 until steps) { var a = 0f; for (k in 0 until inPlane) a += inputs[t].data[c * inPlane + k]; s += a / inPlane }
                    layer.lastInRates[c] = s / steps
                }
                for (f in 0 until filters) {
                    var s = 0f
                    for (t in 0 until steps) { var a = 0f; for (k in 0 until outPlane) a += out[t].data[f * outPlane + k]; s += a / outPlane }
                    layer.lastOutRates[f] = s / steps
                }
            }
        }

        fun deconv(layer: DeconvLIFCortexLayer, inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
            val steps = inputs.steps
            val (we, wi) = split(layer.weights, layer.synapticMask)
            val zeroBias = FloatArray(filters)
            val h0 = layer.habituationState.data.copyOf()
            val gate = SpatialFrame(inC, inH, inW)
            val gatedAt = { t: Int ->
                val g = gate.data; val x = inputs[t].data
                for (k in g.indices) g[k] = x[k] - h0[k] * habituationGain
                gate
            }
            return run(steps, gatedAt, { g -> AetherConv.conv2dTransposeSame(g, we, zeroBias, layer.kernel, filters, layer.stride, outH, outW) },
                { g -> AetherConv.conv2dTransposeSame(g, wi, zeroBias, layer.kernel, filters, layer.stride, outH, outW) },
                layer.biases, layer.noiseStd, layer.thresholdVariable, AetherTuning.deconvBlurWeight, null, habituation = null,
                rng = layer.rngForAdex)
        }

        private fun run(steps: Int, gatedAt: (Int) -> SpatialFrame,
                        convE: (SpatialFrame) -> SpatialFrame, convI: (SpatialFrame) -> SpatialFrame,
                        biases: FloatArray, noiseStd: Float, theta: Float, blurWeight: Float,
                        facilitation: Triple<SpatialFrame, SpatialFrame, Triple<Float, Float, Float>>?,
                        habituation: ((Int) -> Unit)?, rng: java.util.Random): SpikeSequence {
            val size = filters * outH * outW
            val plane = outH * outW
            val out = SpikeSequence(steps, filters, outH, outW)
            // Occupancy of every input element, step by step (one frame, not one per step: V1's input
            // is 3 x 128 x 128), then through the excitatory kernel.
            val spikesIn = FloatArray(nmdaX.size)
            val occFrame = SpatialFrame(inC, inH, inW)
            // Under Dale the inhibitory kernel is all zeros: no convolution needed.
            val noInhibition = SpatialFrame(filters, outH, outW)
            var prev = SpatialFrame(filters, outH, outW)
            val direct = FloatArray(size)
            val margin = FloatArray(size)
            val spikes = FloatArray(size)
            val maps = pv
            val iPv = if (maps != null) FloatArray(size) else null
            for (t in 0 until steps) {
                val g = gatedAt(t)
                val e = convE(g).data
                val i = if (dale) noInhibition.data else convI(g).data
                for (k in spikesIn.indices) spikesIn[k] = max(g.data[k], 0f)
                AetherCells.nmdaTrace(nmdaX, nmdaS, spikesIn)
                System.arraycopy(nmdaS, 0, occFrame.data, 0, nmdaS.size)
                val nm = convE(occFrame).data
                // The thalamic drive at each location, before facilitation, reaches the PV maps too.
                val ffMean = if (maps != null) channelMean(e, filters, plane) else null
                if (facilitation != null) {
                    val (uF, xF, c) = facilitation
                    val (uInc, uDecay, xRec) = c
                    val dyn = AetherTuning.facilitationDynamicGain
                    for (k in 0 until size) {
                        val p = prev.data[k]
                        uF.data[k] = uInc + (uF.data[k] - uInc) * uDecay + uInc * (1f - uF.data[k]) * p
                        xF.data[k] = (xF.data[k] + (1f - xF.data[k]) * (1f - xRec) - (uF.data[k] * xF.data[k] * p)).coerceIn(0f, 1f)
                        val f = uF.data[k] * xF.data[k] * dyn
                        e[k] *= f; i[k] *= f; nm[k] *= f
                    }
                }
                for (k in 0 until size) direct[k] = 0f + biases[k / plane]
                if (noiseStd > 0f) for (k in 0 until size) direct[k] += (rng.nextGaussian() * noiseStd).toFloat()
                if (maps == null) {
                    val blur = AetherConv.avgPool3x3Same(prev)
                    for (k in 0 until size) direct[k] -= blur.data[k] * blurWeight
                } else {
                    // Pyramidal cells excite the PV maps around them; the maps inhibit them back.
                    val localPv = maps.step(prev.data, ffMean!!, filters, theta)
                    for (k in 0 until size) iPv!![k] = localPv[k % plane]
                }
                cell.step(null, i, direct, theta, e, nm, spikes, margin, iFast = iPv)
                System.arraycopy(spikes, 0, out[t].data, 0, size)
                prev = out[t]
                habituation?.invoke(t)
            }
            return out
        }
    }
}
