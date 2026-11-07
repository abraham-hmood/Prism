package com.prism.launcher.podcasts.portrait

import com.prism.core.PrismImage
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Draws a frame's meshes in software: textured triangles, bilinear, alpha-blended. The phone and the
 * desktop draw the same meshes on the GPU; this is for still frames (thumbnails, tests, previews).
 */
object PortraitRaster {

    fun render(meshes: List<DrawMesh>, textures: List<PrismImage>, width: Int, height: Int, background: Int = 0xFF1C1C20.toInt()): PrismImage {
        val out = IntArray(width * height) { background }
        for (m in meshes) {
            val tex = textures.getOrNull(m.texture) ?: continue
            for (t in m.indices.indices step 3) {
                val a = m.indices[t]; val b = m.indices[t + 1]; val c = m.indices[t + 2]
                triangle(out, width, height, tex, m.alpha,
                    m.positions[a * 2], m.positions[a * 2 + 1], m.texCoords[a * 2], m.texCoords[a * 2 + 1],
                    m.positions[b * 2], m.positions[b * 2 + 1], m.texCoords[b * 2], m.texCoords[b * 2 + 1],
                    m.positions[c * 2], m.positions[c * 2 + 1], m.texCoords[c * 2], m.texCoords[c * 2 + 1])
            }
        }
        return PrismImage(width, height, out)
    }

    private fun triangle(
        out: IntArray, w: Int, h: Int, tex: PrismImage, alpha: Float,
        x0: Float, y0: Float, u0: Float, v0: Float, x1: Float, y1: Float, u1: Float, v1: Float, x2: Float, y2: Float, u2: Float, v2: Float,
    ) {
        val area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if (kotlin.math.abs(area) < 1e-6f) return
        val minX = max(0, floor(min(x0, min(x1, x2))).toInt()); val maxX = min(w - 1, ceil(max(x0, max(x1, x2))).toInt())
        val minY = max(0, floor(min(y0, min(y1, y2))).toInt()); val maxY = min(h - 1, ceil(max(y0, max(y1, y2))).toInt())
        for (y in minY..maxY) for (x in minX..maxX) {
            val px = x + 0.5f; val py = y + 0.5f
            val l0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area
            val l1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area
            val l2 = 1 - l0 - l1
            if (l0 < -1e-4f || l1 < -1e-4f || l2 < -1e-4f) continue
            val s = tex.sample(l0 * u0 + l1 * u1 + l2 * u2, l0 * v0 + l1 * v1 + l2 * v2)
            val a = ((s ushr 24) / 255f) * alpha
            if (a <= 0f) continue
            val i = y * w + x
            if (a >= 0.999f) { out[i] = s or (0xFF shl 24); continue }
            val d = out[i]
            fun ch(sh: Int) = ((((s shr sh) and 0xFF) * a + ((d shr sh) and 0xFF) * (1 - a)) + 0.5f).toInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }
}
