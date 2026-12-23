@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.kmp.net

import platform.CFNetwork.CFNetworkCopySystemProxySettings
import platform.Foundation.CFBridgingRelease

private val tunnels = listOf("utun", "ipsec", "ppp", "tap", "tun")

/** 系统按网络接口各给一份代理设置，只有真的在走流量的隧道才会出现在里面 */
internal actual fun isTunnelled(): Boolean {
    val settings = CFBridgingRelease(CFNetworkCopySystemProxySettings()) as? Map<*, *> ?: return false
    val scoped = settings["__SCOPED__"] as? Map<*, *> ?: return false
    return scoped.keys.any { name -> tunnels.any { name.toString().startsWith(it) } }
}
