package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherAdex
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherMicrocircuit
import com.prism.launcher.aether.AetherPlasticity
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.ConvLIFCortexLayer
import com.prism.launcher.aether.LIFCortexLayer
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 5 (synaptic plasticity) in the Kotlin port, against AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase5_parity.json`, written by the Python repo's `test_phase5.py`:
 * the triplet rule's eligibility, traces and BCM rates for both regions' parameters on designed
 * trains; the voltage rule on a membrane trace; a microcircuit area's pass into eligibility (its
 * feed-forward synapses, its local excitatory ones and its Vogels inhibitory update), then dopamine
 * converting it and hours passing (early changes fading or captured); and a convolution's kernel
 * eligibility. The biology (Bi & Poo's window, Sjostrom's frequency dependence, distal reward,
 * inhibitory balance, tagging and capture) is validated in Python on the model the two ports share.
 */
class AetherPhase5Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase5_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")

    private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
    private fun ints(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }
    private fun rows(a: JSONArray) = Array(a.length()) { floats(a.getJSONArray(it)) }
    private fun flat(m: Array<FloatArray>) = if (m.isEmpty()) FloatArray(0) else FloatArray(m.size * m[0].size) { m[it / m[0].size][it % m[0].size] }
    private fun flatAny(a: JSONArray): FloatArray {
        val out = ArrayList<Float>()
        fun walk(x: Any) { if (x is JSONArray) for (k in 0 until x.length()) walk(x.get(k)) else out.add((x as Number).toFloat()) }
        walk(a)
        return out.toFloatArray()
    }

    private fun close(want: FloatArray, got: FloatArray, what: String, rel: Float = 2e-3f) {
        assertEquals(want.size, got.size, "$what: size")
        var scale = 0f
        for (x in want) scale = maxOf(scale, abs(x))
        var worst = 0f
        for (k in want.indices) worst = maxOf(worst, abs(want[k] - got[k]))
        assertTrue(scale > 0f, "$what: the reference is not zero")
        assertTrue(worst <= rel * scale, "$what: worst difference $worst against a largest value $scale")
    }

    @Test
    fun theFixtureSharesTheClock() {
        assertEquals(parity.getDouble("sim_dt_ms").toFloat(), AetherTuning.simDtMs, "the fixture's step")
    }

    @Test
    fun tripletRuleMatchesPythonForBothRegions() {
        val cases = parity.getJSONArray("triplet")
        for (c in 0 until cases.length()) {
            val case = cases.getJSONObject(c)
            val rule = case.getString("rule")
            val pre = rows(case.getJSONArray("pre")); val post = rows(case.getJSONArray("post"))
            val s = AetherPlasticity.Synapses(rule, pre[0].size, post[0].size, false, null)
            s.active = true
            floats(case.getJSONArray("rate_before")).copyInto(s.rate)
            AetherPlasticity.accumulate(s, pre, post, 1f)
            close(flatAny(case.getJSONArray("elig")), s.elig.arr, "$rule eligibility", 1e-4f)
            close(floats(case.getJSONArray("rate_after")), s.rate, "$rule BCM running rate", 1e-5f)
            val pt = case.getJSONArray("pre_traces"); val qt = case.getJSONArray("post_traces")
            close(floats(pt.getJSONArray(0)), s.r1, "$rule presynaptic r1", 1e-5f)
            close(floats(pt.getJSONArray(1)), s.r2, "$rule presynaptic r2", 1e-5f)
            close(floats(qt.getJSONArray(0)), s.o1, "$rule postsynaptic o1", 1e-5f)
            close(floats(qt.getJSONArray(1)), s.o2, "$rule postsynaptic o2", 1e-5f)
        }
    }

    @Test
    fun voltageRuleMatchesPython() {
        val c = parity.getJSONObject("voltage")
        val pre = rows(c.getJSONArray("pre")); val membrane = rows(c.getJSONArray("membrane"))
        val s = AetherPlasticity.Synapses("cortex", pre[0].size, membrane[0].size, false, null)
        s.active = true
        val rule = AetherTuning.plasticityRule
        AetherTuning.plasticityRule = "voltage"
        try {
            AetherPlasticity.accumulate(s, pre, Array(pre.size) { FloatArray(membrane[0].size) }, 1f, membrane)
        } finally {
            AetherTuning.plasticityRule = rule
        }
        close(flatAny(c.getJSONArray("elig")), s.elig.arr, "voltage-rule eligibility", 1e-4f)
    }

    @Test
    fun aMicrocircuitAreaLearnsAsInPython() {
        val c = parity.getJSONObject("area")
        val nIn = c.getInt("n_in"); val nE = c.getInt("n_e")
        val layer = LIFCortexLayer(nIn, nE, noiseStd = 0f)
        flat(rows(c.getJSONArray("weights"))).copyInto(layer.weights.data.arr)
        layer.biases.fill(0f)
        layer.thresholdVariable = 1f
        val lam = ints(c.getJSONArray("e_lamina"))
        val types = lam.map { if (it == AetherMicrocircuit.L5) "IB" else "RS" }
        val dense = AetherAdex.Dense(layer, types, null, null)
        layer.adex = dense
        val circuit = AetherMicrocircuit.Circuit(c.getString("name"), nIn, lam, BooleanArray(nIn) { true },
            floats(c.getJSONArray("ff_col")).let { f -> BooleanArray(f.size) { f[it] > 0.5f } }, c.getLong("seed"))
        dense.micro = AetherAdex.Micro(dense, circuit, types)
        val blocksBefore = c.getJSONArray("blocks_before")
        for (k in 0 until blocksBefore.length())
            close(flatAny(blocksBefore.getJSONArray(k)), circuit.recurrent[k].arr, "column $k's circuit as built", 1e-6f)
        val s = AetherPlasticity.Synapses("cortex", nIn, nE, false, circuit)
        s.active = true
        s.gate = c.getDouble("gate").toFloat()
        layer.plastic = s

        val inputs = rows(c.getJSONArray("inputs"))
        val out = layer.forward(SpikeSequence(inputs.size, nIn, 1, 1).also { q -> for (t in inputs.indices) inputs[t].copyInto(q[t].data) }, 0f)
        val want = rows(c.getJSONArray("spikes"))
        var mismatched = 0
        var fired = 0
        for (t in inputs.indices) for (j in 0 until nE) {
            if (out[t][j] != want[t][j]) mismatched++
            if (out[t][j] > 0f) fired++
        }
        assertEquals(0, mismatched, "every pyramidal spike as in Python")
        assertTrue(fired > 0, "the area fires")
        close(flatAny(c.getJSONArray("elig")), s.elig.arr, "feed-forward eligibility")
        val local = c.getJSONArray("local"); val istdp = c.getJSONArray("istdp")
        var checked = 0
        for (k in 0 until local.length()) {
            val wl = flatAny(local.getJSONArray(k)); val wi = flatAny(istdp.getJSONArray(k))
            if (wl.any { it != 0f }) { close(wl, s.local!![k].arr, "column $k's local eligibility"); checked++ }
            if (wi.any { it != 0f }) { close(wi, s.istdp!![k], "column $k's Vogels update"); checked++ }
        }
        assertTrue(checked > 0, "the circuit's own synapses learn")
        close(floats(c.getJSONArray("rate")), s.rate, "BCM running rate", 1e-5f)

        val n = nE
        val mask = FloatArray(nIn * n) { k -> layer.synapticMask.data[k] * circuit.ffRow[k / n] * circuit.ffCol[k % n] }
        AetherPlasticity.apply(s, layer.weights.data.arr, mask, dense.dale, c.getDouble("dopamine").toFloat(), c.getDouble("rate_eta").toFloat())
        AetherPlasticity.advance(s, layer.weights.data.arr, c.getDouble("advance_ms"), c.getDouble("proteins").toFloat())
        val w0 = flat(rows(c.getJSONArray("weights_before")))
        val wantW = flat(rows(c.getJSONArray("weights_after")))
        close(FloatArray(w0.size) { wantW[it] - w0[it] }, FloatArray(w0.size) { layer.weights.data[it] - w0[it] },
            "weight change after dopamine and 30 minutes")
        close(flat(rows(c.getJSONArray("early_after"))), s.early.arr, "early (uncaptured) change left")
        val blocksAfter = c.getJSONArray("blocks_after")
        for (k in 0 until blocksAfter.length())
            close(flatAny(blocksAfter.getJSONArray(k)), circuit.recurrent[k].arr, "column $k's circuit after learning", 1e-5f)
    }

    @Test
    fun convolutionKernelsLearnAsInPython() {
        val c = parity.getJSONObject("conv")
        val shape = ints(c.getJSONArray("input_shape"))
        val h = shape[0]; val w = shape[1]; val ch = shape[2]
        val filters = c.getInt("filters"); val kernel = c.getInt("kernel"); val stride = c.getInt("stride")
        val oh = (h + stride - 1) / stride; val ow = (w + stride - 1) / stride
        val s = AetherPlasticity.Spatial("cortex", ch, h, w, filters, oh, ow, kernel, stride)
        s.active = true
        // Python's frames are channels-last; the port's are channel-major.
        val x = rows(c.getJSONArray("inputs")).map { f -> FloatArray(f.size) { k -> val q = k / (h * w); val p = k % (h * w); f[p * ch + q] } }
        val y = rows(c.getJSONArray("spikes")).map { f -> FloatArray(f.size) { k -> val q = k / (oh * ow); val p = k % (oh * ow); f[p * filters + q] } }
        AetherPlasticity.accumulateSpatial(s, x.toTypedArray(), y.toTypedArray())
        close(flatAny(c.getJSONArray("elig")), s.elig, "kernel eligibility", 1e-4f)
        close(floats(c.getJSONArray("rate")), s.rate, "per-filter BCM rate", 1e-5f)
    }

    @Test
    fun aBrainLearnsByThreeFactorsAndKeepsItsEarlyChanges() {
        val small = AetherGeometry(4, 8, 16, 128, 128, 256, 256, 128, 16)
        val dir = File(System.getProperty("java.io.tmpdir"), "aether-phase5-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "brain.bin")
            val early = learnAndSave(small, file)
            reloadAndCheck(small, file, early)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** A new brain's plasticity: installed, gated, eligible after a pass, converted by dopamine, aged; saved to [file]. */
    private fun learnAndSave(small: AetherGeometry, file: File): FloatArray {
        val brain = AetherConnectome(geometry = small)
        val frames = 20
        val rng = Random(1)
        val audio = SpikeSequence(frames, brain.auditoryInputDim, 1, 1).also { s ->
            for (t in 0 until frames) for (k in 0 until brain.auditoryInputDim) s[t].data[k] = if (rng.nextDouble() < 0.05) 1f else 0f
        }
        brain.forward(null, audio)                                     // configures the cells
        assertNull(brain.cerebellum.plastic, "the cerebellum keeps its delta rule")
        val hip = assertNotNull(brain.hippocampus.plastic, "the hippocampus learns")
        assertEquals("hippocampus", hip.rule, "by its own rule")
        assertTrue(brain.visualCortex.layers.filterIsInstance<ConvLIFCortexLayer>().all { it.plastic != null }, "V1-V3's kernels learn")
        val layers = brain.plasticLayers().filterIsInstance<LIFCortexLayer>()
        assertTrue(layers.size >= 5, "the AdEx dense layers learn: ${layers.size}")
        assertTrue(layers.none { it.plastic!!.eligStore.allocated }, "learning is off by default, and costs no memory")

        brain.setLearning(true)
        val gain = brain.neuromod.plasticityGain()                    // at the pass's start
        brain.forward(null, audio)
        if (AetherTuning.neuromodEnabled)
            assertEquals(gain, hip.gate, 1e-6f, "acetylcholine and noradrenaline gate eligibility")
        val eligible = layers.filter { l -> l.plastic!!.elig.arr.any { it != 0f } }
        assertTrue(eligible.isNotEmpty(), "a pass leaves eligibility")
        val broca = eligible.first()
        val before = broca.weights.data.copyOf()
        brain.applyPlasticity(0.5f)
        assertEquals(1f, brain.proteins, "a large reward prediction error releases proteins")
        var moved = 0.0
        for (k in before.indices) moved += abs(broca.weights.data[k] - before[k])
        assertTrue(moved > 0.0, "dopamine converts eligibility into weight change")
        val early = broca.plastic!!.early.arr
        assertTrue(early.any { it != 0f }, "the change is early")
        val earlySum = early.sumOf { abs(it).toDouble() }
        brain.advancePlasticityTime(AetherTuning.prpTauMs.toDouble())
        assertEquals(exp(-1.0).toFloat(), brain.proteins, 1e-5f, "proteins decay over their time constant")
        val afterSum = early.sumOf { abs(it).toDouble() }
        assertTrue(afterSum < earlySum, "early changes fade or are captured over an hour ($earlySum -> $afterSum)")
        assertTrue(broca.plastic!!.elig.arr.all { abs(it) < 1e-6f }, "eligibility has long gone after an hour")
        brain.save(file)
        return early.copyOf()
    }

    /** The checkpoint keeps the early changes (format 7); the same file as format 6 loads with none. */
    private fun reloadAndCheck(small: AetherGeometry, file: File, early: FloatArray) {
        run {
            val again = AetherConnectome(geometry = small)
            assertTrue(again.load(file))
            val found = again.plasticLayers().filterIsInstance<LIFCortexLayer>().any { l ->
                val e = l.plastic!!.early
                e.size == early.size && e.indices.all { e[it] == early[it] }
            }
            assertTrue(found, "a checkpoint keeps its early changes")
        }
        val bytes = file.readBytes()
        bytes[2 + "AetherConnectome".length + 3] = 6
        val old = File(file.parentFile, "old.bin").apply { writeBytes(bytes) }
        val older = AetherConnectome(geometry = small)
        assertTrue(older.load(old))
        assertTrue(older.plasticLayers().all { l -> (l as? LIFCortexLayer)?.plastic?.earlyStore?.allocated != true },
            "a pre-Phase-5 checkpoint has no early changes")

        // A LIF brain keeps the rate rule.
        val lif = AetherConnectome(geometry = small)
        lif.neuronModel = "lif"
        val audio = SpikeSequence(5, lif.auditoryInputDim, 1, 1)
        lif.forward(null, audio)
        assertTrue(lif.plasticLayers().isEmpty(), "a LIF brain has no Phase 5 synapses")
        lif.applyStdp()
    }
}
