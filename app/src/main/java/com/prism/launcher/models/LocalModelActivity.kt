package com.prism.launcher.models

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.music.MusicModels
import com.prism.launcher.nora.IosUi
import com.prism.launcher.podcasts.portrait.FaceModels

/**
 * One downloadable model -- a face model for Podcasts' talking portraits, or a music generator for
 * MusicCraft -- on a page of its own: what it is, its download (with progress, cancel and remove),
 * and the switch that makes it the active one.
 */
class LocalModelActivity : PrismBaseActivity() {

    companion object {
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_ID = "id"
        const val FACE = "face"
        const val MUSIC = "music"

        fun open(context: Context, kind: String, id: String) {
            context.startActivity(Intent(context, LocalModelActivity::class.java).putExtra(EXTRA_KIND, kind).putExtra(EXTRA_ID, id))
        }

        /** The one-line summary a settings row shows. */
        fun summary(kind: String, id: String): String {
            val spec = spec(kind, id) ?: return ""
            val p = spec.progress()
            return when {
                p != null && !p.finished -> "Downloading… ${(p.fraction * 100).toInt()}%"
                spec.active() -> "Active · " + spec.tagline
                spec.installed() -> "Installed · " + spec.tagline
                else -> spec.tagline
            }
        }

        private class Spec(
            val title: String, val tagline: String, val about: String, val license: String, val home: String, val bytes: Long,
            val installed: () -> Boolean, val download: () -> Unit, val cancel: () -> Unit, val remove: (() -> Unit)?,
            val progress: () -> ModelDownloads.Progress?, val active: () -> Boolean, val activate: () -> Boolean,
            val activeLabel: String, val activeFooter: String,
        )

        private fun spec(kind: String, id: String): Spec? = when (kind) {
            FACE -> FaceModels.find(id)?.let { m ->
                Spec(m.name, m.tagline, m.about, m.license, m.home, m.approxBytes,
                    { FaceModels.isInstalled(m) }, { FaceModels.download(m) }, { ModelDownloads.cancel(m.key) },
                    if (m == FaceModels.MEDIAPIPE) null else ({ FaceModels.uninstall(m) }),
                    { FaceModels.progress(m) }, { FaceModels.active() == m }, { FaceModels.activate(m) },
                    "Use for talking portraits",
                    "Podcasts build every host's talking portrait with the active face model. Portraits are rebuilt the next time they are shown.")
            }
            MUSIC -> MusicModels.find(id)?.let { e ->
                Spec(e.name, e.tagline, e.about + " · " + e.kind.label + " · up to ${e.maxSeconds / 60} minutes a song.", e.license, e.home, e.approxBytes,
                    { MusicModels.isInstalled(e) }, { MusicModels.download(e) }, { ModelDownloads.cancel(e.key) }, { MusicModels.uninstall(e) },
                    { MusicModels.progress(e) }, { MusicModels.isActive(e) }, { MusicModels.activate(e) },
                    "Use as the active music model",
                    "MusicCraft composes with the active music model, VideoCraft scores with it, and the Models page lists it under Audio Generation.")
            }
            else -> null
        }
    }

    private lateinit var spec: Spec
    private lateinit var status: TextView
    private lateinit var downloadRow: TextView
    private lateinit var activeRow: TextView
    private var removeRow: TextView? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val listener: () -> Unit = { handler.post { if (!isFinishing) refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        spec = spec(intent.getStringExtra(EXTRA_KIND).orEmpty(), intent.getStringExtra(EXTRA_ID).orEmpty()) ?: run { finish(); return }
        title = spec.title
        val scroll = ScrollView(this).apply { setBackgroundColor(IosUi.groupedBackground(this@LocalModelActivity)); isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = IosUi.dp(this@LocalModelActivity, 16f)
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(scroll)

        content.addView(IosUi.sectionHeader(this, "MODEL"))
        val card = IosUi.card(this)
        status = row("", "") {}
        card.addView(status)
        card.addView(IosUi.hairline(this))
        downloadRow = row("Download", "") { onDownload() }
        downloadRow.setTextColor(IosUi.accent(this))
        card.addView(downloadRow)
        spec.remove?.let { remove ->
            card.addView(IosUi.hairline(this))
            removeRow = row("Remove download", "Frees the space; it can be downloaded again") {
                com.prism.launcher.theme.PrismDialogs.Builder(this)
                    .setTitle("Remove ${spec.title}?")
                    .setMessage("The downloaded files are deleted.")
                    .setPositiveButton("Remove") { _, _ -> remove(); refresh() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }.also { it.setTextColor(IosUi.destructive(this)); card.addView(it) }
        }
        content.addView(card)
        content.addView(IosUi.sectionFooter(this, "About ${formatBytes(spec.bytes)}. Licence: ${spec.license}."))

        content.addView(IosUi.sectionHeader(this, "ACTIVE"))
        val active = IosUi.card(this)
        activeRow = row(spec.activeLabel, "") { onActivate() }
        active.addView(activeRow)
        content.addView(active)
        content.addView(IosUi.sectionFooter(this, spec.activeFooter))

        content.addView(IosUi.sectionHeader(this, "ABOUT"))
        val about = IosUi.card(this)
        about.addView(TextView(this).apply {
            text = spec.about
            textSize = 14f
            setTextColor(IosUi.label(this@LocalModelActivity))
            val h = IosUi.dp(this@LocalModelActivity, 16f); val v = IosUi.dp(this@LocalModelActivity, 12f)
            setPadding(h, v, h, v)
            setLineSpacing(0f, 1.15f)
        })
        about.addView(IosUi.hairline(this))
        about.addView(row("Model page", spec.home) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(spec.home))) }
        })
        content.addView(about)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (!::spec.isInitialized) return
        ModelDownloads.addListener(listener)
        refresh()
    }

    override fun onPause() {
        if (::spec.isInitialized) ModelDownloads.removeListener(listener)
        super.onPause()
    }

    private fun onDownload() {
        val p = spec.progress()
        when {
            p != null && !p.finished -> { spec.cancel(); Toast.makeText(this, "Stopping the download…", Toast.LENGTH_SHORT).show() }
            spec.installed() -> Toast.makeText(this, "${spec.title} is already downloaded.", Toast.LENGTH_SHORT).show()
            else -> { spec.download(); handler.postDelayed({ refresh() }, 300) }
        }
        refresh()
    }

    private fun onActivate() {
        when {
            spec.active() -> Toast.makeText(this, "${spec.title} is already active.", Toast.LENGTH_SHORT).show()
            !spec.installed() -> Toast.makeText(this, "Download ${spec.title} first.", Toast.LENGTH_LONG).show()
            spec.activate() -> Toast.makeText(this, "${spec.title} is now active.", Toast.LENGTH_SHORT).show()
        }
        refresh()
    }

    private fun refresh() {
        val p = spec.progress()
        val installed = spec.installed()
        val (title, detail) = when {
            p != null && !p.finished -> "Downloading — ${(p.fraction * 100).toInt()}%" to "${formatBytes(p.done)} of ${formatBytes(p.total)} · ${p.file}"
            p?.error != null && !installed -> "Download failed" to p.error.orEmpty()
            installed -> "Installed" to spec.tagline
            else -> "Not downloaded" to spec.tagline
        }
        setRow(status, title, detail)
        setRow(downloadRow, when {
            p != null && !p.finished -> "Cancel download"
            installed -> "Downloaded"
            p?.error != null -> "Try again"
            else -> "Download"
        }, "")
        downloadRow.alpha = if (installed && (p == null || p.finished)) 0.45f else 1f
        removeRow?.visibility = if (installed) android.view.View.VISIBLE else android.view.View.GONE
        setRow(activeRow, if (spec.active()) "${spec.activeLabel}  ✓" else spec.activeLabel,
            if (spec.active()) "This is the active one" else if (installed) "Tap to make it active" else "Download it first")
        activeRow.setTextColor(if (spec.active()) IosUi.accent(this) else IosUi.label(this))
    }

    private fun row(title: String, detail: String, onClick: () -> Unit): TextView = TextView(this).apply {
        textSize = 16f
        setTextColor(IosUi.label(this@LocalModelActivity))
        val h = IosUi.dp(this@LocalModelActivity, 16f); val v = IosUi.dp(this@LocalModelActivity, 14f)
        setPadding(h, v, h, v)
        isClickable = true
        setOnClickListener { onClick() }
        setRow(this, title, detail)
    }

    private fun setRow(row: TextView, title: String, detail: String) {
        val text = android.text.SpannableStringBuilder(title)
        if (detail.isNotEmpty()) {
            text.append("\n").append(detail)
            text.setSpan(android.text.style.ForegroundColorSpan(IosUi.secondaryLabel(this)), title.length + 1, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(android.text.style.RelativeSizeSpan(0.82f), title.length + 1, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        row.text = text
    }

    private fun formatBytes(b: Long): String = when {
        b >= 1_073_741_824L -> "%.1f GB".format(b / 1_073_741_824.0)
        b >= 1_048_576L -> "${b / 1_048_576L} MB"
        else -> "${b / 1024} KB"
    }
}
