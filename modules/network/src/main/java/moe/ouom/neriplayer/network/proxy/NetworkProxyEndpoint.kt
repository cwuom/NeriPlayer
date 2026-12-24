package moe.ouom.neriplayer.network.proxy

import java.net.IDN
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI

class NetworkProxyEndpoint private constructor(val type: Proxy.Type, val host: String, val port: Int) {
    val uri: String
        get() = URI(if (type == Proxy.Type.HTTP) "http" else "socks5", null, host, port, null, null, null).toASCIIString()

    fun toProxy(): Proxy = Proxy(type, InetSocketAddress.createUnresolved(host.removeSurrounding("[", "]"), port))

    companion object {
        fun fromFields(type: Proxy.Type, host: String, port: String): NetworkProxyEndpoint? {
            if (type == Proxy.Type.DIRECT) return null
            val portNumber = port.toIntOrNull() ?: return null
            val input = host.trim()
            val uri = runCatching {
                val asciiHost = if (':' in input) input else IDN.toASCII(input, IDN.USE_STD3_ASCII_RULES)
                NetworkProxyEndpoint(type, asciiHost, portNumber).uri
            }.getOrNull() ?: return null
            return parse(uri)
        }

        fun parse(raw: String): NetworkProxyEndpoint? {
            val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
            val type = when (uri.scheme?.lowercase()) {
                "http" -> Proxy.Type.HTTP
                "socks5" -> Proxy.Type.SOCKS
                else -> return null
            }
            val host = uri.host ?: return null
            if (uri.rawUserInfo != null || uri.port !in 1..65535 ||
                !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null
            ) return null
            return NetworkProxyEndpoint(type, host.removeSurrounding("[", "]"), uri.port)
        }
    }
}
