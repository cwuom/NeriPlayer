package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem

internal class SongDuplicateIndex(
    private val includeLocalMetadataFallback: Boolean
) {
    private val identities = HashSet<SongIdentity>()
    private val localKeys = HashSet<String>()

    fun add(song: SongItem) {
        identities += song.identity()
        localKeys += LocalSongSupport.localDuplicateKeys(song, includeLocalMetadataFallback)
    }

    fun contains(song: SongItem): Boolean {
        if (song.identity() in identities) return true
        val keys = LocalSongSupport.localDuplicateKeys(song, includeLocalMetadataFallback)
        return keys.any(localKeys::contains)
    }
}
