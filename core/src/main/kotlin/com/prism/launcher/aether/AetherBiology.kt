package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The measurements of the Phase 1 biology suite -- AetherCortex's `tests/biology/analysis.py`, the
 * same formulas (an A&S erf, Welch's spectrum, a band-limited analytic signal, Tort's modulation
 * index with block-shuffled surrogates, EZ-diffusion) so both ports read a brain the same way.
 * Spike trains are [T][N] arrays; one step is one millisecond.
 */
object AetherBiology {
    const val STEP_MS = 1.0
    const val PAC_MI_FLOOR = 0.002
    val BANDS = linkedMapOf("theta" to (4.0 to 8.0), "alpha" to (8.0 to 13.0), "gamma" to (30.0 to 80.0))

    // ── small numerics ────────────────────────────────────────────────────────────────────

    fun erf(x: Double): Double {
        val a = abs(x)
        val t = 1.0 / (1.0 + 0.3275911 * a)
        val y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-a * a)
        return if (x < 0) -y else if (x > 0) y else 0.0
    }

    fun normalCdf(x: Double, mean: Double, std: Double) = 0.5 * (1.0 + erf((x - mean) / (std * sqrt(2.0))))

    fun pearson(x: DoubleArray, y: DoubleArray): Double {
        val mx = x.average(); val my = y.average()
        var sxy = 0.0; var sxx = 0.0; var syy = 0.0
        for (i in x.indices) { val dx = x[i] - mx; val dy = y[i] - my; sxy += dx * dy; sxx += dx * dx; syy += dy * dy }
        val den = sqrt(sxx * syy)
        return if (den > 0) sxy / den else 0.0
    }

    fun ranks(v: DoubleArray): DoubleArray {
        val order = v.indices.sortedWith(compareBy<Int> { v[it] }.thenBy { it })
        val r = DoubleArray(v.size)
        var i = 0
        while (i < order.size) {
            var j = i
            while (j + 1 < order.size && v[order[j + 1]] == v[order[i]]) j++
            for (k in i..j) r[order[k]] = (i + j) / 2.0
            i = j + 1
        }
        return r
    }

    fun spearman(x: DoubleArray, y: DoubleArray) = pearson(ranks(x), ranks(y))

    fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { ab += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        val den = sqrt(aa * bb)
        return if (den > 0) ab / den else 0.0
    }

    fun median(v: DoubleArray): Double {
        if (v.isEmpty()) return Double.NaN
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }

    // ── single neurons ────────────────────────────────────────────────────────────────────

    fun ratesHz(spikes: Array<DoubleArray>): DoubleArray {
        val n = if (spikes.isEmpty()) 0 else spikes[0].size
        return DoubleArray(n) { j -> var s = 0.0; for (t in spikes.indices) s += spikes[t][j]; s / spikes.size * (1000.0 / STEP_MS) }
    }

    class Lognormality(val meanHz: Double, val activeFraction: Double, val skew: Double, val ks: Double)

    fun lognormality(rates: DoubleArray): Lognormality {
        val active = rates.filter { it > 0 }
        val mean = rates.average()
        val frac = active.size.toDouble() / max(1, rates.size)
        if (active.size < 8) return Lognormality(mean, frac, Double.NaN, Double.NaN)
        val logs = active.map { log10(it) }.sorted().toDoubleArray()
        val m = logs.average()
        val sd = sqrt(logs.sumOf { (it - m) * (it - m) } / logs.size)
        val skew = logs.sumOf { (it - m) * (it - m) * (it - m) } / logs.size / max(sd * sd * sd, 1e-12)
        val n = logs.size
        var ks = 0.0
        for (i in 0 until n) {
            val cdf = normalCdf(logs[i], m, max(sd, 1e-12))
            ks = max(ks, max((i + 1).toDouble() / n - cdf, cdf - i.toDouble() / n))
        }
        return Lognormality(mean, frac, skew, ks)
    }

    fun isiCv(spikes: Array<DoubleArray>, minSpikes: Int = 5): Pair<Double, Int> {
        val cvs = ArrayList<Double>()
        val n = if (spikes.isEmpty()) 0 else spikes[0].size
        for (j in 0 until n) {
            val times = spikes.indices.filter { spikes[it][j] > 0.5 }
            if (times.size >= minSpikes) {
                val isi = DoubleArray(times.size - 1) { (times[it + 1] - times[it]).toDouble() }
                val m = isi.average()
                val sd = sqrt(isi.sumOf { (it - m) * (it - m) } / isi.size)
                cvs += sd / max(m, 1e-12)
            }
        }
        return median(cvs.toDoubleArray()) to cvs.size
    }

    /** Mean over neurons that fired of var/mean across trials ([trials][neurons]). */
    fun fano(counts: Array<DoubleArray>): Double {
        val n = counts[0].size
        var sum = 0.0; var k = 0
        for (j in 0 until n) {
            val m = counts.sumOf { it[j] } / counts.size
            if (m <= 0) continue
            val v = counts.sumOf { (it[j] - m) * (it[j] - m) } / counts.size
            sum += v / m; k++
        }
        return if (k > 0) sum / k else Double.NaN
    }

    // ── spectra and coupling ──────────────────────────────────────────────────────────────

    /** Complex DFT in place: radix-2 when the length allows, the exact transform otherwise. */
    fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean = false) {
        val n = re.size
        val sign = if (inverse) 1.0 else -1.0
        if (n and (n - 1) == 0) {
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val ang = sign * 2.0 * PI / len
                for (i in 0 until n step len) for (k in 0 until len / 2) {
                    val wr = cos(ang * k); val wi = sin(ang * k)
                    val ur = re[i + k]; val ui = im[i + k]
                    val xr = re[i + k + len / 2]; val xi = im[i + k + len / 2]
                    val vr = xr * wr - xi * wi; val vi = xr * wi + xi * wr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                }
                len = len shl 1
            }
        } else {
            val outR = DoubleArray(n); val outI = DoubleArray(n)
            for (k in 0 until n) {
                var sr = 0.0; var si = 0.0
                for (t in 0 until n) {
                    val ang = sign * 2.0 * PI * ((k.toLong() * t) % n) / n
                    val c = cos(ang); val s = sin(ang)
                    sr += re[t] * c - im[t] * s; si += re[t] * s + im[t] * c
                }
                outR[k] = sr; outI[k] = si
            }
            outR.copyInto(re); outI.copyInto(im)
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }

    /** One-sided Welch PSD: periodic Hann, 50% overlap, per-segment mean removed. */
    fun welchPsd(x: DoubleArray, fs: Double = 1000.0, nperseg: Int = 512): Pair<DoubleArray, DoubleArray> {
        val step = nperseg / 2
        val w = DoubleArray(nperseg) { 0.5 - 0.5 * cos(2.0 * PI * it / nperseg) }
        val scale = 1.0 / (fs * w.sumOf { it * it })
        val acc = DoubleArray(nperseg / 2 + 1)
        var segments = 0
        var start = 0
        while (start + nperseg <= x.size) {
            val mean = (start until start + nperseg).sumOf { x[it] } / nperseg
            val re = DoubleArray(nperseg) { (x[start + it] - mean) * w[it] }
            val im = DoubleArray(nperseg)
            fft(re, im)
            for (k in acc.indices) {
                var p = (re[k] * re[k] + im[k] * im[k]) * scale
                if (k != 0 && k != nperseg / 2) p *= 2.0
                acc[k] += p
            }
            segments++
            start += step
        }
        return DoubleArray(acc.size) { it * fs / nperseg } to DoubleArray(acc.size) { acc[it] / max(1, segments) }
    }

    class Shape(val exponent: Double, val peaks: Map<String, Double>)

    fun spectrumShape(freqs: DoubleArray, psd: DoubleArray, fmin: Double = 2.0, fmax: Double = 200.0): Shape {
        val idx = freqs.indices.filter { freqs[it] >= fmin && freqs[it] <= fmax && psd[it] > 0 }
        val lf = DoubleArray(idx.size) { log10(freqs[idx[it]]) }
        val lp = DoubleArray(idx.size) { log10(psd[idx[it]]) }
        val (slope, intercept) = lineFit(lf, lp)
        val peaks = LinkedHashMap<String, Double>()
        for ((band, range) in BANDS) {
            var best = Double.NEGATIVE_INFINITY
            for (k in idx.indices) { val f = freqs[idx[k]]; if (f >= range.first && f < range.second) best = max(best, lp[k] - (slope * lf[k] + intercept)) }
            peaks[band] = if (best == Double.NEGATIVE_INFINITY) Double.NaN else best
        }
        return Shape(-slope, peaks)
    }

    fun lineFit(x: DoubleArray, y: DoubleArray): Pair<Double, Double> {
        val mx = x.average(); val my = y.average()
        var sxy = 0.0; var sxx = 0.0
        for (i in x.indices) { sxy += (x[i] - mx) * (y[i] - my); sxx += (x[i] - mx) * (x[i] - mx) }
        val slope = sxy / sxx
        return slope to my - slope * mx
    }

    /** Band-limited analytic signal by FFT; returns (phase, amplitude). */
    fun bandAnalytic(x: DoubleArray, fs: Double, lo: Double, hi: Double): Pair<DoubleArray, DoubleArray> {
        val n = x.size
        val mean = x.average()
        val re = DoubleArray(n) { x[it] - mean }; val im = DoubleArray(n)
        fft(re, im)
        for (k in 0 until n) {
            val f = (if (k <= (n - 1) / 2) k else k - n) * fs / n
            val h = if (f >= lo && f <= hi) 2.0 else 0.0
            re[k] *= h; im[k] *= h
        }
        fft(re, im, inverse = true)
        return DoubleArray(n) { atan2(im[it], re[it]) } to DoubleArray(n) { sqrt(re[it] * re[it] + im[it] * im[it]) }
    }

    private fun mi(phase: DoubleArray, amp: DoubleArray, bins: Int): Double {
        val sum = DoubleArray(bins); val count = IntArray(bins)
        for (t in phase.indices) {
            val b = minOf(((phase[t] + PI) / (2 * PI) * bins).toInt(), bins - 1)
            sum[b] += amp[t]; count[b]++
        }
        val mean = DoubleArray(bins) { if (count[it] > 0) sum[it] / count[it] else 0.0 }
        val total = max(mean.sum(), 1e-12)
        var h = 0.0
        for (m in mean) { val p = m / total; if (p > 0) h -= p * ln(p) }
        return (ln(bins.toDouble()) - h) / ln(bins.toDouble())
    }

    fun blockShuffle(amp: DoubleArray, stream: DevStream, index: Int, block: Int = 37): DoubleArray {
        val n = amp.size / block
        val keys = LongArray(n) { stream.bits(index * 1_000_000L + it) }
        val order = (0 until n).sortedWith(Comparator { a, b -> java.lang.Long.compareUnsigned(keys[a], keys[b]).let { if (it != 0) it else a - b } })
        val out = DoubleArray(amp.size)
        var k = 0
        for (b in order) for (i in 0 until block) out[k++] = amp[b * block + i]
        for (i in n * block until amp.size) out[k++] = amp[i]
        return out
    }

    class Pac(val mi: Double, val z: Double, val coupled: Boolean)

    fun pacZscore(x: DoubleArray, stream: DevStream, surrogates: Int = 50, fs: Double = 1000.0, bins: Int = 18): Pac {
        val (phase, _) = bandAnalytic(x, fs, 4.0, 8.0)
        val (_, amp) = bandAnalytic(x, fs, 30.0, 80.0)
        val m = mi(phase, amp, bins)
        val sur = DoubleArray(surrogates) { mi(phase, blockShuffle(amp, stream, it), bins) }
        val mean = sur.average(); val sd = sqrt(sur.sumOf { (it - mean) * (it - mean) } / sur.size)
        val z = (m - mean) / max(sd, 1e-12)
        return Pac(m, z, z > 2.0 && m > PAC_MI_FLOOR)
    }

    fun pairwiseCorrelation(spikes: Array<DoubleArray>, binSteps: Int = 50): Pair<Double, Int> {
        val nb = spikes.size / binSteps
        val n = if (spikes.isEmpty()) 0 else spikes[0].size
        val counts = Array(n) { j -> DoubleArray(nb) { b -> var s = 0.0; for (t in b * binSteps until (b + 1) * binSteps) s += spikes[t][j]; s } }
        val keep = counts.filter { c -> val m = c.average(); c.any { it != m } }
        if (keep.size < 2) return Double.NaN to 0
        val z = keep.map { c -> val m = c.average(); val sd = sqrt(c.sumOf { (it - m) * (it - m) } / c.size); DoubleArray(c.size) { (c[it] - m) / sd } }
        var sum = 0.0; var pairs = 0
        for (a in z.indices) for (b in a + 1 until z.size) { var s = 0.0; for (t in 0 until nb) s += z[a][t] * z[b][t]; sum += s / nb; pairs++ }
        return sum / pairs to pairs
    }

    class Balance(val tracking: Double, val cancellation: Double)

    /** E and I input currents from presynaptic spikes [T][I] and masked weights [I x N] (row-major). */
    fun eiBalance(pre: Array<DoubleArray>, w: DoubleArray, nIn: Int, nOut: Int): Balance {
        val steps = pre.size
        val e = Array(steps) { DoubleArray(nOut) }; val i = Array(steps) { DoubleArray(nOut) }
        for (t in 0 until steps) for (k in 0 until nIn) {
            val x = pre[t][k]; if (x == 0.0) continue
            for (j in 0 until nOut) { val v = w[k * nOut + j] * x; if (v > 0) e[t][j] += v else i[t][j] += v }
        }
        val corr = ArrayList<Double>()
        for (j in 0 until nOut) {
            val ej = DoubleArray(steps) { e[it][j] }; val ij = DoubleArray(steps) { -i[it][j] }
            if (std(ej) > 0 && std(ij) > 0) corr += pearson(ej, ij)
        }
        var sum = 0.0; var count = 0
        for (t in 0 until steps) for (j in 0 until nOut) { val tot = e[t][j] - i[t][j]; if (tot > 0) { sum += abs(e[t][j] + i[t][j]) / tot; count++ } }
        return Balance(if (corr.isEmpty()) Double.NaN else corr.average(), if (count > 0) sum / count else Double.NaN)
    }

    fun lfpProxy(pre: Array<DoubleArray>, w: DoubleArray, nIn: Int, nOut: Int): DoubleArray {
        val absRow = DoubleArray(nIn) { k -> var s = 0.0; for (j in 0 until nOut) s += abs(w[k * nOut + j]); s }
        return DoubleArray(pre.size) { t -> var s = 0.0; for (k in 0 until nIn) s += pre[t][k] * absRow[k]; s }
    }

    private fun std(v: DoubleArray): Double { val m = v.average(); return sqrt(v.sumOf { (it - m) * (it - m) } / v.size) }

    // ── behaviour ─────────────────────────────────────────────────────────────────────────

    fun cowanK(setSize: Int, hit: Double, falseAlarm: Double) = setSize * (hit - falseAlarm)

    class Ez(val v: Double, val a: Double, val ter: Double)

    fun ezDiffusion(accuracy: Double, rtVariance: Double, rtMean: Double, trials: Int, s: Double = 0.1): Ez {
        var pc = accuracy
        if (pc >= 1.0) pc = 1.0 - 1.0 / (2.0 * trials)
        if (pc <= 0.5) pc = 0.5 + 1.0 / (2.0 * trials)
        val logit = ln(pc / (1.0 - pc))
        val x = logit * (logit * pc * pc - logit * pc + pc - 0.5) / max(rtVariance, 1e-12)
        val v = (if (pc > 0.5) 1.0 else -1.0) * s * Math.pow(x, 0.25)
        val a = s * s * logit / v
        val y = -v * a / (s * s)
        val mdt = (a / (2.0 * v)) * (1.0 - exp(y)) / (1.0 + exp(y))
        return Ez(v, a, rtMean - mdt)
    }

    fun cohensD(a: DoubleArray, b: DoubleArray): Double {
        if (a.size < 2 || b.size < 2) return 0.0
        val ma = a.average(); val mb = b.average()
        val va = a.sumOf { (it - ma) * (it - ma) } / (a.size - 1); val vb = b.sumOf { (it - mb) * (it - mb) } / (b.size - 1)
        val pooled = sqrt(((a.size - 1) * va + (b.size - 1) * vb) / max(1, a.size + b.size - 2))
        return if (pooled > 0) (ma - mb) / pooled else 0.0
    }
}
