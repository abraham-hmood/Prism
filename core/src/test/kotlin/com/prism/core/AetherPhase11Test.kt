package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherChemistry
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherSleep
import com.prism.launcher.aether.AetherTuning
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 11 (sleep) in the Kotlin port, against AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase11_parity.json`, written by `test_phase11.py`: the circadian clock's state after
 * stretches of light and dark; the REM switch's cells' excitability and four passes of the nuclei with a sleep system
 * (awake, asleep, asleep at the circadian trough, asleep at full REM pressure); an hour of the staged flip-flop (states,
 * hypnogram, adenosine, REM pressure, the clock, the levels the forebrain gets); two runs of the thalamocortical sleep
 * circuit; the analysis (spectra, up states, spindles, ripples, their coupling) on a fixed record; and the night's
 * replay, downscaling and REM arithmetic. The biology -- the clock's period, entrainment and phase response, 24-hour
 * days, the night's architecture and neuromodulator profile, REM rebound, the rhythms by stage and their nesting,
 * consolidation with and without ripples or spindles, synaptic homeostasis, REM and fear, sleep deprivation -- is
 * validated in Python on the shared model.
 */
class AetherPhase11Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase11_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")
    private val t = AetherTuning

    private fun flatD(a: Any): DoubleArray {
        val out = ArrayList<Double>()
        fun walk(x: Any) { if (x is JSONArray) for (i in 0 until x.length()) walk(x.get(i)) else out.add((x as Number).toDouble()) }
        walk(a)
        return out.toDoubleArray()
    }

    private fun near(want: Double, got: Double, tol: Double, what: String) =
        assertTrue(abs(want - got) <= tol, "$what: Python $want, Kotlin $got")

    private fun close(want: DoubleArray, got: DoubleArray, what: String, tol: Double) {
        assertEquals(want.size, got.size, "$what: size")
        var worst = 0.0
        for (k in want.indices) worst = max(worst, abs(want[k] - got[k]))
        assertTrue(worst <= tol, "$what: worst difference $worst")
    }

    @Test
    fun theClockTheRemSwitchAndTheStagedNightMatchPython() {
        // The clock.
        val c = AetherSleep.Circadian()
        val clock = parity.getJSONArray("clock")
        // A month of entrainment (14,400 RK4 steps): rounding differences in pow accumulate to ~1e-9.
        close(flatD(clock.get(0)), c.state(), "the entrained clock", 1e-7)
        val stretches = listOf(1.0 to 0.0, 2.5 to 1000.0, 0.75 to 10000.0, 5.0 to 150.0)
        for ((k, s) in stretches.withIndex()) {
            c.advance(s.first, s.second)
            close(flatD(clock.get(k + 1)), c.state(), "the clock after stretch $k", 1e-7)
        }
        // The REM switch's cells and the nuclei with a sleep system.
        val ch = AetherChemistry("p", 7, sleepSystem = true)
        val rj = parity.getJSONObject("rem_jitter")
        for (p in rj.keys()) close(flatD(rj.getJSONArray(p)), ch.remJitter.getValue(p).map { it.toDouble() }.toDoubleArray(), "$p excitability", 1e-5)
        val passes = parity.getJSONArray("passes")
        val names = (AetherChemistry.NUCLEI + AetherChemistry.VTA + AetherChemistry.REM_NUCLEI).map { it.first }
        for (k in 0 until passes.length()) {
            val p = passes.getJSONObject(k)
            val d = p.getJSONObject("drive")
            if (d.has("pressure")) { ch.remPressure = d.getDouble("pressure").toFloat(); ch.adenosine = 0.3f }
            ch.run(300, sleep = if (d.has("sleep")) d.getDouble("sleep").toFloat() else 0f,
                clockDrive = if (d.has("clock")) d.getDouble("clock").toFloat() else null)
            val rates = p.getJSONObject("rates")
            for (n in names) near(rates.getDouble(n), ch.rateOf(n).toDouble(), 0.7, "pass $k: $n's rate")
            val levels = p.getJSONObject("levels")
            for (key in AetherChemistry.LEVEL_ORDER) near(levels.getDouble(key), ch.levelOf(key).toDouble(), 0.03, "pass $k: $key")
            val rem = p.getJSONObject("rem")
            near(rem.getDouble("remon"), ch.remLevel[0].toDouble(), 0.05, "pass $k: REM-on level")
            near(rem.getDouble("remoff"), ch.remLevel[1].toDouble(), 0.05, "pass $k: REM-off level")
        }
        // An hour of the staged flip-flop.
        val cyc = AetherChemistry("cyc", 7, sleepSystem = true)
        cyc.adenosine = 0.6f
        val cy = parity.getJSONObject("cycle")
        val states = cyc.cycle(1.0, stepMin = 10.0, sleepDrive = 1f)
        assertContentEquals(IntArray(cy.getJSONArray("states").length()) { cy.getJSONArray("states").getInt(it) }, states, "the flip-flop's states")
        assertContentEquals(IntArray(cy.getJSONArray("hypnogram").length()) { cy.getJSONArray("hypnogram").getInt(it) },
            cyc.hypnogram.toIntArray(), "the hypnogram")
        near(cy.getDouble("adenosine"), cyc.adenosine.toDouble(), 1e-3, "adenosine after the hour")
        near(cy.getDouble("rem_pressure"), cyc.remPressure.toDouble(), 1e-3, "REM pressure after the hour")
        close(flatD(cy.getJSONArray("clock")), cyc.clock!!.state(), "the clock after the hour", 1e-6)
        val sl = cy.getJSONObject("stage_levels")
        val lv = cyc.stageLevels()
        near(sl.getDouble("ach"), lv.ach, 0.03, "the forebrain's acetylcholine")
        near(sl.getDouble("ne"), lv.ne, 0.03, "its noradrenaline")
        near(sl.getDouble("ado"), lv.ado, 1e-3, "its adenosine")
        assertEquals(sl.getBoolean("asleep"), lv.asleep, "asleep or not")
    }

    @Test
    fun theSleepCircuitAndItsReadingMatchPython() {
        val sc = AetherSleep.SleepCircuit("parity", 5)
        val runs = parity.getJSONArray("circuit")
        for (k in 0 until runs.length()) {
            val r = runs.getJSONObject(k)
            val l = r.getJSONObject("levels")
            val lv = AetherSleep.Levels(l.getDouble("ach"), l.getDouble("ne"), 0.0, l.getDouble("ha"), l.getDouble("ado"), l.getBoolean("asleep"))
            val rec = sc.run(lv, seconds = 1.5)
            near(r.getDouble("b"), rec.b, 1e-6, "run $k: the sAHP's strength")
            near(r.getDouble("drive"), rec.drive, 1e-6, "run $k: the cortex's drive")
            val m = r.getJSONObject("means")
            fun mean(x: FloatArray) = x.average()
            near(m.getDouble("e_v"), mean(rec.eV), 0.5, "run $k: the cortex's membrane")
            near(m.getDouble("e_rate"), mean(rec.eRate), 0.002, "run $k: the cortex's rate")
            near(m.getDouble("tc_v"), mean(rec.tcV), 1.0, "run $k: the relays' membrane")
            near(m.getDouble("tc_rate"), mean(rec.tcRate), 0.005, "run $k: the relays' rate")
            near(m.getDouble("ca3_rate"), mean(rec.ca3Rate), 0.03, "run $k: CA3's activity")
            // The first samples, before any threshold crossing can make float rounding diverge.
            val ev = flatD(r.getJSONArray("e_v_samples"))
            for (i in 0 until 3) near(ev[i], rec.eV[i * 100].toDouble(), 1e-3, "run $k: cortex sample $i")
            val tv = flatD(r.getJSONArray("tc_v_samples"))
            for (i in 0 until 2) near(tv[i], rec.tcV[i * 100].toDouble(), 1e-2, "run $k: relay sample $i")
        }
        // The analysis, on a fixed record.
        val sig = parity.getJSONObject("signature")
        val rj = sig.getJSONObject("record")
        fun arr(key: String) = flatD(rj.getJSONArray(key)).map { it.toFloat() }.toFloatArray()
        val rec = AetherSleep.Record(arr("e_v"), arr("e_rate"), arr("tc_v"), arr("tc_rate"), arr("trn_rate"), arr("ca3_rate"), arr("tc_burst"), 0.0, 0.0)
        val got = AetherSleep.signature(rec, 1.0)
        val want = sig.getJSONObject("result")
        near(want.getDouble("up_fraction"), got.upFraction, 1e-9, "the up states")
        near(want.getDouble("so_hz"), got.soHz, 1e-9, "the slow oscillation")
        near(want.getDouble("swa"), got.swa, 1e-5 * max(1.0, abs(want.getDouble("swa"))), "the slow-wave activity")
        near(want.getDouble("spindles_per_min"), got.spindlesPerMin, 1e-9, "the spindles")
        near(want.getDouble("spindles_in_up"), got.spindlesInUp, 1e-9, "spindles in up states")
        near(want.getDouble("ripples_per_min"), got.ripplesPerMin, 1e-9, "the ripples")
        near(want.getDouble("ripples_in_spindles"), got.ripplesInSpindles, 1e-9, "ripples in spindles")
        near(want.getDouble("rate_hz"), got.rateHz, 1e-4, "the mean rate")
        val cortex = want.getJSONObject("cortex")
        for (b in AetherSleep.BANDS.keys) near(cortex.getDouble(b), got.cortex.getValue(b), 1e-5, "the cortex's $b share")
        val thal = want.getJSONObject("thalamus")
        for (b in AetherSleep.BANDS.keys) near(thal.getDouble(b), got.thalamus.getValue(b), 1e-5, "the thalamus's $b share")
        // The night's arithmetic.
        val night = parity.getJSONObject("night")
        val rep = night.getJSONObject("report")
        assertEquals(night.getInt("replay_events"), AetherSleep.replayEvents(rep.getDouble("ripples")), "the replays")
        near(night.getDouble("downscale"), AetherSleep.downscaleFraction(rep.getDouble("swa_hours")), 1e-6, "the downscaling")
        near(night.getDouble("rem_depotentiation"), AetherSleep.remDepotentiation(rep.getDouble("rem_hours"), rep.getDouble("rem_ne")), 1e-6, "REM's depotentiation")
    }

    @Test
    fun aNewBrainSleepsInStagesConsolidatesAndKeepsItsClock() {
        val res = t.sensoryResolution; val trials = t.motBabbleTrials
        t.sensoryResolution = 32
        t.motBabbleTrials = 40
        try {
            val brain = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
            brain.configureCells()
            val chem = assertNotNull(brain.chem, "a new brain has its chemistry")
            assertTrue(chem.sleepSystem && chem.clock != null && brain.sleepCircuit != null, "...with a clock and the REM switch")
            // A day lived (07:00 to 23:00), so the clock is at its evening phase.
            chem.clock!!.liveUntil(23.0)
            chem.adenosine = 0.65f
            brain.sleep(8.0)
            val night = assertNotNull(brain.lastNight, "the night is accounted for")
            val mins = night.minutes
            assertTrue(mins.getValue("N3") > 0.0 && mins.getValue("REM") > 0.0, "the night is staged: N3 ${mins["N3"]}, REM ${mins["REM"]} min")
            assertTrue(night.replayed > 0 && night.downscaled > 0.0, "...and consolidates: ${night.replayed} replays, ${night.downscaled} downscaled")
            assertTrue(brain.sleepPressure() < 0.4f, "...and clears adenosine (${brain.sleepPressure()})")
            chem.clock!!.hour = 13.5
            chem.remPressure = 0.444f
            val file = File.createTempFile("aether-phase11", ".bin")
            try {
                brain.save(file)
                val again = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
                assertTrue(again.load(file), "a format-13 checkpoint loads")
                val c2 = assertNotNull(again.chem)
                assertTrue(c2.sleepSystem && abs(c2.clock!!.hour - 13.5) < 1e-9 && c2.remPressure == 0.444f,
                    "...and keeps its clock and REM pressure")
            } finally { file.delete() }
            val old = AetherConnectome(geometry = AetherGeometry.scaled(0.25)).also { it.sleepSystem = false; it.configureCells() }
            old.sleep(1.0)
            assertTrue(old.chem != null && !old.chem!!.sleepSystem, "a brain without Phase 11 has Phase 10's chemistry")
            assertNull(old.lastNight, "...and Phase 10's night")
        } finally { t.sensoryResolution = res; t.motBabbleTrials = trials }
    }
}
