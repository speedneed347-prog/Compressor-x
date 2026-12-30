package com.example

import com.example.core.common.Base64Compat
import com.example.core.common.Hashing
import com.example.core.security.EcdhPairing
import com.example.core.security.PathSanitizer
import com.example.core.security.SignalCrypto
import com.example.core.storage.EntropyCalculator
import com.example.engine.compression.Lz4BlockCodec
import com.example.engine.cxpack.ContainerReader
import com.example.engine.cxpack.ContainerWriter
import com.example.engine.cxpack.CxpackCodec
import com.example.engine.cxpack.CxpackFormatException
import com.example.engine.dedup.ChunkDeduplicator
import com.example.engine.dedup.FastCdcChunker
import com.example.engine.pdf.SafePdfOptimizer
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CompressXCoreTests {

    @Test
    fun `fastcdc chunking deduplicates identical repeated blocks`() {
        val block = ByteArray(64 * 1024).also { java.util.Random(42L).nextBytes(it) }
        val payload = block + block + block
        val chunker = FastCdcChunker(minChunkSize = 4 * 1024, avgChunkSize = 8 * 1024, maxChunkSize = 32 * 1024)
        val dedup = ChunkDeduplicator()
        var idx = 0
        chunker.chunkStream(payload.inputStream()) { data, len ->
            val sha = Hashing.sha256Bytes(data, 0, len)
            dedup.lookupOrRegister(idx++, sha, len)
        }
        assertTrue("Expected dedup hits for repeated 64 KB block", dedup.dedupHits >= 1)
        assertTrue("Expected saved bytes > 0", dedup.dedupSavedBytes > 0L)
    }

    @Test
    fun `lz4 block codec round trip handles repetitive and binary data`() {
        val text = ("CompressX fast lossless block codec test. ").repeat(400).toByteArray(Charsets.UTF_8)
        val compressed = Lz4BlockCodec.compress(text)
        assertTrue("LZ4 should shrink repetitive text", compressed.size < text.size)
        val restored = Lz4BlockCodec.decompress(compressed, text.size)
        assertArrayEquals(text, restored)

        val random = ByteArray(1024).also { SecureRandom().nextBytes(it) }
        val compRand = Lz4BlockCodec.compress(random)
        assertArrayEquals(random, Lz4BlockCodec.decompress(compRand, random.size))
    }

    @Test
    fun `cxpack bit exact round trip across codecs and encryption`() {
        val tempDir = createTempDirectory("cxpack_test_").toFile()
        try {
            val unit = "AlphaBetaGammaDelta-0123456789\n".repeat(1024).toByteArray(Charsets.UTF_8)
            val sourceData = unit + unit // forces FastCDC duplicate chunks too
            val expectedSha = Hashing.sha256Hex(sourceData)

            val writer = ContainerWriter(
                FastCdcChunker(minChunkSize = 4 * 1024, avgChunkSize = 16 * 1024, maxChunkSize = 32 * 1024)
            )
            val reader = ContainerReader()

            for (codec in listOf(CxpackCodec.STORE, CxpackCodec.LZ4, CxpackCodec.DEFLATE)) {
                val archive = File(tempDir, "sample_${codec.name}.cxpack")
                val packRes = writer.write(
                    input = sourceData.inputStream(),
                    outputFile = archive,
                    originalFileName = "report.txt",
                    mimeType = "text/plain",
                    expectedOriginalSize = sourceData.size.toLong(),
                    codec = codec,
                    enableDedup = true
                )
                assertEquals(expectedSha, packRes.globalSha256Hex)
                assertTrue(reader.verify(archive).isValid)

                val outDir = File(tempDir, "out_${codec.name}")
                val extracted = reader.extract(archive, outDir)
                assertArrayEquals(sourceData, extracted.readBytes())
            }

            // Encrypted AES-256-GCM .cxpack round-trip + wrong password rejection
            val encArchive = File(tempDir, "secret.cxpack")
            val pw = "correct-horse-battery".toCharArray()
            writer.write(
                input = sourceData.inputStream(),
                outputFile = encArchive,
                originalFileName = "secret.txt",
                mimeType = "text/plain",
                expectedOriginalSize = sourceData.size.toLong(),
                codec = CxpackCodec.DEFLATE,
                enableDedup = true,
                password = pw
            )
            assertTrue(reader.verify(encArchive, pw).isValid)
            val extractedEnc = reader.extract(encArchive, File(tempDir, "out_enc"), pw)
            assertArrayEquals(sourceData, extractedEnc.readBytes())

            try {
                reader.verify(encArchive, "wrong-password".toCharArray())
                fail("Wrong password should throw CxpackFormatException")
            } catch (_: CxpackFormatException) {
                // expected
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `malformed and corrupted cxpack archives are safely rejected`() {
        val tempDir = createTempDirectory("cxpack_bad_").toFile()
        try {
            val reader = ContainerReader()

            // 1. Truncated file
            val truncated = File(tempDir, "tiny.cxpack").apply { writeBytes("CXPACK01".toByteArray()) }
            assertThrowsFormatException { reader.verify(truncated) }

            // 2. Corrupted payload byte
            val data = "Integrity check payload ".repeat(300).toByteArray()
            val good = File(tempDir, "good.cxpack")
            ContainerWriter().write(data.inputStream(), good, "a.txt", "text/plain", data.size.toLong(), CxpackCodec.STORE)
            val tampered = File(tempDir, "tampered.cxpack")
            good.copyTo(tampered, overwrite = true)
            RandomAccessFile(tampered, "rw").use { raf ->
                raf.seek(64L)
                val b = raf.readByte().toInt()
                raf.seek(64L)
                raf.writeByte(b xor 0xFF)
            }
            assertThrowsFormatException { reader.verify(tampered) }

            // 3. Corrupted footer magic
            val badFooter = File(tempDir, "badfooter.cxpack")
            good.copyTo(badFooter, overwrite = true)
            RandomAccessFile(badFooter, "rw").use { raf ->
                raf.seek(raf.length() - 2)
                raf.writeByte(0x00)
            }
            assertThrowsFormatException { reader.verify(badFooter) }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `path sanitizer blocks traversal and null bytes`() {
        val tempDir = createTempDirectory("sanitize_test_").toFile()
        try {
            val maliciousNames = listOf(
                "../../etc/passwd",
                "..\\..\\Windows\\System32\\cmd.exe",
                "/absolute/path/file.txt",
                "bad\u0000name.txt",
                "C:\\secret\\key.pem"
            )
            for (bad in maliciousNames) {
                assertTrue("Expected traversal flag for: $bad", PathSanitizer.isTraversalAttempt(bad))
                try {
                    PathSanitizer.resolveConfined(tempDir, bad)
                    fail("Should reject unsafe filename: $bad")
                } catch (_: SecurityException) {
                    // expected
                }
            }
            val safe = PathSanitizer.resolveConfined(tempDir, "photo_2026.jpg")
            assertEquals("photo_2026.jpg", safe.name)
            assertTrue(safe.canonicalPath.startsWith(tempDir.canonicalPath + File.separator))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `ecdh pairing produces identical session keys and 4 digit sas code`() {
        val alice = EcdhPairing()
        val bob = EcdhPairing()
        val token = "0123456789abcdef0123456789abcdef"

        val aliceSession = alice.deriveSessionSecrets(bob.publicKeyBytes, token)
        val bobSession = bob.deriveSessionSecrets(alice.publicKeyBytes, token)

        assertArrayEquals(aliceSession.sessionKey, bobSession.sessionKey)
        assertEquals(aliceSession.sasCode, bobSession.sasCode)
        assertEquals(4, aliceSession.sasCode.length)
        assertTrue(aliceSession.sasCode.all { it.isDigit() })
    }

    @Test
    fun `encrypted mqtt signaling payload round trip and opaque ciphertext`() {
        val pin = "482913"
        val secretSdp = "v=0\r\no=- 12345 2 IN IP4 203.0.113.9\r\n"
        val sealed = SignalCrypto.seal("offer", "sender-a", secretSdp, pin)

        assertFalse("Public broker must never see plaintext SDP", sealed.contains("203.0.113.9"))
        assertFalse("Public broker must never see plaintext sender id", sealed.contains("sender-a"))
        assertTrue(SignalCrypto.deriveTopic(pin).startsWith("cx/v1/"))

        val opened = SignalCrypto.open(sealed, pin)
        assertEquals("offer", opened.type)
        assertEquals("sender-a", opened.senderId)
        assertEquals(secretSdp, opened.payloadJson)

        try {
            SignalCrypto.open(sealed, "999999")
            fail("Wrong PIN must fail AES-GCM authentication")
        } catch (_: Exception) {
            // expected
        }
    }

    @Test
    fun `base64 compat round trips arbitrary lengths`() {
        for (len in listOf(0, 1, 2, 3, 4, 15, 64, 257)) {
            val raw = ByteArray(len) { (it * 13 + 5).toByte() }
            val enc = Base64Compat.encode(raw)
            assertArrayEquals(raw, Base64Compat.decode(enc))
        }
    }

    @Test
    fun `entropy calculator distinguishes repetitive data from random data and detects pdf signatures`() {
        val flat = ByteArray(4096) { 'A'.code.toByte() }
        val rand = ByteArray(4096).also { SecureRandom().nextBytes(it) }
        assertTrue(EntropyCalculator.shannonEntropy(flat) < 0.1)
        assertTrue(EntropyCalculator.shannonEntropy(rand) > 7.5)

        val signedPdf = "%PDF-1.7\n1 0 obj << /Type /Sig /ByteRange [0 10 20 30] >> endobj\n%%EOF"
            .toByteArray(Charsets.ISO_8859_1)
        assertTrue(EntropyCalculator.detectPdfSignature(signedPdf.inputStream()))

        val tempDir = createTempDirectory("pdf_guard_").toFile()
        try {
            try {
                SafePdfOptimizer.optimize(
                    signedPdf.inputStream(),
                    File(tempDir, "out.pdf"),
                    allowSignedModification = false
                )
                fail("Should refuse modifying signed PDF without explicit confirmation")
            } catch (_: SecurityException) {
                // expected
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun assertThrowsFormatException(block: () -> Unit) {
        try {
            block()
            fail("Expected CxpackFormatException")
        } catch (_: CxpackFormatException) {
            // expected
        }
    }
}
