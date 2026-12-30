package com.example.engine.cxpack

enum class CxpackCodec(val id: Byte, val label: String) {
    STORE(0, "Store"),
    LZ4(1, "LZ4 Fast"),
    DEFLATE(2, "Deflate-9"),
    ZSTD(3, "Zstd (Reserved)");

    companion object {
        fun fromId(id: Byte): CxpackCodec =
            entries.firstOrNull { it.id == id }
                ?: throw IllegalArgumentException("Unsupported .cxpack codec ID: $id")
    }
}

object CxpackConstants {
    val MAGIC: ByteArray = "CXPACK01".toByteArray(Charsets.US_ASCII)
    val FOOTER_MAGIC: ByteArray = "CXEND001".toByteArray(Charsets.US_ASCII)
    const val FORMAT_VERSION: Int = 1

    const val FLAG_ENCRYPTED: Int = 0x0001
    const val FLAG_DEDUP: Int = 0x0002

    const val MAX_STRING_BYTES: Int = 4096
    const val MAX_CHUNK_COUNT: Int = 2_000_000
    const val MAX_CHUNK_SIZE_BYTES: Int = 4 * 1024 * 1024
    const val FOOTER_SIZE_BYTES: Int = 8 + 32 + 8 // tableOffset + globalSha256 + footerMagic
    const val CHUNK_ENTRY_SIZE_BYTES: Int = 8 + 4 + 4 + 4 + 1 + 32 // 53 bytes
}

data class CxpackHeader(
    val version: Int,
    val flags: Int,
    val defaultCodec: CxpackCodec,
    val originalFileName: String,
    val mimeType: String,
    val originalSizeBytes: Long,
    val createdAtMs: Long,
    val encryptionSalt: ByteArray? = null,
    val encryptionIterations: Int = 0
) {
    val isEncrypted: Boolean get() = (flags and CxpackConstants.FLAG_ENCRYPTED) != 0
    val isDedupEnabled: Boolean get() = (flags and CxpackConstants.FLAG_DEDUP) != 0
}

data class CxpackChunkEntry(
    val index: Int,
    val offsetBytes: Long,
    val compressedSize: Int,
    val uncompressedSize: Int,
    val dedupRefIndex: Int, // -1 if unique stored payload, otherwise earlier canonical chunk index
    val codec: CxpackCodec,
    val sha256: ByteArray
)

data class CxpackPackResult(
    val originalSizeBytes: Long,
    val archiveSizeBytes: Long,
    val chunkCount: Int,
    val uniqueChunks: Int,
    val dedupHits: Int,
    val dedupSavedBytes: Long,
    val globalSha256Hex: String,
    val isEncrypted: Boolean
)

data class CxpackVerifyResult(
    val isValid: Boolean,
    val header: CxpackHeader,
    val chunkCount: Int,
    val verifiedChunks: Int,
    val globalSha256Hex: String,
    val errorMessage: String? = null
)

class CxpackFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)
