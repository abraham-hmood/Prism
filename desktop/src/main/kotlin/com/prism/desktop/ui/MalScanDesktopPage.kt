package com.prism.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.core.MeshSeal
import com.prism.core.MeshTransport
import com.prism.launcher.malscan.ApkAnalyzer
import com.prism.launcher.malscan.AppFacts
import com.prism.launcher.malscan.AppReport
import com.prism.launcher.malscan.MalScanAi
import com.prism.launcher.malscan.MalScanIntel
import com.prism.launcher.malscan.MalScanMesh
import com.prism.launcher.malscan.Severity
import com.prism.launcher.malscan.Verdict
import java.io.File

/**
 * MalScan on the desktop. A PC has no Android apps to sweep, so this page does the two things a
 * desktop is good at: scanning an APK file before it goes on a phone (with the same analyzer the phone
 * uses), and showing the mesh's encryption and threat-intelligence state. It also holds and relays
 * MalScan's mesh reports so phones reach quorum.
 */
@Composable
internal fun MalScanDesktopPage() {
    val colors = LocalPrismColors.current
    var report by remember { mutableStateOf<AppReport?>(null) }
    var busy by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }

    fun scanFile(file: File) {
        busy = "Reading ${file.name}…"
        Thread({
            val r = runCatching {
                var out = ApkAnalyzer.analyze(
                    listOf(ApkAnalyzer.Part(file.name) { file.inputStream() }),
                    AppFacts(packageName = file.nameWithoutExtension, label = file.name),
                    ApkAnalyzer.Depth.DEEP,
                ) { busy = it }
                out = out.copy(findings = out.findings + MalScanIntel.lookup(out))
                if (MalScanAi.available()) { busy = "The on-device AI is reading the code…"; out = MalScanAi.apply(out, MalScanAi.review(out)) }
                out
            }.getOrNull()
            report = r
            busy = if (r == null) "Could not read that file." else ""
        }, "malscan-desktop").apply { isDaemon = true; start() }
    }

    PageScaffold("MalScan", "Scan APK files, and see how the mesh is protected") {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Section("Mesh encryption") {
                refresh.let { }
                Mono(
                    "Hybrid X25519 + Kyber-768 (ML-KEM) handshake, ChaCha20-Poly1305 per packet, replay protection.\n" +
                        "Secured peers: ${MeshSeal.securedPeerCount()} of ${runCatching { MeshTransport.peerCount() }.getOrDefault(0)}\n" +
                        "Sealed sent / received: ${MeshSeal.sealedSent} / ${MeshSeal.sealedReceived}\n" +
                        "Dropped: ${MeshSeal.droppedPlaintext} unencrypted, ${MeshSeal.droppedForged} forged, ${MeshSeal.droppedReplays} replayed\n" +
                        "This device's key: ${runCatching { MeshSeal.localFingerprint() }.getOrDefault("—")}  (${MeshSeal.keyProtection()})",
                )
                OutlinedButton(onClick = { refresh++ }, modifier = Modifier.padding(top = 6.dp)) { Text("Refresh") }
            }

            Section("Scan an APK file") {
                Text("The same analysis the phone runs: permissions, API calls, data flows, URLs, native libraries, packers, hidden code, vulnerabilities, and smali of the suspicious methods.",
                    fontSize = 13.sp, color = colors.muted)
                Button(onClick = {
                    val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Choose an APK", java.awt.FileDialog.LOAD)
                    dialog.setFilenameFilter { _, name -> name.endsWith(".apk", true) || name.endsWith(".dex", true) || name.endsWith(".jar", true) }
                    dialog.isVisible = true
                    val name = dialog.file
                    if (name != null) scanFile(File(dialog.directory, name))
                }, enabled = busy.isEmpty(), modifier = Modifier.padding(top = 8.dp)) { Text("Choose APK…") }
                if (busy.isNotEmpty()) Text(busy, fontSize = 13.sp, color = colors.accent, modifier = Modifier.padding(top = 6.dp))
                report?.let { r -> ReportView(r) }
            }

            Section("Threat database") {
                val count = MalScanIntel.mvtIndicators().size
                Text("$count published spyware indicators · ${MalScanMesh.summary().size} hashes reported over the mesh (${MalScanMesh.agreed().size} agreed by ${MalScanMesh.QUORUM}+ devices)",
                    fontSize = 13.sp, color = colors.muted)
                OutlinedButton(onClick = {
                    busy = "Downloading indicators…"
                    Thread({
                        val result = runCatching {
                            MalScanIntel.refreshMvt({ url -> runCatching { java.net.URI(url).toURL().readText() }.getOrNull() }) { busy = it }
                        }
                        busy = result.fold({ "" }, { "Indicator download failed: ${it.message}" })
                        refresh++
                    }, "malscan-iocs").apply { isDaemon = true; start() }
                }, modifier = Modifier.padding(top = 6.dp)) { Text(if (count == 0) "Download indicators" else "Update indicators") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    val colors = LocalPrismColors.current
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .background(colors.card, RoundedCornerShape(colors.cardRadius)).padding(16.dp),
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@Composable
private fun Mono(text: String) {
    Text(text, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = LocalPrismColors.current.muted, lineHeight = 17.sp)
}

@Composable
private fun ReportView(r: AppReport) {
    val colors = LocalPrismColors.current
    val verdictColor = when (r.verdict) {
        Verdict.CLEAN -> Color(0xFF5CE1A0)
        Verdict.LOW_RISK -> colors.accent
        Verdict.SUSPICIOUS -> Color(0xFFFFB454)
        else -> colors.destructive
    }
    Column(Modifier.padding(top = 12.dp)) {
        Text("${r.verdict.label} · score ${r.score}", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = verdictColor)
        Mono("${r.stats}\nSHA-256 ${r.apkSha256}")
        r.aiSummary?.let { Text(it, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
        r.findings.sortedByDescending { it.severity.weight }.forEach { f ->
            val c = when (f.severity) {
                Severity.INFO -> colors.faint
                Severity.LOW -> colors.accent
                Severity.MEDIUM -> Color(0xFFFFB454)
                else -> colors.destructive
            }
            Row(Modifier.padding(top = 10.dp)) {
                Text(f.severity.label.uppercase(), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = c, modifier = Modifier.width(70.dp))
                Column {
                    Text(f.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    if (f.detail.isNotBlank()) Text(f.detail, fontSize = 12.sp, color = colors.muted)
                    if (f.evidence.isNotEmpty()) Mono(f.evidence.take(6).joinToString("\n") { "· $it" })
                }
            }
        }
        r.excerpts.forEach { x ->
            Text("${x.where} — ${x.why}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
            Mono(x.smali.take(4000))
        }
    }
}
