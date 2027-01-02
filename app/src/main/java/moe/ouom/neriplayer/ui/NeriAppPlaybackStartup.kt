package moe.ouom.neriplayer.ui

import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.core.download.quality.DownloadQualityRequest
import android.app.Application
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.policy.usb.shouldPromptForUsbExclusiveBackgroundPermission
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.startup.player.PlayerStartupAudioFocusRefresher
import moe.ouom.neriplayer.core.startup.player.PlayerStartupBootstrapper
import moe.ouom.neriplayer.core.startup.player.PlayerStartupHistoryRecorder
import moe.ouom.neriplayer.core.startup.player.PlayerStartupServicePlanner
import moe.ouom.neriplayer.core.startup.player.PlayerStartupServiceSyncCoordinator
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.util.platform.readBackgroundBehaviorAllowance

@Composable
internal fun rememberLifecycleResumedState(lifecycleOwner: LifecycleOwner): State<Boolean> {
    val lifecycleResumed = remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            lifecycleResumed.value = when (event) {
                Lifecycle.Event.ON_RESUME -> true
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                Lifecycle.Event.ON_DESTROY -> false
                else -> lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    return lifecycleResumed
}

/** USB 独占需要后台运行权限；每个前台会话只检查一次，用户可选择不再提示 */
@Stable
internal class UsbBackgroundPermissionPromptState(dialogVisible: MutableState<Boolean>) {
    var dialogVisible by dialogVisible
    var handledInSession by mutableStateOf(false)

    /** 设置未读出或本次前台还没检查完时视为待定，父级据此推迟其他全局弹窗 */
    fun isCheckPending(prefs: NeriAppPreferences, lifecycleResumed: Boolean): Boolean =
        prefs.storedUsbExclusivePlayback == null ||
            prefs.usbExclusiveBackgroundPermissionPromptSuppressed == null ||
            (prefs.usbExclusivePlayback && lifecycleResumed &&
                prefs.usbExclusiveBackgroundPermissionPromptSuppressed == false &&
                !handledInSession)

    /** 提示可见、检查未完成，或者有流量风险确认、下载音质等着回答时，外层启动弹窗需要让路 */
    fun blocksGlobalDialogs(
        prefs: NeriAppPreferences,
        lifecycleResumed: Boolean,
        trafficRiskRequest: TrafficRiskDownloadRequest?,
        downloadQualityRequest: DownloadQualityRequest?
    ): Boolean {
        val checkPending = isCheckPending(prefs, lifecycleResumed)
        return dialogVisible || checkPending || trafficRiskRequest != null || downloadQualityRequest != null
    }
}

@Composable
internal fun rememberUsbBackgroundPermissionPromptState(): UsbBackgroundPermissionPromptState {
    val dialogVisible = rememberSaveable { mutableStateOf(false) }
    return remember(dialogVisible) { UsbBackgroundPermissionPromptState(dialogVisible) }
}

@Composable
internal fun UsbBackgroundPermissionPromptEffect(
    state: UsbBackgroundPermissionPromptState,
    prefs: NeriAppPreferences,
    lifecycleResumedState: State<Boolean>,
    context: Context
) {
    val lifecycleResumed by lifecycleResumedState
    LaunchedEffect(
        lifecycleResumed,
        prefs.storedUsbExclusivePlayback,
        prefs.usbExclusiveBackgroundPermissionPromptSuppressed
    ) {
        val usbEnabled = prefs.storedUsbExclusivePlayback ?: return@LaunchedEffect
        val promptSuppressed = prefs.usbExclusiveBackgroundPermissionPromptSuppressed ?: return@LaunchedEffect
        if (!usbEnabled) {
            state.handledInSession = false
            state.dialogVisible = false
            return@LaunchedEffect
        }
        val shouldInspectBackgroundBehavior = lifecycleResumed &&
            !promptSuppressed &&
            !state.handledInSession
        val backgroundBehaviorAllowed = if (shouldInspectBackgroundBehavior) {
            context.readBackgroundBehaviorAllowance().fullyAllowed
        } else {
            true
        }
        if (
            shouldPromptForUsbExclusiveBackgroundPermission(
                usbExclusiveEnabled = usbEnabled,
                appResumed = lifecycleResumed,
                promptSuppressed = promptSuppressed,
                backgroundBehaviorAllowed = backgroundBehaviorAllowed,
                promptHandledInCurrentSession = state.handledInSession
            )
        ) {
            state.dialogVisible = true
        }
        if (shouldInspectBackgroundBehavior) {
            state.handledInSession = true
        }
    }
}

@Stable
internal class AppPlaybackStartup(
    val scheduleAudioServiceStart: (String, Boolean) -> Unit,
    bootstrapReady: State<Boolean>,
    val updateStartupAudioFocus: (String) -> Unit
) {
    /** 启动引导完成前快捷方式等入口先等待，避免抢在播放器初始化前操作队列 */
    val bootstrapReady by bootstrapReady
}

/**
 * 启动播放器引导、播放服务同步和前台音频焦点
 * 返回的调度函数供各播放入口在提交播放后拉起服务
 */
@Composable
internal fun rememberAppPlaybackStartup(
    application: Application,
    context: Context,
    lifecycleOwner: LifecycleOwner,
    scope: CoroutineScope,
    prefs: NeriAppPreferences,
    startupAudioFocusRefresher: PlayerStartupAudioFocusRefresher
): AppPlaybackStartup {
    val currentBootstrapServiceStart by rememberUpdatedState {
        PlayerStartupServicePlanner.plan(
            hasItems = PlayerManager.hasItems(),
            shouldBootstrapPlaybackService = PlayerManager.shouldBootstrapPlaybackServiceOnAppLaunch(),
            preemptAudioFocus = prefs.preemptAudioFocus,
            allowMixedPlayback = prefs.allowMixedPlayback
        )
    }
    val serviceSyncCoordinator = remember(application) {
        PlayerStartupServiceSyncCoordinator(
            isServiceReadyForPassiveLocalPlaybackSync = AudioPlayerService::isReadyForPassiveLocalPlaybackSync,
            hasItems = PlayerManager::hasItems,
            hasLocalCurrentSong = {
                PlayerManager.currentSongFlow.value?.let { song ->
                    LocalSongSupport.isLocalSong(song, context)
                } == true
            },
            isUsbExclusivePlaybackActiveForForegroundService =
                PlayerManager::isUsbExclusivePlaybackActiveForForegroundService,
            shouldRunPlaybackServiceInForeground = PlayerManager::shouldRunPlaybackServiceInForeground,
            currentBootstrapServiceStart = { currentBootstrapServiceStart() },
            isServiceInstanceActiveForDiagnostics = AudioPlayerService::isInstanceActiveForDiagnostics,
            isServiceForegroundActiveForDiagnostics = AudioPlayerService::isForegroundActiveForDiagnostics,
            startService = { source, forceForeground ->
                AudioPlayerService.startSyncService(
                    context,
                    source,
                    forceForeground = forceForeground
                )
            },
            playbackCommandFlow = PlayerManager.playbackCommandFlow
        )
    }
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(serviceSyncCoordinator, lifecycleOwner, windowInfo) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { windowInfo.isWindowFocused }.collectLatest { windowFocused ->
                if (windowFocused) {
                    serviceSyncCoordinator.pendingServiceStartFlow.collect { pendingStart ->
                        if (pendingStart != null) {
                            serviceSyncCoordinator.retryPendingServiceStart()
                        }
                    }
                }
            }
        }
    }
    val scheduleAudioServiceStart: (String, Boolean) -> Unit = { source, forceForeground ->
        scope.launch {
            serviceSyncCoordinator.requestServiceStart(
                source = source,
                forceForeground = forceForeground
            )
        }
    }
    val playbackBootstrapReady = remember { mutableStateOf(false) }

    val updateStartupAudioFocus: (String) -> Unit = { reason ->
        startupAudioFocusRefresher.refreshForeground(
            lifecycleResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            reason = reason,
            preemptAudioFocus = prefs.preemptAudioFocus,
            allowMixedPlayback = prefs.allowMixedPlayback,
            usbExclusivePlayback = prefs.usbExclusivePlayback
        )
    }

    LaunchedEffect(application) {
        playbackBootstrapReady.value = false
        PlayerStartupBootstrapper(
            app = application,
            context = context,
            awaitUiFrameBeforePlayerInit = {
                withFrameNanos { }
            }
        ).bootstrap().serviceStart?.let { serviceStart ->
            scheduleAudioServiceStart(serviceStart.source, serviceStart.forceForeground)
        }
        playbackBootstrapReady.value = true

        launch {
            serviceSyncCoordinator.collectLocalPlaybackCommands()
        }

        val historyRecorder = PlayerStartupHistoryRecorder(
            currentSongFlow = PlayerManager.currentSongFlow,
            recordSong = { AppContainer.mods.remember(it, AppContainer.playHistoryRepo) },
            startupSongToSkip = PlayerManager.currentSongFlow.value
        )
        launch {
            historyRecorder.run()
        }

    }

    LaunchedEffect(prefs.preemptAudioFocus, prefs.allowMixedPlayback, prefs.usbExclusivePlayback) {
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            updateStartupAudioFocus("settings_changed")
        } else {
            startupAudioFocusRefresher.releaseForInactiveSettingsChange(
                preemptAudioFocus = prefs.preemptAudioFocus,
                usbExclusivePlayback = prefs.usbExclusivePlayback,
                allowMixedPlayback = prefs.allowMixedPlayback
            )
        }
    }
    return remember(scheduleAudioServiceStart, playbackBootstrapReady, updateStartupAudioFocus) {
        AppPlaybackStartup(scheduleAudioServiceStart, playbackBootstrapReady, updateStartupAudioFocus)
    }
}

/** 前后台切换时同步 USB 独占前台状态与音频焦点，并清掉未完成的主题揭示 */
@Composable
internal fun AppForegroundLifecycleEffect(
    lifecycleOwner: LifecycleOwner,
    preemptAudioFocus: Boolean,
    allowMixedPlayback: Boolean,
    usbExclusivePlayback: Boolean,
    startupAudioFocusRefresher: PlayerStartupAudioFocusRefresher,
    updateStartupAudioFocus: (String) -> Unit,
    onResumed: () -> Unit,
    clearThemeRevealState: () -> Unit
) {
    DisposableEffect(lifecycleOwner, preemptAudioFocus, allowMixedPlayback, usbExclusivePlayback) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    PlayerManager.updateUsbExclusiveForegroundState(
                        foreground = true,
                        reason = "lifecycle_resume"
                    )
                    onResumed()
                    if (!PlayerManager.isUsbExclusiveNativePlaybackStable()) {
                        updateStartupAudioFocus("lifecycle_resume")
                    }
                    PlayerManager.recoverUsbExclusivePlaybackOnForeground("lifecycle_resume")
                }
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> {
                    PlayerManager.updateUsbExclusiveForegroundState(
                        foreground = false,
                        reason = "lifecycle_${event.name.lowercase()}"
                    )
                    clearThemeRevealState()
                    val keepUsbExclusiveFocus = PlayerManager.isPlayerInitialized() &&
                        PlayerManager.usbExclusivePlaybackEnabled &&
                        PlayerManager.shouldUseUsbExclusiveFocusGuard()
                    if (keepUsbExclusiveFocus) {
                        updateStartupAudioFocus("lifecycle_${event.name.lowercase()}_keep_usb")
                    } else {
                        startupAudioFocusRefresher.release("lifecycle_${event.name.lowercase()}")
                    }
                }
                Lifecycle.Event.ON_DESTROY -> {
                    clearThemeRevealState()
                    startupAudioFocusRefresher.release("lifecycle_${event.name.lowercase()}")
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
}
