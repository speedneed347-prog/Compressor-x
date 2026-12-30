package com.example.engine.cxpack

import com.example.core.common.Hashing
import com.example.core.security.AesGcmCipher
import com.example.core.security.PathSanitizer
import com.example.engine.compression.ChunkDecoder
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.AEADBadTagException

/**
 * Strict bounds-checked `.cxpack` reader & integrity verifier.
 * Safely rejects truncated archives, invalid magic bytes, oversized allocations,
 * out-of-bounds offsets, invalid dedup references, wrong passwords, and hash mismatches.
 */
class ContainerReader(private val decoder: ChunkDecoder = ChunkDecoder()) {

    fun inspect(file: File): Pair<CxpackHeader, String> {
        val (header, _, footerSha) = readMetadata(file)
        return header to Hashing.bytesToHex(footerSha)
    }

    fun verify(
        archiveFile: File,
        password: CharArray? = null,
        onProgress: (verifiedChunks: Int, totalChunks: Int) -> Unit = { _, _ -> }
    ): CxpackVerifyResult {
        val (header, entries, footerSha) = readMetadata(archiveFile)
        val encKey = deriveOptionalKey(header, password)
        val globalDigest = MessageDigest.getInstance("SHA-256")
        var verified = 0

        RandomAccessFile(archiveFile, "r").use { raf ->
            for (entry in entries) {
                val decoded = readAndVerifyChunk(raf, header, entries, entry, encKey)
                globalDigest.update(decoded)
                verified++
                onProgress(verified, entries.size)
            }
        }

        val computed = globalDigest.digest()
        val matches = Hashing.constantTimeEquals(computed, footerSha)
        return CxpackVerifyResult(
            isValid = matches,
            header = header,
            chunkCount = entries.size,
            verifiedChunks = verified,
            globalSha256Hex = Hashing.bytesToHex(computed),
            errorMessage = if (matches) null else "Global SHA-256 checksum mismatch"
        )
    }

    /**
     * Extracts [archiveFile] into [outputDir] with canonical path confinement,
     * verifying every chunk SHA-256 and the global SHA-256 before moving into place.
     */
    fun extract(
        archiveFile: File,
        outputDir: File,
        password: CharArray? = null,
        onProgress: (verifiedChunks: Int, totalChunks: Int) -> Unit = { _, _ -> }
    ): File {
        val (header, entries, footerSha) = readMetadata(archiveFile)
        outputDir.mkdirs()
        val finalTarget = PathSanitizer.resolveConfined(outputDir, header.originalFileName, "extracted_file")
        val tempFile = File(outputDir, ".${finalTarget.name}.extract.tmp")
        val encKey = deriveOptionalKey(header, password)
        val globalDigest = MessageDigest.getInstance("SHA-256")

        try {
            RandomAccessFile(archiveFile, "r").use { raf ->
                FileOutputStream(tempFile).use { fos ->
                    val bos = BufferedOutputStream(fos, 64 * 1024)
                    for (i in entries.indices) {
                        val decoded = readAndVerifyChunk(raf, header, entries, entries[i], encKey)
                        globalDigest.update(decoded)
                        bos.write(decoded)
                        onProgress(i + 1, entries.size)
                    }
                    bos.flush()
                    fos.fd.sync()
                }
            }

            val computed = globalDigest.digest()
            if (!Hashing.constantTimeEquals(computed, footerSha)) {
                throw CxpackFormatException("Archive global SHA-256 verification failed")
            }

            if (finalTarget.exists()) finalTarget.delete()
            if (!tempFile.renameTo(finalTarget)) {
                tempFile.copyTo(finalTarget, overwrite = true)
                tempFile.delete()
            }
            return finalTarget
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    private fun deriveOptionalKey(header: CxpackHeader, password: CharArray?): ByteArray? {
        if (!header.isEncrypted) return null
        if (password == null || password.isEmpty()) {
            throw CxpackFormatException("Password required to open encrypted .cxpack archive")
        }
        val salt = header.encryptionSalt ?: throw CxpackFormatException("Missing encryption salt in header")
        if (header.encryptionIterations !in 10_000..1_000_000) {
            throw CxpackFormatException("Invalid PBKDF2 iteration count in header")
        }
        return AesGcmCipher.deriveKeyFromPassword(password, salt, header.encryptionIterations)
    }

    private fun readAndVerifyChunk(
        raf: RandomAccessFile,
        header: CxpackHeader,
        allEntries: List<CxpackChunkEntry>,
        entry: CxpackChunkEntry,
        encKey: ByteArray?
    ): ByteArray {
        val canonicalEntry = if (entry.dedupRefIndex >= 0) {
            if (entry.dedupRefIndex >= entry.index || entry.dedupRefIndex >= allEntries.size) {
                throw CxpackFormatException("Invalid dedup reference index ${entry.dedupRefIndex} at chunk ${entry.index}")
            }
            allEntries[entry.dedupRefIndex]
        } else {
            entry
        }

        if (canonicalEntry.dedupRefIndex >= 0) {
            throw CxpackFormatException("Chained dedup reference rejected at chunk ${entry.index}")
        }
        if (canonicalEntry.compressedSize < 0 || canonicalEntry.compressedSize > CxpackConstants.MAX_CHUNK_SIZE_BYTES + 1024) {
            throw CxpackFormatException("Compressed chunk size out of safe bounds at chunk ${canonicalEntry.index}")
        }
        if (canonicalEntry.uncompressedSize < 0 || canonicalEntry.uncompressedSize > CxpackConstants.MAX_CHUNK_SIZE_BYTES) {
            throw CxpackFormatException("Uncompressed chunk size out of safe bounds at chunk ${canonicalEntry.index}")
        }
        val fileLen = raf.length()
        if (canonicalEntry.offsetBytes < 0 || canonicalEntry.offsetBytes + canonicalEntry.compressedSize > fileLen - CxpackConstants.FOOTER_SIZE_BYTES) {
            throw CxpackFormatException("Chunk offset exceeds container bounds at chunk ${canonicalEntry.index}")
        }

        val payload = ByteArray(canonicalEntry.compressedSize)
        raf.seek(canonicalEntry.offsetBytes)
        raf.readFully(payload)

        val compressedBytes = if (header.isEncrypted) {
            val nonce = AesGcmCipher.counterNonce(0x4358504B, canonicalEntry.index.toLong())
            val aad = ByteBuffer.allocate(8)
                .putInt(canonicalEntry.index)
                .putInt(canonicalEntry.uncompressedSize)
                .array()
            try {
                AesGcmCipher.decrypt(payload, encKey!!, nonce, aad)
            } catch (e: AEADBadTagException) {
                throw CxpackFormatException("Decryption failed (wrong password or tampered chunk ${canonicalEntry.index})", e)
            }
        } else {
            payload
        }

        val decoded = try {
            decoder.decode(canonicalEntry.codec, compressedBytes, canonicalEntry.uncompressedSize)
        } catch (e: Exception) {
            throw CxpackFormatException("Failed decoding chunk ${canonicalEntry.index}: ${e.message}", e)
        }

        val actualSha = Hashing.sha256Bytes(decoded)
        if (!Hashing.constantTimeEquals(actualSha, entry.sha256)) {
            throw CxpackFormatException("Chunk SHA-256 mismatch at chunk ${entry.index}")
        }
        return decoded
    }

    private fun readMetadata(file: File): Triple<CxpackHeader, List<CxpackChunkEntry>, ByteArray> {
        if (!file.exists() || !file.isFile) {
            throw CxpackFormatException("Archive file does not exist")
        }
        val fileSize = file.length()
        val minSize = CxpackConstants.MAGIC.size + 2 + 2 + 1 + 2 + 2 + 8 + 8 + 4 + CxpackConstants.FOOTER_SIZE_BYTES
        if (fileSize < minSize) {
            throw CxpackFormatException("File too small to be a valid .cxpack container")
        }

        RandomAccessFile(file, "r").use { raf ->
            // 1. Validate footer first to locate chunk table cleanly.
            raf.seek(fileSize - CxpackConstants.FOOTER_SIZE_BYTES)
            val tableOffset = raf.readLong()
            val footerSha = ByteArray(32).also { raf.readFully(it) }
            val footerMagic = ByteArray(8).also { raf.readFully(it) }
            if (!footerMagic.contentEquals(CxpackConstants.FOOTER_MAGIC)) {
                throw CxpackFormatException("Invalid .cxpack footer magic")
            }
            if (tableOffset < 0 || tableOffset > fileSize - CxpackConstants.FOOTER_SIZE_BYTES - 4) {
                throw CxpackFormatException("Corrupted chunk table offset")
            }

            // 2. Validate header.
            raf.seek(0L)
            val magic = ByteArray(8).also { raf.readFully(it) }
            if (!magic.contentEquals(CxpackConstants.MAGIC)) {
                throw CxpackFormatException("Invalid .cxpack magic header")
            }
            val version = raf.readUnsignedShort()
            if (version != CxpackConstants.FORMAT_VERSION) {
                throw CxpackFormatException("Unsupported .cxpack version: $version")
            }
            val flags = raf.readUnsignedShort()
            val defaultCodec = try {
                CxpackCodec.fromId(raf.readByte())
            } catch (e: Exception) {
                throw CxpackFormatException("Unknown codec in .cxpack header", e)
            }

            val nameLen = raf.readUnsignedShort()
            if (nameLen > CxpackConstants.MAX_STRING_BYTES || raf.filePointer + nameLen > tableOffset) {
                throw CxpackFormatException("Filename length exceeds safe bounds")
            }
            val rawName = ByteArray(nameLen).also { raf.readFully(it) }.toString(Charsets.UTF_8)
            val safeName = PathSanitizer.sanitizeFilename(rawName, "extracted_file")

            val mimeLen = raf.readUnsignedShort()
            if (mimeLen > CxpackConstants.MAX_STRING_BYTES || raf.filePointer + mimeLen > tableOffset) {
                throw CxpackFormatException("MIME length exceeds safe bounds")
            }
            val mimeType = ByteArray(mimeLen).also { raf.readFully(it) }.toString(Charsets.UTF_8)

            val originalSize = raf.readLong()
            if (originalSize < 0) throw CxpackFormatException("Negative original file size in header")
            val createdAtMs = raf.readLong()

            var salt: ByteArray? = null
            var iterations = 0
            if ((flags and CxpackConstants.FLAG_ENCRYPTED) != 0) {
                if (raf.filePointer + 20 > tableOffset) {
                    throw CxpackFormatException("Truncated encryption header")
                }
                salt = ByteArray(16).also { raf.readFully(it) }
                iterations = raf.readInt()
            }
            val dataStart = raf.filePointer

            // 3. Read and validate chunk table.
            raf.seek(tableOffset)
            val chunkCount = raf.readInt()
            if (chunkCount < 0 || chunkCount > CxpackConstants.MAX_CHUNK_COUNT) {
                throw CxpackFormatException("Invalid chunk count: $chunkCount")
            }
            val expectedTableBytes = 4L + chunkCount.toLong() * CxpackConstants.CHUNK_ENTRY_SIZE_BYTES
            if (tableOffset + expectedTableBytes != fileSize - CxpackConstants.FOOTER_SIZE_BYTES) {
                throw CxpackFormatException("Chunk table size mismatch (truncated or trailing garbage)")
            }

            val entries = ArrayList<CxpackChunkEntry>(minOf(chunkCount, 1024))
            for (i in 0 until chunkCount) {
                val offset = raf.readLong()
                val compSize = raf.readInt()
                val uncompSize = raf.readInt()
                val dedupRef = raf.readInt()
                val codec = try {
                    CxpackCodec.fromId(raf.readByte())
                } catch (e: Exception) {
                    throw CxpackFormatException("Invalid codec in chunk table entry $i", e)
                }
                val sha = ByteArray(32).also { raf.readFully(it) }

                if (dedupRef == -1) {
                    if (offset < dataStart || offset + compSize > tableOffset) {
                        throw CxpackFormatException("Chunk $i payload offset escapes data region")
                    }
                } else if (dedupRef < 0 || dedupRef >= i) {
                    throw CxpackFormatException("Invalid dedup ref $dedupRef at chunk $i")
                }

                entries.add(
                    CxpackChunkEntry(
                        index = i,
                        offsetBytes = offset,
                        compressedSize = compSize,
                        uncompressedSize = uncompSize,
                        dedupRefIndex = dedupRef,
                        codec = codec,
                        sha256 = sha
                    )
                )
            }

            val header = CxpackHeader(
                version = version,
                flags = flags,
                defaultCodec = defaultCodec,
                originalFileName = safeName,
                mimeType = mimeType,
                originalSizeBytes = originalSize,
                createdAtMs = createdAtMs,
                encryptionSalt = salt,
                encryptionIterations = iterations
            )
            return Triple(header, entries, footerSha)
        }
    }
}

object IntegrityVerifier {
    fun verifyContainer(file: File, password: CharArray? = null): CxpackVerifyResult =
        ContainerReader().verify(file, password)
}
