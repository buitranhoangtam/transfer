package com.sonymobile.xperiatransfermobile2.quickshare

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.sonymobile.xperiatransfermobile2.communication.TransferSocketSession
import com.sonymobile.xperiatransfermobile2.model.PeerDevice
import kotlinx.coroutines.CompletableDeferred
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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket

sealed class QuickSendPayload {
    data class UriFile(val uri: Uri, val displayName: String, val size: Long, val mimeType: String) : QuickSendPayload()
    data class AppBundle(val app: InstalledAppItem) : QuickSendPayload()
}

data class QuickIncomingOffer(
    val senderName: String,
    val itemCount: Int,
    val totalBytes: Long,
    val summary: String,
    val decision: CompletableDeferred<Boolean>
)

data class ReceivedAppBundle(
    val label: String,
    val packageName: String,
    val apkFiles: List<File>
)

data class QuickShareUiState(
    val isBusy: Boolean = false,
    val statusMessage: String = "Ready to send or receive",
    val progressPercent: Int = 0,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val receivedAppBundles: List<ReceivedAppBundle> = emptyList(),
    val receivedFileNames: List<String> = emptyList()
)

object QuickShareManager {
    private const val QUICK_TCP_PORT = 49154
    private const val QUICK_UDP_PORT = 49155
    private const val MAGIC = "XPERIA_QUICK_V1"

    private const val PKT_OFFER = 10
    private const val PKT_OFFER_REPLY = 11
    private const val PKT_FILE = 12
    private const val PKT_DONE = 13

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _nearbyPeers = MutableStateFlow<List<PeerDevice>>(emptyList())
    val nearbyPeers: StateFlow<List<PeerDevice>> = _nearbyPeers.asStateFlow()

    private val _queuedPayloads = MutableStateFlow<List<QuickSendPayload>>(emptyList())
    val queuedPayloads: StateFlow<List<QuickSendPayload>> = _queuedPayloads.asStateFlow()

    fun addQueuedPayloads(items: List<QuickSendPayload>) {
        if (items.isEmpty()) return
        val current = _queuedPayloads.value.toMutableList()
        items.forEach { payload ->
            val duplicate = when (payload) {
                is QuickSendPayload.UriFile -> current.any { it is QuickSendPayload.UriFile && it.uri == payload.uri }
                is QuickSendPayload.AppBundle -> current.any {
                    it is QuickSendPayload.AppBundle && it.app.packageName == payload.app.packageName
                }
            }
            if (!duplicate) current.add(payload)
        }
        _queuedPayloads.value = current
    }

    fun clearQueuedPayloads() {
        _queuedPayloads.value = emptyList()
    }

    fun getQueuedPackageNames(): Set<String> =
        _queuedPayloads.value.mapNotNull { (it as? QuickSendPayload.AppBundle)?.app?.packageName }.toSet()

    private val _incomingOffer = MutableStateFlow<QuickIncomingOffer?>(null)
    val incomingOffer: StateFlow<QuickIncomingOffer?> = _incomingOffer.asStateFlow()

    private val _uiState = MutableStateFlow(QuickShareUiState())
    val uiState: StateFlow<QuickShareUiState> = _uiState.asStateFlow()

    private val peerLastSeen = mutableMapOf<String, Pair<PeerDevice, Long>>()
    private var started = false
    private var beaconJob: Job? = null
    private var listenerJob: Job? = null
    private var serverJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun start(context: Context) {
        if (started) return
        started = true
        val appCtx = context.applicationContext
        startUdpBeacon()
        startUdpListener(appCtx)
        startTcpServer(appCtx)
        startNsd(appCtx)
    }

    fun stop() {
        started = false
        beaconJob?.cancel()
        listenerJob?.cancel()
        serverJob?.cancel()
        runCatching { serverSocket?.close() }
        serverSocket = null
        stopNsd()
    }

    fun getLocalIpAddress(): String? = getLocalIp()

    fun resolveUriFile(context: Context, uri: Uri): QuickSendPayload.UriFile? {
        var name = "file_${System.currentTimeMillis()}"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = c.getLong(sizeIdx).coerceAtLeast(0L)
            }
        }
        if (size <= 0L) {
            runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    size = afd.length.coerceAtLeast(0L)
                }
            }
        }
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        return QuickSendPayload.UriFile(uri, name, size, mime)
    }

    fun sendPayloads(context: Context, peer: PeerDevice, payloads: List<QuickSendPayload>) {
        if (payloads.isEmpty()) return
        val appCtx = context.applicationContext
        scope.launch {
            val totalBytes = payloads.sumOf {
                when (it) {
                    is QuickSendPayload.UriFile -> it.size
                    is QuickSendPayload.AppBundle -> it.app.totalBytes
                }
            }
            val fileCount = payloads.sumOf {
                when (it) {
                    is QuickSendPayload.UriFile -> 1
                    is QuickSendPayload.AppBundle -> it.app.apkPaths.size
                }
            }
            val summary = payloads.take(3).joinToString(", ") {
                when (it) {
                    is QuickSendPayload.UriFile -> it.displayName
                    is QuickSendPayload.AppBundle -> "${it.app.label}.apk"
                }
            } + if (payloads.size > 3) " +${payloads.size - 3} more" else ""

            _uiState.value = QuickShareUiState(
                isBusy = true,
                statusMessage = "Waiting for ${peer.name} to accept…",
                totalBytes = totalBytes
            )

            runCatching {
                val session = TransferSocketSession.connect(peer.address, peer.port)
                try {
                    session.sendJsonPacket(
                        PKT_OFFER,
                        JSONObject().apply {
                            put("senderName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                            put("itemCount", fileCount)
                            put("totalBytes", totalBytes)
                            put("summary", summary)
                        }
                    )
                    val reply = session.readFrameHeader()
                    if (reply.type != PKT_OFFER_REPLY || !reply.meta.optBoolean("accepted", false)) {
                        _uiState.value = QuickShareUiState(
                            isBusy = false,
                            statusMessage = "${peer.name} declined the transfer"
                        )
                        return@launch
                    }

                    var sentBytes = 0L
                    for (item in payloads) {
                        when (item) {
                            is QuickSendPayload.UriFile -> {
                                appCtx.contentResolver.openInputStream(item.uri)?.use { stream ->
                                    val meta = JSONObject().apply {
                                        put("kind", "file")
                                        put("displayName", item.displayName)
                                        put("mimeType", item.mimeType)
                                    }
                                    session.sendStreamPacket(PKT_FILE, meta, item.size, stream) { delta ->
                                        sentBytes += delta
                                        updateBusyProgress("Sending ${item.displayName}…", sentBytes, totalBytes)
                                    }
                                }
                            }
                            is QuickSendPayload.AppBundle -> {
                                val app = item.app
                                app.apkPaths.forEachIndexed { idx, path ->
                                    val f = File(path)
                                    val fileName = if (app.isSplit) {
                                        "split_${idx}_${f.name}"
                                    } else {
                                        "${app.label.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.apk"
                                    }
                                    FileInputStream(f).use { stream ->
                                        val meta = JSONObject().apply {
                                            put("kind", "apk")
                                            put("packageName", app.packageName)
                                            put("appLabel", app.label)
                                            put("displayName", fileName)
                                            put("isSplit", app.isSplit)
                                        }
                                        session.sendStreamPacket(PKT_FILE, meta, f.length(), stream) { delta ->
                                            sentBytes += delta
                                            updateBusyProgress("Sending ${app.label}…", sentBytes, totalBytes)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    session.sendJsonPacket(PKT_DONE, JSONObject())
                    _uiState.value = QuickShareUiState(
                        isBusy = false,
                        statusMessage = "Sent $fileCount items to ${peer.name}",
                        progressPercent = 100,
                        bytesTransferred = totalBytes,
                        totalBytes = totalBytes
                    )
                } finally {
                    session.close()
                }
            }.onFailure { err ->
                _uiState.value = QuickShareUiState(
                    isBusy = false,
                    statusMessage = "Send failed: ${err.message}"
                )
            }
        }
    }

    private fun updateBusyProgress(msg: String, done: Long, total: Long) {
        val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
        _uiState.value = _uiState.value.copy(
            isBusy = true,
            statusMessage = msg,
            progressPercent = pct,
            bytesTransferred = done,
            totalBytes = total
        )
    }

    private fun startUdpBeacon() {
        beaconJob?.cancel()
        beaconJob = scope.launch {
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val payload = JSONObject().apply {
                put("magic", MAGIC)
                put("name", deviceName)
                put("port", QUICK_TCP_PORT)
            }.toString().toByteArray(Charsets.UTF_8)

            runCatching {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    while (isActive) {
                        val targets = getBroadcastAddresses()
                        for (addr in targets) {
                            runCatching {
                                socket.send(DatagramPacket(payload, payload.size, addr, QUICK_UDP_PORT))
                            }
                        }
                        delay(1500L)
                    }
                }
            }
        }
    }

    private fun startUdpListener(context: Context) {
        listenerJob?.cancel()
        listenerJob = scope.launch {
            val wifiMgr = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wifiMgr?.createMulticastLock("xperia_quick_mcast")?.apply {
                setReferenceCounted(false)
                runCatching { acquire() }
            }
            try {
                DatagramSocket(QUICK_UDP_PORT).use { socket ->
                    socket.soTimeout = 2000
                    val buf = ByteArray(1024)
                    while (isActive) {
                        val packet = DatagramPacket(buf, buf.size)
                        val ok = runCatching { socket.receive(packet) }.isSuccess
                        val now = System.currentTimeMillis()
                        if (ok) {
                            val ip = packet.address?.hostAddress
                            val localIp = getLocalIp()
                            if (!ip.isNullOrBlank() && ip != localIp) {
                                val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                                runCatching {
                                    val json = JSONObject(msg)
                                    if (json.optString("magic") == MAGIC) {
                                        val name = json.optString("name", "Android")
                                        val port = json.optInt("port", QUICK_TCP_PORT)
                                        peerLastSeen[ip] = PeerDevice("quick_$ip", name, ip, false, port) to now
                                    }
                                }
                            }
                        }
                        peerLastSeen.entries.removeIf { now - it.value.second > 7000L }
                        _nearbyPeers.value = peerLastSeen.values.map { it.first }
                    }
                }
            } finally {
                runCatching { lock?.release() }
            }
        }
    }

    private fun startTcpServer(context: Context) {
        serverJob?.cancel()
        serverJob = scope.launch {
            runCatching {
                val srv = ServerSocket(QUICK_TCP_PORT).also { serverSocket = it }
                while (isActive) {
                    val session = TransferSocketSession.accept(srv)
                    launch { handleIncomingSession(context, session) }
                }
            }
        }
    }

    private suspend fun handleIncomingSession(context: Context, session: TransferSocketSession) {
        try {
            val offerFrame = session.readFrameHeader()
            if (offerFrame.type != PKT_OFFER) return
            val senderName = offerFrame.meta.optString("senderName", "Nearby device")
            val itemCount = offerFrame.meta.optInt("itemCount", 1)
            val totalBytes = offerFrame.meta.optLong("totalBytes", 0L)
            val summary = offerFrame.meta.optString("summary", "$itemCount items")

            val decision = CompletableDeferred<Boolean>()
            _incomingOffer.value = QuickIncomingOffer(senderName, itemCount, totalBytes, summary, decision)
            val accepted = decision.await()
            _incomingOffer.value = null

            session.sendJsonPacket(PKT_OFFER_REPLY, JSONObject().put("accepted", accepted))
            if (!accepted) return

            var receivedBytes = 0L
            val receivedFiles = mutableListOf<String>()
            val appBundles = linkedMapOf<String, Pair<String, MutableList<File>>>()

            while (true) {
                val frame = session.readFrameHeader()
                if (frame.type == PKT_DONE) break
                if (frame.type != PKT_FILE) {
                    session.skipPayload(frame.payloadSize)
                    continue
                }
                val kind = frame.meta.optString("kind", "file")
                val displayName = frame.meta.optString("displayName", "file_${System.currentTimeMillis()}")
                val mime = frame.meta.optString("mimeType", "application/octet-stream")

                if (kind == "apk") {
                    val pkg = frame.meta.optString("packageName", displayName)
                    val label = frame.meta.optString("appLabel", displayName)
                    val isSplit = frame.meta.optBoolean("isSplit", false)
                    val apkDir = File(context.cacheDir, "quick_apks/$pkg").apply { mkdirs() }
                    val outFile = File(apkDir, displayName)
                    FileOutputStream(outFile).use { out ->
                        session.copyPayloadTo(frame.payloadSize, out) { delta ->
                            receivedBytes += delta
                            updateBusyProgress("Receiving $label…", receivedBytes, totalBytes)
                        }
                    }
                    if (!isSplit) {
                        saveFileToDownloads(context, outFile, displayName, "application/vnd.android.package-archive")
                    }
                    val entry = appBundles.getOrPut(pkg) { label to mutableListOf() }
                    entry.second.add(outFile)
                    receivedFiles.add(label)
                } else {
                    saveStreamToDownloads(context, session, frame.payloadSize, displayName, mime) { delta ->
                        receivedBytes += delta
                        updateBusyProgress("Receiving $displayName…", receivedBytes, totalBytes)
                    }
                    receivedFiles.add(displayName)
                }
            }

            val bundles = appBundles.map { (pkg, pair) ->
                ReceivedAppBundle(label = pair.first, packageName = pkg, apkFiles = pair.second)
            }
            _uiState.value = QuickShareUiState(
                isBusy = false,
                statusMessage = "Received ${receivedFiles.size} items from $senderName",
                progressPercent = 100,
                bytesTransferred = totalBytes,
                totalBytes = totalBytes,
                receivedAppBundles = bundles,
                receivedFileNames = receivedFiles
            )
        } catch (err: Exception) {
            _incomingOffer.value = null
            _uiState.value = QuickShareUiState(
                isBusy = false,
                statusMessage = "Receive error: ${err.message}"
            )
        } finally {
            session.close()
        }
    }

    private fun saveStreamToDownloads(
        context: Context,
        session: TransferSocketSession,
        size: Long,
        displayName: String,
        mime: String,
        onChunk: (Long) -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/XperiaTransfer_Quick")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    session.copyPayloadTo(size, out, onChunk)
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                runCatching { context.contentResolver.update(uri, values, null, null) }
                return
            }
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "XperiaTransfer_Quick").apply { mkdirs() }
        FileOutputStream(File(dir, displayName)).use { out ->
            session.copyPayloadTo(size, out, onChunk)
        }
    }

    private fun saveFileToDownloads(context: Context, srcFile: File, displayName: String, mime: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/XperiaTransfer_Quick")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(srcFile).use { it.copyTo(out, 65536) }
                    }
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    context.contentResolver.update(uri, values, null, null)
                }
            }
        }
    }

    private fun getBroadcastAddresses(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        runCatching { list.add(InetAddress.getByName("255.255.255.255")) }
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback) continue
                for (ia in intf.interfaceAddresses) {
                    ia.broadcast?.let { list.add(it) }
                }
            }
        }
        return list.distinct()
    }

    private fun startNsd(context: Context) {
        val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsdManager = mgr
        val serviceType = "_xperiatransfer._tcp."
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val info = NsdServiceInfo().apply {
            serviceName = "XT2_$deviceName"
            this.serviceType = serviceType
            port = QUICK_TCP_PORT
        }
        val regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(nsdServiceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(arg0: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = regListener
        runCatching { mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener) }

        val discListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType.contains("xperiatransfer") && service.serviceName != "XT2_$deviceName") {
                    @Suppress("DEPRECATION")
                    mgr.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val ip = resolved.host?.hostAddress ?: return
                            val localIp = getLocalIp()
                            if (ip == localIp) return
                            val name = resolved.serviceName.removePrefix("XT2_")
                            peerLastSeen[ip] = PeerDevice("nsd_$ip", name, ip, false, resolved.port) to System.currentTimeMillis()
                            _nearbyPeers.value = peerLastSeen.values.map { it.first }
                        }
                    })
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discoveryListener = discListener
        runCatching { mgr.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discListener) }
    }

    private fun stopNsd() {
        val mgr = nsdManager ?: return
        registrationListener?.let { runCatching { mgr.unregisterService(it) } }
        discoveryListener?.let { runCatching { mgr.stopServiceDiscovery(it) } }
        registrationListener = null
        discoveryListener = null
    }

    private fun getLocalIp(): String? {
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback) continue
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress
                }
            }
        }
        return null
    }
}
