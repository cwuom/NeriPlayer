@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.lanltw

import fi.iki.elonen.NanoHTTPD
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import moe.ouom.neriplayer.kmp.jdk.SocketTransport
import moe.ouom.neriplayer.kmp.jdk.Thread
import org.java_websocket.WebSocket
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import platform.posix.SOL_SOCKET
import platform.posix.SO_LINGER
import platform.posix.linger
import platform.posix.setsockopt

/** 同一个 Wi-Fi 里谁都能连过来，不讲理的也不能把应用弄垮 */
class RudePeerTest {
    private class Web(port: Int = 0) : NanoHTTPD(port) {
        override fun serve(session: IHTTPSession): Response = newFixedLengthResponse("x".repeat(200_000))
    }

    private fun ask(port: Int): String = SocketTransport.open(port).let { socket ->
        socket.getOutputStream().write(REQUEST)
        socket.getInputStream().readBytes().decodeToString().substringBefore("\r\n").also { socket.close() }
    }

    /** 问完马上掐断，有的在我们接手之前就断了。那时往回写会收到 SIGPIPE，没管住的话整个进程直接结束 */
    @Test
    fun peersThatHangUpAtOnceDoNotEndTheProcess() {
        val server = Web().apply { start(5_000, true) }
        try {
            repeat(300) {
                // 来得太快、排队的位置满了会被系统回绝，这不是这里要看的
                val fd = runCatching { SocketTransport.dial(server.listeningPort) }.getOrElse { return@repeat Thread.sleep(5) }
                REQUEST.usePinned { platform.posix.write(fd, it.addressOf(0), REQUEST.size.convert()) }
                hangUp(fd)
            }
            Thread.sleep(200)
            assertEquals("HTTP/1.1 200 OK", ask(server.listeningPort))
        } finally {
            server.stop()
        }
    }

    @Test
    fun theSamePortCanBeOpenedAgainRightAway() {
        val first = Web().apply { start(5_000, true) }
        val port = first.listeningPort
        first.stop()
        repeat(100) { Web(port).apply { start(5_000, true) }.stop() }
        val last = Web(port).apply { start(5_000, true) }
        try {
            assertEquals("HTTP/1.1 200 OK", ask(port))
        } finally {
            last.stop()
        }
    }

    @Test
    fun oneDeviceCannotTakeEveryConnection() {
        val server = object : WebSocketServer(InetSocketAddress(0), 2, listOf(Draft_6455(emptyList(), 65_536))) {
            override fun onStart() = Unit
            override fun onOpen(socket: WebSocket, handshake: ClientHandshake) = Unit
            override fun onMessage(socket: WebSocket, text: String) = Unit
            override fun onClose(socket: WebSocket, code: Int, reason: String, remote: Boolean) = Unit
            override fun onError(socket: WebSocket?, error: Exception) = Unit
        }
        server.start()
        val sockets = List(100) { SocketTransport.open(server.port).apply { soTimeout = 20 } }
        try {
            // 被拒绝的马上就断，留下来的会一直等我们说话
            val refused = sockets.count { runCatching { it.getInputStream().read() }.getOrNull() == -1 }
            assertTrue(refused in 30..40, "$refused refused")
        } finally {
            sockets.forEach(Socket::close)
            server.stop(100)
        }
    }

    /** 不打招呼，直接让系统告诉对方连接没了 */
    private fun hangUp(fd: Int) = memScoped {
        val now = alloc<linger>().apply { l_onoff = 1; l_linger = 0 }
        setsockopt(fd, SOL_SOCKET, SO_LINGER, now.ptr, sizeOf<linger>().convert())
        platform.posix.close(fd)
    }

    private companion object {
        val REQUEST = "GET / HTTP/1.1\r\nHost: x\r\n\r\n".encodeToByteArray()
    }
}
