package moe.ouom.neriplayer.ui.tv.library

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.region.rememberIsInternational
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModSources
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberMusicServerSearchEnabled
import moe.ouom.neriplayer.ui.tv.collection.TvCollection
import moe.ouom.neriplayer.ui.tv.component.TvButton
import moe.ouom.neriplayer.ui.tv.component.TvCoverCard
import moe.ouom.neriplayer.ui.tv.component.TvLoading
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvMore
import moe.ouom.neriplayer.ui.tv.component.TvNotice
import moe.ouom.neriplayer.ui.tv.component.TvPane
import moe.ouom.neriplayer.ui.tv.component.TvRetryMore
import moe.ouom.neriplayer.ui.tv.component.TvSplitPage
import moe.ouom.neriplayer.ui.tv.component.nearEnd
import moe.ouom.neriplayer.ui.tv.component.rememberTvPaging
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvSection

internal enum class TvLibraryTab(@param:StringRes val labelRes: Int, val icon: ImageVector) {
    Playlists(CoreCommonR.string.library_tab_local, Icons.AutoMirrored.Rounded.QueueMusic),
    Albums(CoreCommonR.string.artist_tab_albums, Icons.Rounded.Album),
    Artists(CoreCommonR.string.explore_search_type_artist, Icons.Rounded.Person),
    Folders(AppR.string.local_library_tab_folders, Icons.Rounded.Folder),
    Netease(CoreCommonR.string.library_tab_netease, Icons.Rounded.CloudQueue),
    YouTube(CoreCommonR.string.library_tab_youtube_music, Icons.Rounded.SmartDisplay),
    Bilibili(CoreCommonR.string.library_tab_bilibili, Icons.Rounded.LiveTv),
    Server(CoreCommonR.string.server_my_music, Icons.Rounded.Dns)
}

internal fun tvLibraryTabs(youtubeEnabled: Boolean, serverEnabled: Boolean, international: Boolean): List<TvLibraryTab> {
    val platforms = if (international) listOf(TvLibraryTab.YouTube, TvLibraryTab.Netease, TvLibraryTab.Bilibili)
    else listOf(TvLibraryTab.Netease, TvLibraryTab.YouTube, TvLibraryTab.Bilibili)
    return listOf(TvLibraryTab.Playlists, TvLibraryTab.Albums, TvLibraryTab.Artists, TvLibraryTab.Folders) +
        platforms.filter { it != TvLibraryTab.YouTube || youtubeEnabled } + listOfNotNull(TvLibraryTab.Server.takeIf { serverEnabled })
}

/** 这里不画模组自己的页面，音源自己列得出歌单的才占一个分类 */
internal fun tvModSections(mods: List<ModSourceEntry>): List<TvLibrarySection> =
    mods.filter { it.answers("playlists") }.map { TvLibrarySection("mod:${it.id}", mod = it) }

/** 分类里的一项：内置的，或者某个模组音源 */
@Immutable
internal data class TvLibrarySection(val key: String, val tab: TvLibraryTab? = null, val mod: ModSourceEntry? = null) {
    val label: String @Composable get() = if (tab != null) stringResource(tab.labelRes) else mod?.name.orEmpty()
    val icon: ImageVector get() = tab?.icon ?: Icons.Rounded.Extension
}

/** 媒体库里的一格 */
internal class TvLibraryItem(val collection: TvCollection, val subtitle: String?, val coverUrl: (@Composable () -> String?)? = null)

/** 一个分类的内容；[items] 为空时按 [loading]、[error]、[needsLogin] 决定画什么 */
internal class TvLibraryContent(
    val items: List<TvLibraryItem>,
    val loading: Boolean = false,
    val error: String? = null,
    val needsLogin: Boolean = false,
    val canScan: Boolean = false,
    val retry: (() -> Unit)? = null,
    val more: TvMore = TvMore(available = false, loading = false, load = {})
)

@Composable
internal fun TvLibraryPage() {
    val tv = LocalTv.current
    val international = rememberIsInternational()
    val youtubeEnabled by AppContainer.settingsRepo.youtubeEnabledFlow
        .collectAsStateWithLifecycle(initialValue = YouTubeFeatureGate.isEnabled())
    val serverEnabled = rememberMusicServerSearchEnabled()
    val mods = rememberModSources("playlists").orEmpty()
    val tabs = remember(youtubeEnabled, serverEnabled, international, mods) {
        tvLibraryTabs(youtubeEnabled, serverEnabled, international).map { TvLibrarySection(it.name, tab = it) } +
            tvModSections(mods)
    }
    var wanted by rememberSaveable { mutableStateOf(TvLibraryTab.Playlists.name) }
    val selected = tabs.firstOrNull { it.key == wanted } ?: tabs.first()
    val panes = tabs.map { TvPane(it.key, it.label, it.icon) }
    TvSplitPage(panes, selected.key, onSelect = { wanted = it }) { start ->
        // 每个分类各记各的滚动位置
        key(selected.key) { TvLibraryGrid(selected.key, rememberTvLibraryContent(selected, tv.offlineMode), start) }
    }
}

@Composable
private fun TvLibraryGrid(tabKey: String, content: TvLibraryContent, start: Dp) {
    if (content.items.isEmpty()) return TvLibraryEmpty(content)
    val state = rememberLazyGridState()
    val count = content.items.size
    val paging = rememberTvPaging(tabKey, count, content.more, state::nearEnd)
    LazyVerticalGrid(
        columns = GridCells.Adaptive(TvMetrics.cardWidth - 16.dp),
        state = state,
        modifier = Modifier.fillMaxSize().focusRestorer(),
        contentPadding = PaddingValues(start = start - 6.dp, end = TvMetrics.edge, top = TvMetrics.top, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        itemsIndexed(content.items, key = { _, item -> item.collection.key }) { index, item ->
            TvLibraryCard(item, focusKey = "$tabKey/${item.collection.key}", modifier = with(paging) { Modifier.fillMaxWidth().landing(index) })
        }
        if (paging.stalled && content.more.available) item(key = "retry_more", span = { GridItemSpan(maxLineSpan) }) {
            TvRetryMore(paging, count, content.more)
        }
    }
}

/** 本地歌单和专辑的封面要从里面的歌去找，别的直接用平台给的 */
@Composable
internal fun TvLibraryCard(item: TvLibraryItem, focusKey: String, modifier: Modifier = Modifier) {
    val tv = LocalTv.current
    TvCoverCard(
        title = item.collection.title,
        subtitle = item.subtitle,
        coverUrl = item.coverUrl?.invoke() ?: item.collection.coverUrl,
        icon = if (item.collection is TvCollection.LocalArtist) Icons.Rounded.Person else Icons.AutoMirrored.Rounded.QueueMusic,
        focusKey = focusKey,
        modifier = modifier,
        onClick = { tv.open(item.collection) }
    )
}


@Composable
private fun TvLibraryEmpty(content: TvLibraryContent) {
    val tv = LocalTv.current
    val scan = if (content.canScan) rememberTvDeviceScan() else null
    when {
        scan?.running == true -> TvScanProgress(scan)
        content.loading -> TvLoading()
        content.needsLogin -> TvNotice(
            title = stringResource(AppR.string.tv_library_sign_in),
            message = stringResource(AppR.string.tv_library_sign_in_hint),
            icon = Icons.Rounded.AccountCircle,
            action = { TvButton(stringResource(CoreCommonR.string.login_title), { tv.navigator.select(TvSection.Settings) }, focusKey = "login") }
        )
        content.error != null -> TvNotice(
            title = stringResource(AppR.string.home_feed_failed_title),
            message = content.error,
            action = content.retry?.let { retry -> { TvButton(stringResource(AppR.string.home_feed_retry), retry, focusKey = "retry") } }
        )
        scan != null -> TvNotice(
            title = stringResource(AppR.string.tv_library_no_local),
            message = stringResource(AppR.string.tv_library_no_local_hint),
            icon = Icons.Rounded.Folder,
            action = { TvButton(stringResource(AppR.string.tv_scan_device), scan.start, icon = Icons.Rounded.Refresh, focusKey = "scan") }
        )
        else -> TvNotice(
            title = stringResource(AppR.string.home_feed_empty_title),
            action = content.retry?.let { retry -> { TvButton(stringResource(AppR.string.home_feed_retry), retry, focusKey = "retry") } }
        )
    }
}

@Composable
private fun TvScanProgress(scan: TvDeviceScan) = TvNotice(
    title = stringResource(AppR.string.tv_scanning, scan.found),
    action = { CircularProgressIndicator(Modifier.size(36.dp)) }
)
