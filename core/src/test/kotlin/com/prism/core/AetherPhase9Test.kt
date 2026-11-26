package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherLanguage
import com.prism.launcher.aether.AetherLanguageSystem
import com.prism.launcher.aether.AetherMotor
import com.prism.launcher.aether.AetherPoseBus
import com.prism.launcher.aether.AetherSemantics
import com.prism.launcher.aether.AetherSpeechMotor
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.DevStream
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Phase 9 (language and motor control) in the Kotlin port, against AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase9_parity.json`, written by the Python repo's `test_phase9.py`: the viseme table,
 * GODIVA's planning loop on two utterances (with its noise), the speech-error classifier, the streams' network
 * (Spt, the arcuate, MTG's chains and words, the planning loop), the ATL hub (competitive and readout learning, a
 * lesioned run, online learning), the brain's dorsal stream (with babbling), DIVA (babbling, two productions with
 * learning between, the second under altered feedback), an error map, the motor system (babbling and a run with
 * goals, a reach, a torque pulse and cut dorsal roots), the saccadic brainstem and the face. The biology (speech
 * errors, aphasias, semantic dementia, adaptation to altered feedback, M1 tuning, reaching, reflexes, sequences, the
 * main sequence, facial palsies) is validated in Python on the shared model.
 */
class AetherPhase9Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase9_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")
    private val t = AetherTuning

    private fun flat(a: Any): FloatArray {
        val out = ArrayList<Float>()
        fun walk(x: Any) { if (x is JSONArray) for (i in 0 until x.length()) walk(x.get(i)) else out.add((x as Number).toFloat()) }
        walk(a)
        return out.toFloatArray()
    }
    private fun rows(a: JSONArray) = Array(a.length()) { flat(a.get(it)) }
    private fun ints(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }

    private fun close(want: FloatArray, got: FloatArray, what: String, rel: Float = 1e-4f) {
        assertEquals(want.size, got.size, "$what: size")
        var scale = 0f
        for (x in want) scale = max(scale, abs(x))
        var worst = 0f
        for (k in want.indices) worst = max(worst, abs(want[k] - got[k]))
        assertTrue(worst <= rel * max(scale, 1e-6f), "$what: worst difference $worst against a largest value $scale")
    }

    /** Spike trains equal but for a few threshold crossings float rounding can move. */
    private fun spikes(want: Array<FloatArray>, got: Array<FloatArray>, what: String, tolerance: Float = 0.02f, mustFire: Boolean = true) {
        assertEquals(want.size, got.size, "$what: steps")
        var mismatched = 0; var total = 0f
        for (s in want.indices) { assertEquals(want[s].size, got[s].size, "$what: width"); for (j in want[s].indices) { if (want[s][j] != got[s][j]) mismatched++; total += want[s][j] } }
        assertTrue(mismatched <= tolerance * max(total, 1f), "$what: $mismatched spikes differ of $total")
        if (mustFire) assertTrue(total > 0f, "$what: the reference fires")
    }

    @Test
    fun theFixtureSharesTheClock() = assertEquals(parity.getDouble("sim_dt_ms").toFloat(), t.simDtMs)

    @Test
    fun theVisemeTableMatches() {
        val want = rows(parity.getJSONArray("visemes"))
        for (p in want.indices) close(want[p], AetherLanguageSystem.VISEMES[p], "viseme $p", 1e-6f)
    }

    @Test
    fun thePlanningLoopMatchesPython() {
        val c = parity.getJSONObject("cq")
        val vowels = parity.getJSONArray("vowels").let { a -> BooleanArray(a.length()) { a.getBoolean(it) } }
        assertEquals(6, vowels.size)
        val seqs = c.getJSONArray("seqs"); val zones = c.getJSONArray("zones")
        val plans = rows(c.getJSONArray("plan")); val noise = c.getJSONArray("noise")
        val monOn = floatArrayOf(1f, 0f); val del = floatArrayOf(1f, 0.5f)
        // The noise draw itself.
        close(flat(c.getJSONArray("gaussian")), AetherLanguage.gaussianBlocks(DevStream(1, "x"), 5, 12), "Irwin-Hall noise", 1e-5f)
        for (b in 0 until 2) {
            val seq = ints(seqs.getJSONArray(b)); val z = ints(zones.getJSONArray(b))
            assertTrue(z.contentEquals(AetherLanguage.syllabify(seq, vowels)), "syllable positions")
            close(plans[b], FloatArray(plans[b].size) { AetherLanguage.planVector(seq, z, 6)[it] * t.langPlanPa }, "plan $b", 1e-5f)
            val targets = Array(seq.size) { j -> FloatArray(6).also { it[seq[j]] = 1f } }
            val support = Array(seq.size) { j -> FloatArray(6) { targets[j][it] * t.langSupportPa } }
            val cq = AetherLanguage.CompetitiveQueue("p", 6)
            val ifs = ArrayList<FloatArray>(); val ch = ArrayList<FloatArray>(); val mon = ArrayList<FloatArray>()
            val produced = cq.run(plans[b], z, support, targets, monOn[b], del[b], flat(noise.get(b))) {
                ifs.add(cq.ifs.spikes.copyOf()); ch.add(cq.choice.spikes.copyOf()); mon.add(cq.monitor.spikes.copyOf())
            }
            spikes(rows(c.getJSONArray("ifs").getJSONArray(b)), ifs.toTypedArray(), "IFS $b")
            spikes(rows(c.getJSONArray("choice").getJSONArray(b)), ch.toTypedArray(), "choice $b")
            spikes(rows(c.getJSONArray("monitor").getJSONArray(b)), mon.toTypedArray(), "monitor $b", mustFire = false)
            assertTrue(ints(c.getJSONArray("produced").getJSONArray(b)).contentEquals(produced), "produced $b")
        }
        // The speech-error classifier.
        val produced = listOf(intArrayOf(0, 3, 2, 3, 4, 5), intArrayOf(0, 1, 5, 3, 4, 2), intArrayOf(0, 1, 2, 0, 4, 5), intArrayOf(0, -1, 2, 3, -2, -2))
        val classified = c.getJSONArray("classified")
        val seq = ints(seqs.getJSONArray(0)); val z = ints(zones.getJSONArray(0))
        for ((i, p) in produced.withIndex()) {
            val want = classified.getJSONArray(i)
            val got = AetherLanguage.classifyErrors(seq, z, p)
            assertEquals(want.length(), got.size, "classified $i")
            for (k in got.indices) {
                val w = want.getJSONArray(k)
                assertEquals(Triple(w.getString(0), w.getInt(1), w.getInt(2)), got[k], "classified $i/$k")
            }
        }
    }

    @Test
    fun theStreamsNetworkMatchesPython() {
        val c = parity.getJSONObject("network")
        val vowels = parity.getJSONArray("vowels").let { a -> BooleanArray(a.length()) { a.getBoolean(it) } }
        val lex = c.getJSONArray("lexicon").let { a -> List(a.length()) { ints(a.getJSONArray(it)) } }
        val af = flat(c.getJSONArray("af"))
        for (b in 0 until 2) {
            val net = AetherLanguage.LanguageNetwork("p", 6, lex, vowels, k = 3)
            val heard = rows(c.getJSONArray("heard").getJSONArray(b))
            val spt = ArrayList<FloatArray>(); val word = ArrayList<FloatArray>(); val ch = ArrayList<FloatArray>(); val chain = ArrayList<FloatArray>()
            val produced = net.run(heard, ints(c.getJSONArray("zones").getJSONArray(b)), 3, af[b], 1f, 1f, 1f, null, flat(c.getJSONArray("noise").get(b))) { tt, _ ->
                spt.add(net.sptGroups.copyOf()); word.add(net.wordGroups.copyOf()); chain.add(net.chainGroups.copyOf())
                ch.add(if (tt >= heard.size) net.cq.choice.spikes.copyOf() else FloatArray(net.cq.choice.n))
            }
            assertTrue(ints(c.getJSONArray("produced").getJSONArray(b)).contentEquals(produced), "produced $b")
            close(flat(c.getJSONArray("spt").get(b)), spt.flatMap { it.toList() }.toFloatArray(), "Spt $b", 0.05f)
            close(flat(c.getJSONArray("word").get(b)), word.flatMap { it.toList() }.toFloatArray(), "MTG words $b", 0.05f)
            spikes(rows(c.getJSONArray("choice").getJSONArray(b)), ch.toTypedArray(), "choice $b")
            // The chains, as group means (the fixture keeps each cell).
            val cells = rows(c.getJSONArray("chain").getJSONArray(b))
            val per = t.langMtgPer
            val groups = cells.map { row -> FloatArray(row.size / per) { g -> var s = 0f; for (q in 0 until per) s += row[g * per + q]; s / per } }
            close(groups.flatMap { it.toList() }.toFloatArray(), chain.flatMap { it.toList() }.toFloatArray(), "MTG chains $b", 0.05f)
        }
    }

    @Test
    fun theSemanticHubMatchesPython() {
        val c = parity.getJSONObject("semantics")
        val spokes = listOf("a" to 5, "b" to 4, "c" to 3)
        val hub = AetherSemantics("p", spokes, 16, c.getLong("seed"))
        close(flat(c.getJSONArray("w_in_init")), hub.wIn, "the hub's initial synapses", 1e-5f)
        val concepts = rows(c.getJSONArray("concepts"))
        val joined = concepts.map { x -> hub.joined(mapOf("a" to x.copyOfRange(0, 5), "b" to x.copyOfRange(5, 9), "c" to x.copyOfRange(9, 12))) }
        close(flat(c.getJSONArray("joined")), joined.flatMap { it.toList() }.toFloatArray(), "joined spokes", 1e-5f)
        hub.learnInputs(joined, ints(c.getJSONArray("order")))
        close(flat(c.getJSONArray("w_in")), hub.wIn, "competitive learning", 1e-4f)
        close(flat(c.getJSONArray("bias")), hub.bias, "excitability", 1e-4f)
        val pres = rows(c.getJSONArray("presentations")).toList()
        val targets = mapOf("a" to List(pres.size) { concepts[it % 6].copyOfRange(0, 5) }, "b" to List(pres.size) { concepts[it % 6].copyOfRange(5, 9) },
            "c" to List(pres.size) { concepts[it % 6].copyOfRange(9, 12) })
        val r = hub.learnReadouts(pres, targets, epochs = 20)
        close(flat(c.getJSONArray("rates")), r.flatMap { it.toList() }.toFloatArray(), "the spiking hub's rates", 0.05f)
        val wOut = c.getJSONObject("w_out")
        for (s in listOf("a", "b", "c")) close(flat(wOut.getJSONArray(s)), hub.wOut.getValue(s), "readout $s", 0.05f)
        hub.alive = flat(c.getJSONArray("alive"))
        val sp = c.getJSONArray("spikes")
        for (b in 0 until 3) spikes(rows(sp.getJSONArray(b)), hub.run(pres[b], 60), "lesioned hub $b")
        // Online learning (the brain's).
        val online = AetherSemantics("q", spokes, 16, c.getLong("seed"))
        val o = c.getJSONObject("online")
        online.learnOnline(joined[0], flat(o.getJSONArray("rates")))
        close(flat(o.getJSONArray("w_in")), online.wIn, "online competitive learning", 1e-4f)
        close(flat(o.getJSONArray("bias")), online.bias, "online excitability", 1e-4f)
        val ow = o.getJSONObject("w_out")
        for (s in listOf("a", "b", "c")) close(flat(ow.getJSONArray(s)), online.wOut.getValue(s), "online readout $s", 1e-4f)
    }

    @Test
    fun theDorsalStreamMatchesPython() {
        val c = parity.getJSONObject("dorsal")
        val lines = rows(c.getJSONArray("lines").getJSONArray(0))
        val d = AetherLanguage.DorsalStream(6)
        d.beginPass()
        val got = Array(lines.size) { d.step(lines[it]); d.pop.spikes.copyOf() }
        spikes(rows(c.getJSONArray("spikes").getJSONArray(0)), got, "Spt")
        val held = d.held()
        close(flat(c.getJSONArray("held")), held, "held", 1e-4f)
        d.learn(held, flat(c.getJSONArray("produced")))
        close(flat(c.getJSONArray("w_af")), d.wAf, "babbling", 1e-4f)
        // The fixture's drive is through the arcuate after babbling.
        close(flat(c.getJSONArray("drive")), d.drive(held), "the arcuate's drive", 1e-4f)
    }

    @Test
    fun divaMatchesPython() {
        val c = parity.getJSONObject("speech_motor")
        val sm = AetherSpeechMotor.SpeechMotor(2, 6)
        flat(c.getJSONArray("target")).copyInto(sm.audTarget)
        val bx = rows(c.getJSONArray("babble"))
        sm.babble(bx.toList(), bx.map { r -> FloatArray(r.size) { r[it] * 0.8f + 0.1f } })
        close(flat(c.getJSONArray("transform")), sm.transform, "the auditory-motor transform", 1e-4f)
        val centres = flat(c.getJSONArray("centres")).map { it.toDouble() }.toDoubleArray()
        val shift = AetherSpeechMotor.formantShift(centres, 150.0)
        close(flat(c.getJSONArray("shift")), shift, "the formant shift", 1e-5f)
        val f1 = flat(c.getJSONArray("f1"))
        val tg = rows(c.getJSONArray("target"))
        for (p in 0 until 2) assertTrue(abs(f1[p] - AetherSpeechMotor.firstFormant(tg[p], centres)) < 1e-2, "F1 $p")
        fun compare(key: String, results: List<AetherSpeechMotor.SpeechMotor.Result>) {
            val want = c.getJSONObject(key)
            for ((b, r) in results.withIndex()) {
                close(flat(want.getJSONArray("produced").get(b)), r.produced.flatMap { it.toList() }.toFloatArray(), "$key produced $b", 0.05f)
                close(flat(want.getJSONArray("feedback").get(b)), r.feedback.flatMap { it.toList() }.toFloatArray(), "$key feedback $b", 0.1f)
            }
        }
        val first = listOf(0, 1).map { p -> sm.produce(p, 160).also { sm.learnFeedforward(p); sm.learnSomaticTargets(p) } }
        compare("first", first)
        close(flat(c.getJSONArray("ff")), sm.ff, "feedforward learning", 0.05f)
        close(flat(c.getJSONArray("som_target")), sm.somTarget, "somatosensory targets", 0.05f)
        compare("second", listOf(1, 0).map { p -> sm.produce(p, 160, perturb = shift) })
    }

    @Test
    fun theErrorMapMatchesPython() {
        val c = parity.getJSONObject("error_map")
        val region = c.getDouble("region").toFloat()
        for (b in 0 until 2) {
            val em = AetherSpeechMotor.ErrorMap(5, 1.0)
            val st = rows(c.getJSONArray("state").getJSONArray(b)); val tg = rows(c.getJSONArray("target").getJSONArray(b))
            val on = flat(c.getJSONArray("on").get(b))
            val got = Array(st.size) { em.step(st[it], tg[it], on[it], region) }
            close(flat(c.getJSONArray("error").get(b)), got.flatMap { it.toList() }.toFloatArray(), "error map $b", 0.02f)
        }
    }

    @Test
    fun theMotorSystemMatchesPython() {
        val c = parity.getJSONObject("motor")
        val mo = AetherMotor.Motor("p", c.getLong("seed"))
        val info = mo.babble(DevStream(4, "phase9/parity/babble"), trials = 12, epochs = 2)
        val b = c.getJSONObject("babble")
        close(flat(b.getJSONArray("postures")), info.postures.flatMap { r -> r.map { it.toFloat() } }.toFloatArray(), "babbled postures", 0.02f)
        close(flat(b.getJSONArray("speeds")), info.speeds.flatMap { r -> r.map { it.toFloat() } }.toFloatArray(), "babbled speeds", 0.05f)
        close(flat(c.getJSONArray("forward_gain")), mo.forwardGain, "the forward model's gain", 0.05f)
        close(flat(c.getJSONArray("w_joint")), mo.wJoint, "the joint areas' gains", 0.1f)
        close(flat(c.getJSONArray("base_arm")), mo.baseArm, "M1's baseline rates", 0.05f)
        close(flat(c.getJSONArray("w_arm")), mo.wArm, "the direction-to-rotation map", 0.15f)
        val hand = flat(c.getJSONArray("hand"))
        val start = rows(c.getJSONArray("start")); val goals = rows(c.getJSONArray("goals"))
        val hg = rows(c.getJSONArray("hand_goals")).map { r -> FloatArray(4) { if (r[it] < -98f) Float.NaN else r[it] } }
        val got = mo.hand(start[0])
        assertTrue(abs(got[0] - hand[0]) < 1e-5 && abs(got[1] - hand[1]) < 1e-5, "forward kinematics")
        val ext = c.getJSONArray("ext")
        val angles = c.getJSONArray("angles")
        for (s in 0 until 2) {
            // Each body from its start with the same learned maps (the Python batch's rows).
            mo.wJoint.let { flat(c.getJSONArray("w_joint")).copyInto(it) }
            flat(c.getJSONArray("w_arm")).copyInto(mo.wArm); flat(c.getJSONArray("forward_gain")).copyInto(mo.forwardGain)
            flat(c.getJSONArray("forward_passive")).copyInto(mo.forwardPassive); flat(c.getJSONArray("forward_bias")).copyInto(mo.forwardBias)
            flat(c.getJSONArray("base_arm")).copyInto(mo.baseArm); flat(c.getJSONArray("base_joint")).copyInto(mo.baseJoint)
            val run = mo.run(60, goals = goals[s], handGoals = hg[s], ext = rows(ext.getJSONArray(s)), start = start[s], iaOn = if (s == 0) 1f else 0f)
            val want = rows(angles.getJSONArray(s))
            var worst = 0f
            for (q in want.indices) for (j in want[q].indices) worst = max(worst, abs(want[q][j] - run.angles[q][j]))
            assertTrue(worst < 1.0f, "body $s's angles over 60 ms: worst difference $worst deg")
        }
    }

    @Test
    fun theSaccadicBrainstemMatchesPython() {
        val c = parity.getJSONObject("saccades")
        val targets = listOf(floatArrayOf(12f, -5f), floatArrayOf(-30f, 8f))
        for (b in 0 until 2) {
            val sc = AetherMotor.Saccades("p", c.getLong("seed"))
            val (pos, _) = sc.run(targets[b], 120, 10f, FloatArray(2))
            close(flat(c.getJSONArray("position").get(b)), pos.flatMap { it.toList() }.toFloatArray(), "eye position $b", 0.02f)
        }
    }

    @Test
    fun theFaceMatchesPython() {
        val c = parity.getJSONObject("face")
        val vol = rows(c.getJSONArray("voluntary")); val emo = rows(c.getJSONArray("emotional"))
        val cortex = rows(c.getJSONArray("cortex")); val nerve = rows(c.getJSONArray("nerve"))
        for (b in 0 until 2) {
            val got = AetherMotor.Face().run(vol[b], emo[b], 80, cortex[b], nerve[b])
            close(flat(c.getJSONArray("level").get(b)), got.flatMap { it.toList() }.toFloatArray(), "action units $b", 0.02f)
        }
    }

    @Test
    fun aNewBrainHasItsLanguageAndMotorSystemsAndKeepsThem() {
        val res = AetherTuning.sensoryResolution; val trials = AetherTuning.motBabbleTrials
        AetherTuning.sensoryResolution = 32
        AetherTuning.motBabbleTrials = 40                  // a short babble: the maps' quality is Python's to validate
        try {
            val brain = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
            brain.configureCells()
            val lang = assertNotNull(brain.language, "a new brain with sensory systems has its language and motor systems")
            brain.setLearning(true)
            val steps = 4
            val audio = SpikeSequence(steps * 10, brain.auditoryInputDim, 1, 1)
            for (s in 0 until steps * 10) { audio[s].data[t.phonemeBandLow + 3] = 1f; audio[s].data[t.wordBandLow + 5] = 1f }
            val wIn = lang.atl.wIn.copyOf()
            brain.forward(null, audio)
            val held = lang.dorsal.held()
            assertEquals(3, held.indices.maxByOrNull { held[it] }, "Spt holds the phoneme heard")
            assertEquals(3, lang.afDrive.indices.maxByOrNull { lang.afDrive[it] }, "...and the arcuate drives its line in Broca")
            assertTrue(wIn.indices.any { wIn[it] != lang.atl.wIn[it] }, "the ATL hub learns from the pass")
            val pose = assertNotNull(brain.act(), "the motor system acts between passes")
            assertTrue(lang.motor.forwardGain.any { it != 0f }, "she babbled before she first moved")
            assertTrue(AetherMotor.DOFS.all { it.name in pose } && "gaze" in pose && "face" in pose, "the pose names every joint, the gaze and the face")
            assertNotNull(AetherPoseBus.latest, "the pose is published for the avatar")
            brain.holdPosture(mapOf("shoulder_l" to 45f, "elbow_l" to 75f))
            val moved = brain.act(400)!!
            assertTrue(abs((moved["shoulder_l"] as Float) - 45f) < 15f, "premotor cortex's joint goal moves the arm")
            lang.dorsal.wAf.fill(0.0123f)
            val file = File.createTempFile("aether-phase9", ".bin")
            try {
                brain.save(file)
                val again = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
                assertTrue(again.load(file), "a format-11 checkpoint loads")
                val l2 = assertNotNull(again.language)
                assertTrue(l2.dorsal.wAf.all { it == 0.0123f }, "...and keeps the arcuate's learned weights")
                assertTrue(l2.motor.forwardGain.contentEquals(lang.motor.forwardGain), "...and the motor maps")
            } finally { file.delete() }
        } finally { AetherTuning.sensoryResolution = res; AetherTuning.motBabbleTrials = trials }
    }
}
