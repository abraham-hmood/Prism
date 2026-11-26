package com.prism.launcher.aether

import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Ported from `brain/neuromodulation.py::NeuromodulatorySystem`: acetylcholine, norepinephrine,
 * dopamine and serotonin acting through their receptor subtypes on attention, cortical feedback,
 * thalamic sensory selection, theta/gamma/alpha rhythms and phase coherence, the salience network's
 * switching between external and internal modes, prefrontal expert routing and plasticity. The
 * science, and the paper behind every term, is set out in the Python module's docstring; this file
 * carries the same arithmetic, held to the same numbers by `AetherNeuromodulationParityTest`.
 *
 * Batch 1 (as [AetherConnectome] is), so the Python's per-sample `[batch, ...]` state is one row:
 * levels are scalars, maps are vectors. Constants come from [AetherTuning].
 */
class AetherNeuromodulation(
    val hubDim: Int,
    val visualDim: Int,
    val cognitiveDim: Int,
    experts: Int = AetherTuning.nmExpertCount
) {
    private val t get() = AetherTuning
    val experts: Int = max(1, min(experts, cognitiveDim))

    // Per conversation (the Python's per-sample state).
    var ach = AetherTuning.achBase; private set
    var nePhasic = 0f; private set
    var daAlert = 0f; private set
    var encoding = 1f
    var surpriseMean = 0f; private set
    var surpriseVar = AetherTuning.nmSurpriseVarInit; private set
    var lastSurpriseZ = 0f; private set
    var resetLevel = 0f; private set
    var external = AetherTuning.salBaseline
    var thetaPhase = 0f; private set
    var alphaPhase = 0f; private set
    val streamPhase = floatArrayOf(0f, 0f)
    val hubMean = FloatArray(hubDim)
    val lastAttended = FloatArray(hubDim)
    val modalityRel = floatArrayOf(0.5f, 0.5f)
    val routerW = FloatArray(this.experts) { 1f / this.experts }
    val routerUsage = FloatArray(this.experts) { 1f / this.experts }
    /** Phase 3: the prefrontal circuit's own gamma, measured each pass ([observeGamma]). Until a
     * rhythm is measured the theta-gamma code counts GAMMA_HZ's cycles. */
    var gammaHz = AetherTuning.gammaHz; private set
    var gammaPower = 0f; private set
    var gammaPhase = 0f; private set

    /**
     * Phase 3: the brain has its cortical microcircuit. Attention then acts through VIP cells
     * ([vipDrive]) instead of as a gain here, and the imposed gamma oscillator is retired: gamma is
     * the circuit's own and only measured.
     */
    var microcircuit = false
    /** Phase 6: the thalamus is populations ([AetherThalamus]); the reticular nucleus gates the modalities. */
    var thalamic = false
    /** Phase 7: CA1's novelty drives acetylcholine, and the salience network's populations set the mode. */
    var structural = false
    /** Phase 10: the levels are made by the nuclei ([AetherChemistry], [chem]). */
    var nuclear = false
    var chem: AetherChemistry? = null
    /** Phase 10: what drives the nuclei on the next pass besides its own observations (the outcome's utility gap and
     * long-run reward, the evaluation pass's ACC/fear drive, stress and OFC's cue), and the last outcome's liking. */
    var lcExtra = 0f
    var stress = 0f
    var cue = 0f
    var utilityGap = 0f
    var rewardRate = 0f
    var lastLiking = 1f
    /** Phase 7: the hippocampal formation's novelty (set by the brain each pass), and the last salient event. */
    var novelty = 0f
    var lastEvent = 0f; private set

    // The run, and what is learned (saved with the model).
    var neTonic = AetherTuning.neTonicBase; private set
    var rpe = 0f
    var utilityFast = 1f; private set
    var utilitySlow = 1f; private set
    var daTonic = 0.5f; private set
    var serotonin = AetherTuning.seroBase; private set
    var seroPhasic = 0f; private set
    val valuePriority = FloatArray(hubDim)
    val routerBias = FloatArray(this.experts)

    /** Which expert ensemble each prefrontal neuron belongs to: contiguous blocks. */
    val expertOf = IntArray(cognitiveDim) { it * this.experts / cognitiveDim }
    private val groupSize = IntArray(this.experts).also { s -> for (g in expertOf) s[g]++ }

    // ── episodes, saving ───────────────────────────────────────────────────────

    /** A new utterance: every per-conversation value returns to rest; the run's state persists. */
    fun resetEpisode() {
        ach = t.achBase; nePhasic = 0f; daAlert = 0f; encoding = 1f
        surpriseMean = 0f; surpriseVar = t.nmSurpriseVarInit; lastSurpriseZ = 0f; resetLevel = 0f
        external = t.salBaseline; thetaPhase = 0f; alphaPhase = 0f; streamPhase.fill(0f)
        novelty = 0f; lastEvent = 0f
        hubMean.fill(0f); lastAttended.fill(0f); modalityRel.fill(0.5f)
        routerW.fill(1f / experts); routerUsage.fill(1f / experts)
        gammaHz = t.gammaHz; gammaPower = 0f; gammaPhase = 0f
    }

    fun write(out: DataOutputStream) {
        out.writeInt(valuePriority.size); for (v in valuePriority) out.writeFloat(v)
        out.writeInt(routerBias.size); for (v in routerBias) out.writeFloat(v)
    }

    /** False (and nothing applied) if the saved shapes no longer fit. */
    fun read(input: DataInputStream): Boolean {
        val vp = FloatArray(input.readInt()) { input.readFloat() }
        val rb = FloatArray(input.readInt()) { input.readFloat() }
        if (vp.size != valuePriority.size || rb.size != routerBias.size) return false
        vp.copyInto(valuePriority); rb.copyInto(routerBias)
        return true
    }

    // ── receptors ─────────────────────────────────────────────────────────────

    fun neLevel(): Float = (0.5f * neTonic + nePhasic).coerceIn(0f, 1f)
    fun nicotinic(): Float = bound("nicotinic", occupancy(ach, t.kdNicotinic))
    fun muscarinicM1(): Float = bound("M1", occupancy(ach, t.kdM1))
    fun muscarinicM2(): Float = bound("M2", occupancy(ach, t.kdM2))
    fun prefrontalStrength(): Float {
        // Phase 10: cortisol blocks uptake-2 in prefrontal cortex, so stress NE reaches alpha-1 excess.
        val ne = chemistry()?.prefrontalNe(neLevel()) ?: neLevel()
        return 1f + t.neA2AWm * bound("alpha2A", occupancy(ne, t.kdA2A)) - t.neA1Wm * bound("alpha1", occupancy(ne, t.kdA1))
    }
    fun ht1a(): Float = bound("5HT1A", occupancy(serotonin, t.kd5Ht1A))
    fun ht2a(): Float = bound("5HT2A", occupancy(serotonin, t.kd5Ht2A))

    // ── derived gains ─────────────────────────────────────────────────────────

    fun explore(): Float = ((neTonic - 0.5f) * 2f).coerceIn(0f, 1f)
    fun recurrentScale(): Float = (1f - t.achRecurrentSuppression * muscarinicM2()) * (1f + t.salRecurrent * (0.5f - external))
    fun noiseGain(): Float = 1f + t.neExploreNoise * explore()
    fun plasticityGain(): Float {
        val gain = (1f + t.achLearningGain * muscarinicM1()) * (1f + t.neLearningGain * bound("beta", occupancy(nePhasic, t.kdBeta))) *
            (1f + t.sero2APlasticity * ht2a())
        return chemistry()?.let { gain * it.plasticityScale() } ?: gain       // Phase 10: adenosine's A1 damping
    }

    /** Phase 10: the chemistry, when the levels are its. */
    fun chemistry(): AetherChemistry? = if (nuclear) chem else null

    /** What the face's smile shows: Phase 10's liking (the opioid hedonic impact), else the prediction error. */
    fun joy(): Float = if (chemistry() != null) lastLiking - 1f else rpe

    /** Phase 10: value-driven attention is incentive salience -- dopamine's wanting scales it. */
    fun wanting(): Float = chemistry()?.wanting() ?: 1f
    /** Acetylcholine's encoding drive is muscarinic, so a muscarinic drug scales it by the M1 transmission it leaves. */
    fun encodingMultiplier(): Float = 1f + t.achEncodingGain * (ach - t.achBase) * transmission("M1", occupancy(ach, t.kdM1))

    // ── pharmacology (Phase 1: the biology suite) ─────────────────────────────

    /** The run-describing levels another individual can share (Phase 0 sharing): see AetherSharing. */
    fun settings(): LinkedHashMap<String, Float> = linkedMapOf("ne_tonic" to neTonic, "da_tonic" to daTonic,
        "serotonin" to serotonin, "utility_fast" to utilityFast, "utility_slow" to utilitySlow)

    fun adoptSettings(s: Map<String, Float>) {
        s["ne_tonic"]?.let { neTonic = it }; s["da_tonic"]?.let { daTonic = it }; s["serotonin"]?.let { serotonin = it }
        s["utility_fast"]?.let { utilityFast = it }; s["utility_slow"]?.let { utilitySlow = it }
    }

    /** Simulated drugs, receptor -> (block, agonist), both 0..1. Empty = no pharmacology. */
    val drugs = LinkedHashMap<String, Pair<Float, Float>>()

    /** Occupancy under [drugs]: an antagonist removes `block` of it, an agonist occupies `agonist` of what is free. */
    fun bound(receptor: String, occ: Float): Float {
        chemistry()?.let { return it.bound(receptor, occ) }               // Phase 10: drugs, then the receptor's sensitivity
        val drug = drugs[receptor] ?: return occ
        val left = occ * (1f - drug.first)
        return left + drug.second * (1f - left)
    }

    private fun transmission(receptor: String, occ: Float): Float =
        if (receptor !in drugs) 1f else bound(receptor, occ) / maxOf(occ, 1e-6f)

    // ── rhythms ───────────────────────────────────────────────────────────────

    /**
     * One step's length in ms, when the brain sets it: an AdEx brain runs on the membrane clock
     * (SIM_DT_MS), as `apply_timing` makes NM_DT_MS in the source. Null = [AetherTuning.nmDtMs].
     */
    var stepMs: Float? = null

    private val dt: Double get() = (stepMs ?: t.nmDtMs).toDouble() / 1000.0
    private fun thetaStep(): Float = (TWO_PI_D * t.thetaHz * dt).toFloat()
    private fun alphaStep(): Float = (TWO_PI_D * t.alphaHz * dt).toFloat()
    private fun gammaRatio(): Float = (t.gammaHz.toDouble() / t.thetaHz.toDouble()).toFloat()

    fun thetaAt(step: Int): Float = thetaPhase + thetaStep() * step.toFloat()
    fun gammaAt(step: Int): Float = thetaAt(step) * gammaRatio()
    fun alphaAt(step: Int): Float = alphaPhase + alphaStep() * step.toFloat()

    /**
     * Phase 3: the prefrontal circuit's population activity this pass -> its measured gamma
     * (`observe_gamma`). Power and phase are always taken; the frequency only when the pass resolved
     * the band and the peak stands GAMMA_MEASURE_MIN_POWER over the spectrum.
     */
    fun observeGamma(trace: FloatArray) {
        val g = AetherMicrocircuit.measureGamma(trace, stepMs ?: t.nmDtMs)
        if (!g.enough) return
        if (g.power >= t.gammaMeasureMinPower) gammaHz = g.hz
        gammaPower = g.power
        gammaPhase = g.phase
    }

    /** Per timestep of a chunk: the hippocampus's input gain, strongest at the encoding phase. */
    fun thetaGain(steps: Int): FloatArray = FloatArray(steps) { 1f + t.thetaDepth * cos(thetaAt(it)) }

    /** Advances the rhythms past a chunk; a reset burst resets theta's phase. */
    fun endChunk(steps: Int) {
        val theta = floorMod(thetaPhase + (TWO_PI_D * t.thetaHz * dt).toFloat() * steps.toFloat(), TWO_PI)
        thetaPhase = theta * (1f - resetLevel)
        alphaPhase = floorMod(alphaPhase + (TWO_PI_D * t.alphaHz * dt).toFloat() * steps.toFloat(), TWO_PI)
    }

    // ── 1. observing the world ─────────────────────────────────────────────────

    /** Surprise, ACh, phasic NE, DA alerting and the salience network's mode; returns salience. */
    fun observe(hub: SpikeSequence, amygdala: Float): FloatArray {
        val x = FloatArray(hubDim)
        for (s in 0 until hub.steps) { val f = hub[s].data; for (h in 0 until hubDim) x[h] += f[h] }
        for (h in 0 until hubDim) x[h] /= hub.steps
        val dev = FloatArray(hubDim) { abs(x[it] - hubMean[it]) }
        val s = dev.sum() / hubDim
        val peak = dev.max()
        val salience = FloatArray(hubDim) { dev[it] / (peak + 1e-6f) }

        val r = t.nmSurpriseRate
        val d = s - surpriseMean
        val z = d / sqrt(surpriseVar + t.nmSurpriseVarFloor)
        surpriseMean += r * d
        surpriseVar = (1f - r) * (surpriseVar + r * d * d)
        lastSurpriseZ = z
        for (h in 0 until hubDim) hubMean[h] += t.nmHubMeanRate * (x[h] - hubMean[h])

        // Phase 7: the septum's cholinergic drive follows CA1's novelty instead of expected uncertainty.
        val drive = if (structural) t.achNoveltyGain * novelty else t.achUncertaintyGain * surpriseMean
        val target = (t.achBase + drive + t.achListenBonus * (encoding - 0.5f)).coerceIn(0f, 1f)
        val excess = tanh(max(z - t.nePhasicZ, 0f))
        val ch = chemistry()
        if (ch != null) {
            // Phase 10: the nuclei make the levels; the equations' targets become their drives.
            val event0 = (t.salSurprise * tanh(max(z, 0f) / t.nePhasicZ) + t.salAmygdala * amygdala + t.salNe * nePhasic).coerceIn(0f, 1f)
            ch.run(hub.steps, utilityGap = utilityGap, phasic = (excess + lcExtra).coerceIn(0f, 1f), achDrive = target - t.achBase,
                rewardRate = rewardRate, cue = cue, arousal = event0, stress = stress)
            lcExtra = 0f
            ach = ch.levelOf("ach").coerceIn(0f, 1f)
            nePhasic = ch.nePhasic
            neTonic = ch.neTonic.coerceIn(0f, 1f)
            daTonic = ch.daTonic.coerceIn(0f, 1f)
            serotonin = ch.serTonic.coerceIn(0f, 1f)
        } else {
            ach += t.achRate * (target - ach)
            val burst = t.nePhasicGain * excess * 4f * neTonic * (1f - neTonic)
            nePhasic = min(max(burst, nePhasic * t.nePhasicDecay), 1f)
        }
        daAlert = t.daAlertGain * excess
        resetLevel = t.neResetDepth * (1f - t.seroResetDamp * ht1a()) *
            ((nePhasic - t.neResetThreshold) / t.neResetThreshold).coerceIn(0f, 1f)

        val event = (t.salSurprise * tanh(max(z, 0f) / t.nePhasicZ) + t.salAmygdala * amygdala + t.salNe * nePhasic).coerceIn(0f, 1f)
        lastEvent = event
        // Phase 7: the salience network's populations set the mode (AetherConnectome.saliencePass).
        if (structural) return salience
        val goal = (t.salBaseline + t.salEventGain * event + t.salListen * (encoding - 0.5f) - t.sero2ADmn * ht2a()).coerceIn(0f, 1f)
        val rate = if (goal > external) t.salRise else t.salFall
        external += rate * (goal - external)
        return salience
    }

    // ── 2. outcomes ───────────────────────────────────────────────────────────

    /** [reward]: the dopamine level (1 = as expected). Between forward passes only. */
    fun observeOutcome(reward: Float) {
        val ch = chemistry()
        if (ch != null) {
            // Phase 10: OFC/ACC's utility on two timescales drives the LC's tonic mode and the raphe; the prediction
            // error is the VTA's, phasic 5-HT the raphe's, the outcome's hedonic value the opioid hotspots'.
            utilityFast += t.neUtilityFast * (reward - utilityFast)
            utilitySlow += t.neUtilitySlow * (reward - utilitySlow)
            utilityGap = utilitySlow - utilityFast
            rewardRate = utilitySlow - 1f
            val o = ch.outcome(reward)
            rpe = o.rpe
            seroPhasic = o.serPhasic
            daTonic = ch.daTonic.coerceIn(0f, 1f)
            neTonic = ch.neTonic.coerceIn(0f, 1f)
            serotonin = ch.serTonic.coerceIn(0f, 1f)
            lastLiking = ch.liking(reward)
        } else {
            rpe = reward - utilitySlow
            daTonic = (reward * 0.5f).coerceIn(0f, 1f)
            utilityFast += t.neUtilityFast * (reward - utilityFast)
            utilitySlow += t.neUtilitySlow * (reward - utilitySlow)
            val target = (t.neTonicBase + t.neUtilityGain * (utilitySlow - utilityFast)).coerceIn(0f, 1f)
            neTonic += t.neTonicRate * (target - neTonic)
            val seroTarget = (t.seroBase + t.seroRewardGain * (utilitySlow - 1f)).coerceIn(0f, 1f)
            serotonin += t.seroRate * (seroTarget - serotonin)
            seroPhasic = t.seroPhasicGain * max(-rpe, 0f)
        }
        var signal = reward - 1f
        if (signal < 0f) signal *= (1f + t.seroAversiveGain * seroPhasic)
        val decay = t.daValueDecay * (1f - t.seroDiscount * ht1a())
        for (h in 0 until hubDim) {
            valuePriority[h] = (valuePriority[h] * (1f - decay) + t.daValueRate * signal * lastAttended[h]).coerceIn(0f, 1f)
        }
        for (e in 0 until experts) routerBias[e] -= t.routerBalanceRate * (routerUsage[e] - 1f / experts)
    }

    // ── Phase 3: top-down routes into the microcircuit ───────────────────────

    /**
     * Top-down attention as a drive onto VIP interneurons (`vip_drive`): the goal -- how engaged
     * the prefrontal output is, strengthened by M1 and alpha-2A as the attention field's top-down
     * term is -- plus acetylcholine on VIP cells' nicotinic receptors (Fu et al. 2014). VIP cells
     * inhibit SST cells, releasing the pyramidal dendrites: gain by disinhibition (Pi et al. 2013).
     */
    fun vipDrive(pfc: FloatArray): Float {
        var goal = 0f
        for (x in pfc) goal += x.coerceIn(0f, 1f)
        goal /= pfc.size
        val topdown = t.attTopdownGain * (1f + t.achAttentionGain * muscarinicM1()) * prefrontalStrength() * goal
        return t.attVipGain * (topdown + t.nicotinicVipGain * nicotinic())
    }

    /** How much cortical feedback gets through: muscarinic M2 suppresses it (Hasselmo). */
    fun feedbackScale(): Float = 1f - t.achFeedbackSuppression * muscarinicM2()

    // ── 3. apical amplification ──────────────────────────────────────────────

    fun apical(visual: SpikeSequence, pfc: FloatArray, feedbackGate: Float): SpikeSequence {
        val out = SpikeSequence(visual.steps, visual.c, visual.h, visual.w)
        val m1 = muscarinicM1(); val m2 = muscarinicM2(); val strength = prefrontalStrength()
        val gain = FloatArray(visualDim)
        val drive = FloatArray(visualDim)
        for (i in 0 until visualDim) {
            val fb = if (i < pfc.size) pfc[i] else 0f
            val unit = fb.coerceIn(0f, 1f)
            gain[i] = 1f + t.apicalGain * (1f + t.achAttentionGain * m1) * strength * unit * feedbackGate
            drive[i] = fb * (t.pfcFeedbackGain * feedbackGate) * (1f - t.achFeedbackSuppression * m2)
        }
        for (s in 0 until visual.steps) {
            val src = visual[s].data; val dst = out[s].data
            for (i in 0 until visualDim) dst[i] = src[i] * gain[i] + drive[i]
        }
        return out
    }

    // ── 4, 5, 11, 12. thalamic selection, rhythms, phase, attention field ───

    fun attend(hub: SpikeSequence, pfc: FloatArray, salience: FloatArray, amygdala: Float): SpikeSequence {
        val steps = hub.steps
        val m1 = muscarinicM1()
        val template = FloatArray(hubDim) { pfc[it % cognitiveDim].coerceIn(0f, 1f) }

        var oVis = 0f; var oAud = 0f
        for (s in 0 until steps) {
            val f = hub[s].data
            for (h in 0 until visualDim) oVis += f[h] * template[h]
            for (h in visualDim until hubDim) oAud += f[h] * template[h]
        }
        oVis /= (steps * visualDim).toFloat()
        oAud /= (steps * (hubDim - visualDim)).toFloat()
        val total = oVis + oAud + 1e-6f
        modalityRel[0] += t.trnRelevanceRate * (oVis / total - modalityRel[0])
        modalityRel[1] += t.trnRelevanceRate * (oAud / total - modalityRel[1])
        val w = softmax(floatArrayOf((modalityRel[0] - 0.5f) / t.trnTemperature, (modalityRel[1] - 0.5f) / t.trnTemperature))
        val unattended = FloatArray(2) { max(0.5f - w[it], 0f) * 2f }
        for (m in 0..1) streamPhase[m] += t.entrainRate * (PI_F * (1f - w[m]) - streamPhase[m])
        val coherence = FloatArray(2) { (1f + t.ctcGain * cos(streamPhase[it])) / (1f + t.ctcGain) }
        // Phase 10: oxytocin's social salience -- the voice (the hub's auditory half) gains.
        val voice = chemistry()?.socialGain() ?: 1f

        val topdown = if (microcircuit) 0f else
            t.attTopdownGain * (1f + t.achAttentionGain * m1) * prefrontalStrength() * (1f + t.salAfferent * (0.5f - external))
        val valueGain = t.attValueGain * wanting()                          // Phase 10: wanting scales value-driven attention
        val field = FloatArray(hubDim) {
            1f + topdown * template[it] +
                t.attSalienceGain * (1f + daAlert + amygdala) * salience[it] +
                valueGain * valuePriority[it]
        }
        val fmean = field.sum() / hubDim
        var fvar = 0f
        for (v in field) fvar += (v - fmean) * (v - fmean)
        val fstd = sqrt(fvar / hubDim)
        val ne = t.neGain * neLevel()
        val sharpen = FloatArray(hubDim) { max(1f + ne * tanh((field[it] - fmean) / (fstd + 1e-6f)), 0f) }
        val afferent = if (microcircuit) 1f else (1f + t.achAfferentGain * nicotinic()) * (1f + t.salAfferent * (external - 0.5f))

        val out = SpikeSequence(steps, hub.c, hub.h, hub.w)
        lastAttended.fill(0f)
        val modality = FloatArray(2)
        for (s in 0 until steps) {
            val alpha = alphaAt(s); val gamma = gammaAt(s)
            for (m in 0..1) {
                // Phase 6: the reticular nucleus gates the relays itself, and alpha is the loop's own.
                val inhibition = if (thalamic) 1f else 1f - t.trnInhibition * unattended[m] * (1f + t.alphaDepth * cos(alpha))
                val excitability = if (microcircuit) 1f else 1f + t.gammaDepth * cos(gamma + streamPhase[m])
                modality[m] = inhibition * excitability * coherence[m]
            }
            modality[1] *= voice
            val f = hub[s].data
            var pooled = 0f; var level = 0f
            for (h in 0 until hubDim) {
                val e = f[h] * modality[if (h < visualDim) 0 else 1]
                level += e; pooled += field[h] * e
            }
            pooled /= hubDim; level /= hubDim
            val dst = out[s].data
            for (h in 0 until hubDim) {
                val mg = modality[if (h < visualDim) 0 else 1]
                val norm = field[h] * level / (t.attNormSigma + pooled)
                dst[h] = f[h] * (mg * norm * sharpen[h] * afferent)
                lastAttended[h] += dst[h]
            }
        }
        for (h in 0 until hubDim) lastAttended[h] /= steps
        return out
    }

    /** Phase 7: ACC's and the amygdala's drive onto the locus coeruleus -- phasic NE at least [level]. */
    fun boostPhasic(level: Float) { nePhasic = min(max(nePhasic, level), 1f) }

    /** Phase 6 (`trn_drive`): excitation of the reticular sectors gating the unattended modality (vision, hearing). */
    fun trnDrive(): FloatArray {
        val w = softmax(floatArrayOf((modalityRel[0] - 0.5f) / t.trnTemperature, (modalityRel[1] - 0.5f) / t.trnTemperature))
        return FloatArray(2) { t.trnAttentionDrive * max(0.5f - w[it], 0f) * 2f }
    }

    /** Phase 6 (`thalamic_currents`): acetylcholine's and noradrenaline's currents on relay and reticular cells. */
    fun thalamicCurrents(): Pair<Float, Float> {
        val (tc, trn) = AetherThalamus.neuromodulatoryCurrents(ach, neLevel())
        // Phase 10: histamine (H1) depolarises relay cells too (McCormick & Williamson 1991).
        return (chemistry()?.let { tc + t.haThalamicTc * it.histamineDrive() } ?: tc) to trn
    }

    // ── 7. NE-adaptive expert routing, with the theta-gamma code ─────────────

    /** [md] (Phase 6): the mediodorsal relays' activity per expert, which replaces the router's own
     * selection and its D1/D2 gate terms (dopamine acts in the striatum). */
    fun route(executive: SpikeSequence, md: FloatArray? = null): SpikeSequence {
        val steps = executive.steps
        val m = FloatArray(cognitiveDim)
        for (s in 0 until steps) { val f = executive[s].data; for (j in 0 until cognitiveDim) m[j] += f[j] }
        for (j in 0 until cognitiveDim) m[j] /= steps
        val act = FloatArray(experts)
        for (j in 0 until cognitiveDim) act[expertOf[j]] += m[j]
        for (e in 0 until experts) act[e] /= groupSize[e]
        val meanAct = act.sum() / experts
        val raw: FloatArray
        val open: Float
        val hold: Float
        if (md == null) {
            val temperature = (t.routerTMin + (t.routerTMax - t.routerTMin) * explore()) / (1f + nePhasic)
            raw = softmax(FloatArray(experts) { (act[it] / (meanAct + 1e-6f) + routerBias[it]) / temperature })
            open = t.routerUpdateBase + t.routerDaUpdate * bound("D2", occupancy(abs(rpe), t.kdD2)) + nePhasic
            hold = (1f - t.d1Stability * bound("D1", occupancy(daTonic, t.kdD1))) * (1f - t.seroPatience * ht1a())
        } else {
            val total = md.sum() + 1e-6f
            raw = softmax(FloatArray(experts) { kotlin.math.ln(md[it] / total + 1e-3f) + routerBias[it] })
            open = t.routerUpdateBase + nePhasic
            hold = 1f - t.seroPatience * ht1a()
        }
        val update = (open * hold).coerceIn(0f, 1f)
        val groupGain = FloatArray(experts)
        for (e in 0 until experts) {
            var w = routerW[e] + update * (raw[e] - routerW[e])
            w += resetLevel * (1f / experts - w)
            routerW[e] = w
            routerUsage[e] += t.routerUsageRate * (w - routerUsage[e])
            groupGain[e] = max(1f + t.routerAmplify * (experts * w - 1f), t.routerFloor)
        }

        // The gamma cycles per theta cycle -- in a microcircuit brain, the prefrontal circuit's own.
        val slots = max(1, ((if (microcircuit) gammaHz else t.gammaHz).toDouble() / t.thetaHz.toDouble()).roundHalfEven())
        val out = SpikeSequence(steps, executive.c, executive.h, executive.w)
        val timed = FloatArray(experts)
        for (s in 0 until steps) {
            val slot = floor(floorMod(thetaAt(s), TWO_PI) / TWO_PI * slots.toFloat())
            for (e in 0 until experts) {
                val match = if (slot == (e % slots).toFloat()) 1f else 0f
                val multiplex = if (slots > 1) 1f + t.tgDepth * (match - (1f - match) / (slots - 1).toFloat()) else 1f
                timed[e] = groupGain[e] * multiplex
            }
            val src = executive[s].data; val dst = out[s].data
            for (j in 0 until cognitiveDim) dst[j] = src[j] * timed[expertOf[j]]
        }
        return out
    }

    private fun softmax(x: FloatArray): FloatArray {
        val peak = x.max()
        val e = FloatArray(x.size) { kotlin.math.exp(x[it] - peak) }
        val sum = e.sum()
        return FloatArray(x.size) { e[it] / sum }
    }

    companion object {
        private const val TWO_PI_D = 2.0 * Math.PI
        private const val TWO_PI = (2.0 * Math.PI).toFloat()
        private const val PI_F = Math.PI.toFloat()

        /** Normalised receptor occupancy: 0 at no transmitter, 1 at c = 1; small Kd saturates early. */
        fun occupancy(c: Float, kd: Float): Float {
            val x = max(c, 0f)
            return x * (1f + kd) / (x + kd)
        }

        /** TensorFlow's floormod: x - floor(x / y) * y. */
        private fun floorMod(x: Float, y: Float): Float = x - floor(x / y) * y

        /** Python's round(): halves to even. */
        private fun Double.roundHalfEven(): Int = Math.rint(this).toInt()
    }
}
