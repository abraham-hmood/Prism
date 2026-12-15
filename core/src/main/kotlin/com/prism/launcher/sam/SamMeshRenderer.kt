package com.prism.launcher.sam

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Draws Sam's mesh into an ARGB buffer with no GPU, no Android types and no model files.
 *
 * ## Why a software rasteriser
 *
 * The same pixels have to appear on a phone, in a headset and inside a Compose window on a
 * computer. A GPU path would mean three implementations (GL, GL again, and whatever Compose wraps
 * on the desktop) that could disagree. A z-buffered triangle rasteriser in plain Kotlin produces
 * one image everywhere, and the figure is cached after the first draw, so the cost is paid once at
 * roughly a second rather than every frame.
 *
 * ## The camera
 *
 * The body is framed as a standing portrait: perspective, 30 degree vertical field, feet near the
 * bottom of the frame and the head near the top. [yawDegrees] turns the figure, [pitchDegrees]
 * raises or lowers the viewer, and [zoom] moves the camera in. [offsetX] and [offsetY] shift the
 * result in pixels, which is how a screen puts Sam off to one side behind a conversation.
 *
 * ## The lighting
 *
 * A warm key from the upper left, a dim cool fill from the right, and a rim term that reads the
 * silhouette because it grows where the surface turns away from the camera. That is the studio
 * look of the reference render, and it is also what makes a dark outfit separate from a dark
 * background.
 */
object SamMeshRenderer {

    private const val BASE_DISTANCE = 3.5f
    private const val TARGET_Y = 0.85f
    private const val FOV_Y_DEGREES = 30f
    private const val NEAR = 0.08f

    /**
     * How far each triangle is grown in pixels before the depth test.
     *
     * Below one pixel on purpose: it is there to swallow the hairline between stitched mesh
     * pieces, not to thicken the silhouette.
     */
    private const val EDGE_PAD = 1.2f

    // Key light, in view space: front, above and to the left.
    private const val LX = -0.44f
    private const val LY = 0.62f
    private const val LZ = 0.65f
    // Cool fill from the right, so the shadow side is not flat black.
    private const val FX = 0.62f
    private const val FY = 0.08f
    private const val FZ = 0.55f

    /**
     * Renders one frame.
     *
     * @param textureArgb the diffuse texture as non-premultiplied ARGB pixels.
     * @param width output width in pixels.
     * @param height output height in pixels.
     * @return an ARGB buffer of width * height, row major.
     */
    fun render(
        mesh: SamMesh,
        textureArgb: IntArray,
        textureWidth: Int,
        textureHeight: Int,
        width: Int,
        height: Int,
        yawDegrees: Float = 0f,
        pitchDegrees: Float = 0f,
        zoom: Float = 1f,
        background: Int = 0xFF05070E.toInt(),
        offsetX: Float = 0f,
        offsetY: Float = 0f,
    ): IntArray {
        val pixels = IntArray(width * height)
        paintBackground(pixels, width, height, background)
        if (width <= 0 || height <= 0 || mesh.vertexCount == 0) return pixels

        val depth = FloatArray(width * height) { Float.MAX_VALUE }
        val vertexCount = mesh.vertexCount
        val camX = FloatArray(vertexCount)
        val camY = FloatArray(vertexCount)
        val camZ = FloatArray(vertexCount)
        val normalX = FloatArray(vertexCount)
        val normalY = FloatArray(vertexCount)
        val normalZ = FloatArray(vertexCount)

        val yaw = Math.toRadians(yawDegrees.toDouble()).toFloat()
        val pitch = Math.toRadians(pitchDegrees.toDouble()).toFloat()
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)

        val distance = BASE_DISTANCE / zoom.coerceIn(0.35f, 6f)
        val focal = (height * 0.5f) / tan(Math.toRadians((FOV_Y_DEGREES / 2f).toDouble()).toFloat())
        val centerX = width * 0.5f + offsetX
        val centerY = height * 0.5f + offsetY

        val positions = mesh.positions
        val normals = mesh.normals
        var i = 0
        while (i < vertexCount) {
            val x = positions[i * 3]
            val y = positions[i * 3 + 1] - TARGET_Y
            val z = positions[i * 3 + 2]
            // Yaw about Y, then pitch about X, then push the body in front of the camera.
            val rx = x * cy + z * sy
            val rz = -x * sy + z * cy
            val ry = y * cp - rz * sp
            camX[i] = rx
            camY[i] = ry
            camZ[i] = y * sp + rz * cp + distance

            val nx = normals[i * 3]
            val ny = normals[i * 3 + 1]
            val nz = normals[i * 3 + 2]
            val nrx = nx * cy + nz * sy
            val nrz = -nx * sy + nz * cy
            normalX[i] = nrx
            normalY[i] = ny * cp - nrz * sp
            normalZ[i] = ny * sp + nrz * cp
            i++
        }

        // Reused for every triangle: a clipped polygon is at most four vertices, and allocating
        // per triangle would mean hundreds of thousands of small arrays per frame.
        val px = FloatArray(4)
        val py = FloatArray(4)
        val pz = FloatArray(4)
        val pu = FloatArray(4)
        val pv = FloatArray(4)
        val pnx = FloatArray(4)
        val pny = FloatArray(4)
        val pnz = FloatArray(4)
        val qx = FloatArray(4)
        val qy = FloatArray(4)
        val qz = FloatArray(4)
        val qu = FloatArray(4)
        val qv = FloatArray(4)
        val qnx = FloatArray(4)
        val qny = FloatArray(4)
        val qnz = FloatArray(4)
        val screenX = FloatArray(4)
        val screenY = FloatArray(4)
        val screenZ = FloatArray(4)
        val invZ = FloatArray(4)

        val indices = mesh.indices
        val uvs = mesh.uvs
        var t = 0
        while (t < indices.size) {
            val a = indices[t]
            val b = indices[t + 1]
            val c = indices[t + 2]
            t += 3

            // Backface culling against the geometric normal. The camera is at the origin and
            // looks down +Z, so a triangle faces it when its normal points back at the origin.
            val ax = camX[a]
            val ay = camY[a]
            val az = camZ[a]
            val e1x = camX[b] - ax
            val e1y = camY[b] - ay
            val e1z = camZ[b] - az
            val e2x = camX[c] - ax
            val e2y = camY[c] - ay
            val e2z = camZ[c] - az
            val gx = e1y * e2z - e1z * e2y
            val gy = e1z * e2x - e1x * e2z
            val gz = e1x * e2y - e1y * e2x
            if (gx * ax + gy * ay + gz * az >= 0f) continue

            px[0] = ax; py[0] = ay; pz[0] = az
            pu[0] = uvs[a * 2]; pv[0] = uvs[a * 2 + 1]
            pnx[0] = normalX[a]; pny[0] = normalY[a]; pnz[0] = normalZ[a]
            px[1] = camX[b]; py[1] = camY[b]; pz[1] = camZ[b]
            pu[1] = uvs[b * 2]; pv[1] = uvs[b * 2 + 1]
            pnx[1] = normalX[b]; pny[1] = normalY[b]; pnz[1] = normalZ[b]
            px[2] = camX[c]; py[2] = camY[c]; pz[2] = camZ[c]
            pu[2] = uvs[c * 2]; pv[2] = uvs[c * 2 + 1]
            pnx[2] = normalX[c]; pny[2] = normalY[c]; pnz[2] = normalZ[c]
            var count = 3

            // Near plane. The fixed portrait camera never reaches it, but zoom does, and a
            // triangle behind the eye has to be cut rather than projected inside out.
            if (pz[0] < NEAR || pz[1] < NEAR || pz[2] < NEAR) {
                var out = 0
                for (k in 0 until count) {
                    val j = (k + 1) % count
                    val insideA = pz[k] >= NEAR
                    val insideB = pz[j] >= NEAR
                    if (insideA) {
                        qx[out] = px[k]; qy[out] = py[k]; qz[out] = pz[k]
                        qu[out] = pu[k]; qv[out] = pv[k]
                        qnx[out] = pnx[k]; qny[out] = pny[k]; qnz[out] = pnz[k]
                        out++
                    }
                    if (insideA != insideB) {
                        val f = (NEAR - pz[k]) / (pz[j] - pz[k])
                        qx[out] = px[k] + (px[j] - px[k]) * f
                        qy[out] = py[k] + (py[j] - py[k]) * f
                        qz[out] = NEAR
                        qu[out] = pu[k] + (pu[j] - pu[k]) * f
                        qv[out] = pv[k] + (pv[j] - pv[k]) * f
                        qnx[out] = pnx[k] + (pnx[j] - pnx[k]) * f
                        qny[out] = pny[k] + (pny[j] - pny[k]) * f
                        qnz[out] = pnz[k] + (pnz[j] - pnz[k]) * f
                        out++
                    }
                }
                count = out
                if (count < 3) continue
                for (k in 0 until count) {
                    px[k] = qx[k]; py[k] = qy[k]; pz[k] = qz[k]
                    pu[k] = qu[k]; pv[k] = qv[k]
                    pnx[k] = qnx[k]; pny[k] = qny[k]; pnz[k] = qnz[k]
                }
            }

            for (k in 0 until count) {
                val oneOverZ = 1f / pz[k]
                invZ[k] = oneOverZ
                screenX[k] = centerX + focal * px[k] * oneOverZ
                screenY[k] = centerY - focal * py[k] * oneOverZ
                screenZ[k] = pz[k]
            }

            for (k in 1 until count - 1) {
                raster(
                    pixels, depth, width, height,
                    screenX[0], screenY[0], screenZ[0], pu[0], pv[0], pnx[0], pny[0], pnz[0],
                    screenX[k], screenY[k], screenZ[k], pu[k], pv[k], pnx[k], pny[k], pnz[k],
                    screenX[k + 1], screenY[k + 1], screenZ[k + 1], pu[k + 1], pv[k + 1],
                    pnx[k + 1], pny[k + 1], pnz[k + 1],
                    textureArgb, textureWidth, textureHeight,
                )
            }
        }
        return pixels
    }

    /**
     * One triangle.
     *
     * Barycentrics are normalised by the signed screen area, so the same edge functions work for
     * either winding and only the backface test decides what is visible.
     */
    private fun raster(
        pixels: IntArray,
        depth: FloatArray,
        width: Int,
        height: Int,
        x0: Float, y0: Float, z0: Float, u0: Float, v0: Float,
        n0x: Float, n0y: Float, n0z: Float,
        x1: Float, y1: Float, z1: Float, u1: Float, v1: Float,
        n1x: Float, n1y: Float, n1z: Float,
        x2: Float, y2: Float, z2: Float, u2: Float, v2: Float,
        n2x: Float, n2y: Float, n2z: Float,
        texture: IntArray,
        textureWidth: Int,
        textureHeight: Int,
    ) {
        val area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if (abs(area) < 1e-4f) return
        val invArea = 1f / area
        // CONSERVATIVE BY A FRACTION OF A PIXEL. The scanned body is stitched from pieces whose
        // seam edges do not quite meet, so an exact fill leaves hairlines that the background
        // shows through as dark lines down the torso and legs. Growing each triangle by
        // [EDGE_PAD] pixels before the depth test closes them; the depth buffer still decides
        // what is in front, so nothing moves. The barycentric margin is per edge because each
        // edge was divided by the same area, which makes a constant margin shrink on long edges.
        val pad0 = EDGE_PAD * sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1)) * abs(invArea)
        val pad1 = EDGE_PAD * sqrt((x0 - x2) * (x0 - x2) + (y0 - y2) * (y0 - y2)) * abs(invArea)
        val pad2 = EDGE_PAD * sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0)) * abs(invArea)

        var minX = floor(min(x0, min(x1, x2))).toInt()
        var maxX = kotlin.math.ceil(max(x0, max(x1, x2))).toInt()
        var minY = floor(min(y0, min(y1, y2))).toInt()
        var maxY = kotlin.math.ceil(max(y0, max(y1, y2))).toInt()
        if (minX < 0) minX = 0
        if (minY < 0) minY = 0
        if (maxX > width - 1) maxX = width - 1
        if (maxY > height - 1) maxY = height - 1
        if (minX > maxX || minY > maxY) return

        val iz0 = 1f / z0
        val iz1 = 1f / z1
        val iz2 = 1f / z2
        val u0z = u0 * iz0
        val v0z = v0 * iz0
        val u1z = u1 * iz1
        val v1z = v1 * iz1
        val u2z = u2 * iz2
        val v2z = v2 * iz2
        val nx0z = n0x * iz0
        val ny0z = n0y * iz0
        val nz0z = n0z * iz0
        val nx1z = n1x * iz1
        val ny1z = n1y * iz1
        val nz1z = n1z * iz1
        val nx2z = n2x * iz2
        val ny2z = n2y * iz2
        val nz2z = n2z * iz2

        var y = minY
        while (y <= maxY) {
            val py = y + 0.5f
            var x = minX
            while (x <= maxX) {
                val pxc = x + 0.5f
                val w0raw = ((x2 - x1) * (py - y1) - (y2 - y1) * (pxc - x1)) * invArea
                if (w0raw >= -pad0) {
                    val w1raw = ((x0 - x2) * (py - y2) - (y0 - y2) * (pxc - x2)) * invArea
                    if (w1raw >= -pad1) {
                        val w2raw = 1f - w0raw - w1raw
                        if (w2raw >= -pad2) {
                            // Clamped back into the triangle before anything is interpolated: a
                            // negative weight would sample the atlas past the island's edge.
                            val c0 = if (w0raw < 0f) 0f else w0raw
                            val c1 = if (w1raw < 0f) 0f else w1raw
                            val c2 = if (w2raw < 0f) 0f else w2raw
                            val total = c0 + c1 + c2
                            val w0 = c0 / total
                            val w1 = c1 / total
                            val w2 = c2 / total
                            val interpolatedZ = w0 * iz0 + w1 * iz1 + w2 * iz2
                            if (interpolatedZ > 0f) {
                                val z = 1f / interpolatedZ
                                val index = y * width + x
                                if (z < depth[index]) {
                                    val u = (w0 * u0z + w1 * u1z + w2 * u2z) * z
                                    val v = (w0 * v0z + w1 * v1z + w2 * v2z) * z
                                    var nx = (w0 * nx0z + w1 * nx1z + w2 * nx2z) * z
                                    var ny = (w0 * ny0z + w1 * ny1z + w2 * ny2z) * z
                                    var nz = (w0 * nz0z + w1 * nz1z + w2 * nz2z) * z
                                    val length = sqrt(nx * nx + ny * ny + nz * nz)
                                    if (length > 1e-5f) {
                                        nx /= length
                                        ny /= length
                                        nz /= length
                                    } else {
                                        nx = 0f
                                        ny = 0f
                                        nz = 1f
                                    }
                                    val texel = sample(texture, textureWidth, textureHeight, u, v)
                                    pixels[index] = shade(texel, nx, ny, nz)
                                    depth[index] = z
                                }
                            }
                        }
                    }
                }
                x++
            }
            y++
        }
    }

    private fun shade(texel: Int, nx: Float, ny: Float, nz: Float): Int {
        val diffuse = max(0f, nx * LX + ny * LY + nz * LZ)
        val fill = max(0f, nx * FX + ny * FY + nz * FZ)
        // Turning away from the camera, which is what puts a bright edge on the silhouette.
        val rim = (1f - min(1f, abs(nz))).pow(3) * 0.45f
        // MORE AMBIENT THAN A RAW MESH NEEDS. The shipped texture is already shaded by the
        // original render, so a key-dominant model double-shadows it and the face disappears into
        // the hair. Lifting the floor and easing the key keeps her visible without flattening the
        // form, which is what the reference portrait looks like.
        val light = 0.46f + diffuse * 0.58f + fill * 0.14f

        val tr = (texel shr 16) and 0xFF
        val tg = (texel shr 8) and 0xFF
        val tb = texel and 0xFF

        var r = tr * light * 1.02f + rim * 90f
        var g = tg * light * 0.99f + rim * 132f
        var b = tb * light * 1.04f + rim * 190f
        // Ambient leans blue, the way the reference's shadowed side does.
        r += 6f
        g += 8f
        b += 14f
        if (r > 255f) r = 255f
        if (g > 255f) g = 255f
        if (b > 255f) b = 255f
        return (0xFF shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
    }

    private fun sample(texture: IntArray, width: Int, height: Int, u: Float, v: Float): Int {
        if (width <= 0 || height <= 0) return 0xFF808080.toInt()
        var fx = u - floor(u)
        var fy = v - floor(v)
        if (fx < 0f) fx += 1f
        if (fy < 0f) fy += 1f
        val x = fx * width - 0.5f
        val y = fy * height - 0.5f
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val tx = x - x0
        val ty = y - y0
        val xa = ((x0 % width) + width) % width
        val ya = ((y0 % height) + height) % height
        val xb = (xa + 1) % width
        val yb = (ya + 1) % height
        val c00 = texture[ya * width + xa]
        val c10 = texture[ya * width + xb]
        val c01 = texture[yb * width + xa]
        val c11 = texture[yb * width + xb]
        val r = blend(c00, c10, c01, c11, 16, tx, ty)
        val g = blend(c00, c10, c01, c11, 8, tx, ty)
        val b = blend(c00, c10, c01, c11, 0, tx, ty)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun blend(c00: Int, c10: Int, c01: Int, c11: Int, shift: Int, tx: Float, ty: Float): Int {
        val a = (c00 shr shift) and 0xFF
        val b = (c10 shr shift) and 0xFF
        val c = (c01 shr shift) and 0xFF
        val d = (c11 shr shift) and 0xFF
        val top = a + (b - a) * tx
        val bottom = c + (d - c) * tx
        return (top + (bottom - top) * ty).toInt().coerceIn(0, 255)
    }

    /**
     * The studio backdrop: the requested colour with a soft cool glow behind the figure.
     *
     * A flat fill makes the dark outfit disappear at the edges, which is the one thing the
     * reference is careful about. The glow is derived from [background] rather than hardcoded, so
     * a caller that asks for a different backdrop still gets one that belongs to it.
     */
    private fun paintBackground(pixels: IntArray, width: Int, height: Int, background: Int) {
        // Clear means the caller wants her on her own, with the room drawn behind her by whoever
        // asked, which is how the phone puts her on the user's theme. Every other caller keeps the
        // studio fill, including its glow, because the glow is what separates her outline from the
        // backdrop. The body's own pixels are opaque either way, so nothing here needs alpha.
        if (background == 0) return
        val br = (background shr 16) and 0xFF
        val bg = (background shr 8) and 0xFF
        val bb = background and 0xFF
        val cx = width * 0.5f
        val cy = height * 0.30f
        var y = 0
        while (y < height) {
            val dy = (y - cy) / (height * 0.62f)
            var x = 0
            while (x < width) {
                val dx = (x - cx) / (width * 0.62f)
                var d = sqrt(dx * dx * 0.7f + dy * dy)
                if (d > 1f) d = 1f
                val glow = (1f - d) * (1f - d) * 0.30f
                val r = br + (28 - br) * glow
                val g = bg + (58 - bg) * glow
                val b = bb + (72 - bb) * glow
                pixels[y * width + x] = (0xFF shl 24) or
                    (r.toInt().coerceIn(0, 255) shl 16) or
                    (g.toInt().coerceIn(0, 255) shl 8) or
                    b.toInt().coerceIn(0, 255)
                x++
            }
            y++
        }
    }
}
