package moe.ouom.neriplayer.core.player.dlna.session

import android.content.Context
import android.media.AudioAttributes
import android.media.VolumeProvider
import android.media.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.output.BackgroundAudioAnchor
import moe.ouom.neriplayer.core.player.service.usb.UsbExclusiveKeepAliveServiceHost
import moe.ouom.neriplayer.core.player.service.usb.tryForegroundPromotion
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState

// 保留息屏时的前台服务和媒体会话，避免部分设备冻结投屏进程
internal class DlnaServiceKeepAliveController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val host: UsbExclusiveKeepAliveServiceHost,
    playerHost: DlnaSessionPlayerHost = PlayerManagerDlnaSessionHostPort,
    private val holdKeepAliveProvider: () -> Boolean = {
        DlnaCastManager.shouldHoldBackgroundKeepAlive() &&
            !playerHost.isUsbPlaybackActiveForKeepAlive()
    },
    private val appInForegroundProvider: () -> Boolean = { playerHost.isAppInForeground() },
    private val renewLocksAction: (Boolean) -> Unit = { force -> DlnaCastManager.renewCastLocks(forceRenew = force) }
) {
    companion object {
        private const val TAG = "NERI-DlnaKeepAlive"
        private const val BACKGROUND_CHECK_MS = 2_000L
        private const val FOREGROUND_CHECK_MS = 10_000L
        private const val PRESENTATION_INTERVAL_TICKS = 3
        private const val VOLUME_STEP_PERCENT = 5
    }

    @Volatile
    private var screenInteractive = true
    @Volatile
    private var lastBackgroundOrScreenOff = false
    private var loopJob: Job? = null
    private var closed = false
    private var remoteSession: MediaSession? = null
    private var remoteVolumeProvider: VolumeProvider? = null
    private val anchor = BackgroundAudioAnchor("NeriDlnaAudioAnchor")

    fun onSessionInitialized() {
        closed = false
    }

    fun onScreenInteractiveChanged(interactive: Boolean) {
        if (closed) return
        val turnedOff = screenInteractive && !interactive
        screenInteractive = interactive
        if (interactive) DlnaCastManager.nudgePolling()
        refresh(if (interactive) "screen_on" else "screen_off", turnedOff)
    }

    fun onCastStateChanged(
        state: DlnaCastState,
        session: MediaSession?,
        localAudioAttributes: AudioAttributes
    ) {
        if (closed) return
        syncMediaSessionPlaybackType(state, session, localAudioAttributes)
        update("dlna_cast_state")
    }

    fun update(reason: String) = refresh(reason, turnedOff = false)

    private fun refresh(reason: String, turnedOff: Boolean) {
        if (closed) return
        if (!holdKeepAliveProvider()) {
            cancelLoop()
            return
        }
        val background = isBackgroundOrScreenOff()
        val changed = background != lastBackgroundOrScreenOff
        if (changed) {
            lastBackgroundOrScreenOff = background
            loopJob?.cancel()
            loopJob = null
        }
        if (background) {
            val force = changed || turnedOff
            if (force || !host.foregroundStarted()) {
                renewLocksAction(force)
                val promotion = if (turnedOff) "dlna_screen_off" else "dlna_bg_enter:$reason"
                if (!keepForeground(promotion)) return
            }
        } else if (changed) {
            anchor.stop("foreground:$reason")
        }
        if (loopJob?.isActive != true) startLoop(background)
    }

    fun cancelLoop() {
        lastBackgroundOrScreenOff = false
        loopJob?.cancel()
        loopJob = null
        anchor.stop("cancel_loop")
    }

    fun close() {
        closed = true
        cancelLoop()
        remoteVolumeProvider = null
        remoteSession = null
    }

    private fun isBackgroundOrScreenOff(): Boolean = !screenInteractive || !appInForegroundProvider()

    private fun keepForeground(reason: String): Boolean {
        val ready = tryForegroundPromotion {
            if (host.foregroundStarted()) host.reassertForeground(reason) else host.ensureForeground()
        }
        if (!ready) {
            cancelLoop()
            host.onForegroundFailure(reason)
            return false
        }
        anchor.start(context, reason)
        return true
    }

    private fun startLoop(background: Boolean) {
        loopJob = scope.launch {
            var presentationTick = 0
            while (isActive) {
                delay(if (background) BACKGROUND_CHECK_MS else FOREGROUND_CHECK_MS)
                if (!holdKeepAliveProvider()) {
                    cancelLoop()
                    return@launch
                }
                if (isBackgroundOrScreenOff() != background) {
                    update("visibility_changed")
                    return@launch
                }
                renewLocksAction(false)
                if (background) {
                    if (!keepForeground("dlna_keepalive")) return@launch
                    // 重申前台服务已更新通知，独立刷新只需兜底媒体会话进度
                    if (presentationTick == 0) host.updatePlaybackPresentation()
                    presentationTick = (presentationTick + 1) % PRESENTATION_INTERVAL_TICKS
                }
            }
        }
    }

    private fun syncMediaSessionPlaybackType(
        state: DlnaCastState,
        session: MediaSession?,
        localAudioAttributes: AudioAttributes
    ) {
        if (state.isCastingActive) {
            if (remoteSession !== session) {
                remoteVolumeProvider = null
                remoteSession = null
            }
            if (session == null) return
            val controlType = if (state.volumeSupported) {
                VolumeProvider.VOLUME_CONTROL_ABSOLUTE
            } else {
                VolumeProvider.VOLUME_CONTROL_FIXED
            }
            val currentVol = (state.remoteVolume ?: 50).coerceIn(0, 100)
            if (remoteVolumeProvider?.volumeControl != controlType) {
                remoteVolumeProvider = null
                val provider = object : VolumeProvider(controlType, 100, currentVol) {
                    override fun onSetVolumeTo(volume: Int) {
                        if (remoteVolumeProvider !== this) return
                        val clamped = DlnaCastStateMachine.clampRemoteVolume(volume)
                        currentVolume = clamped
                        DlnaCastManager.setRemoteVolume(clamped)
                    }

                    override fun onAdjustVolume(direction: Int) {
                        if (remoteVolumeProvider !== this || direction == 0) return
                        val base = DlnaCastManager.castStateFlow.value.remoteVolume ?: currentVolume
                        val next = DlnaCastStateMachine.clampRemoteVolume(
                            base + direction * VOLUME_STEP_PERCENT
                        )
                        currentVolume = next
                        DlnaCastManager.setRemoteVolume(next)
                    }
                }
                runCatching {
                    session.setPlaybackToRemote(provider)
                    remoteVolumeProvider = provider
                    remoteSession = session
                }.onFailure { err ->
                    NPLogger.w(TAG, "setPlaybackToRemote failed", err)
                }
            } else if (remoteVolumeProvider?.currentVolume != currentVol) {
                runCatching { remoteVolumeProvider?.currentVolume = currentVol }
            }
        } else if (remoteSession != null) {
            remoteSession = null
            remoteVolumeProvider = null
            if (session != null) {
                runCatching { session.setPlaybackToLocal(localAudioAttributes) }
                    .onFailure { err ->
                        NPLogger.w(TAG, "setPlaybackToLocal restore failed", err)
                    }
            }
        }
    }
}
