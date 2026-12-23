package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.mod.list.ShownPlaylist
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.screen.mod.source.saved.ModSaveButton
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistHeroMeta
import moe.ouom.neriplayer.ui.screen.server.album.RemoteCollectionAbout
import moe.ouom.neriplayer.ui.screen.server.album.RemoteSongCollection
import moe.ouom.neriplayer.ui.screen.server.album.RemoteSongCollectionScreen
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.util.format.formatPlayCount

/** 专辑里的歌，和歌单用同一套详情页 */
@Composable
internal fun ModAlbumDetailScreen(
    album: ModAlbum, onBack: () -> Unit, onSongClick: (List<SongItem>, Int) -> Unit, offlineMode: Boolean, mods: AppMods = AppContainer.mods
) {
    val key = "mod-album:${album.modId}:${album.id}"
    val vm: ModBrowseViewModel = viewModel(key = key)
    val owner = rememberModContentOwner(album.modId, mods)
    LaunchedEffect(album, owner) { vm.show(ModBrowseRequest.Album(album), owner) }
    val state by vm.state.collectAsStateWithLifecycle()
    val shown = state.album ?: album
    val target = remember(shown) { ModTarget.of(shown) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    RemoteSongCollectionScreen(
        RemoteSongCollection(
            key = key,
            title = shown.title,
            subtitle = "",
            coverUrl = shown.coverUrl,
            songs = state.songs,
            loading = state.loading,
            error = state.error?.asString(),
            onRetry = vm::retry,
            onLoadMore = if (state.hasMore) vm::loadMore else null,
            onRefresh = vm::refresh,
            shown = ShownPlaylist(album.modId, "album:${album.id}", shown.title),
            about = remember(shown) { RemoteCollectionAbout(modAlbumMeta(shown), shown.description, shown.songCount) },
            actions = { ModSaveButton(target) },
            menu = { close -> if (mods.sources.links.canLink(target)) ModShareItem(close) { shareModTarget(context, scope, mods, target) } },
            subject = shown.modSubject()
        ),
        onBack, onSongClick, offlineMode
    )
}

/** 歌单页头部的几项。脚本没写的不显示 */
@Composable
internal fun modPlaylistAbout(playlist: ModPlaylist): RemoteCollectionAbout {
    val context = LocalContext.current
    val plays = playlist.playCount?.let { formatPlayCount(context, it) }
    val spoken = plays?.let { stringResource(CoreCommonR.string.playlist_meta_play_count, it) }
    return remember(playlist, plays, spoken) {
        val meta = listOfNotNull(
            playlist.creator.ifBlank { null }?.let { PlaylistHeroMeta(it, Icons.Rounded.Person) },
            plays?.let { PlaylistHeroMeta(it, Icons.Rounded.Headphones, spoken) }
        )
        RemoteCollectionAbout(meta, playlist.description, playlist.songCount)
    }
}

internal fun modAlbumMeta(album: ModAlbum): List<PlaylistHeroMeta> = listOfNotNull(
    album.artist.ifBlank { null }?.let { PlaylistHeroMeta(it, Icons.Rounded.Person) },
    album.date.ifBlank { null }?.let { PlaylistHeroMeta(it, Icons.Rounded.CalendarToday) }
) + album.badges.map { PlaylistHeroMeta(it.text) }
