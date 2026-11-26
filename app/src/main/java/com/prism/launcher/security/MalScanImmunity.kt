package com.prism.launcher.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.prism.core.PrismPlatform
import com.prism.launcher.malscan.MalScanMesh
import com.prism.launcher.malscan.Severity
import com.prism.launcher.malscan.Verdict

/**
 * "Automatic immunity": every app that is installed or updated is checked the moment it lands --
 * against the hashes other MalScan devices on the meshnet agreed are malware, the published spyware
 * indicators, and a quick scan in the sandbox -- and the user is told at once if anything matches.
 *
 * It warns; it does not remove. A launcher cannot block an install, and an alarm the user acts on is
 * the right consequence of a peer's report (see [MalScanMesh]).
 */
object MalScanImmunity {

    private const val TAG = "PrismMalScanImmunity"
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                if (pkg == app.packageName) return
                Thread({ check(app, pkg) }, "malscan-immunity").apply { isDaemon = true; start() }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)

        // Keep the mesh's view of known malware fresh: re-announce this device's own reports and ask
        // peers for theirs, on a slow timer.
        Thread({
            try {
                Thread.sleep(90_000L)
                while (true) {
                    runCatching { MalScanMesh.gossip(); MalScanMesh.requestSync() }
                    Thread.sleep(30 * 60_000L)
                }
            } catch (_: InterruptedException) { /* process ending */ }
        }, "malscan-mesh").apply { isDaemon = true; start() }
    }

    private fun check(context: Context, packageName: String) {
        val report = runCatching { MalScanEngine.scanOne(context, packageName, MalScanEngine.Kind.QUICK) }.getOrNull() ?: return
        val intel = report.findings.filter { it.category == com.prism.launcher.malscan.Category.INTEL && it.severity.weight >= Severity.HIGH.weight }
        if (intel.isEmpty() && report.verdict.ordinal < Verdict.SUSPICIOUS.ordinal) return
        val title = if (intel.isNotEmpty()) "Known malware installed: ${report.facts.label}" else "MalScan: ${report.facts.label} looks ${report.verdict.label.lowercase()}"
        val body = (intel.firstOrNull() ?: report.findings.maxByOrNull { it.severity.weight })?.title ?: report.verdict.label
        PrismPlatform.log.warn(TAG, "$title -- $body")
        runCatching { PrismPlatform.notifier.notify("malscan", packageName.hashCode(), title, "$body. Open MalScan to review or remove it.") }
    }
}
