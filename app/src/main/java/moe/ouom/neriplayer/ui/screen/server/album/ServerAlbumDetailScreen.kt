package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.viewmodel.server.ServerAlbumDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.server.isSameCollection

@Composable
fun ServerAlbumDetailScreen(
    album: ServerAlbum,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean = false,
    vm: ServerAlbumDetailViewModel = viewModel()
) {
    LaunchedEffect(album) { vm.start(album) }
    val state by vm.state.collectAsStateWithLifecycle()
    val songs = state.takeIf { it.album?.isSameCollection(album) == true }?.songs.orEmpty()
    RemoteSongCollectionScreen(
        RemoteSongCollection(
            key = serverAlbumDetailKey(album),
            title = album.name,
            subtitle = album.artist,
            coverUrl = album.coverUrl,
            songs = songs,
            loading = state.loading,
            error = state.error?.let { stringResource(it) },
            onRetry = vm::retry,
            subject = album.modSubject(),
            serverAlbum = album
        ),
        onBack, onSongClick, offlineMode
    )
}

internal fun serverAlbumDetailKey(album: ServerAlbum): String =
    "server-${if (album.playlist) "playlist" else "album"}:${album.profileId.length}:${album.profileId}${album.id}"
