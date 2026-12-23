package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.mod.list.ShownPlaylist
import moe.ouom.neriplayer.ui.screen.server.album.RemoteSongCollection
import moe.ouom.neriplayer.ui.screen.server.album.RemoteSongCollectionScreen
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel

@Composable
internal fun ModPlaylistDetailScreen(
    playlist: ModPlaylist,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean
) {
    val key = modPlaylistDetailKey(playlist)
    val vm: ModBrowseViewModel = viewModel(key = key)
    LaunchedEffect(playlist) { vm.show(ModBrowseRequest.Songs(playlist)) }
    val state by vm.state.collectAsStateWithLifecycle()
    RemoteSongCollectionScreen(
        RemoteSongCollection(
            key = key,
            title = playlist.title,
            subtitle = playlist.description,
            coverUrl = playlist.coverUrl,
            songs = state.songs,
            loading = state.loading,
            error = state.error?.asString(),
            onRetry = vm::retry,
            onLoadMore = if (state.hasMore) vm::loadMore else null,
            onRefresh = vm::refresh,
            shown = ShownPlaylist(playlist.modId, playlist.id, playlist.title)
        ),
        onBack, onSongClick, offlineMode
    )
}

internal fun modPlaylistDetailKey(playlist: ModPlaylist): String = "mod-playlist:${playlist.modId}:${playlist.id}"
