package com.prism.launcher.malscan

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject

/**
 * A port of the Mobile Verification Toolkit's Android checks.
 *
 * ## WHAT MVT IS, AND WHY IT IS HERE
 *
 * MVT is the tool Amnesty International's Security Lab built to find NSO's Pegasus, and that Citizen
 * Lab and others use for Predator, RCS Lab and similar mercenary spyware. Pegasus does not install an
 * app; it arrives through a zero-click exploit and lives inside system processes. An app scanner cannot
 * see it. What CAN see it is forensic traces: a process name, a domain in a log, a package, a system
 * property, a setting that was quietly turned off. MVT compares those against indicators of compromise
 * that investigators publish after each case.
 *
 * ## HOW THIS RUNS
 *
 * MVT on a computer talks to the phone over adb. Here the phone talks to ITSELF over adb, through
 * Shizuku (or through root if the phone has it): the same shell user and the same commands, with no
 * computer. [commands] is that list; the Android side runs each and hands the output to [analyze].
 *
 * ## THE HONEST LIMIT
 *
 * Indicators only find what investigators have already found. A clean result means "none of the known
 * traces", not "not infected" -- the same caveat Amnesty prints on MVT itself. And a phone that is
 * thoroughly compromised can lie to a scan that runs on it; a check from a separate computer is
 * stronger, which is why the desktop is the better place for the deepest one.
 */
object Mvt {

    const val INDEX_URL = "https://raw.githubusercontent.com/mvt-project/mvt-indicators/main/indicators.yaml"

    /** One published indicator. [type] is the STIX object path, e.g. `domain-name:value`. */
    data class Indicator(val type: String, val value: String, val campaign: String)

    /** A source listed in the mvt-indicators index. */
    data class Source(val name: String, val url: String)

    /** Parses the mvt-indicators YAML index. A small, purpose-built reader: the file is flat. */
    fun parseIndex(yaml: String): List<Source> {
        val out = ArrayList<Source>()
        var name = ""
        var owner = ""; var repo = ""; var branch = "main"; var path = ""; var direct = ""
        fun flush() {
            val url = direct.ifBlank {
                if (owner.isNotBlank() && repo.isNotBlank() && path.isNotBlank())
                    "https://raw.githubusercontent.com/$owner/$repo/$branch/$path" else ""
            }
            if (url.startsWith("https://") && url.endsWith(".stix2")) out += Source(name.ifBlank { url.substringAfterLast('/') }, url)
            name = ""; owner = ""; repo = ""; branch = "main"; path = ""; direct = ""
        }
        yaml.lines().forEach { raw ->
            val line = raw.trim()
            if (line == "-" || line.startsWith("- type:") || line.startsWith("-\t")) { flush(); return@forEach }
            val key = line.substringBefore(':').trim()
            val value = line.substringAfter(':', "").trim().trim('"', '\'')
            when (key) {
                "name" -> if (name.isBlank()) name = value
                "owner" -> owner = value
                "repo" -> repo = value
                "branch" -> branch = value.ifBlank { "main" }
                "path" -> path = value
                "download_url" -> direct = value
            }
        }
        flush()
        return out.distinctBy { it.url }
    }

    private val PATTERN = Regex("\\[\\s*([a-z0-9_:.\\-]+)\\s*=\\s*'((?:[^'\\\\]|\\\\.)*)'\\s*]")

    /** Parses a STIX2 bundle into indicators, tagged with the malware it names. */
    fun parseStix(json: String, campaign: String): List<Indicator> = runCatching {
        val bundle = JSONObject(json)
        val objects = bundle.optJSONArray("objects") ?: JSONArray()
        val malware = (0 until objects.length()).mapNotNull { objects.optJSONObject(it) }
            .firstOrNull { it.optString("type") == "malware" }?.optString("name")?.ifBlank { null }
        val label = malware ?: campaign
        (0 until objects.length()).mapNotNull { objects.optJSONObject(it) }
            .filter { it.optString("type") == "indicator" }
            .flatMap { o -> PATTERN.findAll(o.optString("pattern")).map { Indicator(it.groupValues[1], it.groupValues[2].replace("\\'", "'"), label) }.toList() }
    }.getOrDefault(emptyList())

    /** The commands MVT's adb modules run, in the form the device's own shell runs them. */
    val commands: Map<String, String> = linkedMapOf(
        "packages" to "pm list packages -f -i -U",
        "disabled" to "pm list packages -d",
        "getprop" to "getprop",
        "settings_global" to "settings list global",
        "settings_secure" to "settings list secure",
        "settings_system" to "settings list system",
        "processes" to "ps -A -o USER,PID,PPID,NAME",
        "accessibility" to "dumpsys accessibility",
        "device_policy" to "dumpsys device_policy",
        "sms_receivers" to "pm query-receivers --brief -a android.provider.Telephony.SMS_RECEIVED",
        "data_sms_receivers" to "pm query-receivers --brief -a android.intent.action.DATA_SMS_RECEIVED",
        "phone_receivers" to "pm query-receivers --brief -a android.intent.action.PHONE_STATE",
        "outgoing_call_receivers" to "pm query-receivers --brief -a android.intent.action.NEW_OUTGOING_CALL",
        "install_grants" to "appops query-op REQUEST_INSTALL_PACKAGES allow",
        "tmp_files" to "ls -la /data/local/tmp",
        "root_binaries" to "which su magisk busybox supersu Superuser.apk 2>/dev/null; ls /sbin/.magisk /data/adb/magisk 2>/dev/null",
        "selinux" to "getenforce",
        "logcat" to "logcat -d -t 20000",
    )

    /** MVT's list of settings that spyware (and some stalkerware installers) turn off. */
    private val DANGEROUS_SETTINGS = listOf(
        Triple("verifier_verify_adb_installs", "1", "Google Play Protect does not check apps installed over USB"),
        Triple("package_verifier_enable", "1", "Google Play Protect is turned off"),
        Triple("package_verifier_user_consent", "1", "Google Play Protect is turned off"),
        Triple("upload_apk_enable", "1", "Play Protect may not send unknown apps for checking"),
        Triple("adb_install_need_confirm", "1", "Apps installed over USB are not confirmed"),
        Triple("send_security_reports", "1", "Security reports are not sent"),
        Triple("samsung_errorlog_agree", "1", "Samsung error reports are off"),
        Triple("send_action_app_error", "1", "Crash reports to the manufacturer are off"),
    )

    /** Packages MVT treats as signs of rooting tools. */
    private val ROOT_PACKAGES = setOf(
        "com.topjohnwu.magisk", "eu.chainfire.supersu", "com.noshufou.android.su", "com.koushikdutta.superuser",
        "com.thirdparty.superuser", "com.yellowes.su", "com.kingroot.kinguser", "com.kingo.root",
        "com.smedialink.oneclickroot", "com.zhiqupk.root.global", "com.alephzain.framaroot",
    )

    /**
     * Compares the command outputs against the indicators and MVT's own heuristics. [outputs] is keyed
     * as [commands]; missing outputs (a command that could not run) are simply skipped. [extraText] is
     * anything else worth searching for indicator domains, e.g. the bodies of text messages.
     */
    fun analyze(outputs: Map<String, String>, indicators: List<Indicator>, extraText: List<Pair<String, String>> = emptyList()): List<Finding> {
        val out = ArrayList<Finding>()
        val byType = indicators.groupBy { it.type.lowercase() }
        fun iocs(vararg types: String): Map<String, Indicator> =
            types.flatMap { byType[it].orEmpty() }.associateBy { it.value.lowercase() }

        // Packages.
        val packages = outputs["packages"].orEmpty().lines().mapNotNull { line ->
            // package:/data/app/~~x/com.foo-1/base.apk=com.foo  installer=com.android.vending uid:10123
            if (!line.startsWith("package:")) return@mapNotNull null
            val body = line.removePrefix("package:")
            // The path ends in ".apk=" and the package name follows it; installer= and uid: come after,
            // in an order that varies between Android versions.
            val split = body.indexOf(".apk=")
            if (split < 0) return@mapNotNull null
            val path = body.substring(0, split + 4)
            val name = body.substring(split + 5).trim().substringBefore(' ').ifBlank { return@mapNotNull null }
            val installer = Regex("installer=(\\S+)").find(body)?.groupValues?.get(1)
            Triple(name, installer, path)
        }
        val appIocs = iocs("app:id")
        packages.forEach { (name, _, path) ->
            appIocs[name.lowercase()]?.let {
                out += Finding(Category.MVT, Severity.CRITICAL, "Known spyware package: $name",
                    "Listed by investigators as part of ${it.campaign}.", listOf(path))
            }
            if (name in ROOT_PACKAGES) out += Finding(Category.MVT, Severity.MEDIUM, "Rooting tool installed: $name",
                "Root lets any app that gets it bypass Android's sandbox. If you did not root this phone, someone else did.")
        }
        val sideloaded = packages.filter { (_, installer, path) -> path.startsWith("/data/app") && (installer == null || installer == "null") }
        if (sideloaded.isNotEmpty()) out += Finding(Category.MVT, Severity.INFO, "${sideloaded.size} apps were not installed from a store",
            "MVT lists these for review; most are fine (developer builds, F-Droid installs done by hand).", sideloaded.take(20).map { it.first })

        // System properties.
        val props = outputs["getprop"].orEmpty().lines().mapNotNull { line ->
            Regex("^\\[(.+?)]: \\[(.*)]$").find(line.trim())?.let { it.groupValues[1] to it.groupValues[2] }
        }.toMap()
        val propIocs = iocs("android-property:name")
        props.keys.forEach { key -> propIocs[key.lowercase()]?.let {
            out += Finding(Category.MVT, Severity.CRITICAL, "Known spyware system property: $key", "Listed by investigators as part of ${it.campaign}.")
        } }
        if (props["ro.debuggable"] == "1" && props["ro.build.type"] == "user") out += Finding(Category.MVT, Severity.HIGH,
            "A release build that is debuggable", "ro.debuggable=1 on a user build is not how phones ship; something changed it.")
        if (props["ro.secure"] == "0") out += Finding(Category.MVT, Severity.HIGH, "adb runs as root", "ro.secure=0 gives any USB connection root.")

        // Settings.
        val settings = listOf("settings_global", "settings_secure", "settings_system").flatMap { k ->
            outputs[k].orEmpty().lines().mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
        }.toMap()
        DANGEROUS_SETTINGS.forEach { (key, safe, meaning) ->
            val value = settings[key] ?: return@forEach
            if (value != safe) out += Finding(Category.MVT, Severity.MEDIUM, meaning, "$key is $value (safe value $safe). MVT flags this because spyware installers change it.")
        }

        // Processes.
        val processIocs = iocs("process:name")
        outputs["processes"].orEmpty().lines().drop(1).forEach { line ->
            val name = line.trim().split(Regex("\\s+")).lastOrNull() ?: return@forEach
            processIocs[name.lowercase()]?.let {
                out += Finding(Category.MVT, Severity.CRITICAL, "Known spyware process running: $name", "Listed by investigators as part of ${it.campaign}.", listOf(line.trim()))
            }
        }

        // Receivers for texts and calls: MVT lists every app that gets them.
        mapOf(
            "sms_receivers" to "receives incoming texts", "data_sms_receivers" to "receives binary (silent) texts",
            "phone_receivers" to "watches phone calls", "outgoing_call_receivers" to "sees outgoing calls",
        ).forEach { (key, what) ->
            val apps = outputs[key].orEmpty().lines().map { it.trim() }.filter { it.contains('/') }.map { it.substringBefore('/') }.distinct()
            val unusual = apps.filterNot { it.startsWith("com.android.") || it.startsWith("com.google.android.") || it.startsWith("com.samsung.") || it.startsWith("com.sec.") || it == "com.prism.launcher" }
            if (unusual.isNotEmpty()) out += Finding(Category.MVT, Severity.LOW, "${unusual.size} app${if (unusual.size == 1) "" else "s"} $what", "MVT lists these for review.", unusual)
        }

        // Accessibility and device admins, straight from the system's own records.
        val accessibility = Regex("(?m)Enabled services:\\s*\\{(.*?)}").find(outputs["accessibility"].orEmpty())?.groupValues?.get(1)
            ?.split(',')?.map { it.trim().trim('{', '}') }?.filter { it.isNotBlank() }.orEmpty()
        if (accessibility.isNotEmpty()) out += Finding(Category.MVT, Severity.LOW, "${accessibility.size} accessibility service${if (accessibility.size == 1) " is" else "s are"} on",
            "Each can read the screen and act for you.", accessibility)
        val admins = Regex("ComponentInfo\\{([^}]+)}").findAll(outputs["device_policy"].orEmpty()).map { it.groupValues[1] }.distinct().toList()
        if (admins.isNotEmpty()) out += Finding(Category.MVT, Severity.LOW, "${admins.size} device administrator${if (admins.size == 1) "" else "s"}",
            "Device administrators can lock or wipe the phone and resist removal.", admins)
        if (Regex("(?i)device owner").containsMatchIn(outputs["device_policy"].orEmpty()) &&
            !Regex("(?i)device owner.*(none|null)").containsMatchIn(outputs["device_policy"].orEmpty())
        ) out += Finding(Category.MVT, Severity.MEDIUM, "The phone has a device owner",
            "A device owner (usually an employer's management app) controls the whole phone. If this is not a work phone, find out why.")

        // Install grants.
        val installers = outputs["install_grants"].orEmpty().lines().map { it.trim() }.filter { it.isNotBlank() && !it.contains(' ') }
        if (installers.isNotEmpty()) out += Finding(Category.MVT, Severity.LOW, "${installers.size} apps may install other apps",
            "MVT flags REQUEST_INSTALL_PACKAGES grants: it is how a dropper adds the next stage.", installers)

        // Staging files and root.
        val fileIocs = iocs("file:name", "file:path")
        val tmp = outputs["tmp_files"].orEmpty().lines().filter { it.isNotBlank() && !it.startsWith("total") }
        tmp.forEach { line ->
            val name = line.trim().split(Regex("\\s+")).lastOrNull().orEmpty()
            fileIocs[name.lowercase()]?.let { out += Finding(Category.MVT, Severity.CRITICAL, "Known spyware file: $name", "Listed as part of ${it.campaign}.", listOf(line)) }
        }
        val executables = tmp.filter { it.length > 10 && it[3] == 'x' }
        if (executables.isNotEmpty()) out += Finding(Category.MVT, Severity.MEDIUM, "Executables in /data/local/tmp",
            "That folder is where exploits stage their tools; developers also put test binaries there.", executables.take(10))
        val rootLines = outputs["root_binaries"].orEmpty().lines().filter { it.isNotBlank() }
        if (rootLines.isNotEmpty()) out += Finding(Category.MVT, Severity.MEDIUM, "Root binaries present", "If you did not root this phone, this matters.", rootLines)
        if (outputs["selinux"].orEmpty().trim().equals("Permissive", ignoreCase = true)) out += Finding(Category.MVT, Severity.HIGH,
            "SELinux is permissive", "Android's mandatory access control is switched off, so a compromised process is not contained.")

        // Domains and URLs anywhere in what was collected.
        val domainIocs = iocs("domain-name:value", "url:value")
        if (domainIocs.isNotEmpty()) {
            val haystacks = outputs.entries.map { it.key to it.value } + extraText
            val hits = LinkedHashMap<String, MutableList<String>>()
            // One pass per text: pull out every domain-shaped token, then look it (and each parent
            // domain, so a.b.evil.com matches evil.com) up in the indicator set. Searching for each of
            // thousands of domains in megabytes of log would be quadratic.
            val token = Regex("(?i)[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?)+")
            haystacks.forEach { (where, text) ->
                token.findAll(text).forEach { m ->
                    var candidate = m.value.lowercase()
                    while (candidate.count { it == '.' } >= 1) {
                        if (candidate in domainIocs) hits.getOrPut(candidate) { ArrayList() }.let { if (it.size < 3 && where !in it) it += where }
                        candidate = candidate.substringAfter('.')
                    }
                }
            }
            hits.forEach { (domain, where) ->
                out += Finding(Category.MVT, Severity.CRITICAL, "Known spyware domain seen: $domain",
                    "Listed as part of ${domainIocs[domain]?.campaign}. Found in: ${where.joinToString()}.")
            }
        }
        return out
    }
}
