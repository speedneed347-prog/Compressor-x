package com.example.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.common.AppConstants
import com.example.core.common.Hashing
import com.example.core.security.AesGcmCipher
import com.example.core.security.PathSanitizer
import com.example.core.storage.FileAnalysis
import com.example.data.database.CompressedArchiveEntity
import com.example.data.database.TransferSessionEntity
import com.example.data.preferences.UserSettings
import com.example.di.AppContainer
import com.example.engine.cxpack.ContainerReader
import com.example.engine.cxpack.ContainerWriter
import com.example.engine.cxpack.CxpackCodec
import com.example.engine.cxpack.CxpackVerifyResult
import com.example.engine.media.HardwareCodecInfo
import com.example.engine.media.HardwareMediaEngine
import com.example.engine.media.MediaPreset
import com.example.engine.pdf.SafePdfOptimizer
import com.example.service.TransferForegroundService
import com.example.transfer.browser.BrowserPortalState
import com.example.transfer.lan.ActiveTransferProgress
import com.example.transfer.lan.DiscoveredPeer
import com.example.transfer.lan.PendingApproval
import com.example.transfer.p2p.NetworkInfoHelper
import com.example.transfer.p2p.NetworkTransportKind
import com.example.transfer.webrtc.MqttSignalingState
import com.example.transfer.webrtc.NatProbeResult
import com.example.transfer.webrtc.StunNatProbe
import com.example.transfer.wifidirect.WifiDirectState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class CompressJobMode(val label: String) {
    CXPACK_LOSSLESS("Lossless .cxpack"),
    CXPACK_STORE("Package Only"),
    VIDEO_TRANSCODE("Video Transcode"),
    PDF_OPTIMIZE("Safe PDF")
}

data class CompressUiState(
    val selectedUri: Uri? = null,
    val analysis: FileAnalysis? = null,
    val isAnalyzing: Boolean = false,
    val mode: CompressJobMode = CompressJobMode.CXPACK_LOSSLESS,
    val codec: CxpackCodec = CxpackCodec.DEFLATE,
    val enableDedup: Boolean = true,
    val encryptArchive: Boolean = false,
    val passwordInput: String = "",
    val mediaPreset: MediaPreset = MediaPreset.BALANCED,
    val selectedVideoMime: String = "",
    val allowSignedPdfEdit: Boolean = false,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val lastResultSummary: String? = null,
    val errorMessage: String? = null
)

data class NetworkStatus(
    val localIp: String?,
    val transport: NetworkTransportKind
)

data class FilesFeedback(
    val message: String? = null,
    val isError: Boolean = false,
    val verifyResult: CxpackVerifyResult? = null
)

class CompressXViewModel(private val container: AppContainer) : ViewModel() {

    val settings: StateFlow<UserSettings> = container.preferences.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserSettings())

    val archives: StateFlow<List<CompressedArchiveEntity>> = container.repository.archives
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val transferSessions: StateFlow<List<TransferSessionEntity>> = container.repository.transferSessions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val discoveredPeers: StateFlow<List<DiscoveredPeer>> = container.lanEngine.peers
    val pendingApproval: StateFlow<PendingApproval?> = container.lanEngine.pendingApproval
    val activeTransfer: StateFlow<ActiveTransferProgress?> = container.lanEngine.activeProgress
    val lanListeningPort: StateFlow<Int?> = container.lanEngine.listeningPort
    val wifiDirectState: StateFlow<WifiDirectState> = container.wifiDirectManager.state
    val browserPortalState: StateFlow<BrowserPortalState> = container.browserPortal.state
    val mqttState: StateFlow<MqttSignalingState> = container.mqttSignaling.state

    private val _hardwareCodecs = MutableStateFlow<List<HardwareCodecInfo>>(emptyList())
    val hardwareCodecs: StateFlow<List<HardwareCodecInfo>> = _hardwareCodecs.asStateFlow()

    private val _networkStatus = MutableStateFlow(NetworkStatus(null, NetworkTransportKind.OFFLINE))
    val networkStatus: StateFlow<NetworkStatus> = _networkStatus.asStateFlow()

    private val _compressState = MutableStateFlow(CompressUiState())
    val compressState: StateFlow<CompressUiState> = _compressState.asStateFlow()

    private val _filesFeedback = MutableStateFlow(FilesFeedback())
    val filesFeedback: StateFlow<FilesFeedback> = _filesFeedback.asStateFlow()

    private val _natProbeResult = MutableStateFlow<NatProbeResult?>(null)
    val natProbeResult: StateFlow<NatProbeResult?> = _natProbeResult.asStateFlow()

    private val _isProbingNat = MutableStateFlow(false)
    val isProbingNat: StateFlow<Boolean> = _isProbingNat.asStateFlow()

    private val _remotePin = MutableStateFlow(AesGcmCipher.generatePairingPin())
    val remotePin: StateFlow<String> = _remotePin.asStateFlow()

    private val _localManualSdp = MutableStateFlow("")
    val localManualSdp: StateFlow<String> = _localManualSdp.asStateFlow()

    private val _transferStatusMessage = MutableStateFlow<String?>(null)
    val transferStatusMessage: StateFlow<String?> = _transferStatusMessage.asStateFlow()

    private var lanReceiverJob: Job? = null
    private var browserPortalJob: Job? = null
    private var activeCompressJob: Job? = null

    init {
        refreshEnvironment()
    }

    fun refreshEnvironment() {
        viewModelScope.launch(Dispatchers.IO) {
            val codecs = runCatching { HardwareMediaEngine.probeHardwareVideoEncoders() }.getOrDefault(emptyList())
            _hardwareCodecs.value = codecs
            if (_compressState.value.selectedVideoMime.isBlank() && codecs.isNotEmpty()) {
                _compressState.update { it.copy(selectedVideoMime = codecs.first().mimeType) }
            }
            val ip = NetworkInfoHelper.getLocalIpv4Address()
            val transport = NetworkInfoHelper.getActiveTransport(container.appContext)
            _networkStatus.value = NetworkStatus(ip, transport)
        }
    }

    // ---- File Analysis & Compression ----

    fun selectFileForCompression(uri: Uri) {
        _compressState.update {
            it.copy(
                selectedUri = uri,
                isAnalyzing = true,
                errorMessage = null,
                lastResultSummary = null,
                allowSignedPdfEdit = false
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { container.fileAnalyzer.analyzeUri(uri) }
                .onSuccess { analysis ->
                    val recommendedMode = when {
                        analysis.isPdf -> CompressJobMode.PDF_OPTIMIZE
                        analysis.mediaCodec != null && _hardwareCodecs.value.isNotEmpty() -> CompressJobMode.VIDEO_TRANSCODE
                        analysis.isAlreadyCompressed -> CompressJobMode.CXPACK_STORE
                        else -> CompressJobMode.CXPACK_LOSSLESS
                    }
                    val preferredCodec = if (settings.value.defaultCodec == "LZ4") CxpackCodec.LZ4 else CxpackCodec.DEFLATE
                    _compressState.update {
                        it.copy(
                            analysis = analysis,
                            isAnalyzing = false,
                            mode = recommendedMode,
                            codec = preferredCodec,
                            enableDedup = settings.value.enableDeduplication
                        )
                    }
                }
                .onFailure { err ->
                    _compressState.update {
                        it.copy(isAnalyzing = false, errorMessage = "Failed to analyze file: ${err.message}")
                    }
                }
        }
    }

    fun setCompressMode(mode: CompressJobMode) = _compressState.update { it.copy(mode = mode, errorMessage = null) }
    fun setCompressCodec(codec: CxpackCodec) = _compressState.update { it.copy(codec = codec) }
    fun setEnableDedup(enabled: Boolean) = _compressState.update { it.copy(enableDedup = enabled) }
    fun setEncryptArchive(enabled: Boolean) = _compressState.update { it.copy(encryptArchive = enabled) }
    fun setPasswordInput(pw: String) = _compressState.update { it.copy(passwordInput = pw) }
    fun setMediaPreset(preset: MediaPreset) = _compressState.update { it.copy(mediaPreset = preset) }
    fun setVideoMime(mime: String) = _compressState.update { it.copy(selectedVideoMime = mime) }
    fun setAllowSignedPdfEdit(allow: Boolean) = _compressState.update { it.copy(allowSignedPdfEdit = allow) }

    fun runCompression() {
        val state = _compressState.value
        val uri = state.selectedUri ?: return
        val analysis = state.analysis ?: return

        if (state.mode == CompressJobMode.PDF_OPTIMIZE && analysis.pdfHasDigitalSignature && !state.allowSignedPdfEdit) {
            _compressState.update {
                it.copy(errorMessage = "Confirm digital signature warning before optimizing this PDF.")
            }
            return
        }
        if ((state.mode == CompressJobMode.CXPACK_LOSSLESS || state.mode == CompressJobMode.CXPACK_STORE) &&
            state.encryptArchive && state.passwordInput.length < 4
        ) {
            _compressState.update {
                it.copy(errorMessage = "Enter a password of at least 4 characters to encrypt this .cxpack.")
            }
            return
        }

        activeCompressJob?.cancel()
        activeCompressJob = viewModelScope.launch(Dispatchers.IO) {
            _compressState.update { it.copy(isRunning = true, progress = 0f, statusText = "Preparing...", errorMessage = null, lastResultSummary = null) }
            TransferForegroundService.updateStatus(container.appContext, "Compressing ${analysis.displayName}", "Streaming safely...", 0)

            val result = runCatching {
                when (state.mode) {
                    CompressJobMode.CXPACK_LOSSLESS, CompressJobMode.CXPACK_STORE -> {
                        val effectiveCodec = if (state.mode == CompressJobMode.CXPACK_STORE) CxpackCodec.STORE else state.codec
                        val outName = PathSanitizer.sanitizeFilename(analysis.displayName, "file") + ".cxpack"
                        val outFile = uniqueFile(container.archivesDir, outName)
                        val pw = if (state.encryptArchive) state.passwordInput.toCharArray() else null
                        val packResult = container.appContext.contentResolver.openInputStream(uri)?.use { input ->
                            ContainerWriter().write(
                                input = input,
                                outputFile = outFile,
                                originalFileName = analysis.displayName,
                                mimeType = analysis.mimeType,
                                expectedOriginalSize = analysis.sizeBytes,
                                codec = effectiveCodec,
                                enableDedup = state.enableDedup,
                                password = pw,
                                onProgress = { done, total ->
                                    val frac = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                                    _compressState.update { it.copy(progress = frac, statusText = "Packing chunks (${(frac * 100).toInt()}%)") }
                                }
                            )
                        } ?: throw IllegalStateException("Cannot open input stream for selected file")

                        if (settings.value.verifySha256AfterPack) {
                            _compressState.update { it.copy(progress = 0.96f, statusText = "Verifying SHA-256 integrity...") }
                            val verify = ContainerReader().verify(outFile, pw)
                            check(verify.isValid) { verify.errorMessage ?: "Integrity verification failed" }
                        }

                        container.repository.saveArchive(
                            CompressedArchiveEntity(
                                id = UUID.randomUUID().toString(),
                                displayName = outFile.name,
                                filePath = outFile.absolutePath,
                                mode = if (state.mode == CompressJobMode.CXPACK_STORE) "cxpack_store" else "cxpack_${effectiveCodec.name.lowercase()}",
                                originalSizeBytes = packResult.originalSizeBytes,
                                outputSizeBytes = packResult.archiveSizeBytes,
                                sha256Hex = packResult.globalSha256Hex,
                                chunkCount = packResult.chunkCount,
                                dedupHits = packResult.dedupHits,
                                dedupSavedBytes = packResult.dedupSavedBytes,
                                isEncrypted = packResult.isEncrypted
                            )
                        )
                        "Packed ${outFile.name}: ${packResult.chunkCount} chunks, ${packResult.dedupHits} dedup hit(s), SHA-256 verified"
                    }

                    CompressJobMode.VIDEO_TRANSCODE -> {
                        val mime = state.selectedVideoMime.ifBlank {
                            _hardwareCodecs.value.firstOrNull()?.mimeType
                                ?: throw IllegalStateException("No hardware video encoder detected on this device")
                        }
                        val base = PathSanitizer.sanitizeFilename(analysis.displayName.substringBeforeLast('.'), "video")
                        val outFile = uniqueFile(container.optimizedDir, "${base}_${state.mediaPreset.label.lowercase()}.mp4")
                        val res = HardwareMediaEngine.transcodeVideo(
                            context = container.appContext,
                            inputUri = uri,
                            outputFile = outFile,
                            originalSizeBytes = analysis.sizeBytes,
                            targetMime = mime,
                            preset = state.mediaPreset,
                            onProgress = { p ->
                                _compressState.update { it.copy(progress = p, statusText = "Transcoding (${(p * 100).toInt()}%)") }
                            }
                        )
                        container.repository.saveArchive(
                            CompressedArchiveEntity(
                                id = UUID.randomUUID().toString(),
                                displayName = outFile.name,
                                filePath = outFile.absolutePath,
                                mode = "video_transcode",
                                originalSizeBytes = res.originalSizeBytes,
                                outputSizeBytes = res.outputSizeBytes,
                                sha256Hex = res.sha256Hex,
                                chunkCount = 1,
                                dedupHits = 0,
                                dedupSavedBytes = 0L,
                                isEncrypted = false
                            )
                        )
                        "Transcoded with $mime${if (res.audioPassedThrough) " (audio passthrough)" else ""}"
                    }

                    CompressJobMode.PDF_OPTIMIZE -> {
                        val base = PathSanitizer.sanitizeFilename(analysis.displayName.substringBeforeLast('.'), "document")
                        val outFile = uniqueFile(container.optimizedDir, "${base}_optimized.pdf")
                        val res = container.appContext.contentResolver.openInputStream(uri)?.use { input ->
                            SafePdfOptimizer.optimize(
                                input = input,
                                outputFile = outFile,
                                allowSignedModification = state.allowSignedPdfEdit,
                                onProgress = { p ->
                                    _compressState.update { it.copy(progress = p, statusText = "Optimizing PDF (${(p * 100).toInt()}%)") }
                                }
                            )
                        } ?: throw IllegalStateException("Cannot open PDF stream")

                        container.repository.saveArchive(
                            CompressedArchiveEntity(
                                id = UUID.randomUUID().toString(),
                                displayName = outFile.name,
                                filePath = outFile.absolutePath,
                                mode = "pdf_optimize",
                                originalSizeBytes = res.originalSizeBytes,
                                outputSizeBytes = res.outputSizeBytes,
                                sha256Hex = res.sha256Hex,
                                chunkCount = 1,
                                dedupHits = 0,
                                dedupSavedBytes = 0L,
                                isEncrypted = false
                            )
                        )
                        if (res.keptOriginalBecauseOptimal) {
                            "PDF is already optimal; original preserved unchanged"
                        } else {
                            "Optimized ${res.streamsCompressed} PDF stream(s) safely"
                        }
                    }
                }
            }

            TransferForegroundService.stop(container.appContext)
            result.onSuccess { msg ->
                _compressState.update {
                    it.copy(isRunning = false, progress = 1f, statusText = "Done", lastResultSummary = msg)
                }
            }.onFailure { err ->
                _compressState.update {
                    it.copy(isRunning = false, progress = 0f, statusText = "", errorMessage = err.message ?: "Operation failed")
                }
            }
        }
    }

    // ---- Files / Archive Operations ----

    fun verifyArchive(entity: CompressedArchiveEntity, password: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = File(entity.filePath)
            if (!file.exists()) {
                _filesFeedback.value = FilesFeedback("File missing on disk", isError = true)
                return@launch
            }
            if (entity.filePath.endsWith(".cxpack", ignoreCase = true)) {
                runCatching { ContainerReader().verify(file, password?.toCharArray()) }
                    .onSuccess { res ->
                        _filesFeedback.value = FilesFeedback(
                            message = if (res.isValid) "Integrity OK (${res.verifiedChunks}/${res.chunkCount} chunks)" else res.errorMessage,
                            isError = !res.isValid,
                            verifyResult = res
                        )
                    }
                    .onFailure { e ->
                        _filesFeedback.value = FilesFeedback(e.message ?: "Verification failed", isError = true)
                    }
            } else {
                val actual = Hashing.sha256FileHex(file)
                val ok = Hashing.constantTimeEquals(actual.lowercase(), entity.sha256Hex.lowercase())
                _filesFeedback.value = FilesFeedback(
                    message = if (ok) "SHA-256 matches recorded checksum" else "SHA-256 mismatch detected",
                    isError = !ok
                )
            }
        }
    }

    fun extractArchive(entity: CompressedArchiveEntity, password: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = File(entity.filePath)
            runCatching {
                ContainerReader().extract(file, container.receivedDir, password?.toCharArray())
            }.onSuccess { extracted ->
                _filesFeedback.value = FilesFeedback("Extracted & verified: ${extracted.name}", isError = false)
            }.onFailure { e ->
                _filesFeedback.value = FilesFeedback(e.message ?: "Extract failed", isError = true)
            }
        }
    }

    fun deleteArchive(entity: CompressedArchiveEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { File(entity.filePath).delete() }
            container.repository.deleteArchive(entity.id)
            _filesFeedback.value = FilesFeedback("Removed ${entity.displayName}")
        }
    }

    fun clearFilesFeedback() {
        _filesFeedback.value = FilesFeedback()
    }

    fun listReceivedFiles(): List<File> =
        container.receivedDir.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    // ---- Hybrid P2P Transfer Actions ----

    fun startLanReceiverAndDiscovery() {
        refreshEnvironment()
        container.lanEngine.startDiscovery()
        if (lanReceiverJob?.isActive == true) return
        lanReceiverJob = viewModelScope.launch(Dispatchers.IO) {
            container.lanEngine.startReceiver(
                deviceName = settings.value.deviceName,
                receiveDir = container.receivedDir,
                preferredPort = AppConstants.DEFAULT_LAN_PORT
            )
        }
        _transferStatusMessage.value = "LAN discovery & encrypted receiver active"
    }

    fun stopLanReceiverAndDiscovery() {
        container.lanEngine.stopDiscovery()
        container.lanEngine.stopReceiver()
        lanReceiverJob?.cancel()
        lanReceiverJob = null
        _transferStatusMessage.value = "LAN receiver stopped"
    }

    fun respondToPendingApproval(approved: Boolean) {
        pendingApproval.value?.decision?.complete(approved)
    }

    fun sendFileOverLan(host: String, port: Int, file: File, displayName: String, tierLabel: String = "LAN_DIRECT") {
        viewModelScope.launch(Dispatchers.IO) {
            TransferForegroundService.updateStatus(container.appContext, "Sending $displayName", "Connecting to $host:$port...", -1)
            val sha = Hashing.sha256FileHex(file)
            container.lanEngine.sendFileToPeer(
                host = host,
                port = port,
                file = file,
                displayName = displayName,
                senderDeviceName = settings.value.deviceName,
                expectedSha256Hex = sha,
                tierLabel = tierLabel
            ).onSuccess {
                _transferStatusMessage.value = "Transfer verified & completed"
            }.onFailure { e ->
                _transferStatusMessage.value = "Transfer failed: ${e.message}"
            }
            TransferForegroundService.stop(container.appContext)
        }
    }

    fun sendUriOverLan(host: String, port: Int, uri: Uri, tierLabel: String = "LAN_DIRECT") {
        viewModelScope.launch(Dispatchers.IO) {
            val (name, _) = container.fileAnalyzer.queryDisplayNameAndSize(uri)
            val staged = stageUriToCache(uri, name) ?: run {
                _transferStatusMessage.value = "Unable to read selected file"
                return@launch
            }
            sendFileOverLan(host, port, staged, name, tierLabel)
        }
    }

    fun startWifiDirectDiscovery() = container.wifiDirectManager.startDiscovery()
    fun createWifiDirectGroup() = container.wifiDirectManager.createGroup()
    fun stopWifiDirect() = container.wifiDirectManager.stop()

    fun startBrowserPortalForFile(file: File, displayName: String) {
        refreshEnvironment()
        browserPortalJob?.cancel()
        browserPortalJob = viewModelScope.launch(Dispatchers.IO) {
            val sha = Hashing.sha256FileHex(file)
            container.browserPortal.start(
                file = file,
                displayName = displayName,
                sha256Hex = sha,
                preferredPort = settings.value.portalPort
            )
        }
    }

    fun startBrowserPortalForUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val (name, _) = container.fileAnalyzer.queryDisplayNameAndSize(uri)
            val staged = stageUriToCache(uri, name) ?: run {
                _transferStatusMessage.value = "Could not stage file for browser portal"
                return@launch
            }
            startBrowserPortalForFile(staged, name)
        }
    }

    fun stopBrowserPortal() {
        container.browserPortal.stop()
        browserPortalJob?.cancel()
    }

    // ---- Tier 4: Zero-Config Remote P2P Signaling & STUN NAT Probe ----

    fun regenerateRemotePin() {
        _remotePin.value = AesGcmCipher.generatePairingPin()
    }

    fun setRemotePin(pin: String) {
        _remotePin.value = pin.filter { it.isDigit() || it.isLetter() }.take(16)
    }

    fun connectRemoteSignaling() {
        val pin = _remotePin.value
        if (pin.length < 4) {
            _transferStatusMessage.value = "Enter at least a 4-character pairing PIN"
            return
        }
        container.mqttSignaling.connect(
            sessionSecret = pin,
            preferredBrokerUrl = settings.value.mqttBrokerUrl,
            allowFallback = true
        )
    }

    fun disconnectRemoteSignaling() {
        container.mqttSignaling.disconnect()
    }

    fun publishEncryptedOffer(sdpText: String) {
        val ok = container.mqttSignaling.publishEncrypted("offer", sdpText)
        _transferStatusMessage.value = if (ok) {
            "Encrypted offer published to ephemeral MQTT topic"
        } else {
            "Connect to signaling broker first"
        }
    }

    fun generateLocalOfferBundle() {
        val pin = _remotePin.value
        val ip = NetworkInfoHelper.getLocalIpv4Address() ?: "unknown"
        val mapped = _natProbeResult.value?.primaryReflexiveAddress ?: "probe-pending"
        val raw = "CX-SDP-V1|pin=$pin|dev=${settings.value.deviceName}|lan=$ip:${AppConstants.DEFAULT_LAN_PORT}|srflx=$mapped|ts=${System.currentTimeMillis()}"
        _localManualSdp.value = raw
        if (container.mqttSignaling.state.value.connected) {
            container.mqttSignaling.publishEncrypted("offer", raw)
        }
    }

    fun runStunNatProbe() {
        if (_isProbingNat.value) return
        viewModelScope.launch {
            _isProbingNat.value = true
            _natProbeResult.value = StunNatProbe.probe()
            _isProbingNat.value = false
        }
    }

    // ---- Settings ----

    fun updateDeviceName(name: String) = viewModelScope.launch { container.preferences.setDeviceName(name) }
    fun updateDefaultCodec(codec: String) = viewModelScope.launch { container.preferences.setDefaultCodec(codec) }
    fun updateMqttBrokerUrl(url: String) = viewModelScope.launch { container.preferences.setMqttBrokerUrl(url) }
    fun updatePortalPort(port: Int) = viewModelScope.launch { container.preferences.setPortalPort(port) }
    fun updateWarnHighEntropy(enabled: Boolean) = viewModelScope.launch { container.preferences.setWarnOnHighEntropy(enabled) }
    fun updateVerifySha256(enabled: Boolean) = viewModelScope.launch { container.preferences.setVerifySha256(enabled) }
    fun updateEnableDedup(enabled: Boolean) = viewModelScope.launch { container.preferences.setEnableDedup(enabled) }

    fun getFileProviderUri(file: File): Uri =
        androidx.core.content.FileProvider.getUriForFile(
            container.appContext,
            "${container.appContext.packageName}.fileprovider",
            file
        )

    private suspend fun stageUriToCache(uri: Uri, rawName: String): File? = withContext(Dispatchers.IO) {
        runCatching {
            val safe = PathSanitizer.sanitizeFilename(rawName, "shared_file")
            val dest = File(container.stagingDir, safe)
            container.appContext.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().buffered(AppConstants.IO_READ_BUFFER_BYTES).use { out ->
                    input.copyTo(out, AppConstants.IO_READ_BUFFER_BYTES)
                }
            } ?: return@runCatching null
            dest
        }.getOrNull()
    }

    private fun uniqueFile(dir: File, desiredName: String): File {
        dir.mkdirs()
        val candidate = File(dir, desiredName)
        if (!candidate.exists()) return candidate
        val stem = desiredName.substringBeforeLast('.')
        val ext = desiredName.substringAfterLast('.', "")
        var i = 1
        while (true) {
            val next = if (ext.isNotEmpty() && desiredName.contains('.')) {
                File(dir, "${stem}_$i.$ext")
            } else {
                File(dir, "${desiredName}_$i")
            }
            if (!next.exists()) return next
            i++
        }
    }

    override fun onCleared() {
        container.lanEngine.stopDiscovery()
        container.lanEngine.stopReceiver()
        container.browserPortal.stop()
        container.mqttSignaling.disconnect()
        container.wifiDirectManager.stop()
        super.onCleared()
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            CompressXViewModel(container) as T
    }
}
