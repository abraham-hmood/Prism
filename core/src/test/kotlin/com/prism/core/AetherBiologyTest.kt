package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherBiology
import com.prism.launcher.aether.AetherBiologySuite
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGenome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.DevStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 1 in Kotlin: the biology suite's analyses read the same synthetic data to the same values as
 * Python's (`test_biology.py` writes the cases to `biology_parity.json`), the protocol and paradigm
 * specs are the shared ones, and the whole suite runs on a grown Kotlin brain at reduced scale.
 */
class AetherBiologyTest {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/biology_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val cases = fixture.getJSONObject("cases")

    // ── the same synthetic data test_biology.py generates ─────────────────────────────────

    private fun bernoulli(seed: Long, name: String, steps: Int, neurons: Int, p16: Long): Array<DoubleArray> {
        val s = DevStream(seed, name)
        return Array(steps) { t -> DoubleArray(neurons) { j -> if (s.u16(t.toLong() * neurons + j) < p16) 1.0 else 0.0 } }
    }

    private fun uniform(seed: Long, name: String, n: Int): DoubleArray {
        val s = DevStream(seed, name)
        return DoubleArray(n) { ((s.bits(it.toLong()) ushr 11).toDouble() + 0.5) / (1L shl 53).toDouble() }
    }

    private fun gaussian(seed: Long, name: String, n: Int): DoubleArray {
        val u = uniform(seed, name, 2 * n)
        return DoubleArray(n) { sqrt(-2.0 * ln(u[2 * it])) * cos(2.0 * PI * u[2 * it + 1]) }
    }

    private fun coupledSignal(seed: Long, steps: Int, coupled: Boolean): DoubleArray {
        val noise = gaussian(seed, "pac-noise", steps)
        return DoubleArray(steps) { i ->
            val t = i / 1000.0
            val theta = sin(2 * PI * 6.0 * t)
            val envelope = if (coupled) 1.0 + 0.8 * theta else 1.0
            theta + 0.4 * envelope * sin(2 * PI * 50.0 * t) + 0.3 * noise[i]
        }
    }

    private fun powerlawNoise(seed: Long, steps: Int, exponent: Double): DoubleArray {
        val re = gaussian(seed, "plaw", steps); val im = DoubleArray(steps)
        AetherBiology.fft(re, im)
        val half = steps / 2
        for (k in 0..half) {
            val f = if (k == 0) 1.0 else k.toDouble()
            val g = Math.pow(f, exponent / 2.0)
            re[k] /= g; im[k] /= g
            if (k in 1 until half) { re[steps - k] = re[k]; im[steps - k] = -im[k] }
        }
        im[0] = 0.0; im[half] = 0.0
        AetherBiology.fft(re, im, inverse = true)
        return re
    }

    private fun simulateDdm(seed: Long, v: Double, a: Double, ter: Double, trials: Int, s: Double = 0.1, dt: Double = 0.001): Pair<Double, DoubleArray> {
        val noise = gaussian(seed, "ddm", trials * 4000)
        var correct = 0
        val rts = ArrayList<Double>()
        for (k in 0 until trials) {
            var x = a / 2.0
            for (i in 0 until 4000) {
                x += v * dt + s * sqrt(dt) * noise[k * 4000 + i]
                if (x >= a) { correct++; rts += ter + (i + 1) * dt; break }
                if (x <= 0) break
            }
        }
        return correct.toDouble() / trials to rts.toDoubleArray()
    }

    private fun close(name: String, want: Double, got: Double, rel: Double = 1e-6) {
        assertTrue(abs(want - got) <= rel * maxOf(1.0, abs(want)), "$name: Python $want, Kotlin $got")
    }

    @Test
    fun theAnalysesReadSyntheticDataAsPythonDoes() {
        val poisson = bernoulli(5, "poisson", 20000, 40, 328)
        close("poisson rate", cases.getDouble("poisson_rate"), AetherBiology.ratesHz(poisson).average())
        close("poisson CV", cases.getDouble("poisson_cv"), AetherBiology.isiCv(poisson).first)
        val binomial = bernoulli(6, "fano", 400, 30, 6554)
        val counts = Array(40) { b -> DoubleArray(30) { j -> var s = 0.0; for (t in b * 10 until (b + 1) * 10) s += binomial[t][j]; s } }
        close("fano", cases.getDouble("fano"), AetherBiology.fano(counts))
        val logn = gaussian(7, "lognormal", 2000).map { Math.pow(10.0, 0.5 + 0.4 * it) }.toDoubleArray()
        val ln = AetherBiology.lognormality(logn)
        close("lognormal skew", cases.getJSONObject("lognormal").getDouble("skew"), ln.skew)
        close("lognormal ks", cases.getJSONObject("lognormal").getDouble("ks"), ln.ks)
        val expo = AetherBiology.lognormality(uniform(8, "expo", 2000).map { -ln(it) }.toDoubleArray())
        close("exponential skew", cases.getJSONObject("exponential").getDouble("skew"), expo.skew)

        val sineNoise = gaussian(9, "sine", 4096)
        val sine = DoubleArray(4096) { sin(2 * PI * 40.0 * it / 1000.0) + 0.1 * sineNoise[it] }
        val (freqs, psd) = AetherBiology.welchPsd(sine)
        close("sine peak", cases.getDouble("sine_peak"), freqs[psd.indices.maxByOrNull { psd[it] }!!])
        for (e in listOf(1, 2)) {
            val shape = AetherBiology.welchPsd(powerlawNoise(10, 16384, e.toDouble())).let { AetherBiology.spectrumShape(it.first, it.second) }
            close("1/f^$e exponent", cases.getJSONObject("powerlaw_$e").getDouble("exponent"), shape.exponent, 1e-5)
        }
        for ((key, coupled) in listOf("pac_on" to true, "pac_off" to false)) {
            val pac = AetherBiology.pacZscore(coupledSignal(12, 4000, coupled), DevStream(11, "surrogates"))
            close("$key MI", cases.getJSONObject(key).getDouble("mi"), pac.mi, 1e-5)
            close("$key z", cases.getJSONObject(key).getDouble("z"), pac.z, 1e-4)
            assertEquals(cases.getJSONObject(key).getBoolean("coupled"), pac.coupled, "$key coupled")
        }
        close("pairwise r", cases.getJSONObject("correlation").getDouble("mean_r"), AetherBiology.pairwiseCorrelation(bernoulli(13, "corr", 20000, 20, 3277)).first)
        val pre = bernoulli(14, "ei", 2000, 40, 6554)
        val w = DoubleArray(40 * 5) { if (it / 5 < 20) 0.5 else -0.5 }
        val balanced = Array(pre.size) { t -> DoubleArray(40) { pre[t][it % 20] } }
        val ei = AetherBiology.eiBalance(balanced, w, 40, 5)
        close("balanced tracking", cases.getJSONObject("ei_balanced").getDouble("tracking"), ei.tracking)
        val free = AetherBiology.eiBalance(pre, w, 40, 5)
        close("free tracking", cases.getJSONObject("ei_free").getDouble("tracking"), free.tracking)
        close("free cancellation", cases.getJSONObject("ei_free").getDouble("cancellation"), free.cancellation)

        val (acc, rts) = simulateDdm(15, 0.25, 0.12, 0.3, 300)
        val mean = rts.average(); val variance = rts.sumOf { (it - mean) * (it - mean) } / rts.size
        val fit = AetherBiology.ezDiffusion(acc, variance, mean, 300)
        val ddm = cases.getJSONObject("ddm")
        close("ddm accuracy", ddm.getDouble("accuracy"), acc)
        close("ez v", ddm.getDouble("v"), fit.v, 1e-5); close("ez a", ddm.getDouble("a"), fit.a, 1e-5); close("ez ter", ddm.getDouble("ter"), fit.ter, 1e-5)
        close("cohen's d", cases.getDouble("cohens_d"), AetherBiology.cohensD(doubleArrayOf(1.0, 2.0, 3.0, 4.0), doubleArrayOf(0.0, 1.0, 1.5, 2.0)))
        close("erf", cases.getDouble("erf"), AetherBiology.erf(0.7), 1e-12)
    }

    private fun jsonValue(v: Any?): Any? = when (v) {
        is JSONArray -> (0 until v.length()).map { jsonValue(v.get(it)) }
        is Number -> if (v.toDouble() == Math.floor(v.toDouble()) && v !is Double) v.toLong() else v.toDouble()
        else -> v
    }

    private fun kotlinValue(v: Any?): Any? = when (v) {
        is List<*> -> v.map { kotlinValue(it) }
        is Int -> v.toLong()
        is Double -> v
        else -> v
    }

    @Test
    fun theProtocolAndParadigmsAreTheSharedOnes() {
        val protocol = fixture.getJSONObject("protocol")
        assertEquals(protocol.keys().asSequence().toSet(), AetherBiologySuite.PROTOCOL.keys)
        for (name in protocol.keys()) {
            val want = protocol.getJSONObject(name)
            val got = AetherBiologySuite.PROTOCOL.getValue(name)
            assertEquals(want.keys().asSequence().toSet(), got.keys, "protocol $name")
            for (k in want.keys()) assertEquals(jsonValue(want.get(k)), kotlinValue(got.getValue(k)), "protocol $name.$k")
        }
    }

    @Test
    fun theWholeSuiteRunsOnAGrownBrainAtReducedScale() {
        val geometry = AetherGeometry(4, 8, 16, 128, 128, 256, 256, 128, 16)
        val brain = AetherConnectome(geometry = geometry)
        brain.develop(seed = 7L, genome = AetherGenome.load())
        val started = System.currentTimeMillis()
        // Half scale: at a quarter, evidence-accumulation paradigms (Stroop, the attentional blink) run so
        // few trials that whether any reaches a correct decision -- and so a measurement -- is chance.
        val results = AetherBiologySuite(brain).runAll(scale = 0.5) { println("  $it") }
        println("Biology suite: ${results.count { it.meets }}/${results.size} meet their targets in ${(System.currentTimeMillis() - started) / 1000} s")
        val specs = fixture.getJSONArray("paradigms")
        assertEquals(specs.length(), results.size, "every paradigm in the shared list ran")
        for (k in 0 until specs.length()) {
            val spec = specs.getJSONObject(k)
            val r = results[k]
            assertEquals(spec.getString("id"), r.id)
            for ((field, value) in listOf("title" to r.title, "source" to r.source, "expected" to r.expected, "tolerance" to r.tolerance))
                assertEquals(spec.getString(field), value, "${r.id} $field")
            assertTrue(hasNumber(r.measured), "${r.id} produced a measurement")
        }
    }

    private fun hasNumber(v: Any?): Boolean = when (v) {
        is Double -> v.isFinite()
        is Float -> v.isFinite()
        is Int, is Long -> true
        is Map<*, *> -> v.values.any { hasNumber(it) }
        is List<*> -> v.any { hasNumber(it) }
        else -> false
    }
}
