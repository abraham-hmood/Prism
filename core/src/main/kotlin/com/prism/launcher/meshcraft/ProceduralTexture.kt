package com.prism.launcher.meshcraft

import com.prism.core.PrismImage
import com.prism.launcher.assetcraft.GameMesh
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Procedural texture upscaling: a resample with real detail, not a resample with a blur.
 *
 * The pipeline is separable Catmull-Rom interpolation to the requested width and height, then a
 * detail pass built from three things the source itself supplies: its own high frequencies (the
 * difference between the cubic and the linear resample, re-added at the target scale), its luminance
 * gradient (relief is embossed along the gradient so edges stay crisp instead of smearing), and
 * seeded fBm grain that is stronger in flat areas and weaker across edges. No model is called,
 * nothing is downloaded, and the same source and seed always give the same sheet.
 *
 * ## Bands, not a sky-sized intermediate
 *
 * A 4096-square sheet is 67 MB of pixels. A naive separable resample needs a float buffer of four
 * times that for its horizontal pass, which is how a "4K upscale" turns into an out-of-memory crash
 * on a headset before it finishes. Rows are therefore processed in bands of [BAND] output rows: only
 * the source rows that band needs are interpolated horizontally, the vertical pass consumes them,
 * and the band is written straight into the result. Peak memory is the source plus the result.
 *
 * A mesh with no texture is not a failure: the albedo is synthesized from the mesh's own palette and
 * category, the way a procedural material would be authored, so the bench can showcase a complete
 * mesh + texture + shader result from an imported mesh alone.
 */
object ProceduralTexture {

    /** A 4K sheet is 64 MB of pixels; past that a phone or a headset is being asked for trouble. */
    const val MAX_DIMENSION = 4096

    private const val BAND = 64

    data class Result(
        val albedo: PrismImage,
        val normal: PrismImage,
        val summary: String,
        val synthesized: Boolean,
    )

    fun upscale(
        source: PrismImage?,
        target: TextureTarget,
        mesh: GameMesh?,
        seed: Long,
    ): Result {
        val width = target.width.coerceIn(1, MAX_DIMENSION)
        val height = target.height.coerceIn(1, MAX_DIMENSION)
        val capped = width != target.width || height != target.height
        val albedo = if (source == null) {
            forged(mesh, width, height, seed)
        } else {
            PrismImage(width, height, resample(source, width, height, target.detail.coerceIn(0f, 1f), seed))
        }
        val normalSide = min(1024, max(width, height))
        val normal = normalMap(albedo, normalSide, normalSide)
        val summary = buildString {
            append(if (source == null) "Authored " else "Upscaled ")
            append("$width x $height")
            if (source != null) append(" from ${source.width} x ${source.height}")
            append(" · ${normal.width} x ${normal.height} normal map")
            append(" · procedural, no model")
            if (capped) append(" · capped at $MAX_DIMENSION px")
            if (source == null) append(" · no texture was defined, so one was authored from the mesh")
        }
        return Result(albedo, normal, summary, source == null)
    }

    // ── Resampling ──────────────────────────────────────────────────────────────────────────────

    private fun resample(
        source: PrismImage,
        width: Int,
        height: Int,
        amount: Float,
        seed: Long,
    ): IntArray {
        val srcW = source.width
        val srcH = source.height
        val scaleX = srcW.toFloat() / width.toFloat()
        val scaleY = srcH.toFloat() / height.toFloat()
        val out = IntArray(width * height)
        val grain = 0.035f * amount
        var hash = seed * 6364136223846793005L + 1442695040888963407L

        fun channelAt(index: Int, channel: Int): Float {
            val pixel = source.pixels[index]
            return when (channel) {
                0 -> ((pixel ushr 24) and 0xFF).toFloat()
                1 -> ((pixel ushr 16) and 0xFF).toFloat()
                2 -> ((pixel ushr 8) and 0xFF).toFloat()
                else -> (pixel and 0xFF).toFloat()
            }
        }

        /** One source row, interpolated horizontally at the target's pixel centres. */
        fun horizontalRow(srcRow: Int, destination: FloatArray, offset: Int) {
            val row = srcRow.coerceIn(0, srcH - 1) * srcW
            for (x in 0 until width) {
                val sx = (x + 0.5f) * scaleX - 0.5f
                val x0 = floor(sx).toInt()
                val t = sx - x0
                val i0 = row + (x0 - 1).coerceIn(0, srcW - 1)
                val i1 = row + x0.coerceIn(0, srcW - 1)
                val i2 = row + (x0 + 1).coerceIn(0, srcW - 1)
                val i3 = row + (x0 + 2).coerceIn(0, srcW - 1)
                for (channel in 0 until 4) {
                    val p0 = channelAt(i0, channel)
                    val p1 = channelAt(i1, channel)
                    val p2 = channelAt(i2, channel)
                    val p3 = channelAt(i3, channel)
                    destination[offset + x * 4 + channel] = cubic(p0, p1, p2, p3, t)
                }
            }
        }

        var yStart = 0
        while (yStart < height) {
            val yEnd = min(height, yStart + BAND)
            val bandRows = yEnd - yStart

            // Source rows this band's vertical pass reads, with a row of margin on each side.
            val firstSource = floor((yStart - 1 + 0.5f) * scaleY - 0.5f).toInt()
            val lastSource = floor((yEnd + 0.5f) * scaleY - 0.5f).toInt() + 2
            val rowCount = (lastSource - firstSource + 1).coerceAtLeast(1)
            val horizontal = FloatArray(rowCount * width * 4)
            var sourceRow = 0
            while (sourceRow < rowCount) {
                horizontalRow(firstSource + sourceRow, horizontal, sourceRow * width * 4)
                sourceRow++
            }

            // The vertical pass for this band, plus one output row above and below so the detail
            // pass has neighbours to measure a gradient against.
            val cubicRows = IntArray((bandRows + 2) * width)
            var localRow = -1
            while (localRow <= bandRows) {
                val sy = (yStart + localRow + 0.5f) * scaleY - 0.5f
                val y0 = floor(sy).toInt()
                val t = sy - y0
                val r0 = (y0 - firstSource).coerceIn(0, rowCount - 1) * width * 4
                val r1 = (y0 + 1 - firstSource).coerceIn(0, rowCount - 1) * width * 4
                val r2 = (y0 + 2 - firstSource).coerceIn(0, rowCount - 1) * width * 4
                val r3 = (y0 + 3 - firstSource).coerceIn(0, rowCount - 1) * width * 4
                val destination = (localRow + 1) * width
                for (x in 0 until width) {
                    val offset = x * 4
                    var a = 0
                    var r = 0
                    var g = 0
                    var b = 0
                    for (channel in 0 until 4) {
                        val value = cubic(
                            horizontal[r0 + offset + channel],
                            horizontal[r1 + offset + channel],
                            horizontal[r2 + offset + channel],
                            horizontal[r3 + offset + channel],
                            t,
                        )
                        when (channel) {
                            0 -> a = value.toInt()
                            1 -> r = value.toInt()
                            2 -> g = value.toInt()
                            else -> b = value.toInt()
                        }
                    }
                    cubicRows[destination + x] = pack(a, r, g, b)
                }
                localRow++
            }

            for (row in 0 until bandRows) {
                val y = yStart + row
                val local = row + 1
                for (x in 0 until width) {
                    val index = y * width + x
                    val centre = cubicRows[local * width + x]
                    val left = cubicRows[local * width + (x - 1).coerceIn(0, width - 1)]
                    val right = cubicRows[local * width + (x + 1).coerceIn(0, width - 1)]
                    val up = cubicRows[(local - 1) * width + x]
                    val down = cubicRows[(local + 1) * width + x]
                    val gx = luminance(right) - luminance(left)
                    val gy = luminance(down) - luminance(up)
                    val relief = (abs(gx) + abs(gy)) * 0.55f * amount
                    val busy = (abs(gx) + abs(gy)).coerceIn(0f, 0.4f) / 0.4f
                    hash = hash xor (hash ushr 33)
                    hash *= 6364136223846793005L
                    hash = hash xor (hash ushr 29)
                    val noise = ((hash and 0xFFFF).toFloat() / 0xFFFF.toFloat() - 0.5f) *
                        2f * grain * (1f - busy * 0.7f)
                    val lift = 1f + noise + relief * 0.5f
                    // The high-pass is the cubic minus a linear sample of the same point: the
                    // detail the cheap resample would have thrown away, put back.
                    val linear = bilinear(source, x, y, width, height)
                    fun channel(shift: Int): Int {
                        val high = (((centre ushr shift) and 0xFF) - ((linear ushr shift) and 0xFF)).toFloat()
                        val value = ((centre ushr shift) and 0xFF) + high * amount * 1.4f
                        return (value * lift).toInt().coerceIn(0, 255)
                    }
                    out[index] = pack(255, channel(16), channel(8), channel(0))
                }
            }
            yStart = yEnd
        }
        return out
    }

    private fun cubic(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        // Catmull-Rom: the tangent at each sample comes from its neighbours.
        val a = -0.5f * p0 + 1.5f * p1 - 1.5f * p2 + 0.5f * p3
        val b = p0 - 2.5f * p1 + 2f * p2 - 0.5f * p3
        val c = -0.5f * p0 + 0.5f * p2
        return ((a * t + b) * t + c) * t + p1
    }

    private fun bilinear(source: PrismImage, x: Int, y: Int, width: Int, height: Int): Int {
        val sxScale = source.width.toFloat() / width.toFloat()
        val syScale = source.height.toFloat() / height.toFloat()
        val sx = ((x + 0.5f) * sxScale - 0.5f).coerceIn(0f, source.width - 1f)
        val sy = ((y + 0.5f) * syScale - 0.5f).coerceIn(0f, source.height - 1f)
        val x0 = floor(sx).toInt()
        val y0 = floor(sy).toInt()
        val x1 = min(x0 + 1, source.width - 1)
        val y1 = min(y0 + 1, source.height - 1)
        val fx = sx - x0
        val fy = sy - y0
        val a = source.pixels[y0 * source.width + x0]
        val b = source.pixels[y0 * source.width + x1]
        val c = source.pixels[y1 * source.width + x0]
        val d = source.pixels[y1 * source.width + x1]
        fun mix(shift: Int): Int {
            val top = ((a ushr shift) and 0xFF) * (1 - fx) + ((b ushr shift) and 0xFF) * fx
            val bottom = ((c ushr shift) and 0xFF) * (1 - fx) + ((d ushr shift) and 0xFF) * fx
            return (top * (1 - fy) + bottom * fy).toInt().coerceIn(0, 255)
        }
        return pack(255, mix(16), mix(8), mix(0))
    }

    private fun luminance(pixel: Int): Float {
        val r = ((pixel ushr 16) and 0xFF) / 255f
        val g = ((pixel ushr 8) and 0xFF) / 255f
        val b = (pixel and 0xFF) / 255f
        return r * 0.2126f + g * 0.7152f + b * 0.0722f
    }

    // ── Authored sheets ─────────────────────────────────────────────────────────────────────────

    /**
     * A material for a mesh that has no texture.
     *
     * The palette comes from the mesh's own face colours (averaged), and the pattern from its
     * category: masonry courses for buildings and props, cellular facets for crystals, mottled grain
     * for everything organic. That is the same language GameCraft's forge speaks, so a MeshCraft
     * result does not look like a different product from a GameCraft one.
     */
    fun forged(mesh: GameMesh?, width: Int, height: Int, seed: Long): PrismImage {
        val base = averageColour(mesh)
        val category = mesh?.category ?: "prop"
        val cells = when (category) {
            "building" -> 18f
            "crystal" -> 7f
            "terrain" -> 5f
            else -> 11f
        }
        val palette = floatArrayOf(
            ((base ushr 16) and 0xFF) / 255f,
            ((base ushr 8) and 0xFF) / 255f,
            (base and 0xFF) / 255f,
        )
        val pixels = IntArray(width * height)
        val phase = (seed and 0xFFFF).toInt()
        for (y in 0 until height) {
            val v = y.toFloat() / height
            for (x in 0 until width) {
                val u = x.toFloat() / width
                var tone = 0.82 + fbm(u * cells * 3f + phase, v * cells * 3f, seed, 5) * 0.26
                if (category == "building" || category == "prop") {
                    val course = floor(v * 20f)
                    val shifted = u * 12f + if (course.toInt() and 1 == 1) 0.5f else 0f
                    val seam = max(abs(shifted % 1f - 0.5f), abs(v * 20f % 1f - 0.5f))
                    if (seam > 0.86f) tone *= 0.7f
                } else if (category == "crystal") {
                    tone *= 0.8f + worley(u * cells, v * cells, seed) * 0.5f
                } else {
                    tone *= 0.92 + fbm(u * 40f, v * 40f, seed + 17, 2) * 0.12
                }
                fun channel(value: Float): Int = (value * tone * 255f).toInt().coerceIn(0, 255)
                pixels[y * width + x] =
                    pack(255, channel(palette[0]), channel(palette[1]), channel(palette[2]))
            }
        }
        return PrismImage(width, height, pixels)
    }

    private fun averageColour(mesh: GameMesh?): Int {
        if (mesh == null) return 0xFF9AA6B2.toInt()
        val colors = mesh.faceColors
        if (colors.isEmpty()) return mesh.color
        var r = 0L
        var g = 0L
        var b = 0L
        val step = max(1, colors.size / 512)
        var count = 0
        var index = 0
        while (index < colors.size) {
            val color = colors[index]
            r += (color ushr 16) and 0xFF
            g += (color ushr 8) and 0xFF
            b += color and 0xFF
            count++
            index += step
        }
        if (count == 0) return mesh.color
        return (0xFF shl 24) or ((r / count).toInt() shl 16) or
            ((g / count).toInt() shl 8) or (b / count).toInt()
    }

    // ── Normal map ──────────────────────────────────────────────────────────────────────────────

    /** Sobel gradients of the luminance, encoded as a tangent-space normal map. */
    fun normalMap(source: PrismImage, width: Int, height: Int): PrismImage {
        val small = if (source.width == width && source.height == height) source else source.scaledTo(width, height)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val up = if (y > 0) y - 1 else y
            val down = if (y < height - 1) y + 1 else y
            for (x in 0 until width) {
                val left = if (x > 0) x - 1 else x
                val right = if (x < width - 1) x + 1 else x
                val tl = luminance(small.pixels[up * width + left])
                val t = luminance(small.pixels[up * width + x])
                val tr = luminance(small.pixels[up * width + right])
                val l = luminance(small.pixels[y * width + left])
                val r = luminance(small.pixels[y * width + right])
                val bl = luminance(small.pixels[down * width + left])
                val b = luminance(small.pixels[down * width + x])
                val br = luminance(small.pixels[down * width + right])
                val dx = (tr + 2 * r + br) - (tl + 2 * l + bl)
                val dy = (bl + 2 * b + br) - (tl + 2 * t + tr)
                val strength = 4f
                var nx = -dx * strength
                var ny = -dy * strength
                var nz = 1f
                val length = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(0.0001f)
                nx /= length
                ny /= length
                nz /= length
                pixels[y * width + x] = pack(
                    255,
                    ((nx * 0.5f + 0.5f) * 255f).toInt(),
                    ((ny * 0.5f + 0.5f) * 255f).toInt(),
                    ((nz * 0.5f + 0.5f) * 255f).toInt(),
                )
            }
        }
        return PrismImage(width, height, pixels)
    }

    // ── Applying a material to a mesh ───────────────────────────────────────────────────────────

    /**
     * Paints each face from the albedo, which is the renderer's form of a material.
     *
     * The viewport shades whole triangles, not textured ones, so a texture reaches the preview by
     * sampling it at each face's projected centroid and blending that over the face's own colour.
     * A quarter of the original survives in [blend], so a stone still reads as stone under a sheet
     * rather than as a decal pasted onto grey geometry.
     */
    fun bake(mesh: GameMesh, albedo: PrismImage, blend: Float = 0.3f): GameMesh {
        val bounds = mesh.bounds()
        val width = bounds.width.coerceAtLeast(0.0001f)
        val depth = bounds.depth.coerceAtLeast(0.0001f)
        val colors = IntArray(mesh.triangleCount) { face ->
            val index = face * 3
            val a = mesh.triangles[index]
            val b = mesh.triangles[index + 1]
            val c = mesh.triangles[index + 2]
            val x = (mesh.vertices[a * 3] + mesh.vertices[b * 3] + mesh.vertices[c * 3]) / 3f
            val z = (mesh.vertices[a * 3 + 2] + mesh.vertices[b * 3 + 2] + mesh.vertices[c * 3 + 2]) / 3f
            val u = ((x - bounds.minX) / width).coerceIn(0f, 1f)
            val v = ((z - bounds.minZ) / depth).coerceIn(0f, 1f)
            val px = (u * (albedo.width - 1)).toInt()
            val py = (v * (albedo.height - 1)).toInt()
            val sampled = albedo.pixels[py * albedo.width + px]
            mix(mesh.faceColors.getOrElse(face) { mesh.color }, sampled, blend)
        }
        return GameMesh(
            name = mesh.name,
            vertices = mesh.vertices,
            triangles = mesh.triangles,
            color = mesh.color,
            faceColors = colors,
            category = mesh.category,
            animation = mesh.animation,
        )
    }

    private fun mix(from: Int, to: Int, keep: Float): Int {
        fun channel(shift: Int): Int =
            (((from ushr shift) and 0xFF) * keep + ((to ushr shift) and 0xFF) * (1f - keep))
                .toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    // ── Noise ───────────────────────────────────────────────────────────────────────────────────

    private fun fbm(x: Float, y: Float, seed: Long, octaves: Int): Float {
        var sum = 0f
        var amplitude = 1f
        var normaliser = 0f
        var frequency = 1f
        repeat(octaves) {
            sum += valueNoise(x * frequency, y * frequency, seed) * amplitude
            normaliser += amplitude
            amplitude *= 0.5f
            frequency *= 2f
        }
        return if (normaliser > 0f) sum / normaliser else 0f
    }

    private fun valueNoise(x: Float, y: Float, seed: Long): Float {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        val xf = x - xi
        val yf = y - yi
        val sx = xf * xf * (3 - 2 * xf)
        val sy = yf * yf * (3 - 2 * yf)
        val a = hash(xi, yi, seed)
        val b = hash(xi + 1, yi, seed)
        val c = hash(xi, yi + 1, seed)
        val d = hash(xi + 1, yi + 1, seed)
        val top = a + (b - a) * sx
        val bottom = c + (d - c) * sx
        return (top + (bottom - top) * sy) * 2f - 1f
    }

    private fun hash(x: Int, y: Int, seed: Long): Float {
        var h = x * 374761393L + y * 668265263L + seed * 1442695040888963407L
        h = (h xor (h shr 13)) * 1274126177L
        return ((h xor (h shr 16)) and 0xFFFF).toFloat() / 0xFFFF.toFloat()
    }

    private fun worley(x: Float, y: Float, seed: Long): Float {
        val cx = floor(x).toInt()
        val cy = floor(y).toInt()
        var nearest = Float.MAX_VALUE
        var second = Float.MAX_VALUE
        for (dy in -1..1) {
            for (dx in -1..1) {
                val gx = cx + dx
                val gy = cy + dy
                val jx = gx + 0.2f + hash(gx, gy, seed + 3) * 0.6f
                val jy = gy + 0.2f + hash(gx, gy, seed + 9) * 0.6f
                val d = sqrt((jx - x) * (jx - x) + (jy - y) * (jy - y))
                if (d < nearest) {
                    second = nearest
                    nearest = d
                } else if (d < second) {
                    second = d
                }
            }
        }
        return (second - nearest).coerceIn(0f, 1f)
    }

    private fun pack(a: Int, r: Int, g: Int, b: Int): Int =
        (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or
            (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
}
