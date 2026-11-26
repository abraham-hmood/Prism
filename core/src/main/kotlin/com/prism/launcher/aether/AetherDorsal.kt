package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/**
 * The dorsal stream and overt attention (Phase 8) -- AetherCortex's `core/dorsal.py`, operation for
 * operation (AetherPhase8Test checks it against the Python fixture).
 *
 * Motion: Reichardt correlation detectors on the magnocellular map (signed, summed over subunits, then
 * rectified) -> MT (pooled, motion-opponent) -> MSTd's optic-flow templates. Priority: per-feature
 * centre-surround conspicuity normalised by Itti & Koch's N(.); LIP's priority map with local excitation,
 * global inhibition and inhibition of return; FEF; the superior colliculus's buildup cells against the
 * rostral fixation cells, burst cells, and a saccade to the burst's population vector.
 */
object AetherDorsal {
    private val t = AetherTuning
    private fun relu(x: Float) = if (x > 0f) x else 0f

    fun directionOffsets(nDir: Int, distance: Int): List<Pair<Int, Int>> = List(nDir) { d ->
        val a = 2.0 * PI * d / nDir
        Pair(round(-distance * sin(a)).toInt(), round(distance * cos(a)).toInt())
    }

    /** [x] (h x w) read at (r + dr, c + dc) over a reflected border (`shift`). */
    fun shifted(x: FloatArray, h: Int, w: Int, dr: Int, dc: Int): FloatArray =
        FloatArray(h * w) { q -> val r = q / w; val c = q % w; x[AetherVision.reflect(r + dr, h) * w + AetherVision.reflect(c + dc, w)] }

    /** MSTd's templates (sites x sites x nDir x templates): expansion, contraction, the rotations, translations. */
    fun flowTemplates(sites: Int, nDir: Int): FloatArray {
        val nT = 4 + nDir
        val out = FloatArray(sites * sites * nDir * nT)
        val c = (sites - 1) / 2.0
        for (k in 0 until nT) {
            var total = 0.0
            val vals = DoubleArray(sites * sites * nDir)
            for (i in 0 until sites) for (j in 0 until sites) {
                val dx = j - c; val dy = -(i - c)
                val radial = atan2(dy, dx)
                val e = when (k) { 0 -> radial; 1 -> radial + PI; 2 -> radial + 0.5 * PI; 3 -> radial - 0.5 * PI; else -> 2.0 * PI * (k - 4) / nDir }
                val centre = hypot(dx, dy) < 0.5
                for (d in 0 until nDir) {
                    val m = max(cos(2.0 * PI * d / nDir - e), 0.0)
                    var wv = m * m
                    if (k < 4 && centre) wv = 0.0
                    vals[(i * sites + j) * nDir + d] = wv; total += wv
                }
            }
            for (q in vals.indices) out[q * nT + k] = (vals[q] / total).toFloat()
        }
        return out
    }

    class MotionStream(val name: String, val h: Int, val w: Int) {
        val nDir = t.mtDirections
        val dsSites = h / 2
        val mtSites = dsSites / 2
        val offsets = directionOffsets(nDir, t.dsDistance)
        val templates = flowTemplates(mtSites, nDir)
        val nMst = 4 + nDir
        val ds = AetherPopulations.Pop("stellate", dsSites * dsSites * nDir)
        val mt = AetherPopulations.Pop("ctx", mtSites * mtSites * nDir)
        val mst = AetherPopulations.Pop("ctx", nMst)
        val fast = FloatArray(h * w); val slow = FloatArray(h * w)
        private val prevDs = FloatArray(ds.n); private val prevMt = FloatArray(mt.n)

        fun reset() { ds.reset(); mt.reset(); mst.reset(); fast.fill(0f); slow.fill(0f); prevDs.fill(0f); prevMt.fill(0f) }

        /** One step on the magnocellular spikes (h x w). */
        fun step(magno: FloatArray) {
            val dt = AetherCells.dtMs().toFloat()
            val scale = 1000f / dt / t.dsRefHz
            val kf = dt / t.dsFastMs; val ks = dt / t.dsSlowMs
            for (q in 0 until h * w) { val x = magno[q] * scale; fast[q] += kf * (x - fast[q]); slow[q] += ks * (x - slow[q]) }
            val corr = FloatArray(h * w * nDir)
            for ((d, off) in offsets.withIndex()) {
                val sf = shifted(fast, h, w, off.first, off.second); val ss = shifted(slow, h, w, off.first, off.second)
                for (q in 0 until h * w) corr[q * nDir + d] = slow[q] * sf[q] - fast[q] * ss[q]
            }
            val pooledCorr = AetherVision.pool(corr, h, w, nDir, t.dsPoolRadius, 2)
            val dsIn = FloatArray(ds.n) { t.dsW * relu(pooledCorr[it]) }
            val pooled = AetherVision.pool(prevDs, dsSites, dsSites, nDir, t.mtPoolRadius, 2)
            val mtExc = FloatArray(mt.n) { t.mtW * pooled[it] }
            val mtInh = FloatArray(mt.n) { k -> val q = k / nDir; val d = k % nDir; t.mtWOpponent * pooled[q * nDir + (d - nDir / 2 + nDir) % nDir] }
            val flow = FloatArray(nMst)
            for (q in prevMt.indices) { val v = prevMt[q]; if (v == 0f) continue; for (k in 0 until nMst) flow[k] += v * templates[q * nMst + k] }
            val anti = flow.average().toFloat()
            val dE = AetherPopulations.decay(t.visTauExcMs); val dI = AetherPopulations.decay(t.visTauInhMs)
            ds.step(dsIn, null, { t.dsTonic }, dE, dI)
            mt.step(mtExc, mtInh, { t.mtTonic }, dE, dI)
            mst.step(FloatArray(nMst) { t.mstW * flow[it] }, FloatArray(nMst) { t.mstWInh * anti }, { t.mtTonic }, dE, dI)
            ds.spikes.copyInto(prevDs); mt.spikes.copyInto(prevMt)
        }
    }

    // ── Priority and saccades ────────────────────────────────────────────────────────────────────

    /** Itti & Koch's N(.) on a sites x sites x f map, each feature on its own (`normalise_map`). */
    fun normaliseMap(x: FloatArray, s: Int, f: Int, floor: Float = t.ppcFloor): FloatArray {
        val out = FloatArray(x.size)
        for (c in 0 until f) {
            var peak = Float.NEGATIVE_INFINITY
            for (q in 0 until s * s) peak = max(peak, x[q * f + c])
            val scale = max(peak, floor)
            var count = 0f; var sum = 0f
            for (i in 0 until s) for (j in 0 until s) {
                val v = x[(i * s + j) * f + c]
                var local = Float.NEGATIVE_INFINITY
                for (dy in -1..1) for (dx in -1..1) { val y = i + dy; val xx = j + dx
                    if (y in 0 until s && xx in 0 until s) local = max(local, x[(y * s + xx) * f + c]) }
                if (v >= local && v > t.ppcLocalMax * peak && v < peak) { count += 1f; sum += v }
            }
            val others = sum / max(count, 1f)
            val wgt = ((peak - others) / scale).let { it * it }
            for (q in 0 until s * s) out[q * f + c] = x[q * f + c] / scale * wgt
        }
        return out
    }

    private fun centreSurround(x: FloatArray, s: Int, f: Int): FloatArray {
        val b = AetherVision.blur(x, s, s, f, t.ppcSurroundSigma.toDouble())
        return FloatArray(x.size) { relu(x[it] - t.ppcSurroundWeight * b[it]) }
    }

    private fun avgPool(x: FloatArray, h: Int, f: Int, k: Int): FloatArray {
        val s = h / k
        val out = FloatArray(s * s * f)
        for (i in 0 until s) for (j in 0 until s) for (c in 0 until f) {
            var sum = 0f
            for (a in 0 until k) for (b in 0 until k) sum += x[((i * k + a) * h + j * k + b) * f + c]
            out[(i * s + j) * f + c] = sum / (k * k)
        }
        return out
    }

    /** The conspicuity maps (sites x sites x 3: luminance, orientation, motion) from rates in Hz: on/off
     * (h x h), complex (s1 x s1 x ori), mt (m x m x dir, or null) -- `conspicuity`. */
    fun conspicuity(on: FloatArray, off: FloatArray, h: Int, complex: FloatArray, s1: Int, nOri: Int,
                    mt: FloatArray?, m: Int, nDir: Int, sites: Int): FloatArray {
        val lum = avgPool(FloatArray(h * h) { on[it] + off[it] }, h, 1, h / sites)
        val lumN = normaliseMap(centreSurround(lum, sites, 1), sites, 1)
        val ori = avgPool(complex, s1, nOri, s1 / sites)
        val oriN = normaliseMap(centreSurround(ori, sites, nOri), sites, nOri)
        val motN = if (mt == null) null else normaliseMap(centreSurround(avgPool(mt, m, nDir, m / sites), sites, nDir), sites, nDir, t.ppcFloorMotion)
        val out = FloatArray(sites * sites * 3)
        for (q in 0 until sites * sites) {
            out[q * 3] = lumN[q]
            var so = 0f
            for (c in 0 until nOri) so += oriN[q * nOri + c]
            out[q * 3 + 1] = so
            var sm = 0f
            if (motN != null) for (c in 0 until nDir) sm += motN[q * nDir + c]
            out[q * 3 + 2] = sm
        }
        return out
    }

    class Oculomotor(val name: String, val sites: Int) {
        val n = sites * sites
        val order = listOf("lip", "inh", "fef", "buildup", "fix", "burst")
        val types = mapOf("lip" to "ctx", "inh" to "bc", "fef" to "ctx", "buildup" to "ctx", "fix" to "ctx", "burst" to "stellate")
        val sizes = mapOf("lip" to n, "inh" to t.lipInhCells, "fef" to n, "buildup" to n, "fix" to t.collFixCells, "burst" to n)
        val pops = order.associateWith { AetherPopulations.Pop(types.getValue(it), sizes.getValue(it)) }
        private val prev = order.associateWith { FloatArray(sizes.getValue(it)) }
        val ior = FloatArray(n); val count = FloatArray(n)
        var since = 1e6f
        val goal = floatArrayOf(t.ppcGainLum, t.ppcGainOrient, t.ppcGainMotion)
        val local: FloatArray
        val r: Int
        private val bump = FloatArray(n * n)
        val saccades = ArrayList<Pair<Int, Int>>()
        var lastLip: Array<FloatArray> = emptyArray(); var lastBurst: Array<FloatArray> = emptyArray()

        init {
            val g = AetherVision.gaussian1d(t.lipLocalSigma.toDouble())
            r = (g.size - 1) / 2
            local = FloatArray(g.size * g.size) { g[it / g.size] * g[it % g.size] }
            for (a in 0 until n) for (b in 0 until n) {
                val dr = (a / sites - b / sites).toDouble(); val dc = (a % sites - b % sites).toDouble()
                bump[a * n + b] = exp(-0.5 * (dr * dr + dc * dc) / (t.collIorSigma * t.collIorSigma)).toFloat()
            }
        }

        fun reset() { for (p in pops.values) p.reset(); for (a in prev.values) a.fill(0f); ior.fill(0f); count.fill(0f); since = 1e6f; saccades.clear() }

        private fun smooth(x: FloatArray): FloatArray {
            val k = 2 * r + 1
            return FloatArray(n) { q -> val i = q / sites; val j = q % sites; var s = 0f
                for (dy in 0 until k) for (dx in 0 until k) { val y = i + dy - r; val xx = j + dx - r
                    if (y in 0 until sites && xx in 0 until sites) s += local[dy * k + dx] * x[y * sites + xx] }
                s }
        }

        /** One step under conspicuity [maps] (sites x sites x 3); returns the saccade's site, or -1. */
        fun step(maps: FloatArray): Int {
            // Inhibition of return lowers the priority of where the eyes have been; LIP normalises to the peak.
            val prio = FloatArray(n) { q -> (maps[q * 3] * goal[0] + maps[q * 3 + 1] * goal[1] + maps[q * 3 + 2] * goal[2]) * (1f - t.lipIorDepth * ior[q]) }
            var pk = Float.NEGATIVE_INFINITY
            for (v in prio) pk = max(pk, v)
            val norm = max(pk, t.lipPriorityFloor)
            for (q in 0 until n) prio[q] /= norm
            val P = prev
            val neighbours = smooth(P.getValue("lip"))
            val hold = if (since < t.collDeadTimeMs / AetherCells.dtMs().toFloat()) 1f else 0f
            fun mean(a: FloatArray) = a.sum() / a.size
            val lipPrev = P.getValue("lip"); val buildPrev = P.getValue("buildup")
            val inhMean = mean(P.getValue("inh")); val buildMean = mean(buildPrev); val fixMean = mean(P.getValue("fix"))
            val lipSum = lipPrev.sum(); val buildSum = buildPrev.sum()
            val dI = AetherPopulations.decay(t.visTauInhMs); val dE = AetherPopulations.decay(t.visTauExcMs)
            val dB = AetherPopulations.decay(t.collTauBuildupMs)
            val pl = pops.getValue("lip"); val pi = pops.getValue("inh"); val pf = pops.getValue("fef")
            val pb = pops.getValue("buildup"); val px = pops.getValue("fix"); val pu = pops.getValue("burst")
            val fefPrev = P.getValue("fef")
            pl.step(FloatArray(n) { t.lipWLocal * neighbours[it] }, FloatArray(n) { t.lipWInh * inhMean + t.lipWIor * ior[it] },
                { t.lipTonic + t.lipWIn * prio[it] }, dE, dI)
            pi.step(FloatArray(pi.n) { t.lipWEI * lipSum }, null, { 0f }, dE, dI)
            pf.step(FloatArray(n) { t.fefWLip * lipPrev[it] }, null, { t.fefTonic }, dE, dI)
            pb.step(FloatArray(n) { t.collWFef * fefPrev[it] }, FloatArray(n) { t.collWBuildupInh * buildMean }, { t.collTonic }, dB, dI)
            px.step(null, FloatArray(px.n) { t.collWBuildupFix * buildSum }, { t.collFixTonic + t.collFixHold * hold }, dE, dI)
            pu.step(FloatArray(n) { t.collWBuildupBurst * buildPrev[it] }, FloatArray(n) { t.collWFixBurst * fixMean }, { t.collTonic }, dE, dI)
            for (p in order) pops.getValue(p).spikes.copyInto(prev.getValue(p))
            for (q in 0 until n) count[q] += pu.spikes[q]
            val fired = count.sum() >= t.collBurstSpikes
            val sm = smooth(count)
            var site = 0
            for (q in 1 until n) if (sm[q] > sm[site]) site = q
            val dIor = AetherPopulations.decay(t.collIorTauMs)
            for (q in 0 until n) ior[q] = min(ior[q] * dIor + (if (fired) bump[site * n + q] else 0f), 1f)
            if (fired) {
                for (p in listOf("buildup", "burst", "fef")) {
                    val pop = pops.getValue(p)
                    pop.v.fill(pop.cell[2]); pop.w.fill(0f); pop.refr.fill(0f); pop.exc.fill(0f); pop.inh.fill(0f)
                }
                count.fill(0f)
                since = 0f
                return site
            }
            since += 1f
            return -1
        }

        /** [maps] held for [steps]; returns the saccades made: (step, site). */
        fun run(maps: FloatArray, steps: Int): List<Pair<Int, Int>> {
            val made = ArrayList<Pair<Int, Int>>()
            val lip = Array(steps) { FloatArray(n) }; val burst = Array(steps) { FloatArray(n) }
            for (s in 0 until steps) {
                val site = step(maps)
                pops.getValue("lip").spikes.copyInto(lip[s])
                // The burst cells' spikes this step (before any reset the saccade made).
                prev.getValue("burst").copyInto(burst[s])
                if (site >= 0) made.add(Pair(s, site))
            }
            lastLip = lip; lastBurst = burst
            saccades.addAll(made)
            return made
        }

        fun siteToPixel(site: Int, size: Int): Pair<Float, Float> {
            val k = size.toFloat() / sites
            return Pair((site / sites + 0.5f) * k, (site % sites + 0.5f) * k)
        }
    }
}
