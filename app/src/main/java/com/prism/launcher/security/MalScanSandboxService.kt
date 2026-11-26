package com.prism.launcher.security

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.malscan.ApkAnalyzer
import com.prism.launcher.malscan.AppFacts
import com.prism.launcher.malscan.BehaviourSandbox
import java.util.zip.ZipInputStream

/**
 * MalScan's sandbox: an `isolatedProcess` service.
 *
 * Android gives an isolated process a fresh, random user ID that belongs to no app. It holds no
 * permissions -- not even INTERNET, so it cannot open a socket -- and SELinux's `isolated_app` domain
 * denies it Prism's files, other apps' files, and most of the system. It can only read what it is
 * handed: here, open file descriptors to APKs, passed over binder.
 *
 * Everything risky MalScan does happens in here: parsing hostile dex files, scanning native
 * libraries, and running a sample's code in the interpreter ([BehaviourSandbox]). After a behaviour
 * run the process kills itself, so no state from one sample ever meets the next.
 */
class MalScanSandboxService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("malscan-sandbox").apply { start() }
        messenger = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) = handle(msg)
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun handle(msg: Message) {
        val replyTo = msg.replyTo ?: return
        val data = msg.data
        val watchdog = Thread({
            try {
                Thread.sleep(WATCHDOG_MS)
                // A sample that wedged the interpreter, or a file built to make a parser spin.
                Process.killProcess(Process.myPid())
            } catch (_: InterruptedException) { /* finished in time */ }
        }, "malscan-watchdog").apply { isDaemon = true; start() }

        val reply = Message.obtain(null, msg.what)
        reply.data = Bundle().apply { putInt("token", data.getInt("token")) }
        var killAfter = false
        try {
            when (msg.what) {
                MSG_ANALYZE -> {
                    val fds = fds(data)
                    val names = data.getStringArray("names") ?: emptyArray()
                    val facts = AppFacts.fromJson(JSONObject(data.getString("facts") ?: "{}"))
                    val depth = ApkAnalyzer.Depth.valueOf(data.getString("depth") ?: "QUICK")
                    val parts = fds.mapIndexed { i, pfd ->
                        ApkAnalyzer.Part(names.getOrElse(i) { "part$i.apk" }) { ParcelFileDescriptor.AutoCloseInputStream(pfd) }
                    }
                    val report = ApkAnalyzer.analyze(parts, facts, depth)
                    reply.data.putString("report", report.toJson().toString())
                }
                MSG_DETONATE -> {
                    killAfter = true
                    val fds = fds(data)
                    val dexes = ArrayList<ByteArray>()
                    var manifest: ByteArray? = null
                    fds.forEach { pfd ->
                        ZipInputStream(ParcelFileDescriptor.AutoCloseInputStream(pfd).buffered()).use { zip ->
                            while (true) {
                                val entry = runCatching { zip.nextEntry }.getOrNull() ?: break
                                when {
                                    entry.name.matches(Regex("classes\\d*\\.dex")) -> dexes += zip.readBytes()
                                    entry.name == "AndroidManifest.xml" && manifest == null -> manifest = zip.readBytes()
                                }
                            }
                        }
                    }
                    val pkg = data.getString("pkg").orEmpty()
                    val facts = AppFacts.fromJson(JSONObject(data.getString("facts") ?: "{}"))
                    val result = BehaviourSandbox.run(dexes, manifest, pkg)
                    dexes.clear()
                    // Payloads it unpacked are scanned right here; their bytes never leave this process.
                    val payloadReports = result.payloads.map { (label, bytes) ->
                        ApkAnalyzer.analyzePayload(label, bytes, facts, ApkAnalyzer.Depth.DEEP)
                    }
                    reply.data.putString("behaviour", JSONObject()
                        .put("events", JSONArray().apply { result.events.forEach { put(JSONObject().put("c", it.call).put("d", it.detail).put("r", it.refused)) } })
                        .put("urls", JSONArray(result.attemptedUrls.take(100)))
                        .put("paths", JSONArray(result.touchedPaths.take(100)))
                        .put("entries", JSONArray(result.entryPoints))
                        .put("executed", result.executed)
                        .put("notes", JSONArray(result.notes.take(40)))
                        .put("findings", JSONArray().apply { BehaviourSandbox.findings(result).forEach { put(it.toJson()) } })
                        .put("payloads", JSONArray().apply { payloadReports.forEach { put(it.toJson()) } })
                        .toString())
                }
                MSG_ANALYZE_BYTES -> {
                    val pfd = fds(data).firstOrNull()
                    val origin = data.getString("origin").orEmpty()
                    val facts = AppFacts.fromJson(JSONObject(data.getString("facts") ?: "{}"))
                    if (pfd != null) {
                        val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
                        reply.data.putString("report", ApkAnalyzer.analyzePayload(origin, bytes, facts, ApkAnalyzer.Depth.DEEP).toJson().toString())
                    }
                }
            }
        } catch (t: Throwable) {
            reply.data.putString("error", t.javaClass.simpleName + ": " + (t.message ?: ""))
            if (t is OutOfMemoryError) killAfter = true
        } finally {
            watchdog.interrupt()
        }
        runCatching { replyTo.send(reply) }
        if (killAfter) {
            // Give binder a moment to deliver the reply, then end the process and everything the sample touched.
            Handler(thread.looper).postDelayed({ Process.killProcess(Process.myPid()) }, 300)
        }
    }

    @Suppress("DEPRECATION") // getParcelableArray(String, Class) is API 33+; the untyped form is the only one below it.
    private fun fds(data: Bundle): List<ParcelFileDescriptor> =
        data.getParcelableArray("fds")?.mapNotNull { it as? ParcelFileDescriptor } ?: emptyList()

    companion object {
        const val MSG_ANALYZE = 1
        const val MSG_DETONATE = 2
        const val MSG_ANALYZE_BYTES = 3
        private const val WATCHDOG_MS = 150_000L

        /** True in the sandbox process, where PrismApp must start nothing. */
        fun isSandboxProcess(context: Context): Boolean {
            if (android.os.Build.VERSION.SDK_INT >= 28 && Process.isIsolated()) return true
            val name = if (android.os.Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName() else {
                runCatching {
                    val am = context.getSystemService(android.app.ActivityManager::class.java)
                    am?.runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }?.processName
                }.getOrNull()
            }
            return name?.endsWith(":malscan_sandbox") == true
        }
    }
}
