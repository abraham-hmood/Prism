package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.desktop.DesktopMicrophone
import com.prism.launcher.sam.SamSettings
import com.prism.launcher.sam.SamVoiceProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Sam's own settings, matching the phone's screen row for row.
 *
 * ## Why it is a page and not another section of Prism Settings
 *
 * The rows here are about one assistant, not about the device: how she sounds, how she behaves and
 * who may train on what she hears. They also lead to their own screens, a voice enrollment in
 * particular, which is a task rather than a switch. Keeping them together is what makes the group
 * legible as Sam rather than as eleven unrelated preferences.
 *
 * ## What is stored where
 *
 * Every value goes through [SamSettings], which is the same store the phone and the headset read.
 * Changing the speaking rate here changes it there, because there is one value and not three.
 */
@Composable
fun SamSettingsPage(onBack: () -> Unit) {
    val colors = LocalPrismColors.current
    var screen by remember { mutableStateOf(SamScreen.ROOT) }

    PageScaffold(
        title = when (screen) {
            SamScreen.ROOT -> "Sam"
            else -> screen.title
        },
        subtitle = when (screen) {
            SamScreen.ROOT -> "Your virtual assistant"
            else -> null
        },
        actions = {
            IconButton(onClick = {
                if (screen == SamScreen.ROOT) onBack() else screen = SamScreen.ROOT
            }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    if (screen == SamScreen.ROOT) "Back to Prism Settings" else "Back to Sam",
                    tint = colors.accent,
                )
            }
        },
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
        ) {
            when (screen) {
                SamScreen.ROOT -> SamRoot(onOpen = { screen = it })
                SamScreen.VOICE -> VoiceProfileScreen()
                SamScreen.RATE -> RateScreen()
                SamScreen.RESPONSIVENESS -> ResponsivenessScreen()
                SamScreen.PERSONALITY -> PersonalityScreen()
                SamScreen.HUMOR -> HumorScreen()
                SamScreen.FORMALITY -> FormalityScreen()
                SamScreen.AVATAR -> AvatarScreen()
                SamScreen.COLOR -> ColorScreen()
                SamScreen.PRIVACY -> PrivacyScreen()
                SamScreen.HISTORY -> HistoryScreen()
            }
        }
    }
}

/** Which screen inside Sam's settings is showing. */
private enum class SamScreen(val title: String) {
    ROOT("Sam"),
    VOICE("Voice Profile"),
    RATE("Speaking Rate"),
    RESPONSIVENESS("Voice Responsiveness"),
    PERSONALITY("Core Personality"),
    HUMOR("Humor Level"),
    FORMALITY("Formality"),
    AVATAR("Avatar Style"),
    COLOR("Interface Color"),
    PRIVACY("Data & Privacy"),
    HISTORY("Conversation History"),
}

@Composable
private fun SamRoot(onOpen: (SamScreen) -> Unit) {
    val colors = LocalPrismColors.current

    SamBrainPanel(settings=true)
    Card {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SamAvatar(56.dp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Sam", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Your virtual assistant",
                    fontSize = 12.sp,
                    color = colors.faint,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (SamVoiceProfile.isEnrolled()) Color(0xFF38D39F) else Color(0xFFFFC24D)),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (SamVoiceProfile.isEnrolled()) "Ready" else "Ready, voice profile not set up",
                        fontSize = 11.sp,
                        color = colors.muted,
                    )
                }
            }
        }
    }

    SectionHeader("Voice")
    Card {
        SamRow(Icons.Filled.Mic, "Voice Profile", voiceValue(), onClick = { onOpen(SamScreen.VOICE) })
        Hairline()
        SamRow(
            Icons.Filled.Tune, "Speaking Rate",
            "%.1fx".format(SamSettings.getSpeakingRate()),
            onClick = { onOpen(SamScreen.RATE) },
        )
        Hairline()
        SamRow(
            Icons.Filled.GraphicEq, "Voice Responsiveness",
            responsivenessLabel(SamSettings.getResponsiveness()),
            onClick = { onOpen(SamScreen.RESPONSIVENESS) },
        )
        Hairline()
        SamSwitchRow(
            icon = Icons.Filled.Waves,
            title = "Hands-Free Mode",
            checked = SamSettings.getHandsFree(),
            onChange = { SamSettings.setHandsFree(it) },
        )
    }
    SectionFooter(
        "Hands-free listens for Sam's wake words without a key or a button. With your voice " +
            "profile set up it also checks that it is you speaking before it answers.",
    )

    SectionHeader("Personality")
    Card {
        SamRow(
            Icons.Filled.EmojiEmotions, "Core Personality",
            SamSettings.PERSONALITIES.firstOrNull { it.first == SamSettings.getPersonality() }?.second
                ?: "Balanced",
            onClick = { onOpen(SamScreen.PERSONALITY) },
        )
        Hairline()
        SamRow(
            Icons.Filled.EmojiEmotions, "Humor Level",
            humorLabel(SamSettings.getHumor()),
            onClick = { onOpen(SamScreen.HUMOR) },
        )
        Hairline()
        SamRow(
            Icons.Filled.Person, "Formality",
            formalityLabel(SamSettings.getFormality()),
            onClick = { onOpen(SamScreen.FORMALITY) },
        )
    }

    SectionHeader("Appearance")
    Card {
        SamRow(
            Icons.Filled.Person, "Avatar Style",
            SamSettings.AVATARS.firstOrNull { it.first == SamSettings.getAvatarStyle() }?.second
                ?: "Realistic",
            onClick = { onOpen(SamScreen.AVATAR) },
        )
        Hairline()
        SamRow(
            Icons.Filled.Palette, "Interface Color",
            "",
            onClick = { onOpen(SamScreen.COLOR) },
            trailing = {
                Box(
                    Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color(SamSettings.getInterfaceColor())),
                )
            },
        )
    }

    SectionHeader("Privacy")
    Card {
        SamRow(Icons.Filled.Shield, "Data & Privacy", "", onClick = { onOpen(SamScreen.PRIVACY) })
        Hairline()
        SamRow(
            Icons.Filled.History, "Conversation History",
            historyLabel(SamSettings.getHistoryDays()),
            onClick = { onOpen(SamScreen.HISTORY) },
        )
    }
    SectionFooter(
        "These settings are shared with Prism on your phone and in your headset. Nothing in this " +
            "section turns training on: that is the switch inside Data & Privacy, and it is off " +
            "unless you turn it on.",
    )
}

@Composable
private fun VoiceProfileScreen() {
    val colors = LocalPrismColors.current
    val scope = rememberCoroutineScope()
    val microphone = remember { DesktopMicrophone() }
    var revision by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var level by remember { mutableStateOf(0f) }

    // Read on every revision so the counts follow a recording without a second copy of the state.
    val counts = remember(revision) {
        SamVoiceProfile.PHRASES.associateWith { SamVoiceProfile.enrolledCount(it) }
    }

    Text(
        "Repeat each phrase three times so Sam learns your voice and can tell when you are the " +
            "one speaking to her. The profile stays on this computer.",
        fontSize = 12.sp,
        color = colors.muted,
        modifier = Modifier.padding(bottom = 10.dp),
    )

    Card {
        Column(Modifier.padding(16.dp)) {
            Text(SamVoiceProfile.summary(), fontSize = 12.sp, color = colors.onSurface)
            if (!microphone.isAvailable()) {
                Spacer(Modifier.height(6.dp))
                Text(microphone.unavailableReason(), fontSize = 11.sp, color = colors.destructive)
            }
        }
    }

    Spacer(Modifier.height(10.dp))

    SamVoiceProfile.PHRASES.forEach { phrase ->
        Card {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("\u201C${phrase.replaceFirstChar { it.uppercase() }}\u201D", fontSize = 14.sp)
                    Text(
                        "${counts[phrase] ?: 0} of ${SamVoiceProfile.REPEATS} recorded",
                        fontSize = 11.sp,
                        color = colors.faint,
                    )
                }
                TextButton(
                    enabled = !busy && microphone.isAvailable(),
                    onClick = {
                        busy = true
                        status = "Recording \u201C" + phrase + "\u201D"
                        scope.launch {
                            val pcm = withContext(Dispatchers.IO) {
                                microphone.recordFor(3, onLevel = { live -> level = live })
                            }
                            val shorts = withContext(Dispatchers.Default) { toShorts(pcm) }
                            val print = SamVoiceProfile.analyze(shorts, 16_000)
                            if (print == null) {
                                status = "Nothing was heard. Check the microphone and try again."
                            } else {
                                SamVoiceProfile.enroll(phrase, print)
                                status = "Saved a sample of \u201C" + phrase + "\u201D"
                                revision++
                            }
                            level = 0f
                            busy = false
                        }
                    },
                ) {
                    Text(if (busy) "Working" else "Record", color = colors.accent, fontSize = 12.sp)
                }
            }
            if (busy) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.divider),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(level.coerceIn(0f, 1f))
                            .height(3.dp)
                            .background(colors.accent),
                    )
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    if (status.isNotBlank()) {
        Text(status, fontSize = 11.sp, color = colors.faint, modifier = Modifier.padding(top = 4.dp))
    }

    Row(Modifier.padding(top = 10.dp)) {
        TextButton(
            enabled = SamVoiceProfile.enrolledCount("sam") > 0 ||
                SamVoiceProfile.enrolledCount("hey sam") > 0 ||
                SamVoiceProfile.enrolledCount("okay sam") > 0,
            onClick = {
                SamVoiceProfile.reset()
                revision++
                status = "The voice profile was cleared. Sam no longer checks who is speaking."
            },
        ) { Text("Reset voice profile", color = colors.destructive, fontSize = 12.sp) }
    }
}

@Composable
private fun RateScreen() {
    val colors = LocalPrismColors.current
    var value by remember { mutableStateOf(SamSettings.getSpeakingRate()) }
    Text(
        "How fast Sam speaks. 1.0 is the voice engine's own rate.",
        fontSize = 12.sp, color = colors.muted,
    )
    Spacer(Modifier.height(18.dp))
    Text("%.1fx".format(value), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = colors.accent)
    Slider(
        value = value,
        onValueChange = { value = it; SamSettings.setSpeakingRate(it) },
        valueRange = 0.5f..2f,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Slower", fontSize = 11.sp, color = colors.faint)
        Text("Faster", fontSize = 11.sp, color = colors.faint)
    }
    SectionFooter(
        "Speech that is generated by a cloud voice or a local engine follows this rate. Text " +
            "answers are unaffected.",
    )
}

@Composable
private fun ResponsivenessScreen() {
    val colors = LocalPrismColors.current
    var value by remember { mutableStateOf(SamSettings.getResponsiveness()) }
    Text(
        "How long Sam waits after you stop talking before she answers. Higher is quicker to " +
            "reply and more likely to interrupt a pause.",
        fontSize = 12.sp, color = colors.muted,
    )
    Spacer(Modifier.height(18.dp))
    Text(
        responsivenessLabel(value),
        fontSize = 30.sp, fontWeight = FontWeight.Bold, color = colors.accent,
    )
    Slider(
        value = value,
        onValueChange = { value = it; SamSettings.setResponsiveness(it) },
        valueRange = 0f..2f,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Deliberate", fontSize = 11.sp, color = colors.faint)
        Text("Eager", fontSize = 11.sp, color = colors.faint)
    }
}

@Composable
private fun PersonalityScreen() {
    val colors = LocalPrismColors.current
    var selected by remember { mutableStateOf(SamSettings.getPersonality()) }
    Text(
        "The tone Sam holds across answers. It shapes wording, not facts.",
        fontSize = 12.sp, color = colors.muted,
    )
    Spacer(Modifier.height(10.dp))
    SamSettings.PERSONALITIES.forEach { (id, label) ->
        Card {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickableRow { selected = id; SamSettings.setPersonality(id) }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
                if (selected == id) Text("Selected", fontSize = 11.sp, color = colors.accent)
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun HumorScreen() {
    val colors = LocalPrismColors.current
    var value by remember { mutableStateOf(SamSettings.getHumor()) }
    Text(
        "How often Sam reaches for a joke. At Serious she stays plain; at Playful she will " +
            "make one when the moment allows.",
        fontSize = 12.sp, color = colors.muted,
    )
    Spacer(Modifier.height(18.dp))
    Text(humorLabel(value), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = colors.accent)
    Slider(
        value = value.toFloat(),
        onValueChange = { value = it.roundToInt(); SamSettings.setHumor(value) },
        valueRange = 0f..3f,
        steps = 2,
    )
}

@Composable
private fun FormalityScreen() {
    val colors = LocalPrismColors.current
    var value by remember { mutableStateOf(SamSettings.getFormality()) }
    Text(
        "Casual speaks the way you do. Formal keeps titles and complete sentences.",
        fontSize = 12.sp, color = colors.muted,
    )
    Spacer(Modifier.height(18.dp))
    Text(formalityLabel(value), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = colors.accent)
    Slider(
        value = value.toFloat(),
        onValueChange = { value = it.roundToInt(); SamSettings.setFormality(value) },
        valueRange = 0f..3f,
        steps = 2,
    )
}

@Composable
private fun AvatarScreen() {
    val colors = LocalPrismColors.current
    var selected by remember { mutableStateOf(SamSettings.getAvatarStyle()) }
    Text(
        "How Sam's body is drawn. The mesh is the same; this changes the material and the light.",
        fontSize = 12.sp, color = colors.muted,
    )
    Spacer(Modifier.height(10.dp))
    SamSettings.AVATARS.forEach { (id, label) ->
        Card {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickableRow { selected = id; SamSettings.setAvatarStyle(id) }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(label, fontSize = 14.sp)
                    Text(
                        when (id) {
                            SamSettings.AVATAR_HOLOGRAM -> "A translucent figure with bright edges"
                            SamSettings.AVATAR_STYLIZED -> "Simplified shading, stronger colour"
                            else -> "The full material and texture"
                        },
                        fontSize = 11.sp,
                        color = colors.faint,
                    )
                }
                if (selected == id) Text("Selected", fontSize = 11.sp, color = colors.accent)
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun ColorScreen() {
    val colors = LocalPrismColors.current
    var selected by remember { mutableStateOf(SamSettings.getInterfaceColor()) }
    val swatches = listOf(
        0xFF4F8BFF, 0xFF35D6C8, 0xFF9B6BFF, 0xFFFF7A9A, 0xFFFFB65A, 0xFF8BE05A,
    ).map { it.toInt() }

    Text(
        "The tint Sam's interface uses: her avatar ring, the live waveform and the send button.",
        fontSize = 12.sp, color = colors.muted,
    )
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        swatches.forEach { argb ->
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(
                        width = if (argb == selected) 3.dp else 1.dp,
                        color = if (argb == selected) Color.White else colors.divider,
                        shape = CircleShape,
                    )
                    .clickableRow { selected = argb; SamSettings.setInterfaceColor(argb) },
            )
        }
    }
}

@Composable
private fun PrivacyScreen() {
    val colors = LocalPrismColors.current
    var training by remember { mutableStateOf(SamSettings.getAllowTraining()) }

    Card {
        Column(Modifier.padding(16.dp)) {
            Text("What Sam keeps", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Conversations are stored on this computer so the thread survives a restart. They " +
                    "are not sent anywhere except to the model you have configured, which is the " +
                    "model that has to read them to answer.",
                fontSize = 12.sp,
                color = colors.muted,
            )
        }
        Hairline()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Allow training on my conversations", fontSize = 14.sp)
                Text(
                    "Off by default. When on, answers and corrections may be used to improve " +
                        "the models on this device.",
                    fontSize = 11.sp,
                    color = colors.faint,
                )
            }
            Switch(
                checked = training,
                onCheckedChange = { training = it; SamSettings.setAllowTraining(it) },
            )
        }
    }
    SectionFooter(
        "Turning this off does not delete anything. Conversation History is where a thread is " +
            "cleared.",
    )
}

@Composable
private fun HistoryScreen() {
    val colors = LocalPrismColors.current
    var days by remember { mutableStateOf(SamSettings.getHistoryDays()) }
    val options = listOf(0 to "Forever", 7 to "7 days", 30 to "30 days", 90 to "90 days", 365 to "1 year")

    Text(
        "How long a conversation is kept before it is cleared.",
        fontSize = 12.sp, color = colors.muted,
    )
    Spacer(Modifier.height(10.dp))
    Card {
        options.forEachIndexed { index, (value, label) ->
            if (index > 0) Hairline()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickableRow { days = value; SamSettings.setHistoryDays(value) }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
                if (days == value) Text("Selected", fontSize = 11.sp, color = colors.accent)
            }
        }
    }
    SectionFooter(
        "A retention period is applied the next time Prism starts. Transcripts older than the " +
            "period are removed then.",
    )
}

// ── Rows ────────────────────────────────────────────────────────────────────

/**
 * One settings row with an icon, a title and its current value.
 *
 * The chevron is drawn at the trailing edge rather than using an icon font, so the row keeps the
 * same weight whatever the platform's icon set does.
 */
@Composable
internal fun SamRow(
    icon: ImageVector,
    title: String,
    value: String,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalPrismColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickableRow(onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = colors.accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(title, fontSize = 14.sp, modifier = Modifier.weight(1f))
        if (value.isNotBlank()) {
            Text(value, fontSize = 11.sp, color = colors.faint)
            Spacer(Modifier.width(8.dp))
        }
        if (trailing != null) {
            trailing()
            Spacer(Modifier.width(8.dp))
        }
        Text("\u203A", fontSize = 18.sp, color = colors.faint)
    }
}

@Composable
private fun SamSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val colors = LocalPrismColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = colors.accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(title, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/**
 * Sam's round mark: a soft disc with a waveform across it.
 *
 * Drawn rather than shipped as an image so it follows the interface colour without a second
 * asset, and so it stays sharp at every size the app draws it.
 */
@Composable
private fun SamAvatar(size: androidx.compose.ui.unit.Dp) {
    val accent = Color(SamSettings.getInterfaceColor())
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.55f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val bars = 5
            val barWidth = this.size.width * 0.055f
            val heights = floatArrayOf(0.22f, 0.42f, 0.58f, 0.42f, 0.22f)
            for (i in 0 until bars) {
                val x = this.size.width * (0.28f + 0.11f * i)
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

// ── Text helpers ───────────────────────────────────────────────────────────

private fun voiceValue(): String = when {
    SamVoiceProfile.isEnrolled() -> "Set up"
    SamVoiceProfile.enrolledCount("sam") == 0 &&
        SamVoiceProfile.enrolledCount("hey sam") == 0 &&
        SamVoiceProfile.enrolledCount("okay sam") == 0 -> "Not set up"
    else -> "In progress"
}

private fun responsivenessLabel(value: Float): String = when {
    value < 0.5f -> "Deliberate"
    value < 1.1f -> "Balanced"
    value < 1.6f -> "Quick"
    else -> "Eager"
}

private fun humorLabel(value: Int): String = when (value) {
    0 -> "Serious"
    1 -> "Occasional"
    2 -> "Frequent"
    else -> "Playful"
}

private fun formalityLabel(value: Int): String = when (value) {
    0 -> "Casual"
    1 -> "Balanced"
    2 -> "Polished"
    else -> "Formal"
}

private fun historyLabel(days: Int): String = when (days) {
    0 -> "Forever"
    7 -> "7 days"
    30 -> "30 days"
    90 -> "90 days"
    365 -> "1 year"
    else -> "$days days"
}

/** 16-bit little-endian PCM, which is what [DesktopMicrophone] returns. */
private fun toShorts(pcm: ByteArray): ShortArray {
    val out = ShortArray(pcm.size / 2)
    var i = 0
    while (i + 1 < pcm.size) {
        val lo = pcm[i].toInt() and 0xFF
        val hi = pcm[i + 1].toInt()
        out[i / 2] = ((hi shl 8) or lo).toShort()
        i += 2
    }
    return out
}
