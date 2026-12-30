package com.example.transfer.p2p

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

enum class NetworkTransportKind(val label: String) {
    WIFI("Wi-Fi / LAN"),
    ETHERNET("Ethernet"),
    CELLULAR("Mobile Data"),
    OFFLINE("Offline")
}

object NetworkInfoHelper {
    fun getLocalIpv4Address(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        val candidates = ArrayList<Pair<Int, String>>()
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            val name = iface.name.lowercase()
            val priority = when {
                name.startsWith("wlan") || name.startsWith("ap") -> 0
                name.startsWith("p2p") -> 1
                name.startsWith("eth") -> 2
                name.startsWith("swlan") || name.startsWith("rndis") -> 3
                else -> 4
            }
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    candidates.add(priority to (addr.hostAddress ?: continue))
                }
            }
        }
        candidates.minByOrNull { it.first }?.second
    }.getOrNull()

    fun getActiveTransport(context: Context): NetworkTransportKind {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkTransportKind.OFFLINE
        val active = cm.activeNetwork ?: return NetworkTransportKind.OFFLINE
        val caps = cm.getNetworkCapabilities(active) ?: return NetworkTransportKind.OFFLINE
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransportKind.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransportKind.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransportKind.CELLULAR
            else -> NetworkTransportKind.OFFLINE
        }
    }
}
