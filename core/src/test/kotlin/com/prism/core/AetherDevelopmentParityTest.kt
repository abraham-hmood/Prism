package com.prism.core

import com.prism.core.json.JSONObject
import com.prism.launcher.aether.AetherAkef
import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherDevelopment
import com.prism.launcher.aether.AetherGenome
import com.prism.launcher.aether.AetherGenomeBuilder
import com.prism.launcher.aether.AetherMacaque
import com.prism.launcher.aether.AetherSharing
import com.prism.launcher.aether.DevStream
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherVisualDevelopment
import com.prism.launcher.aether.AetherWiring
import com.prism.launcher.aether.LIFCortexLayer
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 0 parity: the Kotlin port grows the same brain as AetherCortex's Python reference, bit for
 * bit, from the same genome and seed -- wild type and every knockout the validation suite runs.
 *
 * The fixture is `tests/fixtures/development_parity.json`, written by the Python repo's
 * `test_development.py`; the genome resource is its `genome/aether_genome.json`. Regenerate and copy
 * both whenever development or the genome changes. A mismatch is reported stage by stage
 * (positions, then each layer's synapses and strengths), so a divergence points at the step that
 * caused it.
 */
class AetherDevelopmentParityTest {
    private val fixture = JSONObject(String(javaClass.getResourceAsStream("/aether/development_parity.json")!!.readBytes(), Charsets.UTF_8))
    private val genome = AetherGenome.load()
    private val geometry = fixture.getJSONObject("geometry").let {
        AetherGeometry(it.getInt("v1_filters"), it.getInt("v2_filters"), it.getInt("v3_filters"), it.getInt("v3_dim"),
            it.getInt("temporal_dim"), it.getInt("parietal_dim"), it.getInt("hippocampal_dim"), it.getInt("cognitive_dim"),
            it.getInt("amygdala_dim"))
    }

    private fun sha16(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.substring(0, 16)

    private fun positionBytes(p: AetherWiring.Positions): ByteArray {
        val buf = ByteBuffer.allocate(3 * p.x.size * 4)
        for (field in arrayOf(p.x, p.y, p.z)) for (v in field) buf.putInt(v.toInt())
        return buf.array()
    }

    @Test
    fun theGenomeIsTheOneTheFixtureGrewFrom() {
        assertEquals(fixture.getString("genome_sha256"), genome.sha256,
            "genome.json differs from the genome the Python fixture grew from -- copy genome/aether_genome.json again")
    }

    @Test
    fun growsEveryFixtureBrainBitForBit() {
        val brains = fixture.getJSONArray("brains")
        val problems = ArrayList<String>()
        for (k in 0 until brains.length()) {
            val rec = brains.getJSONObject(k)
            val knockouts = (0 until rec.getJSONArray("knockouts").length()).map { rec.getJSONArray("knockouts").getString(it) }
            val label = if (knockouts.isEmpty()) "wild type" else "${knockouts.joinToString()} knockout"
            val w = AetherDevelopment.grow(if (knockouts.isEmpty()) genome else genome.withKnockouts(knockouts), rec.getLong("seed"), geometry)

            val territory = rec.getJSONObject("territory_cells")
            for (s in territory.keys()) if (territory.getInt(s) != w.territoryCells[s]) problems += "$label: territory $s ${w.territoryCells[s]} != ${territory.getInt(s)}"
            val positions = rec.getJSONObject("position_sha")
            for (name in positions.keys()) if (sha16(positionBytes(w.populations.getValue(name))) != positions.getString(name)) problems += "$label: positions of $name"
            val crossing = rec.getJSONObject("crossing")
            for (name in crossing.keys()) {
                val want = crossing.getJSONArray(name)
                val got = w.crossing[name]
                if (got == null || got[0] != want.getLong(0) || got[1] != want.getLong(1)) problems += "$label: crossing $name ${got?.toList()} != [${want.getLong(0)}, ${want.getLong(1)}]"
            }
            val masks = rec.getJSONObject("mask_sha"); val strengths = rec.getJSONObject("strength_sha"); val counts = rec.getJSONObject("synapses")
            for (name in masks.keys()) {
                val l = w.layers.getValue(name)
                if (l.synapses() != counts.getInt(name)) problems += "$label: $name has ${l.synapses()} synapses, Python ${counts.getInt(name)}"
                if (sha16(AetherWiring.packBits(l.mask)) != masks.getString(name)) problems += "$label: $name synapses differ"
                if (sha16(l.strength) != strengths.getString(name)) problems += "$label: $name strengths differ"
            }
            val convs = rec.getJSONObject("conv_sha")
            for (name in convs.keys()) if (sha16(AetherWiring.packBits(w.convs.getValue(name))) != convs.getString(name)) problems += "$label: footprint $name"
            val trajectory = rec.getJSONArray("trajectory")
            val want = (0 until trajectory.length()).map { trajectory.getLong(it) }
            if (w.trajectory != want) problems += "$label: trajectory ${w.trajectory} != $want"
            if (w.sha256() != rec.getString("wiring_sha256")) problems += "$label: wiring hash ${w.sha256().take(16)} != ${rec.getString("wiring_sha256").take(16)}"
            if (w.lineage != rec.getString("lineage")) problems += "$label: lineage"
        }
        println("Development parity: ${brains.length()} brains, ${problems.size} mismatches")
        problems.take(30).forEach { println("  $it") }
        assertTrue(problems.isEmpty(), problems.take(10).joinToString("\n"))
    }

    @Test
    fun growsTheVisualPathwayBitForBit() {
        val runs = fixture.getJSONArray("visual")
        val problems = ArrayList<String>()
        for (k in 0 until runs.length()) {
            val r = runs.getJSONObject(k)
            val deprive = if (r.isNull("deprive_eye")) null else r.getInt("deprive_eye")
            val v = AetherVisualDevelopment(genome, 3L, target = r.getString("target"), depriveEye = deprive,
                depriveWindow = if (deprive != null) 0 until 40 else IntRange.EMPTY, events = r.getInt("events")).develop()
            if (sha16(v.strengthBytes()) != r.getString("strength_sha")) problems += "${r.getString("target")} deprive=$deprive"
        }
        println("Visual pathway parity: ${runs.length()} runs, ${problems.size} mismatches $problems")
        assertTrue(problems.isEmpty(), problems.joinToString())
    }

    @Test
    fun aGrownBrainSavesAndReloadsItsWiring() {
        val brain = AetherConnectome(geometry = geometry)
        val wiring = brain.develop(seed = 7L, genome = genome)
        val file = File.createTempFile("aether-grown", ".bin")
        try {
            brain.save(file)
            val again = AetherConnectome(geometry = geometry)
            assertTrue(again.load(file), "a format-3 save must load")
            assertEquals(wiring.sha256(), again.wiring?.sha256(), "the reloaded brain must have the same wiring")
            assertTrue(brain.integrationLayer.synapticMask.data.arr.contentEquals(again.integrationLayer.synapticMask.data.arr))
            assertTrue(brain.integrationLayer.weights.data.arr.contentEquals(again.integrationLayer.weights.data.arr),
                "reloading must not rescale weights that were saved on this wiring")
        } finally {
            file.delete()
        }
    }

    @Test
    fun sleepRemodelsByTheElementRule() {
        val brain = AetherConnectome(geometry = geometry).also { it.develop(seed = 7L, genome = genome) }
        val twin = AetherConnectome(geometry = geometry).also { it.develop(seed = 7L, genome = genome) }
        // Retraction takes the weakest synapses first, so the twin needs the same weights too.
        AetherAkef.importNamed(twin, AetherAkef.exportNamed(brain))
        fun remodel(b: AetherConnectome): Pair<Int, Int> {
            val parietal = b.integrationLayer
            // A quiet parietal hub: well below its set point, so its neurons grow synaptic elements.
            parietal.lastOutputRate = FloatArray(parietal.numNeurons) { 0.05f }
            for (k in parietal.permanence.data.indices) if (k % 5 == 0) parietal.permanence.data[k] = 1f
            return b.structuralPlasticity()
        }
        val counts = remodel(brain)
        val twinCounts = remodel(twin)
        val wiring = brain.wiring!!
        assertTrue(counts.first + counts.second > 0, "a sleep must remodel something")
        assertEquals(counts, twinCounts, "remodelling is deterministic")
        assertEquals(wiring.sha256(), twin.wiring!!.sha256())
        val parietal = brain.integrationLayer
        val mask = wiring.layers.getValue("parietal").mask
        assertTrue(parietal.synapticMask.data.indices.all { (parietal.synapticMask.data[it] > 0.5f) == mask[it] },
            "the layer's mask and the wiring record stay in step")
        assertTrue(parietal.synapticMask.data.indices.filter { it % 5 == 0 && wiring.layers.getValue("parietal").mask[it] }.isNotEmpty())
        assertEquals(1, wiring.sleeps)
    }

    @Test
    fun aKnockoutChangesWhatItShould() {
        val wt = AetherDevelopment.grow(genome, 7L, geometry)
        val robo3 = AetherDevelopment.grow(genome.withKnockouts(listOf("ROBO3")), 7L, geometry)
        val wtCross = wt.crossing.getValue("cerebellum")
        val koCross = robo3.crossing.getValue("cerebellum")
        assertTrue(wtCross[1] > 0.9 * wtCross[0], "pontine axons cross in the wild type")
        assertTrue(koCross[1] < 0.05 * koCross[0], "and fail to without ROBO3 (Jen et al. 2004)")
        val first = wt.trajectory.indexOf(wt.trajectory.max())
        assertTrue(first in 1 until wt.trajectory.size - 1 && wt.trajectory.last() < wt.trajectory.max(),
            "synapses are overproduced, then pruned")
    }

    /** Downloads land here (the module's build dir), never in the app's data dir. */
    private val cache = File("build/aether-cache")

    @Test
    fun theGrownPathwaysMeetTheMacaqueConnectomeAsInPython() {
        val want = if (fixture.has("markov")) fixture.getJSONObject("markov") else null
        val file = AetherMacaque.fetch(cache)
        if (want == null || file == null) {
            println("Macaque comparison skipped: ${if (want == null) "fixture has no result" else "Markov et al. (2014) could not be downloaded"}")
            return
        }
        val result = AetherMacaque.compare(AetherDevelopment.grow(genome, 7L, geometry), AetherMacaque.parse(file))
        fun strings(name: String) = want.getJSONArray(name).let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals(strings("present"), result.present.map { it.first }, "pathways present in the macaque")
        assertEquals(strings("absent"), result.absent)
        assertEquals(strings("unmeasured"), result.unmeasured)
        if (!want.isNull("spearman")) assertEquals(want.getDouble("spearman"), result.spearman!!, 1e-9)
        println("Macaque comparison: ${result.present.size} present, absent ${result.absent}, Spearman ${result.spearman}")
    }

    @Test
    fun theGenomeBuilderReproducesTheBundledGenome() {
        val extracted = File(cache, "brainspan/extracted")
        if (!File(extracted, "expression_matrix.csv").exists() && System.getenv("AETHER_DOWNLOAD_TESTS") != "1") {
            println("Genome rebuild skipped: set AETHER_DOWNLOAD_TESTS=1 to download BrainSpan (62 MB) into ${cache.path}")
            return
        }
        val bytes = AetherGenomeBuilder.build(null, cache)
        assertEquals(genome.sha256, AetherGenome.fromBytes(bytes).sha256,
            "a genome rebuilt from BrainSpan must be byte-identical to the bundled one (and to Python's build)")
    }

    @Test
    fun sharingAndTransplantsMatchPython() {
        val want = fixture.getJSONObject("sharing")
        assertEquals(want.getString("probe_sha"), sha16(AetherSharing.probeBytes(0)), "the shared probes are the same stimuli")
        val regrow = want.getJSONObject("regrow")
        val got = AetherDevelopment.regrowLayers(genome, 7L, geometry, regrow.keys().asSequence().toSet(), 1L)
        for (name in regrow.keys()) assertEquals(regrow.getString(name), sha16(AetherWiring.packBits(got.getValue(name).mask)), "regrown $name")
        fun matrix(key: String) = want.getJSONArray(key).let { a -> Array(a.length()) { r -> a.getJSONArray(r).let { row -> DoubleArray(row.length()) { row.getDouble(it) } } } }
        val match = want.getJSONArray("match")
        assertEquals((0 until match.length()).map { match.getInt(it) }, AetherSharing.matchByFunction(matrix("match_local"), matrix("match_peer")).toList(),
            "neurons are paired by function as in Python")
    }

    @Test
    fun differentIndividualsShareByFunctionBehaviourAndSettings() {
        val a = AetherConnectome(geometry = geometry).also { it.develop(seed = 7L, genome = genome) }
        val b = AetherConnectome(geometry = geometry).also { it.develop(seed = 8L, genome = genome) }
        val sa = AetherSharing.settings(a)
        b.neuromod.adoptSettings(mapOf("ne_tonic" to 0.9f))
        val merged = AetherSharing.mergeSettings(sa, AetherSharing.settings(b))
        assertEquals((sa.getDouble("ne_tonic") + 0.9f.toDouble()) / 2, merged.getDouble("ne_tonic"), 1e-6)
        AetherSharing.applySettings(a, merged)
        assertEquals(merged.getDouble("ne_tonic").toFloat(), a.neuromod.neTonic, 1e-6f)

        val packet = AetherSharing.behaviour(a)
        assertTrue(packet.zip(AetherSharing.behaviour(a)).all { (x, y) -> x.data.contentEquals(y.data) }, "behaviour is reproducible")
        val profile = packet.first { it.name == "profile.parietal" }
        val n = profile.shape[1]; val p = profile.shape[0]
        val shuffle = (0 until n).sortedWith(Comparator { x, y -> java.lang.Long.compareUnsigned(DevStream(3, "shuffle").bits(x.toLong()), DevStream(3, "shuffle").bits(y.toLong())) })
        val local = Array(p) { r -> DoubleArray(n) { profile.data[r * n + it].toDouble() } }
        val peer = Array(p) { r -> DoubleArray(n) { local[r][shuffle[it]] } }
        val perm = AetherSharing.matchByFunction(local, peer)
        // Distinguishable by the matcher: it compares z-scored profiles, so neurons whose profiles differ
        // only by scale or offset are the same neuron to it.
        val columns = (0 until n).map { j ->
            val col = local.map { it[j] }
            val mean = col.average()
            val sd = kotlin.math.sqrt(col.sumOf { (it - mean) * (it - mean) } / col.size)
            if (sd > 0) col.map { Math.rint((it - mean) / sd * 1e6) / 1e6 } else col.map { 0.0 }
        }
        val varied = (0 until n).map { j -> local.map { it[j] }.toSet().size > 1 }
        val distinct = (0 until n).filter { j -> varied[j] && columns.count { it == columns[j] } == 1 }
        val recovered = distinct.count { shuffle[perm[it]] == it }.toDouble() / distinct.size
        assertTrue(recovered > 0.95, "neurons matched by function: $recovered of ${distinct.size}")

        val (before, after) = AetherSharing.distill(b, packet.first { it.name == "behaviour.broca" })
        assertTrue(after < before, "teacher-student learning lowers the output mismatch: $before -> $after")
    }

    @Test
    fun aTransplantRegrowsItsProjectionsAndIsSaved() {
        val host = AetherConnectome(geometry = geometry).also { it.develop(seed = 7L, genome = genome) }
        val donor = AetherConnectome(geometry = geometry).also { it.develop(seed = 8L, genome = genome) }
        val lineage = host.wiring!!.lineage
        val regrown = AetherSharing.transplant(host, donor, "parietal", salt = 1, genome = genome)
        assertEquals(listOf("hippocampus", "parietal"), regrown)
        assertTrue(host.integrationLayer.recurrentWeights.data.arr.contentEquals(donor.integrationLayer.recurrentWeights.data.arr), "the graft keeps its intrinsic synapses")
        assertTrue(host.wiring!!.lineage != lineage, "the host becomes a new lineage")
        val fresh = AetherDevelopment.regrowLayers(genome, 7L, geometry, setOf("parietal"), 1L)
        assertTrue(fresh.getValue("parietal").mask.contentEquals(host.wiring!!.layers.getValue("parietal").mask), "regrowth is deterministic")
        val file = File.createTempFile("aether-graft", ".bin")
        try {
            host.save(file)
            val again = AetherConnectome(geometry = geometry)
            assertTrue(again.load(file))
            assertEquals(host.wiring!!.lineage, again.wiring!!.lineage)
            assertEquals(1, again.wiring!!.transplants.size, "the transplant is part of the saved record")
        } finally { file.delete() }
    }

    @Test
    fun lineageDecidesWhatPeersMerge() {
        val local = listOf(AetherAkef.NamedTensor("phoneme_articulator.biases", intArrayOf(2), floatArrayOf(1f, 1f)),
            AetherAkef.NamedTensor("parietal.weights", intArrayOf(2), floatArrayOf(2f, -2f)))
        val peer = listOf(AetherAkef.NamedTensor("phoneme_articulator.biases", intArrayOf(2), floatArrayOf(0f, 0f)),
            AetherAkef.NamedTensor("parietal.weights", intArrayOf(2), floatArrayOf(4f, 4f)))
        val merged = AetherAkef.mergeAcrossLineages(local, peer).associateBy { it.name }
        assertTrue(merged.getValue("phoneme_articulator.biases").data.all { it == 0.5f }, "identity-aligned tensors average")
        val w = merged.getValue("parietal.weights").data
        assertEquals(3f, w[0], 1e-6f); assertEquals(-3f, w[1], 1e-6f)
        val brain = AetherConnectome(geometry = geometry)
        brain.develop(seed = 7L, genome = genome)
        assertTrue((brain.frontalLanguage.brocasArea.layers[0] as LIFCortexLayer).synapticMask.data.arr.any { it == 0f },
            "a grown brain's layers are no longer all-to-all")
    }
}
