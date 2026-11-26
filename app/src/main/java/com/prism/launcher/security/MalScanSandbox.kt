package com.prism.launcher.security

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import com.prism.core.json.JSONObject
import com.prism.launcher.malscan.ApkAnalyzer
import com.prism.launcher.malscan.AppFacts
import com.prism.launcher.malscan.AppReport
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The main process's side of [MalScanSandboxService]: blocking calls, made from a worker thread, that
 * hand APKs to the isolated process and wait for its answer.
 *
 * The sandbox process may die at any time -- it kills itself after a behaviour run, and a sample can
 * crash it -- so every call checks the connection and binds again if it is gone.
 */
class MalScanSandbox(private val context: Context) {

    private val replies = HandlerThread("malscan-replies").apply { start() }
    private val waiting = ConcurrentHashMap<Int, Pair<CountDownLatch, Array<Bundle?>>>()
    private val tokens = AtomicInteger(1)
    private val replyMessenger = Messenger(object : Handler(replies.looper) {
        override fun handleMessage(msg: Message) {
            val token = msg.data?.getInt("token") ?: return
            waiting.remove(token)?.let { (latch, slot) -> slot[0] = msg.data; latch.countDown() }
        }
    })

    @Volatile private var service: Messenger? = null
    @Volatile private var connected = CountDownLatch(1)
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = binder?.let { Messenger(it) }
            connected.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            connected = CountDownLatch(1)
            // Anyone waiting on the dead process gets an empty answer now rather than at the timeout.
            waiting.keys.toList().forEach { t -> waiting.remove(t)?.let { (latch, _) -> latch.countDown() } }
        }
    }

    @Synchronized
    private fun ensureBound(): Messenger? {
        service?.let { return it }
        if (!bound) {
            bound = context.applicationContext.bindService(
                Intent(context, MalScanSandboxService::class.java), connection, Context.BIND_AUTO_CREATE,
            )
        }
        connected.await(15, TimeUnit.SECONDS)
        return service
    }

    private fun call(what: Int, data: Bundle, timeoutMs: Long): Bundle? {
        val target = ensureBound() ?: return null
        val token = tokens.getAndIncrement()
        val latch = CountDownLatch(1)
        val slot = arrayOfNulls<Bundle>(1)
        waiting[token] = latch to slot
        data.putInt("token", token)
        val message = Message.obtain(null, what).apply { this.data = data; replyTo = replyMessenger }
        if (runCatching { target.send(message) }.isFailure) { waiting.remove(token); return null }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            waiting.remove(token)
            restart()
            return null
        }
        return slot[0]
    }

    /** Drops the binding so the next call starts a fresh sandbox process. */
    @Synchronized
    fun restart() {
        if (bound) runCatching { context.applicationContext.unbindService(connection) }
        bound = false
        service = null
        connected = CountDownLatch(1)
    }

    fun close() {
        restart()
        replies.quitSafely()
    }

    private fun open(paths: List<String>): Array<ParcelFileDescriptor> =
        paths.map { ParcelFileDescriptor.open(File(it), ParcelFileDescriptor.MODE_READ_ONLY) }.toTypedArray()

    /** Static analysis of an installed app's APKs. Null if the sandbox failed (the reason is logged). */
    fun analyze(apkPaths: List<String>, facts: AppFacts, depth: ApkAnalyzer.Depth): Result<AppReport> = runCatching {
        val fds = open(apkPaths)
        try {
            val reply = call(MalScanSandboxService.MSG_ANALYZE, Bundle().apply {
                putParcelableArray("fds", fds)
                putStringArray("names", apkPaths.map { File(it).name }.toTypedArray())
                putString("facts", facts.toJson().toString())
                putString("depth", depth.name)
            }, if (depth == ApkAnalyzer.Depth.DEEP) 140_000 else 90_000) ?: error("the sandbox did not answer (it may have run out of memory on this app)")
            reply.getString("error")?.let { error(it) }
            AppReport.fromJson(JSONObject(reply.getString("report") ?: error("no report")))
        } finally {
            fds.forEach { runCatching { it.close() } }
        }
    }

    /** Runs the app's code in the sandbox and returns what it tried, as JSON. */
    fun detonate(apkPaths: List<String>, facts: AppFacts): Result<JSONObject> = runCatching {
        val fds = open(apkPaths)
        try {
            val reply = call(MalScanSandboxService.MSG_DETONATE, Bundle().apply {
                putParcelableArray("fds", fds)
                putString("pkg", facts.packageName)
                putString("facts", facts.toJson().toString())
            }, 120_000) ?: error("the sandbox ended before answering (the sample crashed it, or it hit the time limit)")
            reply.getString("error")?.let { error(it) }
            JSONObject(reply.getString("behaviour") ?: error("no behaviour report"))
        } finally {
            fds.forEach { runCatching { it.close() } }
        }
    }

    /** Scans bytes that were downloaded or pulled off the device, without them ever touching storage. */
    fun analyzeBytes(bytes: ByteArray, origin: String, facts: AppFacts): Result<AppReport> = runCatching {
        val pipe = ParcelFileDescriptor.createPipe()
        Thread({
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(bytes) } }
        }, "malscan-pipe").apply { isDaemon = true; start() }
        try {
            val reply = call(MalScanSandboxService.MSG_ANALYZE_BYTES, Bundle().apply {
                putParcelableArray("fds", arrayOf(pipe[0]))
                putString("origin", origin)
                putString("facts", facts.toJson().toString())
            }, 120_000) ?: error("the sandbox did not answer")
            reply.getString("error")?.let { error(it) }
            AppReport.fromJson(JSONObject(reply.getString("report") ?: error("no report")))
        } finally {
            runCatching { pipe[0].close() }
        }
    }
}
