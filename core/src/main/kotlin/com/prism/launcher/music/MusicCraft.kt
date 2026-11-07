package com.prism.launcher.music

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import com.prism.launcher.podcasts.PcmLine
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.tanh

/** A song made in MusicCraft: its WAV and what it was made from. */
data class Song(
    val id: String,
    val title: String,
    val prompt: String,
    val seconds: Int,
    val model: String,
    val createdAt: Long,
    val durationMs: Long = 0,
    val sampleRate: Int = 44_100,
    val channels: Int = 2,
    val seed: Long = 0,
    /** The sung lyrics, one line each, when the song has a vocal. */
    val lyrics: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("prompt", prompt).put("seconds", seconds)
        .put("model", model).put("created", createdAt).put("duration", durationMs).put("rate", sampleRate).put("channels", channels).put("seed", seed).put("lyrics", lyrics)

    companion object {
        fun from(o: JSONObject) = Song(o.optString("id"), o.optString("title"), o.optString("prompt"), o.optInt("seconds", 30),
            o.optString("model"), o.optLong("created"), o.optLong("duration"), o.optInt("rate", 44_100), o.optInt("channels", 2), o.optLong("seed"), o.optString("lyrics"))
    }
}

/** The songs on this device, newest first. */
object MusicLibrary {
    @Volatile var rootOverride: File? = null
    fun root(): File = (rootOverride ?: File(PrismPlatform.host.dataDir(), "musiccraft")).apply { mkdirs() }
    fun audioOf(id: String) = File(root(), "$id.wav")
    private fun metaOf(id: String) = File(root(), "$id.json")

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    internal fun changed() = listeners.forEach { runCatching { it() } }

    fun all(): List<Song> = root().listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        .mapNotNull { runCatching { Song.from(JSONObject(it.readText())) }.getOrNull() }
        .sortedByDescending { it.createdAt }

    fun find(id: String): Song? = runCatching { Song.from(JSONObject(metaOf(id).readText())) }.getOrNull()

    fun save(song: Song) { metaOf(song.id).writeText(song.toJson().toString()); changed() }

    fun rename(id: String, title: String) { find(id)?.let { save(it.copy(title = title.trim().ifEmpty { it.title })) } }

    fun delete(id: String) {
        if (MusicPlayer.state.songId == id) MusicPlayer.stop()
        MusicStudio.cancel(id)
        audioOf(id).delete(); metaOf(id).delete()
        changed()
    }

    /** A title from the prompt: its first few words, capitalised. */
    fun titleFor(prompt: String): String = prompt.trim().split(Regex("[,.;:!?\\n]")).first().trim()
        .split(Regex("\\s+")).take(5).joinToString(" ").replaceFirstChar { it.uppercase() }.ifEmpty { "Untitled" }
}

/**
 * Makes songs with the active music model ([MusicModels.openActive]), one at a time.
 *
 * The WAV is written as the model composes -- window by window -- and [writtenFrames] says how much
 * of it exists, so [MusicPlayer] can start the song while the rest of it is still being made, the
 * way on-device music apps let a track be heard as it is generated.
 */
object MusicStudio {

    private const val TAG = "PrismMusic"

    data class Job(val songId: String, val progress: Float, val stage: String, val error: String? = null, val finished: Boolean = false)

    private val jobs = ConcurrentHashMap<String, Job>()
    private val written = ConcurrentHashMap<String, Long>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-musiccraft").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.forEach { runCatching { it() } }

    fun job(songId: String): Job? = jobs[songId]
    fun active(): Job? = jobs.values.firstOrNull { !it.finished }
    fun isMaking(songId: String): Boolean = jobs[songId]?.finished == false
    /** Frames of [songId] on disk so far, while it is being made; null once it is finished. */
    fun writtenFrames(songId: String): Long? = if (isMaking(songId)) written[songId] ?: 0L else null

    fun cancel(songId: String) { cancelled += songId }
    fun dismiss(songId: String) { jobs.remove(songId); changed() }

    /** Starts a song for [prompt] lasting [seconds]; returns it at once, before a note exists. */
    private val singing = ConcurrentHashMap<String, LyricsRequest>()

    /**
     * Starts a song for [prompt] lasting [seconds]; returns it at once, before a note exists. With
     * [lyrics], the instrumental is followed by its vocal: lyrics written (or taken as given), sung in
     * the chosen voice and mixed in.
     */
    fun create(prompt: String, seconds: Int, title: String? = null, lyrics: LyricsRequest? = null): Song {
        val name = MusicModels.activeName() ?: "Music model"
        val song = Song(
            id = "song-" + UUID.randomUUID().toString().take(12), title = title?.takeIf { it.isNotBlank() } ?: MusicLibrary.titleFor(prompt),
            prompt = prompt.trim(), seconds = seconds, model = name, createdAt = System.currentTimeMillis(), seed = System.nanoTime() and 0xFFFFFFFL,
        )
        MusicLibrary.save(song)
        lyrics?.let { singing[song.id] = it }
        jobs[song.id] = Job(song.id, 0f, "Waiting to start…")
        written[song.id] = 0
        changed()
        worker.execute { run(song) }
        return song
    }

    private fun run(start: Song) {
        var song = start
        val error = try {
            com.prism.core.ThermalPacer.job {
                update(song.id, 0.01f, "Loading ${song.model}…")
                // WILL IT FIT? Composing with a model larger than the memory the device can spare ends with
                // Android stopping Prism part-way through; it stops here instead and says why.
                MusicModels.find(MusicModels.activeKey())?.let { engine ->
                    val free = com.prism.core.PrismSustain.availableBytes()
                    if (free != null && engine.memoryBytes > free * 1.1) throw IllegalStateException(
                        "${engine.name} needs about ${engine.memoryBytes shr 20} MB of free memory and this device has ${free shr 20} MB. " +
                            "Close other apps, or choose a smaller music model (Stable Audio 3 Small or MusicGen Small).")
                }
                val model = MusicModels.openActive() ?: throw IllegalStateException(MusicModels.unavailableReason() ?: "The music model could not be opened.")
                model.use { m ->
                    song = song.copy(sampleRate = m.sampleRate, channels = m.channels, model = m.name)
                    MusicLibrary.save(song)
                    val seconds = song.seconds.coerceIn(1, m.maxSeconds)
                    StreamingWav(MusicLibrary.audioOf(song.id), m.sampleRate, m.channels).use { wav ->
                        m.compose(song.prompt, seconds.toFloat(), song.seed, { chunk ->
                            wav.write(chunk)
                            written[song.id] = wav.frames
                        }, { f, stage -> update(song.id, f, stage) }, { song.id !in cancelled })
                        song = song.copy(durationMs = wav.frames * 1000 / m.sampleRate)
                    }
                }
                singing.remove(song.id)?.let { request -> song = addVocal(song, request) }
            }
            MusicLibrary.save(song)
            null
        } catch (_: MusicCancelled) {
            "Stopped."
        } catch (oom: OutOfMemoryError) {
            "Ran out of memory. Close other apps or choose a smaller music model, and try again."
        } catch (t: Throwable) {
            PrismPlatform.log.error(TAG, "Could not make ${song.title}", t)
            t.message ?: t.javaClass.simpleName
        }
        cancelled -= song.id
        if (error != null && MusicLibrary.audioOf(song.id).length() <= 44) {
            // Nothing was made: the song is not kept, and the job reports why.
            MusicLibrary.audioOf(song.id).delete()
            runCatching { File(MusicLibrary.root(), "${song.id}.json").delete() }
        } else if (error != null) {
            val frames = (MusicLibrary.audioOf(song.id).length() - 44) / (2 * song.channels)
            MusicLibrary.save(song.copy(durationMs = frames * 1000 / song.sampleRate))
        }
        jobs[song.id] = Job(song.id, if (error == null) 1f else jobs[song.id]?.progress ?: 0f, if (error == null) "Done" else "Stopped", error, finished = true)
        written.remove(song.id)
        MusicLibrary.changed()
        changed()
    }

    /** The vocal: lyrics written, sung over the finished instrumental and mixed into its file. */
    private fun addVocal(start: Song, request: LyricsRequest): Song {
        var song = start
        val file = MusicLibrary.audioOf(song.id)
        val music = readWav(file, song.channels)
        val mono = FloatArray(music.size / song.channels) { f -> (0 until song.channels).sumOf { c -> music[f * song.channels + c].toDouble() }.toFloat() / song.channels }
        update(song.id, 0.96f, "Listening for the tempo and key…")
        val bpm = Vocals.tempo(mono, song.sampleRate)
        val key = Vocals.key(mono, song.sampleRate)
        val bar = 4 * 60f / bpm
        val lineCount = ((mono.size.toFloat() / song.sampleRate - 2 * bar) / (2 * bar)).toInt().coerceIn(1, 32)
        update(song.id, 0.965f, if (Vocals.canWriteLyrics()) "Writing the lyrics…" else "Reading your lyrics…")
        val lines = Vocals.lyrics(request, song.prompt, lineCount).take(lineCount)
        if (lines.isEmpty()) return song
        val female = request.clonedVoiceId?.let { id -> Vocals.clonedSingers().firstOrNull { it.id == id }?.female } ?: request.female
        val vocal = Vocals.sing(lines, Vocals.singerVoice(request), female, bpm, key, song.sampleRate, mono.size, { song.id !in cancelled },
            progress = { done, all -> update(song.id, 0.97f + 0.025f * done / all.coerceAtLeast(1), "Singing line ${minOf(done + 1, all)} of $all…") })
        val mixed = Vocals.mix(music, song.channels, vocal, song.sampleRate)
        StreamingWav(file, song.sampleRate, song.channels).use { it.write(mixed) }
        Vocals.log("Sang ${lines.size} lines at ${bpm.toInt()} BPM in key ${key.first}${if (key.second) "m" else ""}")
        // Kept as LRC -- each line with the time it is sung -- so the player can light the line being sung.
        song = song.copy(lyrics = lines.mapIndexed { i, line ->
            val at = ((2 * bar + i * 2 * bar) * 1000).toLong()
            "[%d:%05.2f] %s".format(java.util.Locale.ROOT, at / 60_000, (at % 60_000) / 1000.0, line)
        }.joinToString("\n"))
        return song
    }

    private fun readWav(file: File, channels: Int): FloatArray {
        val bytes = file.readBytes()
        val n = (bytes.size - 44) / 2
        return FloatArray(n - n % channels) { i -> ((bytes[44 + i * 2].toInt() and 0xFF) or (bytes[45 + i * 2].toInt() shl 8)).toShort() / 32768f }
    }

    private fun update(songId: String, fraction: Float, stage: String) {
        jobs[songId] = Job(songId, fraction.coerceIn(0f, 1f), stage)
        changed()
    }
}

/** A 16-bit WAV written as it is made, its header kept current so it plays at any moment. */
internal class StreamingWav(file: File, private val rate: Int, private val channels: Int) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0); write(ByteArray(44)) }
    var frames = 0L
        private set

    fun write(samples: FloatArray) {
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            // A soft knee above 0.9: the decoders overshoot full scale now and then, and a hard clip clicks.
            val x = samples[i]
            val y = if (abs(x) <= 0.9f) x else (0.9f + 0.1f * tanh((abs(x) - 0.9f) / 0.1f)) * if (x < 0) -1 else 1
            val v = (y * 32767f).toInt().coerceIn(-32768, 32767)
            bytes[i * 2] = (v and 0xFF).toByte(); bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        raf.seek(raf.length()); raf.write(bytes)
        frames += samples.size / channels
        header()
    }

    private fun header() {
        val data = frames * channels * 2
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt((36 + data).toInt()); h.put("WAVEfmt ".toByteArray()); h.putInt(16); h.putShort(1)
        h.putShort(channels.toShort()); h.putInt(rate); h.putInt(rate * channels * 2); h.putShort((channels * 2).toShort()); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(data.toInt())
        raf.seek(0); raf.write(h.array())
    }

    override fun close() { header(); raf.close() }
}

/**
 * Plays one song at a time: a finished one from its WAV, or one still being made, following the
 * file as the studio writes it -- waiting ("buffering") at the edge of what exists until the next
 * part arrives, so a song can be heard while it is composed.
 */
object MusicPlayer {

    /** Opens the platform's line for [sampleRate] and [channels]. Installed at startup by each platform. */
    @Volatile var openLine: ((sampleRate: Int, channels: Int) -> PcmLine?)? = null

    data class State(val songId: String? = null, val playing: Boolean = false, val positionMs: Long = 0, val durationMs: Long = 0,
                     val buffering: Boolean = false, val error: String? = null)

    @Volatile var state = State()
        private set
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()
    fun addListener(l: (State) -> Unit) { listeners += l }
    fun removeListener(l: (State) -> Unit) { listeners -= l }
    private fun publish(s: State) { state = s; listeners.forEach { runCatching { it(s) } } }

    @Volatile private var generation = 0
    @Volatile private var paused = false
    @Volatile private var seek = -1L
    private val lock = Object()

    fun play(songId: String) {
        if (state.songId == songId && state.durationMs >= 0 && !finishedAtEnd()) { if (state.playing || state.buffering) pause() else resume(); return }
        stop()
        val song = MusicLibrary.find(songId) ?: return publish(State(songId, error = "That song is gone."))
        val opener = openLine ?: return publish(State(songId, error = "This build has no audio output for music."))
        val mine = ++generation
        paused = false
        seek = 0
        Thread({ loop(mine, song, opener) }, "prism-music-play").apply { isDaemon = true; start() }
    }

    private fun finishedAtEnd() = !state.playing && !state.buffering && state.positionMs >= state.durationMs - 50 && state.durationMs > 0

    fun pause() { paused = true; publish(state.copy(playing = false)) }
    fun resume() { synchronized(lock) { paused = false; lock.notifyAll() }; publish(state.copy(playing = true)) }
    fun seekTo(ms: Long) { seek = ms.coerceAtLeast(0); publish(state.copy(positionMs = ms.coerceAtLeast(0))) }
    fun stop() {
        generation++
        synchronized(lock) { paused = false; lock.notifyAll() }
        if (state.songId != null) publish(State())
    }

    private fun loop(mine: Int, song: Song, opener: (Int, Int) -> PcmLine?) {
        val line = opener(song.sampleRate, song.channels) ?: return publish(State(song.id, error = "The audio output could not be opened."))
        val frameBytes = 2 * song.channels
        val file = MusicLibrary.audioOf(song.id)
        var position = 0L // frames
        val chunk = song.sampleRate / 10
        val shorts = ShortArray(chunk * song.channels)
        val bytes = ByteArray(chunk * frameBytes)
        try {
            while (mine == generation) {
                synchronized(lock) { while (paused && mine == generation) lock.wait(250) }
                if (mine != generation) break
                if (seek >= 0) { position = seek * song.sampleRate / 1000; seek = -1; line.flush() }
                val making = MusicStudio.writtenFrames(song.id)
                val available = making ?: ((file.length() - 44).coerceAtLeast(0) / frameBytes)
                val total = MusicLibrary.find(song.id)?.durationMs?.takeIf { making == null && it > 0 } ?: (available * 1000 / song.sampleRate)
                if (position >= available) {
                    if (making == null) { publish(State(song.id, false, total, total)); break }
                    // At the edge of what exists: wait for the studio to write the next part.
                    publish(State(song.id, playing = false, positionMs = position * 1000 / song.sampleRate, durationMs = total, buffering = true))
                    Thread.sleep(150)
                    continue
                }
                val n = minOf(chunk.toLong(), available - position).toInt()
                RandomAccessFile(file, "r").use { raf -> raf.seek(44 + position * frameBytes); raf.readFully(bytes, 0, n * frameBytes) }
                for (i in 0 until n * song.channels) shorts[i] = ((bytes[i * 2].toInt() and 0xFF) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
                line.write(shorts, n * song.channels)
                position += n
                publish(State(song.id, playing = true, positionMs = position * 1000 / song.sampleRate, durationMs = total))
            }
        } catch (t: Throwable) {
            PrismPlatform.log.warn("PrismMusic", "Playback stopped: ${t.message}")
        } finally {
            line.close()
        }
    }
}
