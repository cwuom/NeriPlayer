package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.hasConflictingMediaStorePath
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem

internal class SongMetadataUpdateIndex(updates: List<SongMetadataUpdate>) {
    private val byIdentity = HashMap<SongIdentity, SongMetadataUpdate>(updates.size * 2)
    private val byLocalKey = HashMap<String, SongMetadataUpdate>(updates.size * 3)

    init {
        updates.forEach { update ->
            byIdentity[update.originalSong.identity()] = update
            LocalSongSupport.localDuplicateKeys(
                song = update.originalSong,
                includeMetadataFallback = true
            ).forEach { key ->
                byLocalKey.putIfAbsent(key, update)
            }
        }
    }

    fun find(song: SongItem): SongMetadataUpdate? {
        byIdentity[song.identity()]?.takeUnless { song.hasConflictingMediaStorePath(it.originalSong) }?.let { return it }
        return LocalSongSupport.localDuplicateKeys(
            song = song,
            includeMetadataFallback = true
        ).firstNotNullOfOrNull { key ->
            byLocalKey[key]?.takeUnless { song.hasConflictingMediaStorePath(it.originalSong) }
        }
    }
}
