package moe.ouom.neriplayer.core.player.playback

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerLateLongFormResumePort : LateLongFormResumePort {
    override fun resolveRememberedLongFormPlaybackStartPosition(
        song: SongItem,
        requestedPositionMs: Long,
        allowRememberedPosition: Boolean
    ): Long = PlayerManager.resolveRememberedLongFormPlaybackStartPosition(song, requestedPositionMs, allowRememberedPosition)

    override fun resumeAt(song: SongItem, positionMs: Long) {
        PlayerManager.seekTo(positionMs)
        PlayerManager.playbackProgressOwner.onResumed(song, positionMs)
    }
}
