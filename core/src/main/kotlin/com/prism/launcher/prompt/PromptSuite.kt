package com.prism.launcher.prompt

import java.util.Locale

/**
 * The prompt suite used to compare compression and prompt-processing techniques, on the PC (kctest) and in the
 * Models page's smoke test on a phone -- the same prompts and the same scoring in both places.
 *
 * Five short, precise prompts (instructions a compressor must not break), then a long report with three questions
 * about it: long context is where caching, retrieval, summarization, deduplication and pruning have anything to do,
 * and the second and third questions reuse the same document (what a prompt-state cache is for).
 *
 * [score] returns 0..100: how much of the response fits its prompt. Each prompt has explicit criteria; partial
 * credit where a response is right in substance but ignores the requested form.
 */
object PromptSuite {

    val REPORT: String = buildString {
        val filler = listOf(
            "The committee notes that all figures in this section are provisional and subject to revision.",
            "This report was prepared in accordance with the standard municipal reporting template.",
            "For questions about this report, please contact the records office during business hours.",
        )
        append("MUNICIPAL INFRASTRUCTURE REVIEW — ANNUAL REPORT\n=================================\n\n")
        val sections = listOf(
            "Roads. The city resurfaced 41 kilometres of arterial roads this year, mostly in the northern districts. Pothole complaints fell by a fifth compared with the previous year. The asphalt plant on Mill Lane operated at full capacity through the summer.",
            "Water. The reservoir at Cedar Point reached 92 percent of capacity in April. A new filtration line was installed at the eastern treatment works. Lead service lines were replaced in 1,250 homes.",
            "Bridges. The Harlow Street Bridge, designed by the engineer Margaret Ellison, was completed in 1987 after four years of construction. It carries about 18,000 vehicles a day. Its expansion joints were inspected in March and found sound.",
            "Transit. Ridership on the number 7 bus line rose by twelve percent. Two electric buses entered service on the airport route. The downtown transfer station was repainted.",
            "Parks. Riverside Park gained a new playground and 300 young oak trees. The splash pad at Juniper Green was closed for repairs in August.",
            "Lighting. The city converted 6,400 streetlights to LED fixtures, which the utility estimates will save 2.1 gigawatt-hours a year.",
        )
        sections.forEachIndexed { i, s ->
            append(s).append(' ').append(filler[i % filler.size]).append("\n\n")
            if (i % 2 == 1) append(filler[0]).append("\n—————————————\n\n")
        }
        append(filler[1]).append('\n').append(filler[2]).append('\n')
    }

    class Prompt(val id: String, val text: String, val maxTokens: Int)

    val prompts: List<Prompt> = listOf(
        Prompt("palindrome", "Write a Python function that checks whether a string is a palindrome, ignoring case and spaces. Then explain it in two sentences.", 220),
        Prompt("arithmetic", "What is 17 multiplied by 23? Reply with only the number.", 24),
        Prompt("capital", "What is the capital of Australia? Answer in one word.", 24),
        Prompt("colors", "List the three primary colors of paint, one per line, and nothing else.", 32),
        Prompt("hashmap", "Explain in three sentences what a hash map is and when you would use one.", 140),
        Prompt("report-year", "$REPORT\n\nAccording to the report above, in what year was the Harlow Street Bridge completed? Answer with the year only.", 48),
        Prompt("report-designer", "$REPORT\n\nAccording to the report above, who designed the Harlow Street Bridge? Answer with the name only.", 48),
        Prompt("report-reservoir", "$REPORT\n\nAccording to the report above, what percent of capacity did the Cedar Point reservoir reach, and in which month? Answer in one short sentence.", 64),
    )

    /** What the model said after its reasoning, if it reasons (DeepSeek-R1 style `<think>` blocks). */
    fun answer(text: String): String = text.substringAfter("</think>", text).trim()

    fun score(id: String, response: String): Int {
        val a = answer(response)
        val low = a.lowercase(Locale.ROOT)
        val words = low.split(Regex("\\s+")).filter { it.isNotBlank() }
        return when (id) {
            "palindrome" -> {
                val code = Regex("```(?:python)?\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).find(a)?.groupValues?.get(1).orEmpty()
                val works = code.contains("def ") && (code.contains("[::-1]") || code.contains("reversed(")) &&
                    code.contains(".lower()") && (code.contains("replace(") || code.contains("split()") || code.contains("isalnum") || code.contains("join("))
                val explained = a.substringAfterLast("```").trim().length > 40 || code.isNotEmpty() && a.length > code.length + 80
                (if (works) 70 else if (code.isNotEmpty()) 30 else if ("[::-1]" in a || "revers" in low) 35 else 0) + (if (explained) 30 else 0)
            }
            "arithmetic" -> when {
                low.trim().trimEnd('.') == "391" -> 100
                "391" in low -> 50
                else -> 0
            }
            "capital" -> when {
                low.trim().trimEnd('.') == "canberra" -> 100
                "canberra" in low -> 60
                else -> 0
            }
            "colors" -> {
                val lines = a.lines().map { it.trim().trimStart('-', '*', '•', ' ').replace(Regex("^\\d+[.)]\\s*"), "").lowercase(Locale.ROOT).trimEnd('.') }.filter { it.isNotBlank() }
                val right = listOf("red", "yellow", "blue").count { c -> lines.any { it == c } }
                val wrong = lines.count { it !in setOf("red", "yellow", "blue") }
                (right * 100 / 3 - wrong * 15).coerceIn(0, 100)
            }
            "hashmap" -> {
                val sentences = a.split(Regex("(?<=[.!?])\\s+")).count { it.isNotBlank() }
                val facts = listOf("key", "value", "hash").count { it in low } + (if (Regex("fast|constant|o\\(1\\)|efficient|quick").containsMatchIn(low)) 1 else 0)
                facts * 20 + (if (sentences in 2..4) 20 else 0)
            }
            "report-year" -> when {
                low.trim().trimEnd('.') == "1987" -> 100
                "1987" in low -> if (words.size <= 12) 80 else 50
                else -> 0
            }
            "report-designer" -> when {
                "margaret ellison" in low && words.size <= 6 -> 100
                "ellison" in low -> 60
                else -> 0
            }
            "report-reservoir" -> {
                val pct = "92" in low; val month = "april" in low
                (if (pct) 50 else 0) + (if (month) 50 else 0) - (if (words.size > 40) 20 else 0)
            }
            else -> 0
        }.coerceIn(0, 100)
    }
}
