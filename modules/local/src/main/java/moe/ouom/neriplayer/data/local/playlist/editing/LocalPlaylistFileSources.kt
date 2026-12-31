package moe.ouom.neriplayer.data.local.playlist.editing

import android.content.Context
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.preferredLocalMediaReference
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStateStore
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistBootstrap
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistPublication
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem

internal class LocalPlaylistFileSources(
    private val context: Context,
    private val state: LocalPlaylistStateStore,
    private val bootstrap: LocalPlaylistBootstrap,
    private val publication: LocalPlaylistPublication
) {
    fun containsExplicitReference(reference: String): Boolean? {
        if (!state.initializationReadyFlow.value) return null
        if (!LocalSongSupport.isLocalMediaUri(reference)) return false
        val playlists = state.playlists.value
        val localFiles = LocalFilesPlaylist.firstOrNull(playlists)
        if (localFiles?.songs?.any { song ->
                preferredLocalMediaReference(song.localFilePath, song.mediaUri) == reference
            } == true
        ) {
            return true
        }
        return playlists.any { playlist ->
            playlist.songs.any { song -> song.validExplicitLocalSourceReference() == reference }
        }
    }

    suspend fun refreshMediaStoreReferences(scannedByPath: Map<String, SongItem>): Int {
        if (scannedByPath.isEmpty()) return 0
        return bootstrap.commitPlaylistMutation {
            val current = state.playlists.value
            val library = LocalFilesPlaylist.firstOrNull(current, context) ?: return@commitPlaylistMutation 0
            val updates = mediaStoreReferenceUpdates(library.songs, scannedByPath)
            if (updates.isEmpty()) return@commitPlaylistMutation 0
            val songs = library.songs.toMutableList()
            updates.forEach { (index, updated) -> songs[index] = updated }
            val playlists = current.map { if (it === library) library.copy(songs = songs) else it }
            publication.publishLocked(playlists, triggerSync = false)
            updates.size
        }
    }
}
