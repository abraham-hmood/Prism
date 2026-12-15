package com.prism.launcher.sam

import com.prism.core.PrismPlatform

/**
 * Everything the Sam settings screen changes, stored once for every Prism target.
 *
 * The phone, the headset and the desktop all read this object rather than keeping a copy each, so a
 * setting changed on one is the setting the others use. Values are written immediately, the same way
 * [com.prism.launcher.PrismSettings] works, so there is no Save button anywhere.
 */
object SamSettings {

    private const val PREFS = "prism_sam"

    // ── Voice ───────────────────────────────────────────────────────────────

    /** How fast Sam speaks, as a multiplier of the voice engine's normal rate. */
    fun getSpeakingRate(): Float = prefs().getFloat("speaking_rate", 1f).coerceIn(0.5f, 2f)

    fun setSpeakingRate(value: Float) =
        prefs().edit().putFloat("speaking_rate", value.coerceIn(0.5f, 2f)).apply()

    /**
     * How quickly Sam answers after the user stops talking, 0 (deliberate) to 2 (eager).
     *
     * It is used as a multiplier on the silence window the listener waits for: a higher value ends
     * the turn sooner. Stored as a float rather than an enum so the slider can be continuous.
     */
    fun getResponsiveness(): Float = prefs().getFloat("responsiveness", 1f).coerceIn(0f, 2f)

    fun setResponsiveness(value: Float) =
        prefs().edit().putFloat("responsiveness", value.coerceIn(0f, 2f)).apply()

    /** Whether Sam listens for its wake words without the user pressing anything. */
    fun getHandsFree(): Boolean = prefs().getBoolean("hands_free", false)

    fun setHandsFree(value: Boolean) = prefs().edit().putBoolean("hands_free", value).apply()

    // ── Personality ─────────────────────────────────────────────────────────

    const val PERSONALITY_BALANCED = "balanced"
    const val PERSONALITY_WARM = "warm"
    const val PERSONALITY_WITTY = "witty"
    const val PERSONALITY_DIRECT = "direct"
    const val PERSONALITY_CURIOUS = "curious"

    val PERSONALITIES = listOf(
        PERSONALITY_BALANCED to "Balanced",
        PERSONALITY_WARM to "Warm",
        PERSONALITY_WITTY to "Witty",
        PERSONALITY_DIRECT to "Direct",
        PERSONALITY_CURIOUS to "Curious",
    )

    fun getPersonality(): String = prefs().getString("personality", PERSONALITY_BALANCED) ?: PERSONALITY_BALANCED

    fun setPersonality(value: String) =
        prefs().edit().putString("personality", value).apply()

    /** 0 (serious) to 3 (playful). */
    fun getHumor(): Int = prefs().getInt("humor", 1).coerceIn(0, 3)

    fun setHumor(value: Int) = prefs().edit().putInt("humor", value.coerceIn(0, 3)).apply()

    /** 0 (casual) to 3 (formal). */
    fun getFormality(): Int = prefs().getInt("formality", 1).coerceIn(0, 3)

    fun setFormality(value: Int) = prefs().edit().putInt("formality", value.coerceIn(0, 3)).apply()

    // ── Appearance ──────────────────────────────────────────────────────────

    const val AVATAR_REALISTIC = "realistic"
    const val AVATAR_STYLIZED = "stylized"
    const val AVATAR_HOLOGRAM = "hologram"

    val AVATARS = listOf(
        AVATAR_REALISTIC to "Realistic",
        AVATAR_STYLIZED to "Stylized",
        AVATAR_HOLOGRAM to "Hologram",
    )

    fun getAvatarStyle(): String = prefs().getString("avatar_style", AVATAR_REALISTIC) ?: AVATAR_REALISTIC

    fun setAvatarStyle(value: String) = prefs().edit().putString("avatar_style", value).apply()

    /** ARGB tint for Sam's interface. */
    fun getInterfaceColor(): Int = prefs().getInt("interface_color", 0xFF4F8BFF.toInt())

    fun setInterfaceColor(value: Int) = prefs().edit().putInt("interface_color", value).apply()

    /**
     * Whether Sam's own body is the only thing shown behind a conversation.
     *
     * The conversation screen has a button for this. It is remembered rather than reset on every
     * open, because someone who hid everything but Sam meant it.
     */
    fun getShowFemaleModel(): Boolean = prefs().getBoolean("show_female_model", true)

    fun setShowFemaleModel(value: Boolean) =
        prefs().edit().putBoolean("show_female_model", value).apply()

    // ── Privacy ─────────────────────────────────────────────────────────────

    /** Whether conversations may be used for on-device training. Off unless asked for. */
    fun getAllowTraining(): Boolean = prefs().getBoolean("allow_training", false)

    fun setAllowTraining(value: Boolean) = prefs().edit().putBoolean("allow_training", value).apply()

    /** Days a transcript is kept. 0 means forever. */
    fun getHistoryDays(): Int = prefs().getInt("history_days", 0)

    fun setHistoryDays(value: Int) = prefs().edit().putInt("history_days", value.coerceAtLeast(0)).apply()

    // ── Behaviour ───────────────────────────────────────────────────────────

    /**
     * Whether the built-in skills answer before a text model is asked.
     *
     * On by default: the point of the skills is that alarms, timers, calls, maths, conversions and
     * the rest keep working on a device with no model installed at all. A model is still consulted
     * for anything the skills do not recognise.
     */
    fun getSkillsFirst(): Boolean = prefs().getBoolean("skills_first", true)

    fun setSkillsFirst(value: Boolean) = prefs().edit().putBoolean("skills_first", value).apply()

    /** Whether Sam speaks replies aloud as well as showing them. */
    fun getSpeakReplies(): Boolean = prefs().getBoolean("speak_replies", false)

    fun setSpeakReplies(value: Boolean) = prefs().edit().putBoolean("speak_replies", value).apply()

    private fun prefs() = PrismPlatform.host.prefs(PREFS)
}
