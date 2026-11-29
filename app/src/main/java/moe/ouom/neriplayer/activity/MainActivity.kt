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

import moe.ouom.neriplayer.data.sync.mapping.toSongItem
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import moe.ouom.neriplayer.data.settings.appearance.UiDensityScalePreference
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.NeriPlayerApplication
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveLoudPlaybackRisk
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveLoudnessPeakSource
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveOutputDeviceClass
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
import moe.ouom.neriplayer.core.startup.logging.StartupLogInitializer
import moe.ouom.neriplayer.core.startup.player.PlayerPreloadedInitializer
import moe.ouom.neriplayer.core.startup.safemode.SafeModeRecoveryCoordinator
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.bootstrap.readBootstrapSettingsSnapshotSync
import moe.ouom.neriplayer.core.startup.sync.StartupSyncScheduler
import moe.ouom.neriplayer.core.startup.sync.StartupSyncWarningCoordinator
import moe.ouom.neriplayer.core.startup.sync.StartupSyncWarningRepository
import moe.ouom.neriplayer.core.startup.theme.StartupNightModeSyncPlanner
import moe.ouom.neriplayer.core.startup.theme.StartupResourceNightMode
import moe.ouom.neriplayer.core.startup.theme.StartupThemeResolver
import moe.ouom.neriplayer.core.startup.navigation.StartDestinationSnapshotProvider
import moe.ouom.neriplayer.core.startup.theme.StartupThemeSnapshotProvider
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherInvite
import moe.ouom.neriplayer.api.ltw.reconnect.LISTEN_TOGETHER_RECONNECT_EXHAUSTED_REASON
import moe.ouom.neriplayer.data.ltw.validation.normalizeListenTogetherRoomId
import moe.ouom.neriplayer.data.ltw.invite.parseListenTogetherInvite
import moe.ouom.neriplayer.data.ltw.invite.resolveListenTogetherInviteJoinBaseUrl
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutRequest
import moe.ouom.neriplayer.navigation.launcherShortcutActionFromIntentAction
import moe.ouom.neriplayer.ui.dialog.MobileDataDownloadInterruptionDialog
import moe.ouom.neriplayer.ui.dialog.startupDebugBuildWarningPrompt
import moe.ouom.neriplayer.ui.dialog.startupPreviewThemePrompt
import moe.ouom.neriplayer.ui.dialog.StartupAppUpdatePrompt
import moe.ouom.neriplayer.ui.NeriApp
import moe.ouom.neriplayer.ui.component.overlay.LocalOverlaySurfaceScale
import moe.ouom.neriplayer.ui.component.overlay.LocalOverlayNavigationBarHidden
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassOverscrollFactory
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.dialog.StoragePermissionLostDialogHost
import moe.ouom.neriplayer.ui.dialog.StoragePermissionPromptState
import moe.ouom.neriplayer.ui.dialog.StoragePermissionStartupAudit
import moe.ouom.neriplayer.ui.dialog.offerFromEvent
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.util.ClipboardCopyResult
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.onboarding.StartupOnboardingScreen
import moe.ouom.neriplayer.ui.screen.safemode.SafeModeScreen
import moe.ouom.neriplayer.ui.sync.upgrade.StartupSyncUpgradePrompt
import moe.ouom.neriplayer.ui.theme.rememberActualSystemDarkTheme
import moe.ouom.neriplayer.util.crash.CrashReportStore
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.effect.rememberSystemPowerPressure
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.util.platform.NightModeHelper
import moe.ouom.neriplayer.core.startup.safemode.SafeModeManager
import moe.ouom.neriplayer.util.platform.applyOnePlusHighDensityDisplayCorrection
import moe.ouom.neriplayer.util.platform.AMBIENT_REFRESH_RATE_IDLE_MS
import moe.ouom.neriplayer.util.platform.applyPreferredHighRefreshRate
import moe.ouom.neriplayer.util.platform.isAmbientRefreshRateIdle
import moe.ouom.neriplayer.util.platform.resolveOnePlusHighDensityUiScale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import moe.ouom.neriplayer.R as AppR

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
private fun GitHubSyncWarningDialog(
    onConfirm: () -> Unit,
    onDismissReminder: () -> Unit
) {
    var countdown by remember { mutableIntStateOf(3) }
    LaunchedEffect(Unit) {
        while (countdown > 0) {
            delay(1000.milliseconds)
            countdown--
        }
    }

    AlertDialog(
        onDismissRequest = onConfirm,
        title = { Text(stringResource(CoreCommonR.string.github_sync_warning_title)) },
        text = { Text(stringResource(CoreCommonR.string.github_sync_warning_message)) },
        confirmButton = {
            HapticTextButton(onClick = onConfirm) {
                Text(stringResource(CoreCommonR.string.action_confirm))
            }
        },
        dismissButton = {
            HapticTextButton(
                onClick = onDismissReminder,
                enabled = countdown == 0
            ) {
                Text(
                    if (countdown > 0) {
                        stringResource(CoreCommonR.string.github_sync_no_remind_countdown, countdown)
                    } else {
                        stringResource(CoreCommonR.string.github_sync_no_remind)
                    }
                )
            }
        }
    )
}

@Composable
internal fun AppUiDensityRoot(
    userScale: Float,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val baseDensity = LocalDensity.current
    val configuration = LocalConfiguration.current
    val appliedScale = UiDensityScalePreference
        .forDevice(configuration.smallestScreenWidthDp, configuration.uiMode).normalize(userScale)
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

private fun MainActivity.setNeriContent(
    safeModeActive: Boolean,
    content: @Composable () -> Unit
) {
    setContent {
        val configuration = LocalConfiguration.current
        val hideNavigationBar = shouldHideTabletNavigationBar(
            smallestScreenWidthDp = configuration.smallestScreenWidthDp,
            isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            safeModeActive = safeModeActive
        )
        CompositionLocalProvider(
            LocalActivity provides this@setNeriContent,
            LocalActivityResultRegistryOwner provides this@setNeriContent,
            LocalOverscrollFactory provides AdvancedGlassOverscrollFactory,
            LocalOverlayNavigationBarHidden provides hideNavigationBar,
            content = content
        )
    }
}

class MainActivity : ComponentActivity() {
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
    private var nowPlayingOrientationState = NowPlayingOrientationState()
    private var preferHighRefreshRate = false
    private var nowPlayingShownForRefreshRate = false
    private var powerPressureForRefreshRate = false
    private val ambientRefreshRateEligible: Boolean
        get() = nowPlayingShownForRefreshRate || powerPressureForRefreshRate
    private var ambientRefreshRateActive = false
    private var touchInProgress = false
    private var lastTouchAtMs = 0L
    private val refreshRateHandler = Handler(Looper.getMainLooper())
    private val refreshRateCheck = Runnable { updateWindowRefreshRate() }

    override fun attachBaseContext(newBase: Context) {
        val localizedContext = LanguageManager.applyLanguage(newBase)
        super.attachBaseContext(applyOnePlusHighDensityDisplayCorrection(localizedContext))
    }

    /**
     * 在创建界面前选择本次启动的主题和启动页快照，并区分安全模式入口
     * 快照只提供首帧初值，已保存的 Activity 和 Compose 状态继续走原有恢复路径
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        safeModeActive = SafeModeManager.shouldEnterSafeMode(this)
        val startupLoadingStartedAtMs = SystemClock.elapsedRealtime()
        val startupSettingsSnapshot = readBootstrapSettingsSnapshotSync(this)
        val startupThemeSnapshot = StartupThemeSnapshotProvider.read(
            context = this,
            safeModeActive = safeModeActive
        )
        val startupStartDestinationSnapshot = StartDestinationSnapshotProvider.read(
            context = this,
            safeModeActive = safeModeActive
        )
        NightModeHelper.applyNightMode(
            followSystemDark = startupThemeSnapshot.followSystemDark,
            forceDark = startupThemeSnapshot.forceDark
        )
        // 设置读取完成前继续使用系统启动页，避免再显示一个会阻塞首帧的中间页面
        val startupContentReady = AtomicBoolean(safeModeActive)
        installSplashScreen().setKeepOnScreenCondition {
            shouldKeepSystemSplash(
                contentReady = startupContentReady.get(),
                elapsedMillis = SystemClock.elapsedRealtime() - startupLoadingStartedAtMs
            )
        }
        super.onCreate(savedInstanceState)
        nowPlayingOrientationState = NowPlayingOrientationState(
            playerOpen = !safeModeActive && savedInstanceState?.getBoolean(STATE_NOW_PLAYING_OPEN) == true,
            portraitRequested = !safeModeActive &&
                savedInstanceState?.getBoolean(STATE_PLAYER_PORTRAIT_REQUESTED) == true
        )
        applyNowPlayingOrientation()
        preferHighRefreshRate = startupSettingsSnapshot.preferHighRefreshRate
        updateWindowRefreshRate()
        observePreferredHighRefreshRate()
        enableNeriEdgeToEdge()
        applyNavigationBarVisibility()
        observeImeDismissal()
        window.applyMainWindowBackground(
            StartupThemeResolver.resolveSnapshotUseDark(
                snapshot = startupThemeSnapshot,
                systemDark = StartupResourceNightMode.isDark(resources.configuration.uiMode)
            )
        )

        if (safeModeActive) {
            setNeriContent(safeModeActive = safeModeActive) {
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
            return
        }

        setNeriContent(safeModeActive = safeModeActive) {
            var selectedAppLanguage by remember {
                mutableStateOf(LanguageManager.getCurrentLanguage(this@MainActivity))
            }
            val uiDensityScale by settingsRepository.uiDensityScaleFlow
                .collectAsStateWithLifecycle(initialValue = 1.0f)
            AppUiDensityRoot(uiDensityScale) {
                LocalizedAppContent(language = selectedAppLanguage) {
                    val devModeEnabled by settingsRepository.devModeEnabledFlow.collectAsStateWithLifecycle(
                        initialValue = false
                    )
                    val alwaysRecordLogsEnabled by settingsRepository.alwaysRecordLogsEnabledFlow.collectAsStateWithLifecycle(
                        initialValue = false
                    )
                    LaunchedEffect(devModeEnabled, alwaysRecordLogsEnabled) {
                        StartupLogInitializer.sync(
                            context = this@MainActivity,
                            devModeEnabled = devModeEnabled,
                            alwaysRecordLogsEnabled = alwaysRecordLogsEnabled
                        )
                    }

                    val dynamicColor by settingsRepository.dynamicColorFlow.collectAsStateWithLifecycle(
                        initialValue = startupThemeSnapshot.dynamicColor
                    )
                    val forceDark by settingsRepository.forceDarkFlow.collectAsStateWithLifecycle(
                        initialValue = startupThemeSnapshot.forceDark
                    )
                    val followSystemDark by settingsRepository.followSystemDarkFlow.collectAsStateWithLifecycle(
                        initialValue = startupThemeSnapshot.followSystemDark
                    )
                    val startupDisclaimerFlow = remember(settingsRepository) {
                        settingsRepository.disclaimerAcceptedFlow.catch { error ->
                            NPLogger.w(
                                "MainActivity",
                                "启动免责声明状态读取失败，回退到未同意: ${error.message}"
                            )
                            emit(false)
                        }
                    }
                    val startupOnboardingFlow = remember(settingsRepository) {
                        settingsRepository.startupOnboardingCompletedFlow.catch { error ->
                            NPLogger.w(
                                "MainActivity",
                                "启动引导状态读取失败，回退到未完成: ${error.message}"
                            )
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
                    var isNowPlayingVisible by remember { mutableStateOf(false) }
                    val useLightSystemBarIcons = shouldUseLightSystemBarIcons(
                        isDarkTheme = useDark,
                        isNowPlayingVisible = isNowPlayingVisible
                    )
                    LaunchedEffect(followSystemDark, forceDark, nightModeSyncPlan) {
                        if (nightModeSyncPlan.shouldApplyNightMode) {
                            NightModeHelper.applyNightMode(
                                followSystemDark = followSystemDark,
                                forceDark = forceDark
                            )
                        }
                    }

                    NeriTheme(useDark = useDark, useDynamic = dynamicColor) {
                        val startupScope = rememberCoroutineScope()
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
                            startupScope.launch(Dispatchers.IO) {
                                runCatching {
                                    startupCrashReportManager.exportReport(
                                        reportFile = report.file,
                                        destination = uri
                                    )
                                }.onSuccess {
                                    withContext(Dispatchers.Main) {
                                        AppFeedback.show(
                                            context = this@MainActivity,
                                            message = getString(AppR.string.log_exported)
                                        )
                                    }
                                }.onFailure { error ->
                                    withContext(Dispatchers.Main) {
                                        AppFeedback.show(
                                            context = this@MainActivity,
                                            message = getString(
                                                AppR.string.log_export_failed,
                                                error.message
                                            ),
                                            duration = SnackbarDuration.Long
                                        )
                                    }
                                }
                            }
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
                        SideEffect {
                            val controller = WindowInsetsControllerCompat(window, window.decorView)
                            controller.isAppearanceLightStatusBars = !useLightSystemBarIcons
                            controller.isAppearanceLightNavigationBars = !useLightSystemBarIcons
                            window.applyMainWindowCaptionAppearance(useLightSystemBarIcons)
                            window.applyNeriSystemBarTransparency()
                        }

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
                            if (stage == StartupStage.Loading) {
                                val elapsedMs =
                                    SystemClock.elapsedRealtime() - startupLoadingStartedAtMs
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
                            transitionSpec = {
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
                                        if (playedEntrance) fullHeight / 7 else fullHeight / 16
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

                                enter togetherWith exit using SizeTransform(clip = false)
                            },
                            contentKey = ::startupStageContentKey,
                            label = "AppStageTransition"
                        ) { current ->
                            StartupStageContentGate(
                                stage = current,
                                previousStage = previousStartupStage,
                                disclaimerWasShown = hasDisplayedDisclaimer || pendingDisclaimerAccepted
                            ) {
                                when (current) {
                                    StartupStage.Loading -> {
                                        if (showStartupLoadingIndicator) {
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

                                    // 同意使用说明是引导中的一步, 两个阶段共用同一屏, 共享元素和背景不中断
                                    StartupStage.Disclaimer, StartupStage.Onboarding -> {
                                        val scope = rememberCoroutineScope()
                                        StartupOnboardingScreen(
                                            disclaimerAccepted = current == StartupStage.Onboarding,
                                            onAcceptDisclaimer = {
                                                pendingDisclaimerAccepted = true
                                                scope.launch {
                                                    runCatching {
                                                        settingsRepository.setDisclaimerAccepted(
                                                            true
                                                        )
                                                    }.onFailure { error ->
                                                        pendingDisclaimerAccepted = false
                                                        NPLogger.e(
                                                            "MainActivity",
                                                            "accept disclaimer failed",
                                                            error
                                                        )
                                                    }
                                                }
                                            },
                                            initialUiStyle = startupThemeSnapshot.uiStyle,
                                            onLanguageChanged = { selectedAppLanguage = it }
                                        )
                                    }

                                    StartupStage.Main -> {
                                        // 弹窗状态管理和事件监听
                                        var showDialog by remember { mutableStateOf(false) }
                                        var dialogMessage by remember { mutableStateOf("") }
                                        val storagePermissionPromptState = remember { StoragePermissionPromptState() }
                                        var showErrorDialog by remember { mutableStateOf(false) }
                                        var errorTitle by remember { mutableStateOf("") }
                                        var errorMessage by remember { mutableStateOf("") }
                                        val lifecycleOwner = LocalLifecycleOwner.current
                                        val scope = rememberCoroutineScope()
                                        val loudPlaybackConfirmation by PlayerManager
                                            .usbExclusiveLoudPlaybackConfirmationFlow
                                            .collectAsStateWithLifecycle()
                                        var joiningInvite by remember { mutableStateOf(false) }
                                        val pendingInvite by listenTogetherInviteFlow.collectAsStateWithLifecycle()
                                        val listenTogetherStatus by listenTogetherStatusFlow.collectAsStateWithLifecycle()
                                        val listenTogetherSessionState by AppContainer.listenTogetherSessionManager.sessionState
                                            .collectAsStateWithLifecycle()
                                        val listenTogetherRoomState by AppContainer.listenTogetherSessionManager.roomState
                                            .collectAsStateWithLifecycle()
                                        val isListenTogetherRoomActive =
                                            !listenTogetherSessionState.roomId.isNullOrBlank()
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
                                        val effectiveListenTogetherStatus = when {
                                            joiningInvite -> getString(CoreCommonR.string.listen_together_status_joining)
                                            !listenTogetherStatus.isNullOrBlank() -> listenTogetherStatus
                                            isListenTogetherRoomActive &&
                                                    listenTogetherSessionState.connectionState == moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherConnectionState.CONNECTING ->
                                                getString(CoreCommonR.string.listen_together_status_syncing)

                                            isListenTogetherRoomActive -> getString(CoreCommonR.string.listen_together_status_active)
                                            else -> null
                                        }
                                        val showLeaveListenTogetherAction =
                                            isListenTogetherRoomActive &&
                                                    shouldOfferListenTogetherLeaveAction(
                                                        dialogMessage
                                                    )
                                        val dlnaCastState by moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.castStateFlow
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

                                                        is PlayerEventPresentation.Notice ->
                                                            AppFeedback.show(this@MainActivity, presentation.message)

                                                        is PlayerEventPresentation.StoragePermission ->
                                                            storagePermissionPromptState.offerFromEvent(
                                                                this@MainActivity,
                                                                presentation.event
                                                            )
                                                    }
                                                }
                                            }
                                        }

                                        LaunchedEffect(
                                            listenTogetherSessionState.roomId,
                                            listenTogetherSessionState.connectionState
                                        ) {
                                            updateListenTogetherStatus(
                                                when {
                                                    listenTogetherSessionState.roomId.isNullOrBlank() -> null
                                                    listenTogetherSessionState.connectionState == moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherConnectionState.CONNECTING ->
                                                        getString(CoreCommonR.string.listen_together_status_syncing)

                                                    else -> getString(CoreCommonR.string.listen_together_status_active)
                                                }
                                            )
                                        }

                                        LaunchedEffect(isListenTogetherRoomActive) {
                                            when {
                                                isListenTogetherRoomActive -> hadActiveListenTogetherRoom =
                                                    true

                                                hadActiveListenTogetherRoom -> {
                                                    clearListenTogetherInviteCache()
                                                    hadActiveListenTogetherRoom = false
                                                }
                                            }
                                        }

                                        LaunchedEffect(effectiveListenTogetherStatus) {
                                            effectiveListenTogetherStatus?.let(::showListenTogetherStatusFeedback)
                                        }

                                        LaunchedEffect(
                                            listenTogetherSessionState.roomNotice,
                                            listenTogetherRoomState?.version
                                        ) {
                                            val notice = listenTogetherSessionState.roomNotice
                                                ?: return@LaunchedEffect
                                            val displayNotice =
                                                notice.toListenTogetherDisplayMessage()
                                            if (displayNotice.isBlank()) {
                                                return@LaunchedEffect
                                            }
                                            val noticeKey =
                                                "${listenTogetherRoomState?.version ?: -1L}:$notice"
                                            if (lastShownListenTogetherNotice == noticeKey) {
                                                return@LaunchedEffect
                                            }
                                            lastShownListenTogetherNotice = noticeKey
                                            showListenTogetherStatusFeedback(displayNotice)
                                        }

                                        loudPlaybackConfirmation?.let { confirmation ->
                                            val rawDeviceName = confirmation.deviceName
                                                .takeIf(String::isNotBlank)
                                                ?: stringResource(CoreCommonR.string.player_loud_volume_device_unknown)
                                            val deviceLabel = when (confirmation.deviceClass) {
                                                UsbExclusiveOutputDeviceClass.Uac1 -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_device_uac1,
                                                    rawDeviceName
                                                )

                                                UsbExclusiveOutputDeviceClass.Uac2 -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_device_uac2,
                                                    rawDeviceName
                                                )

                                                UsbExclusiveOutputDeviceClass.Unknown -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_device_unknown_usb,
                                                    rawDeviceName
                                                )
                                            }
                                            val riskLabel = when (confirmation.risk) {
                                                UsbExclusiveLoudPlaybackRisk.Elevated -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_risk_elevated
                                                )

                                                UsbExclusiveLoudPlaybackRisk.High -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_risk_high
                                                )

                                                UsbExclusiveLoudPlaybackRisk.Critical -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_risk_critical
                                                )

                                                UsbExclusiveLoudPlaybackRisk.None -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_risk_elevated
                                                )
                                            }
                                            val warningMessage = when (confirmation.peakSource) {
                                                UsbExclusiveLoudnessPeakSource.RecentSample -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_warning_message_observed,
                                                    deviceLabel,
                                                    confirmation.systemVolumePercent,
                                                    confirmation.estimatedPeakDbfs,
                                                    confirmation.riskThresholdDbfs,
                                                    riskLabel
                                                )

                                                UsbExclusiveLoudnessPeakSource.VolumeCeiling -> stringResource(
                                                    CoreCommonR.string.player_loud_volume_warning_message_ceiling,
                                                    deviceLabel,
                                                    confirmation.systemVolumePercent,
                                                    confirmation.estimatedPeakDbfs,
                                                    confirmation.riskThresholdDbfs,
                                                    riskLabel
                                                )
                                            }
                                            AlertDialog(
                                                onDismissRequest = {
                                                    PlayerManager.cancelUsbExclusiveLoudPlayback(
                                                        confirmation.id
                                                    )
                                                },
                                                title = {
                                                    Text(
                                                        stringResource(
                                                            CoreCommonR.string.player_loud_volume_warning_title
                                                        )
                                                    )
                                                },
                                                text = {
                                                    ScrollableDialogColumn(
                                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        Text(warningMessage)
                                                        Text(
                                                            stringResource(
                                                                CoreCommonR.string.player_loud_volume_warning_calibration
                                                            ),
                                                            style = MaterialTheme.typography.bodySmall
                                                        )
                                                    }
                                                },
                                                confirmButton = {
                                                    HapticTextButton(
                                                        onClick = {
                                                            PlayerManager.confirmUsbExclusiveLoudPlayback(
                                                                confirmation.id
                                                            )
                                                        }
                                                    ) {
                                                        Text(stringResource(CoreCommonR.string.player_continue))
                                                    }
                                                },
                                                dismissButton = {
                                                    HapticTextButton(
                                                        onClick = {
                                                            PlayerManager.cancelUsbExclusiveLoudPlayback(
                                                                confirmation.id
                                                            )
                                                        }
                                                    ) {
                                                        Text(stringResource(CoreCommonR.string.action_cancel))
                                                    }
                                                }
                                            )
                                        }

                                        StoragePermissionStartupAudit(storagePermissionPromptState)
                                        StoragePermissionLostDialogHost(storagePermissionPromptState)

                                        if (showDialog) {
                                            AlertDialog(
                                                onDismissRequest = { showDialog = false },
                                                title = { Text(stringResource(AppR.string.dialog_hint)) },
                                                text = { ScrollableDialogColumn { Text(dialogMessage) } },
                                                confirmButton = {
                                                    HapticTextButton(onClick = {
                                                        showDialog = false
                                                    }) {
                                                        Text(stringResource(CoreCommonR.string.action_confirm))
                                                    }
                                                },
                                                dismissButton = when {
                                                    showLeaveListenTogetherAction -> {
                                                        {
                                                            HapticTextButton(
                                                                onClick = {
                                                                    AppContainer.listenTogetherSessionManager.leaveRoom()
                                                                    showDialog = false
                                                                }
                                                            ) {
                                                                Text(stringResource(CoreCommonR.string.listen_together_leave_room))
                                                            }
                                                        }
                                                    }
                                                    showAllowDlnaLossyAction -> {
                                                        val targetDeviceUdn = blockedDeviceUdn
                                                        val targetSongKey = blockedReport.songKey
                                                        {
                                                            HapticTextButton(
                                                                onClick = {
                                                                    moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
                                                                        .disableStrictLosslessAndRetryCurrent(
                                                                            expectedDeviceUdn = targetDeviceUdn,
                                                                            expectedSongKey = targetSongKey
                                                                        )
                                                                    showDialog = false
                                                                }
                                                            ) {
                                                                Text(stringResource(CoreCommonR.string.dlna_allow_lossy_and_retry))
                                                            }
                                                        }
                                                    }
                                                    else -> null
                                                }
                                            )
                                        }

                                        // 异常错误弹窗
                                        pendingInvite?.let { invite ->
                                            val inviterNickname = invite.inviterNickname
                                            AlertDialog(
                                                onDismissRequest = {
                                                    if (!joiningInvite) {
                                                        clearPendingListenTogetherInvite()
                                                    }
                                                },
                                                title = { Text(stringResource(CoreCommonR.string.listen_together_join_invite_title)) },
                                                text = {
                                                    Text(
                                                        if (!inviterNickname.isNullOrBlank()) {
                                                            stringResource(
                                                                CoreCommonR.string.listen_together_join_invite_message_with_inviter,
                                                                inviterNickname,
                                                                invite.roomId
                                                            )
                                                        } else {
                                                            stringResource(
                                                                CoreCommonR.string.listen_together_join_invite_message,
                                                                invite.roomId
                                                            )
                                                        }
                                                    )
                                                },
                                                confirmButton = {
                                                    HapticTextButton(
                                                        onClick = {
                                                            scope.launch {
                                                                joiningInvite = true
                                                                try {
                                                                    val preferences =
                                                                        AppContainer.listenTogetherPreferences
                                                                    val sessionManager =
                                                                        AppContainer.listenTogetherSessionManager
                                                                    updateListenTogetherStatus(
                                                                        getString(CoreCommonR.string.listen_together_status_joining)
                                                                    )
                                                                    val savedBaseUrlInput =
                                                                        preferences.workerBaseUrlInputFlow.first()
                                                                    val savedBaseUrl =
                                                                        preferences.workerBaseUrlFlow.first()
                                                                    val baseUrl =
                                                                        resolveListenTogetherInviteJoinBaseUrl(
                                                                            invite = invite,
                                                                            savedBaseUrlInput = savedBaseUrlInput,
                                                                            savedBaseUrl = savedBaseUrl
                                                                        )
                                                                    val userUuid =
                                                                        preferences.getOrCreateUserUuid()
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
                                                                    clearPendingListenTogetherInvite()
                                                                } catch (error: Throwable) {
                                                                    updateListenTogetherStatus(null)
                                                                    dialogMessage = (
                                                                            error.message
                                                                                ?: error.javaClass.simpleName
                                                                            ).toListenTogetherDisplayMessage()
                                                                    showDialog = true
                                                                } finally {
                                                                    joiningInvite = false
                                                                }
                                                            }
                                                        },
                                                        enabled = !joiningInvite
                                                    ) {
                                                        Text(
                                                            if (joiningInvite) {
                                                                stringResource(CoreCommonR.string.listen_together_joining_room)
                                                            } else {
                                                                stringResource(CoreCommonR.string.listen_together_join_room)
                                                            }
                                                        )
                                                    }
                                                },
                                                dismissButton = {
                                                    HapticTextButton(
                                                        onClick = { clearPendingListenTogetherInvite() },
                                                        enabled = !joiningInvite
                                                    ) {
                                                        Text(stringResource(CoreCommonR.string.action_cancel))
                                                    }
                                                }
                                            )
                                        }

                                        if (showErrorDialog) {
                                            AlertDialog(
                                                onDismissRequest = { showErrorDialog = false },
                                                title = { Text(errorTitle) },
                                                text = { ScrollableDialogColumn { Text(errorMessage) } },
                                                confirmButton = {
                                                    HapticTextButton(onClick = {
                                                        showErrorDialog = false
                                                    }) {
                                                        Text(stringResource(CoreCommonR.string.action_confirm))
                                                    }
                                                }
                                            )
                                        }

                                        val externalStartupDialogsAvailable = startupCrashReportReadCompleted &&
                                            startupTokenWarningCheckCompleted &&
                                            pendingStartupCrashReport == null &&
                                            !showTokenWarningDialog &&
                                            pendingMobileDataDownloadInterruptionRequest == null &&
                                            !showDialog && !showErrorDialog &&
                                            pendingInvite == null && loudPlaybackConfirmation == null
                                        var appGlobalDialogVisible by remember { mutableStateOf(true) }
                                        val reduceRefreshUnderPressure =
                                            rememberSystemPowerPressure().reduceOptionalEffects
                                        LaunchedEffect(reduceRefreshUnderPressure) {
                                            if (powerPressureForRefreshRate != reduceRefreshUnderPressure) {
                                                powerPressureForRefreshRate = reduceRefreshUnderPressure
                                                lastTouchAtMs = SystemClock.uptimeMillis()
                                                updateWindowRefreshRate()
                                            }
                                        }
                                        NeriApp(
                                            initialThemeSnapshot = startupThemeSnapshot,
                                            initialStartDestinationSnapshot =
                                                startupStartDestinationSnapshot,
                                            launcherShortcutRequestFlow = launcherShortcutRequestFlow,
                                            onLauncherShortcutRequestConsumed =
                                                ::clearLauncherShortcutRequest,
                                            onIsDarkChanged = { isDark ->
                                                // 主题切换时保留窗口底色与内容主题一致
                                                window.applyMainWindowBackground(isDark || isNowPlayingVisible)
                                            },
                                            onNowPlayingVisibilityChanged = { visible ->
                                                isNowPlayingVisible = visible
                                                window.applyMainWindowBackground(useDark || visible)
                                                if (nowPlayingShownForRefreshRate != visible) {
                                                    nowPlayingShownForRefreshRate = visible
                                                    lastTouchAtMs = SystemClock.uptimeMillis()
                                                    updateWindowRefreshRate()
                                                }
                                            },
                                            onNowPlayingOpenChanged = { open ->
                                                nowPlayingOrientationState =
                                                    nowPlayingOrientationState.onPlayerOpenChanged(open)
                                                applyNowPlayingOrientation()
                                            },
                                            onPhoneLandscapeBack = {
                                                nowPlayingOrientationState =
                                                    nowPlayingOrientationState.returnToPortrait()
                                                applyNowPlayingOrientation()
                                            },
                                            onGlobalDialogVisibilityChanged = {
                                                appGlobalDialogVisible = it
                                            },
                                            canShowGlobalDialogs = externalStartupDialogsAvailable &&
                                                appGlobalDialogVisible,
                                            onLanguageChanged = { language ->
                                                selectedAppLanguage = language
                                            }
                                        )
                                        val startupDialogsAvailable = externalStartupDialogsAvailable &&
                                            !appGlobalDialogVisible
                                        val debugBuildWarningPending = startupDebugBuildWarningPrompt(
                                            canShowDialog = startupDialogsAvailable
                                        )
                                        val previewThemePromptPending = startupPreviewThemePrompt(
                                            canShowDialog = startupDialogsAvailable && !debugBuildWarningPending
                                        )
                                        StartupSyncUpgradePrompt(
                                            canShowDialog = startupDialogsAvailable &&
                                                !debugBuildWarningPending && !previewThemePromptPending
                                        )
                                        StartupAppUpdatePrompt(
                                            canShowDialog = startupDialogsAvailable &&
                                                !debugBuildWarningPending && !previewThemePromptPending
                                        )
                                    }
                                }
                            }
                        }

                        pendingMobileDataDownloadInterruptionRequest?.let { request ->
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
                                onConfirm = {
                                    showTokenWarningDialog = false
                                },
                                onDismissReminder = {
                                    showTokenWarningDialog = false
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
                                    startupScope.launch(Dispatchers.IO) {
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
                                },
                                onExport = {
                                    exportCrashReportLauncher.launchOrShowUnavailable(this@MainActivity, report.file.name)
                                },
                                onClose = {
                                    startupCrashReportManager.clearPendingReport()
                                    pendingStartupCrashReport = null
                                }
                            )
                        }
                    }
                }
            }
        }

        scheduleStartupSyncIfNeeded()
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

    private fun applyNowPlayingOrientation() {
        val orientation = nowPlayingOrientationState.requestedOrientation(
            resources.configuration.smallestScreenWidthDp
        )
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    private fun applyNavigationBarVisibility() {
        window.applyNeriSystemBarTransparency()
        val configuration = resources.configuration
        val hideNavigationBar = shouldHideTabletNavigationBar(
            smallestScreenWidthDp = configuration.smallestScreenWidthDp,
            isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            safeModeActive = safeModeActive
        )
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        // 隐藏导航栏时仍允许侧边返回，避免平板首滑只唤出系统栏
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        if (hideNavigationBar) {
            controller.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            controller.show(WindowInsetsCompat.Type.navigationBars())
        }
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
        runCatching {
            SafeModeRecoveryCoordinator(
                initializeNormalComponents = {
                    (application as? NeriPlayerApplication)?.initializeNormalComponents()
                },
                restoreNormalStartup = {
                    SafeModeManager.restoreNormalStartup(this)
                }
            ).restore()
            val restartIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            startActivity(restartIntent)
            finish()
        }.onFailure { error ->
            AppFeedback.show(
                context = this,
                message = getString(
                    AppR.string.safe_mode_restore_failed,
                    error.message ?: error.javaClass.simpleName
                ),
                duration = SnackbarDuration.Long
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (safeModeActive) {
            setIntent(intent)
            return
        }
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        applyNavigationBarVisibility()
        lastTouchAtMs = SystemClock.uptimeMillis()
        updateWindowRefreshRate()
        if (safeModeActive) {
            return
        }
        AppContainer.listenTogetherSessionManager.onApplicationForegrounded()
        startPendingExternalAudioServiceIfNeeded()
    }

    override fun onPause() {
        super.onPause()
        updateWindowRefreshRate()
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
        if (handleLauncherShortcutIntent(intent)) return
        if (handleListenTogetherInviteIntent(intent)) return
        handleExternalAudioIntent(intent)
    }

    private fun handleLauncherShortcutIntent(intent: Intent?): Boolean {
        val action = launcherShortcutActionFromIntentAction(intent?.action) ?: return false
        pendingLauncherShortcutRequest.value = LauncherShortcutRequest(
            token = ++launcherShortcutRequestToken,
            action = action
        )
        setIntent(Intent(this, MainActivity::class.java))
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
        setIntent(Intent(this, MainActivity::class.java))
        return true
    }

    private fun clearPendingListenTogetherInvite() {
        pendingListenTogetherInvite.value = null
    }

    private fun clearListenTogetherInviteCache() {
        clearPendingListenTogetherInvite()
    }

    @SuppressLint("ObsoleteSdkInt")
    private fun startPendingExternalAudioServiceIfNeeded() {
        val pendingStart = pendingExternalAudioServiceStart ?: return
        val isDestroyed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed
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
                    NPLogger.w(
                        "MainActivity",
                        "External audio metadata hydration skipped: ${it.message}"
                    )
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
        val displayMessage = message.toListenTogetherDisplayMessage()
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

    private fun shouldOfferListenTogetherLeaveAction(message: String): Boolean {
        return message == getString(CoreCommonR.string.listen_together_error_controller_offline) ||
                message == getString(CoreCommonR.string.listen_together_error_unauthorized) ||
                message == getString(CoreCommonR.string.listen_together_error_room_not_found) ||
                message == getString(CoreCommonR.string.listen_together_notice_room_closed) ||
                message == getString(CoreCommonR.string.listen_together_error_reconnecting) ||
                message == getString(CoreCommonR.string.listen_together_error_rejoining)
    }

    private fun String.toListenTogetherDisplayMessage(): String {
        val normalized = trim()
        val lowered = normalized.lowercase()
        return when {
            startsWith("controller_offline:") -> {
                val minutes = substringAfter(':')
                    .toLongOrNull()
                    ?.coerceAtLeast(0L)
                    ?.coerceAtMost(Int.MAX_VALUE.toLong())
                    ?.toInt()
                    ?: 10
                resources.getQuantityString(
                    AppR.plurals.listen_together_notice_controller_offline,
                    minutes,
                    minutes
                )
            }

            startsWith("member_joined:") ->
                getString(CoreCommonR.string.listen_together_notice_member_joined, substringAfter(':'))

            startsWith("member_left:") ->
                getString(CoreCommonR.string.listen_together_notice_member_left, substringAfter(':'))

            normalized == "controller_reconnected" ->
                getString(CoreCommonR.string.listen_together_notice_controller_reconnected)

            normalized == LISTEN_TOGETHER_RECONNECT_EXHAUSTED_REASON ->
                getString(CoreCommonR.string.listen_together_error_reconnect_exhausted)

            normalized.equals("controller_left", ignoreCase = true) ->
                getString(CoreCommonR.string.listen_together_notice_controller_left)

            normalized == "controller_timeout" ||
                    normalized == "room_closed" ||
                    "room closed" in lowered ->
                getString(CoreCommonR.string.listen_together_notice_room_closed)

            "unauthorized" in lowered ||
                    "http=401" in lowered ||
                    "(401)" in lowered ->
                getString(CoreCommonR.string.listen_together_error_unauthorized)

            "room not initialized" in lowered ||
                    "not found in do" in lowered ->
                getString(CoreCommonR.string.listen_together_error_room_not_found)

            "controller offline" in lowered ->
                getString(CoreCommonR.string.listen_together_error_controller_offline)

            "member control disabled" in lowered ->
                getString(CoreCommonR.string.listen_together_error_member_control_disabled)

            normalized == getString(CoreCommonR.string.listen_together_error_reconnecting) ||
                    ("listen together" in lowered && "reconnect" in lowered) ->
                getString(CoreCommonR.string.listen_together_error_reconnecting)

            normalized == getString(CoreCommonR.string.listen_together_error_rejoining) ||
                    ("rejoin" in lowered && "room" in lowered) ->
                getString(CoreCommonR.string.listen_together_error_rejoining)

            else -> normalized
        }
    }

    private fun presentListenTogetherInvite(invite: ListenTogetherInvite) {
        val currentRoomId = AppContainer.listenTogetherSessionManager.sessionState.value.roomId
            ?.let(::normalizeListenTogetherRoomId)
        if (currentRoomId != null && currentRoomId == invite.roomId) {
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
        setIntent(Intent(this, MainActivity::class.java))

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
                        NPLogger.w(
                            "MainActivity",
                            "Deferred audio service start until activity is resumed"
                        )
                    }
                }
            } catch (_: CancellationException) {
                // 只保留最新一次外部唤起请求
            }
        }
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
                settingsRepository.preferHighRefreshRateFlow.collect { enabled ->
                    preferHighRefreshRate = enabled
                    updateWindowRefreshRate()
                }
            }
        }
    }

    /**
     * 播放页静置时降到 60 Hz，动效本身不变；一碰屏幕立刻恢复原偏好，
     * 松手 3 秒后再降，滚动、拖动进度和惯性动画都在高刷下完成
     */
    private fun updateWindowRefreshRate() {
        refreshRateHandler.removeCallbacks(refreshRateCheck)
        val resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val idleForMs = SystemClock.uptimeMillis() - lastTouchAtMs
        val ambientIdle = isAmbientRefreshRateIdle(
            nowPlayingShown = nowPlayingShownForRefreshRate,
            resumed = resumed,
            touching = touchInProgress,
            idleForMs = idleForMs,
            powerPressure = powerPressureForRefreshRate
        )
        ambientRefreshRateActive = applyPreferredHighRefreshRate(preferHighRefreshRate, ambientIdle)
        if (ambientRefreshRateEligible && resumed && !touchInProgress && !ambientIdle) {
            refreshRateHandler.postDelayed(refreshRateCheck, AMBIENT_REFRESH_RATE_IDLE_MS - idleForMs)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastTouchAtMs = SystemClock.uptimeMillis()
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchInProgress = true
                if (ambientRefreshRateActive) updateWindowRefreshRate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touchInProgress = false
                if (ambientRefreshRateEligible) updateWindowRefreshRate()
            }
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
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(),
        content = content
    )
}

internal fun resolveStartupSetting(value: Boolean?, readTimedOut: Boolean): Boolean? {
    return value ?: false.takeIf { readTimedOut }
}

@Composable
private fun StartupCrashReportDialog(
    report: CrashReportStore.PendingCrashReport,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { },
        title = {
            Text(
                text = when (report.origin) {
                    CrashReportStore.CrashOrigin.Jvm ->
                        stringResource(AppR.string.startup_crash_report_title_jvm)

                    CrashReportStore.CrashOrigin.Native ->
                        stringResource(AppR.string.startup_crash_report_title_native)

                    CrashReportStore.CrashOrigin.Anr ->
                        stringResource(AppR.string.startup_crash_report_title_anr)

                    CrashReportStore.CrashOrigin.Unknown ->
                        stringResource(AppR.string.startup_crash_report_title)
                }
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(
                        AppR.string.startup_crash_report_desc,
                        report.file.name
                    )
                )
                if (report.previewTruncated) {
                    Text(
                        text = stringResource(AppR.string.startup_crash_report_truncated),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    text = report.previewContent.ifBlank {
                        stringResource(AppR.string.log_cannot_read)
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        dismissButton = {
            HapticTextButton(onClick = onCopy) {
                Text(stringResource(AppR.string.debug_copy_all))
            }
        },
        neutralButton = {
            HapticTextButton(onClick = onExport) {
                Text(stringResource(AppR.string.log_export))
            }
        },
        confirmButton = {
            HapticTextButton(onClick = onClose) {
                Text(stringResource(CoreCommonR.string.action_close))
            }
        }
    )
}
