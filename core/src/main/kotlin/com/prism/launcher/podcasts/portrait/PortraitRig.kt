package com.prism.launcher.podcasts.portrait

import com.prism.launcher.podcasts.portrait.FaceMesh as M
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * How the face is at one moment. Every value is 0..1 unless noted.
 *
 * The mouth is described the way phoneticians and animators both describe it: how far the jaw is
 * open, and what the lips do on top of that -- rounded and pushed forward ("oo", "w"), spread ("ee"),
 * pressed together ("m", "b", "p"), the upper lip raised, the lower lip dropped, or tucked up under the
 * top teeth ("f", "v") -- plus where the tongue is: tip up behind the teeth ("t", "d", "n", "l"),
 * between them ("th"), or humped at the back ("k", "g").
 */
data class Expression(
    val jaw: Float = 0f, val round: Float = 0f, val stretch: Float = 0f, val press: Float = 0f,
    val upperRaise: Float = 0f, val lowerDrop: Float = 0f, val tuck: Float = 0f,
    val tongueUp: Float = 0f, val tongueOut: Float = 0f, val tongueBack: Float = 0f,
    val blinkA: Float = 0f, val blinkB: Float = 0f,
    /** Where the eyes look, in iris radii from straight ahead (-1..1). */
    val gazeX: Float = 0f, val gazeY: Float = 0f,
    /** Brow raise, -1 (frown) .. 1. */
    val brow: Float = 0f,
    /** Head turn, nod and tilt in degrees. */
    val yaw: Float = 0f, val pitch: Float = 0f, val roll: Float = 0f,
    val breath: Float = 0f, val smile: Float = 0f, val nostril: Float = 0f,
)

/** One textured triangle mesh: [texture] 0 is the portrait, 1 the feature sheet. */
class DrawMesh(val texture: Int, val positions: FloatArray, val texCoords: FloatArray, val indices: IntArray, val alpha: Float = 1f)

/**
 * A portrait made movable: its landmarks, the mesh laid over them (with the mouth and eyes cut out,
 * so what is behind them can be drawn), and how every point moves for an [Expression].
 *
 * ## The motion, feature by feature
 *
 *  - **The jaw rotates** about the jaw joint in front of the ear, in 3-D (the landmarks carry depth),
 *    so the chin travels furthest -- down and slightly back -- the jaw angle barely moves, and the
 *    cheeks and the skin under the chin stretch between. The lower lip, lower teeth and tongue ride
 *    on it; the upper lip and upper teeth stay with the skull.
 *  - **The lips** are moved by their own landmarks: the corners drawn in and the lips pushed outward to
 *    round, drawn out to spread, the inner edges meeting and thinning to press, the lower lip lifted
 *    and curled under the top teeth for "f". The skin around follows, less the further it is.
 *  - **A blink** brings the upper lid down over the eyeball -- the eyeball itself does not move, the
 *    lid's skin slides over it -- and lifts the lower lid a little, with the lash line along the
 *    closing edge. The skin under the brow follows the lid part of the way.
 *  - **The eyes** look around: the iris moves within the opening and disappears under the lids.
 *  - **The head** turns, nods and tilts a degree or two as a whole, hair and neck with it, the
 *    background still; **breathing** lifts the chest and shoulders.
 */
class PortraitRig(
    val width: Int, val height: Int,
    private val lm: M.Landmarks,
    /** True when the portrait's mouth is open at rest (a smile with teeth): its real teeth are used. */
    val realTeeth: Boolean,
) {
    private val n = lm.count
    private val rest: FloatArray            // x, y, z per point: landmarks then grid
    private val count: Int
    private val faceTris: IntArray
    private val eyeTris: IntArray
    private val mouthW: Float
    private val mouthCx: Float
    private val mouthCy: Float
    private val faceCx: Float
    private val faceCy: Float
    private val faceH: Float
    private val chinY: Float
    private val jawWeight: FloatArray
    private val headWeight: FloatArray
    private val pivotY: Float
    private val pivotZ: Float
    private val eyeA: FloatArray
    private val eyeB: FloatArray
    private val restInner: FloatArray

    init {
        // Grid points cover everything outside the face, so hair, neck and shoulders can move too.
        val grid = ArrayList<Float>()
        val oval = poly(M.FACE_OVAL)
        val cx = (0 until 468).map { lm.x(it) }.average().toFloat()
        val cy = (0 until 468).map { lm.y(it) }.average().toFloat()
        faceCx = cx; faceCy = cy
        val cells = 14
        for (gy in 0..cells) for (gx in 0..cells) {
            val x = gx * width / cells.toFloat(); val y = gy * height / cells.toFloat()
            // Not inside the face (scaled up a little): the landmarks already cover it.
            val sx = cx + (x - cx) / 1.12f; val sy = cy + (y - cy) / 1.12f
            if (inside(oval, sx, sy)) continue
            grid += x; grid += y; grid += 0f
        }
        count = n + grid.size / 3
        rest = FloatArray(count * 3)
        System.arraycopy(lm.points, 0, rest, 0, n * 3)
        for (i in grid.indices) rest[n * 3 + i] = grid[i]

        mouthCx = (lm.x(61) + lm.x(291)) / 2
        mouthCy = (lm.y(13) + lm.y(14)) / 2
        mouthW = dist(lm.x(61), lm.y(61), lm.x(291), lm.y(291))
        chinY = lm.y(M.CHIN)
        faceH = chinY - lm.y(10)
        pivotY = (lm.y(234) + lm.y(454)) / 2 + faceH * 0.05f
        pivotZ = (lm.z(234) + lm.z(454)) / 2 + faceH * 0.1f
        eyeA = ring(M.EYE_A_UPPER, M.EYE_A_LOWER)
        eyeB = ring(M.EYE_B_UPPER, M.EYE_B_LOWER)
        restInner = ring(M.LIPS_INNER_UPPER, M.LIPS_INNER_LOWER)

        // How much of the jaw's rotation each point takes.
        jawWeight = FloatArray(count) { i ->
            val x = rest[i * 3]; val y = rest[i * 3 + 1]
            val dx = abs(x - mouthCx) / (mouthW * 0.5f)
            val near = 1f - smooth((dx - 1.1f) / 0.9f)
            val lip = smooth((y - innerUpperY(x)) / (mouthW * 0.04f) + 0.5f)
            val cheek = smooth((y - (mouthCy - mouthW * 0.55f)) / (mouthW * 0.55f))
            val base = lip * near + cheek * (1 - near)
            // Below the jaw line the neck takes a little; outside the face, nothing.
            val faceSpan = dist(lm.x(234), lm.y(234), lm.x(454), lm.y(454)) / 2
            val lateral = 1f - smooth((abs(x - cx) - faceSpan * 0.95f) / (faceSpan * 0.35f))
            val below = if (y > chinY) 1f - smooth((y - chinY) / (faceH * 0.35f)) * 0.8f else 1f
            (base * lateral * below).coerceIn(0f, 1f).let { if (i < n && i in LOWER_SET) 1f else if (i < n && i in UPPER_SET) 0f else it }
        }
        // Triangulate with the mouth held open, so no triangle spans the lips' parting; then the
        // triangles inside the parting are the mouth's hole, and those inside the eyes, the eyeballs.
        val layout = FloatArray(count * 2) { i -> rest[(i / 2) * 3 + i % 2] }
        val gap = mouthW * 0.3f
        // The whole lower face moves together, as the jaw would carry it, so no triangle folds over.
        for (i in 0 until count) layout[i * 2 + 1] += gap * jawWeight[i]
        val tris = Delaunay.triangulate(layout)
        val openInner = FloatArray(restInner.size).also { o ->
            val idx = M.LIPS_INNER_UPPER.toList() + M.LIPS_INNER_LOWER.reversed().drop(1).dropLast(1)
            idx.forEachIndexed { k, i -> o[k * 2] = layout[i * 2]; o[k * 2 + 1] = layout[i * 2 + 1] }
        }
        val face = ArrayList<Int>(); val eyes = ArrayList<Int>()
        for (t in tris.indices step 3) {
            val a = tris[t]; val b = tris[t + 1]; val c = tris[t + 2]
            val tx = (layout[a * 2] + layout[b * 2] + layout[c * 2]) / 3
            val ty = (layout[a * 2 + 1] + layout[b * 2 + 1] + layout[c * 2 + 1]) / 3
            when {
                inside(openInner, tx, ty) -> {}
                inside(eyeA, tx, ty) || inside(eyeB, tx, ty) -> { eyes += a; eyes += b; eyes += c }
                else -> { face += a; face += b; face += c }
            }
        }
        faceTris = face.toIntArray(); eyeTris = eyes.toIntArray()

        // How much of a head turn each point takes: the head and hair fully, the neck partly.
        val faceSpan = dist(lm.x(234), lm.y(234), lm.x(454), lm.y(454)) / 2
        headWeight = FloatArray(count) { i ->
            if (i < n) 1f else {
                val x = rest[i * 3]; val y = rest[i * 3 + 1]
                val r = dist(x, y, cx, cy - faceH * 0.1f) / (faceSpan * 1.9f)
                val head = 1f - smooth((r - 0.9f) / 0.7f)
                if (y > chinY + faceH * 0.15f) head * 0.3f else head
            }
        }
    }

    private fun poly(idx: IntArray) = FloatArray(idx.size * 2) { k -> if (k % 2 == 0) lm.x(idx[k / 2]) else lm.y(idx[k / 2]) }
    private fun ring(upper: IntArray, lower: IntArray): FloatArray {
        val idx = upper.toList() + lower.reversed().drop(1).dropLast(1)
        return FloatArray(idx.size * 2) { k -> if (k % 2 == 0) lm.x(idx[k / 2]) else lm.y(idx[k / 2]) }
    }

    /** The upper inner lip's height at [x] at rest (linear between its landmarks). */
    private fun innerUpperY(x: Float): Float {
        val idx = M.LIPS_INNER_UPPER
        if (x <= lm.x(idx.first())) return lm.y(idx.first())
        for (k in 0 until idx.size - 1) {
            val a = idx[k]; val b = idx[k + 1]
            if (x <= lm.x(b)) { val t = (x - lm.x(a)) / (lm.x(b) - lm.x(a) + 1e-6f); return lm.y(a) + (lm.y(b) - lm.y(a)) * t }
        }
        return lm.y(idx.last())
    }

    // ── One frame ───────────────────────────────────────────────────────

    /** Every point's position for [e], x/y pairs in image pixels, and the jaw transform used. */
    fun pose(e: Expression): FloatArray {
        val p = rest.copyOf()
        val w = mouthW
        // Lips, relative to the rest of the face (before the jaw carries the lower ones).
        val disp = FloatArray(count * 2)
        fun move(i: Int, dx: Float, dy: Float) { disp[i * 2] += dx; disp[i * 2 + 1] += dy }
        val upperLip = M.LIPS_OUTER_UPPER + M.LIPS_INNER_UPPER
        val lowerLip = M.LIPS_OUTER_LOWER + M.LIPS_INNER_LOWER
        for (i in (upperLip + lowerLip).toSet()) {
            val x = lm.x(i); val y = lm.y(i)
            val side = (x - mouthCx) / (w / 2)                // -1 left corner .. 1 right corner
            val centre = 1f - side * side * 0.7f
            val corner = abs(side).coerceIn(0f, 1f)
            val isUpper = i in UPPER_SET
            val isInner = i in INNER_SET
            // Round: corners in, lips pushed out from the mouth's centre.
            var dx = -(x - mouthCx) * 0.38f * e.round * corner
            var dy = (y - mouthCy) * 0.25f * e.round * (1 - corner)
            // Spread: corners out and slightly up, lips thinned.
            dx += (x - mouthCx) * 0.14f * e.stretch * corner
            dy -= w * 0.02f * e.stretch * corner
            dy += (mouthCy - y) * 0.15f * e.stretch * (1 - corner)
            dx += (x - mouthCx) * 0.05f * e.smile * corner
            dy -= w * 0.035f * e.smile * corner
            if (isUpper) {
                dy -= w * (0.07f * e.upperRaise + 0.05f * e.tuck) * centre
                if (isInner) dy += w * 0.03f * e.press * centre
                else dy += w * 0.015f * e.press * centre
            } else {
                dy += w * 0.06f * e.lowerDrop * centre
                if (isInner) dy -= w * 0.03f * e.press * centre else dy -= w * 0.02f * e.press * centre
                // "F": the lower lip rises to the upper teeth and curls in under them.
                dy -= w * (if (isInner) 0.16f else 0.09f) * e.tuck * centre
            }
            move(i, dx, dy)
        }
        // Cheeks rise with a spread or a smile.
        for (i in M.CHEEKS) move(i, 0f, -w * 0.03f * (e.stretch * 0.6f + e.smile))
        // Nostrils widen a touch on a breath in.
        for (i in M.NOSTRILS) move(i, (lm.x(i) - lm.x(M.NOSE_TIP)) * 0.06f * e.nostril, 0f)
        // Brows.
        for (i in M.BROW_A + M.BROW_B) move(i, 0f, -w * 0.07f * e.brow)
        // Lids: the upper lid comes down to just above the lower one, which rises a little.
        blink(disp, M.EYE_A_UPPER, M.EYE_A_LOWER, e.blinkA, e.smile)
        blink(disp, M.EYE_B_UPPER, M.EYE_B_LOWER, e.blinkB, e.smile)
        spread(disp)
        for (i in 0 until count) { p[i * 3] += disp[i * 2]; p[i * 3 + 1] += disp[i * 2 + 1] }

        // The jaw: rotation about the joint, in the face's own depth.
        val angle = (e.jaw * 13f + e.lowerDrop * 2f) * (PI / 180).toFloat()
        val c = cos(angle); val s = sin(angle)
        for (i in 0 until count) {
            val wj = jawWeight[i]
            if (wj <= 0f) continue
            val dy = p[i * 3 + 1] - pivotY
            val f = -(p[i * 3 + 2] - pivotZ)
            val ny = pivotY + dy * c + f * s
            val nf = f * c - dy * s
            p[i * 3 + 1] += (ny - p[i * 3 + 1]) * wj
            p[i * 3 + 2] += (-nf + pivotZ - p[i * 3 + 2]) * wj
        }

        // Breathing: chest and shoulders lift, the head a little with them.
        if (e.breath > 0f) for (i in 0 until count) {
            val y = rest[i * 3 + 1]
            val below = ((y - chinY) / (height - chinY + 1f)).coerceIn(0f, 1f)
            p[i * 3 + 1] -= e.breath * height * 0.008f * (if (y > chinY) 0.5f + 0.5f * below else 0.3f)
        }

        // The head turns as one, the background not at all.
        headTurn(p, e)
        return FloatArray(count * 2) { k -> p[(k / 2) * 3 + k % 2] }
    }

    private fun blink(disp: FloatArray, upper: IntArray, lower: IntArray, b: Float, smile: Float) {
        if (b <= 0f && smile <= 0f) return
        val eyeH = (1 until upper.size - 1).maxOf { k -> lm.y(lower[k]) - lm.y(upper[k]) }.coerceAtLeast(1f)
        for (k in 1 until upper.size - 1) {
            val u = upper[k]; val l = lower[k]
            val gapAt = lm.y(l) - lm.y(u)
            // The upper lid itself is the curtain drawn in [eyelids]; the skin above it gives a little
            // as the lid's fold unrolls, and the lower lid rises to meet it.
            disp[u * 2 + 1] += b * gapAt * 0.08f
            disp[l * 2 + 1] -= (b * 0.1f + smile * 0.08f) * eyeH
        }
        // The fold above follows the lid part of the way (handled by [spread]).
    }

    /** Spreads each moved landmark's displacement to the points around it, less with distance. */
    private fun spread(disp: FloatArray) {
        val moved = (0 until n).filter { disp[it * 2] != 0f || disp[it * 2 + 1] != 0f }
        if (moved.isEmpty()) return
        val radius = mouthW * 0.22f
        val inv = 1f / (2 * radius * radius)
        val fixed = moved.toHashSet()
        val add = FloatArray(count * 2)
        for (i in 0 until count) {
            if (i in fixed) continue
            val x = rest[i * 3]; val y = rest[i * 3 + 1]
            var wx = 0f; var wy = 0f; var wsum = 0f
            for (j in moved) {
                val d2 = (x - lm.x(j)) * (x - lm.x(j)) + (y - lm.y(j)) * (y - lm.y(j))
                if (d2 > radius * radius * 9) continue
                val wgt = exp(-d2 * inv)
                wx += disp[j * 2] * wgt; wy += disp[j * 2 + 1] * wgt; wsum += wgt
            }
            if (wsum > 1e-4f) {
                val falloff = min(1f, wsum) * 0.85f
                add[i * 2] = wx / wsum * falloff; add[i * 2 + 1] = wy / wsum * falloff
            }
        }
        for (k in add.indices) disp[k] += add[k]
    }

    private fun headTurn(p: FloatArray, e: Expression) {
        if (e.yaw == 0f && e.pitch == 0f && e.roll == 0f) return
        val r = (PI / 180).toFloat()
        val ya = e.yaw * r; val pa = e.pitch * r; val ra = e.roll * r
        val px = faceCx; val py = chinY + faceH * 0.25f; val pz = 0f
        for (i in 0 until count) {
            val wgt = headWeight[i]
            if (wgt <= 0f) continue
            var x = p[i * 3] - px; var y = p[i * 3 + 1] - py; var z = p[i * 3 + 2] - pz
            // Yaw about the vertical, pitch about the horizontal, roll in the picture's plane.
            val x1 = x * cos(ya * wgt) + z * sin(ya * wgt); val z1 = -x * sin(ya * wgt) + z * cos(ya * wgt)
            x = x1; z = z1
            val y1 = y * cos(pa * wgt) - z * sin(pa * wgt); val z2 = y * sin(pa * wgt) + z * cos(pa * wgt)
            y = y1; z = z2
            val x2 = x * cos(ra * wgt) - y * sin(ra * wgt); val y2 = x * sin(ra * wgt) + y * cos(ra * wgt)
            p[i * 3] = x2 + px; p[i * 3 + 1] = y2 + py; p[i * 3 + 2] = z + pz
        }
    }

    // ── Drawing ─────────────────────────────────────────────────────────

    private val restXY = FloatArray(count * 2) { k -> rest[(k / 2) * 3 + k % 2] }

    /**
     * Everything to draw for [e], back to front: the eyeballs (with the irises where the eyes look),
     * the inside of the mouth, the face over both, then the lash line along a closing lid.
     */
    fun frame(e: Expression, sheet: FeatureSheet): List<DrawMesh> {
        val pos = pose(e)
        val out = ArrayList<DrawMesh>()
        // The eyeballs stay where they are (with the head): only the lids move over them.
        val still = pose(e.copy(blinkA = 0f, blinkB = 0f, jaw = 0f, round = 0f, stretch = 0f, press = 0f, upperRaise = 0f,
            lowerDrop = 0f, tuck = 0f, brow = 0f, smile = 0f, nostril = 0f))
        out += DrawMesh(0, still, restXY, eyeTris)
        irises(e, still, sheet)?.let { out.addAll(it) }
        out.addAll(MouthInterior.meshes(this, e, pos, still, sheet))
        out += DrawMesh(0, pos, restXY, faceTris)
        eyelids(e, pos, sheet)?.let { out.addAll(it) }
        return out
    }

    /** The sclera painted over each iris's resting place, and the iris drawn where it now looks. */
    private fun irises(e: Expression, still: FloatArray, sheet: FeatureSheet): List<DrawMesh>? {
        if (abs(e.gazeX) < 0.02f && abs(e.gazeY) < 0.02f) return null
        if (n < 478) return null
        val out = ArrayList<DrawMesh>()
        for (centre in listOf(M.IRIS_A, M.IRIS_B)) {
            val cx = still[centre * 2]; val cy = still[centre * 2 + 1]
            val r = (1..4).map { dist(lm.x(centre + it), lm.y(centre + it), lm.x(centre), lm.y(centre)) }.average().toFloat() * 1.08f
            val ox = e.gazeX * r * 0.45f; val oy = e.gazeY * r * 0.35f
            out += disk(1, cx, cy, r * 1.05f, sheet.sclera)
            out += disk(0, cx + ox, cy + oy, r, floatArrayOf(lm.x(centre) - r, lm.y(centre) - r, lm.x(centre) + r, lm.y(centre) + r))
        }
        return out
    }

    private fun disk(texture: Int, cx: Float, cy: Float, r: Float, rect: FloatArray, segments: Int = 20): DrawMesh {
        val pos = FloatArray((segments + 1) * 2); val tex = FloatArray((segments + 1) * 2)
        pos[0] = cx; pos[1] = cy; tex[0] = (rect[0] + rect[2]) / 2; tex[1] = (rect[1] + rect[3]) / 2
        for (k in 0 until segments) {
            val a = 2 * PI * k / segments
            pos[(k + 1) * 2] = cx + (r * cos(a)).toFloat(); pos[(k + 1) * 2 + 1] = cy + (r * sin(a)).toFloat()
            tex[(k + 1) * 2] = tex[0] + ((rect[2] - rect[0]) / 2 * cos(a)).toFloat(); tex[(k + 1) * 2 + 1] = tex[1] + ((rect[3] - rect[1]) / 2 * sin(a)).toFloat()
        }
        val idx = IntArray(segments * 3) { k -> when (k % 3) { 0 -> 0; 1 -> k / 3 + 1; else -> (k / 3 + 1) % segments + 1 } }
        return DrawMesh(texture, pos, tex, idx)
    }

    /**
     * A blink: each upper lid comes down over the eyeball as a curtain of that eye's own lid skin,
     * from just above the lash line to wherever the lid's edge is now -- the middle furthest, along
     * the eyeball's curve -- with the lash line riding its edge. The eyeball under it does not move.
     */
    private fun eyelids(e: Expression, pos: FloatArray, sheet: FeatureSheet): List<DrawMesh>? {
        val out = ArrayList<DrawMesh>()
        for ((eye, b) in listOf(Triple(M.EYE_A_UPPER, M.EYE_A_LOWER, sheet.lidA) to e.blinkA, Triple(M.EYE_B_UPPER, M.EYE_B_LOWER, sheet.lidB) to e.blinkB)) {
            if (b < 0.03f) continue
            val (upper, lower, cell) = eye
            val m = upper.size
            val eyeW = dist(lm.x(upper.first()), lm.y(upper.first()), lm.x(upper.last()), lm.y(upper.last()))
            val eyeH = (1 until m - 1).maxOf { k -> lm.y(lower[k]) - lm.y(upper[k]) }.coerceAtLeast(2f)
            val positions = FloatArray(m * 4); val tex = FloatArray(m * 4)
            val edge = ArrayList<Pair<Float, Float>>()
            for (k in 0 until m) {
                val ux = pos[upper[k] * 2]; val uy = pos[upper[k] * 2 + 1]
                val lx = pos[lower[k] * 2]; val ly = pos[lower[k] * 2 + 1]
                // Closed, the edge rests just above the lower lid; part-way, along the eyeball's curve.
                val edgeY = uy + (ly - uy - eyeH * 0.04f).coerceAtLeast(0f) * b
                val edgeX = ux + (lx - ux) * b * 0.5f
                positions[k * 4] = ux; positions[k * 4 + 1] = uy - eyeH * 0.3f
                positions[k * 4 + 2] = edgeX; positions[k * 4 + 3] = edgeY
                val u = cell[0] + (cell[2] - cell[0]) * k / (m - 1f)
                tex[k * 4] = u; tex[k * 4 + 1] = cell[1]; tex[k * 4 + 2] = u; tex[k * 4 + 3] = cell[3]
                edge += edgeX to edgeY
            }
            val idx = ArrayList<Int>()
            for (k in 0 until m - 1) { val a = k * 2; idx += listOf(a, a + 1, a + 2, a + 1, a + 3, a + 2) }
            val fade = smooth(b / 0.18f)
            out += DrawMesh(1, positions, tex, idx.toIntArray(), fade)
            out += strip(edge, eyeW * 0.07f, sheet.lash, fade)
        }
        return out.takeIf { it.isNotEmpty() }
    }
    /** A band of [thickness] along a polyline, textured by [rect]. */
    internal fun strip(line: List<Pair<Float, Float>>, thickness: Float, rect: FloatArray, alpha: Float): DrawMesh {
        val m = line.size
        val pos = FloatArray(m * 4); val tex = FloatArray(m * 4)
        for (k in 0 until m) {
            val (x, y) = line[k]
            val (ax, ay) = line[max(0, k - 1)]; val (bx, by) = line[min(m - 1, k + 1)]
            var nx = -(by - ay); var ny = bx - ax
            val len = kotlin.math.sqrt(nx * nx + ny * ny).coerceAtLeast(1e-4f)
            nx /= len; ny /= len
            if (ny < 0) { nx = -nx; ny = -ny }
            val taper = (1f - abs(k / (m - 1f) * 2 - 1).let { it * it }) * 0.8f + 0.2f
            pos[k * 4] = x - nx * thickness * 0.5f * taper; pos[k * 4 + 1] = y - ny * thickness * 0.5f * taper
            pos[k * 4 + 2] = x + nx * thickness * 0.5f * taper; pos[k * 4 + 3] = y + ny * thickness * 0.5f * taper
            val u = rect[0] + (rect[2] - rect[0]) * k / (m - 1f)
            tex[k * 4] = u; tex[k * 4 + 1] = rect[1]; tex[k * 4 + 2] = u; tex[k * 4 + 3] = rect[3]
        }
        val idx = ArrayList<Int>()
        for (k in 0 until m - 1) { val a = k * 2; idx += listOf(a, a + 1, a + 2, a + 1, a + 3, a + 2) }
        return DrawMesh(1, pos, tex, idx.toIntArray(), alpha)
    }

    // ── What the mouth interior needs to know ──────────────────────────

    internal fun landmarks() = lm
    internal val width0 get() = mouthW
    internal fun restInnerRing() = restInner
    internal fun innerRing(pos: FloatArray, upper: IntArray = M.LIPS_INNER_UPPER, lower: IntArray = M.LIPS_INNER_LOWER): FloatArray {
        val idx = upper.toList() + lower.reversed().drop(1).dropLast(1)
        return FloatArray(idx.size * 2) { k -> pos[idx[k / 2] * 2 + k % 2] }
    }
    /** The jaw's movement at the chin, in pixels, from rest to [pos]. */
    internal fun jawShift(pos: FloatArray, still: FloatArray): Pair<Float, Float> =
        (pos[M.CHIN * 2] - still[M.CHIN * 2]) to (pos[M.CHIN * 2 + 1] - still[M.CHIN * 2 + 1])

    companion object {
        private val UPPER_SET = (M.LIPS_OUTER_UPPER + M.LIPS_INNER_UPPER).toSet() - setOf(61, 291, 78, 308)
        private val LOWER_SET = (M.LIPS_OUTER_LOWER + M.LIPS_INNER_LOWER).toSet() - setOf(61, 291, 78, 308)
        private val INNER_SET = (M.LIPS_INNER_UPPER + M.LIPS_INNER_LOWER).toSet()

        /** True when the inner lips are apart at rest (a smile showing teeth). */
        fun mouthOpenAtRest(lm: M.Landmarks): Boolean {
            val gap = lm.y(14) - lm.y(13)
            val w = dist(lm.x(61), lm.y(61), lm.x(291), lm.y(291))
            return gap > w * 0.06f
        }
    }
}
