package com.prism.launcher.aether.look

/**
 * How Aether -- and the city around her -- is drawn: photographic, anime, cartoon, comic, painted, sketched, retro
 * pixels... a hundred styles in twenty families.
 *
 * A style does not swap her model; it changes how light, colour and line are drawn on the same scan, clothes and hair,
 * the way an animation studio's look development does:
 *
 *  * **light** -- continuous, physically based light, or [Style.bands] of flat cel shading with a [Style.bandSoftness]
 *    edge, a hard toon highlight instead of a glossy lobe, and a coloured rim light;
 *  * **detail** -- how much of the scan's photographed texture and surface relief survives ([Style.detail] 1 is every
 *    pore, 0 flat local colour, the way a cel or a cartoon paints skin);
 *  * **line** -- an ink outline drawn round her silhouette and every fold ([Style.outline] metres wide);
 *  * **the picture** -- saturation, contrast, tint, posterised colour, monochrome, pencil hatching, ordered dithering,
 *    film grain;
 *  * **proportion** -- [Style.eyeScale]: anime and cartoon eyes are larger;
 *  * **the world** -- [Style.city]: the procedurally generated city she stands in takes the style's palette, time of day
 *    and weather (and every drawing parameter above, since it is drawn by the same shading).
 *
 * Styles are data: the renderer uploads [uniforms] to every program.
 */
object RealismStyles {

    /** Her surroundings: the city's palette, sky, time of day and atmosphere. */
    enum class City(
        val walls: IntArray, val trim: Int, val street: Int, val pavement: Int, val windowLit: Int, val windowDark: Int,
        val skyTop: Int, val skyHorizon: Int, val fog: Float, val night: Float, val height: Float, val neon: Float,
    ) {
        MODERN(intArrayOf(0xB8B2A8, 0xD8D2C6, 0x8E8A84, 0xC2A48A, 0x6E7A86, 0xE6E0D4), 0x5A5650, 0x3A3A3C, 0x9A968E, 0xFFE7B0, 0x2A3644, 0x6E9CCB, 0xDCE6EE, 0.012f, 0f, 1f, 0f),
        GOLDEN(intArrayOf(0xC8A882, 0xE2C8A0, 0xA88A6C, 0xD8B48C, 0x8C7258, 0xF0DCC0), 0x6A5440, 0x403630, 0xB09878, 0xFFD890, 0x3A3028, 0x7090B8, 0xF4C890, 0.016f, 0.15f, 1f, 0f),
        OVERCAST(intArrayOf(0x9A9C9E, 0xB4B6B6, 0x7C7E80, 0xA8A49C, 0x6A7074, 0xC8CACA), 0x4A4C4E, 0x34363A, 0x8A8C8E, 0xF0E8D8, 0x2C3238, 0x9AA4AE, 0xC8CED2, 0.03f, 0.05f, 0.9f, 0f),
        NIGHT(intArrayOf(0x4A4E58, 0x5A5E68, 0x3C4048, 0x6A6458, 0x2E3440, 0x707680), 0x2A2C32, 0x1C1E22, 0x3A3C40, 0xFFD27A, 0x10141C, 0x0A1024, 0x24304A, 0.02f, 1f, 1.1f, 0.15f),
        NEON(intArrayOf(0x2A2438, 0x3A3050, 0x1E2030, 0x40304A, 0x24283A, 0x504064), 0x18162A, 0x141420, 0x2A2838, 0xFF4FD8, 0x0C0C18, 0x120A2A, 0x6A2A7A, 0.025f, 1f, 1.5f, 1f),
        PASTEL(intArrayOf(0xF4C6D0, 0xC8E4F0, 0xF8E6B8, 0xD4C8F0, 0xC8F0D8, 0xFFFFFF), 0xE8A8B8, 0xB8B0C0, 0xF0E8EC, 0xFFF4C8, 0x9AB0D0, 0x9CD4F4, 0xFCE8F0, 0.01f, 0f, 0.8f, 0f),
        MONO(intArrayOf(0x8A8A8A, 0xB0B0B0, 0x606060, 0x9C9C9C, 0x787878, 0xCACACA), 0x404040, 0x2A2A2A, 0x7A7A7A, 0xF0F0F0, 0x202020, 0x707070, 0xC0C0C0, 0.03f, 0.3f, 1.1f, 0f),
        GOTHIC(intArrayOf(0x4A4448, 0x5C5458, 0x3A3436, 0x625A5C, 0x48424A, 0x6E6668), 0x2A2426, 0x201C1E, 0x3E3A3C, 0xFFB060, 0x141014, 0x1A1424, 0x6A5A6A, 0.04f, 0.8f, 1.3f, 0f),
        FANTASY(intArrayOf(0xE8DCC0, 0xC8B898, 0xD8C8E0, 0xB8D0B0, 0xF0E0C8, 0xD0B8A0), 0x7A5A8A, 0x8A7A6A, 0xC8B8A0, 0xFFE8A0, 0x5A4A6A, 0x8AB4E8, 0xF8E0F0, 0.02f, 0.1f, 1.2f, 0.1f),
        SCIFI(intArrayOf(0xD8DEE6, 0xB8C4D0, 0xE8ECF0, 0x9AA8B8, 0xC8D4E0, 0xF4F8FC), 0x3A5A7A, 0x2A3038, 0xA8B4C0, 0x7AE8FF, 0x1A2838, 0x3A6AA0, 0xCFE4F4, 0.015f, 0.2f, 1.8f, 0.5f),
        RETRO(intArrayOf(0xC07850, 0xD8A060, 0x8A9A5A, 0x6A8AA0, 0xB8604A, 0xE8C890), 0x4A3A2A, 0x3A3430, 0xA0907A, 0xFFE070, 0x2A2420, 0x4A8AC8, 0xF0D8A0, 0.01f, 0f, 0.9f, 0f),
        PAPER(intArrayOf(0xEAE4D6, 0xDCD4C2, 0xF2ECDE, 0xD2CAB6, 0xE4DCCA, 0xF8F2E6), 0x8A8274, 0xBCB4A2, 0xE0D8C6, 0xF8F0DC, 0x9A9282, 0xE4DECE, 0xF4EEE0, 0.01f, 0f, 1f, 0f),
        SUNSET(intArrayOf(0xC08A7A, 0xD8A890, 0x9A7A80, 0xE0B8A0, 0x8A6A78, 0xF0C8B0), 0x5A3A44, 0x3A2A30, 0xA08078, 0xFFC878, 0x2A1E28, 0x3A3A7A, 0xF89860, 0.02f, 0.45f, 1f, 0.1f),
        DESERT(intArrayOf(0xD8B890, 0xE8CCA0, 0xC09870, 0xF0DCB8, 0xB89068, 0xE0C098), 0x8A6A4A, 0x9A8060, 0xD0B890, 0xFFE8B8, 0x5A4430, 0x6AA0D8, 0xF0DCC0, 0.02f, 0f, 0.7f, 0f),
        INK(intArrayOf(0xF4F0E8, 0xE8E4DC, 0xFFFFFF, 0xDCD8D0, 0xF0ECE4, 0xFAF8F4), 0x202020, 0xD8D4CC, 0xEEEAE2, 0xFFFFFF, 0x303030, 0xF8F6F0, 0xFFFFFF, 0.005f, 0f, 1f, 0f),
    }

    class Style(
        val id: String,
        val name: String,
        val family: String,
        val blurb: String,
        val bands: Float = 0f,
        val bandSoftness: Float = 0.08f,
        val toonSpecular: Float = 0f,
        val detail: Float = 1f,
        val specular: Float = 1f,
        val outline: Float = 0f,
        val outlineColour: Int = 0x1E1616,
        val rim: Float = 0f,
        val rimColour: Int = 0xFFFFFF,
        val saturation: Float = 1f,
        val contrast: Float = 1f,
        val brightness: Float = 1f,
        val tint: Int = 0xFFFFFF,
        val tintAmount: Float = 0f,
        val posterize: Float = 0f,
        val monochrome: Float = 0f,
        val hatching: Float = 0f,
        val dither: Float = 0f,
        val grain: Float = 0f,
        val eyeScale: Float = 1f,
        val city: City = City.MODERN,
    )

    const val DEFAULT_ID = "realistic_photoreal"

    /** Floats [uniforms] returns, in the order the shaders read them (see AetherScanShaders.STYLE). */
    const val UNIFORM_FLOATS = 28

    private fun s(family: String, name: String, blurb: String, make: (String, String, String, String) -> Style): Style {
        val id = (family + "_" + name).lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
        return make(id, name, family, blurb)
    }

    // Family presets: the parameters every member shares, each member then varies them.
    private fun realistic(name: String, blurb: String, sat: Float = 1f, con: Float = 1f, br: Float = 1f, tint: Int = 0xFFFFFF, ta: Float = 0f, grain: Float = 0f, city: City = City.MODERN) =
        s("Realistic", name, blurb) { i, n, f, b -> Style(i, n, f, b, saturation = sat, contrast = con, brightness = br, tint = tint, tintAmount = ta, grain = grain, city = city) }

    private fun anime(family: String, name: String, blurb: String, bands: Float = 2f, soft: Float = 0.06f, outline: Float = 0.0012f, ink: Int = 0x2A1A1E,
                      sat: Float = 1.15f, rim: Float = 0.25f, eye: Float = 1.38f, detail: Float = 0.12f, tint: Int = 0xFFFFFF, ta: Float = 0f,
                      mono: Float = 0f, hatch: Float = 0f, grain: Float = 0f, city: City = City.MODERN, br: Float = 1.05f, con: Float = 1.05f) =
        s(family, name, blurb) { i, n, f, b ->
            Style(i, n, f, b, bands = bands, bandSoftness = soft, toonSpecular = 0.8f, detail = detail, specular = 0.15f, outline = outline, outlineColour = ink,
                rim = rim, saturation = sat, contrast = con, brightness = br, tint = tint, tintAmount = ta, monochrome = mono, hatching = hatch, grain = grain,
                eyeScale = eye, city = city)
        }

    private fun toon(family: String, name: String, blurb: String, bands: Float = 3f, soft: Float = 0.05f, outline: Float = 0.0022f, ink: Int = 0x141010,
                     sat: Float = 1.3f, detail: Float = 0f, eye: Float = 1.25f, poster: Float = 0f, rim: Float = 0.1f, city: City = City.RETRO,
                     tint: Int = 0xFFFFFF, ta: Float = 0f, con: Float = 1.1f, spec: Float = 0.6f) =
        s(family, name, blurb) { i, n, f, b ->
            Style(i, n, f, b, bands = bands, bandSoftness = soft, toonSpecular = spec, detail = detail, specular = 0f, outline = outline, outlineColour = ink,
                rim = rim, saturation = sat, contrast = con, posterize = poster, eyeScale = eye, tint = tint, tintAmount = ta, city = city)
        }

    private fun picture(family: String, name: String, blurb: String, bands: Float = 0f, soft: Float = 0.3f, detail: Float = 0.6f, outline: Float = 0f,
                        ink: Int = 0x202020, sat: Float = 1f, con: Float = 1f, br: Float = 1f, tint: Int = 0xFFFFFF, ta: Float = 0f, poster: Float = 0f,
                        mono: Float = 0f, hatch: Float = 0f, dither: Float = 0f, grain: Float = 0f, spec: Float = 0.5f, rim: Float = 0f,
                        rimColour: Int = 0xFFFFFF, eye: Float = 1f, city: City = City.MODERN) =
        s(family, name, blurb) { i, n, f, b ->
            Style(i, n, f, b, bands = bands, bandSoftness = soft, detail = detail, specular = spec, outline = outline, outlineColour = ink, saturation = sat,
                contrast = con, brightness = br, tint = tint, tintAmount = ta, posterize = poster, monochrome = mono, hatching = hatch, dither = dither,
                grain = grain, rim = rim, rimColour = rimColour, eyeScale = eye, city = city)
        }

    val all: List<Style> = listOf(
        // ── Realistic ──
        realistic("Photoreal", "Her scan as photographed: every pore, true light"),
        realistic("Cinematic", "A graded film look: deeper contrast, cooler shadows", sat = 0.95f, con = 1.15f, tint = 0xCFE0F0, ta = 0.12f, grain = 0.03f),
        realistic("Golden Hour", "Low warm sun over the city", sat = 1.08f, br = 1.05f, tint = 0xFFD8A8, ta = 0.18f, city = City.GOLDEN),
        realistic("Overcast", "Soft grey daylight, no hard shadows", sat = 0.9f, con = 0.92f, city = City.OVERCAST),
        realistic("City Night", "Streetlights and lit windows after dark", sat = 0.95f, con = 1.1f, br = 0.95f, tint = 0xB8C8FF, ta = 0.1f, grain = 0.04f, city = City.NIGHT),
        // ── Stylised realism ──
        picture("Stylised Realism", "AAA Game", "A modern game character: real materials, a touch idealised", detail = 0.8f, sat = 1.08f, con = 1.08f, rim = 0.15f, spec = 1f),
        picture("Stylised Realism", "Painted Realism", "Real forms, brushed surfaces", detail = 0.45f, soft = 0.5f, bands = 4f, sat = 1.05f, grain = 0.05f, spec = 0.6f, city = City.GOLDEN),
        picture("Stylised Realism", "Porcelain Doll", "Flawless, softly glowing skin", detail = 0.25f, br = 1.08f, con = 0.95f, sat = 0.95f, spec = 0.8f, eye = 1.1f, city = City.PASTEL),
        picture("Stylised Realism", "Hyper Gloss", "Wet-look highlights and saturated colour", detail = 0.7f, sat = 1.2f, con = 1.12f, spec = 1f, rim = 0.3f, city = City.SCIFI),
        picture("Stylised Realism", "Soft Focus", "Dreamy, low-contrast portrait", detail = 0.55f, con = 0.85f, br = 1.08f, tint = 0xFFE8F0, ta = 0.12f, spec = 0.4f, city = City.PASTEL),
        // ── Anime ──
        anime("Anime", "Cel Anime", "Two-tone cel shading and clean ink lines"),
        anime("Anime", "Shoujo Pastel", "Soft pastel cel shading, sparkling eyes", soft = 0.15f, sat = 0.95f, br = 1.12f, eye = 1.45f, tint = 0xFFE4F0, ta = 0.15f, ink = 0x6A4050, city = City.PASTEL),
        anime("Anime", "Shounen Bold", "Hard shadows, thick lines, punchy colour", soft = 0.02f, outline = 0.0018f, sat = 1.3f, con = 1.15f, eye = 1.3f),
        anime("Anime", "Pastoral Film", "Hand-painted anime film: warm, soft, airy", bands = 3f, soft = 0.25f, sat = 1.05f, detail = 0.2f, outline = 0.0009f, ink = 0x4A3A30, tint = 0xFFF0D0, ta = 0.1f, city = City.FANTASY),
        anime("Anime", "Retro 90s Anime", "Analogue cels: muted colour, grain, sunset sky", sat = 0.9f, grain = 0.08f, tint = 0xF0D0C0, ta = 0.15f, city = City.SUNSET),
        // ── Anime styles ──
        anime("Anime Styles", "Gacha 3D", "Glossy 3D anime: soft bands, bright rim", bands = 3f, soft = 0.18f, rim = 0.5f, sat = 1.2f, detail = 0.2f, outline = 0.0008f, city = City.SCIFI),
        anime("Anime Styles", "Visual Novel", "Clean, bright, lightly lined", soft = 0.12f, outline = 0.0008f, br = 1.1f, sat = 1.05f, city = City.PASTEL),
        anime("Anime Styles", "Manga Ink", "Black-and-white manga: screentone hatching", mono = 1f, hatch = 0.6f, outline = 0.0016f, ink = 0x000000, sat = 0f, city = City.INK),
        anime("Anime Styles", "Light Novel Cover", "Luminous painted anime illustration", bands = 3f, soft = 0.3f, rim = 0.6f, br = 1.1f, sat = 1.15f, detail = 0.25f, outline = 0.0007f, city = City.GOLDEN),
        anime("Anime Styles", "Cyber Anime", "Neon-lit anime night", rim = 0.8f, sat = 1.25f, tint = 0xD0B0FF, ta = 0.18f, city = City.NEON),
        // ── Cartoon ──
        toon("Cartoon", "Saturday Morning", "Bright, bold, three-tone cartoon"),
        toon("Cartoon", "Bold Toon", "Thick lines, two flat tones", bands = 2f, outline = 0.003f, sat = 1.4f),
        toon("Cartoon", "Modern Flat", "Flat colour, thin lines, graphic", bands = 2f, outline = 0.0012f, sat = 1.15f, spec = 0f, city = City.PASTEL),
        toon("Cartoon", "Pastel Cartoon", "Soft colours and gentle lines", soft = 0.2f, outline = 0.0015f, ink = 0x5A4A5A, sat = 0.95f, city = City.PASTEL),
        toon("Cartoon", "Sitcom Cartoon", "Simple flat shading, strong outlines", bands = 1f, outline = 0.0025f, sat = 1.35f, eye = 1.15f, city = City.MODERN),
        // ── Animated film ──
        picture("Animated Film", "Feature Animation", "A 3D animated feature: soft forms, rich light", bands = 0f, detail = 0.15f, sat = 1.2f, con = 1.05f, rim = 0.35f, spec = 0.7f, eye = 1.22f, city = City.GOLDEN),
        picture("Animated Film", "Claymation", "Plasticine: matte, fingerprinted, warm", detail = 0.35f, bands = 5f, soft = 0.6f, sat = 1.15f, spec = 0.15f, grain = 0.06f, eye = 1.15f, city = City.RETRO),
        picture("Animated Film", "Plastic Toy", "Shiny moulded plastic", detail = 0f, sat = 1.3f, spec = 1f, rim = 0.4f, eye = 1.2f, city = City.PASTEL),
        picture("Animated Film", "Vinyl Figure", "A collectible figure: smooth and satin", detail = 0.05f, sat = 1.1f, con = 1.05f, spec = 0.6f, bands = 4f, soft = 0.7f, eye = 1.3f, city = City.SCIFI),
        picture("Animated Film", "Storybook 3D", "Warm picture-book animation", detail = 0.2f, sat = 1.1f, tint = 0xFFE8C8, ta = 0.15f, rim = 0.3f, spec = 0.5f, eye = 1.2f, city = City.FANTASY),
        // ── Comic ──
        picture("Comic", "American Comic", "Inked lines and flat comic colour", bands = 3f, soft = 0.03f, detail = 0.1f, outline = 0.0022f, ink = 0x000000, sat = 1.3f, con = 1.2f, poster = 6f, spec = 0.2f, city = City.RETRO),
        picture("Comic", "Pop Art", "Halftone dots and loud primaries", bands = 2f, soft = 0.02f, detail = 0f, outline = 0.0025f, ink = 0x000000, sat = 1.6f, con = 1.3f, poster = 4f, dither = 0.6f, city = City.RETRO),
        picture("Comic", "Graphic Novel Noir", "Heavy blacks, one colour", bands = 2f, soft = 0.02f, detail = 0.2f, outline = 0.002f, ink = 0x000000, sat = 0.2f, con = 1.5f, tint = 0xC02828, ta = 0.12f, city = City.NIGHT),
        picture("Comic", "Retro Halftone", "Yellowed newsprint with printed dots", bands = 3f, soft = 0.05f, detail = 0.1f, outline = 0.0018f, ink = 0x2A2020, sat = 0.8f, tint = 0xF0E0B0, ta = 0.25f, dither = 0.5f, city = City.PAPER),
        picture("Comic", "Superhero Inks", "Dramatic rim light and hard inks", bands = 3f, soft = 0.03f, detail = 0.15f, outline = 0.0024f, ink = 0x000010, sat = 1.25f, con = 1.25f, rim = 0.6f, rimColour = 0x9AD0FF, city = City.NIGHT),
        // ── Painterly ──
        picture("Painterly", "Oil Painting", "Thick, warm oil paint", bands = 5f, soft = 0.5f, detail = 0.3f, sat = 1.1f, con = 1.05f, tint = 0xF8E0C0, ta = 0.12f, grain = 0.12f, spec = 0.4f, city = City.GOLDEN),
        picture("Painterly", "Watercolour", "Washes of colour on white paper", bands = 3f, soft = 0.6f, detail = 0.15f, sat = 0.85f, br = 1.15f, con = 0.85f, grain = 0.15f, spec = 0f, city = City.PAPER),
        picture("Painterly", "Gouache", "Opaque matte colour, flat and bright", bands = 4f, soft = 0.25f, detail = 0.1f, sat = 1.15f, poster = 8f, grain = 0.08f, spec = 0f, city = City.FANTASY),
        picture("Painterly", "Impressionist", "Broken colour and dappled light", bands = 5f, soft = 0.6f, detail = 0.2f, sat = 1.2f, br = 1.05f, grain = 0.25f, dither = 0.2f, spec = 0.2f, city = City.GOLDEN),
        picture("Painterly", "Pastel Chalk", "Soft chalk on toned paper", bands = 4f, soft = 0.5f, detail = 0.1f, sat = 0.8f, br = 1.1f, con = 0.85f, grain = 0.3f, spec = 0f, city = City.PASTEL),
        // ── Sketch ──
        picture("Sketch", "Pencil Sketch", "Graphite lines and hatching", detail = 0.2f, outline = 0.0012f, ink = 0x3A3A3A, mono = 1f, hatch = 1f, br = 1.2f, grain = 0.2f, spec = 0f, city = City.INK),
        picture("Sketch", "Charcoal", "Smudged, dark charcoal", detail = 0.2f, outline = 0.0018f, ink = 0x101010, mono = 1f, hatch = 0.7f, con = 1.3f, grain = 0.35f, spec = 0f, city = City.PAPER),
        picture("Sketch", "Ink Hatching", "Pen-and-ink cross-hatching", bands = 3f, soft = 0.02f, detail = 0f, outline = 0.0014f, ink = 0x000000, mono = 1f, hatch = 1f, con = 1.4f, br = 1.2f, spec = 0f, city = City.INK),
        picture("Sketch", "Blueprint", "White lines on drafting blue", detail = 0f, outline = 0.0012f, ink = 0xFFFFFF, mono = 1f, hatch = 0.5f, tint = 0x2050A0, ta = 0.85f, br = 1.1f, spec = 0f, city = City.INK),
        picture("Sketch", "Ballpoint", "Blue biro doodle", detail = 0.1f, outline = 0.0012f, ink = 0x1A2A8A, mono = 1f, hatch = 0.9f, tint = 0x3040B0, ta = 0.35f, br = 1.2f, spec = 0f, city = City.INK),
        // ── Retro digital ──
        picture("Retro Digital", "8-Bit", "A tiny palette and hard dithering", bands = 2f, soft = 0f, detail = 0f, poster = 3f, dither = 1f, sat = 1.3f, spec = 0f, city = City.RETRO),
        picture("Retro Digital", "16-Bit", "Console-era colour and dithered shading", bands = 3f, soft = 0f, detail = 0.1f, poster = 5f, dither = 0.7f, sat = 1.25f, spec = 0.2f, city = City.RETRO),
        picture("Retro Digital", "PS1 Low-Fi", "Wobbly early-3D: low colour, crunchy", detail = 0.4f, poster = 10f, dither = 0.5f, sat = 1.1f, spec = 0.2f, grain = 0.05f, city = City.OVERCAST),
        picture("Retro Digital", "VHS", "Bleeding colour and tape noise", detail = 0.5f, sat = 1.25f, con = 0.9f, tint = 0xE0C8FF, ta = 0.12f, grain = 0.35f, city = City.NIGHT),
        picture("Retro Digital", "CRT Arcade", "Glowing phosphor colour", bands = 3f, soft = 0.1f, detail = 0.2f, poster = 6f, dither = 0.3f, sat = 1.4f, con = 1.2f, grain = 0.1f, city = City.NEON),
        // ── Neon ──
        picture("Neon", "Synthwave", "Magenta and cyan under a purple sky", bands = 3f, soft = 0.2f, detail = 0.3f, sat = 1.3f, rim = 0.9f, rimColour = 0x40E0FF, tint = 0xFF60C0, ta = 0.15f, city = City.NEON),
        picture("Neon", "Cyberpunk", "Wet neon streets and hard contrast", detail = 0.7f, sat = 1.2f, con = 1.2f, rim = 0.7f, rimColour = 0xFF3090, tint = 0x60A0FF, ta = 0.12f, grain = 0.05f, city = City.NEON),
        picture("Neon", "Vaporwave", "Pastel pink and teal haze", bands = 3f, soft = 0.3f, detail = 0.3f, sat = 1.1f, br = 1.08f, tint = 0xFF9ED8, ta = 0.2f, rim = 0.5f, rimColour = 0x70FFF0, city = City.PASTEL),
        picture("Neon", "Grid Glow", "Glowing edge lines in the dark", detail = 0f, outline = 0.0015f, ink = 0x30E8FF, bands = 2f, soft = 0.1f, br = 0.7f, sat = 1.3f, rim = 1f, rimColour = 0x30E8FF, city = City.NEON),
        picture("Neon", "Blacklight", "Ultraviolet fluorescence", detail = 0.2f, sat = 1.6f, br = 0.85f, tint = 0x7A30FF, ta = 0.3f, rim = 0.8f, rimColour = 0xC0FF40, city = City.NEON),
        // ── Noir & monochrome ──
        picture("Noir & Mono", "Film Noir", "Black and white, hard light, deep shadow", detail = 0.8f, mono = 1f, con = 1.45f, grain = 0.12f, city = City.NIGHT),
        picture("Noir & Mono", "Sepia", "An old brown-toned photograph", detail = 0.8f, mono = 1f, tint = 0xC09060, ta = 0.45f, con = 1.05f, grain = 0.1f, city = City.MONO),
        picture("Noir & Mono", "High-Key Mono", "Bright, airy black and white", detail = 0.7f, mono = 1f, br = 1.2f, con = 0.85f, city = City.OVERCAST),
        picture("Noir & Mono", "Silver Screen", "Glamorous studio black and white", detail = 0.6f, mono = 1f, con = 1.2f, rim = 0.5f, grain = 0.06f, city = City.MONO),
        picture("Noir & Mono", "Infrared", "False-colour infrared photograph", detail = 0.8f, sat = 1.3f, tint = 0xFF70A0, ta = 0.4f, con = 1.15f, city = City.DESERT),
        // ── Pastel & kawaii ──
        anime("Kawaii", "Kawaii Pastel", "Candy colours and big sparkly eyes", soft = 0.2f, sat = 1f, br = 1.15f, eye = 1.5f, ink = 0x8A5A70, tint = 0xFFD8EC, ta = 0.2f, city = City.PASTEL),
        anime("Kawaii", "Cotton Candy", "Pink and blue, soft as fluff", bands = 3f, soft = 0.35f, sat = 0.95f, br = 1.15f, eye = 1.4f, ink = 0x9A70A0, tint = 0xE8D8FF, ta = 0.2f, city = City.PASTEL),
        picture("Kawaii", "Dreamy Haze", "A soft glowing haze", detail = 0.4f, con = 0.8f, br = 1.15f, sat = 0.9f, tint = 0xFFE0F4, ta = 0.2f, rim = 0.6f, rimColour = 0xFFE8F8, city = City.PASTEL),
        toon("Kawaii", "Bubblegum", "Glossy bubblegum cartoon", bands = 2f, soft = 0.15f, outline = 0.0018f, ink = 0xA04080, sat = 1.35f, eye = 1.4f, city = City.PASTEL, spec = 1f),
        anime("Kawaii", "Sticker Art", "Thick white-edged sticker look", bands = 2f, outline = 0.0035f, ink = 0xFFFFFF, sat = 1.25f, eye = 1.45f, city = City.PASTEL),
        // ── Dark ──
        picture("Dark", "Gothic", "Candlelit stone and deep reds", detail = 0.8f, sat = 0.85f, con = 1.2f, br = 0.9f, tint = 0x8A3040, ta = 0.12f, rim = 0.3f, city = City.GOTHIC),
        picture("Dark", "Horror Grain", "Grimy, desaturated, unsettling", detail = 1f, sat = 0.55f, con = 1.25f, br = 0.85f, tint = 0x90A080, ta = 0.15f, grain = 0.3f, city = City.GOTHIC),
        picture("Dark", "Moonlit", "Cold blue moonlight", detail = 0.8f, sat = 0.7f, con = 1.1f, br = 0.85f, tint = 0x7090D0, ta = 0.3f, rim = 0.5f, rimColour = 0xA0C0FF, city = City.NIGHT),
        picture("Dark", "Blood Moon", "Red light and black shadows", detail = 0.7f, sat = 1.1f, con = 1.3f, br = 0.85f, tint = 0xD02020, ta = 0.3f, rim = 0.6f, rimColour = 0xFF4030, city = City.GOTHIC),
        picture("Dark", "Ashen", "Grey ash and dying light", detail = 0.8f, sat = 0.35f, con = 1.05f, tint = 0xA09890, ta = 0.2f, grain = 0.15f, city = City.OVERCAST),
        // ── Fantasy ──
        picture("Fantasy", "Fairy Tale", "Storybook glow and warm colour", bands = 4f, soft = 0.4f, detail = 0.3f, sat = 1.15f, br = 1.08f, rim = 0.5f, rimColour = 0xFFF0C0, eye = 1.12f, city = City.FANTASY),
        picture("Fantasy", "Ethereal", "Luminous and otherworldly", detail = 0.4f, con = 0.85f, br = 1.15f, tint = 0xE0E8FF, ta = 0.2f, rim = 1f, rimColour = 0xD0E8FF, city = City.FANTASY),
        picture("Fantasy", "Enchanted", "Emerald light and magic", detail = 0.6f, sat = 1.15f, tint = 0x80E0A0, ta = 0.18f, rim = 0.6f, rimColour = 0xA0FFC0, city = City.FANTASY),
        picture("Fantasy", "Dragon Gold", "Burnished gold and firelight", detail = 0.7f, sat = 1.15f, con = 1.15f, tint = 0xFFB040, ta = 0.22f, rim = 0.6f, rimColour = 0xFFC060, city = City.DESERT),
        picture("Fantasy", "Frost", "Icy blue and white", detail = 0.6f, sat = 0.8f, br = 1.1f, tint = 0xB0E0FF, ta = 0.28f, rim = 0.7f, rimColour = 0xE0F4FF, city = City.SCIFI),
        // ── Sci-fi ──
        picture("Sci-Fi", "Holographic", "Translucent cyan hologram", detail = 0.2f, mono = 1f, tint = 0x40E0FF, ta = 0.7f, br = 1.2f, rim = 1f, rimColour = 0x80F8FF, dither = 0.3f, city = City.SCIFI),
        picture("Sci-Fi", "Chrome Future", "Polished chrome and white light", detail = 0.5f, sat = 0.8f, con = 1.15f, spec = 1f, rim = 0.8f, city = City.SCIFI),
        picture("Sci-Fi", "Mars Dust", "Rust-orange haze", detail = 0.8f, sat = 0.9f, tint = 0xE07040, ta = 0.25f, grain = 0.08f, city = City.DESERT),
        picture("Sci-Fi", "Deep Space", "Cold dark and a single key light", detail = 0.8f, sat = 0.9f, con = 1.3f, br = 0.85f, tint = 0x6080C0, ta = 0.15f, rim = 0.5f, city = City.NIGHT),
        picture("Sci-Fi", "Clean Lab", "Clinical white and soft light", detail = 0.6f, sat = 0.85f, br = 1.12f, con = 0.95f, city = City.SCIFI),
        // ── Minimal ──
        toon("Minimal", "Flat Vector", "Two flat tones, no lines", bands = 1f, outline = 0f, sat = 1.1f, eye = 1.1f, city = City.PASTEL, spec = 0f),
        toon("Minimal", "Low-Poly Flat", "Faceted flat shading", bands = 4f, soft = 0f, outline = 0f, sat = 1.05f, poster = 6f, eye = 1f, city = City.DESERT, spec = 0f),
        picture("Minimal", "Paper Cutout", "Layered paper shapes", bands = 2f, soft = 0f, detail = 0f, outline = 0.0015f, ink = 0x8A8070, sat = 0.95f, poster = 5f, grain = 0.2f, spec = 0f, city = City.PAPER),
        picture("Minimal", "Monochrome Minimal", "One colour, many tones", bands = 3f, soft = 0.1f, detail = 0f, mono = 1f, tint = 0x3060A0, ta = 0.6f, spec = 0f, city = City.INK),
        picture("Minimal", "Bauhaus", "Primary colours and hard geometry", bands = 2f, soft = 0f, detail = 0f, outline = 0.0018f, ink = 0x101010, sat = 1.5f, poster = 3f, spec = 0f, city = City.RETRO),
        // ── Cel game ──
        toon("Cel Game", "Cel Adventure", "An open-world cel-shaded adventure", bands = 2f, soft = 0.08f, outline = 0.0014f, ink = 0x2A2020, sat = 1.2f, detail = 0.15f, eye = 1.2f, city = City.FANTASY),
        toon("Cel Game", "Toon Shooter", "Chunky shapes, bright team colours", bands = 3f, outline = 0.002f, sat = 1.35f, rim = 0.4f, eye = 1.15f, city = City.MODERN),
        toon("Cel Game", "Sketchy Cel", "Cel shading with a hand-drawn edge", bands = 2f, soft = 0.1f, outline = 0.0018f, ink = 0x3A3030, sat = 1.1f, detail = 0.2f, city = City.PAPER),
        toon("Cel Game", "Ink Wash Cel", "Brush ink over muted colour", bands = 3f, soft = 0.2f, outline = 0.0022f, ink = 0x101820, sat = 0.75f, detail = 0.1f, city = City.OVERCAST),
        toon("Cel Game", "Bright Platformer", "Primary-coloured platform game", bands = 2f, outline = 0.0015f, sat = 1.5f, eye = 1.35f, city = City.PASTEL, spec = 1f),
        // ── Vintage photo ──
        realistic("Polaroid", "Faded instant film, warm whites", sat = 0.85f, con = 0.9f, br = 1.08f, tint = 0xFFE8C0, ta = 0.18f, grain = 0.08f, city = City.GOLDEN).let { rename(it, "Vintage Photo") },
        realistic("Kodachrome", "Saturated 1950s slide film", sat = 1.25f, con = 1.12f, tint = 0xFFE0B8, ta = 0.08f, grain = 0.06f, city = City.RETRO).let { rename(it, "Vintage Photo") },
        picture("Vintage Photo", "Daguerreotype", "Silvered 1840s plate", detail = 0.8f, mono = 1f, tint = 0xB0A890, ta = 0.35f, con = 1.2f, grain = 0.25f, city = City.MONO),
        realistic("Lomo", "Crushed blacks and colour shifts", sat = 1.3f, con = 1.25f, tint = 0xC0FFD0, ta = 0.12f, grain = 0.1f, city = City.SUNSET).let { rename(it, "Vintage Photo") },
        realistic("Faded 70s", "Washed-out orange and brown", sat = 0.8f, con = 0.88f, br = 1.05f, tint = 0xF0C080, ta = 0.25f, grain = 0.12f, city = City.RETRO).let { rename(it, "Vintage Photo") },
        // ── Art ──
        picture("Art", "Woodblock Print", "Flat inks and carved lines", bands = 2f, soft = 0f, detail = 0f, outline = 0.002f, ink = 0x1A1A2A, sat = 0.9f, poster = 4f, tint = 0xF0E4C8, ta = 0.2f, grain = 0.15f, spec = 0f, city = City.PAPER),
        picture("Art", "Art Nouveau", "Flowing lines and muted gold", bands = 3f, soft = 0.1f, detail = 0.1f, outline = 0.002f, ink = 0x3A2A1A, sat = 0.85f, tint = 0xE0C890, ta = 0.25f, spec = 0f, city = City.FANTASY),
        picture("Art", "Stained Glass", "Lead lines and glowing colour", bands = 2f, soft = 0f, detail = 0f, outline = 0.0035f, ink = 0x101010, sat = 1.6f, br = 1.1f, poster = 4f, rim = 0.5f, spec = 0f, city = City.GOTHIC),
        picture("Art", "Pop Mosaic", "Tiled colour, printed dots", bands = 3f, soft = 0f, detail = 0f, outline = 0.0015f, ink = 0x202020, sat = 1.4f, poster = 5f, dither = 0.8f, spec = 0f, city = City.RETRO),
        picture("Art", "Linocut", "Black ink carved into white", bands = 1f, soft = 0f, detail = 0f, outline = 0.0025f, ink = 0x000000, mono = 1f, con = 1.8f, hatch = 0.4f, grain = 0.15f, spec = 0f, city = City.INK),
    )

    private fun rename(st: Style, family: String) = Style(
        (family + "_" + st.name).lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_'), st.name, family, st.blurb, st.bands, st.bandSoftness,
        st.toonSpecular, st.detail, st.specular, st.outline, st.outlineColour, st.rim, st.rimColour, st.saturation, st.contrast, st.brightness, st.tint,
        st.tintAmount, st.posterize, st.monochrome, st.hatching, st.dither, st.grain, st.eyeScale, st.city,
    )

    private val byIdMap = all.associateBy { it.id }

    val families: List<String> = all.map { it.family }.distinct()

    fun byId(id: String): Style = byIdMap[id] ?: byIdMap.getValue(DEFAULT_ID)

    private fun rgb(c: Int) = floatArrayOf(((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)

    /**
     * The shaders' style uniforms, [UNIFORM_FLOATS] floats as seven vec4s, each an offset from photographic (so a program
     * left unstyled -- all zeros -- draws her as photographed): uToon (bands, softness, toon highlight, detail removed),
     * uGrade (saturation - 1, contrast - 1, brightness - 1, posterize levels), uTint (rgb, amount), uInk (hatching,
     * monochrome, dither, grain), uRimStyle (rgb, amount), uOutlineInk + width, uSpecStyle (specular removed, eye scale
     * - 1, -, -).
     */
    fun uniforms(st: Style): FloatArray {
        val t = rgb(st.tint); val r = rgb(st.rimColour); val o = rgb(st.outlineColour)
        return floatArrayOf(
            st.bands, st.bandSoftness, st.toonSpecular, 1f - st.detail,
            st.saturation - 1f, st.contrast - 1f, st.brightness - 1f, st.posterize,
            t[0], t[1], t[2], st.tintAmount,
            st.hatching, st.monochrome, st.dither, st.grain,
            r[0], r[1], r[2], st.rim,
            o[0], o[1], o[2], st.outline,
            1f - st.specular, st.eyeScale - 1f, 0f, 0f,
        )
    }
}
