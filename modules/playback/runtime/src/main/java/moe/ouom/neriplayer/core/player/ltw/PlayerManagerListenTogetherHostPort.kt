package moe.ouom.neriplayer.core.player.ltw

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.url.resolve.ShareableListenTogetherStreamResolution
import moe.ouom.neriplayer.data.ltw.playback.ListenTogetherPlaybackHost
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherStreamResolution
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

object PlayerManagerListenTogetherHost : ListenTogetherPlaybackHost {
    private val streams = ListenTogetherStreamAccess(PlayerManagerListenTogetherStreamPort)

    override fun onListenTogetherSessionJoined() {
        PlayerManager.disableHeartbeatForListenTogetherRoom()
    }

    override val currentSongFlow get() = PlayerManager.currentSongFlow
    override val currentQueueFlow get() = PlayerManager.currentQueueFlow
    override val isPlayingFlow get() = PlayerManager.isPlayingFlow
    override val playWhenReadyFlow get() = PlayerManager.playWhenReadyFlow
    override val playerPlaybackStateFlow get() = PlayerManager.playerPlaybackStateFlow
    override val playbackPositionFlow get() = PlayerManager.playbackPositionFlow
    override val currentMediaUrlFlow get() = PlayerManager.currentMediaUrlFlow
    override val repeatModeFlow get() = PlayerManager.repeatModeFlow
    override val shuffleModeFlow get() = PlayerManager.shuffleModeFlow
    override val playbackCommandFlow get() = PlayerManager.playbackCommandFlow
    override val shuffleRestorePlaylistReference get() = PlayerManager.shuffleRestorePlaylistReference
    override val listenTogetherSyncPlaybackRate get() = PlayerManager.listenTogetherSyncPlaybackRate
    override fun pauseImpl(forcePersist: Boolean, commandSource: PlaybackCommandSource, allowFadeOut: Boolean, debugReason: String) {
        PlayerManager.pauseImpl(forcePersist = forcePersist, commandSource = commandSource, allowFadeOut = allowFadeOut, debugReason = debugReason)
    }
    override fun play(commandSource: PlaybackCommandSource) { PlayerManager.play(commandSource) }
    override fun seekTo(positionMs: Long, commandSource: PlaybackCommandSource) { PlayerManager.seekTo(positionMs, commandSource) }
    override fun playPlaylist(queue: List<SongItem>, currentIndex: Int, commandSource: PlaybackCommandSource) { PlayerManager.playPlaylist(queue, currentIndex, commandSource = commandSource) }
    override fun applyRemoteQueueUpdate(queue: List<SongItem>, currentIndex: Int) { PlayerManager.applyRemoteQueueUpdate(queue, currentIndex) }
    override fun applyListenTogetherPlaybackMode(repeatMode: Int?, shuffleEnabled: Boolean?) { PlayerManager.applyListenTogetherPlaybackMode(repeatMode, shuffleEnabled) }
    override fun resetListenTogetherSyncPlaybackRate() = PlayerManager.resetListenTogetherSyncPlaybackRate()
    override fun setListenTogetherSyncPlaybackRate(rate: Float) = PlayerManager.setListenTogetherSyncPlaybackRate(rate)
    override fun retryListenTogetherSafetyPauseResume() = PlayerManager.listenTogetherGate.retrySafetyPauseResume()
    override fun completeListenTogetherSafetyPauseResume() = PlayerManager.listenTogetherGate.completeSafetyPauseResume()
    override fun isListenTogetherSafetyPauseResumeInFlight() = PlayerManager.listenTogetherGate.isSafetyPauseResumeInFlight()
    override fun clearListenTogetherSafetyPause() = PlayerManager.listenTogetherGate.clearSafetyPause()
    override fun shouldHoldListenTogetherPlaybackForSafetyPause(causeType: String?) = PlayerManager.listenTogetherGate.shouldHoldPlaybackForSafetyPause(causeType)
    override fun shouldWaitForListenTogetherAuthoritativeStream(song: SongItem) = PlayerManager.listenTogetherGate.shouldWaitForAuthoritativeStream(song)
    override fun isListenTogetherLocalResolutionPendingFor(song: SongItem) = PlayerManager.listenTogetherGate.isLocalResolutionPendingFor(song)
    override fun isListenTogetherAuthoritativeStreamConfirmedUnavailable(song: SongItem) = PlayerManager.listenTogetherGate.isAuthoritativeStreamConfirmedUnavailable(song)
    override fun currentPlaybackRequiresListenTogetherAuthoritativeStream() = PlayerManager.currentPlaybackRequiresListenTogetherAuthoritativeStream()
    override fun currentListenTogetherShareableStreamUrls() = PlayerManager.currentListenTogetherShareableStreamUrls()
    override fun isPendingMediaLoadActive() = PlayerManager.playbackAttempt.isPendingMediaLoadActive()
    override fun isTransportActive() = PlayerManager.isTransportActive()
    override fun isUsbExclusiveOutputEnabled() = PlayerManager.usbExclusivePlaybackEnabled
    override fun currentSong(): SongItem? = currentSongFlow.value
    override fun stableKey(song: SongItem): String? = streams.stableKey(song)
    override fun playbackPositionMs(): Long = playbackPositionFlow.value
    override fun playbackResolutionPending(): Boolean = isPendingMediaLoadActive()
    override suspend fun resolveShareableStreamUrls(song: SongItem): ListenTogetherStreamResolution =
        streams.resolveShareableStreamUrls(song)

    override fun hasUsableLocalDirectStream(track: ListenTogetherTrack): Boolean =
        streams.hasUsableLocalDirectStream(track)
}

internal object PlayerManagerListenTogetherStreamPort : ListenTogetherStreamPlayerHost {
    override fun currentSong(): SongItem? = PlayerManager.currentSongFlow.value

    override fun currentMediaUrl(): String? = PlayerManager.currentMediaUrlFlow.value

    override fun currentCandidateIsPreview(): Boolean? = PlayerManager.playbackAttempt.currentCandidate()?.isPreviewClip

    override suspend fun resolveShareableStream(song: SongItem): ShareableListenTogetherStreamResolution =
        PlayerManager.resolveShareableListenTogetherStreamUrls(song)
}
