package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase 11: sleep -- AetherCortex's `core/sleep.py`, held to the same numbers by `tests/fixtures/phase11_parity.json`
 * (AetherPhase11Test).
 *
 * The circadian clock (the SCN as Forger, Jewett & Kronauer's light-driven oscillator) joins adenosine in the wake-sleep
 * flip-flop ([AetherChemistry] with a sleep system), the REM switch stages the night, and [SleepCircuit] is the
 * thalamocortical circuit whose rhythms emerge from each stage's chemistry: slow oscillations in N3 (a cortex of
 * adapting populations, Levenstein, Buzsaki & Rinzel 2019), spindles from Phase 6's TC-TRN loop, sharp-wave ripples
 * from CA3. A night consolidates ([consolidate]): ripples coupled to spindles teach the neocortical store, NREM's slow
 * waves renormalise the day's potentiation ([downscaleFraction]), REM lessens fear's charge ([remDepotentiation]).
 */
object AetherSleep {
    private val t get() = AetherTuning
    private fun dec(x: Float) = AetherWiring.decimal(x)

    val STAGES = listOf("wake", "N1", "N2", "N3", "REM")
    const val WAKE = 0
    const val N1 = 1
    const val N2 = 2
    const val N3 = 3
    const val REM = 4

    // ── the circadian clock ─────────────────────────────────────────────────────────────────────────

    /** What the eyes receive (lux): darkness asleep; daylight in the day and room light in the evening awake. */
    fun daylight(hour: Double, awake: Boolean): Double {
        if (!awake) return 0.0
        val h = ((hour % 24.0) + 24.0) % 24.0
        return if (h >= dec(t.clockDawnH) && h < dec(t.clockDuskH)) dec(t.clockDayLux) else dec(t.clockEveningLux)
    }

    /** The SCN (`Circadian`): Forger, Jewett & Kronauer (1999). Hours; [hour] is the time of day. */
    class Circadian(startHour: Double? = null, entrain: Boolean = true) {
        var x = -0.5
        var xc = -1.0
        var n = 0.0
        var hour = startHour ?: AetherWiring.decimal(AetherTuning.clockStartH)

        init {
            if (entrain) {
                val step = AetherWiring.decimal(AetherTuning.clockEntrainStepH)
                repeat((AetherTuning.clockEntrainDays * 24.0 / step).toInt()) {
                    val h = hour % 24.0
                    val awake = !(h >= 23.0 || h < 7.0)
                    advance(step, daylight(hour, awake))
                }
            }
        }

        fun state(): DoubleArray = doubleArrayOf(x, xc, n, hour)
        fun setState(s: DoubleArray) { x = s[0]; xc = s[1]; n = s[2]; hour = s[3] }

        private fun rates(x: Double, xc: Double, n: Double, lux: Double): DoubleArray {
            val tt = AetherTuning
            val alpha = if (lux > 0.0) AetherWiring.decimal(tt.clockAlpha0) * (lux / AetherWiring.decimal(tt.clockI0)).pow(AetherWiring.decimal(tt.clockP)) else 0.0
            val dn = 60.0 * (alpha * (1.0 - n) - AetherWiring.decimal(tt.clockBeta) * n)
            val b = AetherWiring.decimal(tt.clockG) * alpha * (1.0 - n) * (1.0 - 0.4 * x) * (1.0 - 0.4 * xc)
            val w = PI / 12.0
            val mu = AetherWiring.decimal(tt.clockMu)
            val dx = w * (xc + mu * (x / 3.0 + 4.0 / 3.0 * x.pow(3) - 256.0 / 105.0 * x.pow(7)) + b)
            val k = 24.0 / (0.99729 * AetherWiring.decimal(tt.clockTauH))
            val dxc = w * (AetherWiring.decimal(tt.clockQ) * b * xc - x * (k * k + AetherWiring.decimal(tt.clockK) * b))
            return doubleArrayOf(dx, dxc, dn)
        }

        /** [hours] under [lux], by fourth-order Runge-Kutta in steps of CLOCK_DT_H. */
        fun advance(hours: Double, lux: Double) {
            val steps = max(1, ceil(hours / AetherWiring.decimal(AetherTuning.clockDtH) - 1e-9).toInt())
            val h = hours / steps
            val l = max(lux, 0.0)
            var x = this.x; var xc = this.xc; var n = this.n
            repeat(steps) {
                val k1 = rates(x, xc, n, l)
                val k2 = rates(x + 0.5 * h * k1[0], xc + 0.5 * h * k1[1], n + 0.5 * h * k1[2], l)
                val k3 = rates(x + 0.5 * h * k2[0], xc + 0.5 * h * k2[1], n + 0.5 * h * k2[2], l)
                val k4 = rates(x + h * k3[0], xc + h * k3[1], n + h * k3[2], l)
                x += h / 6.0 * (k1[0] + 2 * k2[0] + 2 * k3[0] + k4[0])
                xc += h / 6.0 * (k1[1] + 2 * k2[1] + 2 * k3[1] + k4[1])
                n += h / 6.0 * (k1[2] + 2 * k2[2] + 2 * k3[2] + k4[2])
            }
            this.x = x; this.xc = xc; this.n = min(max(n, 0.0), 1.0)
            this.hour = (this.hour + hours) % 24.0
        }

        /** The clock's alerting signal: highest in the evening, lowest in the early morning. */
        /**
         * Lives the hours from now to [targetHour] (the next time the day reaches it, at most 24 h) as an ordinary
         * day: awake 07:00-23:00 in daylight and room light, asleep in darkness (`live_until`). Brings a clock that
         * has fallen behind the world -- the phone's time of day -- to its phase at that hour, as a day's light would.
         */
        fun liveUntil(targetHour: Double, step: Double = AetherWiring.decimal(AetherTuning.clockEntrainStepH)) {
            var gap = ((targetHour - hour) % 24.0 + 24.0) % 24.0
            while (gap > 1e-9) {
                val s = min(step, gap)
                val h = ((hour % 24.0) + 24.0) % 24.0
                advance(s, daylight(hour, !(h >= 23.0 || h < 7.0)))
                gap -= s
            }
        }

        fun drive(): Double = x
    }

    /** Times (h) of the clock's daily troughs (`daily_minima`). */
    fun dailyMinima(xs: DoubleArray, dt: Double): List<Double> {
        var mean = 0.0
        for (v in xs) mean += v
        mean /= max(xs.size, 1)
        val out = ArrayList<Double>()
        var k = 0
        while (k < xs.size) {
            if (xs[k] < mean) {
                var j = k
                var arg = k
                while (j < xs.size && xs[j] < mean) { if (xs[j] < xs[arg]) arg = j; j++ }
                if (k > 0 && j < xs.size) out += arg * dt + dt
                k = j
            } else k++
        }
        return out
    }

    // ── the thalamocortical sleep circuit ───────────────────────────────────────────────────────────

    /** Per-step records of a circuit run (see `SleepCircuit.run`). */
    class Record(val eV: FloatArray, val eRate: FloatArray, val tcV: FloatArray, val tcRate: FloatArray, val trnRate: FloatArray,
                 val ca3Rate: FloatArray, val tcBurst: FloatArray, val b: Double, val drive: Double)

    /** The levels a circuit run is given (the chemistry's [AetherChemistry.stageLevels]). */
    data class Levels(val ach: Double, val ne: Double, val ser: Double, val ha: Double, val ado: Double, val asleep: Boolean? = null)

    /** `SleepCircuit`: the cortex and CA3 as adapting populations, Phase 6's spiking thalamus between them. */
    class SleepCircuit(val name: String = "sc", seed: Long? = null) {
        private val tt = AetherTuning
        val stream = DevStream(seed ?: tt.sleepSeed.toLong(), "sleep/$name")
        val nucleus = AetherThalamus.Nucleus("sleep_$name", AetherThalamus.bands(tt.scNTc, tt.scTcPerSector), trnPerSector = tt.scTrnPerSector)
        val nTc = nucleus.nTc
        val nTrn = nucleus.nTrn
        private val v0Tc: FloatArray
        private val v0Trn: FloatArray
        private val offset = 4096L

        init {
            val u = AetherPopulations.uniform(stream, 0, nTc + nTrn)
            v0Tc = FloatArray(nTc) { tt.tcEL + (u[it] - 0.5f) * 4f }
            v0Trn = FloatArray(nTrn) { tt.trnEL + (u[nTc + it] - 0.5f) * 4f }
        }

        /** Poisson events on [n] lines per step, flattened [steps * n], from the shared stream. */
        private fun poisson(steps: Int, n: Int, start: Long, hz: Double): FloatArray {
            val p = (hz * AetherCells.dtMs() / 1000.0).toFloat()
            return FloatArray(steps * n) { if (stream.u16(start + it) / 65536f < p) 1f else 0f }
        }

        private fun gaussian(steps: Int, start: Long): FloatArray = FloatArray(steps) { s ->
            var sum = 0.0
            for (j in 0 until 4) sum += stream.u16(start + 4L * s + j) / 65536.0
            ((sum - 2.0) * sqrt(3.0)).toFloat()
        }

        /** (adaptation b, drive I, histamine's H1 drive) under [lv] (`drive`). */
        fun drive(lv: Levels): Triple<Double, Double, Double> {
            val occ = { c: Double, kd: Float -> AetherNeuromodulation.occupancy(c.toFloat(), kd).toDouble() }
            val m1 = occ(lv.ach, tt.kdM1); val beta = occ(lv.ne, tt.kdBeta); val a1 = occ(lv.ado, tt.kdAdoA1)
            val h1 = occ(lv.ha, tt.kdH1) - occ(AetherChemistry.REST_LEVEL[3].toDouble(), tt.kdH1)
            val b = dec(tt.scB) * max(dec(tt.scAdaptMin), 1.0 - dec(tt.scAdaptAch) * m1 - dec(tt.scAdaptNe) * beta)
            val i = dec(tt.scI0) + dec(tt.scIAch) * m1 + dec(tt.scINe) * beta + dec(tt.scIHa) * h1 - dec(tt.scIAdo) * a1
            return Triple(b, i, h1)
        }

        /** The circuit for [seconds] under [lv] (`run`); [cue] overrides the senses' rate (Hz per relay). */
        fun run(lv: Levels, seconds: Double? = null, steps: Int? = null, cue: Double? = null): Record {
            val n = steps ?: Math.round(seconds!! * 1000.0 / AetherCells.dtMs()).toInt()
            val (b, iCtx, h1) = drive(lv)
            val (nmTc0, nmTrn) = AetherThalamus.neuromodulatoryCurrents(lv.ach.toFloat(), lv.ne.toFloat())
            val nmTc = (nmTc0.toDouble() + dec(tt.haThalamicTc) * h1).toFloat()
            val rec = (1.0 - dec(tt.achRecSuppression) * min(lv.ach, 1.0)).toFloat()
            val asleep = lv.asleep ?: (lv.ach < 0.3 && lv.ne < 0.3)
            val hz = cue ?: if (asleep) dec(tt.scSensorySleepHz) else dec(tt.scSensoryHz)
            var base = offset
            val sense = poisson(n, nTc, base, hz); base += n.toLong() * nTc
            // Each cortical column's own fluctuation (columns in turn).
            val kCol = tt.scColumns
            val xiC = Array(kCol) { j -> gaussian(n, base + 4L * n * j) }
            base += 4L * n * kCol
            val xiH = gaussian(n, base)
            val hDrive = (dec(tt.scHI0) - dec(tt.scHAch) * AetherNeuromodulation.occupancy(lv.ach.toFloat(), tt.kdM1)).toFloat()
            val bF = b.toFloat(); val iF = iCtx.toFloat()
            // State.
            val r = FloatArray(kCol); val a = FloatArray(kCol); val noise = FloatArray(kCol)
            val longRange = tt.scLongRange
            var h = 0f; var ah = 0f; var nh = 0f
            val tv = v0Tc.copyOf(); val th = FloatArray(nTc) { 1f }; val tr = FloatArray(nTc); val tca = FloatArray(nTc)
            val rv = v0Trn.copyOf(); val rh = FloatArray(nTrn) { 1f }
            val gga = FloatArray(nTc); val sRise = FloatArray(nTc); val sDecay = FloatArray(nTc)
            val rgtc = FloatArray(nTrn); val grr = FloatArray(nTrn); var l6 = 0f; val gdrv = FloatArray(nTc)
            var ptc = 0f; var pburst = 0f
            val dt = AetherCells.dtMs().toFloat()
            val dAmpa = AetherThalamus.d(tt.thalAmpaTauMs); val dGa = AetherThalamus.d(tt.thalGabaATauMs)
            val dRise = AetherThalamus.d(tt.thalGabaBRiseMs); val dDecay = AetherThalamus.d(tt.thalGabaBDecayMs)
            val dL6 = AetherPopulations.decay(tt.scL6TauMs)
            val noiseStep = (dec(tt.scNoise) * sqrt(2.0 * AetherCells.dtMs() / dec(tt.scNoiseTauMs))).toFloat()
            val noiseHStep = (dec(tt.scHNoise) * sqrt(2.0 * AetherCells.dtMs() / dec(tt.scNoiseTauMs))).toFloat()
            val stc = FloatArray(nTc); val btc = FloatArray(nTc); val strn = FloatArray(nTrn)
            val res = FloatArray(2)
            val out = Array(7) { FloatArray(n) }
            fun f(x: Float) = 1f / (1f + exp(-x))
            for (s in 0 until n) {
                for (j in 0 until kCol) noise[j] = noise[j] + dt / tt.scNoiseTauMs * (-noise[j]) + noiseStep * xiC[j][s]
                nh = nh + dt / tt.scNoiseTauMs * (-nh) + noiseHStep * xiH[s]
                val tcNorm = ptc * (1000f / dt) / tt.scTcRefHz
                val burstNorm = pburst * (1000f / dt) / tt.scTcRefHz
                // Cortex: columns, each exciting itself and, through long-range fibres, the others.
                var rbar = 0f
                for (j in 0 until kCol) rbar += r[j]
                rbar /= kCol
                for (j in 0 until kCol) {
                    r[j] = r[j] + dt / tt.scTauRMs * (-r[j] + f(tt.scW * ((1f - longRange) * r[j] + longRange * rbar) - bF * a[j] + iF
                        + tt.scITc * tcNorm + noise[j]))
                    a[j] = a[j] + dt / tt.scTauAMs * (-a[j] + r[j])
                }
                rbar = 0f
                for (j in 0 until kCol) rbar += r[j]
                rbar /= kCol
                h = h + dt / tt.scHTauMs * (-h + f(tt.scHW * rec * h - tt.scHB * ah + hDrive + tt.scHEc * rbar + tt.scHRe * burstNorm + nh))
                ah = ah + dt / tt.scHTauAMs * (-ah + h)
                for (i in 0 until nTc) {
                    gdrv[i] = gdrv[i] * dAmpa + tt.thalDriverWeight * sense[s * nTc + i]
                    val gb = tt.thalGabaBG * AetherThalamus.gabaB(max(sDecay[i] - sRise[i], 0f))
                    val v = tv[i]
                    val iTc = (gdrv[i] + tt.scL6Gain * tt.thalL6Tc * l6) * (v - tt.thalEAmpa) + gga[i] * (v - tt.tcEGabaA) + gb * (v - tt.tcEGabaB)
                    AetherThalamus.step(nucleus.tc, tv, th, tr, tca, i, iTc, nmTc, res)
                    stc[i] = res[0]; btc[i] = res[1]
                }
                for (j in 0 until nTrn) {
                    val v = rv[j]
                    val iRn = rgtc[j] * (v - tt.thalEAmpa) + tt.thalL6Trn * l6 * (v - tt.thalEAmpa) + grr[j] * (v - tt.trnEGabaA)
                    AetherThalamus.step(nucleus.trn, rv, rh, null, null, j, iRn, nmTrn, res)
                    strn[j] = res[0]
                }
                var mtc = 0f; var mtrn = 0f; var mb = 0f; var sv = 0f
                for (i in 0 until nTc) { mtc += stc[i]; mb += btc[i]; sv += tv[i] }
                for (j in 0 until nTrn) mtrn += strn[j]
                mtc /= nTc; mb /= nTc; mtrn /= nTrn
                val toTrn = nucleus.poolTc(stc)
                for (j in 0 until nTrn) rgtc[j] = rgtc[j] * dAmpa + tt.thalTcTrn * toTrn[j]
                val per = nucleus.poolTrnSectors(strn)
                for (i in 0 until nTc) {
                    val x = per[nucleus.tcSector[i]]
                    gga[i] = gga[i] * dGa + tt.thalTrnTcA * x
                    sRise[i] = sRise[i] * dRise + x
                    sDecay[i] = sDecay[i] * dDecay + x
                }
                for (j in 0 until nTrn) grr[j] = grr[j] * dGa + tt.thalTrnTrn * per[nucleus.trnSector[j]]
                val rateHz = rbar * tt.scRMaxHz
                l6 = l6 * dL6 + (1f - dL6) * rateHz
                out[0][s] = tt.scVDown + (tt.scVUp - tt.scVDown) * rbar
                out[1][s] = rateHz * dt / 1000f
                out[2][s] = sv / nTc
                out[3][s] = mtc
                out[4][s] = mtrn
                out[5][s] = h
                out[6][s] = mb
                ptc = mtc; pburst = mb
            }
            return Record(out[0], out[1], out[2], out[3], out[4], out[5], out[6], b, iCtx)
        }
    }

    // ── reading the records ──────────────────────────────────────────────────────────────────────────

    fun binned(x: FloatArray, bin: Int): DoubleArray {
        val k = x.size / bin
        return DoubleArray(k) { i -> var s = 0.0; for (j in 0 until bin) s += x[i * bin + j]; s / bin }
    }

    fun binned(x: DoubleArray, bin: Int): DoubleArray {
        val k = x.size / bin
        return DoubleArray(k) { i -> var s = 0.0; for (j in 0 until bin) s += x[i * bin + j]; s / bin }
    }

    /** Power at fLo..fHi (step df) by direct DFT, Hann-windowed, mean removed (`spectrum`). */
    fun spectrum(x: DoubleArray, fs: Double, fLo: Double = 0.25, fHi: Double = 30.0, df: Double = 0.25): Pair<DoubleArray, DoubleArray> {
        val n = x.size
        var mean = 0.0
        for (v in x) mean += v
        mean /= max(n, 1)
        val xw = DoubleArray(n) { k -> (x[k] - mean) * (0.5 - 0.5 * cos(2.0 * PI * k / max(n - 1, 1))) }
        val count = Math.floor((fHi + 1e-9 - fLo) / df).toInt() + 1
        val freqs = DoubleArray(count) { fLo + it * df }
        val power = DoubleArray(count) { i ->
            val f = freqs[i]
            var c = 0.0; var s = 0.0
            for (k in 0 until n) { val ph = 2.0 * PI * f * (k / fs); c += xw[k] * cos(ph); s += xw[k] * sin(ph) }
            (c * c + s * s) / n
        }
        return freqs to power
    }

    fun band(freqs: DoubleArray, power: DoubleArray, lo: Double, hi: Double): Double {
        var s = 0.0
        for (i in freqs.indices) if (freqs[i] >= lo && freqs[i] < hi) s += power[i]
        return s
    }

    val BANDS = linkedMapOf("so" to (0.25 to 1.25), "delta" to (1.25 to 4.0), "theta" to (4.0 to 8.0), "alpha" to (8.0 to 11.0),
        "sigma" to (11.0 to 16.0), "beta" to (16.0 to 30.0))

    fun bandPowers(x: DoubleArray, fs: Double): Map<String, Double> {
        val (f, p) = spectrum(x, fs)
        val total = p.sum() + 1e-12
        return BANDS.mapValues { (_, b) -> band(f, p, b.first, b.second) / total }
    }

    fun upStates(eRate: FloatArray, dtMs: Double): BooleanArray {
        val b = Math.round(dec(t.scUpBinMs) / dtMs).toInt()
        val hz = binned(eRate, b)
        return BooleanArray(hz.size) { hz[it] * (1000.0 / dtMs) > dec(t.scUpHz) }
    }

    fun upOnsets(up: BooleanArray, minBins: Int = 2): List<Int> {
        val out = ArrayList<Int>()
        for (k in minBins..(up.size - minBins)) {
            var allUp = true; var anyUp = false
            for (j in k until k + minBins) if (!up[j]) allUp = false
            for (j in k - minBins until k) if (up[j]) anyUp = true
            if (allUp && !anyUp) out += k
        }
        return out
    }

    /** Spindles as Phase 6 measures them (`spindles`). Returns (start s, end s). */
    fun spindles(tcRate: FloatArray, tcBurst: FloatArray, dtMs: Double): List<Pair<Double, Double>> {
        val hz = DoubleArray(tcRate.size) { tcRate[it] * (1000.0 / dtMs) }
        val b = Math.round(dec(t.scSpindleBinMs) / dtMs).toInt()
        val env = binned(hz, b)
        if (env.isEmpty()) return emptyList()
        val thr = max(dec(t.scSpindleFloorHz), dec(t.scSpindleRel) * env.max())
        val episodes = ArrayList<IntArray>()
        var cur: IntArray? = null
        for (k in env.indices) {
            if (env[k] > thr) { cur = if (cur == null) intArrayOf(k, k) else intArrayOf(cur[0], k) }
            else if (cur != null) { episodes += cur; cur = null }
        }
        if (cur != null) episodes += cur
        val out = ArrayList<Pair<Double, Double>>()
        for (e in episodes) {
            val lo = e[0] * b; val hi = (e[1] + 1) * b
            val seconds = (hi - lo) * dtMs / 1000.0
            var spikes = 0.0; var bursts = 0.0
            for (k in lo until hi) { spikes += tcRate[k]; bursts += tcBurst[k] }
            val burst = if (spikes > 0) bursts / spikes else 0.0
            val (f, p) = spectrum(hz.copyOfRange(lo, hi), 1000.0 / dtMs, 3.0, 30.0, 1.0)
            var arg = 0
            for (i in p.indices) if (p[i] > p[arg]) arg = i
            val peak = f[arg]
            if (seconds in 0.25..3.5 && burst > 0.5 && peak in 7.0..15.0) out += (lo * dtMs / 1000.0) to (hi * dtMs / 1000.0)
        }
        return out
    }

    fun ripples(ca3: FloatArray, dtMs: Double): List<Double> {
        val b = Math.round(dec(t.scRippleBinMs) / dtMs).toInt()
        val frac = binned(ca3, b)
        val out = ArrayList<Double>()
        var last = -1e9
        for (k in frac.indices) {
            val tSec = k * b * dtMs / 1000.0
            if (frac[k] > dec(t.scRippleFraction) && (tSec - last) * 1000.0 > dec(t.scRippleGapMs)) { out += tSec; last = tSec }
        }
        return out
    }

    /** What a stage's run looks like (`signature`). */
    class Signature(
        val seconds: Double, val cortex: Map<String, Double>, val thalamus: Map<String, Double>, val rateHz: Double,
        val swa: Double, val upFraction: Double, val soHz: Double, val spindlesPerMin: Double, val spindleS: Double, val spindlesInUp: Double,
        val ripplesPerMin: Double, val ripplesInSpindles: Double, val rippleRateInOut: Double, val ripplesInUp: Double,
        val spindles: List<Pair<Double, Double>>, val ripples: List<Double>,
    ) {
        val slowWaveShare: Double get() = (cortex["so"] ?: 0.0) + (cortex["delta"] ?: 0.0)
    }

    fun signature(rec: Record, dtMs: Double = AetherCells.dtMs()): Signature {
        val seconds = rec.eV.size * dtMs / 1000.0
        val bin10 = Math.round(10.0 / dtMs).toInt()
        val ctx = binned(rec.eV, bin10)
        val thal = binned(rec.tcV, bin10)
        val up = upStates(rec.eRate, dtMs)
        val onsets = upOnsets(up)
        val binS = dec(t.scUpBinMs) / 1000.0
        val sp = spindles(rec.tcRate, rec.tcBurst, dtMs)
        val rp = ripples(rec.ca3Rate, dtMs)
        // Python's indexing: int() truncates towards zero, and -1 is the last element.
        fun inUp(tSec: Double): Boolean {
            if (up.isEmpty()) return false
            var i = min((tSec / binS).toInt(), up.size - 1)
            if (i < 0) i += up.size
            return up[i]
        }
        fun nearUp(tSec: Double) = inUp(tSec - binS) || inUp(tSec) || inUp(tSec + binS)
        fun inSpindle(tSec: Double) = sp.any { tSec >= it.first && tSec <= it.second }
        val spindleTime = sp.sumOf { it.second - it.first }
        val ripIn = rp.count { inSpindle(it) }
        val rateIn = if (spindleTime > 0) ripIn / spindleTime else 0.0
        val rateOut = (rp.size - ripIn) / max(seconds - spindleTime, 1e-6)
        var eMean = 0.0
        for (v in rec.eRate) eMean += v
        eMean /= max(rec.eRate.size, 1)
        return Signature(
            seconds = seconds, cortex = bandPowers(ctx, 100.0), thalamus = bandPowers(thal, 100.0),
            // Slow-wave activity: the cortex's absolute 0.5-4.5 Hz power, the measure of sleep's depth (Borbely 1982).
            swa = spectrum(ctx, 100.0).let { (f, p) -> band(f, p, dec(t.scSwaLoHz), dec(t.scSwaHiHz)) },
            rateHz = eMean * 1000.0 / dtMs,
            upFraction = if (up.isNotEmpty()) up.count { it }.toDouble() / up.size else 0.0,
            soHz = onsets.size / seconds,
            spindlesPerMin = sp.size * 60.0 / seconds, spindleS = spindleTime,
            spindlesInUp = if (sp.isNotEmpty()) sp.count { nearUp(it.first) }.toDouble() / sp.size else 0.0,
            ripplesPerMin = rp.size * 60.0 / seconds,
            ripplesInSpindles = if (rp.isNotEmpty()) ripIn.toDouble() / rp.size else 0.0,
            rippleRateInOut = if (rateOut > 0) rateIn / rateOut else if (rateIn > 0) Double.POSITIVE_INFINITY else 0.0,
            ripplesInUp = if (rp.isNotEmpty()) rp.count { inUp(it) }.toDouble() / rp.size else 0.0,
            spindles = sp, ripples = rp,
        )
    }

    // ── the night ───────────────────────────────────────────────────────────────────────────────────

    fun stageMinutes(hypnogram: List<Int>, stepMin: Double): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        for (s in STAGES) out[s] = 0.0
        for (code in hypnogram) out[STAGES[code]] = out.getValue(STAGES[code]) + stepMin
        return out
    }

    /** (start min, length min) of each REM episode, gaps of one step bridged (`rem_episodes`). */
    fun remEpisodes(hypnogram: List<Int>, stepMin: Double): List<Pair<Double, Double>> {
        val eps = ArrayList<Pair<Double, Double>>()
        var start = -1; var last = -1
        for ((k, code) in hypnogram.withIndex()) {
            if (code == REM) {
                if (start < 0 || (last >= 0 && k - last > 2)) {
                    if (start >= 0) eps += (start * stepMin) to ((last - start + 1) * stepMin)
                    start = k
                }
                last = k
            }
        }
        if (start >= 0) eps += (start * stepMin) to ((last - start + 1) * stepMin)
        return eps
    }

    /** A night's account (`night_report`). */
    class NightReport(
        val minutes: Map<String, Double>, val signatures: Map<String, Signature>, val levels: Map<String, Levels>,
        val ripples: Double, val coupled: Double, val swaHours: Double, val remHours: Double, val remNe: Double,
        val hypnogram: List<Int>,
    ) {
        var replayed = 0
        var downscaled = 0.0
        var remDepotentiated = 0.0
    }

    fun nightReport(trace: List<Pair<Int, Levels>>, circuit: SleepCircuit, seconds: Double = dec(t.scSeconds)): NightReport {
        val step = dec(t.sleepStepMin)
        val minutes = stageMinutes(trace.map { it.first }, step)
        val sigs = LinkedHashMap<String, Signature>()
        val levels = LinkedHashMap<String, Levels>()
        for (st in intArrayOf(N2, N3, REM)) {
            val rows = trace.filter { it.first == st }.map { it.second }
            if (rows.isEmpty()) continue
            val mean = Levels(rows.map { it.ach }.average(), rows.map { it.ne }.average(), rows.map { it.ser }.average(),
                rows.map { it.ha }.average(), rows.map { it.ado }.average(), asleep = true)
            levels[STAGES[st]] = mean
            if (st != REM) sigs[STAGES[st]] = signature(circuit.run(mean, seconds = seconds))
        }
        val ripplesN = sigs.entries.sumOf { (k, s) -> minutes.getValue(k) * s.ripplesPerMin }
        val coupled = if (ripplesN > 0) sigs.entries.sumOf { (k, s) -> minutes.getValue(k) * s.ripplesPerMin * s.ripplesInSpindles } / ripplesN else 0.0
        val swa = sigs.entries.sumOf { (k, s) -> minutes.getValue(k) / 60.0 * s.slowWaveShare }
        return NightReport(minutes, sigs, levels, ripplesN, coupled, swa, minutes.getValue("REM") / 60.0, levels["REM"]?.ne ?: 0.0,
            trace.map { it.first })
    }

    fun replayEvents(ripples: Double): Int = min(t.sleepReplayMax.toDouble(), Math.rint(ripples * dec(t.sleepReplayFraction))).toInt()

    /** The night's replay (`consolidate`): coupled replays teach the neocortical store, uncoupled ones hardly. */
    fun consolidate(formation: AetherHippocampus.Formation?, ripples: Double, coupledFraction: Double, seed: Long = 0,
                    withRipples: Boolean = true, coupled: Boolean = true): Int {
        val f = formation ?: return 0
        if (!withRipples) return 0
        val events = replayEvents(ripples)
        val pCouple = if (coupled) coupledFraction else 0.0
        val stream = DevStream(seed, "sleep/replay")
        val steps = t.rippleMs
        val quiet = Array(steps) { FloatArray(f.nEc) }
        val saved = f.learning
        f.learning = false
        for (e in 0 until events) {
            val cue = AetherHippocampus.rippleCue(stream, e, steps, f.n)
            f.reset()
            val sub = f.run(quiet, null, null, 0f, 0f, cue)
            val inSpindle = stream.u16(1_000_000L + e) / 65536.0 < pCouple
            f.consolidate(sub, if (inSpindle) t.sleepCoupledGain else t.sleepUncoupledGain)
        }
        f.learning = saved
        f.reset()
        return events
    }

    fun downscaleFraction(swaHours: Double): Double = 1.0 - exp(-dec(t.shyRate) * swaHours)

    fun remDepotentiation(remHours: Double, remNe: Double, neWake: Double = dec(t.neTonicBase)): Double {
        val quiet = max(0.0, 1.0 - remNe / max(neWake, 1e-6))
        return 1.0 - exp(-dec(t.remDepotRate) * remHours * quiet)
    }
}
