package moe.ouom.neriplayer.ui.tv.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.region.rememberIsInternational
import moe.ouom.neriplayer.ui.screen.mod.source.ModExploreMethods
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModTab
import moe.ouom.neriplayer.ui.screen.mod.source.shownTo
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberExploreSourceOrder
import moe.ouom.neriplayer.ui.screen.tab.explore.searchSourceLabel
import moe.ouom.neriplayer.ui.screen.tab.explore.shouldShowBiliPartsPicker
import moe.ouom.neriplayer.ui.tv.collection.TvCollection
import moe.ouom.neriplayer.ui.tv.component.TvButton
import moe.ouom.neriplayer.ui.tv.component.TvCover
import moe.ouom.neriplayer.ui.tv.component.TvLine
import moe.ouom.neriplayer.ui.tv.component.TvLoadMoreEffect
import moe.ouom.neriplayer.ui.tv.component.TvLoading
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvNotice
import moe.ouom.neriplayer.ui.tv.component.TvSongRow
import moe.ouom.neriplayer.ui.tv.component.TvSurface
import moe.ouom.neriplayer.ui.tv.component.TvSurfaceDefaults
import moe.ouom.neriplayer.ui.tv.component.TvTab
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.component.tvKeyboardPadding
import moe.ouom.neriplayer.ui.tv.component.tvTabRow
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvEnvironment
import moe.ouom.neriplayer.ui.tv.shell.TvSection
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource

/** 上面输入框和来源，下面结果；输入框按确定键弹出系统键盘 */
@Composable
internal fun TvSearchPage() {
    val tv = LocalTv.current
    val vm: ExploreViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val sources = rememberTvSearchSources()
    var sourceKey by rememberSaveable { mutableStateOf<String?>(null) }
    val source = sources.firstOrNull { it.storageKey == sourceKey } ?: sources.first()
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val history = rememberTvSearchHistory()
    LaunchedEffect(vm, source) { if (!source.browsesItself) vm.setSearchSource(source) }
    LaunchedEffect(
        vm, query, source, ui.selectedSearchSource, ui.selectedNeteaseSearchType, ui.selectedBilibiliSearchType, ui.selectedYouTubeMusicSearchType
    ) {
        if (!source.browsesItself && ui.selectedSearchSource == source) vm.search(query)
    }
    fun submit(words: String) {
        text = words
        query = words.trim()
        if (query.isNotEmpty()) history.record(query)
    }
    // 键盘弹出时只有下面的结果变矮，输入框和分类不动
    Column(Modifier.fillMaxSize().padding(top = TvMetrics.top).tvKeyboardPadding()) {
        TvSearchField(text, onChange = { text = it }, onSubmit = { submit(text) }, onSpoken = ::submit, modifier = Modifier.padding(horizontal = TvMetrics.edge))
        TvSearchTabs(sources, source, onSelect = { sourceKey = it.storageKey }, kinds = tvSearchKinds(source, ui, vm))
        if (query.isEmpty()) {
            TvSearchHistory(history.words, onPick = ::submit, onClear = history.clear)
        } else {
            val results = rememberTvSearchState(source, query, ui, vm, tv.offlineMode)
            key(source.storageKey) { TvSearchResultList(results, source) }
        }
    }
}

/** 链接识别在电视上没有用处，不列出来 */
@Composable
private fun rememberTvSearchSources(): List<SearchSource> {
    val order = rememberExploreSourceOrder(rememberIsInternational())
    return remember(order.sources) {
        order.sources.filter { it != SearchSource.LINK_RECOGNITION }.ifEmpty { listOf(SearchSource.NETEASE) }
    }
}

@Composable
private fun TvSearchTabs(sources: List<SearchSource>, selected: SearchSource, onSelect: (SearchSource) -> Unit, kinds: List<TvSearchKind>) {
    val current = remember { FocusRequester() }
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).tvTabRow(current),
        contentPadding = PaddingValues(horizontal = TvMetrics.edge - 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(sources, key = { it.storageKey }) { source ->
            TvTab(
                text = searchSourceLabel(source),
                selected = source == selected,
                onSelect = { onSelect(source) },
                modifier = if (source == selected) Modifier.focusRequester(current) else Modifier,
                focusKey = "source/${source.storageKey}"
            )
        }
        if (kinds.isNotEmpty()) item(key = "divider") {
            Box(Modifier.padding(horizontal = 8.dp).size(1.dp, 22.dp).background(MaterialTheme.colorScheme.outlineVariant))
        }
        items(kinds, key = { "kind/${it.key}" }) { kind ->
            TvTab(stringResource(kind.labelRes), kind.selected, onSelect = kind.select, focusKey = "kind/${kind.key}")
        }
    }
}

@Composable
private fun rememberTvSearchState(
    source: SearchSource, query: String, ui: ExploreUiState, vm: ExploreViewModel, offlineMode: Boolean
): TvSearchState = when (source) {
    is SearchSource.Mod -> rememberTvModSearch(source.tab, query)
    SearchSource.MUSIC_SERVER -> rememberTvServerSearch(query, offlineMode)
    else -> TvSearchState(
        results = remember(ui.searchItems, ui.searchResults) { tvSearchResults(ui.searchItems, ui.searchResults) },
        songs = ui.searchResults,
        searching = ui.searching,
        error = ui.searchError,
        hasMore = ui.searchHasMore && !ui.searchLoadingMore,
        loadMore = vm::loadMoreSearchResults
    )
}

@Composable
private fun rememberTvModSearch(tab: String, query: String): TvSearchState {
    val source = rememberModTab(tab, *ModExploreMethods)?.firstOrNull { it.supports("search") }
        ?: return TvSearchState(error = UiText.Resource(AppR.string.tv_search_unsupported))
    val vm: ModBrowseViewModel = viewModel(key = "tv_mod_search:$tab")
    LaunchedEffect(vm, source.owner, query) { vm.show(ModBrowseRequest.Search(source.id, query, source.kinds.firstOrNull()), source.owner) }
    val state = vm.shownTo(source.owner)
    return TvSearchState(
        results = remember(state.items) { tvModResults(state.items) },
        songs = state.songs,
        searching = state.loading,
        error = state.error,
        hasMore = state.hasMore && !state.loading,
        loadMore = vm::loadMore
    )
}

@Composable
private fun rememberTvServerSearch(query: String, offlineMode: Boolean): TvSearchState {
    val vm: ServerExploreViewModel = viewModel(key = "tv_server_search")
    DisposableEffect(vm, query, offlineMode) {
        vm.setContext(query, active = !offlineMode)
        onDispose { vm.setContext(query, active = false) }
    }
    val ui by vm.state.collectAsStateWithLifecycle()
    val songs = remember(ui.sections) { ui.sections.flatMap { it.page.songs } }
    return TvSearchState(
        results = remember(songs) { songs.mapIndexed { index, song -> TvSearchResult.Song("song#$index", song, index) } },
        songs = songs,
        searching = ui.accountsLoading || ui.sections.any { it.loading },
        error = (ui.accountsError ?: ui.sections.firstNotNullOfOrNull { it.error })?.let { UiText.Resource(it) },
        hasMore = ui.sections.any { it.page.hasMore && !it.loading },
        loadMore = { ui.sections.filter { it.page.hasMore }.forEach { vm.loadMore(it.profile.id) } }
    )
}

@Composable
private fun TvSearchResultList(state: TvSearchState, source: SearchSource) {
    val tv = LocalTv.current
    if (state.results.isEmpty()) return TvSearchEmpty(state, source)
    val listState = rememberLazyListState()
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    TvLoadMoreEffect(listState, state.hasMore, state.loadMore)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().focusRestorer(),
        contentPadding = PaddingValues(start = TvMetrics.edge - 10.dp, end = TvMetrics.edge, top = 12.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        items(state.results, key = { it.key }) { result ->
            when (result) {
                is TvSearchResult.Song -> TvSongRow(
                    song = result.song,
                    coverUrl = rememberOnlineSongRowCoverUrl(result.song, downloads),
                    focusKey = result.key,
                    onClick = { tv.playSearchResult(state.songs, result) },
                    onLongClick = { tv.showSongMenu(result.song) }
                )
                is TvSearchResult.Collection -> TvCollectionRow(result, onClick = { tv.open(result.collection) })
            }
        }
    }
}

private fun TvEnvironment.playSearchResult(songs: List<SongItem>, result: TvSearchResult.Song) {
    if (!shouldShowBiliPartsPicker(result.song)) return play(songs, result.index)
    playBiliSong(result.song) { play(songs, result.index) }
}

@Composable
private fun TvCollectionRow(result: TvSearchResult.Collection, onClick: () -> Unit) = TvSurface(
    onClick = onClick,
    shape = TvMetrics.rowShape,
    modifier = Modifier.fillMaxWidth(),
    focusKey = result.key,
    colors = TvSurfaceDefaults.quiet(),
    focusedScale = 1.02f,
    contentAlignment = Alignment.CenterStart
) { focused ->
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 66.dp).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        val person = result.collection is TvCollection.NeteaseArtist || result.collection is TvCollection.BiliUploader
        TvCover(
            url = result.collection.coverUrl, size = 54.dp, modifier = Modifier.size(54.dp),
            shape = if (person) CircleShape else TvMetrics.coverShape,
            icon = if (person) Icons.Rounded.Person else Icons.AutoMirrored.Rounded.QueueMusic
        )
        Column(Modifier.weight(1f)) {
            TvLine(result.collection.title, TvText.title, scrolling = focused)
            if (result.subtitle != null) TvLine(result.subtitle, TvText.label, alpha = 0.7f)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun TvSearchEmpty(state: TvSearchState, source: SearchSource) {
    val tv = LocalTv.current
    val needsLogin = source == SearchSource.NETEASE && state.error != null &&
        !AppContainer.neteaseCookieRepo.withCurrentCookies { it.containsKey("MUSIC_U") }
    when {
        state.searching -> TvLoading()
        needsLogin -> TvNotice(
            title = stringResource(AppR.string.tv_library_sign_in),
            message = state.error.asString(),
            icon = Icons.Rounded.AccountCircle,
            action = { TvButton(stringResource(CoreCommonR.string.login_title), { tv.navigator.select(TvSection.Settings) }, focusKey = "login") }
        )
        state.error != null -> TvNotice(title = stringResource(CoreCommonR.string.search_error), message = state.error.asString())
        else -> TvNotice(title = stringResource(AppR.string.local_library_search_empty), icon = Icons.Rounded.Search)
    }
}
