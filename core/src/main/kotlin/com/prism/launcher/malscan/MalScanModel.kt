package com.prism.launcher.malscan

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject

/**
 * What MalScan finds, in a form every part of it shares: the analyzer in the sandbox process, the AI
 * ranking in the main process, the page, the history and the mesh.
 */
enum class Severity(val weight: Int, val label: String) {
    INFO(0, "Info"),
    LOW(1, "Low"),
    MEDIUM(4, "Medium"),
    HIGH(9, "High"),
    CRITICAL(20, "Critical"),
}

enum class Category(val label: String) {
    PERMISSION("Dangerous permissions"),
    API("Suspicious API calls"),
    DATA_FLOW("Data flow to the network"),
    URL("Embedded URLs"),
    NATIVE("Native libraries"),
    OBFUSCATION("Obfuscation and packing"),
    DYNAMIC_CODE("Downloaded or hidden code"),
    VULNERABILITY("Vulnerabilities"),
    DEVICE("Device settings"),
    BEHAVIOUR("Sandbox behaviour"),
    INTEL("Threat intelligence"),
    MVT("Mobile Verification Toolkit"),
}

data class Finding(
    val category: Category,
    val severity: Severity,
    val title: String,
    val detail: String,
    val evidence: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("c", category.name).put("s", severity.name).put("t", title).put("d", detail)
        .put("e", JSONArray().apply { evidence.take(MAX_EVIDENCE).forEach { put(it.take(300)) } })

    companion object {
        const val MAX_EVIDENCE = 12

        fun fromJson(o: JSONObject): Finding? = runCatching {
            Finding(
                Category.valueOf(o.getString("c")), Severity.valueOf(o.getString("s")),
                o.getString("t"), o.optString("d"),
                o.optJSONArray("e")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            )
        }.getOrNull()
    }
}

enum class Verdict(val label: String) {
    CLEAN("No threats found"),
    LOW_RISK("Low risk"),
    SUSPICIOUS("Suspicious"),
    MALICIOUS("Likely malware"),
    KNOWN_MALWARE("Known malware"),
}

/**
 * What the platform knows about an app before its APK is opened. On Android this comes from
 * PackageManager, which is more reliable than re-parsing the manifest: it is what the system enforces.
 */
data class AppFacts(
    val packageName: String,
    val label: String = packageName,
    val versionName: String = "",
    val installer: String? = null,
    val isSystem: Boolean = false,
    val hasLauncherIcon: Boolean = true,
    val targetSdk: Int = 0,
    val debuggable: Boolean = false,
    val allowBackup: Boolean = false,
    val usesCleartext: Boolean = false,
    val requestedPermissions: List<String> = emptyList(),
    val grantedPermissions: List<String> = emptyList(),
    /** Services by the permission that binds them, e.g. BIND_ACCESSIBILITY_SERVICE. */
    val boundServices: Map<String, List<String>> = emptyMap(),
    val exportedUnprotected: List<String> = emptyList(),
    val receiverActions: List<String> = emptyList(),
    val certSha256: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("pkg", packageName).put("label", label).put("ver", versionName).put("inst", installer ?: "")
        .put("sys", isSystem).put("launcher", hasLauncherIcon).put("target", targetSdk)
        .put("debug", debuggable).put("backup", allowBackup).put("clear", usesCleartext)
        .put("req", JSONArray(requestedPermissions)).put("granted", JSONArray(grantedPermissions))
        .put("bound", JSONObject().apply { boundServices.forEach { (k, v) -> put(k, JSONArray(v)) } })
        .put("exported", JSONArray(exportedUnprotected)).put("actions", JSONArray(receiverActions))
        .put("certs", JSONArray(certSha256))

    companion object {
        private fun JSONArray?.strings(): List<String> = this?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

        fun fromJson(o: JSONObject): AppFacts = AppFacts(
            packageName = o.getString("pkg"), label = o.optString("label"), versionName = o.optString("ver"),
            installer = o.optString("inst").ifBlank { null }, isSystem = o.optBoolean("sys"),
            hasLauncherIcon = o.optBoolean("launcher", true), targetSdk = o.optInt("target"),
            debuggable = o.optBoolean("debug"), allowBackup = o.optBoolean("backup"), usesCleartext = o.optBoolean("clear"),
            requestedPermissions = o.optJSONArray("req").strings(), grantedPermissions = o.optJSONArray("granted").strings(),
            boundServices = o.optJSONObject("bound")?.let { b -> b.keys().asSequence().associateWith { b.optJSONArray(it).strings() } } ?: emptyMap(),
            exportedUnprotected = o.optJSONArray("exported").strings(), receiverActions = o.optJSONArray("actions").strings(),
            certSha256 = o.optJSONArray("certs").strings(),
        )
    }
}

/** A method the analyzer thinks a person (or the AI) should read, with its smali. */
data class CodeExcerpt(val where: String, val why: String, val smali: String) {
    fun toJson(): JSONObject = JSONObject().put("w", where).put("y", why).put("s", smali)

    companion object {
        fun fromJson(o: JSONObject) = CodeExcerpt(o.optString("w"), o.optString("y"), o.optString("s"))
    }
}

/** A payload the app carried, dropped or downloaded, found by hash and type. */
data class Payload(val origin: String, val sha256: String, val kind: String, val size: Long) {
    fun toJson(): JSONObject = JSONObject().put("o", origin).put("h", sha256).put("k", kind).put("n", size)

    companion object {
        fun fromJson(o: JSONObject) = Payload(o.optString("o"), o.optString("h"), o.optString("k"), o.optLong("n"))
    }
}

data class AppReport(
    val facts: AppFacts,
    val apkSha256: String,
    val findings: List<Finding>,
    val excerpts: List<CodeExcerpt> = emptyList(),
    val payloads: List<Payload> = emptyList(),
    val urls: List<String> = emptyList(),
    val stats: String = "",
    val aiSummary: String? = null,
    val scannedAt: Long = System.currentTimeMillis(),
) {
    val score: Int get() = MalScanScoring.score(findings)
    val verdict: Verdict get() = MalScanScoring.verdict(findings)

    fun toJson(): JSONObject = JSONObject()
        .put("facts", facts.toJson()).put("sha", apkSha256)
        .put("f", JSONArray().apply { findings.forEach { put(it.toJson()) } })
        .put("x", JSONArray().apply { excerpts.forEach { put(it.toJson()) } })
        .put("p", JSONArray().apply { payloads.forEach { put(it.toJson()) } })
        .put("u", JSONArray(urls.take(200)))
        .put("stats", stats).put("ai", aiSummary ?: "").put("at", scannedAt)

    companion object {
        fun fromJson(o: JSONObject): AppReport = AppReport(
            facts = AppFacts.fromJson(o.getJSONObject("facts")),
            apkSha256 = o.optString("sha"),
            findings = o.optJSONArray("f")?.let { a -> (0 until a.length()).mapNotNull { Finding.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
            excerpts = o.optJSONArray("x")?.let { a -> (0 until a.length()).map { CodeExcerpt.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
            payloads = o.optJSONArray("p")?.let { a -> (0 until a.length()).map { Payload.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
            urls = o.optJSONArray("u")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            stats = o.optString("stats"),
            aiSummary = o.optString("ai").ifBlank { null },
            scannedAt = o.optLong("at"),
        )
    }
}

/**
 * Turning findings into a verdict. FIXED RULES, NOT THE AI: the AI explains and re-ranks within a
 * verdict, but a model can be argued with by text inside the very app it is reading, so it never
 * decides on its own that an app is clean.
 */
object MalScanScoring {
    fun score(findings: List<Finding>): Int = findings.sumOf { it.severity.weight }

    fun verdict(findings: List<Finding>): Verdict {
        if (findings.any { it.category == Category.INTEL && it.severity == Severity.CRITICAL }) return Verdict.KNOWN_MALWARE
        val critical = findings.count { it.severity == Severity.CRITICAL }
        val high = findings.count { it.severity == Severity.HIGH }
        val total = score(findings)
        return when {
            critical >= 1 || (high >= 3 && total >= 40) -> Verdict.MALICIOUS
            high >= 1 || total >= 18 -> Verdict.SUSPICIOUS
            total >= 5 -> Verdict.LOW_RISK
            else -> Verdict.CLEAN
        }
    }
}
