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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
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
import moe.ouom.neriplayer.ui.tv.component.TvLoadMoreButton
import moe.ouom.neriplayer.ui.tv.component.TvLoading
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvMore
import moe.ouom.neriplayer.ui.tv.component.TvNotice
import moe.ouom.neriplayer.ui.tv.component.TvRetryMore
import moe.ouom.neriplayer.ui.tv.component.TvSongRow
import moe.ouom.neriplayer.ui.tv.component.TvSurface
import moe.ouom.neriplayer.ui.tv.component.TvSurfaceDefaults
import moe.ouom.neriplayer.ui.tv.component.TvTab
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.component.nearEnd
import moe.ouom.neriplayer.ui.tv.component.rememberTvPaging
import moe.ouom.neriplayer.ui.tv.component.tvKeyboardPadding
import moe.ouom.neriplayer.ui.tv.component.tvTabRow
import moe.ouom.neriplayer.ui.tv.library.loadNext
import moe.ouom.neriplayer.ui.tv.library.more
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvEnvironment
import moe.ouom.neriplayer.ui.tv.shell.TvSection
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeExploreSearchType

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
    // 每按一次搜索或重试加一，没搜到时用同一个词也能再搜
    var attempt by rememberSaveable { mutableIntStateOf(0) }
    val history = rememberTvSearchHistory()
    val platform = rememberTvPlatformSearch(source, query, attempt, vm, tv.offlineMode)
    val hideVideos = YouTubeContentSettings.preferences.collectAsStateWithLifecycle().value.hideMusicVideos
    LaunchedEffect(vm, hideVideos, ui.selectedYouTubeMusicSearchType) {
        if (hideVideos && ui.selectedYouTubeMusicSearchType == YouTubeExploreSearchType.VIDEO) vm.setYouTubeMusicSearchType(YouTubeExploreSearchType.SONG)
    }
    fun submit(words: String) {
        text = words
        query = words.trim()
        attempt++
        if (query.isNotEmpty()) history.record(query)
    }
    // 键盘弹出时只有下面的结果变矮，输入框和分类不动
    Column(Modifier.fillMaxSize().padding(top = TvMetrics.top).tvKeyboardPadding()) {
        TvSearchField(text, onChange = { text = it }, onSubmit = { submit(text) }, onSpoken = ::submit, modifier = Modifier.padding(horizontal = TvMetrics.edge))
        TvSearchTabs(sources, source, onSelect = { sourceKey = it.storageKey }, kinds = tvSearchKinds(source, ui, vm, hideVideos))
        if (query.isEmpty()) {
            TvSearchHistory(history.words, onPick = ::submit, onClear = history.clear)
        } else {
            val results = when (source) {
                is SearchSource.Mod -> rememberTvModSearch(source.tab, query, attempt, tv.offlineMode)
                SearchSource.MUSIC_SERVER -> rememberTvServerSearch(query, attempt, tv.offlineMode)
                else -> platform
            }
            key(source.storageKey) { TvSearchResultList(results, source, onRetry = { attempt++ }) }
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

/** 内置平台的搜索。离线时一次请求都不发，连上以后再去搜 */
@Composable
private fun rememberTvPlatformSearch(source: SearchSource, query: String, attempt: Int, vm: ExploreViewModel, offlineMode: Boolean): TvSearchState {
    val ui by vm.uiState.collectAsStateWithLifecycle()
    var searched by rememberSaveable { mutableStateOf("") }
    val wanted = listOf(
        attempt, source.storageKey, ui.selectedNeteaseSearchType, ui.selectedBilibiliSearchType, ui.selectedYouTubeMusicSearchType, query
    ).joinToString("|")
    LaunchedEffect(vm, source) { if (!source.browsesItself) vm.setSearchSource(source) }
    LaunchedEffect(vm, wanted, ui.selectedSearchSource, offlineMode) {
        if (offlineMode || source.browsesItself || ui.selectedSearchSource != source) return@LaunchedEffect
        // 从歌单返回时结果都还在，再搜一遍会丢掉翻过的页和停留的位置
        if (wanted == searched && vm.uiState.value.searchItems.isNotEmpty()) return@LaunchedEffect
        searched = wanted
        vm.search(query)
    }
    // 换了词还没搜，留着的是上一个词的结果
    if (offlineMode && wanted != searched) return TvSearchState(offline = true)
    return TvSearchState(
        results = remember(ui.searchItems, ui.searchResults) { tvSearchResults(ui.searchItems, ui.searchResults) },
        songs = ui.searchResults,
        searching = ui.searching,
        error = ui.searchError,
        more = TvMore(ui.searchHasMore && !offlineMode, ui.searching || ui.searchLoadingMore, vm::loadMoreSearchResults, ui.searchLoadMoreError, ui.searchPage),
        offline = offlineMode
    )
}

@Composable
private fun rememberTvModSearch(tab: String, query: String, attempt: Int, offlineMode: Boolean): TvSearchState {
    val source = rememberModTab(tab, *ModExploreMethods)?.firstOrNull { it.supports("search") }
        ?: return TvSearchState(error = UiText.Resource(AppR.string.tv_search_unsupported))
    val vm: ModBrowseViewModel = viewModel(key = "tv_mod_search:$tab")
    val request = remember(source.id, query, source.kinds) { ModBrowseRequest.Search(source.id, query, source.kinds.firstOrNull()) }
    LaunchedEffect(vm, source.owner, request, offlineMode) { if (!offlineMode) vm.show(request, source.owner) }
    LaunchedEffect(vm, attempt, offlineMode) { if (!offlineMode && vm.state.value.error != null) vm.retry() }
    val state = vm.shownTo(source.owner)
    if (offlineMode && state.request != request) return TvSearchState(offline = true)
    return TvSearchState(
        results = remember(state.items) { tvModResults(state.items) },
        songs = state.songs,
        searching = state.loading,
        error = state.error,
        more = TvMore(state.hasMore && !offlineMode, state.loading, vm::loadNext, state.error, state.page),
        offline = offlineMode
    )
}

@Composable
private fun rememberTvServerSearch(query: String, attempt: Int, offlineMode: Boolean): TvSearchState {
    val vm: ServerExploreViewModel = viewModel(key = "tv_server_search")
    DisposableEffect(vm, query, offlineMode) {
        vm.setContext(query, active = !offlineMode)
        onDispose { vm.setContext(query, active = false) }
    }
    LaunchedEffect(vm, attempt) {
        if (offlineMode) return@LaunchedEffect
        val state = vm.state.value
        if (state.accountsError != null || state.sections.any { it.error != null }) vm.retry()
    }
    val ui by vm.state.collectAsStateWithLifecycle()
    val songs = remember(ui.sections) { ui.sections.flatMap { it.page.songs } }
    return TvSearchState(
        results = remember(songs) { songs.mapIndexed { index, song -> TvSearchResult.Song("song#$index", song, index) } },
        songs = songs,
        searching = ui.accountsLoading || ui.sections.any { it.loading },
        error = (ui.accountsError ?: ui.sections.firstNotNullOfOrNull { it.error })?.let { UiText.Resource(it) },
        more = ui.sections.more(offlineMode, vm::loadMore, vm::retry),
        offline = offlineMode
    )
}

@Composable
private fun TvSearchResultList(state: TvSearchState, source: SearchSource, onRetry: () -> Unit) {
    val tv = LocalTv.current
    if (state.results.isEmpty()) return TvSearchEmpty(state, source, onRetry, onLogin = { tv.navigator.select(TvSection.Settings) })
    val listState = rememberLazyListState()
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val count = state.results.size
    val paging = rememberTvPaging(state.results.first().key, count, state.more, listState::nearEnd)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().focusRestorer(),
        contentPadding = PaddingValues(start = TvMetrics.edge - 10.dp, end = TvMetrics.edge, top = 12.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        itemsIndexed(state.results, key = { _, result -> result.key }) { index, result ->
            val landing = with(paging) { Modifier.landing(index) }
            when (result) {
                is TvSearchResult.Song -> TvSongRow(
                    song = result.song,
                    coverUrl = rememberOnlineSongRowCoverUrl(result.song, downloads),
                    modifier = landing,
                    focusKey = result.key,
                    onClick = { tv.playSearchResult(state.songs, result) },
                    onLongClick = { tv.showSongMenu(result.song) }
                )
                is TvSearchResult.Collection -> TvCollectionRow(result, landing, onClick = { tv.open(result.collection) })
            }
        }
        if (paging.stalled && state.more.available) item(key = "retry_more") { TvRetryMore(paging, count, state.more) }
    }
}

private fun TvEnvironment.playSearchResult(songs: List<SongItem>, result: TvSearchResult.Song) {
    if (!shouldShowBiliPartsPicker(result.song)) return play(songs, result.index)
    playBiliSong(result.song) { play(songs, result.index) }
}

@Composable
private fun TvCollectionRow(result: TvSearchResult.Collection, modifier: Modifier, onClick: () -> Unit) = TvSurface(
    onClick = onClick,
    shape = TvMetrics.rowShape,
    modifier = modifier.fillMaxWidth(),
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
            if (result.subtitle != null) TvLine(result.subtitle, TvText.label, scrolling = focused, alpha = 0.7f)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

/** 还没有能显示的结果。取到的都被模组拿掉时后面可能还有，接着往后取，真的到底了才说没有 */
@Composable
internal fun TvSearchEmpty(state: TvSearchState, source: SearchSource, onRetry: () -> Unit, onLogin: () -> Unit) {
    val paging = rememberTvPaging(source.storageKey, count = 0, more = state.more, nearEnd = { true })
    val error = state.error ?: state.more.error
    val needsLogin = source == SearchSource.NETEASE && state.error != null &&
        !AppContainer.neteaseCookieRepo.withCurrentCookies { it.containsKey("MUSIC_U") }
    when {
        state.offline -> TvNotice(
            title = stringResource(CoreCommonR.string.offline_mode_title),
            message = stringResource(AppR.string.explore_offline_disabled),
            icon = Icons.Rounded.CloudOff
        )
        state.searching || state.more.loading -> TvLoading()
        needsLogin -> TvNotice(
            title = stringResource(AppR.string.tv_library_sign_in),
            message = state.error.asString(),
            icon = Icons.Rounded.AccountCircle,
            action = { TvButton(stringResource(CoreCommonR.string.login_title), onLogin, focusKey = "login") }
        )
        error != null -> TvNotice(
            title = stringResource(CoreCommonR.string.search_error),
            message = error.asString(),
            action = {
                val retry = if (state.error != null) onRetry else ({ paging.retry(0, state.more) })
                TvButton(stringResource(AppR.string.home_feed_retry), retry, focusKey = "retry")
            }
        )
        state.more.available && !paging.waiting -> TvLoading()
        else -> TvNotice(
            title = stringResource(AppR.string.local_library_search_empty),
            icon = Icons.Rounded.Search,
            action = if (state.more.available) ({ TvLoadMoreButton(paging, 0, state.more) }) else null
        )
    }
}
