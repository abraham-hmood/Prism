package com.prism.launcher.aether

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Phase 9's language circuits -- AetherCortex's `core/language.py`: GODIVA's planning loop (the IFS buffer, the preSMA
 * frame, the choice layer and its pool, the inner loop's monitor), the dorsal and ventral streams of a repetition /
 * naming network (Spt, the arcuate, MTG's lexicon) and the brain's dorsal stream over its phoneme lines.
 *
 * One sample per instance (the Python port's batch rows are separate instances here). Syllable positions are zones:
 * onset 0, nucleus 1, coda 2; an IFS cell is (zone, phoneme, copy), zone-major.
 */
object AetherLanguage {
    const val ONSET = 0
    const val NUCLEUS = 1
    const val CODA = 2
    const val ZONES = 3
    private val t = AetherTuning

    private fun hz() = (1000.0 / AetherCells.dtMs()).toFloat()

    /** Syllable positions of a phoneme sequence (`syllabify`): vowels nuclei; between two nuclei the last consonant
     * the next onset, the rest codas; before the first nucleus onsets, after the last codas. */
    fun syllabify(seq: IntArray, vowels: BooleanArray): IntArray {
        val nuclei = seq.indices.filter { vowels[seq[it]] }
        return IntArray(seq.size) { i ->
            when {
                vowels[seq[i]] -> NUCLEUS
                nuclei.isEmpty() || i < nuclei.first() -> ONSET
                i > nuclei.last() -> CODA
                else -> if (i == nuclei.first { it > i } - 1) ONSET else CODA
            }
        }
    }

    /** Approximately normal draws from the shared stream (`gaussian_blocks`: four uniforms, centred, unit variance). */
    fun gaussianBlocks(stream: DevStream, start: Long, count: Int): FloatArray {
        val u = AetherPopulations.uniform(stream, start, 4 * count)
        return FloatArray(count) { k ->
            val s = u[4 * k].toDouble() + u[4 * k + 1].toDouble() + u[4 * k + 2].toDouble() + u[4 * k + 3].toDouble()
            ((s - 2.0) * sqrt(3.0)).toFloat()
        }
    }

    /** The plan pattern [ZONES * nPh] of an item sequence (`plan_vector`): item k at gradient^k in its zone. */
    fun planVector(items: IntArray, zones: IntArray, nPh: Int, gradient: Double = t.langGradient.toDouble()): FloatArray {
        val out = FloatArray(ZONES * nPh)
        for (k in items.indices) out[zones[k] * nPh + items[k]] += gradient.pow(k).toFloat()
        return out
    }

    /** Speech errors of one utterance (`classify_errors`): (kind, slot, zone of the intruder's source or -1). */
    fun classifyErrors(phon: IntArray, zone: IntArray, produced: IntArray): List<Triple<String, Int, Int>> {
        val out = ArrayList<Triple<String, Int, Int>>()
        val n = phon.size
        val done = HashSet<Int>()
        val cut = produced.indexOf(-2)
        if (cut >= 0) out.add(Triple("interrupted", cut, -1))
        for (i in 0 until n) {
            val p = produced[i]
            if (p == -2) break
            if (i in done || p == phon[i]) continue
            if (p == -1) { out.add(Triple("omission", i, -1)); continue }
            val later = (i + 1 until n).filter { phon[it] == p && zone[it] == zone[i] }
            val earlier = (0 until i).filter { phon[it] == p && zone[it] == zone[i] }
            when {
                later.isNotEmpty() && earlier.isNotEmpty() -> out.add(Triple("ambiguous", i, zone[i]))
                later.isNotEmpty() -> {
                    val j = later.first()
                    if (j < produced.size && produced[j] == phon[i]) { out.add(Triple("exchange", i, zone[j])); done.add(j) }
                    else out.add(Triple("anticipation", i, zone[j]))
                }
                earlier.isNotEmpty() -> out.add(Triple("perseveration", i, zone[earlier.last()]))
                else -> {
                    val other = (0 until n).firstOrNull { phon[it] == p }
                    out.add(Triple("noncontextual", i, if (other != null) zone[other] else -1))
                }
            }
        }
        return out
    }

    /** GODIVA's planning loop as spiking circuits (`CompetitiveQueue`). */
    class CompetitiveQueue(val name: String, val nPh: Int, seed: Long = 0L) {
        val per = t.langPerItem
        val nItems = ZONES * nPh
        /** Each cell's excitability offset (asynchronous groups, a graded vote). */
        val jitterIfs: FloatArray
        val jitterChoice: FloatArray
        init {
            val rand = DevStream(seed, "language/cq/$name")
            val a = AetherPopulations.uniform(rand, 0, nItems * per)
            jitterIfs = FloatArray(a.size) { (a[it] - 0.5f) * 2.0f * t.langJitterPa }
            val b = AetherPopulations.uniform(rand, 100000, nPh * per)
            jitterChoice = FloatArray(b.size) { (b[it] - 0.5f) * 2.0f * t.langJitterPa }
        }
        val ifs = AetherPopulations.Pop("ctx", nItems * per)
        val choice = AetherPopulations.Pop("ctx", nPh * per)
        val pool = AetherPopulations.Pop("bc", t.langInhCells)
        val monitor = AetherPopulations.Pop("ctx", t.langMonitorCells)
        val deletion = FloatArray(nItems)
        val counts = FloatArray(nPh)
        var monitorCount = 0f; var mismatch = 0f; var stopped = 0f
        private val chPrev = FloatArray(nPh * per)
        private val poolPrev = FloatArray(t.langInhCells)
        private val drive = FloatArray(nItems * per)
        private val chExc = FloatArray(nPh * per)
        private val chItems = FloatArray(nPh)

        fun reset() {
            ifs.reset(); choice.reset(); pool.reset(); monitor.reset()
            deletion.fill(0f); counts.fill(0f); monitorCount = 0f; mismatch = 0f; stopped = 0f
            chPrev.fill(0f); poolPrev.fill(0f)
        }

        /** One ms (`step`): returns the selection (the winner at a slot's end, -1 an omission, -2 stopped, -3 not an end). */
        fun step(tt: Int, plan: FloatArray, zone: Int, support: FloatArray, target: FloatArray, monOn: Float, delScale: Float,
                 noise: FloatArray, noiseOffset: Int, monNoise: Float, slots: Int): Int {
            val slotMs = t.langSlotMs
            val phase = tt % slotMs
            val inFrame = if (tt / slotMs < slots) 1f else 0f
            val live = (1f - stopped) * inFrame
            val open = (if (phase >= t.langSlotGapMs) 1f else 0f) * live
            for (z in 0 until ZONES) for (p in 0 until nPh) {
                val i = z * nPh + p
                val sup = if (z == zone) support[p] * open else 0f
                val d = plan[i] + sup + noise[noiseOffset + i] - deletion[i]
                for (c in 0 until per) drive[i * per + c] = d
            }
            val dE = AetherPopulations.decay(t.langTauExcMs); val dI = AetherPopulations.decay(t.langTauInhMs)
            ifs.step(null, null, { drive[it] + jitterIfs[it] }, dE, dI)
            for (p in 0 until nPh) {
                var s = 0f
                for (c in 0 until per) s += ifs.spikes[((zone * nPh) + p) * per + c]
                for (c in 0 until per) chExc[p * per + c] = t.langWChoice * s * open
            }
            var poolFrac = 0f
            for (x in poolPrev) poolFrac += x
            poolFrac /= poolPrev.size
            val chInh = FloatArray(nPh * per) { t.langWChoiceInh * poolFrac }
            choice.step(chExc, chInh, { jitterChoice[it] }, dE, dI)
            for (k in choice.spikes.indices) choice.spikes[k] *= open
            var chFrac = 0f
            for (x in chPrev) chFrac += x
            chFrac /= chPrev.size
            pool.step(FloatArray(pool.n) { t.langWInhDrive * chFrac }, null, { 0f }, dE, dI)
            for (p in 0 until nPh) {
                var s = 0f
                for (c in 0 until per) s += choice.spikes[p * per + c]
                chItems[p] = s
                counts[p] += s
            }
            val monDrive = t.langWMonitor * mismatch * monOn + monNoise
            monitor.step(null, null, { monDrive }, dE, dI)
            var ms = 0f
            for (x in monitor.spikes) ms += x
            monitorCount += ms * live
            val end = if (phase == slotMs - 1) inFrame else 0f
            var best = counts[0]; var win = 0
            for (p in 1 until nPh) if (counts[p] > best) { best = counts[p]; win = p }
            val made = (if (best >= t.langSelectMin) 1f else 0f) * live
            var sel = if (live > 0f) (if (made > 0f) win else -1) else -2
            if (end <= 0f) sel = -3
            val dDel = AetherPopulations.decay(t.langDeletionTauMs)
            val hit = made * end * delScale
            for (i in 0 until nItems) deletion[i] = deletion[i] * dDel + t.langDeletionPa * (if (i == zone * nPh + win) hit else 0f)
            val detect = (if (monitorCount >= t.langMonitorMin) 1f else 0f) * (if (monOn > 0f) 1f else 0f)
            stopped = max(stopped, detect * end)
            var tsum = 0f
            for (x in target) tsum += x
            val hasTarget = if (tsum > 0f) 1f else 0f
            val wrong = 1f - target[win].coerceIn(0f, 1f)
            if (end > 0f) mismatch = made * wrong * hasTarget
            for (p in 0 until nPh) counts[p] *= (1f - end)
            monitorCount *= (1f - end)
            choice.spikes.copyInto(chPrev); pool.spikes.copyInto(poolPrev)
            return sel
        }

        /** An utterance (`run`): plan [items] (pA), zones per slot, support and targets per slot [slots][nPh], noise
         * [blocks][items + 1] flattened. Returns the produced phoneme per slot; [onStep] sees each step's spikes. */
        fun run(plan: FloatArray, zones: IntArray, support: Array<FloatArray>, targets: Array<FloatArray>, monOn: Float, delScale: Float,
                noise: FloatArray, onStep: ((Int) -> Unit)? = null): IntArray {
            reset()
            val slots = zones.size
            val steps = slots * t.langSlotMs
            val out = IntArray(slots)
            val width = nItems + 1
            for (tt in 0 until steps) {
                val j = min(tt / t.langSlotMs, slots - 1)
                val blk = tt / t.langNoiseBlockMs
                val sel = step(tt, plan, zones[j], support[j], targets[j], monOn, delScale, noise, blk * width, noise[blk * width + nItems], slots)
                if (tt % t.langSlotMs == t.langSlotMs - 1) out[tt / t.langSlotMs] = sel
                onStep?.invoke(tt)
            }
            return out
        }
    }

    /** The dorsal (Spt, the arcuate) and ventral (MTG's lexicon) streams, then the planning loop (`LanguageNetwork`). */
    class LanguageNetwork(val name: String, val nPh: Int, lexicon: List<IntArray>, val vowels: BooleanArray, val k: Int = 6) {
        val lexicon = lexicon.map { it.copyOf(min(it.size, k)) }
        val nWords = this.lexicon.size
        val cq = CompetitiveQueue("${name}_cq", nPh)
        val sp = t.langSptPer; val mp = t.langMtgPer
        val spt = AetherPopulations.Pop("ctx", k * nPh * sp)
        val chain = AetherPopulations.Pop("ctx", nWords * k * mp)
        val word = AetherPopulations.Pop("ctx", nWords * mp)
        private val chainPh = IntArray(nWords * k) { -1 }           // each chain position's phoneme
        private val chainLast = IntArray(nWords)                       // each word's last chain position
        private val lexPlan = Array(nWords) { FloatArray(ZONES * nPh) }
        private val lexSpt = Array(nWords) { IntArray(0) }             // each word's Spt groups (position * nPh + phoneme)
        private val gradient = FloatArray(k) { t.langGradient.toDouble().pow(it).toFloat() }
        val traceSpt = FloatArray(k * nPh); val traceChain = FloatArray(nWords * k); val traceWord = FloatArray(nWords)
        val depression = FloatArray(k * nPh)
        private val sptPrev = FloatArray(k * nPh * sp); private val wordPrev = FloatArray(nWords * mp)
        /** This step's group means (Spt, MTG's words, the chains): what the parity test compares. */
        val sptGroups = FloatArray(k * nPh); val wordGroups = FloatArray(nWords); val chainGroups = FloatArray(nWords * k)

        init {
            for ((i, w) in this.lexicon.withIndex()) {
                val zones = syllabify(w, vowels)
                for ((j, p) in w.withIndex()) chainPh[i * k + j] = p
                chainLast[i] = i * k + w.size - 1
                lexPlan[i] = planVector(w, zones, nPh)
                lexSpt[i] = IntArray(w.size) { j -> j * nPh + w[j] }
            }
        }

        fun reset() {
            cq.reset(); spt.reset(); chain.reset(); word.reset()
            traceSpt.fill(0f); traceChain.fill(0f); traceWord.fill(0f); depression.fill(0f)
            sptPrev.fill(0f); wordPrev.fill(0f)
        }

        /** heard [tHear][nPh] lines (levels), posZones [k], slots, af / lex (1 intact), nameDrive [nWords] (pA during the
         * first tHear ms), noise [blocks][items + 1] flattened. Returns the produced phoneme per slot; [onStep] sees each
         * step's selection. */
        fun run(heard: Array<FloatArray>, posZones: IntArray, slots: Int, af: Float, lex: Float, monOn: Float, delScale: Float,
                nameDrive: FloatArray?, noise: FloatArray, onStep: ((Int, Int) -> Unit)? = null): IntArray {
            reset()
            val tHear = heard.size
            val steps = tHear + slots * t.langSlotMs
            val produced = IntArray(slots)
            val dE = AetherPopulations.decay(t.langTauExcMs); val dI = AetherPopulations.decay(t.langTauInhMs)
            val dSptE = AetherPopulations.decay(t.langSptTauMs)
            val dGate = AetherPopulations.decay(t.langMtgGateTauMs)
            val d50 = AetherPopulations.decay(50f)
            val dn = AetherPopulations.decay(t.langSptTauMs)
            val dd = AetherPopulations.decay(t.langSptDepressionMs)
            val h = hz()
            val width = cq.nItems + 1
            val sptDrive = FloatArray(k * nPh)
            val wordRate = FloatArray(nWords)
            val plan = FloatArray(cq.nItems)
            val support = FloatArray(nPh); val target = FloatArray(nPh); val targetAf = FloatArray(nPh)
            for (tt in 0 until steps) {
                val hearing = tt < tHear
                val line = if (hearing) heard[tt] else FloatArray(nPh)
                val pos = min(tt / t.langHearMs, k - 1)
                for (w in 0 until nWords) wordRate[w] = (traceWord[w] * h / t.langMtgRefHz).coerceIn(0f, 1f)
                sptDrive.fill(0f)
                for (p in 0 until nPh) sptDrive[pos * nPh + p] += t.langWSpt * line[p]
                for (w in 0 until nWords) for (g in lexSpt[w]) sptDrive[g] += t.langLexSpt * wordRate[w]
                var prevSum = 0f
                for (x in sptPrev) prevSum += x
                val hold = FloatArray(k * nPh)
                for (g in 0 until k * nPh) {
                    val own = traceSpt[g] * h
                    hold[g] = t.langSptSelf * own / (own + t.langSptHalfHz) * (1f - depression[g])
                    depression[g] = depression[g] * dd + (1f - dd) * t.langSptDepression * (own / t.langSptDepressionHz).coerceIn(0f, 1f)
                }
                val sptInh = t.langSptInh * prevSum
                spt.step(null, FloatArray(spt.n) { sptInh }, { c -> sptDrive[c / sp] + hold[c / sp] }, dE, dI)
                // MTG's chains: each position takes its phoneme when the one before has recently fired.
                val chainDrive = FloatArray(nWords * k)
                for (w in 0 until nWords) for (j in 0 until k) {
                    val q = w * k + j
                    val ph = chainPh[q]
                    if (ph < 0) continue
                    val gate = if (j == 0) 1f else (traceChain[q - 1] / t.langMtgGateRef).coerceIn(0f, 1f)
                    chainDrive[q] = t.langWMtg * line[ph] * gate
                }
                chain.step(null, null, { c -> chainDrive[c / mp] }, dE, dI)
                for (q in 0 until nWords * k) { var s = 0f; for (c in 0 until mp) s += chain.spikes[q * mp + c]; chainGroups[q] = s / mp }
                val wordIn = FloatArray(nWords)
                var wordPrevSum = 0f
                for (x in wordPrev) wordPrevSum += x
                for (w in 0 until nWords) {
                    var pm = 0f
                    for (c in 0 until mp) pm += wordPrev[w * mp + c]
                    wordIn[w] = t.langWMtg * chainGroups[chainLast[w]] * lex + t.langMtgHold * (pm / mp)
                }
                val wordInh = t.langMtgInh * wordPrevSum
                word.step(FloatArray(word.n) { wordIn[it / mp] }, FloatArray(word.n) { wordInh },
                    { c -> if (hearing && nameDrive != null) nameDrive[c / mp] * lex else 0f }, dSptE, dI)
                for (q in 0 until nWords * k) traceChain[q] = traceChain[q] * dGate + (1f - dGate) * chainGroups[q] * h / t.langMtgRefHz
                for (w in 0 until nWords) { var s = 0f; for (c in 0 until mp) s += word.spikes[w * mp + c]; wordGroups[w] = s / mp
                    traceWord[w] = traceWord[w] * d50 + (1f - d50) * wordGroups[w] }
                for (g in 0 until k * nPh) { var s = 0f; for (c in 0 until sp) s += spt.spikes[g * sp + c]; sptGroups[g] = s / sp
                    traceSpt[g] = traceSpt[g] * dn + (1f - dn) * sptGroups[g] }
                spt.spikes.copyInto(sptPrev); word.spikes.copyInto(wordPrev)
                // Production, once hearing is over.
                var sel = -3
                if (!hearing) {
                    val tp = tt - tHear
                    plan.fill(0f)
                    for (kk in 0 until k) for (p in 0 until nPh) {
                        val held = (traceSpt[kk * nPh + p] * h / t.langSptRefHz).coerceIn(0f, 1f)
                        plan[posZones[kk] * nPh + p] += held * gradient[kk]
                    }
                    for (i in plan.indices) {
                        var lexical = 0f
                        for (w in 0 until nWords) lexical += wordRate[w] * lexPlan[w][i]
                        plan[i] = t.langPlanPa * (t.langAfPlan * af * plan[i] + t.langLexPlan * lexical)
                    }
                    val j = min(tp / t.langSlotMs, k - 1)
                    for (p in 0 until nPh) {
                        target[p] = (traceSpt[j * nPh + p] * h / t.langSptRefHz).coerceIn(0f, 1f)
                        support[p] = t.langSupportPa * af * target[p]
                        targetAf[p] = target[p] * af
                    }
                    val blk = tp / t.langNoiseBlockMs
                    sel = cq.step(tp, plan, posZones[j], support, targetAf, monOn, delScale, noise, blk * width, noise[blk * width + cq.nItems], slots)
                    if (tp % t.langSlotMs == t.langSlotMs - 1 && tp / t.langSlotMs < slots) produced[tp / t.langSlotMs] = sel
                }
                onStep?.invoke(tt, sel)
            }
            return produced
        }
    }

    /** The brain's dorsal stream over its phoneme lines (`DorsalStream`). */
    class DorsalStream(val nPh: Int) {
        val per = t.langSptPer
        val pop = AetherPopulations.Pop("ctx", nPh * per)
        val trace = FloatArray(nPh); val heard = FloatArray(nPh); val depression = FloatArray(nPh)
        private val prev = FloatArray(nPh * per)
        val wAf = FloatArray(nPh * nPh).also { for (i in 0 until nPh) it[i * nPh + i] = t.langAfInit }
        /** The pass's group means summed (for [held]) and their step count. */
        private val sum = FloatArray(nPh); private var steps = 0

        fun persisted(): List<FloatArray> = listOf(wAf)

        fun reset() { pop.reset(); trace.fill(0f); heard.fill(0f); depression.fill(0f); prev.fill(0f) }

        fun beginPass() { sum.fill(0f); steps = 0 }

        /** One ms on the phoneme lines (spike trains). */
        fun step(lines: FloatArray, lineOffset: Int = 0) {
            val dl = AetherPopulations.decay(t.speechHopMs)
            val dd = AetherPopulations.decay(t.langSptDepressionMs)
            val dn = AetherPopulations.decay(t.langSptTauMs)
            val h = hz()
            val drive = FloatArray(nPh)
            for (p in 0 until nPh) {
                heard[p] = heard[p] * dl + (1f - dl) * lines[lineOffset + p].coerceIn(0f, 1f)
                val level = (heard[p] * t.speechHopMs / t.simDtMs).coerceIn(0f, 1f)
                val own = trace[p] * h
                val hold = t.langSptSelf * own / (own + t.langSptHalfHz) * (1f - depression[p])
                depression[p] = depression[p] * dd + (1f - dd) * t.langSptDepression * (own / t.langSptDepressionHz).coerceIn(0f, 1f)
                drive[p] = t.langWSpt * level + hold
            }
            var prevSum = 0f
            for (x in prev) prevSum += x
            val inh = t.langSptInh * prevSum
            pop.step(null, FloatArray(pop.n) { inh }, { drive[it / per] },
                AetherPopulations.decay(t.langTauExcMs), AetherPopulations.decay(t.langTauInhMs))
            for (p in 0 until nPh) {
                var s = 0f
                for (c in 0 until per) s += pop.spikes[p * per + c]
                val g = s / per
                trace[p] = trace[p] * dn + (1f - dn) * g
                sum[p] += g
            }
            steps++
            pop.spikes.copyInto(prev)
        }

        /** What Spt held per phoneme line over the pass (0..1 of LANG_SPT_REF_HZ). */
        fun held(): FloatArray = FloatArray(nPh) { (sum[it] / max(steps, 1) * hz() / t.langSptRefHz).coerceIn(0f, 1f) }

        /** The arcuate's drive onto Broca's phoneme band. */
        fun drive(held: FloatArray): FloatArray = FloatArray(nPh) { j -> var s = 0f; for (i in 0 until nPh) s += held[i] * wAf[i * nPh + j]; s }

        /** Babbling (`learn`): the sound held while hearing her own speech, associated with the phoneme produced. */
        fun learn(held: FloatArray, produced: FloatArray, rate: Float = t.langAfLearningRate) {
            for (i in 0 until nPh) for (j in 0 until nPh) {
                val q = i * nPh + j
                wAf[q] = (wAf[q] + rate * (held[i] * produced[j] - wAf[q] * held[i])).coerceIn(0f, 1f)
            }
        }
    }
}
