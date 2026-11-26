package com.prism.core

import com.prism.launcher.security.PqCrypto
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Encryption for everything that crosses the mesh's UDP control plane.
 *
 * ## WHAT USED TO BE TRUE
 *
 * Every mesh packet was `"PRISM"` + an opcode + a plaintext payload. Some features sealed their own
 * payloads (the trusted-device opcodes, the SMS relay, RCS), but most did not: social posts, game
 * moves, compute offers, DNS records, call signalling, peer lists. Anyone on the same Wi-Fi -- or
 * anyone who could tap the network in between -- could read them, and anyone could inject them.
 *
 * ## WHAT IS TRUE NOW
 *
 * Both transports ([MeshCore] on the desktop, `PrismMeshService` on Android) pass every outgoing packet
 * through [outbound] and every incoming one through [inbound]. Between two devices that have done the
 * handshake below, a packet goes out as [OP_SEALED]: the real opcode and payload encrypted and
 * authenticated with a key only those two devices hold. Features did not change at all -- they still
 * call sendToPeer with their own opcode and receive it in their own handler.
 *
 * ## THE HANDSHAKE
 *
 * A hybrid of X25519 and Kyber-768 (ML-KEM), three messages, the same shape as Noise's KK pattern with
 * post-quantum KEMs mixed in:
 *
 *  1. HELLO  (A → B): A's static keys, plus a fresh ephemeral X25519 key and a fresh ephemeral Kyber key.
 *  2. REPLY  (B → A): B's static keys, B's ephemeral X25519 key, a Kyber encapsulation to A's ephemeral
 *     key and another to A's static key, and a tag proving B derived the key.
 *  3. FINISH (A → B): a Kyber encapsulation to B's static key, and a tag proving A derived the key.
 *
 * The session key mixes three X25519 results (ephemeral-ephemeral, ephemeral-static, static-ephemeral)
 * and three Kyber secrets. That gives:
 *  - FORWARD SECRECY, classically and post-quantum: the ephemeral-ephemeral X25519 and the Kyber
 *    encapsulation to A's ephemeral key are thrown away after the handshake, so recording traffic now
 *    and stealing a device's keys later -- or building a quantum computer later -- reads nothing.
 *  - MUTUAL AUTHENTICATION, classically and post-quantum: only the holder of each static private key
 *    can compute its half.
 *
 * Every primitive comes from [PqCrypto]. The pattern follows Noise and PQNoise; it has been tested here,
 * NOT independently audited, and that is said in the app as well.
 *
 * ## WHAT STAYS READABLE, AND WHY
 *
 * Presence beacons ([PLAINTEXT_OPCODES]): the heartbeat and discovery packets that let two devices find
 * each other before they share any key. Their contents are what a device advertises to the room anyway
 * -- a name, a port, its WireGuard public key. Everything else is refused in plaintext when [strict] is
 * on, which is the default, so an injected unencrypted packet is dropped rather than obeyed.
 *
 * ## WHAT THIS DOES NOT HIDE
 *
 * That two devices are talking, when, and roughly how much. Hiding that needs padding and cover traffic
 * on every packet, which costs battery on every device all the time; it is a separate setting to build.
 */
object MeshSeal {

    const val OP_HELLO: Byte = 0x70
    const val OP_REPLY: Byte = 0x71
    const val OP_FINISH: Byte = 0x72
    const val OP_SEALED: Byte = 0x73
    const val OP_RESET: Byte = 0x74

    private const val TAG = "PrismMeshSeal"
    private const val VERSION: Byte = 1
    private const val PREFS = "prism_mesh_seal"
    private const val SESSION_MAX_AGE_MS = 60 * 60_000L
    private const val OLD_SESSION_GRACE_MS = 2 * 60_000L
    private const val HANDSHAKE_TIMEOUT_MS = 8_000L
    private const val QUEUE_LIMIT = 64
    private const val QUEUE_MAX_AGE_MS = 10_000L
    private const val REPLAY_WINDOW = 1024
    private const val HELLO_LIMIT_PER_WINDOW = 6
    private const val HELLO_WINDOW_MS = 10_000L
    private const val RESET_MIN_INTERVAL_MS = 3_000L

    /** Opcodes that may travel unencrypted: presence beacons, and the handshake itself. */
    val PLAINTEXT_OPCODES: Set<Byte> = setOf(
        0x01, // heartbeat
        0x0A, // discovery request
        0x0B, // heartbeat response
        OP_HELLO, OP_REPLY, OP_FINISH, OP_RESET,
    )

    /** Raw access to the socket, supplied by whichever transport is calling. */
    fun interface RawSender {
        fun send(ip: String, port: Int, opcode: Byte, body: ByteArray)
    }

    /**
     * Whether an unencrypted feature packet is dropped. On by default; the only reason to turn it off
     * is a mixed mesh with a device still running a build from before this existed.
     */
    @Volatile var strict: () -> Boolean = {
        runCatching { com.prism.launcher.PrismSettings.getMeshSealStrict() }.getOrDefault(true)
    }

    /**
     * Optional at-rest protection for this device's static private keys, installed by a platform that
     * has a hardware keystore (Android). Without it the keys sit in the app's private storage.
     */
    interface KeyWrap {
        fun wrap(plain: ByteArray): ByteArray
        fun unwrap(wrapped: ByteArray): ByteArray?
        val description: String
    }

    @Volatile var keyWrap: KeyWrap? = null

    // ── This device's static keys ──────────────────────────────────────────────

    class StaticKeys internal constructor(val x: PqCrypto.XKeyPair, val kem: PqCrypto.KemKeyPair) {
        val fingerprint: ByteArray = PqCrypto.sha256(x.publicKey, kem.publicKey)
    }

    @Volatile private var statics: StaticKeys? = null

    @Synchronized
    private fun statics(): StaticKeys {
        statics?.let { return it }
        val prefs = PrismPlatform.host.prefs(PREFS)
        val stored = prefs.getString("static", null)
        val loaded = stored?.let { decodeStatics(it) }
        if (loaded != null) {
            statics = loaded
            return loaded
        }
        val made = StaticKeys(PqCrypto.xGenerate(), PqCrypto.kemGenerate())
        prefs.putString("static", encodeStatics(made))
        prefs.flush()
        PrismPlatform.log.info(TAG, "Made this device's mesh encryption keys (X25519 + Kyber-768)")
        statics = made
        return made
    }

    private fun encodeStatics(keys: StaticKeys): String {
        val raw = ByteBuffer.allocate(4 + keys.x.privateKey.size + 4 + keys.x.publicKey.size +
            4 + keys.kem.privateKey.size + 4 + keys.kem.publicKey.size).apply {
            putChunk(keys.x.privateKey); putChunk(keys.x.publicKey)
            putChunk(keys.kem.privateKey); putChunk(keys.kem.publicKey)
        }.array()
        val wrap = keyWrap
        val payload = if (wrap != null) "w:" + b64(wrap.wrap(raw)) else "p:" + b64(raw)
        PqCrypto.wipe(raw)
        return payload
    }

    private fun decodeStatics(text: String): StaticKeys? = runCatching {
        val raw = when {
            text.startsWith("w:") -> keyWrap?.unwrap(unb64(text.substring(2))) ?: return null
            text.startsWith("p:") -> unb64(text.substring(2))
            else -> return null
        }
        val buffer = ByteBuffer.wrap(raw)
        val xPriv = buffer.getChunk(); val xPub = buffer.getChunk()
        val kPriv = buffer.getChunk(); val kPub = buffer.getChunk()
        val keys = StaticKeys(PqCrypto.XKeyPair(xPriv, xPub), PqCrypto.KemKeyPair(kPriv, kPub))
        // A plaintext key found after a keystore arrived is re-saved wrapped.
        if (text.startsWith("p:") && keyWrap != null) {
            PrismPlatform.host.prefs(PREFS).putString("static", encodeStatics(keys))
        }
        keys
    }.getOrNull()

    /** This device's mesh key fingerprint, for showing the user. */
    fun localFingerprint(): String = fingerprintText(statics().fingerprint)

    /** How this device's keys are protected at rest, for the status screen. */
    fun keyProtection(): String = keyWrap?.description ?: "app-private storage"

    // ── Sessions ───────────────────────────────────────────────────────────────

    private class Session(
        val id: Long,
        val sendKey: ByteArray,
        val receiveKey: ByteArray,
        val peerFingerprint: ByteArray,
        val createdAt: Long,
    ) {
        var sendCounter = 0L
        // Sliding replay window: the highest counter seen and a bitmap of the REPLAY_WINDOW below it.
        var highest = -1L
        val window = java.util.BitSet(REPLAY_WINDOW)

        @Synchronized
        fun nextCounter(): Long = sendCounter++

        @Synchronized
        fun accept(counter: Long): Boolean {
            if (counter < 0) return false
            if (counter > highest) {
                val shift = counter - highest
                if (shift >= REPLAY_WINDOW) window.clear() else {
                    // Shift the bitmap: bit i means "highest - i was seen".
                    val copy = window.clone() as java.util.BitSet
                    window.clear()
                    var i = copy.nextSetBit(0)
                    while (i >= 0) {
                        val moved = i + shift.toInt()
                        if (moved < REPLAY_WINDOW) window.set(moved)
                        i = copy.nextSetBit(i + 1)
                    }
                }
                highest = counter
                window.set(0)
                return true
            }
            val offset = highest - counter
            if (offset >= REPLAY_WINDOW) return false
            if (window.get(offset.toInt())) return false
            window.set(offset.toInt())
            return true
        }
    }

    /** What an initiator remembers between sending HELLO and receiving REPLY. */
    private class Pending(
        val localId: Int,
        val ephemeralX: PqCrypto.XKeyPair,
        val ephemeralKem: PqCrypto.KemKeyPair,
        val hello: ByteArray,
        val startedAt: Long,
    )

    /** What a responder remembers between sending REPLY and receiving FINISH. */
    private class Responding(
        val initiatorId: Int,
        val localId: Int,
        val chainKey: ByteArray,
        val transcript: ByteArray,
        val peerStaticKem: ByteArray,
        val peerFingerprint: ByteArray,
        val startedAt: Long,
    )

    private class Queued(val opcode: Byte, val payload: ByteArray, val port: Int, val at: Long)

    private val default = Endpoint { statics() }

    /** A self-contained endpoint with fresh in-memory keys, for tests. */
    fun endpointForTest(): Endpoint = StaticKeys(PqCrypto.xGenerate(), PqCrypto.kemGenerate()).let { k -> Endpoint { k } }

    val sealedSent: Long get() = default.sealedSent
    val sealedReceived: Long get() = default.sealedReceived
    val droppedPlaintext: Long get() = default.droppedPlaintext
    val droppedForged: Long get() = default.droppedForged
    val droppedReplays: Long get() = default.droppedReplays

    fun outbound(ip: String, port: Int, opcode: Byte, payload: ByteArray, raw: RawSender) = default.outbound(ip, port, opcode, payload, raw)
    fun inbound(ip: String, port: Int, opcode: Byte, body: ByteArray, raw: RawSender): Pair<Byte, ByteArray>? = default.inbound(ip, port, opcode, body, raw)
    fun peerFingerprint(ip: String): String? = default.peerFingerprint(ip)
    fun isSecured(ip: String): Boolean = default.isSecured(ip)
    fun securedPeerCount(): Int = default.securedPeerCount()
    fun reset() = default.reset()

    // ── Endpoint ───────────────────────────────────────────────────────────────

    /**
     * The session state of one device. Production uses exactly one ([default], keyed by this
     * device's stored keys); tests make two and connect them to each other.
     */
    class Endpoint internal constructor(private val keys: () -> StaticKeys) {


        @Volatile var sealedSent = 0L; private set
        @Volatile var sealedReceived = 0L; private set
        @Volatile var droppedPlaintext = 0L; private set
        @Volatile var droppedForged = 0L; private set
        @Volatile var droppedReplays = 0L; private set

        private val sessions = ConcurrentHashMap<String, Session>()          // by peer ip: the current one
        private val previous = ConcurrentHashMap<String, Session>()          // by peer ip: still accepted briefly
        private val pending = ConcurrentHashMap<String, Pending>()
        private val responding = ConcurrentHashMap<String, Responding>()
        private val queues = ConcurrentHashMap<String, ArrayDeque<Queued>>()
        private val helloTimes = ConcurrentHashMap<String, ArrayDeque<Long>>()
        private val lastReset = ConcurrentHashMap<String, Long>()
        private val fingerprints = ConcurrentHashMap<String, String>()        // by peer ip

        /** The peer's verified mesh key fingerprint, once a session exists. */
        fun peerFingerprint(ip: String): String? = fingerprints[normalise(ip)]

        /** Whether packets to this peer are currently encrypted. */
        fun isSecured(ip: String): Boolean = sessions[normalise(ip)] != null

        fun securedPeerCount(): Int = sessions.size

        /** Forgets every session -- for leaving the mesh, and for tests. */
        fun reset() {
            sessions.clear(); previous.clear(); pending.clear(); responding.clear(); queues.clear()
            fingerprints.clear(); helloTimes.clear(); lastReset.clear()
        }

        // ── Outbound ───────────────────────────────────────────────────────────────

        /**
         * Sends one packet, encrypted if it needs to be. Packets for a peer with no session yet are held
         * (up to [QUEUE_LIMIT], for [QUEUE_MAX_AGE_MS]) while the handshake runs, then sent sealed.
         */
        fun outbound(ip: String, port: Int, opcode: Byte, payload: ByteArray, raw: RawSender) {
            val peer = normalise(ip)
            if (opcode in PLAINTEXT_OPCODES) {
                raw.send(peer, port, opcode, payload)
                return
            }
            val now = System.currentTimeMillis()
            val session = sessions[peer]
            if (session != null && now - session.createdAt < SESSION_MAX_AGE_MS) {
                sendSealed(peer, port, session, opcode, payload, raw)
                return
            }
            // No usable session: queue and make sure a handshake is running.
            val queue = queues.getOrPut(peer) { ArrayDeque() }
            synchronized(queue) {
                while (queue.size >= QUEUE_LIMIT) queue.removeFirst()
                queue.addLast(Queued(opcode, payload, port, now))
            }
            if (session != null) {
                // Expired: keep it for incoming stragglers while a new one is agreed.
                previous[peer] = session
                sessions.remove(peer)
            }
            startHandshake(peer, port, raw)
        }

        private fun sendSealed(peer: String, port: Int, session: Session, opcode: Byte, payload: ByteArray, raw: RawSender) {
            val counter = session.nextCounter()
            val header = ByteBuffer.allocate(16).putLong(session.id).putLong(counter).array()
            val inner = ByteArray(1 + payload.size).also { it[0] = opcode; payload.copyInto(it, 1) }
            val sealed = PqCrypto.seal(session.sendKey, nonceFor(counter), inner, aadFor(header))
            raw.send(peer, port, OP_SEALED, header + sealed)
            sealedSent++
        }

        private fun startHandshake(peer: String, port: Int, raw: RawSender) {
            val now = System.currentTimeMillis()
            pending[peer]?.let { if (now - it.startedAt < HANDSHAKE_TIMEOUT_MS) return }
            val keys = keys()
            val localId = java.util.concurrent.ThreadLocalRandom.current().nextInt()
            val ephemeralX = PqCrypto.xGenerate()
            val ephemeralKem = PqCrypto.kemGenerate()
            val hello = ByteBuffer.allocate(1 + 4 + 32 + PqCrypto.KYBER_PUBLIC_LEN + 32 + PqCrypto.KYBER_PUBLIC_LEN).apply {
                put(VERSION); putInt(localId)
                put(keys.x.publicKey); put(keys.kem.publicKey)
                put(ephemeralX.publicKey); put(ephemeralKem.publicKey)
            }.array()
            pending[peer] = Pending(localId, ephemeralX, ephemeralKem, hello, now)
            raw.send(peer, port, OP_HELLO, hello)
        }

        // ── Inbound ────────────────────────────────────────────────────────────────

        /**
         * Handles one received packet. Returns the opcode and payload a feature should see, or null when the
         * packet was handshake traffic, a forgery, a replay, or plaintext that must not be trusted.
         */
        fun inbound(ip: String, port: Int, opcode: Byte, body: ByteArray, raw: RawSender): Pair<Byte, ByteArray>? {
            val peer = normalise(ip)
            return when (opcode) {
                OP_HELLO -> { runCatching { onHello(peer, port, body, raw) }.onFailure { droppedForged++ }; null }
                OP_REPLY -> { runCatching { onReply(peer, port, body, raw) }.onFailure { droppedForged++ }; null }
                OP_FINISH -> { runCatching { onFinish(peer, body, raw) }.onFailure { droppedForged++ }; null }
                OP_RESET -> { onReset(peer, port, body, raw); null }
                OP_SEALED -> openSealed(peer, port, body, raw)
                else -> {
                    if (opcode in PLAINTEXT_OPCODES || !strict()) {
                        opcode to body
                    } else {
                        droppedPlaintext++
                        if (droppedPlaintext == 1L || droppedPlaintext % 100L == 0L) {
                            PrismPlatform.log.warn(
                                TAG,
                                "Dropped an unencrypted 0x${"%02x".format(opcode)} from $peer " +
                                    "($droppedPlaintext so far). A device on an old build, or an injection.",
                            )
                        }
                        // Tell an honest old-session peer to handshake again.
                        if (sessions[peer] == null) startHandshake(peer, port, raw)
                        null
                    }
                }
            }
        }

        private fun openSealed(peer: String, port: Int, body: ByteArray, raw: RawSender): Pair<Byte, ByteArray>? {
            if (body.size < 16 + PqCrypto.TAG_LEN + 1) { droppedForged++; return null }
            val header = body.copyOfRange(0, 16)
            val buffer = ByteBuffer.wrap(header)
            val id = buffer.long
            val counter = buffer.long
            val session = sessions[peer]?.takeIf { it.id == id }
                ?: previous[peer]?.takeIf { it.id == id && System.currentTimeMillis() - it.createdAt < SESSION_MAX_AGE_MS + OLD_SESSION_GRACE_MS }
            if (session == null) {
                // We have no such session -- we restarted, or it expired. Ask for a new handshake.
                val now = System.currentTimeMillis()
                if (now - (lastReset[peer] ?: 0L) > RESET_MIN_INTERVAL_MS) {
                    lastReset[peer] = now
                    raw.send(peer, port, OP_RESET, header.copyOfRange(0, 8))
                }
                return null
            }
            val inner = PqCrypto.open(session.receiveKey, nonceFor(counter), body.copyOfRange(16, body.size), aadFor(header))
            if (inner == null || inner.isEmpty()) { droppedForged++; return null }
            if (!session.accept(counter)) { droppedReplays++; return null }
            sealedReceived++
            return inner[0] to inner.copyOfRange(1, inner.size)
        }

        private fun onReset(peer: String, port: Int, body: ByteArray, raw: RawSender) {
            if (body.size < 8) return
            val id = ByteBuffer.wrap(body).long
            val current = sessions[peer] ?: return
            if (current.id != id) return
            // A reset is unauthenticated, so all it can do is make us handshake again -- rate limited.
            val now = System.currentTimeMillis()
            if (now - (lastReset["in:$peer"] ?: 0L) < RESET_MIN_INTERVAL_MS) return
            lastReset["in:$peer"] = now
            sessions.remove(peer)
            startHandshake(peer, port, raw)
        }

        private fun allowHello(peer: String): Boolean {
            val now = System.currentTimeMillis()
            val times = helloTimes.getOrPut(peer) { ArrayDeque() }
            synchronized(times) {
                while (times.isNotEmpty() && now - times.first() > HELLO_WINDOW_MS) times.removeFirst()
                if (times.size >= HELLO_LIMIT_PER_WINDOW) return false
                times.addLast(now)
                return true
            }
        }

        private fun onHello(peer: String, port: Int, hello: ByteArray, raw: RawSender) {
            if (!allowHello(peer)) return
            val buffer = ByteBuffer.wrap(hello)
            require(buffer.get() == VERSION)
            val initiatorId = buffer.int
            val peerStaticX = ByteArray(32).also { buffer.get(it) }
            val peerStaticKem = ByteArray(PqCrypto.KYBER_PUBLIC_LEN).also { buffer.get(it) }
            val peerEphemeralX = ByteArray(32).also { buffer.get(it) }
            val peerEphemeralKem = ByteArray(PqCrypto.KYBER_PUBLIC_LEN).also { buffer.get(it) }
            val keys = keys()

            // BOTH SIDES STARTED AT ONCE. The one with the lower static key stays the initiator; the other
            // drops its own HELLO and answers this one, so exactly one handshake completes.
            pending[peer]?.let {
                if (compare(keys.x.publicKey, peerStaticX) < 0) return
                pending.remove(peer)
            }

            val ephemeral = PqCrypto.xGenerate()
            val toEphemeral = PqCrypto.kemEncapsulate(peerEphemeralKem)
            val toStatic = PqCrypto.kemEncapsulate(peerStaticKem)
            val localId = java.util.concurrent.ThreadLocalRandom.current().nextInt()

            val replyHead = ByteBuffer.allocate(1 + 4 + 4 + 32 + PqCrypto.KYBER_PUBLIC_LEN + 32 + 2 * PqCrypto.KYBER_CIPHERTEXT_LEN).apply {
                put(VERSION); putInt(initiatorId); putInt(localId)
                put(keys.x.publicKey); put(keys.kem.publicKey); put(ephemeral.publicKey)
                put(toEphemeral.ciphertext); put(toStatic.ciphertext)
            }.array()
            val transcript = PqCrypto.sha256(hello, replyHead)
            val ikm = PqCrypto.xAgree(ephemeral.privateKey, peerEphemeralX) +   // ee: forward secrecy
                PqCrypto.xAgree(ephemeral.privateKey, peerStaticX) +            // es: authenticates the initiator
                PqCrypto.xAgree(keys.x.privateKey, peerEphemeralX) +            // se: authenticates us
                toEphemeral.secret +                                            // post-quantum forward secrecy
                toStatic.secret                                                 // post-quantum, authenticates the initiator
            val chainKey = PqCrypto.hkdf(ikm, transcript, "prism-mesh-seal-v1 chain")
            val confirm = PqCrypto.hmac(PqCrypto.hkdf(chainKey, transcript, "prism-mesh-seal-v1 confirm-responder"), transcript)
            PqCrypto.wipe(ikm, ephemeral.privateKey, toEphemeral.secret, toStatic.secret)

            responding[peer] = Responding(
                initiatorId, localId, chainKey, transcript, peerStaticKem,
                PqCrypto.sha256(peerStaticX, peerStaticKem), System.currentTimeMillis(),
            )
            raw.send(peer, port, OP_REPLY, replyHead + confirm)
        }

        private fun onReply(peer: String, port: Int, reply: ByteArray, raw: RawSender) {
            val state = pending[peer] ?: return
            val headLength = 1 + 4 + 4 + 32 + PqCrypto.KYBER_PUBLIC_LEN + 32 + 2 * PqCrypto.KYBER_CIPHERTEXT_LEN
            require(reply.size == headLength + 32)
            val replyHead = reply.copyOfRange(0, headLength)
            val confirm = reply.copyOfRange(headLength, reply.size)
            val buffer = ByteBuffer.wrap(replyHead)
            require(buffer.get() == VERSION)
            require(buffer.int == state.localId)
            val responderId = buffer.int
            val peerStaticX = ByteArray(32).also { buffer.get(it) }
            val peerStaticKem = ByteArray(PqCrypto.KYBER_PUBLIC_LEN).also { buffer.get(it) }
            val peerEphemeralX = ByteArray(32).also { buffer.get(it) }
            val ctEphemeral = ByteArray(PqCrypto.KYBER_CIPHERTEXT_LEN).also { buffer.get(it) }
            val ctStatic = ByteArray(PqCrypto.KYBER_CIPHERTEXT_LEN).also { buffer.get(it) }
            val keys = keys()

            val transcript = PqCrypto.sha256(state.hello, replyHead)
            val ssEphemeral = PqCrypto.kemDecapsulate(state.ephemeralKem.privateKey, ctEphemeral)
            val ssStatic = PqCrypto.kemDecapsulate(keys.kem.privateKey, ctStatic)
            val ikm = PqCrypto.xAgree(state.ephemeralX.privateKey, peerEphemeralX) +
                PqCrypto.xAgree(keys.x.privateKey, peerEphemeralX) +
                PqCrypto.xAgree(state.ephemeralX.privateKey, peerStaticX) +
                ssEphemeral + ssStatic
            val chainKey = PqCrypto.hkdf(ikm, transcript, "prism-mesh-seal-v1 chain")
            val expected = PqCrypto.hmac(PqCrypto.hkdf(chainKey, transcript, "prism-mesh-seal-v1 confirm-responder"), transcript)
            PqCrypto.wipe(ikm, ssEphemeral, ssStatic)
            if (!PqCrypto.constantTimeEquals(expected, confirm)) {
                droppedForged++
                return
            }

            // Third message: our own post-quantum proof, to the responder's static Kyber key.
            val toResponder = PqCrypto.kemEncapsulate(peerStaticKem)
            val finishHead = ByteBuffer.allocate(1 + 4 + 4 + PqCrypto.KYBER_CIPHERTEXT_LEN).apply {
                put(VERSION); putInt(state.localId); putInt(responderId); put(toResponder.ciphertext)
            }.array()
            val finalTranscript = PqCrypto.sha256(transcript, finishHead)
            val finalKey = PqCrypto.hkdf(chainKey + toResponder.secret, finalTranscript, "prism-mesh-seal-v1 final")
            val confirmInitiator = PqCrypto.hmac(PqCrypto.hkdf(finalKey, finalTranscript, "prism-mesh-seal-v1 confirm-initiator"), finalTranscript)
            PqCrypto.wipe(toResponder.secret, chainKey)

            pending.remove(peer)
            val session = Session(
                id = sessionId(state.localId, responderId),
                sendKey = PqCrypto.hkdf(finalKey, finalTranscript, "prism-mesh-seal-v1 initiator-to-responder"),
                receiveKey = PqCrypto.hkdf(finalKey, finalTranscript, "prism-mesh-seal-v1 responder-to-initiator"),
                peerFingerprint = PqCrypto.sha256(peerStaticX, peerStaticKem),
                createdAt = System.currentTimeMillis(),
            )
            PqCrypto.wipe(finalKey)
            raw.send(peer, port, OP_FINISH, finishHead + confirmInitiator)
            establish(peer, session, raw)
        }

        private fun onFinish(peer: String, finish: ByteArray, raw: RawSender) {
            val state = responding[peer] ?: return
            val headLength = 1 + 4 + 4 + PqCrypto.KYBER_CIPHERTEXT_LEN
            require(finish.size == headLength + 32)
            val finishHead = finish.copyOfRange(0, headLength)
            val confirm = finish.copyOfRange(headLength, finish.size)
            val buffer = ByteBuffer.wrap(finishHead)
            require(buffer.get() == VERSION)
            require(buffer.int == state.initiatorId)
            require(buffer.int == state.localId)
            val ct = ByteArray(PqCrypto.KYBER_CIPHERTEXT_LEN).also { buffer.get(it) }
            val ss = PqCrypto.kemDecapsulate(keys().kem.privateKey, ct)
            val finalTranscript = PqCrypto.sha256(state.transcript, finishHead)
            val finalKey = PqCrypto.hkdf(state.chainKey + ss, finalTranscript, "prism-mesh-seal-v1 final")
            val expected = PqCrypto.hmac(PqCrypto.hkdf(finalKey, finalTranscript, "prism-mesh-seal-v1 confirm-initiator"), finalTranscript)
            PqCrypto.wipe(ss)
            if (!PqCrypto.constantTimeEquals(expected, confirm)) {
                droppedForged++
                return
            }
            responding.remove(peer)
            PqCrypto.wipe(state.chainKey)
            val session = Session(
                id = sessionId(state.initiatorId, state.localId),
                sendKey = PqCrypto.hkdf(finalKey, finalTranscript, "prism-mesh-seal-v1 responder-to-initiator"),
                receiveKey = PqCrypto.hkdf(finalKey, finalTranscript, "prism-mesh-seal-v1 initiator-to-responder"),
                peerFingerprint = state.peerFingerprint,
                createdAt = System.currentTimeMillis(),
            )
            PqCrypto.wipe(finalKey)
            establish(peer, session, raw)
        }

        private fun establish(peer: String, session: Session, raw: RawSender) {
            sessions.put(peer, session)?.let { previous[peer] = it }
            val fingerprint = fingerprintText(session.peerFingerprint)
            val before = fingerprints.put(peer, fingerprint)
            if (before != null && before != fingerprint) {
                PrismPlatform.log.warn(TAG, "The device at $peer now has a different mesh key ($before → $fingerprint).")
            }
            // Flush whatever waited for this session.
            val queue = queues.remove(peer) ?: return
            val now = System.currentTimeMillis()
            val items = synchronized(queue) { queue.toList() }
            items.filter { now - it.at <= QUEUE_MAX_AGE_MS }
                .forEach { sendSealed(peer, it.port, session, it.opcode, it.payload, raw) }
        }

    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private fun sessionId(initiator: Int, responder: Int): Long =
        (initiator.toLong() shl 32) or (responder.toLong() and 0xFFFFFFFFL)

    private fun nonceFor(counter: Long): ByteArray =
        ByteBuffer.allocate(PqCrypto.NONCE_LEN).putInt(0).putLong(counter).array()

    private fun aadFor(header: ByteArray): ByteArray = "PRISM".toByteArray() + byteArrayOf(OP_SEALED) + header

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return 0
    }

    /** Twelve groups of five digits, the form Signal uses, so two people can read them aloud. */
    fun fingerprintText(digest: ByteArray): String {
        val groups = (0 until 6).map { i ->
            val v = ((digest[i * 4].toLong() and 0xFF) shl 24) or ((digest[i * 4 + 1].toLong() and 0xFF) shl 16) or
                ((digest[i * 4 + 2].toLong() and 0xFF) shl 8) or (digest[i * 4 + 3].toLong() and 0xFF)
            "%05d".format(v % 100000)
        }
        return groups.joinToString(" ")
    }

    private fun normalise(ip: String): String = ip.removePrefix("::ffff:")

    private fun ByteBuffer.putChunk(bytes: ByteArray) { putInt(bytes.size); put(bytes) }
    private fun ByteBuffer.getChunk(): ByteArray {
        val n = int
        require(n in 0..8192)
        return ByteArray(n).also { get(it) }
    }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    private fun unb64(text: String): ByteArray = Base64.getDecoder().decode(text)
}
