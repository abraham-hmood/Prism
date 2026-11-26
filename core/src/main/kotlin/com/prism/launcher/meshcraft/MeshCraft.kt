package com.prism.launcher.meshcraft

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.assetcraft.AssetCraft
import com.prism.launcher.assetcraft.GameMesh
import com.prism.launcher.assetcraft.MeshCamera
import com.prism.launcher.assetcraft.MeshDetail
import com.prism.launcher.assetcraft.MeshIO
import com.prism.launcher.assetcraft.MeshNode
import com.prism.launcher.assetcraft.MeshScene
import com.prism.launcher.messaging.PrismText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * MeshCraft: a prompt-to-mesh studio with a procedural bench beside it.
 *
 * ## Tab one is a chain, not one model
 *
 * The game mesh model's latent is small; asking it directly for "a weathered brass diving helmet
 * with a cracked porthole" gives the same helmet it gives for "helmet". The text model is therefore
 * not decoration: it rewrites the sentence into the concrete shape/material/detail description the
 * mesh model is good at reading, and only then is the mesh sampled and raised to a detailed
 * polygon budget. Both models have to be active before the button works, and the gate says which
 * one is missing rather than failing after a press.
 *
 * ## Tab two is arithmetic, not inference
 *
 * The procedural bench resamples a mesh, an albedo and a shader with fixed, inspectable maths:
 * welding and isotropic remeshing, crease-aware subdivision, a lattice noise field, separable
 * Catmull-Rom upscaling with a detail pass, and generated GLSL. No model, local or remote, is
 * consulted there, which is what makes it usable with an empty Models page and reproducible from a
 * seed.
 *
 * ## A result is a folder
 *
 * `Documents/MeshCraft/runs/<id>/` holds `mesh.obj` with its face colours, `albedo.png`,
 * `normal.png`, the generated shader stages, and `manifest.json` with every parameter. A finished
 * upscale can leave Prism through a file manager and open in Blender, Unity or Unreal without an
 * export step that has to be trusted.
 */
object MeshCraft {

    private const val TAG = "MeshCraft"
    private const val MAX_PROMPT = 1200
    private const val EXPANDED_CHARS = 900

    enum class Tab(val label: String) {
        TEXT("Prompt → mesh"),
        PROCEDURAL("Procedural upscale"),
    }

    data class Gate(
        val ready: Boolean,
        val textName: String,
        val meshName: String,
        val textReady: Boolean,
        val meshReady: Boolean,
        val reason: String,
    )

    data class State(
        val tab: Tab = Tab.TEXT,
        val presetId: String = MeshCraftPresets.default.id,
        val meshTarget: MeshTarget = MeshCraftPresets.default.mesh,
        val textureTarget: TextureTarget = MeshCraftPresets.default.texture,
        val shaderTarget: ShaderTarget = MeshCraftPresets.default.shader,
        val family: ShaderFamily = MeshCraftPresets.default.shader.family,
        val familyDetected: Boolean = false,
        val prompt: String = "",
        val running: Boolean = false,
        val stage: String = "",
        val progress: Float = 0f,
        val scene: MeshScene = MeshScene(),
        val camera: MeshCamera = MeshCamera(distance = 4.6f),
        val importedMesh: GameMesh? = null,
        val importedTexture: PrismImage? = null,
        val importedTextureCount: Int = 0,
        val importedShaders: List<ProceduralShader.Source> = emptyList(),
        val importedNames: List<String> = emptyList(),
        val notes: String = "",
        val resultMesh: GameMesh? = null,
        val resultTexture: PrismImage? = null,
        val resultNormal: PrismImage? = null,
        val shader: ProceduralShader.Result? = null,
        val expandedPrompt: String = "",
        val note: String = "",
        val error: String? = null,
        val complete: Boolean = false,
        val runDirectory: String = "",
        val millis: Long = 0L,
    ) {
        val hasTexture: Boolean get() = importedTexture != null || importedTextureCount > 0
        val hasShaders: Boolean get() = importedShaders.isNotEmpty()
        val canUpscale: Boolean get() = !running && (importedMesh != null || hasTexture || hasShaders)
        val isEmptyScene: Boolean get() = scene.isEmpty()
        val triangles: Int get() = scene.nodes.sumOf { it.mesh.triangleCount }
        val preset: MeshCraftPreset get() = MeshCraftPresets.byId(presetId)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun root(): File = File(PrismPlatform.host.documentsDir(), "MeshCraft").apply { mkdirs() }

    fun runDir(): File = File(root(), "runs").apply { mkdirs() }

    fun presets(): List<MeshCraftPreset> = MeshCraftPresets.all

    fun families(): List<ShaderFamily> = ShaderFamily.entries.toList()

    fun noiseKinds(): List<NoiseKind> = NoiseKind.entries.toList()

    fun meshExtensions(): Set<String> = MeshCraftImport.meshExtensions

    fun textureExtensions(): Set<String> = MeshCraftImport.textureExtensions

    fun shaderExtensions(): Set<String> = MeshCraftImport.shaderExtensions

    // ── The gate ────────────────────────────────────────────────────────────────────────────────

    fun gate(): Gate {
        val mesh = AssetCraft.activeGame()
        val text = AssetCraft.activeText()
        val localText = if (text == null) localTextLabel() else ""
        val textReady = text != null || localText.isNotBlank()
        val meshReady = mesh != null
        val reason = buildList {
            if (!meshReady) {
                add(
                    "No game mesh generator is active. Train one in ModelCraft's Game tab, import a " +
                        "ModelCraft game folder in Prism Settings, or set an imported mesh active on " +
                        "AssetCraft or GameCraft.",
                )
            }
            if (!textReady) {
                add(
                    "No text model is active. Import a GGUF on Models (it becomes the text model " +
                        "MeshCraft asks), or train one in ModelCraft's Text tab. The text model is " +
                        "what turns your sentence into the detailed description the mesh model reads.",
                )
            }
        }.joinToString("\n")
        return Gate(
            ready = meshReady && textReady,
            textName = text?.name ?: localText,
            meshName = mesh?.name.orEmpty(),
            textReady = textReady,
            meshReady = meshReady,
            reason = reason,
        )
    }

    private fun localTextLabel(): String {
        val path = PrismSettings.getLocalAiModelPath()
        if (path.isBlank()) return ""
        val file = File(path)
        if (!file.isFile) return ""
        return file.name.ifBlank { "Local text model" }
    }

    // ── Choosing what the chain runs on ─────────────────────────────────────────────────────────

    fun textChoices(): List<AssetCraft.Choice> = AssetCraft.textChoices()

    fun meshChoices(): List<AssetCraft.Choice> = AssetCraft.gameChoices()

    fun chooseText(choice: AssetCraft.Choice?) {
        AssetCraft.setActiveText(choice)
    }

    fun chooseMesh(choice: AssetCraft.Choice?) {
        AssetCraft.setActiveGame(choice)
    }

    fun activeTextId(): String = AssetCraft.activeTextId()

    fun activeMeshId(): String = AssetCraft.activeGameId()

    // ── Edits ───────────────────────────────────────────────────────────────────────────────────

    fun setTab(tab: Tab) {
        if (_state.value.tab != tab) _state.value = _state.value.copy(tab = tab, error = null)
    }

    fun setPrompt(value: String) {
        _state.value = _state.value.copy(prompt = value.take(MAX_PROMPT))
    }

    fun setFamily(family: ShaderFamily) {
        _state.value = _state.value.copy(
            family = family,
            shaderTarget = _state.value.shaderTarget.copy(family = family),
            familyDetected = false,
        )
    }

    fun setMeshTarget(target: MeshTarget) {
        _state.value = _state.value.copy(meshTarget = target)
    }

    fun setTextureTarget(target: TextureTarget) {
        _state.value = _state.value.copy(textureTarget = target)
    }

    fun setShaderTarget(target: ShaderTarget) {
        _state.value = _state.value.copy(shaderTarget = target, family = target.family)
    }

    /** A preset fills every field of all three targets, which is what "sets the defaults" means. */
    fun setPreset(id: String) {
        val preset = MeshCraftPresets.byId(id)
        val current = _state.value
        _state.value = current.copy(
            presetId = preset.id,
            meshTarget = preset.mesh,
            textureTarget = preset.texture,
            shaderTarget = preset.shader,
            family = preset.shader.family,
            familyDetected = false,
            note = "${preset.label}: ${preset.detail}",
            error = null,
        )
    }

    // ── Import ──────────────────────────────────────────────────────────────────────────────────

    /**
     * Imports a picked set of files and previews whatever could be read.
     *
     * The mesh, its textures and its shaders are independent: a texture alone is a material
     * preview, a shader alone is a plane carrying that family, and a mesh alone is the geometry with
     * a texture authored for it later. The preview is built immediately so the viewport is never a
     * blank rectangle after a successful pick.
     */
    fun importFiles(files: List<File>) {
        if (files.isEmpty()) return
        job?.cancel()
        _state.value = _state.value.copy(
            running = true,
            stage = "Reading ${files.first().name}…",
            progress = 0.05f,
            error = null,
            complete = false,
        )
        job = scope.launch {
            try {
                val bundle = MeshCraftImport.import(files)
                if (bundle.isEmpty) {
                    publish(
                        _state.value.copy(
                            running = false,
                            progress = 0f,
                            stage = "",
                            error = "Nothing in that selection could be read. Supported meshes: " +
                                MeshCraftImport.meshExtensions.joinToString(", ") + ".",
                        ),
                    )
                    return@launch
                }
                val previous = _state.value
                val texture = bundle.textures.firstOrNull() ?: previous.importedTexture
                val mesh = bundle.mesh ?: previous.importedMesh
                val family = bundle.family ?: previous.family
                val shaders = (bundle.shaders + previous.importedShaders)
                    .distinctBy { it.name + it.code.hashCode() }
                val previewMesh = ProceduralMesh.preview(preview(mesh, texture))
                val scene = MeshScene().apply { add(MeshNode(previewMesh)) }
                publish(
                    previous.copy(
                        running = false,
                        stage = "",
                        progress = 1f,
                        importedMesh = mesh,
                        importedTexture = texture,
                        importedTextureCount = if (texture != null) 1 else 0,
                        importedShaders = shaders,
                        importedNames = (previous.importedNames + bundle.textureFiles.map { it.name } +
                            bundle.meshFile?.let { listOf(it.name) }.orEmpty() +
                            bundle.shaders.map { it.name })
                            .distinct()
                            .take(24),
                        family = family,
                        familyDetected = bundle.family != null,
                        scene = scene,
                        camera = MeshCamera(distance = 4.6f),
                        resultMesh = null,
                        resultTexture = null,
                        resultNormal = null,
                        shader = null,
                        notes = bundle.notes.joinToString("\n"),
                        note = bundle.summary,
                        error = null,
                        complete = false,
                    ),
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                PrismPlatform.log.error(TAG, "Importing for MeshCraft failed", t)
                publish(
                    _state.value.copy(
                        running = false,
                        stage = "",
                        error = t.message ?: t::class.simpleName.orEmpty(),
                    ),
                )
            }
        }
    }

    fun clearImports() {
        job?.cancel()
        _state.value = State(
            tab = _state.value.tab,
            presetId = _state.value.presetId,
            meshTarget = _state.value.meshTarget,
            textureTarget = _state.value.textureTarget,
            shaderTarget = _state.value.shaderTarget,
            family = _state.value.family,
            prompt = _state.value.prompt,
            camera = MeshCamera(distance = 4.6f),
        )
    }

    fun resetCamera() {
        _state.value = _state.value.copy(camera = MeshCamera(distance = 4.6f))
    }

    fun orbit(dx: Float, dy: Float) {
        val camera = _state.value.camera
        _state.value = _state.value.copy(
            camera = camera.copy(
                yaw = camera.yaw + dx * 0.012f,
                pitch = (camera.pitch + dy * 0.01f).coerceIn(-1.15f, 1.15f),
            ),
        )
    }

    fun zoom(factor: Float) {
        val camera = _state.value.camera
        _state.value = _state.value.copy(
            camera = camera.copy(distance = (camera.distance * factor).coerceIn(2.2f, 14f)),
        )
    }

    // ── Tab one: prompt → mesh ──────────────────────────────────────────────────────────────────

    /**
     * Expands the prompt with the text model, samples the mesh model, and raises the result to a
     * detailed budget.
     *
     * The two steps are reported separately because they fail for different reasons. If the text
     * model has nothing to say the mesh model still runs on the user's own words, and the note says
     * so rather than pretending the prompt was expanded.
     */
    fun generate(prompt: String = _state.value.prompt): Boolean {
        val typed = prompt.trim().take(MAX_PROMPT)
        if (typed.isEmpty() || _state.value.running) return false
        val gate = gate()
        if (!gate.ready) {
            _state.value = _state.value.copy(
                tab = Tab.TEXT,
                error = gate.reason,
                stage = "Two models are required",
            )
            return false
        }
        job?.cancel()
        _state.value = _state.value.copy(
            tab = Tab.TEXT,
            running = true,
            stage = "Expanding the prompt…",
            progress = 0.05f,
            prompt = typed,
            error = null,
            complete = false,
            expandedPrompt = "",
            note = "",
        )
        val started = System.currentTimeMillis()
        job = scope.launch {
            try {
                val seed = seedOf(typed)
                val expanded = expand(typed)
                publish(
                    _state.value.copy(
                        expandedPrompt = expanded.text,
                        stage = "Sampling the mesh model…",
                        progress = 0.3f,
                    ),
                )
                val sampled = AssetCraft.sampleActive(expanded.text, seed)
                    ?: error(
                        "The active mesh generator could not be loaded. Choose a trained ModelCraft " +
                            "game model or an imported mesh in the model chip.",
                    )
                val budget = min(_state.value.meshTarget.polygons, GENERATED_TRIANGLES)
                    .coerceAtLeast(MIN_GENERATED_TRIANGLES)
                publish(_state.value.copy(stage = "Adding detail to the mesh…", progress = 0.55f))
                val detailed = MeshDetail.refine(sampled.mesh, budget, seed)
                publish(_state.value.copy(stage = "Painting the material…", progress = 0.75f))
                val albedo = ProceduralTexture.forged(
                    detailed,
                    GENERATED_TEXTURE,
                    GENERATED_TEXTURE,
                    seed,
                )
                val painted = ProceduralTexture.bake(detailed, albedo, 0.25f)
                val shader = ProceduralShader.upscale(
                    family = _state.value.family,
                    target = _state.value.shaderTarget.copy(width = 2048, height = 2048),
                    albedoWidth = albedo.width,
                    albedoHeight = albedo.height,
                    hasTexture = true,
                    importedName = _state.value.importedShaders.firstOrNull()?.name.orEmpty(),
                )
                val directory = save(
                    mesh = painted,
                    albedo = albedo,
                    normal = ProceduralTexture.normalMap(albedo, 1024, 1024),
                    shader = shader,
                    prompt = typed,
                    expanded = expanded.text,
                    preset = _state.value.preset,
                )
                val display = ProceduralMesh.preview(painted)
                publish(
                    _state.value.copy(
                        running = false,
                        stage = "",
                        progress = 1f,
                        scene = MeshScene().apply { add(MeshNode(display)) },
                        camera = MeshCamera(distance = 4.6f),
                        resultMesh = painted,
                        resultTexture = albedo,
                        resultNormal = null,
                        shader = shader,
                        complete = true,
                        millis = System.currentTimeMillis() - started,
                        runDirectory = directory?.absolutePath.orEmpty(),
                        note = buildString {
                            append("${painted.triangleCount} triangles")
                            append(" · ${albedo.width}² procedural albedo")
                            append(" · ${shader.family.label}")
                            if (expanded.model.isBlank()) {
                                append(" · the text model returned nothing, so your words were used")
                            } else {
                                append(" · expanded by ${expanded.model}")
                            }
                            if (display.triangleCount < painted.triangleCount) {
                                append(" · the viewport shows a ${display.triangleCount}-triangle preview")
                            }
                            if (sampled.note.isNotBlank()) append(" · ${sampled.note}")
                            if (directory != null) append(" · saved to ${directory.name}/")
                        },
                    ),
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                PrismPlatform.log.error(TAG, "Generating a MeshCraft mesh failed", t)
                publish(
                    _state.value.copy(
                        running = false,
                        stage = "",
                        progress = 0f,
                        error = t.message ?: t::class.simpleName.orEmpty(),
                    ),
                )
            }
        }
        return true
    }

    private data class Expanded(val text: String, val model: String)

    /**
     * The text model's rewrite.
     *
     * A ModelCraft text model is asked through the same path AssetCraft's wand uses; a GGUF set
     * active on Models is asked through [PrismText]. Either answer is flattened and capped, and an
     * empty answer falls back to the user's words rather than an empty prompt.
     */
    private suspend fun expand(typed: String): Expanded {
        val active = AssetCraft.activeText()
        if (active != null) {
            val rewritten = runCatching { AssetCraft.enhance(typed) }.getOrNull()
            if (!rewritten.isNullOrBlank()) {
                return Expanded(rewritten.take(EXPANDED_CHARS), active.name)
            }
            return Expanded(typed, "")
        }
        val label = localTextLabel()
        if (label.isBlank()) return Expanded(typed, "")
        val system = """
            You rewrite a request into one concrete prompt for a game mesh generator.
            Name the subject, its silhouette, the material, the colours, the scale and three
            distinguishing details. One paragraph, no preamble, no lists, no quotation marks.
        """.trimIndent()
        val answer = runCatching {
            PrismText.complete(system, typed, maxTokens = 260, temperature = 0.8f)
        }.getOrNull()
        val clean = answer?.replace(Regex("\\s+"), " ")?.trim()?.trim('"')?.take(EXPANDED_CHARS)
        return if (clean.isNullOrBlank()) Expanded(typed, "") else Expanded(clean, label)
    }

    // ── Tab two: procedural upscale ─────────────────────────────────────────────────────────────

    /**
     * Runs the three upscalers in order -- mesh, texture, shader -- and shows the result.
     *
     * The mesh step works on the imported mesh (or a material card when only a texture or shader was
     * imported), the texture step enlarges the imported albedo or authors one from the mesh's own
     * palette, and the shader step writes GLSL for the selected family. The texture is then baked
     * onto the result's face colours, because that is how the shared viewport shows a material.
     */
    fun upscale(): Boolean {
        val current = _state.value
        if (current.running) return false
        if (!current.canUpscale) {
            _state.value = current.copy(
                error = "Import a mesh, a texture or a shader first. Any one of the three is enough.",
            )
            return false
        }
        job?.cancel()
        _state.value = current.copy(
            tab = Tab.PROCEDURAL,
            running = true,
            stage = "Upscaling the mesh…",
            progress = 0.05f,
            error = null,
            complete = false,
            note = "",
        )
        val started = System.currentTimeMillis()
        job = scope.launch {
            try {
                val target = _state.value
                val seed = seedOf(target.prompt.ifBlank { "meshcraft" }) +
                    (target.importedMesh?.triangleCount ?: 0)
                val source = target.importedMesh ?: materialCard(target.importedTexture, target.family)
                val meshResult = ProceduralMesh.upscale(source, target.meshTarget)
                publish(
                    _state.value.copy(
                        stage = "Upscaling the texture…",
                        progress = 0.45f,
                        note = meshResult.summary,
                    ),
                )
                val texture = ProceduralTexture.upscale(
                    source = target.importedTexture,
                    target = target.textureTarget,
                    mesh = meshResult.mesh,
                    seed = seed,
                )
                publish(
                    _state.value.copy(
                        stage = "Writing the shader…",
                        progress = 0.75f,
                        note = meshResult.summary + " · " + texture.summary,
                    ),
                )
                val shader = ProceduralShader.upscale(
                    family = target.family,
                    target = target.shaderTarget,
                    albedoWidth = texture.albedo.width,
                    albedoHeight = texture.albedo.height,
                    hasTexture = true,
                    importedName = target.importedShaders.firstOrNull()?.name.orEmpty(),
                )
                val painted = ProceduralTexture.bake(meshResult.mesh, texture.albedo, 0.28f)
                val directory = save(
                    mesh = painted,
                    albedo = texture.albedo,
                    normal = texture.normal,
                    shader = shader,
                    prompt = target.prompt,
                    expanded = "",
                    preset = target.preset,
                )
                val display = ProceduralMesh.preview(painted)
                publish(
                    _state.value.copy(
                        running = false,
                        stage = "",
                        progress = 1f,
                        scene = MeshScene().apply { add(MeshNode(display)) },
                        camera = MeshCamera(distance = 4.6f),
                        resultMesh = painted,
                        resultTexture = texture.albedo,
                        resultNormal = texture.normal,
                        shader = shader,
                        complete = true,
                        millis = System.currentTimeMillis() - started,
                        runDirectory = directory?.absolutePath.orEmpty(),
                        note = buildString {
                            append(meshResult.summary)
                            append(" · ")
                            append(texture.summary)
                            append(" · ")
                            append(shader.summary)
                            if (display.triangleCount < painted.triangleCount) {
                                append(" · the viewport shows a ${display.triangleCount}-triangle preview")
                            }
                            if (directory != null) append(" · saved to ${directory.name}/")
                        },
                    ),
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                PrismPlatform.log.error(TAG, "The procedural upscale failed", t)
                publish(
                    _state.value.copy(
                        running = false,
                        stage = "",
                        progress = 0f,
                        error = t.message ?: t::class.simpleName.orEmpty(),
                    ),
                )
            }
        }
        return true
    }

    // ── Preview ─────────────────────────────────────────────────────────────────────────────────

    private fun preview(mesh: GameMesh?, texture: PrismImage?): GameMesh {
        if (mesh == null) return materialCard(texture, _state.value.family)
        return if (texture == null) mesh else ProceduralTexture.bake(mesh, texture, 0.3f)
    }

    /**
     * A card for an import that has no geometry.
     *
     * A texture or a shader on its own is still something to look at; a four-triangle card shows the
     * albedo and the family's colour instead of an empty viewport that would read as a failed import.
     */
    private fun materialCard(texture: PrismImage?, family: ShaderFamily): GameMesh {
        val colours = faceColourFor(family)
        val vertices = floatArrayOf(
            -1f, 0f, -1f,
            1f, 0f, -1f,
            1f, 0f, 1f,
            -1f, 0f, 1f,
        )
        val triangles = intArrayOf(0, 1, 2, 0, 2, 3)
        val mesh = GameMesh(
            name = "Material preview",
            vertices = vertices,
            triangles = triangles,
            color = colours,
            faceColors = IntArray(2) { colours },
        )
        return if (texture == null) mesh else ProceduralTexture.bake(mesh, texture, 0.1f)
    }

    private fun faceColourFor(family: ShaderFamily): Int = when (family) {
        ShaderFamily.PBR -> 0xFFB8C4D2.toInt()
        ShaderFamily.UNLIT -> 0xFF9BE7FF.toInt()
        ShaderFamily.TOON -> 0xFFFFD166.toInt()
        ShaderFamily.SUBSURFACE -> 0xFFF2A6A6.toInt()
        ShaderFamily.ANISOTROPIC -> 0xFFC9D1D9.toInt()
        ShaderFamily.CLEARCOAT -> 0xFF8FD3C7.toInt()
        ShaderFamily.CLOTH -> 0xFFD8B4A0.toInt()
        ShaderFamily.HAIR -> 0xFF9A7B5A.toInt()
        ShaderFamily.WATER -> 0xFF6FB3E0.toInt()
        ShaderFamily.GLASS -> 0xFFB9E6F2.toInt()
    }

    // ── Saving ──────────────────────────────────────────────────────────────────────────────────

    /**
     * Writes a run as a folder: the mesh, the maps, the shader stages and the manifest.
     *
     * Failure to save is not failure to compute: the result stays on screen and the note simply has
     * no path in it, which is better than throwing away a two-minute upscale because a directory
     * could not be created.
     */
    private fun save(
        mesh: GameMesh,
        albedo: PrismImage,
        normal: PrismImage,
        shader: ProceduralShader.Result,
        prompt: String,
        expanded: String,
        preset: MeshCraftPreset,
    ): File? = runCatching {
        val directory = File(runDir(), "mc-" + System.currentTimeMillis().toString(36))
        directory.mkdirs()
        MeshIO.writeObj(mesh, File(directory, "mesh.obj"))
        PrismPlatform.images.encodePng(albedo, File(directory, "albedo.png"))
        PrismPlatform.images.encodePng(normal, File(directory, "normal.png"))
        ProceduralShader.write(shader.files, directory)
        val target = _state.value
        File(directory, "manifest.json").writeText(
            buildString {
                appendLine("{")
                appendLine("  \"generator\": \"MeshCraft\",")
                appendLine("  \"ai_used\": ${if (expanded.isNotBlank() || prompt.isNotBlank()) true else false},")
                appendLine("  \"prompt\": ${quote(prompt)},")
                appendLine("  \"expanded_prompt\": ${quote(expanded)},")
                appendLine("  \"preset\": ${quote(preset.label)},")
                appendLine("  \"mesh\": {")
                appendLine("    \"triangles\": ${mesh.triangleCount},")
                appendLine("    \"vertices\": ${mesh.vertexCount},")
                appendLine("    \"target_polygons\": ${target.meshTarget.polygons},")
                appendLine("    \"triangle_pixels\": ${target.meshTarget.trianglePixels},")
                appendLine("    \"subdivision\": ${target.meshTarget.subdivision},")
                appendLine("    \"isotropy\": ${target.meshTarget.isotropy},")
                appendLine("    \"screen_error\": ${target.meshTarget.screenError},")
                appendLine("    \"smooth_strength\": ${target.meshTarget.smoothStrength},")
                appendLine("    \"crease_angle\": ${target.meshTarget.creaseAngle},")
                appendLine("    \"max_tess_factor\": ${target.meshTarget.maxTessFactor},")
                appendLine("    \"displacement\": ${target.meshTarget.displacement},")
                appendLine("    \"midpoint\": ${target.meshTarget.midpoint},")
                appendLine("    \"noise\": ${quote(target.meshTarget.noise.label)},")
                appendLine("    \"noise_scale\": ${target.meshTarget.noiseScale},")
                appendLine("    \"octaves\": ${target.meshTarget.octaves},")
                appendLine("    \"lacunarity\": ${target.meshTarget.lacunarity},")
                appendLine("    \"gain\": ${target.meshTarget.gain},")
                appendLine("    \"ridged\": ${target.meshTarget.ridged},")
                appendLine("    \"warp\": ${target.meshTarget.warp},")
                appendLine("    \"warp_scale\": ${target.meshTarget.warpScale}")
                appendLine("  },")
                appendLine("  \"texture\": {")
                appendLine("    \"width\": ${albedo.width},")
                appendLine("    \"height\": ${albedo.height},")
                appendLine("    \"files\": [\"albedo.png\", \"normal.png\"]")
                appendLine("  },")
                appendLine("  \"shader\": {")
                appendLine("    \"family\": ${quote(shader.family.label)},")
                appendLine("    \"width\": ${target.shaderTarget.width},")
                appendLine("    \"height\": ${target.shaderTarget.height},")
                appendLine("    \"stages\": [\"meshcraft.vert\", \"meshcraft.tesc\", \"meshcraft.tese\", \"meshcraft.frag\"]")
                appendLine("  },")
                appendLine("  \"imported\": [${target.importedNames.joinToString(", ") { quote(it) }}]")
                append("}")
            },
        )
        directory
    }.onFailure {
        PrismPlatform.log.warn(TAG, "Could not save a MeshCraft run: ${it.message}")
    }.getOrNull()

    private fun quote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", " ") + "\""

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────────

    private fun seedOf(text: String): Long =
        text.fold(1_125_899_906_842_597L) { seed, character -> seed * 31 + character.code }

    private fun publish(state: State) {
        _state.value = state
    }

    /** How detailed tab one's output is. Above this a phone preview spends seconds per frame. */
    private const val GENERATED_TRIANGLES = 450_000
    private const val MIN_GENERATED_TRIANGLES = 120_000
    private const val GENERATED_TEXTURE = 2048

    /** The line a page shows when nothing has been imported or generated yet. */
    fun hint(): String = when {
        _state.value.tab == Tab.TEXT -> if (gate().ready) {
            "Describe what to make. The text model expands it, then the mesh model draws it."
        } else {
            "Two models are required before MeshCraft can draw: ${gate().reason}"
        }
        else -> "Import a mesh, its textures or its shaders — any one is enough — then upscale."
    }

    fun describeImports(): String {
        val current = _state.value
        if (current.importedNames.isEmpty() && current.importedMesh == null) return ""
        return buildString {
            if (current.importedMesh != null) {
                append("${current.importedMesh.triangleCount} triangles")
            } else {
                append("no mesh")
            }
            append(" · ${current.importedTextureCount} texture")
            if (current.importedTextureCount != 1) append("s")
            append(" · ${current.importedShaders.size} shader")
            if (current.importedShaders.size != 1) append("s")
            if (current.importedNames.isNotEmpty()) {
                append(" · ")
                append(current.importedNames.take(3).joinToString(", "))
                if (current.importedNames.size > 3) append("…")
            }
        }
    }

    /** The format label for a picked file, used by the page's import buttons. */
    fun formatOf(file: File): String =
        file.extension.uppercase(Locale.ROOT).ifBlank { "FILE" }

    /** Clamps a user-typed target so a 1 px edge cannot ask for an impossible sheet. */
    fun clampTexture(width: Int, height: Int): TextureTarget = TextureTarget(
        width = width.coerceIn(1, ProceduralTexture.MAX_DIMENSION),
        height = height.coerceIn(1, ProceduralTexture.MAX_DIMENSION),
        detail = _state.value.textureTarget.detail,
    )

    /** The pixel range the mesh bench accepts, so the page and the engine agree. */
    val minTrianglePixels: Float get() = 1f
    val maxTrianglePixels: Float get() = 64f

    /** Clamps a shader map so the generated header cannot promise a size the device cannot hold. */
    fun clampShader(width: Int, height: Int): IntArray =
        intArrayOf(max(1, width.coerceAtMost(8192)), max(1, height.coerceAtMost(8192)))
}
