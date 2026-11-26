package com.prism.launcher.editor

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

/**
 * Picks a real file, or a save-as destination.
 *
 * Folder opening goes through Android's own tree picker (see [EditorPageView]) and
 * [resolveTreePath] turns its tree URI into the real path the rest of the editor needs. This
 * browser remains for choosing a file and for save-as, where a real path is required by the shell,
 * the completion index and the file tree.
 */
object FileChooser {

    /**
     * Shows a browser rooted at [startAt].
     *
     * @param directories true to choose a folder (the current one is picked with "Use this folder"),
     *   false to choose a file.
     */
    fun pick(
        context: Context,
        startAt: File,
        directories: Boolean,
        onChosen: (File) -> Unit,
    ) {
        show(context, if (startAt.isDirectory) startAt else startAt.parentFile ?: roots(context).first(), directories, onChosen)
    }

    /**
     * Turns a Storage Access Framework tree URI into a real path.
     *
     * `primary:` is the device's shared storage and a UUID volume is a physical SD card. A cloud
     * document provider has no filesystem path at all, and guessing one produces a File that
     * silently refers to nothing -- returning null lets the caller say so instead.
     */
    fun resolveTreePath(uri: Uri): File? {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            ?: return null
        val parts = docId.split(":", limit = 2)
        if (parts.size < 2) return null
        val root = when {
            parts[0].equals("primary", true) -> android.os.Environment.getExternalStorageDirectory()
            else -> File("/storage", parts[0])
        }
        if (!root.isDirectory) return null
        val relative = parts[1]
        val file = if (relative.isEmpty()) root else File(root, relative)
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (canonicalFile != canonicalRoot &&
            !canonicalFile.path.startsWith(
                canonicalRoot.path.trimEnd(File.separatorChar) + File.separator
            )
        ) {
            return null
        }
        return canonicalFile.takeIf { it.isDirectory }
    }

    private fun show(context: Context, folder: File, directories: Boolean, onChosen: (File) -> Unit) {
        val entries = ArrayList<Pair<String, File?>>()

        folder.parentFile?.let { entries.add(".." to it) }

        // Shortcuts, because typing a path is not possible here and /sdcard is buried from
        // wherever the user happens to be.
        if (folder.parentFile == null || folder == roots(context).first()) {
            roots(context).drop(1).forEach { entries.add("[ ${it.name} ]" to it) }
        }

        val children = folder.listFiles().orEmpty()
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            .filter { directories.not() || it.isDirectory }

        children.forEach { entries.add((if (it.isDirectory) "${it.name}/" else it.name) to it) }

        val labels = entries.map { it.first }.toTypedArray()

        val builder = com.prism.launcher.theme.PrismDialogs.Builder(context)
            .setTitle(if (directories) "Open folder" else "Open file")
            .setItems(labels) { _, which ->
                val target = entries[which].second ?: return@setItems
                if (target.isDirectory) {
                    show(context, target, directories, onChosen)
                } else {
                    onChosen(target)
                }
            }
            .setNegativeButton("Cancel", null)

        if (directories) {
            builder.setPositiveButton("Use this folder") { _, _ -> onChosen(folder) }
        }

        // The path is the subtitle: in a nested tree the title alone does not say where you are.
        builder.setMessage(folder.absolutePath)
        builder.show()
    }

    /** Sensible starting points, most useful first. */
    private fun roots(context: Context): List<File> = listOfNotNull(
        android.os.Environment.getExternalStorageDirectory().takeIf { it.isDirectory },
        File(android.os.Environment.getExternalStorageDirectory(), "Download").takeIf { it.isDirectory },
        File(android.os.Environment.getExternalStorageDirectory(), "Documents").takeIf { it.isDirectory },
        context.filesDir,
    ).ifEmpty { listOf(context.filesDir) }
}
