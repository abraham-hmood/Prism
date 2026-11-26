package com.prism.launcher.theme

import android.content.Context
import com.prism.launcher.minigames.PaperAudio

/**
 * What a theme's panels sound like when they are touched.
 *
 * The theme names a preset per moment (press, release, drop, open, close) and this is the one place
 * that turns those names into sound, through [PaperAudio]'s synthesis rather than through clips. A
 * theme with no `vr` block stays silent: it described no material, so there is no material to hear,
 * and inventing a click for it would be adding a sound the theme did not ask for.
 *
 * Press and release are separate on purpose. A press that only makes a sound on the way down reads
 * as a button that is not listening to the hand; the pair is what makes a controller feel like it
 * is touching something.
 */
object ThemeVrSounds {

    private const val TAG = "VrSounds"

    @Volatile
    private var started = false

    /** Idempotent: the stage calls it on start and the panel path may call it again. */
    fun start(context: Context) {
        if (started) return
        started = runCatching {
            PaperAudio.start(context.applicationContext)
            true
        }.getOrDefault(false)
    }

    /**
     * Plays the theme's answer for [interaction]; silence when the theme never described itself.
     *
     * [volume] falls off with distance and with how many panels are already talking, so a wall of
     * slates does not turn a tap into a shout.
     */
    fun play(spec: ThemeVrSpec?, interaction: String, volume: Float = 0.5f) {
        val described = spec ?: return
        playPreset(described.sound(interaction), volume)
    }

    /**
     * Plays one named synthesis preset.
     *
     * Phase 9's layout attribute `press="felt-thud"` names a sound directly rather than going
     * through a theme's moments, because a primitive can want a material voice the theme's five
     * moments do not cover. The preset is checked against the known list so a hand-edited layout
     * cannot ask for a sound that does not exist.
     */
    fun playPreset(preset: String, volume: Float = 0.35f) {
        if (!started) return
        if (preset !in VR_SOUND_PRESETS) return
        runCatching { PaperAudio.material(preset, volume) }
            .onFailure { PrismLog.warn(TAG, "no sound for $preset: ${it.message}") }
    }
}

/** The one line of logging this needs, kept out of the object above so it stays readable. */
private object PrismLog {
    fun warn(tag: String, message: String) =
        com.prism.launcher.PrismLogger.logWarning(tag, message)
}
