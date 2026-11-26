package com.prism.launcher.meshchat

import com.prism.core.MeshTransport
import com.prism.core.PrismPlatform
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.PrismSettings
import com.prism.launcher.security.PqCrypto
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * End-to-end encrypted chat between devices on the meshnet.
 *
 * ## TWO LAYERS
 *
 * Every mesh packet is already sealed hop to hop by [com.prism.core.MeshSeal]. MeshChat adds its own
 * layer on top, end to end between two PEOPLE (their [MeshChatIdentity]), so a relay in the middle, a
 * device that later turns hostile, or a stolen mesh key still reads nothing.
 *
 * ## ONE MESSAGE, EXACTLY
 *
 * Each message gets a fresh ephemeral X25519 key and a fresh Kyber-768 encapsulation to the
 * recipient's current signed PREKEY. The message key is HKDF over four secrets:
 *  - ephemeral × recipient prekey (X25519) and the Kyber secret -- confidentiality, classical and
 *    post-quantum, that dies when the prekey is deleted;
 *  - sender identity × recipient identity (X25519) -- proves who sent it, without a signature that
 *    could be shown to a third party (the conversation stays deniable, as Signal's does);
 *  - ephemeral × recipient identity -- binds the message to this recipient.
 * The text is sealed with ChaCha20-Poly1305 under that key, with the header as associated data.
 *
 * ## FORWARD SECRECY
 *
 * Prekeys rotate every [PREKEY_ROTATE_MS] and their private halves are deleted after
 * [PREKEY_DELETE_MS]. After that, a recording of the traffic cannot be decrypted by anyone -- including
 * someone who later learns your recovery phrase and Lyke password. (Your own copy of the history is
 * kept, encrypted at rest under your identity's storage key, so you can still read it.)
 *
 * ## WHAT TO CHECK
 *
 * The first time you talk to someone, compare the safety number with them in person or on a call, and
 * mark them verified. Until then a device on the mesh could in principle have answered in their place.
 */
object MeshChat {

    const val OPCODE_CARD: Byte = 0x77
    const val OPCODE_MSG: Byte = 0x78
    const val OPCODE_ACK: Byte = 0x79

    private const val TAG = "PrismMeshChat"
    private const val PREKEY_ROTATE_MS = 7L * 24 * 60 * 60_000
    private const val PREKEY_DELETE_MS = 21L * 24 * 60 * 60_000
    private const val CARD_INTERVAL_MS = 60_000L
    private const val RESEND_MS = 5_000L
    private const val MAX_TRIES = 24
    private const val MAX_TEXT = 4_000
    private const val MAX_PENDING = 200
    private const val MAX_SEEN = 4_000

    // ── Model ──────────────────────────────────────────────────────────────────

    data class Contact(
        val id: String,
        val name: String,
        val ed: ByteArray,
        val x: ByteArray,
        val kem: ByteArray,
        val prekeyId: String,
        val prekeyX: ByteArray,
        val prekeyKem: ByteArray,
        val lastIp: String,
        val lastSeen: Long,
        val verified: Boolean,
    ) {
        val fingerprint: ByteArray get() = PqCrypto.sha256(ed, x, kem)
        override fun equals(other: Any?): Boolean = other is Contact && other.id == id
        override fun hashCode(): Int = id.hashCode()
    }

    enum class Delivery { SENDING, DELIVERED, FAILED, RECEIVED }

    data class Message(val id: String, val contactId: String, val outgoing: Boolean, val text: String, val at: Long, val delivery: Delivery)

    /** A row on the MeshChat list: a conversation, an active device, or both. */
    data class Row(val contact: Contact?, val deviceName: String, val address: String, val online: Boolean, val lastMessage: Message?)

    private class Prekey(val id: String, val x: PqCrypto.XKeyPair, val kem: PqCrypto.KemKeyPair, val created: Long, val signature: ByteArray)

    private class Outgoing(val message: Message, val payload: String, val ackTag: ByteArray, var tries: Int, var lastTry: Long)

    // ── State ──────────────────────────────────────────────────────────────────

    private val contacts = ConcurrentHashMap<String, Contact>()
    private val messages = ConcurrentHashMap<String, MutableList<Message>>()
    private val prekeys = CopyOnWriteArrayList<Prekey>()
    private val outbox = ConcurrentHashMap<String, Outgoing>()
    private val seen = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val pending = CopyOnWriteArrayList<Pair<String, String>>()   // (peerIp, payload) waiting for unlock or a card
    private val cardAnsweredAt = ConcurrentHashMap<String, Long>()
    @Volatile private var loaded = false
    @Volatile private var lastCard = 0L
    @Volatile private var timer: Thread? = null

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.forEach { runCatching { it() } }

    /** Shown when a message arrives and no MeshChat screen is open. */
    @Volatile var notifyIncoming: (Contact, Message) -> Unit = { contact, message ->
        runCatching { PrismPlatform.notifier.notify("meshchat", contact.id.hashCode(), "MeshChat · ${contact.name}", message.text.take(120)) }
    }

    fun enabled(): Boolean = PrismPlatform.host.prefs("prism_meshchat").getBoolean("enabled", true)

    fun setEnabled(on: Boolean) = PrismPlatform.host.prefs("prism_meshchat").putBoolean("enabled", on)

    fun myName(): String = PrismSettings.getLykeUserName().ifBlank { runCatching { PrismPlatform.host.deviceName() }.getOrDefault("Prism") }

    /** Starts the background loop: card announcements, resends, prekey rotation. Idempotent. */
    @Synchronized
    fun start() {
        if (timer != null) return
        timer = Thread({
            runCatching { MeshChatIdentity.unlock(); ensureLoaded() }
            while (true) {
                runCatching { tick() }.onFailure { PrismPlatform.log.warn(TAG, "tick failed: ${it.message}") }
                try { Thread.sleep(RESEND_MS) } catch (_: InterruptedException) { break }
            }
        }, "meshchat").apply { isDaemon = true; start() }
    }

    // ── Storage ────────────────────────────────────────────────────────────────

    private fun storeFile(): File = File(File(PrismPlatform.host.dataDir(), "meshchat").apply { mkdirs() }, "store.bin")

    @Synchronized
    private fun ensureLoaded(): Boolean {
        val keys = MeshChatIdentity.current() ?: MeshChatIdentity.unlock() ?: return false
        if (loaded) return true
        val file = storeFile()
        if (file.isFile) {
            val plain = PqCrypto.openRandom(keys.storageKey, file.readBytes(), "prism-meshchat-store-v1".toByteArray())
            if (plain == null) {
                // A store sealed by a different identity (new password or phrase). Kept aside, not deleted.
                file.renameTo(File(file.parentFile, "store-${System.currentTimeMillis()}.old"))
                PrismPlatform.log.warn(TAG, "The MeshChat history belongs to a different identity; set aside.")
            } else runCatching { readStore(JSONObject(String(plain))) }
        }
        loaded = true
        rotatePrekeys(keys)
        return true
    }

    private fun readStore(o: JSONObject) {
        val d = Base64.getDecoder()
        o.optJSONArray("contacts")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.getJSONObject(i)
                val contact = Contact(c.getString("id"), c.optString("n"), d.decode(c.getString("ed")), d.decode(c.getString("x")),
                    d.decode(c.getString("k")), c.optString("pid"), d.decode(c.getString("px")), d.decode(c.getString("pk")),
                    c.optString("ip"), c.optLong("seen"), c.optBoolean("ver"))
                contacts[contact.id] = contact
            }
        }
        o.optJSONObject("messages")?.let { m ->
            m.keys().forEach { contactId ->
                val a = m.getJSONArray(contactId)
                messages[contactId] = (0 until a.length()).map { a.getJSONObject(it) }.map {
                    Message(it.getString("id"), contactId, it.optBoolean("out"), it.optString("t"), it.optLong("at"),
                        runCatching { Delivery.valueOf(it.optString("d")) }.getOrDefault(Delivery.RECEIVED))
                }.toMutableList()
            }
        }
        o.optJSONArray("prekeys")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.getJSONObject(i)
                prekeys += Prekey(p.getString("id"), PqCrypto.XKeyPair(d.decode(p.getString("xs")), d.decode(p.getString("xp"))),
                    PqCrypto.KemKeyPair(d.decode(p.getString("ks")), d.decode(p.getString("kp"))), p.getLong("at"), d.decode(p.getString("sig")))
            }
        }
        o.optJSONArray("seen")?.let { a -> for (i in 0 until a.length()) seen += a.getString(i) }
    }

    @Synchronized
    private fun persist() {
        val keys = MeshChatIdentity.current() ?: return
        val e = Base64.getEncoder()
        val o = JSONObject()
        o.put("contacts", JSONArray().apply {
            contacts.values.forEach { c ->
                put(JSONObject().put("id", c.id).put("n", c.name).put("ed", e.encodeToString(c.ed)).put("x", e.encodeToString(c.x))
                    .put("k", e.encodeToString(c.kem)).put("pid", c.prekeyId).put("px", e.encodeToString(c.prekeyX))
                    .put("pk", e.encodeToString(c.prekeyKem)).put("ip", c.lastIp).put("seen", c.lastSeen).put("ver", c.verified))
            }
        })
        o.put("messages", JSONObject().apply {
            messages.forEach { (id, list) ->
                put(id, JSONArray().apply {
                    synchronized(list) { list.takeLast(2_000).forEach { m ->
                        put(JSONObject().put("id", m.id).put("out", m.outgoing).put("t", m.text).put("at", m.at).put("d", m.delivery.name))
                    } }
                })
            }
        })
        o.put("prekeys", JSONArray().apply {
            prekeys.forEach { p ->
                put(JSONObject().put("id", p.id).put("xs", e.encodeToString(p.x.privateKey)).put("xp", e.encodeToString(p.x.publicKey))
                    .put("ks", e.encodeToString(p.kem.privateKey)).put("kp", e.encodeToString(p.kem.publicKey)).put("at", p.created)
                    .put("sig", e.encodeToString(p.signature)))
            }
        })
        o.put("seen", JSONArray(synchronized(seen) { seen.toList().takeLast(MAX_SEEN) }))
        val sealed = PqCrypto.sealRandom(keys.storageKey, o.toString().toByteArray(), "prism-meshchat-store-v1".toByteArray())
        val file = storeFile()
        val temp = File(file.parentFile, "store.tmp")
        temp.writeBytes(sealed)
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
    }

    private fun rotatePrekeys(keys: MeshChatIdentity.Keys) {
        val now = System.currentTimeMillis()
        val removed = prekeys.filter { now - it.created > PREKEY_DELETE_MS }
        if (removed.isNotEmpty()) {
            prekeys.removeAll(removed.toSet())
            removed.forEach { PqCrypto.wipe(it.x.privateKey, it.kem.privateKey) }
        }
        val newest = prekeys.maxByOrNull { it.created }
        if (newest == null || now - newest.created > PREKEY_ROTATE_MS) {
            val x = PqCrypto.xGenerate()
            val kem = PqCrypto.kemGenerate()
            val id = UUID.randomUUID().toString().take(8)
            val signature = PqCrypto.sign(keys.sign.privateKey, prekeyBytes(id, x.publicKey, kem.publicKey))
            prekeys += Prekey(id, x, kem, now, signature)
            persist()
        } else if (removed.isNotEmpty()) persist()
    }

    private fun prekeyBytes(id: String, x: ByteArray, kem: ByteArray): ByteArray =
        "prism-meshchat-prekey-v1|$id|".toByteArray() + x + kem

    // ── Public API for the screens ─────────────────────────────────────────────

    fun state(): MeshChatIdentity.State = MeshChatIdentity.state()

    /** Unlocks (derives the identity) on the calling thread; slow, so call it off the main thread. */
    fun unlock(): Boolean = ensureLoaded().also { if (it) { announceCard(null, reply = false); changed() } }

    fun myFingerprintBytes(): ByteArray? = MeshChatIdentity.current()?.fingerprint

    fun contact(id: String): Contact? = contacts[id]

    fun messages(contactId: String): List<Message> = messages[contactId]?.let { synchronized(it) { it.toList() } } ?: emptyList()

    fun safetyNumber(contactId: String): String? {
        val mine = myFingerprintBytes() ?: return null
        val theirs = contacts[contactId]?.fingerprint ?: return null
        return MeshChatIdentity.safetyNumber(mine, theirs)
    }

    fun setVerified(contactId: String, verified: Boolean) {
        contacts[contactId]?.let { contacts[contactId] = it.copy(verified = verified); persist(); changed() }
    }

    /** Conversations first (newest message first), then active devices that are not yet conversations. */
    fun rows(): List<Row> {
        val now = System.currentTimeMillis()
        val nodes = runCatching { MeshTransport.nodes() }.getOrDefault(emptyList())
        val byIp = contacts.values.associateBy { it.lastIp }
        val conversationRows = contacts.values.filter { !messages[it.id].isNullOrEmpty() }.map { c ->
            val online = nodes.any { it.address == c.lastIp } && now - c.lastSeen < 5 * 60_000L
            Row(c, c.name, c.lastIp, online, messages(c.id).lastOrNull())
        }.sortedByDescending { it.lastMessage?.at ?: 0L }
        val inConversation = conversationRows.mapNotNull { it.contact?.id }.toSet()
        val activeRows = nodes.map { node ->
            val c = byIp[node.address]
            Row(c, c?.name ?: node.name.ifBlank { node.address }, node.address, true, null)
        }.filter { it.contact?.id !in inConversation }
        return conversationRows + activeRows
    }

    /** Asks the device at [ip] for its card -- used when an active device has no key yet. */
    fun requestCard(ip: String) = announceCard(ip, reply = true)

    /** Sends [text] to [contactId]. Returns the message, already in the transcript as SENDING. */
    fun send(contactId: String, text: String): Message? {
        val keys = MeshChatIdentity.current() ?: return null
        val contact = contacts[contactId] ?: return null
        val body = text.take(MAX_TEXT)
        val id = UUID.randomUUID().toString()
        val at = System.currentTimeMillis()
        val eph = PqCrypto.xGenerate()
        val enc = PqCrypto.kemEncapsulate(contact.prekeyKem)
        val e = Base64.getEncoder()
        val header = header(id, keys.id, contact.id, contact.prekeyId, e.encodeToString(eph.publicKey), e.encodeToString(enc.ciphertext), at)
        val key = messageKey(
            PqCrypto.xAgree(eph.privateKey, contact.prekeyX),
            PqCrypto.xAgree(keys.x.privateKey, contact.x),
            PqCrypto.xAgree(eph.privateKey, contact.x),
            enc.secret, header,
        )
        val plain = JSONObject().put("t", body).put("n", myName()).put("ts", at).toString().toByteArray()
        val sealed = PqCrypto.seal(key, ByteArray(PqCrypto.NONCE_LEN), plain, header.toByteArray())
        val payload = JSONObject().put("v", 1).put("id", id).put("from", keys.id).put("to", contact.id).put("pid", contact.prekeyId)
            .put("e", e.encodeToString(eph.publicKey)).put("c", e.encodeToString(enc.ciphertext)).put("ts", at)
            .put("b", e.encodeToString(sealed)).toString()
        val ackTag = PqCrypto.hmac(PqCrypto.hkdf(key, ByteArray(0), "prism-meshchat-v1 ack"), id.toByteArray())
        PqCrypto.wipe(key, eph.privateKey, enc.secret)

        val message = Message(id, contactId, true, body, at, Delivery.SENDING)
        append(message)
        outbox[id] = Outgoing(message, payload, ackTag, 0, 0L)
        trySend(outbox[id]!!, contact)
        persist()
        changed()
        return message
    }

    // ── Receiving ──────────────────────────────────────────────────────────────

    fun onCard(peerIp: String, payload: String) {
        if (!enabled()) return
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val d = Base64.getDecoder()
        val contact = runCatching {
            val ed = d.decode(o.getString("ed"))
            val x = d.decode(o.getString("x"))
            val kem = d.decode(o.getString("k"))
            val pid = o.getString("pid")
            val px = d.decode(o.getString("px"))
            val pk = d.decode(o.getString("pk"))
            val name = o.optString("n").filter { it.code >= 0x20 }.take(40)
            val ts = o.getLong("ts")
            val sig = d.decode(o.getString("s"))
            val psig = d.decode(o.getString("ps"))
            require(x.size == 32 && kem.size == PqCrypto.KYBER_PUBLIC_LEN && px.size == 32 && pk.size == PqCrypto.KYBER_PUBLIC_LEN)
            require(PqCrypto.verify(ed, cardBytes(name, ed, x, kem, pid, px, pk, ts), sig))
            require(PqCrypto.verify(ed, prekeyBytes(pid, px, pk), psig))
            val id = Base64.getUrlEncoder().withoutPadding().encodeToString(ed)
            val previous = contacts[id]
            Contact(id, name, ed, x, kem, pid, px, pk, peerIp.removePrefix("::ffff:"), System.currentTimeMillis(), previous?.verified ?: false)
        }.getOrNull() ?: return
        if (contact.id == MeshChatIdentity.current()?.id) return
        contacts[contact.id] = contact
        if (o.optBoolean("reply")) {
            val now = System.currentTimeMillis()
            if (now - (cardAnsweredAt[peerIp] ?: 0L) > 10_000L) {
                cardAnsweredAt[peerIp] = now
                announceCard(peerIp, reply = false)
            }
        }
        if (loaded) persist()
        drainPending()
        // A contact that just reappeared gets its waiting messages now rather than at the next tick.
        outbox.values.filter { it.message.contactId == contact.id && it.message.delivery == Delivery.SENDING }.forEach { trySend(it, contact) }
        changed()
    }

    fun onMessage(peerIp: String, payload: String) {
        if (!enabled()) return
        if (!ensureLoaded()) {
            if (pending.size < MAX_PENDING) pending += peerIp to payload
            return
        }
        if (!openMessage(peerIp, payload)) {
            if (pending.size < MAX_PENDING) pending += peerIp to payload
            requestCard(peerIp)
        }
    }

    fun onAck(payload: String) {
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val id = o.optString("id")
        val out = outbox[id] ?: return
        val tag = runCatching { Base64.getDecoder().decode(o.optString("tag")) }.getOrNull() ?: return
        if (!PqCrypto.constantTimeEquals(tag, out.ackTag)) return
        outbox.remove(id)
        updateDelivery(out.message, Delivery.DELIVERED)
    }

    /** True when the payload was handled (opened, a duplicate, or not for us); false to retry later. */
    private fun openMessage(peerIp: String, payload: String): Boolean {
        val keys = MeshChatIdentity.current() ?: return false
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return true
        if (o.optString("to") != keys.id) return true
        val id = o.optString("id").take(64)
        val sender = contacts[o.optString("from")] ?: return false
        val prekey = prekeys.firstOrNull { it.id == o.optString("pid") } ?: return true   // deleted: unreadable by design
        val d = Base64.getDecoder()
        return runCatching {
            val eph = d.decode(o.getString("e"))
            val ct = d.decode(o.getString("c"))
            val at = o.getLong("ts")
            val header = header(id, sender.id, keys.id, prekey.id, o.getString("e"), o.getString("c"), at)
            val key = messageKey(
                PqCrypto.xAgree(prekey.x.privateKey, eph),
                PqCrypto.xAgree(keys.x.privateKey, sender.x),
                PqCrypto.xAgree(keys.x.privateKey, eph),
                PqCrypto.kemDecapsulate(prekey.kem.privateKey, ct), header,
            )
            val plain = PqCrypto.open(key, ByteArray(PqCrypto.NONCE_LEN), d.decode(o.getString("b")), header.toByteArray())
            val ackTag = PqCrypto.hmac(PqCrypto.hkdf(key, ByteArray(0), "prism-meshchat-v1 ack"), id.toByteArray())
            PqCrypto.wipe(key)
            if (plain == null) return@runCatching true
            // Acknowledge even a duplicate: the first ack may have been lost.
            MeshTransport.sendToPeer(peerIp, OPCODE_ACK, JSONObject().put("id", id).put("tag", Base64.getEncoder().encodeToString(ackTag)).toString())
            if (!seen.add("${sender.id}:$id")) return@runCatching true
            val text = JSONObject(String(plain)).optString("t").take(MAX_TEXT)
            val message = Message(id, sender.id, false, text, at, Delivery.RECEIVED)
            contacts[sender.id] = sender.copy(lastIp = peerIp.removePrefix("::ffff:"), lastSeen = System.currentTimeMillis())
            append(message)
            persist()
            changed()
            if (listeners.isEmpty()) notifyIncoming(sender, message)
            true
        }.getOrDefault(true)
    }

    // ── Plumbing ───────────────────────────────────────────────────────────────

    private fun tick() {
        if (!enabled()) return
        val keys = MeshChatIdentity.current() ?: run {
            if (MeshChatIdentity.state() == MeshChatIdentity.State.LOCKED) MeshChatIdentity.unlock()
            MeshChatIdentity.current()
        } ?: return
        ensureLoaded()
        rotatePrekeys(keys)
        val now = System.currentTimeMillis()
        if (now - lastCard > CARD_INTERVAL_MS && MeshTransport.isOnMesh()) announceCard(null, reply = false)
        outbox.values.forEach { out ->
            if (now - out.lastTry < RESEND_MS) return@forEach
            if (out.tries >= MAX_TRIES) {
                outbox.remove(out.message.id)
                updateDelivery(out.message, Delivery.FAILED)
                return@forEach
            }
            contacts[out.message.contactId]?.let { trySend(out, it) }
        }
        drainPending()
    }

    private fun drainPending() {
        if (pending.isEmpty() || MeshChatIdentity.current() == null) return
        val items = pending.toList()
        pending.clear()
        items.forEach { (ip, payload) -> if (!openMessage(ip, payload) && pending.size < MAX_PENDING) pending += ip to payload }
    }

    private fun trySend(out: Outgoing, contact: Contact) {
        if (contact.lastIp.isBlank()) return
        out.tries++
        out.lastTry = System.currentTimeMillis()
        MeshTransport.sendToPeer(contact.lastIp, OPCODE_MSG, out.payload)
    }

    private fun announceCard(toIp: String?, reply: Boolean) {
        val keys = MeshChatIdentity.current() ?: return
        if (!enabled()) return
        val prekey = prekeys.maxByOrNull { it.created } ?: return
        val e = Base64.getEncoder()
        val name = myName().take(40)
        val ts = System.currentTimeMillis()
        val card = JSONObject().put("v", 1).put("n", name).put("ed", e.encodeToString(keys.sign.publicKey))
            .put("x", e.encodeToString(keys.x.publicKey)).put("k", e.encodeToString(keys.kem.publicKey))
            .put("pid", prekey.id).put("px", e.encodeToString(prekey.x.publicKey)).put("pk", e.encodeToString(prekey.kem.publicKey))
            .put("ts", ts).put("ps", e.encodeToString(prekey.signature))
            .put("s", e.encodeToString(PqCrypto.sign(keys.sign.privateKey,
                cardBytes(name, keys.sign.publicKey, keys.x.publicKey, keys.kem.publicKey, prekey.id, prekey.x.publicKey, prekey.kem.publicKey, ts))))
            .put("reply", reply).toString()
        if (toIp != null) MeshTransport.sendToPeer(toIp, OPCODE_CARD, card) else {
            lastCard = ts
            MeshTransport.announce(OPCODE_CARD, card)
        }
    }

    private fun cardBytes(name: String, ed: ByteArray, x: ByteArray, kem: ByteArray, pid: String, px: ByteArray, pk: ByteArray, ts: Long): ByteArray =
        "prism-meshchat-card-v1|$name|$pid|$ts|".toByteArray() + ed + x + kem + px + pk

    private fun header(id: String, from: String, to: String, pid: String, eph: String, ct: String, at: Long): String =
        "prism-meshchat-msg-v1|$id|$from|$to|$pid|$eph|$ct|$at"

    private fun messageKey(dhPrekey: ByteArray, dhStatic: ByteArray, dhEphStatic: ByteArray, kem: ByteArray, header: String): ByteArray {
        val ikm = dhPrekey + dhStatic + dhEphStatic + kem
        val key = PqCrypto.hkdf(ikm, PqCrypto.sha256(header.toByteArray()), "prism-meshchat-v1 message")
        PqCrypto.wipe(ikm, dhPrekey, dhStatic, dhEphStatic, kem)
        return key
    }

    private fun append(message: Message) {
        val list = messages.getOrPut(message.contactId) { java.util.Collections.synchronizedList(ArrayList()) }
        synchronized(list) { if (list.none { it.id == message.id }) list += message }
    }

    private fun updateDelivery(message: Message, delivery: Delivery) {
        val list = messages[message.contactId] ?: return
        synchronized(list) {
            val i = list.indexOfFirst { it.id == message.id }
            if (i >= 0) list[i] = list[i].copy(delivery = delivery)
        }
        persist()
        changed()
    }
}
