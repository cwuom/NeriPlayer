package moe.ouom.neriplayer.ui.bigscreen.library

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.PlacedButton
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigArrivals
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigCoverCard
import moe.ouom.neriplayer.ui.bigscreen.component.BigLoading
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.bigscreen.component.BigNotice
import moe.ouom.neriplayer.ui.bigscreen.component.BigPane
import moe.ouom.neriplayer.ui.bigscreen.component.BigRetryMore
import moe.ouom.neriplayer.ui.bigscreen.component.BigSplitPage
import moe.ouom.neriplayer.ui.bigscreen.component.nearEnd
import moe.ouom.neriplayer.ui.bigscreen.component.rememberBigPaging
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModButtonRows
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModPane
import moe.ouom.neriplayer.ui.bigscreen.mod.rememberBigModButtons
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.region.rememberIsInternational
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.screen.mod.source.ModLibraryMethods
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModSources
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberMusicServerSearchEnabled

internal enum class BigLibraryTab(@param:StringRes val labelRes: Int, val icon: ImageVector) {
    Playlists(CoreCommonR.string.library_tab_local, Icons.AutoMirrored.Rounded.QueueMusic),
    Albums(CoreCommonR.string.artist_tab_albums, Icons.Rounded.Album),
    Artists(CoreCommonR.string.explore_search_type_artist, Icons.Rounded.Person),
    Folders(AppR.string.local_library_tab_folders, Icons.Rounded.Folder),
    Netease(CoreCommonR.string.library_tab_netease, Icons.Rounded.CloudQueue),
    YouTube(CoreCommonR.string.library_tab_youtube_music, Icons.Rounded.SmartDisplay),
    Bilibili(CoreCommonR.string.library_tab_bilibili, Icons.Rounded.LiveTv),
    Server(CoreCommonR.string.server_my_music, Icons.Rounded.Dns)
}

internal fun bigLibraryTabs(youtubeEnabled: Boolean, serverEnabled: Boolean, international: Boolean, localOnly: Boolean): List<BigLibraryTab> {
    val platforms = if (localOnly) emptyList() else if (international) listOf(BigLibraryTab.YouTube, BigLibraryTab.Netease, BigLibraryTab.Bilibili)
    else listOf(BigLibraryTab.Netease, BigLibraryTab.YouTube, BigLibraryTab.Bilibili)
    return listOf(BigLibraryTab.Playlists, BigLibraryTab.Albums, BigLibraryTab.Artists, BigLibraryTab.Folders) +
        platforms.filter { it != BigLibraryTab.YouTube || youtubeEnabled } + listOfNotNull(BigLibraryTab.Server.takeIf { serverEnabled })
}

/**
 * 模组占着的分类：音源的歌单，模组放进媒体库的页面，还有放在媒体库顶栏上的按钮
 *
 * 按钮能打开自己页面的各占一个分类，停上去就看得到；要交给脚本处理的放在最后一个分类里
 */
internal fun bigModSections(sources: List<ModSourceEntry>, buttons: List<PlacedButton>): List<BigLibrarySection> {
    val own = sources.mapNotNull { source ->
        val page = source.pageAt(ModBars.LIBRARY_TAB)
        BigLibrarySection("mod:${source.id}", mod = source, page = page, title = source.name, modIcon = source.icon).takeIf { page != null || source.answers("playlists") }
    }
    val shown = own.mapNotNullTo(HashSet()) { it.page?.encode() }
    val (pages, actions) = buttons.partition { it.button.page?.isNative == false }
    val placed = pages.map { ModPageLink(it.modId, requireNotNull(it.button.page)) to it.button }.filter { (link) -> shown.add(link.encode()) }
        .map { (link, button) -> BigLibrarySection("mod_page:${link.encode()}", page = link, title = button.title, modIcon = button.icon) }
    return own + placed + listOfNotNull(BigLibrarySection("mod_buttons", buttons = actions).takeIf { actions.isNotEmpty() })
}

/** 分类里的一项：内置的，或者模组的。[page] 不为空时内容由那个页面来画 */
@Immutable
internal data class BigLibrarySection(
    val key: String, val tab: BigLibraryTab? = null, val mod: ModSourceEntry? = null, val page: ModPageLink? = null,
    private val title: String = "", private val modIcon: ModIcon? = null, val buttons: List<PlacedButton> = emptyList()
) {
    val label: String @Composable get() = if (tab != null) stringResource(tab.labelRes) else title.ifEmpty { stringResource(CoreCommonR.string.mod_page_title) }
    val icon: ImageVector @Composable get() = tab?.icon ?: rememberModIcon(modIcon) ?: Icons.Rounded.Extension
}

/** 媒体库里的一格 */
internal class BigLibraryItem(val collection: BigCollection, val subtitle: String?, val coverUrl: (@Composable () -> String?)? = null)

/** 一个分类的内容；[items] 为空时按 [loading]、[error]、[needsLogin] 决定画什么 */
internal class BigLibraryContent(
    val items: List<BigLibraryItem>,
    val loading: Boolean = false,
    val error: String? = null,
    val needsLogin: Boolean = false,
    val canScan: Boolean = false,
    val retry: (() -> Unit)? = null,
    val more: BigMore = BigMore(available = false, loading = false, load = {})
)

@Composable
internal fun BigLibraryPage() {
    val screen = LocalBigScreen.current
    val international = rememberIsInternational()
    val youtubeEnabled by AppContainer.settingsRepo.youtubeEnabledFlow
        .collectAsStateWithLifecycle(initialValue = YouTubeFeatureGate.isEnabled())
    val serverEnabled = rememberMusicServerSearchEnabled()
    val localOnly = rememberLocalOnlySetting()
    val mods = rememberModSources(*ModLibraryMethods).orEmpty()
    val buttons = rememberBigModButtons(ModBars.LIBRARY)
    val tabs = remember(youtubeEnabled, serverEnabled, international, localOnly, mods, buttons) {
        bigLibraryTabs(youtubeEnabled, serverEnabled, international, localOnly).map { BigLibrarySection(it.name, tab = it) } +
            bigModSections(mods, buttons)
    }
    var wanted by rememberSaveable { mutableStateOf(BigLibraryTab.Playlists.name) }
    val selected = tabs.firstOrNull { it.key == wanted } ?: tabs.first()
    val panes = tabs.map { BigPane(it.key, it.label, it.icon) }
    BigSplitPage(panes, selected.key, onSelect = { wanted = it }) { start ->
        // 每个分类各记各的滚动位置
        key(selected.key) {
            when {
                selected.page != null -> BigModPane(selected.page, start, Modifier.padding(top = BigMetrics.top))
                selected.buttons.isNotEmpty() -> Column(Modifier.padding(start = start - 14.dp, end = BigMetrics.edge, top = BigMetrics.top)) { BigModButtonRows(selected.buttons) }
                else -> BigLibraryGrid(selected.key, rememberBigLibraryContent(selected, screen.offlineMode), start)
            }
        }
    }
}

@Composable
internal fun BigLibraryGrid(tabKey: String, content: BigLibraryContent, start: Dp) {
    if (content.items.isEmpty()) return BigLibraryEmpty(content)
    val state = rememberLazyGridState()
    val count = content.items.size
    val shown by rememberUpdatedState(content.items)
    val paging = rememberBigPaging(tabKey, count, content.more, state::nearEnd)
    SideEffect {
        paging.arrivals = BigArrivals(
            keys = { shown.map { it.collection.key } },
            topRow = { state.layoutInfo.visibleItemsInfo.let { all -> all.takeWhile { it.row == all.first().row }.map { it.key } } },
            scrollTo = { state.scrollToItem(it) }
        )
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(BigMetrics.cardWidth - 16.dp),
        state = state,
        modifier = Modifier.fillMaxSize().stayAtTop(state, content.items.first().collection.key).focusRestorer(),
        contentPadding = PaddingValues(start = start - 6.dp, end = BigMetrics.edge, top = BigMetrics.top, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        itemsIndexed(content.items, key = { _, item -> item.collection.key }) { index, item ->
            BigLibraryCard(item, focusKey = "$tabKey/${item.collection.key}", modifier = with(paging) { Modifier.fillMaxWidth().landing(index) })
        }
        if (paging.showsButton(content.more)) item(key = "retry_more", span = { GridItemSpan(maxLineSpan) }) {
            BigRetryMore(paging, count, content.more)
        }
    }
}

/**
 * 停在最上面时，晚到的内容排到了前面也要看得到，不然会跟着原来的第一项往下跑，新来的全在屏幕外
 *
 * 焦点已经走进来的不动，正要按的那一格不能从眼前移走
 */
@Composable
private fun Modifier.stayAtTop(state: LazyGridState, firstKey: String): Modifier {
    val drawn = remember(state) { arrayOf(firstKey) }
    val focused = remember(state) { booleanArrayOf(false) }
    SideEffect {
        if (drawn[0] == firstKey) return@SideEffect
        drawn[0] = firstKey
        if (!focused[0] && state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) state.requestScrollToItem(0)
    }
    return onFocusChanged { focused[0] = it.hasFocus }
}

/** 本地歌单和专辑的封面要从里面的歌去找，别的直接用平台给的 */
@Composable
internal fun BigLibraryCard(item: BigLibraryItem, focusKey: String, modifier: Modifier = Modifier) {
    val screen = LocalBigScreen.current
    BigCoverCard(
        title = item.collection.title,
        subtitle = item.subtitle,
        coverUrl = item.coverUrl?.invoke() ?: item.collection.coverUrl,
        icon = if (item.collection is BigCollection.LocalArtist) Icons.Rounded.Person else Icons.AutoMirrored.Rounded.QueueMusic,
        focusKey = focusKey,
        modifier = modifier,
        onClick = { screen.open(item.collection) }
    )
}


@Composable
private fun BigLibraryEmpty(content: BigLibraryContent) {
    val screen = LocalBigScreen.current
    val scan = if (content.canScan) rememberBigDeviceScan() else null
    when {
        scan?.running == true -> BigScanProgress(scan)
        content.loading -> BigLoading()
        content.needsLogin -> BigNotice(
            title = stringResource(AppR.string.tv_library_sign_in),
            message = stringResource(AppR.string.tv_library_sign_in_hint),
            icon = Icons.Rounded.AccountCircle,
            action = { BigButton(stringResource(CoreCommonR.string.login_title), { screen.navigator.select(BigSection.Settings) }, focusKey = "login") }
        )
        content.error != null -> BigNotice(
            title = stringResource(AppR.string.home_feed_failed_title),
            message = content.error,
            action = content.retry?.let { retry -> { BigButton(stringResource(AppR.string.home_feed_retry), retry, focusKey = "retry") } }
        )
        scan != null -> BigNotice(
            title = stringResource(AppR.string.tv_library_no_local),
            message = stringResource(AppR.string.tv_library_no_local_hint),
            icon = Icons.Rounded.Folder,
            action = { BigButton(stringResource(AppR.string.tv_scan_device), scan.start, icon = Icons.Rounded.Refresh, focusKey = "scan") }
        )
        else -> BigNotice(
            title = stringResource(AppR.string.home_feed_empty_title),
            action = content.retry?.let { retry -> { BigButton(stringResource(AppR.string.home_feed_retry), retry, focusKey = "retry") } }
        )
    }
}

@Composable
private fun BigScanProgress(scan: BigDeviceScan) = BigNotice(
    title = stringResource(AppR.string.tv_scanning, scan.found),
    action = { CircularProgressIndicator(Modifier.size(36.dp)) }
)
