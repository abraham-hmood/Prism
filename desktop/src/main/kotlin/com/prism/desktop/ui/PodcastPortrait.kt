package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.core.PrismPlatform
import com.prism.launcher.podcasts.CastMember
import com.prism.launcher.podcasts.PodcastPlayer
import com.prism.launcher.podcasts.PodcastPortraits
import com.prism.launcher.podcasts.PodcastStore
import com.prism.launcher.podcasts.ScriptLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** A decoded portrait ready to draw: the Skia image and the portrait's face rig. */
private class Face(val image: org.jetbrains.skia.Image, val rig: PodcastPortraits.FaceRig, val bitmap: ImageBitmap)

private val faces = ConcurrentHashMap<String, Face>()

/** The full face: the kit (landmarks, rig, feature sheet) and its two Skia images. */
private class Live(val kit: com.prism.launcher.podcasts.portrait.PortraitKit, val portrait: org.jetbrains.skia.Image, val sheet: org.jetbrains.skia.Image)
private val lives = ConcurrentHashMap<String, Live>()
private val noFace = ConcurrentHashMap.newKeySet<String>()

private fun skiaImage(image: com.prism.core.PrismImage): org.jetbrains.skia.Image = org.jetbrains.skia.Image.makeFromBitmap(
    org.jetbrains.skia.Bitmap().apply {
        allocN32Pixels(image.width, image.height)
        val bytes = ByteArray(image.width * image.height * 4)
        image.pixels.forEachIndexed { i, p ->
            val a = (p ushr 24) and 0xFF
            // N32 premultiplied BGRA.
            bytes[i * 4] = ((p and 0xFF) * a / 255).toByte()
            bytes[i * 4 + 1] = (((p shr 8) and 0xFF) * a / 255).toByte()
            bytes[i * 4 + 2] = (((p shr 16) and 0xFF) * a / 255).toByte()
            bytes[i * 4 + 3] = a.toByte()
        }
        installPixels(bytes)
    },
)

private fun loadLive(podcastId: String, member: CastMember): Live? {
    val key = "$podcastId/${member.name}"
    lives[key]?.let { return it }
    if (key in noFace) return null
    val kit = com.prism.launcher.podcasts.portrait.PortraitKits.get(podcastId, member) ?: run { if (com.prism.launcher.podcasts.portrait.FaceMesh.modelFile().isFile) noFace += key; return null }
    return Live(kit, skiaImage(kit.image), skiaImage(kit.sheet.image)).also { lives[key] = it }
}

private fun loadFace(podcastId: String, member: CastMember): Face? {
    val key = "$podcastId/${member.name}"
    faces[key]?.let { return it }
    val file = PodcastPortraits.portrait(podcastId, member) ?: return null
    val rig = PodcastPortraits.rig(podcastId, member) ?: return null
    val decoded = PrismPlatform.images.decode(file, 768) ?: return null
    val bitmap = decoded.toComposeBitmap()
    val skia = org.jetbrains.skia.Image.makeFromBitmap(
        org.jetbrains.skia.Bitmap().apply {
            allocN32Pixels(decoded.width, decoded.height)
            val bytes = ByteArray(decoded.width * decoded.height * 4)
            decoded.pixels.forEachIndexed { i, p ->
                // Skia's N32 is BGRA in memory on the platforms Prism ships for.
                bytes[i * 4] = (p and 0xFF).toByte()
                bytes[i * 4 + 1] = ((p shr 8) and 0xFF).toByte()
                bytes[i * 4 + 2] = ((p shr 16) and 0xFF).toByte()
                bytes[i * 4 + 3] = ((p ushr 24) and 0xFF).toByte()
            }
            installPixels(bytes)
        },
    )
    return Face(skia, rig, bitmap).also { faces[key] = it }
}

/**
 * The talking portrait on the desktop: the host who is speaking (or the first host idling), drawn as a
 * textured mesh by Skia so the lips, eyelids and chest move as [PodcastPortraits] says. [animate] false
 * draws one still frame.
 */
@Composable
fun PodcastPortrait(podcastId: String, modifier: Modifier, radius: Int, animate: Boolean = true) {
    var tick by remember { mutableLongStateOf(0L) }
    val started = remember { System.currentTimeMillis() }
    var track by remember(podcastId) { mutableStateOf<PodcastPortraits.Track?>(null) }
    var lines by remember(podcastId) { mutableStateOf<List<ScriptLine>>(emptyList()) }
    var trackFor by remember(podcastId) { mutableStateOf<String?>(null) }
    var face by remember(podcastId) { mutableStateOf<Pair<String, Face?>?>(null) }
    var live by remember(podcastId) { mutableStateOf<Pair<String, Live?>?>(null) }
    var lipTrack by remember(podcastId) { mutableStateOf<com.prism.launcher.podcasts.portrait.LipSync.Track?>(null) }

    if (animate) LaunchedEffect(podcastId) { while (true) withFrameMillis { tick = it } }

    val state = PodcastPlayer.state
    val show = remember(podcastId, tick / 1000) { PodcastStore.find(podcastId) }
    val playingHere = state.podcastId == podcastId && state.episodeId != null
    val episode = if (playingHere) state.episodeId else null
    LaunchedEffect(episode) {
        if (episode != null && trackFor != episode) {
            trackFor = episode
            lipTrack = null
            lipTrack = withContext(Dispatchers.IO) { com.prism.launcher.podcasts.portrait.PortraitKits.lipTrack(podcastId, episode) }
            val loaded = withContext(Dispatchers.IO) { PodcastPortraits.track(podcastId, episode) to PodcastStore.transcript(podcastId, episode).first }
            track = loaded.first
            lines = loaded.second
        }
    }
    // A smooth clock between the player's reports (a few a second), so every frame moves.
    val clock = remember(podcastId) { com.prism.launcher.podcasts.portrait.PortraitClock() }
    val ms = if (playingHere) clock.time(state.positionMs, state.playing) else System.currentTimeMillis() - started
    val speaker = if (playingHere) PodcastPortraits.speakerAt(lines, ms, state.durationMs) else null
    val member = show?.cast?.firstOrNull { it.name == speaker } ?: show?.cast?.firstOrNull()
    LaunchedEffect(member?.name) {
        val m = member ?: return@LaunchedEffect
        if (live?.first != m.name) live = m.name to withContext(Dispatchers.IO) { loadLive(podcastId, m) }
        if (face?.first != m.name) face = m.name to withContext(Dispatchers.IO) { loadFace(podcastId, m) }
    }
    val speaking = playingHere && speaker != null && state.playing
    val talking = clock.talking(speaking)

    Canvas(modifier.clip(RoundedCornerShape(radius.dp))) {
        drawRect(Color(0xFF1C1C20))
        // The full face when its landmarks were found: every mesh of the rig's frame, on the GPU.
        val full = live?.second?.takeIf { live?.first == member?.name }
        if (full != null) {
            val kit = full.kit
            val s = maxOf(size.width / kit.image.width, size.height / kit.image.height)
            val emotion = if (speaking) lines.lastOrNull { it.startMs <= ms }?.emotion.orEmpty() else ""
            val expression = com.prism.launcher.podcasts.portrait.Performance.expression(lipTrack, ms, talking, member?.name.hashCode(), emotion)
            val shaders = listOf(full.portrait, full.sheet).map {
                it.makeShader(org.jetbrains.skia.FilterTileMode.CLAMP, org.jetbrains.skia.FilterTileMode.CLAMP, org.jetbrains.skia.SamplingMode.LINEAR, null)
            }
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.save()
                native.translate((size.width - kit.image.width * s) / 2, (size.height - kit.image.height * s) / 2)
                native.scale(s, s)
                for (mesh in kit.rig.frame(expression, kit.sheet)) {
                    val paint = org.jetbrains.skia.Paint().apply { shader = shaders[mesh.texture]; isAntiAlias = true; alpha = (mesh.alpha * 255).toInt().coerceIn(0, 255) }
                    native.drawVertices(org.jetbrains.skia.VertexMode.TRIANGLES, mesh.positions, null, mesh.texCoords,
                        ShortArray(mesh.indices.size) { mesh.indices[it].toShort() }, org.jetbrains.skia.BlendMode.MODULATE, paint)
                }
                native.restore()
            }
            return@Canvas
        }
        val current = face?.second?.takeIf { face?.first == member?.name } ?: return@Canvas
        val iw = current.image.width.toFloat()
        val ih = current.image.height.toFloat()
        val scale = maxOf(size.width / iw, size.height / ih)
        val seed = member?.name.hashCode()
        val pose = PodcastPortraits.pose(track, ms, speaking, seed)
        val cols = 28
        val rows = 28
        val points = PodcastPortraits.mesh(current.rig, pose, iw, ih, cols, rows)
        val tex = PodcastPortraits.mesh(current.rig, PodcastPortraits.Pose(0f, 0f, 0f, 0f), iw, ih, cols, rows)
        val indices = ShortArray(cols * rows * 6)
        var k = 0
        for (r in 0 until rows) for (c in 0 until cols) {
            val a = (r * (cols + 1) + c).toShort()
            val b = (a + 1).toShort()
            val d = (a + cols + 1).toShort()
            val e = (d + 1).toShort()
            indices[k++] = a; indices[k++] = b; indices[k++] = d
            indices[k++] = b; indices[k++] = e; indices[k++] = d
        }
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.translate((size.width - iw * scale) / 2, (size.height - ih * scale) / 2)
            native.scale(scale, scale)
            PodcastPortraits.mouthInterior(current.rig, pose, iw, ih)?.let { (cx, cy, mw, mh) ->
                val dark = org.jetbrains.skia.Paint().apply { color = 0xFF2A080B.toInt(); isAntiAlias = true }
                native.drawOval(org.jetbrains.skia.Rect.makeXYWH(cx - mw / 2, cy - mh / 2, mw, mh), dark)
                val teeth = org.jetbrains.skia.Paint().apply { color = 0xC8ECE8E2.toInt(); isAntiAlias = true }
                native.drawRect(org.jetbrains.skia.Rect.makeXYWH(cx - mw * 0.32f, cy - mh / 2, mw * 0.64f, mh * 0.22f), teeth)
            }
            val paint = org.jetbrains.skia.Paint().apply {
                shader = current.image.makeShader(org.jetbrains.skia.FilterTileMode.CLAMP, org.jetbrains.skia.FilterTileMode.CLAMP,
                    org.jetbrains.skia.SamplingMode.LINEAR, null)
                isAntiAlias = true
            }
            native.drawVertices(org.jetbrains.skia.VertexMode.TRIANGLES, points, null, tex, indices, org.jetbrains.skia.BlendMode.MODULATE, paint)
            native.restore()
        }
    }
}

/** Forgets a cached face after its points change. */
fun forgetPortrait(podcastId: String, name: String) { faces.remove("$podcastId/$name") }

/**
 * Sets a host's face points by hand on the desktop: drag each marker onto the eyes, the middle and
 * right corner of the mouth, and the chin; tick what the picture shows below the chin.
 */
@Composable
fun FaceAdjustDialog(podcastId: String, member: CastMember, onDone: () -> Unit) {
    val colors = LocalPrismColors.current
    var face by remember { mutableStateOf<Face?>(null) }
    LaunchedEffect(member.name) { face = withContext(Dispatchers.IO) { loadFace(podcastId, member) } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDone) {
        Surface(color = colors.surface, shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(20.dp).width(460.dp)) {
                Text(member.name + "'s face", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text("Drag each marker onto the eyes, the middle of the mouth, its right corner, and the chin.",
                    fontSize = 12.sp, color = colors.faint, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
                val current = face
                if (current == null) {
                    Text("${member.name} has no portrait. Give their character an image first.", fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = onDone) { Text("Close") }
                    return@Column
                }
                val rig = current.rig
                val points = remember {
                    mutableStateListOf(
                        Offset(rig.leftEyeX, rig.leftEyeY), Offset(rig.rightEyeX, rig.rightEyeY),
                        Offset(rig.mouthX, rig.mouthY), Offset(rig.mouthX + rig.mouthWidth / 2, rig.mouthY),
                        Offset(rig.mouthX, rig.chinY),
                    )
                }
                var shoulders by remember { mutableStateOf(rig.shoulders) }
                var chest by remember { mutableStateOf(rig.chest) }
                var dragging by remember { mutableStateOf(-1) }
                val aspect = current.bitmap.width.toFloat() / current.bitmap.height
                Box(Modifier.fillMaxWidth().aspectRatio(aspect)) {
                    androidx.compose.foundation.Image(current.bitmap, null, Modifier.fillMaxSize())
                    Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { at ->
                                val f = Offset(at.x / size.width, at.y / size.height)
                                dragging = points.indices.minByOrNull { (points[it] - f).getDistance() } ?: -1
                            },
                            onDrag = { change, _ ->
                                if (dragging >= 0) {
                                    val f = Offset((change.position.x / size.width).coerceIn(0f, 1f), (change.position.y / size.height).coerceIn(0f, 1f))
                                    // The width handle travels with the mouth.
                                    if (dragging == 2) points[3] = points[3] + (f - points[2])
                                    points[dragging] = f
                                }
                            },
                            onDragEnd = { dragging = -1 },
                        )
                    }) {
                        points.forEach { p ->
                            drawCircle(Color(0xFF9D4EDD), 7.dp.toPx(), Offset(p.x * size.width, p.y * size.height))
                            drawCircle(Color.White, 7.dp.toPx(), Offset(p.x * size.width, p.y * size.height), style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(shoulders, { shoulders = it }); Text("Shoulders are in the picture", fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(chest, { chest = it }); Text("Chest is in the picture", fontSize = 13.sp)
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                    OutlinedButton(onClick = onDone) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        PodcastPortraits.saveRig(podcastId, member, PodcastPortraits.FaceRig(
                            points[0].x, points[0].y, points[1].x, points[1].y, points[2].x, points[2].y,
                            ((points[3].x - points[2].x) * 2).coerceAtLeast(0.03f), points[4].y, shoulders, chest, manual = true,
                        ))
                        forgetPortrait(podcastId, member.name)
                        onDone()
                    }) { Text("Save") }
                }
            }
        }
    }
}
