package com.prism.launcher.aether

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.prism.launcher.PrismLogger
import com.prism.launcher.aether.look.AetherLook
import com.prism.launcher.aether.look.AuthoredGarments
import com.prism.launcher.aether.look.BodyMorph
import com.prism.launcher.aether.look.CityGen
import com.prism.launcher.aether.look.GarmentBuilder
import com.prism.launcher.aether.look.GarmentSpec
import com.prism.launcher.aether.look.HairBuilder
import com.prism.launcher.aether.look.HairColorSpec
import com.prism.launcher.aether.look.RealismStyles
import com.prism.launcher.aether.look.ScanBody
import com.prism.launcher.aether.look.ScanDraw
import com.prism.launcher.aether.look.Slot
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The camera and lighting contract both of Aether's renderers keep, so [AetherModelView] can drive
 * either: the scanned Aether, or an imported character's rigged `.pskn`.
 */
internal interface StageRenderer : GLSurfaceView.Renderer {
    var yaw: Float
    var pitch: Float
    var zoom: Float
    var panX: Float
    var panY: Float
    val worldPerPixel: Float
    val panLimitX: Float
    val panLimitY: Float
    fun resetCamera()
    fun setClearColour(color: Int)
    fun setRimColour(color: Int)
    fun hasModel(): Boolean
    /**
     * The user tapped the view at pixel ([x], [y]): if that is open ground in her surroundings, she is asked to walk
     * there ([AetherScanRenderer]: her brain decides, her spinal cord steps). Call on the GL thread.
     */
    fun tap(x: Float, y: Float) = Unit
}

/**
 * Aether, drawn from her scan: the body, the clothes she is wearing, and -- when she wears a grown
 * hairstyle -- her hair. See [AetherScanShaders] for how she moves and blinks without a skeleton.
 *
 * A look change rebuilds only what changed: garments and hair are geometry built off the GL thread
 * (see [GarmentBuilder], [HairBuilder]) and swapped in on the next frame; makeup and hair colour are
 * uniforms and cost nothing.
 */
internal class AetherScanRenderer(private val context: Context) : StageRenderer {

    @Volatile override var yaw = 0f
    @Volatile override var pitch = 0f
    @Volatile override var zoom = 1f
    @Volatile override var panX = 0f
    @Volatile override var panY = 0f
    @Volatile override var worldPerPixel = 0.002f; private set
    @Volatile override var panLimitX = 1f; private set
    @Volatile override var panLimitY = 1f; private set

    /** Whole figure, for the wardrobe's preview; otherwise the conversation's hips-up crop. */
    @Volatile var fullBody = false

    /**
     * A fixed moment of her idle to draw, in seconds, instead of the running clock -- for still
     * renders (the wardrobe's style previews). Null runs the clock.
     */
    @Volatile var frozenSeconds: Float? = null

    /**
     * Draw her standing in the city (procedurally generated round her, in her realism style's look), as the wardrobe
     * and her profile do; false draws her over the clear colour instead.
     */
    @Volatile var room = true

    @Volatile private var clear = floatArrayOf(0.96f, 0.96f, 0.97f, 1f)
    @Volatile private var rim = floatArrayOf(0.49f, 0.62f, 1f)

    /** The scan as loaded, and the body as the current look shapes it (the one drawn). */
    @Volatile private var baseBody: ScanBody? = null
    @Volatile private var body: ScanBody? = null
    /** The body on the GPU now; a look with a different body re-uploads it. */
    private var uploadedBody: ScanBody? = null
    @Volatile private var shaped: Pair<com.prism.launcher.aether.look.BodyShape, ScanBody>? = null
    @Volatile private var pendingLook: Built? = null
    @Volatile private var look: AetherLook? = null
    private var built: Built? = null

    private class Mesh(val vertices: FloatArray, val indices: IntArray, val stride: Int)
    private class Garment(val spec: GarmentSpec, val mesh: Mesh)

    /** Geometry and uniforms for one look, built off the GL thread. */
    private class Built(val look: AetherLook, val garments: List<Garment>, val hair: Mesh?, val scan: ScanBody)

    private class Gpu(val vbo: Int, val ibo: Int, val count: Int)

    // ── The city ───────────────────────────────────────────────────────────────

    /**
     * Where she has walked to, in her space (metres along x and z), and which way she faces (radians, 0 facing +z,
     * anticlockwise seen from above). She stays at the centre of the view; walking moves the city past her -- along
     * streets and sidewalks only, never into a building.
     */
    @Volatile var walkX = 0f
        private set
    @Volatile var walkZ = 0f
        private set
    @Volatile var heading = 0f
        private set

    // ── Walking (Phase 18): her brain decides and steers; her spinal cord makes the steps ──────────────

    /**
     * Hands a walk goal (world x, z) to her brain; false when the brain cannot be reached, and then the renderer runs
     * a copy of her locomotor circuit itself (the same circuit, without her fear and dopamine), so a tap is never
     * ignored. Set by the view.
     */
    @Volatile var sendWalkGoal: ((Float, Float) -> Boolean)? = null
    /** Hands her odometry (x, z, heading) to her brain. Set by the view. */
    @Volatile var sendOdometry: ((FloatArray) -> Unit)? = null

    private val cord = AetherSpinalCord()
    /** The descending command her cord is stepping to now, and the look she wears (for the meshnet's announcement). */
    @Volatile var currentDrive = 0f; private set
    @Volatile var currentTurn = 0f; private set
    val currentLook: AetherLook? get() = look
    private val localCircuit = AetherLocomotion()
    private var localWalking = false
    private var lastCommand: AetherPoseBus.Locomotion? = null
    private var commandNanos = 0L
    private var gaitNanos = 0L
    private var odometryNanos = 0L
    private var blockedS = 0f
    private val travel = FloatArray(2)
    private val odometry = FloatArray(3)
    private var legsFor: ScanBody? = null
    private var thighM = 0.42f
    private var shinM = 0.4f

    /** Puts her at (x, z) in her city (where she first stands on a meshnet: not inside another Aether). */
    fun placeAt(x: Float, z: Float) {
        val plan = CityGen.planOf(x, z)
        if (CityGen.walkable(plan[0], plan[1])) { walkX = x; walkZ = z }
    }

    /** One frame of the spinal cord: the latest descending command in, steps and root motion out. */
    private fun advanceGait(scan: ScanBody) {
        if (legsFor !== scan) {
            legsFor = scan
            fun d(a: String, b: String): Float { val p = scan.landmark(a); val q = scan.landmark(b); return sqrt((p[0] - q[0]) * (p[0] - q[0]) + (p[1] - q[1]) * (p[1] - q[1]) + (p[2] - q[2]) * (p[2] - q[2])) }
            runCatching { thighM = d("hip_l", "knee_l"); shinM = d("knee_l", "ankle_l") }
        }
        val now = System.nanoTime()
        val dt = if (gaitNanos == 0L || frozenSeconds != null) 0f else ((now - gaitNanos) / 1e9f).coerceIn(0f, 0.1f)
        gaitNanos = now
        if (dt <= 0f) return
        var drive = 0f; var turn = 0f
        if (localWalking) {
            localCircuit.feel(walkX, walkZ, heading)
            val c = localCircuit.step(dt * 1000f, 0f, 1f)
            drive = c.drive; turn = c.turn
            if (!localCircuit.active) localWalking = false
        } else {
            val c = AetherPoseBus.locomotion
            if (c !== lastCommand) { lastCommand = c; commandNanos = now }
            // A command is good for half a second: a brain that went quiet must not leave her striding.
            if (c != null && now - commandNanos < 500_000_000L) { drive = c.drive; turn = c.turn }
        }
        currentDrive = drive; currentTurn = turn
        cord.step(dt, drive, turn, thighM, shinM, travel)
        heading = AetherLocomotion.wrap(heading + travel[1])
        if (travel[0] > 0f) {
            val nx = walkX + kotlin.math.sin(heading) * travel[0]
            val nz = walkZ + kotlin.math.cos(heading) * travel[0]
            val plan = CityGen.planOf(nx, nz)
            if (!room || CityGen.walkable(plan[0], plan[1])) { walkX = nx; walkZ = nz; blockedS = 0f }
            else if (drive > 0.1f) {
                // Up against a wall: after a moment she gives up on the goal.
                blockedS += dt
                if (blockedS > 1.5f) { blockedS = 0f; if (localWalking) localCircuit.halt() else sendWalkGoal?.invoke(Float.NaN, Float.NaN) }
            }
        }
        // Odometry for her parietal cortex, ten times a second while she is (or was just) walking.
        if (!localWalking && (drive > 0f || cord.activity > 0.01f || lastCommand?.going == true) && now - odometryNanos > 100_000_000L) {
            odometryNanos = now
            odometry[0] = walkX; odometry[1] = walkZ; odometry[2] = heading
            sendOdometry?.invoke(odometry.copyOf())
        }
    }

    /** The cord's legs and arm swing, and the scan's leg joints, on [program]. */
    private fun gaitUniforms(program: Int, scan: ScanBody, cord: AetherSpinalCord) {
        val on = cord.activity
        GLES30.glUniform1f(loc(program, "uGaitOn"), on)
        if (on <= 0f) return
        runCatching {
            v3(program, "uHipL", scan.landmark("hip_l")); v3(program, "uKneeL", scan.landmark("knee_l")); v3(program, "uAnkleL", scan.landmark("ankle_l"))
            v3(program, "uHipR", scan.landmark("hip_r")); v3(program, "uKneeR", scan.landmark("knee_r")); v3(program, "uAnkleR", scan.landmark("ankle_r"))
        }
        GLES30.glUniform3f(loc(program, "uLegL"), cord.hip[0], cord.knee[0], cord.ankle[0])
        GLES30.glUniform3f(loc(program, "uLegR"), cord.hip[1], cord.knee[1], cord.ankle[1])
        GLES30.glUniform2f(loc(program, "uGaitArms"), cord.shoulder[0], cord.shoulder[1])
    }

    private val tapInv = FloatArray(16)
    private val tapNear = FloatArray(4)
    private val tapFar = FloatArray(4)
    private var soleY = 0f

    override fun tap(x: Float, y: Float) {
        if (!room) return
        // The tap's ray, back through the camera and the orbit into her (unturned) space; where it meets the ground.
        Matrix.multiplyMM(scratch, 0, view, 0, worldMatrix, 0)
        Matrix.multiplyMM(tapInv, 0, projection, 0, scratch, 0)
        if (!Matrix.invertM(tapInv, 0, tapInv, 0)) return
        val nx = 2f * x / viewportWidth - 1f; val ny = 1f - 2f * y / viewportHeight
        tmpIn[0] = nx; tmpIn[1] = ny; tmpIn[2] = -1f; tmpIn[3] = 1f
        Matrix.multiplyMV(tapNear, 0, tapInv, 0, tmpIn, 0)
        tmpIn[2] = 1f
        Matrix.multiplyMV(tapFar, 0, tapInv, 0, tmpIn, 0)
        for (i in 0..2) { tapNear[i] /= tapNear[3]; tapFar[i] /= tapFar[3] }
        val dy = tapFar[1] - tapNear[1]
        if (dy >= -1e-5f) return                                   // at or above the horizon
        val k = (soleY - tapNear[1]) / dy
        if (k <= 0f) return
        var hx = tapNear[0] + (tapFar[0] - tapNear[0]) * k
        var hz = tapNear[2] + (tapFar[2] - tapNear[2]) * k
        val far = sqrt(hx * hx + hz * hz)
        if (far > MAX_TAP_M) { hx *= MAX_TAP_M / far; hz *= MAX_TAP_M / far }
        // Only as far as open ground goes along the way (the sidewalk's end, a building's face).
        var gx = walkX; var gz = walkZ
        val steps = (sqrt(hx * hx + hz * hz) / 0.25f).toInt().coerceAtLeast(1)
        for (i in 1..steps) {
            val px = walkX + hx * i / steps; val pz = walkZ + hz * i / steps
            val plan = CityGen.planOf(px, pz)
            if (!CityGen.walkable(plan[0], plan[1])) break
            gx = px; gz = pz
        }
        if (kotlin.math.hypot(gx - walkX, gz - walkZ) < AetherLocomotion.ARRIVE_M) return
        val delivered = sendWalkGoal?.invoke(gx, gz) == true
        localWalking = !delivered
        if (!delivered) localCircuit.walkTo(gx, gz)
    }

    /** The city (modules from Blender, instanced round her: see [AetherCity]). */
    private val city = AetherCity(context)
    private var skyProgram = 0
    private val cityModel = FloatArray(16)
    private val cityMvp = FloatArray(16)
    private val invViewProj = FloatArray(16)

    /** Whether her surroundings are the city at dusk (the style's city decides). */
    private val night: Boolean get() = style.city.night >= 0.5f

    /** The city in her space: moved by where she has walked, lowered so its sidewalk meets her soles. */
    private fun placeCity(scan: ScanBody) {
        val sole = minOf(scan.landmark("toe_l")[1], scan.landmark("toe_r")[1]) - 0.015f
        soleY = sole
        System.arraycopy(worldMatrix, 0, cityModel, 0, 16)
        Matrix.translateM(cityModel, 0, -walkX, sole - CityGen.CURB_H, -walkZ)
        Matrix.multiplyMM(scratch, 0, view, 0, cityModel, 0)
        Matrix.multiplyMM(cityMvp, 0, projection, 0, scratch, 0)
    }

    /** The photographed sky, then the city, behind her. */
    private fun drawCity(scan: ScanBody, seconds: Float) {
        if (!city.ready || skyProgram == 0) return
        Matrix.multiplyMM(scratch, 0, projection, 0, view, 0)
        Matrix.invertM(invViewProj, 0, scratch, 0)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(skyProgram)
        common(skyProgram, scan, seconds)
        bind(skyProgram, "uSkyTex", 12, city.skyTexture(night))
        GLES30.glUniform1f(loc(skyProgram, "uSkyTexOn"), 1f)
        GLES30.glUniform1f(loc(skyProgram, "uSkyCrop"), AetherCity.SKY_CROP)
        GLES30.glUniform1f(loc(skyProgram, "uNight"), if (night) 1f else 0f)
        GLES30.glUniformMatrix4fv(loc(skyProgram, "uInvViewProj"), 1, false, invViewProj, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)
        city.draw(cityMvp, cityModel, normalMatrix, if (night) 1f else 0f, CITY_FOG) { p -> common(p, scan, seconds, cityMvp) }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /** At dusk the sun is low behind the towers: the key fades (lit windows, lamps and car lights carry the city). */
    /**
     * In the city the sun is measured, not tuned: its irradiance came out of the photographed sky (env_city.json), the
     * sky's light no longer contains it, and the key is the sun at that strength -- a clear day's eight-to-one sun to
     * sky, so what is in shade is properly dark. The exposure is metered from the same numbers, as a camera's would
     * be (a sunlit 35 % grey lands at a photograph's mid-tone; dusk is exposed lower, as it is photographed).
     */
    private fun keyGain(): Float = city.sun(night)?.let { (it / Math.PI.toFloat()) * ENV_GAIN / KEY_COLOUR_LUM }?.takeIf { room && city.ready } ?: KEY_GAIN
    private fun exposure(): Float {
        if (!room || !city.ready) return EXPOSURE
        val ambient = (city.skyLevel(night) ?: return EXPOSURE) * ENV_GAIN
        // A street is part sun, part shade: metered on the mix, as a camera's centre-weighted meter would.
        return CITY_METER / (SUNLIT_SHARE * keyGain() + ambient) * (if (night) 0.55f else 1f)
    }

    /** The sun: where the photographed sky has it in the city, the window's in the studio. */
    private fun keyDir(): FloatArray = (if (room && city.ready) city.sunDirection(night) else null) ?: KEY_DIR

    private var bodyGpu: Gpu? = null
    private var garmentGpu: List<Pair<GarmentSpec, Gpu>> = emptyList()
    private var hairGpu: Gpu? = null
    private var albedo = 0
    private var mask = 0
    private var normalMap = 0
    private var surface = 0
    private var skinDetail = 0
    private var fabricTiles = 0
    private var envLevels = 0
    private var faceTex = 0
    private var faceWeight = 0
    private var bodyProgram = 0
    private var clothProgram = 0
    private var hairProgram = 0
    private var shadowBodyProgram = 0
    private var shadowClothProgram = 0
    private var shadowHairProgram = 0
    /** The sun's shadow map: a depth texture and its framebuffer. */
    private var shadowTex = 0
    private var shadowFbo = 0
    private val lightView = FloatArray(16)
    private val lightProjection = FloatArray(16)
    private val lightVp = FloatArray(16)
    private val lightMvp = FloatArray(16)
    private val shadowMatrix = FloatArray(16)
    private var startNanos = 0L
    private var viewportWidth = 1
    private var viewportHeight = 1

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    /** The orbit alone (the world turned for the camera): the city, the sky and the sun hang on this; she adds her heading. */
    private val worldMatrix = FloatArray(16)
    private val scratch = FloatArray(16)
    private val mvp = FloatArray(16)
    private val normalMatrix = FloatArray(9)
    private val eye = FloatArray(3)

    override fun hasModel(): Boolean = body != null

    override fun resetCamera() { yaw = 0f; pitch = 0f; zoom = 1f; panX = 0f; panY = 0f }

    override fun setClearColour(color: Int) {
        clear = floatArrayOf(((color shr 16) and 0xFF) / 255f, ((color shr 8) and 0xFF) / 255f, (color and 0xFF) / 255f, 1f)
    }

    override fun setRimColour(color: Int) {
        rim = floatArrayOf(((color shr 16) and 0xFF) / 255f, ((color shr 8) and 0xFF) / 255f, (color and 0xFF) / 255f)
    }

    // ── Loading ────────────────────────────────────────────────────────────────

    /**
     * Builds a look's garments and hair. Blocking; call off the main thread.
     *
     * The body is only handed to the GL thread AFTER the first look is built, so she never appears
     * for a frame without her clothes.
     */
    fun setLook(next: AetherLook) {
        val base = baseBody ?: loadBody(context).also { baseBody = it }
        if (look == next && (built != null || pendingLook != null)) return
        look = next
        // Her body as this look shapes it (reshaping is skipped when only clothes or makeup changed).
        val scan = shaped?.takeIf { it.first == next.body }?.second
            ?: BodyMorph.apply(base, next.body).also { shaped = next.body to it }
        pendingLook = buildLook(next, scan, base)
        if (body == null) body = scan
    }

    /** A look's garments and hair on [scan] (its body as the look shapes it). Blocking. */
    private fun buildLook(next: AetherLook, scan: ScanBody, base: ScanBody): Built {
        // Inside out, each garment kept clear of her skin and of everything already under it; then
        // the hair, kept clear of her skin and of all of it.
        val under = ArrayList<GarmentBuilder.Mesh>()
        if (AuthoredGarments.source == null) {
            // Draped garments ship as assets; a cut without one is built as a shell.
            val assets = context.applicationContext.assets
            AuthoredGarments.source = { name -> runCatching { assets.open("3dmodels/aether_garments/$name").use { it.readBytes() } }.getOrNull() }
        }
        val garments = next.garments().mapIndexed { layer, spec ->
            val m = GarmentBuilder.build(scan, spec, layer, under.toList(), base)
            under += m
            Garment(spec, Mesh(m.vertices, m.indices, GarmentBuilder.FLOATS))
        }
        val hair = next.hairStyle()?.let { spec ->
            val m = HairBuilder.build(scan, spec, under)
            Mesh(m.vertices, m.indices, HairBuilder.FLOATS)
        }
        return Built(next, garments, hair, scan)
    }

    // ── Other Aethers (the meshnet's) ──────────────────────────────────────────

    /** Other devices' Aethers ([AetherMeshPresence]): set by the view; read each frame. */
    @Volatile var otherSource: (() -> Collection<AetherMeshPresence.Remote>)? = null

    private class Other(val id: String) {
        var lookHash = 0
        @Volatile var building = false
        @Volatile var pending: Built? = null
        var built: Built? = null
        var body: Gpu? = null
        var garments: List<Pair<GarmentSpec, Gpu>> = emptyList()
        var hair: Gpu? = null
        val cord = AetherSpinalCord()
        var x = Float.NaN; var z = 0f; var h = 0f
    }

    private val others = HashMap<String, Other>()
    private val otherBuilder = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "aether-others").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val otherTravel = FloatArray(2)
    private val savedMvp = FloatArray(16)
    private val savedModel = FloatArray(16)
    private val savedNormal = FloatArray(9)
    /** The other Aether being drawn (its own spinal cord, no shadow map of hers, no pose of her brain's), or null. */
    private var drawingOther: Other? = null
    private var othersNanos = 0L

    private fun freeOther(o: Other) {
        o.body?.let { delete(it) }; o.garments.forEach { delete(it.second) }; o.hair?.let { delete(it) }
        o.body = null; o.garments = emptyList(); o.hair = null
    }

    /** Builds, walks and draws the other Aethers within [OTHER_RANGE_M] of her (the nearest [MAX_OTHERS]). */
    private fun drawOthers(scan: ScanBody, seconds: Float) {
        val now = System.nanoTime()
        val dt = if (othersNanos == 0L) 0f else ((now - othersNanos) / 1e9f).coerceIn(0f, 0.1f)
        othersNanos = now
        val list = otherSource?.invoke()
        if (list.isNullOrEmpty()) {
            if (others.isNotEmpty()) { others.values.forEach { freeOther(it) }; others.clear() }
            return
        }
        val base = baseBody ?: return
        val near = list.filter { it.look != null && kotlin.math.hypot(it.x - walkX, it.z - walkZ) < OTHER_RANGE_M }
            .sortedBy { kotlin.math.hypot(it.x - walkX, it.z - walkZ) }.take(MAX_OTHERS)
        val ids = near.mapTo(HashSet()) { it.id }
        others.entries.removeIf { (id, o) -> (id !in ids).also { gone -> if (gone) freeOther(o) } }
        for (r in near) {
            val o = others.getOrPut(r.id) { Other(r.id) }
            val look = r.look ?: continue
            if (r.lookHash != o.lookHash && !o.building) {
                o.building = true; o.lookHash = r.lookHash
                otherBuilder.execute {
                    runCatching { o.pending = buildLook(look, BodyMorph.apply(base, look.body), base) }
                        .onFailure { PrismLogger.logError("AetherScanRenderer", "Could not dress another Aether", it) }
                    o.building = false
                }
            }
            o.pending?.let { b ->
                o.pending = null
                freeOther(o)
                o.body = ScanDraw.bodyMesh(b.scan, base).let { (v, i) -> upload(v, i) }
                o.garments = b.garments.filter { it.mesh.indices.isNotEmpty() }.map { it.spec to upload(it.mesh.vertices, it.mesh.indices) }
                o.hair = b.hair?.takeIf { it.indices.isNotEmpty() }?.let { upload(it.vertices, it.indices) }
                o.built = b
            }
            // Her own cord steps from the commands that arrive; where she is eases to where her device says.
            o.cord.step(dt, r.drive, r.turn, thighM, shinM, otherTravel)
            if (o.x.isNaN()) { o.x = r.x; o.z = r.z; o.h = r.heading }
            val k = 1f - kotlin.math.exp(-dt / OTHER_EASE_S)
            o.x += (r.x - o.x) * k; o.z += (r.z - o.z) * k
            o.h += AetherLocomotion.wrap(r.heading - o.h) * k
            val b = o.built ?: continue
            val bodyMesh = o.body ?: continue
            // Her placement: the orbit, then where she stands relative to ours, her heading, her stance.
            System.arraycopy(mvp, 0, savedMvp, 0, 16); System.arraycopy(modelMatrix, 0, savedModel, 0, 16); System.arraycopy(normalMatrix, 0, savedNormal, 0, 9)
            System.arraycopy(worldMatrix, 0, modelMatrix, 0, 16)
            val dy = (b.scan.landmark("toe_l")[1].coerceAtMost(b.scan.landmark("toe_r")[1])) - (scan.landmark("toe_l")[1].coerceAtMost(scan.landmark("toe_r")[1]))
            Matrix.translateM(modelMatrix, 0, o.x - walkX, -dy, o.z - walkZ)
            Matrix.rotateM(modelMatrix, 0, Math.toDegrees(o.h.toDouble()).toFloat(), 0f, 1f, 0f)
            Matrix.translateM(modelMatrix, 0, o.cord.sway, -o.cord.drop, 0f)
            Matrix.multiplyMM(scratch, 0, view, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvp, 0, projection, 0, scratch, 0)
            val m = modelMatrix
            normalMatrix[0] = m[0]; normalMatrix[1] = m[1]; normalMatrix[2] = m[2]
            normalMatrix[3] = m[4]; normalMatrix[4] = m[5]; normalMatrix[5] = m[6]
            normalMatrix[6] = m[8]; normalMatrix[7] = m[9]; normalMatrix[8] = m[10]
            drawingOther = o
            drawFigure(b.scan, b.look, bodyMesh, o.garments, o.hair, seconds)
            drawingOther = null
            System.arraycopy(savedMvp, 0, mvp, 0, 16); System.arraycopy(savedModel, 0, modelMatrix, 0, 16); System.arraycopy(savedNormal, 0, normalMatrix, 0, 9)
        }
    }

    // ── GL ─────────────────────────────────────────────────────────────────────

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: every GL name from the old one is gone, so everything is re-uploaded.
        bodyGpu = null; garmentGpu = emptyList(); hairGpu = null; albedo = 0; mask = 0
        normalMap = 0; surface = 0; skinDetail = 0; fabricTiles = 0; envLevels = 0; faceTex = 0; faceWeight = 0; shadowTex = 0; shadowFbo = 0
        bodyProgram = 0; clothProgram = 0; hairProgram = 0
        shadowBodyProgram = 0; shadowClothProgram = 0; shadowHairProgram = 0
        skyProgram = 0; city.contextLost()
        others.values.forEach { it.body = null; it.garments = emptyList(); it.hair = null; it.lookHash = 0 }
        uploadedBody = null
        built?.let { pendingLook = it; built = null }
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = max(1, width)
        viewportHeight = max(1, height)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val c = clear
        GLES30.glClearColor(c[0], c[1], c[2], c[3])
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        pendingLook?.let { next ->
            pendingLook = null
            if (next.scan !== uploadedBody) {
                uploadBody(next.scan)
                if (uploadedBody == null && startNanos == 0L) startNanos = System.nanoTime()
                uploadedBody = next.scan
            }
            uploadLook(next)
            built = next
            body = next.scan
        }
        val scan = uploadedBody ?: return
        val current = built
        val bodyMesh = bodyGpu ?: return
        if (bodyProgram == 0) return

        advanceGait(scan)
        applyFraming(scan)
        val wanted = current?.look?.realism ?: RealismStyles.DEFAULT_ID
        if (wanted != style.id) { style = RealismStyles.byId(wanted); styleValues = RealismStyles.uniforms(style) }
        val seconds = frozenSeconds ?: ((System.nanoTime() - startNanos) / 1e9f)
        advanceBody()

        // The city: loaded, streamed round where she stands, its buildings' shadows.
        if (room && city.prepare(::program)) {
            placeCity(scan)
            val plan = CityGen.planOf(walkX, walkZ)
            city.stream(plan[0], plan[1], AetherMeshPresence.citySeed)
            city.shadowPass(cityModel, keyDir(), walkX, walkZ)
        }
        // The sun's shadow map: everything she is and wears, seen from the window.
        shadowPass(scan, current, seconds, bodyMesh)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)

        // The city round her (or, with the city off, nothing: a clear background).
        if (room) drawCity(scan, seconds)

        drawFigure(scan, current?.look, bodyMesh, garmentGpu, hairGpu, seconds)
        // Other devices' Aethers on the meshnet, where they stand.
        if (room) drawOthers(scan, seconds)
        if (style.outline > 0f) outlines(bodyMesh)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    /** One Aether: her body, then her clothes inside out, then her hair. */
    private fun drawFigure(scan: ScanBody, look: AetherLook?, bodyMesh: Gpu, garments: List<Pair<GarmentSpec, Gpu>>, hair: Gpu?, seconds: Float) {
        // The body.
        GLES30.glUseProgram(bodyProgram)
        common(bodyProgram, scan, seconds)
        bodyUniforms(scan, look, seconds)
        bind(bodyProgram, "uAlbedo", 0, albedo)
        bind(bodyProgram, "uMask", 1, mask)
        bind(bodyProgram, "uNormalMap", 2, normalMap)
        bind(bodyProgram, "uSurface", 3, surface)
        bind(bodyProgram, "uSkinDetail", 4, skinDetail)
        bind(bodyProgram, "uFaceTex", 7, faceTex)
        bind(bodyProgram, "uFaceWeight", 8, faceWeight)
        GLES30.glUniform1f(loc(bodyProgram, "uFaceOn"), if (faceTex != 0 && faceWeight != 0) 1f else 0f)
        GLES30.glUniform1f(loc(bodyProgram, "uNormalFlipY"), NORMAL_FLIP_Y)
        draw(bodyProgram, bodyMesh, ScanDraw.BODY_STRIDE, BODY_ATTRIBUTES)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        // The clothes, inside out, each pulled a little towards the camera so layers never fight.
        if (garments.isNotEmpty()) {
            GLES30.glUseProgram(clothProgram)
            common(clothProgram, scan, seconds)
            bind(clothProgram, "uFabric", 2, fabricTiles)
            GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
            garments.forEachIndexed { layer, (spec, gpu) ->
                GLES30.glPolygonOffset(-1f, -2f * (layer + 1))
                val f = spec.fabric
                GLES30.glUniform3f(loc(clothProgram, "uColour"), f.color.r, f.color.g, f.color.b)
                GLES30.glUniform3f(loc(clothProgram, "uAccent"), f.accent.r, f.accent.g, f.accent.b)
                GLES30.glUniform1i(loc(clothProgram, "uPattern"), f.pattern.ordinal)
                GLES30.glUniform1f(loc(clothProgram, "uScale"), f.scale)
                GLES30.glUniform1f(loc(clothProgram, "uSheen"), f.sheen)
                GLES30.glUniform1f(loc(clothProgram, "uLoose"), ((spec.fit - 0.004f) / 0.02f).coerceIn(0f, 1f))
                val w = f.weave
                GLES30.glUniform1f(loc(clothProgram, "uWeaveLayer"), w.layer.toFloat())
                GLES30.glUniform1f(loc(clothProgram, "uWeaveTiles"), w.tilesPerMetre)
                GLES30.glUniform1f(loc(clothProgram, "uWeaveRough"), w.roughness)
                GLES30.glUniform1f(loc(clothProgram, "uWeaveSheen"), w.sheen)
                GLES30.glUniform1f(loc(clothProgram, "uSeeThrough"), if (w.seeThrough) 1f else 0f)
                draw(clothProgram, gpu, GarmentBuilder.FLOATS, CLOTH_ATTRIBUTES)
            }
            GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        }

        // Grown hair.
        hair?.let { gpu ->
            GLES30.glUseProgram(hairProgram)
            common(hairProgram, scan, seconds)
            hairColourUniforms(hairProgram, look?.hairColor(), scan)
            GLES30.glEnable(GLES30.GL_SAMPLE_ALPHA_TO_COVERAGE)
            draw(hairProgram, gpu, HairBuilder.FLOATS, HAIR_ATTRIBUTES)
            GLES30.glDisable(GLES30.GL_SAMPLE_ALPHA_TO_COVERAGE)
        }
    }

    /**
     * Ink lines (an anime, cartoon or comic style's): every surface again, pushed out along its normals by the line's
     * width with only its back faces drawn, in the ink colour -- a silhouette round her and round every fold that
     * turns away (the inverted hull every cel-shaded game uses). Programs keep their uniforms from the main pass.
     */
    private fun outlines(bodyMesh: Gpu) {
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_FRONT)
        for ((program, meshes) in listOf(bodyProgram to listOf(bodyMesh to ScanDraw.BODY_STRIDE), clothProgram to garmentGpu.map { it.second to GarmentBuilder.FLOATS })) {
            if (meshes.isEmpty()) continue
            GLES30.glUseProgram(program)
            GLES30.glUniform1f(loc(program, "uOutline"), style.outline)
            GLES30.glUniform1f(loc(program, "uOutlinePass"), 1f)
            for ((gpu, stride) in meshes) draw(program, gpu, stride, if (program == bodyProgram) BODY_ATTRIBUTES else CLOTH_ATTRIBUTES)
            GLES30.glUniform1f(loc(program, "uOutline"), 0f)
            GLES30.glUniform1f(loc(program, "uOutlinePass"), 0f)
        }
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
    }

    private fun bind(program: Int, name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(loc(program, name), unit)
    }

    /**
     * The sun's shadow map. An orthographic view down the key light's direction around her, fitted to her height;
     * every program's own vertex shader runs (so the idle, breathing and her pose move the shadows with her), with a
     * depth-only fragment shader.
     */
    private fun shadowPass(scan: ScanBody, current: Built?, seconds: Float, bodyMesh: Gpu) {
        if (shadowFbo == 0) createShadowMap()
        if (shadowFbo == 0 || shadowBodyProgram == 0) return
        val height = scan.landmark("crown")[1]
        // Her centre in world space (the model matrix places her), and the light looking at it from KEY_DIR.
        val c = tmp4
        tmpIn[0] = 0f; tmpIn[1] = height * 0.5f; tmpIn[2] = 0f; tmpIn[3] = 1f
        Matrix.multiplyMV(c, 0, modelMatrix, 0, tmpIn, 0)
        val k = keyWorld
        Matrix.setLookAtM(lightView, 0, c[0] + k[0] * 3f, c[1] + k[1] * 3f, c[2] + k[2] * 3f, c[0], c[1], c[2], 0f, 1f, 0f)
        val half = height * 0.62f
        Matrix.orthoM(lightProjection, 0, -half, half, -half, half, 0.5f, 6f)
        Matrix.multiplyMM(lightVp, 0, lightProjection, 0, lightView, 0)
        Matrix.multiplyMM(lightMvp, 0, lightVp, 0, modelMatrix, 0)
        // World -> shadow-map texture coordinates and depth (0..1).
        Matrix.multiplyMM(shadowMatrix, 0, BIAS, 0, lightVp, 0)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glViewport(0, 0, SHADOW_SIZE, SHADOW_SIZE)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glColorMask(false, false, false, false)
        GLES30.glUseProgram(shadowBodyProgram)
        common(shadowBodyProgram, scan, seconds, lightMvp)
        GLES30.glUniform1f(loc(shadowBodyProgram, "uFold"), if (current?.look?.hairStyle() != null) 1f else 0f)
        draw(shadowBodyProgram, bodyMesh, ScanDraw.BODY_STRIDE, BODY_ATTRIBUTES)
        if (garmentGpu.isNotEmpty()) {
            GLES30.glUseProgram(shadowClothProgram)
            common(shadowClothProgram, scan, seconds, lightMvp)
            garmentGpu.forEach { (_, gpu) -> draw(shadowClothProgram, gpu, GarmentBuilder.FLOATS, CLOTH_ATTRIBUTES) }
        }
        hairGpu?.let { gpu ->
            GLES30.glUseProgram(shadowHairProgram)
            common(shadowHairProgram, scan, seconds, lightMvp)
            draw(shadowHairProgram, gpu, HairBuilder.FLOATS, HAIR_ATTRIBUTES)
        }
        GLES30.glColorMask(true, true, true, true)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun createShadowMap() {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, SHADOW_SIZE, SHADOW_SIZE, 0,
            GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null)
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
            PrismLogger.logError("AetherScanRenderer", "Shadow map framebuffer incomplete: drawing without shadows", null)
            GLES30.glDeleteFramebuffers(1, f, 0); GLES30.glDeleteTextures(1, t, 0)
            return
        }
        shadowTex = t[0]; shadowFbo = f[0]
    }

    private fun draw(program: Int, gpu: Gpu, strideFloats: Int, attributes: List<Pair<String, Int>>) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gpu.vbo)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, gpu.ibo)
        var offset = 0
        val where = attribs.get(program) ?: IntArray(attributes.size) { GLES30.glGetAttribLocation(program, attributes[it].first) }.also { attribs.put(program, it) }
        for (i in attributes.indices) {
            val a = where[i]
            val size = attributes[i].second
            if (a >= 0) {
                GLES30.glEnableVertexAttribArray(a)
                GLES30.glVertexAttribPointer(a, size, GLES30.GL_FLOAT, false, strideFloats * 4, offset * 4)
            }
            offset += size
        }
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, gpu.count, GLES30.GL_UNSIGNED_INT, 0)
        for (a in where) if (a >= 0) GLES30.glDisableVertexAttribArray(a)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    /** Uniform locations by program, then name: a hit allocates nothing (Long keys boxed on every call, every frame). */
    private val locations = android.util.SparseArray<HashMap<String, Int>>()
    private val attribs = android.util.SparseArray<IntArray>()

    private fun loc(program: Int, name: String): Int {
        val m = locations.get(program) ?: HashMap<String, Int>().also { locations.put(program, it) }
        return m[name] ?: GLES30.glGetUniformLocation(program, name).also { m[name] = it }
    }

    /** Camera, lights and the idle's pivots: what every program shares ([matrix] replaces the camera's, for shadows). */
    /** The realism style she is drawn in (her look's), as the shaders' offsets from photographic. */
    private var style: RealismStyles.Style = RealismStyles.byId(RealismStyles.DEFAULT_ID)
    private var styleValues = RealismStyles.uniforms(style)

    private fun styleUniforms(program: Int) {
        val u = styleValues
        GLES30.glUniform4f(loc(program, "uToon"), u[0], u[1], u[2], u[3])
        GLES30.glUniform4f(loc(program, "uGrade"), u[4], u[5], u[6], u[7])
        GLES30.glUniform4f(loc(program, "uTint"), u[8], u[9], u[10], u[11])
        GLES30.glUniform4f(loc(program, "uInk"), u[12], u[13], u[14], u[15])
        GLES30.glUniform4f(loc(program, "uRimStyle"), u[16], u[17], u[18], u[19])
        GLES30.glUniform3f(loc(program, "uOutlineInk"), u[20], u[21], u[22])
        GLES30.glUniform1f(loc(program, "uOutlineInkOn"), if (u[23] > 0f) 1f else 0f)
        GLES30.glUniform4f(loc(program, "uSpecStyle"), u[24], u[25], u[26], u[27])
        GLES30.glUniform1f(loc(program, "uOutlinePass"), 0f)
        GLES30.glUniform1f(loc(program, "uOutline"), 0f)
    }

    private fun common(program: Int, scan: ScanBody, seconds: Float, matrix: FloatArray = mvp) {
        GLES30.glUniformMatrix4fv(loc(program, "uMvp"), 1, false, matrix, 0)
        if (matrix === mvp || matrix === cityMvp) {
            bind(program, "uEnv", 5, if (room && city.ready) city.environment(night) else envLevels)
            if (room) city.shadowUniforms(program, 9)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
            GLES30.glUniform1i(loc(program, "uShadow"), 6)
            GLES30.glUniformMatrix4fv(loc(program, "uShadowMat"), 1, false, shadowMatrix, 0)
            GLES30.glUniform1f(loc(program, "uShadowOn"), if (shadowTex != 0 && drawingOther == null) 1f else 0f)
            GLES30.glUniform2f(loc(program, "uShadowTexel"), 1f / SHADOW_SIZE, 1f / SHADOW_SIZE)
            GLES30.glUniform1f(loc(program, "uEnvGain"), ENV_GAIN)
            GLES30.glUniform1f(loc(program, "uKeyGain"), keyGain())
            GLES30.glUniform1f(loc(program, "uExposure"), exposure())
            styleUniforms(program)
        }
        GLES30.glUniformMatrix4fv(loc(program, "uModel"), 1, false, if (matrix === cityMvp) cityModel else modelMatrix, 0)
        GLES30.glUniformMatrix3fv(loc(program, "uNormalMatrix"), 1, false, normalMatrix, 0)
        GLES30.glUniform3f(loc(program, "uEye"), eye[0], eye[1], eye[2])
        GLES30.glUniform3f(loc(program, "uKeyDir"), keyWorld[0], keyWorld[1], keyWorld[2])
        GLES30.glUniformMatrix3fv(loc(program, "uEnvRot"), 1, false, envRot, 0)
        GLES30.glUniform1f(loc(program, "uEnvRotOn"), 1f)
        val r = rim
        GLES30.glUniform3f(loc(program, "uRimColour"), r[0], r[1], r[2])
        GLES30.glUniform1f(loc(program, "uTime"), seconds)
        GLES30.glUniform1f(loc(program, "uBreathPhase"), breathPhase.toFloat())
        GLES30.glUniform1f(loc(program, "uBreathAmp"), breathAmp)
        GLES30.glUniform1f(loc(program, "uSlump"), slump)
        v3(program, "uNeck", scan.landmark("neck"))
        v3(program, "uChest", scan.landmark("chest"))
        v3(program, "uPelvis", scan.landmark("pelvis"))
        v3(program, "uShoulderL", scan.landmark("shoulder_l"))
        v3(program, "uElbowL", scan.landmark("elbow_l"))
        v3(program, "uElbowR", scan.landmark("elbow_r"))
        v3(program, "uWristL", scan.landmark("wrist_l"))
        v3(program, "uWristR", scan.landmark("wrist_r"))
        v3(program, "uShoulderR", scan.landmark("shoulder_r"))
        GLES30.glUniform1f(loc(program, "uGroundY"), 0f)
        gaitUniforms(program, scan, drawingOther?.cord ?: cord)
        if (drawingOther != null) GLES30.glUniform1f(loc(program, "uPoseOn"), 0f) else ownPose(program, scan)
    }

    // ── Her body (Phase 12) ────────────────────────────────────────────────────

    /** Her breathing's phase, integrated from her breathing rate so a change of rate never jumps the chest. */
    private var breathPhase = 0.0
    private var breathAmp = 1f
    private var slump = 0f
    private var flush = 0f
    /** The pupil's opening (0 constricted .. 1 dilated): sympathetic arousal widens it. */
    private var pupil = 0.35f
    private var bodyNanos = 0L

    /** Breathing, slump and flush from the body state her brain last published (or her old idle: 15 a minute). */
    private fun advanceBody() {
        val state = AetherPoseBus.body
        val rate = state?.breathRate ?: 15f
        val now = System.nanoTime()
        val frozen = frozenSeconds
        if (frozen != null) {
            breathPhase = frozen * rate / 60.0
        } else {
            val dt = if (bodyNanos == 0L) 0.0 else ((now - bodyNanos) / 1e9).coerceIn(0.0, 0.25)
            breathPhase = (breathPhase + dt * rate / 60.0) % 1.0
        }
        bodyNanos = now
        // Ease the posture and colour towards the latest, over a second or so.
        val k = if (frozen != null) 1f else 0.05f
        breathAmp += ((state?.breathDepth ?: 0.5f) / 0.5f - breathAmp) * k
        slump += ((state?.slump ?: 0f) - slump) * k
        flush += ((state?.flush ?: 0f) - flush) * k
        pupil += (0.35f + 0.45f * (state?.arousal ?: 0f) - pupil) * k
    }

    // ── Her own pose (Phase 9) ─────────────────────────────────────────────────

    /** The pose blended towards the latest the brain published: her body moves between acts instead of jumping. */
    private val shown = FloatArray(POSE_CHANNELS)
    private var poseNanos = 0L
    private var hasPose = false

    private fun target(pose: AetherPoseBus.Pose): FloatArray {
        val dofs = AetherMotor.DOFS
        val a = pose.angles
        fun rel(name: String) = dofs.indexOfFirst { it.name == name }.let { a[it] - dofs[it].rest.toFloat() }
        val aus = AetherMotor.AUS
        val face = pose.face
        val n = aus.size
        return floatArrayOf(
            rel("neck_yaw"), rel("neck_pitch"),
            rel("shoulder_l"), rel("elbow_l"), rel("shoulder_r"), rel("elbow_r"),
            pose.eyes[0], pose.eyes[1],
            face[aus.indexOf("brow")], face[n + aus.indexOf("brow")],
            face[aus.indexOf("smile")], face[n + aus.indexOf("smile")],
            0.5f * (face[aus.indexOf("jaw")] + face[n + aus.indexOf("jaw")]),
            0.5f * (face[aus.indexOf("round")] + face[n + aus.indexOf("round")]),
            maxOf(face[aus.indexOf("blink")], face[n + aus.indexOf("blink")]),
        )
    }

    /** Advances the shown pose (once per frame, on the body's program) and sets its uniforms on [program]. */
    private fun ownPose(program: Int, scan: ScanBody) {
        val pose = AetherPoseBus.latest
        if (program == bodyProgram) {
            val now = System.nanoTime()
            val dt = if (poseNanos == 0L) 0f else (now - poseNanos) / 1e9f
            poseNanos = now
            if (pose != null) {
                val goal = target(pose)
                if (!hasPose) { goal.copyInto(shown); hasPose = true }
                val k = (dt / POSE_SMOOTH_S).coerceIn(0f, 1f)
                for (i in shown.indices) shown[i] += (goal[i] - shown[i]) * k
            } else hasPose = false
        }
        GLES30.glUniform1f(loc(program, "uPoseOn"), if (hasPose) 1f else 0f)
        if (!hasPose) return
        val v = shown
        GLES30.glUniform2f(loc(program, "uHeadPose"), v[0], v[1])
        GLES30.glUniform2f(loc(program, "uArmPoseL"), v[2], v[3])
        GLES30.glUniform2f(loc(program, "uArmPoseR"), v[4], v[5])
        GLES30.glUniform2f(loc(program, "uGaze"), v[6], v[7])
        GLES30.glUniform2f(loc(program, "uBrowPose"), v[8], v[9])
        GLES30.glUniform2f(loc(program, "uSmilePose"), v[10], v[11])
        GLES30.glUniform1f(loc(program, "uJawPose"), v[12])
        GLES30.glUniform1f(loc(program, "uRoundPose"), v[13])
        GLES30.glUniform2f(loc(program, "uElbowT"), elbowAlong(scan, "l"), elbowAlong(scan, "r"))
        v3(program, "uMouth", scan.landmark("mouth"))
        v3(program, "uChin", scan.landmark("chin"))
        v3(program, "uEyePosL", scan.landmark("eye_l"))
        v3(program, "uEyePosR", scan.landmark("eye_r"))
    }

    /** Where the elbow sits along its arm's 0..1 (shoulder to fingertip), from the landmarks and a hand's length. */
    private fun elbowAlong(scan: ScanBody, side: String): Float {
        fun dist(a: FloatArray, b: FloatArray) = kotlin.math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]))
        val upper = dist(scan.landmark("shoulder_$side"), scan.landmark("elbow_$side"))
        val fore = dist(scan.landmark("elbow_$side"), scan.landmark("wrist_$side"))
        return upper / (upper + fore + HAND_M)
    }

    private fun v3(program: Int, name: String, v: FloatArray) = GLES30.glUniform3f(loc(program, name), v[0], v[1], v[2])

    /**
     * The face frame of the body being drawn. Per body, not once: a style that reshapes her face or head moves her
     * eyes, and a frame kept from the first body painted lashes, liner and the blink where her eyes USED to be
     * (on the cheekbones), while the eyeballs -- placed from the current landmarks -- had moved on.
     */
    private var faceFor: ScanBody? = null
    private var faceCached = FloatArray(0)

    private fun face(scan: ScanBody): FloatArray {
        if (faceFor !== scan) { faceCached = ScanDraw.faceFrame(scan); faceFor = scan }
        return faceCached
    }

    private fun bodyUniforms(scan: ScanBody, current: AetherLook?, seconds: Float) {
        GLES30.glUniform1f(loc(bodyProgram, "uFlush"), flush)
        val p = bodyProgram
        val f = face(scan)
        GLES30.glUniform3f(loc(p, "uFaceO"), f[0], f[1], f[2])
        GLES30.glUniform3f(loc(p, "uFaceR"), f[3], f[4], f[5])
        GLES30.glUniform3f(loc(p, "uFaceU"), f[6], f[7], f[8])
        GLES30.glUniform3f(loc(p, "uFaceF"), f[9], f[10], f[11])
        GLES30.glUniform1f(loc(p, "uIod"), f[12])
        GLES30.glUniform2f(loc(p, "uEyeL"), f[13], f[14])
        GLES30.glUniform2f(loc(p, "uEyeR"), f[15], f[16])
        // The eyeballs: 12 mm spheres (0.185 of the interocular distance) just behind each eye's surface.
        val iod = f[12]
        for (side in 0..1) {
            val name = if (side == 0) "uEyeCL" else "uEyeCR"
            val e = scan.landmark(if (side == 0) "eye_l" else "eye_r")
            GLES30.glUniform3f(loc(p, name), e[0] - f[9] * 0.17f * iod, e[1] - f[10] * 0.17f * iod, e[2] - f[11] * 0.17f * iod)
        }
        // A style's eye scale (anime, cartoon) widens the opening and the eyeball behind it.
        val eyeScale = 1f + styleValues[25]
        GLES30.glUniform1f(loc(p, "uEyeRad"), 0.185f * iod * eyeScale)
        GLES30.glUniform1f(loc(p, "uPupil"), pupil)
        GLES30.glUniform3f(loc(p, "uIrisColour"), IRIS_COLOUR[0], IRIS_COLOUR[1], IRIS_COLOUR[2])
        GLES30.glUniform1f(loc(p, "uNeckY"), scan.landmark("neck")[1])
        GLES30.glUniform1f(loc(p, "uChinY"), scan.landmark("chin")[1])
        GLES30.glUniform1f(loc(p, "uBlink"), maxOf(blinkAt(seconds), if (hasPose) shown[14] else 0f))
        v3(p, "uLidColour", scan.landmark("lid_colour"))
        v3(p, "uSkinColour", skinColour(scan, current))
        // Skin colour from the body editor, and the eye opening's shape for the blink and makeup.
        val shape = current?.body ?: com.prism.launcher.aether.look.BodyShape.SCANNED
        v3(p, "uSkinGain", BodyMorph.skinGain(scan.landmark("skin_colour"), shape))
        v3(p, "uEyeShape", BodyMorph.eyeOpening(shape).let { floatArrayOf(it[0] * eyeScale, it[1] * eyeScale, it[2]) })
        val suit = scan.landmarks["suit_colour"] ?: floatArrayOf(0.8f, 0.7f, 0.68f)
        GLES30.glUniform1f(loc(p, "uSuitLum"), 0.299f * suit[0] + 0.587f * suit[1] + 0.114f * suit[2])
        GLES30.glUniform1f(loc(p, "uFold"), if (current?.hairStyle() != null) 1f else 0f)
        GLES30.glUniform1f(loc(p, "uCrownY"), scan.landmark("crown")[1])
        GLES30.glUniform1f(loc(p, "uHairLowY"), scan.landmark("chest")[1] - 0.05f)
        hairColourUniforms(p, current?.hairColor(), scan)

        if (makeupFor !== current || makeupCached == null) { makeupCached = ScanDraw.makeup(current); makeupFor = current }
        val (a, b, c) = makeupCached!!
        GLES30.glUniform4fv(loc(p, "uMkA"), AetherScanShaders.MAKEUP_SLOTS, a, 0)
        GLES30.glUniform4fv(loc(p, "uMkB"), AetherScanShaders.MAKEUP_SLOTS, b, 0)
        GLES30.glUniform4fv(loc(p, "uMkC"), AetherScanShaders.MAKEUP_SLOTS, c, 0)
    }

    private var makeupFor: AetherLook? = null
    private var makeupCached: Array<FloatArray>? = null

    /** Foundation also evens out the painted skin of her body a little, so face and neck agree. */
    private fun skinColour(scan: ScanBody, current: AetherLook?): FloatArray {
        val base = scan.landmark("skin_colour")
        val foundation = current?.makeup()?.get(Slot.FOUNDATION) ?: return base
        val k = foundation.intensity * 0.6f
        return floatArrayOf(
            base[0] + (foundation.color.r - base[0]) * k,
            base[1] + (foundation.color.g - base[1]) * k,
            base[2] + (foundation.color.b - base[2]) * k,
        )
    }

    private fun hairColourUniforms(p: Int, colour: HairColorSpec?, scan: ScanBody) {
        val original = scan.landmark("hair_colour")
        v3(p, "uHairOrig", original)
        val spec = colour ?: HairColorSpec(
            com.prism.launcher.aether.look.Rgb(original[0], original[1], original[2]),
        )
        GLES30.glUniform1f(loc(p, "uHairOn"), if (colour != null) 1f else 0f)
        GLES30.glUniform3f(loc(p, "uHairBase"), spec.base.r, spec.base.g, spec.base.b)
        GLES30.glUniform3f(loc(p, "uHairHi"), spec.highlight.r, spec.highlight.g, spec.highlight.b)
        GLES30.glUniform1f(loc(p, "uHairHiAmt"), spec.highlightAmount)
        GLES30.glUniform3f(loc(p, "uHairEnds"), spec.ends.r, spec.ends.g, spec.ends.b)
        GLES30.glUniform1f(loc(p, "uHairEndsStart"), spec.endsStart)
        GLES30.glUniform1f(loc(p, "uHairShine"), spec.shine)
    }

    /**
     * The old rig's blink, at the same frames of the same 12-second loop: fast down over three
     * frames, a frame shut, a slower lift over five.
     */
    private fun blinkAt(seconds: Float): Float {
        val frame = (seconds * 30f) % 360f
        for (start in BLINK_FRAMES) {
            val d = frame - start
            if (d in 0f..8.999f) {
                return when {
                    d < 3f -> d / 3f
                    d < 4f -> 1f
                    else -> max(0f, 1f - (d - 4f) / 5f)
                }
            }
        }
        return 0f
    }

    /** The camera as drawn: eased towards [yaw], [pitch], [zoom] and the pan each frame. */
    private var shownYaw = 0f
    private var shownPitch = 0f
    private var shownZoom = 1f
    private var shownPanX = 0f
    private var shownPanY = 0f
    private var cameraNanos = 0L

    private fun easeCamera() {
        val now = System.nanoTime()
        val dt = if (cameraNanos == 0L) 1f else ((now - cameraNanos) / 1e9f).coerceIn(0f, 0.1f)
        cameraNanos = now
        val k = if (frozenSeconds != null) 1f else 1f - kotlin.math.exp(-dt / CAMERA_EASE_S)
        shownYaw += (yaw - shownYaw) * k
        shownPitch += (pitch - shownPitch) * k
        shownZoom += (zoom - shownZoom) * k
        shownPanX += (panX - shownPanX) * k
        shownPanY += (panY - shownPanY) * k
    }

    /** The sun in the world (it belongs to the city, so it turns with the orbit), and world -> sky directions. */
    private val keyWorld = FloatArray(3)
    private val envRot = FloatArray(9)
    private val tmp4 = FloatArray(4)
    private val tmpIn = FloatArray(4)

    private fun applyFraming(scan: ScanBody) {
        easeCamera()
        val yaw = shownYaw; val pitch = shownPitch; val zoom = shownZoom; val panX = shownPanX; val panY = shownPanY
        val height = scan.landmark("crown")[1]
        val aspect = viewportWidth.toFloat() / viewportHeight
        val halfTan = tan(Math.toRadians((FOV_Y_DEGREES / 2).toDouble())).toFloat()
        val (focus, hw, hh) = if (fullBody) Triple(0.5f, 0.2f, 0.54f) else Triple(0.74f, 0.15f, 0.3f)
        val distance = max(hw * height / (halfTan * aspect), hh * height / halfTan) / zoom
        worldPerPixel = (distance * halfTan * 2f) / viewportHeight
        panLimitX = height * 0.45f
        panLimitY = height * 0.45f
        val focusY = height * focus
        val centreY = focusY + panY
        eye[0] = panX; eye[1] = centreY; eye[2] = distance
        Matrix.setLookAtM(view, 0, eye[0], eye[1], eye[2], panX, centreY, 0f, 0f, 1f, 0f)
        Matrix.perspectiveM(projection, 0, FOV_Y_DEGREES, aspect, max(0.01f, distance * 0.02f), if (room) AetherCity.RADIUS * 1.6f else distance + height * 4f)
        Matrix.setIdentityM(worldMatrix, 0)
        Matrix.translateM(worldMatrix, 0, 0f, focusY, 0f)
        Matrix.rotateM(worldMatrix, 0, pitch, 1f, 0f, 0f)
        Matrix.rotateM(worldMatrix, 0, yaw, 0f, 1f, 0f)
        Matrix.translateM(worldMatrix, 0, 0f, -focusY, 0f)
        // Her: turned to her heading, riding on her stance leg (the pelvis sinks and shifts over it).
        System.arraycopy(worldMatrix, 0, modelMatrix, 0, 16)
        Matrix.rotateM(modelMatrix, 0, Math.toDegrees(heading.toDouble()).toFloat(), 0f, 1f, 0f)
        Matrix.translateM(modelMatrix, 0, cord.sway, -cord.drop, 0f)
        Matrix.multiplyMM(scratch, 0, view, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, scratch, 0)
        normalMatrix[0] = modelMatrix[0]; normalMatrix[1] = modelMatrix[1]; normalMatrix[2] = modelMatrix[2]
        normalMatrix[3] = modelMatrix[4]; normalMatrix[4] = modelMatrix[5]; normalMatrix[5] = modelMatrix[6]
        normalMatrix[6] = modelMatrix[8]; normalMatrix[7] = modelMatrix[9]; normalMatrix[8] = modelMatrix[10]
        // keyWorld = R * KEY_DIR (R = the orbit's rotation, column-major); envRot = R^T.
        val w = worldMatrix; val k = keyDir()
        for (r in 0..2) keyWorld[r] = w[r] * k[0] + w[4 + r] * k[1] + w[8 + r] * k[2]
        for (r in 0..2) for (c in 0..2) envRot[c * 3 + r] = w[r * 4 + c]
    }

    // ── Uploads ────────────────────────────────────────────────────────────────

    private fun uploadBody(scan: ScanBody) {
        if (bodyProgram == 0) {
            bodyProgram = program(AetherScanShaders.BODY_VERTEX, AetherScanShaders.BODY_FRAGMENT)
            clothProgram = program(AetherScanShaders.CLOTH_VERTEX, AetherScanShaders.CLOTH_FRAGMENT)
            hairProgram = program(AetherScanShaders.HAIR_VERTEX, AetherScanShaders.HAIR_FRAGMENT)
            shadowBodyProgram = program(AetherScanShaders.BODY_VERTEX, AetherScanShaders.SHADOW_FRAGMENT)
            shadowClothProgram = program(AetherScanShaders.CLOTH_VERTEX, AetherScanShaders.SHADOW_FRAGMENT)
            shadowHairProgram = program(AetherScanShaders.HAIR_VERTEX, AetherScanShaders.SHADOW_FRAGMENT)
            skyProgram = program(AetherScanShaders.SKY_VERTEX, AetherScanShaders.SKY_FRAGMENT)
            locations.clear(); attribs.clear()
        }
        bodyGpu?.let { delete(it) }
        bodyGpu = ScanDraw.bodyMesh(scan, baseBody ?: scan).let { (v, i) -> upload(v, i) }
        val dir = "3dmodels/aether_scan/"
        if (albedo == 0) albedo = texture(dir + scan.albedoTexture)
        if (mask == 0) mask = texture(dir + scan.maskTexture)
        if (normalMap == 0) normalMap = texture(dir + "normal.webp")
        if (surface == 0) surface = texture(dir + "surface.webp")
        if (skinDetail == 0) skinDetail = texture(dir + "skin_detail.png", repeat = true)
        if (fabricTiles == 0) fabricTiles = texture(dir + "fabric_tiles.png", repeat = true)
        if (envLevels == 0) envLevels = texture(dir + "env_levels.png", repeat = true, mipmaps = false)
        if (faceTex == 0) faceTex = texture(dir + "face.webp")
        if (faceWeight == 0) faceWeight = texture(dir + "face_weight.png")
    }

    private fun uploadLook(next: Built) {
        garmentGpu.forEach { (_, gpu) -> delete(gpu) }
        hairGpu?.let { delete(it) }
        garmentGpu = next.garments.filter { it.mesh.indices.isNotEmpty() }.map { it.spec to upload(it.mesh.vertices, it.mesh.indices) }
        hairGpu = next.hair?.takeIf { it.indices.isNotEmpty() }?.let { upload(it.vertices, it.indices) }
    }

    private fun upload(vertices: FloatArray, indices: IntArray): Gpu {
        val ids = IntArray(2)
        GLES30.glGenBuffers(2, ids, 0)
        val vb: FloatBuffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(vertices)
        vb.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.size * 4, vb, GLES30.GL_STATIC_DRAW)
        val ib: IntBuffer = ByteBuffer.allocateDirect(indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().put(indices)
        ib.position(0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        return Gpu(ids[0], ids[1], indices.size)
    }

    private fun delete(gpu: Gpu) = GLES30.glDeleteBuffers(2, intArrayOf(gpu.vbo, gpu.ibo), 0)

    /** A texture from the APK's assets: [repeat] tiles it (detail and weave maps, the room's longitude). */
    private fun texture(asset: String, repeat: Boolean = false, mipmaps: Boolean = true): Int {
        val bitmap = runCatching {
            context.assets.open(asset).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPremultiplied = false }) }
        }.getOrNull() ?: run {
            PrismLogger.logError("AetherScanRenderer", "Missing texture $asset", null)
            return 0
        }
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (mipmaps) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        val wrap = if (repeat) GLES30.GL_REPEAT else GLES30.GL_CLAMP_TO_EDGE
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, wrap)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        if (mipmaps) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        bitmap.recycle()
        return ids[0]
    }

    private fun program(vertex: String, fragment: String): Int {
        fun compile(type: Int, source: String): Int {
            val id = GLES30.glCreateShader(type)
            GLES30.glShaderSource(id, source)
            GLES30.glCompileShader(id)
            val status = IntArray(1)
            GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) PrismLogger.logError("AetherScanRenderer", "Shader compile failed: " + GLES30.glGetShaderInfoLog(id), null)
            return id
        }
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
        val id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, vs)
        GLES30.glAttachShader(id, fs)
        GLES30.glLinkProgram(id)
        val status = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) PrismLogger.logError("AetherScanRenderer", "Shader link failed: " + GLES30.glGetProgramInfoLog(id), null)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return id
    }

    companion object {
        private const val FOV_Y_DEGREES = 35f
        private const val SHADOW_SIZE = 2048
        /** The sun through the window, the room's image-based light, and the exposure (tuned against Replika's). */
        private const val KEY_GAIN = 0.7f
        private const val ENV_GAIN = 1.8f
        private const val EXPOSURE = 0.85f
        /** The city's meter: exposure = CITY_METER / (sun + sky), so sunlit 35 % grey sits at a photograph's mid-tone. */
        private const val CITY_METER = 1.29f
        private const val SUNLIT_SHARE = 0.45f
        /** The luminance of the shaders' KEY_COLOUR (1, 0.9, 0.78). */
        private const val KEY_COLOUR_LUM = 0.912f
        /** The scan's normal map is OpenGL-convention, read through texture coordinates whose v the .pscan flipped. */
        private const val NORMAL_FLIP_Y = -1f
        private val BODY_ATTRIBUTES = listOf("aPos" to 3, "aNormal" to 3, "aUv" to 2, "aFold" to 3, "aHair" to 1, "aPart" to 1, "aArm" to 1, "aUvScale" to 1, "aFace" to 3)
        private val CLOTH_ATTRIBUTES = listOf("aPos" to 3, "aNormal" to 3, "aPat" to 2, "aEdge" to 1, "aArm" to 1)
        private val HAIR_ATTRIBUTES = listOf("aPos" to 3, "aTangent" to 3, "aNormal" to 3, "aAlong" to 1, "aSeed" to 1)
        /** Haze: the share of light lost per metre between her and the far blocks. */
        private const val CITY_FOG = 0.0035f
        /** Head (2), arms (4), eyes (2), brows (2), smile (2), jaw, rounding, blink. */
        private const val POSE_CHANNELS = 15
        /** How fast the shown pose follows the brain's (s): her body moves between acts rather than jumping. */
        private const val POSE_SMOOTH_S = 0.15f
        /** A hand's length beyond the wrist (m), for where the elbow sits along the arm. */
        private const val HAND_M = 0.18f
        /** Her irises' colour (green-hazel, as scanned). */
        private val IRIS_COLOUR = floatArrayOf(0.34f, 0.33f, 0.22f)
        private val BLINK_FRAMES = floatArrayOf(47f, 143f, 191f, 296f)
        /** The sun through the room's window, on her right (the room is built around it: art/blender/aether_room.py). */
        private val KEY_DIR = normalise(0.55f, 0.38f, 0.74f)
        private val BIAS = floatArrayOf(0.5f, 0f, 0f, 0f, 0f, 0.5f, 0f, 0f, 0f, 0f, 0.5f, 0f, 0.5f, 0.5f, 0.5f, 1f)
        /** The camera eases to where the finger put it over this long (s): touch events and frames never line up. */
        private const val CAMERA_EASE_S = 0.045f
        /** The farthest a tap sends her (m). */
        private const val MAX_TAP_M = 60f
        /** Other Aethers are drawn within this distance of her (m), the nearest few. */
        private const val OTHER_RANGE_M = 80f
        private const val MAX_OTHERS = 4
        /** How quickly another Aether's drawn position follows what her device reports (s). */
        private const val OTHER_EASE_S = 0.25f

        private fun normalise(x: Float, y: Float, z: Float): FloatArray {
            val length = sqrt(x * x + y * y + z * z)
            return floatArrayOf(x / length, y / length, z / length)
        }

        @Volatile private var cachedBody: java.lang.ref.SoftReference<ScanBody>? = null

        /** The scan, parsed once per process and shared by every view that shows her. */
        fun loadBody(context: Context): ScanBody {
            cachedBody?.get()?.let { return it }
            synchronized(this) {
                cachedBody?.get()?.let { return it }
                val bytes = context.assets.open("3dmodels/aether_scan/Aether.pscan").use { it.readBytes() }
                return ScanBody.parse(bytes).also { cachedBody = java.lang.ref.SoftReference(it) }
            }
        }
    }
}
