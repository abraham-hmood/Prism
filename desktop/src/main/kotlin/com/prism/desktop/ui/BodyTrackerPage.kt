package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.core.MeshTransport
import com.prism.core.PrismImage
import com.prism.launcher.body.BodyBox
import com.prism.launcher.body.BodyFrame
import com.prism.launcher.body.BodyJoint
import com.prism.launcher.body.BodyMesh
import com.prism.launcher.body.BodyPart
import com.prism.launcher.body.BodyPoseNet
import com.prism.launcher.body.BodyRig
import com.prism.launcher.body.BodyRole
import com.prism.launcher.body.BodySuitBridge
import com.prism.launcher.body.BodyVisionState
import com.prism.launcher.body.LocalDeviceName
import com.prism.launcher.body.PersonTrack
import com.prism.launcher.spatial.Intrinsics
import com.prism.launcher.spatial.Vec3
import com.prism.launcher.trusted.TrustedDevices
import kotlinx.coroutines.delay
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.opencv.global.opencv_imgcodecs
import org.bytedeco.opencv.global.opencv_imgproc
import org.bytedeco.opencv.global.opencv_videoio
import org.bytedeco.opencv.opencv_core.Mat
import org.bytedeco.opencv.opencv_core.Size as CvSize
import org.bytedeco.opencv.opencv_videoio.VideoCapture
import javax.swing.SwingUtilities
import kotlin.math.min
import kotlin.math.tan

/** The one person a singlepose network reports, so the page can still name a track. */
private const val NEURAL_PERSON = 1

/**
 * Body tracker on the desktop, matching the phone and the headset.
 *
 * The layout is the same three states: a trusted device list, the tracker's camera view with the
 * part squares over it, and the viewer drawing whatever the other device sends. The camera is the
 * webcam, read through OpenCV exactly as [com.prism.desktop.DesktopCamera] reads it for calls, and
 * the solver is the shared [BodyRig], so a body tracked on a laptop has the same joint set as one
 * tracked on a phone.
 *
 * Tapping a part square focuses that person, and the sender then follows only them, which is what
 * the headset and phone do too. Everything the page receives or measures is also handed to
 * [BodySuitBridge], so a game or a VTuber tool on this computer sees a suit.
 */
@Composable
fun BodyTrackerPage() {
    val colors = LocalPrismColors.current
    var role by remember { mutableStateOf(BodyMesh.role) }
    var status by remember { mutableStateOf(BodyMesh.describe()) }
    var suit by remember { mutableStateOf(BodySuitBridge.describe()) }
    var remote by remember { mutableStateOf<BodyFrame?>(null) }
    var people by remember { mutableStateOf<List<PersonTrack>>(emptyList()) }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var focus by remember { mutableStateOf<Int?>(null) }
    var cameraError by remember { mutableStateOf("") }
    var cameraIndex by remember { mutableStateOf(0) }
    var meshOnline by remember { mutableStateOf(MeshTransport.isOnMesh()) }
    // The peer table, refreshed about once a second. A trusted device joining or leaving the mesh is
    // not a session event, so nothing would otherwise tell this page that its list had gone stale.
    var nodes by remember { mutableStateOf<List<MeshTransport.Node>>(emptyList()) }

    val vision = remember { BodyVisionState() }
    val camera = remember {
        DesktopBodyCamera(
            onFrame = { gray, colours, width, height ->
                val fov = 60f
                val intrinsics = Intrinsics(
                    fx = (width / 2f) / tan(Math.toRadians(fov / 2.0)).toFloat(),
                    fy = (height / 2f) / tan(Math.toRadians(fov / 2.0)).toFloat(),
                    cx = width / 2f,
                    cy = height / 2f,
                    width = width,
                    height = height,
                )
                // THE NETWORK FIRST, the background difference only until its model has downloaded.
                val pose = BodyPoseNet.detect(PrismImage(width, height, colours))
                val tracks = if (pose != null) {
                    val squares = BodyPoseNet.parts(pose)
                    listOf(
                        PersonTrack(
                            NEURAL_PERSON,
                            squares[BodyPart.BODY] ?: BodyBox(0f, 0f, 1f, 1f),
                            squares,
                            pose.score,
                            System.currentTimeMillis(),
                        ),
                    )
                } else {
                    vision.detect(gray, width, height, focus)
                }
                val solved = when {
                    pose != null -> BodyRig.fromPose(pose.points, intrinsics, personId = NEURAL_PERSON)
                    else -> tracks.firstOrNull()?.let { BodyRig.fromVision(it, intrinsics) }
                }
                if (solved != null) BodyMesh.publish(solved)
                SwingUtilities.invokeLater {
                    people = tracks
                }
            },
            onPreview = { image ->
                SwingUtilities.invokeLater { preview = image }
            },
            onError = { reason ->
                SwingUtilities.invokeLater { cameraError = reason }
            },
        )
    }

    LaunchedEffect(Unit) {
        BodyMesh.install()
        BodyPoseNet.ensureAvailable()
        var presenceTick = 0
        LocalDeviceName.value = runCatching {
            TrustedDevices.all().firstOrNull { it.fingerprint == TrustedDevices.localFingerprint() }?.name
        }.getOrNull() ?: "Prism desktop"
        while (true) {
            role = BodyMesh.role
            status = BodyMesh.describe()
            suit = BodySuitBridge.describe()
            remote = BodyMesh.lastFrame
            meshOnline = MeshTransport.isOnMesh()
            // Roughly once a second: the poll is 140 ms, and the peer table does not need to be read
            // seven times a second to keep a list of paired devices honest.
            if (presenceTick++ % 7 == 0) nodes = MeshTransport.nodes()
            delay(140)
        }
    }

    DisposableEffect(role) {
        if (role == BodyRole.TRACKER) {
            camera.start()
        } else {
            camera.stop()
        }
        onDispose { camera.stop() }
    }

    Column(Modifier.fillMaxSize().background(colors.background).padding(colors.pagePadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Body tracker", color = colors.onSurface, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (meshOnline) "Mesh online · " + MeshTransport.peerCount() + " peer(s)" else "No meshnet",
                    color = if (meshOnline) colors.accent else colors.faint,
                    fontSize = 11.sp,
                )
            }
            Text(
                when (role) {
                    BodyRole.NONE -> "Idle"
                    BodyRole.REQUESTING -> "Requesting"
                    BodyRole.TRACKER -> "Tracking"
                    BodyRole.VIEWER -> "Receiving"
                },
                color = colors.muted,
                fontSize = 11.sp,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(status, color = colors.accent, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(12.dp))

        when (role) {
            BodyRole.NONE -> DeviceList(colors, meshOnline, nodes)
            BodyRole.REQUESTING -> Waiting(colors)
            BodyRole.TRACKER -> TrackerView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                colors = colors,
                preview = preview,
                people = people,
                focus = focus,
                cameraError = cameraError,
                onFocus = { id ->
                    focus = id
                    BodyMesh.focus(id)
                },
                onSwitchCamera = { cameraIndex = camera.switch() },
                cameraIndex = cameraIndex,
                status = suit,
            )
            BodyRole.VIEWER -> ViewerView(Modifier.fillMaxWidth().weight(1f), colors, remote)
        }
    }
}

@Composable
private fun DeviceList(colors: PrismColors, meshOnline: Boolean, nodes: List<MeshTransport.Node>) {
    if (!meshOnline) {
        Card(colors) {
            Text("Join a meshnet first", color = colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Body tracking travels over the Prism meshnet. This computer can serve it, be a client, " +
                    "be a relay, or simply be a peer on it. Any of those counts.",
                color = colors.muted,
                fontSize = 12.sp,
            )
        }
        return
    }

    val devices = remember { TrustedDevices.all().filter { it.confirmed } }
    if (devices.isEmpty()) {
        Card(colors) {
            Text("No trusted devices", color = colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Pair a phone, headset or computer on the Trusted devices page, then come back. Only a " +
                    "trusted device may ask for, or receive, a body.",
                color = colors.muted,
                fontSize = 12.sp,
            )
        }
        return
    }

    Text("TRUSTED DEVICES", color = colors.faint, fontSize = 10.sp, letterSpacing = 1.sp)
    Spacer(Modifier.height(6.dp))
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(devices) { trust ->
            // THE LIVE PEER, NOT THE RECORDED ADDRESS: the trust row holds where the device was
            // when the two paired, and a machine on DHCP moves underneath it. See BodyMesh.liveAddress.
            val live = BodyMesh.liveAddress(trust, nodes)
            val online = live != null
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(colors.card, RoundedCornerShape(colors.cardRadius))
                    .border(1.dp, colors.divider, RoundedCornerShape(colors.cardRadius))
                    .clickable(enabled = online) { BodyMesh.ask(trust) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        trust.name.ifBlank { trust.fingerprint.take(8) },
                        color = colors.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        trust.platform.ifBlank { "device" } + " · " +
                            (live ?: trust.lastIp.ifBlank { "no address" }),
                        color = colors.faint,
                        fontSize = 11.sp,
                    )
                }
                Text(if (online) "online" else "away", color = if (online) colors.accent else colors.faint, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun Waiting(colors: PrismColors) {
    Card(colors) {
        Text("Waiting for " + BodyMesh.peerName, color = colors.onSurface, fontSize = 15.sp)
        Spacer(Modifier.height(4.dp))
        Text("That device has been asked to start tracking.", color = colors.muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { BodyMesh.stop() },
            colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceRaised),
        ) { Text("Cancel", color = colors.onSurface) }
    }
}

@Composable
private fun TrackerView(
    modifier: Modifier,
    colors: PrismColors,
    preview: ImageBitmap?,
    people: List<PersonTrack>,
    focus: Int?,
    cameraError: String,
    onFocus: (Int?) -> Unit,
    onSwitchCamera: () -> Unit,
    cameraIndex: Int,
    status: String,
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    Column(modifier) {
    Box(Modifier.fillMaxWidth().weight(1f)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSize = it }
                .pointerInput(people, preview, canvasSize) {
                    detectTapGestures { offset ->
                        val image = preview ?: return@detectTapGestures
                        val geometry = fit(image, canvasSize.width.toFloat(), canvasSize.height.toFloat())
                        val u = (offset.x - geometry.left) / geometry.width.coerceAtLeast(1f)
                        val v = (offset.y - geometry.top) / geometry.height.coerceAtLeast(1f)
                        if (u !in 0f..1f || v !in 0f..1f) return@detectTapGestures
                        val hit = people.firstOrNull { person -> person.parts.values.any { it.contains(u, v) } }
                        onFocus(hit?.id)
                    }
                },
        ) {
            val image = preview ?: return@Canvas
            val geometry = fit(image, size.width, size.height)
            drawImage(
                image = image,
                dstOffset = IntOffset(geometry.left.toInt(), geometry.top.toInt()),
                dstSize = IntSize(geometry.width.toInt(), geometry.height.toInt()),
            )
            for (person in people) {
                val focused = focus == null || focus == person.id
                val body = person.parts[BodyPart.BODY] ?: person.box
                drawRect(
                    color = if (focus == person.id) colors.accent else if (focused) Color(0xFFB9C4D6) else Color(0xFF556070),
                    topLeft = geometry.point(body.left, body.top),
                    size = Size(body.width * geometry.width, body.height * geometry.height),
                    style = Stroke(width = if (focus == person.id) 3f else 2f),
                )
                for ((part, box) in person.parts) {
                    if (part == BodyPart.BODY) continue
                    drawRect(
                        color = if (focused) colours[part.ordinal % colours.size] else Color(0xFF556070),
                        topLeft = geometry.point(box.left, box.top),
                        size = Size(box.width * geometry.width, box.height * geometry.height),
                        style = Stroke(width = 1.5f),
                    )
                }
            }
        }
        if (preview == null) {
            Text(
                cameraError.ifBlank { "Starting the camera" },
                color = colors.faint,
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        "Squares cover the head, torso, hips, arms, hands, thighs, calves and ankles. Tap a part to " +
            "follow only that person. " + status,
        color = colors.faint,
        fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = onSwitchCamera,
            colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceRaised),
        ) { Text("Switch camera " + (cameraIndex + 1), color = colors.onSurface) }
        Button(
            onClick = { BodyMesh.stop() },
            colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceRaised),
        ) { Text("Stop", color = colors.onSurface) }
    }
    }
}

@Composable
private fun ViewerView(modifier: Modifier, colors: PrismColors, frame: BodyFrame?) {
    Column(modifier) {
    Box(
        Modifier
            .fillMaxWidth()
            .weight(1f)
            .background(colors.surface, RoundedCornerShape(colors.cardRadius))
            .border(1.dp, colors.divider, RoundedCornerShape(colors.cardRadius)),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val solved = frame ?: return@Canvas
            val scale = min(size.width / 1.6f, size.height / 2.1f)
            val originX = size.width * 0.5f
            val originY = size.height * 0.94f
            fun point(position: Vec3) = Offset(originX + position.x * scale, originY - position.y * scale)
            for (part in BodyJoint.entries) {
                val pose = solved.joints[part] ?: continue
                val parent = solved.joints[part.parent ?: continue] ?: continue
                drawLine(
                    color = when {
                        part.isLeft -> Color(0xFF7BD3FF)
                        part.isRight -> Color(0xFFFFB86B)
                        else -> colors.accent
                    },
                    start = point(parent.position),
                    end = point(pose.position),
                    strokeWidth = 5f,
                )
            }
            for ((_, pose) in solved.joints) {
                drawCircle(Color.White, radius = 4.5f, center = point(pose.position))
            }
        }
        if (frame == null) {
            Text(
                "Waiting for " + BodyMesh.peerName + " to send a body",
                color = colors.faint,
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        "Presented to any other app that reads a full body suit: SlimeVR on UDP 6969 (a SlimeVR " +
            "server turns that into SteamVR trackers for any game), VMC on OSC 39539, and VRChat " +
            "OSC trackers on 9000 (turn OSC on in its Action Menu). Any other program can be added " +
            "in Settings, Other, Suit receivers. " + BodySuitBridge.describe(),
        color = colors.faint,
        fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = { BodyMesh.stop() },
        colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceRaised),
    ) { Text("Stop", color = colors.onSurface) }
    }
}

@Composable
private fun Card(colors: PrismColors, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.card, RoundedCornerShape(colors.cardRadius))
            .border(1.dp, colors.divider, RoundedCornerShape(colors.cardRadius))
            .padding(16.dp),
    ) { content() }
}

private val colours = listOf(
    Color(0xFFFFD166),
    Color(0xFF7BD3FF),
    Color(0xFFFF9F68),
    Color(0xFFC77DFF),
    Color(0xFF9BF6A0),
    Color(0xFFFF6F91),
)

/** Where the preview bitmap lands inside a canvas: the same numbers the tap handler uses. */
private class Fit(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    fun point(u: Float, v: Float) = Offset(left + u * width, top + v * height)
}

private fun fit(image: ImageBitmap, canvasWidth: Float, canvasHeight: Float): Fit {
    val scale = min(canvasWidth / image.width, canvasHeight / image.height)
    val width = image.width * scale
    val height = image.height * scale
    return Fit((canvasWidth - width) * 0.5f, (canvasHeight - height) * 0.5f, width, height)
}

/**
 * The webcam, at 320 wide, with a grayscale plane for the solver and a small preview for the page.
 *
 * OpenCV rather than a JVM camera API, for the reason DesktopCamera already records: VideoCapture is
 * one call on every desktop platform, and it hands back a matrix that becomes a luma plane without a
 * round trip through a BufferedImage. The preview is encoded from the same matrix, so what the page
 * draws is what the solver measured.
 */
private class DesktopBodyCamera(
    /** Luma for the geometric fallback, packed ARGB for the pose network, and the frame's size. */
    private val onFrame: (ByteArray, IntArray, Int, Int) -> Unit,
    private val onPreview: (ImageBitmap?) -> Unit,
    private val onError: (String) -> Unit,
) {
    @Volatile private var running = false
    private var worker: Thread? = null
    private var index = 0

    fun start() {
        if (running) return
        running = true
        val thread = Thread({ loop() }, "prism-desktop-body-camera").apply { isDaemon = true }
        worker = thread
        thread.start()
    }

    fun stop() {
        running = false
        worker = null
    }

    /** Moves to the next camera that opens, and returns its index. */
    fun switch(): Int {
        stop()
        index = (index + 1) % 4
        start()
        return index
    }

    private fun loop() {
        val windows = System.getProperty("os.name").lowercase().contains("win")
        var opened: VideoCapture? = null
        var failures = 0
        for (attempt in 0 until 4) {
            val candidate = runCatching { index % 4 }.getOrDefault(0)
            val capture = runCatching {
                if (windows) VideoCapture(candidate, opencv_videoio.CAP_DSHOW) else VideoCapture(candidate)
            }.getOrNull()
            if (capture != null && capture.isOpened) {
                index = candidate
                opened = capture
                break
            }
            runCatching { capture?.release() }
            index = (index + 1) % 4
            failures++
            if (failures > 4) break
        }
        val capture = opened
        if (capture == null) {
            onError("No camera could be opened. Check that one is connected and not already in use.")
            running = false
            return
        }
        val frame = Mat()
        val small = Mat()
        val gray = Mat()
        val params = IntPointer(opencv_imgcodecs.IMWRITE_JPEG_QUALITY, 62)
        try {
            while (running && worker === Thread.currentThread()) {
                if (!capture.read(frame) || frame.empty()) {
                    Thread.sleep(40)
                    continue
                }
                val height = (frame.rows() * WIDTH / frame.cols().coerceAtLeast(1)).coerceAtLeast(1)
                opencv_imgproc.resize(frame, small, CvSize(WIDTH, height))
                opencv_imgproc.cvtColor(small, gray, opencv_imgproc.COLOR_BGR2GRAY)
                val bytes = ByteArray(gray.rows() * gray.cols())
                val data: BytePointer = gray.data()
                data.get(bytes)
                // The colour frame as packed ARGB, which is what the pose network's input builder
                // and every other image path in Prism speak.
                val raw = ByteArray(small.cols() * small.rows() * 3)
                val colourData: BytePointer = small.data()
                colourData.get(raw)
                val colours = IntArray(small.cols() * small.rows())
                for (i in colours.indices) {
                    val blue = raw[i * 3].toInt() and 0xFF
                    val green = raw[i * 3 + 1].toInt() and 0xFF
                    val red = raw[i * 3 + 2].toInt() and 0xFF
                    colours[i] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                }
                onFrame(bytes, colours, gray.cols(), gray.rows())
                val jpeg = BytePointer()
                if (opencv_imgcodecs.imencode(".jpg", small, jpeg, params)) {
                    val encoded = ByteArray(jpeg.limit().toInt())
                    jpeg.get(encoded)
                    val image = runCatching {
                        org.jetbrains.skia.Image.makeFromEncoded(encoded).toComposeImageBitmap()
                    }.getOrNull()
                    if (image != null) onPreview(image)
                }
                jpeg.deallocate()
                Thread.sleep(FRAME_INTERVAL_MS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Throwable) {
            onError("The camera failed: " + (error.message ?: error.javaClass.simpleName))
        } finally {
            params.deallocate()
            gray.release()
            small.release()
            frame.release()
            runCatching { capture.release() }
            running = false
        }
    }

    private companion object {
        const val WIDTH = 320
        const val FRAME_INTERVAL_MS = 80L
    }
}
