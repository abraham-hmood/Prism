package com.prism.launcher.compression

import android.content.Context
import android.content.res.ColorStateList
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.PrismSettings
import com.prism.launcher.conversion.ConversionRequest
import com.prism.launcher.nora.IosUi

/**
 * The Compression & MoE half of the Models page.
 *
 * The top group is the set of models that are active right now. The groups below choose the
 * compression, forced-MoE and forced-attention conversions for that model. Pressing Convert runs
 * the tensor rewriter and registers the converted checkpoint; the source is never modified.
 */
class CompressionView(context: Context) : FrameLayout(context) {

    private val modelGroup = RadioGroup(context)
    private val modelCard = IosUi.card(context).apply { addView(modelGroup) }
    private val mechanismGroup = RadioGroup(context)
    private val emptyText = TextView(context)
    private val compressionHeader = IosUi.sectionHeader(context, "COMPRESSION")
    private val mechanismCard = IosUi.card(context).apply { addView(mechanismGroup) }
    private val guideCard = IosUi.card(context)
    /** Kolmogorov's search time, shown under the choices when it is the one picked. */
    private val kolmogorovCard = IosUi.card(context).apply { visibility = View.GONE }
    private val kolmogorovSeconds = EditText(context)
    /** Prompt processing: techniques applied when this model runs (saved per model), below the compression choices. */
    private val promptHeader = IosUi.sectionHeader(context, "PROMPT PROCESSING").apply { visibility = View.GONE }
    private val promptCard = IosUi.card(context).apply { visibility = View.GONE }
    private val promptChecks = LinkedHashMap<com.prism.launcher.prompt.PromptTechnique, CheckBox>()
    private var loadingPrompt = false
    private val guideTitle = TextView(context)
    private val guideText = TextView(context)

    private val moeHeader = IosUi.sectionHeader(context, "Mixture-of-Experts conversion")
        .apply { visibility = View.GONE }
    private val moeIntro = TextView(context).apply { visibility = View.GONE }
    private val moeGroup = RadioGroup(context)
    private val moeCard = IosUi.card(context).apply {
        addView(moeGroup)
        visibility = View.GONE
    }
    private val moeGuideCard = IosUi.card(context).apply { visibility = View.GONE }
    private val moeGuideTitle = TextView(context)
    private val moeGuideText = TextView(context)

    private val attentionHeader = IosUi.sectionHeader(
        context,
        "Forced sliding window attention conversion",
    ).apply { visibility = View.GONE }
    private val attentionIntro = TextView(context).apply { visibility = View.GONE }
    private val attentionGroup = RadioGroup(context)
    private val attentionCard = IosUi.card(context).apply {
        addView(attentionGroup)
        visibility = View.GONE
    }
    private val attentionInputsCard = IosUi.card(context).apply { visibility = View.GONE }
    private val attentionGuideCard = IosUi.card(context).apply { visibility = View.GONE }
    private val attentionGuideTitle = TextView(context)
    private val attentionGuideText = TextView(context)
    private val attentionFields = LinkedHashMap<String, EditText>()
    private val saveSeparateCheck = CheckBox(context)
    private val saveSeparateHint = TextView(context)
    private val smokeButton = IosUi.tintedButton(context, "Run smoke test")
    private val smokeStatus = TextView(context)
    private val convertButton = IosUi.filledButton(context, "Convert model")
    private val convertStatus = TextView(context)
    private val convertCard = IosUi.card(context).apply { visibility = View.GONE }

    var targetSource: () -> List<CompressionTargets.Target> = { CompressionTargets.active() }

    private var targets: List<CompressionTargets.Target> = emptyList()
    private var renderedSignature: String? = null
    private var loadingModels = false
    private var loadingMechanisms = false
    private var loadingMoe = false
    private var loadingAttention = false
    private var loadingSaveSeparate = false
    private var savingSeparate = false
    private var smokeRunning = false

    init {
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(IosUi.groupedBackground(context))
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                IosUi.dp(context, 16f),
                IosUi.dp(context, 8f),
                IosUi.dp(context, 16f),
                IosUi.dp(context, 32f),
            )
        }

        column.addView(IosUi.sectionHeader(context, "ACTIVE MODELS"))
        emptyText.apply {
            text = "No active local model can be compressed yet. Cloud, mesh-hosted and built-in " +
                "models have no local weights. Choose a local model on this page first."
            textSize = 14f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 12f),
                IosUi.dp(context, 16f), IosUi.dp(context, 12f),
            )
            visibility = View.GONE
        }
        column.addView(emptyText)
        column.addView(modelCard)

        column.addView(compressionHeader)
        // Mechanism rows stay direct children of their RadioGroup. Wrapping them in rows would
        // break mutual exclusion (see QuantizationView).
        column.addView(mechanismCard)
        column.addView(kolmogorovCard)
        kolmogorovCard.addView(TextView(context).apply {
            text = "Search time limit (seconds): the most the search may take. It looks for each layer's program the " +
                "way Levin's version of Kolmogorov complexity measures it -- charging a program for its length and for " +
                "how long it takes to run -- and keeps the shortest, fastest one that still reproduces the layer within " +
                "the accuracy target. Cheap programs are tried first; the search stops early once a bigger search can " +
                "only give slower programs, so a generous limit is often not used up. The truly shortest program is " +
                "uncomputable, so there is no point at which the search is finished."
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(IosUi.dp(context, 16f), IosUi.dp(context, 12f), IosUi.dp(context, 16f), IosUi.dp(context, 4f))
        })
        kolmogorovCard.addView(kolmogorovSeconds.apply {
            textSize = 16f
            setTextColor(IosUi.label(context))
            setHintTextColor(IosUi.tertiaryLabel(context))
            hint = "e.g. 600"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
            setPadding(IosUi.dp(context, 16f), IosUi.dp(context, 8f), IosUi.dp(context, 16f), IosUi.dp(context, 12f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val target = selectedTarget() ?: return
                    PrismSettings.setAttentionInput(target.path, CompressionMechanism.KOLMOGOROV.id, KOLMOGOROV_SECONDS, s?.toString().orEmpty().trim())
                }
            })
        })

        guideTitle.apply {
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(IosUi.label(context))
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 14f),
                IosUi.dp(context, 16f), 0,
            )
        }
        guideText.apply {
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 6f),
                IosUi.dp(context, 16f), IosUi.dp(context, 14f),
            )
        }
        guideCard.apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(guideTitle)
            addView(guideText)
        }
        column.addView(guideCard)

        column.addView(promptHeader)
        promptCard.addView(TextView(context).apply {
            text = "Applied whenever this model runs, alone or together. Engine options act inside the model; text options " +
                "rewrite only long prompts' context, never the final instruction. The smoke test measures each one on " +
                "this model: RAM, prompt time per token, tokens per second, and how much of each answer fits its prompt."
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(IosUi.dp(context, 16f), IosUi.dp(context, 12f), IosUi.dp(context, 16f), IosUi.dp(context, 4f))
        })
        com.prism.launcher.prompt.PromptTechnique.entries.forEach { t ->
            val box = CheckBox(context).apply {
                val label = SpannableString(t.title + "\n" + t.summary)
                label.setSpan(RelativeSizeSpan(0.82f), t.title.length + 1, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                label.setSpan(ForegroundColorSpan(IosUi.secondaryLabel(context)), t.title.length + 1, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text = label
                setTextColor(IosUi.label(context))
                setPadding(IosUi.dp(context, 8f), IosUi.dp(context, 8f), IosUi.dp(context, 16f), IosUi.dp(context, 8f))
                setOnCheckedChangeListener { _, checked ->
                    if (loadingPrompt) return@setOnCheckedChangeListener
                    val target = selectedTarget() ?: return@setOnCheckedChangeListener
                    PrismSettings.setPromptTechnique(target.path, t, checked)
                }
            }
            promptChecks[t] = box
            promptCard.addView(box)
        }
        column.addView(promptCard)

        moeIntro.apply {
            text = "Forced conversion turns dense token-wise transformer FFNs into sparse experts. " +
                "Only token-wise transformer FFN blocks are eligible; CNNs, flow graphs, " +
                "per-coordinate MLPs and dense codecs are not. A conversion creates a new " +
                "checkpoint rather than editing the active file."
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 8f),
                IosUi.dp(context, 16f), IosUi.dp(context, 8f),
            )
        }
        column.addView(moeHeader)
        column.addView(moeIntro)
        // As with COMPRESSION, the options are direct RadioGroup children. A wrapper row would
        // break the group's mutual exclusion.
        column.addView(moeCard)

        moeGuideTitle.apply {
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(IosUi.label(context))
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 14f),
                IosUi.dp(context, 16f), 0,
            )
        }
        moeGuideText.apply {
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 6f),
                IosUi.dp(context, 16f), IosUi.dp(context, 14f),
            )
        }
        moeGuideCard.apply {
            orientation = LinearLayout.VERTICAL
            addView(moeGuideTitle)
            addView(moeGuideText)
        }
        column.addView(moeGuideCard)

        attentionIntro.apply {
            text = "Forced window conversion replaces full token-to-token attention with a " +
                "bounded neighbourhood. Only token-wise transformer attention blocks are " +
                "eligible; convolutions, flow fields, codecs and per-coordinate MLPs have " +
                "nothing to window. Attention conversion is optional: leave the group " +
                "unchecked to keep full attention."
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 8f),
                IosUi.dp(context, 16f), IosUi.dp(context, 8f),
            )
        }
        column.addView(attentionHeader)
        column.addView(attentionIntro)
        // The 23 mechanisms stay direct RadioGroup children, so only one can be chosen.
        column.addView(attentionCard)
        column.addView(attentionInputsCard)

        attentionGuideTitle.apply {
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(IosUi.label(context))
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 14f),
                IosUi.dp(context, 16f), 0,
            )
        }
        attentionGuideText.apply {
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
            setPadding(
                IosUi.dp(context, 16f), IosUi.dp(context, 6f),
                IosUi.dp(context, 16f), IosUi.dp(context, 14f),
            )
        }
        attentionGuideCard.apply {
            orientation = LinearLayout.VERTICAL
            addView(attentionGuideTitle)
            addView(attentionGuideText)
        }
        column.addView(attentionGuideCard)

        saveSeparateCheck.apply {
            text = "Save converted model as a separate model"
            textSize = 14f
            setTextColor(IosUi.label(context))
            buttonTintList = ColorStateList.valueOf(IosUi.accent(context))
            setPadding(0, 0, 0, 0)
            setOnCheckedChangeListener { _, checked ->
                if (loadingSaveSeparate) return@setOnCheckedChangeListener
                val target = selectedTarget() ?: return@setOnCheckedChangeListener
                PrismSettings.setSaveConvertedSeparately(target.path, checked)
            }
        }
        saveSeparateHint.apply {
            text = "The original is kept. Convert writes a new checkpoint beside it; the " +
                "result is an export artifact and is not registered as a runnable model."
            textSize = 12f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
            setPadding(IosUi.dp(context, 6f), 0, 0, IosUi.dp(context, 10f))
        }
        // THE SMOKE TEST SITS ABOVE CONVERT, so a user can find out which option is worth
        // converting before committing the time and storage to a new checkpoint.
        smokeButton.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        smokeButton.setOnClickListener { runSmokeTest() }
        smokeStatus.apply {
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
            setPadding(0, IosUi.dp(context, 10f), 0, IosUi.dp(context, 8f))
            visibility = View.GONE
        }
        convertButton.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        convertButton.setOnClickListener { runConversion() }
        convertStatus.apply {
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
            setPadding(0, IosUi.dp(context, 10f), 0, 0)
            visibility = View.GONE
        }
        convertCard.apply {
            orientation = LinearLayout.VERTICAL
            addView(smokeButton)
            addView(smokeStatus)
            addView(saveSeparateCheck)
            addView(saveSeparateHint)
            addView(convertButton)
            addView(convertStatus)
        }
        column.addView(convertCard)

        column.addView(
            IosUi.sectionFooter(
                context,
                "Compression, forced MoE and forced attention-window choices are applied per " +
                    "model. Convert rewrites the selected safetensors checkpoint into a new file " +
                    "and leaves the original untouched. The engine streams one tensor at a time, " +
                    "so large checkpoints do not have to fit twice in memory. Containers other " +
                    "than safetensors are refused rather than planned.\n\n" +
                    "The result is an export artifact, not a runnable model: these transforms " +
                    "change tensor shapes and names, which stable-diffusion.cpp, llama.cpp and " +
                    "ONNX Runtime cannot load. It is therefore saved beside the source but not " +
                    "added to Models.",
            )
        )

        scroll.addView(column)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        modelGroup.setOnCheckedChangeListener { _, _ ->
            if (!loadingModels) onTargetChanged()
        }
        mechanismGroup.setOnCheckedChangeListener { _, checkedId ->
            if (loadingMechanisms) return@setOnCheckedChangeListener
            val target = selectedTarget() ?: return@setOnCheckedChangeListener
            val mechanism = CompressionMechanism.entries
                .getOrNull(checkedId - MECHANISM_ID_BASE) ?: return@setOnCheckedChangeListener
            selectMechanism(target, mechanism)
        }
        moeGroup.setOnCheckedChangeListener { _, checkedId ->
            if (loadingMoe) return@setOnCheckedChangeListener
            val target = selectedTarget() ?: return@setOnCheckedChangeListener
            val conversion = MoeConversion.entries
                .getOrNull(checkedId - MOE_ID_BASE) ?: return@setOnCheckedChangeListener
            selectMoe(target, conversion)
        }
        attentionGroup.setOnCheckedChangeListener { _, checkedId ->
            if (loadingAttention) return@setOnCheckedChangeListener
            val target = selectedTarget() ?: return@setOnCheckedChangeListener
            val mechanism = AttentionWindowMechanism.entries
                .getOrNull(checkedId - ATTENTION_ID_BASE) ?: return@setOnCheckedChangeListener
            selectAttention(target, mechanism)
        }
        refreshTargets()
    }

    /**
     * Re-reads the active-model list. Called when the section opens and whenever the page becomes
     * visible, because a model can be imported, trained or selected on another page meanwhile.
     */
    fun refreshTargets() {
        val next = try {
            targetSource()
        } catch (t: Throwable) {
            com.prism.launcher.PrismLogger.logError(TAG, "Could not read active models", t)
            emptyText.text = "Could not read active models: ${t.javaClass.simpleName}"
            emptyText.visibility = View.VISIBLE
            modelCard.visibility = View.GONE
            compressionHeader.visibility = View.GONE
            mechanismCard.visibility = View.GONE
            guideCard.visibility = View.GONE
            moeHeader.visibility = View.GONE
            moeIntro.visibility = View.GONE
            moeCard.visibility = View.GONE
            moeGuideCard.visibility = View.GONE
            attentionHeader.visibility = View.GONE
            attentionIntro.visibility = View.GONE
            attentionCard.visibility = View.GONE
            attentionInputsCard.visibility = View.GONE
            attentionGuideCard.visibility = View.GONE
            convertCard.visibility = View.GONE
            promptHeader.visibility = View.GONE
            promptCard.visibility = View.GONE
            return
        }

        val signature = next.joinToString("|") {
            it.path + ":" + it.displayName + ":" + it.modality.name
        }
        if (signature == renderedSignature) return
        renderedSignature = signature

        val checkedPath = targets.getOrNull(modelGroup.checkedIndex(MODEL_ID_BASE))?.path
        targets = next

        loadingModels = true
        modelGroup.clearCheck()
        modelGroup.removeAllViews()
        next.forEachIndexed { index, target ->
            modelGroup.addView(radio(MODEL_ID_BASE + index, target.displayName, target.detail))
        }
        loadingModels = false

        emptyText.visibility = if (next.isEmpty()) View.VISIBLE else View.GONE
        modelCard.visibility = if (next.isEmpty()) View.GONE else View.VISIBLE

        val restored = next.indexOfFirst { it.path == checkedPath }
        when {
            restored >= 0 -> modelGroup.check(MODEL_ID_BASE + restored)
            next.isNotEmpty() -> modelGroup.check(MODEL_ID_BASE)
        }
        onTargetChanged()
    }

    private fun selectedTarget(): CompressionTargets.Target? =
        targets.getOrNull(modelGroup.checkedIndex(MODEL_ID_BASE))

    private fun onTargetChanged() {
        val target = selectedTarget()
        if (target == null) {
            compressionHeader.visibility = View.GONE
            mechanismCard.visibility = View.GONE
            guideCard.visibility = View.GONE
            moeHeader.visibility = View.GONE
            moeIntro.visibility = View.GONE
            moeCard.visibility = View.GONE
            moeGuideCard.visibility = View.GONE
            attentionHeader.visibility = View.GONE
            attentionIntro.visibility = View.GONE
            attentionCard.visibility = View.GONE
            attentionInputsCard.visibility = View.GONE
            attentionGuideCard.visibility = View.GONE
            convertCard.visibility = View.GONE
            promptHeader.visibility = View.GONE
            promptCard.visibility = View.GONE
            return
        }

        val stored = PrismSettings.getCompressionMechanism(target.path)
        val chosen = CompressionMechanism.fromId(stored)
            ?.takeIf { CompressionTargets.applies(target.modality, it) }

        loadingMechanisms = true
        mechanismGroup.clearCheck()
        mechanismGroup.removeAllViews()
        CompressionMechanism.entries.forEach { mechanism ->
            val applies = CompressionTargets.applies(target.modality, mechanism)
            val detail = if (applies) {
                mechanism.summary
            } else {
                "${mechanism.summary} Not applicable to this model family."
            }
            val button = radio(MECHANISM_ID_BASE + mechanism.ordinal, mechanism.title, detail)
            button.isEnabled = applies
            button.isChecked = mechanism == chosen
            mechanismGroup.addView(button)
        }
        loadingMechanisms = false

        compressionHeader.visibility = View.VISIBLE
        mechanismCard.visibility = View.VISIBLE
        if (chosen == null) {
            kolmogorovCard.visibility = View.GONE
            guideTitle.text = "Choose a compression mechanism"
            guideText.text = "Compression is optional. Select one enabled mechanism to include " +
                "it in the conversion, or leave this group unchecked."
            guideCard.visibility = View.VISIBLE
        } else {
            showGuidance(target, chosen)
        }
        buildPrompt(target)
        buildMoe(target)
        buildAttention(target)
    }

    /** The prompt-processing checklist, for text models (the only ones with a prompt to process). */
    private fun buildPrompt(target: CompressionTargets.Target) {
        val text = target.modality == CompressionTargets.Modality.TEXT
        promptHeader.visibility = if (text) View.VISIBLE else View.GONE
        promptCard.visibility = if (text) View.VISIBLE else View.GONE
        if (!text) return
        val chosen = PrismSettings.getPromptTechniques(target.path)
        loadingPrompt = true
        promptChecks.forEach { (t, box) -> box.isChecked = t in chosen }
        loadingPrompt = false
    }

    private fun buildMoe(target: CompressionTargets.Target) {
        val stored = PrismSettings.getForcedMoeConversion(target.path)
        val chosen = MoeConversion.fromId(stored)
            ?.takeIf { CompressionTargets.moeApplies(target.modality, it) }

        loadingMoe = true
        moeGroup.clearCheck()
        moeGroup.removeAllViews()
        MoeConversion.entries.forEach { conversion ->
            val applies = CompressionTargets.moeApplies(target.modality, conversion)
            val detail = if (applies) {
                conversion.summary
            } else {
                "${conversion.summary} Not applicable to this model family."
            }
            val button = radio(MOE_ID_BASE + conversion.ordinal, conversion.title, detail)
            button.isEnabled = applies
            button.isChecked = applies && conversion == chosen
            moeGroup.addView(button)
        }
        loadingMoe = false

        moeHeader.visibility = View.VISIBLE
        moeIntro.visibility = View.VISIBLE
        moeCard.visibility = View.VISIBLE
        val available = MoeConversion.entries.any {
            CompressionTargets.moeApplies(target.modality, it)
        }
        if (chosen == null) {
            moeGuideTitle.text = if (available) {
                "Choose a forced MoE conversion"
            } else {
                "No forced MoE conversion"
            }
            moeGuideText.text = if (available) {
                "MoE conversion is optional. Select one enabled mechanism to include it in the " +
                    "conversion, or leave this group unchecked."
            } else {
                CompressionTargets.moeUnavailable(target.modality)
            }
        } else {
            showMoeGuidance(target, chosen)
        }
        moeGuideCard.visibility = View.VISIBLE
    }

    private fun selectMoe(
        target: CompressionTargets.Target,
        conversion: MoeConversion,
    ) {
        if (!CompressionTargets.moeApplies(target.modality, conversion)) return
        PrismSettings.setForcedMoeConversion(target.path, conversion.id)
        showMoeGuidance(target, conversion)
        convertStatus.visibility = View.GONE
    }

    private fun showMoeGuidance(
        target: CompressionTargets.Target,
        conversion: MoeConversion,
    ) {
        moeGuideTitle.text = conversion.title
        moeGuideText.text = CompressionTargets.moeGuidance(target.modality, conversion)
        moeGuideCard.visibility = View.VISIBLE
    }

    private fun buildAttention(target: CompressionTargets.Target) {
        val stored = PrismSettings.getForcedAttentionWindow(target.path)
        val chosen = AttentionWindowMechanism.fromId(stored)
            ?.takeIf { AttentionWindows.applies(it, target.modality) }
        val available = AttentionWindowMechanism.entries.count {
            AttentionWindows.applies(it, target.modality)
        }

        loadingAttention = true
        attentionGroup.clearCheck()
        attentionGroup.removeAllViews()
        AttentionWindowMechanism.entries.forEach { mechanism ->
            val applies = AttentionWindows.applies(mechanism, target.modality)
            val detail = if (applies) {
                mechanism.summary
            } else {
                "${mechanism.summary} Not applicable to this model family."
            }
            val button = radio(ATTENTION_ID_BASE + mechanism.ordinal, mechanism.title, detail)
            button.isEnabled = applies
            button.isChecked = applies && mechanism == chosen
            attentionGroup.addView(button)
        }
        loadingAttention = false

        attentionHeader.visibility = View.VISIBLE
        attentionIntro.visibility = View.VISIBLE
        attentionCard.visibility = View.VISIBLE
        attentionGuideCard.visibility = View.VISIBLE
        convertCard.visibility = View.VISIBLE
        convertStatus.visibility = View.GONE
        loadingSaveSeparate = true
        saveSeparateCheck.isChecked = true
        saveSeparateCheck.isEnabled = false
        loadingSaveSeparate = false

        renderAttentionInputs(target, chosen)
        attentionInputsCard.visibility = if (available == 0) View.GONE else View.VISIBLE
        when {
            available == 0 -> {
                attentionGuideTitle.text = "No forced attention window conversion"
                attentionGuideText.text = AttentionWindows.unavailable(target.modality)
            }
            chosen == null -> {
                attentionGuideTitle.text = "Choose an attention window"
                attentionGuideText.text = "$available of " +
                    "${AttentionWindowMechanism.entries.size} mechanisms apply to the selected " +
                    "model family. Attention conversion is optional: leave the group unchecked " +
                    "to convert only the sections above."
            }
            else -> showAttentionGuidance(target, chosen)
        }
    }

    private fun selectAttention(
        target: CompressionTargets.Target,
        mechanism: AttentionWindowMechanism,
    ) {
        if (!AttentionWindows.applies(mechanism, target.modality)) return
        PrismSettings.setForcedAttentionWindow(target.path, mechanism.id)
        renderAttentionInputs(target, mechanism)
        showAttentionGuidance(target, mechanism)
        convertStatus.visibility = View.GONE
    }

    private fun showAttentionGuidance(
        target: CompressionTargets.Target,
        mechanism: AttentionWindowMechanism,
    ) {
        attentionGuideTitle.text = mechanism.title
        attentionGuideText.text = AttentionWindows.guidance(mechanism, target.modality)
        attentionGuideCard.visibility = View.VISIBLE
    }

    /**
     * Rebuilds the input list for [mechanism]. The two universal fields come first, then the
     * mechanism's own fields, so switching the radio row changes exactly what is asked for.
     */
    private fun renderAttentionInputs(
        target: CompressionTargets.Target,
        mechanism: AttentionWindowMechanism?,
    ) {
        attentionFields.clear()
        attentionInputsCard.removeAllViews()
        val intro = TextView(context).apply {
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.12f)
        }
        if (mechanism == null) {
            intro.text = "Select an attention mechanism above to see its required inputs. " +
                "Window size and the full-attention interval are required by every mechanism."
            attentionInputsCard.addView(intro)
            return
        }
        intro.text = "Inputs for ${mechanism.title}. Window size and the full-attention " +
            "interval apply to every mechanism; the rest are specific to this one."
        attentionInputsCard.addView(intro)
        AttentionWindows.inputsFor(mechanism).forEach { spec ->
            attentionInputsCard.addView(attentionField(target, mechanism, spec))
        }
    }

    private fun attentionField(
        target: CompressionTargets.Target,
        mechanism: AttentionWindowMechanism,
        spec: AttentionInputSpec,
    ): LinearLayout {
        val label = TextView(context).apply {
            text = spec.label
            textSize = 15f
            setTextColor(IosUi.label(context))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val field = EditText(context).apply {
            val stored = PrismSettings.getAttentionInput(target.path, mechanism.id, spec.id)
            setText(if (stored.isBlank()) spec.defaultValue else stored)
            textSize = 16f
            setTextColor(IosUi.label(context))
            setHintTextColor(IosUi.tertiaryLabel(context))
            inputType = when {
                spec.numeric && spec.decimal ->
                    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                spec.numeric -> InputType.TYPE_CLASS_NUMBER
                else -> InputType.TYPE_CLASS_TEXT
            }
            setSingleLine()
            background = IosUi.fieldBackground(context)
            setPadding(
                IosUi.dp(context, 12f), IosUi.dp(context, 10f),
                IosUi.dp(context, 12f), IosUi.dp(context, 10f),
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    PrismSettings.setAttentionInput(
                        target.path,
                        mechanism.id,
                        spec.id,
                        s?.toString().orEmpty(),
                    )
                }
            })
        }
        attentionFields[spec.id] = field
        val helper = TextView(context).apply {
            text = spec.hint
            textSize = 12f
            setTextColor(IosUi.secondaryLabel(context))
            setLineSpacing(0f, 1.1f)
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, IosUi.dp(context, 8f), 0, IosUi.dp(context, 4f))
            addView(label)
            addView(field)
            addView(helper)
        }
    }

    /**
     * The bottom action. Every section is optional; one selection is enough. The attention fields
     * are validated, then [ConvertedModelStore.convert] streams the source and writes a new
     * checkpoint from the selected transforms. There is no plan fallback: a failure is reported.
     */
    private fun runConversion() {
        val target = selectedTarget() ?: return
        val compression = CompressionMechanism.entries
            .getOrNull(mechanismGroup.checkedRadioButtonId - MECHANISM_ID_BASE)
        val moe = MoeConversion.entries
            .getOrNull(moeGroup.checkedRadioButtonId - MOE_ID_BASE)
        val attention = AttentionWindowMechanism.entries
            .getOrNull(attentionGroup.checkedRadioButtonId - ATTENTION_ID_BASE)

        if (compression == null && moe == null && attention == null) {
            showConvertStatus(
                "Choose at least one conversion: a compression mechanism, a forced MoE " +
                    "conversion, or a forced attention window.",
                error = true,
            )
            return
        }

        var attentionValues: Map<String, String> = emptyMap()
        if (attention != null) {
            attentionValues = AttentionWindows.inputsFor(attention).associate { spec ->
                spec.id to (attentionFields[spec.id]?.text?.toString().orEmpty())
            }
            val problems = AttentionWindows.problems(attention, attentionValues)
            if (problems.isNotEmpty()) {
                showConvertStatus(problems.joinToString(" "), error = true)
                return
            }
            AttentionWindows.inputsFor(attention).forEach { spec ->
                PrismSettings.setAttentionInput(
                    target.path,
                    attention.id,
                    spec.id,
                    attentionValues[spec.id].orEmpty().trim(),
                )
            }
        }

        compression?.let { PrismSettings.setCompressionMechanism(target.path, it.id) }
        moe?.let { PrismSettings.setForcedMoeConversion(target.path, it.id) }
        attention?.let { PrismSettings.setForcedAttentionWindow(target.path, it.id) }

        val parts = buildList<String> {
            compression?.let { add("compression: ${it.title}") }
            moe?.let { add("MoE: ${it.title}") }
            attention?.let { add("attention: ${it.title}") }
        }
        val summary = parts.joinToString("; ")
        val kolmogorovBudget = kolmogorovSeconds.text.toString().trim().toIntOrNull()
        if (compression == CompressionMechanism.KOLMOGOROV && (kolmogorovBudget == null || kolmogorovBudget < 1)) {
            showConvertStatus("Enter how many seconds the Kolmogorov search may take (a whole number, 1 or more).", error = true)
            return
        }
        // Kolmogorov and thermodynamic conversions are GGUF encodes: they run in the quantisation service (a
        // foreground service with a progress notification), and run alone -- they keep every tensor's shape.
        if (compression == CompressionMechanism.KOLMOGOROV || compression == CompressionMechanism.THERMODYNAMIC) {
            if (moe != null || attention != null) {
                showConvertStatus("${compression.title} runs on its own: clear the MoE and attention choices to use it.", error = true)
                return
            }
            val kolmogorov = compression == CompressionMechanism.KOLMOGOROV
            runCatching {
                KolmogorovCompression.start(
                    context, target,
                    level = if (kolmogorov) KolmogorovCompression.DEFAULT_LEVEL else com.prism.launcher.quant.PrismQuantizer.Level.TH4,
                    seconds = if (kolmogorov) kolmogorovBudget ?: 0 else 0,
                    label = if (kolmogorov) "Kolmogorov" else "Thermodynamic",
                )
            }.onSuccess { showConvertStatus(it, error = false) }
                .onFailure { showConvertStatus(it.message ?: "The conversion could not start.", error = true) }
            return
        }
        val request = ConversionRequest(
            compression = compression?.id,
            moe = moe?.id,
            attention = attention?.id,
            attentionInputs = attentionValues,
            modality = target.modality.name,
            displayName = target.displayName,
        )
        convertModel(target, request, summary)
    }

    /** Runs the real conversion on a worker thread and reports the file it wrote. */
    private fun convertModel(
        target: CompressionTargets.Target,
        request: ConversionRequest,
        summary: String,
    ) {
        if (savingSeparate) return
        savingSeparate = true
        convertButton.isEnabled = false
        convertButton.alpha = 0.5f
        saveSeparateCheck.isEnabled = false
        showConvertStatus(
            "Converting ${target.displayName} on device — $summary. This rewrites tensors and " +
                "can take a while…",
            error = false,
        )
        Thread({
            var lastPost = -1
            val outcome = runCatching {
                ConvertedModelStore.convert(target, request) { done, total, label ->
                    if (done == total || done - lastPost >= 8) {
                        lastPost = done
                        post {
                            if (selectedTarget()?.path == target.path && savingSeparate) {
                                showConvertStatus(
                                    "Converting ${target.displayName}: $label " +
                                        "($done/$total tensors)…",
                                    error = false,
                                )
                            }
                        }
                    }
                }
            }
            post {
                savingSeparate = false
                convertButton.isEnabled = true
                convertButton.alpha = 1f
                saveSeparateCheck.isEnabled = false
                if (selectedTarget()?.path != target.path) return@post
                outcome.onSuccess { result ->
                    val registration = if (result.registered) {
                        "Registered as ${result.displayName}."
                    } else {
                        "Not added to Models: the rewritten tensor shapes and names are not " +
                            "loadable by Prism's runtimes. The file is an export artifact."
                    }
                    val detail = result.details.take(4).joinToString(" ")
                    showConvertStatus(
                        "Converted ${target.displayName} — ${result.summary}. Saved to " +
                            "${result.modelPath}. $registration" +
                            (if (detail.isBlank()) "" else " $detail"),
                        error = false,
                    )
                }.onFailure { error ->
                    com.prism.launcher.PrismLogger.logError(
                        TAG,
                        "Conversion failed for ${target.path}",
                        error,
                    )
                    showConvertStatus(
                        "Conversion failed for ${target.displayName} — $summary. " +
                            (error.message ?: error.javaClass.simpleName),
                        error = true,
                    )
                }
            }
        }, "prism-model-conversion").start()
    }

    /**
     * Screens every applicable option without rewriting the checkpoint. Runs on a worker thread so
     * a background probe or a one-token generation cannot block the page.
     */
    private fun runSmokeTest() {
        val target = selectedTarget() ?: return
        if (smokeRunning || savingSeparate) return
        smokeRunning = true
        smokeButton.isEnabled = false
        smokeButton.alpha = 0.5f
        smokeStatus.visibility = View.VISIBLE
        smokeStatus.setTextColor(IosUi.secondaryLabel(context))
        smokeStatus.text = "Smoke testing ${target.displayName}…"
        Thread({
            val result = runCatching {
                CompressionSmokeTest.run(target) { stage ->
                    post {
                        if (selectedTarget()?.path == target.path && smokeRunning) {
                            smokeStatus.text = stage
                        }
                    }
                }
            }
            post {
                smokeRunning = false
                smokeButton.isEnabled = true
                smokeButton.alpha = 1f
                if (selectedTarget()?.path != target.path) return@post
                result.onSuccess { report ->
                    val applied = applySmokeWinners(target, report)
                    smokeStatus.text = report.summary +
                        (if (applied.isEmpty()) "" else "\n\nApplied: " + applied.joinToString("; ")) +
                        "\n\n" + report.lines.joinToString("\n")
                }.onFailure { error ->
                    smokeStatus.setTextColor(IosUi.destructive(context))
                    smokeStatus.text = "Smoke test failed for ${target.displayName}: " +
                        (error.message ?: error.javaClass.simpleName)
                }
            }
        }, "prism-compression-smoke-test").start()
    }

    /**
     * Takes the smoke test's winners and puts them into the real controls and settings. This is
     * deliberately not just a report: the user asked the test to leave the fastest acceptable
     * conversion selected, so the radio groups and the attention fields have to agree with the
     * persisted settings before Convert is pressed.
     */
    private fun applySmokeWinners(
        target: CompressionTargets.Target,
        report: CompressionSmokeTest.Report,
    ): List<String> {
        val applied = mutableListOf<String>()

        val compression = report.bestCompression?.id?.let(CompressionMechanism::fromId)
        if (compression != null && CompressionTargets.applies(target.modality, compression)) {
            PrismSettings.setCompressionMechanism(target.path, compression.id)
            mechanismGroup.check(MECHANISM_ID_BASE + compression.ordinal)
            showGuidance(target, compression)
            applied += "compression: ${compression.title}"
        }

        val moe = report.bestMoe?.id?.let(MoeConversion::fromId)
        if (moe != null && CompressionTargets.moeApplies(target.modality, moe)) {
            PrismSettings.setForcedMoeConversion(target.path, moe.id)
            moeGroup.check(MOE_ID_BASE + moe.ordinal)
            showMoeGuidance(target, moe)
            applied += "MoE: ${moe.title}"
        }

        val attention = report.bestAttention?.id?.let(AttentionWindowMechanism::fromId)
        if (attention != null && AttentionWindows.applies(attention, target.modality)) {
            // Inputs first: checking the radio row calls selectAttention -> renderAttentionInputs,
            // and those fields read the persisted values. Writing them afterwards would leave the
            // visible fields showing the previous mechanism's values.
            report.bestAttention?.inputs?.forEach { (field, value) ->
                PrismSettings.setAttentionInput(target.path, attention.id, field, value)
            }
            PrismSettings.setForcedAttentionWindow(target.path, attention.id)
            attentionGroup.check(ATTENTION_ID_BASE + attention.ordinal)
            renderAttentionInputs(target, attention)
            showAttentionGuidance(target, attention)
            applied += "attention: ${attention.title}"
        }

        report.bestPrompt?.let { best ->
            com.prism.launcher.prompt.PromptTechnique.entries.forEach { t ->
                PrismSettings.setPromptTechnique(target.path, t, t in best.techniques)
            }
            loadingPrompt = true
            promptChecks.forEach { (t, box) -> box.isChecked = t in best.techniques }
            loadingPrompt = false
            applied += "prompt processing: ${best.name}"
        }

        convertStatus.visibility = View.GONE
        return applied
    }

    private fun showConvertStatus(text: String, error: Boolean) {
        convertStatus.text = text
        convertStatus.setTextColor(
            if (error) IosUi.destructive(context) else IosUi.secondaryLabel(context)
        )
        convertStatus.visibility = View.VISIBLE
    }

    private fun selectMechanism(
        target: CompressionTargets.Target,
        mechanism: CompressionMechanism,
    ) {
        if (!CompressionTargets.applies(target.modality, mechanism)) return
        PrismSettings.setCompressionMechanism(target.path, mechanism.id)
        showGuidance(target, mechanism)
        convertStatus.visibility = View.GONE
    }

    private fun showGuidance(
        target: CompressionTargets.Target,
        mechanism: CompressionMechanism,
    ) {
        if (mechanism == CompressionMechanism.KOLMOGOROV) {
            val stored = PrismSettings.getAttentionInput(target.path, mechanism.id, KOLMOGOROV_SECONDS)
            if (kolmogorovSeconds.text.toString() != stored) kolmogorovSeconds.setText(stored.ifBlank { DEFAULT_KOLMOGOROV_SECONDS })
            kolmogorovCard.visibility = View.VISIBLE
        } else kolmogorovCard.visibility = View.GONE
        guideTitle.text = mechanism.title
        guideText.text = CompressionTargets.guidance(target.modality, mechanism)
        guideCard.visibility = View.VISIBLE
    }

    /**
     * One option as a direct child of its RadioGroup. The two-line label is a spanned string rather
     * than a wrapper layout because RadioGroup only enforces exclusivity over its direct children.
     */
    private fun radio(id: Int, title: String, detail: String): RadioButton {
        val text = if (detail.isBlank()) title else "$title\n$detail"
        val styled = SpannableString(text)
        if (detail.isNotBlank()) {
            val from = title.length + 1
            styled.setSpan(RelativeSizeSpan(0.78f), from, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            styled.setSpan(
                ForegroundColorSpan(IosUi.secondaryLabel(context)),
                from,
                text.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return RadioButton(context).apply {
            this.id = id
            this.text = styled
            textSize = 16f
            setTextColor(IosUi.label(context))
            buttonTintList = ColorStateList.valueOf(IosUi.accent(context))
            setPadding(
                IosUi.dp(context, 10f), IosUi.dp(context, 10f),
                IosUi.dp(context, 12f), IosUi.dp(context, 10f),
            )
            layoutParams = RadioGroup.LayoutParams(
                RadioGroup.LayoutParams.MATCH_PARENT,
                RadioGroup.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    private fun RadioGroup.checkedIndex(base: Int): Int {
        val checked = checkedRadioButtonId
        return if (checked < base) -1 else checked - base
    }

    private companion object {
        const val KOLMOGOROV_SECONDS = "seconds"
        const val DEFAULT_KOLMOGOROV_SECONDS = "600"
        const val TAG = "PrismCompressionView"
        const val MODEL_ID_BASE = 0x52_00_00
        const val MECHANISM_ID_BASE = 0x53_00_00
        const val MOE_ID_BASE = 0x54_00_00
        const val ATTENTION_ID_BASE = 0x55_00_00
    }
}
