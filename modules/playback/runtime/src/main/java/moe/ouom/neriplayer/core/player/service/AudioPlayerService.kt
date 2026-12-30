package moe.ouom.neriplayer.core.player.service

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
 * File: moe.ouom.neriplayer.core.player.service/AudioPlayerService
 * Updated: 2026/3/23
 */
import moe.ouom.neriplayer.data.sync.mapping.toSongItem
import moe.ouom.neriplayer.core.player.service.artwork.AndroidPlaybackArtworkClock
import moe.ouom.neriplayer.core.player.service.artwork.AndroidPlaybackCoverSources
import moe.ouom.neriplayer.core.player.service.artwork.CoilPlaybackArtworkBitmapLoader
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkChange
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkOwner
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackArtworkSnapshot
import moe.ouom.neriplayer.core.player.service.artwork.PlaybackCoverSourceResolver
import moe.ouom.neriplayer.core.player.runtime.service.PlaybackServiceIdleShutdownCoordinator
import moe.ouom.neriplayer.core.player.policy.service.shouldKeepPlaybackServiceSticky
import moe.ouom.neriplayer.core.player.policy.service.shouldPreservePlayerRuntimeOnForegroundPromotionFailure
import moe.ouom.neriplayer.core.player.policy.service.shouldSchedulePlaybackServiceIdleShutdown
import moe.ouom.neriplayer.core.player.policy.service.shouldUseStickyStartModeWhilePlayerRuntimeInitializes
import moe.ouom.neriplayer.core.player.service.lifecycle.ScreenInteractiveMonitor
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager
import moe.ouom.neriplayer.core.player.service.notification.FlymeStatusBarLyricSupport
import moe.ouom.neriplayer.core.player.service.notification.isFloatingLyricsEffectivelyEnabled
import moe.ouom.neriplayer.core.player.service.notification.resolveStatusBarLyricNotificationState
import moe.ouom.neriplayer.core.player.service.notification.statusBarLyricNotificationStateFlow
import moe.ouom.neriplayer.core.player.service.presentation.AndroidPlaybackServicePresentationPort
import moe.ouom.neriplayer.core.player.service.presentation.AndroidPlaybackServicePresentationSource
import moe.ouom.neriplayer.core.player.service.presentation.PlaybackServicePresentationOwner
import moe.ouom.neriplayer.core.player.service.presentation.resolveListenTogetherMediaSessionPosition
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaServiceKeepAliveController
import moe.ouom.neriplayer.core.player.dlna.session.PlayerManagerDlnaSessionHostPort
import moe.ouom.neriplayer.core.player.service.usb.AndroidUsbExclusiveKeepAlivePort
import moe.ouom.neriplayer.core.player.service.usb.UsbExclusiveKeepAliveServiceHost
import moe.ouom.neriplayer.core.player.service.usb.UsbExclusiveServiceKeepAliveOwner
import moe.ouom.neriplayer.core.player.service.usb.isUsbDeviceAttached
import moe.ouom.neriplayer.core.player.service.usb.launchUsbDeviceAttach
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.media.session.MediaSession
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.ViewConfiguration
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.withIndex
import moe.ouom.neriplayer.core.player.timer.sleepTimerNotificationKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lan.LanPlaybackArtwork
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.observeColorOsLyricMetadata
import moe.ouom.neriplayer.core.player.audio.focus.StartupAudioFocusController
import moe.ouom.neriplayer.core.player.persistence.preloadRestoredPlayerState
import moe.ouom.neriplayer.core.player.usb.device.readUsbDeviceInfo
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.path.sameUsbExclusiveAudioPathConfiguration
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.core.player.usb.system.UsbExclusiveSystemSoundGuard
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.settings.playback.DEFAULT_PLAYBACK_SERVICE_IDLE_SHUTDOWN_MINUTES
import moe.ouom.neriplayer.data.settings.playback.PlaybackServiceIdleShutdownPreference
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshot
import moe.ouom.neriplayer.core.player.ltw.toSongItem
import moe.ouom.neriplayer.data.ltw.playback.currentTrack
import moe.ouom.neriplayer.core.player.service.car.CarMediaSessionCallback
import moe.ouom.neriplayer.core.player.service.car.CarMediaSessionControlPort
import moe.ouom.neriplayer.core.player.service.car.UCAR_ACTION_COLLECT
import moe.ouom.neriplayer.core.player.service.car.CarPlaybackModeCommand
import moe.ouom.neriplayer.core.player.service.car.CarPlaybackBindingOwner
import moe.ouom.neriplayer.core.player.service.car.androidCarMediaLibrary
import moe.ouom.neriplayer.core.player.service.car.carQueueIndex
import moe.ouom.neriplayer.core.player.service.car.clearCarQueueIdentityCache
import moe.ouom.neriplayer.core.player.service.car.library.CarPlaybackSelection
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import kotlin.time.Duration.Companion.milliseconds

private suspend inline fun <T> kotlinx.coroutines.flow.Flow<T>.collectSafely(
    source: String,
    crossinline action: suspend (T) -> Unit
) {
    while (true) {
        try {
            collect { value ->
                try {
                    action(value)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    NPLogger.e("NERI-APS", "$source collect handler failed", e)
                }
            }
            return
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            NPLogger.e("NERI-APS", "$source collect failed; restarting", e)
            delay(SERVICE_FLOW_COLLECTOR_RESTART_DELAY_MS.milliseconds)
        }
    }
}

private data class UsbExclusiveNativeServiceSignal(
    val opened: Boolean,
    val streaming: Boolean,
    val paused: Boolean,
    val transitioning: Boolean,
    val source: String,
    val handle: Long,
    val lastError: String?
)

internal const val MEDIA_SESSION_STOP_SOURCE = "media_session_stop"
internal const val PLAY_SONGS_AND_OPEN_NOW_PLAYING_SOURCE = "play_songs_and_open_now_playing"
private const val PLAYBACK_STATE_PROGRESS_BUCKET_MS = 2_000L
private const val SERVICE_FLOW_COLLECTOR_RESTART_DELAY_MS = 1_000L

internal fun isLocalPlaybackCommandSyncSource(
    source: String,
    hasLocalCurrentSong: Boolean = false
): Boolean {
    return source.startsWith("local_playback_command_") ||
        (hasLocalCurrentSong && source == PLAY_SONGS_AND_OPEN_NOW_PLAYING_SOURCE)
}

internal fun shouldStopServiceForExternalPauseCommand(
    source: String,
    stopServiceRequested: Boolean,
): Boolean {
    // 系统外部控制面板的 stop 经常只是"结束本次会话", 不能把当前队列一并释放掉
    return stopServiceRequested && source != MEDIA_SESSION_STOP_SOURCE
}

internal fun shouldStartPlaybackWidgetActionInForeground(
    serviceInstanceActive: Boolean,
    serviceForegroundActive: Boolean,
): Boolean {
    return !serviceInstanceActive || !serviceForegroundActive
}

internal fun isSupportedPlaybackWidgetAction(action: String): Boolean {
    return when (action) {
        AudioPlayerService.ACTION_PLAY,
        AudioPlayerService.ACTION_PAUSE,
        AudioPlayerService.ACTION_RESTORE_VOLUME,
        AudioPlayerService.ACTION_TOGGLE_PLAY_PAUSE,
        AudioPlayerService.ACTION_NEXT,
        AudioPlayerService.ACTION_PREV,
        AudioPlayerService.ACTION_TOGGLE_FAV,
        AudioPlayerService.ACTION_TOGGLE_FLOATING_LYRICS -> true
        else -> false
    }
}

internal fun Intent.usbDeviceExtra(): UsbDevice? = readUsbDeviceInfo {
    IntentCompat.getParcelableExtra(this, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
}

internal fun shouldSkipRedundantSyncServiceStart(
    source: String,
    lastSuccessfulSource: String?,
    lastSuccessfulStartElapsedRealtime: Long,
    nowElapsedRealtime: Long,
    dedupeWindowMs: Long = 1500L
): Boolean {
    if (source != APP_BOOTSTRAP_START_SOURCE) {
        return false
    }
    if (lastSuccessfulStartElapsedRealtime <= 0L) {
        return false
    }
    if (lastSuccessfulSource == null) {
        return false
    }
    val elapsed = nowElapsedRealtime - lastSuccessfulStartElapsedRealtime
    return elapsed in 0L..dedupeWindowMs
}

fun shouldSkipLocalPlaybackSyncServiceStart(
    source: String,
    serviceReady: Boolean,
    hasItems: Boolean,
    hasLocalCurrentSong: Boolean = false,
    usbExclusivePlaybackActive: Boolean = false
): Boolean {
    if (!isLocalPlaybackCommandSyncSource(source, hasLocalCurrentSong)) {
        return false
    }
    if (usbExclusivePlaybackActive) {
        return false
    }
    return serviceReady && hasItems
}

internal fun shouldSkipFullSyncForLocalPlaybackAction(
    source: String,
    foregroundStarted: Boolean,
    hasItems: Boolean,
    hasCurrentSong: Boolean,
    hasLocalCurrentSong: Boolean = false,
    usbExclusivePlaybackActive: Boolean = false
): Boolean {
    if (!isLocalPlaybackCommandSyncSource(source, hasLocalCurrentSong)) {
        return false
    }
    if (usbExclusivePlaybackActive) {
        return false
    }
    return foregroundStarted && hasItems && hasCurrentSong
}

private fun Context.findActivityReadyForDirectServiceStart(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) {
            val isDestroyed: Boolean = current.isDestroyed
            val lifecycleState = (current as? LifecycleOwner)?.lifecycle?.currentState
            return current.takeIf {
                canUseDirectPlaybackServiceStart(
                    isFinishing = it.isFinishing,
                    isDestroyed = isDestroyed,
                    lifecycleState = lifecycleState,
                    hasWindowFocus = it.hasWindowFocus()
                )
            }
        }
        current = current.baseContext
    }
    return null
}

@Suppress("unused")
class AudioPlayerService : Service() {

    companion object {
        const val ACTION_PLAY = "moe.ouom.neriplayer.action.PLAY"
        const val ACTION_PAUSE = "moe.ouom.neriplayer.action.PAUSE"
        const val ACTION_RESTORE_VOLUME = "moe.ouom.neriplayer.action.RESTORE_VOLUME"
        const val ACTION_TOGGLE_PLAY_PAUSE =
            "moe.ouom.neriplayer.action.TOGGLE_PLAY_PAUSE"
        const val ACTION_STOP = "moe.ouom.neriplayer.action.STOP"
        const val ACTION_NEXT = "moe.ouom.neriplayer.action.NEXT"
        const val ACTION_PREV = "moe.ouom.neriplayer.action.PREV"
        const val ACTION_SYNC = "moe.ouom.neriplayer.action.SYNC"
        const val ACTION_TOGGLE_FAV = "moe.ouom.neriplayer.action.TOGGLE_FAVORITE"
        const val ACTION_TOGGLE_FLOATING_LYRICS =
            "moe.ouom.neriplayer.action.TOGGLE_FLOATING_LYRICS"
        private const val LEGACY_ACTION_HIDE_FLOATING_LYRICS =
            "moe.ouom.neriplayer.action.HIDE_FLOATING_LYRICS"
        const val EXTRA_START_SOURCE = "audio_service_start_source"
        internal const val EXTRA_FOREGROUND_START_REQUESTED = "audio_service_foreground_start_requested"
        internal const val ACTION_BIND_CAR = "moe.ouom.neriplayer.action.BIND_CAR"

        internal const val NOTIFICATION_ID = 1
        internal const val CHANNEL_ID = "neriplayer_playback_channel"
        private const val SYNC_START_DEDUPE_WINDOW_MS = 1500L
        @Volatile
        @VisibleForTesting internal var lastSuccessfulSyncStartElapsedRealtime: Long = 0L
        @Volatile
        @VisibleForTesting internal var lastSuccessfulSyncStartSource: String? = null
        @Volatile
        @VisibleForTesting internal var isServiceInstanceActive: Boolean = false
        @Volatile
        @VisibleForTesting internal var isServiceForegroundActive: Boolean = false
        @Volatile
        @VisibleForTesting internal var activeServiceInstance: AudioPlayerService? = null

        fun isReadyForPassiveLocalPlaybackSync(): Boolean {
            return isServiceInstanceActive && isServiceForegroundActive
        }

        fun isInstanceActiveForDiagnostics(): Boolean = isServiceInstanceActive

        fun isForegroundActiveForDiagnostics(): Boolean = isServiceForegroundActive

        internal fun publishCurrentLanArtwork() {
            val service = activeServiceInstance ?: return
            val song = service.playerHost.currentSongFlow.value
            service.publishLanArtwork(song, service.artworkOwner.snapshotFor(song))
        }

        fun refreshPlaybackWidgetsFromActiveService(reason: String): Boolean {
            val service = activeServiceInstance ?: return false
            NPLogger.d("NERI-APS", "Refreshing playback widgets from active service: reason=$reason")
            service.updatePlaybackWidget(force = true)
            return true
        }

        /** 通知快照里没有图标，换图标后需要强制重发才会更新 */
        fun refreshAppIconFromActiveService(): Boolean {
            val service = activeServiceInstance ?: return false
            service.updateNotification(force = true)
            service.updatePlaybackWidget(force = true)
            return true
        }

        internal fun refreshPlaybackWidgetAfterSeekFromActiveService(reason: String): Boolean {
            val service = activeServiceInstance ?: return false
            NPLogger.d(
                "NERI-APS",
                "Refreshing playback widget after seek from active service: reason=$reason"
            )
            service.updatePlaybackWidget(force = true)
            return true
        }

        internal fun reassertForegroundForActiveUsbExclusivePlayback(reason: String) {
            activeServiceInstance?.requestUsbExclusiveBackgroundForegroundReassert(reason)
        }

        internal fun updateUsbExclusiveBackgroundAudioAnchor(reason: String) {
            activeServiceInstance?.updateUsbExclusiveBackgroundAudioAnchor(reason)
        }

        fun createSyncIntent(context: Context, source: String): Intent {
            return Intent(context, AudioPlayerService::class.java).apply {
                action = ACTION_SYNC
                putExtra(EXTRA_START_SOURCE, source)
            }
        }

        fun startSyncService(
            context: Context,
            source: String,
            forceForeground: Boolean = false
        ): Boolean {
            if (PlayerDependencies.presentation.shouldEnterSafeMode(context)) {
                NPLogger.w("NERI-APS", "Skip sync service start while safe mode is active: source=$source")
                return false
            }
            val nowElapsedRealtime = SystemClock.elapsedRealtime()
            if (
                shouldSkipRedundantSyncServiceStart(
                    source = source,
                    lastSuccessfulSource = lastSuccessfulSyncStartSource,
                    lastSuccessfulStartElapsedRealtime = lastSuccessfulSyncStartElapsedRealtime,
                    nowElapsedRealtime = nowElapsedRealtime,
                    dedupeWindowMs = SYNC_START_DEDUPE_WINDOW_MS
                )
            ) {
                NPLogger.d(
                    "NERI-APS",
                    "Skip redundant sync start: source=$source lastSource=$lastSuccessfulSyncStartSource"
                )
                return true
            }
            val intent = createSyncIntent(context, source)
            val callerHasResumedUi = context.findActivityReadyForDirectServiceStart() != null
            val shouldStartInForeground = shouldUseForegroundServiceStart(
                callerHasResumedUi = callerHasResumedUi
            )
            return try {
                if (shouldStartInForeground) {
                    intent.putExtra(EXTRA_FOREGROUND_START_REQUESTED, true)
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
                lastSuccessfulSyncStartElapsedRealtime = nowElapsedRealtime
                lastSuccessfulSyncStartSource = source
                true
            } catch (error: IllegalStateException) {
                if (!isServiceStartNotAllowedFailure(error)) {
                    throw error
                }
                NPLogger.w(
                    "NERI-APS",
                    "Deferred audio service start: source=$source foreground=$shouldStartInForeground resumedUi=$callerHasResumedUi",
                    error
                )
                false
            }
        }

        fun dispatchPlaybackWidgetAction(
            context: Context,
            action: String,
        ): Boolean {
            if (!isSupportedPlaybackWidgetAction(action)) {
                NPLogger.w("NERI-APS", "Ignoring unsupported playback widget action: $action")
                return false
            }
            if (PlayerDependencies.presentation.shouldEnterSafeMode(context)) {
                NPLogger.w("NERI-APS", "Skipping playback widget action in safe mode: $action")
                return false
            }
            val intent = Intent(context, AudioPlayerService::class.java).apply {
                this.action = action
                putExtra(EXTRA_START_SOURCE, "app_widget")
            }
            val startInForeground = shouldStartPlaybackWidgetActionInForeground(
                serviceInstanceActive = isServiceInstanceActive,
                serviceForegroundActive = isServiceForegroundActive,
            )
            return startServiceOrLogDeferral(context, intent, startInForeground) {
                "Playback widget action could not start service: action=$action foreground=$startInForeground"
            }
        }

        /** 服务已停止时由 [PlaybackMediaButtonReceiver] 转交耳机按键，系统投递时已临时允许前台启动 */
        fun dispatchMediaButtonFromReceiver(context: Context, mediaButtonIntent: Intent): Boolean {
            if (PlayerDependencies.presentation.shouldEnterSafeMode(context)) {
                NPLogger.w("NERI-APS", "Skipping media button in safe mode")
                return false
            }
            val intent = Intent(mediaButtonIntent).apply {
                setClass(context, AudioPlayerService::class.java)
                putExtra(EXTRA_START_SOURCE, "media_button_receiver")
                putExtra(EXTRA_FOREGROUND_START_REQUESTED, true)
            }
            return startServiceOrLogDeferral(context, intent, startInForeground = true) {
                "Media button could not start service"
            }
        }

        private fun startServiceOrLogDeferral(
            context: Context,
            intent: Intent,
            startInForeground: Boolean,
            failureMessage: () -> String,
        ): Boolean = try {
            if (startInForeground) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
            true
        } catch (error: IllegalStateException) {
            if (!isServiceStartNotAllowedFailure(error)) {
                throw error
            }
            NPLogger.w("NERI-APS", failureMessage(), error)
            false
        }
    }

    private val playerHost: PlaybackServicePlayerHost = PlayerManagerPlaybackServiceHostPort
    private var becomingNoisyReceiver: BroadcastReceiver? = null

    @VisibleForTesting internal val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, throwable ->
            NPLogger.e("NERI-AudioService", "Uncaught coroutine exception in serviceScope", throwable)
        }
    )
    private inner class UsbKeepAliveHost : UsbExclusiveKeepAliveServiceHost {
        override fun foregroundStarted(): Boolean = isForegroundStarted
        override fun reassertForeground(reason: String): Boolean =
            reassertForegroundForUsbExclusiveBackground(reason)
        override fun ensureForeground(): Boolean = ensureForegroundStarted()
        override fun onForegroundFailure(reason: String) {
            handleForegroundPromotionFailure(reason)
        }
        override fun updatePlaybackPresentation() {
            updatePlaybackState(force = true)
            updateNotification()
        }
    }

    private val usbKeepAliveOwner = UsbExclusiveServiceKeepAliveOwner(
        scope = serviceScope,
        port = AndroidUsbExclusiveKeepAlivePort(this, UsbKeepAliveHost(), playerHost),
    )
    private val dlnaKeepAliveController = DlnaServiceKeepAliveController(
        context = this,
        scope = serviceScope,
        host = UsbKeepAliveHost(),
        playerHost = PlayerManagerDlnaSessionHostPort,
    )
    @VisibleForTesting internal val artworkOwnerDelegate = lazy {
        PlaybackArtworkOwner(
            resolver = PlaybackCoverSourceResolver(AndroidPlaybackCoverSources(applicationContext)),
            loader = CoilPlaybackArtworkBitmapLoader(applicationContext),
            clock = AndroidPlaybackArtworkClock,
            scope = serviceScope,
            ioDispatcher = Dispatchers.IO,
            onChange = ::onArtworkChanged,
        )
    }
    private val artworkOwner: PlaybackArtworkOwner get() = artworkOwnerDelegate.value
    @VisibleForTesting internal var presentationPortDelegate = lazy {
        AndroidPlaybackServicePresentationPort(this, ::postForegroundNotification)
    }
    private val presentationPort: AndroidPlaybackServicePresentationPort get() = presentationPortDelegate.value
    @VisibleForTesting internal var presentationOwnerDelegate = lazy {
        PlaybackServicePresentationOwner(
            source = AndroidPlaybackServicePresentationSource(this, playerHost),
            port = presentationPort,
            artwork = artworkOwner,
            scope = serviceScope,
        )
    }
    private val presentationOwner: PlaybackServicePresentationOwner get() = presentationOwnerDelegate.value

    private fun onArtworkChanged(change: PlaybackArtworkChange) {
        if (change == PlaybackArtworkChange.RESOLUTION_FINISHED_EMPTY) {
            updatePlaybackWidget(force = true)
            return
        }
        refreshArtworkPresentation(change)
    }

    private fun refreshArtworkPresentation(change: PlaybackArtworkChange) {
        if (change == PlaybackArtworkChange.SOURCE_RESOLVED) presentationOwner.invalidateMetadataSnapshot()
        updateMetadata()
        updateNotification()
    }

    @VisibleForTesting internal var allowServiceRestart = true
    @VisibleForTesting internal var hasReceivedStartCommand = false
    @VisibleForTesting internal var isForegroundStarted = false
    private var statusBarLyricState = resolveStatusBarLyricNotificationState(
        enabled = false,
        line = null,
    )
    private var floatingLyricsEnabledForNotification = false
    private val screenInteractive = MutableStateFlow(true)
    @VisibleForTesting internal val screenInteractiveMonitor = ScreenInteractiveMonitor(this, ::onScreenInteractiveChanged)
    private var usbDeviceAttachHandlingEnabled = true
    @VisibleForTesting internal var playerInitializationJob: Job? = null
    @VisibleForTesting internal var playerRuntimeReady = false
    private val carPlaybackBinding = CarPlaybackBindingOwner {
        presentationOwner.sessionOrNull()?.sessionToken
    }
    @VisibleForTesting internal var keepPlayerRuntimeAfterServiceStop = false
    @VisibleForTesting internal val pendingStartCommands = ArrayDeque<PendingStartCommand>()
    @VisibleForTesting internal val pendingPlayerActions = ArrayDeque<() -> Unit>()
    @VisibleForTesting internal var latestStartId = 0
    @VisibleForTesting internal val idleShutdownCoordinator = PlaybackServiceIdleShutdownCoordinator(
        scope = serviceScope,
        delayMs = PlaybackServiceIdleShutdownPreference.delayMs(
            DEFAULT_PLAYBACK_SERVICE_IDLE_SHUTDOWN_MINUTES
        ),
        isEligible = ::isEligibleForIdleShutdown,
        currentStartId = { latestStartId },
        onShutdown = ::stopIdlePlaybackService,
    )

    private fun shouldKeepServiceSticky(): Boolean {
        if (!playerRuntimeReady) return false
        val playbackSurfaceAvailable = hasPlaybackSurfaceContent()
        if (!playbackSurfaceAvailable) return false
        return shouldKeepPlaybackServiceSticky(
            playerRuntimeReady = true,
            hasPlaybackSurfaceContent = true,
            hasResumableQueue = playerHost.hasItems(),
            foregroundPlaybackRequired = playerHost.shouldRunPlaybackServiceInForeground(),
            listenTogetherSessionActive = isListenTogetherSessionActive(),
        )
    }

    private fun buildStateSummary(): String {
        return "hasItems=${playerHost.hasItems()} currentSong=${playerHost.currentSongFlow.value != null} " +
            "isPlaying=${playerHost.isPlayingFlow.value} " +
            "transportActive=${playerHost.isTransportActiveWithoutInitialization()} " +
            "listenTogetherActive=${isListenTogetherSessionActive()} foreground=$isForegroundStarted " +
            "runtimeReady=$playerRuntimeReady allowRestart=$allowServiceRestart"
    }

    private fun deferStartCommandUntilRuntimeReady(intent: Intent?, flags: Int, startId: Int) {
        // 会话此时已能直接收到后续按键，首个按键若等到就绪才重放，一次双击会被拆成两次单击
        dispatchMediaButtonIntent(intent)
        pendingStartCommands.addLast(PendingStartCommand.withoutHandledExtras(intent, flags, startId))
        NPLogger.d(
            "NERI-APS",
            "Deferring start command until player runtime is ready: action=${intent?.action} startId=$startId"
        )
    }

    @VisibleForTesting
    internal fun drainPendingStartCommands() {
        if (pendingStartCommands.isEmpty()) return
        val commands = pendingStartCommands.toList()
        pendingStartCommands.clear()
        commands.forEach { command ->
            onStartCommand(command.intent, command.flags, command.startId)
        }
    }

    private fun drainPendingPlayerActions() {
        if (pendingPlayerActions.isEmpty()) return
        val actions = pendingPlayerActions.toList()
        pendingPlayerActions.clear()
        actions.forEach { it() }
    }

    private fun runWhenPlayerRuntimeReady(source: String, action: () -> Unit) {
        if (!playerRuntimeReady) initializePlayerRuntime()
        if (playerRuntimeReady) {
            action()
            return
        }
        pendingPlayerActions.addLast(action)
        NPLogger.d("NERI-APS", "Deferring player action until runtime is ready: source=$source")
    }

    private fun refreshFavoriteSongKeys(): Boolean = presentationOwner.refreshFavoriteSongKeys()

    private fun refreshIdleShutdown(reason: String) {
        NPLogger.d("NERI-APS", "Refresh idle shutdown: reason=$reason")
        idleShutdownCoordinator.refresh()
    }

    private fun stopIdlePlaybackService(scheduledStartId: Int) {
        NPLogger.i("NERI-APS", "Stopping idle playback service startId=$scheduledStartId")
        playerHost.scheduleStatePersist(
            positionMs = playerHost.playbackPositionFlow.value,
            shouldResumePlayback = false,
            debounceMs = 0L,
        )
        flushPlaybackStatsSafely("service_idle_shutdown", "idle shutdown")
        stopServiceKeepingPlayerRuntime(scheduledStartId, "idle_timeout")
    }

    @VisibleForTesting internal fun stopServiceForUnavailableRestoredSource(startId: Int) {
        if (startId != latestStartId || !isEligibleForIdleShutdown()) return
        stopServiceKeepingPlayerRuntime(startId, "restored_source_unavailable")
    }

    private fun stopServiceKeepingPlayerRuntime(startId: Int, reason: String) {
        idleShutdownCoordinator.cancel()
        allowServiceRestart = false
        hasReceivedStartCommand = false
        keepPlayerRuntimeAfterServiceStop = true
        stopForegroundIfStarted(reason)
        if (startId > 0) {
            stopSelfResult(startId)
        } else {
            stopSelf()
        }
    }

    private fun isEligibleForIdleShutdown(): Boolean {
        if (!hasReceivedStartCommand) return false
        val playerInitialized = playerHost.initialized
        val nativeState = UsbExclusiveSessionController.state.value
        val usbSessionActiveOrTransitioning = nativeState.opened ||
            nativeState.streaming ||
            nativeState.transitioning ||
            UsbExclusiveSessionController.nativeCloseInFlightCount() > 0
        return shouldSchedulePlaybackServiceIdleShutdown(
            playerInitialized = playerInitialized,
            hasPlaybackSurfaceContent = hasPlaybackSurfaceContent(),
            transportActive = playerInitialized &&
                playerHost.isTransportActiveWithoutInitialization(),
            transportBuffering = playerInitialized && playerHost.isTransportBuffering(),
            listenTogetherSessionActive = isListenTogetherSessionActive(),
            usbSessionActiveOrTransitioning = usbSessionActiveOrTransitioning,
            sleepTimerActive = playerInitialized &&
                playerHost.sleepTimerStateFlow.value.isActive,
        )
    }

    private fun updateUsbExclusiveBackgroundAudioAnchor(reason: String) {
        usbKeepAliveOwner.updateAnchor(reason)
        dlnaKeepAliveController.update(reason)
    }

    private fun updateUsbExclusiveServiceKeepAlive(reason: String) {
        if (!hasReceivedStartCommand) return
        usbKeepAliveOwner.update(reason)
        dlnaKeepAliveController.update(reason)
    }

    private fun requestUsbExclusiveBackgroundForegroundReassert(reason: String) {
        if (!hasReceivedStartCommand) return
        usbKeepAliveOwner.requestBackgroundForegroundReassert(reason)
    }

    @VisibleForTesting internal val mediaSessionCallback = CarMediaSessionCallback(object : CarMediaSessionControlPort {
        override fun runWhenReady(source: String, action: () -> Unit) = runWhenPlayerRuntimeReady(source, action)
        override fun runWhenLibraryReady(source: String, action: () -> Unit) = runWhenPlayerRuntimeReady(source) {
            serviceScope.launch {
                val ready = withTimeoutOrNull(10_000L) { playerHost.localPlaylistsReadyFlow.first { it } }
                if (ready == true) action()
            }
        }
        override fun library() = androidCarMediaLibrary(this@AudioPlayerService)
        override fun resume() = resumeFromMediaSession()
        override fun playSelection(selection: CarPlaybackSelection) = playCarSelection(selection)
        override fun playQueueItem(id: Long) {
            val queue = playerHost.currentQueueSnapshot()
            val index = carQueueIndex(queue.playlist, id, queue.currentIndex) ?: return
            if (!promoteMediaSessionPlayback()) return
            playerHost.playFromQueue(index)
            updateAll()
        }
        override fun pause(source: String, stopService: Boolean) = handleExternalPauseCommand(source, stopService)
        override fun next() = skipFromMediaSession(playerHost::next)
        override fun previous() = skipFromMediaSession(playerHost::previous)
        override fun seek(positionMs: Long) {
            playerHost.seekTo(positionMs)
            updatePlaybackState(force = true)
            updateNotification()
            updatePlaybackWidget(force = true)
        }
        override fun seekBy(deltaMs: Long) {
            val duration = playerHost.currentSongFlow.value?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
            seek((playerHost.playbackPositionFlow.value + deltaMs).coerceIn(0L, duration))
        }
        override fun customAction(action: String, extras: Bundle?) = handleMediaSessionCustomAction(action, extras)
        override fun changePlaybackMode(command: CarPlaybackModeCommand) = command.applyTo(playerHost).also { updateAll() }
        // 读取播放快照会触发同步初始化，运行时就绪前按未播放处理，由 onPlay 排队
        override fun isPlaybackActive() = playerRuntimeReady && presentationOwner.isPlaybackControlPlaying()
        override fun scheduleMediaButtonClickTimeout(action: () -> Unit): () -> Unit {
            // 与系统默认双击判定使用同一间隔，单击的响应延迟不变
            val job = serviceScope.launch {
                delay(ViewConfiguration.getDoubleTapTimeout().toLong().milliseconds)
                action()
            }
            return { job.cancel() }
        }
    })

    private fun skipFromMediaSession(skip: () -> Unit) {
        if (!promoteMediaSessionPlayback()) return
        skip()
        updateAll()
    }

    private fun resumeFromMediaSession() {
        if (!playerHost.hasItems() && !playerHost.audioRouteMuteSuppressedFlow.value) return
        if (!promoteMediaSessionPlayback()) return
        if (playerHost.audioRouteMuteSuppressedFlow.value) playerHost.restoreAudioRouteMute()
        else playerHost.play()
        updateAll()
        refreshIdleShutdown("media_session_play")
    }

    private fun playCarSelection(selection: CarPlaybackSelection) {
        val song = selection.songs.getOrNull(selection.startIndex) ?: return
        if (playerHost.shouldBlockLocalSongSwitch(song, PlaybackCommandSource.LOCAL)) return
        if (!promoteMediaSessionPlayback()) return
        val playlistId = selection.localPlaylistId
        if (playlistId == null) playerHost.playPlaylist(selection.songs, selection.startIndex)
        else playerHost.playLocalPlaylist(playlistId, selection.songs, selection.startIndex)
        updateAll()
        refreshIdleShutdown("car_media_selection")
    }

    private fun promoteMediaSessionPlayback(): Boolean {
        if (!isForegroundStarted) {
            if (!startSyncService(this, "car_media_play", forceForeground = true)) return false
            if (!ensureForegroundStarted()) {
                handleForegroundPromotionFailure("car_media_play")
                return false
            }
        }
        keepPlayerRuntimeAfterServiceStop = false
        return true
    }

    private fun handleMediaSessionCustomAction(action: String, extras: Bundle?) {
        when (action) {
            UCAR_ACTION_COLLECT -> presentationOwner.handleUcarCollect(extras, playerHost::setFavorite)
            ACTION_TOGGLE_FAV -> if (canToggleFavoriteFromExternalSurface(playerHost.currentSongFlow.value)) {
                playerHost.toggleCurrentFavorite()
            }
            ACTION_TOGGLE_FLOATING_LYRICS -> applyFloatingLyricsExternalAction(legacyHideAction = false)
            LEGACY_ACTION_HIDE_FLOATING_LYRICS -> applyFloatingLyricsExternalAction(legacyHideAction = true)
            else -> return
        }
        updateAll()
    }

    @VisibleForTesting internal fun updateCarQueue() {
        // 没有会话时不用下发队列
        if (presentationOwner.sessionOrNull() == null) return
        val queue = playerHost.currentQueueSnapshot()
        // 队列当前项的标题在蓝牙输出下要跟随歌词, 交给 owner 统一发布,
        // 避免这里把 owner 刚同步的当前项覆盖回歌名。
        presentationOwner.publishCarQueue(
            songs = queue.playlist,
            selectedIndex = queue.currentIndex,
        )
    }

    private fun dispatchMediaButtonIntent(intent: Intent?) {
        presentationOwner.dispatchMediaButtonIntent(intent)
    }

    private fun handleExternalPauseCommand(source: String, stopService: Boolean = false) {
        NPLogger.d("NERI-APS", "Received external pause command: source=$source")
        if (playerHost.shouldIgnoreExternalPauseCommand(source)) {
            NPLogger.w(
                "NERI-APS",
                "Ignored guarded external pause command: source=$source"
            )
            updatePlaybackState(force = true)
            updateNotification()
            updatePlaybackWidget(force = true)
            return
        }
        playerHost.pause()
        updateAll()
        refreshIdleShutdown("external_pause:$source")
        val shouldStopService = shouldStopServiceForExternalPauseCommand(source, stopService)
        if (stopService && !shouldStopService) {
            NPLogger.w("NERI-APS", "Treating external stop as pause-only: source=$source")
        }
        if (shouldStopService) {
            allowServiceRestart = false
            stopForegroundIfStarted("external_pause_command:$source")
            stopSelf()
        }
    }

    private fun isFloatingLyricsCurrentlyEnabled(): Boolean {
        return isFloatingLyricsEffectivelyEnabled(
            enabled = floatingLyricsEnabledForNotification,
        )
    }

    private fun applyFloatingLyricsExternalAction(legacyHideAction: Boolean) {
        presentationOwner.applyFloatingLyricsExternalAction(
            currentEnabled = isFloatingLyricsCurrentlyEnabled(),
            legacyHideAction = legacyHideAction,
        )
    }

    override fun onCreate() {
        super.onCreate()
        if (PlayerDependencies.presentation.shouldEnterSafeMode(this)) {
            isServiceInstanceActive = false
            allowServiceRestart = false
            NPLogger.w("NERI-APS", "onCreate ignored because safe mode is active")
            return
        }
        markServiceInstanceActive()
        ensurePlaybackNotificationChannel()
    }

    private fun markServiceInstanceActive() { // 前台失败后存活的服务不再走 onCreate，每次启动都要恢复
        allowServiceRestart = true
        isServiceInstanceActive = true
        activeServiceInstance = this
    }

    private fun startPlaybackService() {
        if (presentationOwner.sessionOrNull() == null) {
            presentationOwner.initializeSession(mediaSessionCallback)
            dlnaKeepAliveController.onSessionInitialized()
            screenInteractiveMonitor.start()
        }
        initializePlayerRuntime()
    }

    private fun initializePlayerRuntime() {
        if (playerHost.initialized) {
            finishPlayerRuntimeSetup()
            return
        }
        if (playerInitializationJob?.isActive == true) return
        // 预读失败时清理本次启动，避免留下前台通知和排队命令
        playerInitializationJob = serviceScope.launch(CoroutineExceptionHandler { _, error ->
            NPLogger.e("NERI-APS", "Player runtime initialization threw", error)
            handleForegroundPromotionFailure("player_initialize_exception")
        }) {
            awaitConcurrentPlayerInitialization()
            if (playerHost.initialized) {
                finishPlayerRuntimeSetup()
                return@launch
            }
            val app = application as Application
            val playbackPreferences = withContext(Dispatchers.IO) {
                readPlaybackPreferenceSnapshot(app)
            }
            val restorationPreload = preloadRestoredPlayerState(
                app = app,
                keepLastPlaybackProgressEnabled = playbackPreferences.keepLastPlaybackProgress,
                keepPlaybackModeStateEnabled = playbackPreferences.keepPlaybackModeState,
            )
            playerHost.initializePreloadedRestoration(
                app = app,
                startupPlaybackPreferences = playbackPreferences,
                restorationPreload = restorationPreload,
            )
            awaitConcurrentPlayerInitialization()
            check(playerHost.initialized) { "Player runtime initialization failed" }
            finishPlayerRuntimeSetup()
        }
    }

    private suspend fun awaitConcurrentPlayerInitialization() {
        repeat(400) {
            if (!playerHost.initializationInProgress) return
            delay(25L.milliseconds)
        }
    }

    @VisibleForTesting internal fun finishPlayerRuntimeSetup() {
        if (playerRuntimeReady) return
        playerRuntimeReady = true
        carPlaybackBinding.markRuntimeReady(true)
        refreshFavoriteSongKeys()

        serviceScope.launch {
            PlayerDependencies.repositories.settingsRepo.playbackServiceIdleShutdownMinutesFlow
                .collectSafely("playbackServiceIdleShutdownMinutesFlow") { minutes ->
                    val delayMs = PlaybackServiceIdleShutdownPreference.delayMs(minutes)
                    NPLogger.i(
                        "NERI-APS",
                        "Playback service idle shutdown updated: minutes=$minutes delayMs=$delayMs"
                    )
                    idleShutdownCoordinator.updateDelayMs(delayMs)
                }
        }
        serviceScope.launch {
            PlayerDependencies.repositories.settingsRepo.usbDeviceAttachHandlingEnabledFlow
                .collectSafely("usbDeviceAttachHandlingEnabledFlow") { enabled ->
                    usbDeviceAttachHandlingEnabled = enabled
                }
        }
        serviceScope.launch {
            playerHost.currentQueueFlow.collectSafely("carQueueFlow") {
                updateCarQueue()
                updateMetadata()
                updatePlaybackState(force = true)
            }
        }
        serviceScope.launch {
            playerHost.currentSongFlow.collectSafely("currentSongFlow") {
                if (it == null && !hasPlaybackSurfaceContent()) {
                    if (!hasReceivedStartCommand || pendingStartCommands.isNotEmpty()) {
                        return@collectSafely
                    }
                    NPLogger.w("NERI-APS", "currentSongFlow requested self-stop because playback surface is empty")
                    stopForegroundIfStarted("playlist_became_empty")
                    stopSelf()
                    return@collectSafely
                }
                updateMetadata()
                updateCarQueue()
                updatePlaybackState(force = true)
                updateNotification()
                updateUsbExclusiveServiceKeepAlive("current_song")
                refreshIdleShutdown("current_song")
            }
        }
        val listenTogetherSessionManager = PlayerDependencies.listenTogether
        serviceScope.launch {
            moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.activeFlow.collectSafely("lanSessionActive") {
                handleListenTogetherServiceStateChanged("lan_session")
                refreshIdleShutdown("lan_session")
            }
        }
        serviceScope.launch {
            listenTogetherSessionManager.sessionState.collectSafely("listenTogetherSessionState") {
                handleListenTogetherServiceStateChanged("session")
                refreshIdleShutdown("listen_together_session")
            }
        }
        serviceScope.launch {
            listenTogetherSessionManager.roomState.collectSafely("listenTogetherRoomState") {
                handleListenTogetherServiceStateChanged("room")
                refreshIdleShutdown("listen_together_room")
            }
        }
        serviceScope.launch {
            playerHost.playlistsFlow.collectSafely("playlistsFlow") {
                if (!refreshFavoriteSongKeys()) return@collectSafely
                updatePlaybackState(force = true)
                updateNotification()
            }
        }
        serviceScope.launch {
            playerHost.localPlaylistsReadyFlow.collectSafely("localPlaylistsReadyFlow") {
                refreshFavoriteSongKeys()
                updatePlaybackState(force = true)
                updateNotification()
            }
        }
        serviceScope.launch {
            PlayerDependencies.downloads.downloadPresenceVersion
                .collectSafely("downloadPresenceVersion") {
                    updateMetadata()
                    updateNotification()
                }
        }
        serviceScope.launch {
            playerHost.externalBluetoothLyricPayloadFlow.collectSafely(
                "externalBluetoothLyricPayloadFlow"
            ) {
                refreshLyricMetadata()
            }
        }
        // 「蓝牙外接设备翻译歌词」开关变化时 payload 未必变化: 灵动岛等其它功能开着时
        // payload 一直带翻译, 收集器不会发新值, 车机上的译文就留着旧的。这里直接观察
        // 开关本身, 让开关立刻生效。
        // 收集到的值直接用上: PlayerManager 的状态由另一个收集器写入, 两者没有先后保证,
        // 这里若去读它可能拿到旧值, 开关就白切了。
        serviceScope.launch {
            PlayerDependencies.repositories.settingsRepo.externalBluetoothTranslationEnabledFlow
                .distinctUntilChanged()
                .collectSafely("externalBluetoothTranslationEnabledFlow") { enabled ->
                    updateMetadata(enabled)
                }
        }
        serviceScope.observeColorOsLyricMetadata(
            playerHost.colorOsLyricTimelineFlow, playerHost.colorOsLockscreenLyricsEnabledFlow,
        ) { refreshLyricMetadata() }
        serviceScope.launch {
            combine(playerHost.currentAudioDeviceFlow, playerHost.bluetoothOutputConnectedFlow) { _, _ -> Unit }
                .collectSafely("metadataAudioOutputs") { updateMetadata() }
        }

        serviceScope.launch {
            playerHost.isPlayingFlow.collectSafely("isPlayingFlow") {
                updatePlaybackState()
                updateNotification()
                updateUsbExclusiveServiceKeepAlive("is_playing")
                refreshIdleShutdown("is_playing")
            }
        }
        serviceScope.launch {
            playerHost.playbackControlPlayingFlow.collectSafely("playbackControlPlayingFlow") {
                // 在暂停调用内同步收集时加载任务尚未收尾，排到队尾再刷新，否则会话停在缓冲
                serviceScope.launch(Dispatchers.Main) { updatePlaybackState(force = true) }
                updateNotification()
                updateUsbExclusiveServiceKeepAlive("playback_control")
            }
        }
        serviceScope.launch {
            playerHost.audioRouteMuteSuppressedFlow.collectSafely("audioRouteMuteSuppressedFlow") {
                updateNotification()
            }
        }
        serviceScope.launch {
            playerHost.playWhenReadyFlow.collectSafely("playWhenReadyFlow") {
                updatePlaybackState()
                updateNotification()
                updateUsbExclusiveServiceKeepAlive("play_when_ready")
                refreshIdleShutdown("play_when_ready")
            }
        }
        serviceScope.launch {
            playerHost.playerPlaybackStateFlow.collectSafely("playerPlaybackStateFlow") {
                updatePlaybackState(force = true)
                updateNotification()
                updateUsbExclusiveServiceKeepAlive("player_state")
                refreshIdleShutdown("player_state")
            }
        }
        serviceScope.launch {
            UsbExclusiveSessionController.state
                .map { state ->
                    UsbExclusiveNativeServiceSignal(
                        opened = state.opened,
                        streaming = state.streaming,
                        paused = state.paused,
                        transitioning = state.transitioning,
                        source = state.source,
                        handle = state.handle,
                        lastError = state.lastError
                    )
                }
                .distinctUntilChanged()
                .collectSafely("usbExclusiveSessionState") {
                    updateUsbExclusiveServiceKeepAlive("usb_native_state")
                    refreshIdleShutdown("usb_native_state")
                }
        }
        serviceScope.launch {
            UsbExclusiveAudioPathTracker.state
                .distinctUntilChanged(::sameUsbExclusiveAudioPathConfiguration)
                .collectSafely("usbExclusiveAudioPathState") {
                    updateUsbExclusiveServiceKeepAlive("usb_path_state")
                    refreshIdleShutdown("usb_path_state")
                }
        }
        serviceScope.launch {
            DlnaCastManager.castStateFlow.collectSafely("dlnaCastState") { state ->
                dlnaKeepAliveController.onCastStateChanged(
                    state = state,
                    session = presentationOwner.sessionOrNull(),
                    localAudioAttributes = presentationPort.audioAttributes(),
                )
                updateMetadata()
                updatePlaybackState(force = true)
                updateNotification()
                refreshIdleShutdown("dlna_cast_state")
            }
        }
        serviceScope.launch {
            playerHost.playbackPositionFlow
                .map { positionMs ->
                    positionMs.coerceAtLeast(0L) / PLAYBACK_STATE_PROGRESS_BUCKET_MS
                }
                .distinctUntilChanged()
                .collectSafely("playbackPositionFlow") {
                    updatePlaybackState()
                }
        }
        serviceScope.launch {
            widgetProgressRefreshes()
                .collectSafely("playbackWidgetPositionFlow") {
                    updatePlaybackWidgetProgress()
                }
        }
        serviceScope.launch {
            playerHost.playbackSoundStateFlow.collectSafely("playbackSoundStateFlow") {
                updatePlaybackSoundPresentation()
            }
        }

        serviceScope.launch {
            playerHost.sleepTimerStateFlow.map(::sleepTimerNotificationKey).distinctUntilChanged()
                .collectSafely("sleepTimerState") {
                    updateNotification()
                    refreshIdleShutdown("sleep_timer")
                }
        }

        serviceScope.launch {
            statusBarLyricNotificationStateFlow(
                enabledFlow = PlayerDependencies.repositories.settingsRepo.statusBarLyricsEnabledFlow,
                lineFlow = playerHost.externalBluetoothLyricLineFlow,
                deviceSupported = FlymeStatusBarLyricSupport.isSupported,
            ).collectSafely("statusBarLyricNotificationStateFlow") { state ->
                if (statusBarLyricState != state) {
                    statusBarLyricState = state
                    updateNotification()
                }
            }
        }
        serviceScope.launch {
            PlayerDependencies.repositories.settingsRepo.floatingLyricsPreferencesFlow
                .map { it.enabled }
                .distinctUntilChanged()
                .collectSafely("floatingLyricsEnabledFlow") { enabled ->
                    if (floatingLyricsEnabledForNotification != enabled) {
                        floatingLyricsEnabledForNotification = enabled
                        updatePlaybackState(force = true)
                        updateNotification()
                        updatePlaybackWidget(force = true)
                    }
                }
        }
        val noisyReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                        if (playerHost.handleAudioBecomingNoisy()) {
                            NPLogger.d("NERI-APS", "Handled audio becoming noisy according to playback policy.")
                            updatePlaybackState(force = true)
                            updateNotification()
                        }
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        val detachedDevice = intent.usbDeviceExtra()
                        if (!UsbExclusiveSessionController.handleUsbDeviceDetached(detachedDevice)) {
                            return
                        }
                        NPLogger.w("NERI-APS", "active USB audio device detached")
                        moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.routeLossInterruptOrSuppress(
                            shouldMute = playerHost.shouldMuteListenTogetherListenerForAudioRouteLoss(),
                            reason = "listen_together_usb_output_disconnect"
                        )
                        StartupAudioFocusController.forceRelease("usb_device_detached")
                        playerHost.stopPlaybackAfterUsbExclusiveNativeFailure(
                            "usb_device_detached"
                        )
                        UsbExclusiveSystemSoundGuard.forceRelease(
                            this@AudioPlayerService,
                            "usb_device_detached"
                        )
                        updatePlaybackState(force = true)
                        updateNotification()
                    }
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        if (
                            !PlayerDependencies.presentation.shouldProcessUsbAttachedAction(
                                intent.action,
                                usbDeviceAttachHandlingEnabled
                            )
                        ) {
                            NPLogger.i("NERI-APS", "Ignored USB audio device attach by settings")
                            return
                        }
                        val attachedDevice = intent.usbDeviceExtra()
                        serviceScope.launchUsbDeviceAttach(
                            admit = {
                                UsbExclusiveSessionController.handleUsbDeviceAttached(applicationContext, attachedDevice) {
                                    isUsbDeviceAttached(attachedDevice)
                                }
                            }
                        ) {
                            NPLogger.i("NERI-APS", "USB audio device attached after active route detach")
                            playerHost.scheduleUsbExclusivePlaybackResumeAfterDeviceAttach("usb_device_attached")
                            updatePlaybackState(force = true)
                            updateNotification()
                        }
                    }
                }
            }
        }.also { becomingNoisyReceiver = it }
        val noisyIntentFilter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                noisyReceiver,
                noisyIntentFilter,
                RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(noisyReceiver, noisyIntentFilter)
        }

        updateMetadata()
        updatePlaybackState(force = true)
        updateNotification()
        updateUsbExclusiveServiceKeepAlive("service_create")
        refreshIdleShutdown("player_runtime_ready")
        drainPendingStartCommands()
        drainPendingPlayerActions()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val startSource = intent?.getStringExtra(EXTRA_START_SOURCE) ?: "unspecified"
        if (PlayerDependencies.presentation.shouldEnterSafeMode(this)) {
            // 安全模式只发布最小通知，满足前台启动契约后退出
            NPLogger.w(
                "NERI-APS",
                "onStartCommand short-circuited because safe mode is active source=$startSource"
            )
            isServiceInstanceActive = false
            allowServiceRestart = false
            startForegroundForSafeModeThenStop("safe_mode_start_command:$action:$startSource")
            return START_NOT_STICKY
        }
        markServiceInstanceActive()
        latestStartId = startId

        // 系统要求每次显式前台启动及时响应，应用内的前台状态可能与系统不同步
        val foregroundStartRequested = intent?.getBooleanExtra(EXTRA_FOREGROUND_START_REQUESTED, false) == true
        if (action != ACTION_STOP && (!isForegroundStarted || foregroundStartRequested)) {
            val notification = if (isForegroundStarted && playerRuntimeReady) buildNotification() else buildBootstrapNotification()
            if (!startForegroundImmediately(
                    notification,
                    "on_start_command:$action:$startSource",
                    verbose = false,
                )) {
                return handleForegroundPromotionFailure(
                    reason = "on_start_command:$action:$startSource",
                    startId = startId
                )
            }
        }
        keepPlayerRuntimeAfterServiceStop = false
        NPLogger.d(
            "NERI-APS",
            "onStartCommand action=$action source=$startSource flags=$flags startId=$startId ${buildStateSummary()}"
        )
        if (!playerRuntimeReady) startPlaybackService()
        hasReceivedStartCommand = true
        if (!playerRuntimeReady) {
            deferStartCommandUntilRuntimeReady(intent, flags, startId)
            return if (
                shouldUseStickyStartModeWhilePlayerRuntimeInitializes(
                    hasExplicitAction = action != null, isMediaButton = action == Intent.ACTION_MEDIA_BUTTON
                )
            ) {
                START_STICKY
            } else {
                START_REDELIVER_INTENT
            }
        }
        if (action == null && !hasPlaybackSurfaceContent()) {
            allowServiceRestart = false
            NPLogger.w("NERI-APS", "Stopping service because null action arrived without playback content")
            stopForegroundIfStarted("null_action_without_items")
            stopSelf()
            return START_NOT_STICKY
        }

        if (action != ACTION_STOP && action != null) {
            if (!ensureForegroundStarted()) {
                return handleForegroundPromotionFailure(
                    reason = "ensure_foreground:$action:$startSource",
                    startId = startId
                )
            }
        }

        dispatchMediaButtonIntent(intent)

        when (action) {
            ACTION_RESTORE_VOLUME -> {
                playerHost.restoreAudioRouteMute()
                updateAll()
            }
            ACTION_PLAY -> {
                val songList = IntentCompat.getParcelableArrayListExtra(
                    intent,
                    "playlist",
                    SongItem::class.java
                )
                val startIndex = intent.getIntExtra("index", 0)
                if (!songList.isNullOrEmpty()) {
                    playerHost.playPlaylist(songList, startIndex)
                } else if (playerHost.hasItems()) {
                    if (playerHost.audioRouteMuteSuppressedFlow.value) {
                        playerHost.restoreAudioRouteMute()
                    } else {
                        playerHost.play()
                    }
                }
                updateAll()
            }
            ACTION_PAUSE -> {
                handleExternalPauseCommand("intent_pause")
            }
            ACTION_TOGGLE_PLAY_PAUSE -> {
                if (playerHost.hasItems()) {
                    playerHost.togglePlayPause()
                }
                updateAll()
                refreshIdleShutdown("widget_toggle_play_pause")
            }
            ACTION_NEXT -> {
                playerHost.next()
                updateAll()
            }
            ACTION_PREV -> {
                playerHost.previous()
                updateAll()
            }
            ACTION_STOP -> {
                handleExternalPauseCommand("intent_stop", stopService = true)
                return START_NOT_STICKY
            }

            ACTION_SYNC -> {
                if (!hasPlaybackSurfaceContent() && startSource != "lan_listen") {
                    allowServiceRestart = false
                    NPLogger.w("NERI-APS", "Ignoring ACTION_SYNC because playback content is empty, source=$startSource")
                    stopForegroundIfStarted("sync_without_items")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (
                    shouldSkipFullSyncForLocalPlaybackAction(
                        source = startSource,
                        foregroundStarted = isForegroundStarted,
                        hasItems = playerHost.hasItems(),
                        hasCurrentSong = playerHost.currentSongFlow.value != null,
                        hasLocalCurrentSong = playerHost.currentSongFlow.value?.let {
                            LocalSongSupport.isLocalSong(it, this)
                        } == true,
                        usbExclusivePlaybackActive = playerHost
                            .isUsbExclusivePlaybackActiveForForegroundService()
                    )
                ) {
                    NPLogger.d(
                        "NERI-APS",
                        "Skipping full ACTION_SYNC because active service already tracks local playback, source=$startSource"
                    )
                } else {
                    NPLogger.d("NERI-APS", "Handling ACTION_SYNC source=$startSource ${buildStateSummary()}")
                    updateAll()
                }
            }

            ACTION_TOGGLE_FAV -> {
                if (canToggleFavoriteFromExternalSurface(playerHost.currentSongFlow.value)) {
                    playerHost.toggleCurrentFavorite()
                }
                updateNotification()
                updatePlaybackWidget(force = true)
            }

            ACTION_TOGGLE_FLOATING_LYRICS -> {
                applyFloatingLyricsExternalAction(legacyHideAction = false)
                updatePlaybackState(force = true)
                updateNotification(force = true)
                updatePlaybackWidget(force = true)
            }

            LEGACY_ACTION_HIDE_FLOATING_LYRICS -> {
                applyFloatingLyricsExternalAction(legacyHideAction = true)
                updatePlaybackState(force = true)
                updateNotification(force = true)
                updatePlaybackWidget(force = true)
            }
        }

        if (playerHost.hasItems()) {
            val foregroundReady = ensureForegroundStarted()
            if (!foregroundReady && action == null) {
                NPLogger.w(
                    "NERI-APS",
                    "Foreground start deferred after background restart; skip restoring playback."
                )
                allowServiceRestart = false
                stopSelf()
                return START_NOT_STICKY
            }
            if (action == null) {
                playerHost.scheduleRestoredPlaybackResume(
                    serviceScope,
                    onSourceUnavailable = { stopServiceForUnavailableRestoredSource(startId) }
                ) {
                    NPLogger.w("NERI-APS", "Restored playback after process restart")
                    updateAll()
                }
            } else if (action == ACTION_SYNC && startSource == APP_BOOTSTRAP_START_SOURCE) {
                playerHost.scheduleRestoredLocalSourceValidation(serviceScope) {
                    stopServiceForUnavailableRestoredSource(startId)
                }
            }
        } else if (hasPlaybackSurfaceContent()) {
            ensureForegroundStarted()
            updateAll()
        } else {
            allowServiceRestart = false
            NPLogger.w("NERI-APS", "Stopping service because playback content is empty after action handling")
            stopForegroundIfStarted("no_items_after_action")
            stopSelf()
            return START_NOT_STICKY
        }

        val startMode = if (allowServiceRestart && shouldKeepServiceSticky()) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }
        NPLogger.d(
            "NERI-APS",
            "onStartCommand complete action=$action source=$startSource startMode=$startMode ${buildStateSummary()}"
        )
        updateUsbExclusiveServiceKeepAlive("on_start_command:$action:$startSource")
        refreshIdleShutdown("on_start_command:$action:$startSource")
        return startMode
    }

    private fun buildNotification(): Notification = presentationOwner.buildNotification(
        lyricState = statusBarLyricState,
        floatingLyricsEnabled = isFloatingLyricsCurrentlyEnabled(),
    )

    private fun buildBootstrapNotification(): Notification = presentationPort.buildBootstrapNotification()

    private fun buildMinimalForegroundNotification(): Notification =
        presentationPort.buildMinimalForegroundNotification()

    private fun ensurePlaybackNotificationChannel() {
        presentationPort.ensureNotificationChannel()
    }

    private fun canToggleFavoriteFromExternalSurface(song: SongItem?): Boolean =
        presentationOwner.canToggleFavorite(song)

    private fun updateAll() {
        updateMetadata()
        updatePlaybackState(force = true)
        updateNotification()
        updatePlaybackWidget()
    }

    private fun updateNotification(force: Boolean = false) {
        presentationOwner.updateNotification(
            force = force,
            foregroundStarted = isForegroundStarted,
            lyricState = statusBarLyricState,
            floatingLyricsEnabled = isFloatingLyricsCurrentlyEnabled(),
        )
        publishLiveUpdateArtwork()
    }

    /** Live Update 复用媒体通知已解析好的封面，只在对应歌曲的位图就绪后转交 */
    private fun publishLiveUpdateArtwork() {
        val song = playerHost.currentSongFlow.value
        val snapshot = artworkOwner.snapshotFor(song)
        publishLanArtwork(song, snapshot)
        if (song == null) return
        playerHost.updateLiveUpdateArtwork(
            song = song,
            artwork = snapshot.notificationBitmap.takeIf { snapshot.notificationReady },
            coverSource = snapshot.coverSource,
        )
    }

    private fun publishLanArtwork(song: SongItem?, snapshot: PlaybackArtworkSnapshot) {
        if (!LanPlaybackBinding.active || !LanPlaybackBinding.isHost()) return
        val bitmap = snapshot.mediaBitmap.takeIf { snapshot.mediaReady }
        LanPlaybackArtwork.update(bitmap?.let { LanPlaybackBinding.track(song)?.stableKey }, bitmap)
    }

    private fun updatePlaybackSoundPresentation() {
        updatePlaybackState()
        // 变速时立即切换小组件的计时方式
        updatePlaybackWidget()
    }

    private fun updatePlaybackWidget(force: Boolean = false) {
        presentationOwner.updateWidget(force, isFloatingLyricsCurrentlyEnabled())
    }

    /**
     * 熄屏时没人看得到进度条，亮屏时先补一次当时的位置再接着刷新；切歌和暂停不走这里，照常更新。
     * 熄屏期间可能换了歌，新歌的位置碰巧落在上次刷新的那一格里也要补，否则进度停在歌曲开头
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun widgetProgressRefreshes(): Flow<Long> = screenInteractive.flatMapLatest { interactive ->
        if (!interactive) return@flatMapLatest emptyFlow()
        playerHost.playbackPositionFlow.withIndex()
            .filter { (index, positionMs) -> presentationOwner.shouldRefreshWidgetProgress(positionMs) || index == 0 }
            .map { it.value }
    }

    private fun updatePlaybackWidgetProgress() {
        presentationOwner.updateWidgetProgress(isFloatingLyricsCurrentlyEnabled())
    }

    private fun updateMetadata() {
        presentationOwner.updateMetadata()
    }

    /** 翻译开关变化时用收集到的值直接刷新, 不等 PlayerManager 的状态同步 */
    private fun updateMetadata(bluetoothTranslationEnabled: Boolean) {
        presentationOwner.updateMetadata(bluetoothTranslationEnabled)
    }

    private fun refreshLyricMetadata() {
        presentationOwner.refreshLyricMetadata(
            screenInteractive = screenInteractive.value,
            foregroundStarted = isForegroundStarted,
            lyricState = statusBarLyricState,
            floatingLyricsEnabled = isFloatingLyricsCurrentlyEnabled(),
        )
    }

    @VisibleForTesting internal fun onScreenInteractiveChanged(interactive: Boolean) {
        screenInteractive.value = interactive
        LyriconManager.setScreenInteractive(interactive)
        dlnaKeepAliveController.onScreenInteractiveChanged(interactive)
        if (!interactive || !presentationOwnerDelegate.isInitialized()) return
        presentationOwner.onScreenInteractive(
            foregroundStarted = isForegroundStarted,
            lyricState = statusBarLyricState,
            floatingLyricsEnabled = isFloatingLyricsCurrentlyEnabled(),
        )
    }

    private fun updatePlaybackState(force: Boolean = false) {
        presentationOwner.updatePlaybackState(force, isFloatingLyricsCurrentlyEnabled())
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        NPLogger.d("NERI-APS", "onTaskRemoved ${buildStateSummary()}")
        if (!playerHost.initialized || !playerHost.hasItems()) return
        flushPlaybackStatsSafely("task_removed", "task removed")
        // 等待恢复的队列已有断点，避免在恢复请求开始前把它写成暂停
        if (playerHost.restoredPlaybackShouldResume) return
        playerHost.scheduleStatePersist(debounceMs = 0L)
    }

    private fun flushPlaybackStatsSafely(reason: String, context: String) {
        runCatching { playerHost.flushPlaybackStatsAsync(reason) }
            .onFailure { NPLogger.w("NERI-APS", "playback stats flush failed during $context", it) }
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action != ACTION_BIND_CAR || PlayerDependencies.presentation.shouldEnterSafeMode(this)) return null
        startPlaybackService()
        return carPlaybackBinding.bind(intent)?.also {
            if (!hasReceivedStartCommand) keepPlayerRuntimeAfterServiceStop = true
        }
    }

    override fun onUnbind(intent: Intent?): Boolean = carPlaybackBinding.unbind(intent)

    override fun onRebind(intent: Intent?) {
        super.onRebind(intent)
        carPlaybackBinding.rebind(intent)
    }

    override fun onDestroy() {
        moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.notifyServiceStopped()
        NPLogger.w("NERI-APS", "onDestroy ${buildStateSummary()}")
        val preservePlaybackForRestart = shouldPreservePlaybackForRestart()
        try {
            releaseServiceOwnedResources()
            releasePlayerRuntimeAfterServiceStop(preservePlaybackForRestart)
        } finally {
            clearActiveServiceReference()
            playerRuntimeReady = false
            carPlaybackBinding.markRuntimeReady(false)
            if (presentationOwnerDelegate.isInitialized()) presentationOwner.resetFavoriteSongKeys()
            shutdownUsbRuntime("service_destroy")
            super.onDestroy()
        }
    }

    private fun shouldPreservePlaybackForRestart(): Boolean {
        if (!allowServiceRestart) return false
        return shouldKeepServiceSticky()
    }

    private fun releaseServiceOwnedResources() {
        isServiceForegroundActive = false
        isServiceInstanceActive = false
        idleShutdownCoordinator.cancel()
        cancelPlayerInitializationForDestroy()
        pendingStartCommands.clear()
        pendingPlayerActions.clear()
        mediaSessionCallback.cancelPendingMediaButtonClicks()
        flushPlaybackStatsSafely("service_destroy", "destroy")
        screenInteractiveMonitor.stop()
        unregisterNoisyReceiverForDestroy()
        cancelUsbKeepAliveForDestroy()
        closeArtworkOwnerForDestroy()
        serviceScope.cancel()
        releaseMediaSessionForDestroy()
        clearCarQueueIdentityCache()
    }

    private fun cancelPlayerInitializationForDestroy() {
        playerInitializationJob?.cancel()
        playerInitializationJob = null
    }

    private fun cancelUsbKeepAliveForDestroy() {
        usbKeepAliveOwner.close()
        dlnaKeepAliveController.close()
    }

    /** 销毁和前台失败清理都会调用；只注销一次，运行时重新准备时再注册新的接收器 */
    @VisibleForTesting internal fun unregisterNoisyReceiverForDestroy() {
        val receiver = becomingNoisyReceiver ?: return
        becomingNoisyReceiver = null
        runCatching { unregisterReceiver(receiver) }
            .onFailure { NPLogger.w("NERI-APS", "unregisterReceiver failed during destroy", it) }
    }

    private fun closeArtworkOwnerForDestroy() {
        if (artworkOwnerDelegate.isInitialized()) artworkOwner.close()
    }

    @VisibleForTesting internal fun releaseMediaSessionForDestroy() {
        if (presentationOwnerDelegate.isInitialized()) presentationOwner.releaseSessionForDestroy()
    }

    @VisibleForTesting internal fun releasePlayerRuntimeAfterServiceStop(preservePlaybackForRestart: Boolean) {
        if (keepPlayerRuntimeAfterServiceStop) {
            NPLogger.i("NERI-APS", "Keeping player runtime after service shutdown")
            return
        }
        releasePlayerRuntimeUnlessKept(preservePlaybackForRestart)
    }

    private fun releasePlayerRuntimeUnlessKept(preservePlaybackForRestart: Boolean) {
        if (preservePlaybackForRestart) {
            suspendPlayerRuntimeForRestart()
        } else {
            releasePlayerRuntimeForDestroy()
        }
    }

    private fun suspendPlayerRuntimeForRestart() {
        runCatching { playerHost.suspendPlaybackForServiceRestart("service_destroy") }
            .onFailure { NPLogger.w("NERI-APS", "player suspend failed during restartable destroy", it) }
    }

    private fun releasePlayerRuntimeForDestroy() {
        runCatching { playerHost.release() }
            .onFailure { NPLogger.w("NERI-APS", "player release failed during destroy", it) }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        NPLogger.w(
            "NERI-APS",
            "onTrimMemory level=$level ${buildStateSummary()}"
        )
        if (level >= TRIM_MEMORY_UI_HIDDEN && playerHost.hasItems()) {
            flushPlaybackStatsSafely("service_trim_memory_$level", "trim memory")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        NPLogger.w(
            "NERI-APS",
            "onLowMemory ${buildStateSummary()}"
        )
        if (playerHost.hasItems()) {
            flushPlaybackStatsSafely("service_low_memory", "low memory")
        }
    }


    private fun ensureForegroundStarted(): Boolean {
        if (isForegroundStarted) {
            updateNotification()
            return true
        }
        val notification = buildNotification()
        NPLogger.d("NERI-APS", "ensureForegroundStarted requested ${buildStateSummary()}")
        return startForegroundImmediately(notification, "ensure_foreground")
    }

    private fun reassertForegroundForUsbExclusiveBackground(reason: String): Boolean {
        return startForegroundImmediately(
            notification = buildNotification(),
            reason = reason,
            verbose = false
        )
    }

    private fun clearActiveServiceReference() {
        if (activeServiceInstance === this) {
            activeServiceInstance = null
        }
    }

    private fun handleForegroundPromotionFailure(
        reason: String,
        startId: Int? = null
    ): Int {
        NPLogger.e("NERI-APS", "foreground promotion failed reason=$reason")
        allowServiceRestart = false
        hasReceivedStartCommand = false
        pendingStartCommands.clear()
        pendingPlayerActions.clear()
        mediaSessionCallback.cancelPendingPlaybackRequests()
        mediaSessionCallback.cancelPendingMediaButtonClicks()
        stopForegroundIfStarted("foreground_promotion_failed:$reason")
        isServiceForegroundActive = false
        isServiceInstanceActive = carPlaybackBinding.isBound
        if (!carPlaybackBinding.isBound) clearActiveServiceReference()
        // 前台提升失败仅代表服务无法保持前台, 不代表播放运行时必须销毁
        // 保留正在播放的运行时, 以及仅浏览绑定时已有的暂停队列
        val preservePlayerRuntime = shouldPreservePlayerRuntimeOnForegroundPromotionFailure(
            enginePlaying = runCatching { playerHost.isPlayingFlow.value }.getOrDefault(false),
            playbackControlPlaying = runCatching { playerHost.playbackControlPlayingFlow.value }
                .getOrDefault(false),
            keepPausedRuntime = keepPlayerRuntimeAfterServiceStop || carPlaybackBinding.isBound,
        )
        if (preservePlayerRuntime) {
            // 让随后的 onDestroy 保留已有运行时
            keepPlayerRuntimeAfterServiceStop = true
            NPLogger.w(
                "NERI-APS",
                "foreground promotion failed; preserving existing player runtime reason=$reason"
            )
        }
        releaseServiceResourcesAfterForegroundFailure(reason, preservePlayerRuntime)
        shutdownUsbRuntime("foreground_promotion_failed:$reason")
        if (startId != null) {
            stopSelfResult(startId)
        } else {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @VisibleForTesting internal fun releaseServiceResourcesAfterForegroundFailure(
        reason: String,
        preservePlayerRuntime: Boolean
    ) {
        cancelUsbKeepAliveAfterForegroundFailure()
        // 仍有车机绑定时 stopSelf 不会销毁服务，保留会话和观察任务以便重试
        if (carPlaybackBinding.isBound) return
        serviceScope.coroutineContext.cancelChildren()
        // 收集器已取消、会话即将释放：服务若因更新的启动而存活，下一次启动要重新走完整的运行时准备
        unregisterNoisyReceiverForDestroy()
        playerRuntimeReady = false
        releaseMediaSessionAfterForegroundFailure(reason)
        clearCarQueueIdentityCache()
        releasePlayerAfterForegroundFailure(reason, preservePlayerRuntime)
    }

    private fun cancelUsbKeepAliveAfterForegroundFailure() {
        usbKeepAliveOwner.cancelLoop()
        dlnaKeepAliveController.cancelLoop()
    }

    private fun releaseMediaSessionAfterForegroundFailure(reason: String) {
        if (presentationOwnerDelegate.isInitialized()) presentationOwner.releaseSessionAfterForegroundFailure(reason)
        closeArtworkOwnerForDestroy() // 在途的封面任务已被取消，清掉标记后重建的会话才会重新加载
        dlnaKeepAliveController.close() // 重建的会话要重新配置远程音量
    }

    private fun releasePlayerAfterForegroundFailure(reason: String, preservePlayerRuntime: Boolean) {
        if (preservePlayerRuntime) {
            // 前台失败后停止服务, 保留已有播放或暂停队列
            NPLogger.i(
                "NERI-APS",
                "skipping player release after FGS failure to keep existing runtime reason=$reason"
            )
            return
        }
        releasePlayerRuntimeAfterForegroundFailure(reason)
    }

    private fun releasePlayerRuntimeAfterForegroundFailure(reason: String) {
        runCatching { playerHost.release() }
            .onFailure { error ->
                NPLogger.w("NERI-APS", "player release failed after FGS failure reason=$reason", error)
            }
    }

    private fun shutdownUsbRuntime(reason: String) {
        UsbExclusiveSessionController.forceStopAllSessions(reason)
        UsbExclusiveSystemSoundGuard.forceRelease(this, reason)
        StartupAudioFocusController.forceRelease(reason)
    }

    private fun postForegroundNotification(notification: Notification): Boolean =
        isForegroundStarted && startForegroundImmediately(notification, "behind_temporary_notification", verbose = false)

    private fun startForegroundImmediately(
        notification: Notification,
        reason: String,
        verbose: Boolean = true
    ): Boolean {
        return try {
            if (verbose) {
                NPLogger.d("NERI-APS", "startForegroundImmediately reason=$reason ${buildStateSummary()}")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
            isServiceForegroundActive = true
            if (verbose) {
                NPLogger.d("NERI-APS", "startForegroundImmediately success reason=$reason")
            }
            true
        } catch (e: SecurityException) {
            NPLogger.e("NERI-APS", "Failed to start foreground service, reason=$reason", e)
            false
        } catch (e: RuntimeException) {
            if (isForegroundStartNotAllowed(e)) {
                NPLogger.w("NERI-APS", "startForeground not allowed right now, reason=$reason", e)
                false
            } else {
                throw e
            }
        }
    }

    private fun isForegroundStartNotAllowed(error: RuntimeException): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            error.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
    }

    private fun stopForegroundIfStarted(reason: String) {
        if (presentationOwnerDelegate.isInitialized()) presentationOwner.stopNotificationUpdates()
        if (!isForegroundStarted) return
        NPLogger.w("NERI-APS", "stopForegroundIfStarted reason=$reason ${buildStateSummary()}")
        stopForeground(STOP_FOREGROUND_REMOVE)
        isForegroundStarted = false
        isServiceForegroundActive = false
    }

    /**
     * 安全模式早退时仅创建通知端口，先满足 FGS 5s 契约，再撤下前台
     * 避免初始化 MediaSession 和封面加载状态
     */
    private fun startForegroundForSafeModeThenStop(reason: String) {
        ensurePlaybackNotificationChannel()
        if (startForegroundImmediately(buildMinimalForegroundNotification(), reason)) {
            stopForegroundIfStarted(reason)
        }
        isServiceForegroundActive = false
        stopSelf()
    }

    private fun handleListenTogetherServiceStateChanged(reason: String) {
        if (!hasReceivedStartCommand) {
            updateMetadata()
            updatePlaybackState(force = true)
            return
        }
        if (!hasPlaybackSurfaceContent()) {
            stopSelfIfPlaybackSurfaceEmpty("listen_together_$reason")
            return
        }
        ensureForegroundStarted()
        updateAll()
    }

    private fun stopSelfIfPlaybackSurfaceEmpty(reason: String) {
        if (
            !hasReceivedStartCommand ||
            pendingStartCommands.isNotEmpty() ||
            hasPlaybackSurfaceContent()
        ) {
            return
        }
        allowServiceRestart = false
        NPLogger.w("NERI-APS", "Stopping service because playback surface is empty: reason=$reason")
        stopForegroundIfStarted(reason)
        stopSelf()
    }

    private fun playbackSurfaceSong(): SongItem? = playerHost.currentSongFlow.value ?: listenTogetherRoomSong()

    private fun listenTogetherRoomSong(): SongItem? {
        val room = PlayerDependencies.listenTogether.roomState.value ?: return null
        val track = room.currentTrack()
        return track?.toSongItem()
    }

    private fun hasPlaybackSurfaceContent(): Boolean {
        return playerHost.hasItems() || isListenTogetherSessionActive() || listenTogetherRoomSong() != null
    }

    private fun isListenTogetherSessionActive(): Boolean {
        return moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.active ||
            !PlayerDependencies.listenTogether.sessionState.value.roomId.isNullOrBlank()
    }

    private fun listenTogetherExpectedPositionMs(): Long {
        return PlayerDependencies.listenTogether.roomState.value
            ?.let(::resolveListenTogetherMediaSessionPosition)
            ?: 0L
    }
}
