@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback.start

import android.os.Looper
import androidx.media3.common.Player
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.focus.StartupAudioFocusController
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.policy.command.PlaybackStartPlan
import moe.ouom.neriplayer.core.player.policy.command.resolveEffectivePlaybackStartPlan
import moe.ouom.neriplayer.core.player.policy.command.resolveExoRepeatMode
import moe.ouom.neriplayer.core.player.policy.command.resolveManagedPlaybackStartPlan
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode

internal class ManagedPlaybackStart(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val playerPreferences: PlayerPreferencesOwner,
    private val playbackFade: PlaybackFadePreferencesOwner,
    private val playbackVolume: PlaybackVolumeOwner,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val lifecycle: PlaybackLifecyclePort
) {
    private val currentSongFlow get() = nowPlaying.currentSong
    private val repeatModeSetting get() = nowPlaying.repeatModeSetting
    private val player get() = engine.player
    private val mainScope get() = runtimeSession.mainScope
    private val usbExclusivePlaybackEnabled get() = playerPreferences.output.usbExclusivePlaybackEnabled
    private val sleepTimerManager get() = runtimeSession.sleepTimerManager

    fun preparePlayerForManagedStart(plan: PlaybackStartPlan) {
        if (!engine.isPlayerInitialized()) return
        playbackVolume.cancelVolumeFade()
        val effectivePlan = resolveEffectivePlaybackStartPlan(
            plan = plan,
            usbExclusivePlaybackEnabled = usbExclusivePlaybackEnabled
        )
        NPLogger.d(
            "NERI-PlayerManager",
            "preparePlayerForManagedStart: useFadeIn=${effectivePlan.useFadeIn}, fadeDurationMs=${effectivePlan.fadeDurationMs}, initialVolume=${effectivePlan.initialVolume}, currentSong=${currentSongFlow.value?.name}"
        )
        player.playWhenReady = false
        player.volume = playbackVolume.volumeWhileAudioRouteMuted(effectivePlan.initialVolume)
    }

    fun startPlayerPlaybackWithFade(plan: PlaybackStartPlan) {
        playbackVolume.cancelVolumeFade()
        StartupAudioFocusController.release("playback_start")
        val effectivePlan = resolveEffectivePlaybackStartPlan(
            plan = plan,
            usbExclusivePlaybackEnabled = usbExclusivePlaybackEnabled
        )
        NPLogger.d(
            "NERI-PlayerManager",
            "startPlayerPlaybackWithFade: useFadeIn=${effectivePlan.useFadeIn}, fadeDurationMs=${effectivePlan.fadeDurationMs}, initialVolume=${effectivePlan.initialVolume}, currentSong=${currentSongFlow.value?.name}"
        )
        runPlayerActionOnMainThread {
            if (!engine.isPlayerInitialized()) return@runPlayerActionOnMainThread
            if (usbExclusivePlaybackEnabled && !runtimeSession.playbackTransportOwner.isUsbNativePlaybackStable()) {
                markUsbExclusivePlaybackPreparing(true, "playback_start")
            }
            if (!lifecycle.prepareUsbExclusiveRouteForManualPlayback("playback_start")) {
                return@runPlayerActionOnMainThread
            }
            runtimeSession.systemMixedPlaybackGuard?.beforePlaybackStart(player.playWhenReady)
            runtimeSession.playbackTransportOwner.applyAudioFocusPolicyOnMainThread()
            runtimeSession.mixedPlaybackFocus.beforePlaybackStart()
            player.volume = playbackVolume.volumeWhileAudioRouteMuted(effectivePlan.initialVolume)
            player.playWhenReady = true
            player.play()
        }
        if (!effectivePlan.useFadeIn) {
            return
        }
        playbackVolume.startFadeIn(effectivePlan.fadeDurationMs)
    }

    fun resolveCurrentPlaybackStartPlan(
        useTrackTransitionFade: Boolean = false,
        useUsbTransitionProtection: Boolean = false,
        forceStartupProtectionFade: Boolean = false
    ): PlaybackStartPlan {
        val fade = playbackFade.current
        return resolveManagedPlaybackStartPlan(
            playbackFadeInEnabled = fade.fadeInEnabled,
            playbackFadeInDurationMs = fade.fadeInDurationMs,
            playbackCrossfadeInDurationMs = fade.crossfadeInDurationMs,
            useTrackTransitionFade = useTrackTransitionFade,
            useUsbTransitionProtection = useUsbTransitionProtection,
            forceStartupProtectionFade = forceStartupProtectionFade
        )
    }

    fun runPlayerActionOnMainThread(action: () -> Unit) {
        if (!engine.isPlayerInitialized()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
            return
        }
        mainScope.launch {
            if (!engine.isPlayerInitialized()) return@launch
            action()
        }
    }

    fun isPreparedInPlayer(): Boolean =
        player.currentMediaItem != null &&
            player.playbackState == Player.STATE_READY &&
            !playbackStartupWatchdog.isReadyAtStartUnhealthy()

    fun syncExoRepeatMode() {
        val timerState = sleepTimerManager.timerState.value
        val shouldLetPlaybackEndForSleepTimer =
            timerState.isActive && timerState.mode == SleepTimerMode.FINISH_CURRENT
        val desired = resolveExoRepeatMode(
            repeatModeSetting = repeatModeSetting,
            shouldLetPlaybackEndForSleepTimer = shouldLetPlaybackEndForSleepTimer
        )
        if (player.repeatMode != desired) {
            player.repeatMode = desired
        }
    }

    fun markUsbExclusivePlaybackPreparing(preparing: Boolean, reason: String) {
        if (!nowPlaying.markUsbExclusivePlaybackPreparing(preparing)) return
        NPLogger.d(
            "NERI-UsbExclusive",
            "playback preparing=$preparing reason=$reason"
        )
    }
}

internal interface PlaybackLifecyclePort {
    fun ensureInitialized()
    fun clearUsbExclusiveInterruptedPlaybackIntent(reason: String)
    fun prepareUsbExclusiveRouteForManualPlayback(reason: String): Boolean
    fun updateAudioOffloadPreferences(reason: String)
}
