package moe.ouom.neriplayer.core.player.watchdog

import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.lifecycle.recoverUsbExclusivePlaybackIfUnhealthy
import moe.ouom.neriplayer.core.player.lifecycle.updateAudioOffloadPreferences
import moe.ouom.neriplayer.core.player.network.holdPlaybackForNetworkIfOffline
import moe.ouom.neriplayer.core.player.playback.advanceAfterPlaybackFailure
import moe.ouom.neriplayer.core.player.playback.pauseImpl
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

internal abstract class PlayerManagerWatchdogPort : PlaybackWatchdogPort {
    override fun mainScope(): CoroutineScope = PlayerManager.mainScope

    override fun isInitialized(): Boolean = PlayerManager.initialized

    override fun isPlayerInitialized(): Boolean = PlayerManager.isPlayerInitialized()

    override fun player(): Player = PlayerManager.player

    override fun bufferedDurationMs(): Long =
        runCatching { PlayerManager.player.totalBufferedDuration.coerceAtLeast(0L) }.getOrDefault(0L)

    override fun currentSong(): SongItem? = PlayerManager.currentSongFlow.value

    override fun isLocalSong(song: SongItem): Boolean = PlayerManager.isLocalSong(song)

    override fun resumePlaybackRequested(): Boolean = PlayerManager.resumePlaybackRequested

    override fun switchToNextPlaybackCandidate(
        reason: String,
        invalidateCurrentCache: Boolean,
        expectedRequestToken: Long
    ): Boolean = PlayerManager.playbackCandidates.trySwitchToNext(
        reason = reason,
        invalidateCurrentCache = invalidateCurrentCache,
        expectedRequestToken = expectedRequestToken
    )

    override fun refreshUrlForStallRecovery(
        resumePositionMs: Long,
        reason: String,
        commandSource: PlaybackCommandSource,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy?,
        cacheKeyToInvalidateBeforeResolve: String?
    ) {
        PlayerManager.refreshCurrentSongUrl(
            resumePositionMs = resumePositionMs,
            allowFallback = false,
            reason = reason,
            bypassCooldown = true,
            fallbackSeekPositionMs = resumePositionMs,
            resumePlaybackAfterRefresh = true,
            resumedPlaybackCommandSource = commandSource,
            youtubeRecoveryStrategy = youtubeRecoveryStrategy,
            cacheKeyToInvalidateBeforeResolve = cacheKeyToInvalidateBeforeResolve
        )
    }
}

internal object PlayerManagerStartupWatchdogPort : PlayerManagerWatchdogPort(), PlaybackStartupWatchdogPort {
    override fun displayedPositionMs(): Long = PlayerManager.playbackPositionFlow.value

    override fun isYouTubeMusicTrack(song: SongItem): Boolean = PlayerManager.isYouTubeMusicTrack(song)

    override fun isExpeditedYouTubeSeekRecoveryPending(): Boolean =
        PlayerManager.expeditedYouTubeSeekRecoveryPending

    override fun pendingSeekPositionOrNull(): Long? = PlayerManager.pendingSeekPositionOrNull()

    override fun isUsbExclusivePlaybackEnabled(): Boolean = PlayerManager.usbExclusivePlaybackEnabled

    override fun isMixedPlaybackAllowed(): Boolean = PlayerManager.playerPreferences.output.allowMixedPlaybackEnabled

    override fun usbNativeState(): UsbExclusiveNativeState = UsbExclusiveSessionController.state.value

    override fun usbAudioPathState(): UsbExclusiveAudioPathState = UsbExclusiveAudioPathTracker.state.value

    override fun currentMediaUrl(): String? = PlayerManager.currentMedia.mediaUrl.value

    override fun requiresPcmAudioProcessing(): Boolean? = PlayerManager.lastRequiresPcmAudioProcessing

    override fun isAudioOffloadStallFallbackActive(): Boolean = PlayerManager.audioOffloadStallFallbackActive

    override fun activateAudioOffloadStallFallback() {
        PlayerManager.engine.activateAudioOffloadStallFallback()
    }

    override fun updateAudioOffloadPreferences(reason: String) {
        PlayerManager.updateAudioOffloadPreferences(reason)
    }

    override fun recoverUsbExclusivePlaybackIfUnhealthy(reason: String, forceRecovery: Boolean): Boolean =
        PlayerManager.recoverUsbExclusivePlaybackIfUnhealthy(reason = reason, forceRecovery = forceRecovery)

    override fun advanceAfterPlaybackFailure(source: String) {
        PlayerManager.advanceAfterPlaybackFailure(source = source)
    }
}

internal object PlayerManagerRuntimeWatchdogPort : PlayerManagerWatchdogPort(), PlaybackRuntimeWatchdogPort {
    override fun isCastingActive(): Boolean = DlnaCastManager.isCastingActive()

    override fun isUrlRefreshInFlight(): Boolean = PlayerManager.urlRefresh.hasInFlightRefresh()

    override fun isAudioRouteMuteSuppressed(): Boolean = PlayerManager.audioRouteMuteSuppressedFlow.value

    override fun isPendingPauseActive(): Boolean = PlayerManager.playbackVolume.pendingPauseJobForTest?.isActive == true

    override fun applyAudioFocusPolicyOnMainThread() {
        PlayerManager.applyAudioFocusPolicyOnMainThread()
    }

    override fun releaseTransitionWakeLock(requestToken: Long, reason: String) {
        PlaybackTransitionWakeLock.release(requestToken, reason)
    }

    override fun holdPlaybackForNetworkIfOffline(reason: String): Boolean =
        PlayerManager.holdPlaybackForNetworkIfOffline(reason)

    override fun postPlaybackFailedError(errorCode: String) {
        PlayerManager.postPlayerEvent(
            PlayerEvent.ShowError(
                PlayerManager.getLocalizedString(CoreCommonR.string.player_playback_failed_with_code, errorCode)
            )
        )
    }

    override fun pauseForSafety(debugReason: String) {
        PlayerManager.pauseImpl(
            forcePersist = true,
            commandSource = PlaybackCommandSource.LOCAL_SAFETY,
            allowFadeOut = false,
            debugReason = debugReason,
            flushPlayerOutput = true
        )
    }
}
