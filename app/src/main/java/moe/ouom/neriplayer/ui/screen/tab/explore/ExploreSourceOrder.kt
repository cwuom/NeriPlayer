package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.home.mergeVisibleHomeSectionOrder
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.component.common.ReorderableTabSlot
import moe.ouom.neriplayer.ui.component.common.TabReorderState
import moe.ouom.neriplayer.ui.component.common.rememberTabReorderState
import moe.ouom.neriplayer.ui.component.common.saveTabOrder
import moe.ouom.neriplayer.ui.screen.mod.source.ModExploreMethods
import moe.ouom.neriplayer.ui.screen.mod.source.modSourceTabLabel
import moe.ouom.neriplayer.ui.screen.mod.source.rememberModSources
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource

/** 存进设置的名字，改了会丢掉用户排好的顺序 */
internal val SearchSource.storageKey: String
    get() = when (this) {
        SearchSource.YOUTUBE_MUSIC -> "youtube_music"
        SearchSource.NETEASE -> "netease"
        SearchSource.BILIBILI -> "bilibili"
        SearchSource.MUSIC_SERVER -> "my_music"
        SearchSource.MODS -> "mods"
        SearchSource.LINK_RECOGNITION -> "links"
    }

/** 探索页来源的展示顺序：[customOrder] 里认得的排在前面，其余按默认顺序补在后面 */
internal fun exploreSearchSourceDisplayOrder(
    isInternational: Boolean,
    youtubeEnabled: Boolean,
    musicServerEnabled: Boolean = false,
    modsEnabled: Boolean = false,
    customOrder: List<String> = emptyList()
): List<SearchSource> {
    val defaults = buildList {
        when {
            !youtubeEnabled -> addAll(listOf(SearchSource.NETEASE, SearchSource.BILIBILI))
            isInternational -> addAll(listOf(SearchSource.YOUTUBE_MUSIC, SearchSource.NETEASE, SearchSource.BILIBILI))
            else -> addAll(listOf(SearchSource.NETEASE, SearchSource.BILIBILI, SearchSource.YOUTUBE_MUSIC))
        }
        if (musicServerEnabled) add(SearchSource.MUSIC_SERVER)
        if (modsEnabled) add(SearchSource.MODS)
        add(SearchSource.LINK_RECOGNITION)
    }
    val custom = customOrder.mapNotNull { key -> defaults.firstOrNull { it.storageKey == key } }.distinct()
    return custom + (defaults - custom.toSet())
}

/**
 * 把拖动后的可见来源合并回完整顺序，暂时看不到的来源留在原位。
 * [customOrder] 为 null 表示已保存的顺序还没读出来，这时返回 null，不能保存。
 */
internal fun exploreSourceOrderAfterReorder(
    isInternational: Boolean,
    customOrder: List<String>?,
    reorderedVisible: List<SearchSource>
): List<String>? {
    if (customOrder == null) return null
    val full = exploreSearchSourceDisplayOrder(
        isInternational, youtubeEnabled = true, musicServerEnabled = true, modsEnabled = true, customOrder
    )
    return mergeVisibleHomeSectionOrder(full.map { it.storageKey }, reorderedVisible.map { it.storageKey })
}

/** [loaded] 为 false 时顺序还没读出来；[save] 返回是否保存成功 */
internal class ExploreSourceOrder(
    val sources: List<SearchSource>,
    val loaded: Boolean,
    val customized: Boolean,
    val save: suspend (List<SearchSource>) -> Boolean,
    val reset: suspend () -> Boolean
)

@Composable
internal fun rememberExploreSourceOrder(isInternational: Boolean): ExploreSourceOrder {
    val settings = AppContainer.settingsRepo
    val youtubeEnabled by settings.youtubeEnabledFlow
        .collectAsStateWithLifecycle(initialValue = YouTubeFeatureGate.isEnabled())
    val musicServerEnabled = rememberMusicServerSearchEnabled()
    val modsEnabled = rememberModSources(*ModExploreMethods).isNotEmpty()
    val customOrder by settings.exploreSourceOrderFlow.collectAsStateWithLifecycle(initialValue = null)
    return remember(isInternational, youtubeEnabled, musicServerEnabled, modsEnabled, customOrder) {
        ExploreSourceOrder(
            sources = exploreSearchSourceDisplayOrder(
                isInternational, youtubeEnabled, musicServerEnabled, modsEnabled, customOrder.orEmpty()
            ),
            loaded = customOrder != null,
            customized = !customOrder.isNullOrEmpty(),
            save = { reordered ->
                val order = exploreSourceOrderAfterReorder(isInternational, customOrder, reordered)
                order != null && saveTabOrder("ExploreSourceOrder") { settings.setExploreSourceOrder(order) }
            },
            reset = { saveTabOrder("ExploreSourceOrder") { settings.setExploreSourceOrder(emptyList()) } }
        )
    }
}

@Composable
internal fun searchSourceLabel(source: SearchSource): String = when (source) {
    SearchSource.YOUTUBE_MUSIC -> stringResource(CoreCommonR.string.explore_tab_youtube)
    SearchSource.NETEASE -> stringResource(AppR.string.platform_netease_short)
    SearchSource.BILIBILI -> stringResource(AppR.string.platform_bilibili)
    SearchSource.MUSIC_SERVER -> stringResource(CoreCommonR.string.server_my_music)
    SearchSource.MODS -> modSourceTabLabel(rememberModSources(*ModExploreMethods))
    SearchSource.LINK_RECOGNITION -> stringResource(CoreCommonR.string.explore_tab_links)
}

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
            reorder = reorder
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
                    ExploreMaterialSource(searchSourceLabel(source), source == selected, accessibility) { onSelected(source) }
                }
            }
        }
    }
}

@Composable
private fun ExploreMaterialSource(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(
        if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
        label = "explore_source_container"
    )
    val content by animateColorAsState(
        if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
        label = "explore_source_content"
    )
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(container)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1, softWrap = false)
    }
}
