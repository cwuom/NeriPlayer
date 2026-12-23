package moe.ouom.neriplayer.mod.server

import java.net.InetAddress

/** 端口能开在哪里，由宿主说了算 */
interface ModPorts {
    /** 应用自己要用的端口，模组不能占 */
    suspend fun reserved(): Set<Int>

    /** 这台设备在局域网里的地址，没有连上时为空 */
    suspend fun lanAddress(): String?

    /** 本机的这个地址是不是属于 Wi-Fi、有线或热点。移动网络和 VPN 都不算 */
    fun isLan(local: InetAddress): Boolean

    /** 没有局域网可用的地方 */
    object Local : ModPorts {
        override suspend fun reserved(): Set<Int> = emptySet()
        override suspend fun lanAddress(): String? = null
        override fun isLan(local: InetAddress): Boolean = false
    }
}
