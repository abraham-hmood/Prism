package com.prism.launcher.aether.look

/**
 * Everything in Aether's wardrobe: families (Clothes, Makeup, Hairstyles, Hair colour), the
 * appearance types inside each (Shirts, Shorts, Eyeshadow, Curly hair, Balayage …), and the named
 * items inside each type.
 *
 * ITEMS ARE GENERATED, DETERMINISTICALLY. Several thousand hand-written entries would be several
 * thousand lines nobody could maintain; instead each type pairs a list of real styles with a list of
 * real colours and finishes, and walks the combinations in a fixed order. The same index always
 * produces the same item with the same name, which is what makes an item id ("shirts:41") safe to
 * save -- a saved look still means the same clothes after an update, as long as tables are only ever
 * appended to.
 */
object AppearanceCatalog {

    data class Family(val id: String, val name: String, val blurb: String, val subtypes: List<Subtype>)

    class Subtype internal constructor(
        val id: String,
        val name: String,
        val familyId: String,
        val slot: Slot,
        val count: Int,
        private val generate: (Int) -> Pair<String, Any>?,
    ) {
        val items: List<Item> by lazy {
            val out = ArrayList<Item>(count)
            val seen = HashSet<String>()
            var i = 0
            // Walk combinations until [count] distinctly named items exist. The cap only stops a table
            // that is too small from looping forever; every table here has room to spare.
            while (out.size < count && i < count * 40) {
                val made = generate(i)
                i++
                if (made == null || !seen.add(made.first)) continue
                val itemSlot = (made.second as? GarmentSpec)?.slot ?: (made.second as? MakeupSpec)?.slot ?: slot
                out += Item("$id:${out.size}", made.first, id, itemSlot, made.second, swatchOf(made.second))
            }
            out
        }
    }

    private fun swatchOf(spec: Any): Rgb = when (spec) {
        is GarmentSpec -> spec.fabric.color
        is HairColorSpec -> spec.base
        is MakeupSpec -> spec.color
        is HairStyleSpec -> Rgb(0.45f, 0.3f, 0.22f)
        else -> Rgb(0.5f, 0.5f, 0.5f)
    }

    // ── Colours ────────────────────────────────────────────────────────────────

    /** Fashion colour names, each a real colour. Order is part of item identity: append only. */
    val COLOURS: List<Pair<String, Rgb>> = listOf(
        "Ivory" to 0xF4EEDF, "Cream" to 0xEFE4CC, "Ecru" to 0xE3D8BC, "Oatmeal" to 0xD8C9AB, "Sand" to 0xCDB78F,
        "Camel" to 0xB88B55, "Cognac" to 0x9A4E21, "Chocolate" to 0x4E2E1E, "Espresso" to 0x3A2620, "Taupe" to 0x8B7D6B,
        "Stone" to 0xA59E92, "Dove Grey" to 0xB7B5B2, "Charcoal" to 0x3B3C3F, "Jet Black" to 0x111113, "Snow White" to 0xF8F8F6,
        "Blush" to 0xE8C2BC, "Ballet Pink" to 0xF1CCD2, "Dusty Rose" to 0xC48B8C, "Rose" to 0xD9667B, "Hot Pink" to 0xE6408A,
        "Fuchsia" to 0xC2186F, "Magenta" to 0xA4136C, "Berry" to 0x7D1B47, "Burgundy" to 0x6A1C2C, "Wine" to 0x5A1A2B,
        "Cherry" to 0xB1122C, "Scarlet" to 0xD21F2B, "Tomato" to 0xE24C35, "Coral" to 0xF07A62, "Peach" to 0xF6B490,
        "Apricot" to 0xF0A060, "Tangerine" to 0xF2802A, "Rust" to 0xA8481F, "Terracotta" to 0xBF5F3E, "Mustard" to 0xD1A12B,
        "Marigold" to 0xF0B323, "Lemon" to 0xF5E15A, "Butter" to 0xF4E3A3, "Chartreuse" to 0xB9C93A, "Lime" to 0x8EC63F,
        "Mint" to 0xA9DDC5, "Sage" to 0x9CAF88, "Olive" to 0x6B6B33, "Khaki" to 0xA6996A, "Moss" to 0x5D6B3A,
        "Emerald" to 0x13804F, "Forest" to 0x234D33, "Hunter" to 0x2D4A3A, "Teal" to 0x157A7C, "Turquoise" to 0x2CB8B5,
        "Aqua" to 0x7FD6DE, "Sky Blue" to 0x9CC9EA, "Powder Blue" to 0xB9D3E8, "Cornflower" to 0x6C8FD8, "Cobalt" to 0x1F4FB0,
        "Royal Blue" to 0x2A3FA8, "Navy" to 0x1C2541, "Midnight" to 0x161C30, "Denim Blue" to 0x4A6487, "Slate" to 0x5E6E80,
        "Periwinkle" to 0x9AA2E0, "Lavender" to 0xC5B3E3, "Lilac" to 0xC8A2C8, "Mauve" to 0xA4798F, "Plum" to 0x5E2A4E,
        "Violet" to 0x6F3FA0, "Amethyst" to 0x8E5BAF, "Eggplant" to 0x3E2440, "Champagne" to 0xEAD8B5, "Gold" to 0xD4AF37,
        "Rose Gold" to 0xC99A86, "Silver" to 0xC0C2C7, "Bronze" to 0x8C6239, "Copper" to 0xB4663A, "Pewter" to 0x8A8D91,
        "Mocha" to 0x7A5A47, "Latte" to 0xB09075, "Pistachio" to 0xB6CF9A, "Seafoam" to 0x8FD3BC, "Ocean" to 0x23607E,
        "Rosewood" to 0x8C4C4F, "Brick" to 0x8E3B2E, "Mulberry" to 0x6C2D4C, "Orchid" to 0xD27FBF, "Bubblegum" to 0xF59CC1,
    ).map { (n, v) -> n to Rgb.hex(v) }

    private fun colour(i: Int): Pair<String, Rgb> = COLOURS[((i % COLOURS.size) + COLOURS.size) % COLOURS.size]

    private val PATTERN_WORDS: List<Pair<String, Pattern>> = listOf(
        "" to Pattern.SOLID, "Striped" to Pattern.STRIPES, "Pinstripe" to Pattern.PINSTRIPE, "Gingham" to Pattern.GINGHAM,
        "Plaid" to Pattern.PLAID, "Polka-Dot" to Pattern.POLKA, "Floral" to Pattern.FLORAL, "Leopard" to Pattern.LEOPARD,
        "Zebra" to Pattern.ZEBRA, "Camo" to Pattern.CAMO, "Ribbed" to Pattern.RIBBED, "Lace" to Pattern.LACE, "Satin" to Pattern.SATIN,
        "Velvet" to Pattern.VELVET, "Sequin" to Pattern.SEQUIN, "Tie-Dye" to Pattern.TIE_DYE, "Houndstooth" to Pattern.HOUNDSTOOTH,
        "Chevron" to Pattern.CHEVRON, "Paisley" to Pattern.PAISLEY, "Argyle" to Pattern.ARGYLE, "Checkered" to Pattern.CHECKERBOARD,
        "Colour-Block" to Pattern.COLORBLOCK, "Ombré" to Pattern.GRADIENT, "Metallic" to Pattern.METALLIC, "Leather" to Pattern.LEATHER,
        "Mesh" to Pattern.MESH, "Eyelet" to Pattern.EYELET, "Smocked" to Pattern.SMOCKED, "Knit" to Pattern.KNIT, "Denim" to Pattern.DENIM,
    )

    private fun sheenFor(p: Pattern) = when (p) {
        Pattern.SATIN -> 0.7f; Pattern.METALLIC -> 0.9f; Pattern.LEATHER -> 0.55f; Pattern.SEQUIN -> 0.8f
        Pattern.VELVET -> 0.3f; else -> 0.12f
    }

    // ── Clothing ───────────────────────────────────────────────────────────────

    /** A named garment shape; [make] turns a fabric into the full spec. */
    private class Style(val noun: String, val make: (Fabric) -> GarmentSpec)

    /**
     * A clothing type: every style crossed with colours and a subset of patterns. The walk steps
     * colour faster than style so neighbouring items differ in shape as well as colour.
     */
    private fun clothing(id: String, name: String, slot: Slot, count: Int, patterns: List<Int>, styles: List<Style>) =
        Subtype(id, name, "clothes", slot, count) { i ->
            val style = styles[i % styles.size]
            val c = colour(i * 7 + i / styles.size * 13)
            val (word, pattern) = PATTERN_WORDS[patterns[(i / (styles.size * 3)) % patterns.size]]
            val accent = colour(i * 7 + 31).second
            val fabric = Fabric(c.second, accent, pattern, if (pattern == Pattern.PINSTRIPE) 40f else 16f, sheenFor(pattern), Weave.of(id, style.noun, pattern))
            val label = listOf(c.first, word, style.noun).filter { it.isNotEmpty() }.joinToString(" ")
            label to style.make(fabric).copy(cut = "$id/${style.noun}")
        }

    private val ALL_PATTERNS = PATTERN_WORDS.indices.toList()
    private val CASUAL = listOf(0, 1, 3, 4, 5, 6, 10, 15, 21, 28)
    private val DRESSY = listOf(0, 6, 11, 12, 13, 14, 22, 23, 26, 5)
    private val SOFT = listOf(0, 11, 12, 5, 6, 26, 13)
    private val BOTTOMS = listOf(0, 1, 4, 7, 9, 10, 13, 24, 29, 16, 3)

    private fun top(hem: Float, neck: Neckline, depth: Float, straps: Straps = Straps.NONE, sleeve: Float = 0f, fit: Float = 0.006f): (Fabric) -> GarmentSpec =
        { f -> GarmentSpec(Slot.TOP, f, hem = hem, neckline = neck, necklineDepth = depth, straps = straps, sleeve = sleeve, fit = fit) }

    private fun dress(skirt: Float, flare: Float, neck: Neckline, depth: Float, straps: Straps = Straps.NONE, sleeve: Float = 0f, waist: Float = 0.36f, slit: Float = 0f, fit: Float = 0.006f): (Fabric) -> GarmentSpec =
        { f -> GarmentSpec(Slot.ONE_PIECE, f, hem = 0f, neckline = neck, necklineDepth = depth, straps = straps, sleeve = sleeve, bottom = Bottom.SKIRT, waist = waist, skirtLength = skirt, skirtFlare = flare, fit = fit, slit = slit) }

    private fun legs(slot: Slot, length: Float, waist: Float = 0.18f, fit: Float = 0.006f, torso: Boolean = false, neck: Neckline = Neckline.SQUARE, depth: Float = 0.15f, straps: Straps = Straps.NONE, sleeve: Float = 0f): (Fabric) -> GarmentSpec =
        { f -> GarmentSpec(slot, f, coversTorso = torso, hem = 0f, neckline = neck, necklineDepth = depth, straps = straps, sleeve = sleeve,
            bottom = if (length < 0.05f) Bottom.BRIEF else if (length < 0.45f) Bottom.SHORTS else Bottom.PANTS, waist = waist, legLength = length, fit = fit) }

    private fun skirt(length: Float, flare: Float, waist: Float = 0.2f, slit: Float = 0f): (Fabric) -> GarmentSpec =
        { f -> GarmentSpec(Slot.BOTTOM, f, coversTorso = false, bottom = Bottom.SKIRT, waist = waist, skirtLength = length, skirtFlare = flare, slit = slit) }

    private val SHIRT_STYLES = listOf(
        Style("Oxford Shirt", top(0.05f, Neckline.COLLARED, 0.1f, sleeve = 0.82f, fit = 0.01f)),
        Style("Poplin Shirt", top(0.06f, Neckline.COLLARED, 0.12f, sleeve = 0.8f, fit = 0.009f)),
        Style("Camp-Collar Shirt", top(0.08f, Neckline.COLLARED, 0.16f, sleeve = 0.22f, fit = 0.012f)),
        Style("Linen Shirt", top(0.0f, Neckline.V, 0.16f, sleeve = 0.6f, fit = 0.014f)),
        Style("Boyfriend Shirt", top(-0.12f, Neckline.COLLARED, 0.14f, sleeve = 0.78f, fit = 0.02f)),
        Style("Tie-Front Shirt", top(0.42f, Neckline.COLLARED, 0.2f, sleeve = 0.25f)),
        Style("Henley", top(0.08f, Neckline.CREW, 0.08f, sleeve = 0.8f)),
        Style("Polo", top(0.08f, Neckline.COLLARED, 0.08f, sleeve = 0.2f)),
        Style("Mandarin-Collar Shirt", top(0.05f, Neckline.CREW, 0.03f, sleeve = 0.8f)),
        Style("Western Shirt", top(0.06f, Neckline.COLLARED, 0.12f, sleeve = 0.82f, fit = 0.01f)),
        Style("Tunic Shirt", top(-0.2f, Neckline.V, 0.18f, sleeve = 0.6f, fit = 0.014f)),
        Style("Rugby Shirt", top(0.04f, Neckline.COLLARED, 0.06f, sleeve = 0.82f, fit = 0.012f)),
    )

    private val TEE_STYLES = listOf(
        Style("Crew Tee", top(0.08f, Neckline.CREW, 0.04f, sleeve = 0.2f)),
        Style("V-Neck Tee", top(0.08f, Neckline.V, 0.16f, sleeve = 0.2f)),
        Style("Boxy Tee", top(0.1f, Neckline.CREW, 0.05f, sleeve = 0.26f, fit = 0.016f)),
        Style("Baby Tee", top(0.3f, Neckline.SCOOP, 0.1f, sleeve = 0.14f, fit = 0.004f)),
        Style("Long-Sleeve Tee", top(0.06f, Neckline.CREW, 0.05f, sleeve = 0.82f)),
        Style("Ringer Tee", top(0.08f, Neckline.CREW, 0.04f, sleeve = 0.18f)),
        Style("Oversized Tee", top(-0.08f, Neckline.CREW, 0.05f, sleeve = 0.32f, fit = 0.022f)),
        Style("Muscle Tee", top(0.08f, Neckline.SCOOP, 0.12f, sleeve = 0.0f)),
    )

    private val TANK_STYLES = listOf(
        Style("Tank", top(0.08f, Neckline.SCOOP, 0.16f, Straps.WIDE)),
        Style("Racerback Tank", top(0.08f, Neckline.CREW, 0.08f, Straps.WIDE)),
        Style("Ribbed Tank", top(0.1f, Neckline.SQUARE, 0.14f, Straps.WIDE, fit = 0.004f)),
        Style("Scoop Tank", top(0.08f, Neckline.SCOOP, 0.22f, Straps.WIDE)),
        Style("High-Neck Tank", top(0.1f, Neckline.CREW, 0.03f, Straps.WIDE)),
    )

    private val CROP_STYLES = listOf(
        Style("Crop Top", top(0.46f, Neckline.SCOOP, 0.14f, Straps.WIDE)),
        Style("Cropped Tee", top(0.42f, Neckline.CREW, 0.05f, sleeve = 0.18f)),
        Style("Bandeau Crop", top(0.55f, Neckline.STRAPLESS, 0.33f)),
        Style("Square-Neck Crop", top(0.45f, Neckline.SQUARE, 0.18f, Straps.WIDE)),
        Style("Long-Sleeve Crop", top(0.44f, Neckline.CREW, 0.04f, sleeve = 0.82f)),
        Style("Wrap Crop", top(0.48f, Neckline.DEEP_V, 0.3f, sleeve = 0.22f)),
    )

    private val BLOUSE_STYLES = listOf(
        Style("Peasant Blouse", top(0.04f, Neckline.SCOOP, 0.15f, sleeve = 0.6f, fit = 0.014f)),
        Style("Ruffle Blouse", top(0.06f, Neckline.V, 0.16f, sleeve = 0.24f, fit = 0.012f)),
        Style("Puff-Sleeve Blouse", top(0.08f, Neckline.SQUARE, 0.16f, sleeve = 0.24f, fit = 0.012f)),
        Style("Bishop-Sleeve Blouse", top(0.05f, Neckline.CREW, 0.05f, sleeve = 0.84f, fit = 0.014f)),
        Style("Wrap Blouse", top(0.12f, Neckline.DEEP_V, 0.28f, sleeve = 0.6f)),
        Style("Pussy-Bow Blouse", top(0.05f, Neckline.CREW, 0.06f, sleeve = 0.8f, fit = 0.012f)),
        Style("Peplum Blouse", top(-0.02f, Neckline.SCOOP, 0.12f, sleeve = 0.2f, fit = 0.012f)),
        Style("Cowl Blouse", top(0.06f, Neckline.COWL, 0.18f, Straps.THIN)),
    )

    private val CAMI_STYLES = listOf(
        Style("Camisole", top(0.08f, Neckline.V, 0.2f, Straps.THIN, fit = 0.005f)),
        Style("Lace-Trim Cami", top(0.08f, Neckline.V, 0.22f, Straps.THIN, fit = 0.005f)),
        Style("Cowl Cami", top(0.1f, Neckline.COWL, 0.2f, Straps.THIN)),
        Style("Slip Cami", top(0.02f, Neckline.SWEETHEART, 0.24f, Straps.THIN)),
    )

    private val SWEATER_STYLES = listOf(
        Style("Crewneck Sweater", top(0.02f, Neckline.CREW, 0.05f, sleeve = 0.84f, fit = 0.018f)),
        Style("Turtleneck", top(0.04f, Neckline.TURTLENECK, 0.0f, sleeve = 0.84f, fit = 0.01f)),
        Style("Cable-Knit Sweater", top(0.0f, Neckline.CREW, 0.05f, sleeve = 0.84f, fit = 0.022f)),
        Style("Off-Shoulder Sweater", top(0.04f, Neckline.OFF_SHOULDER, 0.2f, sleeve = 0.84f, fit = 0.018f)),
        Style("Cropped Sweater", top(0.4f, Neckline.CREW, 0.05f, sleeve = 0.84f, fit = 0.016f)),
        Style("V-Neck Sweater", top(0.02f, Neckline.V, 0.2f, sleeve = 0.84f, fit = 0.016f)),
        Style("Mock-Neck Sweater", top(0.04f, Neckline.TURTLENECK, 0.02f, sleeve = 0.84f, fit = 0.014f)),
    )

    private val HOODIE_STYLES = listOf(
        Style("Hoodie", top(-0.02f, Neckline.CREW, 0.05f, sleeve = 0.86f, fit = 0.024f)),
        Style("Cropped Hoodie", top(0.4f, Neckline.CREW, 0.05f, sleeve = 0.86f, fit = 0.022f)),
        Style("Zip Hoodie", top(-0.02f, Neckline.V, 0.12f, sleeve = 0.86f, fit = 0.024f)),
        Style("Sweatshirt", top(0.0f, Neckline.CREW, 0.05f, sleeve = 0.86f, fit = 0.022f)),
    )

    private val SPECIAL_TOP_STYLES = mapOf(
        "corsets" to listOf(
            Style("Corset Top", top(0.25f, Neckline.SWEETHEART, 0.3f, Straps.THIN, fit = 0.003f)),
            Style("Bustier", top(0.3f, Neckline.STRAPLESS, 0.33f, fit = 0.003f)),
            Style("Lace-Up Corset", top(0.22f, Neckline.SQUARE, 0.28f, Straps.WIDE, fit = 0.003f)),
        ),
        "offshoulder" to listOf(
            Style("Off-Shoulder Top", top(0.1f, Neckline.OFF_SHOULDER, 0.22f, sleeve = 0.24f)),
            Style("Bardot Top", top(0.2f, Neckline.OFF_SHOULDER, 0.24f, sleeve = 0.6f)),
            Style("Ruffled Off-Shoulder Top", top(0.15f, Neckline.OFF_SHOULDER, 0.2f, sleeve = 0.28f, fit = 0.012f)),
        ),
        "halters" to listOf(
            Style("Halter Top", top(0.2f, Neckline.HALTER, 0.2f, Straps.HALTER)),
            Style("Halter Crop", top(0.45f, Neckline.HALTER, 0.22f, Straps.HALTER)),
            Style("Knit Halter", top(0.15f, Neckline.HALTER, 0.18f, Straps.HALTER, fit = 0.004f)),
        ),
        "tubes" to listOf(
            Style("Tube Top", top(0.3f, Neckline.STRAPLESS, 0.33f, fit = 0.003f)),
            Style("Ruched Tube Top", top(0.28f, Neckline.STRAPLESS, 0.33f, fit = 0.005f)),
        ),
        "turtlenecks" to listOf(
            Style("Fitted Turtleneck", top(0.06f, Neckline.TURTLENECK, 0f, sleeve = 0.84f, fit = 0.004f)),
            Style("Sleeveless Turtleneck", top(0.06f, Neckline.TURTLENECK, 0f, fit = 0.004f)),
        ),
        "onesh" to listOf(
            Style("One-Shoulder Top", top(0.15f, Neckline.ONE_SHOULDER, 0.2f, sleeve = 0.0f)),
            Style("Asymmetric Top", top(0.12f, Neckline.ONE_SHOULDER, 0.22f, sleeve = 0.2f)),
        ),
        "wraps" to listOf(
            Style("Wrap Top", top(0.12f, Neckline.DEEP_V, 0.3f, sleeve = 0.6f)),
            Style("Surplice Top", top(0.1f, Neckline.DEEP_V, 0.28f, sleeve = 0.2f)),
        ),
        "tunics" to listOf(
            Style("Tunic", top(-0.25f, Neckline.V, 0.16f, sleeve = 0.6f, fit = 0.016f)),
            Style("Kaftan Top", top(-0.3f, Neckline.V, 0.2f, sleeve = 0.45f, fit = 0.024f)),
        ),
        "bodysuits" to listOf(
            Style("Bodysuit", { f -> GarmentSpec(Slot.ONE_PIECE, f, hem = 0f, neckline = Neckline.SCOOP, necklineDepth = 0.14f, straps = Straps.WIDE, bottom = Bottom.BRIEF, waist = -0.05f, legLength = 0.02f, fit = 0.003f) }),
            Style("Long-Sleeve Bodysuit", { f -> GarmentSpec(Slot.ONE_PIECE, f, hem = 0f, neckline = Neckline.CREW, necklineDepth = 0.04f, sleeve = 0.82f, bottom = Bottom.BRIEF, waist = -0.05f, legLength = 0.02f, fit = 0.003f) }),
            Style("Square-Neck Bodysuit", { f -> GarmentSpec(Slot.ONE_PIECE, f, hem = 0f, neckline = Neckline.SQUARE, necklineDepth = 0.18f, straps = Straps.WIDE, bottom = Bottom.BRIEF, waist = -0.05f, legLength = 0.02f, fit = 0.003f) }),
        ),
    )

    private val SHORTS_STYLES = listOf(
        Style("Denim Cut-Offs", legs(Slot.BOTTOM, 0.1f, 0.2f, 0.007f)),
        Style("Bermuda Shorts", legs(Slot.BOTTOM, 0.4f, 0.2f, 0.012f)),
        Style("Bike Shorts", legs(Slot.BOTTOM, 0.3f, 0.26f, 0.003f)),
        Style("Running Shorts", legs(Slot.BOTTOM, 0.1f, 0.16f, 0.012f)),
        Style("Paperbag Shorts", legs(Slot.BOTTOM, 0.16f, 0.34f, 0.014f)),
        Style("Tailored Shorts", legs(Slot.BOTTOM, 0.2f, 0.24f, 0.01f)),
        Style("Hot Pants", legs(Slot.BOTTOM, 0.05f, 0.18f, 0.004f)),
        Style("Boxer Shorts", legs(Slot.BOTTOM, 0.14f, 0.14f, 0.014f)),
        Style("Cargo Shorts", legs(Slot.BOTTOM, 0.3f, 0.18f, 0.016f)),
        Style("Linen Shorts", legs(Slot.BOTTOM, 0.18f, 0.22f, 0.014f)),
        Style("High-Waisted Shorts", legs(Slot.BOTTOM, 0.12f, 0.36f, 0.008f)),
    )

    private val PANTS_STYLES = listOf(
        Style("Straight-Leg Trousers", legs(Slot.BOTTOM, 0.97f, 0.24f, 0.012f)),
        Style("Wide-Leg Trousers", legs(Slot.BOTTOM, 1.0f, 0.3f, 0.026f)),
        Style("Cigarette Pants", legs(Slot.BOTTOM, 0.86f, 0.22f, 0.005f)),
        Style("Palazzo Pants", legs(Slot.BOTTOM, 1.0f, 0.32f, 0.032f)),
        Style("Cargo Pants", legs(Slot.BOTTOM, 0.96f, 0.18f, 0.018f)),
        Style("Flare Pants", legs(Slot.BOTTOM, 1.0f, 0.24f, 0.008f)),
        Style("Culottes", legs(Slot.BOTTOM, 0.6f, 0.26f, 0.024f)),
        Style("Capri Pants", legs(Slot.BOTTOM, 0.72f, 0.22f, 0.006f)),
        Style("Pleated Trousers", legs(Slot.BOTTOM, 0.97f, 0.3f, 0.016f)),
        Style("Leather Pants", legs(Slot.BOTTOM, 0.97f, 0.24f, 0.004f)),
        Style("Linen Pants", legs(Slot.BOTTOM, 0.98f, 0.26f, 0.02f)),
        Style("Paperbag Pants", legs(Slot.BOTTOM, 0.92f, 0.36f, 0.016f)),
    )

    private val JEANS_STYLES = listOf(
        Style("Skinny Jeans", legs(Slot.BOTTOM, 0.97f, 0.22f, 0.004f)),
        Style("Mom Jeans", legs(Slot.BOTTOM, 0.92f, 0.34f, 0.014f)),
        Style("Bootcut Jeans", legs(Slot.BOTTOM, 1.0f, 0.2f, 0.008f)),
        Style("Boyfriend Jeans", legs(Slot.BOTTOM, 0.92f, 0.18f, 0.018f)),
        Style("Flared Jeans", legs(Slot.BOTTOM, 1.0f, 0.26f, 0.008f)),
        Style("Wide-Leg Jeans", legs(Slot.BOTTOM, 1.0f, 0.3f, 0.024f)),
    )

    private val DRESS_STYLES = listOf(
        Style("Slip Dress", dress(0.62f, 0.15f, Neckline.COWL, 0.2f, Straps.THIN, fit = 0.005f)),
        Style("Wrap Dress", dress(0.55f, 0.3f, Neckline.DEEP_V, 0.3f, sleeve = 0.22f)),
        Style("Shirt Dress", dress(0.45f, 0.2f, Neckline.COLLARED, 0.14f, sleeve = 0.6f, fit = 0.012f)),
        Style("Bodycon Dress", dress(0.32f, 0.02f, Neckline.SQUARE, 0.18f, Straps.WIDE, fit = 0.003f)),
        Style("A-Line Dress", dress(0.45f, 0.45f, Neckline.SCOOP, 0.14f, Straps.WIDE)),
        Style("Skater Dress", dress(0.3f, 0.6f, Neckline.SCOOP, 0.12f, sleeve = 0.2f)),
        Style("Sheath Dress", dress(0.45f, 0.06f, Neckline.BOAT, 0.06f, fit = 0.005f)),
        Style("Tea Dress", dress(0.62f, 0.4f, Neckline.V, 0.16f, sleeve = 0.24f)),
        Style("Smock Dress", dress(0.5f, 0.55f, Neckline.SQUARE, 0.15f, sleeve = 0.3f, waist = 0.6f, fit = 0.016f)),
        Style("Halter Dress", dress(0.6f, 0.3f, Neckline.HALTER, 0.2f, Straps.HALTER)),
        Style("Cocktail Dress", dress(0.36f, 0.25f, Neckline.SWEETHEART, 0.26f, Straps.THIN)),
        Style("Sweater Dress", dress(0.38f, 0.05f, Neckline.TURTLENECK, 0f, sleeve = 0.84f, fit = 0.012f)),
        Style("Empire Dress", dress(0.85f, 0.3f, Neckline.SCOOP, 0.16f, Straps.WIDE, waist = 0.58f)),
        Style("Tiered Dress", dress(0.7f, 0.5f, Neckline.V, 0.16f, Straps.THIN)),
    )

    private val SUNDRESS_STYLES = listOf(
        Style("Shoulder-Strap Sundress", dress(1.0f, 0.3f, Neckline.SWEETHEART, 0.26f, Straps.THIN, slit = 0.5f)),
        Style("Tie-Strap Sundress", dress(0.55f, 0.4f, Neckline.SQUARE, 0.18f, Straps.THIN)),
        Style("Smocked Sundress", dress(0.7f, 0.45f, Neckline.SQUARE, 0.16f, Straps.WIDE, waist = 0.55f)),
        Style("Button-Front Sundress", dress(0.6f, 0.35f, Neckline.SCOOP, 0.16f, Straps.WIDE)),
        Style("Mini Sundress", dress(0.28f, 0.45f, Neckline.SWEETHEART, 0.22f, Straps.THIN)),
    )

    private val GOWN_STYLES = listOf(
        Style("Ball Gown", dress(1.05f, 1.1f, Neckline.STRAPLESS, 0.33f)),
        Style("Mermaid Gown", dress(1.05f, 0.5f, Neckline.SWEETHEART, 0.26f, fit = 0.003f)),
        Style("Column Gown", dress(1.05f, 0.12f, Neckline.BOAT, 0.05f, fit = 0.004f)),
        Style("Slit Gown", dress(1.05f, 0.3f, Neckline.DEEP_V, 0.32f, Straps.THIN, slit = 0.45f)),
        Style("Off-Shoulder Gown", dress(1.05f, 0.6f, Neckline.OFF_SHOULDER, 0.24f, sleeve = 0.3f)),
        Style("Halter Gown", dress(1.05f, 0.35f, Neckline.HALTER, 0.2f, Straps.HALTER)),
    )

    private val MINI_DRESS = listOf(
        Style("Mini Dress", dress(0.22f, 0.25f, Neckline.SCOOP, 0.14f, Straps.WIDE)),
        Style("Babydoll Dress", dress(0.24f, 0.7f, Neckline.SQUARE, 0.16f, Straps.THIN, waist = 0.6f)),
        Style("Mini Shift Dress", dress(0.25f, 0.1f, Neckline.CREW, 0.04f, fit = 0.008f)),
        Style("Puff-Sleeve Mini", dress(0.24f, 0.35f, Neckline.SQUARE, 0.18f, sleeve = 0.24f)),
    )

    private val MAXI_DRESS = listOf(
        Style("Maxi Dress", dress(1.0f, 0.4f, Neckline.V, 0.18f, Straps.THIN)),
        Style("Boho Maxi", dress(1.0f, 0.55f, Neckline.V, 0.2f, sleeve = 0.6f, fit = 0.014f)),
        Style("Tiered Maxi", dress(1.0f, 0.6f, Neckline.SQUARE, 0.16f, Straps.WIDE)),
        Style("Halter Maxi", dress(1.0f, 0.35f, Neckline.HALTER, 0.2f, Straps.HALTER)),
    )

    private val JUMPSUIT = listOf(
        Style("Jumpsuit", legs(Slot.ONE_PIECE, 0.97f, torso = true, neck = Neckline.V, depth = 0.18f, straps = Straps.WIDE, fit = 0.012f)),
        Style("Wide-Leg Jumpsuit", legs(Slot.ONE_PIECE, 1.0f, torso = true, neck = Neckline.HALTER, depth = 0.2f, straps = Straps.HALTER, fit = 0.024f)),
        Style("Boiler Suit", legs(Slot.ONE_PIECE, 0.97f, torso = true, neck = Neckline.COLLARED, depth = 0.14f, sleeve = 0.82f, fit = 0.018f)),
        Style("Catsuit", legs(Slot.ONE_PIECE, 0.98f, torso = true, neck = Neckline.CREW, depth = 0.04f, sleeve = 0.84f, fit = 0.003f)),
    )

    private val ROMPER = listOf(
        Style("Romper", legs(Slot.ONE_PIECE, 0.12f, torso = true, neck = Neckline.SQUARE, depth = 0.16f, straps = Straps.THIN, fit = 0.012f)),
        Style("Playsuit", legs(Slot.ONE_PIECE, 0.1f, torso = true, neck = Neckline.V, depth = 0.2f, sleeve = 0.22f, fit = 0.014f)),
        Style("Unitard Short", legs(Slot.ONE_PIECE, 0.3f, torso = true, neck = Neckline.SCOOP, depth = 0.14f, straps = Straps.WIDE, fit = 0.003f)),
    )

    private val OVERALLS = listOf(
        Style("Overalls", legs(Slot.ONE_PIECE, 0.97f, torso = true, neck = Neckline.SQUARE, depth = 0.38f, straps = Straps.WIDE, fit = 0.016f)),
        Style("Shortalls", legs(Slot.ONE_PIECE, 0.14f, torso = true, neck = Neckline.SQUARE, depth = 0.38f, straps = Straps.WIDE, fit = 0.016f)),
    )

    private val SWIM = listOf(
        Style("One-Piece Swimsuit", legs(Slot.ONE_PIECE, 0.01f, waist = -0.05f, fit = 0.002f, torso = true, neck = Neckline.SCOOP, depth = 0.2f, straps = Straps.WIDE)),
        Style("Plunge Swimsuit", legs(Slot.ONE_PIECE, 0.01f, waist = -0.05f, fit = 0.002f, torso = true, neck = Neckline.DEEP_V, depth = 0.4f, straps = Straps.THIN)),
        Style("Halter Swimsuit", legs(Slot.ONE_PIECE, 0.01f, waist = -0.05f, fit = 0.002f, torso = true, neck = Neckline.HALTER, depth = 0.22f, straps = Straps.HALTER)),
        Style("Square-Neck Swimsuit", legs(Slot.ONE_PIECE, 0.01f, waist = -0.05f, fit = 0.002f, torso = true, neck = Neckline.SQUARE, depth = 0.2f, straps = Straps.WIDE)),
    )

    private fun outer(hem: Float, neck: Neckline, depth: Float, sleeve: Float, fit: Float, skirt: Float = 0f): (Fabric) -> GarmentSpec =
        { f -> GarmentSpec(Slot.OUTER, f, hem = hem, neckline = neck, necklineDepth = depth, sleeve = sleeve, fit = fit,
            bottom = if (skirt > 0f) Bottom.SKIRT else Bottom.NONE, waist = 0.05f, skirtLength = skirt, skirtFlare = 0.12f) }

    private val JACKETS = listOf(
        Style("Denim Jacket", outer(0.04f, Neckline.COLLARED, 0.3f, 0.84f, 0.02f)),
        Style("Leather Jacket", outer(0.06f, Neckline.COLLARED, 0.32f, 0.85f, 0.02f)),
        Style("Bomber Jacket", outer(0.04f, Neckline.CREW, 0.1f, 0.86f, 0.026f)),
        Style("Cropped Jacket", outer(0.4f, Neckline.COLLARED, 0.3f, 0.84f, 0.018f)),
        Style("Puffer Jacket", outer(-0.02f, Neckline.TURTLENECK, 0.0f, 0.86f, 0.04f)),
        Style("Utility Jacket", outer(0.0f, Neckline.COLLARED, 0.3f, 0.84f, 0.022f)),
    )
    private val BLAZERS = listOf(
        Style("Blazer", outer(-0.1f, Neckline.DEEP_V, 0.42f, 0.84f, 0.018f)),
        Style("Oversized Blazer", outer(-0.2f, Neckline.DEEP_V, 0.42f, 0.85f, 0.026f)),
        Style("Cropped Blazer", outer(0.38f, Neckline.DEEP_V, 0.36f, 0.82f, 0.016f)),
    )
    private val CARDIGANS = listOf(
        Style("Cardigan", outer(0.0f, Neckline.DEEP_V, 0.36f, 0.84f, 0.014f)),
        Style("Cropped Cardigan", outer(0.4f, Neckline.V, 0.24f, 0.84f, 0.012f)),
        Style("Long Cardigan", outer(-0.4f, Neckline.DEEP_V, 0.4f, 0.84f, 0.016f, skirt = 0.4f)),
    )
    private val COATS = listOf(
        Style("Trench Coat", outer(-0.1f, Neckline.COLLARED, 0.34f, 0.85f, 0.024f, skirt = 0.55f)),
        Style("Wool Coat", outer(-0.1f, Neckline.COLLARED, 0.3f, 0.86f, 0.028f, skirt = 0.45f)),
        Style("Teddy Coat", outer(-0.1f, Neckline.COLLARED, 0.28f, 0.86f, 0.034f, skirt = 0.3f)),
        Style("Duster Coat", outer(-0.1f, Neckline.DEEP_V, 0.4f, 0.84f, 0.022f, skirt = 0.8f)),
    )
    private val KIMONOS = listOf(
        Style("Kimono", outer(-0.1f, Neckline.DEEP_V, 0.42f, 0.5f, 0.024f, skirt = 0.5f)),
        Style("Short Kimono", outer(-0.05f, Neckline.DEEP_V, 0.42f, 0.45f, 0.022f)),
    )
    private val VESTS = listOf(
        Style("Tailored Vest", outer(0.05f, Neckline.V, 0.3f, 0f, 0.008f)),
        Style("Puffer Vest", outer(0.0f, Neckline.TURTLENECK, 0f, 0f, 0.036f)),
        Style("Knit Vest", outer(0.08f, Neckline.V, 0.24f, 0f, 0.008f)),
    )

    private fun bra(depth: Float, hem: Float, neck: Neckline, straps: Straps): (Fabric) -> GarmentSpec =
        { f -> GarmentSpec(Slot.BRA, f, hem = hem, neckline = neck, necklineDepth = depth, straps = straps, fit = 0.002f) }

    private val BRAS = listOf(
        Style("T-Shirt Bra", bra(0.3f, 0.56f, Neckline.SWEETHEART, Straps.THIN)),
        Style("Balconette Bra", bra(0.32f, 0.56f, Neckline.SQUARE, Straps.THIN)),
        Style("Plunge Bra", bra(0.38f, 0.56f, Neckline.DEEP_V, Straps.THIN)),
        Style("Strapless Bra", bra(0.33f, 0.56f, Neckline.STRAPLESS, Straps.NONE)),
        Style("Demi Bra", bra(0.34f, 0.56f, Neckline.SWEETHEART, Straps.THIN)),
    )
    private val BRALETTES = listOf(
        Style("Lace Bralette", bra(0.28f, 0.55f, Neckline.V, Straps.THIN)),
        Style("Triangle Bralette", bra(0.3f, 0.56f, Neckline.V, Straps.THIN)),
        Style("Longline Bralette", bra(0.26f, 0.46f, Neckline.SCOOP, Straps.THIN)),
    )
    private val SPORTS_BRAS = listOf(
        Style("Sports Bra", bra(0.2f, 0.52f, Neckline.SCOOP, Straps.WIDE)),
        Style("Racerback Sports Bra", bra(0.14f, 0.52f, Neckline.CREW, Straps.WIDE)),
        Style("Longline Sports Bra", bra(0.18f, 0.44f, Neckline.SQUARE, Straps.WIDE)),
    )
    private val BIKINI_TOPS = listOf(
        Style("Triangle Bikini Top", bra(0.34f, 0.58f, Neckline.HALTER, Straps.HALTER)),
        Style("Bandeau Bikini Top", bra(0.33f, 0.56f, Neckline.STRAPLESS, Straps.NONE)),
        Style("Underwire Bikini Top", bra(0.32f, 0.56f, Neckline.SWEETHEART, Straps.THIN)),
        Style("Halter Bikini Top", bra(0.3f, 0.56f, Neckline.HALTER, Straps.HALTER)),
    )

    private fun brief(waist: Float, leg: Float): (Fabric) -> GarmentSpec =
        { f -> GarmentSpec(Slot.UNDERWEAR, f, coversTorso = false, bottom = Bottom.BRIEF, waist = waist, legLength = leg, fit = 0.002f) }

    private val UNDIES = listOf(
        Style("Briefs", brief(0.0f, 0.02f)), Style("Bikini Briefs", brief(-0.06f, 0.015f)),
        Style("High-Waisted Briefs", brief(0.12f, 0.02f)), Style("Cheeky Briefs", brief(-0.05f, 0.01f)),
        Style("Hipsters", brief(-0.03f, 0.03f)), Style("French-Cut Briefs", brief(0.04f, 0.0f)),
    )
    private val BOYSHORTS = listOf(Style("Boyshorts", brief(-0.02f, 0.08f)), Style("Lace Boyshorts", brief(-0.02f, 0.07f)))
    private val BIKINI_BOTTOMS = listOf(
        Style("Bikini Bottoms", brief(-0.07f, 0.01f)), Style("High-Waisted Bikini Bottoms", brief(0.1f, 0.015f)),
        Style("Tie-Side Bikini Bottoms", brief(-0.08f, 0.01f)), Style("Swim Shorts", brief(-0.02f, 0.1f)),
    )

    private val SKIRTS = listOf(
        Style("A-Line Skirt", skirt(0.4f, 0.4f)), Style("Pencil Skirt", skirt(0.42f, 0.02f, 0.26f)),
        Style("Pleated Skirt", skirt(0.45f, 0.5f)), Style("Wrap Skirt", skirt(0.5f, 0.3f, slit = 0.4f)),
        Style("Circle Skirt", skirt(0.4f, 0.9f)), Style("Slip Skirt", skirt(0.65f, 0.12f)),
        Style("Tiered Skirt", skirt(0.6f, 0.55f)), Style("Tulip Skirt", skirt(0.38f, 0.2f, 0.3f)),
    )
    private val MINI_SKIRTS = listOf(
        Style("Mini Skirt", skirt(0.16f, 0.25f)), Style("Tennis Skirt", skirt(0.15f, 0.55f)),
        Style("Denim Mini", skirt(0.16f, 0.15f)), Style("Micro Mini", skirt(0.08f, 0.2f)), Style("Ra-Ra Skirt", skirt(0.18f, 0.7f)),
    )
    private val MIDI_SKIRTS = listOf(
        Style("Midi Skirt", skirt(0.62f, 0.3f)), Style("Satin Midi Skirt", skirt(0.64f, 0.18f)),
        Style("Pleated Midi", skirt(0.65f, 0.45f)), Style("Bias-Cut Midi", skirt(0.66f, 0.2f)),
    )
    private val MAXI_SKIRTS = listOf(
        Style("Maxi Skirt", skirt(1.0f, 0.4f)), Style("Tiered Maxi Skirt", skirt(1.0f, 0.6f)),
        Style("Column Maxi Skirt", skirt(1.0f, 0.12f, slit = 0.5f)),
    )
    private val LEGGINGS = listOf(
        Style("Leggings", legs(Slot.BOTTOM, 0.98f, 0.3f, 0.002f)), Style("Cropped Leggings", legs(Slot.BOTTOM, 0.75f, 0.3f, 0.002f)),
        Style("Flared Leggings", legs(Slot.BOTTOM, 1.0f, 0.32f, 0.004f)),
    )
    private val JOGGERS = listOf(
        Style("Joggers", legs(Slot.BOTTOM, 0.94f, 0.2f, 0.018f)), Style("Sweatpants", legs(Slot.BOTTOM, 0.98f, 0.2f, 0.022f)),
        Style("Track Pants", legs(Slot.BOTTOM, 0.98f, 0.18f, 0.014f)),
    )
    private val SLEEP = listOf(
        Style("Nightgown", dress(0.85f, 0.25f, Neckline.V, 0.2f, Straps.THIN, fit = 0.01f)),
        Style("Chemise", dress(0.25f, 0.2f, Neckline.V, 0.22f, Straps.THIN, fit = 0.006f)),
        Style("Pajama Set", legs(Slot.ONE_PIECE, 0.97f, torso = true, neck = Neckline.COLLARED, depth = 0.16f, sleeve = 0.82f, fit = 0.02f)),
        Style("Short Pajama Set", legs(Slot.ONE_PIECE, 0.12f, torso = true, neck = Neckline.V, depth = 0.18f, straps = Straps.THIN, fit = 0.016f)),
    )

    // ── Hairstyles ─────────────────────────────────────────────────────────────

    private class HairWord(val word: String, val apply: (HairStyleSpec) -> HairStyleSpec)

    private val HAIR_ADJECTIVES = listOf(
        HairWord("Sleek") { it.copy(curl = 0f, wave = 0f, volume = 0.006f, layers = 0.05f) },
        HairWord("Tousled") { it.copy(wave = maxOf(it.wave, 0.35f), volume = 0.02f, layers = 0.5f) },
        HairWord("Feathered") { it.copy(layers = 0.75f, volume = 0.018f) },
        HairWord("Choppy") { it.copy(layers = 0.9f, volume = 0.016f) },
        HairWord("Textured") { it.copy(wave = maxOf(it.wave, 0.2f), layers = 0.55f) },
        HairWord("Glossy") { it.copy(volume = 0.01f) },
        HairWord("Beachy") { it.copy(wave = 0.55f, volume = 0.02f) },
        HairWord("Bouncy") { it.copy(curl = maxOf(it.curl, 0.25f), volume = 0.024f) },
        HairWord("Voluminous") { it.copy(volume = 0.035f) },
        HairWord("Windswept") { it.copy(wave = 0.4f, part = 0.6f, volume = 0.024f) },
        HairWord("Romantic") { it.copy(wave = 0.5f, curl = maxOf(it.curl, 0.15f)) },
        HairWord("Retro") { it.copy(curl = 0.35f, volume = 0.03f, part = 0.7f) },
        HairWord("Parisian") { it.copy(wave = 0.25f, bangs = 3, layers = 0.4f) },
        HairWord("Boho") { it.copy(wave = 0.6f, part = 0f, layers = 0.3f) },
        HairWord("Polished") { it.copy(curl = 0f, wave = 0.05f, volume = 0.008f) },
        HairWord("Undone") { it.copy(wave = 0.3f, layers = 0.6f, volume = 0.022f) },
        HairWord("Blunt") { it.copy(layers = 0f, wave = 0f) },
        HairWord("Wispy") { it.copy(layers = 0.7f, bangs = 4) },
        HairWord("Side-Part") { it.copy(part = 0.75f) },
        HairWord("Middle-Part") { it.copy(part = 0f) },
        HairWord("Curtain-Bang") { it.copy(bangs = 3) },
        HairWord("Fringed") { it.copy(bangs = 1) },
        HairWord("Side-Swept") { it.copy(bangs = 2, part = 0.7f) },
        HairWord("Spiral") { it.copy(curl = 0.85f, volume = 0.03f) },
        HairWord("Corkscrew") { it.copy(curl = 1f, volume = 0.034f) },
        HairWord("Ringlet") { it.copy(curl = 0.7f, volume = 0.026f) },
        HairWord("Mermaid") { it.copy(wave = 0.8f, length = maxOf(it.length, 0.5f)) },
        HairWord("Hollywood") { it.copy(wave = 0.65f, part = 0.8f, volume = 0.024f) },
        HairWord("Shaggy") { it.copy(layers = 1f, bangs = 4, volume = 0.022f) },
        HairWord("Piecey") { it.copy(layers = 0.8f) },
        HairWord("Soft") { it.copy(wave = maxOf(it.wave, 0.15f), volume = 0.014f) },
        HairWord("Airy") { it.copy(volume = 0.03f, layers = 0.5f) },
        HairWord("Defined") { it.copy(curl = maxOf(it.curl, 0.5f)) },
        HairWord("Brushed-Out") { it.copy(wave = 0.3f, volume = 0.04f) },
        HairWord("Micro-Fringe") { it.copy(bangs = 5) },
    )

    private class HairNoun(val noun: String, val base: HairStyleSpec)

    private fun hairType(id: String, name: String, count: Int, nouns: List<HairNoun>, adjectives: List<Int>, force: (HairStyleSpec) -> HairStyleSpec = { it }) =
        Subtype(id, name, "hairstyles", Slot.HAIR_STYLE, count) { i ->
            val noun = nouns[i % nouns.size]
            val adjective = HAIR_ADJECTIVES[adjectives[(i / nouns.size) % adjectives.size]]
            val variant = i / (nouns.size * adjectives.size)
            val spec = force(adjective.apply(noun.base)).let { s -> if (variant > 0) s.copy(length = s.length * (1f + 0.08f * variant), part = -s.part) else s }
            val label = (if (variant > 0) listOf("Long", "Grown-Out", "Mirror", "Deep")[minOf(variant - 1, 3)] + " " else "") + adjective.word + " " + noun.noun
            label to spec
        }

    private val ALL_ADJ = HAIR_ADJECTIVES.indices.toList()
    private val STRAIGHTISH = listOf(0, 2, 3, 5, 14, 15, 16, 17, 18, 19, 20, 21, 22, 28, 29, 30, 31, 34, 4, 9, 12, 6)
    private val CURLY_ADJ = listOf(7, 8, 10, 11, 23, 24, 25, 32, 33, 18, 19, 20, 21, 22, 30, 31, 9)
    private val WAVY_ADJ = listOf(1, 6, 9, 10, 12, 13, 15, 26, 27, 30, 31, 18, 19, 20, 22, 4, 33)

    private val SHORT_NOUNS = listOf(
        HairNoun("Pixie", HairStyleSpec(HairForm.PIXIE, 0.07f)), HairNoun("Crop", HairStyleSpec(HairForm.PIXIE, 0.05f)),
        HairNoun("Bob", HairStyleSpec(HairForm.BOB, 0.16f)), HairNoun("Chin Bob", HairStyleSpec(HairForm.BOB, 0.13f)),
        HairNoun("Bixie", HairStyleSpec(HairForm.BOB, 0.1f)), HairNoun("Undercut Bob", HairStyleSpec(HairForm.BOB, 0.12f)),
        HairNoun("Ear-Length Cut", HairStyleSpec(HairForm.PIXIE, 0.09f)), HairNoun("Short Shag", HairStyleSpec(HairForm.BOB, 0.14f, layers = 0.9f)),
    )
    private val LONG_NOUNS = listOf(
        HairNoun("Long Layers", HairStyleSpec(HairForm.LOOSE, 0.5f, layers = 0.5f)), HairNoun("Waist-Length Hair", HairStyleSpec(HairForm.LOOSE, 0.68f)),
        HairNoun("Long Hair", HairStyleSpec(HairForm.LOOSE, 0.55f)), HairNoun("Lob", HairStyleSpec(HairForm.BOB, 0.26f)),
        HairNoun("Shoulder-Length Cut", HairStyleSpec(HairForm.LOOSE, 0.3f)), HairNoun("V-Cut", HairStyleSpec(HairForm.LOOSE, 0.58f, layers = 0.6f)),
        HairNoun("U-Cut", HairStyleSpec(HairForm.LOOSE, 0.52f, layers = 0.3f)), HairNoun("Butterfly Cut", HairStyleSpec(HairForm.LOOSE, 0.48f, layers = 0.85f, bangs = 3)),
    )
    private val CURLY_NOUNS = listOf(
        HairNoun("Curls", HairStyleSpec(HairForm.LOOSE, 0.35f, curl = 0.65f, volume = 0.03f)), HairNoun("Curly Bob", HairStyleSpec(HairForm.BOB, 0.15f, curl = 0.6f, volume = 0.03f)),
        HairNoun("Long Curls", HairStyleSpec(HairForm.LOOSE, 0.5f, curl = 0.6f, volume = 0.03f)), HairNoun("Coils", HairStyleSpec(HairForm.AFRO, 0.18f, curl = 1f, volume = 0.05f)),
        HairNoun("Afro", HairStyleSpec(HairForm.AFRO, 0.14f, curl = 1f, volume = 0.07f)), HairNoun("Curly Shag", HairStyleSpec(HairForm.LOOSE, 0.3f, curl = 0.55f, layers = 0.9f)),
        HairNoun("Curly Pixie", HairStyleSpec(HairForm.PIXIE, 0.08f, curl = 0.7f, volume = 0.03f)),
    )
    private val WAVY_NOUNS = listOf(
        HairNoun("Waves", HairStyleSpec(HairForm.LOOSE, 0.45f, wave = 0.5f)), HairNoun("Wavy Lob", HairStyleSpec(HairForm.BOB, 0.25f, wave = 0.5f)),
        HairNoun("Wavy Bob", HairStyleSpec(HairForm.BOB, 0.16f, wave = 0.5f)), HairNoun("Long Waves", HairStyleSpec(HairForm.LOOSE, 0.6f, wave = 0.55f)),
        HairNoun("Finger Waves", HairStyleSpec(HairForm.BOB, 0.14f, wave = 0.85f)), HairNoun("Wavy Shag", HairStyleSpec(HairForm.LOOSE, 0.32f, wave = 0.45f, layers = 0.9f)),
        HairNoun("Body Waves", HairStyleSpec(HairForm.LOOSE, 0.5f, wave = 0.35f, volume = 0.024f)),
    )
    private val UP_NOUNS = mapOf(
        "ponytails" to listOf(HairNoun("High Ponytail", HairStyleSpec(HairForm.PONYTAIL_HIGH, 0.4f)), HairNoun("Low Ponytail", HairStyleSpec(HairForm.PONYTAIL_LOW, 0.42f)), HairNoun("Bubble Ponytail", HairStyleSpec(HairForm.PONYTAIL_HIGH, 0.45f, volume = 0.03f))),
        "buns" to listOf(HairNoun("Top Knot", HairStyleSpec(HairForm.BUN_TOP, 0.3f)), HairNoun("Low Bun", HairStyleSpec(HairForm.BUN_LOW, 0.3f)), HairNoun("Space Buns", HairStyleSpec(HairForm.SPACE_BUNS, 0.3f)), HairNoun("Messy Bun", HairStyleSpec(HairForm.BUN_TOP, 0.3f, layers = 0.8f))),
        "braids" to listOf(HairNoun("Braid", HairStyleSpec(HairForm.BRAID, 0.5f)), HairNoun("Twin Braids", HairStyleSpec(HairForm.TWIN_BRAIDS, 0.45f)), HairNoun("Fishtail Braid", HairStyleSpec(HairForm.BRAID, 0.48f, layers = 0.6f)), HairNoun("Dutch Braids", HairStyleSpec(HairForm.TWIN_BRAIDS, 0.4f, volume = 0.02f))),
        "updos" to listOf(HairNoun("Chignon", HairStyleSpec(HairForm.CHIGNON, 0.3f)), HairNoun("French Twist", HairStyleSpec(HairForm.CHIGNON, 0.3f, wave = 0.1f)), HairNoun("Half-Up", HairStyleSpec(HairForm.HALF_UP, 0.45f)), HairNoun("Half-Up Bun", HairStyleSpec(HairForm.HALF_UP, 0.4f, volume = 0.024f))),
        "bangs" to listOf(HairNoun("Hair with Bangs", HairStyleSpec(HairForm.LOOSE, 0.4f, bangs = 1)), HairNoun("Bob with Bangs", HairStyleSpec(HairForm.BOB, 0.15f, bangs = 1)), HairNoun("Lob with Curtain Bangs", HairStyleSpec(HairForm.BOB, 0.25f, bangs = 3)), HairNoun("Long Hair with Wispy Bangs", HairStyleSpec(HairForm.LOOSE, 0.55f, bangs = 4))),
    )

    // ── Hair colour ────────────────────────────────────────────────────────────

    private fun hairColours(id: String, name: String, entries: List<Pair<String, HairColorSpec>>) =
        Subtype(id, name, "haircolors", Slot.HAIR_COLOR, entries.size) { i -> entries.getOrNull(i) }

    /**
     * Each natural shade, then the same shade glossed (a high-shine finish) and sun-kissed (fine lighter strands
     * through it). Appended after the plain shades, so the ids of looks already saved keep pointing where they did.
     */
    private fun withFinishes(shades: List<Pair<String, HairColorSpec>>): List<Pair<String, HairColorSpec>> =
        shades + shades.map { (n, c) -> "Glossy $n" to c.copy(shine = 0.85f) } +
            shades.map { (n, c) ->
                val b = c.base
                "Sun-Kissed $n" to c.copy(highlight = Rgb(b.r + (1f - b.r) * 0.3f, b.g + (1f - b.g) * 0.28f, b.b + (1f - b.b) * 0.22f), highlightAmount = 0.3f)
            }

    private fun hc(base: Int, highlight: Int = base, amount: Float = 0f, ends: Int = base, start: Float = 1f, shine: Float = 0.5f) =
        HairColorSpec(Rgb.hex(base), Rgb.hex(highlight), amount, Rgb.hex(ends), start, shine)

    private fun shades(names: List<String>, from: Int, to: Int): List<Pair<String, HairColorSpec>> =
        names.mapIndexed { i, n ->
            val t = if (names.size == 1) 0f else i / (names.size - 1f)
            val a = Rgb.hex(from); val b = Rgb.hex(to)
            n to HairColorSpec(Rgb(a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t, a.b + (b.b - a.b) * t))
        }

    private val BLONDES = shades(listOf("Platinum Ice", "Icy Blonde", "Pearl Blonde", "Vanilla Blonde", "Champagne Blonde", "Butter Blonde",
        "Beige Blonde", "Sandy Blonde", "Golden Blonde", "Honey Blonde", "Sunlit Blonde", "Wheat Blonde", "Caramel Blonde", "Dirty Blonde",
        "Dark Blonde", "Bronde"), 0xEEE6D3, 0x8F6E45) +
        shades(listOf("Ash Blonde", "Cool Beige Blonde", "Silver Blonde", "Smoky Blonde", "Mushroom Blonde", "Nordic Blonde"), 0xD9D2C0, 0x9C9078) +
        shades(listOf("Strawberry Blonde", "Peach Blonde", "Rose Blonde", "Apricot Blonde"), 0xE3B08A, 0xC98E6C)
    private val BRUNETTES = shades(listOf("Light Brown", "Hazelnut", "Caramel Brown", "Toffee", "Chestnut", "Walnut", "Milk Chocolate",
        "Mocha", "Cocoa", "Medium Brown", "Mahogany Brown", "Dark Chocolate", "Espresso", "Coffee Bean", "Dark Brown", "Brown-Black"), 0x9A7350, 0x2B1D16) +
        shades(listOf("Ash Brown", "Mushroom Brown", "Cool Brown", "Smoky Brown", "Taupe Brown"), 0x8A7A68, 0x4A3E36) +
        shades(listOf("Golden Brown", "Honey Brown", "Amber Brown", "Bronze Brown", "Cinnamon"), 0xA87A45, 0x7A4A2A)
    private val BLACKS = shades(listOf("Jet Black", "Raven", "Ink Black", "Soft Black", "Off-Black", "Liquorice", "Onyx", "Obsidian"), 0x0D0B0B, 0x2A2420) +
        listOf("Blue-Black" to hc(0x14161F, 0x2B3A6B, 0.25f), "Violet-Black" to hc(0x1A1219, 0x4A2A50, 0.25f), "Green-Black" to hc(0x121611, 0x29402E, 0.2f),
            "Plum Black" to hc(0x1E1018, 0x52263E, 0.25f), "Brown Black" to hc(0x1E1612, 0x4A3326, 0.2f), "Midnight Black" to hc(0x101320, 0x1F2A50, 0.15f))
    private val REDS = shades(listOf("Strawberry", "Light Copper", "Copper", "Bright Copper", "Ginger", "Penny", "Fire Red", "Tomato Red", "Cherry Red",
        "Scarlet", "Crimson", "Ruby Red", "Garnet", "Brick Red", "Rust"), 0xD08A5C, 0x7A2418) +
        shades(listOf("Cherry Cola", "Black Cherry", "Merlot", "Burgundy", "Oxblood", "Bordeaux", "Wine Red", "Plum Red"), 0x6A1F27, 0x3E1420)
    private val AUBURNS = shades(listOf("Light Auburn", "Golden Auburn", "Copper Auburn", "Auburn", "Medium Auburn", "Mahogany", "Red Auburn",
        "Dark Auburn", "Chestnut Auburn", "Cinnamon Auburn", "Brown Auburn", "Deep Auburn"), 0xA65A35, 0x4E2219)
    private val GREYS = shades(listOf("Snow White", "Pure White", "Silver", "Platinum Silver", "Pearl Grey", "Steel Grey", "Pewter", "Graphite",
        "Charcoal Grey", "Salt and Pepper", "Smoke", "Gunmetal", "Granny Silver", "Ice Grey"), 0xF0F0EE, 0x3C3C3E)
    private val PASTELS = listOf("Cotton Candy Pink", "Baby Pink", "Peach Pastel", "Lavender", "Lilac", "Periwinkle", "Baby Blue", "Mint", "Seafoam",
        "Butter Yellow", "Peachy Pink", "Rose Quartz", "Opal", "Unicorn Pastel", "Mermaid Pastel", "Pastel Teal", "Pastel Purple", "Sherbet")
        .zip(listOf(0xF4B8C8, 0xF7CFD8, 0xF6C6A8, 0xC9B3E6, 0xD3B6DA, 0xB1B8EE, 0xB5D4F0, 0xB8E6CF, 0xA6DCCA, 0xF3E4A6, 0xF4BFB0, 0xE9C2C7, 0xDAD0E6, 0xE7C3E8, 0xA7D8D8, 0x9BD6CF, 0xC4A8E0, 0xF6C2A0))
        .mapIndexed { i, (n, v) -> n to when (n) { "Unicorn Pastel" -> hc(v, 0xA9C6F0, 0.4f, 0xF4B8C8, 0.5f); "Mermaid Pastel" -> hc(v, 0xC9B3E6, 0.4f); "Opal" -> hc(v, 0xBFE3E0, 0.4f); "Sherbet" -> hc(v, 0xF4B8C8, 0.3f, 0xF3E4A6, 0.55f); else -> hc(v, shine = 0.55f + i * 0f) } }
    private val VIVIDS = listOf("Electric Blue", "Cobalt Blue", "Sapphire", "Neon Pink", "Hot Pink", "Magenta", "Fuchsia", "Violet", "Ultra Violet",
        "Purple Haze", "Emerald Green", "Neon Green", "Toxic Green", "Teal", "Turquoise", "Aqua", "Sunset Orange", "Neon Orange", "Lemon Yellow",
        "Blood Red", "Neon Red", "Galaxy", "Oil Slick", "Rainbow", "Split Dye Blue-Pink")
        .zip(listOf(0x1F6FFF, 0x1A3FB8, 0x1B2F86, 0xFF2E93, 0xE0306E, 0xB0126E, 0xC21C8C, 0x6A2BB8, 0x4B1C99, 0x7A4BB0, 0x0F8A50, 0x4DE85B, 0x7BD62A,
            0x0E8C8A, 0x1FB8C2, 0x2CD3D9, 0xF2622A, 0xFF7A1A, 0xF2E01F, 0x9A0E14, 0xF0203A, 0x2B1F66, 0x22324A, 0xD8424A, 0x2050D0))
        .map { (n, v) -> n to when (n) { "Galaxy" -> hc(v, 0x7A3FD0, 0.45f, 0x1F6FFF, 0.6f, 0.7f); "Oil Slick" -> hc(v, 0x1E8C6A, 0.45f, 0x6A2BB8, 0.5f, 0.75f); "Rainbow" -> hc(v, 0xF2E01F, 0.5f, 0x1F6FFF, 0.45f); "Split Dye Blue-Pink" -> hc(v, 0xFF2E93, 0.5f); else -> hc(v, shine = 0.6f) } }
    private val OMBRES = listOf(
        "Brown to Blonde Ombré" to hc(0x4A3326, ends = 0xD8BE8C, start = 0.45f), "Black to Copper Ombré" to hc(0x161211, ends = 0xB4663A, start = 0.5f),
        "Black to Red Ombré" to hc(0x161211, ends = 0xB01A28, start = 0.5f), "Brown to Caramel Ombré" to hc(0x3A2A20, ends = 0xA87A45, start = 0.45f),
        "Blonde to Pink Ombré" to hc(0xE6D4B0, ends = 0xF4A0BE, start = 0.55f), "Black to Blue Ombré" to hc(0x14161F, ends = 0x2A5FD0, start = 0.5f),
        "Black to Purple Ombré" to hc(0x161211, ends = 0x7A3FB8, start = 0.5f), "Brown to Silver Ombré" to hc(0x3A2A20, ends = 0xCFCFD2, start = 0.5f),
        "Copper to Blonde Ombré" to hc(0xB4663A, ends = 0xEAD3A0, start = 0.5f), "Auburn to Strawberry Ombré" to hc(0x7A2E1E, ends = 0xD9906A, start = 0.45f),
        "Reverse Ombré" to hc(0xE0C99A, ends = 0x3A2A20, start = 0.5f), "Teal to Mint Ombré" to hc(0x0E6C6A, ends = 0xB8E6CF, start = 0.45f),
        "Sunset Ombré" to hc(0xD0402A, ends = 0xF2C02A, start = 0.45f), "Smoky Lilac Ombré" to hc(0x4A4048, ends = 0xD3B6DA, start = 0.5f),
        "Chocolate Cherry Ombré" to hc(0x2B1D16, ends = 0x7A1A2A, start = 0.5f), "Ash to Ice Ombré" to hc(0x6E6558, ends = 0xEEE6D3, start = 0.45f),
    )
    private val BALAYAGES = listOf(
        "Caramel Balayage" to hc(0x3A2A20, 0xB4824C, 0.4f, 0xB4824C, 0.6f), "Honey Balayage" to hc(0x4A3326, 0xD0A060, 0.4f, 0xD0A060, 0.6f),
        "Ash Balayage" to hc(0x3E342C, 0xC8C0AE, 0.4f, 0xC8C0AE, 0.6f), "Bronde Balayage" to hc(0x5A4232, 0xC4A070, 0.45f, 0xC4A070, 0.55f),
        "Copper Balayage" to hc(0x4A2A1E, 0xC07040, 0.4f, 0xC07040, 0.6f), "Rose Gold Balayage" to hc(0x4A3028, 0xD8A090, 0.4f, 0xD8A090, 0.6f),
        "Mocha Balayage" to hc(0x2E2018, 0x8A6448, 0.4f, 0x8A6448, 0.6f), "Platinum Balayage" to hc(0x6A5A48, 0xEEE8DA, 0.45f, 0xEEE8DA, 0.55f),
        "Mahogany Balayage" to hc(0x2A1814, 0x7A3424, 0.4f, 0x7A3424, 0.6f), "Butterscotch Balayage" to hc(0x4A3020, 0xD89850, 0.4f, 0xD89850, 0.6f),
        "Mushroom Balayage" to hc(0x3A3028, 0x9C8C78, 0.4f, 0x9C8C78, 0.6f), "Sun-Kissed Balayage" to hc(0x5A4030, 0xE0C080, 0.45f, 0xE0C080, 0.6f),
        "Cinnamon Balayage" to hc(0x3A2018, 0xA05A30, 0.4f, 0xA05A30, 0.6f), "Pearl Balayage" to hc(0x5A4C40, 0xE8E0D6, 0.45f, 0xE8E0D6, 0.55f),
    )
    private val HIGHLIGHTS = listOf(
        "Golden Highlights" to hc(0x4A3326, 0xD8B070, 0.35f), "Babylights" to hc(0x6A5038, 0xE0C890, 0.3f), "Chunky Highlights" to hc(0x3A2A20, 0xE6D4A8, 0.5f),
        "Face-Framing Highlights" to hc(0x4A3326, 0xE6D4A8, 0.25f), "Lowlights" to hc(0xC8A870, 0x6A4A30, 0.35f), "Red Highlights" to hc(0x2E2018, 0xA02A20, 0.35f),
        "Caramel Highlights" to hc(0x3A2A20, 0xB4824C, 0.35f), "Platinum Highlights" to hc(0x7A6048, 0xF0EADC, 0.4f), "Copper Highlights" to hc(0x3A2A20, 0xC07040, 0.35f),
        "Peekaboo Pink" to hc(0x2E2018, 0xF060A0, 0.25f), "Peekaboo Blue" to hc(0x1E1612, 0x2A6AE0, 0.25f), "Peekaboo Purple" to hc(0x1E1612, 0x8A4AD0, 0.25f),
        "Money Piece" to hc(0x4A3326, 0xF0E2C0, 0.2f), "Herringbone Highlights" to hc(0x7A7068, 0xD8D4CE, 0.4f),
    )
    private val ROSE_GOLDS = listOf("Rose Gold" to hc(0xD49A8A, shine = 0.7f), "Dusty Rose Gold" to hc(0xC08E86), "Peach Rose Gold" to hc(0xE0A890),
        "Champagne Rose" to hc(0xE6C2B0), "Copper Rose" to hc(0xC07A62), "Mauve Rose" to hc(0xB08088), "Blush Gold" to hc(0xE8B8A8), "Bronze Rose" to hc(0xA8705A))

    // ── Makeup ─────────────────────────────────────────────────────────────────

    /** Makeup shade names with colours, reused across products. */
    private val LIP_SHADES: List<Pair<String, Int>> = listOf(
        "Classic Red" to 0xB3121E, "Cherry" to 0x9E0F22, "Ruby" to 0x8E0E24, "Scarlet" to 0xC8202A, "Brick" to 0x8A3424, "Rust" to 0x9A4428,
        "Terracotta" to 0xA4523A, "Coral" to 0xE0604E, "Peach" to 0xE48A70, "Nude Peach" to 0xC88A74, "Nude" to 0xB98576, "Caramel Nude" to 0xA8725C,
        "Toffee" to 0x8E5A44, "Mocha" to 0x704436, "Chocolate" to 0x4E2A22, "Rosewood" to 0x93525A, "Dusty Rose" to 0xB06A72, "Mauve" to 0x9C5C70,
        "Pink Nude" to 0xC88A8A, "Ballet Pink" to 0xE0A0A8, "Bubblegum" to 0xF070A0, "Hot Pink" to 0xE02C78, "Fuchsia" to 0xC0186C, "Magenta" to 0xA0145E,
        "Berry" to 0x7A1E40, "Raspberry" to 0x9C1C4A, "Plum" to 0x5E1E3E, "Wine" to 0x5A1626, "Burgundy" to 0x5E1424, "Oxblood" to 0x4A1218,
        "Vampy Black-Cherry" to 0x3A0E18, "Grape" to 0x5A2A6A, "Lavender" to 0xA88CC8, "Orange Red" to 0xD8341E, "Tangerine" to 0xF06A2A,
        "Spiced Rum" to 0x7E3A2C, "Cinnamon" to 0x8E4A34, "Blush Pink" to 0xD8909A, "Rose Petal" to 0xC86478, "Watermelon" to 0xF05068,
    )

    private val SKIN_SHADES: List<Pair<String, Int>> = listOf(
        "Porcelain" to 0xF4DFD2, "Alabaster" to 0xF0D8C8, "Ivory" to 0xEDD4BE, "Fair" to 0xE8CDB6, "Light" to 0xE2C2A6, "Light Beige" to 0xDCBA9C,
        "Natural" to 0xD4AE8E, "Buff" to 0xCFA788, "Sand" to 0xC8A07E, "Warm Beige" to 0xC29874, "Medium" to 0xB98C68, "Golden" to 0xB48660,
        "Honey" to 0xAA7A54, "Tan" to 0xA0704C, "Caramel" to 0x956646, "Amber" to 0x8C5E40, "Chestnut" to 0x80543A, "Toffee" to 0x764C34,
        "Mocha" to 0x6A432E, "Cocoa" to 0x5E3A28, "Espresso" to 0x523224, "Deep" to 0x4A2C20, "Rich" to 0x42261C, "Ebony" to 0x382018,
        "Sable" to 0x301C16, "Truffle" to 0x5A3A2C, "Bisque" to 0xE6C8AE, "Shell" to 0xEED6C4,
    )

    private val EYE_COLOURS: List<Pair<String, Int>> = listOf(
        "Champagne" to 0xE8D2B0, "Rose Gold" to 0xC99484, "Bronze" to 0x8C5A30, "Copper" to 0xB06038, "Taupe" to 0x8A7868, "Chocolate" to 0x4E3020,
        "Espresso" to 0x3A2418, "Charcoal" to 0x303034, "Onyx" to 0x141416, "Plum" to 0x5E2A4E, "Violet" to 0x6A3A9A, "Lilac" to 0xB89ACB,
        "Navy" to 0x1E2A50, "Cobalt" to 0x2048B0, "Teal" to 0x147070, "Emerald" to 0x13784C, "Olive" to 0x6A6A30, "Khaki" to 0x9A8E60,
        "Gold" to 0xC8A040, "Peach" to 0xE8A07C, "Coral" to 0xE87860, "Burgundy" to 0x6A1C2C, "Berry" to 0x8A2448, "Pink" to 0xE48AA8,
        "Silver" to 0xC0C2C8, "Ivory" to 0xEEE6D6, "Cinnamon" to 0xA05A34, "Rust" to 0x9A4424, "Sky" to 0x8CC0E8, "Forest" to 0x2A5236,
        "Mauve" to 0x9A7088, "Sand" to 0xC8A880, "Terracotta" to 0xB0583A, "Smoke" to 0x5A5A60, "Midnight" to 0x18183A, "Amethyst" to 0x8A58AA,
    )

    private val BLUSH_COLOURS: List<Pair<String, Int>> = listOf(
        "Petal Pink" to 0xE8A0A8, "Rosy" to 0xD87882, "Peach" to 0xF0A080, "Apricot" to 0xE89068, "Coral" to 0xE87060, "Berry" to 0xA03A58,
        "Plum" to 0x8A3A58, "Mauve" to 0xB07888, "Brick" to 0xA04A3A, "Terracotta" to 0xB85A40, "Cherry" to 0xC03040, "Baby Pink" to 0xF2B4BE,
        "Dusty Rose" to 0xC08088, "Nude Pink" to 0xD49890, "Tawny" to 0xB07050, "Fuchsia" to 0xD03A80, "Raspberry" to 0xB02A58, "Watermelon" to 0xF06070,
        "Sunset" to 0xE87050, "Spice" to 0xA05038, "Wine" to 0x7A2A3A, "Cinnamon" to 0x9A5A40,
    )

    private val BRONZER_SHADES: List<Pair<String, Int>> = listOf(
        "Sunlit" to 0xC89060, "Golden Bronze" to 0xB07840, "Warm Tan" to 0xA87050, "Caramel" to 0x9A6440, "Honey Bronze" to 0xB88050,
        "Terracotta" to 0xA05A3A, "Cocoa" to 0x6A4430, "Deep Bronze" to 0x5A3A26, "Soft Tan" to 0xC09474, "Sandstone" to 0xB48C6C,
        "Amber" to 0x9A6030, "Cinnamon" to 0x8A5034, "Toffee" to 0x8A5C40, "Mocha" to 0x6E4A36, "Chestnut" to 0x744632, "Espresso" to 0x4A2E22,
        "Cool Taupe" to 0x8A7468, "Mushroom" to 0x9A8474, "Sun-Kissed" to 0xD09A6A, "Riviera" to 0xB4784A, "Mojave" to 0xA8683E, "Sahara" to 0xC48858,
    )

    private val BROW_SHADES: List<Pair<String, Int>> = listOf(
        "Blonde" to 0xB09468, "Taupe" to 0x8A7462, "Soft Brown" to 0x7A5A44, "Medium Brown" to 0x5E422E, "Auburn" to 0x7A3A24, "Dark Brown" to 0x3E2A1E,
        "Ebony" to 0x1E1612, "Granite" to 0x3A3836, "Ash Brown" to 0x5E5248, "Chocolate" to 0x4A2E20, "Espresso" to 0x2E1E16, "Copper" to 0x8E4A2A,
        "Strawberry" to 0x9E6448, "Caramel" to 0x8E643E, "Ash Blonde" to 0x9A8C74, "Soft Black" to 0x24201E, "Chestnut" to 0x5E3424, "Mocha" to 0x584234,
        "Ginger" to 0xA05830, "Cool Grey" to 0x5A5A5E, "Smoky Brown" to 0x4A3E36, "Golden Brown" to 0x7E5A34,
    )

    private val MAKEUP_WORDS = mapOf(
        Finish.MATTE to "Matte", Finish.SATIN to "Satin", Finish.CREAM to "Cream", Finish.DEWY to "Dewy", Finish.GLOSS to "Gloss",
        Finish.SHEER to "Sheer", Finish.SHIMMER to "Shimmer", Finish.METALLIC to "Metallic", Finish.GLITTER to "Glitter", Finish.FOIL to "Foil",
        Finish.VELVET to "Velvet",
    )

    /**
     * A makeup type: colours crossed with finishes and named styles. [styles] are the placements
     * the shader knows for this product (see the style constants in the renderer).
     */
    private fun makeup(
        id: String, name: String, slot: Slot, count: Int, colours: List<Pair<String, Int>>,
        finishes: List<Finish>, styles: List<String>, noun: String,
        intensity: (Int) -> Float = { 0.55f + (it % 4) * 0.12f }, size: (Int) -> Float = { 0.85f + (it % 3) * 0.15f },
        second: (Int) -> Int = { -1 },
    ) = Subtype(id, name, "makeup", slot, count) { i ->
        val c = colours[i % colours.size]
        val finish = finishes[(i / colours.size + i) % finishes.size]
        val styleIndex = (i / (colours.size)) % styles.size
        val style = styles[styleIndex]
        val c2 = second(i).let { if (it < 0) c.second else colours[it % colours.size].second }
        val label = listOf(c.first, MAKEUP_WORDS[finish].takeIf { finishes.size > 1 }, style.takeIf { it.isNotEmpty() }, noun)
            .filterNotNull().filter { it.isNotEmpty() }.joinToString(" ")
        label to MakeupSpec(slot, Rgb.hex(c.second), Rgb.hex(c2), finish, styleIndex, intensity(i), size(i))
    }

    // Placement names, by product. The index is what the shader reads.
    val EYESHADOW_STYLES = listOf("Lid Wash", "Smoky", "Cut-Crease", "Halo", "Outer-V", "Ombré", "Graphic", "Smudged", "Inner-Corner Pop", "Wing")
    val LINER_STYLES = listOf("Classic", "Winged", "Cat-Eye", "Tightline", "Smudged", "Double-Wing", "Graphic", "Puppy", "Floating", "Reverse-Wing")
    val LASH_STYLES = listOf("Natural", "Wispy", "Doll", "Cat-Eye", "Dramatic", "Spiky", "Fluttery", "Volume", "Demi", "Top-and-Bottom")
    val BLUSH_STYLES = listOf("Apple", "Lifted", "Draped", "Sunburnt", "Cheekbone", "Heart")
    val BRONZER_STYLES = listOf("Sun-Kissed", "Sculpted", "3-Shape", "All-Over", "Cheekbone")
    val HIGHLIGHT_STYLES = listOf("Cheekbone", "Full Glow", "Nose and Cupid's Bow", "Brow Bone")
    val BROW_STYLES = listOf("Natural", "Defined", "Arched", "Straight", "Feathered", "Bold", "Soft", "Sharp-Tail")
    val CONTOUR_STYLES = listOf("Cheek", "Jaw and Cheek", "Nose", "Full")
    val FOUNDATION_UNDERTONES = listOf("Cool", "Neutral", "Warm", "Olive")

    private fun foundation(id: String, name: String, slot: Slot, count: Int, noun: String, lighten: Float) =
        Subtype(id, name, "makeup", slot, count) { i ->
            val (shade, hex) = SKIN_SHADES[i % SKIN_SHADES.size]
            val undertoneIndex = (i / SKIN_SHADES.size) % FOUNDATION_UNDERTONES.size
            val undertone = FOUNDATION_UNDERTONES[undertoneIndex]
            val base = Rgb.hex(hex)
            // Undertone shifts: cool towards pink, warm towards gold, olive towards green-grey.
            val tinted = when (undertoneIndex) {
                0 -> Rgb(base.r * 1.0f, base.g * 0.97f, base.b * 1.03f)
                2 -> Rgb(base.r * 1.02f, base.g * 1.0f, base.b * 0.93f)
                3 -> Rgb(base.r * 0.97f, base.g * 1.0f, base.b * 0.92f)
                else -> base
            }.let { Rgb(minOf(1f, it.r + lighten), minOf(1f, it.g + lighten), minOf(1f, it.b + lighten)) }
            val finish = listOf(Finish.MATTE, Finish.SATIN, Finish.DEWY)[(i / (SKIN_SHADES.size * FOUNDATION_UNDERTONES.size) + i) % 3]
            "$shade $undertone ${MAKEUP_WORDS[finish]} $noun" to MakeupSpec(slot, tinted, tinted, finish, undertoneIndex, 0.55f + (i % 3) * 0.15f, 1f)
        }

    // ── The families ───────────────────────────────────────────────────────────

    val families: List<Family> by lazy {
        val blush = Fabric(Rgb.hex(0xE6C9C4), Rgb.hex(0xD9B4AE), Pattern.SATIN, 16f, 0.35f, Weave.SATIN)
        val nude = Fabric(Rgb.hex(0xE2C2B4), pattern = Pattern.SOLID, sheen = 0.2f, weave = Weave.JERSEY)
        val performance = Fabric(Rgb.hex(0x151518), Rgb.hex(0x26262B), Pattern.SOLID, 16f, 0.32f, Weave.JERSEY)
        val originalsList = listOf(
            "Aether's Blush Shoulder-Strap Sundress" to dress(1.0f, 0.3f, Neckline.SWEETHEART, 0.26f, Straps.THIN, slit = 0.5f)(blush),
            "Aether's Nude Seamless Bra" to bra(0.3f, 0.56f, Neckline.SWEETHEART, Straps.THIN)(nude),
            "Aether's Nude Seamless Briefs" to brief(0.0f, 0.02f)(nude),
            "Aether's Blush Bodysuit" to GarmentSpec(Slot.ONE_PIECE, nude.copy(color = Rgb.hex(0xE8CFC8)), hem = 0f, neckline = Neckline.SCOOP,
                necklineDepth = 0.2f, straps = Straps.THIN, bottom = Bottom.PANTS, waist = 0f, legLength = 0.97f, fit = 0.002f),
            // Her everyday default (see defaultLook): matte black performance knit.
            "Aether's Black Sports Bra" to bra(0.2f, 0.52f, Neckline.SCOOP, Straps.WIDE)(performance),
            "Aether's Black Leggings" to legs(Slot.BOTTOM, 0.98f, 0.3f, 0.002f)(performance),
            "Aether's Black Seamless Briefs" to brief(0.0f, 0.02f)(performance.copy(sheen = 0.15f)),
        )
        val originals = Subtype("originals", "Aether's Originals", "clothes", Slot.ONE_PIECE, originalsList.size) { i -> originalsList.getOrNull(i) }
        val clothes = listOf(
            originals,
            clothing("shirts", "Shirts", Slot.TOP, 120, ALL_PATTERNS, SHIRT_STYLES),
            clothing("tshirts", "T-Shirts", Slot.TOP, 70, CASUAL, TEE_STYLES),
            clothing("tanks", "Tank Tops", Slot.TOP, 50, CASUAL, TANK_STYLES),
            clothing("crops", "Crop Tops", Slot.TOP, 60, CASUAL, CROP_STYLES),
            clothing("blouses", "Blouses", Slot.TOP, 70, SOFT, BLOUSE_STYLES),
            clothing("camis", "Camisoles", Slot.TOP, 40, SOFT, CAMI_STYLES),
            clothing("sweaters", "Sweaters", Slot.TOP, 60, listOf(28, 0, 21, 4, 19, 10), SWEATER_STYLES),
            clothing("hoodies", "Hoodies & Sweatshirts", Slot.TOP, 40, listOf(0, 15, 21, 9, 28), HOODIE_STYLES),
            clothing("corsets", "Corsets & Bustiers", Slot.TOP, 30, DRESSY, SPECIAL_TOP_STYLES.getValue("corsets")),
            clothing("offshoulder", "Off-Shoulder Tops", Slot.TOP, 30, CASUAL, SPECIAL_TOP_STYLES.getValue("offshoulder")),
            clothing("halters", "Halter Tops", Slot.TOP, 30, CASUAL, SPECIAL_TOP_STYLES.getValue("halters")),
            clothing("tubes", "Tube Tops", Slot.TOP, 24, CASUAL, SPECIAL_TOP_STYLES.getValue("tubes")),
            clothing("turtlenecks", "Turtlenecks", Slot.TOP, 24, listOf(0, 10, 28, 1), SPECIAL_TOP_STYLES.getValue("turtlenecks")),
            clothing("oneshoulder", "One-Shoulder Tops", Slot.TOP, 24, DRESSY, SPECIAL_TOP_STYLES.getValue("onesh")),
            clothing("wraptops", "Wrap Tops", Slot.TOP, 24, SOFT, SPECIAL_TOP_STYLES.getValue("wraps")),
            clothing("tunics", "Tunics", Slot.TOP, 24, listOf(0, 6, 18, 15, 26), SPECIAL_TOP_STYLES.getValue("tunics")),
            clothing("bodysuits", "Bodysuits", Slot.ONE_PIECE, 30, listOf(0, 10, 11, 25, 24), SPECIAL_TOP_STYLES.getValue("bodysuits")),
            clothing("shorts", "Shorts", Slot.BOTTOM, 120, BOTTOMS, SHORTS_STYLES),
            clothing("pants", "Pants", Slot.BOTTOM, 120, listOf(0, 2, 4, 16, 1, 24, 13, 3, 9, 29), PANTS_STYLES),
            clothing("jeans", "Jeans", Slot.BOTTOM, 60, listOf(29, 29, 0, 9, 16), JEANS_STYLES),
            clothing("leggings", "Leggings", Slot.BOTTOM, 36, listOf(0, 10, 9, 15, 25, 23), LEGGINGS),
            clothing("joggers", "Joggers & Sweatpants", Slot.BOTTOM, 30, listOf(0, 1, 9, 15), JOGGERS),
            clothing("skirts", "Skirts", Slot.BOTTOM, 70, ALL_PATTERNS, SKIRTS),
            clothing("miniskirts", "Mini Skirts", Slot.BOTTOM, 40, BOTTOMS, MINI_SKIRTS),
            clothing("midiskirts", "Midi Skirts", Slot.BOTTOM, 36, SOFT, MIDI_SKIRTS),
            clothing("maxiskirts", "Maxi Skirts", Slot.BOTTOM, 30, listOf(0, 6, 18, 15, 12), MAXI_SKIRTS),
            clothing("dresses", "Dresses", Slot.ONE_PIECE, 140, ALL_PATTERNS, DRESS_STYLES),
            clothing("sundresses", "Sundresses", Slot.ONE_PIECE, 70, listOf(0, 6, 3, 5, 26, 27, 1, 12), SUNDRESS_STYLES),
            clothing("gowns", "Gowns", Slot.ONE_PIECE, 50, DRESSY, GOWN_STYLES),
            clothing("minidresses", "Mini Dresses", Slot.ONE_PIECE, 50, ALL_PATTERNS, MINI_DRESS),
            clothing("maxidresses", "Maxi Dresses", Slot.ONE_PIECE, 44, listOf(0, 6, 18, 15, 22, 12), MAXI_DRESS),
            clothing("jumpsuits", "Jumpsuits", Slot.ONE_PIECE, 40, listOf(0, 12, 6, 29, 9), JUMPSUIT),
            clothing("rompers", "Rompers & Playsuits", Slot.ONE_PIECE, 30, listOf(0, 6, 3, 5, 1), ROMPER),
            clothing("overalls", "Overalls", Slot.ONE_PIECE, 20, listOf(29, 0, 9, 1), OVERALLS),
            clothing("swimsuits", "Swimsuits", Slot.ONE_PIECE, 40, listOf(0, 1, 5, 6, 7, 21, 23), SWIM),
            clothing("sleepwear", "Sleepwear", Slot.ONE_PIECE, 36, listOf(12, 0, 11, 5, 3), SLEEP),
            clothing("jackets", "Jackets", Slot.OUTER, 42, listOf(29, 24, 0, 9, 13), JACKETS),
            clothing("blazers", "Blazers", Slot.OUTER, 30, listOf(0, 2, 16, 4, 13), BLAZERS),
            clothing("cardigans", "Cardigans", Slot.OUTER, 30, listOf(28, 0, 10, 19), CARDIGANS),
            clothing("coats", "Coats", Slot.OUTER, 32, listOf(0, 16, 4, 13, 24), COATS),
            clothing("kimonos", "Kimonos", Slot.OUTER, 20, listOf(6, 18, 12, 0), KIMONOS),
            clothing("vests", "Vests", Slot.OUTER, 20, listOf(0, 28, 4, 16), VESTS),
            clothing("bras", "Bras", Slot.BRA, 60, listOf(0, 11, 12, 26, 5), BRAS),
            clothing("bralettes", "Bralettes", Slot.BRA, 40, listOf(11, 0, 12, 26), BRALETTES),
            clothing("sportsbras", "Sports Bras", Slot.BRA, 30, listOf(0, 25, 9, 15), SPORTS_BRAS),
            clothing("bikinitops", "Bikini Tops", Slot.BRA, 40, listOf(0, 1, 5, 6, 7, 23), BIKINI_TOPS),
            clothing("underwear", "Underwear", Slot.UNDERWEAR, 60, listOf(0, 11, 12, 26, 5), UNDIES),
            clothing("boyshorts", "Boyshorts", Slot.UNDERWEAR, 24, listOf(0, 11, 10), BOYSHORTS),
            clothing("bikinibottoms", "Bikini Bottoms", Slot.UNDERWEAR, 40, listOf(0, 1, 5, 6, 7, 23), BIKINI_BOTTOMS),
        )

        val eyeFinishes = listOf(Finish.MATTE, Finish.SHIMMER, Finish.METALLIC, Finish.SATIN, Finish.GLITTER, Finish.FOIL)
        val lipFinishes = listOf(Finish.MATTE, Finish.SATIN, Finish.CREAM, Finish.VELVET, Finish.METALLIC, Finish.SHEER)
        val cheekFinishes = listOf(Finish.MATTE, Finish.SATIN, Finish.SHIMMER)
        val makeup = listOf(
            foundation("foundation", "Foundation", Slot.FOUNDATION, 120, "Foundation", 0f),
            foundation("concealer", "Concealer", Slot.CONCEALER, 50, "Concealer", 0.05f),
            makeup("colorcorrector", "Colour Correctors", Slot.COLOR_CORRECTOR, 20, listOf("Peach" to 0xF0B898, "Green" to 0xB8D8A8, "Lavender" to 0xCCC0E6, "Yellow" to 0xF0E0A0, "Orange" to 0xE8A070, "Pink" to 0xF0C0C8, "Blue" to 0xB8CCE8),
                listOf(Finish.CREAM, Finish.SATIN), listOf("", "Under-Eye", "Redness"), "Corrector"),
            makeup("contour", "Contour", Slot.CONTOUR, 44, BRONZER_SHADES.filterIndexed { i, _ -> i % 2 == 0 } + listOf("Cool Shadow" to 0x7A6A62, "Grey Taupe" to 0x847670),
                listOf(Finish.MATTE, Finish.CREAM), CONTOUR_STYLES, "Contour"),
            makeup("bronzer", "Bronzer", Slot.BRONZER, 120, BRONZER_SHADES, listOf(Finish.MATTE, Finish.SATIN, Finish.SHIMMER), BRONZER_STYLES, "Bronzer"),
            makeup("blush", "Blush", Slot.BLUSH, 120, BLUSH_COLOURS, cheekFinishes, BLUSH_STYLES, "Blush"),
            makeup("highlighter", "Highlighter", Slot.HIGHLIGHTER, 50, listOf("Champagne" to 0xF0DCC0, "Pearl" to 0xF4ECE6, "Rose Gold" to 0xE8B8A8, "Gold" to 0xE8C878,
                "Opal" to 0xE8E0F0, "Bronze" to 0xC89060, "Moonstone" to 0xDCE0EC, "Peach Glow" to 0xF4C8A8, "Ice" to 0xEEF4F8, "Topaz" to 0xE0B070, "Lilac Glow" to 0xE0C8E8, "Sunstone" to 0xF0B080, "Copper" to 0xD08860),
                listOf(Finish.SHIMMER, Finish.METALLIC, Finish.DEWY, Finish.FOIL), HIGHLIGHT_STYLES, "Highlighter"),
            makeup("setting", "Setting Powder", Slot.SETTING, 20, listOf("Translucent" to 0xF4ECE6, "Banana" to 0xF0E0A8, "Pink Set" to 0xF4D8D8, "Bronze Set" to 0xD0A880, "Deep Set" to 0x9A6A50),
                listOf(Finish.MATTE, Finish.SATIN), listOf("", "Baked", "Blurring", "Soft-Focus"), "Powder"),
            makeup("eyeshadow", "Eyeshadow", Slot.EYESHADOW, 130, EYE_COLOURS, eyeFinishes, EYESHADOW_STYLES, "Eyeshadow", second = { it * 5 + 3 }),
            makeup("eyeliner", "Eyeliner", Slot.EYELINER, 120, listOf("Black" to 0x0E0E10, "Brown" to 0x3A2418, "Navy" to 0x1A2448, "Plum" to 0x4A1E3E, "Bronze" to 0x7A4A28,
                "Emerald" to 0x0E6A40, "Cobalt" to 0x1E48B0, "White" to 0xF4F4F2, "Gold" to 0xC8A040, "Burgundy" to 0x5A1424, "Charcoal" to 0x2A2A2E, "Teal" to 0x10706E),
                listOf(Finish.MATTE, Finish.SATIN, Finish.METALLIC), LINER_STYLES, "Liner", size = { 0.8f + (it % 4) * 0.15f }),
            makeup("lashes", "Lashes", Slot.LASHES, 120,
                listOf("Short", "Medium", "Long").flatMap { length -> listOf("Jet" to 0x0C0C0E, "Soft Black" to 0x1C1A1A, "Brown-Black" to 0x241A16, "Brown" to 0x3A2618).map { (tone, hex) -> "$length $tone" to hex } },
                listOf(Finish.MATTE), LASH_STYLES, "Lashes", size = { 0.7f + ((it % 12) / 4) * 0.3f }, intensity = { 0.6f + (it % 3) * 0.15f }),
            makeup("mascara", "Mascara", Slot.MASCARA, 40, listOf("Blackest Black" to 0x08080A, "Brown-Black" to 0x241A16, "Brown" to 0x3A2618, "Navy" to 0x1A2448, "Plum" to 0x4A1E3E, "Emerald" to 0x0E5A38, "Burgundy" to 0x5A1424, "Clear" to 0x8A7A70),
                listOf(Finish.SATIN), listOf("Lengthening", "Volumising", "Curling", "Waterproof", "Separating"), "Mascara"),
            makeup("browpencil", "Brow Pencils", Slot.BROW_PENCIL, 120, BROW_SHADES, listOf(Finish.MATTE), BROW_STYLES, "Brow Pencil", size = { 0.85f + (it % 4) * 0.1f }),
            makeup("browpowder", "Brow Powders", Slot.BROW_POWDER, 120, BROW_SHADES, listOf(Finish.MATTE, Finish.SATIN), BROW_STYLES, "Brow Powder", intensity = { 0.4f + (it % 4) * 0.12f }),
            makeup("browgel", "Brow Gels", Slot.BROW_GEL, 30, BROW_SHADES.take(10) + listOf("Clear" to 0x9A8070), listOf(Finish.SATIN), listOf("Laminated", "Fluffy", "Tinted"), "Brow Gel"),
            makeup("lipstick", "Lipstick", Slot.LIPSTICK, 130, LIP_SHADES, lipFinishes, listOf(""), "Lipstick"),
            makeup("lipgloss", "Lip Gloss", Slot.LIP_GLOSS, 50, LIP_SHADES.filterIndexed { i, _ -> i % 2 == 1 } + listOf("Clear" to 0xE8D0D0, "Glass Pink" to 0xF0B8C8),
                listOf(Finish.GLOSS, Finish.SHIMMER, Finish.GLITTER), listOf(""), "Gloss", intensity = { 0.35f + (it % 3) * 0.15f }),
            makeup("lipliner", "Lip Liner", Slot.LIP_LINER, 50, LIP_SHADES, listOf(Finish.MATTE), listOf("Defined", "Overlined", "Ombré"), "Lip Liner"),
            makeup("lipstain", "Lip Stains", Slot.LIP_STAIN, 40, LIP_SHADES, listOf(Finish.SHEER, Finish.MATTE), listOf("Blotted", "Full"), "Stain", intensity = { 0.35f + (it % 3) * 0.1f }),
            makeup("lipoil", "Lip Oils", Slot.LIP_GLOSS, 30, LIP_SHADES.filterIndexed { i, _ -> i % 3 == 0 } + listOf("Clear" to 0xE8D0D0),
                listOf(Finish.GLOSS, Finish.SHEER), listOf("Tinted", "Plumping"), "Lip Oil", intensity = { 0.25f + (it % 3) * 0.1f }),
            foundation("tintedmoisturiser", "Tinted Moisturisers", Slot.FOUNDATION, 40, "Tinted Moisturiser", 0.02f),
            makeup("creamblush", "Cream Blush", Slot.BLUSH, 44, BLUSH_COLOURS, listOf(Finish.CREAM, Finish.DEWY), BLUSH_STYLES, "Cream Blush"),
            makeup("eyeglitter", "Eye Glitter", Slot.EYESHADOW, 30, EYE_COLOURS.filterIndexed { i, _ -> i % 2 == 0 },
                listOf(Finish.GLITTER, Finish.FOIL), listOf("Lid Wash", "Inner-Corner Pop", "Halo"), "Glitter Shadow"),
            makeup("freckles", "Freckles", Slot.FRECKLES, 20, listOf("Sun" to 0x9A6040, "Cinnamon" to 0x8A4A2A, "Honey" to 0xA87850, "Cocoa" to 0x5E3A28, "Strawberry" to 0xB06A50),
                listOf(Finish.MATTE), listOf("Light", "Scattered", "Dense", "Nose-and-Cheek"), "Freckles"),
            makeup("glitter", "Face Glitter", Slot.FACE_GLITTER, 20, listOf("Silver" to 0xE0E4EC, "Gold" to 0xE8C878, "Holo" to 0xD8D0F0, "Rose" to 0xF0B8C8, "Blue" to 0x98B8F0),
                listOf(Finish.GLITTER, Finish.FOIL), listOf("Cheekbone", "Under-Eye", "Temple", "Freckle Sparkle"), "Glitter"),
        )

        val hairstyles = listOf(
            hairType("shorthair", "Short Hair", 120, SHORT_NOUNS, STRAIGHTISH),
            hairType("longhair", "Long Hair", 120, LONG_NOUNS, STRAIGHTISH + listOf(1, 6, 26)),
            hairType("curlyhair", "Curly Hair", 120, CURLY_NOUNS, CURLY_ADJ) { s -> s.copy(curl = maxOf(s.curl, 0.45f)) },
            hairType("wavyhair", "Wavy Hair", 120, WAVY_NOUNS, WAVY_ADJ) { s -> s.copy(wave = maxOf(s.wave, 0.3f), curl = minOf(s.curl, 0.2f)) },
            hairType("straighthair", "Straight Hair", 60, LONG_NOUNS + SHORT_NOUNS.take(3), listOf(0, 5, 14, 16, 18, 19, 20, 21, 22)) { s -> s.copy(curl = 0f, wave = 0f) },
            hairType("bobs", "Bobs & Lobs", 50, SHORT_NOUNS.filter { it.base.form == HairForm.BOB } + LONG_NOUNS.filter { it.base.form == HairForm.BOB }, STRAIGHTISH + WAVY_ADJ),
            hairType("pixies", "Pixie Cuts", 30, SHORT_NOUNS.filter { it.base.form == HairForm.PIXIE }, STRAIGHTISH),
            hairType("shags", "Shags & Layers", 40, listOf(SHORT_NOUNS[7], LONG_NOUNS[7], WAVY_NOUNS[5], CURLY_NOUNS[5]), ALL_ADJ),
            hairType("wolfcuts", "Wolf Cuts & Mullets", 30, listOf(HairNoun("Wolf Cut", HairStyleSpec(HairForm.LOOSE, 0.26f, layers = 1f, volume = 0.026f, bangs = 4)),
                HairNoun("Soft Mullet", HairStyleSpec(HairForm.LOOSE, 0.22f, layers = 1f, bangs = 4))), ALL_ADJ),
            hairType("coils", "Afros & Coils", 30, listOf(CURLY_NOUNS[3], CURLY_NOUNS[4]), CURLY_ADJ),
            hairType("ponytails", "Ponytails", 40, UP_NOUNS.getValue("ponytails"), STRAIGHTISH + CURLY_ADJ),
            hairType("buns", "Buns", 36, UP_NOUNS.getValue("buns"), STRAIGHTISH),
            hairType("braids", "Braids", 40, UP_NOUNS.getValue("braids"), STRAIGHTISH + WAVY_ADJ),
            hairType("updos", "Updos & Half-Ups", 36, UP_NOUNS.getValue("updos"), STRAIGHTISH + WAVY_ADJ),
            hairType("bangs", "Bangs & Fringes", 40, UP_NOUNS.getValue("bangs"), STRAIGHTISH + WAVY_ADJ) { s -> if (s.bangs == 0) s.copy(bangs = 1) else s },
        )

        val haircolors = listOf(
            hairColours("blonde", "Blonde", withFinishes(BLONDES)), hairColours("brunette", "Brunette", withFinishes(BRUNETTES)),
            hairColours("black", "Black", withFinishes(BLACKS)), hairColours("red", "Red & Copper", withFinishes(REDS)),
            hairColours("auburn", "Auburn", withFinishes(AUBURNS)), hairColours("grey", "Grey & Silver", GREYS),
            hairColours("rosegold", "Rose Gold", ROSE_GOLDS), hairColours("pastel", "Pastel", PASTELS), hairColours("vivid", "Vivid & Fantasy", VIVIDS),
            hairColours("ombre", "Ombré", OMBRES), hairColours("balayage", "Balayage", BALAYAGES), hairColours("highlights", "Highlights & Lowlights", HIGHLIGHTS),
        )

        listOf(
            Family("clothes", "Clothes", "Tops, bottoms, dresses, outerwear, underwear and swimwear", clothes),
            Family("makeup", "Makeup", "Face, eyes, brows and lips", makeup),
            Family("hairstyles", "Hairstyles", "Cuts, curls, waves, updos and braids", hairstyles),
            Family("haircolors", "Hair Colour", "Natural shades, fantasy colours, ombré and balayage", haircolors),
        )
    }

    fun family(id: String): Family? = families.firstOrNull { it.id == id }

    fun subtype(id: String): Subtype? = families.firstNotNullOfOrNull { f -> f.subtypes.firstOrNull { it.id == id } }

    fun allSubtypes(): List<Subtype> = families.flatMap { it.subtypes }

    fun item(id: String): Item? {
        val subtype = subtype(id.substringBefore(':')) ?: return null
        val index = id.substringAfter(':').toIntOrNull() ?: return null
        return subtype.items.getOrNull(index)
    }

    /** Subtypes whose name matches, then items whose name matches every word of [query]. */
    fun search(query: String, familyId: String? = null, limit: Int = 300): Pair<List<Subtype>, List<Item>> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList<Subtype>() to emptyList()
        val scope = if (familyId == null) allSubtypes() else family(familyId)?.subtypes.orEmpty()
        val subtypes = scope.filter { s -> words.all { w -> s.name.lowercase().contains(w) } }
        val items = ArrayList<Item>()
        for (s in scope) {
            for (item in s.items) {
                val hay = (item.name + " " + s.name).lowercase()
                if (words.all { hay.contains(it) }) {
                    items += item
                    if (items.size >= limit) return subtypes to items
                }
            }
        }
        return subtypes to items
    }

    /** Aether's own look: the shoulder-strap sundress she was made in, with nude underwear beneath. */
    /**
     * What Aether wears until she is dressed otherwise: curly copper hair, a sports bra and leggings,
     * with briefs beneath. Her scan is bald and unclothed -- a base to fit things to -- so she always
     * starts dressed.
     */
    fun defaultLook(): Map<Slot, String> {
        fun pick(subtype: String, vararg preferred: String): String? {
            val items = subtype(subtype)?.items ?: return null
            return (preferred.firstNotNullOfOrNull { want -> items.firstOrNull { it.name.startsWith(want) } } ?: items.firstOrNull())?.id
        }
        return listOfNotNull(
            // By name from her originals, which are fixed: picking "a black one" out of a generated
            // family silently fell back to the family's first item (an ivory bra) when none matched.
            pick("originals", "Aether's Black Sports Bra")?.let { Slot.BRA to it },
            pick("originals", "Aether's Black Leggings")?.let { Slot.BOTTOM to it },
            pick("originals", "Aether's Black Seamless Briefs")?.let { Slot.UNDERWEAR to it },
            pick("curlyhair", "Bouncy Long Curls", "Romantic Long Curls", "Bouncy Curls")?.let { Slot.HAIR_STYLE to it },
            pick("red", "Copper")?.let { Slot.HAIR_COLOR to it },
        ).toMap()
    }
}
