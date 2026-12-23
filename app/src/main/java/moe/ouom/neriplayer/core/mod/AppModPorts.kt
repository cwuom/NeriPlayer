package moe.ouom.neriplayer.core.mod

import android.content.Context
import android.net.ConnectivityManager
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.lanltw.session.isLanTetherInterface
import moe.ouom.neriplayer.lanltw.session.lanHostAddress
import moe.ouom.neriplayer.mod.server.ModPorts

/** 模组开放的端口与一起听用同一套办法认出局域网 */
internal class AppModPorts(private val context: Context) : ModPorts {
    /** 听歌统计服务可能还没打开，它的端口也要留着。一起听用的是系统临时分配的端口 */
    override suspend fun reserved(): Set<Int> =
        setOf(AppContainer.settingsRepo.settingFlow(AutoSettingsSchema.network.listeningMcpPort).first())

    override suspend fun lanAddress(): String? =
        lanHostAddress(context.getSystemService(ConnectivityManager::class.java)).ifEmpty { null }

    override fun isLan(local: InetAddress): Boolean = try {
        NetworkInterface.getByInetAddress(local)?.let { isLanTetherInterface(it.name) } == true
    } catch (_: SocketException) {
        false
    }
}
