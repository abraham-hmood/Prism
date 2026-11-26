package com.prism.launcher.aether

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * DIVA's speech motor loop -- AetherCortex's `core/speech_motor.py` (Phase 9): the speech sound map, the feedforward
 * command onto M1's articulator units (recruited by the size principle), the vocal tract's mechanical low-pass, the
 * auditory and somatosensory target and error maps (the auditory one broadly tuned, the somatosensory one's region
 * narrowing as productions succeed), the feedback command through the transform learned by babbling, and the
 * feedforward command's learning from it. [ErrorMap] is an error map on its own, as the brain's speech cerebellum and
 * articulatory calibration use it. One sample per run.
 */
object AetherSpeechMotor {
    private val t = AetherTuning
    private fun hz() = (1000.0 / AetherCells.dtMs()).toFloat()

    fun hzToMel(hz: Double) = 2595.0 * log10(1.0 + hz / 700.0)
    fun melToHz(mel: Double) = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    /** The articulatory channels' centre frequencies (Hz): the mel filterbank's. */
    fun melCentres(n: Int = t.speechNMels): DoubleArray {
        val fMax = minOf(t.speechFMax.toDouble(), t.speechSampleRate / 2.0)
        val lo = hzToMel(t.speechFMin.toDouble()); val hi = hzToMel(fMax)
        return DoubleArray(n) { melToHz(lo + (hi - lo) * (it + 1) / (n + 1)) }
    }

    /** The altered-feedback device: [n][n] row-major, heard = M * produced; the F1 region moved up by [shiftHz]. */
    fun formantShift(centres: DoubleArray, shiftHz: Double, low: Double = 1000.0, high: Double = 1500.0): FloatArray {
        val n = centres.size
        val m = FloatArray(n * n)
        for (k in 0 until n) {
            val taper = ((high - centres[k]) / (high - low)).coerceIn(0.0, 1.0)
            val f = centres[k] - shiftHz * taper
            when {
                f <= centres[0] -> m[k * n] = 1f
                f >= centres[n - 1] -> m[k * n + n - 1] = 1f
                else -> {
                    var j = 0
                    while (centres[j + 1] < f) j++
                    val a = (f - centres[j]) / (centres[j + 1] - centres[j])
                    m[k * n + j] = (1.0 - a).toFloat(); m[k * n + j + 1] = a.toFloat()
                }
            }
        }
        return m
    }

    /** F1 (Hz): the power centroid of the F1 region (levels 0..1 over SPEECH_TOP_DB). */
    fun firstFormant(levels: FloatArray, centres: DoubleArray, low: Double = 150.0, high: Double = 1100.0): Double {
        var num = 0.0; var den = 0.0
        for (k in centres.indices) {
            if (centres[k] < low || centres[k] > high) continue
            val power = 10.0.pow((levels[k] - 1.0) * t.speechTopDb / 10.0)
            num += power * centres[k]; den += power
        }
        return num / max(den, 1e-30)
    }

    class SpeechMotor(val nPh: Int, val nCh: Int) {
        val units = t.divaM1Units
        val per = t.divaSsmPer
        val ep = t.divaErrPer
        val ssm = AetherPopulations.Pop("ctx", nPh * per)
        val m1 = AetherPopulations.Pop("ctx", nCh * units)
        val aud = AetherPopulations.Pop("ctx", 2 * nCh * ep)
        val som = AetherPopulations.Pop("ctx", 2 * nCh * ep)
        val ff = FloatArray(nPh * nCh)
        val audTarget = FloatArray(nPh * nCh)
        val somTarget = FloatArray(nPh * nCh)
        /** [n auditory][n motor] row-major. */
        val transform = FloatArray(nCh * nCh)
        val somConfidence = FloatArray(nPh)
        val spread: FloatArray = FloatArray(nCh * nCh).also { m ->
            for (i in 0 until nCh) {
                var s = 0.0
                val row = DoubleArray(nCh) { j -> exp(-0.5 * ((i - j) / t.divaAudSpread.toDouble()).pow(2)) }
                for (v in row) s += v
                for (j in 0 until nCh) m[i * nCh + j] = (row[j] / s).toFloat()
            }
        }
        val depth = max(t.divaAudDelayMs, t.divaSomDelayMs) + 1

        class Result(val produced: Array<FloatArray>, val heard: Array<FloatArray>, val audError: Array<FloatArray>,
                     val somError: Array<FloatArray>, val feedback: Array<FloatArray>)
        var last: Result? = null

        fun persisted(): List<FloatArray> = listOf(ff, audTarget, somTarget, transform, somConfidence)

        fun reset() { ssm.reset(); m1.reset(); aud.reset(); som.reset() }

        private fun signed(trace: FloatArray): FloatArray = FloatArray(nCh) { c ->
            var above = 0f; var below = 0f
            for (e in 0 until ep) { above += trace[c * ep + e]; below += trace[(nCh + c) * ep + e] }
            (below / ep * hz() / t.divaErrRefHz) - (above / ep * hz() / t.divaErrRefHz)
        }

        /** Says [phoneme] for [steps] ms (`produce`): [perturb] [n][n] row-major (null: none), gains (auditory, somatosensory). */
        fun produce(phoneme: Int, steps: Int, perturb: FloatArray? = null, gainAud: Float = t.divaGAud, gainSom: Float = t.divaGSom): Result {
            reset()
            val n = nCh
            val muscle = FloatArray(n)
            val buf = Array(depth) { FloatArray(n + 1) }
            val trSsm = FloatArray(nPh); val trAud = FloatArray(2 * n * ep); val trSom = FloatArray(2 * n * ep)
            val d = AetherPopulations.decay(t.divaErrTauMs)
            val dm = AetherPopulations.decay(t.divaMuscleTauMs)
            val dE = AetherPopulations.decay(t.langTauExcMs); val dI = AetherPopulations.decay(t.langTauInhMs)
            val h = hz()
            val out = Result(Array(steps) { FloatArray(n) }, Array(steps) { FloatArray(n) }, Array(steps) { FloatArray(n) },
                Array(steps) { FloatArray(n) }, Array(steps) { FloatArray(n) })
            val region = t.divaErrDeadzone + (1f - somConfidence[phoneme]) * t.divaRegionMax
            val aTarget = FloatArray(n) { i -> var s = 0f; for (j in 0 until n) s += audTarget[phoneme * n + j] * spread[i * n + j]; s }
            for (s in 0 until steps) {
                ssm.step(null, null, { if (it / per == phoneme) t.divaSsmPa else 0f }, dE, dI)
                for (p in 0 until nPh) {
                    var g = 0f
                    for (c in 0 until per) g += ssm.spikes[p * per + c]
                    trSsm[p] = trSsm[p] * d + (1f - d) * (g / per)
                }
                val level = FloatArray(nPh) { (trSsm[it] * h / t.divaSsmRefHz).coerceIn(0f, 1f) }
                val commandFf = FloatArray(n) { c -> var v = 0f; for (p in 0 until nPh) v += level[p] * ff[p * n + c]; v }
                val pastA = buf[depth - 1 - t.divaAudDelayMs]; val pastS = buf[depth - 1 - t.divaSomDelayMs]
                val perturbed = if (perturb == null) FloatArray(n) { pastA[it] } else FloatArray(n) { i -> var v = 0f; for (j in 0 until n) v += pastA[j] * perturb[i * n + j]; v }
                val heard = FloatArray(n) { i -> var v = 0f; for (j in 0 until n) v += perturbed[j] * spread[i * n + j]; v }
                val audDrive = FloatArray(2 * n * ep)
                val somDrive = FloatArray(2 * n * ep)
                for (c in 0 until n) {
                    val above = max(heard[c] - aTarget[c] - t.divaErrDeadzone, 0f)
                    val below = max(aTarget[c] - heard[c] - t.divaErrDeadzone, 0f)
                    val sAbove = max(pastS[c] - somTarget[phoneme * n + c] - region, 0f)
                    val sBelow = max(somTarget[phoneme * n + c] - pastS[c] - region, 0f)
                    for (e in 0 until ep) {
                        audDrive[c * ep + e] = (t.divaErrTonic + t.divaWErr * above) * pastA[n]
                        audDrive[(n + c) * ep + e] = (t.divaErrTonic + t.divaWErr * below) * pastA[n]
                        somDrive[c * ep + e] = (t.divaErrTonic + t.divaWErr * sAbove) * pastS[n]
                        somDrive[(n + c) * ep + e] = (t.divaErrTonic + t.divaWErr * sBelow) * pastS[n]
                    }
                }
                aud.step(null, null, { audDrive[it] }, dE, dI)
                som.step(null, null, { somDrive[it] }, dE, dI)
                for (q in trAud.indices) { trAud[q] = trAud[q] * d + (1f - d) * aud.spikes[q]; trSom[q] = trSom[q] * d + (1f - d) * som.spikes[q] }
                val eAud = signed(trAud); val eSom = signed(trSom)
                val fb = FloatArray(n) { m -> var v = 0f; for (a in 0 until n) v += eAud[a] * transform[a * n + m]; gainAud * v + gainSom * eSom[m] }
                m1.step(null, null, { q -> t.divaM1Tonic + (t.divaWFf * commandFf[q / units] + t.divaFbPa * fb[q / units]) - (q % units) * t.divaRecruitPa }, dE, dI)
                for (c in 0 until n) {
                    var g = 0f
                    for (u in 0 until units) g += m1.spikes[c * units + u]
                    muscle[c] = muscle[c] * dm + (1f - dm) * (g / units * h / t.divaRefHz)
                }
                for (q in 0 until depth - 1) buf[q] = buf[q + 1]
                buf[depth - 1] = FloatArray(n + 1).also { muscle.copyInto(it); it[n] = 1f }
                muscle.copyInto(out.produced[s]); heard.copyInto(out.heard[s]); eAud.copyInto(out.audError[s])
                eSom.copyInto(out.somError[s]); fb.copyInto(out.feedback[s])
            }
            last = out
            return out
        }

        /** Mean of [rows] over steps from [settle]. */
        private fun meanFrom(rows: Array<FloatArray>, settle: Int): FloatArray =
            FloatArray(nCh) { c -> var s = 0f; for (tt in settle until rows.size) s += rows[tt][c]; s / (rows.size - settle) }

        /** DIVA's feedforward learning after a production of [phoneme] (`learn_feedforward`). */
        fun learnFeedforward(phoneme: Int, rate: Float = t.divaFfLearningRate, settle: Int = t.divaAudDelayMs) {
            val fb = meanFrom(last!!.feedback, settle)
            for (c in 0 until nCh) ff[phoneme * nCh + c] = max(ff[phoneme * nCh + c] + rate * fb[c] * t.divaFbPa / t.divaWFf, 0f)
        }

        /** The somatosensory target and its region's settling (`learn_somatic_targets`). */
        fun learnSomaticTargets(phoneme: Int, rate: Float = t.divaTargetRate, settle: Int = t.divaAudDelayMs) {
            val made = meanFrom(last!!.produced, settle)
            val aErr = meanFrom(last!!.audError, settle)
            var err = 0f
            for (v in aErr) err += kotlin.math.abs(v)
            err /= nCh
            for (c in 0 until nCh) somTarget[phoneme * nCh + c] += rate * (made[c] - somTarget[phoneme * nCh + c])
            val success = (1.0 - err / t.divaSuccessError).coerceIn(0.0, 1.0).toFloat()
            somConfidence[phoneme] += rate * (success - somConfidence[phoneme])
        }

        /** Babbling (`babble`): configurations and what is heard of them teach the auditory-motor transform, on doubles. */
        fun babble(produced: List<FloatArray>, heard: List<FloatArray>, rate: Double = t.divaBabbleRate.toDouble()) {
            val n = nCh
            val j = DoubleArray(n * n) { transform[it].toDouble() }
            for (k in produced.indices) {
                val y = FloatArray(n) { i -> var v = 0f; for (q in 0 until n) v += heard[k][q] * spread[i * n + q]; v }
                val x = produced[k]
                for (a in 0 until n) {
                    var pred = 0.0
                    for (m in 0 until n) pred += j[a * n + m] * x[m]
                    val e = y[a] - pred
                    for (m in 0 until n) j[a * n + m] += rate * e * x[m]
                }
            }
            for (q in j.indices) transform[q] = j[q].toFloat()
        }
    }

    /** An error map on its own (`ErrorMap`): per channel, "state above target" and "below" cells beyond the region. */
    class ErrorMap(val nCh: Int, spread: Double = 0.0) {
        val ep = t.divaErrPer
        val pop = AetherPopulations.Pop("ctx", 2 * nCh * ep)
        val trace = FloatArray(2 * nCh * ep)
        val spreadM: FloatArray = FloatArray(nCh * nCh).also { m ->
            for (i in 0 until nCh) {
                if (spread > 0) {
                    val row = DoubleArray(nCh) { j -> exp(-0.5 * ((i - j) / spread).pow(2)) }
                    val s = row.sum()
                    for (j in 0 until nCh) m[i * nCh + j] = (row[j] / s).toFloat()
                } else m[i * nCh + i] = 1f
            }
        }

        fun reset() { pop.reset(); trace.fill(0f) }

        /** One ms: state and target levels [nCh], whether the comparison is made, the region. Returns the signed error. */
        fun step(state: FloatArray, target: FloatArray, on: Float, region: Float): FloatArray {
            val x = FloatArray(nCh) { i -> var v = 0f; for (j in 0 until nCh) v += state[j] * spreadM[i * nCh + j]; v }
            val y = FloatArray(nCh) { i -> var v = 0f; for (j in 0 until nCh) v += target[j] * spreadM[i * nCh + j]; v }
            pop.step(null, null, { q ->
                val half = q / ep
                val c = half % nCh
                val diff = if (half < nCh) max(x[c] - y[c] - region, 0f) else max(y[c] - x[c] - region, 0f)
                t.divaErrTonic + t.divaWErr * diff * on
            }, AetherPopulations.decay(t.langTauExcMs), AetherPopulations.decay(t.langTauInhMs))
            val d = AetherPopulations.decay(t.divaErrTauMs)
            for (q in trace.indices) trace[q] = trace[q] * d + (1f - d) * pop.spikes[q]
            val h = hz()
            return FloatArray(nCh) { c ->
                var above = 0f; var below = 0f
                for (e in 0 until ep) { above += trace[c * ep + e]; below += trace[(nCh + c) * ep + e] }
                below / ep * h / t.divaErrRefHz - above / ep * h / t.divaErrRefHz
            }
        }
    }
}
