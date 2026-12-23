package moe.ouom.neriplayer.mod

import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.sandbox.AndroidSandboxConnector
import moe.ouom.neriplayer.mod.server.ModPorts
import moe.ouom.neriplayer.mod.store.ModDrafts
import moe.ouom.neriplayer.mod.store.ModStore
import okhttp3.OkHttpClient

/** 宿主提供的能力，模组模块不依赖应用的其他部分 */
class ModHost(
    val appVersion: String,
    val language: () -> String,
    val services: ModHostServices,
    val vault: ModSessionVault,
    /** 只借用代理和 DNS 配置，Cookie 与拦截器会被去掉 */
    val httpClient: OkHttpClient,
    /** 当前网络是否经过 VPN，只在模组连到局域网地址时才会问 */
    val tunnelled: () -> Boolean = { false },
    /** 模组开放的端口能开在哪里 */
    val ports: ModPorts = ModPorts.Local
)

private fun modsDirectory(context: Context) = File(context.filesDir, "mods")

/** 安全模式专用：应用其余部分都没有启动，直接改索引，不运行任何模组。读写磁盘，需在后台线程调用 */
fun disableAllModsOffline(context: Context): Int = disableAllMods(modsDirectory(context))

internal fun disableAllMods(directory: File): Int {
    val store = ModStore(directory)
    val mods = store.readAll()
    val off = mods.map { it.copy(enabled = false, defaulted = true) }
    val enabled = mods.count { it.enabled }
    val foreign = store.disableForeign(off)
    if (enabled > 0 && foreign == 0) store.saveAll(off)
    return enabled + foreign
}

private fun readAsset(context: Context, name: String): String =
    context.assets.open("mod/$name").bufferedReader().use { it.readText() }

/** 安装时间比版本号可靠：同一个版本重新编译安装，自带模组的内容也可能不同 */
private fun installStamp(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()

/** 编辑器、新建引导和给 AI 的说明共用的资料 */
fun createModAuthoring(context: Context, language: () -> String) = ModAuthoring({ name -> readAsset(context, name) }, language)

/** 不放在模组自己的目录里，删掉模组不影响还没写完的内容 */
fun createModDrafts(context: Context) = ModDrafts(File(context.filesDir, "mod-drafts"))

fun createModManager(context: Context, scope: CoroutineScope, host: ModHost): ModManager = ModManager(
    ModEnvironment(
        directory = modsDirectory(context),
        scope = scope,
        httpClient = host.httpClient,
        services = host.services,
        vault = host.vault,
        appVersion = host.appVersion,
        language = host.language,
        readRuntimeScript = { name -> readAsset(context, name) },
        bundle = BundledMods(installStamp(context)) { id -> readAsset(context, "bundled/$id.js") },
        connector = AndroidSandboxConnector(context),
        now = System::currentTimeMillis,
        tunnelled = host.tunnelled,
        ports = host.ports
    )
)
