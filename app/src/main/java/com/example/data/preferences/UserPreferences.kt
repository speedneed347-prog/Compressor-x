package com.example.data.preferences

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.common.AppConstants
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "compressx_settings")

data class UserSettings(
    val deviceName: String = Build.MODEL.ifBlank { "Android Device" },
    val defaultCodec: String = "DEFLATE", // "DEFLATE" or "LZ4"
    val mqttBrokerUrl: String = AppConstants.DEFAULT_MQTT_BROKER,
    val portalPort: Int = AppConstants.DEFAULT_PORTAL_PORT,
    val warnOnHighEntropy: Boolean = true,
    val verifySha256AfterPack: Boolean = true,
    val enableDeduplication: Boolean = true
)

class UserPreferencesRepository(private val context: Context) {
    private object Keys {
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val DEFAULT_CODEC = stringPreferencesKey("default_codec")
        val MQTT_BROKER_URL = stringPreferencesKey("mqtt_broker_url")
        val PORTAL_PORT = intPreferencesKey("portal_port")
        val WARN_HIGH_ENTROPY = booleanPreferencesKey("warn_high_entropy")
        val VERIFY_SHA256 = booleanPreferencesKey("verify_sha256")
        val ENABLE_DEDUP = booleanPreferencesKey("enable_dedup")
    }

    val settings: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        UserSettings(
            deviceName = prefs[Keys.DEVICE_NAME] ?: Build.MODEL.ifBlank { "Android Device" },
            defaultCodec = prefs[Keys.DEFAULT_CODEC] ?: "DEFLATE",
            mqttBrokerUrl = prefs[Keys.MQTT_BROKER_URL] ?: AppConstants.DEFAULT_MQTT_BROKER,
            portalPort = (prefs[Keys.PORTAL_PORT] ?: AppConstants.DEFAULT_PORTAL_PORT).coerceIn(1024, 65535),
            warnOnHighEntropy = prefs[Keys.WARN_HIGH_ENTROPY] ?: true,
            verifySha256AfterPack = prefs[Keys.VERIFY_SHA256] ?: true,
            enableDeduplication = prefs[Keys.ENABLE_DEDUP] ?: true
        )
    }

    suspend fun setDeviceName(name: String) {
        context.dataStore.edit { it[Keys.DEVICE_NAME] = name.trim().take(48).ifBlank { Build.MODEL } }
    }

    suspend fun setDefaultCodec(codec: String) {
        val safe = if (codec == "LZ4") "LZ4" else "DEFLATE"
        context.dataStore.edit { it[Keys.DEFAULT_CODEC] = safe }
    }

    suspend fun setMqttBrokerUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.startsWith("wss://") || trimmed.startsWith("ws://")) {
            context.dataStore.edit { it[Keys.MQTT_BROKER_URL] = trimmed }
        }
    }

    suspend fun setPortalPort(port: Int) {
        context.dataStore.edit { it[Keys.PORTAL_PORT] = port.coerceIn(1024, 65535) }
    }

    suspend fun setWarnOnHighEntropy(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WARN_HIGH_ENTROPY] = enabled }
    }

    suspend fun setVerifySha256(enabled: Boolean) {
        context.dataStore.edit { it[Keys.VERIFY_SHA256] = enabled }
    }

    suspend fun setEnableDedup(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ENABLE_DEDUP] = enabled }
    }
}
