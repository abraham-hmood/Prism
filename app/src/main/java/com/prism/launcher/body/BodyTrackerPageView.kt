package com.prism.launcher.body

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.prism.core.MeshTransport
import com.prism.launcher.calls.MeshCamera
import com.prism.launcher.platform.AndroidImageCodec
import com.prism.launcher.spatial.Intrinsics
import com.prism.launcher.spatial.Vec3
import com.prism.launcher.trusted.TrustedDevices
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.tan

/**
 * Prism Body tracker, as a page on a phone and on the headset.
 *
 * ## What it is
 *
 * A trusted-device list, a tracker and a viewer, in one view. Tapping a trusted device asks it to
 * start body tracking; the device that receives the request switches to its camera layout, draws the
 * part squares over the picture and streams a solved skeleton back. The receiving page draws that
 * skeleton. Both ends feed [BodySuitBridge], so an app that knows nothing about Prism can read the
 * same body the way it reads a suit.
 *
 * ## The camera device
 *
 * [MeshCamera] already knows how to get frames out of a phone without a preview surface, so it is
 * reused rather than reimplemented. Each frame is decoded, reduced to a luma plane, segmented by
 * [BodyVisionState], and the part boxes it finds become a [BodyFrame] through [BodyRig.fromVision].
 * A tap on a part locks the segmentation to that person, which is what "focus on that person's body"
 * means here.
 *
 * ## The headset
 *
 * When the OpenXR poses are readable ([BodyHardware.vrAvailable]), the page offers controller
 * tracking. Two controllers strapped to the upper calves give each shin's direction; the head gives
 * the torso; [BodyRig.fromControllers] fills in every other joint. The runtime's own tracking and
 * every phone sensor are both used, which is why the diagnostics line names the sensors that were
 * found.
 */
class BodyTrackerPageView(context: Context) : FrameLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val workers: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "prism-body-vision").apply { isDaemon = true }
    }
    private val vision = BodyVisionState()
    private val root = LinearLayout(context)
    private var statusLine: TextView? = null
    private var overlay: CameraOverlay? = null
    private var viewer: SkeletonView? = null
    private var camera: MeshCamera? = null
    private var controllerThread: Thread? = null
    private var controllerSensors: BodyHardware.Sensors? = null

    /**
     * The skeleton the controller thread draws into.
     *
     * A FIELD rather than the reference the thread was started with: a rebuild (a theme change, a
     * role change) makes a new view, and a thread still posting into the old one would leave the
     * page on screen permanently empty.
     */
    private var controllerSkeleton: SkeletonView? = null
    private var currentPerson: Int? = null
    private var lastSolved: BodyFrame? = null
    private var shownRole: BodyRole? = null
    private var shownControllerMode = false
    private var shownPresence = ""
    private var lastPresenceCheck = 0L
    private var controllerMode = false
    private val busy = AtomicBoolean(false)

    /**
     * A session event, handled as a tick rather than a rebuild.
     *
     * THIS USED TO REBUILD THE WHOLE PAGE. The tracker publishes twenty frames a second and every
     * one of them notified this listener, so the page tore itself down and built a fresh skeleton
     * twenty times a second while the controller thread went on drawing into the view it had
     * captured at start: a headset in controller mode showed "Waiting for a body" forever. The
     * ticker already notices a change of role, which is the only thing here that needs a rebuild.
     */
    private val onMeshChanged: () -> Unit = {
        handler.post { tick() }
    }

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 160L)
        }
    }

    init {
        setBackgroundColor(BACKGROUND)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(18), dp(18), dp(18))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        BodyMesh.install()
        LocalDeviceName.value = trustedLocalName()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BodyMesh.addListener(onMeshChanged)
        handler.post(ticker)
        rebuild()
    }

    override fun onDetachedFromWindow() {
        BodyMesh.removeListener(onMeshChanged)
        handler.removeCallbacks(ticker)
        stopCamera()
        stopControllerTracking()
        super.onDetachedFromWindow()
    }

    private fun trustedLocalName(): String =
        runCatching { TrustedDevices.all().firstOrNull { it.fingerprint == TrustedDevices.localFingerprint() }?.name }
            .getOrNull()
            ?: "Prism device"

    // ── State and layout ────────────────────────────────────────────────────

    private fun tick() {
        val role = BodyMesh.role
        if (role != shownRole || controllerMode != shownControllerMode) {
            rebuild()
            return
        }
        // PRESENCE IS NOT A SESSION EVENT. Nothing notifies this page when a trusted device joins or
        // leaves the mesh, so a list built while a device was asleep kept saying away for it after
        // it arrived. Once a second is enough, and it only reads the peer table.
        if (role == BodyRole.NONE) {
            val now = System.currentTimeMillis()
            if (now - lastPresenceCheck > 1_000L) {
                lastPresenceCheck = now
                if (presenceKey() != shownPresence) {
                    rebuild()
                    return
                }
            }
        }
        val status = statusLine ?: return
        status.text = when (role) {
            BodyRole.TRACKER -> trackerStatus()
            BodyRole.VIEWER -> BodyMesh.describe() + " · " + BodySuitBridge.describe()
            else -> BodyMesh.describe()
        }
        if (role == BodyRole.VIEWER) {
            val frame = BodyMesh.lastFrame
            if (frame != null && frame !== viewer?.frame) {
                viewer?.frame = frame
                viewer?.invalidate()
            }
        }
        // A permission is granted from a system dialog outside this view, so the camera is started
        // when the tick notices it rather than from a callback this page never receives.
        if (role == BodyRole.TRACKER && !controllerMode && camera == null && hasCamera()) {
            startCamera()
        }
    }

    private fun rebuild() {
        val role = BodyMesh.role
        shownRole = role
        shownControllerMode = controllerMode
        shownPresence = presenceKey()
        if (role != BodyRole.TRACKER || controllerMode) stopCamera()
        if (role != BodyRole.TRACKER || !controllerMode) stopControllerTracking()
        root.removeAllViews()
        overlay = null
        viewer = null

        root.addView(header(role))
        when (role) {
            BodyRole.NONE -> buildList()
            BodyRole.REQUESTING -> buildWaiting()
            BodyRole.TRACKER -> if (controllerMode) buildControllerTracker() else buildCameraTracker()
            BodyRole.VIEWER -> buildViewer()
        }
    }

    /** What the list currently says about each device, so a change in it can rebuild the page. */
    private fun presenceKey(): String {
        val nodes = MeshTransport.nodes()
        return TrustedDevices.all().filter { it.confirmed }
            .joinToString("|") { it.fingerprint + ":" + (BodyMesh.liveAddress(it, nodes) != null) }
    }

    private fun header(role: BodyRole): View {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(
            text("Body tracker", 26f, Color.WHITE, bold = true),
        )
        val onMesh = MeshTransport.isOnMesh()
        val mesh = if (onMesh) {
            "Mesh online · " + MeshTransport.peerCount() + " peer(s)"
        } else {
            "No meshnet"
        }
        column.addView(text(mesh, 12f, if (onMesh) ACCENT else MUTED))
        column.addView(
            text(
                when (role) {
                    BodyRole.NONE -> "Pick a trusted device to track for you, or to track."
                    BodyRole.REQUESTING -> "Request sent."
                    BodyRole.TRACKER -> "This device is the tracker."
                    BodyRole.VIEWER -> "Receiving a tracked body."
                },
                12f,
                MUTED,
            ).apply { setPadding(0, dp(4), 0, dp(10)) },
        )
        statusLine = text(BodyMesh.describe(), 12f, ACCENT).also { column.addView(it) }
        return column
    }

    private fun buildList() {
        if (!MeshTransport.isOnMesh()) {
            root.addView(
                card(
                    "Join a meshnet first",
                    "Body tracking travels over the Prism meshnet. This device can be the one serving " +
                        "it, a client of one, a relay, or simply a peer that is connected. Any of them " +
                        "counts, as long as it is engaged with a mesh.",
                ),
            )
            root.addView(primaryButton("Check again") { rebuild() })
            // The controller route needs no mesh when the body is only for this device.
            if (BodyHardware.vrAvailable) addControllerTracking()
            return
        }

        val devices = TrustedDevices.all().filter { it.confirmed }
        if (devices.isEmpty()) {
            root.addView(
                card(
                    "No trusted devices",
                    "Pair a phone, headset or computer in Trusted devices, then come back. Only a " +
                        "trusted device may ask for, or receive, a body.",
                ),
            )
            // A headset with no paired device is still a headset that can track its own wearer.
            if (BodyHardware.vrAvailable) addControllerTracking()
            return
        }

        root.addView(text("TRUSTED DEVICES", 11f, MUTED).apply { setPadding(0, dp(14), 0, dp(6)) })
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        for (trust in devices) {
            // THE DEVICE IS WHERE THE MESH SAYS IT IS, NOT WHERE IT WAS WHEN IT WAS PAIRED.
            // See BodyMesh.liveAddress: the trust row holds the address the device was last seen at,
            // and a phone on DHCP or a laptop that rejoined elsewhere moves underneath it. Asking
            // the peer table first is what the dialer and the calls page do, and it is why calls
            // reach a device this page used to call away.
            val live = BodyMesh.liveAddress(trust)
            val online = live != null
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(CARD, 16f)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                isClickable = true
                setOnClickListener {
                    if (!online) {
                        Toast.makeText(context, "That device is not answering on the mesh.", Toast.LENGTH_SHORT).show()
                    } else {
                        BodyMesh.ask(trust)?.let { reason ->
                            Toast.makeText(context, reason, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            names.addView(text(trust.name.ifBlank { trust.fingerprint.take(8) }, 16f, Color.WHITE, bold = true))
            names.addView(
                text(
                    trust.platform.ifBlank { "device" } + " · " +
                        (live ?: trust.lastIp.ifBlank { "no address" }),
                    12f,
                    MUTED,
                ),
            )
            row.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(text(if (online) "online" else "away", 12f, if (online) ACCENT else MUTED))
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        if (BodyHardware.vrAvailable) addControllerTracking()
    }

    /**
     * The headset's controller route into body tracking, on the page's own main layout.
     *
     * ON BY A PRESS, NOT BY A REQUEST. This used to arm the mode and then wait for another device to
     * ask, which on a headset by itself was a button that did nothing. Pressing it now starts the
     * body here: the skeleton is drawn on this page and every frame goes to [BodySuitBridge], so an
     * app on the same machine reads the suit without a second device. A trusted device that asks
     * later joins the same session.
     */
    private fun addControllerTracking() {
        root.addView(
            card(
                "Track with VR controllers",
                "Strap the left controller to your left upper calf and the right one to your right, " +
                    "then press the button. The headset's head pose, both controllers and every sensor " +
                    "it reports place your ankles, calves, thighs, hips, both torso segments, upper and " +
                    "lower arms, hands, neck and head, each with its own rotation.",
            ),
        )
        root.addView(
            primaryButton(if (controllerMode) "Controller tracking is on" else "Use VR controllers") {
                if (controllerMode) {
                    Toast.makeText(context, "The controllers are already tracking this body.", Toast.LENGTH_SHORT).show()
                } else if (BodyMesh.startLocalTracking()) {
                    controllerMode = true
                    rebuild()
                } else {
                    Toast.makeText(context, BodyMesh.describe(), Toast.LENGTH_LONG).show()
                }
            },
        )
    }

    private fun buildWaiting() {
        root.addView(card("Waiting", BodyMesh.peerName + " has been asked to start tracking."))
        root.addView(primaryButton("Cancel") { BodyMesh.stop() })
    }

    private fun buildCameraTracker() {
        // Started with the layout rather than the first frame: the download races nothing this way,
        // and the geometric fallback covers the seconds it takes.
        BodyPoseNet.ensureAvailable()
        val preview = CameraOverlay(context)
        preview.onPick = { person ->
            currentPerson = person
            BodyMesh.focus(person)
            lastSolved = null
            preview.focusId = person
            preview.invalidate()
        }
        overlay = preview
        root.addView(
            preview,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        if (!hasCamera()) {
            root.addView(primaryButton("Allow the camera") { requestCamera() })
        }
        root.addView(
            text(
                "Squares mark the head, torso, hips, arms, hands, thighs, calves and ankles. " +
                    "Tap a part to follow only that person.",
                11f,
                MUTED,
            ).apply { setPadding(0, dp(6), 0, dp(6)) },
        )
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(
            primaryButton("Switch camera") { camera?.flip() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        row.addView(
            ghostButton("Stop") { BodyMesh.stop() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        root.addView(row)
        if (hasCamera()) startCamera()
    }

    private fun buildControllerTracker() {
        val skeleton = SkeletonView(context).apply {
            showFloor = true
            caption = "Strapping mode: both controllers on the upper calves"
        }
        root.addView(skeleton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        controllerSkeleton = skeleton
        // Started before the text is built so the line can say how many sensors are in use rather
        // than promising every one of them and naming none.
        startControllerTracking()
        val sensors = controllerSensors
        root.addView(
            text(
                "Strap the left controller to the left upper calf and the right one to the right. " +
                    "Hold still for a second. " +
                    (if (sensors != null) sensors.available.size.toString() + " sensors in use." else ""),
                11f,
                MUTED,
            ).apply { setPadding(0, dp(8), 0, dp(8)) },
        )
        if (!BodyHardware.vrAvailable) {
            root.addView(card("No headset poses", "Controller tracking needs the VR build. The camera tracker works here."))
        }
        root.addView(ghostButton("Stop") { BodyMesh.stop() })
    }

    private fun buildViewer() {
        val skeleton = SkeletonView(context).apply {
            caption = "Live from " + BodyMesh.peerName
        }
        viewer = skeleton
        skeleton.frame = BodyMesh.lastFrame
        root.addView(skeleton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(
            text(
                "Offered to any other app that reads a full body suit: SlimeVR on UDP 6969 (a " +
                    "SlimeVR server turns that into SteamVR trackers for any game), VMC on OSC " +
                    "39539, and VRChat OSC trackers on 9000 (turn OSC on in its Action Menu). Any " +
                    "other program can be added in Settings, Other, Suit receivers. " +
                    BodySuitBridge.describe(),
                11f,
                MUTED,
            ).apply { setPadding(0, dp(8), 0, dp(8)) },
        )
        root.addView(ghostButton("Stop") { BodyMesh.stop() })
    }

    // ── Camera ──────────────────────────────────────────────────────────────

    private fun hasCamera(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestCamera() {
        val activity = context as? Activity ?: (context as? android.content.ContextWrapper)?.baseContext as? Activity
        activity?.requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_REQUEST)
            ?: Toast.makeText(context, "Open this page inside Prism to grant the camera.", Toast.LENGTH_LONG).show()
    }

    private fun startCamera() {
        if (camera != null || !hasCamera()) return
        val preview = overlay
        val camera = MeshCamera(context, { 0 }, { jpeg, rotation, front ->
            if (busy.getAndSet(true)) return@MeshCamera
            try {
                val decoded = runCatching { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) }.getOrNull()
                    ?: return@MeshCamera
                val upright = if (rotation == 0) decoded else rotate(decoded, rotation)
                val width = upright.width
                val height = upright.height
                val fov = 62f
                val intrinsics = Intrinsics(
                    fx = (width / 2f) / tan(Math.toRadians(fov / 2.0)).toFloat(),
                    fy = (height / 2f) / tan(Math.toRadians(fov / 2.0)).toFloat(),
                    cx = width / 2f,
                    cy = height / 2f,
                    width = width,
                    height = height,
                )
                // THE NETWORK FIRST, THE SEGMENTER AS THE FALLBACK. The pose net reads one frame and
                // answers where the joints are; the background difference needs motion and a full
                // figure, which is why this page sat on "Looking for a person" in front of somebody
                // standing still. Until the model has downloaded, the old path still runs, and the
                // status line says which one is seeing the body.
                val pose = BodyPoseNet.detect(AndroidImageCodec.fromBitmap(upright))
                val people = if (pose != null) {
                    val squares = BodyPoseNet.parts(pose)
                    listOf(
                        PersonTrack(
                            id = NEURAL_PERSON,
                            box = squares[BodyPart.BODY] ?: BodyBox(0f, 0f, 1f, 1f),
                            parts = squares,
                            score = pose.score,
                            seenAt = System.currentTimeMillis(),
                        ),
                    )
                } else {
                    vision.detect(lumaOf(upright), width, height, currentPerson)
                }
                val solved = when {
                    pose != null -> BodyRig.fromPose(pose.points, intrinsics, personId = NEURAL_PERSON)
                    else -> people.firstOrNull()?.let { BodyRig.fromVision(it, intrinsics) }
                }
                val frame = solved?.let { fresh ->
                    val oriented = if (front) BodyRig.fromFrontCamera(fresh) else fresh
                    BodyRig.smooth(lastSolved, oriented, 0.4f)
                }
                if (frame != null) {
                    lastSolved = frame
                    BodyMesh.publish(frame)
                }
                handler.post {
                    val target = overlay ?: preview
                    target?.bitmap = upright
                    target?.people = people
                    target?.focusId = currentPerson
                    target?.invalidate()
                }
            } finally {
                busy.set(false)
            }
        })
        this.camera = camera
        val started = camera.start(useFront = false)
        if (!started) {
            this.camera = null
            Toast.makeText(context, "No camera could be opened for tracking.", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopCamera() {
        camera?.stop()
        camera = null
    }

    private fun rotate(bitmap: Bitmap, degrees: Int): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return runCatching { Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true) }
            .getOrDefault(bitmap)
    }

    private fun lumaOf(bitmap: Bitmap): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val out = ByteArray(pixels.size)
        for (index in pixels.indices) {
            val colour = pixels[index]
            val red = colour shr 16 and 0xff
            val green = colour shr 8 and 0xff
            val blue = colour and 0xff
            out[index] = ((red * 77 + green * 150 + blue * 29) shr 8).toByte()
        }
        return out
    }

    // ── Controller tracking ─────────────────────────────────────────────────

    private fun startControllerTracking() {
        if (controllerThread != null) return
        val sensors = BodyHardware.Sensors(context).apply { start() }
        controllerSensors = sensors
        val thread = Thread({
            var smooth: BodyFrame? = null
            while (controllerMode && BodyMesh.role == BodyRole.TRACKER && !Thread.currentThread().isInterrupted) {
                val head = BodyHardware.headPose()
                val left = BodyHardware.controllerPose(1)
                val right = BodyHardware.controllerPose(0)
                // The headset pose is the runtime's own fusion and wins. When it is not there,
                // the phone's rotation vector stands in, which is the same attitude from the
                // sensors this page already registered rather than a skeleton with no anchor.
                val anchor = head ?: if (sensors.available.isNotEmpty()) {
                    JointPose(Vec3(0f, 1.65f, 0f), sensors.attitude)
                } else {
                    null
                }
                // The two controllers on the calves also place the hips: the knees are one thigh
                // length below them, so a hip hint keeps the torso from drifting when the head
                // turns far enough that its own up axis is a poor vertical.
                val hipsHint = if (left != null && right != null) {
                    val middle = (left.position + right.position) * 0.5f
                    middle + Vec3.UP * 0.43f
                } else {
                    null
                }
                if (anchor != null || left != null || right != null) {
                    // Every sensor the headset reports goes into the solve next to the three poses:
                    // gravity settles the vertical, the gyroscope leads the turn, the accelerometer
                    // leads the step and the fused rotation vector supplies a heading when the
                    // runtime has no pose of its own. See BodyHardware.motionOf.
                    val solved = BodyRig.fromControllers(
                        anchor, left, right, StrapMode.CALVES,
                        hipsHint = hipsHint,
                        motion = BodyHardware.motionOf(sensors, head),
                    )
                    smooth = BodyRig.smooth(smooth, solved, 0.5f)
                    val frame = smooth
                    if (frame != null) {
                        BodyMesh.publish(frame)
                        handler.post {
                            controllerSkeleton?.let { view ->
                                view.frame = frame
                                view.invalidate()
                            }
                        }
                    }
                }
                runCatching { Thread.sleep(16L) }.onFailure { return@Thread }
            }
        }, "prism-body-controllers").apply { isDaemon = true }
        thread.start()
        controllerThread = thread
    }

    private fun stopControllerTracking() {
        controllerThread?.interrupt()
        controllerThread = null
        controllerSensors?.stop()
        controllerSensors = null
        controllerSkeleton = null
    }

    private fun trackerStatus(): String {
        val base = BodyMesh.describe()
        return if (controllerMode) {
            base + " · " + (controllerSensors?.available?.size ?: 0) + " sensors · " + BodySuitBridge.describe()
        } else {
            base + " · " + BodyPoseNet.status() + " · " + BodySuitBridge.describe()
        }
    }

    // ── Small view helpers ──────────────────────────────────────────────────

    private fun text(value: String, size: Float, colour: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(colour)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

    private fun card(title: String, body: String): View {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, 18f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        column.addView(text(title, 16f, Color.WHITE, bold = true))
        column.addView(text(body, 12f, MUTED).apply { setPadding(0, dp(4), 0, 0) })
        column.setPadding(dp(16), dp(14), dp(16), dp(14))
        return column
    }

    private fun primaryButton(label: String, action: () -> Unit): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 14f
            background = rounded(ACCENT_DARK, 14f)
            setOnClickListener { action() }
        }

    private fun ghostButton(label: String, action: () -> Unit): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 14f
            background = rounded(CARD, 14f)
            setOnClickListener { action() }
        }

    private fun rounded(colour: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radius.toInt()).toFloat()
        setColor(colour)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val BACKGROUND = 0xFF0B0D12.toInt()
        const val CARD = 0xFF171B24.toInt()
        const val ACCENT = 0xFF6FE3C4.toInt()
        const val ACCENT_DARK = 0xFF1E4C43.toInt()
        const val MUTED = 0xFF8A93A6.toInt()
        const val CAMERA_REQUEST = 0x0B0D

        /** The one person a singlepose network reports, so a tap can still name it. */
        const val NEURAL_PERSON = 1
    }
}

/**
 * The camera picture with the part squares over it.
 *
 * The squares are exactly the boxes the solver used, so what the user taps is what the tracker
 * measured rather than a decorative outline. The focused person's whole-body square is drawn in the
 * accent colour and everybody else's in grey.
 */
private class CameraOverlay(context: Context) : View(context) {

    var bitmap: Bitmap? = null
    var people: List<PersonTrack> = emptyList()
    var focusId: Int? = null
    var onPick: ((Int?) -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 10f * resources.displayMetrics.scaledDensity
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val image = bitmap ?: return
        val scale = min(width / image.width.toFloat(), height / image.height.toFloat())
        val drawWidth = image.width * scale
        val drawHeight = image.height * scale
        val dx = (width - drawWidth) * 0.5f
        val dy = (height - drawHeight) * 0.5f
        canvas.drawBitmap(image, null, RectF(dx, dy, dx + drawWidth, dy + drawHeight), picture)

        if (people.isEmpty()) {
            labelPaint.color = Color.WHITE
            canvas.drawText("Looking for a person", dx + 12f, dy + 20f, labelPaint)
            return
        }

        for (person in people) {
            val focused = focusId == null || focusId == person.id
            val body = person.parts[BodyPart.BODY] ?: person.box
            paint.color = if (focusId == person.id) ACCENT else if (focused) 0xFFB9C4D6.toInt() else 0xFF556070.toInt()
            paint.strokeWidth = if (focusId == person.id) 3f else 2f
            canvas.drawRect(boxRect(body, dx, dy, drawWidth, drawHeight), paint)

            for ((part, box) in person.parts) {
                if (part == BodyPart.BODY) continue
                paint.color = partColour(part, focused)
                paint.strokeWidth = 1.6f
                canvas.drawRect(boxRect(box, dx, dy, drawWidth, drawHeight), paint)
                if (focusId == person.id) {
                    labelPaint.color = paint.color
                    canvas.drawText(part.label, dx + box.left * drawWidth + 2f, dy + box.top * drawHeight - 2f, labelPaint)
                }
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_UP) return true
        val image = bitmap ?: return false
        val scale = min(width / image.width.toFloat(), height / image.height.toFloat())
        val drawWidth = image.width * scale
        val drawHeight = image.height * scale
        val dx = (width - drawWidth) * 0.5f
        val dy = (height - drawHeight) * 0.5f
        val u = (event.x - dx) / drawWidth
        val v = (event.y - dy) / drawHeight
        if (u !in 0f..1f || v !in 0f..1f) return true
        val hit = people.firstOrNull { person -> person.parts.values.any { it.contains(u, v) } }
            ?: people.firstOrNull { it.box.contains(u, v) }
        if (hit != null) {
            focusId = hit.id
            onPick?.invoke(hit.id)
            performClick()
            invalidate()
        } else {
            focusId = null
            onPick?.invoke(null)
            invalidate()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun boxRect(box: BodyBox, dx: Float, dy: Float, width: Float, height: Float) = RectF(
        dx + box.left * width,
        dy + box.top * height,
        dx + box.right * width,
        dy + box.bottom * height,
    )

    private fun partColour(part: BodyPart, focused: Boolean): Int {
        if (!focused) return 0xFF556070.toInt()
        return when (part) {
            BodyPart.HEAD -> 0xFFFFD166.toInt()
            BodyPart.UPPER_TORSO, BodyPart.LOWER_TORSO -> 0xFF7BD3FF.toInt()
            BodyPart.HIPS -> 0xFFFF9F68.toInt()
            BodyPart.LEFT_ANKLE, BodyPart.RIGHT_ANKLE -> 0xFFFF6F91.toInt()
            BodyPart.LEFT_CALF, BodyPart.RIGHT_CALF -> 0xFFC77DFF.toInt()
            BodyPart.LEFT_THIGH, BodyPart.RIGHT_THIGH -> 0xFF9BF6A0.toInt()
            BodyPart.LEFT_HAND, BodyPart.RIGHT_HAND -> 0xFFFFFFFF.toInt()
            else -> ACCENT
        }
    }

    private companion object {
        const val ACCENT = 0xFF6FE3C4.toInt()
    }
}

/** A front-on skeleton, used for the controller tracker and for what the other device sends. */
private class SkeletonView(context: Context) : View(context) {

    var frame: BodyFrame? = null
    var caption: String = ""
    var showFloor: Boolean = false

    private val bone = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6FE3C4.toInt()
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }
    private val joint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8A93A6.toInt()
        textSize = 10f * resources.displayMetrics.scaledDensity
    }
    private val floor = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2A3140.toInt()
        strokeWidth = 2f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val solved = frame
        val scale = min(width / 1.6f, height / 2.1f)
        val originX = width * 0.5f
        val originY = height * 0.92f
        if (showFloor) {
            canvas.drawLine(0f, originY, width.toFloat(), originY, floor)
        }
        if (solved == null) {
            canvas.drawText("Waiting for a body", originX - 60f, originY - 80f, label)
            canvas.drawText(caption, 14f, 22f, label)
            return
        }
        fun point(position: Vec3) = Pair(originX + position.x * scale, originY - position.y * scale)
        for (part in BodyJoint.entries) {
            val pose = solved.joints[part] ?: continue
            val parent = part.parent ?: continue
            val parentPose = solved.joints[parent] ?: continue
            val a = point(parentPose.position)
            val b = point(pose.position)
            bone.color = if (part.isLeft) 0xFF7BD3FF.toInt() else if (part.isRight) 0xFFFFB86B.toInt() else 0xFF6FE3C4.toInt()
            canvas.drawLine(a.first, a.second, b.first, b.second, bone)
        }
        for ((_, pose) in solved.joints) {
            val p = point(pose.position)
            canvas.drawCircle(p.first, p.second, 4.5f, joint)
        }
        canvas.drawText(caption + " · " + solved.source.id, 14f, 22f, label)
        val names = solved.joints.keys.sortedBy { it.ordinal }.joinToString(" ") { it.label }
        canvas.drawText(names, 14f, height - 14f, label)
    }
}

/** Paints a skeleton onto a canvas, shared by the desktop and any other drawing surface. */
object BodySkeletonPainter {
    fun project(frame: BodyFrame, width: Float, height: Float, position: Vec3): Pair<Float, Float> {
        val scale = min(width / 1.6f, height / 2.1f)
        return Pair(width * 0.5f + position.x * scale, height * 0.92f - position.y * scale)
    }

    fun path(frame: BodyFrame, width: Float, height: Float): Path = Path().also { path ->
        for (part in BodyJoint.entries) {
            val pose = frame.joints[part] ?: continue
            val parent = part.parent ?: continue
            val parentPose = frame.joints[parent] ?: continue
            val a = project(frame, width, height, parentPose.position)
            val b = project(frame, width, height, pose.position)
            path.moveTo(a.first, a.second)
            path.lineTo(b.first, b.second)
        }
    }
}
