package com.prism.launcher.vr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.prism.launcher.PrismLogger
import com.prism.launcher.display.StereoViewer
import com.prism.launcher.display.WirelessDisplay
import com.prism.launcher.display.mirror.MirrorFrame
import com.prism.launcher.display.mirror.MirrorStreamClient
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * The stereoscopic wireless display, as a headset actually shows it.
 *
 * ## What was wrong before
 *
 * The receiver used to open [com.prism.launcher.display.DisplayReceiverActivity]: a full-screen
 * Android window showing the other device's screen as one flat image. In a headset that window is a
 * panel among Prism's other panels — a smaller, blurrier copy of a phone, floating next to the
 * launcher. That is the "page split in two where you can still see everything else" this replaces.
 *
 * ## What it does now
 *
 * A stream marked `stereo` is taken by [StereoViewer]'s handler instead of by the flat receiver.
 * Prism then
 *
 *  1. hides every Prism panel, so the stage is empty,
 *  2. tells the renderer the remote screen owns the frame ([VrWorld.nativeRemoteActive]), which stops
 *     the room, the city and the panels being drawn at all, and
 *  3. feeds the decoded frames in as RGBA, one per eye from that eye's own projection.
 *
 * The result is one large surface two metres in front of the user with real parallax, filling the
 * headset's field of view, on a black field: the app on the other device is the only thing in the
 * world, the way a VR game is. The screen is 2D because a phone app is 2D — no renderer can invent
 * depth a 2D app never had — but it is placed *in* the scene and seen by both eyes at that distance,
 * so it behaves like a cinema screen rather than a sticker on the lens.
 *
 * ## When it ends
 *
 * The supervisor stops the moment the link or the stereo setting goes away, and the worker stops if
 * the sender closes the socket. Either way the panels come back and the renderer returns to the room.
 */
object VrRemoteScreen {

    private const val TAG = "PrismStereo"

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "prism-vr-remote").apply { isDaemon = true }
    }

    @Volatile
    private var client: MirrorStreamClient? = null

    /** The stage is live and can accept a stream. */
    @Volatile
    private var running = false

    /** A stream is on screen right now. */
    @Volatile
    var active: Boolean = false
        private set

    @Volatile
    private var panels: VrPanels? = null

    private var supervisor: Thread? = null

    /** Reused across frames; grown when the far device changes resolution. */
    private var pixels: ByteBuffer = ByteBuffer.allocate(0)

    /** Called by [VrActivity] once the panels exist and the renderer is up. */
    fun install(stagePanels: VrPanels) {
        if (running) return
        panels = stagePanels
        running = true
        StereoViewer.handler = { host, port, token, width, height, from ->
            start(host, port, token, width, height, from)
        }
        supervisor = Thread({
            while (running) {
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (active && (!WirelessDisplay.isConnected() || !WirelessDisplay.isStereo())) {
                    stop("the link or the stereo setting went away")
                }
            }
        }, "prism-vr-remote-watch").apply {
            isDaemon = true
            start()
        }
        PrismLogger.logInfo(TAG, "stereoscopic viewer ready")
    }

    fun uninstall() {
        running = false
        StereoViewer.handler = null
        supervisor?.interrupt()
        supervisor = null
        stop("the stage closed")
        panels = null
    }

    /**
     * Takes a stereo stream. Returns false when there is no stage to put it on, which sends the
     * mirror back to the flat receiver.
     */
    private fun start(host: String, port: Int, token: String, width: Int, height: Int, from: String): Boolean {
        if (!running) return false
        stop(null)
        val stream = try {
            MirrorStreamClient(host, port, token)
        } catch (error: Exception) {
            PrismLogger.logError(TAG, "could not open the stereo stream", error)
            return false
        }
        client = stream
        active = true
        VrInput.landscape = width >= height
        VrWorld.nativeRemoteActive(true)
        panels?.openPanels()?.forEach { it.hide() }
        PrismLogger.logInfo(TAG, "stereo stream from $from (${width}x$height) is the whole frame")

        worker.execute {
            try {
                stream.connect()
                while (running && client === stream) {
                    val frame = stream.readFrame() ?: break
                    publish(frame)
                }
            } catch (error: Exception) {
                if (client === stream) PrismLogger.logWarning(TAG, "stereo stream ended: ${error.message}")
            } finally {
                if (client === stream) stop("the sender closed the stream")
            }
        }
        return true
    }

    /** Decodes one frame straight into the renderer's queue. */
    private fun publish(frame: MirrorFrame) {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bitmap = runCatching {
            BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size, options)
        }.getOrNull() ?: return
        try {
            if (pixels.capacity() < bitmap.byteCount) pixels = ByteBuffer.allocate(bitmap.byteCount)
            pixels.clear()
            bitmap.copyPixelsToBuffer(pixels)
            VrInput.landscape = bitmap.width >= bitmap.height
            VrWorld.nativeRemoteFrame(pixels.array(), bitmap.width, bitmap.height)
        } catch (error: Exception) {
            PrismLogger.logWarning(TAG, "frame dropped: ${error.message}")
        } finally {
            bitmap.recycle()
        }
    }

    /** Ends the stream and gives the stage back. Safe from any thread. */
    private fun stop(reason: String?) {
        if (reason != null && active) PrismLogger.logInfo(TAG, reason)
        val hadStream = active || client != null
        active = false
        client?.close()
        client = null
        if (hadStream) {
            VrWorld.nativeRemoteActive(false)
            VrWorld.nativeRemoteClear()
            panels?.openPanels()?.forEach { it.show() }
        }
    }
}
