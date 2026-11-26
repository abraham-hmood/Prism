package com.prism.launcher.videocraft

import kotlin.math.roundToLong

/**
 * A deliberately simple remaining-time estimate for a render.
 *
 * The engine reports coarse fractions: planning ends at 0.06, the clip loop occupies most of the
 * remaining range, and assembly starts at 0.97. A linear estimate over the whole render is honest
 * about being approximate and avoids the misleading "0 seconds left" produced by measuring only the
 * current stage. The caller supplies the render's start time, which survives stage changes.
 */
object VideoCraftEta {

    /** Below this there is not enough information for a useful estimate. */
    private const val MIN_PROGRESS = 0.02f

    /** Above this the render is assembling, so a more precise estimate is not meaningful. */
    private const val MAX_PROGRESS = 0.995f

    /**
     * Seconds left, or null when the render has not produced a usable fraction yet.
     *
     * [now] is injectable so the arithmetic can be tested without sleeping.
     */
    fun remainingSeconds(
        startedAt: Long,
        progress: Float,
        now: Long = System.currentTimeMillis(),
    ): Long? {
        if (startedAt <= 0L) return null
        val fraction = progress.coerceIn(0f, 1f)
        if (fraction <= MIN_PROGRESS || fraction >= MAX_PROGRESS) return null
        val elapsed = (now - startedAt).coerceAtLeast(0L) / 1_000L
        if (elapsed <= 0L) return null
        return (elapsed * ((1.0 - fraction) / fraction)).roundToLong().coerceAtLeast(0L)
    }

    /** A compact clock label for an ETA, e.g. `4:12`, `1:04:12`, or `<1m`. */
    fun label(seconds: Long?): String? {
        if (seconds == null) return null
        if (seconds < 60L) return "<1m"
        val hours = seconds / 3_600L
        val minutes = (seconds % 3_600L) / 60L
        val rest = seconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, rest)
        } else {
            "%d:%02d".format(minutes, rest)
        }
    }
}
