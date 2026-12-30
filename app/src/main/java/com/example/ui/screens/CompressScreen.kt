package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.core.common.Formatters
import com.example.engine.cxpack.CxpackCodec
import com.example.engine.media.HardwareCodecInfo
import com.example.engine.media.MediaPreset
import com.example.ui.CompressJobMode
import com.example.ui.CompressUiState
import com.example.ui.components.CxEmptyState
import com.example.ui.components.CxHairlineDivider
import com.example.ui.components.CxKeyValueRow
import com.example.ui.components.CxPanel
import com.example.ui.components.CxSectionHeader
import com.example.ui.components.CxStatusBadge
import com.example.ui.components.CxWarningBanner
import com.example.ui.theme.CxError
import com.example.ui.theme.CxErrorContainer
import com.example.ui.theme.CxMonoSmallStyle
import com.example.ui.theme.CxSuccess
import com.example.ui.theme.CxSuccessContainer
import com.example.ui.theme.CxTeal
import com.example.ui.theme.CxTextPrimary
import com.example.ui.theme.CxTextSecondary
import com.example.ui.theme.CxWarning

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompressScreen(
    state: CompressUiState,
    hardwareCodecs: List<HardwareCodecInfo>,
    warnOnHighEntropy: Boolean,
    onPickFile: (android.net.Uri) -> Unit,
    onSelectMode: (CompressJobMode) -> Unit,
    onSelectCodec: (CxpackCodec) -> Unit,
    onToggleDedup: (Boolean) -> Unit,
    onToggleEncrypt: (Boolean) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSelectMediaPreset: (MediaPreset) -> Unit,
    onSelectVideoMime: (String) -> Unit,
    onToggleSignedPdf: (Boolean) -> Unit,
    onRunCompression: () -> Unit
) {
    // Zero-permission SAF document picker & Android Photo Picker (Play Policy compliant)
    val docLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickFile(uri)
    }
    val mediaLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPickFile(uri)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { docLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pick_document_button")
                ) {
                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Pick File")
                }
                OutlinedButton(
                    onClick = {
                        mediaLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pick_media_button")
                ) {
                    Icon(Icons.Outlined.VideoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Photo / Video")
                }
            }
        }

        if (state.isAnalyzing) {
            item {
                CxPanel {
                    Text("Analyzing file entropy & headers...", style = MaterialTheme.typography.titleSmall)
                    Spacer(modifier = Modifier.height(10.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        val analysis = state.analysis
        if (analysis == null && !state.isAnalyzing) {
            item {
                CxEmptyState(
                    icon = Icons.Outlined.FolderOpen,
                    title = "Select a file to analyze",
                    subtitle = "CompressX inspects MIME magic bytes, Shannon entropy, video codec/bitrate, and PDF digital signatures locally using bounded streaming buffers."
                )
            }
        }

        if (analysis != null) {
            item {
                CxSectionHeader("File Analysis")
                Spacer(modifier = Modifier.height(6.dp))
                CxPanel {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = analysis.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            color = CxTextPrimary,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        CxStatusBadge(
                            text = Formatters.formatEntropy(analysis.entropyBitsPerByte),
                            tint = if (analysis.isAlreadyCompressed) CxWarning else CxSuccess
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (analysis.entropyBitsPerByte / 8.0).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (analysis.isAlreadyCompressed) CxWarning else CxTeal
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    CxKeyValueRow("Size", Formatters.formatBytes(analysis.sizeBytes))
                    CxKeyValueRow("Detected MIME", analysis.mimeType)
                    if (analysis.mediaCodec != null) {
                        CxKeyValueRow("Video codec", analysis.mediaCodec)
                        if (analysis.widthPx > 0) {
                            CxKeyValueRow("Resolution", "${analysis.widthPx}×${analysis.heightPx}")
                        }
                        if (analysis.bitrateBps > 0) {
                            CxKeyValueRow("Bitrate", Formatters.formatBitrate(analysis.bitrateBps))
                        }
                        if (analysis.durationMs > 0) {
                            CxKeyValueRow("Duration", Formatters.formatDuration(analysis.durationMs))
                        }
                    }
                    if (analysis.audioCodec != null) {
                        CxKeyValueRow("Audio track", analysis.audioCodec)
                    }
                    if (analysis.isPdf) {
                        CxKeyValueRow(
                            label = "Digital signature",
                            value = if (analysis.pdfHasDigitalSignature) "DETECTED" else "None found",
                            valueColor = if (analysis.pdfHasDigitalSignature) CxWarning else CxSuccess
                        )
                    }
                    CxHairlineDivider(modifier = Modifier.padding(vertical = 6.dp))
                    Text(
                        text = "Recommended: ${analysis.recommendation.label}",
                        style = CxMonoSmallStyle,
                        color = CxTeal
                    )
                }
            }

            if (warnOnHighEntropy && analysis.warningMessage != null) {
                item {
                    CxWarningBanner(message = analysis.warningMessage)
                }
            }

            item {
                CxSectionHeader("Operation Mode")
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = state.mode == CompressJobMode.CXPACK_LOSSLESS,
                        onClick = { onSelectMode(CompressJobMode.CXPACK_LOSSLESS) },
                        label = { Text("Lossless .cxpack") },
                        modifier = Modifier.testTag("mode_cxpack_lossless")
                    )
                    FilterChip(
                        selected = state.mode == CompressJobMode.CXPACK_STORE,
                        onClick = { onSelectMode(CompressJobMode.CXPACK_STORE) },
                        label = { Text("Package Only") },
                        modifier = Modifier.testTag("mode_cxpack_store")
                    )
                    if (analysis.mediaCodec != null) {
                        FilterChip(
                            selected = state.mode == CompressJobMode.VIDEO_TRANSCODE,
                            onClick = { onSelectMode(CompressJobMode.VIDEO_TRANSCODE) },
                            label = { Text("Video Transcode") },
                            modifier = Modifier.testTag("mode_video")
                        )
                    }
                    if (analysis.isPdf) {
                        FilterChip(
                            selected = state.mode == CompressJobMode.PDF_OPTIMIZE,
                            onClick = { onSelectMode(CompressJobMode.PDF_OPTIMIZE) },
                            label = { Text("Safe PDF") },
                            modifier = Modifier.testTag("mode_pdf")
                        )
                    }
                }
            }

            // Mode-specific options
            item {
                CxPanel {
                    when (state.mode) {
                        CompressJobMode.CXPACK_LOSSLESS, CompressJobMode.CXPACK_STORE -> {
                            if (state.mode == CompressJobMode.CXPACK_LOSSLESS) {
                                Text("Compression Codec", style = MaterialTheme.typography.titleSmall)
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = state.codec == CxpackCodec.DEFLATE,
                                        onClick = { onSelectCodec(CxpackCodec.DEFLATE) },
                                        label = { Text("Deflate-9 (Ratio)") }
                                    )
                                    FilterChip(
                                        selected = state.codec == CxpackCodec.LZ4,
                                        onClick = { onSelectCodec(CxpackCodec.LZ4) },
                                        label = { Text("LZ4 (Fast)") }
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("FastCDC Deduplication", style = MaterialTheme.typography.titleSmall)
                                    Text("Rolling hash + SHA-256 chunk dedup", style = MaterialTheme.typography.bodySmall, color = CxTextSecondary)
                                }
                                Switch(checked = state.enableDedup, onCheckedChange = onToggleDedup)
                            }
                            CxHairlineDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Outlined.Lock, contentDescription = null, tint = CxTeal, modifier = Modifier.size(16.dp))
                                        Text("AES-256-GCM Encryption", style = MaterialTheme.typography.titleSmall)
                                    }
                                    Text("PBKDF2 key derivation inside .cxpack header", style = MaterialTheme.typography.bodySmall, color = CxTextSecondary)
                                }
                                Switch(checked = state.encryptArchive, onCheckedChange = onToggleEncrypt)
                            }
                            if (state.encryptArchive) {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedTextField(
                                    value = state.passwordInput,
                                    onValueChange = onPasswordChange,
                                    label = { Text("Archive Password") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    modifier = Modifier.fillMaxWidth().testTag("cxpack_password_input")
                                )
                            }
                        }

                        CompressJobMode.VIDEO_TRANSCODE -> {
                            Text("Preset", style = MaterialTheme.typography.titleSmall)
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MediaPreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = state.mediaPreset == preset,
                                        onClick = { onSelectMediaPreset(preset) },
                                        label = { Text(preset.label) }
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(state.mediaPreset.description, style = MaterialTheme.typography.bodySmall, color = CxTextSecondary)
                            Spacer(modifier = Modifier.height(10.dp))
                            if (hardwareCodecs.isEmpty()) {
                                CxWarningBanner("No hardware video encoders confirmed by MediaCodecList on this device.")
                            } else {
                                Text("Hardware Encoder", style = MaterialTheme.typography.titleSmall)
                                Spacer(modifier = Modifier.height(6.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    hardwareCodecs.forEach { codec ->
                                        FilterChip(
                                            selected = state.selectedVideoMime == codec.mimeType,
                                            onClick = { onSelectVideoMime(codec.mimeType) },
                                            label = { Text(codec.displayName) }
                                        )
                                    }
                                }
                            }
                        }

                        CompressJobMode.PDF_OPTIMIZE -> {
                            Text("Safe Flate Stream Optimization", style = MaterialTheme.typography.titleSmall)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Compresses uncompressed PDF streams losslessly. Preserves original bytes verbatim if size does not decrease.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CxTextSecondary
                            )
                            if (analysis.pdfHasDigitalSignature) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = state.allowSignedPdfEdit,
                                        onCheckedChange = onToggleSignedPdf,
                                        modifier = Modifier.testTag("signed_pdf_confirm_checkbox")
                                    )
                                    Text(
                                        text = "I understand modifying this signed PDF will break its digital signature.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = CxWarning
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (state.isRunning) {
                item {
                    CxPanel {
                        Text(state.statusText.ifBlank { "Working..." }, style = MaterialTheme.typography.titleSmall)
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { state.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            state.errorMessage?.let { err ->
                item {
                    CxWarningBanner(
                        message = err,
                        accent = CxError,
                        container = CxErrorContainer
                    )
                }
            }

            state.lastResultSummary?.let { summary ->
                item {
                    CxWarningBanner(
                        message = summary,
                        icon = Icons.Outlined.CheckCircle,
                        accent = CxSuccess,
                        container = CxSuccessContainer
                    )
                }
            }

            item {
                Button(
                    onClick = onRunCompression,
                    enabled = !state.isRunning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("run_compression_button")
                ) {
                    Text(
                        text = when (state.mode) {
                            CompressJobMode.CXPACK_LOSSLESS -> "Pack Verified .cxpack"
                            CompressJobMode.CXPACK_STORE -> "Package .cxpack (Store)"
                            CompressJobMode.VIDEO_TRANSCODE -> "Start Hardware Transcode"
                            CompressJobMode.PDF_OPTIMIZE -> "Optimize PDF Copy"
                        }
                    )
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}
