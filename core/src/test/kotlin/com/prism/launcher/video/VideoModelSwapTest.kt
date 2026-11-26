package com.prism.launcher.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The mapping itself can only be exercised on a device; the DECISION is pure, and the decision is
 * what used to leave a multi-gigabyte model with nowhere to live.
 */
class VideoModelSwapTest {

    private val mb = 1L shl 20
    private val gb = 1L shl 30

    @Test
    fun `a model that fits free RAM is left on the accelerator path`() {
        assertNull(VideoModelSwap.arenaBytes(modelMemoryBytes = 6 * gb, availableBytes = 10 * gb, weightsBytes = 5 * gb))
    }

    @Test
    fun `weights larger than free RAM do not get a giant compute arena`() {
        // The Wan 1.3B case from the phone: 4.4 GB of weights, 3.7 GB free. The old decision
        // allocated 1.9 GB of compute on top, then LMKD killed the process for thrashing. A
        // compute arena cannot hold file-backed weights; the right answer is no arena.
        assertNull(VideoModelSwap.arenaBytes(modelMemoryBytes = 6 * gb, availableBytes = 3 * gb, weightsBytes = 5 * gb))
    }

    @Test
    fun `a small working set with oversized weights is not swapped either`() {
        assertNull(VideoModelSwap.arenaBytes(modelMemoryBytes = 512 * mb, availableBytes = 2 * gb, weightsBytes = 5 * gb))
    }

    @Test
    fun `a small shortfall is still given the minimum arena when paging is off`() {
        // 4 GB working set + 1 GB headroom = 5 GB; 100 MB free short of that, and the weights fit.
        val arena = VideoModelSwap.arenaBytes(
            modelMemoryBytes = 4 * gb,
            availableBytes = 5 * gb - 100 * mb,
            weightsBytes = 2 * gb,
            pageActive = false,
        )

        assertNotNull(arena)
        assertEquals(512L * mb, arena)
    }

    @Test
    fun `active paging engages the arena before RAM is exhausted`() {
        // The same device with paging on: the arena is measured against three quarters of free RAM,
        // so the transient buffers live in the pageable mapping while there is still headroom.
        val available = 5 * gb - 100 * mb
        val arena = VideoModelSwap.arenaBytes(
            modelMemoryBytes = 4 * gb,
            availableBytes = available,
            weightsBytes = 2 * gb,
            pageActive = true,
        )

        assertNotNull(arena)
        assertEquals(4 * gb + gb - available * 3 / 4, arena)
    }

    @Test
    fun `an unmeasurable host does not get an arena based on a guess`() {
        assertNull(VideoModelSwap.arenaBytes(modelMemoryBytes = 6 * gb, availableBytes = 0L, weightsBytes = 5 * gb))
    }

    @Test
    fun `a small project is measured by its own canvas not the model's native one`() {
        val weights = 2_600 * mb
        val workingSet = VideoModelSwap.scaledWorkingSetBytes(
            modelMemoryBytes = 6 * gb,
            weightsBytes = weights,
            nativeWidth = 832,
            nativeHeight = 480,
            nativeFrames = 33,
            width = 128,
            height = 128,
            frames = 33,
        )

        assertTrue(workingSet < 3 * gb, "a 128x128 render still measured as a native 6 GB canvas")
        assertNull(
            VideoModelSwap.arenaBytes(
                modelMemoryBytes = workingSet,
                availableBytes = 3 * gb,
                weightsBytes = weights,
                pageActive = true,
            ),
        )
    }
}
