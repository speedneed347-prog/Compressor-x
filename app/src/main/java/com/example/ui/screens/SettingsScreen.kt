package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.common.AppConstants
import com.example.data.preferences.UserSettings
import com.example.ui.components.CxHairlineDivider
import com.example.ui.components.CxKeyValueRow
import com.example.ui.components.CxPanel
import com.example.ui.components.CxSectionHeader
import com.example.ui.theme.CxMonoSmallStyle
import com.example.ui.theme.CxTextSecondary

@Composable
fun SettingsScreen(
    settings: UserSettings,
    onBack: () -> Unit,
    onUpdateDeviceName: (String) -> Unit,
    onUpdateDefaultCodec: (String) -> Unit,
    onUpdateMqttBroker: (String) -> Unit,
    onUpdatePortalPort: (Int) -> Unit,
    onUpdateWarnEntropy: (Boolean) -> Unit,
    onUpdateVerifySha256: (Boolean) -> Unit,
    onUpdateEnableDedup: (Boolean) -> Unit
) {
    BackHandler(onBack = onBack)

    var nameInput by remember(settings.deviceName) { mutableStateOf(settings.deviceName) }
    var brokerInput by remember(settings.mqttBrokerUrl) { mutableStateOf(settings.mqttBrokerUrl) }
    var portInput by remember(settings.portalPort) { mutableStateOf(settings.portalPort.toString()) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        item {
            CxSectionHeader("Device & Identity")
            Spacer(modifier = Modifier.height(6.dp))
            CxPanel {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Device Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("settings_device_name")
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { onUpdateDeviceName(nameInput) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save Name") }
            }
        }

        item {
            CxSectionHeader("Compression Defaults")
            Spacer(modifier = Modifier.height(6.dp))
            CxPanel {
                Text("Default .cxpack Codec", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.defaultCodec == "DEFLATE",
                        onClick = { onUpdateDefaultCodec("DEFLATE") },
                        label = { Text("Deflate-9 (Ratio)") }
                    )
                    FilterChip(
                        selected = settings.defaultCodec == "LZ4",
                        onClick = { onUpdateDefaultCodec("LZ4") },
                        label = { Text("LZ4 (Fast)") }
                    )
                }
                CxHairlineDivider(modifier = Modifier.padding(vertical = 8.dp))
                SettingsToggleRow(
                    title = "FastCDC Deduplication",
                    subtitle = "Eliminate duplicate chunks via SHA-256 table",
                    checked = settings.enableDeduplication,
                    onCheckedChange = onUpdateEnableDedup
                )
                CxHairlineDivider(modifier = Modifier.padding(vertical = 8.dp))
                SettingsToggleRow(
                    title = "Warn on High Entropy",
                    subtitle = "Alert before re-compressing already-compressed media or ZIPs",
                    checked = settings.warnOnHighEntropy,
                    onCheckedChange = onUpdateWarnEntropy
                )
                CxHairlineDivider(modifier = Modifier.padding(vertical = 8.dp))
                SettingsToggleRow(
                    title = "Verify SHA-256 After Packing",
                    subtitle = "Run full bit-exact read-back verification automatically",
                    checked = settings.verifySha256AfterPack,
                    onCheckedChange = onUpdateVerifySha256
                )
            }
        }

        item {
            CxSectionHeader("Zero-Config Remote Signaling")
            Spacer(modifier = Modifier.height(6.dp))
            CxPanel {
                OutlinedTextField(
                    value = brokerInput,
                    onValueChange = { brokerInput = it },
                    label = { Text("Public MQTT WebSocket Broker") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("settings_broker_input")
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            brokerInput = AppConstants.DEFAULT_MQTT_BROKER
                            onUpdateMqttBroker(AppConstants.DEFAULT_MQTT_BROKER)
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("EMQX") }
                    OutlinedButton(
                        onClick = {
                            brokerInput = AppConstants.FALLBACK_MQTT_BROKER
                            onUpdateMqttBroker(AppConstants.FALLBACK_MQTT_BROKER)
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("HiveMQ") }
                    Button(
                        onClick = { onUpdateMqttBroker(brokerInput) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Apply") }
                }
                CxHairlineDivider(modifier = Modifier.padding(vertical = 10.dp))
                OutlinedTextField(
                    value = portInput,
                    onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                    label = { Text("Browser Portal Port") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onUpdatePortalPort(portInput.toIntOrNull() ?: AppConstants.DEFAULT_PORTAL_PORT) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save Port") }
            }
        }

        item {
            CxSectionHeader("Privacy & Technical Notes")
            Spacer(modifier = Modifier.height(6.dp))
            CxPanel {
                CxKeyValueRow("Custom server required", "None")
                CxKeyValueRow("Cloud uploads", "Disabled")
                CxKeyValueRow("API keys / accounts", "None")
                CxKeyValueRow("Container magic", "CXPACK01")
                CxKeyValueRow("Stream RAM cap", "4 MB")
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Codec note: .cxpack reserves codec ID 3 for native Zstd; Deflate-9 and pure-Kotlin LZ4 are active with zero external native dependencies. Remote signaling uses AES-256-GCM over public MQTT WebSockets plus RFC 5389 STUN NAT probing.",
                    style = CxMonoSmallStyle,
                    color = CxTextSecondary
                )
            }
        }

        item { Spacer(modifier = Modifier.height(20.dp)) }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = CxTextSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
