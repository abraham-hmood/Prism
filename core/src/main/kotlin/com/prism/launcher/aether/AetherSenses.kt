package com.prism.launcher.aether

import kotlin.math.min

/**
 * Phase 8's sensory systems as the brain holds them -- the Python connectome's `_configure_sensory`,
 * `_sensory_vision`, `_ventral_dorsal`, `_auditory_cortex`, `_sts_pass`, `saccade` and `feel`.
 *
 * Light reaches the LGN as the retina's ganglion-cell spikes (at [AetherTuning.sensoryResolution] cones per
 * side, packed into the brain's 128 x 128 x 3 frame: parvo ON, OFF, magno); V1 -> V2 -> V4 -> IT and MT/MST
 * run on the LGN's relays, and the pass's priority map waits for [saccade]. IT is as wide as the visual area,
 * so the VWFA reads it. A1's tonotopic core (as wide as the band) replaces the band the MGN relays on its way
 * to the temporal lobe; the STS's phoneme cells, driven by the belt, parabelt and IT, add to the phoneme
 * lines heard. S1 feels the body ([feel]); a touch is salient on the next pass.
 */
class AetherSenses(val v3Dim: Int, seed: Long) {
    private val t = AetherTuning
    val res = t.sensoryResolution
    val retina = AetherVision.Retina("brain", res, res, seed + 20)
    val v1 = AetherVision.V1("brain", res, res)
    val v2 = AetherVision.V2("brain", v1.sites, v1.nOri)
    val v4 = AetherVision.V4("brain", v2.sites, v2.nFeat, seed + 21)
    val it = AetherVision.IT("brain", v4.sites, v4.nFeat, v3Dim, seed + 22)
    val motion = AetherDorsal.MotionStream("brain", res / 2, res / 2)
    val eyes = AetherDorsal.Oculomotor("brain", motion.mtSites)
    val a1 = AetherAuditory.AuditoryCortex("brain", t.speechNMels, t.articMotorUnits, seed + 23)
    val sts = AetherMultisensory.STS("brain", a1.nBelt + a1.nPb, v3Dim, t.phonemeBandWidth)
    val s1 = AetherSomatosensory.Somatosensory("brain", seed = seed + 24)
    /** The last pass's conspicuity maps (sites x sites x 3) for the colliculus. */
    var priority = FloatArray(eyes.n * 3)
    /** A touch felt since the last pass (0..1). */
    var touchLevel = 0f
    /** Phase 9: what area 3b felt per body region at the last [feel] (0..1 of SOMA_SALIENCE_HZ): the ATL's touch spoke. */
    val touchRegions = FloatArray(AetherSomatosensory.REGIONS.size)
    var learning = false

    fun persisted(): List<FloatArray> = listOf(v4.w) + it.persisted() + listOf(a1.wPb) + sts.persisted() + listOf(s1.centres)

    fun reset() {
        retina.reset(); v1.reset(); v2.reset(); v4.reset(); it.reset(); motion.reset(); a1.reset(); sts.reset()
        priority.fill(0f); touchLevel = 0f; touchRegions.fill(0f)
    }

    /** 128 x 128 x 3 channel-major -> res x res x 3 row-major: light averaged over each cone's block, or (for
     * spikes, [peak]) a spike anywhere in the block. */
    private fun toRes(frame: FloatArray, peak: Boolean = false): FloatArray {
        val k = 128 / res
        val out = FloatArray(res * res * 3)
        for (y in 0 until res) for (x in 0 until res) for (c in 0 until 3) {
            var s = 0f
            for (a in 0 until k) for (b in 0 until k) { val v = frame[c * 128 * 128 + (y * k + a) * 128 + x * k + b]; s = if (peak) maxOf(s, v) else s + v }
            out[(y * res + x) * 3 + c] = if (peak) s else s / (k * k)
        }
        return out
    }

    /** The retina over a pass on [vision] (channel-major frames, each frame's light in its first of [k] steps,
     * held through the rest). Returns the LGN's input, channel-major 3 x 128 x 128. */
    fun retinaPass(vision: SpikeSequence, k: Int): SpikeSequence {
        val steps = vision.steps
        val out = SpikeSequence(steps, 3, 128, 128)
        val f = 128 / res
        val lgn = FloatArray(res * res * 3)
        var held = FloatArray(0)
        for (s in 0 until steps) {
            if (s % k == 0 || held.isEmpty()) held = toRes(vision[(s / k) * k].data)
            retina.step(held)
            retina.lgnFrame(lgn)
            val o = out[s].data
            for (y in 0 until 128) for (x in 0 until 128) for (c in 0 until 3) o[c * 128 * 128 + y * 128 + x] = lgn[((y / f) * res + x / f) * 3 + c]
        }
        return out
    }

    /** V1 -> V2 -> V4 -> IT and MT/MST on the LGN's relayed frames; the priority map; IT's spikes [steps][v3Dim]. */
    fun ventralDorsal(lgn: SpikeSequence): SpikeSequence {
        val steps = lgn.steps
        val out = SpikeSequence(steps, v3Dim, 1, 1)
        val n = res * res
        val h2 = res / 2
        val sumOn = FloatArray(n); val sumOff = FloatArray(n)
        val sumCx = FloatArray(v1.complex.n); val sumMt = FloatArray(motion.mt.n)
        val sumV2 = FloatArray(v2.cells.n)
        v4.beginPresentation(); it.beginPresentation()
        for (s in 0 until steps) {
            val frame = toRes(lgn[s].data, peak = true)
            val on = FloatArray(n) { frame[it * 3] }; val off = FloatArray(n) { frame[it * 3 + 1] }
            v1.step(on, off)
            v2.step(v1.complex.spikes, v1.sites)
            v4.step(v2.cells.spikes)
            it.step(v4.cells.spikes)
            val magno = FloatArray(h2 * h2) { q -> frame[((q / h2) * 2 * res + (q % h2) * 2) * 3 + 2] }
            motion.step(magno)
            it.cells.spikes.copyInto(out[s].data)
            for (q in 0 until n) { sumOn[q] += on[q]; sumOff[q] += off[q] }
            for (q in sumCx.indices) sumCx[q] += v1.complex.spikes[q]
            for (q in sumMt.indices) sumMt[q] += motion.mt.spikes[q]
            for (q in sumV2.indices) sumV2[q] += v2.cells.spikes[q]
        }
        it.endPresentation()
        val hz = (1000.0 / AetherCells.dtMs()).toFloat() / steps
        priority = AetherDorsal.conspicuity(FloatArray(n) { sumOn[it] * hz }, FloatArray(n) { sumOff[it] * hz }, res,
            FloatArray(sumCx.size) { sumCx[it] * hz }, v1.sites, v1.nOri, FloatArray(sumMt.size) { sumMt[it] * hz }, motion.mtSites,
            motion.nDir, eyes.sites)
        if (learning) v4.develop(v4.patches(FloatArray(sumV2.size) { sumV2[it] / steps }))
        return out
    }

    /** A1 over the band the MGN relayed; the core replaces it. Returns (the heard stream, the STS's auditory input). */
    fun auditoryCortex(heard: SpikeSequence): Pair<SpikeSequence, Array<FloatArray>?> {
        val low = t.articBandLow; val high = low + t.speechNMels * t.articMotorUnits
        if (high > heard.c) return Pair(heard, null)
        val steps = heard.steps
        val out = SpikeSequence(steps, heard.c, 1, 1)
        val aud = Array(steps) { FloatArray(a1.nBelt + a1.nPb) }
        val beltSum = FloatArray(a1.nBelt)
        for (s in 0 until steps) {
            val src = heard[s].data
            a1.step(src.copyOfRange(low, high))
            val o = out[s].data
            src.copyInto(o)
            a1.core.spikes.copyInto(o, low)
            a1.belt.spikes.copyInto(aud[s]); a1.parabelt.spikes.copyInto(aud[s], a1.nBelt)
            for (q in 0 until a1.nBelt) beltSum[q] += a1.belt.spikes[q]
        }
        if (learning) a1.developParabelt(arrayOf(FloatArray(a1.nBelt) { beltSum[it] / steps }))
        return Pair(out, aud)
    }

    /** The STS's phoneme cells add to the phoneme lines heard; while learning, the lines heard teach them. */
    fun stsPass(aud: Array<FloatArray>?, itSpikes: SpikeSequence?, heard: SpikeSequence): SpikeSequence {
        val lo = t.phonemeBandLow; val hi = lo + t.phonemeBandWidth
        if (aud == null || hi > heard.c) return heard
        val steps = heard.steps
        val vis = FloatArray(v3Dim)
        val out = SpikeSequence(steps, heard.c, 1, 1)
        val audSum = FloatArray(sts.nAud); val visSum = FloatArray(v3Dim); val label = FloatArray(sts.nCat)
        sts.beginPresentation()
        for (s in 0 until steps) {
            val v = itSpikes?.get(s)?.data ?: vis
            sts.step(aud[s], v)
            val o = out[s].data
            heard[s].data.copyInto(o)
            for (c in 0 until sts.nCat) {
                var r = 0f
                for (p in 0 until sts.per) r += sts.cells.spikes[c * sts.per + p]
                o[lo + c] = (o[lo + c] + t.stsPhonemeGain * r / sts.per).coerceIn(0f, 1f)
                label[c] += heard[s].data[lo + c]
            }
            for (q in 0 until sts.nAud) audSum[q] += aud[s][q]
            for (q in 0 until v3Dim) visSum[q] += v[q]
        }
        if (learning) {
            var mx = 0f
            for (v in label) mx = maxOf(mx, v / steps)
            sts.learn(arrayOf(FloatArray(sts.nAud) { audSum[it] / steps }), arrayOf(FloatArray(v3Dim) { visSum[it] / steps }),
                arrayOf(FloatArray(sts.nCat) { label[it] / steps / (mx + 1e-9f) }))
        }
        return out
    }

    /** Between passes: the colliculus on the last priority map. Where the eyes go in the 128-pixel frame, or null. */
    fun saccade(steps: Int = t.saccadeWindowMs): Pair<Float, Float>? {
        val made = eyes.run(priority, steps)
        return made.firstOrNull()?.let { eyes.siteToPixel(it.second, 128) }
    }

    /** S1 on the body's touch and posture; the joint angles area 3a reports. */
    fun feel(contacts: List<AetherSomatosensory.Contact>, angles: Array<DoubleArray>?, steps: Int = t.somaFeelMs): DoubleArray {
        val out = s1.run(contacts, angles, steps)
        var total = 0f
        for (row in out.getValue("a3b")) for (v in row) total += v
        val hz = (1000.0 / AetherCells.dtMs()).toFloat()
        val perRegion = FloatArray(touchRegions.size); val count = FloatArray(touchRegions.size)
        for (row in out.getValue("a3b")) for (q in row.indices) perRegion[s1.body.region[q]] += row[q]
        for (q in s1.body.region) count[q] += 1f
        for (r in touchRegions.indices) touchRegions[r] = if (count[r] > 0f) perRegion[r] / (count[r] * steps) * hz / t.somaSalienceHz else 0f
        touchLevel = min(1f, total / (steps * s1.n) * hz / t.somaSalienceHz)
        val rates = FloatArray(s1.nJoints * s1.per)
        for (row in out.getValue("a3a")) for (q in rates.indices) rates[q] += row[q]
        for (q in rates.indices) rates[q] = rates[q] / steps * hz
        return s1.decodeAngles(rates)
    }
}
