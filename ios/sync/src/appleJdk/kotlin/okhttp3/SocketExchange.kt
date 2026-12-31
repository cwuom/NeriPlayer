package okhttp3

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import moe.ouom.neriplayer.engine.network.SessionRoute
import moe.ouom.neriplayer.kmp.jdk.synchronized
import okio.Buffer
import okio.BufferedSource
import okio.GzipSource
import okio.Source
import okio.Timeout
import okio.buffer

private const val MAX_FOLLOW_UPS = 20
private const val MAX_LINE_CHARS = 256L * 1024
private const val MAX_HEADERS = 512
private const val USER_AGENT = "okhttp/5.5.1"

/** 一条连到服务器的字节通道。[open]、[read] 和 [write] 会堵住当前线程，[close] 可以从别的线程打断它们 */
interface Wire {
    fun open(connectMs: Long)

    /** 至少读到一个字节才返回，对面关闭时返回 false */
    fun read(target: Buffer): Boolean
    fun write(bytes: ByteArray)
    fun close()

    /** 连上之后才有。走代理时看不到真正的地址，这里只有名字 */
    val peer: InetSocketAddress

    /** 真正用上的代理，直接连上的是 [Proxy.NO_PROXY] */
    val proxy: Proxy get() = Proxy.NO_PROXY
    val handshake: Handshake?
}

fun interface WireFactory {
    /** [isDirect] 为真时无论如何都不走代理 */
    fun create(url: HttpUrl, dns: Dns, idleMs: Long, isDirect: Boolean): Wire
}

internal class PooledConnection(val key: String, val wire: Wire) : Connection {
    val source: BufferedSource = object : Source {
        private val received = Buffer()

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (received.size == 0L && !wire.read(received)) return -1
            return received.read(sink, byteCount)
        }

        override fun timeout(): Timeout = Timeout.NONE
        override fun close() = wire.close()
    }.buffer()

    var idleSince: TimeMark = TimeSource.Monotonic.markNow()

    override fun route(): Route = Route(wire.proxy, wire.peer)
    override fun handshake(): Handshake? = wire.handshake
}

/** 用完的连接留一会儿，连着发给同一台服务器的请求不必每次重新握手 */
class ConnectionPool(private val maxIdle: Int = 5, keepAlive: Long = 1L, unit: TimeUnit = TimeUnit.MINUTES) {
    private val keep = unit.toMillis(keepAlive).milliseconds
    private val idle = ArrayList<PooledConnection>()

    internal fun take(key: String): PooledConnection? {
        val (expired, found) = synchronized(this) {
            val old = idle.filter { it.idleSince.elapsedNow() > keep }
            idle.removeAll(old.toSet())
            old to idle.lastOrNull { it.key == key }?.also(idle::remove)
        }
        expired.forEach { it.wire.close() }
        return found
    }

    internal fun put(connection: PooledConnection) {
        connection.idleSince = TimeSource.Monotonic.markNow()
        val extra = synchronized(this) {
            idle += connection
            if (idle.size > maxIdle) idle.removeAt(0) else null
        }
        extra?.wire?.close()
    }
}

/**
 * 装了拦截器的请求走这里，次序与 OkHttp 相同：应用拦截器、跳转、补请求头、连接、网络拦截器、收发
 *
 * 网络拦截器执行时已经连上、还没有发出任何内容，可以先看清对面是谁再决定要不要继续。只支持 HTTP/1.1
 */
internal class SocketExchange(private val client: ClientSettings, private val call: Call) {
    fun run(request: Request): Response = InterceptorChain(client.interceptors, request, null, ::follow).proceed(request)

    private fun follow(first: Request): Response {
        var request = first
        repeat(MAX_FOLLOW_UPS + 1) {
            val response = send(request)
            request = (if (client.followsRedirects) redirect(request, response) else null) ?: return response
            response.close()
        }
        throw ProtocolException("Too many follow-up requests: ${MAX_FOLLOW_UPS + 1}")
    }

    private fun send(original: Request): Response {
        val builder = original.newBuilder()
        fun fill(name: String, value: String) { if (original.header(name) == null) builder.header(name, value) }
        original.body?.let { body ->
            body.contentType?.let { builder.header("Content-Type", it.toString()) }
            builder.header("Content-Length", body.bytes.size.toString()).removeHeader("Transfer-Encoding")
        }
        val url = original.url
        fill("Host", (if (':' in url.host) "[${url.host}]" else url.host) + if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}")
        fill("Connection", "Keep-Alive")
        // 自己加的压缩自己解开；调用方写明了要什么，就原样交还
        val unpacks = original.header("Accept-Encoding") == null && original.header("Range") == null
        if (unpacks) builder.header("Accept-Encoding", "gzip")
        client.cookies.loadForRequest(url).takeIf { it.isNotEmpty() }?.let { cookies ->
            builder.header("Cookie", cookies.joinToString("; ") { "${it.name}=${it.value}" })
        }
        fill("User-Agent", USER_AGENT)
        val response = try {
            connect(builder.build())
        } catch (error: IOException) {
            throw call.explain(error)
        }
        val packed = unpacks && response.header("Content-Encoding").equals("gzip", ignoreCase = true)
        val headers = if (packed) Headers(response.headers.pairs.filterNot { it.first.lowercase() in setOf("content-encoding", "content-length") }) else response.headers
        val body = if (packed) ResponseBody(GzipSource(response.body.source()).buffer(), -1L, headers["Content-Type"], response.body::close) else response.body
        return Response(original, response.code, response.message, headers, body)
    }

    /** 闲置的连接可能早被对面关掉。还没收到任何回答就断开时换一条新的再发一次 */
    private fun connect(request: Request): Response {
        val isDirect = client.isDirect || SessionRoute.bypassesSystemProxy
        val key = "${request.url.scheme}://${request.url.host}:${request.url.port} $isDirect ${SessionRoute.generation}"
        client.pool.take(key)?.let { reused ->
            call.attach(reused.wire::close)
            var answered = false
            try {
                return talk(reused, request) { answered = true }
            } catch (error: IOException) {
                if (answered || !client.retries || call.isCanceled() || !isDisconnect(error)) throw error
            }
        }
        val wire = client.wires.create(request.url, client.dns, client.idleMs, isDirect)
        call.attach(wire::close)
        try {
            wire.open(client.connectMs)
        } catch (error: IOException) {
            wire.close()
            throw error
        }
        return talk(PooledConnection(key, wire), request) {}
    }

    private fun talk(connection: PooledConnection, request: Request, onAnswer: () -> Unit): Response {
        var kept = false
        try {
            val response = InterceptorChain(client.networkInterceptors, request, connection) { sent -> transfer(connection, sent, onAnswer) }.proceed(request)
            kept = true
            return response
        } finally {
            if (!kept) connection.wire.close()
        }
    }

    private fun isDisconnect(error: IOException): Boolean = error is java.io.EOFException || error is java.net.ConnectException

    private fun transfer(connection: PooledConnection, request: Request, onAnswer: () -> Unit): Response {
        val url = request.url
        val head = buildString {
            append(request.method).append(' ').append(url.encodedPath)
            url.encodedQuery?.let { append('?').append(it) }
            append(" HTTP/1.1\r\n")
            request.headers.pairs.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
            append("\r\n")
        }
        connection.wire.write(head.encodeToByteArray() + (request.body?.bytes ?: ByteArray(0)))
        client.events.requestHeadersEnd(call, request)
        request.body?.let { client.events.requestBodyEnd(call, it.bytes.size.toLong()) }
        while (true) {
            val status = line(connection.source)
            onAnswer()
            val parts = status.split(' ', limit = 3)
            val code = parts.getOrNull(1)?.toIntOrNull()
            if (!parts[0].startsWith("HTTP/1.") || code == null || code !in 100..599) throw ProtocolException("Unexpected status line: ${status.take(80)}")
            val headers = headers(connection.source)
            if (code in 100..199) continue
            return Response(request, code, parts.getOrElse(2) { "" }, headers, body(connection, request, code, headers, keeps = parts[0] != "HTTP/1.0"))
        }
    }

    private fun line(source: BufferedSource): String = source.readUtf8LineStrict(MAX_LINE_CHARS)

    private fun headers(source: BufferedSource): Headers {
        val pairs = ArrayList<Pair<String, String>>()
        while (true) {
            val line = line(source)
            if (line.isEmpty()) return Headers(pairs)
            if (pairs.size >= MAX_HEADERS) throw ProtocolException("too many headers")
            pairs += line.substringBefore(':').trim() to line.substringAfter(':', "").trim()
        }
    }

    private fun body(connection: PooledConnection, request: Request, code: Int, headers: Headers, keeps: Boolean): ResponseBody {
        val reusable = keeps && !headers["Connection"].equals("close", ignoreCase = true) && !request.header("Connection").equals("close", ignoreCase = true)
        val length = headers["Content-Length"]?.toLongOrNull()?.takeIf { it >= 0 }
        val reader: BodyReader = when {
            request.method == "HEAD" || code == 204 || code == 304 -> FixedReader(0)
            headers["Transfer-Encoding"].equals("chunked", ignoreCase = true) -> ChunkedReader()
            length != null -> FixedReader(length)
            else -> OpenReader()
        }
        val body = BodySource(connection, reader, reusable && reader !is OpenReader)
        return ResponseBody(body.buffer(), length ?: -1L, headers["Content-Type"], body::close)
    }

    /** 读完时把连接还回去，中途放弃就断开 */
    private inner class BodySource(private val connection: PooledConnection, private val reader: BodyReader, private val reusable: Boolean) : Source {
        private var ended = false
        private var received = 0L

        init {
            if (reader is FixedReader && reader.isDone) end()
        }

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (ended || byteCount == 0L) return if (ended) -1 else 0
            val count = try {
                reader.read(connection.source, sink, byteCount)
            } catch (error: IOException) {
                close()
                throw call.explain(error)
            }
            if (count > 0) received += count
            if (reader.isDone) end()
            if (count < 0 && !reader.isDone) {
                close()
                throw java.io.EOFException("unexpected end of stream")
            }
            return count
        }

        private fun end() {
            if (ended) return
            ended = true
            client.events.responseBodyEnd(call, received)
            call.attach {}
            if (reusable) client.pool.put(connection) else connection.wire.close()
        }

        override fun timeout(): Timeout = Timeout.NONE

        override fun close() {
            if (ended) return
            ended = true
            client.events.responseBodyEnd(call, received)
            connection.wire.close()
        }
    }

    private interface BodyReader {
        val isDone: Boolean
        fun read(source: BufferedSource, sink: Buffer, limit: Long): Long
    }

    private class FixedReader(private var left: Long) : BodyReader {
        override val isDone: Boolean get() = left == 0L
        override fun read(source: BufferedSource, sink: Buffer, limit: Long): Long {
            val count = source.read(sink, minOf(limit, left))
            if (count < 0) throw java.io.EOFException("unexpected end of stream")
            left -= count
            return count
        }
    }

    private class OpenReader : BodyReader {
        override var isDone = false
        override fun read(source: BufferedSource, sink: Buffer, limit: Long): Long = source.read(sink, limit).also { isDone = it < 0 }
    }

    private class ChunkedReader : BodyReader {
        private var left = 0L
        private var started = false
        override var isDone = false

        override fun read(source: BufferedSource, sink: Buffer, limit: Long): Long {
            if (left == 0L) {
                if (started) source.readUtf8LineStrict(MAX_LINE_CHARS)
                started = true
                val size = source.readUtf8LineStrict(MAX_LINE_CHARS)
                left = size.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw ProtocolException("invalid chunk size: ${size.take(40)}")
                if (left == 0L) {
                    while (source.readUtf8LineStrict(MAX_LINE_CHARS).isNotEmpty()) Unit
                    isDone = true
                    return -1
                }
            }
            val count = source.read(sink, minOf(limit, left))
            if (count < 0) throw java.io.EOFException("unexpected end of stream")
            left -= count
            return count
        }
    }
}
