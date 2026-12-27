package moe.ouom.neriplayer.ui.screen.tab.settings.component

import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.settings.AutoSettingSpecRepository
import moe.ouom.neriplayer.ksp.annotations.AutoSettingSpec
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.settings.AutoSettingsIcon
import moe.ouom.neriplayer.ui.settings.autoSettingsIconPainter
import moe.ouom.neriplayer.ui.settings.autoSettingsIconVector
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@Composable
internal fun rememberAutoSettingSpecRepository(): AutoSettingSpecRepository {
    val context = LocalContext.current
    return remember(context) {
        AutoSettingSpecRepository(
            context,
            onDownloadParallelismChanged = { value ->
                moe.ouom.neriplayer.core.player.download.network.publishDownloadParallelism(value)
            }
        )
    }
}

@Composable
internal fun <T> AutoSettingSpecListItem(
    setting: AutoSettingSpec<T>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showDefaultIcon: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val title = autoSettingSpecString(setting.titleRes) ?: setting.key
    val description = autoSettingSpecString(setting.descriptionRes)
    val highlightedModifier = modifier.settingsHighlightTarget("setting:${setting.key}")
    val clickableModifier = if (onClick == null) {
        highlightedModifier
    } else {
        highlightedModifier.settingsItemClickable(enabled = enabled, onClick = onClick)
    }
    val defaultLeadingContent: (@Composable () -> Unit)? = if (showDefaultIcon) {
        {
            AutoSettingsIcon(
                painter = autoSettingsIconPainter(setting.iconRes),
                imageVector = autoSettingsIconVector(setting.icon),
                contentDescription = title,
                glyphKey = setting.key
            )
        }
    } else {
        null
    }
    val defaultSupportingContent: (@Composable () -> Unit)? = description?.let { text ->
        { Text(text) }
    }

    ListItem(
        modifier = clickableModifier,
        leadingContent = leadingContent ?: defaultLeadingContent,
        headlineContent = { Text(title) },
        supportingContent = supportingContent ?: defaultSupportingContent,
        trailingContent = trailingContent,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
internal fun AutoSettingSpecSwitchItem(
    setting: AutoSettingSpec<Boolean>,
    modifier: Modifier = Modifier,
    repository: AutoSettingSpecRepository = rememberAutoSettingSpecRepository(),
    enabled: Boolean = true,
    showDefaultIcon: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    afterCheckedChange: ((Boolean) -> Unit)? = null
) {
    val scope = rememberStorageSafeScope()
    val flow = remember(repository, setting) { repository.flow(setting) }
    val checked by flow.collectAsState(initial = setting.defaultValue)

    AutoSettingSpecSwitchItem(
        setting = setting,
        checked = checked,
        onCheckedChange = { value ->
            scope.launch {
                repository.set(setting, value)
                afterCheckedChange?.invoke(value)
            }
        },
        modifier = modifier,
        enabled = enabled,
        showDefaultIcon = showDefaultIcon,
        leadingContent = leadingContent,
        supportingContent = supportingContent
    )
}

@Composable
internal fun AutoSettingSpecSwitchItem(
    setting: AutoSettingSpec<Boolean>,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showDefaultIcon: Boolean = true,
    leadingContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null
) {
    AutoSettingSpecListItem(
        setting = setting,
        modifier = modifier,
        enabled = enabled,
        showDefaultIcon = showDefaultIcon,
        leadingContent = leadingContent,
        supportingContent = supportingContent,
        trailingContent = {
            MiuixSettingsSwitch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange
            )
        },
        onClick = {
            onCheckedChange(!checked)
        }
    )
}

@Composable
private fun autoSettingSpecString(resId: Int): String? {
    return if (resId == 0) null else stringResource(resId)
}
