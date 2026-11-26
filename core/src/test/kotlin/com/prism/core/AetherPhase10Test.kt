package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherChemistry
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.SpikeSequence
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
 * Phase 10 (neuromodulation as nuclei, and the rest of the chemistry) in the Kotlin port, against AetherCortex's
 * Python reference.
 *
 * The fixture is `tests/fixtures/phase10_parity.json`, written by `test_phase10.py`: the nuclei's excitability and
 * the VTA channels' optimism; five passes of the nuclei under different drives (rates, levels, tonic levels, phasic
 * NE); three outcomes (each channel's prediction error, the mean, phasic serotonin, the value predictors, the
 * opioids); social contact and three stretches of slow time (adenosine, the HPA axis, the peptides, every
 * receptor's desensitisation and number); the peptides' and adenosine's effects under drugs; endocannabinoid
 * suppression; and two hours of the wake-sleep flip-flop. The biology (LC modes, dopamine's transfer and
 * distributional code, SSRIs, adenosine and caffeine, the flip-flop and narcolepsy, DSI, liking and wanting, the
 * stress axis, tolerance) is validated in Python on the shared model.
 */
class AetherPhase10Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase10_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")
    private val t = AetherTuning

    private fun flat(a: Any): FloatArray {
        val out = ArrayList<Float>()
        fun walk(x: Any) { if (x is JSONArray) for (i in 0 until x.length()) walk(x.get(i)) else out.add((x as Number).toFloat()) }
        walk(a)
        return out.toFloatArray()
    }

    private fun near(want: Float, got: Float, tol: Float, what: String) =
        assertTrue(abs(want - got) <= tol, "$what: Python $want, Kotlin $got")

    private fun close(want: FloatArray, got: FloatArray, what: String, tol: Float) {
        assertEquals(want.size, got.size, "$what: size")
        var worst = 0f
        for (k in want.indices) worst = max(worst, abs(want[k] - got[k]))
        assertTrue(worst <= tol, "$what: worst difference $worst")
    }

    private fun run(ch: AetherChemistry, steps: Int, drive: JSONObject) {
        fun d(k: String) = if (drive.has(k)) drive.getDouble(k).toFloat() else 0f
        ch.run(steps, utilityGap = d("utility_gap"), phasic = d("phasic"), achDrive = d("ach_drive"), rewardRate = d("reward_rate"),
            cue = d("cue"), arousal = d("arousal"), stress = d("stress"), sleep = d("sleep"))
    }

    @Test
    fun theNucleiAndTheChemistryMatchPython() {
        val ch = AetherChemistry("p", 7)
        val jitter = parity.getJSONObject("jitter")
        for (p in jitter.keys()) close(flat(jitter.getJSONArray(p)), ch.jitter.getValue(p), "$p excitability", 1e-5f)
        close(flat(parity.getJSONArray("tau")), ch.tau, "the channels' optimism", 1e-6f)
        val names = (AetherChemistry.NUCLEI + AetherChemistry.VTA).map { it.first }
        val passes = parity.getJSONArray("passes")
        for (k in 0 until passes.length()) {
            val p = passes.getJSONObject(k)
            run(ch, 300, p.getJSONObject("drive"))
            val rates = p.getJSONObject("rates")
            for (n in names) near(rates.getDouble(n).toFloat(), ch.rateOf(n), 0.7f, "pass $k: $n's rate")
            val levels = p.getJSONObject("levels")
            for (key in AetherChemistry.LEVEL_ORDER) near(levels.getDouble(key).toFloat(), ch.levelOf(key), 0.03f, "pass $k: $key")
            val tonic = p.getJSONObject("tonic")
            near(tonic.getDouble("ne").toFloat(), ch.neTonic, 0.01f, "pass $k: tonic NE")
            near(tonic.getDouble("da").toFloat(), ch.daTonic, 0.01f, "pass $k: tonic dopamine")
            near(tonic.getDouble("ser").toFloat(), ch.serTonic, 0.01f, "pass $k: tonic serotonin")
            near(p.getDouble("ne_phasic").toFloat(), ch.nePhasic, 0.05f, "pass $k: phasic NE")
        }
        val outcomes = parity.getJSONArray("outcomes")
        for (k in 0 until outcomes.length()) {
            val o = outcomes.getJSONObject(k)
            val got = ch.outcome(o.getDouble("reward").toFloat(), o.getDouble("aversive").toFloat())
            close(flat(o.getJSONArray("delta")), got.delta, "outcome $k: each channel's prediction error", 0.25f)
            near(o.getDouble("rpe").toFloat(), got.rpe, 0.06f, "outcome $k: the mean prediction error")
            near(o.getDouble("ser_phasic").toFloat(), got.serPhasic, 0.06f, "outcome $k: phasic serotonin")
            close(flat(o.getJSONArray("values")), ch.values, "outcome $k: the value predictors", 0.03f)
            near(o.getDouble("opioid").toFloat(), ch.opioid, 1e-4f, "outcome $k: the opioids")
        }
        ch.social(0.7f, threat = 0.4f)
        val slow = parity.getJSONArray("slow")
        for (k in 0 until slow.length()) {
            val s = slow.getJSONObject(k)
            ch.elapse(s.getDouble("seconds"), 1.2)
            near(s.getDouble("adenosine").toFloat(), ch.adenosine, 1e-4f, "slow $k: adenosine")
            near(s.getDouble("crf").toFloat(), ch.crf, 0.01f, "slow $k: CRF")
            near(s.getDouble("acth").toFloat(), ch.acth, 0.01f, "slow $k: ACTH")
            near(s.getDouble("cortisol").toFloat(), ch.cortisol, 0.01f, "slow $k: cortisol")
            near(s.getDouble("adrenal").toFloat(), ch.adrenal, 1e-3f, "slow $k: the adrenal's gain")
            near(s.getDouble("opioid").toFloat(), ch.opioid, 1e-4f, "slow $k: opioids")
            near(s.getDouble("oxytocin").toFloat(), ch.oxytocin, 1e-5f, "slow $k: oxytocin")
            near(s.getDouble("vasopressin").toFloat(), ch.vasopressin, 1e-5f, "slow $k: vasopressin")
            close(flat(s.getJSONArray("fast")), ch.receptors.fast, "slow $k: desensitisation", 0.01f)
            close(flat(s.getJSONArray("number")), ch.receptors.number, "slow $k: receptor number", 0.01f)
        }
        ch.drugs["mu"] = 0f to 0.5f
        ch.drugs["D2"] = 0.6f to 0f
        val e = parity.getJSONObject("effects")
        near(e.getDouble("liking").toFloat(), ch.liking(1.3f), 2e-3f, "liking under an opioid agonist")
        near(e.getDouble("wanting").toFloat(), ch.wanting(0.2f), 0.02f, "wanting under a D2 antagonist")
        near(e.getDouble("fear_scale").toFloat(), ch.fearScale(), 2e-3f, "oxytocin and vasopressin on fear")
        near(e.getDouble("social_gain").toFloat(), ch.socialGain(), 2e-3f, "oxytocin on the voice")
        near(e.getDouble("prefrontal_ne").toFloat(), ch.prefrontalNe(0.6f), 2e-3f, "cortisol's uptake-2 block")
        near(e.getDouble("plasticity_scale").toFloat(), ch.plasticityScale(), 2e-3f, "adenosine on plasticity")
        ch.drugs.clear()

        val ecb = parity.getJSONObject("ecb")
        val level = flat(ecb.getJSONArray("level"))
        val dse = FloatArray(level.size); val dsi = FloatArray(level.size)
        AetherChemistry.Endocannabinoids.scales(level, Triple(0.3f, 0.1f, 0.9f), dse, dsi)
        val scales = ecb.getJSONArray("scales")
        close(flat(scales.get(0)), dse, "DSE", 1e-6f)
        close(flat(scales.get(1)), dsi, "DSI", 1e-6f)
        AetherChemistry.Endocannabinoids.update(level, flat(ecb.getJSONArray("spikes")))
        close(flat(ecb.getJSONArray("updated")), level, "endocannabinoid release and clearance", 1e-6f)

        val cyc = AetherChemistry("cyc", 7)
        cyc.adenosine = 0.5f
        val c = parity.getJSONObject("cycle")
        val states = cyc.cycle(2.0, stepMin = 30.0)
        assertContentEquals(IntArray(c.getJSONArray("states").length()) { c.getJSONArray("states").getInt(it) }, states, "the flip-flop's states")
        near(c.getDouble("adenosine").toFloat(), cyc.adenosine, 1e-3f, "adenosine after the cycle")
    }

    @Test
    fun aNewBrainsLevelsComeFromItsNucleiAndItKeepsItsChemistry() {
        val res = t.sensoryResolution; val trials = t.motBabbleTrials
        t.sensoryResolution = 32
        t.motBabbleTrials = 40
        try {
            val brain = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
            brain.configureCells()
            val chem = assertNotNull(brain.chem, "a new brain with memory systems has its nuclei and chemistry")
            assertTrue(brain.neuromod.nuclear, "...which make the attention system's levels")
            assertTrue(brain.microcircuits.values.any { it.ecb != null }, "...and its circuits' endocannabinoid tone")
            brain.forward(null, SpikeSequence(4, brain.auditoryInputDim, 1, 1))
            assertEquals(chem.levelOf("ach").coerceIn(0f, 1f), brain.neuromod.ach, "the attention system's acetylcholine is the basal forebrain's")
            brain.reportOutcome(1.6f)
            val good = brain.neuromod.rpe
            brain.reportOutcome(0.2f)
            val bad = brain.neuromod.rpe
            assertTrue(good > 0.1f && bad < -0.1f, "outcomes make the VTA's prediction error ($good, $bad)")
            val fear0 = chem.fearScale()
            brain.social(1f)
            assertTrue(chem.fearScale() < fear0, "social contact quiets the amygdala's output")
            chem.adenosine = 0.8f
            brain.sleep(8.0)
            assertTrue(brain.sleepPressure() < 0.4f, "a night's sleep clears adenosine (${brain.sleepPressure()})")
            chem.values.fill(0.777f)
            chem.adenosine = 0.333f
            val file = File.createTempFile("aether-phase10", ".bin")
            try {
                brain.save(file)
                val again = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
                assertTrue(again.load(file), "a format-12 checkpoint loads")
                val c2 = assertNotNull(again.chem)
                assertTrue(c2.values.all { it == 0.777f } && c2.adenosine == 0.333f, "...and keeps the value predictors and sleep pressure")
            } finally { file.delete() }
            val old = AetherConnectome(geometry = AetherGeometry.scaled(0.25)).also { it.chemistry = false; it.configureCells() }
            assertNull(old.chem, "a brain without Phase 10 keeps the equations")
        } finally { t.sensoryResolution = res; t.motBabbleTrials = trials }
    }
}
