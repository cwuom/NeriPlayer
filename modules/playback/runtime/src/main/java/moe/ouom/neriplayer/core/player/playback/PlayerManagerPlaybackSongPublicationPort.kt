package moe.ouom.neriplayer.core.player.playback

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerPlaybackSongPublicationPort : PlaybackSongPublicationPort {
    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) =
        PlayerManager.setCurrentSongForPlayback(song, syncLyricon)

    override fun bumpCurrentQueueDisplayRevision() = PlayerManager.bumpCurrentQueueDisplayRevision()
}
