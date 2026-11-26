package com.prism.launcher.podcasts.portrait

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.models.DownloadVariants
import com.prism.launcher.models.ModelDownloads
import com.prism.launcher.models.ModelDownloads.hf
import com.prism.launcher.speech.engines.OrtKit
import com.prism.launcher.podcasts.portrait.FaceMesh as M
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The face models a talking portrait can be built with, and which one Podcasts uses.
 *
 * Every portrait starts from MediaPipe's Face Mesh V2 -- the 478-point topology the rig is built on.
 * The other models add to it:
 *  - **InsightFace 2D-106**, **InsightFace 3D-68** and **LivePortrait's 203-point landmarker** each
 *    find the face again with their own network, and the mesh is moved halfway toward them wherever
 *    they disagree with MediaPipe by more than the two conventions usually differ (an ensemble: two
 *    independent detectors averaged are steadier than either), spread smoothly to the points around.
 *  - **LivePortrait** (implicit-keypoint face reenactment) re-renders the portrait itself with the
 *    mouth wide open and with the eyes closed, once; the rig then draws the person's own teeth, tongue
 *    and closed eyelids from those renders instead of painted approximations.
 */
object FaceModels {

    private const val TAG = "Portraits"
    private const val PREF = "portrait_face_model"
    private const val MB = 1_048_576L

    data class Model(
        val id: String,
        val name: String,
        val tagline: String,
        val about: String,
        val approxBytes: Long,
        val sources: List<ModelDownloads.Source>,
        val license: String,
        val home: String,
    ) {
        val key: String get() = "face:$id"
    }

    val MEDIAPIPE = Model("mediapipe-v2", "MediaPipe Face Mesh V2", "478 points with irises · 5 MB · the default",
        "Google's attention mesh: the face's surface, lips inside and out, eyelids, brows, jaw and both irises, each with " +
            "its depth. Every talking portrait is built on this topology; the rig's mouth, teeth, tongue and eyelids are painted " +
            "from the portrait's own colours.",
        5 * MB, listOf(hf("naklitechie/face-landmarks-onnx", "face_landmarks.onnx")), "Apache 2.0", "https://ai.google.dev/edge/mediapipe/solutions/vision/face_landmarker")
    val INSIGHT_106 = Model("insightface-106", "InsightFace 2D-106", "106-point alignment ensembled with MediaPipe · 5 MB",
        "InsightFace's dense 2-D alignment network (from the buffalo_l pack): 106 points along the jaw, brows, eyes, nose and " +
            "lips. Run beside MediaPipe, it pulls the mesh toward where both agree -- steadier contours and lip edges.",
        5 * MB, listOf(hf("public-data/insightface", "models/buffalo_l/2d106det.onnx=>2d106det.onnx")), "InsightFace models: non-commercial research", "https://github.com/deepinsight/insightface")
    val INSIGHT_3D68 = Model("insightface-3d68", "InsightFace 3D-68", "3-D landmarks ensembled with MediaPipe · 144 MB",
        "InsightFace's 3-D alignment network: 68 landmarks regressed with their depth from a dense 3-D face, robust to head " +
            "turn. Ensembled with MediaPipe for the jaw line and mouth corners the rig hinges on.",
        144 * MB, listOf(hf("public-data/insightface", "models/buffalo_l/1k3d68.onnx=>1k3d68.onnx")), "InsightFace models: non-commercial research", "https://github.com/deepinsight/insightface")
    val LP_LANDMARKS = Model("liveportrait-203", "LivePortrait Landmarks", "203 dense points on eyes and lips · 115 MB",
        "The landmarker from Kuaishou's LivePortrait: 203 points, most of them on the eyelids and lips, trained for " +
            "expression transfer. Ensembled with MediaPipe for the tightest eyelid and lip lines.",
        115 * MB, listOf(hf("myn0908/Live-Portrait-ONNX", "landmark.onnx")), "MIT (LivePortrait)", "https://github.com/KwaiVGI/LivePortrait")
    val LIVEPORTRAIT = Model("liveportrait", "LivePortrait", "Neural face reenactment · real teeth, tongue and eyelids · 750 MB",
        "Kuaishou's LivePortrait: appearance features, implicit 3-D keypoints, eye and lip retargeting, a warping network and " +
            "a SPADE generator. It re-renders the portrait once with the mouth open and once with the eyes shut, so the talking " +
            "face shows the person's own teeth, tongue and closed lids. Takes a minute or two per portrait on a phone, once.",
        750 * MB, listOf(hf("myn0908/Live-Portrait-ONNX", "landmark.onnx", "appearance_feature_extractor.onnx", "motion_extractor.onnx",
            "stitching_retargeting.onnx", "stitching_retargeting_eye.onnx", "stitching_retargeting_lip.onnx", "warping.onnx", "spade_generator.onnx")),
        "MIT (LivePortrait)", "https://github.com/KwaiVGI/LivePortrait")

    // ── Face detectors: find the face first, so the mesh starts on it however the portrait is framed ──
    private fun detector(id: String, name: String, tagline: String, about: String, mb: Long, source: ModelDownloads.Source, license: String, home: String) =
        Model(id, name, tagline, about + " The face it finds is where MediaPipe's mesh starts, so a portrait with the face off to one side, " +
            "small in the frame or in a wide shot still gets every point.", mb * MB, listOf(source), license, home)

    val YUNET = detector("yunet", "YuNet", "OpenCV's face detector · five landmarks · 0.2 MB",
        "OpenCV Zoo's YuNet (2023): a 75,000-parameter detector that finds faces and their eyes, nose and mouth corners.",
        1, hf("opencv/face_detection_yunet", "face_detection_yunet_2023mar.onnx=>detector.onnx"), "MIT", "https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet")
    val BLAZEFACE = detector("blazeface", "BlazeFace", "Google's mobile face detector · six keypoints · 0.5 MB",
        "BlazeFace, the sub-millisecond detector MediaPipe itself runs before its face mesh, with its box suppression built in.",
        1, hf("garavv/blazeface-onnx", "blaze.onnx=>detector.onnx"), "Apache 2.0", "https://github.com/google-ai-edge/mediapipe")
    val SCRFD_500M = detector("scrfd-500m", "SCRFD 500M", "InsightFace's lightest detector · 2 MB",
        "InsightFace's SCRFD at 0.5 GFLOPs: sample- and computation-redistributed for phones.",
        3, hf("RuteNL/SCRFD-face-detection-ONNX", "500m.onnx=>detector.onnx"), "InsightFace models: non-commercial research", "https://github.com/deepinsight/insightface/tree/master/detection/scrfd")
    val SCRFD_2G = detector("scrfd-2.5g", "SCRFD 2.5G", "InsightFace detector with five keypoints · 3 MB",
        "InsightFace's SCRFD at 2.5 GFLOPs, with the eye, nose and mouth keypoints.",
        4, hf("RuteNL/SCRFD-face-detection-ONNX", "2.5g_bnkps.onnx=>detector.onnx"), "InsightFace models: non-commercial research", "https://github.com/deepinsight/insightface/tree/master/detection/scrfd")
    val SCRFD_10G = detector("scrfd-10g", "SCRFD 10G", "InsightFace's buffalo_l detector · 17 MB",
        "InsightFace's SCRFD at 10 GFLOPs with keypoints -- the detector of its buffalo_l pack.",
        17, hf("RuteNL/SCRFD-face-detection-ONNX", "10g_bnkps.onnx=>detector.onnx"), "InsightFace models: non-commercial research", "https://github.com/deepinsight/insightface/tree/master/detection/scrfd")
    val SCRFD_34G = detector("scrfd-34g", "SCRFD 34G", "InsightFace's most accurate detector · 39 MB",
        "InsightFace's SCRFD at 34 GFLOPs with keypoints: the most accurate of the family, for hard portraits.",
        39, hf("RuteNL/SCRFD-face-detection-ONNX", "34g_gnkps.onnx=>detector.onnx"), "InsightFace models: non-commercial research", "https://github.com/deepinsight/insightface/tree/master/detection/scrfd")

    // ── 3DDFA V2: a 3-D face fitted to the portrait, its 68 landmarks ensembled with MediaPipe ──
    private fun tddfa(id: String, name: String, tagline: String, backbone: String, mb: Long, file: String) = Model(id, name, tagline,
        "3DDFA V2 (ECCV 2020) regresses a 3-D Basel face -- pose, 40 shape and 10 expression parameters -- from a $backbone in about a " +
            "millisecond, and Prism projects its 68 landmarks. They are ensembled with MediaPipe's mesh: steadier jaw and contours on turned heads.",
        mb * MB, listOf(hf("Stable-Human/3ddfa_v2", "$file=>tddfa.onnx")), "MIT (3DDFA V2) · Basel Face Model: research", "https://github.com/cleardusk/3DDFA_V2")
    val TDDFA_MB1 = tddfa("3ddfa-mb1", "3DDFA V2 MobileNet", "3-D fitted landmarks · 13 MB", "MobileNet", 13, "mb1_120x120.onnx")
    val TDDFA_MB05 = tddfa("3ddfa-mb05", "3DDFA V2 MobileNet ×0.5", "3-D fitted landmarks, lightest · 3 MB", "half-width MobileNet", 4, "mb05_120x120.onnx")
    val TDDFA_RESNET = tddfa("3ddfa-resnet22", "3DDFA V2 ResNet-22", "3-D fitted landmarks, most accurate · 74 MB", "ResNet-22", 74, "resnet22.onnx")

    // ── A lighter base mesh ──
    val MEDIAPIPE_LITE = Model("mediapipe-lite", "MediaPipe Face Mesh Lite", "8-bit Face Mesh for phones · 2.5 MB",
        "Qualcomm AI Hub's 8-bit build of MediaPipe's Face Mesh: the same 468-point surface from a 192 px crop, in a quarter of the " +
            "memory and time. It has no irises of its own; Prism places them at the centre of each eye.",
        3 * MB, listOf(hf("Heliosoph/mediapipe-face-onnx", "int8/face_landmark_detector.onnx=>face_landmark_detector.onnx",
            "int8/face_landmark_detector.data=>face_landmark_detector.data")), "Apache 2.0 (MediaPipe) · Qualcomm AI Hub", "https://aihub.qualcomm.com/models/mediapipe_face")

    private val DETECTORS = listOf(YUNET, BLAZEFACE, SCRFD_500M, SCRFD_2G, SCRFD_10G, SCRFD_34G)
    private val TDDFA = listOf(TDDFA_MB1, TDDFA_MB05, TDDFA_RESNET)

    val ALL = listOf(MEDIAPIPE, INSIGHT_106, INSIGHT_3D68, LP_LANDMARKS, LIVEPORTRAIT) + DETECTORS + TDDFA + MEDIAPIPE_LITE

    fun find(id: String) = ALL.firstOrNull { it.id == id || it.key == id }

    fun root(): File = M.modelFile().parentFile
    fun dir(model: Model): File = if (model == MEDIAPIPE) root() else File(root(), model.id)
    fun isInstalled(model: Model): Boolean = if (model == MEDIAPIPE) M.modelFile().isFile else ModelDownloads.isInstalled(dir(model))
    fun download(model: Model) {
        // THE BASE MESH IS A SINGLE ONNX TOO, so it goes through the same download-and-quantise
        // path as every other face model. Its old special case fetched the file directly, which
        // made the level dropdown above it a choice that did nothing and hid its progress.
        val plan = DownloadVariants.resolve(model.sources, selectedQuant(model))
        ModelDownloads.start(
            model.key, model.approxBytes, plan.sources, dir(model),
            quantizeLevel = plan.onDeviceLevel,
        )
    }

    // ── The quantisation to download ─────────────────────────────────────
    // See MusicModels.quantLevels: published builds when there are alternatives, otherwise the
    // on-device levels Prism can apply itself. No quantization is always an option.

    private fun publishedLevels(model: Model): List<String> = DownloadVariants.levels(model.sources)

    /** Every picker row: No quantization, all twelve levels, then published extras. */
    fun quantLevels(model: Model): List<String> =
        DownloadVariants.choices(publishedLevels(model))

    fun selectedQuant(model: Model): String {
        val published = publishedLevels(model)
        val stored = PrismSettings.getDownloadQuant(model.key)
        if (stored == DownloadVariants.NONE) return stored
        if (stored.isNotBlank() && (stored in published || stored in DownloadVariants.LEVELS)) {
            return stored
        }
        return published.firstOrNull() ?: DownloadVariants.NONE
    }

    fun setQuant(model: Model, level: String) {
        if (level.isNotBlank()) PrismSettings.setDownloadQuant(model.key, level)
    }

    fun sourcesFor(model: Model): List<ModelDownloads.Source> =
        DownloadVariants.resolve(model.sources, selectedQuant(model)).sources

    fun progress(model: Model) = ModelDownloads.progress(model.key)
    fun uninstall(model: Model) {
        if (model == MEDIAPIPE) return
        dir(model).deleteRecursively()
        if (active() == model) activate(MEDIAPIPE)
        ModelDownloads.clear(model.key)
    }

    private fun prefs() = PrismPlatform.host.prefs("prism_portraits")
    fun active(): Model = find(prefs().getString(PREF, MEDIAPIPE.id) ?: MEDIAPIPE.id)?.takeIf { isInstalled(it) || it == MEDIAPIPE } ?: MEDIAPIPE
    fun activate(model: Model): Boolean {
        if (model != MEDIAPIPE && !isInstalled(model)) return false
        prefs().edit().putString(PREF, model.id).apply()
        PortraitKits.forgetAll()
        return true
    }

    // ── Landmarks ──────────────────────────────────────────────────────────

    /** The face in [image] as MediaPipe's 478 points, refined by [model] when it is a landmarker. */
    fun detect(image: PrismImage, hint: Triple<Float, Float, Float>?, model: Model = active()): M.Landmarks? {
        if (model in DETECTORS) {
            val file = File(dir(model), "detector.onnx")
            val found = when (model) {
                YUNET -> FaceStages.yunet(image, file)
                BLAZEFACE -> FaceStages.blaze(image, file)
                else -> FaceStages.scrfd(image, file)
            }
            return M.detect(image, found?.hint() ?: hint)
        }
        if (model == MEDIAPIPE_LITE) {
            return FaceStages.mediapipeLite(image, hint, File(dir(model), "face_landmark_detector.onnx")) ?: M.detect(image, hint)
        }
        val base = M.detect(image, hint) ?: return null
        if (model in TDDFA) {
            val sparse = FaceStages.tddfa(image, base, File(dir(model), "tddfa.onnx")) ?: return base
            return refine(base, sparse, TddfaBasis.TABLE)
        }
        val (sparse, table) = when (model) {
            INSIGHT_106 -> insight(image, base, File(dir(model), "2d106det.onnx")) to Tables.INSIGHT_106
            INSIGHT_3D68 -> insight(image, base, File(dir(model), "1k3d68.onnx")) to Tables.INSIGHT_68
            LP_LANDMARKS, LIVEPORTRAIT -> landmarks203(image, base, File(dir(model), "landmark.onnx")) to Tables.LIVEPORTRAIT_203
            else -> return base
        }
        if (sparse == null) return base
        return refine(base, sparse, table)
    }

    /** The face's box from MediaPipe's mesh: x0, y0, x1, y1. */
    private fun box(lm: M.Landmarks): FloatArray {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (i in 0 until 468) { x0 = min(x0, lm.x(i)); x1 = max(x1, lm.x(i)); y0 = min(y0, lm.y(i)); y1 = max(y1, lm.y(i)) }
        return floatArrayOf(x0, y0, x1, y1)
    }

    /** RGB 0..1 (or 0..255 with [scale]) of the [n] x [n] square at (cx, cy, size), channel-planar. */
    internal fun planar(image: PrismImage, cx: Float, cy: Float, size: Float, n: Int, scale: Float = 1f / 255f): FloatArray {
        val out = FloatArray(3 * n * n)
        val step = size / n
        for (y in 0 until n) for (x in 0 until n) {
            val px = image.sample(cx - size / 2 + (x + 0.5f) * step, cy - size / 2 + (y + 0.5f) * step)
            val o = y * n + x
            out[o] = PrismImage.red(px) * scale; out[n * n + o] = PrismImage.green(px) * scale; out[2 * n * n + o] = PrismImage.blue(px) * scale
        }
        return out
    }

    /** InsightFace 2D-106 or 3D-68 on a 192 crop of 1.5 x the face (RGB, 0..255). */
    internal fun insight(image: PrismImage, base: M.Landmarks, file: File): FloatArray? = runCatching {
        val b = box(base)
        val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2; val size = max(b[2] - b[0], b[3] - b[1]) * 1.5f
        val raw = OrtKit.session(file, 2).use { s ->
            OrtKit.floats(planar(image, cx, cy, size, 192, 1f), 1, 3, 192, 192).use { t -> s.run(mapOf("data" to t)).use { OrtKit.read(it.get(0)) } }
        }
        val pts = if (raw.size == 212) FloatArray(212) { raw[it] } else {
            // The 3-D model returns its dense face first; the 68 landmarks are its last 68 points (x, y, z).
            val n = raw.size / 3
            FloatArray(136) { i -> raw[(n - 68 + i / 2) * 3 + i % 2] }
        }
        FloatArray(pts.size) { i -> (pts[i] + 1) * 96 * size / 192 + if (i % 2 == 0) cx - size / 2 else cy - size / 2 }
    }.onFailure { PrismPlatform.log.warn(TAG, "InsightFace landmarks failed: ${it.message}") }.getOrNull()

    /** LivePortrait's 203 points on a 224 crop of 1.5 x the face, raised by a tenth. */
    internal fun landmarks203(image: PrismImage, base: M.Landmarks, file: File): FloatArray? = runCatching {
        val b = box(base)
        val size = max(b[2] - b[0], b[3] - b[1]) * 1.5f
        val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2 - 0.1f * size
        val raw = OrtKit.session(file, 2).use { s ->
            OrtKit.floats(planar(image, cx, cy, size, 224), 1, 3, 224, 224).use { t -> s.run(mapOf("input" to t)).use { OrtKit.read(it.get(2)) } }
        }
        FloatArray(raw.size) { i -> raw[i] * size + if (i % 2 == 0) cx - size / 2 else cy - size / 2 }
    }.onFailure { PrismPlatform.log.warn(TAG, "LivePortrait landmarks failed: ${it.message}") }.getOrNull()

    /**
     * MediaPipe's mesh moved halfway toward [sparse] where they disagree beyond the conventions'
     * usual offset (from [table]), the moves spread to every point by a Gaussian of a tenth of the eye
     * distance, and capped at a fifth of it.
     */
    internal fun refine(base: M.Landmarks, sparse: FloatArray, table: FloatArray): M.Landmarks {
        val ax = base.x(M.IRIS_A); val ay = base.y(M.IRIS_A); val bx = base.x(M.IRIS_B); val by = base.y(M.IRIS_B)
        val eye = sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay)).coerceAtLeast(1f)
        val angle = atan2(by - ay, bx - ax)
        val c = cos(angle); val s = sin(angle)
        val n = table.size / 4
        val anchorX = FloatArray(n); val anchorY = FloatArray(n); val dx = FloatArray(n); val dy = FloatArray(n)
        for (r in 0 until n) {
            val j = table[r * 4].toInt(); val k = table[r * 4 + 1].toInt()
            val ox = table[r * 4 + 2] * eye; val oy = table[r * 4 + 3] * eye
            // The offset is measured in the eye-aligned frame; turn it back to the image's.
            val ex = base.x(k) + ox * c - oy * s; val ey = base.y(k) + ox * s + oy * c
            anchorX[r] = base.x(k); anchorY[r] = base.y(k)
            var mx = (sparse[j * 2] - ex) * 0.5f; var my = (sparse[j * 2 + 1] - ey) * 0.5f
            val len = sqrt(mx * mx + my * my); val cap = eye * 0.2f
            if (len > cap) { mx *= cap / len; my *= cap / len }
            dx[r] = mx; dy[r] = my
        }
        val sigma2 = 2 * (eye * 0.1f) * (eye * 0.1f)
        val out = base.points.copyOf()
        for (i in 0 until base.count) {
            var wx = 0f; var wy = 0f; var wsum = 0f
            for (r in 0 until n) {
                val ddx = base.x(i) - anchorX[r]; val ddy = base.y(i) - anchorY[r]
                val w = exp(-(ddx * ddx + ddy * ddy) / sigma2)
                wx += w * dx[r]; wy += w * dy[r]; wsum += w
            }
            // Points far from every anchor (the forehead) keep MediaPipe's place.
            if (wsum > 1e-4f) { val reach = min(1f, wsum); out[i * 3] += wx / wsum * reach; out[i * 3 + 1] += wy / wsum * reach }
        }
        return M.Landmarks(out)
    }

    /** Where each sparse model's points sit on MediaPipe's mesh, measured on calibration portraits. */
    internal object Tables {
    /** INSIGHT_106: sparse index, MediaPipe vertex, offset x, offset y (eye-aligned, per eye distance). */
    val INSIGHT_106 = floatArrayOf(0f,175f,0.0057f,0.0117f, 2f,172f,-0.0224f,-0.0240f, 3f,135f,-0.0289f,0.0382f, 4f,136f,0.0340f,0.0431f, 5f,150f,-0.0091f,-0.0030f, 6f,149f,-0.0109f,-0.0090f, 7f,176f,-0.0009f,-0.0207f, 8f,148f,0.0079f,-0.0345f, 9f,34f,0.0049f,0.0013f, 12f,137f,0.0141f,-0.0014f, 14f,132f,-0.0001f,0.0422f, 15f,215f,0.0013f,-0.0115f, 18f,397f,-0.0235f,-0.0410f, 19f,364f,0.0010f,0.0246f, 20f,394f,0.0555f,-0.0015f, 21f,379f,-0.0192f,-0.0095f, 22f,378f,-0.0077f,-0.0131f, 23f,400f,-0.0081f,-0.0227f, 24f,377f,-0.0077f,-0.0360f, 33f,145f,-0.0313f,0.0036f, 35f,130f,0.0158f,0.0109f, 36f,163f,-0.0101f,0.0063f, 37f,153f,0.0100f,-0.0008f, 39f,155f,-0.0051f,-0.0088f, 40f,159f,0.0080f,-0.0098f, 41f,161f,0.0163f,-0.0215f, 42f,157f,-0.0326f,-0.0175f, 43f,46f,-0.0500f,-0.0051f, 44f,53f,0.0111f,0.0139f, 45f,223f,-0.0113f,-0.0435f, 46f,55f,-0.0432f,0.0061f, 47f,222f,0.0157f,-0.0295f, 48f,63f,0.0400f,0.0076f, 52f,61f,-0.0069f,-0.0101f, 53f,17f,0.0028f,-0.0287f, 54f,88f,0.0393f,0.0069f, 55f,91f,-0.0176f,-0.0254f, 56f,181f,0.0378f,0.0006f, 57f,402f,0.0274f,-0.0283f, 58f,320f,0.0146f,-0.0014f, 59f,405f,-0.0478f,-0.0011f, 60f,14f,-0.0003f,-0.0149f, 61f,306f,-0.0104f,-0.0241f, 62f,13f,-0.0079f,-0.0185f, 63f,37f,0.0231f,-0.0104f, 64f,39f,-0.0375f,-0.0069f, 65f,184f,-0.0048f,0.0054f, 66f,41f,-0.0094f,-0.0032f, 67f,267f,-0.0414f,-0.0142f, 68f,269f,0.0164f,-0.0164f, 69f,407f,-0.0046f,-0.0173f, 70f,271f,-0.0118f,-0.0135f, 71f,0f,-0.0082f,-0.0126f, 72f,168f,-0.0108f,0.0101f, 73f,197f,-0.0044f,-0.0455f, 74f,195f,-0.0014f,0.0511f, 75f,244f,0.0215f,-0.0346f, 76f,198f,-0.0114f,0.0137f, 77f,48f,-0.0061f,0.0005f, 78f,75f,-0.0091f,-0.0059f, 79f,238f,-0.0151f,0.0065f, 80f,2f,0.0007f,-0.0075f, 82f,420f,0.0012f,0.0104f, 83f,278f,-0.0014f,-0.0064f, 84f,305f,0.0039f,-0.0092f, 85f,328f,-0.0232f,-0.0191f, 86f,4f,0.0049f,0.0019f, 87f,374f,-0.0050f,-0.0091f, 88f,385f,0.0360f,0.0392f, 89f,362f,-0.0078f,-0.0132f, 90f,381f,0.0315f,-0.0055f, 91f,390f,-0.0262f,-0.0100f, 92f,385f,0.0360f,0.0392f, 93f,263f,-0.0126f,-0.0041f, 94f,385f,0.0352f,-0.0303f, 95f,384f,-0.0039f,-0.0271f, 96f,387f,-0.0043f,-0.0113f, 97f,285f,0.0090f,-0.0015f, 100f,283f,-0.0428f,0.0021f, 101f,276f,0.0185f,-0.0158f)
    /** INSIGHT_68: sparse index, MediaPipe vertex, offset x, offset y (eye-aligned, per eye distance). */
    val INSIGHT_68 = floatArrayOf(1f,227f,-0.0031f,0.0207f, 3f,215f,0.0047f,-0.0323f, 4f,138f,0.0062f,0.0301f, 5f,136f,-0.0089f,-0.0234f, 6f,150f,0.0031f,-0.0166f, 7f,140f,-0.0057f,-0.0085f, 8f,175f,-0.0091f,-0.0055f, 9f,369f,-0.0297f,-0.0018f, 10f,379f,-0.0181f,-0.0372f, 11f,364f,-0.0080f,0.0194f, 12f,367f,-0.0124f,-0.0199f, 17f,46f,-0.0169f,-0.0273f, 18f,53f,-0.0060f,-0.0449f, 19f,105f,0.0218f,0.0329f, 20f,66f,-0.0002f,0.0251f, 22f,336f,0.0487f,0.0317f, 23f,296f,-0.0194f,0.0228f, 26f,276f,-0.0254f,-0.0488f, 27f,6f,0.0012f,-0.0244f, 28f,197f,0.0041f,0.0088f, 29f,195f,0.0031f,0.0318f, 30f,5f,0.0049f,0.0357f, 31f,240f,-0.0047f,-0.0031f, 32f,99f,0.0127f,-0.0140f, 33f,19f,-0.0008f,0.0028f, 34f,326f,-0.0215f,0.0002f, 35f,289f,0.0150f,-0.0007f, 36f,33f,0.0081f,0.0014f, 37f,160f,0.0354f,-0.0085f, 38f,158f,0.0177f,-0.0022f, 39f,173f,-0.0033f,0.0030f, 40f,153f,-0.0081f,0.0153f, 41f,144f,-0.0074f,0.0039f, 42f,398f,-0.0031f,0.0144f, 43f,385f,-0.0164f,0.0068f, 44f,387f,-0.0342f,0.0012f, 45f,263f,-0.0131f,0.0105f, 46f,373f,-0.0118f,0.0084f, 47f,380f,-0.0007f,0.0023f, 48f,78f,0.0109f,0.0156f, 49f,39f,-0.0179f,0.0127f, 50f,37f,-0.0105f,-0.0134f, 51f,0f,-0.0032f,-0.0110f, 52f,267f,-0.0079f,-0.0116f, 53f,269f,-0.0010f,0.0062f, 54f,308f,0.0150f,0.0158f, 55f,404f,0.0368f,0.0002f, 56f,315f,0.0129f,0.0048f, 57f,16f,0.0003f,-0.0025f, 58f,85f,-0.0173f,0.0011f, 59f,91f,0.0376f,-0.0018f, 60f,191f,-0.0058f,0.0052f, 61f,38f,-0.0256f,-0.0013f, 62f,12f,-0.0079f,-0.0160f, 63f,268f,-0.0053f,-0.0075f, 64f,415f,-0.0119f,0.0114f, 65f,317f,0.0169f,-0.0385f, 66f,14f,-0.0009f,-0.0394f, 67f,178f,0.0454f,-0.0103f)
    /** LIVEPORTRAIT_203: sparse index, MediaPipe vertex, offset x, offset y (eye-aligned, per eye distance). */
    val LIVEPORTRAIT_203 = floatArrayOf(0f,130f,-0.0048f,-0.0002f, 1f,33f,-0.0173f,-0.0301f, 2f,161f,-0.0303f,-0.0170f, 3f,161f,0.0082f,-0.0366f, 4f,160f,0.0000f,-0.0272f, 5f,159f,-0.0368f,-0.0214f, 6f,159f,0.0066f,-0.0216f, 7f,158f,-0.0317f,-0.0260f, 8f,158f,0.0107f,-0.0130f, 9f,157f,-0.0327f,-0.0304f, 10f,157f,0.0029f,-0.0045f, 11f,173f,-0.0273f,-0.0223f, 12f,173f,-0.0020f,0.0142f, 13f,154f,0.0051f,-0.0090f, 14f,154f,-0.0325f,-0.0006f, 15f,153f,0.0038f,0.0001f, 16f,153f,-0.0345f,0.0056f, 17f,145f,0.0046f,0.0043f, 18f,145f,-0.0344f,0.0061f, 19f,144f,0.0058f,0.0103f, 20f,163f,0.0204f,0.0199f, 21f,163f,-0.0174f,0.0105f, 22f,7f,-0.0163f,0.0151f, 23f,33f,-0.0150f,0.0228f, 24f,362f,0.0090f,-0.0198f, 25f,398f,0.0057f,-0.0220f, 26f,384f,-0.0235f,-0.0043f, 27f,384f,0.0115f,-0.0297f, 28f,385f,-0.0332f,-0.0117f, 29f,385f,0.0081f,-0.0252f, 30f,386f,-0.0335f,-0.0225f, 31f,386f,0.0095f,-0.0223f, 32f,387f,-0.0249f,-0.0282f, 33f,387f,0.0161f,-0.0144f, 34f,388f,0.0032f,-0.0205f, 35f,466f,0.0099f,-0.0149f, 36f,263f,0.0198f,0.0009f, 37f,249f,0.0249f,-0.0049f, 38f,249f,-0.0085f,0.0129f, 39f,390f,-0.0046f,0.0084f, 40f,373f,0.0127f,0.0044f, 41f,373f,-0.0257f,0.0104f, 42f,374f,0.0129f,0.0050f, 43f,374f,-0.0255f,0.0036f, 44f,380f,0.0173f,0.0044f, 45f,380f,-0.0216f,-0.0017f, 46f,381f,0.0146f,-0.0036f, 47f,381f,-0.0242f,-0.0136f, 48f,61f,-0.0093f,-0.0068f, 49f,185f,-0.0085f,-0.0093f, 50f,40f,-0.0154f,-0.0125f, 51f,39f,-0.0430f,-0.0124f, 52f,39f,0.0152f,-0.0227f, 53f,37f,-0.0510f,-0.0187f, 54f,37f,0.0114f,-0.0207f, 55f,37f,0.0455f,-0.0132f, 57f,0f,-0.0153f,-0.0188f, 58f,0f,0.0182f,-0.0231f, 60f,267f,-0.0444f,-0.0191f, 61f,267f,0.0173f,-0.0143f, 62f,269f,-0.0501f,-0.0190f, 63f,269f,0.0112f,-0.0083f, 64f,270f,-0.0190f,-0.0131f, 65f,408f,-0.0107f,-0.0261f, 66f,306f,-0.0083f,-0.0220f, 67f,308f,-0.0168f,0.0208f, 68f,307f,-0.0215f,0.0174f, 69f,320f,0.0037f,0.0041f, 70f,404f,0.0461f,-0.0137f, 71f,404f,-0.0077f,0.0263f, 72f,315f,0.0506f,0.0106f, 73f,315f,-0.0118f,0.0334f, 75f,17f,-0.0100f,-0.0265f, 77f,84f,-0.0039f,-0.0231f, 78f,181f,0.0497f,0.0103f, 79f,181f,-0.0071f,-0.0194f, 80f,91f,0.0308f,0.0281f, 81f,91f,-0.0163f,-0.0162f, 82f,146f,0.0083f,0.0168f, 83f,78f,-0.0145f,0.0352f, 84f,61f,0.0019f,-0.0026f, 85f,184f,0.0057f,0.0037f, 86f,42f,-0.0064f,-0.0035f, 87f,41f,-0.0119f,-0.0006f, 88f,38f,-0.0417f,0.0009f, 89f,82f,0.0225f,-0.0064f, 90f,13f,-0.0167f,-0.0096f, 91f,12f,0.0585f,0.0051f, 92f,268f,0.0090f,0.0025f, 93f,311f,-0.0065f,-0.0161f, 94f,310f,-0.0117f,-0.0165f, 95f,415f,-0.0007f,-0.0233f, 96f,292f,-0.0035f,-0.0215f, 97f,415f,0.0088f,0.0059f, 98f,318f,0.0102f,-0.0271f, 99f,402f,0.0174f,-0.0309f, 100f,317f,0.0380f,-0.0369f, 101f,317f,-0.0433f,-0.0205f, 102f,14f,-0.0117f,-0.0235f, 103f,87f,0.0236f,-0.0183f, 104f,178f,0.0394f,-0.0119f, 105f,88f,0.0425f,0.0006f, 106f,95f,0.0264f,0.0096f, 107f,77f,-0.0011f,-0.0303f, 108f,34f,-0.0032f,-0.0267f, 110f,227f,0.0049f,0.0037f, 112f,137f,0.0168f,0.0325f, 113f,147f,-0.0329f,-0.0383f, 114f,132f,-0.0051f,0.0342f, 115f,215f,-0.0122f,-0.0402f, 116f,58f,-0.0164f,0.0115f, 117f,138f,-0.0244f,-0.0030f, 118f,172f,-0.0022f,0.0187f, 119f,135f,-0.0107f,0.0584f, 121f,150f,-0.0133f,-0.0175f, 122f,170f,0.0035f,0.0538f, 123f,140f,-0.0183f,0.0068f, 126f,152f,-0.0146f,-0.0359f, 128f,396f,0.0378f,-0.0165f, 129f,369f,-0.0193f,0.0095f, 130f,378f,-0.0146f,-0.0363f, 131f,379f,-0.0395f,-0.0109f, 132f,394f,0.0272f,0.0171f, 133f,365f,-0.0091f,-0.0366f, 135f,367f,-0.0149f,0.0045f, 136f,288f,-0.0369f,0.0201f, 137f,435f,-0.0246f,-0.0350f, 138f,361f,-0.0421f,0.0391f, 139f,376f,0.0170f,-0.0342f, 140f,366f,-0.0414f,0.0397f, 142f,447f,-0.0147f,0.0059f, 144f,264f,0.0024f,-0.0284f, 145f,70f,-0.0269f,0.0384f, 146f,70f,0.0183f,-0.0246f, 147f,63f,-0.0148f,0.0037f, 149f,105f,-0.0101f,-0.0062f, 151f,66f,-0.0381f,-0.0213f, 152f,66f,0.0419f,-0.0025f, 154f,107f,-0.0254f,0.0226f, 155f,55f,-0.0231f,-0.0446f, 158f,65f,0.0084f,0.0317f, 160f,223f,0.0004f,-0.0418f, 161f,52f,-0.0243f,0.0273f, 162f,53f,0.0383f,0.0064f, 163f,53f,-0.0318f,0.0128f, 164f,46f,-0.0124f,-0.0358f, 166f,336f,-0.0037f,0.0171f, 169f,296f,0.0156f,-0.0244f, 171f,334f,-0.0123f,-0.0061f, 173f,293f,-0.0090f,0.0057f, 177f,283f,0.0096f,0.0134f, 179f,282f,0.0004f,0.0278f, 181f,295f,0.0335f,0.0169f, 185f,244f,0.0167f,-0.0363f, 186f,114f,0.0242f,0.0171f, 187f,209f,0.0016f,-0.0188f, 188f,102f,0.0019f,-0.0044f, 189f,59f,-0.0075f,0.0075f, 190f,238f,-0.0174f,0.0104f, 191f,461f,0.0085f,0.0017f, 192f,305f,-0.0062f,-0.0047f, 193f,278f,-0.0074f,-0.0270f, 194f,420f,0.0229f,0.0277f, 195f,399f,0.0144f,-0.0307f, 197f,159f,0.0118f,0.0494f, 198f,386f,-0.0262f,0.0504f, 200f,195f,-0.0129f,0.0467f, 201f,4f,-0.0111f,-0.0042f, 202f,94f,-0.0128f,-0.0056f)
    }
}
