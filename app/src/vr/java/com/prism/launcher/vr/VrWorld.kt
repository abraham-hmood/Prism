package com.prism.launcher.vr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import com.prism.launcher.PrismLogger
import com.prism.launcher.aether.look.CityGen
import com.prism.launcher.aether.look.ScanBody
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.InflaterInputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Aether's world, handed to the XR renderer.
 *
 * `prism_xr.cpp` owns the session and the frame; this object owns the things that must come from
 * Kotlin because Kotlin is where they already live:
 *
 *  * **The city.** [CityGen] generates it — the same procedural avenue-and-blocks city the phone's 2D
 *    stage walks down, chunk by chunk, forever. It is generated here on a worker and handed over as
 *    geometry, so the headset draws her actual city and not an impression of one.
 *  * **The module library.** `3dmodels/city/modules.bin` (the Blender models: window bays, cornices,
 *    storefronts, streetlights, trees, cars), `modules.json` (which level of detail lives at which
 *    index range in that buffer, and the material table), and the `.ptx` ETC2 texture sets those
 *    materials are painted with. This is the APK's own art, not a VR-specific substitute.
 *  * **Her.** Her scan (`Aether.pscan`) parsed by [ScanBody] — the same mesh the 2D stage renders —
 *    and her skin map, decoded once.
 *
 * Nothing here blocks a frame: every call copies into the renderer's queue and returns. The render
 * thread uploads in `prismworld::prepare`.
 *
 * VR_IMPLEMENTATION.md, Phase 2 ("render her and her world") and Phase 3 (pages on panels).
 */
object VrWorld {

    private const val TAG = "VrWorld"

    /** How far round her the city is generated (metres). The phone uses 300; a headset draws it twice. */
    private const val CITY_RADIUS = 200f

    /** What a chunk costs: the ground mesh and the instances CityGen placed on it. */
    data class Chunk(
        val cx: Int,
        val cy: Int,
        val ground: FloatArray,
        val groundIndices: IntArray,
        val orderedInstances: FloatArray,
        val ranges: IntArray,
    )

    // ── The renderer's door ─────────────────────────────────────────────────────────────────────

    @JvmStatic external fun nativeCity(
        vertices: FloatArray,
        indices: IntArray,
        lodFlat: IntArray,
        lodCount: IntArray,
        matA: FloatArray,
        matB: FloatArray,
        ptxSets: Array<ByteArray>,
        env: FloatArray,
    )

    @JvmStatic external fun nativeCityReset()

    @JvmStatic external fun nativeChunk(
        cx: Int,
        cy: Int,
        ground: FloatArray,
        groundIndices: IntArray,
        instances: FloatArray,
        ranges: IntArray,
    )

    @JvmStatic external fun nativeAvatar(
        positions: FloatArray,
        normals: FloatArray,
        uvs: FloatArray,
        indices: IntArray,
        albedo: ByteArray,
        width: Int,
        height: Int,
    )

    @JvmStatic external fun nativeAvatarPlace(x: Float, y: Float, z: Float, yaw: Float)

    /**
     * Phase 9: the theme's room, as eleven floats.
     *
     * Sun direction, sun gain, sky gain, light tint and backdrop, already resolved from the theme's
     * environment and lighting presets by [com.prism.launcher.theme.VrRoomMoods.mood]. The renderer
     * stores them and applies them to the room's clear colour and its key light.
     */
    @JvmStatic external fun nativeRoomMood(mood: FloatArray)

    /** Phase 9: how thick a panel is and what colour its rim is, from the theme's surface role. */
    @JvmStatic external fun nativePanelMaterial(thicknessM: Float, r: Float, g: Float, b: Float)

    @JvmStatic external fun nativePanelReserve(key: String): Int

    @JvmStatic external fun nativePanelFrame(key: String)

    @JvmStatic external fun nativePanelAttach(key: String, texture: SurfaceTexture, aspect: Float)

    @JvmStatic external fun nativePanelVisible(key: String, visible: Boolean)

    @JvmStatic external fun nativePanelRelease(key: String)

    // ── Phase 3: panels the runtime's compositor samples itself ─────────────────────────────────
    //
    // `nativePanelLayerSurface` returns the Android Surface of a swapchain the runtime hands back, or
    // null when this runtime has no surface-swapchain extension -- which is the fallback saying hello,
    // not a failure. `nativePanelLayerAvailable` is the same question without creating anything.

    @JvmStatic external fun nativePanelLayerAvailable(): Boolean

    @JvmStatic external fun nativePanelLayerSurface(key: String, width: Int, height: Int): android.view.Surface?

    @JvmStatic external fun nativePanelLayerRelease(key: String)

    @JvmStatic external fun nativePanelCount(): Int

    @JvmStatic external fun nativePanelOrder(key: String): Int

    // ── Phase 4: where a controller points, and what it points at ───────────────────────────────
    //
    // `out` is six floats: the ray's origin, then its direction, in the space the panels are placed
    // in. `nativePanelHit` returns the panel's creation order (or -1) and fills three floats: u, v in
    // the panel's own 0..1 space, and the distance in metres.

    @JvmStatic external fun nativePointer(hand: Int, out: FloatArray): Boolean

    /**
     * The headset pose, for body tracking: seven floats, the head centre then a quaternion.
     *
     * The same space the panels are placed in, so a skeleton built from it lines up with everything
     * the user can see. False until tracking is live.
     */
    @JvmStatic external fun nativeHeadPose(out: FloatArray): Boolean

    /**
     * A controller's full pose: seven floats, position then quaternion. 0 is right and 1 is left.
     *
     * The orientation is the part the pointer ray cannot carry, and it is the part a controller
     * strapped to a calf needs: the shin's direction is the controller's own up axis.
     */
    @JvmStatic external fun nativeControllerPose(hand: Int, out: FloatArray): Boolean

    @JvmStatic external fun nativePanelHit(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        out: FloatArray,
    ): Int

    // The hands, when the runtime tracks them: the index fingertip's ray (a poke), the gap between
    // thumb and index (a pinch is under about 0.02 m), and whether a palm is turned up (back).

    @JvmStatic external fun nativeHandTracking(): Boolean

    @JvmStatic external fun nativeFingertip(hand: Int, out: FloatArray): Boolean

    @JvmStatic external fun nativePinch(hand: Int): Float

    @JvmStatic external fun nativePalmUp(hand: Int): Boolean

    // ── Phase 5: size, the Writer keyboard's anchor, and every fingertip ────────────────────────
    //
    // `nativeFinger` is the one Phase 4 did not need: a single index fingertip is enough to press a
    // button, but typing needs the other four as well. 0..4 is thumb, index, middle, ring, little.

    @JvmStatic external fun nativeFinger(hand: Int, finger: Int, out: FloatArray): Boolean

    /**
     * The panel nearest a fingertip, and where on it. Fills `out` with u, v (0..1, y down) and the
     * signed distance in metres along the panel's normal, positive on the user's side.
     */
    @JvmStatic external fun nativePanelNearest(x: Float, y: Float, z: Float, out: FloatArray): Int

    @JvmStatic external fun nativePanelSize(key: String, width: Float, height: Float)

    @JvmStatic external fun nativePanelAnchor(key: String, anchorKey: String)

    // ── Phase 6: the spatial window manager ────────────────────────────────────────────────────
    //
    // Placement is one number set shared by everything: `nativePanelTransform` writes the panel's
    // place and `drawPanels`, the ray hit, the fingertip search and the compositor's placement all
    // read it back out of the same model matrix, so a moved window is hit where it is drawn.

    @JvmStatic external fun nativePanelTransform(
        key: String, x: Float, y: Float, z: Float, yaw: Float, custom: Boolean,
    )

    @JvmStatic external fun nativeCarousel(radians: Float)

    @JvmStatic external fun nativeCarouselAngle(): Float

    // ── Phase 7: comfort and the frame budget ──────────────────────────────────────────────────

    /** Seated lowers the arc; the renderer keeps the two heights. */
    @JvmStatic external fun nativeSeated(seated: Boolean)

    /** Asks the runtime for a display refresh rate, in Hz (72 reading, 90 gaming). */
    @JvmStatic external fun nativeRefreshRate(hz: Float)

    /** Fixed foveation level: 0 off, 1 low (reading), 2 medium, 3 high (games). */
    @JvmStatic external fun nativeFoveation(level: Int)

    // ── Phase 8: the real room ────────────────────────────────────────────────────────────────────

    /**
     * Passthrough on or off. True means the runtime accepted it (and the eye buffer turns
     * transparent); false means this runtime has no passthrough and the virtual room stays.
     */
    @JvmStatic external fun nativePassthrough(on: Boolean): Boolean

    // ── Phase 8: the room's planes, and the anchor that keeps the desk ─────────────────────────
    //
    // A plane is a runtime spatial entity with a 2D bound, so the same API gives the desk's size, its
    // semantic label and the anchor that persists it. Every call is optional at runtime: a headset
    // without scene understanding reports false and the workspace stays in stage space.

    /** True when this runtime offers planes, labels and persisted anchors. */
    @JvmStatic external fun nativeSceneAvailable(): Boolean

    /** Asks for every plane in the room. The answer arrives asynchronously; poll [nativeScenePlanes]. */
    @JvmStatic external fun nativeSceneQuery(): Boolean

    /**
     * Fills `out` with ten floats per plane — centre x, y, z; orientation x, y, z, w; half width; half
     * depth; kind (0 horizontal, 1 vertical) — and returns how many planes were written.
     */
    @JvmStatic external fun nativeScenePlanes(out: FloatArray): Int

    /** Creates (and persists) an anchor at a pose in stage space. */
    @JvmStatic external fun nativeRoomAnchorCreate(x: Float, y: Float, z: Float, yaw: Float): Boolean

    /** Looks for the anchor saved under this UUID. Asynchronous; [nativeRoomAnchorPose] answers. */
    @JvmStatic external fun nativeRoomAnchorRestore(uuid: String): Boolean

    /** The anchor's place in the stage, four floats (x, y, z, yaw), when it has been located. */
    @JvmStatic external fun nativeRoomAnchorPose(out: FloatArray): Boolean

    /** The saved anchor's UUID, or null while it is not yet durable. */
    @JvmStatic external fun nativeRoomAnchorUuid(): String?

    /** Drops the anchor: the arrangement returns to stage space. */
    @JvmStatic external fun nativeRoomAnchorForget()

    // ── The stereoscopic wireless display ───────────────────────────────────────────────────────
    //
    // When a stereo link is live the far device's screen IS the frame: `nativeRemoteActive(true)`
    // stops the world and the panels being drawn, and each decoded frame is handed over as RGBA.

    @JvmStatic external fun nativeRemoteActive(active: Boolean)

    @JvmStatic external fun nativeRemoteFrame(rgba: ByteArray, width: Int, height: Int)

    @JvmStatic external fun nativeRemoteClear()

    // ── Starting it ─────────────────────────────────────────────────────────────────────────────

    /**
     * Loads the city library, generates the chunks round her, and puts her in the street. Runs on its
     * own thread: the library is a 20 MB inflate and the first twelve chunks are a second's work on a
     * Quest, neither of which belongs on the thread that is about to create an XR session.
     *
     * [seed] is the city's: the same seed is the same city, and the phone's city uses the same one.
     */
    fun start(context: Context, seed: Long, onReady: () -> Unit = {}) {
        val app = context.applicationContext
        Thread({
            val levels = runCatching { loadLibrary(app) }
                .onFailure { PrismLogger.logError(TAG, "the city's library did not load", it) }
                .getOrNull()
            if (levels != null) {
                feedChunks(seed, levels)
                placeHer(app)
                onReady()
            }
        }, "prism-vr-world").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Reads `modules.json` and `modules.bin`, inflates the module geometry, and hands the lot over with
     * the material table and the ETC2 texture sets. Returns false if the APK is missing them, in which
     * case the renderer keeps its placeholder city rather than drawing nothing.
     */
    private fun loadLibrary(context: Context): IntArray {
        val dir = "3dmodels/city/"
        val meta = JSONObject(context.assets.open(dir + "modules.json").bufferedReader().use { it.readText() })
        val packed = context.assets.open(dir + "modules.bin").use { it.readBytes() }
        val raw = InflaterInputStream(packed.inputStream()).use { it.readBytes() }
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val vertexCount = b.int
        val indexCount = b.int
        val vertices = FloatArray(vertexCount * CityGen.VERTEX_FLOATS).also { b.asFloatBuffer().get(it) }
        b.position(8 + vertices.size * 4)
        val indices = IntArray(indexCount).also { b.asIntBuffer().get(it) }

        val materials = meta.getJSONArray("materials")
        val matA = FloatArray(48 * 4)
        val matB = FloatArray(48 * 4)
        for (k in 0 until materials.length()) {
            val m = materials.getJSONObject(k)
            val tint = m.getJSONArray("tint")
            matA[k * 4] = tint.getDouble(0).toFloat()
            matA[k * 4 + 1] = tint.getDouble(1).toFloat()
            matA[k * 4 + 2] = tint.getDouble(2).toFloat()
            matA[k * 4 + 3] = m.getInt("layer").toFloat()
            matB[k * 4] = m.getDouble("scale").toFloat()
            matB[k * 4 + 1] = m.getDouble("rough").toFloat()
            matB[k * 4 + 2] = m.getDouble("metal").toFloat()
            matB[k * 4 + 3] = KINDS.indexOf(m.getString("kind")).coerceAtLeast(0).toFloat()
        }

        val modules = meta.getJSONArray("modules")
        val lodCount = IntArray(modules.length())
        val flat = ArrayList<Int>()
        for (k in 0 until modules.length()) {
            val lods = modules.getJSONObject(k).getJSONArray("lods")
            lodCount[k] = lods.length()
            for (j in 0 until lods.length()) {
                val lod = lods.getJSONObject(j)
                flat += lod.getInt("indexOffset")
                flat += lod.getInt("opaque")
                flat += lod.getInt("glass")
            }
        }

        val sets = meta.getJSONArray("textureSets")
        val ptx = Array(sets.length()) { i ->
            context.assets.open(dir + "tex_" + sets.getString(i) + "_c.ptx").use { it.readBytes() }
        }

        nativeCity(vertices, indices, flat.toIntArray(), lodCount, matA, matB, ptx, environment(context, dir))
        PrismLogger.logInfo(TAG, "city library handed over ($vertexCount vertices, ${sets.length()} texture sets)")
        return lodCount
    }

    private val KINDS = listOf("opaque", "glass", "leaf", "lamp", "room", "head", "tail", "signal", "paint", "interior")

    /**
     * The photographed sky's own light, metered: the sun's measured irradiance over the sky's own level,
     * so a sunlit surface lands near 0.9 and the ambient near 0.35 whatever the mood's units are. Same
     * idea as the phone's CITY_METER, kept here so the shader needs no exposure table.
     *
     * Returns (sun direction xyz, sun gain, sky gain) — the layout prism_world.h's Env expects.
     */
    private fun environment(context: Context, dir: String): FloatArray {
        val out = floatArrayOf(0.3f, 0.85f, 0.42f, 3.2f, 1.0f)
        runCatching {
            val json = JSONObject(context.assets.open(dir + "env_city.json").bufferedReader().use { it.readText() })
            val mood = json.optJSONObject("day") ?: return@runCatching
            val sun = mood.getJSONArray("sun")
            val r = sun.getDouble(0).toFloat()
            val g = sun.getDouble(1).toFloat()
            val bl = sun.getDouble(2).toFloat()
            val sunLum = 0.2126f * r + 0.7152f * g + 0.0722f * bl
            val skyLum = mood.getDouble("sky").toFloat()
            mood.optJSONArray("dir")?.let { d ->
                out[0] = d.getDouble(0).toFloat()
                out[1] = d.getDouble(1).toFloat()
                out[2] = d.getDouble(2).toFloat()
            }
            out[3] = 0.92f / max(sunLum, 1e-3f)
            out[4] = 0.34f / max(skyLum, 1e-3f)
        }.onFailure { PrismLogger.logError(TAG, "No measured sun for the city: using the key light", it) }
        return out
    }

    // ── The chunks ──────────────────────────────────────────────────────────────────────────────

    /**
     * Generates every chunk within [CITY_RADIUS] of where she stands and hands each to the renderer.
     *
     * The order of a chunk's instances is decided here, once, because where the viewer stands never
     * changes in this phase: each (module, level-of-detail) group becomes one `glDrawElementsInstanced`
     * call, and the levels are picked by distance with the phone's own bands (a window bay is a real
     * bay within 25 m and one quad past 140).
     */
    private fun feedChunks(seed: Long, levels: IntArray) {
        val plan = CityGen.HOME
        val wanted = CityGen.around(plan[0], plan[1], CITY_RADIUS)
        var built = 0
        for (key in wanted) {
            val chunk = CityGen.chunk(key.first, key.second, seed)
            val sorted = order(chunk, levels)
            nativeChunk(chunk.cx, chunk.cy, chunk.ground, chunk.groundIndices, sorted.first, sorted.second)
            built++
        }
        PrismLogger.logInfo(TAG, "$built chunks round her")
    }

    /**
     * One chunk's instances in draw order: grouped by (level, module), nearest level first. A port of
     * the phone's `AetherCity.sort`, minus the streaming (the headset's viewer stands still in this
     * phase) and minus the far-facade quad level, which the coarsest module stands in for.
     */
    private fun order(chunk: CityGen.Chunk, levels: IntArray): Pair<FloatArray, IntArray> {
        val f = CityGen.INSTANCE_FLOATS
        val n = chunk.instanceCount
        if (n == 0) return FloatArray(0) to IntArray(0)
        val keys = IntArray(n)
        for (i in 0 until n) {
            val module = chunk.instances[i * f].toInt()
            val x = chunk.instances[i * f + 1]
            val z = chunk.instances[i * f + 3]
            val d = hypot(x, z)
            val band = bands(module)
            val level = when {
                d < band[0] -> 0
                d < band[1] -> 1
                d < band[2] -> 2
                else -> Int.MAX_VALUE
            }
            val count = if (module in levels.indices) levels[module] else 0
            val use = if (count <= 0) 0 else min(level, count - 1)
            keys[i] = use * 64 + module
        }
        val order = (0 until n).sortedBy { keys[it] }
        val out = FloatArray(order.size * f)
        val ranges = ArrayList<Int>()
        var i = 0
        while (i < order.size) {
            val key = keys[order[i]]
            var j = i
            while (j < order.size && keys[order[j]] == key) {
                chunk.instances.copyInto(out, j * f, order[j] * f, order[j] * f + f)
                j++
            }
            ranges += key % 64
            ranges += key / 64
            ranges += i
            ranges += j - i
            i = j
        }
        return out to ranges.toIntArray()
    }

    /** The phone's distance bands per module kind, in metres (AetherCity's `bands`). */
    private fun bands(module: Int): FloatArray = when {
        module in CityGen.FAR.keys -> BAND_FACADE
        module == 12 || module == 20 -> BAND_TREE
        module == 9 || module == 10 -> BAND_ROOF
        else -> BAND_PROP
    }

    private val BAND_FACADE = floatArrayOf(25f, 70f, 140f)
    private val BAND_TREE = floatArrayOf(30f, 80f, 200f)
    private val BAND_ROOF = floatArrayOf(40f, 100f, 260f)
    private val BAND_PROP = floatArrayOf(20f, 50f, 100f)

    // ── Her ─────────────────────────────────────────────────────────────────────────────────────

    /**
     * Her scan, parsed with [ScanBody] (the phone's own parser) and handed over with her skin map
     * decoded to RGBA. She stands where the city says she stands — the app-space origin — a step and a
     * half in front of the viewer, facing them.
     */
    private fun placeHer(context: Context) {
        runCatching {
            val assets = context.assets
            val bytes = assets.open("3dmodels/aether_scan/Aether.pscan").use { it.readBytes() }
            val body = ScanBody.parse(bytes)
            // Her body albedo lives beside the scan, not in the material folder: that is where
            // AetherScanRenderer reads it from (`3dmodels/aether_scan/`), and the scan's own texture
            // name -- albedo.webp -- only exists there. Reading it from aether_tex/ missed, which is
            // why she arrived with a 0x0 skin and was drawn as an untextured grey figure.
            val skin = runCatching { decode(assets, "3dmodels/aether_scan/" + body.albedoTexture) }.getOrNull()
            nativeAvatar(
                body.positions, body.normals, body.uvs, body.indices,
                skin?.first ?: ByteArray(0), skin?.second ?: 0, skin?.third ?: 0,
            )
            nativeAvatarPlace(0.0f, 0.0f, -2.6f, 0.0f)
            PrismLogger.logInfo(TAG, "her scan handed over (${body.vertexCount} vertices, skin ${body.albedoTexture})")
        }.onFailure { PrismLogger.logError(TAG, "Her scan did not load; the street is empty", it) }
    }

    private fun decode(assets: android.content.res.AssetManager, path: String): Triple<ByteArray, Int, Int> {
        val bitmap: Bitmap = assets.open(path).use { BitmapFactory.decodeStream(it) } ?: error("no $path")
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val rgba = ByteArray(w * h * 4)
        for (i in pixels.indices) {
            val c = pixels[i]
            rgba[i * 4] = ((c shr 16) and 0xFF).toByte()
            rgba[i * 4 + 1] = ((c shr 8) and 0xFF).toByte()
            rgba[i * 4 + 2] = (c and 0xFF).toByte()
            rgba[i * 4 + 3] = ((c ushr 24) and 0xFF).toByte()
        }
        bitmap.recycle()
        return Triple(rgba, w, h)
    }
}
