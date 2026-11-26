package com.prism.core

import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherTuning
import com.prism.launcher.aether.SpikeSequence
import java.io.File
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The neuromodulatory system inside the Kotlin connectome: it runs, it can be switched off, it saves. */
class AetherNeuromodulationBrainTest {

    private val small = AetherGeometry(
        v1Filters = 4, v2Filters = 4, v3Filters = 4, v3Dim = 32, temporalDim = 32,
        parietalDim = 64, hippocampalDim = 64, cognitiveDim = 32, amygdalaDim = 8
    )

    /** Audio as wide as the connectome's auditory stream (AetherTuning.tokenizerAuditoryDim). */
    private fun inputs(seed: Long, width: Int = AetherTuning.tokenizerAuditoryDim): Pair<SpikeSequence, SpikeSequence> {
        val rng = Random(seed)
        val vision = SpikeSequence(4, 3, 128, 128)
        for (t in 0 until 4) for (i in vision[t].data.indices) vision[t].data[i] = rng.nextFloat() * 0.2f
        val audio = SpikeSequence(4, width, 1, 1)
        for (t in 0 until 4) for (i in audio[t].data.indices) audio[t].data[i] = rng.nextFloat() * 0.3f
        return vision to audio
    }

    private fun finite(seq: SpikeSequence) = (0 until seq.steps).all { t -> seq[t].data.all { it.isFinite() } }

    @Test
    fun runsWithAndWithoutTheSystem() {
        val was = AetherTuning.neuromodEnabled
        try {
            for (enabled in listOf(false, true)) {
                AetherTuning.neuromodEnabled = enabled
                val brain = AetherConnectome(geometry = small)
                val (vision, audio) = inputs(3)
                repeat(3) {
                    val result = brain.forward(vision, audio)
                    assertTrue(finite(result.responseBroca) && result.internalDensity.isFinite(), "forward finite (enabled=$enabled)")
                }
                if (!enabled) {
                    assertEquals(1f, brain.integrationLayer.recurrentScale, "switched off, the ACh hook stays neutral")
                    assertEquals(1f, brain.integrationLayer.neuromodNoiseGain, "switched off, the NE hook stays neutral")
                } else {
                    assertTrue(brain.neuromod.ach != AetherTuning.achBase, "a running brain moves acetylcholine")
                    assertTrue(brain.integrationLayer.recurrentScale < 1f, "ACh suppresses the parietal hub's recurrence")
                    brain.reportOutcome(1.6f)
                    assertTrue(brain.neuromod.rpe > 0f, "an outcome reaches the system")
                    brain.applyStdp()
                }
            }
        } finally {
            AetherTuning.neuromodEnabled = was
        }
    }

    @Test
    fun learnedMapsSaveAndOlderFilesStillLoad() {
        val brain = AetherConnectome(geometry = small)
        for (e in brain.neuromod.routerBias.indices) brain.neuromod.routerBias[e] = 0.123f
        brain.neuromod.valuePriority[5] = 0.4f
        val file = File.createTempFile("aether-neuromod", ".bin")
        try {
            brain.save(file)
            val restored = AetherConnectome(geometry = small)
            assertTrue(restored.load(file), "a new-format file loads")
            assertTrue(restored.neuromod.routerBias.all { it == 0.123f }, "routing bias survives a save")
            assertEquals(0.4f, restored.neuromod.valuePriority[5], "value map survives a save")

            // A file from before the system (format 2): everything up to its maps, nothing after. Later
            // formats write more after the maps, so they are found by their contents (the routing
            // bias's length, then 0.123 in every entry) rather than counted from the end.
            val section = 4 + 4 * brain.neuromod.valuePriority.size + 4 + 4 * brain.neuromod.routerBias.size
            val marker = java.io.ByteArrayOutputStream().also { b ->
                java.io.DataOutputStream(b).use { d -> d.writeInt(brain.neuromod.routerBias.size); repeat(brain.neuromod.routerBias.size) { d.writeFloat(0.123f) } }
            }.toByteArray()
            val bytes = file.readBytes()
            val at = (0..bytes.size - marker.size).first { i -> marker.indices.all { bytes[i + it] == marker[it] } }
            val start = at + marker.size - section
            val older2 = bytes.copyOf(start).also { it[2 + "AetherConnectome".length + 3] = 2 }
            file.writeBytes(older2)
            val older = AetherConnectome(geometry = small)
            assertTrue(older.load(file), "an older file still loads")
            assertTrue(older.neuromod.routerBias.all { it == 0f }, "and the new maps start fresh")
        } finally {
            file.delete()
        }
    }
}
