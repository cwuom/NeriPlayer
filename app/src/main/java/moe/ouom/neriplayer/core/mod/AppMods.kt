package moe.ouom.neriplayer.core.mod

import android.content.Context
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.LxPlatforms
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.readModTemplate
import moe.ouom.neriplayer.network.proxy.DynamicProxySelector
import moe.ouom.neriplayer.network.proxy.NetworkDns
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import okhttp3.OkHttpClient

/**
 * 应用里唯一的一套模组系统
 *
 * [media] 要装进共用的网络客户端，早于其他部分创建，所以由外部传入
 */
class AppMods(
    private val context: Context,
    private val scope: CoroutineScope,
    platforms: LxPlatforms,
    media: ModMedia
) {
    private val httpClient = OkHttpClient.Builder().dns(NetworkDns).proxySelector(DynamicProxySelector).build()
    val scripts = ModScriptLoader(context, httpClient)
    val manager: ModManager = createModManager(
        context,
        scope,
        ModHost(
            appVersion = BuildConfig.VERSION_NAME,
            language = { appLanguageTag(context) },
            services = PlayerModServices,
            vault = EncryptedModSessionVault(context),
            httpClient = httpClient,
            tunnelled = { isVpnActive(context) }
        )
    )
    val audio = ModAudio(manager, platforms, media)
    val catalog = ModCatalog(manager, platforms)

    /** 新建模组时用的起点，与文档里的安全模板相同。读安装包，需在后台线程调用 */
    fun readTemplate(): String = readModTemplate(context)

    /** 只读一份索引。没有安装模组时这里就结束了，不会启动隔离进程 */
    fun start() {
        scope.launch(Dispatchers.IO) { manager.load() }
        scope.launch { reportPlayerEvents(manager.hooks) }
    }

    /** 菜单动作可能要联网，页面关掉后也继续执行；失败时说明是哪个模组 */
    fun runMenuItem(modId: String, itemId: String, song: SongItem) {
        scope.launch {
            try {
                catalog.runMenuItem(modId, itemId, song)
            } catch (error: IOException) {
                NPLogger.w("AppMods", "menu item $itemId of $modId failed", error)
                val name = manager.find(modId)?.manifest?.name.orEmpty()
                val message = LanguageManager.applyLanguage(context).getString(CoreCommonR.string.mod_menu_failed, name)
                AppFeedback.show(message = message)
            }
        }
    }
}

/** 模组看到的语言与界面一致；跟随系统时给出系统语言 */
private fun appLanguageTag(context: Context): String =
    LanguageManager.getCurrentLanguage(context).code.ifEmpty { Locale.getDefault().toLanguageTag() }
