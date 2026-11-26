package com.prism.launcher.aether

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import com.prism.launcher.PrismApp
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings
import com.prism.launcher.aether.look.AetherLook
import com.prism.launcher.mesh.PrismMeshService
import java.util.concurrent.ConcurrentHashMap

/**
 * Aethers on the meshnet: while her city is on screen and this device is on a meshnet (serving it, or a client,
 * bridge or relay of one), each device announces its Aether -- what she is wearing, where she stands in the city and
 * which way she faces, and what her brain is telling her spinal cord -- a few times a second, and draws the others'
 * Aethers where they stand ([AetherScanRenderer]: each built from her look, walking on her own spinal cord driven by
 * the commands that arrive, so her steps are made here, not streamed).
 *
 * ONE CITY. Each install has its own city (a seed of its own, kept). A device serving the meshnet keeps its city;
 * a client, bridge or relay walks in the server's -- the seed arrives in the server's announcements -- so everyone
 * on a meshnet stands in the same streets. Off the meshnet, or before the server has been heard, it is this
 * device's own.
 *
 * Datagrams on the mesh control plane ([OPCODE_AETHER_PRESENCE]), JSON: small, lossy and idempotent (a lost one is
 * replaced 200 ms later). The look, the only large part, rides along once a second and when it changes.
 */
object AetherMeshPresence {

    const val OPCODE_AETHER_PRESENCE: Byte = 0x3C

    /** Another device's Aether, as last heard. */
    class Remote(val id: String) {
        @Volatile var look: AetherLook? = null
        @Volatile var lookHash: Int = 0
        @Volatile var x = 0f
        @Volatile var z = 0f
        @Volatile var heading = 0f
        @Volatile var drive = 0f
        @Volatile var turn = 0f
        @Volatile var heardAt = 0L
        @Volatile var serving = false
        @Volatile var seed = 0L
    }

    /** What this device's Aether is doing, for the announcement (the renderer's state). */
    class Mine(val x: Float, val z: Float, val heading: Float, val drive: Float, val turn: Float, val look: AetherLook?)

    val remotes = ConcurrentHashMap<String, Remote>()

    /** The city everyone here walks in: the server's on a meshnet (once heard), else this install's own. */
    @Volatile var citySeed: Long = ownSeed()
        private set

    @Volatile private var source: (() -> Mine?)? = null
    @Volatile private var thread: Thread? = null

    /** This install's own city: chosen once, kept. */
    fun ownSeed(): Long = runCatching {
        val prefs = PrismPlatform.host.prefs(PREFS)
        prefs.getString(KEY_SEED, null)?.toLongOrNull() ?: (1934L + (java.util.Random().nextInt(1_000_000) + 1)).also {
            prefs.putString(KEY_SEED, it.toString())
        }
    }.getOrDefault(1934L)

    /** This install's id on the meshnet (not the IP: that changes with the network). */
    val selfId: String by lazy {
        runCatching {
            val prefs = PrismPlatform.host.prefs(PREFS)
            prefs.getString(KEY_ID, null) ?: java.util.UUID.randomUUID().toString().take(12).also { prefs.putString(KEY_ID, it) }
        }.getOrDefault("local")
    }

    /** Where this Aether first stands, so Aethers meeting on a meshnet do not stand inside each other: along her sidewalk. */
    fun spawnOffset(): Float = ((selfId.hashCode() and 0x7fffffff) % 9 - 4) * 1.6f

    /** Starts announcing what [mine] says, five times a second, while on a meshnet (idempotent; the latest source wins). */
    fun start(mine: () -> Mine?) {
        source = mine
        if (thread?.isAlive == true) return
        thread = Thread({ loop() }, "aether-presence").apply { isDaemon = true; start() }
    }

    fun stop() {
        source = null
        thread?.interrupt()
        thread = null
        remotes.clear()
    }

    private fun serving(): Boolean = runCatching {
        PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER && PrismApp.instance.tunnelEngine.isPrismServerRunning()
    }.getOrDefault(false)

    private fun loop() {
        var tick = 0
        var lastLookHash = 0
        val own = ownSeed()
        try {
            while (!Thread.currentThread().isInterrupted) {
                val src = source ?: break
                val onMesh = runCatching { PrismMeshService.isOnMesh() }.getOrDefault(false)
                val now = System.currentTimeMillis()
                remotes.values.removeIf { now - it.heardAt > STALE_MS }
                val serving = onMesh && serving()
                // The city: ours when serving or alone; the server's when we are its client, bridge or relay.
                citySeed = if (!onMesh || serving) own else remotes.values.filter { it.serving }.maxByOrNull { it.heardAt }?.seed ?: own
                if (onMesh) src()?.let { m ->
                    val lookJson = m.look?.toJson()
                    val hash = lookJson?.hashCode() ?: 0
                    val o = JSONObject()
                        .put("v", 1).put("id", selfId).put("srv", serving).put("seed", own)
                        .put("x", m.x.toDouble()).put("z", m.z.toDouble()).put("h", m.heading.toDouble())
                        .put("d", m.drive.toDouble()).put("t", m.turn.toDouble()).put("lh", hash)
                    if (lookJson != null && (tick % LOOK_EVERY == 0 || hash != lastLookHash)) { o.put("look", lookJson); lastLookHash = hash }
                    PrismMeshService.broadcastToOthers(OPCODE_AETHER_PRESENCE, o.toString())
                }
                tick++
                Thread.sleep(PERIOD_MS)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            PrismLogger.logError(TAG, "Aether presence stopped", e)
        }
    }

    /** A peer's announcement (from [PrismMeshService]'s dispatch). */
    fun onPresence(peerIp: String, payload: String) {
        runCatching {
            val o = JSONObject(payload)
            val id = o.optString("id").ifBlank { peerIp }
            if (id == selfId) return
            val r = remotes.getOrPut(id) { Remote(id) }
            r.x = o.optDouble("x", 0.0).toFloat(); r.z = o.optDouble("z", 0.0).toFloat(); r.heading = o.optDouble("h", 0.0).toFloat()
            r.drive = o.optDouble("d", 0.0).toFloat().coerceIn(0f, 1f); r.turn = o.optDouble("t", 0.0).toFloat().coerceIn(-1f, 1f)
            r.serving = o.optBoolean("srv", false); r.seed = o.optLong("seed", 0L)
            val lh = o.optInt("lh", 0)
            if (o.has("look") && lh != r.lookHash) { r.look = AetherLook.fromJson(o.optString("look")); r.lookHash = lh }
            r.heardAt = System.currentTimeMillis()
        }.onFailure { PrismLogger.logError(TAG, "A malformed Aether presence from $peerIp", it) }
    }

    private const val TAG = "AetherMeshPresence"
    private const val PREFS = "aether_city"
    private const val KEY_SEED = "seed"
    private const val KEY_ID = "presence_id"
    private const val PERIOD_MS = 200L
    /** The look rides along once a second (every fifth announcement), and whenever it changes. */
    private const val LOOK_EVERY = 5
    private const val STALE_MS = 4_000L
}
