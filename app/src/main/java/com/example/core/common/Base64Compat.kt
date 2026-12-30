package com.example.core.common

/** API-24-safe and JVM-test-safe RFC 4648 Base64 encoder/decoder without platform mocks. */
object Base64Compat {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
        ALPHABET.forEachIndexed { idx, ch -> this[ch.code] = idx }
        this['='.code] = -2
    }

    fun encode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i++].toInt() and 0xFF
            val has1 = i < bytes.size
            val b1 = if (has1) bytes[i++].toInt() and 0xFF else 0
            val has2 = i < bytes.size
            val b2 = if (has2) bytes[i++].toInt() and 0xFF else 0

            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(ALPHABET[(triple ushr 18) and 0x3F])
            out.append(ALPHABET[(triple ushr 12) and 0x3F])
            out.append(if (has1) ALPHABET[(triple ushr 6) and 0x3F] else '=')
            out.append(if (has2) ALPHABET[triple and 0x3F] else '=')
        }
        return out.toString()
    }

    fun decode(input: String): ByteArray {
        val clean = input.filter { !it.isWhitespace() }
        if (clean.isEmpty()) return ByteArray(0)
        require(clean.length % 4 == 0) { "Invalid Base64 length" }
        val padding = when {
            clean.endsWith("==") -> 2
            clean.endsWith("=") -> 1
            else -> 0
        }
        val out = ByteArray((clean.length / 4) * 3 - padding)
        var outIdx = 0
        var i = 0
        while (i < clean.length) {
            val v0 = decodeChar(clean[i++])
            val v1 = decodeChar(clean[i++])
            val v2 = decodeChar(clean[i++])
            val v3 = decodeChar(clean[i++])
            require(v0 >= 0 && v1 >= 0) { "Invalid Base64 padding" }
            val triple = (v0 shl 18) or (v1 shl 12) or ((if (v2 >= 0) v2 else 0) shl 6) or (if (v3 >= 0) v3 else 0)
            if (outIdx < out.size) out[outIdx++] = ((triple ushr 16) and 0xFF).toByte()
            if (v2 >= 0 && outIdx < out.size) out[outIdx++] = ((triple ushr 8) and 0xFF).toByte()
            if (v3 >= 0 && outIdx < out.size) out[outIdx++] = (triple and 0xFF).toByte()
        }
        return out
    }

    private fun decodeChar(ch: Char): Int {
        val code = ch.code
        if (code >= DECODE_TABLE.size) throw IllegalArgumentException("Invalid Base64 char: $ch")
        val value = DECODE_TABLE[code]
        if (value == -1) throw IllegalArgumentException("Invalid Base64 char: $ch")
        return value
    }
}
