package com.prism.launcher.models

import com.prism.core.PrismPlatform
import com.prism.launcher.quant.QuantProgress
import com.prism.launcher.quant.QuantSidecar
import com.prism.launcher.quant.QuantTarget
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Downloads of multi-file models -- music generators, face models -- from Hugging Face or plain URLs,
 * observable by any page while they run.
 *
 * A model is a list of [Source]s (a repository and the paths wanted from it; `path=>stored` renames,
 * a path ending in `/` takes a whole folder). Every file is sized from the repository's own listing and
 * fetched through a `.part` file that is resumed with Range requests until it is whole, so a server
 * that closes a multi-gigabyte transfer early does not leave a truncated model marked installed. When
 * everything has arrived an `installed.json` marker is written: [isInstalled] is that marker.
 */
object ModelDownloads {

    private const val TAG = "PrismModels"
    const val MARKER = "installed.json"

    /**
     * Space kept back beyond the download's own size. The source estimate is an estimate, and a
     * download that fills the volume exactly leaves the app unable to write its own marker -- which
     * is the state that looks installed but cannot be opened.
     */
    private const val STORAGE_MARGIN_BYTES = 512L * 1024 * 1024

    data class Source(val repo: String, val paths: List<String>)

    fun hf(repo: String, vararg paths: String) = Source(repo, paths.toList())

    /** A download in progress, by [key]. */
    data class Progress(
        val key: String,
        val done: Long,
        val total: Long,
        val file: String,
        val error: String? = null,
        val finished: Boolean = false,
        /** Position in an on-device quantisation, when this download is quantising. */
        val layerIndex: Int = 0,
        val layerCount: Int = 0,
        val layerLabel: String = "",
        val layerPercent: Int = 0,
    ) {
        val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
        val layerText: String
            get() = if (layerCount <= 0) "" else "Layer ${layerIndex.coerceAtLeast(1)}/$layerCount · $layerPercent%"
    }

    private val progress = ConcurrentHashMap<String, Progress>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.forEach { runCatching { it() } }

    fun progress(key: String): Progress? = progress[key]
    fun running(key: String): Boolean = progress[key]?.let { !it.finished } == true
    fun cancel(key: String) { cancelled += key }
    fun clear(key: String) { progress.remove(key); changed() }

    fun isInstalled(dir: File): Boolean = File(dir, MARKER).isFile

    /**
     * Fetches [sources] into [target] on a background thread; [onDone] runs on that thread with null
     * on success or the reason it failed.
     */
    fun start(
        key: String,
        approxBytes: Long,
        sources: List<Source>,
        target: File,
        quantizeLevel: String? = null,
        onDone: (String?) -> Unit = {},
    ) {
        if (running(key)) return

        // THE BUDGET IS CHECKED BEFORE THE TRANSFER, not discovered when the disk fills. An LTX QNN
        // download is ~17 GB; a phone with 5 GB free would spend an hour filling the volume, leave a
        // truncated model behind, and still have to delete it. A clear refusal is the only useful
        // answer there, and it is the same rule for every multi-file model.
        val free = runCatching {
            PrismPlatform.host.freeStorageBytes(target.parentFile ?: target)
        }.getOrDefault(0L)
        val budget = approxBytes + STORAGE_MARGIN_BYTES
        if (free > 0L && approxBytes > 0L && free < budget) {
            val error = "Not enough free storage: this download needs about ${formatBytes(budget)}, " +
                "but ${formatBytes(free)} is free."
            progress[key] = Progress(
                key, 0, approxBytes, "Not enough storage", error = error, finished = true,
            )
            PrismPlatform.log.warn(TAG, "$key download refused: $error")
            changed()
            runCatching { onDone(error) }
            return
        }

        cancelled -= key
        progress[key] = Progress(key, 0, approxBytes, "Listing files…")
        changed()
        Thread({
            val error = runCatching {
                fetchAll(key, approxBytes, sources, target, quantizeLevel)
            }.getOrElse { it.message ?: it.javaClass.simpleName }
            progress[key] = (progress[key] ?: Progress(key, 0, 0, "")).copy(error = error, finished = true)
            if (error != null) PrismPlatform.log.warn(TAG, "$key download failed: $error")
            runCatching { onDone(error) }
            changed()
        }, "prism-model-download").apply { isDaemon = true; start() }
    }

    private data class Remote(val url: String, val path: String, val size: Long)

    private fun fetchAll(
        key: String,
        approxBytes: Long,
        sources: List<Source>,
        target: File,
        quantizeLevel: String?,
    ): String? {
        val files = sources.flatMap { resolve(it) }
        if (files.isEmpty()) return "Nothing to download was found."
        val total = files.sumOf { it.size }.takeIf { it > 0 } ?: approxBytes
        File(target, MARKER).delete()
        var done = 0L
        for (file in files) {
            if (key in cancelled) return "Cancelled."
            val out = File(target, file.path)
            val alreadyComplete = out.isFile && file.size > 0 && out.length() == file.size
            if (!alreadyComplete) {
                val error = fetch(file.url, out, file.size) { copied ->
                    progress[key] = Progress(key, done + copied, total, file.path.substringAfterLast('/'))
                    changed()
                    key !in cancelled
                }
                if (error != null) return error
            }
            val downloadedBytes = if (alreadyComplete) file.size else out.length()
            if (quantizeLevel != null) {
                val quantError = quantizeDownloaded(key, out, quantizeLevel, done + downloadedBytes, total)
                if (quantError != null) return quantError
            }
            done += downloadedBytes
        }
        File(target, MARKER).writeText(JSONObject().put("at", System.currentTimeMillis()).put("bytes", done).toString())
        return null
    }

    /**
     * Quantises one freshly downloaded file before the download loop moves to the next one.
     *
     * The model's files are fetched in the order the download plan lists them, and each file is
     * replaced in place by its quantised copy here. The quantisers themselves stream a checkpoint's
     * tensors one at a time, so the unquantised source is removed before the next file starts and
     * the complete model is never held twice. Files the quantiser cannot read -- tokenizers, JSON
     * configs, `.data` companions -- are left untouched.
     */
    private fun quantizeDownloaded(
        key: String,
        source: File,
        level: String,
        done: Long,
        total: Long,
    ): String? {
        if (level == DownloadVariants.NONE) return null
        if (key in cancelled) return "Cancelled."
        if (QuantTarget.forSource(source).none { it.fileSuffix.equals(level, ignoreCase = true) }) return null

        progress[key] = Progress(key, done, total, "Quantising ${source.name}")
        changed()

        val error = quantizeFile(source, level) { layer ->
            progress[key] = Progress(
                key, done, total, "Quantising ${source.name}",
                layerIndex = layer.layerIndex,
                layerCount = layer.layerCount,
                layerLabel = layer.label,
                layerPercent = layer.layerPercent,
            )
            changed()
        }
        if (error != null) return "Could not quantise ${source.name}: $error"
        if (key in cancelled) return "Cancelled."
        return null
    }

    /**
     * Quantises [source] in place at [level], replacing it only when the output is complete.
     *
     * Public because the speech engine installer fetches its own files and must apply the same
     * levels with the same staging rules. The original is left untouched until a whole, non-empty
     * output exists, so an interrupted run can never be mistaken for the model.
     */
    fun quantizeFile(
        source: File,
        level: String,
        onLayer: (QuantProgress) -> Unit = {},
    ): String? {
        if (level == DownloadVariants.NONE) return null
        val target = QuantTarget.forSource(source)
            .firstOrNull { it.fileSuffix.equals(level, ignoreCase = true) }
            ?: return null
        if (!target.available) return "${source.name}: ${target.unavailableReason}"

        val staging = File(source.parentFile, source.nameWithoutExtension + ".quantising." + target.extension)
        runCatching { staging.delete() }
        val sidecar = File(staging.absolutePath + ".progress")
        runCatching { sidecar.delete() }
        // THE NATIVE GGUF PASS HAS NO CALLBACK. It writes its tensor position beside the output,
        // so both this loop and the foreground service read the same file and show the same layer.
        val watcher = QuantSidecar.watch(sidecar, onLayer)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val error = try {
            target.quantize(source, staging, threads, onLayer)
        } finally {
            watcher.interrupt()
            runCatching { sidecar.delete() }
        }
        if (error != null) {
            runCatching { staging.delete() }
            // A MODEL WITH NOTHING TO REWRITE IS STILL A MODEL. An ONNX graph whose weights live in
            // a `.data` sidecar, or a checkpoint of only tiny tensors, has no level this quantiser
            // can apply. The download that just completed must not be reported as failed because
            // of it: the file is left exactly as published, which is the same rule every ancillary
            // tokenizer and JSON config already follows.
            return if (cannotQuantise(error)) null else error
        }
        if (!staging.isFile || staging.length() == 0L) {
            runCatching { staging.delete() }
            return "Quantising ${source.name} produced no output."
        }

        source.delete()
        if (!staging.renameTo(source)) {
            staging.copyTo(source, overwrite = true)
            staging.delete()
        }
        if (!source.isFile || source.length() == 0L) {
            return "Could not replace ${source.name} with its quantised copy."
        }
        return null
    }

    /** Reasons a file is readable but has nothing this quantiser can rewrite. */
    private fun cannotQuantise(message: String): Boolean =
        message.contains("Nothing in this file can be quantised") ||
            message.contains("No weight tensors in") ||
            message.contains("keeps its weights in a .data file") ||
            message.contains("targets ONNX opset") ||
            message.contains("too big to quantise") ||
            // LittleBit factors language-model layers; a diffusion or speech GGUF is left as published.
            message.contains("applies to language models")

    private fun resolve(source: Source): List<Remote> {
        if (source.repo.startsWith("http")) {
            val name = source.paths.firstOrNull() ?: source.repo.substringAfterLast('/')
            return listOf(Remote(source.repo, name, headSize(source.repo)))
        }
        val listing = text("https://huggingface.co/api/models/${source.repo}/tree/main?recursive=true")?.let { JSONArray(it) }
        val sizes = HashMap<String, Long>()
        if (listing != null) for (i in 0 until listing.length()) {
            val o = listing.optJSONObject(i) ?: continue
            if (o.optString("type") == "file") sizes[o.optString("path")] = o.optLong("size", -1)
        }
        val out = ArrayList<Remote>()
        source.paths.forEach { spec ->
            val path = spec.substringBefore("=>")
            val stored = spec.substringAfter("=>", path)
            if (path.endsWith("/")) {
                val prefix = if (path == "/") "" else path
                sizes.filterKeys { it.startsWith(prefix) && !it.startsWith(".") && !it.endsWith(".md") && !it.contains("/.") }.forEach { (p, size) ->
                    // SPACES ARE LEGAL IN A REPOSITORY PATH BUT NOT IN A REQUEST LINE. MeinaMix's
                // `Meina V10 - baked VAE.safetensors` would otherwise fail before the first byte,
                // with no clue that the model name was the problem.
                val encoded = p.replace(" ", "%20")
                out += Remote("https://huggingface.co/${source.repo}/resolve/main/$encoded", stored.removeSuffix("/").let { s -> if (path == "/") p else s + "/" + p.removePrefix(prefix) }.trimStart('/'), size)
                }
            } else {
                val encoded = path.replace(" ", "%20")
                val url = "https://huggingface.co/${source.repo}/resolve/main/$encoded"
                out += Remote(url, stored, sizes[path] ?: headSize(url))
            }
        }
        return out
    }

    private fun headSize(url: String): Long = runCatching {
        val c = (com.prism.core.Urls.of(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"; instanceFollowRedirects = true; connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("User-Agent", "Prism")
        }
        c.contentLengthLong.also { c.disconnect() }
    }.getOrDefault(0L).coerceAtLeast(0L)

    private fun text(url: String): String? = runCatching {
        val c = (com.prism.core.Urls.of(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000; readTimeout = 30_000; setRequestProperty("User-Agent", "Prism")
        }
        if (c.responseCode !in 200..299) null else c.inputStream.bufferedReader().use { it.readText() }
    }.getOrNull()

    /** Streams [url] to [target] through a `.part` file, resumed until it is [expected] bytes. */
    private fun fetch(url: String, target: File, expected: Long, progress: (Long) -> Boolean): String? {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        var lastError: String? = null
        repeat(12) { attempt ->
            val have = if (part.isFile) part.length() else 0L
            if (expected > 0 && have == expected) return finish(part, target)
            if (expected > 0 && have > expected) part.delete()
            // The size the transfer itself promises, used when the repository listing had none.
            var responseTotal = -1L
            val result = runCatching {
                var current = url
                var connection: HttpURLConnection
                var redirects = 0
                while (true) {
                    connection = (com.prism.core.Urls.of(current).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false; connectTimeout = 30_000; readTimeout = 90_000
                        setRequestProperty("User-Agent", "Prism")
                        val from = if (part.isFile) part.length() else 0L
                        if (from > 0) setRequestProperty("Range", "bytes=$from-")
                    }
                    if (connection.responseCode in 300..399 && redirects++ < 8) {
                        current = com.prism.core.Urls.resolve(current, connection.getHeaderField("Location")).toString()
                        connection.disconnect()
                        continue
                    }
                    break
                }
                val code = connection.responseCode
                if (code == 416) return@runCatching null
                if (code !in 200..299) return@runCatching "HTTP $code for ${url.substringAfterLast('/')}"
                val append = code == 206
                responseTotal = if (append) {
                    // Content-Range: bytes 100-999/1000 -- the last segment is the full size.
                    connection.getHeaderField("Content-Range")?.substringAfterLast('/', "-1")?.toLongOrNull() ?: -1L
                } else {
                    connection.contentLengthLong
                }
                var copied = if (append) part.length() else 0L
                var lastReport = 0L
                connection.inputStream.use { input ->
                    java.io.FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            copied += n
                            if (copied - lastReport > 1_000_000) {
                                lastReport = copied
                                if (!progress(copied)) return "Cancelled."
                            }
                        }
                        // PUSH THE BYTES OUT BEFORE THE MOVE. A rename can survive a power cut
                        // while the file's contents have not reached the disk, which is another
                        // way a model ends up the right length and full of zeroes.
                        output.flush()
                        runCatching { output.fd.sync() }
                    }
                }
                null
            }.getOrElse { "Could not download ${url.substringAfterLast('/')}: ${it.message}" }
            if (result != null && result.startsWith("HTTP 4")) { part.delete(); return result }
            lastError = result
            // VERIFY AGAINST A REAL NUMBER, NEVER AGAINST "THE STREAM ENDED". The old code accepted
            // the file whenever the size was unknown, which is precisely how a connection that
            // closed 90 MB early left a truncated model marked installed. The listing's size is
            // preferred; the transfer's own Content-Length/Content-Range is the fallback. If
            // neither exists the download is refused rather than trusted.
            val required = if (expected > 0) expected else responseTotal
            if (result == null && required > 0 && part.isFile && part.length() == required) {
                return finish(part, target)
            }
            if (result == null && required <= 0) {
                lastError = "${url.substringAfterLast('/')}: the server did not report a size, so completeness cannot be verified"
            }
            if (attempt > 0) Thread.sleep(2_000L * attempt.coerceAtMost(5))
        }
        return lastError ?: "${url.substringAfterLast('/')} arrived incomplete (${if (part.isFile) part.length() else 0} of $expected bytes)"
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.0f MB", bytes / 1048576.0)
        else -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    }

    private fun finish(part: File, target: File): String? {
        val size = part.length()
        target.delete()
        if (!part.renameTo(target)) { part.copyTo(target, overwrite = true); part.delete() }
        if (!target.isFile || target.length() != size) {
            target.delete()
            return "${target.name} could not be moved into place"
        }
        return null
    }
}
