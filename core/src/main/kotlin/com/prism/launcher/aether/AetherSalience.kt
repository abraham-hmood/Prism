package com.prism.launcher.aether

/**
 * The salience network as populations (Phase 7) -- AetherCortex's `core/salience.py`, operation for
 * operation. The anterior insula, driven by salient events, excites the central executive network and
 * (through local inhibition) silences the default mode network; CEN and DMN inhibit each other, so their
 * activity is anticorrelated. The brain's external mode is the CEN's share of CEN + DMN activity.
 */
object AetherSalience {
    private val t = AetherTuning
    val ORDER = listOf("ai", "cen", "dmn", "cen_inh", "dmn_inh")
    private val TYPES = mapOf("ai" to "ctx", "cen" to "ctx", "dmn" to "ctx", "cen_inh" to "bc", "dmn_inh" to "bc")

    class Network(val name: String) {
        val n = AetherTuning.salCells
        val pops = ORDER.associateWith { AetherPopulations.Pop(TYPES.getValue(it), n) }
        private val prev = ORDER.associateWith { FloatArray(n) }
        var last: Map<String, Array<FloatArray>> = emptyMap()

        fun reset() { for (p in pops.values) p.reset(); for (a in prev.values) a.fill(0f) }

        /** A pass (`run`): [salience] [T] and [task] [T] drives (0..1). Returns the CEN's share of CEN + DMN activity. */
        fun run(salience: FloatArray, task: FloatArray): Float {
            val steps = salience.size
            val dExc = AetherPopulations.decay(t.hpcTauExcMs); val dInh = AetherPopulations.decay(t.salTauInhMs)
            val rec = ORDER.associateWith { Array(steps) { FloatArray(n) } }
            var cenSum = 0f; var dmnSum = 0f
            for (ts in 0 until steps) {
                val pm = ORDER.associateWith { p -> var s = 0f; for (v in prev.getValue(p)) s += v; s / n }
                fun all(v: Float) = FloatArray(n) { v }
                val inputs = mapOf(
                    "ai" to Pair<FloatArray?, FloatArray?>(null, null),
                    "cen" to Pair(all(t.salAiCen * pm.getValue("ai")), all(t.salInhCen * pm.getValue("dmn_inh"))),
                    "dmn" to Pair(null, all(t.salInhDmn * pm.getValue("cen_inh"))),
                    "cen_inh" to Pair(all(t.salCenInh * pm.getValue("cen") + t.salAiInh * pm.getValue("ai")), null),
                    "dmn_inh" to Pair(all(t.salDmnInh * pm.getValue("dmn")), null))
                val direct = mapOf("ai" to t.salBiasAi + t.salEventDrive * salience[ts], "cen" to t.salBiasCen + t.salTaskDrive * task[ts],
                    "dmn" to t.salBiasDmn, "cen_inh" to t.hpcBiasBc, "dmn_inh" to t.hpcBiasBc)
                for (p in ORDER) {
                    val (exc, inh) = inputs.getValue(p)
                    val d = direct.getValue(p)
                    pops.getValue(p).step(exc, inh, { d }, dExc, dInh)
                }
                for (p in ORDER) { val sp = pops.getValue(p).spikes; System.arraycopy(sp, 0, rec.getValue(p)[ts], 0, n); System.arraycopy(sp, 0, prev.getValue(p), 0, n) }
                cenSum += pops.getValue("cen").mean(); dmnSum += pops.getValue("dmn").mean()
            }
            last = rec
            val cen = cenSum / steps; val dmn = dmnSum / steps
            return cen / (cen + dmn + 1e-6f)
        }
    }
}
