package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.netease.podcast.isPodcastEpisode
import moe.ouom.neriplayer.platform.netease.mapping.toSongItem
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.song.playFrom
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreHorizontalEdgeFade
import moe.ouom.neriplayer.ui.screen.tab.home.HomeShelfCardSpacing
import moe.ouom.neriplayer.ui.screen.tab.home.homeShelfCardWidth
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryPullToRefresh
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDiscoverUiState
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDiscoverViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListState
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastSearchUiState

/**
 * 搜索页的「网易云播客」：没输入时是分类、推荐和热门，输入以后一起搜播客和单集，都不需要登录。
 *
 * 离线时整个搜索页换成提示，不会走到这里，联网回来以后没取成的会自己再试。
 * [active] 是正在看这一页，左右翻页时旁边的页也会露出来，那时不显示结果。[selected] 是已经选定这个来源：
 * 从「链接」划过来还没停下时，输入框里还是别的平台的链接，不能拿去搜索。
 * [searchListState] 由各个来源的搜索结果共用，同时只能给一页
 */
@Composable
internal fun PodcastExploreTab(
    query: String,
    active: Boolean,
    selected: Boolean,
    discoverListState: LazyListState,
    searchListState: LazyListState,
    canPull: Boolean,
    modifier: Modifier = Modifier,
    vm: PodcastDiscoverViewModel = viewModel()
) {
    LaunchedEffect(vm) { vm.enter() }
    LaunchedEffect(vm, query, active, selected) { if (active && selected) vm.search(query) }
    when {
        query.isBlank() -> PodcastDiscoverList(vm, discoverListState, canPull, modifier)
        active -> PodcastSearchResults(vm, searchListState, modifier)
        else -> Box(Modifier.fillMaxSize())
    }
}

@Composable
private fun PodcastDiscoverList(vm: PodcastDiscoverViewModel, listState: LazyListState, canPull: Boolean, modifier: Modifier) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val hot by vm.hot.collectAsStateWithLifecycle()
    val opener = LocalPodcastOpener.current
    val open: (NeteasePodcastRadio) -> Unit = { opener?.open?.invoke(it) }
    MiniPlayerRevealOnPageChange { state.categoryId }
    LibraryPullToRefresh(refreshing = hot.refreshing && hot.items.isNotEmpty(), enabled = canPull, onRefresh = vm::refresh) {
        PodcastList(listState, modifier) {
            keepListTop()
            discoverSections(state, hot, open, vm)
        }
    }
}

/** 分类、推荐和热门谁先回来不一定。列表按第一项记位置，上面后来才插进来的会被顶到屏幕外，所以最上面固定放一项 */
private fun LazyListScope.keepListTop() = item(key = "podcast-top") { Spacer(Modifier.height(1.dp)) }

private fun LazyListScope.discoverSections(
    state: PodcastDiscoverUiState,
    hot: PodcastListState<NeteasePodcastRadio>,
    open: (NeteasePodcastRadio) -> Unit,
    vm: PodcastDiscoverViewModel
) {
    if (state.categories.isNotEmpty()) item(key = "podcast-categories") {
        PodcastCategoryRow(state.categories, state.categoryId, vm::selectCategory)
    }
    // 推荐不分类，选了分类以后就不显示
    if (state.categoryId == null && state.recommended.isNotEmpty()) {
        item(key = "podcast-recommended-title") { PodcastSectionTitle(CoreCommonR.string.podcast_recommended) }
        item(key = "podcast-recommended") { PodcastShelf(state.recommended, open) }
    }
    item(key = "podcast-hot-title") { PodcastSectionTitle(CoreCommonR.string.podcast_hot) }
    items(hot.items, key = { "podcast:${it.id}" }, contentType = { "podcast" }) { radio ->
        PodcastRadioRow(radio, offlineMode = false, { open(radio) })
    }
    val error = hot.error
    when {
        error != null -> item(key = "podcast-error") { PodcastError(error.asString(), vm::retryHot) }
        !state.opened || hot.loading && !(hot.refreshing && hot.items.isNotEmpty()) -> item(key = "podcast-loading") { PodcastLoading() }
        hot.hasMore -> item(key = "podcast-more:${hot.items.size}") { LaunchedEffect(hot.items.size) { vm.loadMoreHot() } }
        hot.items.isEmpty() -> podcastMessage(CoreCommonR.string.home_section_empty)
    }
}

/** 搜到的播客横着排成一排，单集紧跟在下面，不用先翻过整屏的播客 */
@Composable
private fun PodcastSearchResults(vm: PodcastDiscoverViewModel, listState: LazyListState, modifier: Modifier) {
    val search by vm.search.collectAsStateWithLifecycle()
    val programs by vm.foundPrograms.collectAsStateWithLifecycle()
    val resumePositions by vm.resumePositions.collectAsStateWithLifecycle()
    val current by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val sounding by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    val playingId = current?.takeIf { sounding && it.isPodcastEpisode() }?.id
    val opener = LocalPodcastOpener.current
    PodcastList(listState, modifier) {
        keepListTop()
        foundRadios(search, programs, vm::retrySearch) { opener?.open?.invoke(it) }
        if (programs.items.isNotEmpty()) {
            item(key = "podcast-episodes-title") { PodcastSectionTitle(CoreCommonR.string.podcast_episodes) }
            itemsIndexed(programs.items, key = { _, it -> "episode:${it.songId}" }, contentType = { _, _ -> "episode" }) { index, program ->
                // 正在放的那期位置一直在走，标着的只会是旧的
                PodcastProgramRow(program, resumePositions[program.songId].takeIf { program.songId != playingId }) {
                    opener?.let { playFrom(programs.items.map { found -> found.toSongItem() }, index, play = it.play) }
                }
            }
        }
        if (search.radios.isEmpty() && programs.items.isEmpty()) nothingFound(search, programs, vm)
        else morePrograms(programs, vm)
    }
}

private fun LazyListScope.foundRadios(
    search: PodcastSearchUiState,
    programs: PodcastListState<NeteasePodcastProgram>,
    onRetry: () -> Unit,
    open: (NeteasePodcastRadio) -> Unit
) {
    val error = search.error?.takeIf { programs.items.isNotEmpty() }
    val waiting = search.waitingForRadios && programs.items.isNotEmpty()
    if (search.radios.isEmpty() && error == null && !waiting) return
    item(key = "podcast-found-title") { PodcastSectionTitle(CoreCommonR.string.podcast_shows) }
    when {
        error != null -> item(key = "podcast-found-error") { PodcastError(error.asString(), onRetry) }
        waiting -> item(key = "podcast-found-loading") { PodcastLoading() }
        // 换了搜索词就从头看起，不留在上一次滑到的地方
        else -> item(key = "podcast-found:${search.found}") { PodcastShelf(search.radios, open) }
    }
}

private fun LazyListScope.nothingFound(
    search: PodcastSearchUiState,
    programs: PodcastListState<NeteasePodcastProgram>,
    vm: PodcastDiscoverViewModel
) {
    val error = search.error ?: programs.error
    when {
        search.searching || programs.loading -> item(key = "podcast-loading") { PodcastLoading() }
        error != null -> item(key = "podcast-error") { PodcastError(error.asString(), vm::retrySearch) }
        search.query.isNotBlank() -> podcastMessage(CoreCommonR.string.podcast_search_empty)
    }
}

private fun LazyListScope.morePrograms(programs: PodcastListState<NeteasePodcastProgram>, vm: PodcastDiscoverViewModel) {
    val error = programs.error
    when {
        error != null -> item(key = "podcast-error") { PodcastError(error.asString(), vm::retryFoundPrograms) }
        programs.loading -> item(key = "podcast-loading") { PodcastLoading() }
        programs.hasMore -> item(key = "podcast-more:${programs.items.size}") { LaunchedEffect(programs.items.size) { vm.loadMoreFoundPrograms() } }
    }
}

@Composable
private fun PodcastCategoryRow(categories: List<NeteasePodcastCategory>, selected: Long?, onSelect: (Long?) -> Unit) {
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.reachScreenEdges(state)
    ) {
        item(key = "all") { NeriChoiceChip(selected == null, { onSelect(null) }, stringResource(CoreCommonR.string.podcast_all_categories)) }
        items(categories, key = { it.id }) { category ->
            NeriChoiceChip(selected == category.id, { onSelect(category.id) }, category.name)
        }
    }
}

/**
 * 列表左右各留了 8 dp。横着滑的一排要占满整个宽度，滑出去的卡片才不会在屏幕边缘前被切掉。
 * 大屏幕上两边还留着空，滑出去的那头淡出，不切成一条直边
 */
@Composable
private fun Modifier.reachScreenEdges(state: LazyListState): Modifier = layout { measurable, constraints ->
    val inset = PodcastListInset.roundToPx()
    val width = constraints.maxWidth + inset * 2
    val row = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, row.height) { row.place(-inset, 0) }
}.then(
    if (currentWindowWidthDp() < 720.dp) Modifier
    else Modifier.exploreHorizontalEdgeFade(state.canScrollBackward, state.canScrollForward)
)

/** 推荐和搜到的播客，左右滑到屏幕边 */
@Composable
private fun PodcastShelf(radios: List<NeteasePodcastRadio>, open: (NeteasePodcastRadio) -> Unit) {
    val state = rememberLazyListState()
    PodcastStrip(radios, offlineMode = false, PaddingValues(horizontal = 16.dp), Modifier.reachScreenEdges(state), state, open)
}

/** 一排横着滑的播客封面 */
@Composable
internal fun PodcastStrip(
    radios: List<NeteasePodcastRadio>,
    offlineMode: Boolean,
    padding: PaddingValues,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    onOpen: (NeteasePodcastRadio) -> Unit
) {
    val cardWidth = homeShelfCardWidth(currentWindowWidthDp())
    LazyRow(
        state = state,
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
    color = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }
)

@Composable
internal fun PodcastLoading() = Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
    CircularProgressIndicator()
}
