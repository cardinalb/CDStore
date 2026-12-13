// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts sensitive tokens at rest (such as the Discogs personal access token)
 * using an Android Keystore-backed AES-256-GCM key (`AES/GCM/NoPadding`, 128-bit auth tag).
 *
 * Serialized storage format:
 * ```
 * "v1:" + Base64.NO_WRAP( [1-byte ivLength] || [iv (12..16 bytes)] || [ciphertext + 16-byte GCM tag] )
 * ```
 *
 * Security invariants:
 * - Key material is generated and kept inside `AndroidKeyStore`; raw key bytes are never exported.
 * - Each [encrypt] call relies on the Keystore `Cipher` to generate a fresh random IV (never
 *   reused or caller-supplied, which is required for AES-GCM confidentiality and integrity).
 * - Both [encrypt] and [decrypt] swallow Keystore/crypto exceptions and return `null` so callers
 *   can preserve existing data or fall back gracefully when hardware keystore state is reset.
 */
object TokenCipher {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "cdstore_discogs_token_aes_gcm"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val VERSION_PREFIX = "v1:"

    /**
     * Encrypts [plaintext] with AES-256-GCM and encodes the versioned IV + ciphertext payload as
     * Base64.
     *
     * @return Versioned Base64 string (`"v1:..."`), or `null` if [plaintext] is empty or Keystore
     *   encryption fails.
     */
    fun encrypt(plaintext: String): String? {
        if (plaintext.isEmpty()) return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // Letting AndroidKeyStore generate the IV guarantees randomized nonces per encryption.
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            // Pack [ivLength (1 byte) | iv | ciphertext+tag] into a single versioned Base64 blob.
            val payload = ByteArray(1 + iv.size + ciphertext.size)
            payload[0] = iv.size.toByte()
            System.arraycopy(iv, 0, payload, 1, iv.size)
            System.arraycopy(ciphertext, 0, payload, 1 + iv.size, ciphertext.size)
            VERSION_PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Decodes and authenticates a versioned `"v1:..."` blob produced by [encrypt].
     *
     * @return The original UTF-8 plaintext, or `null` if the prefix is unrecognized, the payload
     *   is malformed, GCM authentication fails, or the Keystore key is unavailable.
     */
    fun decrypt(stored: String): String? {
        if (!stored.startsWith(VERSION_PREFIX)) return null
        return try {
            val payload = Base64.decode(stored.removePrefix(VERSION_PREFIX), Base64.NO_WRAP)
            if (payload.size < 2) return null
            // Mask to unsigned byte and enforce standard GCM IV bounds (typically 12 bytes)
            // before slicing so corrupted payloads cannot cause negative or out-of-range slices.
            val ivLength = payload[0].toInt() and 0xFF
            if (ivLength !in 12..16 || payload.size <= 1 + ivLength) return null
            val iv = payload.copyOfRange(1, 1 + ivLength)
            val ciphertext = payload.copyOfRange(1 + ivLength, payload.size)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Loads the existing AES-256-GCM key from `AndroidKeyStore`, or generates it on first use.
     *
     * Synchronized to prevent concurrent callers from racing to initialize [KEY_ALIAS].
     */
    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }
}
