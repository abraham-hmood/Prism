package com.prism.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.core.PrismCpu
import com.prism.launcher.PrismSettings
import com.prism.launcher.quant.LittleBitCheckpoint
import com.prism.launcher.quant.LittleBitTraining
import com.prism.launcher.quant.PrismQuantizer
import com.prism.launcher.quant.QuantTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Making a model smaller. PHASE 107.
 *
 * ## Why this belongs on the desktop more than on the phone
 *
 * The plan says it outright and the numbers agree: quantising is hours on a phone and minutes on a PC, and
 * the result is an ordinary GGUF that loads on either. So the intended workflow is to do it here and carry
 * the file over -- which is what makes the mesh model transfer and the profile archive useful rather than
 * incidental.
 *
 * ## Why the progress bar reads the output file
 *
 * Both quantisers are one blocking call with no progress callback. The only observable evidence of
 * progress is the destination file growing, so that is what is watched, against the target's own
 * [QuantTarget.estimateOutputBytes]. For a GGUF that estimate is derived from the SOURCE's bits per
 * weight rather than from its size -- requantising a Q4_K_M to Q2_K roughly halves it while the same
 * target from an F16 cuts it by six, so a size-only guess produces a bar that finishes at 40% or runs
 * past 100%. For a safetensors checkpoint it is exact, because its header already states every
 * tensor's shape.
 *
 * ## Two containers, one page
 *
 * A `.gguf` goes through llama.cpp's quantiser; a safetensors checkpoint goes through Prism's own
 * streaming block quantiser, which is why the level list is rebuilt from the chosen file rather than
 * being a fixed enum. Everything else on this page -- the space check, the naming, the progress -- is
 * the same for both, which is what [QuantTarget] is for.
 *
 * ## The low-bit levels carry their own warnings
 *
 * Binary, ternary and quaternary sit in the same list as Q8_0 and are not the same kind of thing. Each
 * says so in its own row, from [QuantTarget.note], because a list that presented 1.13 bits per
 * weight next to 8.5 with no comment would be actively misleading.
 */
@Composable
fun QuantizePage() {
    val colors = LocalPrismColors.current
    val scope = rememberCoroutineScope()

    var source by remember { mutableStateOf(PrismSettings.getLocalAiModelPath()) }
    var chosenSuffix by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var written by remember { mutableStateOf(0L) }
    // The run's clock: startedAt is set when the quantiser is launched and now is refreshed by the
    // same watcher that reads the output size, so elapsed time and the ETA move without a timer of
    // their own.
    var startedAt by remember { mutableStateOf(0L) }
    var now by remember { mutableStateOf(0L) }
    var estimate by remember { mutableStateOf(0L) }
    var outcome by remember { mutableStateOf("") }
    var outcomeOk by remember { mutableStateOf(false) }

    // Training is a second decision, remembered between visits. The dataset is a directory, so it
    // is chosen with a directory picker rather than typed; the teacher is not chosen at all, because
    // distillation trains against the active model -- the one selected above.
    var train by remember { mutableStateOf(PrismSettings.getLittleBitTrain()) }
    var distill by remember { mutableStateOf(PrismSettings.getLittleBitDistill()) }
    var dataset by remember { mutableStateOf(PrismSettings.getLittleBitDatasetPath()) }
    // The folder distillation will train against, resolved in the background because it reads the
    // disk: the active model's full-precision folder is searched for, not chosen. Null means the
    // search has not answered yet, which is not the same as "not found" and must not read as it.
    var teacher by remember(source) { mutableStateOf<String?>(null) }
    // Where the trainer has got to, parsed from its own output. Null before a training run, so the
    // panel does not show a stale "Step 0" when the switch is merely ticked.
    var trainingProgress by remember { mutableStateOf<LittleBitTraining.Progress?>(null) }
    LaunchedEffect(source) {
        teacher = null
        // The last run's step count belonged to the previous model; showing it against this one
        // would read as a run already in progress.
        trainingProgress = null
        teacher = withContext(Dispatchers.IO) { LittleBitTraining.teacherFor(source) }
    }
    var checkpointLog by remember { mutableStateOf("") }
    var trainingLog by remember { mutableStateOf("") }

    fun chooseDirectory(title: String, current: String): String {
        val chooser = javax.swing.JFileChooser(current.takeIf { it.isNotBlank() }?.let { File(it) })
        chooser.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
        chooser.dialogTitle = title
        return if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile.absolutePath
        } else {
            current
        }
    }

    val sourceFile = remember(source) { File(source).takeIf { it.isFile } }
    // The levels THIS file can be taken to. Empty for anything that is neither a GGUF nor a
    // safetensors checkpoint, which the button below then refuses to run.
    val targets = remember(sourceFile) { sourceFile?.let { QuantTarget.forSource(it) } ?: emptyList() }
    // Carried by suffix rather than by index: the two containers' lists do not line up.
    val level = targets.firstOrNull { it.fileSuffix == chosenSuffix }
        ?: targets.minByOrNull { kotlin.math.abs(it.bitsPerWeight - 4.85) }
    val available = remember(sourceFile) { targets.any { it.available } }

    fun destinationFor(file: File, target: QuantTarget) = File(
        file.parentFile,
        file.nameWithoutExtension
            .replace(Regex("""(?i)[.-](Q[0-9][_A-Z0-9]*|F16|F32|BF16|I8|I4)"""), "") +
            "." + target.fileSuffix + "." + target.extension,
    )

    PageScaffold("Quantize", "Make a model smaller, here, and carry it to the phone") {
        Column(Modifier.verticalScroll(rememberScrollState())) {

            SectionHeader("the quantiser")
            Card {
                InfoRow("GGUF quantiser", if (PrismQuantizerAvailable) "available" else "not available")
                Hairline()
                InfoRow("safetensors quantiser", "available (built in)")
                Hairline()
                InfoRow("Threads", PrismCpu.inferenceThreads().toString())
            }
            if (level != null && !level.available) {
                SectionFooter(level.unavailableReason)
            }
            if (sourceFile != null && targets.isEmpty()) {
                SectionFooter(
                    "This file is neither a GGUF nor a safetensors checkpoint, so there is nothing " +
                        "here that can read it. The Diagnostics page says which libraries were found."
                )
            }

            SectionHeader("model")
            Card {
                Column(Modifier.padding(16.dp)) {
                    CommittingField(value = source, modifier = Modifier.fillMaxWidth()) { source = it }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = {
                            val dialog = java.awt.FileDialog(
                                null as java.awt.Frame?, "Choose a GGUF model", java.awt.FileDialog.LOAD,
                            )
                            dialog.isVisible = true
                            val name = dialog.file
                            if (name != null) source = File(dialog.directory, name).absolutePath
                        }) { Text("Choose a file", fontSize = 13.sp) }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            sourceFile?.let { (it.length() / (1024 * 1024)).toString() + " MB" }
                                ?: "not a file",
                            fontSize = 12.sp,
                            color = colors.faint,
                        )
                    }
                }
            }

            SectionHeader("target")
            Card {
                Column(Modifier.padding(16.dp)) {
                    if (targets.isEmpty()) {
                        Text(
                            if (sourceFile == null) "Choose a model to see what it can be quantised to."
                            else "No quantisation applies to this file's container.",
                            fontSize = 12.sp,
                            color = colors.faint,
                        )
                    }
                    targets.forEach { candidate ->
                        val active = candidate.fileSuffix == level?.fileSuffix
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickableRow { chosenSuffix = candidate.fileSuffix }
                                .padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                color = if (active) colors.accent else Color(0xFF2A2A33),
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier.size(9.dp),
                            ) {}
                            Spacer(Modifier.width(11.dp))
                            Column(Modifier.weight(1f)) {
                                Text(candidate.label, fontSize = 13.sp)
                                if (candidate.note.isNotBlank()) {
                                    Text(
                                        candidate.note,
                                        fontSize = 11.sp,
                                        color = Color(0xFFFFC46B),
                                        lineHeight = 15.sp,
                                    )
                                }
                            }
                            Text(
                                String.format("%.2f", candidate.bitsPerWeight) + " bpw",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = colors.faint,
                            )
                        }
                    }
                }
            }

            sourceFile?.let { file ->
                if (level != null) {
                    Spacer(Modifier.height(10.dp))
                    Card {
                        InfoRow("Result", destinationFor(file, level).name, mono = true)
                        Hairline()
                        InfoRow(
                            "Estimated size",
                            (level.estimateOutputBytes(file) / (1024 * 1024)).toString() + " MB",
                        )
                    }
                }
            }

            val teacherNow = teacher
            if (level != null && (level as? QuantTarget.Gguf)?.level?.isLittleBit == true) {
                SectionHeader("training")
                Card {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = train, onCheckedChange = {
                                train = it
                                PrismSettings.setLittleBitTrain(it)
                            })
                            Text("Train after quantising (QAT + distillation)", fontSize = 13.sp)
                        }
                        if (train) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = distill, onCheckedChange = {
                                    distill = it
                                    PrismSettings.setLittleBitDistill(it)
                                })
                                Text("Distill from the active model (no dataset)", fontSize = 13.sp)
                            }
                        }
                        if (train) {
                            Text(
                                when {
                                    sourceFile == null ->
                                        "Teacher: select a model above; distillation trains against it."
                                    teacherNow == null ->
                                        "Teacher: looking for the full-precision folder…"
                                    teacherNow.isNotBlank() -> "Teacher: $teacherNow"
                                    else -> "Teacher: not found. No full-precision folder (config.json " +
                                        "plus safetensors) for this model sits beside it or under " +
                                        "Prism's Models folder."
                                },
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = if (!teacherNow.isNullOrBlank()) colors.faint else Color(0xFFFFC46B),
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                            )
                            trainingProgress?.let { progress ->
                                LinearProgressIndicator(
                                    progress = { progress.fraction },
                                    color = colors.accent,
                                    trackColor = colors.divider,
                                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                )
                                Text(
                                    progress.describe(),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.faint,
                                    modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(
                                    enabled = !distill,
                                    onClick = {
                                        dataset = chooseDirectory("Choose a training dataset", dataset)
                                        PrismSettings.setLittleBitDatasetPath(dataset)
                                    },
                                ) { Text("Dataset folder…", fontSize = 13.sp) }
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    if (dataset.isBlank()) "no dataset"
                                    else LittleBitTraining.summarise(File(dataset)).describe(),
                                    fontSize = 11.sp,
                                    color = colors.faint,
                                )
                            }
                        }
                        // IMPORTING A PUBLISHED CHECKPOINT. The controls above quantise the file that is selected;
                        // this applies weights trained elsewhere to that file, which is the only way to run one of
                        // the published sub-1-bit models. Such a checkpoint is a FOLDER (229 shards for the
                        // Qwen3.8 repos), so the picker takes a directory and the scan reports what is still
                        // downloading before anything is written.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                enabled = sourceFile != null && !running,
                                onClick = {
                                    val folder = chooseDirectory("Choose a LittleBit checkpoint folder", "")
                                    if (folder.isBlank()) return@OutlinedButton
                                    val repo = LittleBitCheckpoint.scan(File(folder))
                                    if (repo == null) {
                                        checkpointLog = "No LittleBit checkpoint (.safetensors with packed U/V factors) in that folder."
                                        return@OutlinedButton
                                    }
                                    val base = sourceFile
                                    val problem = repo.problem()
                                    if (problem != null) {
                                        checkpointLog = problem
                                        return@OutlinedButton
                                    }
                                    if (base == null) {
                                        checkpointLog = "Select the base GGUF above first: the checkpoint supplies the factors, the GGUF the tokenizer."
                                        return@OutlinedButton
                                    }
                                    checkpointLog = "Applying ${repo.describe()} to ${base.name}..."
                                    scope.launch {
                                        val destination = File(
                                            base.parentFile,
                                            base.nameWithoutExtension + "-LittleBit.gguf",
                                        )
                                        val error = withContext(Dispatchers.IO) {
                                            PrismQuantizer.importLittleBit(base, repo.shards.map { it.file }, destination)
                                        }
                                        if (error == null) {
                                            PrismSettings.removeImportedModel(destination.absolutePath)
                                            PrismSettings.addImportedModel(
                                                PrismSettings.ImportedModel(
                                                    path = destination.absolutePath,
                                                    displayName = destination.nameWithoutExtension + " (LittleBit)",
                                                    type = PrismSettings.MODEL_TYPE_TEXT,
                                                )
                                            )
                                        }
                                        checkpointLog = error ?: "Added ${destination.name} to your models."
                                    }
                                },
                            ) { Text("Apply checkpoint…", fontSize = 13.sp) }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                checkpointLog.ifBlank { "a LittleBit checkpoint folder, applied to the selected GGUF" },
                                fontSize = 11.sp,
                                color = colors.faint,
                            )
                        }
                        if (trainingLog.isNotBlank()) {
                            Text(
                                trainingLog.takeLast(600),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = colors.faint,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
                SectionFooter(
                    "Distillation trains against the active model -- the one selected above -- so there is " +
                        "nothing else to pick. The trainer reads that model's full-precision folder (config.json " +
                        "and the safetensors shards) from beside the file, because a GGUF no longer has the " +
                        "logits and hidden states the loss reads. A media dataset needs a .txt or .json " +
                        "caption beside each file."
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = available && sourceFile != null && level != null && !running,
                    onClick = {
                        val file = sourceFile ?: return@Button
                        val target = level ?: return@Button
                        val destination = destinationFor(file, target)
                        running = true
                        outcome = ""
                        written = 0
                        trainingProgress = null
                        startedAt = System.currentTimeMillis()
                        now = startedAt
                        estimate = target.estimateOutputBytes(file)

                        scope.launch {
                            // The only observable progress is the file growing; see the class comment.
                            val watcher = launch(Dispatchers.IO) {
                                while (running) {
                                    written = runCatching { destination.length() }.getOrDefault(0L)
                                    now = System.currentTimeMillis()
                                    delay(400)
                                }
                            }
                            val problem = withContext(Dispatchers.IO) {
                                target.quantize(
                                    source = file,
                                    destination = destination,
                                    threads = PrismCpu.inferenceThreads(),
                                )
                            }
                            running = false
                            watcher.cancel()
                            outcomeOk = problem == null
                            outcome = if (problem == null) {
                                destination.name + " written, " +
                                    (destination.length() / (1024 * 1024)) + " MB. " +
                                    if (target.extension == "gguf") {
                                        "It is an ordinary GGUF and loads on the phone too."
                                    } else {
                                        "It is a Prism-quantised safetensors checkpoint: the scales " +
                                            "travel in '<tensor>.scale' tensors and the header records " +
                                            "the scheme."
                                    }
                            } else {
                                problem
                            }

                            // THE SECOND HALF OF THE PAPER'S PIPELINE. The quantiser has just
                            // initialised the factors; training is what makes them usable, and it
                            // is only started when the switch above asked for it.
                            if (problem == null && train &&
                                (target as? QuantTarget.Gguf)?.level?.isLittleBit == true
                            ) {
                                val directory = File(destination.parentFile, "littlebit-training").apply { mkdirs() }
                                val options = LittleBitTraining.Options(
                                    baseGguf = file.absolutePath,
                                    outputDirectory = directory.absolutePath,
                                    dataset = dataset,
                                    distill = distill,
                                    bpw = PrismSettings.getLittleBitBpw(),
                                    itq = PrismSettings.getLittleBitItqIterations(),
                                    steps = LittleBitTraining.defaultSteps(PrismSettings.getLittleBitBpw()),
                                )
                                trainingLog = "Training the LittleBit factors…"
                                trainingProgress = null
                                val training = withContext(Dispatchers.IO) {
                                    LittleBitTraining.run(
                                        options = options,
                                        onLine = { line -> trainingLog = line },
                                        onProgress = { trainingProgress = it },
                                    )
                                }
                                trainingLog = training.message
                                if (training.started) {
                                    val checkpoint = File(directory, "littlebit.safetensors")
                                    val trained = File(
                                        destination.parentFile,
                                        file.nameWithoutExtension + "-LittleBit-trained.gguf",
                                    )
                                    val applied = withContext(Dispatchers.IO) {
                                        com.prism.launcher.quant.PrismQuantizer.importLittleBit(
                                            file, listOf(checkpoint), trained
                                        )
                                    }
                                    if (applied == null) {
                                        PrismSettings.removeImportedModel(trained.absolutePath)
                                        PrismSettings.addImportedModel(
                                            PrismSettings.ImportedModel(
                                                path = trained.absolutePath,
                                                displayName = trained.nameWithoutExtension + " (LittleBit trained)",
                                                type = PrismSettings.MODEL_TYPE_TEXT,
                                            )
                                        )
                                        outcome += "\n\nTrained: " + trained.name + " added to your models."
                                    } else {
                                        outcome += "\n\nTrained, but the checkpoint could not be applied: " + applied
                                    }
                                } else {
                                    outcome += "\n\n" + training.message
                                }
                            }
                        }
                    },
                ) { Text(if (running) "Working…" else "Quantize") }

                if (running) {
                    Spacer(Modifier.width(12.dp))
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    val percent = if (estimate > 0) ((written * 100) / estimate).coerceIn(0, 99) else 0
                    // The ETA is the same bytes-per-second the bar already implies, applied to the
                    // bytes an estimate says are left. It stays hidden until something is written,
                    // because until then the rate is a division by zero rather than a measurement.
                    val elapsed = (now - startedAt).coerceAtLeast(0L) / 1000.0
                    val left = if (written > 0 && estimate > written) elapsed * (estimate - written) / written else -1.0
                    Text(
                        (written / (1024 * 1024)).toString() + " MB written · about " + percent + "%" +
                            " · " + clock(elapsed) + " elapsed" +
                            if (left >= 0) " · about " + clock(left) + " left" else "",
                        fontSize = 12.sp,
                        color = colors.faint,
                    )
                }
            }

            if (outcome.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    color = if (outcomeOk) Color(0xFF14301F) else Color(0xFF331A1A),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        outcome,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = if (outcomeOk) Color(0xFF9BE8B4) else Color(0xFFFFB4B4),
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            SectionFooter(
                "Requantising an already-quantised GGUF works and used to abort the whole process: " +
                    "ggml asserts rather than failing when `pure` mode meets a block it cannot convert, " +
                    "and an assert is not something Kotlin can catch. The bridge now keeps llama.cpp's " +
                    "own per-tensor mixing for a quantised source and forces `pure` only from full " +
                    "precision, which is where it is safe."
            )
            SectionFooter(
                "A safetensors checkpoint is quantised here in Kotlin, streaming, one block of 32 " +
                    "weights at a time -- so peak memory is a chunk rather than the model, and a " +
                    "checkpoint larger than this machine's RAM can still be quantised. Tensors that " +
                    "cannot be quantised (short vectors, odd last dimensions for I4, integer and FP8 " +
                    "tables) are copied through unchanged and counted in the file's own metadata."
            )
            Spacer(Modifier.height(28.dp))
        }
    }
}

/**
 * Whether llama.cpp's quantiser is on this machine.
 *
 * Hoisted out of the composable so the check runs once per process rather than once per frame: the
 * answer cannot change while the app is running, and [com.prism.launcher.quant.PrismQuantizer]
 * caches the library load anyway.
 */
private val PrismQuantizerAvailable: Boolean by lazy {
    com.prism.launcher.quant.PrismQuantizer.isAvailable()
}

/** `m:ss`, or `h:mm:ss` once past an hour: quantising a large model is measured in hours. */
private fun clock(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val rest = total % 60
    return if (hours > 0) String.format("%d:%02d:%02d", hours, minutes, rest)
    else String.format("%d:%02d", minutes, rest)
}
