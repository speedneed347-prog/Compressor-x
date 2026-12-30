package com.example.engine.pdf

import com.example.core.common.Hashing
import com.example.core.storage.EntropyCalculator
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.Deflater

data class PdfOptimizeResult(
    val outputFile: File,
    val originalSizeBytes: Long,
    val outputSizeBytes: Long,
    val streamsCompressed: Int,
    val hadDigitalSignature: Boolean,
    val keptOriginalBecauseOptimal: Boolean,
    val sha256Hex: String
)

/**
 * Safe PDF optimizer that:
 * 1. Detects digital signatures (/ByteRange, /Sig) before modification.
 * 2. Compresses uncompressed `stream...endstream` objects with Deflate-9 when safe.
 * 3. Preserves original bytes verbatim if optimization does not reduce file size.
 * 4. Keeps strict bounded checks and never deletes originals.
 */
object SafePdfOptimizer {
    private val STREAM_START = "stream".toByteArray(Charsets.ISO_8859_1)
    private val STREAM_END = "endstream".toByteArray(Charsets.ISO_8859_1)

    fun optimize(
        input: InputStream,
        outputFile: File,
        allowSignedModification: Boolean,
        onProgress: (Float) -> Unit = {}
    ): PdfOptimizeResult {
        val raw = input.readBytes()
        require(raw.size >= 8 && String(raw, 0, 5, Charsets.ISO_8859_1) == "%PDF-") {
            "Selected file is not a valid PDF header"
        }

        val hasSignature = EntropyCalculator.detectPdfSignature(raw.inputStream())
        if (hasSignature && !allowSignedModification) {
            throw SecurityException("PDF contains a digital signature. User confirmation required before optimizing.")
        }

        onProgress(0.25f)
        val out = ByteArrayOutputStream(raw.size)
        var pos = 0
        var streamsCompressed = 0

        while (pos < raw.size) {
            val streamKeywordIdx = indexOfBytes(raw, STREAM_START, pos)
            if (streamKeywordIdx < 0) {
                out.write(raw, pos, raw.size - pos)
                break
            }

            // Locate preceding dictionary header (<< ... >>) to avoid modifying already-filtered or signed streams.
            val dictWindowStart = maxOf(0, streamKeywordIdx - 512)
            val dictText = String(raw, dictWindowStart, streamKeywordIdx - dictWindowStart, Charsets.ISO_8859_1)

            // Verify newline strictly follows "stream"
            val afterKeyword = streamKeywordIdx + STREAM_START.size
            val contentStart = when {
                afterKeyword + 1 < raw.size && raw[afterKeyword] == 0x0D.toByte() && raw[afterKeyword + 1] == 0x0A.toByte() ->
                    afterKeyword + 2
                afterKeyword < raw.size && raw[afterKeyword] == 0x0A.toByte() ->
                    afterKeyword + 1
                else -> {
                    out.write(raw, pos, afterKeyword - pos)
                    pos = afterKeyword
                    continue
                }
            }

            val endStreamIdx = indexOfBytes(raw, STREAM_END, contentStart)
            if (endStreamIdx < 0) {
                out.write(raw, pos, raw.size - pos)
                break
            }

            var contentEnd = endStreamIdx
            if (contentEnd > contentStart && raw[contentEnd - 1] == 0x0A.toByte()) contentEnd--
            if (contentEnd > contentStart && raw[contentEnd - 1] == 0x0D.toByte()) contentEnd--

            val canCompress = contentEnd > contentStart + 64 &&
                !dictText.contains("/Filter") &&
                !dictText.contains("/ByteRange") &&
                !dictText.contains("/Length ") // avoid breaking indirect-free exact byte offsets when not rewritten

            if (!canCompress) {
                val copyEnd = endStreamIdx + STREAM_END.size
                out.write(raw, pos, copyEnd - pos)
                pos = copyEnd
                continue
            }

            val originalStream = raw.copyOfRange(contentStart, contentEnd)
            val compressed = deflateZlib(originalStream)
            if (compressed.size + 24 < originalStream.size) {
                val dictStart = dictText.lastIndexOf("<<")
                if (dictStart >= 0) {
                    val absoluteDictStart = dictWindowStart + dictStart
                    out.write(raw, pos, absoluteDictStart - pos)
                    val patchedDict = dictText.substring(dictStart)
                        .replaceFirst(">>", "/Filter /FlateDecode >>")
                    out.write(patchedDict.toByteArray(Charsets.ISO_8859_1))
                    out.write(raw, streamKeywordIdx, contentStart - streamKeywordIdx)
                    out.write(compressed)
                    out.write('\n'.code)
                    out.write(STREAM_END)
                    streamsCompressed++
                    pos = endStreamIdx + STREAM_END.size
                    continue
                }
            }

            val copyEnd = endStreamIdx + STREAM_END.size
            out.write(raw, pos, copyEnd - pos)
            pos = copyEnd
        }

        onProgress(0.8f)
        val candidate = out.toByteArray()
        val keptOriginal = candidate.size >= raw.size || streamsCompressed == 0
        val finalBytes = if (keptOriginal) raw else candidate

        outputFile.parentFile?.mkdirs()
        outputFile.writeBytes(finalBytes)
        onProgress(1f)

        return PdfOptimizeResult(
            outputFile = outputFile,
            originalSizeBytes = raw.size.toLong(),
            outputSizeBytes = finalBytes.size.toLong(),
            streamsCompressed = if (keptOriginal) 0 else streamsCompressed,
            hadDigitalSignature = hasSignature,
            keptOriginalBecauseOptimal = keptOriginal,
            sha256Hex = Hashing.sha256Hex(finalBytes)
        )
    }

    private fun deflateZlib(src: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, false)
        return try {
            deflater.setInput(src)
            deflater.finish()
            val out = ByteArrayOutputStream(src.size)
            val buf = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun indexOfBytes(data: ByteArray, pattern: ByteArray, start: Int): Int {
        outer@ for (i in start..data.size - pattern.size) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
