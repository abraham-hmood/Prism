package com.prism.launcher.speech

import com.prism.launcher.PrismLogger

/**
 * Fetches the voice-conversion models the moment onboarding ends.
 *
 * ## Why here, and why now
 *
 * Kokoro has 54 published voices and no way to make a new one: a cloned voice, including Prism's
 * own Sadie Lane and Marlow Quinn, is Kokoro's audio re-voiced towards the recording. That
 * re-voicing is OpenVoice v2, two files, 131 MB, and it is the difference between a clone speaking
 * as itself and a clone refusing to speak at all.
 *
 * A new user does not know any of that. They finish the tour, pick a voice, and the first thing
 * that voice does is fail on a download they were never told about. The tour's last tap is the one
 * moment where nothing is waiting for audio and the reason is obvious, so the fetch starts there.
 *
 * ## What it does not do
 *
 * No progress bar and no blocking: the tour closes immediately and the work happens on its own
 * thread. Progress goes to System Diagnostics, in tenths rather than per chunk, so a 131 MB fetch
 * is a dozen lines in the log instead of a thousand. A failure is logged with its reason and
 * costs nothing else: the engine reports what is missing under the voice's own name if it is
 * picked before the fetch succeeds, and selecting a clone fetches the base voice it needs
 * independently.
 *
 * Once the files are in place, every stored clone has its tone direction computed here. That is
 * the 3 MB encoder over a few seconds of audio per voice, and doing it now means the first
 * sentence spoken in a cloned voice is not also the first time the encoder has ever run.
 */
object CloneModelsBootstrap {

    private const val TAG = "VoiceCloning"

    /** One fetch per process, however many times the tour is finished or replayed. */
    @Volatile
    private var started = false

    /** Starts the download if it is needed. Returns immediately; safe to call from the UI thread. */
    fun start() {
        if (started) return
        started = true
        if (OpenVoiceEngine.isInstalled()) {
            PrismLogger.logInfo(TAG, "OpenVoice v2 is already installed; nothing to fetch")
            return
        }
        Thread({ download() }, "clone-models-onboarding").apply { isDaemon = true; start() }
    }

    private fun download() {
        PrismLogger.logInfo(
            TAG,
            "Onboarding finished: fetching OpenVoice v2 (" +
                VoiceCloningModels.totalSizeLabel(OpenVoiceEngine.models) + ")",
        )
        var lastStep = -1
        val error = runCatching {
            OpenVoiceEngine.ensureInstalled { model, copied, total ->
                if (total <= 0) return@ensureInstalled
                val percent = (copied * 100 / total).toInt()
                // A tenth of the way at a time. A file arrives in thousands of chunks, and a log
                // line per chunk would bury everything else in System Diagnostics.
                if (percent >= lastStep + 10) {
                    lastStep = percent
                    PrismLogger.logInfo(
                        TAG,
                        "OpenVoice v2 ${model.label}: $percent% of ${model.sizeLabel}",
                    )
                }
            }
        }.getOrElse { it.message ?: it.javaClass.simpleName }

        if (error != null) {
            PrismLogger.logError(TAG, "The OpenVoice v2 models did not finish downloading: $error")
            return
        }
        PrismLogger.logSuccess(TAG, "OpenVoice v2 downloaded: cloned voices now speak as themselves")
        prepareStoredClones()
    }

    /** Computes and caches the tone direction of every clone that has a recording but no tone yet. */
    private fun prepareStoredClones() {
        ClonedVoices.all().forEach { clone ->
            val reference = ClonedVoices.refFor(clone.id) ?: return@forEach
            if (ClonedVoices.toneFor(clone.id) != null) return@forEach
            runCatching { OpenVoiceEngine.prepare(clone.id, reference) }
                .onFailure {
                    PrismLogger.logWarning(
                        TAG,
                        "Could not prepare ${clone.displayName}: ${it.message}",
                    )
                }
        }
    }
}
