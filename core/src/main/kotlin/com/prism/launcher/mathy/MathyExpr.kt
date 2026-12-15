package com.prism.launcher.mathy

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/**
 * Mathy's expression tree, ported from `SymExpr` in Mathy's `src/solver/solver.c`.
 *
 * ## What is reproduced, and what is not
 *
 * Mathy is a compiler, a bytecode format and a stack VM wrapped around one symbolic algebra. The
 * compiler and the VM exist so a `.mtyc` program can be turned into a `.mty` file and replayed
 * later; the algebra is the part every one of those steps exists to serve. Prism ports the algebra
 * and the language (see [MathyParser]) and skips the binary serialization, because a running
 * assistant writes its maths as source at the moment it needs it and never replays a compiled
 * artifact.
 *
 * ## Why the tree is immutable
 *
 * The C engine edits nodes in place and frees them by hand. That is correct there and a minefield
 * here, where the same sub-expression can be reachable from two places (the product rule duplicates
 * a factor with `symCopy` precisely because of it). Immutable nodes make the rule "simplify returns
 * a new tree" true by construction, so no caller can be holding a node that was rewritten
 * underneath it.
 */
sealed interface MExpr {

    /** A literal. Mathy keeps every number as a double, so `2` and `2.0` are the same node. */
    data class Num(val value: Double) : MExpr

    /** A name with no value yet, such as the `x` in `3 * x + 6`. */
    data class Var(val name: String) : MExpr

    data class Neg(val operand: MExpr) : MExpr

    data class Bin(val op: Op, val left: MExpr, val right: MExpr) : MExpr

    /**
     * `diff(expr, x)` or `integrate(expr, x)`, still unresolved.
     *
     * These cannot be folded while parsing. Mathy compiles them to bytecode and applies them when
     * the VM reaches them, which is what makes `f = x^3` followed by `diff(f, x)` mean the
     * derivative of the polynomial rather than the derivative of an unbound name. [Mathy] resolves
     * them at the same point in the program the VM would.
     */
    data class Call(val kind: CallKind, val arg: MExpr, val variable: String) : MExpr
}

/** The binary operators, with the spelling Mathy's lexer assigns each of them. */
enum class Op(val symbol: String) {
    ADD("+"),
    SUB("-"),
    MUL("*"),
    DIV("/"),
    MOD("%"),
    POW("^"),
    ;

    companion object {
        fun of(symbol: String): Op? = entries.firstOrNull { it.symbol == symbol }
    }
}

/** The two calculus functions Mathy's compiler recognizes, with every spelling of each. */
enum class CallKind(val canonical: String, val aliases: Set<String>) {
    DIFF("diff", setOf("diff", "d")),
    INTEGRATE("integrate", setOf("integrate", "int")),
    ;

    companion object {
        fun of(name: String): CallKind? = entries.firstOrNull { name.lowercase(Locale.UK) in it.aliases }
    }
}

fun mNum(value: Double): MExpr = MExpr.Num(value)

fun mVar(name: String): MExpr = MExpr.Var(name)

fun mNeg(operand: MExpr): MExpr = simplify(MExpr.Neg(operand))

fun mBin(op: Op, left: MExpr, right: MExpr): MExpr = simplify(MExpr.Bin(op, left, right))

// ── Simplification ───────────────────────────────────────────────────────────

/**
 * Algebraic simplification, rule for rule the same as `symSimplify`.
 *
 * The rules are the ones Mathy's README documents: constant folding first, then the additive,
 * multiplicative, division and exponent identities, then the four coefficient folds that keep a
 * derivative readable instead of a tree of nested products. Anything not covered is left alone,
 * which is the honest behaviour for an engine that does not implement a full CAS.
 */
fun simplify(expr: MExpr): MExpr = when (expr) {
    is MExpr.Num, is MExpr.Var -> expr

    is MExpr.Neg -> {
        val inner = simplify(expr.operand)
        when {
            inner is MExpr.Num -> MExpr.Num(-inner.value)
            // The quotient rule produces -(u'v - uv') often enough that leaving the double
            // negation in place makes every such answer harder to read.
            inner is MExpr.Neg -> inner.operand
            else -> MExpr.Neg(inner)
        }
    }

    is MExpr.Call -> MExpr.Call(expr.kind, simplify(expr.arg), expr.variable)

    is MExpr.Bin -> simplifyBin(expr.op, simplify(expr.left), simplify(expr.right))
}

private fun simplifyBin(op: Op, left: MExpr, right: MExpr): MExpr {
    if (left is MExpr.Num && right is MExpr.Num) {
        val folded = fold(op, left.value, right.value)
        if (folded != null) return MExpr.Num(folded)
    }

    val l = left as? MExpr.Num
    val r = right as? MExpr.Num

    when (op) {
        Op.ADD -> {
            if (l != null && l.value == 0.0) return right
            if (r != null && r.value == 0.0) return left
        }

        Op.SUB -> {
            if (l != null && l.value == 0.0) return mNeg(right)
            if (r != null && r.value == 0.0) return left
        }

        Op.MUL -> {
            if ((l != null && l.value == 0.0) || (r != null && r.value == 0.0)) return mNum(0.0)
            if (l != null && l.value == 1.0) return right
            if (r != null && r.value == 1.0) return left

            // a * (b * c) becomes (a * b) * c
            if (l != null && right is MExpr.Bin && right.op == Op.MUL && right.left is MExpr.Num) {
                return mBin(Op.MUL, mNum(l.value * (right.left as MExpr.Num).value), right.right)
            }

            // (c * u) * (d * v) becomes (c * d) * (u * v)
            if (left is MExpr.Bin && left.op == Op.MUL && left.left is MExpr.Num &&
                right is MExpr.Bin && right.op == Op.MUL && right.left is MExpr.Num
            ) {
                val combined = (left.left as MExpr.Num).value * (right.left as MExpr.Num).value
                val product = mBin(Op.MUL, left.right, right.right)
                return if (combined == 1.0) product else mBin(Op.MUL, mNum(combined), product)
            }

            // c * (u / d) becomes (c / d) * u
            if (l != null && right is MExpr.Bin && right.op == Op.DIV &&
                right.right is MExpr.Num && (right.right as MExpr.Num).value != 0.0
            ) {
                val ratio = l.value / (right.right as MExpr.Num).value
                return if (ratio == 1.0) right.left else mBin(Op.MUL, mNum(ratio), right.left)
            }
        }

        Op.DIV -> {
            if (l != null && l.value == 0.0) return mNum(0.0)
            if (r != null && r.value == 1.0) return left

            // (c * u) / d becomes (c / d) * u
            if (left is MExpr.Bin && left.op == Op.MUL && left.left is MExpr.Num &&
                r != null && r.value != 0.0
            ) {
                val ratio = (left.left as MExpr.Num).value / r.value
                return if (ratio == 1.0) left.right else mBin(Op.MUL, mNum(ratio), left.right)
            }
        }

        Op.POW -> {
            if (r != null && r.value == 0.0) return mNum(1.0)
            if (r != null && r.value == 1.0) return left
        }

        Op.MOD -> Unit
    }

    return MExpr.Bin(op, left, right)
}

private fun fold(op: Op, a: Double, b: Double): Double? = when (op) {
    Op.ADD -> a + b
    Op.SUB -> a - b
    Op.MUL -> a * b
    Op.DIV -> if (b != 0.0) a / b else null
    // Mathy casts both sides to a long for %, so 5.9 % 2 is 1 rather than 1.9.
    Op.MOD -> if (b.toLong() != 0L) (a.toLong() % b.toLong()).toDouble() else null
    Op.POW -> a.pow(b)
}

// ── Substitution ─────────────────────────────────────────────────────────────

/**
 * Replaces every variable named in [env] with its value.
 *
 * [seen] is a cycle guard the C engine does not have: `x = x + 1` makes it recurse until the stack
 * dies. Treating the second visit as unbound keeps the program's answer symbolic, which is what a
 * user who wrote a circular definition needs to see.
 */
fun substitute(expr: MExpr, env: Map<String, MExpr>, seen: Set<String> = emptySet()): MExpr = when (expr) {
    is MExpr.Num -> expr
    is MExpr.Var -> {
        val bound = env[expr.name]
        if (bound == null || expr.name in seen) expr else substitute(bound, env, seen + expr.name)
    }
    is MExpr.Neg -> mNeg(substitute(expr.operand, env, seen))
    is MExpr.Call -> MExpr.Call(expr.kind, substitute(expr.arg, env, seen), expr.variable)
    is MExpr.Bin -> mBin(expr.op, substitute(expr.left, env, seen), substitute(expr.right, env, seen))
}

/** Whether [name] appears anywhere in [expr]. */
fun containsVariable(expr: MExpr, name: String): Boolean = when (expr) {
    is MExpr.Num -> false
    is MExpr.Var -> expr.name == name
    is MExpr.Neg -> containsVariable(expr.operand, name)
    is MExpr.Call -> containsVariable(expr.arg, name)
    is MExpr.Bin -> containsVariable(expr.left, name) || containsVariable(expr.right, name)
}

/** Every name in [expr], in the order it is first met. */
fun variablesOf(expr: MExpr): List<String> {
    val found = LinkedHashSet<String>()
    fun walk(node: MExpr) {
        when (node) {
            is MExpr.Num -> Unit
            is MExpr.Var -> found.add(node.name)
            is MExpr.Neg -> walk(node.operand)
            is MExpr.Call -> walk(node.arg)
            is MExpr.Bin -> {
                walk(node.left)
                walk(node.right)
            }
        }
    }
    walk(expr)
    return found.toList()
}

// ── Calculus ─────────────────────────────────────────────────────────────────

/**
 * Symbolic differentiation, ported from `symDiff`.
 *
 * Sum, difference, product, quotient, power and chain rules as Mathy implements them: the power
 * rule requires a numeric exponent, because the engine has no general logarithmic differentiation.
 * A power with a symbolic exponent therefore differentiates to zero, which is Mathy's behaviour and
 * is reported by [Mathy] as a limit rather than hidden.
 */
fun differentiate(expr: MExpr, variable: String): MExpr = when (expr) {
    is MExpr.Num -> mNum(0.0)
    is MExpr.Var -> mNum(if (expr.name == variable) 1.0 else 0.0)

    is MExpr.Neg -> mNeg(differentiate(expr.operand, variable))

    is MExpr.Call -> mNum(0.0)

    is MExpr.Bin -> when (expr.op) {
        Op.ADD -> mBin(Op.ADD, differentiate(expr.left, variable), differentiate(expr.right, variable))
        Op.SUB -> mBin(Op.SUB, differentiate(expr.left, variable), differentiate(expr.right, variable))

        // (u * v)' = u' * v + u * v'
        Op.MUL -> mBin(
            Op.ADD,
            mBin(Op.MUL, differentiate(expr.left, variable), expr.right),
            mBin(Op.MUL, expr.left, differentiate(expr.right, variable)),
        )

        // (u / v)' = (u' * v - u * v') / (v ^ 2)
        Op.DIV -> mBin(
            Op.DIV,
            mBin(
                Op.SUB,
                mBin(Op.MUL, differentiate(expr.left, variable), expr.right),
                mBin(Op.MUL, expr.left, differentiate(expr.right, variable)),
            ),
            mBin(Op.POW, expr.right, mNum(2.0)),
        )

        // (u ^ n)' = n * u^(n - 1) * u', for a numeric n
        Op.POW -> {
            val exponent = expr.right as? MExpr.Num
            if (exponent == null) {
                mNum(0.0)
            } else {
                mBin(
                    Op.MUL,
                    mBin(Op.MUL, mNum(exponent.value), mBin(Op.POW, expr.left, mNum(exponent.value - 1.0))),
                    differentiate(expr.left, variable),
                )
            }
        }

        Op.MOD -> mNum(0.0)
    }
}

/**
 * Symbolic integration, ported from `symIntegrate`.
 *
 * Constants, powers of the named variable, sums, differences and constant multiples. Mathy is
 * explicit that it has no logarithmic rule, no u-substitution and no integration by parts, and
 * falls back to `expr * var` for anything it cannot integrate, which is why [Mathy] labels a result
 * as a fallback instead of presenting it as the integral.
 */
fun integrate(expr: MExpr, variable: String): MExpr = when (expr) {
    is MExpr.Num -> mBin(Op.MUL, mNum(expr.value), mVar(variable))

    is MExpr.Var ->
        if (expr.name == variable) {
            mBin(Op.DIV, mBin(Op.POW, mVar(variable), mNum(2.0)), mNum(2.0))
        } else {
            mBin(Op.MUL, mVar(expr.name), mVar(variable))
        }

    is MExpr.Neg -> mNeg(integrate(expr.operand, variable))

    is MExpr.Call -> mBin(Op.MUL, expr, mVar(variable))

    is MExpr.Bin -> when (expr.op) {
        Op.ADD -> mBin(Op.ADD, integrate(expr.left, variable), integrate(expr.right, variable))
        Op.SUB -> mBin(Op.SUB, integrate(expr.left, variable), integrate(expr.right, variable))

        Op.MUL -> when {
            expr.left is MExpr.Num -> mBin(
                Op.MUL, mNum((expr.left as MExpr.Num).value), integrate(expr.right, variable),
            )
            expr.right is MExpr.Num -> mBin(
                Op.MUL, mNum((expr.right as MExpr.Num).value), integrate(expr.left, variable),
            )
            else -> mBin(Op.MUL, expr, mVar(variable))
        }

        Op.POW -> {
            val base = expr.left
            val exponent = expr.right as? MExpr.Num
            if (base is MExpr.Var && base.name == variable && exponent != null && exponent.value != -1.0) {
                val raised = exponent.value + 1.0
                mBin(Op.DIV, mBin(Op.POW, mVar(variable), mNum(raised)), mNum(raised))
            } else {
                mBin(Op.MUL, expr, mVar(variable))
            }
        }

        Op.DIV, Op.MOD -> mBin(Op.MUL, expr, mVar(variable))
    }
}

/**
 * Whether [expr] is a power of [variable] that integration cannot handle, so a caller can say why
 * the answer is the fallback rather than a real antiderivative.
 */
fun integrateFallback(expr: MExpr, variable: String): Boolean {
    val result = integrate(expr, variable)
    return result is MExpr.Bin && result.op == Op.MUL &&
        result.right is MExpr.Var && (result.right as MExpr.Var).name == variable &&
        result.left !is MExpr.Num
}

// ── Numbers ──────────────────────────────────────────────────────────────────

/**
 * A number the way Mathy prints it: whole values without a decimal point, everything else to six
 * significant figures.
 *
 * Six rather than Mathy's four because the assistant shows these numbers to a person who asked a
 * question, and `0.3333` for a third invites an argument the engine cannot resolve.
 */
fun mathyNumber(value: Double): String {
    if (value.isNaN()) return "not a number"
    if (value.isInfinite()) return if (value > 0) "infinity" else "minus infinity"
    if (abs(value) < 1.0e15 && value == floor(value)) return value.toLong().toString()
    val text = String.format(Locale.US, "%.6g", value)
    return if (text == "-0") "0" else text
}

// ── Rendering ────────────────────────────────────────────────────────────────

private val SUPERSCRIPT: Map<Char, Char> = mapOf(
    '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵',
    '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹', '+' to '⁺', '-' to '⁻',
    '(' to '⁽', ')' to '⁾', 'n' to 'ⁿ', 'i' to 'ⁱ',
)

private fun superscript(text: String): String? {
    val builder = StringBuilder()
    for (character in text) {
        builder.append(SUPERSCRIPT[character] ?: return null)
    }
    return builder.toString()
}

private fun atomic(expr: MExpr): Boolean = expr is MExpr.Num || expr is MExpr.Var

/**
 * Mathy's own text form, the one `symPrint` produces.
 *
 * Kept for round-tripping and for the cases where a plain ASCII expression is the honest thing to
 * show, such as the source of a block a model wrote.
 */
fun MExpr.ascii(): String = when (this) {
    is MExpr.Num -> mathyNumber(value)
    is MExpr.Var -> name
    is MExpr.Neg -> "-(${operand.ascii()})"
    is MExpr.Call -> "${kind.canonical}(${arg.ascii()}, $variable)"
    is MExpr.Bin -> when (op) {
        Op.ADD -> "${left.ascii()} + ${right.ascii()}"
        Op.SUB -> if (right is MExpr.Bin && (right.op == Op.ADD || right.op == Op.SUB)) {
            "${left.ascii()} - (${right.ascii()})"
        } else {
            "${left.ascii()} - ${right.ascii()}"
        }
        Op.MUL -> left.wrapIfSum() + " * " + right.wrapIfSum()
        Op.DIV -> left.wrapIfSum() + " / " + if (atomic(right) || (right is MExpr.Bin && right.op == Op.DIV)) {
            right.ascii()
        } else {
            "(${right.ascii()})"
        }
        Op.MOD -> "${left.ascii()} % ${right.ascii()}"
        Op.POW -> (if (atomic(left)) left.ascii() else "(${left.ascii()})") + "^" +
            (if (atomic(right)) right.ascii() else "(${right.ascii()})")
    }
}

private fun MExpr.wrapIfSum(): String =
    if (this is MExpr.Bin && (op == Op.ADD || op == Op.SUB)) "(${ascii()})" else ascii()

/**
 * A mathematical presentation of the same tree: proper minus and multiplication signs, real
 * superscripts, `d/dx` and `integral` notation, and `pi` and infinity as their symbols.
 *
 * This is what a reader sees, and it is the point at which a plain `x^2` becomes `x²` and
 * `diff(2 * x^3, x)` becomes `d/dx (2x³)` rather than a call to a function called diff.
 */
fun MExpr.unicode(): String = when (this) {
    is MExpr.Num -> mathyNumber(value).replace('-', '−')
    is MExpr.Var -> when (name.lowercase(Locale.UK)) {
        "pi" -> "π"
        "infinity", "inf" -> "∞"
        else -> name
    }
    is MExpr.Neg -> "−" + if (atomic(operand)) operand.unicode() else "(${operand.unicode()})"
    is MExpr.Call -> when (kind) {
        CallKind.DIFF -> {
            // A derivative of a derivative is the second derivative, written d²/dx².
            val inner = arg as? MExpr.Call
            if (inner != null && inner.kind == CallKind.DIFF && inner.variable == variable) {
                "d²/d$variable² (${inner.arg.unicode()})"
            } else {
                "d/d$variable (${arg.unicode()})"
            }
        }
        CallKind.INTEGRATE -> "∫ ${arg.unicode()} d$variable"
    }
    is MExpr.Bin -> when (op) {
        Op.ADD -> "${left.unicode()} + ${right.unicode()}"
        Op.SUB -> "${left.unicode()} − ${right.unicode()}"
        Op.MUL -> "${left.wrapUnicode()} × ${right.wrapUnicode()}"
        Op.DIV -> "${left.wrapUnicode()} / ${right.wrapUnicode()}"
        Op.MOD -> "${left.unicode()} mod ${right.unicode()}"
        Op.POW -> {
            val base = if (atomic(left)) left.unicode() else "(${left.unicode()})"
            val raised = superscript(right.ascii())
            base + (raised ?: "^(${right.unicode()})")
        }
    }
}

private fun MExpr.wrapUnicode(): String =
    if (this is MExpr.Bin && (op == Op.ADD || op == Op.SUB)) "(${unicode()})" else unicode()

/**
 * The same expression as speech, for a device that has only audio.
 *
 * A speech engine reading `6x² − 18x + 12` aloud produces nonsense or silence, so every operator
 * that has a word gets it here.
 */
fun MExpr.spoken(): String = when (this) {
    is MExpr.Num -> mathyNumber(value).replace("-", "minus ")
    is MExpr.Var -> name
    is MExpr.Neg -> "minus " + operand.spoken()
    is MExpr.Call -> when (kind) {
        CallKind.DIFF -> "the derivative of ${arg.spoken()} with respect to $variable"
        CallKind.INTEGRATE -> "the integral of ${arg.spoken()} with respect to $variable"
    }
    is MExpr.Bin -> when (op) {
        Op.ADD -> "${left.spoken()} plus ${right.spoken()}"
        Op.SUB -> "${left.spoken()} minus ${right.spoken()}"
        Op.MUL -> "${left.spoken()} times ${right.spoken()}"
        Op.DIV -> "${left.spoken()} over ${right.spoken()}"
        Op.MOD -> "${left.spoken()} modulo ${right.spoken()}"
        Op.POW -> when ((right as? MExpr.Num)?.value) {
            2.0 -> "${left.spoken()} squared"
            3.0 -> "${left.spoken()} cubed"
            0.5 -> "the square root of ${left.spoken()}"
            else -> "${left.spoken()} to the power of ${right.spoken()}"
        }
    }
}

/** A number as speech, with a minus sign read as a word. */
internal fun spokenNumber(value: Double): String = mathyNumber(value).replace("-", "minus ")
