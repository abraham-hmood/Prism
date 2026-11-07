package com.prism.launcher.podcasts.portrait

import com.prism.core.PrismImage
import com.prism.launcher.podcasts.portrait.FaceMesh as M
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The parts of a face a still portrait does not show -- the inside of the mouth, a closing lid's lash
 * line and crease, the white of the eye behind an iris -- painted to match THIS portrait.
 *
 * Everything is measured from the picture first: the lips' colour (the tongue and gums are the same
 * tissue family, a little lighter and less saturated), the whites of the eyes (teeth reflect the same
 * light, so their colour and brightness follow the sclera, warmed towards ivory), the skin, which side
 * the light comes from, and how much grain the photograph has -- an illustration gets clean fills, a
 * photo gets its own noise, so nothing looks pasted on. A smile that already shows teeth gives its own
 * teeth colour. When an image model has drawn this face's open mouth, [interior] is that drawing.
 */
class FeatureSheet(val image: PrismImage) {
    /** Rectangles in [image]: left, top, right, bottom. */
    val interior = floatArrayOf(0f, 0f, 512f, 320f)
    /** Rows above this are the upper teeth (on a clear background); below, what rides on the jaw. */
    val interiorSplit = 120f
    val tongueTip = floatArrayOf(0f, 320f, 256f, 448f)
    val lash = floatArrayOf(256f, 320f, 512f, 352f)
    val sclera = floatArrayOf(256f, 352f, 384f, 480f)
    /** Each eye's own upper-lid skin, for the lid that comes down in a blink. */
    val lidA = floatArrayOf(384f, 352f, 512f, 432f)
    val lidB = floatArrayOf(384f, 432f, 512f, 512f)

    /** What was measured, for the logs and tests. */
    data class Look(val lip: Rgb, val skin: Rgb, val sclera: Rgb, val teeth: Rgb, val tongue: Rgb, val gum: Rgb, val grain: Float, val lightFromLeft: Float, val flat: Boolean, val lash: Rgb = Rgb(0.12f, 0.09f, 0.08f))

    companion object {
        const val SIZE = 512

        fun measure(portrait: PrismImage, lm: M.Landmarks, realTeeth: Boolean): Look {
            fun ring(upper: IntArray, lower: IntArray): FloatArray {
                val idx = upper.toList() + lower.reversed().drop(1).dropLast(1)
                return FloatArray(idx.size * 2) { k -> if (k % 2 == 0) lm.x(idx[k / 2]) else lm.y(idx[k / 2]) }
            }
            val outer = ring(M.LIPS_OUTER_UPPER, M.LIPS_OUTER_LOWER)
            val inner = ring(M.LIPS_INNER_UPPER, M.LIPS_INNER_LOWER)
            fun samples(poly: FloatArray, keep: (Float, Float) -> Boolean): List<Rgb> {
                var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                for (k in poly.indices step 2) { x0 = min(x0, poly[k]); x1 = max(x1, poly[k]); y0 = min(y0, poly[k + 1]); y1 = max(y1, poly[k + 1]) }
                val out = ArrayList<Rgb>()
                val step = max(1f, (x1 - x0) / 40f)
                var y = y0
                while (y <= y1) { var x = x0; while (x <= x1) { if (inside(poly, x, y) && keep(x, y)) out += Rgb.of(portrait.sample(x, y)); x += step }; y += step }
                return out
            }
            fun average(list: List<Rgb>, fallback: Rgb) = if (list.isEmpty()) fallback else
                Rgb(list.map { it.r }.average().toFloat(), list.map { it.g }.average().toFloat(), list.map { it.b }.average().toFloat())
            fun patch(i: Int, r: Float): List<Rgb> {
                val out = ArrayList<Rgb>()
                var y = -r; while (y <= r) { var x = -r; while (x <= r) { out += Rgb.of(portrait.sample(lm.x(i) + x, lm.y(i) + y)); x += r / 3 }; y += r / 3 }
                return out
            }
            val mouthW = dist(lm.x(61), lm.y(61), lm.x(291), lm.y(291))
            val lip = average(samples(outer) { x, y -> !inside(inner, x, y) }, Rgb(0.75f, 0.42f, 0.42f))
            val leftCheek = patch(205, mouthW * 0.08f); val rightCheek = patch(425, mouthW * 0.08f)
            val skin = average(leftCheek + rightCheek, Rgb(0.85f, 0.68f, 0.58f))
            val eyes = samples(ring(M.EYE_A_UPPER, M.EYE_A_LOWER)) { x, y -> irisAway(lm, M.IRIS_A, x, y) } +
                samples(ring(M.EYE_B_UPPER, M.EYE_B_LOWER)) { x, y -> irisAway(lm, M.IRIS_B, x, y) }
            // The brightest sixth of the eye: the sclera in the light, not the lids and lashes around it.
            val bright = eyes.sortedByDescending { it.luma }.take(max(1, eyes.size / 6))
            val sclera = average(bright, Rgb(0.88f, 0.86f, 0.84f))
            val shown = if (realTeeth) samples(inner) { _, _ -> true }.sortedByDescending { it.luma }.let { it.take(max(1, it.size / 3)) } else emptyList()
            val teeth = if (shown.isNotEmpty()) average(shown, sclera) else {
                // Teeth are a little warmer than the whites of the eyes in the same light, and never
                // darker than the skin around the mouth: enamel reflects as much light as skin does.
                val hs = sclera.hsl()
                val floor = (leftCheek + rightCheek).map { c -> c.luma }.average().toFloat() * 1.04f
                Rgb.hsl(0.1f, hs[1].coerceIn(0.1f, 0.2f), maxOf(hs[2], floor, 0.8f).coerceIn(0.6f, 0.9f))
            }
            val h = lip.hsl()
            val tongue = Rgb.hsl(h[0], (h[1] * 0.75f).coerceIn(0.2f, 0.6f), (h[2] + 0.07f).coerceIn(0.45f, 0.72f))
            val gum = Rgb.hsl(h[0], (h[1] * 0.6f).coerceIn(0.25f, 0.55f), (h[2] + 0.12f).coerceIn(0.55f, 0.8f))
            // Grain: how much a cheek patch differs from its own blur.
            val noise = (leftCheek + rightCheek).let { list ->
                val m = list.map { it.luma }.average()
                sqrt(list.map { (it.luma - m) * (it.luma - m) }.average()).toFloat()
            }
            val light = (average(leftCheek, skin).luma - average(rightCheek, skin).luma) * 4f
            val lashes = (M.EYE_A_UPPER + M.EYE_B_UPPER).flatMap { i -> listOf(0f, -1.5f, -3f).map { d -> Rgb.of(portrait.sample(lm.x(i), lm.y(i) + d)) } }
                .sortedBy { it.luma }.take(6)
            return Look(lip, skin, sclera, teeth, tongue, gum, noise.coerceIn(0f, 0.06f), light.coerceIn(-1f, 1f), noise < 0.008f, average(lashes, Rgb(0.12f, 0.09f, 0.08f)))
        }

        private fun mean(list: List<Rgb>, fallback: Rgb) = if (list.isEmpty()) fallback else
            Rgb(list.map { it.r }.average().toFloat(), list.map { it.g }.average().toFloat(), list.map { it.b }.average().toFloat())

        private fun irisAway(lm: M.Landmarks, iris: Int, x: Float, y: Float): Boolean {
            if (lm.count < 478) return true
            val r = dist(lm.x(iris + 1), lm.y(iris + 1), lm.x(iris), lm.y(iris)) * 1.15f
            return dist(x, y, lm.x(iris), lm.y(iris)) > r
        }

        /** Paints the sheet; [generatedInterior] (an image model's open mouth) replaces the painted one. */
        fun build(look: Look, portrait: PrismImage? = null, lm: M.Landmarks? = null, generatedInterior: PrismImage? = null, seed: Long = 7L,
                  closedEyes: PrismImage? = null): FeatureSheet {
            val px = IntArray(SIZE * SIZE)
            val rng = java.util.Random(seed)
            fun put(x: Int, y: Int, c: Rgb, a: Float = 1f) {
                if (x !in 0 until SIZE || y !in 0 until SIZE) return
                val grain = if (look.flat) 0f else (rng.nextGaussian() * look.grain).toFloat()
                val g = Rgb((c.r + grain).coerceIn(0f, 1f), (c.g + grain).coerceIn(0f, 1f), (c.b + grain).coerceIn(0f, 1f))
                val o = px[y * SIZE + x]
                if (a >= 0.999f || (o ushr 24) == 0) { px[y * SIZE + x] = g.argb(if ((o ushr 24) == 0) a else 1f); return }
                val old = Rgb.of(o)
                px[y * SIZE + x] = old.mix(g, a).argb(1f)
            }
            // ── The mouth's interior: cavity, tongue, lower teeth, upper teeth ──
            if (generatedInterior != null) {
                // The model's drawing, but the painted layout's transparency: above the upper teeth stays clear.
                val painted = build(look).image
                for (y in 0 until 320) for (x in 0 until 512) {
                    val alpha = painted.pixels[y * SIZE + x] ushr 24
                    px[y * SIZE + x] = (generatedInterior.sample(x * generatedInterior.width / 512f, y * generatedInterior.height / 320f) and 0x00FFFFFF) or (alpha shl 24)
                }
            } else {
                // Below the split: the mouth's dark cavity, the tongue resting low, the lower teeth on top.
                val dark = look.lip.scale(0.2f)
                for (y in 120 until 320) for (x in 0 until 512) {
                    val dx = (x - 256) / 256f; val dy = (y - 205) / 150f
                    val r = sqrt(dx * dx + dy * dy)
                    put(x, y, dark.mix(look.lip.scale(0.42f), (r * 0.85f).coerceIn(0f, 1f)))
                }
                paintTongue(::put, look, 256f, 205f, 190f, 78f)
                paintTeeth(::put, look, top = 168f, height = 58f, span = 300f, count = 8, upper = false)
                // Above it, on a clear background: the upper teeth, gums above them under the lip.
                for (y in 0 until 12) for (x in 40 until 472) put(x, y, look.gum.scale(0.9f + y * 0.01f))
                paintTeeth(::put, look, top = -4f, height = 118f, span = 430f, count = 10, upper = true)
            }
            // ── The tongue tip, for "t", "l", "th" ──
            for (y in 320 until 448) for (x in 0 until 256) {
                val dx = (x - 128) / 110f; val dy = (y - 448) / 120f
                val r = dx * dx + dy * dy
                if (r < 1f) put(x, y, look.tongue.scale(0.85f + 0.25f * (1 - r)), smooth((1 - r) / 0.08f))
            }
            // ── The lash line: dark, with the comb of lashes along it ──
            for (y in 320 until 352) for (x in 256 until 512) {
                val v = (y - 320) / 32f
                val root = smooth(1f - abs(v - 0.3f) / 0.22f)
                val fringe = if (v > 0.3f) (0.5f + 0.5f * kotlin.math.sin(x * 0.9f + v * 6f)).let { it * it } * smooth(1f - (v - 0.3f) / 0.6f) else 0f
                put(x, y, look.lash, maxOf(root, fringe * 0.7f))
            }
            // ── The sclera, with the shadow the upper lid casts across its top ──
            for (y in 352 until 480) for (x in 256 until 384) {
                val dx = (x - 320) / 64f; val dy = (y - 416) / 64f
                val r = sqrt(dx * dx + dy * dy)
                if (r <= 1f) put(x, y, look.sclera.scale(0.98f - 0.18f * smooth((-dy - 0.2f) / 0.8f) - 0.06f * r))
            }
            // ── Each upper lid's own skin, for the lid that closes over the eye ──
            if (portrait != null && lm != null) {
                for ((cell, lid) in listOf(intArrayOf(384, 352, 512, 432) to (M.EYE_A_UPPER to M.EYE_A_LOWER), intArrayOf(384, 432, 512, 512) to (M.EYE_B_UPPER to M.EYE_B_LOWER))) {
                    val (upper, lower) = lid
                    val eyeH = (1 until upper.size - 1).maxOf { k -> lm.y(lower[k]) - lm.y(upper[k]) }.coerceAtLeast(2f)
                    val cw = cell[2] - cell[0]; val chh = cell[3] - cell[1]
                    fun lidPoint(u: Float): Pair<Float, Float> {
                        val f = u * (upper.size - 1); val k = f.toInt().coerceAtMost(upper.size - 2); val t = f - k
                        return (lm.x(upper[k]) + (lm.x(upper[k + 1]) - lm.x(upper[k])) * t) to (lm.y(upper[k]) + (lm.y(upper[k + 1]) - lm.y(upper[k])) * t)
                    }
                    // The colour a closed lid has: the skin just above the lashes, where the lid shows when open.
                    val visible = (1..9).flatMap { s -> val (x0, y0) = lidPoint(s / 10f); listOf(0.32f, 0.42f, 0.52f).map { d -> Rgb.of(portrait.sample(x0, y0 - eyeH * d)) } }
                    val band = (1..9).flatMap { s -> val (x0, y0) = lidPoint(s / 10f); listOf(0.5f, 0.75f, 1.0f).map { d -> Rgb.of(portrait.sample(x0, y0 - eyeH * d)) } }
                    val target = mean(visible, look.skin); val bandMean = mean(band, look.skin)
                    if (closedEyes != null) {
                        // A NEURAL RENDER OF THE CLOSED EYE (LivePortrait): the lid as it really looks shut,
                        // from the fold above the lashes down to where the lids meet.
                        for (yy in 0 until chh) for (xx in 0 until cw) {
                            val u = xx / (cw - 1f); val v = yy / (chh - 1f)
                            val f = u * (upper.size - 1); val k = f.toInt().coerceAtMost(upper.size - 2); val t = f - k
                            val lx = lm.x(upper[k]) + (lm.x(upper[k + 1]) - lm.x(upper[k])) * t
                            val ly = lm.y(upper[k]) + (lm.y(upper[k + 1]) - lm.y(upper[k])) * t
                            val ly2 = lm.y(lower[k]) + (lm.y(lower[k + 1]) - lm.y(lower[k])) * t
                            val y = (ly - eyeH * 0.5f) + v * ((ly2 - eyeH * 0.15f) - (ly - eyeH * 0.5f))
                            put(cell[0] + xx, cell[1] + yy, Rgb.of(closedEyes.sample(lx, y)), smooth(v / 0.2f))
                        }
                        continue
                    }
                    for (yy in 0 until chh) for (xx in 0 until cw) {
                        val u = xx / (cw - 1f); val v = yy / (chh - 1f)
                        val f = u * (upper.size - 1); val k = f.toInt().coerceAtMost(upper.size - 2); val t = f - k
                        val lx = lm.x(upper[k]) + (lm.x(upper[k + 1]) - lm.x(upper[k])) * t
                        val ly = lm.y(upper[k]) + (lm.y(upper[k + 1]) - lm.y(upper[k])) * t
                        // The skin of the lid's fold, between the lash line and the brow.
                        val raw = Rgb.of(portrait.sample(lx, ly - eyeH * (1.0f - 0.5f * v)))
                        // Its fine texture, at the visible lid's colour.
                        val src = Rgb(raw.r - bandMean.r + target.r, raw.g - bandMean.g + target.g, raw.b - bandMean.b + target.b)
                        // A lid is a curved surface: lit across its middle, darker towards the edge and corners.
                        val shade = 1.02f - 0.16f * v * v - 0.12f * (2 * u - 1) * (2 * u - 1)
                        // Only the top fades -- the part above the lash line; over the eye it is solid.
                        val a = smooth(v / 0.2f)
                        put(cell[0] + xx, cell[1] + yy, src.scale(shade), a)
                    }
                }
            }
            return FeatureSheet(PrismImage(SIZE, SIZE, px))
        }

        private fun paintTongue(put: (Int, Int, Rgb, Float) -> Unit, look: Look, cx: Float, cy: Float, rx: Float, ry: Float) {
            for (y in (cy - ry).toInt()..(cy + ry).toInt()) for (x in (cx - rx).toInt()..(cx + rx).toInt()) {
                val dx = (x - cx) / rx; val dy = (y - cy) / ry
                val r = dx * dx + dy * dy
                if (r > 1f) continue
                // Lit on its upper surface, shadowed at the back and sides; a shallow groove down the middle.
                val shade = 0.62f + 0.38f * smooth((dy + 1f) / 1.2f).let { 1 - it * 0.5f } - 0.25f * r - 0.12f * exp(-(dx * dx) / 0.004f)
                val gloss = 0.08f * exp(-((dx + 0.25f) * (dx + 0.25f) + (dy + 0.55f) * (dy + 0.55f)) / 0.03f)
                put(x, y, look.tongue.scale(shade).mix(Rgb(1f, 1f, 1f), gloss), smooth((1 - r) / 0.06f))
            }
        }

        /**
         * A row of teeth, front teeth widest. Each tooth is rounded at its biting edge, a little
         * translucent there, shaded into the mouth at the sides and darker in the gaps between.
         */
        private fun paintTeeth(put: (Int, Int, Rgb, Float) -> Unit, look: Look, top: Float, height: Float, span: Float, count: Int, upper: Boolean) {
            val widths = (0 until count).map { k -> val c = abs(k - (count - 1) / 2f) / (count / 2f); 1f - 0.45f * c * c }
            val total = widths.sum()
            var x = 256 - span / 2
            for (k in 0 until count) {
                val w = widths[k] / total * span
                val side = abs((x + w / 2) - 256) / (span / 2)
                val h = height * (1f - 0.22f * side * side)
                // The biting edges curve up towards the sides (the smile arc), and the side teeth sit deeper.
                val edgeY = if (upper) top + h - side * side * 14f else top + side * side * 10f
                val depth = 1f - 0.22f * side - (if (upper) 0f else 0.1f)
                val lit = 1f + 0.06f * look.lightFromLeft * (if (x < 256) 1 else -1)
                for (yy in (if (upper) top.toInt() else edgeY.toInt())..(if (upper) edgeY.toInt() else (top + h).toInt())) for (xx in x.toInt() until (x + w).toInt()) {
                    val u = (xx - x) / w
                    val fromEdge = if (upper) (edgeY - yy) / h else (yy - edgeY) / h
                    val corner = 1f - smooth((abs(u - 0.5f) * 2f - 0.75f) / 0.25f) * smooth(1f - fromEdge / 0.12f)
                    if (corner <= 0f) continue
                    val gap = smooth((abs(u - 0.5f) * 2f - 0.93f) / 0.07f)
                    val translucent = smooth(1f - fromEdge / 0.1f) * 0.18f
                    val sheen = 0.06f * exp(-((u - 0.4f) * (u - 0.4f)) / 0.02f) * (1f - side)
                    val own = 1f + ((k * 7919) % 11 - 5) * 0.006f
                    val gumShade = 1f - 0.12f * smooth((fromEdge - 0.75f) / 0.25f)
                    val c = look.teeth.scale(depth * lit * own * gumShade * (1f - 0.14f * gap) + sheen).mix(Rgb(0.62f, 0.66f, 0.72f).scale(look.teeth.luma), translucent)
                    put(xx, yy, c, corner)
                }
                x += w
            }
        }
    }
}

/** Places the mouth's interior behind the lips for an expression. */
internal object MouthInterior {
    /** Rows below the split at which the painted lower teeth begin. */
    const val LOWER_TIPS_ROW = 48f

    fun meshes(rig: PortraitRig, e: Expression, pos: FloatArray, still: FloatArray, sheet: FeatureSheet): List<DrawMesh> {
        val lm = rig.landmarks()
        val ring = rig.innerRing(pos)
        val area = polygonArea(ring)
        val w = rig.width0
        if (!rig.realTeeth && area < w * w * 0.004f) return emptyList()
        val out = ArrayList<DrawMesh>()
        // The arch spans corner to corner of the inner lips, a little wider (its ends are under the cheeks).
        val ax = still[78 * 2]; val ay = still[78 * 2 + 1]; val bx = still[308 * 2]; val by = still[308 * 2 + 1]
        val arch = dist(ax, ay, bx, by) * 1.08f
        val scale = arch / (sheet.interior[2] - sheet.interior[0])
        val midX = (ax + bx) / 2
        // The upper teeth hang from under the upper lip: crowns about a fifth of the mouth's width
        // tall, of which a relaxed open mouth shows only the bottom edge.
        // Rounded lips push forward and the teeth sit deep behind them, barely showing.
        val upperTop = still[13 * 2 + 1] - w * (0.14f + 0.08f * e.round)
        val incisal = upperTop + 114f * scale
        // The lower teeth sit just behind and above the upper edges (the overbite) and ride on the jaw.
        val dropY = pos[14 * 2 + 1] - still[14 * 2 + 1] - (pos[13 * 2 + 1] - still[13 * 2 + 1]).coerceAtMost(0f)
        val dropX = pos[14 * 2] - still[14 * 2]
        val split = sheet.interiorSplit
        // Lower teeth tips peek just above the lower lip's inner edge, a little behind the upper edges.
        val tipsY = minOf(incisal - w * 0.035f, still[14 * 2 + 1] - w * 0.04f) + w * 0.06f * e.round + dropY
        // The lower cell starts above the lower teeth (whose tips are 48 rows down it): seen from the
        // front, the back of the tongue rises above them.
        val lowerTop = tipsY - LOWER_TIPS_ROW * scale
        val lowerRect = floatArrayOf(sheet.interior[0], split, sheet.interior[2], sheet.interior[3])
        val upperRect = floatArrayOf(sheet.interior[0], sheet.interior[1], sheet.interior[2], split)
        val tongueTop = lowerTop + 10f * scale

        // A dark fill first, so no gap is ever empty.
        val bounds = bbox(ring, w * 0.08f)
        out += quad(1, bounds, floatArrayOf(12f, 128f, 60f, 140f))
        out += quad(1, floatArrayOf(midX - arch / 2 + dropX, lowerTop, midX + arch / 2 + dropX, lowerTop + (sheet.interior[3] - split) * scale), lowerRect)
        tongue(e, sheet, midX + dropX, incisal, tongueTop, arch, up = true)?.let { out += it }
        if (rig.realTeeth) {
            // The portrait's own teeth above the gap; the lower half rides the jaw.
            val r = rig.restInnerRing()
            val rb = bbox(r, 0f)
            val mid = rb[1] + (rb[3] - rb[1]) * 0.55f
            out += quad(0, floatArrayOf(rb[0] + dropX, mid + dropY, rb[2] + dropX, rb[3] + dropY), floatArrayOf(rb[0], mid, rb[2], rb[3]))
            out += quad(0, floatArrayOf(rb[0], rb[1], rb[2], mid), floatArrayOf(rb[0], rb[1], rb[2], mid))
        } else {
            out += quad(1, floatArrayOf(midX - arch / 2, upperTop, midX + arch / 2, upperTop + split * scale), upperRect)
        }
        tongue(e, sheet, midX + dropX, incisal, tongueTop, arch, up = false)?.let { out += it }
        return out
    }
    /** The tongue tip: up behind the top teeth ([up]), or forward between the teeth for "th". */
    private fun tongue(e: Expression, sheet: FeatureSheet, x: Float, teethEdge: Float, restTop: Float, arch: Float, up: Boolean): DrawMesh? {
        val amount = if (up) e.tongueUp else e.tongueOut
        if (amount < 0.05f) return null
        val tipW = arch * (if (up) 0.42f else 0.36f)
        val top = if (up) restTop + (teethEdge - restTop) * amount * 0.9f else teethEdge - tipW * 0.12f * amount
        val bottom = top + tipW * 0.55f
        return quad(1, floatArrayOf(x - tipW / 2, top, x + tipW / 2, bottom), sheet.tongueTip, if (up) 1f else amount)
    }

    private fun quad(texture: Int, r: FloatArray, t: FloatArray, alpha: Float = 1f) = DrawMesh(texture,
        floatArrayOf(r[0], r[1], r[2], r[1], r[2], r[3], r[0], r[3]),
        floatArrayOf(t[0], t[1], t[2], t[1], t[2], t[3], t[0], t[3]), intArrayOf(0, 1, 2, 0, 2, 3), alpha)

    private fun bbox(p: FloatArray, pad: Float): FloatArray {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (k in p.indices step 2) { x0 = min(x0, p[k]); x1 = max(x1, p[k]); y0 = min(y0, p[k + 1]); y1 = max(y1, p[k + 1]) }
        return floatArrayOf(x0 - pad, y0 - pad, x1 + pad, y1 + pad)
    }

    private fun polygonArea(p: FloatArray): Float {
        var a = 0f
        val n = p.size / 2
        for (i in 0 until n) { val j = (i + 1) % n; a += p[i * 2] * p[j * 2 + 1] - p[j * 2] * p[i * 2 + 1] }
        return abs(a) / 2
    }
}
