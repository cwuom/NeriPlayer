package moe.ouom.neriplayer.ui.screen.tab.settings.component.storage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.SettingsStorageControls
import moe.ouom.neriplayer.ui.settings.AutoSettingsListItem

@Composable
internal fun StorageCacheLimitSetting(maxCacheSizeBytes: Long, onMaxCacheSizeBytesChange: (Long) -> Unit) {
    var sliderValue by remember(maxCacheSizeBytes) {
        mutableFloatStateOf(CacheSizePolicy.toSliderValue(maxCacheSizeBytes))
    }
    AutoSettingsListItem(
        setting = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.MAX_CACHE_SIZE_BYTES),
        showDefaultIcon = false,
        supportingContent = {
            Column {
                Text(
                    text = cacheLimitLabel(sliderValue),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MiuixSettingsSlider(
                    value = sliderValue,
                    onValueChange = { sliderValue = it },
                    onValueChangeFinished = { onMaxCacheSizeBytesChange(CacheSizePolicy.fromSliderValue(sliderValue)) },
                    valueRange = 0f..CacheSizePolicy.CACHE_SIZE_SLIDER_UNLIMITED_VALUE,
                    steps = 0
                )
                Text(
                    stringResource(CoreCommonR.string.settings_cache_notice),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
    )
}

@Composable
private fun cacheLimitLabel(sliderValue: Float): String = when {
    sliderValue < CacheSizePolicy.CACHE_SIZE_SLIDER_NO_CACHE_THRESHOLD_MB ->
        stringResource(CoreCommonR.string.settings_no_cache)
    sliderValue >= CacheSizePolicy.CACHE_SIZE_SLIDER_UNLIMITED_VALUE ->
        stringResource(CoreCommonR.string.settings_cache_unlimited)
    sliderValue >= 1024f -> stringResource(CoreCommonR.string.settings_cache_size_gb, sliderValue / 1024)
    else -> stringResource(CoreCommonR.string.settings_cache_size_mb, sliderValue.toInt())
}

/** Opens the breakdown of what takes up space, or the sheet that clears it. */
@Composable
internal fun StorageCleanupSettings(controls: SettingsStorageControls) {
    ListItem(
        headlineContent = { Text(stringResource(CoreCommonR.string.settings_clear_cache)) },
        supportingContent = { Text(stringResource(CoreCommonR.string.settings_clear_cache_desc)) },
        modifier = Modifier.settingsHighlightTarget("manual:clear_cache"),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StorageAction(Icons.Outlined.SdStorage, CoreCommonR.string.action_details, controls.onOpenDetails)
        StorageAction(Icons.Outlined.DeleteForever, CoreCommonR.string.action_clear) { controls.cleanupVisible = true }
    }
    if (!controls.cleanupVisible) return
    StorageCacheCleanupSheet(
        storageDetails = controls.usage.details,
        isScanning = controls.usage.isScanning,
        hasScanned = controls.usage.hasScanned,
        isClearing = controls.isClearing,
        scanFailed = controls.usage.scanFailed,
        onRetryScan = controls.usage::requestRefresh,
        estimateCacheClear = controls.estimateCacheClear,
        options = controls.cleanupOptions,
        onOptionsChange = { controls.cleanupOptions = it },
        onClear = controls::clear,
        onDismiss = { controls.cleanupVisible = false }
    )
}

@Composable
private fun RowScope.StorageAction(icon: ImageVector, labelRes: Int, onClick: () -> Unit) {
    MiuixSettingsOutlinedButton(onClick = onClick, modifier = Modifier.weight(1f)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(labelRes))
    }
}
