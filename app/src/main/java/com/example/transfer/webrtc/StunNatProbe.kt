package com.example.transfer.webrtc

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class NatProbeResult(
    val primaryReflexiveAddress: String?,
    val secondaryReflexiveAddress: String?,
    val likelySymmetricCgnat: Boolean,
    val summary: String,
    val recommendation: String
)

/**
 * Lightweight RFC 5389 STUN Binding probe against free public Google STUN servers
 * to detect the device's reflexive address and honestly flag Symmetric NAT / carrier CGNAT
 * before attempting a remote WebRTC peer-to-peer transfer.
 */
object StunNatProbe {
    private const val STUN_MAGIC_COOKIE = 0x2112A442
    private const val ATTR_MAPPED_ADDRESS = 0x0001
    private const val ATTR_XOR_MAPPED_ADDRESS = 0x0020

    private val STUN_PRIMARY = "stun.l.google.com" to 19302
    private val STUN_SECONDARY = "stun1.l.google.com" to 19302

    suspend fun probe(): NatProbeResult = withContext(Dispatchers.IO) {
        val primary = queryReflexiveAddress(STUN_PRIMARY.first, STUN_PRIMARY.second)
        val secondary = queryReflexiveAddress(STUN_SECONDARY.first, STUN_SECONDARY.second)

        when {
            primary == null && secondary == null -> NatProbeResult(
                primaryReflexiveAddress = null,
                secondaryReflexiveAddress = null,
                likelySymmetricCgnat = true,
                summary = "STUN unreachable — direct remote P2P cannot traverse NAT on this network.",
                recommendation = "Switch to Wi-Fi/hotspot, or use LAN Direct / Wi-Fi Direct / Browser Portal offline."
            )
            primary != null && secondary != null && primary != secondary -> NatProbeResult(
                primaryReflexiveAddress = primary,
                secondaryReflexiveAddress = secondary,
                likelySymmetricCgnat = true,
                summary = "Symmetric NAT / Carrier CGNAT detected (different mapped ports: $primary vs $secondary).",
                recommendation = "Direct P2P over this mobile/enterprise NAT is often blocked. Use Wi-Fi or local hotspot for reliable transfer."
            )
            else -> {
                val mapped = primary ?: secondary
                NatProbeResult(
                    primaryReflexiveAddress = primary,
                    secondaryReflexiveAddress = secondary,
                    likelySymmetricCgnat = false,
                    summary = "Cone NAT detected ($mapped) — compatible with direct remote P2P.",
                    recommendation = "Share your 6-digit PIN or manual SDP bundle with the peer."
                )
            }
        }
    }

    private fun queryReflexiveAddress(host: String, port: Int): String? = runCatching {
        val txId = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val request = ByteBuffer.allocate(20)
            .putShort(0x0001) // Binding Request
            .putShort(0x0000) // Message Length
            .putInt(STUN_MAGIC_COOKIE)
            .put(txId)
            .array()

        DatagramSocket().use { socket ->
            socket.soTimeout = 3000
            val address = InetAddress.getByName(host)
            socket.send(DatagramPacket(request, request.size, address, port))

            val responseBuf = ByteArray(512)
            val responsePacket = DatagramPacket(responseBuf, responseBuf.size)
            socket.receive(responsePacket)

            parseMappedAddress(responseBuf, responsePacket.length, txId)
        }
    }.getOrNull()

    private fun parseMappedAddress(buf: ByteArray, len: Int, expectedTxId: ByteArray): String? {
        if (len < 20) return null
        val bb = ByteBuffer.wrap(buf, 0, len)
        val msgType = bb.short.toInt() and 0xFFFF
        val msgLen = bb.short.toInt() and 0xFFFF
        val cookie = bb.int
        val txId = ByteArray(12).also { bb.get(it) }
        if (msgType != 0x0101 || cookie != STUN_MAGIC_COOKIE || !txId.contentEquals(expectedTxId)) return null

        val end = minOf(len, 20 + msgLen)
        while (bb.position() + 4 <= end) {
            val attrType = bb.short.toInt() and 0xFFFF
            val attrLen = bb.short.toInt() and 0xFFFF
            val attrStart = bb.position()
            if (attrStart + attrLen > end) break

            if ((attrType == ATTR_XOR_MAPPED_ADDRESS || attrType == ATTR_MAPPED_ADDRESS) && attrLen >= 8) {
                bb.get() // reserved
                val family = bb.get().toInt() and 0xFF
                if (family == 0x01) { // IPv4
                    var mappedPort = bb.short.toInt() and 0xFFFF
                    var ipInt = bb.int
                    if (attrType == ATTR_XOR_MAPPED_ADDRESS) {
                        mappedPort = mappedPort xor (STUN_MAGIC_COOKIE ushr 16)
                        ipInt = ipInt xor STUN_MAGIC_COOKIE
                    }
                    val a = (ipInt ushr 24) and 0xFF
                    val b = (ipInt ushr 16) and 0xFF
                    val c = (ipInt ushr 8) and 0xFF
                    val d = ipInt and 0xFF
                    return "$a.$b.$c.$d:$mappedPort"
                }
            }
            val padded = (attrLen + 3) and 3.inv()
            bb.position(minOf(end, attrStart + padded))
        }
        return null
    }
}
