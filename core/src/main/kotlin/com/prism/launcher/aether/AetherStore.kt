package com.prism.launcher.aether

import com.prism.core.PrismPlatform
import com.prism.launcher.messaging.PrismSwap
import com.prism.launcher.platform.FloatStore
import java.util.concurrent.atomic.AtomicLong

/**
 * Where a brain's large float structures live: its weight matrices, masks and plasticity traces.
 *
 * WHY THIS EXISTS. A phone caps an app's managed heap at a few hundred megabytes (512 MB with
 * `largeHeap` on a Galaxy S22), whatever its RAM. A default-geometry Aether with Phases 3-9 holds
 * far more than that once its microcircuits are wired and it is learning, so training died with an
 * OutOfMemoryError even with Prism Swap switched on -- nothing in the brain ever asked Prism Swap
 * for memory. Everything big now allocates through [floats], which puts it where [placement] says:
 *
 *   HEAP      a plain FloatArray (fastest; the default, and what tests and parity runs use)
 *   OFF_HEAP  a direct buffer: RAM, but outside the heap cap and invisible to the collector
 *   SWAP      Prism Swap's brain mapping ([PrismSwap.openBrain]): pages the kernel can write out
 *
 * Each falls back to the next one down when it cannot allocate, so placement never changes whether
 * a brain can be built, only where it lands. Nothing here changes a single value computed.
 *
 * SET BY THE HOST, NEVER IMPLICITLY. The app sets [placement] before building its one resident
 * brain; nothing else does. That keeps test brains (which run against the desktop's real data
 * directory) from ever mapping a swap file there.
 */
object AetherStore {

    enum class Placement { HEAP, OFF_HEAP, SWAP }

    @Volatile var placement: Placement = Placement.HEAP

    /** Below this many floats an array stays on the heap: small, hot, and not worth a buffer. */
    const val MIN_ELEMENTS = 16 * 1024

    private val heapBytes = AtomicLong()
    private val offHeapBytes = AtomicLong()
    private val swapBytes = AtomicLong()

    /** Smallest block worth placing when a structure is many small blocks (a microcircuit's columns). */
    const val BLOCK_ELEMENTS = 1024

    /** [n] zeroed floats, placed per [placement] when at least [minElements] long. */
    fun floats(n: Int, minElements: Int = MIN_ELEMENTS): FloatStore {
        if (n >= minElements) {
            if (placement == Placement.SWAP && PrismSwap.brainIsOpen()) {
                val s = PrismSwap.brainArena().allocate(n)
                if (s != null) {
                    s.fill(0f)                       // a reused file holds the last brain's values
                    swapBytes.addAndGet(4L * n)
                    return s
                }
            }
            if (placement != Placement.HEAP) {
                val d = FloatStore.direct(n)
                if (d != null) { offHeapBytes.addAndGet(4L * n); return d }
            }
        }
        heapBytes.addAndGet(4L * n)
        return FloatStore.heap(n)
    }

    /**
     * Before a new brain is built: opens the brain mapping at [swapBytesWanted] when [placement] is
     * SWAP and, when [reuse], forgets the last brain's swap allocations so its pages are used again.
     * Pass reuse = false while anything might still hold the old brain (a running job): the new one
     * then allocates past it, and a full mapping simply falls back to off-heap RAM.
     */
    fun beginBrain(swapBytesWanted: Long, reuse: Boolean) {
        heapBytes.set(0); offHeapBytes.set(0); swapBytes.set(0)
        if (reuse) PrismSwap.brainArena().reset()
        if (placement == Placement.SWAP && !PrismSwap.openBrain(swapBytesWanted)) {
            PrismPlatform.log.warn("Aether/memory", "Prism Swap could not map the brain file; using off-heap RAM instead")
        }
    }

    /**
     * The host's placement policy, run just before it builds its one resident brain: Prism Swap when
     * that is on; off-heap RAM when that switch is on -- or, with neither, whenever the heap cap is a
     * phone's, since a default Aether with all her systems needs more than a phone lets one app's
     * heap hold and leaving her there only guarantees an OutOfMemoryError. [busy]: a job may still
     * hold the previous brain (see [beginBrain]).
     */
    fun prepareForNewBrain(busy: Boolean) {
        val heapCap = Runtime.getRuntime().maxMemory()
        placement = when {
            AetherPerformance.swapEnabled -> Placement.SWAP
            AetherPerformance.offHeapEnabled -> Placement.OFF_HEAP
            heapCap < SMALL_HEAP_BYTES -> Placement.OFF_HEAP
            else -> Placement.HEAP
        }
        beginBrain(AetherPerformance.swapBytes, reuse = !busy)
        AetherLog.info(AetherLog.Area.BRAIN, "Large structures go to ${placement.name.lowercase().replace('_', '-')} " +
            "(heap cap ${AetherGeometry.formatBytes(heapCap)})")
    }

    /** Below this heap cap the brain is placed off the heap even with both switches off. */
    private const val SMALL_HEAP_BYTES = 2L shl 30

    /** Where the last brain's large structures went, for the log. */
    fun describe(): String =
        "heap ${AetherGeometry.formatBytes(heapBytes.get())}, off-heap RAM ${AetherGeometry.formatBytes(offHeapBytes.get())}, " +
            "Prism Swap ${AetherGeometry.formatBytes(swapBytes.get())}"
}
