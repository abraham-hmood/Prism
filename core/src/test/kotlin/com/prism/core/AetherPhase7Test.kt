package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherAmygdala
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherHippocampus
import com.prism.launcher.aether.AetherPopulations
import com.prism.launcher.aether.AetherPrefrontal
import com.prism.launcher.aether.AetherSalience
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.DevStream
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 7 (memory and evaluation systems) in the Kotlin port, against AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase7_parity.json`, written by the Python repo's `test_phase7.py`: an
 * AdEx cell step by step, grid cells along a path, the hippocampal formation over a pass with learning
 * (and a sharp-wave ripple, consolidation and neocortical recall), the amygdala over a pass with fear and
 * extinction learning, the prefrontal subdivisions (OFC value and learning, ACC, vmPFC) and the salience
 * network. The biology (separation and completion, place fields, precession, replay, Ribot's gradient,
 * fear and extinction, the ERN, DMN/CEN anticorrelation) is validated in Python on the shared model.
 */
class AetherPhase7Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase7_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")

    private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
    private fun ints(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }
    private fun rows(a: JSONArray) = Array(a.length()) { floats(a.getJSONArray(it)) }
    private fun flat(m: Array<FloatArray>) = if (m.isEmpty()) FloatArray(0) else FloatArray(m.size * m[0].size) { m[it / m[0].size][it % m[0].size] }
    private fun intRows(a: JSONArray) = flat(rows(a)).map { it.toInt() }.toIntArray()

    private fun close(want: FloatArray, got: FloatArray, what: String, rel: Float = 1e-4f) {
        assertEquals(want.size, got.size, "$what: size")
        var scale = 0f
        for (x in want) scale = maxOf(scale, abs(x))
        var worst = 0f
        for (k in want.indices) worst = maxOf(worst, abs(want[k] - got[k]))
        assertTrue(worst <= rel * maxOf(scale, 1e-6f), "$what: worst difference $worst against a largest value $scale")
    }

    private fun sameSpikes(want: Array<FloatArray>, got: Array<FloatArray>, what: String, mustFire: Boolean = true) {
        assertEquals(want.size, got.size, "$what: steps")
        var mismatched = 0; var total = 0f
        for (t in want.indices) for (j in want[t].indices) { if (want[t][j] != got[t][j]) mismatched++; total += want[t][j] }
        assertEquals(0, mismatched, "$what: every spike as in Python")
        if (mustFire) assertTrue(total > 0f, "$what: the reference fires")
    }

    @Test
    fun theFixtureSharesTheClock() = assertEquals(parity.getDouble("sim_dt_ms").toFloat(), AetherTuning.simDtMs)

    @Test
    fun anAdexCellStepsAsInPython() {
        val c = parity.getJSONObject("cell")
        val cur = floats(c.getJSONArray("current"))
        val pop = AetherPopulations.Pop("ctx", 1)
        val dE = AetherPopulations.decay(5f); val dI = AetherPopulations.decay(10f)
        val v = floats(c.getJSONArray("v")); val s = floats(c.getJSONArray("spikes"))
        for (t in cur.indices) {
            pop.step(floatArrayOf((cur[t].toDouble() * 0.1).toFloat()), floatArrayOf(0f), { (cur[t].toDouble() * 0.5).toFloat() }, dE, dI)
            assertEquals(s[t], pop.spikes[0], "spike[$t]")
            assertEquals(v[t], pop.v[0], 1e-3f * maxOf(1f, abs(v[t])), "v[$t]")
        }
        assertTrue(s.sum() > 0f)
    }

    @Test
    fun gridCellsPathIntegrateAsInPython() {
        val c = parity.getJSONObject("grid")
        val g = AetherHippocampus.GridCells(c.getInt("modules"), c.getInt("per_module"), c.getLong("seed"))
        val rates = g.run(rows(c.getJSONArray("velocity")))
        close(flat(rows(c.getJSONArray("rates"))), flat(rates), "grid rates along the path", 2e-3f)
        close(floats(c.getJSONArray("position")), g.position, "integrated position", 1e-4f)
    }

    @Test
    fun theHippocampalFormationMatchesPythonAndConsolidates() {
        val c = parity.getJSONObject("hippocampus")
        val h = AetherHippocampus.Formation("parity", c.getInt("n_ec"), c.getInt("n_grid"), c.getLong("seed"))
        assertContentEquals(intRows(c.getJSONArray("dg_idx")), h.dgIdx, "perforant path -> dentate wiring")
        assertContentEquals(intRows(c.getJSONArray("ca3_idx")), h.ca3Idx, "perforant path -> CA3 wiring")
        assertContentEquals(intRows(c.getJSONArray("mf_idx")), h.mfIdx, "mossy fibre wiring")
        assertContentEquals(intRows(c.getJSONArray("ta_idx")), h.taIdx, "temporoammonic grid wiring")
        h.learning = true
        h.run(rows(c.getJSONArray("ec")), rows(c.getJSONArray("grid")), floats(c.getJSONArray("theta")),
            c.getDouble("ach").toFloat(), c.getDouble("encode").toFloat())
        val spikes = c.getJSONObject("spikes")
        for (p in AetherHippocampus.ORDER) sameSpikes(rows(spikes.getJSONArray(p)), h.last.getValue(p), "$p spikes", mustFire = p != "sub")
        assertEquals(c.getDouble("novelty").toFloat(), h.novelty, 1e-4f, "CA1's novelty")
        close(flat(rows(c.getJSONArray("w_rc"))), h.wRc, "CA3 recurrent weights after one-shot storage", 1e-3f)
        close(flat(rows(c.getJSONArray("w_sc"))), h.wSc, "Schaffer weights", 1e-3f)
        close(flat(rows(c.getJSONArray("w_dg"))), h.wDg, "dentate weights after competitive learning", 1e-4f)
        val cue = AetherHippocampus.rippleCue(DevStream(9, "parity/ripple"), 0, 60, h.n)
        close(flat(rows(c.getJSONArray("ripple_cue"))), flat(cue), "ripple seed", 1e-6f)
        h.learning = false
        h.reset()
        val sub = h.run(Array(60) { FloatArray(h.nEc) }, null, null, 0f, 0f, cue)
        sameSpikes(rows(c.getJSONArray("ripple_sub")), sub, "replayed subicular spikes", mustFire = false)
        h.consolidate(sub)
        close(flat(rows(c.getJSONArray("w_cortex"))), h.wCortex, "the neocortical store after a ripple", 1e-4f)
        close(floats(c.getJSONArray("recall")), h.corticalRecall(floats(c.getJSONArray("recall_in"))), "neocortical recall", 1e-4f)
    }

    @Test
    fun theAmygdalaMatchesPythonAndLearnsFear() {
        val c = parity.getJSONObject("amygdala")
        val a = AetherAmygdala.Circuit("parity", c.getInt("n_cs"), c.getInt("n_ctx"), c.getLong("seed"))
        close(flat(rows(c.getJSONArray("w_ctx"))), a.wCtx, "IL context preferences", 1e-6f)
        a.learning = true
        a.run(rows(c.getJSONArray("cs")), floats(c.getJSONArray("us")), floats(c.getJSONArray("context")))
        val spikes = c.getJSONObject("spikes")
        for (p in AetherAmygdala.ORDER) sameSpikes(rows(spikes.getJSONArray(p)), a.last.getValue(p), "$p spikes", mustFire = false)
        close(flat(rows(c.getJSONArray("w_fear"))), a.wFear, "fear weights after a CS-US pairing", 1e-4f)
        close(flat(rows(c.getJSONArray("w_ext"))), a.wExt, "extinction weights", 1e-4f)
        assertEquals(c.getDouble("freezing").toFloat(), a.freezing(), 1e-5f, "freezing")
    }

    @Test
    fun thePrefrontalSubdivisionsMatchPython() {
        val c = parity.getJSONObject("prefrontal")
        val p = AetherPrefrontal.Parts("parity", 3, 2)
        floats(c.getJSONArray("w_value")).copyInto(p.wValue)
        val value = p.run(rows(c.getJSONArray("state")), rows(c.getJSONArray("choices")), c.getDouble("dip").toFloat(), c.getDouble("threat").toFloat())
        assertEquals(c.getDouble("value").toFloat(), value, 1e-5f, "OFC value")
        val spikes = c.getJSONObject("spikes")
        for (name in AetherPrefrontal.ORDER) sameSpikes(rows(spikes.getJSONArray(name)), p.last.getValue(name), "$name spikes", mustFire = false)
        assertEquals(c.getDouble("acc").toFloat(), p.accLevel(), 1e-5f, "ACC level")
        val delta = p.learn(c.getDouble("reward").toFloat())
        assertEquals(c.getDouble("delta").toFloat(), delta, 1e-5f, "OFC's prediction error")
        close(floats(c.getJSONArray("w_value_after")), p.wValue, "OFC values after the outcome", 1e-5f)
    }

    @Test
    fun theSalienceNetworkMatchesPython() {
        val c = parity.getJSONObject("salience")
        val n = AetherSalience.Network("parity")
        val share = n.run(floats(c.getJSONArray("event")), floats(c.getJSONArray("task")))
        val spikes = c.getJSONObject("spikes")
        for (p in AetherSalience.ORDER) sameSpikes(rows(spikes.getJSONArray(p)), n.last.getValue(p), "$p spikes", mustFire = false)
        assertEquals(c.getDouble("share").toFloat(), share, 1e-4f, "the CEN's share")
    }

    @Test
    fun aBrainHasMemorySystemsAndKeepsThem() {
        val small = AetherGeometry(4, 8, 16, 128, 128, 256, 256, 128, 16)
        val dir = File(System.getProperty("java.io.tmpdir"), "aether-phase7-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "brain.bin")
            val brain = AetherConnectome(geometry = small)
            val rng = Random(4)
            val audio = SpikeSequence(6, brain.auditoryInputDim, 1, 1).also { s ->
                for (t in 0 until 6) for (k in 0 until brain.auditoryInputDim) s[t].data[k] = if (rng.nextDouble() < 0.05) 1f else 0f }
            val vision = SpikeSequence(6, 3, 128, 128).also { s -> for (t in 0 until 6) for (k in s[t].data.indices) s[t].data[k] = if (rng.nextDouble() < 0.05) 1f else 0f }
            brain.setLearning(true)
            brain.setSelfMotion(0.2f, 0f)
            brain.forward(vision, audio)
            assertTrue(brain.memory && brain.formation != null && brain.amygdalaCircuit != null && brain.pfcParts != null && brain.salienceNet != null,
                "a new brain has the memory systems")
            assertTrue(!brain.hippocampus.episodicLatch, "the index layer is the entorhinal cortex")
            assertTrue(brain.grid!!.position[0] > 0f, "grid cells path-integrate self-motion")
            assertEquals(brain.formation!!.novelty, brain.neuromod.novelty, "CA1's novelty reaches acetylcholine")
            assertTrue(brain.neuromod.structural && brain.neuromod.external in 0f..1f, "the salience network sets the mode")
            brain.reportOutcome(0.2f)
            assertTrue(brain.neuromod.rpe < 0f && brain.usLevel > 0f, "OFC's prediction error; a bad surprise is aversive")
            val before = brain.amygdalaCircuit!!.wFear.copyOf()
            brain.forward(vision, audio)
            var moved = 0.0
            for (k in before.indices) moved += abs(brain.amygdalaCircuit!!.wFear[k] - before[k])
            assertTrue(moved > 0.0, "the amygdala learns from the US")
            brain.formation!!.wCortex.fill(0.0123f)
            brain.pfcParts!!.wValue.fill(0.321f)
            brain.save(file)
            val again = AetherConnectome(geometry = small)
            assertTrue(again.load(file))
            assertTrue(again.memory && again.formation!!.wCortex.all { it == 0.0123f } && again.pfcParts!!.wValue.all { it == 0.321f },
                "a checkpoint keeps the memory systems' learned weights")
            val bytes = file.readBytes()
            bytes[2 + "AetherConnectome".length + 3] = 8
            val old = File(dir, "old.bin").apply { writeBytes(bytes) }
            val older = AetherConnectome(geometry = small)
            assertTrue(older.load(old))
            assertTrue(older.formation == null && older.loops, "a pre-Phase-7 checkpoint keeps the old hippocampus and amygdala")
            older.forward(vision, audio)
        } finally {
            dir.deleteRecursively()
        }
    }
}
