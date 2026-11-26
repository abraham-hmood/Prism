package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherBasalGanglia
import com.prism.launcher.aether.AetherCells
import com.prism.launcher.aether.AetherCerebellum
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherThalamus
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 6 (the great loops) in the Kotlin port, against AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase6_parity.json`, written by the Python repo's `test_phase6.py`:
 * an integrate-and-fire-or-burst relay step by step, a thalamic nucleus over a pass (driver, layer 6,
 * reticular drive, basal-ganglia inhibition), a basal-ganglia loop over a pass with corticostriatal
 * learning and a dopamine step, a cerebellar module over a pass with climbing-fibre learning, and the
 * layer-6 rates. The biology (burst and tonic modes, spindles and alpha, selection, the STN under
 * conflict, dopamine and Go/NoGo learning, adaptation to shifted feedback, timing, the forward model)
 * is validated in Python on the model the two ports share.
 */
class AetherPhase6Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase6_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")

    private fun floats(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
    private fun ints(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }
    private fun rows(a: JSONArray) = Array(a.length()) { floats(a.getJSONArray(it)) }
    private fun flat(m: Array<FloatArray>) = if (m.isEmpty()) FloatArray(0) else FloatArray(m.size * m[0].size) { m[it / m[0].size][it % m[0].size] }

    private fun close(want: FloatArray, got: FloatArray, what: String, rel: Float = 1e-4f) {
        assertEquals(want.size, got.size, "$what: size")
        var scale = 0f
        for (x in want) scale = maxOf(scale, abs(x))
        var worst = 0f
        for (k in want.indices) worst = maxOf(worst, abs(want[k] - got[k]))
        assertTrue(worst <= rel * maxOf(scale, 1e-6f), "$what: worst difference $worst against a largest value $scale")
    }

    private fun sameSpikes(want: Array<FloatArray>, got: Array<FloatArray>, what: String) {
        assertEquals(want.size, got.size, "$what: steps")
        var mismatched = 0
        var total = 0f
        for (t in want.indices) for (j in want[t].indices) { if (want[t][j] != got[t][j]) mismatched++; total += want[t][j] }
        assertEquals(0, mismatched, "$what: every spike as in Python")
        assertTrue(total > 0f, "$what: the reference fires")
    }

    @Test
    fun theFixtureSharesTheClock() = assertEquals(parity.getDouble("sim_dt_ms").toFloat(), AetherTuning.simDtMs)

    @Test
    fun aRelayCellStepsAsInPython() {
        val c = parity.getJSONObject("ifb")
        val inject = floats(c.getJSONArray("inject"))
        val p = AetherThalamus.tcParams()
        val v = floatArrayOf(-70f); val h = floatArrayOf(1f); val r = floatArrayOf(0f); val ca = floatArrayOf(0f)
        val out = FloatArray(2)
        val wantV = floats(c.getJSONArray("v")); val wantH = floats(c.getJSONArray("h"))
        val wantR = floats(c.getJSONArray("r")); val wantCa = floats(c.getJSONArray("ca"))
        val wantS = floats(c.getJSONArray("spike")); val wantB = floats(c.getJSONArray("burst"))
        var bursts = 0
        for (t in inject.indices) {
            AetherThalamus.step(p, v, h, r, ca, 0, 0f, inject[t], out)
            assertEquals(wantS[t], out[0], "spike[$t]")
            assertEquals(wantB[t], out[1], "burst[$t]")
            assertEquals(wantV[t], v[0], 1e-3f * maxOf(1f, abs(wantV[t])), "v[$t]")
            assertEquals(wantH[t], h[0], 1e-5f, "h[$t]")
            assertEquals(wantR[t], r[0], 1e-5f, "r[$t]")
            assertEquals(wantCa[t], ca[0], 1e-4f * maxOf(1f, abs(wantCa[t])), "ca[$t]")
            if (out[1] > 0f) bursts++
        }
        assertTrue(bursts > 0, "the trace includes a burst")
    }

    @Test
    fun aThalamicNucleusMatchesPythonOverAPass() {
        val c = parity.getJSONObject("nucleus")
        val n = AetherThalamus.Nucleus("parity", ints(c.getJSONArray("sectors")), c.getInt("trn_per_sector")).also { it.record = true }
        val bg = rows(c.getJSONArray("bg"))
        n.run(rows(c.getJSONArray("driver")), l6 = floats(c.getJSONArray("l6")), trnDrive = floats(c.getJSONArray("trn_drive")),
            bg = bg, nmTc = c.getDouble("nm_tc").toFloat(), nmTrn = c.getDouble("nm_trn").toFloat())
        sameSpikes(rows(c.getJSONArray("spikes")), n.lastSpikes, "relay spikes")
        sameSpikes(rows(c.getJSONArray("trn")), n.lastTrn, "reticular spikes")
        val wantB = rows(c.getJSONArray("bursts"))
        for (t in wantB.indices) assertContentEquals(wantB[t], n.lastBursts[t], "burst spikes at step $t")
        close(floats(c.getJSONArray("v")), n.lastV, "mean relay voltage")
        close(floats(c.getJSONArray("tc_v")), n.tcV, "final relay voltages")
        close(floats(c.getJSONArray("trn_v")), n.trnV, "final reticular voltages")
    }

    @Test
    fun aBasalGangliaLoopMatchesPythonAndLearnsFromDopamine() {
        val c = parity.getJSONObject("bg")
        val loop = AetherBasalGanglia.Loop("parity", ints(c.getJSONArray("groups")), c.getInt("channels"), c.getInt("cells"), c.getLong("seed"))
        val spread = c.getJSONObject("spread")
        for (p in AetherBasalGanglia.POPULATIONS) {
            val want = floats(spread.getJSONArray(p))
            close(want, loop.spread.getValue(p), "$p heterogeneity drawn from the shared stream", 1e-6f)
            want.copyInto(loop.spread.getValue(p))
        }
        val w1 = flat(rows(c.getJSONArray("w_d1"))); val w2 = flat(rows(c.getJSONArray("w_d2")))
        close(w1, loop.wD1, "initial D1 corticostriatal weights", 1e-6f); close(w2, loop.wD2, "initial D2 weights", 1e-6f)
        w1.copyInto(loop.wD1); w2.copyInto(loop.wD2)
        loop.learning = true
        loop.run(rows(c.getJSONArray("ctx")), daTonic = c.getDouble("da").toFloat())
        val activity = c.getJSONObject("activity")
        for (p in AetherBasalGanglia.POPULATIONS) {
            val want = rows(activity.getJSONArray(p))
            val got = loop.last.getValue(p)
            for (t in want.indices) for (k in want[t].indices) assertEquals(want[t][k], got[t][k], 1e-6f, "$p channel $k at step $t")
        }
        close(flat(rows(c.getJSONArray("elig_d1"))), loop.eligD1, "D1 eligibility", 1e-3f)
        close(flat(rows(c.getJSONArray("elig_d2"))), loop.eligD2, "D2 eligibility", 1e-3f)
        loop.apply(c.getDouble("rpe").toFloat(), c.getDouble("da").toFloat())
        close(flat(rows(c.getJSONArray("w_d1_after"))), loop.wD1, "D1 weights after a burst", 1e-5f)
        close(flat(rows(c.getJSONArray("w_d2_after"))), loop.wD2, "D2 weights after a burst", 1e-5f)
        val signals = c.getJSONArray("signals")
        for (k in 0 until signals.length()) {
            val row = floats(signals.getJSONArray(k))
            val (burst, dip) = AetherBasalGanglia.dopamineSignals(row[0], row[1])
            assertEquals(row[2], burst, 1e-6f, "burst for rpe ${row[0]}, tonic ${row[1]}")
            assertEquals(row[3], dip, 1e-6f, "dip for rpe ${row[0]}, tonic ${row[1]}")
        }
    }

    @Test
    fun aCerebellarModuleMatchesPythonAndLearnsByClimbingFibres() {
        val c = parity.getJSONObject("cerebellum")
        val nMossy = c.getInt("n_mossy"); val nOut = c.getInt("n_out")
        val cb = AetherCerebellum.Module("parity", nMossy, nOut, flat(rows(c.getJSONArray("mossy_to_out"))),
            c.getInt("expansion"), c.getInt("pc_per_zone"), c.getLong("seed"))
        assertContentEquals(flat(rows(c.getJSONArray("mf_idx"))).map { it.toInt() }.toIntArray(), cb.mfIdx, "mossy fibre -> granule wiring")
        assertContentEquals(flat(rows(c.getJSONArray("go_idx"))).map { it.toInt() }.toIntArray(), cb.goIdx, "Golgi -> granule wiring")
        val spread = c.getJSONObject("spread")
        for (p in AetherCerebellum.POPULATIONS) {
            val want = floats(spread.getJSONArray(p))
            close(want, cb.spread.getValue(p), "$p heterogeneity", 1e-6f)
            want.copyInto(cb.spread.getValue(p))
        }
        cb.learning = true
        val dcn = cb.run(rows(c.getJSONArray("mossy")), rows(c.getJSONArray("error")))
        sameSpikes(rows(c.getJSONArray("dcn")), dcn, "nuclear spikes")
        sameSpikes(rows(c.getJSONArray("pc")), cb.lastPc, "Purkinje simple spikes")
        val io = rows(c.getJSONArray("io"))
        for (t in io.indices) assertContentEquals(io[t], cb.lastIo[t], "climbing fibres at step $t")
        close(floats(c.getJSONArray("granule")), cb.lastGranule, "granule activity", 1e-5f)
        close(flat(rows(c.getJSONArray("w_pf"))), cb.wPf.arr, "parallel-fibre weights after learning", 1e-4f)
        close(floats(c.getJSONArray("signed")), cb.signed(dcn), "push-pull signal", 1e-4f)
    }

    @Test
    fun layer6RatesMatchPython() {
        val c = parity.getJSONObject("layer6")
        val per = AetherThalamus.layer6Rates(floats(c.getJSONArray("rate")), ints(c.getJSONArray("e_lamina")), c.getInt("sectors"))!!
        close(floats(c.getJSONArray("per")), per, "layer-6 rates per sector", 1e-5f)
    }

    @Test
    fun aBrainHasTheLoopsAndKeepsThem() {
        val small = AetherGeometry(4, 8, 16, 128, 128, 256, 256, 128, 16)
        val dir = File(System.getProperty("java.io.tmpdir"), "aether-phase6-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "brain.bin")
            runAndSave(small, file)
            reloadAndCheck(small, file)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun inputs(brain: AetherConnectome, steps: Int): Pair<SpikeSequence, SpikeSequence> {
        val rng = Random(3)
        val audio = SpikeSequence(steps, brain.auditoryInputDim, 1, 1).also { s ->
            for (t in 0 until steps) for (k in 0 until brain.auditoryInputDim) s[t].data[k] = if (rng.nextDouble() < 0.05) 1f else 0f
        }
        val vision = SpikeSequence(steps, 3, 128, 128).also { s ->
            for (t in 0 until steps) for (k in s[t].data.indices) s[t].data[k] = if (rng.nextDouble() < 0.05) 1f else 0f
        }
        return Pair(vision, audio)
    }

    private fun runAndSave(small: AetherGeometry, file: File) {
        val brain = AetherConnectome(geometry = small)
        val (vision, audio) = inputs(brain, 6)
        brain.forward(vision, audio)
        assertTrue(brain.loops, "a new brain has the loops")
        assertEquals(setOf("lgn", "mgn", "pulvinar", "md", "vavl"), brain.thalamus.keys)
        assertEquals(setOf("cognitive", "motor"), brain.basalLoops.keys)
        assertEquals(setOf("speech", "cognitive"), brain.cerebella.keys)
        assertEquals(brain.visualInputDim, brain.thalamus.getValue("lgn").nTc, "the LGN relays every retinal line")
        assertEquals(brain.auditoryInputDim, brain.thalamus.getValue("mgn").nTc, "the MGN relays every auditory line")
        assertTrue(brain.neuromod.thalamic, "the imposed alpha is retired")
        val hz = 1000f / AetherCells.dtMs().toFloat()
        val rates = brain.thalamus.mapValues { (_, n) -> n.lastRate.average().toFloat() * hz }
        assertTrue(rates.values.all { it > 0f }, "every nucleus relays: $rates")
        assertTrue(brain.loopL6.values.all { it.sum() > 0f }, "layer-6 feedback recorded from each partner")
        fun vavlRate(lesioned: Boolean): Float {
            brain.resetState()
            if (lesioned) brain.lesions.add("basal_ganglia")
            brain.forward(vision, audio)
            brain.lesions.remove("basal_ganglia")
            return brain.thalamus.getValue("vavl").lastRate.average().toFloat() * hz
        }
        // Interleaved and averaged: a short pass's rate swings with the noise and with what came before, so one
        // intact pass against one lesioned one is a coin toss even though the release is large on average.
        val intact = ArrayList<Float>(); val lesioned = ArrayList<Float>()
        repeat(3) { intact += vavlRate(false); lesioned += vavlRate(true) }
        intact += vavlRate(false)
        val vavl = intact.average().toFloat()
        val released = lesioned.average().toFloat()
        assertTrue(released > vavl, "without the basal ganglia VA/VL is released ($vavl -> $released Hz)")
        brain.setLearning(true)
        brain.forward(vision, audio)
        val motor = brain.basalLoops.getValue("motor")
        val before = motor.wD1.copyOf()
        brain.applyPlasticity(0.5f)
        var moved = 0.0
        for (k in before.indices) moved += abs(motor.wD1[k] - before[k])
        brain.setLearning(false)
        assertTrue(moved > 0.0, "a prediction error teaches the corticostriatal synapses")
        motor.wD1.fill(0.123f)
        brain.cerebella.getValue("speech").wPf.fill(0.321f)
        brain.save(file)
    }

    /** Format 8 keeps the loops and their weights; the same file as format 7 (before Phase 6) loads without loops. */
    private fun reloadAndCheck(small: AetherGeometry, file: File) {
        run {
            val again = AetherConnectome(geometry = small)
            assertTrue(again.load(file))
            assertTrue(again.loops && again.thalamus.isNotEmpty(), "a checkpoint keeps its loops")
            assertTrue(again.basalLoops.getValue("motor").wD1.all { it == 0.123f }, "...and its corticostriatal weights")
            assertTrue(again.cerebella.getValue("speech").wPf.arr.all { it == 0.321f }, "...and its parallel-fibre weights")
        }
        val bytes = file.readBytes()
        bytes[2 + "AetherConnectome".length + 3] = 7
        val old = File(file.parentFile, "old.bin").apply { writeBytes(bytes) }
        val older = AetherConnectome(geometry = small)
        assertTrue(older.load(old))
        assertTrue(!older.loops && older.thalamus.isEmpty() && older.microcircuit, "a pre-Phase-6 checkpoint keeps the old subcortex")
        val (vision, audio) = inputs(older, 4)
        older.forward(vision, audio)
    }
}
