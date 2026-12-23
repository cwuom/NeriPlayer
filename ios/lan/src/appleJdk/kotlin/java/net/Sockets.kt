@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.net

import java.io.InputStream
import java.io.OutputStream
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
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
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.EADDRINUSE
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
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.TCP_NODELAY
import platform.posix.accept
import platform.posix.bind
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.getpeername
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.memset
import platform.posix.setsockopt
import platform.posix.signal
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6
import platform.posix.sockaddr_storage
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.strerror
import platform.posix.timeval
import platform.posix.usleep

private const val PORT_TRIES = 25
private const val PORT_RETRY_US = 20_000u

/** 还没来得及接的连接最多排多少个，再多的系统会直接回绝 */
private const val WAITING_PEERS = 128

internal fun socketFailure(action: String): SocketException = SocketException("$action: ${strerror(errno)?.toKString() ?: errno}")

/** 端口已经有人用着 */
class BindException(message: String) : SocketException(message)

/** 一条已经接通的连接，读写都会阻塞。别的线程随时可以 [close]，正在读写的那边会立刻报错返回。[fd] 从此归它管 */
class Socket(private val fd: Int) : java.io.Closeable {
    private var users = 0
    private var closed = false

    /** 对方的地址，接通那一刻就记下。对方已经走了的话为空 */
    val inetAddress: InetAddress? = addressOf { address, size -> getpeername(fd, address, size) }

    /** 对方是从本机的哪个地址连进来的 */
    val localAddress: InetAddress = addressOf { address, size -> getsockname(fd, address, size) } ?: InetAddress.getByAddress(ByteArray(4))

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

    /** 读的时候最多等多少毫秒，0 是一直等 */
    var soTimeout: Int = 0
        set(value) = using {
            field = value
            memScoped {
                val limit = alloc<timeval>().apply { tv_sec = (value / 1000).convert(); tv_usec = (value % 1000 * 1000).convert() }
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

    override fun close() {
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

private fun addressOf(ask: (CPointer<sockaddr>, CPointer<socklen_tVar>) -> Int): InetAddress? = memScoped {
    val storage = alloc<sockaddr_storage>()
    val size = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_storage>().convert() }
    if (ask(storage.ptr.reinterpret(), size.ptr) != 0) return null
    when (storage.ss_family.toInt()) {
        AF_INET -> InetAddress.getByAddress(storage.reinterpret<sockaddr_in>().sin_addr.ptr.readBytes(4))
        AF_INET6 -> InetAddress.getByAddress(storage.reinterpret<sockaddr_in6>().sin6_addr.ptr.readBytes(16))
        else -> null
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

/** 等人连进来，IPv4 和 IPv6 都收。[host] 是一个 IPv4 地址，不写就在全部网卡上等；[wanted] 为 0 时由系统给一个没人用的端口。[accepted] 在 [queue] 上收到连接编号，之后归它管 */
internal class Listener(
    queue: dispatch_queue_t, private val accepted: (Int) -> Unit, host: String? = null, wanted: Int = 0, private val failed: (SocketException) -> Unit
) {
    private val fd = listening(host, wanted)
    val port: Int = portOf(fd)
    private val source = dispatch_source_create(DISPATCH_SOURCE_TYPE_READ, fd.convert(), 0u, queue)
    private var isClosed = false

    init {
        dispatch_source_set_event_handler(source) { acceptAll() }
        dispatch_source_set_cancel_handler(source) { platform.posix.close(fd) }
        dispatch_resume(source)
    }

    /** 应用被挂起以后，系统会收走端口，却可能一直说“有人来了”。一秒里白跑太多次就当作已经失效，不能一直空转 */
    private val calls = EmptyCalls()

    private fun acceptAll() {
        var hasMet = false
        while (true) {
            val peer = accept(fd, null, null)
            if (peer >= 0) {
                hasMet = true
                // 接进来的连接会继承“不等待”，不改回来的话对方慢一点就被当成断了
                setBlocking(peer, true)
                if (!hand(peer)) return
                continue
            }
            when (errno) {
                EINTR -> continue
                ECONNABORTED -> { hasMet = true; continue }
                // 连接太多时歇着等下一次
                EAGAIN, EMFILE, ENFILE -> {
                    if (hasMet || !calls.areTooMany()) return
                    close()
                    return failed(SocketException("accept: the port is gone"))
                }
                // 多半是应用被挂起过，监听已经作废
                else -> { val error = socketFailure("accept"); close(); return failed(error) }
            }
        }
    }

    /** 交出去的途中不能关。返回还接不接下一个 */
    private fun hand(peer: Int): Boolean = synchronized(this) {
        if (isClosed) platform.posix.close(peer) else accepted(peer)
        !isClosed
    }

    /** 返回以后一个连接都不会再交出去，正在交的那个会先等它交完，接手的人才能放心收拾。锁可以重入，在交出去的途中自己关也行 */
    fun close() {
        synchronized(this) { isClosed = true }
        dispatch_source_cancel(source)
    }

    private companion object {
        // 对方在我们接手之前就掐断的连接，关不掉“写不出去就结束进程”那个选项，只能整个进程都不理这个信号
        init { signal(SIGPIPE, SIG_IGN) }

        /** 双栈的端口上，IPv4 地址写成 ::ffff:a.b.c.d */
        fun mapped(host: String): ByteArray {
            val parts = host.split('.').map { it.toIntOrNull()?.takeIf { part -> part in 0..255 } ?: throw SocketException("bad address") }
            if (parts.size != 4) throw SocketException("bad address")
            return ByteArray(16) { if (it < 10) 0 else if (it < 12) -1 else parts[it - 12].toByte() }
        }

        fun listening(host: String?, port: Int): Int {
            val octets = host?.let(::mapped)
            val fd = socket(AF_INET6, SOCK_STREAM, 0)
            if (fd < 0) throw socketFailure("socket")
            setOption(fd, IPPROTO_IPV6, IPV6_V6ONLY, 0)
            setBlocking(fd, false)
            // 刚停下又在同一个端口上开，不用等旧连接过期
            if (port != 0) setOption(fd, SOL_SOCKET, SO_REUSEADDR)
            memScoped {
                val address = alloc<sockaddr_in6>().apply {
                    memset(ptr, 0, sizeOf<sockaddr_in6>().convert())
                    sin6_len = sizeOf<sockaddr_in6>().convert()
                    sin6_family = AF_INET6.convert()
                    sin6_port = (port shl 8 or (port shr 8) and 0xffff).toUShort()
                    octets?.forEachIndexed { index, octet -> sin6_addr.__u6_addr.__u6_addr8[index] = octet.toUByte() }
                }
                repeat(PORT_TRIES) {
                    if (bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in6>().convert()) == 0 && listen(fd, WAITING_PEERS) == 0) return fd
                    // 刚停下的那个在别的队列上关，晚一点点才真的让出端口
                    if (port == 0 || errno != EADDRINUSE) throw socketFailure("listen").also { platform.posix.close(fd) }
                    usleep(PORT_RETRY_US)
                }
            }
            platform.posix.close(fd)
            throw BindException("port $port is in use")
        }

        fun portOf(fd: Int): Int = memScoped {
            val address = alloc<sockaddr_in6>()
            getsockname(fd, address.ptr.reinterpret(), alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in6>().convert() }.ptr)
            (address.sin6_port.toInt() and 0xff shl 8) or (address.sin6_port.toInt() shr 8)
        }
    }
}

/** 数一秒之内有多少次叫醒了却没有人。偶尔几次是对方在接手之前走掉了，很正常 */
internal class EmptyCalls(private val limit: Int = 5_000, private val nowMs: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() }) {
    private var since = 0L
    private var count = 0

    fun areTooMany(): Boolean {
        val now = nowMs()
        if (now - since !in 0 until 1_000) {
            since = now
            count = 0
        }
        return ++count > limit
    }
}
