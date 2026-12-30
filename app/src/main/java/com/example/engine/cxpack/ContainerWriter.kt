package com.example.engine.cxpack

import com.example.core.common.Hashing
import com.example.core.security.AesGcmCipher
import com.example.core.security.PathSanitizer
import com.example.engine.compression.ChunkEncoder
import com.example.engine.dedup.ChunkDeduplicator
import com.example.engine.dedup.FastCdcChunker
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Streaming `.cxpack` container writer supporting FastCDC content-defined chunking,
 * SHA-256 deduplication, per-chunk compression, optional AES-256-GCM encryption,
 * and full global SHA-256 footer integrity checksum.
 */
class ContainerWriter(
    private val chunker: FastCdcChunker = FastCdcChunker()
) {
    fun write(
        input: InputStream,
        outputFile: File,
        originalFileName: String,
        mimeType: String,
        expectedOriginalSize: Long,
        codec: CxpackCodec = CxpackCodec.DEFLATE,
        enableDedup: Boolean = true,
        password: CharArray? = null,
        onProgress: (processedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): CxpackPackResult {
        val safeName = PathSanitizer.sanitizeFilename(originalFileName, "packed_file")
        val nameBytes = safeName.toByteArray(Charsets.UTF_8).take(CxpackConstants.MAX_STRING_BYTES).toByteArray()
        val mimeBytes = mimeType.ifBlank { "application/octet-stream" }
            .toByteArray(Charsets.UTF_8).take(CxpackConstants.MAX_STRING_BYTES).toByteArray()

        val encrypt = password != null && password.isNotEmpty()
        val salt = if (encrypt) AesGcmCipher.randomBytes(16) else null
        val iterations = if (encrypt) AesGcmCipher.DEFAULT_PBKDF2_ITERATIONS else 0
        val encKey = if (encrypt) AesGcmCipher.deriveKeyFromPassword(password!!, salt!!, iterations) else null

        var flags = 0
        if (encrypt) flags = flags or CxpackConstants.FLAG_ENCRYPTED
        if (enableDedup) flags = flags or CxpackConstants.FLAG_DEDUP

        val tempFile = File(outputFile.parentFile ?: File("."), ".${outputFile.name}.tmp")
        val encoder = ChunkEncoder(codec)
        val deduplicator = ChunkDeduplicator()
        val globalDigest = MessageDigest.getInstance("SHA-256")
        val entries = ArrayList<CxpackChunkEntry>()
        var currentOffset = 0L
        var actualOriginalSize = 0L
        var globalShaHexHolder = ""

        try {
            FileOutputStream(tempFile).use { fos ->
                val bos = BufferedOutputStream(fos, 64 * 1024)
                val dos = DataOutputStream(bos)

                // Header
                dos.write(CxpackConstants.MAGIC)
                currentOffset += CxpackConstants.MAGIC.size
                dos.writeShort(CxpackConstants.FORMAT_VERSION)
                currentOffset += 2
                dos.writeShort(flags)
                currentOffset += 2
                dos.writeByte(codec.id.toInt())
                currentOffset += 1

                dos.writeShort(nameBytes.size)
                dos.write(nameBytes)
                currentOffset += 2 + nameBytes.size

                dos.writeShort(mimeBytes.size)
                dos.write(mimeBytes)
                currentOffset += 2 + mimeBytes.size

                dos.writeLong(expectedOriginalSize.coerceAtLeast(0L))
                currentOffset += 8
                dos.writeLong(System.currentTimeMillis())
                currentOffset += 8

                if (encrypt) {
                    dos.write(salt!!)
                    dos.writeInt(iterations)
                    currentOffset += 20
                }

                // Stream chunks with bounded memory.
                var chunkIndex = 0
                chunker.chunkStream(input) { rawChunk, length ->
                    globalDigest.update(rawChunk, 0, length)
                    actualOriginalSize += length

                    val chunkSha = Hashing.sha256Bytes(rawChunk, 0, length)
                    val dedupRef = if (enableDedup) {
                        deduplicator.lookupOrRegister(chunkIndex, chunkSha, length)
                    } else {
                        -1
                    }

                    if (dedupRef >= 0) {
                        entries.add(
                            CxpackChunkEntry(
                                index = chunkIndex,
                                offsetBytes = 0L,
                                compressedSize = 0,
                                uncompressedSize = length,
                                dedupRefIndex = dedupRef,
                                codec = CxpackCodec.STORE,
                                sha256 = chunkSha
                            )
                        )
                    } else {
                        val payload = if (length == rawChunk.size) rawChunk else rawChunk.copyOf(length)
                        val encoded = encoder.encode(payload)
                        val storedBytes = if (encKey != null) {
                            val nonce = AesGcmCipher.counterNonce(0x4358504B, chunkIndex.toLong())
                            val aad = ByteBuffer.allocate(8)
                                .putInt(chunkIndex)
                                .putInt(length)
                                .array()
                            AesGcmCipher.encrypt(encoded.data, encKey, nonce, aad).ciphertext
                        } else {
                            encoded.data
                        }

                        dos.write(storedBytes)
                        entries.add(
                            CxpackChunkEntry(
                                index = chunkIndex,
                                offsetBytes = currentOffset,
                                compressedSize = storedBytes.size,
                                uncompressedSize = length,
                                dedupRefIndex = -1,
                                codec = encoded.codec,
                                sha256 = chunkSha
                            )
                        )
                        currentOffset += storedBytes.size
                    }

                    chunkIndex++
                    onProgress(actualOriginalSize, maxOf(expectedOriginalSize, actualOriginalSize))
                }

                // Chunk Table
                val tableOffset = currentOffset
                dos.writeInt(entries.size)
                currentOffset += 4
                for (entry in entries) {
                    dos.writeLong(entry.offsetBytes)
                    dos.writeInt(entry.compressedSize)
                    dos.writeInt(entry.uncompressedSize)
                    dos.writeInt(entry.dedupRefIndex)
                    dos.writeByte(entry.codec.id.toInt())
                    dos.write(entry.sha256)
                    currentOffset += CxpackConstants.CHUNK_ENTRY_SIZE_BYTES
                }

                // Footer
                val globalSha = globalDigest.digest()
                dos.writeLong(tableOffset)
                dos.write(globalSha)
                dos.write(CxpackConstants.FOOTER_MAGIC)
                dos.flush()

                // Atomically commit finished archive.
                fos.fd.sync()
                globalShaHexHolder = Hashing.bytesToHex(globalSha)
            }

            if (outputFile.exists()) outputFile.delete()
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }

            return CxpackPackResult(
                originalSizeBytes = actualOriginalSize,
                archiveSizeBytes = outputFile.length(),
                chunkCount = entries.size,
                uniqueChunks = if (enableDedup) deduplicator.uniqueChunkCount() else entries.size,
                dedupHits = deduplicator.dedupHits,
                dedupSavedBytes = deduplicator.dedupSavedBytes,
                globalSha256Hex = globalShaHexHolder,
                isEncrypted = encrypt
            )
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }
}
