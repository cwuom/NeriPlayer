package moe.ouom.neriplayer.ui.screen.tab.settings.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.LocalSettingsPageNavigator
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.settings.AutoSettingsListItem
import moe.ouom.neriplayer.ui.settings.SettingRowIcon

/**
 * A stored on/off setting.
 *
 * @param icon only for settings whose schema has none
 * @param description replaces the setting's own description
 * @param blockedReason greys the row out and is added to the description
 */
@Composable
internal fun SettingSwitchRow(
    key: Preferences.Key<Boolean>,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
    description: String? = null,
    blockedReason: String? = null,
    enabled: Boolean = blockedReason == null
) {
    val setting = AutoSettingsMetadata.requireSetting(key)
    val contentAlpha by animateFloatAsState(if (enabled) 1f else 0.5f, label = "setting_switch_row_alpha")
    AutoSettingsListItem(
        setting = setting,
        modifier = Modifier.graphicsLayer { alpha = contentAlpha },
        enabled = enabled,
        leadingContent = icon?.let { { SettingIcon(key.name, rememberVectorPainter(it), stringResource(setting.titleRes)) } },
        supportingContent = if (description == null && blockedReason == null) null else {
            { Text(withBlockedReason(description ?: stringResource(setting.descriptionRes), blockedReason)) }
        },
        trailingContent = { MiuixSettingsSwitch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange) },
        onClick = switchRowClick(enabled, checked, onCheckedChange)
    )
}

/** A full stop right before the dot between the two would look like a typo. */
internal fun withBlockedReason(description: String, blockedReason: String?): String =
    if (blockedReason == null) description else description.trimEnd('.', '。') + " · " + blockedReason

internal fun switchRowClick(
    enabled: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
): (() -> Unit)? = if (enabled) {
    { onCheckedChange(!checked) }
} else {
    null
}

/** A setting that opens a dialog or another screen to be changed; [value] is what it is set to now. */
@Composable
internal fun SettingChoiceRow(
    key: Preferences.Key<*>,
    value: String,
    onClick: () -> Unit,
    icon: Painter? = null,
    enabled: Boolean = true
) {
    val setting = AutoSettingsMetadata.requireSetting(key)
    AutoSettingsListItem(
        setting = setting,
        enabled = enabled,
        leadingContent = icon?.let { { SettingIcon(key.name, it, stringResource(setting.titleRes)) } },
        supportingContent = { Text(value) },
        trailingContent = { SettingChevron() },
        onClick = onClick
    )
}

/** Opens [page]; Back from there returns to the page this row is on. */
@Composable
internal fun SettingPageLinkRow(page: SettingsPage) {
    val openPage = LocalSettingsPageNavigator.current ?: return
    val title = stringResource(page.titleRes)
    ListItem(
        modifier = Modifier.settingsItemClickable { openPage(page) },
        leadingContent = { SettingIcon(null, rememberVectorPainter(page.icon), title) },
        headlineContent = { Text(title) },
        supportingContent = { Text(stringResource(page.descriptionRes)) },
        trailingContent = { SettingChevron() },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

/** Shows the value while it is dragged and stores it on release, so slow consumers do not stutter the drag. */
@Composable
internal fun SettingSliderRow(
    key: Preferences.Key<*>,
    value: Float,
    valueText: @Composable (Float) -> String,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    snapStep: Float? = null,
    onValueCommitted: (Float) -> Unit
) {
    var pendingValue by remember { mutableFloatStateOf(value) }
    var dragging by remember { mutableStateOf(false) }

    // 松手后保留预览，等待异步保存值回流，避免再次采纳旧值
    LaunchedEffect(value) {
        if (!dragging && (pendingValue - value).absoluteValue > SLIDER_TOLERANCE) pendingValue = value
    }

    AutoSettingsListItem(
        setting = AutoSettingsMetadata.requireSetting(key),
        showDefaultIcon = false,
        supportingContent = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = valueText(pendingValue),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MiuixSettingsSlider(
                    value = pendingValue,
                    onValueChange = { changed ->
                        dragging = true
                        val next = snapToStep(changed, snapStep, valueRange)
                        if ((next - pendingValue).absoluteValue > SLIDER_TOLERANCE) pendingValue = next
                    },
                    onValueChangeFinished = {
                        onValueCommitted(pendingValue)
                        dragging = false
                    },
                    valueRange = valueRange,
                    steps = steps
                )
            }
        }
    )
}

private const val SLIDER_TOLERANCE = 0.01f

internal fun snapToStep(value: Float, step: Float?, range: ClosedFloatingPointRange<Float>): Float =
    if (step == null) value else ((value / step).roundToInt() * step).coerceIn(range.start, range.endInclusive)

@Composable
internal fun SettingIcon(key: String?, painter: Painter, contentDescription: String?) {
    SettingRowIcon(
        key = key,
        painter = painter,
        contentDescription = contentDescription,
        modifier = Modifier.size(24.dp),
        tint = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
internal fun SettingChevron() {
    Icon(
        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
