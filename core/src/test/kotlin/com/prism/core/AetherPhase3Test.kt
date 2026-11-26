package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherAdex
import com.prism.launcher.aether.AetherCells
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherMicrocircuit
import com.prism.launcher.aether.LIFCortexLayer
import com.prism.launcher.aether.RecurrentLIFCortexLayer
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 3 (excitation, inhibition and the cortical microcircuit) in the Kotlin port, against
 * AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase3_parity.json`, written by the Python repo's `test_phase3.py`:
 * a circuit's construction (interneurons, masks and weights from the same counter-based streams),
 * small dense and recurrent microcircuit layers with delay lines over two chunks -- every spike,
 * the membrane and the population trace -- and TensorFlow's gradient of the second chunk with
 * respect to every weight the circuit trains, which the hand-written backward pass must reproduce;
 * and the gamma measurement. The biology itself (gamma, PV removal, balance, attention,
 * competition) is validated in Python on the model the two ports share.
 */
class AetherPhase3Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase3_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")

    private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
    private fun ints(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }
    private fun bools(a: JSONArray) = BooleanArray(a.length()) { a.getBoolean(it) }
    private fun rows(a: JSONArray) = Array(a.length()) { floats(a.getJSONArray(it)) }
    private fun flat(m: Array<FloatArray>) = if (m.isEmpty()) FloatArray(0) else FloatArray(m.size * m[0].size) { m[it / m[0].size][it % m[0].size] }
    private fun boolRows(a: JSONArray) = Array(a.length()) { bools(a.getJSONArray(it)) }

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
    fun circuitIsBuiltDrawForDrawAsInPython() {
        val b = parity.getJSONObject("build")
        val c = AetherMicrocircuit.Circuit(b.getString("name"), b.getInt("n_in"), ints(b.getJSONArray("e_lamina")),
            bools(b.getJSONArray("ff_row")), bools(b.getJSONArray("ff_col")), b.getLong("seed"))
        assertContentEquals(ints(b.getJSONArray("i_lamina")), c.iLamina, "interneurons' laminae")
        assertContentEquals(ints(b.getJSONArray("i_subtype")), c.iSubtype, "interneurons' classes")
        val signed = flat(rows(b.getJSONArray("signed")))
        val got = c.signedDense()
        for (k in signed.indices) assertEquals(signed[k] > 0f, got[k] > 0f, "excitatory synapse $k")
        for (k in signed.indices) assertEquals(signed[k] < 0f, got[k] < 0f, "inhibitory synapse $k")
        close(signed, got, "local weights", 1e-5f)
        val ffMask = flat(rows(b.getJSONArray("ff_mask")))
        assertContentEquals(ffMask, c.ffMask.arr, "feed-forward inhibition mask")
        close(flat(rows(b.getJSONArray("ff_inhibitory"))), c.ffInhibitory.arr, "feed-forward inhibition", 1e-5f)
    }

    private fun layerCase(recurrent: Boolean) {
        val c = parity.getJSONObject(if (recurrent) "recurrent" else "dense")
        val nIn = c.getInt("n_in"); val n = c.getInt("n")
        val layer: LIFCortexLayer = if (recurrent) RecurrentLIFCortexLayer(nIn, n, noiseStd = 0f) else LIFCortexLayer(nIn, n, noiseStd = 0f)
        flat(rows(c.getJSONArray("weights"))).copyInto(layer.weights.data.arr)
        layer.biases.fill(0.03f)
        layer.thresholdVariable = c.getDouble("theta").toFloat()
        val ffMaskRows = boolRows(c.getJSONArray("ff_mask"))
        val ffMask = BooleanArray(nIn * n) { ffMaskRows[it / n][it % n] }
        val ff = listOf(AetherCells.DelayLine(2, ffMask), AetherCells.DelayLine(4, BooleanArray(ffMask.size) { !ffMask[it] }))
        val rec = if (recurrent) listOf(AetherCells.DelayLine(1, BooleanArray(n * n) { true })) else null
        if (recurrent) flat(rows(c.getJSONArray("recurrent_weights"))).copyInto((layer as RecurrentLIFCortexLayer).recurrentWeights.data.arr)
        val typesJson = c.getJSONArray("types")
        val types = List(typesJson.length()) { typesJson.getString(it) }
        val dense = AetherAdex.Dense(layer, types, ff, rec)
        layer.adex = dense
        val circuit = AetherMicrocircuit.Circuit(c.getString("name"), nIn, ints(c.getJSONArray("e_lamina")),
            bools(c.getJSONArray("ff_row")), bools(c.getJSONArray("ff_col")), c.getLong("seed"))
        val micro = AetherAdex.Micro(dense, circuit, types)
        dense.micro = micro
        circuit.vipDrive = c.getDouble("vip_drive").toFloat()
        floats(c.getJSONArray("feedback")).copyInto(circuit.feedback)

        val inputs = rows(c.getJSONArray("inputs"))
        val half = inputs.size / 2
        fun seq(from: Int) = SpikeSequence(half, nIn, 1, 1).also { s -> for (t in 0 until half) inputs[from + t].copyInto(s[t].data) }
        val out1 = layer.forward(seq(0), 0.85f)
        val lfp1 = micro.lastLfp
        AetherAdex.recordGradients = true
        val out2 = try { layer.forward(seq(half), 0.85f) } finally { AetherAdex.recordGradients = false }
        val lfp2 = micro.lastLfp
        val label = if (recurrent) "recurrent" else "dense"
        val want = rows(c.getJSONArray("spikes"))
        var mismatched = 0
        for (t in 0 until 2 * half) for (j in 0 until n) {
            val got = if (t < half) out1[t][j] else out2[t - half][j]
            if (got != want[t][j]) mismatched++
        }
        assertEquals(0, mismatched, "$label microcircuit: every pyramidal spike as in Python")
        val lfp = floats(c.getJSONArray("lfp"))
        for (t in 0 until 2 * half) assertEquals(lfp[t], if (t < half) lfp1[t] else lfp2[t - half], 1e-6f, "$label population trace[$t]")
        val v = floats(c.getJSONArray("v"))
        for (j in v.indices) assertEquals(v[j], micro.cell.v[j], 1e-3f * maxOf(1f, abs(v[j])), "$label final v[$j] (interneurons too)")

        // The hand-written backward pass against TensorFlow's tape.
        val coef = rows(c.getJSONArray("coef"))
        layer.zeroGrad()
        layer.backward(SpikeSequence(half, n, 1, 1).also { s -> for (t in 0 until half) coef[t].copyInto(s[t].data) })
        close(flat(rows(c.getJSONArray("grad_weights"))), layer.weightGrad.data.arr, "$label dL/dW (feed-forward magnitudes)")
        close(floats(c.getJSONArray("grad_biases")), layer.biasGrad, "$label dL/db")
        val blocks = c.getJSONArray("grad_recurrent")
        for (k in 0 until blocks.length()) {
            val wantBlock = flat(rows(blocks.getJSONArray(k)))
            if (wantBlock.any { it != 0f }) close(wantBlock, micro.recurrentGrad[k], "$label dL/d(column $k local weights)")
            else assertTrue(micro.recurrentGrad[k].all { it == 0f }, "$label column $k: no gradient where Python has none")
        }
        if (recurrent) close(flat(rows(c.getJSONArray("grad_recurrent_weights"))),
            (layer as RecurrentLIFCortexLayer).recurrentWeightGrad.data.arr, "$label dL/dW_rec (E->E of the circuit)")
    }

    @Test fun denseMicrocircuitMatchesPythonForwardAndBackward() = layerCase(false)
    @Test fun recurrentMicrocircuitMatchesPythonForwardAndBackward() = layerCase(true)

    @Test
    fun gammaIsMeasuredAsInPython() {
        val g = parity.getJSONObject("gamma")
        val m = AetherMicrocircuit.measureGamma(floats(g.getJSONArray("trace")), g.getDouble("dt_ms").toFloat())
        assertEquals(g.getBoolean("enough"), m.enough)
        assertEquals(g.getDouble("hz").toFloat(), m.hz, 1e-3f, "peak frequency")
        assertEquals(g.getDouble("power").toFloat(), m.power, 1e-3f * g.getDouble("power").toFloat(), "peak power ratio")
        val dp = abs(g.getDouble("phase").toFloat() - m.phase)
        assertTrue(minOf(dp, (2 * Math.PI).toFloat() - dp) < 1e-3f, "phase ${m.phase} vs ${g.getDouble("phase")}")
    }

    @Test
    fun aMicrocircuitBrainMeasuresItsGammaAndKeepsItsCircuit() {
        val small = AetherGeometry(4, 8, 16, 128, 128, 256, 256, 128, 16)
        val brain = AetherConnectome(geometry = small)
        assertTrue(brain.microcircuit, "a new brain has its microcircuits")
        val frames = 24
        val rng = Random(0)
        val audio = SpikeSequence(frames, brain.auditoryInputDim, 1, 1).also { s ->
            for (t in 0 until frames) for (k in 0 until brain.auditoryInputDim) s[t].data[k] = if (rng.nextDouble() < 0.05) 1f else 0f
        }
        val r = brain.forward(null, audio)
        assertEquals(frames, r.responseBroca.steps)
        assertTrue(r.internalDensity.isFinite())
        assertTrue(brain.microcircuits.size >= 6, "cortical areas, hippocampus and cerebellum: ${brain.microcircuits.keys}")
        assertTrue(brain.neuromod.microcircuit, "attention acts through VIP cells")
        val pfc = brain.microcircuits.getValue("executive.layer3")
        assertEquals(frames * AetherCells.substeps(), pfc.lastLfp.size, "the prefrontal circuit's population trace covers the pass")
        assertTrue(brain.neuromod.gammaPower.isFinite() && brain.neuromod.gammaHz > 0f, "gamma measured: ${brain.neuromod.gammaHz} Hz")
        val laminae = pfc.mc.eLamina.toSet()
        assertTrue(laminae.size >= 3, "the prefrontal area has laminae from its fates: $laminae")

        val dir = File(System.getProperty("java.io.tmpdir"), "aether-phase3-${System.nanoTime()}").apply { mkdirs() }
        try {
            for (micro in brain.microcircuits.values) for (block in micro.mc.recurrent) for (k in block.indices) block[k] *= 1.01f
            val marked = brain.microcircuits.toSortedMap().values.flatMap { m -> m.mc.recurrent.map { it.copyOf() } + listOf(m.mc.ffInhibitory.copyOf()) }
            val file = File(dir, "brain.bin")
            brain.save(file)
            val again = AetherConnectome(geometry = small)
            assertTrue(again.load(file))
            assertTrue(again.microcircuit && again.microcircuits.isNotEmpty(), "a checkpoint keeps its circuit")
            val restored = again.microcircuits.toSortedMap().values.flatMap { m -> m.mc.recurrent + listOf(m.mc.ffInhibitory) }
            assertEquals(marked.size, restored.size)
            for ((a, b) in marked.zip(restored)) assertContentEquals(a, b.arr, "the circuit's own weights come back")

            // A file from before Phase 3 (format 4) keeps the point-neuron circuit it was trained with.
            val bytes = file.readBytes()
            val versionAt = 2 + "AetherConnectome".length
            bytes[versionAt + 3] = 4
            val old = File(dir, "old.bin").apply { writeBytes(bytes) }
            val older = AetherConnectome(geometry = small)
            assertTrue(older.load(old))
            assertTrue(!older.microcircuit, "a pre-Phase-3 checkpoint is a point-neuron circuit")
            older.forward(null, audio)
            assertTrue(older.microcircuits.isEmpty() && !older.neuromod.microcircuit)
        } finally {
            dir.deleteRecursively()
        }
    }
}
