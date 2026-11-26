package com.prism.launcher.aether

import kotlin.math.max

/**
 * Prefrontal subdivisions (Phase 7) -- AetherCortex's `core/prefrontal.py`, operation for operation.
 *
 * OFC: value cells over the prefrontal state (the experts' activity); the dopamine prediction error is
 * the outcome against OFC's value of the state it followed, which teaches OFC. ACC: conflict cells driven
 * by the energy of the competing response channels (sum_{i<j} a_i a_j; post-response conflict after an
 * error is the error-related negativity) and error cells released by dopamine dips; ACC drives phasic
 * noradrenaline and the STN. vmPFC: OFC's value against the amygdala's threat. dlPFC is the executive with
 * its MD loop.
 */
object AetherPrefrontal {
    private val t = AetherTuning
    val ORDER = listOf("ofc", "conflict", "error", "vmpfc")

    class Parts(val name: String, val nState: Int, val nChoice: Int) {
        val pops = ORDER.associateWith { AetherPopulations.Pop("ctx", AetherTuning.pfcCells) }
        val wValue = FloatArray(nState)
        val stateTrace = FloatArray(nState)
        var value = 0f; private set
        var last: Map<String, Array<FloatArray>> = emptyMap()

        fun reset() { for (p in pops.values) p.reset() }
        fun persisted(): List<FloatArray> = listOf(wValue)

        fun predict(state: FloatArray): Float { var v = 0f; for (i in 0 until nState) v += state[i] * wValue[i]; return v }

        /** The outcome arrives (`learn`): returns the prediction error, which teaches OFC's weights. */
        fun learn(reward: Float, state: FloatArray = stateTrace): Float {
            val delta = reward - predict(state)
            for (i in 0 until nState) wValue[i] = wValue[i] + t.ofcRate * (delta * state[i])
            return delta
        }

        /** A pass (`run`): [state] [T][nState], [choices] [T][nChoice] (0..1), [dip], [threat]. Returns OFC's value. */
        fun run(state: Array<FloatArray>, choices: Array<FloatArray>, dip: Float = 0f, threat: Float = 0f): Float {
            val steps = state.size
            for (i in 0 until nState) { var s = 0f; for (row in state) s += row[i]; stateTrace[i] = s / steps }
            value = predict(stateTrace)
            val dExc = AetherPopulations.decay(t.hpcTauExcMs); val dInh = AetherPopulations.decay(t.hpcTauInhMs)
            val rec = ORDER.associateWith { Array(steps) { FloatArray(AetherTuning.pfcCells) } }
            for (ts in 0 until steps) {
                val a = choices[ts]
                var sum = 0f; var sq = 0f
                for (v in a) { sum += v; sq += v * v }
                val energy = (sum * sum - sq) / 2f
                val drive = mapOf("ofc" to t.ofcDrive * max(value, 0f), "conflict" to t.accConflictDrive * energy,
                    "error" to t.accErrorDrive * dip, "vmpfc" to t.vmpfcDrive * max(value - t.vmpfcThreat * threat, 0f))
                for (p in ORDER) {
                    val d = t.pfcBias + drive.getValue(p)
                    pops.getValue(p).step(null, null, { d }, dExc, dInh)
                    System.arraycopy(pops.getValue(p).spikes, 0, rec.getValue(p)[ts], 0, AetherTuning.pfcCells)
                }
            }
            last = rec
            return value
        }

        /** ACC's activity over the last pass (0..1). */
        fun accLevel(): Float {
            fun meanOf(p: String): Float { val r = last[p] ?: return 0f; var s = 0f; for (row in r) for (v in row) s += v; return s / (r.size * AetherTuning.pfcCells) }
            val rate = (meanOf("conflict") + meanOf("error")) * (1000f / AetherCells.dtMs().toFloat())
            return (rate / t.accMaxHz).coerceIn(0f, 1f)
        }
    }
}
