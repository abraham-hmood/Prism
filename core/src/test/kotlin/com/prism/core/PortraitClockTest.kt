package com.prism.core

import com.prism.launcher.podcasts.portrait.PortraitClock
import kotlin.test.Test
import kotlin.test.assertTrue

/** The talking portrait's clock: smooth between the player's few reports a second, never backwards. */
class PortraitClockTest {
    @Test
    fun framesMoveEveryFrameBetweenCoarseReports() {
        val clock = PortraitClock()
        val frameNanos = 16_666_667L
        var last = -1L
        var biggest = 0L
        var stalls = 0
        // Three seconds at 60 fps; the player reports its position every 300 ms, a little late each time.
        for (frame in 0 until 180) {
            val now = frame * frameNanos
            val realMs = now / 1_000_000
            val reported = (realMs / 300) * 300 - 20
            val ms = clock.time(reported.coerceAtLeast(0), playing = true, now = now)
            if (last >= 0) {
                assertTrue(ms >= last, "went backwards at frame $frame: $last -> $ms")
                biggest = maxOf(biggest, ms - last)
                if (frame > 20 && ms == last) stalls++
            }
            last = ms
        }
        assertTrue(biggest < 60, "largest step ${biggest} ms (the raw reports jump 300 ms)")
        assertTrue(stalls < 5, "$stalls frames stood still")
    }

    @Test
    fun talkingFadesInsteadOfSnapping() {
        val clock = PortraitClock()
        val frame = 16_666_667L
        clock.talking(false, 0)
        val first = clock.talking(true, frame)
        assertTrue(first in 0.05f..0.3f, "one frame after speech starts the mouth is part-way ($first)")
        var w = first
        for (i in 2..30) w = clock.talking(true, i * frame)
        assertTrue(w > 0.95f, "after half a second it is fully talking ($w)")
    }
}
