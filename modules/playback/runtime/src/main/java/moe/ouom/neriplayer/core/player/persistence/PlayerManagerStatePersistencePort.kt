@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.playback.playAtIndex
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerStatePersistencePort : PlayerStatePersistencePort {
    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) =
        PlayerManager.setCurrentSongForPlayback(song, syncLyricon)

    override fun syncExoRepeatMode() =
        PlayerManager.syncExoRepeatMode()

    override fun ensureInitialized() =
        PlayerManager.ensureInitialized()

    override fun debugStackHint(): String =
        PlayerManager.debugStackHint(skipFrames = 2, maxFrames = 6)

    override fun isLocalSong(song: SongItem): Boolean =
        PlayerManager.isLocalSong(song)

    override fun localMediaSourceContext(song: SongItem): ResolvedLocalMediaSource? =
        PlayerManager.localMediaSourceContext(song)

    override fun isReadableLocalMediaUri(mediaUri: String?): Boolean =
        PlayerManager.isReadableLocalMediaUri(mediaUri)

    override fun playAtIndex(index: Int, resumePositionMs: Long, forceStartupProtectionFade: Boolean) =
        PlayerManager.playAtIndex(index, resumePositionMs = resumePositionMs, forceStartupProtectionFade = forceStartupProtectionFade)
}
