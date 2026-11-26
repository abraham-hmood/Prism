package com.prism.launcher.malscan

import com.prism.launcher.virtualapp.AndroidSurface
import com.prism.launcher.virtualapp.ApkManifest
import com.prism.launcher.virtualapp.DalvikInterpreter
import com.prism.launcher.virtualapp.DexFile
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Runs a sample's code and watches what it tries to do.
 *
 * ## THE TWO WALLS
 *
 * 1. **The interpreter.** The sample's bytecode never runs on the real Android runtime. Prism's own
 *    Dalvik interpreter executes it, and every call it makes out of its own code arrives at
 *    [AndroidSurface] -- where this class's [Observer] sees it first. Android framework calls are
 *    answered by fakes (there is no real TelephonyManager to read an IMEI from, no real SmsManager to
 *    send with); calls that would reach the real machine -- files, sockets, class loaders, reflection,
 *    shell commands -- are recorded and REFUSED.
 * 2. **The process.** On Android this runs inside an `isolatedProcess` service: a throwaway user ID
 *    with no permissions, no network, no access to Prism's files or anyone else's. If the first wall
 *    had a hole, the second is the operating system's own sandbox -- the one Chrome runs web pages in.
 *    The process is killed after every detonation.
 *
 * ## WHAT IT CAN AND CANNOT SEE
 *
 * It sees what the sample's own Java code tries in its startup paths: the Application, services,
 * broadcast receivers and the launch activity, each run with fake inputs. It records what was refused,
 * so a sample that tries to open a socket shows the address even though no socket opens, and a sample
 * that writes a payload to a file and loads it shows the payload itself -- captured from the write.
 *
 * It does NOT run native code (`.so` libraries), and a sample that waits days, or checks whether it is
 * being watched, may do nothing here. A quiet run is weaker evidence than a loud one, and the page says so.
 */
object BehaviourSandbox {

    data class Event(val call: String, val detail: String, val refused: Boolean)

    class Result(
        val events: List<Event>,
        val attemptedUrls: List<String>,
        val touchedPaths: List<String>,
        val payloads: List<Pair<String, ByteArray>>,
        val entryPoints: List<String>,
        val executed: Long,
        val notes: List<String>,
    )

    private const val MAX_EVENTS = 600
    private const val MAX_PAYLOAD = 32 * 1024 * 1024

    /** Prefixes of host classes a sample may use freely: pure computation, no I/O. */
    private val PURE = listOf(
        "java.lang.String", "java.lang.StringBuilder", "java.lang.StringBuffer", "java.lang.Integer",
        "java.lang.Long", "java.lang.Short", "java.lang.Byte", "java.lang.Character", "java.lang.Boolean",
        "java.lang.Float", "java.lang.Double", "java.lang.Math", "java.lang.StrictMath", "java.lang.Number",
        "java.lang.Object", "java.lang.Enum", "java.lang.CharSequence", "java.lang.Iterable",
        "java.lang.Comparable", "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException",
        "java.lang.Error", "java.lang.IllegalArgumentException", "java.lang.IllegalStateException",
        "java.lang.NullPointerException", "java.lang.ThreadLocal", "java.lang.Thread", "java.lang.Runnable",
        "java.util.", "java.text.", "java.math.", "kotlin.", "kotlinx.", "javax.crypto.",
        "java.security.MessageDigest", "java.security.SecureRandom", "java.nio.ByteBuffer",
        "java.nio.ByteOrder", "java.nio.charset.", "java.io.ByteArray", "java.io.Data",
        "java.io.InputStream", "java.io.OutputStream", "java.io.Reader", "java.io.Writer",
        "java.io.StringReader", "java.io.StringWriter", "java.io.BufferedReader", "java.io.BufferedWriter",
        "java.io.InputStreamReader", "java.io.OutputStreamWriter", "java.io.PrintWriter",
        "java.io.BufferedInputStream", "java.io.BufferedOutputStream", "java.io.IOException",
        "java.lang.System",
    )

    /** File-touching classes: refused, with their paths and written bytes recorded. */
    private val FILES = listOf(
        "java.io.FileInputStream", "java.io.FileOutputStream", "java.io.RandomAccessFile",
        "java.io.FileReader", "java.io.FileWriter", "java.nio.file.", "java.nio.channels.",
        // Pure-looking classes that open files or load classes inside the JVM, where this observer
        // would not see the I/O they do on the sample's behalf.
        "java.util.Scanner", "java.util.zip.ZipFile", "java.util.jar.", "java.util.logging.",
        "java.util.prefs.", "java.util.ServiceLoader", "kotlin.io.",
    )

    /**
     * Runs [dexBytes] (an app's classes.dex files, in order) with [manifestBytes] (its binary
     * AndroidManifest.xml) and returns what it tried. Stops at [budget] instructions or [deadlineMs].
     */
    fun run(
        dexBytes: List<ByteArray>,
        manifestBytes: ByteArray?,
        packageName: String,
        budget: Long = 4_000_000,
        deadlineMs: Long = 25_000,
    ): Result {
        val manifest = manifestBytes?.let { ApkManifest.parse(it) }
        val nowhere = File("/nonexistent/prism-malscan-sandbox")
        val surface = AndroidSurface(packageName, File(nowhere, "files"), File(nowhere, "cache"), manifest)
        val watcher = Watcher()
        surface.observer = watcher
        val notes = ArrayList<String>()
        val entryPoints = ArrayList<String>()

        val dexes = dexBytes.mapNotNull { runCatching { DexFile.read(it) }.getOrNull() }
        val runtime = DalvikInterpreter.DexRuntime(dexes, surface)
        surface.runtime = runtime
        runtime.budget = budget
        val deadline = System.currentTimeMillis() + deadlineMs

        fun runMethod(def: DexFile.ClassDef, method: DexFile.EncodedMethod, args: List<Any?>, label: String) {
            if (System.currentTimeMillis() > deadline || runtime.executed >= budget) return
            entryPoints += label
            runCatching { DalvikInterpreter.execute(runtime, def, method, args) }.onFailure { thrown ->
                when (thrown) {
                    is DalvikInterpreter.BudgetExceeded -> notes += "Stopped after ${thrown.budget} instructions in $label."
                    is DalvikInterpreter.UnsupportedOpcode -> notes += "$label used an instruction the sandbox does not run: ${thrown.message}"
                    is DalvikInterpreter.DalvikThrow -> notes += "$label threw: ${thrown.message}"
                    is StackOverflowError -> notes += "$label recursed too deeply."
                    else -> notes += "$label stopped: ${thrown.javaClass.simpleName}"
                }
            }
        }

        fun instantiate(def: DexFile.ClassDef): DalvikInterpreter.DexObject? = runCatching {
            runtime.ensureInitialised(def)
            val instance = DalvikInterpreter.DexObject(def, runtime)
            def.directMethods.firstOrNull { it.ref.name == "<init>" && it.ref.proto.parameters.isEmpty() }
                ?.takeIf { it.code != null }
                ?.let { DalvikInterpreter.execute(runtime, def, it, listOf(instance)) }
            instance
        }.getOrNull()

        fun extends(def: DexFile.ClassDef, target: String): Boolean {
            var current: DexFile.ClassDef? = def
            var hops = 0
            while (current != null && hops < 12) {
                val parent = current.superClass ?: return false
                if (parent == target) return true
                current = runtime.find(parent)
                hops++
            }
            return false
        }

        // 1. The Application.
        manifest?.applicationClass?.let { name ->
            runtime.findByName(name)?.let { def ->
                instantiate(def)?.let { app ->
                    def.allMethods().firstOrNull { it.ref.name == "attachBaseContext" }?.let {
                        runMethod(def, it, listOf(app, AndroidSurface.Fake("Landroid/content/Context;")), "$name.attachBaseContext")
                    }
                    def.allMethods().firstOrNull { it.ref.name == "onCreate" && it.ref.proto.parameters.isEmpty() }?.let {
                        runMethod(def, it, listOf(app), "$name.onCreate")
                    }
                }
            }
        }

        // 2. Services, receivers and the launch activity, with fake inputs.
        val candidates = runtime.classes().filter { !it.isAbstract && !it.isInterface }
        candidates.filter { extends(it, "Landroid/app/Service;") }.take(8).forEach { def ->
            instantiate(def)?.let { obj ->
                def.allMethods().firstOrNull { it.ref.name == "onCreate" && it.ref.proto.parameters.isEmpty() }
                    ?.let { runMethod(def, it, listOf(obj), def.name + ".onCreate") }
                def.allMethods().firstOrNull { it.ref.name == "onStartCommand" }
                    ?.let { runMethod(def, it, listOf(obj, AndroidSurface.Fake("Landroid/content/Intent;"), 0, 1), def.name + ".onStartCommand") }
            }
        }
        candidates.filter { extends(it, "Landroid/content/BroadcastReceiver;") }.take(10).forEach { def ->
            instantiate(def)?.let { obj ->
                def.allMethods().firstOrNull { it.ref.name == "onReceive" }?.let {
                    runMethod(def, it, listOf(obj, AndroidSurface.Fake("Landroid/content/Context;"), AndroidSurface.Fake("Landroid/content/Intent;")), def.name + ".onReceive")
                }
            }
        }
        manifest?.launchActivity?.let { name ->
            runtime.findByName(manifest.implementationClass(name))?.let { def ->
                instantiate(def)?.let { obj ->
                    def.allMethods().firstOrNull { it.ref.name == "onCreate" }
                        ?.let { runMethod(def, it, listOf(obj, null), def.name + ".onCreate") }
                }
            }
        }
        if (entryPoints.isEmpty()) notes += "No entry point could be started; the sample's code may be packed or in a split APK."

        // Anything a refused class loader was pointed at, or a refused file write produced, that looks like code.
        val payloads = ArrayList<Pair<String, ByteArray>>()
        watcher.written.forEach { (path, bytes) -> if (looksLikeCode(bytes)) payloads += "written to $path" to bytes }
        watcher.loaded.forEach { (label, bytes) -> if (looksLikeCode(bytes)) payloads += label to bytes }

        return Result(
            events = synchronized(watcher.events) { watcher.events.toList() },
            attemptedUrls = watcher.urls.toList(),
            touchedPaths = watcher.paths.toList(),
            payloads = payloads.distinctBy { PqHex.of(java.security.MessageDigest.getInstance("SHA-256").digest(it.second)) },
            entryPoints = entryPoints,
            executed = runtime.executed,
            notes = notes,
        )
    }

    fun looksLikeCode(bytes: ByteArray): Boolean = bytes.size >= 4 && (
        (bytes[0] == 'd'.code.toByte() && bytes[1] == 'e'.code.toByte() && bytes[2] == 'x'.code.toByte()) ||
            (bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) ||
            (bytes[0] == 0x7f.toByte() && bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte()))

    /** Turns a run into findings. Severities come from the same rule table the static scan uses. */
    fun findings(result: Result): List<Finding> {
        val out = ArrayList<Finding>()
        val attempted = result.events.groupBy { it.call }
        attempted.forEach { (call, events) ->
            val key = call.substringBefore('(')
            val rule = MalScanRules.API_INDEX[key] ?: return@forEach
            if (rule.severity.weight < Severity.LOW.weight) return@forEach
            val severity = when (rule.kind) {
                MalScanRules.Kind.SMS_SEND, MalScanRules.Kind.EXEC, MalScanRules.Kind.DYNAMIC -> Severity.HIGH
                else -> rule.severity
            }
            out += Finding(Category.BEHAVIOUR, severity, "At startup it ${rule.title}",
                "Seen while running the app's own code in the sandbox.", events.take(4).map { it.detail })
        }
        if (result.attemptedUrls.isNotEmpty()) out += Finding(Category.BEHAVIOUR, Severity.LOW,
            "Tried to reach ${result.attemptedUrls.size} address${if (result.attemptedUrls.size == 1) "" else "es"}",
            "The sandbox has no network, so nothing was sent.", result.attemptedUrls.take(10))
        if (result.payloads.isNotEmpty()) out += Finding(Category.BEHAVIOUR, Severity.CRITICAL,
            "Unpacked hidden code while running",
            "The sample produced code at runtime (by writing it out or handing it to a class loader). It was captured and scanned.",
            result.payloads.map { "${it.first} (${it.second.size / 1024} KB)" })
        val loaders = result.events.filter { it.call.startsWith("dalvik.system.") }
        if (loaders.isNotEmpty() && result.payloads.isEmpty()) out += Finding(Category.BEHAVIOUR, Severity.HIGH,
            "Tried to load code at runtime", "It built a class loader during startup.", loaders.take(4).map { it.detail })
        val reflection = result.events.filter { it.call.startsWith("java.lang.reflect.") || it.call.startsWith("java.lang.Class.forName") }
        if (reflection.isNotEmpty()) out += Finding(Category.BEHAVIOUR, Severity.LOW, "Called code by name at runtime",
            "Reflection targets the sandbox saw.", reflection.take(6).map { it.detail })
        val files = result.touchedPaths
        if (files.isNotEmpty()) out += Finding(Category.BEHAVIOUR, Severity.INFO, "Touched ${files.size} file path${if (files.size == 1) "" else "s"}",
            "Refused; listed so you can see where it looks.", files.take(10))
        return out
    }

    /** Sees every call; records the interesting ones; refuses the ones that would leave the interpreter. */
    private class Watcher : AndroidSurface.Observer {
        val events: MutableList<Event> = Collections.synchronizedList(ArrayList())
        val urls: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
        val paths: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
        val written = LinkedHashMap<String, ByteArray>()
        val loaded = LinkedHashMap<String, ByteArray>()
        private val streamPaths: MutableMap<Any, String> = Collections.synchronizedMap(IdentityHashMap())
        private val buffers: MutableMap<Any, java.io.ByteArrayOutputStream> = Collections.synchronizedMap(IdentityHashMap())

        private fun record(call: String, detail: String, refused: Boolean) {
            if (events.size < MAX_EVENTS) events += Event(call, detail.take(240), refused)
        }

        private fun describe(value: Any?): String = when (value) {
            null -> "null"
            is String -> "\"" + value.take(80) + "\""
            is ByteArray -> "byte[${value.size}]"
            is Number, is Boolean, is Char -> value.toString()
            is DalvikInterpreter.Boxed -> describe(value.value)
            is AndroidSurface.Fake -> DexFile.descriptorToName(value.type).substringAfterLast('.')
            is DalvikInterpreter.DexObject -> value.type.name.substringAfterLast('.')
            else -> value.javaClass.simpleName
        }

        override fun onConstruct(owner: String): Boolean {
            val allowed = isPure(owner) && FILES.none { owner.startsWith(it) }
            if (!allowed) record("$owner.<new>", "new $owner", refused = true)
            return allowed
        }

        override fun onStaticGet(owner: String, name: String): Boolean =
            isPure(owner) || owner.startsWith("android.") || owner.startsWith("androidx.")

        override fun onCall(owner: String, name: String, descriptor: String, arguments: List<Any?>): Boolean {
            val call = "$owner.$name"
            val ruleKey = "L" + owner.replace('.', '/') + ";->" + name
            val detail = "$call(" + arguments.take(4).joinToString(", ") { describe(it) } + ")"

            // The Android framework is fake end to end; it is only recorded.
            if (owner.startsWith("android.") || owner.startsWith("androidx.")) {
                if (MalScanRules.API_INDEX.containsKey(ruleKey)) record(ruleKey, detail, refused = false)
                arguments.filterIsInstance<String>().forEach { s -> MalScanRules.URL_PATTERN.find(s)?.let { urls += it.value } }
                return true
            }

            // Network: URL objects are harmless values; anything that would connect is refused.
            if (owner == "java.net.URL" && name == "<init>") {
                arguments.filterIsInstance<String>().forEach { urls += it.take(300) }
                return true
            }
            if (owner.startsWith("java.net.") || owner.startsWith("javax.net.") || owner.startsWith("java.nio.channels.")) {
                arguments.filterIsInstance<String>().forEach { s -> if (s.contains('.')) urls += s.take(300) }
                record(ruleKey, detail, refused = true)
                return false
            }

            // Files: paths recorded, bytes written captured, nothing reaches the disk.
            if (owner == "java.io.File") {
                arguments.filterIsInstance<String>().forEach { paths += it.take(300) }
                return name == "<init>" || name in FILE_GETTERS
            }
            if (FILES.any { owner.startsWith(it) }) {
                val stream = arguments.firstOrNull()
                if (name == "<init>") {
                    val path = arguments.drop(1).firstOrNull { it is String } as? String
                        ?: arguments.drop(1).firstOrNull()?.toString().orEmpty()
                    paths += path.take(300)
                    if (stream != null) streamPaths[stream] = path
                } else if (name == "write" && stream != null) {
                    val bytes = arguments.getOrNull(1) as? ByteArray
                    if (bytes != null) {
                        val buffer = buffers.getOrPut(stream) { java.io.ByteArrayOutputStream() }
                        val offset = (arguments.getOrNull(2) as? Number)?.toInt() ?: 0
                        val length = (arguments.getOrNull(3) as? Number)?.toInt() ?: bytes.size
                        if (buffer.size() + length <= MAX_PAYLOAD && offset >= 0 && offset + length <= bytes.size) buffer.write(bytes, offset, length)
                    }
                } else if (name == "close" && stream != null) {
                    val path = streamPaths[stream] ?: "an unnamed file"
                    buffers.remove(stream)?.let { synchronized(written) { written[path] = it.toByteArray() } }
                }
                record(ruleKey, detail, refused = true)
                return false
            }

            // Loading code: the strongest single signal. Refused, and its input captured.
            if (owner.startsWith("dalvik.") || owner == "java.lang.ClassLoader" || owner.endsWith("ClassLoader")) {
                arguments.forEach { a ->
                    when (a) {
                        is java.nio.ByteBuffer -> runCatching {
                            val copy = a.duplicate(); copy.rewind()
                            val bytes = ByteArray(minOf(copy.remaining(), MAX_PAYLOAD)).also { copy.get(it) }
                            synchronized(loaded) { loaded["in-memory class loader"] = bytes }
                        }
                        is String -> {
                            paths += a.take(300)
                            buffers.entries.firstOrNull { streamPaths[it.key] == a }?.let { synchronized(loaded) { loaded["class loader on $a"] = it.value.toByteArray() } }
                            synchronized(written) { written[a] }?.let { synchronized(loaded) { loaded["class loader on $a"] = it } }
                        }
                    }
                }
                record("Ldalvik/system/DexClassLoader;-><init>".takeIf { owner.contains("DexClassLoader") } ?: ruleKey, detail, refused = true)
                return false
            }

            // Reflection: names recorded; invoking anything through it is refused, because a reflected
            // call would run on the real runtime instead of through this observer.
            if (owner.startsWith("java.lang.reflect.")) {
                record("java.lang.reflect.$name", detail, refused = true)
                return false
            }
            if (owner == "java.lang.Class") {
                if (name == "forName" || name == "getMethod" || name == "getDeclaredMethod" || name == "getField") {
                    record("java.lang.Class.forName", detail, refused = false)
                    return name == "forName" && (arguments.firstOrNull() as? String)?.let { isPure(it) } == true
                }
                if (name == "newInstance") { record(ruleKey, detail, refused = true); return false }
                return true
            }

            // Shell, native libraries, process control.
            if (owner == "java.lang.Runtime" || owner.startsWith("java.lang.Process") ||
                (owner == "java.lang.System" && (name == "load" || name == "loadLibrary" || name == "exit"))
            ) {
                record(ruleKey, detail, refused = true)
                return false
            }

            if (isPure(owner)) return true
            record(ruleKey, detail, refused = true)
            return false
        }

        /** Prefix match: `java.io.ByteArray` covers ByteArrayInputStream and ByteArrayOutputStream. */
        private fun isPure(owner: String): Boolean = PURE.any { owner.startsWith(it) }

        companion object {
            val FILE_GETTERS = setOf("getName", "getPath", "getAbsolutePath", "getParent", "toString", "hashCode", "equals")
        }
    }
}
