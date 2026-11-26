package com.prism.core

import com.prism.launcher.circuits.BoolExpr
import com.prism.launcher.circuits.CircuitCatalog
import com.prism.launcher.circuits.CircuitCategory
import com.prism.launcher.circuits.CircuitExtraCatalog
import com.prism.launcher.circuits.CircuitLibrary
import com.prism.launcher.circuits.CircuitNode
import com.prism.launcher.circuits.CircuitOutputKind
import com.prism.launcher.circuits.CircuitPins
import com.prism.launcher.circuits.ComponentArchetype
import com.prism.launcher.circuits.EdaDesign
import com.prism.launcher.circuits.EdaFootprints
import com.prism.launcher.circuits.EdaLogicSynth
import com.prism.launcher.circuits.EdaOptimizer
import com.prism.launcher.circuits.EdaSubstrate
import com.prism.launcher.circuits.KMap
import com.prism.launcher.circuits.LogicFunction
import com.prism.launcher.circuits.PinRole
import com.prism.launcher.circuits.TruthStatement
import com.prism.launcher.circuits.TruthTable
import com.prism.launcher.circuits.TruthValue
import com.prism.launcher.circuits.placedById
import com.prism.launcher.circuits.simulate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CircuitEdaTest {

    private fun table(inputs: List<String>, outputs: List<String>, vararg fns: (List<Boolean>) -> Boolean) =
        TruthTable(inputs, outputs, fns.map { fn ->
            List(1 shl inputs.size) { row ->
                if (fn(inputs.indices.map { (row shr (inputs.size - 1 - it)) and 1 == 1 })) TruthValue.ONE else TruthValue.ZERO
            }
        })

    @Test
    fun parsesEveryNotation() {
        val statement = TruthStatement.parse("F = AB' + !C; G = A xor (B NAND C); H = ~(A ∨ B)·C")
        val t = TruthTable.fromStatement(statement, listOf("A", "B", "C"))
        for (row in 0 until 8) {
            val a = row and 4 != 0; val b = row and 2 != 0; val c = row and 1 != 0
            assertEquals((a && !b) || !c, t.values[0][row] == TruthValue.ONE, "F row $row")
            assertEquals(a != !(b && c), t.values[1][row] == TruthValue.ONE, "G row $row")
            assertEquals(!(a || b) && c, t.values[2][row] == TruthValue.ONE, "H row $row")
        }
        // Multi-letter names with digits or lowercase stay whole.
        assertEquals(listOf("Cin", "A1"), TruthStatement.parse("S = Cin + A1").variables())
    }

    @Test
    fun kmapMinimisesTextbookCases() {
        // Majority: AB + AC + BC, three 2-literal groups.
        val maj = KMap.minimize(3, listOf(3, 5, 6, 7))
        assertEquals(3, maj.size)
        assertTrue(maj.all { it.literals(3) == 2 })
        // F(A,B,C,D) = Σm(0,2,8,10) is B'D' -- the four corners of the map.
        val corners = KMap.minimize(4, listOf(0, 2, 8, 10))
        assertEquals(1, corners.size)
        assertEquals("B'D'", corners[0].toExpr(listOf("A", "B", "C", "D")).render())
        // Don't-cares widen groups: Σm(1,3,7,11,15) + d(0,2,5) -> CD + A'B' (two groups).
        val dc = KMap.minimize(4, listOf(1, 3, 7, 11, 15), listOf(0, 2, 5))
        assertEquals(2, dc.size)
        // Every minimised cover is correct on every row.
        val f = table(listOf("A", "B", "C", "D"), listOf("F"), { b -> (b[0] && b[1]) || (!b[2] && b[3]) || (b[0] && !b[3]) })
        val expr = KMap.minimizedExpr(f, 0)
        for (row in 0 until 16) {
            val env = mapOf("A" to (row and 8 != 0), "B" to (row and 4 != 0), "C" to (row and 2 != 0), "D" to (row and 1 != 0))
            assertEquals(f.values[0][row] == TruthValue.ONE, expr.eval(env), "row $row")
        }
    }

    @Test
    fun recognisesParity() {
        val sum = table(listOf("A", "B", "Cin"), listOf("S"), { b -> b.count { it } % 2 == 1 })
        assertEquals(listOf(0, 1, 2) to false, KMap.parityOf(sum, 0))
        val xnor = table(listOf("A", "B"), listOf("F"), { b -> b[0] == b[1] })
        assertEquals(listOf(0, 1) to true, KMap.parityOf(xnor, 0))
        val and = table(listOf("A", "B"), listOf("F"), { b -> b[0] && b[1] })
        assertEquals(null, KMap.parityOf(and, 0))
    }

    /** The synthesised full adder, simulated: flip the switches, read the LEDs, for all 8 rows. */
    @Test
    fun synthesisedFullAdderSimulatesItsTruthTable() {
        val adder = table(listOf("A", "B", "Cin"), listOf("S", "Cout"),
            { b -> b.count { it } % 2 == 1 }, { b -> b.count { it } >= 2 })
        val result = EdaLogicSynth.design(EdaDesign(), adder, EdaLogicSynth.Technology.ELECTRONIC)
        val session = result.design.session
        val switches = listOf("A", "B", "Cin").map { name -> session.placed.first { it.id.startsWith("SW_${name}_") }.id }
        val leds = session.placed.filter { it.id.startsWith("LED_") }.sortedBy { it.hole.row }
        assertEquals(2, leds.size)
        for (row in 0 until 8) {
            var s = session
            switches.forEachIndexed { i, id -> s = s.withSwitch(id, (row shr (2 - i)) and 1 == 1) }
            val sim = s.simulate()
            val lit = leds.map { sim.outputFor(it.id)?.active == true }
            val ones = Integer.bitCount(row)
            assertEquals(listOf(ones % 2 == 1, ones >= 2), lit, "inputs ${row.toString(2).padStart(3, '0')}: ${result.summary}")
        }
        assertTrue(result.design.traces.values.none { it.conflicted }, "every trace routed cleanly")
    }

    @Test
    fun photonicDesignUsesAllOpticalGates() {
        val half = table(listOf("A", "B"), listOf("S", "C"), { b -> b[0] != b[1] }, { b -> b[0] && b[1] })
        val result = EdaLogicSynth.design(EdaDesign(substrate = EdaSubstrate.IC), half, EdaLogicSynth.Technology.PHOTONIC)
        val gates = result.design.session.placed.filter { it.component.logic != null }
        assertTrue(gates.isNotEmpty())
        assertTrue(gates.all { it.component.category == CircuitCategory.PHOTONIC }, result.summary)
    }

    @Test
    fun missingGatesAreBuiltFromNand() {
        // Photonic XNOR exists, but a 3-input photonic AND does not: it must become a tree.
        val and3 = table(listOf("A", "B", "C"), listOf("F"), { b -> b.all { it } })
        val result = EdaLogicSynth.design(EdaDesign(), and3, EdaLogicSynth.Technology.PHOTONIC)
        val gates = result.design.session.placed.filter { it.component.logic == LogicFunction.AND }
        assertEquals(2, gates.size, result.summary)
    }

    @Test
    fun footprintPadsAreDistinct() {
        CircuitCatalog.allTypes.take(400).forEach { type ->
            val part = com.prism.launcher.circuits.PlacedCircuitComponent("p", type.component(0), com.prism.launcher.circuits.BoardHole(0, 0))
            val pads = EdaFootprints.of(part).pads.values
            assertEquals(pads.size, pads.toSet().size, "pads overlap on ${type.name}")
        }
    }

    @Test
    fun redesignNeverMakesThingsWorse() {
        CircuitLibrary.edaExamples.forEach { project ->
            val design = project.eda!!
            val (after, report) = EdaOptimizer.redesign(design)
            assertTrue(report.after.collisions <= report.before.collisions, "${project.name}: ${report}")
            assertEquals(design.session.wires.size, after.traces.size, "${project.name}: every wire has a trace")
        }
    }

    @Test
    fun catalogueAndExamples() {
        assertEquals(100, CircuitExtraCatalog.researchPhotonic.size)
        assertEquals(100, CircuitExtraCatalog.researchElectronic.size)
        assertEquals(CircuitCatalog.allTypes.size, CircuitCatalog.allTypes.map { it.id }.toSet().size, "type ids are unique")
        assertTrue(CircuitCatalog.allTypes.any { it.name == "Square Wave Generators" && it.archetype == ComponentArchetype.SIGNAL_SOURCE })
        assertEquals(13, CircuitLibrary.edaExamples.size)
        assertEquals(6, CircuitLibrary.edaExamples.count { it.eda?.substrate == EdaSubstrate.PCB })
        assertEquals(7, CircuitLibrary.edaExamples.count { it.eda?.substrate == EdaSubstrate.IC })

        // The SoC example: powered display, fed the shapes the program draws.
        val soc = CircuitLibrary.examples.first { it.id == "example-soc-amoled-shapes" }
        // Programs are stored per part number, and another test may have written its own for this
        // SoC; the example's own firmware is what this checks.
        val chip = soc.session.placed.first { it.component.programmable }.component
        com.prism.launcher.circuits.CircuitProgramStore.save(chip, com.prism.launcher.circuits.CircuitProgramLanguage.C, com.prism.launcher.circuits.ExamplePrograms.SHAPES)
        val sim = soc.session.simulate()
        val panel = soc.session.placed.first { it.component.typeName == "SUPERAMOLED Displays" }
        val out = sim.outputFor(panel.id)!!
        assertEquals(CircuitOutputKind.DISPLAY, out.kind)
        assertTrue(out.active, "panel powered")
        assertTrue((out.display?.commands?.size ?: 0) >= 10, "shapes drawn: ${out.display}")
    }

    @Test
    fun squareWaveBlinks() {
        val blinker = CircuitLibrary.edaExamples.first { it.id == "eda-pcb-555-blinker" }.session
        val led = blinker.placed.first { it.component.typeName == "Through-Hole LEDs" }
        val on = blinker.simulate(0.25).outputFor(led.id)?.active
        val off = blinker.simulate(0.75).outputFor(led.id)?.active
        assertEquals(true, on)
        assertEquals(false, off)
        // Pins: generator VCC/GND/OUT.
        val gen = blinker.placed.first { it.component.archetype == ComponentArchetype.SIGNAL_SOURCE }
        assertEquals(listOf(PinRole.POWER, PinRole.GROUND, PinRole.OUTPUT), CircuitPins.pinsFor(gen.component).map { it.role })
        assertTrue(blinker.wires.any { it.touches(CircuitNode.Pin(gen.id, "out")) })
        assertTrue(BoolExpr.Var("A").eval(mapOf("A" to true)))
    }

    private fun outputsOf(program: String, steps: Long): List<Int> {
        val m = com.prism.launcher.circuits.RiscVMachine(com.prism.launcher.circuits.RiscVAssembler.assemble(program))
        m.run(steps)
        return m.outputs.toList()
    }

    @Test
    fun riscvProgramsComputeTheRightThings() {
        val fib = outputsOf(com.prism.launcher.circuits.RiscVPrograms.FIBONACCI, 10_000)
        assertEquals(listOf(4181, 6765, 10946, 17711, 28657, 46368, 75025, 121393, 196418, 317811, 514229).takeLast(5), fib.takeLast(5))
        val primes = outputsOf(com.prism.launcher.circuits.RiscVPrograms.PRIMES, 200_000)
        assertEquals(listOf(59, 61, 67, 71, 73, 79, 83, 89, 97), primes.takeLast(9))
        val squares = outputsOf(com.prism.launcher.circuits.RiscVPrograms.SQUARES, 50_000)
        assertEquals((9..24).map { it * it }, squares)
    }

    /** Each RISC-V example's AMOLED shows its own core's live state and results. */
    @Test
    fun riscvExamplesDriveTheirDisplays() {
        mapOf(
            "eda-pcb-riscv-electronic" to "Electronic CMOS",
            "eda-pcb-riscv-silicon-photonic" to "Silicon photonic",
            "eda-ic-riscv-spaser" to "SPASER + GST",
        ).forEach { (id, technology) ->
            val project = CircuitLibrary.edaExamples.first { it.id == id }
            val session = project.session
            val display = session.placed.first { it.component.typeName == "AMOLED Displays" }
            session.simulate(0.0)
            val out = session.simulate(3.0).outputFor(display.id)!!
            assertTrue(out.active, "$id: display powered")
            val machine = out.display?.machine
            assertTrue(machine != null, "$id: display fed by the core (feed ${out.display})")
            assertEquals(technology, machine.technology)
            assertEquals(null, machine.error)
            assertTrue(machine.outputs.isNotEmpty(), "$id: the program has produced results")
            val scene = com.prism.launcher.circuits.DisplayRenderer.scene(display.component, out)
            assertTrue(scene.items.size > 10, "$id: the AMOLED draws the machine")
            assertTrue(project.eda!!.traces.size == session.wires.size)
        }
        // The SPASER design: write SPASERs fire at the GST cache and RAM cells.
        val spaser = CircuitLibrary.edaExamples.first { it.id == "eda-ic-riscv-spaser" }.session
        val links = spaser.simulate(1.0).spaserLinks
        val gst = spaser.placed.filter { it.component.typeName.contains("GST") }.map { it.id }.toSet()
        assertTrue(links.count { it.receiverId in gst } >= 2, "SPASERs fire at both GST blocks: $links")
    }

    /** Every display technology shows what it is fed, not its name. */
    @Test
    fun everyDisplayShowsItsSignal() {
        val displays = CircuitCatalog.allTypes.filter { it.archetype == ComponentArchetype.DISPLAY }
        assertTrue(displays.size >= 8)
        displays.forEach { type ->
            (0 until 4).forEach { index ->
                val component = type.component(index)
                var d = EdaDesign()
                d = d.withPart("PSU1", CircuitCatalog.typeNamed("Bench Power Supplies")!!.component(2), com.prism.launcher.circuits.BoardHole(-10, 0))
                d = d.withPart("GEN1", CircuitCatalog.typeNamed("Square Wave Generators")!!.component(0), com.prism.launcher.circuits.BoardHole(0, -8))
                d = d.withPart("D1", component, com.prism.launcher.circuits.BoardHole(0, 4))
                fun pin(id: String, role: PinRole, i: Int = 0): CircuitNode.Pin {
                    val part = d.session.placedById(id)!!
                    return CircuitNode.Pin(id, CircuitPins.pinsFor(part.component).filter { it.role == role }[i].id)
                }
                val plus = pin("PSU1", PinRole.POWER); val minus = pin("PSU1", PinRole.GROUND)
                d = d.withTrace(plus, pin("GEN1", PinRole.POWER), com.prism.launcher.circuits.TraceKind.ELECTRICAL)
                d = d.withTrace(minus, pin("GEN1", PinRole.GROUND), com.prism.launcher.circuits.TraceKind.ELECTRICAL)
                d = d.withTrace(plus, pin("D1", PinRole.POWER), com.prism.launcher.circuits.TraceKind.ELECTRICAL)
                d = d.withTrace(minus, pin("D1", PinRole.GROUND), com.prism.launcher.circuits.TraceKind.ELECTRICAL)
                d = d.withTrace(pin("GEN1", PinRole.OUTPUT), pin("D1", PinRole.SIGNAL), com.prism.launcher.circuits.TraceKind.ELECTRICAL)
                val out = d.session.simulate(0.25).outputFor("D1")!!
                assertTrue(out.active, "${component.name}: powered")
                assertTrue(out.display?.signals?.isNotEmpty() == true, "${component.name}: sees the generator (${out.display})")
                val scene = com.prism.launcher.circuits.DisplayRenderer.scene(component, out)
                assertTrue(scene.items.isNotEmpty(), "${component.name}: draws something")
                assertTrue(scene.items.none { it is com.prism.launcher.circuits.DisplayItem.Label && it.text == "NO SIGNAL" }, "${component.name}: shows the signal")
            }
        }
    }

    @Test
    fun rotatedFootprintsKeepDistinctPadsOnTheirEdges() {
        val part = com.prism.launcher.circuits.PlacedCircuitComponent("u", CircuitCatalog.typeNamed("RISC-V RV32I Processor Cores")!!.component(0), com.prism.launcher.circuits.BoardHole(5, 5))
        val pinsCount = CircuitPins.pinsFor(part.component).size
        for (o in 0 until 8) {
            val fp = EdaFootprints.at(part, 5, 5, o)
            assertEquals(pinsCount, fp.pads.values.toSet().size, "orientation $o")
            fp.pads.values.forEach { p ->
                val onEdge = p.x == fp.left - 1 || p.x == fp.right + 1 || p.y == fp.top - 1 || p.y == fp.bottom + 1
                assertTrue(onEdge, "orientation $o: pad $p is on the body's edge (${fp.left},${fp.top})-(${fp.right},${fp.bottom})")
            }
        }
    }

    @Test
    fun stackedPartsAreJoinedByAShortVerticalRoute() {
        var d = EdaDesign()
        val gate = CircuitCatalog.typeNamed("AND Gates")!!.component(0)
        d = d.withPart("U1", gate, com.prism.launcher.circuits.BoardHole(0, 0), d.layers[0].id)
        d = d.withPart("U2", gate, com.prism.launcher.circuits.BoardHole(0, 0), d.layers[1].id)
        val y = CircuitPins.pinsFor(gate).first { it.role == PinRole.OUTPUT }.id
        val a = CircuitPins.pinsFor(gate).first { it.role == PinRole.SIGNAL }.id
        d = d.withTrace(CircuitNode.Pin("U1", y), CircuitNode.Pin("U2", a), com.prism.launcher.circuits.TraceKind.ELECTRICAL)
        val routed = com.prism.launcher.circuits.Eda3D.routeAll(d.with3d(true))
        val trace = routed.traces.values.single()
        assertTrue(!trace.conflicted, "routed cleanly")
        assertTrue(trace.path3.isNotEmpty())
        assertTrue(trace.path3.map { it.z }.toSet().size > 1, "the route climbs between tiers: ${trace.path3}")
        // Directly above each other: the 3D route is far shorter than going round in 2D would be.
        assertTrue(com.prism.launcher.circuits.Eda3D.length(trace.path3) < 12.0, "length ${com.prism.launcher.circuits.Eda3D.length(trace.path3)}")
    }

    @Test
    fun redesignIn3dNeverMakesThingsWorse() {
        listOf("eda-pcb-full-adder", "eda-pcb-555-blinker", "eda-ic-half-adder", "eda-pcb-optical-link").forEach { id ->
            val design = CircuitLibrary.edaExamples.first { it.id == id }.eda!!
            val (after, report) = com.prism.launcher.circuits.Eda3D.redesign(design)
            assertTrue(report.after.collisions <= report.before.collisions, "$id: $report")
            assertEquals(design.session.wires.size, after.traces.size, "$id: every wire has a trace")
            assertTrue(after.traces.values.all { it.path3.isNotEmpty() }, "$id: every trace has a 3D route")
            assertTrue(after.mode3d)
            // The scene builds and has a block per part.
            assertEquals(after.session.placed.size, com.prism.launcher.circuits.Eda3DScene.build(after, null).boxes.size)
        }
    }
}
