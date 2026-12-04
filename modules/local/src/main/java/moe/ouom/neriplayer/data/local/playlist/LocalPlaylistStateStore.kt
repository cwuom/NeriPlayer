package moe.ouom.neriplayer.data.local.playlist

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal class LocalPlaylistStateStore {
    private val mutablePlaylists = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    private val mutablePlaylistCount = MutableStateFlow(0)
    private val mutableSyncMutationPending = MutableStateFlow(false)
    private val mutableInitializationReady = MutableStateFlow(false)

    val playlists = mutablePlaylists.asStateFlow()
    val playlistCount = mutablePlaylistCount.asStateFlow()
    val syncMutationPending = mutableSyncMutationPending.asStateFlow()
    val initializationReadyFlow = mutableInitializationReady.asStateFlow()

    fun publishPlaylists(playlists: List<LocalPlaylist>) {
        mutablePlaylists.value = playlists
        mutablePlaylistCount.value = playlists.size
    }

    fun setSyncMutationPending(pending: Boolean) {
        mutableSyncMutationPending.value = pending
    }

    fun setInitializationReady(ready: Boolean) {
        mutableInitializationReady.value = ready
    }
}
