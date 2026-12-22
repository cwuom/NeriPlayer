package moe.ouom.neriplayer.ui.component.control

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip as MaterialAssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ChipColors
import androidx.compose.material3.FilterChip as MaterialFilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val CleanChipMinHeight = 34.dp

/**
 * Filter toggle. Clean: a borderless pill that turns solid when chosen, matching the scrolling
 * tabs; [shape], [colors] and [border] only apply to Material.
 */
@Composable
internal fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = FilterChipDefaults.shape,
    colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
    border: BorderStroke? = FilterChipDefaults.filterChipBorder(enabled, selected)
) {
    if (NeriDesign.isClean) {
        CleanChip(
            selected = selected,
            onClick = onClick,
            enabled = enabled,
            leadingIcon = leadingIcon,
            modifier = modifier.semantics {
                role = Role.Checkbox
                this.selected = selected
            },
            label = label
        )
    } else {
        MaterialFilterChip(
            selected = selected,
            onClick = onClick,
            label = label,
            modifier = modifier,
            enabled = enabled,
            leadingIcon = leadingIcon,
            shape = shape,
            colors = colors,
            border = border
        )
    }
}

/** Small action or fact pill; [shape], [colors] and [border] only apply to Material. */
@Composable
internal fun AssistChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = AssistChipDefaults.shape,
    colors: ChipColors = AssistChipDefaults.assistChipColors(),
    border: BorderStroke? = AssistChipDefaults.assistChipBorder(enabled)
) {
    if (NeriDesign.isClean) {
        CleanChip(
            selected = false,
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.semantics { role = Role.Button },
            label = label
        )
    } else {
        MaterialAssistChip(
            onClick = onClick,
            label = label,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            border = border
        )
    }
}

/** Clean pill shared by every chip; callers add their own selection semantics. */
@Composable
internal fun CleanChip(
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    label: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val rest = if (LocalHasCustomBackground.current) {
        colors.surfaceContainerHighest.copy(alpha = 0.55f)
    } else {
        colors.onSurface.copy(alpha = CleanRestFillAlpha)
    }
    val fill = animateColorAsState(
        targetValue = when {
            // 与分段标签的选中态同一套墨色，不再一页黑一页蓝
            selected && enabled -> colors.onSurface
            selected -> colors.onSurface.copy(alpha = 0.12f)
            else -> rest
        },
        animationSpec = NeriMotion.smooth(),
        label = "clean_chip_fill"
    )
    val ink by animateColorAsState(
        targetValue = when {
            !enabled -> colors.onSurface.copy(alpha = CleanDisabledContentAlpha)
            selected -> colors.surface
            else -> colors.onSurface
        },
        animationSpec = NeriMotion.smooth(),
        label = "clean_chip_ink"
    )
    CompositionLocalProvider(
        LocalContentColor provides ink,
        LocalTextStyle provides MaterialTheme.typography.labelLarge
    ) {
        Row(
            modifier = modifier
                .cleanPressable(
                    onClick = onClick,
                    shape = CircleShape,
                    container = { fill.value },
                    ink = Color.Black,
                    enabled = enabled,
                    role = null
                )
                .defaultMinSize(minHeight = CleanChipMinHeight)
                .padding(horizontal = 14.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            leadingIcon?.invoke()
            label()
        }
    }
}
