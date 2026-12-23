@file:Suppress("PackageDirectoryMismatch")

package org.java_websocket.server

import java.net.InetSocketAddress
import java.net.Listener
import java.net.SocketException
import java.net.after
import moe.ouom.neriplayer.kmp.jdk.synchronized
import org.java_websocket.FrameReader
import org.java_websocket.WebSocket
import org.java_websocket.WebSocketImpl
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ClientHandshake
import platform.darwin.DISPATCH_QUEUE_PRIORITY_HIGH
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_set_target_queue

/** 房间最多二十人，多留一些给正在重连和还没打完招呼的。再多就是有人在捣乱，会把整个应用能开的文件和连接占光 */
private const val MAX_CONNECTIONS = 64

/** 所有连接共用一条串行队列，不为每个成员开线程 */
abstract class WebSocketServer(
    @Suppress("UNUSED_PARAMETER") address: InetSocketAddress,
    @Suppress("UNUSED_PARAMETER") decoders: Int,
    private val drafts: List<Draft_6455>
) {
    /** 对时的消息要尽快答，优先级比普通工作高 */
    private val queue = dispatch_queue_create("neri.lan-room", null).also { dispatch_set_target_queue(it, dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_HIGH.toLong(), 0u)) }
    private val connections = LinkedHashSet<WebSocketImpl>()
    private var listener: Listener? = null

    /** 判活由房间自己做，这里不另外计时 */
    var connectionLostTimeout = 0
    var isReuseAddr = true
    val port: Int get() = listener?.port ?: 0

    abstract fun onStart()
    abstract fun onOpen(socket: WebSocket, handshake: ClientHandshake)
    abstract fun onMessage(socket: WebSocket, text: String)
    abstract fun onClose(socket: WebSocket, code: Int, reason: String, remote: Boolean)
    abstract fun onError(socket: WebSocket?, error: Exception)
    open fun onClosing(socket: WebSocket, code: Int, reason: String, remote: Boolean) = Unit

    fun start() {
        try {
            listener = Listener(queue, ::accept) { onError(null, it) }
        } catch (error: SocketException) {
            return onError(null, error)
        }
        dispatch_async(queue) { onStart() }
    }

    private fun accept(fd: Int) {
        val connection = WebSocketImpl(this, drafts.first())
        val hasRoom = synchronized(this) { (connections.size < MAX_CONNECTIONS).also { if (it) connections += connection } }
        if (!hasRoom) {
            platform.posix.close(fd)
            return
        }
        connection.attach(fd, queue)
    }

    internal fun forget(connection: WebSocketImpl) { synchronized(this) { connections -= connection } }

    /** 告诉每个成员服务器要关了，[timeout] 毫秒后还没断干净的直接断 */
    fun stop(timeout: Int) {
        listener?.close()
        val remaining = synchronized(this) { connections.toList() }
        remaining.forEach { it.close(FrameReader.GOING_AWAY, "") }
        queue.after(timeout.toLong()) { remaining.forEach { it.closeConnection(FrameReader.ABNORMAL, "") } }
    }
}
