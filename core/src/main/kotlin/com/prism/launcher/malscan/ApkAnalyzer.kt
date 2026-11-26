package com.prism.launcher.malscan

import com.prism.launcher.virtualapp.DexFile
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Reads an APK and says what it does.
 *
 * ## IT ONLY READS
 *
 * Nothing here executes the app. Its dex is parsed by Prism's own parser ([DexFile]) and its bytecode
 * is decoded by [Smali]; its native libraries are scanned as bytes. That is why this runs on any
 * phone without root: reading an APK needs no privilege, and every installed APK is readable.
 *
 * On Android it runs inside MalScan's isolated sandbox process anyway, because a hostile file is
 * still hostile to a PARSER -- a malformed dex built to exhaust memory would otherwise take the
 * launcher down with it.
 *
 * ## IT STREAMS
 *
 * An APK is read once, front to back, through a [ZipInputStream]: no random access, no temporary
 * copy. The sandbox process has no storage of its own, and a 150 MB game should not need 150 MB of
 * anything. Dex files are held in memory one at a time; everything else is sniffed and skipped.
 *
 * ## WHAT "DOWNLOADS MALWARE LATER" LOOKS LIKE TO THIS
 *
 * A dropper's payload is not in the APK, but the machinery to fetch and run it has to be: a network
 * call and a class loader in the same code, an encrypted blob in assets, a packer's native stub. Those
 * are what [Category.DYNAMIC_CODE] findings are, and they are exactly what remains detectable when the
 * payload itself is not.
 */
object ApkAnalyzer {

    enum class Depth { QUICK, DEEP }

    /** One part of an app (base APK, a split, or a payload). [open] is called once. */
    class Part(val name: String, val open: () -> InputStream)

    private const val MAX_DEX_BYTES = 96L * 1024 * 1024
    private const val MAX_NATIVE_SCAN = 6L * 1024 * 1024
    private const val MAX_EXCERPTS = 10
    private const val MAX_NESTED_DEPTH = 2

    /** Everything collected across all of an app's parts, before it is turned into findings. */
    private class Collected {
        val apiHits = LinkedHashMap<String, MutableSet<String>>()          // rule key -> where
        val stringHits = LinkedHashMap<MalScanRules.StringRule, MutableSet<String>>()
        val urls = LinkedHashSet<String>()
        val flows = ArrayList<Triple<String, String, Boolean>>()           // where, source title, sensitive
        val dynamicWithNetwork = LinkedHashSet<String>()
        val nativeLibs = ArrayList<String>()
        val nativeSignals = LinkedHashMap<String, MutableSet<String>>()
        val packers = LinkedHashSet<String>()
        val hiddenCode = ArrayList<String>()
        val encryptedBlobs = ArrayList<String>()
        val payloads = ArrayList<Payload>()
        val excerpts = ArrayList<CodeExcerpt>()
        val trustAll = LinkedHashSet<String>()
        val hostnameAll = LinkedHashSet<String>()
        val sslProceed = LinkedHashSet<String>()
        val reflectionTargets = LinkedHashSet<String>()
        var classes = 0
        var shortNamedClasses = 0
        var methods = 0
        var dexCount = 0
        var jsInterface = false
        var jsEnabled = false
    }

    /**
     * Analyses one app. [parts] are its APKs (base first). Returns the report with the base APK's
     * SHA-256, which is what the threat-intel lookups and the mesh share.
     */
    fun analyze(parts: List<Part>, facts: AppFacts, depth: Depth, progress: (String) -> Unit = {}): AppReport {
        val collected = Collected()
        var baseSha = ""
        parts.forEachIndexed { i, part ->
            progress("Reading ${part.name}")
            val sha = scanArchive(part.open, part.name, depth, collected, nesting = 0)
            if (i == 0) baseSha = sha
        }
        val findings = ArrayList<Finding>()
        permissionFindings(facts, findings)
        apiFindings(collected, findings)
        flowFindings(collected, findings)
        urlFindings(collected, findings)
        nativeFindings(collected, findings)
        codeHidingFindings(collected, facts, findings)
        vulnerabilityFindings(collected, facts, findings, depth)
        combinations(collected, facts, findings)
        val stats = "${collected.dexCount} dex · ${collected.classes} classes · ${collected.methods} methods · " +
            "${collected.nativeLibs.size} native libraries · ${collected.urls.size} URLs"
        return AppReport(
            facts = facts, apkSha256 = baseSha, findings = findings.sortedByDescending { it.severity.weight },
            excerpts = collected.excerpts.take(MAX_EXCERPTS), payloads = collected.payloads,
            urls = collected.urls.toList(), stats = stats,
        )
    }

    /**
     * Analyses a payload the app carried, dropped or downloaded: a dex, a zip/jar/apk, or a native
     * library. The same rules as an APK, with the payload as the evidence's location.
     */
    fun analyzePayload(origin: String, bytes: ByteArray, facts: AppFacts, depth: Depth): AppReport =
        analyze(listOf(Part(origin) { bytes.inputStream() }), facts, depth)

    // ── Reading ────────────────────────────────────────────────────────────────

    /** Reads one archive, returning its SHA-256. A non-zip input is treated as a single file. */
    private fun scanArchive(open: () -> InputStream, name: String, depth: Depth, out: Collected, nesting: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
        open().use { raw ->
            val hashed = DigestInputStream(raw.buffered(), digest)
            hashed.mark(8)
            val magic = ByteArray(4)
            val n = hashed.read(magic)
            hashed.reset()
            if (n == 4 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()) {
                val zip = ZipInputStream(hashed)
                while (true) {
                    val entry = runCatching { zip.nextEntry }.getOrNull() ?: break
                    if (entry.isDirectory) continue
                    runCatching { scanEntry(entry.name, zip, name, depth, out, nesting) }
                }
                // Drain anything after the central directory so the hash covers the whole file.
                val sink = ByteArray(64 * 1024)
                while (hashed.read(sink) >= 0) { /* drain */ }
            } else {
                val bytes = hashed.readBytes()
                scanLoose(name, bytes, depth, out, nesting)
            }
        }
        return PqHex.of(digest.digest())
    }

    private fun scanEntry(entryName: String, zip: ZipInputStream, archive: String, depth: Depth, out: Collected, nesting: Int) {
        val where = "$archive!/$entryName"
        when {
            entryName.matches(Regex("classes\\d*\\.dex")) -> {
                val bytes = readCapped(zip, MAX_DEX_BYTES) ?: return
                scanDex(bytes, where, depth, out)
            }
            entryName.startsWith("lib/") && entryName.endsWith(".so") -> {
                out.nativeLibs += entryName
                val base = entryName.substringAfterLast('/')
                MalScanRules.PACKERS.forEach { (prefix, vendor) -> if (base.startsWith(prefix)) out.packers += "$vendor ($base)" }
                val head = readCapped(zip, MAX_NATIVE_SCAN, truncate = true) ?: return
                scanNativeStrings(head, entryName, out)
            }
            entryName.startsWith("META-INF/") || entryName.startsWith("res/") && !entryName.startsWith("res/raw") -> Unit
            else -> {
                // Assets and anything else: sniff for hidden code and encrypted blobs.
                val head = readCapped(zip, if (depth == Depth.DEEP) 32L * 1024 * 1024 else 512 * 1024L, truncate = true) ?: return
                sniff(where, head, depth, out, nesting)
            }
        }
    }

    private fun scanLoose(name: String, bytes: ByteArray, depth: Depth, out: Collected, nesting: Int) {
        sniff(name, bytes, depth, out, nesting, loose = true)
    }

    /** Looks at a blob's magic and entropy. Recurses into nested archives up to [MAX_NESTED_DEPTH]. */
    private fun sniff(where: String, bytes: ByteArray, depth: Depth, out: Collected, nesting: Int, loose: Boolean = false) {
        if (bytes.size < 4) return
        val kind = when {
            bytes[0] == 'd'.code.toByte() && bytes[1] == 'e'.code.toByte() && bytes[2] == 'x'.code.toByte() && bytes[3] == '\n'.code.toByte() -> "dex"
            bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte() -> "zip"
            bytes[0] == 0x7f.toByte() && bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte() -> "elf"
            else -> null
        }
        when (kind) {
            "dex" -> {
                if (!loose) out.hiddenCode += "$where (a dex file hidden outside the normal code slots)"
                out.payloads += Payload(where, PqHex.of(MessageDigest.getInstance("SHA-256").digest(bytes)), "dex", bytes.size.toLong())
                if (depth == Depth.DEEP || loose) scanDex(bytes, where, depth, out)
            }
            "zip" -> {
                val nestedCode = runCatching {
                    ZipInputStream(bytes.inputStream()).use { z ->
                        generateSequence { z.nextEntry }.any { it.name.endsWith(".dex") }
                    }
                }.getOrDefault(false)
                if (nestedCode) {
                    if (!loose) out.hiddenCode += "$where (an archive with code inside, e.g. a second APK)"
                    out.payloads += Payload(where, PqHex.of(MessageDigest.getInstance("SHA-256").digest(bytes)), "apk/jar", bytes.size.toLong())
                    if ((depth == Depth.DEEP || loose) && nesting < MAX_NESTED_DEPTH) {
                        scanArchive({ bytes.inputStream() }, where, depth, out, nesting + 1)
                    }
                }
            }
            "elf" -> {
                if (!loose) out.hiddenCode += "$where (a native program outside lib/)"
                out.payloads += Payload(where, PqHex.of(MessageDigest.getInstance("SHA-256").digest(bytes)), "elf", bytes.size.toLong())
                scanNativeStrings(bytes, where, out)
            }
            else -> {
                if (bytes.size >= 64 * 1024 && entropy(bytes) > 7.95 && !isMediaName(where)) {
                    out.encryptedBlobs += "$where (${bytes.size / 1024} KB of random-looking data)"
                }
            }
        }
    }

    private fun isMediaName(where: String): Boolean =
        Regex("(?i)\\.(png|jpe?g|webp|gif|mp3|mp4|ogg|m4a|aac|webm|mkv|ttf|otf|woff2?|zip|gz|xz|br|7z|tflite|bin\\.lz4|pak|obb|db|realm|jpeg|heic|avif|wav|flac|opus|arsc|so|onnx|pb|ckpt|model|tensors?)$").containsMatchIn(where)

    private fun readCapped(stream: InputStream, cap: Long, truncate: Boolean = false): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            if (total + n > cap) {
                if (!truncate) return null
                out.write(buffer, 0, (cap - total).toInt())
                // Keep reading to the end of the entry so the zip stream stays aligned, without storing.
                while (stream.read(buffer) >= 0) { /* skip */ }
                break
            }
            out.write(buffer, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    // ── Dex ────────────────────────────────────────────────────────────────────

    private fun scanDex(bytes: ByteArray, where: String, depth: Depth, out: Collected) {
        val dex = runCatching { DexFile.read(bytes) }.getOrNull() ?: return
        out.dexCount++

        // Strings: URLs and string rules. Every string in the pool, referenced or not.
        dex.strings.forEach { s ->
            if (s.length in 8..2048 && (s.contains("://"))) {
                MalScanRules.URL_PATTERN.findAll(s).forEach { m -> if (out.urls.size < 2000) out.urls += m.value.trimEnd('.', ',', ')') }
            }
            if (s.length <= 512) {
                MalScanRules.STRINGS.forEach { rule ->
                    if (rule.pattern.containsMatchIn(s)) out.stringHits.getOrPut(rule) { LinkedHashSet() }.let { if (it.size < 8) it += s.take(120) }
                }
            }
        }

        dex.classes.forEach { def ->
            out.classes++
            val simple = def.name.substringAfterLast('.')
            if (simple.length <= 2 || def.name.split('.').count { it.length <= 2 } >= 2) out.shortNamedClasses++
            val implementsTrust = def.interfaces.contains("Ljavax/net/ssl/X509TrustManager;") ||
                def.superClass == "Ljavax/net/ssl/X509ExtendedTrustManager;"
            val implementsHostname = def.interfaces.contains("Ljavax/net/ssl/HostnameVerifier;")
            val isWebViewClient = def.superClass == "Landroid/webkit/WebViewClient;"

            var classSources = 0
            var classSinks = 0
            var classSensitive = false
            def.allMethods().forEach methods@{ method ->
                out.methods++
                val code = method.code ?: return@methods
                val calls = HashSet<String>()
                val strings = ArrayList<String>()
                runCatching {
                    Smali.walk(code) { opcode, index ->
                        if (Smali.isInvokeOpcode(opcode)) {
                            dex.methods.getOrNull(index)?.let { calls += it.definingClass + "->" + it.name }
                        } else if (Smali.isConstStringOpcode(opcode)) {
                            dex.strings.getOrNull(index)?.let { if (strings.size < 64) strings += it }
                        }
                    }
                }.onFailure { return@methods }
                val where2 = def.name + "." + method.ref.name
                var sources = 0
                var sinks = 0
                var sensitive = false
                var dynamic = false
                var sourceTitle = ""
                calls.forEach { call ->
                    val rule = MalScanRules.API_INDEX[call] ?: return@forEach
                    out.apiHits.getOrPut(call) { LinkedHashSet() }.let { if (it.size < 6) it += where2 }
                    when (rule.kind) {
                        MalScanRules.Kind.SOURCE -> { sources++; if (rule.sensitive) sensitive = true; sourceTitle = rule.title }
                        MalScanRules.Kind.SINK, MalScanRules.Kind.SMS_SEND -> sinks++
                        MalScanRules.Kind.DYNAMIC -> if (rule.severity.weight >= Severity.LOW.weight) dynamic = true
                        else -> Unit
                    }
                }
                if (calls.contains("Landroid/webkit/WebView;->addJavascriptInterface")) out.jsInterface = true
                if (calls.contains("Landroid/webkit/WebSettings;->setJavaScriptEnabled")) out.jsEnabled = true
                if (calls.contains("Ljava/lang/Class;->forName") || calls.contains("Ljava/lang/Class;->getDeclaredMethod") || calls.contains("Ljava/lang/Class;->getMethod")) {
                    strings.filter { it.matches(Regex("[a-zA-Z_$][\\w$]*(\\.[a-zA-Z_$][\\w$]*){1,}")) && it.length < 120 }
                        .take(4).forEach { if (out.reflectionTargets.size < 40) out.reflectionTargets += it }
                }
                if (sources > 0 && sinks > 0) {
                    out.flows += Triple(where2, sourceTitle, sensitive)
                    addExcerpt(out, dex, def, method, "reads $sourceTitle and sends data out in the same method", depth)
                }
                if (dynamic && sinks > 0) {
                    out.dynamicWithNetwork += where2
                    addExcerpt(out, dex, def, method, "downloads and loads code in the same method", depth)
                }
                classSources += sources
                classSinks += sinks
                if (sensitive) classSensitive = true

                // Vulnerability shapes, which need the method body.
                if (implementsTrust && method.ref.name == "checkServerTrusted" && isEmptyBody(decode(dex, code))) {
                    out.trustAll += def.name
                    addExcerpt(out, dex, def, method, "accepts every TLS certificate", depth)
                }
                if (implementsHostname && method.ref.name == "verify" && returnsTrue(decode(dex, code))) {
                    out.hostnameAll += def.name
                    addExcerpt(out, dex, def, method, "accepts every hostname", depth)
                }
                if (isWebViewClient && method.ref.name == "onReceivedSslError" &&
                    calls.contains("Landroid/webkit/SslErrorHandler;->proceed")
                ) {
                    out.sslProceed += def.name
                    addExcerpt(out, dex, def, method, "ignores TLS errors in its web view", depth)
                }
                if (calls.any { MalScanRules.API_INDEX[it]?.kind == MalScanRules.Kind.EXEC } &&
                    strings.any { it.matches(Regex("^(su|/system/x?bin/su).*")) }
                ) {
                    addExcerpt(out, dex, def, method, "runs commands as root", depth)
                }
            }
            if (classSources > 0 && classSinks > 0 && out.flows.none { it.first.startsWith(def.name + ".") }) {
                out.flows += Triple(def.name + " (across methods)", "user data", classSensitive)
            }
        }
    }

    private fun decode(dex: DexFile, code: DexFile.Code): List<Smali.Instruction> =
        runCatching { Smali.instructions(dex, code) }.getOrDefault(emptyList())

    private fun addExcerpt(out: Collected, dex: DexFile, def: DexFile.ClassDef, method: DexFile.EncodedMethod, why: String, depth: Depth) {
        if (depth != Depth.DEEP || out.excerpts.size >= MAX_EXCERPTS) return
        val where = def.name + "." + method.ref.name
        if (out.excerpts.any { it.where == where }) return
        out.excerpts += CodeExcerpt(where, why, Smali.method(dex, def, method, maxLines = 160))
    }

    private fun isEmptyBody(decoded: List<Smali.Instruction>): Boolean =
        decoded.isNotEmpty() && decoded.all { it.opcode == 0x0e || it.opcode == 0x00 }

    private fun returnsTrue(decoded: List<Smali.Instruction>): Boolean {
        val real = decoded.filter { it.format != "payload" }
        return real.size == 2 && real[0].opcode == 0x12 && real[0].text.endsWith(", 1") && real[1].opcode == 0x0f
    }

    // ── Native ─────────────────────────────────────────────────────────────────

    private fun scanNativeStrings(bytes: ByteArray, where: String, out: Collected) {
        val text = printableRuns(bytes)
        MalScanRules.NATIVE_STRINGS.forEach { (needle, meaning) ->
            if (text.contains(needle)) out.nativeSignals.getOrPut(meaning) { LinkedHashSet() }.let { if (it.size < 6) it += where }
        }
        MalScanRules.URL_PATTERN.findAll(text).take(50).forEach { if (out.urls.size < 2000) out.urls += it.value }
    }

    /** The printable ASCII runs of four or more characters, joined by newlines: `strings(1)`. */
    private fun printableRuns(bytes: ByteArray): String {
        val sb = StringBuilder()
        var run = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 0x20..0x7e) run.append(c.toChar()) else {
                if (run.length >= 4) sb.append(run).append('\n')
                run = StringBuilder()
            }
            if (sb.length > 4_000_000) break
        }
        if (run.length >= 4) sb.append(run)
        return sb.toString()
    }

    private fun entropy(bytes: ByteArray): Double {
        val counts = IntArray(256)
        val sample = if (bytes.size > 1_000_000) bytes.copyOfRange(0, 1_000_000) else bytes
        sample.forEach { counts[it.toInt() and 0xFF]++ }
        var h = 0.0
        val n = sample.size.toDouble()
        counts.forEach { if (it > 0) { val p = it / n; h -= p * Math.log(p) / Math.log(2.0) } }
        return h
    }

    // ── Findings ───────────────────────────────────────────────────────────────

    private fun permissionFindings(facts: AppFacts, out: MutableList<Finding>) {
        val requested = facts.requestedPermissions.toSet() + facts.boundServices.keys
        val hits = requested.mapNotNull { p -> MalScanRules.PERMISSIONS[p]?.let { p to it } }
        hits.groupBy { it.second.severity }.forEach { (severity, list) ->
            if (severity == Severity.INFO) return@forEach
            out += Finding(
                Category.PERMISSION, severity,
                "${list.size} ${severity.label.lowercase()}-risk permission${if (list.size == 1) "" else "s"}",
                list.joinToString("; ") { it.second.why },
                list.map { it.first.removePrefix("android.permission.") + (if (it.first in facts.grantedPermissions) " (granted)" else "") },
            )
        }
        facts.boundServices.forEach { (permission, services) ->
            val what = when (permission) {
                "android.permission.BIND_ACCESSIBILITY_SERVICE" -> "an accessibility service"
                "android.permission.BIND_DEVICE_ADMIN" -> "a device administrator"
                "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" -> "a notification listener"
                "android.permission.BIND_VPN_SERVICE" -> "a VPN"
                else -> return@forEach
            }
            out += Finding(Category.PERMISSION, Severity.LOW, "Declares $what", "The app can be switched on as $what.", services)
        }
    }

    private fun apiFindings(c: Collected, out: MutableList<Finding>) {
        c.apiHits.forEach { (key, where) ->
            val rule = MalScanRules.API_INDEX[key] ?: return@forEach
            if (rule.kind == MalScanRules.Kind.SINK || rule.severity == Severity.INFO) return@forEach
            val category = if (rule.kind == MalScanRules.Kind.DYNAMIC || rule.kind == MalScanRules.Kind.EXEC) Category.DYNAMIC_CODE else Category.API
            out += Finding(category, rule.severity, "Code that ${rule.title}", key.substringAfterLast('/').replace(";->", "."), where.toList())
        }
        c.stringHits.forEach { (rule, samples) ->
            out += Finding(rule.category, rule.severity, "Code that ${rule.title}", "Found in the app's strings.", samples.toList())
        }
        if (c.reflectionTargets.isNotEmpty()) {
            out += Finding(Category.OBFUSCATION, Severity.INFO, "Calls classes by name at runtime",
                "Reflection hides which APIs are used from a plain reading of the code.", c.reflectionTargets.toList())
        }
    }

    private fun flowFindings(c: Collected, out: MutableList<Finding>) {
        val sensitive = c.flows.filter { it.third && !it.first.endsWith("(across methods)") }
        val sensitiveClass = c.flows.filter { it.third && it.first.endsWith("(across methods)") }
        val other = c.flows.filter { !it.third }
        if (sensitive.isNotEmpty()) out += Finding(Category.DATA_FLOW, Severity.HIGH,
            "Personal data read and sent out in the same code",
            "These methods read something sensitive and also send data over the network. That is how spyware works; it is also how a legitimate upload works, which is why the code is shown.",
            sensitive.map { "${it.first}: ${it.second}" })
        if (sensitiveClass.isNotEmpty()) out += Finding(Category.DATA_FLOW, Severity.MEDIUM,
            "Personal data and the network meet in the same class",
            "A weaker signal than the same method, but the same shape.", sensitiveClass.map { it.first })
        if (other.isNotEmpty()) out += Finding(Category.DATA_FLOW, Severity.LOW,
            "Device identifiers sent out", "Identifiers or app lists read where data is also sent.", other.map { "${it.first}: ${it.second}" })
    }

    private fun urlFindings(c: Collected, out: MutableList<Finding>) {
        val byRule = LinkedHashMap<MalScanRules.UrlRule, MutableList<String>>()
        c.urls.forEach { url ->
            MalScanRules.URLS.firstOrNull { it.pattern.containsMatchIn(url) }?.let { byRule.getOrPut(it) { ArrayList() } += url }
        }
        byRule.forEach { (rule, urls) ->
            if (rule.severity == Severity.INFO && urls.size < 5) return@forEach
            out += Finding(Category.URL, rule.severity, "Embedded URLs: ${rule.why.substringBefore(" --")}", rule.why, urls.take(10))
        }
        if (c.urls.isNotEmpty()) out += Finding(Category.URL, Severity.INFO, "${c.urls.size} URLs in the code", "Every address the app's code mentions.", c.urls.take(12).toList())
    }

    private fun nativeFindings(c: Collected, out: MutableList<Finding>) {
        if (c.nativeLibs.isNotEmpty()) out += Finding(Category.NATIVE, Severity.INFO, "${c.nativeLibs.size} native libraries",
            "Native code runs outside the Java sandbox's checks and is harder to read.", c.nativeLibs.take(12))
        c.nativeSignals.forEach { (meaning, where) ->
            val severity = if (meaning.contains("root") || meaning.contains("attach")) Severity.MEDIUM else Severity.LOW
            out += Finding(Category.NATIVE, severity, "Native code that $meaning", "Found in a native library's strings.", where.toList())
        }
    }

    private fun codeHidingFindings(c: Collected, facts: AppFacts, out: MutableList<Finding>) {
        if (c.packers.isNotEmpty()) {
            val stub = c.classes < 200
            out += Finding(Category.OBFUSCATION, if (stub) Severity.HIGH else Severity.MEDIUM,
                if (stub) "The app's real code is hidden by a packer" else "Protected by a commercial packer",
                if (stub) "Only a small loader is visible; the real code is decrypted at runtime, where a scan cannot read it."
                else "Packers are used by legitimate apps to stop copying, and by malware to stop scanning.",
                c.packers.toList())
        }
        if (c.hiddenCode.isNotEmpty()) {
            val installs = "android.permission.REQUEST_INSTALL_PACKAGES" in facts.requestedPermissions
            out += Finding(Category.DYNAMIC_CODE, if (installs) Severity.CRITICAL else Severity.HIGH,
                if (installs) "Carries a hidden app and can install it" else "Carries code outside its normal code",
                "Code stored as an asset is loaded or installed at runtime -- the shape of a dropper.", c.hiddenCode)
        }
        if (c.encryptedBlobs.isNotEmpty()) out += Finding(Category.DYNAMIC_CODE, Severity.MEDIUM,
            "Encrypted data in the app's files", "Large blocks of random-looking data can be an encrypted payload.", c.encryptedBlobs.take(8))
        if (c.dynamicWithNetwork.isNotEmpty()) out += Finding(Category.DYNAMIC_CODE, Severity.HIGH,
            "Downloads code and runs it",
            "The same code makes a network request and loads a class loader -- how an app fetches a payload after it is installed and scanned.",
            c.dynamicWithNetwork.toList())
        if (c.classes > 50) {
            val ratio = c.shortNamedClasses.toDouble() / c.classes
            if (ratio > 0.6) out += Finding(Category.OBFUSCATION, Severity.INFO, "Names are obfuscated",
                "${(ratio * 100).toInt()}% of classes have one- or two-letter names. Most release builds look like this.")
        }
    }

    private fun vulnerabilityFindings(c: Collected, facts: AppFacts, out: MutableList<Finding>, depth: Depth) {
        if (c.trustAll.isNotEmpty()) out += Finding(Category.VULNERABILITY, Severity.HIGH, "Turns off certificate checks",
            "A TrustManager that accepts every certificate lets anyone on the network read and change this app's encrypted traffic.", c.trustAll.toList())
        if (c.hostnameAll.isNotEmpty()) out += Finding(Category.VULNERABILITY, Severity.HIGH, "Accepts any hostname",
            "A HostnameVerifier that always says yes means a certificate for any site is accepted for this one.", c.hostnameAll.toList())
        if (c.sslProceed.isNotEmpty()) out += Finding(Category.VULNERABILITY, Severity.HIGH, "Ignores TLS errors in its web view",
            "The page loads even when the connection has been intercepted.", c.sslProceed.toList())
        if (c.jsInterface && c.jsEnabled) out += Finding(Category.VULNERABILITY,
            if (facts.targetSdk in 1..16) Severity.HIGH else Severity.LOW, "Exposes code to web pages",
            "addJavascriptInterface with JavaScript on lets a page call into the app" +
                if (facts.targetSdk in 1..16) "; below API 17 that is remote code execution." else ".")
        if (facts.debuggable) out += Finding(Category.VULNERABILITY, Severity.MEDIUM, "Shipped debuggable",
            "Anyone with a USB cable can attach a debugger and read its memory.")
        if (facts.targetSdk in 1..22) out += Finding(Category.VULNERABILITY, Severity.MEDIUM, "Targets an old Android (API ${facts.targetSdk})",
            "Apps targeting below Android 6 get dangerous permissions at install time, without a prompt.")
        if (facts.usesCleartext) out += Finding(Category.VULNERABILITY, Severity.LOW, "Allows unencrypted HTTP", "Traffic can be read on the network.")
        if (facts.exportedUnprotected.isNotEmpty() && depth == Depth.DEEP) out += Finding(Category.VULNERABILITY, Severity.LOW,
            "${facts.exportedUnprotected.size} components open to every app", "Other apps can start these without any permission.", facts.exportedUnprotected.take(10))
    }

    /** The combinations that real Android malware families actually share. */
    private fun combinations(c: Collected, facts: AppFacts, out: MutableList<Finding>) {
        if (facts.isSystem) return
        val perms = facts.requestedPermissions.toSet()
        val accessibility = "android.permission.BIND_ACCESSIBILITY_SERVICE" in facts.boundServices
        val notifications = "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" in facts.boundServices
        val admin = "android.permission.BIND_DEVICE_ADMIN" in facts.boundServices
        val overlay = "android.permission.SYSTEM_ALERT_WINDOW" in perms
        val sms = "android.permission.READ_SMS" in perms || "android.permission.RECEIVE_SMS" in perms
        val sideloaded = facts.installer.isNullOrBlank() || facts.installer !in TRUSTED_INSTALLERS

        if (accessibility && overlay && (sms || notifications)) out += Finding(Category.API, Severity.CRITICAL,
            "Banking-trojan toolkit",
            "Accessibility (reads and taps the screen) + overlays (fake login screens) + texts or notifications (one-time codes) is the exact combination Android banking trojans use.")
        if (!facts.hasLauncherIcon && (accessibility || notifications || admin || sms)) out += Finding(Category.API, Severity.HIGH,
            "Hidden app that watches you",
            "It has no icon to open it, but can read your screen, notifications or texts. That is the shape of stalkerware.")
        if (admin && c.apiHits.keys.any { it.endsWith("wipeData") || it.endsWith("resetPassword") }) out += Finding(Category.API, Severity.HIGH,
            "Can lock you out of your phone", "A device administrator that can change your password or wipe the phone -- ransomware's toolkit.")
        val smsSend = c.apiHits.keys.any { MalScanRules.API_INDEX[it]?.kind == MalScanRules.Kind.SMS_SEND }
        val hidesSms = c.apiHits.keys.any { it.endsWith("abortBroadcast") }
        if (smsSend && hidesSms && sms) out += Finding(Category.API, Severity.HIGH, "Sends texts and hides replies",
            "Sending SMS and suppressing incoming ones is how premium-SMS fraud hides the confirmation messages.")
        if (sideloaded && (accessibility || admin || notifications) && c.flows.any { it.third }) out += Finding(Category.API, Severity.HIGH,
            "Sideloaded watcher that sends data out",
            "Not from an app store, has a powerful service, and sends personal data over the network.")
    }

    val TRUSTED_INSTALLERS = setOf(
        "com.android.vending", "com.google.android.packageinstaller.ota", "com.sec.android.app.samsungapps",
        "com.huawei.appmarket", "com.amazon.venezia", "org.fdroid.fdroid", "com.aurora.store",
        "com.xiaomi.market", "com.oppo.market", "com.heytap.market", "com.vivo.appstore", "com.google.android.feedback",
    )
}

/** Lowercase hex, without dragging the crypto object into the analyzer's process. */
internal object PqHex {
    fun of(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
