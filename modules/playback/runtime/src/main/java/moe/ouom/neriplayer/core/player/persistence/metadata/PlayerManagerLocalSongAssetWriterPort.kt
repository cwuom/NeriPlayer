@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

internal object PlayerManagerLocalSongAssetWriterPort : LocalSongAssetWriterPort {
    override fun isCurrentSong(song: SongItem): Boolean =
        PlayerManager.isCurrentSong(song)

    override fun resumePositionMs(): Long = PlayerManager.playbackProgressOwner.resumePositionMs()

    override fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean) =
        PlayerManager.playbackTransport.stopPlaybackPreservingQueueImpl(clearMediaUrl)

    override fun playAtIndex(index: Int, resumePositionMs: Long, commandSource: PlaybackCommandSource, forceStartupProtectionFade: Boolean, startPaused: Boolean, allowRememberedLongFormPosition: Boolean) =
        PlayerManager.songPlaybackStart.playAtIndex(index, resumePositionMs, commandSource = commandSource, forceStartupProtectionFade = forceStartupProtectionFade, startPaused = startPaused, allowRememberedLongFormPosition = allowRememberedLongFormPosition)

    override fun localMediaSourceContext(song: SongItem): ResolvedLocalMediaSource? =
        PlayerManager.localMediaSourceContext(song)

    override fun getLocalizedString(resId: Int, vararg formatArgs: Any): String =
        PlayerManager.getLocalizedString(resId, *formatArgs)
}
