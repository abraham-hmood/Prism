package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The auditory pathway (Phase 8) -- AetherCortex's `core/auditory.py`, operation for operation
 * (AetherPhase8Test checks it against the Python fixture).
 *
 * Cochlea: Greenwood-spaced gammatone places (complex demodulation through four one-pole low-passes),
 * outer-hair-cell compression above a knee, inner hair cells (asymmetric transduction, a low-pass that
 * limits phase locking) and adapting synapses onto high- and low-spontaneous-rate fibres. Brainstem: bushy
 * and T-stellate cells, octopus onsets, MSO coincidence detection along a delay line, LSO level
 * differences, an IC rate code per 10 ms frame and a space map calibrated by vision. The cochlea and
 * brainstem run on samples in double precision, as the Python port does. Cortex: a tonotopic A1 core with
 * sideband inhibition, belt band and FM-sweep cells, and a parabelt of learned templates.
 */
object AetherAuditory {
    private val t = AetherTuning
    private fun relu(x: Float) = if (x > 0f) x else 0f

    fun greenwoodCfs(n: Int, fLo: Double, fHi: Double): DoubleArray {
        fun place(f: Double) = log10(f / 165.4 + 0.88) / 2.1
        val a = place(fLo); val b = place(fHi)
        return DoubleArray(n) { val x = if (n == 1) a else a + (b - a) * it / (n - 1); 165.4 * (10.0.pow(2.1 * x) - 0.88) }
    }

    fun erb(f: Double) = 24.7 * (4.37 * f / 1000.0 + 1.0)
    fun levelToAmplitude(db: Double) = 10.0.pow((db - t.audRefDb) / 20.0) * sqrt(2.0)

    fun tone(freq: Double, db: Double, ms: Double, fs: Double, rampMs: Double = 5.0, phase: Double = 0.0): DoubleArray {
        val n = (fs * ms / 1000.0).toInt()
        val amp = levelToAmplitude(db)
        val x = DoubleArray(n) { amp * sin(2.0 * PI * freq * (it / fs) + phase) }
        val r = (fs * rampMs / 1000.0).toInt()
        if (r > 0) for (i in 0 until r) { val e = sin(0.5 * PI * i / r).let { it * it }; x[i] *= e; x[n - 1 - i] *= e }
        return x
    }

    /** Broadband noise from the shared stream at [db] RMS (`noise`). */
    fun noise(ms: Double, db: Double, fs: Double, seed: Long = 0): DoubleArray {
        val n = (fs * ms / 1000.0).toInt()
        val u = AetherPopulations.uniform(DevStream(seed, "auditory/noise"), 0, n)
        val x = DoubleArray(n) { u[it].toDouble() * 2.0 - 1.0 }
        val rms = sqrt(x.sumOf { it * it } / n)
        val g = 10.0.pow((db - t.audRefDb) / 20.0) / rms
        return DoubleArray(n) { x[it] * g }
    }

    /** Band-passed noise (`band_noise`): components spread in log frequency, random phases, optional glide. */
    fun bandNoise(centre: Double, octaves: Double, db: Double, ms: Double, fs: Double, seed: Long = 0, components: Int = 24, sweep: Double = 0.0): DoubleArray {
        val u = AetherPopulations.uniform(DevStream(seed, "auditory/band"), 0, components)
        val n = (fs * ms / 1000.0).toInt()
        val offsets = if (octaves <= 0.0) doubleArrayOf(0.0) else DoubleArray(components) { -octaves / 2.0 + octaves * it / (components - 1) }
        val x = DoubleArray(n)
        for ((c, off) in offsets.withIndex()) {
            val ph = u[c].toDouble() * 2.0 * PI
            val f0 = centre * 2.0.pow(off)
            for (i in 0 until n) {
                val tt = i / fs
                x[i] += if (sweep == 0.0) sin(2.0 * PI * f0 * tt + ph) else {
                    val k = sweep * ln(2.0); sin(2.0 * PI * f0 * (exp(k * tt) - 1.0) / k + ph) }
            }
        }
        val rms = sqrt(x.sumOf { it * it } / n)
        val g = 10.0.pow((db - t.audRefDb) / 20.0) / rms
        val r = (fs * 0.005).toInt()
        return DoubleArray(n) { i ->
            val e = if (i < r) sin(0.5 * PI * i / r).let { it * it } else if (i >= n - r) sin(0.5 * PI * (n - 1 - i) / r).let { it * it } else 1.0
            x[i] * g * e }
    }

    fun woodworthItd(azimuthDeg: Double): Double { val a = Math.toRadians(azimuthDeg); return t.audHeadRadiusM / t.audSoundSpeed * (a + sin(a)) }

    /** A source at [azimuthDeg] heard by a spherical head (`binaural`): Woodworth's delay and Brown & Duda's shadow. */
    fun binaural(mono: DoubleArray, azimuthDeg: Double, fs: Double): Pair<DoubleArray, DoubleArray> {
        val w0 = t.audSoundSpeed.toDouble() / t.audHeadRadiusM
        val out = ArrayList<DoubleArray>()
        for (ear in doubleArrayOf(-90.0, 90.0)) {
            val alpha = 1.0 + cos(Math.toRadians(azimuthDeg - ear))
            val k = fs / w0
            val b0 = 1.0 + alpha * k; val b1 = 1.0 - alpha * k
            val a0 = 1.0 + k; val a1 = 1.0 - k
            val y = DoubleArray(mono.size)
            var px = 0.0; var py = 0.0
            for (i in mono.indices) { py = (b0 * mono[i] + b1 * px - a1 * py) / a0; px = mono[i]; y[i] = py }
            out.add(y)
        }
        val itd = woodworthItd(azimuthDeg)
        val lag = Math.rint(abs(itd) * fs).toInt()
        val far = if (itd > 0) 0 else 1
        val src = out[far]
        out[far] = DoubleArray(src.size) { if (it < lag) 0.0 else src[it - lag] }
        return Pair(out[0], out[1])
    }

    class Cochlea(sampleRate: Double = t.speechSampleRate.toDouble(), n: Int = t.audChannels, fLo: Double = t.audFLo.toDouble(), fHi: Double = t.audFHi.toDouble()) {
        val fs = sampleRate
        val n = n
        val cf = greenwoodCfs(n, fLo, min(fHi, 0.45 * fs))
        val a = DoubleArray(n) { exp(-2.0 * PI * 1.019 * erb(cf[it]) / fs) }
        val aIhc = exp(-2.0 * PI * t.audIhcLpHz / fs)
        val knee = levelToAmplitude(t.audKneeDb.toDouble())

        /** Basilar-membrane velocity [T][n] (`basilar`). */
        fun basilar(x: DoubleArray): Array<DoubleArray> {
            val yr = Array(4) { DoubleArray(n) }; val yi = Array(4) { DoubleArray(n) }
            val out = Array(x.size) { DoubleArray(n) }
            for (i in x.indices) {
                val tt = i / fs
                for (c in 0 until n) {
                    val w = 2.0 * PI * cf[c] * tt
                    val cr = cos(w); val ci = -sin(w)                                   // exp(-i w)
                    var ur = x[i] * cr; var ui = x[i] * ci
                    val ac = a[c]; val bc = 1.0 - ac
                    for (k in 0 until 4) {
                        yr[k][c] = ac * yr[k][c] + bc * ur; yi[k][c] = ac * yi[k][c] + bc * ui
                        ur = yr[k][c]; ui = yi[k][c]
                    }
                    // 2 Re(y * conj(exp(-i w))) = 2 (yr cos w - yi sin w)
                    out[i][c] = 2.0 * (ur * cos(w) - ui * sin(w))
                }
            }
            return out
        }

        fun compress(v: Double): Double { val m = abs(v); return if (m < knee) v else Math.signum(v) * knee * (max(m, 1e-30) / knee).pow(t.audCompression.toDouble()) }

        fun hairCells(bm: Array<DoubleArray>): Array<DoubleArray> {
            val y1 = DoubleArray(n); val y2 = DoubleArray(n)
            val b = 1.0 - aIhc
            return Array(bm.size) { i -> DoubleArray(n) { c ->
                val v = compress(bm[i][c]) / knee
                val x = if (v > 0.0) v else t.audIhcAsym * v
                y1[c] = aIhc * y1[c] + b * x; y2[c] = aIhc * y2[c] + b * y1[c]; y2[c] } }
        }

        /** Nerve rates [T][n][2] (high- then low-spontaneous-rate fibres). */
        fun nerve(ihc: Array<DoubleArray>): Array<Array<DoubleArray>> {
            val out = Array(ihc.size) { Array(n) { DoubleArray(2) } }
            val dt = 1.0 / fs
            val rmax = t.audRmax.toDouble()
            for ((f, pr) in listOf(Pair(t.audHsrSpont.toDouble(), t.audHsrThreshold.toDouble()), Pair(t.audLsrSpont.toDouble(), t.audLsrThreshold.toDouble())).withIndex()) {
                val (spont, theta) = pr
                val sp = spont / rmax
                val off = theta * sqrt(sp / (1.0 - sp))
                val q = DoubleArray(n) { 1.0 }
                val refill = dt * 1000.0 / t.audRefillMs; val use = dt * t.audDepletion
                for (i in ihc.indices) for (c in 0 until n) {
                    val u = max(ihc[i][c] + off, 0.0)
                    val drive = rmax * u * u / (u * u + theta * theta)
                    val r = drive * q[c]
                    out[i][c][f] = r
                    q[c] = q[c] + refill * (1.0 - q[c]) - use * r * q[c]
                }
            }
            return out
        }

        fun run(wave: DoubleArray): Triple<Array<DoubleArray>, Array<DoubleArray>, Array<Array<DoubleArray>>> {
            val bm = basilar(wave); val ihc = hairCells(bm)
            return Triple(bm, ihc, nerve(ihc))
        }
    }

    fun lowpass(x: Array<DoubleArray>, tauMs: Double, fs: Double): Array<DoubleArray> {
        val a = exp(-1000.0 / (tauMs * fs))
        val y = DoubleArray(if (x.isEmpty()) 0 else x[0].size)
        return Array(x.size) { i -> for (c in y.indices) y[c] = a * y[c] + (1.0 - a) * x[i][c]; y.copyOf() }
    }

    fun frameMean(x: Array<DoubleArray>, fs: Double): Array<DoubleArray> {
        val hop = Math.rint(fs * t.speechHopMs / 1000.0).toInt()
        val frames = x.size / hop
        return Array(frames) { f -> DoubleArray(x[0].size) { c -> var s = 0.0; for (i in 0 until hop) s += x[f * hop + i][c]; s / hop } }
    }

    class Output(val rate: Array<DoubleArray>, val onset: DoubleArray, val mso: Array<Array<DoubleArray>>, val lso: Array<Array<DoubleArray>>,
                 val features: Array<DoubleArray>, val space: Array<DoubleArray>)

    class Brainstem(sampleRate: Double = t.speechSampleRate.toDouble(), n: Int = t.audChannels, seed: Long = 0) {
        val ears = listOf(Cochlea(sampleRate, n), Cochlea(sampleRate, n))
        val cochlea = ears[0]
        val fs = cochlea.fs
        val n = cochlea.n
        val delays = IntArray(t.audItdCells) { val v = -t.audItdRangeUs * 1e-6 + 2.0 * t.audItdRangeUs * 1e-6 * it / (t.audItdCells - 1); Math.rint(v * fs).toInt() }
        val bestItd = DoubleArray(delays.size) { delays[it] / fs }
        val low = BooleanArray(n) { cochlea.cf[it] < t.audMsoMaxCf }
        val lowIdx = (0 until n).filter { low[it] }
        val highIdx = (0 until n).filter { !low[it] }
        val azimuths = DoubleArray(t.audAzimuths) { -90.0 + 180.0 * it / (t.audAzimuths - 1) }
        val nFeat = lowIdx.size * t.audItdCells + highIdx.size * t.audIldCells
        /** The space map's weights [nFeat][azimuths]. */
        val wSpace: Array<DoubleArray>

        init {
            val u = AetherPopulations.uniform(DevStream(seed, "auditory/ic_space"), 0, nFeat * t.audAzimuths)
            wSpace = Array(nFeat) { i -> DoubleArray(t.audAzimuths) { a -> (t.audSpaceWInit * u[i * t.audAzimuths + a]).toDouble() } }
        }

        fun run(left: DoubleArray, right: DoubleArray = left): Output {
            val nerves = listOf(ears[0].run(left).third, ears[1].run(right).third)
            val steps = left.size
            val bushy = nerves.map { nv -> Array(steps) { i -> DoubleArray(n) { c -> max(nv[i][c][0] - t.audBushyThreshold, 0.0) } } }
            val stellate = nerves.map { nv ->
                val env = lowpass(Array(steps) { i -> DoubleArray(n) { c -> t.audStellateHsr * nv[i][c][0] + (1.0 - t.audStellateHsr) * nv[i][c][1] } },
                    t.audStellateTauMs.toDouble(), fs)
                val sp = t.audStellateSpread.toDouble()
                Array(steps) { i -> DoubleArray(n) { c ->
                    var v = env[i][c]
                    if (c >= 1) v += sp * env[i][c - 1]
                    if (c < n - 1) v += sp * env[i][c + 1]
                    v / (1.0 + 2.0 * sp) } }
            }
            val total = lowpass(Array(steps) { i -> var s = 0.0; for (c in 0 until n) s += nerves[0][i][c][0]; var s2 = 0.0; for (c in 0 until n) s2 += nerves[1][i][c][0]; doubleArrayOf(s + s2) },
                t.audOctopusTauMs.toDouble(), fs)
            val onset = Array(steps) { i -> doubleArrayOf(max((total[i][0] - total[max(i - 1, 0)][0]) * fs / 1000.0, 0.0)) }
            val nl = lowIdx.size; val nd = delays.size
            val msoRaw = Array(steps) { DoubleArray(nl * nd) }
            for ((j, d) in delays.withIndex()) for (i in 0 until steps) for ((li, c) in lowIdx.withIndex()) {
                val v = if (d >= 0) bushy[0][i][c] * (if (i - d >= 0) bushy[1][i - d][c] else 0.0)
                        else (if (i + d >= 0) bushy[0][i + d][c] else 0.0) * bushy[1][i][c]
                msoRaw[i][li * nd + j] = v / t.audMsoRef
            }
            val mso = lowpass(msoRaw, t.audMsoTauMs.toDouble(), fs)
            val lsoRaw = Array(steps) { i -> DoubleArray(n * 2) { k -> val c = k / 2
                if (k % 2 == 0) max(stellate[0][i][c] - t.audLsoInh * stellate[1][i][c], 0.0) else max(stellate[1][i][c] - t.audLsoInh * stellate[0][i][c], 0.0) } }
            val rate = frameMean(Array(steps) { i -> DoubleArray(n) { c -> 0.5 * (stellate[0][i][c] + stellate[1][i][c]) } }, fs)
            val msoF = frameMean(mso, fs)
            val lsoF = frameMean(lsoRaw, fs)
            val onsetF = frameMean(onset, fs).map { it[0] }.toDoubleArray()
            val frames = rate.size
            val msoOut = Array(frames) { f -> Array(nl) { li -> DoubleArray(nd) { msoF[f][li * nd + it] } } }
            val lsoOut = Array(frames) { f -> Array(n) { c -> doubleArrayOf(lsoF[f][c * 2], lsoF[f][c * 2 + 1]) } }
            val feats = features(msoOut, lsoOut)
            return Output(rate, onsetF, msoOut, lsoOut, feats, space(feats))
        }

        fun features(mso: Array<Array<DoubleArray>>, lso: Array<Array<DoubleArray>>): Array<DoubleArray> {
            val centres = DoubleArray(t.audIldCells) { -1.0 + 2.0 * it / (t.audIldCells - 1) }
            return Array(mso.size) { f ->
                val out = DoubleArray(nFeat)
                var o = 0
                for (li in lowIdx.indices) { val s = mso[f][li].sum() + 1e-9; for (j in 0 until t.audItdCells) out[o++] = mso[f][li][j] / s }
                var maxE = 0.0
                for (c in highIdx) maxE = max(maxE, lso[f][c][0] + lso[f][c][1])
                for (c in highIdx) {
                    val l = lso[f][c][0]; val r = lso[f][c][1]
                    val bal = (r - l) / (r + l + 1e-9)
                    val energy = (l + r) / (maxE + 1e-9)
                    for (cc in centres) { val z = (bal - cc) / t.audIldWidth; out[o++] = exp(-0.5 * z * z) * energy }
                }
                out
            }
        }

        fun space(features: Array<DoubleArray>): Array<DoubleArray> {
            val nA = azimuths.size
            val colNorm = DoubleArray(nA) { a -> var s = 0.0; for (i in 0 until nFeat) s += wSpace[i][a] * wSpace[i][a]; sqrt(s) + 1e-9 }
            return Array(features.size) { f ->
                val x = features[f]
                val xn = sqrt(x.sumOf { it * it }) + 1e-9
                val drive = DoubleArray(nA) { a -> var s = 0.0; for (i in 0 until nFeat) s += x[i] / xn * wSpace[i][a] / colNorm[a]; s }
                val peak = drive.max()
                DoubleArray(nA) { max(drive[it] - t.audSpaceWta * peak, 0.0) / ((1.0 - t.audSpaceWta) * peak + 1e-9) }
            }
        }

        fun calibrate(features: Array<DoubleArray>, azimuthDeg: Double, rate: Double = t.audSpaceLearningRate.toDouble()) {
            val x = DoubleArray(nFeat) { i -> features.sumOf { it[i] } / features.size }
            val norm = sqrt(x.sumOf { it * it }) + 1e-9
            for (a in azimuths.indices) {
                val z = (azimuths[a] - azimuthDeg) / t.audSpaceTeachDeg
                val teach = exp(-0.5 * z * z)
                for (i in 0 until nFeat) wSpace[i][a] += rate * teach * (x[i] / norm - wSpace[i][a])
            }
        }

        fun localise(features: Array<DoubleArray>): Double {
            val sp = space(features)
            val m = DoubleArray(azimuths.size) { a -> sp.sumOf { it[a] } / sp.size }
            var num = 0.0; var den = 0.0
            for (a in m.indices) { num += m[a] * azimuths[a]; den += m[a] }
            return num / (den + 1e-9)
        }
    }

    fun rateToLevel(rate: Double): Double {
        val lo = t.audLevelLo.toDouble(); val hi = t.audLevelHi.toDouble()
        return (ln(max(rate, lo) / lo) / ln(hi / lo)).coerceIn(0.0, 1.0)
    }

    /** Levels [F][n] -> recruitment lines [F][n * units] (`band_lines`). */
    fun bandLines(levels: Array<DoubleArray>, units: Int = t.articMotorUnits): Array<FloatArray> = Array(levels.size) { f ->
        val n = levels[f].size
        FloatArray(n * units) { k -> val c = k / units; val u = k % units; val rec = Math.rint(levels[f][c].coerceIn(0.0, 1.0) * units).toInt(); if (u < rec) 1f else 0f }
    }

    /** Waveform(s) -> the band lines the MGN relays, one row per frame (`hear`). */
    fun hear(brainstem: Brainstem, left: DoubleArray, right: DoubleArray = left): Array<FloatArray> {
        val out = brainstem.run(left, right)
        return bandLines(Array(out.rate.size) { f -> DoubleArray(brainstem.n) { rateToLevel(out.rate[f][it]) } })
    }

    // ── Auditory cortex ──────────────────────────────────────────────────────────────────────────

    class AuditoryCortex(val name: String, val nCh: Int, val units: Int = t.articMotorUnits, seed: Long = 0) {
        val per = t.acCorePerChannel
        val nCore = nCh * per
        val nSites = t.acBeltSites
        val nBelt = 3 * nSites
        val nPb = t.acParabelt
        val wIn = FloatArray(nCh * units * nCore)
        val wSide = FloatArray(nCh * nCh)
        val beltBand = FloatArray(nCh * nSites); val upSlow = FloatArray(nCh * nSites); val downSlow = FloatArray(nCh * nSites); val prompt = FloatArray(nCh * nSites)
        val wPb: FloatArray
        val core = AetherPopulations.Pop("stellate", nCore)
        val side = AetherPopulations.Pop("bc", nCh)
        val belt = AetherPopulations.Pop("ctx", nBelt)
        val parabelt = AetherPopulations.Pop("ctx", nPb)
        val pbInh = AetherPopulations.Pop("bc", t.acPbInhCells)
        private val prevCore = FloatArray(nCore); private val prevSide = FloatArray(nCh); private val prevBelt = FloatArray(nBelt)
        private val prevPb = FloatArray(nPb); private val prevPbInh = FloatArray(pbInh.n)
        val slow = FloatArray(nCh)

        init {
            for (c in 0 until nCh) for (d in 0 until nCh) {
                val z = (c - d) / t.acCoreSigma.toDouble()
                val sp = exp(-0.5 * z * z).toFloat() / units
                for (u in 0 until units) for (p in 0 until per) wIn[(c * units + u) * nCore + d * per + p] = sp
            }
            for (d in 0 until nCh) {
                var s = 0.0
                val col = DoubleArray(nCh) { c -> if (c == d) 0.0 else { val z = (c - d) / t.acSidebandSigma.toDouble(); exp(-0.5 * z * z) } }
                for (v in col) s += v
                for (c in 0 until nCh) wSide[c * nCh + d] = (col[c] / s).toFloat()
            }
            val half = t.acBeltSpan / 2.0
            for (s in 0 until nSites) {
                val c0 = if (nSites == 1) 0.0 else (nCh - 1).toDouble() * s / (nSites - 1)
                var cnt = 0
                for (c in 0 until nCh) if (abs(c - c0) <= half) cnt++
                for (c in 0 until nCh) if (abs(c - c0) <= half) beltBand[c * nSites + s] = 1f / cnt
                val cr = Math.rint(c0).toInt()
                upSlow[max(0, cr - t.acFmStep) * nSites + s] = 1f
                downSlow[min(nCh - 1, cr + t.acFmStep) * nSites + s] = 1f
                prompt[cr * nSites + s] = 1f
            }
            val u = AetherPopulations.uniform(DevStream(seed, "auditory_cortex/$name"), 0, nBelt * nPb)
            wPb = FloatArray(nBelt * nPb)
            for (k in 0 until nPb) { var s = 0.0; for (i in 0 until nBelt) s += u[i * nPb + k]
                for (i in 0 until nBelt) wPb[i * nPb + k] = (u[i * nPb + k] / s).toFloat() }
        }

        fun reset() {
            for (p in listOf(core, side, belt, parabelt, pbInh)) p.reset()
            for (a in listOf(prevCore, prevSide, prevBelt, prevPb, prevPbInh, slow)) a.fill(0f)
        }

        /** One step on the band lines (nCh * units). */
        fun step(lines: FloatArray) {
            val coreCh = FloatArray(nCh) { c -> var s = 0f; for (p in 0 until per) s += prevCore[c * per + p]; s }
            val sideIn = FloatArray(nCh) { d -> var s = 0f; for (c in 0 until nCh) s += prevSide[c] * wSide[c * nCh + d]; s }
            val coreExc = FloatArray(nCore)
            for (i in lines.indices) { val v = lines[i]; if (v == 0f) continue; for (o in 0 until nCore) coreExc[o] += v * wIn[i * nCore + o] }
            for (o in 0 until nCore) coreExc[o] *= t.acWIn
            val coreInh = FloatArray(nCore) { t.acWSideband * sideIn[it / per] }
            val dI = AetherPopulations.decay(t.visTauInhMs); val dA = AetherPopulations.decay(t.acTauExcMs)
            val dt = AetherCells.dtMs().toFloat()
            for (c in 0 until nCh) slow[c] += dt / t.acFmDelayMs * (coreCh[c] - slow[c])
            val beltIn = FloatArray(nBelt)
            for (s in 0 until nSites) {
                var band = 0f; var pr = 0f; var up = 0f; var down = 0f
                for (c in 0 until nCh) {
                    band += coreCh[c] * beltBand[c * nSites + s]; pr += coreCh[c] * prompt[c * nSites + s]
                    up += slow[c] * upSlow[c * nSites + s]; down += slow[c] * downSlow[c * nSites + s]
                }
                beltIn[s] = t.acWBeltBand * band; beltIn[nSites + s] = t.acWBeltFm * up * pr; beltIn[2 * nSites + s] = t.acWBeltFm * down * pr
            }
            val pbIn = FloatArray(nPb) { k -> var s = 0f; for (i in 0 until nBelt) s += prevBelt[i] * wPb[i * nPb + k]; t.acWPb * s }
            val pbInhMean = prevPbInh.average().toFloat()
            val pbSum = prevPb.sum()
            core.step(coreExc, coreInh, { t.acTonic }, dA, dI)
            side.step(FloatArray(nCh) { t.acWCoreSide * coreCh[it] }, null, { 0f }, dA, dI)
            belt.step(beltIn, null, { t.acBeltTonic }, dA, dI)
            parabelt.step(pbIn, FloatArray(nPb) { t.acWPbInh * pbInhMean }, { t.acTonic }, AetherPopulations.decay(t.acTauPbMs), dI)
            pbInh.step(FloatArray(pbInh.n) { t.acWPbEI * pbSum }, null, { 0f }, dA, dI)
            core.spikes.copyInto(prevCore); side.spikes.copyInto(prevSide); belt.spikes.copyInto(prevBelt)
            parabelt.spikes.copyInto(prevPb); pbInh.spikes.copyInto(prevPbInh)
        }

        /** Competitive Hebbian learning of the parabelt's templates from belt rates (`develop_parabelt`). */
        fun developParabelt(beltRates: Array<FloatArray>, rate: Float = t.acPbLearningRate) {
            val dw = FloatArray(nBelt * nPb); val ySum = FloatArray(nPb)
            for (r in beltRates) {
                val s = r.sum() + 1e-9f
                val x = FloatArray(nBelt) { r[it] / s }
                val sim = FloatArray(nPb) { k -> var a = 0f; for (i in 0 until nBelt) a += x[i] * wPb[i * nPb + k]; a }
                var mx = Float.NEGATIVE_INFINITY
                for (v in sim) mx = max(mx, v)
                for (k in AetherVision.topK(sim, t.acPbWinners)) { val y = sim[k] / (mx + 1e-9f); ySum[k] += y; for (i in 0 until nBelt) dw[i * nPb + k] += x[i] * y }
            }
            val nR = beltRates.size.toFloat()
            for (k in 0 until nPb) {
                var s = 0f
                for (i in 0 until nBelt) { val q = i * nPb + k; wPb[q] = relu(wPb[q] + rate * (dw[q] - wPb[q] * ySum[k]) / nR); s += wPb[q] }
                for (i in 0 until nBelt) wPb[i * nPb + k] /= (s + 1e-9f)
            }
        }
    }
}
