package com.prism.launcher.sam

/**
 * What a built-in skill answers, and how sure it is.
 *
 * [needsModel] is the honest "I understood the request but cannot answer it here" case: the skill
 * recognised a question it has no data for (a general question, an opinion, a summary of a long
 * document) and hands it on. With no text model configured, the caller turns that into a plain
 * explanation instead of pretending to know.
 */
data class SamReply(
    val text: String,
    val skillId: String = "",
    val category: String = "",
    val confidence: Float = 0f,
    val needsModel: Boolean = false,
    /** True when the skill performed an action rather than only answering. */
    val acted: Boolean = false,
) {
    val isAnswer: Boolean get() = text.isNotBlank() && !needsModel
}
