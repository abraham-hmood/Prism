package com.prism.core

import com.prism.launcher.science.Camera3
import com.prism.launcher.science.ChemistryLab
import com.prism.launcher.science.Render3
import com.prism.launcher.science.StringTheory
import com.prism.launcher.science.StringTheory.Kind
import com.prism.launcher.science.StringTheory.Polar
import com.prism.launcher.science.StringTheory.State
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StringChemistryTest {

    private val none = listOf(0, 0, 0, 0)

    @Test
    fun everyChallengeHasASolution() {
        val solutions = mapOf(
            "graviton" to State(),
            "tachyon" to State(left = none, right = none),
            "brane_photon" to State(kind = Kind.OPEN),
            "kk_photon" to State(rightPolar = Polar.CIRCLE),
            "charge2" to State(momentum = 2),
            "wind2" to State(winding = 2),
            "tdual" to State(radius = 0.5, momentum = 0, winding = 1),
            "su2" to State(right = none, radius = 1.0, momentum = 1, winding = 1),
            "w_boson" to State(kind = Kind.OPEN, separation = 4.0),
            "spin3" to State(left = listOf(2, 0, 0, 0), momentum = 1, winding = 1),
        )
        assertEquals(StringTheory.CHALLENGES.map { it.id }.toSet(), solutions.keys)
        StringTheory.CHALLENGES.forEach { c ->
            val s = solutions.getValue(c.id)
            assertTrue(c.check(s, StringTheory.read(s)), "challenge ${c.id}: ${StringTheory.read(s)}")
            // And the starting point is not already a solution.
            assertTrue(!c.check(c.start, StringTheory.read(c.start)), "challenge ${c.id} starts solved")
        }
    }

    @Test
    fun tDualityPreservesEveryClosedMass() {
        for (n in -3..3) for (w in -3..3) for (r in listOf(0.25, 0.5, 0.8, 1.0, 1.7, 3.0)) {
            val s = State(radius = r, momentum = n, winding = w, left = listOf(1, 1, 0, 0), right = listOf(0, 1, 1, 0))
            val d = StringTheory.dual(s)
            assertTrue(abs(StringTheory.massSquared(s) - StringTheory.massSquared(d)) < 1e-9)
            assertEquals(StringTheory.levelMatched(s), StringTheory.levelMatched(d))
        }
    }

    @Test
    fun readingsNameTheFamiliarStates() {
        assertEquals(StringTheory.Category.GRAVITON, StringTheory.read(State()).category)
        assertEquals(StringTheory.Category.INVALID, StringTheory.read(State(momentum = 1, winding = 1)).category)
        assertEquals(StringTheory.Category.GAUGE, StringTheory.read(State(kind = Kind.OPEN)).category)
        assertEquals(StringTheory.Category.SCALAR, StringTheory.read(State(leftPolar = Polar.CIRCLE, rightPolar = Polar.CIRCLE)).category)
        assertEquals(1.0, StringTheory.radiusFromSlider(StringTheory.sliderFromRadius(1.0)))
    }

    @Test
    fun scenesRenderForEveryLessonStep() {
        val cam = Camera3()
        StringTheory.LESSONS.forEach { lesson ->
            lesson.steps.forEach { step ->
                val sketch = Render3.draw(StringTheory.lessonScene(step, 1.3f), cam, 800f, 600f)
                assertTrue(sketch.isNotEmpty(), "${lesson.id}: ${step.heading}")
            }
        }
        assertTrue(StringTheory.tone(listOf(1, 0, 1, 0), 1.0).any { it.toInt() != 0 })
    }

    @Test
    fun everyReactionUsesKnownChemicalsAndRuns() {
        ChemistryLab.REACTIONS.forEach { r ->
            (r.reactants.keys + r.products.keys + r.catalysts).forEach { id ->
                assertNotNull(ChemistryLab.chemical(id), "${r.id} uses unknown $id")
            }
            val bench = ChemistryLab.Bench()
            val b = bench.beakers[0]
            r.catalysts.firstOrNull()?.let { b.contents[it] = 1.0 }
            r.reactants.forEach { (id, coef) -> b.contents[id] = coef * 3 }
            if (r.needsWater) b.volume = 100.0
            if (r.minTemp > -100) b.temp = r.minTemp + 20
            repeat(20) {
                if (r.ignite) b.ignite = 2f
                bench.step(0.05f)
            }
            val first = r.reactants.entries.first()
            assertTrue(b.amount(first.key) < first.value * 3 - 1e-3, "${r.id} did not run")
            assertTrue(bench.log.any { it.equation == r.equation }, "${r.id} was not logged")
        }
    }

    @Test
    fun phFollowsNeutralisation() {
        val bench = ChemistryLab.Bench()
        val b = bench.beakers[0]
        bench.add(0, "hcl")
        assertTrue(ChemistryLab.ph(b)!! < 1.5)
        bench.add(0, "naoh")
        repeat(20) { bench.step(0.05f) }
        assertTrue(abs(ChemistryLab.ph(b)!! - 7.0) < 0.5, "pH ${ChemistryLab.ph(b)}")
        assertTrue(b.amount("nacl") > 0.9)
        bench.add(0, "naoh")
        bench.add(0, "phenol")
        assertTrue(ChemistryLab.ph(b)!! > 11)
        assertTrue(ChemistryLab.render(bench, 900f, 600f, 0xFF4FD8FF.toInt()).isNotEmpty())
    }

    @Test
    fun aCappedGasMakingBeakerPopsItsLid() {
        val bench = ChemistryLab.Bench()
        val b = bench.beakers[0]
        repeat(3) { bench.add(0, "hcl") }
        repeat(3) { bench.add(0, "nahco3") }
        bench.toggleLid(b)
        repeat(4) { bench.add(0, "nahco3") } // Refused: the lid is on.
        assertEquals(3.0, b.amount("nahco3") + b.amount("nacl"), 1e-6)
        bench.toggleLid(b)
        repeat(3) { bench.add(0, "nahco3"); bench.add(0, "hcl") }
        bench.toggleLid(b)
        repeat(100) { bench.step(0.05f) }
        assertTrue(bench.log.any { it.title == "The lid popped off" })
    }

    @Test
    fun tiltingPoursIntoTheOtherBeaker() {
        val bench = ChemistryLab.Bench()
        val a = bench.beakers[0]
        val b = bench.beakers[1]
        bench.add(0, "cuso4"); bench.add(0, "water"); bench.add(0, "water")
        a.tilt = 1.6f
        a.pourTo = 1
        repeat(40) { bench.step(0.05f) }
        assertTrue(b.volume > 20, "poured ${b.volume}")
        assertTrue(b.amount("cuso4") > 0.1)
    }
}
