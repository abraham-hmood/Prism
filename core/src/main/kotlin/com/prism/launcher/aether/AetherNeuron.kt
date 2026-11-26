package com.prism.launcher.aether

import java.util.Random
import kotlin.math.abs

/**
 * Ported from AetherCortex's `core/neuron.py`. Batch dimension dropped throughout (the original
 * only ever runs batch=1; Nora makes the same simplification for the same reason). Every spike
 * layer keeps two independent learning paths, both real:
 *
 *  - STDP (`applyStdp`/`updateHebbianTrace`/`prune`/`grow`) -- local, dopamine-modulated, no
 *    gradient tape. This is `--biotrain`, the default.
 *  - backprop (`backward`/`zeroGrad`/`applyGradients`) -- BPTT through the true differentiable
 *    path: the leaky membrane recurrence (`beta`), the surrogate-gradient spike nonlinearity,
 *    and (where present) the coupling from one timestep's spikes into the next timestep's
 *    lateral-inhibition and hyperpolarization terms. `t_state` (the dynamic threshold), noise,
 *    clipping edges, habituation and short-term-facilitation (`u`/`x`) are treated as detached
 *    constants during backward -- not a simplification of convenience: the source's own
 *    `surrogate_spike` custom gradient explicitly returns `None` for the threshold argument
 *    (`core/functions.py`), which already cuts `t_state`'s gradient path in the original TF
 *    graph. Detaching it here reproduces that, rather than working around it.
 */
interface AetherLayer {
    fun forward(inputs: SpikeSequence, habituationGain: Float = 0.85f): SpikeSequence
    fun resetState()
    fun updateHebbianTrace()
    fun applyStdp(learningRate: Float = 1e-4f, decay: Float = 1e-5f, metabolicTax: Float = 0f, dopamine: Float = 1f)
    fun prune(threshold: Float = 0.005f): Int
    fun grow(threshold: Float = 0.1f): Int
    fun backward(dOutput: SpikeSequence): SpikeSequence
    fun zeroGrad()
    fun applyGradients(lr: Float)
}

open class LIFCortexLayer(
    val inputSize: Int,
    val numNeurons: Int,
    val beta: Float = 0.9f,
    val threshold: Float = 1.0f,
    var noiseStd: Float = 0.01f,
    initStddev: Float = 0.1f,
    var persistence: Float = 1.0f,
    val facilitation: Boolean = false,
    protected val rng: Random = Random(),
    /** How many neurons in [wtaBand] may fire per step; 0 disables competition entirely.
     * See AetherTextCoding.kWinnerTakeAll. */
    val wtaK: Int = 0,
    /** (lo, hi) slice of output neurons that compete. Defaults to all of them. */
    val wtaBand: Pair<Int, Int>? = null,
    /** How fast firing fatigue wears off per step; null = `DENSE_THRESHOLD_DECAY`. Broca passes its
     * own (`BROCA_THRESHOLD_DECAY`) -- see `LIFCortexLayer.threshold_decay` in the source. */
    thresholdDecay: Float? = null
) : AetherLayer {

    private val wtaLo = wtaBand?.first ?: 0
    private val wtaHi = wtaBand?.second ?: numNeurons
    private val stepThreshold = FloatArray(numNeurons)

    // The membrane dynamics' constants, read from AetherTuning (config/constants.py) -- the dense
    // layer's own, overridden by the recurrent layer with its RECURRENT_* set, exactly as the source
    // reads C.DENSE_* in LIFCortexLayer and C.RECURRENT_* in RecurrentLIFCortexLayer.
    open val uDecay get() = AetherTuning.facilitationUDecayDense
    open val xRecovery get() = AetherTuning.facilitationXRecovery
    open val uInc get() = AetherTuning.facilitationUIncrement
    open val inhibitionGain get() = AetherTuning.denseLateralInhibition
    open val hyperpolarizationScale get() = AetherTuning.denseResetMultiplier
    open val fatigueGrowth get() = AetherTuning.denseThresholdJump
    open val thresholdDecay: Float = thresholdDecay ?: AetherTuning.denseThresholdDecay
    /** Membrane clip; the recurrent layer has none (see the source), so it overrides with infinity. */
    open val membraneClip get() = AetherTuning.denseMembraneClip

    /**
     * Competitive queuing's DELETION input (`deletion` in the source): a per-neuron current
     * subtracted from every timestep's drive, set by the caller just before [forward] and cleared
     * after. Null = none.
     */
    var deletion: FloatArray? = null

    /**
     * Per output neuron: 1 = learns by reward-modulated STDP, 0 = governed by another rule (Broca's
     * articulatory band, calibrated by the cerebellar delta rule) -- `stdp_gate` in the source.
     */
    val stdpGate = FloatArray(numNeurons) { 1f }

    /** How far each neuron's membrane sat above its threshold at each step of the last forward,
     * recorded after the reset -- `last_membrane_margin` in the source. */
    var marginTrace: Array<FloatArray> = emptyArray()
        protected set

    /** Phase 2: when set, this layer is an AdEx layer and [forward] runs [AetherAdex.Dense]. */
    var adex: AetherAdex.Dense? = null

    /** Phase 5: this layer's synaptic plasticity (timing into eligibility; [AetherPlasticity]). */
    var plastic: AetherPlasticity.Synapses? = null

    /** The layer's random source, for the AdEx path's noise. */
    internal val rngForAdex: Random get() = rng

    internal fun recordMargins(m: Array<FloatArray>) { marginTrace = m }

    /** Lets the last pass's margins go before a new pass allocates its own (see [AetherConnectome.forwardSteps]). */
    internal fun dropMargins() { marginTrace = emptyArray() }
    internal fun recordMeanRate(r: Float) { meanOutputRate = r }

    var thresholdVariable = threshold

    /**
     * Tonic norepinephrine's exploration (`neuromod_noise_gain` in the source): a multiplier on the
     * synaptic jitter, set by the connectome from [AetherNeuromodulation]. 1 = unmodulated.
     */
    var neuromodNoiseGain = 1f

    val weights = Matrix.randomNormal(inputSize, numNeurons, initStddev, rng)
    val biases = FloatArray(numNeurons)
    val synapticMask = Matrix(inputSize, numNeurons).apply { fill(1f) }
    val hebbianTrace = Matrix(inputSize, numNeurons)
    val permanence = Matrix(inputSize, numNeurons)

    /** Release probability. Starts at the RESTING value [uInc], never at zero: `u` multiplies the
     * synaptic current, so a zeroed u means no current, which means no spike, which means the
     * spike-driven increment below can never fire -- silence becomes an absorbing state and the
     * layer is dead forever. See [updateShortTermPlasticity]. */
    val synapticU = FloatArray(numNeurons) { uInc }
    val synapticX = FloatArray(numNeurons) { 1f }
    /** Persists across forward() calls exactly like [vMem]/[tState]/[synapticU]. Inference drives
     * this brain ONE step per call, so a call-local previous-spike vector would restart at zero
     * every step and the facilitation increment could never fire. */
    val prevSpikesState = FloatArray(numNeurons)
    val vMem = FloatArray(numNeurons)
    val tState = FloatArray(numNeurons) { threshold }
    val habituationState = FloatArray(inputSize)

    var lastInputRate = FloatArray(inputSize)
    var lastOutputRate = FloatArray(numNeurons)

    /**
     * The mean firing rate of the last forward, over neurons and steps (`mean_output_rate`) --
     * what homeostasis regulates on. Recorded by this class's and the recurrent forward only; a
     * subclass that overrides forward leaves it at 0, as in the source.
     */
    var meanOutputRate = 0f
        protected set

    val weightGrad = Matrix(inputSize, numNeurons)
    val biasGrad = FloatArray(numNeurons)
    private val weightAdam = AdamState(inputSize * numNeurons)
    private val biasAdam = AdamState(numNeurons)

    // Backward cache from the most recent forward() call.
    protected var cSteps = 0
    protected lateinit var cGatedInputs: Array<FloatArray>   // [t][inputSize]
    protected lateinit var cVMemInhib: Array<FloatArray>     // [t][numNeurons] -- pre-spike, post-inhibition
    protected lateinit var cTStateAtStep: Array<FloatArray>  // [t][numNeurons]
    protected lateinit var cSpikes: Array<FloatArray>        // [t][numNeurons]
    protected lateinit var cUAtStep: Array<FloatArray>       // [t][numNeurons] (facilitation gain, detached)
    protected lateinit var cSaturated: Array<BooleanArray>   // [t][numNeurons] -- clip saturation

    /**
     * The graded, pre-spike membrane potential of the most recent forward pass, or null before one.
     *
     * WHY THE DECODER NEEDS THIS AND NOT THE SPIKES. A spike train is binary, so every firing
     * neuron holds the identical value -- ranking it returns the tie-break of whatever sort was
     * used rather than anything the network computed. The membrane is what the competition was
     * actually decided on, and reading a word out of a slot is a ranking problem.
     *
     * It is the same array the backward pass caches, exposed rather than copied: the decoder reads
     * it immediately after the forward call and before anything else can overwrite it.
     */
    fun evidenceTrace(): Array<FloatArray>? =
        if (::cVMemInhib.isInitialized && cSteps > 0) cVMemInhib else null

    override fun resetState() {
        vMem.fill(0f); tState.fill(threshold); habituationState.fill(0f)
        synapticU.fill(uInc); synapticX.fill(1f)
        prevSpikesState.fill(0f)
        adex?.reset()
    }

    /**
     * One step of Tsodyks-Markram short-term plasticity, shared by every layer type here.
     *
     * `u` FACILITATES (each spike raises release probability) and `x` DEPRESSES (each spike drains
     * the vesicle pool). Synaptic gain is the PRODUCT `u * x`, so the two oppose each other and a
     * hot synapse throttles itself -- this is the seizure brake, and it is graded and
     * self-releasing rather than a controller that can oscillate.
     *
     * Both halves were previously wrong in ways that cancelled out only while the network was
     * dead. `u` relaxed toward zero instead of toward its resting value [uInc], making silence an
     * absorbing state. `x` used `x*xRecovery + (1-x) - depletion`, which collapses to
     * `1 - x*(1-xRecovery) - depletion` and so refilled the pool to ~0.98 in a SINGLE step no
     * matter how depleted it just got -- depression could never accumulate, leaving facilitation
     * to amplify unopposed. `x` was also computed and then never applied to the current at all.
     *
     * Returns the gain multiplier `u * x` for this step.
     */
    protected fun updateShortTermPlasticity(u: FloatArray, x: FloatArray, prevSpikes: FloatArray, j: Int): Float {
        u[j] = uInc + (u[j] - uInc) * uDecay + uInc * (1f - u[j]) * prevSpikes[j]
        x[j] = (x[j] + (1f - x[j]) * (1f - xRecovery) - u[j] * x[j] * prevSpikes[j]).coerceIn(0f, 1f)
        return u[j] * x[j]
    }

    /**
     * Scratch for the per-timestep synaptic currents, reused across forward passes.
     *
     * Held rather than allocated because training calls [forward] in a tight loop and this is
     * [steps] x numNeurons floats each time. Grown, never shrunk: the step count is a property of
     * the encoder and barely varies, so this settles after the first call.
     */
    private var currentsScratch: Array<FloatArray> = emptyArray()

    private fun currentsBuffer(steps: Int): Array<FloatArray> {
        if (currentsScratch.size < steps) {
            currentsScratch = Array(steps) { FloatArray(numNeurons) }
        }
        return currentsScratch
    }

    override fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
        adex?.let { return it.forward(inputs, habituationGain) }
        val steps = inputs.steps
        cSteps = steps
        cGatedInputs = Array(steps) { FloatArray(inputSize) }
        cVMemInhib = Array(steps) { FloatArray(numNeurons) }
        cTStateAtStep = Array(steps) { FloatArray(numNeurons) }
        cSpikes = Array(steps) { FloatArray(numNeurons) }
        cUAtStep = Array(steps) { FloatArray(numNeurons) }
        cSaturated = Array(steps) { BooleanArray(numNeurons) }

        val out = SpikeSequence(steps, numNeurons, 1, 1)
        val gatedSum = FloatArray(inputSize)
        var density = 0.0
        for (t in 0 until steps) {
            val frame = inputs[t]
            val gated = cGatedInputs[t]
            for (i in 0 until inputSize) {
                gated[i] = frame[i] - habituationState[i] * habituationGain
                density += abs(gated[i]).toDouble()
                gatedSum[i] += gated[i]
            }
        }
        density /= (steps.toLong() * inputSize)
        val active = density >= AetherTuning.denseDarkInputSkip

        var prevSpikes = prevSpikesState.copyOf()
        val u = synapticU.copyOf()
        val x = synapticX.copyOf()
        val gainAtStep = FloatArray(numNeurons)
        val margins = Array(steps) { FloatArray(numNeurons) }

        // Every timestep's synaptic current, computed in ONE pass over the weights.
        //
        // The membrane dynamics below are strictly sequential -- a spike at t changes the
        // threshold, the plasticity gain and the inhibition at t+1 -- but the synaptic sums are
        // not: sum(i) gated[t][i] * w[i][j] * mask[i][j] depends only on the inputs, and every
        // one of those inputs is already known (cGatedInputs was filled for all t above). So the
        // sums come out of the sequential loop entirely, which turns 16 matrix-vector products
        // into one matrix-matrix product.
        //
        // THAT IS THE DIFFERENCE BETWEEN MEMORY-BOUND AND COMPUTE-BOUND, and it is the whole
        // reason to do it. The weight matrix is 4 MB at the default geometry and the mask is
        // another 4 MB; neither fits in cache, so a per-timestep mat-vec streamed 128 MB from RAM
        // per forward pass and spent its time waiting. Here each weight row is read once, used
        // for all [steps] timesteps while it sits in L1, and never read again.
        //
        // STILL BIT-IDENTICAL. Each output accumulates over ascending i from the same starting
        // value it started from before -- biases[j] when there is no facilitation, 0 when there
        // is, because the facilitating branch scales the sum before adding the bias and so must
        // not have the bias inside it. Only the order outputs are visited changed.
        val currents: Array<FloatArray>? = if (!active) null else {
            val buffer = currentsBuffer(steps)
            for (t in 0 until steps) {
                if (facilitation) {
                    java.util.Arrays.fill(buffer[t], 0f)
                } else {
                    System.arraycopy(biases, 0, buffer[t], 0, numNeurons)
                }
            }
            val w = weights.data
            val mask = synapticMask.data
            for (i in 0 until inputSize) {
                val base = i * numNeurons
                for (t in 0 until steps) {
                    val g = cGatedInputs[t][i]
                    // A zero input skips its row. See the exception note on [forward].
                    if (g == 0f) continue
                    val row = buffer[t]
                    for (j in 0 until numNeurons) row[j] += g * w[base + j] * mask[base + j]
                }
            }
            buffer
        }

        for (t in 0 until steps) {
            val gated = cGatedInputs[t]

            if (facilitation) {
                for (j in 0 until numNeurons) gainAtStep[j] = updateShortTermPlasticity(u, x, prevSpikes, j)
            }
            // Caches the full gain multiplier (u * x), not u alone, so the backward pass below
            // differentiates through exactly the scale the forward pass applied.
            System.arraycopy(gainAtStep, 0, cUAtStep[t], 0, numNeurons)

            val current: FloatArray
            if (currents == null) {
                // A dark input: a facilitating layer still gets its bias, a plain one gets NOTHING
                // -- the source's projections stay at their zero initialiser, bias included.
                current = FloatArray(numNeurons)
                if (facilitation) System.arraycopy(biases, 0, current, 0, numNeurons)
            } else {
                current = currents[t]
                if (facilitation) {
                    val dyn = AetherTuning.facilitationDynamicGain
                    for (j in 0 until numNeurons) {
                        current[j] = current[j] * (gainAtStep[j] * dyn) + biases[j]
                    }
                }
            }
            deletion?.let { d -> for (j in 0 until numNeurons) current[j] -= d[j] }

            if (noiseStd > 0f) for (j in 0 until numNeurons) current[j] += (rng.nextGaussian() * noiseStd * neuromodNoiseGain).toFloat()

            val clip = membraneClip
            for (j in 0 until numNeurons) {
                val leaked = beta * vMem[j] + current[j]
                val clipped = leaked.coerceIn(-clip, clip)
                cSaturated[t][j] = clipped != leaked
                vMem[j] = clipped
            }

            // Lateral inhibition from the PREVIOUS STEP OF THIS CALL -- none at t = 0, as in the
            // source, which reads it off this call's own spike train.
            val inhibition = if (t == 0) 0f else out[t - 1].data.average().toFloat() * inhibitionGain
            for (j in 0 until numNeurons) vMem[j] -= inhibition
            System.arraycopy(vMem, 0, cVMemInhib[t], 0, numNeurons)
            System.arraycopy(tState, 0, cTStateAtStep[t], 0, numNeurons)

            // Competition, then spiking. Fatigue still tracks the neuron's OWN tState, not the
            // transient competitive threshold -- losing a race should not fatigue a neuron the
            // way actually firing does.
            val thr = if (wtaK > 0)
                AetherTextCoding.kWinnerTakeAll(vMem, tState, wtaK, wtaLo, wtaHi, stepThreshold)
            else tState
            val spikes = out[t]
            for (j in 0 until numNeurons) {
                val s = SurrogateSpike.forward(vMem[j], thr[j])
                spikes[j] = s
                cSpikes[t][j] = s
                vMem[j] -= tState[j] * s * hyperpolarizationScale
                tState[j] += s * fatigueGrowth
                tState[j] = thresholdVariable + (tState[j] - thresholdVariable) * thresholdDecay
                margins[t][j] = vMem[j] - tState[j]
            }
            prevSpikes = spikes.data
        }
        marginTrace = margins

        System.arraycopy(u, 0, synapticU, 0, numNeurons)
        System.arraycopy(x, 0, synapticX, 0, numNeurons)
        System.arraycopy(prevSpikes, 0, prevSpikesState, 0, numNeurons)

        val hb = AetherTuning.denseHabituationBlend; val hd = AetherTuning.denseHabituationDecay
        for (i in 0 until inputSize) habituationState[i] = habituationState[i] * hb + (gatedSum[i] / steps) * hd

        for (i in 0 until inputSize) {
            var s = 0f
            for (t in 0 until steps) s += inputs[t][i]
            lastInputRate[i] = s / steps
        }
        for (j in 0 until numNeurons) {
            var s = 0f
            for (t in 0 until steps) s += out[t][j]
            lastOutputRate[j] = s / steps
        }
        meanOutputRate = lastOutputRate.sum() / numNeurons

        return out
    }

    override fun backward(dOutput: SpikeSequence): SpikeSequence {
        adex?.let { return it.backward(dOutput) }
        val steps = cSteps
        val dInput = SpikeSequence(steps, inputSize, 1, 1)
        val dVMemPostNext = FloatArray(numNeurons)   // dL/dVMemPost[t], carried from processing t+1
        val dSpikeFromInhibNext = FloatArray(numNeurons) // dL/dVMemInhib[t+1] broadcast into dSpike[t] via inhibition

        for (t in steps - 1 downTo 0) {
            val totalDSpike = FloatArray(numNeurons)
            for (j in 0 until numNeurons) totalDSpike[j] = dOutput[t][j] + dSpikeFromInhibNext[j]

            val dVMemInhib = FloatArray(numNeurons)
            for (j in 0 until numNeurons) {
                // vMemPost[t] = vMemInhib[t] - tState*spikes*C
                dVMemInhib[j] += dVMemPostNext[j]
                totalDSpike[j] += dVMemPostNext[j] * (-cTStateAtStep[t][j] * hyperpolarizationScale)
                // spikes[t] = surrogateSpike(vMemInhib[t], tState[t])
                dVMemInhib[j] += totalDSpike[j] * SurrogateSpike.grad(cVMemInhib[t][j], cTStateAtStep[t][j])
            }

            // inhibition[t] = mean(prevSpikes) * gain -- broadcasts into every neuron's dSpike at t-1
            val meanContribution = dVMemInhib.sum() * (-inhibitionGain / numNeurons)
            for (j in 0 until numNeurons) dSpikeFromInhibNext[j] = meanContribution

            // vMemInhib[t] = vMemClipped[t] (inhibition subtraction has gradient 1 into the clipped value)
            val dVMemLeak = FloatArray(numNeurons)
            for (j in 0 until numNeurons) dVMemLeak[j] = if (cSaturated[t][j]) 0f else dVMemInhib[j]

            // vMemLeak[t] = beta*vMemPost[t-1] + current[t]
            for (j in 0 until numNeurons) dVMemPostNext[j] = dVMemLeak[j] * beta
            val dCurrent = dVMemLeak

            val gated = cGatedInputs[t]
            val dGated = dInput[t]
            if (!facilitation) {
                for (j in 0 until numNeurons) {
                    val g = dCurrent[j]
                    if (g == 0f) continue
                    biasGrad[j] += g
                    for (i in 0 until inputSize) {
                        weightGrad[i, j] = weightGrad[i, j] + gated[i] * g
                        dGated[i] = dGated[i] + g * weights[i, j]
                    }
                }
            } else {
                for (j in 0 until numNeurons) {
                    val g = dCurrent[j]
                    if (g == 0f) continue
                    biasGrad[j] += g
                    val scale = cUAtStep[t][j] * 2f
                    val gs = g * scale
                    for (i in 0 until inputSize) {
                        weightGrad[i, j] = weightGrad[i, j] + gated[i] * gs
                        dGated[i] = dGated[i] + gs * weights[i, j]
                    }
                }
            }
        }
        return dInput
    }

    override fun zeroGrad() { weightGrad.zero(); biasGrad.fill(0f); adex?.micro?.zeroGrad() }

    override fun applyGradients(lr: Float) {
        weightAdam.apply(weights.data, weightGrad.data, lr)
        biasAdam.apply(biases, biasGrad, lr)
        adex?.micro?.applyGradients(lr)
    }

    override fun updateHebbianTrace() {
        for (i in 0 until inputSize) for (j in 0 until numNeurons) {
            hebbianTrace[i, j] = hebbianTrace[i, j] + lastInputRate[i] * lastOutputRate[j]
        }
    }

    override fun applyStdp(learningRate: Float, decay: Float, metabolicTax: Float, dopamine: Float) {
        val t = AetherTuning
        val rewardLr = learningRate * dopamine
        for (i in 0 until inputSize) {
            for (j in 0 until numNeurons) {
                val w = weights[i, j]
                val effectiveLr = rewardLr * signf(w)
                val plasticityMask = if (permanence[i, j] < t.permanenceFreeze) 1f else 0f
                val tagProtection = if (hebbianTrace[i, j] > t.hebbianTagThreshold) t.hebbianProtectFactor else 0f
                val actualDecay = (decay + metabolicTax * t.metabolicTaxDecayMult) * persistence * (1f - tagProtection)
                val delta = effectiveLr * hebbianTrace[i, j] - actualDecay * w
                // stdp_gate zeroes both terms for neurons under another plasticity rule.
                weights[i, j] = w + delta * synapticMask[i, j] * plasticityMask * stdpGate[j]

                val myelinGrowth = if (dopamine > t.myelinDopamineThreshold) hebbianTrace[i, j] * t.myelinGrowthRateDense else 0f
                val forgetting = if (dopamine < t.forgetDopamineThreshold) t.forgetRateDense else 0f
                permanence[i, j] = (permanence[i, j] * (1f - forgetting) + myelinGrowth).coerceIn(0f, 1f)
            }
        }
        val budget = t.homeostaticWeightBudgetDense
        for (j in 0 until numNeurons) {
            if (stdpGate[j] <= 0f) continue   // gated neurons are left to whatever rule owns them
            var total = 0f
            for (i in 0 until inputSize) total += abs(weights[i, j])
            val scale = if (total > budget) budget / (total + 1e-6f) else 1f
            if (scale != 1f) for (i in 0 until inputSize) weights[i, j] = weights[i, j] * scale
        }
    }

    override fun prune(threshold: Float): Int {
        var count = 0
        for (i in 0 until inputSize) for (j in 0 until numNeurons) {
            val weak = abs(weights[i, j]) < threshold
            val locked = permanence[i, j] > AetherTuning.permanenceLock
            if (weak && !locked && synapticMask[i, j] != 0f) { synapticMask[i, j] = 0f; count++ }
        }
        return count
    }

    override fun grow(threshold: Float): Int {
        var count = 0
        for (i in 0 until inputSize) for (j in 0 until numNeurons) {
            if (hebbianTrace[i, j] > threshold && synapticMask[i, j] == 0f) { synapticMask[i, j] = 1f; count++ }
        }
        hebbianTrace.zero()
        return count
    }

    open fun getVariableCount(): Int = weights.data.size + biases.size
}

/** Biological approximation of retinotopy via restricted spatial receptive fields (`core/neuron.py::ConvLIFCortexLayer`). */
class ConvLIFCortexLayer(
    val inC: Int, val inH: Int, val inW: Int,
    val filters: Int, val kernel: Int, val stride: Int = 1,
    val beta: Float = 0.9f, val threshold: Float = 1.0f,
    var noiseStd: Float = 0.01f, initStddev: Float = 0.1f,
    var persistence: Float = 1.0f, val facilitation: Boolean = false,
    private val rng: Random = Random()
) : AetherLayer {

    val outH = inH / stride
    val outW = inW / stride

    var thresholdVariable = threshold

    /** Phase 2: when set, this layer is an AdEx layer and [forward] runs [AetherAdex.Spatial]. */
var adex: AetherAdex.Spatial? = null

    /** Phase 5: the kernel's synaptic plasticity, shared over positions ([AetherPlasticity.Spatial]). */
    var plastic: AetherPlasticity.Spatial? = null
    internal val rngForAdex: Random get() = rng
    val uDecay get() = AetherTuning.facilitationUDecayConv
    val xRecovery get() = AetherTuning.facilitationXRecovery
    val uInc get() = AetherTuning.facilitationUIncrement

    val weights = FloatArray(kernel * kernel * inC * filters).also {
        for (i in it.indices) it[i] = (rng.nextGaussian() * initStddev).toFloat()
    }
    val biases = FloatArray(filters)
    val synapticMask = FloatArray(weights.size) { 1f }
    val hebbianTrace = FloatArray(weights.size)
    val permanence = FloatArray(weights.size)

    /** Resting release probability, never zero -- see LIFCortexLayer.synapticU for why. */
    val synapticU = SpatialFrame(filters, outH, outW).apply { fill(uInc) }
    val synapticX = SpatialFrame(filters, outH, outW).apply { fill(1f) }
    /** Persists across forward() calls -- see LIFCortexLayer.prevSpikesState. */
    val prevSpikesState = SpatialFrame(filters, outH, outW)
    val vMem = SpatialFrame(filters, outH, outW)
    val tState = SpatialFrame(filters, outH, outW).apply { fill(threshold) }
    val habituationState = SpatialFrame(inC, inH, inW)

    var lastGatedInput = SpatialFrame(inC, inH, inW)
    var lastRawInput = SpatialFrame(inC, inH, inW)
    /** Per input channel and per filter, as the source keeps them (`last_in_rate`, `last_out_rate`). */
    val lastInRates = FloatArray(inC)
    val lastOutRates = FloatArray(filters)
    /** Their means, for the homeostatic loop and telemetry. */
    val lastInRate: Float get() = lastInRates.average().toFloat()
    val lastOutRate: Float get() = lastOutRates.average().toFloat()

    val weightGrad = FloatArray(weights.size)
    val biasGrad = FloatArray(filters)
    private val weightAdam = AdamState(weights.size)
    private val biasAdam = AdamState(filters)

    private var cSteps = 0
    private lateinit var cGated: Array<SpatialFrame>
    private lateinit var cVMemInhib: Array<SpatialFrame>
    private lateinit var cSpikes: Array<SpatialFrame>
    private lateinit var cSaturated: Array<BooleanArray>

    override fun resetState() {
        vMem.zero(); tState.fill(threshold); habituationState.zero()
        // The source reset these nowhere, leaving stale synaptic state across resets.
        synapticU.fill(uInc); synapticX.fill(1f); prevSpikesState.zero()
        adex?.reset()
    }

    override fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
        adex?.let { return it.conv(this, inputs, habituationGain) }
        val steps = inputs.steps
        cSteps = steps
        cGated = Array(steps) { SpatialFrame(inC, inH, inW) }
        cVMemInhib = Array(steps) { SpatialFrame(filters, outH, outW) }
        cSpikes = Array(steps) { SpatialFrame(filters, outH, outW) }
        cSaturated = Array(steps) { BooleanArray(filters * outH * outW) }

        val out = SpikeSequence(steps, filters, outH, outW)
        val inSum = FloatArray(inC); val outSum = FloatArray(filters)

        for (t in 0 until steps) {
            val frame = inputs[t]
            val gated = cGated[t]
            for (i in frame.data.indices) gated.data[i] = frame.data[i] * (1f - habituationState.data[i] * habituationGain)
        }
        lastGatedInput.copyFrom(cGated[0]); lastRawInput.copyFrom(inputs[0])

        var prevSpikes = SpatialFrame(filters, outH, outW).apply { copyFrom(prevSpikesState) }
        for (t in 0 until steps) {
            val gated = cGated[t]
            val conv = AetherConv.conv2dSame(gated, weights, biases, kernel, filters, stride, outH, outW)

            if (facilitation) {
                // u facilitates toward a resting baseline, x depresses and refills slowly, and the
                // gain is their PRODUCT -- see LIFCortexLayer.updateShortTermPlasticity for the
                // full rationale (duplicated rather than shared because this layer's state is a
                // SpatialFrame, not a FloatArray).
                for (i in synapticU.data.indices) {
                    val u = synapticU.data[i]
                    synapticU.data[i] = uInc + (u - uInc) * uDecay + uInc * (1f - u) * prevSpikes.data[i]
                    val x = synapticX.data[i]
                    synapticX.data[i] = (x + (1f - x) * (1f - xRecovery) -
                        synapticU.data[i] * x * prevSpikes.data[i]).coerceIn(0f, 1f)
                }
                val dyn = AetherTuning.facilitationDynamicGain
                for (i in conv.data.indices) conv.data[i] *= (synapticU.data[i] * synapticX.data[i] * dyn)
            }

            if (noiseStd > 0f) for (i in conv.data.indices) conv.data[i] += (rng.nextGaussian() * noiseStd).toFloat()

            // No membrane clip on the spatial layers -- the source has none.
            for (i in vMem.data.indices) {
                vMem.data[i] = beta * vMem.data[i] + conv.data[i]
                cSaturated[t][i] = false
            }

            if (t > 0) {
                val blur = AetherConv.avgPool3x3Same(prevSpikes)
                val bw = AetherTuning.convBlurWeight
                for (i in vMem.data.indices) vMem.data[i] -= blur.data[i] * bw
            }
            cVMemInhib[t].copyFrom(vMem)

            val reset = AetherTuning.convResetMultiplier; val jump = AetherTuning.convThresholdJump
            val tDecay = AetherTuning.convThresholdDecay
            val spikes = out[t]
            for (i in vMem.data.indices) {
                val s = SurrogateSpike.forward(vMem.data[i], tState.data[i])
                spikes.data[i] = s
                cSpikes[t].data[i] = s
                vMem.data[i] -= tState.data[i] * s * reset
                tState.data[i] += s * jump
                tState.data[i] = thresholdVariable + (tState.data[i] - thresholdVariable) * tDecay
            }
            prevSpikes = spikes

            // Retinal persistence, per step, with independent jitter per element as in the source.
            val hb = AetherTuning.convHabituationBlend; val hd = AetherTuning.convHabituationDecay
            val hn = AetherTuning.convHabituationNoise.toDouble()
            for (i in habituationState.data.indices) {
                val jitter = if (hn > 0.0) (rng.nextGaussian() * hn).toFloat() else 0f
                habituationState.data[i] = (habituationState.data[i] * hb + (gated.data[i] + jitter) * hd).coerceIn(0f, 1f)
            }

            // Per channel (raw input) and per filter (spikes), as the source records them.
            val inPlane = inH * inW
            for (c in 0 until inC) { var a = 0f; for (k in 0 until inPlane) a += inputs[t].data[c * inPlane + k]; inSum[c] += a / inPlane }
            val outPlane = outH * outW
            for (f in 0 until filters) { var a = 0f; for (k in 0 until outPlane) a += spikes.data[f * outPlane + k]; outSum[f] += a / outPlane }
        }
        prevSpikesState.copyFrom(prevSpikes)
        for (c in 0 until inC) lastInRates[c] = inSum[c] / steps
        for (f in 0 until filters) lastOutRates[f] = outSum[f] / steps
        return out
    }

    override fun backward(dOutput: SpikeSequence): SpikeSequence {
        // Per-timestep conv gradient only -- the cross-timestep membrane recurrence for spatial
        // layers is not backpropagated (documented scope limitation: see AetherNeuron.kt header).
        // Still a real, correctly-signed gradient through weights -> conv -> spike at each step.
        val dInput = SpikeSequence(cSteps, inC, inH, inW)
        for (t in 0 until cSteps) {
            val dSpike = dOutput[t]
            val dVMemInhib = SpatialFrame(filters, outH, outW)
            for (i in dVMemInhib.data.indices) {
                dVMemInhib.data[i] = dSpike.data[i] * SurrogateSpike.grad(cVMemInhib[t].data[i], tState.data[i])
            }
            val dConv = SpatialFrame(filters, outH, outW)
            for (i in dConv.data.indices) dConv.data[i] = if (cSaturated[t][i]) 0f else dVMemInhib.data[i]

            AetherConv.conv2dSameWeightGrad(cGated[t], dConv, weightGrad, biasGrad, kernel, stride)
            val dGated = AetherConv.conv2dSameInputGrad(dConv, weights, kernel, inC, stride, inH, inW)
            for (i in dGated.data.indices) dInput[t].data[i] = dGated.data[i]
        }
        return dInput
    }

    override fun zeroGrad() { weightGrad.fill(0f); biasGrad.fill(0f) }
    override fun applyGradients(lr: Float) {
        weightAdam.apply(weights, weightGrad, lr)
        biasAdam.apply(biases, biasGrad, lr)
    }

    override fun updateHebbianTrace() {
        // Ported faithfully: the source broadcasts a single in/out-rate outer product across
        // every kernel tap uniformly (core/neuron.py ConvLIFCortexLayer.update_hebbian_trace),
        // not a true per-tap spatial correlation.
        // The [inC, filters] outer product of the per-channel rates, tiled over every kernel tap.
        for (tap in 0 until kernel * kernel) for (ic in 0 until inC) {
            val base = (tap * inC + ic) * filters
            for (oc in 0 until filters) hebbianTrace[base + oc] += lastInRates[ic] * lastOutRates[oc]
        }
    }

    override fun applyStdp(learningRate: Float, decay: Float, metabolicTax: Float, dopamine: Float) {
        val rewardLr = learningRate * dopamine
        val tn = AetherTuning
        val actualDecay = decay + metabolicTax * tn.metabolicTaxDecayMult
        for (i in weights.indices) {
            val delta = rewardLr * hebbianTrace[i] - actualDecay * weights[i]
            weights[i] += delta * synapticMask[i]
            val myelinGrowth = if (dopamine > tn.myelinDopamineThreshold) hebbianTrace[i] * tn.myelinGrowthRateConv else 0f
            val forgetting = if (dopamine < tn.forgetDopamineThreshold) tn.forgetRateConv else 0f
            permanence[i] = (permanence[i] * (1f - forgetting) + myelinGrowth).coerceIn(0f, 1f)
        }
        // Homeostatic scaling per filter (budget 15.0), summed over kh*kw*inC for that filter.
        for (oc in 0 until filters) {
            var total = 0f
            for (ky in 0 until kernel) for (kx in 0 until kernel) for (ic in 0 until inC) {
                total += abs(weights[((ky * kernel + kx) * inC + ic) * filters + oc])
            }
            val budget = tn.homeostaticWeightBudgetConv
            val scale = if (total > budget) budget / (total + 1e-6f) else 1f
            if (scale != 1f) {
                for (ky in 0 until kernel) for (kx in 0 until kernel) for (ic in 0 until inC) {
                    val idx = ((ky * kernel + kx) * inC + ic) * filters + oc
                    weights[idx] *= scale
                }
            }
        }
    }

    override fun prune(threshold: Float): Int {
        var count = 0
        for (i in weights.indices) {
            val weak = abs(weights[i]) < threshold
            val locked = permanence[i] > AetherTuning.permanenceLock
            if (weak && !locked && synapticMask[i] != 0f) { synapticMask[i] = 0f; count++ }
        }
        return count
    }

    override fun grow(threshold: Float): Int {
        var count = 0
        for (i in weights.indices) if (hebbianTrace[i] > threshold && synapticMask[i] == 0f) { synapticMask[i] = 1f; count++ }
        hebbianTrace.fill(0f)
        return count
    }
}

/** Biological top-down attention: [LIFCortexLayer] plus a recurrent weight matrix feeding the previous step's spikes back in (`core/neuron.py::RecurrentLIFCortexLayer`). */
open class RecurrentLIFCortexLayer(
    inputSize: Int, numNeurons: Int,
    beta: Float = 0.9f, threshold: Float = 1.0f,
    noiseStd: Float = 0.01f, initStddev: Float = 0.1f,
    facilitation: Boolean = false, rng: Random = Random()
) : LIFCortexLayer(inputSize, numNeurons, beta, threshold, noiseStd, initStddev, 1.0f, facilitation, rng) {

    override val inhibitionGain get() = AetherTuning.recurrentLateralInhibition
    override val hyperpolarizationScale get() = AetherTuning.recurrentResetMultiplier
    override val fatigueGrowth get() = AetherTuning.recurrentThresholdJump
    override val thresholdDecay get() = AetherTuning.recurrentThresholdDecay
    override val membraneClip get() = Float.POSITIVE_INFINITY

    val recurrentWeights = Matrix.randomNormal(numNeurons, numNeurons, initStddev, rng)

    /**
     * Acetylcholine's suppression of RECURRENT drive (`recurrent_scale` in the source; see
     * [AetherNeuromodulation]): a multiplier on the recurrent sum only, set before each forward by
     * the connectome. 1 = unmodulated, and at 1 every product below is bit-identical to before.
     */
    var recurrentScale = 1f

    /** The scale the last forward actually used, for backward -- the connectome may move it between. */
    private var lastRecurrentScale = 1f
    val recurrentMask = Matrix(numNeurons, numNeurons).apply { fill(1f) }
    val recurrentHebbianTrace = Matrix(numNeurons, numNeurons)
    val recurrentPermanence = Matrix(numNeurons, numNeurons)

    internal val recurrentWeightGrad = Matrix(numNeurons, numNeurons)
    private val recurrentAdam = AdamState(numNeurons * numNeurons)

    private var rSteps = 0
    private lateinit var rPrevSpikesAtStep: Array<FloatArray> // [t] = spikes[t-1] (or persisted state for t=0)

    // prevSpikesState (and its reset) now live in LIFCortexLayer -- every layer type needs the
    // same cross-call spike persistence, not just this one.

    override fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
        adex?.let { return it.forward(inputs, habituationGain) }
        val steps = inputs.steps
        rSteps = steps
        cSteps = steps
        cGatedInputs = Array(steps) { FloatArray(inputSize) }
        cVMemInhib = Array(steps) { FloatArray(numNeurons) }
        cTStateAtStep = Array(steps) { FloatArray(numNeurons) }
        cSpikes = Array(steps) { FloatArray(numNeurons) }
        cUAtStep = Array(steps) { FloatArray(numNeurons) }
        cSaturated = Array(steps) { BooleanArray(numNeurons) }
        rPrevSpikesAtStep = Array(steps) { FloatArray(numNeurons) }

        val out = SpikeSequence(steps, numNeurons, 1, 1)
        val gatedSum = FloatArray(inputSize)
        for (t in 0 until steps) {
            val frame = inputs[t]
            val gated = cGatedInputs[t]
            for (i in 0 until inputSize) {
                gated[i] = frame[i] - habituationState[i] * habituationGain
                gatedSum[i] += gated[i]
            }
        }

        var prevSpikes = prevSpikesState.copyOf()
        val u = synapticU.copyOf()
        val x = synapticX.copyOf()

        // The feed-forward and recurrent sums, kept in SEPARATE accumulators because the arithmetic
        // requires it: the original wrote `(ff + rec)`, which rounds once after each sum is complete,
        // and a single shared accumulator would interleave the two sets of terms and round elsewhere.
        // Hoisted out of the timestep loop rather than allocated per step.
        val ffSum = FloatArray(numNeurons)
        val recSum = FloatArray(numNeurons)

        for (t in 0 until steps) {
            System.arraycopy(prevSpikes, 0, rPrevSpikesAtStep[t], 0, numNeurons)
            val gated = cGatedInputs[t]

            if (facilitation) {
                for (j in 0 until numNeurons) cUAtStep[t][j] = updateShortTermPlasticity(u, x, prevSpikes, j)
            }

            val current = FloatArray(numNeurons)
            run {
                // Input-major, for the reason set out at length on LIFCortexLayer.forward: these
                // matrices are row-major [input][neuron], so walking the neuron index innermost reads
                // one row contiguously and vectorizes, where the previous neuron-outermost form
                // strided a whole row per element and missed cache on nearly every weight. Measured
                // at 18x on a 1024x1024 layer. Bit-identical -- each output still accumulates over
                // ascending input index from the same starting value -- and a zero input skips its
                // row, with the IEEE exception that carries named on that same method.
                java.util.Arrays.fill(ffSum, 0f)
                java.util.Arrays.fill(recSum, 0f)

                val w = weights.data
                val wm = synapticMask.data
                for (i in 0 until inputSize) {
                    val g = gated[i]
                    if (g == 0f) continue
                    val base = i * numNeurons
                    for (j in 0 until numNeurons) ffSum[j] += g * w[base + j] * wm[base + j]
                }

                val rw = recurrentWeights.data
                val rm = recurrentMask.data
                for (k in 0 until numNeurons) {
                    val p = prevSpikes[k]
                    if (p == 0f) continue
                    val base = k * numNeurons
                    for (j in 0 until numNeurons) recSum[j] += p * rw[base + j] * rm[base + j]
                }

                val rs = recurrentScale
                lastRecurrentScale = rs
                if (facilitation) {
                    val gain = cUAtStep[t]
                    val dyn = AetherTuning.facilitationDynamicGain
                    for (j in 0 until numNeurons) current[j] = (ffSum[j] + recSum[j] * rs) * (gain[j] * dyn) + biases[j]
                } else {
                    for (j in 0 until numNeurons) current[j] = ffSum[j] + recSum[j] * rs + biases[j]
                }
            }

            if (noiseStd > 0f) for (j in 0 until numNeurons) current[j] += (rng.nextGaussian() * noiseStd * neuromodNoiseGain).toFloat()

            val clip = membraneClip
            for (j in 0 until numNeurons) {
                val leaked = beta * vMem[j] + current[j]
                val clipped = leaked.coerceIn(-clip, clip)
                cSaturated[t][j] = clipped != leaked
                vMem[j] = clipped
            }

            val inhibition = prevSpikes.average().toFloat() * inhibitionGain
            for (j in 0 until numNeurons) vMem[j] -= inhibition
            System.arraycopy(vMem, 0, cVMemInhib[t], 0, numNeurons)
            System.arraycopy(tState, 0, cTStateAtStep[t], 0, numNeurons)

            val spikes = out[t]
            for (j in 0 until numNeurons) {
                val s = SurrogateSpike.forward(vMem[j], tState[j])
                spikes[j] = s
                cSpikes[t][j] = s
                vMem[j] -= tState[j] * s * hyperpolarizationScale
                tState[j] += s * fatigueGrowth
                tState[j] = thresholdVariable + (tState[j] - thresholdVariable) * thresholdDecay
            }
            prevSpikes = spikes.data

            // Per step, the source's running average of sensory input.
            val stepInput = gated
            val hb = AetherTuning.recurrentHabituationBlend; val hd = AetherTuning.recurrentHabituationDecay
            for (i in 0 until inputSize) habituationState[i] = habituationState[i] * hb + stepInput[i] * hd
        }

        System.arraycopy(prevSpikes, 0, prevSpikesState, 0, numNeurons)
        System.arraycopy(u, 0, synapticU, 0, numNeurons)
        System.arraycopy(x, 0, synapticX, 0, numNeurons)

        for (i in 0 until inputSize) {
            var s = 0f
            for (t in 0 until steps) s += inputs[t][i]
            lastInputRate[i] = s / steps
        }
        for (j in 0 until numNeurons) {
            var s = 0f
            for (t in 0 until steps) s += out[t][j]
            lastOutputRate[j] = s / steps
        }
        meanOutputRate = lastOutputRate.sum() / numNeurons
        return out
    }

    /** Feedforward gradient via super.backward's math, plus the recurrent-weight path -- kept as one pass since both share the same per-step dSpike/dVMem derivation. */
    override fun backward(dOutput: SpikeSequence): SpikeSequence {
        adex?.let { return it.backward(dOutput) }
        val steps = rSteps
        val dInput = SpikeSequence(steps, inputSize, 1, 1)
        val dVMemPostNext = FloatArray(numNeurons)
        val dSpikeFromInhibNext = FloatArray(numNeurons)
        val dRecInputNext = FloatArray(numNeurons) // dL/dPrevSpikes[t] via recurrent path at t+1, added to dSpike[t]

        for (t in steps - 1 downTo 0) {
            val totalDSpike = FloatArray(numNeurons)
            for (j in 0 until numNeurons) totalDSpike[j] = dOutput[t][j] + dSpikeFromInhibNext[j] + dRecInputNext[j]

            val dVMemInhib = FloatArray(numNeurons)
            for (j in 0 until numNeurons) {
                dVMemInhib[j] += dVMemPostNext[j]
                totalDSpike[j] += dVMemPostNext[j] * (-cTStateAtStep[t][j] * hyperpolarizationScale)
                dVMemInhib[j] += totalDSpike[j] * SurrogateSpike.grad(cVMemInhib[t][j], cTStateAtStep[t][j])
            }

            val meanContribution = dVMemInhib.sum() * (-inhibitionGain / numNeurons)
            for (j in 0 until numNeurons) dSpikeFromInhibNext[j] = meanContribution

            val dVMemLeak = FloatArray(numNeurons)
            for (j in 0 until numNeurons) dVMemLeak[j] = if (cSaturated[t][j]) 0f else dVMemInhib[j]
            for (j in 0 until numNeurons) dVMemPostNext[j] = dVMemLeak[j] * beta

            val dCurrent = dVMemLeak
            val scale = FloatArray(numNeurons) { if (facilitation) cUAtStep[t][it] * 2f else 1f }

            val gated = cGatedInputs[t]
            val dGated = dInput[t]
            val prevSpikesAtT = rPrevSpikesAtStep[t]
            val newDRec = FloatArray(numNeurons)
            for (j in 0 until numNeurons) {
                val g = dCurrent[j] * scale[j]
                if (g == 0f) continue
                biasGrad[j] += dCurrent[j]
                for (i in 0 until inputSize) {
                    weightGrad[i, j] = weightGrad[i, j] + gated[i] * g
                    dGated[i] = dGated[i] + g * weights[i, j]
                }
                // The recurrent sum entered scaled by the acetylcholine factor, so its gradients do too.
                val gr = g * lastRecurrentScale
                for (k in 0 until numNeurons) {
                    recurrentWeightGrad[k, j] = recurrentWeightGrad[k, j] + prevSpikesAtT[k] * gr
                    newDRec[k] += gr * recurrentWeights[k, j]
                }
            }
            System.arraycopy(newDRec, 0, dRecInputNext, 0, numNeurons)
        }
        return dInput
    }

    override fun zeroGrad() { super.zeroGrad(); recurrentWeightGrad.zero() }
    override fun applyGradients(lr: Float) {
        super.applyGradients(lr)
        recurrentAdam.apply(recurrentWeights.data, recurrentWeightGrad.data, lr)
    }

    override fun updateHebbianTrace() {
        super.updateHebbianTrace()
        for (j in 0 until numNeurons) for (k in 0 until numNeurons) {
            recurrentHebbianTrace[k, j] = recurrentHebbianTrace[k, j] + lastOutputRate[k] * lastOutputRate[j]
        }
    }

    override fun applyStdp(learningRate: Float, decay: Float, metabolicTax: Float, dopamine: Float) {
        super.applyStdp(learningRate, decay, metabolicTax, dopamine)
        val rewardLr = learningRate * dopamine
        for (k in 0 until numNeurons) for (j in 0 until numNeurons) {
            val delta = rewardLr * recurrentHebbianTrace[k, j] - decay * recurrentWeights[k, j]
            recurrentWeights[k, j] = recurrentWeights[k, j] + delta * recurrentMask[k, j]
            val myelinGrowth = if (dopamine > AetherTuning.myelinDopamineThreshold) recurrentHebbianTrace[k, j] * AetherTuning.myelinGrowthRateRecurrent else 0f
            val forgetting = if (dopamine < AetherTuning.forgetDopamineThreshold) AetherTuning.forgetRateRecurrent else 0f
            recurrentPermanence[k, j] = (recurrentPermanence[k, j] * (1f - forgetting) + myelinGrowth).coerceIn(0f, 1f)
        }
    }

    override fun prune(threshold: Float): Int {
        var count = super.prune(threshold)
        for (k in 0 until numNeurons) for (j in 0 until numNeurons) {
            val weak = abs(recurrentWeights[k, j]) < threshold
            val locked = recurrentPermanence[k, j] > AetherTuning.permanenceLock
            if (weak && !locked && recurrentMask[k, j] != 0f) { recurrentMask[k, j] = 0f; count++ }
        }
        return count
    }

    override fun grow(threshold: Float): Int {
        var count = super.grow(threshold)
        for (k in 0 until numNeurons) for (j in 0 until numNeurons) {
            if (recurrentHebbianTrace[k, j] > threshold && recurrentMask[k, j] == 0f) { recurrentMask[k, j] = 1f; count++ }
        }
        recurrentHebbianTrace.zero()
        return count
    }
}

/**
 * Biological reverse-retinotopy via spatial extrapolation (`core/neuron.py::DeconvLIFCortexLayer`).
 * STDP/prune/grow/backward are no-ops here -- ported faithfully, not simplified: the source's own
 * `get_variables()` returns `[]` for this layer and every plasticity method is `pass`, meaning
 * deconv weights in AetherCortex are never updated by either learning mechanism and stay at their
 * random initialization for the life of the model. That is the source's real, if surprising,
 * behavior, called out explicitly in its own comments as "bypassed to maintain geometric
 * consistency."
 */
class DeconvLIFCortexLayer(
    val inC: Int, val inH: Int, val inW: Int,
    val filters: Int, val kernel: Int, val stride: Int = 2,
    val beta: Float = 0.9f, val threshold: Float = 1.0f,
    var noiseStd: Float = 0.01f, initStddev: Float = 0.1f,
    private val rng: Random = Random()
) : AetherLayer {

    val outH = inH * stride
    val outW = inW * stride
    var thresholdVariable = threshold

    /** Phase 2: when set, this layer is an AdEx layer and [forward] runs [AetherAdex.Spatial]. */
    var adex: AetherAdex.Spatial? = null
    internal val rngForAdex: Random get() = rng

    val weights = FloatArray(kernel * kernel * filters * inC).also {
        for (i in it.indices) it[i] = (rng.nextGaussian() * initStddev).toFloat()
    }
    val biases = FloatArray(filters)
    val synapticMask = FloatArray(weights.size) { 1f }
    val permanence = FloatArray(weights.size)

    val vMem = SpatialFrame(filters, outH, outW)
    val tState = SpatialFrame(filters, outH, outW).apply { fill(threshold) }
    val habituationState = SpatialFrame(inC, inH, inW)

    val weightGrad = FloatArray(weights.size)
    val biasGrad = FloatArray(filters)
    private val weightAdam = AdamState(weights.size)
    private val biasAdam = AdamState(filters)

    // Backward cache, same three pieces ConvLIFCortexLayer keeps: the gated input the deconv saw,
    // the pre-spike membrane, and which units clipped (a clipped unit passes no gradient).
    private var cSteps = 0
    private lateinit var cGated: Array<SpatialFrame>
    private lateinit var cVMemPreSpike: Array<SpatialFrame>
    private lateinit var cTStateAtStep: Array<SpatialFrame>
    private lateinit var cSaturated: Array<BooleanArray>

    override fun resetState() { vMem.zero(); tState.fill(threshold); adex?.reset() }

    override fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
        adex?.let { return it.deconv(this, inputs, habituationGain) }
        val steps = inputs.steps
        cSteps = steps
        cGated = Array(steps) { SpatialFrame(inC, inH, inW) }
        cVMemPreSpike = Array(steps) { SpatialFrame(filters, outH, outW) }
        cTStateAtStep = Array(steps) { SpatialFrame(filters, outH, outW) }
        cSaturated = Array(steps) { BooleanArray(filters * outH * outW) }

        val out = SpikeSequence(steps, filters, outH, outW)
        var prevSpikes = SpatialFrame(filters, outH, outW)
        for (t in 0 until steps) {
            val frame = inputs[t]
            val gated = cGated[t]
            for (i in frame.data.indices) gated.data[i] = frame.data[i] - habituationState.data[i] * habituationGain

            val deconv = AetherConv.conv2dTransposeSame(gated, weights, biases, kernel, filters, stride, outH, outW)
            if (noiseStd > 0f) for (i in deconv.data.indices) deconv.data[i] += (rng.nextGaussian() * noiseStd).toFloat()

            // No clip: the source's deconvolution has none.
            for (i in vMem.data.indices) {
                vMem.data[i] = beta * vMem.data[i] + deconv.data[i]
                cSaturated[t][i] = false
            }

            if (t > 0) {
                val blur = AetherConv.avgPool3x3Same(prevSpikes)
                val bw = AetherTuning.deconvBlurWeight
                for (i in vMem.data.indices) vMem.data[i] -= blur.data[i] * bw
            }
            cVMemPreSpike[t].copyFrom(vMem)
            cTStateAtStep[t].copyFrom(tState)

            val reset = AetherTuning.deconvResetMultiplier; val jump = AetherTuning.deconvThresholdJump
            val tDecay = AetherTuning.deconvThresholdDecay
            val spikes = out[t]
            for (i in vMem.data.indices) {
                val s = SurrogateSpike.forward(vMem.data[i], tState.data[i])
                spikes.data[i] = s
                vMem.data[i] -= tState.data[i] * s * reset
                tState.data[i] += s * jump
                tState.data[i] = thresholdVariable + (tState.data[i] - thresholdVariable) * tDecay
            }
            prevSpikes = spikes
        }
        return out
    }

    /**
     * Real gradient, where this used to return zeros.
     *
     * Returning a zero sequence did not merely skip this layer's own weights -- it BLOCKED the
     * chain, so nothing upstream of the deconv stack could be reached either. In the visual motor
     * strip that meant three deconv layers plus the dense expansion in front of them were all
     * frozen at random initialisation, and any visual objective handed to the strip had nothing
     * it could actually move.
     *
     * The math is not new here: `conv2dTransposeInputGrad` and `conv2dTransposeWeightGrad` were
     * already written in [AetherConv] and simply never called. The transpose of a transposed
     * convolution is an ordinary convolution, which is why the input gradient is the same gather
     * the forward conv performs with the in/out channel roles swapped.
     *
     * Same scope as [ConvLIFCortexLayer.backward], and for the same reason: per-timestep only.
     * The cross-timestep membrane recurrence (`beta`) and the lateral-inhibition coupling from
     * the previous step's spikes are not propagated, and `tState` is detached -- which the
     * surrogate itself already forces, since it returns no gradient for its threshold argument.
     */
    override fun backward(dOutput: SpikeSequence): SpikeSequence {
        val dInput = SpikeSequence(cSteps, inC, inH, inW)
        if (cSteps == 0) return dInput
        for (t in 0 until cSteps) {
            val dSpike = dOutput[t]
            val dVMem = SpatialFrame(filters, outH, outW)
            for (i in dVMem.data.indices) {
                // Through the spike nonlinearity, then killed where the membrane clipped: a
                // saturated unit's output did not depend on its input at this step.
                val g = dSpike.data[i] * SurrogateSpike.grad(cVMemPreSpike[t].data[i], cTStateAtStep[t].data[i])
                dVMem.data[i] = if (cSaturated[t][i]) 0f else g
            }
            AetherConv.conv2dTransposeWeightGrad(cGated[t], dVMem, weightGrad, biasGrad, kernel, stride)
            val dGated = AetherConv.conv2dTransposeInputGrad(dVMem, weights, kernel, inC, stride, inH, inW)
            for (i in dGated.data.indices) dInput[t].data[i] = dGated.data[i]
        }
        return dInput
    }

    override fun zeroGrad() { weightGrad.fill(0f); biasGrad.fill(0f) }
    override fun applyGradients(lr: Float) {
        weightAdam.apply(weights, weightGrad, lr)
        biasAdam.apply(biases, biasGrad, lr)
    }
    override fun updateHebbianTrace() {}
    override fun applyStdp(learningRate: Float, decay: Float, metabolicTax: Float, dopamine: Float) {}
    override fun prune(threshold: Float): Int = 0
    override fun grow(threshold: Float): Int = 0
}

/** Regional processing center routing over time (`core/neuron.py::SubCortexNetwork`). */
open class SubCortexNetwork(val name: String = "SubCortex") {
    val layers = ArrayList<AetherLayer>()

    fun addLayer(layer: AetherLayer) = layers.add(layer)

    open fun forward(x: SpikeSequence, habituationGain: Float = 0.85f, inject: SpikeSequence? = null, injectIndex: Int = -1): SpikeSequence {
        var current = x
        for ((i, layer) in layers.withIndex()) {
            if (inject != null && i == injectIndex) {
                val merged = SpikeSequence(current.steps, current.c, current.h, current.w)
                for (t in 0 until current.steps) for (k in current[t].data.indices) {
                    merged[t].data[k] = current[t].data[k] + inject[minOf(t, inject.steps - 1)].data[k]
                }
                current = merged
            }
            current = layer.forward(current, habituationGain)
        }
        return current
    }

    fun backward(dOut: SpikeSequence): SpikeSequence {
        var grad = dOut
        for (i in layers.indices.reversed()) grad = layers[i].backward(grad)
        return grad
    }

    fun updateHebbianTrace() { for (l in layers) l.updateHebbianTrace() }
    fun applyStdp(learningRate: Float = 1e-4f, decay: Float = 1e-5f, metabolicTax: Float = 0f, dopamine: Float = 1f) {
        for (l in layers) l.applyStdp(learningRate, decay, metabolicTax, dopamine)
    }
    fun prune(threshold: Float = 0.005f): Int = layers.sumOf { it.prune(threshold) }
    fun grow(threshold: Float = 0.1f): Int = layers.sumOf { it.grow(threshold) }
    fun resetState() { for (l in layers) l.resetState() }
    fun zeroGrad() { for (l in layers) l.zeroGrad() }
    fun applyGradients(lr: Float) { for (l in layers) l.applyGradients(lr) }
}
