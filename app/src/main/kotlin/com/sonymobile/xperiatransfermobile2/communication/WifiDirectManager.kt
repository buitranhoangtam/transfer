package com.sonymobile.xperiatransfermobile2.communication

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pDeviceList
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.sonymobile.xperiatransfermobile2.model.PeerDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

class WifiDirectManager(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        const val TCP_PORT = 49152
        const val UDP_DISCOVERY_PORT = 49153
        private const val BEACON_MAGIC = "XPERIA_TRANSFER_V2"
    }

    private val p2pManager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var p2pChannel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false

    private val _peers = MutableStateFlow<List<PeerDevice>>(emptyList())
    val peers: StateFlow<List<PeerDevice>> = _peers.asStateFlow()

    private val _p2pConnectedHost = MutableStateFlow<String?>(null)
    val p2pConnectedHost: StateFlow<String?> = _p2pConnectedHost.asStateFlow()

    private val _statusText = MutableStateFlow("")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val p2pDevices = mutableMapOf<String, PeerDevice>()
    private val lanDevices = mutableMapOf<String, PeerDevice>()
    private var udpJob: Job? = null

    private val p2pReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    p2pManager?.requestPeers(p2pChannel) { list: WifiP2pDeviceList ->
                        p2pDevices.clear()
                        list.deviceList.forEach { dev: WifiP2pDevice ->
                            p2pDevices[dev.deviceAddress] = PeerDevice(
                                id = dev.deviceAddress,
                                name = dev.deviceName.ifBlank { "Xperia Device" },
                                address = dev.deviceAddress,
                                isWifiDirect = true
                            )
                        }
                        publishPeers()
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    p2pManager?.requestConnectionInfo(p2pChannel) { info: WifiP2pInfo? ->
                        if (info != null && info.groupFormed) {
                            val host = info.groupOwnerAddress?.hostAddress
                            if (!info.isGroupOwner && !host.isNullOrBlank()) {
                                _p2pConnectedHost.value = host
                                _statusText.value = "Wi-Fi Direct paired: $host"
                            } else {
                                _statusText.value = "Wi-Fi Direct group ready"
                            }
                        }
                    }
                }
            }
        }
    }

    fun start(isReceiver: Boolean) {
        initP2p()
        if (isReceiver) {
            startLanBeacon()
            createP2pGroupIfPossible()
        } else {
            discoverP2pPeers()
            startLanListener()
        }
    }

    fun stop() {
        udpJob?.cancel()
        udpJob = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(p2pReceiver) }
            receiverRegistered = false
        }
        runCatching { p2pManager?.removeGroup(p2pChannel, null) }
    }

    @SuppressLint("MissingPermission")
    fun discoverP2pPeers() {
        val mgr = p2pManager ?: return
        val ch = p2pChannel ?: return
        mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _statusText.value = "Scanning Wi-Fi Direct & local network devices…"
            }
            override fun onFailure(reason: Int) {
                _statusText.value = "Searching for devices on the same Wi-Fi…"
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun connectP2p(deviceAddress: String) {
        val mgr = p2pManager ?: return
        val ch = p2pChannel ?: return
        val config = WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
        }
        _statusText.value = "Connecting via Wi-Fi Direct…"
        mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _statusText.value = "Wi-Fi Direct connection requested…"
            }
            override fun onFailure(reason: Int) {
                _statusText.value = "Wi-Fi Direct connection failed (code $reason)"
            }
        })
    }

    fun getLocalIpAddress(): String? {
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback) continue
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
        }
        return null
    }

    private fun initP2p() {
        if (p2pChannel == null && p2pManager != null) {
            p2pChannel = p2pManager.initialize(context, Looper.getMainLooper(), null)
        }
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(p2pReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    @SuppressLint("MissingPermission")
    private fun createP2pGroupIfPossible() {
        val mgr = p2pManager ?: return
        val ch = p2pChannel ?: return
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {}
            override fun onFailure(reason: Int) {}
        })
    }

    private fun startLanBeacon() {
        udpJob?.cancel()
        udpJob = scope.launch(Dispatchers.IO) {
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val payload = JSONObject().apply {
                put("magic", BEACON_MAGIC)
                put("name", deviceName)
                put("port", TCP_PORT)
            }.toString().toByteArray(Charsets.UTF_8)

            runCatching {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    val bcast = InetAddress.getByName("255.255.255.255")
                    while (isActive) {
                        val packet = DatagramPacket(payload, payload.size, bcast, UDP_DISCOVERY_PORT)
                        runCatching { socket.send(packet) }
                        delay(1500L)
                    }
                }
            }
        }
    }

    private fun startLanListener() {
        udpJob?.cancel()
        udpJob = scope.launch(Dispatchers.IO) {
            val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wifiMgr?.createMulticastLock("xperia_transfer_mcast")?.apply {
                setReferenceCounted(false)
                runCatching { acquire() }
            }
            try {
                DatagramSocket(UDP_DISCOVERY_PORT).use { socket ->
                    socket.soTimeout = 2000
                    val buf = ByteArray(1024)
                    val localIp = getLocalIpAddress()
                    while (isActive) {
                        val packet = DatagramPacket(buf, buf.size)
                        val ok = runCatching { socket.receive(packet) }.isSuccess
                        if (ok) {
                            val senderIp = packet.address?.hostAddress ?: continue
                            if (senderIp == localIp) continue
                            val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            runCatching {
                                val json = JSONObject(msg)
                                if (json.optString("magic") == BEACON_MAGIC) {
                                    val name = json.optString("name", "Android Device")
                                    val port = json.optInt("port", TCP_PORT)
                                    lanDevices[senderIp] = PeerDevice(
                                        id = "lan_$senderIp",
                                        name = "$name (Wi-Fi)",
                                        address = senderIp,
                                        isWifiDirect = false,
                                        port = port
                                    )
                                    publishPeers()
                                }
                            }
                        }
                    }
                }
            } finally {
                runCatching { lock?.release() }
            }
        }
    }

    private fun publishPeers() {
        _peers.value = (lanDevices.values + p2pDevices.values).toList()
    }
}
