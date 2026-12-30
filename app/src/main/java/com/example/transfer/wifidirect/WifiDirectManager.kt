package com.example.transfer.wifidirect

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WifiDirectState(
    val isSupported: Boolean = true,
    val isDiscovering: Boolean = false,
    val peers: List<WifiP2pDevice> = emptyList(),
    val groupOwnerAddress: String? = null,
    val isGroupOwner: Boolean = false,
    val statusMessage: String = "Idle"
)

/**
 * Tier 2 Wi-Fi Direct peer-to-peer manager for offline direct socket transfer
 * when no router or internet connection is available.
 */
class WifiDirectManager(private val context: Context) {
    private val manager: WifiP2pManager? by lazy {
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    }
    private var channel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false

    private val _state = MutableStateFlow(WifiDirectState(isSupported = manager != null))
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    val ch = channel ?: return
                    manager?.requestPeers(ch) { peerList ->
                        _state.value = _state.value.copy(
                            peers = peerList.deviceList.toList(),
                            statusMessage = "${peerList.deviceList.size} Wi-Fi Direct peer(s) found"
                        )
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val ch = channel ?: return
                    manager?.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
                        if (info?.groupFormed == true) {
                            _state.value = _state.value.copy(
                                groupOwnerAddress = info.groupOwnerAddress?.hostAddress,
                                isGroupOwner = info.isGroupOwner,
                                statusMessage = "Group formed (${info.groupOwnerAddress?.hostAddress ?: "pending"})"
                            )
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startDiscovery() {
        val mgr = manager ?: run {
            _state.value = _state.value.copy(isSupported = false, statusMessage = "Wi-Fi Direct not available on this device")
            return
        }
        if (channel == null) {
            channel = mgr.initialize(context, context.mainLooper, null)
        }
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            }
            context.registerReceiver(receiver, filter)
            receiverRegistered = true
        }
        val ch = channel ?: return
        mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _state.value = _state.value.copy(isDiscovering = true, statusMessage = "Scanning for nearby Wi-Fi Direct peers...")
            }
            override fun onFailure(reason: Int) {
                val hint = when (reason) {
                    WifiP2pManager.P2P_UNSUPPORTED -> "Hardware unsupported"
                    WifiP2pManager.BUSY -> "Wi-Fi Direct busy — retry"
                    else -> "Discovery failed (code $reason) — ensure Wi-Fi is ON and permission granted"
                }
                _state.value = _state.value.copy(isDiscovering = false, statusMessage = hint)
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun createGroup() {
        val mgr = manager ?: return
        val ch = channel ?: mgr.initialize(context, context.mainLooper, null).also { channel = it }
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _state.value = _state.value.copy(isGroupOwner = true, statusMessage = "Wi-Fi Direct group created — waiting for peer")
            }
            override fun onFailure(reason: Int) {
                _state.value = _state.value.copy(statusMessage = "Group creation failed (code $reason)")
            }
        })
    }

    fun stop() {
        val mgr = manager
        val ch = channel
        if (mgr != null && ch != null) {
            runCatching { mgr.stopPeerDiscovery(ch, null) }
            runCatching { mgr.removeGroup(ch, null) }
        }
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(receiver) }
            receiverRegistered = false
        }
        _state.value = _state.value.copy(isDiscovering = false, statusMessage = "Stopped")
    }
}
