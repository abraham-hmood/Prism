package com.prism.launcher.aether.look

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Everything about Aether's body and face that can be changed: twelve regions, each with its
 * modifiers -- sliders (a proportion, -1..1, 0 = as scanned) and choices (a named shape, a cup size,
 * a skin colour...; index 0 = as scanned).
 *
 * ## THE SHAPES
 *
 * Every "N shapes" list is made from a handful of ARCHETYPES (Almond, Round, Hooded... eyes; Roman,
 * Button, Nubian... noses) combined with VARIANTS (Soft, Bold, Wide, Narrow...). Each archetype is a
 * parameter vector for one of the two deformations [BodyMorph] knows, and a variant transforms that
 * vector -- so "Soft Upturned" really is a gentler version of "Upturned", and every name describes
 * what it does. Lists are cut to [SHAPES] entries after "Her own".
 */
object BodyCatalog {

    const val SHAPES = 100

    enum class Region(val label: String, val blurb: String) {
        SKIN("Skin colour", "Ethnicity, undertone and colour"),
        HEAD("Head", "Eyes, nose, lips, ears and head shape"),
        FACE("Face", "Face shape, forehead, brows, cheeks, jaw and chin"),
        NECK("Neck", "Width, length and shape"),
        SHOULDERS("Shoulders", "Width, height and shape"),
        ARMS("Arms", "Length, width, muscle and shape"),
        FINGERS("Fingers", "Fingers and thumbs"),
        CHEST("Chest and breasts", "Chest, cup size, breast shape and placement"),
        ABS("Abs", "Stomach type, definition and waist"),
        HIPS("Hip and butt", "Hips and butt"),
        LEGS("Legs", "Thighs and calves"),
        FEET("Feet", "Size, width and shape"),
        TOES("Toes", "Big toe, pinky toe and the rest"),
    }

    /** Which deformation a shape list drives (see [BodyMorph]). */
    enum class Kind { FEATURE, SEGMENT, FACE }

    /**
     * FACE params (all 0 = her own face; proportions): forehead, temple, cheekbone, jaw and chin
     * width; lower-face length; chin point (a longer, narrower tip); cheek fullness; jaw definition
     * (a sharper angle under the ear); chin projection.
     */
    val FACE_IDENTITY = FloatArray(10)

    /** How many face shapes [FACES] offers after "Her own". */
    const val FACE_SHAPES = 1000

    /**
     * FEATURE params: sx, sy, sz (scale in the feature's frame), dx, dy, dz (shift, in feature radii;
     * x points outwards on paired features), roll (degrees, in the face/body plane), upper, lower
     * (extra scale of the feature's upper and lower halves).
     */
    val FEATURE_IDENTITY = floatArrayOf(1f, 1f, 1f, 0f, 0f, 0f, 0f, 1f, 1f)

    /**
     * SEGMENT params (all 0 = unchanged; proportions of the cross-section): width (side to side),
     * depth (front to back), taper (+ = fuller at the far end), bulge1 at pos1, bulge2 at pos2 (0..1
     * along the segment), front, back, inner, outer (which side of the limb the bulges favour).
     */
    val SEGMENT_IDENTITY = floatArrayOf(0f, 0f, 0f, 0f, 0.5f, 0f, 0.5f, 0f, 0f, 0f, 0f)

    class ShapeList(val kind: Kind, val options: List<String>, val params: List<FloatArray>)

    sealed class Modifier(val id: String, val name: String, val region: Region, val blurb: String) {
        /** -1..1, 0 = as scanned. [label] formats a value for display. */
        class Slider(id: String, name: String, region: Region, blurb: String, val label: (Float, BodyShape) -> String = ::percent) :
            Modifier(id, name, region, blurb)

        class Choice(id: String, name: String, region: Region, blurb: String, val options: List<String>, val shapes: ShapeList? = null) :
            Modifier(id, name, region, blurb)
    }

    fun percent(v: Float, @Suppress("UNUSED_PARAMETER") s: BodyShape): String {
        val p = (v * 100).roundToInt()
        return if (p == 0) "As scanned" else if (p > 0) "+$p%" else "$p%"
    }

    // ── Shape lists ───────────────────────────────────────────────────────────

    private fun feature(vararg v: Float) = v
    private fun seg(width: Float = 0f, depth: Float = 0f, taper: Float = 0f, b1: Float = 0f, p1: Float = 0.5f, b2: Float = 0f, p2: Float = 0.5f,
                    front: Float = 0f, back: Float = 0f, inner: Float = 0f, outer: Float = 0f) =
        floatArrayOf(width, depth, taper, b1, p1, b2, p2, front, back, inner, outer)

    private class Variant(val name: String, val apply: (FloatArray) -> FloatArray)

    private fun towards(identity: FloatArray, v: FloatArray, k: Float) = FloatArray(v.size) { identity[it] + (v[it] - identity[it]) * k }

    private val FEATURE_VARIANTS = listOf(
        Variant("") { it },
        Variant("Soft") { towards(FEATURE_IDENTITY, it, 0.6f) },
        Variant("Bold") { towards(FEATURE_IDENTITY, it, 1.5f) },
        Variant("Wide") { it.copyOf().also { p -> p[0] *= 1.08f } },
        Variant("Narrow") { it.copyOf().also { p -> p[0] *= 0.92f } },
        Variant("Long") { it.copyOf().also { p -> p[1] *= 1.08f } },
        Variant("Petite") { it.copyOf().also { p -> p[0] *= 0.93f; p[1] *= 0.93f; p[2] *= 0.93f } },
        Variant("Full") { it.copyOf().also { p -> p[2] *= 1.08f; p[7] *= 1.04f; p[8] *= 1.04f } },
        Variant("Subtle") { towards(FEATURE_IDENTITY, it, 0.35f) },
        Variant("Defined") { towards(FEATURE_IDENTITY, it, 1.25f).also { p -> p[2] *= 1.03f } },
        Variant("Delicate") { towards(FEATURE_IDENTITY, it, 0.8f).also { p -> p[0] *= 0.95f; p[2] *= 0.96f } },
    )

    private val SEGMENT_VARIANTS = listOf(
        Variant("") { it },
        Variant("Soft") { towards(SEGMENT_IDENTITY, it, 0.6f) },
        Variant("Bold") { towards(SEGMENT_IDENTITY, it, 1.5f) },
        Variant("Lean") { it.copyOf().also { p -> p[0] -= 0.04f; p[1] -= 0.03f } },
        Variant("Strong") { it.copyOf().also { p -> p[0] += 0.04f; p[1] += 0.03f } },
        Variant("Tapered") { it.copyOf().also { p -> p[2] -= 0.05f } },
        Variant("Straight") { it.copyOf().also { p -> p[2] = 0f; p[3] *= 0.5f; p[5] *= 0.5f } },
        Variant("Curvy") { it.copyOf().also { p -> p[3] += 0.04f } },
        Variant("Sleek") { towards(SEGMENT_IDENTITY, it, 0.7f).also { p -> p[1] -= 0.02f } },
        Variant("Subtle") { towards(SEGMENT_IDENTITY, it, 0.35f) },
        Variant("Sculpted") { towards(SEGMENT_IDENTITY, it, 1.2f).also { p -> p[3] += 0.02f; p[5] += 0.02f } },
    )

    private fun shapes(kind: Kind, archetypes: List<Pair<String, FloatArray>>, noun: String): ShapeList {
        val variants = if (kind == Kind.FEATURE) FEATURE_VARIANTS else SEGMENT_VARIANTS
        val names = ArrayList<String>()
        val params = ArrayList<FloatArray>()
        names += "Her own"
        params += (if (kind == Kind.FEATURE) FEATURE_IDENTITY else SEGMENT_IDENTITY).copyOf()
        // Variant-major, so the first rows are the plain archetypes, then the Soft ones, and so on.
        outer@ for (variant in variants) for ((name, p) in archetypes) {
            if (names.size > SHAPES) break@outer
            names += listOf(variant.name, name, noun).filter { it.isNotEmpty() }.joinToString(" ")
            params += variant.apply(p)
        }
        check(names.size == SHAPES + 1) { "$noun: only ${names.size - 1} shapes" }
        return ShapeList(kind, names, params)
    }

    // sx sy sz dx dy dz roll upper lower
    val EYES = shapes(Kind.FEATURE, listOf(
        "Almond" to feature(1.06f, 0.9f, 1f, 0f, 0f, 0f, 3f, 1f, 1f),
        "Round" to feature(0.98f, 1.14f, 1.02f, 0f, 0f, 0f, 0f, 1.04f, 1.04f),
        "Hooded" to feature(1.02f, 0.9f, 1f, 0f, -0.05f, 0f, 0f, 1.08f, 0.98f),
        "Monolid" to feature(1.04f, 0.82f, 0.98f, 0f, 0f, 0f, 0f, 1.06f, 1f),
        "Upturned" to feature(1.02f, 0.96f, 1f, 0f, 0f, 0f, 7f, 1f, 1f),
        "Downturned" to feature(1.02f, 0.96f, 1f, 0f, 0f, 0f, -6f, 1f, 1f),
        "Deep-Set" to feature(1f, 0.96f, 0.92f, 0f, 0f, -0.12f, 0f, 1f, 1f),
        "Prominent" to feature(1f, 1.04f, 1.08f, 0f, 0f, 0.12f, 0f, 1f, 1f),
        "Cat" to feature(1.1f, 0.86f, 1f, 0f, 0.02f, 0f, 10f, 1f, 1f),
        "Doe" to feature(1.04f, 1.16f, 1.04f, 0f, 0f, 0.05f, -2f, 1f, 1.04f),
    ), "Eyes")

    val NOSES = shapes(Kind.FEATURE, listOf(
        "Straight" to feature(0.98f, 1.02f, 1.02f, 0f, 0f, 0.02f, 0f, 1f, 1f),
        "Button" to feature(0.92f, 0.88f, 0.92f, 0f, 0.05f, 0f, 0f, 0.95f, 1.02f),
        "Roman" to feature(1f, 1.06f, 1.06f, 0f, 0f, 0.05f, 0f, 1.12f, 0.98f),
        "Greek" to feature(0.96f, 1.04f, 1.04f, 0f, 0f, 0.04f, 0f, 1.06f, 1f),
        "Snub" to feature(0.95f, 0.86f, 0.9f, 0f, 0.08f, -0.02f, 0f, 0.95f, 1.05f),
        "Aquiline" to feature(0.98f, 1.08f, 1.1f, 0f, 0f, 0.06f, 0f, 1.15f, 0.95f),
        "Nubian" to feature(1.2f, 1f, 1f, 0f, 0f, 0f, 0f, 0.95f, 1.12f),
        "Hawk" to feature(1f, 1.1f, 1.12f, 0f, -0.03f, 0.08f, 0f, 1.12f, 1.05f),
        "Celestial" to feature(0.95f, 0.92f, 0.98f, 0f, 0.05f, 0.02f, 0f, 0.94f, 1.06f),
        "Bulbous" to feature(1.06f, 1f, 1.04f, 0f, 0f, 0f, 0f, 0.96f, 1.18f),
    ), "Nose")

    val LIPS = shapes(Kind.FEATURE, listOf(
        "Full" to feature(1.04f, 1.18f, 1.1f, 0f, 0f, 0.04f, 0f, 1.12f, 1.12f),
        "Thin" to feature(1f, 0.8f, 0.94f, 0f, 0f, -0.02f, 0f, 0.88f, 0.88f),
        "Heart" to feature(0.96f, 1.08f, 1.04f, 0f, 0f, 0f, 0f, 1.18f, 0.98f),
        "Bow" to feature(1f, 1.04f, 1.02f, 0f, 0f, 0f, 0f, 1.12f, 1f),
        "Wide" to feature(1.14f, 0.98f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Round" to feature(0.92f, 1.12f, 1.06f, 0f, 0f, 0.02f, 0f, 1.06f, 1.08f),
        "Top-Heavy" to feature(1f, 1.04f, 1.02f, 0f, 0f, 0f, 0f, 1.2f, 0.92f),
        "Bottom-Heavy" to feature(1f, 1.06f, 1.04f, 0f, 0f, 0f, 0f, 0.92f, 1.2f),
        "Pouty" to feature(0.98f, 1.1f, 1.14f, 0f, 0f, 0.08f, 0f, 1.06f, 1.1f),
        "Downturned" to feature(1.02f, 0.96f, 1f, 0f, -0.06f, 0f, 0f, 1f, 1.04f),
    ), "Lips")

    val EARS = shapes(Kind.FEATURE, listOf(
        "Round" to feature(1.04f, 0.96f, 1f, 0f, 0f, 0f, 0f, 1.04f, 1f),
        "Pointed" to feature(0.96f, 1.08f, 1f, 0f, 0.04f, 0f, 0f, 1.18f, 0.96f),
        "Attached-Lobe" to feature(1f, 0.96f, 1f, 0f, 0.02f, 0f, 0f, 1f, 0.82f),
        "Free-Lobe" to feature(1f, 1.04f, 1f, 0f, -0.02f, 0f, 0f, 1f, 1.14f),
        "Protruding" to feature(1.02f, 1f, 1f, 0.22f, 0f, 0f, 0f, 1.04f, 1f),
        "Flat" to feature(0.98f, 1f, 0.96f, -0.12f, 0f, 0f, 0f, 1f, 1f),
        "Narrow" to feature(1f, 1f, 0.86f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Broad" to feature(1f, 1f, 1.14f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Elfin" to feature(0.96f, 1.12f, 0.96f, 0.06f, 0.05f, 0f, 0f, 1.3f, 0.94f),
        "Square" to feature(1.04f, 0.94f, 1.06f, 0f, 0f, 0f, 0f, 1.06f, 1.06f),
    ), "Ears")

    val HEADS = shapes(Kind.SEGMENT, listOf(
        "Oval" to seg(width = -0.02f, depth = 0.01f),
        "Round" to seg(width = 0.05f, depth = 0.03f, b1 = 0.02f, p1 = 0.45f),
        "Heart" to seg(taper = 0.06f, width = 0.01f, b1 = -0.03f, p1 = 0.1f),
        "Square" to seg(width = 0.04f, b1 = 0.05f, p1 = 0.15f, outer = 0.5f),
        "Diamond" to seg(b1 = 0.05f, p1 = 0.5f, b2 = -0.03f, p2 = 0.95f, outer = 0.6f),
        "Oblong" to seg(width = -0.05f, depth = 0.02f),
        "Triangle" to seg(taper = -0.06f, b1 = 0.04f, p1 = 0.12f),
        "Long-Crowned" to seg(b1 = 0.04f, p1 = 0.9f, back = 0.6f),
        "Broad-Browed" to seg(b1 = 0.05f, p1 = 0.7f, front = 0.5f, outer = 0.4f),
        "Soft-Jawed" to seg(b1 = -0.04f, p1 = 0.12f, outer = 0.5f),
    ), "Head")

    /**
     * A thousand face shapes: twenty archetypes, each with ten characters (its plain self, high
     * cheekbones, a sharp jaw...) at five intensities. Every name says what the shape does.
     */
    val FACES: ShapeList = run {
        fun face(vararg v: Float) = v
        //                      forehead temple cheek  jaw    chin   length point  full  jawDef chinFwd
        val archetypes = listOf(
            "Oval" to face(0f, 0f, 0.01f, -0.02f, -0.02f, 0.02f, 0.1f, 0f, 0f, 0f),
            "Round" to face(0.02f, 0.03f, 0.05f, 0.05f, 0.04f, -0.04f, -0.2f, 0.5f, -0.3f, 0f),
            "Square" to face(0.03f, 0.02f, 0.02f, 0.07f, 0.05f, -0.01f, -0.3f, 0f, 0.6f, 0.1f),
            "Heart" to face(0.05f, 0.04f, 0.02f, -0.05f, -0.06f, 0f, 0.5f, 0f, 0f, 0f),
            "Diamond" to face(-0.04f, -0.01f, 0.06f, -0.03f, -0.05f, 0.02f, 0.4f, 0f, 0.2f, 0f),
            "Oblong" to face(0f, 0f, -0.02f, -0.01f, -0.02f, 0.07f, 0f, -0.2f, 0.1f, 0f),
            "Rectangle" to face(0.02f, 0.02f, 0.01f, 0.05f, 0.03f, 0.05f, -0.2f, -0.1f, 0.5f, 0.1f),
            "Triangle" to face(-0.05f, -0.03f, 0f, 0.07f, 0.04f, 0f, -0.2f, 0.2f, 0.3f, 0f),
            "Inverted Triangle" to face(0.06f, 0.04f, 0.02f, -0.04f, -0.07f, 0.01f, 0.6f, 0f, 0.1f, 0.1f),
            "Long" to face(-0.01f, -0.01f, -0.02f, -0.02f, -0.03f, 0.09f, 0.2f, -0.2f, 0f, 0f),
            "Cushion" to face(0.02f, 0.02f, 0.03f, 0.05f, 0.04f, -0.02f, -0.2f, 0.3f, 0.2f, 0f),
            "Sweetheart" to face(0.04f, 0.03f, 0.03f, -0.04f, -0.05f, -0.01f, 0.5f, 0.3f, 0f, 0.05f),
            "Angular" to face(0.01f, 0f, 0.04f, 0.05f, -0.02f, 0.02f, 0.3f, -0.4f, 0.8f, 0.2f),
            "Elfin" to face(0.02f, 0.02f, 0.03f, -0.06f, -0.07f, 0.03f, 0.7f, -0.2f, 0.3f, 0.1f),
            "Chiselled" to face(0f, 0f, 0.03f, 0.03f, 0f, 0.02f, 0f, -0.5f, 0.9f, 0.3f),
            "Apple" to face(0f, 0.01f, 0.04f, 0f, -0.01f, -0.03f, 0f, 0.8f, -0.2f, 0f),
            "Classic" to face(0.01f, 0.01f, 0.02f, -0.01f, -0.02f, 0.03f, 0.2f, 0.1f, 0.3f, 0.1f),
            "Model" to face(0.01f, 0f, 0.05f, 0.01f, -0.03f, 0.04f, 0.3f, -0.3f, 0.7f, 0.15f),
            "Petal" to face(0.03f, 0.03f, 0.03f, -0.03f, -0.04f, -0.02f, 0.3f, 0.4f, -0.1f, 0f),
            "Wide" to face(0.05f, 0.05f, 0.06f, 0.05f, 0.03f, -0.02f, 0f, 0.2f, 0.1f, 0f),
        )
        val characters: List<Pair<String, (FloatArray) -> Unit>> = listOf(
            "" to { _ -> },
            "High-Cheekbone" to { p -> p[2] += 0.03f; p[7] -= 0.2f },
            "Full-Cheek" to { p -> p[7] += 0.5f },
            "Sharp-Jaw" to { p -> p[8] += 0.5f; p[3] += 0.01f },
            "Soft-Jaw" to { p -> p[8] -= 0.5f; p[3] -= 0.01f },
            "Pointed-Chin" to { p -> p[4] -= 0.03f; p[6] += 0.4f },
            "Strong-Chin" to { p -> p[4] += 0.03f; p[9] += 0.4f },
            "Long" to { p -> p[5] += 0.04f },
            "Short" to { p -> p[5] -= 0.04f },
            "Wide-Brow" to { p -> p[0] += 0.04f; p[1] += 0.03f },
        )
        val intensities = listOf("" to 1f, "Soft" to 0.6f, "Subtle" to 0.35f, "Bold" to 1.45f, "Sculpted" to 1.2f)
        val names = arrayListOf("Her own")
        val params = arrayListOf(FACE_IDENTITY.copyOf())
        // Intensity-major, then character, so the first page is every plain archetype.
        for ((intensity, k) in intensities) for ((character, apply) in characters) for ((name, base) in archetypes) {
            val p = base.copyOf().also(apply)
            for (i in p.indices) p[i] *= k
            if (intensity == "Sculpted") p[8] += 0.2f
            names += listOf(intensity, character, name, "Face").filter { it.isNotEmpty() }.joinToString(" ")
            params += p
        }
        check(names.size == FACE_SHAPES + 1) { "Faces: ${names.size - 1} shapes" }
        ShapeList(Kind.FACE, names, params)
    }

    val NECKS = shapes(Kind.SEGMENT, listOf(
        "Slender" to seg(width = -0.08f, depth = -0.06f),
        "Swan" to seg(width = -0.06f, depth = -0.05f, taper = -0.04f),
        "Athletic" to seg(width = 0.06f, depth = 0.03f, b1 = 0.04f, p1 = 0.25f, outer = 0.6f),
        "Thick" to seg(width = 0.1f, depth = 0.08f),
        "Graceful" to seg(width = -0.04f, taper = -0.06f, front = 0.3f),
        "Defined" to seg(b1 = 0.05f, p1 = 0.35f, front = 0.7f),
        "Soft" to seg(width = 0.03f, depth = 0.05f, front = 0.4f),
        "Tapered" to seg(taper = -0.1f),
        "Columnar" to seg(width = 0.02f, depth = 0.02f, taper = 0.04f),
        "Broad-Based" to seg(b1 = 0.08f, p1 = 0.05f, outer = 0.5f),
    ), "Neck")

    val SHOULDERS = shapes(Kind.FEATURE, listOf(
        "Rounded" to feature(1.04f, 1.04f, 1.06f, 0f, 0f, 0f, 0f, 1.06f, 1.02f),
        "Square" to feature(1.08f, 0.96f, 1f, 0.06f, 0.04f, 0f, 4f, 1.04f, 1f),
        "Sloped" to feature(0.98f, 1f, 1f, 0f, -0.1f, 0f, -8f, 0.96f, 1f),
        "Broad" to feature(1.12f, 1f, 1.04f, 0.12f, 0f, 0f, 0f, 1f, 1f),
        "Narrow" to feature(0.92f, 1f, 0.96f, -0.1f, 0f, 0f, 0f, 1f, 1f),
        "Athletic" to feature(1.06f, 1.02f, 1.08f, 0.05f, 0.02f, 0f, 2f, 1.08f, 1.06f),
        "Delicate" to feature(0.94f, 0.98f, 0.94f, -0.04f, 0f, 0f, 0f, 0.96f, 0.96f),
        "Capped" to feature(1.02f, 1.02f, 1.1f, 0.02f, 0f, 0.04f, 0f, 1f, 1.12f),
        "High" to feature(1f, 1.04f, 1f, 0f, 0.12f, 0f, 3f, 1.04f, 1f),
        "Dropped" to feature(1f, 0.98f, 1f, 0f, -0.14f, 0f, -4f, 1f, 1f),
    ), "Shoulders")

    val ARM_SHAPES = shapes(Kind.SEGMENT, listOf(
        "Slender" to seg(width = -0.08f, depth = -0.08f),
        "Toned" to seg(b1 = 0.04f, p1 = 0.25f, b2 = 0.03f, p2 = 0.62f),
        "Athletic" to seg(width = 0.05f, depth = 0.04f, b1 = 0.05f, p1 = 0.2f),
        "Soft" to seg(width = 0.05f, depth = 0.06f, b1 = 0.04f, p1 = 0.3f, back = 0.5f),
        "Curvy" to seg(b1 = 0.07f, p1 = 0.28f, taper = -0.06f),
        "Full" to seg(width = 0.1f, depth = 0.1f),
        "Lean" to seg(width = -0.05f, depth = -0.05f, b2 = 0.02f, p2 = 0.6f),
        "Straight" to seg(taper = 0.04f, b1 = -0.02f, p1 = 0.3f),
        "Tapered" to seg(taper = -0.09f),
        "Willowy" to seg(width = -0.1f, depth = -0.06f, taper = -0.03f),
    ), "Arms")

    val ARM_MUSCLES = shapes(Kind.SEGMENT, listOf(
        "Biceps" to seg(b1 = 0.08f, p1 = 0.3f, front = 0.9f),
        "Triceps" to seg(b1 = 0.08f, p1 = 0.28f, back = 0.9f),
        "Deltoid" to seg(b1 = 0.08f, p1 = 0.06f, outer = 0.7f),
        "Forearm" to seg(b2 = 0.07f, p2 = 0.6f, outer = 0.4f),
        "Swimmer" to seg(b1 = 0.07f, p1 = 0.08f, b2 = 0.03f, p2 = 0.3f, back = 0.6f),
        "Climber" to seg(b1 = 0.06f, p1 = 0.3f, b2 = 0.07f, p2 = 0.6f, front = 0.4f),
        "Dancer" to seg(width = -0.04f, b1 = 0.03f, p1 = 0.28f, back = 0.4f),
        "Boxer" to seg(b1 = 0.06f, p1 = 0.1f, b2 = 0.05f, p2 = 0.62f, outer = 0.5f),
        "Gymnast" to seg(width = 0.04f, b1 = 0.09f, p1 = 0.2f, b2 = 0.04f, p2 = 0.6f),
        "Yoga" to seg(width = -0.02f, b1 = 0.04f, p1 = 0.2f, b2 = 0.03f, p2 = 0.65f),
    ), "Muscle")

    val FINGERS = shapes(Kind.SEGMENT, listOf(
        "Slender" to seg(width = -0.12f, depth = -0.1f),
        "Tapered" to seg(taper = -0.12f),
        "Square" to seg(width = 0.06f, taper = 0.04f, outer = 0.4f),
        "Elegant" to seg(width = -0.08f, taper = -0.06f),
        "Knuckled" to seg(b1 = 0.06f, p1 = 0.35f, b2 = 0.05f, p2 = 0.7f),
        "Soft" to seg(width = 0.06f, depth = 0.06f),
        "Spatulate" to seg(taper = 0.1f),
        "Straight" to seg(taper = 0.02f),
        "Petite" to seg(width = -0.06f, depth = -0.06f, taper = -0.04f),
        "Strong" to seg(width = 0.1f, depth = 0.08f),
    ), "Fingers")

    val BREASTS = shapes(Kind.FEATURE, listOf(
        "Round" to feature(1.04f, 1.04f, 1.06f, 0f, 0f, 0.04f, 0f, 1.08f, 1.04f),
        "Teardrop" to feature(1f, 1.02f, 1.04f, 0f, -0.04f, 0f, 0f, 0.92f, 1.12f),
        "Bell" to feature(1.04f, 1.06f, 1.02f, 0f, -0.06f, 0f, 0f, 0.9f, 1.15f),
        "East-West" to feature(1.02f, 1f, 0.98f, 0.12f, 0f, 0f, -5f, 1f, 1f),
        "Side-Set" to feature(1f, 1f, 1f, 0.15f, 0f, 0f, 0f, 1f, 1f),
        "Close-Set" to feature(1f, 1f, 1f, -0.12f, 0f, 0f, 0f, 1f, 1f),
        "Slender" to feature(0.9f, 1.08f, 0.96f, 0f, -0.05f, 0f, 0f, 0.9f, 1.06f),
        "Athletic" to feature(1.02f, 0.94f, 0.9f, 0f, 0.04f, 0f, 0f, 1f, 0.96f),
        "Relaxed" to feature(1f, 1.04f, 0.98f, 0f, -0.1f, 0f, 0f, 0.88f, 1.08f),
        "Perky" to feature(0.98f, 0.96f, 1.06f, 0f, 0.07f, 0.04f, 0f, 1.06f, 1f),
    ), "Breasts")

    val WAISTS = shapes(Kind.SEGMENT, listOf(
        "Hourglass" to seg(width = -0.08f, b1 = -0.04f, p1 = 0.5f),
        "Straight" to seg(width = 0.04f),
        "Cinched" to seg(width = -0.12f, depth = -0.04f),
        "Soft" to seg(width = 0.04f, depth = 0.05f, front = 0.5f),
        "Athletic" to seg(width = -0.03f, depth = -0.03f, outer = 0.3f),
        "Tapered" to seg(taper = 0.08f, width = -0.04f),
        "Wasp" to seg(width = -0.16f, depth = -0.06f),
        "Rounded" to seg(width = 0.06f, depth = 0.08f),
        "Long" to seg(width = -0.05f, b1 = -0.03f, p1 = 0.3f, b2 = -0.03f, p2 = 0.7f),
        "High" to seg(b1 = -0.06f, p1 = 0.75f),
    ), "Waist")

    val HIP_SHAPES = shapes(Kind.SEGMENT, listOf(
        "Round" to seg(width = 0.06f, depth = 0.04f),
        "Heart" to seg(b1 = 0.07f, p1 = 0.3f, outer = 0.6f),
        "Square" to seg(width = 0.05f, taper = 0.04f, outer = 0.5f),
        "Pear" to seg(width = 0.1f, taper = -0.08f),
        "Narrow" to seg(width = -0.08f, depth = -0.03f),
        "Wide" to seg(width = 0.12f),
        "Sloped" to seg(taper = 0.1f),
        "High" to seg(b1 = 0.07f, p1 = 0.8f, outer = 0.5f),
        "Low" to seg(b1 = 0.07f, p1 = 0.15f, outer = 0.5f),
        "Hip-Dip" to seg(b1 = -0.06f, p1 = 0.45f, outer = 0.9f),
    ), "Hips")

    val BUTTS = shapes(Kind.FEATURE, listOf(
        "Round" to feature(1.04f, 1.04f, 1.1f, 0f, 0f, 0.05f, 0f, 1.06f, 1.04f),
        "Heart" to feature(1.06f, 1f, 1.04f, 0f, -0.04f, 0f, 0f, 0.94f, 1.14f),
        "Square" to feature(1.08f, 0.98f, 1f, 0.05f, 0f, 0f, 0f, 1.04f, 1.04f),
        "Inverted" to feature(1.04f, 1f, 1f, 0f, 0.05f, 0f, 0f, 1.14f, 0.92f),
        "Bubble" to feature(1.02f, 1.02f, 1.18f, 0f, 0.03f, 0.08f, 0f, 1.08f, 1.04f),
        "Shelf" to feature(1f, 0.98f, 1.14f, 0f, 0.06f, 0.06f, 0f, 1.16f, 0.96f),
        "Athletic" to feature(0.98f, 0.96f, 1.08f, 0f, 0.05f, 0.03f, 0f, 1.04f, 1f),
        "Flat" to feature(1f, 1f, 0.86f, 0f, 0f, -0.05f, 0f, 1f, 1f),
        "Peach" to feature(1.02f, 1.04f, 1.12f, 0f, 0f, 0.06f, 0f, 1f, 1.1f),
        "Lifted" to feature(1f, 0.98f, 1.06f, 0f, 0.1f, 0.03f, 0f, 1.04f, 0.98f),
    ), "Butt")

    val THIGHS = shapes(Kind.SEGMENT, listOf(
        "Slender" to seg(width = -0.08f, depth = -0.06f),
        "Toned" to seg(b1 = 0.04f, p1 = 0.35f, front = 0.6f),
        "Athletic" to seg(width = 0.05f, b1 = 0.05f, p1 = 0.3f, front = 0.4f, outer = 0.3f),
        "Soft" to seg(width = 0.06f, depth = 0.05f, inner = 0.4f),
        "Curvy" to seg(width = 0.08f, taper = -0.06f, outer = 0.4f),
        "Full" to seg(width = 0.12f, depth = 0.1f),
        "Lean" to seg(width = -0.05f, depth = -0.04f, b1 = 0.02f, p1 = 0.4f),
        "Straight" to seg(taper = 0.06f),
        "Tapered" to seg(taper = -0.12f),
        "Dancer" to seg(width = -0.03f, b1 = 0.04f, p1 = 0.6f, inner = 0.4f, front = 0.3f),
    ), "Thighs")

    val CALVES = shapes(Kind.SEGMENT, listOf(
        "Slender" to seg(width = -0.08f, depth = -0.08f),
        "Defined" to seg(b1 = 0.07f, p1 = 0.3f, back = 0.8f),
        "Athletic" to seg(width = 0.04f, b1 = 0.06f, p1 = 0.28f, back = 0.6f, inner = 0.3f),
        "Soft" to seg(width = 0.05f, depth = 0.05f),
        "High" to seg(b1 = 0.06f, p1 = 0.18f, back = 0.6f),
        "Low" to seg(b1 = 0.06f, p1 = 0.48f, back = 0.6f),
        "Straight" to seg(taper = 0.08f),
        "Tapered" to seg(taper = -0.1f),
        "Full" to seg(width = 0.1f, depth = 0.1f),
        "Runner" to seg(width = -0.03f, b1 = 0.05f, p1 = 0.25f, back = 0.5f, inner = 0.5f),
    ), "Calves")

    val FEET = shapes(Kind.FEATURE, listOf(
        "Egyptian" to feature(0.98f, 1f, 1.02f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Greek" to feature(0.98f, 1f, 1.04f, 0f, 0f, 0.02f, 0f, 1f, 1f),
        "Roman" to feature(1.06f, 1f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Celtic" to feature(0.96f, 1f, 1.03f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Germanic" to feature(1.04f, 1f, 0.99f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Narrow" to feature(0.9f, 1f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Wide" to feature(1.12f, 1f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
        "High-Arched" to feature(0.98f, 1.06f, 1f, 0f, 0f, 0f, 0f, 1.08f, 1f),
        "Flat" to feature(1.04f, 0.94f, 1f, 0f, 0f, 0f, 0f, 0.94f, 1f),
        "Petite" to feature(0.94f, 0.96f, 0.94f, 0f, 0f, 0f, 0f, 1f, 1f),
    ), "Feet")

    val BIG_TOES = shapes(Kind.FEATURE, listOf(
        "Round" to feature(1.06f, 1.04f, 1f, 0f, 0f, 0f, 0f, 1.04f, 1f),
        "Square" to feature(1.08f, 1f, 0.98f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Long" to feature(0.98f, 1f, 1.12f, 0f, 0f, 0.06f, 0f, 1f, 1f),
        "Short" to feature(1.02f, 1f, 0.88f, 0f, 0f, -0.05f, 0f, 1f, 1f),
        "Pointed" to feature(0.92f, 0.98f, 1.06f, 0f, 0f, 0.03f, 0f, 1f, 1f),
        "Broad" to feature(1.14f, 1.02f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Slender" to feature(0.88f, 0.96f, 1.02f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Upturned" to feature(1f, 1f, 1f, 0f, 0.08f, 0f, 0f, 1.04f, 1f),
        "Angled" to feature(1f, 1f, 1f, -0.08f, 0f, 0f, 0f, 1f, 1f),
        "Bulbous" to feature(1.06f, 1.08f, 1f, 0f, 0f, 0f, 0f, 1.1f, 1f),
    ), "Big Toe")

    val PINKY_TOES = shapes(Kind.FEATURE, listOf(
        "Round" to feature(1.06f, 1.04f, 1f, 0f, 0f, 0f, 0f, 1.04f, 1f),
        "Curled" to feature(0.98f, 0.96f, 0.9f, -0.06f, -0.04f, 0f, 0f, 1f, 1f),
        "Straight" to feature(0.98f, 1f, 1.06f, 0.04f, 0f, 0.02f, 0f, 1f, 1f),
        "Tiny" to feature(0.86f, 0.88f, 0.86f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Square" to feature(1.08f, 1f, 0.98f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Pointed" to feature(0.92f, 0.98f, 1.06f, 0f, 0f, 0.03f, 0f, 1f, 1f),
        "Tucked" to feature(1f, 0.96f, 0.94f, -0.1f, 0f, -0.03f, 0f, 1f, 1f),
        "Splayed" to feature(1f, 1f, 1f, 0.12f, 0f, 0f, 0f, 1f, 1f),
        "Plump" to feature(1.1f, 1.08f, 1f, 0f, 0f, 0f, 0f, 1.06f, 1f),
        "Slender" to feature(0.88f, 0.96f, 1.04f, 0f, 0f, 0f, 0f, 1f, 1f),
    ), "Pinky Toe")

    val TOES = shapes(Kind.FEATURE, listOf(
        "Egyptian" to feature(1f, 1f, 0.98f, 0f, 0f, -0.02f, -3f, 1f, 1f),
        "Greek" to feature(1f, 1f, 1.04f, 0f, 0f, 0.03f, 0f, 1f, 1f),
        "Square" to feature(1.06f, 1f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Long" to feature(0.98f, 1f, 1.12f, 0f, 0f, 0.05f, 0f, 1f, 1f),
        "Short" to feature(1.02f, 1f, 0.88f, 0f, 0f, -0.04f, 0f, 1f, 1f),
        "Round" to feature(1.04f, 1.04f, 1f, 0f, 0f, 0f, 0f, 1.04f, 1f),
        "Slender" to feature(0.9f, 0.96f, 1.03f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Splayed" to feature(1.12f, 1f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Close" to feature(0.92f, 1f, 1f, 0f, 0f, 0f, 0f, 1f, 1f),
        "Tapered" to feature(0.98f, 0.98f, 1.02f, 0f, 0f, 0f, -5f, 1f, 1f),
    ), "Toes")

    // ── Skin ────────────────────────────────────────────────────────────────────

    /** 100 skin colours, lightest to deepest: 20 named depths, each in five steps. */
    val SKIN_COLOURS: List<Pair<String, Rgb>> = run {
        val anchors = listOf(
            "Porcelain" to 0xF6E3D7, "Alabaster" to 0xF2DCCB, "Ivory" to 0xEED3BE, "Fair" to 0xE9C9B1, "Shell" to 0xE4C0A5,
            "Sand" to 0xDDB595, "Beige" to 0xD6AA87, "Biscuit" to 0xCF9F7A, "Almond" to 0xC7946D, "Golden" to 0xBE8862,
            "Honey" to 0xB37C56, "Caramel" to 0xA8704C, "Tan" to 0x9C6443, "Amber" to 0x8F583A, "Bronze" to 0x824D32,
            "Chestnut" to 0x74422B, "Cocoa" to 0x663924, "Mahogany" to 0x58301F, "Espresso" to 0x4A281A, "Ebony" to 0x3B2016,
        )
        val steps = listOf("Light", "Soft", "", "Warm", "Rich")
        List(100) { i ->
            val a = anchors[i / 5]
            val b = anchors[min(anchors.size - 1, i / 5 + 1)]
            val t = (i % 5) / 5f
            val ca = Rgb.hex(a.second); val cb = Rgb.hex(b.second)
            val c = Rgb(ca.r + (cb.r - ca.r) * t, ca.g + (cb.g - ca.g) * t, ca.b + (cb.b - ca.b) * t)
            listOf(steps[i % 5], a.first).filter { it.isNotEmpty() }.joinToString(" ") to c
        }
    }

    /** 100 undertones: ten families in ten strengths. Each is a tint, applied on top of the colour. */
    val SKIN_TONES: List<Pair<String, Rgb>> = run {
        val families = listOf(
            "Cool Pink" to Rgb(1.0f, 0.95f, 0.99f), "Cool Rosy" to Rgb(1.03f, 0.95f, 0.97f), "Neutral" to Rgb(1f, 1f, 1f),
            "Neutral Beige" to Rgb(1.01f, 1f, 0.97f), "Warm Peach" to Rgb(1.04f, 0.98f, 0.93f), "Warm Golden" to Rgb(1.03f, 1.0f, 0.88f),
            "Olive" to Rgb(0.98f, 1.01f, 0.9f), "Olive Green" to Rgb(0.96f, 1.02f, 0.9f), "Yellow" to Rgb(1.01f, 1.01f, 0.86f),
            "Red" to Rgb(1.06f, 0.94f, 0.92f),
        )
        val strengths = listOf("Faint", "Soft", "Light", "Gentle", "Moderate", "Clear", "Strong", "Rich", "Deep", "Intense")
        List(100) { i ->
            val (name, tint) = families[i / 10]
            val k = (i % 10 + 1) / 10f
            "${strengths[i % 10]} $name" to Rgb(1f + (tint.r - 1f) * k * 1.6f, 1f + (tint.g - 1f) * k * 1.6f, 1f + (tint.b - 1f) * k * 1.6f)
        }
    }

    /**
     * 100 ethnicities. Choosing one only SUGGESTS a starting colour and undertone (index into
     * [SKIN_COLOURS] and [SKIN_TONES]), from the middle of a range that in reality is wide; nothing
     * else about her changes, and both stay freely editable.
     */
    val ETHNICITIES: List<Triple<String, Int, Int>> = listOf(
        // Europe
        Triple("Irish", 3, 12), Triple("Scottish", 4, 13), Triple("English", 6, 24), Triple("Welsh", 6, 23), Triple("Scandinavian", 4, 3),
        Triple("Finnish", 5, 4), Triple("Dutch", 7, 24), Triple("German", 8, 24), Triple("French", 11, 33), Triple("Spanish", 22, 45),
        Triple("Portuguese", 25, 46), Triple("Italian", 22, 63), Triple("Greek", 25, 64), Triple("Polish", 8, 23), Triple("Russian", 7, 22),
        Triple("Ukrainian", 8, 23), Triple("Czech", 9, 24), Triple("Hungarian", 12, 34), Triple("Romanian", 16, 44), Triple("Serbian", 15, 44),
        Triple("Albanian", 20, 63), Triple("Basque", 14, 34), Triple("Sami", 9, 33), Triple("Roma", 34, 65), Triple("Maltese", 27, 64),
        // Middle East & North Africa
        Triple("Arab", 33, 64), Triple("Persian", 28, 63), Triple("Turkish", 26, 63), Triple("Kurdish", 26, 54), Triple("Armenian", 22, 54),
        Triple("Georgian", 18, 44), Triple("Lebanese", 25, 64), Triple("Palestinian", 32, 64), Triple("Egyptian", 42, 66), Triple("Berber", 38, 55),
        Triple("Moroccan", 36, 56), Triple("Assyrian", 26, 63), Triple("Yemeni", 50, 66), Triple("Bedouin", 46, 66), Triple("Ashkenazi Jewish", 10, 33),
        // Sub-Saharan Africa
        Triple("Yoruba", 82, 96), Triple("Igbo", 80, 95), Triple("Hausa", 84, 94), Triple("Akan", 82, 95), Triple("Zulu", 80, 96),
        Triple("Xhosa", 76, 95), Triple("Amhara", 64, 56), Triple("Oromo", 70, 56), Triple("Somali", 72, 55), Triple("Maasai", 88, 96),
        Triple("Kikuyu", 82, 95), Triple("Wolof", 92, 96), Triple("Fulani", 70, 56), Triple("Tutsi", 74, 55), Triple("Hutu", 80, 95),
        Triple("Shona", 82, 96), Triple("Malagasy", 62, 56), Triple("San", 52, 55), Triple("Dinka", 96, 96), Triple("Ewe", 84, 95),
        // South Asia
        Triple("Punjabi", 40, 56), Triple("Bengali", 56, 56), Triple("Tamil", 70, 56), Triple("Gujarati", 48, 56), Triple("Marathi", 54, 56),
        Triple("Sinhalese", 60, 56), Triple("Nepali", 42, 55), Triple("Pashtun", 30, 54), Triple("Sindhi", 46, 56), Triple("Kashmiri", 22, 44),
        // East & Southeast Asia
        Triple("Han Chinese", 16, 54), Triple("Japanese", 12, 33), Triple("Korean", 11, 32), Triple("Mongolian", 24, 55), Triple("Tibetan", 34, 56),
        Triple("Vietnamese", 26, 55), Triple("Thai", 32, 56), Triple("Khmer", 42, 66), Triple("Filipino", 36, 66), Triple("Malay", 38, 66),
        Triple("Javanese", 42, 66), Triple("Burmese", 38, 66), Triple("Hmong", 28, 54), Triple("Uyghur", 18, 54), Triple("Kazakh", 20, 44),
        // The Americas & Oceania
        Triple("Quechua", 44, 66), Triple("Maya", 46, 66), Triple("Navajo", 42, 66), Triple("Cherokee", 34, 55), Triple("Lakota", 40, 66),
        Triple("Inuit", 30, 55), Triple("Mestizo", 34, 55), Triple("Afro-Caribbean", 76, 95), Triple("Afro-Brazilian", 70, 95), Triple("Garifuna", 80, 95),
        Triple("Māori", 46, 55), Triple("Samoan", 50, 56), Triple("Tongan", 52, 56), Triple("Hawaiian", 46, 56), Triple("Aboriginal Australian", 88, 96),
    )

    val CUPS = listOf("Her own (C)", "AA", "A", "B", "C", "D", "DD", "DDD / F", "G", "H", "I", "J", "K")

    /** Linear breast scale for a [CUPS] index: about 18% more volume per cup, C = as scanned. */
    fun cupScale(index: Int): Float {
        if (index <= 0) return 1f
        val steps = index - CUPS.indexOf("C")
        return Math.pow(1.18, steps / 3.0).toFloat()
    }

    val STOMACH_TYPES = listOf("Her own", "Flat", "Thin", "Toned", "Athletic", "Ripped", "Soft", "Rounded", "Big", "Curvy", "Petite", "Full")

    /** Stomach types muscle definition applies to. */
    val DEFINED_STOMACHS = setOf("Toned", "Athletic", "Ripped")

    val SIZE_STANDARDS = listOf("US women's", "US men's", "UK", "EU", "Centimetres", "Japan (cm)")

    /** Foot length in cm for a value of the foot size slider, given the scan's own [baseCm]. */
    fun footLengthCm(baseCm: Float, slider: Float) = baseCm * (1f + 0.15f * slider)

    fun shoeSize(lengthCm: Float, standard: Int): String {
        val inches = lengthCm / 2.54f
        fun half(v: Float) = (v * 2).roundToInt() / 2f
        fun fmt(v: Float) = if (v % 1f == 0f) v.toInt().toString() else v.toString()
        return when (standard) {
            0 -> "US women's ${fmt(half(max(1f, 3f * inches - 21f)))}"
            1 -> "US men's ${fmt(half(max(1f, 3f * inches - 22.5f)))}"
            2 -> "UK ${fmt(half(max(1f, 3f * inches - 23f)))}"
            3 -> "EU ${fmt(half(1.5f * (lengthCm + 1.5f)))}"
            4 -> "%.1f cm".format(lengthCm)
            else -> "JP %.1f".format(lengthCm)
        }
    }

    // ── The modifiers ─────────────────────────────────────────────────────────

    private fun slider(id: String, name: String, region: Region, blurb: String, label: (Float, BodyShape) -> String = ::percent) =
        Modifier.Slider(id, name, region, blurb, label)

    private fun choice(id: String, name: String, region: Region, blurb: String, list: ShapeList) =
        Modifier.Choice(id, name, region, blurb, list.options, list)

    private fun choice(id: String, name: String, region: Region, blurb: String, options: List<String>) =
        Modifier.Choice(id, name, region, blurb, options)

    /** The scan's foot length, set when the scan is loaded (for shoe sizes). */
    @Volatile var baseFootCm = 23.5f

    val modifiers: List<Modifier> = listOf(
        choice("skin.ethnicity", "Ethnicity", Region.SKIN, "Suggests a starting colour and undertone", listOf("Her own") + ETHNICITIES.map { it.first }),
        choice("skin.tone", "Undertone", Region.SKIN, "The tint beneath the colour", listOf("Her own") + SKIN_TONES.map { it.first }),
        choice("skin.colour", "Skin colour", Region.SKIN, "From porcelain to ebony", listOf("Her own") + SKIN_COLOURS.map { it.first }),
        slider("skin.depth", "Depth", Region.SKIN, "Lighter or deeper, keeping the colour"),
        slider("skin.warmth", "Warmth", Region.SKIN, "Cooler or warmer"),

        choice("head.eyeShape", "Eye shape", Region.HEAD, "${SHAPES} shapes", EYES),
        slider("head.eyeDistance", "Eye distance", Region.HEAD, "Distance between the eyes"),
        slider("head.eyeSize", "Eye size", Region.HEAD, "The eyes and their lids"),
        slider("head.eyeHeight", "Eye height", Region.HEAD, "Higher or lower on the face"),
        choice("head.noseShape", "Nose shape", Region.HEAD, "${SHAPES} shapes", NOSES),
        slider("head.noseLength", "Nose length", Region.HEAD, "Bridge to tip"),
        slider("head.noseSize", "Nose size", Region.HEAD, "The whole nose"),
        slider("head.noseWidth", "Nose width", Region.HEAD, "Across the nostrils"),
        choice("head.lipShape", "Lip shape", Region.HEAD, "${SHAPES} shapes", LIPS),
        slider("head.lipSize", "Lip size", Region.HEAD, "Fullness of both lips"),
        slider("head.lipWidth", "Lip width", Region.HEAD, "Corner to corner"),
        choice("head.earShape", "Ear shape", Region.HEAD, "${SHAPES} shapes", EARS),
        slider("head.earSize", "Ear size", Region.HEAD, "Both ears"),
        choice("head.headShape", "Head shape", Region.HEAD, "${SHAPES} shapes", HEADS),
        slider("head.headSize", "Head size", Region.HEAD, "The whole head"),
        slider("head.jawWidth", "Jaw width", Region.HEAD, "Width at the jaw"),
        slider("head.chinLength", "Chin length", Region.HEAD, "Longer or shorter chin"),
        slider("head.cheekbones", "Cheekbones", Region.HEAD, "Flatter or more prominent"),

        choice("face.shape", "Face shape", Region.FACE, "$FACE_SHAPES shapes", FACES),
        slider("face.width", "Face width", Region.FACE, "The whole face, temple to jaw"),
        slider("face.length", "Face length", Region.FACE, "Eyes to chin"),
        slider("face.foreheadHeight", "Forehead height", Region.FACE, "Brows to hairline"),
        slider("face.foreheadWidth", "Forehead width", Region.FACE, "Across the forehead"),
        slider("face.browRidge", "Brow ridge", Region.FACE, "Flatter or more prominent brow bone"),
        slider("face.temples", "Temple width", Region.FACE, "Fuller or narrower temples"),
        slider("face.cheekFullness", "Cheek fullness", Region.FACE, "Fuller or leaner cheeks"),
        slider("face.cheekHollows", "Cheek hollows", Region.FACE, "The hollow under the cheekbone"),
        slider("face.jawDefinition", "Jaw definition", Region.FACE, "Softer or sharper jawline"),
        slider("face.jawAngle", "Jaw angle height", Region.FACE, "Where the jaw turns under the ear"),
        slider("face.chinWidth", "Chin width", Region.FACE, "Narrower or broader chin"),
        slider("face.chinProjection", "Chin projection", Region.FACE, "Receding or projecting chin"),
        slider("face.midface", "Midface length", Region.FACE, "Eyes to mouth"),
        slider("face.philtrum", "Philtrum length", Region.FACE, "Nose to upper lip"),
        slider("face.dimples", "Dimples", Region.FACE, "Cheek dimples by the mouth"),

        slider("neck.width", "Neck width", Region.NECK, "Side to side"),
        slider("neck.thickness", "Neck thickness", Region.NECK, "Front to back"),
        slider("neck.length", "Neck length", Region.NECK, "Longer or shorter"),
        choice("neck.shape", "Neck shape", Region.NECK, "${SHAPES} shapes", NECKS),

        slider("shoulders.width", "Shoulder width", Region.SHOULDERS, "Broader or narrower"),
        slider("shoulders.height", "Shoulder height", Region.SHOULDERS, "Raised or dropped"),
        choice("shoulders.shape", "Shoulder shape", Region.SHOULDERS, "${SHAPES} shapes", SHOULDERS),

        slider("arms.length", "Arm length", Region.ARMS, "Shoulder to fingertip"),
        slider("arms.width", "Arm width", Region.ARMS, "Upper arm and forearm"),
        slider("arms.forearm", "Forearm width", Region.ARMS, "The forearm alone"),
        slider("arms.hand", "Hand size", Region.ARMS, "Both hands"),
        choice("arms.muscle", "Arm muscle", Region.ARMS, "${SHAPES} muscle types", ARM_MUSCLES),
        choice("arms.shape", "Arm shape", Region.ARMS, "${SHAPES} shapes", ARM_SHAPES),

        slider("fingers.length", "Finger length", Region.FINGERS, "All four fingers"),
        slider("fingers.thumbLength", "Thumb length", Region.FINGERS, "Both thumbs"),
        slider("fingers.width", "Finger width", Region.FINGERS, "All four fingers"),
        slider("fingers.thumbWidth", "Thumb width", Region.FINGERS, "Both thumbs"),
        choice("fingers.shape", "Finger and thumb shape", Region.FINGERS, "${SHAPES} shapes", FINGERS),

        slider("chest.width", "Chest width", Region.CHEST, "The ribcage, side to side"),
        slider("chest.height", "Chest height", Region.CHEST, "Higher or lower chest"),
        slider("chest.depth", "Chest depth", Region.CHEST, "The ribcage, front to back"),
        choice("chest.cup", "Breast size", Region.CHEST, "By cup", CUPS),
        choice("chest.breastShape", "Breast shape", Region.CHEST, "${SHAPES} shapes", BREASTS),
        slider("chest.breastHeight", "Breast placement: height", Region.CHEST, "Higher or lower"),
        slider("chest.breastSpacing", "Breast placement: spacing", Region.CHEST, "Closer or wider apart"),
        slider("chest.breastProjection", "Breast projection", Region.CHEST, "How far they project"),
        slider("chest.breastLift", "Breast lift", Region.CHEST, "Fuller above or below"),

        choice("abs.type", "Stomach type", Region.ABS, "Thin, flat, toned, athletic, ripped and more", STOMACH_TYPES),
        slider("abs.definition", "Muscle definition", Region.ABS, "For toned, athletic and ripped stomachs"),
        slider("abs.width", "Stomach width", Region.ABS, "Side to side"),
        slider("abs.height", "Stomach height", Region.ABS, "Where the fullness sits"),
        slider("abs.length", "Stomach length", Region.ABS, "Ribs to hips"),
        slider("abs.waist", "Waist size", Region.ABS, "All the way round"),
        choice("abs.waistShape", "Waist shape", Region.ABS, "${SHAPES} shapes", WAISTS),
        slider("abs.navel", "Navel depth", Region.ABS, "Shallower or deeper"),

        slider("hips.width", "Hip width", Region.HIPS, "Side to side"),
        slider("hips.length", "Hip length", Region.HIPS, "How far the hips extend down"),
        choice("hips.shape", "Hip shape", Region.HIPS, "${SHAPES} shapes", HIP_SHAPES),
        slider("hips.buttSize", "Butt size", Region.HIPS, "The whole butt"),
        slider("hips.buttWidth", "Butt width", Region.HIPS, "Side to side"),
        slider("hips.buttLength", "Butt length", Region.HIPS, "Top to bottom"),
        slider("hips.buttLift", "Butt lift", Region.HIPS, "Higher or lower"),
        choice("hips.buttShape", "Butt shape", Region.HIPS, "${SHAPES} shapes", BUTTS),

        slider("legs.length", "Leg length", Region.LEGS, "Hip to ankle"),
        slider("legs.thighWidth", "Thigh width", Region.LEGS, "Both thighs"),
        slider("legs.thighGap", "Thigh gap", Region.LEGS, "Space between the thighs"),
        slider("legs.thighHeight", "Thigh height", Region.LEGS, "Hip to knee"),
        choice("legs.thighShape", "Thigh shape", Region.LEGS, "${SHAPES} shapes", THIGHS),
        slider("legs.calfSize", "Calf size", Region.LEGS, "The calf muscle"),
        slider("legs.calfWidth", "Calf width", Region.LEGS, "The whole lower leg"),
        slider("legs.calfLength", "Calf length", Region.LEGS, "Knee to ankle"),
        slider("legs.calfHeight", "Calf height", Region.LEGS, "Where the calf peaks"),
        choice("legs.calfShape", "Calf shape", Region.LEGS, "${SHAPES} shapes", CALVES),

        slider("feet.size", "Foot size", Region.FEET, "Shoe size") { v, s ->
            shoeSize(footLengthCm(baseFootCm, v), s.choice("feet.standard"))
        },
        choice("feet.standard", "Size standard", Region.FEET, "How foot size is shown", SIZE_STANDARDS),
        slider("feet.width", "Foot width", Region.FEET, "Narrow to wide"),
        slider("feet.arch", "Arch height", Region.FEET, "Flatter or higher arch"),
        slider("feet.heel", "Heel size", Region.FEET, "The heel"),
        choice("feet.shape", "Foot shape", Region.FEET, "${SHAPES} shapes", FEET),

        slider("toes.bigSize", "Big toe size", Region.TOES, "Both big toes"),
        choice("toes.bigShape", "Big toe shape", Region.TOES, "${SHAPES} shapes", BIG_TOES),
        slider("toes.pinkySize", "Pinky toe size", Region.TOES, "Both pinky toes"),
        choice("toes.pinkyShape", "Pinky toe shape", Region.TOES, "${SHAPES} shapes", PINKY_TOES),
        slider("toes.size", "Toe size", Region.TOES, "All the toes"),
        slider("toes.length", "Toe length", Region.TOES, "All the toes"),
        choice("toes.shape", "Toe shape", Region.TOES, "${SHAPES} shapes", TOES),
    )

    private val byId = modifiers.associateBy { it.id }

    fun modifier(id: String): Modifier? = byId[id]

    fun inRegion(region: Region): List<Modifier> = modifiers.filter { it.region == region }

    /** A search hit: a modifier, or one named option of a choice. */
    class Hit(val modifier: Modifier, val option: Int? = null)

    fun search(query: String): List<Hit> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        fun matches(text: String) = words.all { text.lowercase().contains(it) }
        val out = ArrayList<Hit>()
        modifiers.forEach { m ->
            if (matches("${m.name} ${m.region.label} ${m.blurb}")) out += Hit(m)
        }
        modifiers.filterIsInstance<Modifier.Choice>().forEach { m ->
            m.options.forEachIndexed { i, o -> if (i > 0 && matches("$o ${m.name}")) out += Hit(m, i) }
        }
        return out.take(400)
    }
}
