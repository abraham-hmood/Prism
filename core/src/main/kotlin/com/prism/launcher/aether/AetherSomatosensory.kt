package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Touch and proprioception (Phase 8) -- AetherCortex's `core/somatosensory.py`, operation for operation
 * (AetherPhase8Test checks it against the Python fixture).
 *
 * A simulated body (skin strips in the homunculus's order with human innervation densities; joints with
 * agonist and antagonist muscles) feeds SA1, RA1 and Pacinian afferents and muscle spindles (Ia, II) and
 * tendon organs (Ib); the dorsal column nuclei sharpen the cutaneous lines with surround inhibition; the
 * VPL/VPM relay (the Phase 6 thalamic nucleus) carries them to S1, where area 3b pools its own position
 * with a surround, area 1 pools 3b (and RA) more widely, area 2 more widely still, and area 3a's cells
 * self-organise over the spindle patterns of motor babbling into a map of joint angle.
 */
object AetherSomatosensory {
    private val t = AetherTuning

    /** Homunculus order (medial to lateral): name, length (cm), afferents per cm. */
    val REGIONS = listOf(
        Triple("toes", 4.0, 4.0), Triple("feet", 20.0, 2.5), Triple("legs", 80.0, 0.8), Triple("hip", 30.0, 0.8),
        Triple("back", 50.0, 1.0), Triple("abs", 40.0, 1.0), Triple("chest", 30.0, 1.0), Triple("neck", 10.0, 1.5),
        Triple("shoulders", 15.0, 1.0), Triple("arms", 60.0, 1.0), Triple("hand", 10.0, 5.0), Triple("fingers", 8.0, 15.0),
        Triple("face", 15.0, 4.0), Triple("lips", 5.0, 12.0))
    /** Joint name and range (degrees). */
    val JOINTS = listOf(Triple("neck", -60.0, 60.0), Triple("shoulder", -30.0, 150.0), Triple("elbow", 0.0, 145.0),
        Triple("wrist", -70.0, 70.0), Triple("fingers", 0.0, 90.0), Triple("hip", -20.0, 110.0), Triple("knee", 0.0, 140.0),
        Triple("ankle", -40.0, 30.0))

    /** A contact on the skin: [region], [pos] along it (cm), [depth] (mm), optional vibration, on/off (ms). */
    data class Contact(val region: String, val pos: Double, val depth: Double, val vibration: Double = 0.0, val freq: Double = 0.0,
                       val on: Double = 0.0, val off: Double? = null)

    class Body {
        val regions = REGIONS.map { it.first }
        val pos: DoubleArray; val region: IntArray; val sigma: DoubleArray
        val n: Int
        val joints = JOINTS.map { it.first }
        val ranges = JOINTS.map { doubleArrayOf(it.second, it.third) }

        init {
            val p = ArrayList<Double>(); val r = ArrayList<Int>(); val s = ArrayList<Double>()
            for ((k, reg) in REGIONS.withIndex()) {
                val count = max(2, pyRound(reg.second * reg.third))
                val spacing = reg.second / count
                for (i in 0 until count) { p.add((i + 0.5) * spacing); r.add(k); s.add(t.somaRfSpacing * spacing) }
            }
            pos = p.toDoubleArray(); region = r.toIntArray(); sigma = s.toDoubleArray(); n = pos.size
        }

        /** Indentation [steps][n] at each afferent's field and the Pacinian channel's [steps][n] (`indentation`). */
        fun indentation(contacts: List<Contact>, steps: Int, dtMs: Double): Pair<Array<DoubleArray>, Array<DoubleArray>> {
            val sa = Array(steps) { DoubleArray(n) }; val pc = Array(steps) { DoubleArray(n) }
            for (c in contacts) {
                val k = regions.indexOf(c.region)
                val off = c.off ?: (steps * dtMs)
                for (ts in 0 until steps) {
                    val tt = ts * dtMs
                    val env = ((tt - c.on) / t.somaRampMs).coerceIn(0.0, 1.0) * ((off - tt) / t.somaRampMs).coerceIn(0.0, 1.0)
                    val depth = c.depth * env
                    val vib = c.vibration * env * sin(2.0 * PI * c.freq * tt / 1000.0)
                    for (i in 0 until n) {
                        if (region[i] != k) continue
                        val d = pos[i] - c.pos
                        sa[ts][i] += depth * exp(-0.5 * (d / sigma[i]) * (d / sigma[i]))
                        pc[ts][i] += (depth + vib) * exp(-0.5 * (d / t.somaPcRfCm) * (d / t.somaPcRfCm))
                    }
                }
            }
            return Pair(sa, pc)
        }

        /** Muscle lengths, velocities and forces [steps][J*2] (agonist, antagonist) from angles [steps][J] (`muscles`). */
        fun muscles(angles: Array<DoubleArray>, loads: Array<DoubleArray>? = null): Triple<Array<DoubleArray>, Array<DoubleArray>, Array<DoubleArray>> {
            val j = joints.size
            val length = Array(angles.size) { s -> DoubleArray(2 * j) { q -> val jn = q / 2
                val mid = 0.5 * (ranges[jn][0] + ranges[jn][1]); val half = 0.5 * (ranges[jn][1] - ranges[jn][0])
                val x = (angles[s][jn] - mid) / half
                (if (q % 2 == 0) -x else x) * t.somaMuscleStretch } }
            val dt = AetherCells.dtMs()
            val vel = Array(angles.size) { s -> DoubleArray(2 * j) { q -> if (s == 0) 0.0 else (length[s][q] - length[s - 1][q]) * (1000.0 / dt) } }
            val force = Array(angles.size) { s -> DoubleArray(2 * j) { q -> val l = loads?.get(s)?.get(q / 2) ?: 0.0; if (q % 2 == 0) max(l, 0.0) else max(-l, 0.0) } }
            return Triple(length, vel, force)
        }
    }

    /** Python's round-half-to-even, for the afferent counts. */
    fun pyRound(x: Double): Int = Math.rint(x).toInt()

    /** Currents (pA) onto each afferent class (`receptor_drive`). */
    fun receptorDrive(sa: Array<DoubleArray>, pc: Array<DoubleArray>, length: Array<DoubleArray>, vel: Array<DoubleArray>,
                      force: Array<DoubleArray>): Map<String, Array<FloatArray>> {
        val dt = AetherCells.dtMs()
        val steps = sa.size; val n = sa[0].size
        fun f(x: Double) = max(x, 0.0).toFloat()
        val sa1 = Array(steps) { s -> FloatArray(n) { i -> val d = if (s == 0) 0.0 else (sa[s][i] - sa[s - 1][i]) * (1000.0 / dt)
            f(t.somaSaGain * sa[s][i] + t.somaSaDyn * max(d, 0.0)) } }
        val ra1 = Array(steps) { s -> FloatArray(n) { i -> val d = if (s == 0) 0.0 else (sa[s][i] - sa[s - 1][i]) * (1000.0 / dt)
            f(t.somaRaGain * abs(d)) } }
        val pcd = Array(steps) { s -> FloatArray(n) { i -> val a = if (s < 2) 0.0 else (pc[s][i] - 2.0 * pc[s - 1][i] + pc[s - 2][i]) * (1000.0 / dt) * (1000.0 / dt)
            val raw = t.somaPcGain * abs(a); f(t.somaPcMax * raw / (t.somaPcMax + raw)) } }
        val m = length[0].size
        val ia = Array(steps) { s -> FloatArray(m) { q -> val v = vel[s][q]
            f(t.somaIaBase + t.somaIaLen * length[s][q] + t.somaIaVel * Math.signum(v) * sqrt(abs(v))) } }
        val ii = Array(steps) { s -> FloatArray(m) { q -> f(t.somaIiBase + t.somaIiLen * length[s][q]) } }
        val ib = Array(steps) { s -> FloatArray(m) { q -> f(t.somaIbGain * force[s][q]) } }
        return mapOf("sa1" to sa1, "ra1" to ra1, "pc" to pcd, "ia" to ia, "ii" to ii, "ib" to ib)
    }

    class Somatosensory(val name: String, val body: Body = Body(), seed: Long = 0) {
        val n = body.n
        val nJoints = body.joints.size
        val per = t.soma3APerJoint
        val types = mapOf("sa1" to "rgc", "ra1" to "rgc", "pc" to "rgc", "ia" to "rgc", "ii" to "rgc", "ib" to "rgc", "dcn" to "stellate",
            "a3b" to "stellate", "a1" to "ctx", "a2" to "ctx", "a3a" to "ctx")
        val sizes = mapOf("sa1" to n, "ra1" to n, "pc" to n, "ia" to 2 * nJoints, "ii" to 2 * nJoints, "ib" to 2 * nJoints,
            "dcn" to 2 * n, "a3b" to n, "a1" to n, "a2" to n, "a3a" to nJoints * per)
        val pops = types.keys.associateWith { AetherPopulations.Pop(types.getValue(it), sizes.getValue(it)) }
        private val wDcnSur = FloatArray(n * n); private val w3b = FloatArray(n * n); private val w3bSur = FloatArray(n * n)
        private val w1 = FloatArray(n * n); private val w2 = FloatArray(n * n)
        /** Area 3a's preferred spindle patterns [J][per][2]. */
        val centres: FloatArray
        val thalamus: AetherThalamus.Nucleus
        private val prevDcn = FloatArray(2 * n); private val prev3b = FloatArray(n); private val prev1 = FloatArray(n)
        var last: Map<String, Array<FloatArray>> = emptyMap()

        init {
            fun fill(out: FloatArray, width: Double, centre: Boolean) {
                for (b in 0 until n) {
                    var s = 0.0
                    val col = DoubleArray(n) { a -> if (body.region[a] != body.region[b] || (!centre && a == b)) 0.0 else { val d = (a - b) / width; exp(-0.5 * d * d) } }
                    for (v in col) s += v
                    for (a in 0 until n) out[a * n + b] = (col[a] / (s + if (centre) 0.0 else 1e-9)).toFloat()
                }
            }
            fill(wDcnSur, t.somaDcnSurround.toDouble(), false)
            fill(w3b, t.soma3BPool.toDouble(), true); fill(w3bSur, t.soma3BSurround.toDouble(), true)
            fill(w1, t.somaArea1Pool.toDouble(), true); fill(w2, t.somaArea2Pool.toDouble(), true)
            val u = AetherPopulations.uniform(DevStream(seed, "somatosensory/$name"), 0, nJoints * per * 2)
            centres = FloatArray(u.size) { 0.05f * u[it] + t.somaIiBase }
            thalamus = AetherThalamus.Nucleus("vp_$name", IntArray(2 * n) { body.region[it % n] }, t.trnPerSector)
            reset()
        }

        fun reset() {
            for (p in pops.values) p.reset()
            prevDcn.fill(0f); prev3b.fill(0f); prev1.fill(0f)
            val (tc, trn) = AetherThalamus.neuromodulatoryCurrents(t.achBase, 0.5f * t.neTonicBase)
            thalamus.reset(tc, trn)
        }

        private fun mul(x: FloatArray, w: FloatArray, n: Int): FloatArray {
            val out = FloatArray(n)
            for (a in 0 until n) { val v = x[a]; if (v == 0f) continue; for (b in 0 until n) out[b] += v * w[a * n + b] }
            return out
        }

        fun proprioDrive(ii: FloatArray): FloatArray = FloatArray(nJoints * per) { q ->
            val j = q / per; val c = q % per
            val d0 = ii[j * 2] - centres[(j * per + c) * 2]; val d1 = ii[j * 2 + 1] - centres[(j * per + c) * 2 + 1]
            exp(-0.5f * (d0 * d0 + d1 * d1) / (t.soma3AWidth * t.soma3AWidth))
        }

        /** A body state over [steps]: contacts and joint angles [steps][J] (`run`). Returns spikes per population. */
        fun run(contacts: List<Contact>, angles: Array<DoubleArray>?, steps: Int, loads: Array<DoubleArray>? = null): Map<String, Array<FloatArray>> {
            val ang = angles ?: Array(steps) { DoubleArray(nJoints) { j -> 0.5 * (body.ranges[j][0] + body.ranges[j][1]) } }
            val dt = AetherCells.dtMs()
            val (sa, pc) = body.indentation(contacts, steps, dt)
            val (length, vel, force) = body.muscles(ang, loads)
            val drive = receptorDrive(sa, pc, length, vel, force)
            val d5 = AetherPopulations.decay(5f)
            val rec = HashMap<String, Array<FloatArray>>()
            for (p in listOf("sa1", "ra1", "pc", "ia", "ii", "ib")) {
                val pop = pops.getValue(p); val dr = drive.getValue(p)
                rec[p] = Array(steps) { s -> pop.step(null, null, { t.somaTonic + dr[s][it] }, d5, d5); pop.spikes.copyOf() }
            }
            val dE = AetherPopulations.decay(t.visTauExcMs); val dI = AetherPopulations.decay(t.visTauInhMs)
            val dcn = pops.getValue("dcn")
            val dcnOut = Array(steps) { s ->
                val x = FloatArray(2 * n) { i -> if (i < n) rec.getValue("sa1")[s][i] else rec.getValue("ra1")[s][i - n] + rec.getValue("pc")[s][i - n] }
                val surSa = mul(prevDcn.copyOfRange(0, n), wDcnSur, n); val surRa = mul(prevDcn.copyOfRange(n, 2 * n), wDcnSur, n)
                dcn.step(FloatArray(2 * n) { t.somaWDcn * x[it] }, FloatArray(2 * n) { i -> t.somaWDcnSur * (if (i < n) surSa[i] else surRa[i - n]) }, { 0f }, dE, dI)
                dcn.spikes.copyInto(prevDcn); dcn.spikes.copyOf()
            }
            val (tc, trn) = AetherThalamus.neuromodulatoryCurrents(t.achBase, 0.5f * t.neTonicBase)
            val relay = thalamus.run(dcnOut, nmTc = tc, nmTrn = trn)
            val p3b = pops.getValue("a3b"); val p1 = pops.getValue("a1"); val p2 = pops.getValue("a2"); val p3a = pops.getValue("a3a")
            val out3b = Array(steps) { FloatArray(n) }; val out1 = Array(steps) { FloatArray(n) }
            val out2 = Array(steps) { FloatArray(n) }; val out3a = Array(steps) { FloatArray(nJoints * per) }
            for (s in 0 until steps) {
                val x = relay[s]
                val both = FloatArray(n) { x[it] + x[n + it] }
                val ra = FloatArray(n) { x[n + it] }
                val e3b = mul(both, w3b, n); val i3b = mul(both, w3bSur, n)
                val e1a = mul(prev3b, w1, n); val e1b = mul(ra, w1, n)
                val e2 = mul(prev1, w2, n)
                val ii = drive.getValue("ii")[s]
                val prop = proprioDrive(ii)
                val ia = rec.getValue("ia")[s]
                for (q in prop.indices) { val j = q / per; prop[q] += t.somaIa3A * 0.5f * (ia[j * 2] + ia[j * 2 + 1]) }
                p3b.step(FloatArray(n) { t.somaW3B * e3b[it] }, FloatArray(n) { t.somaW3BSur * i3b[it] }, { t.somaCortexTonic }, dE, dI)
                p1.step(FloatArray(n) { t.somaW1 * e1a[it] + t.somaW1Ra * e1b[it] }, null, { t.somaCortexTonic }, dE, dI)
                p2.step(FloatArray(n) { t.somaW2 * e2[it] }, null, { t.somaCortexTonic }, dE, dI)
                p3a.step(null, null, { t.somaCortexTonic + t.somaW3A * prop[it] }, dE, dI)
                p3b.spikes.copyInto(out3b[s]); p1.spikes.copyInto(out1[s]); p2.spikes.copyInto(out2[s]); p3a.spikes.copyInto(out3a[s])
                p3b.spikes.copyInto(prev3b); p1.spikes.copyInto(prev1)
            }
            rec["dcn"] = dcnOut; rec["vp"] = relay; rec["a3b"] = out3b; rec["a1"] = out1; rec["a2"] = out2; rec["a3a"] = out3a
            last = rec
            return rec
        }

        /** Motor babbling: area 3a's cells self-organise (a Kohonen map) on random postures' spindle patterns. */
        fun developProprioception(samples: Array<DoubleArray>, epochs: Int = t.somaBabbleEpochs, rate: Float = t.soma3ALearningRate) {
            val (length, _, _) = body.muscles(samples)
            val ii = Array(samples.size) { s -> FloatArray(2 * nJoints) { (t.somaIiBase + t.somaIiLen * length[s][it]).toFloat() } }
            for (e in 0 until epochs) {
                val width = t.somaSomWidth * (1.0 - e.toDouble() / max(1, epochs)) + 0.5
                for (x in ii) for (j in 0 until nJoints) {
                    var win = 0; var best = Float.POSITIVE_INFINITY
                    for (c in 0 until per) {
                        val d0 = centres[(j * per + c) * 2] - x[j * 2]; val d1 = centres[(j * per + c) * 2 + 1] - x[j * 2 + 1]
                        val d2 = d0 * d0 + d1 * d1
                        if (d2 < best) { best = d2; win = c }
                    }
                    for (c in 0 until per) {
                        val z = (c - win) / width
                        val h = exp(-0.5 * z * z)
                        for (a in 0 until 2) {
                            val q = (j * per + c) * 2 + a
                            centres[q] = (centres[q].toDouble() + rate.toDouble() * h * (x[j * 2 + a] - centres[q]).toDouble()).toFloat()
                        }
                    }
                }
            }
        }

        /** Joint angles from area 3a's rates (`decode_angles`): the angle whose expected pattern best matches. */
        fun decodeAngles(rates: FloatArray): DoubleArray = DoubleArray(nJoints) { jn ->
            val lo = body.ranges[jn][0]; val hi = body.ranges[jn][1]
            val r = DoubleArray(per) { rates[jn * per + it].toDouble() }
            if (r.sum() <= 0.0) return@DoubleArray 0.5 * (lo + hi)
            var best = 0; var bestScore = Double.NEGATIVE_INFINITY
            val rn = sqrt(r.sumOf { it * it })
            for (g in 0..180) {
                val angle = lo + g / 180.0 * (hi - lo)
                val mid = 0.5 * (lo + hi); val half = 0.5 * (hi - lo)
                val x = (angle - mid) / half
                val ii0 = t.somaIiBase + t.somaIiLen * (-x * t.somaMuscleStretch); val ii1 = t.somaIiBase + t.somaIiLen * (x * t.somaMuscleStretch)
                var dot = 0.0; var en = 0.0
                for (c in 0 until per) {
                    val d0 = ii0 - centres[(jn * per + c) * 2]; val d1 = ii1 - centres[(jn * per + c) * 2 + 1]
                    val e = exp(-0.5 * (d0 * d0 + d1 * d1) / (t.soma3AWidth * t.soma3AWidth).toDouble())
                    dot += e * r[c]; en += e * e
                }
                val score = dot / (sqrt(en) * rn + 1e-12)
                if (score > bestScore) { bestScore = score; best = g }
            }
            lo + best / 180.0 * (hi - lo)
        }
    }
}
