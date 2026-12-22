package moe.ouom.neriplayer.core.mod

import android.content.Context
import java.io.IOException
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.mod.broker.ModLibrary
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist

/** 用户的本地歌单。写入走平时那条路，历史记录里能看到，也能撤销 */
internal class PlaylistModLibrary(private val context: Context) : ModLibrary {
    private val repository get() = LocalPlaylistRepository.getInstance(context)

    private suspend fun loaded(): List<LocalPlaylist> {
        if (!repository.awaitInitialized()) throw IOException("the library could not be read")
        return repository.playlists.value
    }

    override fun rebuild(track: ListenTogetherTrack): SongItem = with(PlayerListenTogetherSongMapper) { track.toSongItem() }

    override suspend fun playlists(): List<ModLibraryPlaylist> = loaded().map {
        ModLibraryPlaylist(it.id, it.name, it.songs.size, FavoritesPlaylist.isSystemPlaylist(it, context))
    }

    override suspend fun songs(playlistId: Long): List<SongItem>? = loaded().firstOrNull { it.id == playlistId }?.songs

    override suspend fun isFavorite(song: SongItem): Boolean =
        loaded().firstOrNull { FavoritesPlaylist.isSystemPlaylist(it, context) }?.songs
            ?.any { FavoritesPlaylist.matchesSong(it, song) } == true

    override suspend fun setFavorite(song: SongItem, favorite: Boolean) {
        loaded()
        if (favorite) repository.addToFavorites(song) else repository.removeFromFavorites(song)
    }

    override suspend fun create(title: String, songs: List<SongItem>): Long {
        loaded()
        return repository.createPlaylistWithSongs(title, songs).id
    }

    override suspend fun add(playlistId: Long, songs: List<SongItem>): Int {
        requirePlaylist(playlistId)
        return repository.addSongsToPlaylistAndCount(playlistId, songs)
    }

    override suspend fun remove(playlistId: Long, songs: List<SongItem>) {
        requirePlaylist(playlistId)
        repository.removeSongsFromPlaylistByIdentity(playlistId, songs)
    }

    private suspend fun requirePlaylist(id: Long) {
        if (loaded().none { it.id == id }) throw IOException("there is no such playlist")
    }
}
