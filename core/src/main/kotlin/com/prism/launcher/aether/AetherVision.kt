package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase 8's visual pathway -- AetherCortex's `core/vision_ops.py`, `core/retina.py` and
 * `core/visual_areas.py`, operation for operation (AetherPhase8Test checks it against the Python fixture).
 *
 * Maps are height x width x features, flattened row-major ((y * w + x) * f + k): the Python port's order,
 * so a population's cell k is the same cell in both. The retina turns light into midget (parvo) and parasol
 * (magno) ON/OFF ganglion-cell spikes; V1 builds simple cells from ON and OFF subregions with push-pull
 * inhibition, complex cells pooling phases, and horizontal connections along each orientation's axis; V2
 * pools orientations and detects their conjunctions; V4's shape fragments (learned by competitive Hebbian
 * learning) are found at every V2 site; IT pools V4 into large blocks, normalises the pattern against the
 * mean of experience, and learns invariance by the trace rule.
 */
object AetherVision {
    private val t = AetherTuning
    val PHASES = doubleArrayOf(0.0, 0.5 * PI, PI, 1.5 * PI)

    // ── Image operations (`core/vision_ops.py`) ──────────────────────────────────────────────────

    /** A normalised 1-D Gaussian of radius ceil(3 sigma). */
    fun gaussian1d(sigma: Double): FloatArray {
        val r = max(1, ceil(3.0 * sigma).toInt())
        val k = DoubleArray(2 * r + 1) { val x = (it - r) / sigma; exp(-0.5 * x * x) }
        val s = k.sum()
        return FloatArray(k.size) { (k[it] / s).toFloat() }
    }

    private fun sep(x: FloatArray, h: Int, w: Int, f: Int, k: FloatArray): FloatArray {
        val r = (k.size - 1) / 2
        val tmp = FloatArray(h * w * f)
        for (y in 0 until h) for (xx in 0 until w) for (c in 0 until f) {
            var s = 0f
            for (d in -r..r) { val yy = y + d; if (yy < 0 || yy >= h) continue; s += k[d + r] * x[(yy * w + xx) * f + c] }
            tmp[(y * w + xx) * f + c] = s
        }
        val out = FloatArray(h * w * f)
        for (y in 0 until h) for (xx in 0 until w) for (c in 0 until f) {
            var s = 0f
            for (d in -r..r) { val x2 = xx + d; if (x2 < 0 || x2 >= w) continue; s += k[d + r] * tmp[(y * w + x2) * f + c] }
            out[(y * w + xx) * f + c] = s
        }
        return out
    }

    /** Separable Gaussian blur, nothing beyond the edge (normalised convolution) -- `blur`. */
    fun blur(x: FloatArray, h: Int, w: Int, f: Int, sigma: Double): FloatArray {
        val k = gaussian1d(sigma)
        val num = sep(x, h, w, f, k)
        val weight = sep(FloatArray(h * w * f) { 1f }, h, w, f, k)
        return FloatArray(num.size) { num[it] / weight[it] }
    }

    /** numpy's "symmetric" reflection of index [i] into [0, n). */
    fun reflect(i0: Int, n: Int): Int {
        var i = i0
        while (i < 0 || i >= n) i = if (i < 0) -i - 1 else 2 * n - i - 1
        return i
    }

    /** Receptive fields [kernels] (k x k x fIn x fOut) at [stride] over a reflected border -- `conv`. Site i
     * centres on pixel i * stride + stride / 2. Returns (h / stride) x (w / stride) x fOut. */
    fun conv(x: FloatArray, h: Int, w: Int, fIn: Int, kernels: FloatArray, k: Int, fOut: Int, stride: Int): FloatArray {
        val sh = h / stride; val sw = w / stride; val r = (k - 1) / 2
        val out = FloatArray(sh * sw * fOut)
        for (i in 0 until sh) for (j in 0 until sw) {
            val base = (i * sw + j) * fOut
            for (dy in 0 until k) {
                val yy = reflect(i * stride + stride / 2 + dy - r, h)
                for (dx in 0 until k) {
                    val xx = reflect(j * stride + stride / 2 + dx - r, w)
                    val px = (yy * w + xx) * fIn
                    val kb = (dy * k + dx) * fIn
                    for (c in 0 until fIn) {
                        val v = x[px + c]
                        if (v == 0f) continue
                        val kr = (kb + c) * fOut
                        for (o in 0 until fOut) out[base + o] += v * kernels[kr + o]
                    }
                }
            }
        }
        return out
    }

    /** Sums over a (2 radius + 1)^2 neighbourhood of sites (zero beyond the edge), at [stride] -- `pool`. */
    fun pool(x: FloatArray, h: Int, w: Int, f: Int, radius: Int, stride: Int): FloatArray {
        val sh = h / stride; val sw = w / stride
        val out = FloatArray(sh * sw * f)
        for (i in 0 until sh) for (j in 0 until sw) {
            val base = (i * sw + j) * f
            for (dy in -radius..radius) {
                val yy = i * stride + stride / 2 + dy
                if (yy < 0 || yy >= h) continue
                for (dx in -radius..radius) {
                    val xx = j * stride + stride / 2 + dx
                    if (xx < 0 || xx >= w) continue
                    val p = (yy * w + xx) * f
                    for (c in 0 until f) out[base + c] += x[p + c]
                }
            }
        }
        return out
    }

    /** Simple-cell receptive fields from ON and OFF inputs (`on_off_bank`): k x k x 2 x (nOri * phases). */
    fun onOffBank(nOri: Int, phases: DoubleArray, size: Int, wavelength: Double, sigma: Double, aspect: Double): FloatArray {
        val nOut = nOri * phases.size
        val out = FloatArray(size * size * 2 * nOut)
        val r = (size - 1) / 2.0
        for (o in 0 until nOri) {
            val theta = PI * o / nOri
            for ((p, phase) in phases.withIndex()) {
                val g = DoubleArray(size * size)
                for (y in 0 until size) for (x in 0 until size) {
                    val xx = x - r; val yy = y - r
                    val xp = xx * cos(theta) + yy * sin(theta)
                    val yp = -xx * sin(theta) + yy * cos(theta)
                    g[y * size + x] = exp(-(xp * xp + (aspect * yp) * (aspect * yp)) / (2.0 * sigma * sigma)) * cos(2.0 * PI * xp / wavelength + phase)
                }
                var total = 0.0
                for (v in g) total += abs(v)
                val col = o * phases.size + p
                for (q in 0 until size * size) {
                    out[(q * 2 + 0) * nOut + col] = (max(g[q], 0.0) / total).toFloat()
                    out[(q * 2 + 1) * nOut + col] = (max(-g[q], 0.0) / total).toFloat()
                }
            }
        }
        return out
    }

    /** Horizontal connections between same-orientation cells along their axis (`association_field`). */
    fun associationField(nOri: Int, radius: Int, sigma: Double, power: Double): FloatArray {
        val k = 2 * radius + 1
        val out = FloatArray(k * k * nOri * nOri)
        for (o in 0 until nOri) {
            val bar = PI * o / nOri + 0.5 * PI
            val w = DoubleArray(k * k)
            for (y in 0 until k) for (x in 0 until k) {
                val dx = (x - radius).toDouble(); val dy = (y - radius).toDouble()
                val r = hypot(dx, dy)
                w[y * k + x] = if (x == radius && y == radius) 0.0 else exp(-0.5 * (r / sigma) * (r / sigma)) * abs(cos(atan2(dy, dx) - bar)).pow(power)
            }
            val s = w.sum()
            for (q in 0 until k * k) out[(q * nOri + o) * nOri + o] = (w[q] / s).toFloat()
        }
        return out
    }

    fun conjunctionPairs(nOri: Int): List<Pair<Int, Int>> {
        val q = nOri / 2; val e = nOri / 4
        return List(q) { Pair(it, it + q) } + List(nOri) { Pair(it, (it + e) % nOri) }
    }

    private fun relu(x: Float) = if (x > 0f) x else 0f

    // ── The retina (`core/retina.py`) ────────────────────────────────────────────────────────────

    class Retina(val name: String, val h: Int, val w: Int, seed: Long = 0) {
        val h2 = h / 2; val w2 = w / 2
        val n = h * w; val n2 = h2 * w2
        val midgetOn = AetherPopulations.Pop("rgc", n); val midgetOff = AetherPopulations.Pop("rgc", n)
        val parasolOn = AetherPopulations.Pop("rgc", n2); val parasolOff = AetherPopulations.Pop("rgc", n2)
        val pops = listOf(midgetOn, midgetOff, parasolOn, parasolOff)
        val mosaic: FloatArray
        val adapt = FloatArray(n * 2); val parvo = FloatArray(n)
        val fast = FloatArray(n2); val slow = FloatArray(n2)

        init {
            val u = AetherPopulations.uniform(DevStream(seed, "retina/$name"), 0, n)
            mosaic = FloatArray(n) { if (u[it] < t.retLFraction) 1f else 0f }
            reset()
        }

        fun reset(level: Float = t.retAdaptInit) {
            for (p in pops) p.reset()
            adapt.fill(level); parvo.fill(0f); fast.fill(0f); slow.fill(0f)
        }

        /** One step under [frame] (h x w x 3, 0..1); spikes land in the populations' [AetherPopulations.Pop.spikes]. */
        fun step(frame: FloatArray) {
            val dt = AetherCells.dtMs().toFloat()
            val cones = FloatArray(n * 2)
            val ka = dt / t.retAdaptTauMs
            for (q in 0 until n) {
                val r = frame[q * 3]; val g = frame[q * 3 + 1]
                val lL = t.retLr * r + (1f - t.retLr) * g
                val lM = t.retMr * r + (1f - t.retMr) * g
                adapt[q * 2] += ka * (lL - adapt[q * 2]); adapt[q * 2 + 1] += ka * (lM - adapt[q * 2 + 1])
                cones[q * 2] = lL / (lL + adapt[q * 2] + t.retSigma0)
                cones[q * 2 + 1] = lM / (lM + adapt[q * 2 + 1] + t.retSigma0)
            }
            val lum = FloatArray(n) { 0.5f * (cones[it * 2] + cones[it * 2 + 1]) }
            var centre = FloatArray(n) { mosaic[it] * cones[it * 2] + (1f - mosaic[it]) * cones[it * 2 + 1] }
            if (t.retSigmaMc > 0f) centre = blur(centre, h, w, 1, t.retSigmaMc.toDouble())
            val sur = blur(lum, h, w, 1, t.retSigmaMs.toDouble())
            val kp = dt / t.retParvoTauMs
            for (q in 0 until n) parvo[q] += kp * ((centre[q] - sur[q]) - parvo[q])
            val c = blur(lum, h, w, 1, t.retSigmaPc.toDouble()); val s = blur(lum, h, w, 1, t.retSigmaPs.toDouble())
            val kf = dt / t.retMagnoFastMs; val ks = dt / t.retMagnoSlowMs
            val hp = FloatArray(n2)
            for (i in 0 until h2) for (j in 0 until w2) {
                val q = i * w2 + j
                val b = c[(2 * i) * w + 2 * j] - s[(2 * i) * w + 2 * j]
                fast[q] += kf * (b - fast[q]); slow[q] += ks * (b - slow[q])
                val x = fast[q] - t.retMagnoSustain * slow[q]
                hp[q] = x / (t.retMagnoC50 + abs(x))
            }
            val d5 = AetherPopulations.decay(5f)
            midgetOn.step(null, null, { t.retTonic + t.retGainP * relu(parvo[it]) }, d5, d5)
            midgetOff.step(null, null, { t.retTonic + t.retGainP * relu(-parvo[it]) }, d5, d5)
            parasolOn.step(null, null, { t.retTonic + t.retGainM * relu(hp[it]) }, d5, d5)
            parasolOff.step(null, null, { t.retTonic + t.retGainM * relu(-hp[it]) }, d5, d5)
        }

        /** This step's ganglion spikes as the brain's h x w x 3 LGN frame (parvo ON, OFF, magno) -- `lgn_image`. */
        fun lgnFrame(into: FloatArray = FloatArray(n * 3)): FloatArray {
            for (y in 0 until h) for (x in 0 until w) {
                val q = y * w + x
                val m = (y / 2) * w2 + x / 2
                into[q * 3] = midgetOn.spikes[q]; into[q * 3 + 1] = midgetOff.spikes[q]
                into[q * 3 + 2] = min(parasolOn.spikes[m] + parasolOff.spikes[m], 1f)
            }
            return into
        }
    }

    // ── V1 ───────────────────────────────────────────────────────────────────────────────────────

    class V1(val name: String, height: Int, width: Int) {
        val h = height; val w = width
        val sites = height / t.v1Stride
        val nOri = t.v1Orientations
        val nPh = PHASES.size
        val nSimple = nOri * nPh
        val bank = onOffBank(nOri, PHASES, t.v1RfSize, t.v1Wavelength.toDouble(), t.v1Sigma.toDouble(), t.v1Aspect.toDouble())
        val horizontal = associationField(nOri, t.v1HorizRadius, t.v1HorizSigma.toDouble(), t.v1HorizPower.toDouble())
        val simple = AetherPopulations.Pop("stellate", sites * sites * nSimple)
        val inh = AetherPopulations.Pop("bc", sites * sites * nSimple)
        val complex = AetherPopulations.Pop("ctx", sites * sites * nOri)
        private val prevS = FloatArray(simple.n); private val prevI = FloatArray(inh.n); private val prevC = FloatArray(complex.n)

        fun reset() { simple.reset(); inh.reset(); complex.reset(); prevS.fill(0f); prevI.fill(0f); prevC.fill(0f) }

        /** One step on the LGN's parvo ON and OFF maps (h x w each). */
        fun step(on: FloatArray, off: FloatArray) {
            val x = FloatArray(h * w * 2) { if (it % 2 == 0) on[it / 2] else off[it / 2] }
            val drive = conv(x, h, w, 2, bank, t.v1RfSize, nSimple, t.v1Stride)
            val horiz = conv(prevC, sites, sites, nOri, horizontal, 2 * t.v1HorizRadius + 1, nOri, 1)
            val excS = FloatArray(simple.n); val inhS = FloatArray(simple.n); val excI = FloatArray(inh.n)
            for (q in 0 until sites * sites) for (o in 0 until nOri) for (p in 0 until nPh) {
                val k = (q * nOri + o) * nPh + p
                excS[k] = t.v1WLgn * drive[k] + t.v1WHoriz * horiz[q * nOri + o]
                inhS[k] = t.v1WPushPull * prevI[(q * nOri + o) * nPh + (p - 2 + nPh) % nPh]
                excI[k] = t.v1WLgnInh * drive[k]
            }
            val energy = FloatArray(complex.n)
            for (q in 0 until sites * sites) for (o in 0 until nOri) {
                var s = 0f
                for (p in 0 until nPh) s += prevS[(q * nOri + o) * nPh + p]
                energy[q * nOri + o] = s
            }
            val pooled = pool(energy, sites, sites, nOri, t.v1ComplexRadius, 1)
            val excC = FloatArray(complex.n) { t.v1WComplex * pooled[it] + t.v1WHorizComplex * horiz[it] }
            val dE = AetherPopulations.decay(t.v1TauExcMs); val dI = AetherPopulations.decay(t.v1TauInhMs)
            simple.step(excS, inhS, { t.v1Tonic }, dE, dI)
            inh.step(excI, null, { t.v1TonicInh }, dE, dI)
            complex.step(excC, null, { t.v1Tonic }, dE, dI)
            simple.spikes.copyInto(prevS); inh.spikes.copyInto(prevI); complex.spikes.copyInto(prevC)
        }
    }

    // ── V2 ───────────────────────────────────────────────────────────────────────────────────────

    class V2(val name: String, v1Sites: Int, val nOri: Int) {
        val sites = v1Sites / 2
        val pairs = conjunctionPairs(nOri)
        val nFeat = nOri + pairs.size
        val cells = AetherPopulations.Pop("ctx", sites * sites * nFeat)
        fun reset() = cells.reset()

        fun step(complexSpikes: FloatArray, v1Sites: Int) {
            val pooled = pool(complexSpikes, v1Sites, v1Sites, nOri, t.v2PoolRadius, 2)
            val exc = FloatArray(cells.n); val inh = FloatArray(cells.n)
            for (q in 0 until sites * sites) {
                var total = 0f
                for (o in 0 until nOri) { total += pooled[q * nOri + o]; exc[q * nFeat + o] = t.v2WPool * pooled[q * nOri + o] }
                for ((j, pr) in pairs.withIndex()) {
                    exc[q * nFeat + nOri + j] = t.v2WConj * (pooled[q * nOri + pr.first] + pooled[q * nOri + pr.second])
                    inh[q * nFeat + nOri + j] = t.v2WFfi * total
                }
            }
            cells.step(exc, inh, { t.v2Tonic }, AetherPopulations.decay(t.visTauExcMs), AetherPopulations.decay(t.visTauInhMs))
        }
    }

    // ── V4 ───────────────────────────────────────────────────────────────────────────────────────

    class V4(val name: String, v2Sites: Int, val nIn: Int, seed: Long = 0) {
        val sites = v2Sites
        val nFeat = t.v4Features
        val dim = 9 * nIn
        /** Fragments [dim][nFeat], each column summing to 1. */
        val w: FloatArray
        val cells = AetherPopulations.Pop("ctx", sites * sites * nFeat)
        val inh = AetherPopulations.Pop("bc", sites * sites)
        private val prevCells = FloatArray(cells.n); private val prevInh = FloatArray(inh.n)
        private val trace = FloatArray(sites * sites * nIn)

        init {
            val u = AetherPopulations.uniform(DevStream(seed, "v4/$name"), 0, dim * nFeat)
            w = FloatArray(dim * nFeat)
            for (k in 0 until nFeat) {
                var s = 0.0
                for (i in 0 until dim) s += u[i * nFeat + k]
                for (i in 0 until dim) w[i * nFeat + k] = (u[i * nFeat + k] / s).toFloat()
            }
        }

        fun reset() { cells.reset(); inh.reset(); prevCells.fill(0f); prevInh.fill(0f); trace.fill(0f) }
        /** A pass begins (as the Python's `run` does): the last pass's spikes and input trace are gone, the membranes stay. */
        fun beginPresentation() { prevCells.fill(0f); prevInh.fill(0f); trace.fill(0f) }

        /** Site i's 3 x 3 patch of V2 (zero beyond the edge) weighted by each fragment. */
        private fun drive(x: FloatArray): FloatArray {
            val out = FloatArray(sites * sites * nFeat)
            for (i in 0 until sites) for (j in 0 until sites) {
                val base = (i * sites + j) * nFeat
                for (dy in 0 until 3) { val yy = i + dy - 1; if (yy < 0 || yy >= sites) continue
                    for (dx in 0 until 3) { val xx = j + dx - 1; if (xx < 0 || xx >= sites) continue
                        val px = (yy * sites + xx) * nIn
                        val kb = (dy * 3 + dx) * nIn
                        for (c in 0 until nIn) { val v = x[px + c]; if (v == 0f) continue
                            val kr = (kb + c) * nFeat
                            for (o in 0 until nFeat) out[base + o] += v * w[kr + o] } } }
            }
            return out
        }

        fun step(v2: FloatArray) {
            val d = AetherPopulations.decay(t.visTauExcMs)
            for (k in trace.indices) trace[k] = trace[k] * d + v2[k]
            val siteMean = FloatArray(sites * sites) { q -> var s = 0f; for (c in 0 until nIn) s += trace[q * nIn + c]; s / nIn }
            val mean = FloatArray(sites * sites)
            for (i in 0 until sites) for (j in 0 until sites) {
                var s = 0f
                for (dy in -1..1) for (dx in -1..1) { val yy = i + dy; val xx = j + dx
                    if (yy in 0 until sites && xx in 0 until sites) s += siteMean[yy * sites + xx] }
                mean[i * sites + j] = s / 9f
            }
            val raw = drive(trace)
            for (k in raw.indices) raw[k] = raw[k] / (mean[k / nFeat] + t.v4Sigma)
            // Each V4 cell takes the best match among its subunits over neighbouring sites (position tolerance).
            val pr = t.v4PoolRadius
            val match = if (pr <= 0) raw else FloatArray(raw.size) { k ->
                val q = k / nFeat; val f = k % nFeat; val i = q / sites; val j = q % sites
                var m = Float.NEGATIVE_INFINITY
                for (dy in -pr..pr) for (dx in -pr..pr) { val y = i + dy; val x = j + dx
                    if (y in 0 until sites && x in 0 until sites) m = max(m, raw[(y * sites + x) * nFeat + f]) }
                m }
            val direct = FloatArray(cells.n) { k -> t.v4WIn * relu(match[k] - t.v4Ffi) }
            val inhCells = FloatArray(cells.n) { k -> t.v4WInh * prevInh[k / nFeat] }
            val siteSum = FloatArray(inh.n) { q -> var s = 0f; for (o in 0 until nFeat) s += prevCells[q * nFeat + o]; t.v4WEI * s }
            val dE = AetherPopulations.decay(t.visTauExcMs); val dI = AetherPopulations.decay(t.visTauInhMs)
            cells.step(null, inhCells, { t.v4Tonic + direct[it] }, dE, dI)
            inh.step(siteSum, null, { 0f }, dE, dI)
            cells.spikes.copyInto(prevCells); inh.spikes.copyInto(prevInh)
        }

        /** Receptive-field patches [sites^2][dim] of V2 rates (`patches`, one image). */
        fun patches(v2Rates: FloatArray): Array<FloatArray> = Array(sites * sites) { q ->
            val i = q / sites; val j = q % sites
            FloatArray(dim) { e -> val c = e % nIn; val p = e / nIn; val yy = i + p / 3 - 1; val xx = j + p % 3 - 1
                if (yy in 0 until sites && xx in 0 until sites) v2Rates[(yy * sites + xx) * nIn + c] else 0f }
        }

        /** Competitive Hebbian learning on patches (`develop`). */
        fun develop(patches: Array<FloatArray>, rate: Float = t.v4LearningRate) {
            val rows = patches.filter { r -> r.sum() > 0f }.map { r -> val s = r.sum() + 1e-6f; FloatArray(dim) { r[it] / s } }
            if (rows.isEmpty()) return
            val dw = FloatArray(dim * nFeat); val ySum = FloatArray(nFeat)
            for (x in rows) {
                val sim = FloatArray(nFeat)
                for (i in 0 until dim) { val v = x[i]; if (v == 0f) continue; for (k in 0 until nFeat) sim[k] += v * w[i * nFeat + k] }
                val top = topK(sim, t.v4Winners)
                var mx = Float.NEGATIVE_INFINITY
                for (v in sim) mx = max(mx, v)
                val y = FloatArray(nFeat)
                for (k in top) y[k] = sim[k] / (mx + 1e-9f)
                for (k in 0 until nFeat) { if (y[k] == 0f) continue; ySum[k] += y[k]; for (i in 0 until dim) dw[i * nFeat + k] += x[i] * y[k] }
            }
            val nRows = rows.size.toFloat()
            for (k in 0 until nFeat) {
                var s = 0f
                for (i in 0 until dim) {
                    val q = i * nFeat + k
                    w[q] = relu(w[q] + rate * (dw[q] - w[q] * ySum[k]) / nRows); s += w[q]
                }
                for (i in 0 until dim) w[i * nFeat + k] /= (s + 1e-9f)
            }
        }
    }

    /** Indices of the [k] largest values, largest first; ties to the lower index (TensorFlow's `top_k`). */
    fun topK(x: FloatArray, k: Int): IntArray =
        x.indices.sortedWith(compareByDescending<Int> { x[it] }.thenBy { it }).take(min(k, x.size)).toIntArray()

    // ── IT ───────────────────────────────────────────────────────────────────────────────────────

    class IT(val name: String, val v4Sites: Int, val nV4: Int, val n: Int, seed: Long = 0) {
        val grid = max(1, v4Sites / t.itPoolSites)
        val nIn = grid * grid * nV4
        /** Weights [nIn][n], each column of unit length. */
        val w: FloatArray
        val mean = FloatArray(nIn) { (1.0 / sqrt(nIn.toDouble())).toFloat() }
        val cells = AetherPopulations.Pop("ctx", n)
        val inh = AetherPopulations.Pop("bc", t.itInhCells)
        val trace = FloatArray(n)
        var learning = false
        private val prevCells = FloatArray(n); private val prevInh = FloatArray(inh.n)
        private val inTrace = FloatArray(nIn)
        private val sumX = FloatArray(nIn); private val sumY = FloatArray(n)
        private var steps = 0

        init {
            val u = AetherPopulations.uniform(DevStream(seed, "it/$name"), 0, nIn * n)
            w = FloatArray(nIn * n) { u[it] - 0.5f }
            for (k in 0 until n) {
                var s = 0.0
                for (i in 0 until nIn) s += (w[i * n + k] * w[i * n + k]).toDouble()
                val norm = sqrt(s).toFloat()
                for (i in 0 until nIn) w[i * n + k] /= norm
            }
        }

        fun persisted(): List<FloatArray> = listOf(w, mean)
        /** A presentation begins (as the Python's `run` does): the last one's spikes and input trace are gone. */
        fun beginPresentation() { prevCells.fill(0f); prevInh.fill(0f); inTrace.fill(0f); sumX.fill(0f); sumY.fill(0f); steps = 0 }
        fun reset(clearTrace: Boolean = true) {
            cells.reset(); inh.reset(); prevCells.fill(0f); prevInh.fill(0f); inTrace.fill(0f)
            sumX.fill(0f); sumY.fill(0f); steps = 0
            if (clearTrace) trace.fill(0f)
        }

        /** V4 (sites x sites x nV4) summed over each block of sites. */
        fun input(v4: FloatArray): FloatArray {
            val k = v4Sites / grid
            val x = FloatArray(nIn)
            for (gi in 0 until grid) for (gj in 0 until grid) for (a in 0 until k) for (b in 0 until k) {
                val p = ((gi * k + a) * v4Sites + gj * k + b) * nV4
                val o = (gi * grid + gj) * nV4
                for (f in 0 until nV4) x[o + f] += v4[p + f]
            }
            return x
        }

        /** The input's distinctive pattern (unit length) and its strength (`pattern`). */
        fun pattern(x: FloatArray): Pair<FloatArray, Float> {
            var s = 0f
            for (v in x) s += v * v
            val norm = sqrt(s)
            val c = FloatArray(nIn) { x[it] / (norm + 1e-9f) - mean[it] }
            var s2 = 0f
            for (v in c) s2 += v * v
            val cn = sqrt(s2) + 1e-9f
            for (i in c.indices) c[i] /= cn
            return Pair(c, norm / (norm + t.itSigma))
        }

        fun step(v4: FloatArray) {
            val x = input(v4)
            val d = AetherPopulations.decay(t.visTauExcMs)
            for (i in 0 until nIn) inTrace[i] = inTrace[i] * d + x[i]
            val (c, strength) = pattern(inTrace)
            val direct = FloatArray(n)
            for (k in 0 until n) {
                var m = 0f
                for (i in 0 until nIn) m += c[i] * w[i * n + k]
                direct[k] = t.itWIn * strength * relu(m - t.itTheta)
            }
            var inhMean = 0f
            for (v in prevInh) inhMean += v
            inhMean /= prevInh.size
            var cellSum = 0f
            for (v in prevCells) cellSum += v
            val dE = AetherPopulations.decay(t.visTauExcMs); val dI = AetherPopulations.decay(t.visTauInhMs)
            val inhIn = FloatArray(n) { t.itWInh * inhMean }
            cells.step(null, inhIn, { t.itTonic + direct[it] }, dE, dI)
            inh.step(FloatArray(inh.n) { t.itWEI * cellSum }, null, { 0f }, dE, dI)
            cells.spikes.copyInto(prevCells); inh.spikes.copyInto(prevInh)
            for (i in 0 until nIn) sumX[i] += x[i]
            for (k in 0 until n) sumY[k] += cells.spikes[k]
            steps++
        }

        /** The end of a presentation: while learning, the trace rule (`_trace_rule`). */
        fun endPresentation() {
            if (learning && steps > 0) traceRule(FloatArray(nIn) { sumX[it] / steps }, FloatArray(n) { sumY[it] / steps })
            sumX.fill(0f); sumY.fill(0f); steps = 0
        }

        fun traceRule(x: FloatArray, y0: FloatArray) {
            val active = if (x.sum() > 0f) 1f else 0f
            val top = topK(y0, min(t.itWinners, n))
            var mx = Float.NEGATIVE_INFINITY
            for (v in y0) mx = max(mx, v)
            val y = FloatArray(n)
            for (k in top) y[k] = active * y0[k] / (mx + 1e-9f)
            for (k in 0 until n) trace[k] = (1f - t.itTraceEta) * y[k] + t.itTraceEta * trace[k]
            val (c, _) = pattern(x)
            for (k in 0 until n) {
                var s = 0f
                for (i in 0 until nIn) { val q = i * n + k; w[q] += t.itLearningRate * (c[i] * trace[k] - w[q] * trace[k]); s += w[q] * w[q] }
                val norm = sqrt(s) + 1e-9f
                for (i in 0 until nIn) w[i * n + k] /= norm
            }
            var s = 0f
            for (v in x) s += v * v
            val norm = sqrt(s) + 1e-9f
            val nActive = active
            for (i in 0 until nIn) {
                val target = x[i] / norm * active / max(nActive, 1f)
                mean[i] += t.itMeanRate * min(nActive, 1f) * (target - mean[i])
            }
        }
    }
}
