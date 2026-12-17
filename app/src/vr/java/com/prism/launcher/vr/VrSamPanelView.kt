package com.prism.launcher.vr

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.messaging.SamConversation
import com.prism.launcher.sam.SamSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.sin

/**
 * Sam, as a panel in the stage.
 *
 * ## Why this is its own view rather than the phone's conversation
 *
 * The phone's conversation is an Activity. A headset cannot swap to it without leaving the room, so
 * the VR side draws the same conversation in a panel. What it deliberately keeps is the phone's
 * shape: the same brain avatar, the same glass bubbles, the same input pill, and the same model
 * behind the messages, which is the whole point of the reference this was built from.
 *
 * ## Everything the phone's conversation can reach is still here
 *
 * Attach, send, dictate, call and the overflow menu are the same five controls in the same order.
 * Attach has no picker inside a panel yet and says so rather than failing silently; the rest work.
 *
 * ## The model
 *
 * [VrSamArt] renders her body from the mesh once, off this thread, and the panel caches it. While it
 * is being drawn the panel shows its gradient, so a slow first render costs a moment of empty
 * background rather than a blank window.
 */
/** Where the VR call screen is in its listening, thinking or speaking state. */
private enum class State { LISTENING, THINKING, SPEAKING }

class VrSamPanelView(context: Context) : FrameLayout(context) {

    private companion object {
        const val BG_TOP = 0xFF070A14.toInt()
        const val BG_MID = 0xFF0B1222.toInt()
        const val BG_BOTTOM = 0xFF05070C.toInt()
        const val ACCENT = 0xFF5B8DFF.toInt()
        const val ACCENT_SOFT = 0xFF9CBBFF.toInt()
        const val TEXT = 0xFFEAF0FF.toInt()
        const val MUTED = 0xFF9AA7C7.toInt()
        const val ONLINE = 0xFF39D98A.toInt()
        const val GLASS = 0x1FFFFFFF
        const val STROKE = 0x33FFFFFF
        private const val MAX_HISTORY = 12
    }

    private val backdrop = SamBackdropView(context)
    private val scroll = ScrollView(context)
    private val transcript = LinearLayout(context)
    private val dateRow = LinearLayout(context)
    private val header = LinearLayout(context)
    private val pill = LinearLayout(context)
    private val input = EditText(context)
    private val modelButton = TextView(context)
    private var modelOnly = false

    private val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())

    /** The call screen is created on demand, so a panel with no call costs nothing. */
    private var call: SamCallLayer? = null

    init {
        setBackgroundColor(BG_BOTTOM)
        addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(12f))
        }
        column.addView(buildHeader())
        column.addView(buildDateRow())

        transcript.orientation = LinearLayout.VERTICAL
        transcript.setPadding(0, dp(6f), 0, dp(6f))
        scroll.isFillViewport = true
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(
            transcript,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        column.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        column.addView(buildPill())
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // The pref is shared with the phone, so the last choice follows the user everywhere. The
        // first VR use turns it off, because a panel that opens with the conversation hidden would
        // look broken; after that the user's own choice is respected.
        val marker = context.getSharedPreferences("prism_vr_sam", Context.MODE_PRIVATE)
        if (!marker.getBoolean("chosen", false)) {
            SamSettings.setShowFemaleModel(false)
            marker.edit().putBoolean("chosen", true).apply()
        }
        modelOnly = SamSettings.getShowFemaleModel()
        applyModelOnly(modelOnly)
    }

    // ── Header ──────────────────────────────────────────────────────────────

    private fun buildHeader(): View {
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(0, 0, 0, dp(10f))

        header.addView(SamBrain(context), LinearLayout.LayoutParams(dp(42f), dp(42f)))

        val names = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), 0, dp(8f), 0)
        }
        names.addView(TextView(context).apply {
            text = "Sam"
            textSize = 21f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(TEXT)
        })
        names.addView(TextView(context).apply {
            text = "Your AI Assistant"
            textSize = 12f
            setTextColor(MUTED)
        })
        names.addView(statusRow(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(2f) })
        header.addView(names, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        header.addView(roundButton("?phone", "Call Sam") { openCall() })
        modelButton.apply {
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(ACCENT_SOFT)
            background = pillBackground(dp(18f), 0x1F6E8DFF)
            setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
            isClickable = true
            setOnClickListener { applyModelOnly(!modelOnly) }
        }
        header.addView(modelButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(6f) })
        header.addView(roundButton("...", "More") { openMore() })
        return header
    }

    private fun statusRow(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ONLINE)
            }
        }, LinearLayout.LayoutParams(dp(7f), dp(7f)).apply { marginEnd = dp(5f) })
        addView(TextView(context).apply {
            text = "Online"
            textSize = 11f
            setTextColor(ONLINE)
        })
    }

    private fun buildDateRow(): View = dateRow.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, dp(4f))
        addView(rule(), LinearLayout.LayoutParams(0, dp(1f), 1f))
        addView(TextView(context).apply {
            text = "Today"
            textSize = 11f
            setTextColor(MUTED)
            setPadding(dp(10f), 0, dp(10f), 0)
        })
        addView(rule(), LinearLayout.LayoutParams(0, dp(1f), 1f))
    }

    private fun rule(): View = View(context).apply { setBackgroundColor(0x22FFFFFF) }

    // ── Conversation ────────────────────────────────────────────────────────

    private data class Line(val text: String, val fromUser: Boolean, val at: Long)

    private val lines = ArrayList<Line>()

    /** Re-reads the transcript. The database is the only source of truth for both platforms. */
    fun load() {
        thread(name = "vr-sam-load") {
            val stored = runCatching {
                val dao = com.prism.launcher.AppDatabase.get().aiMessageDao()
                kotlinx.coroutines.runBlocking { dao.searchMessages("") }
            }.getOrDefault(emptyList())
                .sortedBy { it.timestamp }
                .map { Line(it.text, it.isSent, it.timestamp) }
            post {
                lines.clear()
                lines.addAll(stored.takeLast(200))
                transcript.removeAllViews()
                if (lines.isEmpty()) {
                    addBubble("Hi, I am here. Ask me anything, or open Prism Settings, Sam, to tune my voice.", false, System.currentTimeMillis())
                } else {
                    lines.forEach { addBubble(it.text, it.fromUser, it.at, scrollNow = false) }
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
    }

    private fun addBubble(text: String, fromUser: Boolean, at: Long, scrollNow: Boolean = true) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3f), 0, dp(3f))
        }
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bubbleBackground(fromUser)
            setPadding(dp(12f), dp(9f), dp(12f), dp(8f))
        }
        bubble.addView(TextView(context).apply {
            this.text = text
            textSize = 13f
            setTextColor(TEXT)
            setLineSpacing(dp(3f).toFloat(), 1f)
        })
        val meta = TextView(context).apply {
            this.text = timeFormat.format(Date(at)) + if (fromUser) "   \u2713\u2713" else ""
            textSize = 9f
            setTextColor(if (fromUser) 0xCC9CBBFF.toInt() else 0x889AA7C7.toInt())
            gravity = if (fromUser) Gravity.END else Gravity.START
            setPadding(0, dp(3f), 0, 0)
        }
        bubble.addView(meta)

        if (fromUser) {
            row.addView(View(context), LinearLayout.LayoutParams(0, 1, 0.10f))
            row.addView(bubble, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.90f))
        } else {
            row.addView(SamBrain(context, dp(26f).toFloat()), LinearLayout.LayoutParams(dp(26f), dp(26f)).apply {
                marginEnd = dp(8f)
            })
            row.addView(bubble, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.90f))
            row.layoutDirection=if(com.prism.launcher.PrismSettings.getRtlLayout()) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            val votes=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL;visibility=View.GONE }
            for(up in listOf(true,false)) {
                val skin=com.prism.launcher.sam.SamSkin
                val button=android.widget.ImageButton(context).apply {
                    setImageResource(if(up) com.prism.launcher.R.drawable.ic_thumb_up_24 else com.prism.launcher.R.drawable.ic_thumb_down_24)
                    imageTintList=android.content.res.ColorStateList.valueOf(skin.accent(context))
                    contentDescription=if(up) "Good answer" else "Poor answer"
                    background=skin.circle(context,skin.raised(context),skin.divider(context))
                }
                button.setOnClickListener {
                    if(!answering) thread(name="vr-sam-vote") {
                        val saved=runCatching { com.prism.launcher.sam.SamBrain.rate(text,up,at) }.getOrDefault(false)
                        post { toast(if(saved) "Feedback saved" else "No matching local memory") }
                    }
                }
                feedbackViews.add(java.lang.ref.WeakReference(button))
                votes.addView(button,LinearLayout.LayoutParams(dp(40f),dp(40f)))
            }
            bubble.setOnClickListener {
                setAnswering(answering)
                votes.visibility=if(votes.visibility==View.GONE) View.VISIBLE else View.GONE
            }
            row.addView(votes)
        }
        transcript.addView(row)
        if (scrollNow) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ── Input ───────────────────────────────────────────────────────────────

    private fun buildPill(): View {
        pill.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBackground(dp(30f), 0x1FFFFFFF)
            setPadding(dp(7f), dp(6f), dp(7f), dp(6f))
        }
        pill.addView(roundButton("+", "Attach") {
            toast("Attachments are not available in a VR panel yet.")
        }, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        input.apply {
            hint = "Message Sam..."
            setHintTextColor(0xFF7C89A6.toInt())
            setTextColor(TEXT)
            textSize = 13f
            background = null
            isSingleLine = false
            maxLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(10f), dp(4f), dp(8f), dp(4f))
            setOnEditorActionListener { _, _, _ -> false }
        }
        pill.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        pill.addView(roundButton("\u25CF", "Dictate") { openCall() }, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        val send = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ACCENT)
            }
            isClickable = true
            contentDescription = "Send"
            setOnClickListener { send(input.text.toString()) }
            addView(SamBars(context, 0xFF0B1222.toInt()).apply { active = false },
                FrameLayout.LayoutParams(dp(20f), dp(16f)).apply { gravity = Gravity.CENTER })
        }
        pill.addView(send, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { marginStart = dp(6f) })
        return pill
    }

    private var answering=false
    private val feedbackViews=mutableListOf<java.lang.ref.WeakReference<View>>()
    private fun setAnswering(value:Boolean) {
        answering=value
        feedbackViews.removeAll { it.get()==null }
        feedbackViews.forEach { ref -> ref.get()?.let {
            it.isEnabled=!value && com.prism.launcher.sam.SamBrain.config.enabled
            it.alpha=if(it.isEnabled) 1f else .35f
        } }
    }

    private fun send(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || answering) return
        setAnswering(true)
        input.setText("")
        pushLine(text, true)
        thread(name = "vr-sam-ask") {
            val history = synchronized(lines) { lines.takeLast(MAX_HISTORY).map { it.text } }
            val at=System.currentTimeMillis()
            val reply=runCatching { ask(text, history,at) }.getOrElse { "Unable to answer." }
            post { setAnswering(false);pushLine(reply,false,at) }
        }
    }

    private fun pushLine(text: String, fromUser: Boolean,at:Long=System.currentTimeMillis()) {
        val line = Line(text, fromUser, at)
        synchronized(lines) {
            lines.add(line)
            if (lines.size > 400) lines.removeAt(0)
        }
        addBubble(text, fromUser, line.at)
        thread(name = "vr-sam-store") {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    com.prism.launcher.AppDatabase.get().aiMessageDao().insert(
                        com.prism.launcher.messaging.AiMessageEntity(
                            text = text,
                            isSent = fromUser,
                            timestamp = line.at,
                        ),
                    )
                }
            }
        }
    }

    /**
     * The answer: the built-in skills first, then whichever model the user configured.
     *
     * The skills are consulted through their own entry point rather than duplicated here, so a
     * command understood on the phone is understood in the headset. Reflection only because the
     * skills live in a sibling module that may be rebuilt without this one; a missing entry point
     * falls through to the model, which is the same answer the phone gives.
     */
    private fun ask(text: String, history: List<String>,at:Long?=null): String {
        skillAnswer(text)?.let { return it }
        val turn = runCatching { SamConversation.send(text, history = history, mathy = true,samStamp=at) }
            .getOrElse { return "I could not reach a model: ${it.message ?: "unknown error"}" }
        if (turn.ok) return turn.text
        val reason = turn.error ?: "I do not have an answer for that."
        return reason + "\n\nOpen Prism Settings, Sam, to set up a voice or a model."
    }

    private fun skillAnswer(text: String): String? = try {
        val type = Class.forName("com.prism.launcher.sam.SamSkills")
        val instance = type.getField("INSTANCE").get(null)
        val method = type.methods.firstOrNull {
            it.name == "respond" && it.parameterCount == 1 &&
                it.parameterTypes[0] == String::class.java
        }
        val reply = method?.invoke(instance, text)
        if (reply == null) {
            null
        } else {
            val needsModel = runCatching {
                reply.javaClass.getMethod("getNeedsModel").invoke(reply) as? Boolean ?: false
            }.getOrDefault(false)
            val answer = runCatching {
                reply.javaClass.getMethod("getText").invoke(reply) as? String
            }.getOrNull().orEmpty()
            if (needsModel || answer.isBlank()) null else answer
        }
    } catch (error: Throwable) {
        null
    }

    // ── Model only ──────────────────────────────────────────────────────────

    private fun applyModelOnly(on: Boolean) {
        modelOnly = on
        SamSettings.setShowFemaleModel(on)
        backdrop.modelOnly = on
        scroll.visibility = if (on) View.GONE else View.VISIBLE
        dateRow.visibility = if (on) View.GONE else View.VISIBLE
        header.visibility = if (on) View.GONE else View.VISIBLE
        pill.visibility = if (on) View.GONE else View.VISIBLE
        modelButton.text = if (on) "SHOW CHAT" else "MODEL"
    }

    // ── The call ────────────────────────────────────────────────────────────

    private fun openCall() {
        if (call != null) return
        val layer = SamCallLayer(context) { sendFromCall(it) }
        call = layer
        addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        layer.start()
    }

    private fun closeCall() {
        call?.stop()
        call?.let { removeView(it) }
        call = null
    }

    private fun sendFromCall(text: String) {
        val layer = call ?: return
        pushLine(text, true)
        layer.setState(State.THINKING)
        thread(name = "vr-sam-call") {
            val history = synchronized(lines) { lines.takeLast(MAX_HISTORY).map { it.text } }
            val reply = ask(text, history)
            post {
                pushLine(reply, false)
                layer.speak()
                if (SamSettings.getSpeakReplies()) speakAloud(reply)
            }
        }
    }

    private fun speakAloud(text: String) {
        // The phone's engine is an Activity-level service; a panel has no lease on it. Narrating
        // through the platform synthesiser keeps the promise without holding a second engine open.
        runCatching {
            val tts = android.speech.tts.TextToSpeech(context) { status ->
                if (status == android.speech.tts.TextToSpeech.SUCCESS) {
                    // The listener fires after construction, so the utterance is queued there.
                }
            }
            tts.setLanguage(Locale.getDefault())
            tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "vr-sam")
        }.onFailure {
            com.prism.launcher.PrismLogger.logWarning("VrSam", "speaking aloud failed: ${it.message}")
        }
    }

    // ── Small helpers ───────────────────────────────────────────────────────

    private fun bubbleBackground(fromUser: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(17f).toFloat()
        if (fromUser) {
            setColor(0x2A5B8DFF)
            setStroke(dp(1f), 0x446E8DFF)
        } else {
            setColor(0x22FFFFFF)
            setStroke(dp(1f), STROKE)
        }
    }

    private fun pillBackground(radius: Int, color: Int) = GradientDrawable().apply {
        cornerRadius = radius.toFloat()
        setColor(color)
        setStroke(dp(1f), STROKE)
    }

    private fun roundButton(label: String, description: String, onClick: () -> Unit): View =
        TextView(context).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(ACCENT_SOFT)
            contentDescription = description
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x1FFFFFFF)
                setStroke(dp(1f), STROKE)
            }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun openMore() {
        val intent = runCatching {
            Intent(context, Class.forName("com.prism.launcher.SamSettingsActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }.getOrNull()
        if (intent == null) {
            toast("Sam's settings are under Prism Settings, Sam.")
            return
        }
        runCatching { context.startActivity(intent) }
            .onFailure { toast("Sam's settings are under Prism Settings, Sam.") }
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        VrSamArt.warm(context)
        load()
        post {
            val width = (this.width * 0.55f).toInt().coerceIn(220, 500)
            val height = (this.height * 0.62f).toInt().coerceIn(280, 760)
            thread(name = "vr-sam-art") {
                val bitmap = VrSamArt.portrait(context, width, height, fullBody = false) ?: return@thread
                post { backdrop.setPortrait(bitmap) }
            }
        }
    }

    override fun onDetachedFromWindow() {
        closeCall()
        super.onDetachedFromWindow()
    }

    // ── The backdrop ────────────────────────────────────────────────────────

    private inner class SamBackdropView(context: Context) : View(context) {

        private var portrait: android.graphics.Bitmap? = null
        var modelOnly: Boolean = false
            set(value) {
                field = value
                invalidate()
            }

        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val dest = RectF()

        fun setPortrait(bitmap: android.graphics.Bitmap) {
            portrait = bitmap
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val width = width.toFloat()
            val height = height.toFloat()
            if (width <= 0f || height <= 0f) return

            paint.shader = LinearGradient(
                0f, 0f, width * 0.35f, height,
                intArrayOf(BG_TOP, BG_MID, BG_BOTTOM),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, width, height, paint)

            // A cool halo behind her, so the silhouette is separated from the gradient even before
            // the render arrives.
            paint.shader = RadialGradient(
                width * 0.52f, height * 0.30f, height * 0.45f,
                intArrayOf(0x332F5BFF, 0x00000000),
                null, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, width, height, paint)
            paint.shader = null

            val bitmap = portrait
            if (bitmap != null && !bitmap.isRecycled) {
                // Fill the panel, keeping her centred. The render is already framed for a portrait,
                // so a centre crop never cuts the face.
                val scale = maxOf(width / bitmap.width, height / bitmap.height)
                val drawWidth = bitmap.width * scale
                val drawHeight = bitmap.height * scale
                dest.set(
                    (width - drawWidth) * 0.5f,
                    (height - drawHeight) * 0.5f,
                    (width + drawWidth) * 0.5f,
                    (height + drawHeight) * 0.5f,
                )
                paint.alpha = if (modelOnly) 255 else 190
                canvas.drawBitmap(bitmap, null, dest, paint)
                paint.alpha = 255
            }

            if (!modelOnly) {
                // Dimmer under the messages than over her face, which is what keeps the text legible
                // while she is still visible.
                paint.shader = LinearGradient(
                    0f, 0f, 0f, height,
                    intArrayOf(0x18000000, 0x33000000, 0x66000000),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, width, height, paint)
                paint.shader = null
            }
        }
    }

    // ── The call screen ─────────────────────────────────────────────────────

    private inner class SamCallLayer(
        context: Context,
        private val onHeard: (String) -> Unit,
    ) : FrameLayout(context) {

        private val stateLabel = TextView(context)
        private val hint = TextView(context)
        private val ring = SamRing(context)
        private val smallBars = SamBars(context, ACCENT)
        private val micButton = TextView(context)
        private var recognizer: SpeechRecognizer? = null
        private var state = State.LISTENING
        private var started = false

        init {
            background = GradientDrawable().apply {
                setColor(0xF2070A14.toInt())
            }

            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(18f), dp(16f), dp(18f), dp(18f))
            }

            column.addView(TextView(context).apply {
                text = "\u2039"
                textSize = 22f
                setTextColor(TEXT)
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { closeCall() }
            }, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { gravity = Gravity.START })

            column.addView(TextView(context).apply {
                text = "S"
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(TEXT)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x332F5BFF)
                    setStroke(dp(1f), 0x552F5BFF)
                }
            }, LinearLayout.LayoutParams(dp(58f), dp(58f)).apply { topMargin = dp(4f) })

            column.addView(TextView(context).apply {
                text = "Sam"
                textSize = 22f
                setTextColor(TEXT)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6f) })

            column.addView(TextView(context).apply {
                text = "Your virtual assistant"
                textSize = 11f
                setTextColor(MUTED)
                gravity = Gravity.CENTER
            })

            column.addView(ring, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            ).apply { topMargin = dp(2f) })

            stateLabel.apply {
                text = "Listening..."
                textSize = 15f
                setTextColor(TEXT)
                gravity = Gravity.CENTER
            }
            column.addView(stateLabel)
            hint.apply {
                text = ""
                textSize = 10f
                setTextColor(MUTED)
                gravity = Gravity.CENTER
                setPadding(dp(10f), dp(3f), dp(10f), dp(6f))
            }
            column.addView(hint)

            column.addView(smallBars, LinearLayout.LayoutParams(dp(120f), dp(22f)))
            smallBars.active = true

            val buttons = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(14f), 0, 0)
            }
            micButton.apply {
                text = "\u25CF"
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(TEXT)
                contentDescription = "Mute Sam's microphone"
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x22FFFFFF)
                    setStroke(dp(1f), STROKE)
                }
                isClickable = true
                setOnClickListener { toggleMic() }
            }
            buttons.addView(micButton, LinearLayout.LayoutParams(dp(58f), dp(58f)).apply { marginEnd = dp(26f) })
            buttons.addView(TextView(context).apply {
                text = "\u2715"
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(TEXT)
                contentDescription = "End the call"
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFF3B5BDB.toInt())
                    setStroke(dp(1f), 0x556E8DFF)
                }
                isClickable = true
                setOnClickListener { closeCall() }
            }, LinearLayout.LayoutParams(dp(58f), dp(58f)))
            column.addView(buttons)

            addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        fun start() {
            started = true
            setState(State.LISTENING)
            beginListening()
        }

        fun stop() {
            started = false
            ring.active = false
            smallBars.active = false
            endListening()
        }

        fun setState(next: State) {
            state = next
            when (next) {
                State.LISTENING -> {
                    stateLabel.text = "Listening..."
                    ring.active = true
                    hint.text = ""
                }
                State.THINKING -> {
                    stateLabel.text = "Thinking..."
                    ring.active = true
                }
                State.SPEAKING -> {
                    stateLabel.text = "Speaking..."
                    ring.active = true
                }
            }
        }

        /** The reply arrived: pulse for a moment, then return to listening. */
        fun speak() {
            if (!started) return
            setState(State.SPEAKING)
            postDelayed({
                if (started) {
                    setState(State.LISTENING)
                    beginListening()
                }
            }, 2200L)
        }

        private fun toggleMic() {
            if (state == State.LISTENING) {
                endListening()
                stateLabel.text = "Muted"
                ring.active = false
                hint.text = "Tap the microphone to listen again."
            } else {
                setState(State.LISTENING)
                beginListening()
            }
        }

        private fun beginListening() {
            if (!started) return
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                hint.text = "The microphone is not allowed for Prism, so the call is silent."
                return
            }
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                hint.text = "No speech recognition service on this device. Type in the panel instead."
                return
            }
            endListening()
            val created = runCatching {
                SpeechRecognizer.createSpeechRecognizer(context).also { engine ->
                    engine.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {
                            ring.level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        }
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onError(error: Int) {
                            // No speech in the window, or the service dropped out. Both are ordinary
                            // in a headset, so it returns to listening rather than ending the call.
                            if (started && state == State.LISTENING) {
                                hint.text = "I did not catch that."
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            val said = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                .orEmpty()
                            if (said.isNotBlank()) {
                                hint.text = said
                                onHeard(said)
                            } else if (started) {
                                beginListening()
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            val said = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                .orEmpty()
                            if (said.isNotBlank()) hint.text = said
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                    engine.startListening(recognizerIntent())
                }
            }.onFailure {
                hint.text = "Speech recognition is unavailable here. Type in the panel instead."
            }.getOrNull()
            recognizer = created
        }

        private fun endListening() {
            recognizer?.let { engine ->
                runCatching { engine.stopListening() }
                runCatching { engine.cancel() }
                runCatching { engine.destroy() }
            }
            recognizer = null
        }

        private fun recognizerIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
    }
}

// ── Shared drawing pieces ───────────────────────────────────────────────────

/** The brain in the circle, drawn rather than bundled as a bitmap so it stays sharp at any size. */
class SamBrain(context: Context, private val strokeWidth: Float = 2.4f) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF8FC4FF.toInt()
        strokeWidth = this@SamBrain.strokeWidth
        strokeCap = Paint.Cap.ROUND
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        shader = RadialGradient(0f, 0f, 1f, 0x552F5BFF, 0x002F5BFF, Shader.TileMode.CLAMP)
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = size * 0.46f

        glow.shader = RadialGradient(cx, cy, radius * 1.35f, 0x553B6BFF, 0x003B6BFF, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius * 1.35f, glow)

        paint.color = 0x3393C4FF
        canvas.drawCircle(cx, cy, radius, paint)

        // Two hemispheres, a centre line, and three curls: enough to read as a brain at 26 dp.
        paint.color = 0xFF9FD0FF.toInt()
        val r = radius * 0.56f
        path.reset()
        path.addArc(cx - r, cy - r, cx, cy + r, 90f, 250f)
        path.moveTo(cx, cy - r * 0.95f)
        path.lineTo(cx, cy + r * 0.95f)
        path.addArc(cx, cy - r, cx + r, cy + r, 270f, -250f)
        canvas.drawPath(path, paint)

        paint.strokeWidth = strokeWidth * 0.75f
        path.reset()
        path.moveTo(cx - r * 0.55f, cy - r * 0.30f)
        path.quadTo(cx - r * 0.10f, cy - r * 0.45f, cx - r * 0.28f, cy + r * 0.05f)
        path.moveTo(cx - r * 0.55f, cy + r * 0.32f)
        path.quadTo(cx - r * 0.12f, cy + r * 0.18f, cx - r * 0.24f, cy + r * 0.60f)
        path.moveTo(cx + r * 0.55f, cy - r * 0.30f)
        path.quadTo(cx + r * 0.10f, cy - r * 0.45f, cx + r * 0.28f, cy + r * 0.05f)
        path.moveTo(cx + r * 0.55f, cy + r * 0.32f)
        path.quadTo(cx + r * 0.12f, cy + r * 0.18f, cx + r * 0.24f, cy + r * 0.60f)
        canvas.drawPath(path, paint)
    }
}

/** The five-bar waveform from the input pill and the call screen. */
class SamBars(context: Context, private val barColor: Int = 0xFF9CBBFF.toInt()) : View(context) {

    var active: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (value) start() else stop()
        }

    private var phase = 0f
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = barColor
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private fun start() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stop() {
        animator?.cancel()
        animator = null
        invalidate()
    }

    fun burst() {
        if (animator == null) start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val bars = 5
        val barWidth = width / (bars * 1.8f)
        paint.strokeWidth = barWidth.coerceAtLeast(1.5f)
        paint.color = barColor
        val mid = height * 0.5f
        for (i in 0 until bars) {
            val t = if (active) sin((phase * 2.0 * Math.PI + i * 0.9).toFloat()) else 0f
            val half = height * (0.18f + 0.28f * (if (active) (t + 1f) * 0.5f else 0.25f))
            val x = width * (i + 0.5f) / bars
            canvas.drawLine(x, mid - half, x, mid + half, paint)
        }
    }
}

/** The ring around her torso on the call screen: concentric circles plus a radial equaliser. */
class SamRing(context: Context) : View(context) {

    var active: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (value) start() else stopBars()
        }

    /** 0..1, from the microphone's loudness. */
    var level: Float = 0.4f

    private var phase = 0f
    private var animator: ValueAnimator? = null
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x664F8BFF
        strokeWidth = 1.4f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF8FB4FF.toInt()
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private fun start() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1500L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopBars() {
        animator?.cancel()
        animator = null
        invalidate()
    }

    override fun onDetachedFromWindow() {
        stopBars()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val cx = width * 0.5f
        val cy = height * 0.52f
        val base = minOf(width, height) * 0.44f

        for (i in 0 until 3) {
            val radius = base * (0.74f + i * 0.13f)
            ringPaint.alpha = (90 - i * 22).coerceAtLeast(20)
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }

        glowPaint.shader = RadialGradient(
            cx, cy, base * 0.9f,
            intArrayOf(0x333B6BFF, 0x003B6BFF),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, base * 0.9f, glowPaint)

        // The radial equaliser: 44 spokes whose length follows the animation and the microphone.
        val bars = 44
        val radius = base * 0.86f
        for (i in 0 until bars) {
            val angle = (i.toFloat() / bars) * Math.PI * 2.0
            val wave = sin((phase * 2.0 * Math.PI + i * 0.42).toFloat())
            val strength = if (active) (0.28f + 0.42f * (wave * 0.5f + 0.5f)) * (0.55f + level) else 0.22f
            val inner = radius - base * 0.05f
            val outer = radius + base * 0.10f * strength
            val cos = Math.cos(angle).toFloat()
            val sin = Math.sin(angle).toFloat()
            barPaint.alpha = (110 + 145 * strength).toInt().coerceIn(40, 255)
            canvas.drawLine(
                cx + cos * inner, cy + sin * inner,
                cx + cos * outer, cy + sin * outer,
                barPaint,
            )
        }
    }
}
