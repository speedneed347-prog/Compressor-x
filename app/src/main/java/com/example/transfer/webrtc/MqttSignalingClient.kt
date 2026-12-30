package com.example.transfer.webrtc

import com.example.core.common.AppConstants
import com.example.core.security.AesGcmCipher
import com.example.core.security.SignalCrypto
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

data class MqttSignalingState(
    val connected: Boolean = false,
    val activeBrokerUrl: String = AppConstants.DEFAULT_MQTT_BROKER,
    val topic: String = "",
    val statusMessage: String = "Disconnected",
    val receivedMessages: List<SignalCrypto.SignalingMessage> = emptyList()
)

/**
 * Minimal, zero-account MQTT 3.1.1 over WebSocket client powered by OkHttp.
 * Connects to `wss://broker.emqx.io:8084/mqtt` with automatic fallback to
 * `wss://broker.hivemq.com:8884/mqtt`.
 *
 * Every payload published or received is AES-256-GCM encrypted via [SignalCrypto]
 * so the public broker only relays opaque ciphertext on a derived ephemeral topic.
 */
class MqttSignalingClient(
    private val clientId: String = "cx-${AesGcmCipher.generateSessionToken128().take(12)}"
) {
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var activeSecret: String = ""
    private var activeTopic: String = ""

    private val _state = MutableStateFlow(MqttSignalingState())
    val state: StateFlow<MqttSignalingState> = _state.asStateFlow()

    fun connect(
        sessionSecret: String,
        preferredBrokerUrl: String = AppConstants.DEFAULT_MQTT_BROKER,
        allowFallback: Boolean = true
    ) {
        disconnect()
        activeSecret = sessionSecret
        activeTopic = SignalCrypto.deriveTopic(sessionSecret)
        attemptConnect(preferredBrokerUrl, allowFallback)
    }

    private fun attemptConnect(brokerUrl: String, allowFallback: Boolean) {
        _state.value = _state.value.copy(
            connected = false,
            activeBrokerUrl = brokerUrl,
            topic = activeTopic,
            statusMessage = "Connecting to $brokerUrl..."
        )
        val request = Request.Builder()
            .url(brokerUrl)
            .addHeader("Sec-WebSocket-Protocol", "mqtt")
            .build()

        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                ws.send(encodeConnectPacket(clientId).toByteString())
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                val packet = bytes.toByteArray()
                if (packet.isEmpty()) return
                when ((packet[0].toInt() and 0xF0) ushr 4) {
                    2 -> { // CONNACK
                        if (packet.size >= 4 && packet[3].toInt() == 0) {
                            _state.value = _state.value.copy(
                                connected = true,
                                statusMessage = "Encrypted signaling connected"
                            )
                            ws.send(encodeSubscribePacket(1, activeTopic).toByteString())
                        } else {
                            _state.value = _state.value.copy(
                                connected = false,
                                statusMessage = "Broker rejected MQTT connection"
                            )
                        }
                    }
                    3 -> { // PUBLISH
                        parsePublishPayload(packet)?.let { rawEnvelope ->
                            runCatching {
                                SignalCrypto.open(rawEnvelope, activeSecret)
                            }.onSuccess { msg ->
                                // Ignore echoes of our own messages
                                if (msg.senderId != clientId) {
                                    _state.value = _state.value.copy(
                                        receivedMessages = _state.value.receivedMessages + msg
                                    )
                                }
                            }
                        }
                    }
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (allowFallback && brokerUrl != AppConstants.FALLBACK_MQTT_BROKER) {
                    attemptConnect(AppConstants.FALLBACK_MQTT_BROKER, allowFallback = false)
                } else {
                    _state.value = _state.value.copy(
                        connected = false,
                        statusMessage = "Signaling unavailable: ${t.message ?: "network error"}"
                    )
                }
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                _state.value = _state.value.copy(
                    connected = false,
                    statusMessage = "Disconnected"
                )
            }
        })
    }

    fun publishEncrypted(type: String, payloadJson: String): Boolean {
        val ws = webSocket ?: return false
        if (!_state.value.connected || activeSecret.isEmpty() || activeTopic.isEmpty()) return false
        val envelope = SignalCrypto.seal(type, clientId, payloadJson, activeSecret)
        return ws.send(encodePublishPacket(activeTopic, envelope.toByteArray(Charsets.UTF_8)).toByteString())
    }

    fun disconnect() {
        webSocket?.let { ws ->
            runCatching { ws.send(byteArrayOf(0xE0.toByte(), 0x00).toByteString()) }
            runCatching { ws.close(1000, "bye") }
        }
        webSocket = null
        _state.value = _state.value.copy(connected = false, statusMessage = "Disconnected")
    }

    private fun encodeConnectPacket(id: String): ByteArray {
        val idBytes = id.toByteArray(Charsets.UTF_8)
        val body = ByteArrayOutputStream()
        // Protocol Name "MQTT", Level 4 (3.1.1), Clean Session flag 0x02, Keep Alive 45s
        body.write(byteArrayOf(0x00, 0x04, 'M'.code.toByte(), 'Q'.code.toByte(), 'T'.code.toByte(), 'T'.code.toByte()))
        body.write(0x04)
        body.write(0x02)
        body.write(0x00)
        body.write(45)
        body.write((idBytes.size ushr 8) and 0xFF)
        body.write(idBytes.size and 0xFF)
        body.write(idBytes)
        return wrapPacket(0x10, body.toByteArray())
    }

    private fun encodeSubscribePacket(packetId: Int, topic: String): ByteArray {
        val topicBytes = topic.toByteArray(Charsets.UTF_8)
        val body = ByteArrayOutputStream()
        body.write((packetId ushr 8) and 0xFF)
        body.write(packetId and 0xFF)
        body.write((topicBytes.size ushr 8) and 0xFF)
        body.write(topicBytes.size and 0xFF)
        body.write(topicBytes)
        body.write(0x00) // QoS 0
        return wrapPacket(0x82, body.toByteArray())
    }

    private fun encodePublishPacket(topic: String, payload: ByteArray): ByteArray {
        val topicBytes = topic.toByteArray(Charsets.UTF_8)
        val body = ByteArrayOutputStream()
        body.write((topicBytes.size ushr 8) and 0xFF)
        body.write(topicBytes.size and 0xFF)
        body.write(topicBytes)
        body.write(payload)
        return wrapPacket(0x30, body.toByteArray())
    }

    private fun wrapPacket(header: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(body.size + 5)
        out.write(header)
        var x = body.size
        do {
            var digit = x % 128
            x /= 128
            if (x > 0) digit = digit or 0x80
            out.write(digit)
        } while (x > 0)
        out.write(body)
        return out.toByteArray()
    }

    private fun parsePublishPayload(packet: ByteArray): String? {
        if (packet.size < 4) return null
        var idx = 1
        // Skip MQTT variable-byte remaining length
        do {
            if (idx >= packet.size) return null
        } while ((packet[idx++].toInt() and 0x80) != 0)
        if (idx + 2 > packet.size) return null
        val topicLen = ((packet[idx].toInt() and 0xFF) shl 8) or (packet[idx + 1].toInt() and 0xFF)
        idx += 2 + topicLen
        val qos = (packet[0].toInt() and 0x06) ushr 1
        if (qos > 0) idx += 2
        if (idx >= packet.size) return null
        return String(packet, idx, packet.size - idx, Charsets.UTF_8)
    }
}
