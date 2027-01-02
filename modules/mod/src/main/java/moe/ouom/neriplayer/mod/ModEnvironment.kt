package moe.ouom.neriplayer.mod

import java.io.File
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.sandbox.SandboxConnector
import moe.ouom.neriplayer.mod.server.ModPorts
import okhttp3.OkHttpClient

/** 模组登录会话的加密存储，由宿主提供 */
interface ModSessionVault {
    fun read(modId: String): String?

    /** 没能写进磁盘时抛出 IOException。退出登录要等它确认，不能只是界面上看起来退出了 */
    fun write(modId: String, session: String?)
}

class ModEnvironment internal constructor(
    val directory: File,
    val scope: CoroutineScope,
    val httpClient: OkHttpClient,
    val services: ModHostServices,
    val vault: ModSessionVault,
    val appVersion: String,
    val language: () -> String,
    val readRuntimeScript: (String) -> String,
    val bundle: BundledMods,
    internal val connector: SandboxConnector,
    val now: () -> Long,
    val clock: () -> Clock = Clock::systemDefaultZone,
    val tunnelled: () -> Boolean = { false },
    val ports: ModPorts = ModPorts.Local,
    /** 应用这次启动的时刻，模组拿它和存下来的比，就知道应用是不是重新打开过 */
    val startedAt: Long = now()
)
