@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.net

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.SOCK_STREAM
import platform.posix.addrinfo
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.memset
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6

/** 判断规则与 JDK 相同 */
abstract class InetAddress internal constructor(val address: ByteArray) {
    abstract val isLoopbackAddress: Boolean
    abstract val isAnyLocalAddress: Boolean
    abstract val isLinkLocalAddress: Boolean
    abstract val isSiteLocalAddress: Boolean
    abstract val isMulticastAddress: Boolean
    abstract val hostAddress: String

    protected fun byte(index: Int): Int = address[index].toInt() and 0xff

    override fun equals(other: Any?): Boolean = other is InetAddress && other.address.contentEquals(address)
    override fun hashCode(): Int = address.contentHashCode()
    override fun toString(): String = "/$hostAddress"

    companion object {
        fun getLoopbackAddress(): InetAddress = Inet4Address(byteArrayOf(127, 0, 0, 1))
        fun getByName(host: String): InetAddress = getAllByName(host).first()

        /** `::ffff:1.2.3.4` 这种写法就是 IPv4 */
        fun getByAddress(bytes: ByteArray): InetAddress = when {
            bytes.size == 4 -> Inet4Address(bytes)
            bytes.size != 16 -> throw UnknownHostException("addr is of illegal length")
            (0 until 10).all { bytes[it].toInt() == 0 } && bytes[10].toInt() == -1 && bytes[11].toInt() == -1 -> Inet4Address(bytes.copyOfRange(12, 16))
            else -> Inet6Address(bytes)
        }

        /** 字面地址就地解析，域名交给系统 */
        fun getAllByName(host: String): Array<InetAddress> {
            val name = host.removeSurrounding("[", "]")
            literalV4(name)?.let { return arrayOf(Inet4Address(it)) }
            literalV6(name.substringBefore('%'))?.let { return arrayOf(getByAddress(it)) }
            if (name.isEmpty() || ':' in name) throw UnknownHostException("$host: invalid address")
            return lookUp(name)
        }

        /** 一到四段都认，最后一段补满剩下的字节：`127.1` 就是 `127.0.0.1` */
        private fun literalV4(text: String): ByteArray? {
            val parts = text.split('.')
            if (parts.size > 4 || parts.any { it.isEmpty() || it.length > 10 || !it.all { char -> char in '0'..'9' } }) return null
            val values = parts.map(String::toLong)
            if (values.dropLast(1).any { it > 255 } || values.last() >= 1L shl (8 * (5 - parts.size))) return null
            return ByteArray(4) { index ->
                if (index < parts.size - 1) values[index].toByte() else (values.last() ushr (8 * (3 - index))).toByte()
            }
        }

        private fun literalV6(text: String): ByteArray? {
            if (':' !in text) return null
            val tail = text.substringAfterLast(':')
            val embedded = if ('.' in tail) literalV4(tail)?.takeIf { tail.count { char -> char == '.' } == 3 } ?: return null else null
            val body = if (embedded == null) text else text.removeSuffix(tail) + "0:0"
            val halves = body.split("::")
            if (halves.size > 2) return null
            fun groups(part: String): List<Int>? = if (part.isEmpty()) emptyList() else part.split(':').map {
                it.takeIf { group -> group.length in 1..4 }?.toIntOrNull(16)?.takeIf { value -> value >= 0 } ?: return null
            }
            val head = groups(halves[0]) ?: return null
            val rest = if (halves.size == 2) groups(halves[1]) ?: return null else emptyList()
            val missing = 8 - head.size - rest.size
            if (if (halves.size == 2) missing < 1 else missing != 0) return null
            val all = head + List(missing) { 0 } + rest
            return ByteArray(16) { (all[it / 2] ushr if (it % 2 == 0) 8 else 0).toByte() }.also { embedded?.copyInto(it, 12) }
        }

        private fun lookUp(name: String): Array<InetAddress> = memScoped {
            val hints = alloc<addrinfo>().apply {
                memset(ptr, 0, kotlinx.cinterop.sizeOf<addrinfo>().convert())
                ai_socktype = SOCK_STREAM
            }
            val found = alloc<CPointerVar<addrinfo>>()
            if (getaddrinfo(name, null, hints.ptr, found.ptr) != 0) throw UnknownHostException(name)
            try {
                generateSequence(found.value) { it.pointed.ai_next }.mapNotNull { node -> node.pointed.ai_addr?.let(::fromNative) }
                    .toList().ifEmpty { throw UnknownHostException(name) }.toTypedArray()
            } finally {
                freeaddrinfo(found.value)
            }
        }

        internal fun fromNative(address: CPointer<sockaddr>): InetAddress? = when (address.pointed.sa_family.toInt()) {
            AF_INET -> Inet4Address(address.reinterpret<sockaddr_in>().pointed.sin_addr.ptr.readBytes(4))
            AF_INET6 -> getByAddress(address.reinterpret<sockaddr_in6>().pointed.sin6_addr.ptr.readBytes(16))
            else -> null
        }
    }
}

class Inet4Address internal constructor(address: ByteArray) : InetAddress(address) {
    override val isLoopbackAddress: Boolean get() = byte(0) == 127
    override val isAnyLocalAddress: Boolean get() = address.all { it.toInt() == 0 }
    override val isLinkLocalAddress: Boolean get() = byte(0) == 169 && byte(1) == 254
    override val isSiteLocalAddress: Boolean get() = byte(0) == 10 || (byte(0) == 172 && byte(1) and 0xf0 == 16) || (byte(0) == 192 && byte(1) == 168)
    override val isMulticastAddress: Boolean get() = byte(0) and 0xf0 == 0xe0
    override val hostAddress: String get() = (0 until 4).joinToString(".") { byte(it).toString() }
}

class Inet6Address internal constructor(address: ByteArray) : InetAddress(address) {
    override val isLoopbackAddress: Boolean get() = address.dropLast(1).all { it.toInt() == 0 } && byte(15) == 1
    override val isAnyLocalAddress: Boolean get() = address.all { it.toInt() == 0 }
    override val isLinkLocalAddress: Boolean get() = byte(0) == 0xfe && byte(1) and 0xc0 == 0x80
    override val isSiteLocalAddress: Boolean get() = byte(0) == 0xfe && byte(1) and 0xc0 == 0xc0
    override val isMulticastAddress: Boolean get() = byte(0) == 0xff
    override val hostAddress: String get() = (0 until 8).joinToString(":") { ((byte(it * 2) shl 8) or byte(it * 2 + 1)).toString(16) }

    companion object {
        /** 指明要 IPv6 时原样留着，不换成 IPv4 */
        fun getByAddress(@Suppress("UNUSED_PARAMETER") host: String?, address: ByteArray, @Suppress("UNUSED_PARAMETER") scope: Int): Inet6Address = Inet6Address(address)
    }
}

class InetSocketAddress private constructor(private val name: String?, private val resolved: InetAddress?, val port: Int) {
    constructor(address: InetAddress, port: Int) : this(null, address, port)
    /** 监听本机的所有地址 */
    constructor(port: Int) : this(Inet4Address(ByteArray(4)), port)

    /** 还没解析的只有名字。核对局域网时宁可当场出错，也不能当成普通地址放行 */
    val address: InetAddress get() = checkNotNull(resolved) { "unresolved address: $name" }
    val hostString: String get() = name ?: address.hostAddress

    companion object {
        fun createUnresolved(host: String, port: Int): InetSocketAddress = InetSocketAddress(host, null, port)
    }
}

class Proxy(private val type: Type, private val address: InetSocketAddress?) {
    enum class Type { DIRECT, HTTP, SOCKS }

    fun type(): Type = type
    fun address(): InetSocketAddress = checkNotNull(address) { "no proxy" }

    companion object {
        val NO_PROXY = Proxy(Type.DIRECT, null)
    }
}
