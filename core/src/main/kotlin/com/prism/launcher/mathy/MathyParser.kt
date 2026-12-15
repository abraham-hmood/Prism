package com.prism.launcher.mathy

import java.util.Locale

/**
 * A `.mtyc` program that cannot be parsed, with the reason.
 *
 * Mathy's C parser prints to stderr and skips the token it does not understand, which for an
 * assistant means silently answering a different question than the one asked. Nothing is skipped
 * here: a statement either parses or says why it did not, and [Mathy] reports the line.
 */
internal class MathySyntaxException(message: String) : Exception(message)

/** One line of a Mathy program, in the shape its compiler gives each kind. */
internal sealed interface Stmt {
    /** `y = expression`, where the left hand side is a single name. */
    data class Assign(val name: String, val value: MExpr) : Stmt

    /** `A * x + B = C`, where the left hand side is more than a name. */
    data class Equate(val lhs: MExpr, val rhs: MExpr) : Stmt

    /** A bare expression, which Mathy evaluates and discards. */
    data class Expression(val value: MExpr) : Stmt
}

/**
 * Mathy's language: the lexer from `src/lexicon/lexicon.c` and the recursive descent parser from
 * `src/tree/tree.c`, over the same token set and the same precedence.
 *
 * Statements are newline separated, indentation means nothing, `#` and `//` start a comment, a
 * name is `[A-Za-z_][A-Za-z0-9_]*`, numbers may carry a decimal point, and the operators are
 * `+ - * / % ^ = ( ) ,`. Powers are right associative and bind tighter than multiplication; `%`
 * casts to a whole number the way the C engine does.
 */
internal object MathyParser {

    private enum class Kind { NUMBER, NAME, OPERATOR, LPAREN, RPAREN, COMMA, NEWLINE, EOF }

    private data class Token(val kind: Kind, val text: String) {
        /** What the parser should call this when it reports that it did not expect it. */
        fun describe(): String = if (kind == Kind.NEWLINE) "the end of the line" else "'$text'"
    }

    /** Every statement in [source]. Throws [MathySyntaxException] on the first one that will not parse. */
    fun statements(source: String): List<Stmt> {
        val cursor = Cursor(lex(source))
        val out = ArrayList<Stmt>()
        while (true) {
            cursor.skipNewlines()
            if (cursor.current.kind == Kind.EOF) break
            out += statement(cursor)
            if (cursor.current.kind == Kind.EOF) break
            if (cursor.current.kind != Kind.NEWLINE) {
                throw MathySyntaxException("Unexpected ${cursor.current.describe()} after a complete statement.")
            }
        }
        return out
    }

    /** A single expression with no `=` in it, for callers that already know what they have. */
    fun expression(source: String): MExpr {
        val cursor = Cursor(lex(source))
        cursor.skipNewlines()
        if (cursor.current.kind == Kind.EOF) throw MathySyntaxException("There is no expression here.")
        val parsed = additive(cursor)
        cursor.skipNewlines()
        if (cursor.current.kind != Kind.EOF) {
            throw MathySyntaxException("Unexpected ${cursor.current.describe()} after a complete expression.")
        }
        return parsed
    }

    /** A single expression that may contain `=`, returned as an [Stmt.Equate]. */
    fun equation(source: String): Stmt.Equate {
        val cursor = Cursor(lex(source))
        cursor.skipNewlines()
        val left = additive(cursor)
        if (!cursor.matchOperator("=")) throw MathySyntaxException("There is no '=' in this equation.")
        val right = additive(cursor)
        cursor.skipNewlines()
        if (cursor.current.kind != Kind.EOF) {
            throw MathySyntaxException("Unexpected ${cursor.current.describe()} after a complete equation.")
        }
        return Stmt.Equate(left, right)
    }

    // ── Grammar ──────────────────────────────────────────────────────────────

    private fun statement(cursor: Cursor): Stmt {
        val left = additive(cursor)
        if (cursor.matchOperator("=")) {
            val right = additive(cursor)
            return if (left is MExpr.Var) Stmt.Assign(left.name, right) else Stmt.Equate(left, right)
        }
        return Stmt.Expression(left)
    }

    private fun additive(cursor: Cursor): MExpr {
        var left = multiplicative(cursor)
        while (true) {
            left = when {
                cursor.matchOperator("+") -> mBin(Op.ADD, left, multiplicative(cursor))
                cursor.matchOperator("-") -> mBin(Op.SUB, left, multiplicative(cursor))
                else -> return left
            }
        }
    }

    private fun multiplicative(cursor: Cursor): MExpr {
        var left = power(cursor)
        while (true) {
            left = when {
                cursor.matchOperator("*") -> mBin(Op.MUL, left, power(cursor))
                cursor.matchOperator("/") -> mBin(Op.DIV, left, power(cursor))
                cursor.matchOperator("%") -> mBin(Op.MOD, left, power(cursor))
                else -> return left
            }
        }
    }

    private fun power(cursor: Cursor): MExpr {
        val left = unary(cursor)
        // Right associative, exactly as parsePower recurses into itself.
        if (cursor.matchOperator("^")) return mBin(Op.POW, left, power(cursor))
        return left
    }

    private fun unary(cursor: Cursor): MExpr {
        if (cursor.matchOperator("+")) return unary(cursor)
        if (cursor.matchOperator("-")) return mNeg(unary(cursor))
        return primary(cursor)
    }

    private fun primary(cursor: Cursor): MExpr {
        val token = cursor.current
        when (token.kind) {
            Kind.NUMBER -> {
                cursor.advance()
                val value = token.text.toDoubleOrNull()
                    ?: throw MathySyntaxException("'${token.text}' is not a number Mathy can read.")
                return mNum(value)
            }

            Kind.NAME -> {
                cursor.advance()
                if (!cursor.matchKind(Kind.LPAREN)) return mVar(token.text)
                val args = ArrayList<MExpr>()
                if (cursor.current.kind != Kind.RPAREN) {
                    args += additive(cursor)
                    while (cursor.matchKind(Kind.COMMA)) args += additive(cursor)
                }
                cursor.expect(Kind.RPAREN, "')' to close ${token.text}(")
                val kind = CallKind.of(token.text)
                    ?: throw MathySyntaxException(
                        "Mathy has no function named '${token.text}'. It knows diff and integrate; a square root " +
                            "is written with a fractional power, as in x^0.5.",
                    )
                val arg = args.firstOrNull()
                    ?: throw MathySyntaxException("${token.text} needs an expression to work on.")
                val variable = when (val second = args.getOrNull(1)) {
                    null -> "x"
                    is MExpr.Var -> second.name
                    else -> throw MathySyntaxException(
                        "${token.text} has to be told which variable to use, and that has to be a name.",
                    )
                }
                return MExpr.Call(kind, arg, variable)
            }

            Kind.LPAREN -> {
                cursor.advance()
                val inner = additive(cursor)
                cursor.expect(Kind.RPAREN, "')' to close '('")
                return inner
            }

            else -> throw MathySyntaxException(
                "Expected a number, a name or '(' but found ${token.describe()}.",
            )
        }
    }

    // ── Lexer ────────────────────────────────────────────────────────────────

    private fun lex(source: String): List<Token> {
        val tokens = ArrayList<Token>()
        var i = 0
        val length = source.length
        while (i < length) {
            val c = source[i]
            when {
                c == '\n' -> {
                    tokens += Token(Kind.NEWLINE, "\n")
                    i++
                }

                c == ' ' || c == '\t' || c == '\r' -> i++

                c == '#' -> {
                    while (i < length && source[i] != '\n') i++
                }

                c == '/' && i + 1 < length && source[i + 1] == '/' -> {
                    while (i < length && source[i] != '\n') i++
                }

                c.isDigit() -> {
                    val start = i
                    var dots = 0
                    while (i < length && (source[i].isDigit() || source[i] == '.')) {
                        if (source[i] == '.') dots++
                        i++
                    }
                    if (dots > 1) throw MathySyntaxException("'${source.substring(start, i)}' has more than one decimal point.")
                    tokens += Token(Kind.NUMBER, source.substring(start, i))
                }

                c.isLetter() || c == '_' -> {
                    val start = i
                    while (i < length && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                    tokens += Token(Kind.NAME, source.substring(start, i))
                }

                else -> {
                    val kind = when (c) {
                        '(' -> Kind.LPAREN
                        ')' -> Kind.RPAREN
                        ',' -> Kind.COMMA
                        '+', '-', '*', '/', '%', '^', '=' -> Kind.OPERATOR
                        else -> throw MathySyntaxException(
                            "Mathy does not understand '$c'. Its operators are + - * / % ^ and =.",
                        )
                    }
                    tokens += Token(kind, c.toString())
                    i++
                }
            }
        }
        tokens += Token(Kind.EOF, "the end of the statement")
        return tokens
    }

    private class Cursor(private val tokens: List<Token>) {
        private var index = 0

        val current: Token get() = tokens[index.coerceIn(0, tokens.size - 1)]

        fun advance(): Token {
            val token = current
            if (index < tokens.size - 1) index++
            return token
        }

        fun skipNewlines() {
            while (current.kind == Kind.NEWLINE) advance()
        }

        fun matchKind(kind: Kind): Boolean {
            if (current.kind != kind) return false
            advance()
            return true
        }

        fun matchOperator(symbol: String): Boolean {
            if (current.kind != Kind.OPERATOR || current.text != symbol) return false
            advance()
            return true
        }

        fun expect(kind: Kind, what: String): Token {
            if (current.kind != kind) {
                throw MathySyntaxException("Expected $what but found ${current.describe()}.")
            }
            return advance()
        }
    }
}
