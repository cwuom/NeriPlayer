package moe.ouom.neriplayer.activity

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
 * File: moe.ouom.neriplayer.activity/MainActivity
 * Created: 2025/8/8
 */

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.BoxScope
import moe.ouom.neriplayer.common.device.isLandscapeDevice
import moe.ouom.neriplayer.core.download.MobileDataDownloadInterruptionRequest
import moe.ouom.neriplayer.data.sync.mapping.toSongItem
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Density
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigationevent.NavigationEventTransitionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.NeriPlayerApplication
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.MixedPlaybackNotice
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.player.service.canUseDirectPlaybackServiceStart
import moe.ouom.neriplayer.core.startup.AppStartupWorkGate
import moe.ouom.neriplayer.core.startup.StartupStage
import moe.ouom.neriplayer.core.startup.StartupStageResolver
import moe.ouom.neriplayer.core.startup.STARTUP_LOADING_INDICATOR_DELAY_MILLIS
import moe.ouom.neriplayer.core.startup.shouldKeepSystemSplash
import moe.ouom.neriplayer.core.startup.shouldShowStartupLoadingIndicator
import moe.ouom.neriplayer.core.startup.crash.StartupCrashReportManager
import moe.ouom.neriplayer.core.startup.download.StartupDownloadRecoveryCoordinator
import moe.ouom.neriplayer.core.startup.player.PlayerPreloadedInitializer
import moe.ouom.neriplayer.core.startup.safemode.SafeModeRecoveryCoordinator
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.bootstrap.readBootstrapSettingsSnapshotSync
import moe.ouom.neriplayer.data.model.settings.bootstrap.BootstrapSettingsSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.settings.navigation.StartDestinationSnapshot
import moe.ouom.neriplayer.core.startup.sync.StartupSyncScheduler
import moe.ouom.neriplayer.core.startup.sync.StartupSyncWarningCoordinator
import moe.ouom.neriplayer.core.startup.sync.StartupSyncWarningRepository
import moe.ouom.neriplayer.core.startup.theme.StartupNightModeSyncPlanner
import moe.ouom.neriplayer.core.startup.theme.StartupResourceNightMode
import moe.ouom.neriplayer.core.startup.theme.StartupThemeResolver
import moe.ouom.neriplayer.core.startup.navigation.StartDestinationSnapshotProvider
import moe.ouom.neriplayer.core.startup.theme.StartupThemeSnapshotProvider
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherInvite
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherConnectionState
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.ltw.validation.normalizeListenTogetherRoomId
import moe.ouom.neriplayer.data.ltw.invite.parseListenTogetherInvite
import moe.ouom.neriplayer.data.ltw.invite.resolveListenTogetherInviteJoinBaseUrl
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutRequest
import moe.ouom.neriplayer.navigation.launcherShortcutActionFromIntentAction
import moe.ouom.neriplayer.ui.component.focus.focusRing
import moe.ouom.neriplayer.ui.component.focus.rememberKeyScrollSpec
import moe.ouom.neriplayer.ui.dialog.MobileDataDownloadInterruptionDialog
import moe.ouom.neriplayer.ui.dialog.startupDebugBuildWarningPrompt
import moe.ouom.neriplayer.ui.dialog.startupPreviewThemePrompt
import moe.ouom.neriplayer.ui.dialog.StartupAppUpdatePrompt
import moe.ouom.neriplayer.ui.NeriApp
import moe.ouom.neriplayer.ui.playback.visual.mod.ModContentHost
import moe.ouom.neriplayer.ui.screen.mod.ModAskHost
import moe.ouom.neriplayer.ui.screen.mod.ModProposalHost
import moe.ouom.neriplayer.ui.component.overlay.LocalOverlaySurfaceScale
import moe.ouom.neriplayer.ui.component.overlay.LocalOverlayNavigationBarHidden
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassOverscrollFactory
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.dialog.StoragePermissionLostDialogHost
import moe.ouom.neriplayer.ui.dialog.StoragePermissionPromptState
import moe.ouom.neriplayer.ui.dialog.StoragePermissionStartupAudit
import moe.ouom.neriplayer.ui.dialog.offerFromEvent
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.theme.LocalAppCustomFont
import moe.ouom.neriplayer.ui.theme.rememberAppCustomFontState
import moe.ouom.neriplayer.ui.theme.withFontFamily
import moe.ouom.neriplayer.ui.settings.rememberUiDensityScaleRange
import moe.ouom.neriplayer.ui.util.ClipboardCopyResult
import moe.ouom.neriplayer.ui.util.ProvideLaidOutWindowInfo
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.onboarding.StartupOnboardingScreen
import moe.ouom.neriplayer.ui.AppBigScreenCanvas
import moe.ouom.neriplayer.ui.bigscreen.welcome.BigWelcomePage
import moe.ouom.neriplayer.ui.screen.safemode.SafeModeScreen
import moe.ouom.neriplayer.ui.screen.safemode.safeModeReason
import moe.ouom.neriplayer.ui.sync.upgrade.StartupSyncUpgradePrompt
import moe.ouom.neriplayer.ui.theme.rememberActualSystemDarkTheme
import moe.ouom.neriplayer.util.platform.AppInterface
import moe.ouom.neriplayer.util.platform.DeviceInterface
import moe.ouom.neriplayer.util.platform.InterfaceChoice
import moe.ouom.neriplayer.util.platform.rememberAppInterface
import moe.ouom.neriplayer.util.crash.CrashReportStore
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.ui.effect.LocalSystemPowerPressure
import moe.ouom.neriplayer.ui.effect.rememberSystemPowerPressure
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingInteraction
import moe.ouom.neriplayer.ui.i18n.describeFailure
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.util.platform.NightModeHelper
import moe.ouom.neriplayer.core.startup.safemode.SafeModeManager
import moe.ouom.neriplayer.util.platform.applyOnePlusHighDensityDisplayCorrection
import moe.ouom.neriplayer.util.platform.WindowRefreshRateController
import moe.ouom.neriplayer.util.platform.applyPreferredHighRefreshRate
import moe.ouom.neriplayer.util.platform.usesPhonePortraitLock
import moe.ouom.neriplayer.util.platform.orientationPolicySmallestWidthDp
import moe.ouom.neriplayer.util.platform.resolveOnePlusHighDensityUiScale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.screen.mod.place.ModMenuOverlay
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

private const val STARTUP_SETTINGS_READ_TIMEOUT_MS = 3_000L
private const val STATE_NOW_PLAYING_OPEN = "nowPlayingOpen"
private const val STATE_PLAYER_PORTRAIT_REQUESTED = "playerPortraitRequested"

private data class PendingAudioServiceStart(
    val requestToken: Long,
    val source: String,
    val forceForeground: Boolean
)

internal fun shouldUseLightSystemBarIcons(
    isDarkTheme: Boolean,
    isNowPlayingVisible: Boolean
): Boolean = isDarkTheme || isNowPlayingVisible

@Composable
internal fun AppUiDensityRoot(
    userScale: Float,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val baseDensity = LocalDensity.current
    val appliedScale = rememberUiDensityScaleRange().normalize(userScale)
    val scaledDensity = remember(baseDensity, appliedScale) {
        Density(
            density = baseDensity.density * appliedScale,
            fontScale = baseDensity.fontScale
        )
    }
    val uncorrectedDensityDpi = baseContext.applicationContext.resources
        .displayMetrics.densityDpi
    val surfaceScale = remember(appliedScale, uncorrectedDensityDpi) {
        resolveOnePlusHighDensityUiScale(
            userScale = appliedScale,
            manufacturer = Build.MANUFACTURER,
            brand = Build.BRAND,
            densityDpi = uncorrectedDensityDpi
        )
    }

    CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalOverlaySurfaceScale provides surfaceScale,
        content = content
    )
}

private data class AppResourceConfiguration(
    val resources: Resources,
    val configuration: Configuration
)

private val LocalAppResourceConfiguration = compositionLocalOf<AppResourceConfiguration> {
    error("App resources have not been provided")
}

@Composable
internal fun LocalizedAppContent(
    language: LanguageManager.Language,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val configuration = LocalConfiguration.current
    val localizedContext = remember(baseContext, language, configuration) {
        // 语言 Context 会替换已有密度覆盖，在应用入口恢复设备适配
        applyOnePlusHighDensityDisplayCorrection(LanguageManager.localizedContext(baseContext, language))
    }
    val appResources = remember(localizedContext, configuration) {
        AppResourceConfiguration(
            resources = localizedContext.resources,
            configuration = Configuration(localizedContext.resources.configuration)
        )
    }
    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalConfiguration provides appResources.configuration,
        LocalAppResourceConfiguration provides appResources,
        // 独立窗口会重设平台 Context，文案资源仍需跟随应用配置快照更新
        LocalResources providesComputed { LocalAppResourceConfiguration.currentValue.resources },
        content = content
    )
}

/** 主界面，清单里注册的是 [AppHostActivity]，同名组件只是默认图标的桌面入口 */
abstract class MainActivity : ComponentActivity(), TemporaryOrientationHost {
    private val settingsRepository by lazy { SettingsRepository(applicationContext) }
    private val startupCrashReportManager by lazy { StartupCrashReportManager(applicationContext) }
    private var externalAudioImportJob: Job? = null
    private var externalAudioMetadataHydrationJob: Job? = null
    private var externalAudioRequestToken = 0L
    private var pendingExternalAudioServiceStart: PendingAudioServiceStart? = null
    private var launcherShortcutRequestToken = 0L
    private val pendingLauncherShortcutRequest =
        MutableStateFlow<LauncherShortcutRequest?>(null)
    private val launcherShortcutRequestFlow = pendingLauncherShortcutRequest.asStateFlow()
    private val pendingListenTogetherInvite = MutableStateFlow<ListenTogetherInvite?>(null)
    private val listenTogetherInviteFlow = pendingListenTogetherInvite.asStateFlow()
    private val listenTogetherStatusMessage = MutableStateFlow<String?>(null)
    private val listenTogetherStatusFlow = listenTogetherStatusMessage.asStateFlow()
    private val startupSyncWarningCoordinator by lazy {
        StartupSyncWarningCoordinator(
            StartupSyncWarningRepository(applicationContext)
        )
    }
    private var safeModeActive = false

    /** 自定义字体读完之前不撤启动页，免得首屏先用系统字体排一遍再跳一下 */
    private val startupFontReady = AtomicBoolean()
    private val isAutomotive by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE) }
    private var hideTabletNavigationBar = false
    private var currentInterface = AppInterface.Touch
    private var multiWindow by mutableStateOf(false)
    private var navigationBarHidden by mutableStateOf(false)
    private var nowPlayingOrientationState = NowPlayingOrientationState()
    private var temporaryOrientation: Int? = null
    private val refreshRate = WindowRefreshRateController(::applyPreferredHighRefreshRate)

    override fun attachBaseContext(newBase: Context) {
        val localizedContext = LanguageManager.applyLanguage(newBase, refreshPlatformLocales = true)
        super.attachBaseContext(applyOnePlusHighDensityDisplayCorrection(localizedContext))
    }

    private data class StartupSnapshots(
        val settings: BootstrapSettingsSnapshot,
        val theme: ThemePreferenceSnapshot,
        val startDestination: StartDestinationSnapshot?
    )

    /**
     * 在创建界面前选择本次启动的主题和启动页快照，并区分安全模式入口
     * 快照只提供首帧初值，已保存的 Activity 和 Compose 状态继续走原有恢复路径
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        safeModeActive = SafeModeManager.shouldEnterSafeMode(this)
        val startupLoadingStartedAtMs = SystemClock.elapsedRealtime()
        val startup = readStartupSnapshots()
        applyStartupNightMode(startup.theme)
        val startupContentReady = installStartupSplash(startupLoadingStartedAtMs)
        val handedOverState = if (savedInstanceState == null) AppIconHandover.take(intent) else null
        val restoredState = savedInstanceState ?: handedOverState
        super.onCreate(restoredState)
        restoreNowPlayingOrientation(restoredState)
        configureMainWindow(startup)
        followAppIcon(
            justReopened = handedOverState != null,
            finishPendingWork = ::finishExternalAudioImport,
            saveState = { Bundle().also(::onSaveInstanceState) }
        )
        if (safeModeActive) {
            setSafeModeContent(startup.theme)
            return
        }
        setMainContent(startup, startupLoadingStartedAtMs, startupContentReady)
        scheduleStartupSyncIfNeeded()
    }

    private fun readStartupSnapshots(): StartupSnapshots {
        val settings = readBootstrapSettingsSnapshotSync(this)
        val theme = StartupThemeSnapshotProvider.read(
            context = this,
            safeModeActive = safeModeActive
        )
        val startDestination = StartDestinationSnapshotProvider.read(
            context = this,
            safeModeActive = safeModeActive
        )
        return StartupSnapshots(settings, theme, startDestination)
    }

    private fun applyStartupNightMode(startupThemeSnapshot: ThemePreferenceSnapshot) {
        NightModeHelper.applyNightMode(
            followSystemDark = startupThemeSnapshot.followSystemDark,
            forceDark = startupThemeSnapshot.forceDark
        )
    }

    /** 设置读取完成前继续使用系统启动页，避免再显示一个会阻塞首帧的中间页面 */
    private fun installStartupSplash(startupLoadingStartedAtMs: Long): AtomicBoolean {
        val startupContentReady = AtomicBoolean(safeModeActive)
        startupFontReady.set(safeModeActive)
        installSplashScreen().setKeepOnScreenCondition {
            shouldKeepSystemSplash(
                contentReady = startupContentReady.get() && startupFontReady.get(),
                elapsedMillis = SystemClock.elapsedRealtime() - startupLoadingStartedAtMs
            )
        }
        return startupContentReady
    }

    private fun restoreNowPlayingOrientation(savedInstanceState: Bundle?) {
        nowPlayingOrientationState = NowPlayingOrientationState(
            playerOpen = !safeModeActive && savedInstanceState?.getBoolean(STATE_NOW_PLAYING_OPEN) == true,
            portraitRequested = !safeModeActive &&
                savedInstanceState?.getBoolean(STATE_PLAYER_PORTRAIT_REQUESTED) == true
        )
        applyNowPlayingOrientation()
    }

    private fun configureMainWindow(startup: StartupSnapshots) {
        multiWindow = isInMultiWindowMode
        addOnMultiWindowModeChangedListener { multiWindow = it.isInMultiWindowMode }
        refreshRate.onPreferredRate(startup.settings.preferHighRefreshRate)
        observePreferredHighRefreshRate()
        enableNeriEdgeToEdge()
        applyNavigationBarVisibility()
        observeTabletNavigationBarPreference()
        observeInterfaceChoice()
        observeImeDismissal()
        window.applyMainWindowBackground(
            StartupThemeResolver.resolveSnapshotUseDark(
                snapshot = startup.theme,
                systemDark = StartupResourceNightMode.isDark(resources.configuration.uiMode)
            )
        )
    }

    private fun setNeriContent(content: @Composable () -> Unit) {
        setContent {
            CompositionLocalProvider(
                LocalActivity provides this@MainActivity,
                LocalActivityResultRegistryOwner provides this@MainActivity,
                LocalOverscrollFactory provides AdvancedGlassOverscrollFactory,
                LocalOverlayNavigationBarHidden provides navigationBarHidden
            ) {
                ProvideLaidOutWindowInfo(content)
            }
        }
    }

    private fun setSafeModeContent(startupThemeSnapshot: ThemePreferenceSnapshot) {
        setNeriContent {
            val uiDensityScale by settingsRepository.uiDensityScaleFlow
                .collectAsStateWithLifecycle(initialValue = 1.0f)
            AppUiDensityRoot(uiDensityScale) {
                val systemDark = rememberActualSystemDarkTheme()
                val useDark = remember(systemDark) {
                    StartupThemeResolver.resolveSnapshotUseDark(
                        snapshot = startupThemeSnapshot,
                        systemDark = systemDark
                    )
                }
                NeriTheme(useDark = useDark, useDynamic = false) {
                    SideEffect {
                        val controller = WindowInsetsControllerCompat(window, window.decorView)
                        controller.isAppearanceLightStatusBars = !useDark
                        controller.isAppearanceLightNavigationBars = !useDark
                        window.applyMainWindowCaptionAppearance(useLightSystemBarIcons = useDark)
                        window.applyNeriSystemBarTransparency()
                    }
                    SafeModeScreen(
                        onRestoreNormal = ::restoreFromSafeMode
                    )
                }
            }
        }
    }

    private fun setMainContent(
        startup: StartupSnapshots,
        startupLoadingStartedAtMs: Long,
        startupContentReady: AtomicBoolean
    ) {
        setNeriContent {
            MainAppContent(startup, startupLoadingStartedAtMs, startupContentReady)
        }
    }

    /** 语言、密度和主题根节点；启动设置读完后交给 [StartupStageHost] 决定显示哪个阶段 */
    @Composable
    private fun MainAppContent(
        startup: StartupSnapshots,
        startupLoadingStartedAtMs: Long,
        startupContentReady: AtomicBoolean
    ) {
        val startupThemeSnapshot = startup.theme
        // 语言也可能是在系统设置里改的，Activity 不会重建
        val languageChanges by LanguageManager.changes.collectAsStateWithLifecycle()
        var selectedAppLanguage by remember(languageChanges) {
            mutableStateOf(LanguageManager.getCurrentLanguage(this@MainActivity))
        }
        val uiDensityScale by settingsRepository.uiDensityScaleFlow
            .collectAsStateWithLifecycle(initialValue = 1.0f)
        AppUiDensityRoot(uiDensityScale) {
            LocalizedAppContent(language = selectedAppLanguage) {
                val dynamicColor by settingsRepository.dynamicColorFlow.collectAsStateWithLifecycle(
                    initialValue = startupThemeSnapshot.dynamicColor
                )
                val forceDark by settingsRepository.forceDarkFlow.collectAsStateWithLifecycle(
                    initialValue = startupThemeSnapshot.forceDark
                )
                val followSystemDark by settingsRepository.followSystemDarkFlow.collectAsStateWithLifecycle(
                    initialValue = startupThemeSnapshot.followSystemDark
                )
                val customFontPath by settingsRepository.customFontPathFlow.collectAsStateWithLifecycle(
                    initialValue = startupThemeSnapshot.customFontPath
                )
                val customFontState = rememberAppCustomFontState(customFontPath)
                SideEffect { if (!customFontState.loading) startupFontReady.set(true) }
                val startupDisclaimerFlow = remember(settingsRepository) {
                    settingsRepository.disclaimerAcceptedFlow.afterNowPlayingStyle(settingsRepository).catch { error ->
                        NPLogger.w("MainActivity", "启动免责声明状态读取失败，回退到未同意", error)
                        emit(false)
                    }
                }
                val startupOnboardingFlow = remember(settingsRepository) {
                    settingsRepository.startupOnboardingCompletedFlow.catch { error ->
                        NPLogger.w("MainActivity", "启动引导状态读取失败，回退到未完成", error)
                        emit(false)
                    }
                }
                val disclaimerAccepted by startupDisclaimerFlow
                    .collectAsStateWithLifecycle(initialValue = null)
                val startupOnboardingCompleted by startupOnboardingFlow
                    .collectAsStateWithLifecycle(initialValue = null)
                // not saveable: a recreated activity (e.g. locale change) must wait for a fresh read
                var startupSettingsReadTimedOut by remember { mutableStateOf(false) }
                LaunchedEffect(disclaimerAccepted, startupOnboardingCompleted) {
                    if (disclaimerAccepted != null && startupOnboardingCompleted != null) {
                        return@LaunchedEffect
                    }
                    delay(STARTUP_SETTINGS_READ_TIMEOUT_MS.milliseconds)
                    startupSettingsReadTimedOut = true
                }
                var pendingDisclaimerAccepted by rememberSaveable {
                    mutableStateOf(false)
                }
                LaunchedEffect(disclaimerAccepted) {
                    if (disclaimerAccepted == true) {
                        pendingDisclaimerAccepted = false
                    }
                }

                val systemDark = rememberActualSystemDarkTheme()
                val currentResourceDark =
                    StartupResourceNightMode.isDark(resources.configuration.uiMode)
                val nightModeSyncPlan =
                    remember(forceDark, followSystemDark, systemDark, currentResourceDark) {
                        StartupNightModeSyncPlanner.plan(
                            forceDark = forceDark,
                            followSystemDark = followSystemDark,
                            systemDark = systemDark,
                            currentResourceDark = currentResourceDark
                        )
                    }
                val useDark = nightModeSyncPlan.useDark
                val nowPlayingVisibleState = remember { mutableStateOf(false) }
                LaunchedEffect(followSystemDark, forceDark, nightModeSyncPlan) {
                    if (nightModeSyncPlan.shouldApplyNightMode) {
                        NightModeHelper.applyNightMode(
                            followSystemDark = followSystemDark,
                            forceDark = forceDark
                        )
                    }
                }

                CompositionLocalProvider(LocalAppCustomFont provides customFontState) {
                    NeriTheme(useDark = useDark, useDynamic = dynamicColor) {
                        FocusRingRoot {
                            StartupStageHost(
                                startup = startup,
                                startupLoadingStartedAtMs = startupLoadingStartedAtMs,
                                startupContentReady = startupContentReady,
                                disclaimerAccepted = disclaimerAccepted,
                                startupOnboardingCompleted = startupOnboardingCompleted,
                                startupSettingsReadTimedOut = startupSettingsReadTimedOut,
                                pendingDisclaimerAccepted = pendingDisclaimerAccepted,
                                onPendingDisclaimerAcceptedChange = { pendingDisclaimerAccepted = it },
                                useDark = useDark,
                                nowPlayingVisibleState = nowPlayingVisibleState,
                                onLanguageChanged = { selectedAppLanguage = it }
                            )
                        }
                    }
                }
            }
        }
    }

    /** 旋钮、遥控器和键盘都靠它看出焦点在哪；电视和车机界面自己画焦点 */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun FocusRingRoot(content: @Composable BoxScope.() -> Unit) {
        val appInterface = rememberAppInterface()
        SideEffect {
            if (currentInterface != appInterface) applyNavigationBarVisibility(appInterface)
        }
        val touch = appInterface == AppInterface.Touch
        val ring = if (touch) Modifier.focusRing() else Modifier
        val scroll = if (!touch) LocalBringIntoViewSpec.current else rememberKeyScrollSpec()
        CompositionLocalProvider(LocalBringIntoViewSpec provides scroll) {
            Box(Modifier.fillMaxSize().then(ring), propagateMinConstraints = true, content = content)
        }
    }

    /** 播放页开合会切换系统栏图标颜色，单独成一个组合范围，不牵动整个启动宿主 */
    @Composable
    private fun SystemBarIconsEffect(useDark: Boolean, nowPlayingVisibleState: State<Boolean>) {
        val useLightSystemBarIcons = shouldUseLightSystemBarIcons(
            isDarkTheme = useDark,
            isNowPlayingVisible = nowPlayingVisibleState.value
        )
        SideEffect {
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.isAppearanceLightStatusBars = !useLightSystemBarIcons
            controller.isAppearanceLightNavigationBars = !useLightSystemBarIcons
            window.applyMainWindowCaptionAppearance(useLightSystemBarIcons)
            window.applyNeriSystemBarTransparency()
        }
    }

    /**
     * 启动阶段宿主：处理崩溃报告、外部唤起、系统栏和启动阶段切换，
     * 并在阶段之上挂载启动期弹窗
     */
    @Composable
    private fun StartupStageHost(
        startup: StartupSnapshots,
        startupLoadingStartedAtMs: Long,
        startupContentReady: AtomicBoolean,
        disclaimerAccepted: Boolean?,
        startupOnboardingCompleted: Boolean?,
        startupSettingsReadTimedOut: Boolean,
        pendingDisclaimerAccepted: Boolean,
        onPendingDisclaimerAcceptedChange: (Boolean) -> Unit,
        useDark: Boolean,
        nowPlayingVisibleState: MutableState<Boolean>,
        onLanguageChanged: (LanguageManager.Language) -> Unit
    ) {
        val startupScope = rememberStorageSafeScope()
        val clipboardManager = remember {
            getSystemService(ClipboardManager::class.java)
        }
        var pendingStartupCrashReport by remember {
            mutableStateOf<CrashReportStore.PendingCrashReport?>(null)
        }
        val exportCrashReportLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/plain")
        ) { uri: Uri? ->
            val report = pendingStartupCrashReport
                ?: return@rememberLauncherForActivityResult
            uri ?: return@rememberLauncherForActivityResult
            exportStartupCrashReport(startupScope, report, uri)
        }
        var startupCrashReportReadCompleted by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            pendingStartupCrashReport =
                startupCrashReportManager.readPendingReport()
            startupCrashReportReadCompleted = true
        }
        LaunchedEffect(Unit) {
            handleIncomingIntent(intent)
        }
        SystemBarIconsEffect(useDark, nowPlayingVisibleState)

        var playedEntrance by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(Unit) { playedEntrance = true }

        val stage = remember(
            disclaimerAccepted,
            startupOnboardingCompleted,
            pendingDisclaimerAccepted,
            startupSettingsReadTimedOut
        ) {
            StartupStageResolver.resolve(
                disclaimerAccepted = resolveStartupSetting(
                    disclaimerAccepted,
                    startupSettingsReadTimedOut
                ),
                startupOnboardingCompleted = resolveStartupSetting(
                    startupOnboardingCompleted,
                    startupSettingsReadTimedOut
                ),
                pendingDisclaimerAccepted = pendingDisclaimerAccepted
            )
        }
        var hasDisplayedDisclaimer by rememberSaveable { mutableStateOf(false) }
        var previousStartupStage by remember { mutableStateOf<StartupStage?>(null) }
        var showStartupLoadingIndicator by rememberSaveable {
            mutableStateOf(false)
        }
        LaunchedEffect(stage) {
            val elapsedMs = SystemClock.elapsedRealtime() - startupLoadingStartedAtMs
            NPLogger.i("MainActivity", "Startup stage: $stage, elapsedMs=$elapsedMs, settingsTimedOut=$startupSettingsReadTimedOut")
            if (stage == StartupStage.Loading) {
                val remainingMs = (
                        STARTUP_LOADING_INDICATOR_DELAY_MILLIS - elapsedMs
                        ).coerceAtLeast(0L)
                if (remainingMs > 0L) {
                    delay(remainingMs.milliseconds)
                }
                if (stage == StartupStage.Loading) {
                    showStartupLoadingIndicator = shouldShowStartupLoadingIndicator(
                        SystemClock.elapsedRealtime() - startupLoadingStartedAtMs
                    )
                    if (showStartupLoadingIndicator) {
                        startupContentReady.set(true)
                    }
                }
                return@LaunchedEffect
            }
            showStartupLoadingIndicator = false
            if (stage == StartupStage.Disclaimer) {
                hasDisplayedDisclaimer = true
            }
            previousStartupStage = stage
            if (!shouldKeepSystemSplash(stage)) {
                withFrameNanos { }
                startupContentReady.set(true)
                AppStartupWorkGate.markInteractiveContentReady()
            }
        }
        val pendingMobileDataDownloadInterruptionRequest by
        GlobalDownloadManager.mobileDataDownloadInterruptionRequest.collectAsStateWithLifecycle()
        val rootLifecycleOwner = LocalLifecycleOwner.current
        var hasShownTokenWarning by rememberSaveable { mutableStateOf(false) }
        var showTokenWarningDialog by rememberSaveable { mutableStateOf(false) }
        var startupTokenWarningCheckCompleted by remember { mutableStateOf(false) }
        LaunchedEffect(stage, rootLifecycleOwner.lifecycle) {
            if (stage != StartupStage.Main) {
                return@LaunchedEffect
            }
            StartupDownloadRecoveryCoordinator(
                context = this@MainActivity,
                awaitResumed = {
                    while (!rootLifecycleOwner.lifecycle.currentState.isAtLeast(
                            Lifecycle.State.RESUMED
                        )
                    ) {
                        delay(100L.milliseconds)
                    }
                }
            ).requestWhenMainReady()
        }
        LaunchedEffect(stage, rootLifecycleOwner.lifecycle) {
            if (stage != StartupStage.Main) {
                return@LaunchedEffect
            }
            delay(STARTUP_STAGE_CONTENT_DELAY_MILLIS.milliseconds)
            rootLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val warningResult =
                    startupSyncWarningCoordinator.check(hasShownTokenWarning)
                hasShownTokenWarning = warningResult.hasShownWarning

                if (warningResult.showWarning) {
                    NPLogger.d("MainActivity", "显示 GitHub 配置警告")
                    showTokenWarningDialog = true
                }
                startupTokenWarningCheckCompleted = true
            }
        }

        AnimatedContent(
            targetState = stage,
            transitionSpec = { startupStageTransform(playedEntrance = { playedEntrance }) },
            contentKey = ::startupStageContentKey,
            label = "AppStageTransition"
        ) { current ->
            StartupStageContentGate(
                stage = current,
                previousStage = previousStartupStage,
                disclaimerWasShown = hasDisplayedDisclaimer || pendingDisclaimerAccepted
            ) {
                when (current) {
                    StartupStage.Loading -> StartupLoadingPlaceholder(
                        showIndicator = showStartupLoadingIndicator
                    )

                    // 同意使用说明是引导中的一步, 两个阶段共用同一屏, 共享元素和背景不中断
                    StartupStage.Disclaimer, StartupStage.Onboarding -> StartupOnboardingStage(
                        disclaimerAccepted = current == StartupStage.Onboarding,
                        initialUiStyle = startup.theme.uiStyle,
                        onPendingDisclaimerAcceptedChange = onPendingDisclaimerAcceptedChange,
                        onLanguageChanged = onLanguageChanged
                    )

                    StartupStage.Main -> MainStageContent(
                        startup = startup,
                        useDark = useDark,
                        nowPlayingVisibleState = nowPlayingVisibleState,
                        startupDialogsSettled = {
                            startupCrashReportReadCompleted &&
                                startupTokenWarningCheckCompleted &&
                                pendingStartupCrashReport == null &&
                                !showTokenWarningDialog &&
                                pendingMobileDataDownloadInterruptionRequest == null
                        },
                        onLanguageChanged = onLanguageChanged
                    )
                }
            }
        }

        StartupRootDialogs(
            mobileDataRequest = pendingMobileDataDownloadInterruptionRequest,
            showTokenWarningDialog = showTokenWarningDialog,
            onTokenWarningDialogClosed = { showTokenWarningDialog = false },
            pendingStartupCrashReport = pendingStartupCrashReport,
            onCrashReportClosed = { pendingStartupCrashReport = null },
            startupScope = startupScope,
            clipboardManager = clipboardManager,
            exportCrashReport = { report ->
                exportCrashReportLauncher.launchOrShowUnavailable(this@MainActivity, report.file.name)
            }
        )
    }

    /** 启动期挂在阶段之上的弹窗：移动数据下载中断、GitHub 同步配置警告和上次的崩溃报告 */
    @Composable
    private fun StartupRootDialogs(
        mobileDataRequest: MobileDataDownloadInterruptionRequest?,
        showTokenWarningDialog: Boolean,
        onTokenWarningDialogClosed: () -> Unit,
        pendingStartupCrashReport: CrashReportStore.PendingCrashReport?,
        onCrashReportClosed: () -> Unit,
        startupScope: CoroutineScope,
        clipboardManager: ClipboardManager?,
        exportCrashReport: (CrashReportStore.PendingCrashReport) -> Unit
    ) {
        mobileDataRequest?.let { request ->
            MobileDataDownloadInterruptionDialog(
                request = request,
                onContinue = {
                    GlobalDownloadManager.continueDownloadsOnMobileData(
                        this@MainActivity,
                        request
                    )
                },
                onWaitWifi = {
                    GlobalDownloadManager.waitDownloadsForWifi(request)
                },
                onCancelAll = {
                    GlobalDownloadManager.cancelAllDownloadsForMobileData(request)
                }
            )
        }

        if (showTokenWarningDialog) {
            GitHubSyncWarningDialog(
                onConfirm = onTokenWarningDialogClosed,
                onDismissReminder = {
                    onTokenWarningDialogClosed()
                    startupScope.launch {
                        startupSyncWarningCoordinator.dismissReminder()
                    }
                }
            )
        }

        pendingStartupCrashReport?.let { report ->
            StartupCrashReportDialog(
                report = report,
                onCopy = {
                    copyStartupCrashReport(startupScope, clipboardManager, report)
                },
                onExport = {
                    exportCrashReport(report)
                },
                onClose = {
                    startupCrashReportManager.clearPendingReport()
                    onCrashReportClosed()
                }
            )
        }
    }

    private fun exportStartupCrashReport(
        scope: CoroutineScope,
        report: CrashReportStore.PendingCrashReport,
        destination: Uri
    ) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                startupCrashReportManager.exportReport(
                    reportFile = report.file,
                    destination = destination
                )
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    AppFeedback.show(
                        context = this@MainActivity,
                        message = getString(AppR.string.log_exported)
                    )
                }
            }.onFailure { error ->
                NPLogger.w("MainActivity", "Crash report export failed: ${report.file.name}", error)
                withContext(Dispatchers.Main) {
                    AppFeedback.show(
                        context = this@MainActivity,
                        message = getString(AppR.string.log_export_failed, resources.describeFailure(error)),
                        duration = SnackbarDuration.Long
                    )
                }
            }
        }
    }

    private fun copyStartupCrashReport(
        scope: CoroutineScope,
        clipboardManager: ClipboardManager?,
        report: CrashReportStore.PendingCrashReport
    ) {
        scope.launch(Dispatchers.IO) {
            val fullContent =
                startupCrashReportManager.readFullReport(report.file)
                    ?: report.previewContent
            withContext(Dispatchers.Main) {
                if (fullContent.isNotBlank()) {
                    val messageRes = when (
                        val result =
                            clipboardManager?.copyPlainTextSafely(
                                label = "crash_report",
                                text = fullContent
                            )
                    ) {
                        is ClipboardCopyResult.Copied -> if (result.wasTruncated) {
                            CoreCommonR.string.toast_copy_truncated
                        } else {
                            AppR.string.log_copied
                        }

                        ClipboardCopyResult.TransactionTooLarge,
                        null -> CoreCommonR.string.toast_copy_failed
                    }
                    AppFeedback.show(
                        context = this@MainActivity,
                        message = getString(messageRes)
                    )
                } else {
                    AppFeedback.show(
                        context = this@MainActivity,
                        message = getString(AppR.string.log_cannot_read)
                    )
                }
            }
        }
    }

    @Composable
    private fun StartupOnboardingStage(
        disclaimerAccepted: Boolean,
        initialUiStyle: UiStyle,
        onPendingDisclaimerAcceptedChange: (Boolean) -> Unit,
        onLanguageChanged: (LanguageManager.Language) -> Unit
    ) {
        val scope = rememberCoroutineScope()
        val acceptDisclaimer: () -> Unit = {
            onPendingDisclaimerAcceptedChange(true)
            scope.launch {
                runCatching {
                    settingsRepository.setDisclaimerAccepted(
                        true
                    )
                }.onFailure { error ->
                    onPendingDisclaimerAcceptedChange(false)
                    NPLogger.e(
                        "MainActivity",
                        "accept disclaimer failed",
                        error
                    )
                }
            }
        }
        val appInterface = rememberAppInterface()
        if (appInterface != AppInterface.Touch) {
            BigWelcomePage(disclaimerAccepted, acceptDisclaimer, onLanguageChanged) { AppBigScreenCanvas(appInterface.isCar, it) }
            return
        }
        StartupOnboardingScreen(
            disclaimerAccepted = disclaimerAccepted,
            onAcceptDisclaimer = acceptDisclaimer,
            initialUiStyle = initialUiStyle,
            onLanguageChanged = onLanguageChanged
        )
    }

    /**
     * 主界面阶段：播放器与一起听的弹窗和事件监听、[NeriApp] 本体，以及排在全局弹窗之后的启动提示
     *
     * @param startupDialogsSettled 在本阶段的组合中读取，崩溃报告、同步警告等启动弹窗都处理完才返回 true
     */
    @Composable
    private fun MainStageContent(
        startup: StartupSnapshots,
        useDark: Boolean,
        nowPlayingVisibleState: MutableState<Boolean>,
        startupDialogsSettled: () -> Boolean,
        onLanguageChanged: (LanguageManager.Language) -> Unit
    ) {
        // 弹窗状态管理和事件监听
        var showDialog by remember { mutableStateOf(false) }
        var dialogMessage by remember { mutableStateOf("") }
        var usbExclusiveBlockedMessage by remember { mutableStateOf<String?>(null) }
        val storagePermissionPromptState = remember { StoragePermissionPromptState() }
        var showErrorDialog by remember { mutableStateOf(false) }
        var errorTitle by remember { mutableStateOf("") }
        var errorMessage by remember { mutableStateOf("") }
        val lifecycleOwner = LocalLifecycleOwner.current
        val scope = rememberStorageSafeScope()
        val loudPlaybackConfirmation by PlayerManager
            .usbExclusiveLoudPlaybackConfirmationFlow
            .collectAsStateWithLifecycle()
        val mixedPlaybackNotice by MixedPlaybackNotice.pending.collectAsStateWithLifecycle()
        var joiningInvite by remember { mutableStateOf(false) }
        val pendingInvite by listenTogetherInviteFlow.collectAsStateWithLifecycle()
        val listenTogetherStatus by listenTogetherStatusFlow.collectAsStateWithLifecycle()
        val listenTogetherSessionState by AppContainer.listenTogetherSessionManager.sessionState
            .collectAsStateWithLifecycle()
        val listenTogetherRoomState by AppContainer.listenTogetherSessionManager.roomState
            .collectAsStateWithLifecycle()
        val isListenTogetherRoomActive =
            !listenTogetherSessionState.roomId.isNullOrBlank()
        val effectiveListenTogetherStatus = when {
            joiningInvite -> getString(CoreCommonR.string.listen_together_status_joining)
            !listenTogetherStatus.isNullOrBlank() -> listenTogetherStatus
            isListenTogetherRoomActive &&
                    listenTogetherSessionState.connectionState == ListenTogetherConnectionState.CONNECTING ->
                getString(CoreCommonR.string.listen_together_status_syncing)

            isListenTogetherRoomActive -> getString(CoreCommonR.string.listen_together_status_active)
            else -> null
        }
        val showLeaveListenTogetherAction =
            isListenTogetherRoomActive &&
                    shouldOfferListenTogetherLeaveAction(
                        dialogMessage
                    )
        val dlnaCastState by DlnaCastManager.castStateFlow
            .collectAsStateWithLifecycle()
        val blockedReport = dlnaCastState.qualityReport
        val blockedDeviceUdn = dlnaCastState.activeDevice?.udn
        val showAllowDlnaLossyAction =
            dlnaCastState.isCastingActive &&
                    blockedReport?.strictLosslessBlocked == true &&
                    blockedDeviceUdn != null &&
                    dialogMessage == blockedReport.blockReason

        // 初始化异常处理器事件监听
        LaunchedEffect(Unit) {
            ExceptionHandler.errorEvents.collect { event ->
                errorTitle = event.title
                errorMessage = event.message
                showErrorDialog = true
            }
        }

        LaunchedEffect(lifecycleOwner.lifecycle) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                PlayerManager.playerEventFlow.collect { event ->
                    when (val presentation = playerEventPresentation(event)) {
                        is PlayerEventPresentation.Dialog -> {
                            dialogMessage = presentation.message
                            showDialog = true
                        }

                        is PlayerEventPresentation.UsbExclusiveBlocked ->
                            usbExclusiveBlockedMessage = presentation.message
                        is PlayerEventPresentation.ModDialog -> presentation.show(AppContainer.mods)
                        is PlayerEventPresentation.Notice -> presentation.show(this@MainActivity, AppContainer.mods)

                        is PlayerEventPresentation.StoragePermission ->
                            storagePermissionPromptState.offerFromEvent(
                                this@MainActivity,
                                presentation.event
                            )
                    }
                }
            }
        }

        ListenTogetherSessionEffects(
            sessionState = listenTogetherSessionState,
            roomState = listenTogetherRoomState,
            isRoomActive = isListenTogetherRoomActive,
            effectiveStatus = effectiveListenTogetherStatus
        )

        loudPlaybackConfirmation?.let { confirmation ->
            UsbExclusiveLoudPlaybackDialog(confirmation)
        }

        StoragePermissionStartupAudit(storagePermissionPromptState)
        StoragePermissionLostDialogHost(storagePermissionPromptState)

        if (showDialog) {
            PlaybackHintDialog(
                message = dialogMessage,
                dismissAction = when {
                    showLeaveListenTogetherAction ->
                        PlaybackHintDismissAction.LeaveListenTogetherRoom

                    showAllowDlnaLossyAction -> PlaybackHintDismissAction.AllowDlnaLossy(
                        deviceUdn = blockedDeviceUdn,
                        songKey = blockedReport.songKey
                    )

                    else -> null
                },
                onDismiss = { showDialog = false }
            )
        }

        usbExclusiveBlockedMessage?.let { message ->
            UsbExclusiveBlockedDialog(
                message = message,
                playing = PlayerManager.isPlayingFlow.collectAsState().value,
                onContinueOnSystemOutput = {
                    usbExclusiveBlockedMessage = null
                    continueWithoutUsbExclusive(scope)
                },
                onDismiss = { usbExclusiveBlockedMessage = null }
            )
        }

        if (mixedPlaybackNotice) {
            MixedPlaybackNoticeDialog(
                onTurnOff = {
                    MixedPlaybackNotice.dismiss()
                    scope.launch { AppContainer.settingsRepo.setAllowMixedPlayback(false) }
                },
                onDismiss = MixedPlaybackNotice::dismiss
            )
        }

        // 异常错误弹窗
        pendingInvite?.let { invite ->
            ListenTogetherInviteDialog(
                invite = invite,
                joining = joiningInvite,
                onJoin = {
                    scope.launch {
                        joiningInvite = true
                        try {
                            joinListenTogetherInvite(invite)
                        } catch (error: Throwable) {
                            if (error !is CancellationException) NPLogger.w("MainActivity", "Join listen together invite failed", error)
                            updateListenTogetherStatus(null)
                            dialogMessage = listenTogetherDisplayMessage(resources.describeFailure(error))
                            showDialog = true
                        } finally {
                            joiningInvite = false
                        }
                    }
                },
                onCancel = { clearPendingListenTogetherInvite() }
            )
        }

        if (showErrorDialog) {
            AppErrorDialog(
                title = errorTitle,
                message = errorMessage,
                onDismiss = { showErrorDialog = false }
            )
        }

        val externalStartupDialogsAvailable = startupDialogsSettled() &&
            !showDialog && !showErrorDialog && usbExclusiveBlockedMessage == null &&
            pendingInvite == null && loudPlaybackConfirmation == null && !mixedPlaybackNotice
        val pressure = rememberSystemPowerPressure()
        LaunchedEffect(pressure.reduceOptionalEffects) {
            refreshRate.onPowerPressure(pressure.reduceOptionalEffects)
        }
        CompositionLocalProvider(
            LocalSystemPowerPressure provides pressure,
            LocalNowPlayingInteraction provides refreshRate::onInteraction
        ) {
            MainStageApp(
                startup = startup,
                useDark = useDark,
                nowPlayingVisibleState = nowPlayingVisibleState,
                externalStartupDialogsAvailable = externalStartupDialogsAvailable,
                onLanguageChanged = onLanguageChanged
            )
        }
    }

    /**
     * [NeriApp] 本体，以及排在应用内全局弹窗之后的启动提示
     * 播放页可见性同步到窗口底色、屏幕方向和刷新率策略
     */
    @Composable
    private fun MainStageApp(
        startup: StartupSnapshots,
        useDark: Boolean,
        nowPlayingVisibleState: MutableState<Boolean>,
        externalStartupDialogsAvailable: Boolean,
        onLanguageChanged: (LanguageManager.Language) -> Unit
    ) {
        var appGlobalDialogVisible by remember { mutableStateOf(true) }
        var appUpdatePromptAllowed by remember { mutableStateOf(false) }
        ModContentHost { NeriApp(
            initialThemeSnapshot = startup.theme,
            initialStartDestinationSnapshot =
                startup.startDestination,
            launcherShortcutRequestFlow = launcherShortcutRequestFlow,
            onLauncherShortcutRequestConsumed =
                ::clearLauncherShortcutRequest,
            onIsDarkChanged = { isDark ->
                // 主题切换时保留窗口底色与内容主题一致
                window.applyMainWindowBackground(isDark || nowPlayingVisibleState.value)
            },
            onNowPlayingVisibilityChanged = { visible ->
                nowPlayingVisibleState.value = visible
                window.applyMainWindowBackground(useDark || visible)
                refreshRate.onPlayerVisible(visible)
            },
            onNowPlayingOpenChanged = { open ->
                nowPlayingOrientationState =
                    nowPlayingOrientationState.onPlayerOpenChanged(open)
                applyNowPlayingOrientation()
            },
            // 分屏窗口不能决定屏幕方向，和车机一样直接收起播放页
            onPhoneLandscapeBack = phoneLandscapeBack(rememberUsesPhonePortraitLock(), multiWindow, ::returnPlayerToPortrait),
            onGlobalDialogVisibilityChanged = {
                appGlobalDialogVisible = it
            },
            canShowGlobalDialogs = externalStartupDialogsAvailable &&
                appGlobalDialogVisible,
            onLanguageChanged = onLanguageChanged,
            // 更新提醒出现在应用就绪之后，放进应用主题才能用上用户的主题色和界面风格
            themedOverlay = {
                StartupAppUpdatePrompt(canShowDialog = appUpdatePromptAllowed)
                ModProposalHost()
                ModAskHost()
                ModMenuOverlay()
            }
        ) }
        val startupDialogsAvailable = externalStartupDialogsAvailable &&
            !appGlobalDialogVisible
        val debugBuildWarningPending = startupDebugBuildWarningPrompt(
            canShowDialog = startupDialogsAvailable
        )
        // 电视和车机界面有自己的样子，不问手机界面换不换新样式
        val previewThemePromptPending = rememberAppInterface() == AppInterface.Touch && startupPreviewThemePrompt(
            canShowDialog = startupDialogsAvailable && !debugBuildWarningPending
        )
        StartupSyncUpgradePrompt(
            canShowDialog = startupDialogsAvailable &&
                !debugBuildWarningPending && !previewThemePromptPending
        )
        val appUpdatePromptReady = startupDialogsAvailable &&
            !debugBuildWarningPending && !previewThemePromptPending
        SideEffect { appUpdatePromptAllowed = appUpdatePromptReady }
    }

    /** 一起听会话变化时同步状态提示，房间结束后清理邀请缓存，房间通知按版本去重后提示 */
    @Composable
    private fun ListenTogetherSessionEffects(
        sessionState: ListenTogetherSessionState,
        roomState: ListenTogetherRoomState?,
        isRoomActive: Boolean,
        effectiveStatus: String?
    ) {
        var hadActiveListenTogetherRoom by rememberSaveable {
            mutableStateOf(
                false
            )
        }
        var lastShownListenTogetherNotice by rememberSaveable {
            mutableStateOf<String?>(
                null
            )
        }

        LaunchedEffect(
            sessionState.roomId,
            sessionState.connectionState
        ) {
            updateListenTogetherStatus(
                when {
                    sessionState.roomId.isNullOrBlank() -> null
                    sessionState.connectionState == ListenTogetherConnectionState.CONNECTING ->
                        getString(CoreCommonR.string.listen_together_status_syncing)

                    else -> getString(CoreCommonR.string.listen_together_status_active)
                }
            )
        }

        LaunchedEffect(isRoomActive) {
            when {
                isRoomActive -> hadActiveListenTogetherRoom =
                    true

                hadActiveListenTogetherRoom -> {
                    clearListenTogetherInviteCache()
                    hadActiveListenTogetherRoom = false
                }
            }
        }

        LaunchedEffect(effectiveStatus) {
            effectiveStatus?.let(::showListenTogetherStatusFeedback)
        }

        LaunchedEffect(
            sessionState.roomNotice,
            roomState?.version
        ) {
            val notice = sessionState.roomNotice
                ?: return@LaunchedEffect
            val displayNotice = listenTogetherDisplayMessage(notice)
            if (displayNotice.isBlank()) {
                return@LaunchedEffect
            }
            val noticeKey =
                "${roomState?.version ?: -1L}:$notice"
            if (lastShownListenTogetherNotice == noticeKey) {
                return@LaunchedEffect
            }
            lastShownListenTogetherNotice = noticeKey
            // 已本地化的文案含昵称，再解析会把昵称里的 unauthorized 等词当成错误码
            AppFeedback.showToast(context = this@MainActivity, message = displayNotice)
        }
    }

    /** 邀请地址只服务于这次入房；失败时抛出原始异常，由调用方转成提示 */
    private suspend fun joinListenTogetherInvite(invite: ListenTogetherInvite) {
        val preferences = AppContainer.listenTogetherPreferences
        val sessionManager = AppContainer.listenTogetherSessionManager
        updateListenTogetherStatus(
            getString(CoreCommonR.string.listen_together_status_joining)
        )
        val savedBaseUrlInput =
            preferences.workerBaseUrlInputFlow.first()
        val savedBaseUrl =
            preferences.workerBaseUrlFlow.first()
        preferences.requireConfirmedServer(invite.baseUrl, savedBaseUrlInput, savedBaseUrl)
        val baseUrl =
            resolveListenTogetherInviteJoinBaseUrl(
                invite = invite,
                savedBaseUrlInput = savedBaseUrlInput,
                savedBaseUrl = savedBaseUrl
            )
        NPLogger.i("MainActivity", "Joining listen together room from invite: usesSavedServer=${baseUrl == savedBaseUrl}")
        val userUuid = preferences.getOrCreateUserUuid()
        val nickname =
            preferences.getOrCreateNickname()
        // 邀请地址只服务于这次入房, 不在用户未察觉时改写默认服务器
        updateListenTogetherStatus(
            getString(CoreCommonR.string.listen_together_status_syncing)
        )
        sessionManager.joinRoom(
            baseUrl = baseUrl,
            roomId = invite.roomId,
            userUuid = userUuid,
            nickname = nickname,
            joinSecret = invite.joinSecret
        )
        sessionManager.connectWebSocket()
        clearHandledListenTogetherInvite(invite)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        // 旋转只更新现有 Compose 页面，保留底层内容和返回层级
        super.onConfigurationChanged(newConfig)
        applyNowPlayingOrientation()
        applyNavigationBarVisibility()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_NOW_PLAYING_OPEN, nowPlayingOrientationState.playerOpen)
        outState.putBoolean(STATE_PLAYER_PORTRAIT_REQUESTED, nowPlayingOrientationState.portraitRequested)
        super.onSaveInstanceState(outState)
    }

    override fun setTemporaryOrientation(orientation: Int?) {
        temporaryOrientation = orientation
        applyNowPlayingOrientation()
    }

    @Composable
    private fun rememberUsesPhonePortraitLock(): Boolean {
        val configuration = LocalConfiguration.current
        return remember(configuration) { usesPhonePortraitLock() }
    }

    private fun returnPlayerToPortrait() {
        nowPlayingOrientationState = nowPlayingOrientationState.returnToPortrait()
        applyNowPlayingOrientation()
    }

    private fun applyNowPlayingOrientation() {
        // 临时方向优先，否则手机竖屏锁会在转屏后的配置回调里把它改回去
        val orientation = resolveActivityOrientation(
            policyOrientation = nowPlayingOrientationState.requestedOrientation(
                orientationPolicySmallestWidthDp(),
                resources.configuration.uiMode,
                isLandscapeDevice(),
                // 安全模式的页面只有手机那一套，不跟着横过来
                if (safeModeActive) InterfaceChoice.Auto else DeviceInterface.chosen(this)
            ),
            temporaryOrientation = temporaryOrientation
        )
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    /** 换界面时马上跟着转屏，换回手机界面时恢复竖屏 */
    private fun observeInterfaceChoice() {
        lifecycleScope.launch { DeviceInterface.choice(this@MainActivity).collect { applyNowPlayingOrientation() } }
    }

    private fun observeTabletNavigationBarPreference() {
        if (safeModeActive) return
        // 在本机偏好读出前始终保留导航栏，避免启动时短暂隐藏车机操作栏
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsRepository.settingFlow(AutoSettingsSchema.general.hideTabletNavigationBar).collect { enabled ->
                    if (hideTabletNavigationBar != enabled) {
                        hideTabletNavigationBar = enabled
                        applyNavigationBarVisibility()
                    }
                }
            }
        }
    }

    private fun applyNavigationBarVisibility(appInterface: AppInterface = currentInterface) {
        window.applyNeriSystemBarTransparency()
        val configuration = resources.configuration
        val hideTablet = shouldHideTabletNavigationBar(
            smallestScreenWidthDp = configuration.smallestScreenWidthDp,
            isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            safeModeActive = safeModeActive,
            hideRequested = hideTabletNavigationBar,
            uiMode = configuration.uiMode,
            isAutomotive = isAutomotive
        )
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        navigationBarHidden = controller.applyMainSystemBars(appInterface, currentInterface, hideTablet)
        currentInterface = appInterface
    }

    private fun observeImeDismissal() {
        var imeVisible = false
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, insets ->
            val wasImeVisible = imeVisible
            imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            // 同窗口键盘关闭不一定改变焦点，只在关闭转换后恢复导航策略
            if (wasImeVisible && !imeVisible) {
                view.post {
                    if (!isDestroyed && hasWindowFocus()) applyNavigationBarVisibility()
                }
            }
            ViewCompat.onApplyWindowInsets(view, insets)
        }
    }

    private fun restoreFromSafeMode() {
        SafeModeManager.databaseProblem(this, recheck = true)?.let { problem ->
            AppFeedback.show(context = this, message = getString(safeModeReason(problem)), duration = SnackbarDuration.Long)
            return
        }
        runCatching {
            SafeModeRecoveryCoordinator(
                initializeNormalComponents = {
                    (application as? NeriPlayerApplication)?.initializeNormalComponents()
                },
                restoreNormalStartup = {
                    SafeModeManager.restoreNormalStartup(this)
                }
            ).restore()
            val restartIntent = Intent(this, AppHostActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivity(restartIntent)
            finish()
        }.onFailure { error ->
            NPLogger.e("MainActivity", "Leave safe mode failed", error)
            AppFeedback.show(
                context = this,
                message = getString(AppR.string.safe_mode_restore_failed, resources.describeFailure(error)),
                duration = SnackbarDuration.Long
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (safeModeActive) {
            NPLogger.i("MainActivity", "Intent ignored in safe mode: ${describeIncomingIntent(intent)}")
            return
        }
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        applyNavigationBarVisibility()
        refreshRate.onResumed(true)
        if (safeModeActive) {
            return
        }
        AppContainer.listenTogetherSessionManager.onApplicationForegrounded()
        lifecycleScope.launch { AppContainer.neteaseFavoriteSync.refresh() }
        lifecycleScope.launch { AppContainer.serverFavoriteSync.refresh() }
        AppContainer.launchPlaylistSourceSync { requestForegroundAutoSync() }
        startPendingExternalAudioServiceIfNeeded()
    }

    override fun onPause() {
        super.onPause()
        refreshRate.onResumed(false)
    }

    override fun onStop() {
        if (!safeModeActive) {
            PlayerManager.flushPlaybackStatsAsync("activity_stop")
            AppContainer.listenTogetherSessionManager.onApplicationBackgrounded()
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyNavigationBarVisibility()
        if (safeModeActive) {
            return
        }
        if (hasFocus) {
            startPendingExternalAudioServiceIfNeeded()
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        NPLogger.d("MainActivity", "Incoming intent: ${describeIncomingIntent(intent)}")
        if (handleLauncherShortcutIntent(intent) || handleListenTogetherInviteIntent(intent)) return
        handleExternalAudioIntent(intent)
    }

    /** 邀请链接带加入密钥，文件地址带目录名，只留来源和类型；不读 extras，外部应用的自定义对象解包可能抛错 */
    private fun describeIncomingIntent(intent: Intent?): String =
        "action=${intent?.action}, type=${intent?.type}, data=${intent?.data?.let { "${it.scheme}://${it.authority}" }}, " +
            "clipItems=${intent?.clipData?.itemCount ?: 0}"

    private fun handleLauncherShortcutIntent(intent: Intent?): Boolean {
        val action = launcherShortcutActionFromIntentAction(intent?.action) ?: return false
        NPLogger.i("MainActivity", "Launcher shortcut requested: $action")
        pendingLauncherShortcutRequest.value = LauncherShortcutRequest(token = ++launcherShortcutRequestToken, action = action)
        setIntent(Intent(this, AppHostActivity::class.java))
        return true
    }

    private fun clearLauncherShortcutRequest(request: LauncherShortcutRequest) {
        if (pendingLauncherShortcutRequest.value?.token == request.token) {
            pendingLauncherShortcutRequest.value = null
        }
    }

    private fun handleListenTogetherInviteIntent(intent: Intent?): Boolean {
        val invite = parseListenTogetherInvite(intent?.data) ?: return false
        presentListenTogetherInvite(invite)
        setIntent(Intent(this, AppHostActivity::class.java))
        return true
    }

    private fun clearPendingListenTogetherInvite() {
        pendingListenTogetherInvite.value = null
    }

    private fun clearHandledListenTogetherInvite(invite: ListenTogetherInvite) {
        pendingListenTogetherInvite.update { pending -> pendingInviteAfterJoin(pending, invite) }
    }

    private fun clearListenTogetherInviteCache() {
        clearPendingListenTogetherInvite()
    }

    private fun startPendingExternalAudioServiceIfNeeded() {
        val pendingStart = pendingExternalAudioServiceStart ?: return
        if (
            !canUseDirectPlaybackServiceStart(
                isFinishing = isFinishing,
                isDestroyed = isDestroyed,
                lifecycleState = lifecycle.currentState,
                hasWindowFocus = hasWindowFocus()
            )
        ) {
            return
        }
        if (pendingStart.requestToken != externalAudioRequestToken) {
            pendingExternalAudioServiceStart = null
            return
        }
        val started = AudioPlayerService.startSyncService(
            this,
            pendingStart.source,
            forceForeground = pendingStart.forceForeground
        )
        if (started) {
            NPLogger.d(
                "MainActivity",
                "Retried audio service start after activity resumed: source=${pendingStart.source}"
            )
            pendingExternalAudioServiceStart = null
        }
    }

    private fun scheduleExternalAudioMetadataHydration(
        requestToken: Long,
        quickSong: moe.ouom.neriplayer.data.model.SongItem
    ) {
        externalAudioMetadataHydrationJob?.cancel()
        externalAudioMetadataHydrationJob = lifecycleScope.launch {
            delay(1200L.milliseconds)
            if (requestToken != externalAudioRequestToken) {
                return@launch
            }
            val detailedSong = withContext(Dispatchers.IO) {
                runCatching {
                    LocalMediaSupport.inspect(this@MainActivity, quickSong)
                        ?.let(LocalMediaSupport::toSongItem)
                }.getOrElse {
                    NPLogger.fallback("MainActivity", "External audio metadata hydration skipped: songId=${quickSong.id}", it)
                    null
                }
            } ?: return@launch
            if (requestToken != externalAudioRequestToken) {
                return@launch
            }
            PlayerManager.hydrateSongMetadata(
                originalSong = quickSong,
                updatedSong = LocalAudioImportManager.mergeImportedSongMetadata(
                    quickSong = quickSong,
                    detailedSong = detailedSong
                )
            )
        }
    }

    private fun updateListenTogetherStatus(message: String?) {
        listenTogetherStatusMessage.value = message
    }

    private fun showListenTogetherStatusFeedback(message: String) {
        val displayMessage = listenTogetherDisplayMessage(message)
        if (displayMessage.isBlank()) return
        AppFeedback.showToast(
            context = this,
            message = displayMessage
        )
    }

    private fun scheduleStartupSyncIfNeeded() {
        val appContext = applicationContext
        AppContainer.launchBackgroundIo {
            StartupSyncScheduler(
                context = appContext,
                ioDispatcher = Dispatchers.IO
            ).scheduleIfNeeded()
        }
    }

    private fun presentListenTogetherInvite(invite: ListenTogetherInvite) {
        val currentRoomId = AppContainer.listenTogetherSessionManager.sessionState.value.roomId?.let(::normalizeListenTogetherRoomId)
        if (currentRoomId != null && currentRoomId == invite.roomId) {
            NPLogger.i("MainActivity", "Listen together invite ignored: already in this room")
            return
        }
        if (pendingListenTogetherInvite.value?.signature == invite.signature) return
        pendingListenTogetherInvite.value = invite
    }

    private fun handleExternalAudioIntent(intent: Intent?) {
        val action = intent?.action ?: return
        val uriList: List<Uri> = when (action) {
            Intent.ACTION_VIEW -> intent.data?.let(::listOf) ?: emptyList()
            Intent.ACTION_SEND -> getSharedSingleUri(intent)?.let(::listOf) ?: emptyList()
            Intent.ACTION_SEND_MULTIPLE -> getSharedMultipleUris(intent)
            else -> emptyList()
        }
        if (uriList.isEmpty()) return

        externalAudioImportJob?.cancel()
        externalAudioMetadataHydrationJob?.cancel()
        val requestToken = ++externalAudioRequestToken
        pendingExternalAudioServiceStart = null
        setIntent(Intent(this, AppHostActivity::class.java))

        externalAudioImportJob = lifecycleScope.launch {
            try {
                val result = LocalAudioImportManager.importExternalSongs(this@MainActivity, uriList)
                if (requestToken != externalAudioRequestToken) {
                    return@launch
                }
                if (result.songs.isNotEmpty()) {
                    PlayerPreloadedInitializer(application).initialize()
                    if (requestToken != externalAudioRequestToken) {
                        return@launch
                    }
                    PlayerManager.playPlaylist(result.songs, startIndex = 0)
                    result.songs.firstOrNull()?.let { firstSong ->
                        scheduleExternalAudioMetadataHydration(requestToken, firstSong)
                    }
                    // 让播放状态和 mini player 先稳定一帧，再拉起前台服务
                    delay(16L.milliseconds)
                    if (requestToken != externalAudioRequestToken) {
                        return@launch
                    }
                    NPLogger.d("MainActivity", "Starting audio service after external audio import")
                    val serviceStarted = AudioPlayerService.startSyncService(
                        this@MainActivity,
                        "external_audio_import",
                        forceForeground = true
                    )
                    if (!serviceStarted) {
                        pendingExternalAudioServiceStart = PendingAudioServiceStart(
                            requestToken = requestToken,
                            source = "external_audio_import",
                            forceForeground = true
                        )
                        NPLogger.w("MainActivity", "Deferred audio service start until activity is resumed")
                    }
                }
            } catch (_: CancellationException) {
                // 只保留最新一次外部唤起请求
            }
        }
    }

    /** 换图标可能要重开主界面，原始 Intent 已经清掉，导入和前台服务要在当前实例里做完 */
    private suspend fun finishExternalAudioImport() {
        while (true) {
            val running = listOfNotNull(externalAudioImportJob, externalAudioMetadataHydrationJob).firstOrNull(Job::isActive) ?: break
            running.join()
        }
        startPendingExternalAudioServiceIfNeeded()
    }

    override fun onDestroy() {
        if (!safeModeActive) {
            PlayerManager.flushPlaybackStatsAsync("activity_destroy")
        }
        externalAudioImportJob?.cancel()
        externalAudioMetadataHydrationJob?.cancel()
        super.onDestroy()
        ExceptionHandler.cleanup()
    }

    private fun observePreferredHighRefreshRate() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    settingsRepository.preferHighRefreshRateFlow.collect(refreshRate::onPreferredRate)
                }
                // 系统边缘返回可以绕过窗口触摸分发，在手势开始时先恢复刷新率
                navigationEventDispatcher.transitionState.collect { transition ->
                    refreshRate.onBackGesture(transition is NavigationEventTransitionState.InProgress)
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> refreshRate.onTouch(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> refreshRate.onTouch(false)
        }
        return super.dispatchTouchEvent(ev)
    }

    @Suppress("DEPRECATION")
    private fun getSharedSingleUri(intent: Intent): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    @Suppress("DEPRECATION")
    private fun getSharedMultipleUris(intent: Intent): List<Uri> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }
    }
}

/* --------------------- 统一主题 --------------------- */

@Composable
fun NeriTheme(
    useDark: Boolean,
    useDynamic: Boolean,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        useDynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        else -> {
            if (useDark) darkColorScheme() else lightColorScheme()
        }
    }
    val customFontFamily = LocalAppCustomFont.current.fontFamily
    val typography = remember(customFontFamily) {
        Typography().withFontFamily(customFontFamily)
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = typography,
        content = content
    )
}

internal fun resolveStartupSetting(value: Boolean?, readTimedOut: Boolean): Boolean? {
    return value ?: false.takeIf { readTimedOut }
}

internal fun AnimatedContentTransitionScope<StartupStage>.startupStageTransform(
    playedEntrance: () -> Boolean
): ContentTransform {
    val enter = fadeIn(
        animationSpec = tween(420, easing = FastOutSlowInEasing)
    ) + scaleIn(
        initialScale = 0.97f,
        animationSpec = tween(560, easing = FastOutSlowInEasing)
    ) + slideInVertically(
        animationSpec = tween(
            durationMillis = STARTUP_STAGE_ENTER_DURATION_MILLIS,
            easing = FastOutSlowInEasing
        ),
        initialOffsetY = { fullHeight ->
            if (playedEntrance()) fullHeight / 7 else fullHeight / 16
        }
    )

    val exit = fadeOut(
        animationSpec = tween(300, easing = FastOutSlowInEasing)
    ) + scaleOut(
        targetScale = 1.015f,
        animationSpec = tween(420, easing = FastOutSlowInEasing)
    ) + slideOutVertically(
        animationSpec = tween(
            durationMillis = 420,
            easing = FastOutSlowInEasing
        ),
        targetOffsetY = { -it / 14 }
    )

    return enter togetherWith exit using SizeTransform(clip = false)
}

@Composable
private fun StartupLoadingPlaceholder(showIndicator: Boolean) {
    if (showIndicator) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator()
        }
    } else {
        Box(modifier = Modifier.fillMaxSize())
    }
}

/** 入房期间用户可能又打开了另一个邀请，只清掉本次处理的那份，后到的留给用户确认 */
internal fun pendingInviteAfterJoin(
    pending: ListenTogetherInvite?,
    joined: ListenTogetherInvite
): ListenTogetherInvite? = pending?.takeUnless { it.signature == joined.signature }
