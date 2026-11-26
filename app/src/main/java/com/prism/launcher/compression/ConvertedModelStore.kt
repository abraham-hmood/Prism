package com.prism.launcher.compression

import com.prism.launcher.compression.CompressionTargets.Modality
import com.prism.launcher.conversion.ConversionEngine
import com.prism.launcher.conversion.ConversionRequest
import com.prism.launcher.conversion.ConversionOutcome
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Runs a conversion and registers the result.
 *
 * The earlier version of this file copied the weights and wrote a JSON plan beside them. That was
 * not a conversion: the copy loaded exactly like its source, and the options changed nothing. This
 * one calls [ConversionEngine], which rewrites the tensor table and the tensor bytes. A failure is
 * reported as a failure; no plan is written in its place.
 *
 * A single-file checkpoint is converted to a new sibling file, leaving the source untouched. A
 * directory bundle is copied first and its safetensors are converted inside the copy, because a
 * diffusion folder's config and auxiliary files have to stay beside the converted weights.
 */
object ConvertedModelStore {

    data class Result(
        val modelPath: String,
        val displayName: String,
        val registered: Boolean,
        val summary: String,
        val details: List<String>,
    )

    private const val MIN_HEADROOM_BYTES = 64L * 1024 * 1024

    private val WEIGHT_EXTENSIONS = setOf(
        "safetensors", "gguf", "onnx", "bin", "pt", "pth", "ckpt", "mnn", "tflite",
    )

    /**
     * Converts [target] according to [request]. Blocking; call from a worker thread.
     *
     * [onProgress] is forwarded from the tensor rewriter. The engine streams one tensor at a time,
     * so a 2 GB checkpoint does not have to fit twice in memory.
     */
    fun convert(
        target: CompressionTargets.Target,
        request: ConversionRequest,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): Result {
        val source = File(target.path)
        if (!source.exists()) throw IOException("The model is no longer on disk.")
        if (!source.isFile && !source.isDirectory) throw IOException("This model is not a file or a folder.")
        if (source.isFile && source.extension.lowercase(Locale.ROOT) != "safetensors") {
            throw IOException(
                "The tensor rewriter reads safetensors checkpoints. ${source.name} is " +
                    "not one, so no converted file was written.",
            )
        }

        return if (source.isFile) {
            convertFile(source, target, request, onProgress)
        } else {
            convertDirectory(source, target, request, onProgress)
        }
    }

    private fun convertFile(
        source: File,
        target: CompressionTargets.Target,
        request: ConversionRequest,
        onProgress: (Int, Int, String) -> Unit,
    ): Result {
        val destination = uniqueSibling(source)
        ensureRoom(destination, source.length() + MIN_HEADROOM_BYTES)
        val outcome = ConversionEngine.convert(source, destination, request, onProgress)
        val registered = register(target, destination)
        return result(target, destination, outcome, registered)
    }

    private fun convertDirectory(
        source: File,
        target: CompressionTargets.Target,
        request: ConversionRequest,
        onProgress: (Int, Int, String) -> Unit,
    ): Result {
        val weights = source.walkTopDown()
            .filter { it.isFile && it.extension.equals("safetensors", ignoreCase = true) }
            .sortedByDescending { it.length() }
            .toList()
        if (weights.isEmpty()) {
            throw IOException(
                "This model folder holds no safetensors weights the tensor rewriter can read.",
            )
        }
        val required = sizeOf(source) * 2 + MIN_HEADROOM_BYTES
        val destination = uniqueSibling(source)
        ensureRoom(destination, required)
        val temporary = File(destination.parentFile, destination.name + ".part")
        temporary.deleteRecursively()
        try {
            source.copyRecursively(temporary, overwrite = false)
            if (!temporary.renameTo(destination)) {
                temporary.copyRecursively(destination, overwrite = false)
                temporary.deleteRecursively()
            }
            var doneFiles = 0
            for (weight in destination.walkTopDown()
                .filter { it.isFile && it.extension.equals("safetensors", ignoreCase = true) }
                .sortedByDescending { it.length() }
                .toList()
            ) {
                val converted = File(weight.parentFile, weight.name + ".converted.safetensors")
                val outcome = ConversionEngine.convert(weight, converted, request) { done, total, label ->
                    onProgress(done, total, "${weight.name}: $label")
                }
                if (!converted.isFile) throw IOException("The conversion produced no file for ${weight.name}.")
                if (!weight.delete()) throw IOException("Could not replace ${weight.name} with its conversion.")
                if (!converted.renameTo(weight)) {
                    converted.copyTo(weight, overwrite = true)
                    converted.delete()
                }
                doneFiles++
                onProgress(doneFiles, weights.size, "converted ${weight.name}")
            }
            val primary = primaryModelPath(destination)
                ?: throw IOException("The converted folder has no weight file.")
            val registered = register(target, primary)
            return Result(
                modelPath = primary.absolutePath,
                displayName = "${target.displayName} (converted)",
                registered = registered,
                summary = "Converted ${doneFiles} weight file(s)",
                details = listOf(
                    "Converted in a new folder: ${destination.absolutePath}",
                    "The original folder was not modified.",
                ),
            )
        } catch (t: Throwable) {
            runCatching { temporary.deleteRecursively() }
            runCatching { destination.deleteRecursively() }
            throw if (t is IOException) t else IOException(t.message ?: "The folder conversion failed.", t)
        }
    }

    /**
     * A rewritten checkpoint is an export artifact, not a runnable model.
     *
     * Every conversion this engine offers changes the graph: attention compression removes q/kv
     * heads, structured/low-rank compression removes or renames projections, and the forced MoE
     * conversions replace FFN tensors with `.moe.*` experts and a router. None of Prism's runtimes
     * (stable-diffusion.cpp for image/video, llama.cpp for GGUF, ONNX Runtime for face/music) can
     * consume those shapes. Registering the file anyway made it appear in Models as a model that
     * could be activated and then failed on first load, which is exactly the misleading state this
     * check removes. The file is still written beside the source so it can be exported or consumed
     * by a runtime that understands the conversion.
     */
    private fun register(target: CompressionTargets.Target, path: File): Boolean {
        if (!path.isFile) return false
        return false
    }

    private fun result(
        target: CompressionTargets.Target,
        path: File,
        outcome: ConversionOutcome,
        registered: Boolean,
    ): Result {
        return Result(
            modelPath = path.absolutePath,
            displayName = "${target.displayName} (converted)",
            registered = registered,
            summary = outcome.summary,
            details = outcome.details + "Original left untouched.",
        )
    }

    private fun uniqueSibling(source: File): File {
        val parent = source.parentFile ?: throw IOException("The model has no parent folder.")
        val base = if (source.isDirectory) source.name else source.nameWithoutExtension
        val extension = if (source.isDirectory) "" else "." + source.extension
        var index = 1
        while (index <= 999) {
            val suffix = if (index == 1) " (converted)" else " (converted $index)"
            val candidate = File(parent, base + suffix + extension)
            if (!candidate.exists() && !File(parent, candidate.name + ".part").exists()) return candidate
            index++
        }
        throw IOException("Too many converted copies beside this model.")
    }

    /** The file a model row should point at: the copy itself, or its largest weight file. */
    private fun primaryModelPath(destination: File): File? {
        if (destination.isFile) return destination
        return destination.walkTopDown()
            .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in WEIGHT_EXTENSIONS }
            .maxByOrNull { it.length() }
    }

    private fun ensureRoom(destination: File, required: Long) {
        val parent = destination.parentFile ?: return
        val free = runCatching { android.os.StatFs(parent.absolutePath).availableBytes }.getOrNull()
        if (free != null && free < required) {
            throw IOException(
                "Not enough free space for the conversion: ${sizeLabel(required)} is needed and " +
                    "${sizeLabel(free)} is available.",
            )
        }
    }

    private fun sizeOf(file: File): Long =
        if (file.isFile) file.length()
        else runCatching { file.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)

    private fun sizeLabel(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 ->
            String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 ->
            String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}
