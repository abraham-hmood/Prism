package com.prism.launcher.sam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismDialogs
import kotlin.math.roundToInt

/**
 * Sam's own settings screen.
 *
 * ## Why it is a screen rather than rows in the main list
 *
 * Sam has eleven options and each one is about the assistant as a whole: how she sounds, how she
 * behaves, what she looks like and what she remembers. Interleaved with model downloads and
 * messaging bridges they read as unrelated switches; on their own screen they read as one
 * character, which is what they describe.
 *
 * ## Every row writes immediately
 *
 * There is no Save button, exactly like the rest of Prism: a row's dialog applies its choice and
 * redraws the label from the stored value. That also means the desktop and the headset see a change
 * the next time they read [SamSettings], without anything having to be synced.
 */
class SamSettingsActivity : PrismBaseActivity() {

    private lateinit var voiceProfileRow: TextView
    private lateinit var handsFreeRow: SwitchCompat

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        darkenSystemBars()
        setContentView(buildScreen())
    }

    /** The screen is dark on purpose, so the bars around it cannot stay light. */
    private fun darkenSystemBars() = SamSkin.applyWindow(window, this@SamSettingsActivity)

    override fun onResume() {
        super.onResume()
        // The base class repaints the bars from the theme on every resume.
        darkenSystemBars()
        // Recomputed rather than remembered: enrollment happens on another screen, so the label
        // has to be re-read when this one comes back to the front.
        voiceProfileRow.text = if (SamVoiceProfile.isEnrolled()) "Ready" else "Set up"
        handsFreeRow.isChecked = SamSettings.getHandsFree()
    }

    private fun buildScreen(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SamSkin.background(this@SamSettingsActivity))
        }
        root.addView(buildHeader())

        val scroll = ScrollView(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(IosUi.dp(this@SamSettingsActivity, 16f), 0, IosUi.dp(this@SamSettingsActivity, 16f), IosUi.dp(this@SamSettingsActivity, 28f))
        }
        column.addView(buildIdentityCard())
        column.addView(sectionLabel("LOCAL AI"))
        column.addView(SamBrainView(this) {
            navRow("sparkle", "Memories") { _, _ -> }
        })
        column.addView(sectionLabel("VOICE"))
        column.addView(
            group(
                navRow("mic", "Voice Profile") { row, value ->
                    voiceProfileRow = value
                },
                navRow("sliders", "Speaking Rate") { row, value ->
                    row.setOnClickListener { chooseSpeakingRate(value) }
                    value.text = formatRate(SamSettings.getSpeakingRate())
                },
                navRow("wave", "Voice Responsiveness") { row, value ->
                    row.setOnClickListener { chooseResponsiveness(value) }
                    value.text = responsivenessLabel(SamSettings.getResponsiveness())
                },
                handsFreeRow(),
            )
        )
        column.addView(sectionLabel("PERSONALITY"))
        column.addView(
            group(
                navRow("smile", "Core Personality") { row, value ->
                    row.setOnClickListener { choosePersonality(value) }
                    value.text = SamSettings.PERSONALITIES.firstOrNull { it.first == SamSettings.getPersonality() }?.second ?: "Balanced"
                },
                navRow("sparkle", "Humor Level") { row, value ->
                    row.setOnClickListener { chooseHumor(value) }
                    value.text = HUMOR_LABELS[SamSettings.getHumor()]
                },
                navRow("person", "Formality") { row, value ->
                    row.setOnClickListener { chooseFormality(value) }
                    value.text = FORMALITY_LABELS[SamSettings.getFormality()]
                },
            )
        )
        column.addView(sectionLabel("APPEARANCE"))
        column.addView(
            group(
                navRow("person", "Avatar Style") { row, value ->
                    row.setOnClickListener { chooseAvatar(value) }
                    value.text = SamSettings.AVATARS.firstOrNull { it.first == SamSettings.getAvatarStyle() }?.second ?: "Realistic"
                },
                navRow("palette", "Interface Color") { row, value ->
                    row.setOnClickListener { chooseColour() }
                    value.text = ""
                    value.setBackgroundColor(SamSettings.getInterfaceColor())
                    value.layoutParams = LinearLayout.LayoutParams(IosUi.dp(this, 18f), IosUi.dp(this, 18f)).apply {
                        marginEnd = IosUi.dp(this@SamSettingsActivity, 8f)
                    }
                },
            )
        )
        column.addView(sectionLabel("PRIVACY"))
        column.addView(
            group(
                navRow("shield", "Data & Privacy") { row, value ->
                    row.setOnClickListener { chooseTraining() }
                    value.text = if (SamSettings.getAllowTraining()) "On" else "Off"
                },
                navRow("lock", "Conversation History") { row, value ->
                    row.setOnClickListener { chooseHistory(value) }
                    value.text = historyLabel()
                },
            )
        )
        column.addView(
            TextView(this).apply {
                text = "Sam answers alarms, timers, calls, messages, maths, conversions and the rest of " +
                    "the built-in skills without a text model installed. A model is only used for " +
                    "questions those skills do not recognise."
                textSize = 12f
                setTextColor(SamSkin.faint(this@SamSettingsActivity))
                setPadding(IosUi.dp(this@SamSettingsActivity, 4f), IosUi.dp(this@SamSettingsActivity, 14f), IosUi.dp(this@SamSettingsActivity, 4f), 0)
            }
        )

        scroll.addView(column)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    /** The top bar: back, a centred title, and the small round profile shortcut from the design. */
    private fun buildHeader(): View {
        val height = IosUi.dp(this, 56f)
        val bar = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height)
        }
        bar.addView(
            TextView(this).apply {
                text = "\u2039  Settings"
                textSize = 17f
                setTextColor(IosUi.accent(this@SamSettingsActivity))
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setPadding(IosUi.dp(this@SamSettingsActivity, 16f), 0, IosUi.dp(this@SamSettingsActivity, 16f), 0)
                setOnClickListener { finish() }
                contentDescription = "Back to settings"
            },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.START
            }
        )
        bar.addView(
            TextView(this).apply {
                text = "Sam"
                textSize = 18f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(SamSkin.text(this@SamSettingsActivity))
                gravity = Gravity.CENTER
            },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.CENTER
            }
        )
        val avatar = FrameLayout(this).apply {
            background = circle(IosUi.accent(this@SamSettingsActivity), filled = false)
            isClickable = true
            contentDescription = "Voice profile"
            setOnClickListener {
                startActivity(android.content.Intent(this@SamSettingsActivity, SamVoiceProfileActivity::class.java))
            }
            addView(SamIcon(this@SamSettingsActivity, "wave", IosUi.accent(this@SamSettingsActivity)), FrameLayout.LayoutParams(
                IosUi.dp(this@SamSettingsActivity, 18f), IosUi.dp(this@SamSettingsActivity, 18f), Gravity.CENTER
            ))
        }
        bar.addView(avatar, FrameLayout.LayoutParams(
            IosUi.dp(this, 38f), IosUi.dp(this, 38f)
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            marginEnd = IosUi.dp(this@SamSettingsActivity, 16f)
        })
        return bar
    }

    private fun buildIdentityCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(SamSkin.card(this@SamSettingsActivity), 16f)
            setPadding(IosUi.dp(this@SamSettingsActivity, 16f), IosUi.dp(this@SamSettingsActivity, 16f), IosUi.dp(this@SamSettingsActivity, 16f), IosUi.dp(this@SamSettingsActivity, 16f))
        }
        val badge = FrameLayout(this).apply {
            background = circle(IosUi.accent(this@SamSettingsActivity), filled = false)
            addView(SamIcon(this@SamSettingsActivity, "wave", IosUi.accent(this@SamSettingsActivity)), FrameLayout.LayoutParams(
                IosUi.dp(this@SamSettingsActivity, 34f), IosUi.dp(this@SamSettingsActivity, 34f), Gravity.CENTER
            ))
        }
        card.addView(badge, LinearLayout.LayoutParams(IosUi.dp(this, 64f), IosUi.dp(this, 64f)))
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(IosUi.dp(this@SamSettingsActivity, 14f), 0, 0, 0)
        }
        column.addView(TextView(this).apply {
            text = "Sam"
            textSize = 24f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SamSkin.text(this@SamSettingsActivity))
        })
        column.addView(TextView(this).apply {
            text = "Your virtual assistant"
            textSize = 14f
            setTextColor(SamSkin.muted(this@SamSettingsActivity))
            setPadding(0, IosUi.dp(this@SamSettingsActivity, 2f), 0, IosUi.dp(this@SamSettingsActivity, 6f))
        })
        val ready = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        ready.addView(View(this).apply {
            background = circle(IosUi.accent(this@SamSettingsActivity), filled = true)
        }, LinearLayout.LayoutParams(IosUi.dp(this, 8f), IosUi.dp(this, 8f)))
        ready.addView(TextView(this).apply {
            text = if (SamVoiceProfile.isEnrolled()) "Ready, voice profile learned" else "Ready"
            textSize = 12f
            setTextColor(IosUi.accent(this@SamSettingsActivity))
            setPadding(IosUi.dp(this@SamSettingsActivity, 6f), 0, 0, 0)
        })
        column.addView(ready)
        card.addView(column, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return card
    }

    // ── Rows ────────────────────────────────────────────────────────────────

    /**
     * One settings row, with an icon, a title, an optional value and a chevron.
     *
     * [configure] receives the row and the value label so a caller can set the click handler and
     * the current value together, which keeps both in one place instead of three.
     */
    private fun navRow(
        icon: String,
        title: String,
        configure: (View, TextView) -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(IosUi.dp(this@SamSettingsActivity, 14f), IosUi.dp(this@SamSettingsActivity, 13f), IosUi.dp(this@SamSettingsActivity, 14f), IosUi.dp(this@SamSettingsActivity, 13f))
        }
        val iconView = SamIcon(this, icon, IosUi.accent(this))
        row.addView(iconView, LinearLayout.LayoutParams(IosUi.dp(this, 22f), IosUi.dp(this, 22f)))
        row.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(SamSkin.text(this@SamSettingsActivity))
            setPadding(IosUi.dp(this@SamSettingsActivity, 14f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val value = TextView(this).apply {
            textSize = 14f
            setTextColor(SamSkin.muted(this@SamSettingsActivity))
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(value)
        row.addView(TextView(this).apply {
            text = "\u203A"
            textSize = 20f
            setTextColor(SamSkin.faint(this@SamSettingsActivity))
            setPadding(IosUi.dp(this@SamSettingsActivity, 8f), 0, 0, 0)
        })
        configure(row, value)
        if (title == "Voice Profile") {
            row.setOnClickListener {
                startActivity(android.content.Intent(this, SamVoiceProfileActivity::class.java))
            }
        }
        return row
    }

    private fun handsFreeRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(IosUi.dp(this@SamSettingsActivity, 14f), IosUi.dp(this@SamSettingsActivity, 8f), IosUi.dp(this@SamSettingsActivity, 14f), IosUi.dp(this@SamSettingsActivity, 8f))
        }
        row.addView(SamIcon(this, "wave", IosUi.accent(this)), LinearLayout.LayoutParams(IosUi.dp(this, 22f), IosUi.dp(this, 22f)))
        row.addView(TextView(this).apply {
            text = "Hands-Free Mode"
            textSize = 16f
            setTextColor(SamSkin.text(this@SamSettingsActivity))
            setPadding(IosUi.dp(this@SamSettingsActivity, 14f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        handsFreeRow = SwitchCompat(this).apply {
            isChecked = SamSettings.getHandsFree()
            setOnCheckedChangeListener { _, checked -> SamSettings.setHandsFree(checked) }
            contentDescription = "Listen for the wake words without pressing anything"
        }
        row.addView(handsFreeRow)
        return row
    }

    private fun group(vararg rows: View): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(SamSkin.card(this@SamSettingsActivity), 16f)
        }
        rows.forEachIndexed { index, row ->
            if (index > 0) card.addView(View(this).apply { setBackgroundColor(SamSkin.divider(this@SamSettingsActivity)) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
            card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        return card
    }

    private fun sectionLabel(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        letterSpacing = 0.08f
        setTextColor(SamSkin.faint(this@SamSettingsActivity))
        setPadding(IosUi.dp(this@SamSettingsActivity, 4f), IosUi.dp(this@SamSettingsActivity, 18f), 0, IosUi.dp(this@SamSettingsActivity, 8f))
    }

    private fun rounded(colour: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = IosUi.dp(this@SamSettingsActivity, radius).toFloat()
    }

    private fun circle(colour: Int, filled: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        if (filled) setColor(colour) else {
            setColor(Color.TRANSPARENT)
            setStroke(IosUi.dp(this@SamSettingsActivity, 1.5f), colour)
        }
    }

    // ── Choosers ────────────────────────────────────────────────────────────

    private fun chooseSpeakingRate(value: TextView) {
        val bar = seekBar(50, 200, (SamSettings.getSpeakingRate() * 100).roundToInt())
        val preview = TextView(this).apply {
            text = formatRate(SamSettings.getSpeakingRate())
            textSize = 13f
            setTextColor(SamSkin.muted(this@SamSettingsActivity))
            setPadding(0, IosUi.dp(this@SamSettingsActivity, 10f), 0, 0)
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seek: SeekBar, progress: Int, fromUser: Boolean) {
                preview.text = formatRate(progress / 100f)
            }
            override fun onStartTrackingTouch(seek: SeekBar) {}
            override fun onStopTrackingTouch(seek: SeekBar) {}
        })
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(IosUi.dp(this@SamSettingsActivity, 20f), IosUi.dp(this@SamSettingsActivity, 8f), IosUi.dp(this@SamSettingsActivity, 20f), 0)
            addView(preview)
            addView(bar)
        }
        PrismDialogs.Builder(this)
            .setTitle("Speaking Rate")
            .setMessage("How fast Sam reads replies aloud. The voice's own rate is 1.0x.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                SamSettings.setSpeakingRate(bar.progress / 100f)
                value.text = formatRate(SamSettings.getSpeakingRate())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseResponsiveness(value: TextView) {
        val options = listOf("Deliberate", "Normal", "Eager")
        val current = when {
            SamSettings.getResponsiveness() < 0.7f -> 0
            SamSettings.getResponsiveness() > 1.4f -> 2
            else -> 1
        }
        PrismDialogs.Builder(this)
            .setTitle("Voice Responsiveness")
            .setMessage("How long Sam waits after you stop talking before answering. Eager ends the turn sooner.")
            .setSingleChoiceItems(options.toTypedArray(), current) { dialog, which ->
                SamSettings.setResponsiveness(if (which == 0) 0.5f else if (which == 2) 1.8f else 1f)
                value.text = options[which]
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun choosePersonality(value: TextView) {
        PrismDialogs.Builder(this)
            .setTitle("Core Personality")
            .setSingleChoiceItems(
                SamSettings.PERSONALITIES.map { it.second }.toTypedArray(),
                SamSettings.PERSONALITIES.indexOfFirst { it.first == SamSettings.getPersonality() }.coerceAtLeast(0),
            ) { dialog, which ->
                SamSettings.setPersonality(SamSettings.PERSONALITIES[which].first)
                value.text = SamSettings.PERSONALITIES[which].second
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseHumor(value: TextView) {
        PrismDialogs.Builder(this)
            .setTitle("Humor Level")
            .setSingleChoiceItems(HUMOR_LABELS, SamSettings.getHumor()) { dialog, which ->
                SamSettings.setHumor(which)
                value.text = HUMOR_LABELS[which]
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseFormality(value: TextView) {
        PrismDialogs.Builder(this)
            .setTitle("Formality")
            .setSingleChoiceItems(FORMALITY_LABELS, SamSettings.getFormality()) { dialog, which ->
                SamSettings.setFormality(which)
                value.text = FORMALITY_LABELS[which]
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseAvatar(value: TextView) {
        PrismDialogs.Builder(this)
            .setTitle("Avatar Style")
            .setSingleChoiceItems(
                SamSettings.AVATARS.map { it.second }.toTypedArray(),
                SamSettings.AVATARS.indexOfFirst { it.first == SamSettings.getAvatarStyle() }.coerceAtLeast(0),
            ) { dialog, which ->
                SamSettings.setAvatarStyle(SamSettings.AVATARS[which].first)
                value.text = SamSettings.AVATARS[which].second
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseColour() {
        val names = listOf("Prism blue", "Violet", "Cyan", "Amber", "Rose")
        val colours = intArrayOf(0xFF4F8BFF.toInt(), 0xFF8B6BFF.toInt(), 0xFF2ED3E0.toInt(), 0xFFF2A33A.toInt(), 0xFFFF6B9A.toInt())
        PrismDialogs.Builder(this)
            .setTitle("Interface Color")
            .setSingleChoiceItems(names.toTypedArray(), colours.indexOfFirst { it == SamSettings.getInterfaceColor() }.coerceAtLeast(0)) { dialog, which ->
                SamSettings.setInterfaceColor(colours[which])
                dialog.dismiss()
                // Rebuilt rather than partly repainted: the colour is used by icons and labels all
                // over the screen, and finding every one of them to recolour is more code than
                // laying the screen out again.
                setContentView(buildScreen())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseTraining() {
        PrismDialogs.Builder(this)
            .setTitle("Data & Privacy")
            .setMultiChoiceItems(
                arrayOf("Use my conversations to improve Sam on this device"),
                booleanArrayOf(SamSettings.getAllowTraining()),
            ) { _, which, isChecked ->
                if (which == 0) SamSettings.setAllowTraining(isChecked)
            }
            .setMessage("Nothing is sent anywhere. This only lets an on-device training run use what you and Sam said.")
            .setPositiveButton("Done") { _, _ -> setContentView(buildScreen()) }
            .show()
    }

    private fun chooseHistory(value: TextView) {
        val labels = listOf("Forever", "7 days", "30 days", "90 days", "1 year")
        val days = listOf(0, 7, 30, 90, 365)
        PrismDialogs.Builder(this)
            .setTitle("Conversation History")
            .setSingleChoiceItems(labels.toTypedArray(), days.indexOf(SamSettings.getHistoryDays()).coerceAtLeast(0)) { dialog, which ->
                SamSettings.setHistoryDays(days[which])
                value.text = labels[which]
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun seekBar(min: Int, max: Int, value: Int): SeekBar = SeekBar(this).apply {
        this.min = min
        this.max = max
        progress = value.coerceIn(min, max)
        setPadding(0, IosUi.dp(this@SamSettingsActivity, 12f), 0, IosUi.dp(this@SamSettingsActivity, 12f))
    }

    private fun formatRate(rate: Float): String = String.format("%.1fx", rate)

    private fun responsivenessLabel(rate: Float): String = when {
        rate < 0.7f -> "Deliberate"
        rate > 1.4f -> "Eager"
        else -> "Normal"
    }

    private fun historyLabel(): String = when (SamSettings.getHistoryDays()) {
        0 -> "Forever"
        365 -> "1 year"
        else -> SamSettings.getHistoryDays().toString() + " days"
    }

    private companion object {
        val HUMOR_LABELS = arrayOf("Off", "Light", "Playful", "Very playful")
        val FORMALITY_LABELS = arrayOf("Casual", "Relaxed", "Professional", "Formal")
    }
}

/**
 * A small line icon, drawn rather than shipped as a bitmap.
 *
 * The settings rows are a column of glyphs at one weight and one tint, and five PNGs per density
 * would be more files than the whole screen. Everything is stroked in the accent colour instead, so
 * changing the interface colour recolours the icons with it.
 */
class SamIcon(context: Context, private val kind: String, private val tint: Int) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = IosUi.dp(context, 1.7f).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = tint
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = IosUi.dp(context, 24f)
        setMeasuredDimension(
            resolveSize(size, widthMeasureSpec),
            resolveSize(size, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) / 2f * 0.86f
        when (kind) {
            "mic" -> {
                val capsule = RectF(cx - r * 0.34f, cy - r * 0.82f, cx + r * 0.34f, cy + r * 0.12f)
                canvas.drawRoundRect(capsule, r * 0.34f, r * 0.34f, paint)
                canvas.drawArc(RectF(cx - r * 0.62f, cy - r * 0.42f, cx + r * 0.62f, cy + r * 0.6f), 0f, 180f, false, paint)
                canvas.drawLine(cx, cy + r * 0.6f, cx, cy + r * 0.92f, paint)
            }
            "sliders" -> {
                canvas.drawLine(cx - r * 0.8f, cy - r * 0.36f, cx + r * 0.8f, cy - r * 0.36f, paint)
                canvas.drawCircle(cx - r * 0.18f, cy - r * 0.36f, r * 0.2f, paint)
                canvas.drawLine(cx - r * 0.8f, cy + r * 0.36f, cx + r * 0.8f, cy + r * 0.36f, paint)
                canvas.drawCircle(cx + r * 0.24f, cy + r * 0.36f, r * 0.2f, paint)
            }
            "wave" -> {
                val heights = floatArrayOf(0.22f, 0.44f, 0.72f, 0.44f, 0.66f, 0.34f, 0.18f)
                heights.forEachIndexed { index, factor ->
                    val x = cx + (index - (heights.size - 1) / 2f) * r * 0.26f
                    canvas.drawLine(x, cy - r * factor, x, cy + r * factor, paint)
                }
            }
            "smile" -> {
                canvas.drawCircle(cx, cy, r * 0.9f, paint)
                canvas.drawCircle(cx - r * 0.3f, cy - r * 0.2f, r * 0.08f, paint)
                canvas.drawCircle(cx + r * 0.3f, cy - r * 0.2f, r * 0.08f, paint)
                canvas.drawArc(RectF(cx - r * 0.42f, cy - r * 0.12f, cx + r * 0.42f, cy + r * 0.5f), 20f, 140f, false, paint)
            }
            "person" -> {
                canvas.drawCircle(cx, cy - r * 0.34f, r * 0.34f, paint)
                canvas.drawArc(RectF(cx - r * 0.62f, cy + r * 0.02f, cx + r * 0.62f, cy + r * 1.02f), 200f, 140f, false, paint)
            }
            "palette" -> {
                canvas.drawCircle(cx, cy, r * 0.9f, paint)
                canvas.drawCircle(cx - r * 0.3f, cy - r * 0.15f, r * 0.1f, paint)
                canvas.drawCircle(cx + r * 0.15f, cy + r * 0.3f, r * 0.1f, paint)
                canvas.drawCircle(cx + r * 0.45f, cy - r * 0.25f, r * 0.1f, paint)
            }
            "shield" -> {
                val path = Path().apply {
                    moveTo(cx, cy - r * 0.9f)
                    lineTo(cx + r * 0.72f, cy - r * 0.5f)
                    lineTo(cx + r * 0.58f, cy + r * 0.42f)
                    lineTo(cx, cy + r * 0.94f)
                    lineTo(cx - r * 0.58f, cy + r * 0.42f)
                    lineTo(cx - r * 0.72f, cy - r * 0.5f)
                    close()
                }
                canvas.drawPath(path, paint)
            }
            "lock" -> {
                canvas.drawRoundRect(RectF(cx - r * 0.62f, cy - r * 0.1f, cx + r * 0.62f, cy + r * 0.86f), r * 0.18f, r * 0.18f, paint)
                canvas.drawArc(RectF(cx - r * 0.38f, cy - r * 0.86f, cx + r * 0.38f, cy + r * 0.34f), 180f, 180f, false, paint)
            }
            "sparkle" -> {
                val path = Path().apply {
                    moveTo(cx, cy - r * 0.95f)
                    lineTo(cx + r * 0.22f, cy - r * 0.22f)
                    lineTo(cx + r * 0.95f, cy)
                    lineTo(cx + r * 0.22f, cy + r * 0.22f)
                    lineTo(cx, cy + r * 0.95f)
                    lineTo(cx - r * 0.22f, cy + r * 0.22f)
                    lineTo(cx - r * 0.95f, cy)
                    lineTo(cx - r * 0.22f, cy - r * 0.22f)
                    close()
                }
                canvas.drawPath(path, paint)
            }
            else -> canvas.drawCircle(cx, cy, r * 0.9f, paint)
        }
    }
}
