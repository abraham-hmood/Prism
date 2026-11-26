package com.prism.launcher.aether

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * The `:aether` half of Aether's live senses: the camera frames and microphone audio the app
 * streams in ([AetherSenseCapture] → [AetherService]) become passes of experience on the one resident
 * brain ([AetherLiveSenses]).
 *
 * ONE BRAIN, ONE USER AT A TIME. [brainLock] is held by every job that touches the brain -- training,
 * a chat turn, a test generation, a knowledge merge -- and by each perception pass. A pass only ever
 * TRIES the lock: while she is training or answering, she is simply not perceiving, and a chat turn
 * waits at most for the pass already running.
 *
 * Only while the app asks: the senses open when the conversation hides to show her, or a call to her
 * starts, and close when that ends. Nothing here opens a camera or microphone; it only receives.
 */
object AetherPerception {

    val brainLock = Mutex()

    @Volatile var active = false
        private set

    private var loop: Job? = null
    private var live: AetherLiveSenses? = null
    private var liveFor: AetherConnectome? = null

    // What arrived since the last pass. Guarded by `this`.
    private val frames = ArrayList<ByteArray>()
    private var lastFrame: ByteArray? = null
    private var pcm = ShortArray(MAX_PCM)
    private var pcmCount = 0
    private var rate = AetherTuning.speechSampleRate
    @Volatile private var lastInputAt = 0L

    /** Starts the pass loop (idempotent). */
    fun start(ctx: Context, scope: CoroutineScope) {
        markInput()
        if (active && loop?.isActive == true) return
        active = true
        val appContext = ctx.applicationContext
        loop = scope.launch(Dispatchers.Default) {
            AetherLog.info(AetherLog.Area.BRAIN, "Live senses on: she can see and hear through the phone")
            while (isActive && active) {
                // The app stopped sending (screen closed without a stop): close after a while.
                if (System.currentTimeMillis() - lastInputAt > IDLE_STOP_MS) break
                val (seen, heard, sampleRate) = take()
                if (heard.size < minPcm(sampleRate) && seen.isEmpty()) { delay(WAIT_MS); continue }
                if (!brainLock.tryLock()) { delay(BUSY_WAIT_MS); continue }
                try {
                    val brain = AetherStudio.brain(appContext)
                    val senses = live?.takeIf { liveFor === brain } ?: AetherLiveSenses(brain).also { live = it; liveFor = brain }
                    senses.perceive(seen, heard, sampleRate)
                } catch (e: OutOfMemoryError) {
                    AetherLog.fatal(AetherLog.Area.BRAIN, "Live senses ran out of memory; closing them", e)
                    active = false
                } catch (e: Exception) {
                    AetherLog.error(AetherLog.Area.BRAIN, "A live perception pass failed", e)
                    delay(ERROR_WAIT_MS)
                } finally {
                    brainLock.unlock()
                }
            }
            active = false
            AetherLog.info(AetherLog.Area.BRAIN, "Live senses off")
        }
    }

    fun stop() {
        active = false
        loop?.cancel()
        loop = null
        synchronized(this) { frames.clear(); lastFrame = null; pcmCount = 0 }
    }

    fun onFrame(frame: ByteArray) {
        if (frame.size != AetherLiveSenses.FRAME_BYTES) return
        synchronized(this) {
            frames.add(frame)
            if (frames.size > MAX_FRAMES) frames.removeAt(0)
            lastFrame = frame
        }
        markInput()
    }

    fun onAudio(samples: ShortArray, sampleRate: Int) {
        synchronized(this) {
            if (sampleRate != rate) { rate = sampleRate; pcmCount = 0 }
            // Keep the most recent MAX_PCM samples: a pass that waited for the lock hears the latest second.
            val n = samples.size
            if (n >= MAX_PCM) {
                System.arraycopy(samples, n - MAX_PCM, pcm, 0, MAX_PCM); pcmCount = MAX_PCM
            } else {
                val overflow = pcmCount + n - MAX_PCM
                if (overflow > 0) { System.arraycopy(pcm, overflow, pcm, 0, pcmCount - overflow); pcmCount -= overflow }
                System.arraycopy(samples, 0, pcm, pcmCount, n); pcmCount += n
            }
        }
        markInput()
    }

    private fun markInput() { lastInputAt = System.currentTimeMillis() }

    /** What arrived since the last pass (the last frame again when no new one came), and clears it. */
    private fun take(): Triple<List<ByteArray>, ShortArray, Int> = synchronized(this) {
        val seen: List<ByteArray> = if (frames.isNotEmpty()) ArrayList(frames) else listOfNotNull(lastFrame)
        frames.clear()
        val heard = pcm.copyOf(pcmCount)
        pcmCount = 0
        Triple(seen, heard, rate)
    }

    /** About a second of sound at most per pass (a pass is at most [AetherLiveSenses.MAX_STEPS] hops anyway). */
    private const val MAX_PCM = 16_000
    /** A pass waits for a tenth of a second of sound when there is no new picture. */
    private fun minPcm(sampleRate: Int) = sampleRate / 10
    private const val MAX_FRAMES = 8
    private const val WAIT_MS = 40L
    private const val BUSY_WAIT_MS = 250L
    private const val ERROR_WAIT_MS = 1_000L
    private const val IDLE_STOP_MS = 5_000L
}
