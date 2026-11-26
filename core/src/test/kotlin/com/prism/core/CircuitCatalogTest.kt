package com.prism.core

import com.prism.core.json.JSONObject
import com.prism.launcher.agentic.AgenticBuiltinTools
import com.prism.launcher.circuits.BoardHole
import com.prism.launcher.circuits.BoardSide
import com.prism.launcher.circuits.CircuitAgentTools
import com.prism.launcher.circuits.CircuitCatalog
import com.prism.launcher.circuits.CircuitCategory
import com.prism.launcher.circuits.CircuitLibrary
import com.prism.launcher.circuits.CircuitRails
import com.prism.launcher.circuits.CircuitNode
import com.prism.launcher.circuits.CircuitComponent
import com.prism.launcher.circuits.CircuitOutputKind
import com.prism.launcher.circuits.CircuitPins
import com.prism.launcher.circuits.CircuitProgramLanguage
import com.prism.launcher.circuits.CircuitProgramStore
import com.prism.launcher.circuits.CircuitSession
import com.prism.launcher.circuits.MeterMode
import com.prism.launcher.circuits.PowerRail
import com.prism.launcher.circuits.RailKind
import com.prism.launcher.circuits.SpaserField
import com.prism.launcher.circuits.SpaserMode
import com.prism.launcher.circuits.power
import com.prism.launcher.circuits.simulate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CircuitCatalogTest {

    @Test
    fun catalogueHasAThousandDistinctTypesAndAThousandPartsPerType() {
        val types = CircuitCatalog.types
        assertEquals(1_000, types.size)
        assertEquals(1_000, types.map { it.id }.distinct().size)
        assertEquals(1_000, types.map { it.name }.distinct().size)

        val fpga = types.first { it.name == "FPGAs" }
        assertTrue(fpga.programmable)
        assertEquals(1_000, fpga.components(0, 1_000).size)
        assertEquals(1_000, fpga.components(0, 1_000).map { it.name }.distinct().size)
        assertEquals("XC7A35T", fpga.component(0).name)
    }

    @Test
    fun searchPagesOnlyTheRequestedSlice() {
        assertEquals(4, CircuitCatalog.page("regulator", 0, 4).size)
        assertTrue(CircuitCatalog.matching("regulator").size >= 4)
        assertTrue(CircuitCatalog.page("FPGA", 0, 4).all { it.name.contains("FPGA") })
    }

    @Test
    fun theRequestedSpecialFamiliesAreInTheCatalogueAndSearchable() {
        val names = CircuitCatalog.specialTypes.map { it.name }
        assertTrue("Bench Power Supplies" in names)
        assertTrue("Battery Holders" in names)
        assertTrue("Blu-ray Optical Pickup Units" in names)
        assertTrue("Infrared Optical Pickup Units" in names)
        assertTrue("Through-Hole LEDs" in names)
        assertTrue("8-Bit Displays" in names)
        assertTrue("TFT LCD Displays" in names)
        assertTrue("TFT OLED Displays" in names)
        assertTrue("AMOLED Displays" in names)
        assertTrue("SUPERAMOLED Displays" in names)
        assertEquals(1_000, CircuitCatalog.types.size)
        assertEquals(
            CircuitCatalog.types.size + CircuitCatalog.specialTypes.size +
                CircuitCatalog.researchTypes.size + CircuitCatalog.spaserTypes.size +
                com.prism.launcher.circuits.CircuitExtraCatalog.electronics.size +
                com.prism.launcher.circuits.CircuitExtraCatalog.logicGates.size +
                com.prism.launcher.circuits.CircuitExtraCatalog.riscvElectronic.size +
                com.prism.launcher.circuits.CircuitExtraCatalog.riscvSiliconPhotonic.size +
                com.prism.launcher.circuits.CircuitExtraCatalog.riscvSpaser.size +
                com.prism.launcher.circuits.CircuitExtraCatalog.researchPhotonic.size +
                com.prism.launcher.circuits.CircuitExtraCatalog.researchElectronic.size,
            CircuitCatalog.allTypes.size,
        )
        assertTrue(CircuitCatalog.matching("Blu-ray").isNotEmpty())
        assertTrue(CircuitCatalog.matching("SUPERAMOLED").isNotEmpty())
        assertTrue(CircuitCatalog.matching("Bench Power").isNotEmpty())
    }

    @Test
    fun everySpecialPartHasPinsAndARealWorldAppearance() {
        val required = listOf(
            "Bench Power Supplies" to 3,
            "Blu-ray Optical Pickup Units" to 10,
            "Infrared Optical Pickup Units" to 10,
            "Through-Hole LEDs" to 2,
            "TFT LCD Displays" to 9,
            "AMOLED Displays" to 9,
            "8-Bit Displays" to 5,
        )
        required.forEach { (name, minimumPins) ->
            val type = CircuitCatalog.allTypes.first { it.name == name }
            val pins = CircuitPins.pinsFor(type.component(0))
            assertTrue(pins.size >= minimumPins, "$name has only ${pins.size} pins")
        }
    }

    @Test
    fun tappingTwoNetsCreatesAWireAndDoesNotDuplicateIt() {
        val a = CircuitNode.Hole(BoardHole(2, 3))
        val b = CircuitNode.Hole(BoardHole(8, 3))
        val once = CircuitSession().withWire(a, b)
        val twice = once.withWire(b, a)
        assertEquals(1, once.wires.size)
        assertEquals(1, twice.wires.size)
        assertEquals(a.key, once.wires[0].from.key)
        assertEquals(b.key, once.wires[0].to.key)
    }

    @Test
    fun removingAComponentAlsoRemovesItsPinWires() {
        val led = CircuitCatalog.allTypes.first { it.name == "Through-Hole LEDs" }.component(0)
        val session = CircuitSession()
            .place("led", led, BoardHole(1, 1))
            .withWire(
                CircuitNode.Pin("led", "a"),
                CircuitNode.Rail(PowerRail(BoardSide.LEFT, RailKind.VCC), 1),
            )
        assertEquals(1, session.wires.size)
        assertEquals(0, session.remove("led").wires.size)
    }

    @Test
    fun meterNeedsBothProbesAndMovesWithTheSession() {
        assertNull(CircuitSession().reading(MeterMode.VOLTAGE))
        val placed = CircuitCatalog.types.first().component(0)
        val session = CircuitSession()
            .withPlaced(placed, BoardHole(2, 3))
            .withVcc(BoardHole(2, 3))
        assertNull(session.reading(MeterMode.VOLTAGE))
        val complete = session.withGnd(BoardHole(8, 3))
        assertNotNull(complete.reading(MeterMode.VOLTAGE))
        assertTrue(complete.reading(MeterMode.VOLTAGE)!!.display.endsWith(" V"))
        assertEquals(1, complete.placed.size)
    }

    @Test
    fun aCircuitStaysUnpoweredUntilASourceHasTwoPinsOnDifferentNets() {
        val psu = CircuitCatalog.allTypes.first { it.name == "Bench Power Supplies" }.component(2)
        val led = CircuitCatalog.allTypes.first { it.name == "Through-Hole LEDs" }.component(0)
        val railVcc = CircuitNode.Rail(PowerRail(BoardSide.LEFT, RailKind.VCC), 0)
        val railGnd = CircuitNode.Rail(PowerRail(BoardSide.LEFT, RailKind.GND), 0)

        var session = CircuitSession()
            .place("psu", psu, BoardHole(0, 0))
            .place("led", led, BoardHole(3, 0))
        assertFalse(session.power().isPowered)

        session = session.withWire(CircuitNode.Pin("psu", "v_plus"), railVcc)
        assertFalse(session.power().isPowered, "one source terminal is not a circuit")

        session = session.withWire(CircuitNode.Pin("psu", "v_minus"), railGnd)
        assertTrue(session.power().isPowered)
        assertTrue(session.power().energizedRails.contains(PowerRail(BoardSide.LEFT, RailKind.VCC)))
        assertEquals(5.0, session.power().voltage)

        assertFalse(session.power().isPowered("led"))
        session = session
            .withWire(CircuitNode.Pin("led", "a"), railVcc)
            .withWire(CircuitNode.Pin("led", "k"), railGnd)
        assertTrue(session.power().isPowered("led"))
    }

    @Test
    fun theLibraryHasElevenExamplesIncludingTheBluRayLaserDriver() {
        val examples = CircuitLibrary.examples
        assertEquals(11, examples.size)
        assertEquals(11, examples.map { it.id }.distinct().size)
        assertTrue(examples.any { it.name == "Blu-ray OPU Laser Driver" })
        examples.forEach { project ->
            assertTrue(project.session.placed.isNotEmpty(), "${project.name} has no parts")
            assertTrue(project.session.wires.isNotEmpty(), "${project.name} has no wires")
            assertTrue(project.session.power().isPowered, "${project.name} is not powered")
        }
    }

    @Test
    fun everyCircuitToolIsRegisteredAndBuildsAWorkingCircuit() {
        val builtInNames = AgenticBuiltinTools.ALL.map { it.name }.toSet()
        assertTrue(builtInNames.containsAll(CircuitAgentTools.ALL_IDS))

        val made = CircuitAgentTools.execute(
            CircuitAgentTools.MAKE_CIRCUIT,
            JSONObject(
                """
                {"name":"Test Bench LED","description":"A supply and one LED.",
                 "parts":[
                   {"key":"psu","type":"Bench Power Supplies","part":"PSU-5V-3A","column":0,"row":0},
                   {"key":"led","type":"Through-Hole LEDs","part":"LED-5MM-RED","column":3,"row":0}
                 ],
                 "wires":[
                   {"from":{"kind":"rail","side":"left","rail":"vcc","row":0},"to":{"kind":"pin","component":"psu","pin":"V+"}},
                   {"from":{"kind":"rail","side":"left","rail":"gnd","row":0},"to":{"kind":"pin","component":"psu","pin":"V-"}},
                   {"from":{"kind":"pin","component":"led","pin":"A"},"to":{"kind":"rail","side":"left","rail":"vcc","row":0}},
                   {"from":{"kind":"pin","component":"led","pin":"K"},"to":{"kind":"rail","side":"left","rail":"gnd","row":0}}
                 ]}
                """.trimIndent(),
            ),
        )
        assertTrue(made.startsWith("Created circuit"), made)

        val listed = CircuitAgentTools.execute(CircuitAgentTools.LIST_COMPONENTS, JSONObject())
        assertTrue(listed.contains("PSU-5V-3A"), listed)
        assertTrue(listed.contains("LED-5MM-RED"), listed)

        val powerCheck = CircuitAgentTools.execute(CircuitAgentTools.CHECK_POWER, JSONObject())
        assertTrue(powerCheck.contains("POWERED"), powerCheck)

        val exported = CircuitAgentTools.execute(CircuitAgentTools.EXPORT_CIRCUIT, JSONObject())
        assertTrue(exported.contains("\"components\""), exported)
        assertTrue(exported.contains("\"wires\""), exported)
    }

    @Test
    fun researchCatalogAddsAtLeastOneHundredPhotonicAndElectronicTypes() {
        val research = CircuitCatalog.researchTypes
        assertTrue(research.count { it.category == CircuitCategory.PHOTONIC } >= 100)
        assertTrue(research.count { it.category != CircuitCategory.PHOTONIC } >= 100)
        assertTrue(CircuitCatalog.spaserTypes.size >= 48)
        assertTrue(CircuitCatalog.spaserTypes.any { it.spaser?.field == SpaserField.NEAR })
        assertTrue(CircuitCatalog.spaserTypes.any { it.spaser?.field == SpaserField.FAR })
        assertTrue(CircuitCatalog.spaserTypes.any { it.spaser?.mode == SpaserMode.RECEIVER })
        assertEquals(48, CircuitCatalog.spaserTypes.size)
    }

    @Test
    fun proceduralRailsKeepTheSameElectricalNetAtEveryLane() {
        val first = CircuitNode.Rail(PowerRail(BoardSide.LEFT, RailKind.VCC), 4, CircuitRails.defaultColumn(PowerRail(BoardSide.LEFT, RailKind.VCC)))
        val second = CircuitNode.Rail(PowerRail(BoardSide.LEFT, RailKind.VCC), 9, CircuitRails.columnFor(PowerRail(BoardSide.LEFT, RailKind.VCC), 2))
        assertEquals(first.key, second.key)
        assertTrue(CircuitRails.columnFor(PowerRail(BoardSide.LEFT, RailKind.VCC), 1) > first.column!!)
    }

    @Test
    fun outputsRespectLedForwardVoltageAndLaserAndOpuDriveCurrent() {
        val lowSource = CircuitCatalog.allTypes.first { it.name == "Battery Holders" }.component(1)
        val fiveVoltSource = CircuitCatalog.allTypes.first { it.name == "Bench Power Supplies" }.component(2)
        val led = CircuitCatalog.allTypes.first { it.name == "Through-Hole LEDs" }.component(0)
        val laser = CircuitCatalog.allTypes.first { it.name == "Laser Diodes" }.component(0)
        val opu = CircuitCatalog.allTypes.first { it.name == "Infrared Optical Pickup Units" }.component(0)

        fun drive(source: CircuitComponent, part: CircuitComponent, id: String, positive: String, negative: String) =
            CircuitSession()
                .place("src", source, BoardHole(0, 0))
                .place(id, part, BoardHole(3, 0))
                .withWire(CircuitNode.Pin("src", "v_plus"), CircuitNode.Pin(id, positive))
                .withWire(CircuitNode.Pin("src", "v_minus"), CircuitNode.Pin(id, negative))
                .simulate()

        val dimLed = drive(lowSource, led, "led", "a", "k").outputFor("led")!!
        val brightLed = drive(fiveVoltSource, led, "led", "a", "k").outputFor("led")!!
        assertFalse(dimLed.active, "1.5 V is below a red LED forward voltage")
        assertTrue(brightLed.active, "5 V should light a red LED")
        assertTrue(brightLed.current > dimLed.current)

        val darkLaser = drive(lowSource, laser, "laser", "a", "k").outputFor("laser")!!
        val litLaser = drive(fiveVoltSource, laser, "laser", "a", "k").outputFor("laser")!!
        assertFalse(darkLaser.active, "1.5 V cannot reach the laser threshold")
        assertTrue(litLaser.active, "5 V should drive the laser past threshold")
        assertTrue(litLaser.current >= 0.015)

        val darkOpu = drive(lowSource, opu, "opu", "vcc", "gnd").outputFor("opu")!!
        val litOpu = drive(fiveVoltSource, opu, "opu", "vcc", "gnd").outputFor("opu")!!
        assertFalse(darkOpu.active, "1.5 V cannot reach the OPU laser threshold")
        assertTrue(litOpu.active, "5 V should drive the OPU laser past threshold")
        assertTrue(litOpu.current >= 0.025)
    }

    @Test
    fun aDisplayShowsWhatAConnectedProgrammedSocPrints() {
        val psu = CircuitCatalog.allTypes.first { it.name == "Bench Power Supplies" }.component(2)
        val soc = CircuitCatalog.allTypes.first { it.name == "System-on-a-Chip Devices" }.component(0)
        val screen = CircuitCatalog.allTypes.first { it.name == "TFT LCD Displays" }.component(0)
        CircuitProgramStore.save(
            soc,
            CircuitProgramLanguage.C,
            "int main(void) { printf(\"Hello Prism\"); drawRect(10, 10, 40, 20); return 0; }",
        )

        val vcc = CircuitNode.Rail(PowerRail(BoardSide.LEFT, RailKind.VCC), 0)
        val gnd = CircuitNode.Rail(PowerRail(BoardSide.LEFT, RailKind.GND), 0)
        val session = CircuitSession()
            .place("psu", psu, BoardHole(0, 0))
            .place("soc", soc, BoardHole(4, 0))
            .place("screen", screen, BoardHole(8, 0))
            .withWire(CircuitNode.Pin("psu", "v_plus"), vcc)
            .withWire(CircuitNode.Pin("psu", "v_minus"), gnd)
            .withWire(CircuitNode.Pin("soc", "vcc"), vcc)
            .withWire(CircuitNode.Pin("soc", "gnd"), gnd)
            .withWire(CircuitNode.Pin("screen", "vcc"), vcc)
            .withWire(CircuitNode.Pin("screen", "gnd"), gnd)
            .withWire(CircuitNode.Pin("screen", "sda"), CircuitNode.Pin("soc", "io0"))

        val display = session.simulate().outputFor("screen")
        assertNotNull(display)
        assertTrue(display.active)
        assertEquals("Hello Prism", display.text)
        assertTrue(display.display?.commands?.isNotEmpty() == true, "drawRect should produce a display command")
    }

    @Test
    fun liveSimulationLightsTheLedAndMovesElectronsTowardThePositiveTerminal() {
        val psu = CircuitCatalog.allTypes.first { it.name == "Bench Power Supplies" }.component(2)
        val led = CircuitCatalog.allTypes.first { it.name == "Through-Hole LEDs" }.component(0)
        val session = CircuitSession()
            .place("psu", psu, BoardHole(0, 0))
            .place("led", led, BoardHole(3, 0))
            .withWire(CircuitNode.Pin("psu", "v_minus"), CircuitNode.Pin("led", "k"))
            .withWire(CircuitNode.Pin("led", "a"), CircuitNode.Pin("psu", "v_plus"))

        val simulation = session.simulate()
        assertTrue(simulation.power.isPowered)
        val output = simulation.outputFor("led")
        assertNotNull(output)
        assertEquals(CircuitOutputKind.LED, output.kind)
        assertTrue(output.level > 0f, "a red LED on 5 V should light")

        val negativeWire = session.wires.first { it.from.key == CircuitNode.Pin("psu", "v_minus").key }
        val positiveWire = session.wires.first { it.from.key == CircuitNode.Pin("led", "a").key }
        assertEquals(1, simulation.directionFor(negativeWire), "electrons leave the negative terminal")
        assertEquals(1, simulation.directionFor(positiveWire), "electrons flow from the LED anode toward the positive terminal")
    }
}
