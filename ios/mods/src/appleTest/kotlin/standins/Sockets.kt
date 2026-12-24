@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch", "FunctionName")

package java.net

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_REUSEADDR
import platform.posix.bind
import platform.posix.connect
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.memset
import platform.posix.setsockopt
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar

/* 测试里当客户端用的连接，和只占着端口、不接人的监听 */

private fun at(address: InetAddress, port: Int, use: (CPointer<sockaddr>) -> Int): Int = memScoped {
    val target = alloc<sockaddr_in>()
    memset(target.ptr, 0, sizeOf<sockaddr_in>().convert())
    target.sin_len = sizeOf<sockaddr_in>().convert()
    target.sin_family = AF_INET.convert()
    target.sin_port = (port shl 8 or (port shr 8) and 0xffff).toUShort()
    val bytes = target.sin_addr.ptr.reinterpret<kotlinx.cinterop.ByteVar>()
    address.address.forEachIndexed { index, byte -> bytes[index] = byte }
    use(target.ptr.reinterpret())
}

fun Socket(address: InetAddress, port: Int): Socket {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    if (at(address, port) { connect(fd, it, sizeOf<sockaddr_in>().convert()) } != 0) {
        platform.posix.close(fd)
        throw ConnectException("Connection refused")
    }
    return Socket(fd)
}

fun Socket(host: String, port: Int): Socket = Socket(InetAddress.getByName(host), port)

class ServerSocket(port: Int, @Suppress("UNUSED_PARAMETER") backlog: Int, address: InetAddress) : java.io.Closeable {
    constructor(port: Int) : this(port, 0, InetAddress.getByAddress(ByteArray(4)))

    private val fd = socket(AF_INET, SOCK_STREAM, 0)

    init {
        memScoped { setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, alloc<IntVar>().apply { value = 1 }.ptr, sizeOf<IntVar>().convert()) }
        if (at(address, port) { bind(fd, it, sizeOf<sockaddr_in>().convert()) } != 0 || listen(fd, 8) != 0) {
            platform.posix.close(fd)
            throw BindException("port $port is in use")
        }
    }

    val localPort: Int get() = memScoped {
        val address = alloc<sockaddr_in>()
        getsockname(fd, address.ptr.reinterpret(), alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }.ptr)
        (address.sin_port.toInt() and 0xff shl 8) or (address.sin_port.toInt() shr 8)
    }

    override fun close() { platform.posix.close(fd) }
}
