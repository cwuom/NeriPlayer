package moe.ouom.neriplayer.mod

import java.io.File
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.sandbox.platformConnector
import moe.ouom.neriplayer.mod.store.ModDrafts
import moe.ouom.neriplayer.mod.store.ModStore
import okhttp3.OkHttpClient

/** 宿主提供的能力，与安卓的 AndroidMods.kt 对应，只是文件位置由应用给出 */
class ModHost(
    val appVersion: String,
    val language: () -> String,
    val services: ModHostServices,
    val vault: ModSessionVault,
    val httpClient: OkHttpClient,
    /** 应用私有目录里专门留给模组的位置，模组本身只能通过接口读写自己的那份数据 */
    val directory: File,
    /** 读随应用附带的资料，例如 `core.js`、`bundled/neri.snow.js` */
    val readAsset: (String) -> String,
    /** 每次安装都不同，自带模组的内容可能跟着应用一起变了 */
    val installStamp: String,
    /** 当前网络是否经过 VPN，只在模组连到局域网地址时才会问 */
    val tunnelled: () -> Boolean = { false }
)

private fun modsDirectory(home: File) = File(home, "mods")

/** 安全模式专用：直接改索引，不运行任何模组。读写磁盘，需在后台线程调用 */
fun disableAllModsOffline(home: File): Int = disableAllMods(modsDirectory(home))

internal fun disableAllMods(directory: File): Int {
    val store = ModStore(directory)
    val mods = store.readAll()
    val off = mods.map { it.copy(enabled = false, defaulted = true) }
    val enabled = mods.count { it.enabled }
    val foreign = store.disableForeign(off)
    if (enabled > 0 && foreign == 0) store.saveAll(off)
    return enabled + foreign
}

fun createModAuthoring(readAsset: (String) -> String, language: () -> String) = ModAuthoring(readAsset, language)

/** 不放在模组自己的目录里，删掉模组不影响还没写完的内容 */
fun createModDrafts(home: File) = ModDrafts(File(home, "mod-drafts"))

fun createModManager(scope: CoroutineScope, host: ModHost): ModManager = ModManager(
    ModEnvironment(
        directory = modsDirectory(host.directory),
        scope = scope,
        httpClient = host.httpClient,
        services = host.services,
        vault = host.vault,
        appVersion = host.appVersion,
        language = host.language,
        readRuntimeScript = { name -> host.readAsset(name).withoutPorts() },
        bundle = BundledMods(host.installStamp) { id -> host.readAsset("bundled/$id.js") },
        connector = platformConnector(),
        now = System::currentTimeMillis,
        tunnelled = host.tunnelled
    )
)

/** 这里开不了端口，`neri.has('server')` 要如实说没有，脚本才会走它准备的另一条路 */
internal fun String.withoutPorts(): String = replaceFirst("'url', 'server',", "'url',")
