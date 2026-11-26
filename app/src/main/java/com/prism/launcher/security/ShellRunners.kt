package com.prism.launcher.security

import android.content.pm.PackageManager
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** Runs shell commands with more privilege than an app has. */
interface PrivilegedShell {
    val label: String
    fun available(): Boolean
    /** Runs [command], returning stdout, or null if it could not run or timed out. */
    fun run(command: String, timeoutMs: Long = 20_000): String?
    /** Runs [command] and returns its raw stdout bytes (for pulling a file). */
    fun runBytes(command: String, maxBytes: Int, timeoutMs: Long = 30_000): ByteArray?
}

private fun readCapped(stream: InputStream, maxBytes: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = stream.read(buffer)
        if (n < 0) break
        if (out.size() + n > maxBytes) { out.write(buffer, 0, maxBytes - out.size()); break }
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

private fun runProcess(process: Process, timeoutMs: Long, maxBytes: Int): ByteArray? {
    var result: ByteArray? = null
    val reader = Thread({ result = runCatching { readCapped(process.inputStream, maxBytes) }.getOrNull() }, "shell-read").apply { isDaemon = true; start() }
    Thread({ runCatching { val sink = ByteArray(8192); while (process.errorStream.read(sink) >= 0) { /* drain */ } } }, "shell-err").apply { isDaemon = true; start() }
    val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
    if (!finished) { process.destroy(); return null }
    reader.join(2_000)
    return result
}

/**
 * Root, through the `su` binary of whatever root solution the phone has (Magisk, KernelSU, …).
 * The root manager asks the user to approve Prism the first time.
 */
object RootShell : PrivilegedShell {
    override val label = "root"
    @Volatile private var checkedAt = 0L
    @Volatile private var cached = false

    override fun available(): Boolean {
        val now = System.currentTimeMillis()
        if (now - checkedAt < 5 * 60_000L) return cached
        checkedAt = now
        cached = run("id", 8_000)?.contains("uid=0") == true
        return cached
    }

    /** Whether a `su` binary exists at all, without asking for it (no prompt). */
    fun suPresent(): Boolean = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/ksu/bin/su")
        .any { java.io.File(it).exists() } || (System.getenv("PATH") ?: "").split(':').any { java.io.File(it, "su").exists() }

    override fun run(command: String, timeoutMs: Long): String? =
        runBytes(command, 8 * 1024 * 1024, timeoutMs)?.let { String(it) }

    override fun runBytes(command: String, maxBytes: Int, timeoutMs: Long): ByteArray? = runCatching {
        val process = ProcessBuilder("su", "-c", command).start()
        runProcess(process, timeoutMs, maxBytes)
    }.getOrNull()
}

/**
 * Shizuku: the phone acting as its own adb host. Commands run as the `shell` user -- exactly what MVT
 * gets over a USB cable -- with no root and no computer.
 */
object ShizukuShell : PrivilegedShell {
    override val label = "Shizuku"
    const val REQUEST_CODE = 4711

    fun installed(): Boolean = runCatching { rikka.shizuku.Shizuku.pingBinder() }.getOrDefault(false)

    fun permitted(): Boolean = installed() && runCatching {
        !rikka.shizuku.Shizuku.isPreV11() && rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Shows Shizuku's own approval dialog. */
    fun requestPermission(onResult: (Boolean) -> Unit) {
        if (!installed()) { onResult(false); return }
        if (permitted()) { onResult(true); return }
        val listener = object : rikka.shizuku.Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != REQUEST_CODE) return
                rikka.shizuku.Shizuku.removeRequestPermissionResultListener(this)
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(listener)
        runCatching { rikka.shizuku.Shizuku.requestPermission(REQUEST_CODE) }.onFailure {
            rikka.shizuku.Shizuku.removeRequestPermissionResultListener(listener)
            onResult(false)
        }
    }

    override fun available(): Boolean = permitted()

    override fun run(command: String, timeoutMs: Long): String? =
        runBytes(command, 8 * 1024 * 1024, timeoutMs)?.let { String(it) }

    /**
     * Shizuku 13 made `newProcess` private in favour of bound "user services", which need AIDL. Running a
     * plain shell command is all MVT needs, so the method is reached by reflection -- the documented
     * fallback for exactly this, and the same call the API exposed publicly before version 13.
     */
    override fun runBytes(command: String, maxBytes: Int, timeoutMs: Long): ByteArray? = runCatching {
        if (!permitted()) return null
        val method = rikka.shizuku.Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
        ).apply { isAccessible = true }
        val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
        runProcess(process, timeoutMs, maxBytes)
    }.getOrNull()
}
