package com.prism.launcher.messaging

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.widget.PopupMenu
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings
import com.prism.launcher.databinding.ActivitySamCallBinding
import com.prism.launcher.sam.SamSettings
import com.prism.launcher.sam.SamVoiceProfile
import com.prism.launcher.speech.PrismSpeaker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A spoken conversation with Sam.
 *
 * ## It is a call, not dictation with the answers read out
 *
 * Listen, think, speak, listen again. The microphone is open only while it is Sam's turn to hear
 * you: a recogniser left running through her reply records the reply, which is both useless and a
 * privacy problem. [finishTurn] is the single place a turn advances, so one completion cannot
 * start two listens.
 *
 * ## She answers the person who asked, not the room
 *
 * Being on the call is the answer to "who is talking to her", so nothing said here needs a wake
 * word; the wake words belong to starting a conversation with her, not to every sentence inside
 * one. A wake word said on a call is still recognised, but only as a greeting ([onResults]).
 *
 * ## Silence is not a reason to keep listening
 *
 * A recogniser announces every start with the system's listening tone, so restarting it the moment
 * it timed out meant a beep every few seconds for as long as a quiet room was on screen. Two
 * silent turns now stop it, and the ring wakes it again.
 *
 * ## Without a speech recogniser
 *
 * A device with no on-device recogniser gets a screen that says so and a disabled microphone. It
 * does not pretend to listen, and it does not fall back to a cloud recogniser behind the user's
 * back: a call hands over whole conversations.
 */
class SamCallActivity : PrismBaseActivity() {

    private lateinit var binding: ActivitySamCallBinding
    private var recognizer: SpeechRecognizer? = null
    private var state = State.IDLE
    private var muted = false
    private var speaking = false
    private val history = mutableListOf<String>()

    private val main = Handler(Looper.getMainLooper())

    /** A listen waiting to start, so a burst of callbacks cannot queue two of them. */
    private var listenTask: Runnable? = null

    /** The watchdog that ends a spoken turn the engine never finished, cleared when it does. */
    private var speechWatchdog: Runnable = Runnable {}

    /**
     * True while this call believes the recogniser service holds a session for it.
     *
     * The service allows one, and a session that is still open makes the next start fail rather
     * than queue. Tracking it locally is what lets the call cancel before it starts, instead of
     * starting into a busy service and reading the refusal as silence.
     */
    private var sessionOpen = false

    /** Consecutive listens that heard nothing. A quiet room is not an error to retry forever. */
    private var silentTurns = 0

    /**
     * Consecutive listens the recogniser refused to start.
     *
     * Separate from [silentTurns] because it means the opposite thing: silence is a microphone that
     * works and a room that is quiet, a refusal is a service that will not run. Retrying the second
     * forever is what a call would do instead of telling the user to tap the ring.
     */
    private var refusedTurns = 0

    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) listen() else {
            setStatus("Microphone access is needed for a call")
            state = State.UNAVAILABLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySamCallBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyTheme()

        val accent = SamSettings.getInterfaceColor()
        binding.samCallBackdrop.accent = accent
        binding.samCallBackdrop.mode = SamBackdropView.Mode.CALL
        binding.samCallRing.ring = true
        binding.samCallRing.accent = accent
        binding.samCallMini.accent = accent
        binding.samCallMini.level = 0.2f
        binding.samCallRing.level = 0.2f

        binding.samCallBack.setOnClickListener { hangUp() }
        binding.samCallMute.setOnClickListener { toggleMute() }
        binding.samCallEnd.setOnClickListener { hangUp() }
        binding.samCallMore.setOnClickListener { showMenu(it) }
        // The ring is the microphone, so tapping it starts listening again after silence stopped it.
        binding.samCallRing.isClickable = true
        binding.samCallRing.contentDescription = "Start listening"
        binding.samCallRing.setOnClickListener { wake() }

        if (!canListen()) {
            setStatus(
                "This device has no on-device speech recogniser, so a call cannot hear you. " +
                    "You can still use the chat."
            )
            state = State.UNAVAILABLE
            binding.samCallMute.isEnabled = false
            binding.samCallMute.alpha = 0.4f
            return
        }

        // Her voice loads in the background while the user is still being asked for the
        // microphone, so the first reply is not the one that pays for it.
        Thread({ PrismSpeaker.prewarm() }, "sam-call-warmup").start()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            setStatus("Microphone permission is needed")
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            listen()
        }
    }

    override fun onResume() {
        super.onResume()
        // The base class repaints the window from the theme on every resume, and the theme can have
        // changed while this screen was behind Settings.
        applyTheme()
    }

    /**
     * The call, painted in the selected theme.
     *
     * The layout's XML colours are a dark fallback, because the same file has to inflate before any
     * theme is known. Everything visible is set here: the ground, the text on it, the monogram, and
     * the two controls. Sam's own accent still colours the disc and the equaliser ring, because
     * that is her interface colour from her settings and not the app's.
     */
    private fun applyTheme() {
        val accent = SamSettings.getInterfaceColor()
        val onAccent = com.prism.launcher.sam.SamSkin.contrastOn(accent)
        binding.samCallRoot.setBackgroundColor(com.prism.launcher.sam.SamSkin.background(this))
        binding.samCallName.setTextColor(com.prism.launcher.sam.SamSkin.text(this))
        binding.samCallSubtitle.setTextColor(com.prism.launcher.sam.SamSkin.muted(this))
        binding.samCallStatus.setTextColor(com.prism.launcher.sam.SamSkin.text(this))
        binding.samCallMonogram.background =
            com.prism.launcher.sam.SamSkin.circle(this, accent)
        binding.samCallMonogram.setTextColor(onAccent)
        binding.samCallMute.background = com.prism.launcher.sam.SamSkin.circle(
            this, com.prism.launcher.sam.SamSkin.card(this),
            com.prism.launcher.sam.SamSkin.divider(this),
        )
        binding.samCallMute.imageTintList = android.content.res.ColorStateList.valueOf(
            com.prism.launcher.sam.SamSkin.text(this),
        )
        binding.samCallEnd.background = com.prism.launcher.sam.SamSkin.circle(this, accent)
        binding.samCallEnd.imageTintList = android.content.res.ColorStateList.valueOf(onAccent)
        binding.samCallBack.imageTintList = android.content.res.ColorStateList.valueOf(
            com.prism.launcher.sam.SamSkin.text(this),
        )
        binding.samCallMore.imageTintList = android.content.res.ColorStateList.valueOf(
            com.prism.launcher.sam.SamSkin.text(this),
        )
        com.prism.launcher.sam.SamSkin.applyWindow(window, this)
    }

    /** Whether this device can hear a call at all, with the on-device guarantee where it exists. */
    private fun canListen(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        } else {
            SpeechRecognizer.isRecognitionAvailable(this)
        }
    }.getOrDefault(false)

    // ── The loop ────────────────────────────────────────────────────────────

    /**
     * The one recogniser this call uses.
     *
     * It used to be created and destroyed on every turn. Creating one binds an out-of-process
     * service and takes the microphone, so doing that once per turn both announced itself with the
     * system's listening tone and could overlap the previous instance's teardown, which is the
     * freeze that came with speaking.
     */
    private fun ensureRecognizer(): SpeechRecognizer? {
        recognizer?.let { return it }
        val made = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } else {
                SpeechRecognizer.createSpeechRecognizer(this)
            }
        }.getOrElse {
            PrismLogger.logError(TAG, "Could not create a speech recogniser", it)
            setStatus("The speech recogniser could not be started")
            state = State.UNAVAILABLE
            return null
        }
        made.setRecognitionListener(listener)
        recognizer = made
        return made
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = setStatus("Listening...")
        override fun onRmsChanged(rmsdB: Float) {
            val level = ((rmsdB + 2f) / 12f).coerceIn(0.12f, 1f)
            binding.samCallRing.level = level
            binding.samCallMini.level = level
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = setStatus("...")
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onResults(results: Bundle?) {
            // A reused recogniser can deliver the previous listen's result after the call has moved
            // on. Acting on it would answer a sentence she has already answered.
            if (state != State.LISTENING) return
            val said = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
                .trim()
            sessionOpen = false
            if (said.isEmpty()) {
                onSilence()
                return
            }
            silentTurns = 0
            refusedTurns = 0
            // A wake word said on a call is a greeting, not something to answer as a request.
            val request = SamVoiceProfile.stripWakeWord(said)
            if (request.isBlank()) {
                // Just her name. Answering "yes" is what makes the wake word useful on its own.
                say("Yes?")
            } else {
                think(request)
            }
        }

        override fun onError(error: Int) {
            // AN ERROR FROM A LISTEN THIS CALL HAS ALREADY LEFT. Muting, leaving the screen and
            // answering a result all cancel the microphone, and the cancel arrives here as
            // ERROR_CLIENT a moment later. Restarting listening on that was the whole freeze: the
            // retry called cancel again, which produced another ERROR_CLIENT, and the microphone
            // was never open long enough to hear anything. The turn that is no longer listening
            // does not get to move the call on.
            if (state != State.LISTENING) return
            sessionOpen = false
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onSilence()

                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    setStatus("Microphone access is needed for a call")
                    state = State.UNAVAILABLE
                }

                // A recogniser still finishing the previous listen cannot start another. Waiting is
                // the whole fix; retrying immediately is how it stayed stuck. Giving up after a few
                // is the other half: a service that refuses every start would otherwise be retried
                // for as long as the screen is open.
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_CLIENT,
                SpeechRecognizer.ERROR_SERVER -> refused("Recogniser error $error")

                else -> refused("Recogniser error $error")
            }
        }
    }

    private fun listen() {
        if (state == State.ENDED || state == State.UNAVAILABLE) return
        if (muted) {
            setStatus("Muted")
            state = State.MUTED
            return
        }
        listenTask?.let { main.removeCallbacks(it) }
        listenTask = null

        val instance = ensureRecognizer() ?: return

        // CANCEL, THEN WAIT, THEN START. The on-device recogniser service allows one session per
        // app, and a session opened by anything else in Prism -- the assistant, a dictation strip,
        // an earlier call -- makes every start fail with "capacity is full" until it is released.
        // Cancel is what releases it. Cancelling and starting in the same instant was the other
        // half of the bug: the start landed while the service was still tearing the old session
        // down, it aborted the new one, and the error that came back looked like an empty room.
        //
        // Checked BEFORE this call marks a session open, or every listen would cancel the session
        // it had just claimed and queue itself again, which is a loop that never starts one.
        if (sessionOpen) {
            sessionOpen = false
            // Not LISTENING, so the error this cancel reports is dropped in [listener] rather than
            // being read as silence and answered with another listen.
            state = State.IDLE
            runCatching { instance.cancel() }
            listenSoon(CANCEL_SETTLE_MS)
            return
        }

        state = State.LISTENING
        sessionOpen = true
        speaking = false
        setStatus("Listening...")
        binding.samCallRing.level = 0.35f
        binding.samCallMini.level = 0.35f

        runCatching {
            instance.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
            )
        }.onFailure {
            PrismLogger.logError(TAG, "Could not start listening", it)
            setStatus("Listening could not start")
            listenSoon(2_000)
        }
    }

    /**
     * Starts a listen after [delayMs], replacing any listen already queued.
     *
     * Replacing means removing: the old callback used to stay on the queue while its successor was
     * posted, so a few refusals in a row became a dozen listens all firing, each fighting the other
     * for the one session the recogniser service has.
     */
    private fun listenSoon(delayMs: Long) {
        if (state == State.ENDED || state == State.UNAVAILABLE || state == State.MUTED) return
        listenTask?.let { main.removeCallbacks(it) }
        val task = Runnable { listenTask = null; listen() }
        listenTask = task
        main.postDelayed(task, delayMs)
    }

    /**
     * A listen that could not start. Waits, and after a few in a row stops trying.
     *
     * The state leaves LISTENING before anything else, so the error this attempt may still report
     * cannot queue a second retry on top of this one.
     */
    private fun refused(reason: String) {
        PrismLogger.logWarning(TAG, reason)
        refusedTurns++
        // THROW THE BINDING AWAY. The on-device service keeps one session per binding and answers
        // a start it cannot accept with an error rather than a queue, so retrying on the same
        // recognizer repeats the same refusal forever. Destroying it releases that session; the
        // next listen binds a new one. This is what the call never did, which is why a screenshot
        // of it showed "Listening..." over a microphone that was not open.
        runCatching { recognizer?.destroy() }
        recognizer = null
        state = State.IDLE
        if (refusedTurns >= REFUSED_TURNS_LIMIT) {
            setStatus("Tap the ring to try again")
            binding.samCallRing.level = 0.12f
            binding.samCallMini.level = 0.12f
            return
        }
        listenSoon(1_500L * refusedTurns)
    }

    /**
     * What a timed-out or empty listen means, which is usually "the room is quiet".
     *
     * The recogniser used to be restarted the instant it timed out. Every start plays the system's
     * listening tone, so a quiet room meant that tone every few seconds for as long as this screen
     * was open. Two silent turns stop it, and the ring starts it again.
     */
    private fun onSilence() {
        // The microphone worked; it just had nothing to hear.
        refusedTurns = 0
        silentTurns++
        if (silentTurns >= SILENT_TURNS_LIMIT) {
            state = State.IDLE
            setStatus("Tap the ring when you want to talk")
            binding.samCallRing.level = 0.12f
            binding.samCallMini.level = 0.12f
        } else {
            listenSoon(1_200)
        }
    }

    /** Starts listening again after silence stopped it. */
    private fun wake() {
        if (state == State.UNAVAILABLE || state == State.ENDED) return
        if (state == State.SPEAKING || state == State.THINKING) return
        if (muted) {
            // Tapping while muted would otherwise only report that it is muted again.
            setStatus("Unmute to talk")
            return
        }
        silentTurns = 0
        refusedTurns = 0
        listen()
    }

    private fun think(said: String) {
        if (state != State.LISTENING) return
        state = State.THINKING
        setStatus("Thinking...")
        binding.samCallRing.level = 0.55f
        binding.samCallMini.level = 0.4f
        history.add(said)

        lifecycleScope.launch {
            val reply = runCatching {
                withContext(Dispatchers.IO) {
                    AiManager.getResponse(
                        this@SamCallActivity,
                        said,
                        history = history.dropLast(1),
                        conversationKey = CONVERSATION_KEY,
                        assistantName = "Sam",
                    ).first
                }
            }.getOrElse {
                PrismLogger.logError(TAG, "Generating a reply failed", it)
                ""
            }
            if (state == State.ENDED) return@launch
            // WHAT A VOICE CAN SAY. A maths answer carries the symbols a reader needs, and a speech
            // engine reading "x²" or "∫" aloud produces nonsense. The spoken forms are substituted
            // here, on the one channel where the symbols cannot be seen.
            say(com.prism.launcher.mathy.MathyBridge.spoken(friendly(reply)))
        }
    }

    /**
     * A backend failure is said plainly instead of being read aloud as an error string.
     *
     * The chat can show "Error: No local model selected"; a call cannot, because the voice reading
     * it is the only channel there is and the user would hear the word "error" with no way to read
     * the rest.
     */
    private fun friendly(reply: String): String {
        val text = reply.trim()
        return when {
            text.isEmpty() -> "I did not get an answer to that. Try asking again."
            text.startsWith("Error:") || text.startsWith("Local AI Error") ||
                text.startsWith("P2P Model Error:") ->
                "I cannot answer that without a language model. You can add one in Settings, " +
                    "under AI Engine, or ask me something I can do myself."
            else -> text
        }
    }

    /**
     * Speaks her reply off the main thread, with a watchdog.
     *
     * Both are about the loop rather than about the sound. On-device synthesis takes seconds, and
     * running it on the main thread froze the screen while the equaliser kept moving. An engine
     * that failed without calling back left the call on "Speaking..." with the microphone shut,
     * which is a freeze with a nicer face.
     *
     * Whichever comes first -- the engine finishing, the engine failing, or the watchdog -- ends
     * the turn, and [finishTurn] runs once however many of them arrive.
     */
    private fun say(text: String) {
        state = State.SPEAKING
        speaking = true
        setStatus("Speaking...")
        history.add(text)
        binding.samCallRing.level = 0.9f
        binding.samCallMini.level = 0.9f

        val startedAt = System.currentTimeMillis()
        // Said out loud rather than left as a still "Speaking...": an on-device voice model takes
        // seconds to load, and a screen that looks frozen is what makes the user think it crashed.
        val slowNote = Runnable {
            if (state == State.SPEAKING) setStatus("Preparing her voice...")
        }
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val finish: (String?, Boolean) -> Unit = { error, timedOut ->
            if (timedOut) {
                // Her voice would otherwise carry on over a microphone that is already listening
                // again, which sounds like her talking to herself.
                runCatching { PrismSpeaker.stop() }
                PrismLogger.logWarning(
                    TAG,
                    "Speech did not finish in ${System.currentTimeMillis() - startedAt}ms; " +
                        "continuing the call",
                )
            } else {
                if (error != null) PrismLogger.logWarning(TAG, "Speech failed: $error")
                else PrismLogger.logInfo(
                    TAG,
                    "Spoke ${text.length} characters in ${System.currentTimeMillis() - startedAt}ms",
                )
            }
            if (finished.compareAndSet(false, true)) {
                main.removeCallbacks(speechWatchdog)
                main.removeCallbacks(slowNote)
                finishTurn()
            }
        }

        main.removeCallbacks(speechWatchdog)
        main.removeCallbacks(slowNote)
        speechWatchdog = Runnable { finish("timeout", true) }
        // The first sentence of a call is the one that loads an on-device model, and a 1.7B voice
        // model takes far longer to warm up than a small one. The watchdog is here to end a turn
        // that would never end, not to time the synthesizer, so it is deliberately longer than any
        // engine Prism ships needs.
        main.postDelayed(speechWatchdog, 120_000L + text.length * 200L)
        main.postDelayed(slowNote, 4_000L)

        Thread({
            runCatching {
                PrismSpeaker.speak(text, PrismSettings.VOICE_SPEAKER_SAM) { error ->
                    main.post { finish(error, false) }
                }
            }.onFailure { main.post { finish(it.message, false) } }
        }, "sam-call-speech").start()
    }

    /** The one place a turn ends, so the loop cannot advance twice off one completion. */
    private fun finishTurn() {
        if (state != State.SPEAKING) return
        speaking = false
        listen()
    }

    // ── Controls ────────────────────────────────────────────────────────────

    private fun toggleMute() {
        if (state == State.UNAVAILABLE) return
        muted = !muted
        binding.samCallMute.imageTintList = android.content.res.ColorStateList.valueOf(
            if (muted) 0xFFFF6B6B.toInt() else com.prism.launcher.sam.SamSkin.text(this),
        )
        binding.samCallMute.contentDescription = if (muted) "Unmute" else "Mute"

        if (muted) {
            listenTask?.let { main.removeCallbacks(it) }
            listenTask = null
            runCatching { recognizer?.cancel() }
            setStatus("Muted")
            state = State.MUTED
            binding.samCallRing.level = 0.12f
            binding.samCallMini.level = 0.12f
        } else if (state != State.SPEAKING && state != State.THINKING) {
            silentTurns = 0
            listen()
        }
    }

    private fun showMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, if (muted) "Unmute" else "Mute")
        menu.menu.add(0, 2, 1, "Back to the conversation")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> toggleMute()
                2 -> hangUp()
            }
            true
        }
        menu.show()
    }

    private fun hangUp() {
        state = State.ENDED
        listenTask?.let { main.removeCallbacks(it) }
        listenTask = null
        main.removeCallbacks(speechWatchdog)
        PrismSpeaker.stop()
        runCatching { recognizer?.cancel() }
        finish()
    }

    private fun setStatus(text: String) {
        runOnUiThread { binding.samCallStatus.text = text }
    }

    override fun onStop() {
        // A call screen that is not shown does not keep the microphone.
        listenTask?.let { main.removeCallbacks(it) }
        listenTask = null
        if (state != State.ENDED) runCatching { recognizer?.cancel() }
        super.onStop()
    }

    override fun onDestroy() {
        state = State.ENDED
        listenTask?.let { main.removeCallbacks(it) }
        listenTask = null
        main.removeCallbacks(speechWatchdog)
        PrismSpeaker.stop()
        runCatching { recognizer?.destroy() }
        recognizer = null
        super.onDestroy()
    }

    private enum class State { IDLE, LISTENING, THINKING, SPEAKING, MUTED, UNAVAILABLE, ENDED }

    companion object {
        private const val TAG = "PrismSpeech"

        /** The same key the chat uses, so a call and a chat are one conversation. */
        private const val CONVERSATION_KEY = "sam"

        /** Silent listens in a row before the microphone is closed and the ring takes over. */
        private const val SILENT_TURNS_LIMIT = 2

        /** Starts the recogniser refuses, in a row, before the call stops trying. */
        private const val REFUSED_TURNS_LIMIT = 3

        /** How long the service is given to release a cancelled session before the next start. */
        private const val CANCEL_SETTLE_MS = 250L

        fun intent(context: Context): Intent = Intent(context, SamCallActivity::class.java)
    }
}
