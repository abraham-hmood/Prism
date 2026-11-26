package com.prism.launcher.video

import com.prism.core.PrismPlatform
import java.io.File

/**
 * Which quantised copy of each component a video model is using.
 *
 * A video model is several files -- a transformer, a text encoder, a VAE -- and each can be
 * quantised at its own level. Those outputs used to be registered as ordinary models, so one Wan
 * download appeared as four rows and the text encoder's copy could even be activated as though it
 * were a whole generator. This manifest is the single record that says "the DiT is this file, the
 * VAE is that one", and [VideoModels.components] is what hands it to sd.cpp.
 *
 * Plain tab-separated text, not JSON: the values are file names this object wrote itself, and a
 * manifest that fails to parse must degrade to the original files rather than break loading.
 */
object VideoQuantManifest {

    const val FILE = "quant.manifest"
    private const val TAG = "Prism/video-quant"

    data class Entry(val file: String, val level: String)

    data class Manifest(val byRole: Map<String, Entry>) {
        val levels: Set<String> get() = byRole.values.map { it.level }.toSet()

        /** True when the model's parts were quantised to more than one level. */
        val isMql: Boolean get() = levels.size > 1
    }

    fun file(dir: File): File = File(dir, FILE)

    /**
     * The manifest in [dir], or null when there is none (or nothing in it is still on disk).
     *
     * An entry whose file has been deleted is dropped rather than returned, which is what makes the
     * loader fall back to the original component instead of being handed a path that no longer
     * exists.
     */
    fun read(dir: File): Manifest? {
        val manifest = file(dir)
        if (!manifest.isFile) return null
        return runCatching {
            val entries = manifest.readLines()
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull { line ->
                    val parts = line.split('\t')
                    if (parts.size < 3) return@mapNotNull null
                    val name = parts[1].trim()
                    if (name.isEmpty() || !File(dir, name).isFile) return@mapNotNull null
                    parts[0].trim() to Entry(name, parts[2].trim())
                }
                .toMap()
            if (entries.isEmpty()) null else Manifest(entries)
        }.getOrNull()
    }

    /**
     * Adds or replaces [updates] and keeps every other role already recorded.
     *
     * Merging rather than overwriting matters when the user quantises one tab of a model: the other
     * components' choices must survive that run.
     */
    fun merge(dir: File, updates: Map<String, Entry>) {
        if (updates.isEmpty()) return
        dir.mkdirs()
        val merged = LinkedHashMap<String, Entry>()
        read(dir)?.byRole?.let { merged.putAll(it) }
        merged.putAll(updates)
        val text = buildString {
            appendLine("# Prism video quantisation: role<TAB>file<TAB>level")
            merged.forEach { (role, entry) -> appendLine("$role\t${entry.file}\t${entry.level}") }
        }
        val target = file(dir)
        val temp = File(dir, "$FILE.tmp")
        runCatching {
            temp.writeText(text)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }.onFailure {
            PrismPlatform.log.warn(TAG, "Could not write ${target.absolutePath}: ${it.message}")
        }
    }

    fun clear(dir: File) {
        file(dir).delete()
    }

    /**
     * The precision named on the quantised row: " (MQL)" when the parts disagree, otherwise the
     * single level (for example " (Q2_K)"). Nothing when no component has been quantised.
     *
     * A uniform copy still needs a suffix. Without one it would be called exactly the same as the
     * original download, which is the reason the Models page used to look as though the original
     * and the quantised copy were one model.
     */
    fun suffix(dir: File): String {
        val manifest = read(dir) ?: return ""
        if (manifest.isMql) return " (MQL)"
        return manifest.levels.firstOrNull()?.let { " ($it)" }.orEmpty()
    }
}
