package com.prism.launcher.aether

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import com.prism.core.json.JSONObject
import com.prism.launcher.PrismLogger
import com.prism.launcher.aether.look.CityGen
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max

/**
 * Aether's city on the phone: the modules modelled in Blender (tools/aether/city), instanced by the thousand round
 * her as [CityGen] lays them out, chunk by chunk, without end.
 *
 * What it costs is spent where it shows. Each instance is drawn at a level of detail by its distance from her: the full
 * module (a stone window bay is six thousand vertices: rusticated blocks, a 25 cm reveal, a profiled sill, sashes, a
 * room behind) within 25 m, decimated versions to 140 m, and beyond that -- where a bay is a few pixels -- a single quad
 * painted from the bay's description (CITY_FAR_*). Small props fade out with distance; chunks outside the view are
 * skipped. Surfaces are physically based: scanned texture sets (Poly Haven, CC0) mapped tri-planar at real scale with
 * their normals and roughness, lit by the sun (with the buildings' own shadows, from a wide shadow map) and by the
 * photographed sky the city stands under (day, or dusk with the rooms and lamps on). No traffic: the streets are hers.
 *
 * All GL work is on the renderer's thread; chunk generation and level-of-detail sorting run on a worker.
 */
internal class AetherCity(private val context: Context) {

    // ── The library ─────────────────────────────────────────────────────────

    private class Lod(val indexOffset: Int, val opaque: Int, val glass: Int)

    private class Library(
        val vertices: FloatArray, val indices: IntArray, val lods: List<List<Lod>>,
        val matA: FloatArray, val matB: FloatArray, val sets: List<String>,
    )

    @Volatile private var library: Library? = null
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "AetherCity").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private var loadStarted = false

    private fun load() {
        if (loadStarted) return
        loadStarted = true
        worker.execute {
            runCatching {
                val dir = "3dmodels/city/"
                val meta = JSONObject(context.assets.open(dir + "modules.json").bufferedReader().readText())
                val packed = context.assets.open(dir + "modules.bin").use { it.readBytes() }
                val raw = java.util.zip.InflaterInputStream(packed.inputStream()).use { it.readBytes() }
                val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                val nv = b.int; val ni = b.int
                val v = FloatArray(nv * 9).also { b.asFloatBuffer().get(it) }
                b.position(8 + v.size * 4)
                val idx = IntArray(ni).also { b.asIntBuffer().get(it) }
                val mats = meta.getJSONArray("materials")
                val a = FloatArray(48 * 4); val bb = FloatArray(48 * 4)
                for (k in 0 until mats.length()) {
                    val m = mats.getJSONObject(k)
                    val tint = m.getJSONArray("tint")
                    a[k * 4] = tint.getDouble(0).toFloat(); a[k * 4 + 1] = tint.getDouble(1).toFloat(); a[k * 4 + 2] = tint.getDouble(2).toFloat()
                    a[k * 4 + 3] = m.getInt("layer").toFloat()
                    bb[k * 4] = m.getDouble("scale").toFloat(); bb[k * 4 + 1] = m.getDouble("rough").toFloat(); bb[k * 4 + 2] = m.getDouble("metal").toFloat()
                    bb[k * 4 + 3] = KINDS.indexOf(m.getString("kind")).coerceAtLeast(0).toFloat()
                }
                val mods = meta.getJSONArray("modules")
                val lods = List(mods.length()) { k ->
                    val ls = mods.getJSONObject(k).getJSONArray("lods")
                    List(ls.length()) { j -> ls.getJSONObject(j).let { Lod(it.getInt("indexOffset"), it.getInt("opaque"), it.getInt("glass")) } }
                }
                val setsJ = meta.getJSONArray("textureSets")
                val sets = List(setsJ.length()) { setsJ.getString(it) }
                library = Library(v, idx, lods, a, bb, sets)
                // Texture sets (2K scans, ETC2 with their mips) and skies (8K, ETC2 RGBM), read here; uploaded on the GL thread.
                sets.forEach { s ->
                    compressed[dir + "tex_${s}_c.ptx"] = Ptx.read(context.assets.open(dir + "tex_${s}_c.ptx"))
                    compressed[dir + "tex_${s}_n.ptx"] = Ptx.read(context.assets.open(dir + "tex_${s}_n.ptx"))
                }
                // The sun taken out of each sky, measured (city_tex.env_stacks): its irradiance and the sky's level.
                runCatching {
                    val env = JSONObject(context.assets.open(dir + "env_city.json").bufferedReader().readText())
                    for ((i, mood) in listOf("day", "dusk").withIndex()) env.optJSONObject(mood)?.let { o ->
                        val sun = o.getJSONArray("sun")
                        sunLum[i] = 0.2126f * sun.getDouble(0).toFloat() + 0.7152f * sun.getDouble(1).toFloat() + 0.0722f * sun.getDouble(2).toFloat()
                        skyLum[i] = o.getDouble("sky").toFloat()
                        o.optJSONArray("dir")?.let { d -> sunDir[i] = floatArrayOf(d.getDouble(0).toFloat(), d.getDouble(1).toFloat(), d.getDouble(2).toFloat()) }
                    }
                }.onFailure { PrismLogger.logError(TAG, "No measured sun for the city: using the studio key", it) }
                for (mood in listOf("day", "dusk")) {
                    decoded[dir + "env_city_$mood.png"] = decode(dir + "env_city_$mood.png")
                    compressed[dir + "sky_city_$mood.ptx"] = Ptx.read(context.assets.open(dir + "sky_city_$mood.ptx"))
                }
            }.onFailure { PrismLogger.logError(TAG, "The city's library did not load: drawing her without it", it) }
        }
    }

    private val decoded = ConcurrentHashMap<String, Bitmap>()
    private val compressed = ConcurrentHashMap<String, Ptx>()

    /** The two skies and two environments the city ships: day, then dusk (the shader's order). */
    private val MOODS = listOf("day", "dusk")

    /**
     * A compressed texture as tools/aether/city/city_tex.py writes it (write_ptx): "PTX2", width, height, levels,
     * format (0 ETC2 RGB8, 1 ETC2 RGBA8), then each level's blocks after its byte count.
     */
    class Ptx(val width: Int, val height: Int, val format: Int, val levels: List<ByteBuffer>) {
        val glFormat: Int get() = if (format == 1) GL_COMPRESSED_RGBA8_ETC2_EAC else GL_COMPRESSED_RGB8_ETC2

        companion object {
            const val GL_COMPRESSED_RGB8_ETC2 = 0x9274
            const val GL_COMPRESSED_RGBA8_ETC2_EAC = 0x9278

            fun read(stream: java.io.InputStream): Ptx = stream.use { input ->
                val d = java.io.DataInputStream(java.io.BufferedInputStream(input, 1 shl 16))
                val magic = ByteArray(4).also { d.readFully(it) }
                require(String(magic, Charsets.US_ASCII) == "PTX2") { "not a .ptx" }
                fun int() = Integer.reverseBytes(d.readInt())
                val w = int(); val h = int(); val n = int(); val fmt = int()
                val levels = List(n) {
                    val size = int()
                    val bytes = ByteArray(size).also { d.readFully(it) }
                    ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()).put(bytes).also { it.position(0) }
                }
                Ptx(w, h, fmt, levels)
            }
        }
    }

    private fun decode(path: String): Bitmap = context.assets.open(path).use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPremultiplied = false; inScaled = false })!!
    }

    // ── GL resources ────────────────────────────────────────────────────────

    private var program = 0
    private var farProgram = 0
    private var shadowProgram = 0
    private var vbo = 0
    private var ibo = 0
    private var quad = 0
    private var colourArray = 0
    private var normalArray = 0
    private val env = IntArray(2)
    private val sky = IntArray(2)
    private var shadowTex = 0
    private var shadowFbo = 0
    val shadowMatrix = FloatArray(16)
    private val lightVp = FloatArray(16)

    /** Whether everything is uploaded and the city can draw. */
    val ready: Boolean get() = program != 0 && colourArray != 0

    /** Forgets every GL name (a new context). */
    fun contextLost() {
        program = 0; farProgram = 0; shadowProgram = 0; vbo = 0; ibo = 0; quad = 0; colourArray = 0; normalArray = 0
        env.fill(0); sky.fill(0); shadowTex = 0; shadowFbo = 0; maxAnisotropy = -1f
        chunks.clear(); requested.clear(); readyChunks.clear(); wanted.clear()
        locations.clear(); attributes.clear(); shadowDirty = true; wantAt[0] = Float.NaN
    }

    /** Uploads whatever has finished loading; call each frame before drawing. Returns [ready]. */
    fun prepare(compile: (String, String) -> Int): Boolean {
        load()
        val lib = library ?: return false
        if (program == 0) {
            program = compile(AetherScanShaders.CITY_VERTEX, AetherScanShaders.CITY_FRAGMENT)
            farProgram = compile(AetherScanShaders.CITY_FAR_VERTEX, AetherScanShaders.CITY_FAR_FRAGMENT)
            shadowProgram = compile(AetherScanShaders.CITY_SHADOW_VERTEX, AetherScanShaders.SHADOW_FRAGMENT)
            vbo = buffer(GLES30.GL_ARRAY_BUFFER, floatBuffer(lib.vertices), lib.vertices.size * 4)
            ibo = buffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, intBuffer(lib.indices), lib.indices.size * 4)
            quad = buffer(GLES30.GL_ARRAY_BUFFER, floatBuffer(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)), 32)
        }
        if (colourArray == 0) {
            val dir = "3dmodels/city/"
            val colours = lib.sets.map { compressed[dir + "tex_${it}_c.ptx"] ?: return false }
            val normals = lib.sets.map { compressed[dir + "tex_${it}_n.ptx"] ?: return false }
            // All of it, or none of it. [load] fills these maps from its own thread -- publishing a
            // mood's env bitmap before it has read that mood's sky -- so looking them up one at a
            // time was a frame that uploaded the day env, recycled its bitmap, found no sky yet and
            // returned false; the next frame then handed GLUtils a recycled bitmap and the app died
            // the instant the city first appeared. Wait for the whole set instead.
            val envs = MOODS.map { decoded[dir + "env_city_$it.png"] ?: return false }
            val skies = MOODS.map { compressed[dir + "sky_city_$it.ptx"] ?: return false }
            for (i in MOODS.indices) {
                env[i] = texture2d(envs[i], repeat = true)
                sky[i] = skyTexture(skies[i])
            }
            colourArray = textureArray(colours)
            normalArray = textureArray(normals)
            decoded.clear(); compressed.clear()
        }
        return ready
    }

    private val sunLum = floatArrayOf(Float.NaN, Float.NaN)
    private val skyLum = floatArrayOf(Float.NaN, Float.NaN)
    private val sunDir = arrayOfNulls<FloatArray>(2)

    /** Where the photographed sun is (her unturned frame, unit vector towards it), or null. */
    fun sunDirection(night: Boolean): FloatArray? = sunDir[if (night) 1 else 0]

    /** The sun's measured irradiance (luminance, the sky's units) and the sky's median radiance, or null if unknown. */
    fun sun(night: Boolean): Float? = sunLum[if (night) 1 else 0].takeIf { !it.isNaN() }
    fun skyLevel(night: Boolean): Float? = skyLum[if (night) 1 else 0].takeIf { !it.isNaN() }

    /** The photographed sky's light (for her too), and the sky itself: [night] picks dusk. */
    fun environment(night: Boolean): Int = env[if (night) 1 else 0]
    fun skyTexture(night: Boolean): Int = sky[if (night) 1 else 0]

    // ── Chunks ──────────────────────────────────────────────────────────────

    private class Range(val module: Int, val lod: Int, val start: Int, val count: Int)

    private class ChunkGpu(
        val cx: Int, val cy: Int, val ground: Int, val groundIbo: Int, val groundCount: Int,
        val instances: Int, val ranges: List<Range>, val farStart: Int, val farCount: Int, val top: Float, val sortedAt: FloatArray,
    )

    private class Sorted(val chunk: CityGen.Chunk, val order: FloatArray, val ranges: List<Range>, val farStart: Int, val farCount: Int, val top: Float, val at: FloatArray)

    private val chunks = HashMap<Pair<Int, Int>, ChunkGpu>()
    private val lastPlan = FloatArray(2)
    private val raw = ConcurrentHashMap<Pair<Int, Int>, CityGen.Chunk>()
    private val requested = HashSet<Pair<Int, Int>>()
    private val wanted = HashSet<Pair<Int, Int>>()
    private val wantAt = floatArrayOf(Float.NaN, Float.NaN)
    @Volatile private var streamSeed = Long.MIN_VALUE
    private val readyChunks = ConcurrentLinkedQueue<Sorted>()

    /**
     * Keeps the chunks round plan point (px, py) generated, sorted by level of detail from there, uploaded (a couple a
     * frame), and drops the far ones. A chunk is re-sorted when she has walked [RESORT] metres from where it was sorted.
     */
    fun stream(px: Float, py: Float, seed: Long) {
        // Another city (a meshnet's server's): everything built for the old one goes.
        if (seed != streamSeed) {
            streamSeed = seed
            for (c in chunks.values) free(c)
            chunks.clear(); raw.clear(); requested.clear(); readyChunks.clear(); wanted.clear()
            wantAt[0] = Float.NaN; shadowDirty = true
        }
        lastPlan[0] = px; lastPlan[1] = py
        // The wanted set only changes as she walks: recomputed every metre, not every frame (no garbage while she stands).
        if (!(hypot(wantAt[0] - px, wantAt[1] - py) < 1f)) {
            wantAt[0] = px; wantAt[1] = py
            wanted.clear(); wanted.addAll(CityGen.around(px, py, RADIUS))
            for (k in wanted) {
                val have = chunks[k]
                val stale = have != null && hypot(have.sortedAt[0] - px, have.sortedAt[1] - py) > RESORT
                if ((have == null || stale) && requested.add(k)) {
                    worker.execute {
                        if (seed != streamSeed) return@execute
                        val c = raw.getOrPut(k) { CityGen.chunk(k.first, k.second, seed) }
                        if (seed == streamSeed) readyChunks.add(sort(c, px, py))
                    }
                }
            }
            val it = chunks.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.key !in wanted) { free(e.value); raw.remove(e.key); it.remove(); shadowDirty = true }
            }
        }
        // Uploads: one a frame once the city is up (a frame's budget is the point), several while it first fills.
        val budget = if (chunks.size < 4) 4 else 1
        for (n in 0 until budget) {
            val s = readyChunks.poll() ?: break
            val k = s.chunk.cx to s.chunk.cy
            requested.remove(k)
            if (k !in wanted) continue
            chunks.remove(k)?.let { free(it) }
            chunks[k] = upload(s)
            shadowDirty = true
        }
    }

    /** Distance bands, metres: (full, decimated, coarse, beyond = far quads for facades / nothing for props). */
    private fun bands(module: Int): FloatArray = when (module) {
        in FACADES -> BAND_FACADE
        12, 20 -> BAND_TREE
        9, 10 -> BAND_ROOF
        else -> BAND_PROP
    }

    /** One chunk's instances in draw order: grouped by (level of detail, module), far facade quads last. */
    private fun sort(c: CityGen.Chunk, px: Float, py: Float): Sorted {
        val f = CityGen.INSTANCE_FLOATS
        val n = c.instanceCount
        val bucket = IntArray(n)
        val lodOf = IntArray(n)
        var top = 0f
        val homeX = CityGen.HOME[0]; val homeY = CityGen.HOME[1]
        for (i in 0 until n) {
            val m = c.instances[i * f].toInt()
            // Instance positions are app space: plan = (x + home.x, home.y - z).
            val ix = c.instances[i * f + 1] + homeX; val iy = homeY - c.instances[i * f + 3]
            top = max(top, c.instances[i * f + 2] + 12f)
            val d = hypot(ix - px, iy - py)
            val b = bands(m)
            val lod = when { d < b[0] -> 0; d < b[1] -> 1; d < b[2] -> 2; d < b[3] -> 3; else -> -1 }
            lodOf[i] = lod
            bucket[i] = if (lod < 0) -1 else if (lod == 3) 3 * 64 + m else lod * 64 + m
        }
        val order = (0 until n).filter { bucket[it] >= 0 }.sortedBy { bucket[it] }
        val out = FloatArray(order.size * f)
        val ranges = ArrayList<Range>()
        var farStart = order.size; var farCount = 0
        var i = 0
        while (i < order.size) {
            val b = bucket[order[i]]
            var j = i
            while (j < order.size && bucket[order[j]] == b) { c.instances.copyInto(out, j * f, order[j] * f, order[j] * f + f); j++ }
            if (b >= 3 * 64) { if (farStart == order.size) farStart = i; farCount += j - i }
            else ranges += Range(b % 64, b / 64, i, j - i)
            i = j
        }
        return Sorted(c, out, ranges, farStart, farCount, top, floatArrayOf(px, py))
    }

    private fun upload(s: Sorted): ChunkGpu {
        val g = s.chunk
        return ChunkGpu(
            g.cx, g.cy,
            buffer(GLES30.GL_ARRAY_BUFFER, floatBuffer(g.ground), g.ground.size * 4),
            buffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, intBuffer(g.groundIndices), g.groundIndices.size * 4), g.groundIndices.size,
            buffer(GLES30.GL_ARRAY_BUFFER, floatBuffer(s.order), max(4, s.order.size * 4)), s.ranges, s.farStart, s.farCount, s.top, s.at,
        )
    }

    private fun free(c: ChunkGpu) = GLES30.glDeleteBuffers(3, intArrayOf(c.ground, c.groundIbo, c.instances), 0)

    // ── Drawing ─────────────────────────────────────────────────────────────

    /**
     * The city's sun shadows: an orthographic view down [keyDir] over a [SHADOW_SPAN]-metre square round her. The
     * casters are the nearby chunks' building masses -- the cores and roof slabs in each chunk's ground mesh -- which
     * is what throws a street into shade; facade relief would cost millions of vertices for no visible difference at
     * this map's resolution. [cityModel] places the city in the world; ([atX], [atZ]) is where she stands in the
     * city's own frame (app space: where she has walked to).
     */
    fun shadowPass(cityModel: FloatArray, keyDir: FloatArray, atX: Float, atZ: Float) {
        if (!ready) return
        if (shadowFbo == 0) createShadowMap()
        if (shadowFbo == 0) return
        // The map is drawn in the city's own frame round a point snapped to a 4 m grid, so turning the camera never
        // redraws it and walking only does every few metres (and the texels stay put: no shimmer along the edges).
        val sx = Math.round(atX / SNAP) * SNAP
        val sz = Math.round(atZ / SNAP) * SNAP
        if (shadowDirty || sx != shadowAt[0] || sz != shadowAt[1]) {
            shadowAt[0] = sx; shadowAt[1] = sz; shadowDirty = false
            val dist = 400f
            Matrix.setLookAtM(sView, 0, sx + keyDir[0] * dist, keyDir[1] * dist, sz + keyDir[2] * dist, sx, 0f, sz, 0f, 1f, 0f)
            val h = SHADOW_SPAN / 2
            Matrix.orthoM(sProj, 0, -h, h, -h, h, 1f, dist * 2.2f)
            Matrix.multiplyMM(lightVp, 0, sProj, 0, sView, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
            GLES30.glViewport(0, 0, SHADOW_SIZE, SHADOW_SIZE)
            GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
            GLES30.glColorMask(false, false, false, false)
            GLES30.glUseProgram(shadowProgram)
            GLES30.glUniformMatrix4fv(loc(shadowProgram, "uMvp"), 1, false, lightVp, 0)
            for (ch in chunks.values) {
                if (CityGen.distanceTo(ch.cx, ch.cy, lastPlan[0], lastPlan[1]) > SHADOW_SPAN * 0.6f) continue
                groundDraw(shadowProgram, ch)
            }
            unbind(shadowProgram)
            GLES30.glColorMask(true, true, true, true)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
        // World -> the map: back through the city's placement (her orbit and walk), then the light.
        Matrix.invertM(sInv, 0, cityModel, 0)
        Matrix.multiplyMM(sTmp, 0, lightVp, 0, sInv, 0)
        Matrix.multiplyMM(shadowMatrix, 0, BIAS, 0, sTmp, 0)
    }

    private var shadowDirty = true
    private val shadowAt = floatArrayOf(Float.NaN, Float.NaN)
    private val sView = FloatArray(16)
    private val sProj = FloatArray(16)
    private val sInv = FloatArray(16)
    private val sTmp = FloatArray(16)

    /** Binds the city's shadow map and matrix to [program] (hers too: the buildings shade her). */
    fun shadowUniforms(program: Int, unit: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glUniform1i(loc(program, "uCityShadow"), unit)
        GLES30.glUniformMatrix4fv(loc(program, "uCityShadowMat"), 1, false, shadowMatrix, 0)
        GLES30.glUniform1f(loc(program, "uCityShadowOn"), if (shadowTex != 0 && ready) 1f else 0f)
        GLES30.glUniform2f(loc(program, "uCityShadowTexel"), 1f / SHADOW_SIZE, 1f / SHADOW_SIZE)
    }

    /**
     * Draws the city: ground, modules (opaque), far facades, then glass blended over the rooms. [setup] sets a program's
     * shared uniforms (lighting, style, her shadow map...); [mvp] and [model] place the city.
     */
    fun draw(mvp: FloatArray, model: FloatArray, normalMatrix: FloatArray, night: Float, fog: Float, setup: (Int) -> Unit) {
        if (!ready) return
        val lib = library!!
        val visible = visibleList
        visible.clear()
        for (ch in chunks.values) if (inView(ch, mvp)) visible += ch
        // Opaque: ground, then every (module, level) range.
        GLES30.glUseProgram(program)
        setup(program)
        uniforms(program, mvp, model, normalMatrix, night, fog, lib)
        GLES30.glUniform1f(loc(program, "uGlassPass"), 0f)
        for (ch in visible) {
            groundDraw(program, ch)
        }
        bindModules(program)
        for (ch in visible) {
            bindInstances(program, ch.instances)
            for (r in ch.ranges) {
                val lod = lib.lods[r.module][r.lod]
                if (lod.opaque > 0) instanced(program, ch.instances, r.start, lod.indexOffset, lod.opaque, r.count)
            }
        }
        unbind(program)
        // Far facades: a quad each.
        GLES30.glUseProgram(farProgram)
        setup(farProgram)
        uniforms(farProgram, mvp, model, normalMatrix, night, fog, lib)
        GLES30.glUniform4fv(loc(farProgram, "uFarA"), 32, FAR_A, 0)
        GLES30.glUniform4fv(loc(farProgram, "uFarB"), 32, FAR_B, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        val corner = attr(farProgram, A_CORNER) ?: 0
        GLES30.glEnableVertexAttribArray(corner)
        GLES30.glVertexAttribPointer(corner, 2, GLES30.GL_FLOAT, false, 8, 0)
        for (ch in visible) {
            if (ch.farCount == 0) continue
            bindInstances(farProgram, ch.instances, ch.farStart)
            GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, ch.farCount)
        }
        GLES30.glDisableVertexAttribArray(corner)
        unbind(farProgram)
        // Glass, over everything behind it.
        GLES30.glUseProgram(program)
        GLES30.glUniform1f(loc(program, "uGlassPass"), 1f)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        bindModules(program)
        for (ch in visible) {
            bindInstances(program, ch.instances)
            for (r in ch.ranges) {
                val lod = lib.lods[r.module][r.lod]
                if (lod.glass > 0) instanced(program, ch.instances, r.start, lod.indexOffset + lod.opaque, lod.glass, r.count)
            }
        }
        unbind(program)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private val visibleList = ArrayList<ChunkGpu>()

    private fun uniforms(p: Int, mvp: FloatArray, model: FloatArray, normalMatrix: FloatArray, night: Float, fog: Float, lib: Library) {
        GLES30.glUniformMatrix4fv(loc(p, "uMvp"), 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(loc(p, "uModel"), 1, false, model, 0)
        GLES30.glUniformMatrix3fv(loc(p, "uNormalMatrix"), 1, false, normalMatrix, 0)
        GLES30.glUniform4fv(loc(p, "uMatA"), 48, lib.matA, 0)
        GLES30.glUniform4fv(loc(p, "uMatB"), 48, lib.matB, 0)
        GLES30.glUniform1f(loc(p, "uNight"), night)
        GLES30.glUniform1f(loc(p, "uFog"), fog)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE10)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, colourArray)
        GLES30.glUniform1i(loc(p, "uCityColour"), 10)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE11)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, normalArray)
        GLES30.glUniform1i(loc(p, "uCityNormal"), 11)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun groundDraw(p: Int, ch: ChunkGpu) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ch.ground)
        vertexAttribs(p)
        // The ground is not instanced: a neutral instance as constant attributes.
        attr(p, I_A)?.let { GLES30.glDisableVertexAttribArray(it); GLES30.glVertexAttrib4f(it, 0f, 0f, 0f, 0f) }
        attr(p, I_B)?.let { GLES30.glDisableVertexAttribArray(it); GLES30.glVertexAttrib4f(it, 1f, 1f, 1f, 0.5f) }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ch.groundIbo)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, ch.groundCount, GLES30.GL_UNSIGNED_INT, 0)
        for (n in 0 until 4) attr(p, n)?.let { GLES30.glDisableVertexAttribArray(it) }
    }

    private fun bindModules(p: Int) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        vertexAttribs(p)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
    }

    private fun vertexAttribs(p: Int) {
        var off = 0
        for (n in 0 until 4) {
            val size = VERTEX_SIZES[n]
            attr(p, n)?.let { a ->
                GLES30.glEnableVertexAttribArray(a)
                GLES30.glVertexAttribPointer(a, size, GLES30.GL_FLOAT, false, 36, off * 4)
                GLES30.glVertexAttribDivisor(a, 0)
            }
            off += size
        }
    }

    private var boundInstances = 0

    private fun bindInstances(p: Int, buffer: Int, start: Int = 0) {
        boundInstances = buffer
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        val base = start * CityGen.INSTANCE_FLOATS * 4
        attr(p, I_MODULE)?.let { GLES30.glEnableVertexAttribArray(it); GLES30.glVertexAttribPointer(it, 1, GLES30.GL_FLOAT, false, 36, base); GLES30.glVertexAttribDivisor(it, 1) }
        attr(p, I_A)?.let { GLES30.glEnableVertexAttribArray(it); GLES30.glVertexAttribPointer(it, 4, GLES30.GL_FLOAT, false, 36, base + 4); GLES30.glVertexAttribDivisor(it, 1) }
        attr(p, I_B)?.let { GLES30.glEnableVertexAttribArray(it); GLES30.glVertexAttribPointer(it, 4, GLES30.GL_FLOAT, false, 36, base + 20); GLES30.glVertexAttribDivisor(it, 1) }
    }

    /** One (module, level) range of a chunk's instances: re-points the instance attributes at its first instance. */
    private fun instanced(p: Int, buffer: Int, start: Int, indexOffset: Int, count: Int, instances: Int) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        val base = start * CityGen.INSTANCE_FLOATS * 4
        attr(p, I_A)?.let { GLES30.glVertexAttribPointer(it, 4, GLES30.GL_FLOAT, false, 36, base + 4) }
        attr(p, I_B)?.let { GLES30.glVertexAttribPointer(it, 4, GLES30.GL_FLOAT, false, 36, base + 20) }
        GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_INT, indexOffset * 4, instances)
    }

    private fun unbind(p: Int) {
        for (n in 0 until ATTRIBUTES.size) attr(p, n)?.let {
            GLES30.glVertexAttribDivisor(it, 0); GLES30.glDisableVertexAttribArray(it)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    /** A chunk's box -- its block, ground to its tallest roof -- against the view: skipped when all eight corners lie outside one clip plane. */
    private fun inView(ch: ChunkGpu, mvp: FloatArray): Boolean {
        val x0 = ch.cx * CityGen.CHUNK_X - CityGen.HOME[0]; val x1 = x0 + CityGen.CHUNK_X
        val z1 = CityGen.HOME[1] - ch.cy * CityGen.CHUNK_Y; val z0 = z1 - CityGen.CHUNK_Y
        val out = clipCount
        out.fill(0)
        val p = clipP; val q = clipQ
        for (k in 0 until 8) {
            q[0] = if (k and 1 == 0) x0 else x1; q[1] = if (k and 2 == 0) -1f else ch.top; q[2] = if (k and 4 == 0) z0 else z1; q[3] = 1f
            Matrix.multiplyMV(p, 0, mvp, 0, q, 0)
            if (p[0] < -p[3]) out[0]++; if (p[0] > p[3]) out[1]++
            if (p[1] < -p[3]) out[2]++; if (p[1] > p[3]) out[3]++
            if (p[2] < -p[3]) out[4]++; if (p[2] > p[3]) out[5]++
        }
        for (c in out) if (c == 8) return false
        return true
    }

    private val clipCount = IntArray(6)
    private val clipP = FloatArray(4)
    private val clipQ = FloatArray(4)

    // ── GL helpers ──────────────────────────────────────────────────────────

    /** Uniform locations by program, then name: a hit allocates nothing (the old Long keys boxed on every call). */
    private val locations = android.util.SparseArray<HashMap<String, Int>>()
    /** Attribute locations by program: [ATTRIBUTES] order, -1 for absent. */
    private val attributes = android.util.SparseArray<IntArray>()

    private fun loc(p: Int, name: String): Int {
        val m = locations.get(p) ?: HashMap<String, Int>().also { locations.put(p, it) }
        return m[name] ?: GLES30.glGetUniformLocation(p, name).also { m[name] = it }
    }

    private fun attr(p: Int, index: Int): Int? {
        val a = attributes.get(p) ?: IntArray(ATTRIBUTES.size) { GLES30.glGetAttribLocation(p, ATTRIBUTES[it]) }.also { attributes.put(p, it) }
        return a[index].takeIf { it >= 0 }
    }

    private fun floatBuffer(a: FloatArray) = ByteBuffer.allocateDirect(max(4, a.size * 4)).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }
    private fun intBuffer(a: IntArray) = ByteBuffer.allocateDirect(max(4, a.size * 4)).order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(a); position(0) }

    private fun buffer(target: Int, data: java.nio.Buffer, bytes: Int): Int {
        val b = IntArray(1)
        GLES30.glGenBuffers(1, b, 0)
        GLES30.glBindBuffer(target, b[0])
        GLES30.glBufferData(target, max(4, bytes), data, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(target, 0)
        return b[0]
    }

    private fun texture2d(bitmap: Bitmap, repeat: Boolean): Int {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        val wrap = if (repeat) GLES30.GL_REPEAT else GLES30.GL_CLAMP_TO_EDGE
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        // The bitmap is not recycled here: [prepare] may be re-entered after a failed upload (a GL
        // error, an out-of-memory on the 8K skies), and a recycled bitmap cannot be uploaded twice.
        // Ownership stays with [decoded], which drops every bitmap once the whole set has uploaded.
        return t[0]
    }

    /**
     * The scanned sets as one mipmapped, ETC2-compressed 2D texture array (one layer each), sampled tri-planar, with
     * the strongest anisotropic filtering the GPU offers: streets and facades seen at a glancing angle stay sharp
     * instead of smearing into the next mip.
     */
    private fun textureArray(sets: List<Ptx>): Int {
        val first = sets[0]
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, t[0])
        val levels = sets.minOf { it.levels.size }
        GLES30.glTexStorage3D(GLES30.GL_TEXTURE_2D_ARRAY, levels, first.glFormat, first.width, first.height, sets.size)
        for ((layer, p) in sets.withIndex()) {
            var w = first.width; var h = first.height
            for (l in 0 until levels) {
                val data = p.levels[l]
                GLES30.glCompressedTexSubImage3D(GLES30.GL_TEXTURE_2D_ARRAY, l, 0, 0, layer, w, h, 1, first.glFormat, data.capacity(), data)
                w = max(1, w / 2); h = max(1, h / 2)
            }
        }
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MAX_LEVEL, levels - 1)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        anisotropy(GLES30.GL_TEXTURE_2D_ARRAY)
        return t[0]
    }

    /** An 8K sky: one compressed level, linear (it is only ever magnified), wrapping round the horizon. */
    private fun skyTexture(p: Ptx): Int {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        val data = p.levels[0]
        GLES30.glCompressedTexImage2D(GLES30.GL_TEXTURE_2D, 0, p.glFormat, p.width, p.height, 0, data.capacity(), data)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, 0)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private var maxAnisotropy = -1f

    private fun anisotropy(target: Int) {
        if (maxAnisotropy < 0f) {
            val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
            maxAnisotropy = if ("GL_EXT_texture_filter_anisotropic" in ext) {
                FloatArray(1).also { GLES30.glGetFloatv(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, it, 0) }[0]
            } else 0f
        }
        if (maxAnisotropy > 1f) GLES30.glTexParameterf(target, GL_TEXTURE_MAX_ANISOTROPY_EXT, maxAnisotropy.coerceAtMost(16f))
    }

    private fun createShadowMap() {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, SHADOW_SIZE, SHADOW_SIZE, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES30.GL_LEQUAL)
        val f = IntArray(1)
        GLES30.glGenFramebuffers(1, f, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, t[0], 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        val ok = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (!ok) {
            PrismLogger.logError(TAG, "City shadow framebuffer incomplete: drawing the city without its shadows", null)
            GLES30.glDeleteFramebuffers(1, f, 0); GLES30.glDeleteTextures(1, t, 0)
            return
        }
        shadowTex = t[0]; shadowFbo = f[0]
    }

    companion object {
        private const val TAG = "AetherCity"
        /** How far round her the city is built; fog takes its edge. */
        const val RADIUS = 300f
        /** She has walked this far from where a chunk's levels of detail were sorted: sort again. */
        const val RESORT = 15f
        const val SHADOW_SIZE = 2048
        const val SHADOW_SPAN = 220f
        val KINDS = listOf("opaque", "glass", "leaf", "lamp", "room", "head", "tail", "signal", "paint", "interior")
        val FACADES = CityGen.FAR.keys
        /** Attributes by index: the module vertex (0..3), the instance (4..6), the far quad's corner (7). */
        private val ATTRIBUTES = arrayOf("aPos", "aNormal", "aUv", "aMat", "iModule", "iA", "iB", "aCorner")
        private val VERTEX_SIZES = intArrayOf(3, 3, 2, 1)
        private const val I_MODULE = 4
        private const val I_A = 5
        private const val I_B = 6
        private const val A_CORNER = 7
        private const val SNAP = 4f
        private const val GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE
        private const val GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FF
        /** The share of the full equirect's height the 8K sky covers (zenith to 15 degrees below the horizon). */
        const val SKY_CROP = 105f / 180f
        private val BAND_FACADE = floatArrayOf(25f, 70f, 140f, Float.MAX_VALUE)
        private val BAND_TREE = floatArrayOf(30f, 80f, 200f, 0f)
        private val BAND_ROOF = floatArrayOf(40f, 100f, 260f, 0f)
        private val BAND_PROP = floatArrayOf(20f, 50f, 100f, 0f)
        private val BIAS = floatArrayOf(0.5f, 0f, 0f, 0f, 0f, 0.5f, 0f, 0f, 0f, 0f, 0.5f, 0f, 0.5f, 0.5f, 0.5f, 1f)

        private val FAR_A = FloatArray(32 * 4)
        private val FAR_B = FloatArray(32 * 4)

        init {
            for ((m, f) in CityGen.FAR) {
                FAR_A[m * 4] = f[0]; FAR_A[m * 4 + 1] = f[1]; FAR_A[m * 4 + 2] = f[2]; FAR_A[m * 4 + 3] = f[3]
                FAR_B[m * 4] = f[4]; FAR_B[m * 4 + 1] = f[5]; FAR_B[m * 4 + 2] = f[6]; FAR_B[m * 4 + 3] = f[7]
            }
        }
    }
}
