package com.prism.launcher.bookcraft

/** One act per chapter, one scene per page. Extra pages go to the earliest acts. */
data class BookPlan(val pages: Int = 1, val chapters: Int = 1, val title: String = "") {
    init { require(pages > 0 && chapters in 1..pages) }
    val scenes get() = (pages - 1) / chapters + 1
    val sceneLabel get() = if (pages % chapters == 0) "$scenes" else "${scenes - 1}–$scenes"

    fun change(field: Int, delta: Int): BookPlan {
        val count = when (field) {
            0 -> pages
            1 -> chapters
            else -> scenes
        }.toLong() + delta
        if (count < 1 || count > Int.MAX_VALUE) return this
        val total = when (field) {
            0 -> count
            1 -> count * scenes
            else -> count * chapters
        }
        if (total >= Int.MAX_VALUE) return this
        return copy(pages = total.toInt(), chapters = if (field == 1) count.toInt() else minOf(chapters, total.toInt()))
    }

    fun act(page: Int): Int {
        require(page in 1..pages)
        val longActs = pages % chapters
        val split = longActs * scenes
        return if (page <= split) (page - 1) / scenes + 1
        else longActs + (page - split - 1) / (pages / chapters) + 1
    }

    companion object {
        val fields = listOf("Pages", "Chapters", "Scenes per act")
    }
    fun label(field: Int) = when (field) { 0 -> "$pages"; 1 -> "$chapters"; else -> sceneLabel }
}
