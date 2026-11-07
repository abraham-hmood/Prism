package com.prism.launcher.models

import com.prism.core.PrismPlatform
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

    data class Source(val repo: String, val paths: List<String>)

    fun hf(repo: String, vararg paths: String) = Source(repo, paths.toList())

    /** A download in progress, by [key]. */
    data class Progress(val key: String, val done: Long, val total: Long, val file: String, val error: String? = null, val finished: Boolean = false) {
        val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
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
    fun start(key: String, approxBytes: Long, sources: List<Source>, target: File, onDone: (String?) -> Unit = {}) {
        if (running(key)) return
        cancelled -= key
        progress[key] = Progress(key, 0, approxBytes, "Listing files…")
        changed()
        Thread({
            val error = runCatching { fetchAll(key, approxBytes, sources, target) }.getOrElse { it.message ?: it.javaClass.simpleName }
            progress[key] = (progress[key] ?: Progress(key, 0, 0, "")).copy(error = error, finished = true)
            if (error != null) PrismPlatform.log.warn(TAG, "$key download failed: $error")
            runCatching { onDone(error) }
            changed()
        }, "prism-model-download").apply { isDaemon = true; start() }
    }

    private data class Remote(val url: String, val path: String, val size: Long)

    private fun fetchAll(key: String, approxBytes: Long, sources: List<Source>, target: File): String? {
        val files = sources.flatMap { resolve(it) }
        if (files.isEmpty()) return "Nothing to download was found."
        val total = files.sumOf { it.size }.takeIf { it > 0 } ?: approxBytes
        File(target, MARKER).delete()
        var done = 0L
        for (file in files) {
            if (key in cancelled) return "Cancelled."
            val out = File(target, file.path)
            if (out.isFile && file.size > 0 && out.length() == file.size) { done += file.size; continue }
            val error = fetch(file.url, out, file.size) { copied ->
                progress[key] = Progress(key, done + copied, total, file.path.substringAfterLast('/'))
                changed()
                key !in cancelled
            }
            if (error != null) return error
            done += out.length()
        }
        File(target, MARKER).writeText(JSONObject().put("at", System.currentTimeMillis()).put("bytes", done).toString())
        return null
    }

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
                    out += Remote("https://huggingface.co/${source.repo}/resolve/main/$p", stored.removeSuffix("/").let { s -> if (path == "/") p else s + "/" + p.removePrefix(prefix) }.trimStart('/'), size)
                }
            } else {
                val url = "https://huggingface.co/${source.repo}/resolve/main/$path"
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
                    }
                }
                null
            }.getOrElse { "Could not download ${url.substringAfterLast('/')}: ${it.message}" }
            if (result != null && result.startsWith("HTTP 4")) { part.delete(); return result }
            lastError = result
            if (expected <= 0 && result == null) return finish(part, target)
            if (expected > 0 && part.isFile && part.length() == expected) return finish(part, target)
            if (attempt > 0) Thread.sleep(2_000L * attempt.coerceAtMost(5))
        }
        return lastError ?: "${url.substringAfterLast('/')} arrived incomplete (${if (part.isFile) part.length() else 0} of $expected bytes)"
    }

    private fun finish(part: File, target: File): String? {
        target.delete()
        if (!part.renameTo(target)) { part.copyTo(target, overwrite = true); part.delete() }
        return null
    }
}
