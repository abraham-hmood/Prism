package com.prism.core

import com.prism.launcher.podcasts.portrait.FaceMesh
import com.prism.launcher.podcasts.portrait.FaceModels
import com.prism.launcher.podcasts.portrait.FaceStages
import com.prism.launcher.podcasts.portrait.TddfaBasis
import java.io.File
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * The detectors, 3DDFA V2 and MediaPipe Lite on the test portraits and on an off-centre copy (the
 * portrait in the bottom-right quarter of a grey frame). Needs PRISM_FACEMODELS and PRISM_PORTRAITS.
 */
class FaceModels2ProbeTest {
    @Test
    fun moreFaceModels() {
        val models = System.getenv("PRISM_FACEMODELS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val portraits = System.getenv("PRISM_PORTRAITS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val mp = File(models, "mp/face_landmarks.onnx")
        val images = listOf("jackie.png", "Lily.png", "Z.png").associateWith { assertNotNull(PrismPlatform.images.decode(File(portraits, it), 1600)) }.toMutableMap()
        images["off-centre"] = images.getValue("jackie.png").let { src ->
            val w = src.width * 2; val h = src.height * 2
            PrismImage(w, h, IntArray(w * h) { i -> val x = i % w - src.width; val y = i / w - src.height; if (x >= 0 && y >= 0) src.pixel(x, y) else 0xFF4C4C4C.toInt() })
        }
        for ((name, image) in images) {
            val reference = if (name == "off-centre") null else FaceMesh.detect(image, model = mp)
            fun eyes(lm: FaceMesh.Landmarks) = Triple((lm.x(468) + lm.x(473)) / 2, (lm.y(468) + lm.y(473)) / 2, hypot(lm.x(473) - lm.x(468), lm.y(473) - lm.y(468)))
            val plain = FaceMesh.detect(image, model = mp)
            println("$name: MediaPipe alone ${if (plain == null) "finds NO face" else "eyes at ${eyes(plain).let { "%.0f,%.0f".format(it.first, it.second) }}"}")
            for ((tag, found) in listOf(
                "YuNet" to FaceStages.yunet(image, File(models, "yunet/yunet.onnx")),
                "BlazeFace" to FaceStages.blaze(image, File(models, "blazeface/blaze.onnx")),
                "SCRFD 500M" to FaceStages.scrfd(image, File(models, "scrfd/500m.onnx")),
                "SCRFD 2.5G" to FaceStages.scrfd(image, File(models, "scrfd/2.5g_bnkps.onnx")),
                "SCRFD 10G" to FaceStages.scrfd(image, File(models, "scrfd/10g_bnkps.onnx")),
                "SCRFD 34G" to FaceStages.scrfd(image, File(models, "scrfd/34g_gnkps.onnx")),
            )) {
                val hint = found?.hint()
                val mesh = hint?.let { FaceMesh.detect(image, it, mp) }
                val ref = reference ?: mesh
                val err = if (mesh != null && ref != null) hypot(eyes(mesh).first - eyes(ref).first, eyes(mesh).second - eyes(ref).second) / eyes(ref).third else Float.NaN
                println("  $tag: ${if (found == null) "no face" else "face found, mesh ${if (mesh == null) "FAILED" else "eyes within ${"%.3f".format(err)} eye distances"}"}")
            }
            val base = FaceMesh.detect(image, FaceStages.yunet(image, File(models, "yunet/yunet.onnx"))?.hint(), mp) ?: continue
            for (m in listOf("mb1_120x120", "mb05_120x120", "resnet22")) {
                val sparse = FaceStages.tddfa(image, base, File(models, "3ddfa_v2/$m.onnx"))
                val refined = sparse?.let { FaceModels.refine(base, it, TddfaBasis.TABLE) }
                val moves = refined?.let { r -> (0 until 478).map { hypot(r.x(it) - base.x(it), r.y(it) - base.y(it)) / eyes(base).third } }
                println("  3DDFA $m: ${if (moves == null) "FAILED" else "mean move %.4f, max %.4f eye distances".format(moves.average(), moves.max())}")
            }
            val lite = FaceStages.mediapipeLite(image, FaceStages.yunet(image, File(models, "yunet/yunet.onnx"))?.hint(), File(models, "mpint8/face_landmark_detector.onnx"))
            val liteErr = lite?.let { l -> (0 until 468).map { hypot(l.x(it) - base.x(it), l.y(it) - base.y(it)) }.average() / eyes(base).third }
            println("  MediaPipe Lite: ${if (lite == null) "FAILED" else "mean distance from V2 %.3f eye distances, irises %.3f".format(liteErr, hypot(lite.x(468) - base.x(468), lite.y(468) - base.y(468)) / eyes(base).third)}")
        }
    }
}
