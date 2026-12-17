package com.prism.launcher.bookcraft

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.messaging.PrismText

internal data class StoryBible(val cast: String, val looks: String, val plot: String, val scenes: List<String>) {
    fun save(plan: BookPlan) = JSONObject().apply {
        put("charactersAndBackstories", cast)
        put("appearance", looks)
        put("story", plot)
        put("acts", JSONArray().apply {
            var page = 1
            for (act in 1..plan.chapters) {
                val entries = JSONArray()
                while (page <= plan.pages && plan.act(page) == act) entries.put(scenes[page++ - 1])
                put(JSONObject().put("chapter", act).put("scenes", entries))
            }
        })
    }.toString()

    companion object {
        private fun answer(instruction: String, input: String, tokens: Int): String {
            val result = PrismText.complete("You are a fiction editor.", "$input\n\n$instruction", tokens, 0.45f)?.trim().orEmpty()
            check(result.isNotBlank()) { "Text model returned an empty answer." }
            check(listOf("Network Error:", "Error:", "Ollama Error", "Cloud Error").none { result.startsWith(it) }) {
                result.take(180)
            }
            return result
        }

        fun create(plan: BookPlan, premise: String, progress: (Int) -> Unit): StoryBible {
            val raw = answer(
                """Plan a ${plan.pages}-page story with ${plan.chapters} acts. Keep the requested characters, location and action.
                |Write exactly three labeled lines, no markdown. Use this format:
                |CAST: character names and one brief backstory each
                |LOOKS: each character's clothing and appearance in 20 words total
                |PLOT: complete story including its resolution in 40 words""".trimMargin(), premise, 350
            )
            val lines = raw.replace("*", "").lines()
            fun field(key: String, task: String): String =
                lines.firstOrNull { it.trimStart().startsWith("$key:",ignoreCase=true) }
                    ?.substringAfter(':')?.trim()?.takeIf { it.isNotBlank() }
                    ?: answer("Return only $task for this story. No heading.", "$premise\n$raw", 140)
            val cast = field("CAST","names and short backstories")
            val looks = field("LOOKS","a 20-word visual description of the characters and clothing")
            val plot = field("PLOT","a 40-word plot summary including the ending")
            val bible = "Plot: $plot"
            val scenes = mutableListOf<String>()
            while (scenes.size < plan.pages) {
                progress(scenes.size)
                val start = scenes.size + 1
                val end = minOf(plan.pages, start + 5)
                val assignments = (start..end).joinToString { "page $it: act ${plan.act(it)}" }
                val context = "$premise\n$bible\nPrevious scenes: ${scenes.takeLast(2)}"
                val raw = answer(
                    "Plan pages $start through $end of ${plan.pages}. $assignments. " +
                        "Return a JSON array of exactly ${end-start+1} strings in order. " +
                        "One distinct, visible action per page, under 24 words. No biographies. Show the plot in order. " +
                        "Only the final page resolves the story. No markdown.", context, 540
                )
                val array = runCatching { JSONArray(raw.substring(raw.indexOf('['),raw.lastIndexOf(']')+1)) }.getOrNull()
                for (page in start..end) {
                    val line = if (array?.length() == end-start+1) array.opt(page-start) as? String else null
                    scenes += line?.takeIf { it.isNotBlank() } ?: answer(
                        "Describe just one visible action for page $page of ${plan.pages}, act ${plan.act(page)}. " +
                            "Use a single sentence under 24 words. Respect the plot and page order.",
                        "$context\nLast scene: ${scenes.lastOrNull().orEmpty()}", 96
                    )
                }
            }
            return StoryBible(cast, looks, plot, scenes)
        }

        fun prose(page: Int, plan: BookPlan, prompt: String, previous: String): String {
            val raw = answer(
                "Write page $page of ${plan.pages}, chapter ${plan.act(page)}. Only two short paragraphs " +
                    "separated by a blank line, under 130 words total. No headings or commentary. " +
                    if (page == plan.pages) "Resolve the story." else "Continue without repeating the preceding page.",
                "$prompt\nPrevious page: ${previous.takeLast(1600)}", 380
            )
            val paragraphs = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (paragraphs.size >= 2) return paragraphs.first() + "\n\n" + paragraphs.drop(1).joinToString(" ")
            val split = Regex("[.!?。！？]\\s*").findAll(raw).map { it.range.last+1 }
                .filter { it in 1 until raw.length }.minByOrNull { kotlin.math.abs(it-raw.length/2) }
            if (split != null) return raw.take(split).trimEnd() + "\n\n" + raw.drop(split).trimStart()
            return raw + "\n\n" + answer("Write a second short paragraph continuing this scene. No heading.",raw,160)
                .replace(Regex("\\s+"), " ")
        }
    }
}
