package moe.ouom.neriplayer.engine.network

import java.net.Proxy
import moe.ouom.neriplayer.network.proxy.DnsProvider
import moe.ouom.neriplayer.network.proxy.NetworkProxyEndpoint
import moe.ouom.neriplayer.network.proxy.parseDohEndpoint

/** 一条代理。[uri] 用来存进设置，写法与安卓相同 */
data class ProxyRoute(val isSocks: Boolean, val host: String, val port: Int, val uri: String)

/** 一个加密解析服务。[servers] 是它自己的 IP，自己填的地址没有，由系统查 */
data class EncryptedDns(val title: String, val url: String, val servers: List<String>)

/** 代理和加密解析的填写规则，与安卓共用 */
object NetworkRules {
    val providers: List<EncryptedDns> = DnsProvider.entries.map { EncryptedDns(it.title, it.url, it.bootstrap.toList()) }

    /** 填得不对时返回 null */
    fun proxy(isSocks: Boolean, host: String, port: String): ProxyRoute? =
        NetworkProxyEndpoint.fromFields(if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP, host, port)?.toRoute()

    fun savedProxy(uri: String): ProxyRoute? = NetworkProxyEndpoint.parse(uri)?.toRoute()

    fun resolver(url: String): EncryptedDns? {
        val address = parseDohEndpoint(url) ?: return null
        return providers.firstOrNull { it.url == address.toString() } ?: EncryptedDns(address.host, address.toString(), emptyList())
    }

    private fun NetworkProxyEndpoint.toRoute() = ProxyRoute(type == Proxy.Type.SOCKS, host, port, uri)
}
