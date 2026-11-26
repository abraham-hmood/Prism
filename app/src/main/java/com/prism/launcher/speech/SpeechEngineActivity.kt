package com.prism.launcher.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.PrismSettings
import com.prism.launcher.nora.IosUi
import com.prism.launcher.speech.engines.SpeechEngineCatalog
import com.prism.launcher.speech.engines.SpeechEngineStore

/**
 * One speech engine other than Kokoro -- Qwen3-TTS, Kitten TTS, Piper and the rest -- laid out the
 * way the Kokoro page is: Speech, Sam's Voice, Emotion, Mesh Sharing, the engine on your meshnet,
 * and Model with its Quality dialog. Which engine is the [EXTRA_ENGINE] id from
 * [SpeechEngineCatalog].
 *
 * An engine this build cannot run still gets its page: it can be downloaded and removed, and the
 * Speech section says plainly what is missing, rather than offering switches that would do nothing.
 */
class SpeechEngineActivity : PrismBaseActivity() {

    companion object {
        const val EXTRA_ENGINE = "engine"

        fun open(context: Context, engineId: String) {
            context.startActivity(Intent(context, SpeechEngineActivity::class.java).putExtra(EXTRA_ENGINE, engineId))
        }
    }

    private lateinit var engine: SpeechEngineCatalog.Engine
    private lateinit var content: LinearLayout

    private lateinit var statusLine: TextView
    private lateinit var voiceRow: TextView
    private lateinit var speedRow: TextView
    private lateinit var modelRow: TextView
    private lateinit var qualityRow: TextView
    private lateinit var activeRow: TextView

    private lateinit var meshHeader: TextView
    private lateinit var meshCard: LinearLayout
    private lateinit var meshFooter: TextView

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            refreshMeshSection()
            handler.postDelayed(this, 2500)
        }
    }
    private val downloadListener: () -> Unit = { handler.post { if (!isFinishing) refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val found = SpeechEngineCatalog.find(intent.getStringExtra(EXTRA_ENGINE).orEmpty())
        if (found == null) { finish(); return }
        engine = found

        val scroll = ScrollView(this).apply {
            setBackgroundColor(IosUi.groupedBackground(this@SpeechEngineActivity))
            isFillViewport = true
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = IosUi.dp(this@SpeechEngineActivity, 16f)
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(scroll)
        title = engine.name

        buildStatusSection()
        buildVoiceSection()
        buildEmotionSection()
        buildSharingSection()
        buildMeshSection()
        buildModelSection()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (!::engine.isInitialized) return
        SpeechEngineStore.addListener(downloadListener)
        refresh()
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        if (::engine.isInitialized) SpeechEngineStore.removeListener(downloadListener)
        super.onPause()
    }

    // -- Speech ---------------------------------------------------------------

    private fun buildStatusSection() {
        content.addView(IosUi.sectionHeader(this, "SPEECH"))
        val card = IosUi.card(this)
        statusLine = TextView(this).apply {
            textSize = 14f
            setTextColor(IosUi.label(this@SpeechEngineActivity))
            val h = IosUi.dp(this@SpeechEngineActivity, 16f)
            val v = IosUi.dp(this@SpeechEngineActivity, 12f)
            setPadding(h, v, h, v)
        }
        card.addView(statusLine)
        card.addView(IosUi.hairline(this))
        activeRow = navRow("Use as Prism's voice", "") { toggleActive() }
        card.addView(activeRow)
        content.addView(card)
        content.addView(IosUi.sectionFooter(this, engine.tagline + " Licence: " + engine.license + "."))
        content.addView(spacer())
    }

    private fun toggleActive() {
        if (SpeechEngineStore.activeId() == engine.id) {
            SpeechEngineStore.activate(SpeechEngineCatalog.find("kokoro")!!)
            Toast.makeText(this, "Speaking with Kokoro-82M again", Toast.LENGTH_SHORT).show()
        } else if (SpeechEngineStore.activate(engine)) {
            Toast.makeText(this, "Prism now speaks with ${engine.name}", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                this,
                engine.unavailable ?: "Download ${engine.name} first, or choose a machine on your meshnet that shares it.",
                Toast.LENGTH_LONG,
            ).show()
        }
        refresh()
    }

    // -- Sam's voice -----------------------------------------------------------

    private fun buildVoiceSection() {
        content.addView(IosUi.sectionHeader(this, "SAM'S VOICE"))
        val card = IosUi.card(this)
        voiceRow = navRow("Voice", "") { pickVoice() }
        card.addView(voiceRow)
        card.addView(IosUi.hairline(this))
        card.addView(navRow(
            "Clone a voice",
            if (engine.cloning) "Record or upload a sample" else "Opens the cloning studio (clones speak through Kokoro)",
        ) { startActivity(Intent(this, VoiceCloningActivity::class.java)) })
        card.addView(IosUi.hairline(this))
        speedRow = navRow("Speed", "") { pickSpeed() }
        card.addView(speedRow)
        card.addView(IosUi.hairline(this))
        card.addView(toggleRow(
            "Speak replies aloud",
            "Read every reply out, not just the ones in a call",
            PrismSettings.getSpeakRepliesAloud(),
        ) { PrismSettings.setSpeakRepliesAloud(it) })
        content.addView(card)
        content.addView(IosUi.sectionFooter(this, "Used whenever ${engine.name} is Prism's voice."))
        content.addView(spacer())
    }

    private fun pickVoice() {
        val voices = SpeechEngineStore.voices(engine)
        if (voices.isEmpty()) {
            Toast.makeText(this, "Download ${engine.name} to see its voices.", Toast.LENGTH_SHORT).show()
            return
        }
        val current = voices.indexOfFirst { it.id == SpeechEngineStore.voice(engine, PrismSettings.VOICE_SPEAKER_SAM) }
        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Sam's voice")
            .setSingleChoiceItems(voices.map { voiceLabel(it) }.toTypedArray(), current) { dialog, which ->
                SpeechEngineStore.setVoice(engine, PrismSettings.VOICE_SPEAKER_SAM, voices[which].id)
                PrismSpeaker.invalidate()
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun voiceLabel(v: SpeechEngineCatalog.Voice): String =
        v.label + " · " + v.language + when (v.female) { true -> " · female"; false -> " · male"; null -> "" }

    private fun pickSpeed() {
        val options = listOf(0.75f, 0.9f, 1.0f, 1.15f, 1.35f, 1.6f)
        val current = options.indexOfFirst { kotlin.math.abs(it - SpeechEngineStore.speed(engine)) < 0.01f }
        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Speed")
            .setSingleChoiceItems(options.map { "${it}×" }.toTypedArray(), current) { dialog, which ->
                SpeechEngineStore.setSpeed(engine, options[which])
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // -- Emotion ----------------------------------------------------------------

    private fun buildEmotionSection() {
        content.addView(IosUi.sectionHeader(this, "EMOTION"))
        val card = IosUi.card(this)
        val tint = android.content.res.ColorStateList.valueOf(IosUi.accent(this))

        fun box(label: String, flag: String) = android.widget.CheckBox(this).apply {
            text = label
            textSize = 15f
            setTextColor(IosUi.label(this@SpeechEngineActivity))
            buttonTintList = tint
            isChecked = SpeechEngineStore.flag(engine, flag)
        }
        val pso = box("Particle Swarm Optimization", "pso")
        val gradient = box("Gradient descent during inference", "gd")
        val psoDetail = detailLine(
            if (engine.nativeEmotion) "${engine.name} performs emotions itself; this adds an acoustic finish on top."
            else "Searches for the pitch, range, pace, loudness and brightness that best match the emotion, then shapes the voice towards it.",
        )
        val gradientDetail = detailLine("Refines the same shaping on each sentence as it is spoken.")
        fun enable(box: android.widget.CheckBox, detail: TextView, on: Boolean) {
            box.isEnabled = on; box.alpha = if (on) 1f else 0.45f; detail.alpha = if (on) 1f else 0.45f
        }
        // One method at a time, as on the Kokoro page.
        if (pso.isChecked && gradient.isChecked) { gradient.isChecked = false; SpeechEngineStore.setFlag(engine, "gd", false) }
        pso.setOnCheckedChangeListener { _, checked ->
            SpeechEngineStore.setFlag(engine, "pso", checked)
            if (checked) { gradient.isChecked = false; SpeechEngineStore.setFlag(engine, "gd", false) }
            enable(gradient, gradientDetail, !checked)
        }
        gradient.setOnCheckedChangeListener { _, checked ->
            SpeechEngineStore.setFlag(engine, "gd", checked)
            if (checked) { pso.isChecked = false; SpeechEngineStore.setFlag(engine, "pso", false) }
            enable(pso, psoDetail, !checked)
        }
        card.addView(pso); card.addView(psoDetail)
        card.addView(IosUi.hairline(this))
        card.addView(gradient); card.addView(gradientDetail)
        enable(gradient, gradientDetail, !pso.isChecked)
        enable(pso, psoDetail, !gradient.isChecked)
        card.addView(IosUi.hairline(this))

        card.addView(box("Breathing sounds in pauses", "breathing").apply {
            setOnCheckedChangeListener { _, checked -> SpeechEngineStore.setFlag(engine, "breathing", checked) }
        })
        card.addView(detailLine("A quiet inhale in each pause long enough to breathe in, and before each new sentence."))
        card.addView(IosUi.hairline(this))

        val emotions = EmotionSteering.ALL
        val chosen = emotions.indexOfFirst { it.id == SpeechEngineStore.testEmotion(engine) }.coerceAtLeast(0)
        val sound = detailLine(emotions[chosen].sound)
        val spinner = com.prism.launcher.PrismSpinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@SpeechEngineActivity, android.R.layout.simple_spinner_dropdown_item, emotions.map { it.label })
            setSelection(chosen)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    SpeechEngineStore.setTestEmotion(engine, emotions[position].id)
                    sound.text = emotions[position].sound
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }
        }
        card.addView(TextView(this).apply {
            text = "Emotion to test"
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(this@SpeechEngineActivity))
        })
        card.addView(spinner)
        card.addView(sound)

        val test = IosUi.tintedButton(this, "Test Emotion")
        test.setOnClickListener { testEmotion(test) }
        card.addView(test, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = IosUi.dp(this@SpeechEngineActivity, 10f)
        })
        content.addView(card)
        content.addView(IosUi.sectionFooter(
            this,
            if (engine.nativeEmotion) "${engine.name} understands emotions natively, so testing needs neither box ticked."
            else "Mark a line with an emotion in brackets -- [angry], (excitedly) -- and ${engine.name} speaks it that way when a method is on.",
        ))
        content.addView(spacer())
    }

    private fun testEmotion(button: View) {
        val emotion = EmotionSteering.ALL.firstOrNull { it.id == SpeechEngineStore.testEmotion(engine) } ?: EmotionSteering.ALL[0]
        val steered = engine.nativeEmotion || SpeechEngineStore.flag(engine, "pso") || SpeechEngineStore.flag(engine, "gd")
        val peer = SpeechEngineStore.remotePeer(engine)
        if (peer == null && !SpeechEngineStore.canSpeak(engine)) {
            Toast.makeText(this, engine.unavailable ?: "Download ${engine.name} first.", Toast.LENGTH_LONG).show()
            return
        }
        if (!steered) Toast.makeText(this, "Neither method is on, so this plays without emotion.", Toast.LENGTH_SHORT).show()
        button.isEnabled = false
        val voice = SpeechEngineStore.voice(engine, PrismSettings.VOICE_SPEAKER_SAM)
        Thread({
            val tts: TtsEngine? = peer?.let { MeshSpeechEngine(it, engine.id, engine.name) }
                ?: SpeechEngineStore.open(engine)?.let { PcmTtsEngine(it, engine.name) }
            runOnUiThread {
                if (tts == null) {
                    button.isEnabled = true
                    Toast.makeText(this, "${engine.name} could not be opened.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                tts.speak(emotion.sample, voice, SpeechEngineStore.speed(engine), null) { error ->
                    button.isEnabled = true
                    if (error != null) Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                    Thread({ Thread.sleep(500); tts.release() }, "prism-tts-test-release").apply { isDaemon = true; start() }
                }
            }
        }, "prism-tts-test").apply { isDaemon = true; start() }
    }

    private fun detailLine(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(IosUi.secondaryLabel(this@SpeechEngineActivity))
        setPadding(IosUi.dp(this@SpeechEngineActivity, 32f), 0, 0, IosUi.dp(this@SpeechEngineActivity, 6f))
    }

    // -- Mesh sharing -------------------------------------------------------------

    private fun buildSharingSection() {
        content.addView(IosUi.sectionHeader(this, "MESH SHARING"))
        val card = IosUi.card(this)
        val onMesh = PrismSettings.getMeshEnabled()
        card.addView(toggleRow(
            "Share ${engine.name} with the mesh",
            if (onMesh) "Trusted devices on this meshnet can speak with this phone's ${engine.name}" else "Join or serve a meshnet to change this",
            SpeechEngineStore.sharing(engine),
            enabled = onMesh,
        ) { checked ->
            SpeechEngineStore.setSharing(engine, checked)
            Toast.makeText(this, if (checked) "Sharing ${engine.name} on the mesh" else "No longer sharing ${engine.name}", Toast.LENGTH_SHORT).show()
            refresh()
        })
        content.addView(card)
        content.addView(IosUi.sectionFooter(
            this,
            "On by default. Shared over the same port as Kokoro (47812), and only while the overall speech sharing switch on the Kokoro page is on.",
        ))
        content.addView(spacer())
    }

    private fun buildMeshSection() {
        meshHeader = IosUi.sectionHeader(this, engine.name.uppercase() + " ON YOUR MESHNET")
        content.addView(meshHeader)
        meshCard = IosUi.card(this)
        content.addView(meshCard)
        meshFooter = IosUi.sectionFooter(
            this,
            "Choosing a machine sends the text to it and plays what comes back. The choice falls back to this phone the moment that machine leaves the mesh.",
        )
        content.addView(meshFooter)
        content.addView(spacer())
    }

    private fun refreshMeshSection() {
        if (!::meshCard.isInitialized) return
        val peers = KokoroMeshShare.withEngine(engine.id)
        val selected = SpeechEngineStore.meshPeer(engine)
        val visible = peers.isNotEmpty()
        val visibility = if (visible) View.VISIBLE else View.GONE
        meshHeader.visibility = visibility; meshCard.visibility = visibility; meshFooter.visibility = visibility
        if (!visible) return
        meshCard.removeAllViews()
        var divider = false
        if (selected.isNotBlank()) {
            meshCard.addView(meshRow("This device", "Use the ${engine.name} installed here instead", false) {
                SpeechEngineStore.setMeshPeer(engine, "")
                refresh(); refreshMeshSection()
            })
            divider = true
        }
        peers.forEach { peer ->
            if (divider) meshCard.addView(IosUi.hairline(this))
            val inUse = peer.peerIp == selected
            meshCard.addView(meshRow(peer.deviceName, if (inUse) "IN USE · shares ${engine.name}" else "Shares ${engine.name} · tap to speak through this machine", inUse) {
                SpeechEngineStore.setMeshPeer(engine, peer.peerIp)
                Toast.makeText(this, "${engine.name} through ${peer.deviceName}", Toast.LENGTH_SHORT).show()
                refresh(); refreshMeshSection()
            })
            divider = true
        }
    }

    private fun meshRow(title: String, detail: String, checked: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        textSize = 16f
        setTextColor(if (checked) IosUi.accent(this@SpeechEngineActivity) else IosUi.label(this@SpeechEngineActivity))
        val h = IosUi.dp(this@SpeechEngineActivity, 16f)
        val v = IosUi.dp(this@SpeechEngineActivity, 14f)
        setPadding(h, v, h, v)
        isClickable = true
        setOnClickListener { onClick() }
        setRowDetail(this, if (checked) "✓ $title" else title, detail)
    }

    // -- Model -------------------------------------------------------------------

    private fun buildModelSection() {
        content.addView(IosUi.sectionHeader(this, "MODEL"))
        val card = IosUi.card(this)
        modelRow = navRow("Download", "") { downloadOrRemove() }
        card.addView(modelRow)
        card.addView(IosUi.hairline(this))
        qualityRow = navRow("Quality", "") { pickQuality() }
        card.addView(qualityRow)
        content.addView(card)
        content.addView(IosUi.sectionFooter(this, "Downloaded from ${engine.home}. Choosing a new quality replaces the installed one once it has finished downloading."))
        content.addView(spacer())
    }

    /** Model size first, then the quantisations published for that size. */
    private fun pickQuality() {
        val models = engine.models
        val selected = SpeechEngineStore.selectedVariant(engine)
        val pad = IosUi.dp(this, 20f)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun caption(text: String) = TextView(this).apply {
            this.text = text; textSize = 13f; setTextColor(IosUi.secondaryLabel(this@SpeechEngineActivity))
        }
        val quantSpinner = com.prism.launcher.PrismSpinner(this)
        var quantOptions: List<SpeechEngineCatalog.Variant> = emptyList()
        var quantLevels: List<String> = emptyList()
        fun fillQuants(model: String, keep: String?) {
            quantOptions = engine.variants.filter { it.model == model }
            // ALL TWELVE LEVELS PLUS THE PUBLISHED BUILDS. A published build downloads as it is; a
            // level the repository does not publish is applied on-device after the download.
            quantLevels = com.prism.launcher.models.DownloadVariants.choices(quantOptions.map { it.quant })
            val saved = SpeechEngineStore.quantLevel(engine)
            quantSpinner.adapter = android.widget.ArrayAdapter(
                this, android.R.layout.simple_spinner_dropdown_item,
                quantLevels.map { level ->
                    val match = quantOptions.firstOrNull { it.quant.equals(level, ignoreCase = true) }
                    when {
                        level == com.prism.launcher.models.DownloadVariants.NONE -> "No quantization"
                        match != null -> "${match.quant} · ${match.approxBytes / 1_000_000} MB"
                        else -> "$level · quantised on this device"
                    }
                },
            )
            val shown = if (saved != com.prism.launcher.models.DownloadVariants.NONE) saved else keep
            quantSpinner.setSelection(quantLevels.indexOfFirst { it.equals(shown, ignoreCase = true) }.coerceAtLeast(0))
        }
        val modelSpinner = com.prism.launcher.PrismSpinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@SpeechEngineActivity, android.R.layout.simple_spinner_dropdown_item, models)
            setSelection(models.indexOf(selected.model).coerceAtLeast(0))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    fillQuants(models[position], selected.quant)
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }
        }
        fillQuants(selected.model, selected.quant)
        box.addView(caption(if (models.size > 1 && engine.runtime == SpeechEngineCatalog.Runtime.PIPER) "Voice model" else "Model"))
        box.addView(modelSpinner)
        box.addView(caption("Quantisation"))
        box.addView(quantSpinner)
        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Quality")
            .setView(box)
            .setPositiveButton("Choose") { _, _ ->
                val chosen = quantLevels.getOrNull(quantSpinner.selectedItemPosition)
                    ?: com.prism.launcher.models.DownloadVariants.NONE
                val published = quantOptions.firstOrNull { it.quant.equals(chosen, ignoreCase = true) }
                val variant = published
                    ?: quantOptions.firstOrNull { it.id == selected.id }
                    ?: quantOptions.maxByOrNull { it.approxBytes }
                    ?: quantOptions.firstOrNull()
                if (variant != null) {
                    SpeechEngineStore.setSelectedVariant(engine, variant)
                    SpeechEngineStore.setQuantLevel(
                        engine,
                        if (variant.quant.equals(chosen, ignoreCase = true) ||
                            chosen == com.prism.launcher.models.DownloadVariants.NONE
                        ) com.prism.launcher.models.DownloadVariants.NONE else chosen,
                    )
                }
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun downloadOrRemove() {
        val running = SpeechEngineStore.download(engine.id)?.takeIf { !it.finished }
        if (running != null) {
            com.prism.launcher.theme.PrismDialogs.Builder(this)
                .setTitle("Stop downloading?")
                .setPositiveButton("Stop") { _, _ -> SpeechEngineStore.cancel(engine.id) }
                .setNegativeButton("Keep going", null)
                .show()
            return
        }
        val installed = SpeechEngineStore.installedVariant(engine)
        val wanted = SpeechEngineStore.selectedVariant(engine)
        if (installed != null && installed.id == wanted.id) {
            com.prism.launcher.theme.PrismDialogs.Builder(this)
                .setTitle("Remove ${engine.name}?")
                .setMessage("This frees ${SpeechEngineStore.installedBytes(engine) shr 20} MB.")
                .setPositiveButton("Remove") { _, _ -> SpeechEngineStore.uninstall(engine); refresh() }
                .setNegativeButton("Keep", null)
                .show()
            return
        }
        SpeechEngineStore.startDownload(
            engine, wanted, SpeechEngineStore.onDeviceLevel(engine, wanted),
        )
        refresh()
    }

    // -- Painting -----------------------------------------------------------------

    private fun refresh() {
        val installed = SpeechEngineStore.installedVariant(engine)
        val wanted = SpeechEngineStore.selectedVariant(engine)
        val download = SpeechEngineStore.download(engine.id)
        val running = download?.takeIf { !it.finished }

        statusLine.text = buildString {
            append("Model: ").append(engine.name)
            if (installed != null) {
                append("\nInstalled: ").append(installed.label)
                append("\nSize: ").append(SpeechEngineStore.installedBytes(engine) shr 20).append(" MB, ")
                append(SpeechEngineStore.voices(engine).size).append(" voice(s)")
            } else {
                append("\nNot installed")
            }
            append("\nSpeaking with: ").append(PrismSpeaker.describeEngine())
            engine.unavailable?.let { append("\n\n").append(it) }
            if (installed != null && engine.runnable && SpeechEngineStore.sharing(engine) &&
                PrismSettings.getMeshEnabled() && PrismSettings.getMeshSpeechSharingEnabled()
            ) {
                append("\n\nThis machine is sharing ${engine.name}")
                if (engine.cloning) append(" and voice cloning")
                append(" with the mesh")
            }
        }
        val active = SpeechEngineStore.activeId() == engine.id && SpeechEngineStore.active().id == engine.id
        setRowDetail(
            activeRow,
            if (active) "✓ Prism's voice" else "Use as Prism's voice",
            when {
                active -> "Tap to go back to Kokoro-82M"
                SpeechEngineStore.usable(engine) -> "Make ${engine.name} the voice for Sam, calls and podcasts"
                !engine.runnable -> "Not available in this build"
                else -> "Download it first"
            },
        )
        setRowDetail(voiceRow, "Voice", SpeechEngineStore.voices(engine).firstOrNull { it.id == SpeechEngineStore.voice(engine, PrismSettings.VOICE_SPEAKER_SAM) }?.let { voiceLabel(it) } ?: "Download to choose")
        setRowDetail(speedRow, "Speed", "${SpeechEngineStore.speed(engine)}×")
        setRowDetail(
            modelRow,
            when {
                running != null -> "Downloading ${engine.name}… ${if (running.total > 0) running.done * 100 / running.total else 0}%"
                installed != null && installed.id == wanted.id -> "Remove"
                else -> "Download"
            },
            when {
                running != null -> buildString {
                    append(running.file)
                    if (running.layerText.isNotBlank()) append(" · ").append(running.layerText)
                    append(" · tap to stop")
                }
                download?.error != null -> "Last attempt failed: ${download.error}"
                installed != null && installed.id == wanted.id -> installed.label
                installed != null -> "Replace ${installed.label} with ${wanted.label} (${wanted.approxBytes / 1_000_000} MB)"
                else -> "${wanted.label} · ${wanted.approxBytes / 1_000_000} MB"
            },
        )
        setRowDetail(
            qualityRow, "Quality",
            wanted.label + SpeechEngineStore.quantLevel(engine).let {
                if (it == com.prism.launcher.models.DownloadVariants.NONE) "" else " · $it on-device"
            },
        )
        refreshMeshSection()
    }

    // -- Row helpers ----------------------------------------------------------------

    private fun navRow(title: String, detail: String, onClick: () -> Unit): TextView = TextView(this).apply {
        textSize = 16f
        setTextColor(IosUi.label(this@SpeechEngineActivity))
        val h = IosUi.dp(this@SpeechEngineActivity, 16f)
        val v = IosUi.dp(this@SpeechEngineActivity, 14f)
        setPadding(h, v, h, v)
        isClickable = true
        setOnClickListener { onClick() }
        setRowDetail(this, title, detail)
    }

    private fun setRowDetail(row: TextView, title: String, detail: String) {
        val spannable = android.text.SpannableStringBuilder(title)
        if (detail.isNotEmpty()) {
            spannable.append("\n").append(detail)
            spannable.setSpan(android.text.style.ForegroundColorSpan(IosUi.secondaryLabel(this)), title.length + 1, spannable.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            spannable.setSpan(android.text.style.RelativeSizeSpan(0.82f), title.length + 1, spannable.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        row.text = spannable
    }

    private fun toggleRow(title: String, detail: String, initial: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val h = IosUi.dp(this@SpeechEngineActivity, 16f)
            val v = IosUi.dp(this@SpeechEngineActivity, 10f)
            setPadding(h, v, h, v)
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.5f
        }
        val text = TextView(this).apply {
            textSize = 16f
            setTextColor(IosUi.label(this@SpeechEngineActivity))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        setRowDetail(text, title, detail)
        val toggle = SwitchCompat(this).apply {
            isChecked = initial
            isEnabled = enabled
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
        row.addView(text)
        row.addView(toggle)
        if (enabled) row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
        return row
    }

    private fun spacer(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, IosUi.dp(this@SpeechEngineActivity, 18f))
    }
}
