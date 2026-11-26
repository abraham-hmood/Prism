package com.prism.launcher.aether

import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The cortices and subcortical structures, ported from AetherCortex's `cortices` package.
 *
 * LAYOUT. These Kotlin layers hold a spatial map channel-first ([SpatialFrame] is c, h, w), where
 * TensorFlow holds it channel-last (h, w, c). Inside a spatial layer that is only storage, but
 * wherever the source FLATTENS a map into a vector (V3 into its dense bottleneck) or reshapes a
 * vector into a map (the motor strip's 4096 -> 8x8x64, and its 128x128x3 output), the order of the
 * features is part of what the weights mean. Those boundaries convert to and from the source's
 * channel-last order explicitly, so a weight trained in either language means the same thing in
 * the other -- which is what lets AKEF knowledge sync and the whole-brain parity test work.
 */

/** Channel-first frame -> channel-last flat vector (TensorFlow's reshape order). */
internal fun chwToHwc(frame: SpatialFrame, out: FloatArray) {
    var k = 0
    for (y in 0 until frame.h) for (x in 0 until frame.w) for (c in 0 until frame.c) out[k++] = frame[c, y, x]
}

/** Channel-last flat vector -> channel-first frame. */
internal fun hwcToChw(src: FloatArray, frame: SpatialFrame) {
    var k = 0
    for (y in 0 until frame.h) for (x in 0 until frame.w) for (c in 0 until frame.c) frame[c, y, x] = src[k++]
}

/** Occipital lobe: foveal compression -> V1 -> V2 -> V3 dense bottleneck (`cortices/visual_cortex.py`). */
class VisualCortex(
    inC: Int = 3, inH: Int = 128, inW: Int = 128,
    v1Filters: Int = 16, v2Filters: Int = 32, v3Filters: Int = 64, v3Dim: Int = 512,
    threshold: Float = 1.0f, noiseStd: Float = 0.01f, initStddev: Float = 0.1f, facilitation: Boolean = false,
    rng: Random = Random()
) : SubCortexNetwork("Visual/Occipital Lobe") {
    init {
        addLayer(ConvLIFCortexLayer(inC, inH, inW, v1Filters, 7, 4, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, facilitation = facilitation, rng = rng))
        addLayer(ConvLIFCortexLayer(v1Filters, 32, 32, v2Filters, 5, 2, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, facilitation = facilitation, rng = rng))
        addLayer(ConvLIFCortexLayer(v2Filters, 16, 16, v3Filters, 3, 2, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, facilitation = facilitation, rng = rng))
        addLayer(LIFCortexLayer(v3Filters * 8 * 8, v3Dim, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, facilitation = facilitation, rng = rng))
    }

    /** The conv stack, then V3's map flattened in the source's channel-last order into the dense layer. */
    override fun forward(x: SpikeSequence, habituationGain: Float, inject: SpikeSequence?, injectIndex: Int): SpikeSequence {
        var current = x
        for (i in 0 until 3) current = layers[i].forward(current, habituationGain)
        val flat = SpikeSequence(current.steps, current.c * current.h * current.w, 1, 1)
        for (t in 0 until current.steps) chwToHwc(current[t], flat[t].data)
        return layers[3].forward(flat, habituationGain)
    }
}

/** Superior temporal gyrus: A1 (frequency) -> Wernicke's (recurrent comprehension) (`cortices/temporal_lobe.py`). */
class TemporalLobe(
    auditoryDim: Int = 300, internalDim: Int = 512,
    threshold: Float = 1.0f, noiseStd: Float = 0.01f, initStddev: Float = 0.1f, persistence: Float = 1.0f, facilitation: Boolean = false,
    rng: Random = Random()
) {
    val primaryAuditory = SubCortexNetwork("Primary Auditory Cortex").apply {
        addLayer(LIFCortexLayer(auditoryDim, internalDim, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, persistence = persistence, facilitation = facilitation, rng = rng))
    }
    val wernickesArea = SubCortexNetwork("Wernicke's Area").apply {
        addLayer(RecurrentLIFCortexLayer(internalDim, internalDim, threshold = threshold * 0.9f, noiseStd = noiseStd, initStddev = initStddev, facilitation = true, rng = rng))
    }

    /** [feedbackInput], if present, is added elementwise per-timestep before A1 (inner-voice self-talk injection). */
    fun processComprehension(auditoryInput: SpikeSequence, feedbackInput: SpikeSequence? = null, habituationGain: Float = 0.85f): SpikeSequence {
        val driven = if (feedbackInput == null) auditoryInput else {
            val merged = SpikeSequence(auditoryInput.steps, auditoryInput.c, auditoryInput.h, auditoryInput.w)
            for (t in 0 until auditoryInput.steps) for (i in merged[t].data.indices) {
                merged[t].data[i] = auditoryInput[t].data[i] + feedbackInput[minOf(t, feedbackInput.steps - 1)].data[i]
            }
            merged
        }
        val a1Out = primaryAuditory.forward(driven, habituationGain)
        return wernickesArea.forward(a1Out, habituationGain)
    }

    fun resetState() { primaryAuditory.resetState(); wernickesArea.resetState() }
    val layers: List<AetherLayer> get() = primaryAuditory.layers + wernickesArea.layers
}

/** Broca's area: motor speech assembly (`cortices/auditory_language.py`). */
class FrontalLanguageCortex(
    semanticInputDim: Int = 512, motorOutputDim: Int = 300,
    threshold: Float = 1.0f, noiseStd: Float = 0.01f, initStddev: Float = 0.1f, persistence: Float = 1.0f, facilitation: Boolean = false,
    rng: Random = Random()
) {
    val brocasArea = SubCortexNetwork("Broca's Area").apply {
        // The one layer whose output neurons have a fixed identity -- neuron j emits ASCII character
        // j -- so it is where "only a couple of characters at once" is well defined; neurons outside
        // the printable band are not characters and are left uncontested.
        addLayer(LIFCortexLayer(semanticInputDim, motorOutputDim, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, persistence = persistence, facilitation = facilitation, rng = rng,
            wtaK = AetherTuning.brocaWtaK,
            wtaBand = AetherTuning.decoderAsciiLow to minOf(AetherTuning.decoderAsciiHigh, motorOutputDim),
            thresholdDecay = AetherTuning.brocaThresholdDecay))
    }

    init {
        // The articulatory band learns by the cerebellar delta rule (calibrateArticulation), not by
        // reward-modulated STDP, so STDP is gated off over it -- the two fight over the same synapses.
        val layer = brocasArea.layers[0] as LIFCortexLayer
        val low = minOf(AetherTuning.articBandLow, motorOutputDim)
        val high = minOf(low + AetherTuning.speechNMels * AetherTuning.articMotorUnits, motorOutputDim)
        for (j in low until high) layer.stdpGate[j] = 0f
    }

    /** [deletion]: competitive queuing's per-neuron inhibition of what was just said. */
    fun processGenerationPrep(gatedThought: SpikeSequence, habituationGain: Float = 0.85f, deletion: FloatArray? = null): SpikeSequence {
        val layer = brocasArea.layers[0] as LIFCortexLayer
        layer.deletion = deletion
        try {
            return layer.forward(gatedThought, habituationGain)
        } finally {
            layer.deletion = null
        }
    }

    fun resetState() = brocasArea.resetState()
    val layers: List<AetherLayer> get() = brocasArea.layers
}

/** Prefrontal cortex: sensory assimilation -> recurrent attention/binding -> decision (`cortices/executive.py`). */
class ExecutiveFrontalCortex(
    combinedSensoryDim: Int = 300, cognitiveDim: Int = 512,
    threshold: Float = 1.0f, noiseStd: Float = 0.01f, initStddev: Float = 0.1f, facilitation: Boolean = false,
    rng: Random = Random()
) : SubCortexNetwork("Prefrontal Cortex") {
    init {
        addLayer(LIFCortexLayer(combinedSensoryDim, cognitiveDim, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, facilitation = facilitation, rng = rng))
        addLayer(RecurrentLIFCortexLayer(cognitiveDim, cognitiveDim, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, facilitation = facilitation, rng = rng))
        addLayer(LIFCortexLayer(cognitiveDim, cognitiveDim, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, facilitation = facilitation, rng = rng))
    }
}

/**
 * Motor/decoder sequence: dense thought -> 3 deconv expansions back out to a full retina grid
 * (`cortices/motor_cortex.py`). The 4096-wide expansion is read as an 8x8x64 map, and the final
 * 128x128x3 grid is flattened, both in the source's channel-last order.
 */
class VisualMotorCortex(
    executiveDim: Int = 512, decodeC: Int = 3, decodeH: Int = 128, decodeW: Int = 128,
    threshold: Float = 1.0f, noiseStd: Float = 0.01f, initStddev: Float = 0.1f,
    rng: Random = Random()
) : SubCortexNetwork("Visual Motor Decoder Lobe") {
    init {
        addLayer(LIFCortexLayer(executiveDim, 4096, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, rng = rng))
        addLayer(DeconvLIFCortexLayer(64, 8, 8, 32, 3, 2, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, rng = rng))
        addLayer(DeconvLIFCortexLayer(32, 16, 16, 16, 3, 2, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, rng = rng))
        addLayer(DeconvLIFCortexLayer(16, 32, 32, decodeC, 5, 4, threshold = threshold, noiseStd = noiseStd, initStddev = initStddev, rng = rng))
        require(decodeH == 128 && decodeW == 128) { "decode shape is fixed by the layer stack above, matching the source's fixed geometry" }
    }

    /** Returns the imagined grid flat, [steps][128*128*3], channel-last as the source's is. */
    override fun forward(x: SpikeSequence, habituationGain: Float, inject: SpikeSequence?, injectIndex: Int): SpikeSequence {
        val dense = layers[0].forward(x, habituationGain)
        val spatial = SpikeSequence(dense.steps, 64, 8, 8)
        for (t in 0 until dense.steps) hwcToChw(dense[t].data, spatial[t])
        var current = spatial
        for (i in 1 until 4) current = layers[i].forward(current, habituationGain)
        // Reordered in place, frame by frame, through one scratch frame: the decoder's output is 600
        // full-resolution pictures a pass on the membrane clock, and a second copy of them is what
        // ran a phone out of memory.
        val size = current.c * current.h * current.w
        val scratch = FloatArray(size)
        val flat = Array(current.steps) { t ->
            chwToHwc(current[t], scratch)
            System.arraycopy(scratch, 0, current[t].data, 0, size)
            current[t].reshaped(size, 1, 1)
        }
        return SpikeSequence.ofFrames(size, 1, 1, flat)
    }
}

// ── Subcortical: cortices/subcortical.py ──────────────────────────────────────────────────────

/**
 * Episodic memory hub with "fast weights" -- a one-shot synaptic trace latched during inference
 * (`HippocampalIndexLayer`). The episodic projection uses the fast weights as they stood at the
 * start of the chunk; they are rewritten as the chunk runs, gated by [encodingGate].
 */
class HippocampalIndexLayer(
    inputSize: Int, numNeurons: Int, beta: Float = AetherTuning.hippocampusBeta,
    threshold: Float = AetherTuning.hippocampusThreshold, noiseStd: Float = AetherTuning.hippocampusNoiseStd,
    rng: Random = Random()
) : RecurrentLIFCortexLayer(inputSize, numNeurons, beta, threshold, noiseStd, rng = rng) {

    val fastWeights = Matrix(inputSize, numNeurons)

    /** How wide the encoding gate is open, set by the connectome before each chunk (`encoding_gate`). */
    var encodingGate = 1f

    /** Phase 7: false when this layer is the entorhinal cortex of a hippocampal formation, whose CA3
     * holds episodic memory -- its own fast-weight latch is then off (`episodic_latch`). Read when the
     * layer's AdEx form is built. */
    var episodicLatch = true

    override fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
        adex?.let { return it.forward(inputs, habituationGain) }
        val steps = inputs.steps
        val out = SpikeSequence(steps, numNeurons, 1, 1)
        var prevSpikes = prevSpikesState.copyOf()
        val t = AetherTuning

        // Feed-forward for the whole chunk: permanent (masked) + episodic (start-of-chunk fast
        // weights, masked) + bias, as the source's all_ff_projections.
        val w = weights.data; val fw = fastWeights.data; val wm = synapticMask.data
        val ff = Array(steps) { s ->
            val shared = FloatArray(numNeurons)
            val episodic = FloatArray(numNeurons)
            val frame = inputs[s]
            for (i in 0 until inputSize) {
                val f = frame[i]
                if (f == 0f) continue
                val base = i * numNeurons
                for (j in 0 until numNeurons) {
                    shared[j] += f * (w[base + j] * wm[base + j])
                    episodic[j] += f * (fw[base + j] * wm[base + j])
                }
            }
            FloatArray(numNeurons) { shared[it] + episodic[it] + biases[it] }
        }

        val rw = recurrentWeights.data; val rm = recurrentMask.data
        val rs = recurrentScale
        for (s in 0 until steps) {
            val rec = FloatArray(numNeurons)
            for (k in 0 until numNeurons) {
                val p = prevSpikes[k]
                if (p == 0f) continue
                val base = k * numNeurons
                for (j in 0 until numNeurons) rec[j] += p * (rw[base + j] * rm[base + j])
            }
            // The source adds the bias a second time here (ff already carries it); kept, for parity.
            for (j in 0 until numNeurons) vMem[j] = beta * vMem[j] + (ff[s][j] + rec[j] * rs + biases[j])

            val spikes = out[s]
            for (j in 0 until numNeurons) {
                val sp = SurrogateSpike.forward(vMem[j], tState[j])
                spikes[j] = sp
                vMem[j] -= tState[j] * sp * t.hippocampusResetMultiplier
                tState[j] += sp * t.hippocampusFatigueIncrement
                tState[j] = threshold + (tState[j] - threshold) * t.hippocampusThresholdDecay
            }

            if (s > 0) {
                val prevFrame = inputs[s - 1]
                val blend = t.hippocampusFastweightBlend
                val rate = t.hippocampusFastweightRate * encodingGate
                for (i in 0 until inputSize) {
                    val pre = prevFrame[i]
                    val base = i * numNeurons
                    for (j in 0 until numNeurons) fw[base + j] = fw[base + j] * blend + (pre * spikes[j]) * rate
                }
            }
            prevSpikes = spikes.data
        }
        System.arraycopy(prevSpikes, 0, prevSpikesState, 0, numNeurons)
        return out
    }
}

/** Basal ganglia: winner-take-all action gating against a competition noise floor (`GatedStriatalLayer`). */
class GatedStriatalLayer(
    inputSize: Int, numNeurons: Int, threshold: Float = AetherTuning.basalGangliaThreshold, rng: Random = Random()
) : LIFCortexLayer(inputSize, numNeurons, threshold = threshold, rng = rng) {

    var gateThreshold = AetherTuning.basalGangliaGateThresholdInit

    override fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
        adex?.let { return it.forward(inputs, habituationGain) }
        val steps = inputs.steps
        val out = SpikeSequence(steps, numNeurons, 1, 1)
        val allProjections = Array(steps) { FloatArray(numNeurons) }
        var meanAll = 0.0
        val w = weights.data; val wm = synapticMask.data
        for (s in 0 until steps) {
            val frame = inputs[s]
            val sum = FloatArray(numNeurons)
            for (i in 0 until inputSize) {
                val f = frame[i]
                if (f == 0f) continue
                val base = i * numNeurons
                for (j in 0 until numNeurons) sum[j] += f * (w[base + j] * wm[base + j])
            }
            for (j in 0 until numNeurons) { allProjections[s][j] = sum[j] + biases[j]; meanAll += allProjections[s][j] }
        }
        // The "Substantia Nigra" noise floor: a fraction of the chunk's mean projection.
        val noiseFloor = (meanAll / (steps.toLong() * numNeurons)).toFloat() * gateThreshold
        val t = AetherTuning
        for (s in 0 until steps) {
            for (j in 0 until numNeurons) {
                val p = allProjections[s][j]
                vMem[j] = beta * vMem[j] + (if (p > noiseFloor) p else 0f)
            }
            val spikes = out[s]
            for (j in 0 until numNeurons) {
                val sp = SurrogateSpike.forward(vMem[j], tState[j])
                spikes[j] = sp
                vMem[j] -= tState[j] * sp * t.basalGangliaResetMultiplier
                tState[j] += sp * t.basalGangliaThresholdJump
                tState[j] = threshold + (tState[j] - threshold) * t.basalGangliaThresholdDecay
            }
        }
        return out
    }
}

/**
 * Monitors sensory tension and reports a leaky-integrated "fear" level; its output is never fed
 * forward (source: "does not allow signals back into the connective path, just monitors"), and it
 * is excluded from backprop entirely (`SaliencyAmygdalaLayer`).
 */
class SaliencyAmygdalaLayer(
    inputSize: Int, numNeurons: Int = 64, rng: Random = Random()
) : LIFCortexLayer(inputSize, numNeurons, threshold = AetherTuning.amygdalaThreshold, beta = AetherTuning.amygdalaBeta, rng = rng) {

    var saliencyState = AetherTuning.amygdalaSaliencyInit

    override fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
        adex?.let { return it.forward(inputs, habituationGain) }
        val steps = inputs.steps
        val out = SpikeSequence(steps, numNeurons, 1, 1)
        val t = AetherTuning
        // Unmasked projection, as the source's (its weights are frozen and never pruned).
        val proj = Array(steps) { s ->
            val frame = inputs[s]
            val sum = FloatArray(numNeurons)
            for (i in 0 until inputSize) {
                val f = frame[i]
                if (f == 0f) continue
                val base = i * numNeurons
                for (j in 0 until numNeurons) sum[j] += f * weights.data[base + j]
            }
            FloatArray(numNeurons) { sum[it] + biases[it] }
        }
        var absSum = 0f
        for (s in 0 until steps) for (j in 0 until numNeurons) absSum += abs(proj[s][j])
        val currentSaliency = absSum / (steps * numNeurons).toFloat()
        saliencyState = saliencyState * t.amygdalaSaliencyBlend + currentSaliency * (1f - t.amygdalaSaliencyBlend)

        var spikeSum = 0f
        for (s in 0 until steps) {
            for (j in 0 until numNeurons) vMem[j] = beta * vMem[j] + proj[s][j]
            val spikes = out[s]
            for (j in 0 until numNeurons) {
                val sp = SurrogateSpike.forward(vMem[j], tState[j])
                spikes[j] = sp
                vMem[j] -= tState[j] * sp * t.amygdalaResetMultiplier
                spikeSum += sp
            }
        }
        val fear = spikeSum / (steps * numNeurons).toFloat()
        saliencyState = max(t.amygdalaBaselineFear, saliencyState * t.amygdalaFearBlend + fear * (1f - t.amygdalaFearBlend))
        return out
    }

    override fun resetState() {
        super.resetState()
        saliencyState = AetherTuning.amygdalaSaliencyInit
    }

    /** An observer, not a participant -- excluded from backprop entirely (source's `get_variables()` returns `[]`). */
    override fun backward(dOutput: SpikeSequence): SpikeSequence = SpikeSequence(dOutput.steps, inputSize, 1, 1)
    override fun applyGradients(lr: Float) {}
}

/**
 * The last motor stage, over Broca's motor slice only ([`CEREBELLUM_BAND_LOW`, `CEREBELLUM_BAND_HIGH`)),
 * with a long membrane time constant; its k-WTA band is the character window shifted down by the
 * slice's offset (`CerebellarSmoothCore`). [marginTrace] is recorded before the competition.
 */
class CerebellarSmoothCore(
    inputSize: Int, numNeurons: Int = 512, rng: Random = Random()
) : LIFCortexLayer(inputSize, numNeurons, threshold = AetherTuning.cerebellumThreshold, beta = AetherTuning.cerebellumBeta, rng = rng,
    wtaK = AetherTuning.brocaWtaK,
    wtaBand = max(0, AetherTuning.decoderAsciiLow - AetherTuning.cerebellumBandLow) to
        min(AetherTuning.decoderAsciiHigh - AetherTuning.cerebellumBandLow, numNeurons)) {

    private val bandLo = max(0, AetherTuning.decoderAsciiLow - AetherTuning.cerebellumBandLow)
    private val bandHi = min(AetherTuning.decoderAsciiHigh - AetherTuning.cerebellumBandLow, numNeurons)
    private val competitionThreshold = FloatArray(numNeurons)

    override fun forward(inputs: SpikeSequence, habituationGain: Float): SpikeSequence {
        adex?.let { return it.forward(inputs, habituationGain) }
        val steps = inputs.steps
        val out = SpikeSequence(steps, numNeurons, 1, 1)
        val margins = Array(steps) { FloatArray(numNeurons) }
        val t = AetherTuning
        val w = weights.data; val wm = synapticMask.data
        for (s in 0 until steps) {
            val frame = inputs[s]
            val sum = FloatArray(numNeurons)
            for (i in 0 until inputSize) {
                val f = frame[i]
                if (f == 0f) continue
                val base = i * numNeurons
                for (j in 0 until numNeurons) sum[j] += f * (w[base + j] * wm[base + j])
            }
            for (j in 0 until numNeurons) vMem[j] = beta * vMem[j] + (sum[j] + biases[j])
            for (j in 0 until numNeurons) margins[s][j] = vMem[j] - tState[j]
            val thr = if (wtaK > 0) AetherTextCoding.kWinnerTakeAll(vMem, tState, wtaK, bandLo, bandHi, competitionThreshold) else tState
            val spikes = out[s]
            for (j in 0 until numNeurons) {
                val sp = SurrogateSpike.forward(vMem[j], thr[j])
                spikes[j] = sp
                vMem[j] -= tState[j] * sp * t.cerebellumResetMultiplier
                tState[j] += sp * t.cerebellumThresholdJump
                tState[j] = threshold + (tState[j] - threshold) * t.cerebellumThresholdDecay
            }
        }
        marginTrace = margins
        return out
    }
}
