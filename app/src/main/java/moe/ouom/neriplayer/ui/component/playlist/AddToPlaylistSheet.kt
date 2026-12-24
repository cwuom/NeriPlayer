package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import moe.ouom.neriplayer.core.mod.ModPlaylistKeeper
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
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods

/** 把正在播放的歌加进某个本机歌单，或者模组音源的歌单。「本地文件」由扫描结果生成，不能手动加歌，不列出来。 */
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
        AddToPlaylistContent(song, playlists, onDismissRequest, onPlaylistClick)
    }
}

@Composable
internal fun AddToPlaylistContent(
    song: SongItem?,
    playlists: List<LocalPlaylist>,
    onDone: () -> Unit = {},
    onPlaylistClick: (LocalPlaylist) -> Unit
) {
    val context = LocalContext.current
    val choices = remember(playlists, context) {
        playlists.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, context) }
    }
    val containing = rememberPlaylistsContaining(song, choices)
    val owner = LocalSongMenuMods.current
    val sources = if (song == null) emptyList() else rememberModPlaylistSources(owner)
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    val source = sources.firstOrNull { it.id == group }
    val remote = if (owner == null || source == null) null else rememberModPlaylistChoices(owner, source.id)
    val listState = remember(source?.id) { LazyListState() }
    Column(Modifier.heightIn(max = rememberSheetContentMaxHeight())) {
        SheetHeader(
            title = stringResource(CoreCommonR.string.playlist_add_to),
            subtitle = song?.let { listOf(it.displayName(), it.displayArtist()).filter(String::isNotBlank).joinToString(" · ") }
        )
        if (sources.isNotEmpty()) PlaylistGroupTabs(sources, source) { group = it?.id }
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
            if (remote != null && owner != null && source != null && song != null) {
                fun edit(change: suspend ModPlaylistKeeper.() -> String?) {
                    onDone()
                    owner.editPlaylists(source.id, change)
                }
                modPlaylistChoices(
                    remote, canCreate = owner.playlists.edits.canCreate(source),
                    onCreate = { edit { addToNew(source.id, listOf(song)) } }
                ) { playlist -> edit { add(playlist, listOf(song)) } }
            } else items(choices, key = { it.id }, contentType = { "playlist" }) { playlist ->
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
