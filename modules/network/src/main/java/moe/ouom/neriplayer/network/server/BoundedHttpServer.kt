package moe.ouom.neriplayer.network.server

import fi.iki.elonen.NanoHTTPD
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 同时的连接数和每个连接的总时长都有上限的本地 HTTP 服务
 *
 * 读超时只限制单次读取，一个字节一个字节慢慢发的连接会一直占着名额，所以另外有总时限。
 * 没有人连接时只剩一个等着接入的线程，处理请求的线程闲下来就结束
 */
abstract class BoundedHttpServer(
    host: String, port: Int, maxConnections: Int, private val deadlineMillis: Long, private val name: String
) : NanoHTTPD(host, port) {
    private val deadlines = ScheduledThreadPoolExecutor(1) { Thread(it, "$name-deadline").apply { isDaemon = true } }.apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(IDLE_SECONDS, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private val clients = Clients(maxConnections)

    init {
        setAsyncRunner(clients)
    }

    /** 在读取任何内容之前决定要不要这个连接 */
    protected open fun accepts(socket: Socket): Boolean = true

    /** 从现在起给当前这个连接重新计时。只能在处理请求的线程里调用 */
    protected fun allow(millis: Long) = clients.allow(millis)

    override fun createClientHandler(finalAccept: Socket, inputStream: InputStream): ClientHandler = Client(inputStream, finalAccept)

    override fun stop() {
        // 接收线程退出后才不会再有新连接登记时限
        super.stop()
        clients.close()
        deadlines.shutdownNow()
    }

    private inner class Client(input: InputStream, val socket: Socket) : ClientHandler(input, socket) {
        fun refuse() {
            try {
                socket.getOutputStream().write(BUSY)
                socket.shutdownOutput()
            } catch (_: IOException) {
                // 对方已经走了
            } finally {
                close()
            }
        }
    }

    private inner class Clients(maxConnections: Int) : AsyncRunner {
        private val limits = ConcurrentHashMap<ClientHandler, Future<*>>()
        private val open = ConcurrentHashMap.newKeySet<ClientHandler>()
        private val current = ThreadLocal<ClientHandler>()
        private val workers = ThreadPoolExecutor(0, maxConnections, IDLE_SECONDS, TimeUnit.SECONDS, SynchronousQueue()) {
            Thread(it, name).apply { isDaemon = true }
        }

        override fun exec(client: ClientHandler) {
            if (!accepts((client as Client).socket)) return client.close()
            open += client
            limit(client, deadlineMillis)
            try {
                workers.execute {
                    current.set(client)
                    client.run()
                }
            } catch (_: RejectedExecutionException) {
                closed(client)
                client.refuse()
            }
        }

        fun allow(millis: Long) {
            val client = current.get() ?: return
            limits.remove(client)?.cancel(false)
            limit(client, millis)
        }

        private fun limit(client: ClientHandler, millis: Long) {
            limits[client] = deadlines.schedule(Runnable { client.close() }, millis, TimeUnit.MILLISECONDS)
        }

        override fun closed(client: ClientHandler) {
            open -= client
            limits.remove(client)?.cancel(false)
        }

        /** 边看边关。`toList` 先看数量再取，最后一个连接正好在这中间结束时会抛出异常 */
        override fun closeAll() = open.forEach(ClientHandler::close)

        fun close() {
            closeAll()
            workers.shutdownNow()
        }
    }

    private companion object {
        const val IDLE_SECONDS = 10L
        val BUSY = "HTTP/1.1 503 Service Unavailable\r\nRetry-After: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
    }
}
