package com.prism.launcher.science

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The physics behind the string-theory lessons and the String Lab.
 *
 * ## What this is, honestly
 *
 * The exact mass formulas of the simplest string theory there is — the bosonic string, with one
 * of its extra dimensions curled into a circle — in units where the string length √α′ is 1. Those
 * formulas are real and every number shown is computed from them. But string theory as a whole has
 * never been tested by experiment, the bosonic string has a tachyon that the superstring removes,
 * and nothing here produces an electron or a quark: the light states it gives are the graviton,
 * photon-like gauge bosons and scalars. The lab says so on screen, permanently.
 *
 * ## The formulas
 *
 * Closed string on a circle of radius R, with momentum number n and winding number w, and
 * left/right oscillator levels N and Ñ:
 *
 *     M² = (n/R)² + (wR)² + 2(N + Ñ − 2),   with the level-matching rule  N − Ñ = n·w
 *
 * Open string with its ends on D-branes a distance d apart:
 *
 *     M² = (n/R)² + (d/2π)² + N − 1
 *
 * T-duality: R → 1/R with n ↔ w leaves every closed-string mass unchanged.
 */
object StringTheory {

    enum class Kind { CLOSED, OPEN }

    /** Which way a side's oscillations point: into the big dimensions, or around the hidden circle. */
    enum class Polar { SPACE, CIRCLE }

    const val HARMONICS = 4
    const val MAX_QUANTA = 3
    const val MIN_RADIUS = 0.25
    const val MAX_RADIUS = 4.0
    const val MAX_NUMBER = 3

    data class State(
        val kind: Kind = Kind.CLOSED,
        /** Occupation of harmonics 1…[HARMONICS] for the left-moving waves (or the open string). */
        val left: List<Int> = listOf(1, 0, 0, 0),
        /** Right-moving occupations; closed strings only. */
        val right: List<Int> = listOf(1, 0, 0, 0),
        val leftPolar: Polar = Polar.SPACE,
        val rightPolar: Polar = Polar.SPACE,
        val radius: Double = 1.6,
        val momentum: Int = 0,
        val winding: Int = 0,
        /** Relative tension: sets the string's mass scale and its pitch, not the formulas. */
        val tension: Double = 1.0,
        /** Open strings: how far apart the two D-branes their ends sit on are, in string lengths. */
        val separation: Double = 0.0,
    ) {
        val levelLeft: Int get() = left.withIndex().sumOf { (i, m) -> (i + 1) * m }
        val levelRight: Int get() = if (kind == Kind.OPEN) 0 else right.withIndex().sumOf { (i, m) -> (i + 1) * m }
        val quantaLeft: Int get() = left.sum()
        val quantaRight: Int get() = if (kind == Kind.OPEN) 0 else right.sum()

        fun withLeft(k: Int, m: Int) = copy(left = left.toMutableList().also { it[k] = m.coerceIn(0, MAX_QUANTA) })
        fun withRight(k: Int, m: Int) = copy(right = right.toMutableList().also { it[k] = m.coerceIn(0, MAX_QUANTA) })
    }

    enum class Category { INVALID, TACHYON, GRAVITON, GAUGE, CHARGED_GAUGE, SCALAR, MASSIVE }

    data class Reading(
        val massSquared: Double,
        /** In string units (1/√α′); √(M²), or 0 for a tachyon. */
        val mass: Double,
        val spin: Int,
        val levelMatched: Boolean,
        val chargeMomentum: Int,
        val chargeWinding: Int,
        val category: Category,
        val label: String,
        val detail: String,
    ) {
        val massless: Boolean get() = levelMatched && abs(massSquared) < MASSLESS
    }

    private const val MASSLESS = 2.5e-3

    fun massSquared(s: State): Double = when (s.kind) {
        Kind.CLOSED -> {
            val n = s.momentum / s.radius
            val w = s.winding * s.radius
            n * n + w * w + 2.0 * (s.levelLeft + s.levelRight - 2)
        }
        Kind.OPEN -> {
            val n = s.momentum / s.radius
            val d = s.separation / (2 * PI)
            n * n + d * d + s.levelLeft - 1
        }
    }

    fun levelMatched(s: State): Boolean =
        s.kind == Kind.OPEN || s.levelLeft - s.levelRight == s.momentum * s.winding

    /** The largest spin the state can carry: one unit per oscillator quantum pointing into space. */
    fun spin(s: State): Int {
        val l = if (s.leftPolar == Polar.SPACE) s.quantaLeft else 0
        val r = if (s.kind == Kind.CLOSED && s.rightPolar == Polar.SPACE) s.quantaRight else 0
        return l + r
    }

    fun read(s: State): Reading {
        val m2 = massSquared(s)
        val matched = levelMatched(s)
        val spin = spin(s)
        val mass = if (m2 > 0) sqrt(m2) else 0.0
        val massless = abs(m2) < MASSLESS
        val n = s.momentum
        val w = if (s.kind == Kind.CLOSED) s.winding else 0

        fun r(cat: Category, label: String, detail: String) =
            Reading(m2, mass, spin, matched, n, w, cat, label, detail)

        if (!matched) return r(
            Category.INVALID, "Not a physical string",
            "The left- and right-moving waves don't balance. A closed string has no special point, and that " +
                "needs N − Ñ = n·w (here ${s.levelLeft} − ${s.levelRight} ≠ ${s.momentum}·${s.winding}). " +
                "Change the harmonics, the momentum or the winding.",
        )
        if (m2 < -MASSLESS) return r(
            Category.TACHYON, "Tachyon (M² < 0)",
            "A negative mass² means the vacuum is unstable: this state signals that the bosonic string is not " +
                "the final theory. Adding supersymmetry (the superstring) removes it.",
        )
        if (massless) {
            return when {
                s.kind == Kind.CLOSED && spin >= 2 -> r(
                    Category.GRAVITON, "Massless spin 2 · graviton-like",
                    "Every closed string theory has this state. It behaves like the particle of gravity, which is " +
                        "why string theory is a candidate theory of quantum gravity. (The same vibration also " +
                        "gives a scalar, the dilaton, and an antisymmetric field.)",
                )
                spin == 1 && s.kind == Kind.OPEN -> r(
                    Category.GAUGE, "Massless spin 1 · photon-like",
                    "An open string whose ends sit on one D-brane gives a gauge boson that lives on the brane, like " +
                        "the photon. Stacks of branes give the richer forces of particle physics.",
                )
                spin == 1 && (n != 0 || w != 0) -> r(
                    Category.CHARGED_GAUGE, "Massless charged spin 1 · W-like",
                    "This only happens at the self-dual radius R = 1. Momentum and winding cancel the oscillator " +
                        "energy, giving a charged force carrier, and the circle's U(1) grows into SU(2).",
                )
                spin == 1 -> r(
                    Category.GAUGE, "Massless spin 1 · photon-like",
                    "One side vibrates into space and the other around the hidden circle. Seen from the big " +
                        "dimensions this acts like a photon: the Kaluza–Klein idea of a force made from geometry.",
                )
                else -> r(
                    Category.SCALAR, "Massless spin 0 · scalar",
                    if (s.kind == Kind.OPEN) "The brane's own wobble: a scalar field that moves the brane around."
                    else "A scalar field. Vibrating around the circle on both sides gives the field that sets the " +
                        "circle's size (a modulus).",
                )
            }
        }
        val scale = "≈ ${fmt(mass * sqrt(s.tension))} string masses"
        val extra = when {
            s.kind == Kind.OPEN && s.separation > 0 && s.levelLeft == 1 && spin == 1 ->
                " Pulling the branes apart gave this gauge boson its mass: string theory's picture of the Higgs mechanism, W-like."
            s.kind == Kind.OPEN && s.separation > 0 ->
                " Stretched between two branes, it carries charge +1 under one brane and −1 under the other."
            else -> ""
        }
        val label = if (s.kind == Kind.OPEN && s.separation > 0 && s.levelLeft == 1 && spin == 1) {
            "Massive spin 1 · W-like"
        } else "Massive spin $spin"
        return r(
            Category.MASSIVE, label,
            "A heavy state, $scale. If strings are near the Planck scale that is around 10¹⁸ GeV, far heavier " +
                "than any particle seen.$extra",
        )
    }

    /** T-duality: big circle ↔ small circle, momentum ↔ winding. */
    fun dual(s: State): State = s.copy(radius = 1.0 / s.radius, momentum = s.winding, winding = s.momentum)

    fun fmt(v: Double): String {
        val r = (v * 100).roundToInt() / 100.0
        val t = r.toString()
        return if (t.endsWith(".0")) t.dropLast(2) else t
    }

    /** The radius slider is logarithmic so 0.25 and 4 (a T-dual pair) are equally far from 1. */
    fun radiusFromSlider(f: Double): Double {
        val v = Math.exp(ln(MIN_RADIUS) + (ln(MAX_RADIUS) - ln(MIN_RADIUS)) * f.coerceIn(0.0, 1.0))
        // Snap near the self-dual radius and the simple fractions so challenges are reachable.
        listOf(0.25, 0.5, 1.0, 2.0, 4.0, 1.5, 0.75).forEach { if (abs(v - it) / it < 0.03) return it }
        return (v * 100).roundToInt() / 100.0
    }

    fun sliderFromRadius(r: Double): Double =
        (ln(r) - ln(MIN_RADIUS)) / (ln(MAX_RADIUS) - ln(MIN_RADIUS))

    // ── Challenges ─────────────────────────────────────────────────────────────────

    class Challenge(
        val id: String,
        val title: String,
        val goal: String,
        val hint: String,
        /** Where the lab starts when the challenge is picked. */
        val start: State,
        val check: (State, Reading) -> Boolean,
    )

    private val T_DUAL_START = State(
        kind = Kind.CLOSED, left = listOf(1, 0, 0, 0), right = listOf(1, 0, 0, 0),
        radius = 2.0, momentum = 1, winding = 0,
    )

    val CHALLENGES: List<Challenge> = listOf(
        Challenge(
            "graviton", "Make a graviton",
            "Build a massless spin-2 closed string.",
            "Closed string, no momentum or winding, one quantum of the first harmonic on each side, both pointing into space.",
            State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0)),
        ) { s, r -> s.kind == Kind.CLOSED && r.massless && r.spin == 2 },
        Challenge(
            "tachyon", "Meet the tachyon",
            "Find the state with negative mass² — the flaw the superstring fixes.",
            "A closed string with no vibration at all.",
            State(),
        ) { _, r -> r.category == Category.TACHYON },
        Challenge(
            "brane_photon", "Photon on a brane",
            "Make a massless spin-1 open string.",
            "Open string, both ends on the same brane (separation 0), one quantum of the first harmonic pointing into space.",
            State(kind = Kind.OPEN, left = listOf(0, 0, 0, 0)),
        ) { s, r -> s.kind == Kind.OPEN && r.massless && r.spin == 1 },
        Challenge(
            "kk_photon", "A force from geometry",
            "Make a massless spin-1 closed string with no momentum or winding.",
            "One side vibrates into space, the other around the hidden circle.",
            State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0)),
        ) { s, r -> s.kind == Kind.CLOSED && r.massless && r.spin == 1 && s.momentum == 0 && s.winding == 0 },
        Challenge(
            "charge2", "Charge 2",
            "Make a physical closed string with momentum charge 2 around the circle.",
            "Momentum n = 2 is the charge. Keep N − Ñ = n·w, which with no winding means equal levels on both sides.",
            State(),
        ) { s, r -> s.kind == Kind.CLOSED && r.levelMatched && abs(s.momentum) == 2 },
        Challenge(
            "wind2", "Wrap it twice",
            "Make a physical closed string wound twice around the hidden circle.",
            "Winding w = 2. If you also add momentum, the levels must differ by n·w.",
            State(),
        ) { s, r -> s.kind == Kind.CLOSED && r.levelMatched && abs(s.winding) == 2 },
        Challenge(
            "tdual", "Find the T-dual",
            "This string has R = 2 and momentum 1. Find a different-looking string with exactly the same mass.",
            "Invert the radius and swap momentum with winding.",
            T_DUAL_START,
        ) { s, r ->
            s.kind == Kind.CLOSED && abs(s.radius - 0.5) < 0.02 && s.momentum == 0 && abs(s.winding) == 1 &&
                r.levelMatched && abs(r.massSquared - massSquared(T_DUAL_START)) < 1e-6 &&
                s.left == T_DUAL_START.left && s.right == T_DUAL_START.right
        },
        Challenge(
            "su2", "The self-dual radius",
            "Make a massless spin-1 string that carries both momentum and winding.",
            "n = w = 1 needs N − Ñ = 1. Then find the radius where (1/R − R)² is zero.",
            State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0), radius = 1.6),
        ) { s, r -> s.kind == Kind.CLOSED && r.massless && r.spin == 1 && s.momentum != 0 && s.winding != 0 },
        Challenge(
            "w_boson", "Give a force carrier mass",
            "Make a massive spin-1 open string by pulling the branes apart.",
            "Open string, one first-harmonic quantum into space, then increase the brane separation.",
            State(kind = Kind.OPEN),
        ) { s, r -> s.kind == Kind.OPEN && s.separation > 0.05 && r.category == Category.MASSIVE && r.spin == 1 },
        Challenge(
            "spin3", "Spin 3",
            "Make a physical closed string with spin 3.",
            "Three quanta pointing into space, shared between the sides. Unequal levels need n·w to make up the difference.",
            State(),
        ) { s, r -> s.kind == Kind.CLOSED && r.levelMatched && r.spin == 3 },
    )

    // ── Lessons ────────────────────────────────────────────────────────────────────

    enum class Scene { GUITAR, OPEN_CLOSED, PROPERTIES, HOSE, DUALITY, M_THEORY, PANTS }

    class Step(
        val heading: String,
        val body: String,
        val math: String,
        val scene: Scene,
        /** The string the scene shows, when it shows one. */
        val state: State = State(),
        /** A scene-specific dial, such as the guitar harmonic. */
        val dial: Int = 1,
    )

    class Lesson(val id: String, val title: String, val blurb: String, val steps: List<Step>)

    val HONEST_NOTE =
        "String theory hasn't been confirmed by experiment. These lessons show its real mathematics as a model, " +
            "not established fact about our universe."

    val LESSONS: List<Lesson> = listOf(
        Lesson(
            "guitar", "1 · A string that sings", "Harmonics, and energy becoming mass",
            listOf(
                Step(
                    "Pluck a guitar string",
                    "A guitar string can only vibrate in certain patterns: the whole string swinging, or two halves, or three thirds. " +
                        "Each pattern is a harmonic, and each sounds a different note. Tap ▶ to hear the one on screen.",
                    "A string fixed at both ends supports standing waves y(x,t) = A·sin(kπx/L)·cos(ω_k t) with ω_k = kπv/L, k = 1, 2, 3… " +
                        "Only whole numbers of half-wavelengths fit.",
                    Scene.GUITAR, dial = 1,
                ),
                Step(
                    "Higher harmonics carry more energy",
                    "The second harmonic wiggles twice as fast as the first, the third three times as fast. Faster wiggling means " +
                        "more energy stored in the string.",
                    "Energy of a mode grows with its frequency: in quantum mechanics each quantum of harmonic k carries E = ħω_k, " +
                        "so energy ∝ k.",
                    Scene.GUITAR, dial = 2,
                ),
                Step(
                    "Energy is mass",
                    "Einstein's E = mc² says energy and mass are the same thing in different units. String theory's central idea: " +
                        "a particle is a tiny string, and how it vibrates sets its mass. A busier vibration is a heavier particle.",
                    "For a string, M² grows with the total oscillator level N = Σ k·m_k (m_k quanta in harmonic k). " +
                        "Open string: M² = N − 1 in units of the string scale 1/α′.",
                    Scene.GUITAR, dial = 3,
                ),
                Step(
                    "Mixing harmonics",
                    "Real strings vibrate in several harmonics at once, and their shape is the sum. A particle-string can do the same: " +
                        "every combination is a different particle. Most are enormously heavy; only a few are light.",
                    "A general state is a product of oscillators α₋ₖ acting on the ground state; its level is N = Σ k·m_k and " +
                        "its spin can be up to the number of quanta pointing into space.",
                    Scene.GUITAR, dial = 13,
                ),
            ),
        ),
        Lesson(
            "open_closed", "2 · Open and closed strings", "Loops, ends, and D-branes",
            listOf(
                Step(
                    "Two kinds of string",
                    "A string can be a loop (closed) or a piece with two ends (open). Closed strings can float anywhere. " +
                        "Open strings need somewhere for their ends to sit.",
                    "Closed: X(σ+2π) = X(σ). Open: σ ∈ [0, π] with boundary conditions at each end.",
                    Scene.OPEN_CLOSED, dial = 0,
                ),
                Step(
                    "D-branes: where ends live",
                    "The surfaces open-string ends stick to are called D-branes, short for Dirichlet membranes. A brane can have any " +
                        "number of dimensions: our whole visible universe might be one.",
                    "Along the brane the ends move freely (Neumann: ∂σX = 0). Across it they are pinned (Dirichlet: X fixed). " +
                        "A Dp-brane has p space dimensions.",
                    Scene.OPEN_CLOSED, dial = 1,
                ),
                Step(
                    "Why gravity might be weak",
                    "Open strings give forces like light, and they stay stuck on the brane. Closed strings give gravity, and they can " +
                        "leave it. If gravity leaks into extra dimensions, that could help explain why it's so much weaker than the other forces.",
                    "The massless open string is a vector A_μ on the brane (spin 1); the massless closed string includes g_μν (spin 2) in the bulk.",
                    Scene.OPEN_CLOSED, dial = 2,
                ),
            ),
        ),
        Lesson(
            "properties", "3 · Vibration becomes properties", "Mass, spin and charge",
            listOf(
                Step(
                    "Mass from vibration energy",
                    "The more energy in the vibration, the heavier the particle. Strings are so stiff that even one extra quantum " +
                        "adds a huge mass, so the particles we could see would come only from the lightest, massless states.",
                    "Closed: M² = 2(N + Ñ − 2)/α′. Left- and right-moving waves contribute N and Ñ separately.",
                    Scene.PROPERTIES, State(left = listOf(2, 0, 0, 0), right = listOf(2, 0, 0, 0)),
                ),
                Step(
                    "Spin from which way it vibrates",
                    "Each quantum of vibration pointing into ordinary space can carry one unit of spin. One on each side of a closed " +
                        "string gives spin 2: a massless spin-2 state like the graviton.",
                    "α₋₁^μ α̃₋₁^ν |0⟩ is massless at N = Ñ = 1. Its symmetric traceless part is the graviton g_μν.",
                    Scene.PROPERTIES, State(),
                ),
                Step(
                    "Charge from hidden motion",
                    "If a vibration points around a hidden curled-up dimension instead, then from our point of view it looks like a " +
                        "force carrier: one side into space and one around the circle gives a massless spin-1, photon-like state.",
                    "α₋₁^μ α̃₋₁^y |0⟩ with y the compact direction: a vector field A_μ = g_μy. This is the Kaluza–Klein mechanism.",
                    Scene.PROPERTIES, State(rightPolar = Polar.CIRCLE),
                ),
                Step(
                    "Charge from moving around the circle",
                    "Moving around the hidden circle can look like electric charge to us. A string travelling around it with momentum n " +
                        "carries charge n under that photon-like force.",
                    "Momentum around a circle is quantised, p = n/R, and couples to A_μ = g_μy with charge n.",
                    Scene.PROPERTIES, State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0), momentum = 2, radius = 1.5),
                ),
            ),
        ),
        Lesson(
            "hose", "4 · Hidden dimensions", "The garden hose, momentum and winding",
            listOf(
                Step(
                    "The garden hose",
                    "From far away a garden hose looks like a line: one dimension. Up close, an ant can also walk around it. String theory " +
                        "needs extra dimensions, and they could be curled up this small and go unnoticed.",
                    "Consistency fixes the dimension: 26 for the bosonic string, 10 for the superstring, 11 for M-theory. " +
                        "Here one extra direction is a circle of radius R.",
                    Scene.HOSE, State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0)),
                ),
                Step(
                    "Momentum around the circle",
                    "A string can travel around the circle. Like a wave on a ring, only whole numbers of wavelengths fit, so this momentum " +
                        "comes in steps. On a small circle each step costs a lot of energy.",
                    "p = n/R gives M² ⊃ (n/R)². Small R makes momentum states heavy.",
                    Scene.HOSE, State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0), momentum = 1, radius = 0.75),
                ),
                Step(
                    "Winding: something only strings can do",
                    "A loop of string can also wrap around the circle, like a rubber band around the hose. Stretching costs energy, so on a big " +
                        "circle winding is expensive. A point particle can't do this at all.",
                    "Winding w adds tension energy: M² ⊃ (wR)². Big R makes winding states heavy.",
                    Scene.HOSE, State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0), winding = 1, radius = 2.0),
                ),
                Step(
                    "T-duality: big equals small",
                    "Swap a big circle for a small one, and momentum for winding, and every mass stays the same. Strings can't tell a circle " +
                        "of radius 2 from one of radius ½, which suggests there may be a smallest meaningful size.",
                    "(n/R)² + (wR)² is unchanged under R → α′/R, n ↔ w. The self-dual radius R = √α′ is special: extra massless states appear there.",
                    Scene.DUALITY, State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0), momentum = 1, radius = 2.0),
                ),
            ),
        ),
        Lesson(
            "m_theory", "5 · Five theories and M-theory", "Eleven dimensions and membranes",
            listOf(
                Step(
                    "Five superstring theories",
                    "Adding supersymmetry removes the tachyon and brings in matter-like particles. That gives exactly five consistent theories in " +
                        "ten dimensions: Type I, Type IIA, Type IIB, and two heterotic theories. Five answers is four too many for a theory of everything.",
                    "Type I (open + closed, SO(32)), IIA and IIB (closed, differing chirality), heterotic SO(32) and E₈×E₈.",
                    Scene.M_THEORY, dial = 0,
                ),
                Step(
                    "They are all connected",
                    "Dualities like T-duality, and S-duality (strong ↔ weak coupling), turn each theory into another. They look like five corners of " +
                        "one bigger theory, called M-theory.",
                    "IIA ↔ IIB and HO ↔ HE by T-duality; Type I ↔ HO and IIB ↔ IIB by S-duality, g_s → 1/g_s.",
                    Scene.M_THEORY, dial = 1,
                ),
                Step(
                    "An eleventh dimension",
                    "When Type IIA is strongly coupled, an eleventh dimension appears, a circle that grows with the coupling. M-theory lives in 11 " +
                        "dimensions, and its basic objects are membranes (M2-branes) rather than strings.",
                    "R₁₁ = g_s·√α′. At low energy M-theory becomes 11-dimensional supergravity.",
                    Scene.M_THEORY, dial = 2,
                ),
                Step(
                    "Strings are wrapped membranes",
                    "Wrap a membrane around that small eleventh circle and from far away it looks like a string. Shrink the circle and you get " +
                        "back the IIA string. Nobody yet knows M-theory's full equations: it's an important open problem.",
                    "An M2-brane wrapped on the M-theory circle gives the IIA fundamental string, with tension T_F1 = 2πR₁₁·T_M2.",
                    Scene.M_THEORY, dial = 3,
                ),
            ),
        ),
        Lesson(
            "pants", "6 · How strings interact", "Worldsheets and the pants diagram",
            listOf(
                Step(
                    "A string sweeps out a tube",
                    "A point particle traces a line through time. A loop of string traces a tube, called its worldsheet. Time runs upwards here.",
                    "The string's motion minimises the area of its worldsheet (the Nambu–Goto action S = −T ∫ dA).",
                    Scene.PANTS, dial = 0,
                ),
                Step(
                    "Joining is smooth",
                    "When two closed strings merge, their tubes join like a pair of trousers. Unlike the sharp corner where two particle lines meet, " +
                        "there's no single place where it happens: it depends on how you slice time.",
                    "The pants diagram is a smooth surface. Its interaction strength is the string coupling g_s.",
                    Scene.PANTS, dial = 1,
                ),
                Step(
                    "Why smoothness matters",
                    "Sharp particle vertices cause infinities when gravity is made quantum. Smooth worldsheets spread the interaction out, " +
                        "and those infinities don't appear, which is one of the strongest reasons people take strings seriously.",
                    "String amplitudes are sums over worldsheet surfaces of genus g weighted by g_s^(2g−2); each order is finite.",
                    Scene.PANTS, dial = 2,
                ),
            ),
        ),
    )

    // ── 3D scenes ──────────────────────────────────────────────────────────────────

    private const val CYAN = 0xFF4FD8FF.toInt()
    private const val MAGENTA = 0xFFFF5FD2.toInt()
    private const val GOLD = 0xFFFFC94A.toInt()
    private const val GRID = 0x664A5A80
    private const val BRANE = 0x553D7BFF
    private const val WHITE = 0xFFEFF3FF.toInt()

    /** Visual radius of the hidden circle for a physical radius R. */
    fun visualRadius(r: Double): Float = (0.25 + 0.55 * sqrt(r)).toFloat().coerceIn(0.3f, 1.4f)

    /** The String Lab scene. [t] in seconds. */
    fun labScene(s: State, t: Float): List<Stroke3> {
        val out = ArrayList<Stroke3>()
        if (s.kind == Kind.CLOSED) {
            val rv = visualRadius(s.radius)
            cylinder(out, rv, 3.0f)
            out += closedString(s, t, rv)
        } else {
            out += openString(s, t)
        }
        return out
    }

    private fun cylinder(out: MutableList<Stroke3>, rv: Float, length: Float) {
        val rings = 9
        for (i in 0..rings) {
            val x = -length + 2 * length * i / rings
            out += ring(x, rv, GRID)
        }
        for (j in 0 until 12) {
            val a = 2 * PI.toFloat() * j / 12
            out += Stroke3(floatArrayOf(-length, rv * cos(a), rv * sin(a), length, rv * cos(a), rv * sin(a)), GRID, 1f)
        }
    }

    private fun ring(x: Float, r: Float, color: Int, width: Float = 1f): Stroke3 {
        val n = 40
        val p = FloatArray(n * 3)
        for (i in 0 until n) {
            val a = 2 * PI.toFloat() * i / n
            p[i * 3] = x; p[i * 3 + 1] = r * cos(a); p[i * 3 + 2] = r * sin(a)
        }
        return Stroke3(p, color, width, closed = true)
    }

    /** Displacement from the occupations: left-movers run one way, right-movers the other. */
    private fun wave(occ: List<Int>, sigma: Float, t: Float, sign: Float, amp: Float): Float {
        var v = 0f
        for (k in occ.indices) {
            val m = occ[k]
            if (m == 0) continue
            val kk = (k + 1).toFloat()
            v += m * amp / sqrt(kk) * sin(kk * sigma - sign * kk * 2.2f * t + k * 0.7f)
        }
        return v
    }

    private fun closedString(s: State, t: Float, rv: Float): Stroke3 {
        val n = 160
        val p = FloatArray(n * 3)
        val amp = (0.11f / sqrt(s.tension.toFloat())).coerceIn(0.05f, 0.2f)
        val drift = s.momentum * t * 0.9f
        val wound = s.winding != 0
        for (i in 0 until n) {
            val sigma = 2 * PI.toFloat() * i / n
            val l = wave(s.left, sigma, t, 1f, amp)
            val r = wave(s.right, sigma, t, -1f, amp)
            var radial = 0f; var along = 0f; var around = 0f
            if (s.leftPolar == Polar.SPACE) { radial += l; along += l * 0.6f } else around += l
            if (s.rightPolar == Polar.SPACE) { radial += r * 0.6f; along += r } else around += r
            val theta: Float
            val x: Float
            val rr: Float
            if (wound) {
                theta = s.winding * sigma + drift + around / rv
                x = 0.5f * sin(sigma) + along
                rr = rv + radial
            } else {
                val loop = 0.7f
                theta = drift + (loop * sin(sigma) + around) / rv
                x = loop * cos(sigma) + along
                rr = rv + 0.02f + radial.coerceAtLeast(-rv * 0.5f)
            }
            p[i * 3] = x; p[i * 3 + 1] = rr * cos(theta); p[i * 3 + 2] = rr * sin(theta)
        }
        return Stroke3(p, if (wound) GOLD else CYAN, 3.2f, closed = true, glow = true)
    }

    private fun openString(s: State, t: Float): List<Stroke3> {
        val out = ArrayList<Stroke3>()
        val half = (0.35f + s.separation.toFloat() * 0.18f).coerceAtMost(2.6f)
        val apart = s.separation > 0.01
        val planes = if (apart) listOf(-half, half) else listOf(-0.9f)
        planes.forEach { x -> out += brane(x) }
        val n = 90
        val p = FloatArray(n * 3)
        val amp = (0.16f / sqrt(s.tension.toFloat())).coerceIn(0.07f, 0.28f)
        val slide = s.momentum * 0.25f * sin(t * 1.3f)
        for (i in 0 until n) {
            val sigma = PI.toFloat() * i / (n - 1)
            var v = 0f
            for (k in s.left.indices) {
                val m = s.left[k]
                if (m == 0) continue
                val kk = (k + 1).toFloat()
                v += m * amp / sqrt(kk) * cos(kk * sigma) * cos(kk * 2.4f * t + k)
            }
            val bx: Float; val by: Float
            if (apart) {
                bx = -half + 2 * half * i / (n - 1); by = 0f
            } else {
                bx = -0.9f + 1.3f * sin(sigma); by = 0.9f * cos(sigma)
            }
            val y = by + slide + (if (s.leftPolar == Polar.SPACE) v else 0f)
            val z = if (s.leftPolar == Polar.CIRCLE) v else 0.15f * v
            p[i * 3] = bx; p[i * 3 + 1] = y; p[i * 3 + 2] = z
        }
        out += Stroke3(p, MAGENTA, 3.2f, glow = true)
        // The ends, sitting on the brane(s).
        out += Stroke3(floatArrayOf(p[0], p[1], p[2]), WHITE, 5f, glow = true)
        out += Stroke3(floatArrayOf(p[(n - 1) * 3], p[(n - 1) * 3 + 1], p[(n - 1) * 3 + 2]), WHITE, 5f, glow = true)
        return out
    }

    private fun brane(x: Float, size: Float = 1.6f, color: Int = BRANE): Stroke3 =
        Stroke3(
            floatArrayOf(x, -size, -size, x, size, -size, x, size, size, x, -size, size),
            0x885F95FF.toInt(), 1.2f, closed = true, fill = color,
        )

    /** The scene for a lesson step. */
    fun lessonScene(step: Step, t: Float): List<Stroke3> = when (step.scene) {
        Scene.GUITAR -> guitar(step.dial, t)
        Scene.OPEN_CLOSED -> openClosed(step.dial, t)
        Scene.PROPERTIES, Scene.HOSE -> labScene(step.state, t)
        Scene.DUALITY -> duality(t)
        Scene.M_THEORY -> mTheory(step.dial, t)
        Scene.PANTS -> pants(step.dial, t)
    }

    /** [dial] is a harmonic, or several as digits (13 = first and third). */
    fun guitarHarmonics(dial: Int): List<Int> = dial.toString().map { it - '0' }.filter { it in 1..6 }

    private fun guitar(dial: Int, t: Float): List<Stroke3> {
        val out = ArrayList<Stroke3>()
        val hs = guitarHarmonics(dial)
        val n = 120
        val len = 2.6f
        // The bridge and the nut.
        out += Stroke3(floatArrayOf(-len, -0.4f, 0f, -len, 0.4f, 0f), WHITE, 4f)
        out += Stroke3(floatArrayOf(len, -0.4f, 0f, len, 0.4f, 0f), WHITE, 4f)
        val p = FloatArray(n * 3)
        for (i in 0 until n) {
            val u = i / (n - 1f)
            var y = 0f
            hs.forEach { k -> y += 0.55f / k * sin(k * PI.toFloat() * u) * cos(k * 2.6f * t) }
            p[i * 3] = -len + 2 * len * u; p[i * 3 + 1] = y; p[i * 3 + 2] = 0f
        }
        out += Stroke3(p, GOLD, 3f, glow = true)
        // A faint envelope for each harmonic.
        hs.forEach { k ->
            val e = FloatArray(n * 3)
            for (i in 0 until n) {
                val u = i / (n - 1f)
                e[i * 3] = -len + 2 * len * u; e[i * 3 + 1] = 0.55f / k * sin(k * PI.toFloat() * u); e[i * 3 + 2] = -0.4f
            }
            out += Stroke3(e, 0x44FFC94A, 1f)
        }
        out += Stroke3(floatArrayOf(0f, -1.2f, 0f), WHITE, 1f, label = "harmonic " + hs.joinToString(" + "))
        return out
    }

    private fun openClosed(dial: Int, t: Float): List<Stroke3> {
        val out = ArrayList<Stroke3>()
        out += brane(-0.6f, 1.8f)
        out += Stroke3(floatArrayOf(-0.6f, 1.95f, 1.6f), 0xFF9DB8FF.toInt(), 1f, label = "D-brane")
        // An open string with both ends on the brane.
        val n = 70
        val p = FloatArray(n * 3)
        for (i in 0 until n) {
            val sg = PI.toFloat() * i / (n - 1)
            val wob = 0.12f * cos(2 * sg) * cos(3 * t)
            p[i * 3] = -0.6f + 1.1f * sin(sg)
            p[i * 3 + 1] = 0.7f * cos(sg) - 0.4f + wob
            p[i * 3 + 2] = 0.5f * sin(t * 0.7f) + wob
        }
        out += Stroke3(p, MAGENTA, 3f, glow = true)
        // A closed loop drifting away from the brane (gravity leaking into the bulk).
        val away = if (dial >= 2) (t * 0.6f) % 3f else 0.4f
        val c = FloatArray(60 * 3)
        for (i in 0 until 60) {
            val sg = 2 * PI.toFloat() * i / 60
            val r = 0.45f + 0.06f * sin(3 * sg - 3 * t)
            c[i * 3] = 1.2f + away; c[i * 3 + 1] = 0.9f + r * cos(sg); c[i * 3 + 2] = r * sin(sg)
        }
        out += Stroke3(c, CYAN, 3f, closed = true, glow = true)
        out += Stroke3(floatArrayOf(1.2f + away, 1.65f, 0f), CYAN, 1f, label = "closed")
        out += Stroke3(floatArrayOf(0.6f, -1.35f, 0f), MAGENTA, 1f, label = "open")
        return out
    }

    private fun duality(t: Float): List<Stroke3> {
        // Morph between R = 2 with momentum 1 and R = ½ with winding 1: same mass all along the way.
        val phase = (sin(t * 0.5f) + 1f) / 2f
        val big = State(left = listOf(0, 0, 0, 0), right = listOf(0, 0, 0, 0), momentum = 1, radius = 2.0)
        val small = dual(big)
        val s = if (phase < 0.5f) big else small
        val out = ArrayList<Stroke3>(labScene(s, t))
        val text = if (s === big) "R = 2 · momentum 1 · M² = ${fmt(massSquared(big))}"
        else "R = ½ · winding 1 · M² = ${fmt(massSquared(small))}"
        out += Stroke3(floatArrayOf(0f, -1.9f, 0f), WHITE, 1f, label = text)
        return out
    }

    private fun mTheory(dial: Int, t: Float): List<Stroke3> {
        val out = ArrayList<Stroke3>()
        if (dial <= 1) {
            val names = listOf("Type I", "IIA", "IIB", "Heterotic O", "Heterotic E")
            val pts = names.indices.map { i ->
                val a = 2 * PI.toFloat() * i / 5 + t * 0.15f
                floatArrayOf(1.9f * cos(a), 1.9f * sin(a), 0f)
            }
            pts.forEachIndexed { i, q ->
                out += Stroke3(q, GOLD, 9f, glow = true)
                out += Stroke3(floatArrayOf(q[0], q[1] + 0.35f, q[2]), WHITE, 1f, label = names[i])
                if (dial == 1) out += Stroke3(floatArrayOf(q[0], q[1], q[2], 0f, 0f, 0f), 0x99FFC94A.toInt(), 1.5f)
            }
            if (dial == 1) {
                out += Stroke3(floatArrayOf(0f, 0f, 0f), CYAN, 14f, glow = true)
                out += Stroke3(floatArrayOf(0f, -0.45f, 0f), CYAN, 1f, label = "M-theory")
            }
            return out
        }
        // A membrane wrapped around the eleventh-dimension circle; the circle shrinks into a string.
        val shrink = if (dial == 3) (0.55f + 0.45f * cos(t * 0.6f)).coerceAtLeast(0.05f) else 1f
        val r = 0.8f * shrink
        val n = 14
        for (i in 0..n) {
            val x = -2.6f + 5.2f * i / n
            val wob = 0.1f * sin(x * 2f + t * 2f)
            val ring = FloatArray(36 * 3)
            for (j in 0 until 36) {
                val a = 2 * PI.toFloat() * j / 36
                ring[j * 3] = x; ring[j * 3 + 1] = wob + r * cos(a); ring[j * 3 + 2] = r * sin(a)
            }
            out += Stroke3(ring, if (dial == 3 && shrink < 0.2f) CYAN else 0xAA6FE3FF.toInt(), 1.4f, closed = true)
        }
        for (j in 0 until 10) {
            val a = 2 * PI.toFloat() * j / 10
            val line = FloatArray(30 * 3)
            for (i in 0 until 30) {
                val x = -2.6f + 5.2f * i / 29
                val wob = 0.1f * sin(x * 2f + t * 2f)
                line[i * 3] = x; line[i * 3 + 1] = wob + r * cos(a); line[i * 3 + 2] = r * sin(a)
            }
            out += Stroke3(line, 0x886FE3FF.toInt(), 1f)
        }
        out += Stroke3(
            floatArrayOf(0f, -1.6f, 0f), WHITE, 1f,
            label = if (dial == 3) "membrane on a circle of radius ${fmt(shrink.toDouble())} → string" else "M2-brane around the 11th dimension",
        )
        return out
    }

    private fun pants(dial: Int, t: Float): List<Stroke3> {
        val out = ArrayList<Stroke3>()
        val rings = 16
        val bottom = -2.2f
        val top = 2.2f
        val crotch = if (dial == 0) top + 1f else 0f
        for (i in 0..rings) {
            val y = bottom + (top - bottom) * i / rings
            pantsSlice(y, crotch).forEach { out += Stroke3(it, 0x995FA8FF.toInt(), 1.2f, closed = true) }
        }
        // The strings themselves, moving up the worldsheet as time passes.
        val y = bottom + ((t * 0.55f) % 1f) * (top - bottom)
        pantsSlice(y, crotch).forEach { out += Stroke3(it, CYAN, 3.4f, closed = true, glow = true) }
        out += Stroke3(floatArrayOf(-2.4f, bottom, 0f, -2.4f, top, 0f), 0x88FFFFFF.toInt(), 1.2f)
        out += Stroke3(floatArrayOf(-2.4f, top + 0.25f, 0f), WHITE, 1f, label = "time")
        if (dial == 2) {
            // A point-particle vertex beside it, for contrast: three lines meeting at a sharp corner.
            val vx = 2.4f
            out += Stroke3(floatArrayOf(vx - 0.6f, bottom, 0f, vx, 0f, 0f, vx + 0.6f, bottom, 0f), GOLD, 2.4f)
            out += Stroke3(floatArrayOf(vx, 0f, 0f, vx, top, 0f), GOLD, 2.4f)
            out += Stroke3(floatArrayOf(vx, 0f, 0f), 0xFFFF6B6B.toInt(), 8f, glow = true)
            out += Stroke3(floatArrayOf(vx, top + 0.25f, 0f), GOLD, 1f, label = "particles: a sharp vertex")
        }
        return out
    }

    /** Horizontal slices of the pants surface: two circles below the crotch, merging into one above. */
    private fun pantsSlice(y: Float, crotch: Float): List<FloatArray> {
        val n = 48
        val r = 0.55f
        if (y < crotch - 0.05f) {
            val gap = 1.05f * min(1f, ((crotch - y) / 1.2f).coerceAtLeast(0f)).let { sqrt(it) }.coerceAtLeast(0.55f)
            return listOf(-gap, gap).map { cx ->
                FloatArray(n * 3).also { p ->
                    for (i in 0 until n) {
                        val a = 2 * PI.toFloat() * i / n
                        p[i * 3] = cx + r * cos(a); p[i * 3 + 1] = y; p[i * 3 + 2] = r * sin(a)
                    }
                }
            }
        }
        // Above the crotch: a peanut that relaxes into a circle.
        val k = ((y - crotch) / 1.4f).coerceIn(0f, 1f)
        return listOf(FloatArray(n * 3).also { p ->
            for (i in 0 until n) {
                val a = 2 * PI.toFloat() * i / n
                val stretch = 1.1f * (1 - k) + 0.75f * k
                val pinch = 1f - 0.45f * (1 - k) * cos(a).let { 1 - it * it }
                p[i * 3] = stretch * cos(a)
                p[i * 3 + 1] = y
                p[i * 3 + 2] = max(0.4f, 0.75f * pinch) * sin(a)
            }
        })
    }

    // ── Sound ──────────────────────────────────────────────────────────────────────

    /**
     * A short tone for a state or a set of harmonics: each occupied harmonic k sounds at k times the
     * fundamental, louder with more quanta. Tension raises the pitch, as on an instrument.
     */
    fun tone(harmonics: List<Int>, tension: Double, sampleRate: Int = 22050, seconds: Float = 1.4f): ShortArray {
        val n = (sampleRate * seconds).toInt()
        val out = ShortArray(n)
        val f0 = 196.0 * sqrt(tension)
        val total = harmonics.sum().coerceAtLeast(1)
        for (i in 0 until n) {
            val tt = i.toDouble() / sampleRate
            var v = 0.0
            harmonics.forEachIndexed { k, m ->
                if (m > 0) v += m.toDouble() / total * sin(2 * PI * f0 * (k + 1) * tt) / (1 + 0.25 * k)
            }
            // A plucked envelope: quick attack, exponential decay.
            val env = min(1.0, tt / 0.01) * Math.exp(-tt * 2.6)
            out[i] = (v * env * 0.55 * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    /** The harmonics a lab state sounds: both sides of a closed string together. */
    fun soundingHarmonics(s: State): List<Int> =
        (0 until HARMONICS).map { k -> s.left[k] + (if (s.kind == Kind.CLOSED) s.right[k] else 0) }
            .let { if (it.sum() == 0) listOf(1, 0, 0, 0) else it }
}
