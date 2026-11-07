package com.prism.core

import com.prism.launcher.podcasts.portrait.Expression
import com.prism.launcher.podcasts.portrait.FaceMesh
import com.prism.launcher.podcasts.portrait.FaceModels
import com.prism.launcher.podcasts.portrait.FeatureSheet
import com.prism.launcher.podcasts.portrait.LivePortrait
import com.prism.launcher.podcasts.portrait.PortraitRaster
import com.prism.launcher.podcasts.portrait.PortraitRig
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * Each face model on the test portraits: the landmark ensembles' moves, and LivePortrait's open
 * mouth and closed eyes drawn through the rig beside the painted ones. Needs PRISM_FACEMODELS (mp/,
 * insightface/, Live-Portrait-ONNX/), PRISM_PORTRAITS (portraits, read only) and PRISM_FACE_OUT.
 */
class FaceModelsProbeTest {
    @Test
    fun faceModels() {
        val models = System.getenv("PRISM_FACEMODELS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val portraits = System.getenv("PRISM_PORTRAITS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val out = System.getenv("PRISM_FACE_OUT")?.let(::File)?.apply { mkdirs() } ?: return
        val mp = File(models, "mp/face_landmarks.onnx")
        val names = (System.getenv("PRISM_FACE_ONLY") ?: "jackie.png,Lily.png,Z.png").split(",")
        for (name in names) {
            val image = assertNotNull(PrismPlatform.images.decode(File(portraits, name), 768))
            val base = assertNotNull(FaceMesh.detect(image, model = mp))
            val eye = kotlin.math.hypot(base.x(473) - base.x(468), base.y(473) - base.y(468))
            for ((tag, sparse, table) in listOf(
                Triple("106", FaceModels.insight(image, base, File(models, "insightface/2d106det.onnx")), FaceModels.Tables.INSIGHT_106),
                Triple("3d68", FaceModels.insight(image, base, File(models, "insightface/1k3d68.onnx")), FaceModels.Tables.INSIGHT_68),
                Triple("203", FaceModels.landmarks203(image, base, File(models, "Live-Portrait-ONNX/landmark.onnx")), FaceModels.Tables.LIVEPORTRAIT_203),
            )) {
                val refined = FaceModels.refine(base, assertNotNull(sparse, tag), table)
                val moves = (0 until 478).map { kotlin.math.hypot(refined.x(it) - base.x(it), refined.y(it) - base.y(it)) / eye }
                println("REFINE $name $tag: mean move ${"%.4f".format(moves.average())} max ${"%.4f".format(moves.max())} (eye distances)")
            }
            val started = System.currentTimeMillis()
            val renders = assertNotNull(LivePortrait.render(image, base, File(models, "Live-Portrait-ONNX")), "LivePortrait failed")
            println("LIVEPORTRAIT $name: rendered in ${(System.currentTimeMillis() - started) / 1000} s")
            val interior = LivePortrait.interior(renders.openMouth, mp)
            run {
                val olm = FaceMesh.detect(renders.openMouth, model = mp)!!
                val mx = (olm.x(61) + olm.x(291)) / 2; val my = (olm.y(13) + olm.y(14)) / 2; val sp = kotlin.math.hypot(olm.x(291) - olm.x(61), olm.y(291) - olm.y(61)) * 1.6f
                val img = IntArray(320 * 200)
                for (y in 0 until 200) for (x in 0 until 320) { val sx = mx - sp / 2 + x * sp / 320; val sy = my - sp * 200 / 320 / 2 + y * sp / 320
                    var px = renders.openMouth.pixel(sx.toInt().coerceIn(0, image.width - 1), sy.toInt().coerceIn(0, image.height - 1))
                    for (k in listOf(13, 14, 78, 308, 0, 17)) if (kotlin.math.hypot(sx - olm.x(k), sy - olm.y(k)) < sp / 120) px = 0xFF00FF00.toInt()
                    img[y * 320 + x] = px }
                PrismPlatform.images.encodePng(PrismImage(320, 200, img), File(out, "open_" + name))
            }
            println("INTERIOR $name: ${if (interior == null) "none" else "${interior.width}x${interior.height}"}")
            val real = PortraitRig.mouthOpenAtRest(base)
            val rig = PortraitRig(image.width, image.height, base, real)
            val look = FeatureSheet.measure(image, base, real)
            val painted = FeatureSheet.build(look, image, base)
            val colours = LivePortrait.colours(renders.openMouth, mp)
            println("COLOURS $name: teeth ${colours?.first} tongue ${colours?.second} (painted teeth ${look.teeth} tongue ${look.tongue})")
            val lpLook = colours?.let { look.copy(teeth = it.first, tongue = it.second) } ?: look
            val neural = FeatureSheet.build(lpLook, image, base, closedEyes = renders.closedEyes)
            PrismPlatform.images.encodePng(neural.image, File(out, "lpsheet_$name"))
            val poses = listOf(Expression(jaw = 0.9f, lowerDrop = 0.2f), Expression(jaw = 0.5f), Expression(jaw = 0.2f, stretch = 0.8f), Expression(blinkA = 1f, blinkB = 1f))
            val mw = kotlin.math.hypot(base.x(291) - base.x(61), base.y(291) - base.y(61))
            val cw = 240; val ch = 160
            val img = IntArray(cw * 4 * ch * 2)
            for ((row, sheet) in listOf(painted, neural).withIndex()) poses.forEachIndexed { k, e ->
                val frame = PortraitRaster.render(rig.frame(e, sheet), listOf(image, sheet.image), image.width, image.height)
                val (ccx, ccy, span) = if (k < 3) Triple((base.x(61) + base.x(291)) / 2, (base.y(13) + base.y(14)) / 2 + mw * 0.15f, mw * 2.2f)
                else Triple((base.x(468) + base.x(473)) / 2, (base.y(468) + base.y(473)) / 2, eye * 2.2f)
                for (y in 0 until ch) for (x in 0 until cw) {
                    val sx = ccx - span / 2 + x * span / cw; val sy = ccy - span * ch / cw / 2 + y * span / cw
                    img[(row * ch + y) * cw * 4 + k * cw + x] = frame.pixel(sx.toInt().coerceIn(0, image.width - 1), sy.toInt().coerceIn(0, image.height - 1))
                }
            }
            PrismPlatform.images.encodePng(PrismImage(cw * 4, ch * 2, img), File(out, "compare_$name"))
        }
    }
}

