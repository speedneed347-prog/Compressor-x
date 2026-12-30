package com.example.transfer.browser

import com.example.core.common.AppConstants
import com.example.core.common.Formatters
import com.example.core.common.Hashing
import com.example.core.security.AesGcmCipher
import com.example.core.security.PathSanitizer
import com.example.transfer.p2p.NetworkInfoHelper
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class BrowserPortalState(
    val isRunning: Boolean = false,
    val url: String? = null,
    val token: String? = null,
    val fileName: String? = null,
    val fileSizeBytes: Long = 0L,
    val sha256Hex: String? = null,
    val expiresAtMs: Long = 0L,
    val downloadCount: Int = 0,
    val errorMessage: String? = null
)

/**
 * Tier 3 Embedded Browser Portal:
 * Serves a clean, standalone dark-slate HTML receiver directly over local Wi-Fi/hotspot
 * so PCs or phones without CompressX can download with zero internet connection.
 * Protected by a 128-bit random session token checked in constant time + expiry timer.
 */
class BrowserPortalServer {
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    private val _state = MutableStateFlow(BrowserPortalState())
    val state: StateFlow<BrowserPortalState> = _state.asStateFlow()

    suspend fun start(
        file: File,
        displayName: String,
        sha256Hex: String,
        preferredPort: Int = AppConstants.DEFAULT_PORTAL_PORT,
        ttlMs: Long = AppConstants.SESSION_TTL_MS
    ) = withContext(Dispatchers.IO) {
        stop()
        val safeName = PathSanitizer.sanitizeFilename(displayName, "compressx_file")
        val token = AesGcmCipher.generateSessionToken128().take(24)
        val ss = runCatching { ServerSocket(preferredPort) }.getOrElse { ServerSocket(0) }
        serverSocket = ss
        running = true
        val localIp = NetworkInfoHelper.getLocalIpv4Address() ?: "127.0.0.1"
        val expiresAt = System.currentTimeMillis() + ttlMs
        val portalUrl = "http://$localIp:${ss.localPort}/$token"

        _state.value = BrowserPortalState(
            isRunning = true,
            url = portalUrl,
            token = token,
            fileName = safeName,
            fileSizeBytes = file.length(),
            sha256Hex = sha256Hex,
            expiresAtMs = expiresAt,
            downloadCount = 0
        )

        try {
            while (running && !ss.isClosed) {
                if (System.currentTimeMillis() > expiresAt) {
                    _state.value = _state.value.copy(errorMessage = "Session token expired")
                    break
                }
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                handleClient(client, token, file, safeName, sha256Hex, expiresAt)
            }
        } finally {
            stop()
        }
    }

    fun stop() {
        running = false
        serverSocket?.let { runCatching { it.close() } }
        serverSocket = null
        _state.value = _state.value.copy(isRunning = false)
    }

    private fun handleClient(
        socket: Socket,
        expectedToken: String,
        file: File,
        safeName: String,
        sha256Hex: String,
        expiresAt: Long
    ) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 15_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                val rawPath = parts[1].substringBefore('?')

                if (method != "GET" && method != "HEAD") {
                    writeSimpleResponse(sock.getOutputStream(), "405 Method Not Allowed", "text/plain", "Method not allowed")
                    return
                }
                if (System.currentTimeMillis() > expiresAt) {
                    writeSimpleResponse(sock.getOutputStream(), "410 Gone", "text/plain", "Link expired")
                    return
                }

                val expectedBase = "/$expectedToken"
                val expectedDownload = "/$expectedToken/download"
                val out = sock.getOutputStream()

                when {
                    Hashing.constantTimeEquals(rawPath, expectedBase) ||
                        Hashing.constantTimeEquals(rawPath, "$expectedBase/") -> {
                        val html = buildReceiverHtml(safeName, file.length(), sha256Hex, expectedDownload)
                        writeSimpleResponse(out, "200 OK", "text/html; charset=utf-8", html, headOnly = method == "HEAD")
                    }
                    Hashing.constantTimeEquals(rawPath, expectedDownload) -> {
                        streamFileDownload(out, file, safeName, headOnly = method == "HEAD")
                        if (method == "GET") {
                            _state.value = _state.value.copy(downloadCount = _state.value.downloadCount + 1)
                        }
                    }
                    else -> {
                        writeSimpleResponse(out, "404 Not Found", "text/plain", "Invalid or missing session token")
                    }
                }
            }
        }
    }

    private fun streamFileDownload(out: OutputStream, file: File, safeName: String, headOnly: Boolean) {
        val encoded = URLEncoder.encode(safeName, "UTF-8").replace("+", "%20")
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: ${file.length()}\r\n")
            append("Content-Disposition: attachment; filename=\"$safeName\"; filename*=UTF-8''$encoded\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        if (!headOnly) {
            BufferedInputStream(FileInputStream(file), AppConstants.IO_READ_BUFFER_BYTES).use { bis ->
                val buf = ByteArray(AppConstants.IO_READ_BUFFER_BYTES)
                while (true) {
                    val read = bis.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                }
            }
        }
        out.flush()
    }

    private fun writeSimpleResponse(
        out: OutputStream,
        status: String,
        contentType: String,
        body: String,
        headOnly: Boolean = false
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        if (!headOnly) out.write(bodyBytes)
        out.flush()
    }

    private fun buildReceiverHtml(
        safeName: String,
        sizeBytes: Long,
        sha256Hex: String,
        downloadPath: String
    ): String {
        val escapedName = escapeHtml(safeName)
        val escapedSize = escapeHtml(Formatters.formatBytes(sizeBytes))
        val escapedSha = escapeHtml(sha256Hex)
        val escapedPath = escapeHtml(downloadPath)
        return """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>CompressX Local Transfer</title>
<style>
body{margin:0;padding:24px;background:#121212;color:#E6E8EB;font-family:system-ui,-apple-system,sans-serif;display:flex;justify-content:center}
.card{width:100%;max-width:460px;background:#1A1C1E;border:1px solid #2C3035;border-radius:12px;padding:24px}
h1{font-size:18px;font-weight:600;margin:0 0 6px}
.sub{font-size:13px;color:#9BA3AD;margin:0 0 20px}
.row{display:flex;justify-content:space-between;padding:10px 0;border-top:1px solid #2C3035;font-size:13px;gap:12px}
.lbl{color:#9BA3AD;flex-shrink:0}
.val{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;word-break:break-all;text-align:right}
.btn{display:block;margin-top:20px;padding:14px;background:#3AA69B;color:#0A1816;text-align:center;text-decoration:none;font-weight:600;border-radius:8px}
</style></head><body><main class="card">
<h1>CompressX Direct Download</h1>
<p class="sub">Local Wi-Fi transfer · No internet or cloud upload used</p>
<div class="row"><span class="lbl">File</span><span class="val">$escapedName</span></div>
<div class="row"><span class="lbl">Size</span><span class="val">$escapedSize</span></div>
<div class="row"><span class="lbl">SHA-256</span><span class="val">$escapedSha</span></div>
<a class="btn" href="$escapedPath" download="$escapedName">Download File</a>
</main></body></html>"""
    }

    private fun escapeHtml(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
}
