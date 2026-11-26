package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherAuditory
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherDorsal
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherMultisensory
import com.prism.launcher.aether.AetherSomatosensory
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.AetherVision
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Phase 8 (sensory systems) in the Kotlin port, against AetherCortex's Python reference.
 *
 * The fixture is `tests/fixtures/phase8_parity.json`, written by the Python repo's `test_phase8.py`: the
 * image operations, the retina over a stream of frames, V1 on LGN spikes, V2, V4 (with its competitive
 * development), IT (with the trace rule), the motion stream, conspicuity and the colliculus's saccades, the
 * cochlea and auditory nerve, the brainstem (with the space map's calibration), the auditory cortex (with
 * the parabelt's development), the STS (learning and running) and S1 on a body with touch, vibration and
 * movement (and area 3a's development). Each stage runs on the Python stage before it, so a difference
 * stays where it arises. The biology (orientation tuning, receptive-field growth, IT invariance, MT and MST,
 * pop-out and inhibition of return, tonotopy and phase locking, ITD/ILD and localisation, A1/belt/parabelt,
 * the McGurk effect, two-point thresholds, proprioception) is validated in Python on the shared model.
 */
class AetherPhase8Test {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/phase8_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val parity = fixture.getJSONObject("parity")

    /** Every number in a nested array, in order (row-major: the Python port's flattening). */
    private fun flat(a: Any): FloatArray {
        val out = ArrayList<Float>()
        fun walk(x: Any) { if (x is JSONArray) for (i in 0 until x.length()) walk(x.get(i)) else out.add((x as Number).toFloat()) }
        walk(a)
        return out.toFloatArray()
    }
    private fun flatD(a: Any): DoubleArray {
        val out = ArrayList<Double>()
        fun walk(x: Any) { if (x is JSONArray) for (i in 0 until x.length()) walk(x.get(i)) else out.add((x as Number).toDouble()) }
        walk(a)
        return out.toDoubleArray()
    }
    /** The outermost axis as rows, each flattened. */
    private fun rows(a: JSONArray) = Array(a.length()) { flat(a.get(it)) }

    private fun close(want: FloatArray, got: FloatArray, what: String, rel: Float = 1e-4f) {
        assertEquals(want.size, got.size, "$what: size")
        var scale = 0f
        for (x in want) scale = max(scale, abs(x))
        var worst = 0f
        for (k in want.indices) worst = max(worst, abs(want[k] - got[k]))
        assertTrue(worst <= rel * max(scale, 1e-6f), "$what: worst difference $worst against a largest value $scale")
    }

    private fun closeD(want: DoubleArray, got: DoubleArray, what: String, rel: Double = 1e-6) {
        assertEquals(want.size, got.size, "$what: size")
        var scale = 0.0
        for (x in want) scale = max(scale, abs(x))
        var worst = 0.0
        for (k in want.indices) worst = max(worst, abs(want[k] - got[k]))
        assertTrue(worst <= rel * max(scale, 1e-12), "$what: worst difference $worst against a largest value $scale")
    }

    /** Spike trains equal, but for a few threshold crossings that float rounding can move ([tolerance] of the spikes). */
    private fun spikes(want: Array<FloatArray>, got: Array<FloatArray>, what: String, tolerance: Float = 0.01f, mustFire: Boolean = true) {
        assertEquals(want.size, got.size, "$what: steps")
        var mismatched = 0; var total = 0f
        for (t in want.indices) { assertEquals(want[t].size, got[t].size, "$what: width"); for (j in want[t].indices) { if (want[t][j] != got[t][j]) mismatched++; total += want[t][j] } }
        assertTrue(mismatched <= tolerance * max(total, 1f), "$what: $mismatched spikes differ of $total")
        if (mustFire) assertTrue(total > 0f, "$what: the reference fires")
    }

    @Test
    fun theFixtureSharesTheClock() = assertEquals(parity.getDouble("sim_dt_ms").toFloat(), AetherTuning.simDtMs)

    @Test
    fun imageOperationsMatch() {
        val c = parity.getJSONObject("ops")
        val m = flat(c.getJSONArray("map"))
        val size = 12 * 12 * 3
        val blur = FloatArray(m.size); val pool = ArrayList<Float>(); val conv = ArrayList<Float>()
        val bank = AetherVision.onOffBank(4, AetherVision.PHASES, 7, 4.0, 1.5, 0.5)
        close(flat(c.getJSONArray("bank")), bank, "the ON/OFF Gabor bank", 1e-5f)
        for (b in 0 until 2) {
            val img = m.copyOfRange(b * size, (b + 1) * size)
            AetherVision.blur(img, 12, 12, 3, 1.5).copyInto(blur, b * size)
            pool.addAll(AetherVision.pool(img, 12, 12, 3, 1, 2).toList())
            val two = FloatArray(12 * 12 * 2) { img[(it / 2) * 3 + it % 2] }
            conv.addAll(AetherVision.conv(two, 12, 12, 2, bank, 7, 16, 4).toList())
        }
        close(flat(c.getJSONArray("blur")), blur, "blur (normalised convolution)", 1e-5f)
        close(flat(c.getJSONArray("pool")), pool.toFloatArray(), "pooling", 1e-5f)
        close(flat(c.getJSONArray("conv")), conv.toFloatArray(), "receptive fields over a reflected border", 1e-5f)
    }

    @Test
    fun theRetinaMatchesPython() {
        val c = parity.getJSONObject("retina")
        val size = c.getInt("size")
        val ret = AetherVision.Retina("p", size, size, c.getLong("seed"))
        close(flat(c.getJSONArray("mosaic")), ret.mosaic, "the cone mosaic", 0f)
        val frames = rows(c.getJSONArray("frames"))
        val sp = c.getJSONObject("spikes")
        val got = mapOf("midget_on" to ret.midgetOn, "midget_off" to ret.midgetOff, "parasol_on" to ret.parasolOn, "parasol_off" to ret.parasolOff)
            .mapValues { Array(frames.size) { FloatArray(0) } }.toMutableMap()
        for ((s, f) in frames.withIndex()) {
            ret.step(f)
            got["midget_on"]!![s] = ret.midgetOn.spikes.copyOf(); got["midget_off"]!![s] = ret.midgetOff.spikes.copyOf()
            got["parasol_on"]!![s] = ret.parasolOn.spikes.copyOf(); got["parasol_off"]!![s] = ret.parasolOff.spikes.copyOf()
        }
        for ((k, v) in got) spikes(rows(sp.getJSONArray(k)), v, "retina $k")
        close(flat(c.getJSONArray("adapt")), ret.adapt, "light adaptation", 1e-4f)
        close(flat(c.getJSONArray("parvo")), ret.parvo, "the midget pathway's low-pass", 1e-3f)
    }

    @Test
    fun theVentralStreamMatchesPython() {
        val c = parity.getJSONObject("ventral")
        val lgn = rows(c.getJSONArray("lgn"))
        val v1 = AetherVision.V1("p", 16, 16)
        val simple = Array(lgn.size) { FloatArray(0) }; val complex = Array(lgn.size) { FloatArray(0) }
        for ((s, f) in lgn.withIndex()) {
            v1.step(FloatArray(256) { f[it * 3] }, FloatArray(256) { f[it * 3 + 1] })
            simple[s] = v1.simple.spikes.copyOf(); complex[s] = v1.complex.spikes.copyOf()
        }
        spikes(rows(c.getJSONArray("simple")), simple, "V1 simple cells")
        spikes(rows(c.getJSONArray("complex")), complex, "V1 complex cells")
        // V2 on Python's complex cells.
        val pyComplex = rows(c.getJSONArray("complex"))
        val v2 = AetherVision.V2("p", v1.sites, v1.nOri)
        val v2Out = Array(pyComplex.size) { s -> v2.step(pyComplex[s], v1.sites); v2.cells.spikes.copyOf() }
        spikes(rows(c.getJSONArray("v2")), v2Out, "V2")
        val pyV2 = rows(c.getJSONArray("v2"))
        val v4 = AetherVision.V4("p", v2.sites, v2.nFeat, 4)
        close(flat(c.getJSONArray("v4_w_init")), v4.w, "V4's fragments at birth", 1e-6f)
        val mean = FloatArray(pyV2[0].size) { k -> var s = 0f; for (r in pyV2) s += r[k]; s / pyV2.size }
        v4.develop(v4.patches(mean))
        close(flat(c.getJSONArray("v4_w")), v4.w, "V4's fragments after development", 1e-4f)
        val v4Out = Array(pyV2.size) { s -> v4.step(pyV2[s]); v4.cells.spikes.copyOf() }
        spikes(rows(c.getJSONArray("v4")), v4Out, "V4")
        val pyV4 = rows(c.getJSONArray("v4"))
        val it = AetherVision.IT("p", v4.sites, v4.nFeat, c.getInt("it_n"), 5)
        close(flat(c.getJSONArray("it_w_init")), it.w, "IT's weights at birth", 1e-5f)
        it.learning = true
        val first = Array(pyV4.size) { s -> it.step(pyV4[s]); it.cells.spikes.copyOf() }
        it.endPresentation()
        it.beginPresentation()
        val second = Array(pyV4.size) { s -> it.step(pyV4[s]); it.cells.spikes.copyOf() }
        it.endPresentation()
        spikes(rows(c.getJSONArray("it")), first, "IT", mustFire = false)
        spikes(rows(c.getJSONArray("it2")), second, "IT after one presentation's learning", mustFire = false)
        close(flat(c.getJSONArray("it_w")), it.w, "IT's weights after the trace rule", 1e-3f)
        close(flat(c.getJSONArray("it_mean")), it.mean, "the mean pattern inhibition matches", 1e-4f)
        close(flat(c.getJSONArray("it_trace")), it.trace, "the trace", 1e-3f)
    }

    @Test
    fun theMotionStreamMatchesPython() {
        val c = parity.getJSONObject("motion")
        val magno = rows(c.getJSONArray("magno"))
        val ms = AetherDorsal.MotionStream("p", 16, 16)
        close(flat(c.getJSONArray("templates")), ms.templates, "MSTd's templates", 1e-5f)
        val ds = Array(magno.size) { FloatArray(0) }; val mt = Array(magno.size) { FloatArray(0) }; val mst = Array(magno.size) { FloatArray(0) }
        for ((s, f) in magno.withIndex()) { ms.step(f); ds[s] = ms.ds.spikes.copyOf(); mt[s] = ms.mt.spikes.copyOf(); mst[s] = ms.mst.spikes.copyOf() }
        spikes(rows(c.getJSONArray("ds")), ds, "V1 direction cells")
        spikes(rows(c.getJSONArray("mt")), mt, "MT", mustFire = false)
        spikes(rows(c.getJSONArray("mst")), mst, "MST", mustFire = false)
    }

    @Test
    fun priorityAndSaccadesMatchPython() {
        val c = parity.getJSONObject("eyes")
        val maps = AetherDorsal.conspicuity(flat(c.getJSONArray("on")), flat(c.getJSONArray("off")), 16, flat(c.getJSONArray("complex")), 8, 8,
            flat(c.getJSONArray("mt")), 4, 8, 4)
        close(flat(c.getJSONArray("maps")), maps, "the conspicuity maps", 1e-4f)
        val eyes = AetherDorsal.Oculomotor("p", 4)
        val made = eyes.run(flat(c.getJSONArray("maps")), 400)
        val want = c.getJSONArray("saccades")
        assertEquals(want.length(), made.size, "the number of saccades")
        for (k in made.indices) {
            val w = want.getJSONArray(k)
            assertEquals(w.getInt(1), made[k].second, "saccade $k's target")
            assertTrue(abs(w.getInt(0) - made[k].first) <= 2, "saccade $k's time: ${w.getInt(0)} vs ${made[k].first}")
        }
        assertTrue(made.isNotEmpty(), "the colliculus makes a saccade")
        spikes(rows(c.getJSONArray("lip")), eyes.lastLip, "LIP", tolerance = 0.02f)
    }

    @Test
    fun theCochleaMatchesPython() {
        val c = parity.getJSONObject("cochlea")
        val co = AetherAuditory.Cochlea(c.getDouble("fs"), c.getInt("n"))
        closeD(flatD(c.getJSONArray("cf")), co.cf, "characteristic frequencies", 1e-9)
        val (bm, ihc, nerve) = co.run(flatD(c.getJSONArray("wave")))
        val every = { a: Array<DoubleArray> -> a.filterIndexed { i, _ -> i % 7 == 0 }.flatMap { it.toList() }.toDoubleArray() }
        closeD(flatD(c.getJSONArray("bm")), every(bm), "the basilar membrane", 1e-6)
        closeD(flatD(c.getJSONArray("ihc")), every(ihc), "the inner hair cells", 1e-6)
        closeD(flatD(c.getJSONArray("nerve")), nerve.filterIndexed { i, _ -> i % 7 == 0 }.flatMap { r -> r.flatMap { it.toList() } }.toDoubleArray(),
            "the auditory nerve", 1e-6)
    }

    @Test
    fun theBrainstemMatchesPython() {
        val c = parity.getJSONObject("brainstem")
        val bs = AetherAuditory.Brainstem(c.getDouble("fs"), c.getInt("n"), c.getLong("seed"))
        closeD(flatD(c.getJSONArray("w_space_init")), bs.wSpace.flatMap { it.toList() }.toDoubleArray(), "the space map at birth", 1e-6)
        val out = bs.run(flatD(c.getJSONArray("left")), flatD(c.getJSONArray("right")))
        closeD(flatD(c.getJSONArray("rate")), out.rate.flatMap { it.toList() }.toDoubleArray(), "the IC's rates", 1e-5)
        closeD(flatD(c.getJSONArray("onset")), out.onset, "octopus onsets", 1e-5)
        closeD(flatD(c.getJSONArray("mso")), out.mso.flatMap { f -> f.flatMap { it.toList() } }.toDoubleArray(), "MSO", 1e-5)
        closeD(flatD(c.getJSONArray("lso")), out.lso.flatMap { f -> f.flatMap { it.toList() } }.toDoubleArray(), "LSO", 1e-5)
        closeD(flatD(c.getJSONArray("features")), out.features.flatMap { it.toList() }.toDoubleArray(), "the binaural features", 1e-5)
        closeD(flatD(c.getJSONArray("space")), out.space.flatMap { it.toList() }.toDoubleArray(), "the space map", 1e-4)
        bs.calibrate(out.features, 30.0)
        closeD(flatD(c.getJSONArray("w_space")), bs.wSpace.flatMap { it.toList() }.toDoubleArray(), "the space map after vision's teaching", 1e-5)
        assertEquals(c.getDouble("localise"), bs.localise(out.features), 1e-3, "the localised azimuth")
        val levels = Array(out.rate.size) { f -> DoubleArray(bs.n) { AetherAuditory.rateToLevel(out.rate[f][it]) } }
        closeD(flatD(c.getJSONArray("levels")), levels.flatMap { it.toList() }.toDoubleArray(), "levels", 1e-5)
        close(flat(c.getJSONArray("lines")), AetherAuditory.bandLines(levels).flatMap { it.toList() }.toFloatArray(), "the band's recruitment lines", 0f)
        closeD(flatD(c.getJSONArray("band_noise")), AetherAuditory.bandNoise(1000.0, 1.0, 50.0, 20.0, 16000.0, seed = 8, sweep = 5.0), "a gliding noise band", 1e-6)
    }

    @Test
    fun theAuditoryCortexMatchesPython() {
        val c = parity.getJSONObject("auditory_cortex")
        val ac = AetherAuditory.AuditoryCortex("p", c.getInt("n_ch"), c.getInt("units"), c.getLong("seed"))
        close(flat(c.getJSONArray("w_pb_init")), ac.wPb, "the parabelt at birth", 1e-6f)
        val lines = rows(c.getJSONArray("lines"))
        val core = Array(lines.size) { FloatArray(0) }; val belt = Array(lines.size) { FloatArray(0) }; val pb = Array(lines.size) { FloatArray(0) }
        for ((s, l) in lines.withIndex()) { ac.step(l); core[s] = ac.core.spikes.copyOf(); belt[s] = ac.belt.spikes.copyOf(); pb[s] = ac.parabelt.spikes.copyOf() }
        spikes(rows(c.getJSONArray("core")), core, "A1 core")
        spikes(rows(c.getJSONArray("belt")), belt, "the belt", mustFire = false)
        spikes(rows(c.getJSONArray("parabelt")), pb, "the parabelt", mustFire = false)
        val pyBelt = rows(c.getJSONArray("belt"))
        ac.developParabelt(arrayOf(FloatArray(ac.nBelt) { k -> var s = 0f; for (r in pyBelt) s += r[k]; s / pyBelt.size + 0.01f }))
        close(flat(c.getJSONArray("w_pb")), ac.wPb, "the parabelt after development", 1e-4f)
    }

    @Test
    fun theStsMatchesPython() {
        val c = parity.getJSONObject("sts")
        val sts = AetherMultisensory.STS("p", 6, 5, 3)
        val xa = rows(c.getJSONArray("xa")); val xv = rows(c.getJSONArray("xv"))
        val labels = Array(3) { r -> FloatArray(3) { if (it == r) 1f else 0f } }
        sts.learn(xa, xv, labels)
        sts.learn(Array(3) { r -> FloatArray(6) { xa[r][it] + 0.1f } }, xv, labels)
        close(flat(c.getJSONArray("w_a")), sts.wA, "auditory prototypes", 1e-5f)
        close(flat(c.getJSONArray("w_v")), sts.wV, "visual prototypes", 1e-5f)
        close(flat(c.getJSONArray("seen")), sts.seen, "what has been learned", 0f)
        val aud = rows(c.getJSONArray("aud")); val vis = rows(c.getJSONArray("vis"))
        val sp = Array(aud.size) { FloatArray(0) }; val ea = Array(aud.size) { FloatArray(0) }; val ev = Array(aud.size) { FloatArray(0) }
        for (s in aud.indices) { sts.step(aud[s], vis[s]); sp[s] = sts.cells.spikes.copyOf(); ea[s] = sts.lastAud.copyOf(); ev[s] = sts.lastVis.copyOf() }
        close(flat(c.getJSONArray("ea")), ea.flatMap { it.toList() }.toFloatArray(), "auditory support", 1e-4f)
        close(flat(c.getJSONArray("ev")), ev.flatMap { it.toList() }.toFloatArray(), "visual support", 1e-4f)
        spikes(rows(c.getJSONArray("spikes")), sp, "STS category cells", mustFire = false)
    }

    @Test
    fun somatosensationMatchesPython() {
        val c = parity.getJSONObject("somatosensory")
        val s1 = AetherSomatosensory.Somatosensory("p", seed = c.getLong("seed"))
        val nJ = AetherSomatosensory.JOINTS.size
        val anglesD = flatD(c.getJSONArray("angles")).let { a -> Array(a.size / nJ) { s -> DoubleArray(nJ) { a[s * nJ + it] } } }
        val out = s1.run(listOf(AetherSomatosensory.Contact("fingers", 3.0, 0.8, on = 5.0, off = 30.0),
            AetherSomatosensory.Contact("hand", 5.0, 0.1, vibration = 0.02, freq = 200.0)), anglesD, anglesD.size)
        val sp = c.getJSONObject("spikes")
        for (k in listOf("sa1", "ra1", "pc", "ia", "ii", "ib", "dcn", "vp", "a3b", "a1", "a2", "a3a"))
            spikes(rows(sp.getJSONArray(k)), out.getValue(k), "S1 pathway: $k", tolerance = 0.02f, mustFire = k !in setOf("ib", "a1", "a2", "a3a"))
        val babble = flatD(c.getJSONArray("babble")).let { a -> Array(a.size / 8) { s -> DoubleArray(8) { a[s * 8 + it] } } }
        s1.developProprioception(babble, epochs = 2)
        close(flat(c.getJSONArray("centres")), s1.centres, "area 3a's map after babbling", 1e-4f)
        val decoded = s1.decodeAngles(flat(c.getJSONArray("decode_in")))
        closeD(flatD(c.getJSONArray("decoded")), decoded, "decoded joint angles", 1e-9)
    }

    @Test
    fun aNewBrainHasItsSensesAndKeepsThem() {
        val saved = AetherTuning.sensoryResolution
        AetherTuning.sensoryResolution = 32
        try {
            val brain = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
            brain.configureCells()
            val sv = brain.senses
            assertNotNull(sv, "a new brain with loops has its sensory systems")
            assertEquals(brain.geometry.v3Dim, sv.it.n, "IT is as wide as the visual area (the VWFA reads it)")
            assertEquals(AetherTuning.speechNMels * AetherTuning.articMotorUnits, sv.a1.nCore, "A1's core is as wide as the band it replaces")
            brain.setLearning(true)
            val steps = 4
            val vision = SpikeSequence(steps, 3, 128, 128)
            for (s in 0 until steps) for (y in 40 until 88) for (x in 60 until 68) for (ch in 0 until 3) vision[s].data[ch * 128 * 128 + y * 128 + x] = 1f
            val audio = SpikeSequence(steps, brain.auditoryInputDim, 1, 1)
            for (s in 0 until steps) { for (k in AetherTuning.articBandLow until AetherTuning.articBandLow + 40) audio[s].data[k] = 1f
                audio[s].data[AetherTuning.phonemeBandLow + 3] = 1f }
            val w0 = sv.sts.wA.copyOf()
            brain.forward(vision, audio)
            var changed = 0f
            for (k in w0.indices) changed += abs(w0[k] - sv.sts.wA[k])
            assertTrue(changed > 0f, "the STS learns the phoneme heard")
            assertNotNull(brain.saccade(), "the colliculus chooses a saccade from the pass's priority map")
            val ang = brain.feel(listOf(AetherSomatosensory.Contact("fingers", 4.0, 1.0)), steps = 40)
            assertEquals(AetherSomatosensory.JOINTS.size, ang!!.size, "S1 reports the posture")
            assertTrue(sv.touchLevel > 0f, "a touch is salient on the next pass")
            brain.forward(null, audio)
            sv.it.w.fill(0.0123f)
            val file = File.createTempFile("aether-phase8", ".bin")
            try {
                brain.save(file)
                val again = AetherConnectome(geometry = AetherGeometry.scaled(0.25))
                assertTrue(again.load(file), "a format-10 checkpoint loads")
                assertTrue(again.senses!!.it.w.all { it == 0.0123f }, "...and keeps IT's learned weights")
            } finally { file.delete() }
        } finally { AetherTuning.sensoryResolution = saved }
    }
}
