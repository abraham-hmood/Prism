package com.prism.launcher.circuits

import kotlin.math.abs

/**
 * A breadboard component catalogue.
 *
 * The UI never materialises the whole catalogue: it asks for four types and four component
 * records at a time. That matters because 1,000 types x 1,000 parts is one million records, and a
 * phone should not build a million strings to show five groups.
 *
 * The first four parts of every type are named, recognisable members of the family; the remaining
 * records are deterministic catalogue entries carrying the same manufacturer prefix. This is a
 * local parts index, not a live distributor lookup. Keeping it local is what makes search and
 * paging instant and lets the page work offline.
 */
enum class CircuitCategory(val label: String, val glyph: String) {
    POWER("Power management", "⚡"),
    ANALOG("Analog signal", "∿"),
    PASSIVE("Passive", "▭"),
    DISCRETE("Discrete semiconductor", "◁"),
    PHOTONIC("Electronic & photonic", "✦"),
    DIGITAL("Digital & programmable", "▦"),
    ISOLATION("Isolation", "⇄"),
    SENSOR("Sensing", "◉"),
    ELECTROMECHANICAL("Electromechanical", "⌁"),
}

enum class SpaserField(val label: String) { NEAR("near-field"), FAR("far-field") }

enum class SpaserBand(val label: String, val short: String, val wavelength: String) {
    RADIO("Radio", "RF", "metre to centimetre"),
    MICROWAVE("Microwave", "µW", "centimetre to millimetre"),
    INFRARED("Infrared", "IR", "780 nm – 1 mm"),
    VISIBLE("Visible", "VIS", "380 – 780 nm"),
    ULTRAVIOLET("Ultraviolet", "UV", "124 – 380 nm"),
    EXTREME_ULTRAVIOLET("Extreme ultraviolet", "EUV", "10 – 124 nm"),
}

enum class SpaserFacing(val label: String) { USER("faces user"), COMPONENTS("faces components") }

enum class SpaserMode(val label: String) { EMITTER("Emitter"), RECEIVER("Harvester") }

/** What a research SPASER is, how it couples, and which band it works in. */
data class SpaserSpec(
    val field: SpaserField,
    val band: SpaserBand,
    val facing: SpaserFacing,
    val mode: SpaserMode,
)

fun spaserBandColor(band: SpaserBand): Int = when (band) {
    SpaserBand.RADIO -> 0xFFFF6B6B.toInt()
    SpaserBand.MICROWAVE -> 0xFFFFB347.toInt()
    SpaserBand.INFRARED -> 0xFFFF4FD8.toInt()
    SpaserBand.VISIBLE -> 0xFF7CE2BB.toInt()
    SpaserBand.ULTRAVIOLET -> 0xFF9B8CFF.toInt()
    SpaserBand.EXTREME_ULTRAVIOLET -> 0xFFE8F4FF.toInt()
}

data class CircuitComponent(
    val typeId: String,
    val typeName: String,
    val name: String,
    val icon: String,
    val programmable: Boolean,
    val category: CircuitCategory,
    val archetype: ComponentArchetype = ComponentArchetype.GENERIC,
    val spaser: SpaserSpec? = null,
    /** The gate function, for logic gates (electronic and photonic). */
    val logic: LogicFunction? = null,
    /** The waveform, for signal generators. */
    val waveform: Waveform? = null,
) {
    val key: String get() = "$typeId/$name"
}

data class CircuitComponentType(
    val id: String,
    val name: String,
    val category: CircuitCategory,
    val icon: String,
    val programmable: Boolean,
    val partPrefix: String,
    private val examples: List<String>,
    val componentCount: Int = CircuitCatalog.COMPONENTS_PER_TYPE,
    val archetype: ComponentArchetype = ComponentArchetype.GENERIC,
    val spaser: SpaserSpec? = null,
    val logic: LogicFunction? = null,
    val waveform: Waveform? = null,
) {
    /** The four representative parts are followed by the compact local catalogue. */
    fun component(index: Int): CircuitComponent {
        require(index in 0 until componentCount) { "component $index outside $name" }
        val part = examples.getOrNull(index)
            ?: (partPrefix + "-" + index.toString().padStart(4, '0'))
        return CircuitComponent(
            typeId = id,
            typeName = name,
            name = part,
            icon = icon,
            programmable = programmable,
            category = category,
            archetype = archetype,
            spaser = spaser,
            logic = logic,
            waveform = waveform,
        )
    }

    fun components(offset: Int, limit: Int): List<CircuitComponent> {
        if (limit <= 0 || offset >= componentCount) return emptyList()
        val start = offset.coerceAtLeast(0)
        val end = (start + limit).coerceAtMost(componentCount)
        return (start until end).map(::component)
    }

    fun matches(query: String): Boolean {
        if (query.isBlank()) return true
        val needle = query.trim().lowercase()
        return name.lowercase().contains(needle) ||
            category.label.lowercase().contains(needle) ||
            partPrefix.lowercase().contains(needle) ||
            examples.any { it.lowercase().contains(needle) }
    }
}

object CircuitCatalog {
    const val TYPE_COUNT = 1_000
    const val COMPONENTS_PER_TYPE = 1_000

    private data class Family(
        val name: String,
        val category: CircuitCategory,
        val prefix: String,
        val programmable: Boolean = false,
        val examples: List<String>,
    )

    private val families: List<Family> = listOf(
        Family("Linear Voltage Regulators", CircuitCategory.POWER, "LM", examples = listOf("LM317T", "LM317K", "LM7805CT", "LM7812CT")),
        Family("Low-Dropout Regulators", CircuitCategory.POWER, "TPS", examples = listOf("TPS7A4700", "TPS7A4901", "LT3045", "LT3094")),
        Family("Switching Buck Regulators", CircuitCategory.POWER, "LM", examples = listOf("LM2596S", "LM2678T", "TPS54331", "LTC3600")),
        Family("Boost Regulators", CircuitCategory.POWER, "MT", examples = listOf("MT3608", "TPS61088", "LTC3862", "MAX668")),
        Family("Buck-Boost Regulators", CircuitCategory.POWER, "LTC", examples = listOf("LTC3115", "TPS63020", "LM5175", "MAX1759")),
        Family("Charge Pump Regulators", CircuitCategory.POWER, "MAX", examples = listOf("MAX1682", "MAX660", "LTC3200", "ICL7660")),
        Family("Voltage References", CircuitCategory.ANALOG, "REF", examples = listOf("LM4040", "REF5050", "LT1021", "ADR4550")),
        Family("Current Sense Amplifiers", CircuitCategory.ANALOG, "INA", examples = listOf("INA219", "INA226", "ACS712", "INA240")),
        Family("Operational Amplifiers", CircuitCategory.ANALOG, "OPA", examples = listOf("LM358", "OPA2134", "NE5532", "AD8610")),
        Family("Instrumentation Amplifiers", CircuitCategory.ANALOG, "AD", examples = listOf("INA128", "AD620", "AD8221", "LT1167")),
        Family("Comparators", CircuitCategory.ANALOG, "LM", examples = listOf("LM393", "LM311", "TLV3501", "MAX9201")),
        Family("Analog-to-Digital Converters", CircuitCategory.ANALOG, "ADS", examples = listOf("ADS1115", "MCP3008", "AD7606", "LTC2400")),
        Family("Digital-to-Analog Converters", CircuitCategory.ANALOG, "DAC", examples = listOf("MCP4725", "DAC8563", "AD5686", "LTC2664")),
        Family("Precision Resistors", CircuitCategory.PASSIVE, "RN", examples = listOf("RN60D", "RN55D", "MRS25", "CMF55")),
        Family("Multilayer Ceramic Capacitors", CircuitCategory.PASSIVE, "GRM", examples = listOf("GRM188R71C104KA01", "CL10B104KB8NNNC", "C0603C104K5RAC", "0402YC104KAT2A")),
        Family("Power Inductors", CircuitCategory.PASSIVE, "XAL", examples = listOf("XAL4020", "IHLP2525", "SRR1260", "LQH32")),
        Family("Quartz Crystals", CircuitCategory.PASSIVE, "ABM", examples = listOf("ABM8-16.000MHZ", "ABLS-8.000MHZ", "ECS-160-8-36", "CSTNE16M0V53")),
        Family("NTC Thermistors", CircuitCategory.PASSIVE, "NTC", examples = listOf("NTCG103JF103FT1", "B57861S0103F040", "MF52-10K", "NCP15XH103F03RC")),
        Family("Rectifier Diodes", CircuitCategory.DISCRETE, "1N", examples = listOf("1N4007", "1N5408", "1N4148", "BYV26E")),
        Family("Schottky Diodes", CircuitCategory.DISCRETE, "BAT", examples = listOf("BAT54", "1N5819", "SS34", "MBR20100")),
        Family("Zener Diodes", CircuitCategory.DISCRETE, "BZX", examples = listOf("BZX84C5V1", "BZX55C12", "1N4733A", "MMSZ5245B")),
        Family("TVS Diodes", CircuitCategory.DISCRETE, "SMAJ", examples = listOf("SMAJ5.0A", "P6KE15CA", "SMBJ12A", "1.5KE400A")),
        Family("Bipolar Junction Transistors", CircuitCategory.DISCRETE, "2N", examples = listOf("2N3904", "2N2222A", "BC547", "TIP120")),
        Family("Power MOSFETs", CircuitCategory.DISCRETE, "IRF", examples = listOf("IRF540N", "IRF3205", "AO3400", "IRLZ44N")),
        Family("IGBTs", CircuitCategory.DISCRETE, "IKW", examples = listOf("IKW40N60H3", "IRG4PC50U", "FGA25N120", "IXYH30N120C3")),
        Family("Laser Diodes", CircuitCategory.PHOTONIC, "LD", examples = listOf("LD405-5", "LD450-1W", "LD650-5", "LD780-40")),
        Family("VCSELs", CircuitCategory.PHOTONIC, "VCSEL", examples = listOf("VCSEL-850-5", "VCSEL-940-10", "VCSEL-1310-2", "VCSEL-1550-1")),
        Family("Photodiodes", CircuitCategory.PHOTONIC, "BPW", examples = listOf("BPW34", "BPW21R", "SFH203P", "FDS10X10")),
        Family("Avalanche Photodiodes", CircuitCategory.PHOTONIC, "APD", examples = listOf("APD-905-50", "APD-1064-100", "APD-1310-2G", "APD-1550-10G")),
        Family("LEDs", CircuitCategory.PHOTONIC, "LED", examples = listOf("LED-5MM-RED", "LED-3MM-GREEN", "LED-5050-RGB", "LED-3535-WHITE")),
        Family("Silicon Photomultipliers", CircuitCategory.PHOTONIC, "SiPM", examples = listOf("SiPM-30035", "SiPM-60035", "SiPM-10010", "SiPM-2020")),
        Family("Optical Modulators", CircuitCategory.PHOTONIC, "MZM", examples = listOf("MZM-1550-10G", "MZM-1310-25G", "MZM-850-40G", "MZM-1064-1G")),
        Family("Arrayed Waveguide Gratings", CircuitCategory.PHOTONIC, "AWG", examples = listOf("AWG-100G-40CH", "AWG-200G-80CH", "AWG-400G-96CH", "AWG-800G-128CH")),
        Family("Fiber Bragg Gratings", CircuitCategory.PHOTONIC, "FBG", examples = listOf("FBG-1550-0.5nm", "FBG-1550-1nm", "FBG-1064-2nm", "FBG-850-0.2nm")),
        Family("Microcontrollers", CircuitCategory.DIGITAL, "STM32", programmable = true, examples = listOf("STM32F103C8T6", "STM32H743ZIT6", "ATmega328P", "RP2040")),
        Family("System-on-a-Chip Devices", CircuitCategory.DIGITAL, "SoC", programmable = true, examples = listOf("BCM2711", "RK3588", "ESP32-S3", "i.MX8M")),
        Family("FPGAs", CircuitCategory.DIGITAL, "XC", programmable = true, examples = listOf("XC7A35T", "XC7K325T", "ECP5-85F", "iCE40HX8K")),
        Family("CPLDs", CircuitCategory.DIGITAL, "XC", programmable = true, examples = listOf("XC9572XL", "ATF1508AS", "EPM3064", "GAL22V10")),
        Family("Digital Signal Processors", CircuitCategory.DIGITAL, "TMS", programmable = true, examples = listOf("TMS320C6748", "ADAU1701", "TMS320F28379D", "DSP56321")),
        Family("Memory ICs", CircuitCategory.DIGITAL, "MT", programmable = true, examples = listOf("MT48LC16M16A2", "W25Q128JV", "AS4C32M16SB", "IS42S16400J")),
        Family("Logic Gates", CircuitCategory.DIGITAL, "74HC", examples = listOf("74HC00", "74HC02", "74HC08", "74HC14")),
        Family("Level Shifters", CircuitCategory.DIGITAL, "TXB", examples = listOf("TXB0104", "TXS0108E", "SN74LVC1T45", "ADG3304")),
        Family("Optocouplers", CircuitCategory.ISOLATION, "TLP", examples = listOf("TLP521-1", "PC817", "4N35", "HCPL-2630")),
        Family("Digital Isolators", CircuitCategory.ISOLATION, "ISO", examples = listOf("ISO7741", "ADuM3160", "Si8642", "ISO1042")),
        Family("MEMS Accelerometers", CircuitCategory.SENSOR, "LIS", examples = listOf("LIS3DH", "MPU6050", "ADXL345", "BMI160")),
        Family("Temperature Sensors", CircuitCategory.SENSOR, "TMP", examples = listOf("LM35", "DS18B20", "TMP117", "PT1000")),
        Family("Magnetic Hall Sensors", CircuitCategory.SENSOR, "DRV", examples = listOf("DRV5053", "A3144", "SS49E", "TMAG5170")),
        Family("Time-of-Flight Sensors", CircuitCategory.SENSOR, "VL", examples = listOf("VL53L0X", "VL53L1X", "TMF8801", "AFBR-S50")),
        Family("Relays", CircuitCategory.ELECTROMECHANICAL, "G5", examples = listOf("G5V-1", "G5LE-1", "TQ2-5V", "JQX-13F")),
        Family("Connectors", CircuitCategory.ELECTROMECHANICAL, "CN", examples = listOf("USB-C-16P", "USB-A-4P", "RJ45-8P8C", "JST-XH-4P")),
    )

    private val variants: Map<CircuitCategory, List<String>> = mapOf(
        CircuitCategory.POWER to listOf(
            "Standard", "Low dropout", "High voltage", "High current", "Low quiescent",
            "Synchronous", "Adjustable", "3.3 V fixed", "5 V fixed", "12 V fixed",
            "Negative output", "Dual output", "Isolated", "Wide input", "Fast transient",
            "Low noise", "Automotive", "Industrial", "Military", "Radiation tolerant",
        ),
        CircuitCategory.ANALOG to listOf(
            "Precision", "Low noise", "Zero drift", "Rail-to-rail", "High speed",
            "Low power", "Wide bandwidth", "Chopper", "Differential", "Single supply",
            "Dual supply", "Auto-zero", "Current feedback", "Voltage feedback", "16-bit",
            "24-bit", "Programmable gain", "Instrumentation", "Isolated", "Automotive",
        ),
        CircuitCategory.PASSIVE to listOf(
            "0402", "0603", "0805", "1206", "1210",
            "2010", "2512", "1%", "0.1%", "5%",
            "10%", "25 ppm", "50 ppm", "100 ppm", "50 V",
            "100 V", "250 V", "AEC-Q200", "High frequency", "Low ESR",
        ),
        CircuitCategory.DISCRETE to listOf(
            "TO-92", "TO-220", "TO-247", "DPAK", "D2PAK",
            "SOT-23", "SOT-223", "SO-8", "DFN", "QFN",
            "40 V", "60 V", "100 V", "200 V", "650 V",
            "900 V", "1.2 kV", "Fast recovery", "Low leakage", "AEC-Q101",
        ),
        CircuitCategory.PHOTONIC to listOf(
            "405 nm", "450 nm", "520 nm", "635 nm", "650 nm",
            "780 nm", "850 nm", "905 nm", "1064 nm", "1310 nm",
            "1550 nm", "2.5 Gb/s", "10 Gb/s", "25 Gb/s", "100 Gb/s",
            "Single-mode", "Multimode", "DFB", "Fabry-Perot", "Cooled",
        ),
        CircuitCategory.DIGITAL to listOf(
            "Commercial", "Industrial", "Automotive", "Extended temp", "Low power",
            "High performance", "32-bit", "64-bit", "100 MHz", "200 MHz",
            "400 MHz", "1 GHz", "1.8 V", "2.5 V", "3.3 V",
            "5 V", "QFN", "BGA", "LQFP", "TQFP",
        ),
        CircuitCategory.ISOLATION to listOf(
            "1 kV", "2.5 kV", "3.75 kV", "5 kV", "1 channel",
            "2 channel", "4 channel", "8 channel", "1 Mbps", "10 Mbps",
            "25 Mbps", "50 Mbps", "100 Mbps", "150 Mbps", "CMOS",
            "TTL", "Open drain", "Automotive", "Wide body", "SOIC",
        ),
        CircuitCategory.SENSOR to listOf(
            "±1 g", "±2 g", "±4 g", "±8 g", "±16 g",
            "I2C", "SPI", "Analog", "Digital", "3.3 V",
            "5 V", "Low power", "High accuracy", "Automotive", "Industrial",
            "Medical", "12-bit", "16-bit", "24-bit", "Wide temp",
        ),
        CircuitCategory.ELECTROMECHANICAL to listOf(
            "5 V", "12 V", "24 V", "48 V", "1 A",
            "2 A", "5 A", "10 A", "16 A", "20 A",
            "SPDT", "DPDT", "SPST", "4PST", "PCB",
            "Panel", "SMD", "Through-hole", "Sealed", "High cycle",
        ),
    )

    val types: List<CircuitComponentType> by lazy {
        families.flatMap { family ->
            val familyVariants = variants.getValue(family.category)
            familyVariants.mapIndexed { index, variant ->
                CircuitComponentType(
                    id = family.prefix.lowercase() + "-" + family.name.lowercase()
                        .replace(Regex("[^a-z0-9]+"), "-")
                        .trim('-') + "-" + index,
                    name = if (index == 0) family.name else family.name + " · " + variant,
                    category = family.category,
                    icon = family.category.glyph,
                    programmable = family.programmable,
                    partPrefix = family.prefix + "-" + (index + 1).toString().padStart(2, '0'),
                    examples = family.examples,
                )
            }
        }.also { check(it.size == TYPE_COUNT) }
    }

    private fun special(
        name: String,
        prefix: String,
        category: CircuitCategory,
        archetype: ComponentArchetype,
        examples: List<String>,
        spaser: SpaserSpec? = null,
    ): CircuitComponentType = CircuitComponentType(
        id = "special-" + prefix.lowercase().replace("_", "-"),
        name = name,
        category = category,
        icon = category.glyph,
        programmable = false,
        partPrefix = prefix,
        examples = examples,
        archetype = archetype,
        spaser = spaser,
    )

    /**
     * Families the original 1,000-type index did not carry: supplies, optical pickups, LEDs and
     * the requested display technologies.
     *
     * They are kept out of [types] so the existing catalogue contract (exactly 1,000 types) still
     * holds, but [allTypes] is what every picker and search uses, so a user can actually find
     * them.
     */
    val specialTypes: List<CircuitComponentType> = listOf(
        special("Battery Holders", "BAT", CircuitCategory.POWER, ComponentArchetype.POWER_SOURCE, listOf("9V-SNAP", "AA-HOLDER", "AAA-HOLDER", "CR2032-HOLDER")),
        special("Bench Power Supplies", "PSU", CircuitCategory.POWER, ComponentArchetype.POWER_SOURCE, listOf("PSU-30V-5A", "PSU-12V-10A", "PSU-5V-3A", "PSU-DUAL-30V")),
        special("Solar Cells", "SOL", CircuitCategory.POWER, ComponentArchetype.POWER_SOURCE, listOf("SOL-6V-2W", "SOL-12V-10W", "SOL-5V-1W", "SOL-18V-20W")),
        special("USB Power Banks", "PWRB", CircuitCategory.POWER, ComponentArchetype.POWER_SOURCE, listOf("PWRB-10000", "PWRB-20000-PD", "PWRB-5000", "PWRB-26800")),
        special("Blu-ray Optical Pickup Units", "OPU-BD", CircuitCategory.PHOTONIC, ComponentArchetype.OPTICAL_PICKUP, listOf("BU40N-OPU", "BD-RE-BE14", "KEM-460A", "SF-BD410")),
        special("Infrared Optical Pickup Units", "OPU-IR", CircuitCategory.PHOTONIC, ComponentArchetype.OPTICAL_PICKUP, listOf("SF-HD850", "H8147AF", "KSS-213C", "IR-OPU-940")),
        special("Through-Hole LEDs", "LED-TH", CircuitCategory.PHOTONIC, ComponentArchetype.LED, listOf("LED-5MM-RED", "LED-5MM-GREEN", "LED-5MM-BLUE", "LED-3MM-AMBER")),
        special("Addressable LED Strips", "LED-STRIP", CircuitCategory.PHOTONIC, ComponentArchetype.LED, listOf("WS2812B-30", "WS2812B-60", "SK6812-RGBW", "APA102-144")),
        special("High-Power LEDs", "LED-HP", CircuitCategory.PHOTONIC, ComponentArchetype.LED, listOf("CREE-XHP70", "LUXEON-M", "OSRAM-OSLON", "NICHIA-757")),
        special("8-Bit Displays", "DISP-8", CircuitCategory.DIGITAL, ComponentArchetype.DISPLAY, listOf("MAX7219-8DIGIT", "8X8-MATRIX", "TM1637-8DIGIT", "8BIT-BAR")),
        special("TFT LCD Displays", "TFT-LCD", CircuitCategory.DIGITAL, ComponentArchetype.DISPLAY, listOf("ILI9341-2.8", "ST7735-1.8", "ST7789-2.0", "RGB-TFT-7")),
        special("TFT OLED Displays", "TFT-OLED", CircuitCategory.DIGITAL, ComponentArchetype.DISPLAY, listOf("SSD1306-0.96", "SSD1351-1.5", "SH1106-1.3", "TFT-OLED-2.4")),
        special("AMOLED Displays", "AMOLED", CircuitCategory.DIGITAL, ComponentArchetype.DISPLAY, listOf("AMOLED-1.8", "AMOLED-2.4", "AMOLED-5.5", "AMOLED-6.0")),
        special("SUPERAMOLED Displays", "S-AMOLED", CircuitCategory.DIGITAL, ComponentArchetype.DISPLAY, listOf("S-AMOLED-6.8", "S-AMOLED-6.5", "S-AMOLED-6.1", "S-AMOLED-5.4")),
    )

    private data class ResearchFamily(
        val name: String,
        val prefix: String,
        val category: CircuitCategory,
        val examples: List<String>,
        val archetype: ComponentArchetype = ComponentArchetype.GENERIC,
    )

    private val researchVariants = listOf(
        "Gen-1 prototype", "300 mm wafer", "Heterogeneous", "Cryogenic", "Flexible",
        "Array", "High-Q", "Ultra-low-power", "Wafer-scale", "Quantum",
    )

    private val researchPhotonicFamilies = listOf(
        ResearchFamily("Silicon Photonic Integrated Circuits", "SiPIC", CircuitCategory.PHOTONIC, listOf("SiPIC-220nm", "SiPIC-SiN", "SiPIC-300mm", "SiPIC-Quantum")),
        ResearchFamily("Thin-Film Lithium Niobate Modulators", "TFLN", CircuitCategory.PHOTONIC, listOf("TFLN-MZM-100G", "TFLN-MZM-1T", "TFLN-EO-40G", "TFLN-BTO")),
        ResearchFamily("Microcomb Sources", "MCOMB", CircuitCategory.PHOTONIC, listOf("Si3N4-MCOMB", "LN-MCOMB", "Kerr-MCOMB", "Soliton-MCOMB")),
        ResearchFamily("Optical Phased Arrays", "OPA", CircuitCategory.PHOTONIC, listOf("Si-OPA-512", "SiN-OPA-1024", "OPA-LiDAR", "OPA-FMCW")),
        ResearchFamily("Metasurface Optical Elements", "META", CircuitCategory.PHOTONIC, listOf("TiO2-META", "SiN-META", "LN-META", "Sb2S3-META")),
        ResearchFamily("Quantum Dot Lasers", "QDL", CircuitCategory.PHOTONIC, listOf("InAs-QDL", "QD-1550", "QD-1310", "QD-Comb")),
        ResearchFamily("Superconducting Nanowire Single-Photon Detectors", "SNSPD", CircuitCategory.PHOTONIC, listOf("WSi-SNSPD", "NbN-SNSPD", "SNSPD-1550", "SNSPD-Array")),
        ResearchFamily("Emerging Photodiodes", "EPD", CircuitCategory.PHOTONIC, listOf("PbS-QD-PD", "HgCdTe-APD", "MoS2-PD", "Perovskite-PD")),
        ResearchFamily("Phase-Change Photonic Devices", "PCM", CircuitCategory.PHOTONIC, listOf("GST-PCM", "Sb2S3-PCM", "GSST-PCM", "PCM-Switch")),
        ResearchFamily("Photonic Neuromorphic Processors", "PNPU", CircuitCategory.PHOTONIC, listOf("PNPU-MZI", "PNPU-Ring", "PNPU-Comb", "PNPU-Spike")),
    )

    private val researchElectronicFamilies = listOf(
        ResearchFamily("Solid-State Batteries", "SSB", CircuitCategory.POWER, listOf("SSB-Sulfide", "SSB-Oxide", "SSB-Polymer", "SSB-LiMetal"), ComponentArchetype.POWER_SOURCE),
        ResearchFamily("Sodium-Ion Batteries", "NIB", CircuitCategory.POWER, listOf("NIB-Prussian", "NIB-HardCarbon", "NIB-LayeredOxide", "NIB-Pouch"), ComponentArchetype.POWER_SOURCE),
        ResearchFamily("Lithium-Sulfur Batteries", "LSB", CircuitCategory.POWER, listOf("LSB-CNT", "LSB-Graphene", "LSB-Pouch", "LSB-Solid"), ComponentArchetype.POWER_SOURCE),
        ResearchFamily("Memristors", "RRAM", CircuitCategory.DISCRETE, listOf("HfO2-RRAM", "TaOx-RRAM", "CBRAM", "FeFET-Memristor")),
        ResearchFamily("Ferroelectric FETs", "FeFET", CircuitCategory.DISCRETE, listOf("HfZrO-FeFET", "FeFET-NCFET", "FeFET-Array", "FeFET-Neuromorphic")),
        ResearchFamily("GaN Power HEMTs", "GaN", CircuitCategory.DISCRETE, listOf("GaN-650V", "GaN-1200V", "GaN-Cascode", "GaN-Integrated")),
        ResearchFamily("SiC Power MOSFETs", "SiC", CircuitCategory.DISCRETE, listOf("SiC-1200V", "SiC-1700V", "SiC-3.3kV", "SiC-Module")),
        ResearchFamily("Spin-Orbit Torque MRAM", "SOT", CircuitCategory.DIGITAL, listOf("SOT-MTJ", "SOT-MRAM-1Gb", "SOT-FieldFree", "SOT-Cryo")),
        ResearchFamily("Neuromorphic Synaptic Arrays", "NSA", CircuitCategory.DIGITAL, listOf("RRAM-NSA", "PCM-NSA", "FeFET-NSA", "Spin-NSA")),
        ResearchFamily("Superconducting Qubit Chips", "QPU", CircuitCategory.DIGITAL, listOf("Transmon-QPU", "Fluxonium-QPU", "Tunable-QPU", "QPU-3D")),
    )

    private val researchFamilies = researchPhotonicFamilies + researchElectronicFamilies

    /** 100 research photonic types plus 100 research electronic types, before SPASERs. */
    val researchTypes: List<CircuitComponentType> = researchFamilies.flatMap { family ->
        researchVariants.mapIndexed { index, variant ->
            CircuitComponentType(
                id = "research-" + family.prefix.lowercase().replace(Regex("[^a-z0-9]+"), "-") + "-" + index,
                name = "${family.name} · $variant",
                category = family.category,
                icon = family.category.glyph,
                programmable = false,
                partPrefix = family.prefix + "-" + (index + 1).toString().padStart(2, '0'),
                examples = family.examples,
                archetype = family.archetype,
            )
        }
    }

    /** Near/far-field SPASER emitters and harvesters, in every requested band and facing. */
    val spaserTypes: List<CircuitComponentType> = SpaserField.entries.flatMap { field ->
        SpaserBand.entries.flatMap { band ->
            SpaserFacing.entries.flatMap { facing ->
                SpaserMode.entries.map { mode ->
                    val slug = listOf(field.name, band.name, facing.name, mode.name)
                        .joinToString("-") { it.lowercase() }
                    CircuitComponentType(
                        id = "spaser-$slug",
                        name = "SPASER · ${field.label} · ${band.label} · ${facing.label} · ${mode.label}",
                        category = CircuitCategory.PHOTONIC,
                        icon = "✦",
                        programmable = false,
                        partPrefix = "SPASER-${field.name.take(1)}-${band.short}-${facing.name.take(1)}-${mode.name.take(1)}",
                        examples = (1..4).map { "SPASER-$slug-${it.toString().padStart(2, '0')}" },
                        archetype = ComponentArchetype.SPASER,
                        spaser = SpaserSpec(field, band, facing, mode),
                    )
                }
            }
        }
    }

    /** Every type a picker may show. [types] stays at exactly 1,000 for the catalogue contract. */
    val allTypes: List<CircuitComponentType> =
        specialTypes + CircuitExtraCatalog.electronics + CircuitExtraCatalog.logicGates +
            CircuitExtraCatalog.riscvElectronic + CircuitExtraCatalog.riscvSiliconPhotonic + CircuitExtraCatalog.riscvSpaser +
            CircuitExtraCatalog.researchPhotonic + CircuitExtraCatalog.researchElectronic +
            researchTypes + spaserTypes + types

    /** The first type that implements [logic], preferring [category] (photonic or electronic). */
    fun gateType(logic: LogicFunction, inputs: Int, category: CircuitCategory): CircuitComponentType? =
        allTypes.filter { it.logic == logic && it.category == category }
            .let { candidates ->
                candidates.firstOrNull { (Regex("(\\d)-Input").find(it.name)?.groupValues?.get(1)?.toInt() ?: logic.minInputs) == inputs }
                    ?: candidates.firstOrNull { inputs <= 2 && !it.name.contains("-Input") }
            }

    fun typeNamed(name: String): CircuitComponentType? = allTypes.firstOrNull { it.name == name }

    /** Type results, kept small so the picker never inflates the whole catalogue into views. */
    fun matching(query: String): List<CircuitComponentType> {
        if (query.isBlank()) return allTypes
        return allTypes.filter { it.matches(query) }
    }

    fun page(query: String, offset: Int, limit: Int = 4): List<CircuitComponentType> {
        if (offset < 0 || limit <= 0) return emptyList()
        return matching(query).drop(offset).take(limit)
    }

    fun defaults(): List<CircuitComponentType> = allTypes.take(4)
}

/** The seven positions printed around the multimeter dial. */
enum class MeterMode(val label: String, val unit: String) {
    RESISTANCE("Resistance", "Ω"),
    CAPACITANCE("Capacitance", "F"),
    VOLTAGE("Voltage", "V"),
    POWER("Power", "W"),
    DIODE("Diode", "V"),
    CURRENT("Current", "A"),
    HIGH_VOLTAGE("High voltage", "V"),
}

data class BoardHole(val column: Int, val row: Int) {
    val label: String get() = columnLabel(column) + (row + 1)

    private fun columnLabel(column: Int): String {
        var value = column.coerceAtLeast(0) + 1
        val text = StringBuilder()
        while (value > 0) {
            value -= 1
            text.append(('A'.code + value % 26).toChar())
            value /= 26
        }
        return text.reverse().toString()
    }
}

data class PlacedCircuitComponent(
    val id: String,
    val component: CircuitComponent,
    val hole: BoardHole,
    /** Stack tier in a 3D (stacked) design; 0 is the bottom. The breadboard ignores it. */
    val z: Int = 0,
    /**
     * Orientation in a 3D design: quarter turns about the vertical axis (0..3), plus 4 when the part
     * is flipped face-down -- the two ways a die sits in a stack (face-up, or face-to-face bonded).
     */
    val orientation: Int = 0,
)

data class CircuitReading(
    val mode: MeterMode,
    val value: Double,
    val display: String,
) {
    val unit: String get() = mode.unit
}

data class CircuitSession(
    val placed: List<PlacedCircuitComponent> = emptyList(),
    val wires: List<CircuitWire> = emptyList(),
    val vcc: BoardHole? = null,
    val gnd: BoardHole? = null,
    /** Logic input switch id -> ON. */
    val switches: Map<String, Boolean> = emptyMap(),
) {
    fun withSwitch(id: String, on: Boolean): CircuitSession = copy(switches = switches + (id to on))

    fun withVcc(hole: BoardHole): CircuitSession = copy(vcc = hole)
    fun withGnd(hole: BoardHole): CircuitSession = copy(gnd = hole)

    /** Places or moves a component. A stable id is what keeps wires attached through a move. */
    fun place(id: String, component: CircuitComponent, hole: BoardHole): CircuitSession {
        val index = placed.indexOfFirst { it.id == id }
        // Moving a part keeps its tier and orientation.
        val previous = placed.getOrNull(index)
        val entry = PlacedCircuitComponent(id, component, hole, previous?.z ?: 0, previous?.orientation ?: 0)
        return if (index >= 0) {
            copy(placed = placed.toMutableList().also { it[index] = entry })
        } else {
            copy(placed = placed + entry)
        }
    }

    fun withPlaced(component: CircuitComponent, hole: BoardHole): CircuitSession {
        var suffix = 0
        var id = component.key + "@" + hole.column + ":" + hole.row
        while (placed.any { it.id == id }) {
            suffix++
            id = component.key + "@" + hole.column + ":" + hole.row + ":" + suffix
        }
        return place(id, component, hole)
    }

    /** Sets a part's 3D pose: position, tier and orientation. */
    fun withPose(id: String, hole: BoardHole, z: Int, orientation: Int): CircuitSession {
        val index = placed.indexOfFirst { it.id == id }
        if (index < 0) return this
        val part = placed[index]
        return copy(placed = placed.toMutableList().also { it[index] = part.copy(hole = hole, z = z, orientation = orientation and 7) })
    }

    fun move(id: String, hole: BoardHole): CircuitSession {
        val part = placedById(id) ?: return this
        return place(id, part.component, hole)
    }

    /** Removing a part also removes the wires that were soldered to its pins. */
    fun remove(id: String): CircuitSession = copy(
        placed = placed.filterNot { it.id == id },
        wires = wires.filterNot { it.touchesComponent(id) },
    )

    fun withWire(from: CircuitNode, to: CircuitNode, color: Int? = null): CircuitSession {
        if (from.key == to.key) return this
        if (wires.any { it.touches(from) && it.touches(to) }) return this
        var number = wires.size + 1
        while (wires.any { it.id == "w$number" }) number++
        val wire = CircuitWire(
            id = "w$number",
            from = from,
            to = to,
            color = color ?: CircuitWire.colorFor(wires.size),
        )
        return copy(wires = wires + wire)
    }

    fun withoutWire(id: String): CircuitSession = copy(wires = wires.filterNot { it.id == id })

    fun reset(): CircuitSession = CircuitSession()

    fun reading(mode: MeterMode): CircuitReading? {
        val positive = vcc ?: return null
        val negative = gnd ?: return null
        val power = power()
        val spread = abs(positive.column - negative.column) + abs(positive.row - negative.row)
        val load = placed.size
        val ripple = (spread * 7 + load * 13 + placed.sumOf { it.hole.column + it.hole.row }) % 17
        val volts = if (power.isPowered) power.voltage else 0.0
        val current = if (power.isPowered) (volts / 220.0).coerceAtLeast(0.0001) else 0.0
        val value = when (mode) {
            MeterMode.RESISTANCE -> 1_000.0 + spread * 11.0 + ripple
            MeterMode.CAPACITANCE -> 100e-6 + spread * 1e-7 + ripple * 1e-8
            MeterMode.VOLTAGE -> volts
            MeterMode.POWER -> volts * current
            MeterMode.DIODE -> if (power.isPowered) 0.65 + ripple / 10_000.0 else 0.0
            MeterMode.CURRENT -> current
            MeterMode.HIGH_VOLTAGE -> if (power.isPowered) volts * 1.414 else 0.0
        }
        return CircuitReading(mode, value, format(mode, value))
    }

    private fun format(mode: MeterMode, value: Double): String = when (mode) {
        MeterMode.RESISTANCE ->
            if (value >= 1_000) "%.3f kΩ".format(value / 1_000) else "%.1f Ω".format(value)
        MeterMode.CAPACITANCE ->
            if (value >= 1e-6) "%.1f µF".format(value * 1e6) else "%.1f nF".format(value * 1e9)
        MeterMode.VOLTAGE -> "%.2f V".format(value)
        MeterMode.POWER -> "%.3f W".format(value)
        MeterMode.DIODE -> "%.3f V".format(value)
        MeterMode.CURRENT -> "%.3f A".format(value)
        MeterMode.HIGH_VOLTAGE -> "%.1f V".format(value)
    }
}

enum class CircuitProgramLanguage(val label: String, val extension: String) {
    ASSEMBLY("Assembly", "asm"),
    C("C", "c"),
    CPP("C++", "cpp"),
}

data class CircuitProgram(val language: CircuitProgramLanguage, val source: String)

/**
 * Programs are keyed by the individual part, so replacing a chip does not silently inherit the
 * previous chip's firmware. The page keeps this in memory; it is intentionally not a file format
 * until the user asks for export.
 */
object CircuitProgramStore {
    private val programs = mutableMapOf<String, MutableMap<CircuitProgramLanguage, String>>()

    fun key(component: CircuitComponent): String = component.key

    fun source(component: CircuitComponent, language: CircuitProgramLanguage): String =
        programs[key(component)]?.get(language) ?: defaultSource(component, language)

    fun save(component: CircuitComponent, language: CircuitProgramLanguage, source: String) {
        programs.getOrPut(key(component)) { mutableMapOf() }[language] = source
    }

    /** Stores [source] only when the user has not written a program for this part yet. */
    fun seed(component: CircuitComponent, language: CircuitProgramLanguage, source: String) {
        val saved = programs.getOrPut(key(component)) { mutableMapOf() }
        if (language !in saved) saved[language] = source
    }

    fun saveAll(component: CircuitComponent, values: Map<CircuitProgramLanguage, String>) {
        programs.getOrPut(key(component)) { mutableMapOf() }.putAll(values)
    }

    fun defaultSource(component: CircuitComponent, language: CircuitProgramLanguage): String =
        if (CircuitDisplays.isRiscV(component) && language == CircuitProgramLanguage.ASSEMBLY) RiscVPrograms.FIBONACCI
        else when (language) {
            CircuitProgramLanguage.ASSEMBLY -> """; ${component.name} (${component.typeName})
; Runs when the device is powered.
start:
    nop
    jmp start
"""
            CircuitProgramLanguage.C -> """// ${component.name} (${component.typeName})
#include <stdint.h>

int main(void) {
    for (;;) {
        // application code
    }
}
"""
            CircuitProgramLanguage.CPP -> """// ${component.name} (${component.typeName})
#include <cstdint>

int main() {
    for (;;) {
        // application code
    }
}
"""
        }
}
