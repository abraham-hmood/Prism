package com.prism.launcher.image

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.messaging.GgufInferenceService
import com.prism.launcher.messaging.PrismSwap
import java.io.File
import java.nio.ByteBuffer

/**
 * Prism Swap backing for a diffusion checkpoint's inference buffers.
 *
 * ## What is actually moved
 *
 * A checkpoint's weights are file-backed mmap pages, so the kernel can evict them without a swap
 * file. What cannot be evicted is the transient working set a render builds on top of them --
 * attention, latents, the VAE decode -- and that is the allocation that gets a phone killed while
 * it is drawing. This hands those buffers to the same CPU backend/arena [VideoModelSwap] uses, so
 * the bytes live in `prism/video.bin` and are pageable instead of anonymous RAM.
 *
 * The weights stay mmap'd deliberately. Copying a 2-3 GB checkpoint into a 1.9 GB mapping is not
 * possible, and asking the allocator to try is what turns a slow render into a dead process.
 *
 * ## When it engages
 *
 * The same rule as video: once the working set reaches three quarters of free RAM (when active
 * buffers may be paged) the shortfall goes into the arena. A model that fits comfortably stays on
 * ordinary RAM; diverting it would trade speed for memory nobody needed. [VideoModelSwap.arenaBytes]
 * is reused rather than reimplemented so the two paths cannot disagree about what "fits" means.
 *
 * Returns null when Prism Swap is off, the file cannot be mapped, the arena is not useful, or the
 * weights alone have already exhausted the reserve. Every caller then renders on ordinary RAM;
 * correctness never depends on the arena being present.
 */
object ImageModelSwap {

    private const val TAG = "Prism/image-swap"

    /** Below this the arena cannot hold a useful set of buffers. */
    private const val MIN_BYTES = 256L shl 20

    /**
     * [com.prism.launcher.platform.SwapRegion] maps one buffer, so 2 GB is a hard address cap.
     * 2,000 MiB leaves room for the mapping's alignment while staying under Int.MAX_VALUE.
     */
    private const val MAX_BYTES = 2_000L shl 20

    // The S22 HD graph requested 1768 MiB after 236 MiB of allocations.
    // Keep 16 MiB of alignment slack below the single-buffer signed Int limit.
    internal fun mappingLimit(width: Int, height: Int): Long =
        if (width == 768 && height == 1152) 2_032L shl 20 else MAX_BYTES

    /** Transient buffers for one 512x512 SD 1.5 render, measured on the reference phone. */
    private const val TRANSIENT_AT_512 = 1_536L shl 20

    /**
     * Slack over the measured transient budget for the graph's own chunky buffers.
     *
     * MEASURED on the reference phone: the graph asks for a 1,640 MB compute buffer at both 256
     * and 512. At 256, reserving the full 2 GB address cap made the process reach 2.2 GB PSS and
     * Samsung's EmergencyMode killed it while the mapping was being populated; the 1.4 GB
     * reservation from this formula completes the same render with that one buffer in RAM. At 512
     * the formula still reaches the 2 GB cap, which is where the 1,640 MB buffer fits.
     */
    private const val GRAPH_HEADROOM = 1_024L shl 20

    private const val PIXELS_AT_512 = 512L * 512L

    /** The working set a render at [width]x[height] adds on top of the checkpoint file. */
    internal fun transientBytes(width: Int, height: Int): Long {
        val pixels = width.coerceAtLeast(1).toLong() * height.coerceAtLeast(1)
        return (TRANSIENT_AT_512 * pixels / PIXELS_AT_512).coerceAtLeast(256L shl 20)
    }

    /**
     * How much of a working set has to live outside anonymous RAM, or null when it fits.
     *
     * Unlike the video decision, this does NOT give up when the weights alone are larger than the
     * reserve. Weights are file-backed mmap pages the kernel can evict; the transient buffers are
     * what cannot be evicted, and putting their shortfall in the arena is useful even when the
     * checkpoint is the larger number. Refusing in that case was why a "too big for RAM" image
     * model would never reach Prism Swap at all.
     */
    internal fun arenaBytes(
        workingSetBytes: Long,
        availableBytes: Long,
        pageActive: Boolean = true,
    ): Long? {
        if (workingSetBytes <= 0L || availableBytes <= 0L) return null
        val reserve = if (pageActive) availableBytes * 3 / 4 else availableBytes
        if (workingSetBytes <= reserve) return null
        return (workingSetBytes - reserve).coerceIn(MIN_BYTES, MAX_BYTES)
    }

    /**
     * The arena for one render, or null to let sd.cpp allocate from ordinary RAM.
     *
     * [releaseContext] is called when the mapping has to grow, because the cached native context's
     * tensors point into the old mapping. It is not called for a same-size allocation: the arena
     * resets its bump cursor to zero, so the context keeps pointing at the region it owns.
     */
    fun begin(
        modelPath: String,
        width: Int,
        height: Int,
        releaseContext: () -> Unit = {},
    ): ByteBuffer? {
        if (!PrismSettings.getPrismSwapEnabled()) {
            PrismPlatform.log.info(TAG, "Prism Swap is off; diffusion inference uses RAM")
            return null
        }
        val file = File(modelPath)
        if (!file.isFile) return null

        // Give the text model's RAM back before measuring, exactly as the video path does: the
        // prompt is already written by the time a picture is drawn, and the LLM is holding
        // gigabytes this render cannot use.
        val freed = runCatching { GgufInferenceService.releaseForHeavyWork() }.getOrDefault(0L)
        if (freed > 0L) {
            PrismPlatform.log.info(
                TAG,
                "Freed ${freed / 1048576} MB of text-model RAM before drawing ${file.name}",
            )
        }

        val weights = file.length()
        val transient = transientBytes(width, height)
        val workingSet = weights + transient
        val available = runCatching { PrismPlatform.host.availableRamBytes() }.getOrDefault(0L)
        val wanted = arenaBytes(
            workingSetBytes = workingSet,
            availableBytes = available,
            pageActive = PrismSettings.getPrismSwapPageActiveBuffers(),
        )
        if (wanted == null) {
            PrismPlatform.log.info(
                TAG,
                "${file.name}: no swap arena is useful (${workingSet / 1048576} MB working " +
                    "set, ${weights / 1048576} MB weights, ${available / 1048576} MB free); " +
                    "rendering from mmap + RAM",
            )
            return null
        }

        // Reserve the transient budget AND the graph's own chunky buffers, not just the shortfall.
        // This is deliberately NOT the full cap at every canvas: a 2 GB reservation at 256 reached
        // 2.2 GB PSS and was killed by the system's emergency manager, while 1,408 MB completed the
        // same render (with the 1,640 MB graph buffer in ordinary RAM). At 512 the formula reaches
        // the 2 GB cap, which is where that buffer fits in the mapping.
        val useful = (maxOf(wanted, transient) + GRAPH_HEADROOM).coerceAtMost(mappingLimit(width, height))
        val current = PrismSwap.inferenceCapacityBytes()
        if (current in 1 until useful) releaseContext()
        if (!PrismSwap.openInference(useful)) {
            PrismPlatform.log.warn(TAG, "Could not open ${PrismSwap.inferenceFile().name} for ${file.name}")
            return null
        }
        val arena = PrismSwap.inferenceArena()
        arena.reset()
        val bytes = minOf(useful, arena.capacityBytes())
        if (bytes < MIN_BYTES) return null
        val buffer = arena.allocateBytes(bytes)
        if (buffer == null) {
            PrismPlatform.log.warn(TAG, "Image inference arena could not allocate ${bytes / 1048576} MB")
            return null
        }
        PrismPlatform.log.warn(
            TAG,
            "${file.name}: ${workingSet / 1048576} MB working set, " +
                "${weights / 1048576} MB of weights, ${available / 1048576} MB free -- " +
                "routing diffusion inference through Prism Swap (${bytes / 1048576} MB)",
        )
        return buffer
    }

    /** Diagnostic line for the Prism Swap page. */
    fun describe(): String {
        if (!PrismSettings.getPrismSwapEnabled()) {
            return "Prism Swap is off — image inference uses RAM"
        }
        val capacity = PrismSwap.inferenceCapacityBytes()
        return if (capacity > 0) {
            "Image inference on Prism Swap: ${capacity / 1048576} MB mapped"
        } else {
            "Image inference on Prism Swap (not mapped yet)"
        }
    }
}
