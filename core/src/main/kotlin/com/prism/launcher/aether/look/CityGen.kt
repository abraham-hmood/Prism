package com.prism.launcher.aether.look

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The city Aether stands in: an infinite Manhattan-like grid, generated chunk by chunk, the same everywhere for the same
 * seed. The phone's port of `tools/aether/city/city_gen.py` (the Blender generator the city's modules come from).
 *
 * The plan is a grid of chunks [CHUNK_X] x [CHUNK_Y] metres: each chunk is one block with an avenue (north-south) along
 * its x edges and a cross street along its y edges, half of each road belonging to each neighbour so chunks tile. Inside:
 *  * the ground -- asphalt carriageways, sidewalks raised on 15 cm granite curbs, lane lines, a green bike lane,
 *    crosswalks and stop bars, tar-sealed cracks -- as one mesh;
 *  * buildings on lots round the block's edge, each an archetype (a limestone tower stepping back in setbacks with a
 *    water tank on its roof, a glass curtain-wall tower, a brick walk-up, now and then a wedge-shaped corner building),
 *    their street faces tiled with facade modules floor by floor -- shopfronts at street level, quoins at the corners,
 *    a cornice at every roofline -- round a core that closes them;
 *  * street furniture and traffic: signals and signs at the corners, lamps, trees, planters, bins, hydrants, racks,
 *    bollards along the sidewalks, manholes and drains in the road. No cars.
 *
 * Every repeated piece is an instance of one of the modules modelled in Blender ([MODULES], exported to
 * assets/3dmodels/city/modules.bin): (module, position, rotation about y, scale, a per-instance random). The renderer
 * draws them instanced, with levels of detail by distance.
 *
 * Space: the plan is (px, py) metres, py north; the app's space is x, y up, z towards the camera, with Aether at the
 * origin standing on the avenue sidewalk at plan point [HOME] facing south: app (x, y, z) = (px - HOME.x, height,
 * HOME.y - py).
 */
object CityGen {

    const val CHUNK_X = 190f
    const val CHUNK_Y = 82f
    const val AVENUE = 18f
    const val AVE_WALK = 6f
    const val STREET = 11f
    const val ST_WALK = 4.6f
    const val CURB_H = 0.15f

    /** Where she stands in the plan: on the east sidewalk of the avenue at x = 0, a little north of the corner. */
    val HOME = floatArrayOf(AVENUE / 2 + 3.2f, 30f)

    /** Module names in the exported library's order (city_lib.build). */
    val MODULES = listOf(
        "stone_bay", "stone_bay_arched", "brick_bay", "glass_bay", "glass_bay_tall_spandrel", "storefront", "cornice", "quoin",
        "blank_stone", "hvac", "water_tower", "scaffold_shed", "streetlight", "traffic_light", "planter", "bollard", "hydrant",
        "trash_can", "bike_rack", "sign_pole", "street_tree", "car", "taxi", "suv", "manhole", "drain", "storefront_b",
        "stone_bay_b", "glass_bay_b",
    )
    private val MOD = MODULES.withIndex().associate { (i, n) -> n to i }

    /** Material ids in the exported table's order (city_export.material_table); checked against modules.json by a test. */
    object Mat {
        const val BRICK = 3; const val CONCRETE = 4; const val SIDEWALK = 5; const val ASPHALT = 7; const val ASPHALT_PATCH = 8
        const val CURB = 9; const val MULLION = 15; const val PAINT_WHITE = 18; const val BIKE_GREEN = 20; const val BLACK_METAL = 22

        /** The names behind those ids, in table order up to the last one used. */
        val NAMES = mapOf(BRICK to "CITY_Brick", CONCRETE to "CITY_Concrete", SIDEWALK to "CITY_Sidewalk", ASPHALT to "CITY_Asphalt",
            ASPHALT_PATCH to "CITY_AsphaltPatch", CURB to "CITY_Curb", MULLION to "CITY_Mullion", PAINT_WHITE to "CITY_PaintWhite",
            BIKE_GREEN to "CITY_BikeLane", BLACK_METAL to "CITY_BlackMetal")
    }

    /**
     * Facade modules seen from far off are one quad each, painted by the far-facade shader: (width, height, window
     * x0, x1, z0, z1 in module metres -- x0 < 0 for none -- wall material id, glass kind: 0 sash window, 1 curtain wall,
     * 2 shopfront). Keyed by module index.
     */
    val FAR = mapOf(
        0 to floatArrayOf(2.6f, 3.4f, 0.55f, 2.05f, 0.85f, 2.8f, 0f, 0f), 1 to floatArrayOf(2.6f, 3.4f, 0.55f, 2.05f, 0.85f, 2.8f, 0f, 0f),
        27 to floatArrayOf(2.6f, 3.4f, 0.55f, 2.05f, 0.85f, 2.8f, 0f, 0f), 2 to floatArrayOf(2.4f, 3.2f, 0.5f, 1.9f, 0.9f, 2.65f, 3f, 0f),
        3 to floatArrayOf(1.5f, 3.8f, 0.035f, 1.465f, 0.95f, 3.76f, 15f, 1f), 28 to floatArrayOf(1.5f, 3.8f, 0.035f, 1.465f, 0.95f, 3.76f, 15f, 1f),
        4 to floatArrayOf(1.5f, 3.8f, 0.035f, 1.465f, 1.1f, 3.76f, 15f, 1f), 5 to floatArrayOf(5.2f, 4.6f, 0.45f, 4.75f, 0.45f, 3.65f, 2f, 2f),
        26 to floatArrayOf(5.2f, 4.6f, 0.45f, 4.75f, 0.45f, 3.65f, 2f, 2f), 8 to floatArrayOf(2.6f, 3.4f, -1f, 0f, 0f, 0f, 0f, 0f),
        6 to floatArrayOf(2.6f, 1.1f, -1f, 0f, 0f, 0f, 1f, 0f), 7 to floatArrayOf(0.9f, 3.4f, -1f, 0f, 0f, 0f, 0f, 0f),
    )

    /** Facade modules' storey heights, for scaling quoins to other storeys. */
    const val STOREY = 3.4f

    /** Floats per vertex in the ground mesh and in modules.bin: position 3, normal 3, uv 2, material 1. */
    const val VERTEX_FLOATS = 9

    /** Floats per instance: module 1, position 3, rotation about y 1, scale 3, random 1. */
    const val INSTANCE_FLOATS = 9

    class Chunk(val cx: Int, val cy: Int, val ground: FloatArray, val groundIndices: IntArray, val instances: FloatArray) {
        val instanceCount: Int get() = instances.size / INSTANCE_FLOATS
    }

    /** Chunk coordinates holding plan point (px, py). */
    fun chunkOf(px: Float, py: Float): Pair<Int, Int> = floor(px / CHUNK_X).toInt() to floor(py / CHUNK_Y).toInt()

    /** The plan point under app point (x, z) when she has walked to [walkX], [walkZ] (app metres). */
    fun planOf(x: Float, z: Float): FloatArray = floatArrayOf(x + HOME[0], HOME[1] - z)

    /** Chunks whose nearest point is within [radius] metres of plan point (px, py), nearest first. */
    fun around(px: Float, py: Float, radius: Float): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (cx in floor((px - radius) / CHUNK_X).toInt()..floor((px + radius) / CHUNK_X).toInt())
            for (cy in floor((py - radius) / CHUNK_Y).toInt()..floor((py + radius) / CHUNK_Y).toInt()) {
                val dx = max(0f, max(cx * CHUNK_X - px, px - (cx + 1) * CHUNK_X))
                val dy = max(0f, max(cy * CHUNK_Y - py, py - (cy + 1) * CHUNK_Y))
                if (dx * dx + dy * dy <= radius * radius) out += cx to cy
            }
        return out.sortedBy { (a, b) -> hypot((a + 0.5f) * CHUNK_X - px, (b + 0.5f) * CHUNK_Y - py) }
    }

    /** Whether she can stand at plan point (px, py): roads and sidewalks, never inside a block's buildings. */
    fun walkable(px: Float, py: Float): Boolean {
        val lx = px - floor(px / CHUNK_X) * CHUNK_X
        val ly = py - floor(py / CHUNK_Y) * CHUNK_Y
        val ix = AVENUE / 2 + AVE_WALK - 0.5f
        val iy = STREET / 2 + ST_WALK - 0.5f
        return lx < ix || lx > CHUNK_X - ix || ly < iy || ly > CHUNK_Y - iy
    }

    // ── Building blocks ──────────────────────────────────────────────────────

    private class Out {
        val v = FloatList(); val i = IntList(); val inst = FloatList()

        fun vert(px: Float, py: Float, h: Float, nx: Float, ny: Float, nz: Float, mat: Int): Int {
            val id = v.size / VERTEX_FLOATS
            // Plan (px, py, height) -> app (x, y, z); a plan normal (nx, ny, up) likewise.
            v.add(px - HOME[0], h, HOME[1] - py, nx, nz, -ny, px, py, mat.toFloat())
            return id
        }

        fun quad(a: Int, b: Int, c: Int, d: Int) { i.add(a, b, c); i.add(a, c, d) }

        /** An axis-aligned box in the plan: its five visible faces (the bottom is never seen). */
        fun box(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, mat: Int) {
            fun face(p: List<FloatArray>, n: FloatArray) {
                val ids = p.map { vert(it[0], it[1], it[2], n[0], n[1], n[2], mat) }
                quad(ids[0], ids[1], ids[2], ids[3])
            }
            face(listOf(floatArrayOf(x0, y0, z1), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x0, y1, z1)), floatArrayOf(0f, 0f, 1f))
            face(listOf(floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y0, z1), floatArrayOf(x0, y0, z1)), floatArrayOf(0f, -1f, 0f))
            face(listOf(floatArrayOf(x1, y1, z0), floatArrayOf(x0, y1, z0), floatArrayOf(x0, y1, z1), floatArrayOf(x1, y1, z1)), floatArrayOf(0f, 1f, 0f))
            face(listOf(floatArrayOf(x1, y0, z0), floatArrayOf(x1, y1, z0), floatArrayOf(x1, y1, z1), floatArrayOf(x1, y0, z1)), floatArrayOf(1f, 0f, 0f))
            face(listOf(floatArrayOf(x0, y1, z0), floatArrayOf(x0, y0, z0), floatArrayOf(x0, y0, z1), floatArrayOf(x0, y1, z1)), floatArrayOf(-1f, 0f, 0f))
        }

        /** A vertical prism over a convex plan polygon (counter-clockwise): walls and a top. */
        fun prism(poly: List<FloatArray>, z0: Float, z1: Float, wall: Int, top: Int) {
            val n = poly.size
            for (k in 0 until n) {
                val a = poly[k]; val b = poly[(k + 1) % n]
                val ex = b[0] - a[0]; val ey = b[1] - a[1]
                val l = hypot(ex, ey).coerceAtLeast(1e-6f)
                val nx = ey / l; val ny = -ex / l
                quad(vert(a[0], a[1], z0, nx, ny, 0f, wall), vert(b[0], b[1], z0, nx, ny, 0f, wall), vert(b[0], b[1], z1, nx, ny, 0f, wall), vert(a[0], a[1], z1, nx, ny, 0f, wall))
            }
            val ids = poly.map { vert(it[0], it[1], z1, 0f, 0f, 1f, top) }
            for (k in 1 until n - 1) i.add(ids[0], ids[k], ids[k + 1])
        }

        /** An instance: plan position and rotation (radians, about up, counter-clockwise seen from above). */
        fun put(name: String, px: Float, py: Float, h: Float, rot: Float = 0f, sx: Float = 1f, sy: Float = 1f, sz: Float = 1f, rnd: Float) {
            // Blender module local (x along, y outward-negative, z up) is exported as app (x, y up, -y): scales map
            // (sx, sy, sz) -> app (sx, sz, sy); a turn about the plan's up is the same turn about the app's y.
            inst.add(MOD.getValue(name).toFloat(), px - HOME[0], h, HOME[1] - py, rot, sx, sz, sy, rnd)
        }
    }

    internal class FloatList {
        var a = FloatArray(4096); var size = 0
        fun add(vararg x: Float) {
            if (size + x.size > a.size) a = a.copyOf(max(a.size * 2, size + x.size))
            x.copyInto(a, size); size += x.size
        }
        fun toArray() = a.copyOf(size)
    }

    internal class IntList {
        var a = IntArray(4096); var size = 0
        fun add(vararg x: Int) {
            if (size + x.size > a.size) a = a.copyOf(max(a.size * 2, size + x.size))
            x.copyInto(a, size); size += x.size
        }
        fun toArray() = a.copyOf(size)
    }

    /** Chunk ([cx], [cy]) for [seed]. */
    fun chunk(cx: Int, cy: Int, seed: Long): Chunk {
        val out = Out()
        val r = java.util.Random(seed * 0x9E3779B97F4A7C15uL.toLong() xor (cx.toLong() * 0x632BE59BD9B4E019L) xor (cy.toLong() * 0x85EBCA77C2B2AE63uL.toLong()))
        val x0 = cx * CHUNK_X; val y0 = cy * CHUNK_Y
        streets(out, x0, y0, r)
        block(out, x0, y0, r, seed)
        props(out, x0, y0, r)
        return Chunk(cx, cy, out.v.toArray(), out.i.toArray(), out.inst.toArray())
    }

    private fun java.util.Random.uni(a: Float, b: Float) = a + nextFloat() * (b - a)

    private fun streets(o: Out, x0: Float, y0: Float, r: java.util.Random) {
        val ha = AVENUE / 2; val hs = STREET / 2
        val x1 = x0 + CHUNK_X; val y1 = y0 + CHUNK_Y
        o.box(x0, y0, -0.3f, x0 + ha, y1, 0f, Mat.ASPHALT)
        o.box(x1 - ha, y0, -0.3f, x1, y1, 0f, Mat.ASPHALT)
        o.box(x0 + ha, y0, -0.3f, x1 - ha, y0 + hs, 0f, Mat.ASPHALT_PATCH)
        o.box(x0 + ha, y1 - hs, -0.3f, x1 - ha, y1, 0f, Mat.ASPHALT_PATCH)
        val bx0 = x0 + ha; val bx1 = x1 - ha; val by0 = y0 + hs; val by1 = y1 - hs
        o.box(bx0 + 0.3f, by0 + 0.3f, -0.3f, bx1 - 0.3f, by1 - 0.3f, CURB_H, Mat.SIDEWALK)
        o.box(bx0, by0, -0.3f, bx1, by0 + 0.3f, CURB_H, Mat.CURB)
        o.box(bx0, by1 - 0.3f, -0.3f, bx1, by1, CURB_H, Mat.CURB)
        o.box(bx0, by0, -0.3f, bx0 + 0.3f, by1, CURB_H, Mat.CURB)
        o.box(bx1 - 0.3f, by0, -0.3f, bx1, by1, CURB_H, Mat.CURB)
        val z = 0.004f
        for (lane in floatArrayOf(3.3f, 6.6f)) {
            var yy = y0 + 2f
            while (yy < y1 - 2f) {
                if (yy - y0 > hs + 3.5f && yy - y0 < CHUNK_Y - hs - 3.5f) {
                    o.box(x0 + lane - 0.06f, yy, -0.01f, x0 + lane + 0.06f, yy + 3f, z, Mat.PAINT_WHITE)
                    o.box(x1 - lane - 0.06f, yy, -0.01f, x1 - lane + 0.06f, yy + 3f, z, Mat.PAINT_WHITE)
                }
                yy += 9f
            }
        }
        o.box(x1 - ha + 0.4f, by0 + 3f, -0.01f, x1 - ha + 2.2f, by1 - 3f, z, Mat.BIKE_GREEN)
        o.box(x1 - ha + 2.2f, by0 + 3f, -0.01f, x1 - ha + 2.35f, by1 - 3f, z + 0.001f, Mat.PAINT_WHITE)
        var xx = bx0 + 2f
        while (xx < bx1 - 2f) { o.box(xx, y0 - 0.05f, -0.01f, xx + 3f, y0 + 0.05f, z, Mat.PAINT_WHITE); xx += 6f }
        // Crosswalks: zebra bars across the avenue and the street at every corner.
        for (ex in floatArrayOf(x0, x1 - ha)) {
            var k = 0f
            while (k + 0.5f <= ha) {
                o.box(ex + 0.25f + k, by0 + 0.2f, -0.01f, ex + 0.75f + k, by0 + 3f, z, Mat.PAINT_WHITE)
                o.box(ex + 0.25f + k, by1 - 3f, -0.01f, ex + 0.75f + k, by1 - 0.2f, z, Mat.PAINT_WHITE)
                k += 1f
            }
        }
        for (ey in floatArrayOf(y0, y1 - hs)) {
            var k = 0f
            while (k + 0.5f <= hs) {
                o.box(bx0 + 0.2f, ey + 0.25f + k, -0.01f, bx0 + 3f, ey + 0.75f + k, z, Mat.PAINT_WHITE)
                o.box(bx1 - 3f, ey + 0.25f + k, -0.01f, bx1 - 0.2f, ey + 0.75f + k, z, Mat.PAINT_WHITE)
                k += 1f
            }
        }
        repeat(4) {
            o.put("manhole", x0 + r.uni(1f, ha - 1f), r.uni(y0 + 8f, y1 - 8f), 0f, r.uni(0f, 3.14f), rnd = r.nextFloat())
            o.put("manhole", r.uni(bx0 + 5f, bx1 - 5f), y0 + r.uni(1f, hs - 1f), 0f, r.uni(0f, 3.14f), rnd = r.nextFloat())
        }
        for (yy in floatArrayOf(by0 + 4f, by1 - 4f)) {
            o.put("drain", bx0 - 0.3f, yy, 0f, 1.5708f, rnd = r.nextFloat())
            o.put("drain", bx1 + 0.3f, yy, 0f, 1.5708f, rnd = r.nextFloat())
        }
        repeat(6) {
            val sx = x0 + r.uni(0.5f, ha - 0.5f); val sy = r.uni(y0, y1 - 6f)
            o.box(sx, sy, -0.01f, sx + 0.04f, sy + r.uni(1.5f, 5f), 0.002f, Mat.BLACK_METAL)
        }
    }

    private fun district(x: Float, y: Float, seed: Long): Float {
        val s = (seed % 10000) * 0.001f
        val v = 0.5f + 0.25f * sin(x * 0.0021f + s) * cos(y * 0.0034f - s) + 0.25f * sin(x * 0.0007f - y * 0.0011f + 2 * s)
        return v.coerceIn(0f, 1f)
    }

    private fun block(o: Out, x0: Float, y0: Float, r: java.util.Random, seed: Long) {
        val ha = AVENUE / 2; val hs = STREET / 2
        val bx0 = x0 + ha + AVE_WALK; val by0 = y0 + hs + ST_WALK
        val bx1 = x0 + CHUNK_X - ha - AVE_WALK; val by1 = y0 + CHUNK_Y - hs - ST_WALK
        val depth = (by1 - by0) / 2
        val lots = ArrayList<List<FloatArray>>()
        for (side in 0..1) {
            var x = bx0
            while (x < bx1 - 6f) {
                var w = min(r.uni(14f, 34f), bx1 - x)
                if (bx1 - (x + w) < 10f) w = bx1 - x
                lots += if (side == 0) listOf(floatArrayOf(x, by0), floatArrayOf(x + w, by0), floatArrayOf(x + w, by0 + depth), floatArrayOf(x, by0 + depth))
                else listOf(floatArrayOf(x + w, by1), floatArrayOf(x, by1), floatArrayOf(x, by1 - depth), floatArrayOf(x + w, by1 - depth))
                x += w
            }
        }
        if (r.nextFloat() < 0.3f && lots.isNotEmpty() && lots[0][1][0] - lots[0][0][0] > 16f) {
            val l = lots[0]
            // A wedge: the street corner cut on the diagonal.
            lots[0] = listOf(floatArrayOf(l[0][0] + 10f, l[0][1]), l[1], l[2], l[3], floatArrayOf(l[3][0], l[3][1] - 4f))
        }
        val bounds = floatArrayOf(bx0, by0, bx1, by1)
        for (poly in lots) {
            val cxp = poly.map { it[0] }.average().toFloat(); val cyp = poly.map { it[1] }.average().toFloat()
            val d = district(cxp, cyp, seed)
            val roll = r.nextFloat()
            val kind = when { roll < 0.15f + 0.6f * d -> 2; roll < 0.55f + 0.3f * d -> 0; else -> 1 }   // 0 stone, 1 brick, 2 glass
            building(o, poly, kind, r, d, bounds)
        }
    }

    private fun inset(poly: List<FloatArray>, d: Float): List<FloatArray> {
        if (d <= 0f) return poly
        val n = poly.size
        return List(n) { k ->
            val p0 = poly[(k - 1 + n) % n]; val p1 = poly[k]; val p2 = poly[(k + 1) % n]
            var e0x = p1[0] - p0[0]; var e0y = p1[1] - p0[1]; val l0 = hypot(e0x, e0y); e0x /= l0; e0y /= l0
            var e1x = p2[0] - p1[0]; var e1y = p2[1] - p1[1]; val l1 = hypot(e1x, e1y); e1x /= l1; e1y /= l1
            val n0x = -e0y; val n0y = e0x; val n1x = -e1y; val n1y = e1x
            var mx = n0x + n1x; var my = n0y + n1y
            val ml = hypot(mx, my)
            if (ml < 1e-6f) { mx = n0x; my = n0y } else { mx /= ml; my /= ml }
            val k2 = d / max(0.3f, mx * n0x + my * n0y)
            floatArrayOf(p1[0] + mx * k2, p1[1] + my * k2)
        }
    }

    private fun streetFacing(ax: Float, ay: Float, bx: Float, by: Float, bounds: FloatArray, tol: Float): Boolean {
        if (kotlin.math.abs(ax - bx) > 0.5f && kotlin.math.abs(ay - by) > 0.5f) return true
        val mx = (ax + bx) / 2; val my = (ay + by) / 2
        return minOf(kotlin.math.abs(mx - bounds[0]), kotlin.math.abs(mx - bounds[2]), kotlin.math.abs(my - bounds[1]), kotlin.math.abs(my - bounds[3])) < tol
    }

    private fun building(o: Out, poly: List<FloatArray>, kind: Int, r: java.util.Random, d: Float, bounds: FloatArray) {
        val base = CURB_H
        val storey = floatArrayOf(STOREY, 3.2f, 3.8f)[kind]
        val ground = 4.6f
        val floors = when (kind) { 0 -> 10 + r.nextInt(17) + (14 * d).toInt(); 1 -> 4 + r.nextInt(6); else -> 18 + r.nextInt(17) + (30 * d).toInt() }
        val bay = floatArrayOf(2.6f, 2.4f, 1.5f)[kind]
        val mods = when (kind) { 0 -> listOf("stone_bay", "stone_bay_b", "stone_bay"); 1 -> listOf("brick_bay"); else -> listOf("glass_bay", "glass_bay_b", "glass_bay_tall_spandrel") }
        val tiers = ArrayList<Triple<Int, Int, Float>>()
        if (kind != 1 && floors > 14) {
            val s1 = (floors * r.uni(0.55f, 0.7f)).toInt()
            if (floors > 30) { val s2 = (floors * 0.85f).toInt(); tiers += Triple(0, s1, 0f); tiers += Triple(s1, s2, 3f); tiers += Triple(s2, floors, 6f) }
            else { tiers += Triple(0, s1, 0f); tiers += Triple(s1, floors, 3f) }
        } else tiers += Triple(0, floors, 0f)
        for ((t, tier) in tiers.withIndex()) {
            val (f0, f1, ins) = tier
            val p = inset(poly, ins)
            val z0 = base + if (f0 == 0) ground else ground + f0 * storey
            val z1 = base + ground + f1 * storey
            val spanX = p.maxOf { it[0] } - p.minOf { it[0] }; val spanY = p.maxOf { it[1] } - p.minOf { it[1] }
            // Party walls and the sides nobody tiled: brick, or a glass tower's dark core.
            o.prism(inset(p, if (min(spanX, spanY) > 10f) 3.6f else 1f), if (t == 0) base else z0, z1, if (kind == 2) Mat.MULLION else Mat.BRICK, Mat.CONCRETE)
            for (k in p.indices) {
                val a = p[k]; val b = p[(k + 1) % p.size]
                val ex = b[0] - a[0]; val ey = b[1] - a[1]
                val l = hypot(ex, ey)
                if (l < 3f || !streetFacing(a[0], a[1], b[0], b[1], bounds, ins + 0.6f)) continue
                val ang = atan2(ey, ex)
                val dx = ex / l; val dy = ey / l
                val q = if (kind != 2) 0.9f else 0f
                val span = l - 2 * q
                val n = max(1, round(span / bay).toInt())
                val sx = span / (n * bay)
                for (f in f0 until f1) {
                    val z = base + ground + f * storey
                    // floorMod: plan coordinates go negative west and south of the origin.
                    var name = mods[Math.floorMod(f + a[0].toInt(), mods.size)]
                    if (kind == 0 && f < 2) name = "stone_bay_arched"
                    for (i in 0 until n) o.put(name, a[0] + dx * (q + i * bay * sx), a[1] + dy * (q + i * bay * sx), z, ang, sx, rnd = r.nextFloat())
                    if (q > 0f) {
                        o.put("quoin", a[0], a[1], z, ang, 1f, 1f, storey / STOREY, rnd = r.nextFloat())
                        o.put("quoin", b[0] - dx * q, b[1] - dy * q, z, ang, 1f, 1f, storey / STOREY, rnd = r.nextFloat())
                    }
                }
                if (t == 0) {
                    val ns = max(1, round(l / 5.2f).toInt()); val ss = l / (ns * 5.2f)
                    for (i in 0 until ns) o.put(if (Math.floorMod(i + a[1].toInt(), 2) == 1) "storefront" else "storefront_b", a[0] + dx * i * 5.2f * ss, a[1] + dy * i * 5.2f * ss, base, ang, ss, rnd = r.nextFloat())
                }
                if (kind != 2) {
                    val nc = max(1, round(l / 2.6f).toInt()); val sc = l / (nc * 2.6f)
                    for (i in 0 until nc) o.put("cornice", a[0] + dx * i * 2.6f * sc, a[1] + dy * i * 2.6f * sc, z1, ang, sc, rnd = r.nextFloat())
                }
            }
            o.prism(p, z1 - 0.05f, z1 + 0.25f, Mat.CONCRETE, Mat.CONCRETE)
            if (t == tiers.size - 1) {
                val ccx = p.map { it[0] }.average().toFloat(); val ccy = p.map { it[1] }.average().toFloat()
                repeat(1 + r.nextInt(3)) { o.put("hvac", ccx + r.uni(-4f, 4f), ccy + r.uni(-3f, 3f), z1 + 0.25f, if (r.nextBoolean()) 0f else 1.5708f, rnd = r.nextFloat()) }
                if (kind != 2 && r.nextFloat() < 0.75f) o.put("water_tower", ccx + r.uni(-3f, 3f), ccy + r.uni(-2f, 2f), z1 + 0.25f, r.uni(0f, 3.14f), rnd = r.nextFloat())
            }
        }
        if (r.nextFloat() < 0.15f) {
            val a = poly[0]; val b = poly[1]
            val ex = b[0] - a[0]; val ey = b[1] - a[1]; val l = hypot(ex, ey)
            val ang = atan2(ey, ex)
            var k = 0f
            while (k + 6f <= l) { o.put("scaffold_shed", a[0] + ex / l * k, a[1] + ey / l * k, base, ang, rnd = r.nextFloat()); k += 6f }
        }
    }

    private fun props(o: Out, x0: Float, y0: Float, r: java.util.Random) {
        val ha = AVENUE / 2; val hs = STREET / 2
        val bx0 = x0 + ha; val by0 = y0 + hs; val bx1 = x0 + CHUNK_X - ha; val by1 = y0 + CHUNK_Y - hs
        val z = CURB_H
        val pi = Math.PI.toFloat()
        for ((px, py, ang) in listOf(Triple(bx0 + 0.8f, by0 + 0.8f, -pi / 2), Triple(bx1 - 0.8f, by0 + 0.8f, pi), Triple(bx1 - 0.8f, by1 - 0.8f, pi / 2), Triple(bx0 + 0.8f, by1 - 0.8f, 0f))) {
            o.put("traffic_light", px, py, z, ang, rnd = r.nextFloat())
            o.put("sign_pole", px + 0.6f * cos(ang + 1), py + 0.6f * sin(ang + 1), z, ang, rnd = r.nextFloat())
        }
        for ((side, xs, face) in listOf(Triple(0, bx0 + 0.7f, -pi / 2), Triple(1, bx1 - 0.7f, pi / 2))) {
            val inward = if (side == 0) 1f else -1f
            var yy = by0 + 8f
            var k = 0
            while (yy < by1 - 6f) {
                val roll = r.nextFloat()
                when {
                    k % 3 == 0 -> o.put("streetlight", xs, yy, z, face, rnd = r.nextFloat())
                    roll < 0.35f -> o.put("street_tree", xs + 0.6f * inward, yy, z, r.uni(0f, 6.28f), rnd = r.nextFloat())
                    roll < 0.6f -> { o.put("planter", xs + 0.9f * inward, yy, z, r.uni(0f, 6.28f), rnd = r.nextFloat()); o.put("planter", xs + 0.9f * inward, yy + 1.4f, z, r.uni(0f, 6.28f), rnd = r.nextFloat()) }
                    roll < 0.7f -> o.put("trash_can", xs + 0.5f * inward, yy, z, rnd = r.nextFloat())
                    roll < 0.78f -> o.put("hydrant", xs, yy, z, rnd = r.nextFloat())
                    roll < 0.88f -> o.put("bike_rack", xs + 1.2f * inward, yy, z, pi / 2, rnd = r.nextFloat())
                    else -> for (b in 0..2) o.put("bollard", xs, yy + b * 1.4f, z, rnd = r.nextFloat())
                }
                yy += r.uni(5f, 8f); k++
            }
        }
        for ((ys, face) in listOf(by0 + 0.7f to 0f, by1 - 0.7f to pi)) {
            var xx = bx0 + 10f
            var k = 0
            while (xx < bx1 - 10f) {
                if (k % 2 == 0) o.put("streetlight", xx, ys, z, face, rnd = r.nextFloat())
                else o.put("street_tree", xx, ys + if (face == 0f) 0.6f else -0.6f, z, r.uni(0f, 6.28f), rnd = r.nextFloat())
                xx += r.uni(14f, 20f); k++
            }
        }
        // No cars: the streets are hers to walk (the car modules stay in the library, unplaced).
    }

    /** Distance in metres from (px, py) to the nearest point of chunk (cx, cy). */
    fun distanceTo(cx: Int, cy: Int, px: Float, py: Float): Float {
        val dx = max(0f, max(cx * CHUNK_X - px, px - (cx + 1) * CHUNK_X))
        val dy = max(0f, max(cy * CHUNK_Y - py, py - (cy + 1) * CHUNK_Y))
        return sqrt(dx * dx + dy * dy)
    }
}
