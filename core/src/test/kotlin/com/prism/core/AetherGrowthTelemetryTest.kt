package com.prism.core

import com.prism.launcher.aether.AetherConnectome
import com.prism.launcher.aether.AetherDevelopment
import com.prism.launcher.aether.AetherGenome
import com.prism.launcher.aether.AetherGeometry
import com.prism.launcher.aether.AetherGrowthTelemetry
import com.prism.launcher.aether.AetherGrowthTelemetry.Event
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Watching a brain grow: every stage is reported, and watching changes nothing. */
class AetherGrowthTelemetryTest {
    private val geometry = AetherGeometry(4, 8, 16, 128, 128, 256, 256, 128, 16)

    @Test
    fun aWatchedGrowthReportsEveryStageAndGrowsTheSameBrain() {
        val genome = AetherGenome.load()
        AetherGrowthTelemetry.recording = false
        val unwatched = AetherDevelopment.grow(genome, 7L, geometry).sha256()
        AetherGrowthTelemetry.recording = true
        try {
            val watched = AetherDevelopment.grow(genome, 7L, geometry)
            assertEquals(unwatched, watched.sha256(), "observation must not change development")
            val events = AetherGrowthTelemetry.snapshot()
            assertTrue(events.first() is Event.Begin)
            assertTrue(events.last() is Event.Done)
            val placed = events.filterIsInstance<Event.Placed>()
            assertEquals(watched.populations.size, placed.size, "every population is placed")
            assertTrue(placed.all { it.points.size == minOf(it.size, AetherGrowthTelemetry.POINTS_PER_POPULATION) })
            assertTrue(events.filterIsInstance<Event.Axons>().isNotEmpty(), "growth cones are reported")
            assertTrue(events.filterIsInstance<Event.Wave>().isNotEmpty(), "spontaneous waves are reported")
            assertEquals(watched.synapseCount(), (events.last() as Event.Done).synapses)

            val brain = AetherConnectome(geometry = geometry)
            brain.adoptWiring(watched, scaleWeights = true)
            val (removed, formed) = brain.structuralPlasticity()
            val rewire = AetherGrowthTelemetry.snapshot().last() as Event.Rewire
            assertEquals(removed.toLong(), rewire.retracted)
            assertEquals(formed.toLong(), rewire.formed)
        } finally {
            AetherGrowthTelemetry.recording = false
        }
    }
}
