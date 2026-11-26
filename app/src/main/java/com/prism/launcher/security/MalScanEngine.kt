package com.prism.launcher.security

import android.Manifest
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.prism.core.PrismPlatform
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.malscan.ApkAnalyzer
import com.prism.launcher.malscan.AppFacts
import com.prism.launcher.malscan.AppReport
import com.prism.launcher.malscan.BehaviourSandbox
import com.prism.launcher.malscan.Category
import com.prism.launcher.malscan.Finding
import com.prism.launcher.malscan.MalScanAi
import com.prism.launcher.malscan.MalScanIntel
import com.prism.launcher.malscan.MalScanMesh
import com.prism.launcher.malscan.MalScanScoring
import com.prism.launcher.malscan.Mvt
import com.prism.launcher.malscan.Severity
import com.prism.launcher.malscan.Verdict
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runs MalScan's scans on the phone and keeps their history.
 *
 * QUICK: every app's permissions, API calls, data flows, URLs and native libraries (read in the
 * sandbox), the device's own settings, and -- with root -- a behaviour run for any app that showed
 * something. ADVANCED: the same plus full smali disassembly, vulnerability checks and the AI's
 * reading of the code; with root, a behaviour run of every app, what each app is connected to right
 * now, any code it has saved into its private folder, and (only if allowed) the payloads it tries to
 * download.
 */
object MalScanEngine {

    private const val TAG = "PrismMalScan"
    private const val PREFS = "prism_malscan"

    enum class Kind(val label: String) { QUICK("Quick scan"), ADVANCED("Advanced scan") }

    enum class Stage(val label: String) {
        IDLE("Ready"), PREPARING("Preparing"), CODE("Code analysis"), SANDBOX("Behavioural sandbox"),
        DEVICE("Device checks"), MVT("Mobile Verification Toolkit"), AI("On-device AI review"), DONE("Done"),
    }

    data class Progress(val percent: Int, val stage: Stage, val current: String, val message: String)

    data class Scan(
        val kind: Kind,
        val startedAt: Long,
        val finishedAt: Long,
        val reports: List<AppReport>,
        val cleanApps: Int,
        val device: List<Finding>,
        val mvt: List<Finding>,
        val notes: List<String>,
        val root: Boolean,
    ) {
        val flagged: List<AppReport> get() = reports.filter { it.verdict != Verdict.CLEAN }.sortedByDescending { it.score }
        val worst: Verdict get() = (reports.map { it.verdict } + listOf(MalScanScoring.verdict(device + mvt))).maxByOrNull { it.ordinal } ?: Verdict.CLEAN

        fun toJson(): JSONObject = JSONObject().put("k", kind.name).put("s", startedAt).put("f", finishedAt)
            .put("r", JSONArray().apply { flagged.forEach { put(it.toJson()) } }).put("c", cleanApps)
            .put("d", JSONArray().apply { device.forEach { put(it.toJson()) } })
            .put("m", JSONArray().apply { mvt.forEach { put(it.toJson()) } })
            .put("n", JSONArray(notes)).put("root", root)

        companion object {
            fun fromJson(o: JSONObject): Scan = Scan(
                Kind.valueOf(o.getString("k")), o.getLong("s"), o.getLong("f"),
                o.optJSONArray("r")?.let { a -> (0 until a.length()).map { AppReport.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
                o.optInt("c"),
                o.optJSONArray("d")?.let { a -> (0 until a.length()).mapNotNull { Finding.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
                o.optJSONArray("m")?.let { a -> (0 until a.length()).mapNotNull { Finding.fromJson(a.getJSONObject(it)) } } ?: emptyList(),
                o.optJSONArray("n")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                o.optBoolean("root"),
            )
        }
    }

    // ── Settings ───────────────────────────────────────────────────────────────

    private fun prefs() = PrismPlatform.host.prefs(PREFS)
    var mvtEnabled: Boolean
        get() = prefs().getBoolean("mvt", false)
        set(v) = prefs().putBoolean("mvt", v)
    var includeSystem: Boolean
        get() = prefs().getBoolean("system", false)
        set(v) = prefs().putBoolean("system", v)
    var allowDownloads: Boolean
        get() = prefs().getBoolean("downloads", false)
        set(v) = prefs().putBoolean("downloads", v)
    var useAi: Boolean
        get() = prefs().getBoolean("ai", true)
        set(v) = prefs().putBoolean("ai", v)

    // ── Running ────────────────────────────────────────────────────────────────

    @Volatile var running: Kind? = null; private set
    @Volatile var lastProgress = Progress(0, Stage.IDLE, "", ""); private set
    @Volatile private var cancelled = false
    private val listeners = CopyOnWriteArrayList<(Progress) -> Unit>()
    private val finishedListeners = CopyOnWriteArrayList<(Scan) -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun addListener(l: (Progress) -> Unit) { listeners += l }
    fun removeListener(l: (Progress) -> Unit) { listeners -= l }
    fun addFinishedListener(l: (Scan) -> Unit) { finishedListeners += l }
    fun removeFinishedListener(l: (Scan) -> Unit) { finishedListeners -= l }

    private fun report(percent: Int, stage: Stage, current: String, message: String = "") {
        val p = Progress(percent.coerceIn(0, 100), stage, current, message)
        lastProgress = p
        main.post { listeners.forEach { runCatching { it(p) } } }
    }

    fun cancel() { cancelled = true }

    @Synchronized
    fun start(context: Context, kind: Kind): Boolean {
        if (running != null) return false
        running = kind
        cancelled = false
        val app = context.applicationContext
        Thread({
            val scan = runCatching { scan(app, kind) }.getOrElse {
                PrismPlatform.log.error(TAG, "Scan failed", it)
                Scan(kind, System.currentTimeMillis(), System.currentTimeMillis(), emptyList(), 0, emptyList(), emptyList(),
                    listOf("The scan stopped: ${it.message}"), false)
            }
            saveHistory(scan)
            running = null
            report(100, Stage.DONE, "", if (cancelled) "Stopped" else "Finished")
            main.post { finishedListeners.forEach { runCatching { it(scan) } } }
        }, "malscan").apply { isDaemon = true; start() }
        return true
    }

    private fun scan(context: Context, kind: Kind): Scan {
        val started = System.currentTimeMillis()
        val notes = ArrayList<String>()
        report(0, Stage.PREPARING, "", "Listing apps")
        val pm = context.packageManager
        val root = RootShell.suPresent() && RootShell.available()
        notes += if (root) "Root is available: behavioural sandbox runs are on." else "No root: the behavioural sandbox is off; code analysis runs fully."

        val packages = installedPackages(pm).filter { info ->
            val ai = info.applicationInfo ?: return@filter false
            info.packageName != context.packageName &&
                (includeSystem || (ai.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
        }.sortedBy { it.packageName }

        val sandbox = MalScanSandbox(context)
        val depth = if (kind == Kind.ADVANCED) ApkAnalyzer.Depth.DEEP else ApkAnalyzer.Depth.QUICK
        val reports = ArrayList<AppReport>()
        val aiOk = useAi && MalScanAi.available()
        if (useAi && !aiOk) notes += MalScanAi.unavailableReason()
        val appShare = if (packages.isEmpty()) 0 else 78

        try {
            packages.forEachIndexed { i, info ->
                if (cancelled) return@forEachIndexed
                val label = runCatching { info.applicationInfo!!.loadLabel(pm).toString() }.getOrDefault(info.packageName)
                val percent = 2 + appShare * i / packages.size.coerceAtLeast(1)
                report(percent, Stage.CODE, label, "Reading ${i + 1} of ${packages.size}")
                val facts = factsFor(pm, info, label)
                val paths = apkPaths(info)
                var r = sandbox.analyze(paths, facts, depth).getOrElse { error ->
                    AppReport(facts, "", listOf(Finding(Category.API, Severity.INFO, "Could not be scanned", error.message ?: "unknown error")))
                }
                r = r.copy(findings = r.findings + MalScanIntel.lookup(r))

                // The behavioural sandbox: only with root, as asked. Quick scans run it where the code
                // analysis found something; advanced scans run it on every non-system app.
                if (root && !facts.isSystem && (kind == Kind.ADVANCED || r.verdict != Verdict.CLEAN) && !cancelled) {
                    report(percent, Stage.SANDBOX, label, "Running its code in the sandbox")
                    r = withBehaviour(r, sandbox.detonate(paths, facts))
                    if (kind == Kind.ADVANCED) {
                        r = withLiveObservation(r, info, sandbox)
                        if (allowDownloads) r = withDownloads(r, sandbox)
                    }
                }

                if (aiOk && !cancelled && (r.verdict.ordinal >= (if (kind == Kind.ADVANCED) Verdict.LOW_RISK else Verdict.SUSPICIOUS).ordinal)) {
                    report(percent, Stage.AI, label, "The on-device AI is reading the code")
                    r = MalScanAi.apply(r, runCatching { MalScanAi.review(r) }.getOrNull())
                }

                if (r.verdict.ordinal >= Verdict.MALICIOUS.ordinal) {
                    MalScanIntel.recordLocalHit(r)
                    runCatching { MalScanMesh.share(r) }
                }
                reports += r
            }
        } finally {
            sandbox.close()
        }

        report(82, Stage.DEVICE, "", "Checking the phone's settings")
        val device = runCatching { deviceChecks(context, pm) }.getOrElse { listOf(Finding(Category.DEVICE, Severity.INFO, "Device checks failed", it.message ?: "")) }

        val mvt = if (mvtEnabled && !cancelled) {
            report(88, Stage.MVT, "", "Comparing traces against published spyware indicators")
            runCatching { runMvt(context, notes) }.getOrElse { listOf(Finding(Category.MVT, Severity.INFO, "MVT could not run", it.message ?: "")) }
        } else emptyList()

        if (cancelled) notes += "Stopped before the end; results cover what was scanned."
        return Scan(kind, started, System.currentTimeMillis(), reports, reports.count { it.verdict == Verdict.CLEAN }, device, mvt, notes, root)
    }

    /** Scans one app on demand (from its detail screen, or when it is installed). */
    fun scanOne(context: Context, packageName: String, kind: Kind): AppReport? {
        val pm = context.packageManager
        val info = runCatching { packageInfo(pm, packageName) }.getOrNull() ?: return null
        val label = runCatching { info.applicationInfo!!.loadLabel(pm).toString() }.getOrDefault(packageName)
        val sandbox = MalScanSandbox(context)
        try {
            val facts = factsFor(pm, info, label)
            var r = sandbox.analyze(apkPaths(info), facts, if (kind == Kind.ADVANCED) ApkAnalyzer.Depth.DEEP else ApkAnalyzer.Depth.QUICK).getOrNull() ?: return null
            r = r.copy(findings = r.findings + MalScanIntel.lookup(r))
            if (useAi && MalScanAi.available() && r.verdict != Verdict.CLEAN) r = MalScanAi.apply(r, runCatching { MalScanAi.review(r) }.getOrNull())
            return r
        } finally {
            sandbox.close()
        }
    }

    // ── Package facts ──────────────────────────────────────────────────────────

    @Suppress("DEPRECATION") // The flag-int overloads are the only ones below API 33.
    private fun installedPackages(pm: PackageManager): List<PackageInfo> =
        runCatching { pm.getInstalledPackages(0) }.getOrDefault(emptyList())

    @Suppress("DEPRECATION")
    fun packageInfo(pm: PackageManager, name: String): PackageInfo {
        var flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
            PackageManager.GET_ACTIVITIES or PackageManager.GET_PROVIDERS
        flags = flags or if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        return pm.getPackageInfo(name, flags)
    }

    fun apkPaths(info: PackageInfo): List<String> {
        val ai = info.applicationInfo ?: return emptyList()
        return listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
    }

    @Suppress("DEPRECATION")
    fun factsFor(pm: PackageManager, light: PackageInfo, label: String): AppFacts {
        val info = runCatching { packageInfo(pm, light.packageName) }.getOrDefault(light)
        val ai = info.applicationInfo
        val requested = info.requestedPermissions?.toList() ?: emptyList()
        val granted = requested.filterIndexed { i, _ ->
            (info.requestedPermissionsFlags?.getOrNull(i) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
        }
        val bound = (info.services ?: emptyArray()).filter { it.permission?.startsWith("android.permission.BIND_") == true }
            .groupBy({ it.permission!! }, { it.name.substringAfterLast('.') })
        val admins = (info.receivers ?: emptyArray()).filter { it.permission == "android.permission.BIND_DEVICE_ADMIN" }
            .map { it.name.substringAfterLast('.') }
        val exported = buildList {
            info.activities?.filter { it.exported && it.permission == null }?.forEach { add(it.name.substringAfterLast('.')) }
            info.services?.filter { it.exported && it.permission == null }?.forEach { add(it.name.substringAfterLast('.')) }
            info.receivers?.filter { it.exported && it.permission == null }?.forEach { add(it.name.substringAfterLast('.')) }
            info.providers?.filter { it.exported && it.readPermission == null && it.writePermission == null }?.forEach { add(it.name.substringAfterLast('.')) }
        }
        val certs = runCatching {
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
            } else info.signatures
            signatures?.map { sig -> MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }
        }.getOrNull() ?: emptyList()
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(info.packageName).installingPackageName
            else pm.getInstallerPackageName(info.packageName)
        }.getOrNull()
        val flags = ai?.flags ?: 0
        return AppFacts(
            packageName = info.packageName, label = label, versionName = info.versionName ?: "",
            installer = installer, isSystem = (flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            hasLauncherIcon = pm.getLaunchIntentForPackage(info.packageName) != null,
            targetSdk = ai?.targetSdkVersion ?: 0,
            debuggable = (flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            allowBackup = (flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0,
            usesCleartext = (flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC) != 0,
            requestedPermissions = requested, grantedPermissions = granted,
            boundServices = bound + (if (admins.isNotEmpty()) mapOf("android.permission.BIND_DEVICE_ADMIN" to admins) else emptyMap()),
            exportedUnprotected = exported, certSha256 = certs,
        )
    }

    // ── Behaviour (root) ───────────────────────────────────────────────────────

    private fun withBehaviour(report: AppReport, result: Result<JSONObject>): AppReport {
        val behaviour = result.getOrElse {
            return report.copy(findings = report.findings + Finding(Category.BEHAVIOUR, Severity.INFO, "Sandbox run did not finish", it.message ?: ""))
        }
        val findings = ArrayList<Finding>()
        behaviour.optJSONArray("findings")?.let { a -> for (i in 0 until a.length()) Finding.fromJson(a.getJSONObject(i))?.let { findings += it } }
        val payloads = ArrayList<com.prism.launcher.malscan.Payload>()
        behaviour.optJSONArray("payloads")?.let { a ->
            for (i in 0 until a.length()) {
                val p = AppReport.fromJson(a.getJSONObject(i))
                payloads += com.prism.launcher.malscan.Payload("unpacked at runtime", p.apkSha256, "code", 0)
                p.findings.filter { it.severity.weight >= Severity.MEDIUM.weight }.take(6).forEach {
                    findings += it.copy(title = "Unpacked code: " + it.title)
                }
            }
        }
        val entries = behaviour.optJSONArray("entries")?.length() ?: 0
        val executed = behaviour.optLong("executed")
        val notes = behaviour.optJSONArray("notes")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        findings += Finding(Category.BEHAVIOUR, Severity.INFO, "Sandbox run: $entries entry points, $executed instructions",
            "Java code only; native libraries do not run in the sandbox, and an app that waits or detects analysis may stay quiet.", notes.take(6))
        return report.copy(findings = report.findings + findings, payloads = report.payloads + payloads,
            urls = (report.urls + (behaviour.optJSONArray("urls")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList())).distinct())
    }

    /** What the installed app is connected to right now, and any code it has saved privately. Root only. */
    private fun withLiveObservation(report: AppReport, info: PackageInfo, sandbox: MalScanSandbox): AppReport {
        val uid = info.applicationInfo?.uid ?: return report
        val findings = ArrayList<Finding>()
        val connections = (RootShell.run("cat /proc/net/tcp /proc/net/tcp6 2>/dev/null", 8_000) ?: "").lines().mapNotNull { line ->
            val cols = line.trim().split(Regex("\\s+"))
            if (cols.size < 8 || cols[0] == "sl") return@mapNotNull null
            if (cols[3] != "01" || cols[7].toIntOrNull() != uid) return@mapNotNull null
            decodeEndpoint(cols[2])
        }.distinct()
        if (connections.isNotEmpty()) findings += Finding(Category.BEHAVIOUR, Severity.INFO,
            "Connected to ${connections.size} address${if (connections.size == 1) "" else "es"} right now",
            "Live connections owned by this app, read from the kernel.", connections.take(12))

        val pkg = info.packageName
        val listing = RootShell.run(
            "for f in \$(find /data/data/$pkg /data/user_de/0/$pkg -type f -size -40M 2>/dev/null | head -400); do " +
                "printf '%s ' \"\$f\"; head -c 4 \"\$f\" | od -An -tx1 | tr -d ' \\n'; echo; done", 30_000,
        ).orEmpty()
        val codeFiles = listing.lines().mapNotNull { line ->
            val path = line.substringBeforeLast(' ').trim()
            val magic = line.substringAfterLast(' ').trim()
            val isCode = magic.startsWith("6465780a") || magic.startsWith("504b0304") || magic.startsWith("7f454c46")
            if (isCode && !path.contains("/lib/") && !path.endsWith(".zip")) path else null
        }.take(8)
        val payloads = ArrayList<com.prism.launcher.malscan.Payload>()
        codeFiles.forEach { path ->
            val bytes = RootShell.runBytes("cat '${path.replace("'", "")}'", 40 * 1024 * 1024) ?: return@forEach
            val sub = sandbox.analyzeBytes(bytes, path.substringAfterLast('/'), report.facts).getOrNull() ?: return@forEach
            payloads += com.prism.launcher.malscan.Payload("saved by the app: $path", sub.apkSha256, "code", bytes.size.toLong())
            val serious = sub.findings.filter { it.severity.weight >= Severity.MEDIUM.weight }
            findings += Finding(Category.DYNAMIC_CODE,
                if (sub.verdict.ordinal >= Verdict.SUSPICIOUS.ordinal) Severity.HIGH else Severity.LOW,
                "Code it saved privately: ${path.substringAfterLast('/')}",
                "This file is code the app wrote into its own storage after it was installed. Scanned as: ${sub.verdict.label}.",
                serious.take(5).map { it.title })
        }
        return report.copy(findings = report.findings + findings, payloads = report.payloads + payloads)
    }

    /**
     * Fetches what the app tries to download, ONLY with the user's explicit permission. The bytes go
     * from the network straight into the sandbox process; they are never written to storage and never
     * executed.
     */
    private fun withDownloads(report: AppReport, sandbox: MalScanSandbox): AppReport {
        val candidates = report.urls.filter { u ->
            (u.startsWith("http://") || u.startsWith("https://")) &&
                (Regex("(?i)\\.(apk|dex|jar|zip|so|bin|dat)(\\?|$)").containsMatchIn(u) || report.findings.any { f -> f.category == Category.BEHAVIOUR && f.evidence.contains(u) })
        }.distinct().take(5)
        val findings = ArrayList<Finding>()
        val payloads = ArrayList<com.prism.launcher.malscan.Payload>()
        candidates.forEach { url ->
            val bytes = fetch(url) ?: return@forEach
            if (!BehaviourSandbox.looksLikeCode(bytes)) return@forEach
            val sub = sandbox.analyzeBytes(bytes, url, report.facts).getOrNull() ?: return@forEach
            payloads += com.prism.launcher.malscan.Payload("downloaded from $url", sub.apkSha256, "code", bytes.size.toLong())
            findings += Finding(Category.DYNAMIC_CODE, if (sub.verdict.ordinal >= Verdict.SUSPICIOUS.ordinal) Severity.CRITICAL else Severity.MEDIUM,
                "Downloads code: ${url.take(80)}", "Fetched for analysis only, never run. Scanned as: ${sub.verdict.label}.",
                sub.findings.filter { it.severity.weight >= Severity.MEDIUM.weight }.take(5).map { it.title })
        }
        return report.copy(findings = report.findings + findings, payloads = report.payloads + payloads)
    }

    private fun fetch(url: String): ByteArray? = runCatching {
        val host = URL(url).host
        // Never let a sample's URL aim this phone at the user's own network.
        if (InetAddress.getAllByName(host).any { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress }) return null
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
            useCaches = false
        }
        try {
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > 20 * 1024 * 1024) return null
                }
                out.toByteArray()
            }
        } finally { connection.disconnect() }
    }.getOrNull()

    private fun decodeEndpoint(hex: String): String? = runCatching {
        val (addr, port) = hex.split(':')
        val p = port.toInt(16)
        val ip = if (addr.length == 8) {
            (0 until 4).map { addr.substring(6 - it * 2, 8 - it * 2).toInt(16) }.joinToString(".")
        } else {
            // IPv6 in /proc is four little-endian 32-bit words.
            val bytes = ByteArray(16)
            for (w in 0 until 4) for (b in 0 until 4) bytes[w * 4 + b] = addr.substring(w * 8 + (3 - b) * 2, w * 8 + (3 - b) * 2 + 2).toInt(16).toByte()
            InetAddress.getByAddress(bytes).hostAddress?.removePrefix("::ffff:") ?: return null
        }
        if (ip.startsWith("127.") || ip == "::1") null else "$ip:$p"
    }.getOrNull()

    // ── Device checks ──────────────────────────────────────────────────────────

    private fun deviceChecks(context: Context, pm: PackageManager): List<Finding> {
        val out = ArrayList<Finding>()
        val resolver = context.contentResolver
        fun label(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() }.getOrDefault(pkg)
        fun isSystemPkg(pkg: String) = runCatching { (pm.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0 }.getOrDefault(false)

        // Accessibility services that are switched on.
        val accessibility = (Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').filter { it.isNotBlank() }.map { it.substringBefore('/') }.distinct()
        val thirdPartyA11y = accessibility.filterNot { isSystemPkg(it) || it == context.packageName }
        if (thirdPartyA11y.isNotEmpty()) out += Finding(Category.DEVICE, Severity.MEDIUM,
            "${thirdPartyA11y.size} app${if (thirdPartyA11y.size == 1) " has" else "s have"} accessibility access",
            "Accessibility access lets an app read everything on screen and tap for you. Make sure you switched each of these on yourself.",
            thirdPartyA11y.map { label(it) })

        // Notification listeners.
        val listeners = (Settings.Secure.getString(resolver, "enabled_notification_listeners") ?: "")
            .split(':').filter { it.isNotBlank() }.map { it.substringBefore('/') }.distinct().filterNot { isSystemPkg(it) || it == context.packageName }
        if (listeners.isNotEmpty()) out += Finding(Category.DEVICE, Severity.LOW,
            "${listeners.size} app${if (listeners.size == 1) " reads" else "s read"} your notifications",
            "Notification access includes the codes banks and logins send.", listeners.map { label(it) })

        // Device administrators and hidden device management.
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val admins = dpm?.activeAdmins.orEmpty().map { it.packageName }.distinct().filterNot { it == context.packageName }
        val owners = admins.filter { runCatching { dpm!!.isDeviceOwnerApp(it) || dpm.isProfileOwnerApp(it) }.getOrDefault(false) }
        if (owners.isNotEmpty()) out += Finding(Category.DEVICE, Severity.HIGH, "This phone is managed by ${owners.joinToString { label(it) }}",
            "A device-management owner can install apps, read work data, route traffic and block removal. On a personal phone this is a red flag.")
        val otherAdmins = admins - owners.toSet()
        if (otherAdmins.isNotEmpty()) out += Finding(Category.DEVICE, Severity.MEDIUM,
            "${otherAdmins.size} device administrator${if (otherAdmins.size == 1) "" else "s"}",
            "Device administrators can lock or wipe the phone and resist being uninstalled.", otherAdmins.map { label(it) })
        val profiles = runCatching { context.getSystemService(android.os.UserManager::class.java)?.userProfiles?.size ?: 1 }.getOrDefault(1)
        if (profiles > 1) out += Finding(Category.DEVICE, Severity.LOW, "A work or managed profile exists",
            "$profiles profiles on this phone. If you did not set up a work profile, find out who did.")

        // User-installed certificate authorities: the classic way to read someone's HTTPS.
        val userCas = runCatching {
            val store = java.security.KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            store.aliases().toList().filter { it.startsWith("user:") }.mapNotNull { alias ->
                (store.getCertificate(alias) as? java.security.cert.X509Certificate)?.subjectX500Principal?.name?.take(120)
            }
        }.getOrDefault(emptyList())
        if (userCas.isNotEmpty()) out += Finding(Category.DEVICE, Severity.HIGH,
            "${userCas.size} certificate authorit${if (userCas.size == 1) "y was" else "ies were"} added by hand",
            "An added certificate authority can read and change apps' encrypted traffic. Remove any you do not recognise (Settings › Security › Encryption & credentials).",
            userCas)

        // VPN, debugging, lock screen, Play Protect.
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val vpn = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }.getOrDefault(false)
        if (vpn) out += Finding(Category.DEVICE, Severity.INFO, "Traffic is going through a VPN", "Fine if it is yours; a VPN sees every connection.")
        if (Settings.Global.getInt(resolver, Settings.Global.ADB_ENABLED, 0) == 1) out += Finding(Category.DEVICE, Severity.LOW,
            "USB debugging is on", "Anyone who gets the unlocked phone onto a computer can install and read apps. Turn it off when not developing.")
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard?.isDeviceSecure == false) out += Finding(Category.DEVICE, Severity.HIGH, "No screen lock",
            "Without a PIN or password the phone's storage is not protected by your secret at all.")
        runCatching { Settings.Global.getInt(resolver, "package_verifier_enable", 1) }.getOrNull()?.let {
            if (it == 0) out += Finding(Category.DEVICE, Severity.MEDIUM, "Google Play Protect is off", "Spyware installers commonly turn it off.")
        }
        if (RootShell.suPresent()) out += Finding(Category.DEVICE, Severity.LOW, "This phone is rooted",
            "Root removes Android's strongest wall between apps. If you did not root it, someone else did.")

        // Background network use: data sent while the app was not being used.
        out += backgroundTraffic(context, pm)
        return out
    }

    // NetworkStatsManager.querySummary still takes ConnectivityManager.TYPE_WIFI / TYPE_MOBILE; the
    // replacement (NetworkTemplate) is a system API, so the deprecated constants are the only option.
    @Suppress("DEPRECATION")
    private fun backgroundTraffic(context: Context, pm: PackageManager): List<Finding> = runCatching {
        val appOps = context.getSystemService(android.app.AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) appOps.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
            else @Suppress("DEPRECATION") appOps.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
        if (mode != android.app.AppOpsManager.MODE_ALLOWED) {
            return listOf(Finding(Category.DEVICE, Severity.INFO, "Background network check skipped",
                "Give Prism usage access (Settings › Apps › Special access › Usage access) to see which apps send data while you are not using them."))
        }
        val nsm = context.getSystemService(NetworkStatsManager::class.java)
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val end = System.currentTimeMillis()
        val start = end - 7L * 24 * 60 * 60_000
        val sent = HashMap<Int, Long>()
        listOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE).forEach { type ->
            runCatching {
                @Suppress("DEPRECATION")
                val stats = nsm.querySummary(type, null, start, end)
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    // A summary is usually STATE_ALL; foreground buckets, when split out, are excluded.
                    if (bucket.state != NetworkStats.Bucket.STATE_FOREGROUND) sent[bucket.uid] = (sent[bucket.uid] ?: 0L) + bucket.txBytes
                }
                stats.close()
            }
        }
        val foreground = usm.queryAndAggregateUsageStats(start, end).mapValues { it.value.totalTimeInForeground }
        val suspicious = sent.filter { (_, bytes) -> bytes > 50L * 1024 * 1024 }.mapNotNull { (uid, bytes) ->
            val pkgs = pm.getPackagesForUid(uid)?.toList() ?: return@mapNotNull null
            val pkg = pkgs.first()
            if (runCatching { (pm.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0 }.getOrDefault(true)) return@mapNotNull null
            val used = pkgs.sumOf { foreground[it] ?: 0L }
            if (used > 10 * 60_000L) return@mapNotNull null
            "${runCatching { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() }.getOrDefault(pkg)}: ${bytes / (1024 * 1024)} MB sent in the background, ${used / 60_000} min used"
        }
        if (suspicious.isEmpty()) emptyList() else listOf(Finding(Category.DEVICE, Severity.MEDIUM,
            "${suspicious.size} app${if (suspicious.size == 1) "" else "s"} sent a lot while unused",
            "Over the last week these uploaded more than 50 MB in the background but were barely opened. Backup and sync apps do this legitimately; spyware does too.",
            suspicious))
    }.getOrDefault(emptyList())

    // ── MVT ────────────────────────────────────────────────────────────────────

    private fun runMvt(context: Context, notes: MutableList<String>): List<Finding> {
        val shell: PrivilegedShell = when {
            ShizukuShell.permitted() -> ShizukuShell
            RootShell.suPresent() && RootShell.available() -> RootShell
            else -> return listOf(Finding(Category.MVT, Severity.INFO, "MVT needs Shizuku",
                "Install Shizuku, start it, and approve Prism in MalScan's Settings tab. (Root works too.)"))
        }
        notes += "MVT ran through ${shell.label}."
        val outputs = Mvt.commands.mapValues { (_, command) -> shell.run(command, 30_000).orEmpty() }
        val sms = ArrayList<Pair<String, String>>()
        if (context.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) runCatching {
            context.contentResolver.query(android.net.Uri.parse("content://sms"), arrayOf("body"), null, null, "date DESC LIMIT 3000")?.use { c ->
                val sb = StringBuilder()
                while (c.moveToNext()) sb.append(c.getString(0) ?: "").append('\n')
                sms += "text messages" to sb.toString()
            }
        }
        val indicators = MalScanIntel.mvtIndicators()
        val findings = Mvt.analyze(outputs, indicators, sms).toMutableList()
        if (indicators.isEmpty()) findings += Finding(Category.MVT, Severity.INFO, "No spyware indicators downloaded yet",
            "MVT's heuristic checks ran. Download the indicator lists in the Threat Database tab to check for Pegasus, Predator and the rest by name.")
        else notes += "Checked against ${indicators.size} published indicators."
        return findings
    }

    // ── History ────────────────────────────────────────────────────────────────

    private fun historyFile(): File = File(File(PrismPlatform.host.dataDir(), "malscan").apply { mkdirs() }, "history.json")

    fun history(): List<Scan> = runCatching {
        val a = JSONArray(historyFile().readText())
        (0 until a.length()).mapNotNull { runCatching { Scan.fromJson(a.getJSONObject(it)) }.getOrNull() }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun saveHistory(scan: Scan) {
        val all = (listOf(scan) + history()).take(12)
        val a = JSONArray()
        all.forEach { a.put(it.toJson()) }
        runCatching { historyFile().writeText(a.toString()) }
    }

    // ── Actions ────────────────────────────────────────────────────────────────

    /** Suspends an app (it cannot run until unsuspended) using Shizuku or root. */
    fun freeze(packageName: String, on: Boolean): Boolean {
        val shell: PrivilegedShell = when {
            ShizukuShell.permitted() -> ShizukuShell
            RootShell.suPresent() && RootShell.available() -> RootShell
            else -> return false
        }
        val out = shell.run("pm ${if (on) "suspend" else "unsuspend"} ${packageName.filter { it.isLetterOrDigit() || it == '.' || it == '_' }}", 10_000)
        return out != null && !out.contains("Error", ignoreCase = true)
    }
}
