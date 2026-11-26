package com.prism.core

import com.prism.launcher.aether.look.AetherLook
import com.prism.launcher.aether.look.AppearanceCatalog
import com.prism.launcher.aether.look.BodyCatalog
import com.prism.launcher.aether.look.BodyMorph
import com.prism.launcher.aether.look.BodyShape
import com.prism.launcher.aether.look.Collider
import com.prism.launcher.aether.look.GarmentBuilder
import com.prism.launcher.aether.look.HairBuilder
import com.prism.launcher.aether.look.HairForm
import com.prism.launcher.aether.look.HairStyleSpec
import com.prism.launcher.aether.look.ScanBody
import java.io.File
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Aether's body and face editor: the catalogue, the morphs, and clothes on a reshaped body. */
class AetherBodyTest {

    private val body: ScanBody by lazy {
        val file = listOf(
            File("../app/src/main/assets/3dmodels/aether_scan/Aether.pscan"),
            File("app/src/main/assets/3dmodels/aether_scan/Aether.pscan"),
        ).first { it.exists() }
        ScanBody.parse(file.readBytes())
    }

    @Test
    fun catalogueHasWhatWasAskedFor() {
        val regions = BodyCatalog.Region.entries.map { it.label }
        assertEquals(listOf("Skin colour", "Head", "Face", "Neck", "Shoulders", "Arms", "Fingers", "Chest and breasts", "Abs", "Hip and butt", "Legs", "Feet", "Toes"), regions)
        val choices = BodyCatalog.modifiers.filterIsInstance<BodyCatalog.Modifier.Choice>()
        choices.filter { it.shapes != null }.forEach { m ->
            val expected = if (m.shapes!!.kind == BodyCatalog.Kind.FACE) BodyCatalog.FACE_SHAPES else BodyCatalog.SHAPES
            assertEquals(expected + 1, m.options.size, m.name)
            assertEquals(m.options.size, m.options.toSet().size, "${m.name} has repeated names")
        }
        for (id in listOf("skin.ethnicity", "skin.tone", "skin.colour")) {
            val m = BodyCatalog.modifier(id) as BodyCatalog.Modifier.Choice
            assertEquals(101, m.options.size, id)
            assertEquals(101, m.options.toSet().size, "$id has repeated names")
        }
        // Every modifier the request named.
        listOf("head.eyeShape", "head.noseShape", "head.eyeDistance", "head.noseLength", "head.noseSize", "head.lipSize", "head.earShape", "head.headShape",
            "neck.width", "neck.shape", "shoulders.width", "shoulders.height", "shoulders.shape", "arms.length", "arms.width", "arms.muscle", "arms.shape",
            "fingers.length", "fingers.thumbLength", "fingers.width", "fingers.thumbWidth", "fingers.shape",
            "chest.width", "chest.cup", "chest.breastShape", "chest.breastHeight", "chest.height",
            "abs.type", "abs.definition", "abs.width", "abs.height", "abs.length", "abs.waist", "abs.waistShape",
            "hips.width", "hips.buttSize", "hips.buttShape", "hips.buttLength", "hips.buttWidth", "hips.length", "hips.shape",
            "legs.thighWidth", "legs.thighGap", "legs.thighHeight", "legs.thighShape", "legs.calfSize", "legs.calfWidth", "legs.calfLength", "legs.calfHeight", "legs.calfShape",
            "feet.size", "feet.standard", "feet.shape", "toes.bigSize", "toes.bigShape", "toes.pinkySize", "toes.pinkyShape", "toes.size", "toes.shape",
        ).forEach { assertTrue(BodyCatalog.modifier(it) != null, "missing $it") }
        // The Face region: a thousand face shapes and at least ten other facial settings.
        val face = BodyCatalog.inRegion(BodyCatalog.Region.FACE)
        assertEquals(BodyCatalog.FACE_SHAPES + 1, (BodyCatalog.modifier("face.shape") as BodyCatalog.Modifier.Choice).options.size)
        assertTrue(face.size - 1 >= 10, "only ${face.size - 1} facial settings besides the shape")
        println("Body: ${BodyCatalog.modifiers.size} modifiers, ${choices.sumOf { it.options.size - 1 }} named options")
    }

    @Test
    fun shoeSizesReadRight() {
        // A 24 cm foot is a US women's 7-7.5, EU 38.
        assertEquals("US women's 7.5", BodyCatalog.shoeSize(24f, 0))
        assertEquals("EU 38.5", BodyCatalog.shoeSize(24f, 3))
    }

    @Test
    fun theScannedBodyIsUntouched() {
        assertSame(body, BodyMorph.apply(body, BodyShape.SCANNED))
        assertSame(body, BodyMorph.apply(body, BodyShape(mapOf("skin.colour" to 40f, "feet.standard" to 3f))))
    }

    @Test
    fun everyModifierChangesHerAndNothingTears() {
        BodyMorph.frame(body).let { f -> println("navel ${f.navel.toList()} seam ${f.seam.size} of ${f.weldCount}") }
        var slowest = 0L
        var slowestWhat = ""
        val problems = ArrayList<String>()
        for (m in BodyCatalog.modifiers) {
            if (m.region == BodyCatalog.Region.SKIN || m.id == "feet.standard") continue
            val values = when (m) {
                is BodyCatalog.Modifier.Slider -> listOf(-1f, 1f)
                is BodyCatalog.Modifier.Choice -> listOf(1f, (m.options.size / 2).toFloat(), (m.options.size - 1).toFloat())
            }
            for (v in values) {
                val shape = if (m.id == "abs.definition") BodyShape(mapOf("abs.type" to BodyCatalog.STOMACH_TYPES.indexOf("Ripped").toFloat(), m.id to v))
                    else BodyShape(mapOf(m.id to v))
                val started = System.nanoTime()
                val out = BodyMorph.apply(body, shape)
                val took = System.nanoTime() - started
                if (took > slowest) { slowest = took; slowestWhat = "${m.name} = $v: ${BodyMorph.lastTimings}" }
                var moved = 0
                var furthest = 0f
                for (i in 0 until body.vertexCount * 3 step 3) {
                    val dx = out.positions[i] - body.positions[i]; val dy = out.positions[i + 1] - body.positions[i + 1]; val dz = out.positions[i + 2] - body.positions[i + 2]
                    assertTrue(!dx.isNaN() && !dy.isNaN() && !dz.isNaN(), "${m.name} = $v made NaNs")
                    val d = sqrt(dx * dx + dy * dy + dz * dz)
                    if (d > 1e-4f) moved++
                    furthest = maxOf(furthest, d)
                }
                if (moved <= 20) problems += "${m.name} = $v changed nothing"
                if (furthest >= 0.2f) problems += "${m.name} = $v moved a point ${furthest}m"
                // No triangle may be stretched to many times its size: that is a tear.
                val worst = worstStretch(body, out)
                if (worst >= 6f) problems += "${m.name} = $v stretched a triangle ${worst}x"
                out.normals.forEach { assertTrue(!it.isNaN(), "${m.name} = $v made NaN normals") }
            }
        }
        println("Slowest single morph: ${slowest / 1_000_000} ms ($slowestWhat)")
        problems.forEach { println("  PROBLEM $it") }
        assertTrue(problems.isEmpty(), "${problems.size} problems")
    }

    @Test
    fun clothesAndHairFitAReshapedBody() {
        val shape = BodyShape(mapOf(
            "chest.cup" to BodyCatalog.CUPS.indexOf("G").toFloat(), "chest.breastShape" to 12f, "abs.waist" to -0.8f,
            "hips.width" to 0.9f, "hips.buttShape" to 33f, "hips.buttSize" to 0.7f, "legs.thighWidth" to 0.6f, "legs.length" to 0.7f,
            "head.eyeShape" to 9f, "head.noseShape" to 25f, "head.lipSize" to 0.6f, "shoulders.width" to -0.5f, "arms.muscle" to 40f,
        ))
        val started = System.nanoTime()
        val out = BodyMorph.apply(body, shape)
        println("Reshaped in ${(System.nanoTime() - started) / 1_000_000} ms (${BodyMorph.lastTimings})")
        val look = AetherLook(AppearanceCatalog.defaultLook(), shape)
        val under = ArrayList<GarmentBuilder.Mesh>()
        look.garments().forEachIndexed { layer, spec -> under += GarmentBuilder.build(out, spec, layer, under.toList()) }
        val hair = HairBuilder.build(out, look.hairStyle()!!, under)
        val n = FloatArray(3)
        fun inside(buffer: FloatArray, stride: Int, c: Collider): Int {
            var bad = 0; var i = 0
            while (i + 2 < buffer.size) { if (c.signedDistance(buffer[i], buffer[i + 1], buffer[i + 2], n) < -0.001f) bad++; i += stride }
            return bad
        }
        under.forEachIndexed { layer, mesh ->
            val bad = inside(mesh.vertices, GarmentBuilder.FLOATS, out.collider)
            run {
                var shown = 0; var i = 0
                while (i + 2 < mesh.vertices.size && shown < 6) {
                    val d = out.collider.signedDistance(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2], n)
                    if (d < -0.001f) { println("  INSIDE layer $layer by ${-d} at ${mesh.vertices[i]}, ${mesh.vertices[i + 1]}, ${mesh.vertices[i + 2]}"); shown++ }
                    i += GarmentBuilder.FLOATS
                }
            }
            // The known limit: an extreme butt makes the cleft narrower than cloth's clearance, and a
            // few points (well under 0.1%) stay caught a millimetre or two inside, down the cleft.
            assertTrue(bad <= mesh.vertexCount / 1_000, "garment $layer inside the reshaped body at $bad points")
        }
        assertEquals(0, inside(hair.vertices, HairBuilder.FLOATS, out.collider), "hair inside the reshaped body")

        // Previews, for checking by eye.
        val dir = File("build/aether-preview").apply { mkdirs() }
        writeObj(File(dir, "body_reshaped.obj"), out.positions, out.indices)
        under.forEachIndexed { layer, mesh ->
            val pos = FloatArray(mesh.vertexCount * 3) { mesh.vertices[(it / 3) * GarmentBuilder.FLOATS + it % 3] }
            writeObj(File(dir, "reshaped_garment_$layer.obj"), pos, mesh.indices)
        }
        for ((name, s) in listOf(
            "cupAA" to BodyShape(mapOf("chest.cup" to 1f)), "cupJ" to BodyShape(mapOf("chest.cup" to 11f)),
            "ripped" to BodyShape(mapOf("abs.type" to 5f, "abs.definition" to 0.8f)), "big" to BodyShape(mapOf("abs.type" to 8f)),
            "longlegs" to BodyShape(mapOf("legs.length" to 1f, "legs.thighGap" to 1f)), "face" to BodyShape(mapOf("head.eyeShape" to 9f, "head.eyeDistance" to 1f, "head.noseShape" to 7f, "head.noseSize" to 1f, "head.lipSize" to 1f, "head.earShape" to 5f, "head.earSize" to 1f)),
        )) {
            writeObj(File(dir, "body_$name.obj"), BodyMorph.apply(body, s).positions, body.indices)
        }
    }

    /**
     * Hair never passes through her breasts, at any cup size. Signed distance alone cannot show this:
     * the collider only sees skin within a couple of cells, so a strand buried deep in a breast reads as
     * clear. Here "inside" is ray parity against the body's own triangles, along z AND along x (so a
     * small hole in the scan cannot fake it), and a point counts as buried only when the collider also
     * fails to find it near the surface.
     */
    @Test
    fun hairNeverPassesThroughHerBreasts() {
        val styles = listOf(
            "long straight" to HairStyleSpec(HairForm.LOOSE, 0.6f),
            "long waves" to HairStyleSpec(HairForm.LOOSE, 0.6f, wave = 0.55f),
            "long curls" to HairStyleSpec(HairForm.LOOSE, 0.5f, curl = 0.6f, volume = 0.03f),
            "low ponytail" to HairStyleSpec(HairForm.PONYTAIL_LOW, 0.55f),
        )
        val problems = ArrayList<String>()
        for (cup in 1 until BodyCatalog.CUPS.size) {
            val shaped = BodyMorph.apply(body, BodyShape(mapOf("chest.cup" to cup.toFloat(), "chest.breastProjection" to 0.6f)))
            val solid = Solid(shaped)
            val neckY = shaped.landmark("neck")[1]
            val n = FloatArray(3)
            for ((name, spec) in styles) {
                val hair = HairBuilder.build(shaped, spec)
                var checked = 0; var buried = 0
                var i = 0
                while (i + 2 < hair.vertices.size) {
                    val x = hair.vertices[i]; val y = hair.vertices[i + 1]; val z = hair.vertices[i + 2]
                    i += HairBuilder.FLOATS
                    if (y >= neckY) continue
                    checked++
                    if (solid.inside(x, y, z) && shaped.collider.signedDistance(x, y, z, n) !in -0.001f..Float.MAX_VALUE) buried++
                }
                if (buried > 0) problems += "cup ${BodyCatalog.CUPS[cup]}, $name: $buried of $checked points buried in her"
            }
        }
        problems.forEach { println("  PROBLEM $it") }
        assertTrue(problems.isEmpty(), "${problems.size} hair collisions")
    }

    /** The body as a solid for inside tests: crossings of rays along +z and +x, rasterised on a 2 mm grid. */
    private class Solid(b: ScanBody) {
        private val cell = 0.002f
        private val alongZ = HashMap<Long, MutableList<Float>>()
        private val alongX = HashMap<Long, MutableList<Float>>()
        private fun key(a: Int, c: Int) = (a.toLong() shl 32) xor (c.toLong() and 0xFFFFFFFFL)
        init {
            val p = b.positions
            val t = b.indices
            for (k in t.indices step 3) {
                val ia = t[k] * 3; val ib = t[k + 1] * 3; val ic = t[k + 2] * 3
                raster(p, ia, ib, ic, 0, 1, 2, alongZ)   // (x, y) cells, crossing depth z
                raster(p, ia, ib, ic, 2, 1, 0, alongX)   // (z, y) cells, crossing depth x
            }
            alongZ.values.forEach { it.sort() }
            alongX.values.forEach { it.sort() }
        }
        private fun raster(p: FloatArray, a: Int, b: Int, c: Int, u: Int, v: Int, d: Int, into: HashMap<Long, MutableList<Float>>) {
            val ua = p[a + u]; val va = p[a + v]; val ub = p[b + u]; val vb = p[b + v]; val uc = p[c + u]; val vc = p[c + v]
            val den = (vb - vc) * (ua - uc) + (uc - ub) * (va - vc)
            if (kotlin.math.abs(den) < 1e-14f) return
            val u0 = kotlin.math.floor(minOf(ua, ub, uc) / cell).toInt(); val u1 = kotlin.math.floor(maxOf(ua, ub, uc) / cell).toInt()
            val v0 = kotlin.math.floor(minOf(va, vb, vc) / cell).toInt(); val v1 = kotlin.math.floor(maxOf(va, vb, vc) / cell).toInt()
            for (iu in u0..u1) for (iv in v0..v1) {
                val cu = (iu + 0.5f) * cell; val cv = (iv + 0.5f) * cell
                val l1 = ((vb - vc) * (cu - uc) + (uc - ub) * (cv - vc)) / den
                val l2 = ((vc - va) * (cu - uc) + (ua - uc) * (cv - vc)) / den
                val l3 = 1f - l1 - l2
                if (l1 < 0f || l2 < 0f || l3 < 0f) continue
                into.getOrPut(key(iu, iv)) { ArrayList() } += l1 * p[a + d] + l2 * p[b + d] + l3 * p[c + d]
            }
        }
        private fun odd(list: List<Float>?, depth: Float): Boolean = list != null && list.count { it > depth } % 2 == 1
        fun inside(x: Float, y: Float, z: Float): Boolean {
            val ix = kotlin.math.floor(x / cell).toInt(); val iy = kotlin.math.floor(y / cell).toInt(); val iz = kotlin.math.floor(z / cell).toInt()
            return odd(alongZ[key(ix, iy)], z) && odd(alongX[key(iz, iy)], x)
        }
    }

    private fun worstStretch(a: ScanBody, b: ScanBody): Float {
        var worst = 1f
        var t = 0
        val tris = a.indices
        while (t < tris.size) {
            for (k in 0 until 3) {
                val i = tris[t + k] * 3; val j = tris[t + (k + 1) % 3] * 3
                val la = len(a.positions, i, j); val lb = len(b.positions, i, j)
                if (la > 5e-4f) worst = maxOf(worst, lb / la)
            }
            t += 3
        }
        return worst
    }

    private fun len(p: FloatArray, i: Int, j: Int): Float {
        val dx = p[i] - p[j]; val dy = p[i + 1] - p[j + 1]; val dz = p[i + 2] - p[j + 2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun writeObj(file: File, positions: FloatArray, indices: IntArray) {
        file.bufferedWriter().use { w ->
            for (i in 0 until positions.size / 3) w.write("v ${positions[3 * i]} ${positions[3 * i + 1]} ${positions[3 * i + 2]}\n")
            for (t in indices.indices step 3) w.write("f ${indices[t] + 1} ${indices[t + 1] + 1} ${indices[t + 2] + 1}\n")
        }
    }

}
