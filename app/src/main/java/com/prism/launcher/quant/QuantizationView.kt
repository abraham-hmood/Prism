package com.prism.launcher.quant

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.PrismSettings
import com.prism.launcher.quant.LittleBitCheckpoint
import com.prism.launcher.models.InstalledModels
import com.prism.launcher.nora.IosUi
import java.io.File

/**
 * The quantisation half of the models page: pick a model, pick a level, run it.
 *
 * ## Two lists of options, not a spinner each
 *
 * Both lists are short, every option should be readable without a tap, and the mutual exclusion is
 * the point -- one model, one target. The model list is a `RadioGroup`. THE LEVEL LIST IS NOT: the
 * group retains its checked id when its children are removed, and `check()` is a no-op when the next
 * answer happens to share that id, so rebuilding it for another file could leave every row
 * unchecked. The levels are plain rows whose checked state comes from [checkedLevel] on every
 * rebuild instead.
 *
 * ## Built in code
 *
 * The lists are generated from [PrismSettings.getImportedModels] and [Level], both of which change --
 * models as the user imports them, levels if another is added to the quantiser. An XML layout would
 * have to be kept in step by hand with an enum that already knows its own contents.
 *
 * ## It shows what the run is doing, not that something is happening
 *
 * The progress figure comes from [QuantizationService]'s state, which measures the output file
 * growing. When a run is in flight the page reattaches to it: the service holds the state
 * process-wide, so swiping away and back finds the same run rather than an idle screen.
 */
class QuantizationView(context: Context) : FrameLayout(context) {

    private val modelGroup = RadioGroup(context)
    private val tabRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }

    // SCROLLABLE RATHER THAN WRAPPED. A model can have four files (Stable Audio 3 has a text
    // encoder, a DiT and two VAEs), and at the larger font scales a fixed row broke "VAE decoder"
    // across two lines, which made the tabs look like two different heights. One line each, and the
    // row scrolls sideways when they do not all fit.
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(
            tabRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
    }
    private val tabCard = IosUi.card(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(tabScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // THE TABS BELONG TO THE HEADER THEY SIT UNDER, not to the model list above them. A gap on
        // both sides of the row separates the QUANTISATION header, the file tabs and the level list
        // into one readable section instead of three cards stacked with no grouping.
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = IosUi.dp(context, 8f)
            bottomMargin = IosUi.dp(context, 8f)
        }
    }
    private val levelList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    /**
     * LittleBit's two numbers, shown when a LittleBit level is selected: the bits per weight of the factored layers
     * (the papers' 1.0 / 0.8 / 0.7 / 0.55 / 0.3 / 0.1) and, for LittleBit-2, the Joint-ITQ iterations (paper: 50).
     * Both are process-wide settings that the next LittleBit run reads.
     */
    private val littleBitBpw = numberField(PrismSettings.getLittleBitBpw().toString(), decimal = true) { text ->
        text.toDoubleOrNull()?.takeIf { it in 0.05..2.0 }?.let { PrismSettings.setLittleBitBpw(it) }
    }
    private val littleBitItq = numberField(PrismSettings.getLittleBitItqIterations().toString(), decimal = false) { text ->
        text.toIntOrNull()?.takeIf { it in 0..500 }?.let { PrismSettings.setLittleBitItqIterations(it) }
    }
    private val littleBitItqRow = labelled("Joint-ITQ iterations (LittleBit-2; the paper uses 50)", littleBitItq)
    private val littleBitCard = IosUi.card(context).apply {
        addView(labelled("Bits per weight for the factored layers (0.1–1.0; the papers' sweet spot is 0.3–0.55)", littleBitBpw))
        addView(littleBitItqRow)
        addView(TextView(context).apply {
            text = "LittleBit runs on the CPU. Rank per layer follows the paper (r = (B·N − 32(d_in+d_out)) / " +
                "2(d_in+d_out+16)), with 4× rank for K and V on grouped-query models. Without the paper's " +
                "quantisation-aware training, which needs data-centre GPUs, expect heavily degraded answers."
            textSize = 12f
            setTextColor(IosUi.secondaryLabel(context))
            val h = IosUi.dp(context, 16f)
            setPadding(h, 0, h, IosUi.dp(context, 12f))
        })
        visibility = View.GONE
    }

    /**
     * Training, directly under the quantisation it belongs to.
     *
     * The switch is what turns a LittleBit quantisation into the papers' algorithm rather than only
     * their initialisation. It is deliberately a separate decision: quantising takes minutes, while
     * training takes hours and distils from the model being quantised, so a run should never start just
     * because a level was selected.
     *
     * `Distill from the active model` and the dataset are alternative sources of the same training
     * text.
     * Ticking distillation disables the dataset button -- running both would weight whichever corpus
     * happened to be larger, which is not a choice the user made.
     */
    var onImportDatasetRequested: (() -> Unit)? = null

    private val trainCheck = android.widget.CheckBox(context).apply {
        text = "Train after quantising (QAT + distillation)"
        textSize = 15f
        setTextColor(IosUi.label(context))
        buttonTintList = android.content.res.ColorStateList.valueOf(IosUi.accent(context))
        isChecked = PrismSettings.getLittleBitTrain()
        setOnClickListener {
            PrismSettings.setLittleBitTrain(isChecked)
            updateLittleBitTraining()
        }
    }

    private val distillCheck = android.widget.CheckBox(context).apply {
        text = "Distill from the active model (no dataset)"
        textSize = 15f
        setTextColor(IosUi.label(context))
        buttonTintList = android.content.res.ColorStateList.valueOf(IosUi.accent(context))
        isChecked = PrismSettings.getLittleBitDistill()
        visibility = View.GONE
        setOnClickListener {
            PrismSettings.setLittleBitDistill(isChecked)
            updateLittleBitTraining()
        }
    }

    private val datasetButton = IosUi.tintedButton(context, "Import text / parquet / audio / speech / video / image dataset…")
        .apply {
            visibility = View.GONE
            setOnClickListener { onImportDatasetRequested?.invoke() }
        }

    private val datasetStatus = TextView(context).apply {
        textSize = 12f
        setTextColor(IosUi.secondaryLabel(context))
        val h = IosUi.dp(context, 16f)
        setPadding(h, 0, h, IosUi.dp(context, 8f))
    }

    /**
     * Which folder distillation will train against, and where it was found.
     *
     * The teacher is the active model's own full-precision folder, searched for rather than chosen;
     * showing the answer is what keeps that search honest, because a wrong match would otherwise be
     * invisible until the trained model answered badly.
     */
    private val teacherStatus = TextView(context).apply {
        textSize = 12f
        setTextColor(IosUi.secondaryLabel(context))
        val h = IosUi.dp(context, 16f)
        setPadding(h, 0, h, IosUi.dp(context, 12f))
    }

    /** The model the teacher was last resolved for, so the disk is read once per selection. */
    private var teacherScannedFor: String? = null

    private val littleBitTrainingCard = IosUi.card(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        val h = IosUi.dp(context, 12f)
        setPadding(h, IosUi.dp(context, 8f), h, IosUi.dp(context, 4f))
        addView(trainCheck)
        addView(distillCheck)
        addView(datasetButton)
        addView(datasetStatus)
        addView(teacherStatus)
    }

    /** Resolves the teacher folder for [base] off the UI thread, once for each selected model. */
    private fun refreshTeacher(base: File?) {
        if (base?.path == teacherScannedFor) return
        teacherScannedFor = base?.path
        if (base == null) {
            teacherStatus.text = "Teacher: select a model above; distillation trains against it."
            return
        }
        teacherStatus.text = "Teacher: looking for the full-precision folder…"
        val path = base.path
        Thread({
            val found = runCatching {
                com.prism.launcher.quant.LittleBitTraining.teacherFor(path)
            }.getOrDefault("")
            post {
                if (teacherScannedFor != path) return@post
                teacherStatus.text = if (found.isBlank()) {
                    "Teacher: not found. No full-precision folder (config.json plus safetensors) for " +
                        "${base.name} sits beside it or under Prism's Models folder."
                } else {
                    "Teacher: $found"
                }
            }
        }, "prism-littlebit-teacher").start()
    }

    /**
     * Re-reads the training controls whenever the page comes back into view.
     *
     * The dataset is chosen in another activity, so the labels written before
     * the picker opened are out of date by the time it closes -- and the page is resumed, not
     * recreated. This is also how a training note written by the service becomes visible again.
     */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) updateLittleBitTraining()
    }

    private fun updateLittleBitTraining() {
        val level = (levels.getOrNull(checkedLevel) as? QuantTarget.Gguf)?.level
        val littleBit = level?.isLittleBit == true
        littleBitTrainingCard.visibility = if (littleBit) View.VISIBLE else View.GONE
        if (!littleBit) return

        val training = trainCheck.isChecked
        val distill = distillCheck.isChecked
        distillCheck.visibility = if (training) View.VISIBLE else View.GONE
        // VISIBLE BUT DISABLED, rather than removed. The two sources are alternatives, and a button
        // that vanishes when distillation is ticked reads as a missing feature; greyed out with the
        // reason in the status line says which one is in charge.
        datasetButton.visibility = if (training) View.VISIBLE else View.GONE
        datasetButton.isEnabled = training && !distill
        datasetButton.alpha = if (datasetButton.isEnabled) 1f else 0.4f

        val datasetPath = PrismSettings.getLittleBitDatasetPath()
        datasetStatus.text = if (distill) {
            "Disabled: distillation uses text the active model writes itself."
        } else if (datasetPath.isBlank()) {
            "No dataset imported. A media file needs a .txt or .json caption beside it."
        } else {
            val summary = com.prism.launcher.quant.LittleBitTraining.summarise(File(datasetPath))
            "${File(datasetPath).name} · ${summary.describe()}"
        }
        val steps = if (training) " · ${com.prism.launcher.quant.LittleBitTraining.defaultSteps(PrismSettings.getLittleBitBpw())} steps" else ""
        datasetStatus.text = datasetStatus.text.toString() + steps
        refreshTeacher(selectedFile()?.path?.let { File(it) })
    }

    private fun numberField(initial: String, decimal: Boolean, onChange: (String) -> Unit) =
        android.widget.EditText(context).apply {
            setText(initial)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                (if (decimal) android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            setSingleLine()
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) { onChange(s?.toString().orEmpty().trim()) }
            })
        }

    private fun labelled(title: String, field: View) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val h = IosUi.dp(context, 16f)
        setPadding(h, IosUi.dp(context, 10f), h, IosUi.dp(context, 4f))
        addView(TextView(context).apply {
            text = title
            textSize = 14f
            setTextColor(IosUi.label(context))
        })
        addView(field)
    }

    /**
     * Trained LittleBit / LittleBit-2 checkpoints (the reference implementation's safetensors format) found beside the
     * selected model or in Prism's models folder, each with a row that turns it into a GGUF Prism runs, using the
     * selected GGUF as the base model (tokenizer and metadata). Training is what gives LittleBit its quality, so this
     * is the way to run a good LittleBit model; the quantisation levels above only apply the papers' initialisation.
     */
    private val littleBitImportCard = IosUi.card(context)
    private var littleBitScanFor: String? = null

    private fun renderLittleBitImports() {
        val base = selectedFile()?.path?.let { File(it) }
        if (base?.path == littleBitScanFor && littleBitImportCard.childCount > 0) return
        littleBitScanFor = base?.path
        littleBitImportCard.removeAllViews()
        fun note(text: String) = TextView(context).apply {
            this.text = text
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            val h = IosUi.dp(context, 16f)
            setPadding(h, IosUi.dp(context, 10f), h, IosUi.dp(context, 10f))
        }
        if (base == null || !base.name.endsWith(".gguf", ignoreCase = true)) {
            littleBitImportCard.addView(note("Select a GGUF language model above: it is the base a LittleBit checkpoint is applied to."))
            return
        }
        littleBitImportCard.addView(note("Scanning for LittleBit checkpoints…"))
        Thread({
            val dirs = listOfNotNull(base.parentFile, runCatching { com.prism.launcher.messaging.ModelRegistry.directory() }.getOrNull())
                .distinctBy { it.absolutePath }
            // A published checkpoint is a FOLDER of shards, not a file. Listing every .safetensors separately --
            // the previous behaviour -- showed a 229-shard repository as 229 separate checkpoints, and applying
            // any one of them produced a model missing 99% of its factors. Scanning folders groups them back
            // into the repo they came from and reports whether the download is finished.
            val repos = dirs.flatMap { dir ->
                val folders = ArrayList<File>()
                folders += dir
                dir.listFiles().orEmpty().filter { it.isDirectory }.forEach { folders += it }
                folders.mapNotNull { LittleBitCheckpoint.scan(it) }
            }.distinctBy { it.folder.absolutePath }
            post {
                if (littleBitScanFor != base.path) return@post
                littleBitImportCard.removeAllViews()
                if (repos.isEmpty()) {
                    littleBitImportCard.addView(note(
                        "No LittleBit checkpoint found. Put one (a .safetensors checkpoint, or a folder of its " +
                            "shards, with packed U/V factors) in Prism's Models folder or beside ${base.name}; " +
                            "${base.name} must be the same base model."
                    ))
                    return@post
                }
                repos.forEach { repo ->
                    val problem = repo.problem()
                    littleBitImportCard.addView(radio(
                        id = View.generateViewId(),
                        title = "Apply ${repo.folder.name}",
                        detail = repo.describe() + if (problem != null) " · not ready" else "",
                    ).apply {
                        isChecked = false
                        setOnClickListener {
                            isChecked = false
                            if (problem != null) Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
                            else importLittleBit(base, repo)
                        }
                    })
                }
            }
        }, "prism-littlebit-scan").start()
    }

    private fun importLittleBit(base: File, repo: LittleBitCheckpoint.Repo) {
        val dir = base.parentFile?.takeIf { it.canWrite() } ?: com.prism.launcher.messaging.ModelRegistry.directory()
        val out = File(dir, base.nameWithoutExtension.replace(Regex("(?i)[-_.](Q\\d[_A-Z0-9]*|F16|BF16)$"), "") +
            "-" + repo.folder.name + "-LittleBit.gguf")
        Toast.makeText(context, "Importing ${repo.describe()} onto ${base.name}…", Toast.LENGTH_LONG).show()
        Thread({
            val error = PrismQuantizer.importLittleBit(base, repo.shards.map { it.file }, out)
            if (error == null) {
                PrismSettings.removeImportedModel(out.absolutePath)
                PrismSettings.addImportedModel(
                    PrismSettings.ImportedModel(
                        path = out.absolutePath,
                        displayName = "${out.nameWithoutExtension} (LittleBit)",
                        type = PrismSettings.MODEL_TYPE_TEXT,
                    )
                )
            }
            post {
                Toast.makeText(
                    context,
                    error ?: "Added ${out.name} to your models",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }, "prism-littlebit-import").start()
    }

    /** Shows the LittleBit settings when the checked level is LittleBit or LittleBit-2. */
    private fun updateLittleBitCard() {
        val level = (levels.getOrNull(checkedLevel) as? QuantTarget.Gguf)?.level
        littleBitCard.visibility = if (level?.isLittleBit == true) View.VISIBLE else View.GONE
        littleBitItqRow.visibility = if (level == PrismQuantizer.Level.LITTLEBIT2) View.VISIBLE else View.GONE
        updateLittleBitTraining()
    }
    private val runButton = IosUi.filledButton(context, "Quantise")
    private val runSelectedButton = IosUi.tintedButton(context, "Quantise this file")
    private val exportButton = IosUi.tintedButton(context, "Export…")
    private val statusText = TextView(context)
    private val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val emptyText = TextView(context)

    /** Asked to hand [File] to the user through the system file picker. */
    var onExportRequested: ((File) -> Unit)? = null

    /**
     * Where the candidate models come from.
     *
     * SUPPLIED BY THE HOST PAGE rather than read from settings here, so this list and the Models list
     * cannot disagree about what exists. They did: the Models page reconciles the registry against
     * what is actually in `filesDir/models` (registering strays, dropping entries whose file is gone)
     * and this read the raw registry, so a model visible one tap away was missing here. Defaults to
     * the registry for the case where nothing sets it.
     */
    var modelSource: () -> List<InstalledModels.QuantGroup> = { InstalledModels.quantGroups() }

    private var groups: List<InstalledModels.QuantGroup> = emptyList()

    /** Signatures currently drawn as radio buttons; null until the first build. */
    private var renderedGroups: List<String>? = null

    /** Which of the selected model's files the level list belongs to. */
    private var fileIndex: Int = 0

    /**
     * The levels drawn right now, and which model they were drawn for.
     *
     * The list DEPENDS ON THE MODEL, which is the change safetensors support brought: a GGUF offers
     * llama.cpp's levels and a safetensors checkpoint offers block levels, so switching the model
     * above has to rebuild these. [levelSource] is the model path they belong to, so a refresh from
     * a layout pass does not rebuild them under the user's finger -- the same reason
     * [renderedPaths] exists.
     */
    private var levels: List<QuantTarget> = emptyList()
    private var levelSource: String? = null

    /**
     * Which of [levels] is selected for [levelSource], or -1 when there is nothing to select.
     *
     * THE LEVEL LIST IS NOT A RadioGroup ANY MORE. RadioGroup keeps a checked id across
     * `removeAllViews()`, and `check()` returns early when the next selection happens to share that
     * id -- which is exactly what happened when two files had the same level index: the rebuilt
     * list came back with nothing checked, and the screen looked as though the saved level had been
     * thrown away. The rows below are plain RadioButtons whose checked state is set from this field
     * on every rebuild, so what is drawn can never disagree with what is stored.
     */
    private var checkedLevel: Int = -1

    /** True while the model group is being rebuilt, so its own check() does not look like a tap. */
    private var loadingModels: Boolean = false

    /** The finished model from the last successful run, for [exportButton]. */
    private var exportable: File? = null

    init {
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(IosUi.groupedBackground(context))
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = IosUi.dp(context, 16f)
            setPadding(pad, IosUi.dp(context, 8f), pad, IosUi.dp(context, 32f))
        }

        column.addView(IosUi.sectionHeader(context, "LOCAL MODEL"))
        emptyText.apply {
            text = "No model here can be quantised yet. Quantising reads a GGUF, safetensors or ONNX " +
                "checkpoint, so download or import one first."
            textSize = 14f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(IosUi.dp(context, 16f), IosUi.dp(context, 12f), IosUi.dp(context, 16f), IosUi.dp(context, 12f))
            visibility = View.GONE
        }
        column.addView(emptyText)
        column.addView(IosUi.card(context).apply { addView(modelGroup) })

        // ONE TAB PER QUANTISABLE FILE, UNDER THE QUANTISATION HEADER. A diffusion model is a
        // transformer, a text encoder and a VAE; a single level for "the model" silently picked one
        // and left the rest untouched. The row stays hidden for single-file models, where a lone
        // tab would be furniture.
        column.addView(IosUi.sectionHeader(context, "QUANTISATION"))
        column.addView(tabCard)
        column.addView(IosUi.card(context).apply { addView(levelList) })
        column.addView(littleBitCard)
        column.addView(littleBitTrainingCard)
        column.addView(IosUi.sectionHeader(context, "LITTLEBIT CHECKPOINTS"))
        column.addView(littleBitImportCard)
        column.addView(
            IosUi.sectionFooter(
                context,
                "Quantising rewrites every tensor at the chosen precision. It runs in the " +
                    "background and takes minutes; a notification tracks it and can stop it."
            )
        )

        statusText.apply {
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(IosUi.dp(context, 16f), IosUi.dp(context, 12f), IosUi.dp(context, 16f), 0)
        }
        column.addView(statusText)

        progressBar.apply {
            max = 100
            visibility = View.GONE
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = IosUi.dp(context, 10f)
                marginStart = IosUi.dp(context, 16f)
                marginEnd = IosUi.dp(context, 16f)
            }
            layoutParams = lp
        }
        column.addView(progressBar)

        runButton.apply {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = IosUi.dp(context, 18f) }
            layoutParams = lp
            setOnClickListener { startRun(onlySelected = false) }
        }
        column.addView(runButton)

        // ONE COMPONENT AT A TIME. A multi-file batch is the default, but a user who only needs a
        // smaller text encoder should not be forced to rewrite the VAE as well -- and a quantised
        // VAE is not something every loader can read. The button is hidden for single-file models,
        // where it would do exactly what the main button already does.
        runSelectedButton.apply {
            visibility = View.GONE
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = IosUi.dp(context, 8f) }
            layoutParams = lp
            setOnClickListener { startRun(onlySelected = true) }
        }
        column.addView(runSelectedButton)

        exportButton.apply {
            visibility = View.GONE
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = IosUi.dp(context, 10f) }
            layoutParams = lp
            setOnClickListener {
                val file = exportable
                if (file == null || !file.isFile) {
                    Toast.makeText(context, "That model is no longer on disk", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                onExportRequested?.invoke(file)
            }
        }
        column.addView(exportButton)

        scroll.addView(column)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        modelGroup.setOnCheckedChangeListener { _, _ ->
            if (loadingModels) return@setOnCheckedChangeListener
            onSelectionChanged()
        }
        refreshModels()
    }

    /**
     * Re-reads the model list.
     *
     * Called whenever the page becomes visible, because a model can be imported or deleted from
     * Settings while this sits in the pager -- including by a quantisation that just finished, whose
     * result should appear here without the user having to go looking for it.
     */
    fun refreshModels() {
        try {
            refreshModelsInner()
        } catch (t: Throwable) {
            // Whatever goes wrong here, the list must still say something true. Left unhandled this
            // produced the worst possible outcome: a blank card with no rows AND no empty-state
            // text, because the failure landed between emptying the group and setting either
            // visibility -- so the screen showed nothing and reported nothing.
            com.prism.launcher.PrismLogger.logError(TAG, "Could not build the model list", t)
            renderedGroups = null
            emptyText.text = "Could not read the model list: ${t.javaClass.simpleName}"
            emptyText.visibility = View.VISIBLE
            modelGroup.visibility = View.GONE
        }
    }

    private fun refreshModelsInner() {
        val checkedName = groups.getOrNull(modelGroup.checkedIndex(MODEL_ID_BASE))?.displayName
        val checkedFile = groups.getOrNull(modelGroup.checkedIndex(MODEL_ID_BASE))
            ?.files?.getOrNull(fileIndex)?.path

        // DECIDED BY EACH FILE'S CONTENTS, not by its name. A model survives only if at least one
        // of its parts is a container the quantiser can read; the rest of its files stay in the
        // group so the tabs describe the model the user actually downloaded.
        val next = modelSource().mapNotNull { group ->
            val files = group.files.filter { QuantTarget.isQuantisable(it.path) }
            if (files.isEmpty()) null else group.copy(files = files)
        }

        // NOTHING TO DO IF NOTHING CHANGED, and that is a correctness guard rather than an
        // optimisation. Rebuilding the radio buttons schedules a layout pass, and this is called
        // from callbacks a layout pass can itself deliver -- so an unconditional rebuild can feed
        // itself forever. Comparing signatures means a repeat call is inert.
        val signature = next.map { group ->
            group.displayName + "|" + group.files.joinToString(",") { it.path }
        }
        if (renderedGroups == signature) return
        renderedGroups = signature
        groups = next
        // CLEAR BEFORE REMOVING. RadioGroup keeps its checked id when its children are removed, so
        // the next check() for the SAME id returns early and leaves every new radio unchecked --
        // which looked exactly like the saved level being lost.
        loadingModels = true
        modelGroup.clearCheck()
        modelGroup.removeAllViews()
        loadingModels = false

        groups.forEachIndexed { index, group ->
            val largest = group.files.maxByOrNull { File(it.path).length() }
            modelGroup.addView(
                radio(
                    id = MODEL_ID_BASE + index,
                    title = group.displayName,
                    detail = "${group.files.size} quantisable file(s)" +
                        (largest?.let { " · ${formatSize(File(it.path).length())}" } ?: ""),
                )
            )
        }

        emptyText.visibility = if (groups.isEmpty()) View.VISIBLE else View.GONE
        modelGroup.visibility = if (groups.isEmpty()) View.GONE else View.VISIBLE

        // Keep the user's selection across a refresh where possible; a list that silently reset
        // every time the page was revisited would be unusable.
        val restored = groups.indexOfFirst { it.displayName == checkedName }
        when {
            restored >= 0 -> modelGroup.check(MODEL_ID_BASE + restored)
            groups.isNotEmpty() -> modelGroup.check(MODEL_ID_BASE)
        }

        // KEEP THE TAB AS WELL AS THE MODEL. Resetting to the first file on every rebuild is how a
        // level chosen on a later tab appeared to vanish: the rebuild had already moved the page
        // back to the transformer before it read the level list.
        val restoredFile = groups.getOrNull(restored.coerceAtLeast(0))?.files
            ?.indexOfFirst { it.path == checkedFile } ?: -1
        fileIndex = if (restoredFile >= 0) restoredFile else 0
        rebuildTabs()
        updateRunButton()
    }

    /** The model selected above, or null before the first build. */
    private fun selectedGroup(): InstalledModels.QuantGroup? =
        groups.getOrNull(modelGroup.checkedIndex(MODEL_ID_BASE))

    /** The file of that model the level list belongs to. */
    private fun selectedFile(): InstalledModels.QuantFile? =
        selectedGroup()?.files?.getOrNull(fileIndex)

    /**
     * Draws one tab per quantisable file and the levels for the selected one.
     *
     * A tab is a plain TextView rather than a TabHost because the row has to live inside the same
     * card the rest of this section uses, and the selected tab is a colour rather than a separate
     * view hierarchy -- there is no tab CONTENT, only a different radio group below.
     */
    private fun rebuildTabs() {
        val files = selectedGroup()?.files.orEmpty()
        fileIndex = fileIndex.coerceIn(0, files.lastIndex.coerceAtLeast(0))
        tabRow.removeAllViews()
        tabCard.visibility = if (files.size > 1) View.VISIBLE else View.GONE
        if (files.size > 1) {
            files.forEachIndexed { index, file ->
                tabRow.addView(
                    TextView(context).apply {
                        text = file.label
                        textSize = 14f
                        isSingleLine = true
                        setPadding(
                            IosUi.dp(context, 14f), IosUi.dp(context, 10f),
                            IosUi.dp(context, 14f), IosUi.dp(context, 10f),
                        )
                        isClickable = true
                        setTextColor(
                            if (index == fileIndex) IosUi.accent(context) else IosUi.secondaryLabel(context),
                        )
                        setOnClickListener {
                            if (fileIndex != index) {
                                fileIndex = index
                                rebuildTabs()
                            }
                        }
                    }
                )
            }
        }
        buildLevelsFor(files.getOrNull(fileIndex)?.path)
        // The selected-file action names the tab, so it has to be refreshed when the tab changes.
        // Without this it kept naming the file that was selected when the view was built.
        updateRunButton()
    }

    /**
     * Redraws the level list for [path].
     *
     * Restored from SETTINGS, keyed by the file's path, so each file keeps its own choice. This used
     * to carry the checked level across a tab switch by its file suffix, which meant the level the
     * user picked for the transformer was applied to the VAE and then written back over the
     * transformer's answer on the way out -- the selection was never really per file at all.
     *
     * The match is by file suffix rather than by index, because the containers' lists do not line
     * up: index 6 is Q6_K for a GGUF and nothing at all for a safetensors file.
     */
    private fun buildLevelsFor(path: String?) {
        if (path == levelSource) return
        levelSource = path
        levels = if (path == null) emptyList() else QuantTarget.forSource(File(path))
        val stored = path?.let { PrismSettings.getQuantLevel(it) }.orEmpty()

        // The file's own stored level, or the nearest thing to 4-bit when it has none yet: Q4_K_M's
        // 4.85 for a GGUF, I4's 4.5 for safetensors.
        val restored = levels.indexOfFirst { it.fileSuffix == stored }
        checkedLevel = if (restored >= 0) restored else defaultLevelIndex(levels) ?: -1

        // Writing the fallback back makes "what the radio shows" and "what Quantise runs" the same
        // answer even for a file the user has never touched, and gives the next visit something to
        // restore. A stored choice is never overwritten here.
        if (path != null && stored.isEmpty() && checkedLevel >= 0) {
            PrismSettings.setQuantLevel(path, levels[checkedLevel].fileSuffix)
        }
        renderLevels()
    }

    /** Redraws every level row with [checkedLevel] selected. */
    private fun renderLevels() {
        levelList.removeAllViews()
        levels.forEachIndexed { index, target ->
            val button = radio(
                id = index + 1,
                title = target.label + if (target.available) "" else " · unavailable",
                detail = buildString {
                    append(String.format(java.util.Locale.US, "~%.2f bits/weight", target.bitsPerWeight))
                    val explanation = if (target.available) target.note else target.unavailableReason
                    if (explanation.isNotBlank()) append(" · ").append(explanation)
                },
            )
            button.isChecked = index == checkedLevel
            button.setOnClickListener { selectLevel(index) }
            levelList.addView(button)
        }
        updateLittleBitCard()
        renderLittleBitImports()
    }

    /**
     * Selects level [index] for the file on screen and stores it against THAT file's path.
     *
     * Every row's checked state is set explicitly rather than left to a group, so exactly one row
     * can be selected and tapping a second file's tab restores its own mark from settings. The
     * write happens before any redraw, which is what makes the choice survive a tab switch, a page
     * visit and a process restart.
     */
    private fun selectLevel(index: Int) {
        if (index !in levels.indices) return
        checkedLevel = index
        for (i in 0 until levelList.childCount) {
            (levelList.getChildAt(i) as? RadioButton)?.isChecked = i == index
        }
        updateLittleBitCard()
        val path = selectedFile()?.path ?: return
        PrismSettings.setQuantLevel(path, levels[index].fileSuffix)
    }

    /**
     * The index of the level to show when a file has no stored choice: nearest 4 bits per weight.
     *
     * An available level is preferred over a closer unavailable one, so the default is always
     * something the Quantise button can actually run.
     */
    private fun defaultLevelIndex(list: List<QuantTarget>): Int? =
        list.indices.filter { list[it].available }
            .minByOrNull { kotlin.math.abs(list[it].bitsPerWeight - DEFAULT_BITS) }
            ?: list.indices.minByOrNull { kotlin.math.abs(list[it].bitsPerWeight - DEFAULT_BITS) }

    /**
     * Re-renders when the chosen model changes, so the export button names what it will actually
     * write rather than whatever was selected when the view was built -- and so the level list
     * belongs to the model above it.
     */
    private fun onSelectionChanged() {
        fileIndex = 0
        rebuildTabs()
        render(QuantizationService.state.value)
    }

    /**
     * One option, as a RadioButton that is a DIRECT child of its group.
     *
     * That is load-bearing rather than stylistic: RadioGroup only enforces mutual exclusion over
     * RadioButtons it owns directly. Wrapping each one in a row to get a two-line label -- the
     * obvious way to lay this out -- silently breaks the one behaviour the control exists for, and
     * leaves every option checkable at once. So the two lines are built as one styled string
     * instead, and the button stays where the group can see it.
     */
    private fun radio(id: Int, title: String, detail: String): RadioButton {
        val text = if (detail.isBlank()) title else "$title\n$detail"
        val styled = android.text.SpannableString(text)
        if (detail.isNotBlank()) {
            val from = title.length + 1
            styled.setSpan(
                android.text.style.RelativeSizeSpan(0.75f), from, text.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            styled.setSpan(
                android.text.style.ForegroundColorSpan(IosUi.secondaryLabel(context)), from, text.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }

        return RadioButton(context).apply {
            this.id = id
            this.text = styled
            textSize = 16f
            setTextColor(IosUi.label(context))
            buttonTintList = android.content.res.ColorStateList.valueOf(IosUi.accent(context))
            setPadding(
                IosUi.dp(context, 10f), IosUi.dp(context, 10f),
                IosUi.dp(context, 12f), IosUi.dp(context, 10f),
            )
            layoutParams = RadioGroup.LayoutParams(
                RadioGroup.LayoutParams.MATCH_PARENT, RadioGroup.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    /**
     * Reflects a run's state.
     *
     * Driven by the service rather than by the button press, so the display is correct whether this
     * view started the run, another instance of the page did, or the process was rebuilt while it
     * was going.
     */
    fun render(state: QuantizationService.State) {
        runButton.isEnabled = !state.running && groups.isNotEmpty() && levels.isNotEmpty()
        runButton.alpha = if (runButton.isEnabled) 1f else 0.4f
        runButton.text = when {
            state.running -> "Quantising…"
            (selectedGroup()?.files?.size ?: 0) > 1 -> "Quantise all ${selectedGroup()?.files?.size} files"
            else -> "Quantise"
        }
        runSelectedButton.isEnabled = runButton.isEnabled
        runSelectedButton.alpha = runButton.alpha
        runSelectedButton.text = selectedFile()?.label?.let { "Quantise this file · $it" }
            ?: "Quantise this file"
        runSelectedButton.visibility = if (!state.running && (selectedGroup()?.files?.size ?: 0) > 1) {
            View.VISIBLE
        } else {
            View.GONE
        }

        progressBar.visibility = if (state.running) View.VISIBLE else View.GONE
        progressBar.isIndeterminate = state.running && state.percent <= 0
        if (state.percent > 0) progressBar.progress = state.percent

        val status = when {
            state.running -> buildString {
                append(state.modelName)
                if (state.fileLabel.isNotBlank()) append(" · ").append(state.fileLabel)
                append(" → ").append(state.target?.fileSuffix ?: "")
                append(" · ").append(state.percent).append("%")
                if (state.layerText.isNotBlank()) append(" · ").append(state.layerText)
                if (state.fileCount > 1) append(" (").append(state.fileIndex + 1).append('/')
                    .append(state.fileCount).append(')')
                if (state.bytesWritten > 0) append(" · ").append(formatSize(state.bytesWritten)).append(" written")
            }
            state.error != null -> "Last run failed: ${state.error}"
            state.finished && state.outputPath != null ->
                if (state.fileCount > 1) {
                    "${state.completed} of ${state.fileCount} files quantised and added to your models."
                } else {
                    "${state.modelName} → ${state.target?.fileSuffix} finished and was added to your models."
                }
            else -> ""
        }
        // THE TRAINING NOTE IS PART OF THE RUN'S OUTCOME, not a separate toast. It says whether the
        // factors were trained, where the job was written when they could not be, or what the
        // trainer's last line was -- all of it belongs beside the file it produced.
        statusText.text = if (state.note.isBlank()) status else buildString {
            if (status.isNotBlank()) append(status).append("\n\n")
            append(state.note)
        }
        statusText.visibility = if (statusText.text.isNullOrBlank()) View.GONE else View.VISIBLE

        // Prefers the run that just finished, and falls back to whatever is selected.
        //
        // The fallback is what makes this survive a restart. Tying the button solely to the last
        // run's output means a model quantised yesterday -- sitting right there in the list above --
        // cannot be exported at all, because the service's state is empty in a fresh process. Since
        // the result is imported as an ordinary model, selecting it and exporting is the same
        // operation, and one that keeps working.
        val finished = state.outputPath?.let(::File)?.takeIf { it.isFile }
        val selected = selectedFile()?.let { File(it.path) }?.takeIf { it.isFile }

        exportable = finished ?: selected
        val target = exportable
        exportButton.visibility = if (target != null && !state.running) View.VISIBLE else View.GONE
        exportButton.text = if (target != null) "Export ${target.name}" else "Export…"
    }

    private fun updateRunButton() {
        // A model with no applicable level must not leave a live button behind: that is a run that
        // could only fail, offered as though it could work.
        runButton.isEnabled = groups.isNotEmpty() && levels.isNotEmpty()
        runButton.alpha = if (runButton.isEnabled) 1f else 0.4f
        val files = selectedGroup()?.files?.size ?: 0
        runButton.text = if (files > 1) "Quantise all $files files" else "Quantise"
        val selected = selectedFile()
        runSelectedButton.text = selected?.label?.let { "Quantise this file · $it" }
            ?: "Quantise this file"
        runSelectedButton.visibility = if (files > 1) View.VISIBLE else View.GONE
    }

    private fun startRun(onlySelected: Boolean = false) {
        val model = selectedGroup()
        if (model == null || model.files.isEmpty()) {
            Toast.makeText(context, "Choose a model first", Toast.LENGTH_SHORT).show()
            return
        }
        val files = if (onlySelected) listOfNotNull(selectedFile()) else model.files
        if (files.isEmpty()) {
            Toast.makeText(context, "Choose a file first", Toast.LENGTH_SHORT).show()
            return
        }

        // EVERY FILE RUNS AT ITS OWN REMEMBERED LEVEL. A level is a property of the file it was
        // chosen for -- the transformer and the VAE have separate answers -- so the run is built
        // from each file's stored suffix, falling back to the same nearest-4-bit default the tab
        // would show. Running only the visible tab is what made the other files' choices look as
        // though they had been discarded.
        val jobs = ArrayList<QuantizationService.QuantJob>()
        val unavailable = ArrayList<String>()
        for (file in files) {
            val choices = QuantTarget.forSource(File(file.path))
            if (choices.isEmpty()) continue
            val stored = PrismSettings.getQuantLevel(file.path)
            val target = choices.firstOrNull { it.fileSuffix == stored }
                ?: defaultLevelIndex(choices)?.let { choices[it] }
                ?: continue
            if (!target.available) {
                unavailable += "${file.label}: ${target.unavailableReason}"
                continue
            }
            jobs += QuantizationService.QuantJob(File(file.path), target, file.label)
        }

        if (unavailable.isNotEmpty()) {
            // Names WHICH file and WHICH quantiser is missing rather than silently skipping the
            // file: a run that quietly leaves a component untouched is worse than one that stops.
            Toast.makeText(context, unavailable.first(), Toast.LENGTH_LONG).show()
            return
        }
        if (jobs.isEmpty()) {
            Toast.makeText(context, "Nothing here can be quantised with the chosen levels", Toast.LENGTH_LONG).show()
            return
        }

        // Training is decided once, for this run, from the controls the user just set. The service
        // is told rather than reading settings itself: a setting changed while a run is in flight
        // must not change what that run does halfway through.
        val littleBit = jobs.firstOrNull()?.target.let { target ->
            target is QuantTarget.Gguf && target.level.isLittleBit
        }
        val train = littleBit && PrismSettings.getLittleBitTrain()
        QuantizationService.start(
            context,
            model.displayName,
            jobs,
            train = train,
            distill = train && PrismSettings.getLittleBitDistill(),
            dataset = if (train) PrismSettings.getLittleBitDatasetPath() else "",
        )
        Toast.makeText(
            context,
            if (jobs.size > 1) "Quantising ${jobs.size} files in ${model.displayName}…"
            else "Quantising ${model.displayName} · ${jobs.first().label} to ${jobs.first().target.fileSuffix}…",
            Toast.LENGTH_SHORT,
        ).show()
    }

    /**
     * The checked option's index within its list, or -1.
     *
     * Ids are the index plus a per-group base rather than the bare index, because a view id of 0 is
     * indistinguishable from "no id" in enough of the framework to be worth avoiding, and two groups
     * in one hierarchy must not hand out the same ids.
     */
    private fun RadioGroup.checkedIndex(base: Int): Int {
        val checked = checkedRadioButtonId
        return if (checked < base) -1 else checked - base
    }

    private companion object {
        const val TAG = "PrismQuantView"
        const val MODEL_ID_BASE = 0x51_00_00

        /** What a level list defaults to when nothing has been chosen yet. See [buildLevelsFor]. */
        const val DEFAULT_BITS = 4.85
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 ->
            String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.0f MB", bytes / (1024.0 * 1024))
        else -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    }
}
