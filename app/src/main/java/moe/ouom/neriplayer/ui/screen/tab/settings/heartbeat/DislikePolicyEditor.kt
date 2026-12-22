package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import moe.ouom.neriplayer.ui.component.common.cleanSegmentThumbColor
import moe.ouom.neriplayer.ui.component.control.FilledTonalIconButton
import moe.ouom.neriplayer.ui.component.control.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import moe.ouom.neriplayer.ui.component.control.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

/**
 * 处理方式编辑器，详情、默认模板、批量修改三处共用。
 *
 * 结构：顶部「永久 / 暂时」二选一；选「暂时」后展开两张可开关的卡片，
 * 分别调次数和天数。两项都开时任意一项到期就恢复推荐，提示紧跟在卡片下面。
 */
@Composable
internal fun DislikePolicyEditor(
    draft: DislikePolicyDraft,
    onDraftChange: (DislikePolicyDraft) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        PolicyModeSwitch(
            permanent = draft.permanent,
            tint = draft.toTemplate().primaryStatus().tint(),
            onChange = { onDraftChange(draft.withPermanent(it)) },
        )
        AnimatedVisibility(
            visible = !draft.permanent,
            enter = expandVertically(NeriMotion.smooth()) + fadeIn(),
            exit = shrinkVertically(NeriMotion.smooth()) + fadeOut(),
        ) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PolicyLimitCard(
                    status = DislikeStatus.COUNT,
                    title = stringResource(R.string.heartbeat_dislike_count_title),
                    description = pluralStringResource(R.plurals.heartbeat_dislike_count_desc, draft.count, draft.count),
                    enabled = draft.countEnabled,
                    onEnabledChange = { onDraftChange(draft.withCountEnabled(it)) },
                    value = draft.count,
                    valueText = pluralStringResource(R.plurals.heartbeat_dislike_unit_times, draft.count, draft.count),
                    presets = DislikePolicyDraft.COUNT_PRESETS,
                    onValueChange = { onDraftChange(draft.withCount(it)) },
                )
                PolicyLimitCard(
                    status = DislikeStatus.DATE,
                    title = stringResource(R.string.heartbeat_dislike_days_title),
                    description = pluralStringResource(R.plurals.heartbeat_dislike_days_desc, draft.days, draft.days),
                    enabled = draft.daysEnabled,
                    onEnabledChange = { onDraftChange(draft.withDaysEnabled(it)) },
                    value = draft.days,
                    valueText = pluralStringResource(R.plurals.heartbeat_dislike_unit_days, draft.days, draft.days),
                    presets = DislikePolicyDraft.DAY_PRESETS,
                    onValueChange = { onDraftChange(draft.withDays(it)) },
                )
                AnimatedVisibility(visible = draft.countEnabled && draft.daysEnabled) {
                    Text(
                        text = stringResource(R.string.heartbeat_dislike_both_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}

/** 「永久 / 暂时」二选一，选中块随选项滑动。 */
@Composable
private fun PolicyModeSwitch(permanent: Boolean, tint: Color, onChange: (Boolean) -> Unit) {
    val options = listOf(true, false)
    if (!NeriDesign.isClean) {
        MaterialPolicyModeSwitch(options, permanent, onChange)
        return
    }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .padding(4.dp),
    ) {
        val segment = maxWidth / options.size
        val offset by animateDpAsState(
            if (permanent) 0.dp else segment,
            NeriMotion.smooth(),
            label = "dislike_mode_indicator",
        )
        Box(
            Modifier
                .offset { IntOffset(offset.roundToPx(), 0) }
                .width(segment)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(cleanSegmentThumbColor()),
        )
        Row(Modifier.fillMaxWidth()) {
            options.forEach { option ->
                val selected = option == permanent
                val color by animateColorAsState(
                    if (selected) tint else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "dislike_mode_label",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .clickable(role = Role.RadioButton) { onChange(option) }
                        .semantics { this.selected = selected },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = policyModeLabel(option),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = color,
                    )
                }
            }
        }
    }
}

/** Material 风格用系统的分段按钮，选中态、圆角和动效都交给 M3。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MaterialPolicyModeSwitch(options: List<Boolean>, permanent: Boolean, onChange: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == permanent,
                onClick = { onChange(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
            ) {
                Text(policyModeLabel(option), maxLines = 1)
            }
        }
    }
}

@Composable
private fun policyModeLabel(permanent: Boolean): String = stringResource(
    if (permanent) R.string.heartbeat_dislike_mode_permanent else R.string.heartbeat_dislike_mode_temporary,
)

@Composable
private fun PolicyLimitCard(
    status: DislikeStatus,
    title: String,
    description: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    value: Int,
    valueText: String,
    presets: List<Int>,
    onValueChange: (Int) -> Unit,
) {
    val tint = status.tint()
    val clean = NeriDesign.isClean
    Column(
        Modifier
            .fillMaxWidth()
            .clip(if (clean) RoundedCornerShape(20.dp) else NeriDesign.tokens.cardShape)
            .background(
                if (clean) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.045f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusGlyph(status.icon(), status.colors())
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // 关掉最后一项时由草稿自动打开另一项，开关本身始终可点，不出现灰掉的「开」
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                // Material You 用系统默认的主色开关，跟随动态取色；Clean 才按状态着色
                colors = if (clean) {
                    SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = tint,
                        checkedBorderColor = tint,
                    )
                } else {
                    SwitchDefaults.colors()
                },
            )
        }
        AnimatedVisibility(
            visible = enabled,
            enter = expandVertically(NeriMotion.smooth()) + fadeIn(),
            exit = shrinkVertically(NeriMotion.smooth()) + fadeOut(),
        ) {
            Column(Modifier.padding(top = 12.dp)) {
                ValueStepper(value, valueText, tint, onValueChange)
                Spacer(Modifier.height(10.dp))
                PresetRow(presets, value, tint, onValueChange)
            }
        }
    }
}

@Composable
internal fun StatusGlyph(icon: ImageVector, colors: DislikeStatusColors, size: Dp = 36.dp) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = colors.onContainer, modifier = Modifier.size(size * 0.55f))
    }
}

@Composable
private fun ValueStepper(value: Int, valueText: String, tint: Color, onValueChange: (Int) -> Unit) {
    val stepperColors = if (NeriDesign.isClean) {
        IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = tint.copy(alpha = 0.16f),
            contentColor = tint,
        )
    } else {
        IconButtonDefaults.filledTonalIconButtonColors()
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        FilledTonalIconButton(onClick = { onValueChange(value - 1) }, colors = stepperColors) {
            Icon(Icons.Rounded.Remove, contentDescription = stringResource(R.string.heartbeat_dislike_decrease))
        }
        Text(
            text = valueText,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            modifier = Modifier
                .widthIn(min = 120.dp)
                .padding(horizontal = 8.dp),
            textAlign = TextAlign.Center,
        )
        FilledTonalIconButton(onClick = { onValueChange(value + 1) }, colors = stepperColors) {
            Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.heartbeat_dislike_increase))
        }
    }
}

@Composable
private fun PresetRow(presets: List<Int>, value: Int, tint: Color, onValueChange: (Int) -> Unit) {
    if (!NeriDesign.isClean) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { preset ->
                FilterChip(
                    selected = preset == value,
                    onClick = { onValueChange(preset) },
                    label = { Text(preset.toString(), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { preset ->
            val selected = preset == value
            val container by animateColorAsState(
                if (selected) tint.copy(alpha = 0.18f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
                label = "dislike_preset",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(container)
                    .clickable(role = Role.RadioButton) { onValueChange(preset) }
                    .semantics { this.selected = selected },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = preset.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) tint else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
