package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase 18, the brain's half of walking: deciding to go somewhere and steering there. There is no walk animation
 * anywhere -- the steps are made by her spinal cord ([AetherSpinalCord]); this sends it two numbers, as the brain
 * does: how hard to drive the stepping (the mesencephalic locomotor region) and which way to bias it (the
 * reticulospinal asymmetry).
 *
 *  * POSTERIOR PARIETAL CORTEX. A goal arrives in the world's frame (somewhere the user pointed at); odometry
 *    ([feel]: where her body is and which way it faces, as her vestibular system and legs report it) turns it into an
 *    egocentric goal vector -- a ring of [RING] direction-tuned cells (von Mises tuning, width [KAPPA]) whose
 *    activity is scaled by the goal's distance.
 *  * BASAL GANGLIA. Going is gated: the direct (D1, "go") pathway is driven by the goal's salience and scaled by
 *    dopamine (vigour); the indirect (D2, "no-go") pathway by fear (the amygdala: a frightened animal freezes) and by
 *    having arrived. Their difference lifts the output nucleus's tonic inhibition off the MLR, through a leaky
 *    integrator (so a go is not a twitch).
 *  * MLR. The disinhibited MLR drives the spinal CPGs in proportion to how far there is to go (slowing on approach)
 *    and how well the goal lies ahead (turning first, then walking, as people do when the goal is behind them).
 *  * RETICULOSPINAL STEERING. The goal ring's left and right halves, read out as a population vector, bias the two
 *    sides of the cord: [turn].
 *
 * Its state is its own -- it touches none of the spiking networks -- so the host can step it at its own rate without
 * the brain's lock; the modulators it reads (fear, dopamine) are single floats.
 */
class AetherLocomotion {

    /** The world point she is heading for (x, z metres), or null. */
    @Volatile var goal: FloatArray? = null
        private set

    private val odometry = FloatArray(3)
    @Volatile private var odometryKnown = false

    /** The goal ring (posterior parietal cortex). */
    private val ring = FloatArray(RING)
    /** The basal ganglia's gate on the MLR (0 inhibited .. 1 released), and the MLR's drive. */
    var gate = 0f; private set
    var drive = 0f; private set
    var turn = 0f; private set
    /** Egocentric bearing (radians, + anticlockwise from above) and distance (m) of the goal, as last computed. */
    var bearing = 0f; private set
    var distance = 0f; private set

    /** Somewhere to go (world x, z), e.g. where the user tapped. */
    fun walkTo(x: Float, z: Float) { goal = floatArrayOf(x, z) }

    /** Stop going anywhere (the gate closes; the cord winds down). */
    fun halt() { goal = null }

    /** Odometry from the body: position (x, z) and heading (radians, 0 facing +z, anticlockwise from above). */
    fun feel(x: Float, z: Float, heading: Float) {
        odometry[0] = x; odometry[1] = z; odometry[2] = heading
        odometryKnown = true
    }

    /** Whether there is anything to send: a goal, or a cord still being driven. */
    val active: Boolean get() = goal != null || gate > 0.02f

    /**
     * Steps the circuit [dtMs] milliseconds with [fear] (the amygdala's, above baseline, 0..1) and [dopamine] (tonic,
     * 1 = baseline) and returns the descending command.
     */
    fun step(dtMs: Float, fear: Float, dopamine: Float): AetherPoseBus.Locomotion {
        var left = dtMs
        while (left > 0f) {
            val h = min(left, SUBSTEP_MS)
            substep(h / 1000f, fear.coerceIn(0f, 1f), dopamine.coerceIn(0f, 3f))
            left -= h
        }
        return AetherPoseBus.Locomotion(drive, turn, goal != null)
    }

    private fun substep(dt: Float, fear: Float, dopamine: Float) {
        val g = goal
        var salience = 0f
        if (g != null && odometryKnown) {
            val dx = g[0] - odometry[0]; val dz = g[1] - odometry[1]
            distance = hypot(dx, dz)
            bearing = wrap(atan2(dx, dz) - odometry[2])
            if (distance < ARRIVE_M) { goal = null; distance = 0f }
            else salience = distance / (distance + SALIENCE_HALF_M)
        } else if (g == null) distance = 0f
        // PPC: the goal ring.
        var sum = 0f; var sx = 0f
        for (i in 0 until RING) {
            val pref = (2 * PI * i / RING).toFloat()
            val r = salience * exp(KAPPA * (cos(bearing - pref) - 1f))
            ring[i] += (r - ring[i]) * (dt / TAU_RING_S).coerceAtMost(1f)
            sum += ring[i]; sx += ring[i] * sin(pref)
        }
        // Basal ganglia: go (D1, dopamine-scaled) against no-go (D2: fear; having arrived).
        val go = salience * (0.6f + 0.4f * dopamine)
        val noGo = FEAR_FREEZE * fear + (if (goal == null) 1f else 0f)
        val target = sigmoid(GATE_GAIN * (go - noGo - GATE_BIAS))
        gate += (target - gate) * (dt / TAU_GATE_S).coerceAtMost(1f)
        // Reticulospinal steering: the ring's population vector, sideways component.
        val steer = if (sum > 1e-4f) (sx / sum).coerceIn(-1f, 1f) else 0f
        turn += (steer * gate - turn) * (dt / TAU_TURN_S).coerceAtMost(1f)
        // MLR: drive for the distance left, turning before going when the goal is behind her.
        val ahead = max(0f, cos(bearing)).let { sqrt(it) }
        val approach = ((distance - ARRIVE_M) / SLOW_WITHIN_M).coerceIn(0f, 1f)
        val vigour = 0.75f + 0.25f * dopamine.coerceAtMost(2f)
        val want = gate * approach * ahead * vigour.coerceAtMost(1f)
        // Stopping is quicker than starting (the no-go pathway brakes).
        drive += (want - drive) * (dt / (if (want < drive) TAU_STOP_S else TAU_DRIVE_S)).coerceAtMost(1f)
    }

    companion object {
        const val RING = 16
        const val KAPPA = 2.5f
        const val ARRIVE_M = 0.3f
        const val SALIENCE_HALF_M = 0.4f
        const val SLOW_WITHIN_M = 1.4f
        const val FEAR_FREEZE = 2.5f
        const val GATE_GAIN = 8f
        const val GATE_BIAS = 0.15f
        const val TAU_RING_S = 0.05f
        const val TAU_GATE_S = 0.18f
        const val TAU_TURN_S = 0.12f
        const val TAU_DRIVE_S = 0.35f
        const val TAU_STOP_S = 0.12f
        const val SUBSTEP_MS = 10f

        private fun sigmoid(x: Float) = 1f / (1f + exp(-x))
        fun wrap(a: Float): Float {
            var r = a
            while (r > PI) r -= (2 * PI).toFloat()
            while (r < -PI) r += (2 * PI).toFloat()
            return r
        }

        /** Her head turned towards where she is going: gaze yaw (degrees, + to her right) for a bearing. */
        fun gazeYawFor(bearing: Float): Float = (-Math.toDegrees(bearing.toDouble()).toFloat()).coerceIn(-60f, 60f)
    }
}
