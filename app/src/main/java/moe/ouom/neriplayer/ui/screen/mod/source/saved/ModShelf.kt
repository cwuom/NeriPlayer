package moe.ouom.neriplayer.ui.screen.mod.source.saved

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import moe.ouom.neriplayer.ui.screen.tab.explore.ModAlbumRow
import moe.ouom.neriplayer.ui.screen.tab.explore.ModArtistRow
import moe.ouom.neriplayer.ui.screen.tab.explore.ModPlaylistRow
import moe.ouom.neriplayer.ui.screen.tab.library.LibrarySecondaryTabs
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest

/** 媒体库里一个音源的那一页在看哪一类。平台给得出哪几类就有哪几类 */
internal class ModShelf(selected: MutableState<ModTargetKind>) {
    private var selected by selected

    /** 选过的这个音源没有时看第一类 */
    fun kindOf(source: ModSourceEntry): ModTargetKind {
        val kinds = kindsOf(source)
        return selected.takeIf { it in kinds } ?: kinds.firstOrNull() ?: ModTargetKind.Playlist
    }

    /** 只能漫游的音源没有可列的，返回空 */
    fun requestOf(source: ModSourceEntry): ModBrowseRequest? = if (kindsOf(source).isEmpty()) null else requestFor(source, kindOf(source))

    fun select(kind: ModTargetKind) {
        selected = kind
    }

    companion object {
        fun kindsOf(source: ModSourceEntry): List<ModTargetKind> = listOfNotNull(
            ModTargetKind.Playlist.takeIf { source.supports("playlists") }, ModTargetKind.Album.takeIf { source.supports("savedAlbums") },
            ModTargetKind.Artist.takeIf { source.supports("savedArtists") }
        )

        /** 一打开就看到的那一类。漫游的入口放在它上面，没有歌单、甚至什么都列不出来的音源也要有 */
        fun firstOf(source: ModSourceEntry): ModBrowseRequest? = kindsOf(source).firstOrNull()?.let { requestFor(source, it) }

        private fun requestFor(source: ModSourceEntry, kind: ModTargetKind): ModBrowseRequest =
            if (kind == ModTargetKind.Playlist) ModBrowseRequest.Playlists(source.id) else ModBrowseRequest.Saved(source.id, kind)
    }
}

@Composable
internal fun rememberModShelf(): ModShelf {
    val selected = rememberSaveable { mutableStateOf(ModTargetKind.Playlist) }
    return remember(selected) { ModShelf(selected) }
}

/** 只有一类时不多出一行标签 */
@Composable
internal fun ModShelfTabs(source: ModSourceEntry, shelf: ModShelf) {
    val kinds = remember(source) { ModShelf.kindsOf(source) }
    if (kinds.size < 2) return
    // 别的页把标签放在列表里，两边已经有 8，这里没有，自己补上
    LibrarySecondaryTabs(
        kinds.map { stringResource(shelfLabel(it)) }, kinds.indexOf(shelf.kindOf(source)), { shelf.select(kinds[it]) }, Modifier.padding(horizontal = 8.dp)
    )
}

private fun shelfLabel(kind: ModTargetKind): Int = when (kind) {
    ModTargetKind.Album -> CoreCommonR.string.library_netease_tab_albums
    ModTargetKind.Artist -> CoreCommonR.string.library_favorite_tab_artists
    else -> CoreCommonR.string.library_netease_tab_playlists
}

/** 模组给歌单分了组时，每组上面写组名。没有组的排在最前面 */
internal fun playlistGroups(playlists: List<ModPlaylist>): List<Pair<String, List<ModPlaylist>>> =
    playlists.groupBy(ModPlaylist::group).toList().sortedBy { (group, _) -> group.isNotEmpty() }

/** 组名后面写这一组有几个歌单 */
internal fun LazyListScope.modGroupTitle(group: String, count: Int, first: Boolean) {
    if (group.isNotEmpty()) item(key = "group:$group", contentType = "mod:header") {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = if (first) 12.dp else 24.dp, bottom = 4.dp).semantics(mergeDescendants = true) { heading() },
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically
        ) {
            Text(
                group, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text("$count", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal fun LazyListScope.modTargets(targets: List<ModTarget>, offlineMode: Boolean, onOpen: (ModTarget) -> Unit) = itemsIndexed(
    targets, key = { index, target -> "target:$index:${target.id}" }, contentType = { _, target -> "mod:${target.kind.id}" }
) { _, target ->
    ModTargetRow(target, offlineMode) { onOpen(target) }
}

/** 一个歌单、一张专辑或者一位歌手，和搜索结果里的一样 */
@Composable
internal fun ModTargetRow(target: ModTarget, offlineMode: Boolean, onClick: () -> Unit) = when (target.kind) {
    ModTargetKind.Artist -> ModArtistRow(target.toArtist(), offlineMode, onClick)
    ModTargetKind.Album -> ModAlbumRow(target.toAlbum(), offlineMode, onClick)
    else -> ModPlaylistRow(target.toPlaylist(), offlineMode, onClick)
}
