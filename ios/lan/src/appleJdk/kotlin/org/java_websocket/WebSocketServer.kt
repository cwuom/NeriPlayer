@file:Suppress("PackageDirectoryMismatch")

package org.java_websocket

import java.net.Channel
import java.net.after
import java.security.MessageDigest
import java.util.Base64
import moe.ouom.neriplayer.kmp.jdk.synchronized
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import platform.darwin.dispatch_queue_t

private const val HANDSHAKE_TIMEOUT_MS = 10_000L
private const val MAX_HANDSHAKE_BYTES = 8 * 1024
private const val KEY_SUFFIX = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

/** 名字和行为都照着 Java-WebSocket，只留房间服务器用到的部分 */
interface WebSocket {
    fun send(text: String)
    /** 先告诉对方原因，发完再断 */
    fun close(code: Int, reason: String)
    /** 不等对方，立刻断 */
    fun closeConnection(code: Int, reason: String)
    fun hasBufferedData(): Boolean
}

class WebsocketNotConnectedException : RuntimeException()

open class WebSocketImpl(private val server: WebSocketServer, private val draft: Draft_6455) : WebSocket {
    private enum class State { HANDSHAKE, OPEN, CLOSING, CLOSED }

    private var state = State.HANDSHAKE
    private var channel: Channel? = null
    private var greeting = ByteArray(0)
    private val frames = FrameReader(draft.maxBytes)

    internal fun attach(fd: Int, queue: dispatch_queue_t) {
        val opened = Channel(fd, queue, ::received) { closeConnection(FrameReader.ABNORMAL, "", remote = true) }
        channel = opened
        opened.open()
        queue.after(HANDSHAKE_TIMEOUT_MS) { if (state == State.HANDSHAKE) closeConnection(FrameReader.ABNORMAL, "", remote = false) }
    }

    private fun received(bytes: ByteArray, count: Int) {
        try {
            if (state != State.HANDSHAKE) return read(bytes, 0, count)
            greeting += bytes.copyOf(count)
            val end = fi.iki.elonen.NanoHTTPD.headerEnd(greeting, greeting.size)
            if (end == 0) return if (greeting.size > MAX_HANDSHAKE_BYTES) refuse() else Unit
            val key = keyFrom(greeting.decodeToString(0, end)) ?: return refuse()
            val rest = greeting.copyOfRange(end, greeting.size)
            greeting = ByteArray(0)
            val answer = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + KEY_SUFFIX).encodeToByteArray()))
            channel?.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $answer\r\n\r\n".encodeToByteArray())
            state = State.OPEN
            server.onOpen(this, object : ClientHandshake {})
            read(rest, 0, rest.size)
        } catch (error: ProtocolException) {
            close(error.code, "", remote = false)
        } catch (error: Exception) {
            server.onError(this, error)
        }
    }

    private fun keyFrom(text: String): String? {
        val request = runCatching { fi.iki.elonen.NanoHTTPD.parse(text) }.getOrNull() ?: return null
        val isUpgrade = request.headers["upgrade"].equals("websocket", ignoreCase = true) && request.headers["sec-websocket-version"] == "13"
        return request.headers["sec-websocket-key"]?.takeIf { isUpgrade && it.isNotEmpty() }
    }

    private fun refuse() {
        channel?.write("HTTP/1.1 404 WebSocket Upgrade Failure\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".encodeToByteArray())
        closeConnection(FrameReader.PROTOCOL_ERROR, "", remote = false)
    }

    private fun read(bytes: ByteArray, offset: Int, count: Int) = frames.feed(bytes, offset, count) { opcode, payload ->
        when (opcode) {
            FrameReader.TEXT -> if (state == State.OPEN) server.onMessage(this, text(payload))
            // 上一句还没发出去就不再答，不然只问不收的人能让我们越攒越多
            FrameReader.PING -> if (!hasBufferedData()) channel?.write(FrameReader.encode(FrameReader.PONG, payload))
            FrameReader.CLOSE -> {
                val code = if (payload.size >= 2) (payload[0].toInt() and 0xff shl 8) or (payload[1].toInt() and 0xff) else FrameReader.NO_CODE
                val reason = if (payload.size > 2) text(payload.copyOfRange(2, payload.size)) else ""
                if (state == State.CLOSING) closeConnection(code, reason, remote = true) else close(code, reason, remote = true)
            }
        }
    }

    private fun text(bytes: ByteArray): String = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        throw ProtocolException(FrameReader.BAD_TEXT, "invalid text")
    }

    override fun send(text: String) {
        if (state != State.OPEN) throw WebsocketNotConnectedException()
        channel?.write(FrameReader.encode(FrameReader.TEXT, text.encodeToByteArray()))
    }

    override fun hasBufferedData(): Boolean = channel?.hasPending == true
    override fun close(code: Int, reason: String) = close(code, reason, remote = false)
    override fun closeConnection(code: Int, reason: String) = closeConnection(code, reason, remote = false)

    private fun close(code: Int, reason: String, remote: Boolean) {
        val wasOpen = synchronized(this) { (state == State.OPEN).also { if (it) state = State.CLOSING } }
        if (!wasOpen) return
        // 1005 只是“对方没说原因”，不能写进帧里
        val payload = if (code == FrameReader.NO_CODE) ByteArray(0) else byteArrayOf((code ushr 8).toByte(), code.toByte()) + reason.encodeToByteArray()
        channel?.write(FrameReader.encode(FrameReader.CLOSE, payload))
        server.onClosing(this, code, reason, remote)
        channel?.drain { closeConnection(code, reason, remote) }
    }

    private fun closeConnection(code: Int, reason: String, remote: Boolean) {
        val wasClosed = synchronized(this) { (state == State.CLOSED).also { state = State.CLOSED } }
        if (wasClosed) return
        channel?.close()
        server.forget(this)
        server.onClose(this, code, reason, remote)
    }
}
