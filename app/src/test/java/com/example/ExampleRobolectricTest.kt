package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.database.CompressXDatabase
import com.example.data.database.CompressXRepository
import com.example.data.database.TransferSessionEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Pinned to 36 for Robolectric 4.16.1 compatibility
class ExampleRobolectricTest {

    @Test
    fun `app name matches CompressX`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("CompressX", context.getString(R.string.app_name))
    }

    @Test
    fun `resumable transfer chunk recovery resumes from first missing chunk`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CompressXDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = CompressXRepository(db.archiveDao(), db.transferSessionDao(), db.transferChunkDao())
            val sessionId = "sess-resume-01"
            repo.upsertSession(
                TransferSessionEntity(
                    sessionId = sessionId,
                    direction = "RECEIVE",
                    tier = "LAN_DIRECT",
                    peerName = "Pixel 9",
                    fileName = "backup.cxpack",
                    filePath = "/tmp/backup.cxpack",
                    totalSizeBytes = 256 * 1024L,
                    chunkSizeBytes = 64 * 1024,
                    totalChunks = 4,
                    verifiedChunks = 0,
                    expectedSha256Hex = "abc",
                    sasCode = "4821",
                    status = "PAUSED"
                )
            )
            // Simulate chunks 0 and 1 verified before disconnect
            repo.markChunkVerified(sessionId, 0, 0L, 65536, "sha0")
            repo.markChunkVerified(sessionId, 1, 65536L, 65536, "sha1")

            assertEquals(2, repo.firstMissingChunkIndex(sessionId, 4))
            assertEquals(setOf(0, 1), repo.getVerifiedChunkSet(sessionId))

            repo.markChunkVerified(sessionId, 2, 131072L, 65536, "sha2")
            repo.markChunkVerified(sessionId, 3, 196608L, 65536, "sha3")
            assertEquals(4, repo.firstMissingChunkIndex(sessionId, 4))
        } finally {
            db.close()
        }
    }
}
