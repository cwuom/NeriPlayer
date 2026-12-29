package moe.ouom.neriplayer.ui.bigscreen.home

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
import moe.ouom.neriplayer.ui.screen.tab.home.isPodcastContinueEntry
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.toBigSong
import moe.ouom.neriplayer.ui.bigscreen.collection.uniqueSongKeys
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigCoverCard
import moe.ouom.neriplayer.ui.bigscreen.component.BigLoading
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.bigscreen.component.BigNotice
import moe.ouom.neriplayer.ui.bigscreen.component.BigRetryMore
import moe.ouom.neriplayer.ui.bigscreen.component.BigSectionSpec
import moe.ouom.neriplayer.ui.bigscreen.component.BigShelf
import moe.ouom.neriplayer.ui.bigscreen.component.bigScrollSection
import moe.ouom.neriplayer.ui.bigscreen.component.nearEnd
import moe.ouom.neriplayer.ui.bigscreen.component.rememberBigPaging
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryCard
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryItem
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibrarySection
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab
import moe.ouom.neriplayer.ui.bigscreen.library.rememberBigLibraryContent
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModButtons
import moe.ouom.neriplayer.ui.bigscreen.mod.rememberBigModButtons
import moe.ouom.neriplayer.ui.bigscreen.search.BigSearchResult
import moe.ouom.neriplayer.ui.bigscreen.search.bigModResults
import moe.ouom.neriplayer.ui.bigscreen.shell.BigAppState
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.bigscreen.shell.bigCollectionOf
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.tab.home.HomeModSection
import moe.ouom.neriplayer.ui.screen.tab.home.InternationalHomeEntry
import moe.ouom.neriplayer.ui.screen.tab.home.InternationalHomeShelf
import moe.ouom.neriplayer.ui.screen.tab.home.buildInternationalHomeShelves
import moe.ouom.neriplayer.ui.screen.tab.home.rememberShownHomeMods
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastShelfState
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
internal sealed interface BigHomeShelf {
    val key: String

    class Collections(override val key: String, val title: BigShelfTitle, val items: List<BigCollection>, val subtitles: List<String?>) : BigHomeShelf
    class SongRow(override val key: String, val title: BigShelfTitle, val songs: List<SongItem>, val videos: List<BiliVideoItem>? = null) : BigHomeShelf
    class Mixed(override val key: String, val title: BigShelfTitle, val shelf: InternationalHomeShelf) : BigHomeShelf
}

/** 内置分区用字符串资源，YouTube 的分区名由它自己给 */
internal class BigShelfTitle(@StringRes val res: Int = 0, val text: String = "")

@Composable
private fun BigShelfTitle.asText(): String = if (res != 0) stringResource(res) else text

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BigHomePage(state: BigAppState, header: (@Composable () -> Unit)?) {
    val usage = state.usage
    val modules = state.modules
    val screen = LocalBigScreen.current
    val application = screen.context.applicationContext as Application
    val offline = screen.offlineMode
    val vm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(application, initialOfflineMode = offline) } })
    LaunchedEffect(vm, offline) { vm.setOfflineMode(offline) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(vm, ui.biliMusicHomeEnabled, offline) {
        if (ui.biliMusicHomeEnabled && !offline) vm.loadBiliMusicHome()
    }
    val recents = remember(usage, modules, screen.context, state.podcastEnabled) {
        if (modules.showContinue) bigRecentShelf(usage.entries, screen.context, state.podcastEnabled) else null
    }
    val online = remember(ui, modules, offline, state.podcastEnabled) {
        if (offline) emptyList() else bigOnlineShelves(ui, modules, state.podcastEnabled)
    }
    val library = rememberBigHomeLibrary(offline)
    val mods = rememberBigModShelves(offline)
    val buttons = rememberBigModButtons(ModBars.HOME)
    val loading = !offline && online.isEmpty() && ui.isLoadingFeed()
    var failedBefore by remember { mutableStateOf(false) }
    // 重试期间还显示这块，按钮不消失，焦点就不会跑掉
    val failed = online.isEmpty() && (!loading || failedBefore)
    LaunchedEffect(failed) { failedBefore = failed }
    val retry = { if (!loading) ui.refresh(vm) }
    if (header == null && failed && recents == null && library.isEmpty() && mods.isEmpty() && buttons.isEmpty()) return BigHomeEmpty(offline, loading, ui, onRetry = retry)
    val listState = rememberLazyListState()
    val more = ui.continuation(vm, shown = online.isNotEmpty())
    val paging = rememberBigPaging("home", online.size, more, listState::nearEnd)
    val top = with(LocalDensity.current) { BigMetrics.top.toPx() }
    CompositionLocalProvider(LocalBringIntoViewSpec provides remember(top) { BigSectionSpec(top) }) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = BigMetrics.top, bottom = 4.dp),
            // 至少和顶上留的一样高，不然一排推到最上面时会露出上一排的边
            verticalArrangement = Arrangement.spacedBy(maxOf(6.dp, BigMetrics.top))
        ) {
            if (header != null) item(key = "header") { header() }
            if (buttons.isNotEmpty()) item(key = "mod_buttons") {
                BigModButtons(buttons, Modifier.bigScrollSection().padding(horizontal = BigMetrics.edge, vertical = 6.dp))
            }
            if (recents != null) item(key = recents.key) { BigHomeShelfRow(recents) }
            // 自己的歌单和专辑排在在线推荐前面：推荐后到时接在下面，不会把正在看的一排顶走
            if (library.isNotEmpty()) item(key = "library") { BigLibraryShelf(library) }
            items(mods, key = { it.key }) { BigHomeShelfRow(it) }
            itemsIndexed(online, key = { _, shelf -> shelf.key }) { index, shelf -> BigHomeShelfRow(shelf, with(paging) { Modifier.landing(index) }) }
            if (paging.stalled && more.available) item(key = "retry_more") {
                BigRetryMore(paging, online.size, more, Modifier.bigScrollSection().padding(start = BigMetrics.edge - 10.dp, bottom = 16.dp))
            }
            if (loading && !failed && modules.wantsOnline(ui.internationalizationEnabled)) item(key = "loading") { BigLoading(Modifier.height(180.dp)) }
            if (failed && !offline && modules.wantsOnline(ui.internationalizationEnabled)) item(key = "failed") { BigHomeEmpty(offline = false, loading, ui, Modifier.height(260.dp), retry) }
        }
    }
}

private fun HomeUiState.refresh(vm: HomeViewModel) = when {
    !internationalizationEnabled -> vm.refreshNeteaseHome()
    youTubeHomeLoadMoreError != null -> vm.retryYouTubeHomeContinuation()
    else -> vm.refreshYtMusicHome()
}

/** YouTube 的推荐分好几次给，后面几次没取到时前面的照样看，在最下面重试 */
private fun HomeUiState.continuation(vm: HomeViewModel, shown: Boolean) = BigMore(
    available = shown && internationalizationEnabled && (loadingMoreYouTubeHome || youTubeHomeLoadMoreError != null),
    loading = ytMusicHomeShelves.loading || loadingMoreYouTubeHome,
    load = vm::retryYouTubeHomeContinuation,
    error = youTubeHomeLoadMoreError
)

/** 有歌的本地歌单在前，再接本机专辑 */
@Composable
internal fun rememberBigHomeLibrary(offline: Boolean): List<BigLibraryItem> {
    val playlists = rememberBigLibraryContent(BigLibrarySection("home:playlists", BigLibraryTab.Playlists), offline).items
    val albums = rememberBigLibraryContent(BigLibrarySection("home:albums", BigLibraryTab.Albums), offline).items
    return (playlists.filter { it.subtitle != null } + albums).take(LibraryLimit)
}

/** 模组放在首页的推荐，用户自己装的，所以排在平台的推荐前面 */
@Composable
private fun rememberBigModShelves(offline: Boolean): List<BigHomeShelf> {
    val sections = LocalSongMenuMods.current?.let { rememberShownHomeMods(offline, it) } ?: return emptyList()
    return remember(sections) { sections.mapNotNull(::bigModShelf) }
}

internal fun bigModShelf(section: HomeModSection): BigHomeShelf? {
    val title = BigShelfTitle(text = section.title)
    val songs = section.content.songs.take(ShelfLimit)
    if (songs.isNotEmpty()) return BigHomeShelf.SongRow(section.key, title, songs)
    // 歌手在大屏幕上没有自己的卡片，和搜索结果里一样不列
    val lists = bigModResults(section.content.items).filterIsInstance<BigSearchResult.Collection>().distinctBy { it.collection.key }.take(ShelfLimit)
    return if (lists.isEmpty()) null else BigHomeShelf.Collections(section.key, title, lists.map { it.collection }, lists.map { it.subtitle })
}

@Composable
private fun BigLibraryShelf(items: List<BigLibraryItem>) = BigShelf(stringResource(AppR.string.nav_library)) {
    items(items, key = { it.collection.key }) { item -> BigLibraryCard(item, focusKey = "library/${item.collection.key}") }
}

@Composable
private fun BigHomeEmpty(offline: Boolean, retrying: Boolean, ui: HomeUiState, modifier: Modifier = Modifier.fillMaxSize(), onRetry: () -> Unit) {
    val latest = ui.firstFeedError()
    var error by remember { mutableStateOf(latest) }
    if (!retrying) error = latest
    BigNotice(
        title = stringResource(if (error != null) AppR.string.home_feed_failed_title else AppR.string.home_feed_empty_title),
        message = if (offline) stringResource(CoreCommonR.string.home_offline_no_continue) else error?.asString(),
        icon = Icons.Rounded.MusicNote,
        busy = retrying,
        modifier = modifier,
        action = { if (!offline) BigButton(stringResource(AppR.string.home_feed_retry), onRetry, focusKey = "retry") }
    )
}

@Composable
private fun BigHomeShelfRow(shelf: BigHomeShelf, modifier: Modifier = Modifier) {
    val screen = LocalBigScreen.current
    when (shelf) {
        is BigHomeShelf.Collections -> BigShelf(shelf.title.asText(), modifier) {
            itemsIndexed(shelf.items, key = { _, item -> item.key }) { index, item ->
                BigCollectionCard(item, shelf.subtitles[index], focusKey = "${shelf.key}/${item.key}", onClick = { screen.open(item) })
            }
        }
        is BigHomeShelf.SongRow -> BigSongShelf(shelf, modifier)
        is BigHomeShelf.Mixed -> BigMixedShelf(shelf, modifier)
    }
}

/** 本地歌单的封面要从里面的歌去找，别的直接用平台给的 */
@Composable
internal fun BigCollectionCard(collection: BigCollection, subtitle: String?, focusKey: String, onClick: () -> Unit) = BigCoverCard(
    title = collection.title,
    subtitle = subtitle,
    coverUrl = collection.coverUrl,
    focusKey = focusKey,
    icon = if (collection is BigCollection.LocalArtist) Icons.Rounded.Person else Icons.AutoMirrored.Rounded.QueueMusic,
    onClick = onClick
)

@Composable
private fun BigSongShelf(shelf: BigHomeShelf.SongRow, modifier: Modifier) {
    val screen = LocalBigScreen.current
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val keys = remember(shelf.songs) { uniqueSongKeys(shelf.songs) }
    BigShelf(shelf.title.asText(), modifier) {
        itemsIndexed(shelf.songs, key = { index, _ -> keys[index] }) { index, song ->
            BigCoverCard(
                title = song.displayName(),
                subtitle = song.displayArtist(),
                coverUrl = rememberOnlineSongRowCoverUrl(song, downloads),
                focusKey = "${shelf.key}/${keys[index]}",
                onClick = { if (shelf.videos != null) screen.playBili(shelf.videos, index) else screen.play(shelf.songs, index) },
                onLongClick = { screen.showSongMenu(song) }
            )
        }
    }
}

@Composable
private fun BigMixedShelf(shelf: BigHomeShelf.Mixed, modifier: Modifier) {
    val screen = LocalBigScreen.current
    val entries = remember(shelf) { shelf.shelf.entries.filter { it !is InternationalHomeEntry.Artist } }
    BigShelf(shelf.title.asText(), modifier) {
        itemsIndexed(entries, key = { index, _ -> "${shelf.key}/$index" }) { index, entry ->
            BigCoverCard(
                title = entry.item.title,
                subtitle = entry.item.subtitle,
                coverUrl = entry.item.coverUrl,
                focusKey = "${shelf.key}/$index",
                onClick = {
                    when (entry) {
                        is InternationalHomeEntry.Track -> screen.play(shelf.shelf.songs, entry.queueIndex)
                        is InternationalHomeEntry.Collection -> screen.open(BigCollection.YouTube(entry.playlist))
                        is InternationalHomeEntry.Artist -> Unit
                    }
                },
                onLongClick = (entry as? InternationalHomeEntry.Track)?.let { { screen.showSongMenu(it.song) } }
            )
        }
    }
}

internal fun bigRecentShelf(entries: List<UsageEntry>, context: Context?, podcastEnabled: Boolean = true): BigHomeShelf? {
    val shown = if (podcastEnabled) entries else entries.filterNot(::isPodcastContinueEntry)
    val items = shown.asSequence().take(ContinueLimit).mapNotNull { bigCollectionOf(it, context) }.distinctBy { it.key }.toList()
    if (items.isEmpty()) return null
    return BigHomeShelf.Collections("continue", BigShelfTitle(CoreCommonR.string.library_recent_played), items, items.map { null })
}

/** 顺序和手机首页一致：先看用户排好的大模块，国际版直接用 YouTube 给的分区 */
internal fun bigOnlineShelves(ui: HomeUiState, modules: BigHomeModules, podcastEnabled: Boolean = true): List<BigHomeShelf> {
    if (ui.internationalizationEnabled) {
        if (!modules.showInternationalFeed) return emptyList()
        return buildInternationalHomeShelves(ui.ytMusicHomeShelves.items)
            .filter { shelf -> shelf.entries.any { it !is InternationalHomeEntry.Artist } }
            .map { BigHomeShelf.Mixed(it.key, BigShelfTitle(text = it.title), it) }
    }
    return ui.layout.majorOrder.filter { it in modules.visible }.flatMap { module ->
        when (module) {
            HomeMajorSectionIds.TRENDING -> bigTrendingShelves(ui)
            HomeMajorSectionIds.RADAR -> bigRadarShelves(ui)
            HomeMajorSectionIds.RECOMMENDED -> bigRecommendedShelves(ui)
            HomeMajorSectionIds.PODCAST -> if (podcastEnabled) ui.podcastShelves.mapNotNull(::bigPodcastShelf) else emptyList()
            HomeMajorSectionIds.BILIBILI -> if (ui.biliMusicHomeEnabled) bigBiliShelves(ui) else emptyList()
            else -> emptyList()
        }
    }
}

private fun bigTrendingShelves(ui: HomeUiState): List<BigHomeShelf> =
    resolveVisibleHomeSubSectionIds(HomeTrendingSubSectionIds.DEFAULT_ORDER, ui.layout.trendingOrder, ui.layout.trendingHidden)
        .mapNotNull { id -> ui.trendingSongSections.firstOrNull { it.source == HomeSectionIdMapping.trendingSourceOf(id) } }
        .mapNotNull(::bigNeteaseSongShelf)

private fun bigRadarShelves(ui: HomeUiState): List<BigHomeShelf> =
    resolveVisibleHomeSubSectionIds(HomeRadarSubSectionIds.DEFAULT_ORDER, ui.layout.radarOrder, ui.layout.radarHidden).mapNotNull { id ->
        if (id == HomeRadarSubSectionIds.RADAR_PLAYLISTS) bigRadarPlaylists(ui.radarPlaylists)
        else ui.radarSongSections.firstOrNull { it.source == HomeSectionIdMapping.radarSourceOf(id) }?.let(::bigNeteaseSongShelf)
    }

private fun bigRecommendedShelves(ui: HomeUiState): List<BigHomeShelf> = orderHomePlaylistSections(
    ui.playlistSections, HomeRecommendedSubSectionIds.DEFAULT_ORDER, ui.layout.recommendedOrder, ui.layout.recommendedHidden
).mapNotNull(::bigNeteasePlaylistShelf)

private fun bigNeteaseSongShelf(state: HomeNeteaseSongSectionState): BigHomeShelf? = state.section.items
    .takeIf { it.isNotEmpty() && !state.section.hidden }
    ?.let { BigHomeShelf.SongRow("song:${state.source.name}", BigShelfTitle(state.source.titleRes), it.take(ShelfLimit)) }

private fun bigNeteasePlaylistShelf(state: HomeNeteasePlaylistSectionState): BigHomeShelf? = state.section.items
    .takeIf { it.isNotEmpty() && !state.section.hidden }
    ?.let { neteaseShelf("list:${state.source.name}", state.source.titleRes, it) }

private fun bigRadarPlaylists(section: HomeSectionState<PlaylistSummary>): BigHomeShelf? =
    section.items.takeIf { it.isNotEmpty() && !section.hidden }?.let { neteaseShelf("list:radar", CoreCommonR.string.recommend_radar, it) }

private fun neteaseShelf(key: String, title: Int, playlists: List<PlaylistSummary>): BigHomeShelf {
    val items = playlists.distinctBy { it.id }.take(ShelfLimit).map(BigCollection::Netease)
    return BigHomeShelf.Collections(key, BigShelfTitle(title), items, items.map { null })
}

/** 分区在电视和车机上没有页面可以打开，只留播客本身 */
private val HomeUiState.podcastShelves get() = podcastSections.filterIsInstance<HomePodcastShelfState>()

private fun bigPodcastShelf(state: HomePodcastShelfState): BigHomeShelf? {
    val items = state.section.items.take(ShelfLimit).map(BigCollection::Podcast)
    if (items.isEmpty()) return null
    return BigHomeShelf.Collections("podcast:${state.source.name}", BigShelfTitle(state.source.titleRes), items, items.map { null })
}

private fun bigBiliShelves(ui: HomeUiState): List<BigHomeShelf> = buildList {
    val rank = ui.biliMusicRank.songs.toPlayableRankVideoItems()
    if (rank.isNotEmpty()) add(biliShelf("bili:rank", CoreCommonR.string.home_bili_music_rank, rank))
    val hot = ui.biliMusicHot.items.mapNotNull { it.toPlayableBiliVideoItem() }
    if (hot.isNotEmpty()) add(biliShelf("bili:hot", CoreCommonR.string.home_bili_music_hot, hot))
}

private fun biliShelf(key: String, title: Int, videos: List<BiliVideoItem>): BigHomeShelf =
    BigHomeShelf.SongRow(key, BigShelfTitle(title), videos.map(BiliVideoItem::toBigSong), videos)

internal fun HomeUiState.isLoadingFeed(): Boolean = !homeSourceReady ||
    if (internationalizationEnabled) ytMusicHomeShelves.loading || loadingMoreYouTubeHome
    else playlistSections.any { it.section.loading } || trendingSongSections.any { it.section.loading } ||
        radarSongSections.any { it.section.loading } || radarPlaylists.loading || podcastShelves.any { it.section.loading } ||
        biliMusicHomeEnabled && (biliMusicRank.loading || biliMusicHot.loading)

internal fun HomeUiState.firstFeedError(): UiText? = if (internationalizationEnabled) youTubeHomeLoadMoreError ?: ytMusicHomeShelves.error else
    playlistSections.firstNotNullOfOrNull { it.section.error }
        ?: trendingSongSections.firstNotNullOfOrNull { it.section.error }
        ?: podcastShelves.firstNotNullOfOrNull { it.section.error }
        ?: biliMusicRank.error
