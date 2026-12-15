package com.prism.core

import com.prism.launcher.mathy.Mathy
import com.prism.launcher.mathy.MathyBridge
import com.prism.launcher.mathy.MathySymbols
import com.prism.launcher.mathy.ascii
import com.prism.launcher.mathy.spoken
import com.prism.launcher.mathy.unicode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mathy inside Prism: the algebra, the language, and the two ways Sam reaches it.
 *
 * ## Why these assertions are exact strings
 *
 * The port's job is to produce the same expressions the C engine produces, and an assertion that
 * only checks "it contains an x" would pass for a wrong coefficient. Each expected value here was
 * derived from Mathy's own rules, so a failure means the port disagrees with the engine rather than
 * that a formatting choice moved.
 *
 * ## What is not covered
 *
 * The `.mty` bytecode format is not ported and has no test, because nothing in Prism reads one. The
 * language tests below use the `.mtyc` source form that a model or a person writes.
 */
class MathyTest {

    private fun value(source: String, name: String): String {
        val result = Mathy.run(source)
        val binding = result.variables.firstOrNull { it.name == name }
        assertNotNull(binding, "$name is not in ${result.variables.map { it.name }}")
        return binding.value.ascii()
    }

    @Test
    fun `multiplication binds tighter than addition`() {
        assertEquals("14", value("x = 2 + 3 * 4", "x"))
    }

    @Test
    fun `powers are right associative`() {
        assertEquals("512", value("x = 2 ^ 3 ^ 2", "x"))
    }

    @Test
    fun `a fractional power is a root`() {
        assertEquals("3", value("x = 9 ^ 0.5", "x"))
    }

    @Test
    fun `a linear equation is solved for its variable`() {
        assertEquals("5", value("3 * x + 6 = 21", "x"))
    }

    @Test
    fun `an equation with a negative constant is solved`() {
        assertEquals("9", value("5 * w + (-10) = 35", "w"))
    }

    @Test
    fun `a variable defined before its dependencies is resolved`() {
        val source = """
            total = 2 * x + 4 * w - k
            k = 7
            5 * w + (-10) = 35
            3 * x + 6 = 21
        """.trimIndent()
        val result = Mathy.run(source)
        assertTrue(result.ok, result.problems.joinToString())
        assertEquals("5", result.variables.first { it.name == "x" }.value.ascii())
        assertEquals("9", result.variables.first { it.name == "w" }.value.ascii())
        assertEquals("39", result.variables.first { it.name == "total" }.value.ascii())
    }

    @Test
    fun `a difference is differentiated by the power rule`() {
        val source = """
            f = x^3 + 5 * x^2 + 12
            df_dx = diff(f, x)
        """.trimIndent()
        assertEquals("3 * x^2 + 10 * x", value(source, "df_dx"))
    }

    @Test
    fun `an integral folds its constant coefficients`() {
        assertEquals("x^3 + 5 * x^2", value("F = integrate(3 * x^2 + 10 * x, x)", "F"))
    }

    @Test
    fun `a second derivative is taken twice`() {
        val source = """
            f = x^3
            d1 = diff(f, x)
            d2 = diff(d1, x)
        """.trimIndent()
        assertEquals("6 * x", value(source, "d2"))
    }

    @Test
    fun `a bare expression is kept as the result`() {
        val result = Mathy.run("diff(x^2, x)")
        assertNotNull(result.result)
        assertEquals("2 * x", result.result.ascii())
    }

    @Test
    fun `a line that will not parse is reported and the rest still runs`() {
        val result = Mathy.run("x = 2 +\ny = 6 * 7")
        assertTrue(result.problems.isNotEmpty())
        assertEquals("42", result.variables.first { it.name == "y" }.value.ascii())
    }

    @Test
    fun `an include is resolved through the caller`() {
        val result = Mathy.run("%%include other.mty\nx = 2", include = { path ->
            if (path == "other.mty") "y = 21" else null
        })
        assertEquals(listOf("other.mty"), result.includes)
        assertEquals("21", result.variables.first { it.name == "y" }.value.ascii())
        assertEquals("2", result.variables.first { it.name == "x" }.value.ascii())
    }

    @Test
    fun `a missing include is reported rather than ignored`() {
        val result = Mathy.run("%%include nowhere.mty\nx = 1")
        assertTrue(result.problems.any { it.contains("nowhere.mty") }, result.problems.joinToString())
    }

    // ── Symbols ──────────────────────────────────────────────────────────────

    @Test
    fun `a power is shown as a superscript`() {
        assertEquals("x²", assertNotNull(Mathy.parse("x^2")).unicode())
    }

    @Test
    fun `a derivative is shown as a derivative`() {
        val expr = assertNotNull(Mathy.parse("diff(x^3, x)"))
        assertTrue(expr.unicode().startsWith("d/dx"), expr.unicode())
    }

    @Test
    fun `an integral is shown with an integral sign`() {
        val expr = assertNotNull(Mathy.parse("integrate(x^2, x)"))
        assertTrue(expr.unicode().startsWith("∫"), expr.unicode())
        assertTrue(expr.unicode().endsWith("dx"), expr.unicode())
    }

    @Test
    fun `symbols a person pastes are readable by the engine`() {
        assertEquals("x^2 + 3 * y", MathySymbols.toMathy("x² + 3 × y"))
        assertTrue(MathySymbols.contains("∫ x dx"))
        assertEquals("the integral of", MathySymbols.featured("∫ x dx").first().spoken)
    }

    @Test
    fun `an answer is spoken rather than spelled`() {
        assertEquals("3 times x squared", assertNotNull(Mathy.parse("3 * x^2")).spoken())
        assertTrue(MathySymbols.spoken("x² + 1").contains("squared"))
    }

    // ── Sentences ────────────────────────────────────────────────────────────

    @Test
    fun `a derivative is read out of a question`() {
        val answer = Mathy.ask("What is the derivative of x^3 + 5 * x^2 + 12 with respect to x?")
        assertNotNull(answer)
        assertTrue(answer.complete)
        assertTrue(answer.text.contains("3 × x²"), answer.text)
        assertTrue(answer.spoken.contains("with respect to x"), answer.spoken)
    }

    @Test
    fun `an indefinite integral says it has a constant`() {
        val answer = Mathy.ask("What is the integral of 3 * x^2 + 4 * x + 10 with respect to x?")
        assertNotNull(answer)
        assertTrue(answer.text.contains("plus a constant"), answer.text)
    }

    @Test
    fun `a definite integral is evaluated at both boundaries`() {
        val answer = Mathy.ask("Integrate 4 * x^3 - 6 * x^2 from 1 to 4 with respect to x")
        assertNotNull(answer)
        assertTrue(answer.complete)
        assertTrue(answer.text.contains("129"), answer.text)
    }

    @Test
    fun `an equation is solved from a sentence`() {
        val answer = Mathy.ask("solve 3x + 6 = 21")
        assertNotNull(answer)
        assertTrue(answer.text.contains("x = 5"), answer.text)
    }

    @Test
    fun `a variable named after the equation is still solved`() {
        val answer = Mathy.ask("Solve for x in 5 * x - 10 = 35")
        assertNotNull(answer)
        assertTrue(answer.text.contains("x = 9"), answer.text)
    }

    @Test
    fun `a non-linear equation is refused honestly`() {
        val answer = Mathy.ask("solve x^2 = 4")
        assertNotNull(answer)
        assertFalse(answer.complete)
        assertTrue(answer.text.contains("linear"), answer.text)
    }

    @Test
    fun `a power is calculated without a model`() {
        val answer = Mathy.ask("what is 2^10")
        assertNotNull(answer)
        assertTrue(answer.text.contains("1024"), answer.text)
    }

    @Test
    fun `plain arithmetic still belongs to the arithmetic skill`() {
        assertNull(Mathy.ask("what is 12 plus 9"))
    }

    @Test
    fun `a sentence with nothing to calculate is not a maths request`() {
        assertNull(Mathy.ask("what is the weather like today"))
    }

    // ── The bridge ───────────────────────────────────────────────────────────

    @Test
    fun `a maths block in a reply is replaced by what it produced`() {
        val reply = "Here is the sum:\n[[mathy]]\nx = 3 * 7\n[[/mathy]]\nThat is all."
        val expanded = MathyBridge.expand(reply)
        assertTrue(expanded.contains("x = 21"), expanded)
        assertFalse(expanded.contains("[[mathy]]"), expanded)
        assertTrue(expanded.contains("That is all."), expanded)
    }

    @Test
    fun `a fenced maths block is expanded too`() {
        val reply = "```mathy\ny = 2^8\n```"
        assertTrue(MathyBridge.expand(reply).contains("y = 256"), MathyBridge.expand(reply))
    }

    @Test
    fun `a reply with no block is left exactly as it was`() {
        val reply = "A straight answer with no maths in it."
        assertEquals(reply, MathyBridge.expand(reply))
    }

    @Test
    fun `a block that will not parse is reported instead of disappearing`() {
        val expanded = MathyBridge.expand("[[mathy]]\nx = 2 +\n[[/mathy]]")
        assertTrue(expanded.contains("Mathy could not"), expanded)
    }

    @Test
    fun `the instructions reach Sam and nobody else`() {
        assertTrue(MathyBridge.forModel("hello", sam = true).contains("[[mathy]]"))
        assertEquals("hello", MathyBridge.forModel("hello", sam = false))
    }

    @Test
    fun `the instructions and the parser agree about the syntax`() {
        // A model that follows the instructions literally has to produce a program this engine runs.
        val example = """
            f = x^3 + 5 * x^2 + 12
            df_dx = diff(f, x)
            area = integrate(3 * x^2, x)
        """.trimIndent()
        val result = Mathy.run(example)
        assertTrue(result.ok, result.problems.joinToString())
        assertEquals(3, result.variables.size)
    }
}
