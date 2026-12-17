package com.prism.launcher.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The image-swap decision: when a checkpoint's transient work leaves RAM, and when it does not. */
class ImageModelSwapTest {

    private val mb = 1L shl 20
    private val gb = 1L shl 30

    @Test
    fun portraitGraphFitsWithoutChangingOtherMappings() {
        val limit = ImageModelSwap.mappingLimit(768, 1152)
        kotlin.test.assertTrue(limit in (2006 * mb)..Int.MAX_VALUE.toLong())
        assertEquals(2000 * mb, ImageModelSwap.mappingLimit(512, 512))
    }

    @Test
    fun aModelThatFitsLeavesRamAlone() {
        assertNull(ImageModelSwap.arenaBytes(workingSetBytes = 3 * gb, availableBytes = 8 * gb))
    }

    @Test
    fun aWorkingSetOverTheReserveRoutesItsShortfall() {
        // 4 GB free means a 3 GB reserve; a 4 GB working set leaves 1 GB to place in swap.
        assertEquals(1 * gb, ImageModelSwap.arenaBytes(workingSetBytes = 4 * gb, availableBytes = 4 * gb))
    }

    @Test
    fun pagingActiveEngagesBeforeTheDeviceIsOutOfRam() {
        // Without paging, the same request fits. With it, the arena starts at three quarters.
        assertNull(
            ImageModelSwap.arenaBytes(
                workingSetBytes = 4 * gb,
                availableBytes = 4 * gb,
                pageActive = false,
            ),
        )
        assertEquals(
            1 * gb,
            ImageModelSwap.arenaBytes(
                workingSetBytes = 5 * gb,
                availableBytes = 4 * gb,
                pageActive = false,
            ),
        )
    }

    @Test
    fun anUnreadableFreeMemoryFigureFallsBackToRam() {
        assertNull(ImageModelSwap.arenaBytes(workingSetBytes = 8 * gb, availableBytes = 0L))
    }

    @Test
    fun theArenaIsClampedToUsefulBounds() {
        assertEquals(256 * mb, ImageModelSwap.arenaBytes(workingSetBytes = 3 * gb + mb, availableBytes = 4 * gb))
        assertEquals(2_000 * mb, ImageModelSwap.arenaBytes(workingSetBytes = 100 * gb, availableBytes = 1 * gb))
    }

    @Test
    fun theTransientBudgetScalesWithTheCanvas() {
        assertEquals(1_536 * mb, ImageModelSwap.transientBytes(512, 512))
        assertEquals(6_144 * mb, ImageModelSwap.transientBytes(1024, 1024))
        assertEquals(256 * mb, ImageModelSwap.transientBytes(64, 64))
    }
}
