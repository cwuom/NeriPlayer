package moe.ouom.neriplayer.ui.component.common

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.control.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.control.cleanSwitchColors
import moe.ouom.neriplayer.ui.theme.NeriDesign

/**
 * Style-aware switch: Material shows the expressive check glyph inside the thumb, Clean keeps a
 * full-size white knob in both states so the toggle reads like a physical switch
 */
@Composable
fun NeriSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val clean = NeriDesign.isClean
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        thumbContent = if (!clean && checked) {
            {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(SwitchDefaults.IconSize)
                )
            }
        } else {
            null
        },
        colors = if (clean) cleanSwitchColors() else materialSwitchColors()
    )
}

@Composable
private fun materialSwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
    checkedIconColor = MaterialTheme.colorScheme.primary,
    checkedTrackColor = MaterialTheme.colorScheme.primary,
    uncheckedThumbColor = MaterialTheme.colorScheme.outline,
    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    uncheckedBorderColor = MaterialTheme.colorScheme.outline,
    disabledCheckedThumbColor = MaterialTheme.colorScheme.surface,
    disabledCheckedTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
    disabledUncheckedThumbColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
    disabledUncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.12f)
)

/** Sheet grabber: Clean uses a short soft capsule, Material keeps the stock handle */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeriSheetDragHandle(modifier: Modifier = Modifier) {
    if (NeriDesign.isClean) {
        BottomSheetDefaults.DragHandle(
            modifier = modifier,
            width = 36.dp,
            height = 5.dp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
        )
    } else {
        BottomSheetDefaults.DragHandle(modifier = modifier)
    }
}
