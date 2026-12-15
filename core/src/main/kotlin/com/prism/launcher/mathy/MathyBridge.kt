package com.prism.launcher.mathy

import java.util.Locale

/**
 * How a text model uses Mathy, whichever model it is.
 *
 * ## Why this is prompt text and a text transform rather than a tool call
 *
 * Prism has five ways to reach a model (cloud, Ollama, on-device GGUF, a peer's model over the mesh,
 * and CakeChat), and only two of them have a native tool-calling channel. A tool definition would
 * therefore work on some backends, work differently on others, and do nothing at all on CakeChat,
 * which is a seq2seq dialogue model with no notion of a tool.
 *
 * A block in the reply works everywhere, because every backend returns text. The model is told how
 * to write the block, and [expand] runs it and puts the answer in its place. Nothing about the
 * model's backend appears in that contract, which is what makes "any text model can use Mathy"
 * true rather than approximately true.
 *
 * ## Why the answer replaces the block
 *
 * A model that computes a derivative itself can be wrong, and a model shown the right answer and
 * asked to repeat it can be wrong in a different way. Replacing the block removes the second
 * chance to be wrong: the numbers in the reply came from the engine.
 */
object MathyBridge {

    /**
     * What Sam is told about Mathy.
     *
     * Short on purpose. A local model with a small context pays for every line of this twice, once
     * here and once in whatever it says back, and the syntax section is the part it needs.
     */
    val instructions: String = """
        You have Mathy, an exact maths engine built into Prism. Use it for any calculation that is symbolic or needs more than one step: powers, algebra, equations, derivatives and integrals.

        To use it, write a block like this:

        [[mathy]]
        f = x^3 + 5 * x^2 + 12
        df_dx = diff(f, x)
        area = integrate(3 * x^2, x)
        [[/mathy]]

        Prism runs the block and replaces it with the solved values. Do not work the answer out yourself.

        The language is one statement per line:
        - name = expression binds a value.
        - 3 * x + 6 = 21 is an equation, and Mathy solves for x.
        - diff(expression, variable) differentiates and integrate(expression, variable) integrates.
        - Operators are + - * / % ^ and parentheses. Write multiplication explicitly: 3 * x, not 3x.
        - There is no square root function; write a square root as x^0.5.

        Mathy solves linear equations in one variable, and differentiates and integrates powers, sums and constant multiples. Do not send it trigonometry, logarithms or quadratic isolation.
    """.trimIndent()

    /** The block markers a model might use, longest lived first. */
    private val BLOCKS = listOf(
        Regex("\\[\\[mathy]]([\\s\\S]*?)\\[\\[/mathy]]", RegexOption.IGNORE_CASE),
        Regex("<<mathy>>([\\s\\S]*?)<</mathy>>", RegexOption.IGNORE_CASE),
        Regex("```(?:mathy|mtyc)\\s*\\n([\\s\\S]*?)```", RegexOption.IGNORE_CASE),
    )

    /**
     * [prompt] with Mathy's instructions in front of it, for Sam only.
     *
     * The instructions go first because a prompt is assembled as persona, recap, history, message,
     * and a rule stated before the conversation reads as framing rather than as a late correction.
     */
    fun forModel(prompt: String, sam: Boolean): String =
        if (!sam || prompt.isBlank()) prompt else instructions + "\n\n" + prompt

    /** Whether [reply] asks Prism to run something. */
    fun hasBlock(reply: String): Boolean = BLOCKS.any { it.containsMatchIn(reply) }

    /**
     * [reply] with every Mathy block replaced by what it produced.
     *
     * A block that will not parse is replaced by an honest line naming the problem, never left in
     * the reply and never quietly deleted: the model's prose around it was written expecting an
     * answer, and a gap would leave the user with a sentence about a result that is not there.
     */
    fun expand(reply: String): String = runCatching {
        var out = reply
        for (pattern in BLOCKS) {
            out = pattern.replace(out) { match -> render(match.groupValues[1]) }
        }
        out
    }.getOrDefault(reply)

    /**
     * A whole reply that is only maths, run as a program.
     *
     * Not part of [expand]: a caller uses this when the user asked for a calculation and the model
     * answered with the program itself rather than a block around it.
     */
    fun run(source: String): Mathy.Result = Mathy.run(source)

    /** [text] as a speech engine should receive it. */
    fun spoken(text: String): String = MathySymbols.spoken(text)

    /**
     * The result of one block, formatted for the reply.
     *
     * The values are shown one per line. A line that failed is reported with its number, because a
     * block of five lines that produced four answers is worth showing with the failure named rather
     * than discarding.
     */
    private fun render(source: String): String {
        val result = Mathy.run(source)
        val body = result.display()

        if (body.isBlank()) {
            val problem = result.problems.firstOrNull() ?: "it produced no values."
            return "Mathy could not run that: $problem"
        }
        return body
    }

    /**
     * A short description of the maths [reply] uses, for a log line or a diagnostics entry.
     *
     * This is the "does the reply use symbols" check: it names the integral sign, a partial
     * derivative, an inequality, and so on, so a report can say what was rendered rather than only
     * that something was.
     */
    fun symbolsIn(reply: String): String = MathySymbols.describe(reply)

    /** Whether [reply] uses any mathematical symbol at all. */
    fun usesSymbols(reply: String): Boolean = MathySymbols.contains(reply)

    /** A language tag, kept for callers that log the locale a symbol was read in. */
    internal fun tagOf(locale: Locale): String = locale.toLanguageTag()
}
