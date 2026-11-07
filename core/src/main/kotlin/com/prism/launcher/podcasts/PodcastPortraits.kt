package com.prism.launcher.podcasts

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import com.prism.launcher.characters.CharacterStore
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The talking portrait: the host who is speaking, shown in place of the cover, with their lips moving
 * to the words, their eyes blinking and their chest and shoulders rising with each breath.
 *
 * ## How a still picture talks
 *
 * The portrait is drawn as a mesh -- a grid of triangles laid over the picture -- and every frame the
 * points of the grid near the mouth, the eyelids and the chest are moved a little. The picture bends
 * with them: the lower lip and jaw drop to open the mouth, the lip corners draw in for a rounded "oo",
 * the skin above each eye slides down over it for a blink, and everything below the chin lifts as the
 * chest fills. A dark mouth interior is drawn into the gap the lips leave. Each platform only has to
 * draw a textured mesh, which both do on the GPU ([mesh] gives the points; Android draws them with
 * `drawBitmapMesh`, the desktop with Skia's `drawVertices`).
 *
 * ## Where the movement comes from
 *
 *  - **Lips** from the episode's own audio: loudness opens the mouth, and how much of the voice's energy
 *    sits low in the spectrum says how rounded it is (an "oo" or "oh" carries its second formant low; an
 *    "ee" or "ah" high). Analysed once, 50 frames a second, into a small file beside the episode.
 *  - **Breathing** from the pauses: the chest rises through each pause long enough to breathe in --
 *    where the breathing setting puts an audible inhale -- and settles as speech resumes; idle, it
 *    breathes slowly on its own.
 *  - **Blinks** every three to five seconds, a little irregularly, and more often at the ends of lines,
 *    where people actually blink.
 *  - **Who** from the transcript: each line knows its speaker and when it starts.
 */
object PodcastPortraits {

    private const val TAG = "Podcasts"

    // ── The face ────────────────────────────────────────────────────────

    /**
     * Where the moving parts of one portrait are, as fractions of its width and height.
     * [chest] and [shoulders] say whether the picture shows them -- a head-only crop has nothing to breathe with.
     */
    data class FaceRig(
        val leftEyeX: Float, val leftEyeY: Float,
        val rightEyeX: Float, val rightEyeY: Float,
        val mouthX: Float, val mouthY: Float, val mouthWidth: Float,
        val chinY: Float,
        val shoulders: Boolean,
        val chest: Boolean,
        /** True when a person placed the points; automatic detection never overwrites them. */
        val manual: Boolean = false,
    ) {
        val eyeDistance: Float get() = sqrt((rightEyeX - leftEyeX) * (rightEyeX - leftEyeX) + (rightEyeY - leftEyeY) * (rightEyeY - leftEyeY))

        fun toJson(): JSONObject = JSONObject().apply {
            put("lx", leftEyeX.toDouble()); put("ly", leftEyeY.toDouble()); put("rx", rightEyeX.toDouble()); put("ry", rightEyeY.toDouble())
            put("mx", mouthX.toDouble()); put("my", mouthY.toDouble()); put("mw", mouthWidth.toDouble()); put("cy", chinY.toDouble())
            put("shoulders", shoulders); put("chest", chest); put("manual", manual)
        }

        companion object {
            fun from(o: JSONObject) = FaceRig(
                o.optDouble("lx").toFloat(), o.optDouble("ly").toFloat(), o.optDouble("rx").toFloat(), o.optDouble("ry").toFloat(),
                o.optDouble("mx").toFloat(), o.optDouble("my").toFloat(), o.optDouble("mw").toFloat(), o.optDouble("cy").toFloat(),
                o.optBoolean("shoulders"), o.optBoolean("chest"), o.optBoolean("manual"),
            )

            /**
             * A full rig from the two eyes alone, by the proportions of a face: the mouth about 1.1
             * eye-distances below the eyes, as wide as 0.85 of that distance, the chin 1.65 below. What the
             * picture shows below the chin decides whether there is a chest and shoulders to animate.
             */
            fun fromEyes(lx: Float, ly: Float, rx: Float, ry: Float, aspect: Float = 1f): FaceRig {
                val cx = (lx + rx) / 2
                val cy = (ly + ry) / 2
                val d = sqrt((rx - lx) * (rx - lx) + ((ry - ly) / aspect) * ((ry - ly) / aspect))
                val mouthY = cy + 1.1f * d * aspect
                val chinY = cy + 1.65f * d * aspect
                return FaceRig(
                    lx, ly, rx, ry, cx, mouthY.coerceAtMost(0.97f), 0.85f * d, chinY.coerceAtMost(0.99f),
                    shoulders = chinY + 0.12f < 1f, chest = chinY + 0.22f < 1f,
                )
            }
        }
    }

    /**
     * Finds the eyes on platforms with a face detector. Android installs its built-in one at startup;
     * where it is absent or finds nothing, [findEyes] -- a portable search -- is used instead.
     */
    @Volatile var detector: ((PrismImage) -> FaceRig?)? = null

    /** The rig for [image]: the platform detector's, else the portable search's, else a centred guess. */
    fun detect(image: PrismImage): FaceRig =
        runCatching { detector?.invoke(image) }.getOrNull()
            ?: findEyes(image)
            ?: FaceRig.fromEyes(0.40f, 0.40f, 0.60f, 0.40f, image.width.toFloat() / image.height)

    /**
     * A portable eye search for when no detector is available: on a small greyscale copy, the pair of
     * dark, level, symmetric spots with lighter skin between and above them that scores best. Good on
     * front-facing photos and most illustrations; anything it misreads can be corrected by hand.
     */
    internal fun findEyes(image: PrismImage): FaceRig? {
        val size = 96
        val small = image.scaledTo(size, size)
        val g = FloatArray(size * size) { i ->
            val p = small.pixels[i]
            (0.299f * PrismImage.red(p) + 0.587f * PrismImage.green(p) + 0.114f * PrismImage.blue(p)) / 255f
        }
        // Box-blurred darkness, so an eye is a soft dark spot rather than a few pixels of pupil.
        fun at(x: Int, y: Int, r: Int): Float {
            var s = 0f; var n = 0
            for (yy in max(0, y - r)..min(size - 1, y + r)) for (xx in max(0, x - r)..min(size - 1, x + r)) { s += g[yy * size + xx]; n++ }
            return if (n == 0) 1f else s / n
        }
        var best = Float.NEGATIVE_INFINITY
        var found: FaceRig? = null
        for (d in 12..38 step 2) {
            val r = max(2, d / 6)
            for (cy in (size * 0.18).toInt()..(size * 0.6).toInt() step 2) for (cx in (size * 0.3).toInt()..(size * 0.7).toInt() step 2) {
                val lx = cx - d / 2; val rx = cx + d / 2
                if (lx < r || rx >= size - r) continue
                val left = at(lx, cy, r); val right = at(rx, cy, r)
                val bridge = at(cx, cy, r)
                val brow = (at(lx, cy - d / 3, r) + at(rx, cy - d / 3, r)) / 2
                val cheek = (at(lx, cy + d / 2, r) + at(rx, cy + d / 2, r)) / 2
                val score = (bridge - (left + right) / 2) * 2 + (brow - (left + right) / 2) + (cheek - (left + right) / 2) -
                    abs(left - right) * 2 - abs(cx - size / 2f) / size * 0.4f
                if (score > best) {
                    best = score
                    found = FaceRig.fromEyes(lx / size.toFloat(), cy / size.toFloat(), rx / size.toFloat(), cy / size.toFloat(),
                        image.width.toFloat() / image.height)
                }
            }
        }
        return if (best > 0.08f) found else null
    }

    // ── Portraits of a show's cast ──────────────────────────────────────

    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
    fun castImage(podcastId: String, member: CastMember): File = File(File(PodcastStore.dirOf(podcastId), "cast"), safe(member.name) + ".png")
    fun castRig(podcastId: String, member: CastMember): File = File(File(PodcastStore.dirOf(podcastId), "cast"), safe(member.name) + ".json")

    /**
     * [member]'s portrait for this show, copied in from their Messages character when the show has none
     * yet -- copied, so it travels to trusted devices with the show and survives the character being
     * edited or deleted. Null for a host with no picture.
     */
    fun portrait(podcastId: String, member: CastMember): File? {
        val file = castImage(podcastId, member)
        if (file.isFile) return file
        val source = member.characterId?.let { CharacterStore.find(it) }?.imagePath?.let(::File)?.takeIf { it.isFile } ?: return null
        return runCatching {
            val image = PrismPlatform.images.decode(source, 768) ?: return null
            file.parentFile?.mkdirs()
            if (PrismPlatform.images.encodePng(image, file)) file else null
        }.getOrNull()
    }

    /** The face rig for [member]'s portrait: saved, or detected once and saved. */
    fun rig(podcastId: String, member: CastMember): FaceRig? {
        val file = castRig(podcastId, member)
        runCatching { return FaceRig.from(JSONObject(file.readText())) }
        val image = portrait(podcastId, member)?.let { PrismPlatform.images.decode(it, 512) } ?: return null
        val rig = detect(image)
        runCatching { file.parentFile?.mkdirs(); file.writeText(rig.toJson().toString()) }
        return rig
    }

    fun saveRig(podcastId: String, member: CastMember, rig: FaceRig) {
        runCatching { castRig(podcastId, member).apply { parentFile?.mkdirs() }.writeText(rig.copy(manual = true).toJson().toString()) }
        PodcastStore.find(podcastId)?.let { PodcastStore.save(it.copy(updatedAt = System.currentTimeMillis())) }
    }

    // ── The motion track ────────────────────────────────────────────────

    const val FRAME_MS = 20

    /** Mouth openness, lip rounding and breath, 0..1 each, one frame per [FRAME_MS]. */
    class Track(val open: ByteArray, val round: ByteArray, val breath: ByteArray) {
        val frames: Int get() = open.size
        private fun value(a: ByteArray, i: Int) = (a[i.coerceIn(0, a.size - 1)].toInt() and 0xFF) / 255f
        fun open(ms: Long) = if (frames == 0) 0f else value(open, (ms / FRAME_MS).toInt())
        fun round(ms: Long) = if (frames == 0) 0f else value(round, (ms / FRAME_MS).toInt())
        fun breath(ms: Long) = if (frames == 0) 0f else value(breath, (ms / FRAME_MS).toInt())
    }

    private fun trackFile(podcastId: String, episodeId: String) =
        File(File(PodcastStore.dirOf(podcastId), "episodes"), episodeId.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".lips")

    /** The episode's motion track: read from disk, or analysed from its audio once and saved. */
    fun track(podcastId: String, episodeId: String): Track? {
        val file = trackFile(podcastId, episodeId)
        if (file.isFile) runCatching {
            val bytes = file.readBytes()
            if (bytes.size > 8 && String(bytes, 0, 4, Charsets.US_ASCII) == "LIPS") {
                val n = (bytes.size - 8) / 3
                return Track(bytes.copyOfRange(8, 8 + n), bytes.copyOfRange(8 + n, 8 + 2 * n), bytes.copyOfRange(8 + 2 * n, 8 + 3 * n))
            }
        }
        val audio = PodcastStore.audioOf(podcastId, episodeId).takeIf { it.isFile } ?: return null
        val track = runCatching { analyse(audio) }.onFailure {
            PodcastDiagnostics.record("exception", podcastId, "portrait", "Could not analyse the episode for lip sync", it)
        }.getOrNull() ?: return null
        runCatching {
            file.writeBytes("LIPS".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, FRAME_MS.toByte(), 0, 0) + track.open + track.round + track.breath)
        }
        return track
    }

    /**
     * The track for a sixteen-bit mono WAV, read in one pass without holding the episode in memory.
     *
     * Openness follows loudness on a decibel scale, eased in and out the way a jaw moves (it cannot snap
     * shut between two syllables). Rounding is the share of energy below about 900 Hz while voiced.
     * A breath is the last 600 ms of any pause of 250 ms or more, rising then falling.
     */
    internal fun analyse(wav: File): Track {
        RandomAccessFile(wav, "r").use { raf ->
            val (start, length, rate) = wavLayout(raf)
            val frameSamples = rate * FRAME_MS / 1000
            val frames = (length / 2 / frameSamples).toInt().coerceAtLeast(0)
            val open = ByteArray(frames)
            val round = ByteArray(frames)
            val loud = BooleanArray(frames)
            val buffer = ByteArray(frameSamples * 2)
            val a = exp(-2 * PI * 900.0 / rate)
            var low = 0.0
            var smooth = 0f
            raf.seek(start)
            for (f in 0 until frames) {
                raf.readFully(buffer)
                var energy = 0.0
                var lowEnergy = 0.0
                for (i in 0 until frameSamples) {
                    val x = ((buffer[i * 2].toInt() and 0xFF) or (buffer[i * 2 + 1].toInt() shl 8)).toShort() / 32768.0
                    low = (1 - a) * x + a * low
                    energy += x * x
                    lowEnergy += low * low
                }
                val rms = sqrt(energy / frameSamples)
                val db = 20 * log10(rms + 1e-9)
                val target = ((db + 42) / 26).toFloat().coerceIn(0f, 1f)
                // A jaw opens faster than it closes.
                smooth += (target - smooth) * (if (target > smooth) 0.55f else 0.3f)
                open[f] = (smooth * 255).toInt().toByte()
                val share = if (energy > 1e-9) lowEnergy / energy else 0.0
                round[f] = if (target > 0.15f) (((share - 0.55) / 0.35).coerceIn(0.0, 1.0) * 255).toInt().toByte() else 0
                loud[f] = db > -45
            }
            val breath = ByteArray(frames)
            var f = 0
            while (f < frames) {
                if (loud[f]) { f++; continue }
                var end = f
                while (end < frames && !loud[end]) end++
                val gap = end - f
                if (gap * FRAME_MS >= 250 && end < frames) {
                    val span = min(gap, 600 / FRAME_MS)
                    for (k in 0 until span) {
                        val t = k.toFloat() / span
                        breath[end - span + k] = (sin(PI * t).toFloat() * 255).toInt().toByte()
                    }
                }
                f = end
            }
            return Track(open, round, breath)
        }
    }

    private fun wavLayout(raf: RandomAccessFile): Triple<Long, Long, Int> {
        var at = 12L
        var rate = PodcastProducer.SAMPLE_RATE
        while (at + 8 <= raf.length()) {
            raf.seek(at)
            val id = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.US_ASCII)
            val size = Integer.reverseBytes(raf.readInt()).toLong() and 0xFFFFFFFFL
            if (id == "fmt ") { raf.seek(at + 12); rate = Integer.reverseBytes(raf.readInt()) }
            if (id == "data") return Triple(at + 8, min(size, raf.length() - at - 8), rate)
            at += 8 + size + (size and 1)
        }
        return Triple(44L, max(0, raf.length() - 44), rate)
    }

    // ── A moment of the performance ─────────────────────────────────────

    /** How the face is at one moment: mouth, lip rounding, eyelids and breath, 0..1 each. */
    data class Pose(val open: Float, val round: Float, val blink: Float, val breath: Float)

    /**
     * The pose at [ms] into an episode, or -- with no [track] -- an idle pose: blinking and breathing
     * slowly while someone else speaks or nothing is playing.
     */
    fun pose(track: Track?, ms: Long, speaking: Boolean, seed: Int, lineEnds: List<Long> = emptyList()): Pose {
        val open = if (speaking && track != null) track.open(ms) else 0f
        val round = if (speaking && track != null) track.round(ms) else 0f
        val idle = (sin(2 * PI * ms / 4200.0) * 0.5 + 0.5).toFloat() * 0.6f
        val breath = if (speaking && track != null) max(track.breath(ms), idle * 0.25f) else idle
        return Pose(open, round, blink(ms, seed, lineEnds), breath)
    }

    /**
     * Eyelid closure at [ms]: a blink every 2.8-5 s at pseudo-random times fixed by [seed] (so two hosts
     * do not blink in step), plus one 150 ms after the end of each line. Each blink closes in 70 ms and
     * opens in 120 ms, like a real one.
     */
    fun blink(ms: Long, seed: Int, lineEnds: List<Long> = emptyList()): Float {
        fun shape(since: Long): Float = when {
            since < 0 -> 0f
            since < 70 -> since / 70f
            since < 190 -> 1f - (since - 70) / 120f
            else -> 0f
        }
        var best = 0f
        val period = 2_800 + (abs(seed) % 2_200)
        val cycle = ms / period
        for (c in cycle - 1..cycle) {
            val jitter = ((c * 7919 + seed * 31) % 1_000 + 1_000) % 1_000
            best = max(best, shape(ms - (c * period + jitter)))
        }
        lineEnds.forEach { end -> best = max(best, shape(ms - end - 150)) }
        return best
    }

    // ── The mesh ────────────────────────────────────────────────────────

    /**
     * The grid points for [rig] in [pose], as x,y pairs in pixels of a [width] x [height] image, row by
     * row, [cols] + 1 by [rows] + 1. Each point moves by how close it is to the mouth, an eye or the chest.
     */
    fun mesh(rig: FaceRig, pose: Pose, width: Float, height: Float, cols: Int = 28, rows: Int = 28): FloatArray {
        val out = FloatArray((cols + 1) * (rows + 1) * 2)
        val d = rig.eyeDistance * width
        val mx = rig.mouthX * width
        val my = rig.mouthY * height
        val mw = rig.mouthWidth * width
        val chin = rig.chinY * height
        val drop = pose.open * mw * 0.32f
        var k = 0
        for (r in 0..rows) for (c in 0..cols) {
            var x = c * width / cols
            var y = r * height / rows
            val ox = x; val oy = y
            // Mouth: below the lip line the lower lip and jaw drop; above it the upper lip lifts a little.
            val nx = (ox - mx) / (mw * 0.9f)
            val ny = (oy - my) / (mw * 0.9f)
            if (abs(nx) < 1.6f) {
                val across = falloff(nx / 1.6f)
                if (oy >= my && oy <= chin + d * 0.25f) {
                    val down = if (oy <= my + mw * 0.15f) (oy - my) / (mw * 0.15f) else 1f
                    val fade = 1f - ((oy - my) / (chin + d * 0.25f - my)).coerceIn(0f, 1f) * 0.65f
                    y += drop * across * down.coerceIn(0f, 1f) * fade
                } else if (oy < my && oy > my - mw * 0.35f) {
                    y -= drop * 0.18f * across * falloff(ny / 0.4f)
                }
                // Rounding: the corners draw in towards the middle.
                if (abs(ny) < 0.6f) x -= (ox - mx) * 0.28f * pose.round * falloff(ny / 0.6f) * falloff((abs(nx) - 0.5f).coerceAtLeast(0f))
            }
            // Eyelids: the skin above each eye slides down over it.
            for ((ex, ey) in listOf(rig.leftEyeX * width to rig.leftEyeY * height, rig.rightEyeX * width to rig.rightEyeY * height)) {
                val rx = (ox - ex) / (d * 0.32f)
                val ry = (oy - ey) / (d * 0.22f)
                if (abs(rx) < 1.3f && ry > -1.6f && ry < 0.25f) {
                    y += pose.blink * d * 0.16f * falloff(rx / 1.3f) * (if (ry < 0) falloff(-ry / 1.6f) else 1f)
                }
            }
            // Breathing: below the chin everything lifts, most at the shoulders and chest; the head a touch.
            if (rig.chest || rig.shoulders) {
                val below = ((oy - chin) / (height - chin + 1f)).coerceIn(0f, 1f)
                val lift = pose.breath * height * 0.012f
                if (oy > chin) y -= lift * (0.5f + 0.5f * below)
                else y -= lift * 0.35f * (oy / chin)
                // Shoulders widen very slightly as they rise.
                if (rig.shoulders && oy > chin) x += (ox - width / 2) * 0.006f * pose.breath * below
            }
            out[k++] = x
            out[k++] = y
        }
        return out
    }

    /** The open mouth's interior: centre x, centre y, width and height in pixels, or null when shut. */
    fun mouthInterior(rig: FaceRig, pose: Pose, width: Float, height: Float): FloatArray? {
        if (pose.open < 0.06f) return null
        val mw = rig.mouthWidth * width
        val gap = pose.open * mw * 0.32f
        return floatArrayOf(
            rig.mouthX * width,
            rig.mouthY * height + gap * 0.45f,
            mw * 0.62f * (1f - 0.35f * pose.round),
            gap * 0.85f,
        )
    }

    private fun falloff(t: Float): Float {
        val a = abs(t)
        if (a >= 1f) return 0f
        val s = 1f - a * a
        return s * s
    }

    /**
     * Who is speaking at [ms] in an episode, by the transcript, and when each line ends (for the blink
     * at the end of a line). Null speaker before the first line and in the closing chime.
     */
    fun speakerAt(lines: List<ScriptLine>, ms: Long, durationMs: Long): String? {
        if (lines.isEmpty()) return null
        val index = lines.indexOfLast { it.startMs <= ms }
        if (index < 0) return null
        val end = lines.getOrNull(index + 1)?.startMs ?: durationMs
        return if (ms < end) lines[index].speaker else null
    }
}
