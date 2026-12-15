package com.prism.launcher.sam

/**
 * The slash commands Sam understands in her thread.
 *
 * A command is a thing the screen does, not a thing she says, so none of these reach the model and
 * none of them are written into the transcript: "/clear" that cost a turn and appeared as a message
 * would be the same joke twice. The list is here rather than inside the conversation screen so the
 * palette the user sees and the dispatcher that runs are the same table.
 */
object SamCommands {

    data class Command(val trigger: String, val summary: String)

    val all: List<Command> = listOf(
        Command("/help", "Browse everything Sam can do, with the words that trigger it"),
        Command("/call", "Start a voice call with Sam"),
        Command("/model", "Show Sam alone, or bring the conversation back"),
        Command("/settings", "Open Sam's settings"),
        Command("/clear", "Delete this conversation"),
    )

    /** Commands whose trigger starts with what has been typed so far. */
    fun matches(typed: String): List<Command> {
        val prefix = typed.trim()
        if (!prefix.startsWith("/")) return emptyList()
        return all.filter { it.trigger.startsWith(prefix, ignoreCase = true) }
    }

    /** The command for a typed trigger, with or without a trailing argument. */
    fun find(typed: String): Command? {
        val trigger = typed.trim().substringBefore(' ')
        return all.firstOrNull { it.trigger.equals(trigger, ignoreCase = true) }
    }
}
