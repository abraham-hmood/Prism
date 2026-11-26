package com.prism.core

import com.prism.launcher.aether.look.AetherLook
import com.prism.launcher.aether.look.AppearanceCatalog
import com.prism.launcher.aether.look.Collider
import com.prism.launcher.aether.look.GarmentBuilder
import com.prism.launcher.aether.look.GarmentSpec
import com.prism.launcher.aether.look.HairBuilder
import com.prism.launcher.aether.look.HairStyleSpec
import com.prism.launcher.aether.look.ScanBody
import com.prism.launcher.aether.look.Slot
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Aether's wardrobe: the catalogue has what was asked for, items keep their ids, looks round-trip,
 * and every kind of garment and hairstyle builds real geometry on the real scan. Writes OBJ previews
 * to build/aether-preview for eyeballing in Blender; nothing touches Prism's data folder.
 */
class AetherWardrobeTest {

    private val scanFile = listOf(
        File("../app/src/main/assets/3dmodels/aether_scan/Aether.pscan"),
        File("app/src/main/assets/3dmodels/aether_scan/Aether.pscan"),
    ).first { it.isFile }

    private val body by lazy { ScanBody.parse(scanFile.readBytes()) }

    @Test
    fun catalogueHasWhatWasAskedFor() {
        val all = AppearanceCatalog.allSubtypes()
        assertTrue(all.size >= 100, "only ${all.size} appearance types")
        fun count(id: String) = AppearanceCatalog.subtype(id)!!.items.size
        listOf("shirts", "shorts", "pants", "dresses", "shorthair", "longhair", "curlyhair", "wavyhair",
            "eyeshadow", "lipstick", "eyeliner", "foundation", "blush", "bronzer", "browpowder", "browpencil", "lashes")
            .forEach { assertTrue(count(it) > 100, "$it has ${count(it)}") }
        val hairColours = AppearanceCatalog.family("haircolors")!!.subtypes.sumOf { it.items.size }
        assertTrue(hairColours > 100, "$hairColours hair colours")
        // Every name is unique within its type, and an id always resolves to the same item.
        all.forEach { s -> assertEquals(s.items.size, s.items.map { it.name }.toSet().size, "duplicate names in ${s.id}") }
        val item = AppearanceCatalog.subtype("dresses")!!.items[41]
        assertEquals(item.name, AppearanceCatalog.item(item.id)!!.name)
        val total = all.sumOf { it.items.size }
        println("Wardrobe: ${all.size} appearance types, $total items")
    }

    @Test
    fun looksMixAndRoundTrip() {
        val default = AetherLook(AppearanceCatalog.defaultLook())
        assertTrue(default.itemIn(Slot.BRA)!!.name.contains("Sports Bra"))
        assertTrue(default.itemIn(Slot.BOTTOM)!!.name.contains("Leggings"))
        assertNotNull(default.itemIn(Slot.HAIR_STYLE))
        assertNotNull(default.itemIn(Slot.HAIR_COLOR))
        assertNotNull(default.itemIn(Slot.UNDERWEAR))
        // She starts in black: the bra, leggings and briefs must actually be dark, not whatever the
        // catalogue happened to list first.
        default.garments().forEach { spec ->
            val c = spec.fabric.color
            println("Default ${spec.slot}: ${default.itemIn(spec.slot)!!.name} rgb(${c.r}, ${c.g}, ${c.b}) ${spec.fabric.pattern}")
            assertTrue(0.299f * c.r + 0.587f * c.g + 0.114f * c.b < 0.15f, "${default.itemIn(spec.slot)!!.name} is not black")
        }
        val shirt = AppearanceCatalog.subtype("shirts")!!.items[3]
        val shorts = AppearanceCatalog.subtype("shorts")!!.items[7]
        val lipstick = AppearanceCatalog.subtype("lipstick")!!.items[12]
        val look = default.with(shirt).with(shorts).with(lipstick)
        assertEquals(null, look.itemIn(Slot.ONE_PIECE), "a top and bottom take any dress off")
        assertEquals(shirt.id, look.itemIn(Slot.TOP)!!.id)
        assertEquals(1, look.makeup().size)
        assertEquals(look, AetherLook.fromJson(look.toJson()))
    }

    @Test
    fun garmentsAndHairBuildOnTheScan() {
        val out = File("build/aether-preview").apply { mkdirs() }
        writeObj(File(out, "body.obj"), body.positions, body.indices, 3)
        // The body as the phone draws it under a grown hairstyle: the scan's fused hair folded away.
        val folded = body.positions.copyOf()
        val tmp = FloatArray(3)
        for (v in 0 until body.vertexCount) {
            if (body.hairiness[v] <= 0.5f) continue
            HairBuilder.fold(body, folded[3 * v], folded[3 * v + 1], folded[3 * v + 2], tmp)
            tmp.copyInto(folded, 3 * v)
        }
        writeObj(File(out, "body_folded.obj"), folded, body.indices, 3)
        val picks = listOf("originals:0", "originals:1", "originals:2", "shirts:0", "shorts:2", "pants:1", "dresses:4",
            "gowns:0", "jeans:0", "crops:1", "jackets:0", "skirts:4", "jumpsuits:0", "bras:0", "underwear:0", "sweaters:3", "halters:0")
        picks.forEach { id ->
            val item = AppearanceCatalog.item(id)!!
            val mesh = GarmentBuilder.build(body, item.spec as GarmentSpec, 0)
            assertTrue(mesh.indices.size > 300, "${item.name} built only ${mesh.indices.size / 3} triangles")
            writeObj(File(out, "garment_${id.replace(':', '_')}.obj"), mesh.vertices, mesh.indices, GarmentBuilder.FLOATS)
        }
        // Her default look, to check it on the body that ships.
        AetherLook(AppearanceCatalog.defaultLook()).let { look ->
            // Built exactly as the phone builds a look: inside out, each layer collided against the
            // skin and everything beneath it, the hair against the skin and all of the clothes.
            val started = System.nanoTime()
            val under = ArrayList<GarmentBuilder.Mesh>()
            var mark = System.nanoTime()
            body.collider
            println("  body collider ${(System.nanoTime() - mark) / 1_000_000} ms")
            look.garments().forEachIndexed { layer, spec ->
                mark = System.nanoTime()
                val mesh = GarmentBuilder.build(body, spec, layer, under.toList())
                println("  garment $layer ${spec.slot}: ${(System.nanoTime() - mark) / 1_000_000} ms, ${mesh.vertexCount} vertices")
                under += mesh
                writeObj(File(out, "default_garment_$layer.obj"), mesh.vertices, mesh.indices, GarmentBuilder.FLOATS)
            }
            mark = System.nanoTime()
            val hair = HairBuilder.build(body, look.hairStyle()!!, under)
            println("  hair: ${(System.nanoTime() - mark) / 1_000_000} ms, ${hair.vertices.size / HairBuilder.FLOATS} vertices")
            println("Default look built in ${(System.nanoTime() - started) / 1_000_000} ms on ${body.vertexCount} scan vertices")
            writeObj(File(out, "default_hair.obj"), hair.vertices, hair.indices, HairBuilder.FLOATS)

            // Nothing passes through anything: every point is on the right side of every surface
            // beneath it. VISIBLE allows the sub-millimetre disagreement two surfaces' normals can
            // have in a sharp crease (the back of the armpit), which no screen can show.
            val n = FloatArray(3)
            fun insideCount(buffer: FloatArray, stride: Int, surface: Collider): Int {
                var bad = 0
                var i = 0
                while (i + 2 < buffer.size) {
                    if (surface.signedDistance(buffer[i], buffer[i + 1], buffer[i + 2], n) < -VISIBLE) bad++
                    i += stride
                }
                return bad
            }
            under.forEachIndexed { layer, mesh ->
                // The one known exception: in the armpit's tight V, a handful of points can stay
                // trapped between the two walls -- hidden under the arm, and never more than this many.
                val inSkin = insideCount(mesh.vertices, GarmentBuilder.FLOATS, body.collider)
                println("  garment $layer: $inSkin of ${mesh.vertexCount} points inside her skin")
                assertTrue(inSkin <= mesh.vertexCount / 10_000, "garment $layer inside her skin at $inSkin points")
                under.take(layer).forEachIndexed { below, inner ->
                    val c = Collider(inner.vertices, inner.vertices, inner.vertexCount, GarmentBuilder.FLOATS, 0, 3)
                    // Same exception, deep in the cleft of the buttocks (deeper than the cloth
                    // envelope spans): a few points a millimetre under the layer beneath.
                    val inLayer = insideCount(mesh.vertices, GarmentBuilder.FLOATS, c)
                    println("  garment $layer: $inLayer points inside garment $below")
                    assertTrue(inLayer <= mesh.vertexCount / 10_000, "garment $layer inside garment $below at $inLayer points")
                }
            }
            assertEquals(0, insideCount(hair.vertices, HairBuilder.FLOATS, body.collider), "hair inside her skin")
            under.forEachIndexed { layer, mesh ->
                val c = Collider(mesh.vertices, mesh.vertices, mesh.vertexCount, GarmentBuilder.FLOATS, 0, 3)
                assertEquals(0, insideCount(hair.vertices, HairBuilder.FLOATS, c), "hair inside garment $layer")
            }
        }
        listOf("shorthair:0", "longhair:0", "curlyhair:0", "wavyhair:3", "ponytails:0", "buns:0", "braids:1", "coils:1", "bangs:0").forEach { id ->
            val item = AppearanceCatalog.item(id)!!
            val mesh = HairBuilder.build(body, item.spec as HairStyleSpec)
            assertTrue(mesh.indices.size > 3000, "${item.name} grew only ${mesh.indices.size / 3} triangles")
            writeObj(File(out, "hair_${id.replace(':', '_')}.obj"), mesh.vertices, mesh.indices, HairBuilder.FLOATS)
        }
    }

    private companion object {
        const val VISIBLE = 0.001f
    }

    private fun writeObj(file: File, vertices: FloatArray, indices: IntArray, stride: Int) {
        file.bufferedWriter().use { w ->
            var i = 0
            while (i < vertices.size) {
                // Y-up, the OBJ convention, which is also the renderer's: importers convert from here.
                w.write("v ${vertices[i]} ${vertices[i + 1]} ${vertices[i + 2]}\n")
                i += stride
            }
            var t = 0
            while (t < indices.size) {
                w.write("f ${indices[t] + 1} ${indices[t + 1] + 1} ${indices[t + 2] + 1}\n")
                t += 3
            }
        }
    }
}
