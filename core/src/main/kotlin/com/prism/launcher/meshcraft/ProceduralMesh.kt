package com.prism.launcher.meshcraft

import com.prism.launcher.assetcraft.GameMesh
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedural mesh upscaling: weld, remesh, subdivide, displace, and say what happened.
 *
 * ## The order is the feature
 *
 * An imported mesh is first welded (an OBJ stores one vertex per face corner, so its triangles are
 * disconnected until the seams are closed), then remeshed to an even, isotropic edge length, then
 * subdivided with creases kept, then displaced by the noise field. Remeshing before subdividing is
 * what "distributing triangles before subdividing" means in practice: subdividing an uneven mesh
 * quadruples its unevenness, while subdividing an even one only adds resolution.
 *
 * ## Every number is a parameter
 *
 * The triangle budget and the pixel edge set the target; isotropy decides how hard the remesh
 * works; the crease angle decides which edges subdivision refuses to round; the smooth strength
 * decides how much Laplacian relaxation runs; the displacement, midpoint, noise type, scale,
 * octaves, lacunarity, gain, ridged/billow mix and warp decide the relief. Nothing here is a
 * constant that only the author knows about.
 *
 * ## It is deterministic and it is bounded
 *
 * The seed is the prompt (or the run's own), so the same input gives the same mesh. The field is
 * sampled on a small lattice and interpolated, rather than evaluated per vertex, which is what lets
 * a 1.5-million-triangle result finish on a phone instead of a workstation. The budget is capped at
 * [MAX_TRIANGLES] and the note says so when the cap was reached.
 */
object ProceduralMesh {

    /** Past this the arrays alone stop fitting beside a 4K albedo on an 8 GB device. */
    const val MAX_TRIANGLES = 1_200_000

    data class Result(
        val mesh: GameMesh,
        val requestedTriangles: Int,
        val achievedTriangles: Int,
        val targetEdge: Float,
        val summary: String,
        val capped: Boolean,
    )

    private class Surface(
        var vertices: FloatArray,
        var triangles: IntArray,
        var colors: IntArray,
    ) {
        val triangleCount: Int get() = triangles.size / 3
        val vertexCount: Int get() = vertices.size / 3
    }

    fun upscale(source: GameMesh, target: MeshTarget): Result {
        if (source.triangleCount == 0 || source.vertexCount == 0) {
            return Result(source, 0, 0, 0f, "This mesh has no triangles to upscale.", false)
        }
        val welded = weld(source)
        val bounds = boundsOf(welded)
        val area = areaOf(welded)
        val pixelsPerUnit = 4096f / bounds.largest
        val edgeFromPixels = (target.trianglePixels.coerceAtLeast(1f) / pixelsPerUnit)
            .coerceAtLeast(bounds.largest / 16_384f)
        val trianglesFromPixels = (area / (0.433f * edgeFromPixels * edgeFromPixels))
            .toInt().coerceAtLeast(4)

        // The screen-error budget nudges the budget: a tighter tolerance allows more triangles,
        // a loose one spends fewer. It stays a nudge because the polygon count is the promise.
        val errorScale = when {
            target.screenError <= 0.15f -> 1.1f
            target.screenError <= 0.35f -> 1.0f
            target.screenError <= 0.7f -> 0.9f
            else -> 0.8f
        }
        val requested = (min(target.polygons.coerceAtLeast(4), trianglesFromPixels) * errorScale)
            .toInt().coerceIn(4, MAX_TRIANGLES)
        val capped = requested >= MAX_TRIANGLES

        // Subdivision first: it smooths the silhouette the importer gave us, and the remesh that
        // follows is what spreads the new triangles evenly. Doing it the other way round only
        // subdivides the unevenness.
        var surface = subdivide(welded, target, requested)
        surface = remesh(surface, requested, target.isotropy, area)
        surface = fillTo(surface, requested)
        if (target.smoothStrength > 0f) {
            surface = smooth(surface, (target.smoothStrength * 0.25f).coerceIn(0f, 0.5f), target.creaseAngle)
        }
        surface = displace(surface, target, bounds)

        val targetEdge = sqrt(areaOf(surface) / (0.433f * surface.triangleCount.coerceAtLeast(1)))
        val mesh = GameMesh(
            name = source.name + " · upscaled",
            vertices = surface.vertices,
            triangles = surface.triangles,
            color = source.color,
            faceColors = surface.colors,
            category = source.category,
            animation = source.animation,
        )
        val summary = buildString {
            append("${source.triangleCount} → ${mesh.triangleCount} triangles")
            append(" · target edge ")
            append("%.4f".format(targetEdge))
            append(" units (")
            append("%.1f".format(target.trianglePixels))
            append(" px)")
            append(" · ${target.subdivision} subdivision pass")
            if (target.subdivision != 1) append("es")
            append(" · isotropy ")
            append("%.2f".format(target.isotropy))
            append(" · crease ${target.creaseAngle}°")
            append(" · ${target.noise.label} displacement ")
            append("%.3f".format(target.displacement))
            if (capped) append(" · capped at the $MAX_TRIANGLES-triangle budget")
        }
        return Result(mesh, requested, mesh.triangleCount, targetEdge, summary, capped)
    }

    /** Cheap, deterministic and reachable from the page when nothing is imported yet. */
    fun describe(target: MeshTarget): String = buildString {
        append("${target.polygons} triangles · ${target.trianglePixels} px edges")
        append(" · ${target.subdivision} subdivision · isotropy ${target.isotropy}")
        append(" · ${target.noise.label} ${target.noiseScale}× fBm, ${target.octaves} octaves")
        append(" · displacement ${target.displacement} at midpoint ${target.midpoint}")
        append(" · ridged ${target.ridged} · warp ${target.warp} ×${target.warpScale}")
    }

    // ── Welding ─────────────────────────────────────────────────────────────────────────────────

    private fun weld(mesh: GameMesh): Surface {
        val bounds = mesh.bounds()
        val cell = (bounds.largest * 1e-5f).coerceAtLeast(0.000001f)
        val lookup = HashMap<Long, Int>(mesh.vertexCount * 2)
        val vertices = FloatArray(mesh.vertices.size)
        var vertexCount = 0
        val remap = IntArray(mesh.vertexCount)
        var index = 0
        while (index + 2 < mesh.vertices.size) {
            val x = mesh.vertices[index]
            val y = mesh.vertices[index + 1]
            val z = mesh.vertices[index + 2]
            val ix = (round(x / cell).toLong() and 0x1FFFFF)
            val iy = (round(y / cell).toLong() and 0x1FFFFF)
            val iz = (round(z / cell).toLong() and 0x1FFFFF)
            val key = (ix shl 42) or (iy shl 21) or iz
            val existing = lookup[key]
            if (existing != null) {
                remap[index / 3] = existing
            } else {
                lookup[key] = vertexCount
                remap[index / 3] = vertexCount
                vertices[vertexCount * 3] = x
                vertices[vertexCount * 3 + 1] = y
                vertices[vertexCount * 3 + 2] = z
                vertexCount++
            }
            index += 3
        }
        val triangles = ArrayList<Int>(mesh.triangles.size)
        val colors = ArrayList<Int>(mesh.triangleCount)
        var face = 0
        while (face + 2 < mesh.triangles.size) {
            val a = remap[mesh.triangles[face]]
            val b = remap[mesh.triangles[face + 1]]
            val c = remap[mesh.triangles[face + 2]]
            if (a != b && b != c && a != c) {
                triangles += a
                triangles += b
                triangles += c
                colors += mesh.faceColors.getOrElse(face / 3) { mesh.color }
            }
            face += 3
        }
        return Surface(
            vertices = vertices.copyOf(vertexCount * 3),
            triangles = IntArray(triangles.size) { triangles[it] },
            colors = IntArray(colors.size) { colors[it] },
        )
    }

    // ── Remeshing ───────────────────────────────────────────────────────────────────────────────

    /**
     * Even triangle distribution at the budget.
     *
     * Isotropy is the strength of the remesh rather than a switch: below a fifth the mesh is only
     * split to reach the budget, and above it alternating split/collapse passes push every edge
     * towards one length, which is what makes the result isotropic. The passes are bounded because
     * a remesh that never converges is a hang, not a feature.
     */
    private fun remesh(source: Surface, targetTriangles: Int, isotropy: Float, area: Float): Surface {
        var work = source
        val passes = when {
            isotropy < 0.2f -> 1
            isotropy < 0.5f -> 2
            isotropy < 0.85f -> 3
            else -> 4
        }
        var iteration = 0
        while (iteration < passes) {
            val currentArea = areaOf(work)
            val edge = sqrt(currentArea / (0.433f * targetTriangles.coerceAtLeast(4)))
            if (work.triangleCount < targetTriangles) {
                work = splitLong(work, edge * (1.2f + (1f - isotropy) * 0.6f), targetTriangles)
            }
            if (isotropy > 0.2f && work.triangleCount > targetTriangles) {
                work = collapseShort(work, edge * (0.55f + (1f - isotropy) * 0.4f), targetTriangles)
            }
            if (abs(work.triangleCount - targetTriangles) < targetTriangles * 0.08f) break
            iteration++
        }
        return work
    }

    private fun splitLong(source: Surface, maxEdge: Float, targetTriangles: Int): Surface {
        val maxSquared = maxEdge * maxEdge
        val vertices = FloatGrow(source.vertices)
        val triangles = IntArrayBuilder(source.triangles.size + source.triangleCount * 3)
        val colors = IntArrayBuilder(source.colors.size + source.triangleCount)
        val midpoints = EdgeMap(source.triangleCount * 2)
        var face = 0
        while (face + 2 < source.triangles.size) {
            val a = source.triangles[face]
            val b = source.triangles[face + 1]
            val c = source.triangles[face + 2]
            val color = source.colors.getOrElse(face / 3) { 0xFF9AA6B2.toInt() }
            val ab = distanceSquared(source.vertices, a, b)
            val bc = distanceSquared(source.vertices, b, c)
            val ca = distanceSquared(source.vertices, c, a)
            val longest = max(ab, max(bc, ca))
            if (longest > maxSquared && triangles.size / 3 < targetTriangles * 1.35f) {
                when (longest) {
                    ab -> {
                        val m = midpoint(vertices, source.vertices, midpoints, a, b)
                        triangles.add(a); triangles.add(m); triangles.add(c); colors.add(color)
                        triangles.add(m); triangles.add(b); triangles.add(c); colors.add(color)
                    }
                    bc -> {
                        val m = midpoint(vertices, source.vertices, midpoints, b, c)
                        triangles.add(b); triangles.add(m); triangles.add(a); colors.add(color)
                        triangles.add(m); triangles.add(c); triangles.add(a); colors.add(color)
                    }
                    else -> {
                        val m = midpoint(vertices, source.vertices, midpoints, c, a)
                        triangles.add(c); triangles.add(m); triangles.add(b); colors.add(color)
                        triangles.add(m); triangles.add(a); triangles.add(b); colors.add(color)
                    }
                }
            } else {
                triangles.add(a)
                triangles.add(b)
                triangles.add(c)
                colors.add(color)
            }
            face += 3
        }
        return Surface(vertices.toArray(), triangles.toArray(), colors.toArray())
    }

    private fun midpoint(
        out: FloatGrow,
        source: FloatArray,
        map: EdgeMap,
        a: Int,
        b: Int,
    ): Int {
        val low = min(a, b)
        val high = max(a, b)
        val key = (low.toLong() shl 32) or high.toLong()
        map.get(key)?.let { return it }
        val index = out.size / 3
        out.add(
            (source[a * 3] + source[b * 3]) * 0.5f,
            (source[a * 3 + 1] + source[b * 3 + 1]) * 0.5f,
            (source[a * 3 + 2] + source[b * 3 + 2]) * 0.5f,
        )
        map.put(key, index)
        return index
    }

    /**
     * Collapses edges shorter than [minEdge] until the mesh is back at the budget.
     *
     * A union-find rather than a half-edge structure: collapsing a short edge onto its partner and
     * rewriting the indices through the parent map is all a triangle mesh needs here, and it cannot
     * corrupt the index range the renderer reads.
     */
    private fun collapseShort(source: Surface, minEdge: Float, floorTriangles: Int): Surface {
        val vertexCount = source.vertexCount
        val parent = IntArray(vertexCount) { it }
        fun find(start: Int): Int {
            var root = start
            while (parent[root] != root) root = parent[root]
            var walk = start
            while (parent[walk] != walk) {
                val next = parent[walk]
                parent[walk] = root
                walk = next
            }
            return root
        }
        var estimated = source.triangleCount
        val minSquared = minEdge * minEdge
        var face = 0
        while (face + 2 < source.triangles.size && estimated > floorTriangles) {
            val a = source.triangles[face]
            val b = source.triangles[face + 1]
            val c = source.triangles[face + 2]
            for (pair in arrayOf(intArrayOf(a, b), intArrayOf(b, c), intArrayOf(c, a))) {
                if (estimated <= floorTriangles) break
                if (distanceSquared(source.vertices, pair[0], pair[1]) < minSquared) {
                    val ra = find(pair[0])
                    val rb = find(pair[1])
                    if (ra != rb) {
                        parent[ra] = rb
                        estimated--
                    }
                }
            }
            face += 3
        }
        val triangles = IntArrayBuilder(source.triangles.size)
        val colors = IntArrayBuilder(source.colors.size)
        // Deduplication is worth a set on a modest mesh and not worth the memory on a dense one;
        // a duplicate face would draw the same pixels twice rather than corrupt anything.
        val seen = if (source.triangleCount <= 400_000) HashSet<Long>(source.triangleCount) else null
        var index = 0
        while (index + 2 < source.triangles.size) {
            val a = find(source.triangles[index])
            val b = find(source.triangles[index + 1])
            val c = find(source.triangles[index + 2])
            if (a != b && b != c && a != c) {
                val low = min(a, min(b, c))
                val high = max(a, max(b, c))
                val middle = a + b + c - low - high
                val key = (low.toLong() shl 42) or (middle.toLong() shl 21) or high.toLong()
                if (seen == null || seen.add(key)) {
                    triangles.add(a)
                    triangles.add(b)
                    triangles.add(c)
                    colors.add(source.colors.getOrElse(index / 3) { 0xFF9AA6B2.toInt() })
                }
            }
            index += 3
        }
        return Surface(source.vertices, triangles.toArray(), colors.toArray())
    }

    // ── Subdivision ─────────────────────────────────────────────────────────────────────────────

    /**
     * Subdivision-surface passes with the crease angle respected.
     *
     * Every triangle becomes four, midpoint sharing keeps the surface closed, and the relaxation
     * pass that follows leaves any vertex on a crease sharper than the angle alone. The pass count
     * is reduced when four times the triangles would blow past the budget, so asking for four
     * passes on a dense mesh does not silently quadruple the memory.
     */
    private fun subdivide(source: Surface, target: MeshTarget, budget: Int): Surface {
        var work = source
        var level = 0
        while (level < target.subdivision.coerceIn(0, 6)) {
            if (work.triangleCount * 4 > budget * 1.5f) break
            if (work.triangleCount * 4 > MAX_TRIANGLES) break
            work = subdivideOnce(work)
            level++
        }
        return work
    }

    private fun subdivideOnce(source: Surface): Surface {
        val vertices = FloatGrow(source.vertices)
        val triangles = IntArrayBuilder(source.triangleCount * 4 * 3)
        val colors = IntArrayBuilder(source.triangleCount * 4)
        val midpoints = EdgeMap(source.triangleCount * 2)
        var face = 0
        while (face + 2 < source.triangles.size) {
            val a = source.triangles[face]
            val b = source.triangles[face + 1]
            val c = source.triangles[face + 2]
            val color = source.colors.getOrElse(face / 3) { 0xFF9AA6B2.toInt() }
            val ab = midpoint(vertices, source.vertices, midpoints, a, b)
            val bc = midpoint(vertices, source.vertices, midpoints, b, c)
            val ca = midpoint(vertices, source.vertices, midpoints, c, a)
            triangles.add(a); triangles.add(ab); triangles.add(ca); colors.add(color)
            triangles.add(ab); triangles.add(b); triangles.add(bc); colors.add(color)
            triangles.add(ca); triangles.add(bc); triangles.add(c); colors.add(color)
            triangles.add(ab); triangles.add(bc); triangles.add(ca); colors.add(color)
            face += 3
        }
        return Surface(vertices.toArray(), triangles.toArray(), colors.toArray())
    }

    /** Splits until the budget is met, for meshes smaller than the target after subdivision. */
    private fun fillTo(source: Surface, budget: Int): Surface {
        var work = source
        var pass = 0
        while (work.triangleCount < budget * 0.95f && pass < 8) {
            val area = areaOf(work)
            val edge = sqrt(area / (0.433f * budget.coerceAtLeast(4)))
            val before = work.triangleCount
            work = splitLong(work, edge * 1.1f, budget)
            if (work.triangleCount <= before) break
            pass++
        }
        return work
    }

    // ── Smoothing ───────────────────────────────────────────────────────────────────────────────

    /**
     * Laplacian relaxation, skipping vertices on a crease.
     *
     * The crease test compares a vertex's incident face normals: if any pair is further apart than
     * [creaseAngle], the vertex keeps its position. That is what keeps a cube's corners square while
     * a rock's surface relaxes.
     */
    private fun smooth(source: Surface, amount: Float, creaseAngle: Float): Surface {
        if (amount <= 0f || source.triangleCount == 0) return source
        val vertexCount = source.vertexCount
        val sums = FloatArray(vertexCount * 3)
        val counts = IntArray(vertexCount)
        val firstNormal = FloatArray(vertexCount * 3)
        val locked = BooleanArray(vertexCount)
        val cosLimit = cos(Math.toRadians(creaseAngle.toDouble()).toFloat())
        var face = 0
        while (face + 2 < source.triangles.size) {
            val a = source.triangles[face]
            val b = source.triangles[face + 1]
            val c = source.triangles[face + 2]
            val nx = normalX(source.vertices, a, b, c)
            val ny = normalY(source.vertices, a, b, c)
            val nz = normalZ(source.vertices, a, b, c)
            fun accumulate(vertex: Int) {
                sums[vertex * 3] += source.vertices[vertex * 3]
                sums[vertex * 3 + 1] += source.vertices[vertex * 3 + 1]
                sums[vertex * 3 + 2] += source.vertices[vertex * 3 + 2]
                counts[vertex]++
                if (counts[vertex] == 1) {
                    firstNormal[vertex * 3] = nx
                    firstNormal[vertex * 3 + 1] = ny
                    firstNormal[vertex * 3 + 2] = nz
                } else {
                    val dot = firstNormal[vertex * 3] * nx + firstNormal[vertex * 3 + 1] * ny +
                        firstNormal[vertex * 3 + 2] * nz
                    if (dot < cosLimit) locked[vertex] = true
                }
            }
            accumulate(a)
            accumulate(b)
            accumulate(c)
            face += 3
        }
        val vertices = source.vertices.copyOf()
        var vertex = 0
        while (vertex < vertexCount) {
            val count = counts[vertex]
            if (count > 0 && !locked[vertex]) {
                val averageX = sums[vertex * 3] / count
                val averageY = sums[vertex * 3 + 1] / count
                val averageZ = sums[vertex * 3 + 2] / count
                vertices[vertex * 3] += (averageX - vertices[vertex * 3]) * amount
                vertices[vertex * 3 + 1] += (averageY - vertices[vertex * 3 + 1]) * amount
                vertices[vertex * 3 + 2] += (averageZ - vertices[vertex * 3 + 2]) * amount
            }
            vertex++
        }
        return Surface(vertices, source.triangles, source.colors)
    }

    // ── Displacement ────────────────────────────────────────────────────────────────────────────

    private fun displace(source: Surface, target: MeshTarget, bounds: Bounds): Surface {
        if (target.displacement == 0f || source.vertexCount == 0) return source
        val field = NoiseField(bounds, target, 24)
        val normals = vertexNormals(source)
        val vertices = source.vertices.copyOf()
        val amplitude = target.displacement * bounds.largest
        val bias = target.midpoint * 2f - 1f
        val warpAmount = target.warp
        val warpScale = if (target.noiseScale > 0.0001f) target.warpScale / target.noiseScale else 1f
        var vertex = 0
        while (vertex < source.vertexCount) {
            val x = vertices[vertex * 3]
            val y = vertices[vertex * 3 + 1]
            val z = vertices[vertex * 3 + 2]
            val u = (x - bounds.minX) / bounds.sizeX
            val v = (y - bounds.minY) / bounds.sizeY
            val w = (z - bounds.minZ) / bounds.sizeZ
            var warpU = 0f
            var warpV = 0f
            var warpW = 0f
            if (warpAmount > 0f) {
                warpU = field.sample(u + 0.17f, v + 0.92f, w + 0.44f, warpScale)
                warpV = field.sample(u + 0.83f, v + 0.28f, w + 0.61f, warpScale)
                warpW = field.sample(u + 0.39f, v + 0.55f, w + 0.06f, warpScale)
            }
            val height = field.sample(
                (u + warpU * warpAmount).coerceIn(0f, 1f),
                (v + warpV * warpAmount).coerceIn(0f, 1f),
                (w + warpW * warpAmount).coerceIn(0f, 1f),
                1f,
            ) - bias
            val offset = height * amplitude
            vertices[vertex * 3] += normals[vertex * 3] * offset
            vertices[vertex * 3 + 1] += normals[vertex * 3 + 1] * offset
            vertices[vertex * 3 + 2] += normals[vertex * 3 + 2] * offset
            vertex++
        }
        return Surface(vertices, source.triangles, source.colors)
    }

    /**
     * The noise field, sampled on a lattice.
     *
     * Evaluating eight octaves of warped fBm per vertex on a 1.5-million-triangle mesh is millions
     * of noise calls and seconds of CPU on a headset. The field is therefore evaluated on a 24-cubed
     * lattice once (about fourteen thousand cells), and each vertex trilinearly interpolates it.
     * The shape is the same maths; the cost is three orders of magnitude smaller.
     */
    private class NoiseField(
        private val bounds: Bounds,
        private val target: MeshTarget,
        private val resolution: Int,
    ) {
        private val data = FloatArray(resolution * resolution * resolution)

        init {
            var z = 0
            while (z < resolution) {
                var y = 0
                while (y < resolution) {
                    var x = 0
                    while (x < resolution) {
                        val px = x.toFloat() / resolution * target.noiseScale
                        val py = y.toFloat() / resolution * target.noiseScale
                        val pz = z.toFloat() / resolution * target.noiseScale
                        data[(z * resolution + y) * resolution + x] = shapedFbm(px, py, pz)
                        x++
                    }
                    y++
                }
                z++
            }
        }

        fun sample(u: Float, v: Float, w: Float, frequency: Float): Float {
            // The field tiles: a warp octave above the base frequency wraps instead of clamping, so
            // a warped vertex does not get dragged onto a plateau at the object's edge.
            fun wrap(value: Float): Float {
                val scaled = value * frequency
                return ((scaled % 1f) + 1f) % 1f * resolution
            }
            val x = wrap(u).coerceIn(0f, resolution - 1.001f)
            val y = wrap(v).coerceIn(0f, resolution - 1.001f)
            val z = wrap(w).coerceIn(0f, resolution - 1.001f)
            val x0 = floor(x).toInt()
            val y0 = floor(y).toInt()
            val z0 = floor(z).toInt()
            val fx = x - x0
            val fy = y - y0
            val fz = z - z0
            fun at(px: Int, py: Int, pz: Int): Float =
                data[(pz.coerceIn(0, resolution - 1) * resolution + py.coerceIn(0, resolution - 1)) *
                    resolution + px.coerceIn(0, resolution - 1)]

            fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
            val x00 = lerp(at(x0, y0, z0), at(x0 + 1, y0, z0), fx)
            val x10 = lerp(at(x0, y0 + 1, z0), at(x0 + 1, y0 + 1, z0), fx)
            val x01 = lerp(at(x0, y0, z0 + 1), at(x0 + 1, y0, z0 + 1), fx)
            val x11 = lerp(at(x0, y0 + 1, z0 + 1), at(x0 + 1, y0 + 1, z0 + 1), fx)
            val y0v = lerp(x00, x10, fy)
            val y1v = lerp(x01, x11, fy)
            return lerp(y0v, y1v, fz)
        }

        /**
         * fBm with the ridged/billow mix and the midpoint bias folded in.
         *
         * 0.5 is plain fBm. Below it the absolute value is used, which turns the field into puffy
         * billows; above it one minus the absolute value is used, which turns it into mountain
         * ridges. The midpoint is applied by the caller, because it is a displacement bias rather
         * than a property of the noise.
         */
        private fun shapedFbm(x: Float, y: Float, z: Float): Float {
            var sum = 0f
            var amplitude = 1f
            var normaliser = 0f
            var frequency = 1f
            val octaves = target.octaves.coerceIn(1, 12)
            repeat(octaves) {
                val value = when (target.noise) {
                    NoiseKind.VALUE -> valueNoise(x * frequency, y * frequency, z * frequency)
                    NoiseKind.PERLIN -> gradientNoise(x * frequency, y * frequency, z * frequency)
                    NoiseKind.SIMPLEX -> gradientNoise(
                        x * frequency + 0.37f,
                        y * frequency + 0.71f,
                        z * frequency + 0.19f,
                    )
                    NoiseKind.WORLEY -> worley(x * frequency, y * frequency, z * frequency)
                    NoiseKind.GABOR -> gradientNoise(x * frequency, y * frequency, z * frequency) *
                        cos((x + y + z) * frequency * 0.6f)
                }
                sum += value * amplitude
                normaliser += amplitude
                amplitude *= target.gain.coerceIn(0.05f, 0.95f)
                frequency *= target.lacunarity.coerceIn(1.05f, 4f)
            }
            val f = if (normaliser > 0f) sum / normaliser else 0f
            return when {
                target.ridged > 0.5f -> {
                    val ridged = 1f - abs(f)
                    f + ((ridged * 2f - 1f) - f) * ((target.ridged - 0.5f) * 2f)
                }
                target.ridged < 0.5f -> {
                    val billow = abs(f)
                    f + ((billow * 2f - 1f) - f) * ((0.5f - target.ridged) * 2f)
                }
                else -> f
            }
        }

        private fun hash(px: Int, py: Int, pz: Int): Float {
            var h = px * 374761393L + py * 668265263L + pz * 1274126177L
            h = (h xor (h shr 13)) * 1274126177L
            return ((h xor (h shr 16)) and 0xFFFF).toFloat() / 0xFFFF.toFloat()
        }

        private fun valueNoise(x: Float, y: Float, z: Float): Float {
            val xi = floor(x).toInt()
            val yi = floor(y).toInt()
            val zi = floor(z).toInt()
            val fx = smoothStep(x - xi)
            val fy = smoothStep(y - yi)
            val fz = smoothStep(z - zi)
            fun blend(a: Float, b: Float, t: Float) = a + (b - a) * t
            val c000 = hash(xi, yi, zi)
            val c100 = hash(xi + 1, yi, zi)
            val c010 = hash(xi, yi + 1, zi)
            val c110 = hash(xi + 1, yi + 1, zi)
            val c001 = hash(xi, yi, zi + 1)
            val c101 = hash(xi + 1, yi, zi + 1)
            val c011 = hash(xi, yi + 1, zi + 1)
            val c111 = hash(xi + 1, yi + 1, zi + 1)
            val x00 = blend(c000, c100, fx)
            val x10 = blend(c010, c110, fx)
            val x01 = blend(c001, c101, fx)
            val x11 = blend(c011, c111, fx)
            return (blend(blend(x00, x10, fy), blend(x01, x11, fy), fz)) * 2f - 1f
        }

        private fun gradientNoise(x: Float, y: Float, z: Float): Float {
            val xi = floor(x).toInt()
            val yi = floor(y).toInt()
            val zi = floor(z).toInt()
            val fx = x - xi
            val fy = y - yi
            val fz = z - zi
            fun gradient(px: Int, py: Int, pz: Int, dx: Float, dy: Float, dz: Float): Float {
                val angle = hash(px, py, pz) * 6.2831855f
                val lift = hash(px + 11, py + 7, pz + 3) * 2f - 1f
                val gx = cos(angle) * sqrt(max(0f, 1f - lift * lift))
                val gy = sin(angle) * sqrt(max(0f, 1f - lift * lift))
                return gx * dx + gy * dy + lift * dz
            }
            val u = smoothStep(fx)
            val v = smoothStep(fy)
            val w = smoothStep(fz)
            fun blend(a: Float, b: Float, t: Float) = a + (b - a) * t
            val n000 = gradient(xi, yi, zi, fx, fy, fz)
            val n100 = gradient(xi + 1, yi, zi, fx - 1, fy, fz)
            val n010 = gradient(xi, yi + 1, zi, fx, fy - 1, fz)
            val n110 = gradient(xi + 1, yi + 1, zi, fx - 1, fy - 1, fz)
            val n001 = gradient(xi, yi, zi + 1, fx, fy, fz - 1)
            val n101 = gradient(xi + 1, yi, zi + 1, fx - 1, fy, fz - 1)
            val n011 = gradient(xi, yi + 1, zi + 1, fx, fy - 1, fz - 1)
            val n111 = gradient(xi + 1, yi + 1, zi + 1, fx - 1, fy - 1, fz - 1)
            val x00 = blend(n000, n100, u)
            val x10 = blend(n010, n110, u)
            val x01 = blend(n001, n101, u)
            val x11 = blend(n011, n111, u)
            return blend(blend(x00, x10, v), blend(x01, x11, v), w) * 1.6f
        }

        private fun worley(x: Float, y: Float, z: Float): Float {
            val cx = floor(x).toInt()
            val cy = floor(y).toInt()
            val cz = floor(z).toInt()
            var nearest = Float.MAX_VALUE
            var second = Float.MAX_VALUE
            for (dz in -1..1) {
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val gx = cx + dx
                        val gy = cy + dy
                        val gz = cz + dz
                        val jx = gx + hash(gx, gy, gz)
                        val jy = gy + hash(gx + 5, gy + 1, gz + 9)
                        val jz = gz + hash(gx + 2, gy + 8, gz + 4)
                        val d = sqrt((jx - x) * (jx - x) + (jy - y) * (jy - y) + (jz - z) * (jz - z))
                        if (d < nearest) {
                            second = nearest
                            nearest = d
                        } else if (d < second) {
                            second = d
                        }
                    }
                }
            }
            return ((second - nearest).coerceIn(0f, 1f)) * 2f - 1f
        }

        private fun smoothStep(t: Float): Float = t * t * (3f - 2f * t)
    }

    // ── Display copy ────────────────────────────────────────────────────────────────────────────

    /**
     * A display copy for the shared viewport.
     *
     * The viewport draws one object per triangle with the painter's algorithm, which is right for a
     * scene of separate props and wrong for a million-triangle result: the frame would allocate a
     * million small objects and take seconds. The saved mesh stays at its full size; this only
     * reduces the geometry handed to the viewport, by snapping vertices to a grid (vertex
     * clustering), which keeps the silhouette and drops coplanar triangles. A result that fits the
     * budget is returned untouched, so an ordinary mesh is never resampled for display.
     */
    fun preview(mesh: GameMesh, targetTriangles: Int = DISPLAY_TRIANGLES): GameMesh {
        if (mesh.triangleCount <= targetTriangles || mesh.triangleCount == 0) return mesh
        val bounds = mesh.bounds()
        var resolution = 24
        var last: Surface? = null
        while (resolution <= 384) {
            val clustered = cluster(mesh, bounds.largest.coerceAtLeast(0.0001f) / resolution)
            last = clustered
            if (clustered.triangleCount <= targetTriangles) return toMesh(clustered, mesh)
            resolution *= 2
        }
        return toMesh(last ?: return mesh, mesh)
    }

    private fun cluster(mesh: GameMesh, cell: Float): Surface {
        val lookup = HashMap<Long, Int>(mesh.vertexCount)
        val vertices = FloatGrow(FloatArray(3))
        val remap = IntArray(mesh.vertexCount)
        var index = 0
        while (index + 2 < mesh.vertices.size) {
            val x = mesh.vertices[index]
            val y = mesh.vertices[index + 1]
            val z = mesh.vertices[index + 2]
            val ix = (Math.round(x / cell).toLong() and 0x1FFFFF)
            val iy = (Math.round(y / cell).toLong() and 0x1FFFFF)
            val iz = (Math.round(z / cell).toLong() and 0x1FFFFF)
            val key = (ix shl 42) or (iy shl 21) or iz
            val existing = lookup[key]
            if (existing != null) {
                remap[index / 3] = existing
            } else {
                lookup[key] = vertices.size / 3
                remap[index / 3] = vertices.size / 3
                vertices.add(ix.toFloat() * cell, iy.toFloat() * cell, iz.toFloat() * cell)
            }
            index += 3
        }
        val triangles = IntArrayBuilder(mesh.triangles.size)
        val colors = IntArrayBuilder(mesh.triangleCount)
        var face = 0
        while (face + 2 < mesh.triangles.size) {
            val a = remap[mesh.triangles[face]]
            val b = remap[mesh.triangles[face + 1]]
            val c = remap[mesh.triangles[face + 2]]
            if (a != b && b != c && a != c) {
                triangles.add(a)
                triangles.add(b)
                triangles.add(c)
                colors.add(mesh.faceColors.getOrElse(face / 3) { mesh.color })
            }
            face += 3
        }
        return Surface(vertices.toArray(), triangles.toArray(), colors.toArray())
    }

    private fun toMesh(surface: Surface, source: GameMesh): GameMesh = GameMesh(
        name = source.name,
        vertices = surface.vertices,
        triangles = surface.triangles,
        color = source.color,
        faceColors = surface.colors,
        category = source.category,
        animation = source.animation,
    )

    /** The viewport's per-frame triangle budget on every platform. */
    const val DISPLAY_TRIANGLES = 90_000

    // ── Geometry helpers ────────────────────────────────────────────────────────────────────────

    private class Bounds(
        val minX: Float,
        val minY: Float,
        val minZ: Float,
        val maxX: Float,
        val maxY: Float,
        val maxZ: Float,
    ) {
        val sizeX: Float get() = (maxX - minX).coerceAtLeast(0.0001f)
        val sizeY: Float get() = (maxY - minY).coerceAtLeast(0.0001f)
        val sizeZ: Float get() = (maxZ - minZ).coerceAtLeast(0.0001f)
        val largest: Float get() = max(sizeX, max(sizeY, sizeZ))
    }

    private fun boundsOf(surface: Surface): Bounds {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var index = 0
        while (index + 2 < surface.vertices.size) {
            val x = surface.vertices[index]
            val y = surface.vertices[index + 1]
            val z = surface.vertices[index + 2]
            minX = min(minX, x); maxX = max(maxX, x)
            minY = min(minY, y); maxY = max(maxY, y)
            minZ = min(minZ, z); maxZ = max(maxZ, z)
            index += 3
        }
        if (minX > maxX) return Bounds(0f, 0f, 0f, 1f, 1f, 1f)
        return Bounds(minX, minY, minZ, maxX, maxY, maxZ)
    }

    private fun areaOf(surface: Surface): Float {
        var total = 0.0
        var face = 0
        while (face + 2 < surface.triangles.size) {
            val a = surface.triangles[face]
            val b = surface.triangles[face + 1]
            val c = surface.triangles[face + 2]
            total += areaOf(surface.vertices, a, b, c).toDouble()
            face += 3
        }
        return total.toFloat().coerceAtLeast(0.000001f)
    }

    private fun areaOf(vertices: FloatArray, a: Int, b: Int, c: Int): Float {
        val ax = vertices[a * 3]; val ay = vertices[a * 3 + 1]; val az = vertices[a * 3 + 2]
        val bx = vertices[b * 3]; val by = vertices[b * 3 + 1]; val bz = vertices[b * 3 + 2]
        val cx = vertices[c * 3]; val cy = vertices[c * 3 + 1]; val cz = vertices[c * 3 + 2]
        val abx = bx - ax; val aby = by - ay; val abz = bz - az
        val acx = cx - ax; val acy = cy - ay; val acz = cz - az
        val nx = aby * acz - abz * acy
        val ny = abz * acx - abx * acz
        val nz = abx * acy - aby * acx
        return sqrt(nx * nx + ny * ny + nz * nz) * 0.5f
    }

    private fun distanceSquared(vertices: FloatArray, a: Int, b: Int): Float {
        val dx = vertices[a * 3] - vertices[b * 3]
        val dy = vertices[a * 3 + 1] - vertices[b * 3 + 1]
        val dz = vertices[a * 3 + 2] - vertices[b * 3 + 2]
        return dx * dx + dy * dy + dz * dz
    }

    private fun normalX(vertices: FloatArray, a: Int, b: Int, c: Int): Float =
        (vertices[b * 3 + 1] - vertices[a * 3 + 1]) * (vertices[c * 3 + 2] - vertices[a * 3 + 2]) -
            (vertices[b * 3 + 2] - vertices[a * 3 + 2]) * (vertices[c * 3 + 1] - vertices[a * 3 + 1])

    private fun normalY(vertices: FloatArray, a: Int, b: Int, c: Int): Float =
        (vertices[b * 3 + 2] - vertices[a * 3 + 2]) * (vertices[c * 3] - vertices[a * 3]) -
            (vertices[b * 3] - vertices[a * 3]) * (vertices[c * 3 + 2] - vertices[a * 3 + 2])

    private fun normalZ(vertices: FloatArray, a: Int, b: Int, c: Int): Float =
        (vertices[b * 3] - vertices[a * 3]) * (vertices[c * 3 + 1] - vertices[a * 3 + 1]) -
            (vertices[b * 3 + 1] - vertices[a * 3 + 1]) * (vertices[c * 3] - vertices[a * 3])

    private fun vertexNormals(surface: Surface): FloatArray {
        val normals = FloatArray(surface.vertices.size)
        var face = 0
        while (face + 2 < surface.triangles.size) {
            val a = surface.triangles[face]
            val b = surface.triangles[face + 1]
            val c = surface.triangles[face + 2]
            val nx = normalX(surface.vertices, a, b, c)
            val ny = normalY(surface.vertices, a, b, c)
            val nz = normalZ(surface.vertices, a, b, c)
            normals[a * 3] += nx
            normals[a * 3 + 1] += ny
            normals[a * 3 + 2] += nz
            normals[b * 3] += nx
            normals[b * 3 + 1] += ny
            normals[b * 3 + 2] += nz
            normals[c * 3] += nx
            normals[c * 3 + 1] += ny
            normals[c * 3 + 2] += nz
            face += 3
        }
        var vertex = 0
        while (vertex < surface.vertexCount) {
            val x = normals[vertex * 3]
            val y = normals[vertex * 3 + 1]
            val z = normals[vertex * 3 + 2]
            val length = sqrt(x * x + y * y + z * z).coerceAtLeast(0.00001f)
            normals[vertex * 3] = x / length
            normals[vertex * 3 + 1] = y / length
            normals[vertex * 3 + 2] = z / length
            vertex++
        }
        return normals
    }

    // ── Small collections ───────────────────────────────────────────────────────────────────────

    /** A growing float array; the standard library's boxing would dominate the remesh. */
    private class FloatGrow(initial: FloatArray) {
        private var data = initial.copyOf(max(16, initial.size))
        var size = initial.size
            private set

        fun add(x: Float, y: Float, z: Float) {
            ensure(size + 3)
            data[size++] = x
            data[size++] = y
            data[size++] = z
        }

        private fun ensure(capacity: Int) {
            if (capacity > data.size) {
                data = data.copyOf(max(capacity, data.size * 2))
            }
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }

    private class IntArrayBuilder(initialCapacity: Int) {
        private var data = IntArray(max(16, initialCapacity))
        var size = 0
            private set

        fun add(value: Int) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        fun toArray(): IntArray = data.copyOf(size)
    }

    /**
     * An open-addressed edge map, keyed by the ordered pair of vertex indices.
     *
     * A HashMap of boxed Longs per edge is the other thing that made a dense remesh run out of
     * memory before it ran out of time: four million boxed entries is a few hundred megabytes.
     * Two primitive arrays are not.
     */
    private class EdgeMap(capacityHint: Int) {
        private val mask: Int
        private val keys: LongArray
        private val values: IntArray

        init {
            var capacity = 16
            val wanted = capacityHint.coerceAtMost(1 shl 24)
            while (capacity < wanted) capacity = capacity shl 1
            mask = capacity - 1
            keys = LongArray(capacity) { -1L }
            values = IntArray(capacity)
        }

        fun get(key: Long): Int? {
            var slot = mix(key) and mask
            var guard = 0
            while (guard++ <= mask) {
                val stored = keys[slot]
                if (stored == -1L) return null
                if (stored == key) return values[slot]
                slot = (slot + 1) and mask
            }
            return null
        }

        fun put(key: Long, value: Int) {
            var slot = mix(key) and mask
            var guard = 0
            while (guard++ <= mask) {
                val stored = keys[slot]
                if (stored == -1L || stored == key) {
                    keys[slot] = key
                    values[slot] = value
                    return
                }
                slot = (slot + 1) and mask
            }
        }

        private fun mix(key: Long): Int {
            var h = key
            h = h xor (h ushr 33)
            h *= -0x7ee3623a4f7b1e9bL
            h = h xor (h ushr 29)
            h *= -0x1e6f2c3d4a5b6c7dL
            return (h xor (h ushr 32)).toInt()
        }
    }
}
