package com.prism.launcher.meshchat

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.security.PqCrypto
import com.prism.launcher.wallet.WalletVault
import java.nio.ByteBuffer
import java.util.Base64

/**
 * Who you are on MeshChat: keys derived from your wallet recovery phrase AND your Lyke password.
 *
 * ## THE DERIVATION, EXACTLY
 *
 *  1. `passwordKey = Argon2id(Lyke password, salt = SHA-256("prism-meshchat-salt-v1" ‖ phrase))`
 *     -- 64 MiB, 3 passes. The password is stretched so that guessing it costs memory every try.
 *  2. `master = HMAC-SHA256(passwordKey, phrase)` -- the recovery phrase, keyed by the password. This is
 *     "the phrase encrypted by the password" in the form that can be reproduced: encrypting with a
 *     random nonce would give a different result each time (so no stable identity), and encrypting
 *     with a fixed one is, cryptographically, exactly this keyed function.
 *  3. Every key is expanded from `master` with HKDF under its own label: an Ed25519 signing key, an
 *     X25519 key, a Kyber-768 key, and the key that encrypts MeshChat's history on disk.
 *
 * So the identity needs BOTH secrets. The same phrase and password on a second device give the same
 * identity, which is how your tablet and your phone can both be you. Changing the Lyke password gives
 * a new identity, and your contacts will see a new safety number -- that is the cost of the password
 * being part of the key, and it is the correct behaviour.
 *
 * ## WHAT IT DOES NOT PROTECT AGAINST
 *
 * Both secrets are stored on this device (the phrase in the wallet vault, the password in Prism's
 * settings) so the identity can be unlocked without typing them. Someone with this unlocked phone has
 * them too. The hardware keystore and the phone's own encryption are what protect them at rest.
 */
object MeshChatIdentity {

    private const val TAG = "PrismMeshChatId"

    class Keys(
        val sign: PqCrypto.SignKeyPair,
        val x: PqCrypto.XKeyPair,
        val kem: PqCrypto.KemKeyPair,
        val storageKey: ByteArray,
    ) {
        val id: String = Base64.getUrlEncoder().withoutPadding().encodeToString(sign.publicKey)
        val fingerprint: ByteArray = PqCrypto.sha256(sign.publicKey, x.publicKey, kem.publicKey)
    }

    enum class State { NO_WALLET, LOCKED, READY }

    @Volatile private var keys: Keys? = null
    @Volatile private var derivedFor: Int = 0

    fun state(): State = when {
        keys != null -> State.READY
        !WalletVault.isInitialized() -> State.NO_WALLET
        else -> State.LOCKED
    }

    fun current(): Keys? = keys

    /**
     * Derives the identity. Takes about a second (Argon2id is meant to), so never call this on the
     * main thread. Returns null when there is no wallet or the wallet is locked.
     */
    @Synchronized
    fun unlock(): Keys? {
        val words = WalletVault.phrase() ?: return null
        val password = PrismSettings.getLykePassword()
        val phrase = words.joinToString(" ").toByteArray()
        val revision = (words.joinToString(" ") + "\u0000" + password).hashCode()
        keys?.takeIf { derivedFor == revision }?.let { return it }

        val salt = PqCrypto.sha256("prism-meshchat-salt-v1".toByteArray(), phrase)
        val passwordKey = PqCrypto.argon2id(password.toByteArray(), salt)
        val master = PqCrypto.hmac(passwordKey, phrase)
        val made = Keys(
            sign = PqCrypto.signGenerate(PqCrypto.hkdf(master, salt, "prism-meshchat-v1 ed25519")),
            x = PqCrypto.xGenerate(PqCrypto.hkdf(master, salt, "prism-meshchat-v1 x25519")),
            kem = PqCrypto.kemGenerate(PqCrypto.hkdf(master, salt, "prism-meshchat-v1 kyber768", 64)),
            storageKey = PqCrypto.hkdf(master, salt, "prism-meshchat-v1 storage"),
        )
        PqCrypto.wipe(phrase, passwordKey, master)
        keys = made
        derivedFor = revision
        PrismPlatform.log.info(TAG, "MeshChat identity unlocked")
        return made
    }

    /** Forgets the keys in memory -- the panic button, and what locking the wallet should do. */
    fun lock() {
        keys?.let { PqCrypto.wipe(it.storageKey) }
        keys = null
        derivedFor = 0
    }

    /** A 60-digit safety number for a pair, the same on both phones (sorted), read in groups of five. */
    fun safetyNumber(mine: ByteArray, theirs: ByteArray): String {
        val (a, b) = if (compare(mine, theirs) <= 0) mine to theirs else theirs to mine
        val digest = PqCrypto.sha256("prism-meshchat-safety".toByteArray(), a, b) + PqCrypto.sha256(b, a)
        val buffer = ByteBuffer.wrap(digest)
        return (0 until 12).joinToString(" ") { "%05d".format((buffer.int.toLong() and 0xFFFFFFFFL) % 100000) }
    }

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return a.size - b.size
    }
}
