@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package okhttp3

import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import moe.ouom.neriplayer.kmp.jdk.synchronized
import moe.ouom.neriplayer.kmp.jdk.toByteArray
import moe.ouom.neriplayer.kmp.jdk.toNSData
import moe.ouom.neriplayer.engine.network.SessionRoute
import okio.utf8Size
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionWebSocketCloseCode
import platform.Foundation.NSURLSessionWebSocketDelegateProtocol
import platform.Foundation.NSURLSessionWebSocketMessage
import platform.Foundation.NSURLSessionWebSocketTask
import platform.Foundation.setValue
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_time

/** 房间消息上限 1 MB，多收一点让上层自己报“太大” */
private const val MAX_MESSAGE_BYTES = 4L * 1024 * 1024
private const val HANDSHAKE_TIMEOUT_SECONDS = 20.0

interface WebSocket {
    fun send(text: String): Boolean
    /** 交给系统但还没发出去的字节数 */
    fun queueSize(): Long
    fun close(code: Int, reason: String?): Boolean
    fun cancel()
}

abstract class WebSocketListener {
    open fun onOpen(webSocket: WebSocket, response: Response) = Unit
    open fun onMessage(webSocket: WebSocket, text: String) = Unit
    open fun onClosing(webSocket: WebSocket, code: Int, reason: String) = Unit
    open fun onClosed(webSocket: WebSocket, code: Int, reason: String) = Unit
    open fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = Unit
}

/** 收到关闭或出错后只报一次，之后的回调都不再传出去 */
private class NativeWebSocket(private val call: Call, private val listener: WebSocketListener, private val settings: ClientSettings) : WebSocket {
    private val request = call.request
    private val pingMs = settings.pingMs
    private var task: NSURLSessionWebSocketTask? = null
    private var finished = false
    private var awaitsPong = false
    private val queued = AtomicLong()

    fun open() {
        val address = NSURL.URLWithString(request.url.toString().replaceFirst("http", "ws"))
            ?: return fail(IOException("invalid url"))
        val native = NSMutableURLRequest.requestWithURL(address).apply {
            setTimeoutInterval(HANDSHAKE_TIMEOUT_SECONDS)
            request.headers.pairs.forEach { (name, value) -> setValue(value, forHTTPHeaderField = name) }
        }
        val started = (if (settings.isDirect) WebSockets.direct else WebSockets.shared).start(native, this)
        synchronized(this) { task = started }
        started.resume()
        receive(started)
    }

    private fun receive(task: NSURLSessionWebSocketTask) {
        task.receiveMessageWithCompletionHandler { message: NSURLSessionWebSocketMessage?, error: NSError? ->
            // 出错时系统随后会报一次结束，在那里统一处理
            if (error != null || message == null || synchronized(this) { finished }) return@receiveMessageWithCompletionHandler
            message.string?.let {
                settings.events.responseBodyEnd(call, it.utf8Size())
                listener.onMessage(this, it)
            }
            receive(task)
        }
    }

    fun opened() {
        listener.onOpen(this, response(101))
        if (pingMs > 0) schedulePing()
    }

    private fun schedulePing() {
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, pingMs * NSEC_PER_MSEC.toLong()), dispatch_get_global_queue(0, 0u)) { ping() }
    }

    /** 网络悄悄断了时系统很久都不会报错，到下一次还没等到回应就算断线 */
    private fun ping() {
        val open = synchronized(this) { task.takeUnless { finished } } ?: return
        if (synchronized(this) { awaitsPong.also { awaitsPong = true } }) {
            fail(IOException("sent ping but didn't receive pong within ${pingMs}ms"))
            open.cancel()
            return
        }
        open.sendPingWithPongReceiveHandler { error -> if (error == null) synchronized(this) { awaitsPong = false } }
        schedulePing()
    }

    fun closed(code: Int, reason: NSData?) {
        if (!finish()) return
        val text = reason?.toByteArray()?.decodeToString().orEmpty()
        listener.onClosing(this, code, text)
        listener.onClosed(this, code, text)
    }

    fun completed(task: NSURLSessionTask, error: NSError?) {
        val status = (task.response as? NSHTTPURLResponse)?.statusCode?.toInt()
        fail(networkFailure(error), status?.takeIf { it != 101 }?.let(::response))
    }

    private fun fail(error: IOException, response: Response? = null) {
        if (finish()) listener.onFailure(this, error, response)
    }

    private fun finish(): Boolean = synchronized(this) { !finished.also { finished = true } }

    private fun response(code: Int) = Response(request, code, "", Headers(emptyList()), ResponseBody(ByteArray(0), 0, null))

    override fun send(text: String): Boolean {
        val open = synchronized(this) { task.takeUnless { finished } } ?: return false
        val size = text.length.toLong()
        queued.addAndGet(size)
        settings.events.requestBodyEnd(call, text.utf8Size())
        open.sendMessage(NSURLSessionWebSocketMessage(text)) { queued.addAndGet(-size) }
        return true
    }

    override fun queueSize(): Long = queued.get()

    override fun close(code: Int, reason: String?): Boolean {
        val open = synchronized(this) { task.takeUnless { finished } } ?: return false
        open.cancelWithCloseCode(code.toLong(), reason?.encodeToByteArray()?.toNSData())
        return true
    }

    override fun cancel() { synchronized(this) { task }?.cancel() }
}

internal fun openWebSocket(call: Call, listener: WebSocketListener, settings: ClientSettings): WebSocket =
    NativeWebSocket(call, listener, settings).also { it.open() }

private class WebSockets(isDirect: Boolean) {
    private val sockets = HashMap<ULong, NativeWebSocket>()

    private val delegate = object : NSObject(), NSURLSessionWebSocketDelegateProtocol {
        override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didOpenWithProtocol: String?) {
            find(webSocketTask)?.opened()
        }

        override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didCloseWithCode: NSURLSessionWebSocketCloseCode, reason: NSData?) {
            find(webSocketTask)?.closed(didCloseWithCode.toInt(), reason)
        }

        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            val socket = synchronized(sockets) { sockets.remove(task.taskIdentifier.toULong()) } ?: return
            socket.completed(task, didCompleteWithError)
        }
    }

    private val session = NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
            SessionRoute.apply(this)
            HTTPShouldSetCookies = false
            HTTPCookieStorage = null
            URLCache = null
            URLCredentialStorage = null
            if (isDirect) connectionProxyDictionary = emptyMap<Any?, Any?>()
        },
        delegate, null
    )

    private fun find(task: NSURLSessionTask): NativeWebSocket? = synchronized(sockets) { sockets[task.taskIdentifier.toULong()] }

    fun start(request: NSMutableURLRequest, socket: NativeWebSocket): NSURLSessionWebSocketTask {
        val task = session.webSocketTaskWithRequest(request)
        task.maximumMessageSize = MAX_MESSAGE_BYTES
        synchronized(sockets) { sockets[task.taskIdentifier.toULong()] = socket }
        return task
    }

    companion object {
        val shared by lazy { WebSockets(isDirect = false) }
        val direct by lazy { WebSockets(isDirect = true) }
    }
}
