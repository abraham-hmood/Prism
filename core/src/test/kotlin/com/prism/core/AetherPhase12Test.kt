package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherBody
import com.prism.launcher.aether.AetherChemistry
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherInsula
import com.prism.launcher.aether.AetherTuning
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Phase 12 (the body, interoception, hormones and homeostasis): the Kotlin port against the Python reference
 * (`test_phase12.py` writes `tests/fixtures/phase12_parity.json`).
 */
class AetherPhase12Test {

    private val parity: JSONObject by lazy {
        val f = listOf(File("src/test/resources/aether/phase12_parity.json"), File("core/src/test/resources/aether/phase12_parity.json")).first { it.exists() }
        JSONObject(f.readText()).getJSONObject("parity")
    }

    private fun flat(a: JSONArray): DoubleArray = DoubleArray(a.length()) { a.getDouble(it) }

    private fun close(want: DoubleArray, got: DoubleArray, what: String, tol: Double) {
        assertEquals(want.size, got.size, "$what: size")
        var worst = 0.0
        for (i in want.indices) worst = max(worst, abs(want[i] - got[i]) / max(1.0, abs(want[i])))
        assertTrue(worst <= tol, "$what: worst relative difference $worst")
    }

    private fun drugs(o: JSONObject?): Map<String, Double> {
        if (o == null) return emptyMap()
        val out = LinkedHashMap<String, Double>()
        for (k in o.keys()) out[k] = o.getDouble(k)
        return out
    }

    @Test
    fun theBrainstemTheSlowBodyAndTheInsulaMatchPython() {
        // The brainstem: four windows, each continuing the last.
        val body = AetherBody("parity", seed = 5)
        val runs = parity.getJSONArray("circuit")
        for (k in 0 until runs.length()) {
            val r = runs.getJSONObject(k)
            val cmd = r.getJSONObject("commands")
            val v = body.feel(3.0, fear = cmd.optDouble("fear", 0.0), stress = cmd.optDouble("stress", 0.0), arousal = cmd.optDouble("arousal", 0.0),
                safety = cmd.optDouble("safety", 0.0), activity = cmd.optDouble("activity", 0.0), drugs = drugs(cmd.optJSONObject("drugs")), record = true)
            val tr = v.trace!!
            close(flat(r.getJSONArray("p")), DoubleArray((tr.p.size + 49) / 50) { tr.p[it * 50] }, "window $k: pressure", 1e-9)
            close(flat(r.getJSONArray("r")), DoubleArray((tr.r.size + 49) / 50) { tr.r[it * 50] }, "window $k: breathing", 1e-9)
            close(flat(r.getJSONArray("lung")), DoubleArray((tr.lung.size + 49) / 50) { tr.lung[it * 50] }, "window $k: lungs", 1e-9)
            close(flat(r.getJSONArray("beats")), tr.beat.toDoubleArray(), "window $k: heartbeats", 1e-9)
            val m = r.getJSONObject("measures")
            close(doubleArrayOf(m.getDouble("hr"), m.getDouble("map"), m.getDouble("co2"), m.getDouble("scl"), m.getDouble("symp"), m.getDouble("vagal")),
                doubleArrayOf(v.hr, v.map, v.co2, v.scl, v.symp, v.vagal), "window $k: measures", 1e-9)
            close(flat(r.getJSONArray("state")), body.circuit.state(), "window $k: state", 1e-9)
        }
        // The slow body: an hour, two stressed hours, a night, nine cool days.
        val slow = AetherBody("slow", seed = 5)
        val days = parity.getJSONArray("slow")
        for (k in 0 until days.length()) {
            val d = days.getJSONObject(k)
            val a = d.getJSONObject("args")
            val events = slow.elapse(d.getDouble("seconds"), awake = a.getBoolean("awake"), clockX = a.getDouble("clock_x"), hour = a.getDouble("hour"),
                cortisol = a.optDouble("cortisol", 1.0), ambient = if (a.has("ambient")) a.getDouble("ambient") else null)
            val want = d.getJSONArray("events")
            assertEquals((0 until want.length()).map { want.getString(it) }, events, "interval $k: what she did")
            close(flat(d.getJSONArray("state")), slow.state(), "interval $k: state", 1e-9)
        }
        // The insula.
        val ins = AetherInsula()
        val seq = parity.getJSONObject("insula").getJSONArray("sequence")
        for (k in 0 until seq.length()) {
            val s = seq.getJSONObject(k)
            val aff = s.getJSONObject("afferents")
            val sal = ins.observe(DoubleArray(AetherBody.CHANNELS.size) { aff.getDouble(AetherBody.CHANNELS[it]) }, flat(s.getJSONArray("context")))
            close(doubleArrayOf(s.getDouble("salience")), doubleArrayOf(sal), "insula moment $k: salience", 1e-12)
            close(flat(s.getJSONArray("error")), ins.error, "insula moment $k: errors", 1e-12)
            val f = s.getJSONObject("feeling")
            close(doubleArrayOf(f.getDouble("arousal"), f.getDouble("valence")), doubleArrayOf(ins.arousal, ins.valence), "insula moment $k: feeling", 1e-12)
        }
        close(flat(parity.getJSONObject("insula").getJSONArray("state")), ins.state(), "the insula's predictions", 1e-12)
    }

    @Test
    fun cortisolsReceptorsAndTheBodysChemistryMatchPython() {
        val ch = AetherChemistry("pb", 7, sleepSystem = true, body = true)
        assertTrue(ch.bodySystem && ch.body != null)
        ch.run(300)
        ch.cortisol = 0.08f
        val cs = parity.getJSONObject("corticosteroid")
        close(doubleArrayOf(cs.getDouble("pfc"), cs.getDouble("hpc"), cs.getDouble("strength")),
            doubleArrayOf(ch.corticosteroid(AetherTuning.mrPfc, AetherTuning.grPfc).toDouble(), ch.corticosteroid(AetherTuning.mrHpc, AetherTuning.grHpc).toDouble(),
                ch.prefrontalStrength().toDouble()), "the corticosteroid receptors", 2e-5)
        ch.awake = 0f
        ch.elapse(3600.0)
        ch.awake = 1f
        ch.elapse(600.0)
        val c = parity.getJSONObject("chemistry")
        close(doubleArrayOf(c.getDouble("crf"), c.getDouble("acth"), c.getDouble("cortisol"), c.getDouble("car")),
            doubleArrayOf(ch.crf.toDouble(), ch.acth.toDouble(), ch.cortisol.toDouble(), ch.car), "the HPA axis with the clock and waking", 2e-4)
        close(flat(c.getJSONArray("clock")), ch.clock!!.state(), "the clock", 1e-7)
        close(flat(c.getJSONArray("body")), ch.body!!.state(), "the body in the chemistry", 2e-4)
    }

    @Test
    fun aNewBrainHasABodyAndKeepsIt() {
        val t = AetherTuning
        val saved = t.sensoryResolution to t.motBabbleTrials
        t.sensoryResolution = 32
        t.motBabbleTrials = 40
        try {
            val brain = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
            brain.configureCells()
            val chem = assertNotNull(brain.chem, "a new brain has its chemistry")
            assertTrue(chem.bodySystem && chem.body != null && brain.insula != null, "...with a body and an insula")
            assertNotNull(brain.feeling(), "she feels her body")
            assertNotNull(brain.avatarState(), "the avatar shows it")
            chem.body!!.glucose = 4.321
            brain.insula!!.w[0][0] = 0.777
            val file = File.createTempFile("aether12", ".bin")
            try {
                brain.save(file)
                val again = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
                assertTrue(again.load(file), "loaded")
                assertTrue(again.chem!!.bodySystem && abs(again.chem!!.body!!.glucose - 4.321) < 1e-12 && abs(again.insula!!.w[0][0] - 0.777) < 1e-12,
                    "...and keeps them across a save")
            } finally {
                file.delete()
            }
        } finally {
            t.sensoryResolution = saved.first
            t.motBabbleTrials = saved.second
        }
    }
}
