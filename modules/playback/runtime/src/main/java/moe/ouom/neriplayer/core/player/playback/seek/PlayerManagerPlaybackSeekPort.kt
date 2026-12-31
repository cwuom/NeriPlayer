@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback.seek

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

internal object PlayerManagerPlaybackSeekPort : PlaybackSeekPort {
    override fun ensureInitialized() =
        PlayerManager.ensureInitialized()

    override fun shouldBlockLocalRoomControl(commandSource: PlaybackCommandSource): Boolean =
        PlayerManager.shouldBlockLocalRoomControl(commandSource)

    override fun debugStackHint(): String =
        PlayerManager.debugStackHint(skipFrames = 2, maxFrames = 6)

    override fun moveRetryPosition(song: SongItem, positionMs: Long) =
        PlayerManager.urlRefresh.moveServerRecoveryPosition(AppQueueSongIdentity.stableKey(song), positionMs)

    override fun persistLongFormPlaybackProgress(song: SongItem?, positionMs: Long, durationMs: Long, source: PlaybackCommandSource) =
        PlayerManager.playbackProgressOwner.persistSeekPosition(song, positionMs, durationMs, byListener = source == PlaybackCommandSource.LOCAL)

    override fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, queue: List<SongItem>?, currentIndex: Int?, positionMs: Long?, shouldPlay: Boolean?) =
        PlayerManager.emitPlaybackCommand(type, source, queue, currentIndex, positionMs, shouldPlay)

    override fun refreshCurrentSongUrl(resumePositionMs: Long, allowFallback: Boolean, reason: String, bypassCooldown: Boolean, resumePlaybackAfterRefresh: Boolean, resumedPlaybackCommandSource: PlaybackCommandSource?, youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy?) =
        PlayerManager.refreshCurrentSongUrl(resumePositionMs, allowFallback, reason, bypassCooldown, resumePlaybackAfterRefresh = resumePlaybackAfterRefresh, resumedPlaybackCommandSource = resumedPlaybackCommandSource, youtubeRecoveryStrategy = youtubeRecoveryStrategy)
}
