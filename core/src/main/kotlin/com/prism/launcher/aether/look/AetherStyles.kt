package com.prism.launcher.aether.look

import kotlin.math.sqrt

/**
 * Prebuilt styles: whole looks -- face, body, clothes, makeup, hairstyle and hair colour -- put
 * together so they belong together.
 *
 * ## HOW A STYLE IS MADE
 *
 * A [Theme] is a stylist's brief: the outfits that suit it (a gown; a blouse with a midi skirt and a
 * blazer...), a colour palette, the hairstyles and hair colours, a makeup recipe (lip, eye and cheek
 * palettes, and whether there is liner, highlighter, bronzer or freckles), the face shapes it suits,
 * and its body proportions and skin tones. Each style is one theme with its own seed: every slot is
 * filled from the real catalogue by picking among the items whose colour is closest to one of the
 * theme's palette colours, and every body value is drawn inside the theme's ranges. So no two styles
 * share a face, a body, an outfit or a colour story, and each still reads as one look.
 *
 * Styles are deterministic -- the same index is always the same look -- so a preview rendered once
 * can be cached against it.
 */
object AetherStyles {

    class Style(val id: String, val name: String, val theme: String, val look: AetherLook)

    /** One piece of an outfit: a slot filled from one of [subtypes]. */
    private class Piece(vararg val subtypes: String)

    private class Theme(
        val name: String,
        /** Each outfit is a list of pieces; a style wears one of them. */
        val outfits: List<List<Piece>>,
        val palette: List<Int>,
        val hairStyles: List<String>,
        val hairColours: List<String>,
        val lips: List<Int>,
        val eyes: List<Int>,
        val cheeks: List<Int>,
        val liner: Boolean = true,
        val glow: Boolean = false,
        val bronze: Boolean = false,
        val freckles: Boolean = false,
        val glitter: Boolean = false,
        val gloss: Boolean = false,
        /** Face archetypes (words in [BodyCatalog.FACES]' names) this theme suits. */
        val faces: List<String>,
        /** Cup indices into [BodyCatalog.CUPS], inclusive. */
        val cups: IntRange,
        /** Skin colour indices (1 porcelain .. 100 ebony), inclusive. */
        val skin: IntRange,
        val waist: ClosedFloatingPointRange<Float> = -0.5f..0f,
        val hips: ClosedFloatingPointRange<Float> = 0f..0.5f,
        val butt: ClosedFloatingPointRange<Float> = 0f..0.5f,
        val legs: ClosedFloatingPointRange<Float> = 0f..0.5f,
        val stomach: List<String> = listOf("Flat", "Toned"),
    )

    private fun outfit(vararg pieces: Piece) = pieces.toList()

    private val THEMES = listOf(
        Theme("Riviera Siren",
            listOf(outfit(Piece("sundresses")), outfit(Piece("swimsuits")), outfit(Piece("crops"), Piece("shorts")), outfit(Piece("minidresses"))),
            listOf(0xFFFFFF, 0xF4EDE2, 0x7FB3D5, 0xE9806E, 0xD4AF37), listOf("wavyhair", "longhair"), listOf("blonde", "balayage", "highlights"),
            lips = listOf(0xE0604E, 0xC88A74, 0xE48A70), eyes = listOf(0xC89060, 0xE8C878), cheeks = listOf(0xE8907A, 0xD08060),
            liner = false, glow = true, bronze = true, gloss = true,
            faces = listOf("Oval", "Heart", "Model", "Sweetheart"), cups = 4..7, skin = 25..60, legs = 0.2f..0.6f),
        Theme("Old Hollywood",
            listOf(outfit(Piece("gowns")), outfit(Piece("dresses"))),
            listOf(0x0E0E10, 0x9E1B2A, 0xE8D7B0, 0xC0C0C8), listOf("wavyhair", "updos"), listOf("blonde", "black", "red"),
            lips = listOf(0xA0141E, 0x9E1B2A, 0xB0202A), eyes = listOf(0xD8C8B0, 0x8A6A58), cheeks = listOf(0xD89898),
            glow = true, faces = listOf("Heart", "Oval", "Sweetheart", "Classic"), cups = 5..8, skin = 1..25, waist = -0.8f..-0.4f, hips = 0.3f..0.8f, butt = 0.2f..0.6f),
        Theme("Parisian Chic",
            listOf(outfit(Piece("blouses"), Piece("midiskirts"), Piece("blazers")), outfit(Piece("tshirts"), Piece("jeans"), Piece("coats")), outfit(Piece("turtlenecks"), Piece("skirts"))),
            listOf(0x1A2448, 0xF4EDE2, 0x0E0E10, 0xA0141E, 0xC8B89A), listOf("bobs", "bangs", "longhair"), listOf("brunette", "black", "auburn"),
            lips = listOf(0xA0141E, 0xB0303A), eyes = listOf(0x8A6A58, 0x5A4A40), cheeks = listOf(0xD8A0A0),
            faces = listOf("Oval", "Classic", "Elfin", "Long"), cups = 2..5, skin = 5..35, legs = 0.2f..0.6f),
        Theme("Soft Romance",
            listOf(outfit(Piece("blouses"), Piece("skirts"), Piece("cardigans")), outfit(Piece("dresses")), outfit(Piece("camis"), Piece("midiskirts"))),
            listOf(0xF2C4CE, 0xD8C8E8, 0xF4EDE2, 0xE8D0C8), listOf("longhair", "wavyhair", "updos"), listOf("blonde", "rosegold", "pastel"),
            lips = listOf(0xF070A0, 0xE0A0A8, 0xC88A8A), eyes = listOf(0xE8B8A8, 0xD8B0C8), cheeks = listOf(0xF0A0B0, 0xE890A0),
            liner = false, glow = true, gloss = true, faces = listOf("Petal", "Heart", "Round", "Apple"), cups = 3..6, skin = 1..40),
        Theme("Gothic Romance",
            listOf(outfit(Piece("corsets"), Piece("maxiskirts")), outfit(Piece("dresses")), outfit(Piece("gowns"))),
            listOf(0x0E0E10, 0x4A0E1A, 0x3A1A3E, 0x2A2A2E), listOf("longhair", "straighthair", "bangs"), listOf("black", "vivid", "grey"),
            lips = listOf(0x4A0E1A, 0x3A1A2E, 0x5A1424), eyes = listOf(0x2A2A2E, 0x4A1E3E), cheeks = listOf(0xB08088),
            faces = listOf("Angular", "Diamond", "Elfin", "Long"), cups = 4..8, skin = 1..15, waist = -0.8f..-0.3f, hips = 0.2f..0.6f),
        Theme("Gym Glow",
            listOf(outfit(Piece("sportsbras"), Piece("leggings")), outfit(Piece("sportsbras"), Piece("shorts")), outfit(Piece("crops"), Piece("joggers"))),
            listOf(0x151518, 0x5A5A62, 0x10706E, 0xE070A0, 0xF4F4F2), listOf("ponytails", "buns", "braids"), listOf("blonde", "brunette", "black", "highlights"),
            lips = listOf(0xC88A8A, 0xB98576), eyes = listOf(0xC8A890), cheeks = listOf(0xE8A090),
            liner = false, gloss = true, faces = listOf("Oval", "Square", "Chiselled", "Rectangle"), cups = 3..7, skin = 10..90,
            waist = -0.6f..-0.2f, butt = 0.4f..0.9f, legs = 0.1f..0.5f, stomach = listOf("Toned", "Athletic")),
        Theme("Night Out",
            listOf(outfit(Piece("minidresses")), outfit(Piece("tubes"), Piece("miniskirts")), outfit(Piece("corsets"), Piece("pants")), outfit(Piece("halters"), Piece("miniskirts"))),
            listOf(0x0E0E10, 0xB0202A, 0xC0C0C8, 0xD4AF37, 0x6A1E5E), listOf("straighthair", "longhair", "wavyhair"), listOf("black", "brunette", "blonde", "balayage"),
            lips = listOf(0xA8725C, 0xA0141E, 0xC0186C), eyes = listOf(0x2A2A2E, 0x5A4A40, 0xC8A040), cheeks = listOf(0xD08070),
            glow = true, faces = listOf("Model", "Diamond", "Heart", "Angular"), cups = 5..9, skin = 5..95, waist = -0.7f..-0.3f, hips = 0.2f..0.7f, butt = 0.3f..0.8f),
        Theme("Lingerie Muse",
            listOf(outfit(Piece("bras"), Piece("underwear")), outfit(Piece("bralettes"), Piece("underwear"), Piece("kimonos")), outfit(Piece("bras"), Piece("boyshorts"))),
            listOf(0x0E0E10, 0xB0202A, 0xE6C9C4, 0xF4EDE2, 0x3A1A3E), listOf("wavyhair", "longhair", "curlyhair"), listOf("brunette", "black", "blonde", "red"),
            lips = listOf(0xA0141E, 0xB98576, 0xC0186C), eyes = listOf(0x5A4A40, 0x2A2A2E), cheeks = listOf(0xD89090),
            glow = true, faces = listOf("Heart", "Sweetheart", "Model", "Oval"), cups = 5..10, skin = 1..100, waist = -0.8f..-0.4f, hips = 0.3f..0.9f, butt = 0.4f..0.9f),
        Theme("Bikini Bombshell",
            listOf(outfit(Piece("bikinitops"), Piece("bikinibottoms")), outfit(Piece("swimsuits"))),
            listOf(0xE02C78, 0xF4F4F2, 0x1E48B0, 0xF0B000, 0x10A0A0, 0x0E0E10), listOf("wavyhair", "longhair"), listOf("blonde", "balayage", "brunette"),
            lips = listOf(0xE48A70, 0xF070A0), eyes = listOf(0xC89060, 0xE8C878), cheeks = listOf(0xE8907A),
            liner = false, glow = true, bronze = true, gloss = true, faces = listOf("Heart", "Oval", "Model", "Sweetheart"), cups = 6..9, skin = 20..75,
            waist = -0.8f..-0.4f, hips = 0.3f..0.8f, butt = 0.5f..1f, legs = 0.2f..0.6f, stomach = listOf("Flat", "Toned")),
        Theme("Boho Sunset",
            listOf(outfit(Piece("maxidresses")), outfit(Piece("crops"), Piece("maxiskirts"), Piece("kimonos")), outfit(Piece("tunics"), Piece("shorts"))),
            listOf(0xB4553A, 0xD4A030, 0x6A7A3A, 0xF4EDE2, 0x8A5A3A), listOf("braids", "wavyhair", "longhair"), listOf("auburn", "balayage", "red", "brunette"),
            lips = listOf(0xA4523A, 0xB07050), eyes = listOf(0xB4553A, 0xC89060), cheeks = listOf(0xD08060),
            liner = false, bronze = true, freckles = true, faces = listOf("Oval", "Diamond", "Classic"), cups = 3..6, skin = 15..70),
        Theme("Office Siren",
            listOf(outfit(Piece("shirts"), Piece("midiskirts"), Piece("blazers")), outfit(Piece("blouses"), Piece("pants")), outfit(Piece("dresses"), Piece("blazers"))),
            listOf(0x5A5A62, 0x0E0E10, 0xF4F4F2, 0xB09070, 0x1A2448), listOf("bobs", "ponytails", "updos", "straighthair"), listOf("brunette", "black", "blonde"),
            lips = listOf(0xB98576, 0xA8725C, 0x9E1B2A), eyes = listOf(0x8A6A58, 0x5A4A40), cheeks = listOf(0xD0A090),
            faces = listOf("Model", "Angular", "Oval", "Rectangle"), cups = 4..7, skin = 5..90, waist = -0.7f..-0.3f, hips = 0.2f..0.6f),
        Theme("K-Beauty Fresh",
            listOf(outfit(Piece("crops"), Piece("miniskirts")), outfit(Piece("tshirts"), Piece("skirts")), outfit(Piece("cardigans"), Piece("minidresses"))),
            listOf(0xF2C4CE, 0xB8D8F0, 0xF4F4F2, 0xD8C8E8, 0xF0E0A0), listOf("bangs", "straighthair", "longhair", "bobs"), listOf("black", "brunette"),
            lips = listOf(0xE02C78, 0xF06070, 0xE0A0A8), eyes = listOf(0xF0C8B8, 0xE8B8A8), cheeks = listOf(0xF0A0B0),
            liner = false, glow = true, gloss = true, faces = listOf("Oval", "Petal", "Heart", "Elfin"), cups = 2..5, skin = 1..30, legs = 0.2f..0.6f),
        Theme("Ice Queen",
            listOf(outfit(Piece("gowns")), outfit(Piece("minidresses"), Piece("coats")), outfit(Piece("turtlenecks"), Piece("pants"), Piece("coats"))),
            listOf(0xF4F4F2, 0xC0C0C8, 0xB8CCE8, 0x8AA0C0), listOf("straighthair", "longhair", "updos"), listOf("grey", "blonde"),
            lips = listOf(0xE0A0A8, 0xC88A8A), eyes = listOf(0xDCE0EC, 0xC0C8D8), cheeks = listOf(0xE8C0C8),
            glow = true, faces = listOf("Diamond", "Angular", "Elfin", "Model"), cups = 3..6, skin = 1..15),
        Theme("Latina Glam",
            listOf(outfit(Piece("bodysuits"), Piece("jeans")), outfit(Piece("dresses")), outfit(Piece("corsets"), Piece("skirts")), outfit(Piece("crops"), Piece("pants"))),
            listOf(0xB0202A, 0xD4AF37, 0x0E0E10, 0x0E6A40, 0xF4EDE2), listOf("wavyhair", "curlyhair", "longhair"), listOf("brunette", "black", "balayage"),
            lips = listOf(0xA8725C, 0x8A5040, 0xA0141E), eyes = listOf(0xC89060, 0x5A4A40, 0xC8A040), cheeks = listOf(0xC88068),
            glow = true, bronze = true, faces = listOf("Heart", "Diamond", "Model", "Sweetheart"), cups = 6..10, skin = 30..70,
            waist = -0.8f..-0.4f, hips = 0.5f..1f, butt = 0.6f..1f),
        Theme("Cottagecore",
            listOf(outfit(Piece("sundresses"), Piece("cardigans")), outfit(Piece("blouses"), Piece("maxiskirts")), outfit(Piece("overalls"))),
            listOf(0xA8B890, 0xF4EDE2, 0xE8C8A8, 0x8A6A4A, 0xC8A0B0), listOf("braids", "wavyhair", "longhair"), listOf("red", "auburn", "blonde"),
            lips = listOf(0xC88A8A, 0xD49890), eyes = listOf(0xC8A890), cheeks = listOf(0xF0A0A0),
            liner = false, freckles = true, faces = listOf("Round", "Apple", "Petal", "Oval"), cups = 3..6, skin = 1..30),
        Theme("Streetwear",
            listOf(outfit(Piece("hoodies"), Piece("joggers")), outfit(Piece("crops"), Piece("jeans"), Piece("jackets")), outfit(Piece("tshirts"), Piece("shorts"), Piece("jackets"))),
            listOf(0x151518, 0x5A5A62, 0x5A6A3A, 0xB0E040, 0xF4F4F2), listOf("wolfcuts", "buns", "ponytails", "shags"), listOf("vivid", "black", "pastel", "ombre"),
            lips = listOf(0xB98576, 0x8A5040), eyes = listOf(0x2A2A2E, 0x10706E), cheeks = listOf(0xD0A090),
            glitter = true, faces = listOf("Square", "Angular", "Oval", "Chiselled"), cups = 2..6, skin = 5..95),
        Theme("Red Carpet",
            listOf(outfit(Piece("gowns")), outfit(Piece("dresses")), outfit(Piece("jumpsuits"))),
            listOf(0x0E6A40, 0xD4AF37, 0x1E48B0, 0x0E0E10, 0x9E1B2A), listOf("updos", "wavyhair", "buns"), listOf("brunette", "black", "blonde", "auburn"),
            lips = listOf(0xA8725C, 0x9E1B2A, 0xC88A74), eyes = listOf(0xC8A040, 0x5A4A40, 0x0E6A40), cheeks = listOf(0xD89080),
            glow = true, faces = listOf("Model", "Oval", "Heart", "Classic"), cups = 4..8, skin = 1..100, waist = -0.7f..-0.3f, legs = 0.3f..0.7f),
        Theme("Y2K Sweetheart",
            listOf(outfit(Piece("halters"), Piece("miniskirts")), outfit(Piece("tubes"), Piece("jeans")), outfit(Piece("crops"), Piece("miniskirts"))),
            listOf(0xF070A0, 0xB8D8F0, 0xC0C0C8, 0xD8C8E8), listOf("ponytails", "braids", "bangs", "updos"), listOf("rosegold", "pastel", "blonde", "ombre"),
            lips = listOf(0xF070A0, 0xF0B8C8), eyes = listOf(0xD8D0F0, 0xE8B8A8), cheeks = listOf(0xF0A0B0),
            liner = false, glitter = true, gloss = true, faces = listOf("Heart", "Petal", "Round", "Sweetheart"), cups = 4..7, skin = 1..60),
        Theme("Desert Goddess",
            listOf(outfit(Piece("crops"), Piece("skirts")), outfit(Piece("jumpsuits")), outfit(Piece("halters"), Piece("maxiskirts"))),
            listOf(0xD8B890, 0xA4523A, 0x6A7A3A, 0xF4EDE2, 0xD4AF37), listOf("wavyhair", "longhair", "braids"), listOf("balayage", "auburn", "brunette"),
            lips = listOf(0xA4523A, 0xA8725C), eyes = listOf(0xC89060, 0xB4553A), cheeks = listOf(0xC88068),
            glow = true, bronze = true, faces = listOf("Diamond", "Oval", "Model", "Long"), cups = 4..7, skin = 40..85, legs = 0.2f..0.7f),
        Theme("Nordic Natural",
            listOf(outfit(Piece("sweaters"), Piece("jeans")), outfit(Piece("turtlenecks"), Piece("skirts")), outfit(Piece("cardigans"), Piece("tanks"), Piece("pants"))),
            listOf(0xF4EDE2, 0xA0A0A8, 0x1A2448, 0xC8B89A), listOf("braids", "straighthair", "longhair"), listOf("blonde", "highlights"),
            lips = listOf(0xD49890, 0xE0A0A8), eyes = listOf(0xC8A890), cheeks = listOf(0xF0B0B0),
            liner = false, gloss = true, faces = listOf("Oval", "Long", "Classic", "Rectangle"), cups = 3..6, skin = 1..12, legs = 0.3f..0.7f),
        Theme("Island Babe",
            listOf(outfit(Piece("bikinitops"), Piece("bikinibottoms")), outfit(Piece("swimsuits")), outfit(Piece("sundresses"))),
            listOf(0x10A0A0, 0xE9806E, 0xF0D040, 0xF4F4F2, 0x0E6A40), listOf("curlyhair", "coils", "braids"), listOf("black", "brunette", "highlights"),
            lips = listOf(0x8A5040, 0xA8725C, 0xE48A70), eyes = listOf(0xC8A040, 0x10706E), cheeks = listOf(0xC08068),
            liner = false, glow = true, gloss = true, faces = listOf("Round", "Heart", "Oval", "Sweetheart"), cups = 5..9, skin = 60..100,
            hips = 0.4f..0.9f, butt = 0.5f..1f),
        Theme("Sultry Noir",
            listOf(outfit(Piece("camis"), Piece("skirts")), outfit(Piece("dresses")), outfit(Piece("bodysuits"), Piece("pants"))),
            listOf(0x0E0E10, 0x4A0E1A, 0x2A2A2E, 0x6A1E2E), listOf("straighthair", "longhair", "wavyhair"), listOf("black", "brunette"),
            lips = listOf(0x5A1424, 0x6A1E2E, 0x4A0E1A), eyes = listOf(0x2A2A2E, 0x4A1E3E), cheeks = listOf(0xB08080),
            faces = listOf("Angular", "Diamond", "Model", "Heart"), cups = 5..8, skin = 1..100, waist = -0.8f..-0.4f, hips = 0.3f..0.8f),
        Theme("Pastel Dream",
            listOf(outfit(Piece("dresses")), outfit(Piece("rompers")), outfit(Piece("offshoulder"), Piece("skirts"))),
            listOf(0xD8C8E8, 0xB8E8D0, 0xF2C4CE, 0xF0E0A0, 0xB8D8F0), listOf("wavyhair", "longhair", "updos"), listOf("pastel", "rosegold"),
            lips = listOf(0xF0B8C8, 0xE0A0A8), eyes = listOf(0xD8D0F0, 0xE0C8E8), cheeks = listOf(0xF0A0B0),
            liner = false, glow = true, glitter = true, gloss = true, faces = listOf("Petal", "Heart", "Round", "Oval"), cups = 3..6, skin = 1..45),
        Theme("Sporty Chic",
            listOf(outfit(Piece("tanks"), Piece("shorts"), Piece("jackets")), outfit(Piece("tshirts"), Piece("leggings")), outfit(Piece("rompers"))),
            listOf(0xF4F4F2, 0x1A2448, 0xB0202A, 0x5A5A62), listOf("ponytails", "buns", "shorthair"), listOf("blonde", "brunette", "black", "highlights"),
            lips = listOf(0xC88A8A, 0xB98576), eyes = listOf(0xC8A890), cheeks = listOf(0xE8A090),
            liner = false, gloss = true, faces = listOf("Oval", "Square", "Rectangle", "Classic"), cups = 3..6, skin = 5..95,
            stomach = listOf("Toned", "Athletic"), legs = 0.2f..0.6f),
    )

    /** Styles per theme. */
    private const val PER_THEME = 12

    val all: List<Style> by lazy { build() }

    fun byId(id: String): Style? = all.firstOrNull { it.id == id }

    private fun build(): List<Style> {
        val out = ArrayList<Style>()
        val used = HashSet<String>()
        // Every item and face already given to a style: the next style prefers ones nobody has yet.
        val taken = HashSet<String>()
        THEMES.forEachIndexed { t, theme ->
            for (k in 0 until PER_THEME) {
                val random = java.util.Random(0x5EED_0000L + t * 1000L + k)
                val look = compose(theme, random, k, taken)
                taken += look.selection.values
                look.body.values["face.shape"]?.let { taken += "face:${it.toInt()}" }
                val hairColour = look.itemIn(Slot.HAIR_COLOR)?.name.orEmpty()
                val hairStyle = look.itemIn(Slot.HAIR_STYLE)?.name.orEmpty()
                var name = "${theme.name}: $hairColour ${hairStyle.substringAfterLast(' ').lowercase()}".trim()
                if (!used.add(name)) name = "${theme.name}: $hairColour $hairStyle".also { used += it }
                out += Style("${t}_$k", name, theme.name, look)
            }
        }
        return out
    }

    private fun compose(theme: Theme, random: java.util.Random, k: Int, taken: Set<String>): AetherLook {
        val selection = LinkedHashMap<Slot, String>()
        // Clothes: one of the theme's outfits, each piece in one of the palette's colours.
        val outfit = theme.outfits[k % theme.outfits.size]
        val accentStart = random.nextInt(theme.palette.size)
        outfit.forEachIndexed { i, piece ->
            val subtype = piece.subtypes[random.nextInt(piece.subtypes.size)]
            val colour = theme.palette[(accentStart + i) % theme.palette.size]
            pick(subtype, colour, random, taken)?.let { selection[it.slot] = it.id }
        }
        // Underwear beneath anything that is not underwear already, in the outfit's colour story.
        if (Slot.BRA !in selection && Slot.ONE_PIECE !in selection) pick("bras", theme.palette[accentStart], random)?.let { selection[Slot.BRA] = it.id }
        if (Slot.UNDERWEAR !in selection) pick("underwear", theme.palette[accentStart], random)?.let { selection[Slot.UNDERWEAR] = it.id }
        // Hair.
        fun fresh(subtype: String): Item? {
            val items = AppearanceCatalog.subtype(subtype)?.items.orEmpty()
            val pool = items.filter { it.id !in taken }.ifEmpty { items }
            return pool.getOrNull(if (pool.isEmpty()) 0 else random.nextInt(pool.size))
        }
        fresh(theme.hairStyles[random.nextInt(theme.hairStyles.size)])?.let { selection[Slot.HAIR_STYLE] = it.id }
        // A hair colour family of the theme's that still has shades no other style wears, if there is one.
        val families = theme.hairColours.filter { f -> AppearanceCatalog.subtype(f)?.items.orEmpty().any { it.id !in taken } }
            .ifEmpty { theme.hairColours }
        fresh(families[random.nextInt(families.size)])?.let { selection[Slot.HAIR_COLOR] = it.id }
        // Makeup: lips (or gloss), eyes, cheeks, lashes and mascara always; the rest as the theme says.
        fun wear(subtype: String, colours: List<Int>) {
            pick(subtype, colours[random.nextInt(colours.size)], random)?.let { selection[it.slot] = it.id }
        }
        wear(if (theme.gloss && random.nextBoolean()) "lipgloss" else "lipstick", theme.lips)
        wear("eyeshadow", theme.eyes)
        wear(if (random.nextInt(3) == 0) "creamblush" else "blush", theme.cheeks)
        wear("lashes", listOf(0x0C0C0E, 0x1C1A1A))
        wear("mascara", listOf(0x08080A, 0x241A16))
        if (theme.liner) wear("eyeliner", listOf(0x0E0E10, 0x3A2418))
        if (theme.glow) wear("highlighter", listOf(0xF0DCC0, 0xE8B8A8, 0xE8C878))
        if (theme.bronze) wear("bronzer", listOf(0xB07850, 0xA06840))
        if (theme.freckles && random.nextBoolean()) wear("freckles", listOf(0x9A6040, 0xA87850))
        if (theme.glitter && random.nextBoolean()) wear("glitter", listOf(0xE0E4EC, 0xD8D0F0, 0xF0B8C8))
        return AetherLook(selection, body(theme, random, taken))
    }

    private fun body(theme: Theme, random: java.util.Random, taken: Set<String>): BodyShape {
        fun within(r: ClosedFloatingPointRange<Float>) = r.start + random.nextFloat() * (r.endInclusive - r.start)
        fun pickIn(r: IntRange) = r.first + random.nextInt(r.last - r.first + 1)
        val values = HashMap<String, Float>()
        val faces = BodyCatalog.FACES.options.withIndex().filter { (i, name) ->
            i > 0 && theme.faces.any { "$it Face" in name } && !name.startsWith("Bold")
        }.map { it.index }.let { all -> all.filter { "face:$it" !in taken }.ifEmpty { all } }
        if (faces.isNotEmpty()) values["face.shape"] = faces[random.nextInt(faces.size)].toFloat()
        // Features from the gentler variants (plain, Soft, Subtle, Defined): a face, not a caricature.
        fun feature(id: String, variants: List<Int>) {
            val variant = variants[random.nextInt(variants.size)]
            values[id] = (1 + variant * 10 + random.nextInt(10)).toFloat()
        }
        feature("head.eyeShape", listOf(0, 1, 8, 9))
        feature("head.noseShape", listOf(0, 1, 8))
        feature("head.lipShape", listOf(0, 1, 7, 8))
        values["head.lipSize"] = within(0f..0.5f)
        values["face.cheekFullness"] = within(-0.3f..0.3f)
        values["face.jawDefinition"] = within(0f..0.5f)
        values["chest.cup"] = pickIn(theme.cups).coerceIn(1, BodyCatalog.CUPS.size - 1).toFloat()
        values["chest.breastLift"] = within(0f..0.5f)
        values["abs.waist"] = within(theme.waist)
        values["abs.type"] = BodyCatalog.STOMACH_TYPES.indexOf(theme.stomach[random.nextInt(theme.stomach.size)]).coerceAtLeast(0).toFloat()
        values["hips.width"] = within(theme.hips)
        values["hips.buttSize"] = within(theme.butt)
        values["legs.length"] = within(theme.legs)
        values["skin.colour"] = pickIn(theme.skin).coerceIn(1, 100).toFloat()
        return BodyShape(values)
    }

    /** One of the items of [subtype] closest in colour to [colour], chosen among the nearest few. */
    private fun pick(subtype: String, colour: Int, random: java.util.Random, taken: Set<String> = emptySet()): Item? {
        val all = AppearanceCatalog.subtype(subtype)?.items ?: return null
        val items = all.filter { it.id !in taken }.ifEmpty { all }
        if (items.isEmpty()) return null
        val target = Rgb.hex(colour)
        fun d(a: Rgb) = sqrt((a.r - target.r) * (a.r - target.r) + (a.g - target.g) * (a.g - target.g) + (a.b - target.b) * (a.b - target.b))
        val nearest = items.sortedBy { d(it.swatch) }.take(5)
        return nearest[random.nextInt(nearest.size)]
    }

    /** How many styles there are, by theme (for the wardrobe's subtitle). */
    val themeCount: Int get() = THEMES.size
}
