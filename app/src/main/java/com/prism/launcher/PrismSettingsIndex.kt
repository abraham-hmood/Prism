package com.prism.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent

/**
 * Prism's own settings, as the launcher's search box sees them.
 *
 * ## What a row is
 *
 * Three kinds of answer, because people search for settings at three levels. A group ("Speech" is
 * inside "Intelligence & Messaging", "Network, VPN & Mesh" is a group itself) is the broadest, so a
 * tap opens it. A section opens the group and scrolls to that section. And an individual setting --
 * "Show drawer labels", "Native VPN Server" -- is what most searches actually name, so those are in
 * here too: the drawer's box is where someone types the name of a control, not a mental map of the
 * screen it lives on.
 *
 * ## Where each kind comes from
 *
 * Groups and sections come from [SettingsActivity.GROUPS], which is the same list the settings
 * screen partitions itself with. Deriving the index from it rather than restating it is the point:
 * a section added there is searchable here without a second edit, and the two can never drift.
 *
 * The individual rows come from [SettingsCatalog], which declares every setting once with its title
 * and description. That catalogue is what the desktop renders, so a row named here is a row that
 * exists on both products rather than a list of strings copied out of a settings screen and left to
 * rot. THE CATALOGUE IS NOT YET EVERY PHONE ROW, which is why the search block also offers
 * [openSearch]: a word that only appears inside a phone-only row still reaches the settings screen's
 * own search, which reads the rows themselves.
 *
 * ## Keywords
 *
 * Titles alone are not how people search. Nobody types "Access Points (Hotspot Gateway)" to find
 * the hotspot, and nobody types "Speech" to change the voice Sam talks in -- they type "hotspot"
 * and "wake word". [KEYWORDS] carries those words, kept deliberately small: a term belongs there
 * when it is a synonym for the section, not whenever it merely relates to it, or every search
 * would match everything. A row inherits its section's words, so "hotspot" finds the controls inside
 * the hotspot section as well as the section heading.
 */
object PrismSettingsIndex {

    data class Entry(
        val title: String,
        val detail: String,
        val group: String,
        /** The section inside [group], or null for the group itself. */
        val header: String?,
        val keywords: String = "",
        /**
         * The words to run in the settings screen's own search, set on an entry that names a single
         * setting.
         *
         * A row is found by name, so it is opened by name: handing its title to the settings
         * search lands on the row itself, whatever group the catalogue and the screen disagree
         * about. Groups and sections leave this null and open at their own place instead.
         */
        val query: String? = null,
    )

    /** Every group, then every section in it. */
    fun all(): List<Entry> = SettingsActivity.GROUPS.flatMap { group ->
        buildList {
            add(Entry(group.title, group.summary, group.title, null, keywordsFor(group.title)))
            group.headers.forEach { header ->
                add(Entry(header, group.title, group.title, header, keywordsFor(header)))
            }
        }
    }

    /**
     * Every individual setting, from the catalogue.
     *
     * Built once and kept: it walks a few hundred rows, some of which read settings to work out
     * their own labels, and a search box must not do that per keystroke. Nothing in an entry is
     * live -- a title and a description do not change with a switch -- so a cached list cannot go
     * stale the way a cached value would.
     */
    private val rows: List<Entry> by lazy {
        runCatching {
            SettingsCatalog.all().map { (section, item) ->
                Entry(
                    title = item.title,
                    detail = item.subtitle,
                    group = groupOf(section),
                    header = section.takeIf { title -> hasHeader(title) },
                    keywords = keywordsFor(section) + " " + section,
                    query = item.title,
                )
            }
                // Two rows may share a title in different sections; one row repeated inside one
                // group is only noise.
                .distinctBy { it.group + "|" + it.title }
        }.getOrDefault(emptyList())
    }

    /**
     * Every entry a query matches, the broad answers first.
     *
     * Every token has to match, the same rule the settings screen's own search uses, so a second
     * word narrows rather than widens. Groups and sections are sorted above the individual rows
     * because when a section matches, the section is what a tap should open; the rows underneath it
     * are the finer answers to the same question.
     */
    fun search(query: String, limit: Int = 8): List<Entry> {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        fun matches(entry: Entry): Boolean {
            val haystack = (entry.title + " " + entry.detail + " " + entry.group + " " +
                entry.keywords).lowercase()
            return tokens.all { haystack.contains(it) }
        }
        val sections = all()
            .filter { matches(it) }
            // A group is the broader answer, so it goes above the sections inside it; ties inside
            // one level keep the settings screen's own order, which is deliberate in that file.
            .sortedBy { if (it.header == null) 0 else 1 }
        return (sections + rows.filter { matches(it) }).take(limit)
    }

    /**
     * Runs [query] in the settings screen's own search.
     *
     * The index above covers groups, sections and the rows the catalogue knows; the settings
     * screen's search covers every row, because it is built from the rows themselves. Handing the
     * typed words over is what makes "all of Settings" reachable from the launcher's box without a
     * second copy of a list that would go stale the first time a setting was added.
     */
    fun openSearch(context: Context, query: String) {
        val intent = Intent(context, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_QUERY, query)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /** Opens Settings at [entry]: a single setting's search, or its group scrolled to its section. */
    fun open(context: Context, entry: Entry) {
        val words = entry.query
        if (words != null) {
            openSearch(context, words)
            return
        }
        val intent = Intent(context, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_GROUP, entry.group)
        entry.header?.let { intent.putExtra(SettingsActivity.EXTRA_HEADER, it) }
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /** Which group shows [section], using the settings screen's own partition. */
    private fun groupOf(section: String): String =
        SettingsActivity.GROUPS.firstOrNull { section in it.headers }?.title ?: "Other"

    /** Whether [section] is one of the settings screen's own headings. */
    private fun hasHeader(section: String): Boolean =
        SettingsActivity.GROUPS.any { section in it.headers }

    private fun keywordsFor(name: String): String = KEYWORDS[name].orEmpty()

    private val KEYWORDS = mapOf(
        // Groups.
        "Themes" to "theme dark light colour color skin appearance icons",
        "Launcher & Appearance" to "launcher home screen gestures layout grid dock fonts",
        "Browser & Content" to "browser web search engine ads blocked sites",
        "Network, VPN & Mesh" to "network vpn mesh tunnel hotspot wireguard dns privacy",
        "System Health" to "health repair diagnostics fix self check errors log",
        "Phone and Meshnet Calls" to "call calls phone microphone camera ringtone video",
        "Intelligence & Messaging" to "ai engine models sam nora aether messaging chat",
        "Virtualization" to "virtual machine guest os container",
        "Mouse" to "mouse cursor pointer glow rgb",
        "Storage" to "storage folder files disk space cache",
        "Minigames" to "games minigames gamecraft echo chamber",
        "Developer options" to "developer debug adb prism debug bridge",
        // Sections.
        "Launcher" to "default page gestures pager",
        "Launcher Aesthetic" to "icons labels dock wallpaper grid",
        "Typography" to "font fonts size text",
        "Browser" to "search engine web default",
        "Blocklist" to "blocked domains filter ads",
        "Privacy & VPN" to "tunnel vpn privacy",
        "Privacy & History" to "history clear private",
        "Mesh Bootstrap Server" to "mesh bootstrap peer discovery node",
        "Access Points (Hotspot Gateway)" to "hotspot access point gateway wifi",
        "Native VPN Server (WireGuard)" to "wireguard vpn server port keys",
        "Decentralized Name System" to "dns p2p domains hosting names",
        "System Health" to "health repair checks diagnostics log",
        "Phone and Meshnet Calls" to "microphone camera ringtone calling",
        "Sam" to "sam voice wake word hey sam personality appearance privacy",
        "Intelligence & Messaging" to "ai engine model provider api key",
        "Speech" to "speech tts engine voices kokoro qwen talking text to speech",
        "Face Models" to "face models portraits avatars",
        "Music Models" to "music models songs",
        "Image Models" to "image models checkpoints pictures",
        "Video Models" to "video models clips",
        "Available LLM Models" to "llm models local download language model",
        "Visual Intelligence (Diffusion)" to "vision image understanding diffusion",
        "Nora (Brain-Based Generation)" to "nora brain generation training",
        "Aether (Second Brain-Based AI)" to "aether second brain memory",
        "Response Behavior" to "response behaviour tone style length",
    )
}
