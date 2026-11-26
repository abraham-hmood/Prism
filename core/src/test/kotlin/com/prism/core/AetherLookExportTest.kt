package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.look.AetherLook
import com.prism.launcher.aether.look.AetherStyles
import com.prism.launcher.aether.look.AppearanceCatalog
import com.prism.launcher.aether.look.AuthoredGarments
import com.prism.launcher.aether.look.BodyMorph
import com.prism.launcher.aether.look.BodyShape
import com.prism.launcher.aether.look.CityGen
import com.prism.launcher.aether.look.GarmentBuilder
import com.prism.launcher.aether.look.HairBuilder
import com.prism.launcher.aether.look.RealismStyles
import com.prism.launcher.aether.look.ScanBody
import com.prism.launcher.aether.look.ScanDraw
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test

/**
 * Exports looks for the desktop look-development harness (`tools/aether/lookdev.py`): the body as a look shapes it,
 * her garments and hair as the app builds them, and every value the renderer's uniforms come from -- so the PC renders
 * exactly what the phone draws, with the app's own shaders.
 *
 * Runs only when AETHER_LOOK_EXPORT names an output directory. AETHER_LOOK_QUERY picks looks: comma-separated words,
 * each exporting the first prebuilt style whose name or items contain it ("nude" exports her with nothing on).
 */
class AetherLookExportTest {

    @Test
    fun exportLooksForTheLookdevHarness() {
        val out = System.getenv("AETHER_LOOK_EXPORT")?.let(::File) ?: return
        out.mkdirs()
        val scanFile = listOf(File("../app/src/main/assets/3dmodels/aether_scan/Aether.pscan"), File("app/src/main/assets/3dmodels/aether_scan/Aether.pscan"))
            .first { it.exists() }
        val base = ScanBody.parse(scanFile.readBytes())
        val garmentDir = File(scanFile.parentFile.parentFile, "aether_garments")
        AuthoredGarments.source = { name -> File(garmentDir, name).takeIf { it.exists() }?.readBytes() }
        val queries = (System.getenv("AETHER_LOOK_QUERY") ?: "cable,tube,nude").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        for (query in queries) {
            // "...#anime_cel_anime" draws the look in that realism style (and its city).
            val q = query.substringBefore('#')
            val realism = query.substringAfter('#', RealismStyles.DEFAULT_ID)
            val (name, look) = if (q == "nude") "nude" to AetherLook(emptyMap()) else if ('+' in q) {
                // A look assembled from catalog items by name: "Navy Cable-Knit Sweater+White Eyelet Mini Skirt+Braid".
                // "...@7_0" dresses it on that prebuilt style's body, to see the clothes on a reshaped figure.
                val bodyOf = q.substringAfter('@', "").takeIf { it.isNotEmpty() }?.let { id -> AetherStyles.byId(id)?.look?.body }
                val items = q.substringBefore('@').split('+').mapNotNull { want ->
                    AppearanceCatalog.families.asSequence().flatMap { it.subtypes.asSequence() }.flatMap { it.items.asSequence() }
                        .firstOrNull { item -> want.trim().split(' ').all { w -> item.name.contains(w, ignoreCase = true) } }
                }
                q.replace(Regex("[^A-Za-z0-9]+"), "_").take(40) to AetherLook(items.associate { it.slot to it.id }, bodyOf ?: BodyShape.SCANNED)
            } else {
                val style = AetherStyles.all.firstOrNull { s ->
                    s.name.contains(q, ignoreCase = true) || s.look.selection.values.any { id -> id.contains(q, ignoreCase = true) } ||
                        listOfNotNull(*s.look.selection.keys.map { s.look.itemIn(it)?.name }.toTypedArray()).any { it.contains(q, ignoreCase = true) }
                } ?: continue
                style.id to style.look
            }
            val styled = look.withRealism(realism)
            export(File(out, if (realism == RealismStyles.DEFAULT_ID) name else "${name.take(28)}_${realism.take(24)}"), base, styled, query)
        }
    }

    private fun export(dir: File, base: ScanBody, look: AetherLook, query: String) {
        dir.mkdirs()
        val scan = BodyMorph.apply(base, look.body)
        ScanDraw.bodyMesh(scan, base).let { (v, i) -> write(File(dir, "body.bin"), v, i) }
        val meta = JSONObject()
        meta.put("query", query)
        meta.put("items", JSONArray(look.selection.keys.mapNotNull { look.itemIn(it)?.name }))
        val lm = JSONObject()
        scan.landmarks.forEach { (k, v) -> lm.put(k, JSONArray(v.map { it.toDouble() })) }
        meta.put("landmarks", lm)
        meta.put("face", JSONArray(ScanDraw.faceFrame(scan).map { it.toDouble() }))
        meta.put("skinGain", JSONArray(BodyMorph.skinGain(scan.landmark("skin_colour"), look.body).map { it.toDouble() }))
        meta.put("eyeShape", JSONArray(BodyMorph.eyeOpening(look.body).map { it.toDouble() }))
        meta.put("fold", if (look.hairStyle() != null) 1 else 0)
        val (a, b, c) = ScanDraw.makeup(look)
        meta.put("makeup", JSONArray(listOf(a, b, c).map { arr -> JSONArray(arr.map { it.toDouble() }) }))
        look.hairColor()?.let { h ->
            meta.put("hairColour", JSONObject().put("base", rgb(h.base.r, h.base.g, h.base.b)).put("hi", rgb(h.highlight.r, h.highlight.g, h.highlight.b))
                .put("hiAmt", h.highlightAmount.toDouble()).put("ends", rgb(h.ends.r, h.ends.g, h.ends.b)).put("endsStart", h.endsStart.toDouble())
                .put("shine", h.shine.toDouble()))
        }
        val under = ArrayList<GarmentBuilder.Mesh>()
        val garments = JSONArray()
        look.garments().forEachIndexed { layer, spec ->
            val m = GarmentBuilder.build(scan, spec, layer, under.toList(), base)
            under += m
            if (m.indices.isEmpty()) return@forEachIndexed
            val file = "garment$layer.bin"
            write(File(dir, file), m.vertices, m.indices)
            val f = spec.fabric
            garments.put(JSONObject().put("file", file).put("colour", rgb(f.color.r, f.color.g, f.color.b)).put("accent", rgb(f.accent.r, f.accent.g, f.accent.b))
                .put("pattern", f.pattern.ordinal).put("scale", f.scale.toDouble()).put("sheen", f.sheen.toDouble()).put("fit", spec.fit.toDouble())
                .put("weave", f.weave.name).put("layer", f.weave.layer).put("tiles", f.weave.tilesPerMetre.toDouble())
                .put("rough", f.weave.roughness.toDouble()).put("weaveSheen", f.weave.sheen.toDouble()).put("seeThrough", f.weave.seeThrough))
        }
        meta.put("garments", garments)
        look.hairStyle()?.let { spec ->
            val m = HairBuilder.build(scan, spec, under)
            if (m.indices.isNotEmpty()) { write(File(dir, "hair.bin"), m.vertices, m.indices); meta.put("hair", "hair.bin") }
        }
        // The realism style's uniforms and its city, with the city chunks round her (merged into one mesh).
        val style = look.realismStyle()
        meta.put("style", JSONArray(RealismStyles.uniforms(style).map { it.toDouble() }))
        meta.put("styleId", style.id)
        val town = style.city
        fun hex(v: Int) = JSONArray(listOf(((v shr 16) and 0xFF) / 255.0, ((v shr 8) and 0xFF) / 255.0, (v and 0xFF) / 255.0))
        meta.put("city", JSONObject().put("night", town.night.toDouble()).put("skyTop", hex(town.skyTop)).put("skyHorizon", hex(town.skyHorizon))
            .put("home", JSONArray(CityGen.HOME.map { it.toDouble() })).put("curb", CityGen.CURB_H.toDouble())
            .put("far", JSONObject().apply { CityGen.FAR.forEach { (m, f) -> put(m.toString(), JSONArray(f.map { it.toDouble() })) } }))
        // The city round her as the phone builds it: every chunk within 300 m (ground merged; instances as they are --
        // lookdev sorts them by distance, as AetherCity does).
        val chunks = CityGen.around(CityGen.HOME[0], CityGen.HOME[1], 300f).map { (x, y) -> CityGen.chunk(x, y, 1934L) }
        val cv = FloatArray(chunks.sumOf { it.ground.size })
        val ci = IntArray(chunks.sumOf { it.groundIndices.size })
        var vo = 0; var io = 0
        for (ch in chunks) {
            ch.ground.copyInto(cv, vo)
            for (k in ch.groundIndices.indices) ci[io + k] = ch.groundIndices[k] + vo / CityGen.VERTEX_FLOATS
            vo += ch.ground.size; io += ch.groundIndices.size
        }
        write(File(dir, "city_instances.bin"), chunks.flatMap { it.instances.asList() }.toFloatArray(), IntArray(0))
        write(File(dir, "city.bin"), cv, ci)
        File(dir, "look.json").writeText(meta.toString())
        println("exported ${dir.name}: ${look.selection.size} items, ${garments.length()} garments")
    }

    private fun rgb(r: Float, g: Float, b: Float) = JSONArray(listOf(r.toDouble(), g.toDouble(), b.toDouble()))

    /** u32 floatCount, u32 indexCount, floats, indices (little endian). */
    private fun write(file: File, vertices: FloatArray, indices: IntArray) {
        val buf = ByteBuffer.allocate(8 + vertices.size * 4 + indices.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(vertices.size).putInt(indices.size)
        vertices.forEach { buf.putFloat(it) }
        indices.forEach { buf.putInt(it) }
        file.writeBytes(buf.array())
    }
}
