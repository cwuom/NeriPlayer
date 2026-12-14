package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeFeedKindIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRadarSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRecommendedSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeTrendingSubSectionIds
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.data.model.settings.home.applyHomeSectionOrder
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeSectionTitles
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeFeedKindTitles
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeFeedKindTargets
import moe.ouom.neriplayer.ui.settings.route.AppHomeCardsSettingsState
import moe.ouom.neriplayer.ui.settings.route.HomeSectionSettingsActions
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableColumnScope

private class HomeSectionOrderEditor(val order: List<String>, val reorder: (List<String>) -> Unit)

private sealed interface HomeSectionChildren

private class HomeSubSections(defaults: List<String>, order: List<String>, val hidden: Set<String>) : HomeSectionChildren {
    private val order = applyHomeSectionOrder(defaults, order, emptySet())

    fun editor(parentId: String, actions: HomeSectionSettingsActions) =
        HomeSectionOrderEditor(order) { actions.reorderSub(parentId, it) }
}

private class HomeFeedKindRow(val kind: String, val visible: Boolean, private val actions: HomeSectionSettingsActions) {
    fun setVisible(visible: Boolean) = actions.setSubVisible(InternationalHomeSectionIds.FEED, kind, visible)
}

private class HomeFeedKinds(hidden: Set<String>, actions: HomeSectionSettingsActions) : HomeSectionChildren {
    val rows = InternationalHomeFeedKindIds.DEFAULT_ORDER.map { kind -> HomeFeedKindRow(kind, kind !in hidden, actions) }
}

private class HomeMajorRow(
    val titleRes: Int,
    val icon: ImageVector,
    val checked: Boolean,
    val children: HomeSectionChildren? = null
)

private class HomeSectionLayout(
    val rows: Map<String, HomeMajorRow>,
    val editor: HomeSectionOrderEditor,
    val descriptionRes: Int,
    val targetPrefix: String,
    val setVisible: (String, Boolean) -> Unit
)

private fun AppHomeCardsSettingsState.domesticHomeRows() = mapOf(
    HomeMajorSectionIds.CONTINUE to HomeMajorRow(
        CoreCommonR.string.player_continue, Icons.Outlined.History, showHomeContinueCard
    ),
    HomeMajorSectionIds.RADAR to HomeMajorRow(
        CoreCommonR.string.settings_home_card_netease_radar, Icons.Outlined.Radar, showHomeRadarCard,
        HomeSubSections(HomeRadarSubSectionIds.DEFAULT_ORDER, radarOrder, radarHidden)
    ),
    HomeMajorSectionIds.TRENDING to HomeMajorRow(
        CoreCommonR.string.settings_home_card_netease_trending, Icons.Outlined.Bolt, showHomeTrendingCard,
        HomeSubSections(HomeTrendingSubSectionIds.DEFAULT_ORDER, trendingOrder, trendingHidden)
    ),
    HomeMajorSectionIds.RECOMMENDED to HomeMajorRow(
        CoreCommonR.string.settings_home_card_netease_recommended, Icons.Outlined.Star, showHomeRecommendedCard,
        HomeSubSections(HomeRecommendedSubSectionIds.DEFAULT_ORDER, recommendedOrder, recommendedHidden)
    ),
    HomeMajorSectionIds.BILIBILI to HomeMajorRow(
        CoreCommonR.string.settings_home_card_bilibili, Icons.Outlined.LiveTv, showHomeBilibiliCard
    )
)

private fun AppHomeCardsSettingsState.internationalHomeRows(actions: HomeSectionSettingsActions) =
    internationalHomeSectionTitles.mapValues { (id, title) ->
        val icon = when (id) {
            InternationalHomeSectionIds.CONTINUE -> Icons.Outlined.History
            InternationalHomeSectionIds.SPOTLIGHT -> Icons.Outlined.Star
            else -> Icons.Outlined.Explore
        }
        val children = if (id == InternationalHomeSectionIds.FEED) HomeFeedKinds(internationalLayout.hiddenFeedKinds, actions) else null
        HomeMajorRow(title, icon, id !in internationalLayout.hidden, children)
    }

private fun AppHomeCardsSettingsState.homeSectionLayout(international: Boolean, actions: HomeSectionSettingsActions) =
    if (international) HomeSectionLayout(
        internationalHomeRows(actions), HomeSectionOrderEditor(internationalLayout.order, actions::reorderInternational),
        CoreCommonR.string.international_home_sections_desc, "manual:international_home_", actions::setInternationalVisible
    ) else HomeSectionLayout(
        domesticHomeRows(), HomeSectionOrderEditor(majorOrder, actions::reorderMajor),
        CoreCommonR.string.settings_personalization_home_section_desc, "setting:home_card_", actions::setMajorVisible
    )

@Composable
internal fun SettingsPersonalizationHomeCard(
    internationalEnabled: Boolean,
    homeStartAvailable: Boolean,
    state: AppHomeCardsSettingsState,
    actions: HomeSectionSettingsActions,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    val layout = state.homeSectionLayout(internationalEnabled, actions)
    PersonalizationCardContainer {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_personalization_home_section),
            description = stringResource(layout.descriptionRes)
        )
        HomeReorderableColumn(items = layout.editor.order, onReorder = layout.editor.reorder) { index, id, isDragging ->
            HomeSectionSettingsRow(layout, index, id, isDragging, actions, highlightTargetId, highlightPulse, onHighlightFinished)
        }

        LazyAnimatedVisibility(visible = !homeStartAvailable) {
            Text(
                text = stringResource(CoreCommonR.string.settings_home_hidden_notice),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ReorderableColumnScope.HomeSectionSettingsRow(
    layout: HomeSectionLayout,
    index: Int,
    id: String,
    isDragging: Boolean,
    actions: HomeSectionSettingsActions,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    val row = layout.rows.getValue(id)
    val title = stringResource(row.titleRes)
    val children = row.children
    val expansion = remember(id) { mutableStateOf(false) }
    if (children is HomeFeedKinds) RevealFeedOnSearch(expansion, highlightTargetId, highlightPulse)
    ReorderableItem {
        ReorderDragLift(isDragging) {
            SettingsHomeCardSwitch(
                title = title, icon = row.icon, checked = row.checked,
                onCheckedChange = { layout.setVisible(id, it) },
                expanded = expansion.value,
                onToggleExpanded = if (children != null) ({ expansion.value = !expansion.value }) else null,
                targetId = layout.targetPrefix + id,
                highlightTargetId = highlightTargetId,
                highlightPulse = highlightPulse,
                onHighlightFinished = onHighlightFinished,
                leadingExtra = { HomeReorderHandleIcon(title, layout.editor.order, index, layout.editor.reorder) }
            )
        }
    }
    when (val openChildren = children.takeIf { expansion.value }) {
        is HomeSubSections -> HomeSubSectionList(id, openChildren, actions)
        is HomeFeedKinds -> HomeFeedKindSwitches(openChildren, highlightTargetId, highlightPulse, onHighlightFinished)
        null -> Unit
    }
}

@Composable
private fun RevealFeedOnSearch(
    expansion: MutableState<Boolean>,
    highlightTargetId: String?,
    highlightPulse: Int
) {
    if (highlightPulse > 0 && highlightTargetId in internationalHomeFeedKindTargets.values) {
        LaunchedEffect(highlightTargetId, highlightPulse) {
            expansion.value = true
        }
    }
}

@Composable
private fun HomeFeedKindSwitches(
    kinds: HomeFeedKinds,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    Column(Modifier.fillMaxWidth().padding(start = 28.dp)) {
        kinds.rows.forEach { row ->
            HomeSubSectionSwitch(
                title = stringResource(internationalHomeFeedKindTitles.getValue(row.kind)),
                checked = row.visible,
                onCheckedChange = row::setVisible,
                toggleFromRow = true,
                modifier = Modifier.settingsHighlightTarget(
                    internationalHomeFeedKindTargets.getValue(row.kind), highlightTargetId, highlightPulse, onHighlightFinished
                )
            )
        }
    }
}

private val homeSubSectionTitles = mapOf(
    HomeTrendingSubSectionIds.TOP_SOARING to CoreCommonR.string.recommend_trending,
    HomeTrendingSubSectionIds.PERSONALIZED_NEW_SONGS to CoreCommonR.string.home_netease_new_songs,
    HomeTrendingSubSectionIds.TOP_HOT to CoreCommonR.string.home_netease_hot_rank,
    HomeTrendingSubSectionIds.TOP_NEW to CoreCommonR.string.home_netease_new_rank,
    HomeRadarSubSectionIds.PERSONAL_RADAR to CoreCommonR.string.recommend_radar,
    HomeRadarSubSectionIds.RADAR_PLAYLISTS to CoreCommonR.string.home_netease_radar_playlists,
    HomeRadarSubSectionIds.DAILY_RECOMMEND to CoreCommonR.string.home_netease_daily_songs,
    HomeRadarSubSectionIds.PRIVATE_FM to CoreCommonR.string.home_netease_private_fm,
    HomeRecommendedSubSectionIds.PERSONALIZED to CoreCommonR.string.recommend_for_you,
    HomeRecommendedSubSectionIds.DAILY_RESOURCE to CoreCommonR.string.home_netease_daily_playlists,
    HomeRecommendedSubSectionIds.HIGH_QUALITY to CoreCommonR.string.home_netease_high_quality_playlists,
    HomeRecommendedSubSectionIds.HOT_PLAYLISTS to CoreCommonR.string.home_netease_hot_playlists,
    HomeRecommendedSubSectionIds.ACG_PLAYLISTS to CoreCommonR.string.home_netease_acg_playlists
)

@Composable
private fun HomeSubSectionList(parentId: String, sections: HomeSubSections, actions: HomeSectionSettingsActions) {
    val editor = sections.editor(parentId, actions)
    HomeReorderableColumn(
        items = editor.order,
        onReorder = editor.reorder,
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp)
    ) { index, id, isDragging ->
        val visible = id !in sections.hidden
        val title = stringResource(homeSubSectionTitles.getValue(id))
        ReorderableItem {
            ReorderDragLift(isDragging) {
                HomeSubSectionSwitch(
                    title = title,
                    checked = visible,
                    onCheckedChange = { actions.setSubVisible(parentId, id, it) },
                    leadingContent = { HomeReorderHandleIcon(title, editor.order, index, editor.reorder) }
                )
            }
        }
    }
}

@Composable
private fun HomeSubSectionSwitch(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    toggleFromRow: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null
) {
    ListItem(
        modifier = if (toggleFromRow) modifier.settingsItemClickable { onCheckedChange(!checked) } else modifier,
        leadingContent = leadingContent,
        headlineContent = {
            Text(title, style = MaterialTheme.typography.bodyMedium,
                color = if (checked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingContent = {
            MiuixSettingsSwitch(checked = checked, onCheckedChange = onCheckedChange,
                modifier = Modifier.semantics { contentDescription = title })
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
private fun SettingsHomeCardSwitch(
    title: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    expanded: Boolean,
    onToggleExpanded: (() -> Unit)?,
    targetId: String,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?,
    leadingExtra: @Composable () -> Unit
) {
    ListItem(
        modifier = Modifier
            .settingsHighlightTarget(
                targetId = targetId,
                highlightTargetId = highlightTargetId,
                highlightPulse = highlightPulse,
                onHighlightFinished = onHighlightFinished
            )
            .then(if (onToggleExpanded == null) Modifier.settingsItemClickable { onCheckedChange(!checked) } else Modifier),
        leadingContent = {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                leadingExtra()
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
        },
        headlineContent = {
            if (onToggleExpanded == null) {
                Text(title)
            } else {
                Row(
                    modifier = Modifier.settingsItemClickable(onClick = onToggleExpanded).heightIn(min = 48.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(title, modifier = Modifier.weight(1f, fill = false))
                    Icon(
                        imageVector = Icons.Filled.ExpandMore,
                        contentDescription = stringResource(
                            if (expanded) CoreCommonR.string.settings_home_sub_section_collapse
                            else CoreCommonR.string.settings_home_sub_section_expand,
                            title
                        ),
                        modifier = Modifier.graphicsLayer { rotationZ = if (expanded) 180f else 0f }
                    )
                }
            }
        },
        trailingContent = {
            MiuixSettingsSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.semantics { contentDescription = title }
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}
