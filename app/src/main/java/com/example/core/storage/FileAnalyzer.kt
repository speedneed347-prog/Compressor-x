package com.example.core.storage

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.core.common.AppConstants
import java.io.File
import java.io.InputStream
import kotlin.math.ln

data class FileAnalysis(
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val entropyBitsPerByte: Double,
    val isAlreadyCompressed: Boolean,
    val isCxpack: Boolean,
    val isPdf: Boolean,
    val pdfHasDigitalSignature: Boolean,
    val mediaCodec: String? = null,
    val audioCodec: String? = null,
    val bitrateBps: Long = 0L,
    val durationMs: Long = 0L,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val recommendation: CompressionRecommendation,
    val warningMessage: String? = null
)

enum class CompressionRecommendation(val label: String) {
    LOSSLESS_PACK("Lossless .cxpack (Deflate-9 / LZ4)"),
    MEDIA_TRANSCODE("Hardware Video Transcode"),
    PDF_OPTIMIZE("Safe PDF Stream Optimizer"),
    PACKAGE_ONLY("Direct .cxpack Package (Skip Re-compression)"),
    EXTRACT_CXPACK("Verify & Extract .cxpack")
}

object EntropyCalculator {
    /** Computes Shannon entropy in bits/byte over [bytes] (range 0.0..8.0). */
    fun shannonEntropy(bytes: ByteArray, length: Int = bytes.size): Double {
        if (length <= 0) return 0.0
        val counts = LongArray(256)
        for (i in 0 until length) {
            counts[bytes[i].toInt() and 0xFF]++
        }
        val total = length.toDouble()
        var entropy = 0.0
        for (count in counts) {
            if (count > 0L) {
                val p = count / total
                entropy -= p * (ln(p) / ln(2.0))
            }
        }
        return entropy.coerceIn(0.0, 8.0)
    }

    /**
     * Streams up to [maxSampleBytes] total bytes to calculate entropy safely without loading
     * multi-GB files into memory.
     */
    fun sampleEntropy(input: InputStream, maxSampleBytes: Int = 256 * 1024): Double {
        val counts = LongArray(256)
        val buffer = ByteArray(AppConstants.IO_READ_BUFFER_BYTES.coerceAtMost(maxSampleBytes))
        var total = 0L
        while (total < maxSampleBytes) {
            val toRead = minOf(buffer.size, (maxSampleBytes - total).toInt())
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) break
            for (i in 0 until read) {
                counts[buffer[i].toInt() and 0xFF]++
            }
            total += read
        }
        if (total == 0L) return 0.0
        var entropy = 0.0
        val denom = total.toDouble()
        for (count in counts) {
            if (count > 0L) {
                val p = count / denom
                entropy -= p * (ln(p) / ln(2.0))
            }
        }
        return entropy.coerceIn(0.0, 8.0)
    }

    fun detectMimeByMagic(header: ByteArray, fallbackMime: String, fileName: String): String {
        if (fileName.endsWith(".cxpack", ignoreCase = true) ||
            header.size >= 8 && String(header, 0, 8, Charsets.US_ASCII) == "CXPACK01"
        ) {
            return "application/x-cxpack"
        }
        if (header.size >= 4) {
            val b0 = header[0].toInt() and 0xFF
            val b1 = header[1].toInt() and 0xFF
            val b2 = header[2].toInt() and 0xFF
            val b3 = header[3].toInt() and 0xFF
            when {
                b0 == 0x25 && b1 == 0x50 && b2 == 0x44 && b3 == 0x46 -> return "application/pdf"
                b0 == 0x50 && b1 == 0x4B && (b2 == 0x03 || b2 == 0x05) -> return "application/zip"
                b0 == 0x1F && b1 == 0x8B -> return "application/gzip"
                b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 -> return "image/png"
                b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF -> return "image/jpeg"
                b0 == 0x28 && b1 == 0xB5 && b2 == 0x2F && b3 == 0xFD -> return "application/zstd"
                b0 == 0x04 && b1 == 0x22 && b2 == 0x4D && b3 == 0x18 -> return "application/x-lz4"
                b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3 -> return "video/x-matroska"
            }
        }
        if (header.size >= 12) {
            val ftyp = String(header, 4, 4, Charsets.US_ASCII)
            if (ftyp == "ftyp") return if (fallbackMime.startsWith("audio/")) fallbackMime else "video/mp4"
            val riff = String(header, 0, 4, Charsets.US_ASCII)
            val webp = String(header, 8, 4, Charsets.US_ASCII)
            if (riff == "RIFF" && webp == "WEBP") return "image/webp"
        }
        return fallbackMime.ifBlank { "application/octet-stream" }
    }

    /** Detects PDF digital signature markers (/ByteRange and /Sig) using bounded streaming overlap. */
    fun detectPdfSignature(input: InputStream, maxScanBytes: Long = 8L * 1024L * 1024L): Boolean {
        val buf = ByteArray(AppConstants.IO_READ_BUFFER_BYTES)
        var tail = ""
        var scanned = 0L
        var sawByteRange = false
        var sawSig = false
        while (scanned < maxScanBytes) {
            val read = input.read(buf)
            if (read <= 0) break
            scanned += read
            val chunk = tail + String(buf, 0, read, Charsets.ISO_8859_1)
            if (!sawByteRange && chunk.contains("/ByteRange")) sawByteRange = true
            if (!sawSig && (chunk.contains("/Type/Sig") || chunk.contains("/Type /Sig") || chunk.contains("/SubFilter /adbe.pkcs7") || chunk.contains("/SubFilter/ETSI.CAdES"))) {
                sawSig = true
            }
            if (sawByteRange && sawSig) return true
            tail = if (chunk.length > 64) chunk.takeLast(64) else chunk
        }
        return sawByteRange || sawSig
    }
}

class FileAnalyzer(private val context: Context) {

    fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        if (uri.scheme == "file") {
            val f = File(uri.path ?: return "file" to 0L)
            return f.name to f.length()
        }
        var name = "selected_file"
        var size = 0L
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        return name to size
    }

    fun analyzeUri(uri: Uri): FileAnalysis {
        val (displayName, sizeBytes) = queryDisplayNameAndSize(uri)
        val resolverMime = context.contentResolver.getType(uri) ?: "application/octet-stream"

        val header = ByteArray(64)
        var headerLen = 0
        context.contentResolver.openInputStream(uri)?.use { stream ->
            headerLen = stream.read(header).coerceAtLeast(0)
        }
        val detectedMime = EntropyCalculator.detectMimeByMagic(
            header = header.copyOf(headerLen),
            fallbackMime = resolverMime,
            fileName = displayName
        )

        val entropy = context.contentResolver.openInputStream(uri)?.use { stream ->
            EntropyCalculator.sampleEntropy(stream, maxSampleBytes = 256 * 1024)
        } ?: 0.0

        val isCxpack = detectedMime == "application/x-cxpack"
        val isPdf = detectedMime == "application/pdf" || displayName.endsWith(".pdf", ignoreCase = true)
        val pdfSigned = if (isPdf) {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                EntropyCalculator.detectPdfSignature(stream)
            } ?: false
        } else false

        val isVideo = detectedMime.startsWith("video/")
        val isAudio = detectedMime.startsWith("audio/")

        var videoCodec: String? = null
        var audioCodec: String? = null
        var bitrateBps = 0L
        var durationMs = 0L
        var widthPx = 0
        var heightPx = 0

        if (isVideo || isAudio) {
            runCatching {
                val extractor = MediaExtractor()
                extractor.setDataSource(context, uri, null)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val trackMime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (trackMime.startsWith("video/") && videoCodec == null) {
                        videoCodec = trackMime.substringAfter("/")
                        if (format.containsKey(MediaFormat.KEY_WIDTH)) widthPx = format.getInteger(MediaFormat.KEY_WIDTH)
                        if (format.containsKey(MediaFormat.KEY_HEIGHT)) heightPx = format.getInteger(MediaFormat.KEY_HEIGHT)
                        if (format.containsKey(MediaFormat.KEY_DURATION)) durationMs = format.getLong(MediaFormat.KEY_DURATION) / 1000L
                    } else if (trackMime.startsWith("audio/") && audioCodec == null) {
                        audioCodec = trackMime.substringAfter("/")
                        if (durationMs == 0L && format.containsKey(MediaFormat.KEY_DURATION)) {
                            durationMs = format.getLong(MediaFormat.KEY_DURATION) / 1000L
                        }
                    }
                }
                extractor.release()
            }
            runCatching {
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(context, uri)
                bitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
                if (durationMs == 0L) {
                    durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                }
                retriever.release()
            }
        }

        val knownCompressedMime = detectedMime in setOf(
            "image/jpeg", "image/webp", "image/png",
            "application/zip", "application/gzip", "application/zstd",
            "application/x-lz4", "application/x-7z-compressed", "application/x-rar-compressed"
        ) || isVideo || isAudio

        val isAlreadyCompressed = !isCxpack && (knownCompressedMime || entropy >= AppConstants.HIGH_ENTROPY_THRESHOLD)

        val (recommendation, warning) = when {
            isCxpack -> CompressionRecommendation.EXTRACT_CXPACK to null
            isVideo -> CompressionRecommendation.MEDIA_TRANSCODE to
                "Already compressed media (${String.format("%.2f", entropy)} b/B). Lossless compression will barely reduce size; use Hardware Video Transcode or direct .cxpack packaging."
            isPdf && pdfSigned -> CompressionRecommendation.PDF_OPTIMIZE to
                "Digital signature detected (/ByteRange or /Sig). Modifying this PDF will invalidate its cryptographic signature."
            isPdf -> CompressionRecommendation.PDF_OPTIMIZE to null
            isAlreadyCompressed -> CompressionRecommendation.PACKAGE_ONLY to
                "High entropy (${String.format("%.2f", entropy)} b/B) indicates data is already compressed. Re-compressing losslessly may save little or increase size."
            else -> CompressionRecommendation.LOSSLESS_PACK to null
        }

        return FileAnalysis(
            displayName = displayName,
            sizeBytes = sizeBytes,
            mimeType = detectedMime,
            entropyBitsPerByte = entropy,
            isAlreadyCompressed = isAlreadyCompressed,
            isCxpack = isCxpack,
            isPdf = isPdf,
            pdfHasDigitalSignature = pdfSigned,
            mediaCodec = videoCodec,
            audioCodec = audioCodec,
            bitrateBps = bitrateBps,
            durationMs = durationMs,
            widthPx = widthPx,
            heightPx = heightPx,
            recommendation = recommendation,
            warningMessage = warning
        )
    }
}
