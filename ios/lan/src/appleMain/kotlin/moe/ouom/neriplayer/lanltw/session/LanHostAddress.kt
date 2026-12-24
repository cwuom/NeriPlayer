package moe.ouom.neriplayer.lanltw.session

import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/** 别人在同一个 Wi-Fi 里连得到的地址，没有就返回空串 */
@Suppress("RedundantSuspendModifier")
suspend fun lanHostAddress(@Suppress("UNUSED_PARAMETER") connectivity: ConnectivityManager?): String = try {
    NetworkInterface.getNetworkInterfaces().filter { it.isUp && lanRank(it.name) != null }.sortedBy { lanRank(it.name) }
        .firstNotNullOfOrNull { network -> network.inetAddresses.firstOrNull { it is Inet4Address } }?.hostAddress.orEmpty()
} catch (_: SocketException) {
    ""
}

/** 本机的这个地址是不是属于 Wi-Fi、有线或热点 */
fun isLanAddress(local: InetAddress): Boolean = try {
    NetworkInterface.getByInetAddress(local)?.let { lanRank(it.name) } != null
} catch (_: SocketException) {
    false
}

/** Wi-Fi 和网线叫 en，自己开的热点叫 bridge；蜂窝、VPN 和隔空投送的地址别人都连不到 */
internal fun lanRank(name: String): Int? {
    val number = name.dropWhile(Char::isLetter).toIntOrNull() ?: return null
    return when (name.takeWhile(Char::isLetter)) { "en" -> number; "bridge" -> 1_000 + number; else -> null }
}
