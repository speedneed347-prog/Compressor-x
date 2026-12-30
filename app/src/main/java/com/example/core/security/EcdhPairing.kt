package com.example.core.security

import com.example.core.common.Hashing
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/**
 * Ephemeral ECDH P-256 key exchange with HKDF-SHA256 session key derivation and
 * deterministic 4-digit visual verification code (SAS) to prevent MITM attacks.
 */
class EcdhPairing {
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    val publicKeyBytes: ByteArray
        get() = keyPair.public.encoded

    fun deriveSessionSecrets(peerPublicKeyBytes: ByteArray, sessionToken: String): DerivedSession {
        val peerPublicKey: PublicKey = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(peerPublicKeyBytes))

        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(keyPair.private)
        agreement.doPhase(peerPublicKey, true)
        val sharedSecret = agreement.generateSecret()

        // Sort both public keys so both endpoints compute identical transcript hash & SAS code.
        val localHex = Hashing.bytesToHex(publicKeyBytes)
        val peerHex = Hashing.bytesToHex(peerPublicKeyBytes)
        val ordered = if (localHex <= peerHex) localHex + peerHex else peerHex + localHex
        val salt = Hashing.sha256Bytes((ordered + sessionToken).toByteArray(Charsets.UTF_8))

        val txKey = AesGcmCipher.hkdfSha256(
            ikm = sharedSecret,
            salt = salt,
            info = "compressx-session-key-v1".toByteArray(Charsets.UTF_8),
            outputLength = 32
        )
        val sasMaterial = AesGcmCipher.hkdfSha256(
            ikm = sharedSecret,
            salt = salt,
            info = "compressx-sas-v1".toByteArray(Charsets.UTF_8),
            outputLength = 4
        )
        val rawInt = ((sasMaterial[0].toInt() and 0xFF) shl 24) or
            ((sasMaterial[1].toInt() and 0xFF) shl 16) or
            ((sasMaterial[2].toInt() and 0xFF) shl 8) or
            (sasMaterial[3].toInt() and 0xFF)
        val sasCode = (rawInt.toUInt() % 10000u).toString().padStart(4, '0')

        return DerivedSession(
            sessionKey = txKey,
            sasCode = sasCode,
            fingerprint = Hashing.bytesToHex(salt).take(16)
        )
    }

    data class DerivedSession(
        val sessionKey: ByteArray,
        val sasCode: String,
        val fingerprint: String
    )
}
