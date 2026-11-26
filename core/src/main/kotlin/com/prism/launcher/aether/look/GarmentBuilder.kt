package com.prism.launcher.aether.look

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Builds garments as real geometry fitted to the scan.
 *
 * ## TWO KINDS OF CLOTH
 *
 *  1. **Fitted cloth** -- bodices, sleeves, trouser legs, briefs -- is the scan's own surface, cut out
 *     by rule and lifted off the skin along the normal by the garment's fit. It therefore follows
 *     every curve of her body exactly, which is what a fitted garment does.
 *  2. **Hanging cloth** -- skirts and the lower half of a dress or coat -- is lofted: rings from the
 *     hips down to the hem, each one wide enough to clear both legs, flaring by the garment's flare.
 *     A skirt does not follow the legs; it hangs from the hips over them.
 *
 * The cutting rules use the scan's body-part labels and limb coordinates (see [ScanBody]): a sleeve
 * is "arm vertices up to this far along the arm", a neckline is a curve on the torso measured from
 * the neck, a trouser leg is "leg vertices down to this far towards the ankle". Hair is never cloth.
 *
 * Output is a plain interleaved buffer -- position, normal, pattern coordinate -- in the scan's rest
 * space, so the renderer's idle animation moves cloth and body together.
 */
object GarmentBuilder {

    /**
     * [FLOATS] per vertex: position(3), normal(3), pattern(2), edge(1: 0 on the garment's edge, 1 well
     * inside), arm(1: see [armCoordinate]) -- so a sleeve swings with the arm under it.
     */
    class Mesh(val vertices: FloatArray, val indices: IntArray) {
        val vertexCount: Int get() = vertices.size / FLOATS
    }

    const val FLOATS = 10

    /**
     * Which arm a scan vertex is on and how far down it: +(1 + t) on her left arm, -(1 + t) on her
     * right, 0 elsewhere. The renderer's idle swings arms about their shoulders by this.
     */
    fun armCoordinate(body: ScanBody, v: Int): Float = when (body.part(v)) {
        ScanBody.ARM_L -> 1f + body.limbT[v]
        ScanBody.ARM_R -> -(1f + body.limbT[v])
        else -> 0f
    }

    /** The least clearance between cloth and skin, and between one garment and the one beneath it. */
    const val BODY_GAP = 0.001f
    const val LAYER_GAP = 0.0012f

    /** Over this many metres from its edge, cloth thins and settles onto the body. */
    private const val EDGE_BAND = 0.015f

    private class Frame(body: ScanBody) {
        val pelvisY = body.landmark("pelvis")[1]
        val neckY = body.landmark("neck")[1]
        val chinY = body.landmark("chin")[1]
        /** The bust's height (the chest landmark sits on the nipple line). */
        val chestY = body.landmark("chest")[1]
        val hipL = body.landmark("hip_l")
        val hipR = body.landmark("hip_r")
        val kneeL = body.landmark("knee_l")
        val kneeR = body.landmark("knee_r")
        val ankleL = body.landmark("ankle_l")
        val ankleR = body.landmark("ankle_r")
        val toeL = body.landmark("toe_l")
        val shoulderL = body.landmark("shoulder_l")
        val shoulderR = body.landmark("shoulder_r")
        val hipY = (hipL[1] + hipR[1]) / 2f
        val ankleY = (ankleL[1] + ankleR[1]) / 2f
        /** Where the ankle falls on the leg's 0..1 hip-to-toe coordinate. */
        val ankleT: Float = run {
            val a = dist(hipL, kneeL)
            val b = dist(kneeL, ankleL)
            val c = dist(ankleL, toeL)
            (a + b) / (a + b + c)
        }

        fun torsoT(y: Float) = (y - pelvisY) / (neckY - pelvisY)
        fun torsoY(t: Float) = pelvisY + t * (neckY - pelvisY)
        fun legY(length: Float) = hipY - length * (hipY - ankleY)
    }

    /**
     * Builds [spec] as layer [layer] (0 = against the skin). [inner] are the garments already built
     * beneath it: this one is kept outside them, as it is kept outside her body.
     */
    /**
     * [spec] on [body]. A cut with a draped mesh ([AuthoredGarments]) is that mesh, wrapped from [base] -- the unshaped
     * scan it was draped on -- onto [body]; any other is built here as a shell.
     */
    fun build(body: ScanBody, spec: GarmentSpec, layer: Int, inner: List<Mesh> = emptyList(), base: ScanBody = body): Mesh {
        AuthoredGarments.drape(spec.cut)?.let { return AuthoredGarments.fit(base, body, it, inner) }
        val f = Frame(body)
        val offset = spec.fit + 0.0025f * layer
        // A signed coverage value per vertex, in metres: positive under the cloth, negative outside,
        // zero exactly on its edge. Triangles are then CUT along that zero line rather than kept or
        // dropped whole, which is what gives a neckline, a hem or a sleeve a clean edge instead of
        // the scan's triangle staircase.
        val field = FloatArray(body.vertexCount) { v -> coverage(body, f, spec, v) }

        val out = FloatArrayBuilder()
        val idx = IntArrayBuilder()
        val remap = IntArray(body.vertexCount) { -1 }
        val edges = HashMap<Long, Int>()

        fun vertex(v: Int): Int {
            if (remap[v] < 0) {
                remap[v] = out.size / FLOATS
                emit(body, f, spec, offset, out, v, v, 0f, field[v])
            }
            return remap[v]
        }

        /** The point on edge a-b where the field crosses zero, shared by both triangles on the edge. */
        fun crossing(a: Int, b: Int): Int {
            val key = if (a < b) (a.toLong() shl 32) or b.toLong() else (b.toLong() shl 32) or a.toLong()
            edges[key]?.let { return it }
            val fa = field[a]; val fb = field[b]
            val t = (fa / (fa - fb)).coerceIn(0f, 1f)
            val id = out.size / FLOATS
            emit(body, f, spec, offset, out, a, b, t, 0f)
            edges[key] = id
            return id
        }

        val tri = body.indices
        var i = 0
        while (i < tri.size) {
            val corners = intArrayOf(tri[i], tri[i + 1], tri[i + 2])
            i += 3
            val inside = corners.count { field[it] > 0f }
            if (inside == 0) continue
            if (inside == 3) { corners.forEach { idx.add(vertex(it)) }; continue }
            // Clip the triangle against the field's zero line (Sutherland-Hodgman with one plane).
            val polygon = ArrayList<Int>(4)
            for (k in 0 until 3) {
                val a = corners[k]
                val b = corners[(k + 1) % 3]
                val ina = field[a] > 0f
                val inb = field[b] > 0f
                if (ina) polygon += vertex(a)
                if (ina != inb) polygon += crossing(a, b)
            }
            for (k in 1 until polygon.size - 1) { idx.add(polygon[0]); idx.add(polygon[k]); idx.add(polygon[k + 1]) }
        }

        // Hanging cloth: a skirt from the hips to the hem. (Lofted with its own clearance: crease bridging below
        // leaves it alone -- pulled towards its neighbours, its first ring collapsed into her waist.)
        val fitted = out.size / FLOATS
        if (spec.bottom == Bottom.SKIRT && spec.skirtLength > 0f) loftSkirt(body, f, spec, offset, out, idx)

        // Collision. Lifting the skin along its normals keeps cloth outside a convex body, but in a
        // crease (under the bust, the small of the back, between the thighs) normals converge and the
        // lifted surface dips back inside; and a lofted skirt only approximates the legs. So every
        // point is pushed clear of each garment beneath, then of her skin, repeating on whatever
        // moved. The skin goes last so it wins wherever surfaces disagree, at a clearance that grows
        // with depth so each layer also sits outside what lies under it.
        val vertices = out.toArray()
        val triangles = idx.toArray()
        bridgeCreases(vertices, triangles, fitted)
        // Tight cloth (a tube top, a bodysuit) is held to the body by its stretch: only loose cloth hangs.
        if (spec.coversTorso && spec.fit >= 0.007f) drape(vertices, triangles, f, spec)
        val layers = inner.map { Collider(it.vertices, it.vertices, it.vertexCount, FLOATS, 0, 3) to LAYER_GAP }
        Collider.settle(vertices, FLOATS, layers, body.collider to BODY_GAP + LAYER_GAP * layer)
        return Mesh(vertices, triangles)
    }

    /**
     * Cloth hangs. A top falls from the most forward point above it -- the bust in front, the shoulder blades behind --
     * and only comes back towards the body as fast as its looseness lets it, the way a sweater drops straight from the
     * bust instead of tucking under it (a fitted top comes back in quickly, an oversized one barely at all).
     *
     * Per vertical column of the torso (2 cm wide), swept from the neck down: the hanging line is the furthest point
     * so far, moved back by TAPER per metre of drop; a point inside it is moved out onto it. Front and back alike;
     * never the sleeves (their arm coordinate is non-zero). Moved points get the cloth's own normals.
     */
    private fun drape(vertices: FloatArray, triangles: IntArray, f: Frame, spec: GarmentSpec) {
        val n = vertices.size / FLOATS
        val looseness = ((spec.fit - 0.004f) / 0.02f).coerceIn(0f, 1f)
        val taper = 0.9f - 0.75f * looseness        // metres back per metre of drop
        val top = f.neckY - 0.06f
        val moved = BooleanArray(n)
        for (side in intArrayOf(1, -1)) {
            val columns = HashMap<Int, MutableList<Int>>()
            for (v in 0 until n) {
                val o = v * FLOATS
                if (vertices[o + 9] != 0f) continue
                if (vertices[o + 1] > top) continue
                if (vertices[o + 5] * side < 0.15f) continue
                columns.getOrPut(Math.floorDiv((vertices[o] * 50f).toInt(), 1)) { ArrayList() } += v
            }
            for (col in columns.values) {
                col.sortByDescending { vertices[it * FLOATS + 1] }
                var hang = Float.NaN
                var lastY = 0f
                for (v in col) {
                    val o = v * FLOATS
                    val y = vertices[o + 1]
                    val z = vertices[o + 2] * side
                    if (!hang.isNaN()) hang -= taper * (lastY - y)
                    lastY = y
                    if (hang.isNaN() || z > hang) { hang = z; continue }
                    vertices[o + 2] = hang * side
                    moved[v] = true
                }
            }
        }
        if (moved.none { it }) return
        // The moved cloth's normals from its own surface (area-weighted face normals).
        val acc = FloatArray(n * 3)
        var t = 0
        while (t + 2 < triangles.size) {
            val a = triangles[t] * FLOATS; val b = triangles[t + 1] * FLOATS; val c = triangles[t + 2] * FLOATS
            val ux = vertices[b] - vertices[a]; val uy = vertices[b + 1] - vertices[a + 1]; val uz = vertices[b + 2] - vertices[a + 2]
            val vx = vertices[c] - vertices[a]; val vy = vertices[c + 1] - vertices[a + 1]; val vz = vertices[c + 2] - vertices[a + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (k in 0 until 3) {
                val v = triangles[t + k]
                acc[v * 3] += nx; acc[v * 3 + 1] += ny; acc[v * 3 + 2] += nz
            }
            t += 3
        }
        for (v in 0 until n) {
            if (!moved[v]) continue
            val o = v * FLOATS
            var nx = acc[v * 3]; var ny = acc[v * 3 + 1]; var nz = acc[v * 3 + 2]
            val l = sqrt(nx * nx + ny * ny + nz * nz)
            if (l < 1e-12f) continue
            nx /= l; ny /= l; nz /= l
            // Keep the winding's sense: the new normal points the way the old one did.
            if (nx * vertices[o + 3] + ny * vertices[o + 4] + nz * vertices[o + 5] < 0f) { nx = -nx; ny = -ny; nz = -nz }
            vertices[o + 3] = nx; vertices[o + 4] = ny; vertices[o + 5] = nz
        }
    }

    /**
     * Cloth spans a crease rather than following the skin into it: between the buttocks, under the
     * bust, into the armpit, fabric under tension bridges straight across. Each round moves every
     * point towards the average of its neighbours, but only if that takes it OUTWARDS (along its
     * normal) -- so concave creases fill in while convex curves keep their shape exactly.
     */
    private fun bridgeCreases(vertices: FloatArray, triangles: IntArray, movable: Int, rounds: Int = 14) {
        val n = vertices.size / FLOATS
        // The scan repeats a vertex wherever its texture has a seam -- and the centre-back seam runs
        // right down the cleft -- so neighbours are found on WELDED points, or each side of a seam
        // would only ever see half its neighbourhood and stay in the crease.
        val weldOf = IntArray(n)
        val ids = HashMap<Long, Int>(n * 2)
        for (v in 0 until n) {
            val o = v * FLOATS
            val key = (Math.round(vertices[o] * 1e5f).toLong() * 73856093L) xor
                (Math.round(vertices[o + 1] * 1e5f).toLong() * 19349663L) xor
                (Math.round(vertices[o + 2] * 1e5f).toLong() * 83492791L)
            weldOf[v] = ids.getOrPut(key) { ids.size }
        }
        val w = ids.size
        val pos = FloatArray(w * 3)
        val nrm = FloatArray(w * 3)
        for (v in 0 until n) {
            val o = v * FLOATS
            val k = weldOf[v] * 3
            for (c in 0 until 3) { pos[k + c] = vertices[o + c]; nrm[k + c] += vertices[o + 3 + c] }
        }
        val frozen = BooleanArray(w)
        for (v in movable until n) frozen[weldOf[v]] = true
        val sum = FloatArray(w * 3)
        val count = IntArray(w)
        repeat(rounds) {
            sum.fill(0f)
            count.fill(0)
            var t = 0
            while (t < triangles.size) {
                for (k in 0 until 3) {
                    val a = weldOf[triangles[t + k]]
                    val b = weldOf[triangles[t + (k + 1) % 3]]
                    for (c in 0 until 3) {
                        sum[a * 3 + c] += pos[b * 3 + c]
                        sum[b * 3 + c] += pos[a * 3 + c]
                    }
                    count[a]++
                    count[b]++
                }
                t += 3
            }
            for (v in 0 until w) {
                if (count[v] == 0 || frozen[v]) continue
                val dx = sum[v * 3] / count[v] - pos[v * 3]
                val dy = sum[v * 3 + 1] / count[v] - pos[v * 3 + 1]
                val dz = sum[v * 3 + 2] / count[v] - pos[v * 3 + 2]
                if (dx * nrm[v * 3] + dy * nrm[v * 3 + 1] + dz * nrm[v * 3 + 2] > 0f) {
                    pos[v * 3] += dx * 0.7f
                    pos[v * 3 + 1] += dy * 0.7f
                    pos[v * 3 + 2] += dz * 0.7f
                }
            }
        }
        // Normals from the cloth's own shape now, not the skin's: across a bridged crease the skin's
        // normals point along the crease walls, which would shade the cloth wrongly and make anything
        // laid over it look as if it were behind it.
        val fresh = FloatArray(w * 3)
        var t = 0
        while (t < triangles.size) {
            val a = weldOf[triangles[t]] * 3; val b = weldOf[triangles[t + 1]] * 3; val c = weldOf[triangles[t + 2]] * 3
            val ux = pos[b] - pos[a]; val uy = pos[b + 1] - pos[a + 1]; val uz = pos[b + 2] - pos[a + 2]
            val vx = pos[c] - pos[a]; val vy = pos[c + 1] - pos[a + 1]; val vz = pos[c + 2] - pos[a + 2]
            var fx = uy * vz - uz * vy; var fy = uz * vx - ux * vz; var fz = ux * vy - uy * vx
            // Keep each face turned the way the skin under it faces.
            if (fx * nrm[a] + fy * nrm[a + 1] + fz * nrm[a + 2] < 0f) { fx = -fx; fy = -fy; fz = -fz }
            for (k in intArrayOf(a, b, c)) { fresh[k] += fx; fresh[k + 1] += fy; fresh[k + 2] += fz }
            t += 3
        }
        for (v in 0 until n) {
            val o = v * FLOATS
            val k = weldOf[v] * 3
            for (c in 0 until 3) vertices[o + c] = pos[k + c]
            val len = sqrt(fresh[k] * fresh[k] + fresh[k + 1] * fresh[k + 1] + fresh[k + 2] * fresh[k + 2])
            if (len > 1e-12f) for (c in 0 until 3) vertices[o + 3 + c] = fresh[k + c] / len
        }
    }

    /**
     * Emits the point [t] of the way from scan vertex [a] to [b], lifted off the skin.
     *
     * NOT A CONSTANT LIFT. Near its edge the cloth thins and settles onto the body (it never ends in a
     * shelf hovering off the skin), and loose cloth sits off the body unevenly -- a low, slow undulation
     * standing in for drape -- rather than being shrink-wrapped at one distance everywhere.
     */
    private fun emit(body: ScanBody, f: Frame, spec: GarmentSpec, baseOffset: Float, out: FloatArrayBuilder, a: Int, b: Int, t: Float, inside: Float) {
        val positions = body.positions
        val normals = body.normals
        val pa = 3 * a; val pb = 3 * b
        val edge = (inside / EDGE_BAND).coerceIn(0f, 1f)
        val px = positions[pa] + (positions[pb] - positions[pa]) * t
        val py = positions[pa + 1] + (positions[pb + 1] - positions[pa + 1]) * t
        val pz = positions[pa + 2] + (positions[pb + 2] - positions[pa + 2]) * t
        val looseness = ((spec.fit - 0.006f) / 0.02f).coerceIn(0f, 1f)
        val drape = looseness * spec.fit * 0.6f * (sin(px * 23f + py * 7f) * sin(py * 17f - pz * 11f))
        val settle = 0.35f + 0.65f * edge * edge * (3f - 2f * edge)
        // Standing off the cloth envelope, not the bare skin, so a crease is spanned, not followed.
        val lift = body.clothLift[a] + (body.clothLift[b] - body.clothLift[a]) * t
        val offset = max(0.0012f, (baseOffset + drape) * settle) + lift
        var nx = normals[pa] + (normals[pb] - normals[pa]) * t
        var ny = normals[pa + 1] + (normals[pb + 1] - normals[pa + 1]) * t
        var nz = normals[pa + 2] + (normals[pb + 2] - normals[pa + 2]) * t
        val nl = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz).takeIf { it > 1e-6f } ?: 1f
        nx /= nl; ny /= nl; nz /= nl
        val x = px + nx * offset
        val y = py + ny * offset
        val z = pz + nz * offset
        val (u, w) = patternCoord(body, f, if (t < 0.5f) a else b, x, y, z)
        out.add(x, y, z, nx, ny, nz, u, w, edge, armCoordinate(body, if (t < 0.5f) a else b))
    }

    // ── Cutting ────────────────────────────────────────────────────────────────

    private const val TORSO_LENGTH = 0.58f
    private const val ARM_LENGTH = 0.62f
    private const val LEG_LENGTH = 0.85f
    private const val OUTSIDE = -1f

    /**
     * How far inside the garment vertex [v] is, in metres (negative outside). The garment is the union
     * of its bottom and its top (bodice, sleeves, straps); each is the intersection of its edges.
     */
    private fun coverage(body: ScanBody, f: Frame, spec: GarmentSpec, v: Int): Float {
        val part = body.part(v)
        val x = body.positions[3 * v]
        val y = body.positions[3 * v + 1]
        val z = body.positions[3 * v + 2]
        val limbT = body.limbT[v]
        // Never over the scan's own hair.
        val hairEdge = (0.5f - body.hairiness[v]) * 0.04f
        if (part == ScanBody.HAIR) return min(hairEdge, OUTSIDE * 0.01f)

        if (part == ScanBody.HEAD) {
            if (!(spec.coversTorso && spec.neckline == Neckline.TURTLENECK)) return OUTSIDE * 0.02f
            return min(hairEdge, min(f.chinY - 0.012f - y, y - (f.neckY - 0.02f)))
        }

        val waistY = f.torsoY(spec.waist)
        val isLeg = part == ScanBody.LEG_L || part == ScanBody.LEG_R
        val isArm = part == ScanBody.ARM_L || part == ScanBody.ARM_R

        // The bottom.
        var bottom = OUTSIDE
        if (!isArm) {
            val belowWaist = waistY - y
            bottom = when (spec.bottom) {
                Bottom.BRIEF -> {
                    // A leg opening that rises towards the hip bone: higher-cut briefs show more leg.
                    val legCut = f.hipY - 0.07f - spec.legLength * (f.hipY - f.ankleY) + 0.045f * sideness(body, f, x, y)
                    min(belowWaist, y - legCut)
                }
                Bottom.SHORTS, Bottom.PANTS ->
                    if (!isLeg) min(belowWaist, y - (f.hipY - 0.12f))
                    else min(belowWaist, (spec.legLength * f.ankleT + 0.01f - limbT) * LEG_LENGTH)
                // A skirt is lofted from the waistband down; only a sliver above it is fitted, to
                // close the seam with the bodice.
                Bottom.SKIRT -> min(belowWaist, y - (waistY - 0.015f))
                Bottom.NONE -> OUTSIDE
            }
        }

        if (!spec.coversTorso) return min(hairEdge, bottom)

        // The top: sleeves on the arms, bodice on the torso, straps above the neckline.
        val top: Float = if (isArm) {
            when {
                // Sleeveless: a centimetre over the shoulder to close the armhole -- but a strapless top has no
                // armhole, and those centimetres would sit on her shoulders as two little caps.
                spec.sleeve <= 0f && spec.neckline == Neckline.STRAPLESS -> -ARM_LENGTH
                spec.sleeve <= 0f -> (0.01f - limbT) * ARM_LENGTH
                spec.neckline == Neckline.ONE_SHOULDER && part == ScanBody.ARM_R -> (0.01f - limbT) * ARM_LENGTH
                spec.neckline == Neckline.OFF_SHOULDER -> min(limbT - 0.12f, spec.sleeve - limbT) * ARM_LENGTH
                else -> (spec.sleeve - limbT) * ARM_LENGTH
            }
        } else {
            val t = f.torsoT(y)
            val s = 1f - t                              // how far below the neck, as a torso fraction
            val section = body.sectionAt(y)
            val half = max(section[2], 0.05f)
            val xr = min(1f, abs(x - section[1]) / half)
            val centreZ = (section[3] + section[4]) / 2f
            // Front and back blend over the sides, so a neckline wraps round rather than stepping.
            val frontness = ((z - centreZ) / max(0.02f, (section[3] - section[4]) * 0.25f)).coerceIn(-1f, 1f) * 0.5f + 0.5f
            val d = spec.necklineDepth
            fun pick(front: Float, back: Float) = back + (front - back) * frontness
            val needed = when (spec.neckline) {
                Neckline.CREW -> 0.03f
                Neckline.TURTLENECK -> -0.2f
                Neckline.SCOOP -> pick(0.03f + d * (1f - xr * xr), 0.03f + d * 0.4f * (1f - xr * xr))
                Neckline.V -> pick(0.03f + d * max(0f, 1f - xr * 1.4f), 0.05f)
                Neckline.DEEP_V -> pick(0.03f + d * max(0f, 1f - xr * 1.2f), 0.08f)
                Neckline.COLLARED -> pick(0.02f + d * max(0f, 1f - xr * 1.6f), 0.0f)
                Neckline.SQUARE -> pick(d * (1f - smoothstep(0.55f, 0.75f, xr)) + 0.05f * smoothstep(0.55f, 0.75f, xr), 0.12f)
                Neckline.SWEETHEART -> pick(d * (1f - 0.22f * exp(-((xr - 0.45f) / 0.18f).pow(2))) + 0.06f * exp(-(xr / 0.12f).pow(2)), d * 0.75f)
                // A strapless edge stays above the bust whatever depth the style asks for: at the nipple line it would
                // leave the bust uncovered (tube tops, bandeaus, strapless bras and gowns all sit a few cm above it).
                Neckline.STRAPLESS -> min(d, 1f - f.torsoT(f.chestY + 0.05f))
                Neckline.HALTER -> pick(0.03f + d * min(1f, xr * 1.7f), 0.55f)
                Neckline.OFF_SHOULDER -> d
                Neckline.ONE_SHOULDER -> if (x < section[1]) 0.04f + d * 0.3f * xr else d
                Neckline.COWL -> pick(d * (1f - xr * xr), 0.1f)
                Neckline.BOAT -> 0.02f + 0.04f * (1f - xr)
            }
            val bodice = min((t - spec.hem) * TORSO_LENGTH, (s - needed) * TORSO_LENGTH)
            max(bodice, strapField(body, f, spec, x, y, z))
        }
        return min(hairEdge, max(bottom, top))
    }

    private fun smoothstep(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Positive on a strap, which runs over the shoulder above the neckline. */
    private fun strapField(body: ScanBody, f: Frame, spec: GarmentSpec, x: Float, y: Float, z: Float): Float {
        // Straps end where the shoulders do: never up the neck.
        if (y > f.neckY) return OUTSIDE
        val t = f.torsoT(y)
        val above = (t - 0.55f) * TORSO_LENGTH
        val section = body.sectionAt(y)
        val cx = section[1]
        val across = when (spec.straps) {
            Straps.NONE -> return OUTSIDE
            Straps.THIN, Straps.WIDE -> {
                val width = if (spec.straps == Straps.THIN) 0.007f else 0.02f
                val sx = (f.shoulderR[0] - f.shoulderL[0]) * 0.27f
                width - abs(abs(x - cx) - sx)
            }
            Straps.HALTER -> {
                // Two bands converging from the bust to the back of the neck.
                val centreZ = (section[3] + section[4]) / 2f
                val spread = 0.02f + (1f - t) * 0.22f
                min(0.012f - abs(abs(x - cx) - spread), z - (centreZ - 0.02f))
            }
        }
        return min(above, across)
    }

    /** 0 at the inner thigh, 1 at the outside of the hip. */
    private fun sideness(body: ScanBody, f: Frame, x: Float, y: Float): Float {
        val section = body.sectionAt(max(y, f.pelvisY - 0.08f))
        return min(1f, abs(x - section[1]) / max(section[2], 0.05f))
    }


    // ── Lofting ────────────────────────────────────────────────────────────────

    private fun loftSkirt(body: ScanBody, f: Frame, spec: GarmentSpec, offset: Float, out: FloatArrayBuilder, idx: IntArrayBuilder) {
        // From the waistband: the loft follows the hips out (it never narrows) and then hangs.
        val top = f.torsoY(spec.waist)
        val hem = if (spec.skirtLength >= 1.04f) 0.02f else max(0.03f, f.legY(spec.skirtLength))
        if (hem >= top - 0.02f) return
        val section = body.sectionAt(top)
        val cx = section[1]
        val front0 = section[3] + offset + 0.004f
        val back0 = section[4] - offset - 0.004f
        val cz = (front0 + back0) / 2f
        val rz0 = (front0 - back0) / 2f
        val rx0 = section[2] + offset + 0.006f

        // What the skirt must clear, measured off the scan itself: the body's widest reach at each
        // height (hips, thighs, knees), excluding arms and hair. A model of the legs from landmarks
        // alone let a curvy hip push straight through the cloth.
        val slices = 64
        val reachX = FloatArray(slices)
        val reachFront = FloatArray(slices) { -1f }
        val reachBack = FloatArray(slices) { 1f }
        // Above the hip joints the torso's own cross-section is used (a robust percentile, so a hand
        // resting on the hip -- labelled torso where it touches -- does not widen the skirt); below
        // them, the leg vertices themselves.
        for (k in 0 until slices) {
            val y = top + 0.02f - (k / (slices - 1f)) * (top - hem + 0.04f)
            if (y >= f.hipY) {
                val sec = body.sectionAt(y)
                reachX[k] = abs(sec[1] - cx) + sec[2]
                reachFront[k] = sec[3] - cz
                reachBack[k] = sec[4] - cz
            }
        }
        for (v in 0 until body.vertexCount) {
            val part = body.part(v)
            if (part != ScanBody.LEG_L && part != ScanBody.LEG_R) continue
            if (body.hairiness[v] > 0.5f) continue
            val y = body.positions[3 * v + 1]
            if (y > f.hipY || y > top + 0.02f || y < hem - 0.02f) continue
            val k = (((top + 0.02f - y) / (top - hem + 0.04f)) * (slices - 1)).toInt().coerceIn(0, slices - 1)
            reachX[k] = max(reachX[k], abs(body.positions[3 * v] - cx))
            reachFront[k] = max(reachFront[k], body.positions[3 * v + 2] - cz)
            reachBack[k] = min(reachBack[k], body.positions[3 * v + 2] - cz)
        }
        // A skirt hangs: below the widest point it never narrows back in.
        for (k in 1 until slices) {
            reachX[k] = max(reachX[k], reachX[k - 1])
            reachFront[k] = max(reachFront[k], reachFront[k - 1])
            reachBack[k] = min(reachBack[k], reachBack[k - 1])
        }

        val around = 56
        val rows = max(8, ((top - hem) / 0.025f).toInt())
        val start = out.size / FLOATS
        for (r in 0..rows) {
            val u = r / rows.toFloat()
            val y = top + (hem - top) * u
            val flare = 1f + spec.skirtFlare * u.pow(1.3f)
            // Each ring must clear the body at this height, with the cloth's own thickness.
            val k = (((top + 0.02f - y) / (top - hem + 0.04f)) * (slices - 1)).toInt().coerceIn(0, slices - 1)
            // The landmark leg model only applies below the hip joints; above them the measured
            // torso is the truth, and the leg model would flare a skirt out from the waist.
            val legsX = if (y < f.hipY) legHalfWidth(f, y, cx) else 0f
            val legsZ = if (y < f.hipY) legHalfDepth(f, y, cz) else 0f
            val clearX = max(reachX[k], legsX) + offset + 0.012f
            // Front and back apart: her seat reaches further back than her belly forward, and one depth for both
            // stood the skirt's front centimetres off her belly -- a lampshade the camera looked down into.
            val clearFront = max(reachFront[k], legsZ) + offset + 0.012f
            val clearBack = max(-reachBack[k], legsZ) + offset + 0.012f
            val rx = max(rx0, clearX) * flare
            val rzFront = max(rz0, clearFront) * flare
            val rzBack = max(rz0, clearBack) * flare
            // A soft drape: very slight waviness that grows towards the hem.
            for (k in 0..around) {
                val theta = (k / around.toFloat()) * 2f * Math.PI.toFloat()
                val ripple = 1f + 0.035f * spec.skirtFlare * u * sin(theta * 9f)
                val rz = if (cos(theta) >= 0f) rzFront else rzBack
                // A waist is boxier than an ellipse: at the waistband the section is a superellipse (exponent 3),
                // which clears her flanks -- an ellipse cut into them, and collision dragged the ring down her hips.
                // It relaxes to an ellipse towards the hem, where cloth hangs free.
                val e = 3f - 1f * u
                val sn = sin(theta); val cs = cos(theta)
                val ex = sign(sn) * abs(sn).pow(2f / e)
                val ez = sign(cs) * abs(cs).pow(2f / e)
                val px = cx + rx * ripple * ex
                val pz = cz + rz * ripple * ez
                // The superellipse's normal: the gradient of |x/rx|^e + |z/rz|^e.
                val nx = sign(sn) * abs(ex).pow(e - 1f) / rx
                val nz = sign(cs) * abs(ez).pow(e - 1f) / rz
                val nl = sqrt(nx * nx + nz * nz)
                // Edge distance: the waistband at the top and the hem at the bottom.
                val edge = (min(top - y, y - hem) / EDGE_BAND).coerceIn(0f, 1f)
                out.add(px, y, pz, nx / nl, 0f, nz / nl, theta * (rx + (rzFront + rzBack) / 2f) / 2f, y, edge, 0f)
            }
        }
        val ring = around + 1
        // The slit, if any: a gap at the front of her left leg in the lower part of the skirt.
        val slitTheta = 0.55f
        for (r in 0 until rows) {
            val u = (r + 0.5f) / rows
            for (k in 0 until around) {
                val theta = ((k + 0.5f) / around) * 2f * Math.PI.toFloat()
                if (spec.slit > 0f && u > 1f - spec.slit) {
                    val openness = (u - (1f - spec.slit)) / spec.slit
                    if (abs(angleDiff(theta, slitTheta)) < 0.05f + 0.22f * openness) continue
                }
                val a = start + r * ring + k
                val b = a + 1
                val c = a + ring
                val d = c + 1
                idx.add(a); idx.add(c); idx.add(b)
                idx.add(b); idx.add(c); idx.add(d)
            }
        }
    }

    private fun angleDiff(a: Float, b: Float): Float {
        var d = a - b
        while (d > Math.PI) d -= (2 * Math.PI).toFloat()
        while (d < -Math.PI) d += (2 * Math.PI).toFloat()
        return d
    }

    /** How far the outside of either leg reaches from [cx] at height [y]. */
    private fun legHalfWidth(f: Frame, y: Float, cx: Float): Float {
        fun at(hip: FloatArray, knee: FloatArray, ankle: FloatArray): Float {
            val (x, r) = when {
                y >= knee[1] -> lerp2(knee, hip, (y - knee[1]) / max(1e-4f, hip[1] - knee[1]), 0.065f, 0.095f)
                else -> lerp2(ankle, knee, (y - ankle[1]) / max(1e-4f, knee[1] - ankle[1]), 0.045f, 0.065f)
            }
            return abs(x - cx) + r
        }
        return max(at(f.hipL, f.kneeL, f.ankleL), at(f.hipR, f.kneeR, f.ankleR))
    }

    private fun legHalfDepth(f: Frame, y: Float, cz: Float): Float {
        fun at(hip: FloatArray, knee: FloatArray, ankle: FloatArray): Float {
            val t = if (y >= knee[1]) (y - knee[1]) / max(1e-4f, hip[1] - knee[1]) else (y - ankle[1]) / max(1e-4f, knee[1] - ankle[1])
            val a = if (y >= knee[1]) knee else ankle
            val b = if (y >= knee[1]) hip else knee
            val z = a[2] + (b[2] - a[2]) * t.coerceIn(0f, 1f)
            return abs(z - cz) + if (y >= knee[1]) 0.085f else 0.06f
        }
        return max(at(f.hipL, f.kneeL, f.ankleL), at(f.hipR, f.kneeR, f.ankleR))
    }

    private fun lerp2(a: FloatArray, b: FloatArray, t: Float, ra: Float, rb: Float): Pair<Float, Float> {
        val k = t.coerceIn(0f, 1f)
        return (a[0] + (b[0] - a[0]) * k) to (ra + (rb - ra) * k)
    }

    // ── Pattern coordinates ────────────────────────────────────────────────────

    /** A coordinate that runs around the body part and up it, in metres, so patterns keep scale. */
    private fun patternCoord(body: ScanBody, f: Frame, v: Int, x: Float, y: Float, z: Float): Pair<Float, Float> {
        return when (body.part(v)) {
            ScanBody.ARM_L, ScanBody.ARM_R -> {
                val shoulder = if (body.part(v) == ScanBody.ARM_L) f.shoulderL else f.shoulderR
                atan2(x - shoulder[0], z - shoulder[2]) * 0.04f to y
            }
            ScanBody.LEG_L, ScanBody.LEG_R -> {
                val hip = if (body.part(v) == ScanBody.LEG_L) f.hipL else f.hipR
                atan2(x - hip[0], z - hip[2]) * 0.07f to y
            }
            else -> {
                val section = body.sectionAt(y)
                val cz = (section[3] + section[4]) / 2f
                atan2(x - section[1], z - cz) * max(section[2], 0.08f) to y
            }
        }
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        val dx = a[0] - b[0]; val dy = a[1] - b[1]; val dz = a[2] - b[2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    // ── Growable arrays, without boxing ────────────────────────────────────────

    internal class FloatArrayBuilder {
        private var data = FloatArray(4096)
        var size = 0; private set
        fun add(vararg values: Float) {
            if (size + values.size > data.size) data = data.copyOf(max(data.size * 2, size + values.size))
            values.copyInto(data, size)
            size += values.size
        }
        fun toArray(): FloatArray = data.copyOf(size)
    }

    internal class IntArrayBuilder {
        private var data = IntArray(4096)
        var size = 0; private set
        fun add(value: Int) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }
        fun toArray(): IntArray = data.copyOf(size)
    }
}
