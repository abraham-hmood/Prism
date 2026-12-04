package com.prism.launcher.body

import com.prism.core.MeshUtils
import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.spatial.Vec3
import kotlin.math.asin
import kotlin.math.atan2
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Presents a tracked body to apps that were never written to know about Prism.
 *
 * ## The trick, stated plainly
 *
 * A game does not read a camera. It reads a full body suit through a protocol some existing tool
 * already speaks, so this emulates the open ones rather than talking to any one app:
 *
 * - **SlimeVR trackers.** The wired protocol a SlimeVR suit speaks to its server on UDP 6969:
 *   heartbeat, handshake, one sensor info packet per tracker, then a rotation packet per tracker
 *   every frame. The server cannot tell one more suit from eleven trackers on a belt: it sees the
 *   handshake, assigns the sensors and publishes SteamVR trackers, and from that moment every
 *   OpenVR and OpenXR game has full body tracking.
 * - **VMC on OSC.** UDP 39539: `/VMC/Ext/Bone/Pos` per bone, `/VMC/Ext/Tra/Pos` per tracker, the
 *   root, `OK` and a timestamp. That is what VSeeFace, Warudo, VirtualMotionCapture, Unity and a
 *   long list of VTuber and mocap tools listen for.
 * - **VRChat's own OSC trackers.** UDP 9000: `/tracking/trackers/N/position` and `/rotation` for
 *   the eight slots VRChat's calibrated full body IK reads plus the head. This is the shortest
 *   path to VRChat: no second program in between, only OSC enabled in its Action Menu.
 *
 * NONE OF THESE BELONGS TO THE APP THAT READS IT. That is the answer to "which apps does this work
 * with": any program that reads a suit through SlimeVR, VMC or OSC trackers, plus any program
 * whose port is named in [PrismSettings.getSuitReceivers]. Nothing here knows a game by name, and
 * adding one would be the wrong shape of change.
 *
 * All three are plain UDP with the encoders in this file, so no library, driver or installed suit
 * is required, and all three start the moment a frame arrives. A Prism app can also read
 * [BodyMesh] data directly; this is only for everything that cannot.
 *
 * ## Where the stream goes
 *
 * Loopback and every broadcast address this machine has, so a receiver on this computer or on the
 * same network needs no configuration at all. The receiver list adds the rest: `host:port`
 * entries, optionally prefixed with `slime://`, `vmc://` or `vrchat://`, for a tool on another
 * port, a SlimeVR server on another machine, or a network that drops broadcast.
 *
 * ## Frames
 *
 * A [BodyFrame] is right handed with +Y up and -Z forward, the frame OpenVR uses, so the SlimeVR
 * rotations go out untouched. Unity, and therefore VMC and VRChat, is left handed and +Z forward,
 * so those two get mirrored positions and reflected rotations. Skipping that step is what makes an
 * emulated suit look backwards to every Unity receiver.
 *
 * ## One caveat worth writing down
 *
 * Emulating a tracker protocol is not the same as installing a SteamVR driver. Games see the body
 * once the receiving tool (a SlimeVR server or a VMC receiver) is running and has accepted the
 * stream; Prism supplies the trackers and the stream, which is the part that normally requires
 * hardware.
 */
object BodySuitBridge {

    const val SLIME_PORT = 6969
    const val VMC_PORT = 39539

    /** VRChat's OSC receive port. Its OSC trackers are read from here. */
    const val VRCHAT_PORT = 9000

    private const val TAG = "PrismBodySuit"
    private const val FIRMWARE = "Prism 1.0"

    /** A locally administered address, so a SlimeVR server can name this device in its list. */
    private val MAC = byteArrayOf(0x02, 0x50, 0x52, 0x49, 0x53, 0x4D)

    /**
     * One tracker a suit would wear: the joint it follows, its VMC bone name, and the SlimeVR
     * body position id, so a SlimeVR server drops it on the right body part without being told.
     */
    private class SuitTracker(val joint: BodyJoint, val name: String, val slimePosition: Int)

    private const val FRAME_INTERVAL_MS = 20L
    private const val HEARTBEAT_INTERVAL_MS = 1_000L
    private const val CONFIG_INTERVAL_MS = 5_000L
    private const val ADDRESS_REFRESH_MS = 15_000L

    /**
     * How often the stored receiver list is checked for edits. The interface scan behind it stays
     * on [ADDRESS_REFRESH_MS]; this is only a preference read, so it is cheap enough to do often
     * and makes a receiver typed into settings take effect within a second instead of a restart.
     */
    private const val RECEIVER_POLL_MS = 1_000L

    /** The sensors this stream claims, in the order a suit wears them. */
    private val TRACKERS: List<SuitTracker> = listOf(
        SuitTracker(BodyJoint.HEAD, "Head", 1),
        SuitTracker(BodyJoint.NECK, "Neck", 2),
        SuitTracker(BodyJoint.UPPER_TORSO, "Chest", 4),
        SuitTracker(BodyJoint.LOWER_TORSO, "Spine", 5),
        SuitTracker(BodyJoint.HIPS, "Hips", 6),
        SuitTracker(BodyJoint.LEFT_UPPER_ARM, "LeftUpperArm", 15),
        SuitTracker(BodyJoint.LEFT_LOWER_ARM, "LeftLowerArm", 13),
        SuitTracker(BodyJoint.LEFT_HAND, "LeftHand", 17),
        SuitTracker(BodyJoint.RIGHT_UPPER_ARM, "RightUpperArm", 16),
        SuitTracker(BodyJoint.RIGHT_LOWER_ARM, "RightLowerArm", 14),
        SuitTracker(BodyJoint.RIGHT_HAND, "RightHand", 18),
        SuitTracker(BodyJoint.LEFT_THIGH, "LeftUpperLeg", 7),
        SuitTracker(BodyJoint.LEFT_CALF, "LeftLowerLeg", 9),
        SuitTracker(BodyJoint.LEFT_ANKLE, "LeftFoot", 11),
        SuitTracker(BodyJoint.RIGHT_THIGH, "RightUpperLeg", 8),
        SuitTracker(BodyJoint.RIGHT_CALF, "RightLowerLeg", 10),
        SuitTracker(BodyJoint.RIGHT_ANKLE, "RightFoot", 12),
    )

    /**
     * VRChat reads eight tracker slots and a head. The slots are fixed to body parts, so the
     * mapping is not a choice: hips, chest, feet, knees and elbows, which are the thigh and upper
     * arm joints here.
     */
    private val VRCHAT_SLOTS: List<SuitTracker> = listOf(
        SuitTracker(BodyJoint.HIPS, "Hips", 6),
        SuitTracker(BodyJoint.UPPER_TORSO, "Chest", 4),
        SuitTracker(BodyJoint.LEFT_ANKLE, "LeftFoot", 11),
        SuitTracker(BodyJoint.RIGHT_ANKLE, "RightFoot", 12),
        SuitTracker(BodyJoint.LEFT_CALF, "LeftLowerLeg", 9),
        SuitTracker(BodyJoint.RIGHT_CALF, "RightLowerLeg", 10),
        SuitTracker(BodyJoint.LEFT_UPPER_ARM, "LeftUpperArm", 15),
        SuitTracker(BodyJoint.RIGHT_UPPER_ARM, "RightUpperArm", 16),
    )

    /** Which of the three emulations a destination speaks. */
    private enum class Protocol { SLIME, VMC, VRCHAT }

    /**
     * One place a stream goes: a protocol, an address and a port.
     *
     * A receiver is all three, not just an address, because the emulations live on different
     * ports. Equality covers all three fields, which is what lets a typed receiver that happens
     * to also be a default collapse into one datagram per tick instead of two.
     */
    private data class Target(val protocol: Protocol, val address: InetAddress, val port: Int)

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var lastError: String = ""
        private set

    /** Whether any SlimeVR server has answered on 6969. */
    @Volatile
    var slimeServerHeard: Boolean = false
        private set

    @Volatile
    var packetsSent: Long = 0L
        private set

    @Volatile
    private var latest: BodyFrame? = null

    @Volatile
    private var lastFrameAt = 0L

    /** How many receivers the user added, for the status line. */
    @Volatile
    private var extraReceivers = 0

    /** Where each emulation sends. Rebuilt whenever the network or the receiver list changes. */
    @Volatile
    private var slimeTargets: List<Target> = emptyList()

    @Volatile
    private var vmcTargets: List<Target> = emptyList()

    @Volatile
    private var vrchatTargets: List<Target> = emptyList()

    /**
     * The broadcast addresses to mirror every datagram to. It is a field, not a call per packet:
     * enumerating interfaces takes hundreds of milliseconds on a machine with virtual adapters,
     * and at fifty frames of seventeen trackers per second that stall is the whole stream.
     */
    @Volatile
    private var broadcasts: List<InetAddress> = emptyList()

    private var scannedAt = 0L
    private var socket: DatagramSocket? = null
    private var worker: Thread? = null
    private var receiver: Thread? = null
    private var addressWorker: Thread? = null
    private var packetNumber = 1L
    private var lastHeartbeatAt = 0L
    private var lastConfigAt = 0L

    private val localhost: InetAddress? = runCatching { InetAddress.getByName("127.0.0.1") }.getOrNull()

    /** Starts the emitters. Idempotent, and cheap when it is already up. */
    @Synchronized
    fun start() {
        if (running) return
        val bound = runCatching { DatagramSocket(0).apply { broadcast = true; soTimeout = 400 } }
            .getOrElse {
                lastError = "No UDP socket for suit emulation: " + (it.message ?: it::class.java.simpleName)
                PrismPlatform.log.warn(TAG, lastError)
                return
            }
        socket = bound
        running = true
        lastError = ""
        // Loopback first, so the first frames reach a tool on this machine. Broadcast addresses
        // need an interface scan, and that arrives from the address loop a moment later rather
        // than stalling whoever called start.
        val loopback = localhost
        val first = if (loopback == null) {
            emptyList()
        } else {
            listOf(
                Target(Protocol.SLIME, loopback, SLIME_PORT),
                Target(Protocol.VMC, loopback, VMC_PORT),
                Target(Protocol.VRCHAT, loopback, VRCHAT_PORT),
            )
        }
        slimeTargets = first.filter { it.protocol == Protocol.SLIME }
        vmcTargets = first.filter { it.protocol == Protocol.VMC }
        vrchatTargets = first.filter { it.protocol == Protocol.VRCHAT }
        worker = thread(name = "body-suit-stream", isDaemon = true) { streamLoop(bound) }
        receiver = thread(name = "body-suit-listen", isDaemon = true) { listenLoop(bound) }
        addressWorker = thread(name = "body-suit-addresses", isDaemon = true) { addressLoop() }
        PrismPlatform.log.info(TAG, "Suit emulation up: SlimeVR UDP $SLIME_PORT, VMC UDP $VMC_PORT")
    }

    @Synchronized
    fun stop() {
        if (!running) return
        runCatching { sendVmcState(false) }
        running = false
        runCatching { socket?.close() }
        socket = null
        worker = null
        receiver = null
        addressWorker = null
        latest = null
        lastFrameAt = 0L
        PrismPlatform.log.info(TAG, "Suit emulation stopped")
    }

    /** Hands the stream a new skeleton. The emitters pick it up on their next tick. */
    fun feed(frame: BodyFrame) {
        latest = frame
        lastFrameAt = System.currentTimeMillis()
        if (!running) start()
    }

    fun describe(): String = when {
        !running -> "Suit emulation idle."
        latest == null -> "Suit emulation up, waiting for a body."
        else -> buildString {
            append(TRACKERS.size)
            append(" trackers to SlimeVR ")
            append(SLIME_PORT)
            append(", VMC ")
            append(VMC_PORT)
            append(" and VRChat OSC ")
            append(VRCHAT_PORT)
            if (extraReceivers > 0) {
                append(", plus ")
                append(extraReceivers)
                append(if (extraReceivers == 1) " receiver you added" else " receivers you added")
            }
            append(" · ")
            append(packetsSent)
            append(" packets")
            if (slimeServerHeard) append(" · a SlimeVR server answered")
        }
    }

    private fun streamLoop(bound: DatagramSocket) {
        while (running) {
            val started = System.currentTimeMillis()
            val frame = latest
            val fresh = frame != null && System.currentTimeMillis() - lastFrameAt < 1_500L
            when {
                fresh -> {
                    sendSlimeRotation(bound, frame)
                    sendVmcPose(bound, frame)
                    sendVrchatPose(bound, frame)
                }
                else -> if (running) sendHeartbeat(bound)
            }
            val elapsed = System.currentTimeMillis() - started
            val wait = if (fresh) FRAME_INTERVAL_MS - elapsed else HEARTBEAT_INTERVAL_MS - elapsed
            runCatching { Thread.sleep(wait.coerceAtLeast(5L)) }.onFailure { return }
        }
    }

    /** Answers the server's ping and notes that something on the other end is listening. */
    private fun listenLoop(bound: DatagramSocket) {
        val buffer = ByteArray(256)
        while (running) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                bound.receive(packet)
            } catch (_: java.net.SocketTimeoutException) {
                continue
            } catch (_: Exception) {
                // A datagram to a port nothing listens on comes back as an ICMP unreachable, which
                // Windows reports as an error on this socket. It says nothing about the stream, so
                // it must not end the listener.
                if (!running) return
                continue
            }
            if (packet.length < 4) continue
            slimeServerHeard = true
            val type = ByteBuffer.wrap(packet.data, 0, 4).order(ByteOrder.BIG_ENDIAN).int
            // The server's ping is a challenge with a packet number: echoing it is the whole answer.
            if (type == 10 && packet.length >= 12) {
                val echo = packet.data.copyOf(packet.length)
                runCatching {
                    bound.send(DatagramPacket(echo, echo.size, packet.address, packet.port))
                }
            }
        }
    }

    private fun slimePacket(type: Int, payload: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(12 + payload.size).order(ByteOrder.BIG_ENDIAN)
        buffer.putInt(type)
        buffer.putLong(packetNumber++)
        buffer.put(payload)
        return buffer.array()
    }

    /**
     * Keeps the destination lists current off the streaming thread.
     *
     * Two clocks, deliberately: the stored receiver list is read every second so an edit lands
     * quickly, while scanning the machine's interfaces stays on the longer one because it is the
     * expensive part and adapters do not come and go between frames.
     */
    private fun addressLoop() {
        var applied = ""
        while (running) {
            val spec = runCatching { PrismSettings.getSuitReceivers() }.getOrDefault("")
            val now = System.currentTimeMillis()
            if (spec != applied || now - scannedAt >= ADDRESS_REFRESH_MS || scannedAt == 0L) {
                applied = spec
                rebuildTargets(spec, now)
            }
            var slept = 0L
            while (running && slept < RECEIVER_POLL_MS) {
                runCatching { Thread.sleep(250L) }.onFailure { return }
                slept += 250L
            }
        }
    }

    private fun rebuildTargets(spec: String, now: Long) {
        if (now - scannedAt >= ADDRESS_REFRESH_MS || scannedAt == 0L) {
            broadcasts = runCatching { MeshUtils.getBroadcastAddresses() }.getOrDefault(emptyList())
            scannedAt = now
        }
        val extras = parseReceivers(spec)
        extraReceivers = extras.size
        val loopback = localhost
        slimeTargets = (defaults(Protocol.SLIME, SLIME_PORT, loopback) +
            extras.filter { it.protocol == Protocol.SLIME }).distinct()
        vmcTargets = (defaults(Protocol.VMC, VMC_PORT, loopback) +
            extras.filter { it.protocol == Protocol.VMC }).distinct()
        vrchatTargets = (defaults(Protocol.VRCHAT, VRCHAT_PORT, loopback) +
            extras.filter { it.protocol == Protocol.VRCHAT }).distinct()
    }

    /**
     * Reads the stored receiver list: one entry per line or comma, `host:port`, optionally
     * prefixed `slime://`, `vmc://` or `vrchat://`. A bare entry is VMC, because that is the
     * protocol the widest range of programs read on a port of their own.
     *
     * A name that does not resolve, a port outside the valid range and a prefix this bridge does
     * not speak are skipped rather than failing the list, so one typo costs one receiver instead
     * of the whole stream. Duplicates are collapsed. IPv6 literals are not parsed here; the
     * defaults already reach this machine and its network without them.
     */
    private fun parseReceivers(spec: String): List<Target> {
        if (spec.isBlank()) return emptyList()
        val found = LinkedHashSet<Target>()
        spec.split('\n', ',', ';').forEach { raw ->
            val entry = raw.trim()
            if (entry.isEmpty()) return@forEach
            val protocol = when {
                entry.startsWith("slime://", ignoreCase = true) -> Protocol.SLIME
                entry.startsWith("vrchat://", ignoreCase = true) -> Protocol.VRCHAT
                else -> Protocol.VMC
            }
            val rest = when {
                entry.startsWith("vmc://", ignoreCase = true) -> entry.substring(6)
                entry.startsWith("slime://", ignoreCase = true) -> entry.substring(8)
                entry.startsWith("vrchat://", ignoreCase = true) -> entry.substring(9)
                else -> entry
            }
            val host = rest.substringBeforeLast(':', rest).trim()
            val port = if (rest.contains(':')) {
                rest.substringAfterLast(':').trim().toIntOrNull() ?: defaultPort(protocol)
            } else {
                defaultPort(protocol)
            }
            if (host.isBlank() || port !in 1..65535) return@forEach
            val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return@forEach
            found += Target(protocol, address, port)
        }
        return found.toList()
    }

    private fun defaultPort(protocol: Protocol): Int = when (protocol) {
        Protocol.SLIME -> SLIME_PORT
        Protocol.VMC -> VMC_PORT
        Protocol.VRCHAT -> VRCHAT_PORT
    }

    /** Loopback and every broadcast address this machine has, on [protocol]'s port. */
    private fun defaults(protocol: Protocol, port: Int, loopback: InetAddress?): List<Target> {
        val list = ArrayList<Target>(broadcasts.size + 1)
        loopback?.let { list += Target(protocol, it, port) }
        broadcasts.forEach { list += Target(protocol, it, port) }
        return list
    }

    /**
     * Sends one encoded message to one protocol's destinations.
     *
     * A destination that refuses the datagram (a broadcast address on a disconnected adapter, a
     * firewall rule) is skipped rather than ending the stream, and only the datagrams that
     * actually went out are counted.
     */
    private fun send(bound: DatagramSocket, bytes: ByteArray, targets: List<Target>) {
        var delivered = 0
        targets.forEach { target ->
            runCatching {
                bound.send(DatagramPacket(bytes, bytes.size, target.address, target.port))
                delivered += 1
            }
        }
        packetsSent += delivered
    }

    private fun sendSlime(bound: DatagramSocket, bytes: ByteArray) = send(bound, bytes, slimeTargets)

    private fun sendVmc(bound: DatagramSocket, bytes: ByteArray) = send(bound, bytes, vmcTargets)

    private fun sendVrchat(bound: DatagramSocket, bytes: ByteArray) = send(bound, bytes, vrchatTargets)

    private fun sendHeartbeat(bound: DatagramSocket) {
        val now = System.currentTimeMillis()
        sendSlime(bound, slimePacket(0, byteArrayOf(0)))
        if (now - lastConfigAt >= CONFIG_INTERVAL_MS) {
            lastConfigAt = now
            // The handshake the server parses field by field: board, IMU and MCU types (unknown
            // is a valid answer), the reserved IMU info block the parser still reads, protocol 19,
            // a length-prefixed nul-terminated firmware string, and the six MAC bytes. Sending
            // only the version is what made older builds look like a version 0 tracker.
            val firmware = FIRMWARE.toByteArray(Charsets.US_ASCII)
            val handshake = ByteBuffer.allocate(12 + 12 + 4 + 1 + firmware.size + 1 + MAC.size)
                .order(ByteOrder.BIG_ENDIAN)
                .apply {
                    putInt(0)
                    putInt(0)
                    putInt(0)
                    putInt(0)
                    putInt(0)
                    putInt(0)
                    putInt(19)
                    put((firmware.size + 1).toByte())
                    put(firmware)
                    put(0.toByte())
                    put(MAC)
                }
                .array()
            sendSlime(bound, slimePacket(3, handshake))
            TRACKERS.forEachIndexed { index, tracker ->
                sendSlime(bound, slimePacket(15, sensorInfo(index, tracker)))
            }
        }
        lastHeartbeatAt = now
    }

    /**
     * Sensor info: id, status, IMU type, config, rest calibration, body position and the kind of
     * data that follows. The body position is what saves the user from assigning seventeen
     * trackers by hand in the SlimeVR server.
     */
    private fun sensorInfo(index: Int, tracker: SuitTracker): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .put(index.toByte())
            .put(1.toByte()) // status: ok
            .put(0.toByte()) // IMU type: unknown
            .putShort(0.toShort()) // sensor config
            .put(1.toByte()) // rest calibration completed
            .put(tracker.slimePosition.toByte())
            .put(0.toByte()) // rotation data
            .array()

    private fun sendSlimeRotation(bound: DatagramSocket, frame: BodyFrame) {
        val now = System.currentTimeMillis()
        if (now - lastHeartbeatAt >= HEARTBEAT_INTERVAL_MS) {
            sendHeartbeat(bound)
        }
        TRACKERS.forEachIndexed { index, tracker ->
            val pose = frame.joints[tracker.joint] ?: return@forEachIndexed
            val payload = ByteBuffer.allocate(1 + 1 + 16 + 1).order(ByteOrder.BIG_ENDIAN)
            payload.put(index.toByte())
            payload.put(1.toByte()) // normal rotation data
            payload.putFloat(pose.rotation.x)
            payload.putFloat(pose.rotation.y)
            payload.putFloat(pose.rotation.z)
            payload.putFloat(pose.rotation.w)
            payload.put(0.toByte()) // calibration accuracy
            sendSlime(bound, slimePacket(17, payload.array()))
        }
        // The older rotation packet has no sensor id field: it always means sensor 0, the head.
        val head = frame.joints[TRACKERS[0].joint] ?: return
        val payload = ByteBuffer.allocate(1 + 16).order(ByteOrder.BIG_ENDIAN)
        payload.put(0.toByte())
        payload.putFloat(head.rotation.x)
        payload.putFloat(head.rotation.y)
        payload.putFloat(head.rotation.z)
        payload.putFloat(head.rotation.w)
        sendSlime(bound, slimePacket(1, payload.array()))
    }

    private fun sendVmcPose(bound: DatagramSocket, frame: BodyFrame) {
        val root = frame.joints[BodyJoint.HIPS]?.position ?: return
        val ok = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(1).array()
        sendVmc(bound, oscMessage("/VMC/Ext/OK", listOf(ok), ",i"))
        val seconds = (frame.stampMs % 100_000L) / 1000f
        sendVmc(bound, oscMessage("/VMC/Ext/T", listOf(float(seconds)), ",f"))
        // The root is sent in world space, so it is not made relative to itself: the arguments are
        // built here rather than reusing the bone form, which is relative to the root.
        val rootRotation = unity(frame.joints[BodyJoint.HIPS]?.rotation ?: Quat.IDENTITY)
        val rootArgs = ArrayList<ByteArray>(8)
        rootArgs += oscString("root")
        rootArgs += float(root.x)
        rootArgs += float(root.y)
        rootArgs += float(-root.z)
        rootArgs += float(rootRotation.x)
        rootArgs += float(rootRotation.y)
        rootArgs += float(rootRotation.z)
        rootArgs += float(rootRotation.w)
        sendVmc(bound, oscMessage("/VMC/Ext/Root/Pos", rootArgs, ",sffffff"))

        for (tracker in TRACKERS) {
            val pose = frame.joints[tracker.joint] ?: continue
            val local = pose.position - root
            val (args, tags) = namedPose(tracker.name, local, pose.rotation)
            sendVmc(bound, oscMessage("/VMC/Ext/Bone/Pos", args, tags))
        }
        // The tracker form of the same data, for receivers that drive props or a rig from
        // trackers rather than from a humanoid's bones. Cheap, and it is what makes those
        // programs see the suit at all.
        for (tracker in TRACKERS) {
            val pose = frame.joints[tracker.joint] ?: continue
            val local = pose.position - root
            val (args, tags) = namedPose(tracker.name, local, pose.rotation)
            sendVmc(bound, oscMessage("/VMC/Ext/Tra/Pos", args, tags))
        }
    }

    /**
     * VRChat's own tracker input: eight fixed slots and an optional head, world space in metres,
     * rotations in degrees. Positions go out relative to the hips because VRChat shifts the whole
     * space until the head lands on the avatar's head, so only the shape of the body matters.
     */
    private fun sendVrchatPose(bound: DatagramSocket, frame: BodyFrame) {
        val hips = frame.joints[BodyJoint.HIPS] ?: return
        VRCHAT_SLOTS.forEachIndexed { index, tracker ->
            val pose = frame.joints[tracker.joint] ?: return@forEachIndexed
            val local = pose.position - hips.position
            val slot = index + 1
            sendVrchat(
                bound,
                oscMessage(
                    "/tracking/trackers/" + slot + "/position",
                    listOf(float(local.x), float(local.y), float(-local.z)),
                    ",fff",
                ),
            )
            val euler = eulerDegrees(unity(pose.rotation))
            sendVrchat(
                bound,
                oscMessage(
                    "/tracking/trackers/" + slot + "/rotation",
                    listOf(float(euler[0]), float(euler[1]), float(euler[2])),
                    ",fff",
                ),
            )
        }
        val head = frame.joints[BodyJoint.HEAD] ?: return
        val headLocal = head.position - hips.position
        sendVrchat(
            bound,
            oscMessage(
                "/tracking/trackers/head/position",
                listOf(float(headLocal.x), float(headLocal.y), float(-headLocal.z)),
                ",fff",
            ),
        )
        val headEuler = eulerDegrees(unity(head.rotation))
        sendVrchat(
            bound,
            oscMessage(
                "/tracking/trackers/head/rotation",
                listOf(float(headEuler[0]), float(headEuler[1]), float(headEuler[2])),
                ",fff",
            ),
        )
    }

    /** A rotation in Unity's left handed space: the same turn, seen from a mirrored Z axis. */
    private fun unity(rotation: Quat): Quat = Quat(-rotation.x, -rotation.y, rotation.z, rotation.w)

    /**
     * Euler angles in degrees, ordered as Unity orders them (Z, then X, then Y), which is the form
     * VRChat's OSC trackers read.
     */
    private fun eulerDegrees(rotation: Quat): FloatArray {
        val sinPitch = (2f * (rotation.w * rotation.y - rotation.z * rotation.x)).coerceIn(-1f, 1f)
        val pitch = asin(sinPitch)
        val yaw = atan2(
            2f * (rotation.w * rotation.z + rotation.x * rotation.y),
            1f - 2f * (rotation.y * rotation.y + rotation.z * rotation.z),
        )
        val roll = atan2(
            2f * (rotation.w * rotation.x + rotation.y * rotation.z),
            1f - 2f * (rotation.x * rotation.x + rotation.y * rotation.y),
        )
        val degrees = 180.0 / Math.PI
        return floatArrayOf((pitch * degrees).toFloat(), (yaw * degrees).toFloat(), (roll * degrees).toFloat())
    }

    private fun sendVmcState(active: Boolean) {
        val bound = socket ?: return
        val value = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(if (active) 1 else 0).array()
        sendVmc(bound, oscMessage("/VMC/Ext/OK", listOf(value), ",i"))
    }

    /** The arguments of a VMC bone or tracker message: a name, a position, then a rotation. */
    private fun namedPose(name: String, position: Vec3, rotation: Quat): Pair<List<ByteArray>, String> {
        val turned = unity(rotation)
        val args = ArrayList<ByteArray>(8)
        args += oscString(name)
        args += float(position.x)
        args += float(position.y)
        args += float(-position.z)
        args += float(turned.x)
        args += float(turned.y)
        args += float(turned.z)
        args += float(turned.w)
        return args to ",sffffff"
    }

    private fun float(value: Float): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putFloat(value).array()

    private fun oscString(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val padded = (bytes.size + 1 + 3) / 4 * 4
        return ByteArray(padded).also { bytes.copyInto(it) }
    }

    private fun oscMessage(address: String, arguments: List<ByteArray>, tags: String): ByteArray {
        val head = oscString(address)
        val tagBytes = oscString(tags)
        val size = head.size + tagBytes.size + arguments.sumOf { it.size }
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
        buffer.put(head)
        buffer.put(tagBytes)
        arguments.forEach { buffer.put(it) }
        return buffer.array()
    }
}
