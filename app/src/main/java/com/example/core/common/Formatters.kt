package com.example.core.common

import java.util.Locale
import kotlin.math.abs

/** Shared streaming bounds and deterministic display formatting helpers. */
object AppConstants {
    /** Hard cap on streaming I/O working buffers to keep memory flat on 8 GB devices. */
    const val MAX_STREAM_BUFFER_BYTES = 4 * 1024 * 1024
    const val IO_READ_BUFFER_BYTES = 64 * 1024
    const val DEFAULT_PORTAL_PORT = 48320
    const val DEFAULT_LAN_PORT = 48321
    const val DEFAULT_MQTT_BROKER = "wss://broker.emqx.io:8084/mqtt"
    const val FALLBACK_MQTT_BROKER = "wss://broker.hivemq.com:8884/mqtt"
    const val NSD_SERVICE_TYPE = "_compressx._tcp."
    const val SESSION_TTL_MS = 10 * 60 * 1000L // 10 minutes
    const val HIGH_ENTROPY_THRESHOLD = 7.35
}

object Formatters {
    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        if (safe < 1024L) return "$safe B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = safe.toDouble()
        var unitIndex = -1
        while (value >= 1024.0 && unitIndex < units.lastIndex) {
            value /= 1024.0
            unitIndex++
        }
        return if (value >= 100.0) {
            String.format(Locale.US, "%.0f %s", value, units[unitIndex])
        } else {
            String.format(Locale.US, "%.2f %s", value, units[unitIndex])
        }
    }

    fun formatSpeed(bytesPerSecond: Double): String {
        if (bytesPerSecond <= 0.0 || !bytesPerSecond.isFinite()) return "0 B/s"
        return "${formatBytes(bytesPerSecond.toLong())}/s"
    }

    fun formatEta(remainingBytes: Long, bytesPerSecond: Double): String {
        if (remainingBytes <= 0L) return "0s"
        if (bytesPerSecond < 1.0 || !bytesPerSecond.isFinite()) return "--"
        val seconds = (remainingBytes / bytesPerSecond).toLong().coerceAtLeast(1L)
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val secs = seconds % 60
        return when {
            hours > 0 -> String.format(Locale.US, "%dh %02dm", hours, minutes)
            minutes > 0 -> String.format(Locale.US, "%dm %02ds", minutes, secs)
            else -> "${secs}s"
        }
    }

    fun formatRatio(originalBytes: Long, compressedBytes: Long): String {
        if (originalBytes <= 0L) return "0.0%"
        val savings = (1.0 - compressedBytes.toDouble() / originalBytes.toDouble()) * 100.0
        val sign = if (savings >= 0) "-" else "+"
        return String.format(Locale.US, "%s%.1f%%", sign, abs(savings))
    }

    fun formatEntropy(bitsPerByte: Double): String =
        String.format(Locale.US, "%.2f b/B", bitsPerByte.coerceIn(0.0, 8.0))

    fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun formatBitrate(bps: Long): String {
        if (bps <= 0L) return "Unknown"
        return when {
            bps >= 1_000_000L -> String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0)
            bps >= 1_000L -> String.format(Locale.US, "%.0f kbps", bps / 1_000.0)
            else -> "$bps bps"
        }
    }

    fun shortHash(hex: String, count: Int = 12): String =
        if (hex.length <= count) hex else hex.take(count)
}
