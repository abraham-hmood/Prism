package com.prism.launcher.thermo

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Compressing layers with a guard against the "critical phase transition": the compression ratio past which a layer's
 * outputs stop resembling the original's and a model collapses.
 *
 * Each layer is compressed, then measured -- the Frobenius error of the weights and, what matters, the cosine
 * similarity of the layer's outputs on probe activations ([probes], or Gaussian ones). Below [minCosine] the layer
 * has crossed the transition: it is re-compressed one bit per coordinate warmer (more bits), up to four, and the
 * report says where each layer ended up.
 */
object ThermoCompressor {

    data class Diagnostics(
        val name: String,
        val bits: Int,
        val frobeniusError: Double,
        val activationCosine: Double,
        val ratioVsFp16: Double,
        /** True when even the longest code stayed below the cosine floor: the layer is at a phase transition. */
        val critical: Boolean,
    )

    fun compressLayer(
        name: String,
        w: FloatArray, rows: Int, cols: Int,
        params: ThermodynamicMatrix.Params = ThermodynamicMatrix.Params(),
        minCosine: Double = 0.95,
        probes: List<FloatArray>? = null,
    ): Pair<ThermodynamicMatrix, Diagnostics> {
        val xs = probes ?: List(4) { k -> val r = Random(k + 17); FloatArray(cols) { r.nextGaussian() } }
        var p = params
        while (true) {
            val m = ThermodynamicMatrix.compress(w, rows, cols, p)
            val fro = frobenius(w, m.toDense())
            val cos = xs.map { cosine(denseMatVec(w, rows, cols, it), FloatArray(rows).also { o -> m.matVec(it, o) }) }.average()
            if (cos >= minCosine || p.bits >= 4) {
                return m to Diagnostics(name, p.bits, fro, cos, m.ratioVsFp16, critical = cos < minCosine)
            }
            p = p.copy(bits = p.bits + 1)
        }
    }

    fun denseMatVec(w: FloatArray, rows: Int, cols: Int, x: FloatArray): FloatArray =
        FloatArray(rows) { r -> var a = 0f; val b = r * cols; for (c in 0 until cols) a += w[b + c] * x[c]; a }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { ab += a[i].toDouble() * b[i]; aa += a[i].toDouble() * a[i]; bb += b[i].toDouble() * b[i] }
        return if (aa == 0.0 || bb == 0.0) 0.0 else ab / sqrt(aa * bb)
    }

    fun frobenius(w: FloatArray, w2: FloatArray): Double {
        var num = 0.0; var den = 0.0
        for (i in w.indices) { val d = (w2[i] - w[i]).toDouble(); num += d * d; den += w[i].toDouble() * w[i] }
        return if (den == 0.0) 0.0 else sqrt(num / den)
    }

    private fun Random.nextGaussian(): Float {
        val u1 = nextDouble().coerceAtLeast(1e-12); val u2 = nextDouble()
        return (sqrt(-2.0 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * Math.PI * u2)).toFloat()
    }

    // ── A model: named matrices in one .thermo file ────────────────────────────────────────────

    /** Writes [layers] as one `.thermo` model: "THMD", count, then each name and matrix. */
    fun writeModel(file: File, layers: Map<String, ThermodynamicMatrix>) {
        DataOutputStream(file.outputStream().buffered()).use { d ->
            d.writeInt(0x54484D44); d.writeInt(layers.size)
            for ((name, m) in layers) { d.writeUTF(name); m.write(d) }
        }
    }

    fun readModel(file: File): Map<String, ThermodynamicMatrix> = DataInputStream(file.inputStream().buffered()).use { d ->
        require(d.readInt() == 0x54484D44) { "not a .thermo model" }
        val n = d.readInt()
        LinkedHashMap<String, ThermodynamicMatrix>().apply { repeat(n) { put(d.readUTF(), ThermodynamicMatrix.read(d)) } }
    }
}
