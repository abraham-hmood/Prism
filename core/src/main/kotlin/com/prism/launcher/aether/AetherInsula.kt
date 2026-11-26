package com.prism.launcher.aether

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Phase 12: the insula, interoception as prediction (`core/insula.py`).
 *
 * The posterior insula holds each interoceptive channel ([AetherBody.CHANNELS]); the anterior insula predicts each from
 * a context -- the time of day, wake, time since the last meal, and the efference copies of the brain's own autonomic
 * commands -- with weights learned by a normalised delta rule; each channel's expected error is a running variance.
 * Surprise is the most surprising channel's precision-weighted error ([z]); beyond INSULA_Z0 standard deviations it is
 * [salience], which the salience network and the locus coeruleus receive. [feeling] is the felt state.
 */
class AetherInsula {
    companion object {
        val CONTEXT = listOf("bias", "day_sin", "day_cos", "awake", "since_meal", "fear", "stress", "arousal", "activity", "safety")

        fun context(hour: Double, awake: Boolean, sinceMealS: Double, commands: Map<String, Double>): DoubleArray {
            val a = 2.0 * PI * hour / 24.0
            return doubleArrayOf(1.0, sin(a), cos(a), if (awake) 1.0 else 0.0, min(sinceMealS / (6 * 3600.0), 1.5),
                commands["fear"] ?: 0.0, commands["stress"] ?: 0.0, commands["arousal"] ?: 0.0, commands["activity"] ?: 0.0,
                commands["safety"] ?: 0.0)
        }
    }

    private val t get() = AetherTuning
    private val n = AetherBody.CHANNELS.size
    private val m = CONTEXT.size
    val w = Array(n) { DoubleArray(m) }
    val variance = DoubleArray(n) { 0.1 }
    val error = DoubleArray(n)
    val prediction = DoubleArray(n)
    var salience = 0.0; private set
    var z = 0.0; private set
    var arousal = 0.0; private set
    var valence = 0.0; private set

    fun state(): DoubleArray = DoubleArray(n * m + n) { if (it < n * m) w[it / m][it % m] else variance[it - n * m] }

    fun setState(s: DoubleArray) {
        for (i in 0 until n) for (j in 0 until m) w[i][j] = s[i * m + j]
        for (i in 0 until n) variance[i] = s[n * m + i]
    }

    /** One interoceptive moment (`observe`): predict, compare, learn. Returns the salience (0..1). */
    fun observe(afferents: DoubleArray, ctx: DoubleArray, learn: Boolean = true): Double {
        var norm = 1e-6
        for (c in ctx) norm += c * c
        val rate = AetherWiring.decimal(t.insulaRate)
        val floor = AetherWiring.decimal(t.insulaVarFloor)
        val tau = AetherWiring.decimal(t.insulaVarTau)
        var zMax = 0.0
        for (i in 0 until n) {
            var pred = 0.0
            for (j in 0 until m) pred += w[i][j] * ctx[j]
            val err = afferents[i] - pred
            prediction[i] = pred
            error[i] = err
            zMax = max(zMax, abs(err) / sqrt(variance[i] + floor))
            if (learn) {
                val k = rate * err / norm
                for (j in 0 until m) w[i][j] += k * ctx[j]
                variance[i] += (err * err - variance[i]) / tau
            }
        }
        z = zMax
        val z0 = AetherWiring.decimal(t.insulaZ0)
        salience = tanh(max(0.0, zMax - z0) / z0)
        val a = afferents
        fun ch(name: String) = a[AetherBody.CHANNELS.indexOf(name)]
        arousal = (0.4 * ch("heart") + 0.4 * ch("skin") + 0.4 * ch("visceral") + 0.2 * ch("breath")).coerceIn(-1.0, 1.0)
        valence = (0.3 * min(ch("gut"), 1.0) - 0.6 * ch("hunger") - 0.6 * ch("thirst") - 0.5 * abs(ch("temp")) - 0.5 * max(ch("air"), 0.0))
            .coerceIn(-1.0, 1.0)
        return salience
    }
}
