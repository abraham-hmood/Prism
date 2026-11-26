package com.prism.launcher.aether.look

import kotlin.math.sqrt

/**
 * What the renderer uploads for Aether's scan and her look, computed off the GL thread and without GL: the body's
 * interleaved vertices, the face frame the makeup and blink are drawn in, and the makeup's uniform arrays.
 *
 * Shared by the app's renderer and the desktop look-development harness (`tools/aether/lookdev.py`, fed by the core
 * test `AetherLookExportTest`), so a render on the PC and one on the phone come from the same numbers.
 */
object ScanDraw {

    /** Makeup slots FOUNDATION..FACE_GLITTER, in Slot order: the fragment shader indexes its uniform arrays by these. */
    const val MAKEUP_SLOTS = 21

    /**
     * Floats per body vertex: position(3), normal(3), uv(2), folded position(3), hairiness, part, arm, the surface's
     * size per unit of texture (metres per uv unit) -- so the skin's micro-detail, tiled in uv space, keeps its real
     * size (pores ~0.15 mm) on every island of the scan's atlas, large or small -- and the face projection (u, v, weight:
     * see [FACE_EXTENT]).
     */
    const val BODY_STRIDE = 18

    /**
     * The face texture's projection: straight on, in the face frame of the UNSHAPED scan, x from -1.6 to 1.6 and y from
     * 1.6 down to -2.0 interocular distances around the point between her eyes (`tools/aether/face_projection.py`
     * renders and refines the texture in the same projection). Each vertex keeps the coordinate its unshaped self had,
     * so the texture stays on her skin when a face shape moves it.
     */
    val FACE_EXTENT = floatArrayOf(-1.6f, 1.6f, 1.6f, -2.0f)

    /** [scan] as a look shapes it; [base] the scan unshaped (the same topology), which the face texture is pinned to. */
    /**
     * The body as drawn: [bodyVertices] and the scan's triangles, with the inner thighs made walkable. The scan joined
     * the thighs where they touched -- triangles below the crotch whose corners lie nearer different legs' bones --
     * and a stride stretched those across the gap. Each such triangle now belongs to one leg (the one most of its
     * corners are nearer): its other corners are copies, tagged in the arm channel (+10 left, -10 right) so the
     * shaders' legs move them with that leg (AetherScanShaders.ANIMATE: legs). Standing, nothing moves: the copies
     * sit where the originals are.
     */
    fun bodyMesh(scan: ScanBody, base: ScanBody = scan): Pair<FloatArray, IntArray> {
        val data = bodyVertices(scan, base)
        val lm = scan.landmarks
        val hl = lm["hip_l"]; val kl = lm["knee_l"]; val al = lm["ankle_l"]
        val hr = lm["hip_r"]; val kr = lm["knee_r"]; val ar = lm["ankle_r"]
        if (hl == null || kl == null || al == null || hr == null || kr == null || ar == null) return data to scan.indices
        val crotch = minOf(hl[1], hr[1]) - 0.07f
        val n = scan.vertexCount
        val p = scan.positions
        fun seg(i: Int, a: FloatArray, b: FloatArray): Float {
            val x = p[3 * i] - a[0]; val y = p[3 * i + 1] - a[1]; val z = p[3 * i + 2] - a[2]
            val bx = b[0] - a[0]; val by = b[1] - a[1]; val bz = b[2] - a[2]
            val t = ((x * bx + y * by + z * bz) / maxOf(bx * bx + by * by + bz * bz, 1e-9f)).coerceIn(0f, 1f)
            val dx = x - bx * t; val dy = y - by * t; val dz = z - bz * t
            return dx * dx + dy * dy + dz * dz
        }
        val left = BooleanArray(n) { i -> minOf(seg(i, hl, kl), seg(i, kl, al)) <= minOf(seg(i, hr, kr), seg(i, kr, ar)) }
        val below = BooleanArray(n) { i -> p[3 * i + 1] < crotch }
        val idx = scan.indices.copyOf()
        val extra = ArrayList<FloatArray>()
        val copies = HashMap<Long, Int>()
        for (t in 0 until idx.size / 3) {
            val a = idx[3 * t]; val b = idx[3 * t + 1]; val c = idx[3 * t + 2]
            if (!(below[a] && below[b] && below[c])) continue
            val lefts = (if (left[a]) 1 else 0) + (if (left[b]) 1 else 0) + (if (left[c]) 1 else 0)
            if (lefts == 0 || lefts == 3) continue
            val toLeft = lefts >= 2
            for (k in 0..2) {
                val v = idx[3 * t + k]
                if (left[v] == toLeft) continue
                val key = v.toLong() * 2 + if (toLeft) 1 else 0
                idx[3 * t + k] = copies.getOrPut(key) {
                    val row = data.copyOfRange(v * BODY_STRIDE, v * BODY_STRIDE + BODY_STRIDE)
                    row[13] = if (toLeft) 10f else -10f
                    extra += row
                    n + extra.size - 1
                }
            }
        }
        if (extra.isEmpty()) return data to idx
        val out = data.copyOf(data.size + extra.size * BODY_STRIDE)
        for ((k, row) in extra.withIndex()) row.copyInto(out, (n + k) * BODY_STRIDE)
        return out to idx
    }

    fun bodyVertices(scan: ScanBody, base: ScanBody = scan): FloatArray {
        val n = scan.vertexCount
        val data = FloatArray(n * BODY_STRIDE)
        val folded = FloatArray(3)
        val metres = metresPerUv(scan)
        val f = faceFrame(base)
        val e = FACE_EXTENT
        for (v in 0 until n) {
            val o = v * BODY_STRIDE
            val x = scan.positions[3 * v]; val y = scan.positions[3 * v + 1]; val z = scan.positions[3 * v + 2]
            data[o] = x; data[o + 1] = y; data[o + 2] = z
            data[o + 3] = scan.normals[3 * v]; data[o + 4] = scan.normals[3 * v + 1]; data[o + 5] = scan.normals[3 * v + 2]
            data[o + 6] = scan.uvs[2 * v]; data[o + 7] = scan.uvs[2 * v + 1]
            if (scan.hairiness[v] > 0.5f) HairBuilder.fold(scan, x, y, z, folded) else { folded[0] = x; folded[1] = y; folded[2] = z }
            data[o + 8] = folded[0]; data[o + 9] = folded[1]; data[o + 10] = folded[2]
            data[o + 11] = scan.hairiness[v]
            data[o + 12] = scan.part(v).toFloat()
            data[o + 13] = GarmentBuilder.armCoordinate(scan, v)
            data[o + 14] = metres[v]
            // The face projection, from the unshaped surface: where it points forward, on her head.
            val bx = base.positions[3 * v] - f[0]; val by = base.positions[3 * v + 1] - f[1]; val bz = base.positions[3 * v + 2] - f[2]
            val qx = (bx * f[3] + by * f[4] + bz * f[5]) / f[12]
            val qy = (bx * f[6] + by * f[7] + bz * f[8]) / f[12]
            val facing = base.normals[3 * v] * f[9] + base.normals[3 * v + 1] * f[10] + base.normals[3 * v + 2] * f[11]
            data[o + 15] = (qx - e[0]) / (e[1] - e[0])
            data[o + 16] = (qy - e[2]) / (e[3] - e[2])
            val inside = qx > e[0] && qx < e[1] && qy < e[2] && qy > e[3]
            data[o + 17] = if (inside && base.part(v) == HEAD_PART) ((facing - 0.3f) / 0.3f).coerceIn(0f, 1f) else 0f
        }
        return data
    }

    /** The scan's head label (ScanBody parts: torso, head, arms, legs, hair). */
    private const val HEAD_PART = 1

    /** Per vertex, sqrt(surface area / uv area) over its triangles: metres of skin per unit of texture coordinate. */
    fun metresPerUv(scan: ScanBody): FloatArray {
        val n = scan.vertexCount
        val area = FloatArray(n)
        val uvArea = FloatArray(n)
        val p = scan.positions; val t = scan.uvs; val idx = scan.indices
        var i = 0
        while (i + 2 < idx.size) {
            val a = idx[i]; val b = idx[i + 1]; val c = idx[i + 2]
            val ux = p[3 * b] - p[3 * a]; val uy = p[3 * b + 1] - p[3 * a + 1]; val uz = p[3 * b + 2] - p[3 * a + 2]
            val vx = p[3 * c] - p[3 * a]; val vy = p[3 * c + 1] - p[3 * a + 1]; val vz = p[3 * c + 2] - p[3 * a + 2]
            val cx = uy * vz - uz * vy; val cy = uz * vx - ux * vz; val cz = ux * vy - uy * vx
            val s = 0.5f * sqrt(cx * cx + cy * cy + cz * cz)
            val su = 0.5f * kotlin.math.abs((t[2 * b] - t[2 * a]) * (t[2 * c + 1] - t[2 * a + 1]) - (t[2 * c] - t[2 * a]) * (t[2 * b + 1] - t[2 * a + 1]))
            for (v in intArrayOf(a, b, c)) { area[v] += s; uvArea[v] += su }
            i += 3
        }
        return FloatArray(n) { v -> if (uvArea[v] > 1e-12f) sqrt(area[v] / uvArea[v]) else 1f }
    }

    /**
     * A frame on her face: origin between the eyes, x towards her left eye, y up, z out of the face. Plus the
     * interocular distance and each eye's centre in face units: 17 floats (o, right, up, forward, iod, eyeL, eyeR).
     */
    fun faceFrame(scan: ScanBody): FloatArray {
        val l = scan.landmark("eye_l")
        val r = scan.landmark("eye_r")
        val mouth = scan.landmark("mouth")
        val o = floatArrayOf((l[0] + r[0]) / 2, (l[1] + r[1]) / 2, (l[2] + r[2]) / 2)
        var rx = r[0] - l[0]; var ry = r[1] - l[1]; var rz = r[2] - l[2]
        val iod = sqrt(rx * rx + ry * ry + rz * rz)
        rx /= iod; ry /= iod; rz /= iod
        // Up is from the mouth to the eyes, made perpendicular to the eye line.
        var ux = o[0] - mouth[0]; var uy = o[1] - mouth[1]; var uz = o[2] - mouth[2]
        val dotRU = ux * rx + uy * ry + uz * rz
        ux -= rx * dotRU; uy -= ry * dotRU; uz -= rz * dotRU
        val ul = sqrt(ux * ux + uy * uy + uz * uz)
        ux /= ul; uy /= ul; uz /= ul
        var fx = ry * uz - rz * uy
        var fy = rz * ux - rx * uz
        var fz = rx * uy - ry * ux
        if (fz < 0f) { fx = -fx; fy = -fy; fz = -fz }
        fun local(p: FloatArray): Pair<Float, Float> {
            val dx = p[0] - o[0]; val dy = p[1] - o[1]; val dz = p[2] - o[2]
            return (dx * rx + dy * ry + dz * rz) / iod to (dx * ux + dy * uy + dz * uz) / iod
        }
        val (elx, ely) = local(l)
        val (erx, ery) = local(r)
        return floatArrayOf(o[0], o[1], o[2], rx, ry, rz, ux, uy, uz, fx, fy, fz, iod, elx, ely, erx, ery)
    }

    /** The makeup's three uniform arrays (colour + intensity; second colour + style; gloss, sparkle, size, on). */
    fun makeup(look: AetherLook?): Array<FloatArray> {
        val a = FloatArray(MAKEUP_SLOTS * 4)
        val b = FloatArray(MAKEUP_SLOTS * 4)
        val c = FloatArray(MAKEUP_SLOTS * 4)
        look?.makeup()?.forEach { (slot, spec) ->
            val i = slot.ordinal - Slot.FOUNDATION.ordinal
            if (i !in 0 until MAKEUP_SLOTS) return@forEach
            a[i * 4] = spec.color.r; a[i * 4 + 1] = spec.color.g; a[i * 4 + 2] = spec.color.b; a[i * 4 + 3] = spec.intensity
            b[i * 4] = spec.color2.r; b[i * 4 + 1] = spec.color2.g; b[i * 4 + 2] = spec.color2.b; b[i * 4 + 3] = spec.style.toFloat()
            c[i * 4] = spec.finish.gloss; c[i * 4 + 1] = spec.finish.sparkle; c[i * 4 + 2] = spec.size; c[i * 4 + 3] = 1f
        }
        return arrayOf(a, b, c)
    }
}
