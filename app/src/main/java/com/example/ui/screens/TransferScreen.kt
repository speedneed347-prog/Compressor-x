package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.common.AppConstants
import com.example.core.common.Formatters
import com.example.core.security.SignalCrypto
import com.example.transfer.browser.BrowserPortalState
import com.example.transfer.lan.ActiveTransferProgress
import com.example.transfer.lan.DiscoveredPeer
import com.example.transfer.webrtc.MqttSignalingState
import com.example.transfer.webrtc.NatProbeResult
import com.example.transfer.wifidirect.WifiDirectState
import com.example.ui.components.CxEmptyState
import com.example.ui.components.CxHairlineDivider
import com.example.ui.components.CxKeyValueRow
import com.example.ui.components.CxPanel
import com.example.ui.components.CxSectionHeader
import com.example.ui.components.CxStatusBadge
import com.example.ui.components.CxWarningBanner
import com.example.ui.theme.CxMonoSmallStyle
import com.example.ui.theme.CxMonoStyle
import com.example.ui.theme.CxSuccess
import com.example.ui.theme.CxSuccessContainer
import com.example.ui.theme.CxTeal
import com.example.ui.theme.CxTextPrimary
import com.example.ui.theme.CxTextSecondary
import com.example.ui.theme.CxWarning

@Composable
fun TransferScreen(
    selectedTier: Int,
    onSelectTier: (Int) -> Unit,
    localIp: String?,
    lanListeningPort: Int?,
    discoveredPeers: List<DiscoveredPeer>,
    activeTransfer: ActiveTransferProgress?,
    wifiDirectState: WifiDirectState,
    browserPortalState: BrowserPortalState,
    mqttState: MqttSignalingState,
    natProbeResult: NatProbeResult?,
    isProbingNat: Boolean,
    remotePin: String,
    localManualSdp: String,
    statusMessage: String?,
    onStartLan: () -> Unit,
    onStopLan: () -> Unit,
    onSendUriToPeer: (String, Int, Uri, String) -> Unit,
    onRequestWifiDirectPermissionsAndStart: () -> Unit,
    onCreateWifiDirectGroup: () -> Unit,
    onStopWifiDirect: () -> Unit,
    onStartBrowserPortal: (Uri) -> Unit,
    onStopBrowserPortal: () -> Unit,
    onRegeneratePin: () -> Unit,
    onPinChange: (String) -> Unit,
    onConnectMqtt: () -> Unit,
    onDisconnectMqtt: () -> Unit,
    onGenerateManualSdp: () -> Unit,
    onPublishOffer: (String) -> Unit,
    onProbeNat: () -> Unit
) {
    val context = LocalContext.current
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(AppConstants.DEFAULT_LAN_PORT.toString()) }
    var pendingTarget by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var remoteSdpInput by remember { mutableStateOf("") }

    val sendFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pendingTarget
        if (uri != null && target != null) {
            onSendUriToPeer(target.first, target.second, uri, if (selectedTier == 1) "WIFI_DIRECT" else "LAN_DIRECT")
        }
    }
    val portalFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onStartBrowserPortal(uri)
    }

    val tierLabels = listOf("LAN", "Wi-Fi P2P", "Browser", "Remote")

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        item {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                tierLabels.forEachIndexed { index, label ->
                    SegmentedButton(
                        selected = selectedTier == index,
                        onClick = { onSelectTier(index) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = tierLabels.size),
                        modifier = Modifier.testTag("tier_tab_$index")
                    ) {
                        Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        activeTransfer?.let { tx ->
            item {
                CxPanel {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${tx.direction}: ${tx.fileName}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        CxStatusBadge("SAS ${tx.sasCode}", tint = CxTeal)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val frac = if (tx.totalBytes > 0) (tx.bytesTransferred.toFloat() / tx.totalBytes).coerceIn(0f, 1f) else 0f
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(6.dp))
                    CxKeyValueRow("Peer", tx.peerName, monoValue = false)
                    CxKeyValueRow("Progress", "${Formatters.formatBytes(tx.bytesTransferred)} / ${Formatters.formatBytes(tx.totalBytes)}")
                    if (tx.speedBytesPerSec > 0) {
                        val rem = (tx.totalBytes - tx.bytesTransferred).coerceAtLeast(0L)
                        CxKeyValueRow("Speed / ETA", "${Formatters.formatSpeed(tx.speedBytesPerSec)} · ${Formatters.formatEta(rem, tx.speedBytesPerSec)}")
                    }
                    Text(tx.status, style = CxMonoSmallStyle, color = CxTeal)
                }
            }
        }

        when (selectedTier) {
            // Tier 1: LAN Direct (NSD + TCP + ECDH + AES-256-GCM)
            0 -> {
                item {
                    CxPanel {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("LAN Direct (Offline)", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = if (lanListeningPort != null) "Listening on ${localIp ?: "0.0.0.0"}:$lanListeningPort" else "mDNS discovery idle",
                                    style = CxMonoSmallStyle,
                                    color = if (lanListeningPort != null) CxSuccess else CxTextSecondary
                                )
                            }
                            if (lanListeningPort == null) {
                                Button(onClick = onStartLan, modifier = Modifier.testTag("start_lan_button")) { Text("Start") }
                            } else {
                                OutlinedButton(onClick = onStopLan, modifier = Modifier.testTag("stop_lan_button")) { Text("Stop") }
                            }
                        }
                    }
                }

                item { CxSectionHeader("Discovered Peers (mDNS)") }
                if (discoveredPeers.isEmpty()) {
                    item {
                        CxEmptyState(
                            icon = Icons.Outlined.Router,
                            title = "No CompressX peers found yet",
                            subtitle = "Start discovery on both devices on the same Wi-Fi or hotspot, or enter a direct IP address below."
                        )
                    }
                } else {
                    items(discoveredPeers, key = { "${it.host}:${it.port}" }) { peer ->
                        CxPanel(contentPadding = 12) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(peer.serviceName, style = MaterialTheme.typography.titleSmall)
                                    Text("${peer.host}:${peer.port}", style = CxMonoSmallStyle, color = CxTextSecondary)
                                }
                                Button(
                                    onClick = {
                                        pendingTarget = peer.host to peer.port
                                        sendFileLauncher.launch(arrayOf("*/*"))
                                    }
                                ) {
                                    Icon(Icons.Outlined.Send, contentDescription = "Send file", modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.size(4.dp))
                                    Text("Send")
                                }
                            }
                        }
                    }
                }

                item {
                    CxSectionHeader("Direct Socket Send")
                    Spacer(modifier = Modifier.height(6.dp))
                    CxPanel {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = manualHost,
                                onValueChange = { manualHost = it },
                                label = { Text("Peer IPv4") },
                                placeholder = { Text("192.168.1.42") },
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("lan_manual_ip")
                            )
                            OutlinedTextField(
                                value = manualPort,
                                onValueChange = { manualPort = it.filter(Char::isDigit).take(5) },
                                label = { Text("Port") },
                                singleLine = true,
                                modifier = Modifier.weight(0.45f)
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = {
                                val p = manualPort.toIntOrNull() ?: AppConstants.DEFAULT_LAN_PORT
                                pendingTarget = manualHost.trim() to p
                                sendFileLauncher.launch(arrayOf("*/*"))
                            },
                            enabled = manualHost.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Choose File & Send Encrypted")
                        }
                    }
                }
            }

            // Tier 2: Wi-Fi Direct
            1 -> {
                item {
                    CxPanel {
                        Text("Wi-Fi Direct (No Router Required)", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(wifiDirectState.statusMessage, style = CxMonoSmallStyle, color = CxTeal)
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onRequestWifiDirectPermissionsAndStart,
                                modifier = Modifier.weight(1f).testTag("wifi_direct_scan_button")
                            ) {
                                Text("Scan Peers")
                            }
                            OutlinedButton(
                                onClick = onCreateWifiDirectGroup,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Create Group")
                            }
                        }
                        if (wifiDirectState.isDiscovering || wifiDirectState.isGroupOwner) {
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(onClick = onStopWifiDirect, modifier = Modifier.fillMaxWidth()) {
                                Text("Stop Wi-Fi Direct")
                            }
                        }
                        wifiDirectState.groupOwnerAddress?.let { ownerIp ->
                            CxHairlineDivider(modifier = Modifier.padding(vertical = 10.dp))
                            CxKeyValueRow("Group Owner IP", ownerIp)
                            Button(
                                onClick = {
                                    pendingTarget = ownerIp to AppConstants.DEFAULT_LAN_PORT
                                    sendFileLauncher.launch(arrayOf("*/*"))
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Send File to Group Owner")
                            }
                        }
                    }
                }

                if (wifiDirectState.peers.isEmpty()) {
                    item {
                        CxEmptyState(
                            icon = Icons.Outlined.WifiTethering,
                            title = "No Wi-Fi Direct peers",
                            subtitle = "Enable Wi-Fi and tap Scan Peers on both devices. Uses Android 13+ NEARBY_WIFI_DEVICES without location access."
                        )
                    }
                } else {
                    items(wifiDirectState.peers, key = { it.deviceAddress }) { dev ->
                        CxPanel(contentPadding = 12) {
                            Text(dev.deviceName.ifBlank { "Wi-Fi Direct Device" }, style = MaterialTheme.typography.titleSmall)
                            Text(dev.deviceAddress, style = CxMonoSmallStyle, color = CxTextSecondary)
                        }
                    }
                }
            }

            // Tier 3: Embedded Local Browser Portal
            2 -> {
                item {
                    CxPanel {
                        Text("Embedded Browser Portal", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Share a one-time tokenized link to any PC or phone on the same Wi-Fi/hotspot. No app or internet required on the receiver.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CxTextSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        if (!browserPortalState.isRunning) {
                            Button(
                                onClick = { portalFileLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.fillMaxWidth().testTag("start_portal_button")
                            ) {
                                Icon(Icons.Outlined.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("Select File & Start Portal")
                            }
                        } else {
                            CxKeyValueRow("File", browserPortalState.fileName ?: "-", monoValue = false)
                            CxKeyValueRow("Size", Formatters.formatBytes(browserPortalState.fileSizeBytes))
                            CxKeyValueRow("Downloads", browserPortalState.downloadCount.toString())
                            browserPortalState.url?.let { url ->
                                Spacer(modifier = Modifier.height(6.dp))
                                CxPanel(contentPadding = 10) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(url, style = CxMonoStyle, color = CxTeal, modifier = Modifier.weight(1f))
                                        IconButton(onClick = { copyToClipboard(context, "CompressX Portal URL", url) }) {
                                            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy URL", tint = CxTextPrimary)
                                        }
                                    }
                                }
                            }
                            browserPortalState.sha256Hex?.let { sha ->
                                Spacer(modifier = Modifier.height(6.dp))
                                Text("SHA-256: ${Formatters.shortHash(sha, 24)}…", style = CxMonoSmallStyle, color = CxTextSecondary)
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = onStopBrowserPortal,
                                modifier = Modifier.fillMaxWidth().testTag("stop_portal_button")
                            ) {
                                Text("Stop Portal")
                            }
                        }
                    }
                }
            }

            // Tier 4: Zero-Config Remote P2P (Encrypted MQTT Signaling + STUN Probe + Manual SDP)
            3 -> {
                item {
                    CxPanel {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Zero-Config Remote Signaling", style = MaterialTheme.typography.titleMedium)
                            CxStatusBadge(
                                text = if (mqttState.connected) "CONNECTED" else "OFFLINE",
                                tint = if (mqttState.connected) CxSuccess else CxTextSecondary,
                                container = if (mqttState.connected) CxSuccessContainer else MaterialTheme.colorScheme.surfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "All SDP/ICE payloads are encrypted with AES-256-GCM before publishing to the public MQTT relay. The broker sees only opaque ciphertext.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CxTextSecondary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = remotePin,
                                onValueChange = onPinChange,
                                label = { Text("Session PIN") },
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("remote_pin_input")
                            )
                            IconButton(onClick = onRegeneratePin) {
                                Icon(Icons.Outlined.Refresh, contentDescription = "Regenerate PIN", tint = CxTeal)
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Derived topic: ${if (remotePin.length >= 4) SignalCrypto.deriveTopic(remotePin) else "--"}",
                            style = CxMonoSmallStyle,
                            color = CxTextSecondary
                        )
                        Text(
                            text = "Broker: ${mqttState.activeBrokerUrl}",
                            style = CxMonoSmallStyle,
                            color = CxTextSecondary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        if (!mqttState.connected) {
                            Button(
                                onClick = onConnectMqtt,
                                modifier = Modifier.fillMaxWidth().testTag("connect_mqtt_button")
                            ) {
                                Icon(Icons.Outlined.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("Connect Encrypted Relay")
                            }
                        } else {
                            OutlinedButton(onClick = onDisconnectMqtt, modifier = Modifier.fillMaxWidth()) {
                                Text("Disconnect Relay")
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(mqttState.statusMessage, style = CxMonoSmallStyle, color = CxTeal)
                    }
                }

                // STUN NAT / CGNAT Probe
                item {
                    CxPanel {
                        Text("NAT / CGNAT Diagnostics (STUN)", style = MaterialTheme.typography.titleSmall)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Checks public reflexive addresses via stun.l.google.com:19302 and stun1.l.google.com:19302.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CxTextSecondary
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onProbeNat,
                            enabled = !isProbingNat,
                            modifier = Modifier.fillMaxWidth().testTag("probe_nat_button")
                        ) {
                            Text(if (isProbingNat) "Probing STUN..." else "Run NAT Reachability Probe")
                        }
                        natProbeResult?.let { nat ->
                            Spacer(modifier = Modifier.height(10.dp))
                            CxWarningBanner(
                                message = "${nat.summary}\n${nat.recommendation}",
                                accent = if (nat.likelySymmetricCgnat) CxWarning else CxSuccess,
                                container = if (nat.likelySymmetricCgnat) com.example.ui.theme.CxWarningContainer else CxSuccessContainer
                            )
                        }
                    }
                }

                // Manual QR / Copy-Paste SDP Exchange Fallback
                item {
                    CxPanel {
                        Text("Manual Signaling Exchange", style = MaterialTheme.typography.titleSmall)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onGenerateManualSdp,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Generate Offer")
                            }
                            if (localManualSdp.isNotBlank()) {
                                OutlinedButton(
                                    onClick = { copyToClipboard(context, "CompressX Offer", localManualSdp) }
                                ) {
                                    Text("Copy")
                                }
                            }
                        }
                        if (localManualSdp.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(localManualSdp, style = CxMonoSmallStyle, color = CxTeal)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = remoteSdpInput,
                            onValueChange = { remoteSdpInput = it },
                            label = { Text("Paste Peer Offer / Answer") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { onPublishOffer(remoteSdpInput) },
                            enabled = remoteSdpInput.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Publish Encrypted Signal")
                        }
                        if (mqttState.receivedMessages.isNotEmpty()) {
                            CxHairlineDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Text("Received Encrypted Signals (${mqttState.receivedMessages.size})", style = MaterialTheme.typography.labelMedium, color = CxSuccess)
                            mqttState.receivedMessages.takeLast(3).forEach { msg ->
                                Text("${msg.type}: ${msg.payloadJson.take(72)}", style = CxMonoSmallStyle, color = CxTextPrimary)
                            }
                        }
                    }
                }
            }
        }

        statusMessage?.let { msg ->
            item {
                Text(msg, style = CxMonoSmallStyle, color = CxTeal, modifier = Modifier.padding(horizontal = 4.dp))
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
