package moe.ouom.neriplayer.core.player.session

import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.samePlaybackSourceAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport

import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey

internal object AppQueueSongIdentity : QueueSongIdentity {
    override fun stableKey(song: SongItem): String = song.stableKey()

    override fun sameIdentity(song: SongItem, other: SongItem?): Boolean = song.sameIdentityAs(other)

    override fun samePlaybackSource(song: SongItem, other: SongItem): Boolean = song.samePlaybackSourceAs(other)

    override fun matchKeys(song: SongItem): Set<String> =
        LocalSongSupport.localDuplicateKeys(song) + "song:${song.stableKey()}"
}
