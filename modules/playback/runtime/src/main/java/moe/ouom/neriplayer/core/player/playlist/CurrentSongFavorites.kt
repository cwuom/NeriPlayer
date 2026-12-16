package moe.ouom.neriplayer.core.player.playlist

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.core.player.state.LocalPlaylistsMirror

internal class CurrentSongFavorites(
    private val engine: PlayerEngineHandles,
    private val session: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val localPlaylists: LocalPlaylistsMirror,
    private val localRepo: () -> LocalPlaylistRepository,
    private val port: CurrentSongFavoritesPort
) {
    private val favoriteMutationMutex = Mutex()

    private suspend fun updateCurrentFavorite(
        song: SongItem,
        add: Boolean,
        playlists: List<LocalPlaylist>
    ) {
        NPLogger.d(
            "NERI-PlayerManager",
            "updateCurrentFavorite(): action=${if (add) "add" else "remove"}, song=${song.name}/${song.id}, playlists=${playlists.size}, stack=[${port.debugStackHint()}]"
        )
        val updatedLists = PlayerFavoritesController.optimisticUpdateFavorites(
            playlists = playlists,
            add = add,
            song = song,
            application = engine.application,
            favoritePlaylistName = port.getLocalizedString(CoreCommonR.string.favorite_my_music)
        )
        localPlaylists.publishPlaylists(PlayerFavoritesController.deepCopyPlaylists(updatedLists))

        try {
            if (add) {
                localRepo().addToFavorites(song)
            } else {
                localRepo().removeFromFavorites(song)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val action = if (add) "addToFavorites" else "removeFromFavorites"
            NPLogger.e("NERI-PlayerManager", "$action failed: ${error.message}", error)
            localPlaylists.publishPlaylists(PlayerFavoritesController.deepCopyPlaylists(localRepo().playlists.value))
        }
    }

    private fun enqueueFavoriteMutation(
        song: SongItem,
        resolveAdd: (List<LocalPlaylist>) -> Boolean
    ) {
        session.ioScope.launch {
            favoriteMutationMutex.withLock {
                if (!localRepo().awaitInitialized()) {
                    NPLogger.w(
                        "NERI-PlayerManager",
                        "Favorite mutation skipped because local playlists failed to initialize"
                    )
                    return@withLock
                }
                val playlists = localRepo().playlists.value
                updateCurrentFavorite(
                    song = song,
                    add = resolveAdd(playlists),
                    playlists = playlists
                )
            }
        }
    }

    fun addCurrentToFavorites() {
        port.ensureInitialized()
        if (!engine.initialized) return
        val song = nowPlaying.currentSong.value ?: return
        enqueueFavoriteMutation(song) { true }
    }

    fun removeCurrentFromFavorites() {
        port.ensureInitialized()
        if (!engine.initialized) return
        val song = nowPlaying.currentSong.value ?: return
        enqueueFavoriteMutation(song) { false }
    }

    /** 把 [song] 设为指定收藏状态，重复调用结果不变。调用方已确定曲目，不再读取当前曲目。 */
    fun setFavorite(song: SongItem, favorite: Boolean) {
        port.ensureInitialized()
        if (!engine.initialized) return
        enqueueFavoriteMutation(song) { favorite }
    }

    fun toggleCurrentFavorite() {
        port.ensureInitialized()
        if (!engine.initialized) return
        val song = nowPlaying.currentSong.value ?: return
        enqueueFavoriteMutation(song) { playlists ->
            val currentlyFavorite = PlayerFavoritesController.isFavorite(
                playlists,
                song,
                engine.application
            )
            NPLogger.d(
                "NERI-PlayerManager",
                "toggleCurrentFavorite(): song=${song.name}/${song.id}, currentlyFavorite=$currentlyFavorite, stack=[${port.debugStackHint()}]"
            )
            !currentlyFavorite
        }
    }

    fun addCurrentToPlaylist(playlistId: Long) {
        port.ensureInitialized()
        if (!engine.initialized) return
        val song = nowPlaying.currentSong.value ?: return
        NPLogger.d(
            "NERI-PlayerManager",
            "addCurrentToPlaylist(): playlistId=$playlistId, song=${song.name}/${song.id}, stack=[${port.debugStackHint()}]"
        )
        session.ioScope.launch {
            try {
                localRepo().addSongToPlaylist(playlistId, song)
                NPLogger.d(
                    "NERI-PlayerManager",
                    "addCurrentToPlaylist(): completed, playlistId=$playlistId, song=${song.name}/${song.id}"
                )
            } catch (e: Exception) {
                NPLogger.e("NERI-PlayerManager", "addCurrentToPlaylist failed: ${e.message}", e)
            }
        }
    }
}

internal interface CurrentSongFavoritesPort {
    fun ensureInitialized()
    fun getLocalizedString(resId: Int): String
    fun debugStackHint(): String
}
