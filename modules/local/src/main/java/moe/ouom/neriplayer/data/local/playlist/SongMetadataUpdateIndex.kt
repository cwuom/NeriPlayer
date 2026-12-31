package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.isMediaStoreAudioReference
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

/** 媒体库重建后，其他歌单可能还记着已分给另一首歌的旧编号 */
internal fun SongItem.hasConflictingMediaStorePath(other: SongItem): Boolean {
    val path = localFilePath ?: return false
    val otherPath = other.localFilePath ?: return false
    if (path == otherPath || !path.startsWith('/') || !otherPath.startsWith('/')) return false
    return isMediaStoreAudioReference(mediaUri) && isMediaStoreAudioReference(other.mediaUri)
}
