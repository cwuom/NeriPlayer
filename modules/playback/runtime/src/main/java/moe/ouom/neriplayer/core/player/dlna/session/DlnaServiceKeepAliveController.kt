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
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState

/**
 * Keeps DLNA remote playback alive across aggressive OEM screen-off / Doze policies
 * (such as Samsung One UI MARs / Freecess on Galaxy Z Fold6):
 * 1. Switches MediaSession between PLAYBACK_TYPE_REMOTE (VolumeProvider) and PLAYBACK_TYPE_LOCAL.
 * 2. Maintains a dedicated background media AudioTrack anchor (inaudible 24 kHz Nyquist carrier on
 *    built-in speaker, pure silence on Bluetooth/headset, without requesting AudioFocus) while the
 *    app is backgrounded or screen-locked during active DLNA playback.
 * 3. Periodically renews timed WakeLock/WifiLock leases and reasserts mediaPlayback foreground state.
 */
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
        private const val KEEPALIVE_INTERVAL_MS = 2_000L
        private const val VOLUME_STEP_PERCENT = 5
    }

    @Volatile
    private var screenInteractive = true
    @Volatile
    private var lastBackgroundOrScreenOff = false
    private var loopJob: Job? = null
    private var remoteSessionConfigured = false
    private var remoteVolumeControlMode = -1
    private var remoteVolumeProvider: VolumeProvider? = null
    private val anchor = BackgroundAudioAnchor("NeriDlnaAudioAnchor")

    fun onScreenInteractiveChanged(interactive: Boolean) {
        screenInteractive = interactive
        if (interactive) {
            DlnaCastManager.nudgePolling()
        }
        update(if (interactive) "screen_on" else "screen_off")
        if (!interactive && shouldHoldKeepAlive()) {
            renewLocksAction(true)
            val reasserted = if (host.foregroundStarted()) {
                host.reassertForeground("dlna_screen_off")
            } else {
                host.ensureForeground()
            }
            if (reasserted) {
                updateAnchor("dlna_screen_off_reassert")
            }
        }
    }

    fun onCastStateChanged(
        state: DlnaCastState,
        session: MediaSession?,
        localAudioAttributes: AudioAttributes
    ) {
        syncMediaSessionPlaybackType(state, session, localAudioAttributes)
        update("dlna_cast_state")
    }

    fun update(reason: String) {
        if (!shouldHoldKeepAlive()) {
            lastBackgroundOrScreenOff = false
            anchor.stop("inactive:$reason")
            loopJob?.cancel()
            loopJob = null
            return
        }
        val bgOrScreenOff = isBackgroundOrScreenOff()
        val enteredBackground = bgOrScreenOff && !lastBackgroundOrScreenOff
        lastBackgroundOrScreenOff = bgOrScreenOff
        if (bgOrScreenOff) {
            renewLocksAction(enteredBackground)
            if (enteredBackground) {
                if (host.foregroundStarted()) {
                    host.reassertForeground("dlna_bg_enter:$reason")
                } else {
                    host.ensureForeground()
                }
            } else if (!host.foregroundStarted()) {
                host.ensureForeground()
            }
        }
        updateAnchor(reason)
        ensureLoop()
    }

    fun cancelLoop() {
        lastBackgroundOrScreenOff = false
        loopJob?.cancel()
        loopJob = null
        anchor.stop("cancel_loop")
    }

    fun close() {
        cancelLoop()
        anchor.stop("service_destroy")
        remoteVolumeProvider = null
        remoteSessionConfigured = false
        remoteVolumeControlMode = -1
    }

    private fun shouldHoldKeepAlive(): Boolean = holdKeepAliveProvider()

    private fun isBackgroundOrScreenOff(): Boolean =
        !appInForegroundProvider() || !screenInteractive

    private fun updateAnchor(reason: String) {
        val shouldRunAnchor = shouldHoldKeepAlive() &&
            isBackgroundOrScreenOff() &&
            host.foregroundStarted()
        if (shouldRunAnchor) {
            anchor.start(context, reason)
        } else {
            anchor.stop("idle:$reason")
        }
    }

    private fun ensureLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            while (isActive) {
                delay(KEEPALIVE_INTERVAL_MS)
                if (!shouldHoldKeepAlive()) {
                    anchor.stop("loop_inactive")
                    loopJob = null
                    return@launch
                }
                renewLocksAction(false)
                if (isBackgroundOrScreenOff()) {
                    val ready = if (host.foregroundStarted()) {
                        host.reassertForeground("dlna_keepalive")
                    } else {
                        host.ensureForeground()
                    }
                    if (!ready) {
                        host.onForegroundFailure("dlna_keepalive")
                        return@launch
                    }
                    updateAnchor("dlna_keepalive_tick")
                    host.updatePlaybackPresentation()
                } else {
                    anchor.stop("foreground_active")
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
            if (session == null) return
            val controlType = if (state.volumeSupported) {
                VolumeProvider.VOLUME_CONTROL_ABSOLUTE
            } else {
                VolumeProvider.VOLUME_CONTROL_FIXED
            }
            val currentVol = (state.remoteVolume ?: 50).coerceIn(0, 100)
            if (!remoteSessionConfigured ||
                remoteVolumeControlMode != controlType ||
                remoteVolumeProvider == null
            ) {
                val provider = object : VolumeProvider(controlType, 100, currentVol) {
                    override fun onSetVolumeTo(volume: Int) {
                        val clamped = DlnaCastStateMachine.clampRemoteVolume(volume)
                        currentVolume = clamped
                        DlnaCastManager.setRemoteVolume(clamped)
                    }

                    override fun onAdjustVolume(direction: Int) {
                        if (direction == 0) return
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
                    remoteSessionConfigured = true
                    remoteVolumeControlMode = controlType
                }.onFailure { err ->
                    NPLogger.w(TAG, "setPlaybackToRemote failed", err)
                }
            } else if (remoteVolumeProvider?.currentVolume != currentVol) {
                runCatching { remoteVolumeProvider?.currentVolume = currentVol }
            }
        } else if (remoteSessionConfigured) {
            remoteSessionConfigured = false
            remoteVolumeControlMode = -1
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
