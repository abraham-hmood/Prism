package com.prism.launcher.theme

import com.prism.core.json.JSONObject

/**
 * What a theme's panels are MADE of, for the headset.
 *
 * A layout tree describes a page: what is on it and how it is arranged. It cannot say that the card
 * is 1.2 mm of card stock with a soft bevel, or that pressing it sounds like paper rather than like
 * plastic, because a phone has no way to honour either answer. That is what this block is for: the
 * physical description the VR renderer reads and every other renderer is allowed to ignore.
 *
 * The block is optional on purpose. A theme without one (xOS, Aurora, Fusion, and every theme a
 * user made before this existed) renders as flat slates with Prism's neutral chrome, which is
 * exactly what those themes asked for by not describing anything. Nothing breaks, and a theme is
 * still one portable file: [ThemeVrSpec.toJson] and [ThemeVrSpec.fromJson] carry it with the rest
 * of the spec.
 */
const val VR_FINISH_PAPER = "paper"
const val VR_FINISH_CARD_STOCK = "card-stock"
const val VR_FINISH_MATTE_PLASTIC = "matte-plastic"
const val VR_FINISH_BRUSHED_METAL = "brushed-metal"
const val VR_FINISH_GLASS = "glass"
const val VR_FINISH_FELT = "felt"
const val VR_FINISH_WOOD = "wood"
const val VR_FINISH_STONE = "stone"

/** Every finish the VR renderer knows how to draw. An unknown one falls back to paper. */
val VR_FINISHES = listOf(
    VR_FINISH_PAPER,
    VR_FINISH_CARD_STOCK,
    VR_FINISH_MATTE_PLASTIC,
    VR_FINISH_BRUSHED_METAL,
    VR_FINISH_GLASS,
    VR_FINISH_FELT,
    VR_FINISH_WOOD,
    VR_FINISH_STONE,
)

/** The five things a page is built out of, and the one surface the room is built on. */
const val VR_ROLE_SURFACE = "surface"
const val VR_ROLE_CARD = "card"
const val VR_ROLE_BUTTON = "button"
const val VR_ROLE_FIELD = "field"
const val VR_ROLE_CHROME = "chrome"

/**
 * The surface the arrangement rests on: the desk, bench or table in the theme's virtual room.
 *
 * It is a role rather than a room preset's colour because a theme that says its panels are card
 * stock and its desk is felt is describing one object language, and Phase 10's Workshop is the
 * first theme to use it. A theme that never sets it keeps the room's own wood.
 */
const val VR_ROLE_DESK = "desk"
val VR_ROLES = listOf(VR_ROLE_SURFACE, VR_ROLE_CARD, VR_ROLE_BUTTON, VR_ROLE_FIELD, VR_ROLE_CHROME, VR_ROLE_DESK)

/**
 * How a theme's controls are made.
 *
 * [VR_CONTROLS_FLAT] is every theme that came before Phase 10: a button is a rectangle that dims.
 * [VR_CONTROLS_WORKSHOP] is Workshop's answer: buttons are low-profile keys with 2 mm of travel and
 * a click, toggles are rocker switches, and sliders are faders with a metal cap. The style is part
 * of the theme file so a user can make a Workshop of their own without a new build.
 */
const val VR_CONTROLS_FLAT = "flat"
const val VR_CONTROLS_WORKSHOP = "workshop"
val VR_CONTROL_STYLES = listOf(VR_CONTROLS_FLAT, VR_CONTROLS_WORKSHOP)

/** The five moments a theme can give a sound to. */
const val VR_SOUND_PRESS = "press"
const val VR_SOUND_RELEASE = "release"
const val VR_SOUND_DROP = "drop"
const val VR_SOUND_OPEN = "open"
const val VR_SOUND_CLOSE = "close"
val VR_INTERACTIONS = listOf(VR_SOUND_PRESS, VR_SOUND_RELEASE, VR_SOUND_DROP, VR_SOUND_OPEN, VR_SOUND_CLOSE)

/**
 * The named synthesis presets, in the [com.prism.launcher.minigames.PaperAudio] style.
 *
 * They are names rather than files for the same reason PaperAudio synthesises rather than ships:
 * a material is mostly an envelope over a source, and a knob that says "felt" has to be able to
 * become a different felt without a new asset.
 */
const val VR_SOUND_PAPER = "paper-rustle"
const val VR_SOUND_FELT = "felt-thud"
const val VR_SOUND_WOOD = "wood-knock"
const val VR_SOUND_METAL = "metal-click"
const val VR_SOUND_GLASS = "glass-tap"
const val VR_SOUND_SOFT = "soft-tick"
val VR_SOUND_PRESETS = listOf(VR_SOUND_PAPER, VR_SOUND_FELT, VR_SOUND_WOOD, VR_SOUND_METAL, VR_SOUND_GLASS, VR_SOUND_SOFT)

/** The virtual room a theme asks for when the real one is not showing. */
const val VR_ENV_STUDIO = "studio"
const val VR_ENV_STUDY = "study"
const val VR_ENV_GALLERY = "gallery"
const val VR_ENV_NIGHT = "night"
const val VR_ENV_OPEN_SKY = "open-sky"

/**
 * Phase 10's room: a workshop with daylight through a window.
 *
 * The room's geometry is the stage's own (the room scene the XR renderer builds); this preset is
 * what dresses it -- a bright window on the back wall, a patch of daylight on the floor and a felt
 * workbench top -- and it is the only environment whose dressing the renderer draws. A theme that
 * chooses it gets the workshop; every other preset keeps the plain room it had before.
 */
const val VR_ENV_WORKSHOP = "workshop"
val VR_ENVIRONMENTS = listOf(
    VR_ENV_WORKSHOP, VR_ENV_STUDIO, VR_ENV_STUDY, VR_ENV_GALLERY, VR_ENV_NIGHT, VR_ENV_OPEN_SKY,
)

/** How the room is lit by the virtual sun. */
const val VR_LIGHT_SOFT = "soft"
const val VR_LIGHT_MORNING = "morning"
const val VR_LIGHT_OVERCAST = "overcast"
const val VR_LIGHT_LAMP = "warm-lamp"
const val VR_LIGHT_MOON = "moonlight"
val VR_LIGHTINGS = listOf(VR_LIGHT_SOFT, VR_LIGHT_MORNING, VR_LIGHT_OVERCAST, VR_LIGHT_LAMP, VR_LIGHT_MOON)

/**
 * A finish's own physical behaviour, before the theme overrides any of it.
 *
 * Thickness is in millimetres because that is the unit a person thinks in when they say "a sheet
 * of paper" and it is what the bevel is drawn as a fraction of. Sound is the default press preset
 * for the finish, so a theme that names a material and nothing else still sounds like it.
 */
data class VrFinish(
    val finish: String,
    val roughness: Float,
    val thicknessMm: Float,
    /** How much the bevel catches a highlight: paper almost none, glass and metal a lot. */
    val sheen: Float,
    /** How far the bevel rounds, as a fraction of thickness. */
    val bevel: Float,
    val sound: String,
)

object VrFinishes {

    private val ALL = listOf(
        VrFinish(VR_FINISH_PAPER, roughness = 0.92f, thicknessMm = 0.3f, sheen = 0.06f, bevel = 0.35f, sound = VR_SOUND_PAPER),
        VrFinish(VR_FINISH_CARD_STOCK, roughness = 0.80f, thicknessMm = 1.2f, sheen = 0.10f, bevel = 0.45f, sound = VR_SOUND_PAPER),
        VrFinish(VR_FINISH_MATTE_PLASTIC, roughness = 0.62f, thicknessMm = 2.4f, sheen = 0.24f, bevel = 0.55f, sound = VR_SOUND_SOFT),
        VrFinish(VR_FINISH_BRUSHED_METAL, roughness = 0.30f, thicknessMm = 1.6f, sheen = 0.70f, bevel = 0.30f, sound = VR_SOUND_METAL),
        VrFinish(VR_FINISH_GLASS, roughness = 0.06f, thicknessMm = 4.0f, sheen = 0.90f, bevel = 0.70f, sound = VR_SOUND_GLASS),
        VrFinish(VR_FINISH_FELT, roughness = 0.98f, thicknessMm = 3.0f, sheen = 0.02f, bevel = 0.80f, sound = VR_SOUND_FELT),
        VrFinish(VR_FINISH_WOOD, roughness = 0.55f, thicknessMm = 8.0f, sheen = 0.18f, bevel = 0.25f, sound = VR_SOUND_WOOD),
        VrFinish(VR_FINISH_STONE, roughness = 0.75f, thicknessMm = 12.0f, sheen = 0.14f, bevel = 0.40f, sound = VR_SOUND_WOOD),
    )

    private val BY_NAME = ALL.associateBy { it.finish }

    fun of(finish: String): VrFinish = BY_NAME[normalizeFinish(finish)] ?: BY_NAME.getValue(VR_FINISH_PAPER)

    fun normalizeFinish(finish: String): String =
        finish.trim().lowercase().replace('_', '-').takeIf { it in VR_FINISHES } ?: VR_FINISH_PAPER
}

/** One role's material: a finish, how rough the theme wants it, and an optional tint. */
data class VrMaterial(
    val finish: String = VR_FINISH_CARD_STOCK,
    /** 0 mirror, 1 chalk. Clamped on read rather than on write so a file with 1.4 still opens. */
    val roughness: Float = -1f,
    /** ARGB, or 0 for "the palette's own colour for this role". */
    val tint: Long = 0L,
) {
    val resolvedFinish: String get() = VrFinishes.normalizeFinish(finish)

    /** The roughness actually used: the material's own, or the finish's when it did not say. */
    fun roughnessFor(): Float =
        if (roughness < 0f) VrFinishes.of(resolvedFinish).roughness else roughness.coerceIn(0f, 1f)

    fun toJson(): JSONObject = JSONObject()
        .put("finish", resolvedFinish)
        .put("roughness", roughnessFor())
        .put("tint", tint)

    companion object {
        fun fromJson(json: JSONObject?): VrMaterial {
            if (json == null) return VrMaterial()
            return VrMaterial(
                finish = VrFinishes.normalizeFinish(json.optString("finish", VR_FINISH_CARD_STOCK)),
                roughness = json.optDouble("roughness", -1.0).toFloat(),
                tint = json.optLong("tint", 0L),
            )
        }
    }
}

/**
 * A theme's whole physical description.
 *
 * `null` on a theme means "this theme did not describe itself", which is a first-class answer:
 * the VR renderer then draws its neutral slates. An empty spec is different, and means "use every
 * default", which is what the editor starts from when a user turns the VR tab on for the first time.
 */
data class ThemeVrSpec(
    val materials: Map<String, VrMaterial> = emptyMap(),
    /** Millimetres per role. A role with no entry uses its finish's own thickness. */
    val thickness: Map<String, Float> = emptyMap(),
    /** How far a card's edge rounds over, in millimetres. */
    val bevelMm: Float = 0.7f,
    /** How dark the shadow under a panel is, 0 (none) to 1 (as deep as the material allows). */
    val contactShadow: Float = 0.55f,
    val sounds: Map<String, String> = emptyMap(),
    val environment: String = VR_ENV_STUDIO,
    val lighting: String = VR_LIGHT_SOFT,
    /** Phase 10: [VR_CONTROLS_FLAT] or [VR_CONTROLS_WORKSHOP]. */
    val controls: String = VR_CONTROLS_FLAT,
) {

    fun material(role: String): VrMaterial =
        materials[role] ?: when (role) {
            VR_ROLE_CHROME -> VrMaterial(VR_FINISH_BRUSHED_METAL)
            VR_ROLE_BUTTON -> VrMaterial(VR_FINISH_MATTE_PLASTIC)
            VR_ROLE_FIELD -> VrMaterial(VR_FINISH_PAPER)
            VR_ROLE_SURFACE -> VrMaterial(VR_FINISH_CARD_STOCK)
            VR_ROLE_DESK -> VrMaterial(VR_FINISH_FELT)
            else -> VrMaterial(VR_FINISH_CARD_STOCK)
        }

    /** The role's thickness in millimetres: what the theme said, or what its finish is. */
    fun thicknessMm(role: String): Float {
        thickness[role]?.let { if (it > 0f) return it }
        return VrFinishes.of(material(role).resolvedFinish).thicknessMm
    }

    /** The preset for a moment, falling back to the material's own voice and then to paper. */
    fun sound(interaction: String): String {
        sounds[interaction]?.let { return it }
        return when (interaction) {
            VR_SOUND_OPEN -> VR_SOUND_SOFT
            VR_SOUND_CLOSE -> VR_SOUND_SOFT
            VR_SOUND_DROP -> VR_SOUND_WOOD
            else -> VrFinishes.of(material(VR_ROLE_CARD).resolvedFinish).sound
        }
    }

    fun resolvedEnvironment(): VrRoomEnvironment =
        VrRoomMoods.environment(environment)

    fun resolvedLighting(): VrRoomLighting = VrRoomMoods.lighting(lighting)

    /** Clamped, de-duplicated, and with unknown names replaced: a file edit cannot break a session. */
    fun normalized(): ThemeVrSpec = copy(
        materials = VR_ROLES.associateWith { role ->
            val material = material(role)
            material.copy(finish = material.resolvedFinish, roughness = material.roughnessFor())
        },
        thickness = VR_ROLES.associateWith { role -> coerceThickness(thicknessMm(role)) },
        bevelMm = bevelMm.coerceIn(0f, 8f),
        contactShadow = contactShadow.coerceIn(0f, 1f),
        sounds = VR_INTERACTIONS.associateWith { moment ->
            val named = sound(moment)
            if (named in VR_SOUND_PRESETS) named else VrFinishes.of(VR_FINISH_PAPER).sound
        },
        environment = if (environment in VR_ENVIRONMENTS) environment else VR_ENV_STUDIO,
        lighting = if (lighting in VR_LIGHTINGS) lighting else VR_LIGHT_SOFT,
        controls = if (controls in VR_CONTROL_STYLES) controls else VR_CONTROLS_FLAT,
    )

    fun withMaterial(role: String, material: VrMaterial): ThemeVrSpec =
        copy(materials = materials + (role to material))

    fun withControls(style: String): ThemeVrSpec =
        copy(controls = if (style in VR_CONTROL_STYLES) style else VR_CONTROLS_FLAT)

    fun withThickness(role: String, millimetres: Float): ThemeVrSpec =
        copy(thickness = thickness + (role to coerceThickness(millimetres)))

    fun withSound(moment: String, preset: String): ThemeVrSpec =
        copy(sounds = sounds + (moment to preset))

    fun toJson(): JSONObject {
        val materialsJson = JSONObject()
        materials.forEach { (role, material) -> materialsJson.put(role, material.toJson()) }
        val thicknessJson = JSONObject()
        thickness.forEach { (role, mm) -> thicknessJson.put(role, mm.toDouble()) }
        val soundsJson = JSONObject()
        sounds.forEach { (moment, preset) -> soundsJson.put(moment, preset) }
        return JSONObject()
            .put("materials", materialsJson)
            .put("thickness", thicknessJson)
            .put("bevel", bevelMm.toDouble())
            .put("contactShadow", contactShadow.toDouble())
            .put("sounds", soundsJson)
            .put("environment", environment)
            .put("lighting", lighting)
            .put("controls", controls)
    }

    companion object {

        /** What a theme gets when its author turns the VR tab on and touches nothing. */
        fun defaults(): ThemeVrSpec = ThemeVrSpec(
            materials = mapOf(
                VR_ROLE_SURFACE to VrMaterial(VR_FINISH_CARD_STOCK),
                VR_ROLE_CARD to VrMaterial(VR_FINISH_CARD_STOCK),
                VR_ROLE_BUTTON to VrMaterial(VR_FINISH_MATTE_PLASTIC),
                VR_ROLE_FIELD to VrMaterial(VR_FINISH_PAPER),
                VR_ROLE_CHROME to VrMaterial(VR_FINISH_BRUSHED_METAL),
                VR_ROLE_DESK to VrMaterial(VR_FINISH_FELT),
            ),
        ).normalized()

        fun fromJson(json: JSONObject?): ThemeVrSpec? {
            if (json == null) return null
            val materialsJson = json.optJSONObject("materials")
            val materials = LinkedHashMap<String, VrMaterial>()
            if (materialsJson != null) {
                for (role in VR_ROLES) {
                    materialsJson.optJSONObject(role)?.let { materials[role] = VrMaterial.fromJson(it) }
                }
            }
            val thicknessJson = json.optJSONObject("thickness")
            val thickness = LinkedHashMap<String, Float>()
            if (thicknessJson != null) {
                for (role in VR_ROLES) {
                    if (thicknessJson.has(role)) thickness[role] = thicknessJson.optDouble(role, 0.0).toFloat()
                }
            }
            val soundsJson = json.optJSONObject("sounds")
            val sounds = LinkedHashMap<String, String>()
            if (soundsJson != null) {
                for (moment in VR_INTERACTIONS) {
                    val preset = soundsJson.optString(moment, "")
                    if (preset.isNotEmpty()) sounds[moment] = preset
                }
            }
            return ThemeVrSpec(
                materials = materials,
                thickness = thickness,
                bevelMm = json.optDouble("bevel", 0.7).toFloat(),
                contactShadow = json.optDouble("contactShadow", 0.55).toFloat(),
                sounds = sounds,
                environment = json.optString("environment", VR_ENV_STUDIO),
                lighting = json.optString("lighting", VR_LIGHT_SOFT),
                controls = json.optString("controls", VR_CONTROLS_FLAT),
            ).normalized()
        }

        private fun coerceThickness(value: Float): Float = value.coerceIn(0.05f, 60f)
    }
}

/** A virtual room: its backdrop, its sky and its sun. Numbers, not a scene: see [VrRoomMoods]. */
data class VrRoomEnvironment(
    val id: String,
    val name: String,
    val clear: FloatArray,
    val skyGain: Float,
    val sunGain: Float,
)

/** A lighting preset: the key light's strength, the fill's, and the colour they are tempered with. */
data class VrRoomLighting(
    val id: String,
    val name: String,
    val sunDir: FloatArray,
    val sunGain: Float,
    val skyGain: Float,
    val tint: FloatArray,
)

/**
 * The presets themselves, kept here so the editor can name them and the renderer can honour them
 * without the native side owning a table it cannot be edited from.
 *
 * The values are deliberately mild. A theme is furniture for reading; a room preset that changes
 * the exposure enough to matter is a room preset that makes somebody's text unreadable.
 */
object VrRoomMoods {

    private val ENVIRONMENTS = listOf(
        // Phase 10: a workbench in daylight. Warm and a little cool in the shadows, because a room
        // lit only by one window is not a flat grey box.
        VrRoomEnvironment(VR_ENV_WORKSHOP, "Workshop", floatArrayOf(0.135f, 0.128f, 0.118f), skyGain = 0.52f, sunGain = 0.92f),
        VrRoomEnvironment(VR_ENV_STUDIO, "Studio", floatArrayOf(0.105f, 0.105f, 0.115f), skyGain = 0.42f, sunGain = 0.55f),
        VrRoomEnvironment(VR_ENV_STUDY, "Study", floatArrayOf(0.085f, 0.072f, 0.060f), skyGain = 0.34f, sunGain = 0.62f),
        VrRoomEnvironment(VR_ENV_GALLERY, "Gallery", floatArrayOf(0.145f, 0.145f, 0.150f), skyGain = 0.55f, sunGain = 0.40f),
        VrRoomEnvironment(VR_ENV_NIGHT, "Night", floatArrayOf(0.020f, 0.022f, 0.034f), skyGain = 0.16f, sunGain = 0.18f),
        VrRoomEnvironment(VR_ENV_OPEN_SKY, "Open sky", floatArrayOf(0.320f, 0.430f, 0.560f), skyGain = 0.85f, sunGain = 0.70f),
    )

    private val LIGHTINGS = listOf(
        VrRoomLighting(VR_LIGHT_SOFT, "Soft", floatArrayOf(0.45f, 0.90f, 0.25f), sunGain = 0.55f, skyGain = 0.45f, tint = floatArrayOf(1f, 1f, 1f)),
        VrRoomLighting(VR_LIGHT_MORNING, "Morning", floatArrayOf(-0.55f, 0.55f, 0.62f), sunGain = 0.85f, skyGain = 0.35f, tint = floatArrayOf(1.06f, 0.99f, 0.90f)),
        VrRoomLighting(VR_LIGHT_OVERCAST, "Overcast", floatArrayOf(0.10f, 1.00f, 0.10f), sunGain = 0.22f, skyGain = 0.80f, tint = floatArrayOf(0.98f, 0.99f, 1.02f)),
        VrRoomLighting(VR_LIGHT_LAMP, "Warm lamp", floatArrayOf(0.30f, 0.80f, 0.50f), sunGain = 0.45f, skyGain = 0.22f, tint = floatArrayOf(1.10f, 0.92f, 0.78f)),
        VrRoomLighting(VR_LIGHT_MOON, "Moonlight", floatArrayOf(0.60f, 0.70f, 0.35f), sunGain = 0.30f, skyGain = 0.20f, tint = floatArrayOf(0.86f, 0.92f, 1.10f)),
    )

    fun environment(id: String): VrRoomEnvironment =
        ENVIRONMENTS.firstOrNull { it.id == id } ?: ENVIRONMENTS.first()

    fun lighting(id: String): VrRoomLighting =
        LIGHTINGS.firstOrNull { it.id == id } ?: LIGHTINGS.first()

    /**
     * What the native room is given: sun direction, sun gain, sky gain, light tint, backdrop.
     *
     * [environment] and [lighting] both want to say how bright the room is, so the environment
     * wins on the backdrop and the lighting wins on the light: a gallery is a bright room with a
     * dim lamp in it, not the other way round.
     */
    fun mood(spec: ThemeVrSpec?): FloatArray {
        val environment = (spec ?: ThemeVrSpec()).resolvedEnvironment()
        val lighting = (spec ?: ThemeVrSpec()).resolvedLighting()
        // Phase 10: the desk role, so Workshop's felt is a material the theme names rather than a
        // colour the renderer invented. Slot 11 is the workshop dressing flag and 12..14 are the
        // desk tint in linear RGB.
        val deskTint = (spec ?: ThemeVrSpec()).material(VR_ROLE_DESK).tint
        val deskR = if (deskTint == 0L) 0.20f else ((deskTint shr 16) and 0xFF).toFloat() / 255f
        val deskG = if (deskTint == 0L) 0.28f else ((deskTint shr 8) and 0xFF).toFloat() / 255f
        val deskB = if (deskTint == 0L) 0.24f else (deskTint and 0xFF).toFloat() / 255f
        return floatArrayOf(
            lighting.sunDir[0], lighting.sunDir[1], lighting.sunDir[2],
            lighting.sunGain * environment.sunGain / 0.55f,
            lighting.skyGain * environment.skyGain / 0.42f,
            lighting.tint[0], lighting.tint[1], lighting.tint[2],
            environment.clear[0], environment.clear[1], environment.clear[2],
            if (environment.id == VR_ENV_WORKSHOP) 1f else 0f,
            deskR, deskG, deskB,
        )
    }
}
