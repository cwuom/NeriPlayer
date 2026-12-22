package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import moe.ouom.neriplayer.ui.component.common.cleanSegmentThumbColor
import moe.ouom.neriplayer.ui.component.control.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

/**
 * 概览卡：按类型切换、正在屏蔽的总数、状态分布条和可点的图例，最下面是新标记的默认处理。
 *
 * 图例直接当筛选用：状态的数量和筛选的入口放在同一处，用户不用在两块区域之间对照数字。
 */
@Composable
internal fun DislikeOverviewCard(
    overview: DislikeOverview,
    controls: DislikeListControls,
    defaultTemplate: DislikePolicyTemplate,
    onKindChange: (DislikeKindFilter) -> Unit,
    onStatusToggle: (DislikeStatus) -> Unit,
    onEditDefault: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        DislikeKindSegmentedControl(
            selected = controls.kind,
            counts = mapOf(
                DislikeKindFilter.ALL to overview.total,
                DislikeKindFilter.SONG to overview.songCount,
                DislikeKindFilter.ARTIST to overview.artistCount,
            ),
            onSelect = onKindChange,
        )
        Spacer(Modifier.height(18.dp))
        OverviewHeadline(overview)
        Spacer(Modifier.height(14.dp))
        DislikeDistributionBar(overview)
        Spacer(Modifier.height(12.dp))
        DislikeStatusLegend(overview, controls.status, onStatusToggle)
        HorizontalDivider(
            modifier = Modifier.padding(top = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        DefaultPolicyRow(defaultTemplate, onEditDefault)
    }
}

@Composable
private fun OverviewHeadline(overview: DislikeOverview) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = overview.blockingCount.toString(),
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.heartbeat_dislike_overview_blocking),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 7.dp),
        )
    }
}

/** 三段式分段控件；选中块用弹簧滑过去，而不是瞬间换色。 */
@Composable
private fun DislikeKindSegmentedControl(
    selected: DislikeKindFilter,
    counts: Map<DislikeKindFilter, Int>,
    onSelect: (DislikeKindFilter) -> Unit,
) {
    val options = DislikeKindFilter.entries
    if (!NeriDesign.isClean) {
        MaterialKindSegmentedControl(options, selected, counts, onSelect)
        return
    }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .padding(3.dp),
    ) {
        val segmentWidth = maxWidth / options.size
        val indicatorOffset by animateDpAsState(
            targetValue = segmentWidth * options.indexOf(selected),
            animationSpec = NeriMotion.smooth(),
            label = "dislike_kind_indicator",
        )
        Box(
            Modifier
                .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(cleanSegmentThumbColor()),
        )
        Row(Modifier.fillMaxWidth()) {
            options.forEach { option ->
                SegmentLabel(
                    text = option.label(),
                    count = counts[option] ?: 0,
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MaterialKindSegmentedControl(
    options: List<DislikeKindFilter>,
    selected: DislikeKindFilter,
    counts: Map<DislikeKindFilter, Int>,
    onSelect: (DislikeKindFilter) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                icon = {},
            ) {
                Text("${option.label()} ${counts[option] ?: 0}", maxLines = 1)
            }
        }
    }
}

@Composable
private fun SegmentLabel(
    text: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val color by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "dislike_segment_color",
    )
    Row(
        modifier = modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = color,
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = color.copy(alpha = 0.6f),
        )
    }
}

/** 状态分布条：每段按数量占比伸缩，空名单时画一条淡色底线。 */
@Composable
private fun DislikeDistributionBar(overview: DislikeOverview) {
    val total = overview.visibleTotal
    Row(
        Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (total == 0) return@Row
        DislikeStatusOrder.forEach { status ->
            val target = overview.countOf(status).toFloat() / total
            val fraction by animateFloatAsState(target, NeriMotion.smooth(), label = "dislike_bar_${status.name}")
            if (fraction > 0.001f) {
                Box(
                    Modifier
                        .weight(fraction)
                        .fillMaxHeight()
                        .background(status.tint()),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DislikeStatusLegend(
    overview: DislikeOverview,
    selected: DislikeStatus?,
    onToggle: (DislikeStatus) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DislikeStatusOrder.forEach { status ->
            LegendChip(
                status = status,
                count = overview.countOf(status),
                selected = status == selected,
                onClick = { onToggle(status) },
            )
        }
    }
}

@Composable
private fun LegendChip(
    status: DislikeStatus,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tint = status.tint()
    if (!NeriDesign.isClean) {
        MaterialLegendChip(status, count, selected, onClick)
        return
    }
    val container by animateColorAsState(
        if (selected) tint.copy(alpha = 0.16f) else Color.Transparent,
        label = "dislike_legend_container",
    )
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(container)
            .clickable(role = Role.Checkbox, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(tint),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = status.label(),
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) tint else MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) tint else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Material 风格用筛选芯片：选中时底色换成状态的容器色，圆点仍标明是哪一组。 */
@Composable
private fun MaterialLegendChip(status: DislikeStatus, count: Int, selected: Boolean, onClick: () -> Unit) {
    val colors = status.colors()
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text("${status.label()} $count") },
        leadingIcon = {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = colors.container,
            selectedLabelColor = colors.onContainer,
        ),
    )
}

@Composable
private fun DefaultPolicyRow(template: DislikePolicyTemplate, onClick: () -> Unit) {
    val colors = template.primaryStatus().colors()
    val tint = colors.onContainer
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(top = 14.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.heartbeat_dislike_default_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.heartbeat_dislike_default_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Row(
            modifier = Modifier
                .clip(dislikePillShape)
                .background(colors.container)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = template.summary(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun DislikeKindFilter.label(): String = stringResource(
    when (this) {
        DislikeKindFilter.ALL -> R.string.heartbeat_dislike_kind_all
        DislikeKindFilter.SONG -> R.string.heartbeat_dislike_kind_song
        DislikeKindFilter.ARTIST -> R.string.heartbeat_dislike_kind_artist
    },
)
