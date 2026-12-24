package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.LocalPlaylist
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist
import moe.ouom.neriplayer.mod.broker.data.ModLibraryEdits

/** 整个歌单的改动。和界面走同一条路，历史记录里能撤销，同步时其他设备也会跟着改 */
internal class HostPlaylistEdits(private val library: LibraryStore, private val songs: SongBridge) : ModLibraryEdits {
    override suspend fun own(playlistId: Long): ModLibraryPlaylist = forMods {
        val playlist = find(playlistId)
        if (playlist.isSystem) throw IOException("${playlist.name} belongs to the app and can neither be renamed nor deleted")
        ModLibraryPlaylist(playlist.id, playlist.name, playlist.songCount, favorites = false)
    }

    override suspend fun rename(playlistId: Long, title: String): String = forMods {
        own(playlistId)
        library.renamePlaylistFreely(playlistId, title)
    }

    override suspend fun reorder(playlistId: Long, songs: List<SongItem>) = forMods {
        if (find(playlistId).isLocalFiles) throw IOException("the list of local files follows the files on this device")
        val present = library.playlistSongs(playlistId).mapTo(HashSet()) { it.key }
        val order = this.songs.songs(songs).map { it.key }.distinct().filter(present::contains)
        if (order.isEmpty()) throw IOException("none of these songs are in the playlist")
        library.reorderPlaylist(playlistId, order)
    }

    override suspend fun delete(playlistId: Long) = forMods {
        own(playlistId)
        library.deletePlaylists(listOf(playlistId))
    }

    private suspend fun find(id: Long): LocalPlaylist = library.playlists().firstOrNull { it.id == id } ?: throw IOException("there is no such playlist")
}
