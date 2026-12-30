package com.example.engine.dedup

import com.example.core.common.AppConstants
import com.example.core.common.Hashing
import java.io.InputStream

/**
 * Deterministic Gear-hash FastCDC (Content-Defined Chunking) implementation.
 * Uses a bounded sliding buffer (<= maxChunkSize, hard-capped below 4 MB) so
 * multi-GB streams stay flat in RAM.
 */
class FastCdcChunker(
    val minChunkSize: Int = DEFAULT_MIN_CHUNK,
    val avgChunkSize: Int = DEFAULT_AVG_CHUNK,
    val maxChunkSize: Int = DEFAULT_MAX_CHUNK
) {
    init {
        require(minChunkSize in 1024..maxChunkSize) { "minChunkSize must be in 1024..maxChunkSize" }
        require(maxChunkSize <= AppConstants.MAX_STREAM_BUFFER_BYTES) {
            "maxChunkSize exceeds bounded stream buffer limit"
        }
        require(avgChunkSize in minChunkSize..maxChunkSize) {
            "avgChunkSize must be between min and max"
        }
    }

    private val maskSmall: Long = maskForTarget(avgChunkSize * 2)
    private val maskLarge: Long = maskForTarget(maxOf(minChunkSize, avgChunkSize / 2))

    fun chunkStream(
        input: InputStream,
        onChunk: (data: ByteArray, length: Int) -> Unit
    ): Long {
        val window = ByteArray(maxChunkSize)
        var buffered = 0
        var totalBytes = 0L

        while (true) {
            while (buffered < maxChunkSize) {
                val read = input.read(window, buffered, maxChunkSize - buffered)
                if (read <= 0) break
                buffered += read
            }
            if (buffered == 0) break

            val cutPoint = findCutPoint(window, buffered)
            val chunk = window.copyOfRange(0, cutPoint)
            onChunk(chunk, cutPoint)
            totalBytes += cutPoint

            val remaining = buffered - cutPoint
            if (remaining > 0) {
                System.arraycopy(window, cutPoint, window, 0, remaining)
            }
            buffered = remaining
        }
        return totalBytes
    }

    internal fun findCutPoint(buffer: ByteArray, length: Int): Int {
        if (length <= minChunkSize) return length
        val maxPos = minOf(length, maxChunkSize)
        val midPos = minOf(avgChunkSize, maxPos)
        var fp = 0L

        // Normalized region 1: stricter mask before avgChunkSize prevents overly tiny chunks.
        var i = minChunkSize
        while (i < midPos) {
            fp = (fp shl 1) + GEAR_TABLE[buffer[i].toInt() and 0xFF]
            if ((fp and maskSmall) == 0L) return i + 1
            i++
        }

        // Normalized region 2: looser mask after avgChunkSize converges toward target mean.
        while (i < maxPos) {
            fp = (fp shl 1) + GEAR_TABLE[buffer[i].toInt() and 0xFF]
            if ((fp and maskLarge) == 0L) return i + 1
            i++
        }
        return maxPos
    }

    companion object {
        const val DEFAULT_MIN_CHUNK = 16 * 1024
        const val DEFAULT_AVG_CHUNK = 64 * 1024
        const val DEFAULT_MAX_CHUNK = 256 * 1024

        private fun maskForTarget(target: Int): Long {
            val bits = Integer.SIZE - Integer.numberOfLeadingZeros(target.coerceAtLeast(2) - 1)
            return ((1L shl bits.coerceIn(4, 24)) - 1L)
        }

        /** Deterministic 256-entry 64-bit Gear table generated via SplitMix64. */
        private val GEAR_TABLE: LongArray = LongArray(256) { index ->
            var z = (index.toLong() + 1L) * -0x61c8864680b583ebL
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            z xor (z ushr 31)
        }
    }
}

/**
 * Tracks SHA-256 hashes of canonical chunks seen within a container stream
 * to eliminate duplicate chunk payloads.
 */
class ChunkDeduplicator {
    private val hashToIndex = HashMap<String, Int>()
    var dedupHits: Int = 0
        private set
    var dedupSavedBytes: Long = 0L
        private set

    fun lookupOrRegister(chunkIndex: Int, sha256Bytes: ByteArray, rawLength: Int): Int {
        val key = Hashing.bytesToHex(sha256Bytes)
        val existing = hashToIndex[key]
        if (existing != null) {
            dedupHits++
            dedupSavedBytes += rawLength
            return existing
        }
        hashToIndex[key] = chunkIndex
        return -1
    }

    fun uniqueChunkCount(): Int = hashToIndex.size
}
