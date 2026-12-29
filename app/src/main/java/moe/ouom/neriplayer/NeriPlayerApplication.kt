package moe.ouom.neriplayer

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer/NeriPlayerApplication
 * Created: 2025/8/19
 */

import android.app.Application
import android.content.res.Configuration
import moe.ouom.neriplayer.common.appicon.AppIconStore
import java.io.IOException
import okhttp3.OkHttp
import moe.ouom.neriplayer.common.locale.DeviceLocale
import moe.ouom.neriplayer.common.locale.DeviceRegion
import android.os.Build
import android.os.Process
import android.webkit.WebView
import androidx.work.Configuration as WorkConfiguration
import moe.ouom.neriplayer.activity.UsbDeviceAttachHandling
import moe.ouom.neriplayer.core.appicon.AppIconSync
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.di.player.installPlayerDependencies
import moe.ouom.neriplayer.core.di.player.installPlaybackStatsCaptureBarrier
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.scheduling.ids.newDownloadWorkManagerConfigurationBuilder
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.core.download.storage.backend.recoverInterruptedManagedTemporaryWrites
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.startup.AppStartupWorkGate
import moe.ouom.neriplayer.core.startup.app.AppImageLoaderInitializer
import moe.ouom.neriplayer.core.startup.app.AppProcessClassifier
import moe.ouom.neriplayer.core.startup.app.AppStartupPlanner
import moe.ouom.neriplayer.core.startup.app.WebViewDataDirectorySuffix
import moe.ouom.neriplayer.core.startup.app.YouTubeMusicUiGatewayInitializer
import moe.ouom.neriplayer.core.player.shizuku.AndroidRuntimeCompatibility
import moe.ouom.neriplayer.data.local.media.metadata.LocalMediaMetadataRecoveryStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotSync
import moe.ouom.neriplayer.util.crash.AnrWatchdog
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.player.service.lyrics.XiaomiPushRecovery
import moe.ouom.neriplayer.core.startup.logging.DiagnosticLogCoordinator
import moe.ouom.neriplayer.util.crash.NativeCrashHandler
import moe.ouom.neriplayer.core.startup.safemode.SafeModeManager
import moe.ouom.neriplayer.ui.effect.glass.adaptive.MeasuredBlurStore
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.widget.PlaybackWidgetUpdater

class NeriPlayerApplication : Application(), WorkConfiguration.Provider {
    @Volatile
    private var normalComponentsInitialized = false

    override val workManagerConfiguration: WorkConfiguration
        get() = newDownloadWorkManagerConfigurationBuilder()
            // 系统可能在重启恢复旧任务时拒绝调度，不能让库异常穿透到进程
            .setSchedulingExceptionHandler { error ->
                NPLogger.e(
                    "NERI-WorkManager",
                    "系统暂时拒绝后台任务调度，保留持久下载队列等待恢复: " +
                        error.message,
                    error
                )
            }
            .build()

    override fun onCreate() {
        super.onCreate()
        // 模组沙箱是没有任何权限的隔离进程，只跑脚本引擎；应用的其他部分在那里既用不上也起不来
        if (Process.isIsolated()) return
        // OkHttp 靠 androidx.startup 拿 Context，而那个 Provider 只在主进程里跑。登录页所在的独立进程
        // 不手动初始化的话，一解析带 Domain 的 Set-Cookie 就会抛 "Unable to load PublicSuffixDatabase"
        OkHttp.initialize(this)
        val runningInMainProcess = AppProcessClassifier.isMainProcess(
            currentProcessName = getProcessName(),
            configuredMainProcessName = applicationInfo.processName,
            packageName = packageName
        )
        // WebView 登录进程不碰隐藏 API，豁免只留给跑播放器和厂商歌词的主进程
        if (runningInMainProcess) {
            AndroidRuntimeCompatibility.installHiddenApiExemptions()
        }
        AppFeedback.initialize(this)
        if (runningInMainProcess) {
            installPlayerDependencies(this)
            // 冷启动首个播放点击可能早于 Compose 的 SideEffect, 先把 Application 绑给播放器
            PlayerManager.bindApplication(this)
        }
        installPlaybackStatsCaptureBarrier(runningInMainProcess)
        configureWebViewDataDirectoryIfNeeded(runningInMainProcess)

        // 初始化语言设置
        LanguageManager.init(this)
        if (runningInMainProcess) SafeModeManager.settleModCrash(this)
        val startupPlan = AppStartupPlanner.plan(
            runningInMainProcess = runningInMainProcess,
            safeModeRequested = runningInMainProcess && SafeModeManager.shouldEnterSafeMode(this)
        )
        NPLogger.i("NeriPlayerApplication", "Process created: name=${getProcessName()}, plan=$startupPlan")
        if (startupPlan.shouldCapturePreviousAnr) {
            AnrWatchdog.capturePreviousAnrInBackground(this)
        }
        ExceptionHandler.init(
            this,
            installNativeCrashHandler = startupPlan.shouldInstallNativeCrashHandler
        )
        if (runningInMainProcess) DiagnosticLogCoordinator.start(this)

        if (!startupPlan.shouldInitializeNormalComponents) {
            if (runningInMainProcess) XiaomiPushRecovery.restoreInBackground(this)
            return
        }
        initializeNormalComponents()
        if (shouldTrimUidtPendingJobs(runningInMainProcess, Build.VERSION.SDK_INT)) {
            AppContainer.launchBackgroundIo {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    UidtDownloadJobService.trimPendingJobs(this@NeriPlayerApplication)
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Process.isIsolated()) return
        DeviceLocale.refresh(this)
        DeviceRegion.refresh(this)
        LanguageManager.applyLanguage(this, refreshPlatformLocales = true)
        if (AppProcessClassifier.isMainProcess(
                currentProcessName = getProcessName(),
                configuredMainProcessName = applicationInfo.processName,
                packageName = packageName,
            )
        ) {
            PlaybackWidgetUpdater.refreshForConfigurationChange(this)
        }
    }

    private fun configureWebViewDataDirectoryIfNeeded(runningInMainProcess: Boolean) {
        if (runningInMainProcess) {
            return
        }
        WebView.setDataDirectorySuffix(
            WebViewDataDirectorySuffix.forProcess(getProcessName())
        )
    }

    internal fun initializeNormalComponents() {
        if (normalComponentsInitialized) return
        synchronized(this) {
            if (normalComponentsInitialized) {
                return@synchronized
            }

            NativeCrashHandler.init(this)
            // 首帧就要知道用哪档模糊，先在后台把文件读好
            MeasuredBlurStore.openPreferences(this)
            AppContainer.initialize(this)
            AppContainer.startYouTubeRotationScheduling()
            AppContainer.launchBackgroundIo {
                try {
                    AppContainer.settingsRepo.keepContentRegionAfterUpgrade()
                } catch (error: IOException) {
                    // 存储写不进去时下次启动再试
                    NPLogger.w("NeriPlayerApplication", "保留升级前的地区失败", error)
                }
            }
            AppContainer.launchBackgroundIo {
                val recoveredMetadataWrites = LocalMediaMetadataRecoveryStore.recoverInterruptedWrites(
                    this@NeriPlayerApplication
                )
                val recoveredTemporaryWrites = recoverInterruptedManagedTemporaryWrites(
                    this@NeriPlayerApplication
                )
                if (recoveredMetadataWrites > 0 || recoveredTemporaryWrites > 0) {
                    NPLogger.i(
                        "NeriPlayerApplication",
                        "启动恢复未完成写入: metadata=$recoveredMetadataWrites, " +
                            "temporary=$recoveredTemporaryWrites"
                    )
                }
            }

            // 后台预热收藏仓库: 首次构造会同步 loadFromDisk, 放到 IO 线程避免首个 UI 触达在主线程读盘
            AppContainer.launchBackgroundIo {
                AppStartupWorkGate.awaitInteractiveContentOrTimeout()
                FavoritePlaylistRepository.getInstance(this@NeriPlayerApplication)
            }
            AppContainer.launchBackgroundIo {
                AppStartupWorkGate.awaitInteractiveContentOrTimeout()
                AppContainer.playHistoryRepo
            }
            // 这些统计仓库首次创建会读取完整快照，预热后详情页不会在主线程首次读盘
            AppContainer.launchBackgroundIo {
                AppStartupWorkGate.awaitInteractiveContentOrTimeout()
                AppContainer.playlistUsageRepo
                AppContainer.localPlaylistPlaybackStatsRepo
                AppContainer.playbackStatsRepo
                AppContainer.trafficStatsRepo
            }
            AppContainer.launchBackgroundIo {
                AppStartupWorkGate.awaitInteractiveContentOrTimeout()
                AppContainer.neteasePlaylistCacheRepo.importLegacyCaches()
                AppContainer.biliFavoriteFolderCacheRepo.importLegacyCaches()
                AppContainer.biliArchiveCacheRepo.importLegacyCaches()
                AppContainer.youtubeMusicPlaylistCacheRepo.importLegacyCaches()
            }
            AppContainer.launchBackgroundIo {
                AppStartupWorkGate.awaitInteractiveContentOrTimeout()
                // 自动刷新会往歌单里加新文件，先记下升级前就有的歌曲
                AppContainer.movedLocalSongsNotice.recordOnFirstRun(
                    LocalPlaylistRepository.getInstance(this@NeriPlayerApplication)
                )
                AppContainer.localLibraryAutoRefresh.start()
            }
            AppContainer.launchBackgroundIo {
                AppStartupWorkGate.awaitInteractiveContentOrTimeout()
                AppContainer.settingsRepo.usbDeviceAttachHandlingEnabledFlow.collect { enabled ->
                    UsbDeviceAttachHandling.applyComponentState(
                        this@NeriPlayerApplication,
                        enabled
                    )
                }
            }
            AppContainer.launchBackgroundIo {
                AppStartupWorkGate.awaitInteractiveContentOrTimeout()
                AppIconSync.follow(this@NeriPlayerApplication)
            }

            // 提前注册前后台回调, 避免等播放器初始化后才开始统计 Activity 状态
            FloatingLyricsOverlayManager.initialize(this)
            ManagedDownloadStorage.initialize(this)

            YouTubeMusicUiGatewayInitializer.initialize()

            // 初始化全局下载管理器
            GlobalDownloadManager.initialize(this)
            AppContainer.launchBackgroundIo { AppContainer.favoriteAutoDownload.start() }

            // 初始化 LyriconManager, 如果用户启用了 Lyricon 功能
            if (readPlaybackPreferenceSnapshotSync(this).lyriconEnabled) {
                LyriconManager.initialize(this, AppIconStore.notificationIconRes(this))
            }

            AppImageLoaderInitializer.initialize(this)
            normalComponentsInitialized = true
        }
    }
}

internal fun shouldTrimUidtPendingJobs(runningInMainProcess: Boolean, sdkInt: Int): Boolean {
    return runningInMainProcess && sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
}
