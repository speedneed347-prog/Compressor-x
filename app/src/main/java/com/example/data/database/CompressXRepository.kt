package com.example.data.database

import kotlinx.coroutines.flow.Flow

class CompressXRepository(
    private val archiveDao: CompressedArchiveDao,
    private val sessionDao: TransferSessionDao,
    private val chunkDao: TransferChunkDao
) {
    val archives: Flow<List<CompressedArchiveEntity>> = archiveDao.observeAll()
    val transferSessions: Flow<List<TransferSessionEntity>> = sessionDao.observeAll()

    suspend fun saveArchive(archive: CompressedArchiveEntity) = archiveDao.upsert(archive)
    suspend fun deleteArchive(id: String) = archiveDao.deleteById(id)
    suspend fun getArchive(id: String): CompressedArchiveEntity? = archiveDao.getById(id)

    suspend fun upsertSession(session: TransferSessionEntity) = sessionDao.upsert(session)
    suspend fun getSession(sessionId: String): TransferSessionEntity? = sessionDao.getById(sessionId)
    suspend fun deleteSession(sessionId: String) = sessionDao.deleteById(sessionId)

    suspend fun markChunkVerified(
        sessionId: String,
        chunkIndex: Int,
        offsetBytes: Long,
        lengthBytes: Int,
        sha256Hex: String
    ): Int {
        chunkDao.upsertChunk(
            TransferChunkEntity(
                sessionId = sessionId,
                chunkIndex = chunkIndex,
                offsetBytes = offsetBytes,
                lengthBytes = lengthBytes,
                sha256Hex = sha256Hex,
                verified = true
            )
        )
        val count = chunkDao.countVerified(sessionId)
        sessionDao.updateProgress(sessionId, "IN_PROGRESS", count, null)
        return count
    }

    suspend fun getVerifiedChunkSet(sessionId: String): Set<Int> =
        chunkDao.getVerifiedChunkIndices(sessionId).toSet()

    suspend fun firstMissingChunkIndex(sessionId: String, totalChunks: Int): Int {
        val verified = getVerifiedChunkSet(sessionId)
        for (i in 0 until totalChunks) {
            if (i !in verified) return i
        }
        return totalChunks
    }

    suspend fun updateSessionStatus(
        sessionId: String,
        status: String,
        verifiedChunks: Int? = null,
        errorMessage: String? = null
    ) {
        val current = verifiedChunks ?: chunkDao.countVerified(sessionId)
        sessionDao.updateProgress(sessionId, status, current, errorMessage)
    }
}
