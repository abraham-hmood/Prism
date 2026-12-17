package com.prism.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.launcher.image.ImageModels
import com.prism.launcher.models.ModelDownloads
import com.prism.launcher.music.MusicModels
import com.prism.launcher.podcasts.portrait.FaceModels
import com.prism.launcher.video.VideoModels

/** Which model [LocalModelPage] shows: a face model or a music generator, by id. */
object LocalModelNav {
    const val FACE = "face"
    const val MUSIC = "music"
    const val IMAGE = "image"
    const val VIDEO = "video"
    var kind by mutableStateOf(FACE)
    var id by mutableStateOf(FaceModels.MEDIAPIPE.id)
}

/**
 * One downloadable model -- a face model for Podcasts' talking portraits, or a music generator for
 * MusicCraft: what it is, its download (progress, cancel, remove) and the switch that makes it active.
 */
@Composable
fun LocalModelPage(onNavigate: (PageId) -> Unit = {}) {
    val colors = LocalPrismColors.current
    val kind = LocalModelNav.kind
    val id = LocalModelNav.id
    var revision by remember(kind, id) { mutableIntStateOf(0) }
    var note by remember(kind, id) { mutableStateOf("") }
    var noteOk by remember(kind, id) { mutableStateOf(true) }
    DisposableEffect(kind, id) {
        val listener: () -> Unit = { revision++ }
        ModelDownloads.addListener(listener)
        onDispose { ModelDownloads.removeListener(listener) }
    }

    val face = if (kind == LocalModelNav.FACE) FaceModels.find(id) else null
    val music = if (kind == LocalModelNav.MUSIC) MusicModels.find(id) else null
    val video = if (kind == LocalModelNav.VIDEO) VideoModels.find(id) else null
    val image = if (kind == LocalModelNav.IMAGE) ImageModels.find(id) else null
    if (face == null && music == null && video == null && image == null) return
    val name = face?.name ?: music?.name ?: image?.name ?: video!!.name
    val tagline = face?.tagline ?: music?.tagline ?: image?.tagline ?: video!!.tagline
    val about = face?.about ?: music?.let { it.about + " · " + it.kind.label + " · up to ${it.maxSeconds / 60} minutes a song." }
        ?: image?.about
        ?: (video!!.about + " · " + video.mode.label + " · ${video.width}×${video.height}, ${video.frames} frames at ${video.fps} fps · wants about ${video.memoryBytes shr 30} GB of memory.")
    val license = face?.license ?: music?.license ?: image?.license ?: video!!.license
    val home = face?.home ?: music?.home ?: image?.home ?: video!!.home
    val bytes = face?.approxBytes ?: music?.approxBytes ?: image?.approxBytes ?: video!!.approxBytes
    val key = face?.key ?: music?.key ?: image?.key ?: video!!.key

    val installed = remember(revision, kind, id) {
        when { face != null -> FaceModels.isInstalled(face); music != null -> MusicModels.isInstalled(music); image != null -> ImageModels.isInstalled(image); else -> VideoModels.isInstalled(video!!) }
    }
    val active = remember(revision, kind, id) {
        when { face != null -> FaceModels.active() == face; music != null -> MusicModels.isActive(music); image != null -> ImageModels.isActive(image); else -> VideoModels.isActive(video!!) }
    }
    val progress = ModelDownloads.progress(key).takeIf { revision >= 0 }
    val running = progress?.takeIf { !it.finished }
    fun size(b: Long) = if (b >= 1_073_741_824L) "%.1f GB".format(b / 1_073_741_824.0) else "${b shr 20} MB"

    PageScaffold(name, subtitle = tagline) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            NoteBar(note, noteOk)

            SectionHeader("MODEL")
            Card {
                val status = when {
                    running != null -> "Downloading — ${(running.fraction * 100).toInt()}%\n${size(running.done)} of ${size(running.total)} · ${running.file}"
                    progress?.error != null && !installed -> "Download failed\n${progress.error}"
                    installed -> "Installed"
                    else -> "Not downloaded"
                }
                Text(status, fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                Hairline()
                NavRow(
                    when { running != null -> "Cancel download"; installed -> "Downloaded"; progress?.error != null -> "Try again"; else -> "Download" },
                    "About ${size(bytes)}",
                ) {
                    when {
                        running != null -> { ModelDownloads.cancel(key); note = "Stopping the download…" }
                        installed -> note = "$name is already downloaded."
                        else -> { when { face != null -> FaceModels.download(face); music != null -> MusicModels.download(music); image != null -> ImageModels.download(image); else -> VideoModels.download(video!!) }; note = "Downloading $name…"; noteOk = true }
                    }
                    revision++
                }
                if (installed && face != FaceModels.MEDIAPIPE) {
                    Hairline()
                    NavRow("Remove download", "Frees the space; it can be downloaded again") {
                        when { face != null -> FaceModels.uninstall(face); music != null -> MusicModels.uninstall(music); image != null -> ImageModels.uninstall(image); else -> VideoModels.uninstall(video!!) }
                        note = "$name was removed."; revision++
                    }
                }
            }
            SectionFooter("Licence: $license.")

            if (image != null) {
                SectionHeader("QUANTIZATION")
                val selected = ImageModels.selectedQuant(image)
                Card {
                    ImageModels.quantLevels(image).forEachIndexed { index, level ->
                        if (index > 0) Hairline()
                        val label = if (index == 0) "No quantization" else level
                        NavRow(if (selected == level) "✓ $label" else label, "For the next download") {
                            ImageModels.setQuant(image, level)
                            revision++
                        }
                    }
                }
                SectionFooter("Only variants published by the model developer are supported.")
            }

            SectionHeader("ACTIVE")
            Card {
                NavRow(
                    (if (active) "✓ " else "") + when { face != null -> "Use for talking portraits"; music != null -> "Use as the active music model"; image != null -> "Use as the active image model"; else -> "Use as VideoCraft's video model" },
                    when { active -> "This is the active one"; installed -> "Click to make it active"; else -> "Download it first" },
                ) {
                    val ok = when {
                        active -> true
                        face != null -> FaceModels.activate(face)
                        music != null -> MusicModels.activate(music)
                        image != null -> ImageModels.activate(image)
                        else -> VideoModels.activate(video!!)
                    }
                    if (ok) { note = "$name is now active."; noteOk = true } else { note = "Download $name first."; noteOk = false }
                    revision++
                }
            }
            SectionFooter(
                if (face != null) "Podcasts build every host's talking portrait with the active face model; portraits are rebuilt the next time they are shown."
                else if (image != null) "BookCraft and ImageCraft use the active image model."
                else if (video != null) "VideoCraft draws every shot of a film as one clip with the active video model, on this computer."
                else "MusicCraft composes with the active music model, VideoCraft scores with it, and the Models page lists it under Audio Generation.",
            )

            SectionHeader("ABOUT")
            Card {
                Text(about, fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                Hairline()
                NavRow("Model page", home) { runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(home)) } }
            }
        }
    }
}
