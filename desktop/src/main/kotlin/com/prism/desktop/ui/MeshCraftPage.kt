package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.launcher.assetcraft.AssetCraft
import com.prism.launcher.assetcraft.MeshView
import com.prism.launcher.meshcraft.MeshCraft
import com.prism.launcher.meshcraft.MeshTarget
import com.prism.launcher.meshcraft.NoiseKind
import com.prism.launcher.meshcraft.ProceduralTexture
import com.prism.launcher.meshcraft.ShaderFamily
import com.prism.launcher.meshcraft.ShaderTarget
import com.prism.launcher.meshcraft.TextureTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * MeshCraft on the desktop: the same two tabs, the same engine and the same numbers.
 *
 * The layout leans into the wider window: the procedural bench puts its controls on the left and the
 * viewport on the right, so a parameter can be changed while the result is in front of you. The
 * prompt tab keeps the canvas first and the field under it, the arrangement AssetCraft and ImageCraft
 * already use.
 *
 * The drafts are deliberate. Every field edits a local copy and the copy is handed to the engine
 * when Upscale is pressed, so a half-typed "1" does not launch a million-triangle remesh, and
 * choosing a preset replaces all three targets at once rather than one field at a time.
 */
@Composable
fun MeshCraftPage() {
    val colors = LocalPrismColors.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(MeshCraft.state.value) }
    var drafts by remember {
        mutableStateOf(
            Drafts(
                state.meshTarget,
                state.textureTarget,
                state.shaderTarget,
                state.family,
            ),
        )
    }
    var prompt by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var presetPicker by remember { mutableStateOf(false) }
    var familyPicker by remember { mutableStateOf(false) }
    var meshPicker by remember { mutableStateOf(false) }
    var textPicker by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) {
        MeshCraft.state.collect { state = it }
    }
    // A preset, or a shader detected in an import, replaces the whole draft: that is the promise of
    // "the selected prebuilt setting sets the defaults for all of these options".
    LaunchedEffect(state.presetId) {
        val preset = MeshCraft.presets().firstOrNull { it.id == state.presetId } ?: return@LaunchedEffect
        drafts = Drafts(preset.mesh, preset.texture, preset.shader, preset.shader.family)
    }
    LaunchedEffect(state.family) {
        if (state.familyDetected && drafts.family != state.family) {
            drafts = drafts.copy(family = state.family, shader = drafts.shader.copy(family = state.family))
        }
    }

    val gate = remember(refresh, state.running) { MeshCraft.gate() }
    val gameChoices = remember(refresh) { MeshCraft.meshChoices() }
    val textChoices = remember(refresh) { MeshCraft.textChoices() }
    val preset = remember(state.presetId) { MeshCraft.presets().firstOrNull { it.id == state.presetId } }

    PageScaffold(
        title = "MeshCraft",
        subtitle = "A prompt the text model expands before the mesh model draws it, and a procedural " +
            "bench that upscales a mesh, its textures and its shaders without a model.",
        actions = {
            IconButton(onClick = { refresh++ }) {
                Icon(Icons.Filled.Refresh, "Reload the model list")
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TabChip(
                    label = MeshCraft.Tab.TEXT.label,
                    selected = state.tab == MeshCraft.Tab.TEXT,
                ) { MeshCraft.setTab(MeshCraft.Tab.TEXT) }
                Spacer(Modifier.width(6.dp))
                TabChip(
                    label = MeshCraft.Tab.PROCEDURAL.label,
                    selected = state.tab == MeshCraft.Tab.PROCEDURAL,
                ) { MeshCraft.setTab(MeshCraft.Tab.PROCEDURAL) }
                Spacer(Modifier.weight(1f))
                if (preset != null) {
                    Text(preset.label, fontSize = 11.sp, color = colors.faint)
                }
            }

            if (state.tab == MeshCraft.Tab.TEXT) {
                PromptTab(
                    state = state,
                    gate = gate,
                    prompt = prompt,
                    onPromptChange = { prompt = it },
                    onPickText = { textPicker = true },
                    onPickMesh = { meshPicker = true },
                )
            } else {
                ProceduralTab(
                    state = state,
                    drafts = drafts,
                    onDrafts = { drafts = it },
                    onPickPreset = { presetPicker = true },
                    onPickFamily = { familyPicker = true },
                    onImport = { kind ->
                        val extensions = when (kind) {
                            "mesh" -> MeshCraft.meshExtensions()
                            "texture" -> MeshCraft.textureExtensions()
                            else -> MeshCraft.shaderExtensions()
                        }
                        val files = pickFiles(extensions, "Import $kind")
                        if (files.isNotEmpty()) MeshCraft.importFiles(files)
                    },
                    onUpscale = {
                        MeshCraft.setMeshTarget(drafts.mesh)
                        MeshCraft.setTextureTarget(drafts.texture)
                        MeshCraft.setShaderTarget(drafts.shader.copy(family = drafts.family))
                        if (!MeshCraft.upscale()) {
                            MeshCraft.state.value.error?.let { message = it }
                        }
                    },
                )
            }

            val status = when {
                state.error != null -> state.error.orEmpty()
                state.running -> "${state.stage} ${(state.progress * 100).toInt()}%"
                state.complete -> "Done in ${"%.1f".format(state.millis / 1000.0)}s · ${state.note}"
                message.isNotBlank() -> message
                else -> MeshCraft.hint()
            }
            Text(
                status,
                fontSize = 11.sp,
                color = if (state.error != null) colors.destructive else colors.faint,
                lineHeight = 16.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
    }

    if (presetPicker) {
        ChoiceDialog(
            title = "Prebuilt target",
            subtitle = "Each preset fills the mesh, texture and shader targets. Everything stays editable.",
            rows = MeshCraft.presets().map { item ->
                ChoiceRow(item.label, item.detail, item.id == state.presetId, isHeader = false)
            },
            onPick = { index ->
                MeshCraft.presets().getOrNull(index)?.let { MeshCraft.setPreset(it.id) }
                presetPicker = false
            },
            onDismiss = { presetPicker = false },
        )
    }

    if (familyPicker) {
        ChoiceDialog(
            title = "Shader type",
            subtitle = "An imported shader's family is selected automatically; this converts it.",
            rows = MeshCraft.families().map { family ->
                ChoiceRow(family.label, family.detail, family == drafts.family, isHeader = false)
            },
            onPick = { index ->
                MeshCraft.families().getOrNull(index)?.let { family ->
                    drafts = drafts.copy(family = family, shader = drafts.shader.copy(family = family))
                }
                familyPicker = false
            },
            onDismiss = { familyPicker = false },
        )
    }

    if (meshPicker) {
        ModelPicker(
            title = "Game mesh generator",
            empty = "No game mesh generator yet. Train one in ModelCraft's Game tab or import a mesh.",
            choices = gameChoices,
            activeId = MeshCraft.activeMeshId(),
            onPick = { choice ->
                MeshCraft.chooseMesh(choice)
                refresh++
                meshPicker = false
            },
            onImport = { files ->
                if (files.isNotEmpty()) {
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { AssetCraft.importGame(files) }
                        message = result.summary
                        refresh++
                    }
                }
            },
            onDismiss = { meshPicker = false },
        )
    }

    if (textPicker) {
        ModelPicker(
            title = "Text model",
            empty = "No text model yet. Import a GGUF on Models, or train one in ModelCraft.",
            choices = textChoices,
            activeId = MeshCraft.activeTextId(),
            onPick = { choice ->
                MeshCraft.chooseText(choice)
                refresh++
                textPicker = false
            },
            onImport = { files ->
                if (files.isNotEmpty()) {
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { AssetCraft.importText(files) }
                        message = result.summary
                        refresh++
                    }
                }
            },
            onDismiss = { textPicker = false },
        )
    }
}

private data class Drafts(
    val mesh: MeshTarget,
    val texture: TextureTarget,
    val shader: ShaderTarget,
    val family: ShaderFamily,
)

@Composable
private fun PromptTab(
    state: MeshCraft.State,
    gate: MeshCraft.Gate,
    prompt: String,
    onPromptChange: (String) -> Unit,
    onPickText: () -> Unit,
    onPickMesh: () -> Unit,
) {
    val colors = LocalPrismColors.current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ModelChip("TEXT MODEL", gate.textName, gate.textReady, onPickText)
            Spacer(Modifier.width(8.dp))
            ModelChip("MESH MODEL", gate.meshName, gate.meshReady, onPickMesh)
        }
        if (!gate.ready) {
            Text(
                gate.reason,
                fontSize = 11.sp,
                color = colors.destructive,
                lineHeight = 16.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Surface(
            color = Color(0xFF0D1119),
            shape = RoundedCornerShape(colors.cardRadius),
            modifier = Modifier.fillMaxWidth().weight(1f).heightIn(min = 240.dp).padding(top = 8.dp),
        ) {
            Box(Modifier.fillMaxSize()) {
                CraftViewport(state)
                if (state.scene.isEmpty() && gate.ready) {
                    Text(
                        "The viewport is empty. Describe something and press Generate.",
                        fontSize = 12.sp,
                        color = Color(0xFF7F8EA3),
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.Bottom) {
            Surface(
                color = colors.surfaceRaised,
                shape = RoundedCornerShape(colors.fieldRadius),
                modifier = Modifier.weight(1f),
            ) {
                BasicTextField(
                    value = prompt,
                    onValueChange = onPromptChange,
                    textStyle = TextStyle(color = colors.onSurface, fontSize = 14.sp),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                    decorationBox = { inner ->
                        if (prompt.isBlank()) {
                            Text(
                                "Describe a creature, a building, a prop or a scene…",
                                fontSize = 14.sp,
                                color = colors.faint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    },
                )
            }
            Spacer(Modifier.width(8.dp))
            ActionButton(
                label = if (state.running) "Generating…" else "Generate mesh",
                enabled = gate.ready && !state.running,
                accent = true,
            ) {
                if (!MeshCraft.generate(prompt)) {
                    MeshCraft.state.value.error?.let { }
                }
            }
            Spacer(Modifier.width(8.dp))
            ActionButton(label = "Clear", enabled = !state.scene.isEmpty()) {
                MeshCraft.clearImports()
            }
        }
        if (state.expandedPrompt.isNotBlank()) {
            Text(
                "Expanded prompt: ${state.expandedPrompt}",
                fontSize = 10.5.sp,
                color = colors.faint,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun ProceduralTab(
    state: MeshCraft.State,
    drafts: Drafts,
    onDrafts: (Drafts) -> Unit,
    onPickPreset: () -> Unit,
    onPickFamily: () -> Unit,
    onImport: (String) -> Unit,
    onUpscale: () -> Unit,
) {
    val colors = LocalPrismColors.current
    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .width(410.dp)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(end = 10.dp),
        ) {
            Text("PREBUILT TARGET", fontSize = 9.sp, letterSpacing = 1.1.sp, color = colors.faint)
            Spacer(Modifier.height(4.dp))
            Surface(
                color = colors.surfaceRaised,
                shape = RoundedCornerShape(9.dp),
                modifier = Modifier.fillMaxWidth().clickableRow(onPickPreset),
            ) {
                Row(
                    Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        state.preset.label,
                        fontSize = 12.5.sp,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text("Choose", fontSize = 11.sp, color = colors.accent)
                }
            }
            Text(
                state.preset.detail,
                fontSize = 10.5.sp,
                color = colors.faint,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ActionButton(label = "Mesh…", enabled = !state.running) { onImport("mesh") }
                if (!state.hasTexture) {
                    ActionButton(label = "Textures…", enabled = !state.running) { onImport("texture") }
                }
                if (!state.hasShaders) {
                    ActionButton(label = "Shaders…", enabled = !state.running) { onImport("shader") }
                }
            }
            Text(
                MeshCraft.describeImports().ifBlank { "Nothing imported yet." },
                fontSize = 11.sp,
                color = colors.muted,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
            if (state.notes.isNotBlank()) {
                Text(
                    state.notes,
                    fontSize = 10.sp,
                    color = colors.faint,
                    lineHeight = 14.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            ParamSection("MESH TARGET")
            NumberRow("Target polygons", drafts.mesh.polygons) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(polygons = it.toInt().coerceIn(4, 2_000_000))))
            }
            NumberRow("Triangle size (px)", drafts.mesh.trianglePixels) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(trianglePixels = it.coerceIn(1f, 64f))))
            }
            NumberRow("Subdivision surfaces", drafts.mesh.subdivision) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(subdivision = it.toInt().coerceIn(0, 6))))
            }
            NumberRow("Remeshing isotropy", drafts.mesh.isotropy) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(isotropy = it.coerceIn(0f, 1f))))
            }
            NumberRow("Screen error (px)", drafts.mesh.screenError) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(screenError = it.coerceAtLeast(0.01f))))
            }
            NumberRow("Smooth strength", drafts.mesh.smoothStrength) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(smoothStrength = it.coerceIn(0f, 1f))))
            }
            NumberRow("Crease angle (deg)", drafts.mesh.creaseAngle) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(creaseAngle = it.coerceIn(0f, 180f))))
            }
            NumberRow("Max tessellation factor", drafts.mesh.maxTessFactor) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(maxTessFactor = it.coerceIn(1f, 64f))))
            }
            NumberRow("Displacement scale", drafts.mesh.displacement) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(displacement = it.coerceAtLeast(0f))))
            }
            NumberRow("Displacement midpoint", drafts.mesh.midpoint) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(midpoint = it.coerceIn(0f, 1f))))
            }
            NumberRow("Noise scale", drafts.mesh.noiseScale) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(noiseScale = it.coerceAtLeast(0.01f))))
            }
            NumberRow("Noise octaves", drafts.mesh.octaves) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(octaves = it.toInt().coerceIn(1, 12))))
            }
            NumberRow("Noise lacunarity", drafts.mesh.lacunarity) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(lacunarity = it.coerceIn(1.01f, 4f))))
            }
            NumberRow("Noise gain", drafts.mesh.gain) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(gain = it.coerceIn(0.01f, 0.99f))))
            }
            NumberRow("Ridged ↔ billow", drafts.mesh.ridged) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(ridged = it.coerceIn(0f, 1f))))
            }
            NumberRow("Warp amount", drafts.mesh.warp) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(warp = it.coerceAtLeast(0f))))
            }
            NumberRow("Warp scale", drafts.mesh.warpScale) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(warpScale = it.coerceAtLeast(0.01f))))
            }
            NoiseRow(drafts.mesh.noise) {
                onDrafts(drafts.copy(mesh = drafts.mesh.copy(noise = it)))
            }

            ParamSection("TEXTURE TARGET")
            NumberRow("Target width", drafts.texture.width) {
                onDrafts(
                    drafts.copy(
                        texture = drafts.texture.copy(width = it.toInt().coerceIn(1, ProceduralTexture.MAX_DIMENSION)),
                    ),
                )
            }
            NumberRow("Target height", drafts.texture.height) {
                onDrafts(
                    drafts.copy(
                        texture = drafts.texture.copy(height = it.toInt().coerceIn(1, ProceduralTexture.MAX_DIMENSION)),
                    ),
                )
            }
            NumberRow("Detail amount", drafts.texture.detail) {
                onDrafts(drafts.copy(texture = drafts.texture.copy(detail = it.coerceIn(0f, 1f))))
            }

            ParamSection("SHADER TARGET")
            NumberRow("Shader map width", drafts.shader.width) {
                val clamped = MeshCraft.clampShader(it.toInt(), drafts.shader.height)
                onDrafts(drafts.copy(shader = drafts.shader.copy(width = clamped[0])))
            }
            NumberRow("Shader map height", drafts.shader.height) {
                val clamped = MeshCraft.clampShader(drafts.shader.width, it.toInt())
                onDrafts(drafts.copy(shader = drafts.shader.copy(height = clamped[1])))
            }
            Surface(
                color = colors.surfaceRaised,
                shape = RoundedCornerShape(9.dp),
                modifier = Modifier.fillMaxWidth().clickableRow(onPickFamily),
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Shader type · ${drafts.family.label}",
                        fontSize = 12.sp,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("Change", fontSize = 11.sp, color = colors.accent)
                }
            }
            Spacer(Modifier.height(4.dp))
            NumberRow("Screen error (px)", drafts.shader.screenError) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(screenError = it.coerceAtLeast(0.01f))))
            }
            NumberRow("Smooth strength", drafts.shader.smoothStrength) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(smoothStrength = it.coerceIn(0f, 1f))))
            }
            NumberRow("Crease angle (deg)", drafts.shader.creaseAngle) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(creaseAngle = it.coerceIn(0f, 180f))))
            }
            NumberRow("Max tessellation factor", drafts.shader.maxTessFactor) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(maxTessFactor = it.coerceIn(1f, 64f))))
            }
            NumberRow("Displacement scale", drafts.shader.displacement) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(displacement = it.coerceAtLeast(0f))))
            }
            NumberRow("Displacement midpoint", drafts.shader.midpoint) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(midpoint = it.coerceIn(0f, 1f))))
            }
            NumberRow("Noise scale", drafts.shader.noiseScale) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(noiseScale = it.coerceAtLeast(0.01f))))
            }
            NumberRow("Noise octaves", drafts.shader.octaves) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(octaves = it.toInt().coerceIn(1, 12))))
            }
            NumberRow("Noise lacunarity", drafts.shader.lacunarity) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(lacunarity = it.coerceIn(1.01f, 4f))))
            }
            NumberRow("Noise gain", drafts.shader.gain) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(gain = it.coerceIn(0.01f, 0.99f))))
            }
            NumberRow("Ridged ↔ billow", drafts.shader.ridged) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(ridged = it.coerceIn(0f, 1f))))
            }
            NumberRow("Warp amount", drafts.shader.warp) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(warp = it.coerceAtLeast(0f))))
            }
            NumberRow("Warp scale", drafts.shader.warpScale) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(warpScale = it.coerceAtLeast(0.01f))))
            }
            NumberRow("Specular strength", drafts.shader.specular) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(specular = it.coerceIn(0f, 4f))))
            }
            NumberRow("Roughness", drafts.shader.roughness) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(roughness = it.coerceIn(0.01f, 1f))))
            }
            NumberRow("Metallic", drafts.shader.metallic) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(metallic = it.coerceIn(0f, 1f))))
            }
            NumberRow("Subsurface depth", drafts.shader.subsurfaceDepth) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(subsurfaceDepth = it.coerceIn(0f, 1f))))
            }
            NumberRow("Anisotropy", drafts.shader.anisotropy) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(anisotropy = it.coerceIn(0f, 1f))))
            }
            NumberRow("Anisotropy rotation", drafts.shader.anisotropyRotation) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(anisotropyRotation = it)))
            }
            NumberRow("Clearcoat", drafts.shader.clearcoat) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(clearcoat = it.coerceIn(0f, 1f))))
            }
            NumberRow("Clearcoat roughness", drafts.shader.clearcoatRoughness) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(clearcoatRoughness = it.coerceIn(0.01f, 1f))))
            }
            NumberRow("Emission strength", drafts.shader.emission) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(emission = it.coerceAtLeast(0f))))
            }
            NumberRow("Fresnel power", drafts.shader.fresnelPower) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(fresnelPower = it.coerceAtLeast(0.1f))))
            }
            NumberRow("Normal detail", drafts.shader.normalDetail) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(normalDetail = it.coerceAtLeast(0f))))
            }
            NumberRow("Albedo blend", drafts.shader.albedoBlend) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(albedoBlend = it.coerceIn(0f, 1f))))
            }
            NoiseRow(drafts.shader.noise) {
                onDrafts(drafts.copy(shader = drafts.shader.copy(noise = it)))
            }
            Spacer(Modifier.height(10.dp))
        }

        Column(Modifier.weight(1f).fillMaxHeight()) {
            Surface(
                color = Color(0xFF0D1119),
                shape = RoundedCornerShape(colors.cardRadius),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                Box(Modifier.fillMaxSize()) {
                    CraftViewport(state)
                    Text(
                        if (state.scene.isEmpty()) {
                            "Import a mesh, a texture or a shader — any one is enough."
                        } else {
                            "${state.triangles} triangles · ${state.preset.label}"
                        },
                        fontSize = 10.5.sp,
                        color = Color(0xFF7F8EA3),
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ActionButton(
                    label = if (state.running) "Upscaling…" else "Upscale",
                    enabled = !state.running && state.canUpscale,
                    accent = true,
                ) { onUpscale() }
                Spacer(Modifier.width(8.dp))
                ActionButton(label = "Reset camera") { MeshCraft.resetCamera() }
                Spacer(Modifier.width(8.dp))
                ActionButton(
                    label = "Remove imports",
                    enabled = state.importedMesh != null || state.hasTexture || state.hasShaders,
                ) { MeshCraft.clearImports() }
            }
        }
    }
}

@Composable
private fun CraftViewport(state: MeshCraft.State) {
    Canvas(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1119))
            .pointerInput(state.scene.nodes.size) {
                detectDragGestures { change, drag ->
                    MeshCraft.orbit(drag.x, drag.y)
                    change.consume()
                }
            },
    ) {
        val width = size.width.toInt().coerceAtLeast(1)
        val height = size.height.toInt().coerceAtLeast(1)
        if (state.scene.isEmpty()) {
            drawCircle(
                color = Color(0xFF243246),
                radius = 3f,
                center = Offset(width / 2f, height / 2f),
            )
            return@Canvas
        }
        val frame = MeshView.frame(
            state.scene,
            state.camera,
            width,
            height,
            0f,
            -1,
        )
        drawRect(
            brush = Brush.verticalGradient(
                listOf(Color(frame.backgroundTop), Color(frame.backgroundBottom)),
            ),
        )
        for (line in frame.grid) {
            drawLine(
                Color(line.color),
                Offset(line.x1, line.y1),
                Offset(line.x2, line.y2),
                strokeWidth = line.width,
            )
        }
        for (face in frame.faces) {
            val path = Path().apply {
                moveTo(face.xs[0], face.ys[0])
                lineTo(face.xs[1], face.ys[1])
                lineTo(face.xs[2], face.ys[2])
                close()
            }
            drawPath(path, Color(face.color))
        }
    }
}

@Composable
private fun ParamSection(title: String) {
    val colors = LocalPrismColors.current
    Text(
        title,
        fontSize = 9.sp,
        letterSpacing = 1.1.sp,
        color = colors.faint,
        modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun NumberRow(label: String, value: Int, onChange: (Float) -> Unit) =
    NumberRow(label, value.toFloat(), onChange)

@Composable
private fun NumberRow(label: String, value: Float, onChange: (Float) -> Unit) {
    val colors = LocalPrismColors.current
    var text by remember(label, value) { mutableStateOf(formatValue(value)) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            color = colors.muted,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Surface(
            color = colors.surfaceRaised,
            shape = RoundedCornerShape(7.dp),
        ) {
            BasicTextField(
                value = text,
                onValueChange = { typed ->
                    text = typed
                    typed.replace(',', '.').toFloatOrNull()?.let(onChange)
                },
                textStyle = TextStyle(color = colors.onSurface, fontSize = 12.sp),
                singleLine = true,
                cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.accent),
                modifier = Modifier.width(92.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun NoiseRow(selected: NoiseKind, onPick: (NoiseKind) -> Unit) {
    val colors = LocalPrismColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Noise type", fontSize = 11.5.sp, color = colors.muted, modifier = Modifier.weight(1f))
        NoiseKind.entries.forEach { kind ->
            Surface(
                color = if (kind == selected) colors.accent else colors.surfaceRaised,
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier.padding(start = 3.dp).clickableRow { onPick(kind) },
            ) {
                Text(
                    kind.label.take(3),
                    fontSize = 10.sp,
                    color = if (kind == selected) Color(0xFF0D0D10) else colors.muted,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun ModelChip(label: String, value: String, ready: Boolean, onClick: () -> Unit) {
    val colors = LocalPrismColors.current
    Column {
        Text(label, fontSize = 9.sp, letterSpacing = 1.1.sp, color = colors.faint)
        Spacer(Modifier.height(3.dp))
        Surface(
            color = if (ready) colors.surfaceRaised else colors.surface,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.clickableRow(onClick),
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(6.dp).background(
                        if (ready) colors.accent else colors.destructive,
                        RoundedCornerShape(50),
                    ),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    value.ifBlank { "None active" },
                    fontSize = 12.sp,
                    color = if (value.isNotBlank()) colors.onSurface else colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(180.dp),
                )
            }
        }
    }
}

@Composable
private fun TabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalPrismColors.current
    Surface(
        color = if (selected) colors.accent else colors.surfaceRaised,
        shape = RoundedCornerShape(9.dp),
        modifier = Modifier.clickableRow(onClick),
    ) {
        Text(
            label,
            fontSize = 12.5.sp,
            color = if (selected) Color(0xFF0D0D10) else colors.onSurface,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun ActionButton(
    label: String,
    enabled: Boolean = true,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalPrismColors.current
    Surface(
        color = when {
            !enabled -> colors.surface
            accent -> colors.accent
            else -> colors.surfaceRaised
        },
        shape = RoundedCornerShape(colors.buttonRadius),
        modifier = Modifier.then(if (enabled) Modifier.clickableRow(onClick) else Modifier),
    ) {
        Row(
            Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                fontSize = 12.sp,
                color = when {
                    !enabled -> colors.faint
                    accent -> Color(0xFF0D0D10)
                    else -> colors.onSurface
                },
            )
        }
    }
}

private data class ChoiceRow(
    val title: String,
    val subtitle: String,
    val selected: Boolean,
    val isHeader: Boolean,
)

@Composable
private fun ChoiceDialog(
    title: String,
    subtitle: String,
    rows: List<ChoiceRow>,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalPrismColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text(title) },
        text = {
            Column(Modifier.width(520.dp)) {
                Text(subtitle, fontSize = 12.sp, color = colors.faint, lineHeight = 17.sp)
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(rows.size) { index ->
                        val row = rows[index]
                        Row(
                            Modifier.fillMaxWidth().clickableRow { onPick(index) }.padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (row.selected) {
                                Icon(
                                    Icons.Filled.Check,
                                    "Selected",
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            } else {
                                Spacer(Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                Text(row.title, fontSize = 13.sp)
                                Text(
                                    row.subtitle,
                                    fontSize = 11.sp,
                                    color = colors.faint,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun ModelPicker(
    title: String,
    empty: String,
    choices: List<AssetCraft.Choice>,
    activeId: String,
    onPick: (AssetCraft.Choice?) -> Unit,
    onImport: (List<File>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalPrismColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            TextButton(onClick = { onImport(pickFiles(MeshCraft.meshExtensions(), "Import a model")) }) {
                Icon(Icons.Filled.Folder, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("Import")
            }
        },
        title = { Text(title) },
        text = {
            Column(Modifier.width(480.dp).heightIn(max = 420.dp)) {
                if (choices.isEmpty()) {
                    Text(empty, fontSize = 12.sp, color = colors.muted)
                } else {
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        items(choices) { choice ->
                            Row(
                                Modifier.fillMaxWidth().clickableRow { onPick(choice) }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (choice.id == activeId) {
                                    Icon(
                                        Icons.Filled.Check,
                                        "Active",
                                        tint = colors.accent,
                                        modifier = Modifier.size(17.dp),
                                    )
                                } else {
                                    Spacer(Modifier.size(17.dp))
                                }
                                Spacer(Modifier.width(9.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(choice.name, fontSize = 13.sp)
                                    Text(
                                        choice.detail,
                                        fontSize = 11.sp,
                                        color = colors.faint,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { onPick(null) }) {
                    Icon(Icons.Filled.Delete, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Clear the active choice", fontSize = 12.sp)
                }
            }
        },
    )
}

private fun formatValue(value: Float): String = when {
    value == value.toInt().toFloat() -> value.toInt().toString()
    else -> String.format(Locale.ROOT, "%.3f", value).trimEnd('0').trimEnd('.')
}

private fun pickFiles(extensions: Set<String>, title: String): List<File> {
    val chooser = JFileChooser().apply {
        dialogTitle = title
        isMultiSelectionEnabled = true
        fileSelectionMode = JFileChooser.FILES_ONLY
        isAcceptAllFileFilterUsed = false
        addChoosableFileFilter(
            FileNameExtensionFilter(
                extensions.joinToString(", ") { it.uppercase(Locale.ROOT) },
                *extensions.toTypedArray(),
            ),
        )
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        chooser.selectedFiles.toList()
    } else {
        emptyList()
    }
}
