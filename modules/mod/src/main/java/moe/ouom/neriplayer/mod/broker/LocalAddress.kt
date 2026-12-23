package moe.ouom.neriplayer.mod.broker

import java.net.Inet4Address
import java.net.InetAddress

/** [host] 是写明的本机或局域网地址。应用替模组打开网页时先看它 */
fun isLocalHost(host: String): Boolean = LocalAddress.isLocalLiteral(host)

/** 判断地址是否属于本机或局域网，路由器后台、NAS 和本应用自己开的本地服务都在这个范围里 */
internal object LocalAddress {
    fun isLocal(address: InetAddress): Boolean =
        address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress || isReserved(address)

    /** 主机名是字面地址时直接判断；普通域名要等真正连上才知道落在哪里 */
    fun isLocalLiteral(host: String): Boolean {
        val name = host.trim('[', ']').lowercase().trimEnd('.')
        if (name == "localhost" || name.endsWith(".localhost") || name.endsWith(".local")) return true
        if (!looksLikeAddress(name)) return false
        return runCatching { isLocal(InetAddress.getByName(name)) }.getOrDefault(true)
    }

    private fun looksLikeAddress(name: String): Boolean =
        ':' in name || name.all { it.isDigit() || it == '.' }

    /** `java.net` 的判断里没有的几个网段 */
    private fun isReserved(address: InetAddress): Boolean {
        val bytes = address.address
        return if (address is Inet4Address) isShared(bytes) else isUniqueLocal(bytes) || isMappedLocal(bytes)
    }

    /** 100.64/10 常见于 Tailscale 等组网工具；198.18/15 是代理软件的 Fake-IP，指向公网站点，不能拦 */
    private fun isShared(bytes: ByteArray): Boolean = bytes[0].toInt() == 100 && bytes[1].toInt() and 0xC0 == 0x40

    /** 家用网络只用 fd 开头的地址。fc 开头的没有分配给任何人，是代理软件的 IPv6 Fake-IP */
    private fun isUniqueLocal(bytes: ByteArray): Boolean = bytes[0].toInt() and 0xFF == 0xFD

    /** `::ffff:192.168.1.1` 这种写法。系统一般会自己换成 IPv4，这里防的是没换的情况 */
    private fun isMappedLocal(bytes: ByteArray): Boolean =
        bytes.copyOf(MAPPED_PREFIX.size).contentEquals(MAPPED_PREFIX) &&
            isLocal(InetAddress.getByAddress(bytes.copyOfRange(MAPPED_PREFIX.size, bytes.size)))

    private val MAPPED_PREFIX = ByteArray(12) { if (it < 10) 0 else -1 }
}
