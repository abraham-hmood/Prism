package com.prism.core

import com.prism.launcher.aether.AetherLocomotion
import com.prism.launcher.aether.AetherSpinalCord
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue

/** Phase 18: the locomotor circuit steering the spinal cord to a goal, with no animation anywhere. */
class AetherWalkTest {

    /** Brain at 20 Hz, cord at 60 Hz, odometry fed back: returns the final (x, z, heading) and the path's stats. */
    private fun walk(goalX: Float, goalZ: Float, fear: Float = 0f, seconds: Float = 20f): FloatArray {
        val brain = AetherLocomotion()
        val cord = AetherSpinalCord()
        brain.walkTo(goalX, goalZ)
        var x = 0f; var z = 0f; var h = 0f
        val out = FloatArray(2)
        var drive = 0f; var turn = 0f
        var t = 0f; var frame = 0
        var alternations = 0; var lastLead = 0
        var maxSpeed = 0f; var speedAvg = 0f
        while (t < seconds) {
            if (frame % 3 == 0) {
                brain.feel(x, z, h)
                val c = brain.step(50f, fear, 1f)
                drive = c.drive; turn = c.turn
            }
            cord.step(1f / 60f, drive, turn, 0.42f, 0.41f, out)
            h = AetherLocomotion.wrap(h + out[1])
            x += sin(h) * out[0]; z += cos(h) * out[0]
            speedAvg += (out[0] * 60f - speedAvg) * 0.1f
            maxSpeed = maxOf(maxSpeed, speedAvg)
            val lead = if (cord.hip[0] > cord.hip[1] + 2f) 1 else if (cord.hip[1] > cord.hip[0] + 2f) 2 else lastLead
            if (lead != lastLead && lastLead != 0) alternations++
            lastLead = lead
            t += 1f / 60f; frame++
        }
        return floatArrayOf(x, z, h, alternations.toFloat(), maxSpeed, cord.activity)
    }

    @Test
    fun `she walks to a goal ahead, stepping left and right, at a walking pace, and stops there`() {
        val r = walk(0f, 6f)
        assertTrue(hypot(r[0] - 0f, r[1] - 6f) < 0.6f, "arrived: at (${r[0]}, ${r[1]})")
        assertTrue(r[3] >= 6f, "legs alternated ${r[3]} times")
        assertTrue(r[4] in 0.5f..2.2f, "a walking pace: ${r[4]} m/s")
        assertTrue(r[5] < 0.05f, "and stood still once there (activity ${r[5]})")
    }

    @Test
    fun `a goal behind her is reached by turning round first`() {
        val r = walk(1f, -5f)
        assertTrue(hypot(r[0] - 1f, r[1] + 5f) < 0.6f, "arrived: at (${r[0]}, ${r[1]})")
    }

    @Test
    fun `a frightened brain freezes instead of going`() {
        val r = walk(0f, 6f, fear = 0.8f, seconds = 6f)
        assertTrue(hypot(r[0], r[1]) < 0.3f, "froze: moved to (${r[0]}, ${r[1]})")
    }
}
