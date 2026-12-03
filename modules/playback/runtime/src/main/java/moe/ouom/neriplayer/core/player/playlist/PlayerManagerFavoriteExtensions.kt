package moe.ouom.neriplayer.core.player.playlist

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger

private val favoriteMutationMutex = Mutex()

private suspend fun PlayerManager.updateCurrentFavorite(
    song: SongItem,
    add: Boolean,
    playlists: List<LocalPlaylist>
) {
    NPLogger.d(
        "NERI-PlayerManager",
        "updateCurrentFavorite(): action=${if (add) "add" else "remove"}, song=${song.name}/${song.id}, playlists=${playlists.size}, stack=[${debugStackHint()}]"
    )
    val updatedLists = PlayerFavoritesController.optimisticUpdateFavorites(
        playlists = playlists,
        add = add,
        song = song,
        application = application,
        favoritePlaylistName = getLocalizedString(CoreCommonR.string.favorite_my_music)
    )
    localPlaylists.publishPlaylists(PlayerFavoritesController.deepCopyPlaylists(updatedLists))

    try {
        if (add) {
            localRepo.addToFavorites(song)
        } else {
            localRepo.removeFromFavorites(song)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        val action = if (add) "addToFavorites" else "removeFromFavorites"
        NPLogger.e("NERI-PlayerManager", "$action failed: ${error.message}", error)
        localPlaylists.publishPlaylists(PlayerFavoritesController.deepCopyPlaylists(localRepo.playlists.value))
    }
}

private fun PlayerManager.enqueueFavoriteMutation(
    song: SongItem,
    resolveAdd: (List<LocalPlaylist>) -> Boolean
) {
    ioScope.launch {
        favoriteMutationMutex.withLock {
            if (!localRepo.awaitInitialized()) {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "Favorite mutation skipped because local playlists failed to initialize"
                )
                return@withLock
            }
            val playlists = localRepo.playlists.value
            updateCurrentFavorite(
                song = song,
                add = resolveAdd(playlists),
                playlists = playlists
            )
        }
    }
}

internal fun PlayerManager.addCurrentToFavoritesImpl() {
    ensureInitialized()
    if (!initialized) return
    val song = currentSongFlow.value ?: return
    enqueueFavoriteMutation(song) { true }
}

internal fun PlayerManager.removeCurrentFromFavoritesImpl() {
    ensureInitialized()
    if (!initialized) return
    val song = currentSongFlow.value ?: return
    enqueueFavoriteMutation(song) { false }
}

internal fun PlayerManager.toggleCurrentFavoriteImpl() {
    ensureInitialized()
    if (!initialized) return
    val song = currentSongFlow.value ?: return
    enqueueFavoriteMutation(song) { playlists ->
        val currentlyFavorite = PlayerFavoritesController.isFavorite(
            playlists,
            song,
            application
        )
        NPLogger.d(
            "NERI-PlayerManager",
            "toggleCurrentFavorite(): song=${song.name}/${song.id}, currentlyFavorite=$currentlyFavorite, stack=[${debugStackHint()}]"
        )
        !currentlyFavorite
    }
}

internal fun PlayerManager.addCurrentToPlaylistImpl(playlistId: Long) {
    ensureInitialized()
    if (!initialized) return
    val song = currentSongFlow.value ?: return
    NPLogger.d(
        "NERI-PlayerManager",
        "addCurrentToPlaylist(): playlistId=$playlistId, song=${song.name}/${song.id}, stack=[${debugStackHint()}]"
    )
    ioScope.launch {
        try {
            localRepo.addSongToPlaylist(playlistId, song)
            NPLogger.d(
                "NERI-PlayerManager",
                "addCurrentToPlaylist(): completed, playlistId=$playlistId, song=${song.name}/${song.id}"
            )
        } catch (e: Exception) {
            NPLogger.e("NERI-PlayerManager", "addCurrentToPlaylist failed: ${e.message}", e)
        }
    }
}
