package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Phase 18, the spinal cord's half of walking: the steps themselves, from the brain's two descending numbers
 * ([AetherPoseBus.Locomotion]: the MLR's drive and the reticulospinal turn). Nothing here is an animation; the gait
 * comes out of the circuit's dynamics, and changes with the drive the way a real cord's does (faster and longer
 * steps when driven harder; none at all without drive).
 *
 *  * RHYTHM GENERATION. Each leg's hip has a half-centre oscillator: a flexor and an extensor population that inhibit
 *    each other and fatigue (Matsuoka's model of adapting neurons: membrane time constant [TAU_R], adaptation [TAU_A],
 *    self-inhibition [BETA], mutual inhibition [W]). Commissural interneurons inhibit the same population across the
 *    cord ([CROSS]), so the legs alternate. The MLR's drive is the tonic excitation: it sets the step's amplitude and
 *    (through the time constants) its frequency, 0.7 to 1.05 strides a second.
 *  * PATTERN FORMATION. A second layer reads each rhythm generator's phase and shapes the other joints round it, as
 *    the two-level CPG of Rybak and McCrea does: the knee flexes through swing (clearance) and a little at loading;
 *    the ankle dorsiflexes in swing and pushes off at the end of stance.
 *  * LOAD AND THE GROUND. The stance leg is whichever is longer; the body rides on it (the pelvis rises and falls as
 *    over an inverted pendulum) and moves forward exactly as far as that foot moves back -- so the planted foot does
 *    not slide. The pelvis shifts over the stance leg. The arms swing against the legs.
 *  * TURNING. The reticulospinal bias turns the heading; steps shorten while turning sharply (stepping round on the
 *    spot when the drive is low).
 *
 * Angles are degrees from her scanned (standing) pose: hip + flexes the thigh forward, knee + flexes it (the shin goes
 * back), ankle + dorsiflexes (toes up); shoulders + swing the arm forward.
 */
class AetherSpinalCord {

    private val u = FloatArray(4)      // membrane: left flexor, left extensor, right flexor, right extensor
    private val v = FloatArray(4)      // adaptation
    private val y = FloatArray(4)
    private val inh = FloatArray(4)
    private var tonic = 0f
    private val lastHip = FloatArray(2)
    private var stance = 0
    private var lastFootZ = 0f
    private var bodySpeed = 0f

    /** Joint angles out, per side (0 left, 1 right). */
    val hip = FloatArray(2)
    val knee = FloatArray(2)
    val ankle = FloatArray(2)
    val shoulder = FloatArray(2)
    /** How far the pelvis has sunk (m) below standing, and its shift over the stance leg (m, + towards her left). */
    var drop = 0f; private set
    var sway = 0f; private set
    /** 0 standing .. 1 striding: how much the cord is stepping (the idle's sway fades out as it does). */
    var activity = 0f; private set

    init { u[0] = 0.1f; u[3] = 0.05f }

    /**
     * Runs the cord [dt] seconds with [drive] and [turn] for a body whose thigh and shin are [thigh] and [shin] metres.
     * Returns into [out] the body's forward travel (m, along its heading) and its turn (radians, anticlockwise).
     */
    fun step(dt: Float, drive: Float, turn: Float, thigh: Float, shin: Float, out: FloatArray) {
        out[0] = 0f; out[1] = 0f
        var left = dt.coerceIn(0f, 0.1f)
        while (left > 1e-6f) {
            val h = min(left, SUBSTEP_S)
            substep(h, drive.coerceIn(0f, 1f), turn.coerceIn(-1f, 1f), thigh, shin, out)
            left -= h
        }
    }

    private fun substep(dt: Float, drive: Float, turn: Float, thigh: Float, shin: Float, out: FloatArray) {
        // The MLR's tonic drive (stepping on the spot for a turn needs some too); it rises and falls smoothly.
        val wantStep = drive > 0.03f || abs(turn) > 0.12f
        val target = if (wantStep) 0.3f + 0.7f * max(drive, 0.45f * abs(turn)) else 0f
        tonic += (target - tonic) * min(1f, dt / (if (target < tonic) TAU_TONIC_FALL else TAU_TONIC))
        activity = tonic
        val speed = 0.76f + 0.38f * drive
        val tr = TAU_R / speed; val ta = TAU_A / speed
        // Rhythm generator: two half-centres, cross-inhibited.
        for (j in 0 until 4) y[j] = max(u[j], 0f)
        inh[0] = W * y[1] + CROSS * y[2]; inh[1] = W * y[0] + CROSS * y[3]
        inh[2] = W * y[3] + CROSS * y[0]; inh[3] = W * y[2] + CROSS * y[1]
        for (j in 0 until 4) {
            u[j] += (-u[j] - BETA * v[j] - inh[j] + tonic) / tr * dt
            v[j] += (-v[j] + y[j]) / ta * dt
        }
        // Pattern formation, per leg.
        val omega = (2 * PI * BASE_HZ * speed).toFloat()
        for (s in 0..1) {
            val h = HIP_GAIN * (max(u[2 * s], 0f) - max(u[2 * s + 1], 0f))
            val dh = (h - lastHip[s]) / dt
            lastHip[s] = h
            val amp = (tonic / 0.3f).coerceAtMost(1f)
            // Phase: h = A cos(phi); swing (hip flexing) is phi in (-pi, 0).
            val phi = atan2(-dh / omega, h)
            val swing = max(0f, -sin(phi + 0.1f * PI.toFloat())).pow(1.5f)
            val load = exp(-sq((phi - 0.15f * PI.toFloat()) / (0.15f * PI.toFloat())))
            val push = exp(-sq(wrap(phi - 0.9f * PI.toFloat()) / (0.12f * PI.toFloat())))
            hip[s] = h + HIP_OFFSET * amp
            knee[s] = (KNEE_SWING * swing + KNEE_LOAD * load + 3f) * amp
            ankle[s] = (ANKLE_SWING * swing - ANKLE_PUSH * push) * amp
            shoulder[s] = -ARM_SWING * h
        }
        // The ground: the longer leg is in stance; the body rides on it.
        val ext0 = extension(0, thigh, shin); val ext1 = extension(1, thigh, shin)
        val now = if (ext0 >= ext1) 0 else 1
        val footZ = footForward(now, thigh, shin)
        var back = 0f
        if (now == stance) back = max(0f, lastFootZ - footZ) * (1f - 0.75f * abs(turn))
        // The trunk's inertia: its speed follows the stance foot's push over [TAU_BODY] (no jolt at loading).
        bodySpeed += (back / dt - bodySpeed) * min(1f, dt / TAU_BODY)
        out[0] += bodySpeed * dt
        stance = now; lastFootZ = footZ
        drop = (thigh + shin) - max(ext0, ext1)
        sway = SWAY_M * (knee[1] - knee[0]) / KNEE_SWING
        out[1] += turn * TURN_RATE * tonic * dt
    }

    private fun extension(s: Int, thigh: Float, shin: Float): Float {
        val h = rad(hip[s]); val k = rad(knee[s])
        return thigh * cos(h) + shin * cos(h - k)
    }

    private fun footForward(s: Int, thigh: Float, shin: Float): Float {
        val h = rad(hip[s]); val k = rad(knee[s])
        return thigh * sin(h) + shin * sin(h - k)
    }

    companion object {
        const val TAU_R = 0.1f
        const val TAU_A = 0.2f
        const val BETA = 2.5f
        const val W = 2.0f
        const val CROSS = 1.0f
        /** The oscillator's natural stride frequency at these constants (Hz), for reading its phase. */
        const val BASE_HZ = 0.92f
        const val TAU_TONIC = 0.25f
        const val TAU_TONIC_FALL = 0.15f
        const val TAU_BODY = 0.12f
        const val SUBSTEP_S = 0.004f
        /** Hip excursion per unit of half-centre output (degrees): +-20 degrees at a full stride. */
        const val HIP_GAIN = 40f
        const val HIP_OFFSET = 3f
        const val KNEE_SWING = 58f
        const val KNEE_LOAD = 12f
        const val ANKLE_SWING = 8f
        const val ANKLE_PUSH = 15f
        const val ARM_SWING = 0.45f
        const val SWAY_M = 0.02f
        /** Heading change at full turn and full drive (rad/s). */
        const val TURN_RATE = 1.7f

        private fun sq(x: Float) = x * x
        private fun rad(d: Float) = d * (PI.toFloat() / 180f)
        private fun wrap(a: Float): Float = AetherLocomotion.wrap(a)
    }
}
