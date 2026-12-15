package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.desktop.DesktopMicrophone
import com.prism.desktop.sam.rememberSamBody
import com.prism.launcher.AppDatabase
import com.prism.launcher.PrismSettings
import com.prism.launcher.messaging.AiMessageEntity
import com.prism.launcher.messaging.Dictation
import com.prism.launcher.messaging.GgufInferenceService
import com.prism.launcher.messaging.SamCompaction
import com.prism.launcher.messaging.SamConversation
import com.prism.launcher.messaging.Vision
import com.prism.launcher.sam.SamSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * A conversation with Sam. PHASE 37.
 *
 * ## The surface
 *
 * This is the desktop's version of the conversation screen, and it follows the phone's: Sam's body
 * behind the thread, a glass bubble for each side, and a single pill at the bottom holding the
 * attachment, the words, the microphone and the send. The behaviour underneath is unchanged, which
 * is the point of the restyle: every action the page had before it still has, in the same place the
 * phone puts it.
 *
 * ## What is on the screen and where each piece comes from
 *
 * The transcript is [AiMessageEntity] through Room, so a conversation held here and one held on the
 * phone are the same table. The turn is [SamConversation], which streams from whichever backend is
 * configured. The thinking indicator is a reasoning model's `think` trace, arriving on its own
 * callback because [GgufInferenceService] already separates it from the answer.
 *
 * ## Why the mic button lives here
 *
 * A conversation is where dictation is actually used. Recording runs on a background thread with a
 * live level readout, because a recorder that shows nothing is indistinguishable from a dead
 * microphone.
 */
@Composable
fun ConversationPage() {
    val colors = LocalPrismColors.current
    val accent = Color(SamSettings.getInterfaceColor())
    val scope = rememberCoroutineScope()

    val messages = remember { mutableStateListOf<AiMessageEntity>() }
    var draft by remember { mutableStateOf("") }
    var attachment by remember { mutableStateOf<File?>(null) }

    var streaming by remember { mutableStateOf(false) }
    var partial by remember { mutableStateOf("") }
    var thinking by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    var recording by remember { mutableStateOf(false) }
    var micLevel by remember { mutableStateOf(0f) }
    val microphone = remember { DesktopMicrophone() }

    var search by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var searchHits by remember { mutableStateOf<List<AiMessageEntity>>(emptyList()) }
    var menuOpen by remember { mutableStateOf(false) }
    var callOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var modelOnly by remember { mutableStateOf(false) }

    // Sam's body, rendered from the mesh once per run of the app. Null when the assets are absent,
    // in which case the page draws its gradient and nothing else.
    val showBody = remember { SamSettings.getShowFemaleModel() }
    val body = if (showBody) rememberSamBody() else null

    // Sam's decode readout: how much of the model's context window this conversation has consumed,
    // the token count itself, and the live decode rate.
    var contextFraction by remember { mutableStateOf(0f) }
    var contextTokens by remember { mutableStateOf(0) }
    var contextWindow by remember { mutableStateOf(0) }
    var tokenRate by remember { mutableStateOf(0.0) }
    val metered = remember {
        runCatching {
            PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL &&
                PrismSettings.hasActiveLocalModel()
        }.getOrDefault(false)
    }

    var recap by remember { mutableStateOf(SamCompaction.recap(RECAP_KEY)) }
    var compacting by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    LaunchedEffect(streaming, metered) {
        if (!metered) return@LaunchedEffect
        while (true) {
            val stats = GgufInferenceService.liveStats
            contextFraction = stats.contextFraction
            contextTokens = stats.contextUsed
            contextWindow = stats.contextSize
            tokenRate = GgufInferenceService.liveTokensPerSecond
            if (!streaming) break
            delay(250L)
        }
    }

    suspend fun reload() {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { AppDatabase.get().aiMessageDao() }.getOrNull()
        }
        if (loaded != null) {
            withContext(Dispatchers.IO) {
                runCatching { loaded.searchMessages("") }.getOrDefault(emptyList())
            }.let { all ->
                messages.clear()
                messages.addAll(all.sortedBy { it.timestamp })
            }
        }
    }

    LaunchedEffect(Unit) { reload() }

    LaunchedEffect(messages.size, partial) {
        if (messages.isNotEmpty() && (streaming || partial.isNotEmpty())) {
            runCatching { listState.animateScrollToItem(messages.size) }
        }
    }

    /**
     * Folds the older part of the thread into a recap, leaving the transcript alone.
     */
    suspend fun compactNow() {
        if (compacting) return
        val spoken = messages.map { (if (it.isSent) "User: " else "Sam: ") + it.text }
        val plan = SamCompaction.plan(spoken)
        if (!plan.canCompact) {
            status = "This thread is too short to compact yet."
            return
        }
        compacting = true
        status = "Compacting"
        val summary = withContext(Dispatchers.IO) {
            runCatching {
                SamConversation.send(SamCompaction.request(plan.older), standalone = true).text
            }.getOrDefault("")
        }.trim()
        compacting = false
        if (summary.isEmpty()) {
            status = "Compaction returned nothing. The model did not answer."
            return
        }
        SamCompaction.store(RECAP_KEY, summary, plan.older.size)
        recap = summary
        runCatching { GgufInferenceService.resetConversation() }
        contextFraction = 0f
        contextTokens = 0
        tokenRate = 0.0
        status = SamCompaction.describe(plan.older.size)
    }

    fun compact() {
        if (streaming || compacting) return
        scope.launch { compactNow() }
    }

    fun send() {
        val text = draft.trim()
        val file = attachment
        if (streaming) return
        if (text.isEmpty() && file == null) return

        val backend = SamConversation.backend()
        if (backend == SamConversation.Backend.NONE) {
            status = SamConversation.unavailableReason()
            return
        }

        draft = ""
        attachment = null
        streaming = true
        partial = ""
        thinking = ""
        status = null
        if (metered) {
            GgufInferenceService.resetLiveStats()
            contextFraction = 0f
            contextTokens = 0
            tokenRate = 0.0
        }

        scope.launch {
            val dao = withContext(Dispatchers.IO) {
                runCatching { AppDatabase.get().aiMessageDao() }.getOrNull()
            }
            val sent = AiMessageEntity(
                text = text,
                isSent = true,
                attachmentUri = file?.absolutePath,
                attachmentType = file?.let { "image" },
            )
            messages.add(sent)
            withContext(Dispatchers.IO) { runCatching { dao?.insert(sent) } }

            if (metered && SamCompaction.needsCompaction(GgufInferenceService.liveStats.contextFraction)) {
                compactNow()
            }

            val history = messages.dropLast(1).map {
                (if (it.isSent) "User: " else "Sam: ") + it.text
            }

            val turn = withContext(Dispatchers.IO) {
                SamConversation.send(
                    userText = text,
                    attachment = file,
                    history = history,
                    recap = recap,
                    onToken = { delta -> partial += delta },
                    onReasoning = { delta -> thinking += delta },
                    mathy = true,
                )
            }

            streaming = false
            partial = ""
            thinking = ""

            if (turn.ok) {
                val reply = AiMessageEntity(text = turn.text, isSent = false)
                messages.add(reply)
                withContext(Dispatchers.IO) { runCatching { dao?.insert(reply) } }
                status = "${turn.backend.label} · %.1f s".format(turn.millis / 1000.0)
            } else {
                status = turn.error ?: "No answer."
            }
        }
    }

    fun startDictation() {
        if (recording || streaming) return
        if (!microphone.isAvailable()) {
            status = microphone.unavailableReason()
            return
        }
        val engine = Dictation.preferred()
        if (engine == null) {
            status = Dictation.unavailableReason()
            return
        }
        recording = true
        micLevel = 0f
        status = "Listening · ${engine.label}"

        scope.launch {
            val pcm = withContext(Dispatchers.IO) {
                microphone.record(onLevel = { level -> micLevel = level })
            }
            recording = false
            if (Dictation.peakLevel(pcm) < 0.01f) {
                status = "Nothing reached the microphone. It is muted or not the selected input."
                return@launch
            }
            status = "Transcribing"
            val result = withContext(Dispatchers.IO) { Dictation.transcribe(pcm) }
            status = if (result.text != null) {
                draft = (draft.trim() + " " + result.text).trim()
                "${result.engine} · %.1f s".format(result.millis / 1000.0)
            } else {
                result.error ?: "Heard nothing."
            }
        }
    }

    fun pickAttachment() {
        val dialog = FileDialog(null as Frame?, "Attach an image", FileDialog.LOAD).apply {
            isMultipleMode = false
            isVisible = true
        }
        val chosen = dialog.files?.firstOrNull() ?: return
        if (!Vision.isSupported(chosen)) {
            status = "${chosen.extension} is not an image format."
            return
        }
        attachment = chosen
    }

    Box(Modifier.fillMaxSize()) {

        // The room Sam is standing in: a deep blue gradient rather than a flat page colour, so the
        // glass bubbles have something to be glass against.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF04060C), Color(0xFF0A1330), Color(0xFF06090F)),
                    ),
                ),
        )

        if (body != null) {
            Image(
                bitmap = body,
                contentDescription = "Sam",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 8.dp)
                    .fillMaxHeight(0.94f)
                    .aspectRatio(520f / 820f),
            )
        } else {
            // No mesh on this machine: a soft glow in its place, not an empty rectangle.
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(accent.copy(alpha = 0.16f), Color.Transparent),
                        center = androidx.compose.ui.geometry.Offset(size.width * 0.72f, size.height * 0.42f),
                        radius = size.minDimension * 0.7f,
                    ),
                    radius = size.minDimension * 0.7f,
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.72f, size.height * 0.42f),
                )
            }
        }

        if (modelOnly) {
            // The button's whole purpose: the conversation step aside and the figure gets the room.
            Box(Modifier.fillMaxSize()) {
                if (body != null) {
                    Image(
                        bitmap = body,
                        contentDescription = "Sam",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxHeight(0.98f).aspectRatio(520f / 820f)
                            .align(Alignment.Center),
                    )
                }
                Column(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(22.dp))
                            .clickableRow { modelOnly = false }
                            .padding(horizontal = 20.dp, vertical = 11.dp),
                    ) {
                        Text("Back to the conversation", fontSize = 12.sp, color = Color.White.copy(alpha = 0.9f))
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {

                // ── Header ───────────────────────────────────────────────────
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SamMark(48.dp, accent)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Sam", fontSize = 21.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Text(
                            "Your AI Assistant",
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.55f),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF38D39F)),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "Online",
                                fontSize = 10.sp,
                                color = Color.White.copy(alpha = 0.65f),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { modelOnly = true }) {
                        Icon(
                            Icons.Filled.Person,
                            "Show only Sam's model",
                            tint = accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    IconButton(onClick = { callOpen = true }) {
                        Icon(
                            Icons.Filled.Call,
                            "Call Sam",
                            tint = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                Icons.Filled.MoreVert,
                                "More",
                                tint = Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Search this conversation") },
                                onClick = { searchOpen = !searchOpen; menuOpen = false },
                            )
                            DropdownMenuItem(
                                text = { Text("Sam settings") },
                                onClick = { settingsOpen = true; menuOpen = false },
                            )
                            DropdownMenuItem(
                                text = { Text("Compact the thread") },
                                onClick = { menuOpen = false; compact() },
                            )
                        }
                    }
                }

                if (searchOpen) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { value ->
                            search = value
                            scope.launch {
                                searchHits = if (value.isBlank()) emptyList() else withContext(Dispatchers.IO) {
                                    runCatching {
                                        AppDatabase.get().aiMessageDao().searchMessages(value)
                                    }.getOrDefault(emptyList())
                                }
                            }
                        },
                        placeholder = { Text("Search this conversation", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                    )
                }

                if (searchHits.isNotEmpty()) {
                    Text(
                        "${searchHits.size} match(es)",
                        fontSize = 11.sp, color = Color.White.copy(alpha = 0.45f),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                    )
                }

                // ── Transcript ───────────────────────────────────────────────
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val shown = if (searchHits.isNotEmpty()) searchHits.sortedBy { it.timestamp } else messages
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        if (shown.isNotEmpty()) {
                            item(key = "day") {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.weight(1f).height(1.dp).background(Color.White.copy(alpha = 0.08f)))
                                    Text(
                                        "Today",
                                        fontSize = 11.sp,
                                        color = Color.White.copy(alpha = 0.42f),
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )
                                    Box(Modifier.weight(1f).height(1.dp).background(Color.White.copy(alpha = 0.08f)))
                                }
                            }
                        }

                        items(shown, key = { it.timestamp.toString() + it.id }) { message ->
                            Bubble(message, accent, colors)
                        }

                        if (partial.isNotEmpty() || thinking.isNotEmpty() || streaming) {
                            item(key = "streaming") {
                                Column(Modifier.fillMaxWidth()) {
                                    if (thinking.isNotEmpty()) {
                                        Text(
                                            thinking.takeLast(THINKING_TAIL),
                                            fontSize = 11.sp,
                                            color = Color.White.copy(alpha = 0.42f),
                                            modifier = Modifier
                                                .widthIn(max = 620.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color.White.copy(alpha = 0.04f))
                                                .padding(10.dp),
                                        )
                                        Spacer(Modifier.height(4.dp))
                                    }
                                    if (partial.isNotEmpty()) {
                                        Bubble(
                                            AiMessageEntity(text = partial, isSent = false),
                                            accent,
                                            colors,
                                            rateable = false,
                                        )
                                    } else if (thinking.isEmpty()) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(
                                                Modifier.size(13.dp), strokeWidth = 2.dp, color = accent,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                "Thinking",
                                                fontSize = 12.sp,
                                                color = Color.White.copy(alpha = 0.45f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                status?.let {
                    Text(
                        it,
                        fontSize = 11.sp,
                        color = Color.White.copy(alpha = 0.45f),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 3.dp),
                    )
                }

                if (metered) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SamMeter(contextFraction, contextTokens, tokenRate, contextWindow, colors) { compact() }
                    }
                }

                attachment?.let { file ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Attached: ${file.name}", fontSize = 11.sp, color = accent)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "remove",
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.4f),
                            modifier = Modifier.clickableRow { attachment = null },
                        )
                    }
                }

                // ── Composer ─────────────────────────────────────────────────
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .border(1.dp, Color.White.copy(alpha = 0.11f), RoundedCornerShape(28.dp))
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickableRow { pickAttachment() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Add, "Attach an image",
                            tint = accent, modifier = Modifier.size(20.dp),
                        )
                    }

                    Spacer(Modifier.width(6.dp))

                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        enabled = !streaming,
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                        cursorBrush = SolidColor(accent),
                        maxLines = 4,
                        modifier = Modifier.weight(1f).padding(vertical = 9.dp),
                        decorationBox = { inner ->
                            Box {
                                if (draft.isEmpty()) {
                                    Text(
                                        "Message Sam...",
                                        fontSize = 14.sp,
                                        color = Color.White.copy(alpha = 0.38f),
                                    )
                                }
                                inner()
                            }
                        },
                    )

                    IconButton(
                        onClick = { if (recording) microphone.stop() else startDictation() },
                        enabled = !streaming,
                    ) {
                        Icon(
                            if (recording) Icons.Filled.Stop else Icons.Filled.Mic,
                            if (recording) "Stop recording" else "Dictate",
                            tint = if (recording) Color(0xFFFF6B6B) else Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(19.dp),
                        )
                    }

                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (streaming) accent.copy(alpha = 0.4f) else accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (streaming) {
                            CircularProgressIndicator(
                                Modifier.size(17.dp), strokeWidth = 2.dp, color = Color.White,
                            )
                        } else {
                            IconButton(onClick = { send() }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send, "Send",
                                    tint = Color.White, modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (callOpen) {
            Box(Modifier.fillMaxSize()) {
                SamCallOverlay(onEnd = { callOpen = false })
            }
        }

        if (settingsOpen) {
            Surface(color = colors.background, modifier = Modifier.fillMaxSize()) {
                SamSettingsPage(onBack = { settingsOpen = false })
            }
        }
    }
}

/** How much of a reasoning trace to show. It can run to thousands of tokens; the tail is the useful end. */
private const val THINKING_TAIL = 600

/** Sam is a single thread, so one key identifies its recap. */
private const val RECAP_KEY = "sam"

/**
 * Sam's round mark: a soft disc with a waveform across it.
 *
 * Drawn rather than shipped as an image so it follows the interface colour and stays sharp at every
 * size. The same shape is the header avatar and the little one beside each of her messages, which
 * is what makes the thread read as one conversation with one speaker.
 */
@Composable
private fun SamMark(size: androidx.compose.ui.unit.Dp, accent: Color) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.55f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val heights = floatArrayOf(0.18f, 0.34f, 0.48f, 0.34f, 0.18f)
            val barWidth = this.size.width * 0.06f
            for (i in heights.indices) {
                val x = this.size.width * (0.26f + 0.12f * i)
                val h = this.size.height * heights[i]
                drawRoundRect(
                    color = accent,
                    topLeft = androidx.compose.ui.geometry.Offset(x, (this.size.height - h) / 2f),
                    size = androidx.compose.ui.geometry.Size(barWidth, h),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f),
                )
            }
        }
    }
}

/**
 * The corner readout on Sam's thread: context ring, tokens spent, live decode rate.
 */
@Composable
private fun SamMeter(
    fraction: Float,
    tokens: Int,
    rate: Double,
    window: Int,
    colors: PrismColors,
    onCompact: () -> Unit,
) {
    val safe = fraction.coerceIn(0f, 1f)
    val ringColor = when {
        safe >= 0.9f -> Color(0xFFFF5A5A)
        safe >= 0.75f -> Color(0xFFFFC24D)
        else -> colors.accent
    }
    Row(
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .clickableRow { onCompact() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 3.dp.toPx()
                drawArc(
                    color = Color.White.copy(alpha = 0.18f),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                if (safe > 0f) {
                    drawArc(
                        color = ringColor,
                        startAngle = -90f,
                        sweepAngle = 360f * safe,
                        useCenter = false,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            Text(
                "${(safe * 100).roundToInt()}%",
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column {
            Text(
                "${NumberFormat.getIntegerInstance().format(tokens)} tok" +
                    if (window > 0) " / ${NumberFormat.getIntegerInstance().format(window)}" else "",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White.copy(alpha = 0.85f),
            )
            Text(
                if (rate > 0.0) "%.1f tok/s".format(rate) else "— tok/s",
                fontSize = 9.sp,
                color = Color.White.copy(alpha = 0.4f),
            )
        }
    }
}

/**
 * One message.
 *
 * The user's side is a lighter glass with a blue read receipt, Sam's is a darker one with her mark
 * beside it and the time under the words. Both are translucent, because the body behind them is
 * the point of the screen and an opaque bubble would cut a hole in it.
 */
@Composable
private fun Bubble(
    message: AiMessageEntity,
    accent: Color,
    colors: PrismColors,
    rateable: Boolean = true,
) {
    var rated by remember(message.timestamp) { mutableStateOf<Boolean?>(null) }
    val time = remember(message.timestamp) { formatTime(message.timestamp) }

    if (message.isSent) {
        Row(
            Modifier.fillMaxWidth().padding(start = 64.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            Column(horizontalAlignment = Alignment.End) {
                Column(
                    Modifier
                        .widthIn(max = 560.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    message.attachmentUri?.let { path ->
                        Text(
                            File(path).name,
                            fontSize = 10.sp,
                            color = Color.White.copy(alpha = 0.5f),
                        )
                        Spacer(Modifier.height(3.dp))
                    }
                    Text(
                        message.text,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = Color.White.copy(alpha = 0.96f),
                    )
                    Spacer(Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        Text(
                            "\u2713\u2713",
                            fontSize = 10.sp,
                            color = accent,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            time,
                            fontSize = 9.sp,
                            color = Color.White.copy(alpha = 0.4f),
                        )
                    }
                }
            }
        }
    } else {
        Row(
            Modifier.fillMaxWidth().padding(end = 48.dp),
            horizontalArrangement = Arrangement.Start,
        ) {
            SamMark(26.dp, accent)
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.Start) {
                Column(
                    Modifier
                        .widthIn(max = 560.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF101A2E).copy(alpha = 0.82f))
                        .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    message.attachmentUri?.let { path ->
                        Text(
                            File(path).name,
                            fontSize = 10.sp,
                            color = Color.White.copy(alpha = 0.5f),
                        )
                        Spacer(Modifier.height(3.dp))
                    }
                    Text(
                        message.text,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = Color.White.copy(alpha = 0.94f),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(time, fontSize = 9.sp, color = Color.White.copy(alpha = 0.38f))
                }

                if (rateable) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                rated = true
                                runCatching {
                                    com.prism.launcher.nora.NoraFeedback.rate(message.text.take(64), true)
                                }
                            },
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(
                                Icons.Filled.ThumbUp, "Good answer",
                                tint = if (rated == true) accent else Color.White.copy(alpha = 0.35f),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                rated = false
                                runCatching {
                                    com.prism.launcher.nora.NoraFeedback.rate(message.text.take(64), false)
                                }
                            },
                            modifier = Modifier.size(26.dp),
                        ) {
                            Icon(
                                Icons.Filled.ThumbDown, "Poor answer",
                                tint = if (rated == false) accent else Color.White.copy(alpha = 0.35f),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a")

private fun formatTime(millis: Long): String = runCatching {
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalTime().format(TIME_FORMAT)
}.getOrDefault("")
