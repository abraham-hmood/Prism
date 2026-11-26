package com.prism.launcher.videocraft

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VideoCraftEtaTest {

    @Test
    fun `remaining time scales with the finished fraction`() {
        // One minute in at 25% means another three minutes.
        assertEquals(180L, VideoCraftEta.remainingSeconds(1_000L, 0.25f, 61_000L))
        assertEquals(540L, VideoCraftEta.remainingSeconds(1_000L, 0.10f, 61_000L))
    }

    @Test
    fun `there is no estimate before progress or once the render is finishing`() {
        assertNull(VideoCraftEta.remainingSeconds(0L, 0.50f, 61_000L))
        assertNull(VideoCraftEta.remainingSeconds(1_000L, 0f, 61_000L))
        assertNull(VideoCraftEta.remainingSeconds(1_000L, 0.01f, 61_000L))
        assertNull(VideoCraftEta.remainingSeconds(1_000L, 1f, 61_000L))
    }

    @Test
    fun `labels stay readable from under a minute to hours`() {
        assertNull(VideoCraftEta.label(null))
        assertEquals("<1m", VideoCraftEta.label(0L))
        assertEquals("<1m", VideoCraftEta.label(59L))
        assertEquals("1:00", VideoCraftEta.label(60L))
        assertEquals("1:01:00", VideoCraftEta.label(3_660L))
    }
}
