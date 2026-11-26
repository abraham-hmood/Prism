package com.prism.launcher.aether

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.Display
import android.view.Surface
import androidx.core.content.ContextCompat
import com.prism.launcher.calls.CallDevices
import com.prism.launcher.calls.MeshCamera
import java.io.IOException
import java.io.OutputStream
import com.prism.launcher.aether.AetherIpcProtocol as Ipc

/**
 * Opens the camera and microphone chosen in Settings → Phone and Meshnet Calls and streams them to
 * Aether's senses (`:aether`, [AetherPerception]) -- only while something holds it: the conversation
 * screen while her stage is shown instead of the messages, and a call to her.
 *
 * HELD PER OWNER. The call screen opens over the conversation, and Android shows the new screen
 * before it stops the old one, so each owner [acquire]s and [release]s its own hold and the devices
 * stay open across the hand-over instead of closing and fighting to reopen.
 *
 * WHAT SHE IS GIVEN. Pictures as she takes them in: stood upright, the centre square, 128 x 128, one
 * colour plane after another ([AetherLiveSenses.FRAME_BYTES]), a few a second. Sound as 16-bit mono
 * PCM at her cochlea's rate in tenth-of-a-second pieces. The front camera is not mirrored: she sees
 * what a camera in her place would see.
 *
 * A CALL SHARES THE MICROPHONE. Only one capture of a microphone gets the sound, so on a call this
 * capture is the only one: [openRecognizerTap] hands the speech recogniser the same audio she hears
 * (Android 13's EXTRA_AUDIO_SOURCE), rather than the recogniser opening the microphone itself and
 * leaving her deaf for exactly the part of the call that is the other person talking.
 */
object AetherSenseCapture {

    private const val TAG = "AetherSenses"

    private val owners = HashMap<String, Pair<Boolean, Boolean>>()   // owner -> (camera, mic)
    private var appContext: Context? = null
    private var camera: MeshCamera? = null
    @Volatile private var mic: MicRun? = null
    @Volatile private var lastFrameAt = 0L

    /** While true the microphone keeps running but she is sent silence (a muted call). */
    @Volatile var muted = false

    /** While true the microphone is released for someone else (a recogniser that must open it itself). */
    @Volatile private var micPaused = false

    /** When the microphone last heard something speech-loud (ms), for telling a deaf recogniser from a quiet room. */
    @Volatile var lastLoudAt = 0L
        private set

    @Volatile private var tap: OutputStream? = null

    private val main = Handler(Looper.getMainLooper())
    private val keepAlive = object : Runnable {
        override fun run() {
            if (owners.isEmpty()) return
            AetherIpcClient.send(Ipc.MSG_SENSE_START, startBundle())
            main.postDelayed(this, KEEP_ALIVE_MS)
        }
    }

    fun hasCameraPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun hasMicPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Opens what [owner] asks for (and has permission for); main thread. */
    fun acquire(ctx: Context, owner: String, wantCamera: Boolean = true, wantMic: Boolean = true) {
        val c = ctx.applicationContext
        appContext = c
        owners[owner] = (wantCamera && hasCameraPermission(c)) to (wantMic && hasMicPermission(c))
        apply()
    }

    /** Lets go of [owner]'s hold; the devices close when nobody holds them. Main thread. */
    fun release(owner: String) {
        if (owners.remove(owner) == null) return
        apply()
    }

    /** Whether any owner holds the senses open. */
    fun isOpen(): Boolean = owners.isNotEmpty()

    /** Releases the microphone for someone else while [paused] (the camera stays); main thread. */
    fun pauseMic(paused: Boolean) {
        if (micPaused == paused) return
        micPaused = paused
        apply()
    }

    private fun apply() {
        val ctx = appContext ?: return
        val wantCamera = owners.values.any { it.first }
        val wantMic = owners.values.any { it.second }
        if (wantCamera) startCamera(ctx) else stopCamera()
        if (wantMic && !micPaused) startMic(ctx) else stopMic()
        main.removeCallbacks(keepAlive)
        if (owners.isEmpty()) {
            closeRecognizerTap()
            AetherIpcClient.send(Ipc.MSG_SENSE_STOP)
            AetherLog.info(AetherLog.Area.BRAIN, "Her senses closed")
        } else {
            keepAlive.run()
            AetherLog.info(AetherLog.Area.BRAIN, "Her senses open: camera ${if (wantCamera) "on" else "off"}, microphone ${if (wantMic) "on" else "off"}")
        }
    }

    private fun startBundle() = Bundle().apply {
        putBoolean(Ipc.KEY_SENSE_CAMERA, camera != null)
        putBoolean(Ipc.KEY_SENSE_MIC, mic?.running == true)
    }

    // ── Camera ────────────────────────────────────────────────────────────

    private fun startCamera(ctx: Context) {
        if (camera?.running == true) return
        val display = ctx.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val cam = MeshCamera(ctx, displayRotation = {
            when (display?.rotation) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
        }) { jpeg, rotation, _ -> onCameraFrame(jpeg, rotation) }
        if (cam.start()) camera = cam
        else AetherLog.warn(AetherLog.Area.BRAIN, "Her senses: the camera could not be opened")
    }

    private fun stopCamera() {
        camera?.stop()
        camera = null
    }

    /** On the camera's thread: a JPEG becomes what her retina takes in, at most [FRAMES_PER_SECOND] a second. */
    private fun onCameraFrame(jpeg: ByteArray, rotation: Int) {
        val now = System.currentTimeMillis()
        if (now - lastFrameAt < 1000L / FRAMES_PER_SECOND) return
        lastFrameAt = now
        val frame = runCatching { retinaFrame(jpeg, rotation) }.getOrNull() ?: return
        AetherIpcClient.send(Ipc.MSG_SENSE_FRAME, Bundle().apply { putByteArray(Ipc.KEY_FRAME, frame) })
    }

    /** Upright, the centre square, [AetherLiveSenses.FRAME_SIDE] square, colour planes in turn. */
    private fun retinaFrame(jpeg: ByteArray, rotation: Int): ByteArray? {
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val upright = if (rotation % 360 == 0) decoded else {
            val m = android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also { if (it !== decoded) decoded.recycle() }
        }
        val side = minOf(upright.width, upright.height)
        val square = Bitmap.createBitmap(upright, (upright.width - side) / 2, (upright.height - side) / 2, side, side)
        val n = AetherLiveSenses.FRAME_SIDE
        val small = Bitmap.createScaledBitmap(square, n, n, true)
        val pixels = IntArray(n * n)
        small.getPixels(pixels, 0, n, 0, 0, n, n)
        for (b in listOf(small, square, upright).distinct()) if (!b.isRecycled) b.recycle()
        val plane = n * n
        val out = ByteArray(plane * 3)
        for (i in 0 until plane) {
            val p = pixels[i]
            out[i] = (p shr 16 and 0xFF).toByte()
            out[plane + i] = (p shr 8 and 0xFF).toByte()
            out[2 * plane + i] = (p and 0xFF).toByte()
        }
        return out
    }

    // ── Microphone ────────────────────────────────────────────────────────

    /** One capture run. Its own flag, so a run being stopped cannot clear the flag of the run that replaced it. */
    private class MicRun { @Volatile var running = true }

    @SuppressLint("MissingPermission")   // acquire() only asks for the microphone with RECORD_AUDIO granted
    private fun startMic(ctx: Context) {
        if (mic?.running == true) return
        val rate = AetherTuning.speechSampleRate
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) { AetherLog.warn(AetherLog.Area.BRAIN, "Her senses: no microphone at $rate Hz"); return }
        val record = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, rate / 5 * 2))
        } catch (e: Exception) {
            AetherLog.warn(AetherLog.Area.BRAIN, "Her senses: the microphone could not be opened: ${e.message}")
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); return }
        CallDevices.applyTo(ctx, record)
        val run = MicRun()
        mic = run
        Thread({
            val chunk = ShortArray(rate / 10)
            val bytes = ByteArray(chunk.size * 2)
            try {
                record.startRecording()
                while (run.running) {
                    val n = record.read(chunk, 0, chunk.size)
                    if (n <= 0) continue
                    val heard = if (muted) ShortArray(n) else chunk.copyOf(n)
                    var energy = 0.0
                    for (i in 0 until n) { val v = heard[i] / 32768.0; energy += v * v }
                    if (kotlin.math.sqrt(energy / n) >= LOUD_RMS) lastLoudAt = System.currentTimeMillis()
                    AetherIpcClient.send(Ipc.MSG_SENSE_AUDIO, Bundle().apply {
                        putShortArray(Ipc.KEY_PCM, heard); putInt(Ipc.KEY_RATE, rate)
                    })
                    tap?.let { out ->
                        for (i in 0 until n) { val v = heard[i].toInt(); bytes[2 * i] = (v and 0xFF).toByte(); bytes[2 * i + 1] = (v shr 8 and 0xFF).toByte() }
                        try { out.write(bytes, 0, 2 * n) } catch (e: IOException) { closeRecognizerTap() }
                    }
                }
            } catch (e: Exception) {
                AetherLog.warn(AetherLog.Area.BRAIN, "Her senses: the microphone stopped: ${e.message}")
            } finally {
                runCatching { record.stop() }
                record.release()
                run.running = false
            }
        }, "aether-senses-mic").apply { isDaemon = true; start() }
    }

    private fun stopMic() {
        mic?.running = false
        mic = null
    }

    /** Whether the microphone is being captured here (so a recogniser can be fed from it). */
    fun micOpen(): Boolean = mic?.running == true

    /**
     * A pipe the speech recogniser reads this capture's audio from: 16-bit little-endian mono PCM at
     * [AetherTuning.speechSampleRate]. The caller passes the returned read end as
     * RecognizerIntent.EXTRA_AUDIO_SOURCE and calls [closeRecognizerTap] when recognition ends.
     */
    fun openRecognizerTap(): ParcelFileDescriptor? {
        if (!micOpen()) return null
        closeRecognizerTap()
        return try {
            val (read, write) = ParcelFileDescriptor.createPipe()
            tap = ParcelFileDescriptor.AutoCloseOutputStream(write)
            read
        } catch (e: IOException) {
            null
        }
    }

    fun closeRecognizerTap() {
        val out = tap
        tap = null
        runCatching { out?.close() }
    }

    /** RMS (full scale 1) above which a tenth of a second counts as someone speaking. */
    private const val LOUD_RMS = 0.03
    private const val FRAMES_PER_SECOND = 4
    private const val KEEP_ALIVE_MS = 2_000L
}
