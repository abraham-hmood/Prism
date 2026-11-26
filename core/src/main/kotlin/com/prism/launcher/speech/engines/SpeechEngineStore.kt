package com.prism.launcher.speech.engines

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.PrismSettings
import com.prism.launcher.models.DownloadVariants
import com.prism.launcher.models.ModelDownloads
import com.prism.launcher.speech.KokoroInstall
import com.prism.launcher.speech.KokoroVoices
import com.prism.launcher.speech.PcmSpeech
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Installing, choosing and opening the engines in [SpeechEngineCatalog].
 *
 * Each engine lives in `models/tts/<engine>/<variant>/`, written to `.part` files and marked
 * installed only once every file has arrived, so a download cut off half way never looks like a
 * working model. Settings that the Kokoro page keeps for Kokoro -- Sam's voice, speed, the emotion
 * switches, mesh sharing -- are kept here per engine, with the same meaning.
 */
object SpeechEngineStore {

    private const val TAG = "PrismSpeech"
    private const val MARKER = "installed.json"

    private fun prefs() = PrismPlatform.host.prefs("prism_speech_engines")

    fun root(): File = File(KokoroInstall.homeDir().parentFile, "tts")
    fun dir(engine: SpeechEngineCatalog.Engine, variant: SpeechEngineCatalog.Variant): File = File(File(root(), engine.id), variant.id)

    // ── What is installed ───────────────────────────────────────────────

    fun installedVariant(engine: SpeechEngineCatalog.Engine): SpeechEngineCatalog.Variant? =
        engine.variants.firstOrNull { File(dir(engine, it), MARKER).isFile }

    fun isInstalled(engine: SpeechEngineCatalog.Engine): Boolean =
        if (engine.runtime == SpeechEngineCatalog.Runtime.KOKORO) KokoroInstall.isModelInstalled() else installedVariant(engine) != null

    /** Installed and runnable by this build: what may be made Prism's voice. */
    fun canSpeak(engine: SpeechEngineCatalog.Engine): Boolean = engine.runnable && isInstalled(engine)

    /** What [engine]'s installed model weighs in memory, roughly: its graphs and weights on disk. */
    fun residentBytes(engine: SpeechEngineCatalog.Engine): Long {
        if (engine.runtime == SpeechEngineCatalog.Runtime.KOKORO) return KokoroInstall.installedBytes()
        val variant = installedVariant(engine) ?: return 0
        return dir(engine, variant).walkTopDown()
            .filter { it.isFile && (it.name.endsWith(".onnx") || it.name.endsWith(".onnx.data") || it.name.endsWith(".bin")) && !it.name.endsWith(".cpu.onnx") }
            .sumOf { it.length() }
    }

    fun installedBytes(engine: SpeechEngineCatalog.Engine): Long = when {
        engine.runtime == SpeechEngineCatalog.Runtime.KOKORO -> KokoroInstall.installedBytes()
        else -> File(root(), engine.id).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * [engine]'s own voices, then every voice cloned in Prism's cloning studio: an engine that cannot
     * clone from a recording speaks them through [CloneBridge], so all of them are voices everywhere.
     */
    fun voices(engine: SpeechEngineCatalog.Engine): List<SpeechEngineCatalog.Voice> {
        // EVERY VOICE, FROM EVERY ENGINE: the engine's own first, then the rest of
        // [com.prism.launcher.speech.VoiceCatalog] -- other engines' voices and cloned ones, which this
        // engine speaks from their recordings.
        val catalog = runCatching { com.prism.launcher.speech.VoiceCatalog.all() }.getOrDefault(emptyList())
        if (catalog.isNotEmpty()) {
            val (own, rest) = catalog.partition { com.prism.launcher.speech.VoiceCatalog.nativeId(it.id, engine) != null && !it.cloned }
            return (own + rest).map { SpeechEngineCatalog.Voice(it.id, it.name + " · " + it.engineName, it.language, it.female) }
        }
        val own = ownVoices(engine)
        if (engine.runtime == SpeechEngineCatalog.Runtime.KOKORO) return own
        val clones = runCatching {
            com.prism.launcher.speech.ClonedVoices.all().map {
                SpeechEngineCatalog.Voice(it.id, it.displayName + " (cloned)", it.languageDisplay,
                    it.gender == KokoroVoices.Gender.FEMALE)
            }
        }.getOrDefault(emptyList())
        return own + clones
    }

    internal fun ownVoices(engine: SpeechEngineCatalog.Engine): List<SpeechEngineCatalog.Voice> = when (engine.runtime) {
        SpeechEngineCatalog.Runtime.KOKORO -> KokoroVoices.ALL.map { SpeechEngineCatalog.Voice(it.id, it.displayName, it.language.display) }
        SpeechEngineCatalog.Runtime.PIPER -> {
            val variant = installedVariant(engine) ?: selectedVariant(engine)
            PiperEngine.speakers(dir(engine, variant)).ifEmpty { variant.voices }
        }
        SpeechEngineCatalog.Runtime.SHERPA -> {
            val variant = installedVariant(engine)
            if (variant == null) emptyList() else sherpaVoices.getOrPut(variant.id) {
                SherpaKokoroEngine.speakers(dir(engine, variant)).map { name ->
                    SpeechEngineCatalog.Voice(name, name.substringAfter('_').replaceFirstChar { it.uppercase() },
                        KOKORO_LANGUAGES[name.firstOrNull()] ?: "Other", name.getOrNull(1)?.let { it == 'f' })
                }
            }
        }
        // Chatterbox clones from a recording: every voice made in Prism's cloning studio is one of its voices too.
        SpeechEngineCatalog.Runtime.CHATTERBOX -> engine.voices + runCatching {
            com.prism.launcher.speech.ClonedVoices.all().filter { com.prism.launcher.speech.ClonedVoices.refFor(it.id) != null }
                .map { SpeechEngineCatalog.Voice(it.id, it.displayName + " (cloned)") }
        }.getOrDefault(emptyList())
        else -> engine.voices
    }

    private val sherpaVoices = ConcurrentHashMap<String, List<SpeechEngineCatalog.Voice>>()
    private val KOKORO_LANGUAGES = mapOf('a' to "English (US)", 'b' to "English (UK)", 'e' to "Spanish", 'f' to "French",
        'h' to "Hindi", 'i' to "Italian", 'j' to "Japanese", 'p' to "Portuguese", 'z' to "Chinese")

    // ── Choices ─────────────────────────────────────────────────────────

    fun selectedVariant(engine: SpeechEngineCatalog.Engine): SpeechEngineCatalog.Variant =
        engine.variant(prefs().getString("${engine.id}.variant", null)) ?: engine.variants.first()

    fun setSelectedVariant(engine: SpeechEngineCatalog.Engine, variant: SpeechEngineCatalog.Variant) =
        prefs().edit().putString("${engine.id}.variant", variant.id).apply()

    /** The level to apply after downloading, or [DownloadVariants.NONE] to leave the build as published. */
    fun quantLevel(engine: SpeechEngineCatalog.Engine): String =
        prefs().getString("${engine.id}.quant", DownloadVariants.NONE) ?: DownloadVariants.NONE

    fun setQuantLevel(engine: SpeechEngineCatalog.Engine, level: String) =
        prefs().edit().putString("${engine.id}.quant", level).apply()

    /** The on-device level for [variant], or null when the build already is the chosen level. */
    fun onDeviceLevel(engine: SpeechEngineCatalog.Engine, variant: SpeechEngineCatalog.Variant): String? {
        val level = quantLevel(engine)
        return level.takeIf { it != DownloadVariants.NONE && !it.equals(variant.quant, ignoreCase = true) }
    }

    /**
     * The voice [speaker] has on [engine]: chosen on that engine's page, else -- for Nora, Aether and
     * the others, whose voices are chosen on their own screens -- the voice chosen there, else the
     * engine's first voice.
     */
    fun voice(engine: SpeechEngineCatalog.Engine, speaker: String): String =
        prefs().getString("${engine.id}.voice.$speaker", null)
            ?: (if (speaker != PrismSettings.VOICE_SPEAKER_SAM) PrismSettings.getKokoroVoice(speaker) else null)
            ?: ownVoices(engine).firstOrNull()?.let { if (engine.runtime == SpeechEngineCatalog.Runtime.KOKORO || engine.runtime == SpeechEngineCatalog.Runtime.SHERPA) it.id else "${engine.id}:${it.id}" }.orEmpty()

    fun setVoice(engine: SpeechEngineCatalog.Engine, speaker: String, voice: String) =
        prefs().edit().putString("${engine.id}.voice.$speaker", voice).apply()

    fun speed(engine: SpeechEngineCatalog.Engine): Float = prefs().getFloat("${engine.id}.speed", 1f)
    fun setSpeed(engine: SpeechEngineCatalog.Engine, value: Float) = prefs().edit().putFloat("${engine.id}.speed", value.coerceIn(0.5f, 2f)).apply()

    fun flag(engine: SpeechEngineCatalog.Engine, name: String): Boolean = prefs().getBoolean("${engine.id}.$name", false)
    fun setFlag(engine: SpeechEngineCatalog.Engine, name: String, value: Boolean) = prefs().edit().putBoolean("${engine.id}.$name", value).apply()

    fun testEmotion(engine: SpeechEngineCatalog.Engine): String = prefs().getString("${engine.id}.testEmotion", "joy") ?: "joy"
    fun setTestEmotion(engine: SpeechEngineCatalog.Engine, id: String) = prefs().edit().putString("${engine.id}.testEmotion", id).apply()

    /** Whether this machine offers [engine] to trusted devices on the mesh. */
    fun sharing(engine: SpeechEngineCatalog.Engine): Boolean = prefs().getBoolean("${engine.id}.share", true)
    fun setSharing(engine: SpeechEngineCatalog.Engine, value: Boolean) {
        prefs().edit().putBoolean("${engine.id}.share", value).apply()
        runCatching { com.prism.launcher.speech.KokoroMeshShare.announce(force = true) }
    }

    /** Engines this machine can speak with and is sharing, for the mesh announcement. */
    fun sharedEngines(): List<String> =
        SpeechEngineCatalog.ADDITIONAL.filter { it.runnable && sharing(it) && runCatching { isInstalled(it) }.getOrDefault(false) }.map { it.id }

    /** The mesh machine chosen to speak [engine] for this one, by IP, or "" for this machine. */
    fun meshPeer(engine: SpeechEngineCatalog.Engine): String = prefs().getString("${engine.id}.meshPeer", "") ?: ""
    fun setMeshPeer(engine: SpeechEngineCatalog.Engine, ip: String) {
        prefs().edit().putString("${engine.id}.meshPeer", ip).apply()
        runCatching { com.prism.launcher.speech.PrismSpeaker.invalidate() }
    }

    /** The chosen peer, while it is still announcing [engine]. */
    fun remotePeer(engine: SpeechEngineCatalog.Engine): com.prism.launcher.speech.KokoroMeshShare.SpeechPeer? {
        val ip = meshPeer(engine).takeIf { it.isNotBlank() } ?: return null
        return runCatching { com.prism.launcher.speech.KokoroMeshShare.withEngine(engine.id) }.getOrDefault(emptyList()).firstOrNull { it.peerIp == ip }
    }

    /** Can speak here, or through a chosen mesh machine that shares it. */
    fun usable(engine: SpeechEngineCatalog.Engine): Boolean =
        engine.runtime == SpeechEngineCatalog.Runtime.KOKORO || canSpeak(engine) || remotePeer(engine) != null

    // ── The active engine ───────────────────────────────────────────────

    /** The engine Prism speaks with, by id: "kokoro" unless the user made another active. */
    fun activeId(): String = PrismSettings.getActiveSpeechEngine()

    fun active(): SpeechEngineCatalog.Engine =
        SpeechEngineCatalog.find(activeId())?.takeIf { usable(it) }
            ?: SpeechEngineCatalog.find("kokoro")!!

    /** Makes [engine] Prism's voice. Refused (false) for one this build cannot speak with. */
    fun activate(engine: SpeechEngineCatalog.Engine): Boolean {
        if (!usable(engine)) return false
        PrismSettings.setActiveSpeechEngine(engine.id)
        runCatching { com.prism.launcher.speech.PrismSpeaker.invalidate() }
        return true
    }

    /**
     * An open engine ready to render, or null when [engine] cannot speak here. Kokoro opens through
     * its own class; the others through theirs.
     */
    fun open(engine: SpeechEngineCatalog.Engine, threads: Int = com.prism.launcher.speech.KokoroEngine.threadBudget(), lean: Boolean = false): PcmSpeech? {
        if (engine.runtime == SpeechEngineCatalog.Runtime.KOKORO) {
            val imported = PrismSettings.getLocalAudioModelPath().takeIf { it.isNotBlank() }
            return (com.prism.launcher.speech.KokoroEngine.openOrNull(imported, threads, lean)
                ?: com.prism.launcher.speech.KokoroEngine.openOrNull(null, threads, lean))?.let { CloneAwareSpeech(it, engine) }
        }
        val variant = installedVariant(engine) ?: return null
        val d = dir(engine, variant)
        return runCatching {
            when (engine.runtime) {
                SpeechEngineCatalog.Runtime.KITTEN -> KittenEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.PIPER -> PiperEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.QWEN3 -> QwenTtsEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.CSM -> CsmEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.ORPHEUS -> OrpheusEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.CHATTERBOX -> ChatterboxEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.OUTETTS -> OuteTtsEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.DIA -> DiaEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.F5 -> F5Engine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.SHERPA -> SherpaKokoroEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.MELO -> MeloEngine.open(d, threads, lean)
                SpeechEngineCatalog.Runtime.MATCHA -> MatchaEngine.open(d, threads, lean)
                else -> null
            }?.let { CloneAwareSpeech(it, engine) }
        }.onFailure { PrismPlatform.log.error(TAG, "Could not open ${engine.name}", it) }.getOrNull()
    }

    // ── Downloading ─────────────────────────────────────────────────────

    /** A download in progress, observable by any page. */
    data class Download(
        val engineId: String,
        val variantId: String,
        val done: Long,
        val total: Long,
        val file: String,
        val error: String? = null,
        val finished: Boolean = false,
        val layerIndex: Int = 0,
        val layerCount: Int = 0,
        val layerLabel: String = "",
        val layerPercent: Int = 0,
    ) {
        val layerText: String
            get() = if (layerCount <= 0) "" else "Layer ${layerIndex.coerceAtLeast(1)}/$layerCount · $layerPercent%"
    }

    private val downloads = ConcurrentHashMap<String, Download>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.forEach { runCatching { it() } }

    fun download(engineId: String): Download? = downloads[engineId]
    fun cancel(engineId: String) { cancelled += engineId }

    /**
     * Downloads [variant] of [engine] on a background thread, replacing any other variant of it
     * once the new one is complete. Progress is reported through [download] and the listeners.
     */
    fun startDownload(
        engine: SpeechEngineCatalog.Engine,
        variant: SpeechEngineCatalog.Variant,
        onDeviceLevel: String? = null,
    ) {
        if (downloads[engine.id]?.let { !it.finished } == true) return
        cancelled -= engine.id
        downloads[engine.id] = Download(engine.id, variant.id, 0, variant.approxBytes, "Listing files…")
        changed()
        Thread({
            val error = runCatching { fetchAll(engine, variant, onDeviceLevel) }.getOrElse { it.message ?: it.javaClass.simpleName }
            downloads[engine.id] = (downloads[engine.id] ?: Download(engine.id, variant.id, 0, 0, "")).copy(error = error, finished = true)
            if (error == null) {
                engine.variants.filter { it.id != variant.id }.forEach { dir(engine, it).deleteRecursively() }
                setSelectedVariant(engine, variant)
                runCatching { com.prism.launcher.speech.KokoroMeshShare.announce(force = true) }
            } else {
                PrismPlatform.log.warn(TAG, "${engine.name} download failed: $error")
            }
            changed()
        }, "prism-tts-download").apply { isDaemon = true; start() }
    }

    private data class Remote(val url: String, val path: String, val size: Long)

    private fun fetchAll(
        engine: SpeechEngineCatalog.Engine,
        variant: SpeechEngineCatalog.Variant,
        onDeviceLevel: String?,
    ): String? {
        if (engine.englishPhonemes) KokoroInstall.ensureLexicon()?.let { return it }
        val files = variant.sources.flatMap { resolve(it) }
        if (files.isEmpty()) return "Nothing to download was found for ${variant.label}."
        val total = files.sumOf { it.size }.takeIf { it > 0 } ?: variant.approxBytes
        val target = dir(engine, variant)
        File(target, MARKER).delete()
        var done = 0L
        for (file in files) {
            if (engine.id in cancelled) return "Cancelled."
            val out = File(target, file.path)
            val alreadyComplete = out.isFile && file.size > 0 && out.length() == file.size
            if (!alreadyComplete) {
                val error = fetch(file.url, out, file.size) { copied ->
                    downloads[engine.id] = Download(engine.id, variant.id, done + copied, total, file.path.substringAfterLast('/'))
                    changed()
                    engine.id !in cancelled
                }
                if (error != null) return error
            }
            if (onDeviceLevel != null && out.isFile) {
                if (engine.id in cancelled) return "Cancelled."
                val quantError = ModelDownloads.quantizeFile(out, onDeviceLevel) { layer ->
                    downloads[engine.id] = Download(
                        engine.id, variant.id, done, total, out.name,
                        layerIndex = layer.layerIndex,
                        layerCount = layer.layerCount,
                        layerLabel = layer.label,
                        layerPercent = layer.layerPercent,
                    )
                    changed()
                }
                if (quantError != null) return quantError
            }
            done += out.length()
        }
        File(target, MARKER).writeText(JSONObject().put("variant", variant.id).put("at", System.currentTimeMillis()).toString())
        return null
    }

    /**
     * The files a source stands for, at the paths they are stored under, with their sizes from the
     * repository's own file list (one request a repository), so every download can be checked whole.
     */
    private fun resolve(source: SpeechEngineCatalog.Source): List<Remote> {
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
                    out += Remote("https://huggingface.co/${source.repo}/resolve/main/$p", p, size)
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

    /**
     * Streams [url] to [target] through a `.part` file; [progress] returns false to stop.
     *
     * RESUMED AND CHECKED. A server can close a multi-gigabyte transfer early and the stream simply
     * ends, which used to be taken for the end of the file: a truncated model was then marked
     * installed and failed to load. The `.part` file is now continued with a Range request until it
     * is [expected] bytes long, and a download that cannot get there is an error, not a model.
     */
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

    fun uninstall(engine: SpeechEngineCatalog.Engine) {
        File(root(), engine.id).deleteRecursively()
        if (activeId() == engine.id) PrismSettings.setActiveSpeechEngine("kokoro")
        downloads.remove(engine.id)
        runCatching { com.prism.launcher.speech.PrismSpeaker.invalidate() }
        changed()
    }
}
