package com.example.engine.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import com.example.core.common.Hashing
import java.io.File
import java.nio.ByteBuffer

data class HardwareCodecInfo(
    val mimeType: String,
    val displayName: String,
    val codecName: String,
    val isHardwareAccelerated: Boolean
)

enum class MediaPreset(
    val label: String,
    val targetBitrateFactor: Double,
    val maxWidth: Int,
    val maxHeight: Int,
    val description: String
) {
    BALANCED(
        label = "Balanced",
        targetBitrateFactor = 0.55,
        maxWidth = 1920,
        maxHeight = 1080,
        description = "Preserves 1080p detail with moderate bitrate reduction and audio passthrough"
    ),
    MAXIMUM(
        label = "Maximum",
        targetBitrateFactor = 0.30,
        maxWidth = 1280,
        maxHeight = 720,
        description = "Aggressive 720p bitrate savings for remote transfer over mobile networks"
    )
}

data class MediaTranscodeResult(
    val outputFile: File,
    val originalSizeBytes: Long,
    val outputSizeBytes: Long,
    val codecUsed: String,
    val audioPassedThrough: Boolean,
    val sha256Hex: String
)

/**
 * Inspects device hardware encoders via [MediaCodecList] and performs real
 * MediaExtractor -> MediaCodec -> MediaMuxer transcoding with audio passthrough.
 * Only reports codecs actually confirmed as hardware encoders on this device.
 */
object HardwareMediaEngine {
    private val CANDIDATE_VIDEO_MIMES = listOf(
        MediaFormat.MIMETYPE_VIDEO_AVC to "H.264 / AVC",
        MediaFormat.MIMETYPE_VIDEO_HEVC to "H.265 / HEVC",
        "video/av01" to "AV1"
    )

    fun probeHardwareVideoEncoders(): List<HardwareCodecInfo> {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val result = ArrayList<HardwareCodecInfo>()
        for ((mime, label) in CANDIDATE_VIDEO_MIMES) {
            val match = list.codecInfos.firstOrNull { info ->
                info.isEncoder &&
                    info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                    isLikelyHardware(info)
            }
            if (match != null) {
                result.add(
                    HardwareCodecInfo(
                        mimeType = mime,
                        displayName = label,
                        codecName = match.name,
                        isHardwareAccelerated = true
                    )
                )
            }
        }
        return result
    }

    private fun isLikelyHardware(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            val name = info.name.lowercase()
            !name.startsWith("omx.google.") && !name.startsWith("c2.android.") && !name.contains("sw")
        }
    }

    /**
     * Remuxes/transcodes a video URI into [outputFile] using hardware encoder [targetMime].
     * Never deletes the original file. Passes through compatible audio tracks directly.
     */
    fun transcodeVideo(
        context: Context,
        inputUri: Uri,
        outputFile: File,
        originalSizeBytes: Long,
        targetMime: String,
        preset: MediaPreset,
        onProgress: (Float) -> Unit
    ): MediaTranscodeResult {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, inputUri, null)

        var videoTrackIndex = -1
        var audioTrackIndex = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null
        var durationUs = 1L

        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/") && videoTrackIndex == -1) {
                videoTrackIndex = i
                videoFormat = format
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
                }
            } else if (mime.startsWith("audio/") && audioTrackIndex == -1) {
                audioTrackIndex = i
                audioFormat = format
            }
        }

        require(videoTrackIndex >= 0 && videoFormat != null) { "No video track found in selected file" }

        val srcWidth = videoFormat.getInteger(MediaFormat.KEY_WIDTH)
        val srcHeight = videoFormat.getInteger(MediaFormat.KEY_HEIGHT)
        val srcBitrate = if (videoFormat.containsKey(MediaFormat.KEY_BIT_RATE)) {
            videoFormat.getInteger(MediaFormat.KEY_BIT_RATE)
        } else {
            (srcWidth * srcHeight * 3).coerceIn(1_200_000, 12_000_000)
        }
        val frameRate = if (videoFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
            videoFormat.getInteger(MediaFormat.KEY_FRAME_RATE).coerceIn(15, 60)
        } else {
            30
        }

        val (outWidth, outHeight) = computeTargetResolution(srcWidth, srcHeight, preset.maxWidth, preset.maxHeight)
        val outBitrate = (srcBitrate * preset.targetBitrateFactor).toInt().coerceIn(500_000, 16_000_000)

        val decoderMime = videoFormat.getString(MediaFormat.KEY_MIME)
            ?: throw IllegalStateException("Missing source video MIME type")

        val tempFile = File(outputFile.parentFile ?: context.cacheDir, ".${outputFile.name}.tmp")
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null

        try {
            val encodeFormat = MediaFormat.createVideoFormat(targetMime, outWidth, outHeight).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                )
                setInteger(MediaFormat.KEY_BIT_RATE, outBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }

            encoder = MediaCodec.createEncoderByType(targetMime)
            encoder.configure(encodeFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            decoder = MediaCodec.createDecoderByType(decoderMime)
            decoder.configure(videoFormat, null, null, 0)
            decoder.start()

            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerStarted = false
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1
            val audioCompatible = audioFormat != null &&
                (audioFormat.getString(MediaFormat.KEY_MIME)?.startsWith("audio/mp4a") == true)

            extractor.selectTrack(videoTrackIndex)

            val bufferInfo = MediaCodec.BufferInfo()
            var extractorDone = false
            var decoderDone = false
            var encoderDone = false

            while (!encoderDone) {
                if (!extractorDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extractorDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decoderDone) {
                    val decOutIdx = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                    if (decOutIdx >= 0) {
                        val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val decBuf = decoder.getOutputBuffer(decOutIdx)
                        val encInIdx = encoder.dequeueInputBuffer(10_000)
                        if (encInIdx >= 0) {
                            val encInBuf = encoder.getInputBuffer(encInIdx)!!
                            encInBuf.clear()
                            var copied = 0
                            if (decBuf != null && bufferInfo.size > 0) {
                                decBuf.position(bufferInfo.offset)
                                val copySize = minOf(bufferInfo.size, encInBuf.remaining())
                                decBuf.limit(bufferInfo.offset + copySize)
                                encInBuf.put(decBuf)
                                copied = copySize
                            }
                            encoder.queueInputBuffer(
                                encInIdx,
                                0,
                                copied,
                                bufferInfo.presentationTimeUs,
                                if (isEos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                            )
                            decoder.releaseOutputBuffer(decOutIdx, false)
                            if (isEos) decoderDone = true
                        } else {
                            decoder.releaseOutputBuffer(decOutIdx, false)
                        }
                    }
                }

                val encOutIdx = encoder.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            muxerVideoTrack = muxer.addTrack(encoder.outputFormat)
                            if (audioCompatible && audioFormat != null) {
                                muxerAudioTrack = muxer.addTrack(audioFormat)
                            }
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    encOutIdx >= 0 -> {
                        val encodedData = encoder.getOutputBuffer(encOutIdx)
                        if (encodedData != null && bufferInfo.size > 0 && muxerStarted) {
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                muxer.writeSampleData(muxerVideoTrack, encodedData, bufferInfo)
                                onProgress((bufferInfo.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 0.92f))
                            }
                        }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encoderDone = true
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                    }
                }
            }

            // Passthrough audio track if compatible.
            var audioCopied = false
            if (muxerStarted && audioCompatible && audioTrackIndex >= 0 && muxerAudioTrack >= 0) {
                extractor.unselectTrack(videoTrackIndex)
                extractor.selectTrack(audioTrackIndex)
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val audioBuf = ByteBuffer.allocate(256 * 1024)
                val audioInfo = MediaCodec.BufferInfo()
                while (true) {
                    val sampleSize = extractor.readSampleData(audioBuf, 0)
                    if (sampleSize < 0) break
                    audioInfo.offset = 0
                    audioInfo.size = sampleSize
                    audioInfo.presentationTimeUs = extractor.sampleTime
                    audioInfo.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else 0
                    muxer.writeSampleData(muxerAudioTrack, audioBuf, audioInfo)
                    extractor.advance()
                }
                audioCopied = true
            }

            onProgress(1f)
            muxer.stop()
            muxer.release()
            muxer = null

            if (outputFile.exists()) outputFile.delete()
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }

            return MediaTranscodeResult(
                outputFile = outputFile,
                originalSizeBytes = originalSizeBytes,
                outputSizeBytes = outputFile.length(),
                codecUsed = targetMime,
                audioPassedThrough = audioCopied,
                sha256Hex = Hashing.sha256FileHex(outputFile)
            )
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        } finally {
            runCatching { decoder?.stop(); decoder?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            runCatching { muxer?.stop(); muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun computeTargetResolution(
        srcW: Int,
        srcH: Int,
        maxW: Int,
        maxH: Int
    ): Pair<Int, Int> {
        val landscape = srcW >= srcH
        val capW = if (landscape) maxW else maxH
        val capH = if (landscape) maxH else maxW
        val scale = minOf(1.0, capW.toDouble() / srcW.coerceAtLeast(1), capH.toDouble() / srcH.coerceAtLeast(1))
        // Hardware encoders require even dimensions aligned to 2 (or 16 for broad compatibility).
        val w = ((srcW * scale).toInt() / 2 * 2).coerceAtLeast(16)
        val h = ((srcH * scale).toInt() / 2 * 2).coerceAtLeast(16)
        return w to h
    }
}
