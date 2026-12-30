package com.example.core.common

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

object Hashing {
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun sha256Bytes(data: ByteArray, offset: Int = 0, length: Int = data.size): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(data, offset, length)
        return md.digest()
    }

    fun sha256Hex(data: ByteArray, offset: Int = 0, length: Int = data.size): String =
        bytesToHex(sha256Bytes(data, offset, length))

    fun sha256Stream(input: InputStream, bufferSize: Int = AppConstants.IO_READ_BUFFER_BYTES): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(bufferSize.coerceIn(1024, AppConstants.MAX_STREAM_BUFFER_BYTES))
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            md.update(buffer, 0, read)
        }
        return md.digest()
    }

    fun sha256FileHex(file: File): String =
        file.inputStream().buffered().use { bytesToHex(sha256Stream(it)) }

    fun bytesToHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Invalid hex string length" }
        val result = ByteArray(hex.length / 2)
        for (i in result.indices) {
            val hi = hex[i * 2].digitToInt(16)
            val lo = hex[i * 2 + 1].digitToInt(16)
            result[i] = ((hi shl 4) or lo).toByte()
        }
        return result
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean =
        MessageDigest.isEqual(a, b)

    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}
