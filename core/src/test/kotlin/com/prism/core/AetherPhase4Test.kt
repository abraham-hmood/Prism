package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherAdex
import com.prism.launcher.aether.AetherCells
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherMicrocircuit
import com.prism.launcher.aether.LIFCortexLayer
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 4 (dendrites) in the Kotlin port, against AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase4_parity.json`, written by the Python repo's `test_phase4.py`:
 * two-compartment pyramids step for step under somatic, tuft and dendritic-inhibitory input (soma,
 * tuft, spikes, events, bursts), and a dendritic microcircuit layer over two chunks with
 * burst-dependent plasticity accumulating -- every spike, event and burst, the membranes, the
 * plasticity's update and running burst probability -- and TensorFlow's gradient of the second
 * chunk. The biology (Larkum's BAC curve, the multiplexed code, attention through the tuft,
 * burst-dependent learning) is validated in Python on the model the two ports share.
 */
class AetherPhase4Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase4_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")

    private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
    private fun ints(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }
    private fun bools(a: JSONArray) = BooleanArray(a.length()) { a.getBoolean(it) }
    private fun rows(a: JSONArray) = Array(a.length()) { floats(a.getJSONArray(it)) }
    private fun flat(m: Array<FloatArray>) = if (m.isEmpty()) FloatArray(0) else FloatArray(m.size * m[0].size) { m[it / m[0].size][it % m[0].size] }
    private fun strings(a: JSONArray) = List(a.length()) { a.getString(it) }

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
    fun twoCompartmentCellsMatchPythonStepForStep() {
        val c = parity.getJSONObject("cells")
        val types = strings(c.getJSONArray("types"))
        val model = AetherCells.CellModel(types.size, types, floats(c.getJSONArray("dendrite")))
        val theta = c.getDouble("theta").toFloat()
        val e = rows(c.getJSONArray("e")); val iD = rows(c.getJSONArray("i_dend"))
        val d = rows(c.getJSONArray("direct")); val ap = rows(c.getJSONArray("apical"))
        val wantV = rows(c.getJSONArray("v")); val wantVd = rows(c.getJSONArray("v_d"))
        val wantS = rows(c.getJSONArray("spikes")); val wantE = rows(c.getJSONArray("events")); val wantB = rows(c.getJSONArray("bursts"))
        val n = types.size
        val zeros = FloatArray(n)
        val spikes = FloatArray(n); val margin = FloatArray(n)
        var bursts = 0
        for (t in e.indices) {
            model.step(zeros, zeros, d[t], theta, e[t], null, spikes, margin, null, null, iD[t], ap[t])
            for (j in 0 until n) {
                assertEquals(wantS[t][j], spikes[j], "spike[$t][$j]")
                assertEquals(wantE[t][j], model.events[j], "event[$t][$j]")
                assertEquals(wantB[t][j], model.bursts[j], "burst[$t][$j]")
                assertEquals(wantV[t][j], model.v[j], 2e-4f * maxOf(1f, abs(wantV[t][j])), "soma v[$t][$j]")
                assertEquals(wantVd[t][j], model.vD[j], 2e-4f * maxOf(1f, abs(wantVd[t][j])), "tuft v[$t][$j]")
                if (model.bursts[j] > 0f) bursts++
            }
        }
        assertTrue(bursts > 0, "the fixture's cells burst at least once (the BAC path is exercised)")
    }

    @Test
    fun dendriticMicrocircuitMatchesPythonForwardPlasticityAndBackward() {
        val c = parity.getJSONObject("layer")
        val nIn = c.getInt("n_in"); val n = c.getInt("n")
        val layer = LIFCortexLayer(nIn, n, noiseStd = 0f)
        flat(rows(c.getJSONArray("weights"))).copyInto(layer.weights.data.arr)
        layer.biases.fill(0.03f)
        layer.thresholdVariable = c.getDouble("theta").toFloat()
        val maskRows = c.getJSONArray("ff_mask")
        val ffMask = BooleanArray(nIn * n) { maskRows.getJSONArray(it / n).getBoolean(it % n) }
        val ff = listOf(AetherCells.DelayLine(2, ffMask), AetherCells.DelayLine(4, BooleanArray(ffMask.size) { !ffMask[it] }))
        val types = strings(c.getJSONArray("types"))
        val dense = AetherAdex.Dense(layer, types, ff, null)
        layer.adex = dense
        val circuit = AetherMicrocircuit.Circuit(c.getString("name"), nIn, ints(c.getJSONArray("e_lamina")),
            bools(c.getJSONArray("ff_row")), bools(c.getJSONArray("ff_col")), c.getLong("seed"),
            dendritic = floats(c.getJSONArray("dendritic")))
        val micro = AetherAdex.Micro(dense, circuit, types)
        dense.micro = micro
        circuit.vipDrive = c.getDouble("vip_drive").toFloat()
        floats(c.getJSONArray("feedback")).copyInto(circuit.feedback)
        micro.bdspActive = true

        val inputs = rows(c.getJSONArray("inputs"))
        val half = inputs.size / 2
        fun seq(from: Int) = SpikeSequence(half, nIn, 1, 1).also { s -> for (t in 0 until half) inputs[from + t].copyInto(s[t].data) }
        val out1 = layer.forward(seq(0), 0.85f)
        val ev1 = micro.lastEvents; val bu1 = micro.lastBursts
        AetherAdex.recordGradients = true
        val out2 = try { layer.forward(seq(half), 0.85f) } finally { AetherAdex.recordGradients = false }
        val ev2 = micro.lastEvents; val bu2 = micro.lastBursts
        val wantS = rows(c.getJSONArray("spikes")); val wantE = rows(c.getJSONArray("events")); val wantB = rows(c.getJSONArray("bursts"))
        var mismatched = 0
        var bursts = 0
        for (t in 0 until 2 * half) for (j in 0 until n) {
            val s = if (t < half) out1[t][j] else out2[t - half][j]
            val e = if (t < half) ev1[t][j] else ev2[t - half][j]
            val b = if (t < half) bu1[t][j] else bu2[t - half][j]
            if (s != wantS[t][j] || e != wantE[t][j] || b != wantB[t][j]) mismatched++
            if (b > 0f) bursts++
        }
        assertEquals(0, mismatched, "every pyramidal spike, event and burst as in Python")
        assertTrue(bursts > 0, "the layer bursts (its tufts receive feedback)")
        val v = floats(c.getJSONArray("v")); val vd = floats(c.getJSONArray("v_d"))
        for (j in v.indices) assertEquals(v[j], micro.cell.v[j], 1e-3f * maxOf(1f, abs(v[j])), "final soma v[$j]")
        for (j in vd.indices) assertEquals(vd[j], micro.cell.vD[j], 1e-3f * maxOf(1f, abs(vd[j])), "final tuft v[$j]")
        close(flat(rows(c.getJSONArray("bdsp_delta"))), micro.bdspDelta.arr, "burst-dependent plasticity's accumulated update", 1e-4f)
        close(floats(c.getJSONArray("bdsp_p")), micro.bdspP, "running burst probability", 1e-5f)
        close(floats(c.getJSONArray("bdsp_trace")), micro.bdspTrace, "presynaptic event trace", 1e-5f)

        val coef = rows(c.getJSONArray("coef"))
        layer.zeroGrad()
        layer.backward(SpikeSequence(half, n, 1, 1).also { s -> for (t in 0 until half) coef[t].copyInto(s[t].data) })
        close(flat(rows(c.getJSONArray("grad_weights"))), layer.weightGrad.data.arr, "dL/dW through the two-compartment layer")
        close(floats(c.getJSONArray("grad_biases")), layer.biasGrad, "dL/db")
        val blocks = c.getJSONArray("grad_recurrent")
        for (k in 0 until blocks.length()) {
            val want = flat(rows(blocks.getJSONArray(k)))
            if (want.any { it != 0f }) close(want, micro.recurrentGrad[k], "dL/d(column $k local weights)")
        }
    }

    @Test
    fun aBrainWithDendritesLearnsByBurstsAndKeepsThem() {
        val small = AetherGeometry(4, 8, 16, 128, 128, 256, 256, 128, 16)
        val dir = File(System.getProperty("java.io.tmpdir"), "aether-phase4-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "brain.bin")
            val audio = learnAndSave(small, file)
            reloadAndCheck(small, file, audio)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** A new brain with dendrites: its tufts, feedback, bursts and burst-dependent plasticity; saved to [file]. */
    private fun learnAndSave(small: AetherGeometry, file: File): SpikeSequence {
        val brain = AetherConnectome(geometry = small)
        assertTrue(brain.dendrites, "a new brain has dendrites")
        brain.setBurstPlasticity(true)
        val frames = 20
        val rng = Random(0)
        val audio = SpikeSequence(frames, brain.auditoryInputDim, 1, 1).also { s ->
            for (t in 0 until frames) for (k in 0 until brain.auditoryInputDim) s[t].data[k] = if (rng.nextDouble() < 0.05) 1f else 0f
        }
        brain.prevPfcSpikes.fill(1f)                                   // a prefrontal state to feed back
        val r = brain.forward(null, audio)
        assertTrue(r.internalDensity.isFinite())
        val two = brain.microcircuits.mapValues { (_, m) -> m.mc.dendritic.count { it > 0f } }
        assertEquals(0, two["cerebellum"] ?: 0, "the cerebellar nuclei have no tufts")
        assertTrue((two["hippocampus"] ?: 0) > 0, "hippocampal pyramids do: $two")
        for (m in brain.microcircuits.values) for (j in 0 until m.mc.nE)
            if (m.mc.eLamina[j] == AetherMicrocircuit.L4) assertEquals(0f, m.mc.dendritic[j], "L4 has no tuft (${m.mc.name})")
        for (name in listOf("parietal", "temporal.wernickes_area"))
            assertTrue(brain.microcircuits.getValue(name).mc.feedback.sum() > 0f, "prefrontal feedback reaches $name's tufts")
        val broca = brain.microcircuits.getValue("broca")
        val events = broca.lastEvents.sumOf { row -> row.sum().toDouble() }
        assertTrue(events > 0.0, "events are recorded")
        val pending = broca.bdspDelta.arr.sumOf { abs(it).toDouble() }
        val before = broca.layer.weights.data.copyOf()
        brain.applyBurstPlasticity()
        var moved = 0.0
        for (k in before.indices) moved += abs(broca.layer.weights.data[k] - before[k])
        assertTrue(pending > 0.0 && moved > 0.0 && broca.bdspDelta.arr.all { it == 0f }, "burst-dependent plasticity applied ($pending, $moved)")
        brain.save(file)
        return audio
    }

    /** The checkpoint keeps its dendrites; the same file as format 5 (before Phase 4) loads with point somata. */
    private fun reloadAndCheck(small: AetherGeometry, file: File, audio: SpikeSequence) {
        run {
            val again = AetherConnectome(geometry = small)
            again.dendrites = false
            assertTrue(again.load(file))
            assertTrue(again.dendrites, "a checkpoint keeps its dendrites")
        }
        val bytes = file.readBytes()
        bytes[2 + "AetherConnectome".length + 3] = 5
        val old = File(file.parentFile, "old.bin").apply { writeBytes(bytes) }
        val older = AetherConnectome(geometry = small)
        assertTrue(older.load(old))
        assertTrue(!older.dendrites && older.microcircuit, "a pre-Phase-4 checkpoint: microcircuits, point somata")
        older.forward(null, audio)
        assertTrue(older.microcircuits.values.all { it.cell.dendrite == null })
    }
}
