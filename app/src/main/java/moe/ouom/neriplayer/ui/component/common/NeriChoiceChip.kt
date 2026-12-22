package moe.ouom.neriplayer.ui.component.common

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import moe.ouom.neriplayer.ui.component.control.CleanChip
import moe.ouom.neriplayer.ui.component.control.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

/**
 * Choice chip. Clean style drops the outline entirely: an ink-tinted pill at rest and
 * a filled accent pill when chosen, with the fill easing between the two.
 */
@Composable
fun NeriChoiceChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    multiSelect: Boolean = false
) {
    val selectionSemantics = Modifier.semantics {
        role = if (multiSelect) Role.Checkbox else Role.RadioButton
        if (multiSelect) {
            toggleableState = ToggleableState(selected)
        } else {
            this.selected = selected
        }
    }
    if (!NeriDesign.isClean) {
        FilterChip(
            selected = selected,
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.then(selectionSemantics),
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            // 对勾随选中态展开, chip 宽度跟着平滑变化而不是跳变
            leadingIcon = {
                AnimatedVisibility(
                    visible = selected,
                    enter = fadeIn(tween(160)) + expandHorizontally(NeriMotion.smooth()),
                    exit = fadeOut(tween(100)) + shrinkHorizontally(NeriMotion.smooth())
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(FilterChipDefaults.IconSize)
                    )
                }
            },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer
            ),
            border = FilterChipDefaults.filterChipBorder(
                enabled = enabled,
                selected = selected,
                borderColor = MaterialTheme.colorScheme.outlineVariant,
                selectedBorderColor = Color.Transparent
            )
        )
        return
    }
    CleanChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.then(selectionSemantics)
    ) {
        Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
