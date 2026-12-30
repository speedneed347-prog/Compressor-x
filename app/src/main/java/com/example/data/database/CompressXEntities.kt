package com.example.data.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "compressed_archives")
data class CompressedArchiveEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val filePath: String,
    val mode: String, // "cxpack_deflate", "cxpack_lz4", "cxpack_store", "video_transcode", "pdf_optimize"
    val originalSizeBytes: Long,
    val outputSizeBytes: Long,
    val sha256Hex: String,
    val chunkCount: Int,
    val dedupHits: Int,
    val dedupSavedBytes: Long,
    val isEncrypted: Boolean,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "transfer_sessions")
data class TransferSessionEntity(
    @PrimaryKey val sessionId: String,
    val direction: String, // "SEND" or "RECEIVE"
    val tier: String, // "LAN_DIRECT", "WIFI_DIRECT", "BROWSER_PORTAL", "REMOTE_WEBRTC"
    val peerName: String,
    val fileName: String,
    val filePath: String,
    val totalSizeBytes: Long,
    val chunkSizeBytes: Int,
    val totalChunks: Int,
    val verifiedChunks: Int,
    val expectedSha256Hex: String,
    val sasCode: String,
    val status: String, // "PENDING_APPROVAL", "IN_PROGRESS", "PAUSED", "VERIFYING", "COMPLETED", "FAILED", "CANCELLED"
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "transfer_chunks",
    primaryKeys = ["sessionId", "chunkIndex"],
    foreignKeys = [
        ForeignKey(
            entity = TransferSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId")]
)
data class TransferChunkEntity(
    val sessionId: String,
    val chunkIndex: Int,
    val offsetBytes: Long,
    val lengthBytes: Int,
    val sha256Hex: String,
    val verified: Boolean,
    val verifiedAtMs: Long = System.currentTimeMillis()
)
