@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package java.net

import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.IFF_LOOPBACK
import platform.posix.IFF_POINTOPOINT
import platform.posix.IFF_UP
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6

/** 一块网卡和它现在的地址 */
class NetworkInterface private constructor(val name: String, private val flags: Int, val inetAddresses: List<InetAddress>) {
    val isUp: Boolean get() = flags and IFF_UP != 0
    val isLoopback: Boolean get() = flags and IFF_LOOPBACK != 0
    val isPointToPoint: Boolean get() = flags and IFF_POINTOPOINT != 0

    companion object {
        fun getByInetAddress(address: InetAddress): NetworkInterface? = getNetworkInterfaces().firstOrNull { address in it.inetAddresses }

        fun getNetworkInterfaces(): List<NetworkInterface> = memScoped {
            val list = allocPointerTo<ifaddrs>()
            if (getifaddrs(list.ptr) != 0) throw socketFailure("getifaddrs")
            try {
                generateSequence(list.value) { it.pointed.ifa_next }.mapNotNull { entry ->
                    val address = entry.pointed.ifa_addr ?: return@mapNotNull null
                    val bytes = when (address.pointed.sa_family.toInt()) {
                        AF_INET -> address.reinterpret<sockaddr_in>().pointed.sin_addr.ptr.readBytes(4)
                        AF_INET6 -> address.reinterpret<sockaddr_in6>().pointed.sin6_addr.ptr.readBytes(16)
                        else -> return@mapNotNull null
                    }
                    Triple(entry.pointed.ifa_name!!.toKString(), entry.pointed.ifa_flags.toInt(), InetAddress.getByAddress(bytes))
                }.groupBy { it.first }.map { (name, entries) -> NetworkInterface(name, entries.first().second, entries.map { it.third }) }
            } finally {
                freeifaddrs(list.value)
            }
        }
    }
}
