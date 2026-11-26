package com.prism.launcher.aether.look

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Grows a hairstyle on Aether's head, as strand ribbons.
 *
 * ## HOW A STRAND IS GROWN
 *
 * Roots are scattered over a scalp fitted to her landmarks (an ellipsoid through the crown, behind
 * the eyes), leaving the face clear below the hairline. Each strand leaves its root away from the
 * part, then is walked down in short steps: gravity bends it, and it is pushed back out whenever it
 * would pass inside her head, neck or shoulders (the scan's own body profile). That walk is what makes
 * long hair fall over the shoulders and short hair lie against the head.
 *
 * Waves and curls are added on top as offsets across the strand -- a sine for waves, a helix for
 * curls -- growing from root to tip so the roots stay flat. Layers vary each strand's length.
 * Updos send strands along the scalp to a gather point first and then build the tail, bun or braid
 * from there.
 *
 * The scan's own fused hair is folded out of the way by the renderer whenever a grown style is worn.
 *
 * Output: 11 floats per vertex -- position(3), strand tangent(3), surface normal(3), along(1, 0 root
 * .. 1 tip), seed(1, per strand, for highlight streaks) -- in the scan's rest space.
 */
object HairBuilder {

    class Mesh(val vertices: FloatArray, val indices: IntArray) {
        val vertexCount: Int get() = vertices.size / FLOATS
    }

    const val FLOATS = 11

    /** Clearance between hair and skin, and between hair and clothes. */
    const val SKIN_GAP = 0.003f
    const val CLOTH_GAP = 0.002f

    private class Scalp(body: ScanBody) {
        val eyeL = body.landmark("eye_l")
        val eyeR = body.landmark("eye_r")
        val crown = body.landmark("crown")
        val mid = floatArrayOf((eyeL[0] + eyeR[0]) / 2, (eyeL[1] + eyeR[1]) / 2, (eyeL[2] + eyeR[2]) / 2)
        // The scalp is measured off the head itself: widest point between the eyes and the crown, and
        // front-to-back depth at the forehead (above the brows, so the nose does not count).
        private val headRows = body.profile.filter { it[2] > 0f && it[0] > mid[1] && it[0] < crown[1] - 0.015f }
        private val forehead = body.sectionAt(mid[1] + 0.06f)
        val cx = mid[0]
        val cy = mid[1] + 0.02f
        val cz = if (forehead[2] > 0f) (forehead[3] + forehead[4]) / 2f else mid[2] - 0.088f
        val ry = crown[1] - cy + 0.006f
        val rx = (headRows.maxOfOrNull { it[2] } ?: 0.09f) + 0.006f
        val rz = if (forehead[2] > 0f) (forehead[3] - forehead[4]) / 2f + 0.006f else 0.112f
        /** The front hairline, in the ellipsoid's own up axis. */
        val hairlineY = (mid[1] + 0.07f - cy) / ry

        fun point(dx: Float, dy: Float, dz: Float, inflate: Float = 0f) =
            floatArrayOf(cx + dx * (rx + inflate), cy + dy * (ry + inflate), cz + dz * (rz + inflate))

        /** Pushes [p] out to the ellipsoid inflated by [margin] if it is inside. */
        fun pushOut(p: FloatArray, margin: Float) {
            val dx = (p[0] - cx) / (rx + margin)
            val dy = (p[1] - cy) / (ry + margin)
            val dz = (p[2] - cz) / (rz + margin)
            val r = sqrt(dx * dx + dy * dy + dz * dz)
            if (r < 1f && r > 1e-4f) {
                p[0] = cx + dx / r * (rx + margin)
                p[1] = cy + dy / r * (ry + margin)
                p[2] = cz + dz / r * (rz + margin)
            }
        }
    }

    /** Grows [spec] on her scalp, kept outside her body and outside every garment in [clothes]. */
    fun build(body: ScanBody, spec: HairStyleSpec, clothes: List<GarmentBuilder.Mesh> = emptyList()): Mesh {
        val scalp = Scalp(body)
        val random = java.util.Random(spec.hashCode().toLong())
        val out = GarmentBuilder.FloatArrayBuilder()
        val idx = GarmentBuilder.IntArrayBuilder()
        val strands = when (spec.form) {
            HairForm.PIXIE -> 1700
            HairForm.AFRO -> 2600
            HairForm.BOB -> 2000
            else -> 2300
        }
        val neckY = body.landmark("neck")[1]
        val shoulderY = (body.landmark("shoulder_l")[1] + body.landmark("shoulder_r")[1]) / 2f

        repeat(strands) { s ->
            val root = sampleRoot(scalp, random, spec) ?: return@repeat
            val (dx, dy, dz) = root
            val seed = random.nextFloat()
            val rootPos = scalp.point(dx, dy, dz, 0.002f)
            val isBang = spec.bangs > 0 && dz > 0.35f && dy > scalp.hairlineY - 0.05f && dy < 0.75f && abs(dx) < 0.6f
            val points = when {
                isBang -> growBang(scalp, spec, rootPos, dx, random)
                spec.form == HairForm.AFRO -> growAfro(scalp, spec, dx, dy, dz, random)
                gathers(spec.form, dy) -> growGathered(scalp, body, spec, rootPos, dx, random, s)
                else -> growLoose(scalp, body, spec, rootPos, dx, dy, dz, random, neckY, shoulderY)
            }
            // Hair cards in layers, as a hair artist builds them: a base of wide cards on the scalp (no skin shows
            // through), a middle layer, and a top layer of fine clumps lifted off it -- the volume, and the light.
            val r = random.nextFloat()
            val layer = if (r < 0.28f) 0 else if (r < 0.66f) 1 else 2
            if (points.size >= 2) ribbon(keepOutside(points, body.collider, neckY + 0.03f), scalp, spec, seed, layer, neckY, out, idx)
        }
        // Collision: hair lies ON her and ON her clothes, never through them. Growth already steers
        // round the head, face and shoulders; this catches everything else (a curl swinging into the
        // chest, a ponytail against a jacket collar).
        val vertices = out.toArray()
        val layers = clothes.map { Collider(it.vertices, it.vertices, it.vertexCount, GarmentBuilder.FLOATS, 0, 3) to CLOTH_GAP }
        Collider.settle(vertices, FLOATS, layers, body.collider to SKIN_GAP)
        return Mesh(vertices, idx.toArray())
    }

    /**
     * Where the scan's own fused hair goes while a grown style is worn: hair at head height is folded
     * onto a shell just inside the grown hair's roots; hair below the neck is laid flat onto the body
     * at its height (where the renderer paints it as skin, under any clothes). The vertex shader does
     * exactly this; it lives here too so previews and tests see what the phone draws.
     */
    fun fold(body: ScanBody, x: Float, y: Float, z: Float, out: FloatArray) {
        val scalp = Scalp(body)
        // Below the jaw the only surface the scan has beside the neck IS hair, so hair there becomes
        // the neck: it wraps onto the body's cross-section (and is painted as skin). Folding it up
        // into the head instead left a hole where her neck should be.
        val jawY = body.landmark("chin")[1] + 0.02f
        if (y > jawY) {
            val dx = (x - scalp.cx) / scalp.rx
            val dy = (y - scalp.cy) / scalp.ry
            val dz = (z - scalp.cz) / scalp.rz
            val r = sqrt(dx * dx + dy * dy + dz * dz).takeIf { it > 1e-4f } ?: 1f
            val k = min(1f, 0.93f / r)
            out[0] = scalp.cx + dx * k * scalp.rx; out[1] = scalp.cy + dy * k * scalp.ry; out[2] = scalp.cz + dz * k * scalp.rz
        } else {
            val section = body.sectionAt(y)
            val cz = (section[3] + section[4]) / 2f
            val rz = (section[3] - section[4]) / 2f
            val half = max(section[2], 0.04f)
            val ex = (x - section[1]) / half
            val ez = (z - cz) / max(rz, 0.03f)
            val r = sqrt(ex * ex + ez * ez).takeIf { it > 1e-4f } ?: 1f
            val k = min(1f, 0.99f / r)
            out[0] = section[1] + ex * k * half; out[1] = y; out[2] = cz + ez * k * rz
        }
    }

    /** The scalp ellipsoid as (cx, cy, cz, rx, ry, rz), for the renderer's fold. */
    fun scalpOf(body: ScanBody): FloatArray = Scalp(body).let { floatArrayOf(it.cx, it.cy, it.cz, it.rx, it.ry, it.rz) }

    private fun gathers(form: HairForm, dy: Float): Boolean = when (form) {
        HairForm.PONYTAIL_HIGH, HairForm.PONYTAIL_LOW, HairForm.BUN_TOP, HairForm.BUN_LOW, HairForm.SPACE_BUNS,
        HairForm.BRAID, HairForm.TWIN_BRAIDS, HairForm.CHIGNON -> true
        HairForm.HALF_UP -> dy > 0.25f
        else -> false
    }

    // ── Roots ──────────────────────────────────────────────────────────────────

    private fun sampleRoot(scalp: Scalp, random: java.util.Random, spec: HairStyleSpec): Triple<Float, Float, Float>? {
        repeat(12) {
            // Uniform on the sphere, then kept if it is scalp.
            val y = random.nextFloat() * 2f - 1f
            val a = random.nextFloat() * 2f * PI.toFloat()
            val r = sqrt(1f - y * y)
            val x = r * cos(a)
            val z = r * sin(a)
            val face = z > 0.25f && y < scalp.hairlineY + 0.12f * (1f - abs(x))
            val belowEars = y < -0.2f && z > -0.25f
            val nape = y < -0.62f
            val sideburn = abs(x) > 0.82f && y < -0.05f && z > 0.0f
            if (!face && !belowEars && !nape && !sideburn) {
                // Afros and pixies need roots right down to the hairline; others thin out at the edge.
                if (spec.form != HairForm.AFRO && y < -0.4f && random.nextFloat() < 0.5f) return@repeat
                return Triple(x, y, z)
            }
        }
        return null
    }

    // ── Loose hair ─────────────────────────────────────────────────────────────

    private fun growLoose(
        scalp: Scalp, body: ScanBody, spec: HairStyleSpec, root: FloatArray, dx: Float, dy: Float, dz: Float,
        random: java.util.Random, neckY: Float, shoulderY: Float,
    ): List<FloatArray> {
        val partX = spec.part * 0.55f
        val side = if (dx >= partX) 1f else -1f
        var length = spec.length * (1f - spec.layers * 0.55f * random.nextFloat())
        if (spec.form == HairForm.BOB) {
            // A bob ends at a line: chin for a short bob, lower for a lob, slightly longer at the front.
            val endY = scalp.cy - spec.length * 0.9f + dz * 0.02f
            length = max(0.04f, root[1] - endY + 0.06f)
        }
        val pixie = spec.form == HairForm.PIXIE
        if (pixie) length = spec.length * (0.6f + 0.6f * random.nextFloat()) * (if (dy < 0f) 0.6f else 1f)

        val steps = max(6, min(30, (length / 0.02f).toInt()))
        val step = length / steps
        val p = root.copyOf()
        // The scalp normal at the root, and a starting direction ALONG the scalp: away from the part
        // on top, straight down at the back and sides. Hair leaves the head lying on it, not sticking
        // out of it -- which is what made long hair fan out sideways at shoulder height.
        val n = normalise(floatArrayOf(dx / scalp.rx, dy / scalp.ry, dz / scalp.rz))
        val top = dy > 0.35f
        val desired = normalise(floatArrayOf(
            (if (top) side * (if (dz > 0.15f) 1.5f else 0.8f) else n[0] * 0.15f) + (random.nextFloat() - 0.5f) * 0.1f,
            -1f,
            if (dz > 0.2f && !pixie) -0.35f else -0.05f,
        ))
        val along = dot(desired, n)
        var v = normalise(floatArrayOf(desired[0] - n[0] * along, desired[1] - n[1] * along, desired[2] - n[2] * along))
        val points = ArrayList<FloatArray>(steps + 1)
        points += p.copyOf()
        val margin = 0.006f + spec.volume
        val gravity = if (pixie) 0.18f else 0.6f
        for (i in 1..steps) {
            v = normalise(floatArrayOf(v[0], v[1] - gravity, v[2]))
            val previous = p.copyOf()
            p[0] += v[0] * step; p[1] += v[1] * step; p[2] += v[2] * step
            scalp.pushOut(p, margin * (0.5f + 0.5f * i / steps))
            avoidFace(scalp, p)
            if (p[1] < neckY + 0.04f) pushOffBody(body, p, spec.volume * 0.5f + 0.012f, shoulderY)
            // A bob curves under at its ends.
            if (spec.form == HairForm.BOB && i > steps * 0.8f) {
                p[0] += (scalp.cx - p[0]) * 0.03f
                p[2] += (scalp.cz - p[2]) * 0.03f
            }
            // Follow the surface it was pushed along, rather than keep driving into it.
            v = normalise(floatArrayOf(p[0] - previous[0], p[1] - previous[1], p[2] - previous[2]))
            points += p.copyOf()
            if (p[1] < 0.75f) break
        }
        return shape(points, spec, random)
    }

    /**
     * Hair falls around the face, not over it: anything that drifts into the space in front of the
     * face is moved sideways, to the side of the face it is already on.
     */
    private fun avoidFace(scalp: Scalp, p: FloatArray) {
        val fx = scalp.cx
        val fy = scalp.mid[1] - 0.03f
        val fz = scalp.mid[2] - 0.01f
        // Her whole face, temple to temple and brow to chin, plus a little air.
        val rx = 0.092f; val ry = 0.118f; val rz = 0.11f
        val ex = (p[0] - fx) / rx
        val ey = (p[1] - fy) / ry
        val ez = (p[2] - fz) / rz
        val r = ex * ex + ey * ey + ez * ez
        if (r < 1f && p[2] > scalp.cz) {
            val needed = sqrt(max(0f, 1f - ey * ey - ez * ez))
            p[0] = fx + (if (ex >= 0f) 1f else -1f) * needed * rx
        }
    }

    private fun normalise(v: FloatArray): FloatArray {
        val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).takeIf { it > 1e-6f } ?: return floatArrayOf(0f, -1f, 0f)
        return floatArrayOf(v[0] / n, v[1] / n, v[2] / n)
    }

    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    /** Keeps a strand outside the neck, shoulders and upper body, using the scan's cross-sections. */
    private fun pushOffBody(body: ScanBody, p: FloatArray, margin: Float, shoulderY: Float) {
        val section = body.sectionAt(p[1])
        val half = section[2] + margin
        val front = section[3] + margin
        val back = section[4] - margin
        val cz = (front + back) / 2f
        val rz = (front - back) / 2f
        val dx = (p[0] - section[1]) / half
        val dz = (p[2] - cz) / rz
        val r = sqrt(dx * dx + dz * dz)
        if (r >= 1f || r <= 1e-4f) return
        if (abs(dx) > 0.45f && p[1] < shoulderY + 0.05f) {
            // Over a shoulder: hair rests on it and slides off to the front or the back, never
            // sideways off the end of it.
            val toZ = sqrt(max(0f, 1f - dx * dx))
            p[2] = cz + (if (dz >= -0.15f) 1f else -1f) * toZ * rz
        } else {
            p[0] = section[1] + dx / r * half
            p[2] = cz + dz / r * rz
        }
    }

    // ── Bangs ──────────────────────────────────────────────────────────────────

    private fun growBang(scalp: Scalp, spec: HairStyleSpec, root: FloatArray, dx: Float, random: java.util.Random): List<FloatArray> {
        val browY = (scalp.eyeL[1] + scalp.eyeR[1]) / 2f + 0.028f
        val endY = when (spec.bangs) { 5 -> browY + 0.035f; 4 -> browY - 0.004f + random.nextFloat() * 0.02f; else -> browY }
        val sideways = when (spec.bangs) {
            2 -> 0.06f                                  // swept to one side
            3 -> if (dx >= 0f) 0.05f else -0.05f        // curtain: parted in the middle
            else -> 0f
        }
        val p = root.copyOf()
        val points = arrayListOf(p.copyOf())
        val steps = 8
        val forward = scalp.cz + scalp.rz + 0.008f
        for (i in 1..steps) {
            val t = i / steps.toFloat()
            p[1] = root[1] + (endY - root[1]) * t
            p[0] = root[0] + sideways * t * t
            // Lies over the forehead: as far forward as the forehead plus the bang's thickness.
            p[2] = max(p[2], forward - 0.02f * (1f - t))
            scalp.pushOut(p, 0.006f)
            points += p.copyOf()
        }
        return points
    }

    // ── Afro ───────────────────────────────────────────────────────────────────

    private fun growAfro(scalp: Scalp, spec: HairStyleSpec, dx: Float, dy: Float, dz: Float, random: java.util.Random): List<FloatArray> {
        val reach = spec.volume + spec.length * 0.35f
        val points = ArrayList<FloatArray>()
        val steps = 8
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val r = t * reach * (0.85f + 0.3f * random.nextFloat())
            val coil = spec.curl * 0.01f * t
            val a = t * 18f + random.nextFloat()
            points += scalp.point(dx, dy * 0.95f + 0.05f, dz, r).also {
                it[0] += cos(a) * coil; it[2] += sin(a) * coil
            }
        }
        return points
    }

    // ── Updos ──────────────────────────────────────────────────────────────────

    private fun gatherPoint(scalp: Scalp, spec: HairStyleSpec, dx: Float): FloatArray = when (spec.form) {
        HairForm.PONYTAIL_HIGH, HairForm.BUN_TOP -> scalp.point(0f, 0.72f, -0.69f, 0.004f)
        HairForm.PONYTAIL_LOW, HairForm.BUN_LOW, HairForm.CHIGNON -> scalp.point(0f, -0.45f, -0.89f, 0.004f)
        HairForm.SPACE_BUNS -> scalp.point(if (dx >= 0) 0.62f else -0.62f, 0.7f, -0.2f, 0.004f)
        HairForm.TWIN_BRAIDS -> scalp.point(if (dx >= 0) 0.75f else -0.75f, -0.45f, -0.45f, 0.004f)
        HairForm.HALF_UP -> scalp.point(0f, 0.25f, -0.97f, 0.004f)
        else -> scalp.point(0f, -0.35f, -0.94f, 0.004f)      // single braid
    }

    private fun growGathered(
        scalp: Scalp, body: ScanBody, spec: HairStyleSpec, root: FloatArray, dx: Float,
        random: java.util.Random, s: Int,
    ): List<FloatArray> {
        val g = gatherPoint(scalp, spec, dx)
        val points = ArrayList<FloatArray>()
        // Along the scalp to the gather point, pulled tight against the head.
        val steps = 10
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val p = floatArrayOf(root[0] + (g[0] - root[0]) * t, root[1] + (g[1] - root[1]) * t, root[2] + (g[2] - root[2]) * t)
            scalp.pushOut(p, 0.004f + 0.003f * spec.volume / 0.03f)
            points += p
        }
        val gathered = points.last().copyOf()
        val spread = 0.022f
        val a = random.nextFloat() * 2f * PI.toFloat()
        val rr = spread * sqrt(random.nextFloat())
        val tailRoot = floatArrayOf(gathered[0] + cos(a) * rr, gathered[1] + sin(a) * rr, gathered[2] - 0.004f)
        when (spec.form) {
            HairForm.BUN_TOP, HairForm.BUN_LOW, HairForm.CHIGNON, HairForm.SPACE_BUNS -> {
                // Wound round the gather point: a small dome of coils.
                val bunR = if (spec.form == HairForm.SPACE_BUNS) 0.028f else 0.04f
                val out = outwardFrom(scalp, gathered)
                val turns = 1.5f + random.nextFloat() * 1.5f
                val phase = random.nextFloat() * 2f * PI.toFloat()
                val tilt = random.nextFloat() * 0.8f + 0.2f
                val (u, w) = basis(out)
                for (i in 1..16) {
                    val t = i / 16f
                    val ang = phase + t * turns * 2f * PI.toFloat()
                    val radius = bunR * (0.4f + 0.6f * sin(t * PI.toFloat()))
                    val lift = bunR * tilt * sin(t * PI.toFloat())
                    points += floatArrayOf(
                        gathered[0] + (u[0] * cos(ang) + w[0] * sin(ang)) * radius + out[0] * lift,
                        gathered[1] + (u[1] * cos(ang) + w[1] * sin(ang)) * radius + out[1] * lift,
                        gathered[2] + (u[2] * cos(ang) + w[2] * sin(ang)) * radius + out[2] * lift,
                    )
                }
            }
            HairForm.HALF_UP, HairForm.PONYTAIL_HIGH, HairForm.PONYTAIL_LOW -> {
                val tail = growTail(scalp, body, spec, tailRoot, random, braid = false, s = s)
                points += tail
            }
            else -> points += growTail(scalp, body, spec, tailRoot, random, braid = true, s = s)
        }
        return points
    }

    private fun growTail(scalp: Scalp, body: ScanBody, spec: HairStyleSpec, root: FloatArray, random: java.util.Random, braid: Boolean, s: Int): List<FloatArray> {
        val length = spec.length * (1f - spec.layers * 0.4f * random.nextFloat())
        val steps = max(8, (length / 0.025f).toInt())
        val step = length / steps
        val p = root.copyOf()
        var vx = 0f
        var vy = 0.3f
        var vz = -0.9f
        val out = ArrayList<FloatArray>()
        val strandOfThree = s % 3
        for (i in 1..steps) {
            vy -= 0.4f
            val n = sqrt(vx * vx + vy * vy + vz * vz)
            vx /= n; vy /= n; vz /= n
            p[0] += vx * step; p[1] += vy * step; p[2] += vz * step
            scalp.pushOut(p, 0.012f)
            pushOffBody(body, p, 0.02f, body.landmark("shoulder_l")[1])
            val q = p.copyOf()
            if (braid) {
                // Three bundles crossing over each other: each follows a figure-of-eight, phase-shifted.
                val t = i * step / 0.045f * 2f * PI.toFloat() + strandOfThree * 2f * PI.toFloat() / 3f
                val taper = 1f - 0.5f * i / steps
                q[0] += sin(t) * 0.02f * taper
                q[2] += sin(2f * t) * 0.009f * taper
            }
            out += q
        }
        return if (braid) out else shape(out, spec, random)
    }

    /**
     * The finished strand -- waves and curls included -- walked again from its root, in steps of at
     * most [WALK_STEP], each pushed back out of her skin. The collider only sees skin within about
     * two cells of a point (see [Collider]), so a 2 cm growth step or a curl could leave a point deep
     * inside a breast where nothing finds it; a 3 mm step from a point already outside never can.
     * Each segment keeps its own direction and length, so the strand slides over her chest instead of
     * through it, at every cup size. Above [fromY] (the head, guarded by the scalp) nothing is checked.
     */
    private fun keepOutside(points: List<FloatArray>, skin: Collider, fromY: Float): List<FloatArray> {
        if (points.none { it[1] < fromY }) return points
        val out = ArrayList<FloatArray>(points.size)
        val cur = points[0].copyOf()
        out += cur.copyOf()
        val n = FloatArray(3)
        for (i in 1 until points.size) {
            val a = points[i - 1]; val b = points[i]
            val sx = b[0] - a[0]; val sy = b[1] - a[1]; val sz = b[2] - a[2]
            val len = sqrt(sx * sx + sy * sy + sz * sz)
            val sub = max(1, kotlin.math.ceil(len / WALK_STEP).toInt())
            for (k in 0 until sub) {
                cur[0] += sx / sub; cur[1] += sy / sub; cur[2] += sz / sub
                if (cur[1] >= fromY) continue
                val d = skin.signedDistance(cur[0], cur[1], cur[2], n)
                if (d < WALK_GAP) {
                    val push = WALK_GAP - d
                    cur[0] += n[0] * push; cur[1] += n[1] * push; cur[2] += n[2] * push
                }
            }
            out += cur.copyOf()
        }
        return out
    }

    /** The re-walk's step, and how far off the skin it keeps a strand's centre (half a ribbon plus [SKIN_GAP]). */
    private const val WALK_STEP = 0.003f
    private const val WALK_GAP = 0.008f

    // ── Waves, curls, ribbons ──────────────────────────────────────────────────

    /** Adds waves (a sine across the strand) and curls (a helix round it), growing towards the tip. */
    private fun shape(points: List<FloatArray>, spec: HairStyleSpec, random: java.util.Random): List<FloatArray> {
        if (spec.wave <= 0.01f && spec.curl <= 0.01f) return points
        val phase = random.nextFloat() * 2f * PI.toFloat()
        val out = ArrayList<FloatArray>(points.size)
        var along = 0f
        for (i in points.indices) {
            val p = points[i]
            if (i > 0) along += dist(points[i - 1], p)
            val t = along
            val grow = min(1f, i / max(1f, points.size * 0.35f))
            val tangent = tangentAt(points, i)
            val (u, w) = basis(tangent)
            val waveAmp = spec.wave * 0.014f * grow
            val wave = sin(t / (0.055f + 0.03f * (1f - spec.wave)) * 2f * PI.toFloat() + phase) * waveAmp
            val curlR = spec.curl * 0.011f * grow
            val curlA = t / (0.018f + 0.04f * (1f - spec.curl)) * 2f * PI.toFloat() + phase
            out += floatArrayOf(
                p[0] + u[0] * wave + (u[0] * cos(curlA) + w[0] * sin(curlA)) * curlR,
                p[1] + u[1] * wave + (u[1] * cos(curlA) + w[1] * sin(curlA)) * curlR,
                p[2] + u[2] * wave + (u[2] * cos(curlA) + w[2] * sin(curlA)) * curlR,
            )
        }
        return out
    }

    /**
     * One hair card along [points]: a ribbon whose width tapers to its tip, on [layer] (0 base, 1 middle, 2 top) --
     * wider and flatter to the scalp below, narrower and lifted off it above. The layer rides in the seed's whole part
     * (the shader paints more, finer strands across a wide card and shades the layers beneath darker).
     */
    private fun ribbon(points: List<FloatArray>, scalp: Scalp, spec: HairStyleSpec, seed: Float, layer: Int, neckY: Float,
                       out: GarmentBuilder.FloatArrayBuilder, idx: GarmentBuilder.IntArrayBuilder) {
        val base = out.size / FLOATS
        val kind = when { spec.curl > 0.5f -> 1.15f; spec.form == HairForm.PIXIE -> 0.75f; else -> 1f }
        val baseWidth = kind * when (layer) { 0 -> 0.024f; 1 -> 0.015f; else -> 0.0095f }
        val lift = when (layer) { 0 -> 0f; 1 -> 0.004f; else -> 0.008f } + spec.volume * 0.35f * layer
        val layerSeed = layer + seed.coerceIn(0f, 0.999f)
        for (i in points.indices) {
            val p = points[i]
            val t = tangentAt(points, i)
            val outward = outwardFrom(scalp, p)
            var sx = t[1] * outward[2] - t[2] * outward[1]
            var sy = t[2] * outward[0] - t[0] * outward[2]
            var sz = t[0] * outward[1] - t[1] * outward[0]
            val sl = sqrt(sx * sx + sy * sy + sz * sz).takeIf { it > 1e-5f } ?: 1f
            sx /= sl; sy /= sl; sz /= sl
            // The face normal: across x along, pointing away from the head.
            var nx = sy * t[2] - sz * t[1]
            var ny = sz * t[0] - sx * t[2]
            var nz = sx * t[1] - sy * t[0]
            if (nx * outward[0] + ny * outward[1] + nz * outward[2] < 0f) { nx = -nx; ny = -ny; nz = -nz }
            val along = i / (points.size - 1f)
            val w = baseWidth * (1f - 0.75f * along * along) / 2f
            // Lifted off the head, most at the root, settling as the lock falls (and none once it is below the neck,
            // where it lies on her and her clothes).
            val up = if (p[1] > neckY) lift * (1f - 0.6f * along) else 0f
            val px = p[0] + outward[0] * up; val py = p[1] + outward[1] * up; val pz = p[2] + outward[2] * up
            out.add(px - sx * w, py - sy * w, pz - sz * w, t[0], t[1], t[2], nx, ny, nz, along, layerSeed)
            out.add(px + sx * w, py + sy * w, pz + sz * w, t[0], t[1], t[2], nx, ny, nz, along, layerSeed)
        }
        for (i in 0 until points.size - 1) {
            val a = base + i * 2
            idx.add(a); idx.add(a + 2); idx.add(a + 1)
            idx.add(a + 1); idx.add(a + 2); idx.add(a + 3)
        }
    }

    private fun outwardFrom(scalp: Scalp, p: FloatArray): FloatArray {
        // Below the head, "outward" is away from the body's centre line rather than the head's.
        val cy = if (p[1] < scalp.cy - scalp.ry * 0.6f) p[1] else scalp.cy
        val dx = p[0] - scalp.cx
        val dy = p[1] - cy
        val dz = p[2] - scalp.cz
        val n = sqrt(dx * dx + dy * dy + dz * dz).takeIf { it > 1e-5f } ?: 1f
        return floatArrayOf(dx / n, dy / n, dz / n)
    }

    private fun tangentAt(points: List<FloatArray>, i: Int): FloatArray {
        val a = points[max(0, i - 1)]
        val b = points[min(points.size - 1, i + 1)]
        val dx = b[0] - a[0]; val dy = b[1] - a[1]; val dz = b[2] - a[2]
        val n = sqrt(dx * dx + dy * dy + dz * dz).takeIf { it > 1e-6f } ?: return floatArrayOf(0f, -1f, 0f)
        return floatArrayOf(dx / n, dy / n, dz / n)
    }

    /** Two unit vectors perpendicular to [t] and each other. */
    private fun basis(t: FloatArray): Pair<FloatArray, FloatArray> {
        val ref = if (abs(t[1]) < 0.9f) floatArrayOf(0f, 1f, 0f) else floatArrayOf(1f, 0f, 0f)
        var ux = t[1] * ref[2] - t[2] * ref[1]
        var uy = t[2] * ref[0] - t[0] * ref[2]
        var uz = t[0] * ref[1] - t[1] * ref[0]
        val n = sqrt(ux * ux + uy * uy + uz * uz)
        ux /= n; uy /= n; uz /= n
        val w = floatArrayOf(t[1] * uz - t[2] * uy, t[2] * ux - t[0] * uz, t[0] * uy - t[1] * ux)
        return floatArrayOf(ux, uy, uz) to w
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        val dx = a[0] - b[0]; val dy = a[1] - b[1]; val dz = a[2] - b[2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
