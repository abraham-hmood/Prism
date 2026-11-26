package com.prism.launcher.theme

/**
 * A theme layout tree as Kotlin source.
 *
 * The theme creator already has two views of the same tree: the drag canvas and the layout XML.
 * This is the third -- the SAME `ThemeNode` data the renderers consume, written the way a
 * developer would construct it in code. That makes it useful for the two things people actually
 * do with a layout they have drawn: reading it in a language they are already editing, and
 * pasting one node into a plugin or a test.
 *
 * IT IS DELIBERATELY A CONSTRUCTOR EXPRESSION, not a builder DSL. Prism has no `themeLayout { }`
 * function, so emitting one would produce code that does not compile against this repository --
 * the worst possible output for a tab whose whole point is to be copied. `ThemeNode(tag, attrs,
 * children)` is the real API.
 *
 * ATTRIBUTES KEEP THEIR ORDER. They live in a LinkedHashMap upstream because the XML round-trip
 * depends on that order, and code generated from a tree should read the way the XML did.
 */
object ThemeKotlin {

    /**
     * One node and its subtree, as a Kotlin expression.
     *
     * Leaves stay on one line: a 40-line layout of dividers and spacers should not become 200
     * lines of empty `mutableListOf()`. A node with children is always written out, because that
     * is where the nesting is.
     */
    fun expression(node: ThemeNode, indent: Int = 0): String {
        val pad = "    ".repeat(indent)
        val inner = "    ".repeat(indent + 1)
        val closing = pad

        if (node.children.isEmpty()) {
            val attrs = node.attrs.entries.joinToString(", ") { (key, value) ->
                "\"" + escape(key) + "\" to \"" + escape(value) + "\""
            }
            val suffix = if (attrs.isEmpty()) "" else ", attrs = linkedMapOf(" + attrs + ")"
            return pad + "ThemeNode(\"" + escape(node.tag) + "\"" + suffix + ")"
        }

        val parts = mutableListOf<String>()
        parts += inner + "\"" + escape(node.tag) + "\""
        if (node.attrs.isNotEmpty()) parts += attrBlock(node.attrs, indent + 1)
        if (node.children.isNotEmpty()) parts += childBlock(node.children, indent + 1)

        return pad + "ThemeNode(\n" +
            parts.joinToString(",\n") + ",\n" +
            closing + ")"
    }

    /** A whole layout tree, ready to paste: the root expression, nothing else. */
    fun layout(root: ThemeNode): String = expression(root)

    /**
     * Reads the constructor expression this object writes back into a layout tree.
     *
     * The theme CODE tab is a view of the layout, not a second source of truth. A tool asked to
     * change that code therefore has to bring the tree with it, otherwise it would only be
     * editing a string that no renderer consumes. This accepts the subset [expression] emits --
     * `ThemeNode` with optional `attrs = linkedMapOf(...)` and `children = mutableListOf(...)` --
     * including trailing commas, both regular and raw strings, and the usual Kotlin escapes.
     *
     * It is deliberately strict about anything it does not understand. A partially-read tree is
     * worse than a refusal: it would save a layout with silently missing children.
     */
    fun parse(source: String): Result<ThemeNode> = runCatching {
        val parser = Parser(source)
        val root = parser.node()
        parser.finish()
        root
    }

    /** How many nodes a subtree holds, counting itself. Shown beside a view's name. */
    fun size(node: ThemeNode): Int = 1 + node.children.sumOf { size(it) }

    /**
     * Text for one row of the view list: the tag, then what distinguishes it.
     *
     * An id wins, because that is how a node is referred to anywhere else; otherwise the first
     * human-readable attribute (`text`, `name`, `title`), because a list of six identical `row`
     * entries is not a list.
     */
    fun label(node: ThemeNode): String {
        val detail = node.attr("id")
            ?: node.attr("text")
            ?: node.attr("name")
            ?: node.attr("title")
            ?: node.attr("class")
        if (detail.isNullOrBlank()) return node.tag
        val trimmed = if (detail.length > 26) detail.take(25) + "…" else detail
        return node.tag + "  " + trimmed
    }

    /** The nodes a layout is made of, depth-first, with their indentation level. */
    fun flatten(root: ThemeNode): List<Pair<ThemeNode, Int>> {
        val result = mutableListOf<Pair<ThemeNode, Int>>()
        fun step(node: ThemeNode, depth: Int) {
            result += node to depth
            node.children.forEach { step(it, depth + 1) }
        }
        step(root, 0)
        return result
    }

    private fun attrBlock(attrs: LinkedHashMap<String, String>, indent: Int): String {
        val pad = "    ".repeat(indent)
        val inner = "    ".repeat(indent + 1)
        val entries = attrs.entries.joinToString(",\n") { (key, value) ->
            inner + "\"" + escape(key) + "\" to \"" + escape(value) + "\""
        }
        return pad + "attrs = linkedMapOf(\n" + entries + ",\n" + pad + ")"
    }

    private fun childBlock(children: List<ThemeNode>, indent: Int): String {
        val pad = "    ".repeat(indent)
        val inner = "    ".repeat(indent + 1)
        val body = children.joinToString(",\n") { expression(it, indent + 1) }
        return pad + "children = mutableListOf(\n" + body + ",\n" + pad + ")"
    }

    /**
     * Kotlin string escaping.
     *
     * `$` matters: theme attributes carry colour references like `"@accent"` and layout text can
     * contain a literal dollar sign, both of which a Kotlin string would try to interpolate.
     */
    private fun escape(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("$", "\\$")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")

    private class Parser(private val source: String) {

        private var index = 0

        fun node(): ThemeNode {
            expectWord("ThemeNode")
            expect('(')
            val tag = string()
            val attrs = LinkedHashMap<String, String>()
            val children = mutableListOf<ThemeNode>()
            skipSpace()
            while (peek() == ',') {
                index++
                skipSpace()
                if (peek() == ')') break
                when (val field = word()) {
                    "attrs" -> {
                        expect('=')
                        attrs.putAll(stringMap())
                    }
                    "children" -> {
                        expect('=')
                        children.addAll(nodeList())
                    }
                    else -> fail("Expected attrs or children, not '$field'")
                }
                skipSpace()
            }
            expect(')')
            return ThemeNode(tag, attrs, children)
        }

        fun finish() {
            skipSpace()
            if (peek() == ';') {
                index++
                skipSpace()
            }
            if (index < source.length) fail("Unexpected text after the layout expression")
        }

        private fun nodeList(): List<ThemeNode> {
            skipSpace()
            val name = word()
            if (name !in setOf("mutableListOf", "listOf")) {
                fail("Expected mutableListOf(...) for children")
            }
            expect('(')
            val nodes = mutableListOf<ThemeNode>()
            skipSpace()
            if (peek() == ')') {
                index++
                return nodes
            }
            while (true) {
                nodes += node()
                skipSpace()
                if (peek() == ',') {
                    index++
                    skipSpace()
                    if (peek() == ')') {
                        index++
                        break
                    }
                    continue
                }
                expect(')')
                break
            }
            return nodes
        }

        private fun stringMap(): Map<String, String> {
            skipSpace()
            val name = word()
            if (name !in setOf("linkedMapOf", "mapOf", "hashMapOf")) {
                fail("Expected linkedMapOf(...) for attrs")
            }
            expect('(')
            val result = LinkedHashMap<String, String>()
            skipSpace()
            if (peek() == ')') {
                index++
                return result
            }
            while (true) {
                val key = string()
                skipSpace()
                if (word() != "to") fail("Expected 'to' between an attribute name and value")
                result[key] = string()
                skipSpace()
                if (peek() == ',') {
                    index++
                    skipSpace()
                    if (peek() == ')') {
                        index++
                        break
                    }
                    continue
                }
                expect(')')
                break
            }
            return result
        }

        private fun string(): String {
            skipSpace()
            if (startsWith("\"\"\"")) {
                index += 3
                val end = source.indexOf("\"\"\"", index)
                if (end < 0) fail("Unterminated raw string")
                val value = source.substring(index, end)
                index = end + 3
                return value
            }
            expect('"')
            val out = StringBuilder()
            while (index < source.length) {
                val char = source[index++]
                when (char) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (index >= source.length) fail("Unterminated escape")
                        when (val escaped = source[index++]) {
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'b' -> out.append('\b')
                            '\\' -> out.append('\\')
                            '"' -> out.append('"')
                            '\'' -> out.append('\'')
                            '$' -> out.append('$')
                            'u' -> {
                                if (index + 4 > source.length) fail("Incomplete Unicode escape")
                                val hex = source.substring(index, index + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: fail("Invalid Unicode escape '\\u$hex'")
                                out.append(code.toChar())
                                index += 4
                            }
                            else -> fail("Unsupported escape '\\$escaped'")
                        }
                    }
                    else -> out.append(char)
                }
            }
            fail("Unterminated string")
        }

        private fun word(): String {
            skipSpace()
            val start = index
            while (index < source.length) {
                val char = source[index]
                if (char.isLetterOrDigit() || char == '_' || char == '.') index++ else break
            }
            if (start == index) fail("Expected a name")
            return source.substring(start, index)
        }

        private fun expectWord(value: String) {
            skipSpace()
            if (!startsWith(value)) fail("Expected '$value'")
            index += value.length
        }

        private fun expect(char: Char) {
            skipSpace()
            if (peek() != char) fail("Expected '$char'")
            index++
        }

        private fun peek(): Char = if (index < source.length) source[index] else '\u0000'

        private fun startsWith(value: String): Boolean = source.startsWith(value, index)

        private fun skipSpace() {
            while (index < source.length && source[index].isWhitespace()) index++
        }

        private fun fail(message: String): Nothing =
            throw IllegalArgumentException("$message (at character ${index + 1})")
    }
}
