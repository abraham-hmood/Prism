package com.prism.launcher.messaging

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telephony.SmsManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.prism.launcher.R
import com.prism.launcher.sam.SamCommandPopup
import com.prism.launcher.sam.SamCommands
import com.prism.launcher.sam.SamHelpDialog
import com.prism.launcher.sam.SamSettings
import com.prism.launcher.sam.SamSkin
import com.prism.launcher.databinding.ActivityConversationBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

open class ConversationActivity : AppCompatActivity() {

    companion object {
        /** Sam's pseudo-thread. Nora's lives on NoraChat.THREAD_ID for the same reason. */
        const val SAM_THREAD_ID = -100L

        /** Only reached if a theme somehow declares no prismAccent; matches @color/prism_accent. */
        private const val FALLBACK_ACCENT = 0xFF7C9EFF.toInt()

        /** This screen's hold on Aether's senses (see AetherSenseCapture). */
        private const val SENSE_OWNER = "conversation_stage"

        /** Preferences key for Sam's persisted recap. Sam is one pseudo-thread, so one key. */
        private const val SAM_RECAP_KEY = "sam"

        /** Names Sam's thread to AiManager, so the local model knows whether it still holds it. */
        const val SAM_CONVERSATION_KEY = "sam"

        /** Opens this conversation as a transparent floating window instead of a full screen. */
        const val EXTRA_POPUP = "com.prism.launcher.messaging.POPUP"
    }

    private lateinit var binding: ActivityConversationBinding
    private var threadId: Long = -1
    /** Every thread this conversation is made of. More than one when a group text was split. */
    private var threadIds: List<Long> = emptyList()
    private var address: String = ""
    private val adapter = MessagesAdapter(
        emptyList(),
        onFeedback = { msg, positive -> rateGeneration(msg, positive, keepVisible = true) },
        // Tapping the bubble is an approval. It is the fast path for the common case — most
        // generations a user bothers to look at are ones they are happy with — and it clears the
        // buttons away so the transcript does not stay cluttered with unanswered prompts.
        onBubbleTap = { msg -> rateGeneration(msg, positive = true, keepVisible = false) },
        onBubbleLongPress = { msg -> showFeedbackRow(msg) }
    )
    
    private var selectedMediaUri: Uri? = null
    private var selectedMediaType: String? = null

    // Latest DB-backed messages, cached so the live streaming bubble can be appended on top
    // without fighting the reactive Flow collector in loadAiMessages().
    private var dbMessages: List<MessageInfo> = emptyList()
    private var liveBubble: MessageInfo? = null

    /** Drives Sam's context meter while a reply streams; null when nothing is running. */
    private var samMeterJob: Job? = null

    /** True while a reply is streaming, so a tap on the meter cannot compact mid-answer. */
    @Volatile
    private var samBusy = false

    /** Guards against a second compaction while one is already summarising. */
    @Volatile
    private var compacting = false

    /** Nora's slash-command palette. Created lazily, only in her thread. */
    private var commandPopup: com.prism.launcher.nora.NoraCommandPopup? = null

    /** Sam's slash-command card. Same idea as Nora's, different table of commands. */
    private var samCommandPopup: SamCommandPopup? = null

    /** Aether's slash-command palette. Created lazily, only in her thread. */
    private var aetherCommandPopup: com.prism.launcher.aether.AetherCommandPopup? = null

    /** Aether's 3D backdrop. Non-null only in her thread; every other thread leaves it GONE. */
    private var aetherModel: com.prism.launcher.aether.AetherModelView? = null

    /** True while the model has the screen to itself and the transcript is hidden. */
    private var modelStageVisible = false

    /** True while Sam has the screen to herself and the transcript is put away. */
    private var samModelOnly = false

    /** Back leaves Sam's stage before it leaves the conversation, the same as Aether's. */
    private val exitSamStage = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = setSamStageVisible(false)
    }

    /**
     * Back leaves the model stage before it leaves the conversation. Hiding the transcript is a
     * mode, and backing straight out of a screen the user cannot currently see would feel like the
     * button did something other than what it did.
     */
    private val exitModelStage = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = setModelStageVisible(false)
    }

    private var voice: com.prism.launcher.voice.VoiceInputController? = null

    /**
     * Aether's senses ask for the camera and microphone the first time her stage is shown; whatever
     * was granted opens (she can be only seeing, or only hearing).
     */
    private val sensePermissions = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (modelStageVisible) openAetherSenses(askFirst = false)
    }

    /**
     * Starts listening as soon as microphone access is granted, so the first tap of the mic is
     * not swallowed by the permission dialog.
     */
    private val micPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voice?.start()
        } else {
            Toast.makeText(this, "Dictation needs microphone access.", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * The chat as a borderless window over the app the user was already in.
     *
     * This is not the freeform path: freeform needs a system feature many phones do not advertise
     * and paints a title bar the user did not ask for. A non-dimming floating window gives the
     * same "over the app" result everywhere. The header is removed because it is a title; Back
     * or a tap outside closes the popup.
     */
    private fun configurePopupWindow() {
        window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
        )
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        window.setGravity(android.view.Gravity.CENTER)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val width = (resources.displayMetrics.widthPixels * 0.86f).toInt()
            .coerceAtMost((720f * resources.displayMetrics.density).toInt())
            .coerceAtLeast((300f * resources.displayMetrics.density).toInt())
        val height = (resources.displayMetrics.heightPixels * 0.70f).toInt()
            .coerceAtLeast((420f * resources.displayMetrics.density).toInt())
        window.setLayout(width, height)

        binding.conversationHeader.visibility = android.view.View.GONE
        // The first version left the whole chat transparent, which made it read as loose
        // bubbles sitting on top of the app underneath. Give the floating conversation its own
        // rounded panel, while keeping the area outside the window transparent.
        val density = resources.displayMetrics.density
        val panel = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 26f * density
            setColor(themeColor(R.attr.prismBackground, android.graphics.Color.WHITE))
            setStroke(
                (1f * density).toInt(),
                themeColor(R.attr.prismDivider, android.graphics.Color.TRANSPARENT),
            )
        }
        binding.conversationColumn.background = panel
        binding.conversationColumn.clipToOutline = true
        binding.conversationMessagesList.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        // Keep the composer visually separate from the transcript now that the transcript has a
        // panel again. It is clipped by the column's rounded outline at the bottom corners.
        binding.conversationInputRow.setBackgroundColor(
            themeColor(R.attr.prismSurface, android.graphics.Color.WHITE),
        )
        binding.root.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        window.decorView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        // The long press that opened Sam is still holding when this window first appears. Wait
        // for that gesture to finish before allowing a tap outside to dismiss the popup.
        window.decorView.postDelayed({ if (!isFinishing) setFinishOnTouchOutside(true) }, 500L)
        com.prism.launcher.PopupFrame.install(this, binding.root, resizeFromTop = true)
    }

    private fun renderMessages() {
        val combined = dbMessages + listOfNotNull(liveBubble)
        adapter.samBusy=liveBubble!=null
        adapter.update(combined)
        if (combined.isNotEmpty()) binding.conversationMessagesList.scrollToPosition(combined.size - 1)
    }

    private val isSamThread: Boolean
        get() = threadId == SAM_THREAD_ID || SAM_THREAD_ID in threadIds

    /**
     * The meter only means something when Sam is running a local model. A cloud or mesh reply has
     * no context window on this device, and showing 0% for one would be a number that pretends to
     * measure something it cannot see.
     */
    private fun showSamMeter() {
        val visible = isSamThread &&
            com.prism.launcher.PrismSettings.getAiMode() == com.prism.launcher.PrismSettings.AI_MODE_LOCAL &&
            com.prism.launcher.PrismSettings.getLocalAiModelPath().isNotBlank()
        binding.samContextMeter.visibility = if (visible) android.view.View.VISIBLE else android.view.View.GONE
        if (visible) refreshSamMeter()
    }

    private fun refreshSamMeter() {
        val stats = GgufInferenceService.liveStats
        binding.samContextMeter.update(
            stats.contextFraction,
            stats.contextUsed,
            GgufInferenceService.liveTokensPerSecond,
            stats.contextSize,
        )
    }

    private fun startSamMeter() {
        if (binding.samContextMeter.visibility != android.view.View.VISIBLE) return
        GgufInferenceService.resetLiveStats()
        refreshSamMeter()
        samMeterJob?.cancel()
        samMeterJob = lifecycleScope.launch(Dispatchers.Main) {
            while (isActive) {
                refreshSamMeter()
                delay(250)
            }
        }
    }

    private fun stopSamMeter() {
        samMeterJob?.cancel()
        samMeterJob = null
        refreshSamMeter()
    }

    /**
     * Folds the older part of Sam's thread into a recap, leaving the transcript on screen.
     *
     * ## Why it runs between turns rather than on the meter's tick
     *
     * The meter fills DURING a decode, and the one thing compaction must do on a local model is
     * [GgufInferenceService.resetConversation] -- clearing the context the running reply is still
     * writing into. So the automatic case is triggered at the start of [sendToSam], the first
     * moment the old context is not in use, and the manual case is refused while a reply streams.
     *
     * ## Why the summarisation is a real model call
     *
     * "Compact the context" means "keep what mattered", and deciding that is what the model is
     * for. It costs one extra generation per compaction; the alternative is a prompt truncated
     * from the front by the engine, which drops the intent of the conversation first and the
     * current question last.
     */
    private suspend fun compactSam(manual: Boolean): Boolean {
        if (compacting) return false
        val spoken = dbMessages.filterNot { it.isThinking }.map { it.text.trim() }.filter { it.isNotEmpty() }
        val plan = SamCompaction.plan(spoken)
        if (!plan.canCompact) {
            if (manual) withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@ConversationActivity,
                    "This thread is too short to compact yet.",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            return false
        }

        compacting = true
        return try {
            val summary = AiManager.getResponse(
                this@ConversationActivity,
                SamCompaction.request(plan.older),
                history = emptyList(),
                allowOffload = false,
                plainText = true,
            ).first.trim()
            val failed = summary.isBlank() ||
                summary.startsWith("Error:") ||
                summary.startsWith("P2P Model Error:")
            withContext(Dispatchers.Main) {
                if (failed) {
                    Toast.makeText(
                        this@ConversationActivity,
                        "Could not compact the conversation: ${summary.ifBlank { "nothing came back" }}".take(220),
                        Toast.LENGTH_LONG,
                    ).show()
                } else {
                    SamCompaction.store(SAM_RECAP_KEY, summary, plan.older.size)
                    // The turns this recap replaces are still in the engine's context; keeping
                    // them would pay for the same text twice on every later turn.
                    runCatching { GgufInferenceService.resetConversation() }
                    refreshSamMeter()
                    Toast.makeText(
                        this@ConversationActivity,
                        SamCompaction.describe(plan.older.size),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            !failed
        } finally {
            compacting = false
        }
    }

    // OpenDocument (not GetContent) so the read grant can be persisted -- GetContent's grant is
    // ephemeral and doesn't survive a process restart, which meant any attachment became
    // unreadable (and crashed MessagesAdapter) the next time the app launched.
    private val mediaPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                // Some providers don't support persistable grants; the attachment still works for
                // this session, it just won't survive a restart -- not worth blocking the send over.
            }
            selectedMediaUri = uri
            selectedMediaType = contentResolver.getType(uri)
            binding.attachmentPreviewFrame.visibility = android.view.View.VISIBLE
            try {
                binding.attachmentPreviewImage.setImageURI(uri)
            } catch (e: Exception) {
                binding.attachmentPreviewImage.setImageURI(null)
            }
            binding.conversationSendBtn.visibility = android.view.View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A conversation is a lock gate. Reaching one from a notification or a deep link while
        // Prism is locked has to show the lock, not the transcript.
        if (!com.prism.launcher.lock.PrismLockScope.permit(
                com.prism.launcher.lock.PrismLockScope.Gate.MESSAGES
            )
        ) {
            android.widget.Toast.makeText(this, "Prism is locked", android.widget.Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        binding = ActivityConversationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (intent.getBooleanExtra(EXTRA_POPUP, false)) configurePopupWindow()

        threadId = intent.getLongExtra("thread_id", -1)
        val ids = intent.getLongArrayExtra("thread_ids")?.toList().orEmpty()
        threadIds = if (ids.isEmpty()) listOf(threadId) else ids
        address = intent.getStringExtra("address") ?: "Unknown"

        binding.conversationHeaderName.text = address
        // A previous thread's numbers would be wrong here, and an empty ring that fills as the
        // first reply streams is the honest starting state.
        if (isSamThread) {
            GgufInferenceService.resetLiveStats()
            showSamMeter()
            setUpSamThread()
        }

        // TAPPING THE PILL COMPACTS NOW. The same routine the automatic path uses, so the recap and
        // the engine reset happen identically whether the user or the context window asked for it.
        binding.samContextMeter.setOnClickListener {
            if (samBusy || compacting) {
                Toast.makeText(this, "Wait for this reply to finish first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            lifecycleScope.launch { compactSam(manual = true) }
        }

        binding.conversationMessagesList.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.conversationMessagesList.adapter = adapter
        // A streaming reply's row grows taller with every token (more text -> more wrapped
        // lines), which is itself enough to make DefaultItemAnimator run its "change" cross-fade
        // on every single token even once the row has a stable identity (see the timestamp fix
        // in sendToSam). That subtle fade-per-token still reads as jittery for something meant to
        // flow continuously, so changes are applied instantly here -- inserts/removals (a new
        // message arriving, one being deleted) keep their normal animation either way.
        (binding.conversationMessagesList.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
            ?.supportsChangeAnimations = false

        binding.conversationAttachBtn.setOnClickListener {
            mediaPicker.launch(arrayOf("image/*", "video/*"))
        }

        binding.attachmentRemoveBtn.setOnClickListener {
            selectedMediaUri = null
            binding.attachmentPreviewFrame.visibility = android.view.View.GONE
            if (binding.conversationInput.text.isNullOrBlank()) {
                binding.conversationSendBtn.visibility = android.view.View.GONE
            }
        }

        binding.conversationSendBtn.setOnClickListener {
            val text = binding.conversationInput.text.toString()
            if (text.isNotBlank() || selectedMediaUri != null) {
                sendMessage(text)
            } else if (isSamThread) {
                // The reference keeps the blue waveform button on screen over an empty composer,
                // where it means "talk to her". Nothing to send is exactly that case.
                startActivity(SamCallActivity.intent(this))
            }
        }

        // iMessage-style: the blue send button only appears once there's something to send. Sam's
        // thread keeps it visible, because there it is the waveform button from the reference and
        // an empty field still has a job for it.
        binding.conversationInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.conversationSendBtn.visibility =
                    if (s.isNullOrBlank() && selectedMediaUri == null && !isSamThread) {
                        android.view.View.GONE
                    } else {
                        android.view.View.VISIBLE
                    }
                updateCommandPopup(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        binding.conversationBackBtn.setOnClickListener {
            finish()
        }

        setUpDictation()

        loadMessages()
        if (threadId == com.prism.launcher.nora.NoraChat.THREAD_ID) observeNora()
        if (threadId == com.prism.launcher.aether.AetherChat.THREAD_ID) {
            observeAether()
            setUpAetherBackdrop()
        }
    }

    /**
     * Puts Aether behind her own conversation.
     *
     * Her thread only. The model view is inflated into the layout every thread shares but stays
     * GONE and unloaded elsewhere, so an SMS conversation never pays for the mesh.
     */
    private fun setUpAetherBackdrop() {
        val stage = binding.conversationModelView
        stage.setBackgroundTint(themeColor(R.attr.prismBackground, android.graphics.Color.WHITE))
        stage.setAccent(themeColor(R.attr.prismAccent, FALLBACK_ACCENT))
        stage.activate()
        aetherModel = stage

        // The column paints ?attr/prismBackground across the entire screen, and that is drawn
        // after -- so on top of -- the surface she renders into. Clearing it is the one thing that
        // lets her show through at all. The header and compose row keep their own ?attr/prismSurface,
        // so the chrome stays legible over her instead of floating on a portrait.
        binding.conversationColumn.setBackgroundColor(android.graphics.Color.TRANSPARENT)

        // The wardrobe, beside the call button: her clothes, makeup, hairstyle and hair colour.
        binding.conversationWardrobeBtn.visibility = android.view.View.VISIBLE
        binding.conversationWardrobeBtn.setOnClickListener {
            startActivity(android.content.Intent(this, com.prism.launcher.aether.AetherWardrobeActivity::class.java))
        }

        binding.conversationModelToggle.visibility = android.view.View.VISIBLE
        binding.conversationModelToggle.setOnClickListener {
            setModelStageVisible(!modelStageVisible)
        }
        onBackPressedDispatcher.addCallback(this, exitModelStage)
    }

    /**
     * Opens the immersive stage on a headset build, and answers whether it did.
     *
     * The class is looked up by name rather than referenced: `app/src/main` is compiled for the `phone`
     * flavor too, where `app/src/vr` does not exist, so naming `VrStage` here would fail to compile the
     * phone build. A phone gets null from the lookup and keeps the 2D stage below, unchanged.
     */
    private fun openVrStage(): Boolean = runCatching {
        val stage = Class.forName("com.prism.launcher.vr.VrStage")
        stage.getMethod("launch", android.app.Activity::class.java, Int::class.javaPrimitiveType!!)
            .invoke(null, this, 1) as Boolean
    }.getOrNull() ?: false

    /**
     * Swaps between the screen's two states: a conversation with her standing behind it, and her
     * alone with the conversation put away.
     *
     * THE MESSAGE LIST GOES INVISIBLE, NOT GONE, and that is not interchangeable here. It carries
     * `layout_weight="1"`, so removing it from the layout would collapse the column and drag the
     * compose row -- which holds the very button used to get back -- up underneath the header.
     * INVISIBLE keeps every bound in place and only stops it drawing.
     */
    private fun setModelStageVisible(visible: Boolean) {
        // ON A HEADSET BUILD THIS BUTTON IS A DOOR, NOT A TOGGLE. VR_IMPLEMENTATION.md's Phase 2 hands
        // the stage to an OpenXR session instead: the same press that fills a phone's screen with her
        // city starts an immersive session with it. When the launch succeeds this returns here, so the
        // transcript stays put behind a session that is covering it anyway -- and when there is no VR
        // side (a phone), the lookup answers false and everything below runs exactly as before.
        if (visible && openVrStage()) return

        modelStageVisible = visible
        binding.conversationMessagesList.visibility =
            if (visible) android.view.View.INVISIBLE else android.view.View.VISIBLE
        aetherModel?.setInteractive(visible)
        exitModelStage.isEnabled = visible
        // Her senses: open exactly while she is shown instead of the conversation.
        if (visible) openAetherSenses(askFirst = true) else com.prism.launcher.aether.AetherSenseCapture.release(SENSE_OWNER)

        binding.conversationModelToggle.imageTintList = android.content.res.ColorStateList.valueOf(
            if (visible) themeColor(R.attr.prismAccent, FALLBACK_ACCENT)
            else themeColor(R.attr.prismTextPrimary, android.graphics.Color.DKGRAY)
        )
        binding.conversationModelToggle.contentDescription =
            if (visible) "Show the conversation" else "View Aether"

        if (visible) {
            // An open keyboard eats half the screen under adjustResize, which is half of her.
            aetherCommandPopup?.dismiss()
            (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.hideSoftInputFromWindow(binding.conversationInput.windowToken, 0)
        }
    }

    /**
     * Opens Aether's live senses on the camera and microphone chosen in Settings (see
     * [com.prism.launcher.aether.AetherSenseCapture]). [askFirst]: request whichever permission is
     * missing first; the result comes back here without asking again.
     */
    private fun openAetherSenses(askFirst: Boolean) {
        val capture = com.prism.launcher.aether.AetherSenseCapture
        val missing = buildList {
            if (!capture.hasCameraPermission(this@ConversationActivity)) add(android.Manifest.permission.CAMERA)
            if (!capture.hasMicPermission(this@ConversationActivity)) add(android.Manifest.permission.RECORD_AUDIO)
        }
        if (askFirst && missing.isNotEmpty()) {
            sensePermissions.launch(missing.toTypedArray())
            return
        }
        capture.acquire(this, SENSE_OWNER)
    }

    private fun themeColor(attr: Int, fallback: Int): Int {
        val value = android.util.TypedValue()
        if (!theme.resolveAttribute(attr, value, true)) return fallback
        return if (value.resourceId != 0) ContextCompat.getColor(this, value.resourceId) else value.data
    }

    /**
     * A dictated message is sent immediately in an AI conversation and left for review in an SMS
     * one.
     *
     * The distinction is the point of the feature rather than a detail of it. Talking to Sam or
     * Nora is a request-and-answer loop, so making the user press send after speaking adds a step
     * to every turn for nothing. A text message goes to a person and cannot be recalled, and
     * speech recognition mishears names and numbers routinely — so those land in the box and wait
     * to be read.
     *
     * The submit action is the send button's own click, not a copy of the send logic, so a
     * dictated message goes down exactly the path a typed one does.
     */
    /**
     * The call button, on the three threads that can hold a conversation.
     *
     * Hidden rather than disabled on an SMS thread: there is no version of "call" that Prism could
     * offer there, so a greyed-out control would only raise a question it cannot answer. The three
     * AI threads get it because each of them can be spoken to and can speak back, in its own voice.
     */
    private fun setUpCallButton(isAiThread: Boolean) {
        val button = binding.conversationCallBtn
        if (!isAiThread) {
            button.visibility = android.view.View.GONE
            return
        }

        val speaker = when (threadId) {
            com.prism.launcher.nora.NoraChat.THREAD_ID -> com.prism.launcher.PrismSettings.VOICE_SPEAKER_NORA
            com.prism.launcher.aether.AetherChat.THREAD_ID -> com.prism.launcher.PrismSettings.VOICE_SPEAKER_AETHER
            else -> com.prism.launcher.PrismSettings.VOICE_SPEAKER_SAM
        }
        val name = when (threadId) {
            com.prism.launcher.nora.NoraChat.THREAD_ID -> com.prism.launcher.nora.NoraChat.DISPLAY_NAME
            com.prism.launcher.aether.AetherChat.THREAD_ID -> "Aether"
            else -> "Sam"
        }

        button.visibility = android.view.View.VISIBLE
        button.setOnClickListener {
            startActivity(
                if (threadId == SAM_THREAD_ID) {
                    SamCallActivity.intent(this)
                } else {
                    com.prism.launcher.speech.CallModeActivity.intentFor(this, speaker, name)
                }
            )
        }
    }

    /**
     * Sam's own header, backdrop and composer.
     *
     * Called only for her thread. Every other conversation keeps the plain centred title and the
     * opaque background it had, so an SMS thread is not dressed up as an assistant.
     */
    private fun setUpSamThread() {
        val density = resources.displayMetrics.density
        val accent = SamSettings.getInterfaceColor()

        binding.conversationHeaderName.visibility = android.view.View.GONE
        binding.samHeaderGroup.visibility = android.view.View.VISIBLE
        binding.samHeaderName.text = "Sam"
        // The header is a child of the column LinearLayout, so its params must be the column's
        // type. A RelativeLayout.LayoutParams here is cast away at measure time and crashes.
        binding.conversationHeader.layoutParams =
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                (88 * density).toInt(),
            )
        binding.conversationMoreBtn.visibility = android.view.View.VISIBLE
        binding.conversationModelOnlyBtn.visibility = android.view.View.VISIBLE
        (binding.conversationCallBtn.layoutParams as android.widget.RelativeLayout.LayoutParams)
            .marginEnd = (46 * density).toInt()

        binding.samBackdrop.visibility =
            if (SamSettings.getShowFemaleModel()) android.view.View.VISIBLE else android.view.View.GONE
        binding.samBackdrop.accent = accent
        binding.samBackdrop.mode = SamBackdropView.Mode.CONVERSATION
        binding.conversationColumn.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        binding.conversationMessagesList.setBackgroundColor(android.graphics.Color.TRANSPARENT)

        // Everything below comes from the selected theme, so this same screen is a dark room on a
        // dark theme and a light page on a light one. Sam's own interface colour is kept for her
        // accents, and the ink on top of it is chosen by luminance because that colour can be
        // anything the user picked.
        val skin = SamSkin
        val surface = skin.surface(this)
        val text = skin.text(this)
        val muted = skin.muted(this)
        val raised = skin.raised(this)
        // The composer and its two round buttons sit over her, not over a card, so they need the
        // card's opaque colour: [raised] is a tint for things on a card and would let her through.
        val card = skin.card(this)
        val divider = skin.divider(this)
        val onAccent = skin.contrastOn(accent)
        val ink = android.content.res.ColorStateList.valueOf(text)
        val accentInk = android.content.res.ColorStateList.valueOf(accent)

        binding.conversationHeader.setBackgroundColor(surface)
        binding.samHeaderName.setTextColor(text)
        binding.samHeaderSubtitle.setTextColor(muted)
        binding.samHeaderStatus.setTextColor(muted)
        binding.samHeaderAvatar.imageTintList = accentInk
        binding.conversationBackBtn.imageTintList = accentInk
        binding.conversationMoreBtn.setBackground(skin.rounded(this, raised, 20f, divider))
        binding.conversationMoreBtn.imageTintList = ink
        binding.conversationModelOnlyBtn.setBackground(skin.rounded(this, raised, 20f, divider))
        binding.conversationModelOnlyBtn.imageTintList = accentInk
        binding.conversationCallBtn.imageTintList = accentInk

        val composer = binding.conversationInputRow
        composer.background = skin.rounded(this, card, 30f, divider)
        (composer.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
            setMargins(
                (10 * density).toInt(), (4 * density).toInt(),
                (10 * density).toInt(), (12 * density).toInt(),
            )
        }
        binding.conversationInput.background = null
        binding.conversationInput.hint = "Message Sam..."
        binding.conversationInput.setTextColor(text)
        binding.conversationInput.setHintTextColor(muted)

        binding.conversationAttachBtn.setBackground(skin.circle(this, card))
        binding.conversationAttachBtn.imageTintList = ink
        binding.conversationMicBtn.setBackground(skin.circle(this, card))
        binding.conversationMicBtn.imageTintList = ink
        binding.conversationSendBtn.setBackground(skin.circle(this, accent))
        binding.conversationSendBtn.setImageResource(R.drawable.ic_sam_waveform_24)
        binding.conversationSendBtn.imageTintList =
            android.content.res.ColorStateList.valueOf(onAccent)
        binding.conversationSendBtn.visibility = android.view.View.VISIBLE

        applySamWindowChrome()

        adapter.samStyle = true
        adapter.notifyDataSetChanged()

        binding.conversationMoreBtn.setOnClickListener { showSamMenu(it) }
        binding.conversationModelOnlyBtn.setOnClickListener { setSamStageVisible(!samModelOnly) }
        onBackPressedDispatcher.addCallback(this, exitSamStage)
    }

    /**
     * Swaps between the conversation and Sam alone.
     *
     * The list goes INVISIBLE rather than GONE for the same reason Aether's stage does: it carries
     * the column's only layout weight, and removing it would drag the composer up under the header.
     */
    private fun setSamStageVisible(visible: Boolean) {
        samModelOnly = visible
        binding.conversationMessagesList.visibility =
            if (visible) android.view.View.INVISIBLE else android.view.View.VISIBLE
        binding.conversationInputRow.visibility =
            if (visible) android.view.View.GONE else android.view.View.VISIBLE
        binding.attachmentPreviewFrame.visibility = android.view.View.GONE
        // The meter sits in the column too. Left up while she is alone it would be a small
        // clickable patch in front of the part of the screen the turn gesture needs.
        if (visible) binding.samContextMeter.visibility = android.view.View.GONE
        if (!visible) showSamMeter()
        binding.samBackdrop.visibility = android.view.View.VISIBLE
        binding.samBackdrop.mode =
            if (visible) SamBackdropView.Mode.MODEL_ONLY else SamBackdropView.Mode.CONVERSATION
        exitSamStage.isEnabled = visible
        binding.conversationModelOnlyBtn.imageTintList =
            android.content.res.ColorStateList.valueOf(
                if (visible) SamSkin.text(this) else SamSettings.getInterfaceColor(),
            )
        binding.conversationModelOnlyBtn.contentDescription =
            if (visible) "Show the conversation" else "Show only Sam"

        if (visible) {
            SamSettings.setShowFemaleModel(true)
            (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.hideSoftInputFromWindow(binding.conversationInput.windowToken, 0)
        }
    }

    /** The header's overflow: the two things that are about the screen rather than the thread. */
    private fun showSamMenu(anchor: android.view.View) {
        val menu = android.widget.PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "Voice call")
        menu.menu.add(0, 2, 1, if (samModelOnly) "Show the conversation" else "Show only Sam")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> startActivity(SamCallActivity.intent(this))
                2 -> setSamStageVisible(!samModelOnly)
            }
            true
        }
        menu.show()
    }

    private fun setUpDictation() {
        val isAiThread = threadId == SAM_THREAD_ID ||
            threadId == com.prism.launcher.nora.NoraChat.THREAD_ID ||
            threadId == com.prism.launcher.aether.AetherChat.THREAD_ID

        setUpCallButton(isAiThread)

        voice = com.prism.launcher.voice.VoiceInputController(
            micButton = binding.conversationMicBtn,
            input = binding.conversationInput,
            autoSubmit = if (isAiThread) {
                { binding.conversationSendBtn.performClick() }
            } else {
                null
            }
        ).apply {
            permissionRequester = {
                micPermission.launch(com.prism.launcher.voice.VoiceInputController.PERMISSION)
            }
        }
    }

    override fun onDestroy() {
        // SpeechRecognizer holds a binding to an out-of-process service and an open microphone
        // session; neither survives this activity usefully.
        voice?.release()
        voice = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // GLSurfaceView parks its render thread and (without preserveEGLContextOnPause) its
        // context on pause; it will not draw again until this pairing is honoured.
        aetherModel?.onResume()
        // The base class repaints the system bars from the theme on every resume, so Sam's window
        // has to be re-applied after it rather than only in onCreate.
        if (isSamThread) applySamWindowChrome()
    }

    /**
     * The window around her thread: bars and the ground behind them, in the selected theme.
     *
     * Re-applied on every resume because the base class repaints the window from the theme, and the
     * theme can have been changed while this conversation was behind Settings.
     */
    private fun applySamWindowChrome() = com.prism.launcher.sam.SamSkin.applyWindow(window, this)

    override fun onPause() {
        // A PopupWindow outlives its activity's visibility and leaks the window token if it is
        // still showing when the activity goes away.
        commandPopup?.dismiss()
        samCommandPopup?.dismiss()
        aetherCommandPopup?.dismiss()
        aetherModel?.onPause()
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        // AetherService now runs in its own process -- see AetherIpcProtocol's doc comment for
        // why this conversation otherwise would not see AetherChatState updates at all. Only
        // bound for the Aether thread; every other thread type has nothing to do with it.
        if (threadId == com.prism.launcher.aether.AetherChat.THREAD_ID) {
            com.prism.launcher.aether.AetherIpcClient.bind(this)
            // Back on screen with her stage up: her senses reopen (they close whenever this stops).
            if (modelStageVisible) openAetherSenses(askFirst = false)
        }
    }

    override fun onStop() {
        if (threadId == com.prism.launcher.aether.AetherChat.THREAD_ID) {
            // Never while the screen is not shown: the camera and microphone close with it.
            com.prism.launcher.aether.AetherSenseCapture.release(SENSE_OWNER)
            com.prism.launcher.aether.AetherIpcClient.unbind(this)
        }
        super.onStop()
    }

    private fun loadMessages() {
        lifecycleScope.launch(Dispatchers.IO) {
            when (threadId) {
                SAM_THREAD_ID -> loadAiMessages()
                com.prism.launcher.nora.NoraChat.THREAD_ID -> loadNoraMessages()
                com.prism.launcher.aether.AetherChat.THREAD_ID -> loadAetherMessages()
                MessagingPageView.RELAYED_THREAD_ID -> loadRelayedMessages()
                else -> loadSmsMessages()
            }
        }
    }

    /**
     * A conversation that belongs to another device.
     *
     * Read from the relayed inbox rather than from this phone's SMS provider, because these texts were
     * never on this phone's radio -- they arrived over the meshnet from a device the user trusts.
     */
    private suspend fun loadRelayedMessages() {
        val relayed = com.prism.launcher.messaging.SmsRelay.threads(
            com.prism.launcher.trusted.TrustedMessages.inboxRoot()
        )[address].orEmpty()

        val loaded = relayed.sortedBy { it.receivedAt }.map {
            MessageInfo(it.body, isSent = it.outgoing, timestamp = it.receivedAt)
        }
        withContext(Dispatchers.Main) {
            dbMessages = loaded
            renderMessages()
        }
    }

    /**
     * Sends into a relayed conversation, through the device that owns it.
     *
     * This phone may not be the one with that line -- the conversation could have come from a second
     * phone, or from a tablet with its own SIM. So the reply goes back to whichever device relayed it
     * and that device puts it on its radio, which is the same path the desktop uses.
     */
    private fun sendRelayed(text: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val owner = com.prism.launcher.messaging.SmsRelay.threads(
                com.prism.launcher.trusted.TrustedMessages.inboxRoot()
            )[address].orEmpty().maxByOrNull { it.receivedAt }?.fromDevice.orEmpty()

            val sent = if (owner.isBlank()) {
                false
            } else {
                com.prism.launcher.trusted.TrustedMessages.sendThrough(owner, address, text)
            }
            loadRelayedMessages()
            if (!sent) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        this@ConversationActivity,
                        "Saved here, but the device that owns this conversation could not be reached.",
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    /**
     * Nora's transcript is a flat JSON file rather than a Room table, so there is no reactive
     * Flow to collect -- it is re-read whenever it changes. See NoraChatStore for why.
     */
    private suspend fun loadNoraMessages() {
        val entries = com.prism.launcher.nora.NoraChatStore.load(this@ConversationActivity)
        val messages = entries.map {
            MessageInfo(
                it.text,
                it.isSent,
                it.attachmentUri?.let { u -> Uri.parse(u) },
                it.attachmentType,
                timestamp = it.timestamp,
                feedbackToken = it.feedbackToken,
                feedback = it.feedback,
                showFeedback = it.showFeedback
            )
        }
        withContext(Dispatchers.Main) {
            dbMessages = if (messages.isEmpty()) {
                listOf(
                    MessageInfo(
                        com.prism.launcher.nora.NoraChat.greeting(this@ConversationActivity),
                        isSent = false
                    )
                )
            } else {
                messages
            }
            renderMessages()
        }
    }

    /** Same rationale as [loadNoraMessages] -- a flat JSON transcript, re-read on change rather than a reactive Flow. */
    private suspend fun loadAetherMessages() {
        val entries = com.prism.launcher.aether.AetherChatStore.load(this@ConversationActivity)
        val messages = entries.map {
            MessageInfo(it.text, it.isSent, it.attachmentUri?.let { u -> Uri.parse(u) }, it.attachmentType, timestamp = it.timestamp)
        }
        withContext(Dispatchers.Main) {
            dbMessages = if (messages.isEmpty()) {
                listOf(MessageInfo(com.prism.launcher.aether.AetherChat.greeting(this@ConversationActivity), isSent = false))
            } else {
                messages
            }
            renderMessages()
        }
    }

    private suspend fun loadAiMessages() {
        val dao = com.prism.launcher.AppDatabase.get().aiMessageDao()
        dao.getAllMessages().collect { entities ->
            val messages = entities.map {
                MessageInfo(it.text, it.isSent, it.attachmentUri?.let { Uri.parse(it) }, it.attachmentType, timestamp = it.timestamp)
            }
            withContext(Dispatchers.Main) {
                dbMessages = messages
                renderMessages()
            }
        }
    }

    private suspend fun loadSmsMessages() {
        val messages = mutableListOf<MessageInfo>()
        val uri = Uri.parse("content://sms/")
        val projection = arrayOf("_id", "type", "body", "date")
        // A group split across several system threads is read as one conversation here, which is
        // what the merged row on the Messages page promised when it was tapped.
        val ids = threadIds.ifEmpty { listOf(threadId) }
        val selection = "thread_id IN (" + ids.joinToString(",") { "?" } + ")"
        val selectionArgs = ids.map { it.toString() }.toTypedArray()

        try {
            contentResolver.query(uri, projection, selection, selectionArgs, "date ASC")?.use { cursor ->
                val typeIdx = cursor.getColumnIndex("type")
                val bodyIdx = cursor.getColumnIndex("body")
                val dateIdx = cursor.getColumnIndex("date")
                while (cursor.moveToNext()) {
                    val type = cursor.getInt(typeIdx)
                    val body = cursor.getString(bodyIdx) ?: ""
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis()
                    messages.add(MessageInfo(body, type == 2, timestamp = date))
                }
            }
        } catch (e: Exception) { e.printStackTrace() }

        withContext(Dispatchers.Main) {
            adapter.update(messages)
            if (messages.isNotEmpty()) binding.conversationMessagesList.scrollToPosition(messages.size - 1)
        }
    }

    private fun sendMessage(text: String) {
        // A slash command is an instruction to this screen rather than something said to her, so
        // it runs here and never becomes a message. Left in the transcript it would be sent to the
        // model on the next turn and answered as if it were conversation.
        if (isSamThread && text.trimStart().startsWith("/")) {
            binding.conversationInput.text.clear()
            commandPopup?.dismiss()
            samCommandPopup?.dismiss()
            binding.attachmentPreviewFrame.visibility = android.view.View.GONE
            selectedMediaUri = null
            runSamCommand(text.trim())
            return
        }

        // The message itself is the searchable body -- for a message, what was said IS the content,
        // unlike a page where the title stands in for it. The conversation is the uri so that every
        // message in one thread collapses onto that thread when the history is compacted.
        if (text.isNotBlank()) {
            com.prism.launcher.history.PrismHistory.record(
                kind = com.prism.launcher.history.PrismHistory.Kind.MESSAGE,
                title = text.take(120),
                uri = "conversation:" + address,
                text = text,
                source = address,
            )
        }

        val uri = selectedMediaUri
        val type = selectedMediaType
        commandPopup?.dismiss()
        aetherCommandPopup?.dismiss()

        // Reset UI
        binding.conversationInput.text.clear()
        selectedMediaUri = null
        binding.attachmentPreviewFrame.visibility = android.view.View.GONE

        when (threadId) {
            SAM_THREAD_ID -> sendToSam(text, uri, type)
            com.prism.launcher.nora.NoraChat.THREAD_ID -> sendToNora(text)
            com.prism.launcher.aether.AetherChat.THREAD_ID -> sendToAether(text)
            MessagingPageView.RELAYED_THREAD_ID -> sendRelayed(text)
            else -> sendSms(text, uri)
        }
    }

    /**
     * Nora generates on the Default dispatcher (she is CPU-bound, not IO-bound) and reports
     * progress into the live bubble, because a still image takes tens of seconds and a clip
     * takes minutes. A silent UI for that long reads as a hang.
     */
    /**
     * Hands the turn to [com.prism.launcher.nora.NoraService].
     *
     * Generation takes tens of seconds for a still and minutes for a clip, and running that in
     * this activity's lifecycleScope meant navigating away -- or rotating the phone -- cancelled
     * it mid-flight. The service writes the finished reply straight into the transcript, so a
     * generation that completes while this screen is closed still lands in the conversation.
     */
    private fun sendToNora(text: String) {
        val ctx = this@ConversationActivity
        lifecycleScope.launch(Dispatchers.IO) {
            com.prism.launcher.nora.NoraChatStore.append(
                ctx,
                com.prism.launcher.nora.NoraChatStore.Entry(text, isSent = true)
            )
            loadNoraMessages()
            withContext(Dispatchers.Main) {
                com.prism.launcher.nora.NoraService.sendChat(ctx, text)
            }
        }
    }

    /** Hands the turn to [com.prism.launcher.aether.AetherService] -- same rationale as [sendToNora]. */
    private fun sendToAether(text: String) {
        val ctx = this@ConversationActivity
        lifecycleScope.launch(Dispatchers.IO) {
            com.prism.launcher.aether.AetherChatStore.append(
                ctx,
                com.prism.launcher.aether.AetherChatStore.Entry(text, isSent = true)
            )
            loadAetherMessages()
            withContext(Dispatchers.Main) {
                com.prism.launcher.aether.AetherService.sendChat(ctx, text)
            }
        }
    }

    /** Mirrors the service's generation state into the live bubble -- same shape as [observeNora]. */
    private fun observeAether() {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                launch {
                    com.prism.launcher.aether.AetherChatState.status.collect { status ->
                        liveBubble = when {
                            !com.prism.launcher.aether.AetherChatState.busy.value -> null
                            status.isBlank() -> MessageInfo(
                                "Aether is thinking",
                                isSent = false,
                                isThinking = true,
                                thinkingLabel = com.prism.launcher.aether.AetherChat.DISPLAY_NAME
                            )
                            else -> MessageInfo(status, isSent = false)
                        }
                        renderMessages()
                    }
                }
                launch {
                    com.prism.launcher.aether.AetherChatState.revision.collect {
                        withContext(Dispatchers.IO) { loadAetherMessages() }
                    }
                }
            }
        }
    }

    /**
     * Records a rating and hands it to the service to apply.
     *
     * The two halves are deliberately separate. Writing the rating is instant and must never
     * fail — it is a statement about what the user thinks, and the UI has to reflect it whether
     * or not the brain is free to act on it. Applying it needs exclusive access to the
     * connectome, so it goes through [com.prism.launcher.nora.NoraService], which declines if
     * training is running and leaves the rating pending for the next opportunity.
     *
     * @param keepVisible false when the gesture was a bubble tap, which means "I'm happy, stop
     *        asking me". True when a thumb was pressed explicitly, so the latched state stays
     *        on screen and can be changed.
     */
    private fun rateGeneration(msg: MessageInfo, positive: Boolean, keepVisible: Boolean) {
        if(isSamThread && msg.feedbackToken==null) {
            if(liveBubble==null && !msg.isThinking) lifecycleScope.launch {
                val ok=withContext(Dispatchers.IO) { runCatching {
                    com.prism.launcher.sam.SamBrain.rate(msg.text,positive,msg.timestamp)
                }.getOrDefault(false) }
                Toast.makeText(this@ConversationActivity,if(ok) "Feedback saved" else "No matching local memory",Toast.LENGTH_SHORT).show()
            }
            return
        }
        val token = msg.feedbackToken ?: return
        val ctx = this@ConversationActivity
        val value = if (positive) 1 else -1

        // Re-affirming a rating already on record changes nothing about what the user thinks, so
        // it must not deliver a second dose of reinforcement. Changing one's mind does — an
        // up-to-down flip is new information and goes through the full path below. Without this,
        // idly tapping an approved image several times would over-potentiate its pathway and
        // over-count its words in the generation bias.
        if (msg.feedback == value) {
            lifecycleScope.launch(Dispatchers.IO) {
                com.prism.launcher.nora.NoraChatStore.setFeedback(
                    ctx, token, feedback = null, showFeedback = keepVisible
                )
                loadNoraMessages()
            }
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            com.prism.launcher.nora.NoraChatStore.setFeedback(
                ctx, token, feedback = value, showFeedback = keepVisible
            )
            val accepted = com.prism.launcher.nora.NoraFeedback.rate(token, positive)
            loadNoraMessages()
            withContext(Dispatchers.Main) {
                if (accepted) {
                    com.prism.launcher.nora.NoraService.sendFeedback(ctx, token, positive)
                } else {
                    // The trace was pushed out by later generations. Say so rather than leaving
                    // a latched thumb that silently did nothing to her.
                    Toast.makeText(
                        ctx,
                        "That one's too far back for me to learn from now.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    /** Long press: bring the thumbs back so a rating can be given or changed. */
    private fun showFeedbackRow(msg: MessageInfo) {
        val token = msg.feedbackToken ?: return
        val ctx = this@ConversationActivity
        lifecycleScope.launch(Dispatchers.IO) {
            com.prism.launcher.nora.NoraChatStore.setFeedback(
                ctx, token, feedback = null, showFeedback = true
            )
            loadNoraMessages()
        }
    }

    /**
     * Shows the slash-command palette while the user is typing a command.
     *
     * Only in Nora's and Aether's threads: an SMS conversation has no commands, and a menu
     * popping up over a message that happens to start with a slash would be an obstruction
     * rather than a help.
     */
    /**
     * Does what a typed slash command asks for.
     *
     * Unknown commands are refused out loud instead of being handed to the model: Sam guessing at
     * "/clera" would teach the user that the slash means nothing in particular.
     */
    private fun runSamCommand(typed: String) {
        val command = SamCommands.find(typed)
        if (command == null) {
            Toast.makeText(this, "Sam does not know that one. Try /help.", Toast.LENGTH_SHORT).show()
            return
        }
        when (command.trigger) {
            "/help" -> SamHelpDialog(this).show()
            "/call" -> startActivity(SamCallActivity.intent(this))
            "/model" -> setSamStageVisible(!samModelOnly)
            "/settings" -> startActivity(
                android.content.Intent(this, com.prism.launcher.sam.SamSettingsActivity::class.java),
            )
            "/clear" -> lifecycleScope.launch(Dispatchers.IO) {
                com.prism.launcher.AppDatabase.get().aiMessageDao().deleteAll()
            }
        }
    }

    private fun updateCommandPopup(text: String) {
        when (threadId) {
            com.prism.launcher.nora.NoraChat.THREAD_ID -> {
                val popup = commandPopup ?: com.prism.launcher.nora.NoraCommandPopup(this).also {
                    it.onCommandChosen = { command ->
                        // Commands that take a prompt get a trailing space so the user can keep
                        // typing; the rest are complete as they stand.
                        val insert = if (command.takesPrompt) "${command.trigger} " else command.trigger
                        binding.conversationInput.setText(insert)
                        binding.conversationInput.setSelection(insert.length)
                    }
                    commandPopup = it
                }
                popup.update(binding.conversationInputRow, text)
            }
            com.prism.launcher.aether.AetherChat.THREAD_ID -> {
                val popup = aetherCommandPopup ?: com.prism.launcher.aether.AetherCommandPopup(this).also {
                    it.onCommandChosen = { command ->
                        val insert = if (command.takesPrompt) "${command.trigger} " else command.trigger
                        binding.conversationInput.setText(insert)
                        binding.conversationInput.setSelection(insert.length)
                    }
                    aetherCommandPopup = it
                }
                popup.update(binding.conversationInputRow, text)
            }
            SAM_THREAD_ID -> {
                val popup = samCommandPopup ?: SamCommandPopup(this).also { fresh ->
                    fresh.onCommandChosen = { command ->
                        // Every command here is complete as typed, so choosing it runs it rather
                        // than making the user press send afterwards.
                        binding.conversationInput.text.clear()
                        runSamCommand(command.trigger)
                    }
                    samCommandPopup = fresh
                }
                popup.update(binding.conversationInputRow, text)
            }
            else -> return
        }
    }

    /** Mirrors the service's generation state into the live bubble. */
    private fun observeNora() {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                launch {
                    com.prism.launcher.nora.NoraChatState.status.collect { status ->
                        liveBubble = when {
                            !com.prism.launcher.nora.NoraChatState.busy.value -> null
                            status.isBlank() -> MessageInfo(
                                "Nora is thinking",
                                isSent = false,
                                isThinking = true,
                                thinkingLabel = com.prism.launcher.nora.NoraChat.DISPLAY_NAME
                            )
                            else -> MessageInfo(status, isSent = false)
                        }
                        renderMessages()
                    }
                }
                launch {
                    // Any change to the stored transcript -- including one written while this
                    // screen was closed -- triggers a reload.
                    com.prism.launcher.nora.NoraChatState.revision.collect {
                        withContext(Dispatchers.IO) { loadNoraMessages() }
                    }
                }
            }
        }
    }

    private fun sendToSam(text: String, uri: Uri?, mime: String?) {
        lifecycleScope.launch(Dispatchers.IO) {
            samBusy = true
            withContext(Dispatchers.Main) { startSamMeter() }
            val db = com.prism.launcher.AppDatabase.get()
            val dao = db.aiMessageDao()

            // 1. Save User Message
            dao.insert(AiMessageEntity(text = text, isSent = true, attachmentUri = uri?.toString(), attachmentType = mime))

            // 2. Show a live "thinking" placeholder until the first token streams back
            //
            // One timestamp for this whole reply's live bubble (thinking -> reasoning -> answer),
            // reused on every MessageInfo built below instead of each picking up its own default
            // System.currentTimeMillis(). MessagesAdapter's DiffUtil keys identity on
            // MessageInfo.timestamp (see its own doc comment); a fresh timestamp per token made
            // every single token look like a brand-new message, so RecyclerView removed the old
            // bubble and inserted a new one on every token instead of updating the text in place
            // -- the visible "clear, then reappear" flicker. A stable timestamp makes every token
            // a content update on the SAME row, which streams smoothly instead.
            val liveBubbleTimestamp = System.currentTimeMillis()
            withContext(Dispatchers.Main) {
                liveBubble = MessageInfo("Sam is thinking", isSent = false, isThinking = true, timestamp = liveBubbleTimestamp)
                renderMessages()
            }

            // 3. Get AI Response (Text + Optional Media Attachment), streaming into the live bubble.
            // A reasoning model's <think> trace (GGUF only) streams into the same bubble first —
            // replacing the "is thinking" placeholder — then the real answer replaces that in turn.
            val accumulatedAnswer = StringBuilder()
            val accumulatedReasoning = StringBuilder()
            // DERIVED FROM THE STORED MESSAGES rather than accumulated separately. The conversation
            // is already persisted, already ordered and already marks who spoke, so a second copy
            // kept alongside it could only ever disagree with it -- and would start empty after a
            // restart, which is exactly when remembering matters.
            //
            // The live bubble is excluded: it holds the placeholder or a half-streamed reply, and
            // the model must not be given its own unfinished sentence as context.
            //
            // THE WHOLE CONVERSATION, with who said each line. Blank lines (a picture with no
            // caption) are left out here exactly as the compaction plan leaves them out, so the
            // count of lines a recap covers lines up with this list.
            val spokenSoFar = dbMessages.filterNot { it.isThinking }.filter { it.text.isNotBlank() }
            val dialogSoFar = spokenSoFar.map { it.text }
            val speakersSoFar = spokenSoFar.map { it.isSent }

            // AUTO-COMPACTION, at the seam between turns: when the last turn ended near the top of
            // the window, or when the whole conversation -- which a replay sends in one prompt --
            // would no longer fit. Either way the recap has to be in place before the prompt is
            // built rather than after the engine has truncated it.
            val coveredSoFar = SamCompaction.foldedTurns(SAM_RECAP_KEY)
            if (ChatContext.shouldCompact(
                    dialogSoFar.drop(coveredSoFar), SamCompaction.recap(SAM_RECAP_KEY), persona = "",
                )
            ) {
                compactSam(manual = false)
            }

            val response = try {
                AiManager.getResponse(
                this@ConversationActivity, text, uri,
                onToken = { delta ->
                    accumulatedAnswer.append(delta)
                    runOnUiThread {
                        liveBubble = MessageInfo(accumulatedAnswer.toString(), isSent = false, timestamp = liveBubbleTimestamp)
                        renderMessages()
                    }
                },
                onReasoning = { delta ->
                    accumulatedReasoning.append(delta)
                    runOnUiThread {
                        liveBubble = MessageInfo(accumulatedReasoning.toString(), isSent = false, timestamp = liveBubbleTimestamp)
                        renderMessages()
                    }
                },
                history = dialogSoFar,
                recap = SamCompaction.recap(SAM_RECAP_KEY),
                conversationKey = SAM_CONVERSATION_KEY, samStamp=liveBubbleTimestamp,
                editor=(this@ConversationActivity as? SamPopupActivity)?.workspace,
                speakers = speakersSoFar,
                assistantName = "Sam",
                recapCovers = SamCompaction.foldedTurns(SAM_RECAP_KEY),
                )
            } finally {
                // The meter is a live view of a decode that has finished; the last snapshot stays
                // visible so the user can still see what the turn cost.
                samBusy = false
                withContext(Dispatchers.Main) { stopSamMeter() }
            }
            val (aiText, aiMedia) = response
            val (mediaUrl, mediaType) = aiMedia

            // 3b. GgufInferenceService.lastLoadDegradedMode reflects whatever load just happened
            // (or was reused) to produce this response — accurate here, not before step 3, since
            // loading itself happens inside AiManager.getResponse. A one-shot Toast rather than
            // annotating aiText itself, so a transient "this reply came from swap" note never
            // gets baked into persisted chat history.
            val degradedMode = GgufInferenceService.lastLoadDegradedMode
            if (degradedMode != GgufInferenceService.DegradedMode.NONE) {
                val note = if (degradedMode == GgufInferenceService.DegradedMode.FULL_SWAP)
                    "Sam is running fully from Prism Swap (not enough free RAM) — responses will be slower."
                else
                    "Sam is running in a reduced-memory mode (Prism Swap mitigation) — responses may be slower."
                runOnUiThread { Toast.makeText(this@ConversationActivity, note, Toast.LENGTH_LONG).show() }
            }

            // 4. Save AI Response, then drop the live bubble — the DB Flow picks up the real row.
            //
            // UNLESS IT IS A FAILURE RATHER THAN AN ANSWER. Every backend reports its failures as
            // text with one of these prefixes; storing that as Sam's reply made it look like the
            // model had answered, and worse, the next turn fed the error back in as "what Sam said
            // before". The message is shown once and not persisted.
            val failure = aiText.trim()
            val isFailure = failure.startsWith("Error:") || failure.startsWith("P2P Model Error:")
            if (isFailure) {
                withContext(Dispatchers.Main) {
                    liveBubble = null
                    renderMessages()
                    Toast.makeText(this@ConversationActivity, failure, Toast.LENGTH_LONG).show()
                }
                return@launch
            }

            dao.insert(AiMessageEntity(
                text = aiText,
                isSent = false, timestamp=liveBubbleTimestamp,
                attachmentUri = mediaUrl,
                attachmentType = mediaType
            ))
            withContext(Dispatchers.Main) {
                liveBubble = null
                renderMessages()
            }
        }
    }

    private fun sendSms(text: String, uri: Uri?) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.SEND_SMS), 101)
            return
        }
        try {
            val smsManager = getSystemService(SmsManager::class.java)
            val recipients = smsRecipients()
            if (uri == null) {
                // A group thread has more than one canonical address. SmsManager takes one at a
                // time and there is no public group-MMS send API, so the message goes to each
                // participant and the toast says how many. This is what makes a group text send
                // at all here; a single address is still the ordinary path.
                recipients.forEach { recipient ->
                    smsManager.sendTextMessage(recipient, null, text, null, null)
                }
                Toast.makeText(
                    this,
                    if (recipients.size > 1) "Sent to ${recipients.size} recipients" else "Message Sent",
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                // THE TEXT GOES, THE ATTACHMENT DOES NOT, AND THE USER IS TOLD SO. The old code
                // showed "MMS feature simulation: Multi-media sent" and a second "Message Sent"
                // toast without sending anything -- a success message for a message that never
                // left the device. Sending a real MMS needs a PDU built to the carrier's spec and
                // is not implemented; saying so is the honest behaviour.
                recipients.forEach { recipient ->
                    smsManager.sendTextMessage(recipient, null, text, null, null)
                }
                Toast.makeText(
                    this,
                    if (recipients.size > 1) {
                        "Text sent to ${recipients.size} recipients — MMS attachments are not " +
                            "supported yet, so the attachment was not sent"
                    } else {
                        "Text sent — MMS attachments are not supported yet, so the attachment was not sent"
                    },
                    Toast.LENGTH_LONG,
                ).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Every canonical address in this thread, with [address] as the fallback.
     *
     * `content://mms-sms/conversations/{id}/recipients` is the only public view of a group's
     * membership. Some OEM telephony providers do not implement it; a failed query must not stop
     * the message from going to the address the thread was opened with.
     */
    private fun smsRecipients(): List<String> {
        val found = mutableListOf<String>()
        // Every thread the conversation is made of, so a group that arrived split still sends to
        // everyone in it rather than to the newest thread's subset.
        val ids = threadIds.ifEmpty { listOf(threadId) }.filter { it > 0 }
        for (id in ids) {
            runCatching {
                contentResolver.query(
                    Uri.parse("content://mms-sms/conversations/$id/recipients"),
                    arrayOf("address"),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val index = cursor.getColumnIndex("address")
                    while (cursor.moveToNext()) {
                        val value = if (index >= 0) cursor.getString(index) else null
                        if (!value.isNullOrBlank()) found.add(value)
                    }
                }
            }
        }
        if (found.isEmpty() && address.isNotBlank()) {
            // The fallback is the joined display name, which is only a single address for a
            // one-to-one thread. Splitting it keeps a group from being sent to a literal
            // "Alice, Bob" address if the provider refused the recipients query.
            address.split(",").map { it.trim() }.filter { it.isNotBlank() }.forEach { found.add(it) }
        }
        return found.distinct()
    }
}

data class MessageInfo(
    val text: String,
    val isSent: Boolean,
    val mediaUri: Uri? = null,
    val mediaType: String? = null,
    val isThinking: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
    /** Who the "… is thinking" placeholder names. Sam is the default; Nora uses her own. */
    val thinkingLabel: String = "Sam",
    /**
     * Nora only. Identifies the feedback trace this message's image came from; null on
     * everything else, which is what suppresses the thumbs on ordinary messages.
     */
    val feedbackToken: String? = null,
    /** 0 unrated, +1 approved, -1 rejected. */
    val feedback: Int = 0,
    /** Whether the thumbs are currently on screen for this message. */
    val showFeedback: Boolean = false
)

