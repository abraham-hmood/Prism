package com.prism.launcher.security

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHAKEDigest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.pqc.crypto.crystals.kyber.KyberKEMExtractor
import org.bouncycastle.pqc.crypto.crystals.kyber.KyberKEMGenerator
import org.bouncycastle.pqc.crypto.crystals.kyber.KyberKeyGenerationParameters
import org.bouncycastle.pqc.crypto.crystals.kyber.KyberKeyPairGenerator
import org.bouncycastle.pqc.crypto.crystals.kyber.KyberParameters
import org.bouncycastle.pqc.crypto.crystals.kyber.KyberPrivateKeyParameters
import org.bouncycastle.pqc.crypto.crystals.kyber.KyberPublicKeyParameters
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The primitives every secure part of Prism is built from, and nothing else.
 *
 * ## WHY THESE AND ONLY THESE
 *
 * Nothing here is invented. Each one is a published, widely reviewed construction, used through
 * BouncyCastle's lightweight API (not the JCA, so Android's own trimmed "BC" provider is never
 * involved):
 *
 *  - **X25519** for classical key agreement (RFC 7748), the curve Signal, WireGuard and TLS 1.3 use.
 *  - **Kyber-768**, the lattice KEM NIST standardised as ML-KEM-768 (FIPS 203), for post-quantum key
 *    agreement. It is always used TOGETHER with X25519 (a "hybrid"), never instead of it, which is how
 *    Signal's PQXDH, Apple's PQ3 and Chrome's TLS do it: an attacker has to break both.
 *  - **Ed25519** for signatures (RFC 8032).
 *  - **ChaCha20-Poly1305** for authenticated encryption (RFC 8439).
 *  - **HKDF-SHA256** to turn shared secrets into keys (RFC 5869).
 *  - **Argon2id** to stretch a password (RFC 9106), which makes guessing cost memory, not just time.
 *
 * Nothing in Prism should reach past this file for its own crypto. One place to audit is the point.
 */
object PqCrypto {

    const val X25519_LEN = 32
    const val KYBER_PUBLIC_LEN = 1184
    const val KYBER_CIPHERTEXT_LEN = 1088
    const val TAG_LEN = 16
    const val NONCE_LEN = 12
    const val KEY_LEN = 32

    private val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    // ── X25519 ──────────────────────────────────────────────────────────────────

    class XKeyPair(val privateKey: ByteArray, val publicKey: ByteArray)

    fun xGenerate(seed: ByteArray? = null): XKeyPair {
        val priv = if (seed != null) {
            require(seed.size == 32) { "an X25519 seed is 32 bytes" }
            X25519PrivateKeyParameters(seed, 0)
        } else {
            X25519PrivateKeyParameters(random)
        }
        return XKeyPair(priv.encoded, priv.generatePublicKey().encoded)
    }

    /**
     * Diffie-Hellman. Refuses an all-zero result, which is what a peer sending a low-order point gets
     * you -- a "shared" secret anyone can compute.
     */
    fun xAgree(privateKey: ByteArray, peerPublic: ByteArray): ByteArray {
        require(peerPublic.size == X25519_LEN) { "an X25519 public key is 32 bytes" }
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(privateKey, 0))
        val out = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(X25519PublicKeyParameters(peerPublic, 0), out, 0)
        require(out.any { it != 0.toByte() }) { "refused a low-order X25519 public key" }
        return out
    }

    // ── Kyber-768 (ML-KEM-768) ──────────────────────────────────────────────────

    class KemKeyPair(val privateKey: ByteArray, val publicKey: ByteArray)
    class Encapsulated(val secret: ByteArray, val ciphertext: ByteArray)

    /** A Kyber key pair. With a [seed] it is deterministic, so a key can be re-derived from a secret. */
    fun kemGenerate(seed: ByteArray? = null): KemKeyPair {
        val source = if (seed != null) SeededRandom(seed) else random
        val generator = KyberKeyPairGenerator()
        generator.init(KyberKeyGenerationParameters(source, KyberParameters.kyber768))
        val pair = generator.generateKeyPair()
        val priv = pair.private as KyberPrivateKeyParameters
        val pub = pair.public as KyberPublicKeyParameters
        return KemKeyPair(priv.encoded, pub.encoded)
    }

    fun kemEncapsulate(peerPublic: ByteArray): Encapsulated {
        require(peerPublic.size == KYBER_PUBLIC_LEN) { "a Kyber-768 public key is $KYBER_PUBLIC_LEN bytes" }
        val result = KyberKEMGenerator(random)
            .generateEncapsulated(KyberPublicKeyParameters(KyberParameters.kyber768, peerPublic))
        return Encapsulated(result.secret, result.encapsulation)
    }

    fun kemDecapsulate(privateKey: ByteArray, ciphertext: ByteArray): ByteArray {
        require(ciphertext.size == KYBER_CIPHERTEXT_LEN) { "a Kyber-768 ciphertext is $KYBER_CIPHERTEXT_LEN bytes" }
        return KyberKEMExtractor(KyberPrivateKeyParameters(KyberParameters.kyber768, privateKey))
            .extractSecret(ciphertext)
    }

    // ── Ed25519 ─────────────────────────────────────────────────────────────────

    class SignKeyPair(val privateKey: ByteArray, val publicKey: ByteArray)

    fun signGenerate(seed: ByteArray? = null): SignKeyPair {
        val priv = if (seed != null) {
            require(seed.size == 32) { "an Ed25519 seed is 32 bytes" }
            Ed25519PrivateKeyParameters(seed, 0)
        } else {
            Ed25519PrivateKeyParameters(random)
        }
        return SignKeyPair(priv.encoded, priv.generatePublicKey().encoded)
    }

    fun sign(privateKey: ByteArray, message: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(privateKey, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean = runCatching {
        if (publicKey.size != 32 || signature.size != 64) return false
        val signer = Ed25519Signer()
        signer.init(false, Ed25519PublicKeyParameters(publicKey, 0))
        signer.update(message, 0, message.size)
        signer.verifySignature(signature)
    }.getOrDefault(false)

    // ── Symmetric ───────────────────────────────────────────────────────────────

    /** ChaCha20-Poly1305. Returns ciphertext with the 16-byte tag appended. */
    fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(key.size == KEY_LEN && nonce.size == NONCE_LEN)
        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(key), TAG_LEN * 8, nonce, aad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        val n = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        cipher.doFinal(out, n)
        return out
    }

    /** The inverse of [seal], or null if anything was altered, including the [aad]. */
    fun open(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray? = runCatching {
        if (key.size != KEY_LEN || nonce.size != NONCE_LEN || sealed.size < TAG_LEN) return null
        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(key), TAG_LEN * 8, nonce, aad))
        val out = ByteArray(cipher.getOutputSize(sealed.size))
        val n = cipher.processBytes(sealed, 0, sealed.size, out, 0)
        cipher.doFinal(out, n)
        out
    }.getOrNull()

    /** [seal] with a random nonce carried in front of the ciphertext. For data at rest. */
    fun sealRandom(key: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        val nonce = randomBytes(NONCE_LEN)
        return nonce + seal(key, nonce, plaintext, aad)
    }

    fun openRandom(key: ByteArray, blob: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray? {
        if (blob.size < NONCE_LEN + TAG_LEN) return null
        return open(key, blob.copyOfRange(0, NONCE_LEN), blob.copyOfRange(NONCE_LEN, blob.size), aad)
    }

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int = KEY_LEN): ByteArray {
        val generator = HKDFBytesGenerator(SHA256Digest())
        generator.init(HKDFParameters(ikm, salt, info.toByteArray()))
        return ByteArray(length).also { generator.generateBytes(it, 0, length) }
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = HMac(SHA256Digest())
        mac.init(KeyParameter(key))
        mac.update(data, 0, data.size)
        return ByteArray(mac.macSize).also { mac.doFinal(it, 0) }
    }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEach { digest.update(it) }
        return digest.digest()
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /**
     * Argon2id. The defaults (64 MiB, 3 passes) follow RFC 9106's second recommended profile, sized
     * so a phone does it in about a second and a GPU farm guessing passwords pays the memory each time.
     */
    fun argon2id(
        password: ByteArray,
        salt: ByteArray,
        memoryKiB: Int = 64 * 1024,
        iterations: Int = 3,
        length: Int = KEY_LEN,
    ): ByteArray {
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(memoryKiB)
            .withIterations(iterations)
            .withParallelism(1)
            .build()
        val generator = Argon2BytesGenerator()
        generator.init(params)
        return ByteArray(length).also { generator.generateBytes(password, it) }
    }

    /** Overwrites a secret. Kotlin cannot promise the JVM made no copy, but this removes ours. */
    fun wipe(vararg secrets: ByteArray?) = secrets.forEach { it?.fill(0) }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /**
     * A deterministic byte stream (SHAKE-256 of the seed) dressed as a SecureRandom, so Kyber's key
     * generation -- which only takes a SecureRandom -- can rebuild the same key from the same secret.
     * Used for nothing else.
     */
    private class SeededRandom(seed: ByteArray) : SecureRandom() {
        private val shake = SHAKEDigest(256).apply { update(seed, 0, seed.size) }

        @Synchronized
        override fun nextBytes(bytes: ByteArray) {
            shake.doOutput(bytes, 0, bytes.size)
        }

        override fun setSeed(seed: Long) = Unit

        companion object {
            private const val serialVersionUID = 1L
        }
    }
}
