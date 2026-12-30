package moe.ouom.neriplayer.core.player.karaoke

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.assets.BackgroundDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownloadWorker
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorGuard
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstaller
import moe.ouom.neriplayer.core.player.karaoke.assets.acceleratorRuntimesFor
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerMonitor
import moe.ouom.neriplayer.core.player.karaoke.device.readFreeMemoryMb
import moe.ouom.neriplayer.core.player.karaoke.device.readKaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.karaoke.engine.VocalResultCache
import moe.ouom.neriplayer.core.player.prefetch.isOnUnmeteredNetwork
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.update.gitHubProxyPreferenceFlow
import java.io.File

private const val STORAGE_DIRECTORY = "karaoke"
private const val RESULTS_DIRECTORY = "karaoke-vocals"

/** 记着没能算完的尝试；NPU 的文件名沿用旧版本的 */
private val KaraokeAccelerator.guardFile: String
    get() = when (this) {
        KaraokeAccelerator.NPU -> "npu-attempts"
        KaraokeAccelerator.GPU -> "gpu-attempts"
    }

/**
 * 界面使用卡拉 OK 功能的入口
 * 第一次访问时才建立，没用过这个功能的用户不付出任何启动开销
 */
object Karaoke {
    val controller: KaraokeController by lazy(LazyThreadSafetyMode.SYNCHRONIZED, ::createController)

    /** 应用还没初始化完（例如只渲染单个组件的测试）时返回 null */
    fun controllerOrNull(): KaraokeController? = if (PlayerDependencies.isInitialized()) controller else null

    /** 播放链路用它判断是否必须保持 PCM 输出；不会触发总控的建立 */
    internal val needsPcm: Boolean
        get() = KaraokeRuntimeState.current().needsPcm

    /** 从系统文件选择器选中的文件安装；[thenEnable] 与下载时的含义一样 */
    fun importFrom(context: Context, uris: List<Uri>, thenEnable: Boolean) {
        val resolver = context.applicationContext.contentResolver
        controller.importFiles(uris.map { uri -> KaraokeImportSource { resolver.openInputStream(uri) } }, thenEnable)
    }

    @OptIn(UnstableApi::class)
    private fun createController(): KaraokeController {
        val context = PlayerDependencies.applicationContext
        val repositories = PlayerDependencies.repositories
        val setting = AutoSettingsSchema.playback.karaokeSettings
        val profile = readKaraokeDeviceProfile(context)
        val power = KaraokePowerMonitor(context)
        val storage = File(context.noBackupFilesDir, STORAGE_DIRECTORY)
        val accelerators = acceleratorRuntimesFor(profile)
        // 每个处理器各记各的，一个出错不影响另一个
        val guards = accelerators.associate { it.accelerator to KaraokeAcceleratorGuard(File(storage, it.accelerator.guardFile)) }
        KaraokeRuntime.host = KaraokeRuntimeHost(
            abi = profile.abi,
            freeMemoryMb = { readFreeMemoryMb(context) },
            results = VocalResultCache(File(context.cacheDir, RESULTS_DIRECTORY)),
            guards = guards
        )
        val background = BackgroundDownload(
            ModelDownload.VOCAL_SEPARATION, ModelDownloadWorker.work(context), context::isOnUnmeteredNetwork
        )
        val installer = KaraokeInstaller(
            store = KaraokeAssetStore(storage),
            downloader = KaraokeDownloader(
                repositories.sharedOkHttpClient, repositories.settingsRepo.gitHubProxyPreferenceFlow.map { it.proxies }
            ) { background.permitted },
            abi = profile.abi,
            accelerators = accelerators
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return KaraokeController(
            KaraokeEnvironment(
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                runtime = LiveKaraokeRuntimePort,
                runtimeStats = KaraokeRuntimeState.stats,
                installer = installer,
                background = background,
                profile = profile,
                guards = guards,
                powerCondition = power.condition,
                storedSettings = repositories.settingsRepo.settingFlow(setting),
                saveSettings = { repositories.settingsRepo.setSetting(setting, it) },
                onEnabledChanged = power::setListening,
                onPcmDemandChanged = { PlayerManager.updateAudioOffloadPreferences("karaoke") }
            )
        ).also { it.start() }
    }
}
