package com.prism.launcher.security

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.prism.core.MeshSeal
import com.prism.core.MeshTransport
import com.prism.launcher.malscan.AppReport
import com.prism.launcher.malscan.Category
import com.prism.launcher.malscan.Finding
import com.prism.launcher.malscan.MalScanAi
import com.prism.launcher.malscan.MalScanIntel
import com.prism.launcher.malscan.MalScanMesh
import com.prism.launcher.malscan.Severity
import com.prism.launcher.malscan.Verdict
import java.text.DateFormat
import java.util.Date

/**
 * MalScan: on-device malware and spyware scanning.
 *
 * Laid out after the design the user supplied: a progress ring with the app being read, the two
 * engines as cards (Behavioural Sandbox, Code Disassembly), a "Quick Scan Insights" checklist, and a
 * tab bar of Scan, History, Settings and Threat Database.
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class MalScanPageView(context: Context) : FrameLayout(context) {

    private object C {
        const val BG = 0xFF0E1525.toInt()
        const val CARD = 0xFF1B2438.toInt()
        const val CARD_LINE = 0xFF2A3550.toInt()
        const val BLUE_CARD = 0xFFAED4FF.toInt()
        const val BLUE_INK = 0xFF0B1A33.toInt()
        const val ACCENT = 0xFF8EC5FF.toInt()
        const val INK = 0xFFFFFFFF.toInt()
        const val MUTED = 0xFF9AA6BD.toInt()
        const val GOOD = 0xFF5CE1A0.toInt()
        const val WARN = 0xFFFFB454.toInt()
        const val BAD = 0xFFFF6B6B.toInt()
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private val content = FrameLayout(context)
    private val tabBar = LinearLayout(context)
    private var tab = 0
    private var detail: View? = null

    private val ring = Ring(context)
    private val status = TextView(context)
    private val sandboxCard = LinearLayout(context)
    private val codeCard = LinearLayout(context)
    private val insights = LinearLayout(context)
    private val results = LinearLayout(context)
    private var lastScan: MalScanEngine.Scan? = MalScanEngine.history().firstOrNull()

    private val progressListener: (MalScanEngine.Progress) -> Unit = { onProgress(it) }
    private val finishedListener: (MalScanEngine.Scan) -> Unit = { scan ->
        lastScan = scan
        if (tab == 0) renderScanTab() else showTab(tab)
    }

    init {
        setBackgroundColor(C.BG)
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val statusBar = resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(24f) }
        root.setPadding(0, statusBar, 0, 0)
        root.addView(content, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        buildTabBar()
        root.addView(tabBar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(64f)))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        showTab(0)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MalScanEngine.addListener(progressListener)
        MalScanEngine.addFinishedListener(finishedListener)
        onProgress(MalScanEngine.lastProgress)
    }

    override fun onDetachedFromWindow() {
        MalScanEngine.removeListener(progressListener)
        MalScanEngine.removeFinishedListener(finishedListener)
        super.onDetachedFromWindow()
    }

    // ── Tabs ───────────────────────────────────────────────────────────────────

    private fun buildTabBar() {
        tabBar.orientation = LinearLayout.HORIZONTAL
        tabBar.setBackgroundColor(0xFF121A2B.toInt())
        listOf("⌕" to "Scan", "◷" to "History", "⚙" to "Settings", "▤" to "Threat Database").forEachIndexed { i, (icon, label) ->
            tabBar.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                tag = i
                addView(TextView(context).apply { text = icon; textSize = 20f; gravity = Gravity.CENTER })
                addView(TextView(context).apply { text = label; textSize = 10.5f; gravity = Gravity.CENTER })
                setOnClickListener { showTab(i) }
            }, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
    }

    private fun showTab(i: Int) {
        tab = i
        detail?.let { removeView(it) }
        detail = null
        for (k in 0 until tabBar.childCount) {
            val item = tabBar.getChildAt(k) as LinearLayout
            val color = if (k == i) C.ACCENT else C.MUTED
            (0 until item.childCount).forEach { (item.getChildAt(it) as TextView).setTextColor(color) }
        }
        content.removeAllViews()
        when (i) {
            0 -> renderScanTab()
            1 -> content.addView(scroll(historyTab()))
            2 -> content.addView(scroll(settingsTab()))
            3 -> content.addView(scroll(databaseTab()))
        }
    }

    private fun scroll(inner: View) = ScrollView(context).apply {
        isFillViewport = true
        addView(inner)
    }

    private fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18f), dp(14f), dp(18f), dp(24f))
    }

    private fun title(text: String) = TextView(context).apply {
        this.text = text
        textSize = 30f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(C.INK)
        setPadding(0, dp(4f), 0, dp(10f))
    }

    private fun heading(text: String) = TextView(context).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(C.INK)
        setPadding(0, dp(16f), 0, dp(8f))
    }

    private fun body(text: String, color: Int = C.MUTED, size: Float = 13f) = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, 1.15f)
    }

    private fun card(fill: Int = C.CARD) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        background = GradientDrawable().apply {
            cornerRadius = dp(16f).toFloat()
            setColor(fill)
            if (fill == C.CARD) setStroke(dp(1f), C.CARD_LINE)
        }
    }

    private fun button(text: String, primary: Boolean, onClick: () -> Unit) = TextView(context).apply {
        this.text = text
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(12f), dp(13f), dp(12f), dp(13f))
        setTextColor(if (primary) C.BLUE_INK else C.ACCENT)
        background = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            if (primary) setColor(C.ACCENT) else { setColor(0x1A8EC5FF); setStroke(dp(1f), C.ACCENT) }
        }
        setOnClickListener { onClick() }
    }

    private fun spaced(view: View, top: Float = 10f): View {
        view.layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
        return view
    }

    // ── Scan tab ───────────────────────────────────────────────────────────────

    private fun renderScanTab() {
        if (tab != 0) return
        content.removeAllViews()
        val col = column()
        col.addView(title("MalScan"))
        (ring.parent as? LinearLayout)?.removeView(ring)
        col.addView(ring, LinearLayout.LayoutParams(dp(190f), dp(190f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        (status.parent as? LinearLayout)?.removeView(status)
        status.textSize = 14f
        status.typeface = Typeface.DEFAULT_BOLD
        status.setTextColor(C.INK)
        status.gravity = Gravity.CENTER
        col.addView(status, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })

        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val running = MalScanEngine.running != null
        actions.addView(button(if (running) "Stop" else "Quick Scan", true) {
            if (MalScanEngine.running != null) MalScanEngine.cancel() else MalScanEngine.start(context, MalScanEngine.Kind.QUICK)
            postDelayed({ renderScanTab() }, 150)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10f) })
        actions.addView(button("Advanced Scan", false) { confirmAdvanced() }.apply { isEnabled = !running; alpha = if (running) 0.4f else 1f },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        col.addView(spaced(actions, 14f))

        // The two engines, as in the design.
        val cards = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        buildEngineCard(sandboxCard, true)
        buildEngineCard(codeCard, false)
        (sandboxCard.parent as? LinearLayout)?.removeView(sandboxCard)
        (codeCard.parent as? LinearLayout)?.removeView(codeCard)
        cards.addView(sandboxCard, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10f) })
        cards.addView(codeCard, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        col.addView(spaced(cards, 16f))

        (insights.parent as? LinearLayout)?.removeView(insights)
        col.addView(spaced(insights, 14f))
        renderInsights()

        (results.parent as? LinearLayout)?.removeView(results)
        results.orientation = LinearLayout.VERTICAL
        col.addView(spaced(results, 6f))
        renderResults()

        content.addView(scroll(col))
        onProgress(MalScanEngine.lastProgress)
    }

    private fun confirmAdvanced() {
        val root = RootShell.suPresent()
        val text = buildString {
            append("Advanced scan reads every app's code in full: it disassembles it to smali, checks it for malware and vulnerabilities")
            if (MalScanEngine.useAi) append(", and has the on-device AI read the suspicious parts")
            append(". It takes several minutes.\n\n")
            if (root) {
                append("ROOT: each app's code is also run in the isolated sandbox, and MalScan looks at what each app is connected to and at any code it has saved privately.\n\n")
                if (MalScanEngine.allowDownloads) append("DOWNLOADS ARE ALLOWED: MalScan will fetch what apps try to download (up to 5 files each) so the AI can read the payload. The servers involved will see this phone's IP address. Nothing downloaded is ever run or saved.")
                else append("Payload downloads are off (Settings). With them on, MalScan would also fetch what apps try to download.")
            } else append("No root: the behavioural sandbox does not run; apps that download their malware later are still caught by the code that does the downloading.")
        }
        AlertDialog.Builder(context).setTitle("Advanced scan").setMessage(text)
            .setPositiveButton("Start") { _, _ -> MalScanEngine.start(context, MalScanEngine.Kind.ADVANCED); postDelayed({ renderScanTab() }, 150) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun buildEngineCard(card: LinearLayout, sandbox: Boolean) {
        card.removeAllViews()
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
        val active = when (MalScanEngine.lastProgress.stage) {
            MalScanEngine.Stage.SANDBOX -> sandbox
            MalScanEngine.Stage.CODE, MalScanEngine.Stage.AI -> !sandbox
            else -> sandbox && MalScanEngine.running == null
        }
        val fill = if (active) C.BLUE_CARD else C.CARD
        val ink = if (active) C.BLUE_INK else C.INK
        val sub = if (active) 0xFF27405F.toInt() else C.MUTED
        card.background = GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(fill); if (!active) setStroke(dp(1f), C.CARD_LINE) }
        card.addView(TextView(context).apply { text = if (sandbox) "⬡" else "</>"; textSize = 26f; setTextColor(ink); gravity = Gravity.CENTER })
        card.addView(TextView(context).apply {
            text = if (sandbox) "Behavioral Sandbox" else "Code Disassembly"
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(ink); setPadding(0, dp(8f), 0, dp(2f))
        })
        val rooted = RootShell.suPresent()
        card.addView(TextView(context).apply {
            text = if (sandbox) (if (rooted) "Running in isolated environment" else "Needs root on this phone") else "Static analysis of disassembled smali code"
            textSize = 12f; setTextColor(sub)
        })
        val bullets = if (sandbox) listOf("Monitoring API calls", "Checking network activity", "File system access")
            else listOf("Identifying malware signatures", "Vulnerability scanning", "Obfuscation detection")
        bullets.forEach { card.addView(TextView(context).apply { text = "• $it"; textSize = 11.5f; setTextColor(sub); setPadding(0, dp(3f), 0, 0) }) }
    }

    private fun renderInsights() {
        insights.removeAllViews()
        insights.orientation = LinearLayout.VERTICAL
        insights.setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        insights.background = GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(C.CARD); setStroke(dp(1f), C.CARD_LINE) }
        insights.addView(TextView(context).apply { text = "Quick Scan Insights"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(C.INK); setPadding(0, 0, 0, dp(6f)) })
        val scan = lastScan
        val all = scan?.reports?.flatMap { it.findings }.orEmpty()
        fun count(category: Category) = scan?.reports?.count { r -> r.findings.any { it.category == category && it.severity.weight >= Severity.LOW.weight } }
        val rows = listOf(
            Triple("Dangerous Permissions", "e.g. location, contacts, SMS", count(Category.PERMISSION)),
            Triple("Suspicious API Calls", "e.g. SmsManager, device admin, exec", count(Category.API)),
            Triple("Data Flow Analysis", "personal data → outbound connections", count(Category.DATA_FLOW)),
            Triple("Embedded URLs", "phishing, command servers, payload hosts", count(Category.URL)),
            Triple("Native Libraries Analysis", ".so files, packers, anti-analysis", count(Category.NATIVE)),
            Triple("Hidden & Downloaded Code", "droppers, class loaders, packed code", count(Category.DYNAMIC_CODE)),
            Triple("Device Settings", "accessibility, admins, certificates", scan?.device?.count { it.severity.weight >= Severity.LOW.weight }),
        ) + if (MalScanEngine.mvtEnabled) listOf(Triple("Mobile Verification Toolkit", "Pegasus, Predator and other known spyware", scan?.mvt?.count { it.severity.weight >= Severity.MEDIUM.weight })) else emptyList()
        rows.forEach { (label, hint, n) ->
            insights.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(7f), 0, dp(7f))
                val done = n != null
                addView(TextView(context).apply {
                    text = if (!done) "○" else if (n == 0) "✓" else "!"
                    textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                    setTextColor(if (!done) C.MUTED else C.BG)
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (!done) 0x00000000 else if (n == 0) C.ACCENT else C.WARN); if (!done) setStroke(dp(1.5f), C.MUTED) }
                }, LinearLayout.LayoutParams(dp(22f), dp(22f)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10f), 0, 0, 0)
                    addView(TextView(context).apply { text = label; textSize = 13.5f; setTextColor(C.INK) })
                    addView(TextView(context).apply { text = hint; textSize = 11f; setTextColor(C.MUTED) })
                }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(context).apply {
                    text = when { n == null -> ""; n == 0 -> "clear"; else -> "$n app${if (n == 1) "" else "s"}" }
                    textSize = 12f; setTextColor(if (n == 0) C.GOOD else C.WARN)
                })
            })
        }
        if (all.isEmpty() && scan == null) insights.addView(body("Run a scan to fill this in.", C.MUTED, 12f))
    }

    private fun renderResults() {
        results.removeAllViews()
        val scan = lastScan ?: return
        results.addView(heading("Results · ${scan.kind.label} · ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(scan.finishedAt))}"))
        val flagged = scan.flagged
        results.addView(body(
            "${scan.reports.size} apps scanned, ${scan.cleanApps} clean, ${flagged.size} flagged." +
                (if (scan.root) " Sandbox: on (root)." else " Sandbox: off (no root)."), C.MUTED, 12.5f))
        (scan.mvt + scan.device).filter { it.severity.weight >= Severity.MEDIUM.weight }.sortedByDescending { it.severity.weight }.forEach { f ->
            results.addView(spaced(findingCard(f), 8f))
        }
        flagged.forEach { r -> results.addView(spaced(appRow(r), 8f)) }
        if (flagged.isEmpty()) results.addView(spaced(body("No app looks malicious. Remember: no scan can prove a phone is clean -- only that none of what it checks for was found.", C.MUTED, 12.5f)))
        scan.notes.forEach { results.addView(spaced(body("· $it", C.MUTED, 11.5f), 4f)) }
    }

    private fun verdictColor(v: Verdict): Int = when (v) {
        Verdict.CLEAN -> C.GOOD
        Verdict.LOW_RISK -> C.ACCENT
        Verdict.SUSPICIOUS -> C.WARN
        Verdict.MALICIOUS, Verdict.KNOWN_MALWARE -> C.BAD
    }

    private fun severityColor(s: Severity): Int = when (s) {
        Severity.INFO -> C.MUTED
        Severity.LOW -> C.ACCENT
        Severity.MEDIUM -> C.WARN
        Severity.HIGH, Severity.CRITICAL -> C.BAD
    }

    private fun appRow(r: AppReport) = card().apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(verdictColor(r.verdict)) }
        }, LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginEnd = dp(12f) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply { text = r.facts.label; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(C.INK) })
            addView(TextView(context).apply {
                text = "${r.verdict.label} · score ${r.score} · " + (r.findings.maxByOrNull { it.severity.weight }?.title ?: "")
                textSize = 12f; setTextColor(C.MUTED); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply { text = "›"; textSize = 22f; setTextColor(C.MUTED) })
        setOnClickListener { showDetail(r) }
    }

    private fun findingCard(f: Finding) = card().apply {
        addView(TextView(context).apply {
            text = "${f.severity.label.uppercase()} · ${f.category.label}"
            textSize = 10.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(severityColor(f.severity)); letterSpacing = 0.06f
        })
        addView(TextView(context).apply { text = f.title; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(C.INK); setPadding(0, dp(3f), 0, dp(3f)) })
        if (f.detail.isNotBlank()) addView(body(f.detail, C.MUTED, 12.5f))
        if (f.evidence.isNotEmpty()) addView(TextView(context).apply {
            text = f.evidence.joinToString("\n") { "· $it" }
            textSize = 11.5f; typeface = Typeface.MONOSPACE; setTextColor(0xFFC3CCE0.toInt()); setPadding(0, dp(6f), 0, 0)
        })
    }

    private fun onProgress(p: MalScanEngine.Progress) {
        val running = MalScanEngine.running != null
        ring.percent = if (running) p.percent else if (lastScan != null) 100 else 0
        ring.spinning = running
        ring.caption = when {
            running && p.current.isNotBlank() -> "Scanning \"${p.current}\"…"
            running -> p.message
            lastScan != null -> lastScan!!.worst.label
            else -> "Not scanned yet"
        }
        ring.invalidate()
        status.text = when {
            running -> (if (MalScanEngine.running == MalScanEngine.Kind.ADVANCED) "Deep Analysis in Progress… " else "Quick Scan in Progress… ") + "(${p.stage.label})"
            lastScan != null -> "Last scan: ${lastScan!!.flagged.size} flagged of ${lastScan!!.reports.size}"
            else -> "Ready"
        }
        if (tab == 0 && detail == null) {
            buildEngineCard(sandboxCard, true)
            buildEngineCard(codeCard, false)
        }
    }

    // ── App detail ─────────────────────────────────────────────────────────────

    private fun showDetail(r: AppReport) {
        detail?.let { removeView(it) }
        val col = column()
        col.addView(TextView(context).apply {
            text = "‹ Back"; textSize = 15f; setTextColor(C.ACCENT); setPadding(0, dp(4f), 0, dp(8f))
            setOnClickListener { removeView(detail); detail = null }
        })
        col.addView(TextView(context).apply { text = r.facts.label; textSize = 26f; typeface = Typeface.DEFAULT_BOLD; setTextColor(C.INK) })
        col.addView(body("${r.facts.packageName}  ${r.facts.versionName}\nFrom: ${r.facts.installer ?: "not a store (sideloaded)"}\n${r.stats}", C.MUTED, 12f))
        col.addView(TextView(context).apply {
            text = "${r.verdict.label} · score ${r.score}"
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(C.BG)
            background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(verdictColor(r.verdict)) }
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })

        r.aiSummary?.let { summary ->
            col.addView(heading("On-device AI"))
            col.addView(card(C.BLUE_CARD).apply { addView(body(summary, C.BLUE_INK, 13.5f)) })
        }

        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("App info", false) {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${r.facts.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        actions.addView(button("Freeze", false) {
            Thread {
                val ok = MalScanEngine.freeze(r.facts.packageName, true)
                post { toast(if (ok) "${r.facts.label} is suspended until you unfreeze it." else "Freezing needs Shizuku or root.") }
            }.start()
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        actions.addView(button("Uninstall", true) {
            runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${r.facts.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        col.addView(spaced(actions, 14f))
        col.addView(spaced(button("Re-scan this app in depth", false) {
            toast("Scanning ${r.facts.label}…")
            Thread {
                val fresh = MalScanEngine.scanOne(context, r.facts.packageName, MalScanEngine.Kind.ADVANCED)
                post { if (fresh != null) showDetail(fresh) else toast("Could not scan it.") }
            }.start()
        }, 8f))

        col.addView(heading("What MalScan found"))
        r.findings.sortedByDescending { it.severity.weight }.forEach { col.addView(spaced(findingCard(it), 8f)) }

        if (r.payloads.isNotEmpty()) {
            col.addView(heading("Payloads"))
            r.payloads.forEach { p -> col.addView(body("${p.kind} · ${p.origin}\nSHA-256 ${p.sha256}", 0xFFC3CCE0.toInt(), 11.5f).apply { typeface = Typeface.MONOSPACE; setPadding(0, dp(4f), 0, dp(4f)) }) }
        }
        if (r.excerpts.isNotEmpty()) {
            col.addView(heading("Code disassembly (smali)"))
            r.excerpts.forEach { x ->
                col.addView(spaced(card().apply {
                    addView(TextView(context).apply { text = x.where; textSize = 12.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(C.INK) })
                    addView(body(x.why, C.WARN, 11.5f))
                    val code = TextView(context).apply {
                        text = x.smali; textSize = 10.5f; typeface = Typeface.MONOSPACE; setTextColor(0xFFC3CCE0.toInt()); setPadding(0, dp(6f), 0, 0)
                        setHorizontallyScrolling(true)
                    }
                    addView(HorizontalScrollView(context).apply { addView(code) })
                }, 8f))
            }
        }
        if (r.apkSha256.isNotBlank()) col.addView(spaced(body("APK SHA-256\n${r.apkSha256}" + r.facts.certSha256.joinToString("") { "\nSigner $it" }, C.MUTED, 10.5f).apply { typeface = Typeface.MONOSPACE }, 18f))

        val view = scroll(col).apply { setBackgroundColor(C.BG) }
        detail = view
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            topMargin = resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else 0 }
        })
    }

    private fun toast(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()

    // ── History tab ────────────────────────────────────────────────────────────

    private fun historyTab(): View {
        val col = column()
        col.addView(title("History"))
        val history = MalScanEngine.history()
        if (history.isEmpty()) col.addView(body("No scans yet."))
        history.forEach { scan ->
            col.addView(spaced(card().apply {
                addView(TextView(context).apply {
                    text = "${scan.kind.label} · ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(scan.finishedAt))}"
                    textSize = 14.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(C.INK)
                })
                addView(body("${scan.reports.size} apps · ${scan.flagged.size} flagged · worst: ${scan.worst.label}" +
                    "\nTook ${(scan.finishedAt - scan.startedAt) / 1000}s" + if (scan.root) " · sandbox on" else "", verdictColor(scan.worst), 12.5f))
                setOnClickListener { lastScan = scan; showTab(0) }
            }, 8f))
        }
        return col
    }

    // ── Settings tab ───────────────────────────────────────────────────────────

    private fun toggle(label: String, explain: String, checked: Boolean, onChange: (CheckBox, Boolean) -> Unit): View = card().apply {
        val box = CheckBox(context).apply {
            text = label; isChecked = checked; setTextColor(C.INK); textSize = 14.5f
            buttonTintList = android.content.res.ColorStateList.valueOf(C.ACCENT)
        }
        box.setOnCheckedChangeListener { b, on -> onChange(b as CheckBox, on) }
        addView(box)
        addView(body(explain, C.MUTED, 12f).apply { setPadding(dp(32f), 0, 0, 0) })
    }

    private fun settingsTab(): View {
        val col = column()
        col.addView(title("Settings"))

        val shizukuState = when {
            ShizukuShell.permitted() -> "Shizuku is connected and Prism is approved."
            ShizukuShell.installed() -> "Shizuku is running; Prism still needs your approval."
            else -> "Shizuku is not running. Install it, start it (wireless debugging works without a computer), then tick this again."
        }
        col.addView(spaced(toggle("Run Mobile Verification Toolkit (via Shizuku)",
            "The phone adb's into itself through Shizuku and runs MVT's checks for Pegasus, Predator and other mercenary spyware: packages, processes, system properties, settings, receivers, logs, and your texts' links. $shizukuState",
            MalScanEngine.mvtEnabled) { _, on ->
            MalScanEngine.mvtEnabled = on
            if (on && !ShizukuShell.permitted()) {
                if (ShizukuShell.installed()) ShizukuShell.requestPermission { ok -> post { toast(if (ok) "Shizuku approved." else "Shizuku was not approved; MVT will use root if available.") } }
                else if (!RootShell.suPresent()) toast("Install and start Shizuku first; MVT runs once it is approved.")
            }
        }, 8f))

        col.addView(spaced(toggle("Allow the sandbox to download payloads (root only)",
            "With root, an advanced scan fetches what an app tries to download, so the payload itself can be analysed. Nothing fetched is ever run or saved; it goes straight into the isolated sandbox. The servers involved WILL see this phone's IP address, which tells a malware operator someone is looking.",
            MalScanEngine.allowDownloads) { box, on ->
            if (!on) { MalScanEngine.allowDownloads = false; return@toggle }
            if (!RootShell.suPresent()) { toast("This needs root."); box.isChecked = false; return@toggle }
            AlertDialog.Builder(context).setTitle("Let MalScan fetch payloads?")
                .setMessage("When an app tries to download code, MalScan will download it too -- up to 5 files per app, 20 MB each -- and analyse it inside the isolated sandbox, where it cannot touch your files or the network.\n\nWhat this costs: the download comes from your IP address. If the app is real spyware, its operator can see that someone fetched the payload.\n\nIt never runs what it downloads, never saves it, and refuses addresses on your own network.")
                .setPositiveButton("Allow") { _, _ -> MalScanEngine.allowDownloads = true }
                .setNegativeButton("Keep off") { _, _ -> box.isChecked = false }
                .setOnCancelListener { box.isChecked = false }
                .show()
        }, 8f))

        col.addView(spaced(toggle("Share positive hits with the meshnet",
            "When MalScan confirms malware, it sends the APK's hash and its signer's hash (never the app list, never who you are), signed with a MalScan-only key. Other devices only treat a hash as known once ${MalScanMesh.QUORUM} independent devices agree, and even then it only raises an alarm -- nothing is removed on the mesh's word.",
            MalScanMesh.enabled()) { _, on -> MalScanMesh.setEnabled(on) }, 8f))

        col.addView(spaced(toggle("Use the on-device AI",
            if (MalScanAi.available()) "Ready. The AI reads the suspicious code and explains it; it can raise an alarm but never clear one."
            else MalScanAi.unavailableReason(),
            MalScanEngine.useAi) { _, on -> MalScanEngine.useAi = on }, 8f))

        col.addView(spaced(toggle("Include system apps",
            "Off by default: system apps are signed by your phone's maker and rarely the problem, and there are hundreds.",
            MalScanEngine.includeSystem) { _, on -> MalScanEngine.includeSystem = on }, 8f))

        col.addView(heading("Mesh encryption"))
        col.addView(card().apply {
            addView(body(
                "Every mesh packet between Prism devices is encrypted and authenticated: a hybrid X25519 + Kyber-768 (ML-KEM) handshake with forward secrecy, then ChaCha20-Poly1305 per packet with replay protection.\n\n" +
                    "Secured peers: ${MeshSeal.securedPeerCount()} of ${runCatching { MeshTransport.peerCount() }.getOrDefault(0)}\n" +
                    "Sealed sent / received: ${MeshSeal.sealedSent} / ${MeshSeal.sealedReceived}\n" +
                    "Dropped: ${MeshSeal.droppedPlaintext} unencrypted, ${MeshSeal.droppedForged} forged, ${MeshSeal.droppedReplays} replayed\n" +
                    "This device's key: ${runCatching { MeshSeal.localFingerprint() }.getOrDefault("—")}\n" +
                    "Key protected by: ${MeshSeal.keyProtection()}\n\n" +
                    "Built only from standard, reviewed primitives; the protocol is tested but has not had an independent audit.",
                0xFFC3CCE0.toInt(), 12f))
        })
        col.addView(spaced(toggle("Drop unencrypted mesh packets",
            "On by default. Turn off only if a device on the mesh still runs a Prism build from before encryption.",
            com.prism.launcher.PrismSettings.getMeshSealStrict()) { _, on -> com.prism.launcher.PrismSettings.setMeshSealStrict(on) }, 8f))

        col.addView(heading("What MalScan cannot do"))
        col.addView(body("It runs as an app, so spyware hidden in the operating system or the modem (as Pegasus is) is only visible through the traces MVT looks for. A clean scan means none of what MalScan checks for was found -- not that the phone is clean. Malware that waits, or checks whether it is being watched, may stay quiet in the sandbox.", C.MUTED, 12.5f))
        return col
    }

    // ── Threat database tab ────────────────────────────────────────────────────

    private fun databaseTab(): View {
        val col = column()
        col.addView(title("Threat Database"))
        val count = MalScanIntel.mvtIndicators().size
        val updated = MalScanIntel.mvtUpdatedAt()
        col.addView(card().apply {
            addView(TextView(context).apply { text = "Published spyware indicators"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(C.INK) })
            addView(body(
                if (count == 0) "Not downloaded yet." else "$count indicators · updated ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(updated))}" +
                    "\nFrom Amnesty International, Citizen Lab and the MVT project: Pegasus, Predator, RCS Lab, Hermit and more.",
                C.MUTED, 12.5f))
            addView(spaced(button(if (count == 0) "Download indicators" else "Update indicators", true) {
                AlertDialog.Builder(context).setTitle("Download indicators?")
                    .setMessage("This fetches the public indicator files from GitHub (raw.githubusercontent.com). It is MalScan's only network request, it sends nothing about this phone, and GitHub sees only that this IP downloaded public files.")
                    .setPositiveButton("Download") { _, _ ->
                        toast("Downloading indicators…")
                        Thread {
                            val result = runCatching { MalScanIntel.refreshMvt({ url -> httpText(url) }) }
                            post {
                                toast(result.fold({ "Updated: $it indicators." }, { "Failed: ${it.message}" }))
                                if (tab == 3) showTab(3)
                            }
                        }.start()
                    }.setNegativeButton("Cancel", null).show()
            }, 10f))
        })

        col.addView(heading("Reported over the meshnet"))
        val mesh = MalScanMesh.summary()
        if (mesh.isEmpty()) col.addView(body("Nothing yet. Reports arrive as other MalScan devices on your meshnet confirm malware.", C.MUTED, 12.5f))
        mesh.take(60).forEach { a ->
            col.addView(spaced(card().apply {
                val agreed = a.reporters >= MalScanMesh.QUORUM
                addView(TextView(context).apply {
                    text = (if (agreed) "AGREED · " else "PENDING · ") + "${a.reporters} device${if (a.reporters == 1) "" else "s"} · ${if (a.type == "cert") "signing key" else "APK"}"
                    textSize = 10.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(if (agreed) C.BAD else C.WARN)
                })
                addView(body(a.value, 0xFFC3CCE0.toInt(), 10.5f).apply { typeface = Typeface.MONOSPACE })
                a.reasons.take(2).forEach { addView(body(it, C.MUTED, 12f)) }
            }, 8f))
        }
        col.addView(spaced(button("Ask the mesh for its reports", false) { MalScanMesh.requestSync(); toast("Asked. Reports arrive over the next minute.") }, 10f))

        col.addView(heading("Found on this phone"))
        val local = MalScanIntel.localHits()
        if (local.isEmpty()) col.addView(body("None.", C.MUTED, 12.5f))
        local.reversed().forEach { h -> col.addView(spaced(body("${h.label} (${h.packageName}) · ${h.verdict}\n${h.sha256}", C.MUTED, 11.5f).apply { typeface = Typeface.MONOSPACE }, 6f)) }
        return col
    }

    private fun httpText(url: String): String? = runCatching {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        try { if (c.responseCode in 200..299) c.inputStream.bufferedReader().readText() else null } finally { c.disconnect() }
    }.getOrNull()

    // ── The ring ───────────────────────────────────────────────────────────────

    private class Ring(context: Context) : View(context) {
        var percent = 0
        var caption = ""
        var spinning = false
        private val density = resources.displayMetrics.density
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 11f * density; color = 0xFF263049.toInt() }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 11f * density; strokeCap = Paint.Cap.ROUND; color = 0xFFA9D2FF.toInt() }
        private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 38f * density; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFC3CCE0.toInt(); textSize = 11.5f * density; textAlign = Paint.Align.CENTER }
        private val spin = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; strokeCap = Paint.Cap.ROUND; color = 0xFFC3CCE0.toInt() }
        private val box = RectF()

        override fun onDraw(canvas: Canvas) {
            val pad = 10f * density
            box.set(pad, pad, width - pad, height - pad)
            canvas.drawArc(box, 0f, 360f, false, track)
            canvas.drawArc(box, -90f, 360f * percent / 100f, false, arc)
            val cx = width / 2f
            canvas.drawText("$percent%", cx, height / 2f + 4f * density, big)
            val lines = wrap(caption, width * 0.62f)
            lines.forEachIndexed { i, line -> canvas.drawText(line, cx, height / 2f + (24f + i * 14f) * density, small) }
            if (spinning) {
                val r = 7f * density
                val cy = height / 2f + (34f + lines.size * 14f) * density
                val start = (System.currentTimeMillis() % 1000L) * 0.36f
                canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), start, 270f, false, spin)
                postInvalidateOnAnimation()
            }
        }

        private fun wrap(text: String, max: Float): List<String> {
            val out = ArrayList<String>()
            var line = ""
            text.split(' ').forEach { word ->
                val next = if (line.isEmpty()) word else "$line $word"
                if (small.measureText(next) > max && line.isNotEmpty()) { out += line; line = word } else line = next
            }
            if (line.isNotEmpty()) out += line
            return out.take(3)
        }
    }
}
