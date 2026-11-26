package com.prism.launcher.aether

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

/**
 * Phase 9's language and motor systems as the brain holds them -- the Python connectome's `_configure_language`,
 * `_dorsal_pass`, `_semantic_pass`, `_broca_bias`, `_speech_errors`, `reach`, `hold_posture`, `act` and `babble`.
 *
 * The dorsal stream: Spt holds the phoneme lines heard and the arcuate drives Broca's phoneme band (learned by
 * babbling: the sound held while she hears herself, onto the phoneme she produced). The ventral stream's end: the ATL
 * hub over IT, the word lines heard, the auditory association area and what S1 felt per region; its concepts join the
 * auditory half of the sensory hub and its word readout is the naming drive onto Broca's word band. DIVA's error maps
 * tell the speech cerebellum's olive and calibrate the articulatory band. The motor system: the skeleton and its cord,
 * M1 and premotor cortex, the saccadic brainstem and the facial nucleus ([act]).
 */
class AetherLanguageSystem(v3Dim: Int, temporalDim: Int, seed: Long) {
    private val t = AetherTuning
    val dorsal = AetherLanguage.DorsalStream(t.phonemeBandWidth)
    val atl = AetherSemantics("brain", listOf("vision" to v3Dim, "word" to t.wordBandWidth, "sound" to temporalDim,
        "touch" to AetherSomatosensory.REGIONS.size), seed = seed + 30)
    val audError = AetherSpeechMotor.ErrorMap(t.speechNMels, t.divaAudSpread.toDouble())
    val somError = AetherSpeechMotor.ErrorMap(t.speechNMels)
    val calibration = AetherSpeechMotor.ErrorMap(t.speechNMels)
    val motor = AetherMotor.Motor("brain", seed + 31)
    val eyes = AetherMotor.Saccades("brain", seed + 32)
    val face = AetherMotor.Face()
    /** SMG's somatosensory targets [phoneme][mel] and how settled each is. */
    val somTarget = FloatArray(t.phonemeBandWidth * t.speechNMels)
    val somConfidence = FloatArray(t.phonemeBandWidth)
    val afDrive = FloatArray(t.phonemeBandWidth)
    val nameDrive = FloatArray(t.wordBandWidth)
    var learning = false
    /** Where she looks (degrees, head-centred), and where the colliculus has sent her next. */
    val gaze = FloatArray(2)
    var gazeGoal: FloatArray? = null
    val reachGoals = HashMap<Int, FloatArray>()
    var postureGoals: FloatArray? = null
    var lastPose: Map<String, Any>? = null
    private val seedL = seed

    fun persisted(): List<FloatArray> = dorsal.persisted() + atl.persisted() + listOf(somTarget, somConfidence) + motor.persisted()

    fun reset() {
        dorsal.reset(); atl.reset(); audError.reset(); somError.reset(); calibration.reset()
        afDrive.fill(0f); nameDrive.fill(0f)
    }

    /** Spt over the phoneme lines heard; the arcuate's drive for this pass; babbling's learning. */
    fun dorsalPass(heard: SpikeSequence, prevBroca: FloatArray, lesions: Set<String>) {
        val lo = t.phonemeBandLow
        if (lo + t.phonemeBandWidth > heard.c) return
        dorsal.beginPass()
        for (s in 0 until heard.steps) dorsal.step(heard[s].data, lo)
        val held = dorsal.held()
        val drive = if ("arcuate" in lesions) FloatArray(t.phonemeBandWidth) else dorsal.drive(held)
        drive.copyInto(afDrive)
        if (learning) dorsal.learn(held, FloatArray(t.phonemeBandWidth) { prevBroca[lo + it].coerceIn(0f, 1f) })
    }

    /** The ATL hub over its spokes; returns the audio thought with its concepts joined. */
    fun semanticPass(audioThought: SpikeSequence, itSpikes: SpikeSequence?, heard: SpikeSequence, touch: FloatArray, lesions: Set<String>): SpikeSequence {
        val steps = audioThought.steps
        val parts = HashMap<String, FloatArray>()
        parts["sound"] = FloatArray(audioThought.c) { i -> var s = 0f; for (q in 0 until steps) s += audioThought[q].data[i]; s / steps }
        parts["touch"] = touch.copyOf()
        if (itSpikes != null) parts["vision"] = FloatArray(itSpikes.c) { i -> var s = 0f; for (q in 0 until steps) s += itSpikes[q].data[i]; s / steps }
        val lo = t.wordBandLow
        if (lo + t.wordBandWidth <= heard.c) parts["word"] = FloatArray(t.wordBandWidth) { i -> var s = 0f
            for (q in 0 until steps) s += heard[q].data[lo + i].coerceIn(0f, 1f); s / steps }
        if ("atl" in lesions) { nameDrive.fill(0f); return audioThought }
        val x = atl.joined(parts)
        val drive = atl.match(x)
        val sum = FloatArray(atl.n)
        val spikes = Array(steps) { atl.step(drive); for (j in 0 until atl.n) sum[j] += atl.hub.spikes[j]; atl.hub.spikes.copyOf() }
        val hz = (1000.0 / AetherCells.dtMs()).toFloat()
        val rates = FloatArray(atl.n) { (sum[it] / steps * hz / t.atlRefHz).coerceIn(0f, 1f) }
        atl.readout(rates, "word").let { r -> for (i in r.indices) nameDrive[i] = max(r[i], 0f) }
        if (learning) atl.learnOnline(x, rates)
        val out = SpikeSequence(steps, audioThought.c, 1, 1)
        for (q in 0 until steps) for (i in 0 until audioThought.c) {
            out[q].data[i] = (audioThought[q].data[i] + t.atlConceptGain * spikes[q][i % atl.n]).coerceIn(0f, 1f)
        }
        return out
    }

    /** The arcuate's and the ATL's currents onto Broca's phoneme and word bands. */
    fun brocaBias(width: Int): FloatArray {
        val out = FloatArray(width)
        if (t.phonemeBandLow + t.phonemeBandWidth <= width) for (i in 0 until t.phonemeBandWidth) out[t.phonemeBandLow + i] += t.langAfGain * afDrive[i]
        if (t.wordBandLow + t.wordBandWidth <= width) for (i in 0 until t.wordBandWidth) out[t.wordBandLow + i] += t.atlNameGain * nameDrive[i]
        return out
    }

    /** DIVA's error maps over a pass (`_speech_errors`): the motor error per mel channel [steps][mels]. */
    fun speechErrors(intended: Array<FloatArray>, heardM: Array<FloatArray>, phonemes: Array<FloatArray>, speaking: Float): Array<FloatArray> {
        val steps = intended.size; val mels = t.speechNMels; val nPh = t.phonemeBandWidth
        val aud = Array(steps) { audError.step(heardM[it], intended[it], speaking, t.divaErrDeadzone) }
        var confSum = 0f
        val targets = Array(steps) { FloatArray(mels) }
        val weights = FloatArray(steps)
        for (s in 0 until steps) {
            var w = 0f; var c = 0f
            for (p in 0 until nPh) { val v = phonemes[s][p].coerceIn(0f, 1f); w += v; c += v * somConfidence[p]
                for (m in 0 until mels) targets[s][m] += v * somTarget[p * mels + m] }
            weights[s] = w
            confSum += c / max(w, 1e-6f)
        }
        val region = t.divaErrDeadzone + (1f - confSum / steps) * t.divaRegionMax
        val som = Array(steps) { s ->
            val tg = FloatArray(mels) { targets[s][it] / max(weights[s], 1e-6f) }
            somError.step(intended[s], tg, speaking * (if (weights[s] > 0f) 1f else 0f), region)
        }
        if (learning) {
            val meanPh = FloatArray(nPh); val made = FloatArray(mels)
            var errAbs = 0f
            for (s in 0 until steps) {
                for (p in 0 until nPh) meanPh[p] += phonemes[s][p].coerceIn(0f, 1f) / steps
                for (m in 0 until mels) { made[m] += intended[s][m] / steps; errAbs += abs(aud[s][m]) }
            }
            val success = (1f - errAbs / (steps * mels) / t.divaSuccessError).coerceIn(0f, 1f)
            for (p in 0 until nPh) {
                val w = meanPh[p] * speaking * success
                if (w <= 0f) continue
                val norm = max(w, 1e-6f)
                for (m in 0 until mels) somTarget[p * mels + m] += t.divaTargetRate * w * made[m] / norm - t.divaTargetRate * somTarget[p * mels + m]
                somConfidence[p] += t.divaTargetRate * ((w * success) / norm - somConfidence[p])
            }
        }
        return Array(steps) { s -> FloatArray(mels) { t.divaGAud * aud[s][it] + t.divaGSom * som[s][it] } }
    }

    /** The calibration's error (`calibrate_articulation`'s auditory error map): signed per frame and mel channel. */
    fun calibrationError(made: Array<FloatArray>, meant: Array<FloatArray>, k: Int): Array<FloatArray> =
        Array(made.size) { f ->
            val acc = FloatArray(t.speechNMels)
            repeat(k) { val e = calibration.step(made[f], meant[f], 1f, t.divaErrDeadzone); for (m in acc.indices) acc[m] += e[m] / k }
            acc
        }

    fun reach(side: Int, x: Float?, y: Float?) { if (x == null || y == null) reachGoals.remove(side) else reachGoals[side] = floatArrayOf(x, y) }

    fun holdPosture(angles: Map<String, Float>) {
        val goals = postureGoals ?: FloatArray(AetherMotor.N_DOF) { (motor.theta[it] / AetherMotor.DEG).toFloat() }
        for ((name, v) in angles) goals[AetherMotor.DOFS.indexOfFirst { it.name == name }] = v
        postureGoals = goals
    }

    /** Motor babbling, and S1's proprioceptive map from the postures it passes through (`babble`). */
    fun babble(senses: AetherSenses?, trials: Int = t.motBabbleTrials) {
        val info = motor.babble(DevStream(seedL, "brain/babble"), trials)
        val s1 = senses?.s1 ?: return
        val ranges = s1.body.ranges
        val samples = Array(info.postures.size) { k -> DoubleArray(ranges.size) { j -> (ranges[j][0] + ranges[j][1]) / 2.0 }.also { a ->
            for ((q, dof) in AetherMotor.DOFS.withIndex()) if (dof.s1 >= 0) a[dof.s1] = info.postures[k][q].coerceIn(ranges[dof.s1][0], ranges[dof.s1][1]) } }
        s1.developProprioception(samples)
    }

    /** Between passes (`act`): the eyes, head, arms and face for [steps] ms, then S1 feels the posture. Returns the pose. */
    fun act(senses: AetherSenses?, prevBroca: FloatArray, fear: Float, joy: Float, lesions: Set<String>, steps: Int = t.motorActMs): Map<String, Any> {
        if (!motor.forwardGain.any { it != 0f }) babble(senses)
        val names = AetherMotor.DOFS.map { it.name }
        val goals = postureGoals?.copyOf() ?: FloatArray(AetherMotor.N_DOF) { (motor.theta[it] / AetherMotor.DEG).toFloat() }
        var eyeGoal = eyes.eye.copyOf()
        val yaw = names.indexOf("neck_yaw"); val pitch = names.indexOf("neck_pitch")
        gazeGoal?.let { gg ->
            val shift = floatArrayOf(gg[0] - (goals[yaw] + eyes.eye[0]), gg[1] - (goals[pitch] + eyes.eye[1]))
            for ((i, j) in intArrayOf(yaw, pitch).withIndex()) {
                goals[j] += sign(shift[i]) * max(abs(shift[i]) - t.ocuHeadFreeDeg, 0f) * t.ocuHeadShare
            }
            for (j in goals.indices) goals[j] = goals[j].coerceIn(AetherMotor.DOFS[j].lo.toFloat(), AetherMotor.DOFS[j].hi.toFloat())
            eyeGoal = floatArrayOf((gg[0] - goals[yaw]).coerceIn(-t.ocuRangeDeg, t.ocuRangeDeg), (gg[1] - goals[pitch]).coerceIn(-t.ocuRangeDeg, t.ocuRangeDeg))
            gazeGoal = null
        }
        val hands = FloatArray(4) { Float.NaN }
        for ((side, xy) in reachGoals) { hands[2 * side] = xy[0]; hands[2 * side + 1] = xy[1] }
        val m1 = if ("m1" in lesions) 0f else 1f
        val roots = if ("dorsal_roots" in lesions) 0f else 1f
        val run = motor.run(steps, goals = goals, handGoals = hands, iaOn = roots, proprioOn = roots, m1On = m1)
        val (pos, _) = eyes.run(eyeGoal, steps)
        // The face: the viseme of the phoneme being said; fear on the brow, reward in a smile.
        val lo = t.phonemeBandLow
        var said = -1; var best = 0f
        if (lo + t.phonemeBandWidth <= prevBroca.size) for (p in 0 until t.phonemeBandWidth) if (prevBroca[lo + p] > best) { best = prevBroca[lo + p]; said = p }
        val voluntary = if (said >= 0 && said < VISEMES.size) VISEMES[said].copyOf() else FloatArray(AetherMotor.AUS.size)
        val emotional = FloatArray(AetherMotor.AUS.size)
        emotional[AetherMotor.AUS.indexOf("brow")] = (fear * 2f).coerceIn(0f, 1f)
        emotional[AetherMotor.AUS.indexOf("frown")] = (fear * 2f).coerceIn(0f, 1f)
        emotional[AetherMotor.AUS.indexOf("smile")] = (joy * 2f).coerceIn(0f, 1f)
        val cortex = floatArrayOf(if ("m1" in lesions || "m1_face_l" in lesions) 0f else 1f, if ("m1" in lesions || "m1_face_r" in lesions) 0f else 1f,
            if ("cma" in lesions) 0f else 1f)
        val au = face.run(voluntary, emotional, steps, cortex)
        // S1 feels the posture reached.
        senses?.let { sv ->
            val angles = Array(steps) { s -> DoubleArray(AetherSomatosensory.JOINTS.size) { j ->
                val dof = AetherMotor.DOFS.indexOfFirst { it.s1 == j }
                if (dof >= 0) run.angles[s][dof].toDouble() else 0.0.coerceIn(AetherSomatosensory.JOINTS[j].second, AetherSomatosensory.JOINTS[j].third) } }
            sv.feel(emptyList(), angles, steps)
        }
        val last = run.angles[steps - 1]
        gaze[0] = pos[steps - 1][0] + last[yaw]; gaze[1] = pos[steps - 1][1] + last[pitch]
        val pose = LinkedHashMap<String, Any>()
        for ((k, n) in names.withIndex()) pose[n] = last[k]
        pose["gaze"] = floatArrayOf(gaze[0], gaze[1])
        pose["eyes"] = floatArrayOf(pos[steps - 1][0], pos[steps - 1][1])
        val f = LinkedHashMap<String, Float>()
        for ((i, side) in listOf("l", "r").withIndex()) for ((k, a) in AetherMotor.AUS.withIndex()) f["${a}_$side"] = au[steps - 1][k + AetherMotor.AUS.size * i]
        pose["face"] = f
        lastPose = pose
        AetherPoseBus.publish(AetherPoseBus.Pose(last.copyOf(), gaze.copyOf(), pos[steps - 1].copyOf(), au[steps - 1].copyOf()))
        return pose
    }

    companion object {
        /** The face's voluntary command for saying each phoneme line (`core/motor.py::visemes`; the parity test checks it). */
        val VISEMES = arrayOf(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0.4f, 0.04f, 0f, 0f), floatArrayOf(0f, 0f, 0.4f, 0.28f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.56f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.82f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.96f, 1f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.64f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 0.38f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 0.1f, 1f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.78f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.48f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.56f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.96f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 0.64f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 0.96f, 1f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.64f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 0.12f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 0.2f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.1f, 1f, 0f), floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.3f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.1f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.3f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.1f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.3f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.1f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.3f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.2f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.3f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.2f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.3f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.2f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.3f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.2f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.5f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0.3f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.2f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f))
    }
}
