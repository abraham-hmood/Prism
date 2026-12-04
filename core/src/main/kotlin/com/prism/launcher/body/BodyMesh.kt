package com.prism.launcher.body

import com.prism.core.MeshCore
import com.prism.core.MeshTransport
import com.prism.launcher.trusted.TrustedDevices
import java.util.concurrent.CopyOnWriteArrayList

/** What this device is doing in a body tracking session. */
enum class BodyRole { NONE, REQUESTING, VIEWER, TRACKER }

/**
 * Body tracking over the meshnet.
 *
 * ## The exchange
 *
 * A device that wants tracking sends [OP_REQUEST] to a trusted device. The device that receives it
 * switches to its tracker layout and answers [OP_REPLY]; from then on it streams [OP_FRAME] at
 * [FRAME_HZ]. Either side can end the session with [OP_STOP]. The requester does not have to be a
 * server, a client or a relay: it only has to be on a meshnet, which is what
 * [MeshTransport.isOnMesh] answers.
 *
 * ## The transport is the platform's
 *
 * Everything here goes through [MeshTransport], and nothing here talks to `MeshCore` directly.
 * Android's mesh is `PrismMeshService`, a second implementation of the same wire protocol, so a page
 * that asked `MeshCore` whether a device was a peer, or sent through its socket, was asking a
 * component that never binds one on that platform: every trusted device read as away while calls,
 * which go through the transport, reached the same devices fine.
 *
 * ## Only trusted devices
 *
 * Every opcode checks the sender against [TrustedDevices]. A mesh peer is somebody this device can
 * reach, not somebody it has agreed to share a camera and a skeleton with, and a body frame is
 * exactly the kind of data that must not travel to a stranger who guessed an address.
 *
 * ## Frames are one line
 *
 * [BodyFrame.encode] is compact text, below a kilobyte for a whole skeleton, which keeps it inside
 * one datagram and cheap enough to send twenty times a second. Losing a frame is harmless because
 * the next one replaces it; that is why this rides the mesh's UDP path rather than opening a
 * second TCP service for a stream nobody replays.
 */
object BodyMesh {

    /** "Please start sending me your body tracking." */
    const val OP_REQUEST: Byte = 0x7A

    /** "Yes" or "not now, and why". */
    const val OP_REPLY: Byte = 0x7B

    /** One encoded [BodyFrame]. */
    const val OP_FRAME: Byte = 0x7C

    /** "Stop, this session is over." */
    const val OP_STOP: Byte = 0x7D

    private const val TAG = "PrismBodyMesh"

    /** Twenty a second: faster than a body needs, slower than a datagram flood. */
    private const val FRAME_INTERVAL_MS = 50L

    @Volatile
    var role: BodyRole = BodyRole.NONE
        private set

    /** The other end of the current session. */
    @Volatile
    var peerIp: String? = null
        private set

    @Volatile
    var peerName: String = ""
        private set

    /** Why the last request or frame was refused, empty when nothing went wrong. */
    @Volatile
    var lastError: String = ""
        private set

    @Volatile
    var framesReceived: Long = 0L
        private set

    @Volatile
    var framesSent: Long = 0L
        private set

    /** The last skeleton received, for the viewer page. */
    @Volatile
    var lastFrame: BodyFrame? = null
        private set

    @Volatile
    var lastFrameAt: Long = 0L
        private set

    /** Which person the tracker is following, when the viewer asked for one. */
    @Volatile
    var focusPersonId: Int? = null
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var installed = false

    @Volatile
    private var lastSentAt = 0L

    fun addListener(listener: () -> Unit) {
        if (!listeners.contains(listener)) listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun notifyChanged() {
        listeners.forEach { runCatching { it() } }
    }

    /**
     * Registers the four opcodes with `MeshCore`. Safe to call on every page build.
     *
     * THIS IS THE DESKTOP HALF. On Android the transport is `PrismMeshService`, which owns the
     * socket and its own opcode table and calls [onPacket] from there; registering with `MeshCore`
     * on a phone is harmless because that instance never binds a socket, but it is not what makes
     * the page work there.
     */
    @Synchronized
    fun install() {
        if (installed) return
        MeshCore.register(OP_REQUEST) { ip, payload -> onPacket(ip, OP_REQUEST, payload) }
        MeshCore.register(OP_REPLY) { ip, payload -> onPacket(ip, OP_REPLY, payload) }
        MeshCore.register(OP_FRAME) { ip, payload -> onPacket(ip, OP_FRAME, payload) }
        MeshCore.register(OP_STOP) { ip, payload -> onPacket(ip, OP_STOP, payload) }
        installed = true
    }

    /**
     * One inbound body packet, from whichever transport the platform runs.
     *
     * Public so Android's mesh service can hand its opcodes in: that service dispatches on its own
     * thread and has no way to reach a handler registered with `MeshCore`.
     */
    fun onPacket(ip: String, opcode: Byte, payload: String): Boolean = when (opcode) {
        OP_REQUEST -> {
            onRequest(ip, payload)
            true
        }
        OP_REPLY -> {
            onReply(ip, payload)
            true
        }
        OP_FRAME -> {
            onFrame(ip, payload)
            true
        }
        OP_STOP -> {
            onStop(ip)
            true
        }
        else -> false
    }

    /**
     * Where [device] is answering right now, or null when it is not on the mesh.
     *
     * A TRUST RECORD'S ADDRESS IS A HINT, NOT THE TRUTH. The row is written when the two devices
     * pair, and a phone on DHCP, a laptop that rejoined on another network or a device that came
     * back over the tunnel all move underneath it. The mesh's own peer table is the only thing that
     * knows where a device is now, so it is matched by the recorded address first and by name
     * second, exactly as the dialer and the desktop calls page do.
     *
     * The lease is checked here rather than trusting the table's contents: a peer stays listed until
     * the sweep notices it has gone quiet, and a row that reads online for a device that has closed
     * is worse than one that reads away.
     */
    fun liveAddress(device: TrustedDevices.Trust, nodes: List<MeshTransport.Node>? = null): String? {
        val cutoff = System.currentTimeMillis() - MeshCore.PEER_LEASE_MS
        val live = (nodes ?: MeshTransport.nodes()).filter { it.lastSeen > cutoff }
        val recorded = TrustedDevices.normaliseAddress(device.lastIp)
        val match = live.firstOrNull {
            recorded.isNotEmpty() && TrustedDevices.normaliseAddress(it.address) == recorded
        } ?: live.firstOrNull {
            it.name.isNotBlank() && it.name.equals(device.name, ignoreCase = true)
        } ?: return null
        return match.address.takeIf { it.isNotBlank() }
    }

    /**
     * Asks [device] to start tracking, at the address it is answering on rather than the recorded
     * one. Null when the request went out, or a sentence saying why it did not.
     */
    fun ask(device: TrustedDevices.Trust): String? {
        val address = liveAddress(device)
            ?: return "That device is not answering on the mesh. It usually appears a moment after " +
                "both devices join the same network."
        if (address != device.lastIp) TrustedDevices.noteAddress(device.fingerprint, address)
        return if (request(address)) null else lastError.ifBlank { "The request could not be sent." }
    }

    fun isTrusted(ip: String): Boolean {
        val trust = TrustedDevices.byIp(ip) ?: return false
        return trust.confirmed
    }

    /**
     * Tracks on this device with nobody watching yet.
     *
     * The headset's controller route is useful on its own: controllers strapped to the calves track
     * the wearer's whole body, the page draws it, and every frame goes to [BodySuitBridge], so a game
     * on the same machine reads the body without a second device. A trusted device that asks later
     * joins this same session instead of being refused. False when this device is already showing
     * somebody else's body, with [lastError] saying so.
     */
    fun startLocalTracking(): Boolean {
        install()
        if (role == BodyRole.VIEWER) {
            lastError = "This device is receiving a body. Stop that one first."
            notifyChanged()
            return false
        }
        role = BodyRole.TRACKER
        peerIp = null
        peerName = ""
        lastError = ""
        framesSent = 0
        BodySuitBridge.start()
        notifyChanged()
        return true
    }

    /** Asks [ip] to start tracking. The page switches to its waiting state. */
    fun request(ip: String): Boolean {
        install()
        if (!MeshTransport.isOnMesh()) {
            lastError = "This device is not on a meshnet. Join or serve one first."
            notifyChanged()
            return false
        }
        if (!isTrusted(ip)) {
            lastError = "That device is not trusted. Pair it first."
            notifyChanged()
            return false
        }
        if (role == BodyRole.TRACKER) {
            lastError = "This device is already tracking for " + peerName + "."
            notifyChanged()
            return false
        }
        role = BodyRole.REQUESTING
        peerIp = ip
        peerName = TrustedDevices.byIp(ip)?.name ?: ip
        lastError = ""
        lastFrame = null
        framesReceived = 0
        MeshTransport.sendToPeer(ip, OP_REQUEST, TrustedDevices.localFingerprint())
        notifyChanged()
        return true
    }

    /** Ends the session from either side and tells the other end. */
    fun stop() {
        val target = peerIp
        val wasTracker = role == BodyRole.TRACKER
        if (target != null && (wasTracker || role == BodyRole.VIEWER || role == BodyRole.REQUESTING)) {
            MeshTransport.sendToPeer(target, OP_STOP, "")
        }
        role = BodyRole.NONE
        peerIp = null
        peerName = ""
        lastFrame = null
        lastFrameAt = 0L
        focusPersonId = null
        notifyChanged()
    }

    /**
     * Streams one frame to the requester. Called by the tracker at whatever rate it solves poses;
     * the rate itself is limited here so a faster camera does not become a faster flood.
     */
    fun publish(frame: BodyFrame) {
        if (role != BodyRole.TRACKER) return
        val now = System.currentTimeMillis()
        if (now - lastSentAt < FRAME_INTERVAL_MS) return
        lastSentAt = now
        // A SESSION WITH NOBODY ASKING STILL PRODUCES A BODY. Tracking this device for its own suit
        // is the whole point of the headset's controller mode, so the frame is kept local and fed
        // below rather than dropped for want of a peer.
        peerIp?.let { MeshTransport.sendToPeer(it, OP_FRAME, frame.encode()) }
        framesSent += 1
        // The local suit emulation follows the same frame, so an app next to the tracker sees the
        // body without going through the mesh.
        BodySuitBridge.feed(frame)
        notifyChanged()
    }

    /** Sets which person the tracker follows. Null follows everybody the camera can see. */
    fun focus(personId: Int?) {
        focusPersonId = personId
        notifyChanged()
    }

    private fun onRequest(ip: String, payload: String) {
        // TRUST BY IDENTITY FIRST. The request carries the sender's fingerprint, and [ip] is merely
        // whichever address the datagram arrived from. Deciding on the address alone refused a
        // device that had moved, with both devices' lists looking correct.
        val announced = payload.trim()
        val trust = TrustedDevices.matches(listOf(announced))?.takeIf { it.confirmed }
            ?: TrustedDevices.byIp(ip)?.takeIf { it.confirmed }
        if (trust == null) {
            lastError = "Refused a tracking request from an untrusted device: " + ip
            MeshTransport.sendToPeer(ip, OP_REPLY, "no|That device is not trusted.")
            notifyChanged()
            return
        }
        // The record follows the device. Frames and the stop come from this same address, and they
        // are checked against the trust list, so a moved device would otherwise be refused on its
        // first frame.
        if (TrustedDevices.normaliseAddress(ip) != TrustedDevices.normaliseAddress(trust.lastIp)) {
            TrustedDevices.noteAddress(trust.fingerprint, ip)
        }
        // A LOCAL SESSION ADOPTS THE ASKER. Tracking this device for its own suit has no peer yet,
        // and refusing the first device that asked would have made the two modes exclusive when they
        // are the same session with a viewer attached.
        if (role == BodyRole.TRACKER && peerIp != null && peerIp != ip) {
            MeshTransport.sendToPeer(ip, OP_REPLY, "no|Already tracking for " + peerName + ".")
            return
        }
        // A device that is watching somebody else's body cannot also start streaming its own:
        // one page, one session, and silently dropping the session it is showing would be worse
        // than saying no.
        if (role == BodyRole.VIEWER) {
            MeshTransport.sendToPeer(ip, OP_REPLY, "no|This device is already receiving a body.")
            return
        }
        role = BodyRole.TRACKER
        peerIp = ip
        peerName = trust.name.ifBlank { ip }
        lastError = ""
        framesSent = 0
        MeshTransport.sendToPeer(ip, OP_REPLY, "ok|" + LocalDeviceName.value)
        BodySuitBridge.start()
        notifyChanged()
    }

    private fun onReply(ip: String, payload: String) {
        if (role != BodyRole.REQUESTING && role != BodyRole.VIEWER) return
        if (peerIp != null && peerIp != ip) return
        val accepted = payload.startsWith("ok")
        if (!accepted) {
            lastError = payload.substringAfter('|', "The other device refused.").ifBlank {
                "The other device refused."
            }
            role = BodyRole.NONE
            peerIp = null
            peerName = ""
            notifyChanged()
            return
        }
        role = BodyRole.VIEWER
        peerIp = ip
        peerName = payload.substringAfter('|', TrustedDevices.byIp(ip)?.name ?: ip).ifBlank {
            TrustedDevices.byIp(ip)?.name ?: ip
        }
        lastError = ""
        // The receiving device also presents the body to the apps on it.
        BodySuitBridge.start()
        notifyChanged()
    }

    private fun onFrame(ip: String, payload: String) {
        // An established session is proof enough: the request was already checked against the trust
        // list, and the address is not the identity. A peer that moved mid-session would otherwise
        // lose the session on the frame the move happened on.
        if (ip != peerIp && !isTrusted(ip)) return
        if (peerIp != null && peerIp != ip) return
        val frame = BodyFrame.decode(payload) ?: return
        if (role == BodyRole.NONE || role == BodyRole.REQUESTING) role = BodyRole.VIEWER
        lastFrame = frame
        lastFrameAt = System.currentTimeMillis()
        framesReceived += 1
        BodySuitBridge.feed(frame)
        notifyChanged()
    }

    private fun onStop(ip: String) {
        if (peerIp != null && peerIp != ip) return
        val wasViewer = role == BodyRole.VIEWER || role == BodyRole.REQUESTING
        role = BodyRole.NONE
        peerIp = null
        peerName = ""
        lastFrame = null
        lastFrameAt = 0L
        focusPersonId = null
        if (!wasViewer) BodySuitBridge.stop()
        notifyChanged()
    }

    /** One line for the page's status area. */
    fun describe(): String = when (role) {
        BodyRole.NONE -> lastError.ifBlank { "No tracking session." }
        BodyRole.REQUESTING -> "Waiting for " + peerName + " to start tracking."
        BodyRole.VIEWER -> "Receiving from " + peerName + " · " + framesReceived + " frames"
        BodyRole.TRACKER -> if (peerIp == null) {
            "Tracking on this device · " + framesSent + " frames"
        } else {
            "Tracking for " + peerName + " · " + framesSent + " frames sent"
        }
    }

    /** Whether a frame has arrived recently enough to call the session live. */
    fun viewerIsLive(): Boolean =
        role == BodyRole.VIEWER && System.currentTimeMillis() - lastFrameAt < 3_000L
}

/** The mesh opcodes, exposed for a peer that wants to recognise them without the object. */
object BodyOpcodes {
    val all: Set<Byte> = setOf(BodyMesh.OP_REQUEST, BodyMesh.OP_REPLY, BodyMesh.OP_FRAME, BodyMesh.OP_STOP)
}

/** A tiny indirection so core can name this device without depending on an Android context. */
object LocalDeviceName {
    @Volatile
    var value: String = "Prism device"
}
