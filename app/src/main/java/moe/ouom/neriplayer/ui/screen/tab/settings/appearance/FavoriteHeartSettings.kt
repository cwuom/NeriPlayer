package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartStyleDefaults
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.component.settings.ThemeColorPicker
import moe.ouom.neriplayer.ui.component.settings.rememberThemeColorPickerState
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSegmentedTabs
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro

private val DefaultColor = Color(0xFFFF3B00)

private fun hexToColor(hex: String): Color = try {
    Color(("FF" + hex.removePrefix("#")).toLong(16))
} catch (error: NumberFormatException) {
    DefaultColor
}

/** 红心标记设置：形状（实心/空心）、颜色（预设+自定义）、判定口径 */
@Composable
internal fun FavoriteHeartSettings(
    filled: Boolean,
    colorHex: String,
    source: FavoriteHeartSource,
    onFilledChange: (Boolean) -> Unit,
    onColorChange: (String) -> Unit,
    onSourceChange: (FavoriteHeartSource) -> Unit
) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_favorite_heart_title),
        description = stringResource(CoreCommonR.string.settings_favorite_heart_desc)
    )

    SectionLabel(stringResource(CoreCommonR.string.settings_favorite_heart_shape_title))
    MiuixSettingsSegmentedTabs(
        labels = listOf(
            stringResource(CoreCommonR.string.settings_favorite_heart_shape_filled),
            stringResource(CoreCommonR.string.settings_favorite_heart_shape_outlined)
        ),
        selectedIndex = if (filled) 0 else 1,
        onSelectedIndexChange = { onFilledChange(it == 0) },
        modifier = Modifier.padding(horizontal = 16.dp)
    )

    SectionLabel(stringResource(CoreCommonR.string.settings_favorite_heart_color_title))
    FavoriteHeartColorRow(colorHex, onColorChange)

    SectionLabel(stringResource(CoreCommonR.string.settings_favorite_heart_source_title))
    val sources = FavoriteHeartSource.entries
    MiuixSettingsSegmentedTabs(
        labels = sources.map { stringResource(favoriteHeartSourceLabel(it)) },
        selectedIndex = sources.indexOf(source),
        onSelectedIndexChange = { onSourceChange(sources[it]) },
        modifier = Modifier.padding(horizontal = 16.dp)
    )
}

private fun favoriteHeartSourceLabel(source: FavoriteHeartSource): Int = when (source) {
    FavoriteHeartSource.LOCAL -> CoreCommonR.string.settings_favorite_heart_source_local
    FavoriteHeartSource.NETEASE -> CoreCommonR.string.settings_favorite_heart_source_netease
    FavoriteHeartSource.BOTH -> CoreCommonR.string.settings_favorite_heart_source_both
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)
    )
}

@Composable
private fun FavoriteHeartColorRow(colorHex: String, onColorChange: (String) -> Unit) {
    var showCustomPicker by remember { mutableStateOf(false) }
    val normalized = colorHex.removePrefix("#").uppercase()

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FavoriteHeartStyleDefaults.PRESET_COLORS.forEach { preset ->
            ColorDot(
                color = hexToColor(preset),
                selected = preset == normalized,
                onClick = { onColorChange(preset) }
            )
        }
        ColorDot(
            color = Color.Transparent,
            selected = normalized !in FavoriteHeartStyleDefaults.PRESET_COLORS,
            onClick = { showCustomPicker = true },
            icon = {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = stringResource(CoreCommonR.string.settings_favorite_heart_color_custom),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        )
    }

    if (showCustomPicker) {
        val pickerState = rememberThemeColorPickerState()
        var committed by remember { mutableStateOf(normalized) }
        AlertDialog(
            onDismissRequest = { showCustomPicker = false },
            title = { Text(stringResource(CoreCommonR.string.settings_favorite_heart_color_dialog)) },
            text = {
                ThemeColorPicker(
                    onColorChanged = { committed = it },
                    initialHex = normalized,
                    state = pickerState
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onColorChange(pickerState.commitPendingInput() ?: committed)
                        showCustomPicker = false
                    }
                ) { Text(stringResource(CoreCommonR.string.action_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showCustomPicker = false }) {
                    Text(stringResource(CoreCommonR.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun ColorDot(
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
    icon: (@Composable () -> Unit)? = null
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(color)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                shape = CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        icon?.invoke()
    }
}
