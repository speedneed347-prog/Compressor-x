package com.example.core.security

import com.example.core.common.Hashing
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object AesGcmCipher {
    const val KEY_SIZE_BYTES = 32
    const val NONCE_SIZE_BYTES = 12
    const val TAG_SIZE_BITS = 128
    const val DEFAULT_PBKDF2_ITERATIONS = 100_000

    private val secureRandom = SecureRandom()

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { secureRandom.nextBytes(it) }

    /** Generates a cryptographically random 128-bit session token encoded as lowercase hex. */
    fun generateSessionToken128(): String = Hashing.bytesToHex(randomBytes(16))

    /** Generates a 6-digit pairing PIN for manual/remote MQTT signaling bootstrap. */
    fun generatePairingPin(): String {
        val value = secureRandom.nextInt(1_000_000)
        return value.toString().padStart(6, '0')
    }

    fun deriveKeyFromPassword(
        password: CharArray,
        salt: ByteArray,
        iterations: Int = DEFAULT_PBKDF2_ITERATIONS
    ): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_SIZE_BYTES * 8)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }

    /** RFC 5869 HKDF-SHA256 key derivation. */
    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        outputLength: Int = KEY_SIZE_BYTES
    ): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val out = ByteArray(outputLength)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < outputLength) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val copyLen = minOf(t.size, outputLength - offset)
            System.arraycopy(t, 0, out, offset, copyLen)
            offset += copyLen
            counter++
        }
        return out
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun encrypt(
        plaintext: ByteArray,
        key: ByteArray,
        nonce: ByteArray = randomBytes(NONCE_SIZE_BYTES),
        aad: ByteArray? = null
    ): EncryptedPayload {
        require(key.size == KEY_SIZE_BYTES) { "AES-256 key must be 32 bytes" }
        require(nonce.size == NONCE_SIZE_BYTES) { "GCM nonce must be 12 bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_SIZE_BITS, nonce))
        if (aad != null && aad.isNotEmpty()) cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return EncryptedPayload(nonce = nonce.copyOf(), ciphertext = ciphertext)
    }

    fun decrypt(
        ciphertext: ByteArray,
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray? = null
    ): ByteArray {
        require(key.size == KEY_SIZE_BYTES) { "AES-256 key must be 32 bytes" }
        require(nonce.size == NONCE_SIZE_BYTES) { "GCM nonce must be 12 bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_SIZE_BITS, nonce))
        if (aad != null && aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    /** Builds a deterministic, non-repeating 96-bit nonce from a 4-byte direction prefix and 8-byte counter. */
    fun counterNonce(directionPrefix: Int, sequence: Long): ByteArray =
        ByteBuffer.allocate(NONCE_SIZE_BYTES)
            .putInt(directionPrefix)
            .putLong(sequence)
            .array()

    data class EncryptedPayload(
        val nonce: ByteArray,
        val ciphertext: ByteArray
    )
}
