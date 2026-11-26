package com.prism.launcher.video

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.messaging.GgufInferenceService
import com.prism.launcher.messaging.PrismSwap
import java.io.File
import java.nio.ByteBuffer

/**
 * Prism Swap backing for a video model's inference buffers.
 *
 * ## Why video needs its own mapping
 *
 * Text inference and the video path use the same idea -- a CPU backend whose buffers live in a
 * memory-mapped file instead of anonymous RAM -- but not the same region. The main `swap.bin` is
 * carved into fixed slices (`Sam`, `Nora`, `Aether`, `VideoCraft`, `Pages`) and a single mapping
 * cannot exceed 2 GB, so lending video a slice of it would either starve Sam or cap the video
 * arena at a few tens of megabytes. `PrismSwap` therefore opens a second mapping in the same
 * directory, gated by the same on/off switch and size setting.
 *
 * ## Two independent ways a model is too big
 *
 * Available-RAM figures are optimistic -- they count reclaimable page cache and say nothing about
 * the transient attention/latent buffers `generate_video` allocates on top of the weights -- so the
 * test asks for the model's stated working set plus [HEADROOM] of slack.
 *
 *  * **The working set does not fit.** The shortfall goes into the arena and the rest stays in RAM.
 *  * **The weights alone are larger than free RAM.** No compute arena can fix that: the weights
 *    have to stay mmap'd from the checkpoint, and the transient buffers have to fit around them.
 *    Allocating a giant arena anyway was what made Android's low-memory killer thrash and kill the
 *    Wan render, so this case returns null and leaves the weights on the mmap path.
 *
 * A model that fits comfortably is left on the accelerator path; diverting a render to CPU-backed
 * memory on a machine with room would trade GPU speed for no safety.
 *
 * ## The text model is not part of the render
 *
 * On the text+video tab the LLM has already written the plan when the first clip is drawn, and on a
 * phone it holds gigabytes the render cannot use. [begin] gives that RAM back before it measures --
 * which is what stops the two models from being resident at once, the ordinary way this path was
 * killed.
 *
 * ## Stability matters more than freshness
 *
 * The native context is cached between clips, and its tensors point straight into this mapping.
 * Remapping it while that context is alive would leave sd.cpp holding dangling pointers, so the
 * size is stable per model and a genuine resize is preceded by [releaseContext] unloading the
 * context first. A same-size reallocation starts at offset zero again, so the cached context keeps
 * pointing at the region it owns.
 *
 * Returns null when swap is off, the file cannot be mapped, or the model fits; every caller then
 * uses the ordinary RAM path, exactly as the rest of Prism Swap does.
 */
object VideoModelSwap {

    private const val TAG = "Prism/video-swap"
    private const val MIN_BYTES = 512L shl 20

    /**
     * The most the arena can ever be.
     *
     * [com.prism.launcher.platform.SwapRegion] maps with ONE `MappedByteBuffer`, whose length
     * cannot exceed [Int.MAX_VALUE] -- so 2 GB is a hard ceiling for any single mapping, no matter
     * how large the swap file is. Stopping just under it leaves the alignment padding the arena
     * allocator adds and keeps a request the mapping can actually honour.
     */
    private const val MAX_BYTES = 1_900L shl 20

    private const val HEADROOM = 1_024L shl 20

    /** The buffer for [model], or null to let sd.cpp allocate from ordinary RAM. */
    fun begin(
        model: VideoModels.Model,
        workingSetBytes: Long = model.memoryBytes,
        releaseContext: () -> Unit = {},
    ): ByteBuffer? {
        if (!PrismSettings.getPrismSwapEnabled()) {
            PrismPlatform.log.info(TAG, "Prism Swap is off; ${model.name} inference uses RAM")
            return null
        }
        // GIVE BACK THE TEXT MODEL FIRST. The plan is already written by the time a clip is drawn,
        // and the LLM that wrote it is holding gigabytes this render cannot use. Releasing it before
        // measuring is what makes the measurement below describe the render rather than the pair.
        val freed = runCatching { GgufInferenceService.releaseForHeavyWork() }.getOrDefault(0L)
        if (freed > 0L) {
            PrismPlatform.log.info(
                TAG,
                "Freed ${freed / 1048576} MB of text-model RAM before drawing ${model.name}",
            )
        }

        val available = runCatching { PrismPlatform.host.availableRamBytes() }.getOrDefault(0L)
        val weights = weightsBytes(model)
        val wanted = arenaBytes(
            workingSetBytes,
            available,
            weights,
            pageActive = PrismSettings.getPrismSwapPageActiveBuffers(),
        )
        if (wanted == null) {
            PrismPlatform.log.info(
                TAG,
                "${model.name}: no swap arena is useful (${workingSetBytes / 1048576} MB working " +
                    "set, ${weights / 1048576} MB weights, ${available / 1048576} MB free); keeping " +
                    "the weights mmap-backed and the transient buffers in RAM",
            )
            return null
        }
        PrismPlatform.log.warn(
            TAG,
            "${model.name}: ${workingSetBytes / 1048576} MB working set, " +
                "${weights / 1048576} MB of weights, ${available / 1048576} MB free -- " +
                "routing inference through Prism Swap (${wanted / 1048576} MB)",
        )

        val current = PrismSwap.videoCapacityBytes()
        if (current in 1 until wanted) {
            // The cached context's tensors point into the old mapping. Drop it before remapping.
            releaseContext()
        }
        if (!PrismSwap.openVideo(wanted)) {
            PrismPlatform.log.warn(TAG, "Could not open ${PrismSwap.videoFile().name} for ${model.name}")
            return null
        }
        val arena = PrismSwap.videoArena()
        arena.reset()
        val bytes = minOf(wanted, arena.capacityBytes())
        if (bytes <= 0L) return null
        val buffer = arena.allocateBytes(bytes)
        if (buffer == null) {
            PrismPlatform.log.warn(TAG, "Video inference arena could not allocate ${bytes / 1048576} MB")
            return null
        }
        PrismPlatform.log.info(
            TAG,
            "${model.name}: ${bytes / 1048576} MB of inference buffers on Prism Swap " +
                "(${PrismSwap.videoFile().absolutePath})",
        )
        return buffer
    }

    /**
     * The working set for a request at [width]x[height] and [frames].
     *
     * [VideoModels.Model.memoryBytes] describes the model's native canvas. Only its transient part
     * scales with pixels and frames; the weights are the same files whatever the canvas. A 128x128
     * render of a model trained at 832x480 is about 4% of the pixels, so measuring it as the native
     * 6 GB is what made the arena decision reserve memory for a render that did not need it.
     */
    fun workingSetBytes(
        model: VideoModels.Model,
        width: Int,
        height: Int,
        frames: Int,
    ): Long = scaledWorkingSetBytes(
        modelMemoryBytes = model.memoryBytes,
        weightsBytes = weightsBytes(model),
        nativeWidth = model.width,
        nativeHeight = model.height,
        nativeFrames = model.frames,
        width = width,
        height = height,
        frames = frames,
    )

    /** Pure part of [workingSetBytes], visible for the unit test. */
    internal fun scaledWorkingSetBytes(
        modelMemoryBytes: Long,
        weightsBytes: Long,
        nativeWidth: Int,
        nativeHeight: Int,
        nativeFrames: Int,
        width: Int,
        height: Int,
        frames: Int,
    ): Long {
        val transient = (modelMemoryBytes - weightsBytes).coerceAtLeast(0L)
        val nativePixels = nativeWidth.toLong() * nativeHeight * nativeFrames
        val requestedPixels = width.toLong() * height * frames
        if (nativePixels <= 0L || requestedPixels <= 0L) return weightsBytes + transient
        return weightsBytes + (transient * requestedPixels / nativePixels).coerceAtLeast(0L)
    }

    /**
     * How many bytes have to live outside anonymous RAM, or null when the model fits.
     *
     * Pure and visible for the unit test: the decision is the part that was wrong, not the mapping.
     * [modelMemoryBytes] is the working set for this request, not necessarily the native canvas;
     * see [workingSetBytes]. [availableBytes] of 0 means the host could not report it, which
     * conservatively engages swap.
     */
    internal fun arenaBytes(
        modelMemoryBytes: Long,
        availableBytes: Long,
        weightsBytes: Long,
        pageActive: Boolean = true,
    ): Long? {
        // PAGE ACTIVE BUFFERS BEFORE THE DEVICE IS OUT OF RAM. Waiting until the working set is
        // larger than free memory means the low-memory killer is already choosing a victim while
        // the arena is still being filled. With paging on, the arena is engaged once the working
        // set reaches three quarters of free RAM; the buffers live in the swap mapping and are
        // pageable from the first step instead of becoming anonymous memory that cannot be evicted.
        if (availableBytes <= 0L) return null
        val reserve = if (pageActive) availableBytes * 3 / 4 else availableBytes
        // ONLY THE TRANSIENT PART CAN LIVE IN THE ARENA. The weights are file-backed mmap pages;
        // putting a shortfall measured from the whole working set into a 1.9 GB mapping asked the
        // device to hold the weights AND the entire compute arena at once. If the weights do not
        // fit in the reserve, there is no room for an arena that helps: return null, keep the
        // weights mmap-backed, and let the native allocator make the small transient buffers.
        val roomAfterWeights = reserve - weightsBytes
        if (roomAfterWeights <= 0L) return null
        val transient = (modelMemoryBytes - weightsBytes).coerceAtLeast(0L)
        val shortfall = (transient + HEADROOM - roomAfterWeights).coerceAtLeast(0L)
        if (shortfall <= 0L) return null
        return shortfall.coerceIn(MIN_BYTES, MAX_BYTES)
    }

    /**
     * Bytes of the checkpoint files the active variant will actually load.
     *
     * This used to sum the role names in the catalogue, which are the ORIGINAL download names.
     * After quantisation the loader hands sd.cpp the manifest-selected files instead, so the swap
     * decision was made against a set of weights the render was not going to open -- and called a
     * 2.6 GB model a 4.4 GB one. Parsing the same component list the loader uses keeps the
     * measurement and the load in agreement.
     */
    private fun weightsBytes(model: VideoModels.Model): Long =
        VideoModels.components(model).sumOf { spec ->
            runCatching { File(spec.substringAfter('=')).length() }.getOrDefault(0L)
        }

    /** Diagnostic line for the swap settings page. */
    fun describe(): String {
        if (!PrismSettings.getPrismSwapEnabled()) return "Prism Swap is off — video inference uses RAM"
        val capacity = PrismSwap.videoCapacityBytes()
        return if (capacity > 0) {
            "Video inference on Prism Swap: ${capacity / 1048576} MB mapped"
        } else {
            "Video inference on Prism Swap (not mapped yet)"
        }
    }
}
