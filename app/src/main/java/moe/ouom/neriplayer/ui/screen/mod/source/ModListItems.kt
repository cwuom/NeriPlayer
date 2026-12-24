package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.server.ServerBrowseMessage
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowActions
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowState
import moe.ouom.neriplayer.ui.screen.tab.explore.ModAlbumRow
import moe.ouom.neriplayer.ui.screen.tab.explore.ModArtistRow
import moe.ouom.neriplayer.ui.screen.tab.explore.ModPlaylistRow
import moe.ouom.neriplayer.ui.screen.tab.explore.SearchLoadMoreErrorRow
import moe.ouom.neriplayer.ui.screen.tab.explore.SearchLoadingMoreRow
import moe.ouom.neriplayer.ui.screen.tab.explore.SongRow
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel

/** 四首一页的那种歌曲列表另外要用到的 */
internal class SongPageTools(val favorites: FavoriteSongLookup, val onFavorite: (SongItem) -> Unit, val onMessage: (String) -> Unit)

/** 列表里每首歌的状态与动作，由所在页面提供 */
internal class ModSongRows(
    val isFavorite: (SongItem) -> Boolean,
    val favoriteEnabled: Boolean,
    val offlineMode: Boolean,
    val pages: SongPageTools? = null,
    val actions: (song: SongItem, songs: List<SongItem>, index: Int) -> ExploreSongRowActions
)

/** 打开列表里的一项。歌单在 [playlistHere] 里开，返回时还在原来的位置；专辑和歌手各开一页 */
internal class ModOpener(
    private val playlistHere: ((ModPlaylist) -> Unit)?, private val open: (modId: String, ModPageTarget) -> Unit
) {
    fun playlist(playlist: ModPlaylist) =
        if (playlistHere != null) playlistHere(playlist) else open(playlist.modId, ModPageTarget(playlist = playlist.link()))

    fun album(album: ModAlbum) = open(album.modId, ModPageTarget(album = album.link()))

    fun artist(artist: ModArtist) = open(artist.modId, ModPageTarget(artist = artist.link()))

    fun section(modId: String, section: ModExploreSection) = open(modId, ModPageTarget(section = section.link()))

    /** 歌曲不是能打开的一页 */
    fun target(target: ModTarget) = when (target.kind) {
        ModTargetKind.Playlist -> playlist(target.toPlaylist())
        ModTargetKind.Album -> album(target.toAlbum())
        ModTargetKind.Artist -> artist(target.toArtist())
        ModTargetKind.Song -> Unit
    }
}

@Composable
internal fun rememberModOpener(mods: AppMods = AppContainer.mods): ModOpener {
    val here = LocalModPlaylistOpener.current
    return remember(here, mods) { ModOpener(here, mods::openPage) }
}

/** 收藏夹和贴进来的链接用它打开，不用管是哪一种 */
@Composable
internal fun rememberModTargetOpener(): (ModTarget) -> Unit {
    val here = LocalModPlaylistOpener.current
    return remember(here) { ModOpener(here) { modId, page -> AppContainer.mods.openPage(modId, page) }::target }
}

@Composable
internal fun rememberModBrowse(key: String, mods: AppMods = AppContainer.mods): ModBrowseViewModel =
    viewModel(key = key) { ModBrowseViewModel(mods.catalog, mods.lists, mods.editedPlaylists, mods.sources.collections) }

/** 详情页开着的时候模组也可能更新或者换账号。还没读出来时是 null */
@Composable
internal fun rememberModContentOwner(modId: String, mods: AppMods): String? {
    val installed by mods.manager.steadyMods.collectAsStateWithLifecycle()
    return installed?.firstOrNull { it.id == modId }?.contentOwner
}

/**
 * [key] 那一页是 [modId] 哪一次登录时打开的，系统恢复页面以后也还是那一次。[given] 是地址里写着的。
 * 没有登录时是 "null"，模组还没读出来时是空的
 */
@Composable
internal fun rememberSignIn(modId: String, key: String, given: String?, mods: AppMods = AppContainer.mods): String? {
    val now = signInOf(modId, mods) ?: return null
    return rememberSaveable(key) { given ?: now }
}

@Composable
private fun signInOf(modId: String, mods: AppMods): String? {
    val installed by mods.manager.steadyMods.collectAsStateWithLifecycle()
    return installed?.firstOrNull { it.id == modId }?.let { "${it.signIn}" }
}

/**
 * [key] 那一页打开以后换过账号的话，[opened] 里只有编号还算数：编号一样，在另一个账号里可能是另一个歌单，
 * 名字、封面和能不能改都要听新的回答。没有登录时看到的本来谁都能看，留着名字
 */
@Composable
internal fun rememberStillOpen(opened: ModPlaylist, key: String, mods: AppMods, seenBy: String? = null): ModPlaylist {
    val now = signInOf(opened.modId, mods) ?: return opened
    return when (rememberSignIn(opened.modId, key, seenBy, mods)) {
        now -> opened
        "null" -> opened.copy(editable = false)
        else -> ModPlaylist(opened.modId, opened.id, title = "", editable = false)
    }
}

/** [owner] 能看的内容。换了账号的那一帧还没轮到 [ModBrowseViewModel.show]，不能先画一下上一个账号的 */
@Composable
internal fun ModBrowseViewModel.shownTo(owner: String?): ModBrowseState {
    val now by state.collectAsStateWithLifecycle()
    return if (isStale(owner)) ModBrowseState(now.request, loading = true) else now
}

/** 探索页的一个分区：歌竖着排，其余是一排封面 */
internal fun LazyListScope.modSection(modId: String, index: Int, section: ModExploreSection, rows: ModSongRows, opener: ModOpener) {
    modSectionHeader(modId, index, section, opener)
    if (section.songs.isNotEmpty()) modSongs("$index", section.songs, rows)
    else if (!section.items.isEmpty) item(key = "covers:$index", contentType = "mod:covers") { ModCoverRow(section.items, rows.offlineMode, opener) }
}

internal fun LazyListScope.modSectionHeader(modId: String, index: Int, section: ModExploreSection, opener: ModOpener) {
    if (section.title.isNotBlank()) item(key = "section:$index", contentType = "mod:header") {
        val more = if (section.more) ({ opener.section(modId, section) }) else null
        ModSectionTitle(section.title, more, Modifier.padding(top = if (index == 0) 8.dp else 24.dp, bottom = 10.dp))
    }
}

/** [onMore] 不为空时整行都能点，打开这个分区完整的一页 */
@Composable
internal fun ModSectionTitle(title: String, onMore: (() -> Unit)?, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth()
        .then(if (onMore == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onMore))
        .padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (onMore != null) Text(
        stringResource(CoreCommonR.string.home_bili_music_view_all), Modifier.padding(start = 12.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1
    )
}

/** 四种内容各一行一个。模组可能给出重复的编号，键里带上位置才不会让整个列表崩溃 */
internal fun LazyListScope.modItems(items: ModItems, rows: ModSongRows, opener: ModOpener) {
    itemsIndexed(items.artists, { index, artist -> "artist:$index:${artist.id}" }, { _, _ -> "mod:artist" }) { _, artist ->
        ModArtistRow(artist, rows.offlineMode) { opener.artist(artist) }
    }
    itemsIndexed(items.albums, { index, album -> "album:$index:${album.id}" }, { _, _ -> "mod:album" }) { _, album ->
        ModAlbumRow(album, rows.offlineMode) { opener.album(album) }
    }
    modPlaylists("", items.playlists, rows.offlineMode, opener)
    modSongs("", items.songs, rows)
}

/** [group] 是这些歌单的组名，几组放在一个列表里时键不会重复 */
internal fun LazyListScope.modPlaylists(group: String, playlists: List<ModPlaylist>, offlineMode: Boolean, opener: ModOpener) = itemsIndexed(
    playlists, { index, playlist -> "playlist:$group:$index:${playlist.id}" }, { _, _ -> "mod:playlist" }
) { _, playlist -> ModPlaylistRow(playlist, offlineMode) { opener.playlist(playlist) } }

private fun LazyListScope.modSongs(prefix: String, songs: List<SongItem>, rows: ModSongRows) = itemsIndexed(
    songs, key = { index, song -> "$prefix:song:$index:${song.stableKey()}" }, contentType = { _, _ -> "mod:song" }
) { index, song ->
    SongRow(
        ExploreSongRowState(
            index = index + 1,
            song = song,
            isFavorite = rows.isFavorite(song),
            favoriteActionEnabled = rows.favoriteEnabled,
            offlineMode = rows.offlineMode,
            reserveCoverSlot = true
        ),
        rows.actions(song, songs, index)
    )
}

/** 列表末尾：没取到、还有下一页、正在取，或者什么也没有时的 [empty] */
internal fun LazyListScope.modFooter(state: ModBrowseState, vm: ModBrowseViewModel, empty: Int) {
    val error = state.error
    when {
        error != null -> item(key = "error") {
            SearchLoadMoreErrorRow(error.asString(), vm::retry)
        }
        state.hasMore -> item(key = "more:${state.page}") {
            LaunchedEffect(state.page) { vm.loadMore() }
            SearchLoadingMoreRow()
        }
        state.loading -> item(key = "loading") { SearchLoadingMoreRow() }
        !state.hasContent -> item(key = "empty") {
            Box(Modifier.padding(horizontal = 16.dp)) { ServerBrowseMessage(stringResource(empty)) }
        }
    }
}
