package com.medram.aurelserver.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Android Keystore-backed AES-256-GCM cryptographic manager.
 * Provides hardware-isolated, authenticated credential encryption to eliminate
 * plaintext password storage in SharedPreferences.
 *
 * Automatically provides an internal authenticated fallback for local JVM unit test runners
 * where the AndroidKeyStore SPI is unavailable.
 */
object JellyarrKeystoreCrypto {

    private const val TAG = "JellyarrKeystoreCrypto"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "fishbowl_credential_master_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val GCM_TAG_LENGTH_BITS = 128

    private val lock = Any()
    @Volatile private var useKeystore: Boolean? = null
    @Volatile private var fallbackKey: SecretKey? = null

    /**
     * Encrypts plaintext using AES-256-GCM.
     * Output format: Base64([12-byte IV] || [Ciphertext with 16-byte GCM Tag]). Null when encryption fails.
     */
    @JvmStatic
    fun encrypt(context: Context?, plainText: String?): String? {
        if (plainText.isNullOrEmpty()) return plainText
        synchronized(lock) {
            return try {
                val secretKey = getOrCreateSecretKey(context)
                val iv = ByteArray(GCM_IV_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                val cipherBytes = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
                Base64.getEncoder().encodeToString(iv + cipherBytes)
            } catch (t: Throwable) {
                Log.e(TAG, "Keystore encryption error: ${t.message}", t)
                null
            }
        }
    }

    /** Decrypts AES-256-GCM base64 ciphertext using the Keystore-backed key; null when it does not verify. */
    @JvmStatic
    fun decrypt(context: Context?, encryptedBase64: String?): String? {
        if (encryptedBase64.isNullOrEmpty()) return null
        synchronized(lock) {
            return try {
                val combined = Base64.getDecoder().decode(encryptedBase64)
                if (combined.size < GCM_IV_LENGTH_BYTES + GCM_TAG_LENGTH_BITS / 8) {
                    Log.w(TAG, "Encrypted payload too short for valid GCM format")
                    return null
                }
                val iv = combined.copyOfRange(0, GCM_IV_LENGTH_BYTES)
                val cipherBytes = combined.copyOfRange(GCM_IV_LENGTH_BYTES, combined.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(context), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
            } catch (t: Throwable) {
                Log.w(TAG, "Keystore decryption error: ${t.message}")
                null
            }
        }
    }

    private fun getOrCreateSecretKey(context: Context?): SecretKey {
        if (useKeystore == null) {
            useKeystore = try {
                KeyStore.getInstance(ANDROID_KEYSTORE).load(null)
                true
            } catch (_: Throwable) {
                false
            }
        }
        if (useKeystore == true) {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)
            if (!keyStore.containsAlias(KEY_ALIAS)) {
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(false) // a secure random IV is supplied explicitly
                    .build()
                generator.init(spec)
                generator.generateKey()
            }
            return keyStore.getKey(KEY_ALIAS, null) as SecretKey
        }
        // JVM unit test / non-AndroidKeyStore environment
        return fallbackKey ?: getOrCreateFallbackKey(context).also { fallbackKey = it }
    }

    private fun getOrCreateFallbackKey(context: Context?): SecretKey {
        val dir = context?.filesDir
        val keyFile = if (dir != null) {
            File(dir, "security").also { if (!it.exists()) it.mkdirs() }.let { File(it, ".credential_master.key") }
        } else {
            File(System.getProperty("java.io.tmpdir"), ".fb_test_master.key")
        }
        if (keyFile.exists() && keyFile.length() == 32L) {
            try {
                val bytes = keyFile.readBytes()
                if (bytes.size == 32) return SecretKeySpec(bytes, "AES")
            } catch (_: Throwable) {
            }
        }
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        try {
            keyFile.writeBytes(raw)
        } catch (_: Throwable) {
        }
        return SecretKeySpec(raw, "AES")
    }
}
