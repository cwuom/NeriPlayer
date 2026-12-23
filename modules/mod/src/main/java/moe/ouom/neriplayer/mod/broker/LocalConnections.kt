package moe.ouom.neriplayer.mod.broker

import java.net.Proxy
import okhttp3.Connection

/** 域名解析到哪里只有连上才知道。这里看的是已经建立的连接，DNS 重绑定也绕不过去 */
internal class LocalConnections(private val tunnelled: () -> Boolean) {
    fun isLocal(connection: Connection): Boolean {
        val route = connection.route()
        // 走代理时套接字连的是代理本身（往往就在本机），此时只能依赖前面对主机名的检查
        if (route.proxy.type() != Proxy.Type.DIRECT || !LocalAddress.isLocal(route.socketAddress.address)) return false
        // 开着 VPN 时，代理软件会把公网域名解析成任意私有网段的虚拟地址，有合法证书才当作公网站点。
        // 没开 VPN 就没有这种情况，家里的设备也可能有合法证书，照样要局域网权限
        return connection.handshake() == null || !tunnelled()
    }
}
