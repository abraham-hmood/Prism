package com.prism.launcher.circuits

/**
 * Truth statements, truth tables and Karnaugh-map minimisation.
 *
 * ## Statements
 *
 * A truth statement is one or more `Name = expression` lines (separated by newlines or `;`). The
 * expression grammar accepts every common notation:
 *
 *  - NOT: `A'`, `!A`, `~A`, `¬A`, `NOT A`
 *  - AND: `A·B`, `A*B`, `A&B`, `A∧B`, `A AND B`, and juxtaposition `AB` for single-letter names
 *  - OR: `A+B`, `A|B`, `A∨B`, `A OR B`
 *  - XOR: `A^B`, `A⊕B`, `A XOR B`; also `NAND`, `NOR`, `XNOR` as infix words
 *  - constants `0` and `1`, and parentheses
 *
 * Precedence, high to low: NOT, AND, XOR/XNOR, OR -- the convention of digital-design texts.
 *
 * ## Minimisation
 *
 * A K-map groups adjacent 1-cells (Gray-code neighbours, which differ in exactly one variable) into
 * rectangles of 2^k cells; each maximal rectangle is a prime implicant, and the minimum sum of
 * products is the cheapest set of prime implicants that covers every 1 (don't-cares may be used
 * but need not be covered). [KMap] does exactly that, in the tabular form that scales past four
 * variables: implicants that differ in one bit are merged pass by pass (each merge doubles a
 * rectangle), unmerged ones are prime, essential primes are taken first, and the rest of the cover
 * is chosen exactly by Petrick's method (greedy beyond a size bound, which only very wide tables
 * reach).
 */
enum class TruthValue(val symbol: String) {
    ZERO("0"), ONE("1"), DONT_CARE("X");

    fun next(): TruthValue = entries[(ordinal + 1) % entries.size]
}

data class TruthTable(
    val inputs: List<String>,
    val outputs: List<String>,
    /** values[output][row]; row bits are inputs in order, the first input the most significant. */
    val values: List<List<TruthValue>>,
) {
    val rows: Int get() = 1 shl inputs.size

    fun inputBit(row: Int, input: Int): Boolean = (row shr (inputs.size - 1 - input)) and 1 == 1

    fun with(output: Int, row: Int, value: TruthValue): TruthTable =
        copy(values = values.mapIndexed { o, column -> if (o == output) column.mapIndexed { r, v -> if (r == row) value else v } else column })

    /** The table with one column renamed; values are untouched. */
    fun renamed(input: Boolean, index: Int, name: String): TruthTable =
        if (input) copy(inputs = inputs.mapIndexed { i, n -> if (i == index) name else n })
        else copy(outputs = outputs.mapIndexed { i, n -> if (i == index) name else n })

    fun minterms(output: Int): List<Int> = values[output].indices.filter { values[output][it] == TruthValue.ONE }
    fun dontCares(output: Int): List<Int> = values[output].indices.filter { values[output][it] == TruthValue.DONT_CARE }

    companion object {
        fun names(count: Int, start: Char = 'A'): List<String> = (0 until count).map { (start + it).toString() }

        /**
         * Why [name] cannot name a column, or null when it can. Statements read juxtaposed capitals
         * as separate variables (`AB` is A·B), so an all-capitals name longer than one letter would
         * not survive the round trip through the statement.
         */
        fun nameProblem(name: String, others: Collection<String>): String? = when {
            !name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) -> "Use letters, digits and _, starting with a letter"
            name.uppercase() in setOf("AND", "OR", "NOT", "XOR", "NAND", "NOR", "XNOR") -> "\"$name\" is an operator"
            name.length > 1 && name.all { it.isUpperCase() } ->
                "\"$name\" would read as ${name.toList().joinToString("·")}: use ${name.first()}${name.drop(1).lowercase()} or add a digit"
            name in others -> "Another column is already called $name"
            else -> null
        }

        /** Keeps the names of the columns that remain, and gives new columns the next free letters. */
        fun keepNames(old: List<String>, count: Int, reserved: Collection<String> = emptyList()): List<String> {
            val out = old.take(count).toMutableList()
            var letter = 'A'
            while (out.size < count) {
                while (letter.toString() in out || letter.toString() in reserved) letter++
                out += letter.toString()
                letter++
            }
            return out
        }

        fun blank(inputCount: Int, outputCount: Int, inputNames: List<String>? = null, outputNames: List<String>? = null): TruthTable {
            val inputs = inputNames?.take(inputCount)?.takeIf { it.size == inputCount } ?: names(inputCount)
            val outputs = outputNames?.take(outputCount)?.takeIf { it.size == outputCount }
                ?: if (outputCount == 1) listOf("F") else (0 until outputCount).map { "F$it" }
            return TruthTable(inputs, outputs, List(outputCount) { List(1 shl inputCount) { TruthValue.ZERO } })
        }

        /** A table from a statement, inputs taken in order of first appearance unless given. */
        fun fromStatement(statement: TruthStatement, inputs: List<String> = statement.variables()): TruthTable {
            val values = statement.outputs.map { (_, expr) ->
                List(1 shl inputs.size) { row ->
                    val env = inputs.mapIndexed { i, name -> name to ((row shr (inputs.size - 1 - i)) and 1 == 1) }.toMap()
                    if (expr.eval(env)) TruthValue.ONE else TruthValue.ZERO
                }
            }
            return TruthTable(inputs, statement.outputs.map { it.first }, values)
        }
    }
}

// ── Expressions ─────────────────────────────────────────────────────────────────────────────

sealed class BoolExpr {
    data class Var(val name: String) : BoolExpr()
    data class Const(val value: Boolean) : BoolExpr()
    data class Not(val operand: BoolExpr) : BoolExpr()
    data class And(val terms: List<BoolExpr>) : BoolExpr()
    data class Or(val terms: List<BoolExpr>) : BoolExpr()
    data class Xor(val terms: List<BoolExpr>) : BoolExpr()

    fun eval(env: Map<String, Boolean>): Boolean = when (this) {
        is Var -> env[name] ?: false
        is Const -> value
        is Not -> !operand.eval(env)
        is And -> terms.all { it.eval(env) }
        is Or -> terms.any { it.eval(env) }
        is Xor -> terms.count { it.eval(env) } % 2 == 1
    }

    fun variables(into: LinkedHashSet<String> = LinkedHashSet()): LinkedHashSet<String> {
        when (this) {
            is Var -> into += name
            is Const -> Unit
            is Not -> operand.variables(into)
            is And -> terms.forEach { it.variables(into) }
            is Or -> terms.forEach { it.variables(into) }
            is Xor -> terms.forEach { it.variables(into) }
        }
        return into
    }

    /** Engineering notation: `A'B + C`, `A ⊕ B`. */
    fun render(top: Boolean = true): String = when (this) {
        is Var -> name
        is Const -> if (value) "1" else "0"
        is Not -> when (operand) {
            is Var -> operand.name + "'"
            else -> "(" + operand.render() + ")'"
        }
        is And -> terms.joinToString("") { t ->
            when (t) {
                is Or, is Xor -> "(" + t.render(false) + ")"
                is Var -> if (terms.any { it is Var && it.name.length > 1 } || t.name.length > 1) t.name + "·" else t.name
                else -> t.render(false)
            }
        }.trimEnd('·').replace("·(", "(")
        is Or -> terms.joinToString(" + ") { it.render(false) }
        is Xor -> terms.joinToString(" ⊕ ") { t -> if (t is Or) "(" + t.render(false) + ")" else t.render(false) }
    }
}

/** Parsed `Name = expression` lines. */
data class TruthStatement(val outputs: List<Pair<String, BoolExpr>>) {
    fun variables(): List<String> {
        val all = LinkedHashSet<String>()
        outputs.forEach { it.second.variables(all) }
        return all.toList()
    }

    fun render(): String = outputs.joinToString("\n") { (name, expr) -> "$name = ${expr.render()}" }

    companion object {
        /** Parses [text]; throws [IllegalArgumentException] with a readable message on error. */
        fun parse(text: String, defaultOutputs: List<String> = listOf("F")): TruthStatement {
            val lines = text.split('\n', ';').map { it.trim() }.filter { it.isNotEmpty() }
            require(lines.isNotEmpty()) { "Write a truth statement, for example  F = AB + C'" }
            val outputs = lines.mapIndexed { index, line ->
                val eq = line.indexOf('=')
                val name = if (eq > 0) line.substring(0, eq).trim() else defaultOutputs.getOrElse(index) { "F$index" }
                require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) { "\"$name\" is not a valid output name" }
                name to BoolParser(if (eq > 0) line.substring(eq + 1) else line).parse()
            }
            return TruthStatement(outputs)
        }
    }
}

private class BoolParser(text: String) {
    private val tokens: List<String> = tokenize(text)
    private var pos = 0

    fun parse(): BoolExpr {
        val expr = or()
        require(pos == tokens.size) { "Unexpected \"${tokens[pos]}\"" }
        return expr
    }

    private fun peek(): String? = tokens.getOrNull(pos)
    private fun take(): String = tokens[pos++]

    private fun or(): BoolExpr {
        val terms = mutableListOf(xor())
        var nor = false
        while (peek() in setOf("+", "|", "OR", "NOR")) {
            if (take() == "NOR") nor = true
            terms += xor()
        }
        val node = if (terms.size == 1) terms[0] else BoolExpr.Or(terms)
        return if (nor) BoolExpr.Not(node) else node
    }

    private fun xor(): BoolExpr {
        var left = and()
        while (peek() in setOf("^", "XOR", "XNOR")) {
            val op = take()
            val right = and()
            val x = BoolExpr.Xor(listOf(left, right))
            left = if (op == "XNOR") BoolExpr.Not(x) else x
        }
        return left
    }

    private fun and(): BoolExpr {
        val terms = mutableListOf(unary())
        var nand = false
        while (true) {
            val next = peek() ?: break
            when {
                next in setOf("*", "&", "AND") -> { take(); terms += unary() }
                next == "NAND" -> { take(); nand = true; terms += unary() }
                // Juxtaposition: AB, A(B+C), A'B.
                next == "(" || next == "!" || next == "NOT" || next == "0" || next == "1" || isName(next) -> terms += unary()
                else -> break
            }
        }
        val node = if (terms.size == 1) terms[0] else BoolExpr.And(terms)
        return if (nand) BoolExpr.Not(node) else node
    }

    private fun unary(): BoolExpr {
        val token = peek() ?: throw IllegalArgumentException("The statement ends too early")
        var expr = when {
            token == "!" || token == "NOT" -> { take(); BoolExpr.Not(unary()) }
            token == "(" -> {
                take()
                val inner = or()
                require(peek() == ")") { "Missing \")\"" }
                take()
                inner
            }
            token == "0" -> { take(); BoolExpr.Const(false) }
            token == "1" -> { take(); BoolExpr.Const(true) }
            isName(token) -> { take(); BoolExpr.Var(token) }
            else -> throw IllegalArgumentException("Unexpected \"$token\"")
        }
        while (peek() == "'") { take(); expr = BoolExpr.Not(expr) }
        return expr
    }

    private fun isName(token: String): Boolean =
        token.first().isLetter() && token !in setOf("AND", "OR", "NOT", "XOR", "NAND", "NOR", "XNOR")

    companion object {
        fun tokenize(text: String): List<String> {
            val out = mutableListOf<String>()
            var i = 0
            val src = text
                .replace('·', '*').replace('∧', '&').replace('∨', '|').replace('⊕', '^')
                .replace('¬', '!').replace('~', '!').replace('’', '\'').replace('′', '\'')
            while (i < src.length) {
                val c = src[i]
                when {
                    c.isWhitespace() -> i++
                    c in "()+|*&^!'01" -> { out += c.toString(); i++ }
                    c.isLetter() || c == '_' -> {
                        var j = i + 1
                        while (j < src.length && (src[j].isLetterOrDigit() || src[j] == '_')) j++
                        val word = src.substring(i, j)
                        val upper = word.uppercase()
                        when {
                            upper in setOf("AND", "OR", "NOT", "XOR", "NAND", "NOR", "XNOR") -> out += upper
                            // "ABC" with no digits or underscores is three single-letter variables,
                            // the textbook reading of juxtaposed literals. Cin, A1, carry_in stay whole.
                            word.length > 1 && word.all { it.isUpperCase() } -> word.forEach { out += it.toString() }
                            else -> out += word
                        }
                        i = j
                    }
                    c.isDigit() -> throw IllegalArgumentException("Only 0 and 1 are constants (found \"$c\")")
                    else -> throw IllegalArgumentException("Unknown symbol \"$c\"")
                }
            }
            return out
        }
    }
}

// ── K-map minimisation ─────────────────────────────────────────────────────────────────────

/**
 * One K-map group: [mask] bits are the variables the group spans (don't appear in the product),
 * [value] the fixed bits elsewhere. Covers 2^popcount(mask) cells.
 */
data class Implicant(val value: Int, val mask: Int) {
    fun covers(minterm: Int): Boolean = (minterm and mask.inv()) == (value and mask.inv())
    fun literals(bits: Int): Int = bits - Integer.bitCount(mask)

    fun toExpr(names: List<String>): BoolExpr {
        val n = names.size
        val literals = (0 until n).mapNotNull { i ->
            val bit = 1 shl (n - 1 - i)
            if (mask and bit != 0) null
            else if (value and bit != 0) BoolExpr.Var(names[i]) else BoolExpr.Not(BoolExpr.Var(names[i]))
        }
        return when (literals.size) {
            0 -> BoolExpr.Const(true)
            1 -> literals[0]
            else -> BoolExpr.And(literals)
        }
    }
}

object KMap {

    /** The minimum sum-of-products cover of [minterms] over [bits] variables. */
    fun minimize(bits: Int, minterms: Collection<Int>, dontCares: Collection<Int> = emptyList()): List<Implicant> {
        val ones = minterms.toSortedSet()
        if (ones.isEmpty()) return emptyList()
        val all = (ones + dontCares).toSortedSet()
        if (all.size == 1 shl bits) return listOf(Implicant(0, (1 shl bits) - 1))
        val primes = primeImplicants(all.map { Implicant(it, 0) })
        return cover(primes, ones, bits)
    }

    /** Merges groups that differ in exactly one fixed bit (adjacent K-map rectangles) until none do. */
    fun primeImplicants(start: List<Implicant>): List<Implicant> {
        var current = start.toSet()
        val primes = LinkedHashSet<Implicant>()
        while (current.isNotEmpty()) {
            val merged = HashSet<Implicant>()
            val used = HashSet<Implicant>()
            val byMask = current.groupBy { it.mask }
            byMask.values.forEach { group ->
                val list = group.sortedBy { Integer.bitCount(it.value) }
                for (i in list.indices) for (j in i + 1 until list.size) {
                    val a = list[i]
                    val b = list[j]
                    val diff = a.value xor b.value
                    if (Integer.bitCount(diff) == 1) {
                        merged += Implicant(a.value and b.value, a.mask or diff)
                        used += a
                        used += b
                    }
                }
            }
            primes += current - used
            current = merged
        }
        return primes.toList()
    }

    private fun cover(primes: List<Implicant>, ones: Set<Int>, bits: Int): List<Implicant> {
        val chosen = LinkedHashSet<Implicant>()
        val remaining = ones.toMutableSet()
        // Essential prime implicants: the only group covering some 1-cell.
        ones.forEach { m ->
            val covering = primes.filter { it.covers(m) }
            if (covering.size == 1) chosen += covering[0]
        }
        chosen.forEach { p -> remaining.removeAll { p.covers(it) } }
        if (remaining.isEmpty()) return order(chosen.toList(), bits)
        val candidates = primes.filter { it !in chosen && remaining.any(it::covers) }
        val rest = if (candidates.size <= 16) petrick(candidates, remaining, bits) else greedy(candidates, remaining, bits)
        return order((chosen + rest).toList(), bits)
    }

    /** Exact: every subset by increasing size, cheapest in literals among the smallest that covers. */
    private fun petrick(candidates: List<Implicant>, remaining: Set<Int>, bits: Int): List<Implicant> {
        var best: List<Implicant>? = null
        var bestCost = Int.MAX_VALUE
        for (size in 1..candidates.size) {
            for (subset in combinations(candidates, size)) {
                if (remaining.all { m -> subset.any { it.covers(m) } }) {
                    val cost = subset.sumOf { it.literals(bits) }
                    if (cost < bestCost) { bestCost = cost; best = subset }
                }
            }
            if (best != null) return best
        }
        return candidates
    }

    private fun greedy(candidates: List<Implicant>, remaining: Set<Int>, bits: Int): List<Implicant> {
        val left = remaining.toMutableSet()
        val out = mutableListOf<Implicant>()
        while (left.isNotEmpty()) {
            val pick = candidates.maxWith(compareBy<Implicant> { p -> left.count(p::covers) }.thenBy { -it.literals(bits) })
            out += pick
            left.removeAll(pick::covers)
        }
        return out
    }

    private fun <T> combinations(items: List<T>, size: Int): Sequence<List<T>> = sequence {
        val idx = IntArray(size) { it }
        while (true) {
            yield(idx.map { items[it] })
            var i = size - 1
            while (i >= 0 && idx[i] == items.size - size + i) i--
            if (i < 0) break
            idx[i]++
            for (j in i + 1 until size) idx[j] = idx[j - 1] + 1
        }
    }

    private fun order(list: List<Implicant>, bits: Int) =
        list.sortedWith(compareBy<Implicant> { it.literals(bits) }.thenByDescending { it.value })

    /** The minimised expression for one output of [table]. */
    fun minimizedExpr(table: TruthTable, output: Int): BoolExpr {
        val groups = minimize(table.inputs.size, table.minterms(output), table.dontCares(output))
        return when (groups.size) {
            0 -> BoolExpr.Const(false)
            1 -> groups[0].toExpr(table.inputs)
            else -> BoolExpr.Or(groups.map { it.toExpr(table.inputs) })
        }
    }

    /** "Minimize": every output of [table] as a minimised statement. */
    fun minimizedStatement(table: TruthTable): TruthStatement =
        TruthStatement(table.outputs.indices.map { table.outputs[it] to minimizedExpr(table, it) })

    /**
     * If output [output] is the parity (XOR) -- or its complement -- of some subset of inputs, that
     * subset and whether it is inverted. Parity functions are the K-map's worst case (a checkerboard
     * with no groups), so a synthesiser that only knew sums of products would build an adder's sum
     * from four 3-input ANDs; one XOR chain is what a designer uses.
     */
    fun parityOf(table: TruthTable, output: Int): Pair<List<Int>, Boolean>? {
        val n = table.inputs.size
        if (n == 0 || table.dontCares(output).size == table.rows) return null
        for (subset in 1 until (1 shl n)) {
            if (Integer.bitCount(subset) < 2) continue
            for (inverted in listOf(false, true)) {
                val match = (0 until table.rows).all { row ->
                    val v = table.values[output][row]
                    if (v == TruthValue.DONT_CARE) return@all true
                    val parity = Integer.bitCount(row and subset) % 2 == 1
                    (parity != inverted) == (v == TruthValue.ONE)
                }
                if (match) {
                    val inputs = (0 until n).filter { subset and (1 shl (n - 1 - it)) != 0 }
                    return inputs to inverted
                }
            }
        }
        return null
    }
}
