package com.prism.launcher.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.prism.core.MeshSeal
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Wraps secrets with a key that never leaves the phone's secure hardware.
 *
 * The AES key lives in the Android Keystore: in the StrongBox secure element when the phone has one
 * (Pixel 3 and later, recent Samsung flagships), otherwise in the TEE. Its bytes cannot be read out
 * by Prism, by root, or by a forensic copy of storage -- the hardware does the encryption itself. A copy
 * of Prism's files taken off the phone therefore holds wrapped keys nobody can unwrap elsewhere.
 */
class AndroidKeyWrap private constructor(private val alias: String, private val strongBox: Boolean) : MeshSeal.KeyWrap {

    override val description: String =
        if (strongBox) "StrongBox secure element" else "Android Keystore (TEE)"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        return (store.getKey(alias, null) as SecretKey)
    }

    override fun wrap(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    override fun unwrap(wrapped: ByteArray): ByteArray? = runCatching {
        val ivLength = wrapped[0].toInt()
        val iv = wrapped.copyOfRange(1, 1 + ivLength)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        cipher.doFinal(wrapped, 1 + ivLength, wrapped.size - 1 - ivLength)
    }.getOrNull()

    companion object {
        private const val STORE = "AndroidKeyStore"
        private const val TRANSFORM = "AES/GCM/NoPadding"

        /** The wrapper for [alias], making its key on first use. Null if the keystore is unusable. */
        fun create(alias: String): AndroidKeyWrap? = runCatching {
            val store = KeyStore.getInstance(STORE).apply { load(null) }
            if (store.containsAlias(alias)) {
                val info = runCatching {
                    val factory = javax.crypto.SecretKeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
                    val keyInfo = factory.getKeySpec(store.getKey(alias, null) as SecretKey, android.security.keystore.KeyInfo::class.java)
                        as android.security.keystore.KeyInfo
                    if (Build.VERSION.SDK_INT >= 31) keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX else false
                }.getOrDefault(false)
                return AndroidKeyWrap(alias, info)
            }
            val strongBox = Build.VERSION.SDK_INT >= 28 && runCatching { generate(alias, true) }.isSuccess
            if (!strongBox) generate(alias, false)
            AndroidKeyWrap(alias, strongBox)
        }.getOrNull()

        private fun generate(alias: String, strongBox: Boolean) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .apply { if (strongBox && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true) }
                .build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
        }
    }
}
