package moe.ouom.neriplayer.core.player.watchdog

import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

/**
 * 两个看门狗共同需要的播放器状态与恢复动作；每次调用都现读，
 * 播放器、协程作用域和当前歌曲在重新初始化或切歌后都会换掉
 */
internal interface PlaybackWatchdogPort {
    fun mainScope(): CoroutineScope
    fun isInitialized(): Boolean
    fun isPlayerInitialized(): Boolean
    fun player(): Player
    fun bufferedDurationMs(): Long
    fun currentSong(): SongItem?
    fun isLocalSong(song: SongItem): Boolean
    fun resumePlaybackRequested(): Boolean
    fun switchToNextPlaybackCandidate(
        reason: String,
        invalidateCurrentCache: Boolean,
        expectedRequestToken: Long
    ): Boolean

    /** 卡顿恢复的地址刷新：不回退、跳过冷却、刷新后从 [resumePositionMs] 继续播放 */
    fun refreshUrlForStallRecovery(
        resumePositionMs: Long,
        reason: String,
        commandSource: PlaybackCommandSource,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy? = null,
        cacheKeyToInvalidateBeforeResolve: String? = null
    )
}

internal interface PlaybackStartupWatchdogPort : PlaybackWatchdogPort {
    fun displayedPositionMs(): Long
    fun isYouTubeMusicTrack(song: SongItem): Boolean
    fun isExpeditedYouTubeSeekRecoveryPending(): Boolean
    fun pendingSeekPositionOrNull(): Long?
    fun isUsbExclusivePlaybackEnabled(): Boolean
    fun isMixedPlaybackAllowed(): Boolean
    fun usbNativeState(): UsbExclusiveNativeState
    fun usbAudioPathState(): UsbExclusiveAudioPathState
    fun currentMediaUrl(): String?
    fun requiresPcmAudioProcessing(): Boolean?
    fun offloadedPlayback(): Boolean?
    fun isAudioOffloadStallFallbackActive(): Boolean
    fun activateAudioOffloadStallFallback(confirmed: Boolean)
    fun updateAudioOffloadPreferences(reason: String)
    fun recoverUsbExclusivePlaybackIfUnhealthy(reason: String, forceRecovery: Boolean): Boolean
    fun advanceAfterPlaybackFailure(source: String)
}

internal interface PlaybackRuntimeWatchdogPort : PlaybackWatchdogPort {
    fun isCastingActive(): Boolean
    fun isUrlRefreshInFlight(): Boolean
    fun isAudioRouteMuteSuppressed(): Boolean
    fun isPendingPauseActive(): Boolean
    fun applyAudioFocusPolicyOnMainThread()
    fun releaseTransitionWakeLock(requestToken: Long, reason: String)
    fun holdPlaybackForNetworkIfOffline(reason: String): Boolean
    fun postPlaybackFailedError(errorCode: String)

    /** 强制落盘、不淡出、清空输出的安全暂停 */
    fun pauseForSafety(debugReason: String)
}
