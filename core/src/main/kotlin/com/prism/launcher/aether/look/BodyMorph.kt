package com.prism.launcher.aether.look

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reshapes the scan to a [BodyShape].
 *
 * The scan has no skeleton and no blend shapes, so every modifier is a smooth deformation of the
 * surface in rest space, confined to its region by a soft weight. There are two kinds, and every
 * named shape in [BodyCatalog] is a parameter vector for one of them:
 *
 *  - **FEATURE** -- eyes, nose, lips, ears, shoulders, breasts, butt, feet, toes. A feature has a
 *    centre and a frame (x outwards for paired features, y up, z out of the body) and an ellipsoid of
 *    influence. Inside it the surface is scaled, shifted and rolled about the centre, its upper and
 *    lower halves scaled separately, fading to nothing at the ellipsoid's edge.
 *  - **SEGMENT** -- head, neck, arms, fingers, chest, waist, hips, thighs, calves. A segment is an
 *    axis (a chain of joints, or the torso's centre line). The cross-section round it is scaled side
 *    to side and front to back, tapered along it, and given bulges at chosen points along it,
 *    favouring the front, back, inside or outside.
 *
 * Lengths (legs, arms, neck, torso, fingers, toes) stretch along the limb and carry everything beyond.
 * Landmarks ride along with the surface -- they are deformed as points labelled with their body part
 * -- so the blink, makeup, clothes and hair all fit the new shape. Normals are rebuilt from the new
 * surface, and the torso profile is measured again.
 */
object BodyMorph {

    private val X = floatArrayOf(1f, 0f, 0f)
    private val Y = floatArrayOf(0f, 1f, 0f)
    private val Z = floatArrayOf(0f, 0f, 1f)

    // ── Measurements of the scan ──────────────────────────────────────────────

    /** Where everything is on the unchanged scan. Measured once per scan. */
    class Frame(val body: ScanBody) {
        val l = body.landmarks
        fun lm(n: String) = body.landmark(n)
        val midX = lm("chest")[0]
        val eyeL = lm("eye_l"); val eyeR = lm("eye_r")
        val iod = dist(eyeL, eyeR)
        val s = iod / 0.064f
        val faceRight = norm(sub(eyeR, eyeL))
        val faceFwd: FloatArray = norm(cross(faceRight, Y)).let { if (it[2] < 0f) neg(it) else it }
        val faceUp = norm(cross(faceFwd, faceRight)).let { if (it[1] < 0f) neg(it) else it }
        val neckY = lm("neck")[1]
        val chinY = lm("chin")[1]
        val shoulderY = (lm("shoulder_l")[1] + lm("shoulder_r")[1]) / 2f
        val hipY = (lm("hip_l")[1] + lm("hip_r")[1]) / 2f
        val kneeY = (lm("knee_l")[1] + lm("knee_r")[1]) / 2f
        val ankleY = (lm("ankle_l")[1] + lm("ankle_r")[1]) / 2f

        fun side(p: FloatArray) = if (p[0] >= midX) 1f else -1f

        /** Mean of the scan vertices passing [keep]. */
        private fun mean(keep: (Int) -> Boolean): FloatArray? {
            var n = 0; val m = FloatArray(3)
            for (v in 0 until body.vertexCount) if (keep(v)) { n++; for (c in 0..2) m[c] += body.positions[3 * v + c] }
            return if (n == 0) null else FloatArray(3) { m[it] / n }
        }

        /** The vertex passing [keep] with the greatest [score]. */
        private fun extreme(keep: (Int) -> Boolean, score: (Int) -> Float): FloatArray? {
            var best = -1; var bestScore = -Float.MAX_VALUE
            for (v in 0 until body.vertexCount) if (keep(v)) { val sc = score(v); if (sc > bestScore) { bestScore = sc; best = v } }
            return if (best < 0) null else body.positions.copyOfRange(3 * best, 3 * best + 3)
        }

        private fun x(v: Int) = body.positions[3 * v]
        private fun y(v: Int) = body.positions[3 * v + 1]
        private fun z(v: Int) = body.positions[3 * v + 2]

        /** Ear centres, left then right: the head's outermost points at eye height. */
        val ears: List<FloatArray> = listOf(1f, -1f).map { sd ->
            val eyeY = (eyeL[1] + eyeR[1]) / 2f
            val band = { v: Int -> body.part(v) == ScanBody.HEAD && y(v) in (eyeY - 0.05f)..(eyeY + 0.005f) && (x(v) - midX) * sd > 0f }
            val tip = extreme(band) { v -> abs(x(v) - midX) } ?: floatArrayOf(midX + sd * 0.075f, eyeY - 0.02f, lm("neck")[2])
            mean { v -> band(v) && abs(x(v) - midX) > abs(tip[0] - midX) - 0.012f } ?: tip
        }

        /** Breast apexes: the torso's front-most points either side, at chest height. */
        val breasts: List<FloatArray> = listOf(1f, -1f).map { sd ->
            val cy = lm("chest")[1]
            extreme({ v -> body.part(v) == ScanBody.TORSO && y(v) in (cy - 0.13f)..(cy + 0.02f) && (x(v) - midX) * sd > 0.03f }) { v -> z(v) }
                ?: floatArrayOf(midX + sd * 0.09f, cy - 0.04f, lm("chest")[2] + 0.1f)
        }

        /** Butt apexes: the back-most points either side, just below the pelvis. */
        val butts: List<FloatArray> = listOf(1f, -1f).map { sd ->
            val py = lm("pelvis")[1]
            extreme({ v -> (body.part(v) == ScanBody.TORSO || body.part(v) == ScanBody.LEG_L || body.part(v) == ScanBody.LEG_R) &&
                y(v) in (py - 0.2f)..(py + 0.03f) && (x(v) - midX) * sd in 0.02f..0.16f }) { v -> -z(v) }
                ?: floatArrayOf(midX + sd * 0.08f, py - 0.08f, lm("pelvis")[2] - 0.12f)
        }

        class Foot(val lo: FloatArray, val hi: FloatArray, val leg: Int) {
            val centre = FloatArray(3) { (lo[it] + hi[it]) / 2f }
            val half = FloatArray(3) { (hi[it] - lo[it]) / 2f }
        }

        /** Each foot's bounds: leg vertices below the ankle. */
        val feet: List<Foot> = listOf(ScanBody.LEG_L to "ankle_l", ScanBody.LEG_R to "ankle_r").map { (leg, ankle) ->
            val lo = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
            val hi = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            val top = lm(ankle)[1] + 0.015f
            for (v in 0 until body.vertexCount) if (body.part(v) == leg && y(v) < top) for (c in 0..2) {
                lo[c] = min(lo[c], body.positions[3 * v + c]); hi[c] = max(hi[c], body.positions[3 * v + c])
            }
            Foot(lo, hi, leg)
        }

        val footCm: Float = feet.map { (it.hi[2] - it.lo[2]) * 100f }.filter { it in 15f..35f }.average().toFloat().takeIf { !it.isNaN() } ?: 23.5f

        /** Toe groups per foot: all toes, the big toe (inside), the pinky (outside). */
        class Toes(val all: Pair<FloatArray, FloatArray>, val big: Pair<FloatArray, FloatArray>, val pinky: Pair<FloatArray, FloatArray>, val baseZ: Float)

        val toes: List<Toes> = feet.map { foot ->
            val baseZ = foot.hi[2] - 0.05f
            val inward = -side(foot.centre)
            val width = foot.hi[0] - foot.lo[0]
            val innerX = if (inward > 0) foot.hi[0] else foot.lo[0]
            val outerX = if (inward > 0) foot.lo[0] else foot.hi[0]
            fun group(x0: Float, x1: Float): Pair<FloatArray, FloatArray> {
                val lo = min(x0, x1); val hi = max(x0, x1)
                val c = floatArrayOf((lo + hi) / 2f, foot.lo[1] + 0.015f, (baseZ + foot.hi[2]) / 2f + 0.005f)
                val r = floatArrayOf(max(0.008f, (hi - lo) / 2f + 0.004f), 0.022f, 0.032f)
                return c to r
            }
            Toes(
                all = group(foot.lo[0], foot.hi[0]),
                big = group(innerX, innerX - inward * width * 0.36f),
                pinky = group(outerX, outerX + inward * width * 0.22f),
                baseZ = baseZ,
            )
        }

        val armChains = listOf(ScanBody.ARM_L to "l", ScanBody.ARM_R to "r").associate { (p, sd) ->
            p to listOf(lm("shoulder_$sd"), lm("elbow_$sd"), lm("wrist_$sd"), lm("fingertip_$sd"))
        }
        val legChains = listOf(ScanBody.LEG_L to "l", ScanBody.LEG_R to "r").associate { (p, sd) ->
            p to listOf(lm("hip_$sd"), lm("knee_$sd"), lm("ankle_$sd"), lm("toe_$sd"))
        }

        private fun fractions(chain: List<FloatArray>): FloatArray {
            val lengths = chain.zipWithNext { a, b -> dist(a, b) }
            val total = lengths.sum()
            var acc = 0f
            return FloatArray(chain.size) { i -> if (i == 0) 0f else { acc += lengths[i - 1]; acc / total } }
        }

        val armT = armChains.mapValues { fractions(it.value) }   // shoulder, elbow, wrist, fingertip
        val legT = legChains.mapValues { fractions(it.value) }   // hip, knee, ankle, toe
        /** Where the knuckles fall on the arm's 0..1 coordinate. */
        val knuckleT = armT.mapValues { (_, f) -> f[2] + (1f - f[2]) * 0.45f }

        /** The navel: the deepest point of the front of the belly, near the midline. */
        val navel: FloatArray = run {
            val y0 = lm("pelvis")[1] + 0.04f; val y1 = lm("waist")[1] + 0.02f
            extreme({ v -> body.part(v) == ScanBody.TORSO && y(v) in y0..y1 && abs(x(v) - midX) < 0.012f && z(v) > lm("waist")[2] }) { v -> -z(v) + 0.0f }
                ?: floatArrayOf(midX, (y0 + y1) / 2f, lm("waist")[2] + 0.1f)
        }

        /** The scan's vertices welded by position (texture seams repeat them), for normals. */
        val weld: IntArray
        val weldCount: Int

        init {
            val ids = HashMap<Long, Int>(body.vertexCount * 2)
            weld = IntArray(body.vertexCount) { v ->
                val key = (Math.round(x(v) * 1e5f).toLong() * 73856093L) xor (Math.round(y(v) * 1e5f).toLong() * 19349663L) xor (Math.round(z(v) * 1e5f).toLong() * 83492791L)
                ids.getOrPut(key) { ids.size }
            }
            weldCount = ids.size
            BodyCatalog.baseFootCm = footCm
        }

        /** Neighbours of each welded vertex (CSR). */
        val adjStart: IntArray
        val adj: IntArray

        /**
         * The seams between body parts (arm and torso at the armpit, torso and leg at the hip, head and
         * neck): welded vertices within [SEAM_RINGS] edges of one, and how close (1 on the seam).
         */
        val seam: IntArray
        val seamWeight: FloatArray

        init {
            val tris = body.indices
            val pairs = LongArray(tris.size * 2)
            var k = 0
            var t = 0
            while (t < tris.size) {
                for (e in 0 until 3) {
                    val a = weld[tris[t + e]]; val b = weld[tris[t + (e + 1) % 3]]
                    if (a != b) { pairs[k++] = (a.toLong() shl 32) or b.toLong(); pairs[k++] = (b.toLong() shl 32) or a.toLong() }
                }
                t += 3
            }
            val sorted = pairs.copyOf(k).also { it.sort() }
            val unique = ArrayList<Long>(k / 2)
            for (i in sorted.indices) if (i == 0 || sorted[i] != sorted[i - 1]) unique += sorted[i]
            adjStart = IntArray(weldCount + 1)
            for (pr in unique) adjStart[(pr ushr 32).toInt() + 1]++
            for (i in 0 until weldCount) adjStart[i + 1] += adjStart[i]
            adj = IntArray(unique.size)
            val fill = adjStart.copyOf(weldCount)
            for (pr in unique) { val a = (pr ushr 32).toInt(); adj[fill[a]++] = (pr and 0xFFFFFFFFL).toInt() }

            val partOf = IntArray(weldCount)
            for (v in 0 until body.vertexCount) partOf[weld[v]] = body.part(v)
            val ring = IntArray(weldCount) { -1 }
            var frontier = ArrayList<Int>()
            for (v in 0 until weldCount) for (j in adjStart[v] until adjStart[v + 1]) if (partOf[adj[j]] != partOf[v]) { ring[v] = 0; frontier += v; break }
            var r = 0
            while (frontier.isNotEmpty() && r < SEAM_RINGS) {
                r++
                val next = ArrayList<Int>()
                for (v in frontier) for (j in adjStart[v] until adjStart[v + 1]) { val u = adj[j]; if (ring[u] < 0) { ring[u] = r; next += u } }
                frontier = next
            }
            val zone = (0 until weldCount).filter { ring[it] >= 0 }
            seam = zone.toIntArray()
            seamWeight = FloatArray(seam.size) { 1f - ring[seam[it]].toFloat() / (SEAM_RINGS + 1) }
        }

        /**
         * Normals averaged over a few rings, per scan vertex. Skin pushed out along its normal uses
         * these: in a tight crease (between fingers the scan fused) single-vertex normals point every
         * which way, and pushing along them tears the crease open.
         */
        val smoothNormals: FloatArray by lazy { smooth(body.normals, 6) }

        /** [normals] (per scan vertex) averaged over [rounds] rings. */
        fun smooth(normals: FloatArray, rounds: Int): FloatArray {
            var acc = FloatArray(weldCount * 3)
            for (v in 0 until body.vertexCount) for (c in 0..2) acc[3 * weld[v] + c] = normals[3 * v + c]
            repeat(rounds) {
                val next = FloatArray(weldCount * 3)
                for (v in 0 until weldCount) {
                    var x = acc[3 * v]; var y = acc[3 * v + 1]; var z = acc[3 * v + 2]
                    for (j in adjStart[v] until adjStart[v + 1]) { val u = 3 * adj[j]; x += acc[u]; y += acc[u + 1]; z += acc[u + 2] }
                    val l = sqrt(x * x + y * y + z * z).takeIf { it > 1e-9f } ?: 1f
                    next[3 * v] = x / l; next[3 * v + 1] = y / l; next[3 * v + 2] = z / l
                }
                acc = next
            }
            return FloatArray(body.vertexCount * 3) { acc[3 * weld[it / 3] + it % 3] }
        }
    }

    /** How far either side of a part seam the reshaping is blended, in edges (a few cm on the scan). */
    private const val SEAM_RINGS = 14

    @Volatile private var cached: Frame? = null

    fun frame(body: ScanBody): Frame = cached?.takeIf { it.body === body } ?: Frame(body).also { cached = it }

    @Volatile private var lastTopology: Frame? = null

    /** How long the last reshape spent in each stage, for tuning. */
    @Volatile var lastTimings = ""

    /**
     * [body]'s normals averaged over a few rings, for collision: in a crease (the cleft of the
     * buttocks, the armpit) they point out of it, so a point caught between the walls is pushed out
     * of the crease rather than back and forth between them. Any reshaped body shares the scan's
     * topology, so the scan's welds and neighbours serve.
     */
    fun collisionNormals(body: ScanBody): FloatArray {
        val f = lastTopology?.takeIf { it.body.indices === body.indices } ?: (cached?.takeIf { it.body.indices === body.indices } ?: Frame(body)).also { lastTopology = it }
        return f.smooth(body.normals, 6)
    }

    // ── The working set: scan vertices plus landmarks ─────────────────────────

    private class Points(val p: FloatArray, val n: FloatArray, val part: IntArray, val t: FloatArray, val count: Int)

    private val LANDMARK_PARTS = mapOf(
        "eye_l" to ScanBody.HEAD, "eye_r" to ScanBody.HEAD, "mouth" to ScanBody.HEAD, "nose" to ScanBody.HEAD, "chin" to ScanBody.HEAD,
        "crown" to ScanBody.HEAD, "neck" to ScanBody.TORSO, "chest" to ScanBody.TORSO, "waist" to ScanBody.TORSO, "pelvis" to ScanBody.TORSO,
        "shoulder_l" to ScanBody.ARM_L, "elbow_l" to ScanBody.ARM_L, "wrist_l" to ScanBody.ARM_L, "fingertip_l" to ScanBody.ARM_L,
        "shoulder_r" to ScanBody.ARM_R, "elbow_r" to ScanBody.ARM_R, "wrist_r" to ScanBody.ARM_R, "fingertip_r" to ScanBody.ARM_R,
        "hip_l" to ScanBody.LEG_L, "knee_l" to ScanBody.LEG_L, "ankle_l" to ScanBody.LEG_L, "toe_l" to ScanBody.LEG_L,
        "hip_r" to ScanBody.LEG_R, "knee_r" to ScanBody.LEG_R, "ankle_r" to ScanBody.LEG_R, "toe_r" to ScanBody.LEG_R,
    )

    // ── Applying a shape ───────────────────────────────────────────────────────

    /** [base] reshaped to [shape]; [base] itself when nothing about the shape changes geometry. */
    fun apply(base: ScanBody, shape: BodyShape): ScanBody {
        val f = frame(base)
        // Skin colour is the shader's; the size standard only changes how foot size reads.
        val geometric = shape.values.keys.any { !it.startsWith("skin.") && it != "feet.standard" }
        if (!geometric) return base

        // Scan vertices, then the landmarks, all deformed alike.
        val names = base.landmarks.keys.filter { it in LANDMARK_PARTS }
        val count = base.vertexCount + names.size
        val p = FloatArray(count * 3).also { base.positions.copyInto(it) }
        val n = FloatArray(count * 3).also { f.smoothNormals.copyInto(it) }
        val part = IntArray(count) { if (it < base.vertexCount) base.part(it) else LANDMARK_PARTS.getValue(names[it - base.vertexCount]) }
        val t = FloatArray(count) { if (it < base.vertexCount) base.limbT[it] else 0f }
        names.forEachIndexed { i, name ->
            base.landmark(name).copyInto(p, (base.vertexCount + i) * 3)
            val k = base.vertexCount + i
            t[k] = when {
                name.startsWith("elbow") -> f.armT.getValue(part[k])[1]
                name.startsWith("wrist") -> f.armT.getValue(part[k])[2]
                name.startsWith("fingertip") -> 1f
                name.startsWith("knee") -> f.legT.getValue(part[k])[1]
                name.startsWith("ankle") -> f.legT.getValue(part[k])[2]
                name.startsWith("toe") -> 1f
                else -> 0f
            }
        }
        val pts = Points(p, n, part, t, count)

        val t0 = System.nanoTime()
        local(pts, f, shape)
        lengths(pts, f, shape)
        val t1 = System.nanoTime()
        blendSeams(pts.p, base, f)
        val t2 = System.nanoTime()

        // Out again: the surface, its new normals, the landmarks, the profile.
        val positions = p.copyOf(base.vertexCount * 3)
        val normals = normalsOf(positions, base.indices, f)
        val landmarks = LinkedHashMap(base.landmarks)
        names.forEachIndexed { i, name -> landmarks[name] = p.copyOfRange((base.vertexCount + i) * 3, (base.vertexCount + i) * 3 + 3) }
        val t3 = System.nanoTime()
        val profile = profileOf(positions, base, landmarks.getValue("crown")[1])
        val t4 = System.nanoTime()
        val lift = relift(positions, normals, base, f)
        val t5 = System.nanoTime()
        lastTimings = "shape ${(t1 - t0) / 1_000_000} ms, seams ${(t2 - t1) / 1_000_000}, normals ${(t3 - t2) / 1_000_000}, profile ${(t4 - t3) / 1_000_000}, envelope ${(t5 - t4) / 1_000_000}"
        return base.morphed(positions, normals, landmarks, profile, lift)
    }

    // ── 1. Local shape: every region, measured on the unchanged scan ──────────

    private fun local(pts: Points, f: Frame, s: BodyShape) {
        fun shapeOf(id: String, list: BodyCatalog.ShapeList): FloatArray? = s.choice(id).takeIf { it > 0 }?.let { list.params[it] }
        val headOnly = { i: Int -> if (pts.part[i] == ScanBody.HEAD) 1f else 0f }

        // Head.
        val headAxis = listOf(floatArrayOf(f.midX, f.neckY, f.lm("neck")[2]), f.lm("crown").let { floatArrayOf(it[0], it[1], (f.lm("neck")[2] + it[2]) / 2f) })
        val headW = { i: Int -> if (pts.part[i] == ScanBody.HEAD) smooth(f.neckY - 0.005f, f.neckY + 0.04f, pts.p[3 * i + 1]) else 0f }
        shapeOf("head.headShape", BodyCatalog.HEADS)?.let { segment(pts, headAxis, it, headW, f, torsoLike = true) }
        jawAndCheeks(pts, f, s, headAxis, headW)
        face(pts, f, s)
        s.slider("head.headSize").takeIf { it != 0f }?.let { k ->
            val c = floatArrayOf(f.midX, f.neckY, f.lm("neck")[2])
            scaleAbout(pts, c, 1f + 0.12f * k, headW)
        }
        // Eyes.
        val eyeShape = shapeOf("head.eyeShape", BodyCatalog.EYES)
        val eyeSize = 1f + 0.18f * s.slider("head.eyeSize")
        val eyeShift = 0.12f * s.slider("head.eyeDistance")
        val eyeRise = 0.25f * s.slider("head.eyeHeight")
        for (eye in listOf(f.eyeL, f.eyeR)) {
            val out = if (dot(sub(eye, f.lm("nose")), f.faceRight) > 0f) f.faceRight else neg(f.faceRight)
            val c = add(eye, scale(f.faceFwd, -0.006f * f.s))
            val r = floatArrayOf(0.024f * f.s, 0.017f * f.s, 0.02f * f.s)
            val params = (eyeShape ?: BodyCatalog.FEATURE_IDENTITY).copyOf()
            params[3] += eyeShift * f.iod / r[0]
            params[4] += eyeRise * 0.03f * f.s / r[1]
            feature(pts, c, out, f.faceUp, f.faceFwd, r, params, eyeSize, headOnly)
        }
        // Nose.
        run {
            val shape = shapeOf("head.noseShape", BodyCatalog.NOSES)
            val len = s.slider("head.noseLength"); val size = s.slider("head.noseSize"); val width = s.slider("head.noseWidth")
            if (shape == null && len == 0f && size == 0f && width == 0f) return@run
            val params = (shape ?: BodyCatalog.FEATURE_IDENTITY).copyOf()
            params[0] *= 1f + 0.2f * width
            params[1] *= 1f + 0.18f * len
            val c = add(add(f.lm("nose"), scale(f.faceUp, 0.01f * f.s)), scale(f.faceFwd, -0.014f * f.s))
            feature(pts, c, f.faceRight, f.faceUp, f.faceFwd, floatArrayOf(0.022f * f.s, 0.032f * f.s, 0.028f * f.s), params, 1f + 0.15f * size, headOnly)
        }
        // Lips.
        run {
            val shape = shapeOf("head.lipShape", BodyCatalog.LIPS)
            val size = s.slider("head.lipSize"); val width = s.slider("head.lipWidth")
            if (shape == null && size == 0f && width == 0f) return@run
            val params = (shape ?: BodyCatalog.FEATURE_IDENTITY).copyOf()
            params[0] *= 1f + 0.15f * width
            params[1] *= 1f + 0.25f * size
            params[2] *= 1f + 0.12f * size
            val c = add(f.lm("mouth"), scale(f.faceFwd, -0.008f * f.s))
            feature(pts, c, f.faceRight, f.faceUp, f.faceFwd, floatArrayOf(0.033f * f.s, 0.018f * f.s, 0.02f * f.s), params, 1f, headOnly)
        }
        // Ears.
        run {
            val shape = shapeOf("head.earShape", BodyCatalog.EARS)
            val size = s.slider("head.earSize")
            if (shape == null && size == 0f) return@run
            for (ear in f.ears) {
                val out = if (ear[0] >= f.midX) X else neg(X)
                feature(pts, ear, out, Y, Z, floatArrayOf(0.016f, 0.036f, 0.026f), shape ?: BodyCatalog.FEATURE_IDENTITY, 1f + 0.2f * size, headOnly)
            }
        }

        // Neck.
        run {
            val shape = shapeOf("neck.shape", BodyCatalog.NECKS)?.copyOf() ?: BodyCatalog.SEGMENT_IDENTITY.copyOf()
            shape[0] += 0.12f * s.slider("neck.width")
            shape[1] += 0.12f * s.slider("neck.thickness")
            if (shape.contentEquals(BodyCatalog.SEGMENT_IDENTITY)) return@run
            val y0 = f.shoulderY - 0.01f; val y1 = f.chinY - 0.005f
            val axis = listOf(floatArrayOf(f.midX, y0, f.lm("neck")[2]), floatArrayOf(f.midX, y1, f.lm("neck")[2]))
            segment(pts, axis, shape, { i ->
                val pp = 3 * i
                if (pts.part[i] == ScanBody.ARM_L || pts.part[i] == ScanBody.ARM_R) 0f
                else band(pts.p[pp + 1], y0, y1, 0.025f) * (1f - smooth(0.06f, 0.1f, abs(pts.p[pp] - f.midX)))
            }, f, torsoLike = true)
        }

        // Shoulders.
        shapeOf("shoulders.shape", BodyCatalog.SHOULDERS)?.let { shape ->
            for (sd in listOf("l", "r")) {
                val sh = f.lm("shoulder_$sd")
                val out = if (sh[0] >= f.midX) X else neg(X)
                val c = add(sh, floatArrayOf(0f, 0.03f, 0f))
                feature(pts, c, out, Y, Z, floatArrayOf(0.08f, 0.07f, 0.08f), shape, 1f) { i -> if (pts.part[i] == ScanBody.HEAD) 0f else 1f }
            }
        }

        // Arms.
        for ((arm, chain) in f.armChains) {
            val ft = f.armT.getValue(arm)
            val wristT = ft[2]
            val onArm = { i: Int -> pts.part[i] == arm }
            val upper = chain.subList(0, 3)
            val armShape = BodyCatalog.SEGMENT_IDENTITY.copyOf()
            shapeOf("arms.shape", BodyCatalog.ARM_SHAPES)?.let { addInto(armShape, it) }
            shapeOf("arms.muscle", BodyCatalog.ARM_MUSCLES)?.let { addInto(armShape, it) }
            armShape[0] += 0.15f * s.slider("arms.width"); armShape[1] += 0.15f * s.slider("arms.width")
            if (!armShape.contentEquals(BodyCatalog.SEGMENT_IDENTITY)) {
                segment(pts, upper, armShape, { i -> if (onArm(i)) smooth(0.02f, 0.1f, pts.t[i]) * (1f - smooth(wristT - 0.02f, wristT + 0.03f, pts.t[i])) else 0f }, f, torsoLike = false, side = f.side(chain[0]))
            }
            s.slider("arms.forearm").takeIf { it != 0f }?.let { k ->
                val fs = BodyCatalog.SEGMENT_IDENTITY.copyOf().also { it[0] = 0.15f * k; it[1] = 0.15f * k }
                segment(pts, chain.subList(1, 3), fs, { i -> if (onArm(i)) band(pts.t[i], ft[1] + 0.02f, wristT, 0.04f) else 0f }, f, torsoLike = false, side = f.side(chain[0]))
            }
            // Hands, fingers and thumbs.
            val knuckle = f.knuckleT.getValue(arm)
            s.slider("arms.hand").takeIf { it != 0f }?.let { k ->
                scaleAbout(pts, chain[2], 1f + 0.15f * k) { i -> if (onArm(i)) smooth(wristT - 0.03f, wristT + 0.01f, pts.t[i]) else 0f }
            }
            val handDir = norm(sub(chain[3], chain[2]))
            // The thumb: the part of the hand standing forward of the hand's line (arms hang palms
            // in, thumbs forward), as a soft membership so nothing tears where it meets the palm.
            val thumbness = { i: Int ->
                if (!onArm(i)) 0f else {
                    val r = sub(pt(pts, i), closestOn(pt(pts, i), chain[2], chain[3]).first)
                    smooth(0.008f, 0.018f, r[2]) * band(pts.t[i], wristT + 0.02f, knuckle + 0.06f, 0.025f)
                }
            }
            val fingerShape = shapeOf("fingers.shape", BodyCatalog.FINGERS)
            fingerShape?.let { segment(pts, chain.subList(2, 4), it, { i -> if (onArm(i)) smooth(knuckle - 0.04f, knuckle + 0.02f, pts.t[i]) else 0f }, f, torsoLike = false, side = f.side(chain[0])) }
            s.slider("fingers.width").takeIf { it != 0f }?.let { k ->
                inflate(pts, 0.0035f * k) { i -> if (onArm(i)) (1f - thumbness(i)) * smooth(knuckle - 0.03f, knuckle + 0.01f, pts.t[i]) else 0f }
            }
            s.slider("fingers.thumbWidth").takeIf { it != 0f }?.let { k -> inflate(pts, 0.004f * k) { i -> thumbness(i) } }
            s.slider("fingers.length").takeIf { it != 0f }?.let { k ->
                val base = chain[2].let { w -> add(w, scale(handDir, (knuckle - wristT) / (1f - wristT) * dist(chain[2], chain[3]))) }
                stretchFrom(pts, base, handDir, 0.25f * k) { i -> if (onArm(i)) (1f - thumbness(i)) * smooth(knuckle - 0.05f, knuckle, pts.t[i]) else 0f }
            }
            s.slider("fingers.thumbLength").takeIf { it != 0f }?.let { k ->
                val thumbDir = norm(add(handDir, floatArrayOf(0f, 0f, 0.9f)))
                stretchFrom(pts, add(chain[2], scale(handDir, 0.02f)), thumbDir, 0.2f * k) { i -> thumbness(i) }
            }
        }

        // Chest and breasts.
        val chestY = f.lm("chest")[1]
        val notLimb = { i: Int -> if (pts.part[i] == ScanBody.TORSO) 1f else 0f }
        // The ribcage carries the top of each arm with it, fading out down the upper arm, so the
        // armpit does not shear when the chest moves.
        val chestAndUpperArms = { i: Int ->
            when (pts.part[i]) {
                ScanBody.TORSO -> 1f
                ScanBody.ARM_L, ScanBody.ARM_R -> 1f - smooth(0.04f, 0.3f, pts.t[i])
                else -> 0f
            }
        }
        run {
            val shape = BodyCatalog.SEGMENT_IDENTITY.copyOf()
            shape[0] += 0.12f * s.slider("chest.width")
            shape[1] += 0.12f * s.slider("chest.depth")
            if (!shape.contentEquals(BodyCatalog.SEGMENT_IDENTITY)) torsoBand(pts, f, chestY, 0.1f, shape, chestAndUpperArms)
            s.slider("chest.height").takeIf { it != 0f }?.let { k ->
                translate(pts, floatArrayOf(0f, 0.025f * k, 0f)) { i -> chestAndUpperArms(i) * exp(-((pts.p[3 * i + 1] - chestY) / 0.1f).pow(2)) }
            }
        }
        run {
            val shape = shapeOf("chest.breastShape", BodyCatalog.BREASTS)
            val cup = BodyCatalog.cupScale(s.choice("chest.cup"))
            val h = s.slider("chest.breastHeight"); val sp = s.slider("chest.breastSpacing")
            val proj = s.slider("chest.breastProjection"); val lift = s.slider("chest.breastLift")
            if (shape == null && cup == 1f && h == 0f && sp == 0f && proj == 0f && lift == 0f) return@run
            for (apex in f.breasts) {
                val out = if (apex[0] >= f.midX) X else neg(X)
                val r = floatArrayOf(0.085f, 0.085f, 0.08f)
                val c = add(apex, floatArrayOf(0f, 0f, -0.06f))
                val params = (shape ?: BodyCatalog.FEATURE_IDENTITY).copyOf()
                params[2] *= 1f + 0.18f * proj
                params[4] += 0.25f * h
                params[3] += 0.2f * sp
                params[7] *= 1f + 0.12f * lift
                params[8] *= 1f - 0.08f * lift
                feature(pts, c, out, Y, Z, r, params, cup, notLimb)
            }
        }

        // Abs and waist.
        val waistY = f.lm("waist")[1]
        run {
            val type = BodyCatalog.STOMACH_TYPES.getOrNull(s.choice("abs.type")) ?: "Her own"
            val shape = BodyCatalog.SEGMENT_IDENTITY.copyOf()
            val (bulge, width) = when (type) {
                "Flat" -> -0.05f to 0f; "Thin" -> -0.07f to -0.06f; "Toned" -> -0.04f to -0.02f; "Athletic" -> -0.03f to 0.01f
                "Ripped" -> -0.05f to -0.01f; "Soft" -> 0.05f to 0.03f; "Rounded" -> 0.09f to 0.04f; "Big" -> 0.16f to 0.1f
                "Curvy" -> 0.04f to 0.02f; "Petite" -> -0.04f to -0.05f; "Full" -> 0.11f to 0.07f; else -> 0f to 0f
            }
            // Stomach height moves where the fullness sits; on her own stomach it moves her own.
            val height = s.slider("abs.height")
            shape[3] = if (bulge == 0f && height != 0f) 0.03f else bulge
            shape[4] = 0.4f + 0.25f * height
            shape[5] = if (bulge == 0f && height != 0f) -0.03f else 0f
            shape[6] = 0.4f - 0.25f * height
            shape[7] = if (shape[3] != 0f) 1f else 0f
            shape[0] = width + 0.12f * s.slider("abs.width")
            if (!shape.contentEquals(BodyCatalog.SEGMENT_IDENTITY)) {
                val y0 = f.lm("pelvis")[1]; val y1 = chestY - 0.06f
                torsoBand(pts, f, (y0 + y1) / 2f, (y1 - y0) / 2f, shape, notLimb, y0, y1)
            }
            val def = if (type in BodyCatalog.DEFINED_STOMACHS) (if (type == "Ripped") 1f else if (type == "Athletic") 0.7f else 0.45f) * (1f + s.slider("abs.definition")) else 0f
            if (def > 0f) sixPack(pts, f, def)
        }
        run {
            val shape = shapeOf("abs.waistShape", BodyCatalog.WAISTS)?.copyOf() ?: BodyCatalog.SEGMENT_IDENTITY.copyOf()
            val k = s.slider("abs.waist")
            shape[0] += 0.14f * k; shape[1] += 0.1f * k
            if (!shape.contentEquals(BodyCatalog.SEGMENT_IDENTITY)) torsoBand(pts, f, waistY, 0.08f, shape, notLimb)
        }
        s.slider("abs.navel").takeIf { it != 0f }?.let { k ->
            displaceNear(pts, f.navel, 0.02f, -0.004f * k, notLimb)
        }

        // Hips and butt.
        run {
            val shape = shapeOf("hips.shape", BodyCatalog.HIP_SHAPES)?.copyOf() ?: BodyCatalog.SEGMENT_IDENTITY.copyOf()
            shape[0] += 0.12f * s.slider("hips.width")
            val hipLength = s.slider("hips.length")
            val half = 0.08f * (1f + 0.4f * hipLength)
            // Longer hips carry their width further down the thigh.
            if (hipLength != 0f) { shape[5] += 0.05f * hipLength; shape[6] = 0.15f; if (shape[9] + shape[10] + shape[7] + shape[8] == 0f) shape[10] = 1f }
            if (!shape.contentEquals(BodyCatalog.SEGMENT_IDENTITY)) {
                torsoBand(pts, f, f.hipY - 0.02f, half, shape, { i -> if (pts.part[i] == ScanBody.ARM_L || pts.part[i] == ScanBody.ARM_R || pts.part[i] == ScanBody.HEAD) 0f else 1f })
            }
        }
        run {
            val shape = shapeOf("hips.buttShape", BodyCatalog.BUTTS)
            val size = s.slider("hips.buttSize"); val width = s.slider("hips.buttWidth")
            val length = s.slider("hips.buttLength"); val lift = s.slider("hips.buttLift")
            if (shape == null && size == 0f && width == 0f && length == 0f && lift == 0f) return@run
            for (apex in f.butts) {
                val out = if (apex[0] >= f.midX) X else neg(X)
                val params = (shape ?: BodyCatalog.FEATURE_IDENTITY).copyOf()
                params[0] *= 1f + 0.15f * width
                params[1] *= 1f + 0.15f * length
                params[4] += 0.25f * lift
                val c = add(apex, floatArrayOf(0f, 0f, 0.07f))
                feature(pts, c, out, Y, neg(Z), floatArrayOf(0.095f, 0.115f, 0.1f), params, 1f + 0.15f * size) { i ->
                    if (pts.part[i] == ScanBody.ARM_L || pts.part[i] == ScanBody.ARM_R) 0f else 1f
                }
            }
        }

        // Legs.
        for ((leg, chain) in f.legChains) {
            val lt = f.legT.getValue(leg)
            val onLeg = { i: Int -> pts.part[i] == leg }
            val side = f.side(chain[0])
            val thigh = shapeOf("legs.thighShape", BodyCatalog.THIGHS)?.copyOf() ?: BodyCatalog.SEGMENT_IDENTITY.copyOf()
            thigh[0] += 0.14f * s.slider("legs.thighWidth"); thigh[1] += 0.1f * s.slider("legs.thighWidth")
            if (!thigh.contentEquals(BodyCatalog.SEGMENT_IDENTITY)) {
                segment(pts, chain.subList(0, 2), thigh, { i -> if (onLeg(i)) 1f - smooth(lt[1] - 0.03f, lt[1] + 0.03f, pts.t[i]) else 0f }, f, torsoLike = false, side = side)
            }
            val calf = shapeOf("legs.calfShape", BodyCatalog.CALVES)?.copyOf() ?: BodyCatalog.SEGMENT_IDENTITY.copyOf()
            calf[0] += 0.14f * s.slider("legs.calfWidth"); calf[1] += 0.12f * s.slider("legs.calfWidth")
            val calfSize = s.slider("legs.calfSize"); val calfHeight = s.slider("legs.calfHeight")
            if (calfSize != 0f || calfHeight != 0f) {
                // The calf muscle: a bulge at the back, at a height the calf-height slider moves.
                calf[5] += 0.12f * calfSize + 0.03f * abs(calfHeight)
                calf[6] = 0.3f - 0.18f * calfHeight
                if (calf[7] + calf[8] + calf[9] + calf[10] == 0f) calf[8] = 0.8f
            }
            if (!calf.contentEquals(BodyCatalog.SEGMENT_IDENTITY)) {
                segment(pts, chain.subList(1, 3), calf, { i -> if (onLeg(i)) band(pts.t[i], lt[1], lt[2], 0.03f) else 0f }, f, torsoLike = false, side = side)
            }
        }

        // Feet and toes.
        for ((fi, foot) in f.feet.withIndex()) {
            val onFoot = { i: Int -> if (pts.part[i] == foot.leg && pts.p[3 * i + 1] < foot.hi[1] + 0.01f) 1f - smooth(foot.hi[1] - 0.02f, foot.hi[1] + 0.01f, pts.p[3 * i + 1]) else 0f }
            val out = if (foot.centre[0] >= f.midX) X else neg(X)
            val heel = floatArrayOf(foot.centre[0], foot.lo[1], foot.lo[2])
            s.slider("feet.size").takeIf { it != 0f }?.let { k ->
                val sz = 1f + 0.15f * k
                for (i in 0 until pts.count) {
                    val w = onFoot(i); if (w == 0f) continue
                    val o = 3 * i
                    pts.p[o + 2] = heel[2] + (pts.p[o + 2] - heel[2]) * (1f + (sz - 1f) * w)
                    pts.p[o] = foot.centre[0] + (pts.p[o] - foot.centre[0]) * (1f + (sz - 1f) * 0.6f * w)
                }
            }
            s.slider("feet.width").takeIf { it != 0f }?.let { k ->
                for (i in 0 until pts.count) { val w = onFoot(i); if (w > 0f) pts.p[3 * i] = foot.centre[0] + (pts.p[3 * i] - foot.centre[0]) * (1f + 0.15f * k * w) }
            }
            s.slider("feet.arch").takeIf { it != 0f }?.let { k ->
                val inward = -f.side(foot.centre)
                for (i in 0 until pts.count) {
                    val w = onFoot(i); if (w == 0f) continue
                    val o = 3 * i
                    val along = (pts.p[o + 2] - foot.lo[2]) / max(0.05f, foot.hi[2] - foot.lo[2])
                    val inner = ((pts.p[o] - foot.centre[0]) * inward / max(0.01f, foot.half[0])).coerceIn(0f, 1f)
                    val lift = exp(-((along - 0.45f) / 0.18f).pow(2)) * inner * smooth(foot.lo[1], foot.lo[1] + 0.02f, pts.p[o + 1] + 0.0f).let { 1f - it * 0.5f }
                    pts.p[o + 1] += 0.008f * k * lift * w
                }
            }
            s.slider("feet.heel").takeIf { it != 0f }?.let { k ->
                val c = floatArrayOf(foot.centre[0], foot.lo[1] + 0.03f, foot.lo[2] + 0.03f)
                feature(pts, c, out, Y, neg(Z), floatArrayOf(0.035f, 0.035f, 0.04f), BodyCatalog.FEATURE_IDENTITY, 1f + 0.15f * k) { i -> onFoot(i) }
            }
            shapeOf("feet.shape", BodyCatalog.FEET)?.let { shape ->
                feature(pts, foot.centre, out, Y, Z, FloatArray(3) { foot.half[it] * 1.25f + 0.01f }, shape, 1f) { i -> onFoot(i) }
            }
            val toes = f.toes[fi]
            val onToes = { i: Int -> if (onFoot(i) > 0f) smooth(toes.baseZ - 0.01f, toes.baseZ + 0.01f, pts.p[3 * i + 2]) else 0f }
            val all = shapeOf("toes.shape", BodyCatalog.TOES)
            val toeSize = s.slider("toes.size")
            if (all != null || toeSize != 0f) feature(pts, toes.all.first, out, Y, Z, toes.all.second, all ?: BodyCatalog.FEATURE_IDENTITY, 1f + 0.15f * toeSize, onToes)
            val big = shapeOf("toes.bigShape", BodyCatalog.BIG_TOES); val bigSize = s.slider("toes.bigSize")
            if (big != null || bigSize != 0f) feature(pts, toes.big.first, neg(out), Y, Z, toes.big.second, big ?: BodyCatalog.FEATURE_IDENTITY, 1f + 0.2f * bigSize, onToes)
            val pinky = shapeOf("toes.pinkyShape", BodyCatalog.PINKY_TOES); val pinkySize = s.slider("toes.pinkySize")
            if (pinky != null || pinkySize != 0f) feature(pts, toes.pinky.first, out, Y, Z, toes.pinky.second, pinky ?: BodyCatalog.FEATURE_IDENTITY, 1f + 0.2f * pinkySize, onToes)
            s.slider("toes.length").takeIf { it != 0f }?.let { k ->
                stretchFrom(pts, floatArrayOf(0f, 0f, toes.baseZ), Z, 0.25f * k) { i -> onToes(i) }
            }
        }
    }

    /** Jaw width, chin length and cheekbones: the lower face. */
    private fun jawAndCheeks(pts: Points, f: Frame, s: BodyShape, headAxis: List<FloatArray>, headW: (Int) -> Float) {
        val jaw = s.slider("head.jawWidth")
        if (jaw != 0f) {
            val crownY = f.lm("crown")[1]
            val jawT = ((f.chinY + 0.03f) - f.neckY) / (crownY - f.neckY)
            val shape = BodyCatalog.SEGMENT_IDENTITY.copyOf().also { it[3] = 0.1f * jaw; it[4] = jawT; it[10] = 1f }
            segment(pts, headAxis, shape, headW, f, torsoLike = true)
        }
        s.slider("head.chinLength").takeIf { it != 0f }?.let { k ->
            val c = add(f.lm("chin"), scale(f.faceFwd, -0.015f))
            translateNear(pts, c, floatArrayOf(0.035f, 0.022f, 0.035f), scale(f.faceUp, -0.008f * k)) { i -> if (pts.part[i] == ScanBody.HEAD) 1f else 0f }
        }
        s.slider("head.cheekbones").takeIf { it != 0f }?.let { k ->
            for (eye in listOf(f.eyeL, f.eyeR)) {
                val out = if (dot(sub(eye, f.lm("nose")), f.faceRight) > 0f) f.faceRight else neg(f.faceRight)
                val c = add(add(eye, scale(f.faceUp, -0.03f * f.s)), scale(out, 0.012f * f.s))
                val params = BodyCatalog.FEATURE_IDENTITY.copyOf().also { it[5] = 0.12f * k; it[0] = 1f + 0.04f * k }
                feature(pts, add(c, scale(f.faceFwd, -0.015f)), out, f.faceUp, f.faceFwd, floatArrayOf(0.028f, 0.022f, 0.025f), params, 1f) { i ->
                    if (pts.part[i] == ScanBody.HEAD) 1f else 0f
                }
            }
        }
    }

    /**
     * The Face region: a face shape ([BodyCatalog.FACES]) and the face sliders, combined into one
     * parameter vector, then applied as
     * - a WIDTH PROFILE: the face widened or narrowed about its midline by an amount that varies with
     *   height -- forehead, temples, cheekbones, jaw angle, chin -- strongest at the front of the head
     *   and fading round to the back and down into the neck;
     * - LENGTHS: the lower face lengthened below the eyes, the forehead raised above the brows, the
     *   midface and philtrum lengthened (everything below the nose, or the lip, moving down);
     * - VOLUMES: cheeks, hollows, brow bone, jaw angles, chin and dimples pushed along the skin normal.
     */
    private fun face(pts: Points, f: Frame, s: BodyShape) {
        val ids = BodyCatalog.inRegion(BodyCatalog.Region.FACE).map { it.id }
        if (ids.none { s.values.containsKey(it) }) return
        val p = (s.choice("face.shape").takeIf { it > 0 }?.let { BodyCatalog.FACES.params[it] } ?: BodyCatalog.FACE_IDENTITY).copyOf()
        val width = s.slider("face.width")
        for (k in 0..4) p[k] += 0.08f * width
        p[0] += 0.08f * s.slider("face.foreheadWidth")
        p[1] += 0.08f * s.slider("face.temples")
        p[4] += 0.1f * s.slider("face.chinWidth")
        p[5] += 0.08f * s.slider("face.length")
        p[7] += s.slider("face.cheekFullness")
        p[8] += s.slider("face.jawDefinition")
        p[9] += s.slider("face.chinProjection")

        val head = { i: Int -> if (pts.part[i] == ScanBody.HEAD) 1f else 0f }
        val eyeY = (f.eyeL[1] + f.eyeR[1]) / 2f
        val eyeMid = floatArrayOf((f.eyeL[0] + f.eyeR[0]) / 2f, eyeY, (f.eyeL[2] + f.eyeR[2]) / 2f)
        val noseY = f.lm("nose")[1]
        val mouth = f.lm("mouth")
        val mouthY = mouth[1]
        val crownY = f.lm("crown")[1]
        val chinY = f.chinY
        // The head's centre, behind the eyes, and the heights the width profile is pinned at.
        val centre = add(eyeMid, scale(f.faceFwd, -0.085f * f.s))
        val jawY = mouthY - 0.004f * f.s + 0.012f * f.s * s.slider("face.jawAngle")
        val cheekY = (noseY + eyeY) / 2f
        val templeY = eyeY + 0.025f * f.s
        val foreheadY = eyeY + 0.06f * f.s
        val keysY = floatArrayOf(chinY, jawY, cheekY, templeY, foreheadY, crownY)
        val keysW = floatArrayOf(p[4], p[3], p[2], p[1], p[0], 0f)
        val jawDef = p[8]
        fun widthAt(y: Float): Float {
            var w = when {
                y <= keysY[0] -> keysW[0]
                y >= keysY[5] -> 0f
                else -> {
                    var k = 0
                    while (k < 4 && y > keysY[k + 1]) k++
                    val t = smooth(keysY[k], keysY[k + 1], y)
                    keysW[k] + (keysW[k + 1] - keysW[k]) * t
                }
            }
            // A defined jaw: fuller right at the angle, narrower just above it.
            w += 0.035f * jawDef * gauss(y, jawY, 0.008f * f.s) - 0.015f * jawDef * gauss(y, jawY + 0.022f * f.s, 0.01f * f.s)
            return w
        }
        val foreheadRaise = 0.12f * s.slider("face.foreheadHeight")
        val browY = eyeY + 0.025f * f.s
        val midface = 0.006f * f.s * s.slider("face.midface")
        val philtrum = 0.004f * f.s * s.slider("face.philtrum")
        val lipTop = (noseY + mouthY) / 2f
        for (i in 0 until pts.count) {
            if (pts.part[i] != ScanBody.HEAD) continue
            val o = 3 * i
            val px = pts.p[o]; val py = pts.p[o + 1]; val pz = pts.p[o + 2]
            val rx = px - centre[0]; val ry = py - centre[1]; val rz = pz - centre[2]
            // How much this point is "face": the front of the head, fading round the sides to the back.
            val fwd = rx * f.faceFwd[0] + ry * f.faceFwd[1] + rz * f.faceFwd[2]
            val lat = rx * f.faceRight[0] + ry * f.faceRight[1] + rz * f.faceRight[2]
            val radial = sqrt(fwd * fwd + lat * lat).takeIf { it > 1e-5f } ?: continue
            val front = smooth(-0.55f, 0.35f, fwd / radial)
            // Nothing moves below the jaw's underside: the neck stays where it is.
            val neck = smooth(chinY - 0.035f * f.s, chinY - 0.005f * f.s, py)
            val w = front * neck
            if (w <= 0f) continue
            // Width.
            val grow = widthAt(py) * w
            var dx = f.faceRight[0] * lat * grow; var dy = f.faceRight[1] * lat * grow; var dz = f.faceRight[2] * lat * grow
            // Lengths.
            var down = 0f
            if (py < eyeY) down += (eyeY - py) * p[5]
            down += midface * smooth(noseY, noseY - 0.015f * f.s, py)
            down += philtrum * smooth(lipTop, lipTop - 0.01f * f.s, py)
            if (py > browY) down -= (py - browY) * foreheadRaise * (1f - smooth(crownY - 0.04f * f.s, crownY, py))
            dx -= f.faceUp[0] * down * w; dy -= f.faceUp[1] * down * w; dz -= f.faceUp[2] * down * w
            pts.p[o] += dx; pts.p[o + 1] += dy; pts.p[o + 2] += dz
        }
        // Volumes, along the skin.
        for (eye in listOf(f.eyeL, f.eyeR)) {
            val out = if (dot(sub(eye, f.lm("nose")), f.faceRight) > 0f) f.faceRight else neg(f.faceRight)
            val cheek = add(add(eye, scale(f.faceUp, -0.035f * f.s)), scale(out, 0.01f * f.s))
            if (p[7] != 0f) displaceNear(pts, cheek, 0.03f * f.s, 0.005f * f.s * p[7], head)
            val hollows = s.slider("face.cheekHollows") + 0.5f * max(0f, jawDef)
            if (hollows != 0f) displaceNear(pts, add(add(eye, scale(f.faceUp, -0.058f * f.s)), scale(out, 0.022f * f.s)), 0.022f * f.s, -0.003f * f.s * hollows, head)
            s.slider("face.browRidge").takeIf { it != 0f }?.let { k ->
                displaceNear(pts, add(eye, scale(f.faceUp, 0.02f * f.s)), 0.022f * f.s, 0.003f * f.s * k, head)
            }
            s.slider("face.dimples").takeIf { it != 0f }?.let { k ->
                // Beside the mouth the cheek curves back from the lips: the dimple sits on that curve.
                val c = add(add(add(mouth, scale(out, 0.026f * f.s)), scale(f.faceUp, -0.004f * f.s)), scale(f.faceFwd, -0.009f * f.s))
                displaceNear(pts, c, 0.014f * f.s, -0.0022f * f.s * k, head)
            }
        }
        // The jaw angle, raised or lowered under each ear.
        s.slider("face.jawAngle").takeIf { it != 0f }?.let { k ->
            for (ear in f.ears) {
                val c = add(add(ear, scale(f.faceUp, -0.04f * f.s)), scale(f.faceFwd, 0.012f * f.s))
                translateNear(pts, c, floatArrayOf(0.025f * f.s, 0.025f * f.s, 0.03f * f.s), scale(f.faceUp, 0.007f * f.s * k), head)
            }
        }
        if (p[6] != 0f) {
            val c = add(f.lm("chin"), scale(f.faceFwd, -0.012f * f.s))
            translateNear(pts, c, floatArrayOf(0.02f * f.s, 0.02f * f.s, 0.03f * f.s), scale(f.faceUp, -0.006f * f.s * p[6]), head)
        }
        if (p[9] != 0f) {
            val c = add(f.lm("chin"), scale(f.faceFwd, -0.015f * f.s))
            translateNear(pts, c, floatArrayOf(0.03f * f.s, 0.025f * f.s, 0.035f * f.s), scale(f.faceFwd, 0.008f * f.s * p[9]), head)
        }
    }

    /** Defined abdominals: a groove down the middle, three rows of pads either side, then the obliques. */
    private fun sixPack(pts: Points, f: Frame, strength: Float) {
        val top = f.lm("chest")[1] - 0.1f
        val navelY = f.navel[1]
        for (i in 0 until pts.count) {
            if (pts.part[i] != ScanBody.TORSO) continue
            val o = 3 * i
            val y = pts.p[o + 1]
            if (y < navelY - 0.06f || y > top + 0.02f) continue
            val section = f.body.sectionAt(y)
            val cz = (section[3] + section[4]) / 2f
            if (pts.p[o + 2] < cz) continue
            val u = (pts.p[o] - f.midX) / 0.05f
            val v = (y - navelY) / max(0.05f, top - navelY)
            val rows = 0.5f + 0.5f * cos(v * 3f * 2f * Math.PI.toFloat())
            val columns = exp(-((abs(u) - 0.55f) / 0.35f).pow(2))
            val groove = exp(-(u / 0.12f).pow(2))
            val oblique = exp(-((abs(u) - 1.6f) / 0.25f).pow(2)) * 0.6f
            val fade = smooth(-0.15f, 0.05f, v) * (1f - smooth(0.95f, 1.05f, v))
            val d = (0.0022f * columns * (0.6f + 0.4f * rows) - 0.0016f * groove - 0.0012f * oblique) * strength * fade
            for (c in 0..2) pts.p[o + c] += pts.n[o + c] * d
        }
    }

    // ── 2. Lengths, shifts and heights: these move whole parts of her ────────

    private fun lengths(pts: Points, f: Frame, s: BodyShape) {
        // Legs: stretched between two heights, with everything above riding up and the feet planted.
        // Arms hang past the hips, so they ride along whole instead of being stretched.
        fun vertical(y0: Float, y1: Float, k: Float) {
            if (k == 0f) return
            val grow = (y1 - y0) * k
            for (i in 0 until pts.count) {
                val o = 3 * i + 1
                val y = pts.p[o]
                val arm = pts.part[i] == ScanBody.ARM_L || pts.part[i] == ScanBody.ARM_R
                pts.p[o] = when {
                    arm && y0 < f.shoulderY -> y + grow
                    y <= y0 -> y
                    y >= y1 -> y + grow
                    else -> y0 + (y - y0) * (1f + k)
                }
            }
        }
        vertical(f.kneeY, f.hipY, 0.15f * s.slider("legs.thighHeight"))
        vertical(f.ankleY + 0.02f, f.kneeY, 0.15f * s.slider("legs.calfLength"))
        vertical(f.ankleY + 0.02f, f.hipY, 0.12f * s.slider("legs.length"))
        vertical(f.lm("pelvis")[1] + 0.03f, f.lm("waist")[1] + 0.06f, 0.2f * s.slider("abs.length"))
        // The neck: only the head rides up; the shoulders and arms stay.
        s.slider("neck.length").takeIf { it != 0f }?.let { k ->
            val y0 = f.shoulderY + 0.01f; val y1 = f.chinY
            val grow = (y1 - y0) * 0.3f * k
            for (i in 0 until pts.count) {
                if (pts.part[i] == ScanBody.ARM_L || pts.part[i] == ScanBody.ARM_R) continue
                val o = 3 * i + 1
                val y = pts.p[o]
                if (y > y1) pts.p[o] = y + grow else if (y > y0) pts.p[o] = y0 + (y - y0) * (1f + 0.3f * k)
            }
        }
        // Thigh gap: each leg tilts out from the hip.
        s.slider("legs.thighGap").takeIf { it != 0f }?.let { k ->
            for (i in 0 until pts.count) {
                if (pts.part[i] != ScanBody.LEG_L && pts.part[i] != ScanBody.LEG_R) continue
                val o = 3 * i
                val drop = ((f.hipY - pts.p[o + 1]) / max(0.1f, f.hipY - f.kneeY)).coerceIn(0f, 1f)
                // The leg's own side, not the point's: at the crotch a leg's skin crosses the midline.
                val legSide = f.side(f.legChains.getValue(pts.part[i])[0])
                pts.p[o] += legSide * 0.012f * k * smooth(0f, 1f, drop)
            }
        }
        // Arms: longer from the shoulder, the hand carried out to the new wrist.
        s.slider("arms.length").takeIf { it != 0f }?.let { k ->
            for ((arm, chain) in f.armChains) {
                val dir = norm(sub(chain[2], chain[0]))
                val reach = dist(chain[0], chain[2])
                for (i in 0 until pts.count) {
                    if (pts.part[i] != arm) continue
                    val o = 3 * i
                    val along = dot(sub(pt(pts, i), chain[0]), dir).coerceIn(0f, reach)
                    val shift = 0.12f * k * along * smooth(0.02f, 0.12f, along / reach + 0f)
                    for (c in 0..2) pts.p[o + c] += dir[c] * shift
                }
            }
        }
        // Shoulders: width carries the arm out; height raises the shoulder line and the arm with it.
        val width = s.slider("shoulders.width"); val height = s.slider("shoulders.height")
        if (width != 0f || height != 0f) {
            for ((arm, chain) in f.armChains) {
                val sh = chain[0]
                val sd = f.side(sh)
                val move = floatArrayOf(sd * 0.02f * width, 0.02f * height, 0f)
                for (i in 0 until pts.count) {
                    // One field for arm and torso alike near the shoulder, so the skin where they
                    // meet moves together; further down the arm it is carried whole.
                    val near = 1f - smooth(0.06f, 0.16f, dist(pt(pts, i), sh))
                    val w = when {
                        pts.part[i] == arm -> max(near, smooth(0.02f, 0.18f, pts.t[i]))
                        pts.part[i] != ScanBody.HEAD && f.side(pt(pts, i)) == sd -> near
                        else -> 0f
                    }
                    if (w == 0f) continue
                    for (c in 0..2) pts.p[3 * i + c] += move[c] * w
                }
            }
        }
    }

    // ── The two deformations ──────────────────────────────────────────────────

    /**
     * FEATURE: scale, shift and roll the surface inside an ellipsoid at [c] with frame ([ax] outwards,
     * [ay] up, [az] out of the body) and radii [r]; [params] as in [BodyCatalog.FEATURE_IDENTITY],
     * times an overall [size].
     */
    private fun feature(pts: Points, c: FloatArray, ax: FloatArray, ay: FloatArray, az: FloatArray, r: FloatArray, params: FloatArray, size: Float, mask: (Int) -> Float) {
        val sx = params[0] * size; val sy = params[1] * size; val sz = params[2] * size
        val roll = Math.toRadians(params[6].toDouble()).toFloat()
        val cr = cos(roll); val sr = sin(roll)
        val reach = max(r[0], max(r[1], r[2]))
        for (i in 0 until pts.count) {
            val o = 3 * i
            val dx = pts.p[o] - c[0]; val dy = pts.p[o + 1] - c[1]; val dz = pts.p[o + 2] - c[2]
            if (abs(dx) > reach || abs(dy) > reach || abs(dz) > reach) continue
            val qx = (dx * ax[0] + dy * ax[1] + dz * ax[2]) / r[0]
            val qy = (dx * ay[0] + dy * ay[1] + dz * ay[2]) / r[1]
            val qz = (dx * az[0] + dy * az[1] + dz * az[2]) / r[2]
            val d = sqrt(qx * qx + qy * qy + qz * qz)
            if (d >= 1f) continue
            val m = mask(i)
            if (m <= 0f) continue
            val w = (1f - smooth(0.55f, 1f, d)) * m
            val rx = qx * cr - qy * sr
            val ry = qx * sr + qy * cr
            val half = params[8] + (params[7] - params[8]) * smooth(-0.6f, 0.6f, qy)
            val nx = rx * sx * half + params[3]
            val ny = ry * sy * half + params[4]
            val nz = qz * sz * half + params[5]
            for (k in 0..2) {
                val target = c[k] + ax[k] * nx * r[0] + ay[k] * ny * r[1] + az[k] * nz * r[2]
                pts.p[o + k] += (target - pts.p[o + k]) * w
            }
        }
    }

    /**
     * SEGMENT: reshape the cross-section round the polyline [axis]; [params] as in
     * [BodyCatalog.SEGMENT_IDENTITY]. [weight] confines it. A torso-like segment's "outside" is
     * whichever side of the midline a point is on; a limb's is away from the body ([side]).
     */
    private fun segment(pts: Points, axis: List<FloatArray>, params: FloatArray, weight: (Int) -> Float, f: Frame, torsoLike: Boolean, side: Float = 1f) {
        // Allocation-free: this runs over hundreds of thousands of points per modifier, on the phone.
        val segs = axis.size - 1
        val ax = FloatArray(segs); val ay = FloatArray(segs); val az = FloatArray(segs)
        val ex = FloatArray(segs); val ey = FloatArray(segs); val ez = FloatArray(segs)
        val len = FloatArray(segs); val start = FloatArray(segs)
        var total = 0f
        for (k in 0 until segs) {
            ax[k] = axis[k][0]; ay[k] = axis[k][1]; az[k] = axis[k][2]
            ex[k] = axis[k + 1][0] - ax[k]; ey[k] = axis[k + 1][1] - ay[k]; ez[k] = axis[k + 1][2] - az[k]
            len[k] = sqrt(ex[k] * ex[k] + ey[k] * ey[k] + ez[k] * ez[k]); start[k] = total; total += len[k]
        }
        total = max(1e-4f, total)
        val directional = params[7] + params[8] + params[9] + params[10]
        for (i in 0 until pts.count) {
            val w = weight(i)
            if (w <= 0f) continue
            val o = 3 * i
            val px = pts.p[o]; val py = pts.p[o + 1]; val pz = pts.p[o + 2]
            // Closest point on the chain, and how far along it.
            var best = Float.MAX_VALUE; var bk = 0; var bu = 0f
            for (k in 0 until segs) {
                val l2 = max(1e-12f, len[k] * len[k])
                val u = (((px - ax[k]) * ex[k] + (py - ay[k]) * ey[k] + (pz - az[k]) * ez[k]) / l2).coerceIn(0f, 1f)
                val qx = ax[k] + ex[k] * u - px; val qy = ay[k] + ey[k] * u - py; val qz = az[k] + ez[k] * u - pz
                val d = qx * qx + qy * qy + qz * qz
                if (d < best) { best = d; bk = k; bu = u }
            }
            val il = 1f / max(1e-6f, len[bk])
            val dx = ex[bk] * il; val dy = ey[bk] * il; val dz = ez[bk] * il
            val fx = ax[bk] + ex[bk] * bu; val fy = ay[bk] + ey[bk] * bu; val fz = az[bk] + ez[bk] * bu
            val along = (start[bk] + bu * len[bk]) / total
            val rx = px - fx; val ry = py - fy; val rz = pz - fz
            val axial = rx * dx + ry * dy + rz * dz
            val radX = rx - dx * axial; val radY = ry - dy * axial; val radZ = rz - dz * axial
            val rl = sqrt(radX * radX + radY * radY + radZ * radZ)
            if (rl < 1e-5f) continue
            // Forward: +z, square to the axis. Lateral: axis x forward, turned outwards.
            var fwX = -dx * dz; var fwY = -dy * dz; var fwZ = 1f - dz * dz
            val fl = sqrt(fwX * fwX + fwY * fwY + fwZ * fwZ).takeIf { it > 1e-6f } ?: 1f
            fwX /= fl; fwY /= fl; fwZ /= fl
            var ltX = dy * fwZ - dz * fwY; var ltY = dz * fwX - dx * fwZ; var ltZ = dx * fwY - dy * fwX
            val outSign = if (torsoLike) (if (px >= f.midX) 1f else -1f) else side
            if (ltX * outSign < 0f) { ltX = -ltX; ltY = -ltY; ltZ = -ltZ }
            val compF = radX * fwX + radY * fwY + radZ * fwZ
            val compL = radX * ltX + radY * ltY + radZ * ltZ
            val cf = compF / rl; val cl = compL / rl
            val dirMix = if (directional == 0f) 1f else
                2f * (params[7] * max(cf, 0f) + params[8] * max(-cf, 0f) + params[10] * max(cl, 0f) + params[9] * max(-cl, 0f)) / directional
            val common = params[2] * (along - 0.5f) * 2f +
                (params[3] * gauss(along, params[4], 0.18f) + params[5] * gauss(along, params[6], 0.18f)) * dirMix
            val gl = (params[0] + common) * compL   // extra lateral reach
            val gf = (params[1] + common) * compF   // extra forward reach
            pts.p[o] += (ltX * gl + fwX * gf) * w
            pts.p[o + 1] += (ltY * gl + fwY * gf) * w
            pts.p[o + 2] += (ltZ * gl + fwZ * gf) * w
        }
    }

    /** A SEGMENT on the torso's own centre line, in a band of half-height [half] round [cy]. */
    private fun torsoBand(pts: Points, f: Frame, cy: Float, half: Float, params: FloatArray, mask: (Int) -> Float, y0: Float = cy - half, y1: Float = cy + half) {
        val body = f.body
        val lo = cy - half * 1.6f; val hi = cy + half * 1.6f
        // A straight vertical axis through the band's middle: the measured centre wanders a little
        // row to row, and reshaping about a wandering axis would ripple the skin.
        val mid = body.sectionAt(cy)
        val axis = listOf(floatArrayOf(mid[1], lo, (mid[3] + mid[4]) / 2f), floatArrayOf(mid[1], hi, (mid[3] + mid[4]) / 2f))
        // Rescale "along" to the band itself: the bulge positions in params are 0..1 within y0..y1.
        val p2 = params.copyOf()
        val a0 = (y0 - lo) / (hi - lo); val a1 = (y1 - lo) / (hi - lo)
        p2[4] = a0 + (a1 - a0) * params[4]
        p2[6] = a0 + (a1 - a0) * params[6]
        p2[2] = params[2] * (a1 - a0)
        segment(pts, axis, p2, { i -> mask(i) * exp(-((pts.p[3 * i + 1] - cy) / half).pow(2) * 0.8f) }, f, torsoLike = true)
    }

    private fun scaleAbout(pts: Points, c: FloatArray, k: Float, weight: (Int) -> Float) {
        for (i in 0 until pts.count) {
            val w = weight(i); if (w <= 0f) continue
            for (j in 0..2) pts.p[3 * i + j] += (c[j] + (pts.p[3 * i + j] - c[j]) * k - pts.p[3 * i + j]) * w
        }
    }

    private fun translate(pts: Points, v: FloatArray, weight: (Int) -> Float) {
        for (i in 0 until pts.count) { val w = weight(i); if (w > 0f) for (j in 0..2) pts.p[3 * i + j] += v[j] * w }
    }

    private fun translateNear(pts: Points, c: FloatArray, r: FloatArray, v: FloatArray, mask: (Int) -> Float) {
        translate(pts, v) { i ->
            val o = 3 * i
            val d = sqrt(((pts.p[o] - c[0]) / r[0]).pow(2) + ((pts.p[o + 1] - c[1]) / r[1]).pow(2) + ((pts.p[o + 2] - c[2]) / r[2]).pow(2))
            if (d >= 1f) 0f else (1f - smooth(0.4f, 1f, d)) * mask(i)
        }
    }

    /** Along the normal by [amount], fading over [radius] from [c]. */
    private fun displaceNear(pts: Points, c: FloatArray, radius: Float, amount: Float, mask: (Int) -> Float) {
        for (i in 0 until pts.count) {
            val d = dist(pt(pts, i), c)
            if (d >= radius) continue
            val w = (1f - smooth(0f, radius, d)) * mask(i)
            for (j in 0..2) pts.p[3 * i + j] += pts.n[3 * i + j] * amount * w
        }
    }

    /** Along the normal by [amount], weighted. Landmarks (no normal) stay put. */
    private fun inflate(pts: Points, amount: Float, weight: (Int) -> Float) {
        for (i in 0 until pts.count) { val w = weight(i); if (w > 0f) for (j in 0..2) pts.p[3 * i + j] += pts.n[3 * i + j] * amount * w }
    }

    /** Everything beyond [origin] along [dir] is moved out by [k] times its distance, times [weight]. */
    private fun stretchFrom(pts: Points, origin: FloatArray, dir: FloatArray, k: Float, weight: (Int) -> Float) {
        for (i in 0 until pts.count) {
            val w = weight(i)
            if (w <= 0f) continue
            val along = dot(sub(pt(pts, i), origin), dir)
            if (along <= 0f) continue
            for (j in 0..2) pts.p[3 * i + j] += dir[j] * along * k * w
        }
    }

    /**
     * Each modifier keeps to its own body parts, so where two parts meet one side can move and the
     * other not. Across every seam the displacement is diffused, strongest on the seam and fading
     * out [SEAM_RINGS] edges away, so the skin there always moves together.
     */
    private fun blendSeams(p: FloatArray, base: ScanBody, f: Frame) {
        val n = f.weldCount
        val d = FloatArray(n * 3)
        val rep = IntArray(n) { -1 }
        for (v in 0 until base.vertexCount) {
            val w = f.weld[v]
            if (rep[w] < 0) { rep[w] = v; for (c in 0..2) d[3 * w + c] = p[3 * v + c] - base.positions[3 * v + c] }
        }
        val next = FloatArray(f.seam.size * 3)
        repeat(SEAM_RINGS * 4) {
            for ((k, v) in f.seam.withIndex()) {
                val a = f.adjStart[v]; val b = f.adjStart[v + 1]
                var sx = 0f; var sy = 0f; var sz = 0f
                for (j in a until b) { val u = 3 * f.adj[j]; sx += d[u]; sy += d[u + 1]; sz += d[u + 2] }
                val cnt = max(1, b - a)
                val w = 0.8f * f.seamWeight[k]
                next[3 * k] = d[3 * v] + (sx / cnt - d[3 * v]) * w
                next[3 * k + 1] = d[3 * v + 1] + (sy / cnt - d[3 * v + 1]) * w
                next[3 * k + 2] = d[3 * v + 2] + (sz / cnt - d[3 * v + 2]) * w
            }
            for ((k, v) in f.seam.withIndex()) { d[3 * v] = next[3 * k]; d[3 * v + 1] = next[3 * k + 1]; d[3 * v + 2] = next[3 * k + 2] }
        }
        for (v in 0 until base.vertexCount) {
            val w = f.weld[v]
            for (c in 0..2) p[3 * v + c] = base.positions[3 * v + c] + d[3 * w + c]
        }
    }

    // ── Rebuilding normals and the profile ───────────────────────────────────

    private fun normalsOf(p: FloatArray, tris: IntArray, f: Frame): FloatArray {
        val acc = FloatArray(f.weldCount * 3)
        var t = 0
        while (t < tris.size) {
            val a = tris[t]; val b = tris[t + 1]; val c = tris[t + 2]
            val ux = p[3 * b] - p[3 * a]; val uy = p[3 * b + 1] - p[3 * a + 1]; val uz = p[3 * b + 2] - p[3 * a + 2]
            val vx = p[3 * c] - p[3 * a]; val vy = p[3 * c + 1] - p[3 * a + 1]; val vz = p[3 * c + 2] - p[3 * a + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (v in intArrayOf(a, b, c)) { val w = f.weld[v] * 3; acc[w] += nx; acc[w + 1] += ny; acc[w + 2] += nz }
            t += 3
        }
        val out = FloatArray(p.size)
        val base = f.body.normals
        for (v in 0 until p.size / 3) {
            val w = f.weld[v] * 3
            var nx = acc[w]; var ny = acc[w + 1]; var nz = acc[w + 2]
            // Keep the scan's facing (its winding is not guaranteed consistent).
            if (nx * base[3 * v] + ny * base[3 * v + 1] + nz * base[3 * v + 2] < 0f) { nx = -nx; ny = -ny; nz = -nz }
            val l = sqrt(nx * nx + ny * ny + nz * nz)
            if (l > 1e-12f) { out[3 * v] = nx / l; out[3 * v + 1] = ny / l; out[3 * v + 2] = nz / l }
            else { out[3 * v] = base[3 * v]; out[3 * v + 1] = base[3 * v + 1]; out[3 * v + 2] = base[3 * v + 2] }
        }
        return out
    }

    /**
     * The cloth envelope (see [ScanBody.clothLift]) measured again wherever her shape changed: a fuller
     * butt deepens the cleft, a bigger bust the fold beneath it, and cloth must still span them. The
     * same outward-only smoothing the exporter uses, over the changed skin and a margin round it.
     */
    private fun relift(p: FloatArray, normals: FloatArray, base: ScanBody, f: Frame): FloatArray {
        val n = f.weldCount
        val pos = FloatArray(n * 3); val nrm = FloatArray(n * 3); val lift0 = FloatArray(n); val head = BooleanArray(n)
        val changed = BooleanArray(n)
        for (v in 0 until base.vertexCount) {
            val w = f.weld[v]
            for (c in 0..2) { pos[3 * w + c] = p[3 * v + c]; nrm[3 * w + c] = normals[3 * v + c] }
            lift0[w] = base.clothLift[v]
            head[w] = base.part(v) == ScanBody.HEAD
            // Changed SHAPE, not just moved: longer legs lift her whole body without changing a crease.
            val turn = normals[3 * v] * base.normals[3 * v] + normals[3 * v + 1] * base.normals[3 * v + 1] + normals[3 * v + 2] * base.normals[3 * v + 2]
            if (turn < 0.9995f) changed[w] = true
        }
        // The region: changed skin and 12 rings round it.
        val inRegion = changed.copyOf()
        var frontier = (0 until n).filter { changed[it] }
        repeat(12) {
            val next = ArrayList<Int>()
            for (v in frontier) for (j in f.adjStart[v] until f.adjStart[v + 1]) { val u = f.adj[j]; if (!inRegion[u]) { inRegion[u] = true; next += u } }
            frontier = next
        }
        val region = (0 until n).filter { inRegion[it] && !head[it] }.toIntArray()
        val env = FloatArray(n * 3) { pos[it] + nrm[it] * lift0[it / 3] }
        // The cap: as at export, except down the cleft of the buttocks, which a fuller butt can make
        // deeper than cloth may otherwise span -- and which is nowhere near the gap between the thighs.
        val pelvisY = f.lm("pelvis")[1]
        val cap = FloatArray(region.size) { k ->
            val v = region[k]
            val x = pos[3 * v]; val y = pos[3 * v + 1]; val z = pos[3 * v + 2]
            val section = base.sectionAt(min(y, pelvisY))
            val cleft = abs(x - f.midX) < 0.05f && y in (pelvisY - 0.22f)..(pelvisY + 0.06f) && z < (section[3] + section[4]) / 2f
            if (cleft) 0.03f else ScanBody.CLOTH_LIFT_STEP * 255f
        }
        val next = FloatArray(region.size * 3)
        repeat(36) {
            for ((k, v) in region.withIndex()) {
                var sx = 0f; var sy = 0f; var sz = 0f
                val a = f.adjStart[v]; val b = f.adjStart[v + 1]
                for (j in a until b) { val u = 3 * f.adj[j]; sx += env[u]; sy += env[u + 1]; sz += env[u + 2] }
                val cnt = max(1, b - a)
                var ex = env[3 * v]; var ey = env[3 * v + 1]; var ez = env[3 * v + 2]
                val mx = sx / cnt - ex; val my = sy / cnt - ey; val mz = sz / cnt - ez
                if (mx * nrm[3 * v] + my * nrm[3 * v + 1] + mz * nrm[3 * v + 2] > 0f) { ex += mx * 0.7f; ey += my * 0.7f; ez += mz * 0.7f }
                // Never below the skin, never more than the cap above it.
                val lift = ((ex - pos[3 * v]) * nrm[3 * v] + (ey - pos[3 * v + 1]) * nrm[3 * v + 1] + (ez - pos[3 * v + 2]) * nrm[3 * v + 2])
                if (lift > cap[k]) {
                    val over = lift - cap[k]
                    ex -= nrm[3 * v] * over; ey -= nrm[3 * v + 1] * over; ez -= nrm[3 * v + 2] * over
                }
                next[3 * k] = ex; next[3 * k + 1] = ey; next[3 * k + 2] = ez
            }
            for ((k, v) in region.withIndex()) { env[3 * v] = next[3 * k]; env[3 * v + 1] = next[3 * k + 1]; env[3 * v + 2] = next[3 * k + 2] }
        }
        val out = FloatArray(base.vertexCount)
        for (v in 0 until base.vertexCount) {
            val w = f.weld[v]
            out[v] = if (!inRegion[w] || head[w]) base.clothLift[v] else
                ((env[3 * w] - pos[3 * w]) * nrm[3 * w] + (env[3 * w + 1] - pos[3 * w + 1]) * nrm[3 * w + 1] + (env[3 * w + 2] - pos[3 * w + 2]) * nrm[3 * w + 2])
                    .coerceIn(0f, 0.03f)
        }
        return out
    }

    /** The torso/head cross-section at each height, measured as the exporter does. */
    private fun profileOf(p: FloatArray, base: ScanBody, crownY: Float): List<FloatArray> {
        val rows = base.profile.size
        val top = max(crownY, 0.5f)
        // Bucket the torso and head vertices by row, as primitive index lists.
        val rowOf = IntArray(base.vertexCount) { -1 }
        val counts = IntArray(rows)
        for (v in 0 until base.vertexCount) {
            val part = base.part(v)
            if (part != ScanBody.TORSO && part != ScanBody.HEAD) continue
            val y = p[3 * v + 1]
            val k = Math.round(y / top * (rows - 1))
            if (k in 0 until rows && abs(y - top * k / (rows - 1)) < top / rows) { rowOf[v] = k; counts[k]++ }
        }
        val start = IntArray(rows + 1)
        for (k in 0 until rows) start[k + 1] = start[k] + counts[k]
        val members = IntArray(start[rows])
        val fill = start.copyOf(rows)
        for (v in 0 until base.vertexCount) if (rowOf[v] >= 0) members[fill[rowOf[v]]++] = v
        return List(rows) { k ->
            val y = top * k / (rows - 1)
            val m = counts[k]
            if (m < 6) return@List floatArrayOf(y, 0f, 0f, 0f, 0f)
            val xs = FloatArray(m) { p[3 * members[start[k] + it]] }.also { it.sort() }
            // The contiguous run round the middle: an arm beside the torso is a separate run.
            var lo = m / 2; var hi = lo
            while (lo > 0 && xs[lo] - xs[lo - 1] < 0.012f) lo--
            while (hi < m - 1 && xs[hi + 1] - xs[hi] < 0.012f) hi++
            val xLo = xs[lo]; val xHi = xs[hi]
            val cx = (xLo + xHi) / 2f
            var kept = 0
            val dev = FloatArray(m); val zs = FloatArray(m)
            for (j in 0 until m) {
                val v = members[start[k] + j]
                val x = p[3 * v]
                if (x < xLo || x > xHi) continue
                dev[kept] = abs(x - cx); zs[kept] = p[3 * v + 2]; kept++
            }
            val d = dev.copyOf(kept).also { it.sort() }
            val z = zs.copyOf(kept).also { it.sort() }
            floatArrayOf(y, cx, d[(kept * 0.98f).toInt().coerceAtMost(kept - 1)], z[(kept * 0.97f).toInt().coerceAtMost(kept - 1)], z[(kept * 0.03f).toInt()])
        }
    }

    // ── Skin and eyes, for the shader ─────────────────────────────────────────

    /** The skin colour [shape] asks for, as sRGB, or null for the scan's own. */
    fun skinColour(base: FloatArray, shape: BodyShape): FloatArray? {
        val colour = shape.choice("skin.colour"); val tone = shape.choice("skin.tone")
        val depth = shape.slider("skin.depth"); val warmth = shape.slider("skin.warmth")
        if (colour == 0 && tone == 0 && depth == 0f && warmth == 0f) return null
        val c = if (colour > 0) BodyCatalog.SKIN_COLOURS[colour - 1].second.let { floatArrayOf(it.r, it.g, it.b) } else base.copyOf()
        if (tone > 0) BodyCatalog.SKIN_TONES[tone - 1].second.let { c[0] *= it.r; c[1] *= it.g; c[2] *= it.b }
        val d = 1f - 0.4f * depth
        c[0] *= d * (1f + 0.06f * warmth); c[1] *= d; c[2] *= d * (1f - 0.1f * warmth)
        return FloatArray(3) { c[it].coerceIn(0.02f, 1f) }
    }

    /** Per-channel gain (linear light) taking the scan's skin to [shape]'s; 1,1,1 if unchanged. */
    fun skinGain(base: FloatArray, shape: BodyShape): FloatArray {
        val target = skinColour(base, shape) ?: return floatArrayOf(1f, 1f, 1f)
        return FloatArray(3) { (target[it].pow(2.2f) / max(1e-3f, base[it].pow(2.2f))).coerceIn(0.03f, 4f) }
    }

    /** The eye opening's width scale, height scale and roll (radians), for the blink and makeup. */
    fun eyeOpening(shape: BodyShape): FloatArray {
        val p = shape.choice("head.eyeShape").takeIf { it > 0 }?.let { BodyCatalog.EYES.params[it] } ?: BodyCatalog.FEATURE_IDENTITY
        val size = 1f + 0.18f * shape.slider("head.eyeSize")
        return floatArrayOf(p[0] * size, p[1] * size, Math.toRadians(p[6].toDouble()).toFloat())
    }

    // ── Small vector helpers ──────────────────────────────────────────────────

    private fun pt(pts: Points, i: Int) = floatArrayOf(pts.p[3 * i], pts.p[3 * i + 1], pts.p[3 * i + 2])
    private fun addInto(a: FloatArray, b: FloatArray) {
        for (k in a.indices) if (k == 4 || k == 6) { if (b[k] != 0.5f) a[k] = b[k] } else a[k] += b[k]
    }
    private fun smooth(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
    private fun band(x: Float, a: Float, b: Float, soft: Float) = smooth(a - soft, a + soft, x) * (1f - smooth(b - soft, b + soft, x))
    private fun gauss(x: Float, c: Float, s: Float) = exp(-((x - c) / s).pow(2))
    private fun sub(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun add(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])
    private fun scale(a: FloatArray, k: Float) = floatArrayOf(a[0] * k, a[1] * k, a[2] * k)
    private fun neg(a: FloatArray) = floatArrayOf(-a[0], -a[1], -a[2])
    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun dist(a: FloatArray, b: FloatArray) = sqrt(dot(sub(a, b), sub(a, b)))
    private fun norm(a: FloatArray): FloatArray { val l = sqrt(dot(a, a)); return if (l < 1e-9f) a.copyOf() else scale(a, 1f / l) }
    private fun closestOn(p: FloatArray, a: FloatArray, b: FloatArray): Pair<FloatArray, Float> {
        val ab = sub(b, a)
        val u = (dot(sub(p, a), ab) / max(1e-9f, dot(ab, ab))).coerceIn(0f, 1f)
        return add(a, scale(ab, u)) to u
    }

}
