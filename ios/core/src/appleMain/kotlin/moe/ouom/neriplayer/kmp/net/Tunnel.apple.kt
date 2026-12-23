@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.kmp.net

import java.net.Inet4Address
import java.net.NetworkInterface
import platform.CFNetwork.CFNetworkCopySystemProxySettings
import platform.Foundation.CFBridgingRelease

private val tunnels = listOf("utun", "ipsec", "ppp", "tap", "tun")

private fun isTunnel(name: String) = tunnels.any(name::startsWith)

/** 系统自己也开着几条隧道，它们只有 IPv6 的链路地址。带 IPv4 地址，或者系统给它单独列了代理设置的，才是用户开的 VPN */
internal actual fun isTunnelled(): Boolean = hasTunnelAddress() || hasTunnelProxy()

private fun hasTunnelAddress(): Boolean = try {
    NetworkInterface.getNetworkInterfaces().any { it.isUp && isTunnel(it.name) && it.inetAddresses.any { address -> address is Inet4Address } }
} catch (_: Exception) {
    false
}

private fun hasTunnelProxy(): Boolean {
    val settings = CFBridgingRelease(CFNetworkCopySystemProxySettings()) as? Map<*, *> ?: return false
    val scoped = settings["__SCOPED__"] as? Map<*, *> ?: return false
    return scoped.keys.any { isTunnel(it.toString()) }
}
