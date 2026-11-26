package com.prism.launcher.aether

import kotlin.math.exp

/**
 * Spiking populations shared by Phase 7's and Phase 8's circuits -- AetherCortex's `core/populations.py`: AdEx cells
 * (mV, ms, pF, nS, pA) with current synapses. A population keeps, per cell, its membrane, adaptation,
 * refractory countdown and an excitatory and an inhibitory current that decay with their own time
 * constants; each step's input is added to them and the cell integrates direct + excitatory - inhibitory.
 */
object AetherPopulations {
    /** C, gL, E_L, V_T, dT, a, tau_w, b, V_r, peak, t_ref. */
    val CELLS = mapOf(
        "pyr" to floatArrayOf(100f, 5f, -65f, -50f, 2f, 2f, 100f, 40f, -55f, 0f, 2f),
        "ctx" to floatArrayOf(100f, 5f, -65f, -50f, 2f, 0f, 100f, 10f, -55f, 0f, 2f),
        "gc" to floatArrayOf(30f, 1.5f, -75f, -50f, 2f, 0f, 100f, 10f, -70f, 0f, 2f),
        "bc" to floatArrayOf(50f, 5f, -65f, -52f, 1f, 0f, 50f, 0f, -60f, 0f, 1f),
        "bla" to floatArrayOf(100f, 5f, -70f, -50f, 2f, 2f, 150f, 30f, -58f, 0f, 2f),
        "cea" to floatArrayOf(60f, 3f, -70f, -50f, 2f, 0f, 100f, 10f, -60f, 0f, 2f),
        // Phase 8: retinal ganglion cells, and primary sensory cortex's spiny stellate cells.
        "rgc" to floatArrayOf(30f, 3f, -65f, -52f, 2f, 0f, 30f, 5f, -60f, 0f, 1f),
        "stellate" to floatArrayOf(60f, 4f, -65f, -52f, 2f, 0f, 80f, 8f, -58f, 0f, 1.5f),
        // Phase 9: alpha motoneurons (large, high rheobase, long afterhyperpolarisation: slow regular firing
        // that rate-codes force), and the brainstem's excitatory burst neurons (small, fast, non-adapting).
        "mn" to floatArrayOf(200f, 10f, -70f, -52f, 2f, 0f, 60f, 80f, -60f, 0f, 2f),
        "ebn" to floatArrayOf(50f, 5f, -60f, -50f, 2f, 0f, 20f, 0f, -55f, 0f, 1f),
        // Phase 10: monoaminergic pacemakers (LC, VTA dopamine, TMN histamine: slow, regular, a strong slow AHP), dorsal
        // raphe serotonin cells (slower still), basal forebrain cholinergic cells, hypothalamic peptidergic cells.
        "mono" to floatArrayOf(150f, 6f, -60f, -50f, 2f, 0f, 400f, 30f, -58f, 0f, 3f),
        "sero" to floatArrayOf(180f, 6f, -60f, -50f, 2f, 0f, 600f, 40f, -58f, 0f, 4f),
        "chol" to floatArrayOf(120f, 6f, -62f, -50f, 2f, 1f, 300f, 20f, -58f, 0f, 3f),
        "hyp" to floatArrayOf(100f, 5f, -62f, -50f, 2f, 0f, 200f, 15f, -56f, 0f, 2f),
    )

    fun decay(tau: Float): Float = exp(-AetherCells.dtMs() / tau.toDouble()).toFloat()

    fun uniform(stream: DevStream, start: Long, count: Int): FloatArray = FloatArray(count) { stream.u16(start + it) / 65536f }
    fun below(stream: DevStream, start: Long, count: Int, n: Int): IntArray = IntArray(count) { stream.below(start + it, n.toLong()).toInt() }

    class Pop(val type: String, val n: Int) {
        val cell = CELLS.getValue(type)
        val v = FloatArray(n) { cell[2] }; val w = FloatArray(n); val refr = FloatArray(n)
        val exc = FloatArray(n); val inh = FloatArray(n)
        val spikes = FloatArray(n)
        fun reset() { v.fill(cell[2]); w.fill(0f); refr.fill(0f); exc.fill(0f); inh.fill(0f); spikes.fill(0f) }

        /** One step (`pop_step`): currents decay and take [excIn]/[inhIn] (per cell, or null for none), then
         * the cells integrate [direct] + exc - inh (per cell via [directOf]). Spikes land in [spikes]. */
        fun step(excIn: FloatArray?, inhIn: FloatArray?, direct: (Int) -> Float, dExc: Float, dInh: Float) {
            for (k in 0 until n) {
                exc[k] = exc[k] * dExc + (excIn?.get(k) ?: 0f)
                inh[k] = inh[k] * dInh + (inhIn?.get(k) ?: 0f)
                spikes[k] = AetherBasalGanglia.adexStep(cell, v, w, refr, k, direct(k) + exc[k] - inh[k])
            }
        }

        fun mean(): Float { var s = 0f; for (x in spikes) s += x; return s / n }
    }
}
