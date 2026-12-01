package com.sonymobile.xperiatransfermobile2.service

import android.content.Context
import android.os.Build
import com.sonymobile.xperiatransfermobile2.communication.TransferPacketType
import com.sonymobile.xperiatransfermobile2.communication.TransferSocketSession
import com.sonymobile.xperiatransfermobile2.communication.WifiDirectManager
import com.sonymobile.xperiatransfermobile2.content.ContentReceiverEngine
import com.sonymobile.xperiatransfermobile2.content.ContentScanner
import com.sonymobile.xperiatransfermobile2.content.ContentSenderEngine
import com.sonymobile.xperiatransfermobile2.model.CategorySummary
import com.sonymobile.xperiatransfermobile2.model.ContentCategory
import com.sonymobile.xperiatransfermobile2.model.TransferPhase
import com.sonymobile.xperiatransfermobile2.model.TransferProgressState
import com.sonymobile.xperiatransfermobile2.model.TransferRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

object TransferCoordinator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(TransferProgressState())
    val state: StateFlow<TransferProgressState> = _state.asStateFlow()

    private val _scannedCategories = MutableStateFlow<List<CategorySummary>>(emptyList())
    val scannedCategories: StateFlow<List<CategorySummary>> = _scannedCategories.asStateFlow()

    var currentRole: TransferRole = TransferRole.SENDER
    private var activeSession: TransferSocketSession? = null
    private var serverSocket: ServerSocket? = null
    private var transferJob: Job? = null
    private val cancelled = AtomicBoolean(false)

    private var lastSpeedSampleTime = 0L
    private var lastSpeedSampleBytes = 0L
    private var currentSpeedBps = 0L

    fun scanDeviceContent(context: Context) {
        scope.launch {
            _scannedCategories.value = ContentScanner.scanAll(context.applicationContext)
        }
    }

    fun startReceiverServer(context: Context, onConnected: () -> Unit) {
        stopSession()
        cancelled.set(false)
        _state.value = TransferProgressState(phase = TransferPhase.WAITING_CONNECTION)
        transferJob = scope.launch {
            runCatching {
                val srv = ServerSocket(WifiDirectManager.TCP_PORT).also { serverSocket = it }
                val session = TransferSocketSession.accept(srv)
                activeSession = session
                val handshake = session.readFrameHeader()
                val peerName = handshake.meta.optString("deviceName", "Sender device")
                session.sendJsonPacket(
                    TransferPacketType.HANDSHAKE,
                    JSONObject().put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                )
                _state.value = _state.value.copy(
                    phase = TransferPhase.CONNECTED,
                    peerName = peerName
                )
                launch(Dispatchers.Main) { onConnected() }

                val receiver = ContentReceiverEngine(context.applicationContext)
                resetSpeedTracker()
                receiver.receiveAll(
                    session = session,
                    isCancelled = { cancelled.get() },
                    onManifest = { total, categories ->
                        _state.value = _state.value.copy(
                            phase = TransferPhase.RESTORING,
                            totalBytes = total,
                            categories = categories
                        )
                    },
                    onProgress = { category, itemName, deltaBytes, itemInc ->
                        updateProgress(category, itemName, deltaBytes, itemInc)
                    },
                    onCategoryDone = { cat ->
                        val updated = _state.value.categories.map {
                            if (it.category == cat) it.copy(statusText = "Done") else it
                        }
                        _state.value = _state.value.copy(categories = updated)
                    }
                )
                _state.value = _state.value.copy(
                    phase = if (cancelled.get()) TransferPhase.CANCELLED else TransferPhase.COMPLETED
                )
            }.onFailure { err ->
                if (!cancelled.get()) {
                    _state.value = _state.value.copy(
                        phase = TransferPhase.FAILED,
                        errorMessage = err.message ?: "Connection lost while receiving data"
                    )
                }
            }
            closeSocketsOnly()
        }
    }

    fun connectAndSend(
        context: Context,
        host: String,
        port: Int = WifiDirectManager.TCP_PORT,
        selected: List<CategorySummary>,
        onConnected: () -> Unit
    ) {
        stopSession()
        cancelled.set(false)
        val totalBytes = selected.sumOf { it.totalBytes }
        _state.value = TransferProgressState(
            phase = TransferPhase.WAITING_CONNECTION,
            totalBytes = totalBytes,
            categories = selected.map { it.copy(processedCount = 0, processedBytes = 0L, statusText = "Pending") }
        )

        transferJob = scope.launch {
            runCatching {
                val session = TransferSocketSession.connect(host, port)
                activeSession = session
                session.sendJsonPacket(
                    TransferPacketType.HANDSHAKE,
                    JSONObject().put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                )
                val ack = session.readFrameHeader()
                val peerName = ack.meta.optString("deviceName", "Receiver device")
                _state.value = _state.value.copy(
                    phase = TransferPhase.TRANSFERRING,
                    peerName = peerName
                )
                launch(Dispatchers.Main) { onConnected() }

                val sender = ContentSenderEngine(context.applicationContext)
                resetSpeedTracker()
                sender.sendSelectedCategories(
                    session = session,
                    selected = selected,
                    isCancelled = { cancelled.get() }
                ) { category, itemName, deltaBytes, itemInc ->
                    updateProgress(category, itemName, deltaBytes, itemInc)
                }

                _state.value = _state.value.copy(
                    phase = if (cancelled.get()) TransferPhase.CANCELLED else TransferPhase.COMPLETED
                )
            }.onFailure { err ->
                if (!cancelled.get()) {
                    _state.value = _state.value.copy(
                        phase = TransferPhase.FAILED,
                        errorMessage = err.message ?: "Unable to connect to receiving device"
                    )
                }
            }
            closeSocketsOnly()
        }
    }

    fun cancelTransfer() {
        cancelled.set(true)
        scope.launch {
            runCatching { activeSession?.sendJsonPacket(TransferPacketType.CANCEL, JSONObject()) }
            closeSocketsOnly()
            _state.value = _state.value.copy(phase = TransferPhase.CANCELLED)
        }
    }

    fun stopSession() {
        cancelled.set(true)
        transferJob?.cancel()
        transferJob = null
        closeSocketsOnly()
    }

    private fun resetSpeedTracker() {
        lastSpeedSampleTime = System.currentTimeMillis()
        lastSpeedSampleBytes = 0L
        currentSpeedBps = 0L
    }

    private fun updateProgress(
        category: ContentCategory,
        itemName: String,
        deltaBytes: Long,
        itemIncrement: Int
    ) {
        val cur = _state.value
        val newBytes = cur.bytesTransferred + deltaBytes
        val now = System.currentTimeMillis()
        val elapsed = now - lastSpeedSampleTime
        if (elapsed >= 600L) {
            val deltaSample = newBytes - lastSpeedSampleBytes
            currentSpeedBps = (deltaSample * 1000L) / elapsed.coerceAtLeast(1L)
            lastSpeedSampleTime = now
            lastSpeedSampleBytes = newBytes
        }

        val updatedCats = cur.categories.map { summary ->
            if (summary.category == category) {
                summary.copy(
                    processedCount = summary.processedCount + itemIncrement,
                    processedBytes = summary.processedBytes + deltaBytes,
                    statusText = "Processing"
                )
            } else {
                summary
            }
        }

        _state.value = cur.copy(
            currentCategory = category,
            currentItemName = itemName,
            bytesTransferred = newBytes,
            speedBytesPerSec = currentSpeedBps,
            categories = updatedCats
        )
    }

    private fun closeSocketsOnly() {
        runCatching { activeSession?.close() }
        activeSession = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }
}
