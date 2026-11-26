package com.prism.launcher.aether.look

/**
 * What a wardrobe item IS, in terms the renderer can draw. Every item in the catalogue is one of
 * these four specs with its own parameters; the name is a label, the spec is the thing applied.
 */

/** Where an item is worn. One item per slot; items in different slots combine freely. */
enum class Slot(val label: String) {
    BRA("Bra"), UNDERWEAR("Underwear"), TOP("Top"), BOTTOM("Bottom"), ONE_PIECE("Dress / one-piece"),
    OUTER("Outerwear"),
    HAIR_STYLE("Hairstyle"), HAIR_COLOR("Hair colour"),
    FOUNDATION("Foundation"), CONCEALER("Concealer"), COLOR_CORRECTOR("Colour corrector"), CONTOUR("Contour"),
    BRONZER("Bronzer"), BLUSH("Blush"), HIGHLIGHTER("Highlighter"), SETTING("Setting powder"),
    EYESHADOW("Eyeshadow"), EYELINER("Eyeliner"), LASHES("Lashes"), MASCARA("Mascara"),
    BROW_PENCIL("Brow pencil"), BROW_POWDER("Brow powder"), BROW_GEL("Brow gel"),
    LIPSTICK("Lipstick"), LIP_GLOSS("Lip gloss"), LIP_LINER("Lip liner"), LIP_STAIN("Lip stain"),
    FRECKLES("Freckles"), FACE_GLITTER("Face glitter");

    val isClothing: Boolean get() = ordinal <= OUTER.ordinal
    val isMakeup: Boolean get() = ordinal >= FOUNDATION.ordinal
}

/** A colour as linear-ish sRGB 0..1. */
data class Rgb(val r: Float, val g: Float, val b: Float) {
    fun toArray() = floatArrayOf(r, g, b)

    companion object {
        fun hex(v: Int) = Rgb(((v shr 16) and 0xFF) / 255f, ((v shr 8) and 0xFF) / 255f, (v and 0xFF) / 255f)
    }
}

enum class Pattern {
    SOLID, STRIPES, PINSTRIPE, GINGHAM, PLAID, POLKA, FLORAL, LEOPARD, ZEBRA, CAMO, DENIM, KNIT, RIBBED,
    LACE, SATIN, VELVET, SEQUIN, TIE_DYE, HOUNDSTOOTH, CHEVRON, PAISLEY, ARGYLE, CHECKERBOARD, COLORBLOCK,
    GRADIENT, METALLIC, LEATHER, MESH, EYELET, SMOCKED,
}

data class Fabric(
    val color: Rgb,
    val accent: Rgb = color,
    val pattern: Pattern = Pattern.SOLID,
    /** Pattern repeats per metre. */
    val scale: Float = 18f,
    /** 0 matte cotton .. 1 satin/vinyl. */
    val sheen: Float = 0.15f,
    /** What the cloth is made of, thread by thread: the surface the renderer gives it (independent of the print). */
    val weave: Weave = Weave.PLAIN,
)

/**
 * A cloth's construction. Each is a tile of real yarn geometry baked to normal, cavity and coverage maps
 * (`art/blender/fabric_tiles.py`); the order is the order of the layers in `fabric_tiles.png`.
 *
 * [tilesPerMetre] puts the stitches at their real size; [roughness] and [sheen] are the cloth's specular lobe
 * (GGX roughness) and its grazing-angle fuzz (a Charlie sheen lobe: fibres standing off the surface);
 * [seeThrough] weaves have holes the skin shows through.
 */
enum class Weave(val tilesPerMetre: Float, val roughness: Float, val sheen: Float, val seeThrough: Boolean = false) {
    PLAIN(110f, 0.78f, 0.25f),
    TWILL(80f, 0.74f, 0.25f),
    DENIM(62f, 0.82f, 0.30f),
    SATIN(120f, 0.32f, 0.10f),
    JERSEY(105f, 0.85f, 0.45f),
    RIB(55f, 0.85f, 0.45f),
    CABLE(14f, 0.9f, 0.6f),
    MESH(55f, 0.75f, 0.2f, seeThrough = true),
    LACE(12f, 0.7f, 0.2f, seeThrough = true),
    EYELET(22f, 0.8f, 0.25f, seeThrough = true),
    SEQUIN(30f, 0.2f, 0.05f),
    LEATHER(28f, 0.48f, 0.05f),
    VELVET(70f, 0.9f, 1.0f),

    /** A chunky hand knit: the jersey's stitches, three times the size. */
    KNIT(36f, 0.9f, 0.55f);

    /** The layer in `fabric_tiles.png` (a chunky knit uses the jersey's). */
    val layer: Int get() = if (this == KNIT) JERSEY.ordinal else ordinal

    companion object {
        /** A garment's cloth from what it is called and how it is patterned. */
        fun of(subtype: String, noun: String, pattern: Pattern): Weave {
            fun has(vararg words: String) = words.any { noun.contains(it, ignoreCase = true) }
            return when {
                pattern == Pattern.DENIM || has("Jean", "Denim", "Overall", "Shortall") -> DENIM
                pattern == Pattern.LACE || has("Lace") -> LACE
                pattern == Pattern.MESH -> MESH
                pattern == Pattern.EYELET -> EYELET
                pattern == Pattern.SEQUIN -> SEQUIN
                pattern == Pattern.LEATHER || has("Leather") -> LEATHER
                pattern == Pattern.VELVET -> VELVET
                has("Cable") -> CABLE
                pattern == Pattern.SATIN || pattern == Pattern.METALLIC || has("Satin", "Slip", "Silk", "Cami", "Chemise", "Nightgown", "Gown", "Bias") -> SATIN
                pattern == Pattern.RIBBED || has("Ribbed", "Turtleneck", "Mock-Neck") -> RIB
                pattern == Pattern.KNIT || subtype in setOf("sweaters", "cardigans") || has("Sweater", "Knit", "Cardigan") -> KNIT
                subtype in setOf("tshirts", "tanks", "crops", "hoodies", "leggings", "joggers", "bodysuits", "swimsuits", "sleepwear", "bras", "underwear", "tubes") ||
                    has("Tee", "Tank", "Hoodie", "Sweatshirt", "Legging", "Jogger", "Sweatpant", "Bodysuit", "Swim", "Bikini", "Bra", "Brief", "Bike Shorts", "Catsuit", "Unitard") -> JERSEY
                has("Blazer", "Trouser", "Pants", "Cargo", "Trench", "Coat", "Chino", "Jacket", "Vest", "Utility", "Boiler") -> TWILL
                else -> PLAIN
            }
        }
    }
}

enum class Neckline { CREW, SCOOP, V, DEEP_V, SQUARE, SWEETHEART, STRAPLESS, HALTER, OFF_SHOULDER, ONE_SHOULDER, TURTLENECK, COWL, BOAT, COLLARED }

enum class Straps { NONE, THIN, WIDE, HALTER }

enum class Bottom { NONE, BRIEF, SHORTS, PANTS, SKIRT }

/**
 * A garment, built at runtime as a shell fitted to the scan.
 *
 * Heights on the torso are fractions of pelvis-to-neck (0 = pelvis, 1 = neck); sleeves are fractions
 * of shoulder-to-fingertip; legs are fractions of hip-to-ankle.
 */
data class GarmentSpec(
    val slot: Slot,
    val fabric: Fabric,
    /** Torso cover, or false for a pure bottom. */
    val coversTorso: Boolean = true,
    /** Where the top's hem sits on the torso (negative = below the pelvis, a tunic). */
    val hem: Float = 0.12f,
    val neckline: Neckline = Neckline.SCOOP,
    /** How far below the neck the neckline drops at its lowest point, as a torso fraction. */
    val necklineDepth: Float = 0.12f,
    val straps: Straps = Straps.NONE,
    /** 0 sleeveless .. 1 to the wrist and over the hand. */
    val sleeve: Float = 0f,
    val bottom: Bottom = Bottom.NONE,
    /** Waistband height on the torso (0 = pelvis). */
    val waist: Float = 0.18f,
    /** Leg length covered, 0 = hip, 1 = ankle. */
    val legLength: Float = 0f,
    /** A skirt's hem, 0 = hip, 1 = ankle, and how much wider than the hips it gets at the hem. */
    val skirtLength: Float = 0f,
    val skirtFlare: Float = 0.2f,
    /** How far off the body: 0.003 painted-on .. 0.03 oversized. */
    val fit: Float = 0.006f,
    val slit: Float = 0f,
    /** The cut's name ("Cable-Knit Sweater"): every colour of a cut shares its draped mesh, if it has one (see [AuthoredGarments]). */
    val cut: String = "",
)

enum class HairForm { LOOSE, PIXIE, BOB, PONYTAIL_HIGH, PONYTAIL_LOW, BUN_TOP, BUN_LOW, SPACE_BUNS, BRAID, TWIN_BRAIDS, HALF_UP, CHIGNON, AFRO }

/** A hairstyle, grown at runtime as strands over her head. */
data class HairStyleSpec(
    val form: HairForm,
    /** Metres of strand from the crown. */
    val length: Float,
    /** 0 straight .. 1 tight coils. */
    val curl: Float = 0f,
    /** 0 straight .. 1 deep S-waves. */
    val wave: Float = 0f,
    /** Extra lift off the head, metres. */
    val volume: Float = 0.012f,
    /** 0 none, 1 blunt, 2 side-swept, 3 curtain, 4 wispy, 5 micro. */
    val bangs: Int = 0,
    /** -1 deep left part .. 0 centre .. 1 deep right part. */
    val part: Float = 0f,
    /** 0 one length .. 1 heavily layered. */
    val layers: Float = 0.2f,
)

/** A hair colour, applied to her own scan hair and to any grown style. */
data class HairColorSpec(
    val base: Rgb,
    val highlight: Rgb = base,
    /** 0..1 share of strands lifted to [highlight]. */
    val highlightAmount: Float = 0f,
    /** Ends colour for ombré/balayage; equal to base for none. */
    val ends: Rgb = base,
    /** Where the fade to [ends] starts, 0 root .. 1 tip. */
    val endsStart: Float = 1f,
    val shine: Float = 0.5f,
)

enum class Finish(val gloss: Float, val sparkle: Float) {
    MATTE(0.02f, 0f), SATIN(0.25f, 0f), CREAM(0.35f, 0f), DEWY(0.5f, 0f), GLOSS(0.9f, 0f), SHEER(0.4f, 0f),
    SHIMMER(0.45f, 0.35f), METALLIC(0.75f, 0.2f), GLITTER(0.5f, 0.9f), FOIL(0.85f, 0.5f), VELVET(0.08f, 0f),
}

/**
 * A makeup product. [style] picks the placement within the product kind (a winged versus a smudged
 * liner, a draped versus an apple blush); [size] and [intensity] scale it.
 */
data class MakeupSpec(
    val slot: Slot,
    val color: Rgb,
    val color2: Rgb = color,
    val finish: Finish = Finish.SATIN,
    val style: Int = 0,
    val intensity: Float = 0.7f,
    val size: Float = 1f,
)

/** One thing in the shop. [spec] is one of the four spec classes above. */
data class Item(val id: String, val name: String, val subtype: String, val slot: Slot, val spec: Any, val swatch: Rgb)
