package com.prism.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.prism.core.MeshTransport
import com.prism.launcher.PrismSettings
import com.prism.launcher.speech.EmotionSteering
import com.prism.launcher.speech.KokoroMeshShare
import com.prism.launcher.speech.MeshSpeechEngine
import com.prism.launcher.speech.PcmTtsEngine
import com.prism.launcher.speech.PrismSpeaker
import com.prism.launcher.speech.TtsEngine
import com.prism.launcher.speech.engines.SpeechEngineCatalog
import com.prism.launcher.speech.engines.SpeechEngineStore

/** Which engine [SpeechEnginePage] shows; set by the settings row that opens it. */
object SpeechEngineNav {
    var engineId by mutableStateOf("qwen3-tts")
}

/**
 * One speech engine other than Kokoro, laid out the way the Kokoro page is -- the phone's
 * SpeechEngineActivity, ported: Speech, Sam's Voice, Emotion, Mesh Sharing, the engine on your
 * meshnet, and Model with a Quality dialog that picks the model size and then its quantisation.
 */
@Composable
fun SpeechEnginePage(onNavigate: (PageId) -> Unit = {}) {
    val engine = SpeechEngineCatalog.find(SpeechEngineNav.engineId) ?: return
    val colors = LocalPrismColors.current

    var revision by remember(engine.id) { mutableIntStateOf(0) }
    var note by remember(engine.id) { mutableStateOf("") }
    var noteOk by remember(engine.id) { mutableStateOf(true) }
    var panel by remember(engine.id) { mutableStateOf<String?>(null) }
    fun say(message: String, ok: Boolean = true) { note = message; noteOk = ok }

    // Downloads report through the store's listeners; peers come and go on their own.
    DisposableEffect(engine.id) {
        val listener: () -> Unit = { revision++ }
        SpeechEngineStore.addListener(listener)
        onDispose { SpeechEngineStore.removeListener(listener) }
    }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2_500); tick++ } }
    val peers = remember(tick, engine.id) { KokoroMeshShare.withEngine(engine.id) }
    val onMesh = remember(tick) { runCatching { MeshTransport.isOnMesh() }.getOrDefault(false) }

    val installed = remember(revision, engine.id) { SpeechEngineStore.installedVariant(engine) }
    val wanted = remember(revision, engine.id) { SpeechEngineStore.selectedVariant(engine) }
    val download = SpeechEngineStore.download(engine.id).takeIf { revision >= 0 }
    val running = download?.takeIf { !it.finished }
    val voices = remember(revision, engine.id) { SpeechEngineStore.voices(engine) }
    val voiceId = remember(revision, engine.id) { SpeechEngineStore.voice(engine, PrismSettings.VOICE_SPEAKER_SAM) }
    val active = remember(revision, engine.id) { SpeechEngineStore.active().id == engine.id }
    val selectedPeer = remember(revision, tick, engine.id) { SpeechEngineStore.meshPeer(engine) }

    val status = remember(revision, engine.id) {
        buildString {
            append("Model: ").append(engine.name)
            if (installed != null) {
                append("\nInstalled: ").append(installed.label)
                append("\nSize: ").append(SpeechEngineStore.installedBytes(engine) shr 20).append(" MB, ")
                append(voices.size).append(" voice(s)")
            } else append("\nNot installed")
            append("\nSpeaking with: ").append(PrismSpeaker.describeEngine())
            engine.unavailable?.let { append("\n\n").append(it) }
            if (installed != null && engine.runnable && SpeechEngineStore.sharing(engine) && PrismSettings.getMeshSpeechSharingEnabled()) {
                append("\n\nThis machine is sharing ${engine.name}")
                if (engine.cloning) append(" and voice cloning")
                append(" with the mesh")
            }
        }
    }

    PageScaffold(engine.name, subtitle = engine.tagline) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            NoteBar(note, noteOk)

            SectionHeader("SPEECH")
            Card {
                Text(status, fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurface,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                Hairline()
                NavRow(
                    if (active) "✓ Prism's voice" else "Use as Prism's voice",
                    when {
                        active -> "Click to go back to Kokoro-82M"
                        SpeechEngineStore.usable(engine) -> "Make ${engine.name} the voice for Sam, calls and podcasts"
                        !engine.runnable -> "Not available in this build"
                        else -> "Download it first"
                    },
                ) {
                    if (active) {
                        SpeechEngineStore.activate(SpeechEngineCatalog.find("kokoro")!!)
                        say("Speaking with Kokoro-82M again")
                    } else if (SpeechEngineStore.activate(engine)) {
                        say("Prism now speaks with ${engine.name}")
                    } else {
                        say(engine.unavailable ?: "Download ${engine.name} first, or choose a machine on your meshnet that shares it.", ok = false)
                    }
                    revision++
                }
            }
            SectionFooter("Licence: ${engine.license}.")
            Spacer(Modifier.height(18.dp))

            SectionHeader("SAM'S VOICE")
            Card {
                NavRow("Voice", voices.firstOrNull { it.id == voiceId }?.let { voiceLabel(it) } ?: "Download to choose") {
                    if (voices.isEmpty()) say("Download ${engine.name} to see its voices.", ok = false) else panel = "voice"
                }
                Hairline()
                NavRow("Clone a voice", if (engine.cloning) "Record or upload a sample" else "Opens the cloning studio (clones speak through Kokoro)") {
                    onNavigate(PageId.VOICE_CLONING)
                }
                Hairline()
                NavRow("Speed", "${SpeechEngineStore.speed(engine)}×") { panel = "speed" }
                Hairline()
                ToggleRow("Speak replies aloud", "Read every reply out, not just the ones in a call",
                    checked = PrismSettings.getSpeakRepliesAloud(), onChange = { PrismSettings.setSpeakRepliesAloud(it) })
            }
            SectionFooter("Used whenever ${engine.name} is Prism's voice.")
            Spacer(Modifier.height(18.dp))

            EngineEmotionSection(engine, onProblem = { say(it, ok = false) })
            Spacer(Modifier.height(18.dp))

            SectionHeader("MESH SHARING")
            Card {
                var sharing by remember(engine.id) { mutableStateOf(SpeechEngineStore.sharing(engine)) }
                ToggleRow(
                    "Share ${engine.name} with the mesh",
                    if (onMesh) "Trusted devices on this meshnet can speak with this computer's ${engine.name}" else "Join or serve a meshnet to change this",
                    checked = sharing, enabled = onMesh,
                    onChange = { sharing = it; SpeechEngineStore.setSharing(engine, it); revision++ },
                )
            }
            SectionFooter("On by default. Shared over the same port as Kokoro (47812), and only while speech sharing on the Kokoro page is on.")
            Spacer(Modifier.height(18.dp))

            if (peers.isNotEmpty()) {
                SectionHeader(engine.name.uppercase() + " ON YOUR MESHNET")
                Card {
                    if (selectedPeer.isNotBlank()) {
                        NavRow("This device", "Use the ${engine.name} installed here") {
                            SpeechEngineStore.setMeshPeer(engine, ""); revision++
                        }
                        Hairline()
                    }
                    peers.forEachIndexed { index, peer ->
                        if (index > 0) Hairline()
                        val chosen = peer.peerIp == selectedPeer
                        NavRow(if (chosen) "✓ ${peer.deviceName}" else peer.deviceName,
                            if (chosen) "IN USE · shares ${engine.name}" else "Shares ${engine.name} · click to speak through this machine") {
                            SpeechEngineStore.setMeshPeer(engine, peer.peerIp)
                            say("${engine.name} through ${peer.deviceName}")
                            revision++
                        }
                    }
                }
                SectionFooter("Choosing a machine sends the text to it and plays what comes back. The choice falls back to this machine the moment that one leaves the mesh.")
                Spacer(Modifier.height(18.dp))
            }

            SectionHeader("MODEL")
            Card {
                NavRow(
                    when {
                        running != null -> "Downloading ${engine.name}… ${if (running.total > 0) running.done * 100 / running.total else 0}%"
                        installed != null && installed.id == wanted.id -> "Remove"
                        else -> "Download"
                    },
                    when {
                        running != null -> "${running.file} · click to stop"
                        download?.error != null -> "Last attempt failed: ${download.error}"
                        installed != null && installed.id == wanted.id -> installed.label
                        installed != null -> "Replace ${installed.label} with ${wanted.label} (${wanted.approxBytes / 1_000_000} MB)"
                        else -> "${wanted.label} · ${wanted.approxBytes / 1_000_000} MB"
                    },
                ) {
                    when {
                        running != null -> SpeechEngineStore.cancel(engine.id)
                        installed != null && installed.id == wanted.id -> panel = "remove"
                        else -> SpeechEngineStore.startDownload(engine, wanted)
                    }
                    revision++
                }
                Hairline()
                NavRow("Quality", wanted.label) { panel = "quality" }
            }
            SectionFooter("Downloaded from ${engine.home}. A new quality replaces the installed one once it has finished downloading.")
            Spacer(Modifier.height(28.dp))
        }
    }

    when (panel) {
        "voice" -> RadioDialog(
            title = "Sam's voice",
            options = voices.map { voiceLabel(it) },
            current = voices.indexOfFirst { it.id == voiceId },
            onDismiss = { panel = null },
            onSelect = { which ->
                SpeechEngineStore.setVoice(engine, PrismSettings.VOICE_SPEAKER_SAM, voices[which].id)
                PrismSpeaker.invalidate()
                panel = null; revision++
            },
        )
        "speed" -> {
            val options = listOf(0.75f, 0.9f, 1.0f, 1.15f, 1.35f, 1.6f)
            RadioDialog(
                title = "Speed",
                options = options.map { "${it}×" },
                current = options.indexOfFirst { kotlin.math.abs(it - SpeechEngineStore.speed(engine)) < 0.01f },
                onDismiss = { panel = null },
                onSelect = { which -> SpeechEngineStore.setSpeed(engine, options[which]); panel = null; revision++ },
            )
        }
        "quality" -> QualityDialog(engine, wanted, onDismiss = { panel = null }) { chosen ->
            SpeechEngineStore.setSelectedVariant(engine, chosen)
            panel = null; revision++
        }
        "remove" -> ConfirmDialog(
            title = "Remove ${engine.name}?",
            message = "This frees ${SpeechEngineStore.installedBytes(engine) shr 20} MB.",
            confirm = "Remove", dismiss = "Keep",
            onDismiss = { panel = null },
            onConfirm = { panel = null; SpeechEngineStore.uninstall(engine); revision++ },
        )
    }
}

private fun voiceLabel(v: SpeechEngineCatalog.Voice): String =
    v.label + " · " + v.language + when (v.female) { true -> " · female"; false -> " · male"; null -> "" }

/** Model size at the top, then the quantisations published for it. */
@Composable
private fun QualityDialog(
    engine: SpeechEngineCatalog.Engine,
    current: SpeechEngineCatalog.Variant,
    onDismiss: () -> Unit,
    onChoose: (SpeechEngineCatalog.Variant) -> Unit,
) {
    val colors = LocalPrismColors.current
    var model by remember { mutableStateOf(current.model) }
    val quants = engine.variants.filter { it.model == model }
    var quant by remember(model) { mutableStateOf((quants.firstOrNull { it.quant == current.quant } ?: quants.first()).quant) }
    fun label(v: SpeechEngineCatalog.Variant) = "${v.quant} · ${v.approxBytes / 1_000_000} MB"
    Dialog(onDismissRequest = onDismiss) {
        Surface(color = colors.surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.widthIn(max = 480.dp)) {
            Column(Modifier.padding(18.dp)) {
                Text("Quality", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                PrismDropdown(if (engine.runtime == SpeechEngineCatalog.Runtime.PIPER) "Voice model" else "Model", model, engine.models) { model = it }
                Spacer(Modifier.height(10.dp))
                PrismDropdown("Quantisation", quants.firstOrNull { it.quant == quant }?.let { label(it) } ?: quant, quants.map { label(it) }) { picked ->
                    quants.firstOrNull { label(it) == picked }?.let { quant = it.quant }
                }
                Spacer(Modifier.height(12.dp))
                Row {
                    androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") }
                    androidx.compose.material3.TextButton(onClick = {
                        quants.firstOrNull { it.quant == quant }?.let(onChoose)
                    }) { Text("Choose", fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

/** The Kokoro page's emotion section, for one engine: its own switches, the same emotions. */
@Composable
private fun EngineEmotionSection(engine: SpeechEngineCatalog.Engine, onProblem: (String) -> Unit) {
    val colors = LocalPrismColors.current
    var pso by remember(engine.id) { mutableStateOf(SpeechEngineStore.flag(engine, "pso")) }
    var gradient by remember(engine.id) { mutableStateOf(SpeechEngineStore.flag(engine, "gd") && !SpeechEngineStore.flag(engine, "pso")) }
    var breathing by remember(engine.id) { mutableStateOf(SpeechEngineStore.flag(engine, "breathing")) }
    var emotionId by remember(engine.id) { mutableStateOf(SpeechEngineStore.testEmotion(engine)) }
    var status by remember(engine.id) { mutableStateOf("") }
    var speaking by remember(engine.id) { mutableStateOf(false) }
    val emotions = EmotionSteering.ALL
    val emotion = emotions.firstOrNull { it.id == emotionId } ?: emotions.first()

    @Composable
    fun box(checked: Boolean, enabled: Boolean, title: String, detail: String, onChange: (Boolean) -> Unit) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp).alphaIf(enabled), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            androidx.compose.material3.Checkbox(checked, onChange, enabled = enabled)
            Column {
                Text(title, fontSize = 14.sp)
                Text(detail, fontSize = 11.sp, color = colors.faint)
            }
        }
    }

    SectionHeader("EMOTION")
    Card {
        box(pso, !gradient, "Particle Swarm Optimization",
            if (engine.nativeEmotion) "${engine.name} performs emotions itself; this adds an acoustic finish on top."
            else "Searches for the pitch, range, pace, loudness and brightness that best match the emotion, then shapes the voice towards it.") {
            pso = it; SpeechEngineStore.setFlag(engine, "pso", it)
            if (it) { gradient = false; SpeechEngineStore.setFlag(engine, "gd", false) }
        }
        Hairline()
        box(gradient, !pso, "Gradient descent during inference", "Refines the same shaping on each sentence as it is spoken.") {
            gradient = it; SpeechEngineStore.setFlag(engine, "gd", it)
            if (it) { pso = false; SpeechEngineStore.setFlag(engine, "pso", false) }
        }
        Hairline()
        box(breathing, true, "Breathing sounds in pauses", "A quiet inhale in each pause long enough to breathe in, and before each new sentence.") {
            breathing = it; SpeechEngineStore.setFlag(engine, "breathing", it)
        }
        Hairline()
        Column(Modifier.padding(16.dp)) {
            PrismDropdown("Emotion to test", emotion.label, emotions.map { it.label }) { label ->
                emotions.firstOrNull { it.label == label }?.let { emotionId = it.id; SpeechEngineStore.setTestEmotion(engine, it.id) }
            }
            Text(emotion.sound, fontSize = 11.sp, color = colors.faint, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(10.dp))
            androidx.compose.material3.Button(
                enabled = !speaking,
                onClick = {
                    val peer = SpeechEngineStore.remotePeer(engine)
                    if (peer == null && !SpeechEngineStore.canSpeak(engine)) {
                        onProblem(engine.unavailable ?: "Download ${engine.name} first.")
                        return@Button
                    }
                    speaking = true
                    status = if (engine.nativeEmotion || pso || gradient) "Speaking it ${emotion.label.lowercase()}…"
                    else "Neither method is on, so this plays without emotion."
                    val voice = SpeechEngineStore.voice(engine, PrismSettings.VOICE_SPEAKER_SAM)
                    Thread({
                        val tts: TtsEngine? = peer?.let { MeshSpeechEngine(it, engine.id, engine.name) }
                            ?: SpeechEngineStore.open(engine)?.let { PcmTtsEngine(it, engine.name) }
                        if (tts == null) {
                            speaking = false
                            status = "${engine.name} could not be opened."
                            return@Thread
                        }
                        tts.speak(emotion.sample, voice, SpeechEngineStore.speed(engine), null) { error ->
                            speaking = false
                            status = error ?: "\"" + EmotionSteering.strip(emotion.sample) + "\""
                            Thread({ Thread.sleep(500); tts.release() }, "prism-tts-test-release").apply { isDaemon = true; start() }
                        }
                    }, "prism-tts-test").apply { isDaemon = true; start() }
                },
            ) { Text(if (speaking) "Speaking…" else "Test Emotion", fontSize = 13.sp) }
            if (status.isNotBlank()) Text(status, fontSize = 12.sp, color = colors.muted, modifier = Modifier.padding(top = 8.dp))
        }
    }
    SectionFooter(
        if (engine.nativeEmotion) "${engine.name} understands emotions natively, so testing needs neither box ticked."
        else "Mark a line with an emotion in brackets -- [angry], (excitedly) -- and ${engine.name} speaks it that way when a method is on.",
    )
}
