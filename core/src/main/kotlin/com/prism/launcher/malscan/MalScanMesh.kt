package com.prism.launcher.malscan

import com.prism.core.MeshTransport
import com.prism.core.PrismPlatform
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.security.PqCrypto
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Sharing positive hits with other MalScan devices on the meshnet.
 *
 * ## ONLY INDICATORS, NEVER CONTEXT
 *
 * A report is a hash and a reason: the APK's SHA-256 or its signing certificate's, plus one line of why.
 * No package list, no device name, no user. A device's list of hits would otherwise say what is
 * installed on it, which is the kind of thing this whole feature exists to protect.
 *
 * ## SIGNED, AND SEVERAL MUST AGREE
 *
 * Every report is signed with a MalScan-only Ed25519 key (unrelated to the wallet, the mesh keys or
 * MeshChat, so it links to nothing). A hash counts as agreed only when [QUORUM] different keys have
 * reported it. One poisoned device cannot get Signal flagged by itself; and even an agreed hash only
 * RAISES AN ALARM here (see [MalScanIntel.lookup]) -- nothing is removed or blocked on the mesh's word.
 *
 * The limit, stated: a single attacker can mint several keys. Quorum raises the cost of poisoning; it
 * does not make it impossible. That is why the consequence of a mesh report is a warning and a
 * re-scan, never an action.
 *
 * ## NO QUERIES TO PROBE
 *
 * There is no "do you know hash X?" message. A peer can only ask for EVERYTHING ([OPCODE_SYNC]), gets
 * the same answer every other peer gets, and gets it at most once per [SYNC_INTERVAL_MS]. Incoming
 * reports are rate limited per sender too.
 */
object MalScanMesh {

    const val OPCODE_REPORT: Byte = 0x75
    const val OPCODE_SYNC: Byte = 0x76

    const val QUORUM = 3
    private const val TAG = "PrismMalScanMesh"
    private const val PREFS = "prism_malscan_mesh"
    private const val SYNC_INTERVAL_MS = 10 * 60_000L
    private const val MAX_AGE_MS = 90L * 24 * 60 * 60_000
    private const val REPORTS_PER_MINUTE_PER_PEER = 40
    private const val MAX_STORED = 5_000
    private const val PER_PACKET = 30

    /** A hash at least [QUORUM] devices agree on. */
    data class Agreed(val type: String, val value: String, val reporters: Int, val reasons: List<String>)

    private class Report(val type: String, val value: String, val reason: String, val at: Long, val key: String, val signature: String) {
        fun signedBytes(): ByteArray = "prism-malscan-v1|$type|$value|$reason|$at".toByteArray()
        fun toJson(): JSONObject = JSONObject().put("t", type).put("v", value).put("r", reason).put("ts", at).put("k", key).put("s", signature)
    }

    // indicator "type:value" -> reporter key -> report
    private val reports = ConcurrentHashMap<String, ConcurrentHashMap<String, Report>>()
    private val inbound = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val lastSyncAnswer = ConcurrentHashMap<String, Long>()
    @Volatile private var loaded = false

    /** Whether this device shares and accepts hits. On by default: the user asked for automatic immunity. */
    fun enabled(): Boolean = PrismPlatform.host.prefs(PREFS).getBoolean("enabled", true)

    fun setEnabled(on: Boolean) { PrismPlatform.host.prefs(PREFS).putBoolean("enabled", on) }

    /** For a host that dispatches through [com.prism.core.MeshCore] (the desktop). Android dispatches itself. */
    fun installOnMeshCore() {
        com.prism.core.MeshCore.register(OPCODE_REPORT) { peerIp, payload ->
            Thread({ onReport(peerIp, payload) }, "malscan-report").apply { isDaemon = true }.start(); true
        }
        com.prism.core.MeshCore.register(OPCODE_SYNC) { peerIp, _ ->
            Thread({ onSync(peerIp) }, "malscan-sync").apply { isDaemon = true }.start(); true
        }
    }

    // ── Keys ───────────────────────────────────────────────────────────────────

    private fun key(): PqCrypto.SignKeyPair {
        val prefs = PrismPlatform.host.prefs(PREFS)
        val stored = prefs.getString("key", null)
        if (stored != null) runCatching {
            val seed = Base64.getDecoder().decode(stored)
            return PqCrypto.signGenerate(seed)
        }
        val seed = PqCrypto.randomBytes(32)
        prefs.putString("key", Base64.getEncoder().encodeToString(seed))
        prefs.flush()
        return PqCrypto.signGenerate(seed)
    }

    // ── Sending ────────────────────────────────────────────────────────────────

    /** Shares a confirmed local hit: its APK hash and each signing certificate's hash. */
    fun share(report: AppReport) {
        if (!enabled() || !MeshTransport.isOnMesh()) return
        val reason = "${report.verdict.label}: " + report.findings.filter { it.severity.weight >= Severity.HIGH.weight }
            .take(2).joinToString("; ") { it.title }
        val mine = buildList {
            if (report.apkSha256.matches(HEX64)) add(sign("sha256", report.apkSha256, reason))
            report.facts.certSha256.map { it.lowercase() }.filter { it.matches(HEX64) }.forEach { add(sign("cert", it, reason)) }
        }
        mine.forEach { store(it) }
        persist()
        MeshTransport.announce(OPCODE_REPORT, JSONArray().apply { mine.forEach { put(it.toJson()) } }.toString())
    }

    private fun sign(type: String, value: String, reason: String): Report {
        val k = key()
        val clean = sanitise(reason)
        val at = System.currentTimeMillis()
        val unsigned = Report(type, value, clean, at, Base64.getEncoder().encodeToString(k.publicKey), "")
        val signature = Base64.getEncoder().encodeToString(PqCrypto.sign(k.privateKey, unsigned.signedBytes()))
        return Report(type, value, clean, at, unsigned.key, signature)
    }

    /** Asks the mesh for everything it holds. The answer is the same for every asker. */
    fun requestSync() {
        if (!enabled() || !MeshTransport.isOnMesh()) return
        MeshTransport.announce(OPCODE_SYNC, "{}")
    }

    /** Re-announces this device's own reports; called on a slow timer. */
    fun gossip() {
        if (!enabled() || !MeshTransport.isOnMesh()) return
        ensureLoaded()
        val myKey = Base64.getEncoder().encodeToString(key().publicKey)
        val mine = reports.values.mapNotNull { it[myKey] }
        mine.chunked(PER_PACKET).forEach { chunk ->
            MeshTransport.announce(OPCODE_REPORT, JSONArray().apply { chunk.forEach { put(it.toJson()) } }.toString())
        }
    }

    // ── Receiving ──────────────────────────────────────────────────────────────

    fun onReport(peerIp: String, payload: String) {
        if (!enabled()) return
        ensureLoaded()
        val array = runCatching { JSONArray(payload) }.getOrNull() ?: return
        var accepted = 0
        for (i in 0 until minOf(array.length(), PER_PACKET)) {
            if (!allow(peerIp)) break
            val o = array.optJSONObject(i) ?: continue
            val r = runCatching {
                Report(o.getString("t"), o.getString("v").lowercase(), sanitise(o.optString("r")), o.getLong("ts"), o.getString("k"), o.getString("s"))
            }.getOrNull() ?: continue
            if (valid(r)) { store(r); accepted++ }
        }
        if (accepted > 0) persist()
    }

    fun onSync(peerIp: String) {
        if (!enabled()) return
        val now = System.currentTimeMillis()
        if (now - (lastSyncAnswer[peerIp] ?: 0L) < SYNC_INTERVAL_MS) return
        lastSyncAnswer[peerIp] = now
        ensureLoaded()
        val all = reports.values.flatMap { it.values }.filter { now - it.at < MAX_AGE_MS }
        all.chunked(PER_PACKET).take(40).forEach { chunk ->
            MeshTransport.sendToPeer(peerIp, OPCODE_REPORT, JSONArray().apply { chunk.forEach { put(it.toJson()) } }.toString())
        }
    }

    private fun valid(r: Report): Boolean {
        if (r.type != "sha256" && r.type != "cert") return false
        if (!r.value.matches(HEX64)) return false
        val now = System.currentTimeMillis()
        if (r.at > now + 60 * 60_000L || now - r.at > MAX_AGE_MS) return false
        val publicKey = runCatching { Base64.getDecoder().decode(r.key) }.getOrNull() ?: return false
        val signature = runCatching { Base64.getDecoder().decode(r.signature) }.getOrNull() ?: return false
        return PqCrypto.verify(publicKey, r.signedBytes(), signature)
    }

    private fun allow(peerIp: String): Boolean {
        val now = System.currentTimeMillis()
        val times = inbound.getOrPut(peerIp) { ArrayDeque() }
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() > 60_000L) times.removeFirst()
            if (times.size >= REPORTS_PER_MINUTE_PER_PEER) return false
            times.addLast(now)
            return true
        }
    }

    private fun store(r: Report) {
        if (reports.size >= MAX_STORED && !reports.containsKey("${r.type}:${r.value}")) return
        val byKey = reports.getOrPut("${r.type}:${r.value}") { ConcurrentHashMap() }
        val existing = byKey[r.key]
        if (existing == null || existing.at < r.at) byKey[r.key] = r
    }

    // ── Agreement ──────────────────────────────────────────────────────────────

    /** Indicators that at least [QUORUM] distinct signing devices have reported. */
    fun agreed(): List<Agreed> {
        ensureLoaded()
        val now = System.currentTimeMillis()
        return reports.mapNotNull { (id, byKey) ->
            val live = byKey.values.filter { now - it.at < MAX_AGE_MS }
            if (live.size < QUORUM) null
            else Agreed(id.substringBefore(':'), id.substringAfter(':'), live.size, live.map { it.reason }.distinct())
        }
    }

    /** All reports held, with how many devices back each, for the Threat Database tab. */
    fun summary(): List<Agreed> {
        ensureLoaded()
        return reports.map { (id, byKey) -> Agreed(id.substringBefore(':'), id.substringAfter(':'), byKey.size, byKey.values.map { it.reason }.distinct()) }
            .sortedByDescending { it.reporters }
    }

    // ── Storage ────────────────────────────────────────────────────────────────

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            val a = JSONArray(PrismPlatform.host.prefs(PREFS).getString("reports", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val r = Report(o.getString("t"), o.getString("v"), o.optString("r"), o.getLong("ts"), o.getString("k"), o.getString("s"))
                if (valid(r)) store(r)
            }
        }.onFailure { PrismPlatform.log.warn(TAG, "Could not read stored mesh reports: ${it.message}") }
    }

    @Synchronized
    private fun persist() {
        val a = JSONArray()
        reports.values.flatMap { it.values }.sortedByDescending { it.at }.take(MAX_STORED).forEach { a.put(it.toJson()) }
        PrismPlatform.host.prefs(PREFS).putString("reports", a.toString())
    }

    /** One line, printable, short. A peer's reason is shown to the user and must not carry anything else. */
    private fun sanitise(reason: String): String =
        reason.filter { it.code in 0x20..0x7e || it.isLetterOrDigit() }.take(140)

    private val HEX64 = Regex("^[0-9a-f]{64}$")
}
