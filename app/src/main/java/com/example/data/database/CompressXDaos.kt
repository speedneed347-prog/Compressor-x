package com.example.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CompressedArchiveDao {
    @Query("SELECT * FROM compressed_archives ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<CompressedArchiveEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(archive: CompressedArchiveEntity)

    @Query("DELETE FROM compressed_archives WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM compressed_archives WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CompressedArchiveEntity?
}

@Dao
interface TransferSessionDao {
    @Query("SELECT * FROM transfer_sessions ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<TransferSessionEntity>>

    @Query("SELECT * FROM transfer_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getById(sessionId: String): TransferSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: TransferSessionEntity)

    @Query(
        "UPDATE transfer_sessions SET status = :status, verifiedChunks = :verifiedChunks, " +
            "errorMessage = :errorMessage, updatedAtMs = :updatedAtMs WHERE sessionId = :sessionId"
    )
    suspend fun updateProgress(
        sessionId: String,
        status: String,
        verifiedChunks: Int,
        errorMessage: String?,
        updatedAtMs: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM transfer_sessions WHERE sessionId = :sessionId")
    suspend fun deleteById(sessionId: String)
}

@Dao
interface TransferChunkDao {
    @Query("SELECT * FROM transfer_chunks WHERE sessionId = :sessionId ORDER BY chunkIndex ASC")
    suspend fun getChunksForSession(sessionId: String): List<TransferChunkEntity>

    @Query("SELECT chunkIndex FROM transfer_chunks WHERE sessionId = :sessionId AND verified = 1 ORDER BY chunkIndex ASC")
    suspend fun getVerifiedChunkIndices(sessionId: String): List<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChunk(chunk: TransferChunkEntity)

    @Query("SELECT COUNT(*) FROM transfer_chunks WHERE sessionId = :sessionId AND verified = 1")
    suspend fun countVerified(sessionId: String): Int
}
