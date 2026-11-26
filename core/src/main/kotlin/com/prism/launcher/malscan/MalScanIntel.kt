package com.prism.launcher.malscan

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import java.io.File

/**
 * What MalScan already knows is bad: MVT's published indicators, this device's own confirmed hits,
 * and the hits other mesh devices agreed on. Kept on disk under Prism's data folder.
 */
object MalScanIntel {

    private const val TAG = "PrismMalScanIntel"

    private fun dir(): File = File(PrismPlatform.host.dataDir(), "malscan").apply { mkdirs() }

    // ── MVT indicators ─────────────────────────────────────────────────────────

    @Volatile private var mvtCache: List<Mvt.Indicator>? = null

    fun mvtIndicators(): List<Mvt.Indicator> {
        mvtCache?.let { return it }
        val file = File(dir(), "mvt-indicators.json")
        val list = runCatching {
            val a = JSONArray(file.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { Mvt.Indicator(it.getString("t"), it.getString("v"), it.optString("c")) }
        }.getOrDefault(emptyList())
        mvtCache = list
        return list
    }

    fun mvtUpdatedAt(): Long = File(dir(), "mvt-indicators.json").takeIf { it.isFile }?.lastModified() ?: 0L

    fun saveMvt(indicators: List<Mvt.Indicator>) {
        val a = JSONArray()
        indicators.forEach { a.put(JSONObject().put("t", it.type).put("v", it.value).put("c", it.campaign)) }
        File(dir(), "mvt-indicators.json").writeText(a.toString())
        mvtCache = indicators
    }

    /**
     * Downloads every STIX2 bundle in the mvt-indicators index. This is MalScan's ONLY outbound request,
     * it sends nothing about the phone, and it runs only when the user asks for it.
     */
    fun refreshMvt(fetch: (String) -> String?, progress: (String) -> Unit = {}): Int {
        val index = fetch(Mvt.INDEX_URL) ?: error("Could not reach the MVT indicator index")
        val sources = Mvt.parseIndex(index)
        val all = ArrayList<Mvt.Indicator>()
        sources.forEachIndexed { i, source ->
            progress("Indicators ${i + 1}/${sources.size}: ${source.name}")
            fetch(source.url)?.let { all += Mvt.parseStix(it, source.name) }
        }
        if (all.isEmpty()) error("The indicator files were empty")
        saveMvt(all.distinct())
        PrismPlatform.log.info(TAG, "MVT indicators updated: ${all.size} from ${sources.size} sources")
        return all.size
    }

    // ── This device's own hits ─────────────────────────────────────────────────

    data class LocalHit(val packageName: String, val label: String, val sha256: String, val certs: List<String>, val verdict: String, val at: Long)

    fun localHits(): List<LocalHit> = runCatching {
        val a = JSONArray(File(dir(), "local-hits.json").readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            LocalHit(o.getString("p"), o.optString("l"), o.getString("h"),
                o.optJSONArray("c")?.let { c -> (0 until c.length()).map { c.getString(it) } } ?: emptyList(),
                o.optString("v"), o.optLong("t"))
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun recordLocalHit(report: AppReport) {
        val hits = localHits().filterNot { it.sha256 == report.apkSha256 } +
            LocalHit(report.facts.packageName, report.facts.label, report.apkSha256, report.facts.certSha256, report.verdict.name, System.currentTimeMillis())
        val a = JSONArray()
        hits.takeLast(500).forEach { h ->
            a.put(JSONObject().put("p", h.packageName).put("l", h.label).put("h", h.sha256).put("c", JSONArray(h.certs)).put("v", h.verdict).put("t", h.at))
        }
        File(dir(), "local-hits.json").writeText(a.toString())
    }

    // ── Lookups ────────────────────────────────────────────────────────────────

    /** Findings from everything known, for one scanned app. */
    fun lookup(report: AppReport): List<Finding> {
        val out = ArrayList<Finding>()
        val sha = report.apkSha256.lowercase()
        val certs = report.facts.certSha256.map { it.lowercase() }.toSet()
        val pkg = report.facts.packageName.lowercase()
        mvtIndicators().forEach { ioc ->
            val v = ioc.value.lowercase()
            val hit = when (ioc.type.lowercase()) {
                "app:id" -> v == pkg
                "app:cert_hash", "app:cert" -> v in certs
                "file:hashes.sha256", "file:hashes.'sha-256'" -> v == sha
                else -> false
            }
            if (hit) out += Finding(Category.INTEL, Severity.CRITICAL, "Matches published spyware indicators",
                "Investigators list this ${if (ioc.type.startsWith("app:id")) "package name" else "file"} as part of ${ioc.campaign}.", listOf("${ioc.type} = ${ioc.value}"))
        }
        localHits().firstOrNull { it.sha256 == sha && it.packageName != report.facts.packageName }?.let {
            out += Finding(Category.INTEL, Severity.HIGH, "Same file as an app flagged here before", "Earlier flagged as ${it.label} (${it.verdict}).")
        }
        MalScanMesh.agreed().forEach { agreed ->
            val match = (agreed.type == "sha256" && agreed.value == sha) || (agreed.type == "cert" && agreed.value in certs)
            if (match) out += Finding(Category.INTEL, Severity.HIGH, "Reported as malware by ${agreed.reporters} mesh devices",
                "Independent devices on your meshnet each flagged this ${if (agreed.type == "cert") "signing key" else "file"} and signed their reports. " +
                    "Mesh reports alone never remove anything: this raises the alarm so you can look.",
                agreed.reasons.take(4))
        }
        return out
    }
}
