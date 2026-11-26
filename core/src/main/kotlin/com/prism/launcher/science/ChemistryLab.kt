package com.prism.launcher.science

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The chemistry bench: chemicals, the reactions between them, and two beakers to run them in.
 *
 * Inspired by the hands-on idea of Beaker by THIX (hold a beaker, tilt to pour, shake, heat, cap,
 * strike a match) but its own design. It adds cooling, which Beaker lacks, and pairs every
 * reaction with its balanced equation, its type and an explanation, all written to a lab notebook.
 *
 * ## Units
 *
 * Amounts are portions: one tap on the shelf adds one portion, treated as 5 mmol, and a solution
 * comes with 50 mL of water. Concentrations, and so pH, come from those numbers. Rates and heats
 * are tuned to look right on the bench, not taken from tables. The equations are real and balanced.
 *
 * ## Safety
 *
 * The reactions are the classic school demonstrations. Nothing here is a route to anything
 * dangerous, and the hazard notes say plainly which chemicals need care in a real lab.
 */
object ChemistryLab {

    enum class Phase { SOLID, LIQUID, AQUEOUS, GAS }

    class Chemical(
        val id: String,
        val name: String,
        val formula: String,
        val phase: Phase,
        /** Its colour in solution, or as a solid. Alpha 0 is colourless. */
        val color: Int,
        /** The shelf it sits on, or null for things that are only ever made. */
        val shelf: String? = null,
        val soluble: Boolean = phase == Phase.AQUEOUS || phase == Phase.LIQUID,
        /** Liquid that comes with one portion, in mL. */
        val liquid: Double = 0.0,
        /** Strong acid: H⁺ per formula unit. */
        val acid: Int = 0,
        /** Strong base: OH⁻ per formula unit. */
        val base: Int = 0,
        /** The pH a weak acid, base or salt gives on its own. */
        val weakPh: Double? = null,
        /** The metal ion it shows in a flame test. */
        val ion: String? = null,
        /** °C change per portion per 100 mL as it dissolves. */
        val dissolveHeat: Double = 0.0,
        val indicator: Boolean = false,
        val note: String = "",
    )

    private const val CLEAR = 0x00000000

    val CHEMICALS: List<Chemical> = listOf(
        // Acids and bases.
        Chemical("water", "Water", "H₂O", Phase.LIQUID, CLEAR, "Acids & bases", liquid = 50.0),
        Chemical("hcl", "Hydrochloric acid", "HCl", Phase.AQUEOUS, CLEAR, "Acids & bases", liquid = 50.0, acid = 1, note = "Dilute. Corrosive in a real lab."),
        Chemical("h2so4", "Sulfuric acid (dilute)", "H₂SO₄", Phase.AQUEOUS, CLEAR, "Acids & bases", liquid = 50.0, acid = 2, note = "Corrosive."),
        Chemical("vinegar", "Vinegar", "CH₃COOH", Phase.AQUEOUS, 0x10F0E0A0, "Acids & bases", liquid = 50.0, weakPh = 2.9),
        Chemical("naoh", "Sodium hydroxide", "NaOH", Phase.AQUEOUS, CLEAR, "Acids & bases", liquid = 50.0, base = 1, ion = "Na", note = "Caustic."),
        Chemical("limewater", "Limewater", "Ca(OH)₂", Phase.AQUEOUS, 0x08FFFFFF, "Acids & bases", liquid = 50.0, base = 2, ion = "Ca"),
        // Salts and solutions.
        Chemical("nahco3", "Baking soda", "NaHCO₃", Phase.SOLID, 0xFFF4F4F0.toInt(), "Salts", weakPh = 8.3, ion = "Na", soluble = true),
        Chemical("caco3", "Marble chips", "CaCO₃", Phase.SOLID, 0xFFE8E6DF.toInt(), "Salts", soluble = false, weakPh = 8.5, ion = "Ca"),
        Chemical("nacl", "Table salt", "NaCl", Phase.SOLID, 0xFFFFFFFF.toInt(), "Salts", ion = "Na", soluble = true),
        Chemical("kcl", "Potassium chloride", "KCl", Phase.SOLID, 0xFFFAFAFA.toInt(), "Salts", ion = "K", soluble = true),
        Chemical("licl", "Lithium chloride", "LiCl", Phase.SOLID, 0xFFF6F6F6.toInt(), "Salts", ion = "Li", soluble = true, dissolveHeat = 4.0),
        Chemical("srcl2", "Strontium chloride", "SrCl₂", Phase.SOLID, 0xFFF2F2F2.toInt(), "Salts", ion = "Sr", soluble = true),
        Chemical("nh4cl", "Ammonium chloride", "NH₄Cl", Phase.SOLID, 0xFFFFFFFF.toInt(), "Salts", weakPh = 5.1, soluble = true, dissolveHeat = -7.0),
        Chemical("cuso4", "Copper sulfate crystals", "CuSO₄·5H₂O", Phase.SOLID, 0xFF2F7BFF.toInt(), "Salts", weakPh = 4.0, ion = "Cu", soluble = true, note = "Harmful if swallowed."),
        Chemical("cucl2", "Copper(II) chloride", "CuCl₂", Phase.AQUEOUS, 0x9930C8B0.toInt(), "Salts", liquid = 50.0, weakPh = 4.2, ion = "Cu"),
        Chemical("agno3", "Silver nitrate", "AgNO₃", Phase.AQUEOUS, CLEAR, "Salts", liquid = 50.0, note = "Stains skin black."),
        Chemical("pbno3", "Lead(II) nitrate", "Pb(NO₃)₂", Phase.AQUEOUS, CLEAR, "Salts", liquid = 50.0, note = "Toxic. Real labs use it only in tiny amounts."),
        Chemical("ki", "Potassium iodide", "KI", Phase.AQUEOUS, CLEAR, "Salts", liquid = 50.0, ion = "K"),
        Chemical("fecl3", "Iron(III) chloride", "FeCl₃", Phase.AQUEOUS, 0xAAC8781A.toInt(), "Salts", liquid = 50.0, weakPh = 2.2, note = "Corrosive, stains."),
        Chemical("bacl2", "Barium chloride", "BaCl₂", Phase.AQUEOUS, CLEAR, "Salts", liquid = 50.0, ion = "Ba", note = "Toxic."),
        Chemical("na2so4", "Sodium sulfate", "Na₂SO₄", Phase.AQUEOUS, CLEAR, "Salts", liquid = 50.0, ion = "Na"),
        Chemical("na2s2o3", "Sodium thiosulfate", "Na₂S₂O₃", Phase.AQUEOUS, CLEAR, "Salts", liquid = 50.0, ion = "Na"),
        // Metals and elements.
        Chemical("zn", "Zinc granules", "Zn", Phase.SOLID, 0xFF9AA3AD.toInt(), "Metals", soluble = false),
        Chemical("fe", "Iron filings", "Fe", Phase.SOLID, 0xFF4A4E55.toInt(), "Metals", soluble = false),
        Chemical("mg", "Magnesium ribbon", "Mg", Phase.SOLID, 0xFFC9CED6.toInt(), "Metals", soluble = false, note = "Burns with a light too bright to look at."),
        Chemical("cu", "Copper wire", "Cu", Phase.SOLID, 0xFFC8733A.toInt(), "Metals", soluble = false),
        Chemical("na", "Sodium (tiny piece)", "Na", Phase.SOLID, 0xFFD8D8D0.toInt(), "Metals", soluble = false, ion = "Na", note = "Reacts violently with water. Demonstration only."),
        Chemical("k", "Potassium (tiny piece)", "K", Phase.SOLID, 0xFFD0D0D8.toInt(), "Metals", soluble = false, ion = "K", note = "Even more violent than sodium. Demonstration only."),
        Chemical("sulfur", "Sulfur powder", "S", Phase.SOLID, 0xFFF2E14C.toInt(), "Metals", soluble = false),
        // Others.
        Chemical("cao", "Quicklime", "CaO", Phase.SOLID, 0xFFF0EEE8.toInt(), "Others", soluble = false, ion = "Ca", note = "Gets very hot with water."),
        Chemical("h2o2", "Hydrogen peroxide (6%)", "H₂O₂", Phase.AQUEOUS, CLEAR, "Others", liquid = 50.0, note = "Bleaches skin."),
        Chemical("mno2", "Manganese dioxide", "MnO₂", Phase.SOLID, 0xFF1C1A1A.toInt(), "Others", soluble = false),
        Chemical("soap", "Dish soap", "soap", Phase.LIQUID, 0x3060D060, "Others", liquid = 10.0),
        Chemical("starch", "Starch solution", "(C₆H₁₀O₅)ₙ", Phase.AQUEOUS, 0x18FFFFFF, "Others", liquid = 50.0),
        Chemical("iodine", "Iodine solution", "I₂", Phase.AQUEOUS, 0xBB8A4A12.toInt(), "Others", liquid = 50.0),
        Chemical("ethanol", "Ethanol", "C₂H₅OH", Phase.LIQUID, CLEAR, "Others", liquid = 20.0, note = "Flammable."),
        // Indicators.
        Chemical("phenol", "Phenolphthalein", "indicator", Phase.AQUEOUS, CLEAR, "Indicators", liquid = 2.0, indicator = true),
        Chemical("universal", "Universal indicator", "indicator", Phase.AQUEOUS, CLEAR, "Indicators", liquid = 2.0, indicator = true),
        Chemical("cabbage", "Red cabbage juice", "anthocyanin", Phase.AQUEOUS, CLEAR, "Indicators", liquid = 20.0, indicator = true),
        // Products.
        Chemical("ch3coona", "Sodium acetate", "CH₃COONa", Phase.AQUEOUS, CLEAR, weakPh = 8.9, ion = "Na"),
        Chemical("co2", "Carbon dioxide", "CO₂", Phase.GAS, CLEAR),
        Chemical("h2", "Hydrogen", "H₂", Phase.GAS, CLEAR),
        Chemical("o2", "Oxygen", "O₂", Phase.GAS, CLEAR),
        Chemical("so2", "Sulfur dioxide", "SO₂", Phase.GAS, CLEAR),
        Chemical("cacl2", "Calcium chloride", "CaCl₂", Phase.AQUEOUS, CLEAR, ion = "Ca"),
        Chemical("agcl", "Silver chloride", "AgCl", Phase.SOLID, 0xFFF7F7F2.toInt(), soluble = false),
        Chemical("agi", "Silver iodide", "AgI", Phase.SOLID, 0xFFF3E7A0.toInt(), soluble = false),
        Chemical("nano3", "Sodium nitrate", "NaNO₃", Phase.AQUEOUS, CLEAR, ion = "Na"),
        Chemical("kno3", "Potassium nitrate", "KNO₃", Phase.AQUEOUS, CLEAR, ion = "K"),
        Chemical("hno3", "Nitric acid (trace)", "HNO₃", Phase.AQUEOUS, CLEAR, acid = 1),
        Chemical("pbi2", "Lead(II) iodide", "PbI₂", Phase.SOLID, 0xFFFFD21F.toInt(), soluble = false),
        Chemical("cuoh2", "Copper(II) hydroxide", "Cu(OH)₂", Phase.SOLID, 0xFF4FA6F2.toInt(), soluble = false),
        Chemical("feoh3", "Iron(III) hydroxide", "Fe(OH)₃", Phase.SOLID, 0xFF9A4A1C.toInt(), soluble = false),
        Chemical("baso4", "Barium sulfate", "BaSO₄", Phase.SOLID, 0xFFFFFFFF.toInt(), soluble = false),
        Chemical("znso4", "Zinc sulfate", "ZnSO₄", Phase.AQUEOUS, CLEAR, weakPh = 5.5),
        Chemical("feso4", "Iron(II) sulfate", "FeSO₄", Phase.AQUEOUS, 0x4080C080, weakPh = 4.5),
        Chemical("mgcl2", "Magnesium chloride", "MgCl₂", Phase.AQUEOUS, CLEAR),
        Chemical("mgso4", "Magnesium sulfate", "MgSO₄", Phase.AQUEOUS, CLEAR),
        Chemical("zncl2", "Zinc chloride", "ZnCl₂", Phase.AQUEOUS, CLEAR, weakPh = 5.0),
        Chemical("fecl2", "Iron(II) chloride", "FeCl₂", Phase.AQUEOUS, 0x5090C890, weakPh = 4.0),
        Chemical("mgo", "Magnesium oxide", "MgO", Phase.SOLID, 0xFFFFFFFF.toInt(), soluble = false),
        Chemical("koh", "Potassium hydroxide", "KOH", Phase.AQUEOUS, CLEAR, base = 1, ion = "K"),
        Chemical("cuso4anh", "Anhydrous copper sulfate", "CuSO₄", Phase.SOLID, 0xFFEDEDE6.toInt(), soluble = false),
        Chemical("cuno3", "Copper(II) nitrate", "Cu(NO₃)₂", Phase.AQUEOUS, 0x9940A0FF.toInt(), weakPh = 4.5, ion = "Cu"),
        Chemical("ag", "Silver crystals", "Ag", Phase.SOLID, 0xFFE4E8EE.toInt(), soluble = false),
        Chemical("fes", "Iron(II) sulfide", "FeS", Phase.SOLID, 0xFF262626.toInt(), soluble = false),
        Chemical("starchi", "Starch–iodine complex", "starch·I₅⁻", Phase.AQUEOUS, 0xEE16163A.toInt()),
    )

    private val byId = CHEMICALS.associateBy { it.id }
    fun chemical(id: String): Chemical? = byId[id]

    val SHELVES: List<Pair<String, List<Chemical>>> =
        listOf("Acids & bases", "Salts", "Metals", "Others", "Indicators").map { s -> s to CHEMICALS.filter { it.shelf == s } }

    // ── Reactions ───────────────────────────────────────────────────────────────────

    class Reaction(
        val id: String,
        val title: String,
        val type: String,
        val equation: String,
        val explanation: String,
        val reactants: Map<String, Double>,
        val products: Map<String, Double>,
        /** Any one of these must be present; none is used up. */
        val catalysts: Set<String> = emptySet(),
        /** Per second, before temperature and mixing. */
        val rate: Double = 1.0,
        /** °C per portion of extent per 100 mL. Negative cools. */
        val heat: Double = 0.0,
        val needsWater: Boolean = true,
        /** Only without water in the beaker. */
        val dry: Boolean = false,
        val minTemp: Double = -100.0,
        /** Needs a flame: the match, or a burner under a dry beaker. */
        val ignite: Boolean = false,
        /** Once lit, keeps burning until the fuel runs out. */
        val sustains: Boolean = false,
        /** Flame colour while it runs. */
        val flame: Int = 0,
        /** Precipitation: the beaker goes cloudy. */
        val cloud: Boolean = false,
        /** mL of water released (or used, if negative) per portion of extent. */
        val waterMl: Double = 0.0,
    )

    private fun m(vararg p: Pair<String, Double>) = mapOf(*p)

    val REACTIONS: List<Reaction> = listOf(
        // Neutralisation.
        Reaction("neut_hcl_naoh", "Neutralisation", "Acid–base neutralisation",
            "HCl + NaOH → NaCl + H₂O",
            "The acid's H⁺ and the base's OH⁻ combine into water, leaving salt in solution. Watch an indicator change colour as the pH passes 7. It gives off a little heat.",
            m("hcl" to 1.0, "naoh" to 1.0), m("nacl" to 1.0), rate = 8.0, heat = 6.0),
        Reaction("neut_h2so4_naoh", "Neutralisation", "Acid–base neutralisation",
            "H₂SO₄ + 2NaOH → Na₂SO₄ + 2H₂O",
            "Sulfuric acid gives two H⁺ per molecule, so it takes twice as much sodium hydroxide to neutralise it.",
            m("h2so4" to 1.0, "naoh" to 2.0), m("na2so4" to 1.0), rate = 8.0, heat = 12.0),
        Reaction("neut_vinegar_naoh", "Neutralisation", "Weak acid–strong base",
            "CH₃COOH + NaOH → CH₃COONa + H₂O",
            "Acetic acid is weak: only a little of it splits into ions at a time, but the base still uses it all up. The finished solution is slightly basic (about pH 9).",
            m("vinegar" to 1.0, "naoh" to 1.0), m("ch3coona" to 1.0), rate = 6.0, heat = 4.0),
        Reaction("neut_hcl_lime", "Neutralisation", "Acid–base neutralisation",
            "2HCl + Ca(OH)₂ → CaCl₂ + 2H₂O",
            "Calcium hydroxide gives two OH⁻, so it neutralises two HCl.",
            m("hcl" to 2.0, "limewater" to 1.0), m("cacl2" to 1.0), rate = 8.0, heat = 11.0),
        Reaction("neut_hcl_koh", "Neutralisation", "Acid–base neutralisation",
            "HCl + KOH → KCl + H₂O",
            "The same H⁺ + OH⁻ → H₂O reaction, with potassium as the leftover ion this time.",
            m("hcl" to 1.0, "koh" to 1.0), m("kcl" to 1.0), rate = 8.0, heat = 6.0),
        // Gas evolution.
        Reaction("fizz_soda_hcl", "Fizzing", "Gas evolution (acid + carbonate)",
            "NaHCO₃ + HCl → NaCl + H₂O + CO₂↑",
            "Acids break carbonates down into carbon dioxide, which bubbles out. Light a match over it and the CO₂ puts it out.",
            m("nahco3" to 1.0, "hcl" to 1.0), m("nacl" to 1.0, "co2" to 1.0), rate = 2.5, heat = -1.0),
        Reaction("fizz_soda_vinegar", "Volcano", "Gas evolution (acid + carbonate)",
            "NaHCO₃ + CH₃COOH → CH₃COONa + H₂O + CO₂↑",
            "The classic baking-soda volcano. It takes in heat, so the beaker gets slightly colder. Add dish soap first for foam.",
            m("nahco3" to 1.0, "vinegar" to 1.0), m("ch3coona" to 1.0, "co2" to 1.0), rate = 2.0, heat = -3.0),
        Reaction("fizz_soda_h2so4", "Fizzing", "Gas evolution (acid + carbonate)",
            "2NaHCO₃ + H₂SO₄ → Na₂SO₄ + 2H₂O + 2CO₂↑",
            "Each sulfuric acid molecule frees CO₂ from two bicarbonates.",
            m("nahco3" to 2.0, "h2so4" to 1.0), m("na2so4" to 1.0, "co2" to 2.0), rate = 2.5, heat = -1.0),
        Reaction("fizz_marble", "Marble in acid", "Gas evolution (acid + carbonate)",
            "CaCO₃ + 2HCl → CaCl₂ + H₂O + CO₂↑",
            "The chips fizz steadily as acid eats their surface: the same reaction as acid rain on limestone buildings. Stirring speeds it up by bringing fresh acid to the surface.",
            m("caco3" to 1.0, "hcl" to 2.0), m("cacl2" to 1.0, "co2" to 1.0), rate = 0.5, heat = 1.0),
        // Metals and acids.
        Reaction("metal_mg_hcl", "Magnesium in acid", "Single displacement (metal + acid)",
            "Mg + 2HCl → MgCl₂ + H₂↑",
            "Magnesium is reactive enough to push hydrogen out of the acid. The ribbon fizzes away quickly and the beaker warms. Hold a match over it for the hydrogen pop test.",
            m("mg" to 1.0, "hcl" to 2.0), m("mgcl2" to 1.0, "h2" to 1.0), rate = 1.4, heat = 9.0),
        Reaction("metal_mg_h2so4", "Magnesium in acid", "Single displacement (metal + acid)",
            "Mg + H₂SO₄ → MgSO₄ + H₂↑",
            "Fast fizzing of hydrogen as the magnesium dissolves.",
            m("mg" to 1.0, "h2so4" to 1.0), m("mgso4" to 1.0, "h2" to 1.0), rate = 1.4, heat = 9.0),
        Reaction("metal_zn_hcl", "Zinc in acid", "Single displacement (metal + acid)",
            "Zn + 2HCl → ZnCl₂ + H₂↑",
            "Zinc reacts more gently than magnesium: steady bubbles of hydrogen. Its place in the reactivity series sets the speed.",
            m("zn" to 1.0, "hcl" to 2.0), m("zncl2" to 1.0, "h2" to 1.0), rate = 0.45, heat = 4.0),
        Reaction("metal_zn_h2so4", "Zinc in acid", "Single displacement (metal + acid)",
            "Zn + H₂SO₄ → ZnSO₄ + H₂↑",
            "The textbook way to make hydrogen in a school lab.",
            m("zn" to 1.0, "h2so4" to 1.0), m("znso4" to 1.0, "h2" to 1.0), rate = 0.45, heat = 4.0),
        Reaction("metal_fe_hcl", "Iron in acid", "Single displacement (metal + acid)",
            "Fe + 2HCl → FeCl₂ + H₂↑",
            "Iron is only a little more reactive than hydrogen, so this is slow. The solution slowly turns pale green with iron(II) ions.",
            m("fe" to 1.0, "hcl" to 2.0), m("fecl2" to 1.0, "h2" to 1.0), rate = 0.12, heat = 2.0),
        // Displacement (redox).
        Reaction("redox_zn_cu", "Zinc in copper sulfate", "Redox: metal displacement",
            "Zn + CuSO₄ → ZnSO₄ + Cu",
            "Zinc is more reactive than copper, so it gives its electrons to the copper ions. The blue colour, which comes from Cu²⁺, fades, and reddish-brown copper metal builds up.",
            m("zn" to 1.0, "cuso4" to 1.0), m("znso4" to 1.0, "cu" to 1.0), rate = 0.3, heat = 5.0),
        Reaction("redox_fe_cu", "Iron in copper sulfate", "Redox: metal displacement",
            "Fe + CuSO₄ → FeSO₄ + Cu",
            "The iron gets a coat of copper and the blue turns a pale green: copper ions have taken electrons from the iron.",
            m("fe" to 1.0, "cuso4" to 1.0), m("feso4" to 1.0, "cu" to 1.0), rate = 0.25, heat = 4.0),
        Reaction("redox_cu_ag", "Silver tree", "Redox: metal displacement",
            "Cu + 2AgNO₃ → Cu(NO₃)₂ + 2Ag",
            "Copper is more reactive than silver, so silver crystals grow on the wire like frost while the solution turns blue with copper ions.",
            m("cu" to 1.0, "agno3" to 2.0), m("cuno3" to 1.0, "ag" to 2.0), rate = 0.2, heat = 2.0),
        // Precipitation.
        Reaction("ppt_agcl", "Silver chloride", "Precipitation",
            "AgNO₃ + NaCl → AgCl↓ + NaNO₃",
            "Silver and chloride ions can't stay dissolved together, so they come out as a white solid. This is the standard test for chloride.",
            m("agno3" to 1.0, "nacl" to 1.0), m("agcl" to 1.0, "nano3" to 1.0), rate = 4.0, cloud = true),
        Reaction("ppt_agcl_k", "Silver chloride", "Precipitation",
            "AgNO₃ + KCl → AgCl↓ + KNO₃",
            "Any dissolved chloride gives the same white silver chloride.",
            m("agno3" to 1.0, "kcl" to 1.0), m("agcl" to 1.0, "kno3" to 1.0), rate = 4.0, cloud = true),
        Reaction("ppt_agcl_hcl", "Silver chloride", "Precipitation",
            "AgNO₃ + HCl → AgCl↓ + HNO₃",
            "Even the chloride in hydrochloric acid makes white silver chloride.",
            m("agno3" to 1.0, "hcl" to 1.0), m("agcl" to 1.0, "hno3" to 1.0), rate = 4.0, cloud = true),
        Reaction("ppt_agi", "Silver iodide", "Precipitation",
            "AgNO₃ + KI → AgI↓ + KNO₃",
            "Iodide gives a pale yellow precipitate, unlike chloride's white, which is how the halide test tells them apart.",
            m("agno3" to 1.0, "ki" to 1.0), m("agi" to 1.0, "kno3" to 1.0), rate = 4.0, cloud = true),
        Reaction("ppt_pbi2", "Golden rain", "Precipitation",
            "Pb(NO₃)₂ + 2KI → PbI₂↓ + 2KNO₃",
            "A bright yellow solid appears at once. Heat it and it dissolves; cool it again and it comes back as glittering golden flakes.",
            m("pbno3" to 1.0, "ki" to 2.0), m("pbi2" to 1.0, "kno3" to 2.0), rate = 4.0, cloud = true),
        Reaction("ppt_cuoh2", "Copper hydroxide", "Precipitation",
            "CuSO₄ + 2NaOH → Cu(OH)₂↓ + Na₂SO₄",
            "A pale blue, jelly-like solid forms. A blue precipitate with sodium hydroxide is the test for Cu²⁺.",
            m("cuso4" to 1.0, "naoh" to 2.0), m("cuoh2" to 1.0, "na2so4" to 1.0), rate = 4.0, cloud = true),
        Reaction("ppt_feoh3", "Iron(III) hydroxide", "Precipitation",
            "FeCl₃ + 3NaOH → Fe(OH)₃↓ + 3NaCl",
            "A rust-brown solid: the test for Fe³⁺. It is basically rust.",
            m("fecl3" to 1.0, "naoh" to 3.0), m("feoh3" to 1.0, "nacl" to 3.0), rate = 4.0, cloud = true),
        Reaction("ppt_baso4", "Barium sulfate", "Precipitation",
            "BaCl₂ + Na₂SO₄ → BaSO₄↓ + 2NaCl",
            "A dense white solid: the test for sulfate. Barium sulfate is so insoluble that patients drink it for X-rays.",
            m("bacl2" to 1.0, "na2so4" to 1.0), m("baso4" to 1.0, "nacl" to 2.0), rate = 4.0, cloud = true),
        Reaction("ppt_baso4_acid", "Barium sulfate", "Precipitation",
            "BaCl₂ + H₂SO₄ → BaSO₄↓ + 2HCl",
            "The sulfate in sulfuric acid gives the same white solid.",
            m("bacl2" to 1.0, "h2so4" to 1.0), m("baso4" to 1.0, "hcl" to 2.0), rate = 4.0, cloud = true),
        Reaction("ppt_baso4_cu", "Barium sulfate", "Precipitation",
            "BaCl₂ + CuSO₄ → BaSO₄↓ + CuCl₂",
            "White barium sulfate settles out, and the copper stays dissolved, now as green-blue copper chloride.",
            m("bacl2" to 1.0, "cuso4" to 1.0), m("baso4" to 1.0, "cucl2" to 1.0), rate = 4.0, cloud = true),
        Reaction("ppt_limewater", "Limewater turns milky", "Precipitation (test for CO₂)",
            "Ca(OH)₂ + CO₂ → CaCO₃↓ + H₂O",
            "Carbon dioxide turns limewater cloudy with chalk. This is the test for CO₂. Make some gas in a capped beaker, then pour limewater in.",
            m("limewater" to 1.0, "co2" to 1.0), m("caco3" to 1.0), rate = 1.5, cloud = true),
        Reaction("ppt_thio", "Disappearing cross", "Precipitation (redox)",
            "Na₂S₂O₃ + 2HCl → 2NaCl + S↓ + SO₂ + H₂O",
            "Fine sulfur slowly forms and turns the liquid cloudy yellow. A warmer beaker clouds faster: a classic way to measure reaction rate.",
            m("na2s2o3" to 1.0, "hcl" to 2.0), m("nacl" to 2.0, "sulfur" to 1.0, "so2" to 1.0), rate = 0.12, cloud = true),
        // Decomposition.
        Reaction("decomp_h2o2_ki", "Elephant toothpaste", "Catalytic decomposition",
            "2H₂O₂ → 2H₂O + O₂↑  (catalyst: I⁻)",
            "Iodide ions break hydrogen peroxide down fast, releasing oxygen and heat. With dish soap the oxygen is trapped as a huge column of foam. The catalyst isn't used up.",
            m("h2o2" to 2.0), m("o2" to 1.0), catalysts = setOf("ki"), rate = 1.2, heat = 8.0, waterMl = 1.0),
        Reaction("decomp_h2o2_mno2", "Peroxide and MnO₂", "Catalytic decomposition",
            "2H₂O₂ → 2H₂O + O₂↑  (catalyst: MnO₂)",
            "Manganese dioxide gives the peroxide a surface to break down on. Oxygen streams out. Try the glowing-splint test with a match.",
            m("h2o2" to 2.0), m("o2" to 1.0), catalysts = setOf("mno2"), rate = 1.0, heat = 8.0, waterMl = 1.0),
        Reaction("decomp_cuso4", "Dehydrating blue vitriol", "Thermal decomposition",
            "CuSO₄·5H₂O → CuSO₄ + 5H₂O",
            "Heat drives the water out of the crystals, turning them from blue to white. The blue colour depends on water bonded to the copper ions.",
            m("cuso4" to 1.0), m("cuso4anh" to 1.0), dry = true, needsWater = false, minTemp = 110.0, rate = 0.5),
        // Synthesis.
        Reaction("syn_cuso4", "Blue returns", "Hydration (reversible)",
            "CuSO₄ + 5H₂O → CuSO₄·5H₂O",
            "Add water to white anhydrous copper sulfate and the blue comes back, with heat. This is a chemical test for water.",
            m("cuso4anh" to 1.0), m("cuso4" to 1.0), rate = 3.0, heat = 6.0),
        Reaction("syn_cao", "Slaking lime", "Synthesis (exothermic)",
            "CaO + H₂O → Ca(OH)₂",
            "Quicklime grabs water so eagerly that the beaker can get hot enough to steam. The product is limewater.",
            m("cao" to 1.0), m("limewater" to 1.0), rate = 1.0, heat = 22.0, waterMl = -2.0),
        Reaction("syn_fes", "Iron and sulfur", "Synthesis",
            "Fe + S → FeS",
            "Once hot enough, the mixture glows by itself as the reaction gives out heat, making black iron sulfide. The product no longer sticks to a magnet: it's a new compound, not a mixture.",
            m("fe" to 1.0, "sulfur" to 1.0), m("fes" to 1.0), dry = true, needsWater = false, minTemp = 250.0, rate = 0.6, heat = 25.0, flame = 0xFFFF7A1A.toInt()),
        Reaction("complex_starch", "Starch test", "Complex formation",
            "starch + I₂ → starch·I₅⁻ (blue-black)",
            "Iodine fits inside the coiled starch molecules, making an intense blue-black complex. This is the test for starch.",
            m("starch" to 1.0, "iodine" to 1.0), m("starchi" to 1.0), rate = 5.0),
        // Water-reactive metals.
        Reaction("water_na", "Sodium on water", "Single displacement (metal + water)",
            "2Na + 2H₂O → 2NaOH + H₂↑",
            "Sodium floats, melts into a ball from its own heat, and skates around fizzing. The water turns alkaline: add phenolphthalein to see it go pink. Never try this outside a supervised lab.",
            m("na" to 2.0), m("naoh" to 2.0, "h2" to 1.0), rate = 1.6, heat = 14.0, flame = 0x66FFB020),
        Reaction("water_k", "Potassium on water", "Single displacement (metal + water)",
            "2K + 2H₂O → 2KOH + H₂↑",
            "Potassium reacts so hard that the hydrogen catches fire with a lilac flame, the colour of potassium. Group 1 metals get more reactive down the group.",
            m("k" to 2.0), m("koh" to 2.0, "h2" to 1.0), rate = 3.0, heat = 20.0, flame = 0xFFC08CFF.toInt()),
        // Combustion.
        Reaction("burn_h2", "Squeaky pop", "Combustion (test for H₂)",
            "2H₂ + O₂ → 2H₂O",
            "A lit match makes the hydrogen in the beaker burn in a tiny explosion with a squeaky pop. This is the test for hydrogen.",
            m("h2" to 2.0), emptyMap(), needsWater = false, ignite = true, rate = 40.0, flame = 0xFFFFE6A0.toInt()),
        Reaction("burn_mg", "Burning magnesium", "Combustion (oxidation)",
            "2Mg + O₂ → 2MgO",
            "Magnesium burns with a blinding white light, leaving white magnesium oxide. Real labs say never look straight at it.",
            m("mg" to 2.0), m("mgo" to 2.0), needsWater = false, dry = true, ignite = true, sustains = true, rate = 0.35, heat = 30.0, flame = 0xFFFFFFFF.toInt()),
        Reaction("burn_ethanol", "Burning ethanol", "Combustion",
            "C₂H₅OH + 3O₂ → 2CO₂ + 3H₂O",
            "Ethanol burns with a clean, almost invisible blue flame, making carbon dioxide and water. Spirit burners work this way.",
            m("ethanol" to 1.0), m("co2" to 2.0), needsWater = false, ignite = true, sustains = true, rate = 0.12, heat = 12.0, flame = 0xCC5A8CFF.toInt()),
    )

    // ── State ───────────────────────────────────────────────────────────────────────

    class Particle(var x: Float, var y: Float, var r: Float, var v: Float, var life: Float, var color: Int)

    class Beaker(val name: String, var x: Float) {
        val contents = LinkedHashMap<String, Double>()
        /** How much of each soluble solid has dissolved so far (its heat applied). */
        val dissolved = HashMap<String, Double>()
        var volume = 0.0
        var temp = AMBIENT
        var capped = false
        var burner = false
        var ice = false
        var stirring = false
        var meter = true
        var shake = 0f
        var ignite = 0f
        var burning: String? = null
        var flameTest = 0f
        var flameColor = 0
        var flash = 0f
        var flashColor = 0
        var foam = 0.0
        var cloud = 0.0
        var cloudColor = 0
        var gasRate = 0.0
        /** Bottom centre, as fractions of the bench; y is set when resting. */
        var y = REST_Y
        var tilt = 0f
        var held = false
        var pourTo = -1
        var pouring = 0.0
        val bubbles = ArrayList<Particle>()
        val vapour = ArrayList<Particle>()
        internal val active = HashMap<String, Float>()
        internal var boilingLogged = false
        internal var frozenLogged = false

        fun amount(id: String) = contents[id] ?: 0.0
        val gas: Double get() = contents.entries.sumOf { (id, a) -> if (byId[id]?.phase == Phase.GAS) a else 0.0 }
        val frozen: Boolean get() = volume > 1 && temp <= 0.0
        val boiling: Boolean get() = volume > 1 && temp >= 99.5

        fun clear() {
            contents.clear(); dissolved.clear(); volume = 0.0; foam = 0.0; cloud = 0.0
            burning = null; bubbles.clear(); vapour.clear(); active.clear()
            boilingLogged = false; frozenLogged = false
        }
    }

    class Entry(
        val time: Float,
        val beaker: String,
        val title: String,
        val type: String,
        val equation: String,
        val explanation: String,
    )

    const val AMBIENT = 22.0
    const val CAPACITY = 250.0
    const val REST_Y = 0.86f
    private const val PORTION_MOL = 0.005

    class Bench {
        val beakers = listOf(Beaker("A", 0.3f), Beaker("B", 0.7f))
        val log = ArrayList<Entry>()
        var selected = 0
        var time = 0f
        /** Device gravity angle in radians: 0 is screen-down. */
        var gravity = 0f
        private val rng = Random(7)

        val current: Beaker get() = beakers[selected]

        fun note(b: Beaker, title: String, type: String, equation: String, text: String) {
            log.add(0, Entry(time, b.name, title, type, equation, text))
            if (log.size > 60) log.removeAt(log.size - 1)
        }

        fun add(index: Int, id: String) {
            val b = beakers[index]
            val c = byId[id] ?: return
            if (b.capped) {
                note(b, "The lid is on", "Observation", "", "Take the lid off before adding ${c.name.lowercase()}.")
                return
            }
            if (b.volume + c.liquid > CAPACITY) {
                note(b, "Beaker full", "Observation", "", "There's no room for more. Pour some into the other beaker or empty it.")
                return
            }
            if (id != "water") b.contents[id] = b.amount(id) + 1.0
            b.volume += c.liquid
            if (c.note.isNotEmpty() && b.amount(id) <= 1.0) {
                note(b, "Added ${c.name}", "Safety", c.formula, c.note)
            }
        }

        fun toggleLid(b: Beaker) {
            b.capped = !b.capped
            if (!b.capped && b.gas > 0.6) {
                note(b, "Hiss", "Observation", "", "Gas rushes out as the lid comes off.")
                b.contents.keys.toList().forEach { if (byId[it]?.phase == Phase.GAS) b.contents[it] = b.amount(it) * 0.2 }
            }
        }

        fun shake(b: Beaker) {
            b.shake = 1.2f
            b.cloud = max(b.cloud, if (insolubleSolids(b) > 0.2) 0.6 else 0.0)
        }

        fun strikeMatch(b: Beaker) {
            if (b.capped) {
                note(b, "Lid's on", "Observation", "", "A flame can't reach inside a capped beaker.")
                return
            }
            b.ignite = 1.6f
            val o2 = b.amount("o2"); val co2 = b.amount("co2"); val h2 = b.amount("h2")
            when {
                h2 > 0.05 -> Unit // The pop reaction logs itself.
                o2 > 0.05 -> note(b, "The splint relights", "Test for oxygen", "",
                    "A glowing splint bursts back into flame in oxygen, which supports burning more strongly than air (21% oxygen).")
                co2 > 0.05 -> {
                    b.ignite = 0.2f
                    note(b, "The flame goes out", "Test for carbon dioxide", "",
                        "Carbon dioxide is heavier than air and doesn't support burning, so it smothers the flame. That's how CO₂ extinguishers work.")
                }
            }
        }

        fun flameTest(b: Beaker) {
            val ions = HashMap<String, Double>()
            b.contents.forEach { (id, a) -> byId[id]?.ion?.let { ions[it] = (ions[it] ?: 0.0) + a } }
            if (ions.isEmpty()) {
                note(b, "Flame test: no colour", "Flame test", "", "Nothing in this beaker colours a flame. Try a metal salt such as lithium, strontium, copper or potassium chloride.")
                return
            }
            val top = ions.maxByOrNull { it.value }!!.key
            val (color, text) = FLAME[top] ?: return
            b.flameTest = 2.8f
            b.flameColor = color
            val masked = if (top != "Na" && (ions["Na"] ?: 0.0) > 0.3) " Sodium's yellow often drowns this out; chemists look through blue cobalt glass to filter it." else ""
            note(b, "Flame test: $top", "Flame test", "", text + masked)
        }

        fun filter(b: Beaker) {
            val solids = b.contents.keys.filter { val c = byId[it]; c != null && c.phase == Phase.SOLID && !c.soluble }
            if (solids.isEmpty() || b.volume < 1) {
                note(b, "Nothing to filter", "Filtration", "", "Filtering separates an insoluble solid from a liquid, so it needs both.")
                return
            }
            val names = solids.mapNotNull { byId[it]?.name?.lowercase() }
            solids.forEach { b.contents.remove(it) }
            b.cloud = 0.0
            note(b, "Filtered", "Filtration", "", "The filter paper kept the ${names.joinToString(", ")}; the clear filtrate passed through.")
        }

        fun empty(b: Beaker) {
            b.clear()
            b.capped = false
        }

        fun step(dt: Float) {
            time += dt
            beakers.forEach { stepBeaker(it, dt) }
        }

        private fun stepBeaker(b: Beaker, dt: Float) {
            // Temperature.
            var dT = (AMBIENT - b.temp) * 0.015 * dt
            if (b.burner) dT += 1100.0 / (b.volume + 40.0) * dt
            if (b.ice) dT += (-8.0 - b.temp) * 0.22 * dt
            b.temp += dT
            if (b.volume > 1 && b.temp > 100.0) {
                // Boiling holds the temperature at 100 °C while the water goes.
                val lost = min(b.volume, (b.temp - 100.0) * 0.6 + 1.5 * dt)
                b.volume -= lost
                b.temp = 100.0
                if (!b.boilingLogged) {
                    b.boilingLogged = true
                    note(b, "Boiling", "Physical change", "H₂O(l) → H₂O(g)",
                        "At 100 °C the water turns to steam. The temperature stays put while it boils: the energy goes into separating molecules, not heating them.")
                }
                if (b.volume <= 1) {
                    b.volume = 0.0
                    val left = b.contents.keys.mapNotNull { byId[it] }.filter { it.phase != Phase.GAS && !it.indicator }
                    note(b, "Boiled dry", "Physical change", "",
                        if (left.isEmpty()) "Only water was in it, so nothing is left."
                        else "Evaporating the water left solid ${left.joinToString(", ") { it.name.lowercase() }} behind: crystallisation.")
                    b.dissolved.clear()
                }
            } else if (b.volume > 1 && b.temp < 95) {
                b.boilingLogged = false
            }
            b.temp = b.temp.coerceIn(-10.0, if (b.volume > 1) 100.0 else 480.0)
            if (b.frozen && !b.frozenLogged) {
                b.frozenLogged = true
                note(b, "Frozen", "Physical change", "H₂O(l) → H₂O(s)",
                    "Below 0 °C the water freezes and reactions in it practically stop. Dissolved salts lower the freezing point a little, which is why salt melts ice on roads.")
            }
            if (!b.frozen) b.frozenLogged = false

            b.shake = max(0f, b.shake - dt)
            b.ignite = max(0f, b.ignite - dt)
            b.flameTest = max(0f, b.flameTest - dt)
            b.flash = max(0f, b.flash - dt * 1.6f)

            // Dissolving.
            if (b.volume > 1 && !b.frozen) {
                val mixing = 0.6 + (if (b.stirring) 1.0 else 0.0) + (if (b.shake > 0) 1.5 else 0.0)
                b.contents.forEach { (id, a) ->
                    val c = byId[id] ?: return@forEach
                    if (c.phase != Phase.SOLID || !c.soluble) return@forEach
                    val done = b.dissolved[id] ?: 0.0
                    if (done >= a) return@forEach
                    val d = min(a - done, mixing * dt)
                    b.dissolved[id] = done + d
                    if (c.dissolveHeat != 0.0) b.temp += c.dissolveHeat * d * 100.0 / max(b.volume, 25.0)
                    if (done == 0.0 && c.dissolveHeat < 0) note(b, "Dissolving takes in heat", "Endothermic dissolving", "${c.formula}(s) → ions(aq)",
                        "${c.name} pulls heat from the water as it dissolves, so the beaker gets colder. Instant cold packs work this way.")
                }
            }

            // Reactions.
            var gasMade = 0.0
            if (!b.frozen) for (r in REACTIONS) gasMade += run(b, r, dt)
            b.gasRate = b.gasRate * 0.8 + gasMade / dt * 0.2

            // Gases leave an open beaker; a capped one holds pressure until the lid pops.
            val gases = b.contents.keys.filter { byId[it]?.phase == Phase.GAS }
            if (!b.capped) {
                gases.forEach { b.contents[it] = b.amount(it) * exp(-0.3 * dt) }
            } else if (b.gas > 3.0) {
                b.capped = false
                b.flash = 1f; b.flashColor = 0xFFFFFFFF.toInt()
                gases.forEach { b.contents[it] = b.amount(it) * 0.25 }
                note(b, "The lid popped off", "Observation", "",
                    "Gas built up pressure inside the sealed beaker until it forced the lid off. Never seal a reaction that makes gas.")
            }
            b.contents.entries.removeAll { it.value < 1e-4 }
            b.dissolved.keys.retainAll(b.contents.keys)

            // Foam: gas trapped by soap.
            if (b.amount("soap") > 0 && b.volume > 1) b.foam += b.gasRate * dt * 3.0
            b.foam = max(0.0, b.foam - dt * 0.03 - b.foam * 0.02 * dt)
            b.cloud = max(0.0, b.cloud - dt * (if (b.stirring || b.shake > 0) 0.02 else 0.12))

            // Pouring.
            b.pouring = 0.0
            pourOut(b, dt)

            effects(b, dt)
        }

        /** Runs one reaction for [dt]. Returns gas produced. */
        private fun run(b: Beaker, r: Reaction, dt: Float): Double {
            var limit = Double.MAX_VALUE
            for ((id, coef) in r.reactants) {
                val a = b.amount(id)
                if (a <= 1e-4) {
                    if (b.burning == r.id) b.burning = null
                    return 0.0
                }
                limit = min(limit, a / coef)
            }
            if (r.catalysts.isNotEmpty() && r.catalysts.none { b.amount(it) > 1e-4 }) return 0.0
            val wet = b.volume > 1
            if (r.needsWater && !wet) return 0.0
            if (r.dry && wet) return 0.0
            if (b.temp < r.minTemp) return 0.0
            val lit = b.ignite > 0 || b.burning == r.id || (r.dry && b.burner && b.temp > 300)
            if (r.ignite && !lit) {
                if (b.burning == r.id) b.burning = null
                return 0.0
            }
            if (r.sustains) b.burning = r.id

            val solid = r.reactants.keys.any { byId[it]?.let { c -> c.phase == Phase.SOLID && !c.soluble } == true }
            val mixing = when {
                solid -> 0.5 + (if (b.stirring) 0.8 else 0.0) + (if (b.shake > 0) 1.2 else 0.0)
                else -> 1.0 + (if (b.shake > 0) 0.5 else 0.0)
            }
            val warmth = if (r.ignite) 1.0 else 2.0.pow((b.temp - AMBIENT) / 12.0).coerceIn(0.25, 8.0)
            val k = r.rate * mixing * warmth
            var dx = limit * (1 - exp(-k * dt))
            if (limit < 0.003 || dx < 1e-5) dx = limit
            if (dx <= 0) return 0.0

            r.reactants.forEach { (id, coef) -> b.contents[id] = b.amount(id) - coef * dx }
            var gas = 0.0
            r.products.forEach { (id, coef) ->
                b.contents[id] = b.amount(id) + coef * dx
                if (byId[id]?.phase == Phase.GAS) gas += coef * dx
                // A new solid that's soluble starts undissolved only if made dry.
                if (wet && byId[id]?.soluble == true) b.dissolved[id] = (b.dissolved[id] ?: 0.0) + coef * dx
            }
            b.temp += r.heat * dx * 100.0 / max(b.volume, 25.0)
            b.volume = max(0.0, b.volume + r.waterMl * dx)
            if (r.cloud) {
                b.cloud = min(1.0, b.cloud + dx * 2.0)
                b.cloudColor = r.products.keys.firstNotNullOfOrNull { id -> byId[id]?.takeIf { it.phase == Phase.SOLID }?.color } ?: b.cloudColor
            }
            if (r.flame != 0) {
                b.flash = max(b.flash, if (r.id == "burn_h2") 1f else 0.6f)
                b.flashColor = r.flame
            }

            val last = b.active[r.id]
            if (last == null || time - last > 4f) {
                note(b, r.title, r.type, r.equation, r.explanation)
            }
            b.active[r.id] = time
            if (r.sustains && b.amount(r.reactants.keys.first()) < 1e-3) b.burning = null
            return gas
        }

        private fun pourOut(b: Beaker, dt: Float) {
            if (b.volume <= 1 || b.capped || b.frozen) return
            val phi = surfaceAngle(b)
            val fill = fillHeight(b.volume)
            val lip = fill + 0.5f * BEAKER_INNER_W * abs(kotlin.math.tan(phi))
            if (lip <= 1f) return
            val ml = min(b.volume, (lip - 1f) * 160.0 * dt)
            if (ml <= 0) return
            val f = ml / b.volume
            val target = beakers.firstOrNull { it !== b && it === beakers.getOrNull(b.pourTo) }
            b.pouring = ml / dt
            if (target != null && !target.capped) {
                target.volume += ml
                b.contents.keys.toList().forEach { id ->
                    val c = byId[id] ?: return@forEach
                    if (c.phase == Phase.GAS) {
                        // Heavy CO₂ pours too, which is what makes the limewater test work.
                        if (id == "co2") { val moved = b.amount(id) * f * 2; target.contents[id] = target.amount(id) + moved; b.contents[id] = b.amount(id) - moved }
                        return@forEach
                    }
                    val share = if (c.phase == Phase.SOLID && !c.soluble) f * (0.2 + 0.8 * b.cloud) else f
                    val moved = b.amount(id) * share
                    target.contents[id] = target.amount(id) + moved
                    b.contents[id] = b.amount(id) - moved
                    if (c.soluble && b.volume > 1) target.dissolved[id] = (target.dissolved[id] ?: 0.0) + moved
                }
                // Heat mixes in proportion.
                target.temp = (target.temp * (target.volume - ml) + b.temp * ml) / target.volume
            } else {
                b.contents.keys.toList().forEach { id -> b.contents[id] = b.amount(id) * (1 - f) }
            }
            b.volume -= ml
            if (b.volume < 1) { b.volume = 0.0; b.dissolved.clear() }
        }

        private fun effects(b: Beaker, dt: Float) {
            val surface = fillHeight(b.volume)
            // Bubbles from gas and from boiling.
            val rate = (b.gasRate * 40 + (if (b.boiling) 30 else 0)).coerceAtMost(90.0)
            if (b.volume > 1 && !b.frozen && rng.nextDouble() < rate * dt) {
                repeat(1 + (rate * dt).toInt()) {
                    b.bubbles += Particle(rng.nextFloat() - 0.5f, 0.02f, 0.012f + rng.nextFloat() * 0.02f, 0.25f + rng.nextFloat() * 0.35f, 1f, 0)
                }
            }
            b.bubbles.forEach { it.y += it.v * dt; it.x += (rng.nextFloat() - 0.5f) * 0.02f }
            b.bubbles.removeAll { it.y > surface }
            if (b.bubbles.size > 160) b.bubbles.subList(0, b.bubbles.size - 160).clear()

            // Steam, smoke and gas above the beaker.
            val steam = b.boiling || (b.temp > 70 && b.volume > 1)
            val smoke = b.burning != null
            if ((steam || smoke) && !b.capped && rng.nextDouble() < 18 * dt) {
                val color = if (smoke && b.burning == "burn_mg") 0x88FFFFFF.toInt() else if (smoke) 0x55808080 else 0x55E8F0FF
                b.vapour += Particle(rng.nextFloat() * 0.6f - 0.3f, 1.0f, 0.05f + rng.nextFloat() * 0.05f, 0.25f + rng.nextFloat() * 0.2f, 1f, color)
            }
            b.vapour.forEach { it.y += it.v * dt; it.r += dt * 0.06f; it.life -= dt * 0.5f; it.x += (rng.nextFloat() - 0.5f) * 0.05f }
            b.vapour.removeAll { it.life <= 0 }
        }

        fun insolubleSolids(b: Beaker): Double =
            b.contents.entries.sumOf { (id, a) -> byId[id]?.let { c -> if (c.phase == Phase.SOLID && !c.soluble) a else 0.0 } ?: 0.0 }

        /** The liquid surface's slope inside the beaker, from its tilt and the device's. */
        fun surfaceAngle(b: Beaker): Float = (b.tilt + gravity).coerceIn(-1.45f, 1.45f)
    }

    /** Fraction of the inner height the liquid would fill when level. */
    fun fillHeight(volume: Double): Float = (volume / CAPACITY * 0.92).toFloat().coerceIn(0f, 1.1f)

    /** Inner width over inner height. */
    const val BEAKER_INNER_W = 0.86f

    // ── Readings ────────────────────────────────────────────────────────────────────

    fun ph(b: Beaker): Double? {
        if (b.volume < 1) return null
        var strong = 0.0
        b.contents.forEach { (id, a) -> byId[id]?.let { strong += (it.acid - it.base) * a } }
        val litres = b.volume / 1000.0
        if (strong > 1e-3) return (-log10(strong * PORTION_MOL / litres)).coerceIn(0.0, 14.0)
        if (strong < -1e-3) return (14.0 + log10(-strong * PORTION_MOL / litres)).coerceIn(0.0, 14.0)
        val weak = b.contents.entries.mapNotNull { (id, a) -> byId[id]?.weakPh?.let { it to a } }
        if (weak.isEmpty()) return 7.0
        // Weighted in log space, so a little acid in a lot of salt still reads acidic.
        val total = weak.sumOf { it.second }
        val vinegar = b.amount("vinegar")
        if (vinegar > 1e-3) {
            val c = vinegar * PORTION_MOL / litres
            return (-log10(sqrt(1.8e-5 * c))).coerceIn(2.0, 7.0)
        }
        return weak.sumOf { it.first * it.second } / total
    }

    /** Universal indicator colours, pH 0–14. */
    private val UNIVERSAL = intArrayOf(
        0xFFD0202A.toInt(), 0xFFE8302A.toInt(), 0xFFF0602A.toInt(), 0xFFF5902A.toInt(), 0xFFF8C02A.toInt(),
        0xFFF0E030.toInt(), 0xFFC8E040.toInt(), 0xFF50C850.toInt(), 0xFF30A880.toInt(), 0xFF2088B0.toInt(),
        0xFF2060C8.toInt(), 0xFF3040B8.toInt(), 0xFF4830A8.toInt(), 0xFF582898.toInt(), 0xFF602088.toInt(),
    )
    private val CABBAGE = intArrayOf(
        0xFFD0204A.toInt(), 0xFFD02860.toInt(), 0xFFC83078.toInt(), 0xFFB03890.toInt(), 0xFF9040A0.toInt(),
        0xFF7848A8.toInt(), 0xFF6050B0.toInt(), 0xFF5058B8.toInt(), 0xFF4070B0.toInt(), 0xFF3890A0.toInt(),
        0xFF30A888.toInt(), 0xFF40B860.toInt(), 0xFF80C840.toInt(), 0xFFC8D030.toInt(), 0xFFE0D020.toInt(),
    )

    private fun ramp(table: IntArray, ph: Double): Int {
        val x = ph.coerceIn(0.0, 14.0)
        val i = x.toInt().coerceAtMost(13)
        return Sketch.mix(table[i], table[i + 1], (x - i).toFloat())
    }

    /** The liquid's colour: water, dissolved colours, then indicators on top. */
    fun liquidColor(b: Beaker): Int {
        var color = 0x38A8D8FF
        val litres = max(b.volume, 1.0) / 1000.0
        b.contents.forEach { (id, a) ->
            val c = byId[id] ?: return@forEach
            if (Sketch.alpha(c.color) == 0 || c.indicator) return@forEach
            val dissolvedSolid = c.phase == Phase.SOLID && c.soluble
            if (c.phase != Phase.AQUEOUS && c.phase != Phase.LIQUID && !dissolvedSolid) return@forEach
            val amount = if (dissolvedSolid) (b.dissolved[id] ?: 0.0) else a
            val conc = amount * PORTION_MOL / litres
            val strength = (conc * 5).coerceIn(0.0, 1.0).toFloat()
            val solidColor = if (dissolvedSolid) Sketch.argb(200, Sketch.red(c.color), Sketch.green(c.color), Sketch.blue(c.color)) else c.color
            color = Sketch.mix(color, Sketch.argb(max(Sketch.alpha(solidColor), 120), Sketch.red(solidColor), Sketch.green(solidColor), Sketch.blue(solidColor)), strength)
        }
        val ph = ph(b) ?: return color
        if (b.amount("universal") > 0) color = Sketch.mix(color, Sketch.fade(ramp(UNIVERSAL, ph), 0.85f), 0.85f)
        if (b.amount("cabbage") > 0) color = Sketch.mix(color, Sketch.fade(ramp(CABBAGE, ph), 0.85f), 0.8f)
        if (b.amount("phenol") > 0 && ph > 8.2) {
            val pink = ((ph - 8.2) / 1.8).coerceIn(0.0, 1.0).toFloat()
            color = Sketch.mix(color, 0xDDE0207A.toInt(), pink * 0.9f)
        }
        return color
    }

    private val FLAME = mapOf(
        "Li" to (0xFFE8203A.toInt() to "Lithium burns crimson red. Each metal's electrons jump to higher energy levels in the heat, then fall back and give out light of exact colours: a fingerprint."),
        "Na" to (0xFFFFB020.toInt() to "Sodium gives a strong, lasting yellow-orange, the colour of old street lamps."),
        "K" to (0xFFC08CFF.toInt() to "Potassium gives a pale lilac flame."),
        "Ca" to (0xFFFF6A2A.toInt() to "Calcium gives an orange-red flame."),
        "Sr" to (0xFFFF1E4A.toInt() to "Strontium burns a deep red: it's the red in fireworks."),
        "Cu" to (0xFF20E0B0.toInt() to "Copper gives a blue-green flame."),
        "Ba" to (0xFFA8FF60.toInt() to "Barium gives an apple-green flame, the green in fireworks."),
    )

    /** One line for the meter. */
    fun meterText(b: Beaker): String {
        val t = "${(b.temp * 10).toInt() / 10.0} °C"
        val p = ph(b)?.let { " · pH ${(it * 10).toInt() / 10.0}" } ?: ""
        return "$t$p · ${b.volume.toInt()} mL"
    }

    /** What's in the beaker, for the list under the bench. */
    fun contentsText(b: Beaker): String {
        val parts = b.contents.entries.filter { it.value > 0.01 }.mapNotNull { (id, a) ->
            val c = byId[id] ?: return@mapNotNull null
            val amount = if (a >= 10) a.toInt().toString() else ((a * 10).toInt() / 10.0).toString()
            "${c.formula} ×$amount"
        }
        return when {
            parts.isEmpty() && b.volume > 1 -> "Water"
            parts.isEmpty() -> "Empty"
            else -> parts.joinToString("  ")
        }
    }

    // ── Rendering ───────────────────────────────────────────────────────────────────

    class Frame(val cx: Float, val bottom: Float, val w: Float, val h: Float)

    fun beakerSize(width: Float, height: Float): Pair<Float, Float> {
        val w = min(width * 0.25f, height * 0.36f)
        return w to w * 1.18f
    }

    fun frame(bench: Bench, i: Int, width: Float, height: Float): Frame {
        val b = bench.beakers[i]
        val (w, h) = beakerSize(width, height)
        val lift = if (b.burner && !b.held) h * 0.2f else 0f
        val jiggle = if (b.shake > 0) kotlin.math.sin(b.shake * 40f) * w * 0.06f else 0f
        return Frame(b.x * width + jiggle, b.y * height - lift, w, h)
    }

    /** Which beaker is at a point, or −1. */
    fun hit(bench: Bench, x: Float, y: Float, width: Float, height: Float): Int {
        for (i in bench.beakers.indices.reversed()) {
            val f = frame(bench, i, width, height)
            if (x in f.cx - f.w * 0.65f..f.cx + f.w * 0.65f && y in f.bottom - f.h * 1.1f..f.bottom + f.h * 0.1f) return i
        }
        return -1
    }

    /**
     * Holding a beaker above the other tips it toward it and aims the pour. Called by the views while
     * a beaker is dragged.
     */
    fun aimPour(bench: Bench, i: Int, width: Float, height: Float) {
        val b = bench.beakers[i]
        val o = bench.beakers.indices.firstOrNull { it != i } ?: return
        val f = frame(bench, i, width, height)
        val g = frame(bench, o, width, height)
        val above = f.bottom < g.bottom - g.h * 0.6f
        val dx = g.cx - f.cx
        val near = abs(dx) < f.w * 1.6f
        b.pourTo = if (above && near) o else -1
        val target = if (above && near) (if (dx >= 0) 1.75f else -1.75f) * (1f - (abs(dx) / (f.w * 1.6f)) * 0.35f) else 0f
        b.tilt += (target - b.tilt) * 0.25f
    }

    fun settle(b: Beaker) {
        b.pourTo = -1
        b.tilt *= 0.7f
        if (abs(b.tilt) < 0.01f) b.tilt = 0f
        b.y += (REST_Y - b.y) * 0.3f
    }

    /** [unit] is pixels per drawing unit: the screen density on a phone, 1 on a desktop. */
    fun render(bench: Bench, width: Float, height: Float, accent: Int, unit: Float = 1f): List<Sketch> {
        val out = ArrayList<Sketch>()
        val table = REST_Y * height
        out += Sketch.Path(floatArrayOf(0f, table, width, table, width, height, 0f, height), closed = true, fill = 0xFF1B2130.toInt())
        out += Sketch.Path(floatArrayOf(0f, table, width, table), stroke = 0xFF3A4660.toInt(), width = 2f * unit)
        // Draw the held beaker last so it passes in front.
        val order = bench.beakers.indices.sortedBy { if (bench.beakers[it].held) 1 else 0 }
        order.forEach { drawBeaker(out, bench, it, width, height, accent, unit) }
        return out
    }

    private fun drawBeaker(out: MutableList<Sketch>, bench: Bench, i: Int, width: Float, height: Float, accent: Int, u: Float) {
        val b = bench.beakers[i]
        val f = frame(bench, i, width, height)
        val a = b.tilt
        val ca = kotlin.math.cos(a); val sa = kotlin.math.sin(a)
        // Local: origin at the bottom centre, y up. World: screen pixels.
        fun wx(lx: Float, ly: Float) = f.cx + lx * ca + ly * sa
        fun wy(lx: Float, ly: Float) = f.bottom + lx * sa - ly * ca
        fun poly(pts: List<Pair<Float, Float>>): FloatArray {
            val xy = FloatArray(pts.size * 2)
            pts.forEachIndexed { k, (lx, ly) -> xy[k * 2] = wx(lx, ly); xy[k * 2 + 1] = wy(lx, ly) }
            return xy
        }
        val hw = f.w / 2f
        val iw = f.w * 0.94f
        val ih = iw / BEAKER_INNER_W
        val table = REST_Y * height

        // Burner and tripod under a resting beaker.
        if (b.burner && !b.held) {
            val base = table
            out += Sketch.Path(floatArrayOf(f.cx - hw, f.bottom, f.cx - hw * 0.8f, base), stroke = 0xFF8090A8.toInt(), width = 3f * u)
            out += Sketch.Path(floatArrayOf(f.cx + hw, f.bottom, f.cx + hw * 0.8f, base), stroke = 0xFF8090A8.toInt(), width = 3f * u)
            out += Sketch.Path(floatArrayOf(f.cx - hw * 1.05f, f.bottom, f.cx + hw * 1.05f, f.bottom), stroke = 0xFF8090A8.toInt(), width = 3f * u)
            val flick = kotlin.math.sin(bench.time * 30f) * 0.08f + 1f
            val fh = (f.bottom - base) * -0.9f * flick
            out += Sketch.Path(floatArrayOf(f.cx - hw * 0.22f, base, f.cx, base - fh, f.cx + hw * 0.22f, base), closed = true, fill = 0xCC3A7BFF.toInt())
            out += Sketch.Path(floatArrayOf(f.cx - hw * 0.1f, base, f.cx, base - fh * 0.55f, f.cx + hw * 0.1f, base), closed = true, fill = 0xEEA8D8FF.toInt())
            out += Sketch.Path(floatArrayOf(f.cx - hw * 0.18f, base, f.cx + hw * 0.18f, base, f.cx + hw * 0.18f, base + 6f * u, f.cx - hw * 0.18f, base + 6f * u), closed = true, fill = 0xFF5A6478.toInt())
        }
        // Ice bath behind the lower part.
        if (b.ice && !b.held) {
            val top = f.bottom - f.h * 0.42f
            out += Sketch.Path(floatArrayOf(f.cx - hw * 1.35f, top, f.cx + hw * 1.35f, top, f.cx + hw * 1.25f, f.bottom + 4, f.cx - hw * 1.25f, f.bottom + 4), closed = true, fill = 0x553FA8FF, stroke = 0x88B8E0FF.toInt(), width = 2f * u)
            for (k in 0 until 6) {
                val x = f.cx - hw * 1.2f + (k % 3) * hw * 0.2f + (if (k >= 3) hw * 1.8f else 0f)
                val y = top + (6 + (k % 2) * 10f) * u
                val c = 12f * u
                out += Sketch.Path(floatArrayOf(x, y, x + c, y, x + c, y + c, x, y + c), closed = true, fill = 0xAAE8F6FF.toInt())
            }
        }

        // Liquid.
        val phi = bench.surfaceAngle(b)
        val fill = fillHeight(b.volume) * ih
        if (b.volume > 0.5) {
            val tanPhi = kotlin.math.tan(phi)
            // Clip the inner rectangle by the surface line ly ≤ fill + lx·tan φ.
            val rect = listOf(-iw / 2 to 0f, iw / 2 to 0f, iw / 2 to ih, -iw / 2 to ih)
            val clipped = clipBelow(rect) { lx -> fill + lx * tanPhi }
            if (clipped.size >= 3) {
                val liquid = if (b.frozen) 0xCCDDF2FF.toInt() else liquidColor(b)
                out += Sketch.Path(poly(clipped), closed = true, fill = liquid)
                if (b.cloud > 0.02) out += Sketch.Path(poly(clipped), closed = true, fill = Sketch.fade(b.cloudColor, (b.cloud * 0.8).toFloat()))
                // The surface highlight.
                val l = (-iw / 2).coerceAtLeast(-iw / 2); val r = iw / 2
                val yl = (fill + l * tanPhi).coerceIn(0f, ih); val yr = (fill + r * tanPhi).coerceIn(0f, ih)
                out += Sketch.Path(poly(listOf(l to yl, r to yr)), stroke = if (b.frozen) 0xFFFFFFFF.toInt() else 0x88FFFFFF.toInt(), width = 2f * u)
                if (b.frozen) {
                    out += Sketch.Path(poly(listOf(-iw * 0.3f to fill * 0.2f, -iw * 0.05f to fill * 0.55f, iw * 0.2f to fill * 0.4f)), stroke = 0xAAFFFFFF.toInt(), width = 1.5f * u)
                }
            }
            // Bubbles.
            b.bubbles.forEach { p ->
                val lx = p.x * iw * 0.9f
                val ly = p.y * ih
                if (ly < fill + lx * tanPhi) out += Sketch.Circle(wx(lx, ly), wy(lx, ly), p.r * f.w, stroke = 0xCCFFFFFF.toInt(), width = 1.2f * u)
            }
        }

        // Solids at the bottom.
        val solids = b.contents.entries.mapNotNull { (id, amt) ->
            val c = byId[id] ?: return@mapNotNull null
            if (c.phase != Phase.SOLID) return@mapNotNull null
            val visible = if (c.soluble && b.volume > 1) amt - (b.dissolved[id] ?: 0.0) else amt
            if (visible > 0.02) c to visible else null
        }
        var layer = 0f
        solids.forEach { (c, amt) ->
            val hgt = (amt.toFloat() * 0.035f * ih).coerceAtMost(ih * 0.18f)
            val metal = c.id in setOf("zn", "fe", "mg", "cu", "na", "k", "ag", "caco3")
            if (metal) {
                // Pieces rather than a layer.
                val count = (amt * 3).toInt().coerceIn(1, 12)
                val seed = c.id.hashCode()
                for (k in 0 until count) {
                    val hx = ((seed * 31 + k * 977) and 0x3FF) / 1023f - 0.5f
                    val lx = hx * iw * 0.8f
                    val ly = layer + 4f + (k % 3) * 5f
                    val float = if (c.id == "na" || c.id == "k") (fill - 4f).coerceAtLeast(4f) else ly
                    val skate = if ((c.id == "na" || c.id == "k") && b.volume > 1) kotlin.math.sin(bench.time * 3f + k) * iw * 0.3f else 0f
                    out += Sketch.Circle(wx(lx + skate, float), wy(lx + skate, float), f.w * 0.04f, fill = c.color, stroke = 0x55000000, width = 1f * u)
                }
            } else {
                out += Sketch.Path(poly(listOf(-iw / 2 to layer, iw / 2 to layer, iw / 2 to layer + hgt, -iw / 2 to layer + hgt)), closed = true, fill = Sketch.argb(230, Sketch.red(c.color), Sketch.green(c.color), Sketch.blue(c.color)))
                layer += hgt
            }
        }

        // Foam.
        if (b.foam > 0.05) {
            val foamH = (b.foam.toFloat() * ih * 0.25f)
            val top = fill + foamH
            val n = 14
            for (k in 0 until n) {
                val lx = -iw / 2 + iw * (k + 0.5f) / n
                val ly = (fill + foamH * (0.4f + 0.6f * ((k * 7) % 5) / 5f)).coerceAtMost(top)
                out += Sketch.Circle(wx(lx, ly), wy(lx, ly), f.w * 0.08f, fill = 0xF0F4F8F0.toInt())
            }
            if (top > ih) {
                // Overflowing down the side.
                val over = ((top - ih) / ih).coerceAtMost(1.2f)
                for (k in 0 until 5) {
                    val lx = if (k % 2 == 0) -hw - 4f else hw + 4f
                    val ly = ih - over * ih * (0.2f + 0.18f * k)
                    out += Sketch.Circle(wx(lx, ly), wy(lx, ly), f.w * 0.07f, fill = 0xE8F4F8F0.toInt())
                }
                out += Sketch.Circle(wx(0f, ih + f.w * 0.1f), wy(0f, ih + f.w * 0.1f), f.w * 0.16f * min(1.6f, 0.6f + over), fill = 0xF0F4F8F0.toInt())
            }
        }

        // Stir bar.
        if (b.stirring && b.volume > 1) {
            val s = kotlin.math.cos(bench.time * 18f) * iw * 0.18f
            out += Sketch.Path(poly(listOf(-s to 5f, s to 5f)), stroke = 0xFFF0F0F0.toInt(), width = 5f * u)
        }

        // Glass.
        val glass = listOf(-hw - f.w * 0.06f to f.h + 2, -hw to f.h - 4, -hw to 6f, -hw + 6 to 0f, hw - 6 to 0f, hw to 6f, hw to f.h)
        out += Sketch.Path(poly(glass), closed = false, stroke = if (bench.selected == i) Sketch.fade(accent, 0.95f) else 0xCCDDE8FF.toInt(), width = 3f * u)
        out += Sketch.Path(poly(listOf(-hw to 6f, -hw to f.h - 4, hw to f.h, hw to 6f, hw - 6 to 0f, -hw + 6 to 0f)), closed = true, fill = 0x14FFFFFF)
        for (k in 1..4) {
            val ly = fillHeight(k * 50.0) * ih
            out += Sketch.Path(poly(listOf(hw - f.w * 0.16f to ly, hw - 2 to ly)), stroke = 0x77DDE8FF, width = 1.2f * u)
        }
        // Glint.
        out += Sketch.Path(poly(listOf(-hw * 0.7f to f.h * 0.85f, -hw * 0.7f to f.h * 0.25f)), stroke = 0x30FFFFFF, width = 4f * u)

        // Lid.
        if (b.capped) {
            out += Sketch.Path(poly(listOf(-hw - 6 * u to f.h, hw + 6 * u to f.h, hw + 6 * u to f.h + 10 * u, -hw - 6 * u to f.h + 10 * u)), closed = true, fill = 0xFF7D8CA8.toInt())
            if (b.gas > 1.5) out += Sketch.Text(wx(0f, f.h + 28 * u), wy(0f, f.h + 28 * u), "pressure!", 12f * u, 0xFFFF8A65.toInt())
        }

        // Pour stream.
        if (b.pouring > 0.5) {
            val side = if (phi >= 0) 1f else -1f
            val lx = side * hw
            val sx = wx(lx, f.h); val sy = wy(lx, f.h)
            val other = bench.beakers.getOrNull(b.pourTo)?.takeIf { it !== b }
            val aim = other?.let { o ->
                val g = frame(bench, bench.beakers.indexOf(o), width, height)
                g.cx to g.bottom - fillHeight(o.volume) * g.h * 0.85f
            }
            val ex = aim?.first ?: (sx + side * 6f)
            val ey = aim?.second ?: table
            out += Sketch.Path(floatArrayOf(sx, sy, (sx + ex) / 2 + side * 4f, (sy + ey) / 2, ex, ey), stroke = liquidColor(b).let { Sketch.argb(220, Sketch.red(it), Sketch.green(it), Sketch.blue(it)) }, width = (b.pouring / 25).toFloat().coerceIn(2f, 9f) * u)
        }

        // Vapour.
        b.vapour.forEach { p ->
            val lx = p.x * f.w; val ly = f.h + (p.y - 1f) * f.h
            out += Sketch.Circle(wx(lx, ly), wy(lx, ly), p.r * f.w, fill = Sketch.fade(p.color, p.life))
        }

        // Flames: match, sustained burning, flame test.
        val mouthX = wx(0f, f.h + 4); val mouthY = wy(0f, f.h + 4)
        val burn = b.burning?.let { id -> REACTIONS.firstOrNull { it.id == id }?.flame }
        if (b.ignite > 0) {
            out += Sketch.Path(floatArrayOf(mouthX + f.w * 0.4f, mouthY - f.h * 0.5f, mouthX + f.w * 0.08f, mouthY - f.h * 0.12f), stroke = 0xFFC8A070.toInt(), width = 4f * u)
            flame(out, mouthX + f.w * 0.07f, mouthY - f.h * 0.12f, f.w * 0.16f, 0xFFFFB030.toInt(), bench.time)
        }
        if (burn != null) {
            flame(out, mouthX, wy(0f, max(fill, 8f)), f.w * (if (b.burning == "burn_mg") 0.5f else 0.35f), burn, bench.time)
            if (b.burning == "burn_mg") out += Sketch.Circle(mouthX, wy(0f, fill), f.w * 1.3f, fill = 0x55FFFFFF)
        }
        if (b.flameTest > 0) {
            flame(out, mouthX, mouthY - f.h * 0.05f, f.w * 0.42f * min(1f, b.flameTest), b.flameColor, bench.time)
        }
        if (b.flash > 0) {
            out += Sketch.Circle(wx(0f, f.h * 0.6f), wy(0f, f.h * 0.6f), f.w * (0.7f + b.flash * 0.6f), fill = Sketch.fade(b.flashColor, b.flash * 0.45f))
        }

        // Labels.
        out += Sketch.Text(f.cx, table + 22f * u, "Beaker ${b.name}", 13f * u, if (bench.selected == i) accent else 0xFFB8C4DA.toInt(), bold = bench.selected == i)
        if (b.meter) out += Sketch.Text(f.cx, table + 40f * u, meterText(b), 11.5f * u, 0xFF8FA0BC.toInt())
    }

    private fun flame(out: MutableList<Sketch>, x: Float, y: Float, size: Float, color: Int, time: Float) {
        val flick = 1f + kotlin.math.sin(time * 23f) * 0.1f + kotlin.math.sin(time * 37f) * 0.06f
        val h = size * 1.6f * flick
        out += Sketch.Path(floatArrayOf(x - size * 0.45f, y, x - size * 0.3f, y - h * 0.5f, x, y - h, x + size * 0.3f, y - h * 0.5f, x + size * 0.45f, y), closed = true, fill = Sketch.fade(color, 0.75f))
        out += Sketch.Path(floatArrayOf(x - size * 0.2f, y, x, y - h * 0.55f, x + size * 0.2f, y), closed = true, fill = 0xCCFFF6D8.toInt())
    }

    /** Sutherland–Hodgman against one half-plane: keeps points with ly ≤ line(lx). */
    private fun clipBelow(poly: List<Pair<Float, Float>>, line: (Float) -> Float): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>()
        for (k in poly.indices) {
            val p = poly[k]; val q = poly[(k + 1) % poly.size]
            val pin = p.second <= line(p.first)
            val qin = q.second <= line(q.first)
            if (pin) out += p
            if (pin != qin) {
                // Solve for where the edge crosses the line.
                var lo = 0f; var hi = 1f
                repeat(18) {
                    val m = (lo + hi) / 2
                    val x = p.first + (q.first - p.first) * m
                    val y = p.second + (q.second - p.second) * m
                    if ((y <= line(x)) == pin) lo = m else hi = m
                }
                val m = (lo + hi) / 2
                out += (p.first + (q.first - p.first) * m) to (p.second + (q.second - p.second) * m)
            }
        }
        return out
    }
}
