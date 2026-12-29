package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.mapping.toSongItem
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.component.song.playFrom
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.tab.home.HomeShelfCardSpacing
import moe.ouom.neriplayer.ui.screen.tab.home.homeShelfCardWidth
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryInlineSearchField
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryPullToRefresh
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDiscoverUiState
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDiscoverViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListState
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastSearchUiState

/** 发现播客。搜索框里有字时显示搜到的播客和单集，清空就回到分类和热门 */
@Composable
internal fun PodcastDiscoverList(
    vm: PodcastDiscoverViewModel, listState: LazyListState, offlineMode: Boolean, header: LazyListScope.() -> Unit = {}
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val hot by vm.hot.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    // 输入框直接用本地状态，等 ViewModel 传回来会打断输入法
    var query by rememberSaveable { mutableStateOf("") }
    MiniPlayerRevealOnPageChange { state.categoryId }
    LaunchedEffect(vm, offlineMode) { vm.enter(offlineMode) }
    LaunchedEffect(vm, query, offlineMode) { vm.search(query) }
    val opener = LocalPodcastOpener.current
    val open: (NeteasePodcastRadio) -> Unit = { opener?.open?.invoke(it) }
    PodcastList(listState) {
        header()
        item(key = "podcast-search") { LibraryInlineSearchField(query, { query = it }, CoreCommonR.string.podcast_search_hint) }
        when {
            offlineMode && hot.items.isEmpty() -> podcastMessage(CoreCommonR.string.home_section_offline_unavailable)
            query.isNotBlank() -> searchResults(search, offlineMode, open, vm::retrySearch) { index ->
                opener?.let { playFrom(search.programs.map { program -> program.toSongItem() }, index, play = it.play) }
            }
            else -> podcastDiscoverBrowse(state, hot, offlineMode, open, vm)
        }
    }
}

/** 搜索页的「网易云播客」空搜索态：分类、推荐和热门，不重复放一个媒体库发现页的搜索框。 */
@Composable
internal fun PodcastDiscoverBrowseList(
    vm: PodcastDiscoverViewModel,
    listState: LazyListState,
    offlineMode: Boolean,
    header: LazyListScope.() -> Unit = {}
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val hot by vm.hot.collectAsStateWithLifecycle()
    val opener = LocalPodcastOpener.current
    val open: (NeteasePodcastRadio) -> Unit = { opener?.open?.invoke(it) }
    LaunchedEffect(vm, offlineMode) { vm.enter(offlineMode) }
    LibraryPullToRefresh(
        refreshing = hot.refreshing && hot.items.isNotEmpty(),
        enabled = !offlineMode,
        onRefresh = vm::refresh
    ) {
        PodcastList(listState) {
            header()
            when {
                offlineMode && hot.items.isEmpty() -> podcastMessage(CoreCommonR.string.home_section_offline_unavailable)
                else -> podcastDiscoverBrowse(state, hot, offlineMode, open, vm)
            }
        }
    }
}

internal fun LazyListScope.podcastDiscoverBrowse(
    state: PodcastDiscoverUiState,
    hot: PodcastListState<NeteasePodcastRadio>,
    offlineMode: Boolean,
    open: (NeteasePodcastRadio) -> Unit,
    vm: PodcastDiscoverViewModel
) {
    if (state.categories.isNotEmpty() && !offlineMode) item(key = "podcast-categories") {
        PodcastCategoryRow(state.categories, state.categoryId, vm::selectCategory)
    }
    // 推荐不分类，选了分类以后就不显示
    if (state.categoryId == null && state.recommended.isNotEmpty()) {
        item(key = "podcast-recommended-title") { PodcastSectionTitle(CoreCommonR.string.podcast_recommended) }
        item(key = "podcast-recommended") { PodcastStrip(state.recommended, offlineMode, PaddingValues(horizontal = 16.dp), Modifier.reachScreenEdges(), open) }
    }
    item(key = "podcast-hot-title") { PodcastSectionTitle(CoreCommonR.string.podcast_hot) }
    items(hot.items, key = { "podcast:${it.id}" }, contentType = { "podcast" }) { radio ->
        PodcastRadioRow(radio, offlineMode, { open(radio) })
    }
    val error = hot.error
    when {
        error != null -> item(key = "podcast-error") { PodcastError(error.asString(), vm::retryHot) }
        hot.loading && !(hot.refreshing && hot.items.isNotEmpty()) -> item(key = "podcast-loading") { PodcastLoading() }
        hot.hasMore && !offlineMode -> item(key = "podcast-more:${hot.items.size}") { LaunchedEffect(hot.items.size) { vm.loadMoreHot() } }
        hot.items.isEmpty() -> podcastMessage(CoreCommonR.string.home_section_empty)
    }
}

private fun LazyListScope.searchResults(
    search: PodcastSearchUiState,
    offlineMode: Boolean,
    open: (NeteasePodcastRadio) -> Unit,
    onRetry: () -> Unit,
    onPlay: (Int) -> Unit
) {
    if (search.radios.isNotEmpty()) {
        item(key = "podcast-found-title") { PodcastSectionTitle(CoreCommonR.string.podcast_shows) }
        items(search.radios, key = { "podcast:${it.id}" }, contentType = { "podcast" }) { radio ->
            PodcastRadioRow(radio, offlineMode, { open(radio) })
        }
    }
    if (search.programs.isNotEmpty()) {
        item(key = "podcast-episodes-title") { PodcastSectionTitle(CoreCommonR.string.podcast_episodes) }
        itemsIndexed(search.programs, key = { _, it -> "episode:${it.songId}" }, contentType = { _, _ -> "episode" }) { index, program ->
            PodcastProgramRow(program, offlineMode) { onPlay(index) }
        }
    }
    val error = search.error
    val empty = search.radios.isEmpty() && search.programs.isEmpty()
    when {
        offlineMode -> if (empty) podcastMessage(CoreCommonR.string.home_section_offline_unavailable)
        error != null -> item(key = "podcast-error") { PodcastError(error.asString(), onRetry) }
        search.searching && empty -> item(key = "podcast-loading") { PodcastLoading() }
        empty && search.query.isNotBlank() -> podcastMessage(CoreCommonR.string.podcast_search_empty)
    }
}

@Composable
private fun PodcastCategoryRow(categories: List<NeteasePodcastCategory>, selected: Long?, onSelect: (Long?) -> Unit) = LazyRow(
    contentPadding = PaddingValues(horizontal = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.reachScreenEdges()
) {
    item(key = "all") { NeriChoiceChip(selected == null, { onSelect(null) }, stringResource(CoreCommonR.string.podcast_all_categories)) }
    items(categories, key = { it.id }) { category ->
        NeriChoiceChip(selected == category.id, { onSelect(category.id) }, category.name)
    }
}

/** 列表左右各留了 8 dp。横着滑的一排要占满整个宽度，滑出去的卡片才不会在屏幕边缘前被切掉 */
private fun Modifier.reachScreenEdges(): Modifier = layout { measurable, constraints ->
    val inset = PodcastListInset.roundToPx()
    val width = constraints.maxWidth + inset * 2
    val row = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, row.height) { row.place(-inset, 0) }
}

/** 一排横着滑的播客封面 */
@Composable
internal fun PodcastStrip(
    radios: List<NeteasePodcastRadio>,
    offlineMode: Boolean,
    padding: PaddingValues,
    modifier: Modifier = Modifier,
    onOpen: (NeteasePodcastRadio) -> Unit
) {
    val cardWidth = homeShelfCardWidth(currentWindowWidthDp())
    LazyRow(
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(HomeShelfCardSpacing),
        modifier = modifier.fillMaxWidth()
    ) {
        items(radios, key = { it.id }) { radio -> PodcastCard(radio, offlineMode, { onOpen(radio) }, Modifier.width(cardWidth)) }
    }
}

@Composable
private fun PodcastSectionTitle(textRes: Int) = Text(
    text = stringResource(textRes),
    style = MaterialTheme.typography.titleMedium,
    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }
)

@Composable
internal fun PodcastLoading() = Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
    CircularProgressIndicator()
}
