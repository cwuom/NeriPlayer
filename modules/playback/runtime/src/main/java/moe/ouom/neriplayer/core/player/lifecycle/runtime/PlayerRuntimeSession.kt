package moe.ouom.neriplayer.core.player.lifecycle.runtime

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner
import moe.ouom.neriplayer.core.player.audio.effects.AudioOutputRouteMonitor
import moe.ouom.neriplayer.core.player.audio.focus.SystemMixedPlaybackGuard
import moe.ouom.neriplayer.core.player.audio.focus.appMixedPlaybackFocus
import moe.ouom.neriplayer.core.player.audio.output.PlaybackSoundOwner
import moe.ouom.neriplayer.core.player.audio.output.PlayerManagerPlaybackQualityPort
import moe.ouom.neriplayer.core.player.audio.output.PlayerManagerPlaybackSoundPort
import moe.ouom.neriplayer.core.player.audio.output.PlayerManagerPlaybackTransportPort
import moe.ouom.neriplayer.core.player.audio.route.AudioDeviceRouteOwner
import moe.ouom.neriplayer.core.player.audio.route.PlayerManagerAudioDeviceRoutePort
import moe.ouom.neriplayer.core.player.hold.PlaybackStorageMonitor
import moe.ouom.neriplayer.core.player.persistence.stats.AppPlaybackStatsPendingWrites
import moe.ouom.neriplayer.core.player.playback.AppPlaybackStatsWritePort
import moe.ouom.neriplayer.core.player.runtime.quality.PlaybackQualityOwner
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsTracker
import moe.ouom.neriplayer.core.player.runtime.transport.PlaybackTransportOwner
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.timer.SleepTimerManager
import moe.ouom.neriplayer.core.player.usb.recovery.PlayerManagerUsbExclusiveLivenessPort
import moe.ouom.neriplayer.core.player.usb.recovery.PlayerManagerUsbInterruptedPlaybackPort
import moe.ouom.neriplayer.core.player.usb.recovery.UsbExclusiveLivenessOwner
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackOwner
import moe.ouom.neriplayer.core.player.usb.route.AndroidUsbPlaybackNativeRoutePort
import moe.ouom.neriplayer.core.player.usb.route.PlayerManagerUsbPlaybackRoutePort
import moe.ouom.neriplayer.core.player.usb.route.PlayerManagerUsbSinkRoutePort
import moe.ouom.neriplayer.core.player.usb.route.PlayerManagerUsbSystemAudioRoutePort
import moe.ouom.neriplayer.core.player.usb.route.UsbPlaybackRouteOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbRouteTransitionOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbSinkRouteOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbSystemAudioRouteOwner

internal interface PlayerRuntimeSessionPort {
    fun onUsbToggleTimeout(reason: String)
    fun pauseForSleepTimer()
    fun onSleepTimerStateChanged()
}

/**
 * 播放运行期会话：协程 scope 与绑定在 scope 上的 owner
 * 每次 initialize 换新 scope 并重建这些 owner，跨引擎需要保留的状态在重建时显式带入新实例
 */
internal class PlayerRuntimeSession(
    private val port: PlayerRuntimeSessionPort,
    // 统计 owner 构造时会登记为共享统计队列的唯一采样者，测试需要换掉它
    private val newPlaybackStatsOwner: (CoroutineScope) -> PlaybackStatsOwner = ::appPlaybackStatsOwner
) {
    var ioScope: CoroutineScope = newIoScope()
        private set
    var mainScope: CoroutineScope = newMainScope()
        private set
    var playbackStatsOwner: PlaybackStatsOwner = newPlaybackStatsOwner(ioScope)
        private set
    @Volatile
    var usbExclusiveLivenessOwner = UsbExclusiveLivenessOwner(mainScope, PlayerManagerUsbExclusiveLivenessPort)
        private set
    var usbInterruptedPlaybackOwner = UsbInterruptedPlaybackOwner(mainScope, PlayerManagerUsbInterruptedPlaybackPort)
        private set
    var audioDeviceRouteOwner = AudioDeviceRouteOwner(mainScope, PlayerManagerAudioDeviceRoutePort)
        private set
    var playbackSoundOwner = PlaybackSoundOwner(mainScope, ioScope, PlayerManagerPlaybackSoundPort)
        private set
    var audioOutputRouteMonitor: AudioOutputRouteMonitor? = null
        private set
    var systemMixedPlaybackGuard: SystemMixedPlaybackGuard? = null
        private set
    private var storageMonitor: PlaybackStorageMonitor? = null
    var playbackTransportOwner = PlaybackTransportOwner(
        mainScope, PlayerManagerPlaybackTransportPort, SystemClock::elapsedRealtime
    )
        private set
    var usbSinkRouteOwner = UsbSinkRouteOwner(
        mainScope,
        PlayerManagerUsbSinkRoutePort,
        SystemClock::elapsedRealtime
    )
        private set
    var usbRouteTransitionOwner = UsbRouteTransitionOwner(
        mainScope,
        onToggleTimeout = { reason -> port.onUsbToggleTimeout(reason) }
    )
        private set
    var usbSystemAudioRouteOwner = UsbSystemAudioRouteOwner(
        usbRouteTransitionOwner,
        usbSinkRouteOwner,
        PlayerManagerUsbSystemAudioRoutePort,
        SystemClock::elapsedRealtime
    )
        private set
    var usbPlaybackRouteOwner = UsbPlaybackRouteOwner(
        mainScope,
        usbRouteTransitionOwner,
        usbSinkRouteOwner,
        usbSystemAudioRouteOwner,
        PlayerManagerUsbPlaybackRoutePort,
        AndroidUsbPlaybackNativeRoutePort
    )
        private set
    val mixedPlaybackFocus = appMixedPlaybackFocus()
    val playbackQualityOwner = PlaybackQualityOwner(ioScope, PlayerManagerPlaybackQualityPort)
    var sleepTimerManager: SleepTimerManager = newSleepTimerManager()
        private set

    /** initialize 第一步：换新 scope，长生命周期 owner 改绑到新 scope */
    fun openScopes(audioEffectsOwner: AudioEffectsOwner) {
        ioScope = newIoScope()
        mainScope = newMainScope()
        playbackSoundOwner.rebindScopes(mainScope, ioScope)
        audioEffectsOwner.rebindScope(ioScope)
        playbackQualityOwner.rebindScope(ioScope)
        playbackTransportOwner.rebindScope(mainScope)
    }

    /**
     * initialize 第二步：按新 mainScope 重建 owner；
     * 前后台状态、USB 中断意图、待处理的 USB 偏好重配、路由代次和恢复次数要跨引擎保留
     */
    fun rebuildScopedOwners() {
        playbackStatsOwner = newPlaybackStatsOwner(ioScope)
        rebuildUsbRecoveryOwners()
        rebuildUsbRouteOwners()
        audioDeviceRouteOwner.release()
        audioDeviceRouteOwner = AudioDeviceRouteOwner(mainScope, PlayerManagerAudioDeviceRoutePort)
    }

    fun recreateSleepTimer() {
        sleepTimerManager = newSleepTimerManager()
    }

    fun startAudioOutputRouteMonitor(monitor: AudioOutputRouteMonitor) {
        audioOutputRouteMonitor?.stop()
        audioOutputRouteMonitor = monitor.also { it.start(audioDeviceRouteOwner::onPlaybackRouteChanged) }
    }

    fun stopAudioOutputRouteMonitor() {
        audioOutputRouteMonitor?.stop()
        audioOutputRouteMonitor = null
    }

    fun startSystemMixedPlaybackGuard(guard: SystemMixedPlaybackGuard) {
        systemMixedPlaybackGuard?.stop()
        systemMixedPlaybackGuard = guard
    }

    fun stopSystemMixedPlaybackGuard() {
        systemMixedPlaybackGuard?.stop()
        systemMixedPlaybackGuard = null
    }

    fun startStorageMonitor(monitor: PlaybackStorageMonitor) {
        storageMonitor?.stop()
        storageMonitor = monitor.also(PlaybackStorageMonitor::start)
    }

    fun stopStorageMonitor() {
        storageMonitor?.stop()
        storageMonitor = null
    }

    fun releaseScopes() {
        mainScope.cancel()
        playbackStatsOwner.cancelSharedScopeAfterWrites()
    }

    private fun rebuildUsbRecoveryOwners() {
        val appWasInForeground = usbExclusiveLivenessOwner.appInForeground
        usbExclusiveLivenessOwner.cancelJobs()
        usbExclusiveLivenessOwner = UsbExclusiveLivenessOwner(
            mainScope,
            PlayerManagerUsbExclusiveLivenessPort,
            initialForeground = appWasInForeground
        )
        val interruptedIntent = usbInterruptedPlaybackOwner.intent
        usbInterruptedPlaybackOwner.cancelReattach()
        usbInterruptedPlaybackOwner = UsbInterruptedPlaybackOwner(
            mainScope,
            PlayerManagerUsbInterruptedPlaybackPort,
            initialIntent = interruptedIntent
        )
    }

    private fun rebuildUsbRouteOwners() {
        val pendingUsbPreference = usbSinkRouteOwner.pendingPreferenceReconfiguration
        val lastUsbSinkReconfigurationAtMs = usbSinkRouteOwner.lastReconfiguredAtMs
        usbSinkRouteOwner.cancel()
        usbSinkRouteOwner = UsbSinkRouteOwner(
            mainScope,
            PlayerManagerUsbSinkRoutePort,
            SystemClock::elapsedRealtime,
            initialPendingPreferenceReconfiguration = pendingUsbPreference,
            initialLastReconfiguredAtMs = lastUsbSinkReconfigurationAtMs
        )
        val routeGeneration = usbRouteTransitionOwner.generation
        val recoveryAttempts = usbRouteTransitionOwner.recoveryAttempts
        usbRouteTransitionOwner.cancelRouteJobs()
        usbRouteTransitionOwner = UsbRouteTransitionOwner(
            mainScope,
            onToggleTimeout = { reason -> port.onUsbToggleTimeout(reason) },
            initialGeneration = routeGeneration,
            initialRecoveryAttempts = recoveryAttempts
        )
        usbSystemAudioRouteOwner = UsbSystemAudioRouteOwner(
            usbRouteTransitionOwner,
            usbSinkRouteOwner,
            PlayerManagerUsbSystemAudioRoutePort,
            SystemClock::elapsedRealtime
        )
        usbPlaybackRouteOwner = UsbPlaybackRouteOwner(
            mainScope,
            usbRouteTransitionOwner,
            usbSinkRouteOwner,
            usbSystemAudioRouteOwner,
            PlayerManagerUsbPlaybackRoutePort,
            AndroidUsbPlaybackNativeRoutePort
        )
    }

    private fun newSleepTimerManager(): SleepTimerManager {
        return SleepTimerManager(
            scope = mainScope,
            onTimerExpired = {
                // 切换期间普通暂停会被锁拒绝，先撤掉续播，否则定时到点后又响起来
                usbRouteTransitionOwner.cancelResumeAfterDisable()
                port.pauseForSleepTimer()
                sleepTimerManager.cancel()
            },
            onTimerStateChanged = { port.onSleepTimerStateChanged() }
        )
    }

    /** 测试用：替换 scope 或 owner，未传的参数保持当前值 */
    @VisibleForTesting
    fun installForTest(
        ioScope: CoroutineScope = this.ioScope,
        mainScope: CoroutineScope = this.mainScope,
        playbackStatsOwner: PlaybackStatsOwner = this.playbackStatsOwner,
        playbackSoundOwner: PlaybackSoundOwner = this.playbackSoundOwner,
        playbackTransportOwner: PlaybackTransportOwner = this.playbackTransportOwner,
        usbExclusiveLivenessOwner: UsbExclusiveLivenessOwner = this.usbExclusiveLivenessOwner,
        usbInterruptedPlaybackOwner: UsbInterruptedPlaybackOwner = this.usbInterruptedPlaybackOwner,
        usbSinkRouteOwner: UsbSinkRouteOwner = this.usbSinkRouteOwner,
        usbRouteTransitionOwner: UsbRouteTransitionOwner = this.usbRouteTransitionOwner,
        sleepTimerManager: SleepTimerManager = this.sleepTimerManager
    ) {
        this.ioScope = ioScope
        this.mainScope = mainScope
        this.playbackStatsOwner = playbackStatsOwner
        this.playbackSoundOwner = playbackSoundOwner
        this.playbackTransportOwner = playbackTransportOwner
        this.usbExclusiveLivenessOwner = usbExclusiveLivenessOwner
        this.usbInterruptedPlaybackOwner = usbInterruptedPlaybackOwner
        this.usbSinkRouteOwner = usbSinkRouteOwner
        this.usbRouteTransitionOwner = usbRouteTransitionOwner
        this.sleepTimerManager = sleepTimerManager
    }

    private companion object {
        // SupervisorJob 只隔离兄弟协程，未捕获的异常仍会交给线程的崩溃处理器，播放器里的收集器不能因此杀掉进程
        val uncaughtExceptionLogger = CoroutineExceptionHandler { context, error ->
            NPLogger.e("NERI-PlayerManager", "Uncaught coroutine exception in ${context[CoroutineName]?.name ?: "player scope"}", error)
        }
        fun newIoScope() = CoroutineScope(Dispatchers.IO + SupervisorJob() + uncaughtExceptionLogger)
        fun newMainScope() = CoroutineScope(Dispatchers.Main + SupervisorJob() + uncaughtExceptionLogger)
    }
}

private fun appPlaybackStatsOwner(ioScope: CoroutineScope) = PlaybackStatsOwner(
    ioScope, AppPlaybackStatsWritePort, PlaybackStatsTracker(AppQueueSongIdentity::stableKey, readClearedAt = AppPlaybackStatsWritePort::clearedAt),
    AppPlaybackStatsPendingWrites.queue
)
