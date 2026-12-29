package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.component.common.ReorderableTabSlot
import moe.ouom.neriplayer.ui.component.common.TabReorderState
import moe.ouom.neriplayer.ui.component.common.rememberTabReorderState
import moe.ouom.neriplayer.ui.component.common.saveTabOrder
import moe.ouom.neriplayer.ui.screen.mod.source.MOD_TAB_ANCHOR
import moe.ouom.neriplayer.ui.screen.mod.source.ModExploreMethods
import moe.ouom.neriplayer.ui.screen.mod.source.installedMods
import moe.ouom.neriplayer.ui.screen.mod.source.modTabIcon
import moe.ouom.neriplayer.ui.screen.mod.source.modTabLabel
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModTabs
import moe.ouom.neriplayer.ui.screen.mod.source.tabOrder
import moe.ouom.neriplayer.ui.screen.mod.source.tabOrderAfterReorder
import moe.ouom.neriplayer.ui.screen.podcast.rememberPodcastSetting
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource

/** 内置来源的默认顺序，中间那个 [MOD_TAB_ANCHOR] 是没排过的模组标签的位置 */
private fun defaultSourceKeys(isInternational: Boolean): List<String> {
    val youtube = listOf(SearchSource.YOUTUBE_MUSIC)
    val server = listOf(SearchSource.MUSIC_SERVER)
    // 网易云和哔哩哔哩保持相邻；播客放在后面，避免横向翻页经过中间来源时筛选栏闪动
    val chinese = listOf(SearchSource.NETEASE, SearchSource.BILIBILI, SearchSource.NETEASE_PODCAST)
    val sources = if (isInternational) youtube + server + chinese else chinese + youtube + server
    return sources.map { it.storageKey } + MOD_TAB_ANCHOR + SearchSource.LINK_RECOGNITION.storageKey
}

/** 探索页来源的展示顺序：[customOrder] 里认得的排在前面，其余按默认顺序补在后面。[modTabs] 是各个模组标签的编号 */
internal fun exploreSearchSourceDisplayOrder(
    isInternational: Boolean,
    youtubeEnabled: Boolean,
    musicServerEnabled: Boolean = false,
    modTabs: List<String> = emptyList(),
    customOrder: List<String> = emptyList(),
    podcastEnabled: Boolean = true
): List<SearchSource> {
    val mods = modTabs.map(SearchSource::Mod)
    val hidden = listOfNotNull(
        SearchSource.YOUTUBE_MUSIC.takeUnless { youtubeEnabled },
        SearchSource.MUSIC_SERVER.takeUnless { musicServerEnabled },
        SearchSource.NETEASE_PODCAST.takeUnless { podcastEnabled }
    )
    val shown = (SearchSource.entries - hidden.toSet() + mods).associateBy { it.storageKey }
    return tabOrder(customOrder, defaultSourceKeys(isInternational), mods.map { it.storageKey }).mapNotNull(shown::get)
}

/**
 * 把拖动后的可见来源合并回完整顺序，暂时看不到的来源留在原位。
 * [customOrder] 为 null 表示已保存的顺序还没读出来，这时返回 null，不能保存。
 */
internal fun exploreSourceOrderAfterReorder(
    isInternational: Boolean,
    customOrder: List<String>?,
    reorderedVisible: List<SearchSource>,
    installedMods: Set<String> = emptySet()
): List<String>? = customOrder?.let {
    tabOrderAfterReorder(it, defaultSourceKeys(isInternational), reorderedVisible.map { source -> source.storageKey }, installedMods)
}

/** [loaded] 为 false 时还有没读出来的，[sources] 可能少了几个；[save] 返回是否保存成功 */
internal class ExploreSourceOrder(
    val sources: List<SearchSource>,
    val loaded: Boolean,
    val customized: Boolean,
    val save: suspend (List<SearchSource>) -> Boolean,
    val reset: suspend () -> Boolean
)

/**
 * 最近一次读到的自定义顺序。从详情页返回时搜索页会重新组合，
 * DataStore 的流首帧还没发出来，先用上次的顺序占位，避免标签先按默认顺序排一遍再跳回去。
 */
@Volatile
private var lastExploreSourceOrder: List<String>? = null

@Composable
internal fun rememberExploreSourceOrder(isInternational: Boolean): ExploreSourceOrder {
    val settings = AppContainer.settingsRepo
    val youtubeEnabled by settings.youtubeEnabledFlow
        .collectAsStateWithLifecycle(initialValue = YouTubeFeatureGate.isEnabled())
    val musicServerEnabled = rememberMusicServerSearchEnabled()
    val podcastEnabled = rememberPodcastSetting()
    val modTabs = rememberModTabs(*ModExploreMethods)
    val customOrder by settings.sourceOrders.exploreSourceOrderFlow.collectAsStateWithLifecycle(
        initialValue = lastExploreSourceOrder
    )
    LaunchedEffect(customOrder) {
        if (customOrder != null) lastExploreSourceOrder = customOrder
    }
    return remember(isInternational, youtubeEnabled, musicServerEnabled, podcastEnabled, modTabs, customOrder) {
        ExploreSourceOrder(
            sources = exploreSearchSourceDisplayOrder(
                isInternational, youtubeEnabled, musicServerEnabled, modTabs.orEmpty().map { it.id }, customOrder.orEmpty(), podcastEnabled == true
            ),
            loaded = customOrder != null && modTabs != null && podcastEnabled != null,
            customized = !customOrder.isNullOrEmpty(),
            save = { reordered ->
                val order = exploreSourceOrderAfterReorder(isInternational, customOrder, reordered, installedMods())
                order != null && saveTabOrder("ExploreSourceOrder") { settings.sourceOrders.setExploreSourceOrder(order) }
            },
            reset = { saveTabOrder("ExploreSourceOrder") { settings.sourceOrders.setExploreSourceOrder(emptyList()) } }
        )
    }
}

@Composable
internal fun searchSourceLabel(source: SearchSource): String = when (source) {
    SearchSource.YOUTUBE_MUSIC -> stringResource(CoreCommonR.string.explore_tab_youtube)
    SearchSource.NETEASE -> stringResource(AppR.string.platform_netease_short)
    SearchSource.NETEASE_PODCAST -> stringResource(CoreCommonR.string.podcast_tab)
    SearchSource.BILIBILI -> stringResource(AppR.string.platform_bilibili)
    SearchSource.MUSIC_SERVER -> stringResource(CoreCommonR.string.server_my_music)
    is SearchSource.Mod -> modTabLabel(source.tab, *ModExploreMethods)
    SearchSource.LINK_RECOGNITION -> stringResource(CoreCommonR.string.explore_tab_links)
}

/** 只有模组的标签可能带图标，内置来源只有名字 */
@Composable
private fun searchSourceIcon(source: SearchSource): ImageVector? =
    if (source is SearchSource.Mod) modTabIcon(source.tab, *ModExploreMethods) else null

/** 来源切换：长按后拖动可以排序，松手时通过 [onReorder] 保存，它返回 false 时退回原来的顺序 */
@Composable
internal fun ExploreSourceTabs(
    sources: List<SearchSource>,
    selected: SearchSource?,
    onSelected: (SearchSource) -> Unit,
    onReorder: suspend (List<SearchSource>) -> Boolean
) {
    val reorder = rememberTabReorderState(
        source = sources,
        moveEarlierLabel = stringResource(CoreCommonR.string.library_tab_move_earlier),
        moveLaterLabel = stringResource(CoreCommonR.string.library_tab_move_later),
        onSettle = { order -> onReorder(order.filterIsInstance<SearchSource>()) }
    )
    val shown = reorder.order.filterIsInstance<SearchSource>()
    if (NeriDesign.isClean) {
        CleanSegmentedTabs(
            labels = shown.map { searchSourceLabel(it) },
            selectedIndex = shown.indexOf(selected),
            onSelected = { index -> shown.getOrNull(index)?.let(onSelected) },
            reorder = reorder,
            icons = shown.map { searchSourceIcon(it) }
        )
    } else {
        ExploreMaterialSourceSwitcher(shown, selected, onSelected, reorder)
    }
}

/** Material 的来源切换: 一排可横滑的胶囊, 选中项用强调色调, 比细下划线更容易一眼看清 */
@Composable
private fun ExploreMaterialSourceSwitcher(
    sources: List<SearchSource>,
    selected: SearchSource?,
    onSelected: (SearchSource) -> Unit,
    reorder: TabReorderState
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        sources.forEach { source ->
            key(source) {
                ReorderableTabSlot(state = reorder, key = source, liftPillInset = 0.dp) { accessibility ->
                    ExploreMaterialSource(searchSourceLabel(source), source == selected, accessibility, searchSourceIcon(source)) { onSelected(source) }
                }
            }
        }
    }
}

@Composable
private fun ExploreMaterialSource(label: String, selected: Boolean, modifier: Modifier, icon: ImageVector?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // 模组多的时候后面的来源在屏幕外面，选中的要露出来
    val place = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) place.bringIntoView() }
    val container by animateColorAsState(
        if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
        label = "explore_source_container"
    )
    val content by animateColorAsState(
        if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        label = "explore_source_content"
    )
    Row(
        modifier = modifier
            .height(40.dp)
            .bringIntoViewRequester(place)
            .clip(CircleShape)
            .background(container)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) Icon(icon, contentDescription = null, Modifier.size(18.dp), tint = content)
        Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1, softWrap = false)
    }
}
