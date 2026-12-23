package moe.ouom.neriplayer.core.mcp

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.DataInputStream
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking

internal class ListeningStatsHttpServer(
    host: String,
    port: Int,
    private val token: () -> String,
    private val protocol: ListeningStatsProtocol,
    connectionDeadlineMs: Long = 30_000
) : NanoHTTPD(host, port) {
    private val requests = Job()
    private val deadlines = ScheduledThreadPoolExecutor(1) { Thread(it, "mcp-deadline").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }

    init {
        setAsyncRunner(object : DefaultAsyncRunner() {
            private val permits = Semaphore(4)
            private val pending = ConcurrentHashMap<ClientHandler, Future<*>>()
            override fun exec(handler: ClientHandler) {
                if (!permits.tryAcquire()) return handler.close()
                // 读超时只限制单次读取，未认证的慢速连接否则可以一直占着许可
                pending[handler] = deadlines.schedule(Runnable { handler.close() }, connectionDeadlineMs, TimeUnit.MILLISECONDS)
                super.exec(handler)
            }

            override fun closed(handler: ClientHandler) {
                super.closed(handler)
                pending.remove(handler)?.cancel(false)
                permits.release()
            }
        })
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != "/mcp") return empty(Status.NOT_FOUND)
        val headers = session.headers
        val origin = headers["origin"]
        if (origin != null && origin != "http://$hostname:$listeningPort") return empty(Status.FORBIDDEN)
        val auth = headers["authorization"].orEmpty()
        if (!MessageDigest.isEqual(auth.toByteArray(), ("Bearer " + token()).toByteArray())) {
            return empty(Status.UNAUTHORIZED).apply { addHeader("WWW-Authenticate", "Bearer") }
        }
        if (session.method != Method.POST) return empty(Status.METHOD_NOT_ALLOWED).apply { addHeader("Allow", "POST") }
        if (headers["content-type"]?.substringBefore(';')?.trim() != "application/json") return empty(Status.UNSUPPORTED_MEDIA_TYPE)
        val version = headers["mcp-protocol-version"]
        if (version != null && version !in supportedMcpVersions) return empty(Status.BAD_REQUEST)
        val size = headers["content-length"]?.toLongOrNull() ?: return empty(Status.LENGTH_REQUIRED)
        if (size !in 1..protocol.maxRequestBytes) return empty(Status.PAYLOAD_TOO_LARGE)
        val bytes = ByteArray(size.toInt())
        DataInputStream(session.inputStream).readFully(bytes)
        val body = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return empty(Status.BAD_REQUEST)
        }
        val result = runBlocking(requests) { protocol.reply(body) } ?: return empty(Status.ACCEPTED)
        return newFixedLengthResponse(Status.OK, "application/json", result.toString()).apply { closeConnection(true) }
    }

    private fun empty(status: Status): Response = newFixedLengthResponse(status, "text/plain", "").apply {
        closeConnection(true)
    }

    override fun stop() {
        requests.cancel()
        // 接收线程退出后才不会再有新连接登记时限
        super.stop()
        deadlines.shutdownNow()
    }
}
