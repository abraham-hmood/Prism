package com.prism.launcher.body

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.launcher.speech.engines.OrtKit
import java.io.File
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.nio.IntBuffer
import kotlin.math.max

/**
 * The body, found by a pose network rather than by differencing frames.
 *
 * ## Why this replaced the only detector there was
 *
 * [BodyVisionState] subtracts an adapting background and keeps regions with a person's
 * proportions. That needs motion, and it needs a full figure against a still scene, so a person
 * standing still in front of the camera, or a camera pointed at a busy room, produced nothing at
 * all: the page sat on "Looking for a person" with somebody right there. A pose network answers the
 * question the page is actually asking, which is where the joints are, and it answers it from a
 * single frame with no history.
 *
 * ## The model
 *
 * MoveNet singlepose lightning (Apache 2.0), a 192 square input and seventeen COCO keypoints. It is
 * fetched once, on demand, into the platform's data directory. Nothing is bundled: a nine megabyte
 * weight file belongs in a download rather than in an APK that most installs never open this page
 * in, and the geometric fallback keeps the page useful until it arrives.
 *
 * ## The input shape is read, not assumed
 *
 * Exports of the same network differ in layout and element type: NHWC or NCHW, uint8 or float, and
 * a float export may want 0..255 or 0..1. Rather than pin one, the rank, size and type are read
 * from the session and the buffer is built to match. Values are 0..255, which is what every MoveNet
 * export is trained on.
 */
object BodyPoseNet {

    private const val TAG = "PrismBodyPose"

    private const val MODEL_URL =
        "https://huggingface.co/Xenova/movenet-singlepose-lightning/resolve/main/onnx/model.onnx"

    private const val MODEL_NAME = "movenet-singlepose-lightning.onnx"

    /** Anything smaller than this is a truncated transfer or an HTML error page, not weights. */
    private const val MIN_BYTES = 2_000_000L

    /** A keypoint counts as found at this score, for the overlay and for the solver alike. */
    const val VISIBLE_SCORE = 0.2f

    // MoveNet's seventeen, in COCO's order. The solver indexes the same array with these.

    const val NOSE = 0
    const val LEFT_EYE = 1
    const val RIGHT_EYE = 2
    const val LEFT_EAR = 3
    const val RIGHT_EAR = 4
    const val LEFT_SHOULDER = 5
    const val RIGHT_SHOULDER = 6
    const val LEFT_ELBOW = 7
    const val RIGHT_ELBOW = 8
    const val LEFT_WRIST = 9
    const val RIGHT_WRIST = 10
    const val LEFT_HIP = 11
    const val RIGHT_HIP = 12
    const val LEFT_KNEE = 13
    const val RIGHT_KNEE = 14
    const val LEFT_ANKLE = 15
    const val RIGHT_ANKLE = 16

    /** Seventeen keypoints: x and y in 0..1 of the image, then the network's score for each. */
    class Pose(val points: FloatArray, val score: Float) {
        fun x(i: Int): Float = points[i * 3]
        fun y(i: Int): Float = points[i * 3 + 1]
        fun score(i: Int): Float = points[i * 3 + 2]
        fun seen(i: Int): Boolean = score(i) >= VISIBLE_SCORE
    }

    @Volatile
    private var session: OrtSession? = null

    @Volatile
    private var fetching = false

    @Volatile
    private var message = "pose net not installed"

    @Volatile
    var lastDetectMs: Long = 0L
        private set

    @Volatile
    var jointCount: Int = 0
        private set

    /** One line for the page: the network's timing once it runs, otherwise why it does not. */
    fun status(): String {
        val net = session ?: return message
        return "pose net · " + lastDetectMs + " ms · " + jointCount + " joints"
    }

    /** Where the weights live. One file per platform, beside everything else the app keeps. */
    fun modelFile(): File = File(File(PrismPlatform.host.dataDir(), "body"), MODEL_NAME)

    /**
     * Fetches the model in the background, once.
     *
     * Called when the camera layout is built rather than when the first frame arrives: a download
     * started from the frame path would race the frames, and the page can use the geometric
     * fallback for the seconds it takes.
     */
    fun ensureAvailable() {
        if (session != null || fetching) return
        val file = modelFile()
        if (file.isFile && file.length() > MIN_BYTES) {
            message = "pose net ready"
            return
        }
        fetching = true
        Thread({
            val reason = ensureModel()
            message = reason ?: "pose net ready"
            fetching = false
        }, "prism-body-pose-fetch").apply { isDaemon = true }.start()
    }

    /** Fetches the model once, synchronously. Null on success, else why not. */
    fun ensureModel(): String? {
        val file = modelFile()
        if (file.isFile && file.length() > MIN_BYTES) return null
        file.parentFile?.mkdirs()
        message = "pose net downloading"
        val part = File(file.path + ".part")
        return runCatching {
            var url = MODEL_URL
            var connection: HttpURLConnection
            var hops = 0
            while (true) {
                connection = (com.prism.core.Urls.of(url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 120_000
                    setRequestProperty("User-Agent", "Prism")
                }
                if (connection.responseCode in 300..399 && hops++ < 8) {
                    url = com.prism.core.Urls.resolve(url, connection.getHeaderField("Location")).toString()
                    continue
                }
                break
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                return "pose net unavailable: HTTP ${connection.responseCode}"
            }
            connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            if (part.length() < MIN_BYTES) {
                part.delete()
                return "pose net unavailable: the model arrived incomplete"
            }
            file.delete()
            part.renameTo(file)
            null
        }.getOrElse { "pose net unavailable: ${it.message}" }
    }

    /**
     * Runs one frame. Null when the model is not there yet, or when it saw no body in this frame.
     *
     * The session is opened on first use and kept: opening it is a few hundred milliseconds of
     * graph loading, and doing that per frame would cost more than the inference.
     */
    fun detect(image: PrismImage): Pose? {
        val file = modelFile()
        if (!file.isFile || file.length() < MIN_BYTES) return null
        val net = session ?: open(file) ?: return null
        val info = OrtKit.tensorInfo(net, net.inputNames.first()) ?: return null
        val shape = info.shape
        if (shape.size != 4) return null
        val channelsFirst = shape[1].toInt() in 1..4 && shape[3].toInt() > 4
        val side = (if (channelsFirst) shape[2] else shape[1]).toInt()
        if (side <= 0) return null

        val started = System.nanoTime()
        // Letterboxed into the square with black around the short side, which is how MoveNet is
        // trained: stretching the frame would change the limb proportions the network learned.
        val scale = side.toFloat() / max(image.width, image.height)
        val drawnW = (image.width * scale).toInt().coerceIn(1, side)
        val drawnH = (image.height * scale).toInt().coerceIn(1, side)
        val area = side * side
        val offsets = { x: Int, y: Int -> if (channelsFirst) y * side + x else (y * side + x) * 3 }
        val floats = if (info.type == OnnxJavaType.FLOAT) FloatArray(area * 3) else null
        val bytes = if (info.type == OnnxJavaType.UINT8) ByteArray(area * 3) else null
        val ints = if (info.type == OnnxJavaType.INT32) IntArray(area * 3) else null
        for (y in 0 until drawnH) {
            // Nearest neighbour: the input is 192 square, so a filtered tap would cost more than
            // the difference it makes, and the network was trained on resized frames anyway.
            val sourceY = ((y + 0.5f) / scale).toInt().coerceIn(0, image.height - 1)
            for (x in 0 until drawnW) {
                val sourceX = ((x + 0.5f) / scale).toInt().coerceIn(0, image.width - 1)
                val px = image.pixel(sourceX, sourceY)
                val at = offsets(x, y)
                val red = PrismImage.red(px)
                val green = PrismImage.green(px)
                val blue = PrismImage.blue(px)
                val channels = intArrayOf(red, green, blue)
                for (c in 0 until 3) {
                    val index = if (channelsFirst) at + c * area else at + c
                    when {
                        floats != null -> floats[index] = channels[c].toFloat()
                        bytes != null -> bytes[index] = channels[c].toByte()
                        ints != null -> ints[index] = channels[c]
                    }
                }
            }
        }

        val dims = if (channelsFirst) {
            longArrayOf(1, 3, side.toLong(), side.toLong())
        } else {
            longArrayOf(1, side.toLong(), side.toLong(), 3)
        }
        val tensor = when {
            bytes != null -> OnnxTensor.createTensor(
                OrtKit.env, ByteBuffer.wrap(bytes), dims, OnnxJavaType.UINT8,
            )
            ints != null -> OnnxTensor.createTensor(OrtKit.env, IntBuffer.wrap(ints), dims)
            floats != null -> OnnxTensor.createTensor(OrtKit.env, java.nio.FloatBuffer.wrap(floats), dims)
            else -> return null
        }
        val raw = try {
            net.run(mapOf(net.inputNames.first() to tensor)).use { result -> OrtKit.read(result.get(0)) }
        } finally {
            tensor.close()
        }
        if (raw.size < 51) return null

        // The output is y, x, score per joint, normalized to the letterboxed square. Reading from
        // the end means an export that carries extra leading dimensions still decodes.
        val base = raw.size - 51
        val longest = max(image.width, image.height).toFloat()
        val points = FloatArray(51)
        var visible = 0
        var total = 0f
        for (i in 0 until 17) {
            val y = raw[base + i * 3]
            val x = raw[base + i * 3 + 1]
            val score = raw[base + i * 3 + 2]
            // Back out of the square: a point at a fraction of the square is at that fraction of the
            // longest image side, then divided by the image's own extent.
            points[i * 3] = (x * longest / image.width).coerceIn(0f, 1f)
            points[i * 3 + 1] = (y * longest / image.height).coerceIn(0f, 1f)
            points[i * 3 + 2] = score.coerceIn(0f, 1f)
            if (score >= VISIBLE_SCORE) visible++
            total += score.coerceIn(0f, 1f)
        }
        lastDetectMs = (System.nanoTime() - started) / 1_000_000L
        jointCount = visible
        // Half a skeleton is not a body: a network that found a hand at the edge of the frame would
        // otherwise be drawn and published as if somebody were standing there.
        val core = intArrayOf(
            NOSE, LEFT_SHOULDER, RIGHT_SHOULDER, LEFT_HIP, RIGHT_HIP,
            LEFT_KNEE, RIGHT_KNEE, LEFT_ANKLE, RIGHT_ANKLE,
        )
        if (core.count { points[it * 3 + 2] >= VISIBLE_SCORE } < 4) return null
        return Pose(points, total / 17f)
    }

    @Synchronized
    private fun open(file: File): OrtSession? {
        session?.let { return it }
        return runCatching { OrtKit.session(file, 2, lean = true) }
            .onFailure {
                PrismPlatform.log.warn(TAG, "The pose model did not open: " + it.message)
                message = "pose net unavailable: the model did not open"
                // A file that will not open is a broken download; deleting it is what lets the next
                // attempt fetch it again instead of failing here forever.
                runCatching { file.delete() }
            }
            .getOrNull()
            ?.also {
                session = it
                message = "pose net ready"
            }
    }

    /**
     * The overlay's part squares, from the keypoints rather than from a coarse person box.
     *
     * The board draws these and a tap on one focuses that person, so an empty map would take the
     * page's only gesture away even though the skeleton itself was solved.
     */
    fun parts(pose: Pose): Map<BodyPart, BodyBox> {
        fun box(indices: IntArray, pad: Float): BodyBox? {
            val seen = indices.filter { pose.seen(it) }
            if (seen.isEmpty()) return null
            var left = 1f
            var top = 1f
            var right = 0f
            var bottom = 0f
            for (i in seen) {
                left = minOf(left, pose.x(i))
                top = minOf(top, pose.y(i))
                right = maxOf(right, pose.x(i))
                bottom = maxOf(bottom, pose.y(i))
            }
            return BodyBox(
                left = (left - pad).coerceIn(0f, 1f),
                top = (top - pad).coerceIn(0f, 1f),
                right = (right + pad).coerceIn(0f, 1f),
                bottom = (bottom + pad).coerceIn(0f, 1f),
            )
        }

        val out = LinkedHashMap<BodyPart, BodyBox>()
        box(intArrayOf(NOSE, LEFT_EYE, RIGHT_EYE, LEFT_EAR, RIGHT_EAR), 0.03f)?.let { out[BodyPart.HEAD] = it }
        box(intArrayOf(LEFT_SHOULDER, RIGHT_SHOULDER, LEFT_ELBOW, RIGHT_ELBOW), 0.025f)?.let { out[BodyPart.UPPER_TORSO] = it }
        box(intArrayOf(LEFT_SHOULDER, RIGHT_SHOULDER, LEFT_HIP, RIGHT_HIP), 0.025f)?.let { out[BodyPart.LOWER_TORSO] = it }
        box(intArrayOf(LEFT_HIP, RIGHT_HIP), 0.03f)?.let { out[BodyPart.HIPS] = it }
        box(intArrayOf(LEFT_SHOULDER, LEFT_ELBOW), 0.02f)?.let { out[BodyPart.LEFT_UPPER_ARM] = it }
        box(intArrayOf(LEFT_ELBOW, LEFT_WRIST), 0.02f)?.let { out[BodyPart.LEFT_LOWER_ARM] = it }
        box(intArrayOf(LEFT_WRIST), 0.02f)?.let { out[BodyPart.LEFT_HAND] = it }
        box(intArrayOf(RIGHT_SHOULDER, RIGHT_ELBOW), 0.02f)?.let { out[BodyPart.RIGHT_UPPER_ARM] = it }
        box(intArrayOf(RIGHT_ELBOW, RIGHT_WRIST), 0.02f)?.let { out[BodyPart.RIGHT_LOWER_ARM] = it }
        box(intArrayOf(RIGHT_WRIST), 0.02f)?.let { out[BodyPart.RIGHT_HAND] = it }
        box(intArrayOf(LEFT_HIP, LEFT_KNEE), 0.02f)?.let { out[BodyPart.LEFT_THIGH] = it }
        box(intArrayOf(LEFT_KNEE, LEFT_ANKLE), 0.02f)?.let { out[BodyPart.LEFT_CALF] = it }
        box(intArrayOf(LEFT_ANKLE), 0.02f)?.let { out[BodyPart.LEFT_ANKLE] = it }
        box(intArrayOf(RIGHT_HIP, RIGHT_KNEE), 0.02f)?.let { out[BodyPart.RIGHT_THIGH] = it }
        box(intArrayOf(RIGHT_KNEE, RIGHT_ANKLE), 0.02f)?.let { out[BodyPart.RIGHT_CALF] = it }
        box(intArrayOf(RIGHT_ANKLE), 0.02f)?.let { out[BodyPart.RIGHT_ANKLE] = it }
        val body = box(
            intArrayOf(NOSE, LEFT_SHOULDER, RIGHT_SHOULDER, LEFT_HIP, RIGHT_HIP, LEFT_ANKLE, RIGHT_ANKLE),
            0.03f,
        )
        if (body != null) out[BodyPart.BODY] = body
        return out
    }
}
