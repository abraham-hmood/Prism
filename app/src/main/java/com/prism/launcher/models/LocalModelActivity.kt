package com.prism.launcher.models

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.PrismSettings
import com.prism.launcher.music.MusicModels
import com.prism.launcher.nora.IosUi
import com.prism.launcher.podcasts.portrait.FaceModels
import com.prism.launcher.quant.QuantTarget
import com.prism.launcher.quant.QuantizationService
import com.prism.launcher.video.VideoModels
import java.io.File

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
        const val VIDEO = "video"
        const val IMAGE = "image"

        /** A downloadable checkpoint from Prism's image catalog, as opposed to an imported file. */
        const val IMAGE_MODEL = "image_model"

        fun open(context: Context, kind: String, id: String) {
            context.startActivity(Intent(context, LocalModelActivity::class.java).putExtra(EXTRA_KIND, kind).putExtra(EXTRA_ID, id))
        }

        /** The one-line summary a settings row shows. */
        fun summary(kind: String, id: String): String {
            val spec = spec(kind, id) ?: return ""
            val p = spec.progress()
            return when {
                p != null && !p.finished -> buildString {
                    append("Downloading… ").append((p.fraction * 100).toInt()).append('%')
                    if (p.layerText.isNotBlank()) append(" · ").append(p.layerText)
                }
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
            VIDEO -> com.prism.launcher.video.VideoModels.find(id)?.let { v ->
                val gb = v.memoryBytes / 1_073_741_824L
                Spec(v.name, v.tagline, v.about + " · " + v.mode.label + " · ${v.width}×${v.height}, ${v.frames} frames at ${v.fps} fps · wants about $gb GB of memory.",
                    v.license, v.home, v.approxBytes,
                    { com.prism.launcher.video.VideoModels.isInstalled(v) }, { com.prism.launcher.video.VideoModels.download(v) },
                    { ModelDownloads.cancel(v.key) }, { com.prism.launcher.video.VideoModels.uninstall(v) },
                    { com.prism.launcher.video.VideoModels.progress(v) }, { com.prism.launcher.video.VideoModels.isActive(v) },
                    { com.prism.launcher.video.VideoModels.activate(v) },
                    "Use as VideoCraft's video model",
                    "VideoCraft draws every shot of a film as one clip with the active video model, on this device.")
            }
            // A catalog image checkpoint. Its quantisation card lists only the files the
            // repository publishes: Prism never rewrites these on the device, because
            // stable-diffusion.cpp cannot read the packed safetensors layout the quantiser writes.
            IMAGE_MODEL -> com.prism.launcher.image.ImageModels.find(id)?.let { m ->
                val megapixels = "${m.width}×${m.height}"
                Spec(
                    m.name, m.tagline,
                    m.about + " · " + megapixels + " · ${m.steps} steps at cfg ${m.guidance} · " +
                        "wants about ${m.memoryBytes / 1_073_741_824L} GB of memory.",
                    m.license, m.home, m.approxBytes,
                    { com.prism.launcher.image.ImageModels.isInstalled(m) },
                    { com.prism.launcher.image.ImageModels.download(m) },
                    { ModelDownloads.cancel(m.key) },
                    { com.prism.launcher.image.ImageModels.uninstall(m) },
                    { com.prism.launcher.image.ImageModels.progress(m) },
                    { com.prism.launcher.image.ImageModels.isActive(m) },
                    { com.prism.launcher.image.ImageModels.activate(m) },
                    "Use for image generation",
                    "ImageCraft, VideoCraft keyframes and the Models page draw with the active image model.",
                )
            }
            IMAGE -> PrismSettings.getImportedModels()
                .firstOrNull { it.path == id && it.type == PrismSettings.MODEL_TYPE_IMAGE }
                ?.let { m ->
                    val file = File(m.path)
                    Spec(
                        m.displayName,
                        "Imported image model",
                        "A diffusion checkpoint on this device. Its quantisation levels come from the " +
                            "file's own container, and a quantised copy is written beside it.",
                        "See the model's own licence",
                        "",
                        file.length().coerceAtLeast(1L),
                        { file.isFile },
                        { },
                        { },
                        null,
                        { null },
                        { PrismSettings.getLocalImageModelPath() == m.path },
                        {
                            // A file Prism rewrote is an export, not a checkpoint sd.cpp can open.
                            // Refusing it here is the difference between a clear message now and a
                            // render that fails natively later. The message is shown by
                            // [onActivate], which has the activity context this builder lacks.
                            if (!com.prism.launcher.image.ImageModels.isCompatible(file)) {
                                false
                            } else {
                                PrismSettings.setLocalImageModelPath(m.path)
                                PrismSettings.setImageEngineId(
                                    com.prism.launcher.messaging.ImageGeneration.engineIdForActiveModel().orEmpty()
                                )
                                true
                            }
                        },
                        "Use for image generation",
                        "ImageCraft draws with the active image model.",
                    )
                }
            else -> null
        }
    }

    private lateinit var spec: Spec
    private lateinit var modelKind: String
    private lateinit var modelId: String
    private lateinit var status: TextView
    private lateinit var downloadRow: TextView
    private lateinit var activeRow: TextView
    private var removeRow: TextView? = null
    private var quantSpinner: Spinner? = null
    private var quantNote: TextView? = null
    private var quantFooter: TextView? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val listener: () -> Unit = { handler.post { if (!isFinishing) refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        modelKind = intent.getStringExtra(EXTRA_KIND).orEmpty()
        modelId = intent.getStringExtra(EXTRA_ID).orEmpty()
        spec = spec(modelKind, modelId) ?: run { finish(); return }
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

        addQuantisationSection(content)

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
        if (spec.home.isNotBlank()) {
            about.addView(IosUi.hairline(this))
            about.addView(row("Model page", spec.home) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(spec.home))) }
            })
        }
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
            else -> {
                val problem = if (modelKind == IMAGE &&
                    !com.prism.launcher.image.ImageModels.isCompatible(File(modelId))
                ) {
                    "${File(modelId).name} is a Prism export, not a checkpoint " +
                        "stable-diffusion.cpp can load."
                } else {
                    "${spec.title} could not be activated."
                }
                Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
            }
        }
        refresh()
    }

    /**
     * The per-model quantisation card.
     *
     * VIDEO models download a GGUF transformer from a repository that publishes several
     * quantisations, so the dropdown chooses which FILE to fetch. An IMAGE model is already on
     * disk, so the dropdown chooses the level for a quantised COPY -- the source is never
     * rewritten, and the result is added to Models by [QuantizationService].
     */
    private fun addQuantisationSection(content: LinearLayout) {
        when (modelKind) {
            IMAGE -> {
                val file = File(modelId)
                val levels = QuantTarget.forSource(file)
                content.addView(IosUi.sectionHeader(this, "QUANTISATION"))
                val card = IosUi.card(this)
                if (levels.isEmpty()) {
                    card.addView(hint(
                        "This checkpoint is not a GGUF, safetensors or ONNX file, so the quantiser " +
                            "cannot read it. Import one of those containers to quantise it."
                    ))
                } else {
                    val labels = levels.map { target ->
                        target.label + if (target.available) "" else " · unavailable"
                    }
                    var chosen = levels.indexOfFirst { it.available }.coerceAtLeast(0)
                    card.addView(quantChooser("Quantisation to create", labels, chosen) { index ->
                        chosen = index
                    })
                    card.addView(IosUi.hairline(this))
                    card.addView(row("Quantise to selected level", "Adds the quantised copy to your models") {
                        val target = levels.getOrNull(chosen)
                        if (target == null || !target.available) {
                            Toast.makeText(
                                this,
                                target?.unavailableReason ?: "That quantisation is unavailable",
                                Toast.LENGTH_LONG,
                            ).show()
                        } else {
                            QuantizationService.start(this, file, target)
                            Toast.makeText(
                                this,
                                "Quantising ${file.name} to ${target.fileSuffix}…",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    })
                }
                content.addView(card)
                content.addView(IosUi.sectionFooter(
                    this,
                    "The source file is left untouched. Quantising runs in the background and adds " +
                        "the result to the Models page."
                ))
            }
            VIDEO -> {
                val model = VideoModels.find(modelId) ?: return
                downloadQuantisation(content, VideoModels.quantLevels(model), VideoModels.selectedQuant(model)) {
                    VideoModels.setQuant(model, it)
                }
            }
            IMAGE_MODEL -> {
                val model = com.prism.launcher.image.ImageModels.find(modelId) ?: return
                // The catalog's checkpoints are single full-precision files. The section is still
                // present, with the one honest choice, so the page has the same shape as a video
                // model page without offering a level that would write an unloadable container.
                // [ImageModels.quantLevels] hides the twelve on-device levels for that reason.
                downloadQuantisation(
                    content,
                    com.prism.launcher.image.ImageModels.quantLevels(model),
                    com.prism.launcher.image.ImageModels.selectedQuant(model),
                ) { com.prism.launcher.image.ImageModels.setQuant(model, it) }
            }
            MUSIC -> {
                val engine = MusicModels.find(modelId) ?: return
                downloadQuantisation(
                    content, MusicModels.quantLevels(engine), MusicModels.selectedQuant(engine),
                ) { MusicModels.setQuant(engine, it) }
            }
            FACE -> {
                val model = FaceModels.find(modelId) ?: return
                downloadQuantisation(
                    content, FaceModels.quantLevels(model), FaceModels.selectedQuant(model),
                ) { FaceModels.setQuant(model, it) }
            }
        }
    }

    /**
     * The download-time quantisation card, shared by video, music, face and image models.
     *
     * Published builds filter the download plan; a repository with one build still gets the
     * on-device levels from [DownloadVariants.onDeviceLevels], except where the runtime cannot load
     * Prism's rewritten layout. "No quantization" is always the first choice, and the dropdown is
     * never replaced by an explanatory paragraph.
     */
    private fun downloadQuantisation(
        content: LinearLayout,
        levels: List<String>,
        selected: String,
        onSelect: (String) -> Unit,
    ) {
        content.addView(IosUi.sectionHeader(this, "QUANTISATION"))
        val card = IosUi.card(this)
        // THE DROPDOWN IS ALWAYS PRESENT. A repository that publishes one build used to replace
        // the spinner with a paragraph saying there was nothing to choose; that also hid the
        // on-device levels Prism can apply itself. "No quantization" is a real choice now, and a
        // single-build model can still be quantised while it downloads.
        val options = (listOf(DownloadVariants.NONE) + levels).distinct()
        val chosen = options.indexOf(selected).coerceAtLeast(0)
        card.addView(
            quantChooser(
                "Quantisation to download", options.map { quantLabel(it) }, chosen, enabled = !spec.installed(),
            ) { index ->
                onSelect(options[index])
                refresh()
            }
        )
        content.addView(card)
        quantFooter = IosUi.sectionFooter(this, "")
        content.addView(quantFooter)
        refreshQuantAvailability(spec.installed())
    }

    private fun quantLabel(level: String): String = when (level) {
        DownloadVariants.NONE -> "No quantization"
        DownloadVariants.FULL -> "Full precision"
        else -> level
    }

    /**
     * The dropdown follows the download itself. The card is built once in [onCreate], so removing a
     * download used to leave it greyed out until the page was closed and reopened; every [refresh]
     * -- including the one the Remove button runs -- now re-enables it.
     */
    private fun refreshQuantAvailability(installed: Boolean) {
        // IMAGE_MODEL is not exempt any more: its quantisation is a real download choice now, so
        // the spinner has to disable once the files are on disk exactly as the video page's does.
        // The imported-image page (IMAGE) never assigns quantSpinner, so it falls out below.
        val spinner = quantSpinner ?: return
        val editable = !installed
        spinner.isEnabled = editable
        spinner.alpha = if (editable) 1f else 0.45f
        quantNote?.visibility = if (editable) View.GONE else View.VISIBLE
        quantFooter?.text = when {
            !editable -> "Downloaded. Remove it and the quantisation becomes editable again."
            // An image checkpoint is never rewritten on the device: the file that ships is the
            // only one sd.cpp can load, so saying otherwise would promise a broken download.
            modelKind == IMAGE_MODEL ->
                "Only the builds the repository publishes are listed. Image checkpoints are never " +
                    "quantised on the device, because stable-diffusion.cpp cannot read Prism's " +
                    "packed safetensors layout."
            else ->
                "The chosen build is fetched next. On a model with no published alternatives, a level " +
                    "other than No quantization is applied on-device to each quantisable file before " +
                    "the next file is downloaded."
        }
    }

    /** The build the next download would fetch, shown under the page's Download row. */
    private fun plannedQuant(): String {
        val level = when (modelKind) {
            VIDEO -> VideoModels.find(modelId)?.let { VideoModels.selectedQuant(it) }
            IMAGE_MODEL -> com.prism.launcher.image.ImageModels.find(modelId)
                ?.let { com.prism.launcher.image.ImageModels.selectedQuant(it) }
            MUSIC -> MusicModels.find(modelId)?.let { MusicModels.selectedQuant(it) }
            FACE -> FaceModels.find(modelId)?.let { FaceModels.selectedQuant(it) }
            else -> null
        }.orEmpty()
        return if (level.isBlank()) "" else quantLabel(level)
    }

    /** A titled dropdown, styled like the rows around it. */
    private fun quantChooser(
        title: String,
        options: List<String>,
        selected: Int,
        enabled: Boolean = true,
        onSelected: (Int) -> Unit,
    ): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val h = IosUi.dp(this@LocalModelActivity, 16f)
            setPadding(h, IosUi.dp(this@LocalModelActivity, 12f), h, IosUi.dp(this@LocalModelActivity, 12f))
        }
        column.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(IosUi.label(this@LocalModelActivity))
        })
        val adapter = object : ArrayAdapter<String>(
            this, android.R.layout.simple_spinner_item, options,
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                (view as? TextView)?.setTextColor(IosUi.label(this@LocalModelActivity))
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent)
                (view as? TextView)?.setTextColor(IosUi.label(this@LocalModelActivity))
                return view
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        val spinner = com.prism.launcher.PrismSpinner(this).apply {
            this.adapter = adapter
            setSelection(selected.coerceIn(0, options.lastIndex.coerceAtLeast(0)))
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    onSelected(position)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        column.addView(spinner)
        quantSpinner = spinner
        // The note is always built and only hidden: the dropdown is disabled while a model is
        // downloaded and has to come back to life the moment the download is removed, which is a
        // refresh of this card rather than a rebuild of the page.
        quantNote = TextView(this).apply {
            text = "Remove the download first to change it."
            textSize = 12f
            setTextColor(IosUi.secondaryLabel(this@LocalModelActivity))
            setPadding(0, IosUi.dp(this@LocalModelActivity, 4f), 0, 0)
            visibility = if (enabled) View.GONE else View.VISIBLE
        }
        column.addView(quantNote)
        return column
    }

    private fun hint(text: String): View = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(IosUi.secondaryLabel(this@LocalModelActivity))
        val h = IosUi.dp(this@LocalModelActivity, 16f)
        setPadding(h, IosUi.dp(this@LocalModelActivity, 12f), h, IosUi.dp(this@LocalModelActivity, 12f))
        setLineSpacing(0f, 1.15f)
    }

    private fun refresh() {
        val p = spec.progress()
        val installed = spec.installed()
        val (title, detail) = when {
            p != null && !p.finished -> ("Downloading — ${(p.fraction * 100).toInt()}%" +
                if (p.layerText.isNotBlank()) " · ${p.layerText}" else "") to
                "${formatBytes(p.done)} of ${formatBytes(p.total)} · ${p.file}" +
                if (p.layerCount > 0) "\n${p.layerText} · ${p.layerLabel}" else ""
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
        }, plannedQuant())
        downloadRow.alpha = if (installed && (p == null || p.finished)) 0.45f else 1f
        removeRow?.visibility = if (installed) android.view.View.VISIBLE else android.view.View.GONE
        refreshQuantAvailability(installed)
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
