package com.prism.core

import com.prism.core.json.JSONObject
import com.prism.launcher.podcasts.ScriptLine
import com.prism.launcher.podcasts.portrait.FaceMesh
import com.prism.launcher.podcasts.portrait.FeatureSheet
import com.prism.launcher.podcasts.portrait.LipSync
import com.prism.launcher.podcasts.portrait.Performance
import com.prism.launcher.podcasts.portrait.PortraitRaster
import com.prism.launcher.podcasts.portrait.PortraitRig
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A real episode's opening words, rendered every 60 ms on a real face (PRISM_EPISODE + PRISM_PORTRAITS). */
class LipSyncProbeTest {
    @Test
    fun `the mouth follows the words`() {
        val dir = System.getenv("PRISM_EPISODE")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val faces = System.getenv("PRISM_PORTRAITS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val wav = dir.listFiles()!!.first { it.extension == "wav" }
        val json = JSONObject(dir.listFiles()!!.first { it.extension == "json" }.readText())
        val arr = json.getJSONArray("lines")
        val lines = (0 until arr.length()).map { ScriptLine.from(arr.getJSONObject(it)) }
        val track = LipSync.build(wav, lines)
        assertTrue(track.frames > 100)
        val image = assertNotNull(PrismPlatform.images.decode(File(faces, "Lily.png"), 768))
        val lm = assertNotNull(FaceMesh.detect(image, model = File(faces, "face_landmarks.onnx")))
        val rig = PortraitRig(image.width, image.height, lm, PortraitRig.mouthOpenAtRest(lm))
        val sheet = FeatureSheet.build(FeatureSheet.measure(image, lm, false), image, lm)
        val start = lines.first().startMs
        val n = 24
        val cw = 160; val ch = 112
        val strip = IntArray(cw * 8 * ch * 3)
        val mw = kotlin.math.hypot(lm.x(291) - lm.x(61), lm.y(291) - lm.y(61))
        val cx = (lm.x(61) + lm.x(291)) / 2; val cy = (lm.y(13) + lm.y(14)) / 2 + mw * 0.15f; val span = mw * 2.0f
        for (k in 0 until n) {
            val ms = start + k * 60L
            val e = Performance.expression(track, ms, true, 1)
            println("FRAME ${ms}ms jaw ${"%.2f".format(e.jaw)} round ${"%.2f".format(e.round)} stretch ${"%.2f".format(e.stretch)} press ${"%.2f".format(e.press)} tongueUp ${"%.2f".format(e.tongueUp)} tuck ${"%.2f".format(e.tuck)}")
            val frame = PortraitRaster.render(rig.frame(e, sheet), listOf(image, sheet.image), image.width, image.height)
            for (y in 0 until ch) for (x in 0 until cw) {
                val sx = cx - span / 2 + x * span / cw; val sy = cy - span * ch / cw / 2 + y * span / cw
                strip[((k / 8) * ch + y) * cw * 8 + (k % 8) * cw + x] = frame.pixel(sx.toInt().coerceIn(0, image.width - 1), sy.toInt().coerceIn(0, image.height - 1))
            }
        }
        PrismPlatform.images.encodePng(PrismImage(cw * 8, ch * 3, strip), File(faces, "lipsync_strip.png"))
    }
}
