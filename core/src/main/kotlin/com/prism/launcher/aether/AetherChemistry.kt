package com.prism.launcher.aether

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Phase 10: neuromodulation as nuclei, and the rest of the chemistry -- AetherCortex's `core/chemistry.py`, held to
 * the same numbers by `tests/fixtures/phase10_parity.json` (AetherPhase10Test).
 *
 * The levels the attention system reads ([AetherNeuromodulation]) are made by neurons: the locus coeruleus (NE),
 * the VTA's dopamine channels (each with its own optimism, so their reversal points are expectiles of the outcomes;
 * Dabney et al. 2020) with the lateral habenula and RMTg pausing them, the dorsal raphe (5-HT), the basal forebrain
 * (ACh), the tuberomammillary nucleus (histamine), orexin cells and the sleep-active VLPO in the wake-sleep flip-flop,
 * and the PVN's CRF cells. Each releases transmitter -- a level that is release x clearance time, so a transporter
 * blocker raises it. The slow chemistry runs in model seconds ([elapse]): adenosine as sleep pressure, the HPA axis
 * (CRF -> ACTH -> cortisol, with glucocorticoid feedback), the peptides (opioid liking apart from dopamine wanting,
 * oxytocin, vasopressin) and every receptor's desensitisation and regulation. [Endocannabinoids] suppress release onto
 * an active cell (DSI more than DSE).
 *
 * Single-sample, as the brain is in this port.
 */
class AetherChemistry(val name: String = "chem", seed: Long = AetherTuning.nucSeed.toLong(), val sleepSystem: Boolean = false, body: Boolean = false) {
    private val t get() = AetherTuning

    /** {receptor or transporter: (block, agonist)}: the attention system's drugs (shared map). */
    var drugs: MutableMap<String, Pair<Float, Float>> = LinkedHashMap()
    /** Nuclei silenced ("orx", "lc", ...). */
    val lesions = HashSet<String>()
    /** Whether the striatal value predictors learn from their channels' dopamine. */
    var learning = true
    val receptors = Receptors()

    val pops: Map<String, AetherPopulations.Pop> = NUCLEI.associate { (p, cell) -> p to AetherPopulations.Pop(cell, t.nucCells) }
    private val m = t.vtaChannels * t.vtaPer
    val vta: Map<String, AetherPopulations.Pop> = VTA.associate { (p, cell) -> p to AetherPopulations.Pop(cell, m) }
    val jitter: Map<String, FloatArray>
    val tau: FloatArray
    val channel = IntArray(m) { it / t.vtaPer }
    val gPlus: FloatArray
    val gMinus: FloatArray
    /** Each channel's value predictor (1 = the trainer's "as expected"). Persisted. */
    val values = FloatArray(t.vtaChannels) { 1f }

    /** The transmitters' levels, in [LEVEL_ORDER] (ne, ser, ach, ha, orx, gaba, crf_fast, da). */
    val level = FloatArray(LEVEL_ORDER.size) { REST_LEVEL[it] }
    var neTonic = t.neTonicBase; private set
    var daTonic = 0.5f; private set
    var serTonic = t.seroBase; private set
    var nePhasic = 0f; private set
    var serPhasic = 0f; private set

    var adenosine = 0.2f
    var crf = 0f
    var acth = 0f
    var cortisol = 0f
    /** The adrenal cortex's output per unit ACTH: chronic ACTH is trophic (Ulrich-Lai et al. 2006). */
    var adrenal = 1f
    var opioid = t.opiBase
    var oxytocin = 0f
    var vasopressin = 0f
    var awake = 1f

    /** The last pass's rate per nucleus (Hz), [NUCLEI] then [VTA]. */
    val rate = FloatArray(NUCLEI.size + VTA.size)

    // ── Phase 11: the sleep system ([AetherSleep]) ─────────────────────────────────────────────────────
    /** The REM switch's cells (REM-on, REM-off), when the body has a sleep system. */
    val remPops: Map<String, AetherPopulations.Pop> =
        if (sleepSystem) REM_NUCLEI.associate { (p, cell) -> p to AetherPopulations.Pop(cell, t.nucCells) } else emptyMap()
    val remJitter: Map<String, FloatArray>
    /** REM-on and REM-off levels (their GABA/glutamate, per unit of their reference rate). */
    val remLevel = floatArrayOf(0f, 1f)
    val remRate = FloatArray(2)
    val clock: AetherSleep.Circadian? = if (sleepSystem) AetherSleep.Circadian() else null
    var remPressure = AetherTuning.remPStart
    var stage = AetherSleep.WAKE
    var nremMin = 0.0
    var lightMin = 0.0
    /** The light the eyes get (lux); null: daylight or room light awake by the time of day, darkness asleep. */
    var lux: Double? = null
    // ── Phase 12: a body ([AetherBody]; it needs the clock), the HPA axis's circadian drive and awakening response ──
    val bodySystem: Boolean = body && sleepSystem
    val body: AetherBody? = if (bodySystem) AetherBody(name, seed + 12) else null
    /** The cortisol awakening response still running (1 just after waking). */
    var car = 0.0
    private var wasAwake = true

    /** The last [cycle]'s stages, and the levels at each step. */
    var hypnogram: List<Int> = emptyList(); private set
    var stageTrace: List<Pair<Int, AetherSleep.Levels>> = emptyList(); private set

    init {
        val stream = DevStream(seed, "chemistry/$name")
        val j = LinkedHashMap<String, FloatArray>()
        for ((k, pair) in (NUCLEI + VTA).withIndex()) {
            val size = if (VTA.any { it.first == pair.first }) m else t.nucCells
            val u = AetherPopulations.uniform(stream, k * 4096L, size)
            j[pair.first] = FloatArray(size) { (u[it] - 0.5f) * 2f * t.nucJitterPa }
        }
        jitter = j
        val rj = LinkedHashMap<String, FloatArray>()
        if (sleepSystem) {
            val rs = DevStream(seed, "chemistry/$name/rem")
            for ((k, pair) in REM_NUCLEI.withIndex()) {
                val u = AetherPopulations.uniform(rs, k * 4096L, t.nucCells)
                rj[pair.first] = FloatArray(t.nucCells) { (u[it] - 0.5f) * 2f * t.nucJitterPa }
            }
        }
        remJitter = rj
        val lo = AetherWiring.decimal(t.vtaTauMin); val hi = AetherWiring.decimal(t.vtaTauMax)
        val n = t.vtaChannels
        tau = FloatArray(n) { if (n == 1) lo.toFloat() else if (it == n - 1) hi.toFloat() else (lo + it * ((hi - lo) / (n - 1))).toFloat() }
        gPlus = FloatArray(m) { 2f * tau[channel[it]] }
        gMinus = FloatArray(m) { 2f * (1f - tau[channel[it]]) }
    }

    fun levelOf(key: String): Float = level[LEVEL_ORDER.indexOf(key)]
    fun rateOf(nucleus: String): Float {
        val r = REM_NUCLEI.indexOfFirst { it.first == nucleus }
        if (r >= 0) return remRate[r]
        return rate[(NUCLEI + VTA).indexOfFirst { it.first == nucleus }]
    }

    fun reset() { for (p in pops.values) p.reset(); for (p in vta.values) p.reset(); for (p in remPops.values) p.reset() }

    // ── receptors and drugs ────────────────────────────────────────────────────────────────────────

    /** Occupancy under the drugs, times the receptor's sensitivity; the drug-bound occupancy regulates it. */
    fun bound(receptor: String, occ: Float, observe: Boolean = true): Float {
        var o = occ
        drugs[receptor]?.let { (block, agonist) -> o *= (1f - block); o += agonist * (1f - o) }
        if (observe) receptors.observe(receptor, o)
        return o * receptors.sensitivity(receptor)
    }

    /** (per-step decay, release gain): a level is release x clearance time, so a transporter blocker raises it. */
    private fun clearance(key: String): Pair<Float, Float> {
        val tau = clearanceMs(key)
        var slow = 1.0
        TRANSPORTER[key]?.let { tr -> drugs[tr]?.let { slow = 1.0 / (1.0 - 0.9 * it.first.toDouble()) } }
        val d = exp(-AetherCells.dtMs() / (tau * slow))
        return d.toFloat() to ((1.0 - d) * slow).toFloat()
    }

    private fun clearanceMs(key: String): Double = AetherWiring.decimal(when (key) {
        "ne" -> t.neUptakeMs; "ser" -> t.sertUptakeMs; "ach" -> t.achUptakeMs; "ha" -> t.haUptakeMs; "orx" -> t.orxUptakeMs
        "gaba", "crf_fast" -> t.nucGabaMs; else -> t.daUptakeMs
    })

    private fun refHz(nucleus: String): Float = when (nucleus) {
        "lc" -> t.lcRefHz; "drn" -> t.drnRefHz; "bf" -> t.bfRefHz; "tmn" -> t.tmnRefHz; "orx" -> t.orxRefHz
        "vlpo" -> t.vlpoRefHz; "pvn" -> t.pvnRefHz; else -> t.daRefHz
    }

    // ── the nuclei, one pass ──────────────────────────────────────────────────────────────────────

    /** The nuclei for [steps] membrane steps (see `Chemistry.run`). Returns the mean level per transmitter. */
    fun run(steps: Int, utilityGap: Float = 0f, phasic: Float = 0f, achDrive: Float = 0f, rewardRate: Float = 0f,
            cue: Float = 0f, arousal: Float = 0f, stress: Float = 0f, sleep: Float = 0f, clockDrive: Float? = null): FloatArray {
        val occ = AetherNeuromodulation.Companion::occupancy
        val a1 = bound("A1", occ(adenosine, t.kdAdoA1))
        val a2a = bound("A2A", occ(adenosine, t.kdAdoA2A))
        val gr = bound("GR", occ(cortisol, t.kdGr))
        val drug = Array(AUTO.size) { drugs[AUTO[it]] ?: (0f to 0f) }
        val sens = FloatArray(AUTO.size) { receptors.sensitivity(AUTO[it]) }
        val clear = LEVEL_ORDER.map { clearance(it) }
        val dec = FloatArray(clear.size) { clear[it].first }
        val gain = FloatArray(clear.size) { clear[it].second }
        val alive = FloatArray(NUCLEI.size) { if (NUCLEI[it].first in lesions) 0f else 1f }
        // Phase 12: the pineal's melatonin adds to the VLPO's sleep drive (MT1 receptors).
        val sleepDrive = body?.let { (sleep + AetherWiring.decimal(t.melVlpoPa) / AetherWiring.decimal(t.vlpoSleepPa) * it.melatonin).toFloat() } ?: sleep
        // The SCN's morning drive through the DMH onto orexin (`DMH_MORNING`; Chou et al. 2003).
        val arousalIn = if (bodySystem) (arousal + AetherWiring.decimal(t.dmhMorning) * max(clock!!.xc, 0.0)).toFloat() else arousal
        val d = floatArrayOf(t.lcUtilityPa * utilityGap, t.lcPhasicPa * phasic, t.bfDrivePa * achDrive, t.drnRewardPa * rewardRate,
            t.vtaCuePa * cue, t.orxArousalPa * arousalIn, t.pvnStressPa * stress - t.pvnGrPa * gr, t.vlpoA2APa * a2a + t.vlpoSleepPa * sleepDrive,
            a1, crf)
        val onsetSteps = Math.round(AetherWiring.decimal(t.nucPhasicMs.toFloat()) / AetherCells.dtMs()).toInt()
        val hz = (1000.0 / AetherCells.dtMs()).toFloat()
        val counts = FloatArray(NUCLEI.size + 1)
        // Phase 11: the clock's drive, REM pressure, adenosine at A2A; the REM switch's cells.
        val clk = if (sleepSystem) (clockDrive ?: clock!!.drive().toFloat()) else 0f
        val remAlive = FloatArray(REM_NUCLEI.size) { if (REM_NUCLEI[it].first in lesions) 0f else 1f }
        val remCounts = FloatArray(REM_NUCLEI.size)
        val dRem = AetherPopulations.decay(t.remGabaMs)
        val sums = FloatArray(level.size)
        var peakNe = 0f
        val occSum = FloatArray(AUTO.size)
        val dE = AetherPopulations.decay(t.nucTauExcMs); val dI = AetherPopulations.decay(t.nucTauInhMs)
        val current = FloatArray(NUCLEI.size)
        val newLv = FloatArray(level.size)
        val spikesMean = FloatArray(NUCLEI.size + 1)
        fun boundAt(i: Int, o: Float): Float { val x = o * (1f - drug[i].first); return sens[i] * (x + drug[i].second * (1f - x)) }
        for (step in 0 until steps) {
            val onset = if (step < onsetSteps) 1f else 0f
            val ne = level[0]; val ser = level[1]; val ha = level[3]; val orx = level[4]
            // Phase 11: with a sleep system the VLPO's GABA-A inhibition of the wake nuclei saturates.
            val gaba = if (sleepSystem) level[5] * (1f + t.kdVlpoGaba) / (level[5] + t.kdVlpoGaba) else level[5]
            val a2 = boundAt(0, occ(ne, t.kdA2Auto))
            val a2Pre = boundAt(0, occ(ne, t.kdA2Pre))
            val ht = boundAt(1, occ(ser, t.kd5Ht1AAuto))
            val ox = boundAt(2, occ(orx, t.kdOx))
            val h1 = boundAt(3, occ(ha, t.kdH1))
            val wake = (ne + ha + orx) / 3f
            current[0] = t.lcBiasPa + d[0] + onset * d[1] * (1f - t.lcA2Pre * a2Pre) + t.lcOrxPa * ox + t.lcCrfPa * d[9] -
                t.lcA2Pa * a2 - t.lcVlpoPa * gaba
            current[1] = t.drnBiasPa + d[3] + t.drnOrxPa * ox - t.drn1APa * ht - t.drnVlpoPa * gaba
            current[2] = t.bfBiasPa + d[2] + t.bfOrxPa * ox - t.bfA1Pa * d[8] - t.bfVlpoPa * gaba
            current[3] = t.tmnBiasPa + t.tmnOrxPa * ox - t.tmnVlpoPa * gaba
            current[4] = t.orxBiasPa + d[5] - t.orxA1Pa * d[8] - t.orxVlpoPa * gaba
            current[5] = t.vlpoBiasPa + d[7] - (t.vlpoWakePa * 0.5f) * (wake + h1)
            current[6] = t.pvnBiasPa + d[6]
            var remOnI = 0f; var remOffI = 0f
            if (sleepSystem) {
                // The clock (through the DMH) excites orexin and inhibits the VLPO in the subjective day; REM-on cells
                // silence the monoaminergic and histamine cells and recruit the basal forebrain's.
                val remOn = remLevel[0]; val remOff = remLevel[1]
                current[0] -= t.lcRemPa * remOn
                current[1] -= t.drnRemPa * remOn
                current[2] += t.bfRemPa * remOn
                current[3] -= t.tmnRemPa * remOn
                current[4] += t.orxScnPa * clk
                current[5] -= t.vlpoScnPa * clk
                val mono = 0.5f * (ne + ser)
                remOnI = t.remonBiasPa + t.remonPPa * remPressure - t.remonClockPa * clk - t.remonMonoPa * mono -
                    t.remonOffPa * remOff - t.remonA1Pa * d[8]
                remOffI = t.remoffBiasPa + t.remoffOrxPa * ox + t.remoffAdoPa * a2a - t.remoffVlpoPa * gaba - t.remoffOnPa * remOn
            }
            for ((i, pair) in NUCLEI.withIndex()) {
                val pop = pops.getValue(pair.first); val jit = jitter.getValue(pair.first); val c = current[i]; val a = alive[i]
                pop.step(null, null, { k -> (c + jit[k]) * a }, dE, dI)
                spikesMean[i] = pop.mean()
            }
            val da = vta.getValue("da"); val jd = jitter.getValue("da")
            da.step(null, null, { k -> t.daBiasPa + onset * d[4] * gPlus[k] + jd[k] }, dE, dI)
            spikesMean[NUCLEI.size] = da.mean()
            for (i in level.indices) {
                val src = SOURCE[i]
                newLv[i] = level[i] * dec[i] + gain[i] * spikesMean[src] * hz / refHz(SOURCE_NAME[i])
            }
            if (sleepSystem) {
                val on = remPops.getValue("remon"); val jOn = remJitter.getValue("remon")
                val off = remPops.getValue("remoff"); val jOff = remJitter.getValue("remoff")
                val cOn = remOnI; val cOff = remOffI
                on.step(null, null, { k -> (cOn + jOn[k]) * remAlive[0] }, dE, dI)
                off.step(null, null, { k -> (cOff + jOff[k]) * remAlive[1] }, dE, dI)
                val mOn = on.mean(); val mOff = off.mean()
                remCounts[0] += mOn; remCounts[1] += mOff
                remLevel[0] = remLevel[0] * dRem + (1f - dRem) * mOn * hz / t.remRefHz
                remLevel[1] = remLevel[1] * dRem + (1f - dRem) * mOff * hz / t.remRefHz
            }
            newLv.copyInto(level)
            for (i in counts.indices) counts[i] += spikesMean[i]
            for (i in sums.indices) sums[i] += level[i]
            peakNe += onset * level[0]
            occSum[0] += a2; occSum[1] += ht; occSum[2] += ox; occSum[3] += h1
        }
        for (i in AUTO.indices) receptors.observe(AUTO[i], occSum[i] / steps)
        val seconds = steps * AetherCells.dtMs() / 1000.0
        val mean = FloatArray(sums.size) { sums[it] / steps }
        neTonic += (1.0 - exp(-seconds / AetherWiring.decimal(t.neTonicTauS))).toFloat() * (mean[0] - neTonic)
        daTonic += (1.0 - exp(-seconds / AetherWiring.decimal(t.daTonicTauS))).toFloat() * (mean[7] - daTonic)
        serTonic += (1.0 - exp(-seconds / AetherWiring.decimal(t.seroTonicTauS))).toFloat() * (mean[1] - serTonic)
        val onsetN = max(1, min(steps, onsetSteps))
        nePhasic = (t.nePhasicScale * (peakNe / onsetN - neTonic)).coerceIn(0f, 1f)
        for (i in counts.indices) rate[i] = counts[i] * hz / steps
        for (i in remCounts.indices) remRate[i] = remCounts[i] * hz / steps
        return mean
    }

    // ── the VTA at an outcome ─────────────────────────────────────────────────────────────────────

    class Outcome(val delta: FloatArray, val rpe: Float, val serPhasic: Float)

    /** An outcome ([reward]: 1 = as expected) and how [aversive] it was: the VTA's channels, the habenula and RMTg,
     * and the raphe over a baseline and a response window. The value predictors learn from their own channels. */
    fun outcome(reward: Float, aversive: Float = 0f): Outcome {
        val occ = AetherNeuromodulation.Companion::occupancy
        val base = Math.round(AetherWiring.decimal(t.vtaBaseMs.toFloat()) / AetherCells.dtMs()).toInt()
        val resp = Math.round(AetherWiring.decimal(t.vtaResponseMs.toFloat()) / AetherCells.dtMs()).toInt()
        val plus = FloatArray(m) { t.vtaWPa * gPlus[it] * max(reward - values[channel[it]], 0f) }
        val minus = FloatArray(m) { t.vtaWPa * gMinus[it] * max(values[channel[it]] - reward, 0f) + t.lhbAversivePa * aversive }
        val da = vta.getValue("da"); val lhb = vta.getValue("lhb"); val rmtg = vta.getValue("rmtg"); val drn = pops.getValue("drn")
        val jd = jitter.getValue("da"); val jl = jitter.getValue("lhb"); val jr = jitter.getValue("rmtg"); val jn = jitter.getValue("drn")
        val (decSer, slowSer) = clearance("ser")
        val sensHt = receptors.sensitivity("5HT1A_auto")
        val drugHt = drugs["5HT1A_auto"] ?: (0f to 0f)
        var ser = level[1]
        val prevLhb = FloatArray(m); val prevRmtg = FloatArray(m)
        val cBase = FloatArray(m); val cResp = FloatArray(m)
        var serResp = 0f
        val dE = AetherPopulations.decay(t.nucTauExcMs); val dI = AetherPopulations.decay(t.nucTauInhMs)
        val hz = (1000.0 / AetherCells.dtMs()).toFloat()
        val inhDa = FloatArray(m); val excRmtg = FloatArray(m); val excDrn = FloatArray(drn.n)
        for (step in 0 until base + resp) {
            val on = if (step >= base) 1f else 0f
            for (k in 0 until m) { inhDa[k] = t.rmtgDa * prevRmtg[k]; excRmtg[k] = t.lhbRmtg * prevLhb[k] }
            da.step(null, inhDa, { k -> t.daBiasPa + jd[k] + on * plus[k] }, dE, dI)
            lhb.step(null, null, { k -> t.lhbBiasPa + jl[k] + on * minus[k] }, dE, dI)
            rmtg.step(excRmtg, null, { k -> t.rmtgBiasPa + jr[k] }, dE, dI)
            var lhbMean = 0f; for (x in prevLhb) lhbMean += x; lhbMean /= m
            var o = occ(ser, t.kd5Ht1AAuto) * (1f - drugHt.first)
            o = o + drugHt.second * (1f - o)
            val ht = sensHt * o
            excDrn.fill(t.drnLhb * lhbMean)
            drn.step(excDrn, null, { k -> t.drnBiasPa + jn[k] - t.drn1APa * ht }, dE, dI)
            ser = ser * decSer + slowSer * drn.mean() * hz / t.drnRefHz
            lhb.spikes.copyInto(prevLhb); rmtg.spikes.copyInto(prevRmtg)
            for (k in 0 until m) { cBase[k] += (1f - on) * da.spikes[k]; cResp[k] += on * da.spikes[k] }
            serResp += on * ser
        }
        level[1] = ser
        val n = t.vtaChannels
        val delta = FloatArray(n)
        for (c in 0 until n) {
            var b = 0f; var r = 0f
            for (k in 0 until t.vtaPer) { b += cBase[c * t.vtaPer + k]; r += cResp[c * t.vtaPer + k] }
            val rateBase = b / t.vtaPer * hz / base
            val rateResp = r / t.vtaPer * hz / resp
            val change = rateResp - rateBase
            // Bursts through low-affinity D1, pauses through high-affinity D2 (Dreyer et al. 2010).
            delta[c] = if (change > 0f) change / t.vtaRpeHz else change / t.vtaDipHz
        }
        if (learning) for (c in 0 until n) values[c] += t.vtaValueRate * delta[c]
        var rpe = 0f; for (x in delta) rpe += x; rpe /= n
        serPhasic = (t.seroPhasicScale * (serResp / resp - serTonic)).coerceIn(0f, 1f)
        val consumed = max(reward, 0f).toDouble()
        opioid += (AetherWiring.decimal(t.opiRelease) * consumed).toFloat() * (1f - opioid)
        return Outcome(delta, rpe, serPhasic)
    }

    // ── peptides and their effects ──────────────────────────────────────────────────────────────────

    fun social(contact: Float, threat: Float = 0f) {
        oxytocin += (AetherWiring.decimal(t.oxtRelease) * contact).toFloat() * (1f - oxytocin)
        vasopressin += (AetherWiring.decimal(t.avpRelease) * contact * threat).toFloat() * (1f - vasopressin)
    }

    fun fearScale(): Float {
        val occ = AetherNeuromodulation.Companion::occupancy
        val otr = bound("OTR", occ(oxytocin, t.kdOtr))
        val v1a = bound("V1a", occ(vasopressin, t.kdV1A))
        return (1f - t.oxtFear * otr) * (1f + t.avpFear * v1a)
    }

    fun socialGain(): Float = 1f + t.oxtSocial * bound("OTR", AetherNeuromodulation.occupancy(oxytocin, t.kdOtr))

    fun prefrontalNe(ne: Float): Float =
        (ne * (1f + t.hpaUptake2 * bound("GR", AetherNeuromodulation.occupancy(cortisol, t.kdGr)))).coerceIn(0f, 1f)

    /** Prefrontal networks' strength (`prefrontal_strength`): NE's alpha-2A against its alpha-1 excess (Arnsten 2009),
     * and adenosine's A1 depression of their transmission (Phase 11: what sleep deprivation costs). */
    fun prefrontalStrength(ne: Float = level[0]): Float {
        val occ = AetherNeuromodulation.Companion::occupancy
        val n = prefrontalNe(ne)
        var strength = 1f + t.neA2AWm * bound("alpha2A", occ(n, t.kdA2A), observe = false) -
            t.neA1Wm * bound("alpha1", occ(n, t.kdA1), observe = false) -
            t.adoPfc * bound("A1", occ(adenosine, t.kdAdoA1), observe = false)
        if (bodySystem) strength += corticosteroid(t.mrPfc, t.grPfc)
        return strength
    }

    /**
     * Phase 12: cortisol's two receptors on a target (`corticosteroid`; de Kloet, Joels & Holsboer 2005): high-affinity
     * mineralocorticoid receptors, mostly occupied at basal cortisol, support it; low-affinity glucocorticoid receptors,
     * occupied as cortisol rises with stress, impair it -- the inverted U (Lupien et al. 2007).
     */
    /** Phase 12 (`working_memory_strength`): prefrontal strength with the basal forebrain's acetylcholine at M1, which
     * delay-period firing needs (Galvin et al. 2020) -- so it carries the day's alertness as well as its stress. */
    fun workingMemoryStrength(): Float {
        val m1 = bound("M1", AetherNeuromodulation.occupancy(level[2], t.kdM1), observe = false)
        val rest = AetherNeuromodulation.occupancy(REST_LEVEL[2], t.kdM1)
        return prefrontalStrength() * (1f + t.wmAch * (m1 - rest))
    }

    fun corticosteroid(mrGain: Float, grGain: Float): Float {
        val mr = AetherNeuromodulation.occupancy(cortisol, t.kdMr)
        val gr = bound("GR", AetherNeuromodulation.occupancy(cortisol, t.kdGr), observe = false)
        return mrGain * mr - grGain * gr
    }

    fun plasticityScale(): Float {
        var scale = 1f - t.adoPlasticity * bound("A1", AetherNeuromodulation.occupancy(adenosine, t.kdAdoA1))
        // Corticosteroids on hippocampal plasticity: MR enables it, GR at high cortisol suppresses it (Joels 2006).
        if (bodySystem) scale *= 1f + corticosteroid(t.mrHpc, t.grHpc)
        return scale
    }

    fun liking(reward: Float): Float {
        val mu = bound("mu", AetherNeuromodulation.occupancy(opioid, t.kdMu))
        val rest = AetherNeuromodulation.occupancy(t.opiBase, t.kdMu)
        return reward * (1f + t.opiLiking * (mu - rest))
    }

    fun wanting(phasic: Float = 0f): Float {
        val occ = AetherNeuromodulation.Companion::occupancy
        val da = daTonic + phasic
        val o = 0.5f * (bound("D1", occ(da, t.kdD1)) + bound("D2", occ(da, t.kdD2)))
        val rest = 0.5f * (occ(0.5f, t.kdD1) + occ(0.5f, t.kdD2))
        return max(1f + t.wantDaGain * (o - rest), 0f)
    }

    fun histamine(): Float = bound("H1", AetherNeuromodulation.occupancy(level[3], t.kdH1), observe = false)

    /** H1 occupancy away from its awake resting level: none at rest, negative in sleep (relay cells toward bursting). */
    fun histamineDrive(): Float = histamine() - AetherNeuromodulation.occupancy(REST_LEVEL[3], t.kdH1)

    // ── slow chemistry ──────────────────────────────────────────────────────────────────────────────

    /** (the wake side, the sleep side) of the flip-flop from the last pass's rates. */
    fun wakeActivity(): Pair<Double, Double> {
        val wake = (rateOf("lc").toDouble() / AetherWiring.decimal(t.lcRefHz) + rateOf("tmn").toDouble() / AetherWiring.decimal(t.tmnRefHz) +
            rateOf("orx").toDouble() / AetherWiring.decimal(t.orxRefHz)) / 3.0
        return wake to rateOf("vlpo").toDouble() / AetherWiring.decimal(t.vlpoRefHz)
    }

    /** [seconds] of model time at the last pass's rates: adenosine, the HPA axis, the peptides and the receptors. */
    fun elapse(seconds: Double, activity: Double = 1.0) {
        val s = seconds
        if (s <= 0.0) return
        val dec = AetherWiring::decimal
        var a = adenosine.toDouble()
        if (awake > 0.5f) {
            val rise = (1.0 - exp(-s / (dec(t.adoRiseH) * 3600.0))) * max(0.0, 1.0 + dec(t.adoActivity) * (activity - 1.0))
            a += (1.0 - a) * rise
        } else {
            a *= exp(-s / (dec(t.adoDecayH) * 3600.0))
        }
        adenosine = min(max(a, 0.0), 1.0).toFloat()
        fun k(tau: Float) = 1.0 - exp(-s / dec(tau))
        var c = crf.toDouble()
        var crfTarget = rateOf("pvn").toDouble() / dec(t.pvnRefHz)
        val clkNow = clock
        if (bodySystem && clkNow != null) {
            // The SCN's morning drive on the PVN (the oscillator's quadrature) and the cortisol awakening response.
            val awakeNow = awake > 0.5f
            if (awakeNow && !wasAwake) car = 1.0
            wasAwake = awakeNow
            car *= exp(-s / dec(t.carTauS))
            crfTarget += dec(t.hpaScn) * max(clkNow.xc, 0.0) + dec(t.carCrf) * car
        }
        c += k(t.crfTauS) * (crfTarget - c)
        crf = c.toFloat()
        val v1a = bound("V1a", AetherNeuromodulation.occupancy(vasopressin, t.kdV1A)).toDouble()
        var h = acth.toDouble()
        h += k(t.acthTauS) * (c * (1.0 + dec(t.avpActh) * v1a) - h)
        acth = h.toFloat()
        var ad = adrenal.toDouble()
        ad += (1.0 - exp(-s / (dec(t.adrenalTauH) * 3600.0))) * (1.0 + dec(t.adrenalGrowth) * h - ad)
        adrenal = ad.toFloat()
        val co = cortisol.toDouble()
        cortisol = (co + k(t.cortTauS) * (dec(t.cortGain) * ad * h - co)).toFloat()
        opioid = (dec(t.opiBase) + (opioid.toDouble() - dec(t.opiBase)) * exp(-s / dec(t.opiTauS))).toFloat()
        oxytocin = (oxytocin.toDouble() * exp(-s / dec(t.oxtTauS))).toFloat()
        vasopressin = (vasopressin.toDouble() * exp(-s / dec(t.avpTauS))).toFloat()
        val occ = AetherNeuromodulation.Companion::occupancy
        bound("GR", occ(cortisol, t.kdGr)); bound("A1", occ(adenosine, t.kdAdoA1)); bound("A2A", occ(adenosine, t.kdAdoA2A))
        bound("mu", occ(opioid, t.kdMu)); bound("OTR", occ(oxytocin, t.kdOtr)); bound("V1a", occ(vasopressin, t.kdV1A))
        receptors.elapse(s)
        val clk = clock
        if (sleepSystem && clk != null) {
            val isAwake = awake > 0.5f
            // The body (Phase 12) lives the interval from where the clock stood at its start.
            val clockX0 = clk.drive(); val hour0 = clk.hour
            clk.advance(s / 3600.0, lux ?: AetherSleep.daylight(clk.hour, isAwake))
            val minutes = s / 60.0
            var p = remPressure.toDouble()
            if (stage == AetherSleep.REM) p *= exp(-minutes / dec(t.remPFallMin))
            else if (!isAwake) p = 1.0 - (1.0 - p) * exp(-minutes / dec(t.remPRiseMin))
            remPressure = p.toFloat()
            body?.elapse(s, awake = isAwake, activity = activity, clockX = clockX0, hour = hour0, lux = lux,
                cortisol = cortisol.toDouble() / dec(t.carCortBasal))
        }
    }

    /** What the forebrain receives now (`stage_levels`): the levels, with the brainstem's cholinergic REM-on cells'
     * acetylcholine added to the basal forebrain's. */
    fun stageLevels(): AetherSleep.Levels {
        var ach = level[2].toDouble()
        if (sleepSystem) ach = min(1.0, ach + AetherWiring.decimal(t.pptAch) * remLevel[0])
        return AetherSleep.Levels(ach, level[0].toDouble(), level[1].toDouble(), level[3].toDouble(), adenosine.toDouble(),
            asleep = awake < 0.5f)
    }

    /** After a probe (`read_stage`): the flip-flop, and asleep the REM switch and NREM's depth. Returns the stage. */
    fun readStage(stepMin: Double): Int {
        val (wake, vlpo) = wakeActivity()
        val isAwake = wake >= vlpo
        awake = if (isAwake) 1f else 0f
        if (!sleepSystem) return if (isAwake) AetherSleep.WAKE else AetherSleep.N2
        val prev = stage
        val st: Int
        if (isAwake) {
            st = AetherSleep.WAKE; nremMin = 0.0; lightMin = 0.0
        } else if (remRate[0] > remRate[1]) {
            st = AetherSleep.REM; nremMin = 0.0; lightMin = 0.0
        } else {
            if (prev == AetherSleep.N1 || prev == AetherSleep.N2 || prev == AetherSleep.N3) nremMin += stepMin
            lightMin += stepMin
            st = when {
                lightMin <= AetherWiring.decimal(t.n1Min) -> AetherSleep.N1
                adenosine > t.n3Ado && nremMin >= AetherWiring.decimal(t.n3LatencyMin) -> AetherSleep.N3
                else -> AetherSleep.N2
            }
        }
        stage = st
        return st
    }

    /** Phase 11's slow state for a checkpoint: the clock (x, xc, n, hour), REM pressure, stage, NREM and light minutes. */
    fun sleepState(): DoubleArray {
        val c = clock ?: return DoubleArray(0)
        return c.state() + doubleArrayOf(remPressure.toDouble(), stage.toDouble(), nremMin, lightMin)
    }

    fun setSleepState(s: DoubleArray) {
        val c = clock ?: return
        if (s.size < 8) return
        c.setState(s.copyOfRange(0, 4))
        remPressure = s[4].toFloat(); stage = Math.round(s[5]).toInt(); nremMin = s[6]; lightMin = s[7]
    }

    /** A newly built body at rest: passes and elapsed time until the slow chemistry has found its levels. */
    fun settle(seconds: Double = 3 * 3600.0, stepS: Double = 600.0) {
        repeat((seconds / stepS).toInt()) { run(t.nucWindowMs); elapse(stepS) }
    }

    /** The arousal circuit over [hours]: a probe of the nuclei decides who wins the flip-flop at each step, and time
     * elapses in that state. With a sleep system each step is staged ([hypnogram], [stageTrace]). Returns the states
     * (1 awake). */
    fun cycle(hours: Double, stepMin: Double = 10.0, sleepDrive: Float = 0f, activity: Double = 1.0, events: Boolean = true,
              seed: Long = 0): IntArray {
        val stream = DevStream(seed, "chemistry/cycle")
        val n = Math.round(hours * 60.0 / stepMin).toInt()
        val hyp = ArrayList<Int>()
        val trace = ArrayList<Pair<Int, AetherSleep.Levels>>()
        val states = IntArray(n) { k ->
            val arousal = if (events) (AetherWiring.decimal(t.nucArousalNoise) * stream.u16(k.toLong()).toDouble() / 65536.0).toFloat() else 0f
            run(t.nucWindowMs, sleep = sleepDrive, arousal = arousal)
            if (sleepSystem) {
                val st = readStage(stepMin)
                hyp += st
                trace += st to stageLevels()
            } else {
                val (wake, vlpo) = wakeActivity()
                awake = if (wake >= vlpo) 1f else 0f
            }
            val state = awake.toInt()
            elapse(stepMin * 60.0, activity)
            state
        }
        hypnogram = hyp
        stageTrace = trace
        return states
    }

    /** A night: the VLPO driven, adenosine clearing while the flip-flop holds sleep; awake after. With a sleep system the
     * night is staged every SLEEP_STEP_MIN. */
    fun sleep(hours: Double = AetherWiring.decimal(t.nucSleepH), stepMin: Double? = null): IntArray {
        val step = stepMin ?: if (sleepSystem) AetherWiring.decimal(t.sleepStepMin) else 30.0
        val states = cycle(hours, step, sleepDrive = 1f)
        awake = 1f
        if (sleepSystem) { stage = AetherSleep.WAKE; nremMin = 0.0; lightMin = 0.0 }
        return states
    }

    fun levels(): LinkedHashMap<String, Float> = linkedMapOf(
        "ne" to level[0], "ne_tonic" to neTonic, "ne_phasic" to nePhasic, "dopamine_tonic" to daTonic, "serotonin" to serTonic,
        "serotonin_phasic" to serPhasic, "acetylcholine" to level[2], "histamine" to level[3], "orexin" to level[4],
        "adenosine" to adenosine, "crf" to crf, "acth" to acth, "cortisol" to cortisol, "adrenal" to adrenal, "opioid" to opioid,
        "oxytocin" to oxytocin, "vasopressin" to vasopressin, "awake" to awake)

    /** What a checkpoint keeps, in order: the value predictors, the receptors, the body's slow state. */
    fun persisted(): List<FloatArray> = listOf(values) + receptors.persisted() +
        listOf(floatArrayOf(adenosine, crf, acth, cortisol, opioid, oxytocin, vasopressin, adrenal))

    fun adoptPersisted(arrays: List<FloatArray>) {
        val own = persisted()
        if (arrays.size != own.size || arrays.zip(own).any { (a, b) -> a.size != b.size }) return
        arrays[0].copyInto(values)
        receptors.adopt(arrays.subList(1, 6))
        val b = arrays[6]
        adenosine = b[0]; crf = b[1]; acth = b[2]; cortisol = b[3]; opioid = b[4]; oxytocin = b[5]; vasopressin = b[6]; adrenal = b[7]
    }

    /** Every receptor's sensitivity: fast desensitisation x number, regulated towards its own resting activation. */
    class Receptors {
        private val t get() = AetherTuning
        val fast = FloatArray(RECEPTORS.size) { 1f }
        val number = FloatArray(RECEPTORS.size) { 1f }
        val lastOcc = FloatArray(RECEPTORS.size) { AetherTuning.rcpSet }
        val setPoint = FloatArray(RECEPTORS.size) { AetherTuning.rcpSet }
        val calibrated = FloatArray(RECEPTORS.size)
        private val occSum = FloatArray(RECEPTORS.size)
        private val occN = FloatArray(RECEPTORS.size)

        fun persisted(): List<FloatArray> = listOf(fast, number, lastOcc, setPoint, calibrated)
        fun adopt(a: List<FloatArray>) {
            a[0].copyInto(fast); a[1].copyInto(number); a[2].copyInto(lastOcc); a[3].copyInto(setPoint); a[4].copyInto(calibrated)
        }

        fun sensitivity(r: String): Float { val i = RECEPTORS.indexOf(r); return fast[i] * number[i] }

        fun observe(r: String, occ: Float) { val i = RECEPTORS.indexOf(r); occSum[i] += occ; occN[i] += 1f }

        fun elapse(seconds: Double) {
            val n = RECEPTORS.size
            val occ = FloatArray(n) { if (occN[it] > 0f) occSum[it] / max(occN[it], 1f) else lastOcc[it] }
            val seen = BooleanArray(n) { occN[it] > 0f }
            occ.copyInto(lastOcc)
            occSum.fill(0f); occN.fill(0f)
            val hours = (seconds / 3600.0).toFloat()
            val d = (1.0 - exp(-seconds / AetherWiring.decimal(t.rcpDesensTauS))).toFloat()
            val secF = seconds.toFloat()
            val regTau = (AetherWiring.decimal(t.rcpRegTauH) * 3600.0).toFloat()
            val drift = 1.0 - exp(-seconds / (AetherWiring.decimal(t.rcpSetpointTauH) * 3600.0))
            for (i in 0 until n) {
                val k = PLASTICITY[i]
                val activation = number[i] * occ[i]
                val calibrating = seen[i] && calibrated[i] < t.rcpCalibrateH
                var sp = setPoint[i]
                if (calibrating) sp += (activation - sp) * hours / max(calibrated[i] + hours, 1e-9f)
                if (seen[i]) calibrated[i] += hours
                val regulated = if (calibrating) 0f else 1f
                fast[i] = fast[i] + d * ((1f - k * t.rcpDesens * max(activation - sp, 0f)) - fast[i])
                number[i] = (number[i] * exp(regulated * k * (sp - activation) * secF / regTau)).coerceIn(1f / t.rcpMax, t.rcpMax)
                val w = if (seen[i] && !calibrating) drift else 0.0
                setPoint[i] = (sp + w * (activation - sp).toDouble()).toFloat()
            }
        }
    }

    /** A microcircuit's endocannabinoid tone per cell: release by its own spikes, CB1 suppressing release onto it. */
    class Endocannabinoids(val n: Int, val chemistry: AetherChemistry?) {
        val level = FloatArray(n)

        /** (block, agonist, sensitivity) at CB1 for this pass. */
        fun transmission(): Triple<Float, Float, Float> {
            val chem = chemistry ?: return Triple(0f, 0f, 1f)
            val (block, agonist) = chem.drugs["CB1"] ?: (0f to 0f)
            return Triple(block, agonist, chem.receptors.sensitivity("CB1"))
        }

        companion object {
            /** (excitatory, inhibitory) release scale per cell into [dse]/[dsi]. */
            fun scales(level: FloatArray, tx: Triple<Float, Float, Float>, dse: FloatArray, dsi: FloatArray) {
                val (block, agonist, sens) = tx
                for (i in level.indices) {
                    var o = AetherNeuromodulation.occupancy(level[i], AetherTuning.kdCb1) * (1f - block)
                    o = (o + agonist * (1f - o)) * sens
                    dse[i] = 1f - AetherTuning.ecbDse * o
                    dsi[i] = 1f - AetherTuning.ecbDsi * o
                }
            }

            fun update(level: FloatArray, spikes: FloatArray) {
                val d = AetherPopulations.decay(AetherTuning.ecbTauMs)
                for (i in level.indices) level[i] = level[i] * d + AetherTuning.ecbRelease * spikes[i]
            }
        }
    }

    companion object {
        val NUCLEI = listOf("lc" to "mono", "drn" to "sero", "bf" to "chol", "tmn" to "mono", "orx" to "hyp", "vlpo" to "cea", "pvn" to "hyp")
        val VTA = listOf("da" to "mono", "lhb" to "ctx", "rmtg" to "bc")
        /** Phase 11: the REM switch -- REM-on (SLD glutamatergic) and REM-off (vlPAG/LPT GABAergic) cells. */
        val REM_NUCLEI = listOf("remon" to "ctx", "remoff" to "cea")
        val LEVEL_ORDER = listOf("ne", "ser", "ach", "ha", "orx", "gaba", "crf_fast", "da")
        private val SOURCE_NAME = listOf("lc", "drn", "bf", "tmn", "orx", "vlpo", "pvn", "da")
        /** Which [NUCLEI] index (or the dopamine cells, last) each level comes from. */
        private val SOURCE = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
        val REST_LEVEL = floatArrayOf(0.5f, 0.5f, 0.3f, 0.6f, 0.85f, 0f, 0.03f, 0.5f)
        private val TRANSPORTER = mapOf("ne" to "NET", "ser" to "SERT", "da" to "DAT")
        private val AUTO = listOf("alpha2_auto", "5HT1A_auto", "OX", "H1")
        val RECEPTORS = listOf("nicotinic", "M1", "M2", "alpha2A", "alpha1", "beta", "D1", "D2", "5HT1A", "5HT2A",
            "alpha2_auto", "5HT1A_auto", "A1", "A2A", "H1", "OX", "mu", "OTR", "V1a", "GR", "CB1")
        /** Each receptor's plasticity (see `chemistry.PLASTICITY`). */
        val PLASTICITY = floatArrayOf(1.0f, 0.3f, 0.3f, 0.5f, 0.5f, 0.8f, 0.6f, 0.6f, 0.5f, 0.8f, 0.6f, 1.0f, 0.0f, 0.0f, 0.4f,
            0.3f, 1.0f, 0.5f, 0.5f, 0.6f, 0.6f)
    }
}
