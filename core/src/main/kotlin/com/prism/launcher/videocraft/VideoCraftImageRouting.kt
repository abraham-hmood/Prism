package com.prism.launcher.videocraft

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.diffusion.DiffusionVideoCraftImageModel
import com.prism.launcher.messaging.CloudAiService
import com.prism.launcher.messaging.ImageSize
import com.prism.launcher.modelcraft.ModelCraftImageGenerator
import java.io.File

/**
 * Chooses which image engine draws a VideoCraft frame: a cloud image endpoint, a local diffusion
 * checkpoint, or a ModelCraft image model.
 *
 * ## No hidden procedural renderer
 *
 * This router used to end with `VideoCraftRenderer.render(...)` whenever a selected model was
 * missing, was a folder it did not understand, or failed to answer. That turned a model selection
 * into a silent lie: the project record named the selected checkpoint while every frame was a flat
 * layered-gradient drawing. The user could not tell that no model had run.
 *
 * It now answers null when nothing can draw. The engine turns that into a specific render error, so
 * a bad selection stops the film instead of producing fake footage. There is no fallback renderer
 * left to call.
 *
 * ## Order of preference
 *
 *  1. **A cloud IMAGE profile**, when one is active and the local selection cannot draw. It is the
 *     only route that produces a photographic frame with no model on disk.
 *  2. **The active local model**: a ModelCraft image artifact, a MediaPipe bundle, or a diffusion
 *     checkpoint.
 *  3. **Nothing.** A null answer carries the reason in [label].
 */
class VideoCraftImageRouter : VideoCraftImageModel {

    private val local = DiffusionVideoCraftImageModel()

    @Volatile private var usedCloud = false
    @Volatile private var usedLocal = false
    @Volatile private var usedModelCraft = false
    @Volatile private var lastReason: String? = null

    /**
     * Set when the cloud endpoint DEFINITIVELY refuses to draw -- a 404 for a model it does not
     * serve, a rejected key, a malformed answer.
     *
     * A slow endpoint is not a refusal. The first version treated any missing frame as \"this
     * endpoint will never answer\", so one cold start sent the entire rest of the film to the
     * procedural renderer. Now a transient failure costs that frame and the next keyframe asks
     * again; only a refusal that cannot change stops the route.
     */
    @Volatile private var cloudRefused = false

    /**
     * Set by [cancel], read by a cloud request between its attempts.
     *
     * A blocking HTTP read cannot be interrupted from here, so a cloud keyframe finishes its own
     * request. What this prevents is the next one.
     */
    @Volatile private var cancelRequested = false

    override fun generate(request: VideoCraftImageRequest): PrismImage? {
        cancelRequested = false
        val path = PrismSettings.getLocalImageModelPath()
        val cloudImage = PrismSettings.getActiveCloudModel(PrismSettings.KIND_IMAGE)
        val cloudSelected = path == PrismSettings.CLOUD_MODEL_SENTINEL || path.startsWith("cloud:")
        val localRunnable = path.isNotEmpty() && !cloudSelected && localCanDraw(path)

        // A cloud profile is used when it is explicitly selected, or when the local selection is
        // empty or unrunnable. An unusable local path must not suppress the endpoint the user
        // configured -- that was how a folder called \"dataset\" made Gemini look like the source
        // while the procedural renderer drew every frame.
        val wantsCloud = cloudSelected || (cloudImage != null && (path.isEmpty() || !localRunnable))

        if (wantsCloud && cloudImage != null && !cloudRefused) {
            // WAIT FOR THE FRAME UNTIL DIFFUSION FINISHES. A keyframe is the one image in this app
            // where arriving late is strictly better than arriving wrong.
            val result = CloudAiService.fetchImageResult(
                cloudImage.baseUrl,
                cloudImage.apiKey,
                request.prompt,
                modelId = cloudImage.modelId,
                timeoutMs = 600_000,
                attempts = 2,
                cancel = { cancelRequested },
            )
            val generated = result.image
            if (generated != null) {
                usedCloud = true
                lastReason = null
                // The endpoint picks its own size (usually 1024x1024 or 512x512), and the video is
                // the project's size, so the frame is fitted rather than merely returned.
                val fitted = VideoCraftImageOps.fit(generated, request.width, request.height)
                return VideoCraftImageOps.img2img(fitted, request.init, request.denoise, request.seed)
            }
            if (result.detail == "cancelled") {
                lastReason = "the cloud image request was cancelled"
            } else if (!result.retryable) {
                cloudRefused = true
                lastReason = "the cloud endpoint refused an image (${result.detail})"
                PrismPlatform.log.warn(
                    "VideoCraft",
                    "Cloud image endpoint '${cloudImage.modelId}' refused (${result.detail})",
                )
            } else {
                lastReason = "the cloud endpoint was still diffusing this keyframe (${result.detail})"
                PrismPlatform.log.warn(
                    "VideoCraft",
                    "Cloud image endpoint '${cloudImage.modelId}' did not finish this keyframe " +
                        "(${result.detail}); it will be asked again",
                )
            }
        } else if (wantsCloud) {
            lastReason = "the cloud endpoint had already refused an image"
        }

        if (path.isNotEmpty() && !cloudSelected) {
            // A ModelCraft image artifact is a folder with image_model.json and
            // image_model.weights. It is a real on-device generator; this router used to check
            // only File.isFile and therefore called a valid model "not on disk".
            if (ModelCraftImageGenerator.directoryOf(path) != null) {
                val image = ModelCraftImageGenerator().generate(
                    request.prompt,
                    null,
                    request.onProgress,
                    ImageSize(request.width, request.height),
                )
                if (image != null) {
                    usedModelCraft = true
                    lastReason = null
                    return image
                }
                lastReason = "the ModelCraft image model produced no frame"
            } else if (VideoCraftLocalImages.isMediaPipeBundle(path) && File(path).isFile) {
                // A MediaPipe `.task` bundle is not a checkpoint stable-diffusion.cpp can open, so
                // it goes to the platform handler Android installs.
                val handler = VideoCraftLocalImages.mediaPipe
                if (handler != null) {
                    val image = handler(request)
                    if (image != null) {
                        usedLocal = true
                        lastReason = null
                        return image
                    }
                    lastReason = "${File(path).name} produced no frame"
                } else {
                    lastReason = "${File(path).name} needs MediaPipe, which this build does not have"
                }
            } else if (File(path).isFile) {
                val image = local.generate(request)
                if (image != null) {
                    usedLocal = true
                    lastReason = null
                    return image
                }
                lastReason = "the local checkpoint produced no frame"
            } else {
                lastReason = "${File(path).name} is not a runnable image model"
            }
        } else if (path.isEmpty() && cloudImage == null) {
            lastReason = "no image model is active"
        } else if (cloudSelected && cloudImage == null) {
            lastReason = "no cloud image endpoint is active"
        }

        // THE FILM STOPS HERE. Returning the procedural renderer instead was the defect: it let a
        // render finish with flat drawings while the page and project record named a model.
        PrismPlatform.log.warn(
            "VideoCraft",
            "No frame was drawn: ${lastReason ?: "no image model is active"}. " +
                "The engine will stop and report this instead of substituting a procedural image.",
        )
        return null
    }

    /** True when [path] names a local image model this router can actually open. */
    private fun localCanDraw(path: String): Boolean =
        File(path).isFile || ModelCraftImageGenerator.directoryOf(path) != null

    /**
     * Stops the frame in flight.
     *
     * The local route goes all the way into the sampler. The cloud route cannot be interrupted
     * inside a blocking HTTP read, so a cancel during a cloud keyframe takes effect when that
     * request returns -- bounded by its own timeout.
     */
    override fun cancel() {
        cancelRequested = true
        local.cancel()
    }

    /** One line naming what actually drew the frames, or why none was drawn. */
    override fun label(): String = when {
        lastReason != null -> "image model unavailable ($lastReason)"
        usedCloud -> "cloud image endpoint"
        usedModelCraft -> "ModelCraft (on-device)"
        usedLocal -> local.label()
        else -> "no image model"
    }
}
