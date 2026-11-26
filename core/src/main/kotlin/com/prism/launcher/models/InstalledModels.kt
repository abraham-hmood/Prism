package com.prism.launcher.models

import com.prism.launcher.PrismSettings
import com.prism.launcher.image.ImageModels
import com.prism.launcher.music.MusicModels
import com.prism.launcher.podcasts.portrait.FaceModels
import com.prism.launcher.speech.KokoroInstall
import com.prism.launcher.video.VideoModels
import com.prism.launcher.video.VideoQuantManifest
import java.io.File

/**
 * Every model Prism has downloaded for one of its own features.
 *
 * ## The gap this closes
 *
 * The Models page listed [PrismSettings.getImportedModels] -- files the user brought in through the
 * importer -- and the settings pages listed their own downloads. Nothing put the two together, so a
 * video model, a MusicCraft engine, a portrait rig or a speech engine could be installed, set active
 * on the page that owned it, and still be missing from the one screen that claims to say what models
 * this device has. The quant section had the same blind spot for the same reason: it read only the
 * import registry, so a model that was very much present (and active) was invisible to it.
 *
 * ## Why the path is a file, not a directory
 *
 * A quantiser needs something it can open and rewrite. Many of these are multi-file downloads -- a
 * video model is a transformer, a VAE and a text encoder; a music engine is several graphs -- so
 * [Entry.path] points at the single most useful file inside the download and [Entry.quantisablePath]
 * carries the same answer explicitly for callers that only want to offer quantisation.
 */
object InstalledModels {

    /** What a model is for, which is also how the Models page groups them. */
    enum class Kind(val label: String) {
        TEXT("Text / Chat"),
        IMAGE("Image Generation"),
        VIDEO("Video Generation"),
        MUSIC("Audio Generation"),
        SPEECH("Speech"),
        FACE("Face"),
        INTERPOLATION("Frame Interpolation"),
    }

    /** One file inside a model that a quantiser can rewrite, and the part of the model it is. */
    data class QuantFile(val label: String, val path: String)

    /**
     * A model as the quant section sees it: a name and ONE TAB PER QUANTISABLE FILE.
     *
     * A diffusion model is not one graph. It is a transformer, a text encoder and a VAE, each with
     * its own precision and its own effect on quality, so a single level for "the model" is really a
     * level for whichever file happened to be pointed at.
     */
    data class QuantGroup(val displayName: String, val type: String, val files: List<QuantFile>)

    data class Entry(
        val path: String,
        val displayName: String,
        val subtitle: String,
        val kind: Kind,
        val active: Boolean,
        /** The file a quantiser can read, or null when this model is not a single rewriteable graph. */
        val quantisablePath: String?,
        /** Every file worth quantising, in the order the parts are named. */
        val quantisableFiles: List<QuantFile> = emptyList(),
        /** True for the manifest-selected quantised row, false for the original components. */
        val quantized: Boolean = false,
    ) {
        /**
         * Switches Prism to this model, or null when it has no activation of its own.
         *
         * A body property rather than a constructor parameter so that it does not take part in
         * equality: two entries describing the same model are the same row whether or not their
         * closures happen to be identical instances.
         */
        var activate: (() -> Boolean)? = null
    }

    /**
     * The downloads that are not imports, newest feature first.
     *
     * Imported models are NOT included: the Models page already lists them from the registry, and
     * duplicating them here would show every imported checkpoint twice.
     */
    fun catalog(): List<Entry> {
        val out = ArrayList<Entry>()

        // The image catalogue's own downloads. These were invisible here because the Models
        // page only read the import registry for its Image Generation section: a checkpoint
        // downloaded from Settings was active, drawing pictures, and absent from the one screen
        // that claims to say what this device has. One row per installed checkpoint, pointing at
        // the file stable-diffusion.cpp loads.
        ImageModels.ALL.filter { ImageModels.isInstalled(it) }.forEach { model ->
            val file = ImageModels.installedFile(model)
            out += Entry(
                path = file.absolutePath,
                displayName = model.name,
                subtitle = "Image \u00b7 ${sizeOf(file)}",
                kind = Kind.IMAGE,
                active = ImageModels.isActive(model),
                quantisablePath = file.absolutePath,
                quantisableFiles = listOf(QuantFile("Diffusion model", file.absolutePath)),
            ).apply { activate = { ImageModels.activate(model) } }
        }

        // VideoCraft's catalogue. A model is a folder of components. The ORIGINAL row points at
        // the files the download installed; a second row exists once a quantisation manifest
        // selects replacements, so the two can be chosen independently.
        VideoModels.ALL.filter { VideoModels.isInstalled(it) }.forEach { model ->
            val dir = VideoModels.dir(model)
            val original = originalTransformerOf(dir)
            val manifest = VideoQuantManifest.read(dir)
            val quantizedFile = manifest?.byRole?.values
                ?.mapNotNull { entry -> File(dir, entry.file).takeIf { it.isFile } }
                ?.maxByOrNull { it.length() }

            out += Entry(
                path = original?.absolutePath ?: dir.absolutePath,
                displayName = model.name,
                subtitle = "Video · ${sizeOf(dir)}",
                kind = Kind.VIDEO,
                active = VideoModels.isVariantActive(model, quantized = false),
                quantisablePath = original?.absolutePath,
                quantisableFiles = videoFiles(model),
                quantized = false,
            ).apply { activate = { VideoModels.activate(model, quantized = false) } }

            // A QUANTISED COPY IS ITS OWN MODEL, not a property of the original row. The two use
            // different files, so selecting one must be a different choice from selecting the
            // other. The manifest is the evidence that a quantised copy exists; without it, or
            // with every file it names gone, the original is the only row.
            if (quantizedFile != null) {
                out += Entry(
                    path = quantizedFile.absolutePath,
                    displayName = VideoModels.displayName(model, quantized = true),
                    subtitle = "Video · quantised · ${sizeOf(dir)}",
                    kind = Kind.VIDEO,
                    active = VideoModels.isVariantActive(model, quantized = true),
                    quantisablePath = original?.absolutePath,
                    quantisableFiles = videoFiles(model),
                    quantized = true,
                ).apply { activate = { VideoModels.activate(model, quantized = true) } }
            }
        }

        MusicModels.ENGINES.filter { MusicModels.isInstalled(it) }.forEach { engine ->
            val dir = MusicModels.dir(engine)
            val graph = largest(dir, "onnx")
            out += Entry(
                path = graph?.absolutePath ?: dir.absolutePath,
                displayName = engine.name,
                subtitle = "Music · ${sizeOf(dir)}",
                kind = Kind.MUSIC,
                active = MusicModels.isActive(engine),
                quantisablePath = graph?.absolutePath,
                quantisableFiles = filesIn(dir),
            ).apply { activate = { MusicModels.activate(engine) } }
        }

        FaceModels.ALL.filter { FaceModels.isInstalled(it) }.forEach { model ->
            val dir = FaceModels.dir(model)
            val graph = largest(dir, "onnx")
            out += Entry(
                path = graph?.absolutePath ?: dir.absolutePath,
                displayName = model.name,
                subtitle = "Face · ${sizeOf(dir)}",
                kind = Kind.FACE,
                active = FaceModels.active() == model,
                quantisablePath = graph?.absolutePath,
                quantisableFiles = filesIn(dir),
            ).apply { activate = { FaceModels.activate(model) } }
        }

        // Kokoro's own export, one row per variant that is actually on disk. Deep-converted models
        // speak through Kokoro's runtime, so they belong under the same heading.
        KokoroInstall.VARIANTS.forEach { variant ->
            val file = File(KokoroInstall.homeDir(), "$variant.onnx")
            if (!file.isFile) return@forEach
            out += Entry(
                path = file.absolutePath,
                displayName = "Kokoro 82M · $variant",
                subtitle = "Speech · ${sizeOf(file)}",
                kind = Kind.SPEECH,
                active = variant == PrismSettings.getKokoroVariant(),
                quantisablePath = file.absolutePath,
                quantisableFiles = listOf(QuantFile(roleLabel(file.name), file.absolutePath)),
            )
        }

        return out
    }

    /**
     * Everything the quant section should offer: imports first, then the feature downloads.
     *
     * Returned as [PrismSettings.ImportedModel] because that is the shape the quant page already
     * takes, and because the result of a run is imported through the same registry. The type is the
     * one the copy should be filed under, so a quantised portrait rig does not land in the text list.
     */
    fun quantCandidates(): List<PrismSettings.ImportedModel> {
        val out = ArrayList<PrismSettings.ImportedModel>()
        val seen = HashSet<String>()

        PrismSettings.getImportedModels().forEach { model ->
            if (File(model.path).isFile && seen.add(model.path)) out += model
        }

        catalog().forEach { entry ->
            // The quantised row is a view of the same components, not a second candidate to
            // quantise. Listing it here would offer the user a duplicate group.
            if (entry.quantized) return@forEach
            val path = entry.quantisablePath ?: return@forEach
            if (!File(path).isFile) return@forEach
            if (!seen.add(path)) return@forEach
            out += PrismSettings.ImportedModel(
                path = path,
                displayName = entry.displayName,
                type = typeFor(entry.kind),
                importedAt = 0L,
            )
        }
        return out
    }

    /**
     * Everything the quant section offers, one entry per model with every file it can rewrite.
     *
     * Imported models lead, because they are the ones the user brought in; the feature downloads
     * follow with their parts already separated.
     */
    fun quantGroups(): List<QuantGroup> {
        val out = ArrayList<QuantGroup>()
        PrismSettings.getImportedModels().forEach { model ->
            if (!File(model.path).isFile) return@forEach
            out += QuantGroup(
                model.displayName,
                model.type,
                listOf(QuantFile(roleLabel(File(model.path).name), model.path)),
            )
        }
        catalog().forEach { entry ->
            if (entry.quantized) return@forEach
            val files = entry.quantisableFiles
                .ifEmpty { listOfNotNull(entry.quantisablePath?.let { QuantFile(roleLabel(File(it).name), it) }) }
                .filter { File(it.path).isFile }
            if (files.isNotEmpty()) out += QuantGroup(entry.displayName, typeFor(entry.kind), files)
        }
        return out
    }

    /** What a downloaded file is, for the cases where the import registry has never heard of it. */
    fun typeForPath(path: String): String? =
        catalog().firstOrNull { entry ->
            entry.quantisablePath == path || entry.path == path ||
                entry.quantisableFiles.any { it.path == path }
        }?.let { typeFor(it.kind) }

    private fun typeFor(kind: Kind): String = when (kind) {
        Kind.TEXT -> PrismSettings.MODEL_TYPE_TEXT
        Kind.IMAGE, Kind.FACE -> PrismSettings.MODEL_TYPE_IMAGE
        Kind.VIDEO -> PrismSettings.MODEL_TYPE_VIDEO
        Kind.MUSIC -> PrismSettings.MODEL_TYPE_AUDIO_GEN
        Kind.SPEECH -> PrismSettings.MODEL_TYPE_AUDIO
        Kind.INTERPOLATION -> PrismSettings.MODEL_TYPE_INTERPOLATION
    }

    /**
     * A video model's parts, named the way the page labels them.
     *
     * The order is the pipeline's: the transformer draws, the high-noise expert draws the first
     * steps when there is one, the text encoder conditions and the VAE decodes.
     */
    private fun videoFiles(model: VideoModels.Model): List<QuantFile> {
        val dir = VideoModels.dir(model)
        val roles = listOf(
            "diffusion" to "DiT model",
            "high_noise" to "High-noise expert",
            "t5xxl" to "Text encoder",
            "vae" to "VAE decoder",
            "clip_vision" to "CLIP vision",
            "motion" to "Motion module",
            "model" to "Diffusion model",
        )
        return roles.mapNotNull { (role, label) ->
            val name = model.roles[role] ?: return@mapNotNull null
            val file = File(dir, name)
            if (file.isFile) QuantFile(label, file.absolutePath) else null
        }
    }

    /** Every weight-bearing file in a folder, largest first, labelled by the part it looks like. */
    private fun filesIn(dir: File): List<QuantFile> = runCatching {
        dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in setOf("onnx", "gguf", "safetensors") }
            .sortedByDescending { it.length() }
            .map { QuantFile(roleLabel(it.name), it.absolutePath) }
            .toList()
    }.getOrDefault(emptyList())

    /** A readable name for a file whose role is only visible in its file name. */
    private fun roleLabel(fileName: String): String {
        val name = fileName.lowercase()
        return when {
            "text_encoder" in name || name.startsWith("t5") || name.startsWith("encoder") -> "Text encoder"
            "vae" in name || name.startsWith("dec_dynamic") || name == "dec.onnx" -> "VAE decoder"
            name.startsWith("dit") || "diffusion" in name -> "DiT model"
            name.startsWith("decoder") -> "Decoder"
            name.startsWith("clip") -> "CLIP vision"
            name.startsWith("motion") -> "Motion module"
            name.startsWith("high_noise") -> "High-noise expert"
            else -> fileName
        }
    }

    /**
     * The transformer the ORIGINAL download installed.
     *
     * This deliberately does not consult the manifest: the quantised row is built separately and
     * points at the file the manifest selected. Keeping the original row on the original path is
     * what stops the two rows sharing one file and one of them disappearing in the page's path
     * de-duplication.
     */
    private fun originalTransformerOf(dir: File): File? {
        listOf(
            "diffusion.gguf", "diffusion.safetensors",
            "high_noise.gguf", "high_noise.safetensors",
            "model.safetensors",
        ).forEach { name ->
            val file = File(dir, name)
            if (file.isFile) return file
        }
        return largest(dir, "gguf") ?: largest(dir, "safetensors")
    }

    private fun largest(dir: File, extension: String): File? = runCatching {
        dir.walkTopDown()
            .filter { it.isFile && it.extension.equals(extension, ignoreCase = true) }
            .maxByOrNull { it.length() }
    }.getOrNull()

    private fun sizeOf(file: File): String {
        val bytes = if (file.isFile) file.length() else runCatching {
            file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
        return when {
            bytes >= 1024L * 1024 * 1024 ->
                String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
            bytes >= 1024L * 1024 ->
                String.format(java.util.Locale.US, "%.0f MB", bytes / (1024.0 * 1024))
            else -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        }
    }
}
