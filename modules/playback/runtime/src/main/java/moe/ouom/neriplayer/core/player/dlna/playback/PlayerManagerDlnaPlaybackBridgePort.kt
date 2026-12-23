@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.dlna.playback

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

internal object PlayerManagerDlnaPlaybackBridgePort : DlnaPlaybackBridgePort {
    override fun runPlayerActionOnMainThread(action: () -> Unit) =
        PlayerManager.runPlayerActionOnMainThread(action)

    override fun pauseImpl(forcePersist: Boolean, commandSource: PlaybackCommandSource, allowFadeOut: Boolean, debugReason: String, flushPlayerOutput: Boolean) =
        PlayerManager.playbackTransport.pauseImpl(forcePersist, commandSource, allowFadeOut, debugReason = debugReason, flushPlayerOutput = flushPlayerOutput)

    override fun getLocalizedString(resId: Int, vararg formatArgs: Any): String =
        PlayerManager.getLocalizedString(resId, *formatArgs)

    override fun playAtIndex(index: Int, resumePositionMs: Long, commandSource: PlaybackCommandSource, forceStartupProtectionFade: Boolean, startPaused: Boolean, allowRememberedLongFormPosition: Boolean) =
        PlayerManager.songPlaybackStart.playAtIndex(index, resumePositionMs, commandSource = commandSource, forceStartupProtectionFade = forceStartupProtectionFade, startPaused = startPaused, allowRememberedLongFormPosition = allowRememberedLongFormPosition)

    override fun handleTrackEnded() =
        PlayerManager.queueNavigation.handleTrackEnded()

    override fun pause() =
        PlayerManager.pause()

    override fun markAutoTrackAdvance() =
        PlayerManager.markAutoTrackAdvance()

    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) =
        PlayerManager.setCurrentSongForPlayback(song, syncLyricon)

    override fun bumpCurrentQueueDisplayRevision() =
        PlayerManager.bumpCurrentQueueDisplayRevision()

    override fun postPlayerEvent(event: PlayerEvent) =
        PlayerManager.postPlayerEvent(event)

    override fun isLocalSong(song: SongItem): Boolean =
        PlayerManager.isLocalSong(song)

    override fun computeCacheKey(song: SongItem, youtubePreferM4aOverride: Boolean): String =
        PlayerManager.computeCacheKey(song, youtubePreferM4aOverride = youtubePreferM4aOverride)

    override suspend fun tryReadVerifiedOfflineCacheResult(cacheKey: String, song: SongItem): SongUrlResult.Success? =
        PlayerManager.tryReadVerifiedOfflineCacheResult(cacheKey, song)

    override suspend fun resolveSongUrl(song: SongItem, forceRefresh: Boolean, sideEffects: RefreshResolverSideEffects, allowGenericPrefetchCache: Boolean, preferYouTubeM4a: Boolean, requireYouTubeDirect: Boolean): SongUrlResult =
        PlayerManager.songUrlResolver.resolveSongUrl(
            song, forceRefresh, sideEffects = sideEffects, allowGenericPrefetchCache = allowGenericPrefetchCache,
            preferYouTubeM4a = preferYouTubeM4a, requireYouTubeDirect = requireYouTubeDirect,
            retryBudget = SongUrlRetryBudget(modRequest = ModUrlRequest(ModUrlReason.Cast))
        )

    override fun persistLongFormPlaybackProgress(song: SongItem?, positionMs: Long, durationMs: Long) =
        PlayerManager.persistLongFormPlaybackProgress(song, positionMs, durationMs)

    override fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, queue: List<SongItem>?, currentIndex: Int?, positionMs: Long?, shouldPlay: Boolean?) =
        PlayerManager.emitPlaybackCommand(type, source, queue, currentIndex, positionMs, shouldPlay)

    override fun playImpl(commandSource: PlaybackCommandSource, allowFadeIn: Boolean, resumePositionOverrideMs: Long?) =
        PlayerManager.playbackTransport.playImpl(commandSource, allowFadeIn = allowFadeIn, resumePositionOverrideMs = resumePositionOverrideMs)

    override fun syncPlaybackStatsPlayingState(playing: Boolean, reason: String) =
        PlayerManager.syncPlaybackStatsPlayingState(playing, reason)
}
