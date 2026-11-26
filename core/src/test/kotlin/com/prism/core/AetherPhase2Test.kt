package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherAdex
import com.prism.launcher.aether.AetherCells
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.LIFCortexLayer
import com.prism.launcher.aether.RecurrentLIFCortexLayer
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 2 (real time, real synapses) in the Kotlin port, against AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase2_parity.json`, written by the Python repo's `test_phase2.py`:
 * single-cell traces under every kind of drive, NMDA occupancy, delay quantisation, dense and
 * recurrent AdEx layers with delay lines and k-WTA -- and TensorFlow's gradient of those layers,
 * which the hand-written backward pass here must reproduce. The Allen Cell Types features the
 * Python validated are recomputed from the Kotlin cells; the attractor and balanced-input
 * validations are rerun on the Kotlin layers with their own random streams.
 */
class AetherPhase2Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase2_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")

    private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
    private fun rows(a: JSONArray) = Array(a.length()) { floats(a.getJSONArray(it)) }
    private fun bools(a: JSONArray) = Array(a.length()) { r -> a.getJSONArray(r).let { row -> BooleanArray(row.length()) { row.getBoolean(it) } } }
    private fun flat(m: Array<FloatArray>) = FloatArray(m.size * m[0].size) { m[it / m[0].size][it % m[0].size] }
    private fun flatB(m: Array<BooleanArray>) = BooleanArray(m.size * m[0].size) { m[it / m[0].size][it % m[0].size] }

    @Test
    fun cellsMatchPythonStepForStep() {
        val cells = parity.getJSONObject("cells")
        for (name in cells.keys()) {
            val c = cells.getJSONObject(name)
            val e = rows(c.getJSONArray("e")); val i = rows(c.getJSONArray("i"))
            val d = rows(c.getJSONArray("direct")); val nm = rows(c.getJSONArray("nmda"))
            val wantV = rows(c.getJSONArray("v")); val wantS = rows(c.getJSONArray("spikes"))
            val theta = c.getDouble("theta").toFloat()
            val model = AetherCells.CellModel(4, List(4) { name })
            val spikes = FloatArray(4); val margin = FloatArray(4)
            var mismatched = 0
            for (t in e.indices) {
                val anon = FloatArray(4) { e[t][it] * 0.3f }
                model.step(anon, i[t], d[t], theta, e[t], nm[t], spikes, margin)
                for (j in 0 until 4) if (spikes[j] != wantS[t][j]) mismatched++
                if (mismatched == 0) for (j in 0 until 4) {
                    assertEquals(wantV[t][j], model.v[j], 2e-4f * maxOf(1f, abs(wantV[t][j])), "$name v[$t][$j]")
                }
            }
            assertEquals(0, mismatched, "$name: every spike at the same step as Python")
        }
    }

    @Test
    fun nmdaOccupancyAndDelaysMatchPython() {
        val tr = parity.getJSONObject("nmda_trace")
        val spikes = rows(tr.getJSONArray("spikes")); val want = rows(tr.getJSONArray("s"))
        val x = FloatArray(6); val s = FloatArray(6)
        for (t in spikes.indices) {
            AetherCells.nmdaTrace(x, s, spikes[t])
            for (j in 0 until 6) assertEquals(want[t][j], s[j], 1e-6f, "occupancy[$t][$j]")
        }
        val d = parity.getJSONObject("delays")
        // float64 in Python: read as doubles so the rounding to steps is the same.
        val ms = d.getJSONArray("ms").let { a -> DoubleArray(48) { a.getJSONArray(it / 8).getDouble(it % 8) } }
        val steps = AetherCells.delaySteps(ms)
        val wantSteps = d.getJSONArray("steps").let { a -> IntArray(48) { a.getJSONArray(it / 8).getInt(it % 8) } }
        assertEquals(wantSteps.toList(), steps.toList(), "delays in steps")
        val mask = flatB(bools(d.getJSONArray("mask")))
        val lines = AetherCells.delayClasses(steps, mask, AetherTuning.delayClasses)
        val wantLines = d.getJSONArray("lines")
        assertEquals(wantLines.length(), lines.size, "number of delay lines")
        for (k in lines.indices) {
            val wl = wantLines.getJSONArray(k)
            assertEquals(wl.getInt(0), lines[k].delay, "line $k delay")
            assertEquals(flatB(bools(wl.getJSONArray(1))).toList(), List(lines[k].mask.size) { lines[k].mask[it] }, "line $k members")
        }
    }

    private fun layerCase(recurrent: Boolean) {
        val c = parity.getJSONObject(if (recurrent) "recurrent" else "dense")
        val w = rows(c.getJSONArray("weights"))
        val nIn = w.size; val n = w[0].size
        val layer: LIFCortexLayer = if (recurrent) RecurrentLIFCortexLayer(nIn, n, noiseStd = 0f)
            else LIFCortexLayer(nIn, n, noiseStd = 0f, wtaK = 2, wtaBand = 2 to 7)
        flat(w).copyInto(layer.weights.data.arr)
        layer.biases.fill(0.02f)
        layer.thresholdVariable = 1f
        val ffMask = flatB(bools(c.getJSONArray("ff_mask")))
        val ff = listOf(AetherCells.DelayLine(2, ffMask), AetherCells.DelayLine(5, BooleanArray(ffMask.size) { !ffMask[it] }))
        var rec: List<AetherCells.DelayLine>? = null
        if (recurrent) {
            flat(rows(c.getJSONArray("recurrent_weights"))).copyInto((layer as RecurrentLIFCortexLayer).recurrentWeights.data.arr)
            val rm = flatB(bools(c.getJSONArray("rec_mask")))
            rec = listOf(AetherCells.DelayLine(1, rm), AetherCells.DelayLine(3, BooleanArray(rm.size) { !rm[it] }))
        }
        layer.adex = AetherAdex.Dense(layer, List(n) { listOf("RS", "IB", "FS", "LTS")[it % 4] }, ff, rec)
        val inputs = rows(c.getJSONArray("inputs"))
        fun seq(from: Int) = SpikeSequence(20, nIn, 1, 1).also { s -> for (t in 0 until 20) inputs[from + t].copyInto(s[t].data) }
        val out1 = layer.forward(seq(0), 0.85f)
        AetherAdex.recordGradients = true
        val out2 = try { layer.forward(seq(20), 0.85f) } finally { AetherAdex.recordGradients = false }
        val want = rows(c.getJSONArray("spikes"))
        var mismatched = 0
        for (t in 0 until 40) for (j in 0 until n) {
            val got = if (t < 20) out1[t][j] else out2[t - 20][j]
            if (got != want[t][j]) mismatched++
        }
        val label = if (recurrent) "recurrent" else "dense"
        assertEquals(0, mismatched, "$label AdEx layer: every spike as in Python")
        val v = floats(c.getJSONArray("v"))
        for (j in 0 until n) assertEquals(v[j], layer.adex!!.cell.v[j], 1e-3f, "$label final v[$j]")
        val hab = floats(c.getJSONArray("habituation"))
        for (k in 0 until nIn) assertEquals(hab[k], layer.habituationState[k], 1e-5f, "$label habituation[$k]")

        // The hand-written backward pass against TensorFlow's tape.
        val coef = rows(c.getJSONArray("coef"))
        layer.zeroGrad()
        layer.backward(SpikeSequence(20, n, 1, 1).also { s -> for (t in 0 until 20) coef[t].copyInto(s[t].data) })
        fun close(want: FloatArray, got: FloatArray, what: String) {
            var scale = 0f
            for (x in want) scale = maxOf(scale, abs(x))
            var worst = 0f
            for (k in want.indices) worst = maxOf(worst, abs(want[k] - got[k]))
            assertTrue(scale > 0f, "$what: the reference gradient is not zero")
            assertTrue(worst <= 2e-3f * scale, "$what: worst difference $worst against a largest gradient $scale")
        }
        close(flat(rows(c.getJSONArray("grad_weights"))), layer.weightGrad.data.arr, "$label dL/dW")
        if (recurrent) close(flat(rows(c.getJSONArray("grad_recurrent"))), (layer as RecurrentLIFCortexLayer).recurrentWeightGrad.data.arr, "$label dL/dW_rec")
    }

    @Test fun denseAdexLayerMatchesPythonForwardAndBackward() = layerCase(false)
    @Test fun recurrentAdexLayerMatchesPythonForwardAndBackward() = layerCase(true)

    /** The Allen long-square protocol on the Kotlin cells (`tests/phase2/protocols.f_i_features`). */
    private fun fI(type: String, resistance: Double, stepPa: Double = 10.0, maxPa: Double = 800.0): Triple<Double, Double, Double> {
        val amps = generateSequence(stepPa) { it + stepPa }.takeWhile { it <= maxPa + 1e-9 }.toList()
        val n = amps.size
        val model = AetherCells.CellModel(n, List(n) { type })
        val dt = AetherCells.dtMs().toFloat()
        val drive = FloatArray(n) { (amps[it].toFloat() * resistance.toFloat() / 1000f / AetherCells.THETA_MV) }
        val zero = FloatArray(n); val spikes = FloatArray(n); val margin = FloatArray(n)
        val direct = FloatArray(n)
        repeat(Math.round(200.0 / dt).toInt()) { model.step(zero, zero, zero, 1f, null, null, spikes, margin) }
        val times = Array(n) { ArrayList<Double>() }
        for (step in 0 until Math.round(1000.0 / dt).toInt()) {
            for (j in 0 until n) direct[j] = drive[j] * dt / model.tauM[j]
            model.step(zero, zero, direct, 1f, null, null, spikes, margin)
            for (j in 0 until n) if (spikes[j] > 0.5f) times[j].add(step * dt.toDouble())
        }
        val counts = times.map { it.size.toDouble() }
        val first = counts.indexOfFirst { it > 0 }
        val rheo = amps[first]
        val fit = amps.indices.filter { amps[it] >= rheo && amps[it] <= rheo + 200.0 && counts[it] > 0 }
        val mx = fit.map { amps[it] }.average(); val my = fit.map { counts[it] }.average()
        val slope = fit.sumOf { (amps[it] - mx) * (counts[it] - my) } / fit.sumOf { (amps[it] - mx) * (amps[it] - mx) }
        val hero = amps.indices.first { amps[it] >= rheo + 39.0 && amps[it] <= rheo + 61.0 }
        val isi = times[hero].zipWithNext { a, b -> b - a }
        val adapt = if (isi.size < 2) Double.NaN else isi.zipWithNext { a, b -> (b - a) / (b + a) }.average()
        return Triple(rheo, slope, adapt)
    }

    @Test
    fun cellTypesReproduceTheAllenFitInKotlin() {
        val allen = fixture.getJSONObject("allen")
        for (type in allen.keys()) {
            val a = allen.getJSONObject(type)
            val (rheo, slope, adapt) = fI(type, a.getDouble("resistance"))
            assertEquals(a.getDouble("rheobase"), rheo, 1e-9, "$type rheobase")
            assertEquals(a.getDouble("slope"), slope, 0.02 * abs(a.getDouble("slope")), "$type f-I slope")
            assertEquals(a.getDouble("adaptation"), adapt, 0.01, "$type adaptation index")
            println("$type: rheobase $rheo pA, slope ${"%.3f".format(slope)} Hz/pA, adaptation ${"%.3f".format(adapt)}")
        }
    }

    @Test
    fun balancedInputFiresIrregularly() {
        val rng = Random(5)
        val cells = 200; val kE = 800; val kI = 200; val rate = 5.0; val jE = 0.1f
        val dt = AetherCells.dtMs()
        val driveE = AetherCells.E_AMPA - AetherCells.V_MID; val driveI = AetherCells.V_MID - AetherCells.E_GABA_A
        val g = (1.6 * (kE.toDouble() / kI) * ((AetherCells.E_AMPA - 1.0) / driveE) / ((1.0 - AetherCells.E_GABA_A) / driveI)).toFloat()
        val model = AetherCells.CellModel(cells, List(cells) { "RS" })
        val e = FloatArray(cells); val i = FloatArray(cells); val zero = FloatArray(cells)
        val spikes = FloatArray(cells); val margin = FloatArray(cells)
        val times = Array(cells) { ArrayList<Double>() }
        fun poisson(lambda: Double): Int { var k = 0; var p = Math.exp(-lambda); var s = p; val u = rng.nextDouble(); while (u > s) { k++; p *= lambda / k; s += p }; return k }
        val steps = Math.round(10_000.0 / dt).toInt()
        for (step in 0 until steps) {
            for (j in 0 until cells) {
                e[j] = poisson(kE * rate * dt / 1000.0) * jE
                i[j] = poisson(kI * rate * dt / 1000.0) * jE * g
            }
            model.step(e, i, zero, 1f, null, null, spikes, margin)
            if (step * dt >= 500.0) for (j in 0 until cells) if (spikes[j] > 0.5f) times[j].add(step * dt)
        }
        val cvs = times.filter { it.size >= 10 }.map { t ->
            val isi = t.zipWithNext { a, b -> b - a }
            val m = isi.average()
            sqrt(isi.sumOf { (it - m) * (it - m) } / isi.size) / m
        }.sorted()
        val median = cvs[cvs.size / 2]
        val hz = times.sumOf { it.size } / cells.toDouble() / 9.5
        println("balanced input: median ISI CV ${"%.3f".format(median)} over ${cvs.size} cells at ${"%.1f".format(hz)} Hz")
        assertTrue(median in 0.8..1.2, "ISI CV near 1 under balanced input, was $median")
        assertTrue(hz in 1.0..20.0, "at a cortical rate, was $hz Hz")
    }

    /**
     * The prefrontal microcircuit of `tests/phase2/protocols.ATTRACTOR` on the Kotlin AdEx layer: 320
     * pyramidal cells, 80 tonically active interneurons, a 64-cell Hebbian assembly, membrane noise,
     * NMDA-rich synapses and muscarinic suppression of adaptation. Returns (assembly rate over the
     * delay, fraction of 100 ms delay bins in the up-state, mean up-state rate).
     */
    private fun attractor(seed: Long, cue: Boolean = true, nmda: Boolean = true, ampaOnly: Boolean = false): Triple<Double, Double, Double> {
        val nE = 320; val nI = 80; val asm = 64; val n = nE + nI
        val rng = Random(seed)
        val layer = RecurrentLIFCortexLayer(n, n, noiseStd = 0.15f, rng = Random(seed + 1000))
        layer.weights.fill(0f)
        for (k in 0 until n) layer.weights[k, k] = 8f
        for (k in nE until n) layer.biases[k] = 0.08f
        fun jitter() = maxOf(0.2, 1.0 + 0.2 * rng.nextGaussian()).toFloat()
        val rw = layer.recurrentWeights
        for (pre in 0 until n) for (post in 0 until n) {
            rw[pre, post] = when {
                pre == post -> 0f
                pre < asm && post < asm -> 1.3f * jitter()
                pre < nE && post < nE -> 0.01f * jitter()
                pre < nE -> 0.075f * jitter()
                post < nE -> -1.0f * jitter()
                else -> -0.15f * jitter()
            }
        }
        layer.thresholdVariable = 1f
        layer.adex = AetherAdex.Dense(layer, List(n) { if (it < nE) "RS" else "FS" }, null,
            listOf(AetherCells.DelayLine(2, BooleanArray(n * n) { true })))
        val cell = layer.adex!!.cell
        if (!nmda) cell.nmdaScale = 0f
        cell.adaptationScale = 0.3f
        val cueSteps = 100; val delaySteps = 1000
        val input = SpikeSequence(cueSteps + delaySteps, n, 1, 1)
        if (cue) for (t in 0 until cueSteps) for (k in 0 until asm) if (rng.nextDouble() < 0.1) input[t].data[k] = 1f
        val savedFraction = AetherTuning.ampaFraction
        val savedLateral = AetherTuning.recurrentLateralInhibition
        AetherTuning.recurrentLateralInhibition = 0f      // the protocol's layer has none
        AetherTuning.ampaFraction = if (ampaOnly) 1f else 0.1f
        val out = try { layer.forward(input, 0f) } finally {
            AetherTuning.ampaFraction = savedFraction; AetherTuning.recurrentLateralInhibition = savedLateral
        }
        val start = cueSteps + 200
        val rates = (start until cueSteps + delaySteps).map { t -> (0 until asm).sumOf { out[t][it].toDouble() } / asm * 1000.0 }
        val bins = rates.chunked(100).filter { it.size == 100 }.map { it.average() }
        val up = bins.filter { it > 10.0 }
        return Triple(rates.average(), up.size.toDouble() / bins.size, if (up.isEmpty()) 0.0 else up.average())
    }

    @Test
    fun nmdaHoldsAPrefrontalAssemblyThroughADelay() {
        val seeds = listOf(3L, 4L, 5L)
        fun mean(f: (Long) -> Triple<Double, Double, Double>) = seeds.map(f).let { r ->
            Triple(r.map { it.first }.average(), r.map { it.second }.average(), r.map { it.third }.average())
        }
        val intact = mean { attractor(it) }
        val uncued = mean { attractor(it, cue = false) }
        val ap5 = mean { attractor(it, nmda = false) }
        val ampa = mean { attractor(it, ampaOnly = true) }
        fun show(r: Triple<Double, Double, Double>) = "${"%.1f".format(r.first)} Hz (up ${"%.0f".format(100 * r.second)}% at ${"%.0f".format(r.third)} Hz)"
        println("attractor: cued ${show(intact)}, uncued ${show(uncued)}, AP5 ${show(ap5)}, AMPA-only ${show(ampa)}")
        assertTrue(intact.first >= 10.0, "a cue leaves the assembly active through the delay")
        assertTrue(uncued.first < 0.25 * intact.first, "only after a cue")
        assertTrue(ap5.first < 0.25 * intact.first, "AP5 abolishes it")
        assertTrue(ampa.first < 0.25 * intact.first || ampa.third > 150.0, "AMPA alone gives no stable moderate state")
        // The up-state's rate and occupancy are reported, as targets, not asserted (see the Python suite).
    }

    @Test
    fun anAdexBrainRunsOnTheFrameClockAndRemembersItsModel() {
        val small = AetherGeometry(4, 8, 16, 128, 128, 256, 256, 128, 16)
        val brain = AetherConnectome(geometry = small)
        assertEquals("adex", brain.neuronModel)
        val frames = 6
        val rng = Random(0)
        val audio = SpikeSequence(frames, brain.auditoryInputDim, 1, 1).also { s ->
            for (t in 0 until frames) for (k in 0 until brain.auditoryInputDim) s[t].data[k] = if (rng.nextDouble() < 0.05) 1f else 0f
        }
        val r = brain.forward(null, audio)
        assertEquals(frames, r.responseBroca.steps, "the voice comes back per frame")
        assertEquals(frames, brain.lastCharEvidence.size, "evidence per frame")
        assertTrue(r.internalDensity.isFinite())
        val k = AetherCells.substeps()
        assertEquals(10, k, "ten 1 ms membrane steps per 10 ms frame")
        assertEquals(AetherTuning.regionalTargetTemporal * 0.1f, brain.regionalTargetMap.getValue("temporal"), 1e-7f,
            "firing targets are frequencies, rescaled to the membrane step")

        val dir = File(System.getProperty("java.io.tmpdir"), "aether-phase2-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "brain.bin")
            brain.save(file)
            val again = AetherConnectome(geometry = small)
            again.neuronModel = "lif"
            assertTrue(again.load(file))
            assertEquals("adex", again.neuronModel, "a checkpoint keeps its neuron model")
            brain.neuronModel = "lif"
            brain.save(file)
            val lif = AetherConnectome(geometry = small)
            assertTrue(lif.load(file))
            assertEquals("lif", lif.neuronModel)
            lif.forward(null, audio)
            assertTrue(lif.integrationLayer.adex == null, "a LIF brain runs the original layers")
        } finally {
            dir.deleteRecursively()
        }
    }
}
