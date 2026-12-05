package com.sonymobile.xperiatransfermobile2.throwid

import java.security.SecureRandom

object ThrowProtocol {
    const val TCP_PORT = 49160
    const val UDP_PORT = 49161
    const val MAGIC = "XPERIA_THROW_V1"

    const val PKT_AUTH_REQ = 1
    const val PKT_AUTH_RES = 2
    const val PKT_VIDEO_CONFIG = 3
    const val PKT_VIDEO_FRAME = 4
    const val PKT_TOUCH_EVENT = 5
    const val PKT_NAV_ACTION = 6
    const val PKT_VOLUME_SET = 7
    const val PKT_VOLUME_STATE = 8
    const val PKT_DISCONNECT = 9

    const val NAV_BACK = 1
    const val NAV_HOME = 2
    const val NAV_RECENTS = 3

    const val TOUCH_DOWN = 0
    const val TOUCH_MOVE = 1
    const val TOUCH_UP = 2
    const val TOUCH_CANCEL = 3

    const val PIN_REFRESH_SECONDS = 60
}

data class ThrowPeer(
    val deviceName: String,
    val hostAddress: String,
    val tcpPort: Int,
    val isHosting: Boolean,
    val remoteControlReady: Boolean,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class ThrowHostState(
    val isHosting: Boolean = false,
    val pinCode: String = "------",
    val secondsRemaining: Int = ThrowProtocol.PIN_REFRESH_SECONDS,
    val connectedViewerName: String? = null,
    val remoteControlEnabled: Boolean = false,
    val statusText: String = "Ready to share screen"
)

sealed class ThrowViewerState {
    data object Idle : ThrowViewerState()
    data class Connecting(val peerName: String) : ThrowViewerState()
    data class Connected(
        val peerName: String,
        val remoteControlReady: Boolean,
        val volumePercent: Int
    ) : ThrowViewerState()
    data class Error(val message: String) : ThrowViewerState()
}

object PinCodeGenerator {
    private val random = SecureRandom()

    fun nextSixDigitPin(): String {
        val code = random.nextInt(1_000_000)
        return String.format("%06d", code)
    }
}
