package com.prism.launcher.messaging

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * Shared model-download engine, used by both Settings' curated-model buttons and the Model
 * Store: a DownloadManager request into this app's own external-files-dir (needs no runtime
 * permission on any Android version, and — unlike the public Downloads dir — is read back
 * reliably via plain File I/O instead of ContentResolver, avoiding the silent 0-byte-import
 * failure mode scoped storage can otherwise cause), then a verified byte-for-byte copy into
 * filesDir/models, registered as an ImportedModel and activated.
 *
 * The completion [BroadcastReceiver] is registered once, application-scoped, from
 * PrismApp.onCreate — not tied to whichever screen started the download — so a download started
 * from Settings or the Model Store still completes correctly even if the user has since
 * navigated away or closed that screen.
 */
object ModelDownloadManager {

    private val scope = CoroutineScope(
        Dispatchers.IO + com.prism.launcher.PrismLogger.coroutineHandler("ModelDownload")
    )

    /**
     * Downloads in flight, keyed by DownloadManager id.
     *
     * ONE GLOBAL ID WAS NOT ENOUGH. The completion receiver compared every finished download
     * against a single stored id, so starting a second model before the first finished made the
     * first completion look like a stranger's download and it was never imported. A map, keyed by
     * the id the system gives back, lets several finish in any order.
     */
    private data class Pending(val name: String, val modelType: String)

    private val pending = java.util.concurrent.ConcurrentHashMap<Long, Pending>()

    fun download(
        context: Context,
        name: String,
        url: String,
        isImageModel: Boolean = false,
        modelType: String = if (isImageModel) PrismSettings.MODEL_TYPE_IMAGE else PrismSettings.MODEL_TYPE_TEXT,
    ) {
        val appContext = context.applicationContext
        // THE EXTENSION COMES FROM THE URL. It used to be `task` or, for everything else, `bin` --
        // so a .gguf arrived named "model.bin", which the loader's format detection then had to
        // guess at, and a .tflite was stored with a name that says nothing about it.
        val path = Uri.parse(url).path.orEmpty()
        val extension = path.substringAfterLast('.', "bin").lowercase()
            .takeIf { it in setOf("gguf", "task", "tflite", "onnx", "safetensors") } ?: "bin"
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("Downloading $name")
            .setDescription("Prism AI Model")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(appContext, Environment.DIRECTORY_DOWNLOADS, "$name.$extension.part")
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .addRequestHeader("User-Agent", "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/114.0.0.0 Mobile Safari/537.36")

        // THE FILTER IS REMEMBERED BY THE REGISTRY, ON DISK. The completion receiver can run in a
        // process that never saw this call, and `pending`/the single ai_download_type setting are
        // both lost by then -- which is how an image model downloaded from the Image tab ended up
        // registered as a text one. Writing the decision against the destination path means the
        // receiver's `install` reads the same answer minutes or hours later.
        val destination = File(
            appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "$name.$extension",
        )
        // A STALE PARTIAL FROM AN EARLIER ATTEMPT WOULD MAKE DOWNLOADMANAGER WRITE ON TOP OF IT.
        // The transfer lands on a `.part` name and is only renamed after its byte count is checked
        // by the completion receiver, so a failed download can never be imported as a model.
        runCatching { File(destination.parentFile, destination.name + ".part").delete() }
        com.prism.launcher.messaging.ModelRegistry.expect(destination, modelType)

        val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val downloadId = dm.enqueue(request)
        pending[downloadId] = Pending(name, modelType)
        // Still recorded, because a process that dies mid-download loses `pending` but the
        // DownloadManager keeps going and delivers the completion to a fresh process.
        PrismSettings.setAiDownloadId(downloadId)
        PrismSettings.setAiDownloadIsImage(isImageModel)
        PrismSettings.setAiDownloadType(modelType)

        Toast.makeText(appContext, "Download started: $name", Toast.LENGTH_SHORT).show()
    }

    /** Registered once from PrismApp.onCreate — do not register per-Activity. */
    val completionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id == -1L) return
            val known = pending[id] != null || id == PrismSettings.getAiDownloadId()
            if (known) checkDownloadStatus(context.applicationContext, id)
        }
    }

    private fun checkDownloadStatus(context: Context, id: Long) {
        val entry = pending[id]
        val q = DownloadManager.Query().setFilterById(id)
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.query(q)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    // Downloaded into this app's own external-files-dir (see download()), so the
                    // local URI resolves to a plain filesystem path we can read directly — no
                    // ContentResolver/scoped-storage indirection, no silent-empty-read risk.
                    val uriString = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                    val partial = uriString?.let { Uri.parse(it).path }?.let { File(it) }
                    val finalFile = partial?.let { File(it.parentFile, it.name.removeSuffix(".part")) }
                    val totalBytes = cursor.getLong(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    )

                    // THE FILTER, IN ORDER OF AUTHORITY. The in-memory entry first (same process),
                    // then the type the store recorded against this destination BEFORE enqueueing --
                    // which is the one that survives the process being killed mid-download, and the
                    // reason an image model cannot come back as a text one -- then the single
                    // legacy setting, and only then a guess.
                    val modelType = entry?.modelType
                        ?: finalFile?.let { PrismSettings.takePendingModelType(it.absolutePath) }
                        ?: PrismSettings.getAiDownloadType().ifEmpty {
                            if (PrismSettings.getAiDownloadIsImage()) PrismSettings.MODEL_TYPE_IMAGE
                            else PrismSettings.MODEL_TYPE_TEXT
                        }
                    val isImage = modelType == PrismSettings.MODEL_TYPE_IMAGE

                    pending.remove(id)
                    val arrived = partial?.length() ?: 0L
                    when {
                        partial == null || !partial.isFile || arrived <= 0L -> {
                            runCatching { partial?.delete() }
                            Toast.makeText(context, "Download finished but the file is missing or empty. Please try again.", Toast.LENGTH_LONG).show()
                        }
                        // A SUCCESSFUL STATUS IS NOT PROOF OF A WHOLE FILE. DownloadManager reports
                        // success when the transfer it attempted ends; the byte count is what says
                        // whether all of the model arrived. Without this a short transfer was
                        // renamed into place and loaded as a model.
                        totalBytes > 0 && arrived != totalBytes -> {
                            runCatching { partial.delete() }
                            PrismLogger.logError(
                                "ModelDownload",
                                "Refusing ${entry?.name ?: partial.name}: got $arrived of $totalBytes bytes",
                            )
                            Toast.makeText(
                                context,
                                "Download incomplete ($arrived of $totalBytes bytes). Please try again.",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                        finalFile == null -> {
                            runCatching { partial.delete() }
                            Toast.makeText(context, "Download could not be moved into place.", Toast.LENGTH_LONG).show()
                        }
                        else -> {
                            finalFile.delete()
                            if (!partial.renameTo(finalFile)) {
                                partial.copyTo(finalFile, overwrite = true)
                                partial.delete()
                            }
                            if (!finalFile.isFile || finalFile.length() != arrived) {
                                finalFile.delete()
                                Toast.makeText(context, "Download could not be moved into place. Please try again.", Toast.LENGTH_LONG).show()
                            } else {
                                importDownloadedModel(context, finalFile, finalFile.name, isImage, modelType)
                            }
                        }
                    }
                } else if (status == DownloadManager.STATUS_FAILED) {
                    val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                    // Leave no half file behind under either name.
                    runCatching {
                        val uriString = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                        uriString?.let { Uri.parse(it).path }?.let { File(it).delete() }
                    }
                    pending.remove(id)
                    Toast.makeText(context, "Download failed (Reason: $reason)", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Plain File-to-File copy of an already-downloaded model (in app-external storage) into
     * filesDir/models. No [onStage]/progress dialog here -- this runs from [completionReceiver],
     * an application-scoped BroadcastReceiver with no Activity window to host a dialog in (the
     * download itself already has its own OS notification progress); the eager preload inside
     * [registerImportedModel] still happens, just silently. */
    private fun importDownloadedModel(
        context: Context, sourceFile: File, fileName: String, isImageModel: Boolean,
        modelType: String = if (isImageModel) PrismSettings.MODEL_TYPE_IMAGE else PrismSettings.MODEL_TYPE_TEXT,
    ) {
        // THE REGISTRY'S DIRECTORY, not filesDir/models. These were two different folders, so a
        // model downloaded here was invisible to the Models page (and reconciled away) while one
        // fetched over the mesh landed somewhere this code never looked.
        val modelsDir = com.prism.launcher.messaging.ModelRegistry.directory()
        val targetFile = File(modelsDir, fileName)

        scope.launch {
            val expectedSize = sourceFile.length()
            var errorMessage: String? = null
            try {
                copyWithProgress(sourceFile.inputStream(), targetFile, expectedSize, onProgress = null)
                val copiedSize = targetFile.length()
                if (copiedSize <= 0L) {
                    errorMessage = "0 bytes were copied."
                } else if (copiedSize != expectedSize) {
                    errorMessage = "Copy incomplete (expected $expectedSize bytes, got $copiedSize)."
                }
            } catch (e: Exception) {
                e.printStackTrace()
                errorMessage = e.message ?: "Unknown error"
            }

            if (errorMessage == null) {
                sourceFile.delete() // no longer need the app-external-storage copy
                registerImportedModel(context, targetFile, fileName, isImageModel, modelType)
            } else {
                targetFile.delete()
                toastOnMain(context, "Import failed: $errorMessage Please try again.", Toast.LENGTH_LONG)
            }
        }
    }

    /** Streams [input] into [targetFile] in 64KB chunks, reporting running byte counts through
     * [onProgress] as it goes -- the mechanism a caller with a visible progress dialog
     * ([SettingsActivity]'s model picker) uses for real, byte-counted copy progress, as opposed
     * to the indeterminate stage text the model-load step itself reports afterward. */
    private fun copyWithProgress(
        input: java.io.InputStream, targetFile: File, expectedSize: Long,
        onProgress: ((copiedBytes: Long, totalBytes: Long) -> Unit)?
    ) {
        input.use { stream ->
            java.io.FileOutputStream(targetFile).use { fos ->
                val output = java.io.BufferedOutputStream(fos)
                val buffer = ByteArray(1 shl 16)
                var copied = 0L
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    copied += n
                    onProgress?.invoke(copied, expectedSize)
                }
                output.flush()
                fos.fd.sync()
            }
        }
    }

    /** [scope] is Dispatchers.IO -- Toast requires a thread with a Looper, so callers reached from
     * there (unlike the BroadcastReceiver's onReceive, which is already main-thread) must post. */
    private fun toastOnMain(context: Context, message: String, duration: Int = Toast.LENGTH_SHORT) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(context, message, duration).show()
        }
    }

    /**
     * Registers a fully-copied, verified model file as imported, activates it, and then eagerly
     * warms it up (loads it into memory right now instead of leaving it to load lazily and
     * silently on whatever chat message the user sends first) -- [onStage], when given, reports
     * every stage of that warm-up (see [GgufInferenceService.preload]/[LocalImageService.preload]).
     * Called only from within this object's own [scope]-launched coroutines, both already on
     * Dispatchers.IO, so calling the suspend preload functions directly here is safe.
     */
    private suspend fun registerImportedModel(
        context: Context, targetFile: File, fileName: String, isImageModel: Boolean,
        modelType: String = if (isImageModel) PrismSettings.MODEL_TYPE_IMAGE else PrismSettings.MODEL_TYPE_TEXT,
        onStage: ((String) -> Unit)? = null
    ) {
        // VERIFIED BEFORE IT IS REGISTERED.
        //
        // A model that arrived broken used to be registered, activated, and only complained about
        // on the first message the user sent -- by which point the failure looked like a problem
        // with the model rather than with its download. Text models are checked here because they
        // are the ones with a magic to check; an audio or image model is left alone.
        // A TEXT MODEL THAT IS NOT A GGUF IS KEPT BUT NOT ACTIVATED. Safetensors and `.task`
        // bundles are legitimate files the user asked to download or import, but llama.cpp reads
        // GGUF only -- so registering one as the active text model would make every message fail
        // at load. It is stored, listed and explained instead.
        var runnableAsText = true
        if (modelType == PrismSettings.MODEL_TYPE_TEXT) {
            val detection = ModelFormat.detect(targetFile)
            if (!detection.isUsable) {
                PrismLogger.logError(
                    "ModelDownload",
                    "Refusing ${targetFile.name}: ${detection.kind} " +
                        "(header ${detection.headerHex}, ${detection.leadingZeroes} leading zeroes)",
                )
                targetFile.delete()
                toastOnMain(context, detection.explain(targetFile), Toast.LENGTH_LONG)
                return
            }
            runnableAsText = detection.kind == ModelFormat.Kind.GGUF
        }

        when (modelType) {
            PrismSettings.MODEL_TYPE_IMAGE -> PrismSettings.setLocalImageModelPath(targetFile.absolutePath)
            PrismSettings.MODEL_TYPE_AUDIO -> {
                PrismSettings.setLocalAudioModelPath(targetFile.absolutePath)
                // The speaker caches whichever engine the settings asked for, and the settings just
                // changed. Without this the next thing spoken would still come from the old engine.
                com.prism.launcher.speech.PrismSpeaker.invalidate()
            }
            PrismSettings.MODEL_TYPE_AUDIO_GEN ->
                PrismSettings.setLocalAudioGenModelPath(targetFile.absolutePath)
            PrismSettings.MODEL_TYPE_INTERPOLATION ->
                PrismSettings.setLocalInterpolationModelPath(targetFile.absolutePath)
            else -> if (runnableAsText) {
                PrismSettings.setLocalAiModelPath(targetFile.absolutePath)
                AiManager.onLocalTextModelActivated(context, targetFile.absolutePath)
            }
        }

        PrismSettings.addImportedModel(PrismSettings.ImportedModel(
                path = targetFile.absolutePath,
                displayName = fileName,
                type = modelType
            ))

        val loadError = try {
            when (modelType) {
                PrismSettings.MODEL_TYPE_IMAGE -> {
                    // MediaPipe's preload opens a `.task` bundle. A safetensors or ckpt checkpoint
                    // is loaded by stable-diffusion.cpp on its first render instead; calling the
                    // MediaPipe path with one is the native crash, not a warm-up.
                    if (targetFile.name.endsWith(".task", ignoreCase = true)) {
                        LocalImageService.preload(context, targetFile.absolutePath, onStage)
                    }
                    null
                }
                // Nothing to warm up: whether this file can be driven at all is a question about
                // its format, and ImportedAudioEngine answers it when something asks to speak.
                PrismSettings.MODEL_TYPE_AUDIO,
                PrismSettings.MODEL_TYPE_AUDIO_GEN,
                PrismSettings.MODEL_TYPE_INTERPOLATION -> null
                // Stored, listed, and explained rather than warmed up: llama.cpp cannot open a
                // safetensors or .task container, and pretending to preload one would report a
                // load failure for a file that is perfectly fine.
                else -> if (runnableAsText) {
                    GgufInferenceService.preload(targetFile.absolutePath, onStage)
                } else null
            }
        } catch (e: Exception) {
            e.message ?: "Unknown error"
        }

        if (loadError == null) {
            if (modelType == PrismSettings.MODEL_TYPE_TEXT && !runnableAsText) {
                toastOnMain(
                    context,
                    "$fileName saved as a text model, but text generation reads GGUF only \u2014 " +
                        "convert it to GGUF to run it here.",
                    Toast.LENGTH_LONG,
                )
            } else {
                toastOnMain(context, "Intelligence Acquired: $fileName")
            }
        } else {
            // Not treated as an import failure -- the file is safely on disk and registered
            // either way; only the eager warm-up didn't work. The exact same load will simply be
            // retried (and its error surfaced the usual way) the next time it's actually used.
            toastOnMain(context, "$fileName imported, but couldn't be loaded yet: $loadError", Toast.LENGTH_LONG)
        }
    }

    /** Copies a user-picked SAF content:// Uri into filesDir/models, with byte-count verification.
     * Activity-scoped (needs a live ContentResolver call from the picker flow). [onProgress]
     * reports running byte counts during the copy; [onStage] reports the model-load stages that
     * follow it (see [registerImportedModel]) -- together the full story a caller with a visible
     * progress dialog (`SettingsActivity`'s model picker) needs. */
    fun copyUriToInternal(
        context: Context, uri: Uri, fileName: String, isImageModel: Boolean,
        modelType: String = if (isImageModel) PrismSettings.MODEL_TYPE_IMAGE else PrismSettings.MODEL_TYPE_TEXT,
        onProgress: ((copiedBytes: Long, totalBytes: Long) -> Unit)? = null,
        onStage: ((String) -> Unit)? = null,
        onDone: (success: Boolean, errorMessage: String?) -> Unit
    ) {
        val modelsDir = com.prism.launcher.messaging.ModelRegistry.directory()
        val targetFile = File(modelsDir, fileName)
        val contentResolver = context.contentResolver

        scope.launch {
            var errorMessage: String? = null
            try {
                val expectedSize = contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                val input = contentResolver.openInputStream(uri)

                if (input == null) {
                    errorMessage = "Could not open the selected file for reading."
                } else {
                    copyWithProgress(input, targetFile, expectedSize, onProgress)
                    val copiedSize = targetFile.length()
                    if (copiedSize <= 0L) {
                        errorMessage = "0 bytes were copied — the source file may be inaccessible."
                    } else if (expectedSize > 0 && copiedSize != expectedSize) {
                        errorMessage = "Copy incomplete (expected $expectedSize bytes, got $copiedSize)."
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                errorMessage = e.message ?: "Unknown error"
            }

            if (errorMessage == null) {
                registerImportedModel(context, targetFile, fileName, isImageModel, modelType, onStage)
            } else {
                targetFile.delete()
            }

            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onDone(errorMessage == null, errorMessage)
            }
        }
    }
}
