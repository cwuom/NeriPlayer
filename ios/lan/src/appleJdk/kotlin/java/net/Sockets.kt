@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.net

import java.io.InputStream
import java.io.OutputStream
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import moe.ouom.neriplayer.kmp.jdk.synchronized
import platform.darwin.DISPATCH_SOURCE_TYPE_READ
import platform.darwin.dispatch_queue_t
import platform.darwin.dispatch_resume
import platform.darwin.dispatch_source_cancel
import platform.darwin.dispatch_source_create
import platform.darwin.dispatch_source_set_cancel_handler
import platform.darwin.dispatch_source_set_event_handler
import platform.posix.AF_INET6
import platform.posix.EAGAIN
import platform.posix.ECONNABORTED
import platform.posix.EINTR
import platform.posix.EMFILE
import platform.posix.ENFILE
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.IPPROTO_IPV6
import platform.posix.IPPROTO_TCP
import platform.posix.IPV6_V6ONLY
import platform.posix.MSG_DONTWAIT
import platform.posix.O_NONBLOCK
import platform.posix.SHUT_RDWR
import platform.posix.SHUT_WR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_RCVTIMEO
import platform.posix.TCP_NODELAY
import platform.posix.accept
import platform.posix.bind
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.memset
import platform.posix.setsockopt
import platform.posix.sockaddr_in6
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.strerror
import platform.posix.timeval

class InetSocketAddress(val port: Int)

internal fun socketFailure(action: String): SocketException = SocketException("$action: ${strerror(errno)?.toKString() ?: errno}")

/** 一条已经接通的连接，读写都会阻塞。别的线程随时可以 [close]，正在读写的那边会立刻报错返回 */
class Socket internal constructor(private val fd: Int) {
    private var users = 0
    private var closed = false

    init { setOption(fd, SOL_SOCKET, SO_NOSIGPIPE); setOption(fd, IPPROTO_TCP, TCP_NODELAY) }

    /** 编号只有在没人用的时候才还给系统，不然可能读到别的连接 */
    private inline fun <T> using(block: () -> T): T {
        synchronized(this) {
            if (closed) throw SocketException("Socket closed")
            users++
        }
        try {
            return block()
        } finally {
            synchronized(this) { if (--users == 0 && closed) platform.posix.close(fd) }
        }
    }

    fun setSoTimeout(milliseconds: Int) = using {
        memScoped {
            val limit = alloc<timeval>().apply { tv_sec = (milliseconds / 1000).convert(); tv_usec = (milliseconds % 1000 * 1000).convert() }
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, limit.ptr, sizeOf<timeval>().convert())
        }
        Unit
    }

    private fun receive(bytes: ByteArray, offset: Int, length: Int, flags: Int = 0): Int = using {
        if (length == 0) return 0
        bytes.usePinned { pinned ->
            while (true) {
                val count = platform.posix.recv(fd, pinned.addressOf(offset), length.convert(), flags)
                if (count >= 0) return if (count == 0L) -1 else count.toInt()
                if (errno == EAGAIN) throw SocketTimeoutException("Read timed out")
                if (errno != EINTR) throw socketFailure("read")
            }
            @Suppress("UNREACHABLE_CODE") -1
        }
    }

    private fun transmit(bytes: ByteArray, offset: Int, length: Int) = using {
        var done = 0
        if (length > 0) bytes.usePinned { pinned ->
            while (done < length) {
                val count = platform.posix.send(fd, pinned.addressOf(offset + done), (length - done).convert(), 0)
                if (count >= 0) done += count.toInt() else if (errno != EINTR) throw socketFailure("write")
            }
        }
    }

    fun getInputStream(): InputStream = object : InputStream() {
        private val single = ByteArray(1)
        override fun read(): Int = if (receive(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = receive(bytes, offset, length)
        override fun close() = this@Socket.close()
    }

    fun getOutputStream(): OutputStream = object : OutputStream() {
        override fun write(value: Int) = transmit(byteArrayOf(value.toByte()), 0, 1)
        override fun write(bytes: ByteArray, offset: Int, length: Int) = transmit(bytes, offset, length)
        override fun close() = this@Socket.close()
    }

    fun shutdownOutput() = using { platform.posix.shutdown(fd, SHUT_WR); Unit }

    fun close() {
        // 对方发来的东西没读完就关，系统会直接掐断连接，已经写出去的回答也跟着丢
        runCatching { val rest = ByteArray(4096); while (receive(rest, 0, rest.size, MSG_DONTWAIT) > 0) Unit }
        synchronized(this) {
            if (closed) return
            closed = true
            platform.posix.shutdown(fd, SHUT_RDWR)
            if (users == 0) platform.posix.close(fd)
        }
    }
}

internal fun setOption(fd: Int, level: Int, name: Int, value: Int = 1) = memScoped {
    val setting = alloc<IntVar>().also { it.value = value }
    setsockopt(fd, level, name, setting.ptr, sizeOf<IntVar>().convert())
}

internal fun setBlocking(fd: Int, blocks: Boolean) {
    val flags = fcntl(fd, F_GETFL)
    fcntl(fd, F_SETFL, if (blocks) flags and O_NONBLOCK.inv() else flags or O_NONBLOCK)
}

/** 在系统给的一个没人用的端口上等人连进来，IPv4 和 IPv6 都收。[accepted] 在 [queue] 上收到连接编号，之后归它管 */
internal class Listener(queue: dispatch_queue_t, private val accepted: (Int) -> Unit, private val failed: (SocketException) -> Unit) {
    private val fd = listening()
    val port: Int = portOf(fd)
    private val source = dispatch_source_create(DISPATCH_SOURCE_TYPE_READ, fd.convert(), 0u, queue)

    init {
        dispatch_source_set_event_handler(source) { acceptAll() }
        dispatch_source_set_cancel_handler(source) { platform.posix.close(fd) }
        dispatch_resume(source)
    }

    private fun acceptAll() {
        while (true) {
            val peer = accept(fd, null, null)
            if (peer >= 0) {
                // 接进来的连接会继承“不等待”，不改回来的话对方慢一点就被当成断了
                setBlocking(peer, true)
                accepted(peer)
                continue
            }
            when (errno) {
                EINTR, ECONNABORTED -> continue
                // 连接太多时歇着等下一次
                EAGAIN, EMFILE, ENFILE -> return
                // 多半是应用被挂起过，监听已经作废
                else -> { val error = socketFailure("accept"); close(); return failed(error) }
            }
        }
    }

    fun close() = dispatch_source_cancel(source)

    private companion object {
        fun listening(): Int {
            val fd = socket(AF_INET6, SOCK_STREAM, 0)
            if (fd < 0) throw socketFailure("socket")
            setOption(fd, IPPROTO_IPV6, IPV6_V6ONLY, 0)
            setBlocking(fd, false)
            memScoped {
                val address = alloc<sockaddr_in6>().apply {
                    memset(ptr, 0, sizeOf<sockaddr_in6>().convert())
                    sin6_len = sizeOf<sockaddr_in6>().convert()
                    sin6_family = AF_INET6.convert()
                }
                if (bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in6>().convert()) == 0 && listen(fd, 32) == 0) return fd
            }
            throw socketFailure("listen").also { platform.posix.close(fd) }
        }

        fun portOf(fd: Int): Int = memScoped {
            val address = alloc<sockaddr_in6>()
            getsockname(fd, address.ptr.reinterpret(), alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in6>().convert() }.ptr)
            (address.sin6_port.toInt() and 0xff shl 8) or (address.sin6_port.toInt() shr 8)
        }
    }
}
