package com.prism.core

import com.prism.launcher.thermo.ThermoCompressor
import com.prism.launcher.thermo.ThermodynamicMatrix
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Thermodynamic / mean-field compression: memory, fidelity and stability, as asked. */
class ThermodynamicMatrixTest {

    /** A weight matrix with a trained network's statistics: heavy tails (Student-t, 4 dof), a few large outliers. */
    private fun weights(rows: Int, cols: Int, seed: Int): FloatArray {
        val r = Random(seed)
        fun gauss(): Double { val u1 = r.nextDouble().coerceAtLeast(1e-12); return sqrt(-2 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * Math.PI * r.nextDouble()) }
        val scale = 1.0 / sqrt(cols.toDouble())
        return FloatArray(rows * cols) {
            val z = gauss(); var chi = 0.0; repeat(4) { val g = gauss(); chi += g * g }
            var v = z / sqrt(chi / 4) * scale * 0.7
            if (r.nextDouble() < 0.003) v *= 12
            v.toFloat()
        }
    }

    @Test
    fun `matVec allocates O(tile), not O(rows x cols)`() {
        val rows = 1024; val cols = 1024
        val m = ThermodynamicMatrix.compress(weights(rows, cols, 1), rows, cols)
        val x = FloatArray(cols) { 1f }; val out = FloatArray(rows)
        m.matVec(x, out) // the scratch tile is allocated once per thread
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val tid = Thread.currentThread().id
        val before = bean.getThreadAllocatedBytes(tid)
        m.matVec(x, out)
        val allocated = bean.getThreadAllocatedBytes(tid) - before
        val dense = rows.toLong() * cols * 4
        assertTrue(allocated < 64 * 1024, "matVec allocated $allocated bytes (a dense matrix is $dense)")
        assertTrue(m.scratchBytes <= 2 * 64 * 64 * 4, "scratch is one tile: ${m.scratchBytes} bytes")
    }

    @Test
    fun `outputs keep a cosine above 0_95 at a moderate compression ratio`() {
        val rows = 512; val cols = 768
        val w = weights(rows, cols, 2)
        val (m, d) = ThermoCompressor.compressLayer("probe", w, rows, cols, ThermodynamicMatrix.Params(bits = 3))
        assertEquals(3, d.bits, "no retreat to a longer code was needed")
        assertTrue(d.activationCosine > 0.95, "cosine ${d.activationCosine}")
        assertTrue(m.ratioVsFp16 > 3.0, "compression ${m.ratioVsFp16}x against fp16")
        // At temperature zero, reconstruction is deterministic.
        val x = FloatArray(cols) { (it % 7 - 3).toFloat() }
        val a = FloatArray(rows).also { m.matVec(x, it) }
        val b = FloatArray(rows).also { m.matVec(x, it) }
        assertTrue(a.contentEquals(b))
    }

    @Test
    fun `the frozen condensate keeps outliers exact`() {
        val rows = 64; val cols = 64
        val w = weights(rows, cols, 3)
        val big = w.indices.maxBy { kotlin.math.abs(w[it]) }
        val dense = ThermodynamicMatrix.compress(w, rows, cols).toDense()
        assertEquals(w[big], dense[big], 1e-6f, "the largest weight survives exactly")
    }

    @Test
    fun `twenty-four stacked layers stay finite, warm or cold`() {
        val n = 256
        val layers = List(24) { ThermodynamicMatrix.compress(weights(n, n, 100 + it), n, n, ThermodynamicMatrix.Params(bits = 2, cell = 8)) }
        for (t in floatArrayOf(0f, 0.5f, 2f)) {
            var x = FloatArray(n) { if (it % 3 == 0) 1f else -0.5f }
            layers.forEachIndexed { i, m ->
                val y = FloatArray(n)
                m.matVec(x, y, temperature = t, noiseSeed = i.toLong())
                // A residual stream with RMS normalisation, as in a transformer.
                val h = FloatArray(n) { x[it] + y[it] }
                val rms = sqrt(h.map { it * it }.average()).toFloat().coerceAtLeast(1e-6f)
                x = FloatArray(n) { h[it] / rms }
            }
            assertTrue(x.all { it.isFinite() }, "NaN or Inf at temperature $t")
            assertTrue(x.any { it != 0f }, "activations vanished at temperature $t")
        }
    }

    @Test
    fun `thermal noise is reproducible and absent at zero temperature`() {
        val w = weights(128, 128, 4)
        val m = ThermodynamicMatrix.compress(w, 128, 128)
        val x = FloatArray(128) { 1f }
        val warm1 = FloatArray(128).also { m.matVec(x, it, 1f, 9) }
        val warm2 = FloatArray(128).also { m.matVec(x, it, 1f, 9) }
        val cold = FloatArray(128).also { m.matVec(x, it, 0f, 9) }
        assertTrue(warm1.contentEquals(warm2), "same seed, same fluctuations")
        assertTrue(!warm1.contentEquals(cold), "temperature adds fluctuations")
    }

    @Test
    fun `a dot-thermo model survives a write and a read`() {
        val w = weights(100, 70, 5)
        val m = ThermodynamicMatrix.compress(w, 100, 70)
        val bytes = ByteArrayOutputStream().also { m.write(it) }.toByteArray()
        val back = ThermodynamicMatrix.read(ByteArrayInputStream(bytes))
        val a = m.toDense(); val b = back.toDense()
        assertTrue(a.indices.all { kotlin.math.abs(a[it] - b[it]) < 2e-3f * (1 + kotlin.math.abs(a[it])) }, "round trip")
        assertEquals(bytes.size.toLong(), m.serializedBytes)
    }
}
