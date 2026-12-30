package com.example.transfer.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.example.core.common.AppConstants
import com.example.core.common.Base64Compat
import com.example.core.common.Hashing
import com.example.core.security.AesGcmCipher
import com.example.core.security.EcdhPairing
import com.example.core.security.PathSanitizer
import com.example.data.database.CompressXRepository
import com.example.data.database.TransferSessionEntity
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class DiscoveredPeer(
    val serviceName: String,
    val host: String,
    val port: Int,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class PendingApproval(
    val sessionId: String,
    val peerName: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val sasCode: String,
    val decision: CompletableDeferred<Boolean>
)

data class ActiveTransferProgress(
    val sessionId: String,
    val fileName: String,
    val peerName: String,
    val direction: String,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Double,
    val sasCode: String,
    val status: String
)

/**
 * Tier 1 LAN Direct engine:
 * - Zero-config discovery via Android NSD (mDNS `_compressx._tcp.`)
 * - Direct high-speed TCP sockets
 * - Ephemeral ECDH P-256 handshake + 4-digit SAS verification code
 * - Mandatory receiver/sender approval before streaming bytes
 * - AES-256-GCM chunk framing with monotonic nonces and SHA-256 integrity
 * - Resumable chunk recovery persisted in Room
 */
class LanDirectEngine(
    private val context: Context,
    private val repository: CompressXRepository
) {
    private val nsdManager by lazy { context.getSystemService(Context.NSD_SERVICE) as NsdManager }
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    private val _peers = MutableStateFlow<List<DiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<DiscoveredPeer>> = _peers.asStateFlow()

    private val _pendingApproval = MutableStateFlow<PendingApproval?>(null)
    val pendingApproval: StateFlow<PendingApproval?> = _pendingApproval.asStateFlow()

    private val _activeProgress = MutableStateFlow<ActiveTransferProgress?>(null)
    val activeProgress: StateFlow<ActiveTransferProgress?> = _activeProgress.asStateFlow()

    private val _listeningPort = MutableStateFlow<Int?>(null)
    val listeningPort: StateFlow<Int?> = _listeningPort.asStateFlow()

    fun startDiscovery() {
        stopDiscovery()
        _peers.value = emptyList()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType != AppConstants.NSD_SERVICE_TYPE) return
                runCatching {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {}
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = resolved.host?.hostAddress ?: return
                            val peer = DiscoveredPeer(
                                serviceName = resolved.serviceName,
                                host = host,
                                port = resolved.port
                            )
                            val updated = _peers.value
                                .filterNot { it.host == peer.host && it.port == peer.port } + peer
                            _peers.value = updated
                        }
                    })
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                _peers.value = _peers.value.filterNot { it.serviceName == serviceInfo.serviceName }
            }
        }
        discoveryListener = listener
        runCatching {
            nsdManager.discoverServices(AppConstants.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    fun stopDiscovery() {
        discoveryListener?.let { runCatching { nsdManager.stopServiceDiscovery(it) } }
        discoveryListener = null
    }

    suspend fun startReceiver(
        deviceName: String,
        receiveDir: File,
        preferredPort: Int = AppConstants.DEFAULT_LAN_PORT
    ) = withContext(Dispatchers.IO) {
        stopReceiver()
        receiveDir.mkdirs()
        val ss = runCatching { ServerSocket(preferredPort) }.getOrElse { ServerSocket(0) }
        serverSocket = ss
        running = true
        _listeningPort.value = ss.localPort

        registerNsdService(deviceName, ss.localPort)

        try {
            while (running && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                handleIncomingSocket(client, deviceName, receiveDir)
            }
        } finally {
            stopReceiver()
        }
    }

    fun stopReceiver() {
        running = false
        _listeningPort.value = null
        registrationListener?.let { runCatching { nsdManager.unregisterService(it) } }
        registrationListener = null
        serverSocket?.let { runCatching { it.close() } }
        serverSocket = null
        _pendingApproval.value?.decision?.complete(false)
        _pendingApproval.value = null
    }

    private fun registerNsdService(deviceName: String, port: Int) {
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "CompressX-${deviceName.take(18)}"
            serviceType = AppConstants.NSD_SERVICE_TYPE
            this.port = port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        runCatching { nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    suspend fun sendFileToPeer(
        host: String,
        port: Int,
        file: File,
        displayName: String,
        senderDeviceName: String,
        expectedSha256Hex: String,
        chunkSizeBytes: Int = 64 * 1024,
        tierLabel: String = "LAN_DIRECT",
        existingSessionId: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val socket = Socket()
            socket.soTimeout = 30_000
            socket.connect(InetSocketAddress(host, port), 8_000)

            socket.use { sock ->
                val dis = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
                val dos = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 64 * 1024))

                val sessionId = existingSessionId ?: AesGcmCipher.generateSessionToken128()
                val totalSize = file.length()
                val totalChunks = ((totalSize + chunkSizeBytes - 1L) / chunkSizeBytes).toInt().coerceAtLeast(1)
                val ecdh = EcdhPairing()

                val hello = JSONObject()
                    .put("sessionId", sessionId)
                    .put("token", AesGcmCipher.generateSessionToken128())
                    .put("senderName", senderDeviceName)
                    .put("fileName", PathSanitizer.sanitizeFilename(displayName, "file.bin"))
                    .put("totalSize", totalSize)
                    .put("chunkSize", chunkSizeBytes)
                    .put("totalChunks", totalChunks)
                    .put("sha256", expectedSha256Hex)
                    .put("pubKey", Base64Compat.encode(ecdh.publicKeyBytes))
                writeFrame(dos, FRAME_HELLO, hello.toString().toByteArray(Charsets.UTF_8))

                // Receive peer handshake + ECDH pubkey
                val (respType, respBytes) = readFrame(dis)
                require(respType == FRAME_HELLO_ACK) { "Unexpected handshake response type: $respType" }
                val respJson = JSONObject(String(respBytes, Charsets.UTF_8))
                val peerName = respJson.optString("receiverName", host)
                val tokenUsed = respJson.getString("sessionTokenEcho")
                val peerPubKey = Base64Compat.decode(respJson.getString("pubKey"))
                val derived = ecdh.deriveSessionSecrets(peerPubKey, tokenUsed)

                repository.upsertSession(
                    TransferSessionEntity(
                        sessionId = sessionId,
                        direction = "SEND",
                        tier = tierLabel,
                        peerName = peerName,
                        fileName = displayName,
                        filePath = file.absolutePath,
                        totalSizeBytes = totalSize,
                        chunkSizeBytes = chunkSizeBytes,
                        totalChunks = totalChunks,
                        verifiedChunks = 0,
                        expectedSha256Hex = expectedSha256Hex,
                        sasCode = derived.sasCode,
                        status = "PENDING_APPROVAL"
                    )
                )

                _activeProgress.value = ActiveTransferProgress(
                    sessionId = sessionId,
                    fileName = displayName,
                    peerName = peerName,
                    direction = "SEND",
                    bytesTransferred = 0L,
                    totalBytes = totalSize,
                    speedBytesPerSec = 0.0,
                    sasCode = derived.sasCode,
                    status = "Waiting for peer approval (SAS ${derived.sasCode})"
                )

                // Wait for peer approval and resume index.
                val (approvalType, approvalBytes) = readFrame(dis)
                if (approvalType == FRAME_REJECT) {
                    repository.updateSessionStatus(sessionId, "CANCELLED", 0, "Declined by receiver")
                    throw IllegalStateException("Transfer declined by receiver")
                }
                require(approvalType == FRAME_APPROVE) { "Expected approval frame, got $approvalType" }
                val approvalJson = JSONObject(String(approvalBytes, Charsets.UTF_8))
                val resumeFromChunk = approvalJson.optInt("resumeFromChunk", 0).coerceIn(0, totalChunks)

                val startTime = System.currentTimeMillis()
                var sentBytes = resumeFromChunk.toLong() * chunkSizeBytes
                RandomAccessFile(file, "r").use { raf ->
                    val buf = ByteArray(chunkSizeBytes)
                    for (idx in resumeFromChunk until totalChunks) {
                        val offset = idx.toLong() * chunkSizeBytes
                        val len = minOf(chunkSizeBytes.toLong(), totalSize - offset).toInt().coerceAtLeast(0)
                        raf.seek(offset)
                        if (len > 0) raf.readFully(buf, 0, len)
                        val plainChunk = if (len == buf.size) buf else buf.copyOf(len)
                        val chunkSha = Hashing.sha256Bytes(plainChunk)

                        val nonce = AesGcmCipher.counterNonce(0x43585458, idx.toLong())
                        val aad = ByteBuffer.allocate(8).putInt(idx).putInt(len).array()
                        val enc = AesGcmCipher.encrypt(plainChunk, derived.sessionKey, nonce, aad)

                        val payload = ByteBuffer.allocate(4 + 4 + 32 + 4 + enc.ciphertext.size)
                            .putInt(idx)
                            .putInt(len)
                            .put(chunkSha)
                            .putInt(enc.ciphertext.size)
                            .put(enc.ciphertext)
                            .array()
                        writeFrame(dos, FRAME_CHUNK, payload)

                        // Per-chunk ACK provides natural backpressure and strict resume tracking.
                        val (ackType, _) = readFrame(dis)
                        require(ackType == FRAME_CHUNK_ACK) { "Missing ACK for chunk $idx" }

                        sentBytes += len
                        repository.markChunkVerified(sessionId, idx, offset, len, Hashing.bytesToHex(chunkSha))
                        val elapsedSec = ((System.currentTimeMillis() - startTime) / 1000.0).coerceAtLeast(0.05)
                        val transferredThisRun = sentBytes - resumeFromChunk.toLong() * chunkSizeBytes
                        _activeProgress.value = ActiveTransferProgress(
                            sessionId = sessionId,
                            fileName = displayName,
                            peerName = peerName,
                            direction = "SEND",
                            bytesTransferred = minOf(sentBytes, totalSize),
                            totalBytes = totalSize,
                            speedBytesPerSec = transferredThisRun / elapsedSec,
                            sasCode = derived.sasCode,
                            status = "Encrypting & sending"
                        )
                    }
                }

                writeFrame(dos, FRAME_DONE, ByteArray(0))
                val (finalType, finalBytes) = readFrame(dis)
                val finalOk = finalType == FRAME_COMPLETE
                val statusMsg = String(finalBytes, Charsets.UTF_8)
                repository.updateSessionStatus(
                    sessionId,
                    if (finalOk) "COMPLETED" else "FAILED",
                    totalChunks,
                    if (finalOk) null else statusMsg
                )
                _activeProgress.value = ActiveTransferProgress(
                    sessionId = sessionId,
                    fileName = displayName,
                    peerName = peerName,
                    direction = "SEND",
                    bytesTransferred = totalSize,
                    totalBytes = totalSize,
                    speedBytesPerSec = 0.0,
                    sasCode = derived.sasCode,
                    status = if (finalOk) "Verified & completed" else "Failed: $statusMsg"
                )
                if (!finalOk) throw IllegalStateException(statusMsg)
                sessionId
            }
        }
    }

    private suspend fun handleIncomingSocket(
        socket: Socket,
        deviceName: String,
        receiveDir: File
    ) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 60_000
                val dis = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
                val dos = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 64 * 1024))

                val (type, payload) = readFrame(dis)
                if (type != FRAME_HELLO) return
                val hello = JSONObject(String(payload, Charsets.UTF_8))

                val sessionId = hello.getString("sessionId")
                val token = hello.getString("token")
                val senderName = hello.optString("senderName", "Peer")
                val rawFileName = hello.getString("fileName")
                val totalSize = hello.getLong("totalSize")
                val chunkSize = hello.getInt("chunkSize").coerceIn(1024, AppConstants.MAX_STREAM_BUFFER_BYTES)
                val totalChunks = hello.getInt("totalChunks").coerceIn(1, 2_000_000)
                val expectedSha = hello.getString("sha256")
                val senderPubKey = Base64Compat.decode(hello.getString("pubKey"))

                val targetFile = PathSanitizer.resolveConfined(receiveDir, rawFileName)
                val ecdh = EcdhPairing()
                val derived = ecdh.deriveSessionSecrets(senderPubKey, token)

                val ack = JSONObject()
                    .put("receiverName", deviceName)
                    .put("sessionTokenEcho", token)
                    .put("pubKey", Base64Compat.encode(ecdh.publicKeyBytes))
                writeFrame(dos, FRAME_HELLO_ACK, ack.toString().toByteArray(Charsets.UTF_8))

                // Mandatory receiver approval with 4-digit SAS verification code.
                val approvalDeferred = CompletableDeferred<Boolean>()
                _pendingApproval.value = PendingApproval(
                    sessionId = sessionId,
                    peerName = senderName,
                    fileName = targetFile.name,
                    fileSizeBytes = totalSize,
                    sasCode = derived.sasCode,
                    decision = approvalDeferred
                )
                val approved = approvalDeferred.await()
                _pendingApproval.value = null

                if (!approved) {
                    writeFrame(dos, FRAME_REJECT, "Rejected by user".toByteArray(Charsets.UTF_8))
                    return
                }

                val resumeChunk = repository.firstMissingChunkIndex(sessionId, totalChunks)
                val tempFile = File(receiveDir, ".${sessionId}.part")

                repository.upsertSession(
                    TransferSessionEntity(
                        sessionId = sessionId,
                        direction = "RECEIVE",
                        tier = "LAN_DIRECT",
                        peerName = senderName,
                        fileName = targetFile.name,
                        filePath = targetFile.absolutePath,
                        totalSizeBytes = totalSize,
                        chunkSizeBytes = chunkSize,
                        totalChunks = totalChunks,
                        verifiedChunks = resumeChunk,
                        expectedSha256Hex = expectedSha,
                        sasCode = derived.sasCode,
                        status = "IN_PROGRESS"
                    )
                )

                val approvePayload = JSONObject().put("resumeFromChunk", resumeChunk)
                writeFrame(dos, FRAME_APPROVE, approvePayload.toString().toByteArray(Charsets.UTF_8))

                val startTime = System.currentTimeMillis()
                var receivedBytes = resumeChunk.toLong() * chunkSize
                RandomAccessFile(tempFile, "rw").use { raf ->
                    while (true) {
                        val (frameType, frameBytes) = readFrame(dis)
                        if (frameType == FRAME_DONE) break
                        require(frameType == FRAME_CHUNK) { "Unexpected frame type: $frameType" }

                        val bb = ByteBuffer.wrap(frameBytes)
                        val chunkIndex = bb.int
                        val plainLen = bb.int
                        val chunkSha = ByteArray(32).also { bb.get(it) }
                        val encLen = bb.int
                        require(encLen in 0..chunkSize + 64 && encLen == bb.remaining()) {
                            "Invalid encrypted chunk framing"
                        }
                        val ciphertext = ByteArray(encLen).also { bb.get(it) }

                        val nonce = AesGcmCipher.counterNonce(0x43585458, chunkIndex.toLong())
                        val aad = ByteBuffer.allocate(8).putInt(chunkIndex).putInt(plainLen).array()
                        val plain = AesGcmCipher.decrypt(ciphertext, derived.sessionKey, nonce, aad)
                        require(plain.size == plainLen) { "Decrypted chunk length mismatch" }
                        require(Hashing.constantTimeEquals(Hashing.sha256Bytes(plain), chunkSha)) {
                            "Chunk $chunkIndex SHA-256 verification failed"
                        }

                        val offset = chunkIndex.toLong() * chunkSize
                        raf.seek(offset)
                        raf.write(plain)
                        repository.markChunkVerified(sessionId, chunkIndex, offset, plainLen, Hashing.bytesToHex(chunkSha))
                        writeFrame(dos, FRAME_CHUNK_ACK, ByteArray(0))

                        receivedBytes += plainLen
                        val elapsedSec = ((System.currentTimeMillis() - startTime) / 1000.0).coerceAtLeast(0.05)
                        val rxThisRun = receivedBytes - resumeChunk.toLong() * chunkSize
                        _activeProgress.value = ActiveTransferProgress(
                            sessionId = sessionId,
                            fileName = targetFile.name,
                            peerName = senderName,
                            direction = "RECEIVE",
                            bytesTransferred = minOf(receivedBytes, totalSize),
                            totalBytes = totalSize,
                            speedBytesPerSec = rxThisRun / elapsedSec,
                            sasCode = derived.sasCode,
                            status = "Receiving & verifying"
                        )
                    }
                }

                // Final full SHA-256 integrity verification before atomic commit.
                val actualSha = Hashing.sha256FileHex(tempFile)
                if (Hashing.constantTimeEquals(actualSha.lowercase(), expectedSha.lowercase())) {
                    if (targetFile.exists()) targetFile.delete()
                    if (!tempFile.renameTo(targetFile)) {
                        tempFile.copyTo(targetFile, overwrite = true)
                        tempFile.delete()
                    }
                    repository.updateSessionStatus(sessionId, "COMPLETED", totalChunks, null)
                    writeFrame(dos, FRAME_COMPLETE, "OK".toByteArray(Charsets.UTF_8))
                    _activeProgress.value = ActiveTransferProgress(
                        sessionId = sessionId,
                        fileName = targetFile.name,
                        peerName = senderName,
                        direction = "RECEIVE",
                        bytesTransferred = totalSize,
                        totalBytes = totalSize,
                        speedBytesPerSec = 0.0,
                        sasCode = derived.sasCode,
                        status = "Verified & saved"
                    )
                } else {
                    tempFile.delete()
                    repository.updateSessionStatus(sessionId, "FAILED", 0, "Global SHA-256 mismatch")
                    writeFrame(dos, FRAME_ERROR, "SHA-256 mismatch".toByteArray(Charsets.UTF_8))
                }
            }
        }
    }

    private fun writeFrame(dos: DataOutputStream, type: Byte, payload: ByteArray) {
        dos.writeByte(type.toInt())
        dos.writeInt(payload.size)
        if (payload.isNotEmpty()) dos.write(payload)
        dos.flush()
    }

    private fun readFrame(dis: DataInputStream): Pair<Byte, ByteArray> {
        val type = dis.readByte()
        val length = dis.readInt()
        require(length in 0..AppConstants.MAX_STREAM_BUFFER_BYTES + 1024) {
            "Rejected frame with oversized length: $length"
        }
        val payload = ByteArray(length)
        if (length > 0) dis.readFully(payload)
        return type to payload
    }

    companion object {
        private const val FRAME_HELLO: Byte = 0x01
        private const val FRAME_HELLO_ACK: Byte = 0x02
        private const val FRAME_APPROVE: Byte = 0x03
        private const val FRAME_REJECT: Byte = 0x04
        private const val FRAME_CHUNK: Byte = 0x10
        private const val FRAME_CHUNK_ACK: Byte = 0x11
        private const val FRAME_DONE: Byte = 0x20
        private const val FRAME_COMPLETE: Byte = 0x21
        private const val FRAME_ERROR: Byte = 0x7F
    }
}
