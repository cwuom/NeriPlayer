package moe.ouom.neriplayer.core.mod.data

import android.content.Context
import java.io.IOException
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist
import moe.ouom.neriplayer.mod.broker.data.ModLibraryEdits

/** 整个歌单的改动。和界面走同一个仓库，同步时其他设备也会跟着改 */
internal class LocalPlaylistEdits(
    private val context: Context, private val open: () -> LocalPlaylistRepository = { LocalPlaylistRepository.getInstance(context) }
) : ModLibraryEdits {
    private val repository get() = open()

    override suspend fun own(playlistId: Long): ModLibraryPlaylist {
        val playlist = find(playlistId)
        if (SystemLocalPlaylists.isSystemPlaylist(playlist, context)) {
            throw IOException("${playlist.name} belongs to the app and can neither be renamed nor deleted")
        }
        return ModLibraryPlaylist(playlist.id, playlist.name, playlist.songs.size, favorites = false)
    }

    override suspend fun rename(playlistId: Long, title: String): String {
        own(playlistId)
        repository.renamePlaylist(playlistId, title)
        return find(playlistId).name
    }

    override suspend fun reorder(playlistId: Long, songs: List<SongItem>) {
        val present = find(playlistId).songs.mapTo(HashSet()) { it.identity() }
        val order = songs.map { it.identity() }.distinct().filter(present::contains)
        if (order.isEmpty()) throw IOException("none of these songs are in the playlist")
        if (!repository.reorderSongs(playlistId, order)) throw IOException("the new order could not be saved")
    }

    override suspend fun delete(playlistId: Long) {
        own(playlistId)
        if (repository.deletePlaylistsWithResult(listOf(playlistId)).isEmpty()) throw IOException("the playlist could not be deleted")
    }

    private suspend fun find(id: Long): LocalPlaylist {
        if (!repository.awaitInitialized()) throw IOException("the library could not be read")
        return repository.playlists.value.firstOrNull { it.id == id } ?: throw IOException("there is no such playlist")
    }
}
