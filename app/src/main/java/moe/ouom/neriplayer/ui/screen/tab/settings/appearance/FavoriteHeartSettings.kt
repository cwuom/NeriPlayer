package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartColors
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.component.settings.ThemeColorPicker
import moe.ouom.neriplayer.ui.component.settings.ThemeColorPickerColor
import moe.ouom.neriplayer.ui.component.settings.rememberThemeColorPickerState
import moe.ouom.neriplayer.ui.component.song.FavoriteHeartLook
import moe.ouom.neriplayer.ui.component.song.favoriteHeartColor
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSegmentedTabs
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 歌名旁的红心：要不要显示、形状、颜色，和看哪里的收藏。关掉以后选过的样子留着，再打开时照旧 */
@Composable
internal fun FavoriteHeartSettings(
    look: FavoriteHeartLook,
    onEnabledChange: (Boolean) -> Unit,
    onFilledChange: (Boolean) -> Unit,
    onColorChange: (String) -> Unit,
    onSourceChange: (FavoriteHeartSource) -> Unit
) {
    SettingSwitchRow(AutoSettingsKeys.FAVORITE_HEART_ENABLED, look.enabled, onEnabledChange)
    LazyAnimatedVisibility(visible = look.enabled) {
        Column { HeartLookSettings(look, onFilledChange, onColorChange, onSourceChange) }
    }
}

@Composable
private fun HeartLookSettings(
    look: FavoriteHeartLook,
    onFilledChange: (Boolean) -> Unit,
    onColorChange: (String) -> Unit,
    onSourceChange: (FavoriteHeartSource) -> Unit
) {
    SectionLabel(stringResource(CoreCommonR.string.settings_favorite_heart_shape_title))
    MiuixSettingsSegmentedTabs(
        labels = listOf(
            stringResource(CoreCommonR.string.settings_favorite_heart_shape_filled),
            stringResource(CoreCommonR.string.settings_favorite_heart_shape_outlined)
        ),
        selectedIndex = if (look.filled) 0 else 1,
        onSelectedIndexChange = { onFilledChange(it == 0) },
        modifier = Modifier.padding(horizontal = 16.dp)
    )

    // 圆点本身没有文字，选中的叫什么写在标题后面
    SectionLabel("${stringResource(CoreCommonR.string.settings_favorite_heart_color_title)} · ${heartColorName(look.color)}")
    HeartColorRow(look.color, onColorChange)

    SectionLabel(stringResource(CoreCommonR.string.settings_favorite_heart_source_title))
    val sources = FavoriteHeartSource.entries
    MiuixSettingsSegmentedTabs(
        labels = sources.map { stringResource(it.labelRes()) },
        selectedIndex = sources.indexOf(look.source),
        onSelectedIndexChange = { onSourceChange(sources[it]) },
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
    )
}

private fun FavoriteHeartSource.labelRes(): Int = when (this) {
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
private fun HeartColorRow(selected: String, onColorChange: (String) -> Unit) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val current = favoriteHeartColor(selected)
    val custom = selected !in FavoriteHeartColors.PRESETS
    // 圆点四周留出的点按范围也占地方，左边少缩进一点才和标题对齐
    FlowRow(
        modifier = Modifier.padding(start = 10.dp, end = 10.dp).selectableGroup()
    ) {
        FavoriteHeartColors.PRESETS.forEach { preset ->
            val color = favoriteHeartColor(preset)
            ColorDot(heartColorName(preset), color, selected = preset == selected, onClick = { onColorChange(preset) }) {
                // 主题色可能和旁边的红很像，用调色板图标区分
                if (preset == FavoriteHeartColors.THEME) {
                    Icon(Icons.Rounded.Palette, contentDescription = null, tint = color.readableInk(), modifier = Modifier.size(18.dp))
                }
            }
        }
        ColorDot(
            name = stringResource(CoreCommonR.string.settings_favorite_heart_color_custom),
            color = if (custom) current else Color.Transparent,
            selected = custom,
            onClick = { showPicker = true }
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = if (custom) current.readableInk() else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (showPicker) {
        HeartColorDialog(
            initialHex = ThemeColorPickerColor.argbToHex(current.toArgb()),
            onDismiss = { showPicker = false },
            onPick = { showPicker = false; onColorChange(it) }
        )
    }
}

@Composable
private fun heartColorName(value: String): String = when (value) {
    FavoriteHeartColors.DEFAULT -> stringResource(CoreCommonR.string.settings_favorite_heart_color_default)
    FavoriteHeartColors.THEME -> stringResource(CoreCommonR.string.settings_favorite_heart_color_theme)
    else -> "#$value"
}

private fun Color.readableInk(): Color = if (luminance() > 0.5f) Color.Black else Color.White

@Composable
private fun HeartColorDialog(initialHex: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val picker = rememberThemeColorPickerState()
    var picked by remember { mutableStateOf(initialHex) }
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.settings_favorite_heart_color_dialog)) },
        text = {
            ScrollableDialogColumn { ThemeColorPicker(onColorChanged = { picked = it }, initialHex = initialHex, state = picker) }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) }
        },
        confirmButton = {
            // 输入框里可能还有没按完成的颜色，先收进来再用
            MiuixSettingsTextButton(onClick = { onPick(picker.commitPendingInput() ?: picked) }) {
                Text(stringResource(CoreCommonR.string.action_ok))
            }
        }
    )
}

@Composable
private fun ColorDot(name: String, color: Color, selected: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name }
            .border(2.dp, if (selected) colors.primary else Color.Transparent, CircleShape)
            .padding(6.dp)
            .background(color, CircleShape)
            .border(1.dp, colors.outlineVariant, CircleShape),
        contentAlignment = Alignment.Center
    ) { icon() }
}
