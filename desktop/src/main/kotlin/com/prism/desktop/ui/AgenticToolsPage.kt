package com.prism.desktop.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.core.PrismPlatform
import com.prism.launcher.AppDatabase
import com.prism.launcher.PrismSettings
import com.prism.launcher.agentic.AgenticBuiltinTools
import com.prism.launcher.agentic.AgenticEngine
import com.prism.launcher.agentic.AgenticSyntaxEntity
import com.prism.launcher.agentic.AgenticToolEntity
import com.prism.launcher.agentic.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Agentic tools: the builtins, user-imported HTTP tools, syntax profiles, and a live loop.
 *
 * THE ENGINE IS ENTIRELY IN :core NOW. `AgenticEngine`, `AgenticToolExecutor` and
 * `AgenticBuiltinTools` all moved; the two tools that touched the machine -- `launch_app` and
 * `list_installed_apps` -- were rewritten onto `AppCatalog`, which is the capability that made
 * the rest of the file portable. This page is a list and a transcript.
 *
 * ONE BUILTIN IS PLATFORM-GATED and shown as such: `p2p_host_folder` needs the mesh DNS manager,
 * which is not ported. It appears in the list, disabled, with the reason -- the same
 * disabled-not-hidden rule the browser menu follows, so the capability is discoverable before the
 * platform can offer it.
 */
@Composable
fun AgenticToolsPage() {
    val scope = rememberCoroutineScope()
    val colors = LocalPrismColors.current

    var tools by remember { mutableStateOf<List<AgenticToolEntity>>(emptyList()) }
    var syntaxes by remember { mutableStateOf<List<AgenticSyntaxEntity>>(emptyList()) }
    var activeSyntax by remember { mutableStateOf(PrismSettings.getActiveAgenticSyntaxId()) }
    var enabled by remember { mutableStateOf(PrismSettings.getAgenticToolsEnabled()) }
    var refresh by remember { mutableStateOf(0) }

    var prompt by remember { mutableStateOf("") }
    var transcript by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var addingTool by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    val q = query.trim()
    val allToolChoices = remember(tools) {
        AgenticBuiltinTools.ALL.map { ToolChoice.Builtin(it) } +
            tools.map { ToolChoice.Custom(it) }
    }
    // Pick the discovery set once for this visit, after the imported tools have loaded. Typing in
    // the search field must not reshuffle the list underneath the user.
    var featuredTools by remember { mutableStateOf<List<ToolChoice>?>(null) }
    var toolsLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(toolsLoaded, tools) {
        if (toolsLoaded && featuredTools == null) {
            featuredTools = allToolChoices.shuffled().take(10)
        }
    }
    val shownTools = if (q.isEmpty()) featuredTools.orEmpty() else allToolChoices.filter { it.matches(q) }
    val visibleSyntaxes = if (q.isEmpty()) syntaxes else syntaxes.filter { it.name.contains(q, true) }

    LaunchedEffect(refresh) {
        val dao = AppDatabase.get().agenticDao()
        val loaded = withContext(Dispatchers.IO) { dao.getAllTools() to dao.getAllSyntaxes() }
        tools = loaded.first
        syntaxes = loaded.second
        toolsLoaded = true
    }

    PageScaffold("Agentic Tools", "Let a model call real tools and feed the results back") {
        Column(Modifier.verticalScroll(rememberScrollState())) {

            SectionHeader("TOOL CALLING")
            Card {
                ToggleRow(
                    title = "Enable agentic tools",
                    detail = "When on, a chat turn with no attached image runs through the " +
                        "tool-calling loop instead of a single generation.",
                    checked = enabled,
                    onChange = {
                        enabled = it
                        PrismSettings.setAgenticToolsEnabled(it)
                    },
                )
            }

            Spacer(Modifier.height(16.dp))

            SectionHeader("FIND A TOOL")
            Card {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search by name, description or endpoint", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Filled.Search, null, tint = colors.faint) },
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                )
            }

            Spacer(Modifier.height(16.dp))

            SectionHeader(
                if (q.isEmpty()) "TOOLS · 10 OF ${allToolChoices.size}"
                else "SEARCH RESULTS · ${shownTools.size}"
            )
            Card {
                if (shownTools.isEmpty()) {
                    Text(
                        "No tools match \"$q\".",
                        fontSize = 12.sp, color = colors.faint,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                shownTools.forEachIndexed { i, choice ->
                    if (i > 0) Hairline()
                    when (choice) {
                        is ToolChoice.Builtin -> {
                            val tool = choice.tool
                            // ToolDefinition is keyed by `name`, which for a builtin IS its id.
                            val gated = tool.name == AgenticBuiltinTools.ID_P2P_HOST &&
                                AgenticBuiltinTools.p2pHostHandler == null
                            BuiltinRow(tool.name, tool.description, gated)
                        }
                        is ToolChoice.Custom -> CustomToolRow(
                            tool = choice.tool,
                            onToggle = { on ->
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        AppDatabase.get().agenticDao()
                                            .upsertTool(choice.tool.copy(enabled = on))
                                    }
                                    refresh++
                                }
                            },
                            onDelete = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        AppDatabase.get().agenticDao().deleteTool(choice.tool.id)
                                    }
                                    refresh++
                                }
                            },
                        )
                    }
                }
                Hairline()
                Row(
                    Modifier.fillMaxWidth().clickableRow { addingTool = true }
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Add, null, tint = colors.accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(9.dp))
                    Text("Add an HTTP tool", fontSize = 13.sp, color = colors.accent)
                }
            }
            SectionFooter(
                if (q.isEmpty()) {
                    "Showing ten randomly chosen tools from the full built-in and imported " +
                        "catalogue. Search to see the rest; custom tools can be enabled, tested " +
                        "or deleted from here."
                } else {
                    "Showing all ${shownTools.size} tools matching \"$q\"."
                }
            )

            Spacer(Modifier.height(16.dp))

            if (q.isEmpty() || visibleSyntaxes.isNotEmpty()) {
            SectionHeader("SYNTAX PROFILE")
            Card {
                SyntaxRow("Automatic (native tool calling, prompt when refused)", activeSyntax == null) {
                    PrismSettings.setActiveAgenticSyntaxId(null)
                    activeSyntax = null
                }
                visibleSyntaxes.forEach { syntax ->
                    Hairline()
                    SyntaxRow(syntax.name, activeSyntax == syntax.id) {
                        PrismSettings.setActiveAgenticSyntaxId(syntax.id)
                        activeSyntax = syntax.id
                    }
                }
            }
            SectionFooter(
                "Tools work with any text model, including ones never trained for tool calling. " +
                    "Cloud and Ollama models first receive every tool through their native " +
                    "tool-calling field; a model whose server refuses it is switched to Prism's " +
                    "default profile automatically and remembered. Local models, P2P models and " +
                    "the platform's own engines always use the profile, which puts each tool's " +
                    "name, description and arguments in the prompt. Calls are recognised in that " +
                    "format and in the shapes untrained models improvise: JSON blocks, " +
                    "[TOOL_CALLS], <function=…> and Action/Action Input. An imported profile " +
                    "replaces the default when one is selected."
            )
            }

            Spacer(Modifier.height(16.dp))

            SectionHeader("RUN A TURN")
            Card {
                CommittingField(prompt, modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    prompt = it
                }
                Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Button(
                        enabled = enabled && prompt.isNotBlank() && !running,
                        onClick = {
                            running = true
                            transcript = ""
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    try {
                                        val (answer, _) = AgenticEngine.run(
                                            userText = prompt,
                                            onToken = { transcript += it },
                                            onReasoning = null,
                                        )
                                        if (transcript.isBlank()) transcript = answer
                                    } catch (e: Exception) {
                                        transcript = "Failed: ${e.message}"
                                        PrismPlatform.log.error("Prism/agentic", "Run failed", e)
                                    }
                                }
                                running = false
                            }
                        },
                    ) { Text(if (running) "Running…" else "Run") }
                }
                if (transcript.isNotEmpty()) {
                    Hairline()
                    Text(
                        transcript,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            SectionFooter(
                "The loop runs at most five iterations. Tool results are fed back verbatim, so " +
                    "a failing tool tells the model what went wrong rather than disappearing."
            )

            Spacer(Modifier.height(20.dp))
        }
    }

    if (addingTool) {
        AddToolDialog(
            onDismiss = { addingTool = false },
            onAdd = { entity ->
                scope.launch {
                    withContext(Dispatchers.IO) { AppDatabase.get().agenticDao().upsertTool(entity) }
                    addingTool = false
                    refresh++
                }
            },
        )
    }
}

@Composable
private fun BuiltinRow(name: String, description: String, gated: Boolean) {
    val colors = LocalPrismColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp).alphaIf(!gated),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            if (gated) Icons.Filled.Block else Icons.Filled.CheckCircle,
            null,
            tint = if (gated) colors.faint else colors.accent,
            modifier = Modifier.size(15.dp).padding(top = 2.dp),
        )
        Spacer(Modifier.width(11.dp))
        Column {
            Text(name, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            Text(
                if (gated) "Needs the mesh DNS manager, which is not ported to desktop yet."
                else description,
                fontSize = 11.sp, color = colors.faint, lineHeight = 15.sp,
            )
        }
    }
}

@Composable
private fun CustomToolRow(
    tool: AgenticToolEntity,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalPrismColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tool.name, fontSize = 14.sp)
            Text(
                "${tool.httpMethod} ${tool.httpUrl}",
                fontSize = 11.sp, color = colors.faint,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(checked = tool.enabled, onCheckedChange = onToggle)
        Spacer(Modifier.width(8.dp))
        Icon(
            Icons.Filled.Close, "Delete",
            tint = colors.faint,
            modifier = Modifier.size(15.dp).clickableRow(onDelete),
        )
    }
}

/** One row in the searchable, sampled tool inventory. */
private sealed interface ToolChoice {
    data class Builtin(val tool: ToolDefinition) : ToolChoice
    data class Custom(val tool: AgenticToolEntity) : ToolChoice
}

private fun ToolChoice.matches(query: String): Boolean = when (this) {
    is ToolChoice.Builtin ->
        tool.name.contains(query, ignoreCase = true) ||
            tool.description.contains(query, ignoreCase = true)
    is ToolChoice.Custom ->
        tool.name.contains(query, ignoreCase = true) ||
            tool.description.contains(query, ignoreCase = true) ||
            tool.httpUrl.contains(query, ignoreCase = true) ||
            tool.httpMethod.contains(query, ignoreCase = true)
}

@Composable
private fun SyntaxRow(label: String, active: Boolean, onSelect: () -> Unit) {
    val colors = LocalPrismColors.current
    Row(
        Modifier.fillMaxWidth().clickableRow(onSelect).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (active) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked,
            null,
            tint = if (active) colors.accent else colors.faint,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(11.dp))
        Text(label, fontSize = 13.sp)
    }
}

@Composable
private fun AddToolDialog(onDismiss: () -> Unit, onAdd: (AgenticToolEntity) -> Unit) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("GET") }
    var url by remember { mutableStateOf("https://") }
    var parameters by remember {
        mutableStateOf("""{"type":"object","properties":{}}""")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && url.length > 8,
                onClick = {
                    onAdd(
                        AgenticToolEntity(
                            name = name.trim(),
                            description = description.trim(),
                            parametersJson = parameters,
                            httpMethod = method.trim().uppercase(),
                            httpUrl = url.trim(),
                        )
                    )
                },
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Add an HTTP tool") },
        text = {
            Column(Modifier.width(460.dp)) {
                LabelledRow("Name", name) { name = it }
                LabelledRow("Description", description) { description = it }
                LabelledRow("Method", method) { method = it }
                LabelledRow("URL", url) { url = it }
                LabelledRow("Parameters (JSON Schema)", parameters) { parameters = it }
                Text(
                    "Use {paramName} in the URL or body; Prism substitutes the model's arguments " +
                        "at call time. The description is what the model reads to decide whether " +
                        "to call this at all, so it is worth writing properly.",
                    fontSize = 10.sp, color = Color(0xFF83838F),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
    )
}

@Composable
private fun LabelledRow(label: String, value: String, onChange: (String) -> Unit) {
    Column(Modifier.padding(vertical = 3.dp)) {
        Text(label, fontSize = 10.sp, letterSpacing = 1.0.sp, color = Color(0xFF6C6C78))
        CommittingField(value, modifier = Modifier.fillMaxWidth(), onCommit = onChange)
    }
}
