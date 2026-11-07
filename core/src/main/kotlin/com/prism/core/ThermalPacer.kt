package com.prism.core

import kotlin.math.max
import kotlin.math.min

/**
 * Keeps long generation jobs (speech, podcasts, emotion tuning) running at a heat the phone can
 * hold, instead of running flat out until it is hot and then stopping to cool.
 *
 * ## Why the old way waited for an hour
 *
 * Work ran at full power until Android's thermal status said MODERATE or worse -- a lagging signal:
 * by then the clocks are already cut and the skin is hot -- then slept, or stopped outright at
 * CRITICAL and waited for minutes. A phone cools slowly and heats fast, so most of the time went to
 * waiting, and a job that kept hitting the ceiling was stopped by the system anyway.
 *
 * ## What this does instead
 *
 * Average power is what heats a phone, and average power is what this controls. After every step of
 * work (a decoder token, a flow-matching step, a sentence), [pace] sleeps for a share of the time the
 * step took, so that over any few seconds the job runs at [budget] of full power. The budget comes
 * from where the phone is HEADING, not where it is:
 *
 *  * Android's thermal headroom (how close SEVERE throttling is over the next 10 s, 1.0 = there),
 *    polled every 2 s while a job runs, and its trend over the last half minute, projected 30 s on;
 *  * the battery temperature, which is what Samsung's Device Health Manager watches when it stops an
 *    app for keeping a phone hot;
 *  * the thermal status as a backstop when the platform gives no headroom.
 *
 * Below a headroom of 0.65 the job runs at full speed. Above it the budget falls smoothly, down to
 * 15% near the throttling point -- never to zero: a slow job finishes, a stopped one does not. It
 * falls quickly and recovers slowly, so it does not oscillate. The result is a phone that sits warm
 * and steady and keeps producing, which is both faster overall and what keeps it from being killed.
 */
object ThermalPacer {

    /** Jobs running now; while any are, the platform polls headroom every few seconds. */
    @Volatile var activeJobs: Int = 0
        private set

    @Volatile private var budget = 1.0
    private val history = ArrayDeque<Pair<Long, Float>>()
    private var lastUpdate = 0L

    /** Marks a job running for [block]'s duration. */
    inline fun <T> job(block: () -> T): T {
        begin()
        try { return block() } finally { end() }
    }

    @Synchronized fun begin() { activeJobs++ }
    @Synchronized fun end() { activeJobs = (activeJobs - 1).coerceAtLeast(0) }

    /** Records a headroom reading (the platform calls this on every poll). */
    fun noteHeadroom(headroom: Float, now: Long = System.currentTimeMillis()) {
        synchronized(history) {
            history.addLast(now to headroom)
            while (history.size > 2 && now - history.first().first > 40_000) history.removeFirst()
        }
    }

    /**
     * Where heat is heading, on the headroom scale (1.0 = about to throttle): the latest headroom
     * projected 30 s along its trend, or the status and battery temperature when that is all there is.
     */
    fun pressure(now: Long = System.currentTimeMillis()): Double {
        val points = synchronized(history) { history.toList() }
        val fromHeadroom = if (points.isNotEmpty() && PrismPower.thermalHeadroom > 0f) {
            val latest = points.last().second.toDouble()
            val slope = if (points.size >= 2 && points.last().first > points.first().first) {
                (points.last().second - points.first().second).toDouble() / (points.last().first - points.first().first)
            } else 0.0
            // Rising heat is projected forward; falling heat is believed only halfway.
            latest + (if (slope > 0) slope * 30_000 else slope * 15_000)
        } else 0.0
        val fromStatus = when (PrismPower.thermalStatus) {
            0 -> 0.4; 1 -> 0.72; 2 -> 0.92; 3 -> 1.02; else -> 1.15
        }
        val t = PrismPower.batteryTempC
        val fromBattery = when {
            t <= 0f -> 0.0
            t < 36f -> 0.4
            else -> 0.6 + (t - 36f) * 0.075 // 41 °C ≈ 0.98, the zone where Samsung starts acting
        }
        return max(fromHeadroom, max(fromStatus, fromBattery))
    }

    /** The share of full power a long job may use now, 0.15..1. */
    fun budget(now: Long = System.currentTimeMillis()): Double {
        synchronized(this) {
            if (now - lastUpdate < 500) return budget
            val p = pressure(now)
            val target = when {
                p <= 0.65 -> 1.0
                p >= 1.05 -> 0.15
                else -> 1.0 - (p - 0.65) / 0.40 * 0.85
            }
            // Fast down, slow up: never let heat run ahead of the brake, never surge after a cool spell.
            val dt = ((now - lastUpdate).coerceIn(0, 10_000)) / 1000.0
            val rate = if (target < budget) 0.6 else 0.08
            budget += (target - budget) * min(1.0, rate * dt.coerceAtLeast(0.5))
            budget = budget.coerceIn(0.15, 1.0)
            if (PrismSustain.memoryPressure >= 3) budget = min(budget, 0.3)
            lastUpdate = now
            return budget
        }
    }

    /**
     * After a step of work that took [workMillis], rests long enough that the job averages [budget]
     * of full power. Nothing at all on a cool phone or a desktop.
     */
    fun pace(workMillis: Long) {
        if (workMillis <= 0) return
        val b = budget()
        if (b >= 0.999) return
        val rest = (workMillis * (1 - b) / b).toLong().coerceAtMost(4_000)
        if (rest > 2) {
            runCatching { Thread.sleep(rest) }
            rested.set(rested.get() + rest)
        }
    }

    /** Milliseconds this thread has rested in [pace], so an outer loop does not pace the same work twice. */
    private val rested = ThreadLocal.withInitial { 0L }
    fun restedMillis(): Long = rested.get()

    /** Times [block] and paces after it. */
    inline fun <T> step(block: () -> T): T {
        val started = System.currentTimeMillis()
        val result = block()
        pace(System.currentTimeMillis() - started)
        return result
    }

    /** True when it is warm enough that handing the work to a cooler machine is worth it. */
    fun preferOffload(): Boolean = budget() < 0.6

    fun describe(): String = "budget ${(budget() * 100).toInt()}%, pressure ${"%.2f".format(pressure())}"
}
