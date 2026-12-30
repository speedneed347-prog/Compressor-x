package com.example.core.security

import com.example.core.common.Base64Compat
import com.example.core.common.Hashing

/**
 * Encrypts all remote WebRTC signaling payloads (SDP Offer, SDP Answer, ICE candidates)
 * with AES-256-GCM before they ever touch a public MQTT broker.
 * The broker only sees an opaque topic ID and authenticated ciphertext.
 *
 * Uses pure-Kotlin string escaping so it runs identically on Android API 24+ and plain JVM tests.
 */
object SignalCrypto {
    private val TOPIC_INFO = "compressx-mqtt-topic-v1".toByteArray(Charsets.UTF_8)
    private val KEY_INFO = "compressx-mqtt-enc-v1".toByteArray(Charsets.UTF_8)
    private val ENVELOPE_AAD = "cx-sig-v1".toByteArray(Charsets.UTF_8)

    fun deriveTopic(sessionSecret: String): String {
        val normalized = sessionSecret.trim().uppercase()
        val digest = AesGcmCipher.hkdfSha256(
            ikm = normalized.toByteArray(Charsets.UTF_8),
            salt = "compressx-topic-salt-v1".toByteArray(Charsets.UTF_8),
            info = TOPIC_INFO,
            outputLength = 16
        )
        return "cx/v1/${Hashing.bytesToHex(digest)}"
    }

    fun deriveKey(sessionSecret: String): ByteArray {
        val normalized = sessionSecret.trim().uppercase()
        return AesGcmCipher.hkdfSha256(
            ikm = normalized.toByteArray(Charsets.UTF_8),
            salt = "compressx-signal-salt-v1".toByteArray(Charsets.UTF_8),
            info = KEY_INFO,
            outputLength = 32
        )
    }

    fun seal(
        type: String,
        senderId: String,
        payloadJson: String,
        sessionSecret: String
    ): String {
        val key = deriveKey(sessionSecret)
        val inner = buildString {
            append("{\"v\":1")
            append(",\"t\":\"").append(escapeJson(type)).append('"')
            append(",\"s\":\"").append(escapeJson(senderId)).append('"')
            append(",\"ts\":").append(System.currentTimeMillis())
            append(",\"p\":\"").append(escapeJson(payloadJson)).append('"')
            append('}')
        }.toByteArray(Charsets.UTF_8)

        val encrypted = AesGcmCipher.encrypt(inner, key, aad = ENVELOPE_AAD)
        val nonceB64 = Base64Compat.encode(encrypted.nonce)
        val ctB64 = Base64Compat.encode(encrypted.ciphertext)
        return "{\"v\":1,\"n\":\"$nonceB64\",\"c\":\"$ctB64\"}"
    }

    fun open(envelopeJson: String, sessionSecret: String): SignalingMessage {
        val outer = parseFlatJsonObject(envelopeJson)
        val version = outer["v"]?.toIntOrNull() ?: error("Missing envelope version")
        require(version == 1) { "Unsupported signaling envelope version: $version" }
        val nonce = Base64Compat.decode(outer["n"] ?: error("Missing nonce"))
        val ciphertext = Base64Compat.decode(outer["c"] ?: error("Missing ciphertext"))
        val key = deriveKey(sessionSecret)
        val plaintext = AesGcmCipher.decrypt(ciphertext, key, nonce, aad = ENVELOPE_AAD)
        val inner = parseFlatJsonObject(String(plaintext, Charsets.UTF_8))
        return SignalingMessage(
            type = inner["t"] ?: error("Missing message type"),
            senderId = inner["s"] ?: error("Missing senderId"),
            timestampMs = inner["ts"]?.toLongOrNull() ?: 0L,
            payloadJson = inner["p"] ?: ""
        )
    }

    private fun escapeJson(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else append(ch)
            }
        }
    }

    private fun parseFlatJsonObject(json: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        val n = json.length
        fun skipWs() { while (i < n && json[i].isWhitespace()) i++ }
        fun readString(): String {
            require(i < n && json[i] == '"') { "Expected JSON string quote at $i" }
            i++
            val sb = StringBuilder()
            while (i < n) {
                val ch = json[i++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(i < n) { "Truncated JSON escape" }
                        when (val esc = json[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(i + 4 <= n) { "Truncated unicode escape" }
                                sb.append(json.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        skipWs()
        require(i < n && json[i] == '{') { "Expected '{'" }
        i++
        while (true) {
            skipWs()
            if (i < n && json[i] == '}') break
            val key = readString()
            skipWs()
            require(i < n && json[i] == ':') { "Expected ':'" }
            i++
            skipWs()
            val value = if (i < n && json[i] == '"') {
                readString()
            } else {
                val start = i
                while (i < n && json[i] != ',' && json[i] != '}' && !json[i].isWhitespace()) i++
                json.substring(start, i)
            }
            result[key] = value
            skipWs()
            if (i < n && json[i] == ',') i++ else break
        }
        return result
    }

    data class SignalingMessage(
        val type: String,
        val senderId: String,
        val timestampMs: Long,
        val payloadJson: String
    )
}
