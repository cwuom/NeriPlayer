@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.LocalPlaylistPlaybackSource
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshSideEffectGate
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSessionSnapshot

internal object PlayerManagerLanHostPort : LanPlayerHost {
    override val application get() = PlayerManager.application
    override val initialized get() = PlayerManager.initialized
    override val usbExclusivePlaybackEnabled get() = PlayerManager.usbExclusivePlaybackEnabled
    override val allowMixedPlaybackEnabled get() = PlayerManager.playerPreferences.output.allowMixedPlaybackEnabled
    override val lyriconEnabled get() = PlayerManager.playerPreferences.lyricOutput.lyriconEnabled

    override val currentSongFlow get() = PlayerManager.currentSongFlow
    override val currentQueueFlow get() = PlayerManager.currentQueueFlow
    override val currentIndex get() = PlayerManager.currentIndex
    override val playbackPositionFlow get() = PlayerManager.playbackPositionFlow
    override val playbackDurationFlow get() = PlayerManager.playbackDurationFlow
    override val repeatModeFlow get() = PlayerManager.repeatModeFlow
    override val repeatModeSetting get() = PlayerManager.repeatModeSetting
    override val shuffleModeFlow get() = PlayerManager.shuffleModeFlow
    override val currentMediaUrlFlow get() = PlayerManager.currentMediaUrlFlow
    override val currentPlaybackAudioInfoFlow get() = PlayerManager.currentPlaybackAudioInfoFlow
    override val mediaUrlResolvedAtMs get() = PlayerManager.currentMedia.resolvedAtMs
    override val localPlaylistSource get() = PlayerManager.nowPlaying.localPlaylistSource

    override val localPlayerIsPlaying get() = PlayerManager.player.isPlaying
    override val localPlayerState get() = PlayerManager.player.playbackState
    override val localPlayerSpeed get() = PlayerManager.player.playbackParameters.speed
    override fun ensureInitialized() = PlayerManager.ensureInitialized()
    override fun isPlayerInitialized() = PlayerManager.isPlayerInitialized()
    override fun pauseLocalPlaybackForRoom() =
        PlayerManager.pauseImpl(commandSource = PlaybackCommandSource.REMOTE_SYNC, allowFadeOut = false, debugReason = "lan_audio_owner")

    override fun holdFocusForMixedPlayback(ownSounds: Int, inPlayerOrder: (() -> Unit) -> Unit) =
        PlayerManager.runtimeSession.mixedPlaybackFocus.beforePlaybackStart(ownSounds, inPlayerOrder)

    override fun stopLocalPlayback() = PlayerManager.player.stop()
    override fun clearLocalMediaItems() = PlayerManager.player.clearMediaItems()
    override fun stopProgressUpdates() = PlayerManager.stopProgressUpdates()
    override fun setTemporaryPlaybackSpeed(speed: Float) = PlayerManager.setPlaybackSpeed(speed, persist = false)
    override fun suppressPlaybackForAudioRouteLoss(reason: String) =
        PlayerManager.playbackVolume.suppressPlaybackForAudioRouteLoss(reason)

    override fun trackEndSleepTimer() = LanTrackEndSleepTimer(PlayerManager.sleepTimerManager)

    override fun captureQueueSession() = PlayerManager.queueStore.sessionSnapshot()
    override fun restoreQueueSession(snapshot: PlayerQueueSessionSnapshot) =
        PlayerManager.queueStore.restoreSession(snapshot.queue, snapshot.shuffleEnabled, snapshot.shuffleRestore)

    override fun updateRepeatModeSetting(repeatMode: Int) = PlayerManager.nowPlaying.updateRepeatModeSetting(repeatMode)
    override fun publishRepeatMode(repeatMode: Int) = PlayerManager.nowPlaying.publishRepeatMode(repeatMode)
    override fun syncLocalRepeatMode() = PlayerManager.syncExoRepeatMode()
    override fun setLocalShuffleMode(enabled: Boolean) { PlayerManager.player.shuffleModeEnabled = enabled }
    override fun bumpCurrentQueueDisplayRevision() = PlayerManager.bumpCurrentQueueDisplayRevision()
    override fun bindLocalPlaylistSource(source: LocalPlaylistPlaybackSource?) = PlayerManager.nowPlaying.bindLocalPlaylistSource(source)
    override fun applyRoomPlaybackMode(repeatMode: Int?, shuffleEnabled: Boolean?) =
        PlayerManager.applyListenTogetherPlaybackMode(repeatMode, shuffleEnabled)

    override fun applyRemoteQueueUpdate(songs: List<SongItem>, index: Int) = PlayerManager.applyRemoteQueueUpdate(songs, index)
    override fun updateQueuedSong(song: SongItem, transform: (SongItem) -> SongItem?) = PlayerManager.updateQueuedSong(song, transform)
    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) = PlayerManager.setCurrentSongForPlayback(song, syncLyricon)

    override fun clearMediaUrl() = PlayerManager.currentMedia.clearMediaUrl()
    override fun publishAudioInfo(info: PlaybackAudioInfo) = PlayerManager.currentMedia.publishAudioInfo(info)
    override fun restorePlaybackMedia(url: String?, resolvedAtMs: Long, audioInfo: PlaybackAudioInfo?) =
        PlayerManager.currentMedia.restore(url, resolvedAtMs, audioInfo)

    override fun publishRoomPosition(positionMs: Long) = PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.LAN, positionMs)
    override fun publishRoomPlaying(playing: Boolean) = PlayerManager.playbackStatus.publishPlaying(PlaybackStatusWriter.LAN, playing)
    override fun setPlaybackDuration(durationMs: Long) = PlayerManager.playbackProgressOwner.setDuration(durationMs)
    override fun publishPlaybackControlPlaying(playing: Boolean) = PlayerManager.nowPlaying.publishPlaybackControlPlaying(playing)
    override fun publishPlayWhenReady(playWhenReady: Boolean) = PlayerManager.nowPlaying.publishPlayWhenReady(playWhenReady)
    override fun publishPlayerPlaybackState(state: Int) = PlayerManager.nowPlaying.publishPlayerPlaybackState(state)
    override fun syncPlaybackStatsPlayingState(playing: Boolean, reason: String) = PlayerManager.syncPlaybackStatsPlayingState(playing, reason)
    override fun reportRoomPlaybackProgress(positionMs: Long) {
        PlayerManager.playbackStatsOwner.onProgress(positionMs, writesEnabled = true)
    }

    override fun persistPausedPlaybackState(positionMs: Long) =
        PlayerManager.scheduleStatePersist(positionMs = positionMs, shouldResumePlayback = false, debounceMs = 0)

    override fun persistPausedPlaybackState() = PlayerManager.scheduleStatePersist(shouldResumePlayback = false, debounceMs = 0)

    override fun updateExternalLyricLine(positionMs: Long) = PlayerManager.externalLyricOutput.updateLine(positionMs)
    override fun syncExternalLyrics(song: SongItem?) = PlayerManager.externalLyricOutput.syncLyrics(song)
    override fun syncLyriconSong(song: SongItem?) = PlayerManager.externalLyricOutput.syncLyriconSong(song)
    override suspend fun loadUnsharedLyrics(song: SongItem) = PlayerManager.lyricsLoader.getLyrics(song, useLanPresentation = false)
    override suspend fun loadUnsharedTranslatedLyrics(song: SongItem) = PlayerManager.lyricsLoader.getTranslatedLyrics(song, useLanPresentation = false)
    override suspend fun loadUnsharedRomanizedLyrics(song: SongItem, original: List<LyricEntry>) =
        PlayerManager.lyricsLoader.getRomanizedLyrics(song, useLanPresentation = false) { original }

    override fun currentShareableStreamUrls() = PlayerManager.currentListenTogetherShareableStreamUrls()
    override fun currentPlaybackCacheKeyForRecovery() = PlayerManager.currentPlaybackCacheKeyForRecovery()
    override fun lanRelayDataSourceFactory(): ConditionalHttpDataSourceFactory? = PlayerManager.conditionalHttpFactory

    override suspend fun awaitPlaybackMediaCache() = PlayerManager.engine.awaitPlaybackMediaCache()
    override fun computeCacheKey(song: SongItem) = PlayerManager.computeCacheKey(song)
    override val currentPlaybackCache get() = PlayerManager.cache
    override fun isPlaybackCacheKeyUnsafe(key: String) = PlayerManager.playbackCacheDescriptors.isPlaybackCacheKeyUnsafe(key)
    override suspend fun readVerifiedCacheForRoom(key: String, song: SongItem) =
        PlayerManager.tryReadVerifiedOfflineCacheResult(key, song, shouldApplyCacheMutation = { false })

    override suspend fun resolveModStream(song: SongItem, forceRefresh: Boolean) =
        PlayerManager.resolveSongUrl(song, forceRefresh, sideEffects = RefreshResolverSideEffects(RefreshSideEffectGate { false }))

    override suspend fun resolveRoomStreamUrls(
        song: SongItem,
        firstQualityOnly: Boolean,
        forceRefresh: Boolean,
        youtubeRecovery: YouTubePlaybackRecoveryStrategy?,
    ) = PlayerManager.resolveShareableListenTogetherStreamUrls(
        song, progressiveRelay = true, firstQualityOnly = firstQualityOnly, forceRefresh = forceRefresh, youtubeRecovery = youtubeRecovery,
    )

    override suspend fun resolveNeteaseMatchedLocalSource(song: SongItem) =
        PlayerManager.neteaseFallbackResolver.tryResolveNeteaseMatchedLocalSource(song)

    override suspend fun resolveNeteaseAutoBiliSource(song: SongItem) =
        PlayerManager.neteaseFallbackResolver.tryResolveNeteaseAutoBiliSource(song)
}
