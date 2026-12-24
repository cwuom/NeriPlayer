@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.Socket
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.connect
import platform.posix.sockaddr_in
import platform.posix.socket

/**
 * 不经过系统的网络栈，直接在套接字上问一次本机。
 *
 * 系统收到带 Retry-After 的 503 会自己等一会儿再试，对方突然断开时最后收到的几十 KB 也可能不交出来，测服务器时就看不到原样了
 */
object SocketTransport : Interceptor {
    private val sent = listOf("Authorization", "Range", "If-Range", "Accept-Encoding")

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val socket = open(request.url.port)
        val input = socket.getInputStream()
        try {
            socket.getOutputStream().write(head(request).encodeToByteArray())
            val lines = readHead(input).split("\r\n").filter { it.isNotEmpty() }
            val headers = lines.drop(1).associate { it.substringBefore(':') to it.substringAfter(':').trim() }
            val length = headers["Content-Length"]?.toLong()?.takeIf { request.method != "HEAD" }
            val body = Body(socket, input, isChunked = headers["Transfer-Encoding"] == "chunked", left = length ?: if (request.method == "HEAD") 0 else Long.MAX_VALUE)
            val reply = Response.Builder().request(request).code(lines.first().split(' ')[1].toInt()).body(body.buffer().asResponseBody(contentLength = length ?: -1))
            headers.forEach { (name, value) -> reply.header(name, value) }
            return reply.build()
        } catch (error: Throwable) {
            socket.close()
            throw error
        }
    }

    private fun head(request: Request) = buildString {
        append("${request.method} ${request.url.encodedPath} HTTP/1.1\r\nHost: 127.0.0.1\r\n")
        for (name in sent) request.header(name)?.let { append("$name: $it\r\n") }
        append("\r\n")
    }

    private fun readHead(input: InputStream): String = buildString {
        while (!endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0) throw IOException("unexpected end of stream")
            append(next.toChar())
        }
    }

    private class Body(private val socket: Socket, private val input: InputStream, private val isChunked: Boolean, private var left: Long) : Source {
        private val scratch = ByteArray(8192)
        private var chunk = 0L

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (left == 0L || isChunked && chunk == 0L && !nextChunk()) return -1
            val limit = minOf(byteCount, scratch.size.toLong(), if (isChunked) chunk else left).toInt()
            val count = input.read(scratch, 0, limit)
            if (count < 0) { if (left == Long.MAX_VALUE && !isChunked) return -1; throw IOException("unexpected end of stream") }
            sink.write(scratch, 0, count)
            if (isChunked) { chunk -= count; if (chunk == 0L) readLine() } else if (left != Long.MAX_VALUE) left -= count
            return count.toLong()
        }

        private fun nextChunk(): Boolean {
            chunk = readLine().trim().toLong(16)
            if (chunk == 0L) left = 0
            return chunk > 0
        }

        private fun readLine(): String = buildString {
            while (!endsWith("\n")) {
                val next = input.read()
                if (next < 0) throw IOException("unexpected end of stream")
                append(next.toChar())
            }
        }

        override fun timeout(): Timeout = Timeout.NONE
        override fun close() = socket.close()
    }

    fun open(port: Int): Socket = Socket(dial(port))

    /** 只要一条裸连接 */
    fun dial(port: Int): Int {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        val connected = memScoped {
            val address = alloc<sockaddr_in>().apply {
                sin_len = sizeOf<sockaddr_in>().convert()
                sin_family = AF_INET.convert()
                sin_port = ((port and 0xff shl 8) or (port shr 8)).convert()
                sin_addr.s_addr = 0x0100007Fu
            }
            connect(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0
        }
        if (connected) return fd
        val reason = platform.posix.errno
        platform.posix.close(fd)
        throw ConnectException("cannot connect to port $port: error $reason")
    }
}
