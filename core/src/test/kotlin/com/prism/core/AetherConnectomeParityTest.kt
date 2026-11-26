package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherAkef
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.ConvLIFCortexLayer
import com.prism.launcher.aether.DeconvLIFCortexLayer
import com.prism.launcher.aether.LIFCortexLayer
import com.prism.launcher.aether.SpikeSequence
import java.io.DataInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The whole Kotlin brain computes what AetherCortex's Python brain computes.
 *
 * Replays `aether/connectome_parity.json` with the weights in `aether/connectome_parity_weights.bin`,
 * both written by AetherCortex's `tools/export_connectome_parity.py`: a seeing pass, plasticity
 * (Hebbian traces, STDP, homeostasis, the outcome signal), a chunked blind turn with the encoding
 * window, articulatory calibration and a pass on the changed weights. Broca's spikes must match
 * exactly; membrane margins, rates, thresholds and the neuromodulators to a relative tolerance.
 * Regenerate and copy both files whenever a formula changes on either side.
 */
class AetherConnectomeParityTest {

    private fun resource(name: String) =
        javaClass.classLoader.getResourceAsStream("aether/$name") ?: fail("aether/$name missing from test resources")

    private val fixture: JSONObject by lazy { JSONObject(resource("connectome_parity.json").bufferedReader().readText()) }

    private fun weights(): List<AetherAkef.NamedTensor> = DataInputStream(resource("connectome_parity_weights.bin").buffered()).use { input ->
        List(input.readInt()) {
            val name = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }.toString(Charsets.UTF_8)
            val shape = IntArray(input.readInt()) { input.readInt() }
            val data = FloatArray(shape.fold(1) { a, b -> a * b }) { input.readFloat() }
            AetherAkef.NamedTensor(name, shape, data)
        }
    }

    private fun sequence(rows: JSONArray): SpikeSequence {
        val seq = SpikeSequence(rows.length(), rows.getJSONArray(0).length(), 1, 1)
        for (s in 0 until rows.length()) {
            val row = rows.getJSONArray(s)
            for (i in 0 until row.length()) seq[s].data[i] = row.getDouble(i).toFloat()
        }
        return seq
    }

    /** Python's flat channel-last retina -> Kotlin's channel-first frames. */
    private fun vision(active: JSONArray): SpikeSequence {
        val seq = SpikeSequence(active.length(), 3, 128, 128)
        for (s in 0 until active.length()) {
            val idx = active.getJSONArray(s)
            for (k in 0 until idx.length()) {
                val i = idx.getInt(k)
                seq[s][i % 3, i / (128 * 3), (i / 3) % 128] = 1f
            }
        }
        return seq
    }

    /** A loaded, quiet, reset brain of the fixture's geometry. */
    private fun loadedBrain(): AetherConnectome {
        val g = fixture.getJSONObject("geometry")
        val geometry = AetherGeometry(g.getInt("v1_filters"), g.getInt("v2_filters"), g.getInt("v3_filters"), g.getInt("v3_dim"),
            g.getInt("temporal_dim"), g.getInt("parietal_dim"), g.getInt("hippocampal_dim"), g.getInt("cognitive_dim"), g.getInt("amygdala_dim"))
        val brain = AetherConnectome(auditoryInputDim = fixture.getInt("auditory_dim"), geometry = geometry)
        brain.neuronModel = "lif"   // the fixture is the original LIF brain
        val (_, skipped) = AetherAkef.importNamed(brain, weights())
        assertTrue(skipped.isEmpty(), "weights with no Kotlin counterpart: $skipped")
        // quiet(): no membrane noise anywhere.
        for (layer in brain.allLayers()) when (layer) {
            is LIFCortexLayer -> layer.noiseStd = 0f
            is ConvLIFCortexLayer -> layer.noiseStd = 0f
            is DeconvLIFCortexLayer -> layer.noiseStd = 0f
        }
        brain.resetState()
        brain.resetEpisodic()
        return brain
    }

    private fun <T> withoutJitter(block: () -> T): T {
        val saved = AetherTuning.convHabituationNoise
        AetherTuning.convHabituationNoise = 0f
        try { return block() } finally { AetherTuning.convHabituationNoise = saved }
    }

    /**
     * Every region, fed exactly the input the Python region received on the first pass, gives
     * exactly its output -- so a whole-brain mismatch can be pinned on the region that causes it.
     */
    @Test
    fun eachRegionMatchesInIsolation() = withoutJitter {
        val brain = loadedBrain()
        val modules = fixture.getJSONObject("modules")
        val problems = ArrayList<String>()
        fun check(name: String, actual: SpikeSequence) {
            val expected = modules.getJSONObject(name).getJSONArray("output")
            var bad = 0
            var first = ""
            for (s in 0 until expected.length()) {
                val row = expected.getJSONArray(s)
                for (i in 0 until row.length()) {
                    val e = row.getDouble(i); val a = actual[s].data[i]
                    if (abs(e - a) > 1e-3 * max(1.0, abs(e))) { if (bad == 0) first = "[t=$s][$i] python $e kotlin $a"; bad++ }
                }
            }
            if (bad > 0) problems += "$name: $bad values differ, first $first"
        }
        fun input(name: String) = sequence(modules.getJSONObject(name).getJSONArray("input"))
        fun gate(name: String) = modules.getJSONObject(name).getDouble("gate").toFloat()
        fun level(name: String, key: String) = modules.getJSONObject(name).getDouble(key).toFloat()

        check("visual_cortex", brain.visualCortex.forward(vision(fixture.getJSONObject("inputs").getJSONArray("vision_active")), gate("visual_cortex")))
        check("vwfa", brain.vwfaBridge.forward(input("vwfa"), gate("vwfa")))
        check("temporal", brain.temporalLobe.processComprehension(input("temporal"), habituationGain = gate("temporal")))
        check("amygdala", brain.amygdala.forward(input("amygdala")))
        brain.integrationLayer.recurrentScale = level("parietal", "recurrent_scale")
        check("parietal", brain.integrationLayer.forward(input("parietal"), gate("parietal")))
        brain.hippocampus.recurrentScale = level("hippocampus", "recurrent_scale")
        brain.hippocampus.encodingGate = level("hippocampus", "encoding_gate")
        check("hippocampus", brain.hippocampus.forward(input("hippocampus")))
        check("executive", brain.prefrontalCortex.forward(input("executive"), gate("executive")))
        check("basal_ganglia", brain.basalGanglia.forward(input("basal_ganglia")))
        val deletion = modules.getJSONObject("broca").getJSONArray("deletion").let { d -> FloatArray(d.length()) { d.getDouble(it).toFloat() } }
        check("broca", brain.frontalLanguage.processGenerationPrep(input("broca"), deletion = deletion))
        check("cerebellum", brain.cerebellum.forward(input("cerebellum")))
        check("phoneme_articulator", brain.phonemeArticulator.forward(input("phoneme_articulator")))

        problems.forEach { println("  REGION $it") }
        println("Region parity: ${modules.length()} regions, ${problems.size} differ")
        assertTrue(problems.isEmpty(), "${problems.size} regions differ from the Python")
    }

    @Test
    fun replaysThePythonBrain() = withoutJitter {
        val brain = loadedBrain()
        val inputs = fixture.getJSONObject("inputs")
        val stages = fixture.getJSONObject("stages")
        val problems = ArrayList<String>()
        val spikeFlips = IntArray(1)

        fun close(expected: Double, actual: Float, what: String, rel: Double = 1e-3) {
            if (abs(expected - actual) > rel * max(1.0, abs(expected))) problems += "$what: python $expected, kotlin $actual"
        }
        fun vec(expected: JSONArray, actual: FloatArray, what: String) {
            for (i in 0 until expected.length()) close(expected.getDouble(i), actual[i], "$what[$i]")
        }
        fun compare(stage: String, result: AetherConnectome.ForwardResult) {
            val exp = stages.getJSONObject(stage)
            val broca = exp.getJSONArray("broca")
            for (s in 0 until broca.length()) {
                val row = broca.getJSONArray(s)
                for (i in 0 until row.length()) {
                    val e = row.getDouble(i); val a = result.responseBroca[s].data[i]
                    if (abs(e - a) > 1e-3) { spikeFlips[0]++; problems += "$stage broca[t=$s][$i]: python $e, kotlin $a" }
                }
            }
            val evidence = exp.getJSONArray("evidence")
            for (s in 0 until evidence.length()) vec(evidence.getJSONArray(s), brain.lastCharEvidence[s], "$stage evidence[t=$s]")
            val drive = exp.getJSONArray("broca_input")
            for (s in 0 until drive.length()) vec(drive.getJSONArray(s), brain.lastBrocaInput[s], "$stage broca_input[t=$s]")
            close(exp.getDouble("density"), result.internalDensity, "$stage density")
            val act = exp.getJSONObject("activity")
            for ((k, v) in result.regionalActivity.asMap()) close(act.getDouble(k), v, "$stage activity.$k")
            close(act.getDouble("global"), result.regionalActivity.global, "$stage activity.global")
            close(exp.getDouble("pupil"), brain.habituationPupil, "$stage pupil")
            close(exp.getDouble("amygdala"), brain.amygdala.saliencyState, "$stage amygdala")
            vec(exp.getJSONArray("recent_words"), brain.recentWords, "$stage recent_words")
            vec(exp.getJSONArray("prev_pfc"), brain.prevPfcSpikes, "$stage prev_pfc")
            close(exp.getDouble("ach"), brain.neuromod.ach, "$stage ach")
            close(exp.getDouble("ne_phasic"), brain.neuromod.nePhasic, "$stage ne_phasic")
            close(exp.getDouble("external"), brain.neuromod.external, "$stage external")
            close(exp.getDouble("theta_phase"), brain.neuromod.thetaPhase, "$stage theta_phase")
            val th = exp.getJSONObject("thresholds")
            close(th.getDouble("broca"), (brain.frontalLanguage.brocasArea.layers[0] as LIFCortexLayer).thresholdVariable, "$stage threshold.broca")
            close(th.getDouble("parietal"), brain.integrationLayer.thresholdVariable, "$stage threshold.parietal")
            close(th.getDouble("hippocampus"), brain.hippocampus.thresholdVariable, "$stage threshold.hippocampus")
            close(th.getDouble("visual"), (brain.visualCortex.layers[0] as ConvLIFCortexLayer).thresholdVariable, "$stage threshold.visual")
        }

        val see = brain.forward(vision(inputs.getJSONArray("vision_active")), sequence(inputs.getJSONArray("audio1")))
        compare("see", see)

        brain.updateHebbianTraces()
        brain.applyStdp(learningRate = fixture.getDouble("stdp_lr").toFloat())
        brain.applyHomeostaticRegulation(see.regionalActivity)
        brain.reportOutcome(fixture.getDouble("reward").toFloat())
        val after = fixture.getJSONObject("after_plasticity")
        val sums = after.getJSONObject("sums")
        for (tensor in AetherAkef.exportNamed(brain)) {
            if (!sums.has(tensor.name)) continue
            val expected = sums.getJSONArray(tensor.name)
            var sum = 0.0; var absSum = 0.0
            for (v in tensor.data) { sum += v; absSum += abs(v) }
            close(expected.getDouble(0), sum.toFloat(), "plasticity sum ${tensor.name}")
            close(expected.getDouble(1), absSum.toFloat(), "plasticity |sum| ${tensor.name}")
        }
        close(after.getJSONObject("masks").getDouble("broca"), (brain.frontalLanguage.brocasArea.layers[0] as LIFCortexLayer).synapticMask.data.sum(), "mask broca")
        close(after.getDouble("ne_tonic"), brain.neuromod.neTonic, "ne_tonic")
        close(after.getDouble("rpe"), brain.neuromod.rpe, "rpe")
        close(after.getDouble("serotonin"), brain.neuromod.serotonin, "serotonin")

        compare("listen", brain.forwardChunked(null, sequence(inputs.getJSONArray("audio2")), chunkSteps = 2, encodeSlots = 2))

        val error = brain.calibrateArticulation(sequence(inputs.getJSONArray("target")))
        compare("speak", brain.forward(null, sequence(inputs.getJSONArray("audio3"))))
        close(stages.getJSONObject("speak").getDouble("calibration_error"), error, "calibration_error")

        problems.forEach { println("  MISMATCH $it") }
        println("Connectome parity: 3 stages, ${problems.size} mismatches (${spikeFlips[0]} Broca spikes)")
        assertTrue(problems.isEmpty(), "${problems.size} values differ from the Python brain")
    }
}
