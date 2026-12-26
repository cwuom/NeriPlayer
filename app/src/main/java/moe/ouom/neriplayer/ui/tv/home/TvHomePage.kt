package moe.ouom.neriplayer.ui.tv.home

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.music.toPlayableBiliVideoItem
import moe.ouom.neriplayer.data.model.bilibili.music.toPlayableRankVideoItems
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRadarSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRecommendedSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeTrendingSubSectionIds
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.tab.home.InternationalHomeEntry
import moe.ouom.neriplayer.ui.screen.tab.home.InternationalHomeShelf
import moe.ouom.neriplayer.ui.screen.tab.home.buildInternationalHomeShelves
import moe.ouom.neriplayer.ui.tv.collection.TvCollection
import moe.ouom.neriplayer.ui.tv.collection.toTvSong
import moe.ouom.neriplayer.ui.tv.collection.uniqueSongKeys
import moe.ouom.neriplayer.ui.tv.component.TvButton
import moe.ouom.neriplayer.ui.tv.component.TvCoverCard
import moe.ouom.neriplayer.ui.tv.component.TvLoading
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvMore
import moe.ouom.neriplayer.ui.tv.component.TvNotice
import moe.ouom.neriplayer.ui.tv.component.TvRetryMore
import moe.ouom.neriplayer.ui.tv.component.TvSectionSpec
import moe.ouom.neriplayer.ui.tv.component.TvShelf
import moe.ouom.neriplayer.ui.tv.component.nearEnd
import moe.ouom.neriplayer.ui.tv.component.rememberTvPaging
import moe.ouom.neriplayer.ui.tv.component.tvScrollSection
import moe.ouom.neriplayer.ui.tv.library.TvLibraryCard
import moe.ouom.neriplayer.ui.tv.library.TvLibraryItem
import moe.ouom.neriplayer.ui.tv.library.TvLibrarySection
import moe.ouom.neriplayer.ui.tv.library.TvLibraryTab
import moe.ouom.neriplayer.ui.tv.library.rememberTvLibraryContent
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvAppState
import moe.ouom.neriplayer.ui.tv.shell.tvCollectionOf
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteasePlaylistSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteaseSongSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionIdMapping
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.orderHomePlaylistSections
import moe.ouom.neriplayer.ui.viewmodel.tab.resolveVisibleHomeSubSectionIds

private const val ContinueLimit = 20
private const val ShelfLimit = 40
private const val LibraryLimit = 24

/** 首页的一排：歌单卡片，或者能直接播放的歌 */
internal sealed interface TvHomeShelf {
    val key: String

    class Collections(override val key: String, val title: TvShelfTitle, val items: List<TvCollection>, val subtitles: List<String?>) : TvHomeShelf
    class SongRow(override val key: String, val title: TvShelfTitle, val songs: List<SongItem>, val videos: List<BiliVideoItem>? = null) : TvHomeShelf
    class Mixed(override val key: String, val title: TvShelfTitle, val shelf: InternationalHomeShelf) : TvHomeShelf
}

/** 用户在首页设置里留着的大模块；国际版首页另有一套开关 */
@Immutable
internal data class TvHomeModules(
    val showContinue: Boolean = true,
    val visible: Set<String> = HomeMajorSectionIds.DEFAULT_ORDER.toSet(),
    val showInternationalFeed: Boolean = true
) {
    /** 在线推荐全关掉时不去提示加载失败 */
    fun wantsOnline(international: Boolean): Boolean = if (international) showInternationalFeed else visible.isNotEmpty()
}

/** 内置分区用字符串资源，YouTube 的分区名由它自己给 */
internal class TvShelfTitle(@StringRes val res: Int = 0, val text: String = "")

@Composable
private fun TvShelfTitle.asText(): String = if (res != 0) stringResource(res) else text

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvHomePage(state: TvAppState, hero: Boolean = true) {
    val usage = state.usage
    val modules = state.modules
    val tv = LocalTv.current
    val application = tv.context.applicationContext as Application
    val offline = tv.offlineMode
    val vm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(application, initialOfflineMode = offline) } })
    LaunchedEffect(vm, offline) { vm.setOfflineMode(offline) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(vm, ui.biliMusicHomeEnabled, offline) {
        if (ui.biliMusicHomeEnabled && !offline) vm.loadBiliMusicHome()
    }
    val recents = remember(usage, modules, tv.context) { if (modules.showContinue) tvRecentShelf(usage.entries, tv.context) else null }
    val online = remember(ui, modules, offline) { if (offline) emptyList() else tvOnlineShelves(ui, modules) }
    val library = rememberTvHomeLibrary(offline)
    val loading = !offline && online.isEmpty() && ui.isLoadingFeed()
    var failedBefore by remember { mutableStateOf(false) }
    // 重试期间还显示这块，按钮不消失，焦点就不会跑掉
    val failed = online.isEmpty() && (!loading || failedBefore)
    LaunchedEffect(failed) { failedBefore = failed }
    val retry = { if (!loading) ui.refresh(vm) }
    if (!hero && failed && recents == null && library.isEmpty()) return TvHomeEmpty(offline, loading, ui, onRetry = retry)
    val listState = rememberLazyListState()
    val more = ui.continuation(vm, shown = online.isNotEmpty())
    val paging = rememberTvPaging("home", online.size, more, listState::nearEnd)
    val top = with(LocalDensity.current) { TvMetrics.top.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides remember(top) { TvSectionSpec(top) }) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = TvMetrics.top, bottom = 4.dp),
            // 至少和顶上留的一样高，不然一排推到最上面时会露出上一排的边
            verticalArrangement = Arrangement.spacedBy(maxOf(6.dp, TvMetrics.top))
        ) {
            if (hero) item(key = "hero") { TvHomeHero(state.visual.song, state.visual.displayCoverUrl) }
            if (recents != null) item(key = recents.key) { TvHomeShelfRow(recents) }
            // 自己的歌单和专辑排在在线推荐前面：推荐后到时接在下面，不会把正在看的一排顶走
            if (library.isNotEmpty()) item(key = "library") { TvLibraryShelf(library) }
            itemsIndexed(online, key = { _, shelf -> shelf.key }) { index, shelf -> TvHomeShelfRow(shelf, with(paging) { Modifier.landing(index) }) }
            if (paging.stalled && more.available) item(key = "retry_more") {
                TvRetryMore(paging, online.size, more, Modifier.tvScrollSection().padding(start = TvMetrics.edge - 10.dp, bottom = 16.dp))
            }
            if (loading && !failed && modules.wantsOnline(ui.internationalizationEnabled)) item(key = "loading") { TvLoading(Modifier.height(180.dp)) }
            if (failed && !offline && modules.wantsOnline(ui.internationalizationEnabled)) item(key = "failed") { TvHomeEmpty(offline = false, loading, ui, Modifier.height(260.dp), retry) }
        }
    }
}

private fun HomeUiState.refresh(vm: HomeViewModel) = when {
    !internationalizationEnabled -> vm.refreshNeteaseHome()
    youTubeHomeLoadMoreError != null -> vm.retryYouTubeHomeContinuation()
    else -> vm.refreshYtMusicHome()
}

/** YouTube 的推荐分好几次给，后面几次没取到时前面的照样看，在最下面重试 */
private fun HomeUiState.continuation(vm: HomeViewModel, shown: Boolean) = TvMore(
    available = shown && internationalizationEnabled && (loadingMoreYouTubeHome || youTubeHomeLoadMoreError != null),
    loading = ytMusicHomeShelves.loading || loadingMoreYouTubeHome,
    load = vm::retryYouTubeHomeContinuation,
    error = youTubeHomeLoadMoreError
)

/** 有歌的本地歌单在前，再接本机专辑 */
@Composable
private fun rememberTvHomeLibrary(offline: Boolean): List<TvLibraryItem> {
    val playlists = rememberTvLibraryContent(TvLibrarySection("home:playlists", TvLibraryTab.Playlists), offline).items
    val albums = rememberTvLibraryContent(TvLibrarySection("home:albums", TvLibraryTab.Albums), offline).items
    return (playlists.filter { it.subtitle != null } + albums).take(LibraryLimit)
}

@Composable
private fun TvLibraryShelf(items: List<TvLibraryItem>) = TvShelf(stringResource(AppR.string.nav_library)) {
    items(items, key = { it.collection.key }) { item -> TvLibraryCard(item, focusKey = "library/${item.collection.key}") }
}

@Composable
private fun TvHomeEmpty(offline: Boolean, retrying: Boolean, ui: HomeUiState, modifier: Modifier = Modifier.fillMaxSize(), onRetry: () -> Unit) {
    val latest = ui.firstFeedError()
    var error by remember { mutableStateOf(latest) }
    if (!retrying) error = latest
    TvNotice(
        title = stringResource(if (error != null) AppR.string.home_feed_failed_title else AppR.string.home_feed_empty_title),
        message = if (offline) stringResource(CoreCommonR.string.home_offline_no_continue) else error?.asString(),
        icon = Icons.Rounded.MusicNote,
        busy = retrying,
        modifier = modifier,
        action = { if (!offline) TvButton(stringResource(AppR.string.home_feed_retry), onRetry, focusKey = "retry") }
    )
}

@Composable
private fun TvHomeShelfRow(shelf: TvHomeShelf, modifier: Modifier = Modifier) {
    val tv = LocalTv.current
    when (shelf) {
        is TvHomeShelf.Collections -> TvShelf(shelf.title.asText(), modifier) {
            itemsIndexed(shelf.items, key = { _, item -> item.key }) { index, item ->
                TvCollectionCard(item, shelf.subtitles[index], focusKey = "${shelf.key}/${item.key}", onClick = { tv.open(item) })
            }
        }
        is TvHomeShelf.SongRow -> TvSongShelf(shelf, modifier)
        is TvHomeShelf.Mixed -> TvMixedShelf(shelf, modifier)
    }
}

/** 本地歌单的封面要从里面的歌去找，别的直接用平台给的 */
@Composable
internal fun TvCollectionCard(collection: TvCollection, subtitle: String?, focusKey: String, onClick: () -> Unit) = TvCoverCard(
    title = collection.title,
    subtitle = subtitle,
    coverUrl = collection.coverUrl,
    focusKey = focusKey,
    icon = if (collection is TvCollection.LocalArtist) Icons.Rounded.Person else Icons.AutoMirrored.Rounded.QueueMusic,
    onClick = onClick
)

@Composable
private fun TvSongShelf(shelf: TvHomeShelf.SongRow, modifier: Modifier) {
    val tv = LocalTv.current
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val keys = remember(shelf.songs) { uniqueSongKeys(shelf.songs) }
    TvShelf(shelf.title.asText(), modifier) {
        itemsIndexed(shelf.songs, key = { index, _ -> keys[index] }) { index, song ->
            TvCoverCard(
                title = song.displayName(),
                subtitle = song.displayArtist(),
                coverUrl = rememberOnlineSongRowCoverUrl(song, downloads),
                focusKey = "${shelf.key}/${keys[index]}",
                onClick = { if (shelf.videos != null) tv.playBili(shelf.videos, index) else tv.play(shelf.songs, index) },
                onLongClick = { tv.showSongMenu(song) }
            )
        }
    }
}

@Composable
private fun TvMixedShelf(shelf: TvHomeShelf.Mixed, modifier: Modifier) {
    val tv = LocalTv.current
    val entries = remember(shelf) { shelf.shelf.entries.filter { it !is InternationalHomeEntry.Artist } }
    TvShelf(shelf.title.asText(), modifier) {
        itemsIndexed(entries, key = { index, _ -> "${shelf.key}/$index" }) { index, entry ->
            TvCoverCard(
                title = entry.item.title,
                subtitle = entry.item.subtitle,
                coverUrl = entry.item.coverUrl,
                focusKey = "${shelf.key}/$index",
                onClick = {
                    when (entry) {
                        is InternationalHomeEntry.Track -> tv.play(shelf.shelf.songs, entry.queueIndex)
                        is InternationalHomeEntry.Collection -> tv.open(TvCollection.YouTube(entry.playlist))
                        is InternationalHomeEntry.Artist -> Unit
                    }
                },
                onLongClick = (entry as? InternationalHomeEntry.Track)?.let { { tv.showSongMenu(it.song) } }
            )
        }
    }
}

internal fun tvRecentShelf(entries: List<UsageEntry>, context: Context?): TvHomeShelf? {
    val items = entries.asSequence().take(ContinueLimit).mapNotNull { tvCollectionOf(it, context) }.distinctBy { it.key }.toList()
    if (items.isEmpty()) return null
    return TvHomeShelf.Collections("continue", TvShelfTitle(CoreCommonR.string.player_continue), items, items.map { null })
}

/** 顺序和手机首页一致：先看用户排好的大模块，国际版直接用 YouTube 给的分区 */
internal fun tvOnlineShelves(ui: HomeUiState, modules: TvHomeModules): List<TvHomeShelf> {
    if (ui.internationalizationEnabled) {
        if (!modules.showInternationalFeed) return emptyList()
        return buildInternationalHomeShelves(ui.ytMusicHomeShelves.items)
            .filter { shelf -> shelf.entries.any { it !is InternationalHomeEntry.Artist } }
            .map { TvHomeShelf.Mixed(it.key, TvShelfTitle(text = it.title), it) }
    }
    return ui.layout.majorOrder.filter { it in modules.visible }.flatMap { module ->
        when (module) {
            HomeMajorSectionIds.TRENDING -> tvTrendingShelves(ui)
            HomeMajorSectionIds.RADAR -> tvRadarShelves(ui)
            HomeMajorSectionIds.RECOMMENDED -> tvRecommendedShelves(ui)
            HomeMajorSectionIds.PODCAST -> ui.podcastSections.mapNotNull(::tvPodcastShelf)
            HomeMajorSectionIds.BILIBILI -> if (ui.biliMusicHomeEnabled) tvBiliShelves(ui) else emptyList()
            else -> emptyList()
        }
    }
}

private fun tvTrendingShelves(ui: HomeUiState): List<TvHomeShelf> =
    resolveVisibleHomeSubSectionIds(HomeTrendingSubSectionIds.DEFAULT_ORDER, ui.layout.trendingOrder, ui.layout.trendingHidden)
        .mapNotNull { id -> ui.trendingSongSections.firstOrNull { it.source == HomeSectionIdMapping.trendingSourceOf(id) } }
        .mapNotNull(::tvNeteaseSongShelf)

private fun tvRadarShelves(ui: HomeUiState): List<TvHomeShelf> =
    resolveVisibleHomeSubSectionIds(HomeRadarSubSectionIds.DEFAULT_ORDER, ui.layout.radarOrder, ui.layout.radarHidden).mapNotNull { id ->
        if (id == HomeRadarSubSectionIds.RADAR_PLAYLISTS) tvRadarPlaylists(ui.radarPlaylists)
        else ui.radarSongSections.firstOrNull { it.source == HomeSectionIdMapping.radarSourceOf(id) }?.let(::tvNeteaseSongShelf)
    }

private fun tvRecommendedShelves(ui: HomeUiState): List<TvHomeShelf> = orderHomePlaylistSections(
    ui.playlistSections, HomeRecommendedSubSectionIds.DEFAULT_ORDER, ui.layout.recommendedOrder, ui.layout.recommendedHidden
).mapNotNull(::tvNeteasePlaylistShelf)

private fun tvNeteaseSongShelf(state: HomeNeteaseSongSectionState): TvHomeShelf? = state.section.items
    .takeIf { it.isNotEmpty() && !state.section.hidden }
    ?.let { TvHomeShelf.SongRow("song:${state.source.name}", TvShelfTitle(state.source.titleRes), it.take(ShelfLimit)) }

private fun tvNeteasePlaylistShelf(state: HomeNeteasePlaylistSectionState): TvHomeShelf? = state.section.items
    .takeIf { it.isNotEmpty() && !state.section.hidden }
    ?.let { neteaseShelf("list:${state.source.name}", state.source.titleRes, it) }

private fun tvRadarPlaylists(section: HomeSectionState<PlaylistSummary>): TvHomeShelf? =
    section.items.takeIf { it.isNotEmpty() && !section.hidden }?.let { neteaseShelf("list:radar", CoreCommonR.string.recommend_radar, it) }

private fun neteaseShelf(key: String, title: Int, playlists: List<PlaylistSummary>): TvHomeShelf {
    val items = playlists.distinctBy { it.id }.take(ShelfLimit).map(TvCollection::Netease)
    return TvHomeShelf.Collections(key, TvShelfTitle(title), items, items.map { null })
}

private fun tvPodcastShelf(state: HomePodcastSectionState): TvHomeShelf? {
    val items = state.section.items.take(ShelfLimit).map(TvCollection::Podcast)
    if (items.isEmpty()) return null
    return TvHomeShelf.Collections("podcast:${state.source.name}", TvShelfTitle(state.source.titleRes), items, items.map { null })
}

private fun tvBiliShelves(ui: HomeUiState): List<TvHomeShelf> = buildList {
    val rank = ui.biliMusicRank.songs.toPlayableRankVideoItems()
    if (rank.isNotEmpty()) add(biliShelf("bili:rank", CoreCommonR.string.home_bili_music_rank, rank))
    val hot = ui.biliMusicHot.items.mapNotNull { it.toPlayableBiliVideoItem() }
    if (hot.isNotEmpty()) add(biliShelf("bili:hot", CoreCommonR.string.home_bili_music_hot, hot))
}

private fun biliShelf(key: String, title: Int, videos: List<BiliVideoItem>): TvHomeShelf =
    TvHomeShelf.SongRow(key, TvShelfTitle(title), videos.map(BiliVideoItem::toTvSong), videos)

internal fun HomeUiState.isLoadingFeed(): Boolean = !homeSourceReady ||
    if (internationalizationEnabled) ytMusicHomeShelves.loading || loadingMoreYouTubeHome
    else playlistSections.any { it.section.loading } || trendingSongSections.any { it.section.loading } ||
        radarSongSections.any { it.section.loading } || radarPlaylists.loading || podcastSections.any { it.section.loading } ||
        biliMusicHomeEnabled && (biliMusicRank.loading || biliMusicHot.loading)

internal fun HomeUiState.firstFeedError(): UiText? = if (internationalizationEnabled) youTubeHomeLoadMoreError ?: ytMusicHomeShelves.error else
    playlistSections.firstNotNullOfOrNull { it.section.error }
        ?: trendingSongSections.firstNotNullOfOrNull { it.section.error }
        ?: podcastSections.firstNotNullOfOrNull { it.section.error }
        ?: biliMusicRank.error
