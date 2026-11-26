package com.prism.launcher.messaging

import com.prism.launcher.PrismSettings
import com.prism.launcher.platform.SwapRegion
import java.io.File
import java.nio.ByteBuffer

/**
 * Prism Swap: one switch, one size, shared by everything that needs memory larger than the heap.
 *
 * There are TWO mappings behind that switch. `swap.bin` is the original, carved into the slices
 * below. `video.bin` is the video-inference arena added because a single mapping cannot exceed
 * 2 GB and every slice of `swap.bin` is already assigned -- see [videoArena] and
 * [com.prism.launcher.video.VideoModelSwap]. Both use the same enabled flag and size setting, so
 * from the user's side there is still one switch and one number.
 *
 * ## What changed and why
 *
 * Sam, Nora, Aether and VideoCraft each used to own a private [SwapRegion] -- four files
 * (`sam/swap.bin`, `nora/swap.bin`, `aether/swap.bin`, `videocraft/frames.bin`), four capacities,
 * and (for Sam and VideoCraft) two different on/off switches that a user could set
 * inconsistently. The page offloader now needs swap too, and a fifth file would have made that
 * worse: five sparse files to explain, five ways for one feature to run out while another sits
 * empty.
 *
 * So there is one mapping, [SWAP_FILE], carved into named [SwapRegion.Arena] slices. Each slice
 * keeps its own bump cursor, which is the property that made separate files safe in the first
 * place: a Nora brain rebuild resets *Nora's* cursor and cannot hand Sam's mapped weights back to
 * the allocator.
 *
 * ## The shares, and the trade-off they encode
 *
 * ```
 *   sam         0.00 .. 0.80   model weights, KV cache, ggml buffers (the big one)
 *   nora        0.80 .. 0.92   brain tensors
 *   aether      0.92 .. 0.94   staging buffers
 *   videocraft  0.94 .. 0.97   frame scratch
 *   pages       0.97 .. 1.00   inactive-page offload
 * ```
 *
 * SAM TAKES FOUR FIFTHS BECAUSE IT IS THE ONLY CONSUMER THAT ASKS FOR GIGABYTES. Everything else
 * allocates tens of megabytes, and everything else has a RAM fallback it already exercised before
 * swap existed. The cost is honest: a model that would have fitted in a 2 GB single-purpose region
 * now needs 2.5 GB of configured swap to get the same 2 GB, because a quarter of the file belongs
 * to features that are not running. That is the price of one file, and it is why the default
 * capacity went up rather than the shares going down.
 *
 * Every allocation may return null (swap off, file unmappable, slice full). Callers fall back to
 * RAM; nothing about correctness depends on swap being available.
 */
object PrismSwap {

    private const val DIR = "prism"
    private const val FILE = "swap.bin"
    private const val VIDEO_FILE = "video.bin"
    private const val LOG_TAG = "Prism/swap"

    const val MIN_BYTES = SwapRegion.MIN_BYTES

    /** Named consumers of the one mapping. Fractions must not overlap or exceed 1.0. */
    enum class Slice(val start: Double, val end: Double) {
        Sam(0.00, 0.80),
        Nora(0.80, 0.92),
        Aether(0.92, 0.94),
        VideoCraft(0.94, 0.97),
        Pages(0.97, 1.00),
    }

    private val region = SwapRegion(
        subDir = DIR,
        fileName = FILE,
        logTag = LOG_TAG,
        swapEnabled = { PrismSettings.getPrismSwapEnabled() },
        swapBytes = { PrismSettings.getPrismSwapBytes() },
    )

    /**
     * Video inference's own mapping.
     *
     * Separate from [region] because its consumers need a large contiguous arena and `swap.bin`'s
     * slices are already promised to Sam, Nora, Aether, VideoCraft scratch and the page offloader.
     * Same directory, same switch, same size ceiling.
     */
    private val videoRegion = SwapRegion(
        subDir = DIR,
        fileName = VIDEO_FILE,
        logTag = "$LOG_TAG/video",
        swapEnabled = { PrismSettings.getPrismSwapEnabled() },
        swapBytes = { PrismSettings.getPrismSwapBytes() },
    )

    /**
     * The arena for [slice].
     *
     * Returns an arena even when swap is closed: the arena resolves its offsets against the
     * mapping at allocation time, so a consumer can hold one for the life of the process and
     * simply gets null back until the region is open.
     */
    fun arena(slice: Slice): SwapRegion.Arena =
        region.arena(slice.name, slice.start, slice.end)

    fun capacityBytes(): Long = region.capacityBytes()
    fun usedBytes(): Long = region.usedBytes()
    fun isOpen(): Boolean = region.isOpen()
    fun swapFile() = region.swapFile()
    fun freeStorageBytes(): Long = region.freeStorageBytes()

    /** Opens (or reopens at a new size) the swap file. */
    fun open(bytes: Long = PrismSettings.getPrismSwapBytes()): Boolean = region.open(bytes)

    /** Raw byte region for model weights, KV cache and native buffers (Sam). */
    fun allocateBytes(byteCount: Long): ByteBuffer? {
        if (!region.isOpen()) open()
        return arena(Slice.Sam).allocateBytes(byteCount)
    }

    // ── Video inference ─────────────────────────────────────────────────────

    /** Map for video inference, growing to [bytes] but never shrinking an existing mapping. */
    fun openVideo(bytes: Long): Boolean {
        if (!PrismSettings.getPrismSwapEnabled()) return false
        if (videoRegion.isOpen() && videoRegion.capacityBytes() >= bytes) return true
        return videoRegion.open(bytes)
    }

    fun videoArena(): SwapRegion.Arena = videoRegion.arena("VideoInference", 0.0, 1.0)
    fun videoCapacityBytes(): Long = videoRegion.capacityBytes()
    fun videoIsOpen(): Boolean = videoRegion.isOpen()
    fun videoFile(): File = videoRegion.swapFile()

    // ── Image inference ──────────────────────────────────────────────────────
    // ImageCraft and VideoCraft's keyframes use the same large mapping as video inference. They
    // never run at the same time as a video clip, and giving each its own 2 GB file would double
    // the disk reservation for no safety. The names below exist so the image path does not have to
    // call a method named "video" to explain itself.

    fun openInference(bytes: Long): Boolean = openVideo(bytes)
    fun inferenceArena(): SwapRegion.Arena = videoArena()
    fun inferenceCapacityBytes(): Long = videoCapacityBytes()
    fun inferenceFile(): File = videoFile()

    fun closeVideo() = videoRegion.close()

    // ── Aether's connectome ──────────────────────────────────────────────────

    /**
     * Aether's brain: its own mapping, for the same reason video inference has one. Her weights,
     * masks and plasticity traces are hundreds of megabytes at a phone geometry, and `swap.bin`'s
     * Aether slice (2% of the file) was sized for staging buffers, not a connectome. Same switch,
     * same size ceiling.
     */
    private val brainRegion = SwapRegion(
        subDir = DIR,
        fileName = "aether_brain.bin",
        logTag = "$LOG_TAG/aether",
        swapEnabled = { PrismSettings.getPrismSwapEnabled() },
        swapBytes = { PrismSettings.getPrismSwapBytes() },
    )
    private val brainArena = brainRegion.arena("AetherBrain", 0.0, 1.0)

    /** Maps the brain file at [bytes] (capped by the Prism Swap size); false when swap is off or it cannot be mapped. */
    fun openBrain(bytes: Long): Boolean {
        if (!PrismSettings.getPrismSwapEnabled()) return false
        val want = minOf(bytes, PrismSettings.getPrismSwapBytes()).coerceAtLeast(MIN_BYTES)
        if (brainRegion.isOpen() && brainRegion.capacityBytes() >= want) return true
        return brainRegion.open(want)
    }

    fun brainArena(): SwapRegion.Arena = brainArena
    fun brainIsOpen(): Boolean = brainRegion.isOpen()
    fun brainCapacityBytes(): Long = brainRegion.capacityBytes()

    fun close() {
        region.close()
        videoRegion.close()
        brainRegion.close()
    }

    fun delete() {
        region.delete()
        videoRegion.delete()
        brainRegion.delete()
    }

    /** Reopens the whole file empty. Only for a point where nothing holds an allocation. */
    fun reset() = region.reset()
}
