package com.prism.launcher.circuits

/**
 * Parts added on top of the original catalogue:
 *
 * - [electronics]: everyday bench parts the board was missing -- square/sine/triangle/sawtooth/
 *   pulse/noise generators, function generators, 555 timers, clock and PWM sources, switches,
 *   potentiometers, electrolytics, motors, buzzers and more.
 * - [logicGates]: a 74HC-style gate family (2/3/4-input AND, OR, NAND, NOR, XOR, XNOR, NOT, buffer),
 *   which the truth-table designer synthesises with and the simulator evaluates.
 * - [researchPhotonic] / [researchElectronic]: 100 photonic and 100 electronic device families that
 *   are active research topics (2024-2026 literature): thin-film lithium niobate and barium titanate
 *   electro-optics, microcombs, heterogeneous lasers, integrated quantum light sources, photonic
 *   computing, all-optical logic (SOA-MZI and microring gates); 2D-channel CFETs, oxide and
 *   ultrawide-bandgap transistors, ferroelectric and spintronic memories, in-memory computing,
 *   superconducting and qubit electronics, new batteries and harvesters.
 *
 * Research parts are catalogue entries for design and simulation, not orderable products; their
 * part numbers are Prism's own (prefix + variant), not manufacturer numbers.
 */
object CircuitExtraCatalog {

    private fun type(
        name: String,
        prefix: String,
        category: CircuitCategory,
        examples: List<String>,
        archetype: ComponentArchetype = ComponentArchetype.GENERIC,
        logic: LogicFunction? = null,
        waveform: Waveform? = null,
        id: String = "extra",
        programmable: Boolean = false,
    ): CircuitComponentType = CircuitComponentType(
        id = "$id-" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-'),
        name = name,
        category = category,
        icon = category.glyph,
        programmable = programmable,
        partPrefix = prefix,
        examples = examples,
        archetype = archetype,
        logic = logic,
        waveform = waveform,
    )

    private fun research(
        name: String,
        prefix: String,
        category: CircuitCategory,
        archetype: ComponentArchetype = ComponentArchetype.GENERIC,
        logic: LogicFunction? = null,
    ): CircuitComponentType = type(
        name, prefix, category,
        listOf("$prefix-PROTO", "$prefix-GEN2", "$prefix-ARRAY", "$prefix-WAFER"),
        archetype, logic, id = "research2",
    )

    // ── Bench electronics ──────────────────────────────────────────────────────────────────

    val electronics: List<CircuitComponentType> = listOf(
        type("Square Wave Generators", "SQW", CircuitCategory.ANALOG, listOf("SQW-1HZ", "SQW-2HZ", "SQW-0.5HZ", "LTC6900-SQW"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.SQUARE),
        type("Sine Wave Generators", "SIN", CircuitCategory.ANALOG, listOf("SIN-1HZ", "XR2206-SIN", "AD9833-SIN", "MAX038-SIN"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.SINE),
        type("Triangle Wave Generators", "TRI", CircuitCategory.ANALOG, listOf("TRI-1HZ", "ICL8038-TRI", "XR2206-TRI", "TRI-2HZ"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.TRIANGLE),
        type("Sawtooth Wave Generators", "SAW", CircuitCategory.ANALOG, listOf("SAW-1HZ", "SAW-2HZ", "LM566-SAW", "SAW-0.5HZ"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.SAWTOOTH),
        type("Pulse Generators", "PLS", CircuitCategory.ANALOG, listOf("PLS-1HZ", "LTC6993-PLS", "PLS-2HZ", "74HC123-PLS"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.PULSE),
        type("Function Generators", "FGEN", CircuitCategory.ANALOG, listOf("AD9833", "XR2206", "MAX038", "ICL8038"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.SQUARE),
        type("555 Timers", "555", CircuitCategory.ANALOG, listOf("NE555P", "LM555CN", "TLC555CP", "ICM7555"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.SQUARE),
        type("Clock Generators", "CLK", CircuitCategory.DIGITAL, listOf("SI5351A", "CDCE913", "LMK00304", "MAX9471"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.SQUARE),
        type("PWM Generators", "PWM", CircuitCategory.ANALOG, listOf("TL494", "SG3525", "UC3843", "LTC6992"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.PULSE),
        type("Crystal Oscillator Modules", "XO", CircuitCategory.PASSIVE, listOf("SG-8002", "ECS-2520MV", "ASE-16.000MHZ", "DSC1001"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.SQUARE),
        type("Voltage-Controlled Oscillators", "VCO", CircuitCategory.ANALOG, listOf("CD4046B", "LTC6990", "MAX2750", "VCO-1HZ"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.SQUARE),
        type("Noise Generators", "NOISE", CircuitCategory.ANALOG, listOf("NOISE-WHITE", "NOISE-PINK", "MM5837", "NOISE-ZENER"), ComponentArchetype.SIGNAL_SOURCE, waveform = Waveform.NOISE),
        type("Logic Toggle Switches", "SW-TGL", CircuitCategory.ELECTROMECHANICAL, listOf("SW-TOGGLE-SPDT", "SW-SLIDE-SS12", "SW-TOGGLE-MINI", "SW-ROCKER"), ComponentArchetype.LOGIC_INPUT),
        type("Push Buttons", "SW-BTN", CircuitCategory.ELECTROMECHANICAL, listOf("TACT-6X6", "TACT-12X12", "B3F-1000", "PB-ARCADE"), ComponentArchetype.LOGIC_INPUT),
        type("DIP Switches", "SW-DIP", CircuitCategory.ELECTROMECHANICAL, listOf("DIP-4", "DIP-8", "DIP-2", "DIP-10"), ComponentArchetype.LOGIC_INPUT),
        type("Potentiometers", "POT", CircuitCategory.PASSIVE, listOf("POT-10K-LIN", "POT-100K-LOG", "PTV09A-10K", "ALPS-RK09"), id = "extra"),
        type("Trimmer Potentiometers", "TRIM", CircuitCategory.PASSIVE, listOf("3296W-103", "3362P-104", "TC33X-2", "PVG3A"), id = "extra"),
        type("Aluminium Electrolytic Capacitors", "ELEC", CircuitCategory.PASSIVE, listOf("ELEC-100UF-25V", "ELEC-470UF-16V", "UVR1C102", "EEU-FR1A"), id = "extra"),
        type("Supercapacitors", "SCAP", CircuitCategory.PASSIVE, listOf("SCAP-1F-5.5V", "SCAP-10F-2.7V", "BCAP0350", "DGH105Q5R5"), id = "extra"),
        type("Film Capacitors", "FILM", CircuitCategory.PASSIVE, listOf("MKP-100N", "MKT-1U", "ECW-F2104", "R82-470N"), id = "extra"),
        type("Photoresistors", "LDR", CircuitCategory.PASSIVE, listOf("GL5528", "GL5537", "NSL-19M51", "PDV-P8001"), id = "extra"),
        type("Varistors", "MOV", CircuitCategory.PASSIVE, listOf("MOV-14D471K", "V275LA20AP", "ERZ-E08A", "S10K275"), id = "extra"),
        type("Fuses", "FUSE", CircuitCategory.PASSIVE, listOf("FUSE-1A-5X20", "MF-R050 PTC", "0451002.MRL", "FUSE-3A-BLADE"), id = "extra"),
        type("Ferrite Beads", "FB", CircuitCategory.PASSIVE, listOf("BLM18PG221", "MPZ2012S601", "FB-600R", "HI1206N101R"), id = "extra"),
        type("Transformers", "XFMR", CircuitCategory.PASSIVE, listOf("XFMR-12V-1A", "EE16-FLYBACK", "AUDIO-1K-8R", "TOROID-50VA"), id = "extra"),
        type("Piezo Buzzers", "BUZ", CircuitCategory.PASSIVE, listOf("PKM17EPP", "CEM-1203", "BUZ-ACTIVE-5V", "PS1240"), id = "extra"),
        type("Speakers", "SPK", CircuitCategory.PASSIVE, listOf("SPK-8R-0.5W", "SPK-4R-3W", "CMS-40558N", "SPK-28MM"), id = "extra"),
        type("DC Motors", "MOT", CircuitCategory.PASSIVE, listOf("RF-300", "FA-130", "N20-GEAR", "JGA25-370"), id = "extra"),
        type("Servo Motors", "SRV", CircuitCategory.PASSIVE, listOf("SG90", "MG996R", "DS3218", "MG90S"), id = "extra"),
        type("Motor Driver ICs", "DRV", CircuitCategory.DIGITAL, listOf("L298N", "DRV8833", "TB6612FNG", "A4988"), id = "extra"),
        type("Seven-Segment Displays", "7SEG", CircuitCategory.DIGITAL, listOf("7SEG-CC-0.56", "7SEG-CA-0.36", "LTS-547AHR", "5161AS"), ComponentArchetype.DISPLAY),
        type("Character LCD Displays", "LCD", CircuitCategory.DIGITAL, listOf("HD44780-16X2", "HD44780-20X4", "LCD1602-I2C", "ST7066U"), ComponentArchetype.DISPLAY),
        type("E-Paper Displays", "EPD", CircuitCategory.DIGITAL, listOf("EPD-2.13", "EPD-2.9", "EPD-4.2", "EPD-7.5"), ComponentArchetype.DISPLAY),
        type("Reed Switches", "REED", CircuitCategory.PASSIVE, listOf("ORD213", "MKA-14103", "REED-NO-14MM", "KSK-1A66"), id = "extra"),
    )

    // ── 32-bit RISC-V building blocks, in three technologies ──────────────────────────────
    //
    // A core is the programmable part: its RV32I assembly really runs (RiscVMachine) and drives
    // the display it is wired to. The other blocks are the datapath a designer lays out around it.

    private fun cpu(name: String, prefix: String, category: CircuitCategory, programmable: Boolean = false) =
        type(name, prefix, category, listOf("$prefix-A", "$prefix-B", "$prefix-C", "$prefix-D"), id = "cpu", programmable = programmable)

    private val E = CircuitCategory.DIGITAL
    private val O = CircuitCategory.PHOTONIC

    val riscvElectronic: List<CircuitComponentType> = listOf(
        cpu("RISC-V RV32I Processor Cores", "RV32I-CMOS", E, programmable = true),
        cpu("RISC-V 32-bit ALUs", "RV32-ALU", E),
        cpu("RISC-V 32x32-bit Register Files", "RV32-RF", E),
        cpu("RISC-V Program Counter Units", "RV32-PC", E),
        cpu("RISC-V Instruction Decoders", "RV32-DEC", E),
        cpu("RISC-V Instruction ROMs", "RV32-IROM", E),
        cpu("RISC-V L1 SRAM Data Caches", "RV32-L1D", E),
        cpu("RISC-V Load/Store Units", "RV32-LSU", E),
    )

    /**
     * Silicon photonics: waveguides, Mach-Zehnder interferometers and microrings on a silicon-on-
     * insulator chip, with germanium photodetectors and ring modulators for the electrical edge --
     * the components of the silicon-photonic processors in the literature (ring modulators, MZIs,
     * Ge photodetectors, grating couplers).
     */
    val riscvSiliconPhotonic: List<CircuitComponentType> = listOf(
        cpu("Silicon Photonic RISC-V RV32I Processor Cores", "SIPH-RV32I", O, programmable = true),
        cpu("Silicon Photonic MZI 32-bit ALUs", "SIPH-ALU", O),
        cpu("Silicon Photonic Microring Register Files", "SIPH-RF", O),
        cpu("Silicon Photonic Program Counters", "SIPH-PC", O),
        cpu("Silicon Photonic Instruction Decoders", "SIPH-DEC", O),
        cpu("Silicon Photonic Instruction ROMs", "SIPH-IROM", O),
        cpu("Silicon Photonic GST Phase-Change Caches", "SIPH-GST", O),
        cpu("Silicon Photonic Ring-Modulator Transmitters", "SIPH-RMOD", O),
        cpu("Germanium Waveguide Photodiode Receivers", "SIPH-GEPD", O),
        cpu("Silicon Photonic Microcomb Clock Sources", "SIPH-COMB", O),
        cpu("Silicon Photonic Grating Couplers", "SIPH-GC", O),
        cpu("Silicon Photonic Waveguide Crossbars", "SIPH-XBAR", O),
    )

    /**
     * SPASER logic: a SPASER is a plasmonic nanolaser that also works as a nanoscale amplifier
     * (gain above 50, ~100 fs switching, in the theory of Stockman and colleagues); combined with
     * plasmonic interference switching -- constructive or destructive interference of plasmon
     * modes deciding whether the output is bright -- it acts as an optical transistor. Memory is
     * phase-change: SPASERs fire at Ge2Sb2Te5 cells to switch them crystalline or amorphous
     * (write), and weaker pulses read the transmission (the all-photonic GST memory demonstrated
     * on waveguides).
     */
    val riscvSpaser: List<CircuitComponentType> = listOf(
        cpu("SPASER RISC-V RV32I Processor Cores", "SPSR-RV32I", O, programmable = true),
        cpu("SPASER Interference Optical Transistors", "SPSR-XTR", O),
        cpu("SPASER Interference 32-bit ALUs", "SPSR-ALU", O),
        cpu("SPASER Interference Register Files", "SPSR-RF", O),
        cpu("SPASER Program Counters", "SPSR-PC", O),
        cpu("SPASER Instruction Decoders", "SPSR-DEC", O),
        cpu("SPASER-Written GST Phase-Change Cache Cells", "SPSR-GSTC", O),
        cpu("SPASER-Written GST Phase-Change RAM Banks", "SPSR-GSTR", O),
        cpu("Plasmonic Waveguide Buses", "SPSR-BUS", O),
    )

    // ── Logic gates ────────────────────────────────────────────────────────────────────────

    private fun gate(name: String, logic: LogicFunction, examples: List<String>) =
        type(name, examples.first().substringBefore('-'), CircuitCategory.DIGITAL, examples, ComponentArchetype.LOGIC_GATE, logic)

    val logicGates: List<CircuitComponentType> = listOf(
        gate("AND Gates", LogicFunction.AND, listOf("74HC08", "74LS08", "CD4081B", "74LVC1G08")),
        gate("3-Input AND Gates", LogicFunction.AND, listOf("74HC11", "74LS11", "CD4073B", "74LVC1G11")),
        gate("4-Input AND Gates", LogicFunction.AND, listOf("74HC21", "74LS21", "CD4082B", "74AC21")),
        gate("OR Gates", LogicFunction.OR, listOf("74HC32", "74LS32", "CD4071B", "74LVC1G32")),
        gate("3-Input OR Gates", LogicFunction.OR, listOf("CD4075B", "74LVC1G332", "74HC4075", "MC14075B")),
        gate("4-Input OR Gates", LogicFunction.OR, listOf("CD4072B", "74HC4072", "MC14072B", "HEF4072B")),
        gate("NOT Gates", LogicFunction.NOT, listOf("74HC04", "74LS04", "CD4069UB", "74LVC1G04")),
        gate("Buffer Gates", LogicFunction.BUFFER, listOf("74HC07", "74LS07", "CD4050B", "74LVC1G17")),
        gate("NAND Gates", LogicFunction.NAND, listOf("74HC00", "74LS00", "CD4011B", "74LVC1G00")),
        gate("3-Input NAND Gates", LogicFunction.NAND, listOf("74HC10", "74LS10", "CD4023B", "74LVC1G10")),
        gate("4-Input NAND Gates", LogicFunction.NAND, listOf("74HC20", "74LS20", "CD4012B", "74AC20")),
        gate("NOR Gates", LogicFunction.NOR, listOf("74HC02", "74LS02", "CD4001B", "74LVC1G02")),
        gate("3-Input NOR Gates", LogicFunction.NOR, listOf("74HC27", "74LS27", "CD4025B", "74LVC1G27")),
        gate("XOR Gates", LogicFunction.XOR, listOf("74HC86", "74LS86", "CD4070B", "74LVC1G86")),
        gate("3-Input XOR Gates", LogicFunction.XOR, listOf("74LVC1G386", "SN74LVC1G386", "74AUP1G386", "NC7SZ386")),
        gate("XNOR Gates", LogicFunction.XNOR, listOf("74HC7266", "CD4077B", "74LVC1G7266", "MC14077B")),
    )

    // ── Research photonic devices (100) ────────────────────────────────────────────────────

    private fun ph(name: String, prefix: String, logic: LogicFunction? = null) = research(
        name, prefix, CircuitCategory.PHOTONIC,
        if (logic != null) ComponentArchetype.LOGIC_GATE else ComponentArchetype.GENERIC, logic,
    )

    val researchPhotonic: List<CircuitComponentType> = listOf(
        // Electro-optic modulators and frequency control
        ph("Thin-Film Lithium Niobate Ring Modulators", "TFLN-RM"),
        ph("Thin-Film Lithium Niobate Frequency Shifters", "TFLN-FS"),
        ph("Thin-Film Lithium Niobate Electro-Optic Combs", "TFLN-EOC"),
        ph("Periodically Poled TFLN Frequency Doublers", "PPLN-SHG"),
        ph("Thin-Film Lithium Tantalate Modulators", "TFLT-MZM"),
        ph("Barium Titanate Electro-Optic Modulators", "BTO-MOD"),
        ph("Plasmonic-Organic Hybrid Modulators", "POH-MOD"),
        ph("Silicon-Organic Hybrid Modulators", "SOH-MOD"),
        ph("Graphene Electro-Absorption Modulators", "GR-EAM"),
        ph("Epsilon-Near-Zero ITO Modulators", "ENZ-MOD"),
        // Lasers
        ph("Heterogeneous III-V on Silicon Lasers", "HET-LASER"),
        ph("Self-Injection-Locked Narrow-Linewidth Lasers", "SIL-LASER"),
        ph("Photonic Crystal Surface-Emitting Lasers", "PCSEL"),
        ph("Topological Insulator Lasers", "TOPO-LASER"),
        ph("Perovskite Microlasers", "PVK-LASER"),
        ph("Semiconductor Nanowire Lasers", "NW-LASER"),
        ph("Bound-State-in-Continuum Lasers", "BIC-LASER"),
        ph("Erbium-Doped Silicon Nitride Lasers", "ER-SIN-LASER"),
        ph("Germanium-Tin Mid-Infrared Lasers", "GESN-LASER"),
        ph("Quantum Cascade Laser Frequency Combs", "QCL-COMB"),
        ph("Interband Cascade Lasers", "ICL-LASER"),
        ph("Tunable Thin-Film Lithium Niobate Lasers", "TFLN-LASER"),
        ph("Integrated Brillouin Lasers", "SBS-LASER"),
        // Combs, sources and frequency references
        ph("AlGaAs Soliton Microcomb Chips", "ALGAAS-COMB"),
        ph("Dark-Pulse Microcombs", "DARK-COMB"),
        ph("Turnkey Integrated Microcomb Modules", "TURNKEY-COMB"),
        ph("On-Chip Optical Parametric Oscillators", "OPO-CHIP"),
        ph("Chip-Scale Optical Frequency Dividers", "OFD-CHIP"),
        ph("Chip-Scale Optical Atomic Clocks", "OAC-CHIP"),
        ph("Integrated Photonic Microwave Generators", "PMG-CHIP"),
        ph("Integrated Optoelectronic Oscillators", "OEO-CHIP"),
        // Amplifiers
        ph("Erbium-Doped Waveguide Amplifiers", "EDWA"),
        ph("Thulium-Doped Silicon Nitride Amplifiers", "TDWA"),
        ph("Integrated Optical Parametric Amplifiers", "OPA-AMP"),
        // Detectors
        ph("Germanium-on-Silicon Avalanche Photodiodes", "GESI-APD"),
        ph("Graphene Photodiodes", "GR-PD"),
        ph("Uni-Traveling-Carrier Photodiodes", "UTC-PD"),
        ph("Plasmonic Photodiodes", "PLAS-PD"),
        ph("2D MoTe2 Photodiodes", "MOTE2-PD"),
        ph("Black Phosphorus Mid-Infrared Photodiodes", "BP-PD"),
        ph("Colloidal Quantum Dot SWIR Photodiodes", "CQD-PD"),
        ph("Organic Photodiodes", "OPD"),
        ph("3D-Stacked SPAD Photodiode Arrays", "SPAD-3D"),
        ph("Microwave Kinetic Inductance Photon Detectors", "MKID"),
        ph("Transition-Edge Sensor Photon Counters", "TES"),
        ph("Waveguide-Integrated SNSPDs", "WG-SNSPD"),
        // Quantum photonics
        ph("Silicon Nitride Photon-Pair Sources", "SIN-SPDC"),
        ph("Quantum Dot Single-Photon Sources", "QD-SPS"),
        ph("Hexagonal Boron Nitride Quantum Emitters", "HBN-QE"),
        ph("Silicon Carbide Spin-Photon Interfaces", "SIC-SPI"),
        ph("Diamond NV-Center Photonic Chips", "NV-PIC"),
        ph("Erbium Quantum Memories", "ER-QMEM"),
        ph("Integrated Squeezed-Light Sources", "SQZ-SRC"),
        ph("Gaussian Boson Sampling Chips", "GBS-CHIP"),
        ph("Fusion-Based Photonic Qubit Processors", "FBQC"),
        // Non-reciprocity, metasurfaces, flat optics
        ph("Magneto-Optic Integrated Isolators", "MO-ISO"),
        ph("Magnetless Time-Modulated Isolators", "TM-ISO"),
        ph("On-Chip Optical Circulators", "CIRC-CHIP"),
        ph("Nonreciprocal Metasurfaces", "NR-META"),
        ph("Achromatic Metalenses", "META-LENS"),
        ph("Liquid-Crystal Metasurface Beam Steerers", "LC-META"),
        ph("Metasurface Thermal Emitters", "META-EMIT"),
        ph("Radiative Cooling Photonic Films", "RAD-COOL"),
        ph("Metasurface Hyperspectral Imagers", "META-HSI"),
        // Photonic computing and memory
        ph("GST Phase-Change Photonic Memories", "PCM-PMEM"),
        ph("Phase-Change Photonic Tensor Cores", "PCM-TENSOR"),
        ph("Photonic In-Memory Computing Arrays", "PIMC"),
        ph("Mach-Zehnder Interferometer Mesh Processors", "MZI-MESH"),
        ph("Diffractive Optical Neural Networks", "D2NN"),
        ph("Photonic Spiking Neurons", "PH-SPIKE"),
        ph("Photonic Reservoir Computers", "PH-RES"),
        ph("WDM Optical Matrix-Vector Multipliers", "WDM-MVM"),
        // Interconnect and packaging
        ph("Photonic Lanterns", "PH-LANTERN"),
        ph("Multicore Fiber Fan-In/Fan-Out Couplers", "MCF-FIFO"),
        ph("Hollow-Core Fiber Interconnects", "HCF-LINK"),
        ph("Co-Packaged Optics Engines", "CPO-ENGINE"),
        ph("Optical I/O Chiplets", "OIO-CHIPLET"),
        ph("Photonic Wire Bonds", "PWB"),
        ph("Apodized Sub-dB Grating Couplers", "GC-SUBDB"),
        ph("Inverse-Designed Photonic Splitters", "INV-SPLIT"),
        ph("Topological Photonic Waveguides", "TOPO-WG"),
        ph("Slow-Light Photonic Crystal Waveguides", "SLOW-WG"),
        // Sensing and systems on chip
        ph("FMCW LiDAR Photonic Engines", "FMCW-LIDAR"),
        ph("Integrated Optical Gyroscopes", "OPT-GYRO"),
        ph("Microring Photonic Biosensors", "RING-BIO"),
        ph("Optomechanical Crystal Cavities", "OMC"),
        ph("Microwave-to-Optical Transducers", "M2O-XDCR"),
        ph("Silicon Nitride On-Chip Spectrometers", "SIN-SPEC"),
        // Emitters and displays
        ph("Sub-10 µm Micro-LED Arrays", "UMLED"),
        ph("Quantum Dot Micro-LEDs", "QD-ULED"),
        ph("Perovskite Light-Emitting Diodes", "PELED"),
        ph("Organic Light-Emitting Transistors", "OLET"),
        // All-optical logic (simulated as logic gates; photonic traces carry their signals)
        ph("SOA-MZI All-Optical XOR Gates", "SOA-XOR", LogicFunction.XOR),
        ph("SOA-MZI All-Optical XNOR Gates", "SOA-XNOR", LogicFunction.XNOR),
        ph("Microring Resonator Optical AND Gates", "MRR-AND", LogicFunction.AND),
        ph("SOA Cross-Gain Optical NOT Gates", "XGM-NOT", LogicFunction.NOT),
        ph("Photonic Crystal Optical OR Gates", "PHC-OR", LogicFunction.OR),
        ph("Silicon Microring Optical NAND Gates", "MRR-NAND", LogicFunction.NAND),
        ph("CR-SOA-MZI Optical NOR Gates", "CRSOA-NOR", LogicFunction.NOR),
        ph("All-Optical Regenerator Buffers", "OREGEN", LogicFunction.BUFFER),
    )

    // ── Research electronic devices (100) ──────────────────────────────────────────────────

    private fun el(name: String, prefix: String, category: CircuitCategory, archetype: ComponentArchetype = ComponentArchetype.GENERIC) =
        research(name, prefix, category, archetype)

    private val D = CircuitCategory.DISCRETE
    private val G = CircuitCategory.DIGITAL
    private val A = CircuitCategory.ANALOG
    private val P = CircuitCategory.PASSIVE
    private val S = CircuitCategory.SENSOR
    private val W = CircuitCategory.POWER
    private val SRC = ComponentArchetype.POWER_SOURCE

    val researchElectronic: List<CircuitComponentType> = listOf(
        // Transistors beyond silicon FinFET/GAA
        el("MoS2 2D-Channel Transistors", "MOS2-FET", D),
        el("WSe2 p-Type 2D Transistors", "WSE2-FET", D),
        el("2D-Channel Complementary FETs", "2D-CFET", D),
        el("Stacked Nanosheet CFETs", "NS-CFET", D),
        el("Forksheet Transistors", "FORKSHEET", D),
        el("2 nm Gate-All-Around Nanosheet FETs", "GAA-2NM", D),
        el("Carbon Nanotube FETs", "CNTFET", D),
        el("Tunnel FETs", "TFET", D),
        el("Negative-Capacitance FETs", "NCFET", D),
        el("Mott VO2 Switching Transistors", "MOTT-VO2", D),
        el("Vanadium Dioxide Neuristors", "VO2-NEUR", D),
        el("Superconducting Diodes", "SC-DIODE", D),
        el("Graphene RF Transistors", "GR-RFT", D),
        // Oxide and wide-bandgap
        el("IGZO Oxide-Semiconductor Transistors", "IGZO-TFT", D),
        el("2T0C IGZO DRAM Cells", "IGZO-DRAM", G),
        el("Amorphous Oxide Thin-Film Transistors", "AOS-TFT", D),
        el("Gallium Oxide Power MOSFETs", "GA2O3-FET", D),
        el("Aluminium Nitride Ultrawide-Bandgap Transistors", "ALN-HEMT", D),
        el("Diamond Power FETs", "DIA-FET", D),
        el("Vertical GaN Power FETs", "VGAN-FET", D),
        el("GaN Monolithic Power ICs", "GAN-PIC", W),
        el("Monolithic Bidirectional GaN Switches", "GAN-BDS", D),
        el("Graphene-Capped Copper Interconnects", "GR-INTERCONNECT", P),
        el("p-GaN Complementary Logic", "PGAN-LOGIC", G),
        el("InP HBTs for Sub-THz", "INP-HBT", D),
        el("SiGe BiCMOS THz Transceivers", "SIGE-THZ", A),
        el("Silicon Carbide CMOS ICs", "SIC-CMOS", G),
        // Ferroelectric and phase-change memory
        el("Ferroelectric Tunnel Junctions", "FTJ", G),
        el("Antiferroelectric Capacitor Memories", "AFE-MEM", G),
        el("3D Ferroelectric NAND Flash", "FE-NAND", G),
        el("Hafnia Ferroelectric Capacitors", "HZO-CAP", P),
        el("Scandium Aluminium Nitride Ferroelectric Memories", "ALSCN-MEM", G),
        el("Ge2Sb2Te5 Phase-Change Memory Arrays", "GST-PCM", G),
        el("Interfacial Superlattice Phase-Change Memory", "IPCM", G),
        el("Ovonic Threshold Selector-Only Memory", "OTS-SOM", G),
        el("Electrochemical RAM", "ECRAM", G),
        // Spintronics and unconventional computing
        el("Spin-Transfer Torque MRAM", "STT-MRAM", G),
        el("Voltage-Controlled Magnetic Anisotropy MRAM", "VCMA-MRAM", G),
        el("Skyrmion Racetrack Memories", "SKYRMION", G),
        el("MTJ True Random Number Generators", "MTJ-TRNG", G),
        el("Magnonic Spin-Wave Logic", "MAGNON", G),
        el("Magnetoelectric Spin-Orbit Logic", "MESO", G),
        el("Probabilistic Bit Circuits", "PBIT", G),
        el("Ising Machine Annealing Chips", "ISING", G),
        el("Stochastic Computing Units", "STOCH", G),
        el("Approximate Computing Multipliers", "APPROX-MUL", G),
        // In-memory and neuromorphic
        el("Analog In-Memory Compute Tiles", "AIMC", A),
        el("SRAM Compute-in-Memory Macros", "SRAM-CIM", G),
        el("Memristive Crossbar Neural Processors", "XBAR-NPU", G),
        el("Charge-Trap Synaptic Transistors", "CT-SYN", D),
        el("Neuromorphic Spiking Processors", "SNN-CHIP", G),
        el("Analog Neural Network Accelerators", "ANN-ANALOG", A),
        el("RISC-V Vector Accelerators", "RVV-ACC", G),
        // Superconducting and quantum electronics
        el("Single-Flux-Quantum Logic", "SFQ", G),
        el("Adiabatic Quantum-Flux-Parametron Logic", "AQFP", G),
        el("Josephson Traveling-Wave Parametric Amplifiers", "JTWPA", A),
        el("Kinetic Inductance Parametric Amplifiers", "KIPA", A),
        el("Cryo-CMOS Qubit Controllers", "CRYO-CMOS", G),
        el("Silicon Spin-Qubit Chips", "SI-SPIN-QPU", G),
        el("Majorana Topological Qubit Devices", "MAJORANA", G),
        el("Surface-Electrode Ion Trap Chips", "ION-TRAP", G),
        // Flexible, organic and bio electronics
        el("Organic Electrochemical Transistors", "OECT", D),
        el("Printed Organic TFT Circuits", "OTFT", G),
        el("Stretchable Electronic Interconnects", "STRETCH", P),
        el("Liquid-Metal Circuits", "LIQ-METAL", P),
        el("Biodegradable Transient Electronics", "TRANSIENT", P),
        el("Electronic Skin Pressure Sensors", "E-SKIN", S),
        el("Ingestible Electronic Sensors", "INGEST", S),
        el("Brain-Computer Interface Electrode Arrays", "BCI-ARRAY", S),
        // Sensors and MEMS
        el("Graphene Hall Sensors", "GR-HALL", S),
        el("NV-Diamond Magnetometers", "NV-MAG", S),
        el("AlScN Piezoelectric MEMS Resonators", "ALSCN-MEMS", S),
        el("Piezoelectric MEMS Micro-Speakers", "PMUT-SPK", P),
        el("MEMS Timing Resonators", "MEMS-XO", P),
        el("XBAR Bulk Acoustic Wave Filters", "XBAR", P),
        el("Thin-Film Lithium Niobate Acoustic Filters", "TFLN-SAW", P),
        // RF and mixed signal
        el("Reconfigurable Intelligent Surface Tiles", "RIS", A),
        el("Sub-THz Phased-Array Transceivers", "SUBTHZ-PA", A),
        el("Time-Domain ADCs", "TD-ADC", A),
        el("Noise-Shaping SAR ADCs", "NS-SAR", A),
        // Packaging and power delivery
        el("UCIe Chiplet Interconnect Bridges", "UCIE", G),
        el("Hybrid-Bonded 3D-Stacked Logic", "HB-3D", G),
        el("Backside Power Delivery Networks", "BSPDN", W),
        el("Glass-Core Interposers", "GLASS-CORE", P),
        el("Through-Silicon Capacitors", "TSC", P),
        el("Integrated Voltage Regulators", "IVR", W),
        el("Hybrid Switched-Capacitor Converters", "HSC-CONV", W),
        el("Wireless Power Rectennas", "RECTENNA", W),
        el("Graphene Supercapacitor Electrodes", "GR-SCAP", P),
        el("On-Chip Micro-Supercapacitors", "MSC", P),
        // Energy sources
        el("Triboelectric Nanogenerators", "TENG", W, SRC),
        el("Piezoelectric Energy Harvesters", "PZT-HARV", W, SRC),
        el("Thermoelectric Micro-Generators", "TEG", W, SRC),
        el("Betavoltaic Nuclear Batteries", "BETAVOLT", W, SRC),
        el("Zinc-Ion Batteries", "ZIB", W, SRC),
        el("Silicon-Anode Lithium Batteries", "SI-ANODE", W, SRC),
        el("Anode-Free Lithium-Metal Batteries", "ANODE-FREE", W, SRC),
        el("Carbon-Fibre Structural Batteries", "STRUCT-BAT", W, SRC),
        el("Perovskite-Silicon Tandem Solar Cells", "PVK-SI-SOLAR", W, SRC),
        el("Organic Solar Cells", "OPV-SOLAR", W, SRC),
    )
}
