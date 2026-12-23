@file:Suppress("PackageDirectoryMismatch")

package fi.iki.elonen

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.net.Listener
import java.net.Socket
import java.net.URLDecoder
import moe.ouom.neriplayer.kmp.jdk.Runnable
import moe.ouom.neriplayer.kmp.jdk.Thread
import moe.ouom.neriplayer.kmp.jdk.synchronized
import platform.darwin.dispatch_queue_create

private const val MAX_HEADER_BYTES = 8 * 1024
private const val COPY_BYTES = 64 * 1024

/** 名字和行为都照着 NanoHTTPD，只留媒体服务器和听歌数据服务用到的部分：一条连接答一个请求，正文由收的人自己读。[port] 为 0 时由系统挑一个 */
abstract class NanoHTTPD(val hostname: String?, private val port: Int) {
    constructor(port: Int) : this(null, port)

    enum class Method { GET, PUT, POST, DELETE, HEAD, OPTIONS, TRACE, CONNECT, PATCH }

    interface IHTTPSession {
        val method: Method
        val uri: String
        /** 名字一律小写 */
        val headers: Map<String, String>
        /** 从正文开头读起 */
        val inputStream: InputStream
    }

    interface AsyncRunner {
        fun exec(clientHandler: ClientHandler)
        fun closed(clientHandler: ClientHandler)
        fun closeAll()
    }

    /** 每条连接一条线程 */
    open class DefaultAsyncRunner : AsyncRunner {
        private val running = LinkedHashSet<ClientHandler>()

        override fun exec(clientHandler: ClientHandler) {
            synchronized(running) { running += clientHandler }
            Thread(clientHandler, "neri-http").start()
        }

        override fun closed(clientHandler: ClientHandler) { synchronized(running) { running -= clientHandler } }
        override fun closeAll() = synchronized(running) { running.toList() }.forEach { it.close() }
    }

    private var runner: AsyncRunner = DefaultAsyncRunner()
    private var listener: Listener? = null
    private var readTimeout = 0

    /** 停下之后返回 -1 */
    val listeningPort: Int get() = listener?.port ?: -1

    abstract fun serve(session: IHTTPSession): Response
    protected open fun useGzipWhenAccepted(r: Response): Boolean = false
    protected open fun createClientHandler(socket: Socket, inputStream: InputStream): ClientHandler = ClientHandler(inputStream, socket)
    fun setAsyncRunner(asyncRunner: AsyncRunner) { runner = asyncRunner }

    fun start(timeout: Int, @Suppress("UNUSED_PARAMETER") daemon: Boolean) {
        readTimeout = timeout
        listener = Listener(dispatch_queue_create("neri.http", null), ::accept, hostname, port) { }
    }

    private fun accept(peer: Int) {
        val socket = Socket(peer)
        socket.soTimeout = readTimeout
        runner.exec(createClientHandler(socket, socket.getInputStream()))
    }

    open fun stop() {
        listener?.close()
        listener = null
        runner.closeAll()
    }

    fun newFixedLengthResponse(status: Response.Status, mimeType: String, data: InputStream, totalBytes: Long): Response = Response(status, mimeType, data, totalBytes)
    fun newFixedLengthResponse(status: Response.Status, mimeType: String, text: String): Response =
        text.encodeToByteArray().let { Response(status, mimeType, ByteArrayInputStream(it), it.size.toLong()) }
    fun newFixedLengthResponse(text: String): Response = newFixedLengthResponse(Response.Status.OK, "text/html", text)
    fun newChunkedResponse(status: Response.Status, mimeType: String, data: InputStream): Response = Response(status, mimeType, data, -1)

    open inner class ClientHandler(private val input: InputStream, private val socket: Socket) : Runnable {
        fun close() = socket.close()

        override fun run() {
            try {
                val output = socket.getOutputStream()
                val session = try {
                    readRequest(input) ?: return
                } catch (_: IllegalArgumentException) {
                    return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, Response.Status.BAD_REQUEST.description).send(output, Method.GET)
                }
                serve(session).send(output, session.method)
            } catch (_: Exception) {
                // 对方断开、太久没说话，或者正文读到一半来源没了：都靠断开连接告诉对方
            } finally {
                close()
                runner.closed(this)
            }
        }
    }

    open class Response(private val status: Status, private val mimeType: String, private val data: InputStream, private val totalBytes: Long) {
        enum class Status(code: Int, text: String) {
            OK(200, "OK"), ACCEPTED(202, "Accepted"), PARTIAL_CONTENT(206, "Partial Content"), BAD_REQUEST(400, "Bad Request"),
            UNAUTHORIZED(401, "Unauthorized"), FORBIDDEN(403, "Forbidden"), NOT_FOUND(404, "Not Found"), METHOD_NOT_ALLOWED(405, "Method Not Allowed"),
            LENGTH_REQUIRED(411, "Length Required"), PAYLOAD_TOO_LARGE(413, "Payload Too Large"), UNSUPPORTED_MEDIA_TYPE(415, "Unsupported Media Type"),
            RANGE_NOT_SATISFIABLE(416, "Requested Range Not Satisfiable"),
            INTERNAL_ERROR(500, "Internal Server Error"), SERVICE_UNAVAILABLE(503, "Service Unavailable");

            val description: String = "$code $text"
        }

        private val headers = LinkedHashMap<String, String>()

        fun addHeader(name: String, value: String) { headers[name] = value }
        fun closeConnection(close: Boolean) = if (close) addHeader("Connection", "close") else Unit

        /** 返回正文实际要发多少 */
        protected open fun sendContentLengthHeaderIfNotAlreadyPresent(pw: PrintWriter, defaultSize: Long): Long {
            pw.print("Content-Length: $defaultSize\r\n")
            return defaultSize
        }

        internal fun send(output: OutputStream, method: Method) {
            try {
                val head = PrintWriter()
                head.print("HTTP/1.1 ${status.description}\r\nContent-Type: $mimeType\r\n")
                for ((name, value) in headers) head.print("$name: $value\r\n")
                val chunked = totalBytes < 0 && method != Method.HEAD
                val length = if (chunked) { head.print("Transfer-Encoding: chunked\r\n"); Long.MAX_VALUE } else sendContentLengthHeaderIfNotAlreadyPresent(head, totalBytes)
                head.print("\r\n")
                output.write(head.toString().encodeToByteArray())
                if (method == Method.HEAD) return
                copy(output, length, chunked)
            } finally {
                data.close()
            }
        }

        private fun copy(output: OutputStream, length: Long, chunked: Boolean) {
            val buffer = ByteArray(COPY_BYTES)
            var left = length
            while (left > 0) {
                val count = data.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count <= 0) break
                if (chunked) output.write("${count.toString(16)}\r\n".encodeToByteArray())
                output.write(buffer, 0, count)
                if (chunked) output.write("\r\n".encodeToByteArray())
                left -= count
            }
            if (chunked) output.write("0\r\n\r\n".encodeToByteArray())
        }
    }

    companion object {
        const val MIME_PLAINTEXT = "text/plain"

        /** 对方什么都没说就断开时为空；看不懂的请求抛 [IllegalArgumentException] */
        internal fun readRequest(input: InputStream): IHTTPSession? {
            val bytes = ByteArray(MAX_HEADER_BYTES)
            var size = 0
            while (true) {
                val count = input.read(bytes, size, bytes.size - size)
                if (count <= 0) return null
                size += count
                val end = headerEnd(bytes, size)
                // 正文的开头常常和请求头一起到
                if (end > 0) return parse(bytes.decodeToString(0, end), Following(ByteArrayInputStream(bytes, end, size - end), input))
                require(size < bytes.size) { "header is too large" }
            }
        }

        internal fun headerEnd(bytes: ByteArray, size: Int): Int {
            for (index in 3 until size) {
                if (bytes[index] == LF && bytes[index - 1] == CR && bytes[index - 2] == LF && bytes[index - 3] == CR) return index + 1
            }
            return 0
        }

        internal fun parse(text: String, body: InputStream = ByteArrayInputStream(ByteArray(0))): IHTTPSession {
            val lines = text.trimEnd().split("\r\n")
            val words = lines.first().split(' ').filter { it.isNotEmpty() }
            require(words.size >= 2) { "malformed request line" }
            val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val method = requireNotNull(Method.entries.firstOrNull { it.name == words[0] }) { "unknown method" }
            val uri = URLDecoder.decode(words[1].substringBefore('?').replace("+", "%2B"), "UTF-8")
            return object : IHTTPSession {
                override val method = method
                override val uri = uri
                override val headers = headers
                override val inputStream = body
            }
        }

        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()
    }
}

/** 先读完手里已有的，再接着从连接里读 */
private class Following(private val first: InputStream, private val rest: InputStream) : InputStream() {
    override fun read(): Int = first.read().let { if (it >= 0) it else rest.read() }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = first.read(bytes, offset, length).let { if (it > 0 || length == 0) it else rest.read(bytes, offset, length) }
}
