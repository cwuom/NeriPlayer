package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.ui.component.common.ReorderableTabSlot
import moe.ouom.neriplayer.ui.component.common.rememberTabReorderState
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.account.ModAccountRow
import moe.ouom.neriplayer.ui.screen.mod.account.ModLoginDialog
import moe.ouom.neriplayer.ui.screen.mod.page.ModPagePane
import moe.ouom.neriplayer.ui.screen.mod.page.PageActions
import moe.ouom.neriplayer.ui.screen.mod.page.rememberModPage
import moe.ouom.neriplayer.ui.screen.mod.source.saved.ModShelf
import moe.ouom.neriplayer.ui.screen.mod.source.saved.ModShelfTabs
import moe.ouom.neriplayer.ui.screen.mod.source.saved.modGroupTitle
import moe.ouom.neriplayer.ui.screen.mod.source.saved.modTargets
import moe.ouom.neriplayer.ui.screen.mod.source.saved.playlistGroups
import moe.ouom.neriplayer.ui.screen.mod.source.saved.rememberModShelf
import moe.ouom.neriplayer.ui.screen.server.ServerBrowseMessage
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSearchContentMaxWidth
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowActions
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowState
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreTagChip
import moe.ouom.neriplayer.ui.screen.tab.explore.ModPlaylistRow
import moe.ouom.neriplayer.ui.screen.tab.explore.SearchLoadMoreErrorRow
import moe.ouom.neriplayer.ui.screen.tab.explore.SearchLoadingMoreRow
import moe.ouom.neriplayer.ui.screen.tab.explore.SongRow
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreCenteredMaxWidth
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel

private val ModHeaderPadding = 16.dp

/** 列表里每首歌的状态与动作，由所在页面提供 */
internal class ModSongRows(
    val isFavorite: (SongItem) -> Boolean,
    val favoriteEnabled: Boolean,
    val offlineMode: Boolean,
    val actions: (song: SongItem, songs: List<SongItem>, index: Int) -> ExploreSongRowActions
)

/** 探索页的模组标签：没有关键词时显示模组的推荐分区，输入后变成搜索结果 */
@Composable
internal fun ModExploreTab(
    query: String,
    active: Boolean,
    listState: LazyListState,
    rows: ModSongRows,
    headerPadding: Dp,
    vm: ModBrowseViewModel = viewModel(key = "mod-explore")
) {
    val sources = rememberOrderedModSources(*ModExploreMethods) ?: return
    val look = ModPaneLook(headerPadding, library = false, Modifier.exploreCenteredMaxWidth(ExploreSearchContentMaxWidth), active)
    ModSourcePane(sources, listState, rows, vm, look) { source ->
        when {
            !active -> vm.state.value.request
            query.isNotBlank() && source.supports("search") -> ModBrowseRequest.Search(source.id, query.trim())
            source.supports("explore") -> ModBrowseRequest.Explore(source.id)
            else -> null
        }
    }
}

/** 媒体库的模组标签：账号里的歌单 */
@Composable
internal fun ModLibraryTab(
    listState: LazyListState,
    offlineMode: Boolean,
    vm: ModBrowseViewModel = viewModel(key = "mod-library")
) {
    val sources = rememberOrderedModSources(MOD_LIBRARY_METHOD) ?: return
    val rows = ModSongRows({ false }, false, offlineMode) { _, _, _ -> error("library tab only lists playlists") }
    val shelf = rememberModShelf()
    ModSourcePane(sources, listState, rows, vm, ModPaneLook(ModHeaderPadding, library = true, shelf = shelf), shelf::requestOf)
}

/** [library] 是媒体库那一页，能新建歌单，没登录时也提醒。[active] 为 false 时左右滑动才露出一部分 */
private class ModPaneLook(
    val headerPadding: Dp, val library: Boolean, val modifier: Modifier = Modifier, val active: Boolean = true, val shelf: ModShelf? = null
)

@Composable
private fun ModSourcePane(
    sources: List<ModSourceEntry>,
    listState: LazyListState,
    rows: ModSongRows,
    vm: ModBrowseViewModel,
    look: ModPaneLook,
    request: (ModSourceEntry) -> ModBrowseRequest?
) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = sources.firstOrNull { it.id == selectedId } ?: sources.firstOrNull() ?: return
    val page = selected.page?.let { rememberModPage(it, look.active) }
    var shownId by rememberSaveable { mutableStateOf(selected.id) }
    LaunchedEffect(selected.id) {
        // 几个来源共用一个滚动位置，换了来源就从头看起
        if (shownId != selected.id) listState.scrollToItem(0)
        shownId = selected.id
    }
    Column(look.modifier.fillMaxSize()) {
        ModSourceHeader(sources, selected, look, page, onSelect = { selectedId = it.id }, onRefresh = page?.let { it::refresh } ?: vm::refresh)
        if (page != null) ModPagePane(page, listState, rows.offlineMode, Modifier.weight(1f), refreshing = page.pulling)
        else ModSourceContent(selected, listState, rows, vm, look, request)
    }
}

/** 音源的推荐、歌单和搜索结果 */
@Composable
private fun ColumnScope.ModSourceContent(
    selected: ModSourceEntry,
    listState: LazyListState,
    rows: ModSongRows,
    vm: ModBrowseViewModel,
    look: ModPaneLook,
    request: (ModSourceEntry) -> ModBrowseRequest?
) {
    val wanted = request(selected)
    LaunchedEffect(wanted) {
        val changed = vm.state.value.request != null && vm.state.value.request != wanted
        vm.show(wanted)
        if (changed) listState.scrollToItem(0)
    }
    var shownAccount by rememberSaveable(selected.id) { mutableStateOf(selected.account) }
    var wasExpired by rememberSaveable(selected.id) { mutableStateOf(false) }
    LaunchedEffect(selected.id, selected.account, selected.login) {
        // 登录或退出后，原来的歌单和推荐都不再属于这个账号。重新登录好了，刚才没取到的也再取一次
        val expired = selected.login == ModSourceLogin.Expired
        if (shownAccount != selected.account || wasExpired && !expired) vm.refresh()
        shownAccount = selected.account
        wasExpired = expired
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val openPlaylist = LocalModPlaylistOpener.current
    val openTarget = rememberModTargetOpener()
    ModSourceLoginNotice(selected, look.library)
    look.shelf?.let { ModShelfTabs(selected, it) }
    ModRefreshLine(state.loading && state.hasContent && !state.hasMore)
    LazyColumn(
        state = listState,
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(top = 4.dp, bottom = LocalMiniPlayerHeight.current + 24.dp)
    ) {
        state.sections.forEachIndexed { index, section -> modSection(index, section, rows, openPlaylist) }
        if (wanted is ModBrowseRequest.Playlists && state.request == wanted) item(key = "radio", contentType = "mod:radio") {
            ModRadioRow(AppContainer.mods, selected.id, rows.offlineMode)
        }
        playlistGroups(state.playlists).forEachIndexed { index, (group, playlists) ->
            modGroupTitle(group, first = index == 0)
            modPlaylists(group, playlists, rows.offlineMode, openPlaylist)
        }
        modTargets(state.targets, rows.offlineMode, openTarget)
        modSongs("", state.songs, rows)
        modFooter(state, wanted, vm)
    }
}

/** 固定占位，刷新时列表不会被顶下去 */
@Composable
internal fun ModRefreshLine(refreshing: Boolean) = Box(Modifier.fillMaxWidth().height(4.dp).padding(horizontal = 16.dp)) {
    if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun ModSourceHeader(
    sources: List<ModSourceEntry>,
    selected: ModSourceEntry,
    look: ModPaneLook,
    page: ModPageViewModel?,
    onSelect: (ModSourceEntry) -> Unit,
    onRefresh: () -> Unit
) = Row(
    Modifier.padding(start = look.headerPadding, end = look.headerPadding - 12.dp), verticalAlignment = Alignment.CenterVertically
) {
    if (sources.size > 1) ModSourceChips(sources, selected, onSelect, Modifier.weight(1f))
    else Text(
        selected.account ?: selected.name,
        Modifier.weight(1f),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
    if (look.library && selected.supports("create") && selected.login == ModSourceLogin.NotNeeded) HapticIconButton(onClick = {
        AppContainer.mods.editPlaylists(selected.id) { create(selected.id) }
    }) {
        Icon(
            Icons.Outlined.Add, stringResource(CoreCommonR.string.playlist_create),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (page != null) PageActions(page, shown = 2)
    HapticIconButton(onClick = onRefresh) {
        Icon(
            Icons.Outlined.Refresh, stringResource(CoreCommonR.string.server_refresh),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 登录过期了在哪一页都提醒，还没登录的只在媒体库提醒 */
@Composable
private fun ModSourceLoginNotice(source: ModSourceEntry, library: Boolean) {
    if (source.login == ModSourceLogin.NotNeeded || source.login == ModSourceLogin.Missing && !library) return
    val mod = AppContainer.mods.manager.find(source.id) ?: return
    var signingIn by rememberSaveable(source.id) { mutableStateOf(false) }
    ModAccountRow(mod, { ModAvatar(mod.id, source.name, 40.dp) }, onLogin = { signingIn = true })
    if (signingIn) ModLoginDialog(mod) { signingIn = false }
}

@Composable
private fun ModSourceChips(
    sources: List<ModSourceEntry>, selected: ModSourceEntry, onSelect: (ModSourceEntry) -> Unit, modifier: Modifier
) {
    val translucent = LocalHasCustomBackground.current
    val byId = sources.associateBy { it.id }
    val reorder = rememberTabReorderState(
        source = sources.map { it.id },
        moveEarlierLabel = stringResource(CoreCommonR.string.library_tab_move_earlier),
        moveLaterLabel = stringResource(CoreCommonR.string.library_tab_move_later),
        onSettle = { order ->
            // 没点过标签时显示的是第一个来源，排序后第一个换了人，正在看的内容不该跟着换
            onSelect(selected)
            saveModSourceOrder(order.filterIsInstance<String>())
        }
    )
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        reorder.order.mapNotNull(byId::get).forEach { source ->
            key(source.id) {
                ReorderableTabSlot(state = reorder, key = source.id, liftPillInset = 8.dp) { accessibility ->
                    Box(accessibility) {
                        ExploreTagChip(
                            label = source.name,
                            selected = source == selected,
                            onClick = { onSelect(source) },
                            selectedAlpha = if (translucent) 0.86f else 1f,
                            unselectedAlpha = if (translucent) 0.74f else 1f,
                            borderAlpha = if (translucent) 0.58f else 1f
                        )
                    }
                }
            }
        }
    }
}

private fun LazyListScope.modSection(
    index: Int, section: ModExploreSection, rows: ModSongRows, onOpen: (ModPlaylist) -> Unit
) {
    if (section.title.isNotBlank()) item(key = "section:$index", contentType = "mod:header") {
        Text(
            section.title,
            Modifier.padding(start = 16.dp, end = 16.dp, top = if (index == 0) 8.dp else 24.dp, bottom = 10.dp),
            style = MaterialTheme.typography.titleLarge
        )
    }
    if (section.playlists.isNotEmpty()) item(key = "covers:$index", contentType = "mod:covers") {
        ModCoverRow(section.playlists, rows.offlineMode, onOpen)
    }
    modSongs("$index", section.songs, rows)
}

private fun LazyListScope.modPlaylists(
    prefix: String, playlists: List<ModPlaylist>, offlineMode: Boolean, onOpen: (ModPlaylist) -> Unit
) = itemsIndexed(
    // 模组可能返回重复的编号，键里带上位置才不会让整个列表崩溃
    playlists, key = { index, playlist -> "$prefix:playlist:$index:${playlist.id}" }, contentType = { _, _ -> "mod:playlist" }
) { _, playlist ->
    ModPlaylistRow(playlist, offlineMode) { onOpen(playlist) }
}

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

private fun LazyListScope.modFooter(state: ModBrowseState, wanted: ModBrowseRequest?, vm: ModBrowseViewModel) {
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
            Box(Modifier.padding(horizontal = 16.dp)) { ServerBrowseMessage(stringResource(modEmptyMessage(wanted))) }
        }
    }
}

/** 没有请求说明这个模组只支持搜索，等用户输入关键词 */
private fun modEmptyMessage(request: ModBrowseRequest?): Int =
    if (request == null) CoreCommonR.string.mod_browse_search_only else CoreCommonR.string.mod_browse_empty
