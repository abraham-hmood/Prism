package com.prism.launcher.podcasts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.ViewOutlineProvider
import com.prism.core.PrismImage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * A podcast's talking portrait: the host speaking right now, lips, eyelids and chest moving.
 *
 * The motion is computed in [PodcastPortraits]; this view only draws it -- the portrait as a textured
 * mesh with [Canvas.drawBitmapMesh], which the GPU does -- and decides who to show. While the show is
 * playing that is whoever the transcript says is talking; otherwise the first host, idling (blinking
 * and breathing). With [animate] false it draws one still frame and stops, which is what a grid of
 * shows uses for everything but the one that is playing.
 */
class PortraitView(context: Context, private val podcastId: String, private val radius: Float) : View(context) {

    var animate: Boolean = true
        set(value) { field = value; if (value) postInvalidateOnAnimation() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val mouthPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val teethPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 236, 232, 226) }
    private val cols = 28
    private val rows = 28
    private var track: PodcastPortraits.Track? = null
    private var trackFor: String? = null
    private var lines: List<ScriptLine> = emptyList()
    /** When each speaker's lines end, worked out once per episode: a blink follows the end of a line. */
    private var endsBySpeaker: Map<String, List<Long>> = emptyMap()
    private val startedAt = System.currentTimeMillis()

    /** The full face (landmarks, rig, feature sheet) when one was found, with its two bitmaps. */
    private class Live(val kit: com.prism.launcher.podcasts.portrait.PortraitKit, val portrait: Bitmap, val sheet: Bitmap) {
        val shaders = arrayOf(android.graphics.BitmapShader(portrait, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP),
            android.graphics.BitmapShader(sheet, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
    }
    private val livePaints = arrayOf(Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    private var lipTrack: com.prism.launcher.podcasts.portrait.LipSync.Track? = null

    init {
        // drawVertices with a texture needs software layers before Android 10.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) setLayerType(LAYER_TYPE_SOFTWARE, null)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
        clipToOutline = true
        setBackgroundColor(Color.rgb(28, 28, 32))
    }

    private val clock = com.prism.launcher.podcasts.portrait.PortraitClock()

    /** The host to draw and their rig, and whether they are speaking at this moment. */
    private fun current(): Triple<CastMember?, Long, Boolean> {
        val show = PodcastStore.find(podcastId) ?: return Triple(null, 0, false)
        val state = PodcastPlayer.state
        if (state.podcastId == podcastId && state.episodeId != null) {
            val episode: String = state.episodeId ?: return Triple(show.cast.firstOrNull(), 0, false)
            if (trackFor != episode) {
                trackFor = episode
                track = null
                lines = emptyList()
                lipTrack = null
                loader.execute {
                    val lip = com.prism.launcher.podcasts.portrait.PortraitKits.lipTrack(podcastId, episode)
                    post { if (trackFor == episode) lipTrack = lip }
                    val loaded = PodcastPortraits.track(podcastId, episode)
                    val transcript = PodcastStore.transcript(podcastId, episode).first
                    val ends = transcript.mapIndexed { i, l -> l.speaker to (transcript.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE) }
                        .groupBy({ it.first }, { it.second })
                    post { if (trackFor == episode) { track = loaded; lines = transcript; endsBySpeaker = ends; invalidate() } }
                }
            }
            // A smooth clock between the player's reports (a few a second), so every frame moves.
            val ms = clock.time(state.positionMs, state.playing)
            val speaker = PodcastPortraits.speakerAt(lines, ms, state.durationMs)
            val member = show.cast.firstOrNull { it.name == speaker } ?: show.cast.firstOrNull()
            return Triple(member, ms, speaker != null && state.playing)
        }
        return Triple(show.cast.firstOrNull(), System.currentTimeMillis() - startedAt, false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val (member, ms, speaking) = runCatching { current() }.getOrElse { Triple(null, 0L, false) }
        // THE FULL FACE when its kit is built (landmarks, eyelids, mouth, teeth, tongue); the simple
        // warp below only until then, or for a portrait with no face the landmark model can find.
        val live = member?.let { live(it) }
        if (member != null && live != null) {
            drawLive(canvas, live, member, ms, speaking)
            if (animate && isShown) postInvalidateOnAnimation()
            return
        }
        val face = member?.let { face(it) }
        if (face == null) {
            drawInitial(canvas, member?.name ?: "?")
        } else {
            val (bitmap, rig) = face
            // The portrait fills the view, cropped to its centre like a cover.
            val scale = maxOf(width / bitmap.width.toFloat(), height / bitmap.height.toFloat())
            canvas.save()
            canvas.translate((width - bitmap.width * scale) / 2, (height - bitmap.height * scale) / 2)
            canvas.scale(scale, scale)
            val seed = member.name.hashCode()
            // Only the line ends near now matter to a blink.
            val ends = if (speaking) endsBySpeaker[member.name].orEmpty().filter { it in (ms - 400)..ms } else emptyList()
            val pose = PodcastPortraits.pose(track, ms, speaking, seed, ends)
            val w = bitmap.width.toFloat()
            val h = bitmap.height.toFloat()
            // The mouth interior first, then the face over it: the lips part to reveal it.
            PodcastPortraits.mouthInterior(rig, pose, w, h)?.let { (cx, cy, mw, mh) ->
                mouthPaint.shader = RadialGradient(cx, cy, maxOf(mw, mh) / 2, Color.rgb(70, 18, 22), Color.rgb(20, 4, 6), Shader.TileMode.CLAMP)
                canvas.drawOval(RectF(cx - mw / 2, cy - mh / 2, cx + mw / 2, cy + mh / 2), mouthPaint)
                canvas.drawRect(RectF(cx - mw * 0.32f, cy - mh / 2, cx + mw * 0.32f, cy - mh / 2 + mh * 0.22f), teethPaint)
            }
            val mesh = PodcastPortraits.mesh(rig, pose, w, h, cols, rows)
            canvas.drawBitmapMesh(bitmap, cols, rows, mesh, 0, null, 0, paint)
            canvas.restore()
        }
        if (animate && isShown) postInvalidateOnAnimation()
    }

    /** The full face: every mesh of [PortraitRig.frame], each a textured triangle mesh on the GPU. */
    private fun drawLive(canvas: Canvas, live: Live, member: CastMember, ms: Long, speaking: Boolean) {
        val kit = live.kit
        val scale = maxOf(width / kit.image.width.toFloat(), height / kit.image.height.toFloat())
        canvas.save()
        canvas.translate((width - kit.image.width * scale) / 2, (height - kit.image.height * scale) / 2)
        canvas.scale(scale, scale)
        val emotion = if (speaking) lines.lastOrNull { it.startMs <= ms }?.emotion.orEmpty() else ""
        val expression = com.prism.launcher.podcasts.portrait.Performance.expression(lipTrack, ms, clock.talking(speaking), member.name.hashCode(), emotion)
        for (mesh in kit.rig.frame(expression, kit.sheet)) {
            val paint = livePaints[mesh.texture]
            if (paint.shader !== live.shaders[mesh.texture]) paint.shader = live.shaders[mesh.texture]
            paint.alpha = (mesh.alpha * 255).toInt().coerceIn(0, 255)
            val indices = ShortArray(mesh.indices.size) { mesh.indices[it].toShort() }
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, mesh.positions.size, mesh.positions, 0, mesh.texCoords, 0,
                null, 0, indices, 0, indices.size, paint)
        }
        canvas.restore()
    }

    /** The full face, built off the UI thread the first time; null until then, or when no face is found. */
    private fun live(member: CastMember): Live? {
        val key = "$podcastId/${member.name}"
        lives[key]?.let { return it }
        if (key in noFace) return null
        if (livePending.add(key)) loader.execute {
            val kit = com.prism.launcher.podcasts.portrait.PortraitKits.get(podcastId, member)
            if (kit == null) {
                // No face found stays found-nothing; a missing landmark model is tried again later.
                if (com.prism.launcher.podcasts.portrait.FaceMesh.modelFile().isFile) noFace += key
                livePending.remove(key)
            } else {
                val portrait = Bitmap.createBitmap(kit.image.pixels, kit.image.width, kit.image.height, Bitmap.Config.ARGB_8888)
                val sheet = Bitmap.createBitmap(kit.sheet.image.pixels, kit.sheet.image.width, kit.sheet.image.height, Bitmap.Config.ARGB_8888)
                lives[key] = Live(kit, portrait, sheet)
            }
            post { invalidate() }
        }
        return null
    }

    private fun drawInitial(canvas: Canvas, name: String) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(160, 160, 170); textSize = height * 0.4f; textAlign = Paint.Align.CENTER }
        canvas.drawText(name.take(1).uppercase(), width / 2f, height / 2f - (p.ascent() + p.descent()) / 2, p)
    }

    /** The decoded portrait and its rig, loaded off the UI thread the first time and cached. */
    private fun face(member: CastMember): Pair<Bitmap, PodcastPortraits.FaceRig>? {
        val key = "$podcastId/${member.name}"
        faces[key]?.let { return it }
        if (pending.add(key)) loader.execute {
            val file = PodcastPortraits.portrait(podcastId, member)
            val rig = PodcastPortraits.rig(podcastId, member)
            val bitmap = file?.let { BitmapFactory.decodeFile(it.path, BitmapFactory.Options().apply { inSampleSize = 1 }) }
            if (bitmap != null && rig != null) faces[key] = bitmap to rig
            post { invalidate() }
        }
        return null
    }

    companion object {
        private val faces = ConcurrentHashMap<String, Pair<Bitmap, PodcastPortraits.FaceRig>>()
        private val lives = ConcurrentHashMap<String, Live>()
        private val livePending = ConcurrentHashMap.newKeySet<String>()
        private val noFace = ConcurrentHashMap.newKeySet<String>()
        private val pending = ConcurrentHashMap.newKeySet<String>()
        private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-portraits").apply { isDaemon = true } }

        /** Forgets a cached face, after its points were adjusted. */
        fun forget(podcastId: String, name: String) {
            faces.remove("$podcastId/$name")
            pending.remove("$podcastId/$name")
            lives.remove("$podcastId/$name"); livePending.remove("$podcastId/$name"); noFace.remove("$podcastId/$name")
            com.prism.launcher.podcasts.portrait.PortraitKits.forget(podcastId, name)
        }

        /**
         * Android's own face detector, for [PodcastPortraits.detector]: it finds the eyes (their
         * midpoint and distance), and the rest of the rig follows from a face's proportions.
         */
        fun install() {
            PodcastPortraits.detector = detector@{ image: PrismImage ->
                val scale = minOf(1f, 512f / maxOf(image.width, image.height))
                var w = (image.width * scale).toInt()
                if (w % 2 == 1) w--
                val h = (image.height * scale).toInt()
                if (w < 32 || h < 32) return@detector null
                val source = Bitmap.createBitmap(image.pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
                val small = Bitmap.createScaledBitmap(source, w, h, true).copy(Bitmap.Config.RGB_565, false)
                val faces = arrayOfNulls<android.media.FaceDetector.Face>(1)
                val found = android.media.FaceDetector(w, h, 1).findFaces(small, faces)
                if (found < 1) return@detector null
                val face = faces[0] ?: return@detector null
                if (face.confidence() < 0.3f) return@detector null
                val mid = android.graphics.PointF()
                face.getMidPoint(mid)
                val half = face.eyesDistance() / 2
                PodcastPortraits.FaceRig.fromEyes(
                    (mid.x - half) / w, mid.y / h, (mid.x + half) / w, mid.y / h, w.toFloat() / h,
                )
            }
        }
    }
}
