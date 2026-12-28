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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.ui.component.common.ReorderableTabSlot
import moe.ouom.neriplayer.ui.component.common.rememberTabReorderState
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.mod.account.ModAccountRow
import moe.ouom.neriplayer.ui.screen.mod.account.ModSourceFace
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
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSearchContentMaxWidth
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreTagChip
import moe.ouom.neriplayer.ui.screen.tab.explore.LocalShelfRows
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreCenteredMaxWidth
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryPullToRefresh
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel

private val ModHeaderPadding = 16.dp

/** 探索页的一个模组标签：没有关键词时显示模组的推荐分区，输入后变成搜索结果 */
@Composable
internal fun ModExploreTab(
    tab: String,
    query: String,
    active: Boolean,
    state: ModTabState,
    rows: ModSongRows,
    headerPadding: Dp,
    vm: ModBrowseViewModel = viewModel(key = "mod-explore:$tab")
) {
    val sources = rememberModTab(tab, *ModExploreMethods) ?: return
    val searching = query.isNotBlank()
    val look = ModPaneLook(
        headerPadding, library = false, Modifier.exploreCenteredMaxWidth(ExploreSearchContentMaxWidth), active, state.takeUnless { searching },
        // 输入了关键词就看音源搜到的，自己不会搜的还是那一页
        pageOf = { source -> source.pageAt(ModBars.EXPLORE_TAB).takeUnless { searching && source.supports("search") } }
    )
    ModSourcePane(sources, state.list, rows, vm, look) { source ->
        when {
            !active -> vm.state.value.request
            searching && source.supports("search") -> ModBrowseRequest.Search(source.id, query.trim(), state.kindOf(source))
            source.supports("explore") -> ModBrowseRequest.Explore(source.id, state.tagOf(source))
            else -> null
        }
    }
}

/** 媒体库的一个模组标签：账号里的歌单、专辑和歌手。[canPull] 为假时下拉先展开标题栏 */
@Composable
internal fun ModLibraryTab(
    tab: String,
    listState: LazyListState,
    offlineMode: Boolean,
    canPull: Boolean,
    vm: ModBrowseViewModel = viewModel(key = "mod-library:$tab")
) {
    val sources = rememberModTab(tab, *ModLibraryMethods) ?: return
    val rows = remember(offlineMode) { ModSongRows({ false }, false, offlineMode) { _, _, _ -> error("library tab only lists playlists") } }
    val shelf = rememberModShelf()
    val look = ModPaneLook(ModHeaderPadding, library = true, shelf = shelf, canPull = canPull, pageOf = { it.pageAt(ModBars.LIBRARY_TAB) })
    ModSourcePane(sources, listState, rows, vm, look, shelf::requestOf)
}

/** 媒体库里能下拉刷新，刷新的是正在看的那一份：音源的内容，或者模组自己的页面 */
@Composable
private fun ModPull(look: ModPaneLook, vm: ModBrowseViewModel, page: ModPageViewModel?, content: @Composable () -> Unit) {
    if (!look.library) return content()
    val state by vm.state.collectAsStateWithLifecycle()
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(state.loading) { if (!state.loading) pulled = false }
    val refresh = page?.let { it::refresh } ?: { pulled = true; vm.refresh() }
    LibraryPullToRefresh(page?.pulling ?: (pulled && state.loading), look.canPull, onRefresh = refresh, content)
}

/**
 * [library] 是媒体库那一页，能新建歌单，没登录时也提醒。[active] 为 false 时左右滑动才露出一部分
 *
 * [tags] 不为空时在标题那一行选分类，[pageOf] 说现在这个来源是不是由模组自己的页面来画
 */
private class ModPaneLook(
    val headerPadding: Dp, val library: Boolean, val modifier: Modifier = Modifier, val active: Boolean = true, val tags: ModTabState? = null,
    val shelf: ModShelf? = null, val canPull: Boolean = false, val pageOf: (ModSourceEntry) -> ModPageLink?
) {
    /** 媒体库里只能漫游的音源没有别的可列，也就不用说没有内容 */
    fun lists(request: ModBrowseRequest?): Boolean = request != null || !library
}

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
    val page = look.pageOf(selected)?.let { rememberModPage(it, look.active, shownMods) }
    val shown = if (page == null) selected.id else "${selected.id}#page"
    var shownId by rememberSaveable { mutableStateOf(shown) }
    MiniPlayerRevealOnPageChange { shown }
    LaunchedEffect(shown) {
        // 几个来源共用一个滚动位置，换了来源，或者在页面和搜索结果之间来回时就从头看起
        if (shownId != shown) listState.scrollToItem(0)
        shownId = shown
    }
    ModPull(look, vm, page) { Column(look.modifier.fillMaxSize()) {
        ModSourceHeader(sources, selected, look, page, onSelect = { selectedId = it.id }, onRefresh = page?.let { it::refresh } ?: vm::refresh)
        if (page != null) {
            // 换了账号，或者在应用里改了这个平台的歌单，由页面自己重新载入
            RetryAfterLogin(selected, page::retry)
            ModSourceLoginNotice(selected, look.library)
            ModPagePane(page, listState, rows.offlineMode, Modifier.weight(1f), refreshing = page.pulling)
        } else CompositionLocalProvider(LocalShelfRows provides look.library) { ModSourceContent(selected, listState, rows, vm, look, request) }
    } }
}

/** 登录过期后脚本自己续好了，刚才没取到的再取一次。用户重新登录过的算换了账号，那边会自己从头载入 */
@Composable
private fun RetryAfterLogin(source: ModSourceEntry, retry: () -> Unit) {
    var expiredFor by rememberSaveable(source.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(source.id, source.login, source.owner) {
        val expired = source.login == ModSourceLogin.Expired
        if (!expired && expiredFor == source.owner) retry()
        expiredFor = source.owner.takeIf { expired }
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
    MiniPlayerRevealOnPageChange { wanted }
    // 登录或退出后，原来的歌单和推荐都不再属于这个账号，更新模组后也要重新取
    LaunchedEffect(wanted, selected.owner) {
        val changed = vm.state.value.request != null && vm.state.value.request != wanted
        vm.show(wanted, selected.owner)
        if (changed) listState.scrollToItem(0)
    }
    RetryAfterLogin(selected, vm::refresh)
    val state = vm.shownTo(selected.owner)
    val opener = rememberModOpener()
    ModSourceLoginNotice(selected, look.library)
    look.shelf?.let { ModShelfTabs(selected, it) }
    ModRefreshLine(state.loading && state.hasContent && !state.hasMore)
    // 平板上搜索框两边留得多一些，列表跟着一起往里
    val aside = (look.headerPadding - ModHeaderPadding).coerceAtLeast(0.dp)
    LazyColumn(
        state = listState,
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(start = aside, top = 4.dp, end = aside, bottom = LocalMiniPlayerHeight.current + 24.dp)
    ) {
        val only = state.onlySection
        if (only == null) state.sections.forEachIndexed { index, section -> modSection(selected.id, index, section, rows, opener) } else {
            modSectionHeader(selected.id, 0, only, opener)
            modItems(only.items, rows, opener)
        }
        if (look.library) modShelfItems(selected, state, rows.offlineMode, opener) else modItems(state.items, rows, opener)
        if (look.lists(wanted)) modFooter(state, vm, modEmptyMessage(wanted))
    }
}

/** 媒体库里账号的内容：私人电台、按组排的歌单，或者收藏的专辑和歌手 */
private fun LazyListScope.modShelfItems(source: ModSourceEntry, state: ModBrowseState, offlineMode: Boolean, opener: ModOpener) {
    if (state.request == ModShelf.firstOf(source)) item(key = "radio", contentType = "mod:radio") {
        ModRadioRow(shownMods, source.id, offlineMode)
    }
    playlistGroups(state.playlists).forEachIndexed { index, (group, playlists) ->
        modGroupTitle(group, playlists.size, first = index == 0)
        modPlaylists(group, playlists, offlineMode, opener)
    }
    modTargets(state.targets, offlineMode, opener::target)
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
    else if (page == null && look.tags != null && selected.tags.isNotEmpty()) ModTagChips(selected, look.tags, Modifier.weight(1f))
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
    val mod = shownMods.manager.find(source.id) ?: return
    var signingIn by rememberSaveable(source.id) { mutableStateOf(false) }
    ModAccountRow(mod, { ModSourceFace(mod, 40.dp) }, onLogin = { signingIn = true })
    if (signingIn) ModLoginDialog(mod) { signingIn = false }
}

@Composable
private fun ModSourceChips(
    sources: List<ModSourceEntry>, selected: ModSourceEntry, onSelect: (ModSourceEntry) -> Unit, modifier: Modifier
) {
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
                        ModChip(source.name, source == selected) { onSelect(source) }
                    }
                }
            }
        }
    }
}

/** 没有请求说明这个模组只支持搜索，等用户输入关键词 */
private fun modEmptyMessage(request: ModBrowseRequest?): Int =
    if (request == null) CoreCommonR.string.mod_browse_search_only else CoreCommonR.string.mod_browse_empty

/** 探索页的分类。再点一次选中的就回到不分类 */
@Composable
private fun ModTagChips(source: ModSourceEntry, state: ModTabState, modifier: Modifier) {
    val selected = state.tagOf(source)
    ModChipRow(modifier) {
        items(source.tags, key = { it.id }) { tag ->
            ModChip(tag.title, tag.id == selected) { state.tag = tag.id.takeUnless { it == selected } }
        }
    }
}

/** 有背景图时透一点，和探索页别的筛选一样 */
@Composable
internal fun ModChip(label: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val translucent = LocalHasCustomBackground.current
    ExploreTagChip(
        label = label,
        selected = selected,
        onClick = onClick,
        selectedAlpha = if (translucent) 0.86f else 1f,
        unselectedAlpha = if (translucent) 0.74f else 1f,
        borderAlpha = if (translucent) 0.58f else 1f,
        icon = icon
    )
}
