package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.common.Formatters
import com.example.data.database.CompressedArchiveEntity
import com.example.data.database.TransferSessionEntity
import com.example.engine.media.HardwareCodecInfo
import com.example.transfer.p2p.NetworkTransportKind
import com.example.ui.NetworkStatus
import com.example.ui.components.CxEmptyState
import com.example.ui.components.CxHairlineDivider
import com.example.ui.components.CxKeyValueRow
import com.example.ui.components.CxPanel
import com.example.ui.components.CxSectionHeader
import com.example.ui.components.CxStatusBadge
import com.example.ui.theme.CxHairline
import com.example.ui.theme.CxMonoLargeStyle
import com.example.ui.theme.CxMonoSmallStyle
import com.example.ui.theme.CxMonoStyle
import com.example.ui.theme.CxSuccess
import com.example.ui.theme.CxSuccessContainer
import com.example.ui.theme.CxSurface
import com.example.ui.theme.CxTeal
import com.example.ui.theme.CxTextMuted
import com.example.ui.theme.CxTextPrimary
import com.example.ui.theme.CxTextSecondary
import com.example.ui.theme.CxWarning
import com.example.ui.theme.CxWarningContainer

@Composable
fun HomeScreen(
    archives: List<CompressedArchiveEntity>,
    transfers: List<TransferSessionEntity>,
    networkStatus: NetworkStatus,
    hardwareCodecs: List<HardwareCodecInfo>,
    deviceName: String,
    onNavigateCompress: () -> Unit,
    onNavigateTransfer: (Int) -> Unit,
    onNavigateFiles: () -> Unit
) {
    val totalOriginal = archives.sumOf { it.originalSizeBytes }
    val totalOutput = archives.sumOf { it.outputSizeBytes }
    val totalSaved = (totalOriginal - totalOutput).coerceAtLeast(0L)
    val totalDedupHits = archives.sumOf { it.dedupHits }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        // Storage & Savings Summary
        item {
            CxPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column {
                        Text(
                            text = "SPACE SAVED",
                            style = MaterialTheme.typography.labelMedium,
                            color = CxTextSecondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = Formatters.formatBytes(totalSaved),
                            style = CxMonoLargeStyle,
                            color = if (totalSaved > 0) CxSuccess else CxTextPrimary
                        )
                    }
                    CxStatusBadge(
                        text = if (totalOriginal > 0) Formatters.formatRatio(totalOriginal, totalOutput) else "0.0%",
                        tint = if (totalSaved > 0) CxSuccess else CxTextSecondary,
                        container = if (totalSaved > 0) CxSuccessContainer else MaterialTheme.colorScheme.surfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                CxHairlineDivider()
                Spacer(modifier = Modifier.height(4.dp))
                CxKeyValueRow("Archives created", archives.size.toString())
                CxKeyValueRow("Dedup chunks avoided", totalDedupHits.toString())
                CxKeyValueRow("Device identity", deviceName, monoValue = false)
            }
        }

        // Quick Actions
        item {
            CxSectionHeader("Quick Actions")
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickActionTile(
                    icon = Icons.Outlined.Compress,
                    label = "Analyze &\nPack",
                    testTag = "quick_compress",
                    modifier = Modifier.weight(1f),
                    onClick = onNavigateCompress
                )
                QuickActionTile(
                    icon = Icons.Outlined.SwapHoriz,
                    label = "LAN /\nP2P",
                    testTag = "quick_transfer",
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigateTransfer(0) }
                )
                QuickActionTile(
                    icon = Icons.Outlined.Language,
                    label = "Browser\nLink",
                    testTag = "quick_browser",
                    modifier = Modifier.weight(1f),
                    onClick = { onNavigateTransfer(2) }
                )
            }
        }

        // Network & Hardware Capabilities
        item {
            CxSectionHeader("Device Capabilities")
            Spacer(modifier = Modifier.height(8.dp))
            CxPanel {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Wifi,
                        contentDescription = "Network transport",
                        tint = when (networkStatus.transport) {
                            NetworkTransportKind.WIFI, NetworkTransportKind.ETHERNET -> CxSuccess
                            NetworkTransportKind.CELLULAR -> CxWarning
                            NetworkTransportKind.OFFLINE -> CxTextMuted
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = networkStatus.transport.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = CxTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    CxStatusBadge(
                        text = networkStatus.localIp ?: "No LAN IP",
                        tint = if (networkStatus.localIp != null) CxTeal else CxTextSecondary
                    )
                }
                if (networkStatus.transport == NetworkTransportKind.CELLULAR) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Mobile data often sits behind carrier CGNAT. Remote tab includes a STUN probe to verify direct P2P reachability.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CxWarning
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                CxHairlineDivider()
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = "Hardware encoders",
                        tint = CxTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Hardware Video Encoders",
                        style = MaterialTheme.typography.titleSmall,
                        color = CxTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                if (hardwareCodecs.isEmpty()) {
                    Text(
                        text = "No hardware video encoders confirmed by MediaCodecList on this environment.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CxTextMuted
                    )
                } else {
                    hardwareCodecs.forEach { codec ->
                        CxKeyValueRow(
                            label = codec.displayName,
                            value = codec.codecName,
                            valueColor = CxTeal
                        )
                    }
                }
            }
        }

        // Recent Activity
        item {
            CxSectionHeader(
                title = "Recent Archives",
                trailing = if (archives.isNotEmpty()) {
                    {
                        Text(
                            text = "View all",
                            style = MaterialTheme.typography.labelLarge,
                            color = CxTeal,
                            modifier = Modifier
                                .clickable(onClick = onNavigateFiles)
                                .padding(horizontal = 4.dp, vertical = 6.dp)
                        )
                    }
                } else null
            )
        }

        if (archives.isEmpty() && transfers.isEmpty()) {
            item {
                CxEmptyState(
                    icon = Icons.Outlined.Archive,
                    title = "No archives or transfers yet",
                    subtitle = "Select any file to run entropy analysis, pack a verified .cxpack archive, or share directly over Wi-Fi with zero cloud uploads.",
                    actionLabel = "Open Compress",
                    onAction = onNavigateCompress
                )
            }
        } else {
            items(archives.take(3), key = { it.id }) { item ->
                CxPanel(
                    contentPadding = 12,
                    modifier = Modifier.clickable(onClick = onNavigateFiles)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = item.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = CxTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${Formatters.formatBytes(item.originalSizeBytes)} → ${Formatters.formatBytes(item.outputSizeBytes)}",
                                style = CxMonoSmallStyle,
                                color = CxTextSecondary
                            )
                        }
                        CxStatusBadge(
                            text = Formatters.formatRatio(item.originalSizeBytes, item.outputSizeBytes),
                            tint = if (item.outputSizeBytes <= item.originalSizeBytes) CxSuccess else CxWarning,
                            container = if (item.outputSizeBytes <= item.originalSizeBytes) CxSuccessContainer else CxWarningContainer
                        )
                    }
                }
            }
        }

        if (transfers.isNotEmpty()) {
            item { CxSectionHeader("Recent Transfers") }
            items(transfers.take(3), key = { it.sessionId }) { session ->
                CxPanel(contentPadding = 12) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = session.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                color = CxTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${session.direction} · ${session.peerName} · ${session.tier}",
                                style = CxMonoSmallStyle,
                                color = CxTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        CxStatusBadge(
                            text = session.status,
                            tint = when (session.status) {
                                "COMPLETED" -> CxSuccess
                                "FAILED", "CANCELLED" -> CxWarning
                                else -> CxTeal
                            }
                        )
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun QuickActionTile(
    icon: ImageVector,
    label: String,
    testTag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .heightIn(min = 84.dp)
            .testTag(testTag)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = CxSurface,
        border = BorderStroke(1.dp, CxHairline)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label.replace('\n', ' '),
                tint = CxTeal,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = CxTextPrimary,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
