package com.example.core.security

import java.io.File

/**
 * Hardens untrusted filenames (from .cxpack headers, LAN/Wi-Fi Direct, WebRTC, or HTTP portal)
 * against path traversal, null-byte injection, and control character smuggling.
 */
object PathSanitizer {
    private const val MAX_FILENAME_LENGTH = 180
    private val RESERVED_WINDOWS_NAMES = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    )

    fun isTraversalAttempt(rawName: String): Boolean {
        if (rawName.contains('\u0000')) return true
        if (rawName.startsWith("/") || rawName.startsWith("\\")) return true
        if (Regex("^[A-Za-z]:").containsMatchIn(rawName)) return true
        val segments = rawName.split('/', '\\')
        return segments.any { it == ".." }
    }

    fun sanitizeFilename(rawName: String, fallback: String = "received_file"): String {
        val withoutNulls = rawName.replace("\u0000", "")
        // Strip all directory prefixes across POSIX & Windows separators.
        val leaf = withoutNulls
            .replace('\\', '/')
            .substringAfterLast('/')
            .trim()

        val cleaned = buildString(leaf.length) {
            for (ch in leaf) {
                val safe = ch !in setOf('<', '>', ':', '"', '/', '\\', '|', '?', '*') &&
                    ch.code in 0x20..0x7E || ch.code > 0x9F
                if (safe) append(ch) else append('_')
            }
        }.replace(Regex("\\.{2,}"), "_")
            .trim('.', ' ')

        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return fallback

        val base = cleaned.substringBefore('.').uppercase()
        val safeBase = if (base in RESERVED_WINDOWS_NAMES) "${cleaned}_file" else cleaned

        return if (safeBase.length <= MAX_FILENAME_LENGTH) {
            safeBase
        } else {
            val ext = safeBase.substringAfterLast('.', "")
            if (ext.isNotEmpty() && ext.length <= 16) {
                safeBase.take(MAX_FILENAME_LENGTH - ext.length - 1) + "." + ext
            } else {
                safeBase.take(MAX_FILENAME_LENGTH)
            }
        }
    }

    /**
     * Resolves [untrustedName] strictly within [baseDir] using canonical path confinement.
     * Throws [SecurityException] if the resolved path would escape [baseDir].
     */
    fun resolveConfined(baseDir: File, untrustedName: String, fallback: String = "received_file"): File {
        if (isTraversalAttempt(untrustedName)) {
            throw SecurityException("Rejected unsafe filename containing path traversal or null bytes")
        }
        val safeName = sanitizeFilename(untrustedName, fallback)
        val canonicalBase = baseDir.canonicalFile
        val candidate = File(canonicalBase, safeName).canonicalFile
        val basePrefix = canonicalBase.path.let {
            if (it.endsWith(File.separator)) it else it + File.separator
        }
        if (!candidate.path.startsWith(basePrefix)) {
            throw SecurityException("Resolved path escapes target directory")
        }
        return candidate
    }
}
