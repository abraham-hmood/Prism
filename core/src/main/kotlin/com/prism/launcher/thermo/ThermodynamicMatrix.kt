package com.prism.launcher.thermo

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Thermodynamic / mean-field weight compression: a weight matrix stored as the statistical state of its tiles, and
 * reconstructed one tile at a time inside the multiply that uses it.
 *
 * ## The physics, and where it stops
 *
 * A trained weight tile looks, statistically, like a field: a mean, a variance, and fluctuations. Pure mean-field
 * reconstruction -- keep the moments, resample the rest -- is the "steam explosion": the fluctuations ARE the
 * information, so a model rebuilt from its moments alone outputs noise. What survives is a MIXED PHASE:
 *
 *  * **Frozen condensate.** The largest-magnitude 1-2 % of each tile ([Params.outlierFraction]) is stored exactly
 *    (index, value): the outliers that carry critical pathways never evaporate.
 *  * **Macroscopic field.** The tile's mean, and a renormalization-group coarse-graining: the tile is divided into
 *    k x k cells ([Params.cell]) whose means are kept, so slow variation across the tile is described at the
 *    coarse level.
 *  * **Thermalised bulk.** What is left is "thermalised" by a seeded random rotation (a sign pattern from the tile's
 *    index and the 2-D Walsh-Hadamard transform), after which its coordinates are, to a very good approximation,
 *    independent Gaussians with the tile's residual variance -- exactly the mean-field picture. Each coordinate is
 *    then described with [Params.bits] bits by the Lloyd-Max quantizer, the optimal code for a Gaussian. This is
 *    the part that carries the information, and it is why reconstruction is faithful.
 *  * **Variance preservation.** The optimal code shrinks variance (it reproduces the conditional mean), which compounds
 *    over deep stacks; each tile stores a gain restoring its bulk to the original variance, so activations neither
 *    vanish nor explode across layers.
 *  * **Temperature.** At [temperature] 0 reconstruction is fully deterministic. Above 0, Gaussian fluctuations of the
 *    size the code discarded (the Lloyd-Max distortion times the tile's residual variance, scaled by sqrt(1/k) at the
 *    coarse level), clamped to three standard deviations, are added -- reproducibly, from a counter-based hash.
 *
 * ## No dense materialisation
 *
 * [matVec] reconstructs one tile into a scratch buffer of tile x tile floats, multiplies it into the output, and
 * reuses the buffer for the next tile. Nothing of size rows x cols is ever allocated.
 */
class ThermodynamicMatrix private constructor(
    val rows: Int,
    val cols: Int,
    val params: Params,
    private val tiles: Array<Tile>,
) {

    /**
     * [bits] per bulk coordinate (1..4; the "tank volume" -- fewer bits, more compression), [cell] the RG cell edge in
     * weights (a divisor of [tile]; [tile] itself means one cell per tile), [outlierFraction] the frozen condensate.
     */
    data class Params(
        val tile: Int = 64,
        val bits: Int = 3,
        val cell: Int = 16,
        val outlierFraction: Float = 0.02f,
    ) {
        init {
            require(tile in setOf(16, 32, 64, 128)) { "tile must be 16, 32, 64 or 128" }
            require(bits in 1..4) { "bits must be 1..4" }
            require(cell in 1..tile && tile % cell == 0) { "cell must divide tile" }
            require(outlierFraction in 0f..0.2f) { "outlierFraction must be in 0..0.2" }
        }
    }

    private class Tile(
        val r0: Int, val c0: Int, val h: Int, val w: Int,
        val mean: Float, val sigma: Float, val gain: Float,
        val cellMeans: FloatArray,
        val codes: ByteArray,
        val outIdx: IntArray, val outVal: FloatArray,
    )

    /** Bytes the compressed matrix occupies serialized (see [write]). */
    val serializedBytes: Long get() {
        var b = HEADER_BYTES.toLong()
        val n = params.tile * params.tile
        for (t in tiles) b += 12 + 2L * t.cellMeans.size + 4 + 6L * t.outIdx.size + (n.toLong() * params.bits + 7) / 8
        return b
    }

    /** Compression ratio against float16 weights. */
    val ratioVsFp16: Double get() = rows.toDouble() * cols * 2 / serializedBytes

    /** Bytes the largest scratch buffer [matVec] uses: one tile and its transform, independent of the matrix's size. */
    val scratchBytes: Int get() = 2 * params.tile * params.tile * 4

    /**
     * out = W x, reconstructing each tile into a reused scratch buffer just before its multiply. [temperature] 0 is
     * deterministic; above 0 adds clamped thermal fluctuations ([noiseSeed] makes them reproducible).
     */
    fun matVec(x: FloatArray, out: FloatArray, temperature: Float = 0f, noiseSeed: Long = 0L) {
        require(x.size == cols && out.size == rows)
        java.util.Arrays.fill(out, 0f)
        val scratch = scratch()
        for ((index, t) in tiles.withIndex()) {
            reconstruct(index, t, scratch, temperature, noiseSeed)
            val n = params.tile
            for (r in 0 until t.h) {
                var acc = 0f
                val base = r * n
                for (c in 0 until t.w) acc += scratch[base + c] * x[t.c0 + c]
                out[t.r0 + r] += acc
            }
        }
    }

    /** The whole matrix, for tests and diagnostics only: this IS a dense materialisation. */
    fun toDense(temperature: Float = 0f, noiseSeed: Long = 0L): FloatArray {
        val out = FloatArray(rows * cols)
        val scratch = scratch()
        for ((index, t) in tiles.withIndex()) {
            reconstruct(index, t, scratch, temperature, noiseSeed)
            for (r in 0 until t.h) System.arraycopy(scratch, r * params.tile, out, (t.r0 + r) * cols + t.c0, t.w)
        }
        return out
    }

    private val scratchLocal = ThreadLocal<FloatArray>()
    private fun scratch(): FloatArray = scratchLocal.get()?.takeIf { it.size == 2 * params.tile * params.tile }
        ?: FloatArray(2 * params.tile * params.tile).also { scratchLocal.set(it) }

    /** Runs one tile's reconstruction into [buf] (the first tile x tile floats; the rest is transform space). */
    private fun reconstruct(index: Int, t: Tile, buf: FloatArray, temperature: Float, noiseSeed: Long) {
        val n = params.tile
        val nn = n * n
        val levels = LEVELS[params.bits]
        // Bulk: codes -> Gaussian levels -> inverse rotation.
        for (i in 0 until nn) buf[i] = levels[code(t.codes, i)] * t.sigma * t.gain
        if (temperature > 0f) {
            val amp = temperature * t.sigma * sqrt(DISTORTION[params.bits]) / sqrt(params.cell.toFloat())
            for (i in 0 until nn) {
                val g = gaussian(noiseSeed, index, i)
                buf[i] += (g.coerceIn(-3f, 3f) * amp)
            }
        }
        fwht2d(buf, n)
        applySigns(buf, nn, index)
        // Macroscopic field: the tile mean plus each RG cell's mean.
        val k = params.cell
        val cellsPerRow = n / k
        for (r in 0 until n) for (c in 0 until n) {
            buf[r * n + c] += t.mean + t.cellMeans[(r / k) * cellsPerRow + (c / k)]
        }
        // Frozen condensate: exact.
        for (j in t.outIdx.indices) buf[t.outIdx[j]] = t.outVal[j]
        for (i in 0 until nn) if (!buf[i].isFinite()) buf[i] = 0f
    }

    // ── Serialization (.thermo) ────────────────────────────────────────────────────────────────

    /**
     * Writes the `.thermo` form: "THRM", version, rows, cols, tile, bits, cell, outlier fraction; then per tile its
     * mean, sigma and gain (float32), cell means (float16), outlier count, outliers (uint16 index, float32 value) and
     * packed codes.
     */
    fun write(out: OutputStream) {
        val d = DataOutputStream(out)
        d.writeInt(MAGIC); d.writeInt(VERSION)
        d.writeInt(rows); d.writeInt(cols)
        d.writeInt(params.tile); d.writeInt(params.bits); d.writeInt(params.cell); d.writeFloat(params.outlierFraction)
        for (t in tiles) {
            d.writeFloat(t.mean); d.writeFloat(t.sigma); d.writeFloat(t.gain)
            for (m in t.cellMeans) d.writeShort(Half.fromFloat(m).toInt())
            d.writeInt(t.outIdx.size)
            for (j in t.outIdx.indices) { d.writeShort(t.outIdx[j]); d.writeFloat(t.outVal[j]) }
            d.write(t.codes)
        }
        d.flush()
    }

    companion object {
        private const val MAGIC = 0x5448524D // "THRM"
        private const val VERSION = 1
        private const val HEADER_BYTES = 32

        /** Lloyd-Max reconstruction levels for a unit Gaussian, by bits (index = code). */
        private val LEVELS: Array<FloatArray> = arrayOf(
            floatArrayOf(),
            floatArrayOf(-0.7979f, 0.7979f),
            floatArrayOf(-1.5104f, -0.4528f, 0.4528f, 1.5104f),
            floatArrayOf(-2.1519f, -1.3439f, -0.7560f, -0.2451f, 0.2451f, 0.7560f, 1.3439f, 2.1519f),
            floatArrayOf(-2.7326f, -2.0690f, -1.6180f, -1.2562f, -0.9423f, -0.6568f, -0.3880f, -0.1284f,
                0.1284f, 0.3880f, 0.6568f, 0.9423f, 1.2562f, 1.6180f, 2.0690f, 2.7326f),
        )

        /** Mean squared error of those codes on a unit Gaussian. */
        private val DISTORTION = floatArrayOf(1f, 0.3634f, 0.1175f, 0.03454f, 0.009497f)

        /** Compresses a row-major [rows] x [cols] matrix. */
        fun compress(w: FloatArray, rows: Int, cols: Int, params: Params = Params()): ThermodynamicMatrix {
            require(w.size == rows * cols)
            val n = params.tile
            val nn = n * n
            val k = params.cell
            val cells = (n / k) * (n / k)
            val levels = LEVELS[params.bits]
            val tiles = ArrayList<Tile>()
            val buf = FloatArray(nn)
            val present = BooleanArray(nn)
            var index = 0
            for (r0 in 0 until rows step n) for (c0 in 0 until cols step n) {
                val h = min(n, rows - r0); val wd = min(n, cols - c0)
                // The tile, zero-padded to n x n (padding never reaches the output: matVec skips it).
                java.util.Arrays.fill(buf, 0f)
                java.util.Arrays.fill(present, false)
                var sum = 0.0; var count = 0
                for (r in 0 until h) for (c in 0 until wd) {
                    val v = w[(r0 + r) * cols + c0 + c]
                    buf[r * n + c] = v; present[r * n + c] = true; sum += v; count++
                }
                val mean = (sum / max(count, 1)).toFloat()
                for (i in 0 until nn) buf[i] = if (present[i]) buf[i] - mean else 0f
                // Frozen condensate: the largest |w - mean|.
                val nOut = (count * params.outlierFraction).toInt()
                val outIdx = IntArray(nOut); val outVal = FloatArray(nOut)
                if (nOut > 0) {
                    val order = (0 until nn).filter { present[it] }.sortedByDescending { abs(buf[it]) }.take(nOut)
                    order.forEachIndexed { j, i -> outIdx[j] = i; outVal[j] = buf[i] + mean; buf[i] = 0f }
                }
                // RG coarse-graining: each k x k cell's mean (over present weights, condensate removed).
                val cellMeans = FloatArray(cells)
                if (k < n) {
                    val cs = DoubleArray(cells); val cc = IntArray(cells)
                    val outSet = outIdx.toHashSet()
                    for (r in 0 until n) for (c in 0 until n) {
                        val i = r * n + c
                        if (!present[i] || i in outSet) continue
                        val ci = (r / k) * (n / k) + (c / k); cs[ci] += buf[i]; cc[ci]++
                    }
                    for (ci in 0 until cells) cellMeans[ci] = if (cc[ci] > 0) (cs[ci] / cc[ci]).toFloat() else 0f
                    for (r in 0 until n) for (c in 0 until n) {
                        val i = r * n + c
                        if (present[i] && i !in outSet) buf[i] -= cellMeans[(r / k) * (n / k) + (c / k)]
                    }
                }
                // Thermalise: signs, then the 2-D Walsh-Hadamard transform; the coordinates are now ~ N(0, sigma^2).
                applySigns(buf, nn, index)
                fwht2d(buf, n)
                var ss = 0.0
                for (i in 0 until nn) ss += buf[i].toDouble() * buf[i]
                val sigma = sqrt(ss / nn).toFloat().takeIf { it > 0f } ?: 1e-12f
                // Lloyd-Max codes, then the gain that restores the bulk's variance.
                val codes = ByteArray((nn * params.bits + 7) / 8)
                var rs = 0.0
                for (i in 0 until nn) {
                    val q = nearest(levels, buf[i] / sigma)
                    putCode(codes, i, params.bits, q)
                    rs += (levels[q] * sigma).toDouble().let { it * it }
                }
                val gain = if (rs > 0) sqrt(ss / rs).toFloat() else 1f
                tiles += Tile(r0, c0, h, wd, mean, sigma, gain, cellMeans, codes, outIdx, outVal)
                index++
            }
            return ThermodynamicMatrix(rows, cols, params, tiles.toTypedArray())
        }

        fun read(input: InputStream): ThermodynamicMatrix {
            val d = DataInputStream(input)
            require(d.readInt() == MAGIC) { "not a .thermo matrix" }
            require(d.readInt() == VERSION) { "unknown .thermo version" }
            val rows = d.readInt(); val cols = d.readInt()
            val params = Params(d.readInt(), d.readInt(), d.readInt(), d.readFloat())
            val n = params.tile
            val cells = (n / params.cell) * (n / params.cell)
            val tiles = ArrayList<Tile>()
            for (r0 in 0 until rows step n) for (c0 in 0 until cols step n) {
                val mean = d.readFloat(); val sigma = d.readFloat(); val gain = d.readFloat()
                val cm = FloatArray(cells) { Half.toFloat(d.readShort()) }
                val nOut = d.readInt()
                val oi = IntArray(nOut); val ov = FloatArray(nOut)
                for (j in 0 until nOut) { oi[j] = d.readShort().toInt() and 0xFFFF; ov[j] = d.readFloat() }
                val codes = ByteArray((n * n * params.bits + 7) / 8).also { d.readFully(it) }
                tiles += Tile(r0, c0, min(n, rows - r0), min(n, cols - c0), mean, sigma, gain, cm, codes, oi, ov)
            }
            return ThermodynamicMatrix(rows, cols, params, tiles.toTypedArray())
        }

        private fun nearest(levels: FloatArray, v: Float): Int {
            var best = 0; var bd = Float.MAX_VALUE
            for (q in levels.indices) { val e = abs(levels[q] - v); if (e < bd) { bd = e; best = q } }
            return best
        }

        private fun putCode(codes: ByteArray, i: Int, bits: Int, q: Int) {
            for (b in 0 until bits) if ((q shr b) and 1 == 1) {
                val bit = i * bits + b
                codes[bit ushr 3] = (codes[bit ushr 3].toInt() or (1 shl (bit and 7))).toByte()
            }
        }

        private fun ThermodynamicMatrix.code(codes: ByteArray, i: Int): Int {
            val bits = params.bits
            var q = 0
            for (b in 0 until bits) {
                val bit = i * bits + b
                if ((codes[bit ushr 3].toInt() shr (bit and 7)) and 1 == 1) q = q or (1 shl b)
            }
            return q
        }

        /** The tile's sign pattern, from its index: a 64-bit mixer per word, so no pattern is stored. */
        private fun applySigns(buf: FloatArray, nn: Int, index: Int) {
            var word = 0L
            for (i in 0 until nn) {
                if (i and 63 == 0) word = mix(index.toLong() * 0x9E3779B97F4A7C15uL.toLong() + (i ushr 6))
                if ((word ushr (i and 63)) and 1L == 1L) buf[i] = -buf[i]
            }
        }

        /** Orthonormal 2-D Walsh-Hadamard transform of an n x n block (its own inverse). */
        private fun fwht2d(buf: FloatArray, n: Int) {
            for (r in 0 until n) fwht(buf, r * n, 1, n)
            for (c in 0 until n) fwht(buf, c, n, n)
        }

        private fun fwht(v: FloatArray, start: Int, stride: Int, n: Int) {
            var h = 1
            while (h < n) {
                var i = 0
                while (i < n) {
                    for (j in i until i + h) {
                        val a = v[start + j * stride]; val b = v[start + (j + h) * stride]
                        v[start + j * stride] = a + b; v[start + (j + h) * stride] = a - b
                    }
                    i += h shl 1
                }
                h = h shl 1
            }
            val s = (1.0 / sqrt(n.toDouble())).toFloat()
            for (j in 0 until n) v[start + j * stride] *= s
        }

        private fun mix(x0: Long): Long {
            var x = x0
            x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
            x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
            return x xor (x ushr 31)
        }

        /** A standard Gaussian from (seed, tile, element): Box-Muller over two hashed uniforms. */
        private fun gaussian(seed: Long, tile: Int, i: Int): Float {
            val h = mix(seed * 31 + tile.toLong() * 1_000_003 + i)
            val u1 = ((h ushr 11) + 1).toDouble() / (1L shl 53).toDouble()
            val u2 = (mix(h) ushr 11).toDouble() / (1L shl 53).toDouble()
            return (sqrt(-2.0 * ln(u1)) * kotlin.math.cos(2 * Math.PI * u2)).toFloat()
        }
    }
}

/** IEEE half precision, for the serialized cell means. */
internal object Half {
    fun fromFloat(f: Float): Short {
        val bits = java.lang.Float.floatToIntBits(f)
        val sign = (bits ushr 16) and 0x8000
        val exp = ((bits ushr 23) and 0xFF) - 127 + 15
        var mant = bits and 0x7FFFFF
        if (exp <= 0) {
            if (exp < -10) return sign.toShort()
            mant = (mant or 0x800000) shr (1 - exp)
            return (sign or (mant + 0x1000 shr 13)).toShort()
        }
        if (exp >= 31) return (sign or 0x7BFF).toShort()
        val half = sign or (exp shl 10) or (mant + 0x1000 shr 13)
        return half.toShort()
    }

    fun toFloat(h: Short): Float {
        val v = h.toInt() and 0xFFFF
        val sign = (v and 0x8000) shl 16
        val exp = (v ushr 10) and 0x1F
        val mant = v and 0x3FF
        val bits = when (exp) {
            0 -> if (mant == 0) sign else {
                var e = -1; var m = mant
                do { e++; m = m shl 1 } while (m and 0x400 == 0)
                sign or ((127 - 15 - e) shl 23) or ((m and 0x3FF) shl 13)
            }
            31 -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(bits)
    }
}
