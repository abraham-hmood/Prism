package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Motor control -- AetherCortex's `core/motor.py` (Phase 9): the avatar's skeleton (neck, arms and hands) as damped
 * joints with agonist/antagonist muscles; the spinal cord (Ia afferents, alpha motoneurons recruited by size, Ia
 * interneurons for reciprocal inhibition, Renshaw cells, tendon organ inhibition); M1's arm area (direction- and
 * posture-tuned cells mapped onto shoulder and elbow rotations by babbling) and single-joint areas (push-pull, a
 * learned gain), premotor goals through VITE's difference vector and GO signal, the posture integrator, and area 5's
 * Smith-predictor estimate; the saccadic brainstem ([Saccades]); the facial nucleus ([Face]). One body per
 * [Motor] instance (the Python port's batch rows are separate instances).
 */
object AetherMotor {
    private val t = AetherTuning
    const val DEG = PI / 180.0

    /** Name, lower and upper limit, rest (degrees), inertia (kg m^2), S1 joint (somatosensory SOMA_JOINTS) or -1. */
    class Dof(val name: String, val lo: Double, val hi: Double, val rest: Double, val inertia: Double, val s1: Int)

    val DOFS = listOf(Dof("neck_yaw", -70.0, 70.0, 0.0, 0.015, -1), Dof("neck_pitch", -40.0, 50.0, 0.0, 0.015, 0),
        Dof("shoulder_l", -30.0, 150.0, 5.0, 0.08, 1), Dof("elbow_l", 0.0, 145.0, 10.0, 0.04, 2),
        Dof("wrist_l", -70.0, 70.0, 0.0, 0.004, 3), Dof("fingers_l", 0.0, 90.0, 20.0, 0.002, 4),
        Dof("shoulder_r", -30.0, 150.0, 5.0, 0.08, -1), Dof("elbow_r", 0.0, 145.0, 10.0, 0.04, -1),
        Dof("wrist_r", -70.0, 70.0, 0.0, 0.004, -1), Dof("fingers_r", 0.0, 90.0, 20.0, 0.002, -1))
    val N_DOF = DOFS.size
    /** Each arm's (shoulder, elbow) joints: left, right. */
    val ARMS = arrayOf(intArrayOf(2, 3), intArrayOf(6, 7))
    const val UPPER_ARM = 0.30
    const val FOREARM = 0.33

    /** The hand in the sagittal plane (m, from the shoulder; x forward, y up), angles in radians. */
    fun handPosition(shoulder: Double, elbow: Double): DoubleArray =
        doubleArrayOf(UPPER_ARM * sin(shoulder) + FOREARM * sin(shoulder + elbow), -UPPER_ARM * cos(shoulder) - FOREARM * cos(shoulder + elbow))

    private fun hz() = (1000.0 / AetherCells.dtMs()).toFloat()

    class Run(val angles: Array<FloatArray>, val estimate: Array<FloatArray>, val arm: Array<FloatArray>, val mn: Array<FloatArray>,
              val ia: Array<FloatArray>, val command: Array<FloatArray>, val plan: Array<FloatArray>, val iaIn: Array<FloatArray>)

    class Motor(val name: String, seed: Long = 0L) {
        val d = N_DOF
        val m = 2 * d
        val lo = FloatArray(d) { (DOFS[it].lo * DEG).toFloat() }
        val hi = FloatArray(d) { (DOFS[it].hi * DEG).toFloat() }
        val rest = FloatArray(d) { (DOFS[it].rest * DEG).toFloat() }
        val inertia = FloatArray(d) { DOFS[it].inertia.toFloat() }
        private val loD = DoubleArray(d) { DOFS[it].lo * DEG }
        private val hiD = DoubleArray(d) { DOFS[it].hi * DEG }
        val mnPer = t.motMnPer; val iaPer = t.motIaPer; val inPer = t.motInPer; val rcPer = t.motRcPer
        val cells = t.motM1Cells; val jointPer = t.motJointPer
        val ia = AetherPopulations.Pop("rgc", m * iaPer)
        val mn = AetherPopulations.Pop("mn", m * mnPer)
        val ian = AetherPopulations.Pop("bc", m * inPer)
        val rc = AetherPopulations.Pop("bc", m * rcPer)
        val arm = AetherPopulations.Pop("ctx", 2 * cells)
        val joint = AetherPopulations.Pop("ctx", 2 * d * jointPer)
        val pd = DoubleArray(cells) { 2.0 * PI * (it % t.motM1Directions) / t.motM1Directions }
        val pref: Array<DoubleArray> = Array(cells) { k ->
            val npo = t.motM1Postures
            val g = k / t.motM1Directions
            doubleArrayOf((0.0 + 120.0 * (g / npo) / (npo - 1)) * DEG, (15.0 + 120.0 * (g % npo) / (npo - 1)) * DEG)
        }
        private val pdF = FloatArray(cells) { pd[it].toFloat() }
        private val prefF = Array(cells) { floatArrayOf(pref[it][0].toFloat(), pref[it][1].toFloat()) }
        /** [arm][cells][2] (shoulder, elbow rotation, rad/s per unit rate). */
        val wArm = FloatArray(2 * cells * 2)
        val wJoint = FloatArray(d)
        val forwardGain = FloatArray(d); val forwardPassive = FloatArray(d); val forwardBias = FloatArray(d)
        val recruit = FloatArray(m * mnPer) { (it % mnPer) * t.motMnRecruitPa }
        val jitterArm: FloatArray
        val jitterJoint: FloatArray
        val baseArm = FloatArray(2 * cells)
        val baseJoint = FloatArray(2 * d)
        val depth = maxOf(t.motIaDelayMs, t.motEffDelayMs, t.motCstDelayMs, t.motProprioDelayMs) + 1
        private val width = 2 * d + 3 * m

        // The body's state between runs.
        val theta = rest.copyOf(); val omega = FloatArray(d); val act = FloatArray(m); val est = rest.copyOf()
        private val buf = Array(depth) { FloatArray(width) }
        private val wPred = FloatArray(d); private val trMn = FloatArray(m); private val trArm = FloatArray(2 * cells)
        private val trJoint = FloatArray(2 * d * jointPer); private val pIn = FloatArray(m); private val pRc = FloatArray(m)
        private val integ = FloatArray(d)
        /** Premotor cortex's present-position command (radians): the plan the limb is pulled onto. */
        val ppv = FloatArray(d)
        var started = false; private set

        init {
            val rand = DevStream(seed, "motor/$name")
            val ua = AetherPopulations.uniform(rand, 0, 2 * cells)
            jitterArm = FloatArray(2 * cells) { (ua[it] - 0.5f) * 2.0f * t.motM1JitterPa }
            val uj = AetherPopulations.uniform(rand, 10000, 2 * d * jointPer)
            jitterJoint = FloatArray(uj.size) { (uj[it] - 0.5f) * 2.0f * t.motM1JitterPa }
        }

        fun persisted(): List<FloatArray> = listOf(wArm, wJoint, forwardGain, forwardPassive, forwardBias, baseArm, baseJoint)

        /** The body at rest at [posture] (radians): muscles relaxed, the estimate right (`initial`). */
        fun place(posture: FloatArray) {
            ia.reset(); mn.reset(); ian.reset(); rc.reset(); arm.reset(); joint.reset()
            posture.copyInto(theta); posture.copyInto(est); omega.fill(0f); act.fill(0f)
            for (row in buf) { row.fill(0f); posture.copyInto(row); for (q in 0 until m) row[d + q] = t.motCocontraction }
            wPred.fill(0f); trMn.fill(0f); trArm.fill(0f); trJoint.fill(0f); pIn.fill(0f); pRc.fill(0f); integ.fill(0f); ppv.fill(0f)
            started = true
        }

        private fun spindles(cmd: FloatArray): FloatArray = FloatArray(m) { q ->
            val j = q / 2
            val mid = ((loD[j] + hiD[j]) / 2.0).toFloat(); val half = ((hiD[j] - loD[j]) / 2.0).toFloat()
            val x = (theta[j] - mid) / half; val v = omega[j] / half
            val sgn = if (q % 2 == 0) -1f else 1f
            val length = sgn * x * t.somaMuscleStretch; val vel = sgn * v * t.somaMuscleStretch
            val drive = t.somaIaBase + t.somaIaLen * length + t.somaIaVel * sign(vel) * sqrt(abs(vel) + 1e-12f)
            t.motIaGain * max(drive + t.motGamma * t.motWCst * cmd[q], 0f)
        }

        /** One ms (`_body`); [babble] (a fixed corticospinal command) replaces the cortex's when given. Returns the step's
         * (theta, est, arm spikes, mn fractions, ia fractions, command). */
        fun step(tt: Int, goals: FloatArray, handGoal: FloatArray, handMode: FloatArray, ext: FloatArray?, iaOn: Float, proprioOn: Float,
                 m1On: Float, babble: FloatArray? = null): Array<FloatArray> {
            val tMs = tt * t.simDtMs
            val xg = (tMs / t.motGoTauMs).pow(t.motGoPower)
            val go = t.motGoMax * xg / (1f + xg)
            val h = t.simDtMs / 1000f
            val reached = buf[depth - 1 - (t.motCstDelayMs + t.motEffDelayMs)]
            val lagMs = t.motPlantTauMs + 0.5f * (t.motTauActMs + t.motTauDeactMs) + t.motMnTauMs
            for (j in 0 until d) {
                val expected = forwardGain[j] * (reached[d + 2 * j] - reached[d + 2 * j + 1]) + (forwardPassive[j] * est[j] + forwardBias[j])
                wPred[j] = wPred[j] + (t.simDtMs / lagMs) * (expected - wPred[j])
            }
            val lag = t.motProprioDelayMs
            val felt = buf[depth - 1 - lag]
            for (j in 0 until d) {
                val fm = est[j] + h * wPred[j]
                var since = 0f
                for (r in depth - lag until depth) since += buf[r][d + 3 * m + j]
                since = h * (since + wPred[j])
                est[j] = proprioOn * (felt[j] + since) + (1f - proprioOn) * fm
            }
            // Where the limb will be once the commands already sent have acted (the forward model's look-ahead).
            val sent = buf[depth - 1]
            val ahead = FloatArray(d) { j ->
                est[j] + (lagMs / 1000f) * (forwardGain[j] * (sent[d + 2 * j] - sent[d + 2 * j + 1]) + (forwardPassive[j] * est[j] + forwardBias[j]) - wPred[j]) +
                    (lagMs / 1000f) * wPred[j]
            }
            // VITE and DIRECT: premotor cortex's present-position command (one per joint) moves towards the goal at the
            // GO signal times the difference vector; a reaching arm's difference vector is spatial (the plan's hand
            // against the target), coded by the arm area and turned into rotations by the learned map.
            if (tt == 0) ahead.copyInto(ppv)
            val move = FloatArray(d) { go * (goals[it] - ppv[it]) }
            val armDrive = FloatArray(2 * cells)
            for (k in 0..1) {
                val si = ARMS[k][0]; val ei = ARMS[k][1]
                val hx = UPPER_ARM.toFloat() * sin(ppv[si]) + FOREARM.toFloat() * sin(ppv[si] + ppv[ei])
                val hy = -UPPER_ARM.toFloat() * cos(ppv[si]) - FOREARM.toFloat() * cos(ppv[si] + ppv[ei])
                val vx = go * (handGoal[2 * k] - hx); val vy = go * (handGoal[2 * k + 1] - hy)
                val speed = sqrt(vx * vx + vy * vy)
                val ang = atan2(vy, vx)
                for (c in 0 until cells) {
                    val dq0 = ppv[si] - prefF[c][0]; val dq1 = ppv[ei] - prefF[c][1]
                    val gain = exp(-0.5f * (dq0 * dq0 + dq1 * dq1) / (t.motM1PostureWidth * t.motM1PostureWidth))
                    val tune = 0.5f * (1f + cos(ang - pdF[c]))
                    armDrive[k * cells + c] = t.motM1BasePa + t.motM1Pa * speed * tune * gain * handMode[k] + jitterArm[k * cells + c]
                }
            }
            val dE = AetherPopulations.decay(t.langTauExcMs); val dI = AetherPopulations.decay(t.langTauInhMs)
            arm.step(null, null, { armDrive[it] * m1On }, dE, dI)
            val dtr = AetherPopulations.decay(t.motM1TauMs)
            val hzv = hz()
            for (q in trArm.indices) trArm[q] = trArm[q] * dtr + (1f - dtr) * arm.spikes[q]
            for (k in 0..1) {
                val si = ARMS[k][0]; val ei = ARMS[k][1]
                var rs = 0f; var re = 0f
                for (c in 0 until cells) {
                    val r = trArm[k * cells + c] * hzv / t.motM1RefHz - baseArm[k * cells + c]
                    rs += r * wArm[(k * cells + c) * 2]; re += r * wArm[(k * cells + c) * 2 + 1]
                }
                val hm = handMode[k]
                move[si] = move[si] * (1f - hm) + hm * rs
                move[ei] = move[ei] * (1f - hm) + hm * re
            }
            val wDes = FloatArray(d)
            for (j in 0 until d) {
                ppv[j] = ppv[j] + h * move[j]
                // The posture integrator: the limb's residual against the plan, near it.
                val residual = ppv[j] - ahead[j]
                val engaged = exp(-abs(residual) / t.motIntegratorRange)
                integ[j] = (integ[j] + h * t.motGoHold * residual * engaged * m1On).coerceIn(-t.motIntegratorMax, t.motIntegratorMax)
                wDes[j] = move[j] + t.motGoHold * residual + t.motIntegratorGain * integ[j]
            }
            joint.step(null, null, { q -> val g = q / jointPer; val j = g / 2
                val jd = if (g % 2 == 0) max(wDes[j], 0f) else max(-wDes[j], 0f)
                ((t.motM1BasePa + t.motJointPa * jd) + jitterJoint[q]) * m1On }, dE, dI)
            for (q in trJoint.indices) trJoint[q] = trJoint[q] * dtr + (1f - dtr) * joint.spikes[q]
            val cmd = FloatArray(m)
            for (j in 0 until d) {
                var rp = 0f; var rm = 0f
                for (c in 0 until jointPer) { rp += trJoint[(2 * j) * jointPer + c]; rm += trJoint[(2 * j + 1) * jointPer + c] }
                rp = rp / jointPer * hzv / t.motM1RefHz - baseJoint[2 * j]
                rm = rm / jointPer * hzv / t.motM1RefHz - baseJoint[2 * j + 1]
                val u = wJoint[j] * (rp - rm)
                val hold = -(forwardPassive[j] * ppv[j] + forwardBias[j]) / max(forwardGain[j], 1e-3f)
                cmd[2 * j] = t.motCocontraction + max(hold, 0f) * m1On + max(u, 0f)
                cmd[2 * j + 1] = t.motCocontraction + max(-hold, 0f) * m1On + max(-u, 0f)
            }
            // The spinal cord.
            val cst = buf[depth - 1 - t.motCstDelayMs]
            val iaLate = buf[depth - 1 - t.motIaDelayMs]
            val sp = spindles(cmd)
            ia.step(null, null, { sp[it / iaPer] }, AetherPopulations.decay(5f), AetherPopulations.decay(5f))
            val iaFrac = FloatArray(m) { q -> var s = 0f; for (c in 0 until iaPer) s += ia.spikes[q * iaPer + c]; s / iaPer * iaOn }
            mn.step(FloatArray(m * mnPer) { t.motWIaMn * iaLate[d + m + it / mnPer] * iaPer },
                FloatArray(m * mnPer) { val q = it / mnPer; val anta = if (q % 2 == 0) q + 1 else q - 1; t.motWInMn * pIn[anta] + t.motWRcMn * pRc[q] },
                { val q = it / mnPer; t.motMnTonic + t.motWCst * cst[d + q] - t.motWIb * act[q] - recruit[it] }, dE, dI)
            val mnFrac = FloatArray(m) { q -> var s = 0f; for (c in 0 until mnPer) s += mn.spikes[q * mnPer + c]; s / mnPer }
            ian.step(FloatArray(m * inPer) { t.motWIaIn * iaLate[d + m + it / inPer] * iaPer }, FloatArray(m * inPer) { t.motWRcIn * pRc[it / inPer] },
                { t.motWCstIn * cst[d + it / inPer] }, dE, dI)
            rc.step(FloatArray(m * rcPer) { t.motWMnRc * mnFrac[it / rcPer] * mnPer }, null, { 0f }, dE, dI)
            for (q in 0 until m) {
                var s = 0f; for (c in 0 until inPer) s += ian.spikes[q * inPer + c]; pIn[q] = s / inPer
                var r = 0f; for (c in 0 until rcPer) r += rc.spikes[q * rcPer + c]; pRc[q] = r / rcPer
            }
            val dmn = AetherPopulations.decay(t.motMnTauMs)
            for (q in 0 until m) trMn[q] = trMn[q] * dmn + (1f - dmn) * mnFrac[q]
            val driveLate = buf[depth - 1 - t.motEffDelayMs]
            for (q in 0 until m) {
                val u = driveLate[d + 2 * m + q].coerceIn(0f, 1.5f)
                val tau = if (u > act[q]) t.motTauActMs else t.motTauDeactMs
                act[q] = act[q] + t.simDtMs * (u - act[q]) / tau
            }
            // The joints.
            for (j in 0 until d) {
                val diff = act[2 * j] - act[2 * j + 1]
                var acc = (t.motMaxSpeed * diff - omega[j] - (theta[j] - rest[j]) / t.motStiffTauS) / (t.motPlantTauMs / 1000f)
                if (ext != null) acc += ext[j] / inertia[j]
                omega[j] = omega[j] + h * acc
                theta[j] = theta[j] + h * omega[j]
                val stop = (if (theta[j] < lo[j] && omega[j] < 0f) 1f else 0f) + (if (theta[j] > hi[j] && omega[j] > 0f) 1f else 0f)
                omega[j] = omega[j] * (1f - stop)
                theta[j] = theta[j].coerceIn(lo[j], hi[j])
            }
            val row = buf[0]
            for (r in 0 until depth - 1) buf[r] = buf[r + 1]
            buf[depth - 1] = row
            theta.copyInto(row, 0); (babble ?: cmd).let { c -> for (q in 0 until m) row[d + q] = if (babble != null) t.motCocontraction + c[q] else c[q] }
            iaFrac.copyInto(row, d + m)
            for (q in 0 until m) row[d + 2 * m + q] = trMn[q] * hzv / t.motRefHz
            wPred.copyInto(row, d + 3 * m)
            return arrayOf(theta.copyOf(), est.copyOf(), arm.spikes.copyOf(), mnFrac, iaFrac, cmd, ppv.copyOf(), pIn.copyOf())
        }

        /** [steps] ms (`run`): joint goals (degrees; null: where each joint is), hand goals (x, y per arm, NaN for no
         * reach), external torques per step [T][d] (N m), from [start] (degrees) or carrying on from the last run. */
        fun run(steps: Int, goals: FloatArray? = null, handGoals: FloatArray? = null, ext: Array<FloatArray>? = null, start: FloatArray? = null,
                iaOn: Float = 1f, proprioOn: Float = 1f, m1On: Float = 1f): Run {
            if (start != null) place(FloatArray(d) { (start[it] * DEG).toFloat() }) else if (!started) place(rest.copyOf())
            val g = if (goals != null) FloatArray(d) { (goals[it] * DEG).toFloat() } else theta.copyOf()
            val hg = FloatArray(4); val mode = FloatArray(2)
            if (handGoals != null) for (k in 0..1) if (!handGoals[2 * k].isNaN()) { mode[k] = 1f; hg[2 * k] = handGoals[2 * k]; hg[2 * k + 1] = handGoals[2 * k + 1] }
            val out = Array(8) { arrayOfNulls<FloatArray>(steps) }
            for (s in 0 until steps) {
                val e = ext?.let { it[min(s, it.size - 1)] }
                val r = step(s, g, hg, mode, e, iaOn, proprioOn, m1On)
                for (k in 0 until 8) out[k][s] = r[k]
            }
            fun deg(a: Array<FloatArray?>) = Array(steps) { s -> FloatArray(d) { (a[s]!![it] / DEG).toFloat() } }
            @Suppress("UNCHECKED_CAST")
            return Run(deg(out[0]), deg(out[1]), out[2] as Array<FloatArray>, out[3] as Array<FloatArray>, out[4] as Array<FloatArray>,
                out[5] as Array<FloatArray>, deg(out[6]), out[7] as Array<FloatArray>)
        }

        /** The hand (m) from angles in degrees, for arm [side] (0 left, 1 right). */
        fun hand(anglesDeg: FloatArray, side: Int = 0): DoubleArray =
            handPosition(anglesDeg[ARMS[side][0]] * DEG, anglesDeg[ARMS[side][1]] * DEG)

        /** The M1 cells' mean rates under constant drives (`m1_rates`). */
        fun m1Rates(driveArm: FloatArray, driveJoint: FloatArray, steps: Int = 200, settle: Int = 50): Pair<FloatArray, FloatArray> {
            arm.reset(); joint.reset()
            val sa = FloatArray(2 * cells); val sj = FloatArray(2 * d * jointPer)
            val dE = AetherPopulations.decay(t.langTauExcMs); val dI = AetherPopulations.decay(t.langTauInhMs)
            for (s in 0 until steps) {
                arm.step(null, null, { driveArm[it] + jitterArm[it] }, dE, dI)
                joint.step(null, null, { driveJoint[it] + jitterJoint[it] }, dE, dI)
                if (s >= settle) { for (q in sa.indices) sa[q] += arm.spikes[q]; for (q in sj.indices) sj[q] += joint.spikes[q] }
            }
            val scale = hz() / t.motM1RefHz / (steps - settle)
            return Pair(FloatArray(sa.size) { sa[it] * scale }, FloatArray(sj.size) { sj[it] * scale })
        }

        /** The arm area's drive (pA) for a desired hand velocity [v] at posture [q] (`arm_drive`), on doubles. */
        fun armDrive(v: DoubleArray, q: DoubleArray): DoubleArray {
            val speed = sqrt(v[0] * v[0] + v[1] * v[1])
            val ang = atan2(v[1], v[0])
            return DoubleArray(cells) { c ->
                val gain = exp(-0.5 * ((q[0] - pref[c][0]).pow(2) + (q[1] - pref[c][1]).pow(2)) / t.motM1PostureWidth.toDouble().pow(2))
                t.motM1BasePa + t.motM1Pa * speed * 0.5 * (1.0 + cos(ang - pd[c])) * gain
            }
        }

        class Babble(val speeds: Array<DoubleArray>, val postures: Array<DoubleArray>)

        /** Motor babbling (`babble`): random reciprocal commands onto the cord from random postures; the forward model,
         * the joint areas' gains and the arm areas' direction-to-rotation weights learn from what each movement was. */
        fun babble(stream: DevStream, trials: Int = t.motBabbleTrials, epochs: Int = 4, rate: Double = t.motBabbleRate.toDouble()): Babble {
            val uu = AetherPopulations.uniform(stream, 0, trials * d)
            val pos = AetherPopulations.uniform(stream, 100000, trials * d)
            val u = Array(trials) { k -> DoubleArray(d) { j -> ((uu[k * d + j] - 0.5f) * 2.0f * t.motBabbleCommand).toDouble() } }
            val babbleMs = t.motBabbleMs
            val early = babbleMs / 2
            val ang = Array(trials) { Array(2) { DoubleArray(d) } }               // the angles at `early` and at the end
            val mean = Array(trials) { DoubleArray(d) }
            val low = Array(trials) { DoubleArray(d) { Double.MAX_VALUE } }; val high = Array(trials) { DoubleArray(d) { -Double.MAX_VALUE } }
            val savedArm = wArm.copyOf(); val savedJoint = wJoint.copyOf()
            wArm.fill(0f); wJoint.fill(0f)
            val noHands = FloatArray(4); val noMode = FloatArray(2)
            for (k in 0 until trials) {
                val start = FloatArray(d) { j -> ((loD[j] + (0.2 + 0.6 * pos[k * d + j]) * (hiD[j] - loD[j])) / DEG * DEG).toFloat() }
                place(start)
                val cmd = FloatArray(m) { q -> val v = u[k][q / 2].toFloat(); if (q % 2 == 0) max(v, 0f) else max(-v, 0f) }
                for (r in buf) for (q in 0 until m) r[d + q] = cmd[q] + t.motCocontraction
                val goals = start.copyOf()
                for (s in 0 until babbleMs) {
                    step(s, goals, noHands, noMode, null, 1f, 1f, 0f, babble = cmd)
                    if (s == early) for (j in 0 until d) ang[k][0][j] = theta[j].toDouble()
                    if (s >= early) for (j in 0 until d) { mean[k][j] += theta[j].toDouble()
                        low[k][j] = minOf(low[k][j], theta[j].toDouble()); high[k][j] = maxOf(high[k][j], theta[j].toDouble()) }
                }
                for (j in 0 until d) { ang[k][1][j] = theta[j].toDouble(); mean[k][j] /= (babbleMs - early) }
            }
            wArm.fill(0f); savedArm.copyInto(wArm); savedJoint.copyInto(wJoint)
            val dur = (babbleMs - early) / 1000.0
            val w = Array(trials) { k -> DoubleArray(d) { j -> (ang[k][1][j] - ang[k][0][j]) / dur } }
            // The forward model.
            val fg = DoubleArray(d) { forwardGain[it].toDouble() }; val fp = DoubleArray(d) { forwardPassive[it].toDouble() }
            val fb = DoubleArray(d) { forwardBias[it].toDouble() }
            val margin = t.motBabbleMarginDeg * DEG
            val free = Array(trials) { k -> DoubleArray(d) { j -> if (low[k][j] > loD[j] + margin && high[k][j] < hiD[j] - margin) 1.0 else 0.0 } }
            // The delta rule on inputs of order one: the command against its babbled range, the angle about mid-range.
            val scale = t.motBabbleCommand.toDouble()
            val mid = DoubleArray(d) { (loD[it] + hiD[it]) / 2.0 }
            val gu = DoubleArray(d) { fg[it] * scale }; val gp = fp.copyOf(); val gb = DoubleArray(d) { fb[it] + fp[it] * mid[it] }
            repeat(t.motBabbleEpochs) {
                for (k in 0 until trials) for (j in 0 until d) {
                    val xu = u[k][j] / scale; val xc = mean[k][j] - mid[j]
                    val err = (w[k][j] - gu[j] * xu - gp[j] * xc - gb[j]) * free[k][j]
                    val norm = xu * xu + xc * xc + 1.0
                    gu[j] += rate * err * xu / norm; gp[j] += rate * err * xc / norm; gb[j] += rate * err / norm
                }
            }
            for (j in 0 until d) { forwardGain[j] = (gu[j] / scale).toFloat(); forwardPassive[j] = gp[j].toFloat()
                forwardBias[j] = (gb[j] - gp[j] * mid[j]).toFloat() }
            // (A joint stopped against its range during a babble taught nothing: `free` masks it out above and below.)
            // The rates the movements evoke.
            val rArm = Array(trials) { FloatArray(0) }; val rJoint = Array(trials) { FloatArray(0) }
            for (k in 0 until trials) {
                val dj = FloatArray(2 * d * jointPer) { q -> val g = q / jointPer; val j = g / 2
                    (t.motM1BasePa + t.motJointPa * (if (g % 2 == 0) max(w[k][j], 0.0) else max(-w[k][j], 0.0))).toFloat() }
                val da = FloatArray(2 * cells)
                for (side in 0..1) {
                    val si = ARMS[side][0]; val ei = ARMS[side][1]
                    val h0 = handPosition(ang[k][0][si], ang[k][0][ei]); val h1 = handPosition(ang[k][1][si], ang[k][1][ei])
                    val v = doubleArrayOf((h1[0] - h0[0]) / dur, (h1[1] - h0[1]) / dur)
                    val q = doubleArrayOf((ang[k][0][si] + ang[k][1][si]) / 2.0, (ang[k][0][ei] + ang[k][1][ei]) / 2.0)
                    val dr = armDrive(v, q)
                    for (c in 0 until cells) da[side * cells + c] = dr[c].toFloat()
                }
                val (ra, rj) = m1Rates(da, dj)
                rArm[k] = ra; rJoint[k] = rj
            }
            val (base, baseJ) = m1Rates(FloatArray(2 * cells) { t.motM1BasePa }, FloatArray(2 * d * jointPer) { t.motM1BasePa })
            base.copyInto(baseArm)
            for (g in 0 until 2 * d) { var s = 0f; for (c in 0 until jointPer) s += baseJ[g * jointPer + c]; baseJoint[g] = s / jointPer }
            val gj = DoubleArray(d) { wJoint[it].toDouble() }
            val pushPull = Array(trials) { k -> DoubleArray(d) { j ->
                var a = 0f; var b = 0f
                for (c in 0 until jointPer) { a += rJoint[k][(2 * j) * jointPer + c]; b += rJoint[k][(2 * j + 1) * jointPer + c] }
                ((a / jointPer - baseJoint[2 * j]) - (b / jointPer - baseJoint[2 * j + 1])).toDouble() } }
            val power = DoubleArray(d) { j -> var s = 0.0; var c = 0.0
                for (k in 0 until trials) { s += pushPull[k][j] * pushPull[k][j] * free[k][j]; c += free[k][j] }
                s / max(c, 1.0) + 1e-6 }
            repeat(epochs) { for (k in 0 until trials) for (j in 0 until d) { val x = pushPull[k][j]; gj[j] += rate * (u[k][j] - gj[j] * x) * x / power[j] * free[k][j] } }
            for (j in 0 until d) wJoint[j] = gj[j].toFloat()
            val wa = DoubleArray(wArm.size) { wArm[it].toDouble() }
            for (side in 0..1) {
                val si = ARMS[side][0]; val ei = ARMS[side][1]
                val r = Array(trials) { k -> DoubleArray(cells) { c -> (rArm[k][side * cells + c] - base[side * cells + c]).toDouble() } }
                repeat(epochs) {
                    for (k in 0 until trials) {
                        val ok = free[k][si] * free[k][ei]
                        var pw = 1e-6
                        for (c in 0 until cells) pw += r[k][c] * r[k][c]
                        val target = doubleArrayOf(w[k][si], w[k][ei])
                        for (o in 0..1) {
                            var p = 0.0
                            for (c in 0 until cells) p += r[k][c] * wa[(side * cells + c) * 2 + o]
                            val e = target[o] - p
                            for (c in 0 until cells) wa[(side * cells + c) * 2 + o] += rate * r[k][c] * e / pw * ok
                        }
                    }
                }
            }
            for (q in wa.indices) wArm[q] = wa[q].toFloat()
            started = false
            return Babble(w, Array(trials) { k -> DoubleArray(d) { ang[k][1][it] / DEG } })
        }
    }

    /** The saccadic brainstem (`Saccades`): positions in degrees, one observer. */
    class Saccades(val name: String, seed: Long = 0L) {
        val n = t.ocuEbnCells
        val ebn = AetherPopulations.Pop("ebn", 4 * n)
        val opn = AetherPopulations.Pop("ctx", t.ocuOpnCells)
        val jitter: FloatArray
        val eye = FloatArray(2)
        private val opnPrev = FloatArray(t.ocuOpnCells); private val tr = FloatArray(4 * n); private val ni = FloatArray(2)

        init {
            val u = AetherPopulations.uniform(DevStream(seed, "saccades/$name"), 0, 4 * n)
            jitter = FloatArray(4 * n) { (u[it] - 0.5f) * 2.0f * t.ocuJitterPa }
        }

        /** Eye position and velocity over [steps] ms towards [target] (deg), triggered at [triggerAt] ms. */
        fun run(target: FloatArray, steps: Int, triggerAt: Float = 0f, start: FloatArray? = null): Pair<Array<FloatArray>, Array<FloatArray>> {
            ebn.reset(); opn.reset(); opnPrev.fill(0f); tr.fill(0f)
            val e0 = start ?: eye.copyOf()
            e0.copyInto(ni); e0.copyInto(eye)
            val pos = Array(steps) { FloatArray(2) }; val vel = Array(steps) { FloatArray(2) }
            val dE = AetherPopulations.decay(t.langTauExcMs); val dI = AetherPopulations.decay(t.langTauInhMs)
            val d = AetherPopulations.decay(t.ocuEbnTauMs)
            val h = hz()
            for (s in 0 until steps) {
                val me0 = target[0] - ni[0]; val me1 = target[1] - ni[1]
                val err = floatArrayOf(max(me0, 0f), max(-me0, 0f), max(me1, 0f), max(-me1, 0f))
                val drive = FloatArray(4) { t.ocuEbnPa * (1f - exp(-err[it] / t.ocuEbnErrDeg)) }
                val tt = s * t.simDtMs
                val trig = if (tt >= triggerAt && tt < triggerAt + t.ocuTriggerMs) 1f else 0f
                var burst = 0f
                for (g in 0 until 4) { var sum = 0f; for (c in 0 until n) sum += tr[g * n + c]; burst = max(burst, sum / n) }
                burst *= h
                val latch = (if (burst > t.ocuLatchHz) 1f else 0f) * (if (max(abs(me0), abs(me1)) > t.ocuStopDeg) 1f else 0f)
                val tonic = t.ocuOpnTonicPa * (1f - max(trig, latch))
                opn.step(null, null, { tonic }, dE, dI)
                var o = 0f
                for (x in opnPrev) o += x
                o /= opnPrev.size
                ebn.step(null, FloatArray(4 * n) { t.ocuOpnPa * o }, { drive[it / n] + jitter[it] }, dE, dI)
                for (q in tr.indices) tr[q] = tr[q] * d + (1f - d) * ebn.spikes[q]
                val rate = FloatArray(4) { g -> var sum = 0f; for (c in 0 until n) sum += tr[g * n + c]; sum / n * h }
                val v0 = t.ocuVelPerHz * (rate[0] - rate[1]); val v1 = t.ocuVelPerHz * (rate[2] - rate[3])
                val step = t.simDtMs / 1000f
                ni[0] = ni[0] + step * v0; ni[1] = ni[1] + step * v1
                eye[0] = eye[0] + step * (v0 + (ni[0] - eye[0]) / (t.ocuPlantTauMs / 1000f))
                eye[1] = eye[1] + step * (v1 + (ni[1] - eye[1]) / (t.ocuPlantTauMs / 1000f))
                opn.spikes.copyInto(opnPrev)
                eye.copyInto(pos[s]); vel[s][0] = v0; vel[s][1] = v1
            }
            return Pair(pos, vel)
        }
    }

    val AUS = listOf("brow", "frown", "smile", "jaw", "round", "blink")
    val BILATERAL = booleanArrayOf(true, true, false, true, false, true)

    /** The facial nucleus (`Face`): action units per side (left then right). */
    class Face {
        val n = AUS.size
        val mn = AetherPopulations.Pop("ctx", 2 * n * t.faceMnPer)
        private val ipsi = FloatArray(n) { if (BILATERAL[it]) t.faceUpperIpsi else t.faceLowerIpsi }
        private val tr = FloatArray(2 * n)

        /** voluntary, emotional [AUs], cortex (left M1, right M1, cingulate), nerve (left, right). Returns levels [steps][2 * AUs]. */
        fun run(voluntary: FloatArray, emotional: FloatArray, steps: Int, cortex: FloatArray = floatArrayOf(1f, 1f, 1f),
                nerve: FloatArray = floatArrayOf(1f, 1f)): Array<FloatArray> {
            mn.reset(); tr.fill(0f)
            val per = t.faceMnPer
            val drive = FloatArray(2 * n)
            for (a in 0 until n) {
                val norm = 1f + ipsi[a]
                drive[a] = t.faceWM1 * (voluntary[a] * (cortex[1] + ipsi[a] * cortex[0]) / norm) + t.faceWCma * emotional[a] * cortex[2]
                drive[n + a] = t.faceWM1 * (voluntary[a] * (cortex[0] + ipsi[a] * cortex[1]) / norm) + t.faceWCma * emotional[a] * cortex[2]
            }
            val dE = AetherPopulations.decay(t.langTauExcMs); val dI = AetherPopulations.decay(t.langTauInhMs)
            val d = AetherPopulations.decay(t.faceTauMs)
            val h = hz()
            return Array(steps) {
                mn.step(null, null, { drive[it / per] }, dE, dI)
                FloatArray(2 * n) { g ->
                    var s = 0f
                    for (c in 0 until per) s += mn.spikes[g * per + c]
                    s *= nerve[g / n]
                    tr[g] = tr[g] * d + (1f - d) * (s / per)
                    (tr[g] * h / t.faceRefHz).coerceIn(0f, 1f)
                }
            }
        }
    }
}
