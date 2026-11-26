package com.prism.core

import com.prism.launcher.aether.look.AetherStyles
import com.prism.launcher.aether.look.BodyMorph
import com.prism.launcher.aether.look.ScanBody
import com.prism.launcher.aether.look.ScanDraw
import java.io.File
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The lashes, liner, lid and blink are painted around the eye landmarks, so a style that reshapes her face must carry
 * those landmarks with the skin around her eyes. When it did not, every prebuilt style with a face shape painted its
 * lashes where her eyes used to be -- on the cheekbones.
 */
class AetherEyeAnchorTest {

    private val base: ScanBody by lazy {
        val file = listOf(
            File("../app/src/main/assets/3dmodels/aether_scan/Aether.pscan"),
            File("app/src/main/assets/3dmodels/aether_scan/Aether.pscan"),
        ).first { it.exists() }
        ScanBody.parse(file.readBytes())
    }

    /** The head vertices nearest [p] on the unshaped scan, and their inverse-distance weights. */
    private fun anchor(p: FloatArray, k: Int = 24): List<Pair<Int, Float>> {
        val near = (0 until base.vertexCount).filter { base.part(it) == ScanBody.HEAD }
            .map { v -> v to dist(p, base.positions, v) }
            .sortedBy { it.second }.take(k)
        val w = near.map { 1f / (it.second + 1e-4f) }
        val sum = w.sum()
        return near.mapIndexed { i, (v, _) -> v to w[i] / sum }
    }

    private fun dist(p: FloatArray, pos: FloatArray, v: Int): Float {
        val dx = p[0] - pos[3 * v]; val dy = p[1] - pos[3 * v + 1]; val dz = p[2] - pos[3 * v + 2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    @Test
    fun everyPrebuiltStyleKeepsItsEyeLandmarksOnItsEyes() {
        val anchors = listOf("eye_l", "eye_r").associateWith { name ->
            val lm = base.landmark(name)
            val a = anchor(lm)
            // The landmark's offset from the weighted skin point, so a perfect follower lands exactly on it.
            val skin = FloatArray(3).also { s -> a.forEach { (v, w) -> for (c in 0..2) s[c] += base.positions[3 * v + c] * w } }
            Triple(a, skin, FloatArray(3) { lm[it] - skin[it] })
        }
        val iod = ScanDraw.faceFrame(base)[12]
        val report = ArrayList<String>()
        var worst = 0f
        // Every fourth style: all themes and face archetypes, at a quarter of the morphing time (all 288 measured
        // 0.001 interocular at worst when this was written).
        for (style in AetherStyles.all.filterIndexed { i, _ -> i % 4 == 0 }) {
            val scan = BodyMorph.apply(base, style.look.body)
            for ((name, t) in anchors) {
                val (a, _, off) = t
                val moved = FloatArray(3).also { s -> a.forEach { (v, w) -> for (c in 0..2) s[c] += scan.positions[3 * v + c] * w } }
                val expect = FloatArray(3) { moved[it] + off[it] }
                val lm = scan.landmark(name)
                val drift = sqrt((0..2).map { (lm[it] - expect[it]) * (lm[it] - expect[it]) }.sum()) / iod
                worst = maxOf(worst, drift)
                if (drift > 0.03f) report += "${style.id} ${style.name} $name drift ${"%.3f".format(drift)} iod"
            }
        }
        println("worst eye-landmark drift: ${"%.3f".format(worst)} iod")
        report.take(40).forEach(::println)
        assertTrue(report.isEmpty(), "${report.size} eye landmarks left behind by their style's face shape")
    }
}
