package com.sonymobile.xperiatransfermobile2.communication

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

object TransferPacketType {
    const val HANDSHAKE = 1
    const val MANIFEST = 2
    const val ITEM_JSON = 3
    const val ITEM_FILE = 4
    const val CATEGORY_DONE = 5
    const val ALL_DONE = 6
    const val CANCEL = 7
}

data class TransferFrame(
    val type: Int,
    val meta: JSONObject,
    val payloadSize: Long
)

class TransferSocketSession(private val socket: Socket) {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 65536))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 65536))
    private val buffer = ByteArray(65536)

    @Synchronized
    fun sendJsonPacket(type: Int, meta: JSONObject) {
        val metaBytes = meta.toString().toByteArray(Charsets.UTF_8)
        output.writeInt(type)
        output.writeInt(metaBytes.size)
        output.write(metaBytes)
        output.writeLong(0L)
        output.flush()
    }

    @Synchronized
    fun sendStreamPacket(
        type: Int,
        meta: JSONObject,
        payloadSize: Long,
        source: InputStream,
        onChunkSent: (Long) -> Unit
    ) {
        val metaBytes = meta.toString().toByteArray(Charsets.UTF_8)
        output.writeInt(type)
        output.writeInt(metaBytes.size)
        output.write(metaBytes)
        output.writeLong(payloadSize)

        var remaining = payloadSize
        while (remaining > 0L) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = source.read(buffer, 0, toRead)
            if (read <= 0) break
            output.write(buffer, 0, read)
            remaining -= read
            onChunkSent(read.toLong())
        }
        if (remaining > 0L) {
            buffer.fill(0)
            while (remaining > 0L) {
                val pad = minOf(buffer.size.toLong(), remaining).toInt()
                output.write(buffer, 0, pad)
                remaining -= pad
            }
        }
        output.flush()
    }

    fun readFrameHeader(): TransferFrame {
        val type = input.readInt()
        val metaLen = input.readInt()
        val metaBytes = ByteArray(metaLen)
        input.readFully(metaBytes)
        val payloadSize = input.readLong()
        val meta = JSONObject(String(metaBytes, Charsets.UTF_8))
        return TransferFrame(type, meta, payloadSize)
    }

    fun copyPayloadTo(payloadSize: Long, dest: OutputStream, onChunkRead: (Long) -> Unit) {
        var remaining = payloadSize
        while (remaining > 0L) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) throw IllegalStateException("Stream closed prematurely")
            dest.write(buffer, 0, read)
            remaining -= read
            onChunkRead(read.toLong())
        }
        dest.flush()
    }

    fun skipPayload(payloadSize: Long) {
        var remaining = payloadSize
        while (remaining > 0L) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) break
            remaining -= read
        }
    }

    fun close() {
        runCatching { socket.close() }
    }

    companion object {
        fun accept(serverSocket: ServerSocket): TransferSocketSession {
            val client = serverSocket.accept().apply {
                tcpNoDelay = true
                soTimeout = 60_000
            }
            return TransferSocketSession(client)
        }

        fun connect(host: String, port: Int): TransferSocketSession {
            val socket = Socket().apply {
                tcpNoDelay = true
                soTimeout = 60_000
                connect(InetSocketAddress(host, port), 10_000)
            }
            return TransferSocketSession(socket)
        }
    }
}
