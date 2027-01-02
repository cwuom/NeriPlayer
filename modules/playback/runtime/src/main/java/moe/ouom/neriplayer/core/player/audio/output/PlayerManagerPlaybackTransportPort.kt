package moe.ouom.neriplayer.core.player.audio.output

import moe.ouom.neriplayer.core.player.runtime.transport.PlaybackTransportPort
import moe.ouom.neriplayer.core.player.runtime.transport.PlaybackTransportSnapshot
import moe.ouom.neriplayer.core.player.runtime.transport.UsbFocusSnapshot

import moe.ouom.neriplayer.core.player.usb.transport.hasHealthyTransport

import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.focus.StartupAudioFocusController
import moe.ouom.neriplayer.core.player.debug.UsbExclusiveDebugLogger
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.core.player.usb.transport.usbRuntimeMetrics
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.LocalSongSupport

internal object PlayerManagerPlaybackTransportPort : PlaybackTransportPort {
    override fun ensureInitialized() = PlayerManager.ensureInitialized()

    override fun transportSnapshot(includePosition: Boolean, includeRestore: Boolean): PlaybackTransportSnapshot {
        val manager = PlayerManager
        val song = manager.currentSongFlow.value
        return PlaybackTransportSnapshot(
            initialized = manager.initialized,
            hasCurrentSong = hasCurrentSong(song),
            resumeRequested = manager.resumePlaybackRequested,
            playJobActive = jobIsActive(manager.playbackAttempt.playJob),
            pendingPauseJobActive = manager.playbackVolume.isPendingPauseActive(),
            playWhenReady = manager.playWhenReadyFlow.value,
            isPlaying = manager.isPlayingFlow.value,
            playerPlaybackState = manager.playerPlaybackStateFlow.value,
            currentPositionMs = readPositionIfRequested(includePosition),
            restoredPlaybackCanAutoResume = canResumeRestoredPlayback(includeRestore, song),
            playerInitialized = manager.isPlayerInitialized(),
            requestToken = manager.playbackAttempt.requestToken
        )
    }

    private fun jobIsActive(job: Job?): Boolean = job?.isActive == true

    private fun hasCurrentSong(song: SongItem?): Boolean = song != null

    private fun canResumeRestoredPlayback(includeRestore: Boolean, song: SongItem?): Boolean =
        restoreRequested(includeRestore) && isRestorableSong(song)

    private fun restoreRequested(includeRestore: Boolean): Boolean =
        if (includeRestore) PlayerManager.playbackResume.restoredShouldResume else false

    private fun readPositionIfRequested(includePosition: Boolean): Long =
        if (includePosition) runCatching {
            PlayerManager.player.currentPosition.coerceAtLeast(0L)
        }.getOrDefault(Long.MAX_VALUE) else Long.MAX_VALUE

    private fun isRestorableSong(song: SongItem?): Boolean {
        val candidate = song ?: return false
        return isRestorableCandidate(candidate)
    }

    private fun isRestorableCandidate(song: SongItem): Boolean {
        if (!LocalSongSupport.isLocalSong(song)) return true
        // 这里只判断是否需要恢复准入，文件可读性由异步恢复流程确认
        return listOfNotNull(song.localFilePath, song.mediaUri).any(::hasPotentialLocalReference)
    }

    private fun hasPotentialLocalReference(reference: String): Boolean {
        if (reference.isBlank()) return false
        if (reference.startsWith("/")) return true
        val uri = reference.toUri()
        val scheme = uri.scheme.orEmpty().lowercase()
        if (scheme == "file") return !uri.path.isNullOrBlank()
        return scheme in setOf("", "content", "android.resource")
    }

    override fun usbFocusSnapshot(includeHealth: Boolean, includeOpenGate: Boolean): UsbFocusSnapshot {
        val path = UsbExclusiveAudioPathTracker.state.value
        val native = UsbExclusiveSessionController.state.value
        return UsbFocusSnapshot(
            enabled = PlayerManager.usbExclusivePlaybackEnabled,
            mixedPlayback = PlayerManager.playerPreferences.output.allowMixedPlaybackEnabled,
            effectiveNativePath = path.effectivePath == UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB,
            requestedNativePath = path.requestedPath == UsbExclusiveAudioPathState.REQUESTED_NATIVE_USB,
            sinkPlaying = path.sinkPlaying,
            fallbackReason = path.fallbackReason,
            nativeSource = native.source,
            nativeOpened = native.opened,
            nativeStreaming = native.streaming,
            nativeTransitioning = native.transitioning,
            nativeTransportHealthy = readTransportHealthIfRequested(includeHealth, native.runtimeReport),
            openGateReason = readOpenGateIfRequested(includeOpenGate)
        )
    }

    private fun readTransportHealthIfRequested(includeHealth: Boolean, runtimeReport: String): Boolean {
        if (!includeHealth) return false
        return runtimeReport.usbRuntimeMetrics().hasHealthyTransport
    }

    private fun readOpenGateIfRequested(includeOpenGate: Boolean): String? =
        if (includeOpenGate) UsbExclusiveSessionController.playerPcmOpenGateReason() else null

    override fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    override fun logFocusPolicy(usbEnabled: Boolean, mixedPlayback: Boolean, handleFocus: Boolean) {
        UsbExclusiveDebugLogger.logFocusPolicy(usbEnabled, mixedPlayback, handleFocus)
    }

    override fun setAudioAttributes(handleFocus: Boolean) {
        val mixedPlaybackFocus = PlayerManager.runtimeSession.mixedPlaybackFocus
        // USB 独占时关掉同时播放，播放器的属性不会变，要赶在下面返回之前交还
        mixedPlaybackFocus.releaseUnlessAllowed()
        LanPlaybackBinding.followFocusSetting?.invoke()
        // 重建输出时也会走到这里；属性没变还重设，ExoPlayer 会重新申请焦点，把让给别的应用的声音抢回来
        if (!PlayerManager.engine.recordAudioFocusHandling(handleFocus)) return
        // USB 独占自己持有焦点，切换输出时不能把自己挤掉
        if (handleFocus && !PlayerManager.usbExclusivePlaybackEnabled) {
            PlayerManager.runtimeSession.systemMixedPlaybackGuard?.beforePlayerTakesFocus()
        }
        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        PlayerManager.player.setAudioAttributes(attributes, handleFocus)
        // 播放途中打开混音，播放器会交出焦点，要马上接过来
        if (!handleFocus && PlayerManager.player.playWhenReady) mixedPlaybackFocus.beforePlaybackStart()
    }

    override fun updateForegroundFocusGuard(
        enabled: Boolean,
        usbEnabled: Boolean,
        mixedPlayback: Boolean,
        transportActive: Boolean
    ) {
        StartupAudioFocusController.updateForForeground(
            context = PlayerManager.application,
            enabled = enabled,
            allowMixedPlayback = mixedPlayback,
            usbExclusivePlayback = usbEnabled,
            usbExclusiveNativeActive = enabled,
            transportActive = transportActive,
            reason = "apply_audio_focus_policy"
        )
    }

    override fun pauseForUsbFocusLoss(change: Int) {
        PlayerManager.playbackTransport.pauseImpl(
            forcePersist = false,
            commandSource = PlaybackCommandSource.REMOTE_SYNC,
            allowFadeOut = false,
            debugReason = "usb_focus_loss:$change"
        )
    }

    override fun resumeAfterUsbFocusReturn() {
        PlayerManager.playbackTransport.playImpl(commandSource = PlaybackCommandSource.LOCAL_SAFETY)
    }

    override fun setWakeMode(wakeMode: Int) {
        PlayerManager.player.setWakeMode(wakeMode)
    }
}
