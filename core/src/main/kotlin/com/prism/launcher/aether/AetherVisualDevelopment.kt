package com.prism.launcher.aether

/**
 * The binocular retino-cortical pathway of AetherCortex's `brain/development/visual_development.py`,
 * grown by the same developmental machinery: two retinas with misaligned ON- and OFF-centre mosaics
 * (Paik & Ringach 2011), topographic landing, Peters'-rule synaptogenesis with overproduction,
 * Hebbian refinement under a fixed budget with a Mexican-hat cortex, and pruning to an adult
 * density. It is the preparation the ocular-dominance, orientation, monocular-deprivation and
 * rewiring experiments are run on; the parity fixture holds its grown strengths to Python's.
 */
class AetherVisualDevelopment(
    genome: AetherGenome, val seed: Long, target: String = "V1C", val retina: Int = 12, val sheet: Int = 16,
    val depriveEye: Int? = null, val depriveWindow: IntRange = IntRange.EMPTY, val events: Int = 900
) {
    private val act = genome.section("development").getJSONObject("activity")
    val nIn = 4 * retina * retina
    val nOut = sheet * sheet
    val eye = IntArray(nIn) { it / (2 * retina * retina) }
    val polarity = IntArray(nIn) { (it % (2 * retina * retina)) / (retina * retina) }
    val l0 = LongArray(nIn)
    val l1 = LongArray(nIn)
    /** Post-major strengths [cortical neuron][input]. */
    val strength: Array<LongArray>
    private val budget: LongArray
    private val eta: Long
    private val density: Long

    init {
        val dev = genome.section("development")
        val projections = genome.array("projections")
        val spec = (0 until projections.length()).map { projections.getJSONObject(it) }.first { it.getString("class") == "thalamocortical" }
        val spacing = 20L
        val r = retina.toLong(); val g = sheet.toLong()
        for (c in 0 until nIn) {
            val pos = (c % (retina * retina)).toLong()
            var a = pos / r * 1000 / (r - 1); var b = pos % r * 1000 / (r - 1)
            if (polarity[c] == 1) {
                val u0 = a - 500; val u1 = b - 500
                // Python floor-divides these signed values; Kotlin's / would truncate.
                val m0 = Math.floorDiv(Math.floorDiv(u0 * 996 - u1 * 87, 1000L) * 108, 100L) + 500
                val m1 = Math.floorDiv(Math.floorDiv(u0 * 87 + u1 * 996, 1000L) * 108, 100L) + 500
                a = m0.coerceIn(0L, 1000L); b = m1.coerceIn(0L, 1000L)
            }
            l0[c] = a; l1[c] = b
        }
        val tx = LongArray(nOut) { (it % sheet) * spacing }
        val ty = LongArray(nOut) { (it / sheet) * spacing }
        val prec0 = minOf(1000L, genome.ratio("EPHA4", "MD", "MD") * genome.ratio("EFNA5", target, "V1C") / 1000)
        val prec1 = minOf(1000L, genome.ratio("EPHA7", "MD", "MD") * genome.ratio("EFNA2", target, "V1C") / 1000)
        val topo = spec.getLong("topography")
        val branches = spec.getInt("branches")
        val tag = "visual/$target"
        val rnd = DevStream(seed, "vlabel/$tag"); val jit = DevStream(seed, "vspread/$tag"); val spot = DevStream(seed, "vspot/$tag")
        val spread = dev.getLong("branch_spread")
        val s0 = topo * prec0 / 1000; val s1 = topo * prec1 / 1000
        val lx = LongArray(nIn * branches); val ly = LongArray(nIn * branches)
        for (c in 0 until nIn) for (b in 0 until branches) {
            val ab = c.toLong() * branches + b
            val a0 = ((s0 * l0[c] + (1000 - s0) * rnd.below(2 * ab, 1001)) / 1000 + jit.signed(2 * ab, spread)).coerceIn(0L, 1000L)
            val a1 = ((s1 * l1[c] + (1000 - s1) * rnd.below(2 * ab + 1, 1001)) / 1000 + jit.signed(2 * ab + 1, spread)).coerceIn(0L, 1000L)
            lx[ab.toInt()] = (a1 * (g - 1) + 500) / 1000 * spacing + spot.below(2 * ab, spacing) - spacing / 2
            ly[ab.toInt()] = (a0 * (g - 1) + 500) / 1000 * spacing + spot.below(2 * ab + 1, spacing) - spacing / 2
        }
        val table = AetherDevelopment.kernelTable(4 * spacing)
        fun q(ab: Int, t: Int): Long {
            val dx = lx[ab] - tx[t]; val dy = ly[ab] - ty[t]
            return table[minOf(DevStream.isqrt(dx * dx + dy * dy), AetherDevelopment.DMAX.toLong()).toInt()]
        }
        var total = 0L
        for (ab in 0 until nIn * branches) for (t in 0 until nOut) total += q(ab, t)
        val peak = spec.getLong("density") * dev.getLong("overproduction") / 1000
        val pMax = (nIn.toLong() * nOut * peak * AetherDevelopment.Q16 / 1000) * AetherDevelopment.Q16 / maxOf(1L, total)
        val form = DevStream(seed, "vform/$tag")
        val s0Init = act.getLong("strength_init")
        strength = Array(nOut) { LongArray(nIn) }
        for (b in 0 until branches) for (c in 0 until nIn) for (t in 0 until nOut) {
            val p = minOf(AetherDevelopment.Q16, (q(c * branches + b, t) * pMax) shr 16)
            if (form.u16(b.toLong() * nIn * nOut + c.toLong() * nOut + t) < p) strength[t][c] = s0Init
        }
        budget = LongArray(nOut) { t -> strength[t].count { it > 0 } * s0Init }
        eta = act.getLong("eta") * genome.ratio("BDNF", target, target) / 1000
        density = spec.getLong("density")
    }

    fun bar(eyeOnly: Int?, k: Int, c0: Long, c1: Long, width: Long = 90, halfLength: Long = 420): LongArray {
        val dx = DIRECTIONS[k][0]; val dy = DIRECTIONS[k][1]
        return LongArray(nIn) { c ->
            val r0 = l0[c] - c0; val r1 = l1[c] - c1
            val across = kotlin.math.abs(r0 * (-dy) + r1 * dx) / 1000
            val along = kotlin.math.abs(r0 * dx + r1 * dy) / 1000
            val inside = along <= halfLength
            val on = inside && polarity[c] == 0 && across <= width
            val off = inside && polarity[c] == 1 && across > width && across <= 2 * width
            if ((on || off) && (eyeOnly == null || eye[c] == eyeOnly)) 256L else 0L
        }
    }

    fun respond(pre: LongArray): LongArray {
        val g = sheet
        val s0 = act.getLong("strength_init")
        val grid = LongArray(nOut) { t ->
            var num = 0L; var fan = 0L
            for (c in 0 until nIn) { val v = strength[t][c]; if (v > 0) { fan++; num += v * pre[c] } }
            num / maxOf(1L, fan * s0)
        }
        fun at(y: Int, x: Int) = if (y in 0 until g && x in 0 until g) grid[y * g + x] else 0L
        return LongArray(nOut) { t ->
            val y = t / g; val x = t % g
            val lateral = grid[t] * 4 + at(y - 1, x) + at(y + 1, x) + at(y, x - 1) + at(y, x + 1)
            var surround = 0L
            for (oy in -2..2) for (ox in -2..2) surround += at(y + oy, x + ox)
            minOf(maxOf(lateral / 4 - surround / 25, 0L), 256L)
        }
    }

    fun develop(): AetherVisualDevelopment {
        val stream = DevStream(seed, "vwaves")
        val asInt = Array(nOut) { IntArray(0) }
        for (e in 0 until events) {
            val eyeNow = stream.below(5L * e, 2).toInt()
            val k = stream.below(5L * e + 1, 8).toInt()
            val c0 = stream.below(5L * e + 2, 1001); val c1 = stream.below(5L * e + 3, 1001)
            var pre = bar(eyeNow, k, c0, c1)
            if (depriveEye == eyeNow && e in depriveWindow) pre = LongArray(nIn)
            val post = respond(pre)
            for (t in 0 until nOut) asInt[t] = IntArray(nIn) { strength[t][it].toInt() }
            AetherDevelopment.hebbian(asInt, pre, post, eta, act, budget)
            for (t in 0 until nOut) for (c in 0 until nIn) strength[t][c] = asInt[t][c].toLong()
        }
        val keep = nIn.toLong() * density / 1000
        for (t in 0 until nOut) {
            val row = strength[t]
            val order = row.indices.sortedWith(compareByDescending<Int> { row[it] }.thenBy { it })
            for ((rank, c) in order.withIndex()) if (rank >= keep) row[c] = 0
        }
        return this
    }

    /** Strengths as big-endian int32, post-major: what the parity fixture hashes. */
    fun strengthBytes(): ByteArray {
        val out = java.nio.ByteBuffer.allocate(nOut * nIn * 4)
        for (t in 0 until nOut) for (c in 0 until nIn) out.putInt(strength[t][c].toInt())
        return out.array()
    }

    companion object {
        val DIRECTIONS = arrayOf(longArrayOf(1000, 0), longArrayOf(924, 383), longArrayOf(707, 707), longArrayOf(383, 924),
            longArrayOf(0, 1000), longArrayOf(-383, 924), longArrayOf(-707, 707), longArrayOf(-924, 383))
    }
}
