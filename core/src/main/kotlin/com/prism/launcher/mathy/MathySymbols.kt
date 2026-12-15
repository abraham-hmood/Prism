package com.prism.launcher.mathy

import java.util.Locale

/**
 * The mathematical symbols Prism can recognize and write, in both directions: what a symbol looks
 * like, what it is called, and how it is said.
 *
 * ## Why this exists
 *
 * Mathy's own IDE converts TeX commands such as `\integral` into the character a mathematician
 * expects, and its answers are printed with ASCII (`x^2`, `diff(...)`). An assistant that answers a
 * calculus question in ASCII looks like a text box; one that answers `∫ 3x² dx` and can read that
 * answer aloud looks like it knows what it is doing. The two directions both matter: coming in, a
 * model or a person may write `∫`, `×`, `²` or `√`, and Mathy's parser only reads ASCII; going out,
 * the answer should use the symbol and the voice should use the word.
 *
 * ## Coverage
 *
 * Arithmetic, algebra, calculus, logic and sets, Greek, and the geometry and vector notation a
 * physics question needs. A symbol missing from [all] is still parseable if it is ASCII, and its
 * absence from this list only costs the spoken form.
 */
object MathySymbols {

    /** One symbol: the glyph, what it is, which family it belongs to, and how it is said. */
    data class Symbol(val glyph: String, val name: String, val group: String, val spoken: String)

    val all: List<Symbol> = listOf(
        // ── Arithmetic ──────────────────────────────────────────────────────
        Symbol("+", "plus", "Arithmetic", "plus"),
        Symbol("−", "minus sign", "Arithmetic", "minus"),
        Symbol("-", "hyphen minus", "Arithmetic", "minus"),
        Symbol("×", "multiplication sign", "Arithmetic", "times"),
        Symbol("÷", "division sign", "Arithmetic", "divided by"),
        Symbol("±", "plus or minus", "Arithmetic", "plus or minus"),
        Symbol("∓", "minus or plus", "Arithmetic", "minus or plus"),
        Symbol("·", "dot operator", "Arithmetic", "times"),
        Symbol("⋅", "dot operator", "Arithmetic", "times"),
        Symbol("%", "percent", "Arithmetic", "percent"),
        Symbol("‰", "per mille", "Arithmetic", "per mille"),
        Symbol("√", "square root", "Arithmetic", "the square root of"),
        Symbol("∛", "cube root", "Arithmetic", "the cube root of"),
        Symbol("∜", "fourth root", "Arithmetic", "the fourth root of"),
        Symbol("∑", "summation", "Arithmetic", "the sum of"),
        Symbol("∏", "product", "Arithmetic", "the product of"),

        // ── Algebra ─────────────────────────────────────────────────────────
        Symbol("⁰", "superscript zero", "Algebra", "to the power of zero"),
        Symbol("¹", "superscript one", "Algebra", "to the power of one"),
        Symbol("²", "square", "Algebra", "squared"),
        Symbol("³", "cube", "Algebra", "cubed"),
        Symbol("⁴", "superscript four", "Algebra", "to the fourth"),
        Symbol("⁵", "superscript five", "Algebra", "to the fifth"),
        Symbol("ⁿ", "superscript n", "Algebra", "to the power of n"),
        Symbol("⁻", "superscript minus", "Algebra", "to the minus"),
        Symbol("½", "one half", "Algebra", "one half"),
        Symbol("⅓", "one third", "Algebra", "one third"),
        Symbol("¼", "one quarter", "Algebra", "one quarter"),
        Symbol("²⁄³", "two thirds", "Algebra", "two thirds"),
        Symbol("|", "absolute value bar", "Algebra", "the absolute value of"),
        Symbol("‖", "norm bar", "Algebra", "the norm of"),
        Symbol("⌊", "floor", "Algebra", "the floor of"),
        Symbol("⌋", "floor close", "Algebra", "end floor"),
        Symbol("⌈", "ceiling", "Algebra", "the ceiling of"),
        Symbol("⌉", "ceiling close", "Algebra", "end ceiling"),
        Symbol("=", "equals", "Algebra", "equals"),
        Symbol("≠", "not equal", "Algebra", "is not equal to"),
        Symbol("≈", "approximately equal", "Algebra", "is approximately"),
        Symbol("≡", "identical to", "Algebra", "is identical to"),
        Symbol("≅", "congruent", "Algebra", "is congruent to"),
        Symbol("∼", "similar", "Algebra", "is similar to"),
        Symbol("<", "less than", "Algebra", "is less than"),
        Symbol(">", "greater than", "Algebra", "is greater than"),
        Symbol("≤", "less than or equal", "Algebra", "is less than or equal to"),
        Symbol("≥", "greater than or equal", "Algebra", "is greater than or equal to"),
        Symbol("≪", "much less than", "Algebra", "is much less than"),
        Symbol("≫", "much greater than", "Algebra", "is much greater than"),
        Symbol("∝", "proportional to", "Algebra", "is proportional to"),
        Symbol("∞", "infinity", "Algebra", "infinity"),
        Symbol("%", "percent", "Algebra", "percent"),

        // ── Calculus ────────────────────────────────────────────────────────
        Symbol("∫", "integral", "Calculus", "the integral of"),
        Symbol("∬", "double integral", "Calculus", "the double integral of"),
        Symbol("∭", "triple integral", "Calculus", "the triple integral of"),
        Symbol("∮", "contour integral", "Calculus", "the contour integral of"),
        Symbol("∂", "partial derivative", "Calculus", "the partial derivative of"),
        Symbol("∇", "nabla", "Calculus", "nabla"),
        Symbol("Δ", "delta", "Calculus", "delta"),
        Symbol("δ", "small delta", "Calculus", "small delta"),
        Symbol("ε", "epsilon", "Calculus", "epsilon"),
        Symbol("Σ", "sigma", "Calculus", "sigma"),
        Symbol("∮", "closed integral", "Calculus", "the closed integral of"),
        Symbol("′", "prime", "Calculus", "prime"),
        Symbol("″", "double prime", "Calculus", "double prime"),
        Symbol("‴", "triple prime", "Calculus", "triple prime"),
        Symbol("→", "right arrow", "Calculus", "tends to"),
        Symbol("↦", "maps to", "Calculus", "maps to"),
        Symbol("lim", "limit", "Calculus", "the limit of"),
        Symbol("d/dx", "derivative", "Calculus", "the derivative with respect to x"),

        // ── Logic and sets ──────────────────────────────────────────────────
        Symbol("∈", "element of", "Logic and sets", "is an element of"),
        Symbol("∉", "not an element of", "Logic and sets", "is not an element of"),
        Symbol("⊂", "proper subset", "Logic and sets", "is a proper subset of"),
        Symbol("⊃", "proper superset", "Logic and sets", "is a proper superset of"),
        Symbol("⊆", "subset", "Logic and sets", "is a subset of"),
        Symbol("⊇", "superset", "Logic and sets", "is a superset of"),
        Symbol("∪", "union", "Logic and sets", "union"),
        Symbol("∩", "intersection", "Logic and sets", "intersection"),
        Symbol("∅", "empty set", "Logic and sets", "the empty set"),
        Symbol("∀", "for all", "Logic and sets", "for all"),
        Symbol("∃", "there exists", "Logic and sets", "there exists"),
        Symbol("¬", "not", "Logic and sets", "not"),
        Symbol("∧", "and", "Logic and sets", "and"),
        Symbol("∨", "or", "Logic and sets", "or"),
        Symbol("⇒", "implies", "Logic and sets", "implies"),
        Symbol("⇔", "if and only if", "Logic and sets", "if and only if"),
        Symbol("∴", "therefore", "Logic and sets", "therefore"),
        Symbol("∵", "because", "Logic and sets", "because"),
        Symbol("⊕", "exclusive or", "Logic and sets", "exclusive or"),

        // ── Geometry and vectors ────────────────────────────────────────────
        Symbol("°", "degree", "Geometry and vectors", "degrees"),
        Symbol("∠", "angle", "Geometry and vectors", "angle"),
        Symbol("⊥", "perpendicular", "Geometry and vectors", "is perpendicular to"),
        Symbol("∥", "parallel", "Geometry and vectors", "is parallel to"),
        Symbol("△", "triangle", "Geometry and vectors", "triangle"),
        Symbol("□", "square", "Geometry and vectors", "square"),
        Symbol("≌", "congruent figures", "Geometry and vectors", "is congruent to"),
        Symbol("⟨", "left angle bracket", "Geometry and vectors", "left angle bracket"),
        Symbol("⟩", "right angle bracket", "Geometry and vectors", "right angle bracket"),
        Symbol("∘", "composition", "Geometry and vectors", "composed with"),

        // ── Greek ───────────────────────────────────────────────────────────
        Symbol("α", "alpha", "Greek", "alpha"),
        Symbol("β", "beta", "Greek", "beta"),
        Symbol("γ", "gamma", "Greek", "gamma"),
        Symbol("δ", "delta", "Greek", "delta"),
        Symbol("ε", "epsilon", "Greek", "epsilon"),
        Symbol("ζ", "zeta", "Greek", "zeta"),
        Symbol("η", "eta", "Greek", "eta"),
        Symbol("θ", "theta", "Greek", "theta"),
        Symbol("ι", "iota", "Greek", "iota"),
        Symbol("κ", "kappa", "Greek", "kappa"),
        Symbol("λ", "lambda", "Greek", "lambda"),
        Symbol("μ", "mu", "Greek", "mu"),
        Symbol("ν", "nu", "Greek", "nu"),
        Symbol("ξ", "xi", "Greek", "xi"),
        Symbol("π", "pi", "Greek", "pi"),
        Symbol("ρ", "rho", "Greek", "rho"),
        Symbol("σ", "sigma", "Greek", "sigma"),
        Symbol("τ", "tau", "Greek", "tau"),
        Symbol("υ", "upsilon", "Greek", "upsilon"),
        Symbol("φ", "phi", "Greek", "phi"),
        Symbol("χ", "chi", "Greek", "chi"),
        Symbol("ψ", "psi", "Greek", "psi"),
        Symbol("ω", "omega", "Greek", "omega"),
        Symbol("Γ", "capital gamma", "Greek", "capital gamma"),
        Symbol("Θ", "capital theta", "Greek", "capital theta"),
        Symbol("Λ", "capital lambda", "Greek", "capital lambda"),
        Symbol("Ξ", "capital xi", "Greek", "capital xi"),
        Symbol("Π", "capital pi", "Greek", "capital pi"),
        Symbol("Φ", "capital phi", "Greek", "capital phi"),
        Symbol("Ψ", "capital psi", "Greek", "capital psi"),
        Symbol("Ω", "capital omega", "Greek", "capital omega"),
    ).distinctBy { it.glyph to it.name }

    /** The symbols present in [text], longest glyph first so `≤` is not reported as `=`. */
    fun featured(text: String): List<Symbol> =
        all.filter { it.glyph.isNotEmpty() && text.contains(it.glyph) }
            .sortedWith(compareByDescending<Symbol> { it.glyph.length }.thenBy { it.glyph })
            .distinctBy { it.glyph }

    /** Whether [text] uses any symbol this catalogue knows. */
    fun contains(text: String): Boolean = featured(text).isNotEmpty()

    /** A sentence naming the symbols in [text], for a log line or a diagnostics entry. */
    fun describe(text: String): String {
        val found = featured(text)
        if (found.isEmpty()) return "no mathematical symbols"
        return found.joinToString(", ") { "${it.name} (${it.glyph})" }
    }

    /**
     * [math] as a reader expects to see it.
     *
     * This is for text that is not a parsed expression: a model's sentence, a variable name in a
     * table. A parsed expression has its own renderer ([MExpr.unicode]) because only the tree knows
     * that `diff(f, x)` is a derivative rather than a call.
     */
    fun unicode(math: String): String {
        var out = math
        out = out.replace(Regex("\\^(-?\\d+(?:\\.\\d+)?|[a-zA-Z])"), { match ->
            val exponent = match.groupValues[1]
            superscriptOf(exponent) ?: match.value
        })
        out = out.replace(Regex("\\*"), "×")
        // Only after the superscript pass, so a negative exponent has already become ⁻¹.
        out = out.replace("-", "−")
        out = out.replace("sqrt(", "√(")
        out = out.replace("infinity", "∞")
        out = out.replace(Regex("\\bpi\\b"), "π")
        out = out.replace("<=", "≤").replace(">=", "≥").replace("!=", "≠")
        out = out.replace("=>", "⇒").replace("->", "→")
        out = out.replace("+-", "±")
        return out
    }

    /**
     * [text] as speech.
     *
     * Only glyphs that are not ASCII are replaced. A speech engine reads `+` and `-` acceptably
     * when they sit between numbers, while replacing every `-` in a sentence with the word "minus"
     * would turn a hyphen into arithmetic.
     */
    fun spoken(text: String): String {
        var out = text
        val spoken = all
            .filter { it.glyph.any { character -> character.code > 127 } }
            .sortedByDescending { it.glyph.length }
        for (symbol in spoken) {
            if (!out.contains(symbol.glyph)) continue
            out = out.replace(symbol.glyph, " ${symbol.spoken} ")
        }
        return out.replace(Regex(" +"), " ").replace(Regex(" ?\\n ?"), "\n").trim()
    }

    /**
     * [text] rewritten into Mathy's ASCII so its parser can read it.
     *
     * Covers the characters a model or a person is likely to use: proper minus and multiplication
     * signs, division, superscript powers, roots, `pi`, infinity, comparison operators, and the two
     * pieces of calculus notation (`d/dx` and the integral sign with its `dx`) that Unicode makes
     * prettier and Mathy cannot parse.
     */
    fun toMathy(text: String): String {
        var out = text
        out = out.replace("−", "-").replace("–", "-").replace("—", "-")
        out = out.replace("×", "*").replace("·", "*").replace("⋅", "*").replace("÷", "/")
        out = out.replace("≠", "!=").replace("≤", "<=").replace("≥", ">=")
        out = out.replace("±", "+-")
        out = out.replace("∞", "infinity")
        out = out.replace("π", "pi")
        out = desuperscript(out)
        out = out.replace(Regex("√\\s*\\(([^()]*)\\)"), "sqrt($1)")
        out = out.replace(Regex("√\\s*([A-Za-z0-9_.]+)"), "sqrt($1)")
        out = dNotation(out)
        out = integralNotation(out)
        return out
    }

    /** A superscript run as an ASCII power, with brackets when it is more than one character. */
    private fun desuperscript(text: String): String {
        val map = mapOf(
            '⁰' to "0", '¹' to "1", '²' to "2", '³' to "3", '⁴' to "4", '⁵' to "5",
            '⁶' to "6", '⁷' to "7", '⁸' to "8", '⁹' to "9", '⁺' to "+", '⁻' to "-",
            '⁽' to "(", '⁾' to ")", 'ⁿ' to "n", 'ⁱ' to "i",
        )
        return Regex("[⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁽⁾ⁿⁱ]+").replace(text) { match ->
            val plain = buildString {
                for (character in match.value) append(map[character] ?: character)
            }
            if (plain.length == 1) "^$plain" else "^($plain)"
        }
    }

    /**
     * `d/dx(expr)` and `d²/dx²(expr)` into `diff(expr, x)` and a nested `diff`.
     *
     * Only the bracketed form is converted. `dy/dx` standing alone is a notation, not something
     * with an expression to differentiate, and inventing an argument for it would be guessing.
     */
    private fun dNotation(text: String): String {
        var out = text
        val second = Regex("d²\\s*/\\s*d([A-Za-z])\\s*²\\s*\\(([^()]*)\\)")
        out = second.replace(out) { match ->
            val variable = match.groupValues[1]
            "diff(diff(${match.groupValues[2]}, $variable), $variable)"
        }
        val first = Regex("d\\s*/\\s*d([A-Za-z])\\s*\\(([^()]*)\\)")
        out = first.replace(out) { match -> "diff(${match.groupValues[2]}, ${match.groupValues[1]})" }
        return out
    }

    /**
     * `integral <expr> d<var>` into `integrate(<expr>, <var>)`.
     *
     * A definite integral keeps its bounds out of this: `from 0 to 1` is stripped by [Mathy] before
     * the expression is read, because Mathy has no bound syntax of its own and evaluates one the way
     * its own examples do, by substituting the antiderivative at each boundary.
     */
    private fun integralNotation(text: String): String {
        var out = text
        val pattern = Regex("∫\\s*(.+?)\\s*d([A-Za-z][A-Za-z0-9_]*)\\s*$")
        out = pattern.replace(out) { match ->
            val body = match.groupValues[1].trim()
            if (body.isBlank()) match.value else "integrate($body, ${match.groupValues[2]})"
        }
        return out
    }

    private fun superscriptOf(text: String): String? {
        val map = mapOf(
            '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵',
            '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹', '+' to '⁺', '-' to '⁻',
            '(' to '⁽', ')' to '⁾', 'n' to 'ⁿ', 'i' to 'ⁱ',
        )
        val builder = StringBuilder()
        for (character in text) builder.append(map[character] ?: return null)
        return builder.toString()
    }

    /** The word for a glyph, or the glyph when it is not in the catalogue. */
    fun nameOf(glyph: String): String =
        all.firstOrNull { it.glyph == glyph }?.name ?: glyph

    /** Every group, in catalogue order, for a settings list or a help page. */
    fun groups(): List<Pair<String, List<Symbol>>> =
        all.groupBy { it.group }.map { it.key to it.value }

    /** Lowercased, for callers comparing symbol names. */
    internal fun canonical(text: String): String = text.lowercase(Locale.UK).trim()
}
