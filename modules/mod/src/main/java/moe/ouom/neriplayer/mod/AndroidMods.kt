package moe.ouom.neriplayer.mod

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.crash.ModCrashFiles
import moe.ouom.neriplayer.mod.crash.ModCrashOutcome
import moe.ouom.neriplayer.mod.crash.ModCrashRecovery
import moe.ouom.neriplayer.mod.crash.ModCrashReport
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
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

/**
 * 上次崩溃是模组弄的就先停用它。[report] 为空表示上次没有留下崩溃报告，这时多半只删一个文件
 *
 * 要在模组系统启动之前调用
 */
fun settleModCrash(context: Context, report: ModCrashReport?): ModCrashOutcome =
    ModCrashRecovery(modsDirectory(context)).settle(report) { since -> crashedAfter(context, since) }

/** 系统自己也记着应用是怎么退出的，应用来不及写报告时靠它。只看主进程，脚本和登录页在别的进程里 */
private fun crashedAfter(context: Context, since: Long): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
    val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 0)
    return exits.any { it.processName == context.packageName && it.timestamp >= since && it.reason in CRASHES }
}

private val CRASHES = setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE)

/** 用户看过上次的崩溃，决定照常启动 */
fun forgetModCrash(context: Context) {
    val directory = modsDirectory(context)
    ModCrashRecovery(directory).forgetSuspects()
    ModCrashWatch.forgetLast(directory)
}

/** [report] 那次崩溃时正好在起作用、现在还开着的模组的名字。没有报告的那次用空的名字 */
fun modsSuspectedIn(context: Context, report: String): List<String> = ModCrashRecovery(modsDirectory(context)).suspects(report)

/** 返回停用了几个，一个也没停成时抛出 [java.io.IOException] */
fun disableSuspectedMods(context: Context): Int = ModCrashRecovery(modsDirectory(context)).disableSuspects()

/** 在任何模组开始起作用以前调用，不碰磁盘 */
fun openModCrashClues(context: Context) {
    ModCrashWatch.open(ModCrashFiles(modsDirectory(context)))
}

/** 模组系统运行期间一直不返回，见 [ModCrashWatch] */
suspend fun keepModCrashClues(context: Context) = ModCrashWatch.keep(modsDirectory(context))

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
