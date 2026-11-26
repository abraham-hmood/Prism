package com.prism.launcher.aether

import kotlin.math.abs

/**
 * The Phase 1 biology suite on the Kotlin brain: AetherCortex's `tests/biology/rig.py` and
 * `paradigms.py`, the same 21 paradigms, the same protocol (shared through the parity fixture) and
 * the same stimuli -- counter-based streams, so both ports present identical frames and tokens.
 * Each [Result] states its source, the published value and tolerance, what was measured and
 * whether it was met. A miss is a target for a later phase, not a fault.
 *
 * Reduced scale on a phone: `scale` shortens trial counts and recordings exactly as Python's does.
 */
class AetherBiologySuite(val brain: AetherConnectome, val seed: Long = 11, val chunk: Int = 32,
                         private val bgVision: Double = 0.02, private val bgAudio: Double = 0.03,
                         val protocol: Map<String, Map<String, Any>> = PROTOCOL) {

    class Result(val id: String, val title: String, val source: String, val expected: String, val tolerance: String,
                 val measured: Map<String, Any?>, val meets: Boolean)

    private val audioDim = brain.auditoryInputDim
    private fun stream(name: String) = DevStream(seed, name)

    init {
        // The paradigms are written in 1 ms steps; an AdEx brain is recorded at its membrane clock.
        require(brain.neuronModel != "adex" || AetherTuning.simDtMs == 1.0f) {
            "the biology paradigms are written in 1 ms steps; run them with simDtMs = 1"
        }
    }

    // ── the rig ───────────────────────────────────────────────────────────────────────────

    class Stimulus(val steps: Int, val vision: Array<FloatArray>?, val audio: Array<FloatArray>)

    /** Sparse background: `bgVision` of the pixels per step (all channels) and each token with `bgAudio`. */
    fun background(name: String, steps: Int, vision: Boolean = true): Stimulus {
        val s = stream("bg/$name")
        val p16 = (bgAudio * 65536).toLong()
        val audio = Array(steps) { t -> FloatArray(audioDim) { i -> if (s.u16(t.toLong() * audioDim + i) < p16) 1f else 0f } }
        if (!vision) return Stimulus(steps, null, audio)
        val k = (bgVision * PIXELS).toInt()
        val frames = Array(steps) { t ->
            val f = FloatArray(VISION)
            for (i in 0 until k) { val px = s.below(1_000_000L + t.toLong() * k + i, PIXELS.toLong()).toInt(); for (c in 0 until 3) f[c * PIXELS + px] = 1f }
            f
        }
        return Stimulus(steps, frames, audio)
    }

    fun paint(stim: Stimulus, t0: Int, t1: Int, pixels: IntArray, channels: IntArray = intArrayOf(0, 1, 2)) {
        val v = stim.vision ?: return
        for (t in t0 until minOf(t1, stim.steps)) for (c in channels) for (px in pixels) v[t][c * PIXELS + px] = 1f
    }

    fun tokens(stim: Stimulus, t0: Int, t1: Int, indices: IntArray) {
        for (t in t0 until minOf(t1, stim.steps)) for (i in indices) stim.audio[t][i] = 1f
    }

    fun reset(episodic: Boolean = true) {
        brain.resetState()
        if (episodic) brain.resetEpisodic()
    }

    private var latencyCache: Map<String, Int>? = null

    /**
     * Each region's response latency in steps (`Rig.latency`): the onset (first step at half the
     * peak) of the response a 10 ms full-field flash plus a 10 ms tone burst evokes over background.
     * Zero for a LIF brain, which transmits within the step; an AdEx brain's signals take membrane,
     * synaptic and axonal time, so its recordings are read aligned to response onset.
     */
    fun latency(): Map<String, Int> {
        latencyCache?.let { return it }
        if (brain.neuronModel != "adex") return DEFAULT_REGIONS.associateWith { 0 }.also { latencyCache = it }
        val w = LATENCY_WINDOW
        val base = background("latency", w)
        val stim = Stimulus(w, base.vision!!.map { it.copyOf() }.toTypedArray(), base.audio.map { it.copyOf() }.toTypedArray())
        paint(stim, 0, 10, disc(64, 64, 40))
        tokens(stim, 0, 10, (0 until audioDim step 4).toList().toIntArray())
        reset()
        val b = record(base, DEFAULT_REGIONS)
        reset()
        val e = record(stim, DEFAULT_REGIONS)
        reset()
        val out = DEFAULT_REGIONS.associateWith { r ->
            val br = b.getValue(r); val er = e.getValue(r)
            val d = DoubleArray(minOf(br.size, er.size)) { t -> abs(er[t].average() - br[t].average()) }
            val peak = d.maxOrNull() ?: 0.0
            val onset = if (peak > 0) d.indexOfFirst { it >= 0.5 * peak } else 0
            if (onset <= LATENCY_MAX) onset else 0
        }
        latencyCache = out
        return out
    }

    /**
     * Drives the brain chunk by chunk; returns region -> [T][N] recording, each region aligned to its
     * response latency ([latency]): the run continues, inputs silent, for the slowest region's
     * latency, and row t of a region's recording is its response at t + latency.
     */
    fun run(stim: Stimulus, regions: Set<String> = DEFAULT_REGIONS, encode: Boolean = false,
            afterChunk: ((Int, Int) -> Unit)? = null): Map<String, Array<DoubleArray>> {
        val lat = if (regions.isEmpty()) emptyMap() else latency()
        val tail = regions.maxOfOrNull { lat[it] ?: 0 } ?: 0
        val extended = if (tail == 0) stim else Stimulus(stim.steps + tail,
            stim.vision?.let { v -> Array(stim.steps + tail) { t -> if (t < stim.steps) v[t] else FloatArray(VISION) } },
            Array(stim.steps + tail) { t -> if (t < stim.steps) stim.audio[t] else FloatArray(audioDim) })
        val rec = record(extended, regions, encode, afterChunk, stim.steps)
        return rec.mapValues { (r, v) -> val l = lat[r] ?: 0; if (v.isEmpty()) v else v.copyOfRange(l, minOf(v.size, l + stim.steps)) }
    }

    /** The unaligned recording of a run. */
    private fun record(stim: Stimulus, regions: Set<String>, encode: Boolean = false,
                       afterChunk: ((Int, Int) -> Unit)? = null, stimulusSteps: Int = stim.steps): Map<String, Array<DoubleArray>> {
        val out = regions.associateWith { ArrayList<DoubleArray>() }
        brain.probe = { region, spikes -> out[region]?.let { list -> for (s in 0 until spikes.steps) list.add(DoubleArray(spikes[s].data.size) { spikes[s].data[it].toDouble() }) } }
        try {
            var start = 0
            while (start < stim.steps) {
                val end = minOf(stim.steps, start + chunk)
                val n = end - start
                val vision = stim.vision?.let { frames -> SpikeSequence(n, 3, SIDE, SIDE).also { seq -> for (s in 0 until n) frames[start + s].copyInto(seq[s].data) } }
                val audio = SpikeSequence(n, audioDim, 1, 1).also { seq -> for (s in 0 until n) stim.audio[start + s].copyInto(seq[s].data) }
                if (encode) brain.hippocampus.encodingGate = if (AetherTuning.neuromodEnabled) brain.neuromod.encodingMultiplier().coerceIn(0.5f, 2f) else 1f
                // The paradigms are written in 1 ms steps and recorded at the membrane clock, so the
                // rig drives the physical clock directly (no frame boundary), as the Python's does.
                brain.forwardSteps(vision, audio)
                if (start < stimulusSteps) afterChunk?.invoke(start, minOf(end, stimulusSteps))
                start = end
            }
        } finally {
            brain.probe = null
        }
        return out.mapValues { it.value.toTypedArray() }
    }

    fun <T> drug(receptors: Map<String, Pair<Float, Float>>, block: () -> T): T {
        val saved = LinkedHashMap(brain.neuromod.drugs)
        brain.neuromod.drugs.putAll(receptors)
        try { return block() } finally { brain.neuromod.drugs.clear(); brain.neuromod.drugs.putAll(saved) }
    }

    fun <T> lesion(vararg regions: String, block: () -> T): T {
        val saved = HashSet(brain.lesions)
        brain.lesions.addAll(regions)
        try { return block() } finally {
            brain.lesions.clear(); brain.lesions.addAll(saved)
            if ("hippocampus" in regions && "hippocampus" !in saved) { brain.hippocampus.encodingGate = 1f; brain.hippocampus.recurrentScale = 1f }
            reset(episodic = true)
        }
    }

    private fun parietalWeights(): DoubleArray {
        val l = brain.integrationLayer
        return DoubleArray(l.weights.data.size) { (l.weights.data[it] * l.synapticMask.data[it]).toDouble() }
    }

    private fun <T> quiet(block: () -> T): T {
        val noisy = brain.allLayers().mapNotNull { layer ->
            when (layer) {
                is LIFCortexLayer -> layer to layer.noiseStd.also { layer.noiseStd = 0f }
                is ConvLIFCortexLayer -> layer to layer.noiseStd.also { layer.noiseStd = 0f }
                is DeconvLIFCortexLayer -> layer to layer.noiseStd.also { layer.noiseStd = 0f }
                else -> null
            }
        }
        val habituation = AetherTuning.convHabituationNoise
        AetherTuning.convHabituationNoise = 0f
        try { return block() } finally {
            AetherTuning.convHabituationNoise = habituation
            for ((layer, level) in noisy) when (layer) {
                is LIFCortexLayer -> layer.noiseStd = level
                is ConvLIFCortexLayer -> layer.noiseStd = level
                is DeconvLIFCortexLayer -> layer.noiseStd = level
            }
        }
    }

    // ── protocol ──────────────────────────────────────────────────────────────────────────

    private fun p(name: String, scale: Double): Map<String, Any> {
        val out = LinkedHashMap(protocol.getValue(name))
        for (key in listOf("trials", "steps", "sentences", "chunks")) {
            val v = out[key] as? Number ?: continue
            out[key] = maxOf(2, Math.round(v.toDouble() * scale).toInt())
        }
        // A spectrum needs bins narrower than the alpha band (8-13 Hz): never under 512 ms.
        (out["steps"] as? Number)?.let { out["steps"] = maxOf(MIN_RECORDING, it.toInt()) }
        return out
    }

    private fun Map<String, Any>.int(key: String) = (getValue(key) as Number).toInt()
    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any>.ints(key: String) = (getValue(key) as List<Number>).map { it.toInt() }
    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any>.doubles(key: String) = (getValue(key) as List<Number>).map { it.toDouble() }

    private fun pool(rec: Map<String, Array<DoubleArray>>, regions: List<String> = listOf("visual", "temporal", "parietal", "hippocampus", "executive")): Array<DoubleArray> {
        val parts = regions.mapNotNull { rec[it] }.filter { it.isNotEmpty() }
        return Array(parts[0].size) { t -> parts.flatMap { it[t].asList() }.toDoubleArray() }
    }

    private fun meanVec(r: Array<DoubleArray>, t0: Int, t1: Int): DoubleArray {
        val n = if (r.isEmpty()) 0 else r[0].size
        if (t1 <= t0) return DoubleArray(n)
        return DoubleArray(n) { j -> var s = 0.0; for (t in t0 until t1) s += r[t][j]; s / (t1 - t0) }
    }

    private fun popSum(row: DoubleArray, pop: IntArray): Double { var s = 0.0; for (j in pop) s += row[j]; return s }

    /** Steps until the accumulated (a - b) reaches +bound (choice +1) or -bound (-1). */
    private fun evidenceRt(r: Array<DoubleArray>, a: IntArray, b: IntArray, onset: Int, bound: Double, maxSteps: Int): Pair<Int?, Int> {
        var cum = 0.0
        val end = minOf(r.size, onset + maxSteps)
        for (t in onset until end) {
            cum += popSum(r[t], a) - popSum(r[t], b)
            if (cum >= bound) return (t - onset + 1) to 1
            if (cum <= -bound) return (t - onset + 1) to -1
        }
        return null to (if (cum > 0) 1 else if (cum < 0) -1 else 0)
    }

    // ── single neurons and populations ───────────────────────────────────────────────────

    private fun recording(scale: Double): Map<String, Array<DoubleArray>> {
        val pr = p("recording", scale)
        reset()
        return run(background("recording", pr.int("steps")))
    }

    private fun rateDistribution(rec: Map<String, Array<DoubleArray>>): Result {
        val m = AetherBiology.lognormality(AetherBiology.ratesHz(pool(rec)))
        val meets = m.meanHz in 0.5..10.0 && abs(m.skew) <= 0.5 && m.ks <= 0.1
        return Result("rate_distribution", "Firing rates are lognormal, mean a few Hz", "Buzsaki & Mizuseki 2014; Hromadka et al. 2008",
            "mean 0.5-10 Hz; log-rate skew 0; KS from lognormal small", "|skew| <= 0.5, KS <= 0.1",
            mapOf("mean_hz" to m.meanHz, "active_fraction" to m.activeFraction, "skew" to m.skew, "ks" to m.ks), meets)
    }

    private fun isiIrregularity(rec: Map<String, Array<DoubleArray>>): Result {
        val (cv, n) = AetherBiology.isiCv(pool(rec))
        return Result("isi_cv", "Spike trains are irregular (ISI CV ~1)", "Softky & Koch 1993", "median CV 1", "0.7-1.3",
            mapOf("median_cv" to cv, "neurons" to n), cv in 0.7..1.3)
    }

    private fun fanoOnset(scale: Double): Result {
        val pr = p("fano", scale)
        val pre = pr.int("pre"); val post = pr.int("post")
        val mel = IntArray(40) { AetherTuning.articBandLow + it }
        val countsPre = ArrayList<DoubleArray>(); val countsPost = ArrayList<DoubleArray>()
        for (k in 0 until pr.int("trials")) {
            reset()
            val stim = background("fano/$k", pre + post)
            paint(stim, pre, pre + post, disc(64, 64, 20))
            tokens(stim, pre, pre + post, mel)
            val rec = run(stim, setOf("parietal", "executive"))
            val cells = pool(rec, listOf("parietal", "executive"))
            countsPre += sumRows(cells, 0, pre); countsPost += sumRows(cells, pre, pre + post)
        }
        val fPre = AetherBiology.fano(countsPre.toTypedArray()); val fPost = AetherBiology.fano(countsPost.toTypedArray())
        return Result("fano_quench", "Variability ~Poisson, quenched at stimulus onset", "Churchland et al. 2010",
            "Fano ~1-1.5 before onset, falling after it", "pre 0.8-2.0; post < 0.9 x pre",
            mapOf("fano_pre" to fPre, "fano_post" to fPost), fPre in 0.8..2.0 && fPost < 0.9 * fPre)
    }

    private fun sumRows(r: Array<DoubleArray>, t0: Int, t1: Int) = DoubleArray(r[0].size) { j -> var s = 0.0; for (t in t0 until t1) s += r[t][j]; s }

    private fun lfp(rec: Map<String, Array<DoubleArray>>): DoubleArray {
        val l = brain.integrationLayer
        return AetherBiology.lfpProxy(rec.getValue("parietal_input"), parietalWeights(), l.inputSize, l.numNeurons)
    }

    private fun powerSpectrum(rec: Map<String, Array<DoubleArray>>): Result {
        val x = lfp(rec)
        val (f, psd) = AetherBiology.welchPsd(x, nperseg = minOf(512, maxOf(256, x.size / 2)))
        val m = AetherBiology.spectrumShape(f, psd)
        val meets = m.exponent in 1.0..3.0 && m.peaks.values.all { it > 0.1 }
        return Result("power_spectrum", "1/f background with theta, alpha and gamma peaks", "He et al. 2010; Buzsaki & Draguhn 2004; Donoghue et al. 2020",
            "aperiodic exponent 1-3; peaks in theta, alpha, gamma", "each peak > 0.1 log10 above the background",
            mapOf("exponent" to m.exponent, "peaks" to m.peaks), meets)
    }

    private fun thetaGammaPac(rec: Map<String, Array<DoubleArray>>): Result {
        val m = AetherBiology.pacZscore(lfp(rec), stream("pac"))
        return Result("theta_gamma_pac", "Gamma amplitude locked to theta phase", "Lisman & Jensen 2013; Tort et al. 2010",
            "significant modulation index", "z > 2 against 50 block-shuffled surrogates and MI > 0.002",
            mapOf("mi" to m.mi, "z" to m.z, "coupled" to m.coupled), m.coupled)
    }

    private fun pairwise(rec: Map<String, Array<DoubleArray>>): Result {
        val (r, pairs) = AetherBiology.pairwiseCorrelation(rec.getValue("parietal"))
        return Result("pairwise_correlation", "Weak pairwise spike-count correlations", "Cohen & Kohn 2011", "mean r ~0.1", "0.0-0.2",
            mapOf("mean_r" to r, "pairs" to pairs), r in 0.0..0.2)
    }

    private fun eiBalance(rec: Map<String, Array<DoubleArray>>): Result {
        val l = brain.integrationLayer
        val m = AetherBiology.eiBalance(rec.getValue("parietal_input"), parietalWeights(), l.inputSize, l.numNeurons)
        return Result("ei_balance", "Excitation and inhibition balanced", "van Vreeswijk & Sompolinsky 1996; Okun & Lampl 2008",
            "inhibition tracks excitation and cancels most of it", "tracking r > 0.5; |E+I|/(E+|I|) < 0.5",
            mapOf("tracking" to m.tracking, "cancellation" to m.cancellation), m.tracking > 0.5 && m.cancellation < 0.5)
    }

    // ── cognition ─────────────────────────────────────────────────────────────────────────

    class Sides(val pops: Array<IntArray>, val bound: Double)

    private fun localizeSides(reps: Int): Sides {
        val resp = arrayOf(ArrayList<Array<DoubleArray>>(), ArrayList())
        for (k in 0 until reps) for (side in 0..1) {
            reset()
            val stim = background("loc/$k/$side", 40)
            val (cx, cy) = SIDES[side]
            paint(stim, 0, 40, disc(cx, cy, 14))
            resp[side] += run(stim, setOf("visual")).getValue("visual")
        }
        val mean = Array(2) { s -> val vs = resp[s].map { meanVec(it, 0, it.size) }; DoubleArray(vs[0].size) { j -> vs.sumOf { it[j] } / vs.size } }
        val pref = DoubleArray(mean[0].size) { mean[0][it] - mean[1][it] }
        val order = pref.indices.sortedWith(compareBy<Int> { pref[it] }.thenBy { it })
        val q = maxOf(1, pref.size / 4)
        val pops = arrayOf(order.reversed().take(q).toIntArray(), order.take(q).toIntArray())
        val lead = ArrayList<Double>()
        for (s in 0..1) for (r in resp[s]) { var cum = 0.0; for (t in 0..29) cum += popSum(r[t], pops[s]) - popSum(r[t], pops[1 - s]); lead += cum }
        return Sides(pops, maxOf(1.0, 0.5 * AetherBiology.median(lead.toDoubleArray())))
    }

    private fun posner(scale: Double, sides: Sides): Result {
        val pr = p("posner", scale)
        val onset = pr.int("lead") + pr.int("cue") + pr.int("isi")
        val rts = mapOf(true to ArrayList<Double>(), false to ArrayList())
        var misses = 0
        for (k in 0 until pr.int("trials")) {
            val side = k % 2; val valid = (k / 2) % 2 == 0
            val cueSide = if (valid) side else 1 - side
            reset()
            val stim = background("posner/$k", onset + pr.int("max_rt"))
            paint(stim, pr.int("lead"), pr.int("lead") + pr.int("cue"), disc(SIDES[cueSide].first, SIDES[cueSide].second, 8))
            paint(stim, onset, onset + pr.int("max_rt"), disc(SIDES[side].first, SIDES[side].second, 14))
            val r = run(stim, setOf("visual")).getValue("visual")
            val (rt, choice) = evidenceRt(r, sides.pops[side], sides.pops[1 - side], onset, sides.bound, pr.int("max_rt"))
            if (rt == null || choice != 1) misses++ else rts.getValue(valid) += rt.toDouble()
        }
        val effect = if (rts.getValue(true).isNotEmpty() && rts.getValue(false).isNotEmpty()) rts.getValue(false).average() - rts.getValue(true).average() else Double.NaN
        return Result("posner_cueing", "Valid spatial cues speed detection", "Posner 1980", "invalid minus valid RT ~20-40 ms", "5-80 ms",
            mapOf("rt_valid_ms" to rts.getValue(true).averageOrNaN(), "rt_invalid_ms" to rts.getValue(false).averageOrNaN(),
                "cueing_effect_ms" to effect, "misses" to misses), effect in 5.0..80.0)
    }

    private fun distractor(key: String): IntArray {
        val s = stream("item/$key")
        val box = square(64, 64, 20)
        return box.filterIndexed { i, _ -> s.u16(i.toLong()) < (0.3 * 65536).toLong() }.toIntArray()
    }

    private fun attentionalBlink(scale: Double): Result {
        val pr = p("blink", scale)
        val soa = pr.int("soa"); val target = square(64, 64, 12)
        val targets = ArrayList<DoubleArray>(); val distractors = ArrayList<DoubleArray>()
        for (k in 0 until pr.int("localizer")) for (kind in listOf("t", "d")) {
            reset()
            val stim = background("blinkloc/$k/$kind", soa)
            paint(stim, 0, soa, if (kind == "t") target else distractor("loc$k"))
            val r = run(stim, setOf("visual")).getValue("visual")
            (if (kind == "t") targets else distractors) += meanVec(r, 0, r.size)
        }
        val tTpl = average(targets); val dTpl = average(distractors)
        fun score(v: DoubleArray) = AetherBiology.cosine(v, tTpl) - AetherBiology.cosine(v, dTpl)
        val theta = 0.5 * (targets.map { score(it) }.average() + distractors.map { score(it) }.average())
        val acc = LinkedHashMap<Int, Double>()
        for (lag in pr.ints("lags")) {
            var hits = 0; var conditioned = 0
            for (k in 0 until pr.int("trials")) {
                val t1 = pr.int("t1"); val t2 = t1 + lag
                reset()
                val stim = background("blink/$lag/$k", pr.int("items") * soa)
                for (i in 0 until pr.int("items")) paint(stim, i * soa, (i + 1) * soa, if (i == t1 || i == t2) target else distractor("$lag/$k/$i"))
                val r = run(stim, setOf("visual")).getValue("visual")
                val seen1 = score(meanVec(r, t1 * soa, (t1 + 1) * soa)) > theta
                val seen2 = score(meanVec(r, t2 * soa, (t2 + 1) * soa)) > theta
                if (seen1) { conditioned++; if (seen2) hits++ }
            }
            acc[lag] = if (conditioned > 0) hits.toDouble() / conditioned else Double.NaN
        }
        // The dip, from whichever of lags 2 and 3 had trials with T1 seen.
        val early = listOf(2, 3).mapNotNull { acc[it] }.filter { !it.isNaN() }.minOrNull() ?: Double.NaN
        val depth = acc.getValue(pr.ints("lags").max()) - early
        return Result("attentional_blink", "Second target missed 200-300 ms after the first", "Raymond, Shapiro & Arnell 1992",
            "T2|T1 accuracy dips at lags 2-3 versus lag 7", "dip >= 0.1",
            mapOf("t2_given_t1" to acc.mapKeys { it.key.toString() }, "blink_depth" to depth, "lag1_sparing" to ((acc[1] ?: Double.NaN) - early)), depth >= 0.1)
    }

    private fun average(vs: List<DoubleArray>) = DoubleArray(vs[0].size) { j -> vs.sumOf { it[j] } / vs.size }

    private fun memoryTrial(key: String, positions: List<Int>, probe: Int, pr: Map<String, Any>): Pair<Double, Double> {
        val step = pr.int("item") + pr.int("gap")
        val lead = 10
        val study = lead + positions.size * step
        val delay = pr.int("delay")
        val total = study + delay + pr.int("probe")
        reset()
        val stim = background(key, total)
        positions.forEachIndexed { i, pos -> paint(stim, lead + i * step, lead + i * step + pr.int("item"), disc(GRID[pos].first, GRID[pos].second, 10)) }
        paint(stim, study + delay, total, disc(GRID[probe].first, GRID[probe].second, 10))
        val r = run(stim, setOf("executive"), encode = true).getValue("executive")
        val memory = meanVec(r, study + delay - 10, study + delay)
        val response = meanVec(r, study + delay, total)
        val held = meanVec(r, study - pr.int("gap") - 10, study - pr.int("gap"))
        return AetherBiology.cosine(memory, response) to AetherBiology.cosine(held, memory)
    }

    private fun permutation9(s: DevStream, k: Int): List<Int> {
        val keys = LongArray(9) { s.bits(k * 16L + it) }
        return (0 until 9).sortedWith(Comparator { a, b -> java.lang.Long.compareUnsigned(keys[a], keys[b]).let { if (it != 0) it else a - b } })
    }

    private fun wmScores(pr: Map<String, Any>, setSize: Int, trials: Int, tag: String): List<Triple<Boolean, Double, Double>> {
        val s = stream("wm/$tag/$setSize")
        return (0 until trials).map { k ->
            val order = permutation9(s, k)
            val items = order.take(setSize)
            val old = k % 2 == 0
            val probe = if (old) items[k % setSize] else if (setSize < 9) order[setSize % 9] else items[0]
            val (score, persistence) = memoryTrial("wm/$tag/$setSize/$k", items, probe, pr)
            Triple(old, score, persistence)
        }
    }

    private fun wmCapacity(scale: Double): Result {
        val pr = p("wm", scale)
        val scores = pr.ints("set_sizes").associateWith { wmScores(pr, it, pr.int("trials"), "cap") }
        val olds = scores.values.flatten().filter { it.first }.map { it.second }
        val news = scores.values.flatten().filter { !it.first }.map { it.second }
        val theta = 0.5 * (olds.average() + news.average())
        val ks = LinkedHashMap<String, Double>()
        for ((n, r) in scores) {
            val o = r.filter { it.first }; val nw = r.filter { !it.first }
            val hit = if (o.isEmpty()) 0.0 else o.count { it.second > theta }.toDouble() / o.size
            val fa = if (nw.isEmpty()) 0.0 else nw.count { it.second > theta }.toDouble() / nw.size
            ks[n.toString()] = AetherBiology.cowanK(n, hit, fa)
        }
        val cap = ks.values.max()
        return Result("wm_capacity", "Working memory holds about four items", "Cowan 2001", "Cowan's K plateaus near 4", "3-5",
            mapOf("k_by_set_size" to ks, "capacity" to cap), cap in 3.0..5.0)
    }

    private fun serialPosition(scale: Double): Result {
        val serial = p("serial", scale)
        val pr = LinkedHashMap(p("wm", scale)).apply { put("delay", serial.getValue("delay")) }
        val trials = serial.int("trials"); val length = serial.int("length")
        val curve = DoubleArray(length)
        val newScores = ArrayList<Double>()
        val s = stream("serial")
        for (k in 0 until trials) {
            val order = permutation9(s, k)
            val items = order.take(length)
            for (pos in 0 until length) curve[pos] += memoryTrial("serial/$k/$pos", items, items[pos], pr).first
            newScores += memoryTrial("serial/$k/new", items, order[length], pr).first
        }
        val newMean = newScores.average()
        for (i in curve.indices) curve[i] = curve[i] / trials - newMean
        val middle = (2 until length - 2).map { curve[it] }.average()
        val primacy = curve[0] - middle; val recency = curve[length - 1] - middle
        return Result("serial_position", "Primacy and recency in list memory", "Murdock 1962",
            "first and last items remembered better than the middle", "primacy > 0 and recency > 0",
            mapOf("curve" to curve.toList(), "primacy" to primacy, "recency" to recency), primacy > 0 && recency > 0)
    }

    private fun stroop(scale: Double): Result {
        val pr = p("stroop", scale)
        val patch = square(64, 64, 40)
        val resp = Array(3) { ArrayList<Array<DoubleArray>>() }
        for (k in 0 until pr.int("localizer")) for (c in 0..2) {
            reset()
            val stim = background("stroop/loc/$k/$c", 40)
            paint(stim, 0, 40, patch, intArrayOf(c))
            resp[c] += run(stim, setOf("visual")).getValue("visual")
        }
        val mean = Array(3) { c -> average(resp[c].map { meanVec(it, 0, it.size) }) }
        val q = maxOf(1, mean[0].size / 4)
        val pops = Array(3) { c ->
            val pref = DoubleArray(mean[c].size) { mean[c][it] - (mean[(c + 1) % 3][it] + mean[(c + 2) % 3][it]) / 2 }
            pref.indices.sortedWith(compareBy<Int> { pref[it] }.thenBy { it }).reversed().take(q).toIntArray()
        }
        val lead = ArrayList<Double>()
        for (c in 0..2) for (r in resp[c]) { var cum = 0.0; for (t in 0..29) cum += popSum(r[t], pops[c]) - popSum(r[t], pops[(c + 1) % 3]); lead += cum }
        val bound = maxOf(1.0, 0.5 * AetherBiology.median(lead.toDoubleArray()))
        val words = IntArray(3) { AetherTuning.wordBandLow + it }
        val rts = mapOf(true to ArrayList<Double>(), false to ArrayList())
        for (k in 0 until pr.int("trials")) {
            val colour = (k / 2) % 3; val congruent = k % 2 == 0
            val word = if (congruent) colour else (colour + 1) % 3
            reset()
            val stim = background("stroop/$k", pr.int("max_rt"))
            paint(stim, 0, pr.int("max_rt"), patch, intArrayOf(colour))
            tokens(stim, 0, pr.int("max_rt"), intArrayOf(words[word]))
            val r = run(stim, setOf("visual")).getValue("visual")
            val (rt, choice) = evidenceRt(r, pops[colour], pops[(colour + 1) % 3], 0, bound, pr.int("max_rt"))
            if (rt != null && choice == 1) rts.getValue(congruent) += rt.toDouble()
        }
        val effect = if (rts.getValue(true).isNotEmpty() && rts.getValue(false).isNotEmpty()) rts.getValue(false).average() - rts.getValue(true).average() else Double.NaN
        return Result("stroop", "Incongruent colour words slow colour naming", "Stroop 1935; MacLeod 1991",
            "incongruent minus congruent RT positive", "10-200 ms",
            mapOf("rt_congruent_ms" to rts.getValue(true).averageOrNaN(), "rt_incongruent_ms" to rts.getValue(false).averageOrNaN(),
                "interference_ms" to effect), effect in 10.0..200.0)
    }

    private fun driftDiffusion(scale: Double, sides: Sides): Result {
        val pr = p("ddm", scale)
        val fits = LinkedHashMap<String, Map<String, Double>>(); val accuracy = LinkedHashMap<String, Double>()
        val coherences = pr.doubles("coherences")
        for (c in coherences) {
            val key = pyFloat(c)
            val s = stream("ddm/$key")
            val correctRts = ArrayList<Double>(); var correct = 0
            val trials = pr.int("trials"); val maxRt = pr.int("max_rt")
            for (k in 0 until trials) {
                val side = k % 2
                reset()
                val stim = background("ddm/$key/$k", maxRt)
                for (t in 0 until maxRt) {
                    val shown = if (s.u16(k * 1000L + t) < ((1 + c) / 2 * 65536).toLong()) side else 1 - side
                    paint(stim, t, t + 1, disc(SIDES[shown].first, SIDES[shown].second, 14))
                }
                val r = run(stim, setOf("visual")).getValue("visual")
                val (rt, choice) = evidenceRt(r, sides.pops[side], sides.pops[1 - side], 0, sides.bound, maxRt)
                if (choice == 1) { correct++; correctRts += (rt ?: maxRt) / 1000.0 }
            }
            accuracy[key] = correct.toDouble() / trials
            val rts = if (correctRts.isEmpty()) listOf(maxRt / 1000.0) else correctRts
            val mean = rts.average(); val variance = rts.sumOf { (it - mean) * (it - mean) } / rts.size
            val fit = AetherBiology.ezDiffusion(accuracy.getValue(key), if (variance > 0) variance else 1e-6, mean, trials)
            fits[key] = mapOf("v" to fit.v, "a" to fit.a, "ter" to fit.ter)
        }
        val drifts = coherences.map { fits.getValue(pyFloat(it)).getValue("v") }
        val accs = coherences.map { accuracy.getValue(pyFloat(it)) }
        val meets = drifts.zipWithNext().all { (a, b) -> b > a } && accs.zipWithNext().all { (a, b) -> b >= a }
        return Result("drift_diffusion", "Choices and RTs fit a drift-diffusion process", "Ratcliff & McKoon 2008; Wagenmakers et al. 2007",
            "drift rate and accuracy grow with evidence strength", "strictly increasing drift, non-decreasing accuracy",
            mapOf("accuracy" to accuracy, "fits" to fits), meets)
    }

    // ── language ──────────────────────────────────────────────────────────────────────────

    private fun sentence(key: String, words: List<Int>, wordSteps: Int): Map<String, Array<DoubleArray>> {
        reset()
        val stim = background(key, words.size * wordSteps, vision = false)
        words.forEachIndexed { i, w -> tokens(stim, i * wordSteps, (i + 1) * wordSteps, intArrayOf(AetherTuning.wordBandLow + w)) }
        return run(stim, setOf("temporal", "broca"))
    }

    private fun n400(scale: Double): Result {
        val pr = p("language", scale)
        val width = AetherTuning.wordBandWidth; val w = pr.int("word")
        val s = stream("n400")
        val effects = mapOf(true to ArrayList<Double>(), false to ArrayList())
        for (k in 0 until pr.int("sentences")) {
            val context = (0 until 3).map { s.below(k * 8L + it, width.toLong()).toInt() }
            val broca = sentence("n400/$k/ctx", context, w).getValue("broca")
            val evidence = DoubleArray(width) { j -> var sum = 0.0; for (t in 2 * w until broca.size) sum += broca[t][AetherTuning.wordBandLow + j]; sum }
            val expected = evidence.indices.maxByOrNull { evidence[it] }!!.let { e -> evidence.indices.first { evidence[it] == evidence[e] } }
            val surprising = evidence.indices.filter { it != expected }.minWithOrNull(compareBy<Int> { evidence[it] }.thenBy { it })!!
            for ((congruent, finalWord) in listOf(true to expected, false to surprising)) {
                val r = sentence("n400/$k/${if (congruent) "True" else "False"}", context + finalWord, w).getValue("temporal")
                effects.getValue(congruent) += meanAll(r, 3 * w, 4 * w) - meanAll(r, 2 * w, 3 * w)
            }
        }
        val effect = effects.getValue(false).average() - effects.getValue(true).average()
        val d = AetherBiology.cohensD(effects.getValue(false).toDoubleArray(), effects.getValue(true).toDoubleArray())
        return Result("n400", "N400: larger response to an unexpected word", "Kutas & Hillyard 1980",
            "incongruent > congruent temporal-lobe response", "effect > 0 (d > 0.2)", mapOf("n400_effect" to effect, "d" to d), effect > 0 && d > 0.2)
    }

    private fun p600(scale: Double): Result {
        val pr = p("language", scale)
        val s = stream("p600"); val w = pr.int("word")
        val lo = AetherTuning.wordBandLow; val hi = lo + AetherTuning.wordBandWidth
        val diffs = ArrayList<Double>()
        for (k in 0 until pr.int("sentences")) {
            val words = (0 until 4).map { s.below(k * 8L + it, AetherTuning.wordBandWidth.toLong()).toInt() }
            val normal = sentence("p600/$k/ok", words, w).getValue("broca")
            val swapped = sentence("p600/$k/ok", words.take(2) + listOf(words[3], words[2]), w).getValue("broca")
            diffs += meanBand(swapped, 2 * w, 4 * w, lo, hi) - meanBand(normal, 2 * w, 4 * w, lo, hi)
        }
        val effect = diffs.average()
        val sd = kotlin.math.sqrt(diffs.sumOf { (it - effect) * (it - effect) } / diffs.size)
        val d = effect / maxOf(sd, 1e-12)
        return Result("p600", "P600: a late repair signal after a syntactic violation", "Osterhout & Holcomb 1992",
            "violated > normal Broca word-band activity after the violation", "effect > 0 (d > 0.2)",
            mapOf("p600_effect" to effect, "d" to d), effect > 0 && d > 0.2)
    }

    private fun meanAll(r: Array<DoubleArray>, t0: Int, t1: Int): Double { var s = 0.0; var n = 0; for (t in t0 until t1) for (v in r[t]) { s += v; n++ }; return s / maxOf(1, n) }
    private fun meanBand(r: Array<DoubleArray>, t0: Int, t1: Int, lo: Int, hi: Int): Double { var s = 0.0; var n = 0; for (t in t0 until t1) for (j in lo until hi) { s += r[t][j]; n++ }; return s / maxOf(1, n) }

    // ── pharmacology ──────────────────────────────────────────────────────────────────────

    private fun discrimination(pr: Map<String, Any>, tag: String): Pair<Double, Double> {
        val r = wmScores(pr, 4, pr.int("trials"), tag)
        return (r.filter { it.first }.map { it.second }.average() - r.filter { !it.first }.map { it.second }.average()) to r.map { it.third }.average()
    }

    private fun pharmProtocol(scale: Double) = LinkedHashMap(p("wm", scale)).apply { put("trials", p("pharmacology", scale).getValue("trials")) }

    private fun scopolamine(scale: Double): Result {
        val pr = pharmProtocol(scale)
        val base = discrimination(pr, "scop-base").first
        val drug = drug(mapOf("M1" to (0.9f to 0f), "M2" to (0.9f to 0f))) { discrimination(pr, "scop-base").first }
        return Result("scopolamine", "Scopolamine (muscarinic block) impairs encoding", "Hasselmo 2006; Ghoneim & Mewaldt 1975",
            "old/new recognition falls", "drug < baseline", mapOf("discrimination_baseline" to base, "discrimination_scopolamine" to drug), drug < base)
    }

    private fun clonidine(scale: Double): Result {
        val pr = pharmProtocol(scale)
        val base = discrimination(pr, "clon").second
        val drug = drug(mapOf("alpha2A" to (0f to 0.8f))) { discrimination(pr, "clon").second }
        return Result("clonidine", "Clonidine (alpha-2A agonist) stabilises working memory", "Arnsten 2009",
            "delay-period activity persists more", "drug > baseline", mapOf("delay_persistence_baseline" to base, "delay_persistence_clonidine" to drug), drug > base)
    }

    private fun d2Blockade(scale: Double): Result {
        val pr = p("pharmacology", scale)
        fun flexibility(): Double {
            reset()
            val stim = background("d2", pr.int("chunks") * chunk, vision = false)
            val nm = brain.neuromod
            var last = nm.routerW.copyOf()
            val changes = ArrayList<Double>()
            run(stim, emptySet()) { start, _ ->
                brain.reportOutcome(if ((start / chunk) % 2 == 0) 1.3f else 0.7f)
                val w = nm.routerW.copyOf()
                changes += w.indices.sumOf { abs(w[it] - last[it]).toDouble() }
                last = w
            }
            return changes.average()
        }
        val base = flexibility()
        val drug = drug(mapOf("D2" to (0.9f to 0f))) { flexibility() }
        return Result("d2_blockade", "D2 blockade reduces flexible updating", "Durstewitz & Seamans 2008; van Holstein et al. 2011",
            "prefrontal routing updates less after outcomes", "drug < baseline", mapOf("routing_change_baseline" to base, "routing_change_d2_block" to drug), drug < base)
    }

    // ── lesions ───────────────────────────────────────────────────────────────────────────

    private fun hippocampalLesion(scale: Double): Result {
        val pr = p("lesions", scale)
        val turn = pr.int("turn")
        val s = stream("hip")
        fun session(k: Int): Pair<Double, Double> {
            val content = (0..1).map { j -> IntArray(20) { s.below(k * 64L + j * 32 + it, audioDim.toLong()).toInt() } }
            val firsts = ArrayList<DoubleArray>(); val seconds = ArrayList<DoubleArray>(); val broca = ArrayList<Double>()
            for (j in 0..1) {
                reset(episodic = true)
                val a1 = background("hip/$k/$j/1", turn, vision = false)
                tokens(a1, 0, turn, content[j])
                val r1 = run(a1, setOf("executive"), encode = true).getValue("executive")
                reset(episodic = false)
                val r2 = run(background("hip/$k/2", turn, vision = false), setOf("executive", "broca"))
                firsts += meanVec(r1, 0, r1.size)
                val ex = r2.getValue("executive"); seconds += meanVec(ex, 0, ex.size)
                broca += meanAll(r2.getValue("broca"), 0, turn)
            }
            return (AetherBiology.cosine(seconds[0], firsts[0]) - AetherBiology.cosine(seconds[0], firsts[1])) to broca.average()
        }
        val trials = pr.int("trials")
        val intact = (0 until trials).map { session(it) }
        val lesioned = lesion("hippocampus") { (0 until trials).map { session(it) } }
        val bi = intact.map { it.first }.average(); val bl = lesioned.map { it.first }.average()
        val fluency = lesioned.map { it.second }.average() / maxOf(intact.map { it.second }.average(), 1e-12)
        return Result("hippocampal_lesion", "Hippocampal lesion: fluent but incoherent across turns", "Duff & Brown-Schmidt 2012",
            "cross-turn binding lost, output preserved", "binding falls; fluency 0.7-1.3",
            mapOf("binding_intact" to bi, "binding_lesioned" to bl, "fluency_ratio" to fluency), bl < bi && fluency in 0.7..1.3)
    }

    private fun articJerk(k: Int): Double {
        reset()
        val stim = background("cb/$k", 64, vision = false)
        val s = stream("cb/$k")
        for (t in 0 until 64 step 8) tokens(stim, t, t + 8, intArrayOf(AetherTuning.wordBandLow + s.below(t.toLong(), AetherTuning.wordBandWidth.toLong()).toInt()))
        val r = run(stim, setOf("broca")).getValue("broca")
        val low = AetherTuning.articBandLow; val units = AetherTuning.articMotorUnits; val mels = AetherTuning.speechNMels
        val traj = Array(r.size) { t -> DoubleArray(mels) { m -> var sum = 0.0; for (u in 0 until units) sum += r[t][low + m * units + u]; sum } }
        var acc = 0.0; var n = 0
        for (t in 1 until traj.size - 1) for (m in 0 until mels) { val d = traj[t + 1][m] - 2 * traj[t][m] + traj[t - 1][m]; acc += d * d; n++ }
        return acc / maxOf(1, n)
    }

    private fun cerebellarLesion(scale: Double): Result {
        val trials = p("lesions", scale).int("trials")
        val intact = (0 until trials).map { articJerk(it) }.average()
        val lesioned = lesion("cerebellum") { (0 until trials).map { articJerk(it) }.average() }
        val ratio = lesioned / maxOf(intact, 1e-12)
        return Result("cerebellar_lesion", "Cerebellar lesion: ataxic, poorly timed articulation", "Holmes 1939; Ackermann et al. 2007",
            "articulatory trajectories become jerky", "jerk ratio > 1.1", mapOf("jerk_intact" to intact, "jerk_lesioned" to lesioned, "ratio" to ratio), ratio > 1.1)
    }

    private fun selection(k: Int): Pair<Double, Double> {
        reset()
        val r = run(background("bg/$k", 64), setOf("broca")).getValue("broca")
        val lo = AetherTuning.wordBandLow; val hi = lo + AetherTuning.wordBandWidth
        val active = r.map { row -> (lo until hi).count { row[it] > 0.5 } }
        val any = active.count { it > 0 }
        return active.count { it in 1..2 }.toDouble() / maxOf(1, any) to any.toDouble() / active.size
    }

    private fun basalGangliaLesion(scale: Double): Result {
        val trials = p("lesions", scale).int("trials")
        val intact = (0 until trials).map { selection(it) }
        val lesioned = lesion("basal_ganglia") { (0 until trials).map { selection(it) } }
        val ci = intact.map { it.first }.average(); val cl = lesioned.map { it.first }.average()
        return Result("basal_ganglia_lesion", "Basal-ganglia lesion: action selection fails", "Mink 1996; Redgrave et al. 1999",
            "fewer clean one-or-two-word selections", "lesioned < intact",
            mapOf("clean_selection_intact" to ci, "clean_selection_lesioned" to cl,
                "active_steps_intact" to intact.map { it.second }.average(), "active_steps_lesioned" to lesioned.map { it.second }.average()), cl < ci)
    }

    // ── the whole suite ───────────────────────────────────────────────────────────────────

    fun runAll(scale: Double = 1.0, only: Set<String>? = null, log: (String) -> Unit = {}): List<Result> = quiet {
        val results = ArrayList<Result>()
        fun need(id: String) = only == null || id in only
        val recIds = listOf("rate_distribution", "isi_cv", "power_spectrum", "theta_gamma_pac", "pairwise_correlation", "ei_balance")
        val rec = if (recIds.any { need(it) }) recording(scale) else emptyMap()
        var sides: Sides? = null
        fun sideLocalizer() = sides ?: localizeSides((protocol.getValue("posner").getValue("localizer") as Number).toInt()).also { sides = it }
        val jobs: List<Pair<String, () -> Result>> = listOf(
            "rate_distribution" to { rateDistribution(rec) }, "isi_cv" to { isiIrregularity(rec) },
            "fano_quench" to { fanoOnset(scale) }, "power_spectrum" to { powerSpectrum(rec) },
            "theta_gamma_pac" to { thetaGammaPac(rec) }, "pairwise_correlation" to { pairwise(rec) }, "ei_balance" to { eiBalance(rec) },
            "posner_cueing" to { posner(scale, sideLocalizer()) }, "attentional_blink" to { attentionalBlink(scale) },
            "wm_capacity" to { wmCapacity(scale) }, "serial_position" to { serialPosition(scale) }, "stroop" to { stroop(scale) },
            "drift_diffusion" to { driftDiffusion(scale, sideLocalizer()) }, "n400" to { n400(scale) }, "p600" to { p600(scale) },
            "scopolamine" to { scopolamine(scale) }, "clonidine" to { clonidine(scale) }, "d2_blockade" to { d2Blockade(scale) },
            "hippocampal_lesion" to { hippocampalLesion(scale) }, "cerebellar_lesion" to { cerebellarLesion(scale) },
            "basal_ganglia_lesion" to { basalGangliaLesion(scale) })
        for ((id, job) in jobs) if (need(id)) {
            val r = job()
            log("[${if (r.meets) "MEETS" else "MISSES"}] ${r.title} -- ${r.measured}")
            results += r
        }
        results
    }

    companion object {
        const val SIDE = 128
        const val MIN_RECORDING = 512
        const val PIXELS = SIDE * SIDE
        const val VISION = PIXELS * 3
        val SIDES = arrayOf(32 to 64, 96 to 64)
        val GRID = listOf(32, 64, 96).flatMap { y -> listOf(32, 64, 96).map { x -> x to y } }
        const val LATENCY_WINDOW = 120
        const val LATENCY_MAX = 100
        val DEFAULT_REGIONS = setOf("visual", "temporal", "parietal", "parietal_input", "hippocampus", "executive", "broca", "cerebellum")

        val PROTOCOL: Map<String, Map<String, Any>> = mapOf(
            "recording" to mapOf("steps" to 2048),
            "fano" to mapOf("trials" to 16, "pre" to 100, "post" to 100),
            "posner" to mapOf("trials" to 16, "lead" to 20, "cue" to 10, "isi" to 10, "max_rt" to 60, "localizer" to 4),
            "blink" to mapOf("trials" to 8, "lags" to listOf(1, 2, 3, 5, 7), "items" to 12, "soa" to 10, "t1" to 3, "localizer" to 4),
            "wm" to mapOf("set_sizes" to listOf(1, 2, 4, 6, 8), "trials" to 6, "item" to 15, "gap" to 5, "delay" to 40, "probe" to 15),
            "serial" to mapOf("trials" to 4, "length" to 7, "delay" to 20),
            "stroop" to mapOf("trials" to 12, "max_rt" to 80, "localizer" to 3),
            "ddm" to mapOf("coherences" to listOf(0.1, 0.25, 0.5), "trials" to 16, "max_rt" to 150),
            "language" to mapOf("sentences" to 8, "word" to 10),
            "pharmacology" to mapOf("trials" to 6, "chunks" to 12),
            "lesions" to mapOf("trials" to 6, "turn" to 40))

        fun disc(cx: Int, cy: Int, r: Int): IntArray = (0 until PIXELS).filter { val x = it % SIDE; val y = it / SIDE; (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r }.toIntArray()
        fun square(cx: Int, cy: Int, half: Int): IntArray = (0 until PIXELS).filter { abs(it % SIDE - cx) <= half && abs(it / SIDE - cy) <= half }.toIntArray()

        /** A number as Python's str() spells it, so stream names built from it match. */
        fun pyFloat(x: Double): String = if (x == Math.floor(x)) "${x.toLong()}.0" else x.toString()

        private fun List<Double>.averageOrNaN() = if (isEmpty()) Double.NaN else average()
    }
}
