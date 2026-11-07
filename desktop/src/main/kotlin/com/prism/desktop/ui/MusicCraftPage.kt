package com.prism.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.launcher.music.LyricsRequest
import com.prism.launcher.music.MusicLibrary
import com.prism.launcher.music.MusicModels
import com.prism.launcher.music.MusicPlayer
import com.prism.launcher.music.MusicStudio
import com.prism.launcher.music.Song
import com.prism.launcher.music.Vocals

/** Apple Music's red, which MusicCraft takes under xOS as Podcasts takes Apple's purple. */
private val MUSIC_RED = Color(0xFFFA233B)

/**
 * MusicCraft: songs made by the active music model. The library and its + button; the player a song
 * opens into; and the composer -- a live player above, the prompt with the music and lyrics buttons
 * at the bottom. A song plays while it is being made. Under xOS all three are Apple Music's: the album
 * grid and mini-player, Now Playing over the artwork's colour, and lyrics lit line by line.
 */
@Composable
fun MusicCraftPage() {
    val colors = LocalPrismColors.current
    val xos = LocalMacOsLook.current
    val accent = if (xos) MUSIC_RED else colors.accent
    var revision by remember { mutableIntStateOf(0) }
    var screen by remember { mutableStateOf("library") }
    var songId by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf(MusicPlayer.state) }
    var autoPlayed by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        val studio: () -> Unit = {
            revision++
            val id = songId
            val job = id?.let { MusicStudio.job(it) }
            // LISTEN AS IT IS MADE: the first composed part starts the song playing.
            if (id != null && job != null && !job.finished && autoPlayed != id && (MusicStudio.writtenFrames(id) ?: 0) > 0) {
                autoPlayed = id
                if (MusicPlayer.state.songId != id) MusicPlayer.play(id)
            }
        }
        val library: () -> Unit = { revision++ }
        val playing: (MusicPlayer.State) -> Unit = { player = it }
        MusicStudio.addListener(studio); MusicLibrary.addListener(library); MusicPlayer.addListener(playing)
        onDispose { MusicStudio.removeListener(studio); MusicLibrary.removeListener(library); MusicPlayer.removeListener(playing) }
    }
    val songs = remember(revision) { MusicLibrary.all() }
    val reason = remember(revision) { MusicModels.unavailableReason() }
    fun open(id: String) { songId = id; screen = "player"; if (!(player.songId == id && (player.playing || player.buffering))) MusicPlayer.play(id) }
    fun step(by: Int) {
        if (songs.isEmpty()) return
        val at = songs.indexOfFirst { it.id == (player.songId ?: songId) }
        val target = songs[((at + by) % songs.size + songs.size) % songs.size]
        MusicPlayer.stop(); songId = target.id; MusicPlayer.play(target.id)
    }

    Box(Modifier.fillMaxSize()) {
        PageScaffold(
            title = if (xos && screen == "library") "Library" else "MusicCraft",
            subtitle = when (screen) {
                "composer" -> "Describe a song; it plays while it is being made."
                "player" -> "Now Playing"
                else -> reason ?: "${songs.size} ${if (songs.size == 1) "song" else "songs"} · made with ${MusicModels.activeName()}"
            },
            actions = {
                if (screen != "library") IconButton(onClick = { screen = "library" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to the songs") }
            },
        ) {
            when (screen) {
                "library" -> when {
                    songs.isEmpty() -> Text("No songs yet. Press + and describe the music you want.", color = colors.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 30.dp))
                    xos -> Column {
                        Text("Recently Added", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = colors.onSurface, modifier = Modifier.padding(vertical = 8.dp))
                        LazyVerticalGrid(GridCells.Adaptive(170.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            items(songs, key = { it.id }) { song ->
                                val job = MusicStudio.job(song.id)
                                Column(Modifier.clickableRow { open(song.id) }) {
                                    SongCover(song.title, null, 8.dp)
                                    Text(song.title, fontSize = 13.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                                    Text(if (job != null && !job.finished) "Composing… ${(job.progress * 100).toInt()}%" else song.model, fontSize = 12.sp, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(songs, key = { it.id }) { song ->
                            val job = MusicStudio.job(song.id)
                            Row(Modifier.fillMaxWidth().clickableRow { open(song.id) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                SongCover(song.title, 54.dp, 8.dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(song.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurface)
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        if (job != null && !job.finished) "Composing… ${(job.progress * 100).toInt()}% · ${song.model}"
                                        else "${clock(song.durationMs)} · ${song.model}${if (song.lyrics.isNotBlank()) " · with vocals" else ""} · ${song.prompt}",
                                        fontSize = 12.sp, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { MusicLibrary.delete(song.id) }) { Icon(Icons.Filled.Delete, "Delete", tint = colors.faint) }
                            }
                            Hairline()
                        }
                    }
                }
                "player" -> Column(
                    Modifier.fillMaxSize()
                        .then(if (xos) Modifier.background(Brush.verticalGradient(listOf(wash(songId?.let { MusicLibrary.find(it)?.title } ?: "MusicCraft", colors.background), colors.background))) else Modifier)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Deck(songId, player, revision, xos, accent, onStep = ::step)
                    val song = songId?.let { MusicLibrary.find(it) }
                    if (song != null && !xos) Surface(color = colors.surfaceRaised, shape = RoundedCornerShape(colors.cardRadius), modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Text("PROMPT", fontSize = 10.sp, letterSpacing = 1.1.sp, color = colors.faint)
                            Spacer(Modifier.height(8.dp))
                            Text(song.prompt, fontSize = 13.sp, color = colors.onSurface)
                        }
                    }
                }
                else -> Composer(songId, player, revision, reason, xos, accent) { id -> songId = id; autoPlayed = null }
            }
        }
        if (screen == "library") {
            // Apple Music's mini-player along the bottom under xOS.
            val now = player.songId?.let { MusicLibrary.find(it) }
            if (xos && now != null) Surface(
                color = colors.surfaceRaised, shape = RoundedCornerShape(14.dp), shadowElevation = 8.dp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 24.dp, end = 96.dp, bottom = 24.dp).fillMaxWidth().clickableRow { songId = now.id; screen = "player" },
            ) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SongCover(now.title, 44.dp, 6.dp)
                    Text(now.title, fontSize = 15.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                    IconButton(onClick = { MusicPlayer.play(now.id) }) { Icon(if (player.playing || player.buffering) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play", tint = colors.onSurface) }
                    IconButton(onClick = { step(1) }) { Icon(Icons.Filled.FastForward, "Next", tint = colors.onSurface) }
                }
            }
            Surface(
                color = accent,
                shape = RoundedCornerShape(if (colors.pill || xos) 999.dp else colors.buttonRadius),
                shadowElevation = (if (colors.elevation > 0) colors.elevation else 6).dp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp).size(52.dp).clickableRow {
                    songId = MusicStudio.active()?.songId; screen = "composer"
                },
            ) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Add, "Make a new song", tint = Color.White) } }
        }
    }
}

/** The song's lyric lines with their start times (LRC: "[m:ss.xx] words"). */
private fun lyricLines(song: Song?): List<Pair<Long, String>> = song?.lyrics.orEmpty().lines().mapNotNull { line ->
    val m = Regex("^\\[(\\d+):(\\d+(?:\\.\\d+)?)]\\s*(.*)$").find(line) ?: return@mapNotNull line.takeIf { it.isNotBlank() }?.let { 0L to it }
    ((m.groupValues[1].toLong() * 60_000) + (m.groupValues[2].toDouble() * 1000).toLong()) to m.groupValues[3]
}

/** Artwork, title, scrubber, transport, lyrics, and the progress of a song being made. */
@Composable
private fun Deck(songId: String?, player: MusicPlayer.State, revision: Int, xos: Boolean, accent: Color, onStep: (Int) -> Unit = {}) {
    val colors = LocalPrismColors.current
    val song = remember(songId, revision) { songId?.let { MusicLibrary.find(it) } }
    val job = songId?.let { MusicStudio.job(it) }
    val making = job != null && !job.finished
    val mine = player.songId != null && player.songId == songId
    val total = if (mine && player.durationMs > 0) player.durationMs else song?.durationMs ?: 0
    val position = if (mine) player.positionMs else 0
    var dragging by remember { mutableStateOf(false) }
    var drag by remember { mutableFloatStateOf(0f) }
    var showLyrics by remember(songId) { mutableStateOf(false) }
    val lines = remember(song) { lyricLines(song) }
    Column(Modifier.fillMaxWidth().padding(horizontal = if (xos) 40.dp else 0.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(18.dp))
        if (showLyrics && lines.isNotEmpty()) {
            // Apple Music's lyrics: large and bold, the line being sung lit.
            val current = lines.indexOfLast { it.first <= position }
            Column(Modifier.heightIn(min = 260.dp).fillMaxWidth()) {
                lines.forEachIndexed { i, (_, words) ->
                    Text(words, fontSize = if (xos) 26.sp else 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface,
                        modifier = Modifier.alpha(if (i == current) 1f else 0.35f).padding(vertical = 6.dp))
                }
            }
        } else SongCover(song?.title ?: "♫", if (xos) 300.dp else 200.dp, if (xos) 12.dp else 24.dp, shadow = xos)
        Spacer(Modifier.height(18.dp))
        if (xos) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(song?.title ?: "Your next song", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(song?.model ?: "Describe it below, then press the music button", fontSize = 18.sp, color = colors.muted, maxLines = 1)
            }
        } else {
            Text(song?.title ?: "Your next song", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(song?.let { "${it.model} · ${if (it.durationMs > 0) clock(it.durationMs) else "${it.seconds}s planned"}" } ?: "Describe it below, then press the music button",
                fontSize = 13.sp, color = colors.muted)
        }
        Spacer(Modifier.height(14.dp))
        val bar = if (xos) colors.onSurface else accent
        val slider: @Composable (Modifier) -> Unit = { m ->
            Slider(
                value = if (dragging) drag else if (total > 0 && mine) (position.toFloat() / total).coerceIn(0f, 1f) else 0f,
                onValueChange = { dragging = true; drag = it },
                onValueChangeFinished = {
                    dragging = false
                    val id = songId ?: return@Slider
                    if (MusicPlayer.state.songId != id) MusicPlayer.play(id)
                    MusicPlayer.seekTo((total * drag).toLong())
                },
                colors = SliderDefaults.colors(thumbColor = bar, activeTrackColor = bar, inactiveTrackColor = colors.divider),
                modifier = m,
            )
        }
        if (xos) {
            slider(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth()) {
                Text(clock(position), fontSize = 11.sp, color = colors.muted, modifier = Modifier.weight(1f))
                Text("-" + clock((total - position).coerceAtLeast(0)), fontSize = 11.sp, color = colors.muted)
            }
        } else Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(clock(position), fontSize = 11.sp, color = colors.muted)
            slider(Modifier.weight(1f).padding(horizontal = 8.dp))
            Text("-" + clock((total - position).coerceAtLeast(0)), fontSize = 11.sp, color = colors.muted)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (xos) {
                IconButton(onClick = { onStep(-1) }, modifier = Modifier.size(64.dp)) { Icon(Icons.Filled.FastRewind, "Previous", tint = colors.onSurface, modifier = Modifier.size(40.dp)) }
                Spacer(Modifier.width(28.dp))
                IconButton(onClick = { songId?.let { MusicPlayer.play(it) } }, modifier = Modifier.size(80.dp)) {
                    Icon(if (mine && (player.playing || player.buffering)) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play", tint = colors.onSurface, modifier = Modifier.size(60.dp))
                }
                Spacer(Modifier.width(28.dp))
                IconButton(onClick = { onStep(1) }, modifier = Modifier.size(64.dp)) { Icon(Icons.Filled.FastForward, "Next", tint = colors.onSurface, modifier = Modifier.size(40.dp)) }
            } else {
                Pill("↺ 15") { if (mine) MusicPlayer.seekTo((position - 15_000).coerceAtLeast(0)) }
                Spacer(Modifier.width(20.dp))
                Surface(color = accent, shape = RoundedCornerShape(999.dp), modifier = Modifier.size(60.dp).clickableRow { songId?.let { MusicPlayer.play(it) } }) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(if (mine && (player.playing || player.buffering)) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(30.dp))
                    }
                }
                Spacer(Modifier.width(20.dp))
                Pill("30 ↻") { if (mine) MusicPlayer.seekTo((position + 30_000).coerceAtMost((total - 500).coerceAtLeast(0))) }
            }
        }
        if (lines.isNotEmpty()) Row(Modifier.padding(top = 6.dp)) { Pill("❝  Lyrics", selected = showLyrics, accent = accent) { showLyrics = !showLyrics } }
        if (making) {
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(progress = { job.progress }, color = accent, trackColor = colors.divider, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp))
        }
        val line = when {
            making && mine && player.buffering -> "${job.stage} — playing each part as it is made"
            making -> "${job.stage} · ${((job.progress) * 100).toInt()}%"
            job?.finished == true && job.error != null -> job.error
            mine && player.error != null -> player.error
            else -> ""
        }
        if (!line.isNullOrBlank()) Text(line, fontSize = 12.sp, color = colors.muted, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, start = 24.dp, end = 24.dp))
    }
}

@Composable
private fun Composer(songId: String?, player: MusicPlayer.State, revision: Int, reason: String?, xos: Boolean, accent: Color, onStarted: (String) -> Unit) {
    val colors = LocalPrismColors.current
    var prompt by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(60) }
    var asking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val busy = MusicStudio.active() != null
    fun start(lyrics: LyricsRequest?) {
        val active = MusicStudio.active()
        if (active != null) { MusicStudio.cancel(active.songId); return }
        if (reason != null) { note = reason; return }
        val music = prompt.trim().ifBlank { if (lyrics != null) "Pop song with a strong groove for a sung vocal" else "" }
        if (music.isBlank()) { note = "Describe the music first."; return }
        MusicPlayer.stop()
        onStarted(MusicStudio.create(music, seconds, lyrics = lyrics).id)
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Deck(songId, player, revision, xos, accent)
            Spacer(Modifier.height(16.dp))
            val lengths = listOf(30, 60, 120, 180, 300)
            if (xos) {
                // iOS's segmented control.
                Row(Modifier.clip(RoundedCornerShape(9.dp)).background(colors.surfaceRaised).padding(2.dp)) {
                    lengths.forEach { s ->
                        Box(Modifier.clip(RoundedCornerShape(7.dp)).background(if (s == seconds) colors.surface else Color.Transparent).clickableRow { seconds = s }.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            Text(if (s < 60) "${s}s" else "${s / 60} min", fontSize = 13.sp, color = colors.onSurface)
                        }
                    }
                }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                lengths.forEach { s -> Pill(if (s < 60) "${s}s" else "${s / 60} min", selected = s == seconds, accent = accent) { seconds = s } }
            }
            Text(
                note.ifBlank { reason ?: "Composing with ${MusicModels.activeName()}. Describe the genre, instruments, mood and tempo — \"warm lo-fi hip hop with soft piano and vinyl crackle, 80 BPM\". The lyrics button adds a sung vocal." },
                fontSize = 12.sp, color = if (reason == null && note.isBlank()) colors.muted else colors.destructive, textAlign = TextAlign.Center,
                modifier = Modifier.padding(16.dp),
            )
        }
        // The prompt at the bottom, with the music button and the lyrics button beside it.
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = prompt, onValueChange = { prompt = it; note = "" }, maxLines = 4,
                placeholder = { Text("Describe a song…") },
                shape = RoundedCornerShape(if (xos) 22.dp else colors.fieldRadius),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, cursorColor = accent, unfocusedBorderColor = colors.divider,
                    focusedTextColor = colors.onSurface, unfocusedTextColor = colors.onSurface),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            RoundButton(if (busy) Icons.Filled.Stop else Icons.Filled.MusicNote, if (busy) "Stop" else "Make this song", accent) { start(null) }
            Spacer(Modifier.width(8.dp))
            RoundButton(Icons.Filled.FormatQuote, "Lyrics", accent) { if (busy) note = "A song is already being made." else asking = true }
        }
    }
    if (asking) LyricsDialog(accent, onDismiss = { asking = false }) { request -> asking = false; start(request) }
}

/**
 * The lyrics popup: the singer's sex, a cloned voice to sing in (which decides the sex), and what the
 * lyrics should say -- written by the active text model, or sung as typed when there is none.
 */
@Composable
private fun LyricsDialog(accent: Color, onDismiss: () -> Unit, onDone: (LyricsRequest) -> Unit) {
    val colors = LocalPrismColors.current
    val writes = remember { Vocals.canWriteLyrics() }
    val clones = remember { Vocals.clonedSingers() }
    var female by remember { mutableStateOf(true) }
    var clone by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var words by remember { mutableStateOf("") }
    val chosen = clones.firstOrNull { it.id == clone }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(color = colors.surface, contentColor = colors.onSurface, shape = RoundedCornerShape(colors.cardRadius.coerceAtLeast(6.dp))) {
            Column(Modifier.padding(20.dp).width(440.dp)) {
                Text("Lyrics", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Spacer(Modifier.height(12.dp))
                Text("Singer", fontSize = 11.sp, color = colors.muted)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(if (chosen == null) 1f else 0.45f)) {
                    val radio = RadioButtonDefaults.colors(selectedColor = accent, unselectedColor = colors.muted)
                    RadioButton(selected = (chosen?.female ?: female), onClick = { if (chosen == null) female = true }, enabled = chosen == null, colors = radio)
                    Text("Female", color = colors.onSurface, modifier = Modifier.clickableRow { if (chosen == null) female = true })
                    Spacer(Modifier.width(24.dp))
                    RadioButton(selected = !(chosen?.female ?: female), onClick = { if (chosen == null) female = false }, enabled = chosen == null, colors = radio)
                    Text("Male", color = colors.onSurface, modifier = Modifier.clickableRow { if (chosen == null) female = false })
                }
                if (clones.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Voice", fontSize = 11.sp, color = colors.muted)
                    Box {
                        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                            Text((chosen?.name ?: "Don't use cloned voices") + "  ▾", color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        DropdownMenu(expanded = picking, onDismissRequest = { picking = false }, containerColor = colors.surfaceRaised) {
                            DropdownMenuItem(text = { Text("Don't use cloned voices", color = if (clone == null) accent else colors.onSurface) }, onClick = { clone = null; picking = false })
                            clones.forEach { c -> DropdownMenuItem(text = { Text(c.name, color = if (c.id == clone) accent else colors.onSurface) }, onClick = { clone = c.id; picking = false }) }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = words, onValueChange = { words = it }, minLines = 4,
                    label = { Text(if (writes) "What should the song say?" else "The lyrics, one sung line per line") },
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, focusedLabelColor = accent, cursorColor = accent, unfocusedBorderColor = colors.divider,
                        unfocusedLabelColor = colors.muted, focusedTextColor = colors.onSurface, unfocusedTextColor = colors.onSurface),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (writes) "Your text model writes the lyrics from this; your speech model sings them over the music." else "No text model is active, so these words are sung as written.",
                    fontSize = 11.sp, color = colors.faint, modifier = Modifier.padding(top = 6.dp),
                )
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss) { Text("Cancel", color = colors.onSurface) }
                    Spacer(Modifier.width(8.dp))
                    androidx.compose.material3.Button(
                        enabled = words.isNotBlank(),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = accent),
                        onClick = { onDone(LyricsRequest(words.trim(), chosen?.female ?: female, clone)) },
                    ) { Text("Done", color = Color.White) }
                }
            }
        }
    }
}

@Composable
private fun RoundButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, accent: Color, onClick: () -> Unit) {
    Surface(color = accent, shape = RoundedCornerShape(999.dp), modifier = Modifier.size(48.dp).clickableRow { onClick() }) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, tint = Color.White) }
    }
}

@Composable
private fun Pill(label: String, selected: Boolean = false, accent: Color = LocalPrismColors.current.accent, onClick: () -> Unit) {
    val colors = LocalPrismColors.current
    Surface(color = if (selected) accent else colors.surfaceRaised, shape = RoundedCornerShape(999.dp), modifier = Modifier.clickableRow { onClick() }) {
        Text(label, fontSize = 13.sp, color = if (selected) Color.White else colors.onSurface, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
    }
}

private fun hue(title: String) = ((title.hashCode() and 0x7FFFFFFF) % 360).toFloat()

/** The Now Playing wash: the artwork's colour faded into the theme's background. */
private fun wash(title: String, background: Color): Color {
    val dark = (background.red + background.green + background.blue) / 3f < 0.5f
    return Color.hsv(hue(title), if (dark) 0.6f else 0.25f, if (dark) 0.42f else 0.97f)
}

/** A cover gradient of the song's own, from its title; [size] null fills the width as a square. */
@Composable
private fun SongCover(title: String, size: Dp?, radius: Dp, shadow: Boolean = false) {
    val h = hue(title)
    val a = Color.hsv(h, 0.55f, 0.85f)
    val b = Color.hsv((h + 50f) % 360f, 0.7f, 0.45f)
    val sized = if (size == null) Modifier.fillMaxWidth().aspectRatio(1f) else Modifier.size(size)
    Box(sized.then(if (shadow) Modifier.shadow(18.dp, RoundedCornerShape(radius)) else Modifier).clip(RoundedCornerShape(radius)).background(Brush.linearGradient(listOf(a, b))),
        contentAlignment = Alignment.Center) {
        Text(title.take(if (size == null || size > 100.dp) 2 else 1).uppercase(), color = Color.White, fontSize = if (size == null || size > 100.dp) 44.sp else 20.sp, fontWeight = FontWeight.Bold)
    }
}

private fun clock(ms: Long): String { val s = (ms / 1000).toInt(); return "${s / 60}:${"%02d".format(s % 60)}" }
