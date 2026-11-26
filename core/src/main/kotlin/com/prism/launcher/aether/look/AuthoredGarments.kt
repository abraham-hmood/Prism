package com.prism.launcher.aether.look

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Garments made the way character artists make clothes: cut as panels and draped over Aether's scan by a cloth
 * simulation (`tools/aether/drape_garment.py`, in Blender), so they hang, fold, gather into rib bands and fall from the
 * bust the way cloth does -- which [GarmentBuilder]'s shells, lifted off the skin, cannot.
 *
 * A draped garment is made once, on the unshaped scan. Every look reshapes her, so each garment vertex is bound to the
 * skin nearest it on the unshaped scan and follows that skin's displacement onto the look's body; the body's collider
 * then keeps it clear. Every colour and pattern of a cut shares its drape: [GarmentSpec.cut] names it.
 *
 * Assets are `.pgar` files (see the tool) named after the cut: "Cable-Knit Sweater" is `cable_knit_sweater.pgar`. A
 * cut with no drape is built by [GarmentBuilder] as before.
 */
object AuthoredGarments {

    /**
     * A garment as draped: interleaved position(3), normal(3), pattern(2), edge(1), and either the panel (v2, hand
     * draped: which arm a sleeve is on) or, with [armDirect], the arm swing coordinate itself (v3, batch draped).
     */
    class Drape(val vertices: FloatArray, val indices: IntArray, val armDirect: Boolean = false) {
        val vertexCount: Int get() = vertices.size / STRIDE
    }

    const val STRIDE = 10

    /** Which arm a panel is on ([ScanBody.ARM_L] or [ScanBody.ARM_R]), or [BODY_PANEL]. */
    const val BODY_PANEL = 0

    /** Reads a drape's bytes by file name, or null where there is none. The app reads assets; tests read files. */
    @Volatile
    var source: ((String) -> ByteArray?)? = null

    private val drapes = ConcurrentHashMap<String, Any>()
    private val NONE = Any()

    fun fileFor(cut: String): String = cut.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_') + ".pgar"

    /** The drape for [cut], or null if it has none (or no [source] is installed). */
    fun drape(cut: String): Drape? {
        if (cut.isEmpty()) return null
        val found = drapes.getOrPut(cut) {
            val bytes = runCatching { source?.invoke(fileFor(cut)) }.getOrNull()
            if (bytes == null) NONE else parse(bytes)
        }
        return found as? Drape
    }

    fun parse(bytes: ByteArray): Drape {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(4).also { b.get(it) }
        require(String(magic) == "PGAR") { "Not a Prism garment" }
        val version = b.int
        if (version == 3) return parseV3(b)
        require(version == 2) { "Unsupported garment version $version" }
        val n = b.int
        val ni = b.int
        val v = FloatArray(n * STRIDE) { b.float }
        val idx = IntArray(ni) { b.int }
        return Drape(v, idx)
    }

    /**
     * v3, from the batch drape (`tools/aether/drape_all.py`): one quantised, compressed sheet of cloth. Its thickness
     * is built here -- an inner face [thickness] in along the normal and a rim round every opening -- so a hem or a
     * neckline shows the edge of real fabric.
     */
    private fun parseV3(b: ByteBuffer): Drape {
        val n = b.int
        val nt = b.int
        val thickness = b.float
        val packed = ByteArray(b.remaining()).also { b.get(it) }
        val inflater = java.util.zip.Inflater()
        inflater.setInput(packed)
        val raw = ByteArray(40 + n * 12 + nt * 6)
        var got = 0
        while (got < raw.size && !inflater.finished()) got += inflater.inflate(raw, got, raw.size - got)
        inflater.end()
        require(got == raw.size) { "Truncated garment" }
        val p = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val lo = FloatArray(3) { p.float }; val hi = FloatArray(3) { p.float }
        val plo = FloatArray(2) { p.float }; val phi = FloatArray(2) { p.float }
        fun u16() = (p.short.toInt() and 0xFFFF) / 65535f
        val pos = FloatArray(n * 3); val pat = FloatArray(n * 2); val edge = FloatArray(n); val arm = FloatArray(n)
        for (i in 0 until n) {
            for (c in 0..2) pos[3 * i + c] = lo[c] + u16() * (hi[c] - lo[c])
            for (c in 0..1) pat[2 * i + c] = plo[c] + u16() * (phi[c] - plo[c])
            edge[i] = (p.get().toInt() and 0xFF) / 255f
            arm[i] = p.get() / 60f
        }
        val tri = IntArray(nt * 3) { p.short.toInt() and 0xFFFF }
        val nrm = FloatArray(n * 3)
        var t = 0
        while (t < tri.size) {
            val a = tri[t]; val bb = tri[t + 1]; val c = tri[t + 2]
            val ux = pos[3 * bb] - pos[3 * a]; val uy = pos[3 * bb + 1] - pos[3 * a + 1]; val uz = pos[3 * bb + 2] - pos[3 * a + 2]
            val vx = pos[3 * c] - pos[3 * a]; val vy = pos[3 * c + 1] - pos[3 * a + 1]; val vz = pos[3 * c + 2] - pos[3 * a + 2]
            val cx = uy * vz - uz * vy; val cy = uz * vx - ux * vz; val cz = ux * vy - uy * vx
            for (v in intArrayOf(a, bb, c)) { nrm[3 * v] += cx; nrm[3 * v + 1] += cy; nrm[3 * v + 2] += cz }
            t += 3
        }
        for (i in 0 until n) {
            val l = sqrt(nrm[3 * i] * nrm[3 * i] + nrm[3 * i + 1] * nrm[3 * i + 1] + nrm[3 * i + 2] * nrm[3 * i + 2]).coerceAtLeast(1e-12f)
            for (c in 0..2) nrm[3 * i + c] /= l
        }
        // Outer face, inner face (reversed), and a rim along each boundary edge (used by exactly one triangle).
        val v = FloatArray(2 * n * STRIDE)
        for (side in 0..1) for (i in 0 until n) {
            val o = (side * n + i) * STRIDE
            val sgn = if (side == 0) 1f else -1f
            for (c in 0..2) {
                v[o + c] = pos[3 * i + c] - (if (side == 1) nrm[3 * i + c] * thickness else 0f)
                v[o + 3 + c] = nrm[3 * i + c] * sgn
            }
            v[o + 6] = pat[2 * i]; v[o + 7] = pat[2 * i + 1]; v[o + 8] = edge[i]; v[o + 9] = arm[i]
        }
        val count = HashMap<Long, Int>()
        val owner = HashMap<Long, Long>()
        t = 0
        while (t < tri.size) {
            for (k in 0..2) {
                val a = tri[t + k]; val c = tri[t + (k + 1) % 3]
                val key = minOf(a, c).toLong() shl 32 or maxOf(a, c).toLong()
                count[key] = (count[key] ?: 0) + 1
                owner[key] = a.toLong() shl 32 or c.toLong()
            }
            t += 3
        }
        val idx = ArrayList<Int>(tri.size * 2 + 64)
        for (x in tri) idx += x
        t = 0
        while (t < tri.size) { idx += tri[t] + n; idx += tri[t + 2] + n; idx += tri[t + 1] + n; t += 3 }
        for ((key, c) in count) if (c == 1) {
            val o = owner.getValue(key)
            val a = (o ushr 32).toInt(); val bb = (o and 0xFFFFFFFFL).toInt()
            // The owning triangle runs a->b; the rim runs b->a on the outside, down to the inner face.
            idx += bb; idx += a; idx += a + n
            idx += bb; idx += a + n; idx += bb + n
        }
        return Drape(v, idx.toIntArray(), armDirect = true)
    }

    // ── Fitting a drape to a look's body ──────────────────────────────────────

    /** Skin samples a garment vertex follows, and how much. */
    private class Binding(val vertex: IntArray, val weight: FloatArray, val arm: FloatArray)

    private const val K = 8

    private val bindings = java.util.Collections.synchronizedMap(java.util.WeakHashMap<ScanBody, MutableMap<Drape, Binding>>())

    /**
     * [drape] on [body]: each vertex moved with the skin it was bound to on [base] (the unshaped scan), then kept
     * [GarmentBuilder.BODY_GAP] clear of [body]. Output is [GarmentBuilder.Mesh]'s layout, so the renderer draws it
     * like any garment.
     */
    fun fit(base: ScanBody, body: ScanBody, drape: Drape, inner: List<GarmentBuilder.Mesh> = emptyList()): GarmentBuilder.Mesh {
        val bind = bindings.getOrPut(base) { java.util.Collections.synchronizedMap(HashMap()) }.getOrPut(drape) { bind(base, drape) }
        val n = drape.vertexCount
        val src = drape.vertices
        val out = FloatArray(n * GarmentBuilder.FLOATS)
        val moved = body !== base
        for (i in 0 until n) {
            val s = i * STRIDE
            val o = i * GarmentBuilder.FLOATS
            var x = src[s]; var y = src[s + 1]; var z = src[s + 2]
            if (moved) {
                for (k in 0 until K) {
                    val v = bind.vertex[i * K + k]
                    val w = bind.weight[i * K + k]
                    if (w == 0f) continue
                    x += w * (body.positions[3 * v] - base.positions[3 * v])
                    y += w * (body.positions[3 * v + 1] - base.positions[3 * v + 1])
                    z += w * (body.positions[3 * v + 2] - base.positions[3 * v + 2])
                }
            }
            out[o] = x; out[o + 1] = y; out[o + 2] = z
            out[o + 6] = src[s + 6]; out[o + 7] = src[s + 7]
            out[o + 8] = src[s + 8]
            out[o + 9] = bind.arm[i]
        }
        // Each garment was draped alone on her body; worn over others it is kept clear of every one beneath it, then
        // of her skin (which wins where they disagree).
        if (inner.isNotEmpty()) {
            val f = GarmentBuilder.FLOATS
            val under = inner.filter { it.vertexCount > 0 }.map { Collider(it.vertices, it.vertices, it.vertexCount, f, 0, 3) to GarmentBuilder.LAYER_GAP }
            Collider.settle(out, f, under, body.collider to GarmentBuilder.BODY_GAP)
        } else if (moved) body.collider.pushOut(out, GarmentBuilder.FLOATS, 0, GarmentBuilder.BODY_GAP)
        normals(out, drape.indices, if (moved || inner.isNotEmpty()) null else src)
        return GarmentBuilder.Mesh(out, drape.indices)
    }

    /**
     * Binds every vertex to its [K] nearest scan vertices, weighted by a Gaussian of their distance whose width is the
     * nearest distance (a sleeve follows its arm; cloth hanging off the bust follows the bust, not the stomach under
     * it). Sleeves take their arm's swing coordinate from the nearest vertex of that arm; the body panel never swings.
     */
    private fun bind(base: ScanBody, drape: Drape): Binding {
        val n = drape.vertexCount
        val grid = Grid(base.positions, base.vertexCount, 0.02f)
        val vs = IntArray(n * K)
        val ws = FloatArray(n * K)
        val arm = FloatArray(n)
        val d2 = FloatArray(K)
        for (i in 0 until n) {
            val s = i * STRIDE
            val x = drape.vertices[s]; val y = drape.vertices[s + 1]; val z = drape.vertices[s + 2]
            val panel = drape.vertices[s + 9].toInt()
            val count = grid.nearest(x, y, z, K, vs, i * K, d2) { true }
            if (count == 0) continue
            val sigma = max(sqrt(d2[0]), 0.01f) * 1.5f
            var sum = 0f
            for (k in 0 until count) {
                val w = exp(-d2[k] / (sigma * sigma))
                ws[i * K + k] = w; sum += w
            }
            if (sum > 0f) for (k in 0 until count) ws[i * K + k] /= sum
            if (drape.armDirect) arm[i] = drape.vertices[s + 9]
            else if (panel == ScanBody.ARM_L || panel == ScanBody.ARM_R) {
                val tmp = IntArray(1); val td = FloatArray(1)
                if (grid.nearest(x, y, z, 1, tmp, 0, td) { base.part(it) == panel } > 0) arm[i] = GarmentBuilder.armCoordinate(base, tmp[0])
            }
        }
        return Binding(vs, ws, arm)
    }

    /** Vertex normals from the triangles (area-weighted); with [keep], the drape's own normals are used instead. */
    private fun normals(out: FloatArray, indices: IntArray, keep: FloatArray?) {
        val f = GarmentBuilder.FLOATS
        val n = out.size / f
        if (keep != null) {
            for (i in 0 until n) for (c in 0..2) out[i * f + 3 + c] = keep[i * STRIDE + 3 + c]
            return
        }
        val acc = FloatArray(n * 3)
        var t = 0
        while (t + 2 < indices.size) {
            val a = indices[t]; val b = indices[t + 1]; val c = indices[t + 2]
            val ux = out[b * f] - out[a * f]; val uy = out[b * f + 1] - out[a * f + 1]; val uz = out[b * f + 2] - out[a * f + 2]
            val vx = out[c * f] - out[a * f]; val vy = out[c * f + 1] - out[a * f + 1]; val vz = out[c * f + 2] - out[a * f + 2]
            val cx = uy * vz - uz * vy; val cy = uz * vx - ux * vz; val cz = ux * vy - uy * vx
            for (v in intArrayOf(a, b, c)) { acc[3 * v] += cx; acc[3 * v + 1] += cy; acc[3 * v + 2] += cz }
            t += 3
        }
        for (i in 0 until n) {
            val l = sqrt(acc[3 * i] * acc[3 * i] + acc[3 * i + 1] * acc[3 * i + 1] + acc[3 * i + 2] * acc[3 * i + 2]).coerceAtLeast(1e-12f)
            out[i * f + 3] = acc[3 * i] / l; out[i * f + 4] = acc[3 * i + 1] / l; out[i * f + 5] = acc[3 * i + 2] / l
        }
    }

    /** A uniform grid over points, for k-nearest lookups. */
    private class Grid(private val p: FloatArray, count: Int, private val cell: Float) {
        private val cells = HashMap<Long, IntArray>()

        init {
            val lists = HashMap<Long, MutableList<Int>>()
            for (i in 0 until count) lists.getOrPut(key(c(p[3 * i]), c(p[3 * i + 1]), c(p[3 * i + 2]))) { ArrayList() } += i
            lists.forEach { (k, v) -> cells[k] = v.toIntArray() }
        }

        private fun c(v: Float) = floor(v / cell).toInt()
        private fun key(x: Int, y: Int, z: Int): Long = ((x + 4096).toLong() shl 42) or ((y + 4096).toLong() shl 21) or (z + 4096).toLong()

        /** Up to [k] nearest points passing [accept], into [out] from [at] with squared distances in [d2]; searches outward ring by ring. */
        fun nearest(x: Float, y: Float, z: Float, k: Int, out: IntArray, at: Int, d2: FloatArray, accept: (Int) -> Boolean): Int {
            var found = 0
            for (i in 0 until k) d2[i] = Float.MAX_VALUE
            val cx = c(x); val cy = c(y); val cz = c(z)
            for (r in 0..8) {
                for (ix in cx - r..cx + r) for (iy in cy - r..cy + r) for (iz in cz - r..cz + r) {
                    if (maxOf(kotlin.math.abs(ix - cx), kotlin.math.abs(iy - cy), kotlin.math.abs(iz - cz)) != r) continue
                    val list = cells[key(ix, iy, iz)] ?: continue
                    for (v in list) {
                        if (!accept(v)) continue
                        val dx = p[3 * v] - x; val dy = p[3 * v + 1] - y; val dz = p[3 * v + 2] - z
                        val d = dx * dx + dy * dy + dz * dz
                        if (d >= d2[k - 1]) continue
                        var j = minOf(found, k - 1)
                        while (j > 0 && d2[j - 1] > d) { d2[j] = d2[j - 1]; out[at + j] = out[at + j - 1]; j-- }
                        d2[j] = d; out[at + j] = v
                        if (found < k) found++
                    }
                }
                // Done once the ring searched holds the k-th nearest: nothing further out can be closer than r cells.
                if (found == k && d2[k - 1] <= (r * cell) * (r * cell)) break
            }
            return found
        }
    }
}
