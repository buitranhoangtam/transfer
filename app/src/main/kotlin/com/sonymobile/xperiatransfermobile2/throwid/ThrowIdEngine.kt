package com.sonymobile.xperiatransfermobile2.throwid

import android.content.Context
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer

object ThrowIdEngine {

    interface VideoFrameListener {
        fun onVideoConfig(width: Int, height: Int, csd: ByteArray)
        fun onVideoFrame(data: ByteArray)
        fun onDisconnected(reason: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _hostState = MutableStateFlow(ThrowHostState())
    val hostState: StateFlow<ThrowHostState> = _hostState.asStateFlow()

    private val _viewerState = MutableStateFlow<ThrowViewerState>(ThrowViewerState.Idle)
    val viewerState: StateFlow<ThrowViewerState> = _viewerState.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<List<ThrowPeer>>(emptyList())
    val discoveredPeers: StateFlow<List<ThrowPeer>> = _discoveredPeers.asStateFlow()

    private val peerCache = mutableMapOf<String, ThrowPeer>()

    private var pinTimerJob: Job? = null
    private var beaconJob: Job? = null
    private var discoveryJob: Job? = null
    private var hostServerJob: Job? = null
    private var hostServerSocket: ServerSocket? = null

    @Volatile
    private var activeViewerOut: DataOutputStream? = null
    private val hostWriteLock = Any()

    @Volatile
    private var lastVideoConfigPacket: ByteArray? = null
    private var videoWidth = 720
    private var videoHeight = 1280

    @Volatile
    private var clientSocket: Socket? = null
    @Volatile
    private var clientOut: DataOutputStream? = null
    private val clientWriteLock = Any()
    @Volatile
    private var videoListener: VideoFrameListener? = null

    private var appContext: Context? = null
    private var nsdManager: NsdManager? = null
    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null
    private const val NSD_SERVICE_TYPE = "_xperiathrow._tcp."

    fun ensurePinLoop(context: Context) {
        appContext = context.applicationContext
        if (pinTimerJob?.isActive == true) return
        pinTimerJob = scope.launch {
            var currentPin = PinCodeGenerator.nextSixDigitPin()
            var remaining = ThrowProtocol.PIN_REFRESH_SECONDS
            while (isActive) {
                val accessibilityOk = appContext?.let { ThrowRemoteControlService.isEnabled(it) } ?: false
                _hostState.value = _hostState.value.copy(
                    pinCode = currentPin,
                    secondsRemaining = remaining,
                    remoteControlEnabled = accessibilityOk
                )
                delay(1000L)
                remaining--
                if (remaining <= 0) {
                    currentPin = PinCodeGenerator.nextSixDigitPin()
                    remaining = ThrowProtocol.PIN_REFRESH_SECONDS
                }
            }
        }
    }

    fun refreshPinNow() {
        _hostState.value = _hostState.value.copy(
            pinCode = PinCodeGenerator.nextSixDigitPin(),
            secondsRemaining = ThrowProtocol.PIN_REFRESH_SECONDS
        )
    }

    fun startDiscovery(context: Context) {
        appContext = context.applicationContext
        startNsdDiscovery(context.applicationContext)
        if (discoveryJob?.isActive == true) return
        discoveryJob = scope.launch {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(ThrowProtocol.UDP_PORT).apply {
                    broadcast = true
                    soTimeout = 2000
                }
                val buf = ByteArray(1024)
                val localIps = getLocalIpAddresses()
                while (isActive) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        val senderIp = pkt.address?.hostAddress ?: continue
                        if (senderIp in localIps) continue
                        val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        val parts = msg.split("|")
                        if (parts.size >= 5 && parts[0] == ThrowProtocol.MAGIC) {
                            val peer = ThrowPeer(
                                deviceName = parts[1],
                                hostAddress = senderIp,
                                tcpPort = parts[2].toIntOrNull() ?: ThrowProtocol.TCP_PORT,
                                isHosting = parts[3] == "1",
                                remoteControlReady = parts[4] == "1",
                                lastSeenMs = System.currentTimeMillis()
                            )
                            peerCache[senderIp] = peer
                        }
                    } catch (_: Throwable) {
                    }
                    val now = System.currentTimeMillis()
                    peerCache.entries.removeIf { now - it.value.lastSeenMs > 5000L }
                    _discoveredPeers.value = peerCache.values.sortedBy { it.deviceName }
                }
            } catch (_: Throwable) {
            } finally {
                try { socket?.close() } catch (_: Throwable) {}
            }
        }
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        stopNsdDiscovery()
    }

    fun onHostCaptureStarted(context: Context, width: Int, height: Int) {
        appContext = context.applicationContext
        videoWidth = width
        videoHeight = height
        ensurePinLoop(context)
        _hostState.value = _hostState.value.copy(
            isHosting = true,
            statusText = "Waiting for viewer with 6-digit code…"
        )
        startHostBeacon()
        startHostServer(context)
        registerNsdService(context)
    }

    fun onHostCaptureStopped() {
        unregisterNsdService()
        beaconJob?.cancel()
        beaconJob = null
        hostServerJob?.cancel()
        hostServerJob = null
        try { hostServerSocket?.close() } catch (_: Throwable) {}
        hostServerSocket = null
        synchronized(hostWriteLock) {
            try { activeViewerOut?.close() } catch (_: Throwable) {}
            activeViewerOut = null
        }
        lastVideoConfigPacket = null
        _hostState.value = _hostState.value.copy(
            isHosting = false,
            connectedViewerName = null,
            statusText = "Ready to share screen"
        )
    }

    private fun startHostBeacon() {
        beaconJob?.cancel()
        beaconJob = scope.launch {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply { broadcast = true }
                val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                while (isActive && _hostState.value.isHosting) {
                    val remoteOk = appContext?.let { ThrowRemoteControlService.isEnabled(it) } == true
                    val payload = "${ThrowProtocol.MAGIC}|$deviceName|${ThrowProtocol.TCP_PORT}|1|${if (remoteOk) "1" else "0"}"
                        .toByteArray(Charsets.UTF_8)
                    val targets = getBroadcastAddresses()
                    for (addr in targets) {
                        val packet = DatagramPacket(payload, payload.size, addr, ThrowProtocol.UDP_PORT)
                        try { socket.send(packet) } catch (_: Throwable) {}
                    }
                    delay(1200L)
                }
            } catch (_: Throwable) {
            } finally {
                try { socket?.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun startHostServer(context: Context) {
        hostServerJob?.cancel()
        hostServerJob = scope.launch {
            try {
                val server = ServerSocket(ThrowProtocol.TCP_PORT)
                hostServerSocket = server
                while (isActive) {
                    val client = server.accept()
                    launch { handleIncomingViewer(context, client) }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun handleIncomingViewer(context: Context, socket: Socket) {
        try {
            socket.tcpNoDelay = true
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())

            val pktType = input.readUnsignedByte()
            val pktLen = input.readInt()
            if (pktType != ThrowProtocol.PKT_AUTH_REQ || pktLen <= 0 || pktLen > 4096) {
                socket.close()
                return
            }
            val reqBytes = ByteArray(pktLen)
            input.readFully(reqBytes)
            val reqJson = JSONObject(String(reqBytes, Charsets.UTF_8))
            val pin = reqJson.optString("pin")
            val viewerName = reqJson.optString("viewerName", "Xperia Viewer")

            val expectedPin = _hostState.value.pinCode
            val remoteOk = ThrowRemoteControlService.isEnabled(context)
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val curVol = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) / maxVol

            if (pin != expectedPin) {
                val reject = JSONObject()
                    .put("ok", false)
                    .put("reason", "Invalid 6-digit ThrowID code")
                    .toString().toByteArray(Charsets.UTF_8)
                writePacket(output, ThrowProtocol.PKT_AUTH_RES, reject)
                socket.close()
                return
            }

            val accept = JSONObject()
                .put("ok", true)
                .put("remoteControl", remoteOk)
                .put("volume", curVol)
                .toString().toByteArray(Charsets.UTF_8)
            writePacket(output, ThrowProtocol.PKT_AUTH_RES, accept)

            synchronized(hostWriteLock) {
                try { activeViewerOut?.close() } catch (_: Throwable) {}
                activeViewerOut = output
                lastVideoConfigPacket?.let { cfg ->
                    try {
                        writePacket(output, ThrowProtocol.PKT_VIDEO_CONFIG, cfg)
                    } catch (_: Throwable) {}
                }
            }

            _hostState.value = _hostState.value.copy(
                connectedViewerName = viewerName,
                remoteControlEnabled = remoteOk,
                statusText = "Streaming to $viewerName"
            )

            while (!socket.isClosed) {
                val type = input.readUnsignedByte()
                val len = input.readInt()
                if (len < 0 || len > 1024 * 1024) break
                val payload = ByteArray(len)
                if (len > 0) input.readFully(payload)

                when (type) {
                    ThrowProtocol.PKT_TOUCH_EVENT -> {
                        if (payload.size >= 9) {
                            val buf = ByteBuffer.wrap(payload)
                            val action = buf.get().toInt()
                            val nx = buf.float
                            val ny = buf.float
                            ThrowRemoteControlService.instance?.performRemoteTouch(action, nx, ny)
                        }
                    }
                    ThrowProtocol.PKT_NAV_ACTION -> {
                        if (payload.isNotEmpty()) {
                            ThrowRemoteControlService.instance?.performNavAction(payload[0].toInt())
                        }
                    }
                    ThrowProtocol.PKT_VOLUME_SET -> {
                        if (payload.isNotEmpty()) {
                            val pct = payload[0].toInt().coerceIn(0, 100)
                            val targetVol = (pct * maxVol) / 100
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                        }
                    }
                    ThrowProtocol.PKT_DISCONNECT -> break
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { socket.close() } catch (_: Throwable) {}
            _hostState.value = _hostState.value.copy(
                connectedViewerName = null,
                statusText = if (_hostState.value.isHosting) "Waiting for viewer with 6-digit code…" else "Ready to share screen"
            )
        }
    }

    fun sendVideoPacket(isConfig: Boolean, frameBytes: ByteArray, width: Int, height: Int) {
        val header = ByteBuffer.allocate(8 + frameBytes.size)
            .putInt(width)
            .putInt(height)
            .put(frameBytes)
            .array()

        if (isConfig) {
            lastVideoConfigPacket = header
        }
        val out = activeViewerOut ?: return
        synchronized(hostWriteLock) {
            try {
                writePacket(
                    out,
                    if (isConfig) ThrowProtocol.PKT_VIDEO_CONFIG else ThrowProtocol.PKT_VIDEO_FRAME,
                    header
                )
            } catch (_: Throwable) {
                activeViewerOut = null
            }
        }
    }

    fun connectAsViewer(
        host: String,
        port: Int,
        pinCode: String,
        peerName: String,
        listener: VideoFrameListener
    ) {
        disconnectViewer()
        videoListener = listener
        _viewerState.value = ThrowViewerState.Connecting(peerName)

        scope.launch {
            try {
                val socket = Socket(host, port).apply { tcpNoDelay = true }
                clientSocket = socket
                val output = DataOutputStream(socket.getOutputStream())
                val input = DataInputStream(socket.getInputStream())
                clientOut = output

                val viewerName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                val req = JSONObject()
                    .put("pin", pinCode)
                    .put("viewerName", viewerName)
                    .toString().toByteArray(Charsets.UTF_8)
                writePacket(output, ThrowProtocol.PKT_AUTH_REQ, req)

                val resType = input.readUnsignedByte()
                val resLen = input.readInt()
                val resBytes = ByteArray(resLen)
                input.readFully(resBytes)
                if (resType != ThrowProtocol.PKT_AUTH_RES) {
                    throw IllegalStateException("Unexpected handshake response")
                }
                val resJson = JSONObject(String(resBytes, Charsets.UTF_8))
                if (!resJson.optBoolean("ok", false)) {
                    val reason = resJson.optString("reason", "Authentication failed")
                    _viewerState.value = ThrowViewerState.Error(reason)
                    listener.onDisconnected(reason)
                    socket.close()
                    return@launch
                }

                val remoteReady = resJson.optBoolean("remoteControl", false)
                val vol = resJson.optInt("volume", 50)
                _viewerState.value = ThrowViewerState.Connected(peerName, remoteReady, vol)

                while (!socket.isClosed) {
                    val type = input.readUnsignedByte()
                    val len = input.readInt()
                    if (len < 0 || len > 8 * 1024 * 1024) break
                    val payload = ByteArray(len)
                    if (len > 0) input.readFully(payload)

                    when (type) {
                        ThrowProtocol.PKT_VIDEO_CONFIG -> {
                            if (payload.size > 8) {
                                val buf = ByteBuffer.wrap(payload)
                                val w = buf.int
                                val h = buf.int
                                val csd = ByteArray(payload.size - 8)
                                buf.get(csd)
                                listener.onVideoConfig(w, h, csd)
                            }
                        }
                        ThrowProtocol.PKT_VIDEO_FRAME -> {
                            if (payload.size > 8) {
                                val frame = payload.copyOfRange(8, payload.size)
                                listener.onVideoFrame(frame)
                            }
                        }
                        ThrowProtocol.PKT_DISCONNECT -> break
                    }
                }
                listener.onDisconnected("Session ended")
            } catch (t: Throwable) {
                val msg = t.message ?: "Connection lost"
                _viewerState.value = ThrowViewerState.Error(msg)
                listener.onDisconnected(msg)
            } finally {
                disconnectViewer()
            }
        }
    }

    fun sendTouchEvent(action: Int, normalizedX: Float, normalizedY: Float) {
        val out = clientOut ?: return
        val bytes = ByteBuffer.allocate(9)
            .put(action.toByte())
            .putFloat(normalizedX)
            .putFloat(normalizedY)
            .array()
        scope.launch {
            synchronized(clientWriteLock) {
                try { writePacket(out, ThrowProtocol.PKT_TOUCH_EVENT, bytes) } catch (_: Throwable) {}
            }
        }
    }

    fun sendNavAction(navAction: Int) {
        val out = clientOut ?: return
        scope.launch {
            synchronized(clientWriteLock) {
                try { writePacket(out, ThrowProtocol.PKT_NAV_ACTION, byteArrayOf(navAction.toByte())) } catch (_: Throwable) {}
            }
        }
    }

    fun sendVolumePercent(percent: Int) {
        val out = clientOut ?: return
        scope.launch {
            synchronized(clientWriteLock) {
                try { writePacket(out, ThrowProtocol.PKT_VOLUME_SET, byteArrayOf(percent.coerceIn(0, 100).toByte())) } catch (_: Throwable) {}
            }
        }
    }

    fun disconnectViewer() {
        val out = clientOut
        if (out != null) {
            scope.launch {
                synchronized(clientWriteLock) {
                    try { writePacket(out, ThrowProtocol.PKT_DISCONNECT, ByteArray(0)) } catch (_: Throwable) {}
                }
            }
        }
        clientOut = null
        try { clientSocket?.close() } catch (_: Throwable) {}
        clientSocket = null
        videoListener = null
        _viewerState.value = ThrowViewerState.Idle
    }

    private fun writePacket(out: DataOutputStream, type: Int, payload: ByteArray) {
        out.writeByte(type)
        out.writeInt(payload.size)
        if (payload.isNotEmpty()) out.write(payload)
        out.flush()
    }

    private fun registerNsdService(context: Context) {
        unregisterNsdService()
        try {
            val mgr = (nsdManager ?: context.getSystemService(Context.NSD_SERVICE) as NsdManager).also {
                nsdManager = it
            }
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().replace("|", " ")
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "ThrowID-$deviceName"
                serviceType = NSD_SERVICE_TYPE
                port = ThrowProtocol.TCP_PORT
                val remoteOk = ThrowRemoteControlService.isEnabled(context)
                setAttribute("rc", if (remoteOk) "1" else "0")
                setAttribute("name", deviceName)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) = Unit
                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            }
            nsdRegistrationListener = listener
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Throwable) {}
    }

    private fun unregisterNsdService() {
        val listener = nsdRegistrationListener ?: return
        nsdRegistrationListener = null
        try { nsdManager?.unregisterService(listener) } catch (_: Throwable) {}
    }

    private fun startNsdDiscovery(context: Context) {
        if (nsdDiscoveryListener != null) return
        try {
            val mgr = (nsdManager ?: context.getSystemService(Context.NSD_SERVICE) as NsdManager).also {
                nsdManager = it
            }
            val localIps = getLocalIpAddresses()
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!serviceInfo.serviceType.contains("xperiathrow")) return
                    @Suppress("DEPRECATION")
                    mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(si: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val ip = si.host?.hostAddress ?: return
                            if (ip in localIps) return
                            val displayName = si.attributes["name"]?.let { String(it, Charsets.UTF_8) }
                                ?: si.serviceName.removePrefix("ThrowID-")
                            val remoteReady = si.attributes["rc"]?.let { String(it, Charsets.UTF_8) == "1" } ?: false
                            val peer = ThrowPeer(
                                deviceName = displayName,
                                hostAddress = ip,
                                tcpPort = si.port,
                                isHosting = true,
                                remoteControlReady = remoteReady,
                                lastSeenMs = System.currentTimeMillis()
                            )
                            peerCache[ip] = peer
                            _discoveredPeers.value = peerCache.values.sortedBy { it.deviceName }
                        }
                    })
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    stopNsdDiscovery()
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            nsdDiscoveryListener = listener
            mgr.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Throwable) {}
    }

    private fun stopNsdDiscovery() {
        val listener = nsdDiscoveryListener ?: return
        nsdDiscoveryListener = null
        try { nsdManager?.stopServiceDiscovery(listener) } catch (_: Throwable) {}
    }

    private fun getBroadcastAddresses(): List<InetAddress> {
        val result = mutableSetOf<InetAddress>()
        try {
            result.add(InetAddress.getByName("255.255.255.255"))
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result.toList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    ifaceAddr.broadcast?.let { result.add(it) }
                }
            }
        } catch (_: Throwable) {}
        return result.toList()
    }

    private fun getLocalIpAddresses(): Set<String> {
        val ips = mutableSetOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return ips
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        addr.hostAddress?.let { ips.add(it) }
                    }
                }
            }
        } catch (_: Throwable) {}
        return ips
    }
}
