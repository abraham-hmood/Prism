package com.prism.launcher.sam

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.nora.IosUi
import kotlin.math.sqrt

/**
 * Teaches Sam the user's voice.
 *
 * The user says "Hey Sam" three times, "Okay Sam" three times and "Sam" three times. Each attempt
 * is analysed on the device by [SamVoiceProfile] and stored; nothing is uploaded and no model is
 * involved. The flow resumes where it stopped because progress is derived from what was stored,
 * not from a counter that a crash could lose.
 */
class SamVoiceProfileActivity : PrismBaseActivity() {

    private lateinit var host: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        darkenSystemBars()
        host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SamSkin.background(this@SamVoiceProfileActivity))
        }
        host.addView(buildHeader())
        val scroll = ScrollView(this)
        val enrollment = SamVoiceEnrollmentView(this).apply {
            onDone = { finish() }
        }
        scroll.addView(enrollment)
        host.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(host)
    }

    override fun onResume() {
        super.onResume()
        // The base class repaints the bars from the theme on every resume.
        darkenSystemBars()
    }

    /** Dark screen, so the system bars are dark too. */
    private fun darkenSystemBars() = SamSkin.applyWindow(window, this@SamVoiceProfileActivity)

    private fun buildHeader(): View {
        val bar = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, IosUi.dp(this@SamVoiceProfileActivity, 56f))
        }
        bar.addView(TextView(this).apply {
            text = "\u2039  Sam"
            textSize = 17f
            setTextColor(IosUi.accent(this@SamVoiceProfileActivity))
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(IosUi.dp(this@SamVoiceProfileActivity, 16f), 0, IosUi.dp(this@SamVoiceProfileActivity, 16f), 0)
            setOnClickListener { finish() }
            contentDescription = "Back to Sam settings"
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.START
        })
        bar.addView(TextView(this).apply {
            text = "Voice Profile"
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SamSkin.text(this@SamVoiceProfileActivity))
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.CENTER
        })
        return bar
    }
}

/**
 * The enrollment control itself.
 *
 * A view rather than a screen so the first-run tour can put it inline, the same way the swipe
 * trigger capture is shared between the tour and Settings. Two implementations of "record a
 * phrase" would eventually disagree about how many samples count.
 */
class SamVoiceEnrollmentView(context: Context) : LinearLayout(context) {

    private val title = TextView(context)
    private val instruction = TextView(context)
    private val progressLabel = TextView(context)
    private val status = TextView(context)
    private val meter = SamLevelMeter(context)
    private val recordButton = IosUi.filledButton(context, "Tap and repeat")
    private val finished = LinearLayout(context)

    /** True when the profile is complete and the user finished, false when skipped. */
    var onDone: ((Boolean) -> Unit)? = null

    private var recording = false
    private var detached = false

    /** Whichever phrase still needs samples, or null when all nine are in. */
    private var phrase: String? = SamVoiceProfile.PHRASES.firstOrNull { SamVoiceProfile.enrolledCount(it) < SamVoiceProfile.REPEATS }

    init {
        orientation = VERTICAL
        setPadding(IosUi.dp(context, 20f), IosUi.dp(context, 8f), IosUi.dp(context, 20f), IosUi.dp(context, 20f))

        title.apply {
            textSize = 24f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SamSkin.text(context))
        }
        addView(title)

        instruction.apply {
            textSize = 14f
            setTextColor(SamSkin.muted(context))
            setPadding(0, IosUi.dp(context, 6f), 0, IosUi.dp(context, 14f))
        }
        addView(instruction)

        addView(meter, LayoutParams(LayoutParams.MATCH_PARENT, IosUi.dp(context, 56f)))

        progressLabel.apply {
            textSize = 13f
            setTextColor(SamSkin.faint(context))
            gravity = Gravity.CENTER
            setPadding(0, IosUi.dp(context, 8f), 0, 0)
        }
        addView(progressLabel)

        status.apply {
            textSize = 13f
            setTextColor(SamSkin.muted(context))
            gravity = Gravity.CENTER
            setPadding(0, IosUi.dp(context, 10f), 0, IosUi.dp(context, 10f))
        }
        addView(status)

        recordButton.apply {
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { begin() }
        }
        addView(recordButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val skip = TextView(context).apply {
            text = "Skip for now"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(SamSkin.faint(context))
            isClickable = true
            setPadding(0, IosUi.dp(context, 18f), 0, 0)
            setOnClickListener { onDone?.invoke(false) }
        }
        addView(skip)

        addView(finished)
        refresh()
    }

    override fun onDetachedFromWindow() {
        detached = true
        super.onDetachedFromWindow()
    }

    /**
     * Redraws the screen from stored progress.
     *
     * Called after every accepted sample, so the phrase and the counts always match what is
     * actually on disk rather than a local index that could drift from it.
     */
    private fun refresh() {
        phrase = SamVoiceProfile.PHRASES.firstOrNull { SamVoiceProfile.enrolledCount(it) < SamVoiceProfile.REPEATS }
        val current = phrase
        if (current == null) {
            title.text = "Your voice is set up"
            instruction.text = SamVoiceProfile.summary()
            meter.visibility = View.GONE
            recordButton.visibility = View.GONE
            status.text = ""
            progressLabel.text = ""
            finished.removeAllViews()
            finished.addView(IosUi.filledButton(context, "Done").apply {
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { onDone?.invoke(true) }
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            finished.addView(TextView(context).apply {
                text = "Record it again any time: the newest samples replace the oldest."
                textSize = 12f
                setTextColor(SamSkin.faint(context))
                gravity = Gravity.CENTER
                setPadding(0, IosUi.dp(context, 10f), 0, 0)
            })
            return
        }

        title.text = "Say \"" + displayPhrase(current) + "\""
        val done = SamVoiceProfile.enrolledCount(current)
        instruction.text = "Repeat it three times so Sam learns how you say it. " +
            "Speak normally, about an arm's length from the phone."
        progressLabel.text = displayPhrase(current) + ": " + done + " of " + SamVoiceProfile.REPEATS +
            "   ·   " + totalSamples() + " of 9 overall"
        recordButton.text = if (done == 0) "Tap and say it" else "Tap and say it again"
        recordButton.visibility = View.VISIBLE
        meter.visibility = View.VISIBLE
        status.text = if (done == 0) "Nothing leaves this device." else "That sounded like you. One more."
    }

    private fun totalSamples(): Int =
        SamVoiceProfile.PHRASES.sumOf { SamVoiceProfile.enrolledCount(it).coerceAtMost(SamVoiceProfile.REPEATS) }

    private fun displayPhrase(phrase: String): String =
        phrase.split(' ').joinToString(" ") { word ->
            if (word == "sam") "Sam" else word.replaceFirstChar { it.uppercase() }
        }

    private fun begin() {
        if (recording) return
        val current = phrase ?: return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            status.text = "Prism needs the microphone to learn your voice. Allow it, then tap again."
            return
        }
        recording = true
        detached = false
        recordButton.isEnabled = false
        recordButton.text = "Listening..."
        status.text = "Say \"" + displayPhrase(current) + "\" now"
        Thread({ capture(current) }, "sam-voice-enroll").apply { isDaemon = true; start() }
    }

    /**
     * Records one attempt and analyses it.
     *
     * The recording ends after 0.8 s of silence following at least 0.45 s of speech, or at four
     * seconds, whichever comes first. Both bounds matter: without the silence rule the user waits
     * out the whole window after every phrase, and without the ceiling a noisy room never ends it.
     */
    private fun capture(current: String) {
        val rate = 16_000
        val minBuffer = AudioRecord.getMinBufferSize(
            rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufferSize = maxOf(minBuffer, 4096)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize * 2,
            )
        }.getOrNull()
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder?.release()
            fail("The microphone could not be opened. Another app may be using it.")
            return
        }

        val samples = ShortArray(rate * 4)
        var total = 0
        var speech = 0
        var silence = 0
        val buffer = ShortArray(2048)
        runCatching {
            recorder.startRecording()
            while (total < samples.size && !detached) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read <= 0) break
                System.arraycopy(buffer, 0, samples, total, read)
                total += read
                var sum = 0.0
                for (i in 0 until read) {
                    val v = buffer[i] / 32768f
                    sum += v * v
                }
                val rms = sqrt(sum / read).toFloat()
                post { meter.level = (rms * 14f).coerceIn(0f, 1f) }
                if (rms > 0.02) {
                    speech++
                    silence = 0
                } else if (speech > 0) {
                    silence++
                }
                if (speech * 2048 >= rate * 0.45 && silence * 2048 >= rate * 0.8) break
            }
        }.onFailure {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            fail("Recording stopped unexpectedly.")
            return
        }
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
        post { meter.level = 0f }

        val pcm = samples.copyOf(total)
        val seconds = total.toFloat() / rate
        if (seconds < 0.6f) {
            fail("That was too short. Tap, then say the phrase once, clearly.")
            return
        }
        val print = SamVoiceProfile.analyze(pcm, rate)
        if (print == null || print.pitchHz <= 0f) {
            fail("I could not hear a voice in that. Try again somewhere quieter.")
            return
        }
        SamVoiceProfile.enroll(current, print)
        post {
            recording = false
            recordButton.isEnabled = true
            val accepted = SamVoiceProfile.enrolledCount(current).coerceAtMost(SamVoiceProfile.REPEATS)
            status.text = "Got it (" + accepted + " of " + SamVoiceProfile.REPEATS + ")."
            refresh()
        }
    }

    private fun fail(message: String) {
        post {
            recording = false
            recordButton.isEnabled = true
            recordButton.text = "Tap and say it"
            status.text = message
            meter.level = 0f
        }
    }

    private companion object {
        const val REQUEST_MIC = 0x5A4D
    }
}

/**
 * The live level bars.
 *
 * Drawn rather than a ProgressBar because a horizontal bar reads as "how much of the phrase" and
 * these bars read as sound, which is what the user needs to see while speaking.
 */
class SamLevelMeter(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = IosUi.accent(context)
    }

    /** 0 to 1, set from the recording thread through [View.post]. */
    var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private var smoothed = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Eased rather than direct, or the bars flicker at the frame rate of the audio reads.
        smoothed += (level - smoothed) * 0.35f
        val bars = 21
        val step = width / bars.toFloat()
        val barWidth = step * 0.42f
        val centre = bars / 2
        for (i in 0 until bars) {
            val distance = kotlin.math.abs(i - centre) / centre.toFloat()
            val shape = (1f - distance * 0.65f) * (0.18f + smoothed * 0.82f)
            val barHeight = height * shape * 0.92f
            val left = i * step + (step - barWidth) / 2f
            val top = (height - barHeight) / 2f
            canvas.drawRoundRect(
                left, top, left + barWidth, top + barHeight,
                barWidth / 2f, barWidth / 2f, paint,
            )
        }
    }
}
