package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard

/** 把正在播放的歌加进某个本地歌单。「本地文件」由扫描结果生成，不能手动加歌，不列出来。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToPlaylistSheet(
    song: SongItem?,
    playlists: List<LocalPlaylist>,
    onDismissRequest: () -> Unit,
    onPlaylistClick: (LocalPlaylist) -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
) {
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        sheetGesturesEnabled = false,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        AddToPlaylistContent(song, playlists, onPlaylistClick)
    }
}

@Composable
internal fun AddToPlaylistContent(
    song: SongItem?,
    playlists: List<LocalPlaylist>,
    onPlaylistClick: (LocalPlaylist) -> Unit
) {
    val context = LocalContext.current
    val choices = remember(playlists, context) {
        playlists.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, context) }
    }
    val containing = rememberPlaylistsContaining(song, choices)
    val listState = rememberLazyListState()
    Column(Modifier.heightIn(max = rememberSheetContentMaxHeight())) {
        SheetHeader(
            title = stringResource(CoreCommonR.string.playlist_add_to),
            subtitle = song?.let { listOf(it.displayName(), it.displayArtist()).filter(String::isNotBlank).joinToString(" · ") }
        )
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f, fill = false)
                .sheetEdgeFade(
                    color = MaterialTheme.colorScheme.surface,
                    hiddenAbove = { if (listState.canScrollBackward) Int.MAX_VALUE else 0 },
                    hiddenBelow = { if (listState.canScrollForward) Int.MAX_VALUE else 0 }
                )
                .bottomSheetScrollGuard(),
            contentPadding = PaddingValues(bottom = 12.dp)
        ) {
            items(choices, key = { it.id }, contentType = { "playlist" }) { playlist ->
                PlaylistChoiceRow(
                    name = localPlaylistDisplayName(playlist),
                    summary = playlistSongCount(playlist.songs.size),
                    modifier = Modifier.clickable(role = Role.Button) { onPlaylistClick(playlist) },
                    trailing = { if (playlist.id in containing) AlreadyAddedMark() }
                ) { LocalPlaylistChoiceCover(playlist) }
            }
        }
    }
}

@Composable
internal fun playlistSongCount(count: Int): String =
    pluralStringResource(AppR.plurals.nowplaying_song_count_format, count, count)

@Composable
private fun AlreadyAddedMark() {
    Icon(
        Icons.Rounded.Check,
        contentDescription = stringResource(CoreCommonR.string.playlist_song_already_added),
        modifier = Modifier.size(22.dp),
        tint = MaterialTheme.colorScheme.primary
    )
}

/** 逐首比对放在后台，歌单很大时面板也能马上打开。 */
@Composable
private fun rememberPlaylistsContaining(song: SongItem?, playlists: List<LocalPlaylist>): Set<Long> {
    var containing by remember(song) { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(song, playlists) {
        containing = withContext(Dispatchers.Default) { playlistsContaining(song, playlists) }
    }
    return containing
}

internal fun playlistsContaining(song: SongItem?, playlists: List<LocalPlaylist>): Set<Long> {
    if (song == null) return emptySet()
    return playlists.filter { playlist -> playlist.songs.toList().any(song::sameIdentityAs) }.mapTo(HashSet()) { it.id }
}
