package com.prism.core

import com.prism.launcher.podcasts.portrait.Expression
import com.prism.launcher.podcasts.portrait.FaceMesh
import com.prism.launcher.podcasts.portrait.FeatureSheet
import com.prism.launcher.podcasts.portrait.PortraitRaster
import com.prism.launcher.podcasts.portrait.PortraitRig
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * Renders portraits in a set of poses to a contact sheet, for a person to look at. Needs
 * PRISM_PORTRAITS (a folder of PNG portraits plus face_landmarks.onnx); skipped otherwise.
 */
class PortraitRigProbeTest {

    private val poses = listOf(
        "rest" to Expression(),
        "ah" to Expression(jaw = 0.9f, lowerDrop = 0.2f),
        "oo" to Expression(jaw = 0.25f, round = 1f),
        "ee" to Expression(jaw = 0.2f, stretch = 0.8f),
        "m" to Expression(press = 1f),
        "f" to Expression(jaw = 0.12f, tuck = 1f, upperRaise = 0.3f),
        "th" to Expression(jaw = 0.25f, tongueOut = 1f),
        "l" to Expression(jaw = 0.35f, tongueUp = 1f),
        "blink half" to Expression(blinkA = 0.5f, blinkB = 0.5f),
        "blink" to Expression(blinkA = 1f, blinkB = 1f),
        "look right" to Expression(gazeX = 0.9f, gazeY = 0.1f),
        "smile + turn" to Expression(smile = 0.7f, yaw = 4f, roll = 2f, brow = 0.5f),
    )

    @Test
    fun `portraits in every pose`() {
        val root = System.getenv("PRISM_PORTRAITS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val model = File(root, "face_landmarks.onnx")
        for (file in root.listFiles().orEmpty().filter { it.extension == "png" && listOf("lm_", "sheet_", "features_", "mouth_", "eyes_").none { p -> it.name.startsWith(p) } }) {
            val image = assertNotNull(PrismPlatform.images.decode(file, 768), "could not read $file")
            val lm = assertNotNull(FaceMesh.detect(image, model = model), "no face in ${file.name}")
            val real = PortraitRig.mouthOpenAtRest(lm)
            val rig = PortraitRig(image.width, image.height, lm, real)
            val look = FeatureSheet.measure(image, lm, real)
            println("LOOK ${file.name}: $look")
            for ((name, e) in poses.take(4)) {
                val p = rig.pose(e)
                println("CORNERS ${file.name} $name: width ${"%.1f".format(kotlin.math.hypot(p[291 * 2] - p[61 * 2], p[291 * 2 + 1] - p[61 * 2 + 1]))}, inner gap ${"%.1f".format(p[14 * 2 + 1] - p[13 * 2 + 1])}")
            }
            val sheet = FeatureSheet.build(look, image, lm)
            PrismPlatform.images.encodePng(sheet.image, File(root, "features_${file.nameWithoutExtension}.png"))
            // A crop around the face for each pose, laid out four to a row.
            val cx = (0 until 468).map { lm.x(it) }.average().toFloat(); val cy = (0 until 468).map { lm.y(it) }.average().toFloat()
            val span = (lm.y(152) - lm.y(10)) * 1.25f
            val cell = 256
            val sheetImg = IntArray(cell * 4 * cell * 3)
            poses.forEachIndexed { k, (_, e) ->
                val frame = PortraitRaster.render(rig.frame(e, sheet), listOf(image, sheet.image), image.width, image.height)
                for (y in 0 until cell) for (x in 0 until cell) {
                    val sx = cx - span / 2 + x * span / cell; val sy = cy - span / 2 + y * span / cell
                    val px = frame.pixel(sx.toInt().coerceIn(0, image.width - 1), sy.toInt().coerceIn(0, image.height - 1))
                    sheetImg[((k / 4) * cell + y) * cell * 4 + (k % 4) * cell + x] = px
                }
            }
            PrismPlatform.images.encodePng(PrismImage(cell * 4, cell * 3, sheetImg), File(root, "sheet_${file.nameWithoutExtension}.png"))
            // Close-ups: the mouth for the speech poses, the eyes for the blinks.
            fun closeUp(name: String, ccx: Float, ccy: Float, cspan: Float, which: List<Int>) {
                val cw = 256; val ch = 160
                val img = IntArray(cw * 4 * ch * ((which.size + 3) / 4))
                which.forEachIndexed { k, poseIndex ->
                    val frame = PortraitRaster.render(rig.frame(poses[poseIndex].second, sheet), listOf(image, sheet.image), image.width, image.height)
                    for (y in 0 until ch) for (x in 0 until cw) {
                        val sx = ccx - cspan / 2 + x * cspan / cw; val sy = ccy - cspan * ch / cw / 2 + y * cspan / cw
                        img[((k / 4) * ch + y) * cw * 4 + (k % 4) * cw + x] = frame.pixel(sx.toInt().coerceIn(0, image.width - 1), sy.toInt().coerceIn(0, image.height - 1))
                    }
                }
                PrismPlatform.images.encodePng(PrismImage(cw * 4, ch * ((which.size + 3) / 4), img), File(root, "${name}_${file.nameWithoutExtension}.png"))
            }
            val mw = kotlin.math.hypot(lm.x(291) - lm.x(61), lm.y(291) - lm.y(61))
            closeUp("mouth", (lm.x(61) + lm.x(291)) / 2, (lm.y(13) + lm.y(14)) / 2 + mw * 0.15f, mw * 2.2f, (0..7).toList())
            val ed = kotlin.math.hypot(lm.x(473) - lm.x(468), lm.y(473) - lm.y(468))
            closeUp("eyes", (lm.x(468) + lm.x(473)) / 2, (lm.y(468) + lm.y(473)) / 2, ed * 2.0f, listOf(0, 8, 9, 10))
            println("POSES ${file.name}: ${poses.joinToString { it.first }}")
        }
    }
}
