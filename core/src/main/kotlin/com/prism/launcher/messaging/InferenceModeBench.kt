package com.prism.launcher.messaging

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings

/**
 * Picks an inference mode by measuring the work each one does.
 *
 * "FASTEST" IS NOT A PROPERTY THAT CAN BE READ OFF THE MODE. The same block-refinement driver is
 * a large win on a model that repeats itself and a loss on one that does not; a phone with an
 * accelerator and one without disagree about heterogeneous execution. So the honest selector is a
 * smoke test on the model the user has selected: the same short prompt through every mode, with
 * the measured rate coming from the engine's own token callback. Images get the same treatment
 * with a tiny render whose step count comes from the mode's plan.
 *
 * Video gets a rendered clip, not a projected step count: one warmup take to load the model, then
 * the same five-frame 64px take through every mode. The image and text contexts are released first,
 * because a phone cannot hold a diffusion checkpoint and a multi-gigabyte clip model at once. A
 * mode that returns no frames is ranked last rather than being given a made-up time.
 *
 * The text test is deliberately small -- [TOKENS] tokens per mode -- because its job is to rank
 * modes, not to produce a benchmark paper. A run that returns an error or no tokens is ranked last
 * rather than crashing the selector.
 */
object InferenceModeBench {

    /** Enough for a rate to settle, short enough that eight modes finish in well under a minute. */
    private const val TOKENS = 12

    private const val PROMPT =
        "Reply with one short sentence about the sea. Do not explain."

    data class Result(
        val mode: InferenceMode,
        val tokensPerSecond: Double,
        /** Why this mode was skipped or ranked where it was, for the result dialog. */
        val note: String = "",
    )

    /**
     * Runs the smoke test and returns every mode that produced tokens, fastest first.
     *
     * [onProgress] is called before each mode, so a caller can show which one is running. HETERO
     * is tested last: it changes the device layout at load time, and running it early would make
     * every later mode pay for a second model load.
     */
    fun run(onProgress: (index: Int, total: Int, mode: InferenceMode) -> Unit = { _, _, _ -> }): List<Result> {
        val modelPath = PrismSettings.getLocalAiModelPath()
        if (modelPath.isBlank() || !GgufInferenceService.isAvailable()) return emptyList()

        val modes = InferenceMode.selectable.sortedBy { it == InferenceMode.HETERO }
        val results = mutableListOf<Result>()

        // Warm the model before timing anything. The first call in a process includes the load,
        // and charging that to whichever mode happened to be first would rank that mode last for
        // a reason that has nothing to do with decoding.
        runCatching {
            GgufInferenceService.generateResponseStreaming(
                modelPath, "Hello.", 2, onToken = {}, modeOverride = InferenceMode.STANDARD,
            )
        }
        GgufInferenceService.resetConversation()

        modes.forEachIndexed { index, mode ->
            onProgress(index, modes.size, mode)
            GgufInferenceService.resetConversation()
            val started = System.currentTimeMillis()
            val answer = runCatching {
                GgufInferenceService.generateResponseStreaming(
                    modelPath, PROMPT, TOKENS, onToken = {}, modeOverride = mode,
                )
            }.getOrElse { error ->
                PrismPlatform.log.warn(
                    "InferenceModeBench",
                    "Mode ${mode.id} failed: ${error.message ?: error::class.java.simpleName}",
                )
                return@forEachIndexed
            }
            val elapsed = System.currentTimeMillis() - started

            val failed = answer.startsWith("Error:") || answer.startsWith("Local AI Error:")
            val generated = GgufInferenceService.liveStats.generated
            if (failed || generated <= 0 || elapsed <= 0) {
                results += Result(mode, 0.0, if (failed) answer.take(120) else "no tokens")
                return@forEachIndexed
            }

            // The engine's final rate, not elapsed wall time around the call: a mode that emits a
            // block at once would otherwise look slower than it is because the prompt is included.
            val rate = GgufInferenceService.lastTokensPerSecond
                .takeIf { it > 0.0 }
                ?: (generated * 1000.0 / elapsed)
            results += Result(mode, rate, "$generated tokens")
        }

        GgufInferenceService.resetConversation()
        return results.sortedByDescending { it.tokensPerSecond }
    }

    /** The fastest mode that actually produced output, or null when nothing could run. */
    fun best(results: List<Result>): InferenceMode? =
        results.firstOrNull { it.tokensPerSecond > 0.0 }?.mode

    /** One image mode's measured render time. */
    data class ImageResult(
        val mode: InferenceMode,
        val millis: Long,
        val steps: Int,
        /** Why this mode was skipped or ranked where it was, for the result dialog. */
        val note: String = "",
    )

    /**
     * The image half of the selector, measured on the active diffusion checkpoint.
     *
     * A diffusion plan has no tokens per second, so the comparable number is wall time for the
     * same prompt and canvas. Each mode gets its OWN step count from [InferencePlan.stepsFor],
     * which is the actual effect the mode has on an image render: charging every mode the same
     * number of steps and then calling the result "fastest" would rank a setting that does not
     * change the work at all.
     *
     * The canvas is deliberately tiny (128 square). A phone step at 512 is around half a minute, so
     * a seven-mode test at the real size would be a coffee break rather than a smoke test. 128 is
     * still a legal UNet size and exercises the same sampler, backend and memory path.
     */
    fun runImages(
        onProgress: (index: Int, total: Int, mode: InferenceMode) -> Unit = { _, _, _ -> },
    ): List<ImageResult> {
        val modelPath = PrismSettings.getLocalImageModelPath()
        if (modelPath.isBlank() || !java.io.File(modelPath).isFile ||
            !com.prism.launcher.diffusion.StableDiffusion.isAvailable()
        ) {
            return emptyList()
        }

        val sampling = com.prism.launcher.diffusion.StableDiffusion.plan(modelPath, 8, 7f)
        val modes = InferenceMode.selectable.sortedBy { it == InferenceMode.HETERO }
        val results = mutableListOf<ImageResult>()

        // Warm the checkpoint before timing anything, for the same reason the text test does: the
        // first call includes the multi-gigabyte load and would rank whichever mode happened to be
        // first last for a reason that has nothing to do with sampling.
        val swap = com.prism.launcher.image.ImageModelSwap.begin(modelPath, 128, 128) {
            com.prism.launcher.diffusion.StableDiffusion.unload()
        }
        runCatching {
            com.prism.launcher.diffusion.StableDiffusion.render(
                modelPath = modelPath,
                prompt = IMAGE_PROMPT,
                width = 128,
                height = 128,
                steps = 1,
                guidance = sampling.guidance,
                seed = IMAGE_SEED,
                strength = 1f,
                init = null,
                swapBuffer = swap,
            )
        }

        modes.forEachIndexed { index, mode ->
            onProgress(index, modes.size, mode)
            val steps = InferencePlan.of(mode).stepsFor(sampling.steps).coerceIn(1, 20)
            val started = System.currentTimeMillis()
            val image = runCatching {
                com.prism.launcher.diffusion.StableDiffusion.render(
                    modelPath = modelPath,
                    prompt = IMAGE_PROMPT,
                    width = 128,
                    height = 128,
                    steps = steps,
                    guidance = sampling.guidance,
                    seed = IMAGE_SEED,
                    strength = 1f,
                    init = null,
                    swapBuffer = swap,
                )
            }.getOrElse { error ->
                PrismPlatform.log.warn(
                    "InferenceModeBench",
                    "Image mode ${mode.id} failed: ${error.message ?: error::class.java.simpleName}",
                )
                null
            }
            val elapsed = System.currentTimeMillis() - started
            if (image == null || elapsed <= 0) {
                results += ImageResult(mode, 0L, steps, "no image")
                return@forEachIndexed
            }
            results += ImageResult(mode, elapsed, steps, "$steps steps")
        }
        return results.sortedBy { if (it.millis > 0L) it.millis else Long.MAX_VALUE }
    }

    /** The fastest image mode that actually rendered, or null when nothing could run. */
    fun bestImage(results: List<ImageResult>): InferenceMode? =
        results.firstOrNull { it.millis > 0L }?.mode

    /** One video mode's measured clip time. */
    data class VideoResult(
        val mode: InferenceMode,
        val millis: Long,
        val frames: Int,
        val steps: Int,
        /** Why this mode was skipped or ranked where it was, for the result dialog. */
        val note: String = "",
    )

    /**
     * The video half of the selector, measured on the active clip model.
     *
     * A clip model's comparable number is the wall time of one short take, not a token rate. The
     * benchmark loads the model once, warms it with a single frame, then asks every mode for the
     * same five-frame 64px take with that mode's own step budget. Five frames is Wan's 4k+1 minimum
     * above one and keeps the working set small; 64px is a legal canvas for every family and makes
     * the comparison about the mode rather than about the model's native 832x480 attention.
     *
     * THE MODEL IS THE REASON THIS NEEDS CARE. Wan 2.1 1.3B is about 5 GB of weights and roughly
     * 6 GB while drawing. That is bigger than the free RAM on an 8 GB phone once the launcher, the
     * image engine and the text engine are resident. This method therefore releases the image
     * checkpoint and the text model before opening the clip model; the video model's own
     * [com.prism.launcher.video.VideoModelSwap] does the same for the text model again. It does not
     * retain the emitted frames, and it unloads the clip context in [finally] so Settings does not
     * keep gigabytes alive after the result.
     *
     * Returns an empty list when the active source has no per-mode step budget (a ModelCraft
     * next-frame predictor or a cloud endpoint): those modes do not change the work, so there is no
     * honest winner to measure.
     */
    fun runVideos(
        onProgress: (index: Int, total: Int, mode: InferenceMode) -> Unit = { _, _, _ -> },
        onStatus: (String) -> Unit = {},
    ): List<VideoResult> {
        val path = PrismSettings.getLocalVideoModelPath()
        if (path.isBlank() || path == PrismSettings.CLOUD_MODEL_SENTINEL ||
            path.startsWith("cloud:") || !PrismSettings.hasActiveLocalVideoModel()
        ) {
            return emptyList()
        }
        val model = com.prism.launcher.videocraft.VideoCraftVideoRouter.create()
            ?: return emptyList()
        if (!model.available()) return emptyList()
        val baseSteps = model.stepBudget() ?: return emptyList()

        // A VIDEO MODEL AND AN IMAGE MODEL DO NOT BOTH FIT. The image checkpoint is loaded lazily
        // and stays cached between renders, so a session that drew a picture before pressing this
        // row could otherwise make the clip model start on top of it. The text engine is released
        // for the same reason; VideoModelSwap repeats this immediately before the native load.
        onStatus("Releasing the image and text engines…")
        runCatching { com.prism.launcher.diffusion.StableDiffusion.unload() }
        runCatching { GgufInferenceService.releaseForHeavyWork() }

        val modes = InferenceMode.selectable.sortedBy { it == InferenceMode.HETERO }
        val results = mutableListOf<VideoResult>()
        val previousMode = PrismSettings.getInferenceMode()
        val previous = com.prism.core.PrismImage.blank(VIDEO_SIDE, VIDEO_SIDE)

        fun request(steps: Int, frames: Int) = com.prism.launcher.videocraft.VideoCraftVideoRequest(
            prompt = VIDEO_PROMPT,
            width = VIDEO_SIDE,
            height = VIDEO_SIDE,
            frameCount = frames,
            fps = VIDEO_FPS,
            seed = VIDEO_SEED,
            guidance = VIDEO_GUIDANCE,
            steps = steps,
            previous = previous,
        )

        try {
            // THE FIRST TAKE IS THE LOAD. Timing it would rank whichever mode ran first last for a
            // reason unrelated to its work, exactly as the text and image tests avoid doing.
            onStatus("Loading ${model.label()}…")
            val warm = runCatching {
                PrismSettings.setInferenceMode(InferenceMode.STANDARD.id)
                model.clip(request(1, 1)) {}
            }.getOrDefault(0)
            if (warm <= 0) {
                PrismPlatform.log.warn(
                    "InferenceModeBench",
                    "Video model ${model.label()} did not produce a warmup frame",
                )
                return emptyList()
            }

            modes.forEachIndexed { index, mode ->
                onProgress(index, modes.size, mode)
                onStatus("Rendering ${mode.label}… (${index + 1}/${modes.size})")
                PrismSettings.setInferenceMode(mode.id)
                val steps = InferencePlan.of(mode).stepsFor(baseSteps).coerceIn(1, 100)
                val started = System.currentTimeMillis()
                val frames = runCatching {
                    model.clip(request(steps, VIDEO_FRAMES)) {}
                }.getOrElse { error ->
                    PrismPlatform.log.warn(
                        "InferenceModeBench",
                        "Video mode ${mode.id} failed: ${error.message ?: error::class.java.simpleName}",
                    )
                    0
                }
                val elapsed = System.currentTimeMillis() - started
                if (frames <= 0 || elapsed <= 0L) {
                    results += VideoResult(mode, 0L, frames, steps, "no frames")
                } else {
                    results += VideoResult(mode, elapsed, frames, steps, "$frames frames")
                }
            }
        } finally {
            // THE WINNER IS APPLIED BY THE CALLER. Restoring the previous mode first means a
            // failed benchmark does not leave HETERO (or whichever mode ran last) selected, and
            // unloading the context means Settings does not keep the clip model resident.
            PrismSettings.setInferenceMode(previousMode)
            runCatching { com.prism.launcher.diffusion.StableDiffusion.unload() }
        }

        return results.sortedBy { if (it.millis > 0L) it.millis else Long.MAX_VALUE }
    }

    /** The fastest video mode that actually emitted a frame, or null when nothing could run. */
    fun bestVideo(results: List<VideoResult>): InferenceMode? =
        results.firstOrNull { it.millis > 0L && it.frames > 0 }?.mode

    private const val IMAGE_PROMPT = "a red apple on a wooden table"
    private const val IMAGE_SEED = 20241110L

    private const val VIDEO_PROMPT = "a red ball rolling across a wooden table"
    private const val VIDEO_SEED = 20241110L
    private const val VIDEO_SIDE = 64

    /** Wan rounds a take to 4k+1; five is the smallest take that is still a clip. */
    private const val VIDEO_FRAMES = 5
    private const val VIDEO_FPS = 8

    /** The standard step count the mode's multiplier is applied to. */
    private const val VIDEO_BASE_STEPS = 4
    private const val VIDEO_GUIDANCE = 2.0
}
