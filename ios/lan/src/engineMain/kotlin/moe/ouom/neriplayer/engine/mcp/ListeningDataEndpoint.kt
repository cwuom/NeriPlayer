package moe.ouom.neriplayer.engine.mcp

import moe.ouom.neriplayer.core.mcp.ListeningStatsHttpServer
import moe.ouom.neriplayer.core.mcp.ListeningStatsProtocol
import moe.ouom.neriplayer.core.mcp.mcpClientConfig
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.lanltw.session.lanHostAddress

/** 安卓那边的听歌数据服务，端口、令牌和协议都是同一份代码 */
class ListeningDataEndpoint(
    private val host: String, port: Int, token: () -> String, read: suspend (ListeningReportWindow) -> ListeningReport
) {
    private val server = ListeningStatsHttpServer(host, port, token, ListeningStatsProtocol(read))

    val address: String get() = "http://$host:${server.listeningPort}/mcp"

    fun start() = server.start(READ_TIMEOUT_MS, true)
    fun stop() = server.stop()

    companion object {
        /** 只让这台设备自己连，电脑要先用数据线转发端口 */
        const val LOOPBACK: String = "127.0.0.1"
        private const val READ_TIMEOUT_MS = 5000

        /** 别人在同一个网络里连得到的地址，没有时为空串 */
        suspend fun lanAddress(): String = lanHostAddress(null)
        fun clientConfig(address: String, token: String): String = mcpClientConfig(address, token)
    }
}
