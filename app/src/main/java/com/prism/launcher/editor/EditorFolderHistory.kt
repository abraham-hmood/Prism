package com.prism.launcher.editor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The workspaces the user has opened, and the files that were open in each.
 *
 * The editor works in real paths rather than document URIs, so this stores absolute paths. A
 * folder that has since been deleted is deliberately kept: the Open Folder dialog can then say it
 * is missing instead of silently forgetting that the user ever worked there.
 */
internal object EditorFolderHistory {

    private const val PREFS = "prism_editor_folders"
    private const val KEY = "history"

    /** Files remembered per workspace. Enough for everyday use without growing without bound. */
    private const val MAX_FILES = 40

    data class Entry(val folder: File, val openFiles: List<File>)

    fun entries(context: Context): List<Entry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        val record = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val folders = record.optJSONArray("folders") ?: return emptyList()
        return (0 until folders.length()).mapNotNull { index ->
            val entry = folders.optJSONObject(index) ?: return@mapNotNull null
            val path = entry.optString("path").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val files = entry.optJSONArray("files")
            val openFiles = if (files == null) {
                emptyList()
            } else {
                (0 until files.length()).mapNotNull { fileIndex ->
                    files.optString(fileIndex)
                        .takeIf { it.isNotBlank() }
                        ?.let(::File)
                }
            }
            Entry(File(path), openFiles)
        }
    }

    fun openFiles(context: Context, folder: File): List<File> =
        entries(context).firstOrNull { sameFolder(it.folder, folder) }?.openFiles.orEmpty()

    fun rememberFolder(context: Context, folder: File) {
        val history = entries(context).toMutableList()
        val existing = history.firstOrNull { sameFolder(it.folder, folder) }
        history.removeAll { sameFolder(it.folder, folder) }
        history.add(0, Entry(folder, existing?.openFiles.orEmpty()))
        save(context, history)
    }

    fun rememberOpenFile(context: Context, folder: File?, file: File) {
        if (folder == null || !isInside(folder, file)) return
        val history = entries(context).toMutableList()
        val index = history.indexOfFirst { sameFolder(it.folder, folder) }
        val existing = if (index >= 0) history.removeAt(index) else Entry(folder, emptyList())
        val files = (listOf(file) + existing.openFiles.filterNot { sameFile(it, file) })
            .take(MAX_FILES)
        history.add(0, Entry(folder, files))
        save(context, history)
    }

    /** Removes a file that is no longer open in [folder] from its workspace snapshot. */
    fun forgetOpenFile(context: Context, folder: File?, file: File) {
        if (folder == null) return
        val history = entries(context).toMutableList()
        val index = history.indexOfFirst { sameFolder(it.folder, folder) }
        if (index < 0) return
        val entry = history[index]
        val files = entry.openFiles.filterNot { sameFile(it, file) }
        if (files.size == entry.openFiles.size) return
        history[index] = Entry(entry.folder, files)
        save(context, history)
    }

    /** True when [file] is the folder itself or lives under it. */
    fun isInside(folder: File, file: File): Boolean {
        val root = canonical(folder)
        val target = canonical(file)
        return target.path == root.path ||
            target.path.startsWith(root.path.trimEnd(File.separatorChar) + File.separator)
    }

    private fun save(context: Context, history: List<Entry>) {
        val folders = JSONArray()
        history.forEach { entry ->
            val files = JSONArray()
            entry.openFiles.forEach { files.put(it.absolutePath) }
            folders.put(
                JSONObject()
                    .put("path", entry.folder.absolutePath)
                    .put("files", files)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, JSONObject().put("folders", folders).toString())
            .apply()
    }

    private fun canonical(file: File): File =
        runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }

    private fun sameFolder(first: File, second: File): Boolean =
        canonical(first).path == canonical(second).path

    private fun sameFile(first: File, second: File): Boolean =
        canonical(first).path == canonical(second).path
}
