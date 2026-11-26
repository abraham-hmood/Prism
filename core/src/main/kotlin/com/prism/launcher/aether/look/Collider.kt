package com.prism.launcher.aether.look

import kotlin.math.floor

/**
 * Keeps one surface outside another.
 *
 * A collider is a cloud of oriented samples -- points with outward normals -- taken from a surface:
 * the scan's vertices, or a garment's. The signed distance of a point from the surface is measured
 * against the nearest sample, along that sample's normal: positive outside, negative inside. At the
 * scan's density (a few millimetres between vertices) that is as good as a distance to the triangles
 * and an order of magnitude cheaper, which matters on the phone where a look is built on demand.
 *
 * Lookups go through a uniform grid of [CELL]-sized cells; only the 27 cells round a point are
 * searched, so a point more than a cell away from every sample is reported as clear of the surface.
 * Clothing and hair are never further inside a body than that.
 */
class Collider(points: FloatArray, normals: FloatArray, private val count: Int, stride: Int = 3, posOffset: Int = 0, normalOffset: Int = 0) {

    private val px = FloatArray(count)
    private val py = FloatArray(count)
    private val pz = FloatArray(count)
    private val nx = FloatArray(count)
    private val ny = FloatArray(count)
    private val nz = FloatArray(count)
    /**
     * The grid, as a counting sort into hash buckets: [bucketStart] (size buckets + 1) indexes runs of
     * [order]. Cells that share a bucket only cost a few extra distance checks; nothing is boxed, so
     * building it over half a million samples on the phone takes milliseconds, not seconds.
     */
    private val mask: Int
    private val bucketStart: IntArray
    private val order: IntArray

    init {
        for (i in 0 until count) {
            px[i] = points[i * stride + posOffset]
            py[i] = points[i * stride + posOffset + 1]
            pz[i] = points[i * stride + posOffset + 2]
            nx[i] = normals[i * stride + normalOffset]
            ny[i] = normals[i * stride + normalOffset + 1]
            nz[i] = normals[i * stride + normalOffset + 2]
        }
        var size = 1024
        while (size < count * 2) size = size shl 1
        mask = size - 1
        val bucketOf = IntArray(count) { bucket(cell(px[it]), cell(py[it]), cell(pz[it])) }
        bucketStart = IntArray(size + 1)
        for (b in bucketOf) bucketStart[b + 1]++
        for (b in 0 until size) bucketStart[b + 1] += bucketStart[b]
        val fill = bucketStart.copyOf(size)
        order = IntArray(count)
        for (i in 0 until count) order[fill[bucketOf[i]]++] = i
    }

    /**
     * Signed distance of (x, y, z) from the surface, and the outward normal there in [normalOut].
     * [Float.POSITIVE_INFINITY] when no sample is within a cell.
     */
    fun signedDistance(x: Float, y: Float, z: Float, normalOut: FloatArray): Float {
        val cx = cell(x); val cy = cell(y); val cz = cell(z)
        var best = -1
        // Buckets are shared by unrelated cells: a sample further than the searched cells reach is
        // one of those, not a neighbour.
        var bestD2 = REACH2
        for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
            val b = bucket(cx + dx, cy + dy, cz + dz)
            for (k in bucketStart[b] until bucketStart[b + 1]) {
                val s = order[k]
                val ex = x - px[s]; val ey = y - py[s]; val ez = z - pz[s]
                val d2 = ex * ex + ey * ey + ez * ez
                if (d2 < bestD2) { bestD2 = d2; best = s }
            }
        }
        if (best < 0) return Float.POSITIVE_INFINITY
        normalOut[0] = nx[best]; normalOut[1] = ny[best]; normalOut[2] = nz[best]
        return (x - px[best]) * nx[best] + (y - py[best]) * ny[best] + (z - pz[best]) * nz[best]
    }

    /**
     * Pushes every point of [buffer] (positions at [posOffset] in records of [stride] floats) that is
     * closer than [gap] to the surface, or inside it, out to [gap] along the surface normal.
     *
     * With [only], just the records flagged there are checked -- after a first full pass, only points
     * something has since moved can have come back inside. Each record that moves is flagged in
     * [moved] (if given). Returns how many moved.
     */
    fun pushOut(buffer: FloatArray, stride: Int, posOffset: Int, gap: Float, only: BooleanArray? = null, moved: BooleanArray? = null): Int {
        val n = FloatArray(3)
        var count = 0
        val records = buffer.size / stride
        for (r in 0 until records) {
            if (only != null && !only[r]) continue
            val i = r * stride + posOffset
            val d = signedDistance(buffer[i], buffer[i + 1], buffer[i + 2], n)
            if (d < gap) {
                val push = gap - d
                buffer[i] += n[0] * push
                buffer[i + 1] += n[1] * push
                buffer[i + 2] += n[2] * push
                moved?.set(r, true)
                count++
            }
        }
        return count
    }

    companion object {
        /**
         * Grid cell size. The search covers the 27 cells round a point, so it finds the surface from
         * up to a cell away -- far deeper than any garment or strand sits inside her after building --
         * while at full scan density a lookup checks a few hundred samples rather than thousands.
         */
        const val CELL = 0.006f
        private const val REACH2 = 4f * CELL * CELL

        /**
         * Keeps the points of [buffer] clear of every surface in [surfaces] (each with its gap), then
         * of [last] -- which therefore wins wherever two surfaces disagree. Repeats only on points
         * that moved, until nothing does.
         */
        fun settle(buffer: FloatArray, stride: Int, surfaces: List<Pair<Collider, Float>>, last: Pair<Collider, Float>, rounds: Int = 30) {
            val records = buffer.size / stride
            var active: BooleanArray? = null
            // In a tight crease (the armpit, where side and arm meet in a V) clearing one wall can land
            // a point behind the other; both walls face outwards, so repeating walks it out.
            for (round in 0 until rounds) {
                val moved = BooleanArray(records)
                var any = 0
                for ((c, gap) in surfaces) any += c.pushOut(buffer, stride, 0, gap, active, moved)
                any += last.first.pushOut(buffer, stride, 0, last.second, active, moved)
                if (any == 0) return
                active = moved
            }
        }
    }

    private fun cell(v: Float): Int = floor(v / CELL).toInt()

    private fun bucket(x: Int, y: Int, z: Int): Int = ((x * 73856093) xor (y * 19349663) xor (z * 83492791)) and mask

}
