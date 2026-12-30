package com.example.engine.compression

import com.example.engine.cxpack.CxpackCodec
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

data class EncodedChunk(
    val codec: CxpackCodec,
    val data: ByteArray
)

/**
 * Pure-Kotlin LZ4 block codec with strict output-size bounds checking so
 * malformed or zip-bomb payloads are rejected safely.
 */
object Lz4BlockCodec {
    private const val MIN_MATCH = 4
    private const val HASH_LOG = 14
    private const val HASH_SIZE = 1 shl HASH_LOG
    private const val MAX_DISTANCE = 65535

    fun compress(src: ByteArray): ByteArray {
        val n = src.size
        if (n == 0) return ByteArray(0)
        if (n < 13) return emitLiteralsOnly(src)

        val hashTable = IntArray(HASH_SIZE) { -1 }
        val out = ByteArrayOutputStream(n + (n / 255) + 16)
        var anchor = 0
        var ip = 0
        val matchLimit = n - 5
        val mfLimit = n - 12

        while (ip <= mfLimit) {
            val seq = readIntLE(src, ip)
            val hash = ((seq * -0x61c8864f) ushr (32 - HASH_LOG)) and (HASH_SIZE - 1)
            val ref = hashTable[hash]
            hashTable[hash] = ip

            if (ref >= 0 && (ip - ref) in 1..MAX_DISTANCE && readIntLE(src, ref) == seq) {
                var matchLen = MIN_MATCH
                while (ip + matchLen < matchLimit && src[ref + matchLen] == src[ip + matchLen]) {
                    matchLen++
                }
                val literalLen = ip - anchor
                writeSequence(out, src, anchor, literalLen, ip - ref, matchLen - MIN_MATCH)
                ip += matchLen
                anchor = ip
            } else {
                ip++
            }
        }

        // Write trailing literals.
        val tailLen = n - anchor
        val token = minOf(tailLen, 15) shl 4
        out.write(token)
        if (tailLen >= 15) writeVarLength(out, tailLen - 15)
        out.write(src, anchor, tailLen)
        return out.toByteArray()
    }

    fun decompress(src: ByteArray, expectedUncompressedSize: Int): ByteArray {
        require(expectedUncompressedSize >= 0) { "Negative uncompressed chunk size" }
        if (expectedUncompressedSize == 0) {
            require(src.isEmpty()) { "Unexpected trailing LZ4 bytes for empty chunk" }
            return ByteArray(0)
        }
        val dst = ByteArray(expectedUncompressedSize)
        var ip = 0
        var op = 0

        while (ip < src.size) {
            val token = src[ip++].toInt() and 0xFF
            var literalLen = token ushr 4
            if (literalLen == 15) {
                literalLen += readVarLength(src) { ip }.also { ip = it.second }.first
            }
            require(literalLen >= 0 && ip + literalLen <= src.size) { "LZ4 literal read out of bounds" }
            require(op + literalLen <= dst.size) { "LZ4 literal write exceeds expected size" }
            System.arraycopy(src, ip, dst, op, literalLen)
            ip += literalLen
            op += literalLen

            if (ip >= src.size) break

            require(ip + 2 <= src.size) { "LZ4 truncated match offset" }
            val offset = (src[ip].toInt() and 0xFF) or ((src[ip + 1].toInt() and 0xFF) shl 8)
            ip += 2
            require(offset in 1..op) { "LZ4 invalid match offset: $offset" }

            var matchLen = (token and 0x0F) + MIN_MATCH
            if ((token and 0x0F) == 15) {
                matchLen += readVarLength(src) { ip }.also { ip = it.second }.first
            }
            require(op + matchLen <= dst.size) { "LZ4 match write exceeds expected size" }

            var ref = op - offset
            for (k in 0 until matchLen) {
                dst[op++] = dst[ref++]
            }
        }
        require(op == expectedUncompressedSize) {
            "LZ4 decoded size mismatch: expected $expectedUncompressedSize, got $op"
        }
        return dst
    }

    private fun emitLiteralsOnly(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(src.size + 4)
        out.write(minOf(src.size, 15) shl 4)
        if (src.size >= 15) writeVarLength(out, src.size - 15)
        out.write(src)
        return out.toByteArray()
    }

    private fun writeSequence(
        out: ByteArrayOutputStream,
        src: ByteArray,
        anchor: Int,
        literalLen: Int,
        offset: Int,
        matchLenMinus4: Int
    ) {
        val litToken = minOf(literalLen, 15) shl 4
        val matchToken = minOf(matchLenMinus4, 15)
        out.write(litToken or matchToken)
        if (literalLen >= 15) writeVarLength(out, literalLen - 15)
        out.write(src, anchor, literalLen)
        out.write(offset and 0xFF)
        out.write((offset ushr 8) and 0xFF)
        if (matchLenMinus4 >= 15) writeVarLength(out, matchLenMinus4 - 15)
    }

    private fun writeVarLength(out: ByteArrayOutputStream, value: Int) {
        var rem = value
        while (rem >= 255) {
            out.write(255)
            rem -= 255
        }
        out.write(rem)
    }

    private inline fun readVarLength(src: ByteArray, getIp: () -> Int): Pair<Int, Int> {
        var ip = getIp()
        var extra = 0
        while (true) {
            require(ip < src.size) { "LZ4 truncated length byte" }
            val b = src[ip++].toInt() and 0xFF
            extra += b
            require(extra >= 0) { "LZ4 length overflow" }
            if (b != 255) break
        }
        return extra to ip
    }

    private fun readIntLE(src: ByteArray, idx: Int): Int =
        (src[idx].toInt() and 0xFF) or
            ((src[idx + 1].toInt() and 0xFF) shl 8) or
            ((src[idx + 2].toInt() and 0xFF) shl 16) or
            ((src[idx + 3].toInt() and 0xFF) shl 24)
}

object DeflateCodec {
    fun compress(src: ByteArray, level: Int = Deflater.BEST_COMPRESSION): ByteArray {
        val deflater = Deflater(level, true)
        return try {
            deflater.setInput(src)
            deflater.finish()
            val out = ByteArrayOutputStream(src.size)
            val buf = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val count = deflater.deflate(buf)
                if (count > 0) out.write(buf, 0, count)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    fun decompress(src: ByteArray, expectedUncompressedSize: Int): ByteArray {
        require(expectedUncompressedSize >= 0) { "Negative uncompressed chunk size" }
        val inflater = Inflater(true)
        return try {
            inflater.setInput(src)
            val out = ByteArray(expectedUncompressedSize)
            var offset = 0
            while (!inflater.finished()) {
                val remaining = out.size - offset
                if (remaining == 0) {
                    val probe = ByteArray(1)
                    val extra = inflater.inflate(probe)
                    require(extra == 0) { "Deflate stream expands beyond declared chunk size" }
                    if (inflater.needsInput()) break
                }
                val count = inflater.inflate(out, offset, remaining)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                offset += count
            }
            require(offset == expectedUncompressedSize) {
                "Deflate decoded size mismatch: expected $expectedUncompressedSize, got $offset"
            }
            out
        } finally {
            inflater.end()
        }
    }
}

class ChunkEncoder(private val preferredCodec: CxpackCodec) {
    /**
     * Compresses [rawChunk] with [preferredCodec] and automatically falls back to
     * [CxpackCodec.STORE] when compression does not reduce size.
     */
    fun encode(rawChunk: ByteArray): EncodedChunk {
        if (preferredCodec == CxpackCodec.STORE || rawChunk.isEmpty()) {
            return EncodedChunk(CxpackCodec.STORE, rawChunk)
        }
        val candidate = when (preferredCodec) {
            CxpackCodec.LZ4 -> Lz4BlockCodec.compress(rawChunk)
            CxpackCodec.DEFLATE -> DeflateCodec.compress(rawChunk)
            CxpackCodec.ZSTD -> DeflateCodec.compress(rawChunk) // fallback until native zstd-jni is bundled
            CxpackCodec.STORE -> rawChunk
        }
        return if (candidate.size < rawChunk.size) {
            EncodedChunk(preferredCodec, candidate)
        } else {
            EncodedChunk(CxpackCodec.STORE, rawChunk)
        }
    }
}

class ChunkDecoder {
    fun decode(codec: CxpackCodec, data: ByteArray, expectedUncompressedSize: Int): ByteArray =
        when (codec) {
            CxpackCodec.STORE -> {
                require(data.size == expectedUncompressedSize) {
                    "STORE chunk size mismatch: expected $expectedUncompressedSize, got ${data.size}"
                }
                data
            }
            CxpackCodec.LZ4 -> Lz4BlockCodec.decompress(data, expectedUncompressedSize)
            CxpackCodec.DEFLATE -> DeflateCodec.decompress(data, expectedUncompressedSize)
            CxpackCodec.ZSTD -> throw UnsupportedOperationException(
                "Zstd native decoder is not bundled in this build; archive uses reserved codec ID 3"
            )
        }
}
