package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherNeuromodulation
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.SpikeSequence
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The Kotlin neuromodulatory system computes the same numbers as AetherCortex's Python.
 *
 * Replays `aether/neuromod_parity.json` -- written by AetherCortex's `test_neuromodulation.py`,
 * which runs a fixed scenario through every method of `brain/neuromodulation.py` and records the
 * inputs and every output and level after each step. Copy the regenerated file here whenever a
 * formula changes on either side.
 */
class AetherNeuromodulationParityTest {

    private val fixture: JSONObject by lazy {
        val text = javaClass.classLoader.getResource("aether/neuromod_parity.json")?.readText()
            ?: fail("aether/neuromod_parity.json missing from test resources")
        JSONObject(text)
    }

    /** float32 on both sides, but different summation orders: a relative tolerance. */
    private fun close(expected: Double, actual: Float, what: String, problems: MutableList<String>) {
        val tol = 1e-4 * max(1.0, abs(expected))
        if (abs(expected - actual) > tol) problems += "$what: python $expected, kotlin $actual"
    }

    private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }

    private fun sequence(rows: JSONArray): SpikeSequence {
        val first = rows.getJSONArray(0)
        val seq = SpikeSequence(rows.length(), first.length(), 1, 1)
        for (s in 0 until rows.length()) floats(rows.getJSONArray(s)).copyInto(seq[s].data)
        return seq
    }

    @Test
    fun constantsMatchPython() {
        val constants = fixture.getJSONObject("constants")
        val problems = ArrayList<String>()
        val keys = constants.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val param = AetherTuning.PARAMS.firstOrNull { it.key == name.lowercase() }
            if (param == null) { problems += "$name has no AetherTuning entry"; continue }
            close(constants.getDouble(name), param.read(), name, problems)
        }
        problems.forEach { println("  MISMATCH $it") }
        assertTrue(problems.isEmpty(), "${problems.size} constants differ from config/constants.py")
    }

    @Test
    fun replaysThePythonScenario() {
        val dims = fixture.getJSONObject("dims")
        val nm = AetherNeuromodulation(dims.getInt("hub"), dims.getInt("visual"), dims.getInt("cognitive"), dims.getInt("experts"))
        val steps = fixture.getJSONArray("steps")
        val problems = ArrayList<String>()
        fun vec(expected: JSONArray, actual: FloatArray, what: String) {
            for (i in 0 until expected.length()) close(expected.getDouble(i), actual[i], "$what[$i]", problems)
        }
        fun seq(expected: JSONArray, actual: SpikeSequence, what: String) {
            for (s in 0 until expected.length()) vec(expected.getJSONArray(s), actual[s].data, "$what[t=$s]")
        }
        for (k in 0 until steps.length()) {
            val step = steps.getJSONObject(k)
            val input = step.getJSONObject("inputs")
            val hub = sequence(input.getJSONArray("hub"))
            val pfc = floats(input.getJSONArray("pfc"))
            nm.encoding = input.getDouble("encoding").toFloat()

            val amygdala = input.getDouble("amygdala").toFloat()
            val salience = nm.observe(hub, amygdala)
            val attended = nm.attend(hub, pfc, salience, amygdala)
            val apical = nm.apical(sequence(input.getJSONArray("visual")), pfc, input.getDouble("feedback_gate").toFloat())
            val routed = nm.route(sequence(input.getJSONArray("executive")))
            val theta = nm.thetaGain(hub.steps)
            nm.endChunk(hub.steps)
            nm.observeOutcome(input.getDouble("reward").toFloat())

            val at = "step $k"
            vec(step.getJSONArray("salience"), salience, "$at salience")
            seq(step.getJSONArray("attended"), attended, "$at attended")
            seq(step.getJSONArray("apical"), apical, "$at apical")
            seq(step.getJSONArray("routed"), routed, "$at routed")
            close(step.getDouble("ach"), nm.ach, "$at ach", problems)
            close(step.getDouble("ne_tonic"), nm.neTonic, "$at ne_tonic", problems)
            close(step.getDouble("ne_phasic"), nm.nePhasic, "$at ne_phasic", problems)
            close(step.getDouble("da_alert"), nm.daAlert, "$at da_alert", problems)
            close(step.getDouble("rpe"), nm.rpe, "$at rpe", problems)
            close(step.getDouble("reset"), nm.resetLevel, "$at reset", problems)
            vec(step.getJSONArray("router_w"), nm.routerW, "$at router_w")
            vec(step.getJSONArray("router_bias"), nm.routerBias, "$at router_bias")
            vec(step.getJSONArray("value_priority"), nm.valuePriority, "$at value_priority")
            vec(step.getJSONArray("modality_rel"), nm.modalityRel, "$at modality_rel")
            close(step.getDouble("recurrent_scale"), nm.recurrentScale(), "$at recurrent_scale", problems)
            close(step.getDouble("noise_gain"), nm.noiseGain(), "$at noise_gain", problems)
            close(step.getDouble("plasticity_gain"), nm.plasticityGain(), "$at plasticity_gain", problems)
            close(step.getDouble("encoding_multiplier"), nm.encodingMultiplier(), "$at encoding_multiplier", problems)
            vec(step.getJSONArray("theta_gain"), theta, "$at theta_gain")
            close(step.getDouble("external"), nm.external, "$at external", problems)
            close(step.getDouble("serotonin"), nm.serotonin, "$at serotonin", problems)
            close(step.getDouble("sero_phasic"), nm.seroPhasic, "$at sero_phasic", problems)
            close(step.getDouble("da_tonic"), nm.daTonic, "$at da_tonic", problems)
            close(step.getDouble("theta_phase"), nm.thetaPhase, "$at theta_phase", problems)
            close(step.getDouble("alpha_phase"), nm.alphaPhase, "$at alpha_phase", problems)
            vec(step.getJSONArray("stream_phase"), nm.streamPhase, "$at stream_phase")
            close(step.getDouble("prefrontal_strength"), nm.prefrontalStrength(), "$at prefrontal_strength", problems)
        }
        problems.take(20).forEach { println("  MISMATCH $it") }
        println("Neuromodulation parity: ${steps.length()} steps, ${problems.size} mismatches")
        assertTrue(problems.isEmpty(), "${problems.size} values differ from the Python")
    }
}
