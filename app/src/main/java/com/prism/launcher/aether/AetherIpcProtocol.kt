package com.prism.launcher.aether

/**
 * The `Message.what` codes and `Bundle` keys `AetherService` (`:aether` process) and
 * `AetherIpcClient` (main process) agree on. A shared object rather than duplicated magic
 * numbers in both files, since a mismatch between the two sides would fail silently (a dropped
 * or misrouted `Message`, not a compile error).
 *
 * WHY THIS EXISTS AT ALL. Once `AetherService` runs in its own process (`android:process=
 * ":aether"` on the manifest entry, see that file), `AetherTrainingState`/`AetherChatState` are
 * no longer one set of singletons -- Kotlin `object`s are per-process, so the service's writes to
 * them land in the `:aether` process's copy, invisible to `AetherTrainingActivity`'s/
 * `ConversationActivity`'s `.collect{}` calls on the MAIN process's copy. The command-IN
 * direction (train/chat/test/stop) needs no bridge -- `startService`/`startForegroundService`
 * Intents already cross process boundaries natively. Only this state-OUT direction does.
 */
object AetherIpcProtocol {
    const val MSG_REGISTER_CLIENT = 1
    const val MSG_UNREGISTER_CLIENT = 2

    const val MSG_TRAINING_LOG = 10
    const val MSG_TRAINING_PROGRESS = 11
    const val MSG_TRAINING_STARTED = 12
    const val MSG_TRAINING_FINISHED = 13

    const val MSG_CHAT_BUSY = 20
    const val MSG_CHAT_PROGRESS = 21
    const val MSG_CHAT_IDLE = 22
    const val MSG_CHAT_REVISION_BUMP = 23

    // Phase 9's pose, out to the avatar: AetherPoseBus is per process, and the renderer is in the app's.
    const val MSG_POSE = 30
    const val KEY_POSE_ANGLES = "pose_angles"
    const val KEY_POSE_GAZE = "pose_gaze"
    const val KEY_POSE_EYES = "pose_eyes"
    const val KEY_POSE_FACE = "pose_face"
    // Phase 12's body state, out to the avatar likewise: breathing, slump, flush.
    const val MSG_BODY = 31
    const val KEY_BODY = "body_state"

    /** Phase 18: the brain's descending locomotor command (drive, turn, going 0/1), to the avatar's spinal cord. */
    const val MSG_LOCOMOTION = 32
    const val KEY_LOCOMOTION = "locomotion"
    /** Phase 18, app -> service: somewhere to walk to (world x, z), or an empty array to stop. */
    const val MSG_WALK_TO = 60
    const val KEY_WALK_TO = "walk_to"
    /** Phase 18, app -> service: the avatar's odometry (x, z, heading), for her parietal cortex. */
    const val MSG_ODOMETRY = 61
    const val KEY_ODOMETRY = "odometry"

    // Her live senses, IN from the app (AetherSenseCapture): which senses are open, then the camera's
    // frames (AetherLiveSenses.FRAME_BYTES each) and the microphone's 16-bit PCM as it arrives.
    const val MSG_SENSE_START = 40
    const val MSG_SENSE_STOP = 41
    const val MSG_SENSE_FRAME = 42
    const val MSG_SENSE_AUDIO = 43
    const val KEY_SENSE_CAMERA = "sense_camera"
    const val KEY_SENSE_MIC = "sense_mic"
    const val KEY_FRAME = "frame"
    const val KEY_PCM = "pcm"
    const val KEY_RATE = "rate"

    // Phase 11: a night's sleep, asked for by AetherSleepWorker while the phone is idle and charging, and its account.
    const val MSG_SLEEP = 50
    const val MSG_SLEEP_DONE = 51
    const val KEY_SLEEP_OK = "sleep_ok"

    const val KEY_LOG_LINE = "log_line"
    const val KEY_SUMMARY = "summary"
    const val KEY_STATUS = "status"

    // AetherTrainer.Progress fields, flattened -- Progress lives in the plain-JVM `core` module,
    // which cannot depend on `android.os.Parcelable`, so a Bundle of primitives crosses the
    // Binder boundary instead of the data class itself.
    const val KEY_P_EPOCH = "p_epoch"
    const val KEY_P_TOTAL_EPOCHS = "p_total_epochs"
    const val KEY_P_SAMPLE = "p_sample"
    const val KEY_P_TOTAL_SAMPLES = "p_total_samples"
    const val KEY_P_CAPTION = "p_caption"
    const val KEY_P_LOSS = "p_loss"
    const val KEY_P_PHASE = "p_phase"

    /** Throttle for the one genuinely high-frequency relay, [MSG_TRAINING_PROGRESS] (fires per
     * training sample). Not applied to start/finish or to log lines -- those are discrete,
     * already-rate-limited events that must never race the progress firehose for the same
     * throttle window and lose. */
    const val RELAY_THROTTLE_MS = 100L
}
