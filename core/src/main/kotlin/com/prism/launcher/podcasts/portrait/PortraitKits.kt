package com.prism.launcher.podcasts.portrait

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.messaging.ImageGeneration
import com.prism.launcher.podcasts.CastMember
import com.prism.launcher.podcasts.PodcastPortraits
import com.prism.launcher.podcasts.PodcastStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/** Everything one host's talking portrait needs: the picture, its rig, and its feature sheet. */
class PortraitKit(val image: PrismImage, val rig: PortraitRig, val sheet: FeatureSheet)

/**
 * Builds, saves and caches [PortraitKit]s, and each episode's lip track.
 *
 * A host's landmarks are found once and kept beside their portrait (`<name>.mesh`), as is the feature
 * sheet (`<name>.features.png`). When an image model is active (a diffusion checkpoint), the inside of
 * the mouth is redrawn by it once -- the painted interior as its starting image, so the teeth stay at
 * the top and the tongue at the bottom while the model makes it look like this person's own mouth --
 * and kept as `<name>.mouth.png`.
 */
object PortraitKits {

    private const val TAG = "Portraits"
    private val kits = ConcurrentHashMap<String, Result<PortraitKit?>>()
    private val tracks = ConcurrentHashMap<String, LipSync.Track>()

    private fun base(podcastId: String, member: CastMember): File =
        PodcastPortraits.castImage(podcastId, member).let { File(it.parentFile, it.nameWithoutExtension) }

    /** The kit, or null when the portrait has no face the model can find (the simple warp is used then). Blocking. */
    fun get(podcastId: String, member: CastMember): PortraitKit? {
        val key = "$podcastId/${member.name}"
        kits[key]?.let { return it.getOrNull() }
        val result = runCatching { build(podcastId, member) }
            .onFailure { PrismPlatform.log.error(TAG, "Could not build ${member.name}'s portrait", it) }
        // Remembered only once the landmark model is on disk: a download that failed (offline) is
        // tried again next time, rather than leaving the face on the simple warp until Prism restarts.
        if (FaceMesh.modelFile().isFile) kits[key] = result
        return result.getOrNull()
    }

    fun forget(podcastId: String, name: String) {
        kits.remove("$podcastId/$name")
    }

    /** Every built kit, after the active face model changes. */
    fun forgetAll() = kits.clear()

    private fun build(podcastId: String, member: CastMember): PortraitKit? {
        val file = PodcastPortraits.portrait(podcastId, member) ?: return null
        val image = PrismPlatform.images.decode(file, 768) ?: return null
        val b = base(podcastId, member)
        // THE ACTIVE FACE MODEL (Settings › Intelligence & Messaging): its landmarks are kept under its
        // own name, so changing models never reuses another's.
        val model = FaceModels.active()
        val suffix = if (model == FaceModels.MEDIAPIPE) "" else "." + model.id
        val meshFile = File(b.path + suffix + ".mesh")
        val lm = readMesh(meshFile, image) ?: run {
            val rig = PodcastPortraits.rig(podcastId, member)
            val hint = rig?.let { Triple((it.leftEyeX + it.rightEyeX) / 2 * image.width, (it.leftEyeY + it.rightEyeY) / 2 * image.height, it.eyeDistance * image.width) }
            FaceModels.detect(image, hint, model)?.also { writeMesh(meshFile, image, it) }
        } ?: return null
        val real = PortraitRig.mouthOpenAtRest(lm)
        val rig = PortraitRig(image.width, image.height, lm, real)
        var look = FeatureSheet.measure(image, lm, real)
        // LivePortrait: the person's own open mouth and closed eyes, rendered once and kept.
        var closedEyes: PrismImage? = null
        if (model == FaceModels.LIVEPORTRAIT) {
            val mouthFile = File(b.path + ".lp-mouth.png"); val eyesFile = File(b.path + ".lp-eyes.png")
            var open = mouthFile.takeIf { it.isFile }?.let { PrismPlatform.images.decode(it, 4096) }
            closedEyes = eyesFile.takeIf { it.isFile }?.let { PrismPlatform.images.decode(it, 4096) }
            if (open == null || closedEyes == null) {
                LivePortrait.render(image, lm, FaceModels.dir(model))?.let { r ->
                    open = r.openMouth; closedEyes = r.closedEyes
                    runCatching { PrismPlatform.images.encodePng(r.openMouth, mouthFile); PrismPlatform.images.encodePng(r.closedEyes, eyesFile) }
                }
            }
            // The person's own teeth and tongue colours, for the painted mouth (whose shapes the rig is built around).
            open?.let { LivePortrait.colours(it) }?.let { (teeth, tongue) -> look = look.copy(teeth = teeth, tongue = tongue) }
            if (closedEyes?.width != image.width || closedEyes?.height != image.height) closedEyes = null
        }
        val generated = File(b.path + ".mouth.png").takeIf { it.isFile }?.let { PrismPlatform.images.decode(it, 1024) }
            ?: generateInterior(look, File(b.path + ".mouth.png"))
        val sheet = FeatureSheet.build(look, image, lm, generated, closedEyes = closedEyes)
        return PortraitKit(image, rig, sheet)
    }

    /**
     * The mouth's inside redrawn by the active image model, starting from the painted one (so the
     * layout survives) at a moderate strength. Null without a diffusion checkpoint, or on failure.
     */
    private fun generateInterior(look: FeatureSheet.Look, out: File): PrismImage? {
        if (ImageGeneration.engineIdForActiveModel() != "sdcpp") return null
        val model = PrismSettings.getLocalImageModelPath().takeIf { File(it).isFile } ?: return null
        val painted = FeatureSheet.build(look).image
        val init = PrismImage(512, 384, IntArray(512 * 384) { i -> val y = i / 512; val x = i % 512
            if (y < 320) painted.pixels[y * 512 + x] or (0xFF shl 24) else painted.pixels[319 * 512 + x] or (0xFF shl 24) })
        val image = runCatching {
            com.prism.launcher.diffusion.StableDiffusion.render(
                modelPath = model,
                prompt = "macro photograph inside an open human mouth seen from the front, natural upper front teeth along the top, " +
                    "pink tongue resting at the bottom behind the lower teeth, dark throat, soft natural light, realistic skin texture",
                negativePrompt = "cartoon, drawing, blood, braces, deformed teeth, text",
                width = 512, height = 384, steps = 14, guidance = 6f, seed = 1234L, strength = 0.5f, init = init,
            )
        }.getOrNull() ?: return null
        // The model draws the whole rectangle; only its first 320 rows are the interior.
        val cropped = PrismImage(512, 320, IntArray(512 * 320) { i -> image.sample((i % 512) * image.width / 512f, (i / 512) * image.height / 384f) })
        runCatching { PrismPlatform.images.encodePng(cropped, out) }
        PrismPlatform.log.info(TAG, "Drew the mouth's interior with the active image model")
        return cropped
    }

    private fun readMesh(file: File, image: PrismImage): FaceMesh.Landmarks? = runCatching {
        if (!file.isFile) return null
        val buffer = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != image.width || buffer.int != image.height) return null
        FaceMesh.Landmarks(FloatArray(buffer.remaining() / 4) { buffer.float })
    }.getOrNull()

    private fun writeMesh(file: File, image: PrismImage, lm: FaceMesh.Landmarks) = runCatching {
        val buffer = ByteBuffer.allocate(8 + lm.points.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(image.width).putInt(image.height)
        lm.points.forEach { buffer.putFloat(it) }
        file.parentFile?.mkdirs(); file.writeBytes(buffer.array())
    }

    /** The episode's lip track: read, or built once from its audio and transcript and saved. Blocking. */
    fun lipTrack(podcastId: String, episodeId: String): LipSync.Track? {
        val key = "$podcastId/$episodeId"
        tracks[key]?.let { return it }
        val file = File(File(PodcastStore.dirOf(podcastId), "episodes"), episodeId.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".lip2")
        LipSync.load(file)?.let { tracks[key] = it; return it }
        val audio = PodcastStore.audioOf(podcastId, episodeId).takeIf { it.isFile } ?: return null
        val lines = PodcastStore.transcript(podcastId, episodeId).first
        val track = runCatching { LipSync.build(audio, lines) }.onFailure { PrismPlatform.log.error(TAG, "Could not build the lip track", it) }.getOrNull() ?: return null
        runCatching { LipSync.save(track, file) }
        tracks[key] = track
        return track
    }
}
