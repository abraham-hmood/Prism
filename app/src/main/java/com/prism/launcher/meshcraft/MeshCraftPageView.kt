package com.prism.launcher.meshcraft

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.assetcraft.MeshCamera
import com.prism.launcher.assetcraft.MeshView
import com.prism.launcher.media.DocumentImport
import com.prism.launcher.media.ImportedText
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismDialogs
import com.prism.launcher.theme.PrismThemes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * MeshCraft on Android, and therefore in a headset: a VR panel builds this exact page.
 *
 * Two tabs, both of them honest about what they need. The prompt tab refuses to look busy until a
 * text model and a game mesh model are active, and says which is missing with a button to choose
 * it. The procedural tab needs no model at all, and its preview fills as soon as anything at all
 * has been imported -- a mesh, a texture, or a shader.
 *
 * The viewport is fixed-dark on purpose. A 3D scene is read against darkness; a translucent sheet
 * of the theme's colour would make the mesh float instead of sit in a world, which is the same
 * reason GameCraft and AssetCraft do it.
 */
class MeshCraftPageView(private val context: Context) : FrameLayout(context) {

    private val palette = PrismThemes.modeFor(IosUi.isDark(context)).palette
    private var scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var watch: Job? = null
    private val importer = DocumentImport(context)

    private lateinit var pageScroll: ScrollView
    private lateinit var textTab: LinearLayout
    private lateinit var proceduralTab: LinearLayout

    private lateinit var textChip: TextView
    private lateinit var meshChip: TextView
    private lateinit var gateView: TextView
    private lateinit var generateViewport: MeshViewport
    private lateinit var promptField: EditText
    private lateinit var generateButton: TextView
    private lateinit var generateStatus: TextView
    private lateinit var expandedView: TextView

    private lateinit var presetSpinner: Spinner
    private lateinit var textureButton: TextView
    private lateinit var shaderButton: TextView
    private lateinit var importSummary: TextView
    private lateinit var notesView: TextView
    private lateinit var paramsContainer: LinearLayout
    private lateinit var proceduralViewport: MeshViewport
    private lateinit var upscaleButton: TextView
    private lateinit var upscaleStatus: TextView
    private lateinit var familySpinner: Spinner

    private val fields = ArrayList<FieldBinder>()
    private var suppressFamilyCallback = false
    private var suppressPresetCallback = false
    private var presetReady = false
    private var familyReady = false
    private var lastPresetId = ""
    private var lastTab = MeshCraft.Tab.TEXT

    private class FieldBinder(val input: EditText, val commit: (Float) -> Unit) {
        fun apply() {
            val value = input.text.toString().replace(',', '.').trim().toFloatOrNull() ?: return
            commit(value)
        }
    }

    init {
        setBackgroundColor(palette.background.toInt())
        build()
        render(MeshCraft.state.value)

        watch = scope.launch {
            MeshCraft.state.collectLatest { state -> render(state) }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (scope.coroutineContext[Job]?.isActive != true) {
            scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        }
        if (watch?.isActive != true) {
            watch = scope.launch { MeshCraft.state.collectLatest { state -> render(state) } }
        }
        render(MeshCraft.state.value)
    }

    override fun onDetachedFromWindow() {
        watch?.cancel()
        watch = null
        importer.release()
        scope.cancel()
        super.onDetachedFromWindow()
    }

    // ── Structure ───────────────────────────────────────────────────────────────────────────────

    private fun build() {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(28f))
        }
        column.addView(
            TextView(context).apply {
                text = "MeshCraft"
                setTextColor(palette.text.toInt())
                textSize = 27f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            },
        )
        column.addView(
            TextView(context).apply {
                text = "A prompt that becomes a detailed mesh, and a procedural bench that " +
                    "upscales a mesh, its textures and its shaders without asking a model."
                setTextColor(palette.faint.toInt())
                textSize = 12f
                setLineSpacing(dp(2f).toFloat(), 1f)
                setPadding(0, dp(2f), 0, dp(10f))
            },
        )

        val tabs = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8f))
        }
        val textTabButton = tabButton("Prompt → mesh")
        val proceduralTabButton = tabButton("Procedural upscale")
        tabs.addView(textTabButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        tabs.addView(
            proceduralTabButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(6f)
            },
        )
        column.addView(tabs)

        textTabButton.setOnClickListener { MeshCraft.setTab(MeshCraft.Tab.TEXT) }
        proceduralTabButton.setOnClickListener { MeshCraft.setTab(MeshCraft.Tab.PROCEDURAL) }

        textTab = buildTextTab()
        proceduralTab = buildProceduralTab()
        column.addView(textTab)
        column.addView(proceduralTab)

        pageScroll = ScrollView(context).apply {
            isFillViewport = false
            addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(pageScroll)
        textTabButton.tag = "text-tab"
        proceduralTabButton.tag = "procedural-tab"
    }

    private fun tabButton(label: String): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 12.5f
        setTextColor(palette.text.toInt())
        background = rounded(palette.raised.toInt(), 12f)
        setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
        isClickable = true
        isFocusable = true
        contentDescription = label
    }

    // ── Tab one ─────────────────────────────────────────────────────────────────────────────────

    private fun buildTextTab(): LinearLayout {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(6f))
        }
        textChip = modelChip()
        meshChip = modelChip()
        chips.addView(textChip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        chips.addView(
            meshChip,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(6f)
            },
        )
        column.addView(chips)
        textChip.setOnClickListener { pickModel(text = true) }
        meshChip.setOnClickListener { pickModel(text = false) }

        gateView = TextView(context).apply {
            setTextColor(palette.destructive.toInt())
            textSize = 11.5f
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(2f), 0, dp(6f))
        }
        column.addView(gateView)

        generateViewport = MeshViewport()
        val frame = FrameLayout(context).apply {
            background = rounded(Color.rgb(8, 11, 18), 18f)
            clipToOutline = true
            minimumHeight = dp(240f)
        }
        frame.addView(generateViewport, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        column.addView(
            frame,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(260f)).apply {
                bottomMargin = dp(8f)
            },
        )

        promptField = EditText(context).apply {
            hint = "Describe a creature, a building, a prop or a scene"
            setTextColor(palette.text.toInt())
            setHintTextColor(palette.faint.toInt())
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            maxLines = 4
            background = rounded(palette.raised.toInt(), 13f)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        column.addView(promptField)

        generateButton = actionButton("Generate mesh", accent = true)
        column.addView(
            generateButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8f) },
        )
        generateButton.setOnClickListener {
            val typed = promptField.text.toString().trim()
            if (typed.isEmpty()) {
                Toast.makeText(context, "Describe what to make first", Toast.LENGTH_SHORT).show()
            } else if (!MeshCraft.generate(typed)) {
                MeshCraft.state.value.error?.let { message(it) }
            }
        }

        generateStatus = TextView(context).apply {
            setTextColor(palette.muted.toInt())
            textSize = 11.5f
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(8f), 0, 0)
        }
        column.addView(generateStatus)

        expandedView = TextView(context).apply {
            setTextColor(palette.faint.toInt())
            textSize = 11f
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(4f), 0, 0)
        }
        column.addView(expandedView)
        return column
    }

    private fun modelChip(): TextView = TextView(context).apply {
        textSize = 11.5f
        setTextColor(palette.text.toInt())
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        background = rounded(palette.raised.toInt(), 11f)
        setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
        isClickable = true
        isFocusable = true
    }

    private fun pickModel(text: Boolean) {
        val choices = if (text) MeshCraft.textChoices() else MeshCraft.meshChoices()
        val builder = PrismDialogs.Builder(context)
            .setTitle(if (text) "Text model" else "Game mesh generator")
        if (choices.isEmpty()) {
            builder.setMessage(
                if (text) {
                    "No text model yet. Import a GGUF on Models, or train one in ModelCraft's Text tab."
                } else {
                    "No game mesh generator yet. Train a Game model in ModelCraft, import a " +
                        "ModelCraft folder in Prism Settings, or import a mesh on AssetCraft."
                },
            )
        } else {
            val activeId = if (text) MeshCraft.activeTextId() else MeshCraft.activeMeshId()
            val labels = choices.map { choice ->
                (if (choice.id == activeId) "✓ " else "") + choice.name + "\n" + choice.detail
            }
            builder.setItems(labels.toTypedArray()) { _, which ->
                val choice = choices.getOrNull(which)
                if (text) MeshCraft.chooseText(choice) else MeshCraft.chooseMesh(choice)
                render(MeshCraft.state.value)
            }
        }
        builder.setNegativeButton("Cancel", null)
        builder.show()
    }

    // ── Tab two ─────────────────────────────────────────────────────────────────────────────────

    private fun buildProceduralTab(): LinearLayout {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        column.addView(section("Prebuilt target"))
        presetSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                MeshCraft.presets().map { it.label },
            )
            background = rounded(palette.raised.toInt(), 11f)
            contentDescription = "Prebuilt target"
        }
        column.addView(presetSpinner)
        presetSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                if (suppressPresetCallback || !presetReady) return
                val preset = MeshCraft.presets().getOrNull(position) ?: return
                MeshCraft.setPreset(preset.id)
                render(MeshCraft.state.value)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        column.addView(
            TextView(context).apply {
                setTextColor(palette.faint.toInt())
                textSize = 11f
                setLineSpacing(dp(2f).toFloat(), 1f)
                setPadding(0, dp(4f), 0, dp(8f))
                tag = "preset-detail"
            },
        )

        importSummary = TextView(context).apply {
            setTextColor(palette.muted.toInt())
            textSize = 11.5f
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(6f))
        }
        val meshButton = actionButton("Import mesh…")
        textureButton = actionButton("Import textures…")
        shaderButton = actionButton("Import shaders…")
        meshButton.setOnClickListener { pickFiles("mesh") }
        textureButton.setOnClickListener { pickFiles("texture") }
        shaderButton.setOnClickListener { pickFiles("shader") }
        column.addView(meshButton)
        column.addView(importSummary)
        column.addView(textureButton)
        column.addView(
            shaderButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6f) },
        )
        column.addView(
            TextView(context).apply {
                text = "Supported meshes: ${MeshCraft.meshExtensions().joinToString(", ") { ".$it" }}. " +
                    "Textures and shaders are extracted from the mesh when it names them; otherwise " +
                    "import them here. Shaders take a multi-file pick."
                setTextColor(palette.faint.toInt())
                textSize = 10.5f
                setLineSpacing(dp(2f).toFloat(), 1f)
                setPadding(0, dp(5f), 0, dp(2f))
            },
        )

        paramsContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(paramsContainer)

        proceduralViewport = MeshViewport()
        val frame = FrameLayout(context).apply {
            background = rounded(Color.rgb(8, 11, 18), 18f)
            clipToOutline = true
            minimumHeight = dp(240f)
        }
        frame.addView(proceduralViewport, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        column.addView(
            frame,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(270f)).apply {
                topMargin = dp(10f)
            },
        )

        upscaleButton = actionButton("Upscale", accent = true)
        column.addView(
            upscaleButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(9f) },
        )
        upscaleButton.setOnClickListener {
            commitFields()
            if (!MeshCraft.upscale()) {
                MeshCraft.state.value.error?.let { message(it) }
            }
        }

        upscaleStatus = TextView(context).apply {
            setTextColor(palette.muted.toInt())
            textSize = 11.5f
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(8f), 0, 0)
        }
        column.addView(upscaleStatus)

        notesView = TextView(context).apply {
            setTextColor(palette.faint.toInt())
            textSize = 10.5f
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(5f), 0, 0)
        }
        column.addView(notesView)
        return column
    }

    /**
     * Rebuilds every numeric control from the current targets.
     *
     * The fields are recreated rather than pushed into, because a preset replaces all of them at
     * once and a stale EditText showing the previous preset's value is the exact bug this avoids.
     */
    private fun rebuildParams(state: MeshCraft.State) {
        fields.clear()
        paramsContainer.removeAllViews()
        val mesh = state.meshTarget
        val texture = state.textureTarget
        val shader = state.shaderTarget

        paramsContainer.addView(section("Mesh target"))
        addField("Target polygons", mesh.polygons) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(polygons = value.toInt().coerceIn(4, 2_000_000)))
        }
        addField("Triangle size (px, min 1)", mesh.trianglePixels) { value ->
            MeshCraft.setMeshTarget(
                MeshCraft.state.value.meshTarget.copy(trianglePixels = value.coerceIn(1f, 64f)),
            )
        }
        addField("Subdivision surfaces", mesh.subdivision) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(subdivision = value.toInt().coerceIn(0, 6)))
        }
        addField("Remeshing isotropy", mesh.isotropy) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(isotropy = value.coerceIn(0f, 1f)))
        }
        addField("Screen error tolerance (px)", mesh.screenError) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(screenError = value.coerceAtLeast(0.01f)))
        }
        addField("Smooth strength", mesh.smoothStrength) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(smoothStrength = value.coerceIn(0f, 1f)))
        }
        addField("Crease angle (degrees)", mesh.creaseAngle) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(creaseAngle = value.coerceIn(0f, 180f)))
        }
        addField("Max tessellation factor", mesh.maxTessFactor) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(maxTessFactor = value.coerceIn(1f, 64f)))
        }
        addField("Displacement scale", mesh.displacement) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(displacement = value.coerceAtLeast(0f)))
        }
        addField("Displacement midpoint", mesh.midpoint) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(midpoint = value.coerceIn(0f, 1f)))
        }
        addField("Noise scale", mesh.noiseScale) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(noiseScale = value.coerceAtLeast(0.01f)))
        }
        addField("Noise octaves", mesh.octaves) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(octaves = value.toInt().coerceIn(1, 12)))
        }
        addField("Noise lacunarity", mesh.lacunarity) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(lacunarity = value.coerceIn(1.01f, 4f)))
        }
        addField("Noise gain", mesh.gain) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(gain = value.coerceIn(0.01f, 0.99f)))
        }
        addField("Ridged ↔ billow", mesh.ridged) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(ridged = value.coerceIn(0f, 1f)))
        }
        addField("Warp amount", mesh.warp) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(warp = value.coerceAtLeast(0f)))
        }
        addField("Warp scale", mesh.warpScale) { value ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(warpScale = value.coerceAtLeast(0.01f)))
        }
        paramsContainer.addView(noiseSpinner(mesh.noise, "Mesh displacement noise") { kind ->
            MeshCraft.setMeshTarget(MeshCraft.state.value.meshTarget.copy(noise = kind))
        })

        paramsContainer.addView(section("Texture target"))
        addField("Target width", texture.width) { value ->
            val current = MeshCraft.state.value
            MeshCraft.setTextureTarget(
                current.textureTarget.copy(width = value.toInt().coerceIn(1, ProceduralTexture.MAX_DIMENSION)),
            )
        }
        addField("Target height", texture.height) { value ->
            val current = MeshCraft.state.value
            MeshCraft.setTextureTarget(
                current.textureTarget.copy(height = value.toInt().coerceIn(1, ProceduralTexture.MAX_DIMENSION)),
            )
        }
        addField("Detail amount", texture.detail) { value ->
            MeshCraft.setTextureTarget(MeshCraft.state.value.textureTarget.copy(detail = value.coerceIn(0f, 1f)))
        }

        paramsContainer.addView(section("Shader target"))
        addField("Shader map width", shader.width) { value ->
            val clamped = MeshCraft.clampShader(value.toInt(), MeshCraft.state.value.shaderTarget.height)
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(width = clamped[0]))
        }
        addField("Shader map height", shader.height) { value ->
            val clamped = MeshCraft.clampShader(MeshCraft.state.value.shaderTarget.width, value.toInt())
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(height = clamped[1]))
        }
        familySpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                MeshCraft.families().map { it.label },
            )
            background = rounded(palette.raised.toInt(), 11f)
            contentDescription = "Shader type"
            setSelection(MeshCraft.families().indexOf(shader.family).coerceAtLeast(0))
        }
        familySpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                if (suppressFamilyCallback || !familyReady) return
                val chosen = MeshCraft.families().getOrNull(position) ?: return
                if (chosen != MeshCraft.state.value.family) MeshCraft.setFamily(chosen)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        familyReady = false
        familySpinner.post { familyReady = true }
        paramsContainer.addView(familySpinner)
        paramsContainer.addView(noiseSpinner(shader.noise, "Noise type") { kind ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(noise = kind))
        })
        addField("Screen error tolerance (px)", shader.screenError) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(screenError = value.coerceAtLeast(0.01f)))
        }
        addField("Smooth strength", shader.smoothStrength) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(smoothStrength = value.coerceIn(0f, 1f)))
        }
        addField("Crease angle (degrees)", shader.creaseAngle) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(creaseAngle = value.coerceIn(0f, 180f)))
        }
        addField("Max tessellation factor", shader.maxTessFactor) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(maxTessFactor = value.coerceIn(1f, 64f)))
        }
        addField("Displacement scale", shader.displacement) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(displacement = value.coerceAtLeast(0f)))
        }
        addField("Displacement midpoint", shader.midpoint) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(midpoint = value.coerceIn(0f, 1f)))
        }
        addField("Noise scale", shader.noiseScale) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(noiseScale = value.coerceAtLeast(0.01f)))
        }
        addField("Noise octaves", shader.octaves) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(octaves = value.toInt().coerceIn(1, 12)))
        }
        addField("Noise lacunarity", shader.lacunarity) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(lacunarity = value.coerceIn(1.01f, 4f)))
        }
        addField("Noise gain", shader.gain) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(gain = value.coerceIn(0.01f, 0.99f)))
        }
        addField("Ridged ↔ billow", shader.ridged) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(ridged = value.coerceIn(0f, 1f)))
        }
        addField("Warp amount", shader.warp) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(warp = value.coerceAtLeast(0f)))
        }
        addField("Warp scale", shader.warpScale) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(warpScale = value.coerceAtLeast(0.01f)))
        }
        addField("Specular strength", shader.specular) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(specular = value.coerceIn(0f, 4f)))
        }
        addField("Roughness", shader.roughness) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(roughness = value.coerceIn(0.01f, 1f)))
        }
        addField("Metallic", shader.metallic) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(metallic = value.coerceIn(0f, 1f)))
        }
        addField("Subsurface depth", shader.subsurfaceDepth) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(subsurfaceDepth = value.coerceIn(0f, 1f)))
        }
        addField("Anisotropy", shader.anisotropy) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(anisotropy = value.coerceIn(0f, 1f)))
        }
        addField("Anisotropy rotation (deg)", shader.anisotropyRotation) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(anisotropyRotation = value))
        }
        addField("Clearcoat", shader.clearcoat) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(clearcoat = value.coerceIn(0f, 1f)))
        }
        addField("Clearcoat roughness", shader.clearcoatRoughness) { value ->
            MeshCraft.setShaderTarget(
                MeshCraft.state.value.shaderTarget.copy(clearcoatRoughness = value.coerceIn(0.01f, 1f)),
            )
        }
        addField("Emission strength", shader.emission) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(emission = value.coerceAtLeast(0f)))
        }
        addField("Fresnel power", shader.fresnelPower) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(fresnelPower = value.coerceAtLeast(0.1f)))
        }
        addField("Normal detail", shader.normalDetail) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(normalDetail = value.coerceAtLeast(0f)))
        }
        addField("Albedo blend", shader.albedoBlend) { value ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(albedoBlend = value.coerceIn(0f, 1f)))
        }
        paramsContainer.addView(noiseSpinner(shader.noise, "Shader displacement noise") { kind ->
            MeshCraft.setShaderTarget(MeshCraft.state.value.shaderTarget.copy(noise = kind))
        })
    }

    private fun addField(label: String, value: Int, commit: (Float) -> Unit) =
        addField(label, value.toFloat(), commit)

    private fun addField(label: String, value: Float, commit: (Float) -> Unit) {
        val formatted = when {
            value == value.toInt().toFloat() && kotlin.math.abs(value) >= 1f -> value.toInt().toString()
            value == value.toInt().toFloat() -> value.toInt().toString()
            else -> String.format(java.util.Locale.ROOT, "%.3f", value).trimEnd('0').trimEnd('.')
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2f), 0, dp(2f))
        }
        row.addView(
            TextView(context).apply {
                text = label
                setTextColor(palette.muted.toInt())
                textSize = 11.5f
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val input = EditText(context).apply {
            setText(formatted)
            setTextColor(palette.text.toInt())
            textSize = 12.5f
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            gravity = Gravity.END
            setSingleLine(true)
            background = rounded(palette.raised.toInt(), 9f)
            setPadding(dp(9f), dp(6f), dp(9f), dp(6f))
            contentDescription = label
        }
        row.addView(
            input,
            LinearLayout.LayoutParams(dp(104f), LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        paramsContainer.addView(row)
        fields += FieldBinder(input, commit)
    }

    private fun commitFields() {
        fields.forEach { it.apply() }
    }

    private fun noiseSpinner(selected: NoiseKind, description: String, onPick: (NoiseKind) -> Unit): Spinner {
        val spinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                MeshCraft.noiseKinds().map { it.label },
            )
            background = rounded(palette.raised.toInt(), 11f)
            contentDescription = description
            setSelection(MeshCraft.noiseKinds().indexOf(selected).coerceAtLeast(0))
        }
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                MeshCraft.noiseKinds().getOrNull(position)?.let(onPick)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        return spinner
    }

    // ── Importing ───────────────────────────────────────────────────────────────────────────────

    /**
     * Opens the system multi-document picker, copies what was chosen into a staging folder and hands
     * the files to the engine.
     *
     * The picker's MIME filter is `*\/ *` for all three buttons: mesh, texture and shader formats
     * are mostly `application/octet-stream` on Android, and a filter would hide the very files the
     * user is looking for. The extension decides what a file is once it is here.
     */
    private fun pickFiles(kind: String) {
        val opened = importer.open(arrayOf("*/*")) { uris -> handlePicked(kind, uris) }
        if (!opened) return
    }

    private fun handlePicked(kind: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val files = withContext(Dispatchers.IO) { stage(uris, kind) }
            if (files.isEmpty()) {
                Toast.makeText(context, "Those files could not be copied", Toast.LENGTH_SHORT).show()
            } else {
                MeshCraft.importFiles(files)
            }
        }
    }

    private fun stage(uris: List<Uri>, kind: String): List<File> {
        val directory = File(context.cacheDir, "meshcraft-import/${System.currentTimeMillis().toString(36)}")
        directory.mkdirs()
        val files = ArrayList<File>()
        for (uri in uris) {
            val name = ImportedText.name(context, uri)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "imported" }
            val destination = File(directory, name)
            val ok = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    destination.outputStream().use { output -> input.copyTo(output) }
                }
                destination.isFile && destination.length() > 0
            }.getOrDefault(false)
            if (ok) files += destination
        }
        // A mesh's textures and shaders are often chosen in the same folder; carry them along when
        // the system handed over a whole selection, which is what makes "extract what it names" work.
        if (kind == "mesh") {
            runCatching {
                directory.listFiles()?.forEach { files += it }
            }
        }
        return files.distinct()
    }

    // ── Rendering ───────────────────────────────────────────────────────────────────────────────

    private fun render(state: MeshCraft.State) {
        if (!::generateViewport.isInitialized) return
        val textSelected = state.tab == MeshCraft.Tab.TEXT
        textTab.visibility = if (textSelected) View.VISIBLE else View.GONE
        proceduralTab.visibility = if (textSelected) View.GONE else View.VISIBLE
        (findViewWithTag<TextView>("text-tab"))?.let { button ->
            button.background = rounded(
                if (textSelected) palette.accent.toInt() else palette.raised.toInt(),
                12f,
            )
            button.setTextColor(
                if (textSelected) palette.onAccent.toInt() else palette.text.toInt(),
            )
        }
        (findViewWithTag<TextView>("procedural-tab"))?.let { button ->
            button.background = rounded(
                if (textSelected) palette.raised.toInt() else palette.accent.toInt(),
                12f,
            )
            button.setTextColor(
                if (textSelected) palette.text.toInt() else palette.onAccent.toInt(),
            )
        }

        val gate = MeshCraft.gate()
        textChip.text = "Text · " + (gate.textName.ifBlank { "choose…" })
        meshChip.text = "Mesh · " + (gate.meshName.ifBlank { "choose…" })
        gateView.text = if (gate.ready) "" else gate.reason
        gateView.visibility = if (gate.ready) View.GONE else View.VISIBLE

        generateButton.text = if (state.running && textSelected) state.stage else "Generate mesh"
        generateButton.alpha = if (state.running) 0.55f else 1f
        generateButton.isEnabled = !state.running
        generateStatus.text = when {
            state.error != null -> state.error
            state.running && textSelected -> "${state.stage} ${(state.progress * 100).toInt()}%"
            state.complete && textSelected -> "Done in ${"%.1f".format(state.millis / 1000.0)}s · ${state.note}"
            gate.ready -> MeshCraft.hint()
            else -> ""
        }
        generateStatus.setTextColor(
            if (state.error != null) palette.destructive.toInt() else palette.muted.toInt(),
        )
        expandedView.text = if (state.expandedPrompt.isNotBlank()) {
            "Expanded prompt: ${state.expandedPrompt}"
        } else {
            ""
        }
        generateViewport.state = state
        generateViewport.invalidate()

        // The preset shelf and every numeric control are rebuilt when the preset actually changed.
        val preset = state.preset
        if (preset.id != lastPresetId) {
            lastPresetId = preset.id
            suppressPresetCallback = true
            presetReady = false
            presetSpinner.setSelection(MeshCraft.presets().indexOfFirst { it.id == preset.id }.coerceAtLeast(0))
            presetSpinner.post {
                suppressPresetCallback = false
                presetReady = true
            }
            rebuildParams(state)
        } else if (!::paramsContainer.isInitialized || paramsContainer.childCount == 0) {
            rebuildParams(state)
        }
        (findViewWithTag<TextView>("preset-detail"))?.text = preset.detail

        importSummary.text = MeshCraft.describeImports().ifBlank { "Nothing imported yet." }
        // The texture and shader pickers appear only while the mesh has not supplied one, which is
        // what the page's specification asks for: an extracted material is not offered again.
        textureButton.visibility = if (state.hasTexture) View.GONE else View.VISIBLE
        shaderButton.visibility = if (state.importedShaders.isEmpty()) View.VISIBLE else View.GONE
        upscaleButton.text = if (state.running && !textSelected) state.stage else "Upscale"
        upscaleButton.alpha = if (state.running) 0.55f else 1f
        upscaleButton.isEnabled = !state.running
        upscaleStatus.text = when {
            state.error != null -> state.error
            state.running && !textSelected -> "${state.stage} ${(state.progress * 100).toInt()}%"
            state.complete && !textSelected -> "Done in ${"%.1f".format(state.millis / 1000.0)}s · ${state.note}"
            state.canUpscale -> "${state.triangles} triangles in the preview · " +
                "preset ${preset.label}"
            else -> "Import a mesh, its textures or its shaders — any one is enough."
        }
        upscaleStatus.setTextColor(
            if (state.error != null) palette.destructive.toInt() else palette.muted.toInt(),
        )
        notesView.text = state.notes
        proceduralViewport.state = state
        proceduralViewport.invalidate()

        // A family detected from an imported shader becomes the dropdown's selection.
        if (::familySpinner.isInitialized &&
            familySpinner.selectedItemPosition != MeshCraft.families().indexOf(state.family)
        ) {
            suppressFamilyCallback = true
            familyReady = false
            familySpinner.setSelection(MeshCraft.families().indexOf(state.family).coerceAtLeast(0))
            familySpinner.post {
                suppressFamilyCallback = false
                familyReady = true
            }
        }
        if (state.tab != lastTab) {
            lastTab = state.tab
            pageScroll.scrollTo(0, 0)
        }
    }

    private fun message(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    // ── Viewport ────────────────────────────────────────────────────────────────────────────────

    @Suppress("ViewConstructor")
    private inner class MeshViewport : View(context) {

        var state: MeshCraft.State = MeshCraft.State()

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1f).toFloat()
        }
        private var raster: Bitmap? = null
        private var backdrop: Paint? = null
        private var backdropHeight = -1

        private val scale = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (detector.scaleFactor > 0f) MeshCraft.zoom(1f / detector.scaleFactor)
                    return true
                }
            },
        )
        private val gestures = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true
                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float,
                ): Boolean {
                    if (scale.isInProgress) return false
                    MeshCraft.orbit(-distanceX, -distanceY)
                    return true
                }
            },
        )

        init {
            isClickable = true
            isFocusable = true
            contentDescription = "MeshCraft viewport. Drag to orbit, pinch to zoom."
        }

        override fun onDraw(canvas: Canvas) {
            drawBackdrop(canvas)
            val current = state
            if (current.scene.isEmpty()) {
                drawEmpty(canvas, current)
                return
            }
            val w = max(1, width)
            val h = max(1, height)
            val camera = if (current.camera.distance <= 0f) MeshCamera() else current.camera
            // The shared rasteriser draws a pixel buffer and this blits it once: a 1.2-million-
            // triangle result would otherwise be one Path per face on the UI thread.
            val pixels = MeshView.render(current.scene, w, h, camera, 0f, -1)
            val bitmap = raster?.takeIf { it.width == w && it.height == h }
                ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { raster = it }
            bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            if (current.running) {
                fill.color = Color.argb(170, 0, 0, 0)
                canvas.drawRect(0f, height - dpf(28f), width.toFloat(), height.toFloat(), fill)
                fill.color = Color.argb(235, 255, 255, 255)
                fill.textSize = dpf(10.5f)
                fill.textAlign = Paint.Align.LEFT
                canvas.drawText(current.stage.take(64), dpf(9f), height - dpf(10f), fill)
                fill.color = palette.accent.toInt()
                canvas.drawRect(
                    0f,
                    height - dpf(3f),
                    width * current.progress.coerceIn(0f, 1f),
                    height.toFloat(),
                    fill,
                )
            } else {
                fill.color = Color.argb(150, 0, 0, 0)
                canvas.drawRect(0f, height - dpf(24f), width.toFloat(), height.toFloat(), fill)
                fill.color = Color.WHITE
                fill.textSize = dpf(9.5f)
                fill.textAlign = Paint.Align.LEFT
                val resultTexture = current.resultTexture
                canvas.drawText(
                    "${current.triangles} triangles" +
                        if (resultTexture != null) {
                            " · ${resultTexture.width} × ${resultTexture.height} albedo"
                        } else {
                            ""
                        } +
                        if (current.resultShaders().isNotEmpty()) " · shader" else "",
                    dpf(9f),
                    height - dpf(8f),
                    fill,
                )
            }
        }

        private fun drawEmpty(canvas: Canvas, current: MeshCraft.State) {
            fill.color = Color.argb(150, 255, 255, 255)
            fill.textSize = dpf(12f)
            fill.textAlign = Paint.Align.CENTER
            canvas.drawText(
                if (current.tab == MeshCraft.Tab.TEXT) "The viewport is empty." else "Nothing imported yet.",
                width / 2f,
                height / 2f - dpf(8f),
                fill,
            )
            fill.color = Color.argb(105, 255, 255, 255)
            fill.textSize = dpf(10.5f)
            canvas.drawText(
                if (current.tab == MeshCraft.Tab.TEXT) {
                    "Describe something and press Generate."
                } else {
                    "Import a mesh, a texture or a shader."
                },
                width / 2f,
                height / 2f + dpf(12f),
                fill,
            )
            stroke.color = Color.argb(40, 255, 255, 255)
            canvas.drawRect(dpf(14f), dpf(14f), width - dpf(14f), height - dpf(14f), stroke)
        }

        private fun drawBackdrop(canvas: Canvas) {
            val paint = backdrop ?: Paint(Paint.ANTI_ALIAS_FLAG).also { backdrop = it }
            if (backdropHeight != height) {
                backdropHeight = height
                paint.shader = LinearGradient(
                    0f, 0f, width.toFloat().coerceAtLeast(1f), height.toFloat().coerceAtLeast(1f),
                    Color.rgb(8, 11, 18), Color.rgb(28, 38, 55), Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scale.onTouchEvent(event)
            gestures.onTouchEvent(event)
            return true
        }
    }

    private fun MeshCraft.State.resultShaders(): List<ProceduralShader.Source> =
        shader?.files.orEmpty()

    // ── Small widgets ───────────────────────────────────────────────────────────────────────────

    private fun actionButton(label: String, accent: Boolean = false): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 14f
        setTextColor(if (accent) palette.onAccent.toInt() else palette.text.toInt())
        background = rounded(if (accent) palette.accent.toInt() else palette.raised.toInt(), 13f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        isClickable = true
        isFocusable = true
        contentDescription = label
    }

    private fun section(title: String): TextView = TextView(context).apply {
        text = title
        setTextColor(palette.faint.toInt())
        textSize = 10f
        letterSpacing = 0.12f
        setPadding(0, dp(14f), 0, dp(5f))
        isAllCaps = false
    }

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(1f), Color.argb(28, 255, 255, 255))
    }

    private fun dp(value: Float): Int = IosUi.dp(context, value)

    private fun dpf(value: Float): Float = dp(value).toFloat()

    /** The page's own back contract: there is no inner screen to leave, so it always returns false. */
    fun onBack(): Boolean = false
}
