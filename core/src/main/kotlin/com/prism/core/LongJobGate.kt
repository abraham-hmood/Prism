package com.prism.core

/**
 * VR_IMPLEMENTATION.md, Phase 7 — "heat reaches the work".
 *
 * A long job started on a device that is already warm is the one thing a thermal governor cannot
 * save you from: Android will cut the clocks part-way through, the job will take three times as long
 * and heat the device further, and the result is a stutter that arrives from nowhere. This is the
 * refusal, asked once, by every job the phase names:
 *
 *  * mining
 *  * Nora's training and Aether's training
 *  * quantisation
 *  * a VideoCraft render
 *  * a drive compression
 *
 * It lives in `core` because half of those jobs are services in `app` and one (drive compression)
 * is queued here. It is deliberately a question and not a scheduler: the caller decides what to tell
 * the user and whether to stand down or wait, which is why this returns a sentence rather than a
 * boolean.
 */
object LongJobGate {

    /**
     * Why [job] may not start right now, or null when it may.
     *
     * [job] is the work's name as a person would say it ("A drive compression"), so the refusal reads
     * as a sentence wherever it is shown: a notification, a page, a log line.
     */
    fun refusal(job: String): String? {
        if (PrismSustain.throttling) {
            return "$job cannot start: the device is throttling, so the work would run slowly and heat it further."
        }
        if (PrismSustain.nearThrottle) {
            return "$job cannot start: the device is near its thermal limit. Try again once it has cooled."
        }
        return null
    }

    /** The same question, for a caller that only wants a boolean. */
    fun allowed(job: String): Boolean = refusal(job) == null
}
