package com.prism.launcher.quant

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs LittleBit / LittleBit-2 quantisation-aware training, and describes the job when it cannot.
 *
 * ## Why the trainer is Python and not a call into ggml
 *
 * The papers' training is end-to-end backpropagation through the whole transformer with a
 * distillation loss against the full-precision parent. Prism's inference engine is built for
 * forward-only evaluation; it has no training graph, no optimiser and no teacher to compare
 * against. PyTorch has all three, and `tools/littlebit/train.py` is a faithful implementation of
 * the algorithm -- Dual-SVID/Joint-ITQ initialisation, SmoothSign, KL + 10x hidden-state MSE,
 * AdamW with cosine decay and a 2% warm-up.
 *
 * ## Where it runs
 *
 * On the desktop build, where a Python interpreter with PyTorch exists and where the user asked
 * for the model to be tested. On Android the job is still written -- dataset, parent, bits per
 * weight and the exact command -- because the phone is the right place to pick the dataset and
 * the wrong place to get hours of transformer training. The returned [Outcome.message] says which
 * of those happened rather than pretending a run started.
 *
 * ## The teacher is the model being quantised
 *
 * Distillation compares the student against the model it was made from, so that is the one that
 * teaches: there is no separate parent to choose, and therefore no way to distil against a
 * different model by accident. A quantised GGUF no longer has the logits and hidden states the
 * loss reads, so the trainer is pointed at the full-precision folder beside it (`config.json` and
 * the safetensors shards, found by [teacherFor] beside it or under Prism's Models folder); the GGUF
 * stays the base the finished checkpoint is grafted onto.
 */
object LittleBitTraining {

    /** Formats the dataset picker offers: every type Prism's dataset importer supports. */
    val DATASET_EXTENSIONS: List<String> = listOf(
        // Text and parquet.
        "txt", "text", "md", "markdown", "rst", "log", "srt", "vtt",
        "json", "jsonl", "ndjson", "csv", "tsv", "parquet", "arrow",
        // Audio and speech.
        "wav", "wave", "mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "aiff", "aif", "wma", "amr",
        // Video.
        "mp4", "mov", "mkv", "webm", "avi", "m4v", "mpg", "mpeg", "wmv",
        // Image.
        "png", "jpg", "jpeg", "webp", "bmp", "gif", "tif", "tiff", "avif", "heic",
        // Game assets. A mesh contributes its caption, not its geometry, exactly as an image does.
        "obj", "ply", "stl", "gltf", "glb", "fbx", "usdz", "usd", "dae", "3ds", "blend",
    )

    /** One training request, already resolved from settings. */
    data class Options(
        val baseGguf: String,
        val outputDirectory: String,
        val dataset: String = "",
        val distill: Boolean = false,
        val bpw: Double = 0.3,
        val itq: Int = 50,
        val steps: Int = 1000,
        val seq: Int = 128,
        val device: String = "cpu",
    )

    data class Outcome(val started: Boolean, val message: String, val jobFile: File? = null)

    /**
     * Where a training run has got to, from the trainer's own output.
     *
     * [step] is the training step the run is on, or -- while the distillation text is being written
     * -- the prompt, which is what [unit] distinguishes. [remainingSeconds] is measured from the
     * change between two step lines rather than from the elapsed total: that total includes loading
     * a model that can take longer than the training, so an ETA taken from it would open at hours.
     */
    data class Progress(
        val phase: String = "starting the trainer",
        val unit: String = "Step",
        val step: Int = 0,
        val steps: Int = 0,
        val elapsedSeconds: Double = 0.0,
        /** Seconds left, or -1 until two step lines have been seen. */
        val remainingSeconds: Double = -1.0,
    ) {
        /** 0..1 through the current counter, or 0 while the run is in a stage that has none. */
        val fraction: Float
            get() = if (steps <= 0) 0f else (step.toFloat() / steps).coerceIn(0f, 1f)

        val percent: Int get() = (fraction * 100).toInt()

        /**
         * The line the training panel shows: the step it is on out of how many, the time spent and
         * the time left. A stage before the first step has no counter, so it names what it is doing.
         */
        fun describe(): String {
            val head = if (steps > 0) {
                "$unit $step/$steps · $percent%"
            } else {
                phase.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
            return buildString {
                append(head).append(" · ").append(clock(elapsedSeconds)).append(" elapsed")
                if (steps > 0) {
                    append(" · ")
                    if (remainingSeconds >= 0.0) {
                        append("about ").append(clock(remainingSeconds)).append(" left")
                    } else {
                        append("estimating the time left")
                    }
                }
            }
        }
    }

    /**
     * The model distillation trains against: the active model, which is the one being quantised.
     *
     * A GGUF cannot teach -- it has lost the logits and hidden states the student is trained
     * against -- so what the trainer needs is the full-precision model it was exported from: a
     * folder holding `config.json` and safetensors (or `pytorch_model.bin`) weights. That path is
     * found rather than asked for a second time, looking where a full-precision copy plausibly sits:
     *
     *  1. the model itself, or the folder it is in;
     *  2. that folder's subfolders and the two folders above it with theirs -- which covers both
     *     `models/Qwen3-4B/` beside `models/Qwen3-4B-Q4_K_M.gguf` and a `models/text/` holding the
     *     GGUF beside `models/Qwen3-4B/`;
     *  3. Prism's Models folder and the folders under it, where downloads land.
     *
     * A candidate only counts when its name matches the model's once the quantisation tag is removed
     * (`-Q4_K_M`, `-F16`, `-LittleBit`): distilling from another model's folder is silent and wrong,
     * so no match at all is the better answer than a wrong one. `""` means none was found, and the
     * training panels say so.
     */
    fun teacherFor(model: String): String {
        if (model.isBlank()) return ""
        val file = File(model).absoluteFile
        if (file.isDirectory) return if (isFullPrecision(file)) file.absolutePath else ""
        val near = file.parentFile ?: return ""
        if (isFullPrecision(near)) return near.absolutePath

        val wanted = stemOf(file.nameWithoutExtension)
        var best = ""
        var bestScore = 0
        for (root in searchRoots(near)) {
            // The model's own folder is where a per-model subfolder is expected; the folders above it
            // are only glanced at, so a home directory with a hundred projects costs one read each.
            for (candidate in candidatesUnder(root, depth = if (root == near) 2 else 1)) {
                if (!isFullPrecision(candidate)) continue
                val score = nameMatch(stemOf(candidate.name), wanted)
                if (score > bestScore) {
                    best = candidate.absolutePath
                    bestScore = score
                    if (score == 3) return best
                }
            }
        }
        return best
    }

    /** Where the teacher search looks, nearest first, ending with Prism's own Models folder. */
    private fun searchRoots(near: File): List<File> {
        val roots = ArrayList<File>(4)
        var current: File? = near
        repeat(3) {
            val dir = current ?: return@repeat
            roots += dir
            current = dir.parentFile
        }
        runCatching { com.prism.launcher.messaging.ModelRegistry.directory() }.getOrNull()?.let { models ->
            if (roots.none { it.absolutePath.equals(models.absolutePath, ignoreCase = true) }) roots += models
        }
        return roots
    }

    /** Every folder at or under [root], up to [depth] levels, under a budget. */
    private fun candidatesUnder(root: File, depth: Int): List<File> {
        val found = ArrayList<File>()
        if (!root.isDirectory) return found
        var level = listOf(root)
        for (step in 0..depth) {
            val next = ArrayList<File>()
            for (dir in level) {
                if (SKIP_FOLDERS.any { dir.name.equals(it, ignoreCase = true) }) continue
                found += dir
                if (step == depth) continue
                dir.listFiles().orEmpty().forEach { child ->
                    if (child.isDirectory && !child.isHidden) next.add(child)
                }
            }
            if (found.size > MAX_CANDIDATES) return found
            level = next
        }
        return found
    }

    /** A folder transformers can load: config.json plus at least one weight file. */
    private fun isFullPrecision(dir: File): Boolean {
        if (!File(dir, "config.json").isFile) return false
        return dir.listFiles().orEmpty().any { file ->
            file.isFile && (file.name.endsWith(".safetensors") ||
                (file.name.startsWith("pytorch_model") && file.name.endsWith(".bin")))
        }
    }

    /** The model's name without quantisation or container tags, lower-cased and squeezed. */
    private fun stemOf(name: String): String =
        name.split(NAME_SEPARATOR)
            .filter { it.isNotEmpty() && !QUANT_TAG.matches(it) }
            .joinToString("")
            .lowercase()

    /** How well a candidate folder's name identifies [wanted]; 0 means it is another model. */
    private fun nameMatch(candidate: String, wanted: String): Int = when {
        candidate.isEmpty() || wanted.isEmpty() -> 0
        candidate == wanted -> 3
        candidate.contains(wanted) || wanted.contains(candidate) -> 2
        else -> 0
    }

    private val NAME_SEPARATOR = Regex("[^A-Za-z0-9]+")

    private val QUANT_TAG = Regex(
        "(?i)q\\d(_?[a-z0-9]+)*|iq\\d(_?[a-z0-9]+)*|f16|f32|bf16|fp16|fp32|int8|i8|i4|littlebit(-?2)?|gguf|safetensors|bin"
    )

    /** Folder names that never hold a model and are expensive to walk. */
    private val SKIP_FOLDERS = setOf(
        ".git", "node_modules", "\$RECYCLE.BIN", "System Volume Information", "Windows", "AppData",
    )

    /** One lookup inspects at most this many folders: a fast answer beats an exhaustive one. */
    private const val MAX_CANDIDATES = 2000

    /** What a dataset folder holds, by kind, in the same words the trainer reports. */
    data class DatasetSummary(
        val files: Int,
        val text: Int,
        val parquet: Int,
        val audio: Int,
        val video: Int,
        val image: Int,
        val mesh: Int,
        val bytes: Long,
    ) {
        fun describe(): String = when {
            files == 0 -> "No dataset folder chosen."
            else -> buildString {
                append(files).append(" file")
                if (files != 1) append('s')
                append(" (")
                append(if (bytes >= 1L shl 20) "${bytes shr 20} MB" else "${bytes shr 10} KB")
                append("): ")
                val kinds = listOfNotNull(
                    text.takeIf { it > 0 }?.let { "$it text" },
                    parquet.takeIf { it > 0 }?.let { "$it parquet" },
                    audio.takeIf { it > 0 }?.let { "$it audio/speech" },
                    video.takeIf { it > 0 }?.let { "$it video" },
                    image.takeIf { it > 0 }?.let { "$it image" },
                    mesh.takeIf { it > 0 }?.let { "$it mesh" },
                )
                append(if (kinds.isEmpty()) "nothing usable" else kinds.joinToString(", "))
                if (audio + video + image + mesh > 0) {
                    append(" · media needs a .txt/.json caption beside it")
                }
            }
        }
    }

    /** Reads [folder] and classifies every file by the dataset type it belongs to. */
    fun summarise(folder: File?): DatasetSummary {
        if (folder == null || !folder.isDirectory) return DatasetSummary(0, 0, 0, 0, 0, 0, 0, 0L)
        var text = 0
        var parquet = 0
        var audio = 0
        var video = 0
        var image = 0
        var mesh = 0
        var bytes = 0L
        folder.walkTopDown().maxDepth(8).forEach { file ->
            if (!file.isFile) return@forEach
            val extension = file.extension.lowercase()
            when (extension) {
                in setOf("obj", "ply", "stl", "gltf", "glb", "fbx", "usdz", "usd", "dae", "3ds", "blend") -> mesh++
                "parquet", "arrow" -> parquet++
                in setOf("wav", "wave", "mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "aiff", "aif", "wma", "amr") -> audio++
                in setOf("mp4", "mov", "mkv", "webm", "avi", "m4v", "mpg", "mpeg", "wmv") -> video++
                in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "tif", "tiff", "avif", "heic") -> image++
                in setOf("txt", "text", "md", "markdown", "rst", "log", "srt", "vtt", "json", "jsonl", "ndjson", "csv", "tsv") -> text++
            }
            bytes += runCatching { file.length() }.getOrDefault(0L)
        }
        val files = text + parquet + audio + video + image + mesh
        return DatasetSummary(files, text, parquet, audio, video, image, mesh, bytes)
    }

    /** True for a media file whose language is in a sidecar rather than in its samples. */
    fun needsSidecar(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in setOf(
        "wav", "wave", "mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "aiff", "aif", "wma", "amr",
        "mp4", "mov", "mkv", "webm", "avi", "m4v", "mpg", "mpeg", "wmv",
        "png", "jpg", "jpeg", "webp", "bmp", "gif", "tif", "tiff", "avif", "heic",
        "obj", "ply", "stl", "gltf", "glb", "fbx", "usdz", "usd", "dae", "3ds", "blend",
    )

    // ── where the trainer lives ─────────────────────────────────────────────

    /** The Python trainer, resolved from the environment or by walking up to the repository. */
    fun script(): File? {
        val explicit = System.getenv("PRISM_LITTLEBIT_TRAINER")?.takeIf { it.isNotBlank() }
        explicit?.let { return File(it).takeIf { file -> file.isFile } }

        var directory: File? = runCatching { File(System.getProperty("user.dir") ?: ".") }.getOrNull()
        repeat(5) {
            val current = directory ?: return null
            val candidate = File(current, "tools/littlebit/train.py")
            if (candidate.isFile) return candidate
            directory = current.parentFile
        }
        // The desktop app is usually started from `desktop/`, so the repository root is one up.
        return null
    }

    /** The interpreter, honouring the same `PRISM_PYTHON` override the CakeChat port uses. */
    fun interpreter(): List<String>? {
        val explicit = System.getenv("PRISM_PYTHON")?.takeIf { it.isNotBlank() }
        if (explicit != null) return listOf(explicit)
        for (candidate in listOf("python", "py")) {
            val ok = runCatching {
                val process = ProcessBuilder(candidate, "--version")
                    .redirectErrorStream(true).start()
                process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
            }.getOrDefault(false)
            if (ok) return listOf(candidate)
        }
        return null
    }

    /** Whether training can actually run here, rather than merely being configurable. */
    fun isAvailable(): Boolean =
        !isAndroid() && script() != null && interpreter() != null

    private fun isAndroid(): Boolean =
        System.getProperty("java.vm.name")?.contains("Dalvik", ignoreCase = true) == true

    // ── job description ─────────────────────────────────────────────────────

    /** The exact command the trainer needs, with the model's own numbers. */
    fun buildCommand(options: Options): List<String> {
        val python = interpreter() ?: listOf("python")
        val script = script() ?: return python + listOf("<tools/littlebit/train.py>")
        val command = python + listOf(
            script.absolutePath,
            "--parent", teacherFor(options.baseGguf),
            "--out", options.outputDirectory,
            "--bpw", options.bpw.toString(),
            "--itq", options.itq.toString(),
            "--steps", options.steps.toString(),
            "--seq", options.seq.toString(),
            "--device", options.device,
        )
        return if (options.distill) command + "--distill"
        else command + listOf("--dataset", options.dataset)
    }

    /**
     * Writes the job where it can be run later, and returns the file.
     *
     * Written even when the run starts, because it is the reproduction: the dataset folder, the
     * parent and every hyper-parameter are in one file, so a run can be repeated without reading
     * them back out of a log.
     */
    fun writeJob(options: Options): File {
        val directory = File(options.outputDirectory).apply { mkdirs() }
        val job = File(directory, "littlebit_job.json")
        val json = JSONObject()
            .put("kind", "littlebit-training")
            .put("parent", teacherFor(options.baseGguf))
            .put("base_gguf", options.baseGguf)
            .put("output", options.outputDirectory)
            .put("dataset", if (options.distill) "" else options.dataset)
            .put("distill", options.distill)
            .put("bpw", options.bpw)
            .put("itq", options.itq)
            .put("steps", options.steps)
            .put("seq", options.seq)
            .put("command", buildCommand(options).joinToString(" "))
        job.writeText(json.toString(2))
        return job
    }

    /**
     * Runs the trainer, streaming its log one line at a time.
     *
     * Blocking: callers run it off the UI thread. [onLine] receives the trainer's raw output and
     * [onProgress] its parsed position -- the step out of the budget, the time spent and the ETA --
     * which is also emitted once a second, because the trainer only prints every `log_every` steps
     * and a panel driven by those lines alone would sit unchanged for minutes on a CPU. The
     * returned message is empty on success and the trainer's own last error line otherwise, so the
     * UI does not have to invent a reason.
     */
    fun run(
        options: Options,
        onLine: (String) -> Unit,
        onProgress: (Progress) -> Unit = {},
    ): Outcome {
        val job = writeJob(options)
        if (isAndroid()) {
            return Outcome(
                started = false,
                message = "Training job saved to ${job.absolutePath}. The trainer runs on the desktop " +
                    "build, where PyTorch is available; the phone can quantise and import the result.",
                jobFile = job,
            )
        }
        val script = script()
            ?: return Outcome(false, "The trainer was not found. Set PRISM_LITTLEBIT_TRAINER to tools/littlebit/train.py.", job)
        val python = interpreter()
            ?: return Outcome(false, "No Python interpreter was found. Set PRISM_PYTHON to one with PyTorch installed.", job)
        val teacher = teacherFor(options.baseGguf)
        if (teacher.isBlank() || !File(teacher, "config.json").isFile) {
            return Outcome(
                false,
                                    "Distillation trains the student against the model being quantised, so the trainer needs " +
                    "that model's full-precision folder -- config.json and the safetensors shards -- not the " +
                    "GGUF, which no longer has the logits and hidden states the loss reads. None was found " +
                    "beside ${File(options.baseGguf).name} or under Prism's Models folder; put one there, or " +
                    "train on a dataset instead.",
                job,
            )
        }
        if (!options.distill && options.dataset.isBlank()) {
            return Outcome(false, "Choose a training dataset, or tick \"Distill from the active model\".", job)
        }

        val command = python + buildCommand(options).drop(python.size)
        // THE CLOCK MOVES BETWEEN THE LINES. The trainer logs every `log_every` steps, and on a CPU
        // those steps can be a minute apart; the ticker asks the reader for its snapshot so elapsed
        // and ETA advance while the process is busy rather than only when it says something.
        val reader = TrainingProgressReader()
        val ticker = Thread({
            while (!Thread.currentThread().isInterrupted) {
                runCatching { onProgress(reader.snapshot()) }
                try {
                    Thread.sleep(PROGRESS_INTERVAL_MS)
                } catch (interrupted: InterruptedException) {
                    return@Thread
                }
            }
        }, "prism-littlebit-progress").apply { isDaemon = true; start() }

        return try {
            val process = ProcessBuilder(command)
                .directory(File(options.outputDirectory))
                .redirectErrorStream(true)
                .start()
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    onLine(line)
                    reader.read(line)?.let(onProgress)
                    PrismPlatform.log.info("Prism/LittleBit", line)
                }
            }
            val code = process.waitFor()
            if (code == 0) Outcome(true, "Training finished.", job)
            else Outcome(false, "The trainer exited with code $code; the log above says why.", job)
        } catch (t: Throwable) {
            PrismPlatform.log.warn("Prism/LittleBit", "Training failed to start: ${t.message}")
            Outcome(false, t.message ?: t.javaClass.simpleName, job)
        } finally {
            ticker.interrupt()
        }
    }

    /** The step budget that keeps a first run inside a reasonable wall-clock time. */
    fun defaultSteps(bpw: Double): Int = if (bpw <= 0.3) 1500 else 1000
}

/**
 * Turns the trainer's log into [LittleBitTraining.Progress].
 *
 * A class rather than a function of one line because the ETA needs history: it is measured from two
 * step lines (`step 20 ... 90s` and `step 30 ... 140s` means five seconds a step) instead of from
 * the elapsed total, which includes loading the parent model -- minutes that are not training and
 * would make the first estimate wildly pessimistic.
 *
 * The setters and [snapshot] are synchronized: the ticker thread reads the position while the
 * process's own reader thread is writing it.
 */
class TrainingProgressReader {

    private val startedAt = System.nanoTime()
    private var phase = "starting the trainer"
    private var unit = "Step"
    private var step = 0
    private var steps = 0
    private var firstStep = -1
    private var firstElapsed = 0.0
    private var secondsPerStep = -1.0

    /** The position [line] reports, or null when it is not a line about progress. */
    @Synchronized
    fun read(line: String): LittleBitTraining.Progress? {
        val text = line.trim()
        if (text.isEmpty()) return null

        STEP_LINE.matchEntire(text)?.let { match ->
            val at = match.groupValues[1].toInt()
            val total = match.groupValues[2].toInt()
            val elapsed = match.groupValues[3].toDoubleOrNull() ?: return null
            if (total <= 0) return null
            steps = total
            step = at.coerceAtMost(total)
            unit = "Step"
            phase = "training the factors"
            if (firstStep < 0) {
                firstStep = at
                firstElapsed = elapsed
            } else if (at > firstStep && elapsed > firstElapsed) {
                secondsPerStep = (elapsed - firstElapsed) / (at - firstStep)
            }
            return snapshot()
        }

        // One line per completion written while a distillation run builds its corpus. That stage has
        // no training steps yet, so it is reported as its own counter instead of a frozen "starting".
        PROMPT_LINE.matchEntire(text)?.let { match ->
            val total = match.groupValues[2].toInt()
            if (total <= 0) return null
            steps = total
            step = match.groupValues[1].toInt().coerceAtMost(total)
            unit = "Prompt"
            phase = "generating the distillation text"
            return snapshot()
        }

        val stage = PHASES.firstOrNull { (prefix, _) -> text.startsWith(prefix) }?.second ?: return null
        phase = stage
        // The budget is printed before the first step runs, so the panel can say "Step 0/1000"
        // instead of only what the trainer is doing.
        TRAINING_LINE.matchEntire(text)?.let { match ->
            steps = match.groupValues[1].toIntOrNull() ?: 0
            step = 0
            unit = "Step"
        }
        return snapshot()
    }

    /** The current position, with the clock read now rather than at the last log line. */
    @Synchronized
    fun snapshot(): LittleBitTraining.Progress {
        val remaining = when {
            steps <= 0 || step <= 0 -> -1.0
            steps <= step -> 0.0
            secondsPerStep <= 0.0 -> -1.0
            else -> secondsPerStep * (steps - step)
        }
        return LittleBitTraining.Progress(
            phase = phase,
            unit = unit,
            step = step,
            steps = steps,
            elapsedSeconds = (System.nanoTime() - startedAt) / 1_000_000_000.0,
            remainingSeconds = remaining,
        )
    }
}

/** `step   120/1000  loss 2.7  kl 0.07  hidden 0.9  ce 2.1  lr 1.80e-04  87s`, every log_every steps. */
private val STEP_LINE = Regex("""^step\s+(\d+)/(\d+)\b.*?(\d+)s$""")

/** `distill 12/48 prompts`, written once per completion while the distillation text is generated. */
private val PROMPT_LINE = Regex("""^distill\s+(\d+)/(\d+)\b""")

/** `training 12.34M parameters for 1000 steps` -- the budget, before the first step runs. */
private val TRAINING_LINE = Regex("""^training .* for (\d+) steps$""")

/** The stage lines the trainer prints, each in the words the training panel repeats back. */
private val PHASES = listOf(
    "parent:" to "parent model loaded",
    "dataset:" to "reading the dataset",
    "distill:" to "generating the distillation text",
    "corpus:" to "tokenising the corpus",
    "student:" to "building the student",
    "factored:" to "building the student",
    "wrote " to "writing the checkpoint",
    "stopping at" to "stopped at the time budget",
)

/** How often the ticker refreshes elapsed and ETA between the trainer's own lines. */
private const val PROGRESS_INTERVAL_MS = 1000L

/** `m:ss`, or `h:mm:ss` once past an hour: a training run on a CPU is measured in hours. */
private fun clock(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val rest = total % 60
    return if (hours > 0) String.format("%d:%02d:%02d", hours, minutes, rest)
    else String.format("%d:%02d", minutes, rest)
}
