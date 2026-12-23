@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.lanltw.session

import android.net.ConnectivityManager
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.IFF_UP
import platform.posix.NI_MAXHOST
import platform.posix.NI_NUMERICHOST
import platform.posix.getnameinfo

/** 别人在同一个 Wi-Fi 里连得到的地址，没有就返回空串 */
@Suppress("RedundantSuspendModifier")
suspend fun lanHostAddress(@Suppress("UNUSED_PARAMETER") connectivity: ConnectivityManager?): String =
    interfaceAddresses().filter { lanRank(it.first) != null }.minByOrNull { lanRank(it.first)!! }?.second.orEmpty()

/** Wi-Fi 和网线叫 en，自己开的热点叫 bridge；蜂窝、VPN 和隔空投送的地址别人都连不到 */
internal fun lanRank(name: String): Int? {
    val number = name.dropWhile(Char::isLetter).toIntOrNull() ?: return null
    return when (name.takeWhile(Char::isLetter)) { "en" -> number; "bridge" -> 1_000 + number; else -> null }
}

private fun interfaceAddresses(): List<Pair<String, String>> = memScoped {
    val list = allocPointerTo<ifaddrs>()
    if (getifaddrs(list.ptr) != 0) return emptyList()
    try {
        val text = allocArray<ByteVar>(NI_MAXHOST)
        generateSequence(list.value) { it.pointed.ifa_next }.mapNotNull { entry ->
            val address = entry.pointed.ifa_addr ?: return@mapNotNull null
            if (address.pointed.sa_family.toInt() != AF_INET || entry.pointed.ifa_flags.toInt() and IFF_UP == 0) return@mapNotNull null
            if (getnameinfo(address, address.pointed.sa_len.convert(), text, NI_MAXHOST.convert(), null, 0u, NI_NUMERICHOST) != 0) return@mapNotNull null
            entry.pointed.ifa_name!!.toKString() to text.toKString()
        }.toList()
    } finally {
        freeifaddrs(list.value)
    }
}
