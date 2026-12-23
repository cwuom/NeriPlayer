package moe.ouom.neriplayer.core.mod.source

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.core.crash.isStorageFailure
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.mod.source.ModFavorites

/** 「我喜欢的音乐」。没有音源要同步时不会走到这里，也就不会去读歌单 */
internal class AppFavorites(private val context: Context) : ModFavorites {
    private val repository get() = LocalPlaylistRepository.getInstance(context)

    override val changes: Flow<Any?> = flow {
        if (repository.awaitInitialized()) emitAll(repository.playlists.map(::favoritesIn).distinctUntilChanged { old, new -> old === new })
    }

    override suspend fun current(): List<SongItem>? = if (repository.awaitInitialized()) favoritesIn(repository.playlists.value) else null

    override suspend fun add(songs: List<SongItem>) = asIoFailure { songs.forEach { repository.addToFavorites(it) } }

    override suspend fun remove(songs: List<SongItem>) = asIoFailure { songs.forEach { repository.removeFromFavorites(it) } }

    private fun favoritesIn(playlists: List<LocalPlaylist>): List<SongItem>? =
        playlists.firstOrNull { FavoritesPlaylist.isSystemPlaylist(it, context) }?.songs
}

/** 数据库存不下时抛的不是 IOException，换成它，同步才知道这次没成，以后再试 */
internal suspend fun asIoFailure(write: suspend () -> Unit) = try {
    write()
} catch (error: Exception) {
    throw if (error.isStorageFailure()) IOException(error.message, error) else error
}
