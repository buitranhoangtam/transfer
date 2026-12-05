package com.sonymobile.xperiatransfermobile2.ui

import android.annotation.SuppressLint
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.sonymobile.xperiatransfermobile2.databinding.ActivityThrowViewerBinding
import com.sonymobile.xperiatransfermobile2.throwid.ThrowIdEngine
import com.sonymobile.xperiatransfermobile2.throwid.ThrowProtocol
import com.sonymobile.xperiatransfermobile2.throwid.ThrowViewerState
import kotlinx.coroutines.launch
import java.nio.ByteBuffer

class ThrowViewerActivity : AppCompatActivity(), SurfaceHolder.Callback, ThrowIdEngine.VideoFrameListener {

    private lateinit var binding: ActivityThrowViewerBinding
    private var decoder: MediaCodec? = null
    private val decoderLock = Any()
    private var surfaceReady = false

    private var hostIp = ""
    private var hostPort = ThrowProtocol.TCP_PORT
    private var pinCode = ""
    private var peerName = ""

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityThrowViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        hostIp = intent.getStringExtra(EXTRA_HOST).orEmpty()
        hostPort = intent.getIntExtra(EXTRA_PORT, ThrowProtocol.TCP_PORT)
        pinCode = intent.getStringExtra(EXTRA_PIN).orEmpty()
        peerName = intent.getStringExtra(EXTRA_PEER_NAME).orEmpty()

        binding.remoteScreenSurface.holder.addCallback(this)

        binding.remoteScreenSurface.setOnTouchListener { view, event ->
            val w = view.width.coerceAtLeast(1).toFloat()
            val h = view.height.coerceAtLeast(1).toFloat()
            val nx = (event.x / w).coerceIn(0f, 1f)
            val ny = (event.y / h).coerceIn(0f, 1f)
            val action = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> ThrowProtocol.TOUCH_DOWN
                MotionEvent.ACTION_MOVE -> ThrowProtocol.TOUCH_MOVE
                MotionEvent.ACTION_UP -> ThrowProtocol.TOUCH_UP
                MotionEvent.ACTION_CANCEL -> ThrowProtocol.TOUCH_CANCEL
                else -> -1
            }
            if (action >= 0) {
                ThrowIdEngine.sendTouchEvent(action, nx, ny)
            }
            true
        }

        binding.btnRemoteBack.setOnClickListener { ThrowIdEngine.sendNavAction(ThrowProtocol.NAV_BACK) }
        binding.btnRemoteHome.setOnClickListener { ThrowIdEngine.sendNavAction(ThrowProtocol.NAV_HOME) }
        binding.btnRemoteRecents.setOnClickListener { ThrowIdEngine.sendNavAction(ThrowProtocol.NAV_RECENTS) }
        binding.btnViewerDisconnect.setOnClickListener { finish() }

        binding.seekRemoteVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    ThrowIdEngine.sendVolumePercent(progress)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        lifecycleScope.launch {
            ThrowIdEngine.viewerState.collect { state ->
                when (state) {
                    is ThrowViewerState.Connecting -> {
                        binding.tvViewerStatus.text = "Connecting to ${state.peerName}…"
                    }
                    is ThrowViewerState.Connected -> {
                        val ctrl = if (state.remoteControlReady) "Remote Control ON" else "View Only"
                        binding.tvViewerStatus.text = "${state.peerName} • $ctrl"
                        binding.seekRemoteVolume.progress = state.volumePercent
                    }
                    is ThrowViewerState.Error -> {
                        Toast.makeText(this@ThrowViewerActivity, state.message, Toast.LENGTH_LONG).show()
                        finish()
                    }
                    ThrowViewerState.Idle -> Unit
                }
            }
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        ThrowIdEngine.connectAsViewer(hostIp, hostPort, pinCode, peerName, this)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        releaseDecoder()
    }

    override fun onVideoConfig(width: Int, height: Int, csd: ByteArray) {
        if (!surfaceReady) return
        synchronized(decoderLock) {
            releaseDecoder()
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                codec.configure(format, binding.remoteScreenSurface.holder.surface, null, 0)
                codec.start()
                decoder = codec
            } catch (_: Throwable) {
            }
        }
    }

    override fun onVideoFrame(data: ByteArray) {
        synchronized(decoderLock) {
            val codec = decoder ?: return
            try {
                val inIndex = codec.dequeueInputBuffer(10_000)
                if (inIndex >= 0) {
                    val buf = codec.getInputBuffer(inIndex)
                    buf?.clear()
                    buf?.put(data)
                    codec.queueInputBuffer(inIndex, 0, data.size, System.nanoTime() / 1000L, 0)
                }
                val info = MediaCodec.BufferInfo()
                var outIndex = codec.dequeueOutputBuffer(info, 0)
                while (outIndex >= 0) {
                    codec.releaseOutputBuffer(outIndex, true)
                    outIndex = codec.dequeueOutputBuffer(info, 0)
                }
            } catch (_: Throwable) {
            }
        }
    }

    override fun onDisconnected(reason: String) {
        runOnUiThread {
            if (!isFinishing) {
                Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    private fun releaseDecoder() {
        try { decoder?.stop() } catch (_: Throwable) {}
        try { decoder?.release() } catch (_: Throwable) {}
        decoder = null
    }

    override fun onDestroy() {
        ThrowIdEngine.disconnectViewer()
        releaseDecoder()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_HOST = "extra_host"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_PIN = "extra_pin"
        const val EXTRA_PEER_NAME = "extra_peer_name"
    }
}
