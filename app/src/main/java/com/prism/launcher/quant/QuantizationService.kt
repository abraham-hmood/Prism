package com.prism.launcher.quant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.prism.launcher.LauncherActivity
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings
import com.prism.launcher.models.InstalledModels
import com.prism.launcher.video.VideoModels
import com.prism.launcher.video.VideoQuantManifest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Runs a quantisation in the background, with a persistent notification.
 *
 * A FOREGROUND SERVICE, for the reason [com.prism.launcher.nora.CaptionForegroundService] spells
 * out: this is work the user just asked for and is waiting on, which is what a foreground service is
 * for and what WorkManager explicitly is not. Quantising even a small model takes minutes, and the
 * user will leave the page -- the notification is what keeps the run visible after they do.
 *
 * ## Progress is measured, not animated
 *
 * `llama_model_quantize` has no progress callback, so rather than invent a timer this watches the
 * output file grow against an estimate of its final size. That number is real: the file only extends
 * as tensors are finished. It is capped below 100% until the native call actually returns, because
 * an estimate that runs ahead of the work would show "done" on a model that cannot be opened yet.
 */
class QuantizationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    private var watcher: Job? = null

    /** One file and the level chosen for it. */
    data class QuantJob(val source: File, val target: QuantTarget, val label: String)

    /** A file that finished, so a whole batch can be registered as one model instead of several. */
    private data class Done(val source: File, val destination: File, val target: QuantTarget)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelRun()
            return START_NOT_STICKY
        }

        // THE REQUEST IS A PLAN, NOT ONE FILE. A multi-file model quantises each of its parts at
        // the level chosen for that part, and a second intent would be refused by the
        // already-running check below -- so all of them arrive together and run in sequence.
        val jobs = resolveJobs(intent)
        if (jobs.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val modelName = intent?.getStringExtra(EXTRA_MODEL_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: jobs.first().source.nameWithoutExtension

        // One at a time. Two quantisations at once would compete for the same cores and the same
        // memory bandwidth and finish later than running them in sequence, and the notification can
        // only show one.
        if (worker?.isActive == true) {
            PrismLogger.logWarning(TAG, "A quantisation is already running; ignoring the new request")
            return START_NOT_STICKY
        }

        // Phase 7: quantising a model is minutes of sustained load, so it asks the thermal governor
        // before it takes the cores rather than after Android has already cut them.
        com.prism.core.LongJobGate.refusal("A quantisation")?.let { why ->
            PrismLogger.logWarning(TAG, "refused to start: $why")
            _state.value = State(modelName = modelName, error = why, note = why)
            stopSelf()
            return START_NOT_STICKY
        }

        _state.value = State(
            running = true,
            modelName = modelName,
            target = jobs.first().target,
            percent = 0,
            outputPath = destinationFor(jobs.first().source, jobs.first().target).absolutePath,
            fileLabel = jobs.first().label,
            fileIndex = 0,
            fileCount = jobs.size,
        )

        startForeground(NOTIFICATION_ID, buildNotification(_state.value))

        worker = scope.launch {
            var firstError: String? = null
            var lastOutput: String? = null
            var lastTarget: QuantTarget? = null
            var completed = 0
            val done = ArrayList<Done>()

            for ((index, job) in jobs.withIndex()) {
                if (!isActive) return@launch

                val destination = destinationFor(job.source, job.target)
                val expectedBytes = job.target.estimateOutputBytes(job.source)

                if (!hasRoomFor(destination, expectedBytes)) {
                    val needed = (expectedBytes + SPACE_MARGIN_BYTES) / (1024 * 1024)
                    if (firstError == null) {
                        firstError = "${job.label}: not enough free space — about $needed MB is needed"
                    }
                    PrismLogger.logWarning(TAG, "Refusing to quantise ${job.source.name}: not enough free space")
                    continue
                }

                _state.value = State(
                    running = true,
                    modelName = modelName,
                    target = job.target,
                    percent = 0,
                    outputPath = destination.absolutePath,
                    fileLabel = job.label,
                    fileIndex = index,
                    fileCount = jobs.size,
                )
                notify(buildNotification(_state.value))

                val sidecar = File(destination.absolutePath + ".progress")
                watcher = scope.launch {
                    while (isActive) {
                        delay(1_000)
                        val current = _state.value
                        if (!current.running) break
                        val written = destination.length()
                        // Never 100 from here: only the native call returning proves the file is complete.
                        // THE NATIVE WRITER'S OWN FRACTION COMES FIRST. The output-size guess could
                        // sit a few percent below the real total, which parked a video model at 99%
                        // for its last ten minutes. The generic GGUF pass writes "<done>,<total>"
                        // beside the output, so this is the actual position in the tensor data.
                        val measured = QuantSidecar.parse(sidecar)
                        val percent = measured?.overallPercent?.takeIf { it >= 0 }
                            ?: if (expectedBytes > 0) {
                                ((written * 100) / expectedBytes).toInt().coerceIn(0, 99)
                            } else 0
                        _state.value = current.copy(
                            percent = percent,
                            bytesWritten = written,
                            layerIndex = measured?.layerIndex ?: current.layerIndex,
                            layerCount = measured?.layerCount ?: current.layerCount,
                            layerLabel = measured?.label ?: current.layerLabel,
                            layerPercent = measured?.layerPercent ?: current.layerPercent,
                        )
                        notify(buildNotification(_state.value))
                    }
                    runCatching { sidecar.delete() }
                }

                val threads = Runtime.getRuntime().availableProcessors().coerceAtMost(6)
                PrismLogger.logInfo(
                    TAG,
                    "Quantising ${QuantTarget.describe(job.target, job.source)} on $threads thread(s)",
                )

                // The Kotlin passes report each tensor directly; the native GGUF pass is read from
                // its sidecar by the watcher above. Both write the same layer fields, so the page
                // and the notification describe the run the same way whichever container it is.
                val error = job.target.quantize(job.source, destination, threads) { layer ->
                    _state.value = _state.value.copy(
                        layerIndex = layer.layerIndex,
                        layerCount = layer.layerCount,
                        layerLabel = layer.label,
                        layerPercent = layer.layerPercent,
                    )
                }
                watcher?.cancel()
                runCatching { File(destination.absolutePath + ".progress").delete() }

                // A cancel tears the coroutine down while the blocking native call is still
                // running; its result must not overwrite the "Cancelled" state afterwards.
                if (!isActive) return@launch

                if (error == null) {
                    done += Done(job.source, destination, job.target)
                    lastOutput = destination.absolutePath
                    lastTarget = job.target
                    completed++
                    PrismLogger.logSuccess(TAG, "Quantised ${job.source.name} to ${job.target.label}")
                } else {
                    if (firstError == null) firstError = "${job.label}: $error"
                    PrismLogger.logError(TAG, "Quantising ${job.source.name} failed: $error")
                }
            }

            // ONE MODEL ROW FOR A MULTI-FILE RUN. Registering every output separately was what made
            // a quantised Wan model appear four times, and let a quantised text encoder be picked
            // as a generator. Video components become a manifest; other multi-file models become a
            // single grouped entry, with MQL in the name when their levels differ.
            if (done.isNotEmpty()) registerResults(modelName, done)

            // TRAINING IS THE SECOND HALF OF A LITTLEBIT RUN, and only when the user asked for it.
            // It runs after the quantised file exists because the checkpoint is grafted onto that
            // file, and its failure is reported as a note rather than replacing the quantisation's
            // success: the model on disk is usable either way.
            var note = ""
            val train = intent?.getBooleanExtra(EXTRA_TRAIN, false) == true
            if (train && done.isNotEmpty() && isActive) {
                note = trainLittleBit(
                    done,
                    distill = intent?.getBooleanExtra(EXTRA_DISTILL, false) == true,
                    dataset = intent?.getStringExtra(EXTRA_DATASET).orEmpty(),
                )
            }

            val state = State(
                running = false,
                modelName = modelName,
                target = lastTarget ?: jobs.last().target,
                percent = if (firstError == null) 100 else 0,
                outputPath = lastOutput,
                finished = true,
                error = firstError,
                fileCount = jobs.size,
                completed = completed,
                note = note,
            )
            _state.value = state
            finish(state)
        }

        // NOT_STICKY: restarted with no intent there is nothing to resume, and a quantisation the
        // user did not ask for a second time would spend another twenty minutes of their battery.
        return START_NOT_STICKY
    }

    /**
     * The files this request should quantise, each with its own level.
     *
     * The plan is a flat string array of `path, level suffix, container, label` groups. It is one
     * intent rather than one per file because the service refuses a second request while a run is
     * active, so three intents would quantise only the first file.
     *
     * EACH LEVEL IS RESOLVED FROM ITS OWN FILE, not from a stored enum: the suffix is looked up in
     * the list that file's container offers, which is what lets GGUF, safetensors and ONNX levels
     * travel through one service.
     */
    private fun resolveJobs(intent: Intent?): List<QuantJob> {
        val plan = intent?.getStringArrayExtra(EXTRA_PLAN)
        val entries: List<List<String>> = if (!plan.isNullOrEmpty()) {
            plan.toList().chunked(PLAN_STRIDE)
        } else {
            val path = intent?.getStringExtra(EXTRA_SOURCE) ?: return emptyList()
            val level = intent.getStringExtra(EXTRA_LEVEL) ?: return emptyList()
            listOf(listOf(path, level, intent.getStringExtra(EXTRA_CONTAINER) ?: ""))
        }
        return entries.mapNotNull { entry ->
            val path = entry.getOrNull(0) ?: return@mapNotNull null
            val level = entry.getOrNull(1) ?: return@mapNotNull null
            val container = entry.getOrNull(2)?.takeIf { it.isNotEmpty() }
            val label = entry.getOrNull(3)?.takeIf { it.isNotEmpty() }
                ?: File(path).nameWithoutExtension
            val source = File(path)
            val target = QuantTarget.forSource(source).firstOrNull { candidate ->
                candidate.fileSuffix == level && (container == null || candidate.extension == container)
            }
            if (target == null) {
                PrismLogger.logWarning(TAG, "No quantisation called $level applies to ${source.name}")
                null
            } else {
                QuantJob(source, target, label)
            }
        }
    }

    override fun onDestroy() {
        watcher?.cancel()
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    /**
     * Stops the run and removes the half-written file.
     *
     * The native call cannot be interrupted from here -- it is a blocking call inside llama.cpp with
     * no cancellation hook -- so cancelling tears down the coroutine and deletes the output. The
     * native work keeps going until it finishes writing into a file nothing will read, which is not
     * ideal and is the honest limit of cancelling a third-party blocking call.
     */
    private fun cancelRun() {
        val path = _state.value.outputPath
        worker?.cancel()
        watcher?.cancel()
        runCatching { if (path != null) File(path).delete() }
        _state.value = State(running = false, finished = true, error = "Cancelled")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Where the quantised copy goes, named so the level is visible without opening anything.
     *
     * Beside the source rather than in an app-private directory: the user picked that location for
     * their models, the export action hands the file out from there, and a model the user cannot see
     * in a file browser is one they cannot back up.
     */
    private fun destinationFor(source: File, target: QuantTarget): File {
        val base = source.nameWithoutExtension
            // Strip a quantisation already in the name so requantising Q4_K_M to Q2_K does not
            // produce "model-Q4_K_M-Q2_K", which reads as a model that is somehow both.
            .replace(
                Regex("(?i)[-_.](Q\\d[_A-Z0-9]*|F16|F32|BF16|BQ|TQ|QQ|5QQ|I8|I4|Binary|Ternary|Quaternary|Quinary)$"),
                "",
            )
        // The container's own extension: a quantised safetensors is still a safetensors file, and
        // naming it `.gguf` would be a lie a loader would believe.
        val name = "$base-${target.fileSuffix}.${target.extension}"

        // Beside the source when that is writable, which is the useful place -- the user's other
        // models are there and a file browser can find it. But an imported model can perfectly well
        // live somewhere this process cannot write: a read-only mount, or a directory handed over
        // through a picker that granted read access only. Falling back to Prism's own models
        // directory means the run succeeds instead of failing at the first write.
        val beside = source.parentFile
        if (beside != null && beside.canWrite()) return File(beside, name)

        val fallback = File(filesDir, "models").apply { mkdirs() }
        PrismLogger.logInfo(
            TAG, "${beside?.absolutePath} is not writable; writing the result to ${fallback.absolutePath}"
        )
        return File(fallback, name)
    }

    /**
     * Whether there is room for the result, with a margin.
     *
     * Checked before starting rather than discovered at 90%: llama.cpp's writer fails partway
     * through on a full disk, which costs the user the whole run and leaves a truncated GGUF that
     * looks like a model. The margin exists because the estimate is an estimate, and because a
     * device with nothing spare will start killing things for other reasons anyway.
     */
    /**
     * The real completed fraction from the native writer's sidecar, or null when it has not written
     * one (the safetensors and ONNX passes, which measure their own output instead).
     */
    private fun nativePercent(sidecar: File): Int? {
        if (!sidecar.isFile) return null
        return runCatching {
            val last = sidecar.readLines().lastOrNull { it.isNotBlank() } ?: return null
            val done = last.substringBefore(',').trim().toLongOrNull() ?: return null
            val total = last.substringAfter(',', "").trim().toLongOrNull() ?: return null
            if (total <= 0) null else ((done * 100) / total).toInt().coerceIn(0, 99)
        }.getOrNull()
    }

    private fun hasRoomFor(destination: File, expectedBytes: Long): Boolean {
        val free = runCatching {
            val dir = destination.parentFile ?: return true
            android.os.StatFs(dir.absolutePath).availableBytes
        }.getOrElse { return true }
        return free > expectedBytes + SPACE_MARGIN_BYTES
    }

    /**
     * Registers the result as an imported model so it appears in the models list immediately.
     *
     * THE TYPE IS INHERITED FROM THE SOURCE when the source is a known import. A quantised copy of a
     * diffuser is a diffuser, and registering it as text -- which is what the GGUF-only version did
     * unconditionally -- would have Sam route chat through a diffusion checkpoint. Anything unknown
     * falls back to the GGUF answer, since a GGUF this app has never seen is still a text model it
     * can load.
     */
    /**
     * Trains the LittleBit factors the quantiser has just initialised, and imports the result.
     *
     * The checkpoint the trainer writes is grafted onto the SAME base GGUF the quantisation came
     * from, so the tokenizer and every non-factored tensor stay the parent's. The trained model is
     * registered as a new text model rather than replacing the untrained one: both are valid
     * exports, and the user can compare them.
     *
     * @return the sentence the page shows under the finished run.
     */
    private fun trainLittleBit(done: List<Done>, distill: Boolean, dataset: String): String {
        val main = done.firstOrNull { entry ->
            (entry.target as? QuantTarget.Gguf)?.level?.isLittleBit == true
        } ?: return ""

        val output = File(main.destination.parentFile ?: filesDir, "littlebit-training").apply { mkdirs() }
        val options = LittleBitTraining.Options(
            baseGguf = main.source.absolutePath,
            outputDirectory = output.absolutePath,
            dataset = dataset,
            distill = distill,
            bpw = PrismSettings.getLittleBitBpw(),
            itq = PrismSettings.getLittleBitItqIterations(),
            steps = LittleBitTraining.defaultSteps(PrismSettings.getLittleBitBpw()),
        )

        _state.value = _state.value.copy(note = "Training the LittleBit factors…")
        // The parsed position is what the page shows, because it carries the step, the clock and the
        // ETA; the raw line stays as the fallback for anything the reader does not recognise (a
        // PyTorch warning, the trainer's own error), and is replaced by the next parsed update.
        val outcome = LittleBitTraining.run(
            options = options,
            onLine = { line ->
                if (line.isNotBlank()) {
                    _state.value = _state.value.copy(note = line.take(160))
                }
            },
            onProgress = { progress ->
                _state.value = _state.value.copy(note = progress.describe())
            },
        )
        if (!outcome.started) return outcome.message

        val checkpoint = File(output, "littlebit.safetensors")
        if (!checkpoint.isFile) return "Training finished, but no checkpoint was written."

        val trained = File(
            main.destination.parentFile ?: filesDir,
            main.source.nameWithoutExtension + "-LittleBit-trained.gguf",
        )
        val error = PrismQuantizer.importLittleBit(main.source, listOf(checkpoint), trained)
        if (error != null) return "Trained, but the checkpoint could not be applied: $error"

        PrismSettings.removeImportedModel(trained.absolutePath)
        PrismSettings.addImportedModel(
            PrismSettings.ImportedModel(
                path = trained.absolutePath,
                displayName = "${trained.nameWithoutExtension} (LittleBit trained)",
                type = PrismSettings.MODEL_TYPE_TEXT,
            )
        )
        return "Trained and added ${trained.name} to your models."
    }

    /**
     * Files that finished, grouped into the model they belong to.
     *
     * A VIDEO MODEL HAS NO IMPORT ROW OF ITS OWN. Its quantised parts are recorded in
     * [VideoQuantManifest], which [VideoModels.components] reads at load time, so the installed
     * model stays one row and immediately starts using what was just written. Everything else is
     * registered once: the largest output is the row's path, and the other outputs are recorded as
     * companions so the registry does not list them separately.
     */
    private fun registerResults(modelName: String, results: List<Done>) {
        runCatching {
            val video = videoModelFor(results.first().source)
            if (video != null) {
                val dir = VideoModels.dir(video)
                val byRole = LinkedHashMap<String, VideoQuantManifest.Entry>()
                // KEEP WHAT AN EARLIER RUN ALREADY CHOSE. A run that quantises only the text
                // encoder must not erase the transformer entry written by the previous run.
                VideoQuantManifest.read(dir)?.byRole?.let { byRole.putAll(it) }
                results.mapNotNull { done ->
                    val role = video.roles.entries
                        .firstOrNull { it.value == done.source.name }
                        ?.key
                        ?: return@mapNotNull null
                    role to VideoQuantManifest.Entry(done.destination.name, done.target.fileSuffix)
                }.forEach { (role, entry) -> byRole[role] = entry }
                // A COMPLETE EARLIER OUTPUT IS STILL A COMPONENT. The user may have quantised the
                // transformer in a different session; requiring them to run it again just to get a
                // manifest entry would waste minutes and disk. Only GGUF parts are adopted: the
                // native video loader reads those directly, while the VAE's safetensors pass is
                // not something sd.cpp can consume.
                adoptCompleteGgufQuantisations(video, dir, byRole)
                if (byRole.isNotEmpty()) {
                    VideoQuantManifest.merge(dir, byRole)
                    // The model the user is already using should switch to the copy just made,
                    // rather than staying on the much larger original it was activated with.
                    if (VideoModels.isActive(video)) {
                        PrismSettings.setVideoModelQuantized(video.key, true)
                    }
                    PrismLogger.logInfo(
                        TAG,
                        "${VideoModels.displayName(video)} now uses ${byRole.size} quantised component(s)",
                    )
                }
                // Anything an older build registered for these files is no longer a model.
                results.forEach { PrismSettings.removeImportedModel(it.destination.absolutePath) }
                return
            }

            val type = sourceType(results.first().source)
            // Remove per-file rows first, including ones written by a previous build for the same
            // outputs, so re-quantising does not leave the old names behind beside the new group.
            results.forEach { PrismSettings.removeImportedModel(it.destination.absolutePath) }

            if (results.size == 1) {
                val only = results.first()
                PrismSettings.addImportedModel(
                    PrismSettings.ImportedModel(
                        path = only.destination.absolutePath,
                        displayName = "${only.source.nameWithoutExtension} (${only.target.fileSuffix})",
                        type = type,
                    )
                )
                return
            }

            val levels = results.map { it.target.fileSuffix }.distinct()
            val base = modelName.replace(
                Regex("(?i)\\s*\\((?:MQL|Q\\d[_A-Z0-9]*|F16|BF16|Binary|Ternary|Quaternary|Quinary)\\)$"),
                "",
            ).ifBlank { results.first().source.nameWithoutExtension }
            val groupName = if (levels.size > 1) "$base (MQL)" else "$base (${levels.first()})"
            val primary = results.maxByOrNull { it.destination.length() } ?: results.first()
            PrismSettings.addImportedModel(
                PrismSettings.ImportedModel(
                    path = primary.destination.absolutePath,
                    displayName = groupName,
                    type = type,
                )
            )
            val companions = results
                .filter { it.destination.absolutePath != primary.destination.absolutePath }
                .map { it.destination.absolutePath }
            PrismSettings.addQuantCompanions(companions)
            PrismLogger.logInfo(TAG, "Registered $groupName with ${companions.size} companion file(s)")
        }.onFailure {
            PrismLogger.logError(TAG, "Quantised model could not be added to the model list", it)
        }
    }

    /**
     * Adds complete quantised GGUF parts that are already beside the original download.
     *
     * The role name is the original file's stem (`diffusion.gguf` -> `diffusion-Q2_K.gguf`), and
     * only files matching a level this build knows are considered. The smallest complete copy wins
     * because the point of the row is to reduce memory; a file with a `.part` or `.progress`
     * sibling is skipped, since it may still be growing.
     */
    private fun adoptCompleteGgufQuantisations(
        model: VideoModels.Model,
        dir: File,
        byRole: MutableMap<String, VideoQuantManifest.Entry>,
    ) {
        model.roles.forEach { (role, fileName) ->
            if (byRole.containsKey(role)) return@forEach
            if (!fileName.endsWith(".gguf", ignoreCase = true)) return@forEach
            val stem = fileName.substringBeforeLast('.')
            val candidates = dir.listFiles().orEmpty().filter { file ->
                file.isFile && !file.name.endsWith(".part") && !file.name.endsWith(".progress") &&
                    PrismQuantizer.Level.entries.any { level ->
                        file.name.equals("$stem-${level.fileSuffix}.gguf", ignoreCase = true)
                    }
            }
            val best = candidates.minByOrNull { it.length() } ?: return@forEach
            val level = PrismQuantizer.Level.entries.first { candidate ->
                best.name.equals("$stem-${candidate.fileSuffix}.gguf", ignoreCase = true)
            }
            byRole[role] = VideoQuantManifest.Entry(best.name, level.fileSuffix)
        }
    }

    /** The video model whose install directory contains [source], if any. */
    private fun videoModelFor(source: File): VideoModels.Model? =
        VideoModels.ALL.firstOrNull { model ->
            File(VideoModels.dir(model), source.name).absolutePath == source.absolutePath
        }

    /** What the source was filed as, so a quantised copy lands in the same list. */
    private fun sourceType(source: File): String =
        PrismSettings.getImportedModels()
            .firstOrNull { it.path == source.absolutePath }
            ?.type
            ?.takeIf { it.isNotBlank() }
            // A model Prism downloaded for a feature is not an import, so the registry cannot answer
            // for it. Without this a quantised face rig or music engine was filed as a text model.
            ?: InstalledModels.typeForPath(source.absolutePath)
            ?: PrismSettings.MODEL_TYPE_TEXT

    /**
     * Swaps the ongoing notification for a result the user can act on.
     *
     * A separate id, because the ongoing notification belongs to the foreground service and vanishes
     * with it -- posting the summary under the same id would delete the result along with it.
     */
    private fun finish(state: State) {
        val summary = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(
                when {
                    state.error != null -> "Quantisation failed"
                    state.fileCount > 1 -> "Quantised ${state.completed} of ${state.fileCount} files"
                    else -> "Quantised to ${state.target?.fileSuffix}"
                }
            )
            .setContentText(
                if (state.error == null) "${state.modelName} is ready in your models"
                else state.error
            )
            .setContentIntent(openQuantView())
            .setAutoCancel(true)
            .build()

        runCatching { manager().notify(NOTIFICATION_ID + 1, summary) }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(state: State): android.app.Notification {
        ensureChannel()

        val cancelIntent = PendingIntent.getService(
            this, 0,
            Intent(this, QuantizationService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val current = if (state.fileLabel.isNotBlank()) state.fileLabel else state.target?.fileSuffix ?: ""
        val counter = if (state.fileCount > 1) " (${state.fileIndex + 1}/${state.fileCount})" else ""
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Quantising $current$counter")
            .setContentText(
                buildString {
                    append(state.modelName).append(" → ").append(state.target?.fileSuffix ?: "")
                    if (state.layerText.isNotBlank()) append(" · ").append(state.layerText)
                }
            )
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    buildString {
                        append(state.modelName)
                        append("\n").append(state.target?.label ?: "")
                        if (state.layerText.isNotBlank()) append("\n").append(state.layerText)
                        if (state.bytesWritten > 0) {
                            append("\n").append(state.bytesWritten / (1024 * 1024)).append(" MB written")
                        }
                    }
                )
            )
            .setProgress(100, state.percent, state.percent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openQuantView())
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", cancelIntent)
            .build()
    }

    /**
     * Opens Prism on the models page, showing the quantisation view.
     *
     * SINGLE_TOP rather than a fresh task: the launcher is `singleTask` and already running, so this
     * has to arrive as a new intent on the existing instance -- `onNewIntent` is what actually turns
     * the pager to the right page. Starting a new task would show the launcher on whatever page it
     * was already on and drop the request.
     */
    private fun openQuantView(): PendingIntent {
        val intent = Intent(this, LauncherActivity::class.java)
            .setAction(LauncherActivity.ACTION_SHOW_QUANTISATION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this, 1, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun notify(notification: android.app.Notification) {
        runCatching { manager().notify(NOTIFICATION_ID, notification) }
    }

    private fun manager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        manager().createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Quantisation", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress while Prism quantises a model"
                setShowBadge(false)
            }
        )
    }

    /** What the quantisation view reads to draw itself. */
    data class State(
        /** A line about what happened after the files were written -- training, or why it did not run. */
        val note: String = "",
        val running: Boolean = false,
        val modelName: String = "",
        val target: QuantTarget? = null,
        val percent: Int = 0,
        val bytesWritten: Long = 0L,
        /** Where the finished model landed, for the export action. */
        val outputPath: String? = null,
        val finished: Boolean = false,
        val error: String? = null,
        /** Which file of a multi-file model this state is about, and how many there are. */
        val fileLabel: String = "",
        val fileIndex: Int = 0,
        val fileCount: Int = 0,
        /** How many files finished, for a batch's summary line. */
        val completed: Int = 0,
        /** Position in the current file's tensor list, for the per-layer percentage. */
        val layerIndex: Int = 0,
        val layerCount: Int = 0,
        val layerLabel: String = "",
        val layerPercent: Int = 0,
    ) {
        val layerText: String
            get() = if (layerCount <= 0) "" else "Layer ${layerIndex.coerceAtLeast(1)}/$layerCount · $layerPercent%"
    }

    companion object {
        private const val TAG = "PrismQuant"
        private const val CHANNEL_ID = "prism_quantisation"
        private const val NOTIFICATION_ID = 8901
        /** Headroom over the estimate, so a slightly-wrong guess does not fill the device. */
        private const val SPACE_MARGIN_BYTES = 256L * 1024 * 1024

        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_LEVEL = "level"
        private const val EXTRA_MODEL_NAME = "modelName"
        private const val EXTRA_PLAN = "plan"
        private const val EXTRA_TRAIN = "train"
        private const val EXTRA_DISTILL = "distill"
        private const val EXTRA_DATASET = "dataset"

        /** Strings per planned file: path, level suffix, container, label. */
        private const val PLAN_STRIDE = 4

        /** The container the level belongs to, so a name that exists in both lists cannot be taken
         * for the wrong one. Null means "resolve against whatever applies". */
        private const val EXTRA_CONTAINER = "container"
        const val ACTION_CANCEL = "com.prism.launcher.QUANT_CANCEL"

        /**
         * Process-wide, so the page can be swiped away and come back to a run still in flight.
         * Holding this in the view would mean leaving the page abandoned the progress display while
         * the work carried on invisibly.
         */
        private val _state = MutableStateFlow(State())
        val state: StateFlow<State> = _state

        fun start(context: Context, source: File, target: QuantTarget) =
            start(context, source.nameWithoutExtension, listOf(QuantJob(source, target, source.nameWithoutExtension)))

        /**
         * Quantises several files in sequence, each at the level chosen for it.
         *
         * Sequential rather than parallel: two runs would compete for the same cores and the same
         * memory bandwidth and finish later than one after the other, and one notification has to
         * describe one run.
         */
        fun start(
            context: Context,
            modelName: String,
            jobs: List<QuantJob>,
            train: Boolean = false,
            distill: Boolean = false,
            dataset: String = "",
        ) {
            if (jobs.isEmpty()) return
            val plan = jobs.flatMap { job ->
                listOf(job.source.absolutePath, job.target.fileSuffix, job.target.extension, job.label)
            }.toTypedArray()
            val intent = Intent(context, QuantizationService::class.java)
                .putExtra(EXTRA_MODEL_NAME, modelName)
                .putExtra(EXTRA_PLAN, plan)
                .putExtra(EXTRA_TRAIN, train)
                .putExtra(EXTRA_DISTILL, distill)
                .putExtra(EXTRA_DATASET, dataset)
            context.startForegroundService(intent)
        }

        fun cancel(context: Context) {
            context.startService(
                Intent(context, QuantizationService::class.java).setAction(ACTION_CANCEL)
            )
        }
    }
}
