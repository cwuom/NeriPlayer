package moe.ouom.neriplayer.core.player.watchdog

import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

/** 看门狗测试用的播放器替身：状态是可写字段，恢复动作按调用顺序记成文本 */
internal class FakePlaybackWatchdogPort(
    private val scope: CoroutineScope,
    val fake: FakeExoPlayer = FakeExoPlayer()
) : PlaybackStartupWatchdogPort, PlaybackRuntimeWatchdogPort {
    var initialized = true
    var playerInitialized = true
    var song: SongItem? = SongItem(
        id = 425L, name = "Watchdog", artist = "Artist", album = "Album",
        albumId = 42L, durationMs = 180_000L, coverUrl = null
    )
    var localSong = false
    var youtubeTrack = false
    var resumeRequested = true
    var displayedPositionMs = 0L
    var expeditedYouTubeSeek = false
    var pendingSeekPositionMs: Long? = null
    var usbExclusiveEnabled = false
    var mixedPlaybackAllowed = false
    var usbNativeState = UsbExclusiveNativeState()
    var usbAudioPathState = UsbExclusiveAudioPathState()
    var mediaUrl: String? = "https://audio.example/track.flac"
    var requiresPcm: Boolean? = null
    var offloaded: Boolean? = null
    var offloadFallbackActive = false
    var usbRecoveryScheduled = false

    /** USB 恢复会重建输出链路，测试借它模拟恢复过程中播放器状态被改掉 */
    var onUsbRecovery: () -> Unit = {}
    var switchCandidateResult = false
    var castingActive = false
    var urlRefreshInFlight = false
    var audioRouteMuted = false
    var pendingPause = false
    var holdForNetwork = false
    val calls = mutableListOf<String>()

    override fun mainScope(): CoroutineScope = scope
    override fun isInitialized(): Boolean = initialized
    override fun isPlayerInitialized(): Boolean = playerInitialized
    override fun player(): Player = fake.player
    override fun bufferedDurationMs(): Long = fake.bufferedDurationMs.coerceAtLeast(0L)
    override fun currentSong(): SongItem? = song
    override fun isLocalSong(song: SongItem): Boolean = localSong
    override fun resumePlaybackRequested(): Boolean = resumeRequested

    override fun switchToNextPlaybackCandidate(
        reason: String,
        invalidateCurrentCache: Boolean,
        expectedRequestToken: Long
    ): Boolean {
        calls += "switch($reason,invalidate=$invalidateCurrentCache,token=$expectedRequestToken)"
        return switchCandidateResult
    }

    override fun refreshUrlForStallRecovery(
        resumePositionMs: Long,
        reason: String,
        commandSource: PlaybackCommandSource,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy?,
        cacheKeyToInvalidateBeforeResolve: String?
    ) {
        calls += "refresh($reason,position=$resumePositionMs,source=$commandSource," +
            "stableQuality=${youtubeRecoveryStrategy?.preferredQualityOverride},cache=$cacheKeyToInvalidateBeforeResolve)"
    }

    override fun displayedPositionMs(): Long = displayedPositionMs
    override fun isYouTubeMusicTrack(song: SongItem): Boolean = youtubeTrack
    override fun isExpeditedYouTubeSeekRecoveryPending(): Boolean = expeditedYouTubeSeek
    override fun pendingSeekPositionOrNull(): Long? = pendingSeekPositionMs
    override fun isUsbExclusivePlaybackEnabled(): Boolean = usbExclusiveEnabled
    override fun isMixedPlaybackAllowed(): Boolean = mixedPlaybackAllowed
    override fun usbNativeState(): UsbExclusiveNativeState = usbNativeState
    override fun usbAudioPathState(): UsbExclusiveAudioPathState = usbAudioPathState
    override fun currentMediaUrl(): String? = mediaUrl
    override fun requiresPcmAudioProcessing(): Boolean? = requiresPcm
    override fun offloadedPlayback(): Boolean? = offloaded
    override fun isAudioOffloadStallFallbackActive(): Boolean = offloadFallbackActive

    override fun activateAudioOffloadStallFallback(confirmed: Boolean) {
        offloadFallbackActive = true
    }

    override fun updateAudioOffloadPreferences(reason: String) {
        calls += "offload($reason)"
    }

    override fun recoverUsbExclusivePlaybackIfUnhealthy(reason: String, forceRecovery: Boolean): Boolean {
        calls += "usb($reason,force=$forceRecovery)"
        onUsbRecovery()
        return usbRecoveryScheduled
    }

    override fun advanceAfterPlaybackFailure(source: String) {
        calls += "advance($source)"
    }

    override fun isCastingActive(): Boolean = castingActive
    override fun isUrlRefreshInFlight(): Boolean = urlRefreshInFlight
    override fun isAudioRouteMuteSuppressed(): Boolean = audioRouteMuted
    override fun isPendingPauseActive(): Boolean = pendingPause

    override fun applyAudioFocusPolicyOnMainThread() {
        calls += "focus"
    }

    override fun releaseTransitionWakeLock(requestToken: Long, reason: String) {
        calls += "wakeLock($requestToken,$reason)"
    }

    override fun holdPlaybackForNetworkIfOffline(reason: String): Boolean {
        calls += "hold($reason)"
        return holdForNetwork
    }

    override fun postPlaybackFailedError(errorCode: String) {
        calls += "error($errorCode)"
    }

    override fun pauseForSafety(debugReason: String) {
        calls += "pause($debugReason)"
    }
}
