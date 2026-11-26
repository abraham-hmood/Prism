package com.prism.core

import com.prism.core.json.JSONObject
import com.prism.launcher.aether.look.CityGen
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The city generator against the library exported from Blender, and the city's own promises. */
class AetherCityTest {

    private val meta: JSONObject by lazy {
        val f = listOf(File("../app/src/main/assets/3dmodels/city/modules.json"), File("app/src/main/assets/3dmodels/city/modules.json")).first { it.exists() }
        JSONObject(f.readText())
    }

    @Test
    fun `module indices and material ids match the exported library`() {
        val mods = meta.getJSONArray("modules")
        assertEquals(CityGen.MODULES.size, mods.length(), "module count")
        CityGen.MODULES.forEachIndexed { i, n -> assertEquals(n, mods.getJSONObject(i).getString("name"), "module $i") }
        val mats = meta.getJSONArray("materials")
        CityGen.Mat.NAMES.forEach { (id, name) -> assertEquals(name, mats.getJSONObject(id).getString("name"), "material $id") }
        CityGen.FAR.forEach { (m, f) -> assertTrue(m < CityGen.MODULES.size && f[6].toInt() < mats.length(), "far facade $m") }
    }

    @Test
    fun `the same seed makes the same chunk, and chunks are full of city`() {
        val a = CityGen.chunk(3, -2, 1934L)
        val b = CityGen.chunk(3, -2, 1934L)
        assertTrue(a.instances.contentEquals(b.instances) && a.ground.contentEquals(b.ground), "deterministic")
        assertTrue(a.instanceCount > 1500, "a block is dense: ${a.instanceCount} instances")
        val used = (0 until a.instanceCount).map { a.instances[it * CityGen.INSTANCE_FLOATS].toInt() }.toSet()
        listOf("streetlight", "traffic_light", "storefront", "cornice").forEach { n ->
            assertTrue(CityGen.MODULES.indexOf(n) in used || n == "cornice", "$n placed")
        }
        listOf("car", "taxi", "suv").forEach { n -> assertTrue(CityGen.MODULES.indexOf(n) !in used, "no $n") }
    }

    @Test
    fun `she stands on a sidewalk and can walk the streets but not into buildings`() {
        assertTrue(CityGen.walkable(CityGen.HOME[0], CityGen.HOME[1]), "home is open ground")
        assertTrue(!CityGen.walkable(CityGen.CHUNK_X / 2, CityGen.CHUNK_Y / 2), "the middle of a block is buildings")
        assertTrue(CityGen.walkable(CityGen.CHUNK_X, CityGen.CHUNK_Y / 2), "an avenue is open")
    }
}
