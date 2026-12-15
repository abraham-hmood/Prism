package com.prism.launcher.mathy

import java.util.Locale

/**
 * Mathy, running inside Prism: a `.mtyc` program, its symbolic algebra, and the sentence-level
 * entry point Sam uses.
 *
 * ## What was ported and why
 *
 * Mathy is a compiler, a bytecode format, a VM and a symbolic algebra. The algebra and the language
 * are here; the bytecode is not, because it exists to replay a program that was compiled earlier on
 * a desktop, and an assistant's maths is written at the moment it is needed. A `.mty` file is the
 * same statements this file parses, serialized, so nothing about the mathematics is lost.
 *
 * ## How a program runs
 *
 * Line by line, in the order written, exactly as the VM executes the bytecode the compiler emits for
 * the same lines. An assignment evaluates its right hand side against what is already bound and
 * stores the result; a line whose left side is not a single name becomes an equation; a bare
 * expression is evaluated and kept as [Result.result], which the C VM discards but a person asking a
 * question wants to see. The fixed point substitution and the linear solver then run over the whole
 * environment, which is what makes out of order definitions work:
 *
 * ```
 * total = 2 * x + 4 * w - k
 * k = 7
 * 3 * x + 6 = 21
 * ```
 *
 * ## What it will not pretend to do
 *
 * Mathy has no transcendental functions, no logarithmic integration and no non-linear isolation.
 * [ask] reports those limits and marks its answer incomplete instead of producing a plausible
 * wrong answer, and the block a model writes gets the same honesty.
 */
object Mathy {

    /** One line of the final state, in the order the program bound it. */
    data class Binding(val name: String, val value: MExpr)

    /**
     * The state a program ends in.
     *
     * [result] is the value of the last bare expression, or null when every line was an assignment.
     * [problems] carries one entry per line that did not parse, so a caller can report exactly which
     * part of a model's block was unreadable rather than failing the whole thing silently.
     */
    data class Result(
        val variables: List<Binding>,
        val equations: List<Pair<MExpr, MExpr>>,
        val result: MExpr?,
        val problems: List<String>,
        val includes: List<String>,
    ) {
        val ok: Boolean get() = problems.isEmpty()

        /** The solved table, as a person reads it. */
        fun display(): String = buildString {
            for (binding in variables) appendLine("${binding.name} = ${binding.value.unicode()}")
            result?.let { appendLine("result = ${it.unicode()}") }
            for (problem in problems) appendLine("Mathy could not read: $problem")
        }.trimEnd()

        /** The same table as speech. */
        fun spoken(): String = buildString {
            for (binding in variables) appendLine("${binding.name} equals ${binding.value.spoken()}")
            result?.let { appendLine("the result is ${it.spoken()}") }
            for (problem in problems) appendLine("Mathy could not read: $problem")
        }.trimEnd()

        /** The variables as plain text, for a caller that wants names and values apart. */
        fun asMap(): Map<String, String> = variables.associate { it.name to it.value.unicode() }
    }

    /**
     * An answer to a sentence, with the spoken form a voice needs.
     *
     * [complete] is false when the request was understood but the engine has no rule for it. A
     * caller with a text model should hand an incomplete answer on rather than preempt the model
     * with a limitation; a caller without one should show it, because a named limit is more useful
     * than "I need a model".
     */
    data class Answer(
        val text: String,
        val spoken: String,
        val source: String,
        val notes: List<String> = emptyList(),
        val complete: Boolean = true,
    )

    // ── Programs ─────────────────────────────────────────────────────────────

    /**
     * Runs [source] and returns its final state.
     *
     * [include] resolves a `%%include` line. Prism passes nothing by default, because an assistant
     * has no working directory; a caller with one (a file opened from storage) can supply a reader
     * and get Mathy's multi-file behaviour.
     */
    fun run(source: String, include: ((String) -> String?)? = null): Result {
        val problems = ArrayList<String>()
        val includes = ArrayList<String>()
        val expanded = expandIncludes(source, include, includes, problems, 0, emptySet())

        val env = LinkedHashMap<String, MExpr>()
        val equations = ArrayList<Pair<MExpr, MExpr>>()
        var result: MExpr? = null

        expanded.lines().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith("%%")) {
                return@forEachIndexed
            }
            val statements = try {
                MathyParser.statements(line)
            } catch (syntax: MathySyntaxException) {
                problems += "Line ${index + 1}: ${syntax.message}"
                return@forEachIndexed
            }
            for (statement in statements) {
                when (statement) {
                    is Stmt.Assign -> env[statement.name] = evaluate(statement.value, env)
                    is Stmt.Equate -> equations += evaluate(statement.lhs, env) to evaluate(statement.rhs, env)
                    is Stmt.Expression -> result = evaluate(statement.value, env)
                }
            }
        }

        solveSystem(env, equations)
        return Result(env.map { Binding(it.key, it.value) }, equations, result, problems, includes)
    }

    /** A single expression, parsed and left symbolic. Null when it is not one. */
    fun parse(text: String): MExpr? =
        runCatching { MathyParser.expression(normalise(text)) }.getOrNull()

    /** A single equation, parsed but not solved. */
    fun parseEquation(text: String): Pair<MExpr, MExpr>? =
        runCatching {
            val equation = MathyParser.equation(normalise(text))
            equation.lhs to equation.rhs
        }.getOrNull()

    /**
     * Resolves the variables in a list of equations, the way `solveSystem` does.
     *
     * Exposed because [ask] needs it for a sentence that is only an equation, without running a
     * whole program around it.
     */
    fun solveEquations(equations: List<Pair<MExpr, MExpr>>): List<Binding> {
        val env = LinkedHashMap<String, MExpr>()
        solveSystem(env, equations)
        return env.map { Binding(it.key, it.value) }
    }

    private fun expandIncludes(
        source: String,
        include: ((String) -> String?)?,
        includes: MutableList<String>,
        problems: MutableList<String>,
        depth: Int,
        active: Set<String>,
    ): String {
        if (depth > 8) return source
        if (include == null && !source.contains("%%include")) return source
        val out = StringBuilder()
        for (line in source.lines()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("%%include")) {
                out.appendLine(line)
                continue
            }
            val path = trimmed.removePrefix("%%include").trim().substringBefore(' ').trim()
            if (path.isBlank()) {
                problems += "%%include has no file after it."
                continue
            }
            if (path in active) {
                problems += "%%include $path includes itself."
                continue
            }
            val text = include?.invoke(path)
            if (text == null) {
                problems += "%%include $path could not be read."
                continue
            }
            includes += path
            out.appendLine(expandIncludes(text, include, includes, problems, depth + 1, active + path))
        }
        return out.toString()
    }

    // ── Evaluation and solving ───────────────────────────────────────────────

    /**
     * A statement's expression, with what is bound resolved and what is not left symbolic.
     *
     * This is the VM's job: `OP_LOAD_VAR` pushes the bound value and a name that is not bound is
     * pushed as a symbolic variable, which is how `total = 2 * x + 4 * w - k` survives `k` being
     * assigned three lines later.
     */
    private fun evaluate(expr: MExpr, env: Map<String, MExpr>, depth: Int = 0): MExpr = when (expr) {
        is MExpr.Num -> expr
        is MExpr.Var -> {
            val bound = env[expr.name]
            if (bound == null || depth > 32) expr else evaluate(bound, env, depth + 1)
        }
        is MExpr.Neg -> mNeg(evaluate(expr.operand, env, depth))
        is MExpr.Call -> when (expr.kind) {
            CallKind.DIFF -> simplify(differentiate(evaluate(expr.arg, env, depth), expr.variable))
            CallKind.INTEGRATE -> simplify(integrate(evaluate(expr.arg, env, depth), expr.variable))
        }
        is MExpr.Bin -> mBin(expr.op, evaluate(expr.left, env, depth), evaluate(expr.right, env, depth))
    }

    /**
     * `solveSystem`: the fixed point substitution pass, then the linear equations, then one more
     * substitution so a value solved for flows into everything that used it.
     */
    private fun solveSystem(env: MutableMap<String, MExpr>, equations: List<Pair<MExpr, MExpr>>) {
        var pass = 0
        var changed = true
        while (changed && pass < 32) {
            pass++
            changed = false
            for (name in env.keys.toList()) {
                val before = env[name] ?: continue
                val after = simplify(substitute(before, env))
                if (after.ascii() != before.ascii()) {
                    env[name] = after
                    changed = true
                }
            }
        }

        for ((lhsText, rhsText) in equations) {
            val lhs = simplify(substitute(lhsText, env))
            val rhs = simplify(substitute(rhsText, env))
            val solution = linearSolution(lhs, rhs) ?: continue
            val name = solution.first
            val value = solution.second
            if (env[name]?.ascii() == value.ascii()) continue
            env[name] = value
        }

        for (name in env.keys.toList()) {
            val value = env[name] ?: continue
            env[name] = simplify(substitute(value, env))
        }
    }

    /**
     * Isolates the variable in `A * x + B = C`, `A * x = C` or `x + B = C`.
     *
     * The three shapes Mathy solves, plus their mirror forms (`B + x = C`, `x * A = C`) and a bare
     * `x = C`, because a model writing an equation has no reason to prefer one order, and refusing
     * the mirror is a worse answer than solving it.
     */
    private fun linearSolution(lhs: MExpr, rhs: MExpr): Pair<String, MExpr>? {
        if (rhs !is MExpr.Num) return null

        if (lhs is MExpr.Var) return lhs.name to rhs

        if (lhs is MExpr.Bin) {
            val left = lhs.left
            val right = lhs.right

            if (lhs.op == Op.ADD) {
                if (left is MExpr.Var && right is MExpr.Num) return left.name to mNum(rhs.value - right.value)
                if (right is MExpr.Var && left is MExpr.Num) return right.name to mNum(rhs.value - left.value)

                // A * x + B = C, which is Mathy's third case.
                if (left is MExpr.Bin && left.op == Op.MUL && left.left is MExpr.Num &&
                    left.right is MExpr.Var && right is MExpr.Num
                ) {
                    val coefficient = (left.left as MExpr.Num).value
                    if (coefficient == 0.0) return null
                    return (left.right as MExpr.Var).name to mNum((rhs.value - right.value) / coefficient)
                }
            }

            // SUBTRACTION IS ITS OWN NODE, and `5 * x - 10 = 35` is how a person writes what Mathy's
            // examples write as `5 * x + (-10) = 35`. Isolating it is the same algebra with the sign
            // turned round, and refusing it would mean the engine only solved the book's phrasing.
            if (lhs.op == Op.SUB) {
                // x - B = C becomes x = C + B
                if (left is MExpr.Var && right is MExpr.Num) return left.name to mNum(rhs.value + right.value)
                // B - x = C becomes x = B - C
                if (left is MExpr.Num && right is MExpr.Var) return right.name to mNum(left.value - rhs.value)
                // A * x - B = C becomes x = (C + B) / A
                if (left is MExpr.Bin && left.op == Op.MUL && left.left is MExpr.Num &&
                    left.right is MExpr.Var && right is MExpr.Num
                ) {
                    val coefficient = (left.left as MExpr.Num).value
                    if (coefficient == 0.0) return null
                    return (left.right as MExpr.Var).name to mNum((rhs.value + right.value) / coefficient)
                }
            }

            if (lhs.op == Op.MUL) {
                if (left is MExpr.Num && right is MExpr.Var) {
                    if (left.value == 0.0) return null
                    return right.name to mNum(rhs.value / left.value)
                }
                if (right is MExpr.Num && left is MExpr.Var) {
                    if (right.value == 0.0) return null
                    return left.name to mNum(rhs.value / right.value)
                }
            }
        }

        return null
    }

    // ── Sentences ────────────────────────────────────────────────────────────

    // Case-insensitive throughout: a person writes "Integrate" or "Solve" as often as the lower
    // case form, and a keyword that only matches one of them is a skill that fails half the time.
    private val DERIVATIVE_WORDS =
        Regex(
            "\\b(derivative|differentiate|differentiation|rate of change|gradient|d\\s*/\\s*d[a-zA-Z])\\b",
            RegexOption.IGNORE_CASE,
        )

    private val INTEGRAL_WORDS =
        Regex("\\b(integrate|integral|antiderivative|primitive)\\b", RegexOption.IGNORE_CASE)

    private val SOLVE_WORDS =
        Regex("\\b(solve|solve for|find the value of|what is the value of)\\b", RegexOption.IGNORE_CASE)

    private val SIMPLIFY_WORDS = Regex("\\b(simplify|expand|reduce)\\b", RegexOption.IGNORE_CASE)

    private val EVALUATE_WORDS =
        Regex("\\b(evaluate|substitute|work out the value|value of)\\b", RegexOption.IGNORE_CASE)

    private val VARIABLE_CLAUSE = Regex(
        "\\b(?:with respect to|w\\.?r\\.?t\\.?|in terms of|regarding)\\s+([a-zA-Z][a-zA-Z0-9_]*)",
        RegexOption.IGNORE_CASE,
    )

    private val SUBSTITUTION = Regex(
        "\\b(?:where|when|given|at|if)\\s+([a-zA-Z][a-zA-Z0-9_]*)\\s*(?:=|is|equals)\\s*(-?[0-9.]+)",
        RegexOption.IGNORE_CASE,
    )

    private val BOUNDS =
        Regex("\\bfrom\\s+(-?[0-9.]+)\\s+to\\s+(-?[0-9.]+)", RegexOption.IGNORE_CASE)

    private val LEADING_FILLER = listOf(
        "hey sam", "hi sam", "hello sam", "okay sam", "ok sam", "yo sam",
        "please", "could you", "can you", "would you", "will you",
        "i want you to", "i need you to", "tell me", "exactly",
        "what is", "what's", "whats", "calculate", "compute", "work out",
        "how much is", "give me", "find", "evaluate", "substitute", "value of",
    )

    /**
     * Answers a sentence with Mathy, or returns null when the sentence is not a request this engine
     * should take.
     *
     * Null is deliberate for anything Mathy cannot do. The caller has a text model for exactly those
     * cases, and preempting it with a limitation would make Sam worse rather than better. It is also
     * null for plain arithmetic, which Sam's own arithmetic skill already answers in a sentence; only
     * a request that needs the symbolic engine (a power, a variable, an equation, or calculus) comes
     * here.
     */
    fun ask(request: String): Answer? {
        val given = request.trim()
        if (given.length < 3) return null

        val converted = MathySymbols.toMathy(given)
        val working = stripFiller(converted)
        if (working.isBlank()) return null
        val lower = working.lowercase(Locale.UK)

        // A block or sentence that is already Mathy source (a model usually writes it that way).
        if (Regex("\\b(diff|integrate|int|d)\\s*\\(", RegexOption.IGNORE_CASE).containsMatchIn(converted) &&
            !DERIVATIVE_WORDS.containsMatchIn(lower) && !INTEGRAL_WORDS.containsMatchIn(lower)
        ) {
            return programAnswer(working)
        }

        if (DERIVATIVE_WORDS.containsMatchIn(lower)) derivativeAnswer(working)?.let { return it }
        if (INTEGRAL_WORDS.containsMatchIn(lower)) integralAnswer(working)?.let { return it }
        if ('=' in working && SOLVE_WORDS.containsMatchIn(lower)) solveAnswer(working)?.let { return it }
        if (SIMPLIFY_WORDS.containsMatchIn(lower)) simplifyAnswer(working)?.let { return it }
        val substitution = SUBSTITUTION.find(working)
        if (substitution != null && EVALUATE_WORDS.containsMatchIn(lower)) {
            evaluateAnswer(working, substitution)?.let { return it }
        }
        return plainAnswer(working)
    }

    /** A request that is already Mathy source, run as a program. */
    private fun programAnswer(source: String): Answer? {
        val result = run(source)
        if (!result.ok) {
            return Answer(
                text = "Mathy could not run that: ${result.problems.first()}",
                spoken = "Mathy could not run that. ${result.problems.first()}",
                source = source,
                notes = result.problems,
                complete = false,
            )
        }
        if (result.variables.isEmpty() && result.result == null) return null
        return Answer(
            text = result.display(),
            spoken = result.spoken(),
            source = source,
        )
    }

    private fun derivativeAnswer(text: String): Answer? {
        val match = DERIVATIVE_WORDS.find(text) ?: return null
        val after = text.substring(match.range.last + 1)
        val (rawBody, variable) = splitVariable(after, "x")
        val body = cleanExpression(rawBody)
        if (body.isBlank()) return null
        val expr = parse(body) ?: return null
        val derivative = simplify(differentiate(expr, variable))

        val notes = ArrayList<String>()
        var complete = true
        if (derivative is MExpr.Num && derivative.value == 0.0 && containsVariable(expr, variable)) {
            complete = false
            notes += "Mathy differentiates a power whose exponent is a number. An exponent that is " +
                "itself a variable has no rule here, which is why this came back as zero."
        }

        return Answer(
            text = "The derivative of ${expr.unicode()} with respect to $variable is ${derivative.unicode()}.",
            spoken = "The derivative of ${expr.spoken()} with respect to $variable is ${derivative.spoken()}.",
            source = "diff(${expr.ascii()}, $variable)",
            notes = notes,
            complete = complete,
        )
    }

    private fun integralAnswer(text: String): Answer? {
        val match = INTEGRAL_WORDS.find(text) ?: return null
        var rest = text.substring(match.range.last + 1)

        val bounds = BOUNDS.find(rest)
        val lowerBound = bounds?.groupValues?.get(1)?.toDoubleOrNull()
        val upperBound = bounds?.groupValues?.get(2)?.toDoubleOrNull()
        if (bounds != null) rest = rest.removeRange(bounds.range)

        val (rawBody, variable) = splitVariable(rest, "x")
        val body = cleanExpression(rawBody)
        if (body.isBlank()) return null
        val expr = parse(body) ?: return null

        val antiderivative = simplify(integrate(expr, variable))
        val notes = ArrayList<String>()
        var complete = true

        if (integrateFallback(expr, variable)) {
            complete = false
            notes += "Mathy integrates constants, powers of the variable, sums and constant multiples. " +
                "It has no rule for this integrand, so the expression it produced is not an antiderivative."
            return Answer(
                text = "Mathy cannot integrate ${expr.unicode()} symbolically. It has rules for constants, " +
                    "powers of $variable, sums and constant multiples, and none of them applies here.",
                spoken = "Mathy cannot integrate ${expr.spoken()} symbolically. It has rules for constants, " +
                    "powers of $variable, sums and constant multiples, and none of them applies here.",
                source = "integrate(${expr.ascii()}, $variable)",
                notes = notes,
                complete = false,
            )
        }

        if (lowerBound != null && upperBound != null) {
            val upper = valueAt(antiderivative, variable, upperBound)
            val lower = valueAt(antiderivative, variable, lowerBound)
            if (upper == null || lower == null) {
                complete = false
                notes += "The antiderivative still depends on something other than $variable, so its value " +
                    "at the two boundaries cannot be worked out."
            } else {
                val area = upper - lower
                return Answer(
                    text = "The definite integral of ${expr.unicode()} with respect to $variable from " +
                        "${spokenNumber(lowerBound)} to ${spokenNumber(upperBound)} is " +
                        "${mathyNumber(area)}.",
                    spoken = "The definite integral of ${expr.spoken()} with respect to $variable from " +
                        "${spokenNumber(lowerBound)} to ${spokenNumber(upperBound)} is ${spokenNumber(area)}.",
                    source = "integrate(${expr.ascii()}, $variable) from $lowerBound to $upperBound",
                    notes = notes,
                    complete = complete,
                )
            }
        }

        return Answer(
            text = "The integral of ${expr.unicode()} with respect to $variable is " +
                "${antiderivative.unicode()}, plus a constant.",
            spoken = "The integral of ${expr.spoken()} with respect to $variable is " +
                "${antiderivative.spoken()}, plus a constant.",
            source = "integrate(${expr.ascii()}, $variable)",
            notes = notes,
            complete = complete,
        )
    }

    private fun valueAt(expr: MExpr, variable: String, value: Double): Double? {
        val substituted = simplify(substitute(expr, mapOf(variable to mNum(value))))
        return (substituted as? MExpr.Num)?.value
    }

    private fun solveAnswer(text: String): Answer? {
        val body = cleanSolveBody(text)
        if ('=' !in body) return null
        val equation = parseEquation(body) ?: return null
        val bindings = solveEquations(listOf(equation))
        val solved = bindings.firstOrNull { it.value is MExpr.Num } ?: bindings.firstOrNull()

        if (solved == null) {
            return Answer(
                text = "Mathy solves linear equations of the form A * x + B = C. " +
                    "${equation.first.unicode()} = ${equation.second.unicode()} is not one of those, " +
                    "so it has no rule for it.",
                spoken = "Mathy solves linear equations of the form A times x plus B equals C. " +
                    "It has no rule for this one.",
                source = "${equation.first.ascii()} = ${equation.second.ascii()}",
                notes = listOf("Only linear isolation is implemented in Mathy's solver."),
                complete = false,
            )
        }

        val notes = if (solved.value is MExpr.Num) emptyList() else listOf(
            "${solved.name} is still symbolic: it depends on something the program did not define.",
        )
        return Answer(
            text = "${solved.name} = ${solved.value.unicode()}.",
            spoken = "${solved.name} equals ${solved.value.spoken()}.",
            source = "${equation.first.ascii()} = ${equation.second.ascii()}",
            notes = notes,
            complete = true,
        )
    }

    private fun simplifyAnswer(text: String): Answer? {
        val match = SIMPLIFY_WORDS.find(text) ?: return null
        val body = cleanExpression(text.substring(match.range.last + 1))
        if (body.isBlank()) return null
        val expr = parse(body) ?: return null
        val simplified = simplify(expr)
        if (simplified.ascii() == expr.ascii()) {
            return Answer(
                text = "Mathy has already simplified ${expr.unicode()} as far as its rules go. It folds " +
                    "coefficients and removes identities; it does not expand powers.",
                spoken = "Mathy has already simplified that as far as its rules go. It folds coefficients " +
                    "and removes identities, and it does not expand powers.",
                source = expr.ascii(),
                notes = listOf("No expansion rule is implemented in Mathy's simplifier."),
                complete = false,
            )
        }
        return Answer(
            text = "${expr.unicode()} simplifies to ${simplified.unicode()}.",
            spoken = "${expr.spoken()} simplifies to ${simplified.spoken()}.",
            source = expr.ascii(),
        )
    }

    private fun evaluateAnswer(text: String, substitution: MatchResult): Answer? {
        val name = substitution.groupValues[1]
        val value = substitution.groupValues[2].toDoubleOrNull() ?: return null
        val before = cleanExpression(text.substring(0, substitution.range.first))
        if (before.isBlank()) return null
        val expr = parse(before) ?: return null
        val replaced = simplify(substitute(expr, mapOf(name to mNum(value))))
        val spoken = if (replaced is MExpr.Num) {
            "${expr.spoken()} with $name as ${spokenNumber(value)} is ${spokenNumber(replaced.value)}."
        } else {
            "${expr.spoken()} with $name as ${spokenNumber(value)} is ${replaced.spoken()}."
        }
        return Answer(
            text = "${expr.unicode()} with $name = ${mathyNumber(value)} is ${replaced.unicode()}.",
            spoken = spoken,
            source = "${expr.ascii()} where $name = ${mathyNumber(value)}",
        )
    }

    private fun plainAnswer(text: String): Answer? {
        val body = cleanExpression(text)
        if (body.isBlank() || !looksSymbolic(body)) return null
        val expr = parse(body) ?: return null
        val simplified = simplify(expr)

        if (simplified is MExpr.Num) {
            return Answer(
                text = "${expr.unicode()} = ${simplified.unicode()}.",
                spoken = "${expr.spoken()} equals ${spokenNumber(simplified.value)}.",
                source = expr.ascii(),
            )
        }
        if (simplified.ascii() == expr.ascii()) return null
        return Answer(
            text = "${expr.unicode()} simplifies to ${simplified.unicode()}.",
            spoken = "${expr.spoken()} simplifies to ${simplified.spoken()}.",
            source = expr.ascii(),
        )
    }

    /**
     * Whether a bare sentence is worth handing to the symbolic engine.
     *
     * A power or a variable is the signal. `12 + 9` is not, because Sam's arithmetic skill already
     * answers it and gives a shorter reply; taking it here would replace a working answer with a
     * longer one for no gain.
     */
    private fun looksSymbolic(text: String): Boolean {
        if ('^' in text) return true
        if ('=' in text) return false
        return Regex("[a-zA-Z]\\s*[-+*/]|[-+*/]\\s*[a-zA-Z]").containsMatchIn(text)
    }

    // ── Text handling ────────────────────────────────────────────────────────

    private fun stripFiller(text: String): String {
        var out = text.trim()
        var changed = true
        while (changed) {
            changed = false
            val lower = out.lowercase(Locale.UK)
            for (filler in LEADING_FILLER) {
                if (lower == filler) return ""
                if (lower.startsWith("$filler ") || lower.startsWith("$filler,")) {
                    out = out.substring(filler.length).trimStart(' ', ',')
                    changed = true
                    break
                }
            }
        }
        return out.trim()
    }

    private fun cleanExpression(text: String): String {
        var out = text.trim()
        var changed = true
        while (changed) {
            changed = false
            val stripped = out.trimStart(' ', ':', ',', '-', '>')
            if (stripped != out) {
                out = stripped
                changed = true
                continue
            }
            for (lead in listOf("of the ", "of ", "the ", "for ", "that ", "this ", "expression ", "following ")) {
                if (out.startsWith(lead, ignoreCase = true)) {
                    out = out.substring(lead.length).trim()
                    changed = true
                    break
                }
            }
        }
        return out.trim().trimEnd('?', '.', '!', ';', ':')
    }

    private fun cleanSolveBody(text: String): String {
        var out = text
        val match = SOLVE_WORDS.find(out)
        if (match != null) out = out.substring(match.range.last + 1)

        out = Regex("^\\s*(?:the|this)?\\s*equation\\b", RegexOption.IGNORE_CASE).replace(out, " ")
        // "solve for x in 5 * x - 10 = 35" and "solve 3 * x = 9 for t" both name the variable with
        // "for", at the front or at the end, and the equation is what is left either way.
        out = Regex("^\\s*for\\s+[a-zA-Z][a-zA-Z0-9_]*\\b", RegexOption.IGNORE_CASE).replace(out, " ")
        out = Regex("^\\s*in\\b", RegexOption.IGNORE_CASE).replace(out, " ")
        out = Regex("\\bfor\\s+[a-zA-Z][a-zA-Z0-9_]*\\s*$", RegexOption.IGNORE_CASE).replace(out, "")
        return cleanExpression(out)
    }

    private fun splitVariable(text: String, fallback: String): Pair<String, String> {
        val match = VARIABLE_CLAUSE.find(text)
        if (match != null) {
            return text.removeRange(match.range).trim() to match.groupValues[1]
        }
        // d/dt names its variable in the notation itself, and nothing else in the sentence does.
        val notation = Regex("d\\s*/\\s*d([a-zA-Z])").find(text)
        if (notation != null) return text to notation.groupValues[1]
        return text to fallback
    }

    /**
     * Words into operators, and the multiplication signs a person leaves out.
     *
     * `3x` is not Mathy: its lexer would read the 3 and the x as two statements and the second one
     * would silently do nothing. An assistant is asked in sentences, so the multiplication is made
     * explicit here rather than required of the person typing.
     */
    internal fun normalise(text: String): String {
        var out = text.trim()

        out = Regex("\\bto the power of\\b", RegexOption.IGNORE_CASE).replace(out, "^")
        out = Regex("\\braised to\\b", RegexOption.IGNORE_CASE).replace(out, "^")
        out = Regex("\\bsquared\\b", RegexOption.IGNORE_CASE).replace(out, "^2")
        out = Regex("\\bcubed\\b", RegexOption.IGNORE_CASE).replace(out, "^3")
        out = Regex("\\bplus\\b", RegexOption.IGNORE_CASE).replace(out, "+")
        out = Regex("\\bminus\\b", RegexOption.IGNORE_CASE).replace(out, "-")
        out = Regex("\\b(?:multiplied|multiply) by\\b", RegexOption.IGNORE_CASE).replace(out, "*")
        out = Regex("\\btimes\\b", RegexOption.IGNORE_CASE).replace(out, "*")
        out = Regex("\\b(?:divided|divide) by\\b", RegexOption.IGNORE_CASE).replace(out, "/")
        out = Regex("\\b(?:modulo|mod)\\b", RegexOption.IGNORE_CASE).replace(out, "%")

        // A root is Mathy's fractional power, which is the notation its own README uses for one.
        out = Regex("sqrt\\s*\\(([^()]*)\\)", RegexOption.IGNORE_CASE).replace(out, "($1)^0.5")
        out = Regex("sqrt\\s*([0-9.]+|[a-zA-Z][a-zA-Z0-9_]*)", RegexOption.IGNORE_CASE).replace(out, "($1)^0.5")
        out = Regex("\\b(?:the )?square root of\\s+([0-9.]+|[a-zA-Z][a-zA-Z0-9_]*)", RegexOption.IGNORE_CASE)
            .replace(out, "($1)^0.5")

        // Implicit multiplication: 3x, 2(x + 1), (x + 1)(x - 1).
        out = Regex("([0-9])\\s*([a-zA-Z(])").replace(out, "$1*$2")
        out = Regex("\\)\\s*([a-zA-Z0-9(])").replace(out, ")*$1")

        return out.trim()
    }
}
