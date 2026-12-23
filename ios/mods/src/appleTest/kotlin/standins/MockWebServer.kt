@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package mockwebserver3

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.tls.PretendCertificate
import okhttp3.tls.PretendSocketFactory
import okio.Buffer
import okio.ByteString
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.posix.AF_INET
import platform.posix.SHUT_RDWR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.accept
import platform.posix.bind
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar

class RecordedRequest(val method: String, val url: HttpUrl, val headers: Headers, val body: ByteString?)

class MockResponse private constructor(
    val code: Int, val headers: List<Pair<String, String>>, val body: Buffer, val delayMs: Long, val chunk: Long,
    /** 每隔多久给多少字节，为空就一次给完 */
    val pace: Pair<Long, Long>?
) {
    constructor(code: Int = 200, body: String = "") : this(code, emptyList(), Buffer().writeUtf8(body), 0, 0, null)

    class Builder {
        private var code = 200
        private val headers = ArrayList<Pair<String, String>>()
        private var body = Buffer()
        private var delayMs = 0L
        private var chunk = 0L
        private var pace: Pair<Long, Long>? = null

        fun code(code: Int): Builder = apply { this.code = code }
        fun addHeader(name: String, value: String): Builder = apply { headers += name to value }
        fun body(text: String): Builder = body(Buffer().writeUtf8(text))
        fun body(content: Buffer): Builder = apply { body = content }
        fun chunkedBody(text: String, maxChunkSize: Int): Builder = body(text).apply { chunk = maxChunkSize.toLong() }
        fun headersDelay(amount: Long, unit: TimeUnit): Builder = apply { delayMs = unit.toMillis(amount) }
        fun throttleBody(bytes: Long, period: Long, unit: TimeUnit): Builder = apply { pace = unit.toMillis(period) to bytes }
        fun build(): MockResponse = MockResponse(code, headers.toList(), body, delayMs, chunk, pace)
    }
}

abstract class Dispatcher {
    abstract fun dispatch(request: RecordedRequest): MockResponse
}

/** 只听本机的小服务器，用法与 okhttp 的 MockWebServer 相同 */
class MockWebServer : AutoCloseable {
    private val condition = NSCondition()
    private val requests = ArrayDeque<RecordedRequest>()
    private val answers = ArrayDeque<MockResponse>()
    private val peers = HashSet<Int>()
    private val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(64))
    private var listener = -1
    private var certificate: PretendCertificate? = null
    private var closed = false

    var port = 0
        private set
    var requestCount = 0
        private set

    /** 有多少次以加密的方式找上门来 */
    var greetings = 0
        private set
    var protocols: List<Protocol> = emptyList()

    var dispatcher: Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            await(30_000) { answers.isNotEmpty() || closed }
            return locked { answers.removeFirstOrNull() } ?: MockResponse(code = 503)
        }
    }

    fun useHttps(factory: PretendSocketFactory) { certificate = factory.certificate }
    fun url(path: String): HttpUrl = "${if (certificate == null) "http" else "https"}://localhost:$port$path".toHttpUrl()
    fun enqueue(response: MockResponse) { locked { answers.addLast(response) } }

    fun takeRequest(): RecordedRequest {
        check(await(10_000) { requests.isNotEmpty() }) { "no request arrived" }
        return locked { requests.removeFirst() }
    }

    private fun <T> locked(block: () -> T): T {
        condition.lock()
        try {
            return block().also { condition.broadcast() }
        } finally {
            condition.unlock()
        }
    }

    private fun await(limitMs: Long, done: () -> Boolean): Boolean {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(limitMs / 1000.0)
        condition.lock()
        try {
            while (!done()) if (!condition.waitUntilDate(deadline)) return done()
            return true
        } finally {
            condition.unlock()
        }
    }

    fun start() {
        if (listener >= 0) return
        listener = socket(AF_INET, SOCK_STREAM, 0)
        memScoped {
            val address = alloc<sockaddr_in>().apply {
                sin_family = AF_INET.convert()
                sin_port = 0u
                sin_addr.s_addr = 0x0100007Fu
            }
            check(bind(listener, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0 && listen(listener, 64) == 0)
            val size = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
            getsockname(listener, address.ptr.reinterpret(), size.ptr)
            port = (address.sin_port.toInt() and 0xff shl 8) or (address.sin_port.toInt() shr 8)
        }
        certificate?.let { certificates[port] = it }
        val open = listener
        workers.launch {
            while (true) {
                val peer = accept(open, null, null)
                if (peer < 0) break
                locked { if (closed) shutdown(peer, SHUT_RDWR) else peers += peer }
                workers.launch { serve(peer) }
            }
        }
    }

    private fun serve(peer: Int) {
        memScoped {
            val on = alloc<IntVar>().apply { value = 1 }
            setsockopt(peer, SOL_SOCKET, SO_NOSIGPIPE, on.ptr, sizeOf<IntVar>().convert())
        }
        try {
            val input = Buffer()
            while (true) {
                val request = read(peer, input) ?: break
                locked {
                    requestCount++
                    requests.addLast(request)
                }
                val response = dispatcher.dispatch(request)
                if (response.delayMs > 0) await(response.delayMs) { closed }
                if (!write(peer, response, request.method == "HEAD")) break
            }
        } finally {
            locked { peers -= peer }
            platform.posix.close(peer)
        }
    }

    private fun more(peer: Int, input: Buffer): Boolean {
        val chunk = ByteArray(64 * 1024)
        val count = chunk.usePinned { platform.posix.read(peer, it.addressOf(0), chunk.size.convert()) }.toInt()
        if (count <= 0) return false
        input.write(chunk, 0, count)
        return true
    }

    private fun read(peer: Int, input: Buffer): RecordedRequest? {
        val end = "\r\n\r\n".let { okio.ByteString.Companion.run { it.encodeUtf8() } }
        while (input.indexOf(end) < 0) {
            if (!more(peer, input)) return null
            if (input[0] == TLS_HANDSHAKE) return null.also { locked { greetings++ }; reply(peer, HANDSHAKE_FAILURE) }
        }
        val lines = input.readUtf8(input.indexOf(end)).split("\r\n")
        input.skip(4)
        val first = lines.first().split(' ')
        if (first.size != 3 || !first[2].startsWith("HTTP/1.")) return null
        val headers = Headers.headersOf(*lines.drop(1).flatMap { listOf(it.substringBefore(':').trim(), it.substringAfter(':').trim()) }.toTypedArray())
        val length = headers["Content-Length"]?.toLong()
        while (input.size < (length ?: 0)) if (!more(peer, input)) return null
        // CONNECT 后面跟的是要去的地方，不是路径
        val path = first[1].takeIf { first[0] != "CONNECT" }.orEmpty()
        return RecordedRequest(first[0], "http://${headers["Host"]}$path".toHttpUrl(), headers, length?.let(input::readByteString))
    }

    private fun write(peer: Int, response: MockResponse, isHead: Boolean): Boolean {
        val out = Buffer().writeUtf8("HTTP/1.1 ${response.code} ${if (response.code == 200) "OK" else "Mock"}\r\n")
        response.headers.forEach { (name, value) -> out.writeUtf8("$name: $value\r\n") }
        if (response.chunk > 0) {
            out.writeUtf8("Transfer-Encoding: chunked\r\n\r\n")
            val body = response.body.copy()
            while (!body.exhausted()) {
                val size = minOf(body.size, response.chunk)
                out.writeUtf8("${size.toString(16)}\r\n").write(body, size)
                out.writeUtf8("\r\n")
            }
            out.writeUtf8("0\r\n\r\n")
        } else {
            out.writeUtf8("Content-Length: ${response.body.size}\r\n\r\n")
            if (!isHead && response.pace == null) out.writeAll(response.body.copy())
        }
        if (!reply(peer, out.readByteArray())) return false
        val (periodMs, bytes) = response.pace ?: return true
        val rest = response.body.copy()
        while (!isHead && !rest.exhausted()) {
            await(periodMs) { closed }
            if (!reply(peer, rest.readByteArray(minOf(bytes, rest.size)))) return false
        }
        return true
    }

    private fun reply(peer: Int, bytes: ByteArray): Boolean {
        var done = 0
        while (done < bytes.size) {
            val count = bytes.usePinned { platform.posix.write(peer, it.addressOf(done), (bytes.size - done).convert()) }.toInt()
            if (count <= 0) return false
            done += count
        }
        return true
    }

    override fun close() {
        certificates.remove(port)
        locked {
            closed = true
            peers.forEach { shutdown(it, SHUT_RDWR) }
        }
        if (listener >= 0) {
            shutdown(listener, SHUT_RDWR)
            platform.posix.close(listener)
        }
    }

    companion object {
        /** 证书是假扮的，系统真正的 TLS 找上门时照协议回绝，对方才不会一直等 */
        private const val TLS_HANDSHAKE: Byte = 0x16
        private val HANDSHAKE_FAILURE = byteArrayOf(0x15, 3, 3, 0, 2, 2, 40)
        private val certificates = ConcurrentHashMap<Int, PretendCertificate>()
        fun certificateAt(port: Int): PretendCertificate? = certificates[port]
    }
}
